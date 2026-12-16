/** Spec tags derived from naming conventions plus optional TR5 flake stats backfill. */
export function deriveTags(spec, status, flakeStat) {
    const tags = [];
    if (status === 'expected-failure' || spec.includes('must-fail'))
        tags.push('expected-fail');
    if (flakeStat?.classification === 'flake')
        tags.push('flaky');
    return tags;
}
export const STATUS_ORDER = ['passed', 'failed', 'timeout', 'expected-failure'];
export function countByStatus(specs) {
    const counts = { passed: 0, failed: 0, timeout: 0, 'expected-failure': 0 };
    for (const spec of specs)
        counts[spec.status] += 1;
    return counts;
}
