import { Fragment as _Fragment, jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { useState } from 'react';
import { Badge, Button, ScrollArea, cn } from '@nop-chaos/ui';
import { ChevronRightIcon } from './icons.js';
import { netStatusTier } from './net-status.js';
// WT11 extraction (pre-registered split — spec-panels crossed the 700-line hard
// door after the network-forensics faces landed): the network lane panel + the
// WT11 body/headers detail live here. `netStatusTier` is owned by the leaf
// `net-status.ts` module (single clone owner of the status-tier language).
/** WT11 network forensics detail: mime + post body (truncation disclosed) +
 * request/response headers grouped; masked sensitive headers keep their NAME and
 * carry the masked-value marker — values were redacted runner-side. Pure render
 * of the entry fields (hydration-safe). */
function NetworkEntryDetail({ entry, testidPrefix }) {
    const masked = new Set(entry.maskedHeaders ?? []);
    const headerGroups = [
        { kind: 'request', headers: entry.requestHeaders, label: 'Request Headers' },
        { kind: 'response', headers: entry.responseHeaders, label: 'Response Headers' },
    ];
    const hasExtras = entry.postData !== undefined || entry.requestHeaders !== undefined || entry.responseHeaders !== undefined;
    return (_jsxs("div", { className: "space-y-1.5 px-1.5 pb-2 pt-1 text-xs text-muted-foreground", "data-testid": `${testidPrefix}-detail`, children: [_jsxs("div", { children: ["mime: ", entry.mime || '(absent)', entry.bodyTruncated ? (_jsx(Badge, { variant: "outline", className: "ml-2", "data-testid": `${testidPrefix}-body-truncated`, children: "body \u5DF2\u622A\u65AD\uFF088KB \u4E0A\u9650\uFF09" })) : null] }), !hasExtras ? _jsx("p", { "data-testid": `${testidPrefix}-detail-absent`, children: "\u672C\u6761\u65E0 body/headers \u53D6\u8BC1\uFF08TR2 \u8584\u6761\u76EE\uFF1A\u7A97\u53E3\u8FB9\u6CBF\u8FDF\u5230\u54CD\u5E94\uFF0C\u4EC5\u56DB\u5B57\u6BB5\uFF09" }) : null, entry.postData !== undefined ? (_jsxs("div", { children: [_jsx("p", { className: "mb-0.5 font-medium", children: "Post Body" }), _jsx("pre", { className: "m-0 max-h-40 overflow-auto overscroll-contain whitespace-pre-wrap rounded bg-muted/40 p-2 font-mono", "data-testid": `${testidPrefix}-post-body`, children: entry.postData })] })) : null, headerGroups.map(({ kind, headers, label }) => headers && Object.keys(headers).length > 0 ? (_jsxs("div", { "data-testid": `${testidPrefix}-${kind}-headers`, children: [_jsx("p", { className: "mb-0.5 font-medium", children: label }), _jsx("ul", { className: "m-0 space-y-0.5 p-0", style: { listStyle: 'none' }, children: Object.entries(headers).map(([name, value]) => (_jsxs("li", { className: "flex flex-wrap items-center gap-1.5", "data-testid": `${testidPrefix}-header-row`, "data-masked": masked.has(name) ? 'true' : undefined, children: [_jsxs("span", { className: "font-mono", children: [name, ":"] }), _jsx("span", { className: "min-w-0 flex-1 break-all font-mono", children: value }), masked.has(name) ? (_jsx(Badge, { variant: "outline", className: "shrink-0", "data-testid": `${testidPrefix}-header-masked`, children: "\u5DF2\u8131\u654F" })) : null] }, name))) })] }, kind)) : null)] }));
}
export function NetworkPanel({ spec }) {
    // TR6 lane upgrade: group by method + status, lanes ordered by first-seen
    // (stable) index; consumes the TR2 responseReceived data unchanged.
    // D5 progressive disclosure: each entry is now a row with a real hover/chevron
    // affordance; expanding reveals mime type + the unwrapped full URL (previously
    // the lane was one flat <pre> with no per-entry interaction).
    const lanes = [];
    const laneByKey = new Map();
    spec.network.forEach((entry, index) => {
        const key = `${entry.method} ${entry.status}`;
        let lane = laneByKey.get(key);
        if (!lane) {
            lane = { key, method: entry.method, status: entry.status, entries: [] };
            laneByKey.set(key, lane);
            lanes.push(lane);
        }
        lane.entries.push({ entry, index });
    });
    const [expanded, setExpanded] = useState(new Set());
    const toggle = (key) => setExpanded((prev) => {
        const next = new Set(prev);
        if (next.has(key))
            next.delete(key);
        else
            next.add(key);
        return next;
    });
    return (_jsxs("div", { "data-testid": "network-panel", children: [spec.networkTruncated ? _jsx(Badge, { variant: "outline", className: "mb-2", children: "\u6761\u76EE\u5DF2\u622A\u65AD\uFF08\u8D85\u51FA\u5185\u8054\u4E0A\u9650\uFF09" }) : null, spec.network.length === 0 ? (_jsx("p", { className: "text-xs text-muted-foreground", children: "\u65E0 network \u8BB0\u5F55" })) : (_jsx("div", { className: "space-y-2", children: lanes.map((lane) => {
                    // R5 (blind A round 2): a single-entry lane is ONE clickable block —
                    // the chevron leads the true first line (pill line), vertically
                    // centered, aria-expanded lives on that button. Multi-entry lanes
                    // keep per-entry rows (each row's first line IS its own pill-less
                    // URL line, chevron leading).
                    const single = lane.entries.length === 1;
                    const laneKey = `${lane.key}-0`;
                    const laneOpen = expanded.has(laneKey);
                    const pill = (_jsxs(_Fragment, { children: [_jsx(Badge, { variant: "outline", children: lane.method }), _jsx("span", { className: "flux-net-status font-mono", "data-tier": netStatusTier(lane.status), "data-testid": "network-status-pill", children: lane.status }), _jsxs("span", { className: "text-xs text-muted-foreground", children: [lane.entries.length, " \u6761"] })] }));
                    return (_jsxs("div", { className: "rounded-md border p-2", "data-testid": "network-lane", "data-lane": lane.key, children: [single ? (_jsxs(Button, { type: "button", variant: "ghost", className: "flex h-auto w-full cursor-pointer flex-col items-start justify-start gap-0.5 rounded-md p-1 text-left font-normal flux-row-hover flux-panel-transition", "aria-expanded": laneOpen, "data-testid": "network-row-toggle", onClick: () => toggle(laneKey), children: [_jsxs("span", { className: "flex items-center gap-2", children: [_jsx(ChevronRightIcon, { className: cn('flux-icon shrink-0 text-muted-foreground flux-chevron', laneOpen && 'flux-chevron-open') }), pill] }), _jsx("span", { className: "truncate pl-[22px] font-mono text-xs", "data-testid": "network-row-url", children: lane.entries[0].entry.url })] })) : (_jsx("div", { className: "mb-1.5 flex items-center gap-2 pl-[22px]", children: pill })), single ? (_jsx("div", { className: cn('font-mono text-xs', laneOpen ? 'mt-1' : 'mt-0.5'), "data-testid": "network-row", "data-expanded": laneOpen ? 'true' : undefined, children: laneOpen ? _jsx(NetworkEntryDetail, { entry: lane.entries[0].entry, testidPrefix: "network-row" }) : null })) : (_jsx(ScrollArea, { className: "max-h-40 rounded-md", "data-testid": "network-lane-scroll", children: _jsx("div", { className: "divide-y divide-border-subtle pr-3 font-mono text-xs", children: lane.entries.map(({ entry, index }) => {
                                        const rowKey = `${lane.key}-${index}`;
                                        const open = expanded.has(rowKey);
                                        const hasExtras = entry.postData !== undefined || entry.requestHeaders !== undefined || entry.responseHeaders !== undefined;
                                        return (_jsxs("div", { "data-testid": "network-row", "data-expanded": open ? 'true' : undefined, children: [_jsxs(Button, { type: "button", variant: "ghost", className: "flex h-auto min-h-6 w-full cursor-pointer items-center justify-start gap-1.5 px-1.5 py-1 text-left font-mono text-xs font-normal flux-row-hover flux-panel-transition rounded-md", "aria-expanded": open, "data-testid": "network-row-toggle", onClick: () => toggle(rowKey), children: [_jsx(ChevronRightIcon, { className: cn('flux-icon shrink-0 text-muted-foreground flux-chevron', open && 'flux-chevron-open') }), _jsx("span", { className: "min-w-0 flex-1 truncate", children: entry.url }), entry.mime ? _jsx("span", { className: "shrink-0 text-muted-foreground opacity-70", children: entry.mime }) : null, hasExtras ? _jsx(Badge, { variant: "outline", className: "shrink-0 text-[10px]", children: "\u53D6\u8BC1" }) : null] }), open ? _jsx(NetworkEntryDetail, { entry: entry, testidPrefix: "network-row" }) : null] }, rowKey));
                                    }) }) }))] }, lane.key));
                }) }))] }));
}
