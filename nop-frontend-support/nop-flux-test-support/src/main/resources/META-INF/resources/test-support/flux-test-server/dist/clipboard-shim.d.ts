/**
 * In-page virtualized clipboard shim (P4, §5.2 ⑦):
 * replaces `navigator.clipboard` with a page-local memory store so concurrent
 * isolated BrowserContexts never race on the host OS clipboard.
 *
 * Read operations (`readText`, `read`) are gated by `clipboard-read` permission
 * and reject with `DOMException(..., 'NotAllowedError')` until granted via
 * `bridge.grantPermissions`. Write operations store into page-local memory only.
 */
export declare function hasClipboardPermission(permissions: readonly string[]): boolean;
export declare function buildClipboardShimSource(): string;
export declare function buildClipboardGrantSource(permissions: readonly string[]): string;
//# sourceMappingURL=clipboard-shim.d.ts.map