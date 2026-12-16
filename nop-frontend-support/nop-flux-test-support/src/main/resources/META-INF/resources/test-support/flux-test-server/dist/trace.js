/**
 * WT3 trace channel pure core (Node side): session summarization with caps,
 * frame↔anchor alignment, adjacent-checkpoint path-hash diffs, and step→anchor
 * proximity mapping. Consumes only the DevSession wire shape (protocol-level
 * structural types — no nop-debugger implementation dependency).
 */
/** WT3 Decision: failed/timeout spec trace payload caps (TR2 truncation semantics). */
export const TRACE_ANCHORS_CAP = 1000;
export const TRACE_CHECKPOINTS_CAP = 200;
export const TRACE_ENV_FRAMES_CAP = 50;
export const TRACE_INPUTS_CAP = 500;
export const TRACE_LOGS_CAP = 100;
/** WT3 Decision: frame file decode cap (screencast itself is already capped at 600/32MB). */
export const TRACE_FRAME_DECODE_CAP = 200;
export const TRACE_REDACTION_NOTE = 'redacted in-page by nop-debugger redactData before session handoff; Node side performs no second-pass redaction';
function asRecord(value) {
    return value && typeof value === 'object' ? value : {};
}
function capCount(value, cap) {
    const items = Array.isArray(value) ? value : [];
    return { items: items.slice(0, cap), truncated: items.length > cap };
}
export function toTraceAnchors(value) {
    if (!Array.isArray(value))
        return [];
    return value.filter((entry) => entry !== null && typeof entry === 'object').map((entry) => {
        const anchor = {
            seq: typeof entry.seq === 'number' ? entry.seq : 0,
            at: typeof entry.at === 'number' ? entry.at : 0,
            kind: typeof entry.kind === 'string' ? entry.kind : '',
            summary: typeof entry.summary === 'string' ? entry.summary : '',
            kernelEventId: typeof entry.kernelEventId === 'number' ? entry.kernelEventId : 0,
            ...(typeof entry.parentEventId === 'number' ? { parentEventId: entry.parentEventId } : {}),
            ...(typeof entry.nodeId === 'string' ? { nodeId: entry.nodeId } : {}),
            ...(typeof entry.actionType === 'string' ? { actionType: entry.actionType } : {}),
            ...(typeof entry.rendererType === 'string' ? { rendererType: entry.rendererType } : {}),
            ...(typeof entry.path === 'string' ? { path: entry.path } : {}),
        };
        return anchor;
    });
}
export function toTraceCheckpoints(value) {
    if (!Array.isArray(value))
        return [];
    return value.map((entry) => {
        const record = asRecord(entry);
        const checkpoint = { step: typeof record.step === 'number' ? record.step : 0 };
        if (typeof record.epoch === 'number')
            checkpoint.epoch = record.epoch;
        if (record.revisions && typeof record.revisions === 'object')
            checkpoint.revisions = record.revisions;
        if (record.pathHashes && typeof record.pathHashes === 'object')
            checkpoint.pathHashes = record.pathHashes;
        return checkpoint;
    });
}
export function toTraceInputs(value) {
    if (!Array.isArray(value))
        return [];
    return value
        .filter((entry) => entry !== null && typeof entry === 'object')
        .map((entry) => {
        const record = entry;
        return {
            seq: typeof record.seq === 'number' ? record.seq : 0,
            at: typeof record.at === 'number' ? record.at : 0,
            type: typeof record.type === 'string' ? record.type : '',
        };
    });
}
/** Normalize an in-page DevSession into the trace payload session with caps applied. */
export function summarizeSessionForTrace(raw) {
    const record = asRecord(raw);
    const meta = asRecord(record.meta);
    const clock = asRecord(record.clock);
    const anchors = capCount(record.eventAnchors, TRACE_ANCHORS_CAP);
    const checkpoints = capCount(record.checkpoints, TRACE_CHECKPOINTS_CAP);
    const envFrames = capCount(record.envFrames, TRACE_ENV_FRAMES_CAP);
    const inputs = capCount(record.inputs, TRACE_INPUTS_CAP);
    const logs = capCount(record.logs, TRACE_LOGS_CAP);
    const truncated = anchors.truncated || checkpoints.truncated || envFrames.truncated || inputs.truncated || logs.truncated;
    const session = {
        version: 1,
        meta: {
            ...(typeof meta.startedAt === 'number' ? { startedAt: meta.startedAt } : {}),
            ...(typeof meta.endedAt === 'number' ? { endedAt: meta.endedAt } : {}),
        },
        clock: { ...(typeof clock.origin === 'number' ? { origin: clock.origin } : {}) },
        anchors: toTraceAnchors(anchors.items),
        checkpoints: toTraceCheckpoints(checkpoints.items),
        inputs: toTraceInputs(inputs.items),
        envFrames: envFrames.items,
        logs: logs.items,
        ...(truncated ? { truncated: true } : {}),
    };
    return { session, truncated };
}
/**
 * Align screencast frames (epoch ms) with session event anchors (relative ms
 * from session start): anchor absolute time = origin + anchor.at; each frame
 * covers [at, nextAt). Every anchor lands in exactly one interval or none
 * (before the first frame / after the last one — honestly 无帧).
 */
export function alignFramesToAnchors(frames, anchors, origin) {
    const alignedFrames = frames.map((frame, index) => ({
        index,
        at: frame.at,
        fromRel: frame.at - origin,
        toRel: index + 1 < frames.length ? frames[index + 1].at - origin : Number.POSITIVE_INFINITY,
        anchorCount: 0,
        anchorSeqs: [],
    }));
    const alignedAnchors = anchors.map((anchor) => {
        const abs = origin + anchor.at;
        const hit = alignedFrames.find((frame, index) => frame.at <= abs && (index + 1 >= alignedFrames.length || abs < alignedFrames[index + 1].at));
        if (!hit)
            return { seq: anchor.seq, frameIndex: null };
        hit.anchorCount += 1;
        hit.anchorSeqs.push(anchor.seq);
        return { seq: anchor.seq, frameIndex: hit.index };
    });
    return { frames: alignedFrames, anchors: alignedAnchors };
}
/**
 * Adjacent-checkpoint path-hash diff (checkpoint density is every 5 automation
 * steps per the recorder contract — steps without checkpoints show the honest
 * empty state, see the trace panel disclosure).
 */
export function diffAdjacentCheckpoints(checkpoints) {
    const transitions = [];
    for (let i = 1; i < checkpoints.length; i++) {
        const prev = checkpoints[i - 1].pathHashes ?? {};
        const next = checkpoints[i].pathHashes ?? {};
        const changes = [];
        for (const path of Object.keys(next)) {
            if (!(path in prev))
                changes.push({ path, kind: 'added' });
            else if (prev[path] !== next[path])
                changes.push({ path, kind: 'changed' });
        }
        for (const path of Object.keys(prev)) {
            if (!(path in next))
                changes.push({ path, kind: 'removed' });
        }
        transitions.push({ fromStep: checkpoints[i - 1].step, toStep: checkpoints[i].step, changes });
    }
    return transitions;
}
/** Nearest anchor by relative time (for step→anchor divergence highlighting). */
export function nearestAnchorSeq(anchors, atMs) {
    let best = null;
    for (const anchor of anchors) {
        const delta = Math.abs(anchor.at - atMs);
        if (!best || delta < best.delta)
            best = { seq: anchor.seq, delta };
    }
    return best ? best.seq : null;
}
