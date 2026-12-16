/**
 * Pure flake statistics and trend analytics (TR5).
 * Platform-agnostic (no Node fs imports) so both Node CLI/server and browser
 * viewer/console bundles can share types and calculations directly.
 */
export const FLAKE_BADGE_VARIANT = {
    flake: 'destructive',
    'persistent-red': 'destructive',
    'transient-red': 'outline',
    'stable-pass': 'secondary',
};
export const TREND_BADGE_VARIANT = {
    up: 'destructive',
    down: 'default',
    flat: 'secondary',
};
export const DEFAULT_FLAKE_WINDOW = 20;
const TREND_DIRECTION_THRESHOLD = 0.1;
const CLASSIFICATION_SEVERITY = {
    flake: 0,
    'persistent-red': 1,
    'transient-red': 2,
    'stable-pass': 3,
};
function isFailureStatus(status) {
    return status === 'failed' || status === 'timeout';
}
/** Order runs oldest -> newest and keep at most the newest `window` runs. */
function selectChronologicalWindow(runs, window) {
    if (window <= 0 || runs.length === 0)
        return [];
    const allHaveTimestamp = runs.every((run) => typeof run.startedAt === 'string' && run.startedAt.length > 0);
    const ordered = allHaveTimestamp
        ? [...runs].sort((a, b) => a.startedAt.localeCompare(b.startedAt))
        : [...runs];
    return ordered.slice(-window);
}
/**
 * Classify a chronological pass/fail history:
 * 1. failed === 0 -> 'stable-pass'
 * 2. last === 'fail' && failRatio >= 0.8 -> 'persistent-red'
 * 3. transitions >= 3 || (transitions === 2 && last === 'fail') -> 'flake'
 * 4. last === 'pass' (isolated red episode recovered to green) -> 'transient-red'
 * 5. otherwise (unresolved trailing failure with transitions <= 1) -> 'persistent-red'
 */
function classifySequence(history, failed, transitions) {
    if (failed === 0)
        return 'stable-pass';
    const last = history[history.length - 1];
    const failRatio = failed / history.length;
    if (last === 'fail' && failRatio >= 0.8)
        return 'persistent-red';
    if (transitions >= 3 || (transitions === 2 && last === 'fail'))
        return 'flake';
    if (last === 'pass')
        return 'transient-red';
    return 'persistent-red';
}
export function computeFlakeStats(runs, window = DEFAULT_FLAKE_WINDOW) {
    const slice = selectChronologicalWindow(runs, window);
    if (slice.length === 0)
        return [];
    const bySpec = new Map();
    for (const run of slice) {
        for (const item of run.results) {
            let seq = bySpec.get(item.spec);
            if (!seq) {
                seq = [];
                bySpec.set(item.spec, seq);
            }
            seq.push(isFailureStatus(item.status) ? 'fail' : 'pass');
        }
    }
    const stats = [];
    for (const [spec, history] of bySpec) {
        let passed = 0;
        let failed = 0;
        let transitions = 0;
        for (let i = 0; i < history.length; i += 1) {
            if (history[i] === 'fail')
                failed += 1;
            else
                passed += 1;
            if (i > 0 && history[i] !== history[i - 1])
                transitions += 1;
        }
        const flakeRate = history.length <= 1 ? 0 : Number((transitions / (history.length - 1)).toFixed(4));
        const classification = classifySequence(history, failed, transitions);
        stats.push({
            spec,
            runs: history.length,
            passed,
            failed,
            transitions,
            flakeRate,
            classification,
            history,
        });
    }
    return stats.sort((a, b) => {
        const sev = CLASSIFICATION_SEVERITY[a.classification] - CLASSIFICATION_SEVERITY[b.classification];
        if (sev !== 0)
            return sev;
        if (b.flakeRate !== a.flakeRate)
            return b.flakeRate - a.flakeRate;
        if (b.failed !== a.failed)
            return b.failed - a.failed;
        return a.spec.localeCompare(b.spec);
    });
}
export function computeTrend(runs, window = DEFAULT_FLAKE_WINDOW, topLimit = 10) {
    const slice = selectChronologicalWindow(runs, window);
    if (slice.length === 0) {
        return {
            window,
            runsAnalyzed: 0,
            direction: 'flat',
            deltaRatio: 0,
            avgDurationMs: 0,
            minDurationMs: 0,
            maxDurationMs: 0,
            series: [],
            failureTop: [],
        };
    }
    const series = [];
    const specCounts = new Map();
    for (let idx = 0; idx < slice.length; idx += 1) {
        const run = slice[idx];
        let failed = 0;
        let passed = 0;
        let sumDuration = 0;
        for (const item of run.results) {
            sumDuration += item.durationMs ?? 0;
            const fail = isFailureStatus(item.status);
            if (fail)
                failed += 1;
            else
                passed += 1;
            const prev = specCounts.get(item.spec) ?? { runs: 0, failures: 0 };
            prev.runs += 1;
            if (fail)
                prev.failures += 1;
            specCounts.set(item.spec, prev);
        }
        series.push({
            runId: run.runId ?? `run-${idx + 1}`,
            startedAt: run.startedAt ?? '',
            durationMs: run.durationMs ?? sumDuration,
            passed: run.passed ?? passed,
            failed: run.failed ?? failed,
            total: run.total ?? run.results.length,
        });
    }
    const durations = series.map((p) => p.durationMs);
    const totalDuration = durations.reduce((acc, d) => acc + d, 0);
    const avgDurationMs = Math.round(totalDuration / durations.length);
    const minDurationMs = Math.min(...durations);
    const maxDurationMs = Math.max(...durations);
    let deltaRatio = 0;
    let direction = 'flat';
    if (durations.length >= 2) {
        const half = Math.floor(durations.length / 2);
        const earlierAvg = durations.slice(0, half).reduce((acc, d) => acc + d, 0) / half;
        const recentAvg = durations.slice(durations.length - half).reduce((acc, d) => acc + d, 0) / half;
        if (earlierAvg === 0) {
            deltaRatio = recentAvg > 0 ? 1 : 0;
        }
        else {
            deltaRatio = Number(((recentAvg - earlierAvg) / earlierAvg).toFixed(4));
        }
        if (deltaRatio >= TREND_DIRECTION_THRESHOLD)
            direction = 'up';
        else if (deltaRatio <= -TREND_DIRECTION_THRESHOLD)
            direction = 'down';
    }
    const failureTop = [];
    for (const [spec, counts] of specCounts) {
        if (counts.failures === 0)
            continue;
        failureTop.push({
            spec,
            failures: counts.failures,
            runs: counts.runs,
            failRate: Number((counts.failures / counts.runs).toFixed(4)),
        });
    }
    failureTop.sort((a, b) => {
        if (b.failures !== a.failures)
            return b.failures - a.failures;
        if (b.failRate !== a.failRate)
            return b.failRate - a.failRate;
        return a.spec.localeCompare(b.spec);
    });
    return {
        window,
        runsAnalyzed: series.length,
        direction,
        deltaRatio,
        avgDurationMs,
        minDurationMs,
        maxDurationMs,
        series,
        failureTop: failureTop.slice(0, Math.max(0, topLimit)),
    };
}
/** Render a concise CLI summary highlighting top flaky & persistent-red specs. */
export function formatFlakeSummary(stats, runsAnalyzed, window, limit = 10) {
    if (runsAnalyzed === 0 || stats.length === 0) {
        return `flake summary (window=${window}): no run history available`;
    }
    const notable = stats.filter((s) => s.classification === 'flake' || s.classification === 'persistent-red');
    const lines = [`flake summary (${runsAnalyzed} runs analyzed, window=${window}):`];
    if (notable.length === 0) {
        lines.push('  no flaky or persistent-red specs detected');
        return lines.join('\n');
    }
    for (const stat of notable.slice(0, limit)) {
        const pct = `${Math.round(stat.flakeRate * 100)}%`;
        lines.push(`  [${stat.classification}] ${stat.spec} (flakeRate=${pct}, ${stat.failed}/${stat.runs} failed, transitions=${stat.transitions})`);
    }
    return lines.join('\n');
}
