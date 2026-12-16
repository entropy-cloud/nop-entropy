import WebSocket from 'ws';
export interface CdpMessage {
    id?: number;
    method?: string;
    params?: Record<string, unknown>;
    result?: Record<string, unknown>;
    error?: {
        message: string;
        code?: number;
    };
    sessionId?: string;
}
export interface CdpEvent {
    method: string;
    params: Record<string, unknown>;
    sessionId?: string;
}
export declare class CdpClient {
    private ws;
    private events;
    private pending;
    private nextId;
    private closed;
    private readonly defaultTimeoutMs;
    constructor(ws: WebSocket, defaultTimeoutMs?: number);
    static connect(url: string, timeoutMs?: number): Promise<CdpClient>;
    send(method: string, params?: Record<string, unknown>, sessionId?: string, timeoutMs?: number): Promise<Record<string, unknown>>;
    on(method: string, handler: (event: CdpEvent) => void): () => void;
    onClose(handler: () => void): () => void;
    close(): void;
}
//# sourceMappingURL=cdp-client.d.ts.map