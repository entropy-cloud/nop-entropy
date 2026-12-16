/**
 * WT13 P3 last-run cache: the launchpad row badge reads the newest verdict
 * each spec got from `/api/runs` history. The list endpoint carries only run
 * summaries, so the derivation walks run summaries newest-first (each run's
 * detail is one bounded fetch) until every spec has an answer or a small
 * window is exhausted — a spec that last ran 30 runs ago correctly shows `—`
 * instead of resurrecting a stale verdict.
 */
import type { ViewerStatus } from '../reporters/viewer/types.js';
import type { RunRecordTestLike } from './stack-frame.js';
type LastRunStatus = ViewerStatus;
export interface RunDetailSpecLike {
    spec: string;
    status: string;
    durationMs?: number;
    error?: {
        message?: string;
        stack?: string;
    };
    tests?: RunRecordTestLike[];
}
export interface LastRunDetail {
    runId?: string;
    results?: RunDetailSpecLike[];
}
export interface LastRunSummary {
    status: LastRunStatus;
    runId: string;
    durationMs?: number;
}
export type SpecStatusFilter = 'all' | 'passed' | 'failed' | 'timeout';
/** Fold run details (newest run first) into `spec → newest verdict`. */
export declare function foldLastRuns(detailsNewestFirst: Array<{
    runId: string;
    results: RunDetailSpecLike[];
}>, specs: string[]): Map<string, LastRunSummary>;
/** Fold a live run's results (just finished in this page) over the cached map. */
export declare function applyRunResults(cache: Map<string, LastRunSummary>, runId: string | undefined, results: Array<{
    spec: string;
    status: string;
    durationMs?: number;
}>): Map<string, LastRunSummary>;
/** WT13-F: does a spec's last-run verdict match the active status chip? */
export declare function matchesStatusFilter(summary: LastRunSummary | undefined, filter: SpecStatusFilter): boolean;
/** Last-run duration read: ≥1s → `1.2s`, <1s → `850ms`, no data → `—`. */
export declare function formatDuration(durationMs: number | undefined): string;
/**
 * Fetch the newest verdicts for `specs`. Missing/failed run detail fetches
 * are skipped (a corrupt run dir must not blank out older answers); the
 * window bounds the request count for a 249-spec launchpad.
 */
export declare function loadLastRuns(specs: string[], fetcher?: (url: string) => Promise<{
    ok: boolean;
    json: () => Promise<unknown>;
}>, window?: number): Promise<Map<string, LastRunSummary>>;
/** Badge label/tier for the row badge (single owner of the mapping). */
export declare function lastRunBadge(summary: LastRunSummary | undefined): {
    label: string;
    tier: 'pass' | 'fail' | 'timeout' | 'none';
};
export {};
//# sourceMappingURL=last-run.d.ts.map