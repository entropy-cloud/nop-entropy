import type { RunSummary } from '../runner.js';
import type { FluxTestReporter } from './types.js';
/** Spec paths in RunSummary are basenames; annotations need repo-root-relative paths. */
export declare function repoRelativeSpecPath(spec: string, cwd?: string): string;
export declare function renderGithubAnnotations(summary: RunSummary, cwd?: string): string;
export declare function createGithubReporter(): FluxTestReporter;
//# sourceMappingURL=github.d.ts.map