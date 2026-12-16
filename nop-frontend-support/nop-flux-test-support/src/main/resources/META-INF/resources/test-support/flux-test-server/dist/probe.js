/**
 * WT6 semantic probe channel (Node side): dispatches `probe.*` gateway
 * request-frame methods into the active page's in-kernel automation api
 * (`window.__NOP_DEBUGGER_API__`) via CDP evaluate, and returns the answer
 * frames to the console. Probes are an interactive surface — they never enter
 * results.json or the report.
 *
 * Transport contract (WT6 Decision): `probe.*` has no gateway prefix handler —
 * it deliberately rides the runner's per-run fallback `onRequest` slot (it
 * needs `activePage`, which only exists mid-run), coexisting with the WT5
 * `console.command.*` prefix mux and the page `input.*`/`bridge.*` methods in
 * the same fallback handler.
 */
/** Sits under the gateway request-frame default budget (10s). */
export const PROBE_EVAL_TIMEOUT_MS = 8_000;
function requireNumber(params, key) {
    const value = Number(params[key]);
    if (!Number.isFinite(value))
        throw new Error(`probe channel: missing numeric param ${key}`);
    return value;
}
function requireString(params, key) {
    const value = params[key];
    if (typeof value !== 'string' || value.length === 0)
        throw new Error(`probe channel: missing string param ${key}`);
    return value;
}
/** In-page call expression: honest fail-closed when the kernel is not attached. */
function kernelExpression(call) {
    return `(async () => { const api = window.__NOP_DEBUGGER_API__; if (!api) throw new Error('kernel-not-attached: __NOP_DEBUGGER_API__ absent'); return (${call}); })()`;
}
/** Mirrors the driver `expect.cid(...).why()` semantics Node-side, on top of the in-page why probe. */
function evaluateWhyExpectation(report, params) {
    if (params.kind === 'why') {
        return { ok: report.verdict === params.expected, detail: `why verdict actual=${report.verdict}` };
    }
    if (params.kind === 'why-part') {
        const verdict = params.part ? report.parts.find((entry) => entry.category === params.part)?.verdict : undefined;
        return { ok: verdict === params.expected, detail: `why part ${params.part ?? ''} actual=${String(verdict ?? 'absent')}` };
    }
    const types = report.evidence.map((entry) => entry.type);
    return { ok: types.includes(params.expected), detail: `why evidence types=${JSON.stringify(types)}` };
}
export async function handleProbeRequest(deps, method, params) {
    const page = deps.getPage();
    if (!page)
        throw new Error('probe channel: no active page');
    if (method === 'probe.why') {
        const cid = requireNumber(params, 'cid');
        const result = await page.evaluate(kernelExpression(`api.why(${cid})`), PROBE_EVAL_TIMEOUT_MS);
        return { probe: 'why', cid, result };
    }
    if (method === 'probe.expect') {
        const cid = requireNumber(params, 'cid');
        const kind = params.kind;
        if (kind !== 'why' && kind !== 'why-part' && kind !== 'why-evidence') {
            throw new Error(`probe channel: probe.expect kind must be why | why-part | why-evidence, got ${String(kind)}`);
        }
        const expected = requireString(params, 'expected');
        const report = (await page.evaluate(kernelExpression(`api.why(${cid})`), PROBE_EVAL_TIMEOUT_MS));
        const { ok, detail } = evaluateWhyExpectation(report, { cid, kind, expected, part: typeof params.part === 'string' ? params.part : undefined });
        return { probe: 'expect', cid, kind, expected, ok, detail };
    }
    if (method === 'probe.explainValue') {
        const cid = requireNumber(params, 'cid');
        const expression = requireString(params, 'expression');
        const result = await page.evaluate(kernelExpression(`api.explainNodeValue({ cid: ${cid}, field: ${JSON.stringify(expression)} })`), PROBE_EVAL_TIMEOUT_MS);
        return { probe: 'explainValue', cid, expression, result };
    }
    if (method === 'probe.explainMeta') {
        const cid = requireNumber(params, 'cid');
        const field = params.field;
        if (field !== 'visible' && field !== 'disabled') {
            throw new Error(`probe channel: probe.explainMeta field must be visible | disabled, got ${String(field)}`);
        }
        const result = await page.evaluate(kernelExpression(`api.explainNodeMeta({ cid: ${cid}, field: '${field}' })`), PROBE_EVAL_TIMEOUT_MS);
        return { probe: 'explainMeta', cid, field, result };
    }
    if (method === 'probe.reactions') {
        const result = await page.evaluate(kernelExpression('api.reactionSnapshot()'), PROBE_EVAL_TIMEOUT_MS);
        return { probe: 'reactions', result };
    }
    if (method === 'probe.dependencyImpact') {
        const targetPath = requireString(params, 'path');
        const result = await page.evaluate(kernelExpression(`api.queryDependencyImpact(${JSON.stringify(targetPath)})`), PROBE_EVAL_TIMEOUT_MS);
        return { probe: 'dependencyImpact', path: targetPath, result };
    }
    throw new Error(`unknown probe method ${method}`);
}
/**
 * WT11: collect a read-only probe snapshot in the page-alive settle window
 * (failed/timeout specs only). reactions always probes; why probes per failing
 * cid; dependencyImpact per failing scopePath — capped at 3 seeds each so the
 * snapshot stays small. Every probe degrades to a per-entry error record; the
 * snapshot never changes the spec verdict.
 */
export async function captureProbeSnapshot(page, seeds) {
    const entries = [];
    const probe = async (method, params, call) => {
        try {
            entries.push({ method, ...(params ? { params } : {}), state: 'ok', result: await call() });
        }
        catch (err) {
            entries.push({ method, ...(params ? { params } : {}), state: 'error', error: err instanceof Error ? err.message : String(err) });
        }
    };
    await probe('reactions', undefined, () => handleProbeRequest({ getPage: () => page }, 'probe.reactions', {}));
    for (const cid of seeds.cids.slice(0, 3)) {
        await probe('why', { cid }, () => handleProbeRequest({ getPage: () => page }, 'probe.why', { cid }));
    }
    for (const path of seeds.paths.slice(0, 3)) {
        await probe('dependencyImpact', { path }, () => handleProbeRequest({ getPage: () => page }, 'probe.dependencyImpact', { path }));
    }
    return { at: Date.now(), entries };
}
