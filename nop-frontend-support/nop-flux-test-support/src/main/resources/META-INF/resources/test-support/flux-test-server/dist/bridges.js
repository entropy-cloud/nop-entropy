import { randomBytes } from 'node:crypto';
import { rmSync } from 'node:fs';
import { mkdir, mkdtemp, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { FluxTestError } from './errors.js';
import { buildAxeRunExpression, resolveAxeSource } from './axe-runner.js';
import { buildClipboardGrantSource, hasClipboardPermission } from './clipboard-shim.js';
import { buildClockRestoreSource, buildClockShimSource } from './clock-shim.js';
import { createDownloadRouter } from './download-router.js';
import { handleVisualExpect, } from './visual-snapshot.js';
/** Playwright permission names → CDP Browser.grantPermissions names. */
const PERMISSION_MAP = {
    'clipboard-read': 'clipboardReadWrite',
    'clipboard-write': 'clipboardSanitizedWrite',
};
function sanitizeTagSegment(raw) {
    if (typeof raw !== 'string')
        return '';
    return raw
        .trim()
        .replace(/[^a-zA-Z0-9._-]+/g, '_')
        .replace(/^\.+/, '');
}
function resolveScreenshotFilename(tag, fallbackId) {
    const fromTag = sanitizeTagSegment(tag);
    if (fromTag)
        return fromTag;
    const fromId = sanitizeTagSegment(fallbackId);
    if (fromId)
        return fromId;
    return `screenshot-${Date.now()}`;
}
export async function createBridgeState(client) {
    const uploadDir = await mkdtemp(path.join(tmpdir(), 'flux-test-uploads-'));
    return {
        client,
        uploadDir,
        downloadRouter: createDownloadRouter(client),
        axeInjected: false,
        axeInjectedSessions: new Set(),
        uploadSeq: 0,
    };
}
/**
 * Page→Node special-bridge requests (`bridge.*` on the real-input relay):
 * initScript / clipboard permissions / download capture, all via CDP.
 * `page` is the runner's active page (addInitScript targets its session).
 */
export async function handleBridgeRequest(state, page, method, params = {}, specContext) {
    if (!method.startsWith('bridge.'))
        throw new FluxTestError('bridge-unknown', `not a bridge method: ${method}`);
    switch (method) {
        case 'bridge.addInitScript': {
            const source = String(params.source ?? '');
            if (!source)
                throw new FluxTestError('bridge-invalid-params', 'bridge.addInitScript requires source');
            await state.client.send('Page.addScriptToEvaluateOnNewDocument', { source }, page.sessionId);
            return { ok: true };
        }
        case 'bridge.grantPermissions': {
            const raw = Array.isArray(params.permissions) ? params.permissions : [];
            if (raw.length === 0)
                throw new FluxTestError('bridge-invalid-params', 'bridge.grantPermissions requires permissions');
            if (hasClipboardPermission(raw)) {
                const grantSource = buildClipboardGrantSource(raw);
                await state.client.send('Page.addScriptToEvaluateOnNewDocument', { source: grantSource }, page.sessionId);
                if (typeof page.evaluate === 'function') {
                    await page.evaluate(grantSource);
                }
            }
            const permissions = raw.map((name) => PERMISSION_MAP[name] ?? name);
            await state.client.send('Browser.grantPermissions', {
                permissions,
                ...(page.browserContextId ? { browserContextId: page.browserContextId } : {}),
            });
            return { ok: true };
        }
        case 'bridge.armDownload': {
            const downloadDir = await state.downloadRouter.armDownload(page);
            if (specContext)
                specContext.downloadDir = downloadDir;
            return { ok: true };
        }
        case 'bridge.waitForDownload': {
            const timeoutMs = Number(params.timeoutMs ?? 15_000);
            const download = await state.downloadRouter.waitForDownload(page, timeoutMs);
            return { suggestedFilename: download.suggestedFilename, guid: download.guid };
        }
        case 'bridge.setInputFiles': {
            const selector = String(params.selector ?? '');
            const raw = Array.isArray(params.files)
                ? params.files
                : [];
            if (!selector)
                throw new FluxTestError('bridge-invalid-params', 'bridge.setInputFiles requires selector');
            if (raw.length === 0)
                throw new FluxTestError('bridge-invalid-params', 'bridge.setInputFiles requires files');
            const base64Of = (file) => typeof file.bufferBase64 === 'string'
                ? file.bufferBase64
                : Buffer.from(String(file.buffer ?? '')).toString('base64');
            const files = [];
            const seq = ++state.uploadSeq;
            const nonce = randomBytes(4).toString('hex');
            const safeTarget = page.targetId.replace(/[^a-zA-Z0-9_-]/g, '_');
            const batchDir = path.join(state.uploadDir, `${safeTarget}-${seq}-${nonce}`);
            await mkdir(batchDir, { recursive: true });
            if (specContext)
                (specContext.uploadBatchDirs ??= []).push(batchDir);
            for (const [index, file] of raw.entries()) {
                const name = String(file.name ?? `upload-${index}`);
                // Basename-only temp file: Chrome derives the input's File.name from
                // the path basename, so a per-request batch dir keeps names intact.
                const target = path.join(batchDir, path.basename(name) || `upload-${index}`);
                await writeFile(target, Buffer.from(base64Of(file), 'base64'));
                files.push(target);
            }
            // CDP file-upload path: node id → matching input → files attribute.
            const document = await state.client.send('DOM.getDocument', {}, page.sessionId);
            const rootNodeId = Number(document.root?.nodeId ?? 0);
            if (!rootNodeId)
                throw new FluxTestError('bridge-upload-failed', 'DOM.getDocument returned no root node');
            const query = await state.client.send('DOM.querySelector', { nodeId: rootNodeId, selector }, page.sessionId);
            const nodeId = Number(query.nodeId ?? 0);
            if (!nodeId)
                throw new FluxTestError('bridge-upload-failed', `no element matches ${selector}`);
            await state.client.send('DOM.setFileInputFiles', { files, nodeId }, page.sessionId);
            return { ok: true, count: files.length };
        }
        case 'bridge.setTimezoneOverride': {
            const timezoneId = String(params.timezoneId ?? '');
            if (!timezoneId)
                throw new FluxTestError('bridge-invalid-params', 'bridge.setTimezoneOverride requires timezoneId');
            await state.client.send('Emulation.setTimezoneOverride', { timezoneId }, page.sessionId);
            return { ok: true };
        }
        case 'bridge.axeRun': {
            const options = {
                withTags: Array.isArray(params.withTags) ? params.withTags : undefined,
                withRules: Array.isArray(params.withRules) ? params.withRules : undefined,
            };
            const alreadyInjected = specContext
                ? specContext.axeInjected
                : state.axeInjected || state.axeInjectedSessions.has(page.sessionId);
            if (!alreadyInjected) {
                // Value-terminate the UMD source so Runtime.evaluate's returnByValue
                // serializes `true` instead of axe's circular export surface.
                await page.evaluate(`${resolveAxeSource()}; true`);
                if (specContext) {
                    specContext.axeInjected = true;
                }
                else {
                    state.axeInjectedSessions.add(page.sessionId);
                }
            }
            const summary = await page.evaluate(buildAxeRunExpression(options));
            return summary;
        }
        case 'bridge.clockSetFixedTime': {
            const epochMs = Number(params.epochMs);
            if (!Number.isFinite(epochMs))
                throw new FluxTestError('bridge-invalid-params', 'bridge.clockSetFixedTime requires epochMs');
            return (await page.evaluate(buildClockShimSource(epochMs)));
        }
        case 'bridge.clockRestore': {
            return (await page.evaluate(buildClockRestoreSource()));
        }
        case 'bridge.visualExpect': {
            return handleVisualExpect(page, params, {
                specName: specContext?.specName ?? 'unknown-spec',
                ...(specContext?.captureDir ? { captureDir: specContext.captureDir } : {}),
                ...(specContext?.visual ? { visual: specContext.visual } : {}),
                ...(specContext?.registerVisualArtifact
                    ? { registerVisualArtifact: specContext.registerVisualArtifact }
                    : {}),
            });
        }
        case 'bridge.saveScreenshot': {
            if (!specContext?.exportScreenshots) {
                return { ok: true, skipped: true };
            }
            const captureDir = specContext.captureDir;
            if (!captureDir) {
                throw new FluxTestError('bridge-invalid-params', 'bridge.saveScreenshot requires captureDir on specContext');
            }
            const tag = resolveScreenshotFilename(params.tag, params.id);
            const fullPage = params.fullPage === true;
            const bytes = await page.screenshot({ fullPage });
            await mkdir(captureDir, { recursive: true });
            const filePath = path.join(captureDir, `${tag}.png`);
            await writeFile(filePath, bytes);
            return { ok: true, path: filePath, tag, bytes: bytes.length };
        }
        default:
            throw new FluxTestError('bridge-unknown', `unknown bridge method ${method}`);
    }
}
export function disposeBridgeState(state) {
    state.downloadRouter.disposeAll();
    try {
        rmSync(state.uploadDir, { recursive: true, force: true });
    }
    catch {
        // best-effort temp dir cleanup
    }
}
