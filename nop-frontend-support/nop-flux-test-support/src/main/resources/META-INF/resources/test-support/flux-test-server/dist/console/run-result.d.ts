import React from 'react';
/**
 * Error-shape normalization for the failure drawer: live WS payloads and the
 * persisted RunHistoryRecord both carry `error` as `{ message, stack }`, while
 * older producers sent a plain string. The drawer used to render the object
 * directly → React "Objects are not valid as a React child" crash (TR1 fix).
 */
interface NormalizedRunError {
    message: string;
    stack?: string;
}
export declare function normalizeRunError(error: string | {
    message?: unknown;
    stack?: unknown;
} | undefined | null): NormalizedRunError | null;
/**
 * WT13 P2 inline code frame: when the runner stack names a test-author
 * `*.flux-spec.ts:line:col` frame, pull that window through the read-only
 * `api/source` endpoint and render it with the report viewer's frame anatomy.
 * `unavailable` is honest degradation (server refused / file gone / dev-mode
 * stack without test-author frames) — the raw stack stays visible below.
 */
export declare function RunErrorCodeFrame({ stack, spec }: {
    stack: string;
    spec?: string;
}): React.ReactElement | null;
export declare function RunErrorDetail(props: {
    error: string | {
        message?: unknown;
        stack?: unknown;
    } | undefined | null;
    spec?: string;
    /** Stack to prefer over the error's own (the run record's page-captured frame). */
    stack?: string;
}): React.ReactElement;
export {};
//# sourceMappingURL=run-result.d.ts.map