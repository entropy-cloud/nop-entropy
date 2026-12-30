/** Minimal structural view of the automation surface the driver binds to (`window.__NOP_DEBUGGER_API__`). */
export interface DebuggerApiView {
    readonly controllerId: string;
    readonly sessionId: string;
    getSnapshot(): unknown;
    /** ForestSnapshot scope data (scopeId -> data); the live V2 face for scope assertions. */
    getLatestSnapshotScopes?(): Record<string, Record<string, unknown>> | null;
    getStability?(): {
        stable: boolean;
        degraded?: boolean;
        counters: Record<string, number>;
    };
    getSnapshotAt?(epoch: number): unknown | null;
    getSnapshotEpochs?(): number[];
    waitFor?(predicate: unknown, options?: {
        timeoutMs?: number;
        intervalMs?: number;
        stableGate?: boolean;
    }): Promise<{
        ok: boolean;
        attempts: number;
        durationMs: number;
        lastError?: string;
    }>;
    waitForScopePath?(predicate: {
        scopeId?: string;
        path: string;
        op: 'eq' | 'ne' | 'truthy' | 'defined';
        value?: unknown;
    }, options?: {
        timeoutMs?: number;
        intervalMs?: number;
        stableGate?: boolean;
    }): Promise<{
        ok: boolean;
        attempts: number;
        durationMs: number;
        lastError?: string;
    }>;
    dispatch?(action: unknown, ctx?: Record<string, unknown>): Promise<unknown>;
    why?(cid: number): Promise<WhyReportView>;
    inspectByCid?(cid: number): InspectResultView | undefined;
    inspectByElement?(element: Element): InspectResultView | undefined;
    evaluateNodeExpression?(args: {
        cid: number;
        expression: string;
    }): {
        ok: boolean;
        value?: unknown;
        error?: string;
        usedScopeLabel?: string;
    };
    queryEvents?(query?: {
        kind?: string;
        limit?: number;
    }): DebugEventView[];
    getLatestErrors?(): Array<{
        id?: number;
        kind?: string;
        level?: string;
        summary?: string;
        message?: string;
    }>;
    screenshot?(options?: unknown): Promise<unknown>;
}
export interface WhyReportView {
    verdict: string;
    confidence: string;
    parts: Array<{
        category: string;
        verdict: string;
    }>;
    evidence: Array<{
        type: string;
        target: string;
        label: string;
    }>;
    screenshotTag?: string;
}
/** List cap per why-report section in the semantic attachment (plan TR6 Decision). */
export declare const WHY_SEMANTIC_LIST_CAP = 20;
/** Truncated WhyReportView summary carried inside a semantic attachment. */
export interface WhySemanticView {
    verdict: string;
    confidence: string;
    parts: Array<{
        category: string;
        verdict: string;
    }>;
    evidence: Array<{
        type: string;
        target: string;
        label: string;
    }>;
    screenshotTag?: string;
    /** Set when parts/evidence were capped at WHY_SEMANTIC_LIST_CAP. */
    truncated?: boolean;
}
/** TR6 structured evidence attached to a semantic assertion (expect.cid/why/scope). */
export interface AssertSemantic {
    /** Inspected component id (cid as passed to ft.expect.cid). */
    cid?: string | number;
    why?: WhySemanticView;
    /** Dotted scope path asserted by ft.expect.scope. */
    scopePath?: string;
    /** WT4 schema code frame captured in-page when a cid assertion resolves through inspectByCid. */
    schemaFrame?: SchemaFrameView;
}
/** WT4 cid→schema code frame (structural mirror of the kernel `NopSchemaFrameView`). */
export interface SchemaFrameView {
    cid: number;
    nodeId?: string;
    rendererType?: string;
    regionPath?: string;
    /** JSON of the hit node's schema, `$schemaFrameHit` marker injected (kernel-side cap 4000 chars). */
    schemaFragment?: string;
    /** Expression bindings on the hit node (`key: expr`), kernel-side cap 8. */
    bindings?: string[];
    truncated?: boolean;
}
export interface InspectResultView {
    cid: number;
    mounted: boolean;
    nodeId?: string;
    path?: string;
    rendererType?: string;
    metaSummary?: Record<string, unknown>;
    propsSummary?: Record<string, unknown>;
    scopeData?: Record<string, unknown>;
    /** Present when the kernel bridge (`getHandleDebugData(cid)`) covers this cid; honest absence otherwise. */
    schemaFrame?: SchemaFrameView;
}
export interface DebugEventView {
    seq: number;
    kind: string;
    timestamp: number;
    summary: string;
    cid?: number;
    status?: string;
}
export interface AssertCheck {
    passed: boolean;
    kind: string;
    actual: unknown;
    expected: unknown;
    because?: string;
    attempts?: number;
    /** Verdict latency (ms) measured around the check body (TR1 assertion-level model). */
    durationMs?: number;
    /** Reporting channel stamped by the call site: `ft.expect.*` vs `ft.expectWeb`. */
    channel?: 'expect' | 'expectWeb';
    /** TR6 structured kernel evidence (absent on non-semantic checks — byte-compatible). */
    semantic?: AssertSemantic;
}
/** Wire payload of the `assert.result` gateway event (TR1 contract). */
export interface AssertResultPayload {
    channel: 'expect' | 'expectWeb';
    /** Assertion name (AssertCheck.kind). */
    assertion: string;
    passed: boolean;
    expected?: string;
    actual?: string;
    durationMs?: number;
    /** Failure reason (AssertCheck.because). */
    message?: string;
    /** TR6 structured kernel evidence — passed through verbatim, not String()-summarized. */
    semantic?: AssertSemantic;
}
export interface WaitForPredicate {
    type: 'stability' | 'scope' | 'cid' | 'event';
    path?: string;
    op?: 'eq' | 'ne' | 'truthy' | 'defined';
    value?: unknown;
    cid?: string;
    kind?: string;
    stableGate?: boolean;
}
export interface WaitForResult {
    ok: boolean;
    attempts: number;
    durationMs: number;
    lastError?: string;
}
export interface LocatorOptions {
    timeoutMs?: number;
    intervalMs?: number;
    /** Post-query element filter (used by getByRole name matching). */
    predicate?: (element: Element) => boolean;
}
export interface TextLocatorOptions extends LocatorOptions {
    /** When true, require case-sensitive exact match on normalized text; default false (case-insensitive substring). */
    exact?: boolean;
}
export type BatchAssertionKind = 'toBeVisible' | 'toBeHidden' | 'toContainText' | 'toHaveText' | 'toHaveAttribute' | 'toHaveValue' | 'toHaveCount' | 'toBeEnabled' | 'toBeDisabled';
export interface BatchAssertionSpec {
    selector: string;
    kind: BatchAssertionKind;
    expected?: unknown;
    attribute?: string;
    not?: boolean;
    timeoutMs?: number;
    label?: string;
}
export interface BatchAssertionResult {
    index: number;
    selector: string;
    kind: BatchAssertionKind;
    not?: boolean;
    passed: boolean;
    skipped?: boolean;
    actual: unknown;
    expected?: unknown;
    durationMs: number;
    message?: string;
}
export interface BoundingBox {
    x: number;
    y: number;
    width: number;
    height: number;
}
export interface Locator {
    click(options?: LocatorOptions): Promise<void>;
    dblclick(options?: LocatorOptions): Promise<void>;
    fill(text: string, options?: LocatorOptions): Promise<void>;
    type(text: string, options?: LocatorOptions): Promise<void>;
    press(key: string, options?: LocatorOptions): Promise<void>;
    hover(options?: LocatorOptions): Promise<void>;
    text(options?: LocatorOptions): Promise<string>;
    innerHTML(options?: LocatorOptions): Promise<string>;
    attr(name: string, options?: LocatorOptions): Promise<string | null>;
    isVisible(options?: LocatorOptions): Promise<boolean>;
    isEnabled(options?: LocatorOptions): Promise<boolean>;
    count(): Promise<number>;
    nth(index: number): Locator;
    first(): Locator;
    last(): Locator;
    /** Descendant combinator: `locator('ul').locator('li')` ≙ selector `ul li`. */
    locator(selector: string): Locator;
    boundingBox(options?: LocatorOptions): Promise<BoundingBox>;
    /** Native input/textarea/select value (Playwright `inputValue()` equivalent). */
    inputValue(options?: LocatorOptions): Promise<string>;
    selectOption(values: string | string[], options?: LocatorOptions): Promise<void>;
    check(options?: LocatorOptions): Promise<void>;
    uncheck(options?: LocatorOptions): Promise<void>;
    waitFor(state: 'visible' | 'hidden' | 'attached', options?: LocatorOptions): Promise<void>;
}
export interface WebExpectNotify {
    (result: {
        passed: boolean;
        kind: string;
        actual: unknown;
        expected: unknown;
        durationMs?: number;
        channel?: 'expect' | 'expectWeb';
    }): void;
}
export interface WebLocatorExpectation {
    toBeVisible(options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toBeHidden(options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toContainText(expected: string, options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toHaveText(expected: string, options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toHaveAttribute(name: string, expected?: string, options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toHaveValue(expected: string, options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toHaveCount(expected: number, options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toBeEnabled(options?: {
        timeoutMs?: number;
    }): Promise<void>;
    toBeDisabled(options?: {
        timeoutMs?: number;
    }): Promise<void>;
    not: Omit<WebLocatorExpectation, 'not'>;
}
export interface WebExpectApi {
    (locator: Locator): WebLocatorExpectation;
}
export interface KeyboardApi {
    press(chord: string): Promise<void>;
    type(text: string): Promise<void>;
    down(key: string): Promise<void>;
    up(key: string): Promise<void>;
    readonly lastSynthetic: boolean;
}
export interface MouseApi {
    move(x: number, y: number): Promise<void>;
    down(): Promise<void>;
    up(): Promise<void>;
    click(x: number, y: number, options?: {
        button?: 'left' | 'right';
    }): Promise<void>;
    wheel(deltaX: number, deltaY: number): Promise<void>;
}
export interface ExpectApi {
    cid(id: string | number): CidExpectation;
    why(id: string | number): WhyExpectation;
    meta(id: string | number, expected: Record<string, unknown>): Promise<AssertCheck>;
    prop(id: string | number, name: string, expected: unknown): Promise<AssertCheck>;
    scope(path: string): ScopeExpectation;
    event(name: string): EventExpectation;
    snapshotPath(path: string): SnapshotPathExpectation;
}
export interface CidExpectation {
    meta(expected: Record<string, unknown>): Promise<AssertCheck>;
    prop(name: string, expected: unknown): Promise<AssertCheck>;
    rendered(): Promise<AssertCheck>;
    /** Semantic visibility from kernel meta data (`metaSummary.visible`, falling back to mount state). */
    visible(): Promise<AssertCheck>;
    /** Semantic invisibility — the mirror of `visible()`. */
    hidden(): Promise<AssertCheck>;
    not: {
        rendered(options?: {
            because?: string;
        }): Promise<AssertCheck>;
    };
}
/** Assertion view over the M4 `why(cid)` attribution report (five verdict families). */
export interface WhyExpectation {
    /** Assert the overall verdict string (e.g. `meta:disabled`, `not-rendered:region-inactive`). */
    verdict(expected: string, options?: {
        because?: string;
    }): Promise<AssertCheck>;
    /** Assert a part verdict by attribution category (meta / unrendered / reaction / data / ...). */
    part(category: string, expectedVerdict: string, options?: {
        because?: string;
    }): Promise<AssertCheck>;
    /** Assert that at least one evidence link of the given type is reachable. */
    evidenceType(type: string, options?: {
        because?: string;
    }): Promise<AssertCheck>;
}
export interface ScopeExpectation {
    toEqual(expected: unknown, options?: {
        timeoutMs?: number;
        intervalMs?: number;
        stableGate?: boolean;
    }): Promise<AssertCheck>;
}
export interface EventExpectation {
    ended(options?: {
        status?: string;
    }): Promise<AssertCheck>;
}
export interface SnapshotPathExpectation {
    writtenAtStep(step: number): Promise<AssertCheck>;
}
/** Test-case grouping frame payload for the `test.result` gateway event. */
export interface TestCasePayload {
    phase: 'start' | 'end';
    title: string;
    status?: 'passed' | 'failed';
    durationMs?: number;
    error?: {
        message: string;
        stack?: string;
    };
}
export interface ScreenshotOptions {
    tag?: string;
    cid?: string;
    format?: 'png' | 'webp';
    scale?: number;
    fullPage?: boolean;
    [key: string]: unknown;
}
/** Options for `ft.expectVisualSnapshot(tag, options)` (opt-in visual compare). */
interface VisualSnapshotOptions {
    /** Per-pixel YIQ delta threshold (default: runner's `--visual-threshold`, itself 0.1). */
    threshold?: number;
    /** Maximum accepted differing-pixel ratio; 0 (default) = any YIQ-diff pixel fails. */
    maxDiffRatio?: number;
    /** Image-coordinate rects whose pixel differences are ignored. */
    ignoreRegions?: Array<{
        x: number;
        y: number;
        width: number;
        height: number;
    }>;
    /** Capture beyond the viewport (CDP captureBeyondViewport). */
    fullPage?: boolean;
}
export interface FtGlobal {
    goto(url: string): Promise<void>;
    /**
     * Case-grouping primitive (TR1): registers a test title so the server can
     * attribute assertions to a case; frames flow over the gateway via the
     * installed `__fluxTestNotifyTestEvent` hook. A thrown error marks the case
     * failed and is rethrown (existing spec pass/fail semantics unchanged);
     * `ft.expect.*` verdicts never throw and only land in `assertions[]`.
     */
    test(name: string, fn: () => Promise<void> | void): Promise<void>;
    reload(): Promise<void>;
    byCid(id: string | number): InspectResultView | undefined;
    /**
     * Kernel semantic expression evaluation at a node's scope (V2
     * `evaluateNodeExpression`): numeric cid evaluates directly; string ids
     * resolve through the inspect surface first. Rejects on kernel `ok:false`.
     */
    evalNode(cid: string | number, expression: string): Promise<unknown>;
    dispatch(cid: string, action: unknown): Promise<unknown>;
    waitFor(predicate: WaitForPredicate, options?: {
        timeoutMs?: number;
        intervalMs?: number;
        stableGate?: boolean;
    }): Promise<WaitForResult>;
    scope<T = unknown>(path: string): T;
    snapshotAt(epoch: number): unknown;
    evaluate<T = unknown>(expression: string): Promise<T>;
    screenshot(options?: ScreenshotOptions): Promise<unknown>;
    /**
     * Opt-in visual snapshot assertion (three-state `--visual none|write|compare`).
     * mode=none: no-op — returns a skipped AssertCheck with zero capture IO.
     * mode=write: runner captures real CDP pixels and writes
     * `<baseline-dir>/<spec>/<tag>.png`.
     * mode=compare: runner diffs against the baseline (YIQ, threshold); mismatch
     * throws (actual/diff artifacts land in the failure-artifact dir).
     */
    expectVisualSnapshot(tag: string, options?: VisualSnapshotOptions): Promise<AssertCheck>;
    expect: ExpectApi;
    expectWeb(locator: Locator): WebLocatorExpectation;
    expectBatch(specs: BatchAssertionSpec[], options?: {
        mode?: 'all' | 'failFast';
        throwOnFailure?: boolean;
    }): Promise<BatchAssertionResult[]>;
    locator(selector: string, options?: LocatorOptions): Locator;
    getByTestId(testId: string, options?: LocatorOptions): Locator;
    /** Text locator with Playwright-aligned whitespace normalization and deepest-element matching. */
    getByText(text: string | RegExp, options?: TextLocatorOptions): Locator;
    /** Basic role locator: `[role=...]` (+ implicit heading/button roles) with accessible-name matching. */
    getByRole(role: string, options?: {
        name?: string | RegExp;
        level?: number;
    }): Locator;
    keyboard: KeyboardApi;
    mouse: MouseApi;
    setViewportSize(width: number, height: number): Promise<void>;
    /** Register a script to run before any page script on future navigations (bounce pattern: register → ft.goto). */
    addInitScript(source: string): Promise<void>;
    /** Grant browser permissions (Playwright names accepted: clipboard-read/clipboard-write via gateway CDP bridge). */
    grantPermissions(permissions: string[]): Promise<void>;
    /** Arm the download bridge, run `trigger`, then await the download's suggestedFilename. */
    waitForDownload(trigger?: () => Promise<void> | void): Promise<{
        suggestedFilename: string;
    }>;
    /** Kernel-tracked page errors (white-box: stricter than console error capture). */
    errors(): Array<{
        kind: string;
        message: string;
    }>;
    /** Set files on a file input (Playwright setInputFiles parity): local paths or buffer payloads, single or array. */
    setInputFiles(selector: string, files: string | FluxTestFilePayload | Array<string | FluxTestFilePayload>): Promise<void>;
    /** Override the page timezone (Playwright timezoneId parity): Emulation.setTimezoneOverride via the gateway CDP bridge. */
    setTimezone(timezoneId: string): Promise<void>;
    /** Real touch input: Input.dispatchTouchEvent sequences (real TouchEvents). */
    readonly touchscreen: TouchscreenApi;
    /** In-page axe-core analysis (AxeBuilder parity), injected by the runner — no @axe-core/playwright in the driver. */
    readonly axe: AxeApi;
    /** Fake clock (Playwright clock.setFixedTime parity): Date frozen, timers keep running. */
    readonly clock: ClockApi;
    /** Kernel test mode face (opt-in): active policy + surface/timer/animation traces. */
    readonly testMode: KernelTestModeView;
    readonly kernel: {
        attached: boolean;
        controllerId?: string;
        sessionId?: string;
    };
}
/** Upload payload: buffer-carrying file (path form is a plain string). */
export interface FluxTestFilePayload {
    name: string;
    mimeType?: string;
    /** Raw bytes (serialized base64 across the gateway). */
    buffer: Uint8Array;
}
export interface TouchscreenApi {
    tap(x: number, y: number): Promise<void>;
    drag(from: {
        x: number;
        y: number;
    }, to: {
        x: number;
        y: number;
    }, options?: {
        steps?: number;
    }): Promise<void>;
}
export interface AxeViolationSummary {
    id: string;
    impact: string | null;
    tags: string[];
    nodeCount: number;
    nodes: Array<{
        target: string[];
        html: string;
    }>;
}
export interface AxeRunSummary {
    violations: AxeViolationSummary[];
    passes: number;
    incomplete: number;
    inapplicable: number;
}
export interface AxeApi {
    run(options?: {
        withTags?: string[];
        withRules?: string[];
    }): Promise<AxeRunSummary>;
}
export interface ClockApi {
    /** Freeze Date at the given instant (timers keep running). */
    setFixedTime(time: number | string | Date): Promise<void>;
    /** Undo the takeover: real clock, real timers. */
    restore(): Promise<void>;
}
/** Kernel test mode policy shape (plan kernel-deterministic-test-mode Phase 1). */
export interface FtKernelTestPolicy {
    animationPolicy: 'auto' | 'finish-immediately';
    timerPolicy: 'native' | 'guarded';
}
/** One timeline entry of `window.__FLUX_SURFACE_TRACE__` (runtime open/close + overlay unmounts). */
export interface SurfaceTraceEventView {
    seq: number;
    kind: string;
    surfaceId?: string;
    surfaceKind?: string;
    surfaceSlot?: string;
    surfaceTestid?: string;
    t: number;
}
/** One entry of `window.__FLUX_TIMER_TRACE__` (guarded-timer fires and burst batches). */
export interface TimerTraceEntryView {
    seq: number;
    kind: 'timer-fire' | 'timer-late' | 'timer-burst';
    name?: string;
    delay?: number;
    callbacks?: Array<{
        name: string;
        delay: number;
        scheduledAt: number;
    }>;
    scheduledAt?: number;
    firedAt?: number;
    driftMs?: number;
}
/** Read-only kernel test mode face: active policy + per-run trace buffers. */
export interface KernelTestModeView {
    readonly policy: FtKernelTestPolicy;
    surfaceTrace(): SurfaceTraceEventView[];
    timerTrace(): TimerTraceEntryView[];
    /** Count of animations the finish-immediately scrubber has finished so far. */
    animationScrubs(): number;
}
export {};
//# sourceMappingURL=types.d.ts.map