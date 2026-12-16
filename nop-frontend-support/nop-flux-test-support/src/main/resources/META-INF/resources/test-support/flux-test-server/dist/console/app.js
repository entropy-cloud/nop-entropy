import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useEffect, useRef, useState } from 'react';
import { createRoot } from 'react-dom/client';
import { Badge, Button, Input, ScrollArea, Spinner } from '@nop-chaos/ui';
import { DiagnosticsPage } from './history.js';
import { RunErrorDetail } from './run-result.js';
import { AlertTriangleIcon, EyeIcon, MoonIcon, PlayIcon, SearchIcon, SunIcon } from '../reporters/viewer/icons.js';
import { parseRunHash } from '../spec-replay.js';
import { attachAssertion, createStepTree, insertEntries, StepTreeView } from './step-tree.js';
import { ProbePanel } from './probe-panel.js';
import { RunTimeline } from './run-timeline.js';
import { applyRunResults, formatDuration, lastRunBadge, loadLastRuns, matchesStatusFilter } from './last-run.js';
import { resolveSpecStack } from './stack-frame.js';
// WT7: `[data-mode='dark']` primary (tokens.css dual-form accepts .dark);
// the shell boots dark, the toggle persists the override.
const CONSOLE_MODE_KEY = 'flux-console-mode';
export function ConsoleApp() {
    const [specs, setSpecs] = useState([]);
    // WT13: launchpad retrieval (search / grouping / density) — 249 specs need
    // narrowing before a Run click is reachable (scope comparison L1/L2).
    const [specQuery, setSpecQuery] = useState('');
    const [specGrouped, setSpecGrouped] = useState(false);
    const [specDensity, setSpecDensity] = useState('comfortable');
    // WT13-F: status filter over the last-run cache (all/passed/failed/timeout).
    const [specStatus, setSpecStatus] = useState('all');
    const [runningSpec, setRunningSpec] = useState(null);
    // WT13 P3: newest verdict per spec, seeded once from run history and
    // updated in place when a run finishes in this page.
    const [lastRuns, setLastRuns] = useState(() => new Map());
    // Per-run-record details (only for the failures drawn in the results list):
    // the WS summary carries the launcher-wrapped stack, the record carries the
    // failing assertion's page-captured one — the drawer prefers the latter.
    const [runDetails, setRunDetails] = useState(() => new Map());
    const [results, setResults] = useState([]);
    const [tree, setTree] = useState(createStepTree);
    const [dropped, setDropped] = useState(0);
    const [error, setError] = useState(null);
    const [watching, setWatching] = useState(false);
    const [expandedId, setExpandedId] = useState(null);
    const [tab, setTab] = useState('runner');
    const [diagnosticRunId, setDiagnosticRunId] = useState(undefined);
    const [mode, setMode] = useState(() => (localStorage.getItem(CONSOLE_MODE_KEY) === 'light' ? 'light' : 'dark'));
    useEffect(() => {
        document.documentElement.dataset.mode = mode;
        if (mode === 'dark')
            localStorage.removeItem(CONSOLE_MODE_KEY);
        else
            localStorage.setItem(CONSOLE_MODE_KEY, 'light');
    }, [mode]);
    const nextIdRef = useRef(1);
    const logTailRef = useRef([]);
    const wsRef = useRef(null);
    const pendingCommandsRef = useRef(new Map());
    const nextCommandIdRef = useRef(1);
    // WT13 P3: `/` focuses the launchpad search (same key contract as the report
    // viewer). Skipped while typing in another field so `/` stays a literal char.
    useEffect(() => {
        const onKeyDown = (event) => {
            if (event.key !== '/')
                return;
            const target = event.target;
            if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable))
                return;
            const search = document.querySelector('[data-testid="spec-search"]');
            if (!search)
                return;
            event.preventDefault();
            search.focus();
        };
        document.addEventListener('keydown', onKeyDown);
        return () => document.removeEventListener('keydown', onKeyDown);
    }, []);
    // WT13 P3: one history read on load seeds the per-row last-run badges
    // (bounded window — see last-run.ts); failures leave rows at `—`.
    useEffect(() => {
        void fetch('/__flux_test__/api/specs')
            .then((res) => res.json())
            .then((data) => {
            const names = data.specs.map((spec) => ({ spec }));
            setSpecs(names);
            void loadLastRuns(names.map((entry) => entry.spec))
                .then((cache) => setLastRuns(cache))
                .catch(() => undefined);
        });
    }, []);
    // TR6 hash routing: `#/runs/<runId>` opens the run detail on cold start and
    // on later hashchange (the anchor carried in failure reports' replayUrl).
    useEffect(() => {
        const applyHash = () => {
            const runId = parseRunHash(window.location.hash);
            if (runId) {
                setTab('diagnostics');
                setDiagnosticRunId(runId);
            }
        };
        applyHash();
        window.addEventListener('hashchange', applyHash);
        return () => window.removeEventListener('hashchange', applyHash);
    }, []);
    useEffect(() => {
        const ws = new WebSocket(`ws://${window.location.host}/gateway?targetId=__console__`);
        wsRef.current = ws;
        ws.addEventListener('message', (event) => {
            const msg = JSON.parse(String(event.data));
            if (typeof msg.id === 'number') {
                const pending = pendingCommandsRef.current.get(msg.id);
                if (!pending)
                    return;
                pendingCommandsRef.current.delete(msg.id);
                clearTimeout(pending.timer);
                if (msg.error)
                    pending.reject(new Error(msg.error.message));
                else
                    pending.resolve(msg.result ?? {});
                return;
            }
            if (msg.method === 'console.run.started') {
                setRunningSpec(String(msg.params?.spec));
                setTree(createStepTree());
                setDropped(0);
                logTailRef.current = [];
            }
            else if (msg.method === 'console.run.finished') {
                setRunningSpec(null);
                const summary = msg.params?.summary;
                if (summary) {
                    const logTail = logTailRef.current.slice(-20);
                    // Read before the updater: the updater must stay pure (it is
                    // re-invoked under StrictMode), the badge fold is not.
                    const finishedRunId = typeof msg.params?.runId === 'string' ? msg.params.runId : undefined;
                    const rows = summary.results.map((result) => ({ ...result, id: nextIdRef.current++, logTail }));
                    setLastRuns((prev) => applyRunResults(prev, finishedRunId, summary.results));
                    setResults((prev) => [...rows, ...prev]);
                    const hasFailure = rows.some((row) => row.status === 'failed' || row.status === 'timeout');
                    if (finishedRunId && hasFailure) {
                        void fetch(`/__flux_test__/api/runs/${encodeURIComponent(finishedRunId)}`)
                            .then((res) => (res.ok ? res.json() : Promise.reject(new Error(`HTTP ${res.status}`))))
                            .then((detail) => {
                            // one bucket per run keeps the newest record per spec from
                            // shadowing an older run's still-visible failure row
                            const bySpec = new Map((detail.results ?? []).map((entry) => [entry.spec, entry]));
                            setRunDetails((prev) => new Map([...prev, [finishedRunId, bySpec]]));
                        })
                            .catch(() => undefined);
                    }
                }
            }
            else if (msg.method === 'console.watch.state') {
                setWatching(Boolean(msg.params?.on));
            }
            else if (msg.method === 'console.run.failed') {
                setRunningSpec(null);
                setError(`run 启动失败：${String(msg.params?.message ?? 'unknown')}`);
            }
            else if (msg.method === 'console.log') {
                const payload = msg.params?.payload;
                if (payload?.entries?.length) {
                    setTree((prev) => insertEntries(prev, payload.entries));
                    for (const entry of payload.entries)
                        logTailRef.current.push({ seq: entry.seq, kind: entry.kind, summary: entry.summary });
                }
                if (typeof payload?.dropped === 'number')
                    setDropped(payload.dropped);
            }
            else if (msg.method === 'console.assert') {
                const payload = msg.params?.payload;
                if (typeof payload?.passed === 'boolean')
                    setTree((prev) => attachAssertion(prev, payload.passed));
            }
        });
        return () => {
            wsRef.current = null;
            ws.close();
        };
    }, []);
    const sendCommand = (method, params, timeoutMs = 10_000) => {
        const ws = wsRef.current;
        if (!ws || ws.readyState !== WebSocket.OPEN)
            return Promise.reject(new Error('console-socket-not-open'));
        const id = nextCommandIdRef.current++;
        return new Promise((resolve, reject) => {
            const timer = setTimeout(() => {
                pendingCommandsRef.current.delete(id);
                reject(new Error(`console command ${method} timed out`));
            }, timeoutMs);
            pendingCommandsRef.current.set(id, { resolve, reject, timer });
            ws.send(JSON.stringify({ id, method, params }));
        });
    };
    // WT5 双向通道：Runner 重跑走 gateway request-frame `console.command.rerun`；
    // WS 未就绪/超时时回退既有 HTTP `/api/run`（兼容保留），HTTP 失败显式 setError。
    const runSpecViaHttp = async (spec) => {
        const res = await fetch('/__flux_test__/api/run', {
            method: 'POST',
            headers: { 'content-type': 'application/json' },
            body: JSON.stringify({ spec }),
        });
        if (res.status === 409)
            setError('已有运行在途（run-in-progress）');
        else if (!res.ok)
            setError(`run 请求失败：HTTP ${res.status}`);
    };
    // WT13 P1: run-all for the CURRENT filter view (never silently widens to the
    // whole tree — what you see in the launchpad is what runs). The runner is
    // single-flight, so the queue is driven sequentially and stops on the first
    // in-progress rejection only if it is not ours.
    const [runAllProgress, setRunAllProgress] = useState(null);
    const runAll = async () => {
        const queue = visibleSpecs.map((entry) => entry.spec);
        if (queue.length === 0)
            return;
        setError(null);
        setRunAllProgress({ done: 0, total: queue.length });
        for (let i = 0; i < queue.length; i += 1) {
            await runSpec(queue[i]);
            setRunAllProgress({ done: i + 1, total: queue.length });
        }
        setRunAllProgress(null);
    };
    // WT13 launchpad derivation: filter by query + status chip, then optionally
    // group by the spec's leading directory segment. Pure render-time derivation
    // (no effect mirror) — the list is small (hundreds) and the filter is a
    // substring test.
    const visibleSpecs = specs.filter(({ spec }) => {
        if (specQuery.trim() && !spec.toLowerCase().includes(specQuery.trim().toLowerCase()))
            return false;
        return matchesStatusFilter(lastRuns.get(spec), specStatus);
    });
    const specGroups = (() => {
        if (!specGrouped)
            return [{ prefix: '', items: visibleSpecs }];
        const byPrefix = new Map();
        for (const entry of visibleSpecs) {
            // Flattened spec trees (all files in one dir) group by the area prefix
            // before the first `-` (ai-*, scada-*, flow-designer-*, …) — directory
            // grouping when a path exists, area grouping otherwise.
            const slash = entry.spec.lastIndexOf('/');
            const base = slash > 0 ? entry.spec.slice(0, slash) : entry.spec;
            const dash = base.indexOf('-');
            const prefix = slash > 0 ? base : dash > 0 ? base.slice(0, dash) : '';
            const bucket = byPrefix.get(prefix);
            if (bucket)
                bucket.push(entry);
            else
                byPrefix.set(prefix, [entry]);
        }
        return [...byPrefix.entries()]
            .sort(([a], [b]) => a.localeCompare(b))
            .map(([prefix, items]) => ({ prefix, items }));
    })();
    const runSpec = async (spec) => {
        setError(null);
        const ws = wsRef.current;
        if (!ws || ws.readyState !== WebSocket.OPEN) {
            await runSpecViaHttp(spec);
            return;
        }
        const rerunError = await sendCommand('console.command.rerun', { spec }).then(() => null, (err) => (err instanceof Error ? err : new Error(String(err))));
        if (rerunError === null)
            return;
        if (rerunError.message === 'run-in-progress') {
            setError('已有运行在途（run-in-progress）');
            return;
        }
        await runSpecViaHttp(spec);
    };
    const toggleWatch = async () => {
        setError(null);
        const res = await fetch('/__flux_test__/api/watch', {
            method: 'POST',
            headers: { 'content-type': 'application/json' },
            body: JSON.stringify({ on: !watching }),
        });
        if (res.ok) {
            const data = (await res.json());
            setWatching(data.watching);
        }
        else {
            setError(`watch 切换失败：HTTP ${res.status}`);
        }
    };
    return (_jsxs("div", { className: "flux-console-surface flex h-screen w-full overflow-hidden bg-background text-foreground", children: [_jsxs("aside", { className: "flux-console-aside flex min-h-0 w-[300px] shrink-0 flex-col gap-3 border-r border-border p-4", children: [_jsx("h1", { className: "m-0 text-base font-semibold", children: "Flux Test Console" }), _jsxs("div", { className: "text-xs text-muted-foreground", "data-testid": "specs-count", children: ["Launchpad \u00B7 ", visibleSpecs.length, specQuery || specStatus !== 'all' ? ` / ${specs.length}` : '', " specs"] }), _jsxs("div", { className: "relative", children: [_jsx(Input, { value: specQuery, placeholder: "\u641C\u7D22 spec\uFF08/ \u805A\u7126\uFF09", "aria-label": "\u641C\u7D22 spec", "data-testid": "spec-search", className: "w-full pl-7", onChange: (event) => setSpecQuery(event.target.value) }), _jsx(SearchIcon, { className: "flux-icon pointer-events-none absolute left-2 top-1/2 -translate-y-1/2 text-muted-foreground" })] }), _jsx("div", { className: "flex flex-wrap items-center gap-1", "data-testid": "spec-status-filter", role: "group", "aria-label": "\u6309\u4E0A\u6B21\u7ED3\u679C\u72B6\u6001\u8FC7\u6EE4", children: [
                            ['all', '全部'],
                            ['passed', 'passed'],
                            ['failed', 'failed'],
                            ['timeout', 'timeout'],
                        ].map(([value, label]) => (_jsx(Button, { size: "sm", className: "flux-chip", "data-tier": specStatus === value ? 'active' : 'inactive', variant: specStatus === value ? 'default' : 'ghost', "data-testid": `spec-status-${value}`, "aria-pressed": specStatus === value, onClick: () => setSpecStatus(value), children: label }, value))) }), _jsxs("div", { className: "flex flex-wrap items-center gap-1", children: [_jsx(Button, { size: "sm", className: "flux-chip", "data-tier": specGrouped ? 'active' : 'inactive', variant: specGrouped ? 'default' : 'ghost', "data-testid": "spec-group-toggle", "aria-pressed": specGrouped, onClick: () => setSpecGrouped((prev) => !prev), children: "\u76EE\u5F55\u5206\u7EC4" }), _jsx(Button, { size: "sm", className: "flux-chip", "data-tier": specDensity === 'compact' ? 'active' : 'inactive', variant: specDensity === 'compact' ? 'default' : 'ghost', "data-testid": "spec-density-toggle", "aria-pressed": specDensity === 'compact', onClick: () => setSpecDensity((prev) => (prev === 'compact' ? 'comfortable' : 'compact')), children: "\u7D27\u51D1" }), _jsx(Button, { size: "sm", variant: "outline", "data-testid": "spec-run-all", disabled: runningSpec !== null || visibleSpecs.length === 0, onClick: () => void runAll(), children: runAllProgress ? (_jsxs(_Fragment, { children: [_jsx(Spinner, { className: "size-3", "aria-label": "\u8FD0\u884C\u4E2D" }), runAllProgress.done, "/", runAllProgress.total] })) : (_jsxs(_Fragment, { children: [_jsx(PlayIcon, { className: "flux-icon" }), "\u5168\u90E8\u8FD0\u884C\uFF08", visibleSpecs.length, "\uFF09"] })) })] }), _jsx(ScrollArea, { className: "min-h-0 flex-1", "data-testid": "spec-list-scroll", children: specs.length === 0 ? (_jsx("div", { className: "text-xs text-muted-foreground", "data-testid": "console-specs-empty", children: "\u7A7A\u6001\uFF1A\u5F53\u524D\u76EE\u5F55\u65E0 spec" })) : visibleSpecs.length === 0 ? (_jsx("div", { className: "text-xs text-muted-foreground", "data-testid": "spec-no-match", children: "\u65E0\u5339\u914D spec\uFF08\u5F53\u524D\u641C\u7D22/\u72B6\u6001\u6761\u4EF6\u4E0B\u6CA1\u6709\u7528\u4F8B\uFF09" })) : (_jsx("div", { className: "pr-3", children: specGroups.map((group) => (_jsxs("div", { children: [specGrouped && group.prefix ? (_jsxs("div", { className: "sticky top-0 z-[1] bg-background px-1 py-1 text-[11px] font-medium text-muted-foreground", "data-testid": "spec-group-header", children: [group.prefix, " \u00B7 ", group.items.length] })) : null, group.items.map(({ spec }) => {
                                        const badge = lastRunBadge(lastRuns.get(spec));
                                        return (_jsxs("div", { className: specDensity === 'compact' ? 'flex items-center justify-between gap-1 border-b border-border-subtle px-1 py-0.5' : 'flex items-center justify-between gap-1 border-b border-border-subtle px-1 py-1.5', "data-testid": "spec-row", "data-density": specDensity, children: [_jsx("span", { className: "min-w-0 truncate text-xs", title: spec, children: specLabel(spec, specGrouped) }), _jsx("span", { className: "shrink-0", "data-testid": "spec-last-run", title: lastRuns.get(spec) ? `上次运行 ${spec}: ${badge.label}（${lastRuns.get(spec).runId}）` : '尚无历史运行记录', children: _jsx(Badge, { variant: badge.tier === 'fail' ? 'destructive' : badge.tier === 'none' ? 'outline' : 'secondary', className: specDensity === 'compact' ? 'flux-last-run-badge px-1.5 py-0 text-[10px]' : 'flux-last-run-badge', "data-status": badge.tier, children: badge.label }) }), _jsx("span", { className: "shrink-0 text-right font-mono text-[11px] tabular-nums text-muted-foreground", "data-testid": "spec-duration", title: "\u4E0A\u6B21\u8FD0\u884C\u65F6\u957F", children: formatDuration(lastRuns.get(spec)?.durationMs) }), _jsx(Button, { size: "sm", className: "shrink-0", disabled: runningSpec !== null, onClick: () => void runSpec(spec), children: runningSpec === spec ? _jsxs(_Fragment, { children: [_jsx(Spinner, { className: "size-3", "aria-label": "\u8FD0\u884C\u4E2D" }), " Running"] }) : _jsxs(_Fragment, { children: [_jsx(PlayIcon, { className: "flux-icon" }), " Run"] }) })] }, spec));
                                    })] }, group.prefix))) })) })] }), _jsxs("main", { className: "flex min-h-0 min-w-0 flex-1 flex-col gap-3 overflow-hidden p-4", children: [error ? (_jsxs("div", { role: "alert", "data-testid": "console-error", className: "flex shrink-0 items-start justify-between gap-2 whitespace-pre-wrap break-words rounded border border-destructive/40 bg-destructive/5 px-2 py-1.5 text-xs text-destructive", children: [_jsx("span", { children: error }), _jsx(Button, { size: "sm", variant: "ghost", className: "shrink-0 p-0", "aria-label": "\u5173\u95ED\u9519\u8BEF\u63D0\u793A", onClick: () => setError(null), children: "\u00D7" })] })) : null, _jsxs("div", { className: "flex shrink-0 flex-wrap items-center gap-2", children: [runningSpec ? _jsxs(Badge, { "data-testid": "run-state", children: [_jsx(Spinner, { className: "size-3", "aria-label": "\u8FD0\u884C\u4E2D" }), " \u8FD0\u884C\u5668 \u00B7 ", runningSpec, " \u8FD0\u884C\u4E2D"] }) : _jsx(Badge, { variant: "secondary", "data-testid": "run-state", children: "\u8FD0\u884C\u5668 \u00B7 \u7A7A\u95F2" }), _jsxs(Button, { size: "sm", variant: watching ? 'default' : 'outline', onClick: () => void toggleWatch(), children: [_jsx(EyeIcon, { className: "flux-icon" }), watching ? '监视：开' : '监视：关'] }), _jsxs(Button, { size: "sm", variant: "outline", "data-testid": "console-theme-toggle", "aria-pressed": mode === 'dark', onClick: () => setMode((prev) => (prev === 'dark' ? 'light' : 'dark')), children: [mode === 'dark' ? _jsx(MoonIcon, { className: "flux-icon" }) : _jsx(SunIcon, { className: "flux-icon" }), "\u4E3B\u9898\uFF1A", mode === 'dark' ? '暗' : '亮'] }), _jsx("span", { className: "flex-1" }), _jsx(Button, { size: "sm", className: "flux-chip", "data-tier": tab === 'runner' ? 'active' : 'inactive', variant: tab === 'runner' ? 'default' : 'ghost', onClick: () => setTab('runner'), children: "\u8FD0\u884C\u5668" }), _jsx(Button, { size: "sm", className: "flux-chip", "data-tier": tab === 'diagnostics' ? 'active' : 'inactive', variant: tab === 'diagnostics' ? 'default' : 'ghost', onClick: () => setTab('diagnostics'), children: "\u8BCA\u65AD" })] }), tab === 'diagnostics' ? _jsx(DiagnosticsPage, { initialRunId: diagnosticRunId }) : null, tab === 'runner' && runningSpec ? (_jsx("div", { className: "shrink-0 pr-3", "data-testid": "run-timeline-pinned", children: _jsx(RunTimeline, { tree: tree, running: true }) })) : null, _jsx(ScrollArea, { className: tab === 'runner' ? 'min-h-0 flex-1' : 'hidden', "data-testid": "runner-main-scroll", children: _jsxs("div", { className: "flex flex-col gap-3 pr-3", children: [tab === 'runner' ? (_jsxs("section", { className: "shrink-0", children: [!runningSpec ? _jsx(RunTimeline, { tree: tree, running: false }) : null, _jsx("h2", { className: "mb-1.5 mt-0 text-[13px] font-semibold", children: "\u7ED3\u679C" }), results.length === 0 ? (_jsx("div", { className: "text-xs text-muted-foreground", "data-testid": "console-results-empty", children: "\u5C1A\u65E0\u7ED3\u679C" })) : (results.map((result) => (_jsxs("div", { className: "py-1 text-xs", children: [_jsxs(Button, { variant: "ghost", size: "sm", className: "justify-start p-0", "aria-expanded": expandedId === result.id, onClick: () => setExpandedId((prev) => (prev === result.id ? null : result.id)), children: [_jsx(Badge, { variant: result.status === 'passed' ? 'secondary' : 'destructive', children: result.status }), ' ', result.spec, " (", result.durationMs, "ms)", result.error ? _jsx(AlertTriangleIcon, { className: "flux-icon text-fail" }) : ''] }), expandedId === result.id ? (_jsxs("div", { className: "my-1 ml-3 rounded border border-border p-2 flux-fade-in", "data-testid": "console-result-detail", role: "group", "aria-label": "run \u7ED3\u679C\u8BE6\u60C5\uFF08Escape \u8FD4\u56DE\u5217\u8868\uFF09", tabIndex: 0, onKeyDown: (event) => {
                                                        if (event.key === 'Escape')
                                                            setExpandedId(null);
                                                    }, children: [_jsx(RunErrorDetail, { error: result.error, spec: result.spec, stack: resolveRecordStack(runDetails, result) }), result.assertions ? (_jsxs("div", { className: "mt-1 opacity-80", children: ["\u65AD\u8A00\uFF1A", result.assertions.passed, " pass / ", result.assertions.failed, " fail", result.tests?.length ? ` · ${result.tests.length} 用例` : ''] })) : null, _jsxs("div", { className: "mt-1.5 opacity-70", children: ["Command Log \u5C3E\u90E8\uFF08\u226420 \u6761\uFF09:", result.logTail && result.logTail.length > 0 ? result.logTail.map((entry) => (_jsxs("div", { className: "font-mono text-[11px]", children: ["[", entry.kind, "] ", entry.summary] }, entry.seq))) : _jsx("div", { children: "\uFF08\u65E0\u5185\u6838\u4E8B\u4EF6\uFF09" })] })] })) : null] }, result.id))))] })) : null, _jsxs("section", { className: "flex-1", children: [_jsxs("h2", { className: "mb-1.5 mt-0 text-[13px] font-semibold", children: ["\u547D\u4EE4\u65E5\u5FD7 ", dropped > 0 ? _jsxs("span", { className: "opacity-60", children: ["\uFF08\u4E22\u5F03 ", dropped, " \u6761\uFF09"] }) : null] }), _jsx("div", { className: "pb-1 text-xs text-muted-foreground", children: "live \u6B65\u9AA4\u6811\u5448\u73B0\u5185\u6838\u8BED\u4E49\u6B65\uFF08nodeId / actionType / durationMs / path\uFF0C\u53EF\u5F97\u5373\u663E\uFF09\uFF1B\u73B0\u573A\u8FFD\u95EE\u7531\u4E0B\u65B9\u8BED\u4E49\u63A2\u9488\u5373\u65F6\u5E94\u7B54\u3002" }), tree.roots.length === 0 ? (_jsx("div", { className: "rounded border border-dashed border-border px-2 py-3 text-xs text-muted-foreground", "data-testid": "console-commandlog-empty", children: "\u8FD0\u884C spec \u540E\u6B64\u5904\u663E\u793A\u5185\u6838 Command Log \u6B65\u9AA4\u6811\u6D41" })) : (_jsx(ScrollArea, { className: "max-h-[35vh]", "data-testid": "command-log-scroll", children: _jsx("div", { className: "pr-3", children: _jsx(StepTreeView, { tree: tree }) }) })), _jsx("div", { className: "mt-2 border-t border-border pt-2", children: _jsx(ProbePanel, { send: sendCommand }) })] })] }) })] })] }));
}
/** Page-captured test-author frame for a result (falls back to its own stack). */
function resolveRecordStack(details, result) {
    for (const bucket of [...details.values()].reverse()) {
        const record = bucket.get(result.spec);
        if (record)
            return resolveSpecStack(record.error, record.tests)?.stack;
    }
    // WS-only fallback: the spec/result error object keeps its own stack (a
    // launcher-wrapped one today — the drawer degrades honestly on it).
    return resolveSpecStack(typeof result.error === 'object' ? result.error : undefined)?.stack;
}
const rootEl = document.getElementById('root');
if (rootEl) {
    createRoot(rootEl).render(_jsx(ConsoleApp, {}));
}
/** Grouped rows show the basename (the header already carries the directory). */
function specLabel(spec, grouped) {
    if (!grouped)
        return spec;
    const slash = spec.lastIndexOf('/');
    return slash > 0 ? spec.slice(slash + 1) : spec;
}
