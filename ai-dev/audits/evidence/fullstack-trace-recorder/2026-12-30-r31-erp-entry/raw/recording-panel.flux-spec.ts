// R3.1（nop-entropy plan 2719）：真实 ERP E2E 录制入口。
// record.start/stop 必须由真实页面 debugger 控件触发（测试代码零 record.* RPC）；
// 登录经页内同步 XHR 取真实 token 种入 sessionStorage（控制面配置，非 record 通道）。
import { registeredCases, test, expect } from './compat';
import { makePwPage } from './pw-page';

const SEED_LOGIN =
  "(function(){ var x=new XMLHttpRequest(); x.open('POST','/r/LoginApi__login',false); x.setRequestHeader('Content-Type','application/json'); x.send(JSON.stringify({ loginType: 1, principalId: 'nop', principalSecret: '123' })); localStorage.setItem('r31login', x.status + '|' + String(x.responseText).slice(0, 200)); var j={}; try { j=JSON.parse(x.responseText); } catch (e2) {} var t=(j.data&&j.data.accessToken)||(j.data&&j.data.value&&j.data.value.accessToken); if (t) sessionStorage.setItem('auth:v2', JSON.stringify({ state: { token: { accessToken: t } }, version: 0 })); return x.status; })()";

const COLLECT_DBG =
  "(function(){ var o={}; for (var i=1;i<=6;i++){ var v=localStorage.getItem('r31dbg'+i); if(v) o['d'+i]=v; } o.login=localStorage.getItem('r31login'); o.perr=localStorage.getItem('r31perr'); o.pstack=localStorage.getItem('r31pstack'); o.ws=JSON.stringify(window.__r31ws || null); o.cstack=localStorage.getItem('r31cstack'); o.cerr=[localStorage.getItem('r31cerr1'),localStorage.getItem('r31cerr2'),localStorage.getItem('r31cerr3'),localStorage.getItem('r31cerr4')]; o.bye=localStorage.getItem('r31bye'); o.mountLen=(document.querySelector('[data-testid=flux-debugger-panel-mount]')||{innerHTML:''}).innerHTML.length; o.head=(document.querySelector('[data-testid=flux-debugger-panel-mount]')||{innerHTML:''}).innerHTML.slice(0,120); o.mount=!!document.querySelector('[data-testid=flux-debugger-panel-mount]'); o.api=!!window.__NOP_DEBUGGER_API__; o.rootErr=(document.getElementById('root')||{textContent:''}).textContent.slice(0,100); o.token=(sessionStorage.getItem('auth:v2')||'').slice(0,120); return o; })()";

test.describe('R3.1 recording panel entry (plan 2719)', () => {
  test('real-page debugger controls start/stop recording', async ({ page }: { page: any }) => {
    await page.evaluate(
      "(function(){ localStorage.setItem('__FLUX_DEVTOOLS__','true'); window.__NOP_DEBUGGER__ = { gateway: { url: 'ws://127.0.0.1:18119/ws/devtools-gateway' } }; var oe=console.error; var n=0; console.error=function(){ n++; if(n<=8){ try{ var parts=[]; for (var i=0;i<arguments.length;i++){ parts.push(String(arguments[i]).slice(0,400)); } localStorage.setItem('r31cerr'+n, parts.join(' || ')); }catch(e3){} } oe.apply(console, arguments); }; })()",
    );
    await page.waitForTimeout(1500);
    console.log('[r31] flag set');
    console.log('[r31-diag(pre-auth)] ' + JSON.stringify(await page.evaluate(COLLECT_DBG)));

    // 同步 XHR 登录 → 种 token → mount 轮询拾取并 attach
    const status = await page.evaluate(SEED_LOGIN);
    console.log('[r31] login status=' + status);
    await page.waitForTimeout(2500);

    // 打开调试器浮窗（挂载后默认收起：title=打开调试器）
    const opener = page
      .locator('[data-testid=flux-debugger-panel-mount] button')
      .first();
    try {
      await expect(opener).toBeVisible({ timeout: 15_000 });
    } catch {
      throw new Error('OPENER-NOT-VISIBLE ' + JSON.stringify(await page.evaluate(COLLECT_DBG)));
    }
    console.log('[r31] opener visible, clicking');
    await opener.click();
    console.log('[r31] opener clicked');
    await page.waitForTimeout(1000);

    // 面板 tab 激活：recording 为最后一个 tab（overview/timeline/network/node/recording）
    const tabs = page.locator('[data-testid=flux-debugger-panel-mount] [role="tab"]');
    const tabCount = await tabs.count();
    console.log('[r31-post] ' + JSON.stringify(await page.evaluate("(function(){ var m=document.querySelector('[data-testid=flux-debugger-panel-mount]'); return { mountLen: m?m.innerHTML.length:0, tabs: document.querySelectorAll('[data-testid=flux-debugger-panel-mount] [role=tab]').length, start: !!document.querySelector('[data-testid=recording-start]'), avail: (document.querySelector('[data-testid=recording-availability]')||{textContent:''}).textContent.slice(0,120) }; })()")));
    if (tabCount > 0) await tabs.nth(tabCount - 1).click();
    console.log('[r31] recording tab clicked');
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

    // 真实页面控件：停止录制
    const stop = page.getByTestId('recording-stop');
    await expect(stop).toBeVisible({ timeout: 15_000 });
    await stop.click();
    // 等待条目上传 settle（避免 export 与 in-flight record.entries 竞争）
    await page.waitForTimeout(3000);

    // 真实页面控件：导出 bundle（四件套：recordingSessionId/Bundle 路径/manifest/traceId 索引）
    const exportBtn = page.getByTestId('recording-export');
    await expect(exportBtn).toBeVisible({ timeout: 15_000 });
    await exportBtn.click();
    // 动作结果行异步出现（rpc 往返）——有界轮询
    let actionResult: { ok: string | null; text: string } = { ok: null, text: '' };
    for (let i = 0; i < 20; i++) {
      await page.waitForTimeout(500);
      actionResult = await page.evaluate(
        "(function(){ var d=document.querySelector('[data-testid=recording-action-result]'); return { ok: d?d.getAttribute('data-ok'):null, text: d?d.textContent:'' }; })()",
      );
      if (actionResult.ok !== null) break;
    }

    const corr = await page.evaluate(
      "(function(){ var w=window.__NOP_REQUEST_CORRELATION__; return { installed: !!(w&&w.isInstalled&&w.isInstalled()), records: w?w.getRecords().length:-1 }; })()",
    );
    console.log('[r31] correlation=' + JSON.stringify(corr));

    // 产物：controller API + recordingSessionId
    const artifacts = await page.evaluate(
      "(function(){ var api=window.__NOP_DEBUGGER_API__; return { hasApi: !!api, controllerId: api && api.controllerId, overview: api && api.getOverview && api.getOverview() }; })()",
    );
    expect(artifacts.hasApi).toBe(true);
    for (let i = 0; i < 80 && !actionResult.text.startsWith('export'); i++) {
      await page.waitForTimeout(500);
      actionResult = await page.evaluate(
        "(function(){ var d=document.querySelector('[data-testid=recording-action-result]'); return { ok: d?d.getAttribute('data-ok'):null, text: d?d.textContent:'' }; })()",
      );
    }
    console.log('[r31] action=' + JSON.stringify(actionResult));
    if (actionResult.ok !== 'true' || !actionResult.text.includes('bundleDir')) {
      const wsRing = await page.evaluate(
        "(function(){ var b=document.querySelector('[data-testid=recording-export]'); var r=b?b.getBoundingClientRect():null; var hit=r?document.elementFromPoint(r.x+r.width/2, r.y+r.height/2):null; return { ws: window.__r31ws || null, disabled: b?b.disabled:null, rect: r?{x:r.x,y:r.y,w:r.width,h:r.height}:null, hit: hit?hit.tagName+'.'+(hit.getAttribute('data-testid')||hit.className||'').slice(0,60):null }; })()",
      );
      throw new Error('EXPORT-RESULT-UNEXPECTED ' + JSON.stringify(actionResult) + ' DIAG=' + JSON.stringify(wsRing));
    }
    console.log('[r31] recordingSessionId=' + sessionId + ' action=' + JSON.stringify(actionResult));
  });
});

export default async function main(ft: any) {
  for (const c of registeredCases()) {
    await ft.test(c.title, async () => {
      const page = makePwPage(ft);
      await c.fn({ page, ft, request: page.request });
    });
  }
}
