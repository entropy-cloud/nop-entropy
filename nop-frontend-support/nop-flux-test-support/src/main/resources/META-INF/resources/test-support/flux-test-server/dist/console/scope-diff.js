import { jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useEffect, useState } from 'react';
import { Badge, Button, Spinner } from '@nop-chaos/ui';
import { diffAdjacentCheckpoints, toTraceCheckpoints } from '../trace.js';
/**
 * WT6 scope diff console surface (batch form): pulls a failed spec's
 * `<base>.session.json` trace payload through the existing run-artifacts HTTP
 * endpoint and renders the adjacent-checkpoint path diff (same
 * `CheckpointTransition` shape as the WT3 viewer TracePanel — console-side
 * light rendering, no viewer component extraction).
 */
/** Mirror of `sanitizeSpecBase` in artifacts.ts (Node side — not importable into the client bundle). */
function sanitizeSpecBase(specName) {
    return (specName.replace(/\.flux-spec\.ts$/, '') || 'spec').replace(/[^A-Za-z0-9._-]+/g, '-');
}
function sessionArtifactName(spec) {
    return `${sanitizeSpecBase(spec)}.session.json`;
}
/** Rejects on fetch/parse failure — the caller owns the error channel. */
async function fetchScopeDiff(runId, spec) {
    const url = `/__flux_test__/api/runs/${encodeURIComponent(runId)}/artifacts/${encodeURIComponent(sessionArtifactName(spec))}`;
    const res = await fetch(url);
    if (res.status === 404) {
        return { state: 'missing', message: 'session.json 缺失（仅失败/超时 spec 采集 trace 负载，或内核未附着）' };
    }
    if (!res.ok) {
        throw new Error(`session.json 读取失败：HTTP ${res.status}`);
    }
    const payload = (await res.json());
    const checkpoints = toTraceCheckpoints(payload.session?.checkpoints);
    if (checkpoints.length === 0) {
        return { state: 'missing', message: 'session.json 无 checkpoint（步进未达 5 步锚密度或未采集）' };
    }
    return { state: 'ok', transitions: diffAdjacentCheckpoints(checkpoints) };
}
export function ScopeDiffPanel({ runId, spec }) {
    const [diff, setDiff] = useState({ state: 'loading' });
    const [panelError, setPanelError] = useState(null);
    const load = async () => {
        setDiff({ state: 'loading' });
        setPanelError(null);
        try {
            setDiff(await fetchScopeDiff(runId, spec));
        }
        catch (err) {
            setPanelError(`session.json 解析失败：${err instanceof Error ? err.message : String(err)}`);
        }
    };
    // setState happens in an async continuation (after await) — external-system
    // synchronization per the React effect rules, not a sync cascading render.
    useEffect(() => {
        let cancelled = false;
        void (async () => {
            try {
                const outcome = await fetchScopeDiff(runId, spec);
                if (!cancelled)
                    setDiff(outcome);
            }
            catch (err) {
                if (!cancelled)
                    setPanelError(`session.json 解析失败：${err instanceof Error ? err.message : String(err)}`);
            }
        })();
        return () => {
            cancelled = true;
        };
    }, [runId, spec]);
    return (_jsxs("div", { "data-testid": "scope-diff-panel", className: "mt-1.5 rounded border border-border p-1.5", children: [_jsxs("div", { className: "flex items-center gap-2", children: [_jsx("span", { className: "text-[11px] font-semibold", children: "\u76F8\u90BB checkpoint scope diff" }), _jsx(Button, { size: "sm", variant: "ghost", "data-testid": "scope-diff-reload", onClick: () => void load(), children: "\u91CD\u8F7D" })] }), diff.state === 'loading' ? _jsxs("div", { className: "mt-1 flex items-center gap-1.5 text-[11px] opacity-60", children: [_jsx(Spinner, { className: "size-3", "aria-label": "\u8BFB\u53D6\u4E2D" }), " \u8BFB\u53D6\u4E2D\u2026"] }) : null, diff.state === 'missing' ? _jsx("div", { className: "mt-1 text-[11px] opacity-60", "data-testid": "scope-diff-missing", children: diff.message }) : null, panelError ? _jsx("div", { className: "mt-1 text-[11px]", "data-testid": "scope-diff-error", children: panelError }) : null, diff.state === 'ok' ? (_jsx("div", { className: "mt-1 flex flex-col gap-1", "data-testid": "scope-diff-transitions", children: (diff.transitions ?? []).length === 0 ? (_jsx("div", { className: "text-[11px] opacity-60", children: "\u76F8\u90BB checkpoint \u95F4\u65E0\u5199\u8DEF\u5F84\u53D8\u5316" })) : ((diff.transitions ?? []).map((transition) => (_jsxs("div", { "data-testid": "scope-diff-transition", className: "text-[11px]", children: [_jsxs("span", { className: "font-mono opacity-80", children: ["step ", transition.fromStep, " \u2192 ", transition.toStep] }), transition.changes.length === 0 ? (_jsx("span", { className: "ml-1 opacity-60", children: "\u65E0\u53D8\u5316" })) : (_jsx("span", { className: "ml-1 flex flex-wrap gap-1", children: transition.changes.map((change) => (_jsxs(Badge, { variant: change.kind === 'removed' ? 'destructive' : 'secondary', className: "font-mono", children: [change.path, ":", change.kind] }, change.path))) }))] }, `${transition.fromStep}-${transition.toStep}`)))) })) : null] }));
}
