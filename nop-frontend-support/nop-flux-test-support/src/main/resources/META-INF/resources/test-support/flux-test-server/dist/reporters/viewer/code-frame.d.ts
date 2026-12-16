import React from 'react';
/**
 * Line-addressable code frame shared by the report viewer error tab and the
 * console failure drawer (WT13 P2). The two consumers carry different sources
 * — the report reads the compiled `spec.codeFrame`, the console parses a
 * `file:line:column` frame out of a runner stack — so the component takes
 * the resolved `{ source, startLine, errorLine }` and owns only the anatomy:
 * gutter numbers, `>` current-line marker, timeout-tone highlight.
 *
 * The testids stay verbatim (`code-frame` / `code-frame-line`) because the
 * report's visual-structure contract (wt10-visual-structure) pins them.
 */
export interface CodeFrameLine {
    source: string;
    startLine: number;
    errorLine: number;
}
export declare function CodeFrame({ frame, testid }: {
    frame: CodeFrameLine;
    testid?: string;
}): React.ReactElement;
//# sourceMappingURL=code-frame.d.ts.map