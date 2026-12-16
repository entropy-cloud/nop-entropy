import type { AssertCheck, DebuggerApiView, ExpectApi } from './types.js';
type Notify = (check: AssertCheck) => void;
export declare function createExpect(getApi: () => DebuggerApiView | undefined, notify: Notify): ExpectApi;
export {};
//# sourceMappingURL=expect.d.ts.map