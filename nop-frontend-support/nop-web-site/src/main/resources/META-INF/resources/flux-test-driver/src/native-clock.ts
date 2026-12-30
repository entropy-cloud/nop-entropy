const perf = typeof globalThis.performance !== 'undefined' ? globalThis.performance : undefined;
const boundPerfNow = perf && typeof perf.now === 'function' ? perf.now.bind(perf) : undefined;
const capturedTimeOrigin =
  perf && typeof perf.timeOrigin === 'number' ? perf.timeOrigin : undefined;
const boundDateNow = Date.now.bind(Date);
const boundSetTimeout: typeof globalThis.setTimeout = globalThis.setTimeout.bind(globalThis);
const boundClearTimeout: typeof globalThis.clearTimeout = globalThis.clearTimeout.bind(globalThis);
const boundSetInterval: typeof globalThis.setInterval = globalThis.setInterval.bind(globalThis);

export function nativeMonotonicNow(): number {
  if (boundPerfNow) {
    return (capturedTimeOrigin ?? 0) + boundPerfNow();
  }
  return boundDateNow();
}

export function nativeDateNow(): number {
  return boundDateNow();
}

export function nativeSleep(ms: number): Promise<void> {
  return new Promise((resolve) => {
    boundSetTimeout(resolve, ms);
  });
}

export const nativeSetTimeout: typeof globalThis.setTimeout = boundSetTimeout;
export const nativeClearTimeout: typeof globalThis.clearTimeout = boundClearTimeout;
export const nativeSetInterval: typeof globalThis.setInterval = boundSetInterval;

const POLL_BACKOFF_STEPS_MS = [10, 20, 50] as const;

export function nextPollIntervalMs(attempt: number, explicitIntervalMs?: number): number {
  if (explicitIntervalMs !== undefined) return explicitIntervalMs;
  return POLL_BACKOFF_STEPS_MS[Math.min(attempt, POLL_BACKOFF_STEPS_MS.length - 1)]!;
}
