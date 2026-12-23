package io.nop.jarpatch.core.applier;

import io.nop.jarpatch.core.JarPatchErrors;
import io.nop.jarpatch.core.JarPatchException;
import io.nop.jarpatch.core.container.JarPatchContainerReader;
import io.nop.jarpatch.core.container.JarPatchContainerReader.PatchContainer;
import io.nop.jarpatch.core.manifest.Artifact;
import io.nop.jarpatch.core.manifest.EntryRef;
import io.nop.jarpatch.core.scanner.ContainerView;
import io.nop.jarpatch.core.scanner.JarScanner;
import io.nop.jarpatch.core.splice.JarSplicer;

import java.io.IOException;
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
        if (container.manifest().artifacts().size() != 1)
            throw new JarPatchException(JarPatchErrors.SCHEMA_INVALID,
                    "single-artifact apply requires exactly one artifact");
        Artifact artifact = container.manifest().artifacts().get(0);

        ContainerView current = new JarScanner().scan(base);
        String currentLogical = Logical.of(current);
        String currentRaw = current.fileRawSha256();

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

        // §7.4 rebuild via the splice profile (same path the replay uses)
        Path staged = JarSplicer.splice(base, artifact.ops(), container.blobs()::get);
        try {
            // §7.9 post-verification
            ContainerView stagedView = new JarScanner().scan(staged);
            String stagedLogical = Logical.of(stagedView);
            if (!stagedLogical.equals(artifact.target().logical()))
                throw new JarPatchException(JarPatchErrors.DIGEST_MISMATCH,
                        "rebuilt logical differs from target")
                        .param("expected", artifact.target().logical())
                        .param("actual", stagedLogical);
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
