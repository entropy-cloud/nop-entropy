package io.nop.ib.cli;

import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-05 defect pin (rm14-WI9 session): in the {@code model-stale} fallback,
 * {@code runMavenModuleTest} delegated to Maven and, when neither the Maven
 * output nor {@code target/surefire-reports} yielded a summary, only appended a
 * warning while leaving {@code exitCode = 0}. The CLI therefore printed
 * {@code run=0 failed=0} and exited 0 — indistinguishable from a genuine
 * all-green run. Observed live: rpg-engine (1018 tests) reported {@code run=0}
 * with exit 0 after the {@code .nop-ib} model went stale, i.e. a silent fake
 * green.
 *
 * <p>Fix: {@link SurefireBridge#moduleHasTestSources} distinguishes "module has
 * no tests" (warning only) from "module has tests but the summary is unreadable"
 * (hard failure). This test pins the discriminator itself.</p>
 */
class TestMavenDelegationFakeGreenGuard {

    private static IbModule moduleAt(Path basedir) {
        return IbModule.fromMap(Map.of("artifactId", "probe", "basedir", basedir.toString()));
    }

    private static IbModule moduleWithRelativeBasedir(String basedir) {
        return IbModule.fromMap(Map.of("artifactId", "probe", "basedir", basedir));
    }

    @Test
    void moduleWithoutTestTreeHasNoTestSources() throws Exception {
        Path root = Files.createTempDirectory("ib-fakegreen-none-");
        try {
            Files.createDirectories(root.resolve("src/main/java"));
            assertFalse(SurefireBridge.moduleHasTestSources(root, moduleAt(root)));
        } finally {
            deleteTree(root);
        }
    }

    @Test
    void moduleWithTestJavaHasTestSources() throws Exception {
        Path root = Files.createTempDirectory("ib-fakegreen-some-");
        try {
            Path pkg = root.resolve("src/test/java/demo");
            Files.createDirectories(pkg);
            Files.writeString(pkg.resolve("ProbeTest.java"), "class ProbeTest {}\n");
            assertTrue(SurefireBridge.moduleHasTestSources(root, moduleAt(root)));
        } finally {
            deleteTree(root);
        }
    }

    @Test
    void emptyTestTreeIsNotTestSources() throws Exception {
        Path root = Files.createTempDirectory("ib-fakegreen-empty-");
        try {
            Files.createDirectories(root.resolve("src/test/java"));
            assertFalse(SurefireBridge.moduleHasTestSources(root, moduleAt(root)));
        } finally {
            deleteTree(root);
        }
    }

    @Test
    void nullModuleIsSafe() {
        assertFalse(SurefireBridge.moduleHasTestSources(Path.of("."), null));
    }

    @Test
    void relativeBasedirResolvesAgainstRepoRootNotProcessCwd() throws Exception {
        Path root = Files.createTempDirectory("ib-fakegreen-rel-");
        try {
            Path pkg = root.resolve("demo/src/test/java/demo");
            Files.createDirectories(pkg);
            Files.writeString(pkg.resolve("ProbeTest.java"), "class ProbeTest {}\n");
            IbModule module = moduleWithRelativeBasedir("demo");
            assertTrue(SurefireBridge.moduleHasTestSources(root, module),
                    "relative basedir must resolve against repoRoot, not the process CWD");
            assertFalse(SurefireBridge.moduleHasTestSources(root, moduleWithRelativeBasedir("no-such-module")),
                    "unknown relative basedir must not report test sources");
        } finally {
            deleteTree(root);
        }
    }

    @Test
    void relativeBasedirEmptyTestTreeIsNoTestSources() throws Exception {
        Path root = Files.createTempDirectory("ib-fakegreen-rel-empty-");
        try {
            Files.createDirectories(root.resolve("demo/src/test/java"));
            assertFalse(SurefireBridge.moduleHasTestSources(root, moduleWithRelativeBasedir("demo")));
        } finally {
            deleteTree(root);
        }
    }

    private static void deleteTree(Path root) throws Exception {
        if (Files.exists(root)) {
            try (var s = Files.walk(root)) {
                s.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }
}
