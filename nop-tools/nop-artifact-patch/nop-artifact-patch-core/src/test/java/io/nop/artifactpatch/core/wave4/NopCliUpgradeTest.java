package io.nop.artifactpatch.core.wave4;

import io.nop.artifactpatch.core.applier.PatchApplier;
import io.nop.artifactpatch.core.creator.PatchCreator;
import io.nop.artifactpatch.core.digest.LogicalDigester;
import io.nop.artifactpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 实测 nop-cli 不同版本用 nop-artifact-patch 机制升级。
 * 真实 Quarkus uber-jar（54MB / 32057 条目）版本变更 → patch → apply → 验证。
 */
class NopCliUpgradeTest {
    @TempDir
    Path tmp;

    static final String NOP_CLI = "../nop-runner/nop-cli/target/nop-cli-2.0.0-BETA.1.jar";

    private Path nopCli() {
        Path dir = Path.of("").toAbsolutePath();
        for (int i = 0; i < 6; i++) {
            Path p = dir.resolve("nop-runner/nop-cli/target/nop-cli-2.0.0-BETA.1.jar");
            if (java.nio.file.Files.isRegularFile(p))
                return p;
            dir = dir.getParent();
            if (dir == null) break;
        }
        return null;
    }

    private String logicalOf(Path jar) throws Exception {
        return LogicalDigester.containerLogical(new JarScanner().scan(jar));
    }

    /** Creates a modified copy of nop-cli: updates a _vfs file and bumps manifest. */
    private Path createNopCliV2(Path source, String name) throws Exception {
        Path out = tmp.resolve(name);
        try (var zin = new ZipFile(source.toFile(), java.nio.charset.StandardCharsets.UTF_8);
             var zos = new ZipOutputStream(java.nio.file.Files.newOutputStream(out),
                     java.nio.charset.StandardCharsets.UTF_8)) {
            var entries = zin.entries();
            while (entries.hasMoreElements()) {
                ZipEntry ze = entries.nextElement();
                String n = ze.getName();
                byte[] data = zin.getInputStream(ze).readAllBytes();
                int method = ze.getMethod();
                long time = ze.getTime();

                if (n.equals("_vfs/nop/core/app.module.yaml")) {
                    // modify a config file: append upgrade marker
                    var content = new String(data, StandardCharsets.UTF_8);
                    content += "\n# upgraded by nop-artifact-patch\n";
                    data = content.getBytes(StandardCharsets.UTF_8);
                }
                if (n.equals("META-INF/MANIFEST.MF")) {
                    var content = new String(data, StandardCharsets.UTF_8);
                    content = content.replace("Implementation-Version: ",
                            "Implementation-Version: v2-patched-");
                    data = content.getBytes(StandardCharsets.UTF_8);
                }

                writeEntry(zos, n, data, method, time);
            }
            // add a new file (version marker)
            writeEntry(zos, "_vfs/upgrade-marker.txt",
                    "nop-artifact-patch-upgrade-v2".getBytes(StandardCharsets.UTF_8),
                    ZipEntry.DEFLATED, System.currentTimeMillis());
        }
        return out;
    }

    private static void writeEntry(ZipOutputStream zos, String name, byte[] data,
            int method, long time) throws java.io.IOException {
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
    void nopIbZipUpgradeCreateApplyVerify() throws Exception {
        // §5.4 "plain jar" covers any ZIP archive — file extension is irrelevant
        String home = System.getProperty("user.home");
        Path nopIbJar = Path.of(home, "nop-ib", "nop-ib.jar");
        org.junit.jupiter.api.Assumptions.assumeTrue(
                java.nio.file.Files.isRegularFile(nopIbJar), "nop-ib.jar not found");

        // create modified copy (.zip extension proves extension-agnostic support)
        Path v1 = tmp.resolve("nop-ib-v1.zip");
        Files.copy(nopIbJar, v1, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Path v2 = tmp.resolve("nop-ib-v2.zip");
        createNopCliV2(v1, "nop-ib-v2.zip");
        // rename to .zip to prove extension doesn't matter
        Files.move(v2, v2.resolveSibling("nop-ib-v2.zip"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        // create patch v1→v2
        Path patch = tmp.resolve("nop-ib-upgrade.nap");
        long t0 = System.currentTimeMillis();
        var report = new PatchCreator().create(v1, v2, patch, PatchCreator.Options.defaults());
        long createMs = System.currentTimeMillis() - t0;

        long patchSize = Files.size(patch);
        long fullSize = Files.size(v1);

        // apply patch
        Path applied = tmp.resolve("nop-ib-applied.zip");
        long t1 = System.currentTimeMillis();
        new PatchApplier().applySingle(patch, v1, applied, PatchApplier.Options.logical());
        long applyMs = System.currentTimeMillis() - t1;

        // verify logical equality
        String v2Logical = LogicalDigester.containerLogical(new JarScanner().scan(v2));
        String appliedLogical = LogicalDigester.containerLogical(new JarScanner().scan(applied));
        assertEquals(v2Logical, appliedLogical);

        System.out.println("nop-ib.zip upgrade: create=" + createMs + "ms apply=" + applyMs + "ms"
                + " patch=" + patchSize + " full=" + fullSize
                + " ratio=" + String.format("%.2f%%", 100.0 * patchSize / fullSize));
    }

    @Test
    void nopCliUpgradeCreateApplyVerify() throws Exception {
        Path source = nopCli();
        assertNotNull(source, "nop-cli jar not found");
        Path v1 = source.toAbsolutePath();
        Path v2 = createNopCliV2(v1, "nop-cli-v2.jar");

        org.junit.jupiter.api.Assertions.assertNotEquals(
                Files.size(v1), Files.size(v2), "v2 should differ from v1");

        Path patch = tmp.resolve("nop-cli-upgrade.nap");
        new PatchCreator().create(v1, v2, patch, PatchCreator.Options.defaults());

        Path applied = tmp.resolve("nop-cli-applied.jar");
        new PatchApplier().applySingle(patch, v1, applied, PatchApplier.Options.logical());
        assertEquals(logicalOf(v2), logicalOf(applied));

        var reApply = new PatchApplier().applySingle(patch, applied,
                tmp.resolve("re-applied.jar"), PatchApplier.Options.logical());
        assertEquals("already-applied", reApply.overallState());
    }
}
