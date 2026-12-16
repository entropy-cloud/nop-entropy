import React from 'react';
/**
 * WT6 semantic probe panel (console side): sends `probe.*` request frames over
 * the WT5 bidirectional console channel; the runner fallback slot forwards them
 * into the active page's in-kernel automation api via CDP evaluate. Probe
 * answers render as immediate result cards — probes are interactive, they never
 * enter results.json.
 */
export type ProbeSend = (method: string, params: Record<string, unknown>) => Promise<Record<string, unknown>>;
export declare function ProbePanel({ send }: {
    send: ProbeSend;
}): React.ReactElement;
//# sourceMappingURL=probe-panel.d.ts.map