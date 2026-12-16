import type { CdpClient } from './cdp-client.js';
import type { PageHandle } from './launcher.js';
interface CapturedDownload {
    suggestedFilename: string;
    guid: string;
}
interface DownloadWaiter {
    resolve: (value: CapturedDownload) => void;
    reject: (err: Error) => void;
    timer: NodeJS.Timeout;
}
interface DownloadSlot {
    targetId: string;
    sessionId: string;
    browserContextId?: string;
    downloadDir?: string;
    behaviorArmed: boolean;
    captured: CapturedDownload | null;
    waiters: DownloadWaiter[];
}
type DownloadPageRef = Pick<PageHandle, 'targetId' | 'sessionId' | 'browserContextId'>;
export interface DownloadRouter {
    readonly frameToTarget: Map<string, string>;
    readonly sessionToTarget: Map<string, string>;
    readonly slots: Map<string, DownloadSlot>;
    droppedOrphanCount: number;
    registerPage(page: DownloadPageRef): DownloadSlot;
    syncFrames(page: DownloadPageRef): Promise<void>;
    armDownload(page: DownloadPageRef): Promise<string>;
    waitForDownload(page: DownloadPageRef, timeoutMs: number): Promise<CapturedDownload>;
    getDownloadDir(targetId: string): string | undefined;
    disposeTarget(targetId: string): void;
    disposeAll(): void;
}
export declare function createDownloadRouter(client: CdpClient): DownloadRouter;
export {};
//# sourceMappingURL=download-router.d.ts.map