/**
 * Pure flake statistics and trend analytics (TR5).
 * Platform-agnostic (no Node fs imports) so both Node CLI/server and browser
 * viewer/console bundles can share types and calculations directly.
 */
export type FlakeClassification = 'stable-pass' | 'flake' | 'transient-red' | 'persistent-red';
export type TrendDirection = 'up' | 'down' | 'flat';
type AnalyticsBadgeVariant = 'default' | 'destructive' | 'secondary' | 'outline';
export declare const FLAKE_BADGE_VARIANT: Record<FlakeClassification, AnalyticsBadgeVariant>;
export declare const TREND_BADGE_VARIANT: Record<TrendDirection, AnalyticsBadgeVariant>;
export declare const DEFAULT_FLAKE_WINDOW = 20;
export interface FlakeRunSpecInput {
    spec: string;
    status: string;
    durationMs?: number;
}
export interface FlakeRunInput {
    runId?: string;
    startedAt?: string;
    durationMs?: number;
    passed?: number;
    failed?: number;
    total?: number;
    results: FlakeRunSpecInput[];
}
export interface FlakeStat {
    spec: string;
    runs: number;
    passed: number;
    failed: number;
    transitions: number;
    flakeRate: number;
    classification: FlakeClassification;
    /** Chronological (oldest -> newest) outcome sequence within the window. */
    history: Array<'pass' | 'fail'>;
}
export interface DurationPoint {
    runId: string;
    startedAt: string;
    durationMs: number;
    passed: number;
    failed: number;
    total: number;
}
export interface FailureTopEntry {
    spec: string;
    failures: number;
    runs: number;
    failRate: number;
}
export interface TrendSummary {
    window: number;
    runsAnalyzed: number;
    direction: TrendDirection;
    deltaRatio: number;
    avgDurationMs: number;
    minDurationMs: number;
    maxDurationMs: number;
    series: DurationPoint[];
    failureTop: FailureTopEntry[];
}
export declare function computeFlakeStats(runs: FlakeRunInput[], window?: number): FlakeStat[];
export declare function computeTrend(runs: FlakeRunInput[], window?: number, topLimit?: number): TrendSummary;
/** Render a concise CLI summary highlighting top flaky & persistent-red specs. */
export declare function formatFlakeSummary(stats: FlakeStat[], runsAnalyzed: number, window: number, limit?: number): string;
export {};
//# sourceMappingURL=flake-stats.d.ts.map