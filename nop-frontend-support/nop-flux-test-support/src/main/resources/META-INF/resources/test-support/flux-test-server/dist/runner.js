import { randomBytes } from 'node:crypto';
import { mkdirSync, writeFileSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { createSpecCapture, } from './artifacts.js';
import { TestGateway } from './gateway.js';
import { launchBrowser, waitForHttpReady, } from './launcher.js';
import { createRunDir } from './run-dir.js';
import { isDefaultKernelTestPolicy, parseKernelTestPolicy, resolveKernelTestPolicy, } from './kernel-policy.js';
import { createSharedBrowserRuntime, createSpecEventWindow, disposeSharedBrowserRuntime, ensureHealthyBrowser, isBrowserCrashError, toCrashMessage, wireGatewayContexts, } from './spec-context.js';
import { bundleSpec, bundleStandalone, } from './spec-loader.js';
import { runSingleSpec } from './runner-spec.js';
import { closeSpecWindow } from './spec-window.js';
import { applyShardAndOrder, loadHistoricalSpecDurations, resolveWorkerPlan, } from './worker-plan.js';
async function preBundleSpecs(entries, concurrency, bundleFn) {
    const outcomes = new Map();
    const uniquePaths = [...new Set(entries.map((e) => e.specPath))];
    let cursor = 0;
    const workerCount = Math.min(Math.max(1, concurrency), Math.max(1, uniquePaths.length));
    await Promise.all(Array.from({ length: workerCount }, async () => {
        while (cursor < uniquePaths.length) {
            const specPath = uniquePaths[cursor++];
            try {
                const bundled = await bundleFn(specPath);
                outcomes.set(specPath, { ok: true, bundled });
            }
            catch (error) {
                outcomes.set(specPath, { ok: false, error });
            }
        }
    }));
    return outcomes;
}
export async function runSpecs(options) {
    const timeoutMs = options.timeoutMs ?? 30_000;
    // Launcher-global kernel test mode: explicit option wins, then env JSON
    // (FLUX_TEST_KERNEL_POLICY). Default/invalid env = mode off.
    const launcherKernelTestPolicy = resolveKernelTestPolicy(options.kernelTestPolicy ??
        parseKernelTestPolicy(process.env.FLUX_TEST_KERNEL_POLICY
            ? JSON.parse(process.env.FLUX_TEST_KERNEL_POLICY)
            : undefined));
    const expected = new Set(options.expectedFailures ?? []);
    const screenshotMode = options.screenshot ?? 'viewport';
    const video = options.video ?? false;
    const plan = resolveWorkerPlan({
        specCount: options.specPaths.length,
        workers: options.workers,
        serial: options.serial,
        multiInstance: options.multiInstance,
        reuseBrowser: options.reuseBrowser,
        retries: options.retries,
        failFast: options.failFast,
        shard: options.shard,
    });
    const run = createRunDir({
        runsDir: options.runsDir,
        specName: options.specPaths[0] ? path.basename(options.specPaths[0]) : undefined,
    });
    const artifactsDir = options.artifactsDir ?? run.dir;
    const unattributed = [];
    if (!options.overrides?.skipHttpReady) {
        await waitForHttpReady(new URL('__healthcanary__', options.baseUrl).toString().replace('__healthcanary__/', ''));
    }
    const historicalDurations = options.overrides?.historicalDurations ?? loadHistoricalSpecDurations(options.runsDir);
    const shardedPlan = applyShardAndOrder(options.specPaths, {
        shard: plan.shard,
        historicalDurations,
    });
    const dispatchEntries = shardedPlan.dispatchOrder;
    const effectiveWorkers = dispatchEntries.length <= 1 ? 1 : Math.min(plan.workers, dispatchEntries.length);
    const outputSlotByOriginalIndex = new Map();
    shardedPlan.inputOrder.forEach((entry, idx) => outputSlotByOriginalIndex.set(entry.originalIndex, idx));
    const orderedResults = new Array(shardedPlan.inputOrder.length);
    const bundleCache = options.overrides?.bundleCache;
    const driverEntryPath = options.driverEntryPath;
    const bundleFn = options.overrides?.bundleSpec ??
        (bundleCache
            ? (specPath) => bundleCache.bundleSpec(specPath, driverEntryPath)
            : driverEntryPath
                ? (specPath) => bundleSpec(specPath, driverEntryPath)
                : bundleSpec);
    const standaloneFn = bundleCache
        ? (entryPath, globalName) => bundleCache.bundleStandalone(entryPath, globalName)
        : bundleStandalone;
    const [driverCode, preBundled] = await Promise.all([
        options.driverBundlePath
            ? readFile(options.driverBundlePath, 'utf8')
            : options.driverEntryPath
                ? standaloneFn(options.driverEntryPath, 'flux_test_driver').then((b) => b.code)
                : Promise.resolve(undefined),
        preBundleSpecs(dispatchEntries, effectiveWorkers, bundleFn),
    ]);
    const createBrowserFn = options.overrides?.createBrowser ??
        (options.overrides?.browser
            ? async () => options.overrides.browser
            : () => launchBrowser(options.launcher));
    const canRebuildBrowser = Boolean(options.overrides?.createBrowser || !options.overrides?.browser);
    const createGatewayFn = options.overrides?.createGateway ??
        (async () => {
            const gateway = new TestGateway();
            // P1-MA2.1R2-01: per-gateway handshake token injected into the kernel
            // face; loopback Origin alone does not authenticate the page under test.
            const token = randomBytes(24).toString('hex');
            const port = await gateway.listen({ token });
            return { gateway, port, token };
        });
    let sharedGateway = null;
    let sharedGatewayPort = 0;
    let sharedGatewayToken;
    let sharedCtxMap = null;
    let unwireSharedGateway = null;
    let sharedBrowserSlot = null;
    const ownsSharedBrowserSlot = !options.overrides?.sharedBrowserSlot;
    if (plan.reuseBrowser) {
        if (options.overrides?.gateway) {
            sharedGateway = options.overrides.gateway;
            sharedGatewayPort = options.overrides.gatewayPort ?? 0;
            sharedGatewayToken = options.overrides.gatewayToken;
        }
        else {
            const gw = await createGatewayFn();
            sharedGateway = gw.gateway;
            sharedGatewayPort = gw.port;
            sharedGatewayToken = gw.token;
        }
        if (options.overrides?.sharedCtxMap) {
            sharedCtxMap = options.overrides.sharedCtxMap;
        }
        else {
            sharedCtxMap = new Map();
            unwireSharedGateway = wireGatewayContexts(sharedGateway, sharedCtxMap);
        }
        sharedBrowserSlot =
            options.overrides?.sharedBrowserSlot ?? (await createSharedBrowserRuntime(createBrowserFn));
    }
    let cursor = 0;
    let stopDispatching = false;
    const runAttempt = async (bundled, specName, expectFail) => {
        const started = Date.now();
        const diagnosticsRef = {};
        const capture = createSpecCapture(specName, artifactsDir);
        const window = createSpecEventWindow(specName);
        const specTimeout = options.specTimeouts?.[specName] ?? timeoutMs;
        let result;
        let perSpecSlot = null;
        let perSpecGateway = null;
        let perSpecUnwire = null;
        let activeSlot;
        let activeGatewayPort;
        let activeGatewayToken;
        let activeCtxMap;
        if (plan.reuseBrowser && sharedBrowserSlot && sharedCtxMap) {
            await ensureHealthyBrowser(sharedBrowserSlot, canRebuildBrowser, createBrowserFn);
            activeSlot = sharedBrowserSlot;
            activeGatewayPort = sharedGatewayPort;
            activeGatewayToken = sharedGatewayToken;
            activeCtxMap = sharedCtxMap;
        }
        else {
            const gw = options.overrides?.gateway
                ? {
                    gateway: options.overrides.gateway,
                    port: options.overrides.gatewayPort ?? 0,
                    token: options.overrides.gatewayToken,
                }
                : await createGatewayFn();
            perSpecGateway = options.overrides?.gateway ? null : gw.gateway;
            activeGatewayPort = gw.port;
            activeGatewayToken = gw.token;
            activeCtxMap = new Map();
            perSpecUnwire = wireGatewayContexts(gw.gateway, activeCtxMap);
            perSpecSlot = await createSharedBrowserRuntime(createBrowserFn);
            activeSlot = perSpecSlot;
        }
        try {
            await runSingleSpec({
                specName,
                bundled,
                baseUrl: options.baseUrl,
                slot: activeSlot,
                ctxMap: activeCtxMap,
                gatewayPort: activeGatewayPort,
                ...(activeGatewayToken ? { gatewayToken: activeGatewayToken } : {}),
                timeoutMs: specTimeout,
                kernelTestPolicy: resolveKernelTestPolicy(isDefaultKernelTestPolicy(launcherKernelTestPolicy)
                    ? undefined
                    : launcherKernelTestPolicy, bundled.kernelTestPolicy),
                viewport: options.viewport,
                isolatedContext: plan.multiInstance,
                driverCode,
                diagnosticsRef,
                capture,
                window,
                screenshotMode,
                ...(options.exportScreenshots ? { exportScreenshots: true } : {}),
                ...(options.visual && options.visual.mode !== 'none' ? { visual: options.visual } : {}),
                video,
                unattributed,
                ...(options.consoleBaseUrl ? { consoleBaseUrl: options.consoleBaseUrl } : {}),
                ...(options.captureDomSnapshots ? { captureDomSnapshots: true } : {}),
                ...(options.snapshotDensity ? { snapshotDensity: options.snapshotDensity } : {}),
                ...(options.frameStrategy ? { frameStrategy: options.frameStrategy } : {}),
                ...(expectFail ? {} : options.onShareEvidence ? { onShareEvidence: options.onShareEvidence } : {}),
                runId: run.runId,
                enableDebuggerKernel: options.enableDebuggerKernel !== false,
                ...(options.waitForKernelMs !== undefined ? { waitForKernelMs: options.waitForKernelMs } : {}),
            });
            result = {
                spec: specName,
                status: expectFail ? 'failed' : 'passed',
                durationMs: Date.now() - started,
                diagnostics: diagnosticsRef.current,
            };
            if (expectFail) {
                result.error = { message: 'spec passed but was marked expected-failure' };
            }
        }
        catch (err) {
            const crashed = isBrowserCrashError(err);
            if (crashed)
                activeSlot.crashed = true;
            const message = crashed
                ? toCrashMessage(err)
                : err instanceof Error
                    ? err.message
                    : String(err);
            const isTimeout = message.includes('spec-timeout');
            result = {
                spec: specName,
                status: isTimeout ? 'timeout' : expectFail && !crashed ? 'expected-failure' : 'failed',
                durationMs: Date.now() - started,
                error: { message, stack: err instanceof Error ? err.stack : undefined },
                diagnostics: diagnosticsRef.current,
            };
        }
        finally {
            if (perSpecSlot) {
                await disposeSharedBrowserRuntime(perSpecSlot, Boolean(options.overrides?.createBrowser || !options.overrides?.browser));
            }
            perSpecUnwire?.();
            if (perSpecGateway) {
                await perSpecGateway.close().catch(() => { });
            }
        }
        closeSpecWindow(result, window);
        result.kernelAttach = {
            attached: window.kernelAttach?.attached ?? false,
            gatewayConnected: window.kernelAttach?.gatewayConnected ?? false,
            dropped: window.dropped,
        };
        if (capture.artifacts.screenshot ||
            capture.artifacts.console ||
            capture.artifacts.network ||
            capture.artifacts.video ||
            capture.artifacts.session ||
            capture.artifacts.frames ||
            capture.artifacts.domSnapshots ||
            capture.artifacts.probe ||
            capture.artifacts.visualDiff) {
            result.artifacts = capture.artifacts;
        }
        return result;
    };
    try {
        await Promise.all(Array.from({ length: effectiveWorkers }, async () => {
            while (!stopDispatching && cursor < dispatchEntries.length) {
                const entry = dispatchEntries[cursor++];
                const specName = path.basename(entry.specPath);
                const expectFail = expected.has(specName.replace(/\.flux-spec\.ts$/, '')) || expected.has(specName);
                const bundleOutcome = preBundled.get(entry.specPath);
                let finalResult;
                if (!bundleOutcome || !bundleOutcome.ok) {
                    const err = bundleOutcome?.error ?? new Error(`missing bundle for ${specName}`);
                    const message = err instanceof Error ? err.message : String(err);
                    finalResult = {
                        spec: specName,
                        status: expectFail ? 'expected-failure' : 'failed',
                        durationMs: 0,
                        error: { message, stack: err instanceof Error ? err.stack : undefined },
                        kernelAttach: { attached: false, gatewayConnected: false, dropped: 0 },
                    };
                }
                else {
                    let attempt = 0;
                    let lastResult;
                    while (attempt <= plan.retries) {
                        attempt += 1;
                        lastResult = await runAttempt(bundleOutcome.bundled, specName, expectFail);
                        const retryable = !expectFail && (lastResult.status === 'failed' || lastResult.status === 'timeout');
                        if (!retryable || attempt > plan.retries)
                            break;
                    }
                    if (attempt > 1 || plan.retries > 0) {
                        lastResult.attempts = attempt;
                    }
                    finalResult = lastResult;
                }
                const slotIdx = outputSlotByOriginalIndex.get(entry.originalIndex);
                orderedResults[slotIdx] = finalResult;
                if (plan.failFast &&
                    (finalResult.status === 'failed' || finalResult.status === 'timeout')) {
                    stopDispatching = true;
                }
                options.onResult?.(finalResult);
            }
        }));
    }
    finally {
        unwireSharedGateway?.();
        if (sharedBrowserSlot && ownsSharedBrowserSlot) {
            await disposeSharedBrowserRuntime(sharedBrowserSlot, true);
        }
        if (sharedGateway && !options.overrides?.gateway) {
            await sharedGateway.close().catch(() => { });
        }
    }
    const results = orderedResults.filter((r) => r !== undefined);
    const failed = results.filter((r) => r.status === 'failed' || r.status === 'timeout').length;
    if (options.reportPath) {
        mkdirSync(path.dirname(options.reportPath), { recursive: true });
        writeFileSync(options.reportPath, JSON.stringify({ results, failed, total: results.length }, null, 2));
    }
    return {
        results,
        passed: results.length - failed,
        failed,
        exitCode: failed > 0 ? 1 : 0,
        runId: run.runId,
        runsDir: run.dir,
        ...(unattributed.length > 0 ? { unattributedExceptions: unattributed } : {}),
    };
}
