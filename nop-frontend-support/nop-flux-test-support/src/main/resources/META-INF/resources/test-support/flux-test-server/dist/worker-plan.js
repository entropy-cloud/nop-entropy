import { statSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { loadRecentRunRecords } from './run-history.js';
export function parseShardOption(raw) {
    if (!raw || raw.startsWith('--'))
        return null;
    const parts = raw.split('/');
    if (parts.length !== 2)
        return null;
    const [rawIndex, rawTotal] = parts;
    if (!rawIndex || !rawTotal || !/^\d+$/.test(rawIndex) || !/^\d+$/.test(rawTotal))
        return null;
    const index = Number(rawIndex);
    const total = Number(rawTotal);
    if (!Number.isInteger(index) ||
        !Number.isInteger(total) ||
        total < 1 ||
        index < 1 ||
        index > total) {
        return null;
    }
    return { index, total };
}
export function resolveWorkerPlan(input) {
    if (input.workers !== undefined) {
        if (!Number.isInteger(input.workers) || input.workers < 1) {
            throw new Error(`flux-test: --workers requires a positive integer, got ${String(input.workers)}`);
        }
    }
    if (input.retries !== undefined) {
        if (!Number.isInteger(input.retries) || input.retries < 0) {
            throw new Error(`flux-test: --retries requires a non-negative integer, got ${String(input.retries)}`);
        }
    }
    if (input.shard !== undefined) {
        assertValidShard(input.shard);
    }
    const cpuCount = input.cpuCount ?? os.cpus().length;
    const multiInstance = input.multiInstance !== false;
    const reuseBrowser = input.reuseBrowser !== false;
    const retries = input.retries ?? 0;
    const failFast = input.failFast === true;
    let workers;
    let notice;
    // Precedence: --serial > --no-multi-instance > --workers N
    if (input.serial === true) {
        workers = 1;
        if (input.workers !== undefined || input.multiInstance === false) {
            notice = 'flux-test: --serial wins, workers forced to 1';
        }
    }
    else if (!multiInstance) {
        workers = 1;
        if (input.workers !== undefined) {
            notice = 'flux-test: --no-multi-instance wins, workers forced to 1';
        }
    }
    else {
        const defaultWorkers = Math.min(4, Math.max(2, Math.floor(cpuCount / 4)));
        const requested = input.workers ?? defaultWorkers;
        workers = input.specCount <= 1 ? 1 : Math.min(requested, input.specCount);
    }
    return {
        workers,
        multiInstance,
        reuseBrowser,
        retries,
        failFast,
        ...(input.shard ? { shard: input.shard } : {}),
        ...(notice ? { notice } : {}),
    };
}
function assertValidShard(shard) {
    const { index, total } = shard;
    if (!Number.isInteger(index) ||
        !Number.isInteger(total) ||
        total < 1 ||
        index < 1 ||
        index > total) {
        throw new Error(`flux-test: --shard requires 1-based i/n with 1 <= i <= n, got ${String(index)}/${String(total)}`);
    }
}
function defaultGetFileSize(specPath) {
    try {
        return statSync(specPath).size;
    }
    catch {
        return 0;
    }
}
function lookupHistoricalDuration(historicalDurations, specPath) {
    if (!historicalDurations)
        return undefined;
    const base = path.basename(specPath);
    const val = historicalDurations instanceof Map
        ? (historicalDurations.get(base) ?? historicalDurations.get(specPath))
        : (historicalDurations[base] ??
            historicalDurations[specPath]);
    return typeof val === 'number' && Number.isFinite(val) && val > 0 ? val : undefined;
}
export function applyShardAndOrder(specPaths, options = {}) {
    const getFileSize = options.getFileSize ?? defaultGetFileSize;
    const entries = specPaths.map((specPath, originalIndex) => {
        const hist = lookupHistoricalDuration(options.historicalDurations, specPath);
        const weight = hist ?? getFileSize(specPath);
        return { specPath, originalIndex, weight };
    });
    // LPT descending by weight; ties broken deterministically by originalIndex ascending.
    const lptSorted = [...entries].sort((a, b) => {
        if (b.weight !== a.weight)
            return b.weight - a.weight;
        return a.originalIndex - b.originalIndex;
    });
    let selected = lptSorted;
    if (options.shard) {
        assertValidShard(options.shard);
        const { index, total } = options.shard;
        const targetRemainder = index - 1;
        selected = lptSorted.filter((_, k) => k % total === targetRemainder);
    }
    const inputOrder = [...selected].sort((a, b) => a.originalIndex - b.originalIndex);
    return { dispatchOrder: selected, inputOrder };
}
/**
 * Load recent per-spec median durations from run-history for LPT scheduling.
 * Returns an empty map when no history exists or reading fails.
 */
export function loadHistoricalSpecDurations(runsDir, window = 5) {
    const samples = new Map();
    try {
        const { records } = loadRecentRunRecords(runsDir, window);
        for (const record of records) {
            for (const res of record.results ?? []) {
                if (typeof res.spec === 'string' &&
                    typeof res.durationMs === 'number' &&
                    Number.isFinite(res.durationMs) &&
                    res.durationMs > 0) {
                    let list = samples.get(res.spec);
                    if (!list) {
                        list = [];
                        samples.set(res.spec, list);
                    }
                    list.push(res.durationMs);
                }
            }
        }
    }
    catch {
        return new Map();
    }
    const medians = new Map();
    for (const [spec, list] of samples) {
        list.sort((a, b) => a - b);
        medians.set(spec, list[Math.floor(list.length / 2)]);
    }
    return medians;
}
