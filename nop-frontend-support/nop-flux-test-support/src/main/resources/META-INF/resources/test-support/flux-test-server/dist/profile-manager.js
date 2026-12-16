import { randomBytes } from 'node:crypto';
import { existsSync, mkdirSync, readdirSync, readFileSync, realpathSync, rmSync, writeFileSync, } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
export const PROFILES_ROOT_DIRNAME = 'flux-test-profiles';
function getProfilesRoot(baseTmpDir = tmpdir()) {
    return path.join(baseTmpDir, PROFILES_ROOT_DIRNAME);
}
export function createManagedProfile(options = {}) {
    const root = getProfilesRoot(options.baseTmpDir);
    mkdirSync(root, { recursive: true });
    const ownerPid = options.ownerPid ?? process.pid;
    const nonce = randomBytes(6).toString('hex');
    const dir = path.join(root, `${ownerPid}-${nonce}`);
    mkdirSync(dir, { recursive: true });
    const meta = { ownerPid, createdAt: Date.now() };
    writeFileSync(path.join(dir, 'meta.json'), JSON.stringify(meta));
    let cleaned = false;
    const cleanup = () => {
        if (cleaned)
            return;
        cleaned = true;
        try {
            rmSync(dir, { recursive: true, force: true });
        }
        catch {
            // best-effort cleanup; next-launch orphan sweep handles leftovers
        }
    };
    return { dir, cleanup };
}
export function readProfileMeta(profileDir) {
    try {
        const raw = readFileSync(path.join(profileDir, 'meta.json'), 'utf8');
        const parsed = JSON.parse(raw);
        if (typeof parsed.ownerPid !== 'number' || !Number.isInteger(parsed.ownerPid))
            return null;
        return {
            ownerPid: parsed.ownerPid,
            ...(typeof parsed.chromePid === 'number' ? { chromePid: parsed.chromePid } : {}),
            createdAt: typeof parsed.createdAt === 'number' ? parsed.createdAt : 0,
        };
    }
    catch {
        return null;
    }
}
export function writeProfileChromePid(profileDir, chromePid) {
    try {
        const current = readProfileMeta(profileDir) ?? {
            ownerPid: process.pid,
            createdAt: Date.now(),
        };
        const next = { ...current, chromePid };
        writeFileSync(path.join(profileDir, 'meta.json'), JSON.stringify(next));
    }
    catch {
        // best-effort metadata update
    }
}
function isWithinRoot(realRoot, candidatePath) {
    try {
        const realCandidate = realpathSync(candidatePath);
        const prefix = realRoot.endsWith(path.sep) ? realRoot : `${realRoot}${path.sep}`;
        return realCandidate.startsWith(prefix);
    }
    catch {
        return false;
    }
}
function defaultKill(pid, signal) {
    return process.kill(pid, signal);
}
/**
 * Sweep orphan Chrome profile directories strictly inside `<tmpdir>/flux-test-profiles/`.
 * - `ESRCH`: owner dead -> SIGKILL lingering `chromePid` if present, then rmSync.
 * - `EPERM`: owner alive under another user -> NEVER delete.
 * - no throw: owner alive -> skip.
 */
export function sweepOrphanProfiles(options = {}) {
    const removed = [];
    const skipped = [];
    const root = getProfilesRoot(options.baseTmpDir);
    if (!existsSync(root))
        return { removed, skipped };
    let realRoot;
    try {
        realRoot = realpathSync(root);
    }
    catch {
        return { removed, skipped };
    }
    const killFn = options.killFn ?? defaultKill;
    let entries;
    try {
        entries = readdirSync(root);
    }
    catch {
        return { removed, skipped };
    }
    for (const entry of entries) {
        const childPath = path.join(root, entry);
        if (!isWithinRoot(realRoot, childPath)) {
            skipped.push(childPath);
            continue;
        }
        const meta = readProfileMeta(childPath);
        if (!meta) {
            skipped.push(childPath);
            continue;
        }
        let ownerDead = false;
        try {
            killFn(meta.ownerPid, 0);
            ownerDead = false;
        }
        catch (err) {
            const code = err?.code;
            if (code === 'ESRCH') {
                ownerDead = true;
            }
            else {
                // EPERM or any other error: never delete
                skipped.push(childPath);
                continue;
            }
        }
        if (!ownerDead) {
            skipped.push(childPath);
            continue;
        }
        if (typeof meta.chromePid === 'number' && meta.chromePid > 0) {
            try {
                killFn(meta.chromePid, 'SIGKILL');
            }
            catch {
                // already dead or EPERM
            }
        }
        try {
            rmSync(childPath, { recursive: true, force: true });
            removed.push(childPath);
        }
        catch {
            skipped.push(childPath);
        }
    }
    return { removed, skipped };
}
/**
 * Register sync `exit`/`uncaughtException` cleanup for a live browser child + profile.
 * Returns an unregister function to call when the browser closes normally.
 */
export function registerSyncProfileCleanup(getChromePid, cleanupProfile) {
    const onExit = () => {
        const pid = getChromePid();
        if (typeof pid === 'number' && pid > 0) {
            try {
                process.kill(pid, 'SIGKILL');
            }
            catch {
                // already dead
            }
        }
        cleanupProfile();
    };
    process.on('exit', onExit);
    return () => {
        process.off('exit', onExit);
    };
}
/**
 * Register async `SIGINT`/`SIGTERM` graceful shutdown hooks.
 * Returns an unregister function.
 */
export function registerGracefulSignalCleanup(onShutdown) {
    let triggered = false;
    const handler = () => {
        if (triggered)
            return;
        triggered = true;
        void onShutdown();
    };
    process.on('SIGINT', handler);
    process.on('SIGTERM', handler);
    return () => {
        process.off('SIGINT', handler);
        process.off('SIGTERM', handler);
    };
}
