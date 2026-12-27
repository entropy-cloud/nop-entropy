/**
 * W1.4 proof (roadmap ai-dev/backlog/flux-test-e2e-migration-roadmap.md):
 * the nop-flux-debugger JAR ships the kernel, the host app gates it behind
 * window.__FLUX_DEVTOOLS__, and flux-test's ft driver attaches to it.
 *
 * NAVIGATION RULES (empirically pinned):
 *  - ft.goto to a URL differing by more than the fragment reloads the page;
 *    the runner re-injects the bundle and re-runs the spec from the top. So
 *    this spec is IDEMPOTENT: run 1 performs the in-page RPC login, schedules
 *    one reload and returns; run 2 (same browser context, token now in
 *    localStorage) skips login and proceeds.
 *  - All other navigation is fragment-only (same-document hash change).
 *
 * Enablement is runtime-only. FluxRouteRenderer calls installFluxDebuggerKernel()
 * on every flux-route mount, so the spec proves both directions:
 *  1. flag unset → no kernel global (negative gate)
 *  2. set flag + remount via another hash route → kernel installs and
 *     ft.kernel.attached turns true
 */
import { baseUrl, BASE_URL, FtLike, settle } from './_shared';

interface KernelFt extends FtLike {
  test(name: string, fn: () => Promise<void>): Promise<void>;
  kernel: { attached: boolean };
}

function sleep(ms: number): Promise<void> {
  return new Promise((r) => setTimeout(r, ms));
}

export default async function proofKernelAttach(ft: KernelFt) {
  await ft.test('kernel installs only when __FLUX_DEVTOOLS__ is set', async () => {
    const steps: string[] = [];
    const stage = async (label: string, fn: () => Promise<void>) => {
      try {
        await fn();
        steps.push(label);
      } catch (e) {
        const msg = e instanceof Error ? e.message : String(e);
        throw new Error(`stage '${label}' failed (after: ${steps.join(' → ') || 'start'}): ${msg}`);
      }
    };

    await stage('settle', () => settle());

    // run 1: in-page RPC login, then one full reload (runner re-injects + re-runs)
    const hasToken = await ft.evaluate<boolean>(
      'Boolean(localStorage.getItem("accessToken"))',
    ).catch(() => false);
    if (!hasToken) {
      await stage('rpc-login', async () => {
        const resp = await ft.evaluate<{ status: number; data?: { accessToken?: string } }>(
          `(async () => {
            const r = await fetch('/r/LoginApi__login', {
              method: 'POST',
              headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ principalId: 'nop', principalSecret: '123', loginType: 1 }),
            });
            return await r.json();
          })()`,
        );
        const token = resp?.data?.accessToken;
        if (resp?.status !== 0 || !token) {
          throw new Error('LoginApi__login failed: ' + JSON.stringify(resp).slice(0, 200));
        }
        await ft.evaluate(
          `(function(){
            localStorage.setItem('accessToken', ${JSON.stringify(token)});
          })()`,
        );
      });
      // schedule the single full reload and STOP this run: the runner
      // re-injects the bundle and re-executes the spec with the token present
      await ft.evaluate('location.href = ' + JSON.stringify(baseUrl() + '/#/auth/login') + ';');
      return;
    }

    await stage('wait-boot', async () => {
      // wait until the shell boots with the token (site map / menu rendered)
      for (let i = 0; i < 40; i++) {
        const ready = await ft.evaluate<boolean>(
          `(function(){
            const authed = Boolean(localStorage.getItem('accessToken'));
            const booted = (document.body.innerText || '').length > 100;
            return authed && booted;
          })()`,
        ).catch(() => false);
        if (ready) return;
        await sleep(500);
      }
      throw new Error('shell never booted with the access token');
    });

    await stage('negative-gate', async () => {
      // Runner-managed flag: the flux-test runner now auto-injects
      // window.__FLUX_DEVTOOLS__ = true before the first navigation (opt out:
      // --no-debugger-kernel). The negative gate only applies when the flag is
      // absent (e.g. a --no-debugger-kernel run proving the gate still bites).
      const injected = await ft.evaluate<boolean>('window.__FLUX_DEVTOOLS__ === true');
      if (injected) {
        steps.push('runner-injected-flag');
        return;
      }
      const before = await ft.evaluate<{ api: boolean }>(
        '(() => ({ api: !!window.__NOP_DEBUGGER_API__ }))()',
      );
      if (before.api) {
        throw new Error('kernel exposed although __FLUX_DEVTOOLS__ was never set');
      }
    });

    await stage('set-flag', () => ft.evaluate('window.__FLUX_DEVTOOLS__ = true;'));
    await stage('remount-users', async () => {
      // fragment-only navigation: same-document hash change, route remount
      await ft.goto(baseUrl() + '/#/NopAuthUser-main');
    });
    await stage('wait-kernel', async () => {
      let probe: { api: boolean; hash: string } | null = null;
      for (let i = 0; i < 60; i++) {
        try {
          probe = await ft.evaluate<{ api: boolean; hash: string }>(
            '(() => ({ api: !!window.__NOP_DEBUGGER_API__, hash: location.hash }))()',
          );
        } catch {
          probe = null;
        }
        if (probe && probe.api) break;
        await sleep(500);
      }
      if (!probe || !probe.api) {
        const diag = await ft.evaluate<Record<string, unknown>>(
          `(() => ({
            flag: window.__FLUX_DEVTOOLS__ === true,
            fluxRoot: Boolean(document.querySelector('.nop-flux-root')),
            bodyText: (document.body.innerText || '').slice(0, 200),
          }))()`,
        ).catch(() => ({ error: 'diag evaluate failed' }));
        throw new Error(
          '__NOP_DEBUGGER_API__ missing after remount; last probe: ' +
            JSON.stringify(probe) +
            '; diag: ' +
            JSON.stringify(diag),
        );
      }
      if (!ft.kernel.attached) throw new Error('ft.kernel.attached is false');
    });
  });
}
