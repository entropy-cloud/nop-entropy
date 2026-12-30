/**
 * Default browser-error recording for flux-test specs.
 *
 * The spec runner asserts at the end of every spec that no console error (or
 * uncaught error / unhandled rejection) happened, unless the spec explicitly
 * opts out with an exported callback:
 *
 *   export const ignoreConsoleErrors = (entry) => /known noise/.test(entry.message);
 *
 * Recording starts when ft is installed (before the spec runs), so errors from
 * the spec's own navigation and interactions are covered; errors from the very
 * first document load before ft installation are not.
 */
export interface RecordedBrowserError {
  type: 'console.error' | 'uncaught-error' | 'unhandled-rejection';
  message: string;
  stack?: string;
}

declare global {
  interface Window {
    __FLUX_TEST_ERRORS__?: RecordedBrowserError[];
    __FLUX_TEST_ERRORS_INSTALLED__?: boolean;
    __FLUX_SPEC_IGNORE_ERRORS__?: ((entry: RecordedBrowserError) => boolean) | null;
  }
}

function stringifyArg(arg: unknown): string {
  if (typeof arg === 'string') return arg;
  if (arg instanceof Error) return `${arg.name}: ${arg.message}`;
  // Circular-safe stringify: never throws on self-referencing payloads.
  const seen = new WeakSet<object>();
  const json = JSON.stringify(arg, (_key, value: unknown) => {
    if (typeof value === 'object' && value !== null) {
      if (seen.has(value)) return '[Circular]';
      seen.add(value);
    }
    return value;
  });
  return json ?? String(arg);
}

export function installErrorRecorder(target: Window & typeof globalThis = window): void {
  if (typeof target === 'undefined' || target.__FLUX_TEST_ERRORS_INSTALLED__) {
    return;
  }
  target.__FLUX_TEST_ERRORS_INSTALLED__ = true;
  const errors: RecordedBrowserError[] = [];
  target.__FLUX_TEST_ERRORS__ = errors;

  const originalError = target.console.error.bind(target.console);
  target.console.error = (...args: unknown[]) => {
    errors.push({ type: 'console.error', message: args.map(stringifyArg).join(' ') });
    originalError(...args);
  };

  target.addEventListener('error', (event) => {
    const errorEvent = event as ErrorEvent;
    errors.push({
      type: 'uncaught-error',
      message: errorEvent.message || stringifyArg(errorEvent.error),
      ...(errorEvent.error instanceof Error && errorEvent.error.stack
        ? { stack: errorEvent.error.stack }
        : {}),
    });
  });

  target.addEventListener('unhandledrejection', (event) => {
    const reason = (event as PromiseRejectionEvent).reason;
    errors.push({
      type: 'unhandled-rejection',
      message: stringifyArg(reason),
      ...(reason instanceof Error && reason.stack ? { stack: reason.stack } : {}),
    });
  });
}

export function collectUnignoredErrors(
  errors: readonly RecordedBrowserError[],
  ignore?: ((entry: RecordedBrowserError) => boolean) | null,
): RecordedBrowserError[] {
  return ignore ? errors.filter((entry) => !ignore(entry)) : [...errors];
}
