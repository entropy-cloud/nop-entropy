/**
 * Migration of packages/nop-auth-e2e/tests/auth-resource.spec.ts to flux-test
 * (roadmap W4). RPC CRUD over Node fetch; browser cases via FtCrudPage
 * (incl. icon-picker selection).
 *
 * Requires: backend via scripts/e2e-server.sh auth start (baseUrl()).
 */
import { FtCrudPage } from './_crud';
import { baseUrl, safeGoto, BASE_URL, FtLike, login, loginRpc, rpc, sleep } from './_shared';

const TEST_ID = `e2e_res_${Date.now()}`;
const SITE_ID = 'main';

async function ensureDefaultSite(token: string): Promise<void> {
  await rpc(BASE_URL, 'NopAuthSite__save', {
    data: { siteId: SITE_ID, displayName: 'Main Site', orderNo: 1, status: 1 },
  }, token);
}

async function saveResource(token: string, resourceId: string, displayName: string, extra: Record<string, unknown> = {}): Promise<void> {
  const resp = await rpc(BASE_URL, 'NopAuthResource__save', {
    data: { resourceId, siteId: SITE_ID, displayName, resourceType: 'TOPM', orderNo: 1, status: 1, ...extra },
  }, token);
  if (!resp.ok) throw new Error(`resource save failed (${resourceId}): ${JSON.stringify(resp)}`);
}

async function cleanupTestResources(token: string): Promise<void> {
  const resp = await rpc<{ items: { resourceId: string }[] }>(
    BASE_URL,
    'NopAuthResource__findPage',
    { query: { offset: 0, limit: 200 } },
    token,
  );
  if (!resp.ok || !resp.data) return;
  for (const item of resp.data.items) {
    if (item.resourceId.startsWith('e2e_res_')) {
      await rpc(BASE_URL, 'NopAuthResource__delete', { id: item.resourceId }, token).catch(() => {});
    }
  }
}

async function assertExists(token: string, resourceId: string): Promise<void> {
  const resp = await rpc<{ total: number }>(
    BASE_URL,
    'NopAuthResource__findPage',
    { query: { offset: 0, limit: 10, filter: { $type: 'eq', name: 'resourceId', value: resourceId } } },
    token,
  );
  if (!resp.ok || !resp.data || resp.data.total < 1) {
    throw new Error(`resource not found: ${resourceId} → ${JSON.stringify(resp)}`);
  }
}

export default async function authResourceSpec(ft: FtLike) {
  let token = await loginRpc();
  await ensureDefaultSite(token);
  await cleanupTestResources(token);

  // ── RPC: 创建资源 ──
  const createId = `${TEST_ID}_create`;
  const createResp = await rpc(BASE_URL, 'NopAuthResource__save', {
    data: { resourceId: createId, siteId: SITE_ID, displayName: 'E2E_创建', resourceType: 'TOPM', orderNo: 9000, status: 1 },
  }, token);
  if (!createResp.ok) throw new Error('resource create failed');
  await assertExists(token, createId);

  // ── RPC: 读取资源详情 ──
  const getId = `${TEST_ID}_get`;
  await saveResource(token, getId, 'E2E_详情', { remark: 'detail test' });
  const getResp = await rpc<{ resourceId: string; displayName: string; remark: string }>(
    BASE_URL, 'NopAuthResource__get', { id: getId }, token,
  );
  if (!getResp.ok || !getResp.data) throw new Error('resource get failed');
  if (getResp.data.resourceId !== getId || getResp.data.displayName !== 'E2E_详情' || getResp.data.remark !== 'detail test') {
    throw new Error('resource detail fields mismatch: ' + JSON.stringify(getResp.data));
  }

  // ── RPC: 更新资源 ──
  const updId = `${TEST_ID}_update`;
  await saveResource(token, updId, 'E2E_更新');
  await rpc(BASE_URL, 'NopAuthResource__update', {
    data: { id: updId, displayName: 'E2E_更新_done', remark: 'updated via rpc' },
  }, token);
  const getAfter = await rpc<{ displayName: string; remark: string }>(
    BASE_URL, 'NopAuthResource__get', { id: updId }, token,
  );
  if (!getAfter.ok || getAfter.data?.displayName !== 'E2E_更新_done' || getAfter.data?.remark !== 'updated via rpc') {
    throw new Error('resource update not persisted: ' + JSON.stringify(getAfter.data));
  }

  // ── RPC: 删除资源 ──
  const delId = `${TEST_ID}_delete`;
  await saveResource(token, delId, 'E2E_删除');
  const delResp = await rpc(BASE_URL, 'NopAuthResource__delete', { id: delId }, token);
  if (!delResp.ok) throw new Error('resource delete failed');
  const verifyDel = await rpc(BASE_URL, 'NopAuthResource__get', { id: delId }, token);
  if (verifyDel.ok) throw new Error('deleted resource still readable');

  // ── 浏览器用例 ──
  if (!(await login(ft))) return;
  const resources = new FtCrudPage(ft, 'NopAuthResource-main');
  await resources.goto();
  await resources.assertListVisible();

  // 浏览器: 创建新资源
  const uiCreateId = `${TEST_ID}_ui_create`;
  await resources.clickAdd();
  await resources.fillField('resourceId', uiCreateId);
  await resources.fillField('siteId', SITE_ID);
  await resources.fillField('displayName', `E2E_UI创建_${TEST_ID}`);
  await resources.selectOption('resourceType', 'TOPM');
  await resources.fillField('orderNo', '9100');
  await resources.clickSave();
  await resources.waitForDialogClosed();
  createdResourceIds.push(uiCreateId);
  token = await loginRpc();
  await assertExists(token, uiCreateId);

  // 浏览器: 查看资源详情
  const uiViewId = `${TEST_ID}_ui_view`;
  const uiViewName = `E2E_UI查看_${TEST_ID}`;
  await saveResource(token, uiViewId, uiViewName, { remark: 'view test' });
  createdResourceIds.push(uiViewId);
  await resources.goto();
  await resources.waitForRow(uiViewId);
  const viewName = await resources.viewRowField(uiViewId, 'displayName');
  if (viewName !== uiViewName) throw new Error(`view displayName mismatch: ${viewName}`);

  // 浏览器: 编辑资源
  const uiEditId = `${TEST_ID}_ui_edit`;
  const uiEditName = `E2E_UI编辑_${TEST_ID}`;
  await saveResource(token, uiEditId, uiEditName);
  createdResourceIds.push(uiEditId);
  await resources.goto();
  await resources.waitForRow(uiEditId);
  const editUpdated = `${uiEditName}_done`;
  await resources.editRow(uiEditId, { displayName: editUpdated });
  token = await loginRpc();
  const editVerify = await rpc<{ displayName: string }>(BASE_URL, 'NopAuthResource__get', { id: uiEditId }, token);
  if (editVerify.data?.displayName !== editUpdated) {
    throw new Error(`edit not persisted: ${JSON.stringify(editVerify.data)}`);
  }

  // 浏览器: 选择资源图标（icon-picker，按名称 settings）
  const uiIconId = `${TEST_ID}_ui_icon`;
  await saveResource(token, uiIconId, `E2E_UI图标_${TEST_ID}`);
  createdResourceIds.push(uiIconId);
  await resources.goto();
  await resources.waitForRow(uiIconId);
  await resources.editRowOpen(uiIconId);
  await ft.evaluate(
    `(function(){
      const dialog=document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]');
      const field=dialog.querySelector('[data-field="icon"]');
      if(!field)throw new Error('icon field not found');
      const trigger=field.querySelector('button,[data-slot="input-group"],[role="combobox"]');
      (trigger||field).click();
    })()`,
  );
  await sleep(800);
  const iconPicked = await ft.evaluate<boolean>(
    `(function(){
      const nodes=Array.from(document.querySelectorAll('[data-icon], [data-value], [class*="icon-item"], button'));
      const target=nodes.find(n=>(n.getAttribute('data-icon')||n.getAttribute('data-value')||'')==='settings'
        || (n.textContent||'').trim()==='settings');
      if(!target)return false;
      target.click();
      return true;
    })()`,
  );
  if (!iconPicked) throw new Error('icon option settings not selectable');
  await sleep(300);
  await resources.clickSave();
  await resources.waitForDialogClosed();
  token = await loginRpc();
  const iconVerify = await rpc<{ icon?: string }>(BASE_URL, 'NopAuthResource__get', { id: uiIconId }, token);
  if (iconVerify.data?.icon !== 'settings') {
    throw new Error(`icon not persisted: ${JSON.stringify(iconVerify.data)}`);
  }

  // 浏览器: 删除资源
  const uiDelId = `${TEST_ID}_ui_delete`;
  await saveResource(token, uiDelId, `E2E_UI删除_${TEST_ID}`);
  await resources.goto();
  await resources.waitForRow(uiDelId);
  await resources.rowActionWithConfirm(uiDelId, '删除');
  await resources.waitForList();
  token = await loginRpc();
  const delVerify = await rpc<{ total: number }>(
    BASE_URL,
    'NopAuthResource__findPage',
    { query: { offset: 0, limit: 10, filter: { $type: 'eq', name: 'resourceId', value: uiDelId } } },
    token,
  );
  if (delVerify.ok && delVerify.data && delVerify.data.total > 0) {
    throw new Error('deleted resource still in list');
  }

  // 清理
  token = await loginRpc();
  await cleanupTestResources(token);
}
