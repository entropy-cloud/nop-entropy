// R3.1（nop-entropy plan 2719）：真实 ERP E2E 录制入口。
// record.start/stop/export 必须由真实页面 debugger 控件触发（测试代码零 record.* RPC）；
// 登录经页内同步 XHR 取真实 token 种入 sessionStorage（控制面配置，非 record 通道）。
import { registeredCases, test, expect } from './compat';
import { makePwPage } from './pw-page';

const SEED_LOGIN =
  "(function(){ var x=new XMLHttpRequest(); x.open('POST','/r/LoginApi__login',false); x.setRequestHeader('Content-Type','application/json'); x.send(JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' })); var j={}; try { j=JSON.parse(x.responseText); } catch (e2) {} var t=(j.data&&j.data.accessToken)||(j.data&&j.data.value&&j.data.value.accessToken); if (t) sessionStorage.setItem('auth:v2', JSON.stringify({ state: { token: { accessToken: t } }, version: 0 })); return x.status; })()";

const READ_ACTION =
  "(function(){ var d=document.querySelector('[data-testid=recording-action-result]'); return { ok: d?d.getAttribute('data-ok'):null, text: d?d.textContent:'' }; })()";

test.describe('R3.1 recording panel entry (plan 2719)', () => {
  test('real-page debugger controls start/stop recording', async ({ page }: { page: any }) => {
    // 控制面配置（非 record 通道）：面板 flag + 网关地址
    await page.evaluate(
      "(function(){ localStorage.setItem('__FLUX_DEVTOOLS__','true'); window.__NOP_DEBUGGER__ = { gateway: { url: 'ws://127.0.0.1:18119/ws/devtools-gateway' } }; })()",
    );
    await page.waitForTimeout(1500);

    // 同步 XHR 登录 → 种 token（mount 轮询拾取并 attach）
    const status = await page.evaluate(SEED_LOGIN);
    expect(status).toBe(200);
    await page.waitForTimeout(2500);

    // shell 内登录（真实表单）——authStore 内存态就位后业务页才会发请求
    const userInput = page.locator('input[name="username"]').first();
    if ((await userInput.count()) > 0) {
      await userInput.fill('nop');
      await page.locator('input[name="password"]').first().fill('123');
      await page.locator('input[name="password"]').first().press('Enter');
      let loggedIn = false;
      for (let i = 0; i < 20; i++) {
        await page.waitForTimeout(500);
        const h = await page.evaluate('(function(){ return location.hash; })()');
        if (!h.includes('login')) { loggedIn = true; break; }
      }
      console.log('[r31] uiLogin=' + loggedIn);
      await page.goto('/#/auth/login');
      await page.waitForTimeout(500);
      const userInput2 = page.locator('input[name="username"]').first();
      if (!loggedIn && (await userInput2.count()) > 0) {
        await userInput2.fill('nop');
        await page.locator('input[name="password"]').first().fill('123');
        await page.locator('button[type="submit"]').first().click();
        for (let i = 0; i < 20; i++) {
          await page.waitForTimeout(500);
          const h = await page.evaluate('(function(){ return location.hash; })()');
          if (!h.includes('login')) { loggedIn = true; break; }
        }
        console.log('[r31] uiLoginRetry=' + loggedIn);
      }
    }

    // 打开调试器浮窗（挂载后默认收起）
    const opener = page.locator('[data-testid=flux-debugger-panel-mount] button').first();
    await expect(opener).toBeVisible({ timeout: 20_000 });
    await opener.click();
    await page.waitForTimeout(1000);

    // 面板 tab 激活：recording 为最后一个 tab（overview/timeline/network/node/recording）
    const tabs = page.locator('[data-testid=flux-debugger-panel-mount] [role="tab"]');
    const tabCount = await tabs.count();
    if (tabCount > 0) await tabs.nth(tabCount - 1).click();
    await page.waitForTimeout(1500);

    // 真实页面控件：开启录制
    const start = page.getByTestId('recording-start');
    await expect(start).toBeVisible({ timeout: 15_000 });
    await start.click();

    const sessionEl = page.getByTestId('recording-session');
    await expect(sessionEl).toBeVisible({ timeout: 15_000 });
    const sessionId = ((await sessionEl.textContent()) ?? '').trim();
    expect(sessionId.length).toBeGreaterThan(0);

    // 真实用户交互：业务页面导航（页面自身发起网络请求 → 四头注入 → 服务端条目）
    // 真实业务页面（非 mock fallback）：资产台账列表页——页面发起真实 GraphQL 查询
    await page.goto('/#/ErpAstAsset-main');
    await page.waitForTimeout(3000);

    // 关联记录诊断（信息性）
    const corr = await page.evaluate(
      "(function(){ var w=window.__NOP_REQUEST_CORRELATION__; return { installed: !!(w&&w.isInstalled&&w.isInstalled()), records: w?w.getRecords().length:-1 }; })()",
    );
    console.log('[r31] correlation=' + JSON.stringify(corr));

    // 真实页面控件：停止录制
    const stop = page.getByTestId('recording-stop');
    await expect(stop).toBeVisible({ timeout: 15_000 });
    await stop.click();
    // 等待条目上传 settle（避免 export 与 in-flight record.entries 竞争；条目上传为定时器）
    await page.waitForTimeout(6000);

    // 真实页面控件：导出 bundle（recordingSessionId/Bundle 路径/manifest/traceId 索引）
    const exportBtn = page.getByTestId('recording-export');
    await expect(exportBtn).toBeVisible({ timeout: 15_000 });
    let actionResult: { ok: string | null; text: string } = { ok: null, text: '' };
    // 点击重试：React 重渲染可能挪动按钮坐标
    for (let attempt = 0; attempt < 5 && !actionResult.text.startsWith('export'); attempt++) {
      await exportBtn.click();
      for (let i = 0; i < 80; i++) {
        await page.waitForTimeout(500);
        actionResult = await page.evaluate(READ_ACTION);
        if (actionResult.text.startsWith('export')) break;
      }
    }
    console.log('[r31] action=' + JSON.stringify(actionResult));
    if (actionResult.ok !== 'true' || !actionResult.text.includes('bundleDir') && !actionResult.text.includes('bundleDirRef')) {
      const wsRing = await page.evaluate(
        "(function(){ var b=document.querySelector('[data-testid=recording-export]'); return { ws: window.__r31ws || null, disabled: b?b.disabled:null }; })()",
      );
      throw new Error('EXPORT-RESULT-UNEXPECTED ' + JSON.stringify(actionResult) + ' DIAG=' + JSON.stringify(wsRing));
    }

    // 产物：controller API 可达
    const artifacts = await page.evaluate(
      "(function(){ var api=window.__NOP_DEBUGGER_API__; return { hasApi: !!api, controllerId: api && api.controllerId }; })()",
    );
    expect(artifacts.hasApi).toBe(true);
    console.log('[r31] recordingSessionId=' + sessionId + ' action=' + JSON.stringify(actionResult));
  });
});

// 业务页 page.yaml 的 schema 校验告警（console.error）为既有页面问题，与本 spec 无关
export const ignoreConsoleErrors = (entry: { message: string }) =>
  entry.message.includes('[flux] schema error') ||
  // R3.2（plan 2720）：shell 菜单请求 authCascadeUp 字段与后端菜单 schema 漂移
  // （跨仓前端先行），500 与其控制台错误与录制回放语义无关
  (entry.message.includes('[fetchMenuConfig]') && entry.message.includes('500'));

export default async function main(ft: any) {
  for (const c of registeredCases()) {
    await ft.test(c.title, async () => {
      const page = makePwPage(ft);
      await c.fn({ page, ft, request: page.request });
    });
  }
}
