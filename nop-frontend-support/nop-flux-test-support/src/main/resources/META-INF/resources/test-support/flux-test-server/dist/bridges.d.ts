import type { CdpClient } from './cdp-client.js';
import type { PageHandle } from './launcher.js';
import { type DownloadRouter } from './download-router.js';
import { type VisualRunConfig } from './visual-snapshot.js';
/** Per-spec mutable bridge context owned by SpecExecutionContext. */
export interface BridgeSpecContext {
    axeInjected: boolean;
    specName: string;
    downloadDir?: string;
    uploadBatchDirs?: string[];
    captureDir?: string;
    exportScreenshots?: boolean;
    /** Opt-in visual snapshot config (mode none/absent = zero visual IO). */
    visual?: VisualRunConfig;
    /** Failure-boundary registration for visual compare artifacts (actual/diff PNGs). */
    registerVisualArtifact?: (name: string) => void;
}
export interface BridgeState {
    client: CdpClient;
    uploadDir: string;
    downloadRouter: DownloadRouter;
    /** Legacy shared axe-core flag; per-spec contexts isolate via BridgeSpecContext or axeInjectedSessions. */
    axeInjected: boolean;
    axeInjectedSessions: Set<string>;
    /** Monotonic counter guaranteeing unique upload batch directories even within the same millisecond. */
    uploadSeq: number;
}
export declare function createBridgeState(client: CdpClient): Promise<BridgeState>;
/**
 * Page→Node special-bridge requests (`bridge.*` on the real-input relay):
 * initScript / clipboard permissions / download capture, all via CDP.
 * `page` is the runner's active page (addInitScript targets its session).
 */
export declare function handleBridgeRequest(state: BridgeState, page: PageHandle, method: string, params?: Record<string, unknown>, specContext?: BridgeSpecContext): Promise<Record<string, unknown>>;
export declare function disposeBridgeState(state: BridgeState): void;
//# sourceMappingURL=bridges.d.ts.map