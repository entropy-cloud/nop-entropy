import { writeFileSync } from 'node:fs';
import path from 'node:path';
/** Snapshot density default: first anchor + every Nth + the final anchor. */
export const SNAPSHOT_SAMPLE_INTERVAL = 5;
/** Snapshot count cap per spec window (truncated chain beyond). */
export const SNAPSHOT_CAP = 20;
/** Single snapshot byte cap — oversized documents are skipped and counted. */
export const SNAPSHOT_MAX_BYTES = 2 * 1024 * 1024;
/** c-tier supplement frame caps. */
export const MUTATION_FRAME_CAP = 40;
export const MUTATION_FRAME_MAX_BYTES = 512 * 1024;
/** c-tier wire constants: debounce after the notify, correlation window against
 * screencast-frame arrival, and the min gap between supplement frames. */
export const MUTATION_DEBOUNCE_MS = 250;
export const MUTATION_CORRELATION_WINDOW_MS = 700;
export const MUTATION_MIN_GAP_MS = 1000;
/** Forced/supplement frame encode params (screencast-adjacent jpeg quality). */
const FRAME_SHOT_PARAMS = { format: 'jpeg', quality: 60 };
/** Density tier predicate: the first seen anchor, every Nth seq, else false
 * (the final anchor is appended at finalize regardless of tier). */
export function isSampledAnchor(seq, interval = SNAPSHOT_SAMPLE_INTERVAL) {
    return seq === 1 || seq % interval === 0;
}
export function createDomCapture(client, sessionId, capture, options) {
    const state = {
        snapshots: [],
        snapshotTruncated: false,
        snapshotSkippedOversize: 0,
        mutationFrames: [],
        mutationTruncated: false,
        mutationFrameBytes: 0,
        forcedFrames: [],
        forcedTruncated: false,
        lastSeq: 0,
        inFlight: false,
        queuedSeqs: [],
        lastFrameAt: 0,
        lastSupplementAt: 0,
        pending: null,
        closed: false,
    };
    const captureScreenshotJpeg = async () => {
        const result = await client.send('Page.captureScreenshot', { ...FRAME_SHOT_PARAMS }, sessionId, 2_500);
        const data = typeof result.data === 'string' ? result.data : '';
        if (!data)
            return null;
        return { bytes: Buffer.from(data, 'base64').length, data };
    };
    const writeFrame = (bytes, data, kind, seq) => {
        const list = kind === 'mutation' ? state.mutationFrames : state.forcedFrames;
        if (list.length >= MUTATION_FRAME_CAP || (kind === 'mutation' && state.mutationFrameBytes + bytes > MUTATION_FRAME_MAX_BYTES)) {
            if (kind === 'mutation')
                state.mutationTruncated = true;
            else
                state.forcedTruncated = true;
            return null;
        }
        const file = kind === 'mutation' ? `${capture.base}.mframe-${list.length}.jpeg` : `${capture.base}.bframe-${seq ?? list.length}.jpeg`;
        try {
            writeFileSync(path.join(capture.dir, file), Buffer.from(data, 'base64'));
        }
        catch {
            return null;
        }
        const ref = { file, at: Date.now(), kind };
        list.push(ref);
        if (kind === 'mutation')
            state.mutationFrameBytes += bytes;
        return ref;
    };
    const captureAnchorArtifacts = async (seq) => {
        if (state.closed)
            return;
        // anchors arrive batched (log.emit ships up to 20 per tick): queue instead
        // of dropping so every sampled seq keeps its snapshot (latest wins in-flight)
        if (state.inFlight) {
            if (!state.queuedSeqs.includes(seq))
                state.queuedSeqs.push(seq);
            return;
        }
        state.inFlight = true;
        try {
            // dual artifacts share one anchor: serialized document (Page.captureSnapshot
            // MHTML — the protocol's serialized-document face; Chrome has no
            // DOM.captureSnapshot — Content-Location URLs keep external resources
            // resolvable against the app origin) + full AXTree
            const dom = await client.send('Page.captureSnapshot', { format: 'mhtml' }, sessionId, 5_000);
            const ax = await client.send('Accessibility.getFullAXTree', {}, sessionId, 5_000);
            const html = typeof dom.data === 'string' ? dom.data : '';
            if (!html || state.snapshots.length >= SNAPSHOT_CAP) {
                state.snapshotTruncated = true;
                return;
            }
            const bytes = Buffer.byteLength(html);
            if (bytes > SNAPSHOT_MAX_BYTES) {
                state.snapshotSkippedOversize += 1;
                return;
            }
            const htmlFile = `${capture.base}.dom-${seq}.mhtml`;
            const axFile = `${capture.base}.ax-${seq}.json`;
            writeFileSync(path.join(capture.dir, htmlFile), html);
            writeFileSync(path.join(capture.dir, axFile), JSON.stringify(ax.nodes ?? [], null, 2));
            state.snapshots.push({ seq, at: Date.now(), html: htmlFile, ax: axFile, bytes });
        }
        catch {
            // best-effort: channel down / page navigating — snapshot absent, verdict untouched
        }
        finally {
            state.inFlight = false;
            if (!state.closed && state.queuedSeqs.length > 0) {
                const next = state.queuedSeqs.shift();
                void captureAnchorArtifacts(next);
            }
        }
    };
    const supplementMutationFrame = async (mutationAt) => {
        if (state.closed)
            return;
        try {
            // cross-check (single clock base): a screencast frame arriving within the
            // correlation window after the mutation means the compositor already
            // covered the change — no supplement.
            if (state.lastFrameAt >= mutationAt - MUTATION_CORRELATION_WINDOW_MS)
                return;
            if (Date.now() - state.lastSupplementAt < MUTATION_MIN_GAP_MS)
                return;
            const shot = await captureScreenshotJpeg();
            if (!shot)
                return;
            if (!writeFrame(shot.bytes, shot.data, 'mutation', undefined))
                return;
            state.lastSupplementAt = Date.now();
        }
        catch {
            // compositor gone / session closing — supplement skipped
        }
    };
    return {
        onKernelAnchor(seq) {
            if (state.closed || seq <= state.lastSeq)
                return;
            state.lastSeq = seq;
            if (options.strategy === 'every-event') {
                void captureScreenshotJpeg()
                    .then((shot) => {
                    if (!shot)
                        return;
                    if (!writeFrame(shot.bytes, shot.data, 'anchor-forced', seq))
                        state.forcedTruncated = true;
                })
                    .catch(() => {
                    state.forcedTruncated = true;
                });
            }
            if (options.density === 'per-anchor' || isSampledAnchor(seq)) {
                void captureAnchorArtifacts(seq);
            }
        },
        onMutationNotify(at) {
            if (state.closed || options.strategy !== 'mutation')
                return;
            if (state.pending)
                return;
            const timer = setTimeout(() => {
                state.pending = null;
                void supplementMutationFrame(at);
            }, MUTATION_DEBOUNCE_MS);
            state.pending = { timer };
        },
        onScreencastFrame() {
            state.lastFrameAt = Date.now();
        },
        async finalize() {
            // terminal anchor always lands a snapshot so the replay tab has an end state
            const hasLast = state.snapshots.some((snap) => snap.seq === state.lastSeq);
            if (!state.closed && state.lastSeq > 0 && !hasLast && state.snapshots.length < SNAPSHOT_CAP) {
                await captureAnchorArtifacts(state.lastSeq);
            }
            if (state.pending) {
                clearTimeout(state.pending.timer);
                state.pending = null;
            }
            state.closed = true;
            return {
                frames: [...state.mutationFrames, ...state.forcedFrames],
                snapshots: [...state.snapshots],
                snapshotTruncated: state.snapshotTruncated,
                snapshotSkippedOversize: state.snapshotSkippedOversize,
                mutationTruncated: state.mutationTruncated,
                forcedTruncated: state.forcedTruncated,
                lastSeq: state.lastSeq,
            };
        },
    };
}
