import { spawn } from 'node:child_process';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { acquireDaemonLock, computeDaemonInstanceKey, computeDaemonVersionHash, readDaemonState, releaseDaemonLock, removeDaemonState, } from './daemon-protocol.js';
import { FluxTestError } from './errors.js';
import { discoverBrowserExecutable } from './launcher.js';
import { resolveWorktreeRoot } from './worktree-port.js';
import { Agent } from 'undici';
export const daemonDispatcherOptions = { headersTimeout: 0, bodyTimeout: 0 };
export function createDaemonDispatcher() {
    return new Agent(daemonDispatcherOptions);
}
let daemonDispatcher;
export function getDaemonDispatcher() {
    return (daemonDispatcher ??= createDaemonDispatcher());
}
function resolveInstanceKey(options = {}) {
    if (options.instanceKey)
        return options.instanceKey;
    const executablePath = discoverBrowserExecutable(options.executablePath);
    const headless = options.headless !== false;
    return computeDaemonInstanceKey(executablePath, headless, options.additionalArgs ?? [], options.worktreeRoot ?? resolveWorktreeRoot());
}
function isProcessAlive(pid) {
    try {
        process.kill(pid, 0);
        return true;
    }
    catch (err) {
        return err.code === 'EPERM';
    }
}
async function sleep(ms) {
    await new Promise((r) => setTimeout(r, ms));
}
/**
 * Decide what to do with an existing daemon record:
 * - `reuse`: healthy and version matches -> use it.
 * - `stop`: healthy with drifted version, or process already dead -> safe to stop/clean.
 * - `blocked`: alive but unresponsive (busy/in-flight) -> never rebuild over it.
 */
async function resolveExistingDaemonVerdict(state, expectedVersionHash, options) {
    const healthTimeoutMs = options.healthTimeoutMs ?? 500;
    const health = await probeDaemonHealth(state, healthTimeoutMs);
    if (health) {
        return health.versionHash === expectedVersionHash ? 'reuse' : 'stop';
    }
    // Probe failed: the daemon may merely be busy with a long run. Wait for it
    // to become responsive or die instead of blindly spawning a duplicate.
    const deadline = Date.now() + (options.busyRecoveryTimeoutMs ?? 15_000);
    while (Date.now() < deadline) {
        if (!isProcessAlive(state.pid))
            return 'stop';
        const retry = await probeDaemonHealth(state, healthTimeoutMs);
        if (retry) {
            return retry.versionHash === expectedVersionHash ? 'reuse' : 'stop';
        }
        await sleep(50);
    }
    return 'blocked';
}
async function probeDaemonHealth(state, timeoutMs = 500) {
    try {
        const res = await fetch(`http://127.0.0.1:${state.port}/health`, {
            method: 'GET',
            headers: { Authorization: `Bearer ${state.token}` },
            signal: AbortSignal.timeout(timeoutMs),
            dispatcher: getDaemonDispatcher(),
        });
        if (!res.ok)
            return null;
        const body = (await res.json());
        return body && body.ok === true ? body : null;
    }
    catch {
        return null;
    }
}
async function defaultSpawnDaemon(instanceKey, options) {
    const here = path.dirname(fileURLToPath(import.meta.url));
    const cliEntry = path.join(here, 'cli.js');
    const args = [cliEntry, '--daemon-serve', '--daemon-instance-key', instanceKey];
    if (options.executablePath) {
        args.push('--browser', options.executablePath);
    }
    if (options.headless === false) {
        args.push('--headed');
    }
    const child = spawn(process.execPath, args, {
        detached: true,
        stdio: 'ignore',
        env: {
            ...process.env,
            ...(options.idleTimeoutMs !== undefined
                ? { FLUX_TEST_DAEMON_IDLE_MS: String(options.idleTimeoutMs) }
                : {}),
        },
    });
    child.unref();
}
export async function queryDaemonStatus(options = {}) {
    const baseTmpDir = options.baseTmpDir ?? tmpdir();
    const instanceKey = resolveInstanceKey(options);
    const state = readDaemonState(instanceKey, baseTmpDir);
    if (!state) {
        return { running: false, instanceKey, state: null, health: null };
    }
    const health = await probeDaemonHealth(state, options.healthTimeoutMs ?? 500);
    return {
        running: Boolean(health?.ok),
        instanceKey,
        state,
        health,
    };
}
/**
 * Graceful-stop an existing daemon. Distinguishes a busy (409) daemon and a
 * live-but-slow daemon from a dead one: a blind SIGTERM fallback only fires
 * after liveness + ownership verification so reused PIDs and healthy busy
 * daemons are never signalled.
 */
async function shutdownDaemon(options = {}) {
    const baseTmpDir = options.baseTmpDir ?? tmpdir();
    const instanceKey = resolveInstanceKey(options);
    const state = readDaemonState(instanceKey, baseTmpDir);
    if (!state)
        return 'missing';
    const owner = { pid: state.pid, token: state.token };
    try {
        const res = await fetch(`http://127.0.0.1:${state.port}/shutdown`, {
            method: 'POST',
            headers: { Authorization: `Bearer ${state.token}` },
            signal: AbortSignal.timeout(2_000),
            dispatcher: getDaemonDispatcher(),
        });
        if (res.ok) {
            const deadline = Date.now() + 3_000;
            while (Date.now() < deadline && readDaemonState(instanceKey, baseTmpDir)) {
                await new Promise((r) => setTimeout(r, 30));
            }
            removeDaemonState(instanceKey, baseTmpDir, owner);
            return 'stopped';
        }
        if (res.status === 409) {
            return 'busy';
        }
    }
    catch {
        // daemon unreachable -> fall through to stale-process recovery
    }
    // Ownership re-check: if the state file was replaced or removed by another
    // actor, this pid/token pair is no longer ours to terminate.
    const current = readDaemonState(instanceKey, baseTmpDir);
    if (!current || current.pid !== state.pid || current.token !== state.token) {
        return 'stale';
    }
    // A slow-but-alive daemon (long synchronous work blocking >2s) must not be
    // SIGTERMed: probe health with a generous window before considering a kill.
    const health = await probeDaemonHealth(state, options.healthTimeoutMs ?? 2_000);
    if (health?.ok)
        return 'busy';
    try {
        process.kill(state.pid, 'SIGTERM');
    }
    catch (err) {
        // EPERM: PID reused by another user's process -> never touch it.
        if (err.code === 'EPERM')
            return 'stale';
        // ESRCH: already dead -> state cleanup still applies.
    }
    removeDaemonState(instanceKey, baseTmpDir, owner);
    return 'stopped';
}
export async function stopDaemon(options = {}) {
    return (await shutdownDaemon(options)) === 'stopped';
}
export async function ensureDaemon(options = {}) {
    const baseTmpDir = options.baseTmpDir ?? tmpdir();
    const instanceKey = resolveInstanceKey(options);
    const expectedVersionHash = options.versionHash ?? computeDaemonVersionHash();
    const healthTimeoutMs = options.healthTimeoutMs ?? 500;
    const existing = readDaemonState(instanceKey, baseTmpDir);
    if (existing) {
        const verdict = await resolveExistingDaemonVerdict(existing, expectedVersionHash, options);
        if (verdict === 'reuse')
            return existing;
        if (verdict === 'blocked') {
            throw new FluxTestError('cdp-launch-failed', `daemon (pid ${existing.pid}) is alive but unhealthy; refusing to spawn a duplicate daemon`, { instanceKey });
        }
        // Stale or versionHash drifted -> stop old daemon in-place
        if ((await shutdownDaemon({ ...options, baseTmpDir, instanceKey })) === 'busy') {
            throw new FluxTestError('cdp-launch-failed', `daemon (pid ${existing.pid}) is busy (409) with a drifted version; refusing to spawn a duplicate daemon`, { instanceKey });
        }
    }
    const lockPath = await acquireDaemonLock(instanceKey, baseTmpDir);
    try {
        // Re-check after acquiring lock in case a peer CLI just spawned the daemon
        const afterLock = readDaemonState(instanceKey, baseTmpDir);
        if (afterLock) {
            const verdict = await resolveExistingDaemonVerdict(afterLock, expectedVersionHash, options);
            if (verdict === 'reuse')
                return afterLock;
            if (verdict === 'blocked') {
                throw new FluxTestError('cdp-launch-failed', `daemon (pid ${afterLock.pid}) is alive but unhealthy; refusing to spawn a duplicate daemon`, { instanceKey });
            }
            if ((await shutdownDaemon({ ...options, baseTmpDir, instanceKey })) === 'busy') {
                throw new FluxTestError('cdp-launch-failed', `daemon (pid ${afterLock.pid}) is busy (409) with a drifted version; refusing to spawn a duplicate daemon`, { instanceKey });
            }
        }
        const spawner = options.spawnDaemon ?? ((key) => defaultSpawnDaemon(key, options));
        await spawner(instanceKey);
        const deadline = Date.now() + (options.spawnTimeoutMs ?? 15_000);
        while (Date.now() < deadline) {
            const state = readDaemonState(instanceKey, baseTmpDir);
            if (state && state.versionHash === expectedVersionHash) {
                const health = await probeDaemonHealth(state, healthTimeoutMs);
                if (health && health.versionHash === expectedVersionHash) {
                    return state;
                }
            }
            await new Promise((r) => setTimeout(r, 50));
        }
        throw new FluxTestError('cdp-launch-failed', `flux-test daemon failed to become healthy within ${options.spawnTimeoutMs ?? 15_000}ms`, { instanceKey });
    }
    finally {
        releaseDaemonLock(lockPath);
    }
}
export async function runViaDaemon(runOptions, clientOptions = {}) {
    const state = await ensureDaemon(clientOptions);
    const { onResult: _ignoreOnResult, overrides: _ignoreOverrides, ...serializable } = runOptions;
    const res = await fetch(`http://127.0.0.1:${state.port}/run`, {
        method: 'POST',
        headers: {
            Authorization: `Bearer ${state.token}`,
            'content-type': 'application/json',
        },
        body: JSON.stringify(serializable),
        dispatcher: getDaemonDispatcher(),
    });
    if (!res.ok) {
        const text = await res.text().catch(() => '');
        throw new FluxTestError('cdp-request-failed', `daemon /run failed with HTTP ${res.status}: ${text}`);
    }
    return (await res.json());
}
