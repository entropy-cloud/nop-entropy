package io.nop.jarpatch.core.wave4;

import io.nop.jarpatch.core.applier.PatchApplier;
import io.nop.jarpatch.core.creator.PatchCreator;
import io.nop.jarpatch.core.digest.LogicalDigester;
import io.nop.jarpatch.core.scanner.JarScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * 实测 nop-cli 不同版本用 nop-jar-patch 机制升级。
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

                if (n.equals("_vfs/nop/config/nop-config-defaults.application.yaml")) {
                    // modify a config file: append upgrade marker
                    var content = new String(data, StandardCharsets.UTF_8);
                    content += "\n# upgraded by nop-jar-patch\n";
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
                    "nop-jar-patch-upgrade-v2".getBytes(StandardCharsets.UTF_8),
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
    void nopCliUpgradeCreateApplyVerify() throws Exception {
        Path source = nopCli();
        org.junit.jupiter.api.Assertions.assertNotNull(source, "nop-cli jar not found");
        Path v1 = source.toAbsolutePath();
        Path v2 = createNopCliV2(v1, "nop-cli-v2.jar");

        // sanity: v1 != v2
        org.junit.jupiter.api.Assertions.assertNotEquals(Files.size(v1), Files.size(v2),
                "v2 should differ from v1");

        // Step 1: create patch v1→v2
        Path patch = tmp.resolve("nop-cli-upgrade.njp");
        long t0 = System.currentTimeMillis();
        var report = new io.nop.jarpatch.core.creator.PatchCreator().create(
                v1, v2, patch, PatchCreator.Options.defaults());
        long createMs = System.currentTimeMillis() - t0;

        // patch must be << full jar (O1 threshold ≤5%)
        long patchSize = Files.size(patch);
        long fullSize = Files.size(v1);
        assertTrue(patchSize < fullSize * 0.05,
                "patch " + patchSize + " must be < 5% of " + fullSize);

        // Step 2: apply patch to v1 → should produce v2 equivalent
        Path applied = tmp.resolve("nop-cli-applied.jar");
        long t1 = System.currentTimeMillis();
        var applyReport = new io.nop.jarpatch.core.applier.PatchApplier().applySingle(
                patch, v1, applied, PatchApplier.Options.logical());
        long applyMs = System.currentTimeMillis() - t1;
        assertEquals("applied", applyReport.overallState());

        // Step 3: verify logical equality with v2
        String v2Logical = LogicalDigester.containerLogical(new JarScanner().scan(v2));
        String appliedLogical = LogicalDigester.containerLogical(new JarScanner().scan(applied));
        assertEquals(v2Logical, appliedLogical);

        // Step 4: idempotent re-apply
        var reApply = new PatchApplier().applySingle(patch, applied,
                tmp.resolve("re-applied.jar"), PatchApplier.Options.logical());
        assertEquals("already-applied", reApply.overallState());

        System.out.println("nop-cli upgrade: create=" + createMs + "ms apply=" + applyMs + "ms"
                + " patch=" + patchSize + " full=" + fullSize
                + " ratio=" + String.format("%.2f%%", 100.0 * patchSize / fullSize));
    }

    private static void assertNotEquals(Object unexpected, Object actual) {
        org.junit.jupiter.api.Assertions.assertNotEquals(unexpected, actual);
    }

    private static void assertTrue(boolean condition, String message) {
        org.junit.jupiter.api.Assertions.assertTrue(condition, message);
    }

    private static void assertEquals(Object expected, Object actual) {
        org.junit.jupiter.api.Assertions.assertEquals(expected, actual);
    }
}
