package io.nop.ib.cli;

import io.nop.ib.json.JsonOut;
import io.nop.ib.scope.PlanResult;

import java.io.PrintWriter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Output &amp; run-log rendering for {@link TestCommand} (DF-10 / AR-04).
 */
final class TestReporter {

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
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ok", run.exitCode == Commands.EXIT_OK);
        m.put("module", run.module);
        m.put("kind", run.kind);
        m.put("cached", "cached-up-to-date".equals(run.kind));
        m.put("selected", run.selectedClasses);
        if (!run.warnings.isEmpty())
            m.put("warnings", run.warnings);
        m.put("run", total);
        m.put("failed", failed);
        m.put("errors", errors);
        m.put("skipped", skipped);
        if (run.durationMs > 0)
            m.put("durationMs", run.durationMs);
        if (!run.output.isBlank() && !"skipped".equals(run.kind))
            m.put("failedDetail", run.output.trim());
        else if (!run.output.isBlank())
            m.put("skipReason", run.output.trim());
        if (run.exitCode == Commands.EXIT_LOCK_TIMEOUT)
            m.put("lockTimeout", true);
        String human = json ? JsonOut.write(m)
                : String.format("[nop-ib] %s (%s) tests: run=%d failed=%d errors=%d skipped=%d%s%s",
                        run.module, run.kind, total, failed, errors, skipped,
                        run.selectedClasses != null ? " (selected=" + run.selectedClasses.size() + ")" : " (full)",
                        run.warnings.isEmpty() ? "" : " warn=" + run.warnings);
        out.println(human);
        log.module(m, human);
    }
}
