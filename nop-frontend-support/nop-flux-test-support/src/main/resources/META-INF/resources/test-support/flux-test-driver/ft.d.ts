import type { DebuggerApiView, FtGlobal, FtKernelTestPolicy, SurfaceTraceEventView, TimerTraceEntryView } from './types.js';
export declare function requireKernel(api: DebuggerApiView | undefined): DebuggerApiView;
interface PolicyWindow {
    __FLUX_TEST_KERNEL_POLICY__?: Partial<FtKernelTestPolicy>;
    __FLUX_SURFACE_TRACE__?: SurfaceTraceEventView[];
    __FLUX_TIMER_TRACE__?: TimerTraceEntryView[];
    __fluxAnimFinish?: {
        scrubbed?: {
            count?: number;
        };
    };
}
/** Read the active kernel test mode policy (defaults = exact current behavior). */
export declare function readKernelTestPolicy(win?: Partial<PolicyWindow>): FtKernelTestPolicy;
export declare function buildFtGlobal(getApi: () => DebuggerApiView | undefined): FtGlobal;
export {};
//# sourceMappingURL=ft.d.ts.map