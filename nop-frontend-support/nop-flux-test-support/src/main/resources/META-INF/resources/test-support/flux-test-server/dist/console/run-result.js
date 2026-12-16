import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useEffect, useState } from 'react';
import { CodeFrame } from '../reporters/viewer/code-frame.js';
import { frameFromWindow, frameSourceUrl, parseStackFrame, sourceUrlLabel, stackFrameCandidates } from './stack-frame.js';
export function normalizeRunError(error) {
    if (error === undefined || error === null)
        return null;
    if (typeof error === 'string')
        return error ? { message: error } : null;
    if (typeof error.message === 'string' && error.message) {
        return { message: error.message, ...(typeof error.stack === 'string' && error.stack ? { stack: error.stack } : {}) };
    }
    return null;
}
/**
 * WT13 P2 inline code frame: when the runner stack names a test-author
 * `*.flux-spec.ts:line:col` frame, pull that window through the read-only
 * `api/source` endpoint and render it with the report viewer's frame anatomy.
 * `unavailable` is honest degradation (server refused / file gone / dev-mode
 * stack without test-author frames) — the raw stack stays visible below.
 */
export function RunErrorCodeFrame({ stack, spec }) {
    const sourceUrl = sourceUrlLabel(stack);
    // Candidate chain: the on-disk test-author frame first (a static-import spec
    // reports its own line inside the eval wrapper), then the bundle's
    // anonymous frame. Only candidates the server can address participate in
    // the fetch; a fully unaddressable stack degrades with the first location
    // it did name (honest: "not a test-author file").
    const candidates = stackFrameCandidates(stack, sourceUrl);
    let first = candidates[0] ?? parseStackFrame(stack, sourceUrl);
    if (!first) {
        // unlabeled bundle frame: still the honest location the console reports
        const anonymous = /<anonymous>:(\d+):(\d+)/.exec(stack);
        if (anonymous)
            first = { raw: `<anonymous>:${anonymous[1]}:${anonymous[2]}`, file: '(spec-bundle)', line: Number(anonymous[1]), column: Number(anonymous[2]), frameable: false, order: 0 };
    }
    const requestable = candidates.filter((candidate) => frameSourceUrl(candidate, spec) !== null);
    const chain = requestable.map((candidate) => ({ location: candidate, url: frameSourceUrl(candidate, spec) }));
    const key = chain.map((entry) => entry.url).join('|');
    const [frame, setFrame] = useState(null);
    const [unavailable, setUnavailable] = useState(null);
    // Keyed on the primitive request chain: the URLs embed spec + line +
    // context, so a different key is a different question to the server. The
    // per-URL location is re-derived from the same primitives inside the effect
    // (candidates are a pure function of `stack`/`spec`), keeping the bracket a
    // string and the closure closed over primitives only.
    useEffect(() => {
        if (key === '')
            return;
        const requests = stackFrameCandidates(stack, sourceUrl)
            .filter((candidate) => frameSourceUrl(candidate, spec) !== null)
            .map((candidate) => ({ location: candidate, url: frameSourceUrl(candidate, spec) }));
        let cancelled = false;
        void (async () => {
            for (const entry of requests) {
                try {
                    const res = await fetch(entry.url);
                    if (!res.ok)
                        continue;
                    const payload = (await res.json());
                    const lines = Array.isArray(payload.lines) ? payload.lines.map((line) => String(line)) : [];
                    const startLine = typeof payload.startLine === 'number' && payload.startLine > 0 ? payload.startLine : Math.max(1, entry.location.line - 4);
                    const next = frameFromWindow(entry.location, lines.map((text, index) => ({ lineNo: startLine + index, text })));
                    if (cancelled)
                        return;
                    if (next) {
                        setFrame(next);
                        return;
                    }
                }
                catch {
                    // try the next candidate
                }
            }
            if (!cancelled)
                setUnavailable('源码不可读（api/source 拒绝或文件已移除）');
        })();
        return () => {
            cancelled = true;
        };
    }, [key, stack, spec, sourceUrl]);
    if (!first)
        return null;
    const shown = chain[0]?.location ?? first;
    if (frame) {
        return (_jsxs("div", { className: "mt-1.5", "data-testid": "console-code-frame-wrap", children: [_jsxs("div", { className: "mb-1 text-[11px] text-muted-foreground", "data-testid": "console-code-frame-location", children: ["\u4EE3\u7801\u5E27 \u00B7 ", _jsx("span", { className: "font-mono", children: shown.raw }), _jsx("span", { className: "ml-1 opacity-70", children: "\uFF08\u6808\u5E27\u884C\uFF0C\u6D4F\u89C8\u5668\u7AEF\u4E0D\u53EF\u5916\u63A8\u2014\u2014\u975E schema \u5E27\uFF09" })] }), _jsx(CodeFrame, { frame: frame, testid: "console-code-frame" })] }));
    }
    return (_jsxs("div", { className: "mt-1 text-[11px] text-muted-foreground", "data-testid": "console-code-frame-unavailable", children: ["\u4EE3\u7801\u5E27\u4E0D\u53EF\u7528\uFF1A", shown.frameable
                ? (unavailable ?? '读取中…')
                : `栈帧指向非测试作者文件（${shown.raw}），无源码可内嵌`] }));
}
export function RunErrorDetail(props) {
    const normalized = normalizeRunError(props.error);
    const stack = props.stack ?? normalized?.stack;
    if (!normalized) {
        return _jsx("div", { style: { opacity: 0.9, whiteSpace: 'pre-wrap' }, children: "\uFF08\u65E0\u9519\u8BEF\u8BE6\u60C5\uFF09" });
    }
    return (_jsxs("div", { children: [_jsx("div", { style: { opacity: 0.9, whiteSpace: 'pre-wrap' }, "data-testid": "run-error-message", children: normalized.message }), stack ? (_jsxs(_Fragment, { children: [_jsx(RunErrorCodeFrame, { stack: stack, spec: props.spec }), _jsx("div", { "data-testid": "run-error-stack", style: { marginTop: 4, opacity: 0.7, fontFamily: 'ui-monospace, monospace', fontSize: 11, whiteSpace: 'pre-wrap' }, children: stack })] })) : null] }));
}
