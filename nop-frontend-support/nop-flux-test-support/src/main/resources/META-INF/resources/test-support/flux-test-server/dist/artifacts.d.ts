import type { CdpClient } from './cdp-client.js';
import { type TraceFrameRef } from './trace.js';
export type ScreenshotMode = 'off' | 'viewport' | 'fullPage';
interface ConsoleEntry {
    type: string;
    text: string;
    at: number;
}
interface NetworkEntry {
    method: string;
    url: string;
    status: number;
    mime: string;
    /** WT11: request/post body (capped at NETWORK_BODY_CAP, truncated marker when cut). */
    postData?: string;
    bodyTruncated?: boolean;
    /** WT11: sanitized request headers (sensitive names masked, see maskSensitiveHeaders). */
    requestHeaders?: Record<string, string>;
    /** WT11: sanitized response headers (Set-Cookie masked). */
    responseHeaders?: Record<string, string>;
    /** WT11: header names whose values were masked (evidence of redaction). */
    maskedHeaders?: string[];
}
interface VideoFrame {
    bytesBase64: string;
    at: number;
}
export interface UnattributedException {
    message?: string;
    stackDigest?: string;
    at: number;
    targetId?: string;
    spec?: string;
}
/** Run-relative artifact references persisted on SpecResult. */
export interface SpecArtifacts {
    screenshot?: string;
    console?: string;
    network?: string;
    video?: string;
    /** WT3: failed-spec trace session payload (session + frame index). */
    session?: string;
    /** WT3: decoded screencast frame files (image/jpeg, artifacts-relative). */
    frames?: string[];
    /** WT9: DOM snapshot html files (artifacts-relative, per sampled anchor). */
    domSnapshots?: string[];
    /** WT9: full AXTree json files (same anchor chain as domSnapshots). */
    axTrees?: string[];
    /** WT9: c-tier mutation supplement frames (jpeg, artifacts-relative). */
    mutationFrames?: string[];
    /** WT9: b-tier per-anchor forced frames (jpeg, artifacts-relative). */
    forcedFrames?: string[];
    /** WT11: read-only probe snapshot json (reactions + failing-seed why/dependencyImpact). */
    probe?: string;
    /** Visual compare failure artifacts (actual/diff PNGs, failure-boundary only). */
    visualDiff?: string[];
}
export interface SpecCapture {
    /** Sanitized spec base used to build flat artifact filenames. */
    base: string;
    /** Artifact output dir (run dir by default, RunnerOptions.artifactsDir override). */
    dir: string;
    /** True while the current spec window is open (events between open/close are buffered). */
    open: boolean;
    console: ConsoleEntry[];
    network: NetworkEntry[];
    consoleTruncated: boolean;
    networkTruncated: boolean;
    frames: VideoFrame[];
    frameBytes: number;
    videoTruncated: boolean;
    artifacts: SpecArtifacts;
}
/** WT11: per-entry post-body cap (bytes of the UTF-8 string), truncated marker on cut. */
export declare const NETWORK_BODY_CAP: number;
interface MaskedHeaders {
    headers: Record<string, string>;
    masked: string[];
}
/**
 * WT11: mask sensitive header values (Authorization/Cookie/Proxy-Authorization/
 * Set-Cookie, case-insensitive) keeping the header NAME visible and the masked
 * value carrying the original length so truncation evidence stays honest.
 */
export declare function maskSensitiveHeaders(headers: Record<string, string>): MaskedHeaders;
export declare function sanitizeSpecBase(specName: string): string;
export declare function createSpecCapture(specName: string, dir: string): SpecCapture;
interface PageLike {
    screenshot(options?: {
        fullPage?: boolean;
        timeoutMs?: number;
    }): Promise<Buffer>;
}
interface CaptureWiringOptions {
    screenshot: ScreenshotMode;
    video: boolean;
    unattributed: UnattributedException[];
    /** Target ID owning this session (attributed onto post-window Runtime.exceptionThrown). */
    targetId?: string;
    /** Spec name owning this session (attributed onto post-window Runtime.exceptionThrown). */
    spec?: string;
    /** WT9: screencast-frame arrival tap (mutation correlation, runner-epoch). */
    onScreencastFrame?: () => void;
}
/**
 * Per-spec CDP capture: enable Runtime/Network on the page session, buffer
 * console/network frames while the spec window is open, collect screencast
 * keyframes when video is on, and route exceptions arriving after the window
 * closed into the run-level unattributed list. Returns a dispose fn that must
 * be called when the page closes (prevents cross-spec handler accumulation).
 */
export declare function wireSpecCapture(client: CdpClient, sessionId: string, capture: SpecCapture, options: CaptureWiringOptions): () => void;
/**
 * Close out a spec's capture: on failure write the screenshot (page is still
 * open here — call before page.close), console/network records, and (video on)
 * the keyframe record. Failed specs additionally decode screencast frames into
 * `artifacts/<base>.frame-<n>.jpeg` files (WT3 frame-disk chain) and register
 * the failure screenshot as a failure-boundary frame. Returns the frame index
 * consumed by the trace session payload. Every write degrades to a skip on
 * error so artifact collection never changes the spec verdict.
 */
export declare function finalizeSpecCapture(capture: SpecCapture, page: PageLike, options: {
    screenshot: ScreenshotMode;
    video: boolean;
    failed: boolean;
}): Promise<{
    frameIndex: TraceFrameRef[];
    framesTruncated: boolean;
}>;
export {};
//# sourceMappingURL=artifacts.d.ts.map