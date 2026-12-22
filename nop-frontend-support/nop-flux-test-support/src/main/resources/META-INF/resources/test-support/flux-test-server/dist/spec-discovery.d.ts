export interface SpecDiscoveryArgs {
    /** Single spec path or multiple paths (repeatable --spec). */
    spec?: string | string[];
    dir?: string;
}
export declare function collectSpecFiles(args: SpecDiscoveryArgs): string[];
//# sourceMappingURL=spec-discovery.d.ts.map