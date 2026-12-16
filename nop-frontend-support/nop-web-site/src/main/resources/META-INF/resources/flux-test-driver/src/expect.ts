import { escapeAttr } from './escape-attr.js';
import { nativeMonotonicNow, nativeSleep } from './native-clock.js';
import type {
  AssertCheck,
  AssertSemantic,
  DebuggerApiView,
  EventExpectation,
  ExpectApi,
  SnapshotPathExpectation,
  WhyExpectation,
  WhyReportView,
  WhySemanticView,
} from './types.js';
import { WHY_SEMANTIC_LIST_CAP } from './types.js';

type Notify = (check: AssertCheck) => void;

/** TR6: truncate a WhyReportView into the report-facing semantic summary (parts/evidence capped). */
function summarizeWhyReport(report: WhyReportView): WhySemanticView {
  const parts = report.parts
    .slice(0, WHY_SEMANTIC_LIST_CAP)
    .map((part) => ({ category: part.category, verdict: part.verdict }));
  const evidence = report.evidence
    .slice(0, WHY_SEMANTIC_LIST_CAP)
    .map((entry) => ({ type: entry.type, target: entry.target, label: entry.label }));
  const truncated =
    report.parts.length > WHY_SEMANTIC_LIST_CAP || report.evidence.length > WHY_SEMANTIC_LIST_CAP;
  return {
    verdict: report.verdict,
    confidence: report.confidence,
    parts,
    evidence,
    ...(report.screenshotTag !== undefined ? { screenshotTag: report.screenshotTag } : {}),
    ...(truncated ? { truncated: true } : {}),
  };
}

/** Build a semantic attachment, omitting the field entirely when empty (byte-compat). */
function semanticOf(semantic: AssertSemantic): AssertSemantic | undefined {
  return Object.keys(semantic).length > 0 ? semantic : undefined;
}

type InspectView =
  NonNullable<DebuggerApiView['inspectByCid']> extends (...args: never[]) => infer R
    ? NonNullable<R>
    : never;

export function createExpect(getApi: () => DebuggerApiView | undefined, notify: Notify): ExpectApi {
  const check = (result: AssertCheck, started?: number) => {
    result.channel = 'expect';
    if (started !== undefined) result.durationMs = nativeMonotonicNow() - started;
    notify(result);
    return result;
  };

  const requireInspect = (id: string | number): InspectView => {
    const api = getApi();
    if (!api) throw new Error('kernel-not-attached: no __NOP_DEBUGGER_API__');
    const inspect = typeof id === 'number' ? api.inspectByCid?.(id) : resolveBySelector(api, id);
    if (!inspect) {
      throw new Error(`kernel-not-attached: cannot resolve cid "${id}"`);
    }
    return inspect;
  };

  const cidExpectation = (id: string | number) => {
    const semantic = semanticOf({ cid: id });
    // WT4: capture the schema code frame from the same inspect pass that
    // answers the assertion; absent stays absent (unmounted / kernel degraded).
    const attachSchemaFrame = (inspect: InspectView): InspectView => {
      if (semantic && inspect.schemaFrame && semantic.schemaFrame === undefined) {
        semantic.schemaFrame = inspect.schemaFrame;
      }
      return inspect;
    };
    const checkCid = (result: AssertCheck, started?: number): AssertCheck =>
      check(semantic ? { ...result, semantic } : result, started);
    const readMeta = () => attachSchemaFrame(requireInspect(id)).metaSummary ?? {};
    const readProps = () => attachSchemaFrame(requireInspect(id)).propsSummary ?? {};
    const renderedCheck = (expected: boolean, because?: string): AssertCheck => {
      const t0 = nativeMonotonicNow();
      let inspect: InspectView;
      try {
        inspect = attachSchemaFrame(requireInspect(id));
      } catch (err) {
        return checkCid(
          { passed: false, kind: 'rendered', actual: null, expected, because: String(err) },
          t0,
        );
      }
      return checkCid(
        {
          passed: inspect.mounted === expected,
          kind: 'rendered',
          actual: inspect.mounted,
          expected,
          because:
            inspect.mounted === expected
              ? undefined
              : `${because ? `${because} — ` : ''}cid ${id} mounted=${inspect.mounted}`,
        },
        t0,
      );
    };
    return {
      async meta(expected: Record<string, unknown>) {
        const t0 = nativeMonotonicNow();
        const actual = readMeta();
        const mismatches = Object.entries(expected).filter(([key, value]) => actual[key] !== value);
        return checkCid(
          {
            passed: mismatches.length === 0,
            kind: 'meta',
            actual,
            expected,
            because:
              mismatches.length === 0
                ? undefined
                : `meta mismatch: ${mismatches.map(([k]) => k).join(',')}`,
          },
          t0,
        );
      },
      async prop(name: string, expected: unknown) {
        const t0 = nativeMonotonicNow();
        const actual = (readProps() as Record<string, unknown>)[name];
        return checkCid(
          {
            passed: actual === expected,
            kind: 'prop',
            actual,
            expected,
            because:
              actual === expected ? undefined : `prop ${name} actual=${JSON.stringify(actual)}`,
          },
          t0,
        );
      },
      rendered: async () => renderedCheck(true),
      async visible() {
        const t0 = nativeMonotonicNow();
        let actual: unknown;
        try {
          const meta = attachSchemaFrame(requireInspect(id)).metaSummary ?? {};
          actual = (meta as Record<string, unknown>).visible ?? requireInspect(id).mounted;
        } catch (err) {
          return checkCid(
            { passed: false, kind: 'visible', actual: null, expected: true, because: String(err) },
            t0,
          );
        }
        return checkCid(
          {
            passed: actual === true,
            kind: 'visible',
            actual,
            expected: true,
            because: actual === true ? undefined : `cid ${id} visible=${String(actual)}`,
          },
          t0,
        );
      },
      async hidden() {
        const t0 = nativeMonotonicNow();
        let actual: unknown;
        try {
          const inspect = attachSchemaFrame(requireInspect(id));
          const meta = (inspect.metaSummary ?? {}) as Record<string, unknown>;
          actual = meta.visible ?? inspect.mounted;
        } catch {
          actual = false;
        }
        return checkCid(
          {
            passed: actual === false,
            kind: 'visible',
            actual,
            expected: false,
            because: actual === false ? undefined : `cid ${id} visible=${String(actual)}`,
          },
          t0,
        );
      },
      not: {
        rendered: async (options?: { because?: string }) => renderedCheck(false, options?.because),
      },
    };
  };

  const whyExpectation = (id: string | number): WhyExpectation => {
    const readWhy = async (): Promise<WhyReportView> => {
      const api = getApi();
      if (!api) throw new Error('kernel-not-attached: no __NOP_DEBUGGER_API__');
      const inspect =
        typeof id === 'number' ? api.inspectByCid?.(id) : resolveBySelector(api, String(id));
      const cid = inspect?.cid ?? (typeof id === 'number' ? id : Number(id));
      const report = await api.why?.(cid);
      if (!report) throw new Error(`kernel-not-attached: why channel unavailable for cid ${id}`);
      return report;
    };
    const whyCheck = async (
      kind: AssertCheck['kind'],
      expected: string,
      because: string | undefined,
      evaluate: (report: WhyReportView) => { actual: unknown; passed: boolean; detail: string },
    ): Promise<AssertCheck> => {
      const t0 = nativeMonotonicNow();
      let actual: unknown = null;
      let passed = false;
      let note = because;
      let semantic: AssertSemantic | undefined;
      try {
        const report = await readWhy();
        semantic = semanticOf({ why: summarizeWhyReport(report) });
        const outcome = evaluate(report);
        actual = outcome.actual;
        passed = outcome.passed;
        if (!passed) note = `${note ? `${note} — ` : ''}${outcome.detail}`;
      } catch (err) {
        note = `${note ? `${note} — ` : ''}${String(err instanceof Error ? err.message : err)}`;
      }
      return check(
        { passed, kind, actual, expected, because: note, ...(semantic ? { semantic } : {}) },
        t0,
      );
    };
    return {
      async verdict(expected: string, options?: { because?: string }) {
        return whyCheck('why', expected, options?.because, (report) => ({
          actual: report.verdict,
          passed: report.verdict === expected,
          detail: `why verdict actual=${report.verdict}`,
        }));
      },
      async part(category: string, expectedVerdict: string, options?: { because?: string }) {
        return whyCheck('why-part', expectedVerdict, options?.because, (report) => {
          const part = report.parts.find((entry) => entry.category === category);
          const verdict = part?.verdict ?? null;
          return {
            actual: verdict,
            passed: verdict === expectedVerdict,
            detail: `why part ${category} actual=${String(verdict ?? 'absent')}`,
          };
        });
      },
      async evidenceType(type: string, options?: { because?: string }) {
        return whyCheck('why-evidence', type, options?.because, (report) => {
          const types = report.evidence.map((entry) => entry.type);
          return {
            actual: types,
            passed: types.includes(type),
            detail: `why evidence types=${JSON.stringify(types)}`,
          };
        });
      },
    };
  };

  return {
    cid: cidExpectation,
    why: whyExpectation,
    async meta(id: string | number, expected: Record<string, unknown>) {
      return cidExpectation(id).meta(expected);
    },
    async prop(id: string | number, name: string, expected: unknown) {
      return cidExpectation(id).prop(name, expected);
    },
    scope(path) {
      const semantic = semanticOf({ scopePath: path });
      return {
        async toEqual(
          expected: unknown,
          options?: { timeoutMs?: number; intervalMs?: number; stableGate?: boolean },
        ) {
          const t0 = nativeMonotonicNow();
          const api = getApi();
          if (api?.waitForScopePath) {
            // Live V2 face: the ForestSnapshot collector owns scope data; the
            // panel snapshot (getSnapshot()) carries none. [scopeId] head +
            // dotted tail map onto the kernel scopeId/path predicate.
            const [head, ...rest] = path.split('.');
            const result = await api.waitForScopePath(
              { scopeId: head, path: rest.join('.'), op: 'eq', value: expected },
              {
                timeoutMs: options?.timeoutMs ?? 5_000,
                intervalMs: options?.intervalMs ?? 100,
              },
            );
            const actual = readLatestScopePath(api, head, rest);
            return check(
              {
                passed: result.ok,
                kind: 'scope',
                actual,
                expected,
                because: result.ok
                  ? undefined
                  : result.lastError
                    ? `scope path ${path}: ${result.lastError}`
                    : `scope path not found or mismatch: ${path}`,
                ...(semantic ? { semantic } : {}),
              },
              t0,
            );
          }
          const settled = await poll(
            async () => {
              try {
                return readScopePath(api, path);
              } catch {
                return sentinelMissing;
              }
            },
            options?.timeoutMs ?? 5_000,
            options?.intervalMs ?? 100,
          );
          const actual = settled === sentinelMissing ? undefined : settled;
          return check(
            {
              passed: settled !== sentinelMissing && deepEqual(actual, expected),
              kind: 'scope',
              actual,
              expected,
              because: settled === sentinelMissing ? `scope path not found: ${path}` : undefined,
              ...(semantic ? { semantic } : {}),
            },
            t0,
          );
        },
      };
    },
    event(name): EventExpectation {
      return {
        async ended(options) {
          const t0 = nativeMonotonicNow();
          const api = getApi();
          const events = api?.queryEvents?.({ kind: name, limit: 50 }) ?? [];
          const wanted = options?.status;
          const match = events.find((event) => (wanted ? event.status === wanted : true));
          return check(
            {
              passed: Boolean(match),
              kind: 'event',
              actual: match ?? null,
              expected: wanted ?? name,
              because: match
                ? undefined
                : `no ${name} event${wanted ? ` with status ${wanted}` : ''}`,
            },
            t0,
          );
        },
      };
    },
    snapshotPath(path): SnapshotPathExpectation {
      return {
        async writtenAtStep(step) {
          const t0 = nativeMonotonicNow();
          const api = getApi();
          const snapshot = api?.getSnapshotAt?.(step) as
            | { scopes?: Record<string, Record<string, unknown>> }
            | undefined;
          const found = findInSnapshot(snapshot, path);
          return check(
            {
              passed: found.present,
              kind: 'snapshot-path',
              actual: found.value,
              expected: `present at epoch ${step}`,
              because: found.present ? undefined : `path ${path} not present at epoch ${step}`,
            },
            t0,
          );
        },
      };
    },
  };
}

const sentinelMissing = Symbol('scope-path-missing');

function readLatestScopePath(
  api: DebuggerApiView | undefined,
  scopeId: string,
  segments: string[],
): unknown {
  const latest = api?.getLatestSnapshotScopes?.();
  let current: unknown = latest?.[scopeId];
  for (const segment of segments) {
    if (current && typeof current === 'object' && segment in (current as Record<string, unknown>)) {
      current = (current as Record<string, unknown>)[segment];
    } else {
      return current;
    }
  }
  return current;
}

function readScopePath(api: DebuggerApiView | undefined, path: string): unknown {
  if (!api) throw new Error('kernel-not-attached');
  const snapshot = api.getSnapshot() as
    | { scopes?: Record<string, Record<string, unknown>> }
    | undefined;
  const [head, ...rest] = path.split('.');
  const scope = snapshot?.scopes?.[head];
  let current: unknown = scope;
  for (const segment of rest) {
    if (current && typeof current === 'object' && segment in (current as Record<string, unknown>)) {
      current = (current as Record<string, unknown>)[segment];
    } else {
      throw new Error(`scope path not found: ${path}`);
    }
  }
  if (current === undefined) throw new Error(`scope path not found: ${path}`);
  return current;
}

async function poll<T>(read: () => T, timeoutMs: number, intervalMs: number): Promise<T> {
  const deadline = nativeMonotonicNow() + timeoutMs;
  let value = read();
  while (nativeMonotonicNow() < deadline) {
    await nativeSleep(intervalMs);
    value = read();
    if (value !== sentinelMissing) return value;
  }
  return value;
}

function findInSnapshot(snapshot: unknown, path: string): { present: boolean; value: unknown } {
  const segments = path.split('.');
  const walk = (root: unknown, keys: string[]): { present: boolean; value: unknown } => {
    let current: unknown = root;
    for (const segment of keys) {
      if (
        current &&
        typeof current === 'object' &&
        segment in (current as Record<string, unknown>)
      ) {
        current = (current as Record<string, unknown>)[segment];
      } else {
        return { present: false, value: undefined };
      }
    }
    return { present: current !== undefined, value: current };
  };
  const scoped =
    snapshot && typeof snapshot === 'object'
      ? (snapshot as { scopes?: Record<string, unknown> }).scopes
      : undefined;
  const direct = walk(snapshot, segments);
  if (direct.present) return direct;
  if (scoped && scoped[segments[0]!] !== undefined) {
    return walk(scoped[segments[0]!], segments.slice(1));
  }
  return direct;
}

function resolveBySelector(api: DebuggerApiView, id: string): InspectView | undefined {
  const numeric = Number(id);
  if (!Number.isNaN(numeric) && /^\d+$/.test(id)) {
    return api.inspectByCid?.(numeric);
  }
  const element =
    document.querySelector(`[data-cid="${escapeAttr(id)}"]`) ??
    document.querySelector(`[data-testid="${escapeAttr(id)}"]`);
  return element ? api.inspectByElement?.(element) : undefined;
}

function deepEqual(a: unknown, b: unknown): boolean {
  return JSON.stringify(a) === JSON.stringify(b);
}
