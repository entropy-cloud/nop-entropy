package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.applier.Recover;
import io.nop.artifactpatch.core.applier.RecoveryJournal;
import io.nop.artifactpatch.core.container.ArtifactPatchContainerReader;
import io.nop.artifactpatch.core.creator.DirPatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.dir.DirLogicalDigester;
import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.manifest.ManifestParser;
import io.nop.artifactpatch.core.manifest.PatchManifest;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermission;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 2 — directory containers as first-class artifacts (design
 * §3.7/§7.4, plan 2669 Phase 2): dir identity formulas, recursive dir diff,
 * nested-archive rebuild inside dirs, replace-all rejection, dry-run zero
 * write, journal interruption convergence and POSIX permission preservation.
 */
class DirContainerPatchTest {
    @TempDir
    Path tmp;

    static final byte[] OLD = "alpha-original".getBytes(StandardCharsets.UTF_8);
    static final byte[] NEW = "charlie-updated".getBytes(StandardCharsets.UTF_8);

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void writeFile(Path root, String rel, byte[] data) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, data);
    }

    private void writeZip(Path root, String rel, Map<String, byte[]> entries) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(p))) {
            for (var e : entries.entrySet()) {
                zos.putNextEntry(new ZipEntry(e.getKey()));
                zos.write(e.getValue());
                zos.closeEntry();
            }
        }
    }

    private static List<DirLogicalDigester.DirIdEntry> ids(Path tree) throws Exception {
        return new DirScanner().scanIdentity(tree);
    }

    private static String dirLogical(Path tree) throws Exception {
        return DirLogicalDigester.dirLogical(ids(tree));
    }

    private static String sha(byte[] data) {
        return LogicalDigester.bytesToHex(LogicalDigester.sha256().digest(data));
    }

    /** Independent re-implementation of the §3.7 dirLogical formula. */
    private static String specLogical(List<DirLogicalDigester.DirIdEntry> entries) throws Exception {
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        h.update("nop-jar-dir-v1".getBytes(StandardCharsets.UTF_8));
        h.update((byte) 0x00);
        List<DirLogicalDigester.DirIdEntry> sorted = new ArrayList<>(entries);
        sorted.sort((a, b) -> compareUtf8(a.relativePath(), b.relativePath()));
        for (var e : sorted) {
            byte[] path = bytes(e.relativePath());
            h.update((byte) (path.length >>> 24));
            h.update((byte) (path.length >>> 16));
            h.update((byte) (path.length >>> 8));
            h.update((byte) path.length);
            h.update(path);
            h.update(e.nested() ? (byte) 0x02 : (byte) 0x01);
            h.update(hexBytes(e.logical()));
        }
        return LogicalDigester.bytesToHex(h.digest());
    }

    /** Independent re-implementation of the §3.7 dirRaw formula. */
    private static String specRaw(List<DirLogicalDigester.DirIdEntry> entries) throws Exception {
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        h.update("nop-jar-dir-raw-v1".getBytes(StandardCharsets.UTF_8));
        h.update((byte) 0x00);
        List<DirLogicalDigester.DirIdEntry> sorted = new ArrayList<>(entries);
        sorted.sort((a, b) -> compareUtf8(a.relativePath(), b.relativePath()));
        for (var e : sorted) {
            byte[] path = bytes(e.relativePath());
            h.update((byte) (path.length >>> 24));
            h.update((byte) (path.length >>> 16));
            h.update((byte) (path.length >>> 8));
            h.update((byte) path.length);
            h.update(path);
            h.update(hexBytes(e.raw()));
        }
        return LogicalDigester.bytesToHex(h.digest());
    }

    /** Independent UTF-8 byte-order comparison (mirrors §3.7 sort). */
    private static int compareUtf8(String a, String b) {
        byte[] ba = bytes(a);
        byte[] bb = bytes(b);
        int n = Math.min(ba.length, bb.length);
        for (int i = 0; i < n; i++) {
            int d = (ba[i] & 0xff) - (bb[i] & 0xff);
            if (d != 0)
                return d;
        }
        return ba.length - bb.length;
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] hexBytes(String hex) {
        return LogicalDigester.hexToBytes(hex);
    }

    // ------------------------------------------------------------------
    // a) identity
    // ------------------------------------------------------------------

    @Test
    void dirIdentityMatchesSpecFormulasIncludingNested() throws Exception {
        Path tree = tmp.resolve("tree");
        writeFile(tree, "a.txt", OLD);
        writeFile(tree, "cfg/app.properties", NEW);
        Map<String, byte[]> jarEntries = new LinkedHashMap<>();
        jarEntries.put("blob.dat", new byte[]{1, 2, 3, 4, 5});
        jarEntries.put("a.txt", OLD);
        writeZip(tree, "lib/app.jar", jarEntries);

        List<DirLogicalDigester.DirIdEntry> entries = ids(tree);
        assertEquals(specLogical(entries), DirLogicalDigester.dirLogical(entries));
        assertEquals(specRaw(entries), DirLogicalDigester.dirRaw(entries));

        // NESTED entry: entryLogical = containerLogical (recursive archive
        // identity via JarScanner), entryRaw = sha256(archive bytes)
        DirLogicalDigester.DirIdEntry nested = entries.stream()
                .filter(DirLogicalDigester.DirIdEntry::nested).findFirst().orElseThrow();
        assertEquals("lib/app.jar", nested.relativePath());
        ContainerView view = new JarScanner().scan(tree.resolve("lib/app.jar"));
        assertEquals(LogicalDigester.containerLogical(view), nested.logical());
        assertEquals(sha(Files.readAllBytes(tree.resolve("lib/app.jar"))), nested.raw());
        // FILE entry: entryLogical == entryRaw == sha256(file bytes)
        var file = entries.stream().filter(e -> e.relativePath().equals("a.txt"))
                .findFirst().orElseThrow();
        assertFalse(file.nested());
        assertEquals(sha(OLD), file.logical());
        assertEquals(sha(OLD), file.raw());
    }

    @Test
    void dirIdentityExcludesEmptyDirsTimestampsAndPermissions() throws Exception {
        Path tree = tmp.resolve("tree");
        writeFile(tree, "a.txt", OLD);
        String before = dirLogical(tree);
        String beforeRaw = DirLogicalDigester.dirRaw(ids(tree));

        // empty directory: not in identity
        Files.createDirectories(tree.resolve("empty/sub"));
        assertEquals(before, dirLogical(tree));
        // timestamp change: not in identity
        Path a = tree.resolve("a.txt");
        a.toFile().setLastModified(a.toFile().lastModified() + 86_400_000L);
        assertEquals(before, dirLogical(tree));
        // permission change: not in identity (POSIX only)
        if (FileSystems.getDefault().supportedFileAttributeViews().contains("posix")) {
            Set<PosixFilePermission> perms = Files.getPosixFilePermissions(a);
            perms.add(PosixFilePermission.OWNER_EXECUTE);
            Files.setPosixFilePermissions(a, perms);
            assertEquals(before, dirLogical(tree));
            assertEquals(beforeRaw, DirLogicalDigester.dirRaw(ids(tree)));
        }
    }

    // ------------------------------------------------------------------
    // b/c/d) create → apply end-to-end (rescan dirLogical equality)
    // ------------------------------------------------------------------

    @Test
    void dirCreateApplyRoundTripRescanEqualsTarget() throws Exception {
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        writeFile(base, "a.txt", OLD);
        writeFile(base, "lib/x.txt", OLD);
        writeFile(base, "cfg/app.properties", OLD);
        writeFile(target, "a.txt", NEW); // replace
        writeFile(target, "cfg/app.properties", OLD); // unchanged
        writeFile(target, "new.txt", NEW); // add
        // lib/x.txt removed

        Path patch = tmp.resolve("p.nap");
        CreateReport r = new DirPatchCreator().create(base, target, patch,
                DirPatchCreator.Options.defaults());
        assertEquals("diff", r.strategy());

        var manifest = new ArtifactPatchContainerReader().read(patch).manifest();
        // writer output stays v1 (sequencing adjudication)
        assertEquals(PatchManifest.CURRENT_VERSION, manifest.formatVersion());
        assertEquals(PatchManifest.LOGICAL_MODEL, new ArtifactPatchContainerReader().read(patch)
                .manifest().rawMap().get("logicalModel"));
        var root = manifest.artifacts().get(0);
        assertEquals("dir", root.kind());

        Path out = tmp.resolve("out");
        new PatchApplier().applySet(patch, null, base, out,
                PatchApplier.Options.logical(), false);

        // exit criterion: re-scan dirLogical equals the target tree
        assertEquals(dirLogical(target), dirLogical(out));
        assertEquals(sha(NEW), sha(Files.readAllBytes(out.resolve("a.txt"))));
        assertFalse(Files.exists(out.resolve("lib/x.txt")));
        assertTrue(Files.exists(out.resolve("new.txt")));
        assertTrue(Files.exists(out.resolve("cfg/app.properties")));
    }

    @Test
    void nestedJarInsideDirIsPatchedRecursively() throws Exception {
        byte[] big = new byte[50_000];
        new java.util.Random(9).nextBytes(big);
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        writeZip(base, "lib/app.jar", new LinkedHashMap<>(
                Map.of("blob.dat", big, "a.txt", OLD)));
        writeZip(target, "lib/app.jar", new LinkedHashMap<>(
                Map.of("blob.dat", big, "a.txt", NEW)));
        writeFile(base, "readme.txt", OLD);
        writeFile(target, "readme.txt", OLD);

        Path patch = tmp.resolve("p.nap");
        new DirPatchCreator().create(base, target, patch, DirPatchCreator.Options.defaults());

        // nested sub-artifact: root dir carries a nested op + child artifact
        var manifest = new ArtifactPatchContainerReader().read(patch).manifest();
        assertEquals(2, manifest.artifacts().size());
        assertEquals("nested", manifest.artifacts().get(0).ops().get(0).op());

        Path out = tmp.resolve("out");
        new PatchApplier().applySet(patch, null, base, out,
                PatchApplier.Options.logical(), false);

        // exit criterion: the archive inside the dir was rebuilt recursively
        ContainerView targetJar = new JarScanner().scan(target.resolve("lib/app.jar"));
        ContainerView outJar = new JarScanner().scan(out.resolve("lib/app.jar"));
        assertEquals(LogicalDigester.containerLogical(targetJar),
                LogicalDigester.containerLogical(outJar));
        assertEquals(dirLogical(target), dirLogical(out));
    }

    @Test
    void addedArchiveInsideDirUsesBaselessChildReplay() throws Exception {
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        writeFile(base, "a.txt", OLD);
        writeZip(target, "lib/newdep.jar", new LinkedHashMap<>(
                Map.of("f.txt", NEW)));
        Path patch = tmp.resolve("p.nap");
        new DirPatchCreator().create(base, target, patch, DirPatchCreator.Options.defaults());
        Path out = tmp.resolve("out");
        new PatchApplier().applySet(patch, null, base, out,
                PatchApplier.Options.logical(), false);
        assertEquals(dirLogical(target), dirLogical(out));
        assertTrue(Files.exists(out.resolve("lib/newdep.jar")));
    }

    // ------------------------------------------------------------------
    // b) replace-all on dir artifacts is rejected
    // ------------------------------------------------------------------

    @Test
    void replaceAllOnDirRejectedExplicitly() throws Exception {
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        writeFile(base, "a.txt", OLD);
        writeFile(target, "a.txt", NEW);
        ArtifactPatchException e = assertThrows(ArtifactPatchException.class,
                () -> new DirPatchCreator().create(base, target, tmp.resolve("p.nap"),
                        DirPatchCreator.Options.withReplaceAll()));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION, e.getErrorCode());

        // manifest-level rejection: kind dir + replace-all op is an invariant
        String hex = "a".repeat(64);
        Map<String, Object> opMap = new TreeMap<>(Map.of("op", "replace-all"));
        Map<String, Object> ref = new TreeMap<>(Map.of("raw", hex, "logical", hex));
        Map<String, Object> artifact = new TreeMap<>();
        artifact.put("id", "root");
        artifact.put("path", "app-dir");
        artifact.put("kind", "dir");
        artifact.put("baseLayout", "unknown");
        artifact.put("targetLayout", "unknown");
        artifact.put("parent", null);
        artifact.put("entryPath", null);
        artifact.put("base", ref);
        artifact.put("target", ref);
        artifact.put("ops", List.of(opMap));
        Map<String, Object> manifest = new TreeMap<>();
        manifest.put("format", "nop-jar-patch");
        manifest.put("formatVersion", 1L);
        manifest.put("digestAlgorithm", "sha256");
        manifest.put("logicalModel", "nop-jar-logical-v1");
        manifest.put("writerProfile", "nop-jar-splice-v1");
        manifest.put("artifacts", List.of(artifact));
        manifest.put("blobs", Map.of());
        manifest.put("baseSet", Map.of("count", 1L, "digest", hex));
        manifest.put("targetSet", Map.of("count", 1L, "digest", hex));
        ArtifactPatchException pe = assertThrows(ArtifactPatchException.class,
                () -> ManifestParser.parse(manifest));
        assertEquals(ArtifactPatchErrors.MANIFEST_INVARIANT, pe.getErrorCode());
    }

    // ------------------------------------------------------------------
    // §11 dry-run zero-write contract
    // ------------------------------------------------------------------

    @Test
    void dryRunPerformsZeroDestinationWrites() throws Exception {
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        writeFile(base, "a.txt", OLD);
        writeFile(base, "b.txt", OLD);
        writeFile(target, "a.txt", NEW);
        writeFile(target, "b.txt", OLD);

        // create dry-run: no patch written
        Path patchPath = tmp.resolve("never.nap");
        new DirPatchCreator().create(base, target, patchPath,
                DirPatchCreator.Options.dryRunOptions());
        assertFalse(Files.exists(patchPath));

        // apply dry-run: base tree byte-identical, output absent, no control dir
        Map<String, String> beforeSnapshot = snapshot(base);
        Path out = tmp.resolve("out");
        Path patch = tmp.resolve("p.nap");
        new DirPatchCreator().create(base, target, patch, DirPatchCreator.Options.defaults());
        var report = new PatchApplier().applySet(patch, null, base, out,
                PatchApplier.Options.dryRun(PatchApplier.Mode.LOGICAL), false);
        assertTrue(report.dryRun());
        assertEquals("needs-apply", report.overallState());
        assertFalse(Files.exists(out));
        assertFalse(Files.exists(base.resolve(".nop-artifact-patch")));
        assertEquals(beforeSnapshot, snapshot(base));
    }

    private static Map<String, String> snapshot(Path tree) throws Exception {
        Map<String, String> out = new TreeMap<>();
        try (var s = Files.walk(tree)) {
            for (Path p : s.filter(Files::isRegularFile).toList())
                out.put(tree.relativize(p).toString(), sha(Files.readAllBytes(p)));
        }
        return out;
    }

    // ------------------------------------------------------------------
    // §7.5/§7.6 journal interruption → recover converges all-old / all-new
    // ------------------------------------------------------------------

    @Test
    void journalInterruptionRecoveryConvergesToAllOldOrAllNew() throws Exception {
        Path baseDir = tmp.resolve("app");
        Path target = tmp.resolve("target");
        writeFile(baseDir, "lib/a.txt", OLD);
        writeFile(target, "lib/a.txt", NEW);
        Path patch = tmp.resolve("p.nap");
        new DirPatchCreator().create(baseDir, target, patch, DirPatchCreator.Options.defaults());
        String baseLogical = dirLogical(baseDir);
        String targetLogical = dirLogical(target);

        // ---- all-old: crash after the final replace, before COMMITTED ----
        Path crashed = tmp.resolve("crashed");
        copyTree(baseDir, crashed);
        Path control = crashed.resolve(".nop-artifact-patch");
        String run = "run-crash";
        Path backup = Recover.backupPath(control, run, "lib/a.txt");
        Files.createDirectories(backup.getParent());
        Files.write(backup, OLD);
        Files.write(crashed.resolve("lib/a.txt"), NEW); // replace already executed
        RecoveryJournal journal = new RecoveryJournal(control.resolve("journal-" + run + ".jsonl"));
        journal.writeHeader(RecoveryJournal.header(run, "baseSet", "targetSet", "pre"));
        journal.appendRecord(RecoveryJournal.record(run, "resource",
                RecoveryJournal.COMMITTING, "artifact", "lib/a.txt",
                crashed.resolve("lib/a.txt").toString(), sha(OLD), sha(NEW)));
        var report = new Recover(journal.file(), Recover.Mode.ROLLBACK).recover();
        assertTrue(report.ok());
        assertEquals(sha(OLD), sha(Files.readAllBytes(crashed.resolve("lib/a.txt"))));
        assertEquals(baseLogical, dirLogical(crashed)); // converged all-old
        assertFalse(Files.exists(journal.file()));

        // ---- all-new: roll-forward completes from staged content ----
        Path rolled = tmp.resolve("rolled");
        copyTree(baseDir, rolled);
        Path control2 = rolled.resolve(".nop-artifact-patch");
        String run2 = "run-crash2";
        Path staged = Recover.stagedPath(control2, run2, "lib/a.txt");
        Files.createDirectories(staged.getParent());
        Files.write(staged, NEW);
        RecoveryJournal journal2 = new RecoveryJournal(
                control2.resolve("journal-" + run2 + ".jsonl"));
        journal2.writeHeader(RecoveryJournal.header(run2, "baseSet", "targetSet", "pre"));
        journal2.appendRecord(RecoveryJournal.record(run2, "resource",
                RecoveryJournal.COMMITTING, "artifact", "lib/a.txt",
                rolled.resolve("lib/a.txt").toString(), sha(OLD), sha(NEW)));
        var report2 = new Recover(journal2.file(), Recover.Mode.ROLL_FORWARD).recover();
        assertTrue(report2.ok());
        assertEquals(sha(NEW), sha(Files.readAllBytes(rolled.resolve("lib/a.txt"))));
        assertEquals(targetLogical, dirLogical(rolled)); // converged all-new
    }

    // ------------------------------------------------------------------
    // §7.4 POSIX permission preservation
    // ------------------------------------------------------------------

    @Test
    void replacedFilesKeepBasePosixPermissions() throws Exception {
        Assumptions.assumeTrue(FileSystems.getDefault().supportedFileAttributeViews()
                .contains("posix"), "POSIX permissions unavailable on this platform");
        Path base = tmp.resolve("base");
        Path target = tmp.resolve("target");
        writeFile(base, "run.sh", OLD);
        writeFile(target, "run.sh", NEW);
        Set<PosixFilePermission> perms = Set.of(
                PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE,
                PosixFilePermission.OWNER_EXECUTE, PosixFilePermission.GROUP_READ);
        Files.setPosixFilePermissions(base.resolve("run.sh"), perms);

        Path patch = tmp.resolve("p.nap");
        new DirPatchCreator().create(base, target, patch, DirPatchCreator.Options.defaults());

        // output mode: replaced file keeps base permissions
        Path out = tmp.resolve("out");
        new PatchApplier().applySet(patch, null, base, out,
                PatchApplier.Options.logical(), false);
        assertEquals(perms, Files.getPosixFilePermissions(out.resolve("run.sh")));

        // in-place mode: same guarantee through the per-file commit path
        Path inplace = tmp.resolve("inplace");
        copyTree(base, inplace);
        new PatchApplier().applySet(patch, null, inplace, null,
                PatchApplier.Options.logical(), true);
        assertEquals(perms, Files.getPosixFilePermissions(inplace.resolve("run.sh")));
        assertEquals(sha(NEW), sha(Files.readAllBytes(inplace.resolve("run.sh"))));
    }

    private static void copyTree(Path from, Path to) throws Exception {
        try (var s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path dst = to.resolve(from.relativize(p));
                if (Files.isDirectory(p))
                    Files.createDirectories(dst);
                else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING,
                            StandardCopyOption.COPY_ATTRIBUTES);
                }
            }
        }
    }
}
