import { toTraceAnchors, toTraceCheckpoints, toTraceInputs } from '../../trace.js';
/** Inline light-data caps (WT3 Decision): the report stays self-contained with
 * light trace data; frame images always stay artifacts-relative. */
export const TRACE_INLINE_ANCHOR_CAP = 300;
export const TRACE_INLINE_CHECKPOINT_CAP = 50;
export const TRACE_INLINE_INPUT_CAP = 300;
/**
 * Project a parsed `<base>.session.json` payload into the inline light trace
 * view. Unknown/absent payload yields null (the spec gets the honest absent
 * note). Frame images are never inlined — only their artifacts file refs.
 * Anchor/checkpoint/input normalization reuses the trace.ts converters
 * (single clone owner — WT3 delivery-round dedup).
 */
export function buildTraceView(payload) {
    if (!payload || typeof payload !== 'object')
        return null;
    const record = payload;
    const session = (record.session && typeof record.session === 'object' ? record.session : {});
    const meta = (session.meta && typeof session.meta === 'object' ? session.meta : {});
    const clock = (session.clock && typeof session.clock === 'object' ? session.clock : {});
    const anchorsRaw = Array.isArray(session.eventAnchors) ? session.eventAnchors : Array.isArray(session.anchors) ? session.anchors : [];
    const anchors = toTraceAnchors(anchorsRaw);
    const checkpoints = toTraceCheckpoints(session.checkpoints);
    const inputs = toTraceInputs(session.inputs);
    const framesRaw = Array.isArray(record.frames) ? record.frames : [];
    const frames = framesRaw
        .filter((entry) => entry !== null && typeof entry === 'object')
        .map((frame) => ({
        file: typeof frame.file === 'string' ? frame.file : '',
        at: typeof frame.at === 'number' ? frame.at : 0,
        ...(frame.kind === 'failure-boundary' ? { kind: 'failure-boundary' } : frame.kind === 'screencast' ? { kind: 'screencast' } : {}),
    }))
        .filter((frame) => frame.file !== '');
    // WT9: DOM snapshot dual refs stay artifacts-relative (never inlined); the
    // runner cap (20) already bounds the list, so no extra projection cap here.
    const domSnapshots = Array.isArray(record.domSnapshots)
        ? record.domSnapshots
            .filter((entry) => entry !== null && typeof entry === 'object')
            .map((snap) => ({
            seq: typeof snap.seq === 'number' ? snap.seq : 0,
            at: typeof snap.at === 'number' ? snap.at : 0,
            html: typeof snap.html === 'string' ? snap.html : '',
            ax: typeof snap.ax === 'string' ? snap.ax : '',
        }))
            .filter((snap) => snap.html !== '' && snap.ax !== '')
        : [];
    const inlineTruncated = anchors.length > TRACE_INLINE_ANCHOR_CAP || checkpoints.length > TRACE_INLINE_CHECKPOINT_CAP || inputs.length > TRACE_INLINE_INPUT_CAP;
    return {
        origin: typeof clock.origin === 'number' ? clock.origin : typeof meta.startedAt === 'number' ? meta.startedAt : 0,
        anchors: anchors.slice(0, TRACE_INLINE_ANCHOR_CAP),
        checkpoints: checkpoints.slice(0, TRACE_INLINE_CHECKPOINT_CAP),
        inputs: inputs.slice(0, TRACE_INLINE_INPUT_CAP),
        frames,
        ...(domSnapshots.length > 0 ? { domSnapshots } : {}),
        ...(record.domTruncated === true ? { domTruncated: true } : {}),
        ...(typeof record.frameStrategy === 'string' ? { frameStrategy: record.frameStrategy } : {}),
        ...(session.truncated === true ? { truncated: true } : {}),
        ...(inlineTruncated ? { inlineTruncated: true } : {}),
        ...(record.framesTruncated === true ? { framesTruncated: true } : {}),
        ...(record.videoTruncated === true ? { videoTruncated: true } : {}),
    };
}
