import type { ViewerReport } from './types.js';
/**
 * Prerender the viewer shell so the report opens with visible content even
 * before JS executes; `hydrate.tsx` re-renders the identical tree with the
 * same embedded JSON so hydrateRoot never mismatches. renderToString (not
 * renderToStaticMarkup) because hydrateRoot expects its `<!-- -->` adjacent
 * text-node separators (React 19 reports a text mismatch otherwise).
 */
export declare function renderViewerMarkup(report: ViewerReport): string;
//# sourceMappingURL=prerender.d.ts.map