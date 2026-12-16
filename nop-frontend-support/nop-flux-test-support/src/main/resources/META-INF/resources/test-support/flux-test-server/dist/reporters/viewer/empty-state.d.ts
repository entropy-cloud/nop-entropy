import React from 'react';
interface EmptyStateAction {
    label: string;
    onClick: () => void;
}
export declare function EmptyState({ note, reason, testid, action }: {
    note: string;
    reason?: string;
    testid?: string;
    action?: EmptyStateAction;
}): React.JSX.Element;
export {};
//# sourceMappingURL=empty-state.d.ts.map