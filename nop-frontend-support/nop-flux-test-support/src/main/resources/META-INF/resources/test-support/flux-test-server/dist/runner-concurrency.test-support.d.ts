import type WebSocket from 'ws';
import type { CdpEvent } from './cdp-client.js';
import type { BrowserHandle, PageHandle } from './launcher.js';
export declare class StubCdpClient {
    private events;
    closed: boolean;
    on(method: string, handler: (event: CdpEvent) => void): () => void;
    onClose(handler: () => void): () => void;
    send(): Promise<Record<string, unknown>>;
    emitEvent(method: string, params?: Record<string, unknown>): void;
    triggerDisconnect(): void;
    close(): void;
}
interface MockPageCallbacks {
    onSpecEvaluate: (specMarker: string, page: PageHandle, mouseClicks: Array<{
        x: number;
        y: number;
    }>) => Promise<unknown>;
    onProbeEvaluate?: (expr: string, targetId: string) => unknown;
}
export declare function createTempSpecWriter(): {
    writeTempSpec: (name: string, code?: string) => string;
    cleanup: () => void;
};
export declare function createConcurrentFakeBrowser(callbacks: MockPageCallbacks, cdp?: StubCdpClient): {
    handle: BrowserHandle;
    cdp: StubCdpClient;
    createdPages: string[];
    clicksByTarget: Map<string, Array<{
        x: number;
        y: number;
    }>>;
    closedCount: () => number;
};
export declare function sendGatewayRequest(ws: WebSocket, id: number, method: string, params?: Record<string, unknown>): Promise<{
    result?: Record<string, unknown>;
    error?: {
        message: string;
    };
}>;
export {};
//# sourceMappingURL=runner-concurrency.test-support.d.ts.map