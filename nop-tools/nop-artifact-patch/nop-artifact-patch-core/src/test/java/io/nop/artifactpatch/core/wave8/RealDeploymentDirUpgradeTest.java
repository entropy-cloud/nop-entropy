package io.nop.artifactpatch.core.wave8;

import io.nop.artifactpatch.core.dir.DirScanner;
import io.nop.artifactpatch.core.dir.DirSplicer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Wave 8 WI57: real unpacked deployment directory upgrade — copy ~/nop-ib
 * (real deployment: bin/, nop-ib.jar, README.md), create dir diff with a
 * README change + upgrade marker, splice, verify the upgraded tree matches
 * the target exactly AND the upgraded nop-ib.jar still starts (exit 0).
 */
class RealDeploymentDirUpgradeTest {
    @TempDir
    Path tmp;

    private Path nopIbDir() {
        Path home = Path.of(System.getProperty("user.home"), "nop-ib");
        return Files.isDirectory(home) ? home : null;
    }

    @Test
    void realNopIbDeploymentDirUpgrade() throws Exception {
        Path source = nopIbDir();
        org.junit.jupiter.api.Assumptions.assumeTrue(source != null, "~/nop-ib not found");

        // base = copy of real deployment
        Path base = tmp.resolve("deployment-v1");
        copyDir(source, base);

        // target = copy + README change + upgrade marker
        Path target = tmp.resolve("deployment-v2");
        copyDir(source, target);
        String readme = Files.readString(target.resolve("README.md"), StandardCharsets.UTF_8);
        Files.writeString(target.resolve("README.md"),
                readme + "\nupgraded-by: nop-artifact-patch\n", StandardCharsets.UTF_8);
        Files.writeString(target.resolve("UPGRADED"),
                "v2-" + System.currentTimeMillis(), StandardCharsets.UTF_8);

        // diff → splice (WI54)
        var splicer = new DirSplicer();
        var ops = splicer.diff(base, target);
        assertEquals(2, ops.size(), "README put + UPGRADED put");
        Path upgraded = tmp.resolve("deployment-upgraded");
        splicer.splice(base, ops, upgraded);

        // upgraded tree must exactly match target (identity equality)
        var scanner = new DirScanner();
        var t = scanner.scan(target);
        var u = scanner.scan(upgraded);
        assertEquals(t.entries().size(), u.entries().size());
        for (int i = 0; i < t.entries().size(); i++) {
            assertEquals(t.entries().get(i).relativePath(), u.entries().get(i).relativePath());
            assertEquals(t.entries().get(i).sha256(), u.entries().get(i).sha256());
        }
        // base untouched (WI53 semantics)
        var b = scanner.scan(base);
        assertFalse(Files.exists(base.resolve("UPGRADED")));

        // upgraded nop-ib.jar still starts (real launch, --help exit 0)
        Path jar = findJar(upgraded);
        org.junit.jupiter.api.Assumptions.assumeTrue(jar != null, "nop-ib.jar not in deployment");
        Process p = new ProcessBuilder("java", "-jar", jar.toAbsolutePath().toString(), "--help")
                .redirectOutput(tmp.resolve("ib-out.txt").toFile())
                .redirectError(tmp.resolve("ib-err.txt").toFile())
                .start();
        assertTrue(p.waitFor(300, TimeUnit.SECONDS), "launch must finish");
        assertEquals(0, p.exitValue(), "upgraded nop-ib.jar must start: "
                + Files.readString(tmp.resolve("ib-err.txt"), StandardCharsets.UTF_8));
    }

    private Path findJar(Path dir) throws Exception {
        try (var s = Files.walk(dir)) {
            return s.filter(p -> p.getFileName().toString().endsWith(".jar"))
                    .findFirst().orElse(null);
        }
    }

    private static void copyDir(Path from, Path to) throws Exception {
        try (var s = Files.walk(from)) {
            for (Path p : s.toList()) {
                Path rel = from.relativize(p);
                Path dst = to.resolve(rel);
                if (Files.isDirectory(p)) Files.createDirectories(dst);
                else {
                    Files.createDirectories(dst.getParent());
                    Files.copy(p, dst);
                }
            }
        }
    }
}
