/**
 * Shared helpers for flux-test specs in nop-entropy-e2e.
 *
 * Replaces the Playwright fixtures of packages/e2e-shared for the flux-test
 * world: RPC assertions run over plain Node fetch (undici), browser
 * interaction runs through the in-page `ft` driver. No @playwright/test.
 */

export const BASE_URL = 'http://127.0.0.1:8080';

/**
 * Runtime backend origin. The runner navigates the page to --base-url before
 * injecting the bundle, so location.origin is authoritative at call time;
 * the constant is only the about:blank fallback.
 */
export function baseUrl(): string {
  if (
    typeof location !== 'undefined' &&
    location.origin &&
    location.origin.startsWith('http')
  ) {
    return location.origin;
  }
  return BASE_URL;
}

export interface FtLike {
  goto(url: string): Promise<void>;
  evaluate<T = unknown>(expression: string): Promise<T>;
  locator(selector: string, options?: { timeoutMs?: number }): {
    waitFor(state?: 'attached' | 'visible' | 'hidden', opts?: { timeoutMs?: number }): Promise<void>;
    fill(value: string): Promise<void>;
    click(): Promise<void>;
    count(): Promise<number>;
  };
  addInitScript(source: string): Promise<void>;
  errors(): Array<{ kind: string; message: string }>;
  kernel: { attached: boolean };
  test(name: string, fn: () => Promise<void>): Promise<void>;
}

const USERNAME_INPUT = 'input[name="username"], input[type="text"]';
const PASSWORD_INPUT = 'input[name="password"], input[type="password"]';

export async function sleep(ms: number): Promise<void> {
  await new Promise((r) => setTimeout(r, ms));
}

/**
 * Settle the runner's initial page injection before the first ft.goto —
 * an immediate goto collides with the in-flight navigation and kills the
 * CDP session (cdp-request-failed: Inspected target navigated or closed).
 */
export async function settle(ms = 3000): Promise<void> {
  await sleep(ms);
}

/** ft.goto that tolerates the CDP session churn around same-document navigation. */
export async function safeGoto(ft: FtLike, url: string): Promise<void> {
  const target = url;
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      await ft.goto(target);
      return;
    } catch (e) {
      const msg = e instanceof Error ? e.message : String(e);
      if (!/navigated or closed|cdp-request-failed/i.test(msg) || attempt === 2) {
        // hash-only bounce fallback: append a throwaway segment then the target
        try {
          await ft.goto(target + '/bounce');
          await ft.goto(target);
          return;
        } catch {
          throw e;
        }
      }
      await sleep(1000);
    }
  }
}

/** ft.evaluate that retries once through CDP navigation churn (shell boot reloads). */
export async function safeEvaluate<T = unknown>(
  ft: FtLike,
  expression: string,
  attempts = 4,
): Promise<T> {
  let last: unknown;
  for (let i = 0; i < attempts; i++) {
    try {
      return await ft.evaluate<T>(expression);
    } catch (e) {
      last = e;
      const msg = e instanceof Error ? e.message : String(e);
      if (!/navigated or closed|cdp-request-failed|Failed to fetch/i.test(msg)) throw e;
      await sleep(2000);
    }
  }
  throw last;
}

export async function retryEvalTrue(
  ft: FtLike,
  expression: string,
  timeoutMs = 10_000,
): Promise<boolean> {
  const start = Date.now();
  for (;;) {
    if (await ft.evaluate<boolean>(expression).catch(() => false)) return true;
    if (Date.now() - start > timeoutMs) return false;
    await ft.locator('#__never__', { timeoutMs: 250 }).waitFor('attached').catch(() => undefined);
  }
}

export async function waitForAuthenticated(ft: FtLike, timeoutMs = 15_000): Promise<boolean> {
  return retryEvalTrue(
    ft,
    `(function(){try{const a=JSON.parse(sessionStorage.getItem('auth:v2')||'null');return !!(a&&a.state&&a.state.isAuthenticated);}catch(e){return false;}})()`,
    timeoutMs,
  );
}

/**
 * Idempotent RPC login. Run 1: in-page fetch of LoginApi__login, stash the
 * token in localStorage, schedule ONE full reload and return early — the
 * runner re-injects the bundle and re-runs the spec, which now skips login.
 * Run 2: waits for the shell to boot authenticated.
 *
 * Do NOT use the login form: in this environment a form submit falls into the
 * shell's mock fallback session (backend sees no LoginApi call) and the site
 * map degrades to a static fallback menu.
 */
export async function login(ft: FtLike, username = 'nop', password = '123'): Promise<boolean> {
  await settle();
  const hasToken = await ft
    .evaluate<boolean>('Boolean(localStorage.getItem("accessToken"))')
    .catch(() => false);
  if (!hasToken) {
    const resp = await ft.evaluate<{ status: number; data?: { accessToken?: string } }>(
      `(async () => {
        const r = await fetch('/r/LoginApi__login', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ principalId: ${JSON.stringify(username)}, principalSecret: ${JSON.stringify(password)}, loginType: 1 }),
        });
        return await r.json();
      })()`,
    );
    const token = resp?.data?.accessToken;
    if (resp?.status !== 0 || !token) {
      throw new Error('LoginApi__login failed: ' + JSON.stringify(resp).slice(0, 200));
    }
    await ft.evaluate(
      `(function(){ localStorage.setItem('accessToken', ${JSON.stringify(token)}); })()`,
    );
    // schedule the single full reload; the runner re-injects and re-runs the
    // spec — callers MUST return when login() resolves false
    await ft.evaluate('location.href = ' + JSON.stringify(baseUrl() + '/#/auth/login') + ';');
    return false;
  }
  // token present: wait for the shell to boot authenticated
  for (let i = 0; i < 60; i++) {
    const ok = await ft
      .evaluate<boolean>(
        `(function(){try{const a=JSON.parse(sessionStorage.getItem('auth:v2')||'null');return !!(a&&a.state&&a.state.isAuthenticated);}catch(e){return false;}})()`,
      )
      .catch(() => false);
    if (ok) return true;
    await sleep(500);
  }
  throw new Error('shell never booted authenticated after token login');
}

// ---------------------------------------------------------------------------
// Node-side RPC (replaces e2e-shared RpcClient over Playwright request)
// ---------------------------------------------------------------------------

export interface RpcResult<T> {
  ok: boolean;
  status: number;
  data?: T;
  errors?: unknown[];
}

/** Single fetch attempt (see rpc for the retry wrapper). */
async function rpcOnce<T = unknown>(
  path: string,
  action: string,
  body: unknown,
  token: string | undefined,
  timeoutMs: number,
): Promise<RpcResult<T>> {
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
  };
  if (token) headers.Authorization = `Bearer ${token}`;
  // prefer the current document origin: specs may run against any backend
  // port while the bundled BASE_URL constant only knows the default
  const origin =
    typeof location !== 'undefined' && location.protocol.startsWith('http')
      ? ''
      : path;
  const resp = await fetch(`${origin}/r/${action}`, {
    method: 'POST',
    headers,
    body: JSON.stringify(body ?? {}),
    signal: AbortSignal.timeout(timeoutMs),
  });
  const json = (await resp.json().catch(() => null)) as {
    status?: number;
    data?: T;
    errors?: unknown[];
  } | null;
  return {
    ok: resp.ok && json?.status === 0,
    status: resp.status,
    data: json?.data,
    errors: json?.errors,
  };
}

export async function rpc<T = unknown>(
  path: string,
  action: string,
  body: unknown,
  token?: string,
  timeoutMs = 30_000,
): Promise<RpcResult<T>> {
  let lastErr: unknown;
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      return await rpcOnce<T>(path, action, body, token, timeoutMs);
    } catch (e) {
      lastErr = e;
      const msg = e instanceof Error ? e.message : String(e);
      if (!/Failed to fetch|navigated or closed|abort/i.test(msg)) throw e;
      await sleep(2000);
    }
  }
  throw lastErr;
}


/** RPC login (LoginApi__login) returning the bearer token. */
export async function loginRpc(
  username = 'nop',
  password = '123',
): Promise<string> {
  const resp = await rpc<{ accessToken?: string; value?: { accessToken?: string } }>(
    BASE_URL,
    'LoginApi__login',
    { principalId: username, principalSecret: password, loginType: 1 },
  );
  const token = resp.data?.accessToken ?? resp.data?.value?.accessToken;
  if (!resp.ok || !token) {
    throw new Error(`loginRpc failed: ${JSON.stringify(resp)}`);
  }
  return token;
}
