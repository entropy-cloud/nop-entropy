import type { Locator, LocatorOptions } from './types.js';
type DocGetter = () => Document;
/** Selector covering explicit `[role=]` and the implicit roles batch-1 specs rely on. */
export declare function buildRoleSelector(role: string, level?: number): string;
/** Playwright-style accessible-name matching: string = full case-insensitive; RegExp = partial. */
export declare function matchesAccessibleName(element: Element, matcher: string | RegExp): boolean;
export declare function accessibleName(element: Element): string;
/** Locator over a role selector with accessible-name post-filtering. */
export declare function createRoleLocator(getDoc: DocGetter, selector: string, name: string | RegExp, options?: LocatorOptions): Locator;
export {};
//# sourceMappingURL=roles.d.ts.map