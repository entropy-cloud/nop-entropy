import { jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useState } from 'react';
import { Badge, Button, ScrollArea } from '@nop-chaos/ui';
export function timelineSegments(tree) {
    const segments = tree.roots.map((node) => ({
        seq: node.id,
        kind: node.kind,
        summary: node.summary,
        durationMs: node.durationMs ?? 0,
        widthPct: 0,
        ...(node.status !== undefined ? { status: node.status } : {}),
    }));
    const max = segments.reduce((acc, segment) => (segment.durationMs > acc ? segment.durationMs : acc), 0);
    if (max <= 0)
        return segments;
    for (const segment of segments)
        segment.widthPct = Math.round((segment.durationMs / max) * 100);
    return segments;
}
export function RunTimeline({ tree, running }) {
    const segments = timelineSegments(tree);
    // Running: always expanded. Finished: collapsed by default (kept as read).
    const [expandedFinished, setExpandedFinished] = useState(false);
    if (segments.length === 0)
        return null;
    const totalMs = segments.reduce((acc, segment) => acc + segment.durationMs, 0);
    const slowest = segments.reduce((acc, segment) => (acc === null || segment.durationMs > acc.durationMs ? segment : acc), null);
    const expanded = running || expandedFinished;
    return (_jsxs("section", { className: "mb-2 rounded border border-border-subtle px-2 py-1.5", "data-testid": "run-timeline", "data-collapsed": expanded ? 'false' : 'true', children: [_jsxs("div", { className: "flex flex-wrap items-center gap-2", children: [_jsx("span", { className: "text-[11px] font-medium", children: "\u8FD0\u884C\u65F6\u95F4\u8F74" }), _jsx(Badge, { variant: running ? 'default' : 'secondary', "data-testid": "run-timeline-phase", children: running ? '运行中' : '已完成' }), _jsxs("span", { className: "text-[11px] text-muted-foreground", "data-testid": "run-timeline-steps", children: [segments.length, " \u6B65"] }), totalMs > 0 ? _jsxs("span", { className: "text-[11px] text-muted-foreground", "data-testid": "run-timeline-total", children: ["\u03A3 ", totalMs, "ms"] }) : null, slowest && slowest.durationMs > 0 ? (_jsxs("span", { className: "truncate text-[11px] text-muted-foreground", "data-testid": "run-timeline-slowest", children: ["\u6700\u6162 ", slowest.durationMs, "ms \u00B7 ", slowest.summary] })) : null, !running ? (_jsx(Button, { size: "sm", variant: "ghost", className: "ml-auto h-5 px-1.5 text-[11px]", "data-testid": "run-timeline-toggle", "aria-expanded": expanded, onClick: () => setExpandedFinished((prev) => !prev), children: expanded ? '收起步骤' : '展开步骤' })) : null] }), _jsx("div", { className: "mt-1 flex h-2 w-full gap-px overflow-hidden rounded bg-muted", "data-testid": "run-timeline-track", role: "img", "aria-label": `运行时间轴：${segments.length} 步`, children: segments.map((segment) => (_jsx("div", { "data-testid": "run-timeline-segment", "data-seq": segment.seq, "data-width": segment.widthPct, "data-status": segment.status ?? 'unbound', title: `#${segment.seq} [${segment.kind}] ${segment.summary}${segment.durationMs > 0 ? ` · ${segment.durationMs}ms` : ''}`, className: segment.widthPct === 0 ? 'h-full w-px shrink-0 bg-muted-foreground/50' : segment.status === 'fail' ? 'flux-timeline-segment h-full min-w-[2px] bg-destructive/70' : 'flux-timeline-segment h-full min-w-[2px] bg-primary/60', style: segment.widthPct > 0 ? { flexGrow: segment.widthPct } : { flexGrow: 0 } }, segment.seq))) }), expanded ? (_jsx(ScrollArea, { className: "mt-1.5 max-h-48", "data-testid": "run-timeline-scroll", children: _jsx("ol", { className: "space-y-0.5 pr-3", "data-testid": "run-timeline-steps-list", children: segments.map((segment) => (_jsxs("li", { className: "flex items-center gap-2 text-[11px]", "data-testid": "run-timeline-step", children: [_jsxs("span", { className: "w-8 shrink-0 text-right font-mono text-muted-foreground", "data-testid": "run-timeline-step-seq", children: ["#", segment.seq] }), _jsxs("span", { className: "w-24 shrink-0 truncate font-mono opacity-70", children: ["[", segment.kind, "]"] }), _jsx("span", { className: "min-w-0 flex-1 truncate", title: segment.summary, children: segment.summary }), _jsx("span", { className: "h-1 w-20 shrink-0 overflow-hidden rounded bg-muted", "data-testid": "run-timeline-step-track", children: _jsx("span", { className: segment.status === 'fail' ? 'flux-duration-bar block h-full bg-destructive' : 'flux-duration-bar block h-full', "data-testid": "run-timeline-step-bar", "data-width": segment.widthPct, style: { width: `${segment.widthPct === 0 ? 0 : Math.max(6, segment.widthPct)}%` } }) }), _jsx("span", { className: "w-12 shrink-0 text-right tabular-nums text-muted-foreground", "data-testid": "run-timeline-step-duration", children: segment.durationMs > 0 ? `${segment.durationMs}ms` : '—' })] }, segment.seq))) }) })) : null] }));
}
