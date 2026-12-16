import type { FluxTestReporter } from './types.js';
import type { FlakeStat, TrendSummary } from '../flake-stats.js';
export type { FluxTestReporter, ReporterFileOutput, ReporterOutput } from './types.js';
export { renderTerminal } from './terminal.js';
export { renderJsonV2 } from './json.js';
export { renderJunitXml, escapeXml, cdata } from './junit.js';
export { renderGithubAnnotations, repoRelativeSpecPath } from './github.js';
export declare const BUILTIN_REPORTER_NAMES: readonly ['list', 'json', 'junit', 'github', 'html'];
interface ResolveReportersOptions {
    specsDir?: string;
    flakeStats?: FlakeStat[];
    trend?: TrendSummary;
    historyWindow?: number;
}
/**
 * Parse a `--reporter` combo like `list,junit=./report.xml,github` into
 * reporter instances. No IO here — file outputs are returned via
 * `ReporterOutput.files[]` for the caller (CLI) to write.
 */
export declare function resolveReporters(spec: string, options?: ResolveReportersOptions): FluxTestReporter[];
//# sourceMappingURL=index.d.ts.map