import { jsx as _jsx, jsxs as _jsxs } from "react/jsx-runtime";
import { cn } from '@nop-chaos/ui';
export function CodeFrame({ frame, testid = 'code-frame' }) {
    return (_jsx("pre", { className: "m-0 overflow-x-auto overscroll-x-contain whitespace-pre rounded border border-border-subtle bg-muted/30 p-3 flux-type-code text-xs", "data-testid": testid, children: frame.source.split('\n').map((line, index) => {
            const lineNo = frame.startLine + index;
            const current = lineNo === frame.errorLine;
            return (_jsxs("div", { "data-testid": "code-frame-line", "data-current": current ? 'true' : undefined, className: cn('flux-code-frame-line flex gap-2 px-1'), children: [_jsxs("span", { className: cn('w-8 shrink-0 text-right select-none opacity-60', current ? 'font-semibold text-timeout' : 'text-muted-foreground'), children: [current ? '>' : ' ', " ", lineNo] }), _jsx("span", { className: "flex-1", children: line })] }, lineNo));
        }) }));
}
