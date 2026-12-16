#!/usr/bin/env node
import { type RunHistoryMode } from './run-history.js';
import type { ScreenshotMode } from './artifacts.js';
import { type ShardOptions } from './worker-plan.js';
export interface CliArgs {
    spec?: string;
    dir?: string;
    baseUrl: string;
    timeoutMs: number;
    report?: string;
    reporter?: string;
    expectedFailures: string[];
    noDriver?: boolean;
    open?: boolean;
    watch?: boolean;
    malformed?: boolean;
    screenshot: ScreenshotMode;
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
export declare function deriveRunMode(args: Pick<CliArgs, 'spec' | 'dir'>): RunHistoryMode;
export declare function parseArgs(argv: string[]): CliArgs;
export declare function sharedRunOptions(args: CliArgs): {
    reportPath: string | undefined;
    driverEntryPath: string | undefined;
    screenshot: ScreenshotMode;
    video: boolean | undefined;
    artifactsDir: string | undefined;
    captureDomSnapshots?: boolean | undefined;
    snapshotDensity?: "per-anchor" | "sampled" | undefined;
    frameStrategy?: "every-event" | "mutation" | "off" | undefined;
};
export declare function runCli(argv: string[]): Promise<number>;
//# sourceMappingURL=cli.d.ts.map