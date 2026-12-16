package io.nop.ib.cli;

import io.nop.ib.service.RunTelemetry;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Appends a {@link RunLog} verdict into the rolling telemetry segments at the end
 * of every CLI invocation (compile/test/check/mvn), so a direct
 * {@code java -jar nop-ib.jar ...} leaves a durable record.
 *
 * <p>Under the service, {@link io.nop.ib.service.ServiceCore} marks the executing
 * thread with {@link #enterServiceJob()} before invoking the CLI; in that case the
 * CLI-side write is suppressed and the service writes the single authoritative
 * record (with job id, queue wait, worker budget) instead — so one job is one
 * record, never two.
 *
 * <p>Every write is best-effort: telemetry must never fail a build.
 */
public final class RunTelemetryBridge {
    private static final ThreadLocal<Boolean> UNDER_SERVICE = new ThreadLocal<>();
    private static final ThreadLocal<Map<String, Object>> LAST_VERDICT = new ThreadLocal<>();

    private RunTelemetryBridge() {
    }

    /** Marks the current thread as executing a service job (suppresses CLI writes). */
    public static void enterServiceJob() {
        UNDER_SERVICE.set(Boolean.TRUE);
        LAST_VERDICT.remove();
    }

    public static void exitServiceJob() {
        UNDER_SERVICE.remove();
        LAST_VERDICT.remove();
    }

    /**
     * The CLI verdict captured during this service job (outcome/fallback helper
     * facts the service overlay cannot recompute), or null. Consumed once.
     */
    public static Map<String, Object> takeServiceJobVerdict() {
        Map<String, Object> v = LAST_VERDICT.get();
        LAST_VERDICT.remove();
        return v;
    }

    /**
     * Records {@code log}'s verdict plus the invocation args, unless a service job
     * owns this thread (then the service writes the record instead).
     */
    static void append(Path repoRoot, RunLog log, List<String> args) {
        if (log == null)
            return;
        Map<String, Object> verdict = log.getTelemetryVerdict();
        if (verdict == null)
            return;
        if (Boolean.TRUE.equals(UNDER_SERVICE.get())) {
            // service job: hand the verdict to ServiceCore, which writes the single
            // authoritative record with job context — never a second record here
            LAST_VERDICT.set(verdict);
            return;
        }
        Map<String, Object> record = new LinkedHashMap<>(verdict);
        record.put("args", args == null ? List.of() : args);
        try {
            new RunTelemetry(repoRoot).append(record);
        } catch (RuntimeException ignored) {
            // best-effort telemetry
        }
    }
}
