import type { SpecArtifacts, UnattributedException } from './artifacts.js';
import type { CommandLogNode } from './command-tree.js';
import type { SpecReplayView } from './spec-replay.js';
import type { AssertionSemantic } from './semantic.js';
/** Assertion-level record (TR1 four-level model: run → spec → test → assertion). */
export interface AssertionRecord {
    channel: 'expect' | 'expectWeb';
    assertion: string;
    passed: boolean;
    expected?: string;
    actual?: string;
    durationMs?: number;
    message?: string;
    semantic?: AssertionSemantic;
    /** WT1 Phase 3: seq of the most recent command entry in the case window at arrival; absent = spec-level. */
    commandSeq?: number;
}
export interface SpecDiagnostics {
    /** M5 DevSession: in-page kernel sessionId (window.__NOP_DEBUGGER_API__). */
    sessionId?: string;
    /** TR6: flux-test console diagnostic anchor (`<consoleBase>/__flux_test__#/runs/<runId>`). */
    replayUrl?: string;
    /** TR6: failed-spec replay evidence collected in the page-alive window. */
    replay?: SpecReplayView;
    /** WT3: structured surfacing for failures in the diagnostics/trace capture tail. */
    captureError?: string;
}
/** Case-level record (TR1). `commands` are the kernel entries recorded during the case window. */
export interface TestRecord {
    title: string;
    status: 'passed' | 'failed' | 'timeout';
    durationMs: number;
    error?: {
        message: string;
        stack?: string;
    };
    assertions: AssertionRecord[];
    commands?: CommandLogNode[];
}
interface KernelAttachSummary {
    attached: boolean;
    gatewayConnected: boolean;
    dropped: number;
}
export interface SpecResult {
    spec: string;
    status: 'passed' | 'failed' | 'timeout' | 'expected-failure';
    durationMs: number;
    error?: {
        message: string;
        stack?: string;
    };
    assertions?: {
        passed: number;
        failed: number;
    };
    tests?: TestRecord[];
    diagnostics?: SpecDiagnostics;
    kernelAttach?: KernelAttachSummary;
    artifacts?: SpecArtifacts;
    /** Total execution attempts for this spec (present when retries > 0 or attempt > 1). */
    attempts?: number;
}
export interface RunSummary {
    results: SpecResult[];
    passed: number;
    failed: number;
    exitCode: number;
    runId?: string;
    runsDir?: string;
    unattributedExceptions?: UnattributedException[];
}
export {};
//# sourceMappingURL=runner-types.d.ts.map