/**
 * WT13 P3 last-run cache: the launchpad row badge reads the newest verdict
 * each spec got from `/api/runs` history. The list endpoint carries only run
 * summaries, so the derivation walks run summaries newest-first (each run's
 * detail is one bounded fetch) until every spec has an answer or a small
 * window is exhausted — a spec that last ran 30 runs ago correctly shows `—`
 * instead of resurrecting a stale verdict.
 */
const DEFAULT_LAST_RUN_WINDOW = 5;
const STATUSES = new Set(['passed', 'failed', 'timeout', 'expected-failure']);
/** Fold run details (newest run first) into `spec → newest verdict`. */
export function foldLastRuns(detailsNewestFirst, specs) {
    const wanted = new Set(specs);
    const out = new Map();
    for (const detail of detailsNewestFirst) {
        for (const result of detail.results) {
            if (!wanted.has(result.spec) || out.has(result.spec))
                continue;
            if (!STATUSES.has(result.status))
                continue;
            const durationMs = typeof result.durationMs === 'number' && result.durationMs >= 0 ? result.durationMs : undefined;
            out.set(result.spec, { status: result.status, runId: detail.runId, ...(durationMs !== undefined ? { durationMs } : {}) });
        }
    }
    return out;
}
/** Fold a live run's results (just finished in this page) over the cached map. */
export function applyRunResults(cache, runId, results) {
    const next = new Map(cache);
    for (const result of results) {
        if (!STATUSES.has(result.status))
            continue;
        const durationMs = typeof result.durationMs === 'number' && result.durationMs >= 0 ? result.durationMs : undefined;
        next.set(result.spec, { status: result.status, runId: runId ?? 'live', ...(durationMs !== undefined ? { durationMs } : {}) });
    }
    return next;
}
/** WT13-F: does a spec's last-run verdict match the active status chip? */
export function matchesStatusFilter(summary, filter) {
    if (filter === 'all')
        return true;
    if (!summary)
        return false;
    // xfail counts as a pass for filtering — it never shows in the results list
    if (summary.status === 'expected-failure')
        return filter === 'passed';
    return summary.status === filter;
}
/** Last-run duration read: ≥1s → `1.2s`, <1s → `850ms`, no data → `—`. */
export function formatDuration(durationMs) {
    if (typeof durationMs !== 'number' || !Number.isFinite(durationMs) || durationMs < 0)
        return '—';
    if (durationMs < 1000)
        return `${Math.round(durationMs)}ms`;
    return `${(durationMs / 1000).toFixed(1)}s`;
}
/**
 * Fetch the newest verdicts for `specs`. Missing/failed run detail fetches
 * are skipped (a corrupt run dir must not blank out older answers); the
 * window bounds the request count for a 249-spec launchpad.
 */
export async function loadLastRuns(specs, fetcher = (url) => fetch(url), window = DEFAULT_LAST_RUN_WINDOW) {
    const listRes = await fetcher('/__flux_test__/api/runs');
    if (!listRes.ok)
        return new Map();
    const list = (await listRes.json());
    const runIds = (list.runs ?? []).slice(0, window).map((entry) => entry.runId);
    if (runIds.length === 0)
        return new Map();
    const details = [];
    for (const runId of runIds) {
        try {
            const res = await fetcher(`/__flux_test__/api/runs/${encodeURIComponent(runId)}`);
            if (!res.ok)
                continue;
            const detail = (await res.json());
            if (Array.isArray(detail.results))
                details.push({ runId: detail.runId ?? runId, results: detail.results });
        }
        catch {
            // one unreadable run must not blank the whole cache
        }
    }
    return foldLastRuns(details, specs);
}
/** Badge label/tier for the row badge (single owner of the mapping). */
export function lastRunBadge(summary) {
    if (!summary)
        return { label: '—', tier: 'none' };
    if (summary.status === 'passed')
        return { label: 'passed', tier: 'pass' };
    if (summary.status === 'timeout')
        return { label: 'timeout', tier: 'timeout' };
    if (summary.status === 'expected-failure')
        return { label: 'xfail', tier: 'none' };
    return { label: 'failed', tier: 'fail' };
}
