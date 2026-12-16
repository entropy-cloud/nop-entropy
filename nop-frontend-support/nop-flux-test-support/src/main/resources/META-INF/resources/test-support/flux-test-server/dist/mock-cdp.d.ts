import { type WebSocket } from 'ws';
export interface MockCdpOptions {
    /** Called for each session-scoped method; return the result payload. */
    handler?: (socket: WebSocket, msg: {
        id: number;
        method: string;
        params: Record<string, unknown>;
    }) => Record<string, unknown> | void;
    /** When true, Page.navigate never emits Page.loadEventFired (timeout tests). */
    stuckNavigations?: boolean;
    /** Delay before the auto Page.loadEventFired after Page.navigate. Default 5ms. */
    loadEventDelayMs?: number;
}
/**
 * Minimal in-process fake of a Chromium CDP endpoint: one HTTP /json/version
 * plus a WebSocket speaking the id/result protocol. Used by unit tests only.
 */
export declare class MockCdpServer {
    private server;
    private wss;
    private sockets;
    requests: Array<{
        method: string;
        params: Record<string, unknown>;
    }>;
    /** Methods that should be answered with a CDP error frame. */
    errorMethods: Set<string>;
    /** Methods that should never be answered (timeout tests). */
    silentMethods: Set<string>;
    constructor(options?: MockCdpOptions);
    listen(): Promise<{
        port: number;
        wsEndpoint: string;
    }>;
    broadcast(event: string, params?: Record<string, unknown>, sessionId?: string): void;
    close(): Promise<void>;
}
/** Standard page-target canned responses shared by launcher tests. */
export declare function pageHandlers(broadcast?: (event: string, params?: Record<string, unknown>) => void, methodLog?: string[]): (socket: WebSocket, msg: {
    id: number;
    method: string;
    params: Record<string, unknown>;
}) => Record<string, unknown>;
//# sourceMappingURL=mock-cdp.d.ts.map