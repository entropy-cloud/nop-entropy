import { mkdirSync } from 'node:fs';
import path from 'node:path';
export function defaultRunsDir() {
    return path.resolve('_tmp/flux-runs');
}
function slugFromSpecName(specName) {
    return (specName?.replace(/\.flux-spec\.ts$/, '') ?? 'run').replace(/[^a-z0-9_-]+/gi, '-').slice(0, 60) || 'run';
}
/** Create the run dir up front so mid-run artifacts land next to results.json;
 * the same runId is then consumed by persistRunHistory. */
export function createRunDir(options = {}) {
    const stamp = new Date().toISOString().replace(/[:.]/g, '-');
    const runId = `${stamp}-${slugFromSpecName(options.specName)}`;
    const dir = path.join(options.runsDir ?? defaultRunsDir(), runId);
    mkdirSync(dir, { recursive: true });
    return { runId, dir };
}
