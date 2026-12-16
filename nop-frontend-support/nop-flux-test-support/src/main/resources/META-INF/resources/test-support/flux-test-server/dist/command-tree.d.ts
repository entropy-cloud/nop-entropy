/**
 * WT5 shared command-tree surface: the kernel event entries and the pure
 * parent/root resolution used by the runner (full rebuild at window close)
 * and the console (incremental live insert). The two consumption modes stay
 * separate; this module is the single owner of the shared shape and the
 * resolve-parent-or-root semantics (orphans land at the root layer).
 */
export interface CommandLogEntry {
    seq: number;
    parentId?: number;
    kind: string;
    summary: string;
    durationMs?: number;
    nodeId?: string;
    actionType?: string;
    rendererType?: string;
    path?: string;
    /** WT11 action forensics: kernel detail line (action input side / error detail). */
    detail?: string;
    /** WT11 action forensics: redacted exportedData as capped JSON text (result/throw side). */
    result?: string;
    resultTruncated?: boolean;
}
export interface CommandLogNode {
    id: number;
    parentId?: number;
    kind: string;
    summary: string;
    durationMs?: number;
    nodeId?: string;
    actionType?: string;
    rendererType?: string;
    path?: string;
    detail?: string;
    result?: string;
    resultTruncated?: boolean;
    /** WT1 Phase 3: derived from bound assertions — any failing → fail, all passing → pass, unbound → absent. */
    status?: 'pass' | 'fail';
    children: CommandLogNode[];
}
export declare function toCommandNode(entry: CommandLogEntry): CommandLogNode;
export declare function buildCommandTree(entries: CommandLogEntry[]): CommandLogNode[];
//# sourceMappingURL=command-tree.d.ts.map