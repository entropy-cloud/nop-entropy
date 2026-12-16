import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import React, { useState } from 'react';
import { Badge, Button, Collapsible, CollapsibleContent, CollapsibleTrigger } from '@nop-chaos/ui';
import { cn } from '@nop-chaos/ui';
// WT10 Phase 2 extraction (pre-registered in the plan: spec-panels.tsx was
// 442 lines, near the 500-line door): CommandTree/AssertionRow live here so
// the error-block depth rework and the proportional duration bars have a
// dedicated module. Styling contract: ✓✕ verdict marks live inside Badge
// (never bare clickable spans); all classes are prerender-derivable from
// props (hydration zero-mismatch invariant).
/** Wrap `locator(...)` occurrences in the failure hue (pure function of the
 * message string, so prerender and hydrate produce identical markup). */
export function withLocatorSpans(message) {
    const parts = [];
    const pattern = /locator\((?:"[^"]*"|'[^']*'|`[^`]*`)\)/g;
    let cursor = 0;
    for (const match of message.matchAll(pattern)) {
        if (match.index === undefined)
            continue;
        if (match.index > cursor)
            parts.push({ text: message.slice(cursor, match.index) });
        parts.push({ text: match[0], locator: true });
        cursor = match.index + match[0].length;
    }
    if (cursor < message.length)
        parts.push({ text: message.slice(cursor) });
    return parts;
}
export function AssertionRow({ assertion, semanticSlot }) {
    return (_jsxs("div", { className: cn('rounded border p-2 flux-panel-transition', assertion.passed ? '' : 'border-destructive'), "data-testid": "assertion-row", "data-passed": String(assertion.passed), children: [_jsxs("div", { className: "flex items-center gap-2 flex-wrap text-xs", children: [_jsx(Badge, { variant: assertion.passed ? 'secondary' : 'destructive', children: assertion.passed ? 'pass' : 'fail' }), _jsx(Badge, { variant: "outline", children: assertion.channel }), assertion.commandSeq === undefined ? _jsx(Badge, { variant: "outline", "data-testid": "spec-level-assertion", children: "spec \u7EA7" }) : null, assertion.semantic ? (_jsx(Badge, { variant: "outline", className: "border-none bg-muted/60", "data-testid": "render-tree-assertion", children: "\u6E32\u67D3\u6811\u65AD\u8A00" })) : null, _jsx("span", { className: "font-mono", children: _jsx("span", { "data-testid": "assertion-locator", className: assertion.passed ? undefined : 'text-fail', children: assertion.assertion }) }), assertion.durationMs !== undefined ? _jsxs("span", { className: "text-muted-foreground", children: [assertion.durationMs, "ms"] }) : null, assertion.expected !== undefined ? (_jsxs("span", { className: "text-muted-foreground", children: ["expected: ", _jsx("span", { className: "font-mono text-pass", "data-testid": "assertion-expected", children: assertion.expected })] })) : null, assertion.actual !== undefined ? (_jsxs("span", { className: "text-muted-foreground", children: ["received: ", _jsx("span", { className: "font-mono text-fail", "data-testid": "assertion-received", children: assertion.actual })] })) : null, assertion.message ? (_jsx("span", { className: "text-muted-foreground", children: withLocatorSpans(assertion.message).map((part) => part.locator ? (_jsx("span", { className: "font-mono text-fail", "data-testid": "assertion-message-locator", children: part.text }, `loc-${part.text}`)) : (_jsx(React.Fragment, { children: part.text }, part.text))) })) : null] }), semanticSlot] }));
}
// The semantic card stays owned by spec-panels (single clone owner with the
// trace why sidebar); a late import would create a module cycle, so the row
// accepts the prebuilt card as a `semanticSlot` child from spec-panels.
function collectMaxDuration(nodes, acc = { max: 0 }) {
    for (const node of nodes) {
        if (node.durationMs !== undefined && node.durationMs > acc.max)
            acc.max = node.durationMs;
        collectMaxDuration(node.children, acc);
    }
    return acc;
}
function durationRamp(ratio) {
    if (ratio >= 0.6)
        return 'long';
    if (ratio >= 0.25)
        return 'mid';
    return 'short';
}
function CommandTreeNode({ node, depth, assertions, maxDuration, traceKernelEventIds, onJumpToTrace, }) {
    const [open, setOpen] = useState(depth < 2);
    const [detailOpen, setDetailOpen] = useState(false);
    const [forensicsOpen, setForensicsOpen] = useState(false);
    const bound = assertions.filter((assertion) => assertion.commandSeq === node.id);
    const failedBound = bound.filter((assertion) => !assertion.passed);
    const hasForensics = node.detail !== undefined || node.result !== undefined;
    const inTrace = traceKernelEventIds?.has(node.id) ?? false;
    const ratio = maxDuration > 0 && node.durationMs !== undefined ? node.durationMs / maxDuration : 0;
    const widthPct = node.durationMs !== undefined ? Math.max(6, Math.round(ratio * 100)) : undefined;
    return (_jsxs(Collapsible, { open: open, onOpenChange: setOpen, className: "pl-3", children: [_jsxs("div", { className: "flex items-center gap-1.5 flex-wrap", "data-testid": "command-node", "data-node-id": node.id, "data-status": node.status ?? 'neutral', children: [_jsxs(CollapsibleTrigger, { className: "text-left text-xs font-mono hover:underline", children: [node.children.length > 0 ? (open ? '▾' : '▸') : '·', " ", node.kind, ": ", node.summary] }), node.status === 'fail' ? (_jsx(Badge, { variant: "destructive", className: "flux-status-badge text-[13px]", "data-status": "fail", "data-testid": "command-status", children: "fail" })) : null, node.status === 'pass' ? (_jsx(Badge, { className: "flux-status-badge text-[13px]", "data-status": "pass", "data-testid": "command-status", children: "pass" })) : null, node.durationMs !== undefined ? (_jsxs(_Fragment, { children: [_jsx("div", { className: "h-1 w-20 overflow-hidden rounded bg-muted", "data-testid": "command-duration-track", children: _jsx("div", { className: "flux-duration-bar", "data-ramp": durationRamp(ratio), style: { width: `${widthPct}%` }, "data-testid": "command-duration-bar" }) }), _jsxs("span", { className: "font-mono text-xs text-muted-foreground tabular-nums", "data-testid": "command-duration-text", children: [node.durationMs, "ms"] })] })) : null, node.actionType !== undefined ? _jsx(Badge, { variant: "outline", children: node.actionType }) : null, node.nodeId !== undefined ? _jsxs(Badge, { variant: "outline", children: ["node ", node.nodeId] }) : null, node.path !== undefined ? _jsx("span", { className: "text-xs text-muted-foreground font-mono", children: node.path }) : null, hasForensics ? (_jsx(Button, { size: "sm", variant: "outline", className: "h-5 px-1.5 text-[10px]", onClick: () => setForensicsOpen(!forensicsOpen), "data-testid": "command-forensics-toggle", "aria-expanded": forensicsOpen, children: forensicsOpen ? '收起取证' : '取证' })) : null, inTrace && onJumpToTrace ? (_jsx(Button, { size: "sm", variant: "ghost", className: "h-5 px-1.5 text-[10px]", onClick: () => onJumpToTrace(node.id), "data-testid": "command-trace-jump", title: "\u5728 trace \u65F6\u95F4\u8F74\u5B9A\u4F4D\u8BE5\u65F6\u523B\uFF08kernelEventId \u8054\u52A8\uFF09", children: "trace \u2197" })) : null, bound.length > 0 ? (_jsxs(_Fragment, { children: [_jsxs(Badge, { variant: failedBound.length > 0 ? 'destructive' : 'secondary', "data-testid": "command-assertion-count", children: ["\u65AD\u8A00 ", bound.length] }), _jsx(Button, { size: "sm", variant: "ghost", className: "h-5 px-1 text-xs", onClick: () => setDetailOpen(!detailOpen), "data-testid": "command-detail-toggle", children: detailOpen ? '收起' : '详情' })] })) : null] }), _jsxs(CollapsibleContent, { className: "flux-expand-transition", children: [forensicsOpen && hasForensics ? (_jsxs("div", { className: "mt-1 space-y-1 rounded border border-border-subtle bg-muted/30 p-2 text-xs", "data-testid": "command-forensics", children: [node.detail !== undefined ? (_jsxs("div", { "data-testid": "command-forensics-input", children: [_jsx("p", { className: "m-0 text-[11px] font-medium text-muted-foreground", children: "\u5165\u53C2 payload\uFF08kernel detail\uFF09" }), _jsx("pre", { className: "m-0 whitespace-pre-wrap rounded bg-muted/60 p-1.5 font-mono", "data-testid": "command-forensics-detail", children: node.detail })] })) : null, node.result !== undefined ? (_jsxs("div", { "data-testid": "command-forensics-result", children: [_jsxs("p", { className: "m-0 text-[11px] font-medium text-muted-foreground", children: ["\u6267\u884C\u7ED3\u679C / \u629B\u9519\u5BF9\u8C61\uFF08in-page \u5DF2\u8131\u654F exportedData\uFF09", node.resultTruncated ? _jsx(Badge, { variant: "outline", className: "ml-1.5", "data-testid": "command-forensics-truncated", children: "\u5DF2\u622A\u65AD\uFF084KB\uFF09" }) : null] }), _jsx("pre", { className: "m-0 max-h-40 overflow-auto overscroll-contain whitespace-pre-wrap rounded bg-muted/60 p-1.5 font-mono", "data-testid": "command-forensics-result-body", children: node.result })] })) : null] })) : null, detailOpen && bound.length > 0 ? (_jsx("div", { className: "mt-1 space-y-1", "data-testid": "command-detail", children: bound.map((assertion) => (_jsx(AssertionRow, { assertion: assertion }, `${assertion.channel}-${assertion.assertion}-${assertion.passed}-${assertion.expected ?? ''}-${assertion.actual ?? ''}`))) })) : null, node.children.map((child) => (_jsx(CommandTreeNode, { node: child, depth: depth + 1, assertions: assertions, maxDuration: maxDuration, traceKernelEventIds: traceKernelEventIds, onJumpToTrace: onJumpToTrace }, child.id)))] })] }));
}
export function CommandTree({ nodes, assertions = [], traceKernelEventIds, onJumpToTrace, }) {
    if (nodes.length === 0)
        return _jsx("p", { className: "text-xs text-muted-foreground", children: "\u65E0\u547D\u4EE4\u8BB0\u5F55" });
    const maxDuration = collectMaxDuration(nodes).max;
    return (_jsx("div", { "data-testid": "command-tree", children: nodes.map((node) => (_jsx(CommandTreeNode, { node: node, depth: 0, assertions: assertions, maxDuration: maxDuration, traceKernelEventIds: traceKernelEventIds, onJumpToTrace: onJumpToTrace }, node.id))) }));
}
