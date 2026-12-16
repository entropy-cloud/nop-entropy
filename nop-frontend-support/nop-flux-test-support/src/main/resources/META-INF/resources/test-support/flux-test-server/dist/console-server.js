import { createServer } from 'node:http';
import { existsSync, readdirSync, readFileSync, statSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { CONSOLE_PEER_ID, TestGateway } from './gateway.js';
import { collectSpecFiles } from './spec-discovery.js';
import { runSpecs } from './runner.js';
import { applyRetention, listRunHistory, loadRecentRunRecords, persistRunHistory, readRunHistory, resolveBranch, resolveRunArtifact } from './run-history.js';
import { computeFlakeStats, computeTrend, DEFAULT_FLAKE_WINDOW } from './flake-stats.js';
const WATCH_DEBOUNCE_MS = 500;
const WATCH_POLL_INTERVAL_MS = 300;
const MAX_POST_BODY_BYTES = 64 * 1024;
function safeDecodeURIComponent(raw) {
    try {
        return decodeURIComponent(raw);
    }
    catch (err) {
        if (!(err instanceof URIError))
            throw err;
        return null;
    }
}
function sendJson(res, status, payload) {
    res.writeHead(status, { 'content-type': 'application/json' });
    res.end(JSON.stringify(payload));
}
/**
 * P1-MA2.2-004: bound POST body accumulation (64KB cap → 413 + socket destroy)
 * so a runaway client cannot OOM the long-lived console process, then hand the
 * collected body to the route handler.
 */
function readJsonBody(req, res, onBody) {
    let body = '';
    let bodyBytes = 0;
    let tooLarge = false;
    req.on('data', (chunk) => {
        if (tooLarge)
            return;
        bodyBytes += chunk.length;
        if (bodyBytes > MAX_POST_BODY_BYTES) {
            tooLarge = true;
            res.writeHead(413, { 'content-type': 'application/json' });
            res.end(JSON.stringify({ error: 'payload-too-large' }));
            req.destroy();
            return;
        }
        body += chunk.toString();
    });
    req.on('end', () => {
        if (tooLarge)
            return;
        onBody(body);
    });
}
// WT7: token definitions moved to the single shared source src/theme/tokens.css
// (compiled into the served console.css by build-console.mjs — light+dark
// blocks, `[data-mode='dark']` primary). The shell keeps only layout chrome
// and pins the initial mode to dark (console continuity; the in-app toggle
// overrides via the same attribute).
const CONSOLE_SHELL_CSS = `body { font-family: ui-sans-serif, system-ui; margin: 0; }
#root { display: flex; height: 100vh; }`;
const CONSOLE_HTML_SHELL = `<!doctype html>
<html data-mode="dark">
<head><meta charset="utf-8"><title>Flux Test Console</title>
<link rel="stylesheet" href="/__flux_test__/console.css">
<style>${CONSOLE_SHELL_CSS}</style></head>
<body><div id="root"></div><script src="/__flux_test__/console-bundle.js"></script></body>
</html>`;
/**
 * Console v1 host: HTTP server for the Console page + spec/run API, sharing
 * the WebSocket upgrade path with the gateway. Runs live in the CLI process.
 */
export async function startConsoleServer(options) {
    const gateway = options.gatewayOverride ?? new TestGateway();
    const server = createServer((req, res) => {
        const url = new URL(req.url ?? '/', 'http://127.0.0.1');
        if (url.pathname === '/__flux_test__' || url.pathname === '/__flux_test__/') {
            res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
            res.end(CONSOLE_HTML_SHELL);
            return;
        }
        if (url.pathname === '/__flux_test__/console-bundle.js') {
            const bundlePath = path.resolve(path.dirname(fileURLToPath(import.meta.url)), 'console-bundle.js');
            try {
                const js = readFileSync(bundlePath, 'utf8');
                res.writeHead(200, { 'content-type': 'text/javascript; charset=utf-8' });
                res.end(js);
            }
            catch {
                res.writeHead(500);
                res.end('console bundle missing — run `pnpm --filter @nop-chaos/flux-test-server build:console` first');
            }
            return;
        }
        if (url.pathname === '/__flux_test__/console.css') {
            // dist layout: css sits next to the compiled server; src layout (vitest):
            // fall back to the package dist/ output of build:console.
            const moduleDir = path.dirname(fileURLToPath(import.meta.url));
            const cssPath = [path.resolve(moduleDir, 'console.css'), path.resolve(moduleDir, '../dist/console.css')].find((candidate) => existsSync(candidate));
            if (!cssPath) {
                res.writeHead(500);
                res.end('console css missing — run `pnpm --filter @nop-chaos/flux-test-server build:console` first');
                return;
            }
            res.writeHead(200, { 'content-type': 'text/css; charset=utf-8' });
            res.end(readFileSync(cssPath, 'utf8'));
            return;
        }
        if (url.pathname === '/__flux_test__/api/specs' && req.method === 'GET') {
            res.writeHead(200, { 'content-type': 'application/json' });
            res.end(JSON.stringify({ specs: collectSpecFiles({ dir: options.specsDir }).map((full) => path.basename(full)) }));
            return;
        }
        if (url.pathname === '/__flux_test__/api/run' && req.method === 'POST') {
            readJsonBody(req, res, (body) => {
                let parsed;
                try {
                    parsed = JSON.parse(body || '{}');
                }
                catch {
                    res.writeHead(400, { 'content-type': 'application/json' });
                    res.end(JSON.stringify({ error: 'bad-json' }));
                    return;
                }
                const { spec } = parsed;
                // P1-MA1.5-001: same guard shape as /api/source — flat name only and
                // containment with a path.sep suffix, so sibling-prefix directories
                // (specsDir-evil) and nested traversal cannot reach the runner.
                const specsRoot = path.resolve(options.specsDir);
                const full = path.resolve(specsRoot, spec ?? '');
                if (!spec || spec !== path.basename(spec) || !full.startsWith(`${specsRoot}${path.sep}`)) {
                    res.writeHead(400, { 'content-type': 'application/json' });
                    res.end(JSON.stringify({ error: 'bad-spec' }));
                    return;
                }
                if (running) {
                    res.writeHead(409, { 'content-type': 'application/json' });
                    res.end(JSON.stringify({ error: 'run-in-progress' }));
                    return;
                }
                res.writeHead(202, { 'content-type': 'application/json' });
                res.end(JSON.stringify({ started: true }));
                void startRun(full).catch((err) => reportRunFailure(path.basename(full), err));
            });
            return;
        }
        if (url.pathname === '/__flux_test__/api/source' && req.method === 'GET') {
            // WT13 P2 console code frame: read-only source window for a spec file.
            // The basename resolves strictly inside specsDir (same guard shape as
            // /api/run: flat name + containment), so no arbitrary path is readable.
            const spec = url.searchParams.get('spec') ?? '';
            const line = Number(url.searchParams.get('line') ?? '0');
            const context = Number(url.searchParams.get('context') ?? '4');
            const specsRoot = path.resolve(options.specsDir);
            const full = path.resolve(specsRoot, spec);
            if (!spec || spec !== path.basename(spec) || !full.startsWith(`${specsRoot}${path.sep}`) || !Number.isFinite(line) || line <= 0) {
                res.writeHead(400, { 'content-type': 'application/json' });
                res.end(JSON.stringify({ error: 'bad-source-request' }));
                return;
            }
            let text;
            try {
                text = readFileSync(full, 'utf8');
            }
            catch {
                res.writeHead(404, { 'content-type': 'application/json' });
                res.end(JSON.stringify({ error: 'source-not-found' }));
                return;
            }
            const allLines = text.split('\n').map((entry) => entry.replace(/\r$/, ''));
            const span = Number.isFinite(context) && context >= 0 ? Math.min(context, 40) : 4;
            // A bundle frame can name a line past the file's end (the eval wrapper
            // adds one line, and esbuild's entry numbering drifts by the
            // banner/preamble). Clamp into the file instead of returning an empty
            // window, which the console would have to report as "unavailable".
            const target = Math.min(Math.max(1, line), Math.max(1, allLines.length));
            const startLine = Math.max(1, target - span);
            const endLine = Math.min(allLines.length, target + span);
            res.writeHead(200, { 'content-type': 'application/json' });
            res.end(JSON.stringify({ spec, line: target, requestedLine: line, startLine, endLine, totalLines: allLines.length, lines: allLines.slice(startLine - 1, endLine) }));
            return;
        }
        if (url.pathname === '/__flux_test__/api/runs' && req.method === 'GET') {
            res.writeHead(200, { 'content-type': 'application/json' });
            res.end(JSON.stringify({ runs: listRunHistory(options.runsDir) }));
            return;
        }
        if (url.pathname === '/__flux_test__/api/flakes' && req.method === 'GET') {
            const rawWindow = url.searchParams.get('window');
            let requestedWindow = DEFAULT_FLAKE_WINDOW;
            if (rawWindow !== null) {
                if (!/^\d+$/.test(rawWindow) || Number(rawWindow) < 1) {
                    res.writeHead(400, { 'content-type': 'application/json' });
                    res.end(JSON.stringify({ error: 'invalid-window', message: 'window must be a positive integer' }));
                    return;
                }
                requestedWindow = Number(rawWindow);
            }
            const { records, totalRuns } = loadRecentRunRecords(options.runsDir, requestedWindow);
            const effectiveWindow = totalRuns > 0 ? Math.min(requestedWindow, totalRuns) : requestedWindow;
            const flakes = computeFlakeStats(records, effectiveWindow);
            const trend = computeTrend(records, effectiveWindow);
            res.writeHead(200, { 'content-type': 'application/json' });
            res.end(JSON.stringify({
                window: effectiveWindow,
                requestedWindow,
                runsAnalyzed: records.length,
                totalRuns,
                flakes,
                trend,
            }));
            return;
        }
        const runDetailMatch = url.pathname.match(/^\/__flux_test__\/api\/runs\/([^/]+)$/);
        if (runDetailMatch && req.method === 'GET') {
            const runId = safeDecodeURIComponent(runDetailMatch[1]);
            if (runId === null) {
                sendJson(res, 400, { error: 'bad-request' });
                return;
            }
            const record = readRunHistory(runId, options.runsDir);
            if (!record) {
                sendJson(res, 404, { error: 'run-not-found' });
                return;
            }
            sendJson(res, 200, record);
            return;
        }
        const runArtifactMatch = url.pathname.match(/^\/__flux_test__\/api\/runs\/([^/]+)\/artifacts\/([^/]+)$/);
        if (runArtifactMatch && req.method === 'GET') {
            const runId = safeDecodeURIComponent(runArtifactMatch[1]);
            const artifactName = safeDecodeURIComponent(runArtifactMatch[2]);
            if (runId === null || artifactName === null) {
                sendJson(res, 400, { error: 'bad-request' });
                return;
            }
            const file = resolveRunArtifact(runId, artifactName, options.runsDir);
            if (!file) {
                sendJson(res, 404, { error: 'artifact-not-found' });
                return;
            }
            const ext = path.extname(file).toLowerCase();
            const type = ext === '.png' ? 'image/png' : ext === '.webp' ? 'image/webp' : ext === '.json' ? 'application/json' : 'application/octet-stream';
            res.writeHead(200, { 'content-type': type });
            res.end(readFileSync(file));
            return;
        }
        if (url.pathname === '/__flux_test__/report' && req.method === 'GET') {
            // read-only static serve of the most recently generated html report
            if (!options.reportDir) {
                sendJson(res, 404, { error: 'report-not-configured' });
                return;
            }
            const indexFile = path.join(options.reportDir, 'index.html');
            if (!existsSync(indexFile)) {
                sendJson(res, 404, { error: 'report-not-generated' });
                return;
            }
            res.writeHead(200, { 'content-type': 'text/html; charset=utf-8' });
            res.end(readFileSync(indexFile));
            return;
        }
        const reportArtifactMatch = url.pathname.match(/^\/__flux_test__\/report\/artifacts\/([^/]+)$/);
        if (reportArtifactMatch && req.method === 'GET') {
            // same path-safety discipline as run artifacts: flat file names only,
            // `..` and nested paths rejected before any filesystem touch.
            const file = safeDecodeURIComponent(reportArtifactMatch[1]);
            if (file === null) {
                sendJson(res, 400, { error: 'bad-request' });
                return;
            }
            const safe = /^[A-Za-z0-9._-]+$/.test(file) && !file.includes('..');
            const artifactFile = safe && options.reportDir ? path.join(options.reportDir, 'artifacts', file) : null;
            if (!artifactFile || !artifactFile.startsWith(path.join(options.reportDir ?? '', 'artifacts')) || !existsSync(artifactFile)) {
                sendJson(res, 404, { error: 'artifact-not-found' });
                return;
            }
            const ext = path.extname(artifactFile).toLowerCase();
            const type = ext === '.png' ? 'image/png' : ext === '.webp' ? 'image/webp' : ext === '.json' ? 'application/json' : 'application/octet-stream';
            res.writeHead(200, { 'content-type': type });
            res.end(readFileSync(artifactFile));
            return;
        }
        if (url.pathname === '/__flux_test__/api/watch' && req.method === 'POST') {
            readJsonBody(req, res, (body) => {
                let parsed;
                try {
                    parsed = JSON.parse(body || '{}');
                }
                catch {
                    res.writeHead(400, { 'content-type': 'application/json' });
                    res.end(JSON.stringify({ error: 'bad-json' }));
                    return;
                }
                const { on } = parsed;
                if (on === true && !watcher)
                    startWatch();
                else if (on === false && watcher) {
                    stopWatch();
                    gateway.notifyConsole('console.watch.state', { on: false });
                }
                res.writeHead(200, { 'content-type': 'application/json' });
                res.end(JSON.stringify({ watching: watcher !== null }));
            });
            return;
        }
        res.writeHead(404);
        res.end();
    });
    let watcher = null;
    let watchDebounce = null;
    let lastMtimeMs = 0;
    const stopWatch = () => {
        if (watchDebounce)
            clearTimeout(watchDebounce);
        watchDebounce = null;
        if (watcher)
            clearInterval(watcher);
        watcher = null;
    };
    const scanSpecMtimes = () => {
        let latest = null;
        for (const entry of readdirSync(options.specsDir)) {
            if (!entry.endsWith('.flux-spec.ts'))
                continue;
            try {
                const mtimeMs = statSync(path.join(options.specsDir, entry)).mtimeMs;
                if (!latest || mtimeMs > latest.mtimeMs)
                    latest = { file: entry, mtimeMs };
            }
            catch {
                // file deleted mid-scan — ignore until next tick
            }
        }
        return latest && latest.mtimeMs > lastMtimeMs ? latest : null;
    };
    const startWatch = () => {
        if (watcher)
            return;
        lastMtimeMs = 0;
        lastMtimeMs = scanSpecMtimes()?.mtimeMs ?? 0;
        watcher = setInterval(() => {
            try {
                const changed = scanSpecMtimes();
                if (!changed)
                    return;
                // debounce: editors fire multiple saves; coalesce to the last change.
                // Advance the watermark on every observed change so the reschedule
                // window settles instead of re-arming forever.
                lastMtimeMs = changed.mtimeMs;
                if (watchDebounce)
                    clearTimeout(watchDebounce);
                watchDebounce = setTimeout(() => {
                    watchDebounce = null;
                    if (running)
                        return;
                    void startRun(path.resolve(options.specsDir, changed.file)).catch((err) => reportRunFailure(changed.file, err));
                }, WATCH_DEBOUNCE_MS);
            }
            catch {
                // scan errors must never take the console down
            }
        }, WATCH_POLL_INTERVAL_MS);
        gateway.notifyConsole('console.watch.state', { on: true });
    };
    gateway.on('log.emit', (arg) => {
        // fan the kernel event stream out to the console peer verbatim
        gateway.notifyConsole('console.log', { targetId: arg.targetId, payload: arg.payload });
    });
    gateway.on('assert.result', (arg) => {
        // WT5: assertion stream for the live step tree's per-node assert counts
        gateway.notifyConsole('console.assert', { targetId: arg.targetId, payload: arg.payload });
    });
    let running = false;
    let runningSpec = null;
    // structured failure path for the fire-and-forget run launches below: a
    // rejected runOne (browser/launch failure) is pushed to the console peer on
    // the existing notify channel instead of surfacing as an unhandled rejection.
    const reportRunFailure = (spec, err) => {
        gateway.notifyConsole('console.run.failed', {
            spec,
            message: String(err?.message ?? err),
        });
    };
    // WT5 mux: the console control channel rides the same request-frame pipeline
    // as the runner's per-run input handler. `console.command.*` dispatches here
    // via prefix routing; a later runner `onRequest` re-registration only swaps
    // the fallback slot and never clobbers this handler.
    gateway.onRequestPrefix('console.command.', async (method, params, targetId) => {
        if (targetId !== CONSOLE_PEER_ID)
            throw new Error('console.command is reserved for the console peer');
        if (method === 'console.command.rerun') {
            const spec = String(params.spec ?? '');
            // P1-MA1.5-001 closure-audit Major: same guard shape as the HTTP /api/run
            // route — flat name + sep-suffixed containment, else a sibling-prefix
            // directory spec (`../x-evil/a.spec.ts`) reaches the runner.
            const specsRoot = path.resolve(options.specsDir);
            const full = path.resolve(specsRoot, spec);
            if (!spec || spec !== path.basename(spec) || !full.startsWith(`${specsRoot}${path.sep}`)) {
                throw new Error('bad-spec');
            }
            if (running)
                throw new Error('run-in-progress');
            void startRun(full).catch((err) => reportRunFailure(spec, err));
            return { started: true };
        }
        if (method === 'console.command.status') {
            return running ? { running: true, spec: runningSpec } : { running: false };
        }
        throw new Error(`unknown console.command method ${method}`);
    });
    const port = await new Promise((resolve, reject) => {
        server.listen(0, '127.0.0.1', () => {
            resolve(server.address().port);
        });
        server.on('error', reject);
    });
    gateway.attachToServer(server);
    const gatewayPort = port;
    const runOne = options.runOverride ?? ((specFullPath) => runSpecs({
        specPaths: [specFullPath],
        baseUrl: options.baseUrl,
        timeoutMs: options.timeoutMs,
        driverEntryPath: options.driverEntryPath,
        reportPath: options.reportPath,
        screenshot: options.screenshot,
        ...(options.exportScreenshots ? { exportScreenshots: true } : {}),
        video: options.video,
        artifactsDir: options.artifactsDir,
        runsDir: options.runsDir,
        ...(options.captureDomSnapshots ? { captureDomSnapshots: true } : {}),
        ...(options.snapshotDensity ? { snapshotDensity: options.snapshotDensity } : {}),
        ...(options.frameStrategy ? { frameStrategy: options.frameStrategy } : {}),
        // TR6: the console serves its own run detail at the hash anchor, so replay
        // links are filled here; a CLI direct run (no console) stays absent.
        consoleBaseUrl: `http://127.0.0.1:${port}`,
        overrides: { gateway, gatewayPort },
    }));
    const startRun = (specFullPath) => {
        running = true;
        runningSpec = path.basename(specFullPath);
        const startedAt = new Date().toISOString();
        gateway.notifyConsole('console.run.started', { spec: path.basename(specFullPath) });
        return runOne(specFullPath)
            .then((summary) => {
            const typed = summary;
            const results = (typed.results ?? []);
            const failed = results.filter((r) => r.status === 'failed' || r.status === 'timeout').length;
            let runId;
            try {
                // consume the runner's pre-created run dir (same directory as the
                // mid-run artifacts); fall back to the legacy fresh-runid path when
                // the summary carries none (runOverride test hooks).
                const runnerRunId = typed.runId;
                const runsParentDir = options.runsDir ?? (typed.runsDir ? path.dirname(typed.runsDir) : undefined);
                const branch = resolveBranch(options.branch);
                runId = persistRunHistory({
                    summary: {
                        results,
                        passed: typed.passed ?? results.length - failed,
                        failed: typed.failed ?? failed,
                        exitCode: typed.exitCode ?? 0,
                        ...(runnerRunId ? { runId: runnerRunId } : {}),
                        ...(typed.runsDir ? { runsDir: typed.runsDir } : {}),
                        ...(Array.isArray(typed.unattributedExceptions) && typed.unattributedExceptions.length > 0 ? { unattributedExceptions: typed.unattributedExceptions } : {}),
                    },
                    baseUrl: options.baseUrl,
                    startedAt,
                    // persist expects the runs parent dir; the runner's runsDir is the run dir itself
                    runsDir: runsParentDir,
                    ...(runnerRunId ? { runId: runnerRunId } : {}),
                    mode: 'spec',
                    ...(branch ? { branch } : {}),
                }).runId;
                applyRetention(runsParentDir, {
                    maxEntries: options.historyRetentionMax,
                    maxAgeDays: options.historyRetentionDays,
                    keepRunId: runId,
                });
            }
            catch {
                // history persistence must never break the live run stream
            }
            gateway.notifyConsole('console.run.finished', { spec: path.basename(specFullPath), runId, summary: { results, exitCode: typed.exitCode ?? 0 } });
        })
            .finally(() => {
            running = false;
            runningSpec = null;
        });
    };
    return {
        port,
        close: async () => {
            stopWatch();
            await gateway.close();
            await new Promise((resolve) => server.close(() => resolve()));
        },
    };
}
