package io.nop.ib.cli;

import io.nop.ib.json.JsonOut;
import io.nop.ib.scope.PlanResult;

import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Output &amp; run-log rendering for {@link TestCommand} (DF-10 / plan 2601 G4d).
 * Emits compact, bounded structured {@code failures} and bounded {@code failedDetail}
 * in inline JSON while always writing full untruncated output to {@link RunLog}.
 */
final class TestReporter {
    static final int MAX_INLINE_FAILURES = 20;
    static final int MAX_FAILURE_MESSAGE_CHARS = 500;
    static final int MAX_STACK_FRAMES = 8;
    static final int MAX_FAILED_DETAIL_CHARS = 8192;

    private static final List<String> FRAMEWORK_FRAME_PREFIXES = List.of(
            "org.junit.",
            "java.lang.reflect.",
            "jdk.internal.",
            "sun.reflect.",
            "io.nop.ib.junit.");

    private TestReporter() {
    }

    static void emitPlanSurface(PlanResult plan, boolean json, PrintWriter out, RunLog log) {
        boolean hasScope = plan.isPartial() || plan.isWideImpact()
                || plan.getFallbackReason() != null || !plan.getWarnings().isEmpty();
        if (!hasScope)
            return;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("partial", plan.isPartial());
        m.put("wideImpact", plan.isWideImpact());
        if (plan.getFallbackReason() != null)
            m.put("fallbackReason", plan.getFallbackReason());
        if (!plan.getWarnings().isEmpty())
            m.put("warnings", plan.getWarnings());
        String line = json ? JsonOut.write(Map.of("plan", m))
                : "[nop-ib] plan: partial=" + plan.isPartial() + " wideImpact=" + plan.isWideImpact()
                        + (plan.getFallbackReason() != null ? " fallback=" + plan.getFallbackReason() : "")
                        + (plan.getWarnings().isEmpty() ? "" : " warnings=" + plan.getWarnings());
        out.println(line);
        log.line(json ? line : JsonOut.write(Map.of("plan", m)));
    }

    static void report(TestCommand.TestRun run, boolean json, PrintWriter out, RunLog log) {
        int total = 0, failed = 0, errors = 0, skipped = 0;
        for (int[] s : run.summary) {
            total += s[0];
            failed += s[1];
            errors += s[2];
            skipped += s[3];
        }
        // 2026-12-07 defect pin (coblab-tal rm27-WI1 field report): the Maven
        // fallback (`ib test` -> MavenFallback.delegate) can fail without any
        // parseable surefire counts — a compilation failure emits no "Tests run"
        // summary line and no TEST-*.xml reports, and a forked-JVM crash
        // (e.g. UnsupportedClassVersionError) can leave the parsed counts at all
        // zeros. The reporter then printed "run=0 failed=0" on a red run and the
        // reporting surface contradicted the exit code: agents keying on the
        // stdout summary misread the failure as green. Rule: a failed run must
        // never report failed=0 — when the counts cannot be attributed, report
        // them as unknown (failed=-1 / "failed=unknown" + countsUnknown) and let
        // the nonzero exit carry the verdict.
        boolean countsUnknown = run.exitCode != Commands.EXIT_OK && (failed + errors) == 0;
        // review F-nop-ib-part2-08: report() must not mutate the caller's TestRun
        // (a run can be reported more than once; appending here duplicated the
        // warning on every report). The note goes into the report payload only.
        List<String> reportWarnings = new ArrayList<>(run.warnings);
        if (countsUnknown) {
            failed = -1;
            reportWarnings.add("test counts unknown: the run failed without parseable surefire "
                    + "counts (compile failure or forked-JVM crash?); failed is reported as "
                    + "unknown (-1), never as a fake 0");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", run.exitCode == Commands.EXIT_OK);
        m.put("module", run.module);
        m.put("kind", run.kind);
        m.put("cached", "cached-up-to-date".equals(run.kind));
        m.put("selected", run.selectedClasses);
        if (run.partial)
            m.put("partial", true);
        if (run.failFast)
            m.put("failFast", true);
        if (!run.unrunClasses.isEmpty())
            m.put("unrunClasses", run.unrunClasses);
        if (!reportWarnings.isEmpty())
            m.put("warnings", reportWarnings);
        m.put("run", total);
        m.put("failed", failed);
        m.put("errors", errors);
        m.put("skipped", skipped);
        if (countsUnknown)
            m.put("countsUnknown", true);
        if (run.durationMs > 0)
            m.put("durationMs", run.durationMs);

        String logPath = log != null && log.getLogFile() != null ? log.getLogFile().toString() : null;
        if (!run.failedEntries.isEmpty()) {
            List<Map<String, Object>> compact = compactFailures(run.module, run.failedEntries);
            m.put("failures", compact);
            if (run.failedEntries.size() > MAX_INLINE_FAILURES) {
                m.put("failuresTruncated", true);
                m.put("failuresTotal", run.failedEntries.size());
            }
            if (logPath != null)
                m.put("logFile", logPath);
        }
        if (run.forkLog != null && !run.forkLog.isBlank())
            m.put("forkLog", run.forkLog);

        String fullDetail = run.output == null ? "" : run.output.trim();
        if (!fullDetail.isEmpty() && !"skipped".equals(run.kind)) {
            if (fullDetail.length() > MAX_FAILED_DETAIL_CHARS) {
                String suffix = "\n... (truncated; full output in "
                        + (logPath != null ? logPath : "run log") + ")";
                m.put("failedDetail", fullDetail.substring(0, MAX_FAILED_DETAIL_CHARS) + suffix);
                m.put("failedDetailTruncated", true);
                if (logPath != null)
                    m.put("logFile", logPath);
            } else {
                m.put("failedDetail", fullDetail);
            }
        } else if (!fullDetail.isEmpty()) {
            m.put("skipReason", fullDetail);
        }
        if (run.exitCode == Commands.EXIT_MAVEN_TIMEOUT)
            m.put("lockTimeout", true);
        // plan 2698 (WI-IB1): quarantine facts in the response JSON
        if (!run.quarantined.isEmpty()) {
            m.put("quarantined", run.quarantined);
            m.put("quarantinedCount", run.quarantinedCount);
        }
        String failedText = countsUnknown ? "unknown" : String.valueOf(failed);
        String human = json ? JsonOut.write(m)
                : String.format("[nop-ib] %s (%s) tests: run=%d failed=%s errors=%d skipped=%d%s%s%s",
                        run.module, run.kind, total, failedText, errors, skipped,
                        run.selectedClasses != null ? " (selected=" + run.selectedClasses.size() + ")" : " (full)",
                        run.partial ? " [partial/fail-fast]" : "",
                        run.warnings.isEmpty() ? "" : " warn=" + run.warnings);
        out.println(human);
        if (log != null)
            log.module(m, human, "skipped".equals(run.kind) ? null : fullDetail);
    }

    static List<Map<String, Object>> compactFailures(String module, List<Map<String, String>> entries) {
        int limit = Math.min(entries.size(), MAX_INLINE_FAILURES);
        List<Map<String, Object>> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            Map<String, String> src = entries.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("module", module);
            item.put("class", src.getOrDefault("class", ""));
            item.put("method", src.getOrDefault("method", ""));
            item.put("type", src.getOrDefault("type", ""));
            String msg = src.getOrDefault("message", "");
            if (msg.length() > MAX_FAILURE_MESSAGE_CHARS)
                msg = msg.substring(0, MAX_FAILURE_MESSAGE_CHARS) + "...";
            item.put("message", msg);
            List<String> frames = extractTopStackFrames(src.get("stackTrace"), MAX_STACK_FRAMES);
            if (!frames.isEmpty())
                item.put("topStackFrames", frames);
            out.add(item);
        }
        return out;
    }

    /**
     * Extracts up to {@code limit} stack frames from a throwable stack trace,
     * preferring user frames by filtering JUnit/JDK reflection boilerplate first
     * (falling back to unfiltered leading frames if every frame is framework code).
     */
    static List<String> extractTopStackFrames(String stackTrace, int limit) {
        if (stackTrace == null || stackTrace.isBlank() || limit <= 0)
            return List.of();
        List<String> userFrames = new ArrayList<>();
        List<String> allFrames = new ArrayList<>();
        for (String rawLine : stackTrace.split("\\r?\\n")) {
            String trimmed = rawLine.trim();
            if (!trimmed.startsWith("at "))
                continue;
            String frame = trimmed.substring(3).trim();
            if (allFrames.size() < limit)
                allFrames.add(frame);
            if (!isFrameworkFrame(frame) && userFrames.size() < limit)
                userFrames.add(frame);
        }
        return userFrames.isEmpty() ? allFrames : userFrames;
    }

    private static boolean isFrameworkFrame(String frame) {
        int paren = frame.indexOf('(');
        int slash = frame.lastIndexOf('/', paren >= 0 ? paren : frame.length());
        String normalized = slash >= 0 ? frame.substring(slash + 1) : frame;
        for (String prefix : FRAMEWORK_FRAME_PREFIXES) {
            if (normalized.startsWith(prefix))
                return true;
        }
        return false;
    }
}
