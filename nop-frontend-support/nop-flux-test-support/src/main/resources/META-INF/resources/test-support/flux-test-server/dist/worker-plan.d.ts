export interface ShardOptions {
    /** 1-based shard index (1 <= index <= total). */
    index: number;
    /** Total number of shards (>= 1). */
    total: number;
}
interface ResolveWorkerPlanInput {
    specCount: number;
    workers?: number;
    serial?: boolean;
    multiInstance?: boolean;
    reuseBrowser?: boolean;
    retries?: number;
    failFast?: boolean;
    shard?: ShardOptions;
    /** Override CPU core count for deterministic unit tests; defaults to os.cpus().length. */
    cpuCount?: number;
}
export interface ResolvedWorkerPlan {
    workers: number;
    multiInstance: boolean;
    reuseBrowser: boolean;
    retries: number;
    failFast: boolean;
    shard?: ShardOptions;
    /** Optional CLI notice emitted when --serial or --no-multi-instance overrides --workers N. */
    notice?: string;
}
export interface OrderedSpecEntry {
    specPath: string;
    originalIndex: number;
    weight: number;
}
interface ShardedSpecPlan {
    /** Dispatch order: LPT descending by estimated weight (ties broken by originalIndex). */
    dispatchOrder: OrderedSpecEntry[];
    /** Output order: selected specs sorted by originalIndex ascending. */
    inputOrder: OrderedSpecEntry[];
}
export declare function parseShardOption(raw: string | undefined): ShardOptions | null;
export declare function resolveWorkerPlan(input: ResolveWorkerPlanInput): ResolvedWorkerPlan;
export declare function applyShardAndOrder(specPaths: string[], options?: {
    shard?: ShardOptions;
    historicalDurations?: ReadonlyMap<string, number> | Record<string, number>;
    getFileSize?: (specPath: string) => number;
}): ShardedSpecPlan;
/**
 * Load recent per-spec median durations from run-history for LPT scheduling.
 * Returns an empty map when no history exists or reading fails.
 */
export declare function loadHistoricalSpecDurations(runsDir?: string, window?: number): Map<string, number>;
export {};
//# sourceMappingURL=worker-plan.d.ts.map