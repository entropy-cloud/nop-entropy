import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { Badge } from '@nop-chaos/ui';
export function createStepTree() {
    return { nodes: new Map(), roots: [], lastSeq: undefined };
}
function cloneAlongPath(tree, id) {
    const node = tree.nodes.get(id);
    if (!node)
        return;
    const copy = { ...node, children: [...node.children] };
    tree.nodes.set(id, copy);
    if (copy.parentId !== undefined) {
        cloneAlongPath(tree, copy.parentId);
        const parent = tree.nodes.get(copy.parentId);
        if (parent) {
            const index = parent.children.findIndex((child) => child.id === id);
            if (index >= 0)
                parent.children[index] = copy;
            else
                parent.children.push(copy);
            return;
        }
    }
    const rootIndex = tree.roots.findIndex((child) => child.id === id);
    if (rootIndex >= 0)
        tree.roots[rootIndex] = copy;
    else
        tree.roots.push(copy);
}
export function insertEntries(tree, entries) {
    const next = { nodes: new Map(tree.nodes), roots: [...tree.roots], lastSeq: tree.lastSeq };
    for (const entry of entries) {
        if (next.nodes.has(entry.seq))
            continue;
        const node = {
            id: entry.seq,
            kind: entry.kind,
            summary: entry.summary,
            ...(entry.parentId !== undefined ? { parentId: entry.parentId } : {}),
            ...(entry.durationMs !== undefined ? { durationMs: entry.durationMs } : {}),
            ...(entry.nodeId !== undefined ? { nodeId: entry.nodeId } : {}),
            ...(entry.actionType !== undefined ? { actionType: entry.actionType } : {}),
            ...(entry.rendererType !== undefined ? { rendererType: entry.rendererType } : {}),
            ...(entry.path !== undefined ? { path: entry.path } : {}),
            assertPassed: 0,
            assertFailed: 0,
            children: [],
        };
        next.nodes.set(entry.seq, node);
        const parent = entry.parentId !== undefined ? next.nodes.get(entry.parentId) : undefined;
        if (parent)
            parent.children.push(node);
        else
            next.roots.push(node);
        next.lastSeq = entry.seq;
    }
    return next;
}
/** Bind an arriving assertion to the most recent step (absent anchor = spec-level, no-op). */
export function attachAssertion(tree, passed) {
    const anchor = tree.lastSeq;
    if (anchor === undefined)
        return tree;
    const next = { nodes: new Map(tree.nodes), roots: [...tree.roots], lastSeq: anchor };
    cloneAlongPath(next, anchor);
    const node = next.nodes.get(anchor);
    if (!node)
        return next;
    if (passed)
        node.assertPassed += 1;
    else
        node.assertFailed += 1;
    node.status = node.assertFailed > 0 ? 'fail' : 'pass';
    return next;
}
function maxDurationOf(nodes, acc = 0) {
    for (const node of nodes) {
        if (node.durationMs !== undefined && node.durationMs > acc)
            acc = node.durationMs;
        acc = maxDurationOf(node.children, acc);
    }
    return acc;
}
function StepRow({ node, depth, maxDuration }) {
    return (_jsxs("div", { "data-testid": "step-node", "data-step-id": node.id, className: depth === 0 ? '' : 'ml-4 border-l border-border pl-2', children: [_jsxs("div", { className: "flex items-center gap-2 py-0.5 font-mono text-[11px]", children: [_jsxs("span", { className: "opacity-60", children: ["[", node.kind, "]"] }), _jsx("span", { children: node.summary }), node.durationMs !== undefined ? (_jsxs(_Fragment, { children: [_jsx("div", { className: "h-1 w-16 overflow-hidden rounded bg-muted", "data-testid": "step-duration-track", children: _jsx("div", { className: "flux-duration-bar", style: { width: `${Math.max(6, Math.round((maxDuration > 0 ? node.durationMs / maxDuration : 1) * 100))}%` }, "data-testid": "step-duration-bar" }) }), _jsxs(Badge, { variant: "outline", "data-testid": "step-duration", children: [node.durationMs, "ms"] })] })) : null, node.nodeId !== undefined ? _jsx(Badge, { variant: "secondary", "data-testid": "step-node-id", children: node.nodeId }) : null, node.actionType !== undefined ? _jsx(Badge, { variant: "secondary", children: node.actionType }) : null, node.rendererType !== undefined ? _jsx(Badge, { variant: "outline", children: node.rendererType }) : null, node.path !== undefined ? _jsx("span", { className: "opacity-50", children: node.path }) : null, node.status !== undefined ? (_jsx(Badge, { variant: node.status === 'fail' ? 'destructive' : 'secondary', className: "flux-status-badge text-[11px]", "data-status": node.status, "data-testid": "step-status", children: node.status === 'fail' ? 'fail' : 'pass' })) : null, node.assertPassed + node.assertFailed > 0 ? (_jsxs("span", { className: "opacity-70", "data-testid": "step-asserts", children: ["\u65AD\u8A00 ", node.assertPassed, "\u2713 / ", node.assertFailed, "\u2717"] })) : null] }), node.children.map((child) => (_jsx(StepRow, { node: child, depth: depth + 1, maxDuration: maxDuration }, child.id)))] }));
}
export function StepTreeView({ tree }) {
    const maxDuration = maxDurationOf(tree.roots);
    return (_jsx("div", { "data-testid": "step-tree", children: tree.roots.map((node) => (_jsx(StepRow, { node: node, depth: 0, maxDuration: maxDuration }, node.id))) }));
}
