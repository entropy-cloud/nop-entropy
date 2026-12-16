/** Page→Node real-input bridge (gateway request relay to CDP Input domain). */
export type RealInputFn = (method: string, params: Record<string, unknown>) => Promise<Record<string, unknown> | void>;
export declare function getRealInput(): RealInputFn | undefined;
//# sourceMappingURL=real-input.d.ts.map