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
export function buildAnimationFinishShimSource() {
    return `(function () {
  const w = window;
  if (w.__fluxAnimFinish) return { applied: false, already: true };
  const doc = document;
  const style = doc.createElement('style');
  style.setAttribute('data-flux-test-anim-shim', '');
  style.textContent =
    "html[data-flux-test-anim='finish'], " +
    "html[data-flux-test-anim='finish'] *, " +
    "html[data-flux-test-anim='finish'] *::before, " +
    "html[data-flux-test-anim='finish'] *::after { " +
    'animation-duration: 0s !important; animation-delay: 0s !important; ' +
    'transition-duration: 0s !important; transition-delay: 0s !important; }';
  doc.head.appendChild(style);
  const scrubbed = { count: 0 };
  const scrub = (root) => {
    if (!root || typeof root.getAnimations !== 'function') return 0;
    let animations;
    try {
      animations = root.getAnimations({ subtree: true });
    } catch {
      return 0;
    }
    let finished = 0;
    for (const animation of animations) {
      try {
        animation.finish();
        finished += 1;
      } catch {
        // already finished / zero-duration / not fill-able — leave it settled
      }
    }
    scrubbed.count += finished;
    return finished;
  };
  let frameScheduled = false;
  const pending = new Set();
  const schedule = (el) => {
    pending.add(el);
    if (frameScheduled) return;
    frameScheduled = true;
    requestAnimationFrame(() => {
      frameScheduled = false;
      const batch = Array.from(pending);
      pending.clear();
      for (const node of batch) scrub(node);
    });
  };
  const observer = new MutationObserver((records) => {
    for (const record of records) {
      for (const node of record.addedNodes || []) {
        if (node.nodeType === 1) schedule(node);
      }
      if (record.type === 'attributes' && record.target && record.target.nodeType === 1) {
        // data-closed flip = exit transition start: finish it so the overlay unmounts
        schedule(record.target);
      }
    }
  });
  observer.observe(doc.documentElement, {
    subtree: true,
    childList: true,
    attributes: true,
    attributeFilter: ['data-closed'],
  });
  w.__fluxAnimFinish = {
    apply() {
      doc.documentElement.setAttribute('data-flux-test-anim', 'finish');
      scrub(doc.documentElement);
    },
    scrubbed,
  };
  return { applied: false };
})()`;
}
