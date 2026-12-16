import { type ScreenshotMode } from './artifacts.js';
import type { DomCaptureHandle, FrameStrategy } from './dom-capture.js';
import type { SpecDiagnostics } from './runner-types.js';
import type { SpecExecutionContext } from './spec-context.js';
interface FinalizeSpecDiagnosticsOptions {
    ctx: SpecExecutionContext;
    wt9: DomCaptureHandle | null;
    succeeded: boolean;
    armed: boolean;
    screenshotMode: ScreenshotMode;
    video: boolean;
    diagnosticsRef?: {
        current?: SpecDiagnostics;
    };
    consoleBaseUrl?: string;
    runId?: string;
    frameStrategy?: FrameStrategy;
}
export declare function finalizeSpecDiagnostics(options: FinalizeSpecDiagnosticsOptions): Promise<void>;
export {};
//# sourceMappingURL=spec-diagnostics.d.ts.map