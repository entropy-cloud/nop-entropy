#!/usr/bin/env node
import { type RunHistoryMode } from './run-history.js';
import type { ScreenshotMode } from './artifacts.js';
import { type VisualMode } from './visual-snapshot.js';
import { type ShardOptions } from './worker-plan.js';
export interface CliArgs {
    /** Repeatable --spec; empty/undefined in --dir / full modes. */
    specs?: string[];
    dir?: string;
    baseUrl: string;
    timeoutMs: number;
    report?: string;
    reporter?: string;
    expectedFailures: string[];
    noDriver?: boolean;
    /** Max ms the driver waits for the in-page kernel before giving up (default 15000). */
    waitForKernelMs?: number;
    /** Disable the runner's automatic `window.__FLUX_DEVTOOLS__ = true` init-script injection. */
    noDebuggerKernel?: boolean;
    /** Explicit flux-test-driver source entry (TS or JS); overrides the upstream dev-repo layout. Env: FLUX_TEST_DRIVER_ENTRY. */
    driverEntry?: string;
    /** Prebuilt driver IIFE bundle to inject as-is (skips driver esbuild). Env: FLUX_TEST_DRIVER_BUNDLE. */
    driverBundle?: string;
    open?: boolean;
    watch?: boolean;
    malformed?: boolean;
    screenshot: ScreenshotMode;
    visual?: VisualMode;
    visualThreshold?: number;
    visualBaselineDir?: string;
    artifactsDir?: string;
    video?: boolean;
    captureDomSnapshots?: boolean;
    snapshotDensity?: 'sampled' | 'per-anchor';
    frameStrategy?: 'off' | 'mutation' | 'every-event';
    runsDir?: string;
    shareOut?: string;
    branch?: string;
    historyRetentionMax?: number;
    historyRetentionDays?: number;
    flakeSummary?: boolean;
    flakeStats?: boolean;
    flakeWindow?: number;
    workers?: number;
    serial?: boolean;
    retries?: number;
    shard?: ShardOptions;
    reuseBrowser?: boolean;
    multiInstance?: boolean;
    failFast?: boolean;
    daemonCommand?: 'status' | 'stop';
    daemonServe?: boolean;
    daemonInstanceKey?: string;
}
export { collectSpecFiles } from './spec-discovery.js';
/**
 * Resolve the flux-test-driver source entry used to bundle the injected driver
 * (and the spec-import alias): explicit `--driver-entry` / FLUX_TEST_DRIVER_ENTRY
 * wins; otherwise the upstream dev-repo layout
 * packages/flux-test-server/dist/cli.js → packages/flux-test-driver/src/index.ts.
 */
export declare function resolveDriverEntryPath(explicit?: string): string;
export declare function deriveRunMode(args: Pick<CliArgs, 'specs' | 'dir'>): RunHistoryMode;
export declare function parseArgs(argv: string[]): CliArgs;
export declare function sharedRunOptions(args: CliArgs): {
    reportPath: string | undefined;
    driverEntryPath: string | undefined;
    driverBundlePath: string | undefined;
    screenshot: ScreenshotMode;
    exportScreenshots?: boolean | undefined;
    waitForKernelMs: number | undefined;
    enableDebuggerKernel?: boolean | undefined;
    visual?: import("./visual-snapshot.js").VisualRunConfig | undefined;
    video: boolean | undefined;
    artifactsDir: string | undefined;
    captureDomSnapshots?: boolean | undefined;
    snapshotDensity?: "per-anchor" | "sampled" | undefined;
    frameStrategy?: "every-event" | "mutation" | "off" | undefined;
};
export declare function runCli(argv: string[]): Promise<number>;
//# sourceMappingURL=cli.d.ts.map