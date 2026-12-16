import { jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useEffect, useMemo, useRef, useState } from 'react';
import { Badge, Button, ScrollArea } from '@nop-chaos/ui';
import { cn } from '@nop-chaos/ui';
import { alignFramesToAnchors, diffAdjacentCheckpoints, nearestAnchorSeq } from '../../trace.js';
import { EmptyState } from './empty-state.js';
/** Shared why-evidence list (WT3 dedup with SemanticCard — single clone owner). */
export function WhyEvidenceList({ evidence, testid, className }) {
    return (_jsx("ul", { className: cn('space-y-0.5', className), "data-testid": testid, children: evidence.map((entry) => (_jsxs("li", { className: "font-mono text-muted-foreground", children: ["[", entry.type, "] ", entry.target, " \u2014 ", entry.label] }, `${entry.type}-${entry.target}-${entry.label}`))) }));
}
function collectNodes(nodes, into) {
    for (const node of nodes ?? []) {
        if (node.nodeId !== undefined)
            into.set(node.id, node.nodeId);
        collectNodes(node.children, into);
    }
}
/** WT3 锚→why 关联 Decision: assertion `semantic.why` + `commandSeq` → WT1
 * command node `nodeId` → anchor `nodeId` match. Anchors carry no cid; when no
 * assertion bridges the nodeId the panel degrades honestly. */
export function buildNodeIdWhyIndex(tests) {
    const nodeIdsBySeq = new Map();
    for (const test of tests)
        collectNodes(test.commands, nodeIdsBySeq);
    const index = new Map();
    for (const test of tests) {
        for (const assertion of test.assertions ?? []) {
            const semantic = assertion.semantic;
            if (assertion.commandSeq === undefined || !semantic?.why || semantic.cid === undefined)
                continue;
            const nodeId = nodeIdsBySeq.get(assertion.commandSeq);
            if (nodeId !== undefined)
                index.set(nodeId, { cid: semantic.cid, why: semantic.why });
        }
    }
    return index;
}
/** Divergence step → input seq time → nearest anchor (honest empty set when
 * no inputs recorded — no fabricated highlight). */
export function computeDivergentAnchorSeqs(divergences, inputs, anchors) {
    const seqs = new Set();
    const bySeq = new Map(inputs.map((input) => [input.seq, input.at]));
    for (const divergence of divergences) {
        const at = bySeq.get(divergence.step);
        if (at === undefined)
            continue;
        const seq = nearestAnchorSeq(anchors, at);
        if (seq !== null)
            seqs.add(seq);
    }
    return seqs;
}
/** WT11 scope diff 读数升级：相邻 checkpoint 的 revisions（路径→修订号）数值
 * 前后对照。revisions 缺席（老 session/内核未记录）→ 如实空数组。 */
export function revisionChanges(checkpoints, fromStep, toStep) {
    const prev = checkpoints.find((checkpoint) => checkpoint.step === fromStep)?.revisions;
    const next = checkpoints.find((checkpoint) => checkpoint.step === toStep)?.revisions;
    if (!prev || !next)
        return [];
    const changes = [];
    for (const path of Object.keys(next)) {
        const before = prev[path];
        const after = next[path];
        if (before !== undefined && before !== after)
            changes.push({ path, from: before, to: after });
        else if (before === undefined)
            changes.push({ path, from: 0, to: after });
    }
    return changes;
}
function buildAnchorTree(anchors) {
    const nodes = new Map(anchors.map((anchor) => [anchor.seq, { anchor, children: [] }]));
    const roots = [];
    for (const anchor of anchors) {
        const parent = anchor.parentEventId !== undefined ? [...nodes.values()].find((node) => node.anchor.kernelEventId === anchor.parentEventId) : undefined;
        if (parent)
            parent.children.push(nodes.get(anchor.seq));
        else
            roots.push(nodes.get(anchor.seq));
    }
    return roots;
}
function AnchorRow({ node, activeSeq, divergent, onSelect, }) {
    const anchor = node.anchor;
    const isActive = anchor.seq === activeSeq;
    const isDivergent = divergent.has(anchor.seq);
    return (_jsxs("div", { children: [_jsxs("div", { "data-testid": "trace-anchor", "data-seq": anchor.seq, "data-divergent": isDivergent ? 'true' : undefined, role: "button", tabIndex: 0, className: cn('flex items-center gap-1.5 flex-wrap rounded px-1 py-0.5 cursor-pointer text-xs', isActive ? 'bg-primary/10 font-medium' : 'hover:bg-muted/50', isDivergent ? 'border border-destructive bg-destructive/5 text-destructive' : ''), onClick: () => onSelect(anchor.seq), onKeyDown: (event) => {
                    if (event.key === 'Enter' || event.key === ' ')
                        onSelect(anchor.seq);
                }, children: [_jsxs("span", { className: "font-mono", children: ["#", anchor.seq] }), _jsx("span", { className: "font-mono flux-anchor-kind", "data-kind": anchor.kind, children: anchor.kind }), _jsx("span", { className: "truncate max-w-80", children: anchor.summary }), anchor.nodeId !== undefined ? _jsxs(Badge, { variant: "outline", children: ["node ", anchor.nodeId] }) : null, isDivergent ? _jsx(Badge, { variant: "destructive", "data-testid": "trace-anchor-divergent", children: "\u5206\u6B67" }) : null] }), node.children.length > 0 ? (_jsx("div", { className: "pl-4 border-l ml-3", children: node.children.map((child) => (_jsx(AnchorRow, { node: child, activeSeq: activeSeq, divergent: divergent, onSelect: onSelect }, child.anchor.seq))) })) : null] }));
}
const DISCLOSURE_PIXEL = '像素级任意检视已放弃：trace 帧为 screencast 抽稀关键帧（每 4 帧取 1），失败边界仅单帧补帧';
const DISCLOSURE_COFRAME = '稀疏帧共帧：一帧可能覆盖多个内核事件，共帧时呈现覆盖事件数与区间，不虚构逐事件帧';
const DISCLOSURE_SEMANTIC = '语义补偿：帧缺失或锚无 cid 关联时以如实空态与降级文案呈现，不虚构数据';
const DISCLOSURE_SCOPE_DIFF = 'scope diff 密度：checkpoint 为每 5 个自动化步捕获（仅自动化分发驱动），无 checkpoint 步如实空态';
export function TracePanel({ spec, focusKernelEventId }) {
    const trace = spec.trace;
    const [cursor, setCursor] = useState(0);
    const [lastFocus, setLastFocus] = useState(undefined);
    const timelineRef = useRef(null);
    // WT11 kernelEventId 联动（命令树 → trace 时刻锚点）：锚 seq 由 kernelEventId
    // 反查，定位后滚动入视；反查不中（锚被截断/事件无锚）时如实维持现状。
    // cursor follows the focus prop via render-phase adjustment (props→state 派生，
    // 不走 effect setState 级联)；scrollIntoView 是外部系统同步，留在 effect。
    const anchors = useMemo(() => spec.trace?.anchors ?? [], [spec.trace]);
    if (focusKernelEventId !== undefined && focusKernelEventId !== null && focusKernelEventId !== lastFocus) {
        setLastFocus(focusKernelEventId);
        const index = anchors.findIndex((anchor) => anchor.kernelEventId === focusKernelEventId);
        if (index >= 0)
            setCursor(index);
    }
    useEffect(() => {
        if (focusKernelEventId === undefined || focusKernelEventId === null)
            return;
        const index = anchors.findIndex((anchor) => anchor.kernelEventId === focusKernelEventId);
        if (index < 0)
            return;
        const el = timelineRef.current?.querySelector(`[data-testid="trace-anchor"][data-seq="${anchors[index].seq}"]`);
        el?.scrollIntoView({ block: 'center' });
    }, [focusKernelEventId, anchors]);
    const whyIndex = buildNodeIdWhyIndex(spec.tests);
    const divergent = trace ? computeDivergentAnchorSeqs(spec.replay?.divergences ?? [], trace.inputs, trace.anchors) : new Set();
    if (!trace) {
        return (_jsx("div", { "data-testid": "trace-panel", children: _jsx(EmptyState, { note: "\u672C spec \u65E0 trace \u6570\u636E\uFF08\u4EC5\u5931\u8D25/\u8D85\u65F6 spec \u91C7\u96C6\uFF09", reason: "trace \u5F55\u5236\u4EC5\u5BF9\u5931\u8D25/\u8D85\u65F6 spec \u5F00\u542F\uFF1B\u6210\u529F spec \u4E0D\u5360\u7528\u91C7\u96C6\u9884\u7B97\u3002" }) }));
    }
    const alignment = alignFramesToAnchors(trace.frames, anchors, trace.origin);
    const transitions = diffAdjacentCheckpoints(trace.checkpoints);
    if (anchors.length === 0) {
        return (_jsxs("div", { className: "space-y-2", "data-testid": "trace-panel", children: [_jsx(EmptyState, { testid: "trace-empty", note: trace.absentNote ?? '本 spec 无内核事件锚（录制窗口内无内核活动）', reason: "\u5185\u6838\u4E8B\u4EF6\u951A\u7531 SessionEvent \u6D41\u951A\u5B9A\uFF1B\u5F55\u5236\u7A97\u53E3\u5185\u65E0\u5185\u6838\u6D3B\u52A8\u65F6\u5982\u5B9E\u7A7A\u6001\u3002" }), _jsx(DisclosureBlock, {})] }));
    }
    const activeIndex = Math.min(cursor, anchors.length - 1);
    const active = anchors[activeIndex];
    const tree = buildAnchorTree(anchors);
    const activeAlignment = alignment.anchors.find((entry) => entry.seq === active.seq);
    const activeFrame = activeAlignment?.frameIndex !== null && activeAlignment?.frameIndex !== undefined ? trace.frames[activeAlignment.frameIndex] : undefined;
    const activeFrameMeta = activeAlignment?.frameIndex !== null && activeAlignment?.frameIndex !== undefined ? alignment.frames[activeAlignment.frameIndex] : undefined;
    const activeFrameAligned = activeFrameMeta && activeAlignment ? alignment.anchors.filter((entry) => entry.frameIndex === activeFrameMeta.index) : [];
    const step = (delta) => setCursor(Math.max(0, Math.min(anchors.length - 1, activeIndex + delta)));
    const why = active.nodeId !== undefined ? whyIndex.get(active.nodeId) : undefined;
    return (_jsxs("div", { className: "space-y-3 rounded focus-visible:outline focus-visible:outline-2 focus-visible:outline-ring", "data-testid": "trace-panel", role: "group", "aria-label": "\u5185\u6838\u4E8B\u4EF6\u65F6\u95F4\u8F74\uFF08\u2190/\u2192 \u6B65\u8FDB\uFF09", tabIndex: 0, onKeyDown: (event) => {
            if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') {
                event.preventDefault();
                step(event.key === 'ArrowLeft' ? -1 : 1);
            }
        }, children: [_jsxs("div", { className: "flex items-center gap-2 flex-wrap text-xs", children: [_jsxs(Badge, { variant: "outline", children: ["\u951A ", anchors.length] }), _jsxs(Badge, { variant: "outline", children: ["\u5E27 ", trace.frames.length] }), _jsxs(Badge, { variant: "outline", children: ["checkpoint ", trace.checkpoints.length] }), trace.truncated ? _jsx(Badge, { variant: "outline", "data-testid": "trace-truncated", children: "\u4F1A\u8BDD\u5DF2\u622A\u65AD\uFF08\u843D\u76D8\u4E0A\u9650\uFF09" }) : null, trace.inlineTruncated ? _jsx(Badge, { variant: "outline", "data-testid": "trace-inline-truncated", children: "\u5185\u8054\u5DF2\u622A\u65AD\uFF08\u8F7B\u6570\u636E\u4E0A\u9650\uFF09" }) : null, trace.framesTruncated ? _jsx(Badge, { variant: "outline", "data-testid": "trace-frames-truncated", children: "\u5E27\u6587\u4EF6\u5DF2\u622A\u65AD\uFF08\u89E3\u7801\u4E0A\u9650 200\uFF0C\u5176\u4F59\u7559\u5728 video.json\uFF09" }) : null, trace.videoTruncated ? _jsx(Badge, { variant: "outline", children: "screencast \u5DF2\u622A\u65AD\uFF08600 \u5E27 / 32MB\uFF09" }) : null, trace.absentNote ? _jsx("span", { className: "text-muted-foreground", "data-testid": "trace-absent-note", children: trace.absentNote }) : null] }), _jsx(DisclosureBlock, {}), _jsxs("div", { className: "flex items-center gap-2", children: [_jsx(Button, { size: "sm", variant: "outline", onClick: () => step(-1), "data-testid": "trace-step-back", children: "\u2190 \u524D\u4E00\u6B65" }), _jsx(Button, { size: "sm", variant: "outline", onClick: () => step(1), "data-testid": "trace-step-forward", children: "\u540E\u4E00\u6B65 \u2192" }), _jsxs("span", { className: "text-xs text-muted-foreground", children: [activeIndex + 1, " / ", anchors.length] })] }), _jsxs("div", { className: "grid gap-3 md:grid-cols-2", children: [_jsxs("div", { children: [_jsx("p", { className: "mb-1 text-sm font-medium", children: "\u5185\u6838\u4E8B\u4EF6\u65F6\u95F4\u8F74" }), _jsx(ScrollArea, { className: "max-h-72 rounded border p-1", "data-testid": "trace-timeline", children: _jsx("div", { ref: timelineRef, className: "pr-3", children: tree.map((node) => (_jsx(AnchorRow, { node: node, activeSeq: active.seq, divergent: divergent, onSelect: (seq) => setCursor(anchors.findIndex((anchor) => anchor.seq === seq)) }, node.anchor.seq))) }) })] }), _jsxs("div", { className: "space-y-3", children: [_jsxs("div", { className: "rounded border p-2 space-y-1 text-xs", "data-testid": "trace-detail", children: [_jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [_jsxs(Badge, { variant: "secondary", children: ["#", active.seq] }), _jsx(Badge, { variant: "outline", children: active.kind }), active.actionType !== undefined ? _jsx(Badge, { variant: "outline", children: active.actionType }) : null, active.rendererType !== undefined ? _jsx(Badge, { variant: "outline", children: active.rendererType }) : null] }), _jsx("p", { className: "font-mono break-all", children: active.summary }), _jsxs("p", { className: "text-muted-foreground", children: ["t=+", active.at, "ms \u00B7 kernelEventId ", active.kernelEventId, active.path !== undefined ? ` · path ${active.path}` : ''] })] }), _jsxs("div", { className: "rounded border p-2 space-y-1 text-xs", "data-testid": "trace-frame-lane", children: [_jsx("p", { className: "text-sm font-medium", children: "\u5E27\u6CF3\u9053" }), activeFrame ? (_jsxs("div", { className: "space-y-1", children: [activeFrame.kind === 'failure-boundary' ? _jsx(Badge, { variant: "destructive", "data-testid": "trace-frame-boundary", children: "\u5931\u8D25\u8FB9\u754C\u8865\u5E27" }) : null, _jsx("img", { src: `artifacts/${activeFrame.file}`, alt: `trace frame ${activeFrame.file}`, className: "max-w-full rounded border", "data-testid": "trace-frame-img" }), _jsxs("p", { className: "text-muted-foreground", children: ["artifacts/", activeFrame.file, activeFrameAligned.length > 1 ? (_jsxs("span", { "data-testid": "trace-frame-coverage", children: [" \u00B7 \u6B64\u5E27\u8986\u76D6 ", activeFrameAligned.length, " \u4E2A\u4E8B\u4EF6\uFF08\u5171\u5E27\u533A\u95F4 [+", activeFrameMeta.fromRel, "ms, ", Number.isFinite(activeFrameMeta.toRel) ? `+${activeFrameMeta.toRel}ms` : '末尾', ")\uFF09"] })) : null] })] })) : (_jsx("p", { className: "text-muted-foreground", "data-testid": "trace-frame-absent", children: "\u8BE5\u4E8B\u4EF6\u533A\u95F4\u65E0\u5E27\uFF08screencast \u62BD\u7A00/\u901A\u9053\u672A\u5F00\u542F\uFF09" }))] }), _jsxs("div", { className: "rounded border p-2 space-y-1 text-xs", "data-testid": "trace-scope-diff", children: [_jsx("p", { className: "text-sm font-medium", children: "\u6B65\u8FDB\u95F4 scope diff\uFF08\u76F8\u90BB checkpoint\uFF09" }), transitions.length === 0 ? (_jsx("p", { className: "text-muted-foreground", "data-testid": "trace-scope-diff-empty", children: "\u65E0 checkpoint \u8BB0\u5F55\uFF08\u6BCF 5 \u4E2A\u81EA\u52A8\u5316\u6B65\u6355\u83B7\uFF0C\u4EC5\u81EA\u52A8\u5316\u5206\u53D1\u9A71\u52A8\uFF09\u2014\u2014scope diff \u7A7A\u6001\u5982\u5B9E" })) : (transitions.map((transition) => (_jsxs("div", { className: "rounded bg-muted/30 p-1.5", "data-testid": "trace-scope-diff-transition", children: [_jsxs("p", { className: "font-mono text-muted-foreground", children: ["checkpoint step ", transition.fromStep, " \u2192 ", transition.toStep] }), transition.changes.length === 0 ? (_jsx("p", { className: "text-muted-foreground", children: "\u65E0\u8DEF\u5F84\u53D8\u5316" })) : (_jsx("ul", { children: transition.changes.map((change) => (_jsxs("li", { className: "font-mono", children: [change.path, " ", _jsx(Badge, { variant: change.kind === 'removed' ? 'destructive' : change.kind === 'added' ? 'default' : 'secondary', children: change.kind })] }, `${change.path}-${change.kind}`))) })), (() => {
                                                const revisions = revisionChanges(trace.checkpoints, transition.fromStep, transition.toStep);
                                                if (revisions.length === 0)
                                                    return null;
                                                return (_jsxs("p", { className: "mt-0.5 font-mono text-muted-foreground", "data-testid": "trace-scope-diff-revisions", children: ["revisions: ", revisions.map((change) => `${change.path} ${change.from}→${change.to}`).join(' · ')] }));
                                            })()] }, `${transition.fromStep}-${transition.toStep}`))))] }), _jsxs("div", { className: "rounded border p-2 space-y-1 text-xs", "data-testid": "trace-why", children: [_jsx("p", { className: "text-sm font-medium", children: "why \u4FA7\u680F" }), why ? (_jsxs("div", { "data-testid": "trace-why-card", children: [_jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [_jsx(Badge, { variant: "secondary", children: why.why.verdict }), _jsxs(Badge, { variant: "outline", children: ["confidence: ", why.why.confidence] }), _jsxs("span", { className: "text-muted-foreground font-mono", children: ["cid: ", String(why.cid)] })] }), why.why.evidence.length > 0 ? _jsx(WhyEvidenceList, { evidence: why.why.evidence, testid: "trace-why-evidence", className: "mt-1" }) : null] })) : (_jsx("p", { className: "text-muted-foreground", "data-testid": "trace-why-absent", children: active.nodeId === undefined ? '该锚无 nodeId，无法关联 cid，why 不可用' : '该锚无 cid 关联，why 不可用' }))] }), trace.provenance ? _jsx(ExecutionProvenancePanel, { provenance: trace.provenance }) : null] })] })] }));
}
function ExecutionProvenancePanel({ provenance }) {
    return (_jsxs("div", { className: "rounded border p-2 space-y-2 text-xs", "data-testid": "execution-provenance-panel", children: [_jsxs("div", { className: "flex items-center gap-2 flex-wrap", children: [_jsx("p", { className: "text-sm font-medium", children: "Execution Provenance" }), _jsx(Badge, { variant: "secondary", children: provenance.status }), provenance.evictedExecutions > 0 || provenance.evictedCommits > 0 ? (_jsxs(Badge, { variant: "outline", children: ["evicted: ", provenance.evictedExecutions, " executions / ", provenance.evictedCommits, " commits"] })) : null] }), provenance.executions.length > 0 ? (_jsx("ul", { className: "space-y-1", children: provenance.executions.map((exec) => (_jsxs("li", { className: "rounded bg-muted/30 p-1.5 font-mono space-y-0.5", children: [_jsxs("div", { children: [exec.executionId, " \u00B7 ", exec.actionType, " \u00B7 ", exec.scope, " \u00B7 ", exec.status, exec.reason ? ` (${exec.reason})` : '', " \u00B7 attempt ", exec.attempt, exec.transportAttempts !== undefined ? ` · transport ${exec.transportAttempts}` : '', exec.lateResult ? ' · lateResult' : ''] }), exec.source ? (_jsxs("div", { className: "text-muted-foreground", children: ["call: ", exec.source.assetId ?? 'unknown', exec.source.schemaRevision
                                    ? `@${exec.source.schemaRevision}`
                                    : exec.source.missingRevisionReason
                                        ? ` (${exec.source.missingRevisionReason})`
                                        : '', exec.source.authorPointer ? ` ${exec.source.authorPointer}` : ''] })) : null, exec.definitionSite ? (_jsxs("div", { className: "text-muted-foreground", children: ["def: ", exec.definitionSite.assetId ?? 'unknown', exec.definitionSite.schemaRevision
                                    ? `@${exec.definitionSite.schemaRevision}`
                                    : exec.definitionSite.missingRevisionReason
                                        ? ` (${exec.definitionSite.missingRevisionReason})`
                                        : '', exec.definitionSite.authorPointer ? ` ${exec.definitionSite.authorPointer}` : ''] })) : null] }, `${exec.executionId}-${exec.scope}-${exec.attempt}-${exec.status}-${exec.lateResult ? 'late' : 'settled'}`))) })) : null, provenance.commits.length > 0 ? (_jsx("ul", { className: "space-y-1", children: provenance.commits.map((commit) => (_jsxs("li", { className: "rounded bg-muted/20 p-1.5 font-mono", children: [commit.commitId, " \u00B7 ", commit.ownerKind, ":", commit.ownerId, " \u00B7 ", commit.origin, " \u00B7 ", commit.attribution, commit.executionId ? ` → ${commit.executionId}/${commit.attempt ?? 0}` : '', commit.paths.length > 0 ? ` [${commit.paths.join(', ')}]` : ''] }, commit.commitId))) })) : null] }));
}
function DisclosureBlock() {
    return (_jsxs("div", { className: "rounded border bg-muted/20 p-2 text-xs text-muted-foreground space-y-0.5", "data-testid": "trace-disclosure", children: [_jsx("p", { "data-testid": "trace-disclosure-pixel", children: DISCLOSURE_PIXEL }), _jsx("p", { "data-testid": "trace-disclosure-coframe", children: DISCLOSURE_COFRAME }), _jsx("p", { "data-testid": "trace-disclosure-semantic", children: DISCLOSURE_SEMANTIC }), _jsx("p", { "data-testid": "trace-disclosure-scope-diff", children: DISCLOSURE_SCOPE_DIFF })] }));
}
