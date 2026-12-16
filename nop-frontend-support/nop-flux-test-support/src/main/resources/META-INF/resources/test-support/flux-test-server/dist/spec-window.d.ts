import { buildCommandTree, type CommandLogEntry } from './command-tree.js';
export { buildCommandTree };
import type { AssertionRecord, SpecResult, TestRecord } from './runner-types.js';
export interface TestFramePayload {
    phase: 'start' | 'end' | 'attach';
    title?: unknown;
    status?: unknown;
    durationMs?: unknown;
    error?: {
        message?: unknown;
        stack?: unknown;
    };
    attached?: unknown;
    gatewayConnected?: unknown;
}
export interface SpecEventWindow {
    specTitle: string;
    usedFtTest: boolean;
    open: {
        title: string;
        startedAt: number;
        seqStart: number;
        assertions: AssertionRecord[];
        lastCommandSeq?: number;
    } | null;
    tests: TestRecord[];
    pendingAssertions: AssertionRecord[];
    commandEntries: CommandLogEntry[];
    maxSeq: number;
    kernelAttach: {
        attached: boolean;
        gatewayConnected: boolean;
    } | null;
    dropped: number;
    closed: boolean;
}
export declare function toAssertionRecord(payload: unknown): AssertionRecord | null;
export declare function withCommandStatuses(test: TestRecord): TestRecord;
/** Attach the collected window to a finished SpecResult. */
export declare function closeSpecWindow(result: SpecResult, window: SpecEventWindow): void;
//# sourceMappingURL=spec-window.d.ts.map