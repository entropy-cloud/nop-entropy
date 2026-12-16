import { lstatSync, mkdirSync, realpathSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { readShareEvidence } from '@nop-chaos/nop-debugger/share-evidence';
export const MAX_SHARE_RUN_BYTES = 262_144;
const MAX_SHARE_PACKAGES = 16;
export const SHARE_RUN_FILE = 'run.json';
function state(code, packages) {
    return code === 0 ? 'no-failures' : packages > 0 ? 'shared' : 'no-compliant-evidence';
}
function count(value) {
    return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= 0xffffffff;
}
export function readShareRun(text) {
    if (Buffer.byteLength(text) > MAX_SHARE_RUN_BYTES)
        throw new Error('share-budget');
    const parsed = JSON.parse(text);
    const fields = ['format', 'version', 'status', 'exitCode', 'passed', 'failed', 'packages'];
    if (!parsed || Object.keys(parsed).length !== fields.length || !fields.every((field) => Object.hasOwn(parsed, field)) ||
        parsed.format !== 'flux-share-run' || parsed.version !== 1 || !count(parsed.exitCode) || parsed.exitCode > 125 ||
        !count(parsed.passed) || !count(parsed.failed) || !Array.isArray(parsed.packages) || parsed.packages.length > MAX_SHARE_PACKAGES ||
        (parsed.exitCode === 0 && (parsed.failed !== 0 || parsed.packages.length !== 0)) ||
        parsed.packages.length > parsed.failed || parsed.status !== state(parsed.exitCode, parsed.packages.length) || text !== JSON.stringify(parsed)) {
        throw new Error('share-invalid');
    }
    const packages = parsed.packages.map((entry) => readShareEvidence(JSON.stringify(entry)));
    if (packages.some((entry) => !entry.events.length) || new Set(packages.map((entry) => entry.packageId)).size !== packages.length) {
        throw new Error('share-invalid');
    }
    return { ...parsed, packages };
}
function physicalPath(filename) {
    try {
        return realpathSync(filename);
    }
    catch (error) {
        if (error.code !== 'ENOENT')
            throw error;
        try {
            lstatSync(filename);
        }
        catch (missing) {
            if (missing.code !== 'ENOENT')
                throw missing;
            const parent = path.dirname(filename);
            if (parent !== filename)
                return path.join(physicalPath(parent), path.basename(filename));
        }
        throw new Error('share-directory');
    }
}
function contains(parent, child) {
    const rel = path.relative(parent, child);
    return rel === '' || (rel !== '..' && !rel.startsWith(`..${path.sep}`) && !path.isAbsolute(rel));
}
export function createShareRunOutput(shareOut, localRuns) {
    const directory = physicalPath(path.resolve(shareOut));
    const local = physicalPath(path.resolve(localRuns));
    if (contains(directory, local) || contains(local, directory))
        throw new Error('share-directory');
    mkdirSync(directory, { mode: 0o700 });
    const packages = new Map();
    return {
        collect(text) {
            if (packages.size >= MAX_SHARE_PACKAGES)
                return;
            try {
                const evidence = readShareEvidence(text);
                if (evidence.events.length)
                    packages.set(evidence.packageId, evidence);
            }
            catch {
                // Invalid evidence never falls back to local capture.
            }
        },
        finish(exitCode, passed, failed) {
            const accepted = exitCode === 0 ? [] : [...packages.values()].slice(0, failed);
            const build = () => ({ format: 'flux-share-run', version: 1, status: state(exitCode, accepted.length), exitCode, passed, failed, packages: accepted });
            let payload = build();
            let text = JSON.stringify(payload);
            while (Buffer.byteLength(text) > MAX_SHARE_RUN_BYTES && accepted.length) {
                accepted.pop();
                payload = build();
                text = JSON.stringify(payload);
            }
            readShareRun(text);
            writeFileSync(path.join(directory, SHARE_RUN_FILE), text, { flag: 'wx', mode: 0o600 });
            return payload.status;
        },
    };
}
