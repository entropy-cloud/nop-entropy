import React from 'react';
import { renderToString } from 'react-dom/server';
import { ReportViewerApp } from './app.js';
/**
 * Prerender the viewer shell so the report opens with visible content even
 * before JS executes; `hydrate.tsx` re-renders the identical tree with the
 * same embedded JSON so hydrateRoot never mismatches. renderToString (not
 * renderToStaticMarkup) because hydrateRoot expects its `<!-- -->` adjacent
 * text-node separators (React 19 reports a text mismatch otherwise).
 */
export function renderViewerMarkup(report) {
    return renderToString(React.createElement(ReportViewerApp, { report }));
}
