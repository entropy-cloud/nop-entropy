export const DEFAULT_FILTER_STATE = { status: 'all', query: '', tag: null, sort: 'default' };
export function matchesQuery(spec, query) {
    const q = query.trim().toLowerCase();
    if (!q)
        return true;
    if (spec.spec.toLowerCase().includes(q))
        return true;
    for (const test of spec.tests) {
        if (test.title.toLowerCase().includes(q))
            return true;
        const error = test.error?.message ?? spec.error?.message ?? '';
        if (error.toLowerCase().includes(q))
            return true;
    }
    if (spec.error?.message.toLowerCase().includes(q))
        return true;
    return false;
}
export function filterSpecs(specs, state) {
    let result = specs;
    if (state.status !== 'all')
        result = result.filter((spec) => spec.status === state.status);
    if (state.tag)
        result = result.filter((spec) => spec.tags.includes(state.tag));
    if (state.query.trim())
        result = result.filter((spec) => matchesQuery(spec, state.query));
    return sortSpecs(result, state.sort);
}
export function sortSpecs(specs, order) {
    if (order === 'default')
        return specs;
    const sorted = [...specs].sort((a, b) => a.durationMs - b.durationMs);
    return order === 'duration-desc' ? sorted.reverse() : sorted;
}
/** All distinct tags across the visible run, ordered for stable chip rendering. */
export function collectTags(specs) {
    const tags = new Set();
    for (const spec of specs)
        for (const tag of spec.tags)
            tags.add(tag);
    return [...tags].sort();
}
export function serializeFilterState(state) {
    const parts = [];
    if (state.status !== 'all')
        parts.push(`status=${state.status}`);
    if (state.query)
        parts.push(`q=${encodeURIComponent(state.query)}`);
    if (state.tag)
        parts.push(`tag=${encodeURIComponent(state.tag)}`);
    if (state.sort !== 'default')
        parts.push(`sort=${state.sort}`);
    return parts.join('&');
}
export function parseFilterState(hash) {
    const raw = hash.startsWith('#') ? hash.slice(1) : hash;
    if (!raw)
        return { ...DEFAULT_FILTER_STATE };
    const state = { ...DEFAULT_FILTER_STATE };
    for (const part of raw.split('&')) {
        const eq = part.indexOf('=');
        if (eq < 0)
            continue;
        const key = part.slice(0, eq);
        const value = part.slice(eq + 1);
        if (key === 'status' && ['all', 'passed', 'failed', 'timeout', 'expected-failure'].includes(value)) {
            state.status = value;
        }
        else if (key === 'q') {
            state.query = decodeURIComponent(value);
        }
        else if (key === 'tag') {
            state.tag = decodeURIComponent(value);
        }
        else if (key === 'sort' && ['default', 'duration-desc', 'duration-asc'].includes(value)) {
            state.sort = value;
        }
    }
    return state;
}
