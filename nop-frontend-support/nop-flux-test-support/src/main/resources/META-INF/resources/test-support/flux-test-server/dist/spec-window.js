import { buildCommandTree } from './command-tree.js';
export { buildCommandTree };
export function toAssertionRecord(payload) {
    if (!payload || typeof payload !== 'object')
        return null;
    const raw = payload;
    if (typeof raw.assertion !== 'string' || typeof raw.passed !== 'boolean')
        return null;
    const record = {
        channel: raw.channel === 'expectWeb' ? 'expectWeb' : 'expect',
        assertion: raw.assertion,
        passed: raw.passed,
    };
    if (raw.expected !== undefined && raw.expected !== null)
        record.expected = summarizeAssert(raw.expected);
    if (raw.actual !== undefined && raw.actual !== null)
        record.actual = summarizeAssert(raw.actual);
    if (typeof raw.durationMs === 'number')
        record.durationMs = raw.durationMs;
    if (typeof raw.message === 'string')
        record.message = raw.message;
    // TR6: structured semantic passthrough — absent on legacy frames (byte-compatible)
    if (raw.semantic && typeof raw.semantic === 'object')
        record.semantic = raw.semantic;
    return record;
}
function summarizeAssert(value) {
    if (typeof value === 'string')
        return value;
    try {
        return JSON.stringify(value) ?? String(value);
    }
    catch {
        return String(value);
    }
}
function collectCovered(nodes, covered) {
    for (const node of nodes) {
        covered.add(node.id);
        collectCovered(node.children, covered);
    }
}
/** WT1 Phase 3: bind case assertions to their arrival-time step node (commandSeq). */
function deriveCommandStatuses(nodes, assertions) {
    for (const node of nodes) {
        const bound = assertions.filter((assertion) => assertion.commandSeq === node.id);
        if (bound.length > 0)
            node.status = bound.some((assertion) => !assertion.passed) ? 'fail' : 'pass';
        deriveCommandStatuses(node.children, assertions);
    }
}
export function withCommandStatuses(test) {
    if (test.commands)
        deriveCommandStatuses(test.commands, test.assertions);
    return test;
}
/** Attach the collected window to a finished SpecResult. */
export function closeSpecWindow(result, window) {
    window.closed = true;
    // a case left open at spec settle (crash/timeout) closes with the spec verdict
    if (window.open) {
        window.tests.push({
            title: window.open.title,
            status: result.status === 'timeout' ? 'timeout' : result.status === 'passed' ? 'passed' : 'failed',
            durationMs: Math.max(0, Date.now() - window.open.startedAt),
            ...(result.error ? { error: result.error } : {}),
            assertions: window.open.assertions,
            commands: buildCommandTree(window.commandEntries.filter((entry) => entry.seq > window.open.seqStart)),
        });
        window.open = null;
    }
    if (window.tests.length === 0 || window.pendingAssertions.length > 0) {
        if (window.tests.length === 0) {
            // no ft.test grouping → single default case titled by the spec basename
            window.tests.push({
                title: window.specTitle,
                status: result.status === 'timeout' ? 'timeout' : result.status === 'passed' ? 'passed' : 'failed',
                durationMs: result.durationMs,
                ...(result.error ? { error: result.error } : {}),
                assertions: [...window.pendingAssertions],
                commands: buildCommandTree(window.commandEntries),
            });
        }
        else {
            window.tests.push({
                title: '(unattributed)',
                status: 'passed',
                durationMs: 0,
                assertions: [...window.pendingAssertions],
            });
        }
        window.pendingAssertions = [];
    }
    else if (window.commandEntries.length > 0) {
        // commands recorded outside any ft.test window (before the first case or
        // after the last) must not be lost: merge the uncovered remainder into the
        // last case's tree so the persisted log stays complete.
        const covered = new Set();
        for (const test of window.tests) {
            collectCovered(test.commands ?? [], covered);
        }
        const leftover = window.commandEntries.filter((entry) => !covered.has(entry.seq));
        if (leftover.length > 0) {
            const last = window.tests[window.tests.length - 1];
            last.commands = [...(last.commands ?? []), ...buildCommandTree(leftover)];
        }
    }
    let passed = 0;
    let failed = 0;
    for (const test of window.tests) {
        for (const assertion of test.assertions) {
            if (assertion.passed)
                passed += 1;
            else
                failed += 1;
        }
    }
    result.assertions = { passed, failed };
    result.tests = window.tests.map(withCommandStatuses);
}
