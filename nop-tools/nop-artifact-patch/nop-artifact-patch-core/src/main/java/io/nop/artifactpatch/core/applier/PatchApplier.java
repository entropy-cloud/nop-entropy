package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.manifest.Artifact;
import io.nop.artifactpatch.core.manifest.EntryRef;
import io.nop.artifactpatch.core.manifest.Op;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import io.nop.artifactpatch.core.splice.JarSplicer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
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

    public record Options(Mode mode, boolean dryRun, boolean allowMixed) {
        public Options(Mode mode, boolean dryRun) {
            this(mode, dryRun, false);
        }

        public Options(Mode mode, boolean dryRun, boolean allowMixed) {
            this.mode = mode;
            this.dryRun = dryRun;
            this.allowMixed = allowMixed;
        }

        public static Options logical() {
            return new Options(Mode.LOGICAL, false);
        }

        public static Options exact() {
            return new Options(Mode.EXACT, false);
        }

        public static Options dryRun(Mode mode) {
            return new Options(mode, true, false);
        }

        public static Options dryRunMixed(Mode mode) {
            return new Options(mode, true, true);
        }
    }

    /**
     * Applies {@code patch} with {@code base} as the declared base jar and
     * {@code output} as the destination. Output must not exist (overwrite
     * semantics land in Wave 4).
     */
    public ApplyReport applySingle(Path patch, Path base, Path output, Options options)
            throws IOException {
        return applySet(patch, base, null, output, options, false);
    }

    /**
     * Multi-artifact apply (design §7.1, Wave 4 WI32): with {@code baseDir} and
     * {@code outputDir} non-null, every artifact in the manifest is resolved as
     * {@code baseDir/<path>} → {@code outputDir/<path>}; all outputs must not
     * exist (overwrite lands with journal, plan 2667 Phase 2). A pre-lock
     * ownership table validates path exclusivity before any file is created.
     */
    public ApplyReport applySet(Path patch, Path base, Path baseDir, Path outputOrDir,
            Options options, boolean inPlace) throws IOException {
        boolean single = baseDir == null;
        try (ArtifactPatchContainerReader.PatchContainer container = new ArtifactPatchContainerReader().read(patch)) {
            return applySetLocked(patch, base, baseDir, outputOrDir, options, inPlace,
                    single, container);
        }
    }

    private ApplyReport applySetLocked(Path patch, Path base, Path baseDir, Path outputOrDir,
            Options options, boolean inPlace, boolean single, ArtifactPatchContainerReader.PatchContainer container)
            throws IOException {
        var manifest = container.manifest();
        List<Artifact> artifacts = manifest.artifacts();
        // §7.3 ownership table (pre-lock): no file created on conflict
        Path root = single ? (inPlace ? base.getParent() : outputOrDir.getParent())
                : outputOrDir;
        List<String> paths = new ArrayList<>();
        for (Artifact a : artifacts)
            if (a.parent() == null)
                paths.add(a.path());
        OwnershipTable.validate(root, paths);

        // §7.3-8 lock acquisition moved AFTER trust+state checks (errors before
        // this point don't need lock cleanup)
        // §7.3-7 trust pre-check via TrustPolicy (single judgment point)
        boolean hasSig = container.signatureBytes() != null;
        var trustInput = new io.nop.artifactpatch.core.sign.TrustPolicy.Input(
                hasSig, null,
                java.util.List.<java.security.PublicKey>of(),
                null, null, false, false, inPlace);
        var trustResult = io.nop.artifactpatch.core.sign.TrustPolicy.evaluate(trustInput, io.nop.artifactpatch.core.digest.LogicalDigester.bytesToHex(io.nop.artifactpatch.core.digest.LogicalDigester.sha256()
                                .digest(container.manifestBytes())), manifest.targetSet().digest());
        if (trustResult.decision() == io.nop.artifactpatch.core.sign.TrustPolicy.Decision.UNTRUSTED)
            throw new ArtifactPatchException(trustResult.code(), trustResult.message());

        // §7.1 dir container dispatch (plan 2669 Phase 2): a single kind:dir
        // root artifact self-describes a directory container; baseDir is the
        // unpacked application tree and the apply materializes recursively
        Artifact firstRoot = artifacts.stream().filter(Artifact::isRoot).findFirst()
                .orElse(artifacts.get(0));
        if ("dir".equals(firstRoot.kind())) {
            if (baseDir == null)
                throw new ArtifactPatchException(ArtifactPatchErrors.SCHEMA_INVALID,
                        "kind dir container requires --base-dir");
            return new DirPatchApplier().applyDir(container, baseDir, outputOrDir,
                    options, inPlace);
        }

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
                throw new ArtifactPatchException(ArtifactPatchErrors.OUTPUT_EXISTS,
                        "output already exists").param("path", of.toString());
            if (!Files.exists(bf))
                if (a.base() != null)
                    throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                            "base jar missing").param("artifact", a.id())
                            .param("path", bf.toString());

            // §7.6 in-place checks: symlink rejection and self-patch detection
            if (inPlace) {
                if (Files.isSymbolicLink(bf))
                    throw new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID,
                            "in-place target is a symbolic link").param("path", bf.toString());
                try {
                    var codeSource = Paths.get(PatchApplier.class.getProtectionDomain()
                            .getCodeSource().getLocation().toURI());
                    if (Files.exists(codeSource) && Files.isSameFile(bf, codeSource))
                        throw new ArtifactPatchException(ArtifactPatchErrors.SELF_PATCH,
                                "in-place target is this tool's own code source")
                                .param("path", bf.toString());
                } catch (java.net.URISyntaxException ignored) {
                    // cannot resolve; skip self-patch check
                } catch (IOException ignored) {
                    // isSameFile throws if paths don't match; skip
                }
            }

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
                    throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                            "current jar matches neither base nor target")
                            .param("artifact", m.artifact().id());
                }
                if (m.state() == ApplyState.CONFLICT_EXACT)
                    throw new ArtifactPatchException(ArtifactPatchErrors.TARGET_RAW_MISMATCH,
                            "logical match but raw differs in exact mode (CONFLICT_EXACT)")
                            .param("artifact", m.artifact().id());
                if (m.state() == ApplyState.BASE_REBUILT)
                    throw new ArtifactPatchException(ArtifactPatchErrors.BASE_REBUILT,
                            "base bytes differ from declared base.raw in exact mode")
                            .param("artifact", m.artifact().id());
            }
        }

        // §7.8 --allow-mixed: reject mixed state without the flag
        boolean hasApplied = false;
        boolean hasPending = false;
        for (Mapping m : mappings) {
            if (m.state() == ApplyState.ALREADY_APPLIED) hasApplied = true;
            if (m.state() == ApplyState.NEEDS_APPLY || m.state() == ApplyState.NEW) hasPending = true;
        }
        if (hasApplied && hasPending && !options.allowMixed())
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "mixed state detected (some already-applied, some needs-apply); "
                            + "use --allow-mixed to continue");

        if (!anyNeeds) {
            return new ApplyReport(options.dryRun(), "already-applied", artifactReports,
                    java.util.Collections.<String>emptyList(),
                    java.util.Collections.<String>emptyList(), warnings);
        }

        // §7.3-8 lock acquisition (after trust+state checks pass)
        FileLockGuard lockGuard = options.dryRun() ? null : FileLockGuard.acquire(root);
        String runId = "run-" + System.nanoTime();

        // §7.5 journal (real apply only; dry-run skips)
        Path controlDir = root.resolve(OwnershipTable.CONTROL_DIR);
        Path journalPath = controlDir.resolve("journal-" + runId + ".jsonl");
        RecoveryJournal journal = new RecoveryJournal(journalPath);

        if (!options.dryRun()) {
            journal.writeHeader(RecoveryJournal.header(runId,
                    manifest.baseSet().digest(), manifest.targetSet().digest(),
                    sha(base)));
            for (var m : mappings) {
                if (m.state() != ApplyState.ALREADY_APPLIED)
                    journal.appendRecord(RecoveryJournal.record(runId, "resource",
                            RecoveryJournal.PLANNED, "artifact", m.artifact().id(),
                            m.outputFile().toString(), m.currentRaw(),
                            m.artifact().target().raw()));
            }
        }

        // rebuild each artifact (nested children materialize inside materialize)
        List<Path> staged = new ArrayList<>();
        List<Path> stagedTargets = new ArrayList<>();
        try {
            for (var m : mappings) {
                if (m.state() == ApplyState.ALREADY_APPLIED) {
                    stagedTargets.add(null);
                    staged.add(null);
                    continue;
                }
                if (!options.dryRun())
                    journal.appendRecord(RecoveryJournal.record(runId, "resource",
                            RecoveryJournal.PREPARED, "artifact", m.artifact().id(),
                            m.outputFile().toString(), m.currentRaw(),
                            m.artifact().target().raw()));
                Path s = materialize(container, m.artifact(), m.baseFile(), warnings);
                // §7.9 post-verification
                ContainerView sv = new JarScanner().scan(s);
                String sLogical = Logical.of(sv);
                if (!sLogical.equals(m.artifact().target().logical()))
                    throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                            "rebuilt logical differs from target")
                            .param("artifact", m.artifact().id());
                // §7.4 rebuild layout re-validation (plan 2669 Phase 3): the
                // staged archive output must satisfy the same layout policy as
                // create (lib-root STORED etc.); violation → NJP-LAYOUT-INVALID
                io.nop.artifactpatch.core.layout.SpringBootLayouts.validateRebuilt(sv);
                String sRaw = sha(s);
                if (options.mode() == Mode.EXACT && !sRaw.equals(m.artifact().target().raw()))
                    throw new ArtifactPatchException(ArtifactPatchErrors.TARGET_RAW_MISMATCH,
                            "rebuilt raw differs from target.raw in exact mode")
                            .param("artifact", m.artifact().id());

                // §7.5 backup + staging: only for real apply (dry-run skips)
                if (!options.dryRun()) {
                    Path backupDir = controlDir.resolve("backup").resolve(runId);
                    Files.createDirectories(backupDir);
                    Path backupFile = backupDir.resolve(m.artifact().id() + ".bak");
                    if (Files.exists(m.baseFile()))
                        Files.copy(m.baseFile(), backupFile, StandardCopyOption.REPLACE_EXISTING);

                    Path stagingDir = controlDir.resolve("staging").resolve(runId);
                    Files.createDirectories(stagingDir);
                    Path stagingFile = stagingDir.resolve(m.artifact().id() + ".staged");
                    Files.copy(s, stagingFile, StandardCopyOption.REPLACE_EXISTING);
                }

                staged.add(s);
                stagedTargets.add(m.outputFile());
                wouldWrite.add(m.outputFile().toString());
            }

            // commit strategy injection: dry-run records, real run commits
            if (options.dryRun()) {
                if (lockGuard != null) lockGuard.close();
                return new ApplyReport(true, "needs-apply", artifactReports,
                        wouldWrite, java.util.Collections.<String>emptyList(), warnings);
            }
            // §7.5 commit: COMMITTING → commit → COMMITTED per artifact, then sidecar
            for (int i = 0; i < staged.size(); i++) {
                Path s = staged.get(i);
                Path target = stagedTargets.get(i);
                if (s == null)
                    continue;
                var m = mappings.get(i);
                journal.appendRecord(RecoveryJournal.record(runId, "resource",
                        RecoveryJournal.COMMITTING, "artifact", m.artifact().id(),
                        target.toString(), m.currentRaw(), m.artifact().target().raw()));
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
                journal.appendRecord(RecoveryJournal.record(runId, "resource",
                        RecoveryJournal.COMMITTED, "artifact", m.artifact().id(),
                        target.toString(), m.currentRaw(), m.artifact().target().raw()));
                written.add(target.toString());
            }

            // §7.7 sidecar update for committed artifacts
            for (int i = 0; i < staged.size(); i++) {
                Path target = stagedTargets.get(i);
                if (target != null && Files.exists(target))
                    updateSidecars(target, runId, journal);
            }

            // §7.5 FINISHED terminal state, then cleanup
            journal.appendRecord(RecoveryJournal.record(runId, "resource",
                    RecoveryJournal.FINISHED, "artifact", "root", "", null, null));
            Files.deleteIfExists(journalPath);
            if (lockGuard != null) lockGuard.close();
            return new ApplyReport(false, "applied", artifactReports,
                    java.util.Collections.<String>emptyList(), written, warnings);
        } finally {
            if (lockGuard != null) lockGuard.close();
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
    /** §7.7 sidecar update: recompute .sha256/.sha1/.md5 digests for the artifact. */
    private void updateSidecars(Path artifact, String runId, RecoveryJournal journal)
            throws IOException {
        for (String suf : OwnershipTable.SIDECAR_SUFFIXES) {
            Path sidecar = artifact.resolveSibling(artifact.getFileName() + suf);
            if (!Files.exists(sidecar))
                continue;
            String algo = suf.equals(".sha256") ? "SHA-256"
                    : suf.equals(".sha1") ? "SHA-1" : "MD5";
            java.security.MessageDigest md;
            try {
                md = java.security.MessageDigest.getInstance(algo);
            } catch (java.security.NoSuchAlgorithmException e) {
                throw new ArtifactPatchException(ArtifactPatchErrors.IO_FAILED,
                        "algorithm unavailable: " + algo, e);
            }
            try (InputStream in = Files.newInputStream(artifact)) {
                byte[] buf = new byte[1 << 16];
                int r;
                while ((r = in.read(buf)) != -1)
                    md.update(buf, 0, r);
            }
            byte[] digest = md.digest();
            StringBuilder hex = new StringBuilder();
            for (byte b : digest) hex.append(String.format("%02x", b));
            Files.writeString(sidecar, hex + "\n", StandardCharsets.UTF_8);
        }
    }

    /**
     * §7.4 post-order materialization: nested child artifacts are rebuilt
     * first (against their base entry extracted from {@code baseFile}); the
     * rebuilt bytes are verified against the parent's nested op digests and
     * then embedded into the parent splice.
     */
    private Path materialize(ArtifactPatchContainerReader.PatchContainer container, Artifact artifact, Path baseFile,
            List<Map<String, Object>> warnings) throws IOException {
        Map<String, Path> nestedChildren = new LinkedHashMap<>();
        Map<String, Artifact> byId = new LinkedHashMap<>();
        for (Artifact a : container.manifest().artifacts())
            byId.put(a.id(), a);
        List<Path> childStaged = new ArrayList<>();
        try {
            for (Op op : artifact.ops()) {
                if (!"nested".equals(op.op()))
                    continue;
                Artifact child = byId.get(op.artifactId());
                Path childStagedFile;
                if (op.base() == null) {
                    // base-less child (added nested archive): deterministic
                    // empty-base replay, same primitive the dir side uses
                    childStagedFile = DirPatchApplier.materializeNew(child.ops(),
                            container.blobStore()::opener, byId);
                    childStaged.add(childStagedFile);
                } else {
                    Path childBase = extractEntry(baseFile, op.path());
                    try {
                        childStagedFile = materialize(container, child, childBase,
                                warnings);
                        childStaged.add(childStagedFile);
                    } finally {
                        Files.deleteIfExists(childBase);
                    }
                }
                String childSha = sha(childStagedFile);
                if (!childSha.equals(op.target().raw()))
                    throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                            "materialized child bytes differ from nested op target")
                            .param("child", child.id()).param("expected", op.target().raw())
                            .param("actual", childSha);
                String childLogical = Logical.of(new JarScanner().scan(childStagedFile));
                if (!childLogical.equals(child.target().logical()))
                    throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                            "materialized child logical differs from target")
                            .param("child", child.id());
                // §7.4 rebuild layout re-validation (plan 2669 Phase 3):
                // nested child archives are archive artifacts too
                io.nop.artifactpatch.core.layout.SpringBootLayouts.validateRebuilt(new JarScanner().scan(childStagedFile));
                nestedChildren.put(op.path(), childStagedFile);
            }
            return JarSplicer.spliceStreamingFiles(baseFile, artifact.ops(),
                    container.blobStore()::opener, nestedChildren,
                    io.nop.artifactpatch.core.layout.SpringBootLayouts.enforcementLibRoots(artifact.targetLayout()),
                    false);
        } finally {
            for (Path p : childStaged)
                Files.deleteIfExists(p);
        }
    }

    private static Path extractEntry(Path jar, String entryPath) throws IOException {
        Path out = Files.createTempFile("njp-applier-child-", ".jar");
        try (var zf = new java.util.zip.ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            var ze = zf.getEntry(entryPath);
            if (ze == null)
                throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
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

    private static ArtifactPatchException conflict(Artifact a, String logical, String raw) {
        return new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                "current jar matches neither base nor target")
                .param("artifact", a.id()).param("currentLogical", logical)
                .param("currentRaw", raw);
    }

    private static String sha(Path p) throws IOException {
        java.security.MessageDigest md = io.nop.artifactpatch.core.digest.LogicalDigester.sha256();
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                md.update(buf, 0, r);
        }
        return io.nop.artifactpatch.core.digest.LogicalDigester.bytesToHex(md.digest());
    }

    private static final class Logical {
        static String of(ContainerView v) {
            return io.nop.artifactpatch.core.digest.LogicalDigester.containerLogical(v);
        }
    }
}
