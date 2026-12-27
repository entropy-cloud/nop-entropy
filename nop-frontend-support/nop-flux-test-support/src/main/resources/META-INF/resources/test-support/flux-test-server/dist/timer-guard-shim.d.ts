/**
 * In-page timer guard shim (kernel test mode `timerPolicy: 'guarded'`).
 *
 * Execution contract (records-only plus batched execution, plan
 * kernel-deterministic-test-mode Phase 3): every callback still runs exactly
 * once, in original schedule order; no callback is reordered across priority,
 * dropped, or manually advanced (NO virtual clock). A callback whose fire is
 * delayed past `burstThresholdMs` beyond its schedule (headless Chrome
 * compositor throttling bursts) is coalesced with the other already-late due
 * callbacks: they run back-to-back sharing one coherent batch timestamp, and
 * the batch lands in `window.__FLUX_TIMER_TRACE__` as
 * `{ seq, kind: 'timer-burst', callbacks, scheduledAt, firedAt, driftMs }`.
 * On-time fires record `{ seq, kind: 'timer-fire', name, delay, scheduledAt,
 * firedAt, driftMs }` (capped ring).
 *
 * Attach through the `Page.addScriptToEvaluateOnNewDocument` channel so the
 * wrap precedes all page timer captures (bridges.ts precedent); `apply()` is
 * idempotent. `clearTimeout/clearInterval` pass through unwrapped identity
 * because the native ids are returned unchanged.
 */
interface TimerGuardShimOptions {
    /** Fire delay beyond schedule that qualifies as a throttling burst (default 1000ms). */
    burstThresholdMs?: number;
    /** Trace ring cap (default 500 entries). */
    traceCap?: number;
}
export declare function buildTimerGuardShimSource(options?: TimerGuardShimOptions): string;
export {};
//# sourceMappingURL=timer-guard-shim.d.ts.map