import { type FrameStrategy, type SnapshotDensity } from './dom-capture.js';
import { type KernelTestPolicy } from './kernel-policy.js';
import { createSpecEventWindow } from './spec-context.js';
import type { SharedBrowserRuntime, SpecExecutionContext } from './spec-context.js';
import type { SpecDiagnostics } from './runner-types.js';
import { type BundledSpec } from './spec-loader.js';
import { type ScreenshotMode, type SpecCapture, type UnattributedException } from './artifacts.js';
import type { VisualRunConfig } from './visual-snapshot.js';
interface SingleSpecOptions {
    specName: string;
    bundled: BundledSpec;
    baseUrl: string;
    slot: SharedBrowserRuntime;
    ctxMap: Map<string, SpecExecutionContext>;
    gatewayPort: number;
    /** P1-MA2.1R2-01: present when the active gateway enforces a handshake token. */
    gatewayToken?: string;
    timeoutMs: number;
    /** Resolved kernel test mode for this run (launcher global ⊔ spec export); default = off, injects nothing. */
    kernelTestPolicy?: KernelTestPolicy;
    viewport?: {
        width: number;
        height: number;
    };
    isolatedContext: boolean;
    driverCode?: string;
    diagnosticsRef?: {
        current?: SpecDiagnostics;
    };
    capture: SpecCapture;
    window: ReturnType<typeof createSpecEventWindow>;
    screenshotMode: ScreenshotMode;
    exportScreenshots?: boolean;
    visual?: VisualRunConfig;
    video: boolean;
    unattributed: UnattributedException[];
    consoleBaseUrl?: string;
    runId?: string;
    captureDomSnapshots?: boolean;
    snapshotDensity?: SnapshotDensity;
    frameStrategy?: FrameStrategy;
    onShareEvidence?: (serialized: string) => void;
    enableDebuggerKernel?: boolean;
    waitForKernelMs?: number;
}
export declare function runSingleSpec(options: SingleSpecOptions): Promise<void>;
export {};
//# sourceMappingURL=runner-spec.d.ts.map