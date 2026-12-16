import type { RunSummary, SpecResult, SpecDiagnostics } from './runner-types.js';
import type { UnattributedException } from './artifacts.js';
import { defaultRunsDir, createRunDir } from './run-dir.js';
export { defaultRunsDir, createRunDir };
export type RunHistoryMode = 'spec' | 'dir' | 'full';
export declare const DEFAULT_HISTORY_RETENTION_MAX = 200;
export interface VisualArtifact {
    kind: 'screenshot-hash' | 'yiq-diff';
    baseHash?: string;
    actualHash?: string;
    diffRatio?: number;
    /** Deferred (Console v2 gallery; reopen = M3 capture pipeline persisting image refs):
     * the kernel capture channel persists base/actual PNGs next to results.json. */
    baseImageRef?: string;
    actualImageRef?: string;
    message: string;
}
interface RunHistorySpecResult extends SpecResult {
    visual?: VisualArtifact[];
    diagnostics?: SpecDiagnostics;
}
export interface RunHistoryRecord {
    runId: string;
    startedAt: string;
    durationMs: number;
    baseUrl: string;
    passed: number;
    failed: number;
    total: number;
    exitCode: number;
    mode?: RunHistoryMode;
    branch?: string;
    results: RunHistorySpecResult[];
    /** Exceptions thrown outside any spec window (bootstrap / inter-spec gaps). */
    unattributedExceptions?: UnattributedException[];
}
export interface RunHistoryEntry {
    runId: string;
    startedAt: string;
    durationMs: number;
    baseUrl: string;
    passed: number;
    failed: number;
    total: number;
    mode?: RunHistoryMode;
    branch?: string;
}
interface PersistRunHistoryOptions {
    summary: RunSummary;
    baseUrl: string;
    startedAt?: string;
    runsDir?: string;
    /** Pre-generated run id (RunSummary.runId from the runner's early run dir). */
    runId?: string;
    mode?: RunHistoryMode;
    branch?: string;
    now?: () => Date;
}
export interface RetentionOptions {
    /** Max managed runs to retain (default 200; <= 0 disables count-based cleanup). */
    maxEntries?: number;
    /** Max age in days for managed runs (default disabled; <= 0 disables age-based cleanup). */
    maxAgeDays?: number;
    /** Run id that must survive this retention pass (e.g. just-persisted run). */
    keepRunId?: string;
    now?: () => Date;
}
export interface RetentionResult {
    deleted: string[];
    kept: number;
    skipped: number;
}
/** Resolve branch label with precedence: explicit --branch > GITHUB_HEAD_REF > GITHUB_REF_NAME. */
export declare function resolveBranch(explicit?: string, env?: NodeJS.ProcessEnv): string | undefined;
/** Visual assertion evidence lives in failure messages today (hash=/diffRatio=
 * in the thrown error). Structured kernel capture events are the eventual
 * source; parsing the persisted message keeps the data plane read-only from
 * results.json without recomputation. */
export declare function extractVisualArtifacts(error?: {
    message?: string;
}): VisualArtifact[];
export declare function persistRunHistory(options: PersistRunHistoryOptions): {
    runId: string;
    dir: string;
};
export declare function listRunHistory(runsDir?: string): RunHistoryEntry[];
/** Remove oldest managed run directories beyond count/age retention limits. */
export declare function applyRetention(runsDir?: string, options?: RetentionOptions): RetentionResult;
export declare function readRunHistory(runId: string, runsDir?: string): RunHistoryRecord | null;
/** Load up to `window` newest full RunHistoryRecord objects (index-first bounded IO). */
export declare function loadRecentRunRecords(runsDir?: string, window?: number): {
    records: RunHistoryRecord[];
    totalRuns: number;
};
/** Resolve a file inside a run dir for artifact serving; null unless strictly inside. */
export declare function resolveRunArtifact(runId: string, fileName: string, runsDir?: string): string | null;
//# sourceMappingURL=run-history.d.ts.map