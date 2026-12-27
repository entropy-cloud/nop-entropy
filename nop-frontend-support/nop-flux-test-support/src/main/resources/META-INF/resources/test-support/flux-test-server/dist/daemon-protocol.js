import { createHash, randomBytes } from 'node:crypto';
import { chmodSync, existsSync, mkdirSync, readFileSync, renameSync, rmSync, statSync, writeFileSync, } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
const DAEMON_ROOT_DIRNAME = 'flux-test-daemon';
const DEFAULT_DAEMON_IDLE_MS = 120_000;
const STALE_LOCK_MS = 15_000;
function getDaemonRoot(baseTmpDir = tmpdir()) {
    return path.join(baseTmpDir, DAEMON_ROOT_DIRNAME);
}
export function getDaemonStatePath(instanceKey, baseTmpDir = tmpdir()) {
    return path.join(getDaemonRoot(baseTmpDir), `${instanceKey}.json`);
}
export function getDaemonLockPath(instanceKey, baseTmpDir = tmpdir()) {
    return path.join(getDaemonRoot(baseTmpDir), `${instanceKey}.lock`);
}
export function computeDaemonInstanceKey(executablePath, headless, additionalArgs = [], worktreeRoot = '') {
    const sortedArgs = [...additionalArgs].sort();
    const payload = JSON.stringify({
        executablePath,
        headless,
        additionalArgs: sortedArgs,
        worktreeRoot,
    });
    return createHash('sha256').update(payload).digest('hex');
}
export function computeDaemonVersionHash() {
    const here = path.dirname(fileURLToPath(import.meta.url));
    const pkgPath = path.resolve(here, '../package.json');
    const hash = createHash('sha256');
    try {
        hash.update(readFileSync(pkgPath, 'utf8'));
    }
    catch {
        hash.update('flux-test-server-unknown');
    }
    for (const file of ['daemon-server.js', 'daemon-protocol.js', 'runner.js']) {
        const full = path.join(here, file);
        try {
            const st = statSync(full);
            hash.update(`${file}:${st.mtimeMs}:${st.size}`);
        }
        catch {
            // tsx/vitest dev mode: fall back to source file
            const tsFull = path.join(here, file.replace(/\.js$/, '.ts'));
            try {
                const st = statSync(tsFull);
                hash.update(`${file}:${st.mtimeMs}:${st.size}`);
            }
            catch {
                hash.update(`${file}:missing`);
            }
        }
    }
    return hash.digest('hex').slice(0, 16);
}
export function generateDaemonToken() {
    return randomBytes(16).toString('hex');
}
export function resolveDaemonIdleTimeoutMs(override) {
    if (typeof override === 'number' && Number.isFinite(override) && override > 0) {
        return override;
    }
    const raw = process.env.FLUX_TEST_DAEMON_IDLE_MS;
    if (raw) {
        const parsed = Number(raw);
        if (Number.isFinite(parsed) && parsed > 0)
            return parsed;
    }
    return DEFAULT_DAEMON_IDLE_MS;
}
export function writeDaemonState(instanceKey, record, baseTmpDir = tmpdir()) {
    const root = getDaemonRoot(baseTmpDir);
    mkdirSync(root, { recursive: true, mode: 0o700 });
    const target = getDaemonStatePath(instanceKey, baseTmpDir);
    const tmp = `${target}.${process.pid}.${randomBytes(4).toString('hex')}.tmp`;
    writeFileSync(tmp, JSON.stringify(record, null, 2), { mode: 0o600 });
    try {
        chmodSync(tmp, 0o600);
    }
    catch {
        // ignore on platforms without POSIX chmod
    }
    renameSync(tmp, target);
    return target;
}
export function readDaemonState(instanceKey, baseTmpDir = tmpdir()) {
    const target = getDaemonStatePath(instanceKey, baseTmpDir);
    if (!existsSync(target))
        return null;
    try {
        const raw = readFileSync(target, 'utf8');
        const parsed = JSON.parse(raw);
        if (typeof parsed.pid !== 'number' ||
            typeof parsed.port !== 'number' ||
            typeof parsed.token !== 'string' ||
            typeof parsed.versionHash !== 'string') {
            return null;
        }
        return {
            pid: parsed.pid,
            ...(typeof parsed.chromePid === 'number' ? { chromePid: parsed.chromePid } : {}),
            port: parsed.port,
            token: parsed.token,
            startedAt: typeof parsed.startedAt === 'number' ? parsed.startedAt : 0,
            idleTimeoutMs: typeof parsed.idleTimeoutMs === 'number' ? parsed.idleTimeoutMs : DEFAULT_DAEMON_IDLE_MS,
            versionHash: parsed.versionHash,
        };
    }
    catch {
        return null;
    }
}
/**
 * Delete the daemon state file for `instanceKey`. When `owner` is given the
 * current on-disk record must match its `{ pid, token }` pair — an older
 * daemon shutting down must never delete a newer daemon's state file.
 */
export function removeDaemonState(instanceKey, baseTmpDir = tmpdir(), owner) {
    if (owner) {
        const current = readDaemonState(instanceKey, baseTmpDir);
        if (!current)
            return;
        if (current.pid !== owner.pid || current.token !== owner.token)
            return;
    }
    try {
        rmSync(getDaemonStatePath(instanceKey, baseTmpDir), { force: true });
    }
    catch {
        // best-effort
    }
}
export async function acquireDaemonLock(instanceKey, baseTmpDir = tmpdir(), timeoutMs = 10_000) {
    const root = getDaemonRoot(baseTmpDir);
    mkdirSync(root, { recursive: true, mode: 0o700 });
    const lockPath = getDaemonLockPath(instanceKey, baseTmpDir);
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
        try {
            mkdirSync(lockPath, { mode: 0o700 });
            return lockPath;
        }
        catch (err) {
            const code = err?.code;
            if (code !== 'EEXIST')
                throw err;
            try {
                const st = statSync(lockPath);
                if (Date.now() - st.mtimeMs > STALE_LOCK_MS) {
                    rmSync(lockPath, { recursive: true, force: true });
                    continue;
                }
            }
            catch {
                continue;
            }
            await new Promise((r) => setTimeout(r, 50));
        }
    }
    return null;
}
export function releaseDaemonLock(lockPath) {
    if (!lockPath)
        return;
    try {
        rmSync(lockPath, { recursive: true, force: true });
    }
    catch {
        // best-effort
    }
}
