/**
 * In-page virtualized clipboard shim (P4, §5.2 ⑦):
 * replaces `navigator.clipboard` with a page-local memory store so concurrent
 * isolated BrowserContexts never race on the host OS clipboard.
 *
 * Read operations (`readText`, `read`) are gated by `clipboard-read` permission
 * and reject with `DOMException(..., 'NotAllowedError')` until granted via
 * `bridge.grantPermissions`. Write operations store into page-local memory only.
 */
const CLIPBOARD_READ_PERMISSIONS = new Set(['clipboard-read', 'clipboardReadWrite']);
const CLIPBOARD_WRITE_PERMISSIONS = new Set([
    'clipboard-write',
    'clipboardReadWrite',
    'clipboardSanitizedWrite',
]);
export function hasClipboardPermission(permissions) {
    return permissions.some((p) => CLIPBOARD_READ_PERMISSIONS.has(p) || CLIPBOARD_WRITE_PERMISSIONS.has(p));
}
export function buildClipboardShimSource() {
    return `(function () {
  const w = typeof window !== 'undefined' ? window : globalThis;
  const state = w.__FLUX_CLIPBOARD_STATE__ || (w.__FLUX_CLIPBOARD_STATE__ = {
    text: '',
    items: [],
    permissions: { read: false, write: false },
    installed: false,
  });
  if (state.installed) return true;
  state.installed = true;

  const makeNotAllowed = (msg) => {
    if (typeof DOMException === 'function') {
      return new DOMException(msg, 'NotAllowedError');
    }
    const err = new Error(msg);
    err.name = 'NotAllowedError';
    return err;
  };

  const shim = {
    async writeText(text) {
      state.text = String(text ?? '');
      state.items = [];
    },
    async readText() {
      if (!state.permissions.read) {
        throw makeNotAllowed('Clipboard read permission denied');
      }
      return state.text;
    },
    async write(items) {
      const list = Array.isArray(items) ? items.slice() : Array.from(items || []);
      state.items = list;
      for (const item of list) {
        if (item && Array.isArray(item.types) && item.types.includes('text/plain') && typeof item.getType === 'function') {
          try {
            const blob = await item.getType('text/plain');
            if (blob && typeof blob.text === 'function') {
              state.text = await blob.text();
              break;
            }
          } catch {}
        }
      }
    },
    async read() {
      if (!state.permissions.read) {
        throw makeNotAllowed('Clipboard read permission denied');
      }
      if (state.items.length > 0) return state.items.slice();
      if (state.text && typeof ClipboardItem === 'function' && typeof Blob === 'function') {
        return [new ClipboardItem({ 'text/plain': new Blob([state.text], { type: 'text/plain' }) })];
      }
      return [];
    },
  };

  try {
    Object.defineProperty(navigator, 'clipboard', {
      value: shim,
      configurable: true,
      enumerable: true,
    });
  } catch {
    try {
      const proto = Object.getPrototypeOf(navigator);
      if (proto) {
        Object.defineProperty(proto, 'clipboard', {
          get() { return shim; },
          configurable: true,
        });
      }
    } catch {}
  }
  return true;
})()`;
}
export function buildClipboardGrantSource(permissions) {
    const grantRead = permissions.some((p) => CLIPBOARD_READ_PERMISSIONS.has(p));
    const grantWrite = permissions.some((p) => CLIPBOARD_WRITE_PERMISSIONS.has(p));
    return `(function () {
  const w = typeof window !== 'undefined' ? window : globalThis;
  const state = w.__FLUX_CLIPBOARD_STATE__ || (w.__FLUX_CLIPBOARD_STATE__ = {
    text: '',
    items: [],
    permissions: { read: false, write: false },
    installed: false,
  });
  if (${grantRead}) state.permissions.read = true;
  if (${grantWrite}) state.permissions.write = true;
  return true;
})()`;
}
