import { createServer } from 'node:http';
import { WebSocketServer } from 'ws';
/**
 * Minimal in-process fake of a Chromium CDP endpoint: one HTTP /json/version
 * plus a WebSocket speaking the id/result protocol. Used by unit tests only.
 */
export class MockCdpServer {
    server;
    wss;
    sockets = [];
    requests = [];
    /** Methods that should be answered with a CDP error frame. */
    errorMethods = new Set();
    /** Methods that should never be answered (timeout tests). */
    silentMethods = new Set();
    constructor(options = {}) {
        this.server = createServer();
        this.wss = new WebSocketServer({ server: this.server });
        this.wss.on('connection', (ws) => {
            this.sockets.push(ws);
            ws.on('message', (data) => {
                const msg = JSON.parse(String(data));
                this.requests.push({ method: msg.method, params: msg.params });
                if (this.silentMethods.has(msg.method)) {
                    return;
                }
                if (this.errorMethods.has(msg.method)) {
                    ws.send(JSON.stringify({ id: msg.id, error: { message: `mock error for ${msg.method}` } }));
                    return;
                }
                const handled = options.handler ? options.handler(ws, msg) : {};
                if (handled !== undefined) {
                    ws.send(JSON.stringify({ id: msg.id, result: handled }));
                }
                if (msg.method === 'Page.navigate' && !options.stuckNavigations) {
                    setTimeout(() => this.broadcast('Page.loadEventFired', {}, msg.sessionId), options.loadEventDelayMs ?? 5);
                }
            });
        });
    }
    listen() {
        return new Promise((resolve) => {
            this.server.listen(0, '127.0.0.1', () => {
                const port = this.server.address().port;
                resolve({ port, wsEndpoint: `ws://127.0.0.1:${port}` });
            });
        });
    }
    broadcast(event, params = {}, sessionId) {
        for (const ws of this.sockets) {
            if (ws.readyState === ws.OPEN) {
                ws.send(JSON.stringify({ method: event, params, ...(sessionId ? { sessionId } : {}) }));
            }
        }
    }
    close() {
        for (const ws of this.sockets)
            ws.terminate();
        return new Promise((resolve) => {
            this.wss.close(() => this.server.close(() => resolve()));
        });
    }
}
/** Standard page-target canned responses shared by launcher tests. */
export function pageHandlers(broadcast = () => { }, methodLog) {
    let nextSession = 1;
    let nextContext = 1;
    return (_socket, msg) => {
        methodLog?.push(msg.method);
        switch (msg.method) {
            case 'Target.createBrowserContext':
                return { browserContextId: `ctx-${nextContext++}` };
            case 'Target.disposeBrowserContext':
                return {};
            case 'Target.createTarget':
                return { targetId: 'target-1' };
            case 'Target.attachToTarget':
                return { sessionId: `session-${nextSession++}` };
            case 'Page.enable':
                return {};
            case 'Page.navigate':
                setTimeout(() => broadcast('Page.loadEventFired'), 5);
                return {};
            case 'Runtime.evaluate':
                return { result: { value: 'eval-ok' } };
            case 'Page.captureScreenshot':
                return { data: Buffer.from('png-bytes').toString('base64') };
            case 'Emulation.setDeviceMetricsOverride':
                return {};
            case 'Emulation.setTimezoneOverride':
                return {};
            case 'Emulation.setTouchEmulationEnabled':
                return {};
            case 'DOM.getDocument':
                return { root: { nodeId: 1 } };
            case 'DOM.querySelector':
                return { nodeId: 7 };
            case 'DOM.setFileInputFiles':
                return {};
            case 'Input.dispatchTouchEvent':
                return {};
            case 'Target.closeTarget':
                return {};
            default:
                return {};
        }
    };
}
