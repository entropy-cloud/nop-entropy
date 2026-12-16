import React from 'react';
import type { CommandLogEntry } from '../command-tree.js';
/**
 * WT5 console live step tree: client-side incremental consumption of the
 * gateway kernel event stream. The runner rebuilds trees wholesale at window
 * close (`buildCommandTree`); the console anchors each arrival immediately and
 * binds arriving assertions to the most recent step (mirrors the runner's
 * `lastCommandSeq` attribution). Same shared parent/root semantics: an entry
 * whose parent has not arrived (or does not exist) lands at the root layer.
 */
export interface StepNode {
    id: number;
    parentId?: number;
    kind: string;
    summary: string;
    durationMs?: number;
    nodeId?: string;
    actionType?: string;
    rendererType?: string;
    path?: string;
    assertPassed: number;
    assertFailed: number;
    status?: 'pass' | 'fail';
    children: StepNode[];
}
export interface StepTree {
    nodes: Map<number, StepNode>;
    roots: StepNode[];
    /** seq of the most recent entry inserted — the assertion attach anchor. */
    lastSeq?: number;
}
export declare function createStepTree(): StepTree;
export declare function insertEntries(tree: StepTree, entries: CommandLogEntry[]): StepTree;
/** Bind an arriving assertion to the most recent step (absent anchor = spec-level, no-op). */
export declare function attachAssertion(tree: StepTree, passed: boolean): StepTree;
export declare function StepTreeView({ tree }: {
    tree: StepTree;
}): React.ReactElement;
//# sourceMappingURL=step-tree.d.ts.map