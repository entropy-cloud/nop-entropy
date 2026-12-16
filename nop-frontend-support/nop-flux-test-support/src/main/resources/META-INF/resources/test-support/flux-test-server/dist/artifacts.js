import { writeFileSync } from 'node:fs';
import path from 'node:path';
import { TRACE_FRAME_DECODE_CAP } from './trace.js';
// Caps keep bounded memory/disk on long designer specs (Network.responseReceived
// fires per asset/xhr; unbounded buffers would balloon a 300s spec run).
const CONSOLE_CAP = 500;
const NETWORK_CAP = 500;
/** WT11: per-entry post-body cap (bytes of the UTF-8 string), truncated marker on cut. */
export const NETWORK_BODY_CAP = 8 * 1024;
/** WT11: in-flight request bookkeeping cap (requests without a matching response). */
const NETWORK_PENDING_CAP = 500;
const SENSITIVE_HEADERS = new Set(['authorization', 'cookie', 'proxy-authorization', 'set-cookie']);
/** Sensitive-header masking result merge (headers dict + masked-name set). */
function mergeMasked(target, masked, incoming) {
    return {
        headers: { ...target, ...incoming.headers },
        masked: [...new Set([...masked, ...incoming.masked])],
    };
}
/**
 * WT11: mask sensitive header values (Authorization/Cookie/Proxy-Authorization/
 * Set-Cookie, case-insensitive) keeping the header NAME visible and the masked
 * value carrying the original length so truncation evidence stays honest.
 */
export function maskSensitiveHeaders(headers) {
    const out = {};
    const masked = [];
    for (const [name, value] of Object.entries(headers)) {
        if (SENSITIVE_HEADERS.has(name.toLowerCase())) {
            out[name] = `<masked:${value.length}>`;
            masked.push(name);
        }
        else {
            out[name] = value;
        }
    }
    return { headers: out, masked };
}
function truncateBody(body) {
    if (body.length <= NETWORK_BODY_CAP)
        return { body };
    return { body: body.slice(0, NETWORK_BODY_CAP), truncated: true };
}
function headerRecord(value) {
    const out = {};
    if (value && typeof value === 'object') {
        for (const [name, entry] of Object.entries(value)) {
            if (typeof entry === 'string')
                out[name] = entry;
            else if (Array.isArray(entry))
                out[name] = entry.filter((item) => typeof item === 'string').join('\n');
        }
    }
    return out;
}
/** CDP headers dicts may be string|list-valued; ExtraInformation uses dot-prefixed
 * names for single-value hops — normalize to plain names before masking. */
function extraInfoHeaderRecord(value) {
    const out = {};
    for (const [name, entry] of Object.entries(headerRecord(value))) {
        const cleanName = name.startsWith(':') ? name.slice(1) : name;
        out[cleanName] = entry;
    }
    return out;
}
const UNATTRIBUTED_CAP = 50;
const VIDEO_MAX_FRAMES = 600;
/** Screencast thinning: keep every Nth frame (Page.startScreencast everyNthFrame). */
const VIDEO_EVERY_NTH_FRAME = 4;
/** Short CDP timeout for the failure screenshot so a hung compositor cannot
 * stall the failure path. */
const SCREENSHOT_TIMEOUT_MS = 2_500;
export function sanitizeSpecBase(specName) {
    return (specName.replace(/\.flux-spec\.ts$/, '') || 'spec').replace(/[^A-Za-z0-9._-]+/g, '-');
}
export function createSpecCapture(specName, dir) {
    return {
        base: sanitizeSpecBase(specName),
        dir,
        open: false,
        console: [],
        network: [],
        consoleTruncated: false,
        networkTruncated: false,
        frames: [],
        frameBytes: 0,
        videoTruncated: false,
        artifacts: {},
    };
}
/** Stable short digest of an exception stack (djb2 hex) — full stacks stay on the spec error. */
function stackDigest(stack) {
    let hash = 5381;
    for (let i = 0; i < stack.length; i++) {
        hash = ((hash << 5) + hash + stack.charCodeAt(i)) | 0;
    }
    return (hash >>> 0).toString(16);
}
function summarizeConsoleArgs(args) {
    if (!Array.isArray(args))
        return '';
    return args
        .map((arg) => {
        const value = arg?.value;
        if (value !== undefined) {
            try {
                return typeof value === 'string' ? value : (JSON.stringify(value) ?? String(value));
            }
            catch {
                return String(value);
            }
        }
        return arg?.description ?? '';
    })
        .join(' ')
        .slice(0, 500);
}
function toExceptionEntry(event, attribution) {
    const details = (event.params ?? {}).exceptionDetails;
    const description = details?.exception?.description;
    const message = typeof description === 'string' && description
        ? description
        : typeof details?.exception?.value === 'string' && details.exception.value
            ? details.exception.value
            : typeof details?.text === 'string'
                ? details.text
                : 'unknown exception';
    const entry = { at: Date.now() };
    if (attribution?.targetId)
        entry.targetId = attribution.targetId;
    if (attribution?.spec)
        entry.spec = attribution.spec;
    if (message)
        entry.message = message.slice(0, 500);
    const frames = details?.stackTrace?.callFrames;
    if (Array.isArray(frames) && frames.length > 0) {
        entry.stackDigest = stackDigest(JSON.stringify(frames));
    }
    return entry;
}
/**
 * Per-spec CDP capture: enable Runtime/Network on the page session, buffer
 * console/network frames while the spec window is open, collect screencast
 * keyframes when video is on, and route exceptions arriving after the window
 * closed into the run-level unattributed list. Returns a dispose fn that must
 * be called when the page closes (prevents cross-spec handler accumulation).
 */
export function wireSpecCapture(client, sessionId, capture, options) {
    const offs = [];
    const isCurrent = (event) => event.sessionId === sessionId;
    // WT11: request-side ledger (requestWillBeSent + ExtraInformation merges) keyed
    // by CDP requestId; entries materialize on responseReceived.
    const pendingRequests = new Map();
    const applyExtraHeaders = (event, kind) => {
        if (!isCurrent(event) || !capture.open)
            return;
        const params = event.params;
        const requestId = typeof params?.requestId === 'string' ? params.requestId : null;
        const pending = requestId ? pendingRequests.get(requestId) : undefined;
        if (!pending)
            return;
        const maskedExtra = maskSensitiveHeaders(extraInfoHeaderRecord(params?.headers));
        if (kind === 'request') {
            const merged = mergeMasked(pending.requestHeaders, pending.masked, maskedExtra);
            pending.requestHeaders = merged.headers;
            pending.masked = merged.masked;
        }
        else {
            const merged = mergeMasked(pending.responseHeaders ?? {}, [], maskedExtra);
            pending.responseHeaders = merged.headers;
            pending.masked = [...new Set([...pending.masked, ...merged.masked])];
        }
    };
    offs.push(client.on('Runtime.consoleAPICalled', (event) => {
        if (!isCurrent(event) || !capture.open)
            return;
        if (capture.console.length >= CONSOLE_CAP) {
            capture.consoleTruncated = true;
            return;
        }
        const params = event.params;
        capture.console.push({
            type: typeof params.type === 'string' ? params.type : 'unknown',
            text: summarizeConsoleArgs(params.args),
            at: Date.now(),
        });
    }), client.on('Network.requestWillBeSent', (event) => {
        if (!isCurrent(event) || !capture.open)
            return;
        const params = event.params;
        const request = params?.request ?? {};
        const requestId = typeof params?.requestId === 'string' ? params.requestId : null;
        if (!requestId)
            return;
        const sanitized = maskSensitiveHeaders(headerRecord(request.headers));
        const pending = {
            method: typeof request.method === 'string' ? request.method : '',
            url: typeof request.url === 'string' ? request.url : '',
            requestHeaders: sanitized.headers,
            masked: [...sanitized.masked],
            ...(typeof request.postData === 'string' && request.postData.length > 0
                ? {
                    postData: truncateBody(request.postData).body,
                    ...(truncateBody(request.postData).truncated ? { bodyTruncated: true } : {}),
                }
                : {}),
        };
        if (pendingRequests.size >= NETWORK_PENDING_CAP)
            pendingRequests.clear();
        pendingRequests.set(requestId, pending);
    }), client.on('Network.requestWillBeSentExtraInformation', (event) => applyExtraHeaders(event, 'request')), client.on('Network.responseReceivedExtraInformation', (event) => applyExtraHeaders(event, 'response')), client.on('Network.responseReceived', (event) => {
        if (!isCurrent(event) || !capture.open)
            return;
        if (capture.network.length >= NETWORK_CAP) {
            capture.networkTruncated = true;
            return;
        }
        const params = event.params;
        const response = params?.response ?? {};
        const requestId = typeof params?.requestId === 'string' ? params.requestId : null;
        const pending = requestId ? pendingRequests.get(requestId) : undefined;
        if (requestId)
            pendingRequests.delete(requestId);
        // late response without a captured request (window edge) — fall back to
        // the response-carried request headers, byte-compatible with the TR2 shape.
        const fallbackRequest = maskSensitiveHeaders(headerRecord(params?.request?.headers));
        const requestHeaders = pending?.requestHeaders ?? fallbackRequest.headers;
        const responseHeaders = pending?.responseHeaders ?? {};
        const entry = {
            method: pending?.method ??
                (typeof params?.request?.method === 'string' ? params.request.method : ''),
            url: pending?.url ?? (typeof response.url === 'string' ? response.url : ''),
            status: typeof response.status === 'number' ? response.status : 0,
            mime: typeof response.mimeType === 'string' ? response.mimeType : '',
            ...(pending?.postData !== undefined ? { postData: pending.postData } : {}),
            ...(pending?.bodyTruncated ? { bodyTruncated: true } : {}),
            ...(Object.keys(requestHeaders).length > 0 ? { requestHeaders } : {}),
            ...(Object.keys(responseHeaders).length > 0 ? { responseHeaders } : {}),
            ...(pending !== undefined && pending.masked.length > 0
                ? { maskedHeaders: pending.masked }
                : {}),
        };
        capture.network.push(entry);
    }), client.on('Runtime.exceptionThrown', (event) => {
        // Window closed (late settle / inter-spec gap) → run-level unattributed
        // exception, mirroring Playwright's global error collection. Exceptions
        // inside the open window surface through the spec error itself.
        if (!isCurrent(event) || capture.open)
            return;
        if (options.unattributed.length < UNATTRIBUTED_CAP) {
            options.unattributed.push(toExceptionEntry(event, { targetId: options.targetId, spec: options.spec }));
        }
    }));
    if (options.video) {
        offs.push(client.on('Page.screencastFrame', (event) => {
            if (!isCurrent(event))
                return;
            options.onScreencastFrame?.();
            const data = typeof event.params.data === 'string' ? event.params.data : '';
            if (data &&
                capture.frames.length < VIDEO_MAX_FRAMES &&
                capture.frameBytes < 32 * 1024 * 1024) {
                capture.frames.push({ bytesBase64: data, at: Date.now() });
                capture.frameBytes += data.length;
            }
            else if (data) {
                capture.videoTruncated = true;
            }
            const frameSessionId = typeof event.params.sessionId === 'string' ? event.params.sessionId : undefined;
            void client
                .send('Page.screencastFrameAck', frameSessionId ? { sessionId: frameSessionId } : {}, sessionId)
                .catch(() => {
                // ack failures must never break the spec
            });
        }));
        void client
            .send('Page.startScreencast', { everyNthFrame: VIDEO_EVERY_NTH_FRAME }, sessionId)
            .catch(() => {
            // video is best-effort; a failed start leaves artifacts.video absent
        });
    }
    void client.send('Runtime.enable', {}, sessionId).catch(() => {
        // capture channels are best-effort diagnostics
    });
    void client.send('Network.enable', {}, sessionId).catch(() => {
        // capture channels are best-effort diagnostics
    });
    return () => {
        for (const off of offs.splice(0))
            off();
        if (options.video) {
            void client.send('Page.stopScreencast', {}, sessionId).catch(() => {
                // page/session may already be gone
            });
        }
    };
}
/**
 * Close out a spec's capture: on failure write the screenshot (page is still
 * open here — call before page.close), console/network records, and (video on)
 * the keyframe record. Failed specs additionally decode screencast frames into
 * `artifacts/<base>.frame-<n>.jpeg` files (WT3 frame-disk chain) and register
 * the failure screenshot as a failure-boundary frame. Returns the frame index
 * consumed by the trace session payload. Every write degrades to a skip on
 * error so artifact collection never changes the spec verdict.
 */
export async function finalizeSpecCapture(capture, page, options) {
    const frameIndex = [];
    if (options.failed && options.screenshot !== 'off') {
        try {
            const png = await page.screenshot({
                fullPage: options.screenshot === 'fullPage',
                timeoutMs: SCREENSHOT_TIMEOUT_MS,
            });
            if (png.length > 0) {
                const name = `${capture.base}.failed.png`;
                writeFileSync(path.join(capture.dir, name), png);
                capture.artifacts.screenshot = name;
                // WT3 boundary-frame channel Decision: the runner-side failure
                // captureScreenshot doubles as the failure-boundary frame (zero extra
                // page round-trip); discriminated in the frame index via kind.
                frameIndex.push({ file: name, at: Date.now(), kind: 'failure-boundary' });
            }
        }
        catch {
            // page already crashed / CDP gone — screenshot absent, verdict untouched
        }
    }
    if (options.failed && capture.console.length > 0) {
        try {
            const name = `${capture.base}.console.json`;
            writeFileSync(path.join(capture.dir, name), JSON.stringify({ entries: capture.console, truncated: capture.consoleTruncated }, null, 2));
            capture.artifacts.console = name;
        }
        catch {
            // best-effort
        }
    }
    if (options.failed && capture.network.length > 0) {
        try {
            const name = `${capture.base}.network.json`;
            writeFileSync(path.join(capture.dir, name), JSON.stringify({ entries: capture.network, truncated: capture.networkTruncated }, null, 2));
            capture.artifacts.network = name;
        }
        catch {
            // best-effort
        }
    }
    let framesTruncated = false;
    if (options.video && capture.frames.length > 0) {
        try {
            const name = `${capture.base}.video.json`;
            writeFileSync(path.join(capture.dir, name), JSON.stringify({
                mode: 'keyframes',
                mime: 'image/jpeg',
                frameCount: capture.frames.length,
                frames: capture.frames,
                truncated: capture.videoTruncated,
            }, null, 2));
            capture.artifacts.video = name;
        }
        catch {
            // best-effort
        }
        if (options.failed) {
            const decode = capture.frames.slice(0, TRACE_FRAME_DECODE_CAP);
            framesTruncated = capture.frames.length > TRACE_FRAME_DECODE_CAP;
            const files = [];
            for (let i = 0; i < decode.length; i++) {
                const frame = decode[i];
                try {
                    const file = `${capture.base}.frame-${i}.jpeg`;
                    writeFileSync(path.join(capture.dir, file), Buffer.from(frame.bytesBase64, 'base64'));
                    files.push(file);
                    frameIndex.push({ file, at: frame.at, kind: 'screencast' });
                }
                catch {
                    // single-frame decode failure stays best-effort
                }
            }
            if (files.length > 0)
                capture.artifacts.frames = files;
        }
    }
    frameIndex.sort((a, b) => a.at - b.at);
    return { frameIndex, framesTruncated };
}
