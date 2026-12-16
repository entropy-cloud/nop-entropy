/**
 * WT5 shared command-tree surface: the kernel event entries and the pure
 * parent/root resolution used by the runner (full rebuild at window close)
 * and the console (incremental live insert). The two consumption modes stay
 * separate; this module is the single owner of the shared shape and the
 * resolve-parent-or-root semantics (orphans land at the root layer).
 */
export function toCommandNode(entry) {
    return {
        id: entry.seq,
        kind: entry.kind,
        summary: entry.summary,
        ...(entry.parentId !== undefined ? { parentId: entry.parentId } : {}),
        ...(entry.durationMs !== undefined ? { durationMs: entry.durationMs } : {}),
        ...(entry.nodeId !== undefined ? { nodeId: entry.nodeId } : {}),
        ...(entry.actionType !== undefined ? { actionType: entry.actionType } : {}),
        ...(entry.rendererType !== undefined ? { rendererType: entry.rendererType } : {}),
        ...(entry.path !== undefined ? { path: entry.path } : {}),
        ...(entry.detail !== undefined ? { detail: entry.detail } : {}),
        ...(entry.result !== undefined ? { result: entry.result } : {}),
        ...(entry.resultTruncated !== undefined ? { resultTruncated: entry.resultTruncated } : {}),
        children: [],
    };
}
export function buildCommandTree(entries) {
    const byId = new Map();
    for (const entry of entries) {
        byId.set(entry.seq, toCommandNode(entry));
    }
    const roots = [];
    for (const entry of entries) {
        const node = byId.get(entry.seq);
        const parent = entry.parentId !== undefined ? byId.get(entry.parentId) : undefined;
        if (parent)
            parent.children.push(node);
        else
            roots.push(node);
    }
    return roots;
}
