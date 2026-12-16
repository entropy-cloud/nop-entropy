import type { ViewerTrace } from './types.js';
/** Inline light-data caps (WT3 Decision): the report stays self-contained with
 * light trace data; frame images always stay artifacts-relative. */
export declare const TRACE_INLINE_ANCHOR_CAP = 300;
export declare const TRACE_INLINE_CHECKPOINT_CAP = 50;
export declare const TRACE_INLINE_INPUT_CAP = 300;
/**
 * Project a parsed `<base>.session.json` payload into the inline light trace
 * view. Unknown/absent payload yields null (the spec gets the honest absent
 * note). Frame images are never inlined — only their artifacts file refs.
 * Anchor/checkpoint/input normalization reuses the trace.ts converters
 * (single clone owner — WT3 delivery-round dedup).
 */
export declare function buildTraceView(payload: unknown): ViewerTrace | null;
//# sourceMappingURL=trace-view.d.ts.map