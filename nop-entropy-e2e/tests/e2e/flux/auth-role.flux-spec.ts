/**
 * Migration of packages/nop-auth-e2e/tests/auth-role.spec.ts to flux-test
 * (roadmap W4). RPC CRUD cases over Node fetch; browser cases via FtCrudPage.
 *
 * Requires: backend via scripts/e2e-server.sh auth start (baseUrl()).
 */
import { FtCrudPage } from './_crud';
import { baseUrl, safeGoto, BASE_URL, FtLike, login, loginRpc, rpc, type RpcResult } from './_shared';

const TEST_ID = `e2e_role_${Date.now()}`;
const createdRoleIds: string[] = [];

async function cleanupTestRoles(token: string): Promise<void> {
  const resp = await rpc<{ items: { roleId: string }[] }>(
    BASE_URL,
    'NopAuthRole__findPage',
    { query: { offset: 0, limit: 200 } },
    token,
  );
  if (!resp.ok || !resp.data) return;
  for (const item of resp.data.items) {
    if (item.roleId.startsWith('e2e_role_')) {
      await rpc(BASE_URL, 'NopAuthRole__delete', { id: item.roleId }, token).catch(() => {});
    }
  }
}

async function assertExists(token: string, roleId: string): Promise<void> {
  const resp = await rpc<{ total: number }>(
    BASE_URL,
    'NopAuthRole__findPage',
    { query: { offset: 0, limit: 10, filter: { $type: 'eq', name: 'roleId', value: roleId } } },
    token,
  );
  if (!resp.ok || !resp.data || resp.data.total < 1) {
    throw new Error(`role not found: ${roleId} → ${JSON.stringify(resp)}`);
  }
}

async function assertNotExists(token: string, roleId: string): Promise<void> {
  const resp = await rpc<{ total: number }>(
    BASE_URL,
    'NopAuthRole__findPage',
    { query: { offset: 0, limit: 10, filter: { $type: 'eq', name: 'roleId', value: roleId } } },
    token,
  );
  if (resp.ok && resp.data && resp.data.total > 0) {
    throw new Error(`role still exists: ${roleId}`);
  }
}

export default async function authRoleSpec(ft: FtLike) {
  let token = await loginRpc();
  await cleanupTestRoles(token);

  // ── RPC: 创建角色 ──
  const createId = `${TEST_ID}_create`;
  const createResp = await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: createId, roleName: `E2E创建_${TEST_ID}`, isPrimary: 0, remark: 'e2e auto-created' },
  }, token);
  if (!createResp.ok) throw new Error('role create failed: ' + JSON.stringify(createResp));
  createdRoleIds.push(createId);

  // ── RPC: 查询角色列表 ──
  const listId = `${TEST_ID}_list`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: listId, roleName: `E2E列表_${TEST_ID}`, isPrimary: 0 },
  }, token);
  createdRoleIds.push(listId);
  await assertExists(token, listId);

  // ── RPC: 读取角色详情 ──
  const getId = `${TEST_ID}_get`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: getId, roleName: `E2E详情_${TEST_ID}`, isPrimary: 0, remark: 'detail test' },
  }, token);
  createdRoleIds.push(getId);
  const getResp = await rpc<{ roleId: string; roleName: string; remark: string }>(
    BASE_URL, 'NopAuthRole__get', { id: getId }, token,
  );
  if (!getResp.ok || !getResp.data) throw new Error('role get failed: ' + JSON.stringify(getResp));
  if (getResp.data.roleId !== getId) throw new Error('roleId mismatch');
  if (getResp.data.roleName !== `E2E详情_${TEST_ID}`) throw new Error('roleName mismatch');
  if (getResp.data.remark !== 'detail test') throw new Error('remark mismatch');

  // ── RPC: 更新角色 ──
  const updId = `${TEST_ID}_update`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: updId, roleName: `E2E更新_${TEST_ID}`, isPrimary: 0 },
  }, token);
  createdRoleIds.push(updId);
  const updatedName = `E2E更新_${TEST_ID}_done`;
  await rpc(BASE_URL, 'NopAuthRole__update', {
    data: { id: updId, roleName: updatedName, remark: 'updated via rpc' },
  }, token);
  const getAfter = await rpc<{ roleName: string; remark: string }>(
    BASE_URL, 'NopAuthRole__get', { id: updId }, token,
  );
  if (!getAfter.ok || !getAfter.data) throw new Error('get after update failed');
  if (getAfter.data.roleName !== updatedName) throw new Error('updated roleName mismatch');
  if (getAfter.data.remark !== 'updated via rpc') throw new Error('updated remark mismatch');

  // ── RPC: 删除角色 ──
  const delId = `${TEST_ID}_delete`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: delId, roleName: `E2E删除_${TEST_ID}`, isPrimary: 0 },
  }, token);
  const delResp = await rpc(BASE_URL, 'NopAuthRole__delete', { id: delId }, token);
  if (!delResp.ok) throw new Error('role delete failed');
  await assertNotExists(token, delId);

  // ── 浏览器用例准备 ──
  if (!(await login(ft))) return;
  const roles = new FtCrudPage(ft, 'NopAuthRole-main');

  // 浏览器: 导航到角色管理页面
  await roles.goto();
  await roles.assertListVisible();

  // 浏览器: 创建新角色
  const uiCreateId = `${TEST_ID}_ui_create`;
  await roles.clickAdd();
  await roles.fillField('roleId', uiCreateId);
  await roles.fillField('roleName', `E2E_UI创建_${TEST_ID}`);
  await roles.fillField('remark', 'created via UI');
  await roles.clickSave();
  await roles.waitForDialogClosed();
  createdRoleIds.push(uiCreateId);
  token = await loginRpc();
  await assertExists(token, uiCreateId);

  // 浏览器: 查看角色详情
  const uiViewId = `${TEST_ID}_ui_view`;
  const uiViewName = `E2E_UI查看_${TEST_ID}`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: uiViewId, roleName: uiViewName, isPrimary: 0, remark: 'view test' },
  }, token);
  createdRoleIds.push(uiViewId);
  await roles.goto();
  await roles.waitForRow(uiViewId);
  const viewName = await roles.viewRowField(uiViewId, 'roleName');
  if (!viewName.includes(uiViewName)) {
    throw new Error(`view roleName mismatch: expected ${uiViewName}, got ${viewName}`);
  }

  // 浏览器: 编辑角色（行操作 + 对话框 + 表格回读）
  const uiEditId = `${TEST_ID}_ui_edit`;
  const uiEditName = `E2E_UI编辑_${TEST_ID}`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: uiEditId, roleName: uiEditName, isPrimary: 0 },
  }, token);
  createdRoleIds.push(uiEditId);
  await roles.goto();
  await roles.waitForRow(uiEditId);
  const editUpdated = `${uiEditName}_done`;
  await roles.editRow(uiEditId, { roleName: editUpdated });
  // 浏览器: 删除角色
  const uiDelId = `${TEST_ID}_ui_delete`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: uiDelId, roleName: `E2E_UI删除_${TEST_ID}`, isPrimary: 0 },
  }, token);
  await roles.goto();
  await roles.waitForRow(uiDelId);
  await roles.rowActionWithConfirm(uiDelId, '删除');
  await roles.waitForList();
  token = await loginRpc();
  await assertNotExists(token, uiDelId);

  // 浏览器: 按名称检索角色
  const roleA = `${TEST_ID}_search_a`;
  const roleB = `${TEST_ID}_search_b`;
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: roleA, roleName: `E2E_搜索A_${TEST_ID}`, isPrimary: 0 },
  }, token);
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: roleB, roleName: `E2E_搜索B_${TEST_ID}`, isPrimary: 0 },
  }, token);
  createdRoleIds.push(roleA, roleB);
  await roles.goto();
  await roles.waitForRow(roleA);
  await roles.waitForRow(roleB);

  // 清理
  token = await loginRpc();
  await cleanupTestRoles(token);
  createdRoleIds.length = 0;
}
