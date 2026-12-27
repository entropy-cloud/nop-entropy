import { CdpClient } from './cdp-client.js';
export interface LauncherOptions {
    executablePath?: string;
    headless?: boolean;
    additionalArgs?: string[];
    connectTimeoutMs?: number;
    pageLoadTimeoutMs?: number;
    /** Override base tmp dir for managed Chrome profiles (used by unit tests). */
    profileBaseTmpDir?: string;
}
interface NewPageOptions {
    viewport?: {
        width: number;
        height: number;
    };
    /** Create a dedicated incognito BrowserContext per page (disposed on page.close()). */
    isolatedContext?: boolean;
    /**
     * Extra init scripts registered via `Page.addScriptToEvaluateOnNewDocument`
     * BEFORE the first navigation, so page scripts (e.g. a host app's
     * `__FLUX_DEVTOOLS__` kernel gate) see them from the very first document.
     */
    initScripts?: string[];
}
export interface PageHandle {
    targetId: string;
    /** Raw CDP session id for this page's tab. */
    sessionId: string;
    /** Isolated CDP browser context id when created with `isolatedContext: true`. */
    browserContextId?: string;
    evaluate<T = unknown>(expression: string, timeoutMs?: number): Promise<T>;
    navigate(url: string): Promise<void>;
    screenshot(options?: {
        fullPage?: boolean;
        timeoutMs?: number;
    }): Promise<Buffer>;
    setViewport(width: number, height: number): Promise<void>;
    /** Real OS-level input (trust events): CDP Input domain. */
    mouseMove(x: number, y: number): Promise<void>;
    mouseClick(x: number, y: number, button?: 'left' | 'right'): Promise<void>;
    mouseDown(x: number, y: number): Promise<void>;
    mouseUp(x: number, y: number): Promise<void>;
    mouseWheel(x: number, y: number, deltaX: number, deltaY: number): Promise<void>;
    /** Single key press: down + (printable) char insertion + up, CDP Input.dispatchKeyEvent. */
    keyPress(key: string, modifiers?: number): Promise<void>;
    /** Enable the per-page touch context (Emulation.setTouchEmulationEnabled) — idempotent. */
    enableTouch(): Promise<void>;
    /** Raw touch sequences, CDP Input.dispatchTouchEvent (real TouchEvents). */
    touchStart(x: number, y: number): Promise<void>;
    touchMove(x: number, y: number): Promise<void>;
    touchEnd(): Promise<void>;
    close(): Promise<void>;
}
export interface BrowserHandle {
    wsEndpoint: string;
    client: CdpClient;
    /** Underlying Chrome child process PID when launched locally. */
    pid?: number;
    newPage(url: string, viewportOrOptions?: {
        width: number;
        height: number;
    } | NewPageOptions): Promise<PageHandle>;
    close(): Promise<void>;
}
export declare function discoverBrowserExecutable(explicit?: string): string;
export declare function createBrowserHandle(client: CdpClient, wsEndpoint: string, kill?: () => Promise<void>, options?: LauncherOptions): BrowserHandle;
export declare function launchBrowser(options?: LauncherOptions): Promise<BrowserHandle>;
export declare function waitForHttpReady(url: string, timeoutMs?: number): Promise<void>;
/** CDP Input.dispatchKeyEvent params for a logical key name (single character or special key). */
export declare function resolveKeyDescriptor(key: string): {
    key: string;
    code: string;
    windowsVirtualKeyCode: number;
    text?: string;
};
export {};
//# sourceMappingURL=launcher.d.ts.map