import { statSync, existsSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
import { FluxTestError } from './errors.js';
import { extractSpecKernelPolicy } from './kernel-policy.js';
let esbuildPromise;
/**
 * Lazy esbuild loader. The runner may live inside a packaged tree (JAR
 * resources extracted on disk) where `node_modules` is not next to the CLI
 * file — so beyond the static/normal import we also retry from the CWD
 * (where the user's e2e project carries esbuild) and an explicit
 * `FLUX_TEST_ESBUILD` path (absolute path to the esbuild package dir or its
 * entry file).
 */
async function loadEsbuild() {
    if (!esbuildPromise) {
        esbuildPromise = (async () => {
            const candidates = [
                // R3.4（nop-entropy plan 2723）：优先 createRequire 加载——CJS 载入带 __filename，
                // 规避 import() 在部分解析路径下按 ESM 评估 esbuild main.js 导致
                // "esbuildCommandAndArgs: __filename is not defined"（install-check 路径探测）。
                () => {
                    const req = createRequire(path.join(process.cwd(), 'package.json'));
                    return Promise.resolve(req('esbuild'));
                },
                () => import('esbuild'),
                () => {
                    const resolved = createRequire(path.join(process.cwd(), 'package.json')).resolve('esbuild');
                    return import(`file://${resolved}`);
                },
                () => {
                    let entry = process.env.FLUX_TEST_ESBUILD;
                    if (!entry)
                        throw new Error('FLUX_TEST_ESBUILD is not set');
                    if (!existsSync(entry))
                        throw new Error(`FLUX_TEST_ESBUILD not found: ${entry}`);
                    try {
                        entry = createRequire(entry).resolve('esbuild');
                    }
                    catch {
                        // entry is already an entry file path
                    }
                    return import(`file://${entry}`);
                },
            ];
            let lastError;
            for (const candidate of candidates) {
                try {
                    return await candidate();
                }
                catch (error) {
                    lastError = error;
                }
            }
            throw new FluxTestError('cdp-request-failed', `esbuild is required to bundle flux-test specs but could not be resolved from the CLI, ` +
                `the current directory, or FLUX_TEST_ESBUILD: ${lastError instanceof Error ? lastError.message : String(lastError)}`);
        })();
    }
    return esbuildPromise;
}
async function buildWithMetafile(options) {
    const esbuild = await loadEsbuild();
    return (await esbuild.build({ ...options, metafile: true }));
}
function statStamp(filePath) {
    try {
        const st = statSync(filePath);
        return `${st.mtimeMs}:${st.size}`;
    }
    catch {
        return 'missing';
    }
}
function fingerprintInputs(inputs, extraFiles) {
    const fingerprints = new Map();
    for (const extra of extraFiles) {
        const abs = path.resolve(extra);
        fingerprints.set(abs, statStamp(abs));
    }
    if (!inputs)
        return fingerprints;
    for (const inputPath of Object.keys(inputs)) {
        const abs = path.isAbsolute(inputPath) ? inputPath : path.resolve(process.cwd(), inputPath);
        if (!fingerprints.has(abs)) {
            fingerprints.set(abs, statStamp(abs));
        }
    }
    return fingerprints;
}
function isCacheEntryValid(entry) {
    if (entry.fingerprints.size === 0)
        return false;
    for (const [filePath, stamp] of entry.fingerprints) {
        if (statStamp(filePath) !== stamp)
            return false;
    }
    return true;
}
function extractBundleCode(result, label) {
    const code = result.outputFiles?.[0]?.text;
    if (!code) {
        throw new FluxTestError('cdp-request-failed', `esbuild produced no output for ${label}`);
    }
    return code;
}
async function buildStandaloneBundle(entryPath, globalName) {
    const result = await buildWithMetafile({
        entryPoints: [entryPath],
        logLevel: 'silent',
        bundle: true,
        write: false,
        format: 'iife',
        platform: 'browser',
        globalName,
        target: 'chrome120',
    });
    return { code: extractBundleCode(result, entryPath), metafile: result.metafile };
}
/**
 * Default driver source entry: the upstream dev-repo layout
 * (packages/flux-test-server/dist/cli.js → packages/flux-test-driver/src/index.ts).
 * Hosts that package the runner into another tree (JARs, dist bundles) can
 * override via `driverEntry` / `setDefaultDriverEntry()`.
 */
export function defaultDriverEntry() {
    return path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../flux-test-driver/src/index.ts');
}
let defaultDriverEntryOverride;
/**
 * Process-wide default driver source entry. Used when a call site does not
 * pass an explicit `driverEntry` (CLI `--driver-entry` / env
 * `FLUX_TEST_DRIVER_ENTRY` also flow through the explicit parameter).
 */
export function setDefaultDriverEntry(entry) {
    defaultDriverEntryOverride = entry ? path.resolve(entry) : undefined;
}
function resolveDriverEntry(driverEntry) {
    return driverEntry ? path.resolve(driverEntry) : (defaultDriverEntryOverride ?? defaultDriverEntry());
}
async function buildSpecBundle(specPath, resolveDir, driverEntry) {
    const entry = await readFile(specPath, 'utf8');
    const kernelTestPolicy = extractSpecKernelPolicy(entry);
    const resolvedDriver = resolveDriverEntry(driverEntry);
    const result = await buildWithMetafile({
        logLevel: 'silent',
        stdin: {
            contents: entry,
            resolveDir,
            sourcefile: specPath,
            loader: 'ts',
        },
        alias: {
            '@nop-chaos/flux-test-driver': resolvedDriver,
        },
        bundle: true,
        write: false,
        format: 'iife',
        platform: 'browser',
        globalName: '__flux_spec__',
        target: 'chrome120',
    });
    return {
        code: extractBundleCode(result, specPath),
        metafile: result.metafile,
        ...(kernelTestPolicy ? { kernelTestPolicy } : {}),
    };
}
/**
 * Bundle a flux spec file (default-exports `async (ft) => void`) into a
 * self-contained IIFE exposing the handler on `__flux_spec__`.
 */
export async function bundleStandalone(entryPath, globalName) {
    const { code } = await buildStandaloneBundle(entryPath, globalName);
    return { code };
}
export async function bundleSpec(specPath, driverEntry) {
    const built = await buildSpecBundle(specPath, specPath.replace(/[/\\][^/\\]+$/, ''), driverEntry);
    return {
        code: built.code,
        ...(built.kernelTestPolicy ? { kernelTestPolicy: built.kernelTestPolicy } : {}),
    };
}
/**
 * Full evaluate expression: expose handler, hand it the in-page `ft` global,
 * and enforce the default browser-error gate. A spec opts out per entry with
 * `export const ignoreConsoleErrors = (entry) => boolean`. A spec opts INTO
 * the kernel test mode per run with `export const kernelTestPolicy = {...}` —
 * merged over the launcher global (spec export wins for its run) and armed
 * before the handler runs so the mode covers every surface the spec mounts.
 */
export function specEvaluateExpression(bundled) {
    return `(function () {
${bundled.code}
;const __flux_spec_handler__ = __flux_spec__.default ?? __flux_spec__;
window.__FLUX_SPEC_IGNORE_ERRORS__ =
  typeof __flux_spec__.ignoreConsoleErrors === 'function' ? __flux_spec__.ignoreConsoleErrors : null;
const __flux_spec_kernel_policy__ =
  __flux_spec__.kernelTestPolicy && typeof __flux_spec__.kernelTestPolicy === 'object'
    ? __flux_spec__.kernelTestPolicy
    : null;
if (__flux_spec_kernel_policy__) {
  window.__FLUX_TEST_KERNEL_POLICY__ = Object.assign(
    {},
    window.__FLUX_TEST_KERNEL_POLICY__,
    __flux_spec_kernel_policy__,
  );
  if (typeof window.__fluxArmKernelTestMode === 'function') window.__fluxArmKernelTestMode();
}
return Promise.resolve(__flux_spec_handler__(window.__FLUX_FT__)).then((__flux_result__) => {
  const __errors__ = (window.__FLUX_TEST_ERRORS__ || []).slice();
  const __ignore__ = window.__FLUX_SPEC_IGNORE_ERRORS__;
  const __unignored__ = __ignore__ ? __errors__.filter((entry) => !__ignore__(entry)) : __errors__;
  if (__unignored__.length > 0) {
    throw new Error(
      'unexpected browser errors (' + __unignored__.length + '):\\n' +
        __unignored__.map((entry) => '[' + entry.type + '] ' + entry.message).join('\\n'),
    );
  }
  return __flux_result__;
});
})();`;
}
/**
 * Dependency-aware in-memory bundle cache: esbuild `metafile: true` records
 * every transitive input file's `mtimeMs + size`; a cache entry survives only
 * when ALL transitive inputs are unchanged. Any change invalidates and rebuilds.
 */
export function createBundleCache() {
    const specCache = new Map();
    const standaloneCache = new Map();
    const statsCounter = { hits: 0, misses: 0 };
    return {
        async bundleSpec(specPath, driverEntry) {
            const absSpec = path.resolve(specPath);
            const cacheKey = driverEntry ? `${absSpec}::${path.resolve(driverEntry)}` : absSpec;
            const cached = specCache.get(cacheKey);
            if (cached && isCacheEntryValid(cached)) {
                statsCounter.hits += 1;
                return {
                    code: cached.code,
                    ...(cached.kernelTestPolicy ? { kernelTestPolicy: cached.kernelTestPolicy } : {}),
                };
            }
            statsCounter.misses += 1;
            const { code, metafile, kernelTestPolicy } = await buildSpecBundle(absSpec, path.dirname(absSpec), driverEntry);
            specCache.set(cacheKey, {
                code,
                ...(kernelTestPolicy ? { kernelTestPolicy } : {}),
                fingerprints: fingerprintInputs(metafile?.inputs, [absSpec]),
            });
            return {
                code,
                ...(kernelTestPolicy ? { kernelTestPolicy } : {}),
            };
        },
        async bundleStandalone(entryPath, globalName) {
            const absEntry = path.resolve(entryPath);
            const key = `${absEntry}::${globalName}`;
            const cached = standaloneCache.get(key);
            if (cached && isCacheEntryValid(cached)) {
                statsCounter.hits += 1;
                return { code: cached.code };
            }
            statsCounter.misses += 1;
            const { code, metafile } = await buildStandaloneBundle(absEntry, globalName);
            standaloneCache.set(key, {
                code,
                fingerprints: fingerprintInputs(metafile?.inputs, [absEntry]),
            });
            return { code };
        },
        stats() {
            return { ...statsCounter };
        },
        clear() {
            specCache.clear();
            standaloneCache.clear();
            statsCounter.hits = 0;
            statsCounter.misses = 0;
        },
    };
}
