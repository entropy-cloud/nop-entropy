/**
 * Pilot migration of packages/nop-auth-e2e/tests/auth-login.spec.ts to the
 * flux-test runner (roadmap W3).
 *
 * Login uses the idempotent in-page RPC pattern (see _shared.login): the shell
 * form falls into a mock fallback session in this environment, so the form
 * path is not used. Wrong-password is asserted via RPC status and runs LAST —
 * the 401 response can trigger the shell's global auth interceptor (full
 * reload), which must not be followed by further navigation.
 *
 * Requires: backend started via scripts/e2e-server.sh auth start
 * (default http://127.0.0.1:8080, dev profile, flux render mode).
 */
import { baseUrl, BASE_URL, FtLike, login, retryEvalTrue, settle } from './_shared';

interface Ft extends FtLike {
  test?: never;
}

const PASSWORD_INPUT = 'input[name="password"], input[type="password"]';

export default async function authLoginSpec(ft: Ft) {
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

  // 1. 成功登录 - 离开登录页（幂等 RPC 登录：run 1 调度 reload 提前返回；run 2 已认证）
  await stage('settle', () => settle());
  let authed = false;
  await stage('login', async () => {
    authed = await login(ft);
  });
  if (!authed) return; // reload scheduled — the runner re-runs this spec

  await stage('leave-login-assert', async () => {
    const onLogin = await ft
      .evaluate<boolean>(
        `location.hash.includes('auth/login') && Boolean(document.querySelector("${PASSWORD_INPUT}"))`,
      )
      .catch(() => false);
    if (onLogin) throw new Error('still on login page after successful login');
  });

  // 2. 登录后访问受保护页面（fragment-only 导航，FluxRouteRenderer remount）
  await stage('goto-users', async () => {
    await ft.goto(baseUrl() + '/#/NopAuthUser-main');
  });
  await stage('users-visible', async () => {
    const visible = await retryEvalTrue(
      ft,
      `Boolean(document.querySelector('.nop-flux-root table, [data-cid] table, table'))`,
      60_000,
    );
    if (!visible) throw new Error('user list table not visible on NopAuthUser-main');
  });

  // 3. 清会话后无法访问受保护页面（清 token 后 hash 回登录路由）
  await stage('logout-guard', async () => {
    await ft.evaluate(
      `(function(){try{localStorage.clear();sessionStorage.clear();}catch(e){}})()`,
    );
    await ft.goto(baseUrl() + '/#/NopAuthUser-main');
    const backToLogin = await retryEvalTrue(
      ft,
      `location.hash.includes('auth/login') || Boolean(document.querySelector("${PASSWORD_INPUT}"))`,
      10_000,
    );
    if (!backToLogin) {
      const hasRows = await retryEvalTrue(
        ft,
        `Boolean(document.querySelector('tbody tr td'))`,
        8_000,
      );
      if (hasRows) throw new Error('protected page rendered data rows after logout');
    }
  });

  // 2. 登录失败 - 错误密码（RPC 状态断言；401 可能触发 shell 拦截器 reload，
  //    因此放在最后，其后不再有任何导航）
  await stage('wrong-password', async () => {
    const bad = await ft.evaluate<{ status: number }>(
      `(async () => {
        const r = await fetch('/r/LoginApi__login', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ principalId: 'nop', principalSecret: 'wrong_password', loginType: 1 }),
        });
        return await r.json();
      })()`,
    );
    if (bad.status === 0) throw new Error('wrong password unexpectedly accepted');
  });
}
