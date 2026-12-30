import type { AssertCheck, AssertResultPayload, DebuggerApiView, FtGlobal, FtKernelTestPolicy } from './types.js';
import { getRealInput as getBridge } from './real-input.js';
import { buildFtGlobal, readKernelTestPolicy } from './ft.js';
import { installErrorRecorder } from './error-recorder.js';
import {
  nativeClearTimeout,
  nativeDateNow,
  nativeMonotonicNow,
  nativeSetInterval,
  nativeSetTimeout,
  nativeSleep,
} from './native-clock.js';

declare global {
  interface Window {
    __NOP_DEBUGGER_API__?: DebuggerApiView;
    __FLUX_FT__?: FtGlobal;
    __FLUX_TEST_GATEWAY_PORT__?: number;
    __FLUX_TEST_TARGET_ID__?: string;
    __FLUX_TEST_GATEWAY_TOKEN__?: string;
    __FLUX_TEST_EXPORT_SCREENSHOTS__?: boolean;
  }
}

export interface KernelAttachResult {
  attached: boolean;
  controllerId?: string;
  sessionId?: string;
  gatewayConnected: boolean;
  /** Kernel test mode policy read from `window.__FLUX_TEST_KERNEL_POLICY__` at install time. */
  testModePolicy?: FtKernelTestPolicy;
}

export type { RealInputFn } from './real-input.js';

let gatewaySocket: WebSocket | null = null;
let logTimer: ReturnType<typeof setInterval> | null = null;

const LOG_EMIT_MAX_PER_TICK = 20;

/**
 * WT1 semantic-step passthrough: the kernel NopDebugEvent carries no cid, so the
 * transmissible semantic-step field set is nodeId/actionType/rendererType/path
 * (all optional; legacy kernel events without them stay byte-compatible).
 */
export interface KernelEventView {
  seq: number;
  kind: string;
  summary: string;
  parentId?: number;
  durationMs?: number;
  nodeId?: string;
  actionType?: string;
  rendererType?: string;
  path?: string;
  /** WT11 action forensics: kernel event detail line (action input side / error detail), capped. */
  detail?: string;
  /** WT11 action forensics: redacted exportedData serialized to capped JSON text (result/throw side). */
  result?: string;
  resultTruncated?: boolean;
}

/** WT11 caps: forensic text rides the 1s log.tick — keep per-entry payloads small. */
const DETAIL_CAP = 2_000;
const RESULT_CAP = 4_000;

function capDetail(detail: unknown): { detail: string } | Record<string, never> {
  if (typeof detail !== 'string' || detail.length === 0) return {};
  return { detail: detail.slice(0, DETAIL_CAP) };
}

function serializeExported(exported: unknown): { result?: string; resultTruncated?: boolean } {
  if (exported === undefined || exported === null) return {};
  let text: string;
  try {
    text = JSON.stringify(exported) ?? String(exported);
  } catch {
    return { result: String(exported).slice(0, RESULT_CAP), resultTruncated: false };
  }
  if (text.length <= RESULT_CAP) return { result: text };
  return { result: text.slice(0, RESULT_CAP), resultTruncated: true };
}

/** Pure rate limiter: at most 20 newest events per tick; excess counted as dropped. */
export function collectLogBatch(
  events: KernelEventView[],
  lastSeq: number,
  max = LOG_EMIT_MAX_PER_TICK,
): { entries: KernelEventView[]; dropped: number; nextSeq: number } {
  const fresh = events.filter((event) => event.seq > lastSeq);
  if (fresh.length === 0) {
    return { entries: [], dropped: 0, nextSeq: lastSeq };
  }
  const nextSeq = Math.max(...events.map((event) => event.seq));
  if (fresh.length > max) {
    return { entries: fresh.slice(fresh.length - max), dropped: fresh.length - max, nextSeq };
  }
  return { entries: fresh, dropped: 0, nextSeq };
}

/** 1s tick: ship at most 20 new kernel events per tick; excess counted as dropped. */
function startLogEmit(api: () => DebuggerApiView | undefined): void {
  if (logTimer) return;
  let lastSeq = 0;
  // Login-gated pages mount the kernel after the installFt snapshot, so the
  // one-shot attach frame reports attached:false. Re-emit the live state once
  // the API appears; the runner merges attach frames last-wins (spec-context).
  let lateAttachReported = false;
  logTimer = nativeSetInterval(() => {
    if (!gatewaySocket || gatewaySocket.readyState !== WebSocket.OPEN) return;
    if (!lateAttachReported && api()) {
      lateAttachReported = true;
      try {
        gatewaySocket.send(
          JSON.stringify({
            event: 'test.result',
            payload: { phase: 'attach', attached: true, gatewayConnected: true },
          }),
        );
      } catch {
        // reporting is best-effort; never fail the spec over it
      }
    }
    try {
      const raw = api()?.queryEvents?.() as
        | Array<{
            id: number;
            kind: string;
            summary: string;
            parentEventId?: number;
            durationMs?: number;
            nodeId?: string;
            actionType?: string;
            rendererType?: string;
            path?: string;
            detail?: unknown;
            exportedData?: unknown;
          }>
        | undefined;
      if (!raw || raw.length === 0) return;
      // parentEventId passthrough keeps the command-log tree reconstructable
      // after persistence (TR1); orphans surface at root level like log-tree.ts.
      // WT11: detail/exportedData passthrough carries the action dispatch
      // req/resp forensics; exportData is already redacted in-page (redactData).
      const events: KernelEventView[] = raw.map((event) => ({
        seq: event.id,
        kind: String(event.kind),
        summary: String(event.summary),
        ...(event.parentEventId !== undefined ? { parentId: event.parentEventId } : {}),
        ...(event.durationMs !== undefined ? { durationMs: event.durationMs } : {}),
        ...(event.nodeId !== undefined ? { nodeId: event.nodeId } : {}),
        ...(event.actionType !== undefined ? { actionType: event.actionType } : {}),
        ...(event.rendererType !== undefined ? { rendererType: event.rendererType } : {}),
        ...(event.path !== undefined ? { path: event.path } : {}),
        ...capDetail(event.detail),
        ...serializeExported(event.exportedData),
      }));
      const batch = collectLogBatch(events, lastSeq);
      if (batch.entries.length === 0) return;
      lastSeq = batch.nextSeq;
      gatewaySocket.send(
        JSON.stringify({
          event: 'log.emit',
          payload: { entries: batch.entries, dropped: batch.dropped },
        }),
      );
    } catch {
      // log streaming must never take the spec run down
    }
  }, 1_000);
}

/**
 * P1-MA2.1R2-01: the gateway handshake requires a per-gateway credential; the
 * runner injects it via CDP evaluate and it rides the handshake query string.
 * The targetId claim in the URL must match the session.attach payload sent on
 * open (the gateway closes mismatched bindings).
 */
export function buildGatewayUrl(port: number, targetId: string, token?: string): string {
  const params = new URLSearchParams({ targetId });
  if (token) params.set('token', token);
  return `ws://127.0.0.1:${port}/gateway?${params.toString()}`;
}

function connectGateway(
  port: number,
  targetId: string,
  controllerId: string,
  attached: boolean,
  token?: string,
): boolean {
  try {
    gatewaySocket = new WebSocket(buildGatewayUrl(port, targetId, token));
    gatewaySocket.addEventListener('open', () => {
      gatewaySocket?.send(
        JSON.stringify({ event: 'session.attach', payload: { targetId, controllerId } }),
      );
      // WT1 attach-status report: the runner records attached/gatewayConnected
      // verbatim so the report can annotate degraded specs instead of showing a
      // silently empty command tree.
      gatewaySocket?.send(
        JSON.stringify({
          event: 'test.result',
          payload: { phase: 'attach', attached, gatewayConnected: true },
        }),
      );
    });
    return true;
  } catch {
    gatewaySocket = null;
    return false;
  }
}

/** Notify the test gateway (if connected) about a finished assertion. */
export function notifyAssert(result: unknown): void {
  notifyEvent('assert.result', result);
}

/** Send a gateway page event (no-op when the socket is closed or absent). */
export function notifyEvent(event: string, payload: unknown): void {
  if (gatewaySocket && gatewaySocket.readyState === WebSocket.OPEN) {
    gatewaySocket.send(JSON.stringify({ event, payload }));
  }
}

let mutationArmed = false;
let mutationTimer: ReturnType<typeof setTimeout> | null = null;

/**
 * WT9 c-tier wire: arm a MutationObserver that debounce-notifies the runner
 * (`dom.mutated`, 150ms) so the runner can correlate the mutation against
 * screencast frames and supplement a frame only when the compositor stayed
 * silent. Arming is opt-in — the runner sets `__FLUX_TEST_CAPTURE_MUTATIONS__`
 * before installFt runs (frameStrategy !== 'off').
 */
export function armMutationNotify(): void {
  if (mutationArmed || typeof document === 'undefined') return;
  mutationArmed = true;
  const observer = new MutationObserver(() => {
    if (mutationTimer) return;
    mutationTimer = nativeSetTimeout(() => {
      mutationTimer = null;
      notifyEvent('dom.mutated', { at: nativeDateNow() });
    }, 150);
  });
  observer.observe(document.documentElement, {
    subtree: true,
    childList: true,
    attributes: true,
    characterData: true,
  });
}

/** TR1 wire contract: kind→assertion, because→message, values String()-summarized. */
export function toAssertResultPayload(check: AssertCheck): AssertResultPayload {
  const payload: AssertResultPayload = {
    channel: check.channel ?? 'expect',
    assertion: check.kind,
    passed: check.passed,
  };
  if (check.expected !== undefined) payload.expected = summarize(check.expected);
  if (check.actual !== undefined) payload.actual = summarize(check.actual);
  if (check.durationMs !== undefined) payload.durationMs = check.durationMs;
  if (check.because !== undefined) payload.message = check.because;
  // TR6: structured semantic evidence crosses the channel verbatim (no String summary)
  if (check.semantic !== undefined) payload.semantic = check.semantic;
  return payload;
}

function summarize(value: unknown): string {
  if (typeof value === 'string') return value;
  try {
    return JSON.stringify(value) ?? String(value);
  } catch {
    return String(value);
  }
}

/**
 * Install the in-page `ft` global, binding to the page's existing
 * `__NOP_DEBUGGER_API__` kernel (playground dev pages expose it via
 * `exposeAutomationApi`). Optionally connects the local test gateway.
 */
export function installFt(
  options: { gateway?: boolean; waitForKernelMs?: number } = {},
): Promise<KernelAttachResult> {
  if (typeof window === 'undefined') {
    return Promise.reject(new Error('installFt must run in a browser page'));
  }
  const getApi = (): DebuggerApiView | undefined => window.__NOP_DEBUGGER_API__;
  const deadline = nativeMonotonicNow() + (options.waitForKernelMs ?? 0);

  const install = (): KernelAttachResult => {
    // Kernel test mode (plan kernel-deterministic-test-mode Phase 1): read the
    // launcher-global policy the runner set through the init-script channel.
    // Arming itself happens runner-side (buildKernelTestModeSource) so the
    // mode-off path installs nothing; installFt only surfaces the policy.
    const testModePolicy = readKernelTestPolicy(window as unknown as Parameters<typeof readKernelTestPolicy>[0]);
    // Default error gate: record console.error / uncaught errors / unhandled
    // rejections from here on; the spec runner asserts them at spec end unless
    // the spec exports an ignoreConsoleErrors callback.
    installErrorRecorder();
    const api = getApi();
    // TR1 two-hop wiring: unconditional install — notifyAssert no-ops on a
    // closed socket, so no condition branch is needed. notifyAssertSafe in
    // ft.ts closes the second hop through this hook.
    (globalThis as { __fluxTestNotifyAssert?: (r: AssertCheck) => void }).__fluxTestNotifyAssert = (
      check,
    ) => notifyAssert(toAssertResultPayload(check));
    (globalThis as { __fluxTestNotifyTestEvent?: (p: unknown) => void }).__fluxTestNotifyTestEvent =
      (payload) => notifyEvent('test.result', payload);
    window.__FLUX_FT__ = buildFtGlobal(getApi);
    return {
      attached: Boolean(api),
      controllerId: api?.controllerId,
      sessionId: api?.sessionId,
      gatewayConnected: false,
      testModePolicy,
    };
  };

  const waitForKernel = async (): Promise<KernelAttachResult> => {
    while (!getApi() && nativeMonotonicNow() < deadline) {
      await nativeSleep(100);
    }
    const result = install();
    if (options.gateway && window.__FLUX_TEST_GATEWAY_PORT__) {
      const targetId = window.__FLUX_TEST_TARGET_ID__ ?? 'unknown';
      result.gatewayConnected = connectGateway(
        window.__FLUX_TEST_GATEWAY_PORT__,
        targetId,
        result.controllerId ?? 'no-kernel',
        result.attached,
        window.__FLUX_TEST_GATEWAY_TOKEN__,
      );
      if (result.gatewayConnected) {
        startLogEmit(getApi);
        // WT9: opt-in DOM mutation notify (frameStrategy !== 'off')
        if (
          (window as unknown as { __FLUX_TEST_CAPTURE_MUTATIONS__?: boolean })
            .__FLUX_TEST_CAPTURE_MUTATIONS__
        )
          armMutationNotify();
        // real-input bridge: Locator/keyboard/mouse prefer CDP trust events when
        // the gateway can relay them (CSS :hover and OS-level keys are
        // unreachable synthetically)
        let nextId = 1;
        (
          window as unknown as { __fluxTestRealInput?: ReturnType<typeof getBridge> }
        ).__fluxTestRealInput = async (method, params) => {
          const socket = gatewaySocket;
          if (!socket) throw new Error('gateway not open');
          // installFt may return while the WS handshake is still CONNECTING
          // (spec's first real-input call can race it) — wait for open.
          if (socket.readyState !== WebSocket.OPEN) {
            await new Promise<void>((resolve, reject) => {
              const timer = nativeSetTimeout(
                () => reject(new Error('gateway open timeout')),
                5_000,
              );
              socket.addEventListener(
                'open',
                () => {
                  nativeClearTimeout(timer);
                  resolve();
                },
                { once: true },
              );
              socket.addEventListener(
                'close',
                () => {
                  nativeClearTimeout(timer);
                  reject(new Error('gateway closed during connect'));
                },
                { once: true },
              );
            });
          }
          const id = nextId++;
          socket.send(JSON.stringify({ id, method, params }));
          return await new Promise<Record<string, unknown>>((resolve, reject) => {
            // bridge.* (initScript/permissions/download capture) can hold the
            // runner-side handler open well past the 5s input budget.
            const timer = nativeSetTimeout(
              () => reject(new Error('real-input timeout')),
              method.startsWith('bridge.') ? 30_000 : 5_000,
            );
            const onMessage = (event: MessageEvent) => {
              const msg = JSON.parse(String(event.data)) as {
                id?: number;
                error?: { message: string };
                result?: Record<string, unknown>;
              };
              if (msg.id !== id) return;
              nativeClearTimeout(timer);
              socket.removeEventListener('message', onMessage);
              if (msg.error) reject(new Error(msg.error.message));
              else resolve(msg.result ?? {});
            };
            socket.addEventListener('message', onMessage);
          });
        };
      }
    }
    return result;
  };
  return waitForKernel();
}

export function getFt(): FtGlobal {
  if (typeof window === 'undefined' || !window.__FLUX_FT__) {
    throw new Error('kernel-not-attached: installFt() must run before using ft');
  }
  return window.__FLUX_FT__;
}
