import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useEffect, useState } from 'react';
import { Badge, Button, Input, Select, SelectContent, SelectItem, SelectTrigger, SelectValue, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tabs, TabsContent, TabsList, TabsTrigger } from '@nop-chaos/ui';
import { cn } from '@nop-chaos/ui';
import { collectTags, DEFAULT_FILTER_STATE, filterSpecs, parseFilterState, serializeFilterState } from './filters.js';
import { STATUS_ORDER, countByStatus } from './types.js';
import { MoonIcon, SearchIcon, SunIcon } from './icons.js';
import { STATUS_BADGE_VARIANT, SpecDetail, statusLabel } from './spec-panels.js';
import { HistoryPanel } from './history-panel.js';
import { EmptyState } from './empty-state.js';
// WT7 theme mechanism: `[data-mode='dark']` on :root is primary (playground
// precedent; tokens.css also accepts `.dark` as dual-form). Light is the
// deterministic prerender default; the first interactive effect applies the
// stored override or the system preference.
const VIEWER_MODE_KEY = 'flux-viewer-mode';
function SkeletonBlock({ className }) {
    return _jsx("div", { className: cn('animate-pulse rounded bg-muted', className) });
}
/** Loading/missing-data skeleton (WT7): replaces the bare text fallback that
 * previously ran when window.__FLUX_REPORT__ is absent at hydrate time. */
export function ViewerLoading({ note }) {
    return (_jsxs("div", { className: "mx-auto max-w-6xl space-y-3 p-4", "data-testid": "viewer-loading", children: [_jsx(SkeletonBlock, { className: "h-6 w-56" }), _jsx(SkeletonBlock, { className: "h-4 w-80" }), _jsxs("div", { className: "space-y-2 rounded border p-3", children: [_jsx(SkeletonBlock, { className: "h-4 w-full" }), _jsx(SkeletonBlock, { className: "h-4 w-11/12" }), _jsx(SkeletonBlock, { className: "h-4 w-4/5" })] }), note ? _jsx("p", { className: "text-xs text-muted-foreground", "data-testid": "viewer-loading-note", children: note }) : null] }));
}
function formatDuration(ms) {
    return ms >= 1000 ? `${(ms / 1000).toFixed(1)}s` : `${ms}ms`;
}
export function ReportViewerApp({ report }) {
    const [filters, setFilters] = useState(DEFAULT_FILTER_STATE);
    const [selected, setSelected] = useState(null);
    const [mode, setMode] = useState('light');
    // External synchronization (DOM attribute + localStorage) happens at event
    // time, not in an effect: the light default keeps prerender deterministic and
    // the single mount effect below applies the stored override / system
    // preference once interactive.
    const applyMode = (next) => {
        setMode(next);
        document.documentElement.dataset.mode = next;
        if (next === 'dark')
            window.localStorage.setItem(VIEWER_MODE_KEY, 'dark');
        else
            window.localStorage.removeItem(VIEWER_MODE_KEY);
    };
    // URL-hash persistence applies after mount only — the prerendered markup uses
    // default state so hydration never mismatches; hash wins once interactive.
    // Deferred a frame like the ui carousel precedent: synchronous setState in an
    // effect body triggers a cascading render (react-hooks/set-state-in-effect).
    useEffect(() => {
        const defer = (fn) => {
            if (typeof requestAnimationFrame === 'function')
                requestAnimationFrame(fn);
            else
                setTimeout(fn, 0);
        };
        defer(() => {
            setFilters(parseFilterState(window.location.hash));
            const stored = window.localStorage.getItem(VIEWER_MODE_KEY);
            const preferred = stored === 'dark' || stored === 'light' ? stored : window.matchMedia?.('(prefers-color-scheme: dark)').matches ? 'dark' : 'light';
            applyMode(preferred);
        });
    }, []);
    useEffect(() => {
        const serialized = serializeFilterState(filters);
        const next = serialized ? `#${serialized}` : '';
        if (window.location.hash !== next)
            window.history.replaceState(null, '', next || window.location.pathname);
    }, [filters]);
    // WT7 keyboard navigation: `/` focuses the search input, Escape drills back
    // from spec detail to the list (timeline ←/→ stepping lives in trace-viewer).
    useEffect(() => {
        const onKeyDown = (event) => {
            const target = event.target;
            const typing = target !== null && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable);
            if (event.key === '/' && !typing) {
                event.preventDefault();
                document.querySelector('[data-testid="search-input"]')?.focus();
            }
            else if (event.key === 'Escape' && !typing) {
                setSelected((prev) => (prev !== null ? null : prev));
            }
        };
        window.addEventListener('keydown', onKeyDown);
        return () => window.removeEventListener('keydown', onKeyDown);
    }, []);
    const counts = countByStatus(report.specs);
    const visible = filterSpecs(report.specs, filters);
    const maxDuration = Math.max(1, ...visible.map((spec) => spec.durationMs));
    const tags = collectTags(report.specs);
    const patch = (partial) => setFilters({ ...filters, ...partial });
    const toggleSpec = (spec) => setSelected((prev) => (prev === spec ? null : spec));
    const selectedSpec = selected !== null ? report.specs.find((s) => s.spec === selected) : undefined;
    const selectedVisible = selected !== null && visible.some((s) => s.spec === selected) && selectedSpec !== undefined;
    const hasFlakeStats = Boolean(report.history?.flakes) || report.specs.some((spec) => spec.tags.includes('flaky'));
    const flakyCount = report.specs.filter((spec) => spec.tags.includes('flaky')).length;
    const hasHistoryTab = Boolean(report.history?.trend);
    const specsView = (_jsxs(_Fragment, { children: [_jsxs("div", { className: "flex flex-wrap items-center gap-2", "data-testid": "filter-bar", children: [_jsxs("div", { className: "flex items-center gap-1", children: [_jsxs(Button, { size: "sm", className: "flux-chip", "data-tier": filters.status === 'all' ? 'active' : 'inactive', variant: filters.status === 'all' ? 'default' : 'ghost', onClick: () => patch({ status: 'all' }), children: ["all (", _jsx("span", { className: "flux-chip-count", "data-testid": "filter-count", children: report.specs.length }), ")"] }), STATUS_ORDER.map((status) => (_jsxs(Button, { size: "sm", className: "flux-chip", "data-tier": filters.status === status ? 'active' : 'inactive', variant: filters.status === status ? 'default' : 'ghost', onClick: () => patch({ status }), "data-testid": `filter-${status}`, children: [statusLabel(status), " (", _jsx("span", { className: "flux-chip-count", "data-testid": "filter-count", children: counts[status] }), ")"] }, status))), hasFlakeStats ? (_jsxs(Button, { size: "sm", className: "flux-chip", "data-tier": filters.tag === 'flaky' ? 'active' : 'inactive', variant: filters.tag === 'flaky' ? 'default' : 'ghost', onClick: () => patch({ tag: filters.tag === 'flaky' ? null : 'flaky' }), "data-testid": "filter-flaky", children: ["flaky (", _jsx("span", { className: "flux-chip-count", "data-testid": "filter-count", children: flakyCount }), ")"] })) : (_jsx(Button, { size: "sm", variant: "ghost", disabled: true, title: "flaky \u6807\u8BB0\u7531 TR5 \u5386\u53F2/flake \u7EDF\u8BA1\u56DE\u586B", children: "flaky" }))] }), _jsxs("div", { className: "relative", children: [_jsx(SearchIcon, { className: "flux-icon pointer-events-none absolute left-2 top-1/2 -translate-y-1/2 text-muted-foreground" }), _jsx(Input, { value: filters.query, placeholder: "\u641C\u7D22 spec / \u7528\u4F8B / \u9519\u8BEF\u6587\u672C\uFF08/ \u805A\u7126\uFF09", className: "w-64 pl-7", onChange: (event) => patch({ query: event.target.value }), "data-testid": "search-input" })] }), _jsxs(Select, { value: filters.sort, onValueChange: (value) => patch({ sort: value }), children: [_jsx(SelectTrigger, { className: "w-40", "data-testid": "sort-select", children: _jsx(SelectValue, {}) }), _jsxs(SelectContent, { children: [_jsx(SelectItem, { value: "default", children: "\u9ED8\u8BA4\u6392\u5E8F" }), _jsx(SelectItem, { value: "duration-desc", children: "\u65F6\u957F\u964D\u5E8F" }), _jsx(SelectItem, { value: "duration-asc", children: "\u65F6\u957F\u5347\u5E8F" })] })] }), tags.map((tag) => (_jsx(Badge, { variant: filters.tag === tag ? 'default' : 'outline', className: "cursor-pointer flux-panel-transition", onClick: () => patch({ tag: filters.tag === tag ? null : tag }), children: tag }, tag)))] }), (report.unattributedExceptions ?? []).length > 0 ? (_jsxs("div", { className: "rounded-lg border bg-muted/30 p-2 text-xs text-muted-foreground", "data-testid": "unattributed", children: ["\u672A\u5F52\u5C5E\u5F02\u5E38 ", report.unattributedExceptions.length, " \u6761\uFF1A", report.unattributedExceptions.map((e) => e.message ?? e.stackDigest ?? 'unknown').join(' · ')] })) : null, _jsxs(Table, { className: "flux-report-card table-fixed overflow-hidden", "data-testid": "spec-table", children: [_jsx(TableHeader, { children: _jsxs(TableRow, { children: [_jsx(TableHead, { className: "w-[88%]", children: "spec" }), _jsx(TableHead, { className: "w-[12%] text-right", children: "\u65F6\u957F" })] }) }), _jsx(TableBody, { children: visible.map((spec) => (_jsxs(TableRow, { className: "flux-spec-row relative cursor-pointer flux-row-hover flux-panel-transition focus-visible:outline focus-visible:outline-2 focus-visible:outline-ring", "data-testid": "spec-row", "data-spec": spec.spec, "data-selected": spec.spec === selected ? 'true' : undefined, role: "button", tabIndex: 0, "aria-expanded": spec.spec === selected, onClick: () => toggleSpec(spec.spec), onKeyDown: (event) => {
                                if (event.key === 'Enter' || event.key === ' ') {
                                    event.preventDefault();
                                    toggleSpec(spec.spec);
                                }
                            }, children: [_jsxs(TableCell, { className: "relative pl-4", children: [_jsx("span", { "aria-hidden": true, className: "flux-status-edge", "data-status": spec.status, "data-testid": "spec-status-edge" }), _jsx("div", { className: "flux-spec-row-title font-mono", children: spec.spec }), _jsxs("div", { className: "flux-spec-row-meta", "data-testid": "spec-row-meta", children: [_jsx(Badge, { variant: STATUS_BADGE_VARIANT[spec.status], className: "flux-status-badge mr-2", "data-status": spec.status, "data-testid": "spec-status-badge", children: statusLabel(spec.status) }), _jsxs("span", { className: "mr-2", children: [spec.tests.length, " ", spec.tests.length === 1 ? 'case' : 'cases'] }), spec.assertions ? (_jsxs("span", { className: spec.assertions.failed > 0 ? 'mr-2 text-fail' : 'mr-2', children: [spec.assertions.passed, "/", spec.assertions.passed + spec.assertions.failed, " assertions"] })) : null, spec.tags.map((tag) => (_jsx(Badge, { variant: "outline", className: "mr-1 h-4 px-1 text-[10px]", "data-testid": "spec-tag-badge", children: tag }, tag)))] })] }), _jsxs(TableCell, { className: "whitespace-nowrap text-right font-mono text-xs tabular-nums", children: [spec.durationMs, "ms", _jsx("div", { className: "mt-1 h-1 w-full overflow-hidden rounded bg-muted", "data-testid": "duration-bar-track", children: _jsx("div", { className: "h-full rounded bg-muted-foreground/50", "data-testid": "duration-bar", style: { width: `${Math.max(4, Math.round((spec.durationMs / maxDuration) * 100))}%` } }) })] })] }, spec.spec))) })] }), visible.length === 0 ? (_jsx(EmptyState, { note: "\u65E0\u5339\u914D spec\uFF08\u5F53\u524D\u7B5B\u9009\u6761\u4EF6\u4E0B\u6CA1\u6709\u7528\u4F8B\uFF09", reason: "\u8BD5\u8BD5\u6E05\u7A7A\u641C\u7D22\u6846\u3001\u5207\u6362\u72B6\u6001\u7B5B\u9009\u6216\u6E05\u9664 tag \u8FC7\u6EE4\u3002", testid: "empty-list", action: { label: '清除搜索并重置筛选', onClick: () => setFilters({ ...DEFAULT_FILTER_STATE }) } })) : null, selectedVisible ? _jsx(SpecDetail, { spec: selectedSpec }) : null] }));
    const passRate = report.total > 0 ? Math.round((report.passed / report.total) * 100) : 0;
    return (_jsxs("div", { className: "flux-report-surface mx-auto max-w-[1080px] p-4 space-y-6", "data-testid": "report-viewer", children: [_jsxs("section", { className: "flux-report-card p-5 space-y-4", "data-testid": "summary-card", children: [_jsxs("header", { className: "flex flex-wrap items-center gap-2", "data-testid": "summary-header", children: [_jsx("h1", { className: "flux-type-page-title m-0", "data-testid": "page-title", children: "Flux Test Report" }), report.runId ? _jsx("span", { className: "font-mono text-xs text-muted-foreground", children: report.runId }) : null, _jsx("span", { className: "flex-1" }), _jsxs(Button, { variant: "outline", size: "sm", "data-testid": "theme-toggle", "aria-pressed": mode === 'dark', onClick: () => applyMode(mode === 'dark' ? 'light' : 'dark'), children: [mode === 'dark' ? _jsx(MoonIcon, { className: "flux-icon" }) : _jsx(SunIcon, { className: "flux-icon" }), "\u4E3B\u9898\uFF1A", mode === 'dark' ? '暗' : '亮'] })] }), _jsxs("div", { className: "grid grid-cols-2 gap-3 sm:grid-cols-4", "data-testid": "stat-grid", children: [_jsxs("div", { className: "flux-stat-card", "data-tone": report.exitCode === 0 ? 'neutral' : 'fail', "data-testid": "stat-card-exit", children: [_jsx("p", { className: "m-0 flux-type-meta text-muted-foreground", children: "exit code" }), _jsx("p", { className: cn('m-0 flux-stat-value', report.exitCode === 0 ? '' : 'text-fail'), "data-testid": "exit-code", children: report.exitCode }), _jsx("p", { className: "m-0 flux-type-meta text-muted-foreground", children: report.exitCode === 0 ? '全部通过' : '存在失败' })] }), _jsxs("div", { className: "flux-stat-card", "data-tone": "pass", "data-testid": "stat-card-passed", children: [_jsx("p", { className: "m-0 flux-type-meta text-muted-foreground", children: "passed" }), _jsx("p", { className: "m-0 flux-stat-value", children: report.passed }), _jsxs("p", { className: "m-0 flux-type-meta text-muted-foreground", children: ["\u901A\u8FC7\u7387 ", passRate, "%"] })] }), _jsxs("div", { className: "flux-stat-card", "data-tone": report.failed > 0 ? 'fail' : 'neutral', "data-testid": "stat-card-failed", children: [_jsx("p", { className: "m-0 flux-type-meta text-muted-foreground", children: "failed" }), _jsx("p", { className: cn('m-0 flux-stat-value', report.failed > 0 ? 'text-fail' : ''), "data-testid": "failed-value", children: report.failed }), _jsxs("p", { className: "m-0 flux-type-meta text-muted-foreground", children: [report.total, " total"] })] }), _jsxs("div", { className: "flux-stat-card", "data-tone": "neutral", "data-testid": "stat-card-duration", children: [_jsx("p", { className: "m-0 flux-type-meta text-muted-foreground", children: "duration" }), _jsx("p", { className: "m-0 flux-stat-value-muted font-mono tabular-nums", children: formatDuration(report.durationMs) })] })] })] }), hasHistoryTab ? (_jsxs(Tabs, { defaultValue: "specs", "data-testid": "report-tabs", children: [_jsxs(TabsList, { children: [_jsxs(TabsTrigger, { value: "specs", className: "flux-tab-trigger", "data-testid": "tab-specs", children: ["\u7528\u4F8B (", report.specs.length, ")"] }), _jsxs(TabsTrigger, { value: "history", className: "flux-tab-trigger", "data-testid": "tab-history", children: ["\u5386\u53F2 (", report.history.trend.runsAnalyzed, ")"] })] }), _jsx(TabsContent, { value: "specs", className: "space-y-4", children: _jsxs("section", { className: "flux-report-card p-5 space-y-3", "data-testid": "list-card", children: [_jsx("h2", { className: "flux-type-section m-0", "data-testid": "list-section-title", children: "\u7528\u4F8B\u5217\u8868" }), specsView] }) }), _jsx(TabsContent, { value: "history", children: _jsx(HistoryPanel, { history: report.history }) })] })) : (_jsxs("section", { className: "flux-report-card p-5 space-y-3", "data-testid": "list-card", children: [_jsx("h2", { className: "flux-type-section m-0", "data-testid": "list-section-title", children: "\u7528\u4F8B\u5217\u8868" }), specsView] }))] }));
}
