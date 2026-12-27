/**
 * In-page animation-finish shim (kernel test mode `animationPolicy:
 * 'finish-immediately'`). Two cooperating halves, both scoped behind the
 * `html[data-flux-test-anim='finish']` marker so visual runs NOT in the mode
 * are untouched:
 *
 * 1. Scoped zero-duration CSS injection — every animation/transition under the
 *    marked document root settles at its final state at mount.
 * 2. A MutationObserver scrubber — for each newly added subtree and each
 *    `data-closed` flip (exit-transition start), the next frame calls
 *    `element.getAnimations({ subtree: true }).forEach(a => a.finish())` so
 *    Web-Animations timelines reach their finished state immediately and
 *    base-ui overlays actually unmount instead of waiting on a frozen
 *    transition timeline.
 *
 * The source is evaluated in-page by the kernel test-mode arm channel
 * (kernel-policy.ts `buildKernelTestModeSource`); `apply()` is idempotent.
 */
export declare function buildAnimationFinishShimSource(): string;
//# sourceMappingURL=animation-finish-shim.d.ts.map