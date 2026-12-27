export interface DaemonStateRecord {
    pid: number;
    chromePid?: number;
    port: number;
    token: string;
    startedAt: number;
    idleTimeoutMs: number;
    versionHash: string;
}
export interface DaemonHealthResponse {
    ok: boolean;
    inFlight: number;
    versionHash: string;
    pid: number;
    chromePid?: number;
}
export interface DaemonClientOptions {
    baseTmpDir?: string;
    executablePath?: string;
    headless?: boolean;
    additionalArgs?: string[];
    /** Absolute worktree root; resolves to the caller's worktree when omitted. */
    worktreeRoot?: string;
    instanceKey?: string;
    versionHash?: string;
    idleTimeoutMs?: number;
    healthTimeoutMs?: number;
    /** Max wait for an alive-but-unresponsive (busy) daemon before refusing to rebuild. */
    busyRecoveryTimeoutMs?: number;
    spawnTimeoutMs?: number;
    /** Test seam: override how a new daemon process is spawned. */
    spawnDaemon?: (instanceKey: string) => Promise<void>;
}
export declare function getDaemonStatePath(instanceKey: string, baseTmpDir?: string): string;
export declare function getDaemonLockPath(instanceKey: string, baseTmpDir?: string): string;
export declare function computeDaemonInstanceKey(executablePath: string, headless: boolean, additionalArgs?: string[], worktreeRoot?: string): string;
export declare function computeDaemonVersionHash(): string;
export declare function generateDaemonToken(): string;
export declare function resolveDaemonIdleTimeoutMs(override?: number): number;
export declare function writeDaemonState(instanceKey: string, record: DaemonStateRecord, baseTmpDir?: string): string;
export declare function readDaemonState(instanceKey: string, baseTmpDir?: string): DaemonStateRecord | null;
/**
 * Delete the daemon state file for `instanceKey`. When `owner` is given the
 * current on-disk record must match its `{ pid, token }` pair — an older
 * daemon shutting down must never delete a newer daemon's state file.
 */
export declare function removeDaemonState(instanceKey: string, baseTmpDir?: string, owner?: {
    pid: number;
    token: string;
}): void;
export declare function acquireDaemonLock(instanceKey: string, baseTmpDir?: string, timeoutMs?: number): Promise<string | null>;
export declare function releaseDaemonLock(lockPath: string | null): void;
//# sourceMappingURL=daemon-protocol.d.ts.map