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
export declare function installErrorRecorder(target?: Window & typeof globalThis): void;
export declare function collectUnignoredErrors(errors: readonly RecordedBrowserError[], ignore?: ((entry: RecordedBrowserError) => boolean) | null): RecordedBrowserError[];
//# sourceMappingURL=error-recorder.d.ts.map