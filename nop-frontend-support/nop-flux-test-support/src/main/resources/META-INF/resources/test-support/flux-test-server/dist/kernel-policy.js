/**
 * Kernel test mode policy plumbing (plan kernel-deterministic-test-mode
 * Phase 1). Shape: `{ animationPolicy: 'auto' | 'finish-immediately',
 * timerPolicy: 'native' | 'guarded' }` — two independent axes; defaults
 * (`auto`/`native`) are the exact current behavior, so a mode-off run installs
 * nothing.
 *
 * Channels:
 * - Launcher global: `window.__FLUX_TEST_KERNEL_POLICY__` set by the runner
 *   through the init-script channel (`Page.addScriptToEvaluateOnNewDocument`)
 *   before page scripts, plus evaluated immediately for the already-loaded
 *   page (clock-shim precedent). Also settable via env
 *   `FLUX_TEST_KERNEL_POLICY` (JSON, partial).
 * - Spec export: `export const kernelTestPolicy = {...}` in a flux spec
 *   (ignoreConsoleErrors precedent, spec-loader.ts) — wins over the launcher
 *   global for its run, applied at spec start.
 */
import { buildAnimationFinishShimSource } from './animation-finish-shim.js';
import { buildTimerGuardShimSource } from './timer-guard-shim.js';
export const DEFAULT_KERNEL_TEST_POLICY = {
    animationPolicy: 'auto',
    timerPolicy: 'native',
};
const ANIMATION_POLICIES = ['auto', 'finish-immediately'];
const TIMER_POLICIES = ['native', 'guarded'];
/** Validate a partial policy object (unknown values are dropped). */
export function parseKernelTestPolicy(raw) {
    if (!raw || typeof raw !== 'object')
        return undefined;
    const candidate = raw;
    const result = {};
    if (ANIMATION_POLICIES.includes(candidate.animationPolicy)) {
        result.animationPolicy = candidate.animationPolicy;
    }
    if (TIMER_POLICIES.includes(candidate.timerPolicy)) {
        result.timerPolicy = candidate.timerPolicy;
    }
    return Object.keys(result).length > 0 ? result : undefined;
}
/** Merge launcher global + spec export per axis; the spec export wins. */
export function resolveKernelTestPolicy(launcher, spec) {
    return {
        animationPolicy: spec?.animationPolicy ?? launcher?.animationPolicy ?? 'auto',
        timerPolicy: spec?.timerPolicy ?? launcher?.timerPolicy ?? 'native',
    };
}
export function isDefaultKernelTestPolicy(policy) {
    return (policy.animationPolicy === DEFAULT_KERNEL_TEST_POLICY.animationPolicy &&
        policy.timerPolicy === DEFAULT_KERNEL_TEST_POLICY.timerPolicy);
}
/**
 * Extract `export const kernelTestPolicy = {...}` from a spec source
 * (ignoreConsoleErrors precedent). Returns undefined when absent/invalid.
 */
export function extractSpecKernelPolicy(source) {
    const match = /export\s+const\s+kernelTestPolicy\s*=\s*(\{[\s\S]*?\})\s*;/.exec(source);
    if (!match)
        return undefined;
    try {
        // eslint-disable-next-line no-new-func -- spec sources are repo-local test code
        const value = new Function(`return (${match[1]});`)();
        return parseKernelTestPolicy(value);
    }
    catch {
        return undefined;
    }
}
/** Init-script source setting the launcher-global policy before page scripts. */
export function buildKernelPolicyInitSource(policy) {
    const resolved = resolveKernelTestPolicy(policy);
    return `try { window.__FLUX_TEST_KERNEL_POLICY__ = Object.assign({}, window.__FLUX_TEST_KERNEL_POLICY__, ${JSON.stringify(resolved)}); } catch {}`;
}
/** Full runner-side injection source: policy global + mode definitions + arm call. */
export function buildRunnerKernelModeInjectionSource(policy) {
    return `${buildKernelPolicyInitSource(policy)}\n${buildKernelTestModeSource()}\ntry { window.__fluxArmKernelTestMode && window.__fluxArmKernelTestMode(); } catch {}`;
}
/**
 * Surface-trace arm source: defines the kernel test-mode arm dispatcher
 * (`window.__fluxArmKernelTestMode`) plus the overlay-DOM-unmount observer
 * feeding `window.__FLUX_SURFACE_TRACE__`. Contains the animation/timer shim
 * definitions; `apply()` calls are policy-gated so an un-armed run keeps the
 * mode-off byte-identical surface.
 */
export function buildKernelTestModeSource(options) {
    // ';\n' join: each shim source ends with `})()` and a following `(` would
    // otherwise be parsed as a call on the IIFE's return value (no ASI break).
    return [
        buildAnimationFinishShimSource(),
        buildTimerGuardShimSource(options),
        `(function () {
  const w = window;`,
    ].join(';\n') + armBodySource();
}
function armBodySource() {
    return `
  const monotonic = () => {
    try { return performance.now(); } catch { return Date.now(); }
  };
  const pushSurfaceTrace = (entry) => {
    try {
      w.__FLUX_SURFACE_TRACE_SEQ__ = (w.__FLUX_SURFACE_TRACE_SEQ__ || 0) + 1;
      const trace = w.__FLUX_SURFACE_TRACE__ || (w.__FLUX_SURFACE_TRACE__ = []);
      trace.push(Object.assign({ seq: w.__FLUX_SURFACE_TRACE_SEQ__ }, entry));
      if (trace.length > 1000) trace.splice(0, trace.length - 1000);
    } catch {}
  };
  const SURFACE_SLOT_SELECTOR =
    '[data-slot="dialog-surface"], [data-slot="drawer-surface"], [data-slot="sheet-surface"]';
  const surfaceObserver = new MutationObserver((records) => {
    if (!w.__FLUX_SURFACE_TRACE_HOOK__) return;
    for (const record of records) {
      for (const node of record.removedNodes) {
        if (node.nodeType !== 1) continue;
        const el = node;
        const matches = el.matches ? el.matches(SURFACE_SLOT_SELECTOR) : false;
        const inner = matches ? null : el.querySelector ? el.querySelector(SURFACE_SLOT_SELECTOR) : null;
        const surface = matches ? el : inner;
        if (!surface) continue;
        pushSurfaceTrace({
          kind: 'overlay-removed',
          surfaceSlot: surface.getAttribute('data-slot'),
          surfaceTestid: surface.getAttribute('data-testid'),
          t: monotonic(),
        });
      }
    }
  });
  surfaceObserver.observe(document.documentElement, { subtree: true, childList: true });
  w.__fluxArmKernelTestMode = function () {
    const policy = w.__FLUX_TEST_KERNEL_POLICY__ || {};
    const applied = {};
    if (policy.animationPolicy === 'finish-immediately' && w.__fluxAnimFinish) {
      w.__fluxAnimFinish.apply();
      applied.animation = true;
    }
    if (policy.timerPolicy === 'guarded' && w.__fluxTimerGuard) {
      w.__fluxTimerGuard.apply();
      applied.timer = true;
    }
    w.__FLUX_SURFACE_TRACE_HOOK__ = true;
    applied.surfaceTrace = true;
    return applied;
  };
})();`;
}
