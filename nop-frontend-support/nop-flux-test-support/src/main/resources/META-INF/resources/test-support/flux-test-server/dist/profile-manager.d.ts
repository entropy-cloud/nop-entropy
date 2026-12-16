export declare const PROFILES_ROOT_DIRNAME = "flux-test-profiles";
interface ProfileMeta {
    ownerPid: number;
    chromePid?: number;
    createdAt: number;
}
interface CreateProfileOptions {
    baseTmpDir?: string;
    ownerPid?: number;
}
interface ManagedProfileHandle {
    dir: string;
    cleanup: () => void;
}
type KillFn = (pid: number, signal?: NodeJS.Signals | number) => boolean | void;
interface SweepOrphanOptions {
    baseTmpDir?: string;
    killFn?: KillFn;
}
interface SweepOrphanResult {
    removed: string[];
    skipped: string[];
}
export declare function createManagedProfile(options?: CreateProfileOptions): ManagedProfileHandle;
export declare function readProfileMeta(profileDir: string): ProfileMeta | null;
export declare function writeProfileChromePid(profileDir: string, chromePid: number): void;
/**
 * Sweep orphan Chrome profile directories strictly inside `<tmpdir>/flux-test-profiles/`.
 * - `ESRCH`: owner dead -> SIGKILL lingering `chromePid` if present, then rmSync.
 * - `EPERM`: owner alive under another user -> NEVER delete.
 * - no throw: owner alive -> skip.
 */
export declare function sweepOrphanProfiles(options?: SweepOrphanOptions): SweepOrphanResult;
/**
 * Register sync `exit`/`uncaughtException` cleanup for a live browser child + profile.
 * Returns an unregister function to call when the browser closes normally.
 */
export declare function registerSyncProfileCleanup(getChromePid: () => number | undefined, cleanupProfile: () => void): () => void;
/**
 * Register async `SIGINT`/`SIGTERM` graceful shutdown hooks.
 * Returns an unregister function.
 */
export declare function registerGracefulSignalCleanup(onShutdown: () => Promise<void>): () => void;
export {};
//# sourceMappingURL=profile-manager.d.ts.map