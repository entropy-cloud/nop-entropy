import React from 'react';
import type { ViewerSpec, ViewerStatus } from './types.js';
import { AssertionRow, CommandTree } from './command-tree-panel.js';
export declare const STATUS_BADGE_VARIANT: Record<ViewerStatus, 'default' | 'destructive' | 'secondary' | 'outline'>;
export declare function statusBadgeVariant(status: number): 'default' | 'destructive' | 'secondary' | 'outline';
export declare function statusLabel(status: ViewerStatus): string;
export declare function copyText(text: string): Promise<'clipboard' | 'execCommand' | 'failed'>;
export declare function CopyButton({ text, label }: {
    text: string;
    label: string;
}): React.JSX.Element;
export { AssertionRow, CommandTree };
export declare function ConsolePanel({ spec }: {
    spec: ViewerSpec;
}): React.JSX.Element;
export declare function SpecDetail({ spec }: {
    spec: ViewerSpec;
}): React.JSX.Element;
//# sourceMappingURL=spec-panels.d.ts.map