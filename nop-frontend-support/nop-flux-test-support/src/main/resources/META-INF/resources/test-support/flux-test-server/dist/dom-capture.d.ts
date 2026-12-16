import type { CdpClient } from './cdp-client.js';
import type { SpecCapture } from './artifacts.js';
/**
 * WT9 pixel-layer capture channels (runner side, single runner-epoch clock base):
 * - DOM snapshot + AXTree dual artifacts at kernel anchors (snapshot density tiers);
 * - c-tier mutation supplement frames (`dom.mutated` notify → screencast cross-check);
 * - b-tier per-anchor forced frames.
 * Every channel is best-effort: a capture failure skips the artifact and never
 * flips the spec verdict.
 */
export type FrameStrategy = 'off' | 'mutation' | 'every-event';
export type SnapshotDensity = 'sampled' | 'per-anchor';
/** Snapshot density default: first anchor + every Nth + the final anchor. */
export declare const SNAPSHOT_SAMPLE_INTERVAL = 5;
/** Snapshot count cap per spec window (truncated chain beyond). */
export declare const SNAPSHOT_CAP = 20;
/** Single snapshot byte cap — oversized documents are skipped and counted. */
export declare const SNAPSHOT_MAX_BYTES: number;
/** c-tier supplement frame caps. */
export declare const MUTATION_FRAME_CAP = 40;
export declare const MUTATION_FRAME_MAX_BYTES: number;
/** c-tier wire constants: debounce after the notify, correlation window against
 * screencast-frame arrival, and the min gap between supplement frames. */
export declare const MUTATION_DEBOUNCE_MS = 250;
export declare const MUTATION_CORRELATION_WINDOW_MS = 700;
export declare const MUTATION_MIN_GAP_MS = 1000;
export interface DomSnapshotRef {
    seq: number;
    at: number;
    html: string;
    ax: string;
    bytes: number;
}
export interface CaptureFrameRef {
    file: string;
    at: number;
    kind: 'mutation' | 'anchor-forced';
}
export interface DomCaptureFinalize {
    frames: CaptureFrameRef[];
    snapshots: DomSnapshotRef[];
    snapshotTruncated: boolean;
    snapshotSkippedOversize: number;
    mutationTruncated: boolean;
    forcedTruncated: boolean;
    lastSeq: number;
}
export interface DomCaptureHandle {
    /** Feed each kernel anchor (command-entry seq) arriving in the spec window. */
    onKernelAnchor(seq: number): void;
    /** Feed a `dom.mutated` notify payload ({ at }) — runner-epoch ms. */
    onMutationNotify(at: number): void;
    /** Feed screencast-frame arrivals for mutation correlation. */
    onScreencastFrame(): void;
    /** Close the channel (page still alive) — flushes the final sampled anchor. */
    finalize(): Promise<DomCaptureFinalize>;
}
export interface DomCaptureOptions {
    density: SnapshotDensity;
    strategy: FrameStrategy;
}
/** Density tier predicate: the first seen anchor, every Nth seq, else false
 * (the final anchor is appended at finalize regardless of tier). */
export declare function isSampledAnchor(seq: number, interval?: number): boolean;
export declare function createDomCapture(client: CdpClient, sessionId: string, capture: SpecCapture, options: DomCaptureOptions): DomCaptureHandle;
//# sourceMappingURL=dom-capture.d.ts.map