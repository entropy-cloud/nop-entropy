package io.nop.jarpatch.core.applier;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.container.JarPatchContainerReader;
import io.nop.jarpatch.core.container.JarPatchContainerReader.PatchContainer;
import io.nop.jarpatch.core.manifest.Artifact;
import io.nop.jarpatch.core.manifest.EntryRef;
import io.nop.jarpatch.core.manifest.Op;
import io.nop.jarpatch.core.scanner.ContainerView;
import io.nop.jarpatch.core.scanner.JarScanner;
import io.nop.jarpatch.core.splice.JarSplicer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Single-artifact apply in output mode (design §7.1/§7.2/§7.4/§7.9). Dry-run
 * shares the state-determination and rebuild code path with the real apply —
 * only the commit strategy is injected (§11.2).
 */
public final class PatchApplier {
    public enum Mode { LOGICAL, EXACT }

    public record Options(Mode mode, boolean dryRun) {
        public static Options logical() {
            return new Options(Mode.LOGICAL, false);
        }

        public static Options exact() {
            return new Options(Mode.EXACT, false);
        }

        public static Options dryRun(Mode mode) {
            return new Options(mode, true);
        }
    }

    /**
     * Applies {@code patch} with {@code base} as the declared base jar and
     * {@code output} as the destination. Output must not exist (overwrite
     * semantics land in Wave 4).
     */
    public ApplyReport applySingle(Path patch, Path base, Path output, Options options)
            throws IOException {
        if (Files.exists(output))
            throw new JarPatchException(JarPatchErrors.OUTPUT_EXISTS,
                    "output already exists").param("path", output.toString());
        PatchContainer container = new JarPatchContainerReader().read(patch);
        Artifact artifact = container.manifest().artifacts().get(0);

        ContainerView current = new JarScanner().scan(base);
        String currentLogical = Logical.of(current);
        String currentRaw = current.fileRawSha256();

        // §7.3-5 layout pre-check: detect from the actual container, require the
        // declared layouts to agree, fail closed on unknown; read-only validation
        var attrs = io.nop.jarpatch.core.layout.SpringBootLayouts.manifestAttrs(current);
        String detected = io.nop.jarpatch.core.layout.SpringBootLayouts.detect(current, attrs);
        boolean strict = false;
        io.nop.jarpatch.core.layout.SpringBootLayouts.validate(detected, current, attrs, strict);
        if (!detected.equals(artifact.baseLayout()) && !detected.equals(
                io.nop.jarpatch.core.layout.SpringBootLayouts.PLAIN))
            throw new JarPatchException(JarPatchErrors.LAYOUT_INVALID,
                    "declared base layout differs from detection")
                    .param("declared", artifact.baseLayout()).param("detected", detected);

        // §7.2 state determination
        ApplyState state = determine(artifact, currentLogical, currentRaw, options.mode());

        Map<String, Object> artifactReport = new LinkedHashMap<>();
        artifactReport.put("id", artifact.id());
        artifactReport.put("state", state.name().toLowerCase(java.util.Locale.ROOT)
                .replace('_', '-'));
        List<Map<String, Object>> artifacts = List.of(artifactReport);
        List<Map<String, Object>> warnings = new ArrayList<>();

        switch (state) {
            case ALREADY_APPLIED -> {
                return new ApplyReport(options.dryRun(), "already-applied", artifacts,
                        List.<String>of(), List.<String>of(), warnings);
            }
            case CONFLICT -> throw conflict(artifact, currentLogical, currentRaw);
            case CONFLICT_EXACT -> throw new JarPatchException(
                    JarPatchErrors.TARGET_RAW_MISMATCH,
                    "logical match but raw differs in exact mode (CONFLICT_EXACT)")
                    .param("expected", artifact.target().raw()).param("actual", currentRaw);
            case BASE_REBUILT -> throw new JarPatchException(JarPatchErrors.BASE_REBUILT,
                    "base bytes differ from declared base.raw in exact mode")
                    .param("expected", artifact.base().raw()).param("actual", currentRaw);
            default -> { /* NEEDS_APPLY / NEW: proceed */ }
        }

        // §7.4 rebuild via the splice profile, nested children materialized
        // post-order (children first, then embedded into the parent, §7.4)
        Path staged = materialize(container, artifact, base, warnings);
        try {
            // §7.9 post-verification
            ContainerView stagedView = new JarScanner().scan(staged);
            String stagedLogical = Logical.of(stagedView);
            if (!stagedLogical.equals(artifact.target().logical()))
                throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                        "rebuilt logical differs from target")
                        .param("expected", artifact.target().logical())
                        .param("actual", stagedLogical);
            // layout read-only validation on the output (no rewriting, §5.7)
            var outAttrs = io.nop.jarpatch.core.layout.SpringBootLayouts
                    .manifestAttrs(stagedView);
            String outLayout = io.nop.jarpatch.core.layout.SpringBootLayouts
                    .detect(stagedView, outAttrs);
            io.nop.jarpatch.core.layout.SpringBootLayouts.validate(outLayout, stagedView,
                    outAttrs, strict);
            if (!outLayout.equals(artifact.targetLayout()) && !artifact.targetLayout()
                    .equals(io.nop.jarpatch.core.layout.SpringBootLayouts.PLAIN))
                throw new JarPatchException(JarPatchErrors.LAYOUT_INVALID,
                        "output layout differs from declared target layout")
                        .param("declared", artifact.targetLayout())
                        .param("detected", outLayout);
            String stagedRaw = sha(staged);
            if (options.mode() == Mode.EXACT && !stagedRaw.equals(artifact.target().raw()))
                throw new JarPatchException(JarPatchErrors.TARGET_RAW_MISMATCH,
                        "rebuilt raw differs from target.raw in exact mode")
                        .param("expected", artifact.target().raw()).param("actual", stagedRaw);
            if (options.mode() == Mode.LOGICAL && !stagedRaw.equals(artifact.target().raw())) {
                Map<String, Object> w = new LinkedHashMap<>();
                w.put("code", "NJP-RAW-DIGEST-MISMATCH");
                w.put("message", "content matches; serialization differs");
                warnings.add(w);
            }

            // §7.9-2: if the output still carries jar signature files, the jar's
            // own signature must verify (apply does not rewrite signatures)
            boolean hasSigFiles = stagedView.entries().stream()
                    .anyMatch(e -> io.nop.jarpatch.core.creator.PatchCreator
                            .isSignatureFile(e.path()));
            if (hasSigFiles) {
                try (java.util.jar.JarFile jf = new java.util.jar.JarFile(
                        staged.toFile(), true)) {
                    // JarFile constructor verifies all signed entries
                } catch (SecurityException e) {
                    throw new JarPatchException(JarPatchErrors.SIGNATURE_BROKEN,
                            "output jar signature verification failed")
                            .param("message", e.getMessage());
                }
            }

            // commit strategy injection: dry-run records, real run commits
            if (options.dryRun()) {
                return new ApplyReport(true, "needs-apply", artifacts,
                        List.<String>of(output.toString()), List.<String>of(), warnings);
            }
            Path tmp = Files.createTempFile(output.getParent(), "nop-jar-patch-apply-", ".tmp");
            try {
                Files.move(staged, tmp, StandardCopyOption.REPLACE_EXISTING);
                try {
                    Files.move(tmp, output, StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                    Files.move(tmp, output, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            return new ApplyReport(false, "applied", artifacts, List.<String>of(),
                    List.<String>of(output.toString()), warnings);
        } finally {
            Files.deleteIfExists(staged);
        }
    }

    /**
     * §7.4 post-order materialization: nested child artifacts are rebuilt
     * first (against their base entry extracted from {@code baseFile}); the
     * rebuilt bytes are verified against the parent's nested op digests and
     * then embedded into the parent splice.
     */
    private Path materialize(PatchContainer container, Artifact artifact, Path baseFile,
            List<Map<String, Object>> warnings) throws IOException {
        Map<String, byte[]> nestedChildren = new LinkedHashMap<>();
        Map<String, Artifact> byId = new LinkedHashMap<>();
        for (Artifact a : container.manifest().artifacts())
            byId.put(a.id(), a);
        for (Op op : artifact.ops()) {
            if (!"nested".equals(op.op()))
                continue;
            Artifact child = byId.get(op.artifactId());
            Path childBase = extractEntry(baseFile, op.path());
            Path childStaged;
            try {
                childStaged = materialize(container, child, childBase, warnings);
                try {
                    byte[] childBytes = Files.readAllBytes(childStaged);
                    String childSha = io.nop.jarpatch.core.digest.LogicalDigester
                            .bytesToHex(io.nop.jarpatch.core.digest.LogicalDigester
                                    .sha256().digest(childBytes));
                    if (!childSha.equals(op.target().raw()))
                        throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                                "materialized child bytes differ from nested op target")
                                .param("child", child.id()).param("expected", op.target().raw())
                                .param("actual", childSha);
                    String childLogical = Logical.of(new JarScanner().scan(childStaged));
                    if (!childLogical.equals(child.target().logical()))
                        throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                                "materialized child logical differs from target")
                                .param("child", child.id());
                    nestedChildren.put(op.path(), childBytes);
                } finally {
                    Files.deleteIfExists(childStaged);
                }
            } finally {
                Files.deleteIfExists(childBase);
            }
        }
        return JarSplicer.splice(baseFile, artifact.ops(), container.blobs()::get,
                nestedChildren);
    }

    private static Path extractEntry(Path jar, String entryPath) throws IOException {
        Path out = Files.createTempFile("njp-applier-child-", ".jar");
        try (var zf = new java.util.zip.ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            var ze = zf.getEntry(entryPath);
            if (ze == null)
                throw new JarPatchException(JarPatchErrors.MANIFEST_INVARIANT,
                        "nested base entry missing").param("path", entryPath);
            try (InputStream in = zf.getInputStream(ze)) {
                Files.copy(in, out, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            Files.deleteIfExists(out);
            throw e;
        }
        return out;
    }

    private ApplyState determine(Artifact artifact, String currentLogical, String currentRaw,
            Mode mode) {
        EntryRef base = artifact.base();
        EntryRef target = artifact.target();
        if (base == null)
            return ApplyState.NEW;
        if (currentLogical.equals(target.logical()))
            if (mode == Mode.EXACT && !currentRaw.equals(target.raw()))
                return ApplyState.CONFLICT_EXACT;
            else
                return ApplyState.ALREADY_APPLIED;
        if (currentLogical.equals(base.logical()))
            if (mode == Mode.EXACT && !currentRaw.equals(base.raw()))
                return ApplyState.BASE_REBUILT;
            else
                return ApplyState.NEEDS_APPLY;
        if (currentRaw.equals(base.raw()))
            return ApplyState.NEEDS_APPLY;
        return ApplyState.CONFLICT;
    }

    private static JarPatchException conflict(Artifact a, String logical, String raw) {
        return new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                "current jar matches neither base nor target")
                .param("artifact", a.id()).param("currentLogical", logical)
                .param("currentRaw", raw);
    }

    private static String sha(Path p) throws IOException {
        return io.nop.jarpatch.core.digest.LogicalDigester.bytesToHex(
                io.nop.jarpatch.core.digest.LogicalDigester.sha256()
                        .digest(Files.readAllBytes(p)));
    }

    private static final class Logical {
        static String of(ContainerView v) {
            return io.nop.jarpatch.core.digest.LogicalDigester.containerLogical(v);
        }
    }
}
