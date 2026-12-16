/**
 * TR6 failed-spec replay capture (extracted from runner.ts to keep it under the
 * oversized-file warn line). All page contact runs through `page.evaluate`
 * expression strings — the recording state machine lives in-page under
 * `window.__NOP_DEBUGGER_API__` (nop-debugger session-bridge/recorder DI core;
 * there is no Node-side store, so arm-before-stop is the evidence precondition).
 */
/**
 * WT2 tolerance Decision: the gateway boundary streams the whole kernel store
 * buffer from driver attach, which includes pre-arm bootstrap events the
 * recording window cannot anchor; exact ratio=1 holds in controlled
 * boundaries (unit + smoke arm-before-activity), real pages align at >= 0.5.
 * kernelEvents=0 with anchors>0 is never aligned — the independent source
 * saw nothing, so the anchors cannot be cross-confirmed.
 */
export const COVERAGE_RATIO_TOLERANCE = 0.5;
export function summarizeCoverage(counts) {
    const kernelEvents = typeof counts.kernelEvents === 'number' && counts.kernelEvents >= 0 ? counts.kernelEvents : 0;
    const anchors = typeof counts.anchors === 'number' && counts.anchors >= 0 ? counts.anchors : 0;
    const ratio = kernelEvents > 0 ? anchors / kernelEvents : 1;
    const aligned = kernelEvents === 0 ? anchors === 0 : ratio >= COVERAGE_RATIO_TOLERANCE;
    return { kernelEvents, anchors, ratio, aligned };
}
/** Plan TR6 Decision caps: replay steps ≤ 50, divergences ≤ 20. */
export const REPLAY_STEPS_CAP = 50;
export const REPLAY_DIVERGENCES_CAP = 20;
function summarizeValue(value) {
    if (value === undefined || value === null)
        return '';
    if (typeof value === 'string')
        return value;
    try {
        return JSON.stringify(value) ?? String(value);
    }
    catch {
        return String(value);
    }
}
/** Pure caps + normalization over the raw in-page replay payload (unit-testable). */
export function summarizeReplay(raw) {
    const stepsRaw = typeof raw.steps === 'number' ? raw.steps : 0;
    const divergencesRaw = Array.isArray(raw.divergences) ? raw.divergences : [];
    const bundleRaw = (raw.bundle && typeof raw.bundle === 'object' ? raw.bundle : {});
    const truncated = stepsRaw > REPLAY_STEPS_CAP || divergencesRaw.length > REPLAY_DIVERGENCES_CAP;
    const view = {
        steps: Math.min(stepsRaw, REPLAY_STEPS_CAP),
        divergences: divergencesRaw.slice(0, REPLAY_DIVERGENCES_CAP).map((entry) => ({
            step: typeof entry.step === 'number' ? entry.step : 0,
            path: summarizeValue(entry.path),
            ...(entry.expected !== undefined ? { expected: summarizeValue(entry.expected) } : {}),
            ...(entry.actual !== undefined ? { actual: summarizeValue(entry.actual) } : {}),
        })),
        ...(truncated ? { truncated: true } : {}),
    };
    const bundle = {
        keyframes: typeof bundleRaw.keyframes === 'number' ? bundleRaw.keyframes : 0,
        cdpFrames: typeof bundleRaw.cdpFrames === 'number' ? bundleRaw.cdpFrames : 0,
        degraded: typeof bundleRaw.degraded === 'number' ? bundleRaw.degraded : 0,
    };
    if (bundle.keyframes > 0 || bundle.cdpFrames > 0 || bundle.degraded > 0)
        view.bundle = bundle;
    return view;
}
/** Arm expression: start the in-page recorder; `false` means no kernel/recorder face. */
export function armSpecRecording() {
    return `(function () { const api = window.__NOP_DEBUGGER_API__; if (api && typeof api.startRecording === 'function') { api.startRecording(); return true; } return false; })()`;
}
/** Success-path stop: hand the session back with zero collection overhead. */
export function stopSpecRecordingExpression() {
    return `(async function () { const api = window.__NOP_DEBUGGER_API__; if (api && typeof api.stopRecording === 'function') { try { await api.stopRecording(); } catch (err) { return { stopped: false, error: String(err && err.message || err) }; } } return { stopped: true }; })()`;
}
/** Local trace handoff: stop the recorder without replay or diagnostic upload. */
export function replayCaptureExpression() {
    return `(async function () {
  const api = window.__NOP_DEBUGGER_API__;
  if (!api || typeof api.stopRecording !== 'function') return { replay: null };
  try {
    const session = await api.stopRecording();
    const anchors = Array.isArray(session.eventAnchors) ? session.eventAnchors.length : 0;
    return { replay: { steps: 0, divergences: [], anchors }, session };
  } catch (err) {
    return { replay: null, error: 'local trace capture failed: ' + String(err && err.message || err) };
  }
})()`;
}
export async function collectSpecShare(page) {
    try {
        const text = await page.evaluate(`(function () {
      const api = window.__NOP_DEBUGGER_API__;
      return typeof api?.exportShareEvidence === 'function' ? JSON.stringify(api.exportShareEvidence()) : null;
    })()`, 2_000);
        return typeof text === 'string' ? text : undefined;
    }
    catch {
        return undefined;
    }
}
/** Success-path stop (zero collection); never throws into the spec tail. */
export async function stopSpecRecording(page) {
    try {
        await page.evaluate(stopSpecRecordingExpression(), 5_000);
    }
    catch {
        // stop is best-effort on the success path
    }
}
/**
 * Failure/timeout capture in the page-alive window. `view` is null when the
 * page carries no kernel recorder (degrade to sessionId-only, current
 * behavior); `session` is the full DevSession for the WT3 trace payload when
 * the handoff produced one.
 */
export async function captureSpecTrace(page, kernelCounts) {
    let raw;
    try {
        raw = await page.evaluate(replayCaptureExpression(), 30_000);
    }
    catch (err) {
        return {
            view: {
                steps: 0,
                divergences: [],
                error: `page evaluate failed: ${err instanceof Error ? err.message : String(err)}`,
            },
            session: undefined,
        };
    }
    if (!raw.replay) {
        // no recorder face or handoff failure — honest error, no fabricated steps
        return { view: raw.error ? { steps: 0, divergences: [], error: raw.error } : null, session: undefined };
    }
    const view = summarizeReplay(raw.replay);
    if (kernelCounts) {
        view.coverage = summarizeCoverage({ kernelEvents: kernelCounts.emitted + kernelCounts.dropped, anchors: raw.replay.anchors });
    }
    if (raw.error)
        view.error = raw.error;
    return { view, session: raw.session };
}
/** Console hash-anchor protocol: `#/runs/<runId>` opens the run detail on cold start. */
export function parseRunHash(hash) {
    const match = /^#\/runs\/([^/?#]+)/.exec(hash);
    return match ? decodeURIComponent(match[1]) : null;
}
