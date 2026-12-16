import type { FtGlobal } from './types.js';
/**
 * Kernel white-box page-error check: stricter than Playwright's console-error
 * capture — the debugger kernel tracks runtime-level failures. Throws when any
 * tracked error is present.
 */
export declare function expectNoPageErrors(ft: FtGlobal, marker?: string): Promise<void>;
/**
 * Monotonic wall-clock for retry deadlines: `performance.timeOrigin +
 * performance.now()` keeps advancing even when the fake-clock shim
 * (ft.clock.setFixedTime) freezes `Date` — deadline loops in the driver must
 * never hang under a frozen page clock.
 */
export declare function monotonicNow(): number;
//# sourceMappingURL=helpers.d.ts.map