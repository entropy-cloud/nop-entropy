package io.nop.ib.cli;

import org.junit.jupiter.api.Test;

import java.io.PrintWriter;
import java.io.StringWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 2026-12-07 defect pin (coblab-tal rm27-WI1 execution-seat field report): the
 * {@code ib test} Maven fallback path can fail without any parseable surefire
 * counts. A compilation failure emits no "Tests run" summary line and writes no
 * {@code TEST-*.xml} reports, so {@code SurefireReportParser} yields an empty
 * summary; a forked-JVM crash (e.g. {@code UnsupportedClassVersionError}) can
 * leave the parsed counts at all zeros. {@link TestReporter} then printed
 * {@code run=0 failed=0} on a red run — the stdout summary contradicted the
 * nonzero exit code and the BUILD FAILURE visible only in the run log, so an
 * agent keying on the summary misread the failure as green.
 *
 * <p>Fix: a failed run must never report {@code failed=0}. When the counts
 * cannot be attributed ({@code exitCode != EXIT_OK && failed+errors == 0}) the
 * reporter reports {@code failed=-1} in JSON, {@code failed=unknown} on the
 * human line, sets {@code countsUnknown=true}, and adds an explicit warning.</p>
 */
class TestFailedCountsNeverFakeZero {

    private static String reportLine(TestCommand.TestRun run) {
        StringWriter sw = new StringWriter();
        TestReporter.report(run, false, new PrintWriter(sw, true), null);
        return sw.toString();
    }

    private static String reportJson(TestCommand.TestRun run) {
        StringWriter sw = new StringWriter();
        TestReporter.report(run, true, new PrintWriter(sw, true), null);
        return sw.toString();
    }

    private static TestCommand.TestRun run(int exitCode) {
        TestCommand.TestRun run = new TestCommand.TestRun("probe-module", null);
        run.kind = "maven-full";
        run.exitCode = exitCode;
        return run;
    }

    @Test
    void compileFailureWithNoCountsReportsUnknownNotZero() {
        // Maven BUILD FAILURE during compilation: no "Tests run" line, no XML reports
        TestCommand.TestRun run = run(Commands.EXIT_FAILED);
        run.output = "[ERROR] COMPILATION ERROR / BUILD FAILURE tail ...";
        String line = reportLine(run);
        assertFalse(line.contains("failed=0"), "failed run must never report failed=0: " + line);
        assertTrue(line.contains("failed=unknown"), line);

        String json = reportJson(run);
        assertFalse(json.contains("\"failed\":0"), json);
        assertTrue(json.contains("\"failed\":-1"), json);
        assertTrue(json.contains("\"countsUnknown\":true"), json);
        assertTrue(json.contains("\"ok\":false"), json);
    }

    @Test
    void forkCrashWithAllZeroCountsReportsUnknownNotZero() {
        // surefire forked JVM crash (e.g. UnsupportedClassVersionError): a
        // "Tests run" line may exist but attributes zero failures while Maven fails
        TestCommand.TestRun run = run(Commands.EXIT_FAILED);
        run.summary.add(new int[]{10, 0, 0, 0});
        String line = reportLine(run);
        assertFalse(line.contains("failed=0"), line);
        assertTrue(line.contains("failed=unknown"), line);
    }

    @Test
    void reportDoesNotMutateTheTestRun() {
        // review F-nop-ib-part2-08: report() previously appended the countsUnknown
        // note to run.warnings — reporting the same run twice duplicated the
        // warning and the mutation leaked into the run log
        TestCommand.TestRun run = run(Commands.EXIT_FAILED);
        reportJson(run);
        int afterFirst = run.warnings.size();
        reportJson(run);
        assertTrue(jsonContainsWarningOnce(run), "report must carry the countsUnknown note");
        assertEquals(afterFirst, run.warnings.size(),
                "report() must not mutate run.warnings");
    }

    private static boolean jsonContainsWarningOnce(TestCommand.TestRun run) {
        StringWriter sw = new StringWriter();
        TestReporter.report(run, true, new PrintWriter(sw, true), null);
        String json = sw.toString();
        int first = json.indexOf("test counts unknown");
        return first >= 0 && json.indexOf("test counts unknown", first + 1) < 0;
    }

    @Test
    void greenRunStillReportsNumericZero() {
        TestCommand.TestRun run = run(Commands.EXIT_OK);
        run.summary.add(new int[]{7, 0, 0, 1});
        String line = reportLine(run);
        assertTrue(line.contains("failed=0"), line);
        assertFalse(line.contains("countsUnknown"), line);
        assertFalse(line.contains("failed=unknown"), line);
    }

    @Test
    void genuineTestFailureKeepsAttributedCount() {
        TestCommand.TestRun run = run(Commands.EXIT_FAILED);
        run.summary.add(new int[]{12, 3, 0, 0});
        String line = reportLine(run);
        assertTrue(line.contains("failed=3"), line);
        assertFalse(line.contains("failed=unknown"), line);
    }

    @Test
    void successfulRunHasNoCountsUnknownMarker() {
        TestCommand.TestRun run = run(Commands.EXIT_OK);
        run.summary.add(new int[]{5, 0, 0, 0});
        assertFalse(reportJson(run).contains("countsUnknown"));
    }
}
