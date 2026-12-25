package io.nop.artifactpatch.core.applier;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.PatchApplier.Mode;
import io.nop.artifactpatch.core.applier.PatchApplier.Options;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.dir.DirLogicalDigester;
import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.json.CanonicalJson;
import io.nop.artifactpatch.core.manifest.Artifact;
import io.nop.artifactpatch.core.manifest.Op;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import io.nop.artifactpatch.core.splice.JarSplicer;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFileAttributes;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Directory container apply (design §3.7/§7.1/§7.4, plan 2669 Phase 2).
 * The manifest self-describes a single {@code kind: dir} root; the base is an
 * unpacked application tree and the apply materializes recursively into a
 * staging tree, then commits atomically: output mode swaps the whole staging
 * tree into place (single journaled resource); in-place mode commits per
 * changed file through the Wave 4 journal/lock/backup flow (§7.4/§7.5).
 * Nested archives inside the tree go through the archive rebuild path.
 * Permission preservation (§7.4): replaced/unchanged files keep the base
 * file's POSIX permissions; new files get default permissions; on platforms
 * without {@link PosixFileAttributeView} (e.g. Windows) this is a documented
 * no-op adjudication.
 */
public final class DirPatchApplier {

    /**
     * Applies a dir-container patch. {@code baseDir} is the unpacked base tree
     * (must exist unless the root artifact is NEW); in output mode
     * {@code outputOrDir} is the output tree (must not exist); in-place mode
     * applies into {@code baseDir} itself.
     */
    public ApplyReport applyDir(ArtifactPatchContainerReader.PatchContainer container, Path baseDir, Path outputOrDir,
            Options options, boolean inPlace) throws IOException {
        var manifest = container.manifest();
        Artifact root = manifest.artifacts().stream()
                .filter(Artifact::isRoot).findFirst()
                .orElseThrow(() -> new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                        "dir container without a root artifact"));
        Map<String, Artifact> byId = new LinkedHashMap<>();
        for (Artifact a : manifest.artifacts())
            byId.put(a.id(), a);

        boolean isNew = root.base() == null;
        boolean baseExists = Files.isDirectory(baseDir);
        if (!baseExists && !isNew)
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "base directory missing").param("artifact", root.id())
                    .param("path", baseDir.toString());
        if (inPlace && !baseExists)
            throw new ArtifactPatchException(ArtifactPatchErrors.LAYOUT_INVALID,
                    "in-place target is not an existing directory")
                    .param("path", baseDir.toString());

        Path outputDir = inPlace ? baseDir : outputOrDir;
        if (!inPlace && Files.exists(outputDir))
            throw new ArtifactPatchException(ArtifactPatchErrors.OUTPUT_EXISTS,
                    "output directory already exists").param("path", outputDir.toString());

        // §7.2 state determination on the actual tree identity
        String currentLogical = null;
        String currentRaw = null;
        if (baseExists) {
            List<DirLogicalDigester.DirIdEntry> ids = new DirScanner().scanIdentity(baseDir);
            currentLogical = DirLogicalDigester.dirLogical(ids);
            currentRaw = DirLogicalDigester.dirRaw(ids);
        }
        ApplyState st = baseExists
                ? determine(root, currentLogical, currentRaw, options.mode())
                : ApplyState.NEW;
        List<Map<String, Object>> artifactReports = new ArrayList<>();
        switch (st) {
            case ALREADY_APPLIED -> {
                artifactReports.add(Map.of("id", root.id(), "state", "already-applied"));
                return new ApplyReport(options.dryRun(), "already-applied",
                        artifactReports, List.of(), List.of(), List.of());
            }
            case CONFLICT -> throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "current dir matches neither base nor target")
                    .param("artifact", root.id());
            case CONFLICT_EXACT -> throw new ArtifactPatchException(
                    ArtifactPatchErrors.TARGET_RAW_MISMATCH,
                    "logical match but raw differs in exact mode (CONFLICT_EXACT)")
                    .param("artifact", root.id());
            case BASE_REBUILT -> throw new ArtifactPatchException(ArtifactPatchErrors.BASE_REBUILT,
                    "base bytes differ from declared base.raw in exact mode")
                    .param("artifact", root.id());
            default -> artifactReports.add(Map.of("id", root.id(), "state",
                    st == ApplyState.NEW ? "new" : "needs-apply"));
        }

        // §7.3 ownership table (pre-lock, no file creation)
        Path rootDir = inPlace ? baseDir : outputDir.getParent();
        OwnershipTable.validate(rootDir, List.of(outputDir.getFileName().toString()));

        List<String> wouldWrite = List.of(outputDir.toString());
        this.currentRunId = runId();
        Path staging = options.dryRun()
                ? Files.createTempDirectory("njp-dir-dryrun-")
                : controlDir(rootDir).resolve("staging").resolve(currentRunId).resolve("tree");
        try {
            buildStaging(container, root, byId, baseExists ? baseDir : null, staging);

            // §7.4 post-verification: rescan identity must equal the target
            List<DirLogicalDigester.DirIdEntry> stagedIds =
                    new DirScanner().scanIdentity(staging);
            String stagedLogical = DirLogicalDigester.dirLogical(stagedIds);
            String stagedRaw = DirLogicalDigester.dirRaw(stagedIds);
            if (!stagedLogical.equals(root.target().logical()))
                throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                        "rebuilt dir logical differs from target")
                        .param("artifact", root.id());
            if (options.mode() == Mode.EXACT && !stagedRaw.equals(root.target().raw()))
                throw new ArtifactPatchException(ArtifactPatchErrors.TARGET_RAW_MISMATCH,
                        "rebuilt dir raw differs from target.raw in exact mode")
                        .param("artifact", root.id());

            if (options.dryRun()) {
                deleteTree(staging);
                return new ApplyReport(true, "needs-apply", artifactReports,
                        wouldWrite, List.of(), List.of());
            }

            try (FileLockGuard ignored = FileLockGuard.acquire(rootDir)) {
                RecoveryJournal journal = new RecoveryJournal(controlDir(rootDir)
                        .resolve("journal-" + currentRunId + ".jsonl"));
                journal.writeHeader(RecoveryJournal.header(currentRunId,
                        manifest.baseSet().digest(), manifest.targetSet().digest(),
                        preSnapshotDigest(baseExists ? baseDir : null, root.ops())));
                List<String> written = inPlace
                        ? commitPerFile(journal, container, root, byId, baseDir, staging)
                        : commitTreeSwap(journal, root, staging, outputDir);
                journal.appendRecord(RecoveryJournal.record(currentRunId, "resource",
                        RecoveryJournal.FINISHED, "artifact", "root", "", null, null));
                Files.deleteIfExists(journal.file());
                cleanupRun(controlDir(rootDir), currentRunId);
                return new ApplyReport(false, "applied", artifactReports,
                        List.of(), written, List.of());
            }
        } finally {
            if (options.dryRun())
                deleteTree(staging);
        }
    }

    // ------------------------------------------------------------------
    // commit strategies
    // ------------------------------------------------------------------

    /**
     * Merge workspace staging (design §12.1-2/3): stages the dir container's
     * ops onto a fresh temp-directory copy of {@code baseDir} (post-order
     * rebuild for nested child archives included) and verifies the staged
     * tree against the root target identity. The caller owns cleanup of the
     * returned directory.
     */
    public Path stageTree(ArtifactPatchContainerReader.PatchContainer container, Path baseDir) throws IOException {
        var manifest = container.manifest();
        Artifact root = manifest.artifacts().stream()
                .filter(Artifact::isRoot).findFirst()
                .orElseThrow(() -> new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                        "dir container without a root artifact"));
        if (!"dir".equals(root.kind()))
            throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                    "stageTree requires a kind dir root artifact")
                    .param("artifact", root.id());
        Map<String, Artifact> byId = new LinkedHashMap<>();
        for (Artifact a : manifest.artifacts())
            byId.put(a.id(), a);
        Path staging = Files.createTempDirectory("njp-merge-dir-stage-");
        buildStaging(container, root, byId,
                Files.isDirectory(baseDir) ? baseDir : null, staging);
        List<DirLogicalDigester.DirIdEntry> stagedIds =
                new DirScanner().scanIdentity(staging);
        if (!DirLogicalDigester.dirLogical(stagedIds).equals(root.target().logical()))
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "staged merge workspace logical differs from target")
                    .param("artifact", root.id());
        return staging;
    }

    /** Output mode: the staging tree is swapped into place as one resource. */
    private List<String> commitTreeSwap(RecoveryJournal journal, Artifact root,
            Path staging, Path outputDir) throws IOException {
        String run = currentRunId;
        journal.appendRecord(RecoveryJournal.record(run, "resource",
                RecoveryJournal.PLANNED, "artifact", root.id(),
                outputDir.toString(), null, root.target().raw()));
        journal.appendRecord(RecoveryJournal.record(run, "resource",
                RecoveryJournal.PREPARED, "artifact", root.id(),
                outputDir.toString(), null, root.target().raw()));
        journal.appendRecord(RecoveryJournal.record(run, "resource",
                RecoveryJournal.COMMITTING, "artifact", root.id(),
                outputDir.toString(), null, root.target().raw()));
        Files.createDirectories(outputDir.getParent());
        try {
            Files.move(staging, outputDir, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            Files.move(staging, outputDir, StandardCopyOption.REPLACE_EXISTING);
        }
        List<DirLogicalDigester.DirIdEntry> ids = new DirScanner().scanIdentity(outputDir);
        if (!DirLogicalDigester.dirLogical(ids).equals(root.target().logical()))
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "committed dir logical differs from target").param("artifact", root.id());
        journal.appendRecord(RecoveryJournal.record(run, "resource",
                RecoveryJournal.COMMITTED, "artifact", root.id(),
                outputDir.toString(), null, root.target().raw()));
        return List.of(outputDir.toString());
    }

    /**
     * In-place mode: per changed file, backup → journal COMMITTING → replace /
     * delete → verify → COMMITTED (§7.4/§7.5). Sidecars of changed files are
     * recomputed after the artifact commit (§7.7 update strategy, Wave 4
     * parity: the sidecar resource itself is not journaled).
     */
    private List<String> commitPerFile(RecoveryJournal journal, ArtifactPatchContainerReader.PatchContainer container,
            Artifact root, Map<String, Artifact> byId, Path baseDir, Path staging)
            throws IOException {
        String run = currentRunId;
        Path backupDir = controlDir(baseDir).resolve("backup").resolve(run);
        List<String> written = new ArrayList<>();
        List<String> changedPaths = new ArrayList<>();
        for (Op op : sortedByPath(root.ops()))
            changedPaths.add(op.path());

        for (Op op : sortedByPath(root.ops())) {
            Path finalFile = resolveInside(baseDir, op.path());
            String before = Files.exists(finalFile) ? shaPath(finalFile) : null;
            String after;
            if ("remove".equals(op.op())) {
                after = null;
            } else {
                Path stagedFile = resolveInside(staging, op.path());
                after = shaPath(stagedFile);
            }
            journal.appendRecord(RecoveryJournal.record(run, "resource",
                    RecoveryJournal.PLANNED, "artifact", op.path(),
                    finalFile.toString(), before, after));
            journal.appendRecord(RecoveryJournal.record(run, "resource",
                    RecoveryJournal.PREPARED, "artifact", op.path(),
                    finalFile.toString(), before, after));
            // backup the old bytes before the first irreversible transition
            if (before != null) {
                Path backup = backupDir.resolve(op.path() + ".bak");
                Files.createDirectories(backup.getParent());
                Files.copy(finalFile, backup, StandardCopyOption.REPLACE_EXISTING);
            }
            journal.appendRecord(RecoveryJournal.record(run, "resource",
                    RecoveryJournal.COMMITTING, "artifact", op.path(),
                    finalFile.toString(), before, after));
            if ("remove".equals(op.op())) {
                Files.deleteIfExists(finalFile);
                pruneEmptyDirs(baseDir, finalFile.getParent());
            } else {
                Files.createDirectories(finalFile.getParent());
                // replace keeps the existing file's permissions (write into the
                // existing inode where present; §7.4 permission preservation)
                Path stagedFile = resolveInside(staging, op.path());
                if (Files.exists(finalFile)) {
                    try (java.io.OutputStream out = Files.newOutputStream(finalFile)) {
                        Files.copy(stagedFile, out);
                    }
                } else
                    Files.copy(stagedFile, finalFile, StandardCopyOption.REPLACE_EXISTING);
            }
            String actual = Files.exists(finalFile) ? shaPath(finalFile) : null;
            if (!java.util.Objects.equals(actual, after))
                throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                        "committed file digest differs from journal after-state")
                        .param("path", op.path());
            journal.appendRecord(RecoveryJournal.record(run, "resource",
                    RecoveryJournal.COMMITTED, "artifact", op.path(),
                    finalFile.toString(), before, after));
            written.add(finalFile.toString());
        }

        // §7.7 sidecar update for changed files (existing sidecars only)
        for (String rel : changedPaths) {
            Path finalFile = resolveInside(baseDir, rel);
            if (!Files.exists(finalFile))
                continue;
            for (String suffix : OwnershipTable.SIDECAR_SUFFIXES) {
                Path sidecar = finalFile.resolveSibling(finalFile.getFileName() + suffix);
                if (!Files.exists(sidecar))
                    continue;
                Files.writeString(sidecar, sidecarDigest(finalFile, suffix) + "\n",
                        StandardCharsets.UTF_8);
            }
        }
        return written;
    }

    // ------------------------------------------------------------------
    // staging rebuild (§7.4 post-order)
    // ------------------------------------------------------------------

    private void buildStaging(ArtifactPatchContainerReader.PatchContainer container, Artifact root,
            Map<String, Artifact> byId, Path baseTree, Path staging) throws IOException {
        if (baseTree != null)
            copyTreePreservingPerms(baseTree, staging);
        for (Op op : sortedByPath(root.ops())) {
            Path dst = resolveInside(staging, op.path());
            switch (op.op()) {
                case "add", "replace" -> {
                    Files.createDirectories(dst.getParent());
                    try (java.io.OutputStream out = Files.newOutputStream(dst)) {
                        container.blobStore().copyTo(op.target().raw(), out);
                    }
                }
                case "remove" -> {
                    Files.deleteIfExists(dst);
                    pruneEmptyDirs(staging, dst.getParent());
                }
                case "nested" -> {
                    Artifact child = byId.get(op.artifactId());
                    if (child == null)
                        throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                                "nested op references unknown artifact")
                                .param("artifact", op.artifactId());
                    Path childFile = child.base() == null
                            ? materializeNew(child.ops(), container.blobStore()::opener, byId)
                            : materializeExisting(container, child,
                                    resolveInside(baseTree, op.path()), byId);
                    try {
                        verifyChild(child, op, childFile);
                        Files.createDirectories(dst.getParent());
                        Files.copy(childFile, dst, StandardCopyOption.REPLACE_EXISTING);
                    } finally {
                        Files.deleteIfExists(childFile);
                    }
                }
                default -> throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                        "unsupported op on dir artifact").param("op", op.op());
            }
        }
    }

    /** Verifies a materialized child file against the nested op / child digests. */
    private void verifyChild(Artifact child, Op op, Path childFile) throws IOException {
        String sha = shaPath(childFile);
        if (!sha.equals(op.target().raw()))
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "materialized child bytes differ from nested op target")
                    .param("child", child.id());
        String logical = LogicalDigester.containerLogical(new JarScanner().scan(childFile));
        if (!logical.equals(child.target().logical()))
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "materialized child logical differs from target")
                    .param("child", child.id());
    }

    /**
     * Materializes a child artifact that has a base archive: post-order
     * recursion for its nested ops, then splice against the base bytes
     * (mirrors {@code PatchApplier.materialize} semantics).
     */
    private Path materializeExisting(ArtifactPatchContainerReader.PatchContainer container, Artifact child,
            Path childBaseFile, Map<String, Artifact> byId) throws IOException {
        if (!Files.exists(childBaseFile))
            throw new ArtifactPatchException(ArtifactPatchErrors.DIGEST_MISMATCH,
                    "base nested archive missing").param("child", child.id())
                    .param("path", childBaseFile.toString());
        Map<String, Path> nestedChildren = new LinkedHashMap<>();
        List<Path> grandStaged = new ArrayList<>();
        try {
            for (Op op : child.ops()) {
                if (!"nested".equals(op.op()))
                    continue;
                Artifact grand = byId.get(op.artifactId());
                Path grandBase = extractEntry(childBaseFile, op.path());
                try {
                    Path staged = grand.base() == null
                            ? materializeNew(grand.ops(), container.blobStore()::opener, byId)
                            : materializeExisting(container, grand, grandBase, byId);
                    grandStaged.add(staged);
                    verifyChild(grand, op, staged);
                    nestedChildren.put(op.path(), staged);
                } finally {
                    Files.deleteIfExists(grandBase);
                }
            }
            Path spliced = JarSplicer.spliceStreamingFiles(childBaseFile, child.ops(),
                    container.blobStore()::opener, nestedChildren,
                    io.nop.artifactpatch.core.layout.SpringBootLayouts.enforcementLibRoots(child.targetLayout()),
                    false);
            // nested archives inside a dir container are archive artifacts:
            // §7.4 rebuild layout re-validation (plan 2669 Phase 3)
            io.nop.artifactpatch.core.layout.SpringBootLayouts.validateRebuilt(new io.nop.artifactpatch.core.scanner.JarScanner().scan(spliced));
            return spliced;
        } finally {
            for (Path p : grandStaged)
                Files.deleteIfExists(p);
        }
    }

    /**
     * Materializes a base-less (new) artifact tree onto an empty zip. This is
     * the deterministic replay the create side shares (creator/applier byte
     * equality for added archives); adds are written DEFLATED with the fixed
     * splice time, nested children recurse the same way.
     */
    public static Path materializeNew(List<Op> ops,
            Function<String, JarSplicer.StreamOpener> blobOpener,
            Map<String, Artifact> byId) throws IOException {
        Map<String, Path> nestedChildren = new LinkedHashMap<>();
        List<Path> grandStaged = new ArrayList<>();
        try {
            for (Op op : ops) {
                if (!"nested".equals(op.op()))
                    continue;
                Artifact grand = byId.get(op.artifactId());
                if (grand == null)
                    throw new ArtifactPatchException(ArtifactPatchErrors.MANIFEST_INVARIANT,
                            "nested op references unknown artifact")
                            .param("artifact", op.artifactId());
                Path grandFile = materializeNew(grand.ops(), blobOpener, byId);
                grandStaged.add(grandFile);
                nestedChildren.put(op.path(), grandFile);
            }
            return spliceEmptyBase(ops, blobOpener, nestedChildren);
        } finally {
            for (Path p : grandStaged)
                Files.deleteIfExists(p);
        }
    }

    private static Path spliceEmptyBase(List<Op> ops,
            Function<String, JarSplicer.StreamOpener> blobOpener,
            Map<String, Path> nestedChildren) throws IOException {
        Path emptyBase = Files.createTempFile("njp-empty-base-", ".zip");
        try {
            try (ZipOutputStream zos = new ZipOutputStream(
                    Files.newOutputStream(emptyBase), StandardCharsets.UTF_8)) {
                zos.finish();
            }
            return JarSplicer.spliceStreamingFiles(emptyBase, ops, blobOpener,
                    nestedChildren, List.of(), false);
        } finally {
            Files.deleteIfExists(emptyBase);
        }
    }

    private static Path extractEntry(Path jar, String entryPath) throws IOException {
        Path out = Files.createTempFile("njp-dir-applier-child-", ".jar");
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

    // ------------------------------------------------------------------
    // filesystem / identity helpers
    // ------------------------------------------------------------------

    private static ApplyState determine(Artifact artifact, String currentLogical,
            String currentRaw, Mode mode) {
        if (artifact.base() == null)
            return ApplyState.NEW;
        if (currentLogical.equals(artifact.target().logical()))
            return mode == Mode.EXACT && !currentRaw.equals(artifact.target().raw())
                    ? ApplyState.CONFLICT_EXACT : ApplyState.ALREADY_APPLIED;
        if (currentLogical.equals(artifact.base().logical()))
            return mode == Mode.EXACT && !currentRaw.equals(artifact.base().raw())
                    ? ApplyState.BASE_REBUILT : ApplyState.NEEDS_APPLY;
        if (currentRaw.equals(artifact.base().raw()))
            return ApplyState.NEEDS_APPLY;
        return ApplyState.CONFLICT;
    }

    /** Resolves {@code rel} under {@code root}, rejecting path escapes. */
    private static Path resolveInside(Path root, String rel) {
        Path p = root.resolve(rel);
        if (!p.normalize().startsWith(root.normalize()))
            throw new ArtifactPatchException(ArtifactPatchErrors.ENTRY_PATH_UNSAFE,
                    "path escapes directory").param("path", rel);
        return p;
    }

    private static List<Op> sortedByPath(List<Op> ops) {
        List<Op> out = new ArrayList<>(ops);
        out.sort((a, b) -> ContainerView.compareUtf8(a.path(), b.path()));
        return out;
    }

    /** Copies the base tree into staging, preserving POSIX permissions (§7.4). */
    private static void copyTreePreservingPerms(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path dst = to.resolve(from.relativize(p));
                if (Files.isDirectory(p)) {
                    Files.createDirectories(dst);
                } else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }

    /** Deletes empty parent directories up to (excluding) {@code root}. */
    static void pruneEmptyDirs(Path root, Path dir) throws IOException {
        Path cur = dir;
        while (cur != null && !cur.equals(root.normalize())) {
            if (!Files.isDirectory(cur))
                return;
            try (Stream<Path> s = Files.list(cur)) {
                if (s.findAny().isPresent())
                    return;
            }
            Files.deleteIfExists(cur);
            cur = cur.getParent();
        }
    }

    private static void deleteTree(Path dir) {
        try (Stream<Path> s = Files.walk(dir)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best-effort temp cleanup
                }
            });
        } catch (IOException ignored) {
            // same
        }
    }

    private static void cleanupRun(Path controlDir, String run) throws IOException {
        deleteTree(controlDir.resolve("staging").resolve(run));
        deleteTree(controlDir.resolve("backup").resolve(run));
    }

    private static Path controlDir(Path rootDir) {
        return rootDir.resolve(OwnershipTable.CONTROL_DIR);
    }

    private static String sidecarDigest(Path file, String suffix) throws IOException {
        String algo = suffix.equals(".sha256") ? "SHA-256"
                : suffix.equals(".sha1") ? "SHA-1" : "MD5";
        MessageDigest md;
        try {
            md = MessageDigest.getInstance(algo);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new ArtifactPatchException(ArtifactPatchErrors.IO_FAILED,
                    "algorithm unavailable: " + algo, e);
        }
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                md.update(buf, 0, r);
        }
        return hex(md.digest());
    }

    private static String shaPath(Path p) throws IOException {
        MessageDigest md = LogicalDigester.sha256();
        try (InputStream in = Files.newInputStream(p)) {
            byte[] buf = new byte[1 << 16];
            int r;
            while ((r = in.read(buf)) != -1)
                md.update(buf, 0, r);
        }
        return hex(md.digest());
    }

    private static String hex(byte[] bytes) {
        return LogicalDigester.bytesToHex(bytes);
    }

    /**
     * §7.5 preSnapshot digest analogue: canonical JSON map of changed rel path
     * → before SHA (null for new files), hashed. Recovery verification anchors
     * on the per-resource before/after states carried in the journal records.
     */
    private static String preSnapshotDigest(Path baseTree, List<Op> ops) throws IOException {
        Map<String, Object> snapshot = new TreeMap<>();
        for (Op op : sortedByPath(ops)) {
            Path p = baseTree == null ? null : resolveInside(baseTree, op.path());
            snapshot.put(op.path(), p != null && Files.exists(p) ? shaPath(p) : null);
        }
        return hex(LogicalDigester.sha256()
                .digest(CanonicalJson.write(snapshot)));
    }

    /**
     * POSIX permission preservation helper (§7.4): copies permissions from
     * {@code from} to {@code to} when the filesystem supports POSIX attribute
     * views; Windows and other non-POSIX filesystems are a documented no-op.
     * Directories: new directories get default permissions.
     */
    static void copyPosixPermissions(Path from, Path to) throws IOException {
        PosixFileAttributeView view = Files.getFileAttributeView(to,
                PosixFileAttributeView.class);
        if (view == null || !FileSystems.getDefault().supportedFileAttributeViews()
                .contains("posix"))
            return; // non-POSIX platform: no-op adjudication (design §7.4)
        Set<PosixFilePermission> perms = Files.readAttributes(from,
                PosixFileAttributes.class).permissions();
        view.setPermissions(perms);
    }

    static String runId() {
        return "run-" + System.nanoTime();
    }

    private String currentRunId = runId();
}
