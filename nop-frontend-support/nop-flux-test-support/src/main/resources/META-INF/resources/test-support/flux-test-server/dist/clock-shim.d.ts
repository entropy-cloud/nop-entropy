/**
 * In-page fake-clock shim (Playwright `page.clock.setFixedTime` parity):
 * `Date.now()` / `new Date()` return the fixed instant at all times, timers
 * keep running (they stay real — wrapped so `restore` can unwrap them), and
 * `performance.now()` stays advancing from an anchored offset. No CDP channel
 * exists for renderer-side clocks, so the shim is injected via
 * `Runtime.evaluate` and controlled through the bridge message face
 * (`bridge.clockSetFixedTime` / `bridge.clockRestore`).
 */
export declare function buildClockShimSource(epochMs: number): string;
export declare function buildClockRestoreSource(): string;
//# sourceMappingURL=clock-shim.d.ts.map