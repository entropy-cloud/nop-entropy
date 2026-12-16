import { build } from 'esbuild';
import { statSync } from 'node:fs';
import { readFile } from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { FluxTestError } from './errors.js';
async function buildWithMetafile(options) {
    return (await build({ ...options, metafile: true }));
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
async function buildSpecBundle(specPath, resolveDir) {
    const entry = await readFile(specPath, 'utf8');
    const driverEntry = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../../flux-test-driver/src/index.ts');
    const result = await buildWithMetafile({
        logLevel: 'silent',
        stdin: {
            contents: entry,
            resolveDir,
            sourcefile: specPath,
            loader: 'ts',
        },
        alias: {
            '@nop-chaos/flux-test-driver': driverEntry,
        },
        bundle: true,
        write: false,
        format: 'iife',
        platform: 'browser',
        globalName: '__flux_spec__',
        target: 'chrome120',
    });
    return { code: extractBundleCode(result, specPath), metafile: result.metafile };
}
/**
 * Bundle a flux spec file (default-exports `async (ft) => void`) into a
 * self-contained IIFE exposing the handler on `__flux_spec__`.
 */
export async function bundleStandalone(entryPath, globalName) {
    const { code } = await buildStandaloneBundle(entryPath, globalName);
    return { code };
}
export async function bundleSpec(specPath) {
    const { code } = await buildSpecBundle(specPath, specPath.replace(/[/\\][^/\\]+$/, ''));
    return { code };
}
/**
 * Full evaluate expression: expose handler, hand it the in-page `ft` global,
 * and enforce the default browser-error gate. A spec opts out per entry with
 * `export const ignoreConsoleErrors = (entry) => boolean`.
 */
export function specEvaluateExpression(bundled) {
    return `(function () {
${bundled.code}
;const __flux_spec_handler__ = __flux_spec__.default ?? __flux_spec__;
window.__FLUX_SPEC_IGNORE_ERRORS__ =
  typeof __flux_spec__.ignoreConsoleErrors === 'function' ? __flux_spec__.ignoreConsoleErrors : null;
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
        async bundleSpec(specPath) {
            const absSpec = path.resolve(specPath);
            const cached = specCache.get(absSpec);
            if (cached && isCacheEntryValid(cached)) {
                statsCounter.hits += 1;
                return { code: cached.code };
            }
            statsCounter.misses += 1;
            const { code, metafile } = await buildSpecBundle(absSpec, path.dirname(absSpec));
            specCache.set(absSpec, {
                code,
                fingerprints: fingerprintInputs(metafile?.inputs, [absSpec]),
            });
            return { code };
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
    };
}
