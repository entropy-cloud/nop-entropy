package io.nop.ib.runtime;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Single source of truth for every tunable timeout in nop-ib (plan 2609, W2).
 *
 * <p>Before this class each timeout was read inline from its consumer
 * ({@code ServiceCore}, {@code MavenFallback}, {@code JUnitForkExecutor},
 * {@code TestConfig}, {@code JUnitWorkerPool}, {@code TaskRunner},
 * {@code ModelRefresher}, {@code SurefireBridge}) — the service could not
 * publish them over {@code GET /v1/health} and the ib-run client had to
 * hardcode its own matching deadline.
 *
 * <p><b>Dynamic reads by contract:</b> every method re-reads its sysprop on
 * each call (no {@code static final} caching) so tests can override
 * properties within one JVM and long-lived service objects pick up the
 * configured value at their natural construction point, exactly as before.
 *
 * <p>Sysprop names and defaults are frozen — they are load-bearing contract
 * (AGENTS.md commands section, owner doc, and every prior IB-FIX note that
 * cites them).
 */
public final class IbTimeouts {
    /** ServiceCore stall watchdog (IB-FIX-6): nop.ib.jobStallTimeoutMillis, 30 min. */
    public static final long DEFAULT_JOB_STALL_TIMEOUT_MILLIS = 30 * 60 * 1000L;

    private IbTimeouts() {
    }

    /** RUNNING job silent > this many ms is declared FAILED. */
    public static long jobStallTimeoutMillis() {
        long v = Long.getLong("nop.ib.jobStallTimeoutMillis", DEFAULT_JOB_STALL_TIMEOUT_MILLIS);
        return v > 0 ? v : DEFAULT_JOB_STALL_TIMEOUT_MILLIS;
    }

    /** Maven delegation bound; minutes, was 60min → 10min governance (2026-11-20). */
    public static Duration mavenDelegationTimeout() {
        return Duration.ofMinutes(positiveOr("nop.ib.maven.timeout", 10));
    }

    /**
     * Gate acquisition bound (IB-FIX-8): default delegation timeout + 60s slack.
     * Kept relative to the delegation timeout on purpose — the slack semantic
     * is "the gate must not outwait the work it guards".
     */
    public static long mavenGateTimeoutMillis(Duration delegationTimeout) {
        long dflt = delegationTimeout.toMillis() + 60_000L;
        return positiveOr("nop.ib.mavenGateTimeoutMillis", dflt);
    }

    /** Per-fork JUnit batch watchdog, seconds (design 02 §七). Clamped by maxForkTimeout(). */
    public static Duration forkTimeout() {
        return clampForkTimeout(positiveOr("nop.ib.forkTimeoutSeconds", 300));
    }

    /**
     * Single-test-execution hard ceiling, seconds (2026-12-21): a unit test
     * class must never run unbounded — the default 30min caps even a project
     * that raises {@code test.forkTimeoutSeconds} past it. Configurable via
     * {@code nop.ib.maxForkTimeoutSeconds}.
     */
    public static long maxForkTimeoutSeconds() {
        return positiveOr("nop.ib.maxForkTimeoutSeconds", 1800);
    }

    static Duration clampForkTimeout(long seconds) {
        long max = maxForkTimeoutSeconds();
        return Duration.ofSeconds(Math.min(seconds, max));
    }

    /** Codegen task watchdog, ms (design 08 §三). */
    public static Duration taskTimeout() {
        return Duration.ofMillis(positiveOr("nop.ib.taskTimeoutMillis", 300_000));
    }

    /** model refresh per-chunk Maven bound, minutes (2026-11-26 calibration). */
    public static Duration refreshMavenTimeout() {
        return Duration.ofMinutes(positiveOr("nop.ib.refreshMavenTimeoutMinutes", 30));
    }

    /** batched widened-module surefire delegation bound, minutes. */
    public static Duration mavenBatchTimeout() {
        return Duration.ofMinutes(positiveOr("nop.ib.maven.batchTimeout", 30));
    }

    /**
     * Reads a timeout sysprop and falls back to {@code dflt} on non-positive
     * values (0/negative would make {@code waitFor} fire instantly and surface
     * as a misleading "timed out" instead of a configuration error).
     */
    private static long positiveOr(String prop, long dflt) {
        long v = Long.getLong(prop, dflt);
        return v > 0 ? v : dflt;
    }

    /**
     * Face for {@code GET /v1/health}. Values are the service-global defaults —
     * a project's {@code nop-ib.config.json} may override the fork timeout
     * ({@code test.forkTimeoutSeconds}) at test-dispatch time.
     */
    public static Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("jobStallTimeoutMillis", jobStallTimeoutMillis());
        m.put("mavenDelegationTimeoutMillis", mavenDelegationTimeout().toMillis());
        m.put("mavenGateTimeoutMillis", mavenGateTimeoutMillis(mavenDelegationTimeout()));
        m.put("forkTimeoutMillis", forkTimeout().toMillis());
        m.put("maxForkTimeoutMillis", maxForkTimeoutSeconds() * 1000L);
        m.put("taskTimeoutMillis", taskTimeout().toMillis());
        m.put("refreshMavenTimeoutMillis", refreshMavenTimeout().toMillis());
        m.put("mavenBatchTimeoutMillis", mavenBatchTimeout().toMillis());
        return m;
    }
}
