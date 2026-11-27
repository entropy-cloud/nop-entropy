package io.nop.ib.junit;

import io.nop.ib.compile.ClasspathMaterializer;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression (fork failure diagnosability): a failed fork must leave its FULL
 * stdout+stderr plus the runner's result document (with stackTrace) in a
 * predictable file under {@code _tmp/nop-ib/fork-logs/}, referenced by a
 * {@code forkLog} summary field and a {@code fork log:} warning; a green fork
 * must NOT write any log. Runs a real IbJUnitRunner fork against the probe
 * classes compiled into nop-ib's own target/test-classes.
 */
class TestForkLogDump {

    private static final String FAILURE_MARKER = "nop-ib-fork-log-probe intentional failure";

    private static List<String> testClasspathEntries() {
        List<String> entries = new ArrayList<>();
        for (String e : System.getProperty("java.class.path").split(java.io.File.pathSeparator)) {
            if (!e.isBlank())
                entries.add(Path.of(e).toAbsolutePath().toString());
        }
        return entries;
    }

    private static IbModule nopIbModule(Path repoRoot) throws IOException {
        IbModule module = new IbModule();
        module.setArtifactId("nop-ib");
        // relative basedir: IbModel.resolve joins repoRoot + basedir
        // unconditionally (new File(parent, child)), so the fork cwd becomes
        // repoRoot/nop-ib — created here, empty is fine for the runner
        Files.createDirectories(repoRoot.resolve("nop-ib"));
        module.setBasedir("nop-ib");
        return module;
    }

    private static IbModel model(Path repoRoot) {
        IbModel model = new IbModel();
        model.setRepoRoot(repoRoot.toAbsolutePath().toString());
        model.setLocalRepo(Path.of(System.getProperty("user.home"), ".m2", "repository").toString());
        return model;
    }

    private static List<Path> forkLogs(Path repoRoot) throws IOException {
        Path dir = repoRoot.resolve("_tmp/nop-ib/fork-logs");
        if (!Files.isDirectory(dir))
            return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.toList();
        }
    }

    @Test
    void failedForkDumpsFullLogWithStack(@TempDir Path repoRoot) throws Exception {
        JUnitForkExecutor executor = new JUnitForkExecutor(model(repoRoot));
        JUnitForkExecutor.ForkResult r = executor.execute(
                nopIbModule(repoRoot),
                new ClasspathMaterializer.Materialized(testClasspathEntries(), List.of()),
                List.of(ForkLogFailureProbe.class.getName()));

        assertEquals(1, r.exitCode(), "failing probe must fail the fork");
        Object logPath = r.summary().get("forkLog");
        assertTrue(logPath != null, "forkLog path must be in the summary: " + r.summary());
        assertTrue(r.warnings().stream().anyMatch(w -> w.startsWith("fork log: ")),
                "fork log warning must be emitted, got " + r.warnings());

        Path log = Path.of(String.valueOf(logPath));
        assertTrue(Files.isRegularFile(log), "fork log must exist: " + log);
        assertTrue(log.toString().contains("fork-logs"), "log must be under fork-logs: " + log);
        assertTrue(log.getFileName().toString().contains("ForkLogFailureProbe"),
                "log name must carry the probe class: " + log.getFileName());
        String content = Files.readString(log);
        assertTrue(content.contains(FAILURE_MARKER),
                "log must carry the failure stack marker, got:\n" + content);
        assertTrue(content.contains("== result document =="),
                "log must include the runner result document");
    }

    @Test
    void rerunFailureDumpCarriesRerunTag(@TempDir Path repoRoot) throws Exception {
        JUnitForkExecutor executor = new JUnitForkExecutor(model(repoRoot));
        JUnitForkExecutor.ForkResult r = executor.execute(
                nopIbModule(repoRoot),
                new ClasspathMaterializer.Materialized(testClasspathEntries(), List.of()),
                List.of(ForkLogFailureProbe.class.getName()),
                JUnitForkExecutor.DEFAULT_BATCH_TIMEOUT, "rerun");

        Object logPath = r.summary().get("forkLog");
        assertTrue(logPath != null, "rerun failure must also dump a fork log");
        assertTrue(Path.of(String.valueOf(logPath)).getFileName().toString().startsWith("nop-ib-rerun-"),
                "rerun log name must carry the rerun tag: " + logPath);
    }

    @Test
    void greenForkWritesNoLog(@TempDir Path repoRoot) throws Exception {
        JUnitForkExecutor executor = new JUnitForkExecutor(model(repoRoot));
        JUnitForkExecutor.ForkResult r = executor.execute(
                nopIbModule(repoRoot),
                new ClasspathMaterializer.Materialized(testClasspathEntries(), List.of()),
                List.of(ForkLogSuccessProbe.class.getName()));

        assertEquals(0, r.exitCode(), "green probe must pass: " + r.summary());
        assertTrue(r.summary().get("forkLog") == null, "green run must not set forkLog");
        assertTrue(forkLogs(repoRoot).isEmpty(),
                "green run must not produce a fork log, found " + forkLogs(repoRoot));
    }

    @Test
    void simpleClassNameHelper() {
        assertEquals("Cls", JUnitForkExecutor.simpleClassName("pkg.Cls$Nested"));
        assertEquals("Cls", JUnitForkExecutor.simpleClassName("Cls"));
    }
}
