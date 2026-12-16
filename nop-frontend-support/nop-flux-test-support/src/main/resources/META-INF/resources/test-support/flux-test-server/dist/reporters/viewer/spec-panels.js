import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import React, { useState } from 'react';
import { Badge, Button, ScrollArea, Table, TableBody, TableCell, TableHead, TableHeader, TableRow, Tabs, TabsContent, TabsList, TabsTrigger } from '@nop-chaos/ui';
import { cn } from '@nop-chaos/ui';
import { ActivityIcon, AlertTriangleIcon, BoxIcon, CameraIcon, CheckIcon, CircleCheckIcon, CircleXIcon, CopyIcon, ExternalLinkIcon, FlaskIcon, GlobeIcon, HistoryIcon, HourglassIcon, ListIcon, TerminalIcon } from './icons.js';
import { AssertionRow, CommandTree, withLocatorSpans } from './command-tree-panel.js';
import { TracePanel, WhyEvidenceList } from './trace-viewer.js';
import { DomReplayPanel } from './dom-replay.js';
import { NetworkPanel } from './network-panel.js';
import { ProbeSnapshotPanel } from './probe-snapshot.js';
import { CodeFrame } from './code-frame.js';
// WT10 Phase 2: CommandTree/AssertionRow extracted to command-tree-panel.tsx
// (pre-registered split — spec-panels was near the 500-line door). The
// semantic card stays here as the single clone owner and is injected into
// assertion rows via `semanticSlot`.
export const STATUS_BADGE_VARIANT = {
    passed: 'default',
    failed: 'destructive',
    timeout: 'destructive',
    'expected-failure': 'secondary',
};
export function statusBadgeVariant(status) {
    if (status >= 200 && status < 400)
        return 'default';
    if (status >= 400)
        return 'destructive';
    return 'secondary';
}
export function statusLabel(status) {
    return status === 'expected-failure' ? 'expected-failure' : status;
}
export async function copyText(text) {
    try {
        if (typeof navigator !== 'undefined' && navigator.clipboard) {
            await navigator.clipboard.writeText(text);
            return 'clipboard';
        }
    }
    catch {
        // file:// or permission-denied — fall through to the legacy path
    }
    try {
        const area = document.createElement('textarea');
        area.value = text;
        area.style.position = 'fixed';
        area.style.opacity = '0';
        document.body.appendChild(area);
        area.select();
        const ok = document.execCommand('copy');
        area.remove();
        return ok ? 'execCommand' : 'failed';
    }
    catch {
        return 'failed';
    }
}
export function CopyButton({ text, label }) {
    const [note, setNote] = useState('');
    return (_jsxs(Button, { variant: "outline", size: "sm", onClick: () => {
            void copyText(text).then((channel) => {
                if (channel === 'failed')
                    setNote('复制失败');
                else {
                    setNote('已复制');
                }
                setTimeout(() => setNote(''), 1500);
            });
        }, children: [note === '已复制' ? _jsx(CheckIcon, { className: "flux-icon" }) : _jsx(CopyIcon, { className: "flux-icon" }), note || label] }));
}
export { AssertionRow, CommandTree };
function ErrorDetail({ spec }) {
    const message = spec.error?.message ?? spec.tests.find((t) => t.error)?.error?.message ?? '(无错误信息)';
    const rawStack = spec.error?.stack ?? spec.tests.find((t) => t.error?.stack)?.error?.stack;
    // WT4 duplicate-render fix: the error-message pre is the single owner; stack
    // heads repeat the message head as `<messageHead>` / `Error: …` / `FluxTestError: …`
    // (the runner error message may itself embed the first at-frame, so compare head lines).
    const messageHead = message.split('\n')[0];
    const head = rawStack?.split('\n')[0] ?? '';
    const stack = rawStack && messageHead !== '(无错误信息)' && (head === messageHead || head.endsWith(`: ${messageHead}`))
        ? rawStack.slice(rawStack.indexOf('\n') + 1)
        : rawStack;
    const frame = spec.codeFrame;
    // Facts come from the failing assertion RECORD (expected/actual are captured
    // fields, scene-07 proven) — never from regexing the prose, which silently
    // missed every message that does not contain a literal `expected:` token.
    const failedAssertion = spec.tests.flatMap((test) => test.assertions ?? []).find((entry) => !entry.passed);
    const errorFacts = [];
    if (failedAssertion?.expected !== undefined)
        errorFacts.push({ label: 'Expected', value: failedAssertion.expected, tone: 'text-pass' });
    if (failedAssertion?.actual !== undefined)
        errorFacts.push({ label: 'Received', value: failedAssertion.actual, tone: 'text-fail' });
    if (errorFacts.length === 0)
        errorFacts.push(...extractErrorFacts(message));
    return (_jsxs("div", { className: "space-y-3", "data-testid": "error-detail", children: [_jsxs("div", { className: "flex items-center gap-2", children: [_jsx(CopyButton, { text: `${message}${stack ? `\n${stack}` : ''}`, label: "\u590D\u5236\u9519\u8BEF" }), frame ? _jsx("span", { className: "flux-type-meta text-muted-foreground", children: frame.disclaimer }) : null] }), _jsxs("div", { className: "rounded-lg border border-destructive/30 bg-destructive/5", "data-testid": "error-block", children: [_jsxs("pre", { className: "m-0 flex items-start gap-2 whitespace-pre-wrap p-3 flux-type-code font-medium", "data-testid": "error-message", children: [_jsx(AlertTriangleIcon, { className: "flux-icon mt-0.5 shrink-0 text-fail" }), withLocatorSpans(message).map((part) => part.locator ? (_jsx("span", { className: "text-fail font-semibold", "data-testid": "error-message-locator", children: part.text }, `loc-${part.text}`)) : (_jsx(React.Fragment, { children: part.text }, part.text)))] }), errorFacts.length > 0 ? (_jsx("dl", { className: "m-0 space-y-1 border-t border-destructive/20 px-3 py-2", "data-testid": "error-facts", children: errorFacts.map((fact) => (_jsxs("div", { className: "flex gap-2 text-xs", "data-testid": `error-fact-${fact.label}`, children: [_jsx("dt", { className: "w-20 shrink-0 pt-0.5 text-xs text-muted-foreground", children: fact.label }), _jsx("dd", { className: cn('m-0 flex-1 whitespace-pre-wrap break-words font-mono', fact.tone), children: fact.value })] }, fact.label))) })) : null] }), stack ? _jsx("pre", { className: "whitespace-pre-wrap rounded-lg border bg-muted/40 p-3 flux-type-code", "data-testid": "error-stack", children: stack }) : null, frame ? _jsx(CodeFrame, { frame: frame }) : null] }));
}
/** Pull Expected/Received/Timeout out of a raw assertion message so the error
 * block can present them as labelled rows instead of one run-on line. */
function extractErrorFacts(message) {
    const facts = [];
    const push = (label, value, tone) => {
        const trimmed = value?.trim();
        if (trimmed)
            facts.push({ label, value: trimmed, tone });
    };
    const expected = /expected[:\s]+"?([^"\n]*)"?/i.exec(message)?.[1];
    const received = /received[:\s]+"?([^"\n]*)"?/i.exec(message)?.[1];
    const timeout = /timeout[:\s]+(\d+\s*ms)/i.exec(message)?.[1];
    push('Expected', expected, 'text-pass');
    push('Received', received, 'text-fail');
    push('Timeout', timeout);
    return facts;
}
function ArtifactPanel({ spec }) {
    return (_jsxs("div", { className: "space-y-4", "data-testid": "artifact-panel", children: [_jsxs("div", { children: [_jsxs("p", { className: "mb-2 flex items-center gap-1.5 text-sm font-medium", children: [_jsx(CameraIcon, { className: "flux-icon text-muted-foreground" }), "\u5931\u8D25\u622A\u56FE\uFF08\u5355\u5E27\uFF09"] }), spec.screenshot && !spec.screenshotMissing ? (_jsxs("div", { children: [_jsx("img", { src: `artifacts/${spec.screenshot}`, alt: `failure screenshot of ${spec.spec}`, className: "max-w-full rounded border", "data-testid": "screenshot-img" }), _jsx("p", { className: "mt-1 text-xs text-muted-foreground", children: "TR2 \u91C7\u96C6\u4E3A\u5355\u5E27\u5931\u8D25\u622A\u56FE\uFF1Bbefore/after \u53CC\u5E27\u5BF9\u6BD4\u4F4D\u4E3A\u5360\u4F4D\u8BF4\u660E\uFF0C\u53CC\u5E27\u91C7\u96C6\u56DE\u8865\u968F TR2 Deferred \u89E6\u53D1\u3002" })] })) : (_jsx("p", { className: "text-xs text-muted-foreground", children: spec.screenshotMissing ? `截图文件缺失：${spec.screenshot}` : '本 spec 无失败截图' }))] }), _jsxs("div", { children: [_jsxs("p", { className: "mb-2 flex items-center gap-1.5 text-sm font-medium", children: [_jsx(FlaskIcon, { className: "flux-icon text-muted-foreground" }), "\u89C6\u9891\u5173\u952E\u5E27"] }), _jsx("p", { className: "text-xs text-muted-foreground", children: spec.video && !spec.videoMissing ? `关键帧 JSON：artifacts/${spec.video}` : spec.videoMissing ? `关键帧文件缺失：${spec.video}` : '未记录（--video 默认关）' })] })] }));
}
export function ConsolePanel({ spec }) {
    // WT10 call-log presentation: consecutive repeated lines dim to 60% with an
    // «N ×» counter badge; error-level entries carry the failure hue. Pure
    // function of the prerendered entries (hydration-safe).
    const consoleSorted = [...spec.console].sort((a, b) => a.at - b.at);
    const rows = [];
    for (const entry of consoleSorted) {
        const prev = rows[rows.length - 1];
        if (prev && prev.entry.text === entry.text && prev.entry.type === entry.type) {
            const runLength = prev.repeat + 1;
            for (const row of rows) {
                if (row.entry.text === entry.text && row.entry.type === entry.type) {
                    row.repeat = runLength;
                    row.lastOfRun = false;
                }
            }
            rows.push({ entry, repeat: runLength, dimmed: true, lastOfRun: true });
        }
        else {
            rows.push({ entry, repeat: 1, dimmed: false, lastOfRun: true });
        }
    }
    const [levelFilter, setLevelFilter] = useState('all');
    const [expandedRepeats, setExpandedRepeats] = useState(new Set());
    const firstAt = consoleSorted[0]?.at ?? 0;
    const levelCounts = consoleSorted.reduce((acc, entry) => {
        acc[entry.type] = (acc[entry.type] ?? 0) + 1;
        return acc;
    }, {});
    const visibleRows = rows.filter(({ entry }) => levelFilter === 'all' || entry.type === levelFilter || (levelFilter === 'log' && entry.type !== 'error'));
    const toggleRepeat = (key) => {
        setExpandedRepeats((prev) => {
            const next = new Set(prev);
            if (next.has(key))
                next.delete(key);
            else
                next.add(key);
            return next;
        });
    };
    return (_jsxs("div", { "data-testid": "console-panel", children: [spec.consoleTruncated ? _jsx(Badge, { variant: "outline", className: "mb-2", children: "\u6761\u76EE\u5DF2\u622A\u65AD\uFF08\u8D85\u51FA\u5185\u8054\u4E0A\u9650\uFF09" }) : null, spec.console.length === 0 ? (_jsx("p", { className: "text-xs text-muted-foreground", children: "\u65E0 console \u8BB0\u5F55" })) : (_jsxs(_Fragment, { children: [_jsx("p", { className: "m-0 mb-1 text-[11px] text-muted-foreground", "data-testid": "console-timebase", children: "\u65F6\u95F4\u8F74\u4EE5\u7528\u4F8B\u9996\u6761 console \u8BB0\u5F55\u4E3A +0ms \u57FA\u51C6" }), _jsxs("div", { className: "mb-2 flex items-center gap-1.5", "data-testid": "console-filter", children: [_jsx(TerminalIcon, { className: "flux-icon mr-0.5 text-muted-foreground" }), ['all', 'log', 'error'].map((level) => (_jsxs(Button, { size: "sm", variant: levelFilter === level ? 'default' : 'outline', className: "h-6 px-2 text-xs", "data-testid": `console-filter-${level}`, onClick: () => setLevelFilter(level), children: [level, level !== 'all' && levelCounts[level] ? _jsx("span", { className: "ml-1 opacity-70", children: levelCounts[level] }) : null] }, level)))] }), _jsx(ScrollArea, { className: "max-h-80 rounded-lg border", "data-testid": "console-log-scroll", children: _jsx("div", { className: "space-y-0.5 p-2 pr-5 font-mono flux-type-code", children: visibleRows.map(({ entry, repeat, dimmed, lastOfRun }) => {
                                const expandKey = `${entry.at}-${entry.text}`;
                                const expanded = expandedRepeats.has(expandKey);
                                return (_jsxs("div", { className: cn('relative flex items-start gap-2 py-0.5 pl-4', dimmed && !expanded && 'flux-call-dim', entry.type === 'error' && 'text-fail'), "data-testid": dimmed ? 'call-log-dim' : entry.type === 'error' ? 'call-log-error' : 'call-log-line', children: [_jsx("span", { "aria-hidden": true, className: cn('absolute left-0 top-0 bottom-0 w-1 rounded', entry.type === 'error' ? 'bg-destructive/70' : 'bg-muted-foreground/40') }), _jsxs("span", { className: "w-14 shrink-0 text-right text-[11px] tabular-nums text-muted-foreground", "data-testid": "call-log-at", children: ["+", entry.at - firstAt, "ms"] }), _jsxs("span", { className: "w-12 shrink-0 opacity-60", children: ["[", entry.type, "]"] }), _jsx("span", { className: "min-w-0 flex-1 whitespace-pre-wrap", children: entry.text }), repeat > 1 && lastOfRun ? (expanded ? (_jsx(Button, { variant: "ghost", size: "sm", className: "h-5 px-1.5 text-[10px]", "data-testid": "call-log-repeat-expand", onClick: () => toggleRepeat(expandKey), children: "\u6536\u8D77" })) : (_jsxs(Button, { variant: "outline", size: "sm", className: "ml-auto h-5 shrink-0 px-1.5 text-[10px]", "data-testid": "call-log-repeat-count", onClick: () => toggleRepeat(expandKey), children: ["\u25B8 ", repeat, " \u00D7"] }))) : null] }, expandKey));
                            }) }) })] }))] }));
}
function SemanticCard({ semantic, failed }) {
    const why = semantic.why;
    return (_jsxs("div", { className: cn('mt-1 rounded border p-2 space-y-2 text-xs flux-panel-transition', failed ? 'border-destructive bg-destructive/5' : 'bg-muted/30'), "data-testid": "semantic-card", children: [semantic.cid !== undefined ? _jsxs("div", { className: "text-muted-foreground", children: ["cid: ", _jsx("span", { className: "font-mono", children: String(semantic.cid) })] }) : null, semantic.scopePath !== undefined ? _jsxs("div", { className: "text-muted-foreground", children: ["scopePath: ", _jsx("span", { className: "font-mono", children: semantic.scopePath })] }) : null, semantic.schemaFrame ? (_jsxs("div", { className: "space-y-1", "data-testid": "schema-frame", children: [_jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [_jsx(Badge, { variant: "outline", children: "schema \u5E27" }), semantic.schemaFrame.rendererType !== undefined ? _jsxs(Badge, { variant: "outline", children: ["renderer: ", semantic.schemaFrame.rendererType] }) : null, semantic.schemaFrame.regionPath !== undefined ? _jsx("span", { className: "font-mono text-muted-foreground", children: semantic.schemaFrame.regionPath }) : null, semantic.schemaFrame.truncated ? _jsx(Badge, { variant: "outline", "data-testid": "schema-frame-truncated", children: "\u5DF2\u622A\u65AD" }) : null] }), semantic.schemaFrame.bindings && semantic.schemaFrame.bindings.length > 0 ? (_jsx("ul", { className: "space-y-0.5", "data-testid": "schema-frame-bindings", children: semantic.schemaFrame.bindings.map((binding) => (_jsx("li", { className: "font-mono text-muted-foreground", children: binding }, binding))) })) : null, _jsx("pre", { className: "whitespace-pre-wrap rounded bg-muted p-2 text-xs font-mono overflow-auto overscroll-contain max-h-64", "data-testid": "schema-frame-source", children: semantic.schemaFrame.schemaFragment })] })) : null, semantic.cid !== undefined && !semantic.schemaFrame ? (_jsx("div", { className: "text-muted-foreground", "data-testid": "schema-frame-absent", children: "schema \u5E27\u7F3A\u5E2D\uFF08\u672A\u6302\u8F7D/\u5185\u6838\u964D\u7EA7\uFF09" })) : null, why ? (_jsxs(_Fragment, { children: [_jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [_jsx(Badge, { variant: failed ? 'destructive' : 'secondary', "data-testid": "semantic-verdict", children: why.verdict }), _jsxs(Badge, { variant: "outline", children: ["confidence: ", why.confidence] }), why.screenshotTag ? _jsx(Badge, { variant: "outline", children: why.screenshotTag }) : null, why.truncated ? _jsx(Badge, { variant: "outline", children: "\u5217\u8868\u5DF2\u622A\u65AD\uFF08\u226420\uFF09" }) : null, failed ? _jsx("span", { className: "font-medium text-destructive", children: "\u4E3A\u4EC0\u4E48\u5931\u8D25" }) : null] }), why.parts.length > 0 ? (_jsxs(Table, { "data-testid": "semantic-parts", children: [_jsx(TableHeader, { children: _jsxs(TableRow, { children: [_jsx(TableHead, { children: "part" }), _jsx(TableHead, { children: "verdict" })] }) }), _jsx(TableBody, { children: why.parts.map((part) => (_jsxs(TableRow, { children: [_jsx(TableCell, { className: "font-mono", children: part.category }), _jsx(TableCell, { children: part.verdict })] }, part.category))) })] })) : null, why.evidence.length > 0 ? _jsx(WhyEvidenceList, { evidence: why.evidence, testid: "semantic-evidence" }) : null] })) : null] }));
}
function AssertionsPanel({ spec }) {
    const total = spec.tests.reduce((acc, test) => acc + (test.assertions?.length ?? 0), 0);
    return (_jsx("div", { className: "space-y-3", "data-testid": "assertions-panel", children: total === 0 ? (_jsx("p", { className: "text-xs text-muted-foreground", children: "\u672C spec \u65E0\u65AD\u8A00\u8BB0\u5F55" })) : (spec.tests.map((test) => (_jsxs("div", { className: "space-y-1", children: [_jsxs("p", { className: cn('text-sm', test.status === 'passed' ? 'text-muted-foreground' : 'font-medium'), children: [test.title, " (", test.durationMs, "ms)"] }), (test.assertions ?? []).map((assertion) => (_jsx(AssertionRow, { assertion: assertion, semanticSlot: assertion.semantic ? _jsx(SemanticCard, { semantic: assertion.semantic, failed: !assertion.passed }) : null }, `${test.title}-${assertion.channel}-${assertion.assertion}-${assertion.passed}-${assertion.actual ?? ''}`)))] }, test.title)))) }));
}
function ReplayPanel({ spec }) {
    return (_jsxs("div", { className: "space-y-3", "data-testid": "replay-panel", children: [spec.replayUrl ? (_jsxs("div", { className: "flex items-center gap-2 text-xs", children: [_jsx(Badge, { variant: "outline", children: "\u56DE\u653E\u5165\u53E3" }), _jsxs("a", { href: spec.replayUrl, className: "inline-flex items-center gap-1 font-mono text-primary underline", "data-testid": "replay-link", children: [spec.replayUrl, _jsx(ExternalLinkIcon, { className: "flux-icon" })] })] })) : spec.replayNote ? (_jsx("p", { className: "text-xs text-muted-foreground", "data-testid": "replay-note", children: spec.replayNote })) : null, spec.replay ? (_jsxs(_Fragment, { children: [_jsxs("div", { className: "flex items-center gap-2 text-xs flex-wrap", children: [_jsxs(Badge, { variant: spec.replay.steps > 0 ? 'secondary' : 'outline', children: ["steps: ", spec.replay.steps] }), spec.replay.bundle ? (_jsxs("span", { className: "text-muted-foreground", children: ["bundle\uFF1Akeyframes ", spec.replay.bundle.keyframes, " \u00B7 cdpFrames ", spec.replay.bundle.cdpFrames, " \u00B7 degraded ", spec.replay.bundle.degraded] })) : null, spec.replay.truncated ? _jsx(Badge, { variant: "outline", children: "\u5DF2\u622A\u65AD\uFF08steps \u226450 / divergences \u226420\uFF09" }) : null, spec.replay.error ? _jsx("span", { className: "text-destructive", children: spec.replay.error }) : null] }), spec.replay.divergences.length > 0 ? (_jsxs(Table, { "data-testid": "replay-divergences", children: [_jsx(TableHeader, { children: _jsxs(TableRow, { children: [_jsx(TableHead, { children: "\u6B65" }), _jsx(TableHead, { children: "\u8DEF\u5F84" }), _jsx(TableHead, { children: "\u671F\u671B" }), _jsx(TableHead, { children: "\u5B9E\u9645" })] }) }), _jsx(TableBody, { children: spec.replay.divergences.map((divergence) => (_jsxs(TableRow, { className: "bg-destructive/5", children: [_jsx(TableCell, { className: "font-mono text-xs", children: divergence.step }), _jsx(TableCell, { className: "font-mono text-xs", children: divergence.path }), _jsx(TableCell, { className: "font-mono text-xs", children: divergence.expected ?? '-' }), _jsx(TableCell, { className: "font-mono text-xs", children: divergence.actual ?? '-' })] }, `${divergence.step}-${divergence.path}-${divergence.expected ?? ''}-${divergence.actual ?? ''}`))) })] })) : (_jsx("p", { className: "text-xs text-muted-foreground", children: "\u56DE\u653E\u672A\u4EA7\u751F\u5206\u6B67\u70B9\uFF08\u8584/\u7A7A\u4F1A\u8BDD\u5982\u5B9E\u5448\u62A5\uFF09" }))] })) : (_jsx("p", { className: "text-xs text-muted-foreground", children: "\u672C spec \u65E0\u56DE\u653E\u8BC1\u636E\uFF08\u4EC5\u5931\u8D25/\u8D85\u65F6 spec \u91C7\u96C6\uFF09" }))] }));
}
/** Short ordinary-language statement of what this spec's outcome means. */
function specHeadline(spec) {
    if (spec.status === 'failed') {
        const failed = spec.tests.flatMap((test) => test.assertions ?? []).filter((entry) => !entry.passed);
        const first = failed[0];
        if (first)
            return `${first.assertion} 未通过`;
        return spec.error?.message ? spec.error.message.split('\n')[0].slice(0, 120) : '用例失败';
    }
    if (spec.status === 'timeout')
        return '用例超时未完成';
    return '全部通过';
}
export function SpecDetail({ spec }) {
    // WT11 kernelEventId 联动：命令树节点 → trace 时刻锚点。Tabs 转受控以支持
    // 跨 tab 跳转；focusSeq 是瞬态信号，落到 TracePanel 后由其内部消化。
    const [activeTab, setActiveTab] = useState('error');
    const [focusKernelEventId, setFocusKernelEventId] = useState(null);
    const traceKernelEventIds = new Set((spec.trace?.anchors ?? []).map((anchor) => anchor.kernelEventId));
    const jumpToTrace = (seq) => {
        setFocusKernelEventId(seq);
        setActiveTab('trace');
    };
    return (_jsxs("div", { className: "rounded-lg border bg-card p-4 space-y-3 flux-fade-in", "data-testid": "spec-detail", children: [_jsxs("div", { className: "flex items-center gap-2", children: [_jsx(Badge, { variant: STATUS_BADGE_VARIANT[spec.status], className: "flux-status-badge", "data-status": spec.status, "data-testid": "spec-status-badge", children: statusLabel(spec.status) }), spec.status === 'passed' ? (_jsx(CircleCheckIcon, { className: "flux-icon text-pass" })) : spec.status === 'timeout' ? (_jsx(HourglassIcon, { className: "flux-icon text-timeout" })) : (_jsx(CircleXIcon, { className: "flux-icon text-fail" })), _jsx("span", { className: "flux-detail-headline block", "data-testid": "detail-headline", children: specHeadline(spec) })] }), _jsxs("div", { className: "flex items-center gap-2 flex-wrap text-xs", children: [_jsx("span", { className: "flux-type-meta font-mono text-muted-foreground", "data-testid": "detail-breadcrumb", children: spec.spec }), _jsxs("span", { className: "flux-type-meta text-muted-foreground", children: [spec.durationMs, "ms"] }), spec.tags.map((tag) => (_jsx(Badge, { variant: "outline", children: tag }, tag))), spec.assertions ? (_jsxs("span", { className: "flux-type-meta text-muted-foreground", children: ["\u65AD\u8A00 ", spec.assertions.passed, " \u901A\u8FC7 / ", spec.assertions.failed, " \u5931\u8D25"] })) : null, spec.kernelAttach && (!spec.kernelAttach.attached || !spec.kernelAttach.gatewayConnected) ? (_jsxs(Badge, { variant: "outline", className: "border-destructive text-destructive", "data-testid": "kernel-degraded", children: ["\u5185\u6838\u672A\u9644\u7740\uFF08degraded\uFF1Aattached ", String(spec.kernelAttach.attached), " / gateway ", String(spec.kernelAttach.gatewayConnected), "\uFF09\u2014 \u547D\u4EE4\u6811\u7F3A\u5931\u6216\u4E3A\u7A7A\u7CFB\u672A\u9644\u7740\uFF0C\u975E\u65E0\u64CD\u4F5C"] })) : null, spec.kernelAttach && spec.kernelAttach.dropped > 0 ? (_jsxs(Badge, { variant: "outline", "data-testid": "dropped-badge", children: ["dropped ", spec.kernelAttach.dropped, "\uFF08\u5185\u6838\u4E8B\u4EF6\u9650\u6D41\u4E22\u5F03\uFF0C\u5982\u5B9E\u5448\u62A5\uFF09"] })) : null] }), _jsxs(Tabs, { value: activeTab, onValueChange: setActiveTab, children: [_jsx(TabsList, { children: ['error', 'assertions', 'replay', 'console', 'network', 'screenshot', 'commands', 'trace', 'dom', 'probe'].map((tab) => {
                            const TAB_ICONS = { error: AlertTriangleIcon, assertions: CheckIcon, replay: HistoryIcon, console: TerminalIcon, network: GlobeIcon, screenshot: CameraIcon, commands: ListIcon, trace: ActivityIcon, dom: BoxIcon, probe: FlaskIcon };
                            const Icon = TAB_ICONS[tab];
                            return (_jsxs(TabsTrigger, { value: tab, className: "flux-tab-trigger", "data-testid": `detail-tab-${tab}`, children: [_jsx(Icon, { className: "flux-icon" }), tab === 'error' ? '错误' : tab === 'assertions' ? '断言' : tab === 'replay' ? '回放' : tab === 'commands' ? '命令树' : tab] }, tab));
                        }) }), _jsx(TabsContent, { value: "error", children: _jsx(ErrorDetail, { spec: spec }) }), _jsx(TabsContent, { value: "assertions", children: _jsx(AssertionsPanel, { spec: spec }) }), _jsx(TabsContent, { value: "replay", children: _jsx(ReplayPanel, { spec: spec }) }), _jsx(TabsContent, { value: "console", children: _jsx(ConsolePanel, { spec: spec }) }), _jsx(TabsContent, { value: "network", children: _jsx(NetworkPanel, { spec: spec }) }), _jsx(TabsContent, { value: "screenshot", children: _jsx(ArtifactPanel, { spec: spec }) }), _jsx(TabsContent, { value: "commands", children: spec.tests.map((test) => (_jsxs("div", { className: "mb-3", children: [_jsxs("p", { className: cn('flux-type-body', test.status === 'passed' ? 'text-muted-foreground' : 'font-medium'), children: [test.title, " (", test.durationMs, "ms)"] }), _jsx(CommandTree, { nodes: test.commands ?? [], assertions: test.assertions ?? [], traceKernelEventIds: traceKernelEventIds, onJumpToTrace: jumpToTrace })] }, test.title))) }), _jsx(TabsContent, { value: "trace", children: _jsx(TracePanel, { spec: spec, focusKernelEventId: focusKernelEventId }) }), _jsx(TabsContent, { value: "dom", children: _jsx(DomReplayPanel, { spec: spec }) }), _jsx(TabsContent, { value: "probe", children: _jsx(ProbeSnapshotPanel, { spec: spec }) })] })] }));
}
