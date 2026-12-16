import type { PageHandle } from './launcher.js';
/** Opt-in visual snapshot mode: `none` keeps the runner byte-identical to the pre-visual behavior. */
export type VisualMode = 'none' | 'write' | 'compare';
export interface VisualRunConfig {
    mode: VisualMode;
    /** YIQ per-pixel delta threshold forwarded to yiqPixelDiffWithSize (pixelmatch default 0.1). */
    threshold: number;
    /** Directory holding `<specBase>/<tag>.png` baselines (absolute after CLI resolution). */
    baselineDir: string;
}
export declare const VISUAL_MODES: VisualMode[];
interface ResolveVisualConfigInput {
    flag?: VisualMode;
    thresholdFlag?: number;
    baselineDirFlag?: string;
    env?: Record<string, string | undefined>;
}
/** CLI flags win over FTS_VISUAL / FTS_VISUAL_THRESHOLD / FTS_VISUAL_BASELINE_DIR env; default none. */
export declare function resolveVisualConfig(input?: ResolveVisualConfigInput): VisualRunConfig;
/** `<baselineDir>/<specBase>/<tag>.png`; specBase sanitized like failure artifacts. */
export declare function baselineFilePath(baselineDir: string, specName: string, tag: string): string;
/**
 * In-page PNG→RGBA decode for both baseline and current captures. The decode
 * body mirrors `decodeImageBytesToRgba` (nop-debugger capture/screenshot.ts,
 * "for visual diff"): Image + drawImage + getImageData at natural size, RGBA
 * re-encoded base64 so the heavy pixel buffer crosses the CDP boundary
 * compactly. That helper is a browser-module export not reachable from the
 * package surface, so the page expression carries the equivalent logic.
 */
export declare function buildVisualDecodeExpression(imagesBase64: string[]): string;
/** Render the YIQ diff mask over the baseline pixels as a visible red-overlay PNG (failure artifact only). */
export declare function buildDiffRenderExpression(input: {
    width: number;
    height: number;
    baseRgbaBase64: string;
    maskBase64: string;
}): string;
/** Base64 of raw RGBA bytes (in-page btoa output) → diff-ready Uint8ClampedArray. */
export declare function rgbaFromBase64(raw: string): Uint8ClampedArray;
/** Uint8ClampedArray RGBA → base64 (test/seed helper for synthetic pixel arrays). */
export declare function rgbaToBase64(pixels: Uint8ClampedArray): string;
export declare function maskToBase64(mask: Uint8Array): string;
interface VisualExpectParams {
    tag?: unknown;
    threshold?: unknown;
    maxDiffRatio?: unknown;
    ignoreRegions?: unknown;
    fullPage?: unknown;
}
export interface VisualExpectSpecContext {
    specName: string;
    captureDir?: string;
    visual?: VisualRunConfig;
    registerVisualArtifact?: (name: string) => void;
}
/**
 * Runner-side executor behind `ft.expectVisualSnapshot` (`bridge.visualExpect`):
 * captures real CDP pixels (Page.captureScreenshot, format png), then write →
 * baseline file, compare → in-page RGBA decode + runner-side YIQ diff via
 * yiqPixelDiffWithSize. Compare failures write actual/diff artifacts into the
 * capture dir and register them on the spec's failure-boundary artifact list.
 */
export declare function handleVisualExpect(page: PageHandle, params: VisualExpectParams, specContext: VisualExpectSpecContext): Promise<Record<string, unknown>>;
export {};
//# sourceMappingURL=visual-snapshot.d.ts.map