import type { FtGlobal } from '@nop-chaos/flux-test-driver';
// Direct dist import: the package root pulls React/panel chrome into the spec
// bundle; request-correlation.js is the self-contained module under test.
import { installRequestCorrelation } from '../../../packages/nop-debugger/dist/request-correlation.js';
import type { CorrelationErrorRecord } from '../../../packages/nop-debugger/dist/request-correlation.d.ts';

/**
 * R1.2 (nop-entropy roadmap, plan 2713) — browser-level request/error correlation.
 *
 * flux-test specs execute in the real Chrome page, so the spec body drives the real
 * `installRequestCorrelation` module directly (no white-box global seam needed):
 * install after navigation, trigger three real failures (JS exception, static-host 404
 * API failure, dead-port network failure), and assert each record's correlation keys.
 * A healthy call through the wrapped fetch proves the wrap does not break the page
 * (anti-hollow), and headers are browser-generated per the R0.3 contract.
 */

const NOP_ID_RE = /^[0-9a-f-]{36}$/;

// The js-exception probe dispatches a deliberate window error; the runner's
// end-of-spec browser-error gate would otherwise flag it. Scope the ignore to
// exactly this probe message.
export const ignoreConsoleErrors = (entry: { type: string; message: string }): boolean =>
  entry.type === 'uncaught-error' && entry.message === 'e2e js exception';

const TRACE_ID_RE = /^[0-9a-f]{32}$/;

function findErrorRecord(records: unknown[], errorType: string): CorrelationErrorRecord {
  const hit = records.find((candidate) => {
    const record = candidate as CorrelationErrorRecord;
    return record && typeof record === 'object' && record.errorType === errorType;
  }) as CorrelationErrorRecord | undefined;
  if (!hit) {
    throw new Error(`no ${errorType} record; records=${JSON.stringify(records).slice(0, 800)}`);
  }
  return hit;
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

export default async function requestErrorCorrelation(ft: FtGlobal): Promise<{ cases: number }> {
  await ft.goto('/#/');
  await ft.waitFor({ type: 'stability' }, { timeoutMs: 20_000 });

  // Install the real module in-page (spec code executes in the page bundle).
  const handle = installRequestCorrelation({ buildVersion: 'r13-e2e' });
  handle.clearRecords();

  // Healthy call through the wrapped fetch: must still reach the static host.
  const healthyResponse = await fetch('/nonexistent-on-static-host').catch(() => null);
  const healthyStatus = healthyResponse ? healthyResponse.status : 0;
  if (healthyStatus === 0) throw new Error('healthy call through wrapped fetch failed outright');

  // 1. JS exception
  try {
    throw new Error('e2e js exception');
  } catch (error) {
    window.dispatchEvent(new ErrorEvent('error', { message: (error as Error).message, error: error as Error }));
  }

  // 2. API failure: host answers 404 (>= 400). Dev/static servers SPA-fallback
  // extension-less GETs to 200 HTML, so send Accept: application/json (JSON
  // negotiation misses the fallback and returns 404) — same on vite dev and preview.
  const apiResponse = await fetch('/nonexistent-for-r13-api-failure', {
    headers: { Accept: 'application/json' },
  }).catch(() => null);
  const apiStatus = apiResponse ? apiResponse.status : 0;
  if (apiStatus < 400) throw new Error(`expected >=400 api failure, got ${apiStatus}`);

  // 3. Network failure: dead port, fetch rejects (no trace can exist)
  let networkFailed = false;
  try {
    await fetch('http://127.0.0.1:1/dead');
  } catch {
    networkFailed = true;
  }
  if (!networkFailed) throw new Error('dead-port fetch did not reject');

  await sleep(50); // let error-event records flush

  const records = handle.getRecords();

  const jsRecord = findErrorRecord(records, 'js-exception');
  if (jsRecord.message !== 'e2e js exception') throw new Error(`js record message=${jsRecord.message}`);
  if (jsRecord.requestId !== undefined || jsRecord.traceId !== undefined) {
    throw new Error('js-exception record must not carry request keys');
  }
  if (!jsRecord.route.includes('/')) throw new Error(`js record route=${jsRecord.route}`);
  if (jsRecord.buildVersion !== 'r13-e2e') throw new Error(`js record buildVersion=${jsRecord.buildVersion}`);

  const apiRecord = records.find((candidate) => {
    const record = candidate as CorrelationErrorRecord;
    return record && typeof record === 'object' && record.errorType === 'api-failure'
      && typeof record.message === 'string' && record.message.includes('/nonexistent-for-r13-api-failure');
  }) as CorrelationErrorRecord | undefined;
  if (!apiRecord) throw new Error('no api-failure record for the 404 probe path');
  if (!NOP_ID_RE.test(apiRecord.requestId ?? '')) throw new Error(`api record requestId=${apiRecord.requestId}`);
  if (!TRACE_ID_RE.test(apiRecord.traceId ?? '')) throw new Error(`api record traceId=${apiRecord.traceId}`);
  if (!apiRecord.message.includes('/nonexistent-for-r13-api-failure')) {
    throw new Error(`api record message=${apiRecord.message}`);
  }

  const networkRecord = findErrorRecord(records, 'network-failure');
  if (!NOP_ID_RE.test(networkRecord.requestId ?? '')) throw new Error(`network record requestId=${networkRecord.requestId}`);
  if (!TRACE_ID_RE.test(networkRecord.traceId ?? '')) throw new Error(`network record traceId=${networkRecord.traceId}`);
  if (networkRecord.timestamp <= 0) throw new Error('network record missing timestamp');

  // Request records: one per outgoing fetch with its own generated ids
  const requestRecords = records.filter(
    (record) => (record as { requestId?: string }).requestId !== undefined
      && (record as { errorType?: string }).errorType === undefined,
  );
  if (requestRecords.length < 3) {
    throw new Error(`expected >=3 request records, got ${requestRecords.length}`);
  }

  return { cases: 6 };
}
