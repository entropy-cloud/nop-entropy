import type { RunSummary } from '../runner.js';
import { type FlakeStat, type TrendSummary } from '../flake-stats.js';
import type { FluxTestReporter } from './types.js';
import { type ViewerReport, type ViewerSpec } from './viewer/types.js';
interface HtmlReporterOptions {
    /** Report output directory (`--reporter html=<dir>`). */
    dir: string;
    /** Specs dir for best-effort code frames (CLI `--dir`). */
    specsDir?: string;
    /** Test hook: override the dist viewer bundle/css locations. */
    distDir?: string;
    now?: () => Date;
    /** Optional historical flake stats (TR5 `--flake-stats`); omitted keeps TR4 byte-identical output. */
    flakeStats?: FlakeStat[];
    /** Optional historical duration trend & failure top list (TR5); omitted omits the History tab. */
    trend?: TrendSummary;
    /** Window size used to compute flakeStats/trend. */
    historyWindow?: number;
}
/** Best-effort code frame: map a stack frame of the spec file back to source lines. */
export declare function buildCodeFrame(specName: string, error: {
    message: string;
    stack?: string;
} | undefined, specsDir?: string): ViewerSpec['codeFrame'];
export declare function buildViewerReport(summary: RunSummary, options?: {
    specsDir?: string;
    now?: () => Date;
    flakeStats?: FlakeStat[];
    trend?: TrendSummary;
    historyWindow?: number;
}): ViewerReport;
/** `</`-safe JSON embedding: escape every `<` so error text cannot break out of the script block. */
export declare function sanitizeEmbeddedJson(json: string): string;
export declare function createHtmlReporter(options: HtmlReporterOptions): FluxTestReporter;
export {};
//# sourceMappingURL=html.d.ts.map