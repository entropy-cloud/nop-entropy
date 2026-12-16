import { renderJsonV2, renderTerminal } from './reporters/index.js';
/**
 * Facade kept for the historical import surface (`index.ts` re-export +
 * existing consumers). `reportToTerminal` is the upgraded case-level terminal
 * report; `reportToJson` emits JSON v2 (v1 field names kept).
 */
export function reportToTerminal(summary) {
    return renderTerminal(summary);
}
export function reportToJson(summary) {
    return renderJsonV2(summary);
}
