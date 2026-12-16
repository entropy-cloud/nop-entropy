/**
 * JSON v2 (Decision: backward-compatible with v1) — v1 `results[].error` was a
 * plain message string; v2 keeps `error` as the message string byte-compatible
 * and carries the stack in the new `errorStack` field. Test/assertion-level
 * error objects stay as the TR1 model objects, unchanged.
 */
export function renderJsonV2(summary) {
    return JSON.stringify({
        engine: 'flux-test',
        version: 2,
        ...(summary.runId !== undefined ? { runId: summary.runId } : {}),
        ...(summary.runsDir !== undefined ? { runsDir: summary.runsDir } : {}),
        total: summary.results.length,
        passed: summary.passed,
        failed: summary.failed,
        exitCode: summary.exitCode,
        ...(summary.unattributedExceptions !== undefined ? { unattributedExceptions: summary.unattributedExceptions } : {}),
        results: summary.results.map((r) => ({
            spec: r.spec,
            status: r.status,
            durationMs: r.durationMs,
            error: r.error?.message,
            ...(r.error?.stack !== undefined ? { errorStack: r.error.stack } : {}),
            ...(r.assertions !== undefined ? { assertions: r.assertions } : {}),
            ...(r.artifacts !== undefined ? { artifacts: r.artifacts } : {}),
            ...(r.tests !== undefined ? { tests: r.tests } : {}),
            ...(r.diagnostics !== undefined ? { diagnostics: r.diagnostics } : {}),
        })),
    }, null, 2);
}
export function createJsonReporter(options = {}) {
    return {
        name: 'json',
        report: (summary) => {
            const content = renderJsonV2(summary);
            return options.path ? { files: [{ path: options.path, content }] } : { stdout: content };
        },
    };
}
