import { rmSync } from 'node:fs';
import { createBridgeState, disposeBridgeState, handleBridgeRequest, } from './bridges.js';
import { isFluxTestError } from './errors.js';
import { CONSOLE_PEER_ID } from './gateway.js';
import { handleProbeRequest } from './probe.js';
import { buildCommandTree, toAssertionRecord, withCommandStatuses, } from './spec-window.js';
export function createSpecEventWindow(specName) {
    return {
        specTitle: specName.replace(/\.flux-spec\.ts$/, ''),
        usedFtTest: false,
        open: null,
        tests: [],
        pendingAssertions: [],
        commandEntries: [],
        maxSeq: 0,
        kernelAttach: null,
        dropped: 0,
        closed: false,
    };
}
export function createSpecContext(options) {
    const window = options.window ?? createSpecEventWindow(options.specName);
    const collectProbeSeeds = () => {
        const cids = [];
        const paths = [];
        const scan = (assertions) => {
            for (const assertion of (assertions ?? [])) {
                if (!assertion || assertion.passed !== false)
                    continue;
                const semantic = assertion.semantic;
                if (typeof semantic?.cid === 'number' || typeof semantic?.cid === 'string') {
                    const cid = Number(semantic.cid);
                    if (Number.isFinite(cid) && !cids.includes(cid))
                        cids.push(cid);
                }
                if (typeof semantic?.scopePath === 'string' &&
                    semantic.scopePath &&
                    !paths.includes(semantic.scopePath)) {
                    paths.push(semantic.scopePath);
                }
            }
        };
        scan(window.open?.assertions ?? []);
        scan(window.pendingAssertions);
        for (const test of window.tests)
            scan(test.assertions);
        return { cids, paths };
    };
    const getKernelEventCounts = () => ({
        emitted: window.commandEntries.length,
        dropped: window.dropped,
    });
    const exportScreenshots = options.exportScreenshots === true;
    const visual = options.visual && options.visual.mode !== 'none' ? options.visual : undefined;
    const registerVisualArtifact = (name) => {
        const list = options.capture.artifacts.visualDiff ?? (options.capture.artifacts.visualDiff = []);
        if (!list.includes(name))
            list.push(name);
    };
    return {
        targetId: options.page.targetId,
        specName: options.specName,
        page: options.page,
        window,
        capture: options.capture,
        bridgeState: options.bridgeState,
        exportScreenshots,
        bridgeContext: {
            axeInjected: false,
            specName: options.specName,
            captureDir: options.capture.dir,
            exportScreenshots,
            ...(visual ? { visual } : {}),
            registerVisualArtifact,
        },
        wt9Ref: {},
        lastMouse: null,
        createdAt: Date.now(),
        disposed: false,
        collectProbeSeeds,
        getKernelEventCounts,
    };
}
function routeGatewayEvent(ctxMap, event) {
    const ctx = ctxMap.get(event.targetId);
    if (!ctx || ctx.disposed || ctx.window.closed)
        return;
    const { window } = ctx;
    if (event.name === 'assert.result') {
        const record = toAssertionRecord(event.payload);
        if (!record)
            return;
        if (window.open) {
            if (window.open.lastCommandSeq !== undefined)
                record.commandSeq = window.open.lastCommandSeq;
            window.open.assertions.push(record);
        }
        else {
            window.pendingAssertions.push(record);
        }
        return;
    }
    if (event.name === 'test.result') {
        const frame = event.payload;
        if (frame?.phase === 'attach') {
            window.kernelAttach = {
                attached: frame.attached === true,
                gatewayConnected: frame.gatewayConnected === true,
            };
            return;
        }
        if (frame?.phase === 'start' && typeof frame.title === 'string') {
            window.usedFtTest = true;
            window.open = {
                title: frame.title,
                startedAt: Date.now(),
                seqStart: window.maxSeq,
                assertions: [],
            };
            return;
        }
        if (frame?.phase === 'end' && window.open && typeof frame.title === 'string') {
            const open = window.open;
            window.tests.push(withCommandStatuses({
                title: open.title,
                status: frame.status === 'failed' ? 'failed' : 'passed',
                durationMs: typeof frame.durationMs === 'number'
                    ? frame.durationMs
                    : Math.max(0, Date.now() - open.startedAt),
                ...(frame.error && typeof frame.error.message === 'string'
                    ? {
                        error: {
                            message: frame.error.message,
                            ...(typeof frame.error.stack === 'string' ? { stack: frame.error.stack } : {}),
                        },
                    }
                    : {}),
                assertions: open.assertions,
                commands: buildCommandTree(window.commandEntries.filter((entry) => entry.seq > open.seqStart)),
            }));
            window.open = null;
        }
        return;
    }
    if (event.name === 'log.emit') {
        const payload = event.payload;
        if (typeof payload?.dropped === 'number' && payload.dropped > 0)
            window.dropped += payload.dropped;
        for (const entry of payload?.entries ?? []) {
            if (typeof entry.seq !== 'number' || typeof entry.kind !== 'string')
                continue;
            window.commandEntries.push({
                seq: entry.seq,
                kind: entry.kind,
                summary: String(entry.summary ?? ''),
                ...(typeof entry.parentId === 'number' ? { parentId: entry.parentId } : {}),
                ...(typeof entry.durationMs === 'number' ? { durationMs: entry.durationMs } : {}),
                ...(typeof entry.nodeId === 'string' ? { nodeId: entry.nodeId } : {}),
                ...(typeof entry.actionType === 'string' ? { actionType: entry.actionType } : {}),
                ...(typeof entry.rendererType === 'string' ? { rendererType: entry.rendererType } : {}),
                ...(typeof entry.path === 'string' ? { path: entry.path } : {}),
                ...(typeof entry.detail === 'string' && entry.detail.length > 0
                    ? { detail: entry.detail }
                    : {}),
                ...(typeof entry.result === 'string' && entry.result.length > 0
                    ? { result: entry.result }
                    : {}),
                ...(entry.resultTruncated === true ? { resultTruncated: true } : {}),
            });
            window.maxSeq = Math.max(window.maxSeq, entry.seq);
            if (window.open && entry.seq > window.open.seqStart)
                window.open.lastCommandSeq = entry.seq;
            ctx.wt9Ref.current?.onKernelAnchor(entry.seq);
        }
        return;
    }
    if (event.name === 'dom.mutated') {
        const at = event.payload?.at;
        ctx.wt9Ref.current?.onMutationNotify(typeof at === 'number' ? at : Date.now());
    }
}
function resolveProbeContext(ctxMap, params, targetId) {
    const explicitTarget = typeof params.targetId === 'string' && params.targetId.length > 0 ? params.targetId : undefined;
    if (explicitTarget) {
        const found = ctxMap.get(explicitTarget);
        if (!found || found.disposed) {
            throw new Error(`probe channel: no active page for target ${explicitTarget}`);
        }
        return { ctx: found, ambiguous: false };
    }
    if (targetId && targetId !== CONSOLE_PEER_ID) {
        const direct = ctxMap.get(targetId);
        if (direct && !direct.disposed) {
            return { ctx: direct, ambiguous: false };
        }
    }
    const active = [...ctxMap.values()].filter((c) => !c.disposed);
    if (active.length === 0) {
        throw new Error('probe channel: no active page');
    }
    if (active.length === 1) {
        return { ctx: active[0], ambiguous: false };
    }
    // Multiple active contexts without explicit params.targetId → most recent active + ambiguous flag (§3).
    return { ctx: active[active.length - 1], ambiguous: true };
}
async function routeGatewayRequest(ctxMap, method, params, targetId) {
    if (method.startsWith('probe.')) {
        const { ctx, ambiguous } = resolveProbeContext(ctxMap, params, targetId);
        const answer = await handleProbeRequest({ getPage: () => ctx.page }, method, params);
        return ambiguous ? { ...answer, ambiguous: true } : answer;
    }
    const ctx = ctxMap.get(targetId);
    if (!ctx || ctx.disposed) {
        throw new Error(`input channel: no active page for target ${targetId}`);
    }
    if (method.startsWith('bridge.')) {
        return handleBridgeRequest(ctx.bridgeState, ctx.page, method, params, ctx.bridgeContext);
    }
    if (method === 'input.move' || method === 'input.hover' || method === 'input.click') {
        const x = Number(params.x);
        const y = Number(params.y);
        ctx.lastMouse = { x, y };
        if (method === 'input.click') {
            const clickButton = params.button === 'right' ? 'right' : 'left';
            await ctx.page.mouseClick(x, y, clickButton);
        }
        else {
            await ctx.page.mouseMove(x, y);
        }
        return { ok: true };
    }
    if (method === 'input.mousedown' || method === 'input.mouseup') {
        const x = Number(params.x ?? ctx.lastMouse?.x ?? 0);
        const y = Number(params.y ?? ctx.lastMouse?.y ?? 0);
        if (method === 'input.mousedown')
            await ctx.page.mouseDown(x, y);
        else
            await ctx.page.mouseUp(x, y);
        return { ok: true };
    }
    if (method === 'input.wheel') {
        await ctx.page.mouseWheel(Number(params.x ?? 0), Number(params.y ?? 0), Number(params.deltaX ?? 0), Number(params.deltaY ?? 0));
        return { ok: true };
    }
    if (method === 'input.key') {
        await ctx.page.keyPress(String(params.key ?? ''), Number(params.modifiers ?? 0));
        return { ok: true };
    }
    if (method === 'input.touch.tap') {
        await ctx.page.enableTouch();
        const x = Number(params.x);
        const y = Number(params.y);
        await ctx.page.touchStart(x, y);
        await ctx.page.touchEnd();
        return { ok: true };
    }
    if (method === 'input.touch.drag') {
        await ctx.page.enableTouch();
        const from = (params.from ?? {});
        const to = (params.to ?? {});
        const x0 = Number(from.x);
        const y0 = Number(from.y);
        const x1 = Number(to.x);
        const y1 = Number(to.y);
        const steps = Math.max(1, Number(params.steps ?? 8));
        await ctx.page.touchStart(x0, y0);
        for (let i = 1; i <= steps; i += 1) {
            await ctx.page.touchMove(x0 + ((x1 - x0) * i) / steps, y0 + ((y1 - y0) * i) / steps);
        }
        await ctx.page.touchEnd();
        return { ok: true };
    }
    if (method === 'emulation.viewport') {
        await ctx.page.setViewport(Number(params.width), Number(params.height));
        return { ok: true };
    }
    throw new Error(`input channel: unknown method ${method}`);
}
export function disposeSpecContext(ctx, ctxMap) {
    ctx.disposed = true;
    ctx.window.closed = true;
    ctx.capture.open = false;
    ctx.wt9Ref.current = undefined;
    ctx.bridgeState.downloadRouter.disposeTarget(ctx.targetId);
    ctx.bridgeContext.downloadDir = undefined;
    for (const dir of ctx.bridgeContext.uploadBatchDirs?.splice(0) ?? []) {
        try {
            rmSync(dir, { recursive: true, force: true });
        }
        catch {
            // best-effort temp dir cleanup
        }
    }
    ctxMap?.delete(ctx.targetId);
}
/** Attach all four gateway page-event taps + request router for a ctxMap. */
export function wireGatewayContexts(gateway, ctxMap) {
    const offAssert = gateway.on('assert.result', (arg) => routeGatewayEvent(ctxMap, {
        name: 'assert.result',
        targetId: arg.targetId,
        payload: arg.payload,
    }));
    const offTest = gateway.on('test.result', (arg) => routeGatewayEvent(ctxMap, {
        name: 'test.result',
        targetId: arg.targetId,
        payload: arg.payload,
    }));
    const offLog = gateway.on('log.emit', (arg) => routeGatewayEvent(ctxMap, { name: 'log.emit', targetId: arg.targetId, payload: arg.payload }));
    const offMutated = gateway.on('dom.mutated', (arg) => routeGatewayEvent(ctxMap, {
        name: 'dom.mutated',
        targetId: arg.targetId,
        payload: arg.payload,
    }));
    gateway.onRequest((method, params, targetId) => routeGatewayRequest(ctxMap, method, params, targetId));
    return () => {
        offAssert();
        offTest();
        offLog();
        offMutated();
    };
}
export function isBrowserCrashError(err) {
    if (isFluxTestError(err) && err.code === 'cdp-closed')
        return true;
    const msg = err instanceof Error ? err.message : String(err);
    return /browser-crashed|cdp-closed|Target closed|Session closed|WebSocket is not open|Connection closed/i.test(msg);
}
export function toCrashMessage(err) {
    const msg = err instanceof Error ? err.message : String(err);
    return msg.includes('browser-crashed') ? msg : `browser-crashed: ${msg}`;
}
function isRealCdpClient(client) {
    const c = client;
    return typeof c?.send === 'function' && typeof c?.on === 'function';
}
function attachCrashListeners(slot) {
    const cdp = slot.cdp;
    if (!cdp)
        return;
    if (typeof cdp.onClose === 'function') {
        slot.offClose = cdp.onClose(() => {
            if (slot.shuttingDown)
                return;
            slot.crashed = true;
            for (const [, abort] of [...slot.abortHandlers]) {
                abort('browser-crashed: CDP connection disconnected');
            }
            slot.abortHandlers.clear();
        });
    }
    if (typeof cdp.on === 'function') {
        slot.offDetached = cdp.on('Target.detachedFromTarget', (event) => {
            if (slot.shuttingDown)
                return;
            const targetId = String(event.params.targetId ?? '');
            if (targetId && slot.closingTargets.has(targetId))
                return;
            if (targetId && slot.abortHandlers.has(targetId)) {
                slot.crashed = true;
                const abort = slot.abortHandlers.get(targetId);
                slot.abortHandlers.delete(targetId);
                abort(`browser-crashed: Target.detachedFromTarget (${targetId})`);
            }
            else if (slot.abortHandlers.size > 0) {
                slot.crashed = true;
                for (const [, abort] of [...slot.abortHandlers]) {
                    abort('browser-crashed: Target.detachedFromTarget storm');
                }
                slot.abortHandlers.clear();
            }
        });
    }
}
export async function createSharedBrowserRuntime(createBrowser) {
    const browser = await createBrowser();
    const bridgeState = await createBridgeState(browser.client);
    const cdp = isRealCdpClient(browser.client) ? browser.client : undefined;
    const slot = {
        browser,
        bridgeState,
        cdp,
        crashed: false,
        shuttingDown: false,
        rebuilding: null,
        closingTargets: new Set(),
        abortHandlers: new Map(),
    };
    attachCrashListeners(slot);
    return slot;
}
export async function disposeSharedBrowserRuntime(slot, closeBrowser) {
    slot.shuttingDown = true;
    slot.offClose?.();
    slot.offDetached?.();
    slot.abortHandlers.clear();
    disposeBridgeState(slot.bridgeState);
    if (closeBrowser) {
        await slot.browser.close().catch(() => { });
    }
}
export async function ensureHealthyBrowser(slot, canRebuild, createBrowser) {
    if (!slot.crashed || !canRebuild)
        return;
    if (!slot.rebuilding) {
        slot.rebuilding = (async () => {
            slot.offClose?.();
            slot.offDetached?.();
            disposeBridgeState(slot.bridgeState);
            await slot.browser.close().catch(() => { });
            const browser = await createBrowser();
            const bridgeState = await createBridgeState(browser.client);
            slot.browser = browser;
            slot.bridgeState = bridgeState;
            slot.cdp = isRealCdpClient(browser.client) ? browser.client : undefined;
            slot.crashed = false;
            slot.closingTargets.clear();
            attachCrashListeners(slot);
        })().finally(() => {
            slot.rebuilding = null;
        });
    }
    await slot.rebuilding;
}
