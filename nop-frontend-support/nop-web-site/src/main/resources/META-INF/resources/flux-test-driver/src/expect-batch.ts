import type {
  BatchAssertionKind,
  BatchAssertionResult,
  BatchAssertionSpec,
  Locator,
  WebExpectNotify,
} from './types.js';
import { createWebExpect } from './expect-web.js';
import { nativeMonotonicNow } from './native-clock.js';

const ALLOWED_BATCH_KINDS: ReadonlySet<string> = new Set<BatchAssertionKind>([
  'toBeVisible',
  'toBeHidden',
  'toContainText',
  'toHaveText',
  'toHaveAttribute',
  'toHaveValue',
  'toHaveCount',
  'toBeEnabled',
  'toBeDisabled',
]);

interface ExpectBatchOptions {
  mode?: 'all' | 'failFast';
  throwOnFailure?: boolean;
}

export function createExpectBatch(
  resolveLocator: (selector: string) => Locator,
  notify: WebExpectNotify,
): (specs: BatchAssertionSpec[], options?: ExpectBatchOptions) => Promise<BatchAssertionResult[]> {
  return async (specs, options) => {
    for (const spec of specs) {
      if (!ALLOWED_BATCH_KINDS.has(spec.kind)) {
        throw new Error(
          `expectBatch: unsupported assertion kind "${String(spec.kind)}" (only the 9 read-only web assertions are allowed)`,
        );
      }
    }

    const mode = options?.mode ?? 'all';
    const throwOnFailure = options?.throwOnFailure ?? false;
    const results: BatchAssertionResult[] = [];
    let aborted = false;

    for (let i = 0; i < specs.length; i++) {
      const spec = specs[i]!;
      if (aborted) {
        results.push({
          index: i,
          selector: spec.selector,
          kind: spec.kind,
          ...(spec.not ? { not: true } : {}),
          passed: false,
          skipped: true,
          actual: undefined,
          ...(spec.expected !== undefined ? { expected: spec.expected } : {}),
          durationMs: 0,
        });
        continue;
      }

      let captured: Parameters<WebExpectNotify>[0] | undefined;
      const teeNotify: WebExpectNotify = (entry) => {
        captured = entry;
        notify(entry);
      };
      const expectWeb = createWebExpect(teeNotify);
      const locator = resolveLocator(spec.selector);
      const base = expectWeb(locator);
      const target = spec.not ? base.not : base;
      const assertOpts = spec.timeoutMs !== undefined ? { timeoutMs: spec.timeoutMs } : undefined;
      const started = nativeMonotonicNow();

      try {
        await invokeBatchAssertion(target, spec, assertOpts);
        results.push({
          index: i,
          selector: spec.selector,
          kind: spec.kind,
          ...(spec.not ? { not: true } : {}),
          passed: true,
          actual: captured?.actual,
          ...(captured?.expected !== undefined ? { expected: captured.expected } : {}),
          durationMs: captured?.durationMs ?? nativeMonotonicNow() - started,
        });
      } catch (err) {
        const message = err instanceof Error ? err.message : String(err);
        results.push({
          index: i,
          selector: spec.selector,
          kind: spec.kind,
          ...(spec.not ? { not: true } : {}),
          passed: false,
          actual: captured?.actual,
          ...(captured?.expected !== undefined ? { expected: captured.expected } : {}),
          durationMs: captured?.durationMs ?? nativeMonotonicNow() - started,
          message,
        });
        if (mode === 'failFast') {
          aborted = true;
        }
      }
    }

    if (throwOnFailure) {
      const failures = results.filter((entry) => !entry.passed && !entry.skipped);
      if (failures.length > 0) {
        const summary = failures
          .map(
            (f) =>
              `[#${f.index} ${f.selector} ${f.not ? 'not ' : ''}${f.kind}] ${f.message ?? 'failed'}`,
          )
          .join('; ');
        throw new Error(`expectBatch failed (${failures.length}/${results.length}): ${summary}`);
      }
    }

    return results;
  };
}

async function invokeBatchAssertion(
  target: Omit<ReturnType<ReturnType<typeof createWebExpect>>, 'not'>,
  spec: BatchAssertionSpec,
  opts: { timeoutMs?: number } | undefined,
): Promise<void> {
  switch (spec.kind) {
    case 'toBeVisible':
      await target.toBeVisible(opts);
      return;
    case 'toBeHidden':
      await target.toBeHidden(opts);
      return;
    case 'toContainText':
      await target.toContainText(String(spec.expected ?? ''), opts);
      return;
    case 'toHaveText':
      await target.toHaveText(String(spec.expected ?? ''), opts);
      return;
    case 'toHaveAttribute':
      await target.toHaveAttribute(
        spec.attribute ?? '',
        spec.expected === undefined ? undefined : String(spec.expected),
        opts,
      );
      return;
    case 'toHaveValue':
      await target.toHaveValue(String(spec.expected ?? ''), opts);
      return;
    case 'toHaveCount':
      await target.toHaveCount(Number(spec.expected), opts);
      return;
    case 'toBeEnabled':
      await target.toBeEnabled(opts);
      return;
    case 'toBeDisabled':
      await target.toBeDisabled(opts);
      return;
  }
}
