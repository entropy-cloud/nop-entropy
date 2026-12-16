export declare function defaultRunsDir(): string;
/** Create the run dir up front so mid-run artifacts land next to results.json;
 * the same runId is then consumed by persistRunHistory. */
export declare function createRunDir(options?: {
    runsDir?: string;
    specName?: string;
}): {
    runId: string;
    dir: string;
};
//# sourceMappingURL=run-dir.d.ts.map