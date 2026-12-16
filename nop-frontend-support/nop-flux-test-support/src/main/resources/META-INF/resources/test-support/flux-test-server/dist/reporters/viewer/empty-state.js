import { jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { Button, Collapsible, CollapsibleContent, CollapsibleTrigger } from '@nop-chaos/ui';
import { InfoIcon } from './icons.js';
export function EmptyState({ note, reason, testid, action }) {
    return (_jsxs("div", { className: "flux-empty flex flex-col items-center gap-1.5 text-muted-foreground", "data-testid": testid ?? 'empty-state', children: [_jsx(InfoIcon, { className: "flux-icon size-5 opacity-60" }), _jsx("p", { className: "m-0 text-sm font-medium", children: note }), action ? (_jsx(Button, { size: "sm", variant: "outline", "data-testid": "empty-state-action", onClick: action.onClick, children: action.label })) : null, reason ? (_jsxs(Collapsible, { children: [_jsx(CollapsibleTrigger, { className: "text-xs text-muted-foreground underline decoration-dotted", children: "\u4E3A\u4F55\u4E3A\u7A7A\uFF1F" }), _jsx(CollapsibleContent, { className: "flux-expand-transition", children: _jsx("p", { className: "mx-auto mt-1 max-w-md text-xs text-muted-foreground", "data-testid": "empty-state-reason", children: reason }) })] })) : null] }));
}
