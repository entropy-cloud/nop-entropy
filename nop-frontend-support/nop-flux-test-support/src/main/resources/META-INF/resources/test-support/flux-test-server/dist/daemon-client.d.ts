import { type DaemonClientOptions, type DaemonHealthResponse, type DaemonStateRecord } from './daemon-protocol.js';
import type { RunnerOptions, RunSummary } from './runner.js';
import { Agent } from 'undici';
export declare const daemonDispatcherOptions: {
    readonly headersTimeout: 0;
    readonly bodyTimeout: 0;
};
export declare function createDaemonDispatcher(): Agent;
export declare function getDaemonDispatcher(): Agent;
export interface DaemonStatusResult {
    running: boolean;
    instanceKey: string;
    state: DaemonStateRecord | null;
    health: DaemonHealthResponse | null;
}
export declare function queryDaemonStatus(options?: DaemonClientOptions): Promise<DaemonStatusResult>;
export declare function stopDaemon(options?: DaemonClientOptions): Promise<boolean>;
export declare function ensureDaemon(options?: DaemonClientOptions): Promise<DaemonStateRecord>;
export declare function runViaDaemon(runOptions: RunnerOptions, clientOptions?: DaemonClientOptions): Promise<RunSummary>;
//# sourceMappingURL=daemon-client.d.ts.map