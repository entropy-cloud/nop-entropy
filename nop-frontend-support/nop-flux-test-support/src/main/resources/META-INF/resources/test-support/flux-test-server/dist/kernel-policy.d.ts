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
type KernelAnimationPolicy = 'auto' | 'finish-immediately';
type KernelTimerPolicy = 'native' | 'guarded';
export interface KernelTestPolicy {
    animationPolicy: KernelAnimationPolicy;
    timerPolicy: KernelTimerPolicy;
}
export declare const DEFAULT_KERNEL_TEST_POLICY: KernelTestPolicy;
/** Validate a partial policy object (unknown values are dropped). */
export declare function parseKernelTestPolicy(raw: unknown): Partial<KernelTestPolicy> | undefined;
/** Merge launcher global + spec export per axis; the spec export wins. */
export declare function resolveKernelTestPolicy(launcher?: Partial<KernelTestPolicy>, spec?: Partial<KernelTestPolicy>): KernelTestPolicy;
export declare function isDefaultKernelTestPolicy(policy: KernelTestPolicy): boolean;
/**
 * Extract `export const kernelTestPolicy = {...}` from a spec source
 * (ignoreConsoleErrors precedent). Returns undefined when absent/invalid.
 */
export declare function extractSpecKernelPolicy(source: string): Partial<KernelTestPolicy> | undefined;
/** Init-script source setting the launcher-global policy before page scripts. */
export declare function buildKernelPolicyInitSource(policy: Partial<KernelTestPolicy>): string;
/** Full runner-side injection source: policy global + mode definitions + arm call. */
export declare function buildRunnerKernelModeInjectionSource(policy: KernelTestPolicy): string;
/**
 * Surface-trace arm source: defines the kernel test-mode arm dispatcher
 * (`window.__fluxArmKernelTestMode`) plus the overlay-DOM-unmount observer
 * feeding `window.__FLUX_SURFACE_TRACE__`. Contains the animation/timer shim
 * definitions; `apply()` calls are policy-gated so an un-armed run keeps the
 * mode-off byte-identical surface.
 */
export declare function buildKernelTestModeSource(options?: {
    burstThresholdMs?: number;
    traceCap?: number;
}): string;
export {};
//# sourceMappingURL=kernel-policy.d.ts.map