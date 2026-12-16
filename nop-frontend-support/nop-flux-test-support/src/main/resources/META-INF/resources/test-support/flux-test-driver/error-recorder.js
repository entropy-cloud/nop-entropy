function stringifyArg(arg) {
    if (typeof arg === 'string')
        return arg;
    if (arg instanceof Error)
        return `${arg.name}: ${arg.message}`;
    // Circular-safe stringify: never throws on self-referencing payloads.
    const seen = new WeakSet();
    const json = JSON.stringify(arg, (_key, value) => {
        if (typeof value === 'object' && value !== null) {
            if (seen.has(value))
                return '[Circular]';
            seen.add(value);
        }
        return value;
    });
    return json ?? String(arg);
}
export function installErrorRecorder(target = window) {
    if (typeof target === 'undefined' || target.__FLUX_TEST_ERRORS_INSTALLED__) {
        return;
    }
    target.__FLUX_TEST_ERRORS_INSTALLED__ = true;
    const errors = [];
    target.__FLUX_TEST_ERRORS__ = errors;
    const originalError = target.console.error.bind(target.console);
    target.console.error = (...args) => {
        errors.push({ type: 'console.error', message: args.map(stringifyArg).join(' ') });
        originalError(...args);
    };
    target.addEventListener('error', (event) => {
        const errorEvent = event;
        errors.push({
            type: 'uncaught-error',
            message: errorEvent.message || stringifyArg(errorEvent.error),
            ...(errorEvent.error instanceof Error && errorEvent.error.stack
                ? { stack: errorEvent.error.stack }
                : {}),
        });
    });
    target.addEventListener('unhandledrejection', (event) => {
        const reason = event.reason;
        errors.push({
            type: 'unhandled-rejection',
            message: stringifyArg(reason),
            ...(reason instanceof Error && reason.stack ? { stack: reason.stack } : {}),
        });
    });
}
export function collectUnignoredErrors(errors, ignore) {
    return ignore ? errors.filter((entry) => !ignore(entry)) : [...errors];
}
