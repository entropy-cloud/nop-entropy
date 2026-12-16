import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useEffect, useRef, useState } from 'react';
import { Badge, Button, NativeSelect, NativeSelectOption, ScrollArea, Separator } from '@nop-chaos/ui';
import { FlakeTrendPanel } from './flake-panel.js';
import { ScopeDiffPanel } from './scope-diff.js';
export const DEFAULT_HISTORY_PAGE_SIZE = 20;
const HISTORY_PAGE_SIZE_OPTIONS = [10, 20, 30, 50];
export function DiagnosticsPage({ initialRunId }) {
    const [runs, setRuns] = useState([]);
    const [page, setPage] = useState(1);
    const [pageSize, setPageSize] = useState(DEFAULT_HISTORY_PAGE_SIZE);
    const [detail, setDetail] = useState(null);
    const [error, setError] = useState(null);
    const [flakeData, setFlakeData] = useState(null);
    const [flakeError, setFlakeError] = useState(null);
    const openedInitialRef = useRef(false);
    const historyListRef = useRef(null);
    const loadFlakes = async () => {
        try {
            const res = await fetch('/__flux_test__/api/flakes');
            if (!res.ok) {
                setFlakeError(`flake 统计读取失败：HTTP ${res.status}`);
                return;
            }
            setFlakeData((await res.json()));
            setFlakeError(null);
        }
        catch {
            setFlakeError('flake 统计读取失败');
        }
    };
    const refresh = async () => {
        try {
            const res = await fetch('/__flux_test__/api/runs');
            const data = (await res.json());
            setRuns(data.runs);
            setError(null);
        }
        catch {
            setError('历史 run 列表读取失败');
        }
        await loadFlakes();
    };
    useEffect(() => {
        void fetch('/__flux_test__/api/runs')
            .then((res) => res.json())
            .then((data) => setRuns(data.runs))
            .catch(() => setError('历史 run 列表读取失败'));
        void fetch('/__flux_test__/api/flakes')
            .then((res) => (res.ok ? res.json() : Promise.reject(new Error(`HTTP ${res.status}`))))
            .then((data) => setFlakeData(data))
            .catch(() => setFlakeError('flake 统计读取失败'));
    }, []);
    const openRun = async (runId) => {
        setError(null);
        try {
            const res = await fetch(`/__flux_test__/api/runs/${encodeURIComponent(runId)}`);
            if (!res.ok) {
                setError(`run 详情读取失败：HTTP ${res.status}`);
                return;
            }
            setDetail((await res.json()));
        }
        catch {
            setError('run 详情读取失败');
        }
    };
    // TR6 hash-anchor bootstrap: `#/runs/<runId>` cold-start opens the run detail.
    useEffect(() => {
        if (openedInitialRef.current || !initialRunId)
            return;
        openedInitialRef.current = true;
        // deferred off the effect tick — openRun sets state, and a sync call here
        // would cascade renders during the mount pass
        const timer = setTimeout(() => void openRun(initialRunId), 0);
        return () => clearTimeout(timer);
    }, [initialRunId]);
    const failedSpecs = detail ? detail.results.filter((r) => r.status === 'failed' || r.status === 'timeout') : [];
    const visualArtifacts = failedSpecs.flatMap((spec) => (spec.visual ?? []).map((artifact) => ({ spec: spec.spec, artifact })));
    const totalPages = Math.max(1, Math.ceil(runs.length / pageSize));
    const currentPage = Math.min(page, totalPages);
    const pageStart = (currentPage - 1) * pageSize;
    const visibleRuns = runs.slice(pageStart, pageStart + pageSize);
    const rangeStart = runs.length === 0 ? 0 : pageStart + 1;
    const rangeEnd = Math.min(pageStart + pageSize, runs.length);
    const goToPage = (nextPage) => {
        const clamped = Math.max(1, Math.min(totalPages, nextPage));
        setPage(clamped);
        historyListRef.current?.querySelector('[data-slot="scroll-area-viewport"]')?.scrollTo?.({ top: 0 });
    };
    return (_jsxs("div", { className: "flex min-h-0 flex-1 gap-4", "data-testid": "diagnostics-layout", children: [_jsxs("section", { ref: historyListRef, className: "flex min-h-0 w-[340px] shrink-0 flex-col gap-2", "data-testid": "history-section", children: [_jsxs("div", { className: "flex shrink-0 items-center justify-between", children: [_jsxs("h2", { className: "m-0 text-[13px] font-semibold", children: ["\u5386\u53F2\u8FD0\u884C\uFF08", runs.length, "\uFF09"] }), _jsx(Button, { size: "sm", variant: "outline", onClick: () => void refresh(), children: "\u5237\u65B0" })] }), error ? _jsx(Badge, { variant: "destructive", className: "shrink-0", children: error }) : null, runs.length === 0 ? (_jsx("div", { className: "text-xs opacity-60", children: "\u7A7A\u6001\uFF1A_tmp/flux-runs \u4E0B\u6682\u65E0\u6301\u4E45\u5316 run" })) : (_jsx(ScrollArea, { className: "min-h-0 flex-1", "data-testid": "history-list-scroll", children: _jsx("div", { className: "pr-3", children: visibleRuns.map((run) => (_jsxs("div", { "data-testid": "history-run-row", "data-selected": detail?.runId === run.runId ? 'true' : 'false', "aria-current": detail?.runId === run.runId ? 'true' : undefined, className: detail?.runId === run.runId
                                    ? 'flux-history-row-selected flex items-center justify-between gap-2 border-b border-border-subtle border-l-2 px-1 py-1.5'
                                    : 'flex items-center justify-between gap-2 border-b border-border-subtle border-l-2 border-l-transparent px-1 py-1.5', children: [_jsxs("span", { className: "flex min-w-0 flex-wrap items-center gap-1 font-mono text-[11px]", children: [_jsx("span", { className: "break-all", children: run.runId }), run.mode ? _jsx(Badge, { variant: "outline", children: run.mode }) : null, run.branch ? _jsx(Badge, { variant: "secondary", children: run.branch }) : null] }), _jsxs("span", { className: "flex shrink-0 items-center gap-1.5", children: [_jsx(Badge, { variant: run.failed > 0 ? 'destructive' : 'secondary', children: run.failed > 0 ? `${run.failed} failed` : 'passed' }), _jsx(Button, { size: "sm", variant: "ghost", onClick: () => void openRun(run.runId), children: "\u8BE6\u60C5" })] })] }, run.runId))) }) })), runs.length > 0 ? (_jsxs("div", { "data-testid": "history-pagination", className: "flex shrink-0 flex-wrap items-center justify-between gap-1.5 border-t border-border-subtle pt-2 text-[11px] text-muted-foreground", children: [_jsxs("div", { className: "flex items-center gap-1.5", children: [_jsxs("span", { "data-testid": "history-pagination-range", className: "tabular-nums", children: [rangeStart, "\u2013", rangeEnd, " / ", runs.length] }), _jsx(NativeSelect, { size: "sm", "aria-label": "\u6BCF\u9875\u663E\u793A\u6761\u6570", "data-testid": "history-page-size", value: String(pageSize), onChange: (event) => {
                                            setPageSize(Number(event.target.value));
                                            goToPage(1);
                                        }, className: "h-6 min-w-14 text-[11px]", children: HISTORY_PAGE_SIZE_OPTIONS.map((size) => (_jsxs(NativeSelectOption, { value: String(size), children: [size, "/\u9875"] }, size))) })] }), totalPages > 1 ? (_jsxs("div", { className: "flex items-center gap-1", children: [_jsx(Button, { size: "sm", variant: "outline", className: "h-6 px-2 text-[11px]", "data-testid": "history-page-prev", disabled: currentPage <= 1, onClick: () => goToPage(currentPage - 1), children: "\u4E0A\u4E00\u9875" }), _jsxs("span", { "data-testid": "history-page-indicator", className: "px-1 font-mono tabular-nums", children: [currentPage, "/", totalPages] }), _jsx(Button, { size: "sm", variant: "outline", className: "h-6 px-2 text-[11px]", "data-testid": "history-page-next", disabled: currentPage >= totalPages, onClick: () => goToPage(currentPage + 1), children: "\u4E0B\u4E00\u9875" })] })) : null] })) : null] }), _jsx(Separator, { orientation: "vertical", className: "h-full shrink-0" }), _jsx(ScrollArea, { className: "min-h-0 flex-1", "data-testid": "diagnostics-detail-scroll", children: _jsxs("section", { className: "flex flex-col gap-3 pr-3", children: [detail ? (_jsxs(_Fragment, { children: [_jsx("h2", { className: "m-0 text-[15px] font-semibold", "data-testid": "detail-title", children: "Run \u8BE6\u60C5" }), _jsxs("div", { className: "flex flex-wrap items-center gap-2", children: [_jsx(Badge, { variant: detail.failed > 0 ? 'destructive' : 'secondary', children: detail.failed > 0 ? 'failed' : 'passed' }), detail.mode ? _jsx(Badge, { variant: "outline", children: detail.mode }) : null, detail.branch ? _jsx(Badge, { variant: "secondary", children: detail.branch }) : null, _jsx("span", { className: "font-mono text-xs", children: detail.runId })] }), _jsxs("dl", { className: "m-0 grid grid-cols-2 gap-x-4 gap-y-1 text-xs sm:grid-cols-4", "data-testid": "detail-summary", children: [_jsxs("div", { children: [_jsx("dt", { className: "text-muted-foreground", children: "\u901A\u8FC7" }), _jsxs("dd", { className: "m-0 font-mono tabular-nums", children: [detail.passed, "/", detail.total] })] }), _jsxs("div", { children: [_jsx("dt", { className: "text-muted-foreground", children: "\u5931\u8D25" }), _jsx("dd", { className: "m-0 font-mono tabular-nums", children: detail.failed })] }), _jsxs("div", { children: [_jsx("dt", { className: "text-muted-foreground", children: "exit" }), _jsx("dd", { className: "m-0 font-mono tabular-nums", children: detail.exitCode })] }), _jsxs("div", { children: [_jsx("dt", { className: "text-muted-foreground", children: "baseUrl" }), _jsx("dd", { className: "m-0 truncate font-mono", title: detail.baseUrl, children: detail.baseUrl })] })] }), _jsx("h3", { className: "m-0 text-[13px] font-semibold", children: "\u5931\u8D25 spec \u660E\u7EC6" }), failedSpecs.length === 0 ? (_jsxs("div", { className: "rounded border border-dashed border-border-subtle px-2 py-3 text-xs text-muted-foreground", "data-testid": "detail-no-failures", children: ["\u8BE5 run \u5168\u90E8\u901A\u8FC7\uFF08", detail.passed, "/", detail.total, "\uFF09\uFF0C\u65E0\u5931\u8D25\u660E\u7EC6"] })) : (failedSpecs.map((spec) => (_jsxs("div", { className: "rounded border border-border p-2 text-xs", children: [_jsxs("div", { className: "flex items-center gap-2", children: [_jsx(Badge, { variant: "destructive", children: spec.status }), _jsxs("span", { children: [spec.spec, " (", spec.durationMs, "ms)"] })] }), _jsx("div", { className: "mt-1 whitespace-pre-wrap opacity-85", children: spec.error?.message ?? '（无错误详情）' }), detail ? _jsx(ScopeDiffPanel, { runId: detail.runId, spec: spec.spec }) : null, _jsxs("div", { className: "mt-1 opacity-70", children: ["DevSession \u8BCA\u65AD\u5305\uFF1A", spec.diagnostics?.sessionId
                                                    ? _jsxs("span", { children: ["sessionId ", _jsx("code", { className: "font-mono", children: spec.diagnostics.sessionId }), spec.diagnostics.replayUrl ? _jsxs(_Fragment, { children: [" \u00B7 ", _jsx("a", { href: spec.diagnostics.replayUrl, className: "text-ring underline", children: "\u56DE\u653E\u5165\u53E3" })] }) : ' · 回放入口预留（Deferred：M5 replayer URL scheme 定稿后接入）'] })
                                                    : _jsx("span", { children: "\u672A\u91C7\u96C6\u5230 sessionId\uFF08kernel \u672A\u9644\u7740\u6216\u9875\u9762\u63D0\u524D\u5173\u95ED\uFF09" })] })] }, spec.spec)))), _jsxs("h3", { className: "m-0 text-[13px] font-semibold", children: ["\u89C6\u89C9 diff \u753B\u5ECA\uFF08", visualArtifacts.length, "\uFF09"] }), visualArtifacts.length === 0 ? (_jsx("div", { className: "text-xs opacity-60", children: "\u7A7A\u6001\uFF1A\u8BE5\u5931\u8D25 run \u65E0 visual \u65AD\u8A00\u4EA7\u7269" })) : (visualArtifacts.map(({ spec, artifact }) => (_jsxs("div", { className: "flex flex-col gap-1.5 rounded border border-border p-2 text-xs", children: [_jsxs("div", { className: "flex items-center gap-2", children: [_jsx(Badge, { variant: artifact.kind === 'yiq-diff' ? 'destructive' : 'secondary', children: artifact.kind }), _jsx("span", { children: spec }), typeof artifact.diffRatio === 'number' ? _jsxs(Badge, { variant: "destructive", children: ["diffRatio ", artifact.diffRatio] }) : null] }), artifact.kind === 'screenshot-hash' ? (_jsxs("div", { className: "flex items-start gap-4", children: [_jsx(ArtifactImage, { runId: detail.runId, label: "base", imageRef: artifact.baseImageRef, hash: artifact.baseHash }), _jsx(ArtifactImage, { runId: detail.runId, label: "actual", imageRef: artifact.actualImageRef, hash: artifact.actualHash })] })) : null, _jsx("div", { className: "font-mono text-[11px] opacity-70", children: artifact.message })] }, `${spec}-${artifact.kind}-${artifact.actualHash ?? artifact.baseHash ?? artifact.diffRatio ?? 'plain'}`))))] })) : (_jsx("div", { className: "text-xs opacity-60", children: "\u5DE6\u4FA7\u9009\u62E9\u4E00\u4E2A\u5386\u53F2 run \u67E5\u770B\u5931\u8D25\u660E\u7EC6\u4E0E\u89C6\u89C9 diff \u753B\u5ECA" })), _jsx(Separator, {}), _jsx(FlakeTrendPanel, { data: flakeData, error: flakeError })] }) })] }));
}
function ArtifactImage({ runId, label, imageRef, hash }) {
    return (_jsxs("div", { className: "flex flex-col gap-1", children: [_jsxs("span", { className: "text-[11px] opacity-70", children: [label, hash ? ` · hash ${hash.slice(0, 12)}` : ''] }), imageRef ? (_jsx("img", { src: `/__flux_test__/api/runs/${encodeURIComponent(runId)}/artifacts/${encodeURIComponent(imageRef)}`, alt: `${label} screenshot`, className: "max-w-[260px] border border-border" })) : (_jsx("div", { className: "flex h-[60px] w-[200px] items-center justify-center border border-dashed border-border text-[11px] opacity-50", children: "\u56FE\u50CF\u4EA7\u7269\u9884\u7559\uFF08M3 \u91C7\u96C6\u9762\uFF09" }))] }));
}
