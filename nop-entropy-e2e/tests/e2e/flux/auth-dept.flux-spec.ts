/**
 * Migration of packages/nop-auth-e2e/tests/auth-dept.spec.ts to flux-test
 * (roadmap W4). Dept tabs page: tree-select parent pick + RPC verification.
 *
 * DOM contract (flux-guide): field root `[data-field="<name>"]` with
 * `data-renderer` dispatching control type; select options are
 * `[data-slot="combobox-item"][data-value="..."]`; an open combobox popup is
 * `[data-slot="combobox-content"][data-open]`.
 */
import { baseUrl, safeGoto, BASE_URL, FtLike, login, loginRpc, rpc, sleep, type RpcResult } from './_shared';

interface DeptDetail {
  deptId: string;
  deptName: string;
  parentId?: string;
}

const TEST_ID = `e2e_dept_${Date.now()}`;

async function cleanupTestDepts(token: string): Promise<void> {
  const resp = await rpc<{ items: { deptId: string }[] }>(
    BASE_URL,
    'NopAuthDept__findPage',
    { query: { offset: 0, limit: 200 } },
    token,
  );
  if (!resp.ok || !resp.data) return;
  for (const item of resp.data.items) {
    if (item.deptId.startsWith('e2e_dept_')) {
      await rpc(BASE_URL, 'NopAuthDept__delete', { id: item.deptId }, token).catch(() => {});
    }
  }
}

async function openTabsPage(ft: FtLike): Promise<boolean> {
  if (!(await login(ft))) return false;
  await safeGoto(ft, baseUrl() + '/#/pages/NopAuthDept/tabsView');
  // 页面模型首次编译可能较慢（flux 渲染管线 per-page 冷缓存）
  const visible = await retryUntil(
    ft,
    `Boolean(document.querySelector('[data-slot="tabs-trigger"]'))`,
    60_000,
  );
  if (!visible) throw new Error('dept tabs page did not render tabs-trigger');
}

async function retryUntil(ft: FtLike, expression: string, timeoutMs: number): Promise<boolean> {
  const start = Date.now();
  for (;;) {
    if (await ft.evaluate<boolean>(expression).catch(() => false)) return true;
    if (Date.now() - start > timeoutMs) return false;
    await sleep(500);
  }
}

/** Click the tabs-trigger with the given label text. */
async function switchTab(ft: FtLike, label: string): Promise<void> {
  await ft.evaluate(
    `(function(){
      const triggers=Array.from(document.querySelectorAll('[data-slot="tabs-trigger"]'));
      const t=triggers.find(x=>(x.textContent||'').includes('${label}'));
      if(!t)throw new Error('tab trigger not found: ${label}');
      t.click();
    })()`,
  );
  const ok = await retryUntil(
    ft,
    `(function(){
      const c=document.querySelector('[data-slot="tabs-content"]:not([hidden]) .nop-crud');
      return Boolean(c);
    })()`,
    15_000,
  );
  if (!ok) throw new Error(`.nop-crud not visible after switching to ${label}`);
}

/** Open the add dialog inside the active tab. */
async function openAddDialog(ft: FtLike): Promise<void> {
  await ft.evaluate(
    `(function(){
      const tab=document.querySelector('[data-slot="tabs-content"]:not([hidden])');
      const btns=Array.from((tab||document).querySelectorAll('[data-slot="crud-toolbar-main"] button'));
      const btn=btns.find(b=>/新增|Add/.test(b.textContent||''));
      if(!btn)throw new Error('add button not found');
      btn.click();
    })()`,
  );
  const ok = await retryUntil(
    ft,
    `Boolean(document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]'))`,
    15_000,
  );
  if (!ok) throw new Error('add dialog did not open');
}

/** Fill [data-field] input inside the open dialog. */
async function fillTextField(ft: FtLike, fieldName: string, value: string): Promise<void> {
  const ok = await ft.evaluate<boolean>(
    `(function(){
      const dialog=document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]');
      if(!dialog)return false;
      const field=dialog.querySelector('[data-field="${fieldName}"]');
      const input=field&&field.querySelector('input:not([type="checkbox"]):not([type="radio"]),textarea');
      if(!input)return false;
      const setter=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value')||Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value');
      setter.set.call(input,'${value}');
      input.dispatchEvent(new Event('input',{bubbles:true}));
      return true;
    })()`,
  );
  if (!ok) throw new Error(`field ${fieldName} not fillable in dialog`);
}

/**
 * Tree-select: click the field trigger to open the popup, then pick the option
 * whose text matches. Contract: open popup = combobox-content[data-open].
 */
async function selectTreeOptionByLabel(ft: FtLike, fieldName: string, label: string): Promise<void> {
  for (let attempt = 0; attempt < 5; attempt++) {
    await ft.evaluate(
      `(function(){
        const dialog=document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]');
        const field=dialog&&dialog.querySelector('[data-field="${fieldName}"]');
        if(!field)throw new Error('field not found: ${fieldName}');
        const open=document.querySelector('[data-slot="combobox-content"][data-open]');
        if(open)return;
        const trigger=field.querySelector('[data-slot="input-group"]')||field;
        trigger.dispatchEvent(new MouseEvent('pointerdown',{bubbles:true}));
        trigger.click();
      })()`,
    );
    await sleep(500);
    const picked = await ft.evaluate<boolean>(
      `(function(){
        const open=document.querySelector('[data-slot="combobox-content"][data-open]');
        if(!open)return false;
        const items=Array.from(open.querySelectorAll('[data-slot="combobox-item"]'));
        const target=items.find(x=>(x.textContent||'').includes('${label}'));
        if(!target)return false;
        target.click();
        return true;
      })()`,
    );
    if (picked) {
      await sleep(400);
      return;
    }
  }
  throw new Error(`tree option not selectable: ${label}`);
}

async function clickSave(ft: FtLike): Promise<void> {
  await ft.evaluate(
    `(function(){
      const dialog=document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]');
      const btns=Array.from(dialog.querySelectorAll('button'));
      const btn=btns.find(b=>/确定|确认|保存|Submit|Save|提交/.test(b.textContent||''));
      if(!btn)throw new Error('save button not found');
      btn.click();
    })()`,
  );
}

export default async function authDeptSpec(ft: FtLike) {
  // RPC 准备：登录 + 清理历史 e2e 部门 + 建父部门（等价 beforeEach + rpc 步骤）
  let token = await loginRpc();
  await cleanupTestDepts(token);
  const parentName = `${TEST_ID}_父`;
  const parentResp: RpcResult<DeptDetail> = await rpc<DeptDetail>(
    BASE_URL,
    'NopAuthDept__save',
    { data: { deptName: parentName } },
    token,
  );
  if (!parentResp.ok || !parentResp.data) {
    throw new Error('parent dept save failed: ' + JSON.stringify(parentResp));
  }

  // 浏览器: 标签页切换
  if (!(await openTabsPage(ft))) return;
  await switchTab(ft, '列表视图');
  await switchTab(ft, '树形视图');

  // 浏览器: 新建部门并选择父部门
  const childName = `${TEST_ID}_子`;
  await openAddDialog(ft);
  await fillTextField(ft, 'deptName', childName);
  await selectTreeOptionByLabel(ft, 'parentId', parentName);
  await clickSave(ft);
  const dialogGone = await retryUntil(
    ft,
    `!document.querySelector('[data-slot="dialog-surface"][data-open],[data-slot="dialog-content"][data-open]')`,
    15_000,
  );
  if (!dialogGone) throw new Error('dialog still open after save (validation failed?)');

  // RPC 验证子部门归属
  token = await loginRpc();
  const resp = await rpc<{ items: DeptDetail[] }>(
    BASE_URL,
    'NopAuthDept__findPage',
    { query: { filter: { $type: 'eq', name: 'deptName', value: childName } } },
    token,
  );
  if (!resp.ok || !resp.data) throw new Error('findPage failed: ' + JSON.stringify(resp));
  if (resp.data.items.length < 1) throw new Error('child dept not found after save');
  if (resp.data.items[0].parentId !== parentResp.data.deptId) {
    throw new Error(
      `parentId mismatch: expected ${parentResp.data.deptId}, got ${resp.data.items[0].parentId}`,
    );
  }
}
