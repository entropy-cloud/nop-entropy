import React from 'react';
import { type ViewerReport } from './types.js';
/** Loading/missing-data skeleton (WT7): replaces the bare text fallback that
 * previously ran when window.__FLUX_REPORT__ is absent at hydrate time. */
export declare function ViewerLoading({ note }: {
    note?: string;
}): React.JSX.Element;
export declare function ReportViewerApp({ report }: {
    report: ViewerReport;
}): React.JSX.Element;
//# sourceMappingURL=app.d.ts.map