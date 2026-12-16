const perf = typeof globalThis.performance !== 'undefined' ? globalThis.performance : undefined;
const boundPerfNow = perf && typeof perf.now === 'function' ? perf.now.bind(perf) : undefined;
const capturedTimeOrigin = perf && typeof perf.timeOrigin === 'number' ? perf.timeOrigin : undefined;
const boundDateNow = Date.now.bind(Date);
const boundSetTimeout = globalThis.setTimeout.bind(globalThis);
const boundClearTimeout = globalThis.clearTimeout.bind(globalThis);
const boundSetInterval = globalThis.setInterval.bind(globalThis);
export function nativeMonotonicNow() {
    if (boundPerfNow) {
        return (capturedTimeOrigin ?? 0) + boundPerfNow();
    }
    return boundDateNow();
}
export function nativeDateNow() {
    return boundDateNow();
}
export function nativeSleep(ms) {
    return new Promise((resolve) => {
        boundSetTimeout(resolve, ms);
    });
}
export const nativeSetTimeout = boundSetTimeout;
export const nativeClearTimeout = boundClearTimeout;
export const nativeSetInterval = boundSetInterval;
const POLL_BACKOFF_STEPS_MS = [10, 20, 50];
export function nextPollIntervalMs(attempt, explicitIntervalMs) {
    if (explicitIntervalMs !== undefined)
        return explicitIntervalMs;
    return POLL_BACKOFF_STEPS_MS[Math.min(attempt, POLL_BACKOFF_STEPS_MS.length - 1)];
}
