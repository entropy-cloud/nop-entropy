import type { CodeFrameLine } from '../reporters/viewer/code-frame.js';
/**
 * WT13 P2 console error code frame: the console only holds a runner error
 * `stack` (no compiled `spec.codeFrame` like the report), so the frame is
 * derived from the first `file:line:column` occurrence the stack names —
 * v8 (`at fn (/abs/spec.ts:12:5)`) and the runner's own test-author frames
 * (`file:///…/tests/e2e/flux/x.flux-spec.ts:12:5`, the Node ESM form).
 *
 * Only the test-author directory is addressable from the console: the console
 * bundle runs in the browser and cannot read the filesystem, and the server
 * deliberately keeps its HTTP surface at specs/runs/artifacts. `api/source`
 * therefore serves the requested spec file, and this module turns the stack
 * frame into a frame-request (the browser half of the loop stays here so the
 * parse is unit-testable without a server).
 */
interface StackFrameLocation {
    /** file:line:column exactly as the stack spells it (absolute path or file URL). */
    raw: string;
    file: string;
    line: number;
    column: number;
    /** Test-author file (a `*.flux-spec.ts` under the specs dir) — frameable. */
    frameable: boolean;
    /** Line is relative to the evaluated spec bundle (needs the wrapper offset). */
    isBundleFrame?: boolean;
    /** Position of this navigator in the stack text (0 = innermost frame). */
    order: number;
}
/**
 * Test-author frames in priority order. A static-import spec reports its
 * failing `file:line:col` INSIDE the anonymous eval wrapper (the `let x =
 * require…` line), so that on-disk frame wins over the wrapper's own
 * `<anonymous>:N:C`. Specs loaded without a bundle keep their file frames only.
 */
export declare function stackFrameCandidates(stack: string, specSourceUrl?: string): StackFrameLocation[];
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
export declare function parseStackFrame(stack: string | undefined, specSourceUrl?: string, wrapperLines?: number): StackFrameLocation | null;
/** Label to ask the server for when the stack frame is an anonymous bundle frame. */
export declare function sourceUrlLabel(stack: string): string | undefined;
/**
 * Request URL for the frame source. The spec is addressed by basename: the
 * server resolves it inside the specs dir (path-traversal guard lives there,
 * same discipline as `/api/run`). A bundle line is used as-is: esbuild keeps
 * the entry's own lines at their original numbers. Returns null for
 * non-test-author frames — those keep the plain stack line as honest
 * degradation.
 */
export declare function frameSourceUrl(location: StackFrameLocation, runSpec?: string): string | null;
/** One assertion record as the run history stores it (TR1 four-level model). */
export interface RunRecordTestLike {
    assertions?: Array<{
        passed?: boolean;
        assertion?: unknown;
        expected?: unknown;
        actual?: unknown;
    }>;
}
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
export declare function resolveSpecStack(error: {
    message?: unknown;
    stack?: unknown;
} | undefined, tests?: RunRecordTestLike[]): {
    stack: string;
    sourceUrl?: string;
} | null;
/**
 * Frame anatomy from a raw source window: `window` maps bundle/source lines
 * (1-based) to text. A bundle frame names the entry's own line (esbuild
 * preserves entry numbering); when it still lands on a blank line the
 * highlight snaps to the nearest non-blank one so it never points at nothing.
 */
export declare function frameFromWindow(location: StackFrameLocation, window: Array<{
    lineNo: number;
    text: string;
}>): CodeFrameLine | null;
export {};
//# sourceMappingURL=stack-frame.d.ts.map