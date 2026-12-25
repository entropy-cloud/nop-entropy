package io.nop.artifactpatch.core.wave9;

import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.creator.DirPatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.creator.StrategyConfig;
import io.nop.artifactpatch.core.dir.DirLogicalDigester;
import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Wave 9 Phase 7 — real matrix (roadmap WI64, plan 2669 Phase 7): 3-layer
 * zip-in-zip recursive patch on real files, Boot sample lib upgrade + new-lib
 * STORED assertion + {@code java -jar} health check, unpacked Boot directory
 * upgrade with recursive lib patch and relaunch, ~/nop-ib recursive directory
 * upgrade, deletion matrix (file / whole nested jar / entry inside a nested
 * jar) through strategy config on archive and dir sides.
 */
class Wave9RealMatrixTest {
    @TempDir
    Path tmp;

    static final byte[] OLD = "wave9-matrix-old-payload".getBytes(StandardCharsets.UTF_8);
    static final byte[] NEW = "wave9-matrix-new-payload".getBytes(StandardCharsets.UTF_8);
    static final String BOOT_LIB = "BOOT-INF/lib/snakeyaml-2.6.jar";
    static final String NEW_LIB = "BOOT-INF/lib/wave9-extra-lib.jar";

    private static byte[] payload(int seed, int len) {
        byte[] data = new byte[len];
        new java.util.Random(seed).nextBytes(data);
        return data;
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private static void put(ZipOutputStream zos, String name, byte[] data) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setTime(1000L);
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static void putStored(ZipOutputStream zos, String name, byte[] data) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setTime(1000L);
        e.setMethod(ZipEntry.STORED);
        e.setSize(data.length);
        java.util.zip.CRC32 crc = new java.util.zip.CRC32();
        crc.update(data);
        e.setCrc(crc.getValue());
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    private static byte[] zipBytes(Map<String, byte[]> entries) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(bos)) {
            for (var e : entries.entrySet())
                put(zos, e.getKey(), e.getValue());
        }
        return bos.toByteArray();
    }

    private static byte[] readEntry(Path zip, String entry) throws Exception {
        try (ZipFile zf = new ZipFile(zip.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry e = zf.getEntry(entry);
            if (e == null)
                throw new AssertionError("missing entry " + entry + " in " + zip);
            return zf.getInputStream(e).readAllBytes();
        }
    }

    /** Recursively reads entry {@code path...} through nested zip layers. */
    private static byte[] readNestedEntry(Path zip, String... path) throws Exception {
        byte[] data = Files.readAllBytes(zip);
        for (int i = 0; i < path.length; i++) {
            Path layer = Files.createTempFile("njp-matrix-layer-", ".zip");
            try {
                Files.write(layer, data);
                data = readEntry(layer, path[i]);
            } finally {
                Files.deleteIfExists(layer);
            }
        }
        return data;
    }

    private static String containerLogical(Path jar) throws Exception {
        return LogicalDigester.containerLogical(new JarScanner().scan(jar));
    }

    private static String dirLogical(Path tree) throws Exception {
        return DirLogicalDigester.dirLogical(new DirScanner().scanIdentity(tree));
    }

    private static String sha(byte[] data) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    }

    private static void writeFile(Path root, String rel, byte[] data) throws Exception {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.write(p, data);
    }

    private static void copyTree(Path from, Path to) throws Exception {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path dst = to.resolve(from.relativize(p));
                if (Files.isDirectory(p))
                    Files.createDirectories(dst);
                else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(p, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    private static void deleteTree(Path tree) {
        try (Stream<Path> s = Files.walk(tree)) {
            s.sorted(Comparator.reverseOrder()).forEach(f -> {
                try {
                    Files.deleteIfExists(f);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }

    /** Launches a Boot jar and waits for {@code /health} to answer 200. */
    private static void assertBootAnswersHealth(Path jar, int port) throws Exception {
        // system temp dir (NOT @TempDir): the java process may outlive the
        // destroyForcibly signal and hold handles while JUnit cleans up
        Path launchDir = Files.createTempDirectory("njp-matrix-launch-");
        Path copy = launchDir.resolve("launch.jar");
        Files.copy(jar, copy, StandardCopyOption.REPLACE_EXISTING);
        Process p = new ProcessBuilder("java", "-jar", copy.toString(),
                "--server.port=" + port)
                .redirectOutput(launchDir.resolve("out.log").toFile())
                .redirectError(launchDir.resolve("err.log").toFile())
                .start();
        boolean healthy = false;
        String diagnostics = "";
        try {
            for (int i = 0; i < 120 && p.isAlive(); i++) {
                Thread.sleep(500);
                try {
                    HttpResponse<String> resp = HttpClient.newHttpClient().send(
                            HttpRequest.newBuilder(URI.create(
                                    "http://127.0.0.1:" + port + "/health")).build(),
                            HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() == 200) {
                        healthy = true;
                        break;
                    }
                } catch (Exception ignored) {
                    // app not up yet
                }
            }
            if (!healthy) {
                diagnostics = "\n--- stdout tail ---\n"
                        + tail(launchDir.resolve("out.log"))
                        + "\n--- stderr tail ---\n"
                        + tail(launchDir.resolve("err.log"));
            }
        } finally {
            if (p.isAlive())
                p.destroyForcibly();
            p.waitFor(10, TimeUnit.SECONDS);
            deleteTree(launchDir);
        }
        assertTrue(healthy, "patched Boot jar must boot and answer /health" + diagnostics);
    }

    private static String tail(Path log) {
        try {
            if (!Files.isRegularFile(log))
                return "(absent)";
            List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 30),
                    lines.size()));
        } catch (IOException e) {
            return "(unreadable: " + e + ")";
        }
    }

    /** Launches {@code java -jar <jar> --help} and asserts exit 0. */
    private static void assertHelpLaunchSucceeds(Path jar, Path logDir) throws Exception {
        Process p = new ProcessBuilder("java", "-jar", jar.toAbsolutePath().toString(),
                "--help")
                .redirectOutput(logDir.resolve("help-out.txt").toFile())
                .redirectError(logDir.resolve("help-err.txt").toFile())
                .start();
        assertTrue(p.waitFor(300, TimeUnit.SECONDS), "--help must finish within 300s");
        assertEquals(0, p.exitValue(), "--help must exit 0: "
                + Files.readString(logDir.resolve("help-err.txt"), StandardCharsets.UTF_8));
    }

    private static Path bootSample() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6; i++) {
            Path p = dir.resolve("_tmp/jar-patch-samples/artifacts/boot411-jar-default.jar");
            if (Files.isRegularFile(p))
                return p;
            dir = dir.getParent();
            if (dir == null)
                break;
        }
        return null;
    }

    /**
     * Rewrites the Boot jar: adds a marker entry inside the snakeyaml lib and
     * adds a brand-new lib under BOOT-INF/lib (both STORED, Boot convention).
     */
    private static byte[] modifiedLib(Path source) throws Exception {
        byte[] libBytes = readEntry(source, BOOT_LIB);
        Path libFile = Files.createTempFile("njp-matrix-lib-", ".jar");
        Path modified = Files.createTempFile("njp-matrix-libmod-", ".jar");
        try {
            Files.write(libFile, libBytes);
            try (ZipFile zin = new ZipFile(libFile.toFile(), StandardCharsets.UTF_8);
                 ZipOutputStream zos = new ZipOutputStream(
                         Files.newOutputStream(modified))) {
                var e = zin.entries();
                while (e.hasMoreElements()) {
                    ZipEntry ze = e.nextElement();
                    put(zos, ze.getName(), zin.getInputStream(ze).readAllBytes());
                }
                put(zos, "wave9-matrix-marker.txt",
                        "modified-by-wave9-matrix".getBytes(StandardCharsets.UTF_8));
            }
            return Files.readAllBytes(modified);
        } finally {
            Files.deleteIfExists(libFile);
            Files.deleteIfExists(modified);
        }
    }

    private Path buildBootTarget(Path source, String name) throws Exception {
        Path target = tmp.resolve(name);
        byte[] newLib = zipBytes(new LinkedHashMap<>(
                Map.of("extra/Extra.class", payload(41, 2048))));
        try (ZipFile zin = new ZipFile(source.toFile(), StandardCharsets.UTF_8);
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            var e = zin.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                boolean isModLib = ze.getName().equals(BOOT_LIB);
                byte[] data = isModLib ? modifiedLib(source)
                        : zin.getInputStream(ze).readAllBytes();
                if (ze.getName().equals("BOOT-INF/classpath.idx")) {
                    // §5.2: the new lib is a pure addition → appended sorted at
                    // the end of classpath.idx (mirrors IndexNormalizer output)
                    String idx = new String(data, StandardCharsets.UTF_8);
                    if (!idx.endsWith("\n"))
                        idx += "\n";
                    data = (idx + "- \"" + NEW_LIB + "\"\n")
                            .getBytes(StandardCharsets.UTF_8);
                }
                if (isModLib || ze.getMethod() == ZipEntry.STORED)
                    putStored(zos, ze.getName(), data);
                else
                    put(zos, ze.getName(), data);
            }
            putStored(zos, NEW_LIB, newLib);
        }
        return target;
    }

    private static Path explodeBootJar(Path bootJar, Path dir) throws Exception {
        Files.createDirectories(dir);
        try (ZipFile zf = new ZipFile(bootJar.toFile(), StandardCharsets.UTF_8)) {
            var e = zf.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                if (ze.isDirectory())
                    continue;
                writeFile(dir, ze.getName(), zf.getInputStream(ze).readAllBytes());
            }
        }
        return dir;
    }

    /**
     * Re-zips the patched dir tree back into an executable Boot jar by walking
     * the ORIGINAL jar's entries in order (order-preserving, original dir
     * entries and timestamps): re-serializing in sorted order with synthesized
     * directory entries breaks the Boot 4 nested-jar loader.
     */
    private static Path rezipBootDir(Path sourceBootJar, Path dir, Path outJar)
            throws Exception {
        try (ZipFile zin = new ZipFile(sourceBootJar.toFile(), StandardCharsets.UTF_8);
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(outJar),
                     StandardCharsets.UTF_8)) {
            var e = zin.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                ZipEntry ne = new ZipEntry(ze.getName());
                ne.setTime(ze.getTime());
                if (ze.isDirectory()) {
                    zos.putNextEntry(ne);
                    zos.closeEntry();
                    continue;
                }
                byte[] data = Files.readAllBytes(dir.resolve(ze.getName()));
                boolean nestedLib = ze.getName().startsWith("BOOT-INF/lib/")
                        && ze.getName().endsWith(".jar");
                if (ze.getMethod() == ZipEntry.STORED || nestedLib) {
                    ne.setMethod(ZipEntry.STORED);
                    ne.setSize(data.length);
                    java.util.zip.CRC32 crc = new java.util.zip.CRC32();
                    crc.update(data);
                    ne.setCrc(crc.getValue());
                }
                zos.putNextEntry(ne);
                zos.write(data);
                zos.closeEntry();
            }
            zos.finish();
        }
        return outJar;
    }

    private static Path addMarkerInsideJar(Path jar, String markerName) throws Exception {
        Path out = Files.createTempFile("njp-matrix-jar-", ".jar");
        try (ZipFile zin = new ZipFile(jar.toFile(), StandardCharsets.UTF_8);
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out))) {
            var e = zin.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                put(zos, ze.getName(), zin.getInputStream(ze).readAllBytes());
            }
            put(zos, markerName, "added-by-wave9-matrix".getBytes(StandardCharsets.UTF_8));
        }
        return out;
    }

    /** Canonical strategy config options: explicit auto/allow default. */
    private static PatchCreator.Options allowConfig() {
        return new PatchCreator.Options(false, false, false, false, false, false,
                false, false, false,
                StrategyConfig.parse(("{\"default\": {\"strategy\": \"auto\", "
                        + "\"delete\": \"allow\"}, \"rules\": []}")
                        .getBytes(StandardCharsets.UTF_8)),
                false);
    }

    // ------------------------------------------------------------------
    // a) 3-layer zip-in-zip recursive patch (real files)
    // ------------------------------------------------------------------

    @Test
    void threeLayerZipInZipRecursivePatchUpdatesInnermostEntry() throws Exception {
        // large unchanged bulk keeps the nested child patch far cheaper than
        // any whole-artifact replace on every level of the chain
        byte[] bulk = payload(51, 1 << 16);
        byte[] innerBase = zipBytes(new LinkedHashMap<>(Map.of(
                "payload.txt", OLD, "bulk.bin", bulk)));
        byte[] innerTarget = zipBytes(new LinkedHashMap<>(Map.of(
                "payload.txt", NEW, "bulk.bin", bulk)));

        Path base = tmp.resolve("base.zip");
        Path target = tmp.resolve("target.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(base))) {
            put(zos, "mid.zip", zipBytes(new LinkedHashMap<>(Map.of(
                    "inner.jar", innerBase, "static.bin", payload(52, 1 << 16)))));
            put(zos, "app.bin", payload(53, 1 << 16));
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            put(zos, "mid.zip", zipBytes(new LinkedHashMap<>(Map.of(
                    "inner.jar", innerTarget, "static.bin", payload(52, 1 << 16)))));
            put(zos, "app.bin", payload(53, 1 << 16));
        }

        Path patch = tmp.resolve("p.nap");
        PatchCreator.CreateReport r = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        assertTrue(r.nestedCount() >= 1, "inner change must ride a nested child artifact");

        Path applied = tmp.resolve("applied.zip");
        var applyReport = new PatchApplier().applySingle(patch, base, applied,
                PatchApplier.Options.logical());
        assertEquals("applied", applyReport.overallState());

        // innermost payload updated through all three layers
        assertEquals(sha(NEW), sha(readNestedEntry(applied, "mid.zip", "inner.jar",
                "payload.txt")));
        assertEquals(sha(bulk), sha(readNestedEntry(applied, "mid.zip",
                "inner.jar", "bulk.bin")));
        // outer digests consistent: containerLogical == target's
        assertEquals(containerLogical(target), containerLogical(applied));
    }

    // ------------------------------------------------------------------
    // b) Boot sample: upgrade lib + NEW lib (STORED) + java -jar health
    // ------------------------------------------------------------------

    @Test
    void bootLibUpgradeAndNewLibStoredThenLaunches() throws Exception {
        Path sample = bootSample();
        Assumptions.assumeTrue(sample != null, "machine-local census sample absent");
        Path target = buildBootTarget(sample, "boot-target.jar");

        Path patch = tmp.resolve("boot.nap");
        // --fix-derived equivalent: the new lib changes the lib set, so the
        // derived classpath.idx must be normalized (§5.2)
        new PatchCreator().create(sample, target, patch,
                new PatchCreator.Options(false, false, false, false, false, true,
                        false, false, false, null, false));
        Path applied = tmp.resolve("boot-applied.jar");
        var report = new PatchApplier().applySingle(patch, sample, applied,
                PatchApplier.Options.logical());
        assertEquals("applied", report.overallState());

        // logical equality with the hand-built target
        assertEquals(containerLogical(target), containerLogical(applied));

        // NEW lib landed STORED (Phase 3 policy, real Boot layout)
        try (ZipFile zf = new ZipFile(applied.toFile(), StandardCharsets.UTF_8)) {
            ZipEntry newLib = zf.getEntry(NEW_LIB);
            assertTrue(newLib != null, "new lib entry must exist");
            assertEquals(ZipEntry.STORED, newLib.getMethod(),
                    "new lib under BOOT-INF/lib must be STORED");
        }
        // upgraded lib carries the marker
        byte[] lib = readEntry(applied, BOOT_LIB);
        Path libFile = Files.createTempFile("njp-matrix-check-", ".jar");
        try {
            Files.write(libFile, lib);
            String marker = new String(readEntry(libFile, "wave9-matrix-marker.txt"),
                    StandardCharsets.UTF_8);
            assertEquals("modified-by-wave9-matrix", marker);
        } finally {
            Files.deleteIfExists(libFile);
        }

        assertBootAnswersHealth(applied, 18449);
    }

    // ------------------------------------------------------------------
    // c) unpacked Boot directory upgrade: nested lib patched, relaunch
    // ------------------------------------------------------------------

    @Test
    void unpackedBootDirectoryUpgradePatchesNestedLibAndRelaunches() throws Exception {
        Path sample = bootSample();
        Assumptions.assumeTrue(sample != null, "machine-local census sample absent");

        Path baseDir = explodeBootJar(sample, tmp.resolve("boot-base"));
        Path targetDir = tmp.resolve("boot-target");
        copyTree(baseDir, targetDir);
        // patch a file INSIDE one of the nested lib jars
        Path lib = targetDir.resolve(BOOT_LIB);
        Path patchedLib = addMarkerInsideJar(lib, "wave9-dir-marker.txt");
        Files.copy(patchedLib, lib, StandardCopyOption.REPLACE_EXISTING);
        Files.deleteIfExists(patchedLib);

        Path patch = tmp.resolve("boot-dir.nap");
        new DirPatchCreator().create(baseDir, targetDir, patch,
                DirPatchCreator.Options.defaults());

        Path outDir = tmp.resolve("boot-out");
        new PatchApplier().applySet(patch, null, baseDir, outDir,
                PatchApplier.Options.logical(), false);
        assertEquals(dirLogical(targetDir), dirLogical(outDir),
                "dir upgrade must converge to the target identity");

        // the nested lib inside the dir carries the marker (recursive patch)
        byte[] libBytes = readEntry(outDir.resolve(BOOT_LIB), "wave9-dir-marker.txt");
        assertEquals("added-by-wave9-matrix", new String(libBytes, StandardCharsets.UTF_8));

        // reassemble the patched dir into an executable Boot jar and launch it
        Path rebuilt = rezipBootDir(sample, outDir, tmp.resolve("boot-rebuilt.jar"));
        assertBootAnswersHealth(rebuilt, 18450);
    }

    // ------------------------------------------------------------------
    // d) ~/nop-ib recursive dir upgrade: nested archive patched recursively
    // ------------------------------------------------------------------

    @Test
    void nopIbRecursiveDirUpgradePatchesNestedJarAndRelaunches() throws Exception {
        Path source = Path.of(System.getProperty("user.home"), "nop-ib");
        Assumptions.assumeTrue(Files.isDirectory(source), "~/nop-ib not found");

        Path baseDir = tmp.resolve("nop-ib-base");
        copyTree(source, baseDir);
        Path nestedJar = baseDir.resolve("nop-ib.jar");
        Assumptions.assumeTrue(Files.isRegularFile(nestedJar),
                "nop-ib.jar not found in deployment dir");

        // target: a marker entry added INSIDE nop-ib.jar (recursive patch)
        Path targetDir = tmp.resolve("nop-ib-target");
        copyTree(baseDir, targetDir);
        Path patchedJar = addMarkerInsideJar(targetDir.resolve("nop-ib.jar"),
                "wave9-nopib-marker.txt");
        Files.copy(patchedJar, targetDir.resolve("nop-ib.jar"),
                StandardCopyOption.REPLACE_EXISTING);
        Files.deleteIfExists(patchedJar);

        Path patch = tmp.resolve("nopib.nap");
        new DirPatchCreator().create(baseDir, targetDir, patch,
                DirPatchCreator.Options.defaults());

        Path outDir = tmp.resolve("nop-ib-out");
        new PatchApplier().applySet(patch, null, baseDir, outDir,
                PatchApplier.Options.logical(), false);

        // recursive upgrade correctness: nested jar identity + dir identity
        assertEquals(containerLogical(targetDir.resolve("nop-ib.jar")),
                containerLogical(outDir.resolve("nop-ib.jar")));
        assertEquals(dirLogical(targetDir), dirLogical(outDir));
        assertEquals("added-by-wave9-matrix",
                new String(readEntry(outDir.resolve("nop-ib.jar"),
                        "wave9-nopib-marker.txt"), StandardCharsets.UTF_8));

        assertHelpLaunchSucceeds(outDir.resolve("nop-ib.jar"), tmp);
    }

    // ------------------------------------------------------------------
    // e) deletion matrix through strategy config (archive + dir sides)
    // ------------------------------------------------------------------

    /** Deletion fixture: file, whole nested jar, entry inside a nested jar. */
    private record DeletionPair(Path base, Path target) {
    }

    private DeletionPair deletionPair(String prefix, boolean asDir) throws Exception {
        byte[] inner1Base = zipBytes(new LinkedHashMap<>(Map.of(
                "inner.txt", OLD, "big.bin", payload(61, 16384))));
        byte[] inner1Target = zipBytes(new LinkedHashMap<>(Map.of(
                "big.bin", payload(61, 16384)))); // inner.txt removed
        byte[] inner2 = zipBytes(new LinkedHashMap<>(Map.of("keep.txt", OLD)));

        if (asDir) {
            Path base = tmp.resolve(prefix + "-base");
            Path target = tmp.resolve(prefix + "-target");
            writeFile(base, "keep.txt", OLD);
            writeFile(base, "gone.txt", OLD);
            writeFile(base, "libs/nested1.jar", inner1Base);
            writeFile(base, "libs/nested2.jar", inner2);
            writeFile(target, "keep.txt", OLD);
            writeFile(target, "libs/nested1.jar", inner1Target);
            return new DeletionPair(base, target);
        }
        Path base = tmp.resolve(prefix + "-base.jar");
        Path target = tmp.resolve(prefix + "-target.jar");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(base))) {
            put(zos, "keep.txt", OLD);
            put(zos, "gone.txt", OLD);
            put(zos, "libs/nested1.jar", inner1Base);
            put(zos, "libs/nested2.jar", inner2);
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            put(zos, "keep.txt", OLD);
            put(zos, "libs/nested1.jar", inner1Target);
        }
        return new DeletionPair(base, target);
    }

    @Test
    void deletionMatrixAllowLandsOnArchiveSide() throws Exception {
        DeletionPair pair = deletionPair("del-a", false);
        Path patch = tmp.resolve("del-a.nap");
        new PatchCreator().create(pair.base(), pair.target(), patch, allowConfig());
        Path out = tmp.resolve("del-a-out.jar");
        new PatchApplier().applySingle(patch, pair.base(), out,
                PatchApplier.Options.logical());
        assertEquals(containerLogical(pair.target()), containerLogical(out));
        // removals landed: file, whole nested jar, entry inside nested jar
        try (ZipFile zf = new ZipFile(out.toFile(), StandardCharsets.UTF_8)) {
            assertNull(zf.getEntry("gone.txt"), "removed file must be gone");
            assertNull(zf.getEntry("libs/nested2.jar"), "removed nested jar must be gone");
            assertTrue(zf.getEntry("libs/nested1.jar") != null);
        }
        byte[] inner1 = readEntry(out, "libs/nested1.jar");
        Path f = Files.createTempFile("njp-matrix-del-", ".jar");
        try {
            Files.write(f, inner1);
            try (ZipFile zf = new ZipFile(f.toFile(), StandardCharsets.UTF_8)) {
                assertNull(zf.getEntry("inner.txt"),
                        "removed entry inside nested jar must be gone");
                assertTrue(zf.getEntry("big.bin") != null);
            }
        } finally {
            Files.deleteIfExists(f);
        }
    }

    @Test
    void deletionMatrixAllowLandsOnDirSide() throws Exception {
        DeletionPair pair = deletionPair("del-d", true);
        Path patch = tmp.resolve("del-d.nap");
        new DirPatchCreator().create(pair.base(), pair.target(), patch,
                DirPatchCreator.Options.defaults());
        Path out = tmp.resolve("del-d-out");
        new PatchApplier().applySet(patch, null, pair.base(), out,
                PatchApplier.Options.logical(), false);
        assertEquals(dirLogical(pair.target()), dirLogical(out));
        assertFalse(Files.exists(out.resolve("gone.txt")));
        assertFalse(Files.exists(out.resolve("libs/nested2.jar")));
        byte[] inner1 = readEntry(out.resolve("libs/nested1.jar"), "big.bin");
        assertEquals(sha(payload(61, 16384)), sha(inner1));
    }

    @Test
    void deletionDenyOnWholeNestedJarIsRejected() throws Exception {
        DeletionPair pair = deletionPair("del-neg", false);
        Path patch = tmp.resolve("del-neg.nap");
        StrategyConfig deny = StrategyConfig.parse(
                "{\"rules\": [{\"match\": \"libs/nested2.jar\", \"delete\": \"deny\"}]}"
                        .getBytes(StandardCharsets.UTF_8));
        PatchCreator.Options options = new PatchCreator.Options(false, false, false,
                false, false, false, false, false, false, deny, false);
        io.nop.artifactpatch.core.ArtifactPatchException e = assertThrows(
                io.nop.artifactpatch.core.ArtifactPatchException.class,
                () -> new PatchCreator().create(pair.base(), pair.target(), patch, options));
        assertEquals(ArtifactPatchErrors.POLICY_VIOLATION,
                e.getErrorCode());
        assertFalse(Files.exists(patch), "denied create must not leave a patch file");
    }

    // ------------------------------------------------------------------
    // nested artifact count sanity for the 3-layer chain (manifest level)
    // ------------------------------------------------------------------

    @Test
    void threeLayerPatchManifestCarriesNestedChain() throws Exception {
        byte[] bulk = payload(81, 1 << 16);
        byte[] innerBase = zipBytes(new LinkedHashMap<>(Map.of(
                "x.txt", OLD, "bulk.bin", bulk)));
        byte[] innerTarget = zipBytes(new LinkedHashMap<>(Map.of(
                "x.txt", NEW, "bulk.bin", bulk)));
        Path base = tmp.resolve("m-base.zip");
        Path target = tmp.resolve("m-target.zip");
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(base))) {
            put(zos, "mid.zip", zipBytes(new LinkedHashMap<>(Map.of(
                    "inner.jar", innerBase, "static.bin", payload(82, 1 << 16)))));
            put(zos, "app.bin", payload(83, 1 << 16));
        }
        try (ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(target))) {
            put(zos, "mid.zip", zipBytes(new LinkedHashMap<>(Map.of(
                    "inner.jar", innerTarget, "static.bin", payload(82, 1 << 16)))));
            put(zos, "app.bin", payload(83, 1 << 16));
        }
        Path patch = tmp.resolve("m.nap");
        new PatchCreator().create(base, target, patch, PatchCreator.Options.defaults());
        var artifacts = new io.nop.artifactpatch.core.container.ArtifactPatchContainerReader()
                .read(patch).manifest().artifacts();
        // root + mid child + inner grandchild: a 3-level artifact chain
        assertEquals(3, artifacts.size(), "manifest must carry the full nested chain");
        // children append deepest first: [root, inner, mid]; two nested ops
        // (root→mid, mid→inner) and one inner replace
        List<String> opKinds = artifacts.stream()
                .flatMap(a -> a.ops().stream().map(o -> o.op())).toList();
        assertEquals(2, opKinds.stream().filter("nested"::equals).count(),
                "both chain levels must ride nested child artifacts");
        assertEquals(1, opKinds.stream().filter("replace"::equals).count());
        assertEquals("nested", artifacts.get(0).ops().get(0).op());
    }
}
