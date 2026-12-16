export { CdpClient, type CdpEvent } from './cdp-client.js';
export { FluxTestError, isFluxTestError, type FluxTestErrorCode } from './errors.js';
export { launchBrowser, discoverBrowserExecutable, waitForHttpReady, type BrowserHandle, type LauncherOptions, type PageHandle, } from './launcher.js';
export { TestGateway, type GatewayPeer, type GatewayPageEvent } from './gateway.js';
export { bundleSpec, createBundleCache, specEvaluateExpression, type BundleCache, type BundleCacheStats, type BundledSpec, } from './spec-loader.js';
export { sweepOrphanProfiles } from './profile-manager.js';
export { computeDaemonInstanceKey, type DaemonClientOptions, type DaemonHealthResponse, type DaemonStateRecord, } from './daemon-protocol.js';
export { queryDaemonStatus, stopDaemon } from './daemon-client.js';
export { runSpecs, type RunSummary, type SpecResult, type RunnerOptions } from './runner.js';
export { resolveWorkerPlan, type ShardOptions, type ResolvedWorkerPlan } from './worker-plan.js';
export { reportToTerminal, reportToJson } from './reporter.js';
export { resolveReporters, BUILTIN_REPORTER_NAMES, type FluxTestReporter, type ReporterOutput, type ReporterFileOutput, } from './reporters/index.js';
export { runCli, collectSpecFiles, type CliArgs } from './cli.js';
export { startConsoleServer, type ConsoleHandle, type ConsoleServerOptions, } from './console-server.js';
export { persistRunHistory, listRunHistory, readRunHistory, loadRecentRunRecords, applyRetention, resolveBranch, extractVisualArtifacts, defaultRunsDir, DEFAULT_HISTORY_RETENTION_MAX, type RunHistoryRecord, type RunHistoryEntry, type RunHistoryMode, type RetentionOptions, type RetentionResult, type VisualArtifact, } from './run-history.js';
export { computeFlakeStats, computeTrend, formatFlakeSummary, DEFAULT_FLAKE_WINDOW, type FlakeClassification, type FlakeRunInput, type FlakeRunSpecInput, type FlakeStat, type TrendDirection, type DurationPoint, type FailureTopEntry, type TrendSummary, } from './flake-stats.js';
export { CONSOLE_PEER_ID } from './gateway.js';
//# sourceMappingURL=index.d.ts.map