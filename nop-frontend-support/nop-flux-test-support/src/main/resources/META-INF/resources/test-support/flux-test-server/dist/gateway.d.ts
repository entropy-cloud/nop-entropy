/** Reserved gateway peer id for the Test Console page (not a browser target). */
export declare const CONSOLE_PEER_ID = "__console__";
/** M0 protocol local subset event names (page → Node). WT9 adds `dom.mutated`
 * (MutationObserver debounce notify — channel shape mirrors capture.upload). */
export type GatewayPageEvent = 'session.attach' | 'session.detach' | 'log.emit' | 'assert.result' | 'test.result' | 'capture.upload' | 'dom.mutated';
export interface GatewayPeer {
    targetId: string;
    sendRequest(method: string, params?: Record<string, unknown>, timeoutMs?: number): Promise<Record<string, unknown>>;
    notify(method: string, params?: Record<string, unknown>): void;
}
export interface GatewayOptions {
    port?: number;
    /** Idle timeout: peer considered lost if no ws traffic in this window. Default off. */
    idleTimeoutMs?: number;
    /**
     * P1-MA2.1R2-01: when set, WebSocket upgrades must present this token in the
     * `?token=` query parameter or they are rejected 403 before the handshake.
     * Loopback origins alone do not authenticate — the page under test is served
     * from loopback and is exactly the threat model.
     */
    token?: string;
}
export type GatewayRequestHandler = (method: string, params: Record<string, unknown>, targetId: string) => Promise<Record<string, unknown>>;
export declare class TestGateway {
    private wss;
    private events;
    private peers;
    /**
     * Attach to an external HTTP server (noServer mode): WebSocket upgrades for
     * gateway paths are routed here, other paths belong to the HTTP handler
     * (e.g. the Console page). Returns the reserved console peer id.
     */
    attachToServer(server: {
        on: (event: 'upgrade', handler: (...args: never[]) => void) => void;
    }): string;
    /** Send a notify frame to the console peer (no-op if detached). */
    notifyConsole(method: string, params?: Record<string, unknown>): void;
    /** Listen and return the actual bound port. */
    listen(options?: GatewayOptions): Promise<number>;
    private failPendingRequests;
    private registerConnection;
    private requestHandler;
    private prefixHandlers;
    /**
     * Register the fallback handler for page→Node requests ({method,params,id}
     * frames). Single-slot: a later call replaces the previous fallback (the
     * runner re-registers per run). Prefix handlers registered via
     * `onRequestPrefix` are never affected by this call.
     */
    onRequest(handler: GatewayRequestHandler): void;
    /**
     * WT5 mux: register a method-prefix handler (longest prefix wins) routed
     * before the fallback `onRequest` handler. Lets the console control channel
     * (`console.command.*`) coexist with the runner's per-run input handler on
     * the single request frame pipeline without clobbering it.
     */
    onRequestPrefix(prefix: string, handler: GatewayRequestHandler): void;
    private dispatchRequest;
    private handlePeerMessage;
    on(event: GatewayPageEvent | 'attach' | 'detach', handler: (arg: {
        targetId: string;
        payload: unknown;
    }) => void): () => void;
    private requirePeer;
    getPeer(targetId: string): GatewayPeer;
    close(): Promise<void>;
}
//# sourceMappingURL=gateway.d.ts.map