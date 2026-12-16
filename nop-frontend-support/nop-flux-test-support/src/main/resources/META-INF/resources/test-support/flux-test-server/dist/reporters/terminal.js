/** Slow-case marker threshold (Decision: fixed 10s first cut; `slowMs=` parameterization is a registered follow-up). */
const SLOW_MS = 10_000;
function specMark(status) {
    return status === 'passed' ? '✓' : status === 'expected-failure' ? '⊘' : '✗';
}
function testMark(status) {
    return status === 'passed' ? '✓' : '✗';
}
function slowSuffix(durationMs) {
    return durationMs > SLOW_MS ? ' [slow]' : '';
}
function printTestFailure(lines, test) {
    if (!test.error)
        return;
    lines.push(`      ${test.error.message}`);
    if (test.error.stack)
        lines.push(`      ${test.error.stack.split('\n').slice(1).join('\n      ')}`);
}
function printResult(lines, result) {
    const mark = specMark(result.status);
    lines.push(`${mark} ${result.spec}${slowSuffix(result.durationMs)} (${result.status}, ${result.durationMs}ms)`);
    for (const test of result.tests ?? []) {
        lines.push(`  ${testMark(test.status)} ${test.title}${slowSuffix(test.durationMs)} (${test.durationMs}ms)`);
        if (test.status !== 'passed')
            printTestFailure(lines, test);
    }
    if (result.error && result.status !== 'expected-failure' && (result.tests ?? []).every((t) => t.status === 'passed')) {
        lines.push(`    ${result.error.message}`);
    }
}
export function renderTerminal(summary) {
    const lines = [];
    for (const result of summary.results) {
        printResult(lines, result);
    }
    for (const exception of summary.unattributedExceptions ?? []) {
        lines.push(`⚠ unattributed exception: ${exception.message ?? exception.stackDigest ?? 'unknown'}`);
    }
    lines.push('');
    lines.push(`${summary.passed} passed, ${summary.failed} failed, ${summary.results.length} total`);
    return lines.join('\n');
}
export function createTerminalReporter() {
    return {
        name: 'list',
        report: (summary) => ({ stdout: renderTerminal(summary) }),
    };
}
