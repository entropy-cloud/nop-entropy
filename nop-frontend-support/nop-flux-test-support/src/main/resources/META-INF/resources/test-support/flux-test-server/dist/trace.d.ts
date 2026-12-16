/**
 * WT3 trace channel pure core (Node side): session summarization with caps,
 * frame↔anchor alignment, adjacent-checkpoint path-hash diffs, and step→anchor
 * proximity mapping. Consumes only the DevSession wire shape (protocol-level
 * structural types — no nop-debugger implementation dependency).
 */
/** WT3 Decision: failed/timeout spec trace payload caps (TR2 truncation semantics). */
export declare const TRACE_ANCHORS_CAP = 1000;
export declare const TRACE_CHECKPOINTS_CAP = 200;
export declare const TRACE_ENV_FRAMES_CAP = 50;
export declare const TRACE_INPUTS_CAP = 500;
export declare const TRACE_LOGS_CAP = 100;
/** WT3 Decision: frame file decode cap (screencast itself is already capped at 600/32MB). */
export declare const TRACE_FRAME_DECODE_CAP = 200;
export interface TraceAnchor {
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
export interface TraceCheckpoint {
    step: number;
    epoch?: number;
    revisions?: Record<string, number>;
    pathHashes?: Record<string, string>;
}
export interface TraceInput {
    seq: number;
    at: number;
    type: string;
}
export interface TraceFrameRef {
    file: string;
    at: number;
    kind: 'screencast' | 'failure-boundary' | 'mutation' | 'anchor-forced';
}
/** WT9 DOM snapshot dual-artifact index entry (same anchor chain as frames). */
export interface TraceDomSnapshotRef {
    seq: number;
    at: number;
    html: string;
    ax: string;
    bytes: number;
}
export interface TraceSession {
    version: 1;
    meta: {
        startedAt?: number;
        endedAt?: number;
    };
    clock: {
        origin?: number;
    };
    anchors: TraceAnchor[];
    checkpoints: TraceCheckpoint[];
    inputs: TraceInput[];
    envFrames: unknown[];
    logs: unknown[];
    truncated?: boolean;
}
export interface TraceSessionFile {
    version: 1;
    /** Redaction already happened in-page (nop-debugger redactData) — the Node side never re-redacts. */
    redaction: string;
    session: TraceSession;
    frames: TraceFrameRef[];
    framesTruncated?: boolean;
    videoTruncated?: boolean;
    /** WT9 DOM snapshot/AXTree dual index (sampled anchor chain). */
    domSnapshots?: TraceDomSnapshotRef[];
    domTruncated?: boolean;
    domSkippedOversize?: number;
    /** WT9 frame-strategy disclosure (c/b supplement channels). */
    frameStrategy?: 'off' | 'mutation' | 'every-event';
    mutationTruncated?: boolean;
    forcedTruncated?: boolean;
}
export declare const TRACE_REDACTION_NOTE = "redacted in-page by nop-debugger redactData before session handoff; Node side performs no second-pass redaction";
export declare function toTraceAnchors(value: unknown): TraceAnchor[];
export declare function toTraceCheckpoints(value: unknown): TraceCheckpoint[];
export declare function toTraceInputs(value: unknown): TraceInput[];
/** Normalize an in-page DevSession into the trace payload session with caps applied. */
export declare function summarizeSessionForTrace(raw: unknown): {
    session: TraceSession;
    truncated: boolean;
};
export interface AlignedFrame {
    index: number;
    /** Absolute epoch ms (screencast frames carry epoch timestamps natively). */
    at: number;
    /** Relative-to-origin coverage interval start (inclusive, ms). */
    fromRel: number;
    /** Relative-to-origin coverage interval end (exclusive, ms; last frame → +Infinity). */
    toRel: number;
    anchorCount: number;
    anchorSeqs: number[];
}
export interface AlignedAnchor {
    seq: number;
    /** Index into the input frames array when the anchor falls inside a frame's coverage; null = 无帧. */
    frameIndex: number | null;
}
/**
 * Align screencast frames (epoch ms) with session event anchors (relative ms
 * from session start): anchor absolute time = origin + anchor.at; each frame
 * covers [at, nextAt). Every anchor lands in exactly one interval or none
 * (before the first frame / after the last one — honestly 无帧).
 */
export declare function alignFramesToAnchors(frames: ReadonlyArray<{
    at: number;
}>, anchors: ReadonlyArray<{
    seq: number;
    at: number;
}>, origin: number): {
    frames: AlignedFrame[];
    anchors: AlignedAnchor[];
};
export interface CheckpointTransition {
    fromStep: number;
    toStep: number;
    changes: Array<{
        path: string;
        kind: 'added' | 'removed' | 'changed';
    }>;
}
/**
 * Adjacent-checkpoint path-hash diff (checkpoint density is every 5 automation
 * steps per the recorder contract — steps without checkpoints show the honest
 * empty state, see the trace panel disclosure).
 */
export declare function diffAdjacentCheckpoints(checkpoints: ReadonlyArray<TraceCheckpoint>): CheckpointTransition[];
/** Nearest anchor by relative time (for step→anchor divergence highlighting). */
export declare function nearestAnchorSeq(anchors: ReadonlyArray<{
    seq: number;
    at: number;
}>, atMs: number): number | null;
//# sourceMappingURL=trace.d.ts.map