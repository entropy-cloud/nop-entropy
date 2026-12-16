export declare function nativeMonotonicNow(): number;
export declare function nativeDateNow(): number;
export declare function nativeSleep(ms: number): Promise<void>;
export declare const nativeSetTimeout: typeof globalThis.setTimeout;
export declare const nativeClearTimeout: typeof globalThis.clearTimeout;
export declare const nativeSetInterval: typeof globalThis.setInterval;
export declare function nextPollIntervalMs(attempt: number, explicitIntervalMs?: number): number;
//# sourceMappingURL=native-clock.d.ts.map