import { type ScreenshotMode } from './artifacts.js';
import { type FrameStrategy, type SnapshotDensity } from './dom-capture.js';
import { TestGateway } from './gateway.js';
import { type BrowserHandle, type LauncherOptions } from './launcher.js';
import type { RunSummary, SpecResult } from './runner-types.js';
export type { RunSummary, SpecResult, TestRecord } from './runner-types.js';
import { type SharedBrowserRuntime, type SpecExecutionContext } from './spec-context.js';
import { type BundleCache, type BundledSpec } from './spec-loader.js';
import { type ShardOptions } from './worker-plan.js';
interface RunnerOverrides {
    browser?: BrowserHandle;
    gateway?: TestGateway;
    gatewayPort?: number;
    /** P1-MA2.1R2-01: gateway handshake token for an externally owned gateway. */
    gatewayToken?: string;
    skipHttpReady?: boolean;
    createBrowser?: () => Promise<BrowserHandle>;
    createGateway?: () => Promise<{
        gateway: TestGateway;
        port: number;
        token?: string;
    }>;
    bundleSpec?: (specPath: string) => Promise<BundledSpec>;
    bundleCache?: BundleCache;
    /** Pre-wired gateway context map owned by an external host (e.g. daemon). */
    sharedCtxMap?: Map<string, SpecExecutionContext>;
    /** Pre-created shared browser runtime owned by an external host (e.g. daemon). */
    sharedBrowserSlot?: SharedBrowserRuntime;
    historicalDurations?: ReadonlyMap<string, number> | Record<string, number>;
}
export interface RunnerOptions {
    specPaths: string[];
    baseUrl: string;
    viewport?: {
        width: number;
        height: number;
    };
    timeoutMs?: number;
    workers?: number;
    serial?: boolean;
    retries?: number;
    shard?: ShardOptions;
    reuseBrowser?: boolean;
    multiInstance?: boolean;
    failFast?: boolean;
    launcher?: LauncherOptions;
    expectedFailures?: string[];
    specTimeouts?: Record<string, number>;
    reportPath?: string;
    onResult?: (result: SpecResult) => void;
    onShareEvidence?: (serialized: string) => void;
    driverEntryPath?: string;
    screenshot?: ScreenshotMode;
    video?: boolean;
    artifactsDir?: string;
    runsDir?: string;
    captureDomSnapshots?: boolean;
    snapshotDensity?: SnapshotDensity;
    frameStrategy?: FrameStrategy;
    consoleBaseUrl?: string;
    overrides?: RunnerOverrides;
}
export declare function runSpecs(options: RunnerOptions): Promise<RunSummary>;
//# sourceMappingURL=runner.d.ts.map