import React from 'react';
export declare function flakeRateTier(flakeRate: number): 0 | 1 | 2 | 3;
export declare function FlakeRateCell({ flakeRate }: {
    flakeRate: number;
}): React.JSX.Element;
/** Duration trend sparkline: one point per run, y = duration normalized to
 * [min, max] of the series itself (not the window max) so the shape reads. */
export declare function Sparkline({ series }: {
    series: Array<{
        runId: string;
        durationMs: number;
        failed?: number;
    }>;
}): React.JSX.Element | null;
//# sourceMappingURL=sparkline.d.ts.map