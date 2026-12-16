import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { Badge } from '@nop-chaos/ui';
import { CheckIcon, CircleXIcon } from './icons.js';
function reactionsOf(entry) {
    const frame = entry.result;
    const reactions = Array.isArray(frame?.result?.reactions) ? frame.result.reactions : frame?.reactions;
    if (!Array.isArray(reactions))
        return [];
    return reactions.filter((row) => row !== null && typeof row === 'object');
}
export function ProbeSnapshotPanel({ spec }) {
    const snapshot = spec.probeSnapshot;
    return (_jsx("div", { "data-testid": "probe-snapshot-panel", className: "space-y-2", children: !snapshot ? (_jsx("p", { className: "text-xs text-muted-foreground", "data-testid": "probe-snapshot-absent", children: "\u672C spec \u65E0 probe \u5FEB\u7167\uFF08\u4EC5\u5931\u8D25/\u8D85\u65F6 spec \u5728\u6536\u5C3E\u7A97\u53E3\u91C7\u96C6\uFF1B\u5185\u6838\u672A\u9644\u7740\u65F6\u5982\u5B9E\u7F3A\u5E2D\uFF0C\u4E0D\u865A\u6784\uFF09" })) : (_jsxs(_Fragment, { children: [_jsx("p", { className: "text-[11px] text-muted-foreground", children: "\u5FEB\u7167\u6765\u81EA spec \u6536\u5C3E\u7A97\u53E3\u7684\u53EA\u8BFB\u63A2\u9488\uFF08reactions \u6052\u91C7\uFF1Bwhy/dependencyImpact \u53D6\u5931\u8D25\u65AD\u8A00\u7684 cid/scopePath \u79CD\u5B50\uFF0C\u5404 \u22643 \u6761\uFF09" }), _jsx("div", { className: "flex flex-col gap-1.5", children: snapshot.map((entry, index) => {
                        const key = `${entry.method}-${entry.params ? JSON.stringify(entry.params) : index}`;
                        return (_jsxs("div", { "data-testid": "probe-snapshot-card", "data-probe-method": entry.method, className: "rounded-md border border-border-subtle bg-muted/30 p-2 text-xs", children: [_jsxs("div", { className: "flex items-center gap-1.5", children: [entry.state === 'ok' ? _jsx(CheckIcon, { className: "flux-icon text-pass" }) : _jsx(CircleXIcon, { className: "flux-icon text-fail" }), _jsx("span", { className: "font-mono", children: entry.method }), entry.params ? _jsx("span", { className: "font-mono text-muted-foreground", children: JSON.stringify(entry.params) }) : null, _jsx(Badge, { variant: entry.state === 'error' ? 'destructive' : 'default', children: entry.state })] }), entry.state === 'error' ? (_jsx("pre", { className: "m-0 mt-1 whitespace-pre-wrap font-mono text-fail", "data-testid": "probe-snapshot-error", children: entry.error })) : entry.method === 'reactions' ? (_jsx(ReactionsTable, { rows: reactionsOf(entry) })) : (_jsx("pre", { className: "m-0 mt-1 max-h-40 overflow-auto overscroll-contain whitespace-pre-wrap font-mono", "data-testid": "probe-snapshot-body", children: JSON.stringify(entry.result, null, 1) }))] }, key));
                    }) })] })) }));
}
function ReactionsTable({ rows }) {
    if (rows.length === 0) {
        return _jsx("div", { className: "mt-1 opacity-70", "data-testid": "probe-snapshot-reactions-empty", children: "\u53CD\u5E94\u8868\u4E3A\u7A7A\uFF08\u65E0\u5DF2\u6CE8\u518C reaction \u6216 runtime \u672A\u9644\u7740\uFF09" });
    }
    return (_jsxs("table", { "data-testid": "probe-snapshot-reactions-table", className: "mt-1 w-full border-collapse text-left font-mono", children: [_jsx("thead", { children: _jsxs("tr", { className: "opacity-70", children: [_jsx("th", { className: "border border-border px-1 py-0.5", children: "id" }), _jsx("th", { className: "border border-border px-1 py-0.5", children: "scopeId" }), _jsx("th", { className: "border border-border px-1 py-0.5", children: "when" }), _jsx("th", { className: "border border-border px-1 py-0.5", children: "dependencies" }), _jsx("th", { className: "border border-border px-1 py-0.5", children: "fireCount" }), _jsx("th", { className: "border border-border px-1 py-0.5", children: "disposed" })] }) }), _jsx("tbody", { children: rows.map((row) => (_jsxs("tr", { "data-testid": "probe-snapshot-reactions-row", children: [_jsx("td", { className: "border border-border px-1 py-0.5", children: row.id }), _jsx("td", { className: "border border-border px-1 py-0.5", children: row.scopeId }), _jsx("td", { className: "border border-border px-1 py-0.5", children: row.when ?? '' }), _jsx("td", { className: "border border-border px-1 py-0.5", children: (row.dependencies ?? []).join(',') }), _jsx("td", { className: "border border-border px-1 py-0.5", children: row.fireCount }), _jsx("td", { className: "border border-border px-1 py-0.5", children: row.disposed ? _jsx(Badge, { variant: "destructive", children: "disposed" }) : '' })] }, row.id))) })] }));
}
