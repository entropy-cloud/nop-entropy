import type { RunSummary } from '../runner.js';
/**
 * Reporter interface v1 (stability promise): a reporter is a pure,
 * single-shot transform `RunSummary → ReporterOutput` invoked once at end of
 * run. No runner coupling, no IO of its own — the CLI prints `stdout` and
 * writes `files[]`. Extension strategy: adding a reporter = a new `name` in
 * the built-in registry plus optional `=path` argument parsing in
 * `resolveReporters`; out-of-process plugin loading is declared out-of-scope
 * (roadmap TR7).
 */
export interface FluxTestReporter {
    readonly name: string;
    report(summary: RunSummary): ReporterOutput;
}
export interface ReporterFileOutput {
    path: string;
    content: string;
}
export interface ReporterOutput {
    stdout?: string;
    files?: ReporterFileOutput[];
}
//# sourceMappingURL=types.d.ts.map