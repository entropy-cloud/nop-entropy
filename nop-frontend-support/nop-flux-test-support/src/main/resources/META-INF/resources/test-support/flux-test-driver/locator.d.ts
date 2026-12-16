import type { DebuggerApiView, Locator, LocatorOptions } from './types.js';
type DocGetter = () => Document;
interface LocatorProbeApi {
    queryOne(): Element | null;
    count(): number;
    isVisible(): boolean;
    readText(): {
        found: boolean;
        value: string | null;
    };
    readAttr(name: string): {
        found: boolean;
        value: string | null;
    };
    readInputValue(): {
        found: boolean;
        value: string | null;
    };
    readEnabled(): {
        found: boolean;
        value: boolean | null;
    };
    readonly intervalMs?: number;
}
export declare function getLocatorProbe(locator: Locator): LocatorProbeApi | undefined;
export declare function createLocator(getDoc: DocGetter, selector: string, options?: LocatorOptions, getApi?: () => DebuggerApiView | undefined): Locator;
export {};
//# sourceMappingURL=locator.d.ts.map