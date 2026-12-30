import { escapeAttr } from './escape-attr.js';
import { monotonicNow } from './helpers.js';
import { createExpect } from './expect.js';
import { createLocator } from './locator.js';
import { createWebExpect } from './expect-web.js';
import { createExpectBatch } from './expect-batch.js';
import { createTextLocator } from './text-locator.js';
import { createKeyboard, createMouse } from './input.js';
import { buildRoleSelector, createRoleLocator } from './roles.js';
export function requireKernel(api) {
    if (!api) {
        throw new Error('kernel-not-attached: page has no __NOP_DEBUGGER_API__; enable exposeAutomationApi or install the debugger kernel');
    }
    return api;
}
/** Read the active kernel test mode policy (defaults = exact current behavior). */
export function readKernelTestPolicy(win = {}) {
    const raw = win.__FLUX_TEST_KERNEL_POLICY__;
    return {
        animationPolicy: raw?.animationPolicy === 'finish-immediately' ? 'finish-immediately' : 'auto',
        timerPolicy: raw?.timerPolicy === 'guarded' ? 'guarded' : 'native',
    };
}
function createKernelTestModeView(win) {
    return {
        get policy() {
            return readKernelTestPolicy(win);
        },
        surfaceTrace() {
            return Array.isArray(win.__FLUX_SURFACE_TRACE__) ? [...win.__FLUX_SURFACE_TRACE__] : [];
        },
        timerTrace() {
            return Array.isArray(win.__FLUX_TIMER_TRACE__) ? [...win.__FLUX_TIMER_TRACE__] : [];
        },
        animationScrubs() {
            return Number(win.__fluxAnimFinish?.scrubbed?.count ?? 0);
        },
    };
}
function waitForViaApi(api, predicate, options) {
    const kernel = requireKernel(api);
    if (!kernel.waitFor) {
        return Promise.resolve({
            ok: false,
            attempts: 0,
            durationMs: 0,
            lastError: 'kernel waitFor not wired',
        });
    }
    return kernel.waitFor(predicate, options);
}
function requireRealInputBridge(feature) {
    const real = globalThis.__fluxTestRealInput;
    if (!real) {
        throw new Error(`${feature}: real-input bridge unavailable (gateway not connected)`);
    }
    return real;
}
export function buildFtGlobal(getApi) {
    const api = getApi();
    const resolveByTestId = (testId) => document.querySelector(`[data-testid="${escapeAttr(testId)}"]`);
    const ft = {
        async goto(url) {
            window.location.href = url;
        },
        async reload() {
            window.location.reload();
        },
        byCid(id) {
            const kernel = requireKernel(api);
            if (typeof id === 'number') {
                return kernel.inspectByCid?.(id);
            }
            const element = document.querySelector(`[data-cid="${escapeAttr(String(id))}"]`) ??
                resolveByTestId(String(id));
            if (!element)
                return undefined;
            return kernel.inspectByElement?.(element);
        },
        async evalNode(cid, expression) {
            const kernel = requireKernel(api);
            const evaluate = kernel.evaluateNodeExpression;
            if (!evaluate) {
                throw new Error('kernel-not-attached: evaluateNodeExpression not wired');
            }
            let numericCid;
            if (typeof cid === 'number') {
                numericCid = cid;
            }
            else {
                const inspect = ft.byCid(cid);
                if (!inspect || typeof inspect.cid !== 'number') {
                    throw new Error(`kernel-not-attached: no cid resolved for ${cid}`);
                }
                numericCid = inspect.cid;
            }
            const result = await evaluate({ cid: numericCid, expression });
            if (!result || result.ok === false) {
                throw new Error(result?.error ?? `expression evaluation failed: ${expression}`);
            }
            return result.value;
        },
        async dispatch(cid, action) {
            const kernel = requireKernel(api);
            const inspect = ft.byCid(cid);
            if (!inspect)
                throw new Error(`kernel-not-attached: no cid ${cid}`);
            return kernel.dispatch?.(action, { cid: inspect.cid });
        },
        async waitFor(predicate, options) {
            return waitForViaApi(api, predicate, options);
        },
        scope(path) {
            const kernel = requireKernel(api);
            const snapshot = kernel.getSnapshot();
            if (!snapshot)
                throw new Error('kernel-not-attached: no snapshot available');
            const segments = path.split('.');
            let current = snapshot;
            for (const segment of segments) {
                if (current &&
                    typeof current === 'object' &&
                    segment in current) {
                    current = current[segment];
                }
                else {
                    // Fall back to searching scope stores for the leading segment.
                    const scopes = snapshot.scopes ?? {};
                    current = scopes[segment];
                    if (current === undefined) {
                        throw new Error(`kernel-not-attached: scope path not found: ${path}`);
                    }
                }
            }
            return current;
        },
        snapshotAt(epoch) {
            const kernel = requireKernel(api);
            if (!kernel.getSnapshotAt)
                throw new Error('kernel-not-attached: snapshot collector not wired');
            return kernel.getSnapshotAt(epoch);
        },
        async evaluate(expression) {
            // 兼容层兜底 API：语义等价 page.evaluate 的存量迁移逃生口
            const compile = (body) => 
            // eslint-disable-next-line no-new-func -- 同上
            new Function(body);
            try {
                return compile(`return (${expression});`)();
            }
            catch (err) {
                if (!(err instanceof SyntaxError))
                    throw err;
                // statement form: wrap in an IIFE so multi-statement snippets work like page.evaluate fn bodies
                return compile(`return (() => {\n${expression}\n})();`)();
            }
        },
        async screenshot(options) {
            const kernel = requireKernel(api);
            if (!kernel.screenshot)
                throw new Error('kernel-not-attached: capture channel not wired');
            const result = await kernel.screenshot(options);
            const exportEnabled = globalThis
                .__FLUX_TEST_EXPORT_SCREENSHOTS__ === true;
            const tag = typeof options?.tag === 'string' ? options.tag : undefined;
            if (exportEnabled && tag !== undefined) {
                const captureId = result &&
                    typeof result === 'object' &&
                    'id' in result &&
                    typeof result.id === 'string'
                    ? result.id
                    : undefined;
                await requireRealInputBridge('screenshot')('bridge.saveScreenshot', {
                    tag,
                    ...(captureId ? { id: captureId } : {}),
                    ...(options?.fullPage === true ? { fullPage: true } : {}),
                });
            }
            return result;
        },
        async expectVisualSnapshot(tag, options) {
            const visual = globalThis.__FLUX_TEST_VISUAL__;
            const mode = visual?.mode;
            if (mode !== 'write' && mode !== 'compare') {
                const skipped = {
                    passed: true,
                    kind: 'expectVisualSnapshot',
                    actual: 'skipped',
                    expected: tag,
                    because: 'visual mode none — no capture IO',
                };
                notifyAssertSafe(skipped);
                return skipped;
            }
            const started = monotonicNow();
            let thrown;
            let result;
            try {
                result = (await requireRealInputBridge('expectVisualSnapshot')('bridge.visualExpect', {
                    tag,
                    ...(options?.fullPage === true ? { fullPage: true } : {}),
                    ...(options?.threshold !== undefined ? { threshold: options.threshold } : {}),
                    ...(options?.maxDiffRatio !== undefined ? { maxDiffRatio: options.maxDiffRatio } : {}),
                    ...(options?.ignoreRegions?.length ? { ignoreRegions: options.ignoreRegions } : {}),
                }));
            }
            catch (err) {
                thrown = err instanceof Error ? err : new Error(String(err), { cause: err });
            }
            const durationMs = monotonicNow() - started;
            if (thrown) {
                const message = thrown instanceof Error ? thrown.message : String(thrown);
                const failed = {
                    passed: false,
                    kind: 'expectVisualSnapshot',
                    actual: mode === 'write' ? 'write-failed' : `diffRatio>max (mode=compare)`,
                    expected: tag,
                    because: message,
                    durationMs,
                };
                notifyAssertSafe(failed);
                throw new Error(`expectVisualSnapshot(${tag}) failed: ${message}`);
            }
            const check = {
                passed: true,
                kind: 'expectVisualSnapshot',
                actual: mode === 'write'
                    ? `baseline written: ${String(result?.path ?? '')}`
                    : `diffRatio=${String(result?.diffRatio ?? '0')}`,
                expected: tag,
                durationMs,
            };
            notifyAssertSafe(check);
            return check;
        },
        expect: createExpect(getApi, notifyAssertSafe),
        expectWeb: createWebExpect(notifyAssertSafe),
        expectBatch: createExpectBatch((selector) => createLocator(() => document, selector, undefined, getApi), notifyAssertSafe),
        async test(name, fn) {
            notifyTestEventSafe({ phase: 'start', title: name });
            const started = monotonicNow();
            let thrown;
            try {
                await fn();
            }
            catch (err) {
                thrown = err;
            }
            notifyTestEventSafe({
                phase: 'end',
                title: name,
                status: thrown ? 'failed' : 'passed',
                durationMs: monotonicNow() - started,
                ...(thrown ? { error: toErrorShape(thrown) } : {}),
            });
            if (thrown)
                throw thrown;
        },
        locator(selector, options) {
            return createLocator(() => document, selector, options, getApi);
        },
        getByTestId(testId, options) {
            return createLocator(() => document, `[data-testid="${testId}"]`, options, getApi);
        },
        getByText(text, options) {
            return createTextLocator(() => document, text, options, getApi);
        },
        getByRole(role, options) {
            const selector = buildRoleSelector(role, options?.level);
            if (options?.name === undefined) {
                return createLocator(() => document, selector, {}, getApi);
            }
            return createRoleLocator(() => document, selector, options.name, {});
        },
        keyboard: createKeyboard(),
        mouse: createMouse(),
        async setViewportSize(width, height) {
            await requireRealInputBridge('viewport')('emulation.viewport', { width, height });
        },
        async addInitScript(source) {
            const real = requireRealInputBridge('addInitScript');
            // Adjudicated semantics (wave 12): specs run in-page, so a fresh
            // navigation destroys the spec code — Playwright's pre-boot guarantee is
            // not reachable. Register runner-side for future same-target navigations
            // AND evaluate now; batch-12 usages are window hooks consulted lazily at
            // request/interaction time, which post-boot injection satisfies.
            await real('bridge.addInitScript', { source });
            await this.evaluate(source);
        },
        async grantPermissions(permissions) {
            await requireRealInputBridge('grantPermissions')('bridge.grantPermissions', { permissions });
        },
        async waitForDownload(trigger) {
            const real = requireRealInputBridge('waitForDownload');
            await real('bridge.armDownload', {});
            if (trigger)
                await trigger();
            const result = await real('bridge.waitForDownload', {});
            return { suggestedFilename: String(result.suggestedFilename ?? '') };
        },
        async setInputFiles(selector, files) {
            const real = requireRealInputBridge('setInputFiles');
            const list = Array.isArray(files) ? files : [files];
            const payloads = list.map((file) => {
                if (typeof file === 'string')
                    return { path: file };
                const bytes = file.buffer instanceof Uint8Array
                    ? file.buffer
                    : Uint8Array.from(file.buffer);
                let binary = '';
                for (const byte of bytes)
                    binary += String.fromCharCode(byte);
                return { name: file.name, mimeType: file.mimeType ?? '', bufferBase64: btoa(binary) };
            });
            await real('bridge.setInputFiles', { selector, files: payloads });
        },
        async setTimezone(timezoneId) {
            await requireRealInputBridge('setTimezone')('bridge.setTimezoneOverride', { timezoneId });
        },
        touchscreen: {
            async tap(x, y) {
                await requireRealInputBridge('touchscreen.tap')('input.touch.tap', { x, y });
            },
            async drag(from, to, options) {
                await requireRealInputBridge('touchscreen.drag')('input.touch.drag', {
                    from,
                    to,
                    steps: options?.steps ?? 8,
                });
            },
        },
        axe: {
            async run(options) {
                const result = await requireRealInputBridge('axe.run')('bridge.axeRun', {
                    withTags: options?.withTags,
                    withRules: options?.withRules,
                });
                return {
                    violations: Array.isArray(result.violations)
                        ? result.violations
                        : [],
                    passes: Number(result.passes ?? 0),
                    incomplete: Number(result.incomplete ?? 0),
                    inapplicable: Number(result.inapplicable ?? 0),
                };
            },
        },
        clock: {
            async setFixedTime(time) {
                const real = requireRealInputBridge('clock.setFixedTime');
                const epochMs = typeof time === 'number'
                    ? time
                    : typeof time === 'string'
                        ? Date.parse(time)
                        : time.getTime();
                if (!Number.isFinite(epochMs))
                    throw new Error(`clock.setFixedTime: cannot resolve time ${String(time)}`);
                await real('bridge.clockSetFixedTime', { epochMs });
            },
            async restore() {
                await requireRealInputBridge('clock.restore')('bridge.clockRestore', {});
            },
        },
        testMode: createKernelTestModeView((typeof window !== 'undefined' ? window : globalThis)),
        errors() {
            const kernel = requireKernel(api);
            const latest = kernel.getLatestErrors?.() ?? [];
            return latest.map((event) => ({
                kind: String(event.kind ?? 'error'),
                message: String(event.message ?? event.summary ?? ''),
            }));
        },
        kernel: {
            attached: Boolean(api),
            controllerId: api?.controllerId,
            sessionId: api?.sessionId,
        },
    };
    return ft;
}
function notifyAssertSafe(result) {
    try {
        const notify = globalThis
            .__fluxTestNotifyAssert;
        notify?.(result);
    }
    catch {
        // assertion reporting must never break the spec itself
    }
}
function notifyTestEventSafe(payload) {
    try {
        const notify = globalThis
            .__fluxTestNotifyTestEvent;
        notify?.(payload);
    }
    catch {
        // case-frame reporting must never break the spec itself
    }
}
function toErrorShape(err) {
    if (err instanceof Error)
        return { message: err.message, stack: err.stack };
    return { message: String(err) };
}
