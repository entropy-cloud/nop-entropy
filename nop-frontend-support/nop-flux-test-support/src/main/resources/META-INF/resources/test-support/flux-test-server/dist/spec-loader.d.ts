import { type KernelTestPolicy } from './kernel-policy.js';
export interface BundledSpec {
    code: string;
    /** Spec-level kernel test mode policy (`export const kernelTestPolicy = {...}`); absent = mode off via spec. */
    kernelTestPolicy?: Partial<KernelTestPolicy>;
}
/**
 * Default driver source entry: the upstream dev-repo layout
 * (packages/flux-test-server/dist/cli.js → packages/flux-test-driver/src/index.ts).
 * Hosts that package the runner into another tree (JARs, dist bundles) can
 * override via `driverEntry` / `setDefaultDriverEntry()`.
 */
export declare function defaultDriverEntry(): string;
/**
 * Process-wide default driver source entry. Used when a call site does not
 * pass an explicit `driverEntry` (CLI `--driver-entry` / env
 * `FLUX_TEST_DRIVER_ENTRY` also flow through the explicit parameter).
 */
export declare function setDefaultDriverEntry(entry: string | undefined): void;
/**
 * Bundle a flux spec file (default-exports `async (ft) => void`) into a
 * self-contained IIFE exposing the handler on `__flux_spec__`.
 */
export declare function bundleStandalone(entryPath: string, globalName: string): Promise<BundledSpec>;
export declare function bundleSpec(specPath: string, driverEntry?: string): Promise<BundledSpec>;
/**
 * Full evaluate expression: expose handler, hand it the in-page `ft` global,
 * and enforce the default browser-error gate. A spec opts out per entry with
 * `export const ignoreConsoleErrors = (entry) => boolean`. A spec opts INTO
 * the kernel test mode per run with `export const kernelTestPolicy = {...}` —
 * merged over the launcher global (spec export wins for its run) and armed
 * before the handler runs so the mode covers every surface the spec mounts.
 */
export declare function specEvaluateExpression(bundled: BundledSpec): string;
export interface BundleCacheStats {
    hits: number;
    misses: number;
}
export interface BundleCache {
    bundleSpec(specPath: string, driverEntry?: string): Promise<BundledSpec>;
    bundleStandalone(entryPath: string, globalName: string): Promise<BundledSpec>;
    stats(): BundleCacheStats;
    /** Drop all cached bundles (debug aid; normal paths rely on metafile invalidation). */
    clear(): void;
}
/**
 * Dependency-aware in-memory bundle cache: esbuild `metafile: true` records
 * every transitive input file's `mtimeMs + size`; a cache entry survives only
 * when ALL transitive inputs are unchanged. Any change invalidates and rebuilds.
 */
export declare function createBundleCache(): BundleCache;
//# sourceMappingURL=spec-loader.d.ts.map