import type { FlakeStat, TrendSummary } from '../../flake-stats.js';
import type { SchemaFrameView, WhySemanticView } from '../../semantic.js';
/**
 * Viewer report data model (TR4 + TR5 history/flake backfill): the JSON embedded as
 * `window.__FLUX_REPORT__` in the generated index.html. It is a projection of
 * the TR1 four-level RunSummary plus TR2 artifacts, with console/network
 * entries inlined (capped, `truncated` marker per TR2 semantics) and
 * screenshots referenced by relative `artifacts/` paths.
 */
export type ViewerStatus = 'passed' | 'failed' | 'timeout' | 'expected-failure';
/** TR6 structured kernel evidence (mirror of the driver AssertSemantic attachment). */
export interface ViewerSemantic {
    cid?: string | number;
    why?: WhySemanticView;
    scopePath?: string;
    /** WT4 cid→schema code frame (absent = unmounted/kernel degraded — honest absence). */
    schemaFrame?: SchemaFrameView;
}
export interface ViewerAssertion {
    channel: 'expect' | 'expectWeb';
    assertion: string;
    passed: boolean;
    expected?: string;
    actual?: string;
    durationMs?: number;
    message?: string;
    semantic?: ViewerSemantic;
    /** WT1: seq of the step node this assertion is bound to; absent = spec-level. */
    commandSeq?: number;
}
/** WT1 semantic-step node: kernel-derived fields render when present (no cid — the kernel does not emit one). */
export interface ViewerCommand {
    id: number;
    parentId?: number;
    kind: string;
    summary: string;
    durationMs?: number;
    nodeId?: string;
    actionType?: string;
    rendererType?: string;
    path?: string;
    /** WT11 action forensics: kernel detail line (action input side / error detail). */
    detail?: string;
    /** WT11 action forensics: redacted exportedData as capped JSON text (result/throw side). */
    result?: string;
    resultTruncated?: boolean;
    /** WT1: derived from bound assertions — any failing → fail, all passing → pass, unbound → absent (neutral). */
    status?: 'pass' | 'fail';
    children: ViewerCommand[];
}
interface ViewerKernelAttach {
    attached: boolean;
    gatewayConnected: boolean;
    dropped: number;
}
export interface ViewerTest {
    title: string;
    status: 'passed' | 'failed' | 'timeout';
    durationMs: number;
    error?: {
        message: string;
        stack?: string;
    };
    assertions: ViewerAssertion[];
    commands: ViewerCommand[];
}
export interface ViewerConsoleEntry {
    type: string;
    text: string;
    at: number;
}
export interface ViewerNetworkEntry {
    method: string;
    url: string;
    status: number;
    mime: string;
    /** WT11: request/post body (capped runner-side at 8KB, truncated marker on cut). */
    postData?: string;
    bodyTruncated?: boolean;
    /** WT11: sanitized request headers (Authorization/Cookie masked runner-side). */
    requestHeaders?: Record<string, string>;
    /** WT11: sanitized response headers (Set-Cookie masked). */
    responseHeaders?: Record<string, string>;
    /** WT11: header names whose values were masked (redaction evidence). */
    maskedHeaders?: string[];
}
/** TR6 failed-spec replay evidence (steps/divergences with caps applied runner-side). */
interface ViewerReplay {
    steps: number;
    divergences: Array<{
        step: number;
        path: string;
        expected?: string;
        actual?: string;
    }>;
    bundle?: {
        keyframes: number;
        cdpFrames: number;
        degraded: number;
    };
    truncated?: boolean;
    error?: string;
}
export interface ViewerSpec {
    spec: string;
    status: ViewerStatus;
    durationMs: number;
    error?: {
        message: string;
        stack?: string;
    };
    codeFrame?: {
        source: string;
        startLine: number;
        errorLine: number;
        disclaimer: string;
    };
    assertions?: {
        passed: number;
        failed: number;
    };
    /** WT1 kernel-attachment summary; degraded (false fields) annotates honestly instead of a silently empty tree. */
    kernelAttach?: ViewerKernelAttach;
    tests: ViewerTest[];
    tags: string[];
    screenshot?: string;
    screenshotMissing?: boolean;
    video?: string;
    videoMissing?: boolean;
    console: ViewerConsoleEntry[];
    consoleTruncated?: boolean;
    network: ViewerNetworkEntry[];
    networkTruncated?: boolean;
    /** TR6 console diagnostic anchor (`<consoleBase>/__flux_test__#/runs/<runId>`). */
    replayUrl?: string;
    /** TR6 failed-spec replay evidence (steps/divergences/bundle counts). */
    replay?: ViewerReplay;
    /** TR6 honest annotation when a failed spec has no replayUrl (no console serving the run). */
    replayNote?: string;
    /** WT3 light trace data (anchors/checkpoints/inputs/frames) for the trace panel. */
    trace?: ViewerTrace;
    /** WT11 read-only probe snapshot (reactions + failing-seed why/dependencyImpact); absent = not collected. */
    probeSnapshot?: ViewerProbeEntry[];
    /** Artifact file names referenced by the summary but absent on disk at report time. */
    missingArtifacts: string[];
}
/** WT3 trace timeline anchor (mirror of the SessionEventAnchor protocol shape). */
export interface ViewerTraceAnchor {
    seq: number;
    at: number;
    kind: string;
    summary: string;
    kernelEventId: number;
    parentEventId?: number;
    nodeId?: string;
    actionType?: string;
    rendererType?: string;
    path?: string;
}
export interface ViewerTraceCheckpoint {
    step: number;
    epoch?: number;
    pathHashes?: Record<string, string>;
    /** WT11: scope revision numbers per path at checkpoint time（hash 同变、值不一定变的补充读数）. */
    revisions?: Record<string, number>;
}
export interface ViewerTraceInput {
    seq: number;
    at: number;
    type: string;
}
export interface ViewerTraceFrame {
    file: string;
    at: number;
    kind?: 'screencast' | 'failure-boundary' | 'mutation' | 'anchor-forced';
}
/** WT9 DOM snapshot dual-artifact ref (artifacts-relative, never inlined). */
export interface ViewerDomSnapshot {
    seq: number;
    at: number;
    html: string;
    ax: string;
}
/**
 * WT3 light trace data inlined into the report (capped); frame images stay
 * referenced as relative `artifacts/` files (TR4 single-file philosophy).
 */
interface ViewerProvenanceSourceSite {
    assetId?: string;
    schemaRevision?: string;
    missingRevisionReason?: 'unprovided' | 'import-unpinned';
    authorPointer?: string;
    compiledPath?: string;
}
interface ViewerProvenanceExecution {
    executionId: string;
    parentExecutionId?: string;
    attempt: number;
    actionType: string;
    scope: 'step' | 'composed';
    status: 'queued' | 'running' | 'success' | 'failed' | 'skipped' | 'cancelled' | 'timed-out';
    reason?: string;
    kernelEventId?: number;
    transportAttempts?: number;
    lateResult?: boolean;
    source?: ViewerProvenanceSourceSite;
    definitionSite?: ViewerProvenanceSourceSite;
}
interface ViewerProvenanceCommit {
    commitId: string;
    ownerKind: 'scope' | 'form';
    ownerId: string;
    origin: 'action' | 'native-edit' | 'resource' | 'host-sync' | 'unknown';
    attribution: 'attributed' | 'unattributed' | 'mixed';
    executionId?: string;
    attempt?: number;
    paths: readonly string[];
    lateWrite?: boolean;
}
export interface ViewerExecutionProvenance {
    status: 'attributed' | 'unattributed' | 'evicted' | 'unresolvable-source';
    evictedExecutions: number;
    evictedCommits: number;
    executions: ViewerProvenanceExecution[];
    commits: ViewerProvenanceCommit[];
}
export interface ViewerTrace {
    /** Session clock.origin (recording-start epoch ms) — frame↔anchor baseline. */
    origin: number;
    anchors: ViewerTraceAnchor[];
    checkpoints: ViewerTraceCheckpoint[];
    inputs: ViewerTraceInput[];
    frames: ViewerTraceFrame[];
    /** WT9 DOM snapshot/AXTree dual index (sampled anchor chain; absent = not collected). */
    domSnapshots?: ViewerDomSnapshot[];
    /** WT9: snapshot count cap hit runner-side (honest truncation chain). */
    domTruncated?: boolean;
    /** WT9 frame strategy disclosure ('off' when unset). */
    frameStrategy?: 'off' | 'mutation' | 'every-event';
    /** Session payload capped runner-side (anchors/checkpoints/envFrames/inputs/logs). */
    truncated?: boolean;
    /** Inline light-data caps exceeded at report build (honest degradation). */
    inlineTruncated?: boolean;
    /** Execution provenance facts produced by runtime/debugger (never reconstructed from logs/DOM). */
    provenance?: ViewerExecutionProvenance;
    /** Frame file decode cap (200) exceeded — remaining frames stay in video.json. */
    framesTruncated?: boolean;
    /** Screencast capture itself truncated (600 frames / 32MB). */
    videoTruncated?: boolean;
    /** Honest note when trace data is absent (success spec / no recorder arm). */
    absentNote?: string;
}
/** WT11 read-only probe snapshot entry (mirror of the WT6 probe answer envelope). */
export interface ViewerProbeEntry {
    method: string;
    params?: Record<string, unknown>;
    state: 'ok' | 'error';
    /** Answer envelope `{ probe, result }` (ok). */
    result?: unknown;
    /** Honest error message (kernel absent / bad seed / timeout). */
    error?: string;
}
export interface ViewerHistoryData {
    window: number;
    flakes?: FlakeStat[];
    trend?: TrendSummary;
}
export interface ViewerReport {
    runId?: string;
    generatedAt: string;
    total: number;
    passed: number;
    failed: number;
    exitCode: number;
    durationMs: number;
    unattributedExceptions?: Array<{
        message?: string;
        stackDigest?: string;
        at: number;
    }>;
    specs: ViewerSpec[];
    /** Optional historical flake & trend analytics injected by TR5 (`--flake-stats`). */
    history?: ViewerHistoryData;
}
/** Spec tags derived from naming conventions plus optional TR5 flake stats backfill. */
export declare function deriveTags(spec: string, status: ViewerStatus, flakeStat?: FlakeStat): string[];
export declare const STATUS_ORDER: ViewerStatus[];
export declare function countByStatus(specs: ViewerSpec[]): Record<ViewerStatus, number>;
export {};
//# sourceMappingURL=types.d.ts.map