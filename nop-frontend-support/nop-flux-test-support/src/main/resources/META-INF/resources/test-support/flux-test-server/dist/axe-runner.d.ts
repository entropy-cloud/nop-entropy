export interface AxeRunOptions {
    /** Run only the given WCAG tags (AxeBuilder.withTags parity). */
    withTags?: string[];
    /** Run only the given rule ids (AxeBuilder.withRules parity). */
    withRules?: string[];
}
export interface AxeViolationSummary {
    id: string;
    impact: string | null;
    tags: string[];
    nodeCount: number;
    nodes: Array<{
        target: string[];
        html: string;
    }>;
}
export interface AxeRunSummary {
    violations: AxeViolationSummary[];
    passes: number;
    incomplete: number;
    inapplicable: number;
}
/**
 * Resolve the axe-core browser bundle. pnpm does not hoist, so a bare root
 * resolve fails; the primary path is this package's explicit `axe-core`
 * devDependency, with a fallback through the `@axe-core/playwright` context
 * (which carries axe-core as its own dependency).
 */
export declare function resolveAxeSource(): string;
/** Reset the memoized bundle (test hook). */
export declare function resetAxeSourceCache(): void;
/** Analysis expression run via Runtime.evaluate after axe-core injection. */
export declare function buildAxeRunExpression(options: AxeRunOptions): string;
//# sourceMappingURL=axe-runner.d.ts.map