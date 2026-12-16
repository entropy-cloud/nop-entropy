import { getLocatorProbe } from './locator.js';
import { nativeMonotonicNow, nativeSleep, nextPollIntervalMs } from './native-clock.js';
export const WEB_ASSERT_DEFAULT_TIMEOUT_MS = 5_000;
function buildTextProbe(probeApi, locator, match) {
    if (probeApi) {
        return () => {
            const res = probeApi.readText();
            if (!res.found)
                return { found: false, pass: false, actual: null };
            const text = res.value ?? '';
            return { found: true, pass: match(text), actual: text };
        };
    }
    return async () => {
        try {
            const text = await locator.text({ timeoutMs: 0 });
            return { found: true, pass: match(text), actual: text };
        }
        catch {
            return { found: false, pass: false, actual: null };
        }
    };
}
function buildEnabledProbe(probeApi, locator, expectDisabled) {
    if (probeApi) {
        return () => {
            const res = probeApi.readEnabled();
            if (!res.found)
                return { found: false, pass: false, actual: null };
            const enabled = Boolean(res.value);
            return { found: true, pass: expectDisabled ? !enabled : enabled, actual: enabled };
        };
    }
    return async () => {
        try {
            const enabled = await locator.isEnabled({ timeoutMs: 0 });
            return { found: true, pass: expectDisabled ? !enabled : enabled, actual: enabled };
        }
        catch {
            return { found: false, pass: false, actual: null };
        }
    };
}
export function createWebExpect(notify) {
    return (locator) => buildExpectation(locator, false, notify);
}
function buildExpectation(locator, inverted, notify) {
    const probeApi = getLocatorProbe(locator);
    const assert = async (kind, expected, probe, options) => {
        const timeoutMs = options?.timeoutMs ?? WEB_ASSERT_DEFAULT_TIMEOUT_MS;
        const explicitIntervalMs = options?.intervalMs ?? probeApi?.intervalMs;
        const started = nativeMonotonicNow();
        const deadline = started + timeoutMs;
        let last = { found: false, pass: false, actual: undefined };
        let attempt = 0;
        let done = false;
        do {
            last = await probe();
            if (last.found && last.pass !== inverted) {
                notify({
                    passed: true,
                    kind,
                    actual: last.actual,
                    expected,
                    durationMs: nativeMonotonicNow() - started,
                    channel: 'expectWeb',
                });
                return;
            }
            const remaining = deadline - nativeMonotonicNow();
            if (remaining <= 0) {
                done = true;
            }
            else {
                await nativeSleep(Math.min(nextPollIntervalMs(attempt++, explicitIntervalMs), remaining));
            }
        } while (!done);
        notify({
            passed: false,
            kind,
            actual: last.actual,
            expected,
            durationMs: nativeMonotonicNow() - started,
            channel: 'expectWeb',
        });
        const actualDesc = last.found ? describe(last.actual) : 'null (element not found)';
        throw new Error(`web assertion failed (${inverted ? 'not ' : ''}${kind}) within ${timeoutMs}ms: expected ${describe(expected)}, last actual ${actualDesc}`);
    };
    const api = {
        not: undefined,
        async toBeVisible(options) {
            await assert('toBeVisible', 'visible', probeApi
                ? () => {
                    const visible = probeApi.isVisible();
                    return { found: true, pass: visible, actual: visible };
                }
                : async () => {
                    const visible = await locator.isVisible({ timeoutMs: 0 });
                    return { found: true, pass: visible, actual: visible };
                }, options);
        },
        async toBeHidden(options) {
            await assert('toBeHidden', 'hidden', probeApi
                ? () => {
                    const visible = probeApi.isVisible();
                    return { found: true, pass: !visible, actual: visible };
                }
                : async () => {
                    const visible = await locator.isVisible({ timeoutMs: 0 });
                    return { found: true, pass: !visible, actual: visible };
                }, options);
        },
        async toContainText(expected, options) {
            await assert('toContainText', expected, buildTextProbe(probeApi, locator, (text) => text.includes(expected)), options);
        },
        async toHaveText(expected, options) {
            await assert('toHaveText', expected, buildTextProbe(probeApi, locator, (text) => text.trim() === expected), options);
        },
        async toHaveAttribute(name, expected, options) {
            await assert(`toHaveAttribute(${name})`, expected, probeApi
                ? () => {
                    const res = probeApi.readAttr(name);
                    if (!res.found)
                        return { found: false, pass: false, actual: null };
                    const value = res.value;
                    if (expected === undefined)
                        return { found: true, pass: value !== null, actual: value };
                    return { found: true, pass: value === expected, actual: value };
                }
                : async () => {
                    try {
                        const value = await locator.attr(name, { timeoutMs: 0 });
                        if (expected === undefined)
                            return { found: true, pass: value !== null, actual: value };
                        return { found: true, pass: value === expected, actual: value };
                    }
                    catch {
                        return { found: false, pass: false, actual: null };
                    }
                }, options);
        },
        async toHaveValue(expected, options) {
            await assert('toHaveValue', expected, probeApi
                ? () => {
                    const res = probeApi.readInputValue();
                    if (!res.found)
                        return { found: false, pass: false, actual: null };
                    const value = res.value ?? '';
                    return { found: true, pass: value === expected, actual: value };
                }
                : async () => {
                    try {
                        const value = await locator.inputValue({ timeoutMs: 0 });
                        return { found: true, pass: value === expected, actual: value };
                    }
                    catch {
                        return { found: false, pass: false, actual: null };
                    }
                }, options);
        },
        async toHaveCount(expected, options) {
            await assert('toHaveCount', expected, probeApi
                ? () => {
                    const count = probeApi.count();
                    return { found: true, pass: count === expected, actual: count };
                }
                : async () => {
                    const count = await locator.count();
                    return { found: true, pass: count === expected, actual: count };
                }, options);
        },
        async toBeEnabled(options) {
            await assert('toBeEnabled', 'enabled', buildEnabledProbe(probeApi, locator, false), options);
        },
        async toBeDisabled(options) {
            await assert('toBeDisabled', 'disabled', buildEnabledProbe(probeApi, locator, true), options);
        },
    };
    api.not = {
        toBeVisible: (options) => buildExpectation(locator, true, notify).toBeVisible(options),
        toBeHidden: (options) => buildExpectation(locator, true, notify).toBeHidden(options),
        toContainText: (expected, options) => buildExpectation(locator, true, notify).toContainText(expected, options),
        toHaveText: (expected, options) => buildExpectation(locator, true, notify).toHaveText(expected, options),
        toHaveAttribute: (name, expected, options) => buildExpectation(locator, true, notify).toHaveAttribute(name, expected, options),
        toHaveValue: (expected, options) => buildExpectation(locator, true, notify).toHaveValue(expected, options),
        toHaveCount: (expected, options) => buildExpectation(locator, true, notify).toHaveCount(expected, options),
        toBeEnabled: (options) => buildExpectation(locator, true, notify).toBeEnabled(options),
        toBeDisabled: (options) => buildExpectation(locator, true, notify).toBeDisabled(options),
    };
    return api;
}
function describe(value) {
    if (typeof value === 'string')
        return JSON.stringify(value.length > 120 ? `${value.slice(0, 120)}…` : value);
    try {
        return JSON.stringify(value) ?? String(value);
    }
    catch {
        return String(value);
    }
}
