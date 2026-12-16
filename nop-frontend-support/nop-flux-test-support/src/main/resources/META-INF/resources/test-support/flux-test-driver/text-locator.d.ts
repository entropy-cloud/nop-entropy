import type { DebuggerApiView, Locator, TextLocatorOptions } from './types.js';
type DocGetter = () => Document;
export declare function createTextLocator(getDoc: DocGetter, text: string | RegExp, options?: TextLocatorOptions, getApi?: () => DebuggerApiView | undefined): Locator;
export {};
//# sourceMappingURL=text-locator.d.ts.map