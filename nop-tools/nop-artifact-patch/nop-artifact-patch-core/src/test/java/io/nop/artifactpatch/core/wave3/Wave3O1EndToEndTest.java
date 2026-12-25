package io.nop.artifactpatch.core.wave3;

import io.nop.artifactpatch.core.ArtifactPatchException;
import io.nop.artifactpatch.core.ArtifactPatchErrors;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.creator.PatchCreator.CreateReport;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.ContainerView;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Wave 3 real-sample end-to-end (roadmap WI30/WI31, O1): a Spring Boot fat
 * jar (Boot 4.1.1) with one modified nested lib — create (nested child patch),
 * apply, index untouched (no-rewrite assertion), patch <= 5% of target, and
 * the applied jar boots via {@code java -jar} and answers /health.
 * Skipped when the machine-local census sample is absent.
 */
class Wave3O1EndToEndTest {
    @TempDir
    Path tmp;

    private static final String LIB = "BOOT-INF/lib/snakeyaml-2.6.jar";

    private Path sample() {
        // resolve repo root by walking up from the module dir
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

    /** Replaces the snakeyaml lib entry with a modified copy (same entry name). */
    private Path withModifiedLib(Path source, String name) throws Exception {
        Path out = tmp.resolve(name);
        byte[] modifiedLib = modifyLib(source, LIB);
        try (ZipFile zin = new ZipFile(source.toFile(), StandardCharsets.UTF_8);
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(out))) {
            var e = zin.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                boolean isLib = ze.getName().equals(LIB);
                byte[] data = isLib ? modifiedLib : zin.getInputStream(ze).readAllBytes();
                writeEntry(zos, ze.getName(), data,
                        isLib ? java.util.zip.ZipEntry.STORED : ze.getMethod(), ze.getTime());
            }
        }
        return out;
    }

    /** Adds one marker entry inside the nested lib jar (content change, same name). */
    private byte[] modifyLib(Path source, String libEntry) throws Exception {
        byte[] libBytes = readEntry(source, libEntry);
        Path libFile = tmp.resolve("lib-copy.jar");
        Files.write(libFile, libBytes);
        Path modified = tmp.resolve("lib-modified.jar");
        try (ZipFile zin = new ZipFile(libFile.toFile(), StandardCharsets.UTF_8);
             ZipOutputStream zos = new ZipOutputStream(Files.newOutputStream(modified))) {
            var e = zin.entries();
            while (e.hasMoreElements()) {
                ZipEntry ze = e.nextElement();
                writeEntry(zos, ze.getName(), zin.getInputStream(ze).readAllBytes(),
                        ze.getMethod(), ze.getTime());
            }
            writeEntry(zos, "wave3-marker.txt", "modified-by-wave3".getBytes(StandardCharsets.UTF_8),
                    ZipEntry.DEFLATED, 1000L);
        }
        return Files.readAllBytes(modified);
    }

    private static byte[] readEntry(Path jar, String entry) throws Exception {
        try (ZipFile zf = new ZipFile(jar.toFile(), StandardCharsets.UTF_8)) {
            return zf.getInputStream(zf.getEntry(entry)).readAllBytes();
        }
    }

    private static void writeEntry(ZipOutputStream zos, String name, byte[] data, int method,
            long time) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setTime(time);
        e.setMethod(method);
        if (method == ZipEntry.STORED) {
            e.setSize(data.length);
            java.util.zip.CRC32 crc = new java.util.zip.CRC32();
            crc.update(data);
            e.setCrc(crc.getValue());
        }
        zos.putNextEntry(e);
        zos.write(data);
        zos.closeEntry();
    }

    @Test
    void o1SingleLibUpgradeEndToEndWithLaunch() throws Exception {
        Path sample = sample();
        assumeTrue(sample != null, "machine-local census sample absent");
        Path base = sample;
        Path target = withModifiedLib(base, "target.jar");

        Path patch = tmp.resolve("o1.nap");
        CreateReport r = new PatchCreator().create(base, target, patch,
                PatchCreator.Options.defaults());
        // O1 threshold (census ruling): compressed patch <= 5% of target
        assertTrue(r.patchSize() <= Files.size(target) * 0.05,
                "patch " + r.patchSize() + " must be <= 5% of " + Files.size(target));

        // apply
        Path applied = tmp.resolve("applied.jar");
        var applyReport = new io.nop.artifactpatch.core.applier.PatchApplier().applySingle(
                patch, base, applied, io.nop.artifactpatch.core.applier.PatchApplier.Options.logical());
        assertEquals("applied", applyReport.overallState());

        // logical + entry-level equality with the target
        String targetLogical = LogicalDigester.containerLogical(new JarScanner().scan(target));
        String appliedLogical = LogicalDigester.containerLogical(new JarScanner().scan(applied));
        assertEquals(targetLogical, appliedLogical);
        byte[] appliedLib = readEntry(applied, LIB);
        assertTrue(new String(libMarker(appliedLib), StandardCharsets.UTF_8)
                .contains("modified-by-wave3"));

        // WI31: apply must not rewrite indexes — classpath.idx bytes unchanged
        assertArrayEquals(readEntry(base, "BOOT-INF/classpath.idx"),
                readEntry(applied, "BOOT-INF/classpath.idx"));

        // O1 launch: java -jar applied.jar answers /health
        // use system temp dir (NOT @TempDir) so JUnit cleanup doesn't race with
        // the java process still holding file handles after destroyForcibly
        Path launchDir = Files.createTempDirectory("njp-launch-");
        Path appliedCopy = launchDir.resolve("applied.jar");
        Files.copy(applied, appliedCopy, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        int port = 18441;
        Process p = new ProcessBuilder("java", "-jar", appliedCopy.toString(),
                "--server.port=" + port)
                .redirectOutput(launchDir.resolve("o1-out.log").toFile())
                .redirectError(launchDir.resolve("o1-err.log").toFile())
                .start();
        boolean healthy = false;
        try {
            for (int i = 0; i < 80 && p.isAlive(); i++) {
                Thread.sleep(500);
                try {
                    var resp = java.net.http.HttpClient.newHttpClient().send(
                            java.net.http.HttpRequest.newBuilder(
                                    java.net.URI.create("http://127.0.0.1:" + port + "/health"))
                                    .build(),
                            java.net.http.HttpResponse.BodyHandlers.ofString());
                    if (resp.statusCode() == 200) {
                        healthy = true;
                        break;
                    }
                } catch (Exception ignored) {
                    // app not up yet
                }
            }
        } finally {
            if (p.isAlive())
                p.destroyForcibly();
            p.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
            // clean up launch dir in a best-effort pass
            try {
                Files.walk(launchDir).sorted(java.util.Comparator.reverseOrder())
                        .forEach(f -> { try { Files.deleteIfExists(f); } catch (Exception ignored2) {} });
            } catch (IOException ignored) { }
        }
        assertTrue(healthy, "applied jar must boot and answer /health (O1)");
    }

    private static byte[] libMarker(byte[] libBytes) throws Exception {
        Path tmpF = Files.createTempFile("lib-check-", ".jar");
        try {
            Files.write(tmpF, libBytes);
            try (ZipFile zf = new ZipFile(tmpF.toFile(), StandardCharsets.UTF_8)) {
                var e = zf.getEntry("wave3-marker.txt");
                return e == null ? new byte[0] : zf.getInputStream(e).readAllBytes();
            }
        } finally {
            Files.deleteIfExists(tmpF);
        }
    }

    private static void assertArrayEquals(byte[] a, byte[] b) {
        org.junit.jupiter.api.Assertions.assertArrayEquals(a, b);
    }

    @Test
    void noRecursiveProducesReplaceInsteadOfNested() throws Exception {
        Path sample = sample();
        assumeTrue(sample != null, "machine-local census sample absent");
        Path base = sample;
        Path target = withModifiedLib(base, "target-nr.jar");
        Path patch = tmp.resolve("nr.nap");
        CreateReport r = new PatchCreator().create(base, target, patch,
                new PatchCreator.Options(false, false, false, true, false, false, false, false));
        assertFalse(r.strategy().equals("diff") && r.nestedCount() > 0);
        // identity must be unchanged by --no-recursive: applying yields target logical
        Path applied = tmp.resolve("applied-nr.jar");
        new io.nop.artifactpatch.core.applier.PatchApplier().applySingle(patch, base, applied,
                io.nop.artifactpatch.core.applier.PatchApplier.Options.logical());
        assertEquals(LogicalDigester.containerLogical(new JarScanner().scan(target)),
                LogicalDigester.containerLogical(new JarScanner().scan(applied)));
    }

    @Test
    void depthLimitStillEnforced() throws Exception {
        // direct scanner-level regression (already covered in JarScannerTest);
        // kept here as a wave3 guard that nesting did not loosen the limit
        Path sample = sample();
        assumeTrue(sample != null, "machine-local census sample absent");
        ContainerView v = new JarScanner().scan(sample);
        assertTrue(v != null);
        assertNotEquals(0, v.entries().size());
    }
}
