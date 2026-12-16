import type { RunSummary } from '../runner.js';
import type { FluxTestReporter } from './types.js';
/**
 * JSON v2 (Decision: backward-compatible with v1) — v1 `results[].error` was a
 * plain message string; v2 keeps `error` as the message string byte-compatible
 * and carries the stack in the new `errorStack` field. Test/assertion-level
 * error objects stay as the TR1 model objects, unchanged.
 */
export declare function renderJsonV2(summary: RunSummary): string;
export declare function createJsonReporter(options?: {
    path?: string;
}): FluxTestReporter;
//# sourceMappingURL=json.d.ts.map