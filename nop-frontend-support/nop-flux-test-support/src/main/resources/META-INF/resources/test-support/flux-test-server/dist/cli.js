#!/usr/bin/env node
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { mkdirSync, writeFileSync } from 'node:fs';
import { runSpecs } from './runner.js';
import { collectSpecFiles } from './spec-discovery.js';
import { applyRetention, loadRecentRunRecords, persistRunHistory, resolveBranch, } from './run-history.js';
import { computeFlakeStats, computeTrend, DEFAULT_FLAKE_WINDOW, formatFlakeSummary, } from './flake-stats.js';
import { resolveVisualConfig, VISUAL_MODES, } from './visual-snapshot.js';
import { parseShardOption, resolveWorkerPlan } from './worker-plan.js';
import { queryDaemonStatus, runViaDaemon, stopDaemon } from './daemon-client.js';
import { startDaemonServer } from './daemon-server.js';
import { computeDaemonInstanceKey } from './daemon-protocol.js';
import { discoverBrowserExecutable } from './launcher.js';
import { deriveDevServerPort, resolveWorktreeRoot } from './worktree-port.js';
import { createShareRunOutput } from './run-share.js';
export { collectSpecFiles } from './spec-discovery.js';
const SCREENSHOT_MODES = ['off', 'viewport', 'fullPage'];
/**
 * Resolve the flux-test-driver source entry used to bundle the injected driver
 * (and the spec-import alias): explicit `--driver-entry` / FLUX_TEST_DRIVER_ENTRY
 * wins; otherwise the upstream dev-repo layout
 * packages/flux-test-server/dist/cli.js → packages/flux-test-driver/src/index.ts.
 */
export function resolveDriverEntryPath(explicit) {
    if (explicit)
        return path.resolve(explicit);
    return path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../flux-test-driver/src/index.ts');
}
export function deriveRunMode(args) {
    if (args.specs && args.specs.length > 0)
        return 'spec';
    if (args.dir)
        return 'dir';
    return 'full';
}
function parseNonNegativeOption(raw, integerOnly) {
    if (!raw || raw.startsWith('--'))
        return null;
    if (raw.toLowerCase() === 'off')
        return 0;
    const parsed = Number(raw);
    if (!Number.isFinite(parsed) || parsed < 0)
        return null;
    if (integerOnly && !Number.isInteger(parsed))
        return null;
    return parsed;
}
export function parseArgs(argv) {
    const args = {
        specs: [],
        baseUrl: '',
        timeoutMs: 30_000,
        expectedFailures: [],
        screenshot: 'viewport',
    };
    for (let i = 0; i < argv.length; i++) {
        const arg = argv[i];
        if (arg === '--spec') {
            const value = argv[++i];
            if (!value || value.startsWith('--')) {
                console.error('flux-test: --spec requires a spec path argument');
                args.malformed = true;
            }
            else {
                (args.specs ??= []).push(value);
            }
        }
        else if (arg === '--dir')
            args.dir = argv[++i];
        else if (arg === '--base-url')
            args.baseUrl = argv[++i];
        else if (arg === '--timeout')
            args.timeoutMs = Number(argv[++i]);
        else if (arg === '--report')
            args.report = argv[++i];
        else if (arg === '--reporter')
            args.reporter = argv[++i];
        else if (arg === '--open')
            args.open = true;
        else if (arg === '--watch')
            args.watch = true;
        else if (arg === '--runs-dir')
            args.runsDir = argv[++i];
        else if (arg === '--share-out') {
            const value = argv[++i];
            if (!value || value.startsWith('--') || args.shareOut)
                args.malformed = true;
            else
                args.shareOut = value;
        }
        else if (arg === '--branch') {
            const value = argv[++i];
            if (!value || value.startsWith('--')) {
                console.error('flux-test: --branch requires a branch name argument');
                args.malformed = true;
            }
            else {
                args.branch = value;
            }
        }
        else if (arg === '--history-retention-max') {
            const parsed = parseNonNegativeOption(argv[++i], true);
            if (parsed === null) {
                console.error('flux-test: --history-retention-max requires a non-negative integer or off');
                args.malformed = true;
            }
            else {
                args.historyRetentionMax = parsed;
            }
        }
        else if (arg === '--history-retention-days') {
            const parsed = parseNonNegativeOption(argv[++i], false);
            if (parsed === null) {
                console.error('flux-test: --history-retention-days requires a non-negative number or off');
                args.malformed = true;
            }
            else {
                args.historyRetentionDays = parsed;
            }
        }
        else if (arg === '--flake-summary')
            args.flakeSummary = true;
        else if (arg === '--flake-stats')
            args.flakeStats = true;
        else if (arg === '--flake-window') {
            const parsed = parseNonNegativeOption(argv[++i], true);
            if (parsed === null || parsed < 1) {
                console.error('flux-test: --flake-window requires a positive integer');
                args.malformed = true;
            }
            else {
                args.flakeWindow = parsed;
            }
        }
        else if (arg === '--screenshot') {
            const value = argv[++i];
            if (!value || !SCREENSHOT_MODES.includes(value)) {
                console.error('flux-test: --screenshot requires one of off|viewport|fullPage');
                args.malformed = true;
            }
            else {
                args.screenshot = value;
            }
        }
        else if (arg === '--no-screenshot')
            args.screenshot = 'off';
        else if (arg === '--visual') {
            const value = argv[++i];
            if (!value || !VISUAL_MODES.includes(value)) {
                console.error('flux-test: --visual requires one of none|write|compare');
                args.malformed = true;
            }
            else {
                args.visual = value;
            }
        }
        else if (arg === '--visual-threshold') {
            const raw = argv[++i];
            const parsed = raw && !raw.startsWith('--') ? Number(raw) : NaN;
            if (!Number.isFinite(parsed) || parsed < 0) {
                console.error('flux-test: --visual-threshold requires a non-negative number');
                args.malformed = true;
            }
            else {
                args.visualThreshold = parsed;
            }
        }
        else if (arg === '--visual-baseline-dir')
            args.visualBaselineDir = argv[++i];
        else if (arg === '--artifacts-dir')
            args.artifactsDir = argv[++i];
        else if (arg === '--video')
            args.video = true;
        else if (arg === '--capture-dom-snapshots')
            args.captureDomSnapshots = true;
        else if (arg === '--snapshot-density') {
            const value = argv[++i];
            if (value !== 'sampled' && value !== 'per-anchor') {
                console.error('flux-test: --snapshot-density requires sampled|per-anchor');
                args.malformed = true;
            }
            else {
                args.snapshotDensity = value;
            }
        }
        else if (arg === '--frame-strategy') {
            const value = argv[++i];
            if (value !== 'off' && value !== 'mutation' && value !== 'every-event') {
                console.error('flux-test: --frame-strategy requires off|mutation|every-event');
                args.malformed = true;
            }
            else {
                args.frameStrategy = value;
            }
        }
        else if (arg === '--expected-fail') {
            const value = argv[++i];
            if (!value || value.startsWith('--')) {
                console.error('flux-test: --expected-fail requires a spec basename argument');
                args.malformed = true;
            }
            else {
                args.expectedFailures.push(value);
            }
        }
        else if (arg === '--no-driver')
            args.noDriver = true;
        else if (arg === '--wait-for-kernel-ms') {
            const raw = argv[++i];
            const parsed = raw && !raw.startsWith('--') ? Number(raw) : NaN;
            if (!Number.isFinite(parsed) || parsed < 0)
                args.malformed = true;
            else
                args.waitForKernelMs = parsed;
        }
        else if (arg === '--no-debugger-kernel')
            args.noDebuggerKernel = true;
        else if (arg === '--driver-entry') {
            const value = argv[++i];
            if (!value || value.startsWith('--')) {
                console.error('flux-test: --driver-entry requires a path argument');
                args.malformed = true;
            }
            else {
                args.driverEntry = value;
            }
        }
        else if (arg === '--driver-bundle') {
            const value = argv[++i];
            if (!value || value.startsWith('--')) {
                console.error('flux-test: --driver-bundle requires a path argument');
                args.malformed = true;
            }
            else {
                args.driverBundle = value;
            }
        }
        else if (arg === '--workers') {
            const raw = argv[++i];
            const parsed = raw && !raw.startsWith('--') ? Number(raw) : NaN;
            if (!Number.isInteger(parsed) || parsed < 1) {
                console.error('flux-test: --workers requires a positive integer');
                args.malformed = true;
            }
            else {
                args.workers = parsed;
            }
        }
        else if (arg === '--serial')
            args.serial = true;
        else if (arg === '--retries') {
            const raw = argv[++i];
            const parsed = raw && !raw.startsWith('--') ? Number(raw) : NaN;
            if (!Number.isInteger(parsed) || parsed < 0) {
                console.error('flux-test: --retries requires a non-negative integer');
                args.malformed = true;
            }
            else {
                args.retries = parsed;
            }
        }
        else if (arg === '--shard') {
            const parsed = parseShardOption(argv[++i]);
            if (!parsed) {
                console.error('flux-test: --shard requires 1-based i/n with 1 <= i <= n');
                args.malformed = true;
            }
            else {
                args.shard = parsed;
            }
        }
        else if (arg === '--reuse-browser')
            args.reuseBrowser = true;
        else if (arg === '--no-reuse-browser')
            args.reuseBrowser = false;
        else if (arg === '--no-multi-instance')
            args.multiInstance = false;
        else if (arg === '--fail-fast')
            args.failFast = true;
        else if (arg === '--daemon-serve')
            args.daemonServe = true;
        else if (arg === '--daemon-instance-key')
            args.daemonInstanceKey = argv[++i];
        else if (arg === 'daemon' && i === 0) {
            const sub = argv[++i];
            if (sub === 'status' || sub === 'stop')
                args.daemonCommand = sub;
            else {
                console.error('flux-test: daemon subcommand requires status|stop');
                args.malformed = true;
            }
        }
    }
    if (!args.baseUrl) {
        args.baseUrl = `http://127.0.0.1:${deriveDevServerPort(resolveWorktreeRoot())}`;
    }
    return args;
}
/** Report/driver/artifact options shared by the direct-run and --open console paths. (Exported for tests.) */
/**
 * Extract the html-reporter output dir from a `--reporter` combo
 * (`html=<dir>` segment); undefined when the combo has no html reporter.
 */
function htmlReporterDir(reporterSpec) {
    if (!reporterSpec)
        return undefined;
    for (const entry of reporterSpec.split(',')) {
        const trimmed = entry.trim();
        const eq = trimmed.indexOf('=');
        if (eq > 0 && trimmed.slice(0, eq) === 'html')
            return trimmed.slice(eq + 1) || undefined;
    }
    return undefined;
}
export function sharedRunOptions(args) {
    const visual = resolveVisualConfig({
        ...(args.visual ? { flag: args.visual } : {}),
        ...(args.visualThreshold !== undefined ? { thresholdFlag: args.visualThreshold } : {}),
        ...(args.visualBaselineDir ? { baselineDirFlag: args.visualBaselineDir } : {}),
        env: process.env,
    });
    return {
        // unified reporting: no unconditional default file — a report file exists
        // only when `--report`/`--reporter json=path` names one (the runner's
        // legacy reportPath write stays available for direct runner consumers).
        reportPath: args.report,
        driverEntryPath: args.noDriver
            ? undefined
            : resolveDriverEntryPath(args.driverEntry ?? process.env.FLUX_TEST_DRIVER_ENTRY),
        driverBundlePath: args.noDriver
            ? undefined
            : (() => {
                const bundle = args.driverBundle ?? process.env.FLUX_TEST_DRIVER_BUNDLE;
                return bundle ? path.resolve(bundle) : undefined;
            })(),
        screenshot: args.screenshot,
        ...(process.env.FTS_EXPORT_SCREENSHOTS === '1' ? { exportScreenshots: true } : {}),
        waitForKernelMs: args.waitForKernelMs,
        ...(args.noDebuggerKernel ? { enableDebuggerKernel: false } : {}),
        ...(visual.mode !== 'none' ? { visual } : {}),
        video: args.video,
        artifactsDir: args.artifactsDir,
        ...(args.captureDomSnapshots ? { captureDomSnapshots: true } : {}),
        ...(args.snapshotDensity ? { snapshotDensity: args.snapshotDensity } : {}),
        ...(args.frameStrategy ? { frameStrategy: args.frameStrategy } : {}),
    };
}
export async function runCli(argv) {
    const args = parseArgs(argv);
    if (args.malformed) {
        if (argv.includes('--share-out'))
            process.stderr.write('no-compliant-evidence code=share-arguments\n');
        return 2;
    }
    let share;
    if (args.shareOut) {
        if (!args.runsDir ||
            args.runsDir.startsWith('--') ||
            args.open ||
            args.watch ||
            args.report ||
            args.reporter ||
            args.artifactsDir ||
            args.flakeStats ||
            args.flakeSummary) {
            process.stderr.write('no-compliant-evidence code=share-arguments\n');
            return 2;
        }
        try {
            share = createShareRunOutput(args.shareOut, args.runsDir);
        }
        catch {
            process.stderr.write('no-compliant-evidence code=share-directory\n');
            return 2;
        }
    }
    function finishShare(exitCode, passed, failed) {
        try {
            const status = share.finish(exitCode, passed, failed);
            process.stdout.write(`${status} passed=${passed} failed=${failed} exit=${exitCode}\n`);
            return exitCode;
        }
        catch {
            process.stderr.write('no-compliant-evidence code=share-write\n');
            return exitCode || 2;
        }
    }
    if (args.daemonServe) {
        const instanceKey = args.daemonInstanceKey ?? computeDaemonInstanceKey(discoverBrowserExecutable(), true, [], resolveWorktreeRoot());
        return await new Promise((resolve, reject) => {
            void startDaemonServer({
                instanceKey,
                onShutdownComplete: () => resolve(0),
            }).catch(reject);
        });
    }
    if (args.daemonCommand === 'status') {
        const status = await queryDaemonStatus();
        process.stdout.write(`${JSON.stringify(status, null, 2)}\n`);
        return status.running ? 0 : 1;
    }
    if (args.daemonCommand === 'stop') {
        const stopped = await stopDaemon();
        process.stdout.write(`${stopped ? 'flux-test daemon stopped' : 'flux-test daemon not running'}\n`);
        return 0;
    }
    if (args.open) {
        const { startConsoleServer } = await import('./console-server.js');
        const reportDir = htmlReporterDir(args.reporter);
        const branch = resolveBranch(args.branch);
        const console_ = await startConsoleServer({
            specsDir: path.resolve(args.dir ?? 'tests/e2e/flux'),
            baseUrl: args.baseUrl,
            timeoutMs: args.timeoutMs,
            ...(args.runsDir ? { runsDir: path.resolve(args.runsDir) } : {}),
            ...(branch ? { branch } : {}),
            ...(args.historyRetentionMax !== undefined
                ? { historyRetentionMax: args.historyRetentionMax }
                : {}),
            ...(args.historyRetentionDays !== undefined
                ? { historyRetentionDays: args.historyRetentionDays }
                : {}),
            ...(reportDir ? { reportDir: path.resolve(reportDir) } : {}),
            ...sharedRunOptions(args),
        });
        if (args.watch) {
            await fetch(`http://127.0.0.1:${console_.port}/__flux_test__/api/watch`, {
                method: 'POST',
                headers: { 'content-type': 'application/json' },
                body: JSON.stringify({ on: true }),
            });
            // eslint-disable-next-line no-console -- CLI 本职：Watch 模式提示
            console.log('flux-test watch: spec 变更将自动重跑（500ms debounce）');
        }
        // eslint-disable-next-line no-console -- CLI 本职：Console 入口地址
        console.log(`flux-test console: http://127.0.0.1:${console_.port}/__flux_test__`);
        if (reportDir) {
            process.stdout.write(`flux-test report (read-only): http://127.0.0.1:${console_.port}/__flux_test__/report (from ${path.resolve(reportDir)})\n`);
        }
        return await new Promise((resolve) => {
            const shutdown = () => {
                void console_.close().then(() => resolve(0));
            };
            process.on('SIGINT', shutdown);
            process.on('SIGTERM', shutdown);
        });
    }
    const specs = collectSpecFiles({ spec: args.specs, dir: args.dir });
    if (specs.length === 0) {
        if (share)
            return finishShare(2, 0, 0);
        console.error('flux-test: no *.flux-spec.ts found');
        return 2;
    }
    // convention: *-must-fail.flux-spec.ts are deliberate-failure discriminators —
    // auto-registered as expected-failure in dir mode so the suite stays green.
    const conventionFailures = specs
        .filter((specPath) => path.basename(specPath).includes('-must-fail.flux-spec.ts'))
        .map((specPath) => path.basename(specPath).replace(/\.flux-spec\.ts$/, ''));
    // convention: *-perf.flux-spec.ts measure sustained interaction (fps/rAF loops)
    // and legitimately exceed the default spec timeout — 200s like the old
    // Playwright describe-level timeouts.
    const specTimeouts = {};
    for (const specPath of specs) {
        const name = path.basename(specPath);
        if (name.endsWith('-perf.flux-spec.ts'))
            specTimeouts[name] = 200_000;
        // convention: specs with multiple long-budget measurement windows (inherited
        // from Playwright describe-level timeouts) — keep names in one place.
        if (name === 'pivot-table-demo.flux-spec.ts')
            specTimeouts[name] = 240_000;
        if (name === 'ai-widgets-button-actions.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'playground-entry-pages.flux-spec.ts')
            specTimeouts[name] = 300_000;
        if (name === 'replication-mes-work-reporting.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'replication-crm-customer-360.flux-spec.ts')
            specTimeouts[name] = 120_000;
        // E3 batch 7: multi-turn streamed-chat / multi-session editor budgets.
        if (name === 'ai-widgets-demo.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'ai-widgets-fixture.flux-spec.ts')
            specTimeouts[name] = 240_000;
        if (name === 'ai-capability-m2.flux-spec.ts')
            specTimeouts[name] = 240_000;
        if (name === 'table-interaction-maturity.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'word-editor.flux-spec.ts')
            specTimeouts[name] = 180_000;
        // E3 batch 8: multi-case remounting gantt / lab / debugger budgets.
        if (name === 'gantt-keyboard-advanced.flux-spec.ts')
            specTimeouts[name] = 200_000;
        if (name === 'gantt-scale-today.flux-spec.ts')
            specTimeouts[name] = 300_000;
        if (name === 'renderer-lab-interaction-state.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'debugger.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'gantt-scroll-preservation.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'gantt-editor-and-keyboard.flux-spec.ts')
            specTimeouts[name] = 300_000;
        // E3 wave 10 batch 10 evidence runs: batch-9 complex-pages family exceeded the
        // 30s default on a loaded machine (77s observed solo) — long-budget registration
        // per the batch 7/8/10 precedent.
        if (name === 'complex-pages-interaction-state.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'complex-pages-ux-r12.flux-spec.ts')
            specTimeouts[name] = 300_000;
        // E3 batch 10: 28-route DOM-geometry adjacency sweep (nav + settle per route).
        if (name === 'control-adjacency-baseline.flux-spec.ts')
            specTimeouts[name] = 180_000;
        // E3 wave 10: multi-case scada perf/scheduling budgets (inherited from the
        // old Playwright describe-level timeouts; scada-perf exceeds the *-perf
        // convention 200s: five cases, each remounting a 100k-symbol scene).
        if (name === 'scada-perf.flux-spec.ts')
            specTimeouts[name] = 300_000;
        if (name === 'scada-editor-perf.flux-spec.ts')
            specTimeouts[name] = 240_000;
        if (name === 'scada-editor-plan522.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'scada-ux-visual.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'scheduling-visual-tokens.flux-spec.ts')
            specTimeouts[name] = 120_000;
        // 2026-12-06 dialog-edit-locality: the host-mutation benchmark plus three
        // remounting locality diagnostics sessions (table single-row, array item,
        // dialog open/edit/close) exceed the 30s default solo (was ~15.5s with two
        // sessions, 2026-11-28 evidence run).
        if (name === 'performance-table.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'performance-table-locality.flux-spec.ts')
            specTimeouts[name] = 120_000;
        // E3 wave 10 batch B: spreadsheet / report-designer families (13 + 4 + 9 +
        // 5 + 4 cases, each remounting a cold-started designer host via '/#/' bounce).
        if (name === 'spreadsheet-demo.flux-spec.ts')
            specTimeouts[name] = 300_000;
        if (name === 'spreadsheet-visual-tokens.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'report-designer-demo.flux-spec.ts')
            specTimeouts[name] = 240_000;
        if (name === 'report-designer-host.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'report-designer-ux-visual.flux-spec.ts')
            specTimeouts[name] = 120_000;
        // E3 wave 10 evidence runs: calendar gesture retries (long-press window
        // under cold dir-run load) legitimately consume multiple remount attempts.
        if (name === 'calendar-interaction-state.flux-spec.ts')
            specTimeouts[name] = 120_000;
        // E3 wave 11: taskflow designer 11 sessions (home navigation + designer
        // cold mount per session, inherited from the Playwright 60s×11 budgets).
        if (name === 'taskflow-designer-ui.flux-spec.ts')
            specTimeouts[name] = 300_000;
        // E3 wave 12: multi-case replica-visual families (each case remounting via
        // the '/#/' bounce; sundial 24 sessions / antdpro 10 / notion 6 / linear 6,
        // inherited from the old Playwright per-test fresh-page budgets).
        if (name === 'sundial-replica-visual.flux-spec.ts')
            specTimeouts[name] = 300_000;
        if (name === 'antdpro-replica-visual.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'notion-replica-visual.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'linear-replica-visual.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'airtable-replica-visual.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'stripe-replica-visual.flux-spec.ts')
            specTimeouts[name] = 120_000;
        // E3 wave 12 evidence runs: the four multi-case replica-interactions specs
        // (committed via mmr M1a) exceed the 30s default even solo (57s+ observed)
        // — multi-session CRUD walkthroughs inherited from the old Playwright
        // per-test fresh-page budgets.
        if (name === 'airtable-replica-interactions.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'antdpro-replica-interactions.flux-spec.ts')
            specTimeouts[name] = 300_000;
        if (name === 'linear-replica-interactions.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'notion-replica-interactions.flux-spec.ts')
            specTimeouts[name] = 180_000;
        // E3 wave 13 (2026-11-24 recovery executor re-registration — delivery
        // commit cc7c9e00c adjudicated cli.ts as zero-diff, but the five batch-13
        // entries were solo-observed needs: itam 10 in-showcase hop cycles timed
        // out at the 30s default; code-editor / page-designer-ux-visual also
        // exceeded it on first solo reach).
        if (name === 'replication-itam-asset-inventory.flux-spec.ts')
            specTimeouts[name] = 300_000;
        if (name === 'code-editor.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'page-designer-ux-visual.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'scada-editor-interaction-correctness.flux-spec.ts')
            specTimeouts[name] = 180_000;
        // E3 wave 14 (2026-11-24 dir evidence round): multi-case touch/clock
        // replicas exceed the 30s default even solo (cal 63s / mes 73s / wms 43s
        // observed) — long-budget registration per the batch 7/8/10/13 precedent.
        if (name === 'cal-replica-interactions.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'replication-mes-andon-material.flux-spec.ts')
            specTimeouts[name] = 180_000;
        if (name === 'replication-wms-pda-receiving.flux-spec.ts')
            specTimeouts[name] = 120_000;
        if (name === 'text-icon-visual-fields.flux-spec.ts')
            specTimeouts[name] = 120_000;
    }
    const resolvedRunsDir = args.runsDir ? path.resolve(args.runsDir) : undefined;
    const workerPlan = resolveWorkerPlan({
        specCount: specs.length,
        workers: args.workers,
        serial: args.serial,
        multiInstance: args.multiInstance,
        reuseBrowser: args.reuseBrowser,
        retries: args.retries,
        failFast: args.failFast,
        shard: args.shard,
    });
    if (workerPlan.notice) {
        process.stdout.write(`${workerPlan.notice}\n`);
    }
    const runOptions = {
        specPaths: specs,
        baseUrl: args.baseUrl,
        timeoutMs: args.timeoutMs,
        specTimeouts,
        expectedFailures: [...new Set([...args.expectedFailures, ...conventionFailures])],
        workers: workerPlan.workers,
        retries: workerPlan.retries,
        reuseBrowser: workerPlan.reuseBrowser,
        multiInstance: workerPlan.multiInstance,
        failFast: workerPlan.failFast,
        ...(workerPlan.shard ? { shard: workerPlan.shard } : {}),
        ...(resolvedRunsDir ? { runsDir: resolvedRunsDir } : {}),
        ...sharedRunOptions(args),
        ...(share ? { onShareEvidence: share.collect } : {}),
    };
    const run = workerPlan.reuseBrowser && !share
        ? runViaDaemon(runOptions)
        : runSpecs(runOptions);
    const summary = share ? await run.catch(() => undefined) : await run;
    if (!summary)
        return finishShare(2, 0, 0);
    const runsParentDir = resolvedRunsDir ?? (summary.runsDir ? path.dirname(summary.runsDir) : undefined);
    try {
        // consume the runner's pre-created run id/dir so artifacts and results.json
        // share one directory (no split-run state); persist expects the runs parent
        const branch = resolveBranch(args.branch);
        const history = persistRunHistory({
            summary,
            baseUrl: args.baseUrl,
            runId: summary.runId,
            runsDir: runsParentDir,
            mode: deriveRunMode(args),
            ...(branch ? { branch } : {}),
        });
        applyRetention(runsParentDir, {
            maxEntries: args.historyRetentionMax,
            maxAgeDays: args.historyRetentionDays,
            keepRunId: history.runId,
        });
        if (!share)
            process.stdout.write(`run history: ${history.dir}\n`);
    }
    catch {
        // history persistence must never flip the exit code
    }
    if (share)
        return finishShare(summary.exitCode, summary.passed, summary.failed);
    const flakeWindow = args.flakeWindow ?? DEFAULT_FLAKE_WINDOW;
    const needHistoryAnalytics = Boolean(args.flakeStats || args.flakeSummary);
    const analytics = needHistoryAnalytics
        ? (() => {
            const { records } = loadRecentRunRecords(runsParentDir, flakeWindow);
            return {
                runsAnalyzed: records.length,
                flakeStats: computeFlakeStats(records, flakeWindow),
                trend: computeTrend(records, flakeWindow),
            };
        })()
        : null;
    if (args.flakeSummary && analytics) {
        process.stdout.write(`${formatFlakeSummary(analytics.flakeStats, analytics.runsAnalyzed, flakeWindow)}\n`);
    }
    // --reporter wins when both flags are present (Decision in the TR3 plan);
    // bare --report is an alias of `--reporter json=<path>`.
    const reporterSpec = args.reporter ?? (args.report ? `json=${args.report}` : 'list');
    const { resolveReporters } = await import('./reporters/index.js');
    const reporters = resolveReporters(reporterSpec, {
        ...(args.dir ? { specsDir: args.dir } : {}),
        ...(args.flakeStats && analytics
            ? { flakeStats: analytics.flakeStats, trend: analytics.trend, historyWindow: flakeWindow }
            : {}),
    });
    const outputs = reporters.map((reporter) => reporter.report(summary));
    const stdouts = outputs
        .map((o, i) => ({ name: reporters[i].name, stdout: o.stdout }))
        .filter((o) => o.stdout !== undefined);
    for (let i = 0; i < stdouts.length; i++) {
        if (stdouts.length > 1) {
            // eslint-disable-next-line no-console -- 报告器分隔注释行
            console.log(`# reporter: ${stdouts[i].name}`);
        }
        // eslint-disable-next-line no-console -- CLI 的本职就是向终端输出报告
        console.log(stdouts[i].stdout);
    }
    for (const output of outputs) {
        for (const file of output.files ?? []) {
            mkdirSync(path.dirname(file.path), { recursive: true });
            writeFileSync(file.path, file.content);
        }
    }
    return summary.exitCode;
}
const isDirectRun = process.argv[1]?.endsWith('cli.js') && !process.env.VITEST;
if (isDirectRun) {
    void runCli(process.argv.slice(2))
        .then((code) => process.exit(code))
        .catch(() => process.exit(2));
}
