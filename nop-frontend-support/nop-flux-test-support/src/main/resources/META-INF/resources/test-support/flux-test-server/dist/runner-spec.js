import { createDomCapture } from './dom-capture.js';
import { buildRunnerKernelModeInjectionSource, isDefaultKernelTestPolicy, } from './kernel-policy.js';
import { createSpecContext, disposeSpecContext } from './spec-context.js';
import { finalizeSpecDiagnostics } from './spec-diagnostics.js';
import { specEvaluateExpression } from './spec-loader.js';
import { armSpecRecording, collectSpecShare } from './spec-replay.js';
import { wireSpecCapture, } from './artifacts.js';
export async function runSingleSpec(options) {
    const { slot, ctxMap, gatewayPort, timeoutMs, baseUrl } = options;
    const kernelFlagInitScript = options.enableDebuggerKernel === false ? undefined : 'window.__FLUX_DEVTOOLS__ = true;';
    const newPageArg = {
        ...(options.viewport ? { viewport: options.viewport } : {}),
        ...(options.isolatedContext ? { isolatedContext: true } : {}),
        ...(kernelFlagInitScript ? { initScripts: [kernelFlagInitScript] } : {}),
    };
    const page = await slot.browser.newPage(baseUrl, newPageArg);
    const ctx = createSpecContext({
        specName: options.specName,
        page,
        capture: options.capture,
        bridgeState: slot.bridgeState,
        window: options.window,
        exportScreenshots: options.exportScreenshots === true,
        ...(options.visual ? { visual: options.visual } : {}),
    });
    ctxMap.set(page.targetId, ctx);
    slot.bridgeState.downloadRouter.registerPage(page);
    void slot.bridgeState.downloadRouter.syncFrames(page);
    let abortedByCrash = false;
    let rejectAbort;
    const abortPromise = new Promise((_, reject) => {
        rejectAbort = reject;
    });
    abortPromise.catch(() => { });
    slot.abortHandlers.set(page.targetId, (reason) => {
        abortedByCrash = true;
        rejectAbort(new Error(reason));
    });
    const cdp = slot.cdp;
    const disposeCapture = cdp
        ? wireSpecCapture(cdp, page.sessionId, options.capture, {
            screenshot: options.screenshotMode,
            video: options.video,
            unattributed: options.unattributed,
            targetId: page.targetId,
            spec: options.specName,
            onScreencastFrame: () => ctx.wt9Ref.current?.onScreencastFrame(),
        })
        : null;
    const wt9 = cdp &&
        (options.captureDomSnapshots ||
            options.frameStrategy === 'mutation' ||
            options.frameStrategy === 'every-event')
        ? createDomCapture(cdp, page.sessionId, options.capture, {
            density: options.snapshotDensity ?? 'sampled',
            strategy: options.frameStrategy ?? 'off',
        })
        : null;
    if (wt9) {
        ctx.wt9Ref.current = wt9;
        try {
            await page.evaluate('window.__FLUX_TEST_CAPTURE_MUTATIONS__ = true; true');
            await cdp.send('Page.addScriptToEvaluateOnNewDocument', { source: 'window.__FLUX_TEST_CAPTURE_MUTATIONS__ = true;' }, page.sessionId);
        }
        catch {
            // arming is best-effort
        }
    }
    let succeeded = false;
    let armed = false;
    let specTimer;
    const visualGlobals = options.visual && options.visual.mode !== 'none'
        ? ` window.__FLUX_TEST_VISUAL__ = ${JSON.stringify({
            mode: options.visual.mode,
            threshold: options.visual.threshold,
        })};`
        : '';
    try {
        // Kernel test mode injection (plan kernel-deterministic-test-mode):
        // registered via the init-script channel so future navigations re-arm
        // before page scripts, and evaluated immediately for the already-loaded
        // page (clock-shim precedent). Mode-off runs take zero branches here.
        const kernelPolicy = options.kernelTestPolicy;
        if (kernelPolicy && !isDefaultKernelTestPolicy(kernelPolicy)) {
            const kernelModeSource = buildRunnerKernelModeInjectionSource(kernelPolicy);
            try {
                await cdp?.send('Page.addScriptToEvaluateOnNewDocument', { source: kernelModeSource }, page.sessionId);
            }
            catch {
                // init-script registration is best-effort (same page already covered below)
            }
            await Promise.race([
                page.evaluate(kernelModeSource),
                abortPromise,
            ]);
        }
        await Promise.race([
            page.evaluate(`window.__FLUX_TEST_GATEWAY_PORT__ = ${gatewayPort}; window.__FLUX_TEST_TARGET_ID__ = ${JSON.stringify(page.targetId)};${options.gatewayToken
                ? ` window.__FLUX_TEST_GATEWAY_TOKEN__ = ${JSON.stringify(options.gatewayToken)};`
                : ''} window.__FLUX_TEST_EXPORT_SCREENSHOTS__ = ${options.exportScreenshots === true ? 'true' : 'false'};${visualGlobals} true`),
            abortPromise,
        ]);
        if (options.driverCode) {
            await Promise.race([
                page.evaluate(`(async function () {\n${options.driverCode}\n;await flux_test_driver.installFt({ gateway: true, waitForKernelMs: ${options.waitForKernelMs ?? 15_000} });\n})()`, 30_000),
                abortPromise,
            ]);
        }
        try {
            armed =
                (await Promise.race([page.evaluate(armSpecRecording(), 2_000), abortPromise])) === true;
        }
        catch {
            armed = false;
        }
        options.capture.open = true;
        const specPromise = page.evaluate(specEvaluateExpression(options.bundled), timeoutMs + 5_000);
        specPromise.catch(() => { });
        const timeout = new Promise((_, reject) => {
            specTimer = setTimeout(() => reject(new Error(`spec-timeout: exceeded ${timeoutMs}ms`)), timeoutMs);
        });
        await Promise.race([specPromise, timeout, abortPromise]);
        succeeded = true;
    }
    finally {
        if (specTimer)
            clearTimeout(specTimer);
        slot.abortHandlers.delete(page.targetId);
        options.capture.open = false;
        console.error(`[R34GUARD] abortedByCrash=${abortedByCrash} slotCrashed=${slot.crashed} succeeded=${succeeded} armed=${armed}`);
        if (!abortedByCrash && !slot.crashed) {
            await finalizeSpecDiagnostics({
                ctx,
                wt9,
                succeeded,
                armed,
                screenshotMode: options.screenshotMode,
                video: options.video,
                diagnosticsRef: options.diagnosticsRef,
                consoleBaseUrl: options.consoleBaseUrl,
                runId: options.runId,
                frameStrategy: options.frameStrategy,
            });
            // R3.4（nop-entropy plan 2723）：per-request trace 关联条目回写（spec 侧 __fluxTraceEvidence）
            try {
                let rawEvidence = null;
                try {
                    rawEvidence = await page.evaluate('window.__fluxTraceEvidence ? JSON.stringify(window.__fluxTraceEvidence) : "[]"', 2_000);
                }
                catch {
                    rawEvidence = null;
                }
                if (typeof rawEvidence !== 'string')
                    rawEvidence = '[]';
                const evidenceEntries = JSON.parse(rawEvidence);
                const businessEntries = evidenceEntries.filter((e) => e && e.interactionKind !== 'infra');
                const evidence = {
                    entries: evidenceEntries,
                    recordingSessionId: null,
                    bundleRef: null,
                };
                if (evidenceEntries.length === 0)
                    evidence.unavailableReason = 'no-trace-evidence-collected';
                if (!succeeded) {
                    if (businessEntries.length > 0) {
                        evidence.failureRequest = businessEntries[businessEntries.length - 1];
                    }
                    else {
                        evidence.failureRequest = null;
                        if (!evidence.unavailableReason)
                            evidence.unavailableReason = 'no-request-correlation';
                    }
                }
                options.diagnosticsRef.current = {
                    ...(options.diagnosticsRef.current ?? {}),
                    traceEvidence: evidence,
                };
                console.error(`[R34DBG] merged traceEvidence entries=${evidenceEntries.length}\n`);
            }
            catch (r34err) {
                console.error(`[R34DBG] merge failed: ${r34err instanceof Error ? r34err.message : String(r34err)}\n`);
                // R3.4：证据采集失败不阻塞 run
            }
            if (!succeeded && options.onShareEvidence) {
                const serialized = await collectSpecShare(page);
                if (serialized)
                    options.onShareEvidence(serialized);
            }
        }
        disposeCapture?.();
        disposeSpecContext(ctx, ctxMap);
        slot.closingTargets.add(page.targetId);
        try {
            if (!abortedByCrash && !slot.crashed) {
                await page.close().catch(() => { });
            }
        }
        finally {
            slot.closingTargets.delete(page.targetId);
        }
    }
}
