import { spawn } from 'node:child_process';
import { existsSync } from 'node:fs';
import http from 'node:http';
import { CdpClient } from './cdp-client.js';
import { buildClipboardShimSource } from './clipboard-shim.js';
import { FluxTestError } from './errors.js';
import { createManagedProfile, registerSyncProfileCleanup, sweepOrphanProfiles, writeProfileChromePid, } from './profile-manager.js';
const CANDIDATE_PATHS = [
    '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome',
    '/Applications/Chromium.app/Contents/MacOS/Chromium',
    '/usr/bin/google-chrome',
    '/usr/bin/chromium-browser',
    '/usr/bin/chromium',
];
export function discoverBrowserExecutable(explicit) {
    const candidates = explicit
        ? [explicit]
        : [...(process.env.CHROME_PATH ? [process.env.CHROME_PATH] : []), ...CANDIDATE_PATHS];
    for (const path of candidates) {
        if (existsSync(path))
            return path;
    }
    throw new FluxTestError('browser-not-found', 'no Chrome/Chromium executable found', {
        hint: 'set CHROME_PATH or pass --browser <path>',
        candidates,
    });
}
function httpReachable(url, timeoutMs) {
    return new Promise((resolve, reject) => {
        const req = http.get(url, (res) => {
            res.resume();
            if ((res.statusCode ?? 500) < 500) {
                resolve();
            }
            else {
                reject(new Error(`HTTP ${res.statusCode}`));
            }
        });
        req.on('error', reject);
        req.setTimeout(timeoutMs, () => {
            req.destroy(new Error(`HTTP ${url} timed out`));
        });
    });
}
export function createBrowserHandle(client, wsEndpoint, kill, options = {}) {
    return buildHandle(client, wsEndpoint, kill, options);
}
export async function launchBrowser(options = {}) {
    const executablePath = discoverBrowserExecutable(options.executablePath);
    // Best-effort pre-launch orphan sweep under <tmpdir>/flux-test-profiles/.
    sweepOrphanProfiles({ baseTmpDir: options.profileBaseTmpDir });
    const profile = createManagedProfile({ baseTmpDir: options.profileBaseTmpDir });
    const args = [
        options.headless === false ? '' : '--headless=new',
        '--remote-debugging-port=0',
        '--no-first-run',
        '--no-default-browser-check',
        '--disable-background-networking',
        '--disable-background-timer-throttling',
        '--disable-backgrounding-occluded-windows',
        '--disable-renderer-backgrounding',
        '--user-data-dir=' + profile.dir,
        ...(options.additionalArgs ?? []),
    ].filter(Boolean);
    let child;
    try {
        child = spawn(executablePath, args, { stdio: ['ignore', 'ignore', 'pipe'] });
    }
    catch (err) {
        profile.cleanup();
        throw new FluxTestError('cdp-launch-failed', String(err), { executablePath });
    }
    if (typeof child.pid === 'number') {
        writeProfileChromePid(profile.dir, child.pid);
    }
    let wsEndpoint;
    let client;
    try {
        wsEndpoint = await new Promise((resolve, reject) => {
            let stderr = '';
            const cleanupListeners = () => {
                clearTimeout(timer);
                child.stderr?.off('data', onStderr);
                child.off('exit', onExit);
                child.off('error', onError);
            };
            const timer = setTimeout(() => {
                cleanupListeners();
                child.kill('SIGKILL');
                reject(new FluxTestError('cdp-launch-failed', 'browser did not print DevTools ws endpoint in 10s', { executablePath, stderr: stderr.slice(-500) }));
            }, 10_000);
            const onStderr = (chunk) => {
                stderr += chunk.toString();
                const match = /DevTools listening on (ws:\/\/\S+)/.exec(stderr);
                if (match) {
                    cleanupListeners();
                    resolve(match[1]);
                }
            };
            const onExit = (code) => {
                cleanupListeners();
                reject(new FluxTestError('cdp-launch-failed', `browser exited with code ${code}`, { executablePath, stderr: stderr.slice(-500) }));
            };
            const onError = (err) => {
                cleanupListeners();
                reject(new FluxTestError('cdp-launch-failed', String(err), { executablePath, stderr: stderr.slice(-500) }));
            };
            child.stderr?.on('data', onStderr);
            child.on('exit', onExit);
            child.on('error', onError);
        });
        client = await CdpClient.connect(wsEndpoint, options.connectTimeoutMs ?? 5_000);
    }
    catch (err) {
        await killChild(child);
        profile.cleanup();
        throw err;
    }
    const unregisterSyncCleanup = registerSyncProfileCleanup(() => child.pid, () => profile.cleanup());
    const handle = buildHandle(client, wsEndpoint, async () => {
        unregisterSyncCleanup();
        await killChild(child);
        profile.cleanup();
    }, options);
    handle.pid = child.pid;
    return handle;
}
function killChild(child) {
    if (child.exitCode !== null || child.signalCode !== null || child.pid === undefined) {
        return Promise.resolve();
    }
    child.kill('SIGTERM');
    return new Promise((resolve) => {
        const timer = setTimeout(() => {
            if (child.exitCode === null && child.signalCode === null)
                child.kill('SIGKILL');
            resolve();
        }, 2_000);
        child.once('exit', () => {
            clearTimeout(timer);
            resolve();
        });
    });
}
function buildHandle(client, wsEndpoint, kill, options) {
    let closed = false;
    const handle = {
        wsEndpoint,
        client,
        async newPage(url, viewportOrOptions) {
            const isViewport = (v) => Boolean(v && typeof v === 'object' && 'width' in v && 'height' in v);
            const viewport = isViewport(viewportOrOptions)
                ? viewportOrOptions
                : viewportOrOptions?.viewport;
            const isolatedContext = isViewport(viewportOrOptions)
                ? false
                : Boolean(viewportOrOptions?.isolatedContext);
            let browserContextId;
            if (isolatedContext) {
                const created = await client.send('Target.createBrowserContext', { disposeOnDetach: true });
                if (typeof created.browserContextId === 'string' && created.browserContextId.length > 0) {
                    browserContextId = created.browserContextId;
                }
            }
            const { targetId } = await client.send('Target.createTarget', {
                url: 'about:blank',
                ...(browserContextId ? { browserContextId, newWindow: true } : {}),
            });
            const sessionId = String((await client.send('Target.attachToTarget', { targetId, flatten: true })).sessionId);
            const sessionSend = (method, params = {}, timeoutMs) => client.send(method, params, sessionId, timeoutMs);
            if (isolatedContext) {
                // Keep concurrent isolated tabs visible and focused (unthrottled rAF,
                // ResizeObserver, keyboard Escape, CodeMirror focus, and clipboard).
                await sessionSend('Emulation.setFocusEmulationEnabled', { enabled: true }).catch(() => { });
            }
            const evaluate = async (expression, timeoutMs) => {
                const result = await sessionSend('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true }, timeoutMs);
                if (result.exceptionDetails) {
                    const details = result.exceptionDetails;
                    const message = details.exception?.description ??
                        details.exception?.value ??
                        details.text ??
                        'unknown evaluate error';
                    throw new FluxTestError('cdp-request-failed', `page evaluate threw: ${message}`, {
                        exceptionDetails: result.exceptionDetails,
                    });
                }
                return result.result?.value;
            };
            // Isolated incognito BrowserContexts start with clean storage/cookies/IDB
            // natively, and receive a page-local virtualized clipboard shim to prevent
            // OS clipboard races across concurrent tabs (§5.2 ⑦). Only the shared
            // default context (--no-multi-instance) needs the storage-clear script.
            if (isolatedContext) {
                await sessionSend('Page.addScriptToEvaluateOnNewDocument', {
                    source: buildClipboardShimSource(),
                });
            }
            else {
                await sessionSend('Page.addScriptToEvaluateOnNewDocument', {
                    source: 'try { localStorage.clear(); sessionStorage.clear(); } catch {}',
                });
            }
            for (const source of viewportOrOptions && !isViewport(viewportOrOptions)
                ? viewportOrOptions.initScripts ?? []
                : []) {
                await sessionSend('Page.addScriptToEvaluateOnNewDocument', { source });
            }
            const navigate = async (target) => {
                const loaded = new Promise((resolve, reject) => {
                    const timer = setTimeout(() => {
                        off();
                        reject(new FluxTestError('page-load-timeout', `page load timed out after ${options.pageLoadTimeoutMs ?? 30_000}ms`, { url: target }));
                    }, options.pageLoadTimeoutMs ?? 30_000);
                    const off = client.on('Page.loadEventFired', (event) => {
                        if (event.sessionId !== sessionId)
                            return;
                        clearTimeout(timer);
                        off();
                        resolve();
                    });
                });
                await sessionSend('Page.enable');
                await sessionSend('Page.navigate', { url: target });
                await loaded;
            };
            // Left-button press state for CDP mouse drags (see mouseMove below).
            let mouseButtons = 0;
            // Touch context armed lazily on the first touch request (see enableTouch).
            let touchEnabled = false;
            const page = {
                targetId: String(targetId),
                sessionId: sessionId,
                ...(browserContextId ? { browserContextId } : {}),
                evaluate,
                navigate,
                screenshot: async (options) => {
                    const { data } = await sessionSend('Page.captureScreenshot', { format: 'png', ...(options?.fullPage ? { captureBeyondViewport: true } : {}) }, options?.timeoutMs);
                    return Buffer.from(String(data), 'base64');
                },
                setViewport: async (width, height) => {
                    await sessionSend('Emulation.setDeviceMetricsOverride', {
                        width,
                        height,
                        deviceScaleFactor: 1,
                        mobile: false,
                    });
                    // The emulation override resizes the DOM viewport but not the
                    // physical window; trusted Input.dispatchMouseEvent coordinates
                    // beyond the physical window bounds are hit-tested against the
                    // root document (silently missing the real element). Grow the
                    // window to match so coordinate input stays exact. Best-effort:
                    // a refused resize must not fail the viewport switch.
                    try {
                        const { windowId } = (await sessionSend('Browser.getWindowForTarget', {
                            targetId: String(targetId),
                        }));
                        await sessionSend('Browser.setWindowBounds', {
                            windowId,
                            bounds: { width, height, windowState: 'normal' },
                        });
                    }
                    catch {
                        void 0;
                    }
                },
                mouseMove: async (x, y) => {
                    // Drag support: while a button is held, moves MUST carry buttons=1 —
                    // drag-aware widgets (react-resizable-panels, react-flow pan) ignore
                    // buttonless moves, which silently broke panel-resize/pan drags.
                    await sessionSend('Input.dispatchMouseEvent', {
                        type: 'mouseMoved',
                        x,
                        y,
                        buttons: mouseButtons,
                    });
                },
                mouseClick: async (x, y, button = 'left') => {
                    // A trusted right-press makes Chrome synthesize the contextmenu
                    // event (button:'right' + buttons:2) — synthetic dispatchEvent
                    // contextmenu is ignored by the flow-designer pane/node handlers.
                    const right = button === 'right';
                    await sessionSend('Input.dispatchMouseEvent', {
                        type: 'mousePressed',
                        x,
                        y,
                        button,
                        buttons: right ? 2 : 1,
                        clickCount: 1,
                    });
                    await sessionSend('Input.dispatchMouseEvent', {
                        type: 'mouseReleased',
                        x,
                        y,
                        button,
                        buttons: 0,
                        clickCount: 1,
                    });
                },
                mouseDown: async (x, y) => {
                    mouseButtons = 1;
                    await sessionSend('Input.dispatchMouseEvent', {
                        type: 'mousePressed',
                        x,
                        y,
                        button: 'left',
                        clickCount: 1,
                        buttons: 1,
                    });
                },
                mouseUp: async (x, y) => {
                    mouseButtons = 0;
                    await sessionSend('Input.dispatchMouseEvent', {
                        type: 'mouseReleased',
                        x,
                        y,
                        button: 'left',
                        clickCount: 1,
                        buttons: 0,
                    });
                },
                mouseWheel: async (x, y, deltaX, deltaY) => {
                    await sessionSend('Input.dispatchMouseEvent', {
                        type: 'mouseWheel',
                        x,
                        y,
                        deltaX,
                        deltaY,
                    });
                },
                enableTouch: async () => {
                    if (touchEnabled)
                        return;
                    // Per-page touch context (stable variant): Emulation.setTouchEmulationEnabled
                    // on this tab's session — no relaunch, no global launcher flags. The
                    // launcher-arg alternative (--touch-events) would be process-global and
                    // requires a fresh browser; the per-page channel is the one kept.
                    await sessionSend('Emulation.setTouchEmulationEnabled', {
                        enabled: true,
                        maxTouchPoints: 5,
                    });
                    touchEnabled = true;
                },
                touchStart: async (x, y) => {
                    await sessionSend('Input.dispatchTouchEvent', {
                        type: 'touchStart',
                        touchPoints: [{ x: Math.round(x), y: Math.round(y) }],
                    });
                },
                touchMove: async (x, y) => {
                    await sessionSend('Input.dispatchTouchEvent', {
                        type: 'touchMove',
                        touchPoints: [{ x: Math.round(x), y: Math.round(y) }],
                    });
                },
                touchEnd: async () => {
                    await sessionSend('Input.dispatchTouchEvent', { type: 'touchEnd', touchPoints: [] });
                },
                keyPress: async (key, modifiers = 0) => {
                    const descriptor = resolveKeyDescriptor(key);
                    // Printable keys carry `text` on the single keyDown (Playwright
                    // semantics): Chrome generates the insertion from that event only
                    // when the page did not preventDefault — a standalone `char` dispatch
                    // would bypass prevention and insert text unconditionally.
                    await sessionSend('Input.dispatchKeyEvent', {
                        type: 'keyDown',
                        modifiers,
                        ...descriptor,
                    });
                    await sessionSend('Input.dispatchKeyEvent', { type: 'keyUp', modifiers, ...descriptor });
                },
                close: async () => {
                    let closeErr;
                    try {
                        await sessionSend('Target.closeTarget', { targetId });
                    }
                    catch (err) {
                        closeErr = err;
                    }
                    finally {
                        if (browserContextId) {
                            await client
                                .send('Target.disposeBrowserContext', { browserContextId }, undefined, 2_000)
                                .catch(() => { });
                        }
                    }
                    if (closeErr && !browserContextId)
                        throw closeErr;
                },
            };
            if (viewport) {
                try {
                    await page.setViewport(viewport.width, viewport.height);
                }
                catch (err) {
                    await page.close().catch(() => { });
                    throw err;
                }
            }
            if (url !== 'about:blank') {
                try {
                    await navigate(url);
                }
                catch (err) {
                    await page.close().catch(() => { });
                    throw err;
                }
            }
            return page;
        },
        close: async () => {
            if (closed)
                return;
            closed = true;
            client.close();
            await (kill ?? (() => Promise.resolve()))();
        },
    };
    return handle;
}
export async function waitForHttpReady(url, timeoutMs = 60_000) {
    const deadline = Date.now() + timeoutMs;
    let lastError = null;
    while (Date.now() < deadline) {
        try {
            await httpReachable(url, 2_000);
            return;
        }
        catch (err) {
            lastError = err;
            await new Promise((resolve) => setTimeout(resolve, 500));
        }
    }
    throw new FluxTestError('page-load-timeout', `base URL never became reachable`, {
        url,
        lastError: String(lastError),
    });
}
const SPECIAL_KEYS = {
    Enter: { code: 'Enter', vk: 13 },
    Tab: { code: 'Tab', vk: 9 },
    Escape: { code: 'Escape', vk: 27 },
    Backspace: { code: 'Backspace', vk: 8 },
    Delete: { code: 'Delete', vk: 46 },
    ArrowUp: { code: 'ArrowUp', vk: 38 },
    ArrowDown: { code: 'ArrowDown', vk: 40 },
    ArrowLeft: { code: 'ArrowLeft', vk: 37 },
    ArrowRight: { code: 'ArrowRight', vk: 39 },
    Home: { code: 'Home', vk: 36 },
    End: { code: 'End', vk: 35 },
    PageUp: { code: 'PageUp', vk: 33 },
    PageDown: { code: 'PageDown', vk: 34 },
    Space: { code: 'Space', vk: 32 },
    Control: { code: 'ControlLeft', vk: 17 },
    Alt: { code: 'AltLeft', vk: 18 },
    Shift: { code: 'ShiftLeft', vk: 16 },
    Meta: { code: 'MetaLeft', vk: 91 },
};
/** CDP Input.dispatchKeyEvent params for a logical key name (single character or special key). */
export function resolveKeyDescriptor(key) {
    const special = SPECIAL_KEYS[key];
    if (special) {
        return {
            key,
            code: special.code,
            windowsVirtualKeyCode: special.vk,
            ...(key === 'Space' ? { text: ' ' } : {}),
        };
    }
    if (key.length === 1) {
        const upper = key.toUpperCase();
        const vk = upper.charCodeAt(0);
        const isLetterOrDigit = /[a-zA-Z0-9]/.test(key);
        return {
            key,
            code: isLetterOrDigit ? `Key${upper}` : '',
            windowsVirtualKeyCode: vk,
            text: key,
        };
    }
    return { key, code: '', windowsVirtualKeyCode: 0 };
}
