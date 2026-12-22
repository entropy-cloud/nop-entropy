package io.nop.ib.cli;

import io.nop.ib.engine.IbEngine;
import io.nop.ib.json.JsonIn;
import io.nop.ib.json.JsonOut;
import io.nop.ib.junit.JUnitForkExecutor;
import io.nop.ib.model.IbModel;
import io.nop.ib.model.IbModule;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Plan 2601 Phase 3 pins (G4b, G4c, G4d, G4e):
 * <ul>
 *   <li>G4b: exit-2 partial retry merges counts &amp; preserves round-1 failures; {@link TestConfig#moduleRerunMode} defaults to failed-only;</li>
 *   <li>G4c: {@code --fail-fast} stops parallel module dispatch cleanly and reports {@code unrunModules};</li>
 *   <li>G4d: compact bounded {@code failures} / {@code diagnostics} JSON while {@link RunLog} keeps 100% untruncated details; {@link RerunFailedStore} consumes structured {@code failedEntries};</li>
 *   <li>G4e: {@code model-stale} folds redundant pre-compile into a single Maven {@code test} delegation across multi-module and root-pom changes, while still compiling test-less {@code -pl} modules.</li>
 * </ul>
 */
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class TestFeedbackPerfAndWindowsFixes {

    @Test
    void exit2PartialRetryMergesCountsAndNeverMasksRound1Failure() {
        // Case 1: round 1 had 10 passing tests + 1 missing class -> round 2 passes -> merged 11/0 EXIT_OK
        TestCommand.TestRun cleanRun = new TestCommand.TestRun("mod", List.of("A", "B"));
        cleanRun.kind = "junit-fork";
        cleanRun.summary.add(new int[]{10, 0, 0, 1});
        JUnitForkExecutor.ForkResult retryGreen = new JUnitForkExecutor.ForkResult(
                0, Map.of("tests", 1, "failures", 0, "skipped", 0), List.of());
        TestCommand.mergeExit2Retry(cleanRun, 10, 0, 1, true, retryGreen, List.of());
        assertEquals(Commands.EXIT_OK, cleanRun.exitCode);
        assertEquals(11, cleanRun.summary.get(0)[0]);
        assertEquals(0, cleanRun.summary.get(0)[1]);
        assertEquals(1, cleanRun.summary.get(0)[3]);

        // Case 2: round 1 had 1 FAILURE + 1 missing class -> round 2 passes -> MUST STAY EXIT_FAILED!
        TestCommand.TestRun redRun = new TestCommand.TestRun("mod", List.of("A", "B"));
        redRun.kind = "junit-fork";
        redRun.summary.add(new int[]{10, 1, 0, 0});
        TestCommand.appendFailedEntries(redRun, Map.of("failed", List.of(
                Map.of("class", "demo.FailA", "method", "m1()", "type", "AssertionError", "message", "boom"))));
        TestCommand.mergeExit2Retry(redRun, 10, 1, 0, true, retryGreen, List.of());
        assertEquals(Commands.EXIT_FAILED, redRun.exitCode,
                "round-2 missing-class pass must never mask round-1 failure");
        assertEquals(11, redRun.summary.get(0)[0]);
        assertEquals(1, redRun.summary.get(0)[1]);
        assertEquals(1, redRun.failedEntries.size());
        assertEquals("demo.FailA", redRun.failedEntries.get(0).get("class"));
    }

    @Test
    void testConfigModuleRerunModeDefaultsToFailedOnlyAndValidatesOverrides(@TempDir Path repo)
            throws Exception {
        String oldProp = System.getProperty("nop.ib.moduleRerunMode");
        try {
            System.clearProperty("nop.ib.moduleRerunMode");
            TestConfig def = TestConfig.load(repo, null);
            assertEquals("failed-only", def.moduleRerunMode, "default rerun mode must be failed-only");

            Files.writeString(repo.resolve("nop-ib.config.json"),
                    "{\"test\":{\"moduleRerunMode\":\"full\"}}");
            TestConfig fromCfg = TestConfig.load(repo, null);
            assertEquals("full", fromCfg.moduleRerunMode);

            System.setProperty("nop.ib.moduleRerunMode", "failed-only");
            TestConfig fromProp = TestConfig.load(repo, null);
            assertEquals("failed-only", fromProp.moduleRerunMode, "sysprop overrides config");

            System.setProperty("nop.ib.moduleRerunMode", "bogus");
            TestConfig bad = TestConfig.load(repo, null);
            assertEquals("full", bad.moduleRerunMode, "invalid sysprop falls back to valid config");
            assertTrue(bad.warnings.stream().anyMatch(w -> w.contains("nop.ib.moduleRerunMode")),
                    "invalid sysprop must emit warning: " + bad.warnings);
        } finally {
            if (oldProp == null)
                System.clearProperty("nop.ib.moduleRerunMode");
            else
                System.setProperty("nop.ib.moduleRerunMode", oldProp);
        }
    }

    @Test
    void failFastStopsParallelPlanDispatchAndReportsUnrunModules() {
        TestCommand.ModuleRunFn orig = TestCommand.moduleRunFn;
        try {
            AtomicInteger ran = new AtomicInteger();
            TestCommand.moduleRunFn = (engine, cache, force, module, classes, runner, json, out, err, workers) -> {
                int idx = ran.incrementAndGet();
                TestCommand.TestRun run = new TestCommand.TestRun(classes.get(0), classes);
                run.kind = "junit-fork";
                if (idx == 1) {
                    run.exitCode = Commands.EXIT_FAILED;
                    run.summary.add(new int[]{1, 1, 0, 0});
                } else {
                    run.exitCode = Commands.EXIT_OK;
                    run.summary.add(new int[]{1, 0, 0, 0});
                }
                return run;
            };
            List<TestCommand.PlanTask> tasks = List.of(
                    new TestCommand.PlanTask(null, List.of("m1"), 5, false),
                    new TestCommand.PlanTask(null, List.of("m2"), 4, false),
                    new TestCommand.PlanTask(null, List.of("m3"), 3, false));
            List<String> unrun = Collections.synchronizedList(new ArrayList<>());
            // budget = 1 serializes tasks so m1 fails before m2/m3 start
            Map<TestCommand.PlanTask, TestCommand.TestRun> results = TestCommand.dispatchPlanTasks(
                    null, tasks, 1, null, false, "junit", true,
                    new PrintWriter(new StringWriter()), new PrintWriter(new StringWriter()),
                    tasks.size(), new AtomicInteger(), true, unrun);
            assertEquals(1, results.size(), "only first failing task should execute under fail-fast budget=1");
            assertEquals(2, unrun.size(), "remaining 2 modules must be reported as unrun: " + unrun);
        } finally {
            TestCommand.moduleRunFn = orig;
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void testReporterBoundsFailuresAndDetailWhileRunLogKeepsFullOutput(@TempDir Path repo) throws Exception {
        TestCommand.TestRun run = new TestCommand.TestRun("big-mod", List.of("demo.BigTest"));
        run.kind = "junit-fork";
        run.exitCode = Commands.EXIT_FAILED;
        run.forkLog = repo.resolve("_tmp/nop-ib/fork-logs/big.log").toString();
        run.summary.add(new int[]{25, 25, 0, 0});

        StringBuilder bigOutput = new StringBuilder();
        String stack = """
                java.lang.AssertionError: bad value
                \tat org.junit.jupiter.api.AssertionUtils.fail(AssertionUtils.java:38)
                \tat org.junit.jupiter.api.Assertions.assertEquals(Assertions.java:100)
                \tat java.base/jdk.internal.reflect.DirectMethodHandleAccessor.invoke(DirectMethodHandleAccessor.java:103)
                \tat demo.MyBizService.compute(MyBizService.java:42)
                \tat demo.BigTest.testCase(BigTest.java:19)
                """;
        for (int i = 0; i < 25; i++) {
            Map<String, String> f = new LinkedHashMap<>();
            f.put("class", "demo.BigTest");
            f.put("method", "m" + i + "()");
            f.put("type", "java.lang.AssertionError");
            f.put("message", "msg-" + i + "-" + "z".repeat(600));
            f.put("stackTrace", stack);
            run.failedEntries.add(f);
            bigOutput.append("DETAIL-LINE-").append(i).append(':').append("x".repeat(500)).append('\n');
        }
        String tailMarker = "UNTRUNCATED-FINAL-TAIL-MARKER";
        bigOutput.append(tailMarker);
        run.output = bigOutput.toString();

        StringWriter sw = new StringWriter();
        RunLog log = RunLog.start(repo, "test");
        TestReporter.report(run, true, new PrintWriter(sw, true), log);
        log.exitCode(1);
        log.close();

        Map<String, Object> json = JsonIn.readAsMap(sw.toString().trim());
        List<Map<String, Object>> failures = (List<Map<String, Object>>) json.get("failures");
        assertNotNull(failures);
        assertEquals(TestReporter.MAX_INLINE_FAILURES, failures.size(), "inline failures capped at 20");
        assertEquals(Boolean.TRUE, json.get("failuresTruncated"));
        assertEquals(25L, ((Number) json.get("failuresTotal")).longValue());
        assertEquals(run.forkLog, json.get("forkLog"));
        assertEquals(log.getLogFile().toString(), json.get("logFile"));

        Map<String, Object> first = failures.get(0);
        assertEquals("big-mod", first.get("module"));
        assertTrue(String.valueOf(first.get("message")).length() <= TestReporter.MAX_FAILURE_MESSAGE_CHARS + 3);
        List<String> frames = (List<String>) first.get("topStackFrames");
        assertNotNull(frames);
        assertTrue(frames.get(0).startsWith("demo.MyBizService.compute"),
                "framework frames must be filtered in favor of user frames: " + frames);

        assertEquals(Boolean.TRUE, json.get("failedDetailTruncated"));
        String inlineDetail = String.valueOf(json.get("failedDetail"));
        assertFalse(inlineDetail.contains(tailMarker), "inline failedDetail must be truncated");

        String diskLog = Files.readString(log.getLogFile(), StandardCharsets.UTF_8);
        assertTrue(diskLog.contains(tailMarker), "on-disk RunLog must keep 100% untruncated detail");

        // RerunFailedStore reads structured failedEntries even without regex-formatted run.output
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        IbEngine engine = new IbEngine(repo);
        TestCommand.TestRun structuredOnly = new TestCommand.TestRun("big-mod", null);
        structuredOnly.kind = "junit-fork";
        structuredOnly.exitCode = Commands.EXIT_FAILED;
        structuredOnly.summary.add(new int[]{1, 1, 0, 0});
        structuredOnly.failedEntries.add(Map.of("class", "demo.StructuredOnlyTest", "method", "m()"));
        structuredOnly.output = "plain-non-regex-output";
        RerunFailedStore.recordLastFailed(engine, "big-mod", structuredOnly);
        assertEquals(List.of("demo.StructuredOnlyTest"),
                RerunFailedStore.readLastFailed(engine).get("big-mod"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void compileCommandBoundsInlineDiagnosticsAt30PerModule(@TempDir Path repo) {
        RunLog log = RunLog.start(repo, "compile");
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 45; i++)
            many.add("ERROR line " + i);
        Map<String, Object> feedback = new LinkedHashMap<>();
        CompileCommand.putBoundedDiagnostics(feedback, Map.of("mod-x", many), log);
        log.close();

        Map<String, Object> diags = (Map<String, Object>) feedback.get("diagnostics");
        List<?> kept = (List<?>) diags.get("mod-x");
        assertEquals(CompileCommand.MAX_INLINE_DIAGNOSTICS_PER_MODULE, kept.size());
        assertEquals(Boolean.TRUE, feedback.get("diagnosticsTruncated"));
        assertEquals(45L, ((Number) feedback.get("diagnosticsTotal")).longValue());
        assertEquals(log.getLogFile().toString(), feedback.get("logFile"));
    }

    @Test
    void modelStaleFoldsPreCompileIntoSingleMavenDelegationAndGuardsSkipTestModules(@TempDir Path repo)
            throws Exception {
        Files.writeString(repo.resolve("pom.xml"), "<project/>");
        Files.createDirectories(repo.resolve(".nop-ib"));
        Files.createDirectories(repo.resolve("modA/src/main/java/demo"));
        Files.createDirectories(repo.resolve("modA/src/test/java/demo"));
        Files.createDirectories(repo.resolve("modB/src/main/java/demo"));
        Files.createDirectories(repo.resolve("modB/src/test/java/demo"));
        Files.createDirectories(repo.resolve("modNoTest/src/main/java/demo"));
        Files.writeString(repo.resolve("modA/src/main/java/demo/A.java"), "package demo; public class A {}");
        Files.writeString(repo.resolve("modB/src/main/java/demo/B.java"), "package demo; public class B {}");
        Files.writeString(repo.resolve("modNoTest/src/main/java/demo/C.java"), "package demo; public class C {}");

        Map<String, Object> model = new LinkedHashMap<>();
        model.put("formatVersion", IbModel.FORMAT_VERSION);
        model.put("repoRoot", repo.toString());
        // Intentionally mismatch pom hash so model is stale!
        model.put("pomHashes", Map.of("pom.xml", "stale-hash-0000"));
        model.put("modules", List.of(
                modMap("modA", true),
                modMap("modB", true),
                modMap("modNoTest", false)));
        Files.writeString(repo.resolve(".nop-ib/model.json"), JsonOut.write(model));

        Path callLog = repo.resolve("mvn-calls.txt");
        boolean windows = System.getProperty("os.name").toLowerCase().contains("win");
        Path fakeMvn = repo.resolve(windows ? "fake-mvn.cmd" : "fake-mvn.sh");
        if (windows) {
            Files.writeString(fakeMvn, "@echo %*>> \"" + callLog.toAbsolutePath() + "\"\r\n@exit /b 0\r\n");
        } else {
            Files.writeString(fakeMvn, "#!/bin/sh\necho \"$*\" >> \"" + callLog.toAbsolutePath() + "\"\nexit 0\n");
            assertTrue(fakeMvn.toFile().setExecutable(true));
        }

        String oldMvn = System.getProperty("nop.ib.maven");
        try {
            System.setProperty("nop.ib.maven", fakeMvn.toString());
            IbEngine engine = new IbEngine(repo);

            // 1. Bare multi-module stale test: must invoke Maven ONCE (not compile + test) and save snapshot
            StringWriter out1 = new StringWriter();
            int exit1 = TestCommand.test(engine, List.of(), null, List.of(), false, true, false,
                    "maven", false, "junit", false, false, false, false, 0,
                    new PrintWriter(out1, true), new PrintWriter(new StringWriter(), true));
            assertEquals(Commands.EXIT_OK, exit1, out1.toString());
            List<String> calls1 = Files.readAllLines(callLog, StandardCharsets.UTF_8);
            assertEquals(1, calls1.size(), "stale bare test must invoke Maven exactly once: " + calls1);
            assertTrue(calls1.get(0).contains(":modA") && calls1.get(0).contains(":modB"),
                    "multi-module stale fallback must include all changed modules: " + calls1.get(0));
            assertTrue(Files.isRegularFile(repo.resolve(".nop-ib/source-snapshot.json")),
                    "successful folded stale run must persist SourceSnapshot");

            // 2. Root pom.xml path (no owning module): delegates whole-reactor test ONCE without crashing
            Files.deleteIfExists(callLog);
            StringWriter out2 = new StringWriter();
            int exit2 = TestCommand.test(engine, List.of("pom.xml"), null, List.of(), false, true, false,
                    "maven", false, "junit", false, false, false, false, 0,
                    new PrintWriter(out2, true), new PrintWriter(new StringWriter(), true));
            assertEquals(Commands.EXIT_OK, exit2, out2.toString());
            List<String> calls2 = Files.readAllLines(callLog, StandardCharsets.UTF_8);
            assertEquals(1, calls2.size(), "root pom.xml stale fallback must delegate once: " + calls2);
            assertTrue(calls2.get(0).trim().startsWith("test "), calls2.get(0));

            // 3. -pl :modNoTest (no testSourceDir): must NOT fold away pre-compile!
            Files.deleteIfExists(callLog);
            StringWriter out3 = new StringWriter();
            int exit3 = TestCommand.test(engine, List.of(), ":modNoTest", List.of(), false, true, false,
                    "maven", false, "junit", false, false, false, false, 0,
                    new PrintWriter(out3, true), new PrintWriter(new StringWriter(), true));
            assertEquals(Commands.EXIT_OK, exit3, out3.toString());
            List<String> calls3 = Files.readAllLines(callLog, StandardCharsets.UTF_8);
            assertEquals(1, calls3.size(), "test-less -pl module must still run pre-compile via Maven: " + calls3);
            assertTrue(calls3.get(0).contains("compile"), calls3.get(0));
        } finally {
            if (oldMvn == null)
                System.clearProperty("nop.ib.maven");
            else
                System.setProperty("nop.ib.maven", oldMvn);
        }
    }

    private static Map<String, Object> modMap(String id, boolean hasTests) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("groupId", "demo");
        m.put("artifactId", id);
        m.put("version", "1.0");
        m.put("packaging", "jar");
        m.put("basedir", id);
        m.put("sourceDirectory", id + "/src/main/java");
        m.put("testSourceDirectory", id + "/src/test/java");
        m.put("outputDirectory", id + "/target/classes");
        m.put("testOutputDirectory", id + "/target/test-classes");
        m.put("dependencies", List.of());
        m.put("compilerExecutions", List.of());
        m.put("execExecutionIds", List.of());
        m.put("surefire", hasTests ? Map.of() : Map.of("skipTests", "true"));
        m.put("externalArtifacts", List.of());
        m.put("resources", List.of());
        m.put("testResources", List.of());
        return m;
    }
}
