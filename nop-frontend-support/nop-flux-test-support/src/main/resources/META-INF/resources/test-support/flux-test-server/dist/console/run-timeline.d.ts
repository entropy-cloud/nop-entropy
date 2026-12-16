import React from 'react';
import type { StepTree } from './step-tree.js';
/**
 * WT13 P2 run-progress timeline: the Cypress command-timeline read, built on
 * data the console already holds. The live step tree carries each kernel
 * entry's `seq` and `durationMs`; this view draws them as proportional
 * segments of one bar (root entries in arrival order, duration-less entries
 * as zero-width ticks — they are markers, not work) plus a per-step legend
 * so a long spec shows where the wall time went while it runs.
 *
 * Retained after finish (collapsed by default once the run ends) so the
 * shape of a finished run stays inspectable; it is a read of the step tree,
 * not a second capture channel.
 */
interface TimelineSegment {
    seq: number;
    kind: string;
    summary: string;
    durationMs: number;
    /** Width share of the slowest step (0 for duration-less entries). */
    widthPct: number;
    status?: 'pass' | 'fail';
}
export declare function timelineSegments(tree: StepTree): TimelineSegment[];
export declare function RunTimeline({ tree, running }: {
    tree: StepTree;
    running: boolean;
}): React.ReactElement | null;
export {};
//# sourceMappingURL=run-timeline.d.ts.map