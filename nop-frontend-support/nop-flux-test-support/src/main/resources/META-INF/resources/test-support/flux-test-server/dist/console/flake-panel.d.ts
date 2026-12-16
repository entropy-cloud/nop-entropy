import React from 'react';
import { type FlakeStat, type TrendSummary } from '../flake-stats.js';
export interface FlakeApiResponse {
    window: number;
    requestedWindow?: number;
    runsAnalyzed: number;
    totalRuns: number;
    flakes: FlakeStat[];
    trend: TrendSummary;
}
export declare function FlakeTrendPanel({ data, error }: {
    data: FlakeApiResponse | null;
    error?: string | null;
}): React.ReactElement;
//# sourceMappingURL=flake-panel.d.ts.map