export type FluxTestErrorCode = 'cdp-launch-failed' | 'cdp-connect-timeout' | 'cdp-timeout' | 'cdp-request-failed' | 'cdp-closed' | 'page-load-timeout' | 'spec-timeout' | 'kernel-not-attached' | 'gateway-peer-lost' | 'gateway-no-peer' | 'browser-not-found' | 'not-implemented-in-e1' | 'bridge-unknown' | 'bridge-invalid-params' | 'bridge-download-timeout' | 'bridge-peer-lost' | 'bridge-upload-failed' | 'axe-source-unavailable';
export declare class FluxTestError extends Error {
    readonly code: FluxTestErrorCode;
    readonly details: Record<string, unknown>;
    constructor(code: FluxTestErrorCode, message: string, details?: Record<string, unknown>);
    toJSON(): {
        code: FluxTestErrorCode;
        message: string;
        details: Record<string, unknown>;
    };
}
export declare function isFluxTestError(value: unknown): value is FluxTestError;
//# sourceMappingURL=errors.d.ts.map