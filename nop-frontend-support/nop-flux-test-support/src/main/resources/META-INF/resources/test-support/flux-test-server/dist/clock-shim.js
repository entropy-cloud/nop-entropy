/**
 * In-page fake-clock shim (Playwright `page.clock.setFixedTime` parity):
 * `Date.now()` / `new Date()` return the fixed instant at all times, timers
 * keep running (they stay real — wrapped so `restore` can unwrap them), and
 * `performance.now()` stays advancing from an anchored offset. No CDP channel
 * exists for renderer-side clocks, so the shim is injected via
 * `Runtime.evaluate` and controlled through the bridge message face
 * (`bridge.clockSetFixedTime` / `bridge.clockRestore`).
 */
export function buildClockShimSource(epochMs) {
    return `(function () {
  const w = window;
  const fixed = ${Number(epochMs)};
  if (w.__fluxClock) return w.__fluxClock.apply(fixed);
  const RealDate = Date;
  const perfAnchor = performance.now();
  const shimDate = function FluxClockDate(...args) {
    if (new.target) {
      return args.length > 0 ? new RealDate(...args) : new RealDate(fixed);
    }
    return args.length > 0 ? RealDate(...args) : new RealDate(shimDate.now()).toString();
  };
  shimDate.prototype = RealDate.prototype;
  Object.setPrototypeOf(shimDate, RealDate);
  shimDate.now = () => fixed;
  shimDate.parse = RealDate.parse;
  shimDate.UTC = RealDate.UTC;
  const realSetTimeout = w.setTimeout.bind(w);
  const realClearTimeout = w.clearTimeout.bind(w);
  const realSetInterval = w.setInterval.bind(w);
  const realClearInterval = w.clearInterval.bind(w);
  const realSetImmediate = typeof w.setImmediate === 'function' ? w.setImmediate.bind(w) : null;
  const realClearImmediate = typeof w.clearImmediate === 'function' ? w.clearImmediate.bind(w) : null;
  const realPerfNow = performance.now.bind(performance);
  shimDate.__real = RealDate;
  w.__fluxClock = {
    fixedAt: fixed,
    apply(epochMs) {
      this.fixedAt = epochMs;
      Date.now = () => epochMs;
    },
    restore() {
      Date = this.dateReal;
      Date.now = this.dateReal.now;
      w.setTimeout = this.realSetTimeout;
      w.clearTimeout = this.realClearTimeout;
      w.setInterval = this.realSetInterval;
      w.clearInterval = this.realClearInterval;
      if (this.realSetImmediate) w.setImmediate = this.realSetImmediate;
      if (this.realClearImmediate) w.clearImmediate = this.realClearImmediate;
      performance.now = this.realPerfNow;
      delete w.__fluxClock;
    },
    dateReal: RealDate,
    realSetTimeout, realClearTimeout, realSetInterval, realClearInterval,
    realSetImmediate, realClearImmediate, realPerfNow,
  };
  w.setTimeout = (fn, delay, ...rest) => realSetTimeout(fn, delay, ...rest);
  w.clearTimeout = (id) => realClearTimeout(id);
  w.setInterval = (fn, delay, ...rest) => realSetInterval(fn, delay, ...rest);
  w.clearInterval = (id) => realClearInterval(id);
  if (realSetImmediate) w.setImmediate = (fn, ...rest) => realSetImmediate(fn, ...rest);
  if (realClearImmediate) w.clearImmediate = (id) => realClearImmediate(id);
  performance.now = () => fixed + (realPerfNow() - perfAnchor);
  Date = shimDate;
  return { fixed: fixed };
})()`;
}
export function buildClockRestoreSource() {
    return `(function () {
  const w = window;
  if (!w.__fluxClock) return { restored: false };
  w.__fluxClock.restore();
  return { restored: true };
})()`;
}
