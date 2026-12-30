import type { AssertCheck, AssertResultPayload, DebuggerApiView, FtGlobal, FtKernelTestPolicy } from './types.js';
declare global {
    interface Window {
        __NOP_DEBUGGER_API__?: DebuggerApiView;
        __FLUX_FT__?: FtGlobal;
        __FLUX_TEST_GATEWAY_PORT__?: number;
        __FLUX_TEST_TARGET_ID__?: string;
        __FLUX_TEST_GATEWAY_TOKEN__?: string;
        __FLUX_TEST_EXPORT_SCREENSHOTS__?: boolean;
    }
}
export interface KernelAttachResult {
    attached: boolean;
    controllerId?: string;
    sessionId?: string;
    gatewayConnected: boolean;
    /** Kernel test mode policy read from `window.__FLUX_TEST_KERNEL_POLICY__` at install time. */
    testModePolicy?: FtKernelTestPolicy;
}
export type { RealInputFn } from './real-input.js';
/**
 * WT1 semantic-step passthrough: the kernel NopDebugEvent carries no cid, so the
 * transmissible semantic-step field set is nodeId/actionType/rendererType/path
 * (all optional; legacy kernel events without them stay byte-compatible).
 */
export interface KernelEventView {
    seq: number;
    kind: string;
    summary: string;
    parentId?: number;
    durationMs?: number;
    nodeId?: string;
    actionType?: string;
    rendererType?: string;
    path?: string;
    /** WT11 action forensics: kernel event detail line (action input side / error detail), capped. */
    detail?: string;
    /** WT11 action forensics: redacted exportedData serialized to capped JSON text (result/throw side). */
    result?: string;
    resultTruncated?: boolean;
}
/** Pure rate limiter: at most 20 newest events per tick; excess counted as dropped. */
export declare function collectLogBatch(events: KernelEventView[], lastSeq: number, max?: number): {
    entries: KernelEventView[];
    dropped: number;
    nextSeq: number;
};
/**
 * P1-MA2.1R2-01: the gateway handshake requires a per-gateway credential; the
 * runner injects it via CDP evaluate and it rides the handshake query string.
 * The targetId claim in the URL must match the session.attach payload sent on
 * open (the gateway closes mismatched bindings).
 */
export declare function buildGatewayUrl(port: number, targetId: string, token?: string): string;
/** Notify the test gateway (if connected) about a finished assertion. */
export declare function notifyAssert(result: unknown): void;
/** Send a gateway page event (no-op when the socket is closed or absent). */
export declare function notifyEvent(event: string, payload: unknown): void;
/**
 * WT9 c-tier wire: arm a MutationObserver that debounce-notifies the runner
 * (`dom.mutated`, 150ms) so the runner can correlate the mutation against
 * screencast frames and supplement a frame only when the compositor stayed
 * silent. Arming is opt-in — the runner sets `__FLUX_TEST_CAPTURE_MUTATIONS__`
 * before installFt runs (frameStrategy !== 'off').
 */
export declare function armMutationNotify(): void;
/** TR1 wire contract: kind→assertion, because→message, values String()-summarized. */
export declare function toAssertResultPayload(check: AssertCheck): AssertResultPayload;
/**
 * Install the in-page `ft` global, binding to the page's existing
 * `__NOP_DEBUGGER_API__` kernel (playground dev pages expose it via
 * `exposeAutomationApi`). Optionally connects the local test gateway.
 */
export declare function installFt(options?: {
    gateway?: boolean;
    waitForKernelMs?: number;
}): Promise<KernelAttachResult>;
export declare function getFt(): FtGlobal;
//# sourceMappingURL=kernel.d.ts.map