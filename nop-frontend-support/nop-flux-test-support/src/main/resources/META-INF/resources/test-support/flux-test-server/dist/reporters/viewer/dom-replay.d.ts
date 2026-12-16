import React from 'react';
import type { ViewerSpec } from './types.js';
/** One replay pane: explicit allow-same-origin sandbox only (no allow-scripts
 * — snapshot content never executes; all inspection runs from the parent). */
/** Resource resolution Decision (viewer side): Chrome renders MHTML only as a
 * top-level document, so the panel reconstructs the archived text/html part
 * (quoted-printable decoded) and renders it in a same-origin sandboxed srcdoc
 * iframe. External assets keep their absolute Content-Location URLs — resolvable
 * when the app origin is reachable; offline/file:// degrades with the honest note. */
export declare function parseMhtmlSnapshot(mhtml: string): string | null;
export declare function DomReplayPanel({ spec }: {
    spec: ViewerSpec;
}): React.JSX.Element;
//# sourceMappingURL=dom-replay.d.ts.map