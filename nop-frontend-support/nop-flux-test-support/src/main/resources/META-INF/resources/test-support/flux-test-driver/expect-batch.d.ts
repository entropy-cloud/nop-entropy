import type { BatchAssertionResult, BatchAssertionSpec, Locator, WebExpectNotify } from './types.js';
interface ExpectBatchOptions {
    mode?: 'all' | 'failFast';
    throwOnFailure?: boolean;
}
export declare function createExpectBatch(resolveLocator: (selector: string) => Locator, notify: WebExpectNotify): (specs: BatchAssertionSpec[], options?: ExpectBatchOptions) => Promise<BatchAssertionResult[]>;
export {};
//# sourceMappingURL=expect-batch.d.ts.map