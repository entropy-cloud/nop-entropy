export interface IsolationFixtureServer {
    baseUrl: string;
    port: number;
    resetBarriers(): void;
    close(): Promise<void>;
}
/**
 * Self-contained loopback HTTP fixture server for real-Chrome T1–T6 isolation tests.
 * Provides:
 * - `/` HTML fixture with minimal `__NOP_DEBUGGER_API__` stub (instant attach)
 * - `/barrier?group=<id>&count=<n>` deterministic concurrency rendezvous
 * - `/api/echo` echoes query + `x-spec-token` header as JSON
 * - `/download?name=<file>&body=<text>` attachment download endpoint
 * - `/now` authoritative wall-clock epoch ms from Node (unaffected by page clock shim)
 */
export declare function startIsolationFixtureServer(): Promise<IsolationFixtureServer>;
export declare function createTempSpecHarness(): {
    writeSpec(name: string, body: string): string;
    createRunsDir(): string;
    cleanup(): void;
};
//# sourceMappingURL=isolation-matrix.test-support.d.ts.map