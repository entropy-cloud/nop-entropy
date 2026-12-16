import type { SpecCapture } from './artifacts.js';
import { type BridgeSpecContext, type BridgeState } from './bridges.js';
import type { CdpClient } from './cdp-client.js';
import type { DomCaptureHandle } from './dom-capture.js';
import { type TestGateway } from './gateway.js';
import type { BrowserHandle, PageHandle } from './launcher.js';
import { type ProbeSnapshotSeeds } from './probe.js';
import type { KernelEventCounts } from './spec-replay.js';
import type { VisualRunConfig } from './visual-snapshot.js';
import { type SpecEventWindow } from './spec-window.js';
export interface SpecExecutionContext {
    targetId: string;
    specName: string;
    page: PageHandle;
    window: SpecEventWindow;
    capture: SpecCapture;
    bridgeState: BridgeState;
    bridgeContext: BridgeSpecContext;
    exportScreenshots: boolean;
    wt9Ref: {
        current?: DomCaptureHandle;
    };
    lastMouse: {
        x: number;
        y: number;
    } | null;
    createdAt: number;
    disposed: boolean;
    collectProbeSeeds: () => ProbeSnapshotSeeds;
    getKernelEventCounts: () => KernelEventCounts;
}
interface CreateSpecContextOptions {
    specName: string;
    page: PageHandle;
    capture: SpecCapture;
    bridgeState: BridgeState;
    window?: SpecEventWindow;
    exportScreenshots?: boolean;
    visual?: VisualRunConfig;
}
export declare function createSpecEventWindow(specName: string): SpecEventWindow;
export declare function createSpecContext(options: CreateSpecContextOptions): SpecExecutionContext;
export declare function disposeSpecContext(ctx: SpecExecutionContext, ctxMap?: Map<string, SpecExecutionContext>): void;
/** Attach all four gateway page-event taps + request router for a ctxMap. */
export declare function wireGatewayContexts(gateway: TestGateway, ctxMap: Map<string, SpecExecutionContext>): () => void;
export interface SharedBrowserRuntime {
    browser: BrowserHandle;
    bridgeState: BridgeState;
    cdp?: CdpClient;
    crashed: boolean;
    shuttingDown: boolean;
    rebuilding: Promise<void> | null;
    closingTargets: Set<string>;
    abortHandlers: Map<string, (reason: string) => void>;
    offClose?: () => void;
    offDetached?: () => void;
}
export declare function isBrowserCrashError(err: unknown): boolean;
export declare function toCrashMessage(err: unknown): string;
export declare function createSharedBrowserRuntime(createBrowser: () => Promise<BrowserHandle>): Promise<SharedBrowserRuntime>;
export declare function disposeSharedBrowserRuntime(slot: SharedBrowserRuntime, closeBrowser: boolean): Promise<void>;
export declare function ensureHealthyBrowser(slot: SharedBrowserRuntime, canRebuild: boolean, createBrowser: () => Promise<BrowserHandle>): Promise<void>;
export {};
//# sourceMappingURL=spec-context.d.ts.map