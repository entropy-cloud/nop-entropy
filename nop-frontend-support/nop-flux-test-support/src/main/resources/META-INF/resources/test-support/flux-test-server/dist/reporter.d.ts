import type { RunSummary } from './runner.js';
/**
 * Facade kept for the historical import surface (`index.ts` re-export +
 * existing consumers). `reportToTerminal` is the upgraded case-level terminal
 * report; `reportToJson` emits JSON v2 (v1 field names kept).
 */
export declare function reportToTerminal(summary: RunSummary): string;
export declare function reportToJson(summary: RunSummary): string;
//# sourceMappingURL=reporter.d.ts.map