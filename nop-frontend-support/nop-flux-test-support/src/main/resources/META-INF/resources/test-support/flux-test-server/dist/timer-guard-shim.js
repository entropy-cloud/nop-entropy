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
export function buildTimerGuardShimSource(options = {}) {
    const threshold = Math.max(0, Math.floor(options.burstThresholdMs ?? 1_000));
    const cap = Math.max(1, Math.floor(options.traceCap ?? 500));
    return `(function () {
  const w = window;
  if (w.__fluxTimerGuard) return { applied: false, already: true };
  const burstThresholdMs = ${threshold};
  const traceCap = ${cap};
  const realSetTimeout = w.setTimeout.bind(w);
  const realClearTimeout = w.clearTimeout.bind(w);
  const realSetInterval = w.setInterval.bind(w);
  const realClearInterval = w.clearInterval.bind(w);
  const monotonic = () => {
    try { return performance.now(); } catch { return Date.now(); }
  };
  const trace = [];
  let seq = 0;
  const pushTrace = (entry) => {
    trace.push(entry);
    if (trace.length > traceCap) trace.splice(0, trace.length - traceCap);
    try { w.__FLUX_TIMER_TRACE__ = trace; } catch {}
  };
  // Coalescing queue: late-due callbacks waiting for the shared batch drain.
  let batchQueue = [];
  let scheduleSeq = 0;
  let drainScheduled = false;
  const drainBatch = () => {
    drainScheduled = false;
    if (batchQueue.length === 0) return;
    batchQueue.sort((a, b) => (a.scheduledAt - b.scheduledAt) || (a.scheduleSeq - b.scheduleSeq));
    const firedAt = monotonic();
    const minScheduledAt = batchQueue[0].scheduledAt;
    const callbacks = batchQueue.map((item) => ({
      name: item.name,
      delay: item.delay,
      scheduledAt: item.scheduledAt,
    }));
    const queue = batchQueue;
    batchQueue = [];
    pushTrace({
      seq: ++seq,
      kind: 'timer-burst',
      callbacks,
      scheduledAt: minScheduledAt,
      firedAt,
      driftMs: firedAt - minScheduledAt,
    });
    for (const item of queue) item.run();
  };
  const wrapFire = (name, delay, scheduledAt, fireSeq, run) => {
    const firedAt = monotonic();
    const driftMs = firedAt - scheduledAt - delay;
    if (driftMs >= burstThresholdMs) {
      batchQueue.push({ name, delay, scheduledAt, scheduleSeq: fireSeq, run });
      if (!drainScheduled) {
        drainScheduled = true;
        realSetTimeout(drainBatch, 0);
      }
      pushTrace({ seq: ++seq, kind: 'timer-late', name, delay, scheduledAt, firedAt, driftMs });
      return;
    }
    pushTrace({ seq: ++seq, kind: 'timer-fire', name, delay, scheduledAt, firedAt, driftMs });
    run();
  };
  w.setTimeout = (fn, delay, ...rest) => {
    const scheduledAt = monotonic();
    const fireSeq = ++scheduleSeq;
    const run = () => (typeof fn === 'function' ? fn(...rest) : undefined);
    return realSetTimeout(
      () => wrapFire(functionName(fn), Number(delay) || 0, scheduledAt, fireSeq, run),
      delay,
      ...rest,
    );
  };
  w.setInterval = (fn, delay, ...rest) => {
    const run = () => (typeof fn === 'function' ? fn(...rest) : undefined);
    return realSetInterval(
      () => wrapFire(functionName(fn), Number(delay) || 0, monotonic(), ++scheduleSeq, run),
      delay,
      ...rest,
    );
  };
  w.clearTimeout = (id) => realClearTimeout(id);
  w.clearInterval = (id) => realClearInterval(id);
  function functionName(fn) {
    try { return typeof fn === 'function' ? (fn.name || 'anonymous') : 'non-function'; } catch { return 'unknown'; }
  }
  w.__fluxTimerGuard = {
    burstThresholdMs,
    apply() {},
    trace,
    // Test-only direct execution path used by unit tests: fires a callback
    // through the same guard logic without a real native timer.
    __fireForTest(name, delay, scheduledAt, run) {
      wrapFire(name, delay, scheduledAt, run);
      realSetTimeout(drainBatch, 0);
    },
    __drainForTest() {
      drainBatch();
    },
  };
  return { applied: true, burstThresholdMs };
})()`;
}
