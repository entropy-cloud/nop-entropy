/**
 * TR6 failed-spec replay capture (extracted from runner.ts to keep it under the
 * oversized-file warn line). All page contact runs through `page.evaluate`
 * expression strings — the recording state machine lives in-page under
 * `window.__NOP_DEBUGGER_API__` (nop-debugger session-bridge/recorder DI core;
 * there is no Node-side store, so arm-before-stop is the evidence precondition).
 */
import type { PageHandle } from './launcher.js';
interface ReplayDivergenceView {
    step: number;
    path: string;
    expected?: string;
    actual?: string;
}
interface ReplayBundleSummary {
    keyframes: number;
    cdpFrames: number;
    degraded: number;
}
export interface SpecReplayView {
    steps: number;
    divergences: ReplayDivergenceView[];
    /** Counts-only bundle summary — never carries base64 payloads. */
    bundle?: ReplayBundleSummary;
    /** WT2 anchor coverage against the independent gateway log.emit boundary. */
    coverage?: CoverageView;
    /** Set when steps/divergences were capped (TR2 truncation-marker semantics). */
    truncated?: boolean;
    /** Honest degradation note when the session handoff itself failed. */
    error?: string;
}
interface CoverageView {
    /** Gateway log.emit peer-side accumulated count (emitted + dropped) for the spec window. */
    kernelEvents: number;
    /** Session event anchors (in-page buildSession boundary, recording window only). */
    anchors: number;
    ratio: number;
    aligned: boolean;
}
/**
 * WT2 tolerance Decision: the gateway boundary streams the whole kernel store
 * buffer from driver attach, which includes pre-arm bootstrap events the
 * recording window cannot anchor; exact ratio=1 holds in controlled
 * boundaries (unit + smoke arm-before-activity), real pages align at >= 0.5.
 * kernelEvents=0 with anchors>0 is never aligned — the independent source
 * saw nothing, so the anchors cannot be cross-confirmed.
 */
export declare const COVERAGE_RATIO_TOLERANCE = 0.5;
export declare function summarizeCoverage(counts: {
    kernelEvents?: unknown;
    anchors?: unknown;
}): CoverageView;
/** Plan TR6 Decision caps: replay steps ≤ 50, divergences ≤ 20. */
export declare const REPLAY_STEPS_CAP = 50;
export declare const REPLAY_DIVERGENCES_CAP = 20;
/** Pure caps + normalization over the raw in-page replay payload (unit-testable). */
export declare function summarizeReplay(raw: {
    steps?: unknown;
    divergences?: unknown;
    bundle?: unknown;
}): SpecReplayView;
/** Arm expression: start the in-page recorder; `false` means no kernel/recorder face. */
export declare function armSpecRecording(): string;
/** Success-path stop: hand the session back with zero collection overhead. */
export declare function stopSpecRecordingExpression(): string;
/** Local trace handoff: stop the recorder without replay or diagnostic upload. */
export declare function replayCaptureExpression(): string;
export declare function collectSpecShare(page: PageHandle): Promise<string | undefined>;
export interface KernelEventCounts {
    /** Gateway log.emit entries pushed for this spec window (emitted). */
    emitted: number;
    /** Rate-limiter drops counted for this spec window. */
    dropped: number;
}
/** Success-path stop (zero collection); never throws into the spec tail. */
export declare function stopSpecRecording(page: PageHandle): Promise<void>;
/**
 * Failure/timeout capture in the page-alive window. `view` is null when the
 * page carries no kernel recorder (degrade to sessionId-only, current
 * behavior); `session` is the full DevSession for the WT3 trace payload when
 * the handoff produced one.
 */
export declare function captureSpecTrace(page: PageHandle, kernelCounts?: KernelEventCounts): Promise<{
    view: SpecReplayView | null;
    session: unknown;
}>;
/** Console hash-anchor protocol: `#/runs/<runId>` opens the run detail on cold start. */
export declare function parseRunHash(hash: string): string | null;
export {};
//# sourceMappingURL=spec-replay.d.ts.map