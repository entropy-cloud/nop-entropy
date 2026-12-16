import React from 'react';
import type { WhySemanticView } from '../../semantic.js';
import type { ViewerSpec, ViewerTest, ViewerTraceAnchor, ViewerTraceCheckpoint, ViewerTraceInput } from './types.js';
/** Shared why-evidence list (WT3 dedup with SemanticCard — single clone owner). */
export declare function WhyEvidenceList({ evidence, testid, className }: {
    evidence: WhySemanticView['evidence'];
    testid: string;
    className?: string;
}): React.JSX.Element;
/**
 * WT3 trace viewer panel (new module — app.tsx gains wiring only): kernel
 * event anchor timeline + step scrubbing, frame lane (screencast + failure
 * boundary), adjacent-checkpoint scope diff, why sidebar, divergence
 * highlighting, and the capability-boundary disclosure block.
 */
interface WhyLink {
    cid: string | number;
    why: WhySemanticView;
}
/** WT3 锚→why 关联 Decision: assertion `semantic.why` + `commandSeq` → WT1
 * command node `nodeId` → anchor `nodeId` match. Anchors carry no cid; when no
 * assertion bridges the nodeId the panel degrades honestly. */
export declare function buildNodeIdWhyIndex(tests: ViewerTest[]): Map<string, WhyLink>;
/** Divergence step → input seq time → nearest anchor (honest empty set when
 * no inputs recorded — no fabricated highlight). */
export declare function computeDivergentAnchorSeqs(divergences: ReadonlyArray<{
    step: number;
}>, inputs: ReadonlyArray<ViewerTraceInput>, anchors: ReadonlyArray<ViewerTraceAnchor>): Set<number>;
/** WT11 scope diff 读数升级：相邻 checkpoint 的 revisions（路径→修订号）数值
 * 前后对照。revisions 缺席（老 session/内核未记录）→ 如实空数组。 */
export declare function revisionChanges(checkpoints: ReadonlyArray<ViewerTraceCheckpoint>, fromStep: number, toStep: number): Array<{
    path: string;
    from: number;
    to: number;
}>;
export declare function TracePanel({ spec, focusKernelEventId }: {
    spec: ViewerSpec;
    focusKernelEventId?: number | null;
}): React.JSX.Element;
export {};
//# sourceMappingURL=trace-viewer.d.ts.map