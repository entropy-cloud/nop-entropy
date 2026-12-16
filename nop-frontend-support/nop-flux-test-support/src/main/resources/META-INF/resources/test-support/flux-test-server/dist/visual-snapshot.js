import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { FluxTestError } from './errors.js';
import { sanitizeSpecBase } from './artifacts.js';
import { yiqPixelDiffWithSize } from '@nop-chaos/nop-debugger/visual-diff';
const DEFAULT_VISUAL_THRESHOLD = 0.1;
const DEFAULT_VISUAL_BASELINE_DIR = 'tests/e2e/__snapshots__/visual';
export const VISUAL_MODES = ['none', 'write', 'compare'];
/** CLI flags win over FTS_VISUAL / FTS_VISUAL_THRESHOLD / FTS_VISUAL_BASELINE_DIR env; default none. */
export function resolveVisualConfig(input = {}) {
    const env = input.env ?? {};
    const envRaw = env.FTS_VISUAL;
    const envMode = envRaw === 'none' || envRaw === 'write' || envRaw === 'compare' ? envRaw : 'none';
    const mode = input.flag ?? envMode;
    const rawThreshold = input.thresholdFlag ?? parseEnvNumber(env.FTS_VISUAL_THRESHOLD) ?? DEFAULT_VISUAL_THRESHOLD;
    const threshold = Number.isFinite(rawThreshold) && rawThreshold >= 0 ? rawThreshold : DEFAULT_VISUAL_THRESHOLD;
    const baselineDir = path.resolve(input.baselineDirFlag ?? env.FTS_VISUAL_BASELINE_DIR ?? DEFAULT_VISUAL_BASELINE_DIR);
    return { mode, threshold, baselineDir };
}
function parseEnvNumber(raw) {
    if (raw === undefined || raw === '')
        return undefined;
    const parsed = Number(raw);
    return Number.isFinite(parsed) ? parsed : undefined;
}
/** `<baselineDir>/<specBase>/<tag>.png`; specBase sanitized like failure artifacts. */
export function baselineFilePath(baselineDir, specName, tag) {
    return path.join(baselineDir, sanitizeSpecBase(specName), `${sanitizeVisualTag(tag)}.png`);
}
function sanitizeVisualTag(raw) {
    const clean = raw.replace(/[^A-Za-z0-9._-]+/g, '-').replace(/^\.+/, '');
    if (!clean)
        throw new FluxTestError('bridge-invalid-params', 'visual snapshot tag resolves to empty');
    return clean;
}
function parseIgnoreRects(raw) {
    if (!Array.isArray(raw))
        return [];
    const rects = [];
    for (const entry of raw) {
        const x = Number(entry?.x);
        const y = Number(entry?.y);
        const width = Number(entry?.width);
        const height = Number(entry?.height);
        if (Number.isFinite(x) && Number.isFinite(y) &&
            Number.isFinite(width) && Number.isFinite(height) &&
            width > 0 && height > 0) {
            rects.push({ x, y, width, height });
        }
    }
    return rects;
}
/**
 * In-page PNG→RGBA decode for both baseline and current captures. The decode
 * body mirrors `decodeImageBytesToRgba` (nop-debugger capture/screenshot.ts,
 * "for visual diff"): Image + drawImage + getImageData at natural size, RGBA
 * re-encoded base64 so the heavy pixel buffer crosses the CDP boundary
 * compactly. That helper is a browser-module export not reachable from the
 * package surface, so the page expression carries the equivalent logic.
 */
export function buildVisualDecodeExpression(imagesBase64) {
    return `(() => {
  const decodeOne = (b64) => new Promise((resolve, reject) => {
    const image = new Image();
    image.onload = () => {
      try {
        const canvas = document.createElement('canvas');
        canvas.width = image.naturalWidth;
        canvas.height = image.naturalHeight;
        const context = canvas.getContext('2d');
        if (!context) { reject(new Error('canvas-unavailable: 2d context unavailable')); return; }
        context.drawImage(image, 0, 0);
        const data = context.getImageData(0, 0, canvas.width, canvas.height).data;
        let binary = '';
        const chunk = 0x8000;
        for (let i = 0; i < data.length; i += chunk) {
          binary += String.fromCharCode.apply(null, data.subarray(i, i + chunk));
        }
        resolve({ width: canvas.width, height: canvas.height, rgba: btoa(binary) });
      } catch (error) { reject(new Error('visual-decode-failed', { cause: error })); }
    };
    image.onerror = () => reject(new Error('decode-failed: image failed to decode'));
    image.src = 'data:image/png;base64,' + b64;
  });
  return Promise.all(${JSON.stringify(imagesBase64)}.map(decodeOne));
})()`;
}
/** Render the YIQ diff mask over the baseline pixels as a visible red-overlay PNG (failure artifact only). */
export function buildDiffRenderExpression(input) {
    return `(() => {
  const bytesFromBase64 = (b64) => Uint8Array.from(atob(b64), (c) => c.charCodeAt(0));
  const base = bytesFromBase64(${JSON.stringify(input.baseRgbaBase64)});
  const mask = bytesFromBase64(${JSON.stringify(input.maskBase64)});
  const canvas = document.createElement('canvas');
  canvas.width = ${input.width};
  canvas.height = ${input.height};
  const context = canvas.getContext('2d');
  if (!context) throw new Error('canvas-unavailable: 2d context unavailable');
  const imageData = context.createImageData(${input.width}, ${input.height});
  imageData.data.set(base);
  for (let i = 0; i < mask.length; i++) {
    if (!mask[i]) continue;
    const offset = i * 4;
    imageData.data[offset] = 255;
    imageData.data[offset + 1] = 0;
    imageData.data[offset + 2] = 0;
    imageData.data[offset + 3] = 255;
  }
  context.putImageData(imageData, 0, 0);
  const dataUrl = canvas.toDataURL('image/png');
  return dataUrl.slice(dataUrl.indexOf(',') + 1);
})()`;
}
/** Base64 of raw RGBA bytes (in-page btoa output) → diff-ready Uint8ClampedArray. */
export function rgbaFromBase64(raw) {
    return Uint8ClampedArray.from(Buffer.from(raw, 'base64'));
}
/** Uint8ClampedArray RGBA → base64 (test/seed helper for synthetic pixel arrays). */
export function rgbaToBase64(pixels) {
    return Buffer.from(pixels.buffer, pixels.byteOffset, pixels.byteLength).toString('base64');
}
export function maskToBase64(mask) {
    return Buffer.from(mask).toString('base64');
}
const VISUAL_SHOT_TIMEOUT_MS = 10_000;
const VISUAL_EVAL_TIMEOUT_MS = 30_000;
/**
 * Runner-side executor behind `ft.expectVisualSnapshot` (`bridge.visualExpect`):
 * captures real CDP pixels (Page.captureScreenshot, format png), then write →
 * baseline file, compare → in-page RGBA decode + runner-side YIQ diff via
 * yiqPixelDiffWithSize. Compare failures write actual/diff artifacts into the
 * capture dir and register them on the spec's failure-boundary artifact list.
 */
export async function handleVisualExpect(page, params, specContext) {
    const visual = specContext.visual;
    if (!visual || visual.mode === 'none') {
        return { ok: true, skipped: true };
    }
    if (typeof params.tag !== 'string' || !params.tag.trim()) {
        throw new FluxTestError('bridge-invalid-params', 'bridge.visualExpect requires a tag string');
    }
    const tag = sanitizeVisualTag(params.tag.trim());
    const png = await page.screenshot({
        ...(params.fullPage === true ? { fullPage: true } : {}),
        timeoutMs: VISUAL_SHOT_TIMEOUT_MS,
    });
    if (visual.mode === 'write') {
        const file = baselineFilePath(visual.baselineDir, specContext.specName, tag);
        mkdirSync(path.dirname(file), { recursive: true });
        writeFileSync(file, png);
        return { ok: true, mode: 'write', path: file, bytes: png.length };
    }
    const baselinePath = baselineFilePath(visual.baselineDir, specContext.specName, tag);
    if (!existsSync(baselinePath)) {
        throw new FluxTestError('bridge-invalid-params', `visual baseline missing: ${baselinePath} — re-record with flux-test --visual write (baselines are explicit: compare never auto-writes)`);
    }
    const baselineBytes = readFileSync(baselinePath);
    const decoded = (await page.evaluate(buildVisualDecodeExpression([baselineBytes.toString('base64'), png.toString('base64')]), VISUAL_EVAL_TIMEOUT_MS));
    if (!Array.isArray(decoded) || decoded.length !== 2) {
        throw new FluxTestError('bridge-invalid-params', 'visual decode returned unexpected shape');
    }
    const [baselineDecoded, currentDecoded] = decoded;
    if (!baselineDecoded || !currentDecoded ||
        baselineDecoded.width !== currentDecoded.width ||
        baselineDecoded.height !== currentDecoded.height) {
        throw new FluxTestError('bridge-invalid-params', `visual size mismatch: baseline ${baselineDecoded?.width}x${baselineDecoded?.height} vs current ${currentDecoded?.width}x${currentDecoded?.height} (keep viewport constant between write and compare)`);
    }
    const width = currentDecoded.width;
    const height = currentDecoded.height;
    const threshold = Number.isFinite(Number(params.threshold))
        ? Number(params.threshold)
        : visual.threshold;
    const maxDiffRatioRaw = Number(params.maxDiffRatio);
    const maxDiffRatio = Number.isFinite(maxDiffRatioRaw) && maxDiffRatioRaw >= 0 ? maxDiffRatioRaw : 0;
    const ignoreRects = parseIgnoreRects(params.ignoreRegions);
    const { diffRatio, diffMask } = yiqPixelDiffWithSize(rgbaFromBase64(currentDecoded.rgba), rgbaFromBase64(baselineDecoded.rgba), width, height, { threshold, ignoreRects });
    if (diffRatio > maxDiffRatio) {
        const artifactDir = specContext.captureDir;
        if (!artifactDir) {
            throw new FluxTestError('bridge-invalid-params', `visual snapshot mismatch: spec=${specContext.specName} tag=${tag} diffRatio=${diffRatio.toFixed(6)} > maxDiffRatio=${maxDiffRatio} (no captureDir for artifacts)`);
        }
        let diffBase64 = '';
        let diffRenderFailure;
        try {
            diffBase64 = (await page.evaluate(buildDiffRenderExpression({
                width,
                height,
                baseRgbaBase64: baselineDecoded.rgba,
                maskBase64: maskToBase64(diffMask),
            }), VISUAL_EVAL_TIMEOUT_MS));
        }
        catch (error) {
            // diff render is best-effort; the mismatch verdict stands without it
            diffRenderFailure = { cause: error instanceof Error ? error.message : String(error) };
        }
        let artifactFailure;
        const actualName = `${sanitizeSpecBase(specContext.specName)}.visual-${tag}.actual.png`;
        const diffName = `${sanitizeSpecBase(specContext.specName)}.visual-${tag}.diff.png`;
        try {
            mkdirSync(artifactDir, { recursive: true });
            writeFileSync(path.join(artifactDir, actualName), png);
            if (diffBase64)
                writeFileSync(path.join(artifactDir, diffName), Buffer.from(diffBase64, 'base64'));
            specContext.registerVisualArtifact?.(actualName);
            if (diffBase64)
                specContext.registerVisualArtifact?.(diffName);
        }
        catch (writeError) {
            // artifact write is best-effort; the mismatch verdict stands without it
            artifactFailure = { cause: writeError instanceof Error ? writeError.message : String(writeError) };
        }
        throw new FluxTestError('bridge-invalid-params', `visual snapshot mismatch: spec=${specContext.specName} tag=${tag} diffRatio=${diffRatio.toFixed(6)} > maxDiffRatio=${maxDiffRatio} baseline=${baselinePath}; actual/diff artifacts in ${artifactDir} — update the baseline with --visual write if the change is intentional`, {
            ...(diffRenderFailure ?? {}),
            ...(artifactFailure ?? {}),
        });
    }
    return { ok: true, mode: 'compare', pass: true, diffRatio, baselinePath, threshold };
}
