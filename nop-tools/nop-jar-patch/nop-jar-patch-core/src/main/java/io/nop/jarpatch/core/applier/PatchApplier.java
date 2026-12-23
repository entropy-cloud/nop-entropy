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
        return applySet(patch, base, null, output, options);
    }

    /**
     * Multi-artifact apply (design §7.1, Wave 4 WI32): with {@code baseDir} and
     * {@code outputDir} non-null, every artifact in the manifest is resolved as
     * {@code baseDir/<path>} → {@code outputDir/<path>}; all outputs must not
     * exist (overwrite lands with journal, plan 2667 Phase 2). A pre-lock
     * ownership table validates path exclusivity before any file is created.
     */
    public ApplyReport applySet(Path patch, Path base, Path baseDir, Path outputOrDir,
            Options options) throws IOException {
        boolean single = baseDir == null;
        PatchContainer container = new JarPatchContainerReader().read(patch);
        var manifest = container.manifest();
        List<Artifact> artifacts = manifest.artifacts();

        // §7.3 ownership table (pre-lock): no file created on conflict
        Path root = single ? outputOrDir.getParent() : outputOrDir;
        List<String> paths = new ArrayList<>();
        for (Artifact a : artifacts)
            if (a.parent() == null)
                paths.add(a.path());
        OwnershipTable.validate(root, paths);

        List<Map<String, Object>> artifactReports = new ArrayList<>();
        List<Map<String, Object>> warnings = new ArrayList<>();
        List<String> wouldWrite = new ArrayList<>();
        List<String> written = new ArrayList<>();
        boolean anyConflict = false;
        boolean anyNeeds = false;

        // per-artifact state determination first (all-or-nothing pre-check)
        // only root artifacts (parent == null) are independently mapped;
        // nested children are handled by materialize() inside the parent rebuild
        record Mapping(Artifact artifact, Path baseFile, Path outputFile,
                ContainerView currentView, String currentLogical, String currentRaw,
                ApplyState state) {
        }
        List<Mapping> mappings = new ArrayList<>();
        for (Artifact a : artifacts) {
            if (a.parent() != null)
                continue; // nested children handled by materialize()
            Path bf = single ? base : baseDir.resolve(a.path());
            Path of = single ? outputOrDir : outputOrDir.resolve(a.path());
            if (Files.exists(of))
                throw new JarPatchException(JarPatchErrors.OUTPUT_EXISTS,
                        "output already exists").param("path", of.toString());
            if (!Files.exists(bf))
                if (a.base() != null)
                    throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                            "base jar missing").param("artifact", a.id())
                            .param("path", bf.toString());
            ContainerView cur = new JarScanner().scan(bf);
            String cLogical = Logical.of(cur);
            String cRaw = cur.fileRawSha256();
            ApplyState st = determine(a, cLogical, cRaw, options.mode());
            mappings.add(new Mapping(a, bf, of, cur, cLogical, cRaw, st));
            if (st == ApplyState.CONFLICT || st == ApplyState.CONFLICT_EXACT
                    || st == ApplyState.BASE_REBUILT) {
                anyConflict = true;
                artifactReports.add(Map.of("id", a.id(),
                        "state", st.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-')));
            } else if (st == ApplyState.NEEDS_APPLY || st == ApplyState.NEW) {
                anyNeeds = true;
                artifactReports.add(Map.of("id", a.id(), "state",
                        st == ApplyState.NEW ? "new" : "needs-apply"));
            } else {
                artifactReports.add(Map.of("id", a.id(), "state", "already-applied"));
            }
        }
        if (anyConflict) {
            // throw the first specific conflict error (§7.2)
            for (Mapping m : mappings) {
                if (m.state() == ApplyState.CONFLICT) {
                    throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                            "current jar matches neither base nor target")
                            .param("artifact", m.artifact().id());
                }
                if (m.state() == ApplyState.CONFLICT_EXACT)
                    throw new JarPatchException(JarPatchErrors.TARGET_RAW_MISMATCH,
                            "logical match but raw differs in exact mode (CONFLICT_EXACT)")
                            .param("artifact", m.artifact().id());
                if (m.state() == ApplyState.BASE_REBUILT)
                    throw new JarPatchException(JarPatchErrors.BASE_REBUILT,
                            "base bytes differ from declared base.raw in exact mode")
                            .param("artifact", m.artifact().id());
            }
        }

        if (!anyNeeds) {
            return new ApplyReport(options.dryRun(), "already-applied", artifactReports,
                    java.util.Collections.<String>emptyList(),
                    java.util.Collections.<String>emptyList(), warnings);
        }

        // rebuild each artifact (nested children materialize inside materialize)
        List<Path> staged = new ArrayList<>();
        List<Path> stagedTargets = new ArrayList<>();
        try {
            for (Mapping m : mappings) {
                if (m.state() == ApplyState.ALREADY_APPLIED) {
                    stagedTargets.add(null);
                    staged.add(null);
                    continue;
                }
                Path s = materialize(container, m.artifact(), m.baseFile(), warnings);
                // §7.9 post-verification
                ContainerView sv = new JarScanner().scan(s);
                String sLogical = Logical.of(sv);
                if (!sLogical.equals(m.artifact().target().logical()))
                    throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                            "rebuilt logical differs from target")
                            .param("artifact", m.artifact().id());
                String sRaw = sha(s);
                if (options.mode() == Mode.EXACT && !sRaw.equals(m.artifact().target().raw()))
                    throw new JarPatchException(JarPatchErrors.TARGET_RAW_MISMATCH,
                            "rebuilt raw differs from target.raw in exact mode")
                            .param("artifact", m.artifact().id());
                staged.add(s);
                stagedTargets.add(m.outputFile());
                wouldWrite.add(m.outputFile().toString());
            }

            // commit strategy injection: dry-run records, real run commits
            if (options.dryRun()) {
                return new ApplyReport(true, "needs-apply", artifactReports,
                        wouldWrite, java.util.Collections.<String>emptyList(), warnings);
            }
            for (int i = 0; i < staged.size(); i++) {
                Path s = staged.get(i);
                Path target = stagedTargets.get(i);
                if (s == null)
                    continue;
                Files.createDirectories(target.getParent());
                Path tmp = Files.createTempFile(target.getParent(), "njp-", ".tmp");
                try {
                    Files.move(s, tmp, StandardCopyOption.REPLACE_EXISTING);
                    try {
                        Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE);
                    } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
                    }
                } finally {
                    Files.deleteIfExists(tmp);
                }
                written.add(target.toString());
            }
            return new ApplyReport(false, "applied", artifactReports,
                    java.util.Collections.<String>emptyList(), written, warnings);
        } finally {
            for (Path s : staged)
                if (s != null)
                    Files.deleteIfExists(s);
        }
    }

    /**
     * Applies {@code patch} with {@code base} as the declared base jar and
     * {@code output} as the destination. Output must not exist (overwrite
     * semantics land in Wave 4).
     */
    @SuppressWarnings("unused")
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
