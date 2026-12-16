import { existsSync, mkdirSync, readFileSync, readdirSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { defaultRunsDir, createRunDir } from './run-dir.js';
export { defaultRunsDir, createRunDir };
export const DEFAULT_HISTORY_RETENTION_MAX = 200;
const RUNS_INDEX_FILE = 'runs-index.json';
const RUN_ID_DIR_PATTERN = /^\d{4}-\d{2}-\d{2}T\d{2}-\d{2}-\d{2}(?:-\d{3})?Z-[0-9A-Za-z._-]+$/;
let tempWriteCounter = 0;
/** Resolve branch label with precedence: explicit --branch > GITHUB_HEAD_REF > GITHUB_REF_NAME. */
export function resolveBranch(explicit, env = process.env) {
    const candidates = [explicit, env.GITHUB_HEAD_REF, env.GITHUB_REF_NAME];
    for (const raw of candidates) {
        const trimmed = raw?.trim();
        if (trimmed)
            return trimmed;
    }
    return undefined;
}
/** Visual assertion evidence lives in failure messages today (hash=/diffRatio=
 * in the thrown error). Structured kernel capture events are the eventual
 * source; parsing the persisted message keeps the data plane read-only from
 * results.json without recomputation. */
export function extractVisualArtifacts(error) {
    const message = error?.message ?? '';
    if (!message)
        return [];
    const artifacts = [];
    const hashMatches = [...message.matchAll(/(?:hash|baseHash|actualHash)[=:]([0-9a-f]{6,64})/g)];
    if (hashMatches.length >= 2) {
        artifacts.push({
            kind: 'screenshot-hash',
            baseHash: hashMatches[0][1],
            actualHash: hashMatches[1][1],
            message: message.slice(0, 500),
        });
    }
    else if (hashMatches.length === 1) {
        artifacts.push({ kind: 'screenshot-hash', actualHash: hashMatches[0][1], message: message.slice(0, 500) });
    }
    for (const match of message.matchAll(/diffRatio[=:]\s*([0-9.]+)/g)) {
        artifacts.push({ kind: 'yiq-diff', diffRatio: Number(match[1]), message: message.slice(0, 500) });
    }
    return artifacts;
}
function slugFromSpecs(specs) {
    return (specs[0]?.spec?.replace(/\.flux-spec\.ts$/, '') ?? 'run').replace(/[^a-z0-9_-]+/gi, '-').slice(0, 60) || 'run';
}
function isSafeRunId(runId) {
    return /^[0-9A-Za-z._-]+$/.test(runId) && !runId.includes('..');
}
function isRetentionManagedRunId(runId) {
    return isSafeRunId(runId) && RUN_ID_DIR_PATTERN.test(runId);
}
function toHistoryEntry(record) {
    return {
        runId: record.runId,
        startedAt: record.startedAt,
        durationMs: record.durationMs,
        baseUrl: record.baseUrl,
        passed: record.passed,
        failed: record.failed,
        total: record.total,
        ...(record.mode ? { mode: record.mode } : {}),
        ...(record.branch ? { branch: record.branch } : {}),
    };
}
function sortEntriesNewestFirst(entries) {
    return [...entries].sort((a, b) => b.startedAt.localeCompare(a.startedAt));
}
function isValidIndexEntry(entry) {
    if (!entry || typeof entry !== 'object')
        return false;
    const e = entry;
    return (typeof e.runId === 'string' &&
        isSafeRunId(e.runId) &&
        typeof e.startedAt === 'string' &&
        typeof e.durationMs === 'number' &&
        typeof e.baseUrl === 'string' &&
        typeof e.passed === 'number' &&
        typeof e.failed === 'number' &&
        typeof e.total === 'number');
}
function readJsonFileOrNull(filePath) {
    if (!existsSync(filePath))
        return null;
    try {
        return JSON.parse(readFileSync(filePath, 'utf8'));
    }
    catch {
        return null;
    }
}
function readRunsIndex(runsDir) {
    const parsed = readJsonFileOrNull(path.join(runsDir, RUNS_INDEX_FILE));
    if (!parsed || parsed.version !== 1 || !Array.isArray(parsed.entries))
        return null;
    if (!parsed.entries.every(isValidIndexEntry))
        return null;
    return parsed.entries;
}
/** Atomic single-process index write (tmp file + rename). */
function writeRunsIndexAtomic(runsDir, entries, now = () => new Date()) {
    mkdirSync(runsDir, { recursive: true });
    const payload = {
        version: 1,
        updatedAt: now().toISOString(),
        entries: sortEntriesNewestFirst(entries),
    };
    const indexPath = path.join(runsDir, RUNS_INDEX_FILE);
    tempWriteCounter += 1;
    const tmpPath = path.join(runsDir, `.${RUNS_INDEX_FILE}.${process.pid}.${tempWriteCounter}.tmp`);
    writeFileSync(tmpPath, JSON.stringify(payload, null, 2));
    renameSync(tmpPath, indexPath);
}
/** Collect dir names in runsDir that are scan-eligible (safe name + results.json present). */
function scanEligibleRunNames(runsDir) {
    const names = new Set();
    for (const name of readdirSync(runsDir)) {
        if (!isSafeRunId(name))
            continue;
        if (existsSync(path.join(runsDir, name, 'results.json')))
            names.add(name);
    }
    return names;
}
function scanRunHistoryEntries(runsDir, candidateNames) {
    const names = candidateNames ?? scanEligibleRunNames(runsDir);
    const entries = [];
    for (const name of names) {
        const record = readJsonFileOrNull(path.join(runsDir, name, 'results.json'));
        if (record && typeof record.runId === 'string' && typeof record.startedAt === 'string') {
            entries.push(toHistoryEntry(record));
        }
    }
    return sortEntriesNewestFirst(entries);
}
export function persistRunHistory(options) {
    const now = options.now ?? (() => new Date());
    const startedAt = options.startedAt ?? now().toISOString();
    const stamp = startedAt.replace(/[:.]/g, '-');
    const runId = options.runId ?? `${stamp}-${slugFromSpecs(options.summary.results)}`;
    const runsDir = options.runsDir ?? defaultRunsDir();
    const dir = path.join(runsDir, runId);
    mkdirSync(dir, { recursive: true });
    const branch = options.branch?.trim() || undefined;
    const record = {
        runId,
        startedAt,
        durationMs: options.summary.results.reduce((acc, r) => acc + r.durationMs, 0),
        baseUrl: options.baseUrl,
        passed: options.summary.passed,
        failed: options.summary.failed,
        total: options.summary.results.length,
        exitCode: options.summary.exitCode,
        ...(options.mode ? { mode: options.mode } : {}),
        ...(branch ? { branch } : {}),
        ...(options.summary.unattributedExceptions?.length ? { unattributedExceptions: options.summary.unattributedExceptions } : {}),
        results: options.summary.results.map((result) => ({
            ...result,
            visual: extractVisualArtifacts(result.error),
            ...(result.diagnostics ? { diagnostics: result.diagnostics } : {}),
        })),
    };
    writeFileSync(path.join(dir, 'results.json'), JSON.stringify(record, null, 2));
    // Incrementally upsert into runs-index.json when valid; otherwise rebuild from disk so legacy dirs stay indexed.
    const existing = readRunsIndex(runsDir);
    const nextEntries = existing
        ? [...existing.filter((e) => e.runId !== runId), toHistoryEntry(record)]
        : scanRunHistoryEntries(runsDir);
    writeRunsIndexAtomic(runsDir, nextEntries, now);
    return { runId, dir };
}
export function listRunHistory(runsDir) {
    const dir = runsDir ?? defaultRunsDir();
    if (!existsSync(dir))
        return [];
    const candidates = scanEligibleRunNames(dir);
    const indexed = readRunsIndex(dir);
    if (indexed && indexed.length === candidates.size && indexed.every((entry) => candidates.has(entry.runId))) {
        return sortEntriesNewestFirst(indexed);
    }
    const rebuilt = scanRunHistoryEntries(dir, candidates);
    try {
        writeRunsIndexAtomic(dir, rebuilt);
    }
    catch {
        // read-only directory must not break listing
    }
    return rebuilt;
}
/** Remove oldest managed run directories beyond count/age retention limits. */
export function applyRetention(runsDir, options = {}) {
    const dir = runsDir ?? defaultRunsDir();
    if (!existsSync(dir))
        return { deleted: [], kept: 0, skipped: 0 };
    const maxEntries = options.maxEntries === undefined ? DEFAULT_HISTORY_RETENTION_MAX : options.maxEntries;
    const maxAgeDays = options.maxAgeDays ?? 0;
    const now = options.now ?? (() => new Date());
    const allEntries = listRunHistory(dir);
    const managed = allEntries.filter((entry) => isRetentionManagedRunId(entry.runId));
    const unmanaged = allEntries.filter((entry) => !isRetentionManagedRunId(entry.runId));
    if (maxEntries <= 0 && maxAgeDays <= 0) {
        return { deleted: [], kept: managed.length, skipped: unmanaged.length };
    }
    const nowMs = now().getTime();
    const maxAgeMs = maxAgeDays > 0 ? maxAgeDays * 86_400_000 : 0;
    const keepId = options.keepRunId;
    const hasKeepInManaged = Boolean(keepId && managed.some((e) => e.runId === keepId));
    const keptManaged = [];
    const toDelete = [];
    // Reserve one slot for keepRunId when count-limited so the just-persisted run always survives.
    const remainingQuota = maxEntries > 0 ? Math.max(0, maxEntries - (hasKeepInManaged ? 1 : 0)) : Number.POSITIVE_INFINITY;
    let nonKeepKept = 0;
    for (const entry of managed) {
        if (keepId && entry.runId === keepId) {
            keptManaged.push(entry);
            continue;
        }
        const overCount = maxEntries > 0 && nonKeepKept >= remainingQuota;
        const parsedTime = Date.parse(entry.startedAt);
        const overAge = maxAgeMs > 0 && Number.isFinite(parsedTime) && nowMs - parsedTime > maxAgeMs;
        if (overCount || overAge) {
            toDelete.push(entry);
        }
        else {
            nonKeepKept += 1;
            keptManaged.push(entry);
        }
    }
    const resolvedRoot = path.resolve(dir);
    const deleted = [];
    for (const entry of toDelete) {
        if (!isRetentionManagedRunId(entry.runId))
            continue;
        const target = path.resolve(dir, entry.runId);
        if (!target.startsWith(`${resolvedRoot}${path.sep}`))
            continue;
        rmSync(target, { recursive: true, force: true });
        deleted.push(entry.runId);
    }
    if (deleted.length > 0) {
        const deletedSet = new Set(deleted);
        const surviving = allEntries.filter((entry) => !deletedSet.has(entry.runId));
        writeRunsIndexAtomic(dir, surviving, now);
    }
    return { deleted, kept: keptManaged.length, skipped: unmanaged.length };
}
export function readRunHistory(runId, runsDir) {
    if (!isSafeRunId(runId))
        return null;
    return readJsonFileOrNull(path.join(runsDir ?? defaultRunsDir(), runId, 'results.json'));
}
/** Load up to `window` newest full RunHistoryRecord objects (index-first bounded IO). */
export function loadRecentRunRecords(runsDir, window = 20) {
    const entries = listRunHistory(runsDir);
    if (window <= 0 || entries.length === 0)
        return { records: [], totalRuns: entries.length };
    const records = [];
    for (const entry of entries.slice(0, window)) {
        const rec = readRunHistory(entry.runId, runsDir);
        if (rec)
            records.push(rec);
    }
    return { records, totalRuns: entries.length };
}
/** Resolve a file inside a run dir for artifact serving; null unless strictly inside. */
export function resolveRunArtifact(runId, fileName, runsDir) {
    if (!isSafeRunId(runId) || !/^[A-Za-z0-9._-]+$/.test(fileName) || fileName.includes('..'))
        return null;
    const dir = path.join(runsDir ?? defaultRunsDir(), runId);
    const file = path.join(dir, fileName);
    return file.startsWith(dir) && existsSync(file) ? file : null;
}
