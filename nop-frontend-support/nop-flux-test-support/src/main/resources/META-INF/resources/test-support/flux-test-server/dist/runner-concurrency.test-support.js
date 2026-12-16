import { EventEmitter } from 'node:events';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { FluxTestError } from './errors.js';
export class StubCdpClient {
    events = new EventEmitter();
    closed = false;
    on(method, handler) {
        this.events.on(method, handler);
        return () => this.events.off(method, handler);
    }
    onClose(handler) {
        this.events.on('disconnected', handler);
        return () => this.events.off('disconnected', handler);
    }
    async send() {
        if (this.closed)
            throw new FluxTestError('cdp-closed', 'stub cdp closed');
        return {};
    }
    emitEvent(method, params = {}) {
        this.events.emit(method, { method, params });
    }
    triggerDisconnect() {
        this.closed = true;
        this.events.emit('disconnected');
    }
    close() {
        this.closed = true;
    }
}
export function createTempSpecWriter() {
    const tempDirs = [];
    return {
        writeTempSpec(name, code = 'export default async () => {}') {
            const dir = mkdtempSync(path.join(tmpdir(), 'flux-p1-conc-'));
            tempDirs.push(dir);
            const file = path.join(dir, name);
            writeFileSync(file, code);
            return file;
        },
        cleanup() {
            for (const dir of tempDirs.splice(0))
                rmSync(dir, { recursive: true, force: true });
        },
    };
}
export function createConcurrentFakeBrowser(callbacks, cdp = new StubCdpClient()) {
    let seq = 0;
    let closed = 0;
    const createdPages = [];
    const clicksByTarget = new Map();
    const handle = {
        wsEndpoint: 'ws://mock-concurrent',
        client: cdp,
        newPage: async () => {
            if (cdp.closed)
                throw new FluxTestError('cdp-closed', 'browser already dead');
            const id = ++seq;
            const targetId = `t-${id}`;
            const sessionId = `s-${id}`;
            createdPages.push(targetId);
            const clicks = [];
            clicksByTarget.set(targetId, clicks);
            const page = {
                targetId,
                sessionId,
                browserContextId: `ctx-${id}`,
                evaluate: async (expression) => {
                    if (expression.includes('__FLUX_TEST_GATEWAY_PORT__'))
                        return true;
                    if (expression.includes('startRecording'))
                        return false;
                    if (expression.includes('__NOP_DEBUGGER_API__')) {
                        if (callbacks.onProbeEvaluate)
                            return callbacks.onProbeEvaluate(expression, targetId);
                        return '';
                    }
                    const markerMatch = /SPEC_MARKER:([A-Za-z0-9_.-]+)/.exec(expression);
                    const marker = markerMatch ? markerMatch[1] : `unknown-${targetId}`;
                    return (await callbacks.onSpecEvaluate(marker, page, clicks));
                },
                navigate: async () => { },
                screenshot: async () => Buffer.from('png'),
                setViewport: async () => { },
                mouseMove: async () => { },
                mouseClick: async (x, y) => {
                    clicks.push({ x, y });
                },
                mouseDown: async () => { },
                mouseUp: async () => { },
                mouseWheel: async () => { },
                keyPress: async () => { },
                enableTouch: async () => { },
                touchStart: async () => { },
                touchMove: async () => { },
                touchEnd: async () => { },
                close: async () => { },
            };
            return page;
        },
        close: async () => {
            closed += 1;
            cdp.close();
        },
    };
    return { handle, cdp, createdPages, clicksByTarget, closedCount: () => closed };
}
export async function sendGatewayRequest(ws, id, method, params = {}) {
    return new Promise((resolve) => {
        const onMsg = (raw) => {
            const msg = JSON.parse(String(raw));
            if (msg.id === id) {
                ws.off('message', onMsg);
                resolve(msg);
            }
        };
        ws.on('message', onMsg);
        ws.send(JSON.stringify({ id, method, params }));
    });
}
