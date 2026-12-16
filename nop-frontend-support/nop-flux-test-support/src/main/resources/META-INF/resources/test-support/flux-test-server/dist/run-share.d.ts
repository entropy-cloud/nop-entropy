import { type ShareEvidence } from '@nop-chaos/nop-debugger/share-evidence';
export declare const MAX_SHARE_RUN_BYTES = 262144;
export declare const SHARE_RUN_FILE = "run.json";
type RunEvidenceStatus = 'no-failures' | 'shared' | 'no-compliant-evidence';
export interface ShareRun {
    format: 'flux-share-run';
    version: 1;
    status: RunEvidenceStatus;
    exitCode: number;
    passed: number;
    failed: number;
    packages: ShareEvidence[];
}
export declare function readShareRun(text: string): ShareRun;
export declare function createShareRunOutput(shareOut: string, localRuns: string): {
    collect(text: string): void;
    finish(exitCode: number, passed: number, failed: number): RunEvidenceStatus;
};
export {};
//# sourceMappingURL=run-share.d.ts.map