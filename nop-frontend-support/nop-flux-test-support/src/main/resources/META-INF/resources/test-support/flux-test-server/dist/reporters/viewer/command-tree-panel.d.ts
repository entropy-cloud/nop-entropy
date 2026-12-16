import React from 'react';
import type { ViewerAssertion, ViewerCommand } from './types.js';
/** Wrap `locator(...)` occurrences in the failure hue (pure function of the
 * message string, so prerender and hydrate produce identical markup). */
export declare function withLocatorSpans(message: string): Array<{
    text: string;
    locator?: boolean;
}>;
export declare function AssertionRow({ assertion, semanticSlot }: {
    assertion: ViewerAssertion;
    semanticSlot?: React.ReactNode;
}): React.JSX.Element;
export declare function CommandTree({ nodes, assertions, traceKernelEventIds, onJumpToTrace, }: {
    nodes: ViewerCommand[];
    assertions?: ViewerAssertion[];
    /** WT11 kernelEventId 联动：anchor.kernelEventId 集合（命令 seq 与 kernel 事件 id 同空间）。 */
    traceKernelEventIds?: Set<number>;
    onJumpToTrace?: (seq: number) => void;
}): React.JSX.Element;
//# sourceMappingURL=command-tree-panel.d.ts.map