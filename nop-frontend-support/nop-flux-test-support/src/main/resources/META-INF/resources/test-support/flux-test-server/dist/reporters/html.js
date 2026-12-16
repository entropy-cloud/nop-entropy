import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { DEFAULT_FLAKE_WINDOW } from '../flake-stats.js';
import { renderViewerMarkup } from './viewer/prerender.js';
import { buildTraceView } from './viewer/trace-view.js';
import { deriveTags, } from './viewer/types.js';
/**
 * `html` reporter (TR4): generates a static self-contained report directory —
 * `index.html` (prerendered viewer app + inline bundle + inline compiled CSS
 * + embedded `window.__FLUX_REPORT__` JSON, Playwright HTML-report shape) plus
 * an `artifacts/` subtree of copied TR2 failure artifacts for local viewing.
 * Sharing uses the separate projected reporter; this directory has raw data.
 *
 * Interface deviation (Decision, recorded in the TR4 plan): the reporter
 * interface v1 declares "no IO of its own" with `files[]` string outputs. The
 * html report is a multi-file tree with binary artifacts (PNG screenshots),
 * which do not survive the `content: string` channel without a
 * lossy base64 round-trip through the CLI — so this reporter performs its own
 * directory IO. Every other reporter stays pure; the deviation is local to
 * `html` and covered by the html reporter tests.
 */
const INLINE_CONSOLE_CAP = 300;
const INLINE_NETWORK_CAP = 300;
const INLINE_PROBE_CAP = 50;
const CODE_FRAME_CONTEXT_LINES = 4;
const CODE_FRAME_DISCLAIMER = 'code frame 映射自 bundled 代码执行栈，行号可能有偏移（sourcemap 无损映射为已登记 Deferred）';
function toViewerTest(test) {
    return {
        title: test.title,
        status: test.status,
        durationMs: test.durationMs,
        ...(test.error ? { error: { message: test.error.message, ...(test.error.stack ? { stack: test.error.stack } : {}) } } : {}),
        assertions: (test.assertions ?? []).map((assertion) => ({
            channel: assertion.channel,
            assertion: assertion.assertion,
            passed: assertion.passed,
            ...(assertion.expected !== undefined ? { expected: assertion.expected } : {}),
            ...(assertion.actual !== undefined ? { actual: assertion.actual } : {}),
            ...(assertion.durationMs !== undefined ? { durationMs: assertion.durationMs } : {}),
            ...(assertion.message !== undefined ? { message: assertion.message } : {}),
            ...(assertion.semantic !== undefined ? { semantic: assertion.semantic } : {}),
            ...(assertion.commandSeq !== undefined ? { commandSeq: assertion.commandSeq } : {}),
        })),
        commands: (test.commands ?? []).map(function toNode(node) {
            return {
                id: node.id,
                ...(node.parentId !== undefined ? { parentId: node.parentId } : {}),
                kind: node.kind,
                summary: node.summary,
                ...(node.durationMs !== undefined ? { durationMs: node.durationMs } : {}),
                ...(node.nodeId !== undefined ? { nodeId: node.nodeId } : {}),
                ...(node.actionType !== undefined ? { actionType: node.actionType } : {}),
                ...(node.rendererType !== undefined ? { rendererType: node.rendererType } : {}),
                ...(node.path !== undefined ? { path: node.path } : {}),
                ...(node.detail !== undefined ? { detail: node.detail } : {}),
                ...(node.result !== undefined ? { result: node.result } : {}),
                ...(node.resultTruncated !== undefined ? { resultTruncated: node.resultTruncated } : {}),
                ...(node.status !== undefined ? { status: node.status } : {}),
                children: node.children.map(toNode),
            };
        }),
    };
}
/** Best-effort code frame: map a stack frame of the spec file back to source lines. */
export function buildCodeFrame(specName, error, specsDir) {
    if (!error?.stack || !specsDir)
        return undefined;
    const sourcePath = path.join(specsDir, specName);
    if (!existsSync(sourcePath))
        return undefined;
    const match = error.stack.match(new RegExp(`${specName.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}:([0-9]+):`));
    if (!match)
        return undefined;
    const errorLine = Number(match[1]);
    let lines;
    try {
        lines = readFileSync(sourcePath, 'utf8').split('\n');
    }
    catch {
        return undefined;
    }
    if (errorLine < 1 || errorLine > lines.length)
        return undefined;
    const startLine = Math.max(1, errorLine - CODE_FRAME_CONTEXT_LINES);
    const endLine = Math.min(lines.length, errorLine + CODE_FRAME_CONTEXT_LINES);
    const source = lines
        .slice(startLine - 1, endLine)
        .map((line, index) => `${String(startLine + index).padStart(4)} | ${line}`)
        .join('\n');
    return { source, startLine, errorLine, disclaimer: CODE_FRAME_DISCLAIMER };
}
function readJsonArtifact(file, sourceDir) {
    if (!file || !sourceDir)
        return null;
    const full = path.join(sourceDir, file);
    if (!existsSync(full))
        return null;
    try {
        const parsed = JSON.parse(readFileSync(full, 'utf8'));
        return { entries: Array.isArray(parsed.entries) ? parsed.entries : [], truncated: parsed.truncated === true };
    }
    catch {
        return null;
    }
}
function artifactPayload(file, sourceDir) {
    if (!file || !sourceDir)
        return undefined;
    const full = path.join(sourceDir, file);
    if (!existsSync(full))
        return undefined;
    // parse failures rethrow through to the caller's structured failure path
    return JSON.parse(readFileSync(full, 'utf8'));
}
/** WT11: inline probe snapshot projection (capped); absent/unparsable → undefined (honest absence). */
function readProbeSnapshot(file, sourceDir) {
    if (!file || !sourceDir)
        return undefined;
    const full = path.join(sourceDir, file);
    if (!existsSync(full))
        return undefined;
    try {
        const parsed = JSON.parse(readFileSync(full, 'utf8'));
        if (!Array.isArray(parsed.entries))
            return undefined;
        return parsed.entries
            .filter((entry) => entry !== null && typeof entry === 'object')
            .slice(0, INLINE_PROBE_CAP)
            .map((entry) => ({
            method: typeof entry.method === 'string' ? entry.method : 'unknown',
            ...(entry.params && typeof entry.params === 'object' ? { params: entry.params } : {}),
            state: entry.state === 'ok' ? 'ok' : 'error',
            ...(entry.result !== undefined ? { result: entry.result } : {}),
            ...(typeof entry.error === 'string' ? { error: entry.error } : {}),
        }));
    }
    catch {
        return undefined;
    }
}
/** WT3 delivery-round fix: structured failure path for unreadable trace session
 * payloads — registers the artifact as missing and degrades to the honest
 * absent note (rethrow-through from artifactPayload lands here). */
function setTraceArtifactFailure(missing, file, error) {
    missing.push(`artifacts/${file}`);
    return { origin: 0, anchors: [], checkpoints: [], inputs: [], frames: [], absentNote: `trace 数据解析失败：artifacts/${file}（${error instanceof Error ? error.message : String(error)}）` };
}
/** WT3: light trace view from the trace session payload; absent session data
 * (success spec / no recorder arm / missing file) gets the honest absent note. */
function readTraceView(file, sourceDir, status) {
    if (!file || !sourceDir) {
        if (status !== 'failed' && status !== 'timeout')
            return { origin: 0, anchors: [], checkpoints: [], inputs: [], frames: [], absentNote: '本 spec 无 trace 数据（仅失败/超时 spec 采集）' };
        return { origin: 0, anchors: [], checkpoints: [], inputs: [], frames: [], absentNote: '本 spec 无 trace 数据（内核录制臂未生效或 trace 落盘缺席）' };
    }
    const view = buildTraceView(artifactPayload(file, sourceDir));
    if (view)
        return view;
    return { origin: 0, anchors: [], checkpoints: [], inputs: [], frames: [], absentNote: `trace 数据缺失：artifacts/${file}` };
}
function toViewerSpec(result, runsDir, specsDir, flakeStat) {
    const artifacts = result.artifacts ?? {};
    const missingArtifacts = [];
    const hasArtifactFile = (file) => file !== undefined && existsSync(path.join(runsDir ?? '', file));
    const panelConsole = readJsonArtifact(artifacts.console, runsDir);
    const panelNetwork = readJsonArtifact(artifacts.network, runsDir);
    const consoleEntries = (panelConsole?.entries ?? []).slice(0, INLINE_CONSOLE_CAP);
    const networkEntries = (panelNetwork?.entries ?? []).slice(0, INLINE_NETWORK_CAP);
    let trace;
    try {
        trace = readTraceView(artifacts.session, runsDir, result.status);
    }
    catch (err) {
        trace = artifacts.session ? setTraceArtifactFailure(missingArtifacts, artifacts.session, err) : readTraceView(undefined, undefined, result.status);
    }
    const probeSnapshot = readProbeSnapshot(artifacts.probe, runsDir);
    return {
        spec: result.spec,
        status: result.status,
        durationMs: result.durationMs,
        ...(result.error ? { error: { message: result.error.message, ...(result.error.stack ? { stack: result.error.stack } : {}) } } : {}),
        ...(buildCodeFrame(result.spec, result.error, specsDir) ? { codeFrame: buildCodeFrame(result.spec, result.error, specsDir) } : {}),
        ...(result.assertions ? { assertions: result.assertions } : {}),
        ...(result.kernelAttach ? { kernelAttach: result.kernelAttach } : {}),
        tests: (result.tests ?? []).map(toViewerTest),
        tags: deriveTags(result.spec, result.status, flakeStat),
        ...(artifacts.screenshot ? { screenshot: artifacts.screenshot, ...(hasArtifactFile(artifacts.screenshot) ? {} : { screenshotMissing: true }) } : {}),
        ...(artifacts.video ? { video: artifacts.video, ...(hasArtifactFile(artifacts.video) ? {} : { videoMissing: true }) } : {}),
        console: consoleEntries,
        ...(panelConsole && (panelConsole.truncated || (panelConsole.entries?.length ?? 0) > INLINE_CONSOLE_CAP) ? { consoleTruncated: true } : {}),
        network: networkEntries,
        ...(panelNetwork && (panelNetwork.truncated || (panelNetwork.entries?.length ?? 0) > INLINE_NETWORK_CAP) ? { networkTruncated: true } : {}),
        ...(result.diagnostics?.replayUrl ? { replayUrl: result.diagnostics.replayUrl } : {}),
        ...(result.diagnostics?.replay ? { replay: result.diagnostics.replay } : {}),
        ...(!result.diagnostics?.replayUrl && (result.status === 'failed' || result.status === 'timeout')
            ? { replayNote: 'replayUrl 缺席：本次运行无 console 服务承载（CLI 直跑），回放入口未生成' }
            : {}),
        ...(trace ? { trace } : {}),
        ...(probeSnapshot ? { probeSnapshot } : {}),
        missingArtifacts,
    };
}
export function buildViewerReport(summary, options = {}) {
    const now = options.now ?? (() => new Date());
    const flakeBySpec = options.flakeStats ? new Map(options.flakeStats.map((s) => [s.spec, s])) : null;
    const specs = summary.results.map((result) => toViewerSpec(result, summary.runsDir, options.specsDir, flakeBySpec?.get(result.spec)));
    for (let i = 0; i < summary.results.length; i++) {
        const artifacts = summary.results[i].artifacts;
        if (!artifacts)
            continue;
        const spec = specs[i];
        for (const file of [artifacts.screenshot, artifacts.console, artifacts.network, artifacts.video, artifacts.session, artifacts.probe, ...(artifacts.frames ?? []), ...(artifacts.domSnapshots ?? []), ...(artifacts.axTrees ?? []), ...(artifacts.mutationFrames ?? []), ...(artifacts.forcedFrames ?? [])]) {
            if (file && !existsSync(path.join(summary.runsDir ?? '', file)))
                spec.missingArtifacts.push(file);
        }
    }
    const hasHistory = options.flakeStats !== undefined || options.trend !== undefined;
    return {
        ...(summary.runId !== undefined ? { runId: summary.runId } : {}),
        generatedAt: now().toISOString(),
        total: summary.results.length,
        passed: summary.passed,
        failed: summary.failed,
        exitCode: summary.exitCode,
        durationMs: summary.results.reduce((acc, r) => acc + r.durationMs, 0),
        ...(summary.unattributedExceptions !== undefined ? { unattributedExceptions: summary.unattributedExceptions } : {}),
        specs,
        ...(hasHistory
            ? {
                history: {
                    window: options.historyWindow ?? options.trend?.window ?? DEFAULT_FLAKE_WINDOW,
                    ...(options.flakeStats !== undefined ? { flakes: options.flakeStats } : {}),
                    ...(options.trend !== undefined ? { trend: options.trend } : {}),
                },
            }
            : {}),
    };
}
/** `</`-safe JSON embedding: escape every `<` so error text cannot break out of the script block. */
export function sanitizeEmbeddedJson(json) {
    return json.replace(/</g, '\\u003c');
}
function readViewerBundle(distDir) {
    const base = distDir ?? path.join(path.dirname(fileURLToPath(import.meta.url)), '..', '..', 'dist');
    const bundlePath = path.join(base, 'report-viewer-bundle.js');
    const cssPath = path.join(base, 'report-viewer.css');
    if (!existsSync(bundlePath) || !existsSync(cssPath)) {
        throw new Error('flux-test html reporter: viewer bundle missing — run `pnpm --filter @nop-chaos/flux-test-server build` first');
    }
    return { bundle: readFileSync(bundlePath, 'utf8'), css: readFileSync(cssPath, 'utf8') };
}
/** `</script` inside the inline bundle would close the tag early; escape it inside JS string literals. */
function sanitizeInlineBundle(bundle) {
    return bundle.replace(/<\/script/gi, '<\\/script');
}
const HTML_ENTITIES = { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' };
function escapeHtml(value) {
    return value.replace(/[&<>"']/g, (ch) => HTML_ENTITIES[ch]);
}
function renderIndexHtml(report, assets) {
    const markup = renderViewerMarkup(report);
    const json = sanitizeEmbeddedJson(JSON.stringify(report));
    return `<!doctype html>
<html lang="zh-CN">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Flux Test Report${report.runId ? ` — ${escapeHtml(report.runId)}` : ''}</title>
<style>${assets.css}</style>
</head>
<body>
<div id="root">${markup}</div>
<script>window.__FLUX_REPORT__ = ${json};</script>
<script>${sanitizeInlineBundle(assets.bundle)}</script>
</body>
</html>`;
}
export function createHtmlReporter(options) {
    return {
        name: 'html',
        report: (summary) => {
            const started = Date.now();
            const report = buildViewerReport(summary, {
                specsDir: options.specsDir,
                now: options.now,
                ...(options.flakeStats !== undefined ? { flakeStats: options.flakeStats } : {}),
                ...(options.trend !== undefined ? { trend: options.trend } : {}),
                ...(options.historyWindow !== undefined ? { historyWindow: options.historyWindow } : {}),
            });
            const assets = readViewerBundle(options.distDir);
            const indexHtml = renderIndexHtml(report, assets);
            const outDir = options.dir;
            mkdirSync(path.join(outDir, 'artifacts'), { recursive: true });
            writeFileSync(path.join(outDir, 'index.html'), indexHtml);
            // copy artifacts with missing-file honesty: referenced-but-absent files
            // stay listed in missingArtifacts and are not fabricated on disk.
            let copied = 0;
            for (const result of summary.results) {
                for (const file of [result.artifacts?.screenshot, result.artifacts?.console, result.artifacts?.network, result.artifacts?.video, result.artifacts?.session, result.artifacts?.probe, ...(result.artifacts?.frames ?? []), ...(result.artifacts?.domSnapshots ?? []), ...(result.artifacts?.axTrees ?? []), ...(result.artifacts?.mutationFrames ?? []), ...(result.artifacts?.forcedFrames ?? [])]) {
                    if (!file || !summary.runsDir)
                        continue;
                    const source = path.join(summary.runsDir, file);
                    if (!existsSync(source))
                        continue;
                    const bytes = readFileSync(source);
                    writeFileSync(path.join(outDir, 'artifacts', path.basename(file)), bytes);
                    copied += 1;
                }
            }
            const elapsed = Date.now() - started;
            return {
                stdout: `local-only html report: ${path.resolve(outDir)} (${summary.results.length} specs, ${copied} artifacts, ${elapsed}ms)`,
            };
        },
    };
}
