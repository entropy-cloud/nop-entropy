/**
 * Test-author frames in priority order. A static-import spec reports its
 * failing `file:line:col` INSIDE the anonymous eval wrapper (the `let x =
 * require…` line), so that on-disk frame wins over the wrapper's own
 * `<anonymous>:N:C`. Specs loaded without a bundle keep their file frames only.
 */
export function stackFrameCandidates(stack, specSourceUrl) {
    const testAuthor = [];
    const internal = [];
    for (const match of stack.matchAll(new RegExp(FRAME_PATTERN.source, 'g'))) {
        const line = Number(match[2]);
        if (!Number.isFinite(line) || line <= 0)
            continue;
        const file = match[1];
        const frame = { raw: `${file}:${line}:${match[3]}`, file, line, column: Number(match[3]), frameable: file.endsWith('.flux-spec.ts'), order: match.index ?? 0 };
        if (frame.frameable)
            testAuthor.push(frame);
        else if (/flux-test-server[\\/](?:dist|src)[\\/]/.test(file))
            internal.push(frame);
    }
    // an anonymous frame with no sourceURL label still failed inside the spec
    // bundle — it degrades ("not a test-author file") rather than vanishing
    // Only the no-label case is qualified here; a labeled anonymous frame is
    // parsed by `parseStackFrame` for the raw location.
    const bundle = specSourceUrl ? null : parseStackFrame(stack, UNLABELED_BUNDLE_FRAME, SPEC_EVALUATE_WRAPPER_LINES);
    if (bundle) {
        const anonymousAt = stack.indexOf('<anonymous>');
        bundle.order = anonymousAt >= 0 ? anonymousAt : Number.MAX_SAFE_INTEGER;
    }
    // priority: on-disk test-author frames, then the anonymous bundle frame,
    // then runner-internal ones; ties are broken by innermost-first, so the
    // most specific author line (a static-import spec's own `file:line`) wins
    // over the eval wrapper that imported it.
    const rank = (frame) => (frame.frameable ? (frame.isBundleFrame ? 1 : 0) : 2);
    const unique = [];
    for (const frame of [...testAuthor, ...(bundle ? [bundle] : []), ...internal]) {
        // v8 repeats the throwing line (the same frame can appear twice in a
        // nested error stack) — one entry per file:line:col.
        if (!unique.some((seen) => seen.raw === frame.raw))
            unique.push(frame);
    }
    return unique.sort((a, b) => rank(a) - rank(b) || a.order - b.order);
}
/** Placeholder label for an anonymous bundle frame whose spec carried no sourceURL. */
const UNLABELED_BUNDLE_FRAME = '(spec-bundle)';
const FRAME_PATTERN = /(?:file:\/\/)?((?:\/|[A-Za-z]:[\\/])[^\s():]*?):(\d+):(\d+)/;
const ANONYMOUS_FRAME_PATTERN = /<anonymous>:(\d+):(\d+)/;
/** The runner wraps the spec in `(function () {\n<code>\n…})();` — one-line offset. */
const SPEC_EVALUATE_WRAPPER_LINES = 1;
/** esbuild's spec-bundle line offset (spec-loader appends a sourceURL comment). */
const SPEC_SOURCE_URL_PATTERN = /#\s*sourceURL=(?:blob:)?\S*?([^/\\\s]+-spec\.mjs)/;
/**
 * First stack location, or null when the stack carries no addressable frame.
 *
 * Two shapes matter in the console: a real `file:line:col` (v8 on-disk frames)
 * and the spec bundle's `<anonymous>:line:col` (the runner evaluates the
 * bundle, so a test-author throw reports an anonymous frame INSIDE that
 * bundle). The anonymous form is only addressable when the spec was loaded
 * via `evaluate` with a `//# sourceURL` label — a plain `new Function` spec
 * (the documented no-bundle path) gets honest degradation instead of a line
 * number into a file that does not exist.
 */
export function parseStackFrame(stack, specSourceUrl, wrapperLines = 0) {
    if (!stack)
        return null;
    // anonymous frames are bundles, not on-disk files — try them first so a
    // `<anonymous>:N:C` never gets mistaken for a path
    const anonymous = ANONYMOUS_FRAME_PATTERN.exec(stack);
    if (anonymous) {
        if (!specSourceUrl)
            return null;
        const line = Math.max(1, Number(anonymous[1]) - wrapperLines);
        const column = Number(anonymous[2]);
        if (!Number.isFinite(line) || line <= 0)
            return null;
        return { raw: `${specSourceUrl}:${line}:${column}`, file: specSourceUrl, line, column, frameable: true, isBundleFrame: true, order: 0 };
    }
    const match = FRAME_PATTERN.exec(stack);
    if (match) {
        const line = Number(match[2]);
        const column = Number(match[3]);
        if (!Number.isFinite(line) || line <= 0)
            return null;
        const file = match[1];
        return { raw: `${file}:${line}:${column}`, file, line, column, frameable: file.endsWith('.flux-spec.ts'), order: 0 };
    }
    return null;
}
/** Label to ask the server for when the stack frame is an anonymous bundle frame. */
export function sourceUrlLabel(stack) {
    return SPEC_SOURCE_URL_PATTERN.exec(stack)?.[1];
}
/**
 * Request URL for the frame source. The spec is addressed by basename: the
 * server resolves it inside the specs dir (path-traversal guard lives there,
 * same discipline as `/api/run`). A bundle line is used as-is: esbuild keeps
 * the entry's own lines at their original numbers. Returns null for
 * non-test-author frames — those keep the plain stack line as honest
 * degradation.
 */
export function frameSourceUrl(location, runSpec) {
    if (!location.frameable)
        return null;
    const slash = Math.max(location.file.lastIndexOf('/'), location.file.lastIndexOf('\\'));
    const basename = runSpec && runSpec.endsWith('.flux-spec.ts') ? runSpec : location.file.slice(slash + 1);
    return `/__flux_test__/api/source?spec=${encodeURIComponent(basename)}&line=${Math.max(1, location.line)}&context=${FRAME_CONTEXT_LINES}`;
}
const FRAME_CONTEXT_LINES = 4;
/**
 * Test-author frame for a failed spec, recovered from the run RECORD.
 *
 * `result.error.stack` is the launcher wrapper (`at Object.evaluate
 * (…/launcher.js:N:C)` — the frame the console used to show is the runner's
 * own file). The failing assertion's `message` is the driver's `because` and
 * carries the page-captured stack, whose head is the real
 * `<anonymous>:line:col` inside the spec bundle. That frame is the one the
 * console must address; without it the drawer degrades honestly.
 */
export function resolveSpecStack(error, tests) {
    const failing = (tests ?? [])
        .flatMap((test) => test.assertions ?? [])
        .find((assertion) => assertion.passed === false && typeof assertion.expected === 'string' && typeof assertion.actual === 'string');
    if (failing) {
        const head = `${failing.assertion ?? 'assertion'} failed: expected "${String(failing.expected)}" received "${String(failing.actual)}"`;
        const tail = typeof error?.message === 'string' && error.message ? `
${error.message}` : '';
        return { stack: `${head}${tail}` };
    }
    if (typeof error?.stack !== 'string' || !error.stack)
        return null;
    // A bare on-disk test-author frame (unit-test-style throw) is already the
    // addressable form; a launcher-only stack has nothing the console can show.
    const addressable = stackFrameCandidates(error.stack).some((frame) => frame.frameable && !frame.isBundleFrame);
    if (addressable)
        return { stack: error.stack };
    return null;
}
/**
 * Frame anatomy from a raw source window: `window` maps bundle/source lines
 * (1-based) to text. A bundle frame names the entry's own line (esbuild
 * preserves entry numbering); when it still lands on a blank line the
 * highlight snaps to the nearest non-blank one so it never points at nothing.
 */
export function frameFromWindow(location, window) {
    if (window.length === 0)
        return null;
    const current = window.find((entry) => entry.lineNo === location.line);
    let errorLine = location.line;
    if (!current || current.text.trim() === '') {
        const nearest = window
            .filter((entry) => entry.text.trim() !== '')
            .sort((a, b) => Math.abs(a.lineNo - location.line) - Math.abs(b.lineNo - location.line))[0];
        if (nearest)
            errorLine = nearest.lineNo;
    }
    const startLine = window[0].lineNo;
    return { source: window.map((entry) => entry.text).join('\n'), startLine, errorLine };
}
