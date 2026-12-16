import { TestGateway } from './gateway.js';
import type { ScreenshotMode } from './artifacts.js';
export interface ConsoleServerOptions {
    specsDir: string;
    baseUrl: string;
    timeoutMs: number;
    driverEntryPath?: string;
    reportPath?: string;
    /** History persistence dir (defaults to <cwd>/_tmp/flux-runs). */
    runsDir?: string;
    /** Optional branch label recorded on persisted runs (falls back to CI env). */
    branch?: string;
    /** Max managed runs to keep after each run (default 200; 0 disables). */
    historyRetentionMax?: number;
    /** Max age in days for managed runs (default disabled; 0 disables). */
    historyRetentionDays?: number;
    /** Failure screenshot mode passed through to the runner (default viewport). */
    screenshot?: ScreenshotMode;
    /** Export tagged ft.screenshot() calls as real CDP PNGs into the run dir. */
    exportScreenshots?: boolean;
    /** Per-spec screencast keyframes recording (default off). */
    video?: boolean;
    /** WT9: DOM snapshot/AXTree anchor capture (default off). */
    captureDomSnapshots?: boolean;
    /** WT9 snapshot density tier (default sampled). */
    snapshotDensity?: 'sampled' | 'per-anchor';
    /** WT9 frame strategy: off (default) | mutation (c) | every-event (b). */
    frameStrategy?: 'off' | 'mutation' | 'every-event';
    /** Artifact output dir override passed through to the runner. */
    artifactsDir?: string;
    /** Generated html-report directory served read-only at /__flux_test__/report (TR4). */
    reportDir?: string;
    /** Test hook: replace the real runner (which needs a browser). */
    runOverride?: (specFullPath: string) => Promise<unknown>;
    /** Test hook: replace gateway wiring (unit tests). */
    gatewayOverride?: TestGateway;
}
export interface ConsoleHandle {
    port: number;
    close(): Promise<void>;
}
/**
 * Console v1 host: HTTP server for the Console page + spec/run API, sharing
 * the WebSocket upgrade path with the gateway. Runs live in the CLI process.
 */
export declare function startConsoleServer(options: ConsoleServerOptions): Promise<ConsoleHandle>;
//# sourceMappingURL=console-server.d.ts.map