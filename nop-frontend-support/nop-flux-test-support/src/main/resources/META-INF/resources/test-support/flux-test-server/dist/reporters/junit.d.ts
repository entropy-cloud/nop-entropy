import type { RunSummary } from '../runner.js';
import type { FluxTestReporter } from './types.js';
export declare function escapeXml(text: string): string;
/** CDATA body with the `]]>` close-sequence split so arbitrary text stays safe. */
export declare function cdata(text: string): string;
export declare function renderJunitXml(summary: RunSummary): string;
export declare function createJunitReporter(options?: {
    path?: string;
}): FluxTestReporter;
//# sourceMappingURL=junit.d.ts.map