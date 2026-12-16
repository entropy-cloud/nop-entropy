export interface BundledSpec {
    code: string;
}
/**
 * Bundle a flux spec file (default-exports `async (ft) => void`) into a
 * self-contained IIFE exposing the handler on `__flux_spec__`.
 */
export declare function bundleStandalone(entryPath: string, globalName: string): Promise<BundledSpec>;
export declare function bundleSpec(specPath: string): Promise<BundledSpec>;
/**
 * Full evaluate expression: expose handler, hand it the in-page `ft` global,
 * and enforce the default browser-error gate. A spec opts out per entry with
 * `export const ignoreConsoleErrors = (entry) => boolean`.
 */
export declare function specEvaluateExpression(bundled: BundledSpec): string;
export interface BundleCacheStats {
    hits: number;
    misses: number;
}
export interface BundleCache {
    bundleSpec(specPath: string): Promise<BundledSpec>;
    bundleStandalone(entryPath: string, globalName: string): Promise<BundledSpec>;
    stats(): BundleCacheStats;
}
/**
 * Dependency-aware in-memory bundle cache: esbuild `metafile: true` records
 * every transitive input file's `mtimeMs + size`; a cache entry survives only
 * when ALL transitive inputs are unchanged. Any change invalidates and rebuilds.
 */
export declare function createBundleCache(): BundleCache;
//# sourceMappingURL=spec-loader.d.ts.map