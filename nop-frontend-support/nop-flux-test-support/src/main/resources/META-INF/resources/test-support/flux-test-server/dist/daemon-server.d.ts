import { type DaemonStateRecord } from './daemon-protocol.js';
import { type BrowserHandle, type LauncherOptions } from './launcher.js';
import { type RunnerOptions, type RunSummary } from './runner.js';
interface DaemonServerOptions {
    instanceKey: string;
    baseTmpDir?: string;
    versionHash?: string;
    idleTimeoutMs?: number;
    launcher?: LauncherOptions;
    /** Test seam: custom browser factory. */
    createBrowser?: () => Promise<BrowserHandle>;
    /** Test seam: custom runSpecs implementation. */
    runSpecsImpl?: (options: RunnerOptions) => Promise<RunSummary>;
    /** Optional callback fired once graceful shutdown completes. */
    onShutdownComplete?: () => void;
}
export interface DaemonServerHandle {
    state: DaemonStateRecord;
    close: () => Promise<void>;
}
export declare function startDaemonServer(options: DaemonServerOptions): Promise<DaemonServerHandle>;
export {};
//# sourceMappingURL=daemon-server.d.ts.map