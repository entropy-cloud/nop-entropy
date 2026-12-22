package io.nop.ib.cli;

import io.nop.ib.NopIbException;
import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonOut;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;
import io.nop.ib.service.BuildJob;
import io.nop.ib.service.JobBudget;
import io.nop.ib.service.ServiceCore;
import io.nop.ib.tasks.TaskConfig;
import io.nop.ib.tasks.TaskConfigLoader;
import io.nop.ib.tasks.TaskRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2600 Phase 2 regression pins covering DF-06, DF-07, DF-08, DF-09.
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestPhase2SecurityAndLifecycle {

    @Test
    void jobBudgetFloorAllowsOneAndInterruptDoesNotLeakPermit() throws Exception {
        JobBudget budget = new JobBudget(1);
        assertEquals(1, budget.acquire(), "single-permit budget must return floor 1, not 2");
        assertEquals(1, TestCommand.workerBudget(1), "TestCommand.workerBudget must preserve 1");
        assertEquals(1, budget.activeJobs());

        // interrupt a waiter on acquire(); activeJobs must remain 1 and no extra permit leaked
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        Thread waiter = new Thread(() -> {
            started.countDown();
            boolean acquired = false;
            try {
                budget.acquire();
                acquired = true;
            } catch (InterruptedException expected) {
                // interrupted before acquire
            } finally {
                if (acquired)
                    budget.release();
                done.countDown();
            }
        });
        waiter.start();
        assertTrue(started.await(5, TimeUnit.SECONDS));
        Thread.sleep(30);
        waiter.interrupt();
        assertTrue(done.await(5, TimeUnit.SECONDS));
        assertEquals(1, budget.activeJobs(), "interrupted acquire must not decrement activeJobs");
        budget.release();
        assertEquals(0, budget.activeJobs());
    }

    @Test
    void runningCancelIsNeverOverwrittenAndEntersHistory(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        ServiceCore core = new ServiceCore(1);
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch proceed = new CountDownLatch(1);
        core.cli = (args, engine, root, out, err, budget) -> {
            entered.countDown();
            try {
                proceed.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                // simulate winding down and returning 0 after cancel
            }
            return 0;
        };

        BuildJob job = core.submit(repo.toString(), "status", List.of(), false);
        assertTrue(entered.await(5, TimeUnit.SECONDS));
        assertEquals("cancelled", core.cancel(job.id));
        proceed.countDown();
        core.await(job);

        assertEquals(BuildJob.State.CANCELLED, job.state, "CANCELLED must not be overwritten by DONE");
        assertEquals(-1, job.exit);
        List<Map<String, Object>> recent = core.recentJobs(10, "cancelled");
        assertTrue(recent.stream().anyMatch(m -> job.id.equals(m.get("id"))),
                "RUNNING cancel must appear in terminal history: " + recent);
    }

    @Test
    void taskConfigLoaderSupportsPartialModuleExecMerge(@TempDir Path repo) throws Exception {
        Files.createDirectories(repo.resolve("mod-a"));
        Files.writeString(repo.resolve("nop-ib.tasks.json"), """
                [{
                  "name": "gen",
                  "trigger": "before-compile",
                  "inputs": ["src/*.in"],
                  "outputs": ["target/out.txt"],
                  "exec": {
                    "type": "java",
                    "mainClass": "example.GenMain",
                    "arguments": ["a"],
                    "classpathScope": "compile"
                  }
                }]
                """);
        Files.writeString(repo.resolve("mod-a/nop-ib.tasks.json"), """
                [{
                  "name": "gen",
                  "exec": {
                    "arguments": ["b", "c"]
                  }
                }]
                """);

        List<TaskConfig> tasks = TaskConfigLoader.loadForModule(repo, "mod-a");
        assertEquals(1, tasks.size());
        TaskConfig t = tasks.get(0);
        assertEquals("java", t.exec.type);
        assertEquals("example.GenMain", t.exec.mainClass);
        assertEquals("compile", t.exec.classpathScope,
                "partial exec override must preserve base classpathScope");
        assertEquals(List.of("b", "c"), t.exec.arguments);
    }

    @Test
    void taskRunnerKillsHungProcessOnTimeoutAndRejectsEscapingScript(@TempDir Path repo) throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Path modDir = repo.resolve("mod");
        Path classesDir = modDir.resolve("target/classes");
        Files.createDirectories(classesDir);
        Files.createDirectories(modDir.resolve("in"));
        Files.writeString(modDir.resolve("in/a.txt"), "hello");

        // compile a tiny hung main class into mod/target/classes
        Path src = modDir.resolve("HungTask.java");
        Files.writeString(src, """
                public class HungTask {
                    public static void main(String[] args) throws Exception {
                        System.err.println("starting hung task");
                        System.err.flush();
                        Thread.sleep(60_000L);
                    }
                }
                """);
        var javac = javax.tools.ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-d", classesDir.toString(), src.toString()));

        IbModel model = new IbModel();
        model.setRepoRoot(repo.toString());
        IbModule mod = new IbModule();
        mod.setGroupId("g");
        mod.setArtifactId("mod");
        mod.setVersion("1");
        mod.setBasedir("mod");
        mod.setOutputDir("mod/target/classes");
        mod.setTestOutputDir("mod/target/test-classes");
        model.addModule(mod);

        TaskConfig hungCfg = new TaskConfig("hung", "before-compile",
                List.of("in/*.txt"), List.of("out/*.txt"),
                new TaskConfig.Exec("java", "HungTask", null, List.of(), "compile"));
        TaskRunner runner = new TaskRunner(model, repo, Duration.ofMillis(400));
        long t0 = System.nanoTime();
        TaskRunner.TaskResult res = runner.run(mod, hungCfg);
        long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0);
        assertFalse(res.ok(), "hung task must fail on timeout");
        assertTrue(res.reason().contains("timed out"), "reason must mention timeout: " + res.reason());
        assertTrue(elapsedMs < 10_000, "watchdog must fire promptly, elapsedMs=" + elapsedMs);

        // escaping exec.script rejected
        TaskConfig escapeCfg = new TaskConfig("esc", "before-compile",
                List.of("in/*.txt"), List.of("out/*.txt"),
                new TaskConfig.Exec("xscript", "HungTask", "../../../etc/passwd", List.of(), "compile"));
        TaskRunner.TaskResult escRes = runner.run(mod, escapeCfg);
        assertFalse(escRes.ok(), "escaping xscript must fail");
        assertTrue(escRes.reason().contains("escapes repo root"), escRes.reason());

        // exec argument change must invalidate cached skip (CORE-04 / DF-07)
        Path genSrc = modDir.resolve("WriteTask.java");
        Files.writeString(genSrc, """
                import java.nio.file.*;
                public class WriteTask {
                    public static void main(String[] args) throws Exception {
                        Path out = Path.of("out/res.txt");
                        Files.createDirectories(out.getParent());
                        Files.writeString(out, args.length > 0 ? args[0] : "none");
                    }
                }
                """);
        assertEquals(0, javac.run(null, null, null, "-d", classesDir.toString(), genSrc.toString()));
        TaskConfig v1 = new TaskConfig("writer", "before-compile",
                List.of("in/*.txt"), List.of("out/*.txt"),
                new TaskConfig.Exec("java", "WriteTask", null, List.of("arg-v1"), "compile"));
        TaskRunner execRunner = new TaskRunner(model, repo, Duration.ofSeconds(10));
        assertEquals("executed", execRunner.run(mod, v1).kind());
        assertEquals("skipped", execRunner.run(mod, v1).kind());
        TaskConfig v2 = new TaskConfig("writer", "before-compile",
                List.of("in/*.txt"), List.of("out/*.txt"),
                new TaskConfig.Exec("java", "WriteTask", null, List.of("arg-v2"), "compile"));
        assertEquals("executed", execRunner.run(mod, v2).kind(),
                "changing exec.arguments must invalidate task fingerprint");
        assertEquals("arg-v2", Files.readString(modDir.resolve("out/res.txt")));
    }

    @Test
    void classpathCommandRejectsEscapingOutAndEscapesTrailingBackslash(@TempDir Path repo) throws Exception {
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.createDirectories(repo.resolve("mod/target/classes"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new LinkedHashMap<>());
        Map<String, Object> mod = new LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "mod");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "mod");
        mod.put("outputDirectory", "mod/target/classes");
        mod.put("dependencies", List.of());
        mod.put("externalArtifacts", List.of());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(model));

        IbEngine engine = new IbEngine(repo);
        PrintStream out = new PrintStream(new ByteArrayOutputStream());
        PrintStream err = new PrintStream(new ByteArrayOutputStream());
        assertThrows(NopIbException.class, () -> ClasspathCommand.classpath(
                engine, "mod", "main", "argfile", Path.of("../escaped.args"), false, out, err));

        // trailing backslash and newline handling in writeArgFile
        Path argFile = repo.resolve("target/test.args");
        ClasspathCommand.writeArgFile(argFile, "C:\\dir\\");
        assertEquals("-cp \"C:\\\\dir\\\\\"\n", Files.readString(argFile));
        assertThrows(NopIbException.class,
                () -> ClasspathCommand.writeArgFile(argFile, "a\n-agentlib:evil"));
    }

    @Test
    void mvnCommandBlocksForbiddenFlagsEmptyGoalsAndAllowsValueFlags(@TempDir Path repo) {
        MvnCommand.Runner orig = MvnCommand.runner;
        AtomicInteger calls = new AtomicInteger();
        MvnCommand.runner = (root, args, out, err) -> {
            calls.incrementAndGet();
            return 0;
        };
        try {
            PrintStream out = new PrintStream(new ByteArrayOutputStream());
            PrintStream err = new PrintStream(new ByteArrayOutputStream());

            assertEquals(Commands.EXIT_USAGE,
                    MvnCommand.mvn(repo, List.of("-f=/tmp/evil.xml", "install"), false, out, err));
            assertEquals(Commands.EXIT_USAGE,
                    MvnCommand.mvn(repo, List.of("-f", "/tmp/evil.xml", "install"), false, out, err));
            assertEquals(Commands.EXIT_USAGE,
                    MvnCommand.mvn(repo, List.of("-s=/tmp/settings.xml", "install"), false, out, err));
            assertEquals(Commands.EXIT_USAGE,
                    MvnCommand.mvn(repo, List.of("-DskipTests"), false, out, err),
                    "empty goal list must be rejected");
            assertEquals(0, calls.get(), "rejected invocations must never invoke Maven");

            assertEquals(Commands.EXIT_OK,
                    MvnCommand.mvn(repo, List.of("-pl", "nop-core", "-T", "1C", "install"), false, out, err),
                    "-pl <dir> and -T 1C must be accepted");
            assertEquals(1, calls.get());
        } finally {
            MvnCommand.runner = orig;
        }
    }

    @Test
    void cleanCommandRefusesDeletingDirectoryOutsideRepoBoundary(@TempDir Path repo) throws Exception {
        Path outside = Files.createTempDirectory("ib-outside-clean");
        Files.writeString(outside.resolve("keep.txt"), "do not delete");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        model.put("pomHashes", new LinkedHashMap<>());
        Map<String, Object> mod = new LinkedHashMap<>();
        mod.put("groupId", "g");
        mod.put("artifactId", "mod");
        mod.put("version", "1");
        mod.put("packaging", "jar");
        mod.put("basedir", "mod");
        mod.put("outputDirectory", outside.toAbsolutePath().toString());
        mod.put("testOutputDirectory", "mod/target/test-classes");
        mod.put("dependencies", List.of());
        mod.put("externalArtifacts", List.of());
        model.put("modules", List.of(mod));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(model));

        IbEngine engine = new IbEngine(repo);
        ByteArrayOutputStream outBuf = new ByteArrayOutputStream();
        ByteArrayOutputStream errBuf = new ByteArrayOutputStream();
        int code = CleanCommand.clean(engine, ":mod", List.of(), false,
                new PrintStream(outBuf, true, StandardCharsets.UTF_8),
                new PrintStream(errBuf, true, StandardCharsets.UTF_8));
        assertEquals(Commands.EXIT_FAILED, code);
        assertTrue(Files.exists(outside.resolve("keep.txt")),
                "directory outside repo must NOT be deleted");
        assertTrue(errBuf.toString(StandardCharsets.UTF_8).contains("outside module output boundary"));
    }
}
