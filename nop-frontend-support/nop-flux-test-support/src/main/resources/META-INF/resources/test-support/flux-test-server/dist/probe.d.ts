/**
 * WT6 semantic probe channel (Node side): dispatches `probe.*` gateway
 * request-frame methods into the active page's in-kernel automation api
 * (`window.__NOP_DEBUGGER_API__`) via CDP evaluate, and returns the answer
 * frames to the console. Probes are an interactive surface — they never enter
 * results.json or the report.
 *
 * Transport contract (WT6 Decision): `probe.*` has no gateway prefix handler —
 * it deliberately rides the runner's per-run fallback `onRequest` slot (it
 * needs `activePage`, which only exists mid-run), coexisting with the WT5
 * `console.command.*` prefix mux and the page `input.*`/`bridge.*` methods in
 * the same fallback handler.
 */
/** Sits under the gateway request-frame default budget (10s). */
export declare const PROBE_EVAL_TIMEOUT_MS = 8000;
export interface ProbePageHandle {
    evaluate<T = unknown>(expression: string, timeoutMs?: number): Promise<T>;
}
export interface ProbeChannelDeps {
    getPage(): ProbePageHandle | null;
}
type ProbeParams = Record<string, unknown>;
export declare function handleProbeRequest(deps: ProbeChannelDeps, method: string, params: ProbeParams): Promise<Record<string, unknown>>;
export interface ProbeSnapshotSeeds {
    /** cids derived from failing assertions' semantic.cid (≤3 probed). */
    cids: number[];
    /** scope paths derived from failing assertions' semantic.scopePath (≤3 probed). */
    paths: string[];
}
interface ProbeSnapshotEntry {
    method: 'reactions' | 'why' | 'dependencyImpact';
    params?: Record<string, unknown>;
    state: 'ok' | 'error';
    /** Answer envelope (ok) — same shape the console probe cards render. */
    result?: unknown;
    /** Honest error message (kernel absent / bad seed / timeout). */
    error?: string;
}
/**
 * WT11: collect a read-only probe snapshot in the page-alive settle window
 * (failed/timeout specs only). reactions always probes; why probes per failing
 * cid; dependencyImpact per failing scopePath — capped at 3 seeds each so the
 * snapshot stays small. Every probe degrades to a per-entry error record; the
 * snapshot never changes the spec verdict.
 */
export declare function captureProbeSnapshot(page: ProbePageHandle, seeds: ProbeSnapshotSeeds): Promise<{
    at: number;
    entries: ProbeSnapshotEntry[];
}>;
export {};
//# sourceMappingURL=probe.d.ts.map