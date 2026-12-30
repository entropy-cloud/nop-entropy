import { writeFileSync } from 'node:fs';
import path from 'node:path';
import { finalizeSpecCapture } from './artifacts.js';
import { captureProbeSnapshot } from './probe.js';
import { captureSpecTrace, stopSpecRecording } from './spec-replay.js';
import { summarizeSessionForTrace, TRACE_REDACTION_NOTE, } from './trace.js';
export async function finalizeSpecDiagnostics(options) {
    const { ctx, wt9, succeeded, armed } = options;
    const { page, capture } = ctx;
    const traceFrames = await finalizeSpecCapture(capture, page, {
        screenshot: options.screenshotMode,
        video: options.video,
        failed: !succeeded,
    });
    const wt9Final = wt9 ? await wt9.finalize().catch(() => null) : null;
    if (wt9Final) {
        if (wt9Final.snapshots.length > 0) {
            capture.artifacts.domSnapshots = wt9Final.snapshots.map((s) => s.html);
            capture.artifacts.axTrees = wt9Final.snapshots.map((s) => s.ax);
        }
        const mutationFiles = wt9Final.frames.filter((f) => f.kind === 'mutation').map((f) => f.file);
        const forcedFiles = wt9Final.frames
            .filter((f) => f.kind === 'anchor-forced')
            .map((f) => f.file);
        if (mutationFiles.length > 0)
            capture.artifacts.mutationFrames = mutationFiles;
        if (forcedFiles.length > 0)
            capture.artifacts.forcedFrames = forcedFiles;
        for (const f of wt9Final.frames)
            traceFrames.frameIndex.push({ file: f.file, at: f.at, kind: f.kind });
    }
    if (!options.diagnosticsRef)
        return;
    let captureFailure;
    try {
        const sessionId = await page.evaluate('window.__NOP_DEBUGGER_API__ && window.__NOP_DEBUGGER_API__.sessionId || ""', 2_000);
        let replay;
        let traceSession;
        if (armed) {
            if (succeeded) {
                await stopSpecRecording(page);
            }
            else {
                const captured = await captureSpecTrace(page, ctx.getKernelEventCounts());
                replay = captured.view ?? undefined;
                traceSession = captured.session;
            }
        }
        const diagnostics = {};
        if (sessionId)
            diagnostics.sessionId = String(sessionId);
        // R3.4（nop-entropy plan 2723）：per-request trace 关联条目回写（sessionStorage 持久化）
        try {
            let rawEvidence = null;
            try {
                rawEvidence = await page.evaluate('JSON.stringify(sessionStorage.getItem("fluxTraceEvidence") ? JSON.parse(sessionStorage.getItem("fluxTraceEvidence")) : (window.__fluxTraceEvidence || []))', 2_000);
            }
            catch {
                rawEvidence = null;
            }
            if (typeof rawEvidence !== 'string')
                rawEvidence = '[]';
            const evidenceEntries = JSON.parse(rawEvidence);
            const businessEntries = evidenceEntries.filter((e) => e && e.interactionKind !== 'infra');
            const evidence = {
                entries: evidenceEntries,
                recordingSessionId: sessionId ? String(sessionId) : null,
                bundleRef: null,
            };
            if (evidenceEntries.length === 0)
                evidence.unavailableReason = 'no-trace-evidence-collected';
            if (!succeeded) {
                if (businessEntries.length > 0) {
                    evidence.failureRequest = businessEntries[businessEntries.length - 1];
                }
                else {
                    evidence.failureRequest = null;
                    if (!evidence.unavailableReason)
                        evidence.unavailableReason = 'no-request-correlation';
                }
            }
            diagnostics.traceEvidence = evidence;
        }
        catch (r34err) {
            diagnostics.traceEvidence = {
                entries: [],
                unavailableReason: 'collect-error: ' + (r34err instanceof Error ? r34err.message : String(r34err)),
            };
        }
        if (!succeeded) {
            try {
                const snapshot = await captureProbeSnapshot(page, ctx.collectProbeSeeds());
                if (snapshot.entries.some((entry) => {
                    if (entry.state !== 'ok' || entry.result === null || typeof entry.result !== 'object')
                        return false;
                    const inner = entry.result.result;
                    return inner !== null && typeof inner === 'object';
                })) {
                    const probeName = `${capture.base}.probe.json`;
                    writeFileSync(path.join(capture.dir, probeName), JSON.stringify({
                        ...snapshot,
                        note: 'collected runner-side at spec settle (window closed); kernel absent seeds record per-entry errors',
                    }, null, 2));
                    capture.artifacts.probe = probeName;
                }
            }
            catch {
                // best-effort forensics
            }
        }
        if (replay)
            diagnostics.replay = replay;
        if (!succeeded && options.consoleBaseUrl && options.runId) {
            diagnostics.replayUrl = `${options.consoleBaseUrl}/__flux_test__#/runs/${options.runId}`;
        }
        if (Object.keys(diagnostics).length > 0)
            options.diagnosticsRef.current = diagnostics;
        if (!succeeded && traceSession) {
            try {
                const { session } = summarizeSessionForTrace(traceSession);
                const name = `${capture.base}.session.json`;
                const payload = {
                    version: 1,
                    redaction: TRACE_REDACTION_NOTE,
                    session,
                    frames: traceFrames.frameIndex,
                    ...(traceFrames.framesTruncated ? { framesTruncated: true } : {}),
                    ...(capture.videoTruncated ? { videoTruncated: true } : {}),
                    ...(wt9Final && wt9Final.snapshots.length > 0
                        ? {
                            domSnapshots: wt9Final.snapshots,
                            ...(wt9Final.snapshotTruncated ? { domTruncated: true } : {}),
                            ...(wt9Final.snapshotSkippedOversize > 0
                                ? { domSkippedOversize: wt9Final.snapshotSkippedOversize }
                                : {}),
                            frameStrategy: options.frameStrategy ?? 'off',
                            ...(wt9Final.mutationTruncated ? { mutationTruncated: true } : {}),
                            ...(wt9Final.forcedTruncated ? { forcedTruncated: true } : {}),
                        }
                        : {}),
                };
                writeFileSync(path.join(capture.dir, name), JSON.stringify(payload, null, 2));
                capture.artifacts.session = name;
            }
            catch (err) {
                captureFailure = `trace payload write failed: ${err instanceof Error ? err.message : String(err)}`;
            }
        }
    }
    catch (err) {
        captureFailure = `diagnostics capture failed (page gone): ${err instanceof Error ? err.message : String(err)}`;
    }
    if (captureFailure) {
        options.diagnosticsRef.current = {
            ...(options.diagnosticsRef.current ?? {}),
            captureError: captureFailure,
        };
    }
}
