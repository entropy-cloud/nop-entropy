export function escapeXml(text) {
    return text.replace(/[<>&"']/g, (ch) => ch === '<' ? '&lt;' : ch === '>' ? '&gt;' : ch === '&' ? '&amp;' : ch === '"' ? '&quot;' : '&apos;');
}
/** CDATA body with the `]]>` close-sequence split so arbitrary text stays safe. */
export function cdata(text) {
    return `<![CDATA[${text.replace(/\]\]>/g, ']]]]><![CDATA[>')}]]>`;
}
/** Mapping: failed/timeout (and "passed but marked expected-failure") → failure; expected-failure → skipped. */
function specIsFailure(result) {
    return result.status === 'failed' || result.status === 'timeout';
}
function failureBody(result, test) {
    const message = test?.error?.message ?? result.error?.message ?? result.status;
    const stack = test?.error?.stack ?? result.error?.stack;
    return stack ? `${message}\n${stack}` : message;
}
function testcaseXml(result, test, indent, specFailureCarrier) {
    const attrs = `name="${escapeXml(test.title)}" classname="${escapeXml(result.spec)}" time="${(test.durationMs / 1000).toFixed(3)}"`;
    if (result.status === 'expected-failure') {
        return `${indent}<testcase ${attrs}>\n${indent}  <skipped/>\n${indent}</testcase>`;
    }
    if (test.status !== 'passed' || specFailureCarrier(test)) {
        return `${indent}<testcase ${attrs}>\n${indent}  <failure>${cdata(failureBody(result, test))}</failure>\n${indent}</testcase>`;
    }
    return `${indent}<testcase ${attrs}/>`;
}
function casesOf(result) {
    if (result.tests && result.tests.length > 0)
        return result.tests;
    // no case grouping: the spec itself is the single testcase
    return [
        {
            title: result.spec.replace(/\.flux-spec\.ts$/, ''),
            status: result.status === 'failed' || result.status === 'timeout' ? 'failed' : 'passed',
            durationMs: result.durationMs,
            ...(result.error && specIsFailure(result) ? { error: result.error } : {}),
            assertions: [],
        },
    ];
}
export function renderJunitXml(summary) {
    const lines = ['<?xml version="1.0" encoding="UTF-8">'];
    let failures = 0;
    let skipped = 0;
    const totalTime = summary.results.reduce((acc, r) => acc + r.durationMs, 0);
    const suites = [];
    for (const result of summary.results) {
        const cases = casesOf(result);
        const suiteFailures = result.status === 'expected-failure' ? 0 : Math.max(cases.filter((c) => c.status !== 'passed').length, specIsFailure(result) ? 1 : 0);
        if (specIsFailure(result))
            failures += 1;
        if (result.status === 'expected-failure')
            skipped += 1;
        const suiteLines = [
            `  <testsuite name="${escapeXml(result.spec)}" tests="${cases.length}" failures="${suiteFailures}" skipped="${result.status === 'expected-failure' ? cases.length : 0}" time="${(result.durationMs / 1000).toFixed(3)}">`,
            // rerun/flaky: the runner has no retry capability; the attribute slots
            // (JUnit5/pytest xunit2 rerun/flaky conventions) are reserved and
            // backfilled by the backend track once retries exist.
            '    <!-- rerun/flaky: runner has no retry capability; attribute slots backfilled by the backend track -->',
        ];
        // spec-level failure with no failing case ("passed but marked
        // expected-failure", spec-body throw before/after case windows) must still
        // surface in JUnit: the first testcase carries it.
        const hasFailingCase = cases.some((c) => c.status !== 'passed');
        const specFailureCarrier = specIsFailure(result) && !hasFailingCase ? (t) => t === cases[0] : () => false;
        for (const test of cases) {
            suiteLines.push(testcaseXml(result, test, '    ', specFailureCarrier));
        }
        suiteLines.push('  </testsuite>');
        suites.push(suiteLines.join('\n'));
    }
    lines.push(`<testsuites tests="${summary.results.length}" failures="${failures}" skipped="${skipped}" time="${(totalTime / 1000).toFixed(3)}">`);
    lines.push(...suites);
    lines.push('</testsuites>');
    return lines.join('\n');
}
export function createJunitReporter(options = {}) {
    return {
        name: 'junit',
        report: (summary) => {
            const content = renderJunitXml(summary);
            const path = options.path ?? 'junit-report.xml';
            return { files: [{ path, content }] };
        },
    };
}
