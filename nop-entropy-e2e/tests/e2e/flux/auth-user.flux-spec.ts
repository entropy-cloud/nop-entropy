/**
 * Migration of packages/nop-auth-e2e/tests/auth-user.spec.ts to flux-test
 * (roadmap W4). RPC cases over Node fetch; browser cases via FtCrudPage
 * (incl. avatar upload via ft.setInputFiles and deleted-user recover).
 *
 * Requires: backend via scripts/e2e-server.sh auth start (baseUrl()).
 */
import { FtCrudPage } from './_crud';
import { baseUrl, safeGoto, BASE_URL, FtLike, login, loginRpc, rpc, sleep } from './_shared';

const TEST_ID = `e2e_${Date.now()}`;
// in-page spec bundles cannot resolve node:path — pass the fixture by
// absolute path to ft.setInputFiles (resolved runner-side)
const AVATAR_FIXTURE =
  '/Volumes/data2/app/nop-entropy-wt/nop-entropy-master/nop-entropy-e2e/packages/nop-auth-e2e/tests/fixtures/avatar.png';

interface UserSaveInput {
  userName: string;
  nickName: string;
  password: string;
  status: number;
  userType: number;
  gender: number;
}

interface UserDetail {
  id: string;
  userName: string;
  nickName: string;
  avatar?: string;
  gender?: number;
  positionId?: string;
}

const createdUserIds: string[] = [];

async function saveUser(token: string, data: UserSaveInput): Promise<UserDetail> {
  const resp = await rpc<UserDetail>(BASE_URL, 'NopAuthUser__save', { data }, token);
  if (!resp.ok || !resp.data) throw new Error('user save failed: ' + JSON.stringify(resp));
  return resp.data;
}

async function cleanupTestUsers(token: string): Promise<void> {
  const resp = await rpc<{ items: { id: string; userName: string }[] }>(
    BASE_URL,
    'NopAuthUser__findPage',
    { query: { offset: 0, limit: 200 } },
    token,
  );
  if (!resp.ok || !resp.data) return;
  for (const item of resp.data.items) {
    if (item.userName.startsWith('e2e_')) {
      await rpc(BASE_URL, 'NopAuthUser__delete', { id: item.id }, token).catch(() => {});
    }
  }
}

function makeUserData(suffix: string, overrides?: Partial<UserSaveInput>): UserSaveInput {
  return {
    userName: `${TEST_ID}_${suffix}`,
    nickName: `E2E_${suffix}`,
    password: 'Test@1234',
    status: 1,
    userType: 1,
    gender: 1,
    ...overrides,
  };
}

export default async function authUserSpec(ft: FtLike) {
  let token = await loginRpc();
  await cleanupTestUsers(token);

  // ── RPC: 创建用户 ──
  const created = await saveUser(token, makeUserData('create'));
  if (created.userName !== `${TEST_ID}_create` || created.nickName !== 'E2E_create') {
    throw new Error('created user fields mismatch: ' + JSON.stringify(created));
  }
  if (!created.id) throw new Error('created user id missing');
  createdUserIds.push(created.id);

  // ── RPC: 查询用户列表 ──
  const findData = makeUserData('findlist');
  const findSaved = await saveUser(token, findData);
  createdUserIds.push(findSaved.id);
  const listResp = await rpc<{ total: number; items: { userName: string }[] }>(
    BASE_URL,
    'NopAuthUser__findPage',
    { query: { filter: { $type: 'eq', name: 'userName', value: findData.userName } } },
    token,
  );
  if (!listResp.ok || !listResp.data || listResp.data.total < 1) {
    throw new Error('findPage did not return the user');
  }

  // ── RPC: 读取用户详情（不经通用 CRUD 写 email/phone：W12 拦截仅放行 admin） ──
  const detailData = makeUserData('getdetail');
  const detailSaved = await saveUser(token, detailData);
  createdUserIds.push(detailSaved.id);
  const detail = await rpc<UserDetail>(BASE_URL, 'NopAuthUser__get', { id: detailSaved.id }, token);
  if (!detail.ok || !detail.data) throw new Error('get user failed');
  if (detail.data.userName !== detailData.userName) throw new Error('userName mismatch');

  // ── RPC: 更新用户 ──
  const updData = makeUserData('update');
  const updSaved = await saveUser(token, updData);
  createdUserIds.push(updSaved.id);
  const updatedNickName = `E2E已更新_${TEST_ID}`;
  await rpc(BASE_URL, 'NopAuthUser__update', {
    data: { id: updSaved.id, nickName: updatedNickName },
  }, token);
  const verifyUpd = await rpc<UserDetail>(BASE_URL, 'NopAuthUser__get', { id: updSaved.id }, token);
  if (verifyUpd.data?.nickName !== updatedNickName) throw new Error('nickName not updated');

  // ── RPC: 删除用户 ──
  const delData = makeUserData('delete');
  const delSaved = await saveUser(token, delData);
  await rpc(BASE_URL, 'NopAuthUser__delete', { id: delSaved.id }, token);
  const verifyDel = await rpc(BASE_URL, 'NopAuthUser__get', { id: delSaved.id }, token);
  if (verifyDel.ok) throw new Error('deleted user still readable');

  // ── 浏览器用例 ──
  if (!(await login(ft))) return;
  const users = new FtCrudPage(ft, 'NopAuthUser-main');

  // 浏览器: 导航到用户管理页面
  await users.goto();
  await users.assertListVisible();

  // 浏览器: 创建新用户（含密码确认字段）
  const uiCreate = makeUserData('uicreate');
  await users.clickAdd();
  await users.fillField('userName', uiCreate.userName);
  await users.fillField('nickName', uiCreate.nickName);
  await users.fillField('password', uiCreate.password);
  await users.fillField('__password2', uiCreate.password);
  await users.clickSave();
  await users.waitForDialogClosed();
  await users.searchField('userName', uiCreate.userName);
  await users.waitForRow(uiCreate.userName);
  token = await loginRpc();
  const uiCreated = await rpc<{ items: { id: string }[] }>(
    BASE_URL,
    'NopAuthUser__findPage',
    { query: { filter: { $type: 'eq', name: 'userName', value: uiCreate.userName } } },
    token,
  );
  if (uiCreated.data?.items?.[0]?.id) createdUserIds.push(uiCreated.data.items[0].id);

  // 浏览器: 查看用户详情
  const uiView = makeUserData('uiview');
  const uiViewSaved = await saveUser(token, uiView);
  createdUserIds.push(uiViewSaved.id);
  await users.goto();
  await users.searchField('userName', uiView.userName);
  await users.waitForRow(uiView.userName);
  const viewUserName = await users.viewRowField(uiView.userName, 'userName');
  const viewNickName = await users.viewRowField(uiView.userName, 'nickName');
  if (viewUserName !== uiView.userName) throw new Error(`view userName mismatch: ${viewUserName}`);
  if (!viewNickName.includes(uiView.nickName)) throw new Error(`view nickName mismatch: ${viewNickName}`);

  // 浏览器: 编辑用户
  const uiEdit = makeUserData('uiedit');
  const uiEditSaved = await saveUser(token, uiEdit);
  createdUserIds.push(uiEditSaved.id);
  await users.goto();
  await users.searchField('userName', uiEdit.userName);
  await users.waitForRow(uiEdit.userName);
  const editNick = `E2E编辑后_${TEST_ID}`;
  await users.editRow(uiEdit.userName, { nickName: editNick });
  await users.searchField('userName', uiEdit.userName);
  const tableNick = await users.readTableField(uiEdit.userName, 'nickName');
  if (tableNick !== editNick) throw new Error(`table nickName after edit: ${tableNick}`);

  // 浏览器: 删除用户
  const uiDel = makeUserData('uidelete');
  const uiDelSaved = await saveUser(token, uiDel);
  createdUserIds.push(uiDelSaved.id);
  await users.goto();
  await users.searchField('userName', uiDel.userName);
  await users.waitForRow(uiDel.userName);
  await users.rowActionWithConfirm(uiDel.userName, '删除');
  await users.waitForList();
  const idx = createdUserIds.indexOf(uiDelSaved.id);
  if (idx >= 0) createdUserIds.splice(idx, 1);
  await users.searchField('userName', uiDel.userName);
  const delRows = await users.waitForRow(uiDel.userName, 5_000).then(() => true).catch(() => false);
  if (delRows) throw new Error('deleted user row still present');

  // 浏览器: 按用户名检索用户
  const searchA = makeUserData('searchA');
  const searchB = makeUserData('searchB');
  createdUserIds.push((await saveUser(token, searchA)).id, (await saveUser(token, searchB)).id);
  await users.goto();
  await users.searchField('userName', searchA.userName);
  await users.waitForRow(searchA.userName);
  await users.searchField('userName', searchB.userName);
  await users.waitForRow(searchB.userName);

  // 浏览器: 上传用户头像（uploadAction + __uploadFileRef multipart）
  const uiAvatar = makeUserData('uiavatar');
  const uiAvatarSaved = await saveUser(token, uiAvatar);
  createdUserIds.push(uiAvatarSaved.id);
  await users.goto();
  await users.searchField('userName', uiAvatar.userName);
  await users.waitForRow(uiAvatar.userName);
  await users.editRowOpen(uiAvatar.userName);
  await ft.setInputFiles('[data-field="avatar"] input[type="file"]', [AVATAR_FIXTURE]);
  await users.clickSave();
  await users.waitForDialogClosed();
  token = await loginRpc();
  const avatarVerify = await rpc<UserDetail>(BASE_URL, 'NopAuthUser__get', { id: uiAvatarSaved.id }, token);
  if (!avatarVerify.ok || !avatarVerify.data?.avatar) throw new Error('avatar not uploaded');

  // 浏览器: 下拉字段选择并回读（gender=2）
  const uiSelect = makeUserData('uiselect', { gender: 2 });
  await users.goto();
  await users.clickAdd();
  await users.fillField('userName', uiSelect.userName);
  await users.fillField('nickName', uiSelect.nickName);
  await users.fillField('password', uiSelect.password);
  await users.fillField('__password2', uiSelect.password);
  await users.selectOption('gender', '女');
  await users.clickSave();
  await users.waitForDialogClosed();
  token = await loginRpc();
  const selList = await rpc<{ items: { id: string }[] }>(
    BASE_URL,
    'NopAuthUser__findPage',
    { query: { filter: { $type: 'eq', name: 'userName', value: uiSelect.userName } } },
    token,
  );
  if (!selList.ok || !selList.data?.items?.[0]?.id) throw new Error('uiSelect user not found');
  const selId = selList.data.items[0].id;
  createdUserIds.push(selId);
  const selVerify = await rpc<UserDetail>(BASE_URL, 'NopAuthUser__get', { id: selId }, token);
  if (selVerify.data?.gender !== 2) throw new Error(`gender mismatch: ${selVerify.data?.gender}`);

  // 浏览器: 弹窗选择职务（picker selection + dispProp 回显 + RPC 持久化验证）
  const positionName = `E2E岗位_${TEST_ID}`;
  const posResp = await rpc<{ positionId: string }>(
    BASE_URL,
    'NopAuthPosition__save',
    { data: { name: positionName } },
    token,
  );
  if (!posResp.ok || !posResp.data) throw new Error('position save failed: ' + JSON.stringify(posResp));
  const positionId = posResp.data.positionId;
  const uiPicker = makeUserData('uipicker');
  const uiPickerSaved = await saveUser(token, uiPicker);
  createdUserIds.push(uiPickerSaved.id);
  await users.goto();
  await users.searchField('userName', uiPicker.userName);
  await users.waitForRow(uiPicker.userName);
  await users.editRowOpen(uiPicker.userName);
  // 职务在"扩展信息"标签页内
  await ft.evaluate(
    `(function(){
      const dialog=document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]');
      const tabs=Array.from(dialog.querySelectorAll('[data-slot="tabs-trigger"],[role="tab"]'));
      const t=tabs.find(x=>(x.textContent||'').includes('扩展信息'));
      if(t)t.click();
    })()`,
  );
  await sleep(500);
  // picker 字段触发后，在弹窗表格中点选岗位行并确认
  await ft.evaluate(
    `(function(){
      const dialog=document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]');
      const field=dialog.querySelector('[data-field="positionId"]');
      if(!field)throw new Error('positionId field not found');
      const trigger=field.querySelector('button,[data-slot="input-group"],[role="combobox"]');
      (trigger||field).click();
    })()`,
  );
  await sleep(1000);
  const pickedPosition = await retryEvalTrue(
    ft,
    `(function(){
      const cells=Array.from(document.querySelectorAll('tbody tr, [data-slot="table-body"] tr'));
      const row=cells.find(r=>(r.textContent||'').includes(${JSON.stringify(positionName)}));
      if(!row)return false;
      const sel=row.querySelector('input[type="checkbox"],[data-slot="table-select-column"] input,[role="checkbox"]');
      if(sel){sel.click();return true;}
      row.click();
      return true;
    })()`,
    8_000,
  );
  if (!pickedPosition) throw new Error('picker row not selectable: ' + positionName);
  // 确认 picker（confirm 按钮）
  await ft.evaluate(
    `(function(){
      const btns=Array.from(document.querySelectorAll('button')).filter(b=>b.offsetParent!==null);
      const btn=btns.find(b=>/^(确认|确定|OK)$/.test((b.textContent||'').trim()));
      if(btn)btn.click();
    })()`,
  );
  await sleep(800);
  // 编辑时已选项应显示 dispProp（岗位名），而非原始 id
  const disp = await ft.evaluate<string>(
    `(function(){
      const dialog=document.querySelector('[data-slot="dialog-surface"],[data-slot="dialog-content"]');
      const field=dialog&&dialog.querySelector('[data-field="positionId"]');
      return field?(field.textContent||'').trim():'';
    })()`,
  );
  if (!disp.includes(positionName)) throw new Error(`picker dispProp mismatch: ${disp}`);
  await users.clickSave();
  await users.waitForDialogClosed();
  token = await loginRpc();
  const pickerVerify = await rpc<UserDetail>(BASE_URL, 'NopAuthUser__get', { id: uiPickerSaved.id }, token);
  if (pickerVerify.data?.positionId !== positionId) {
    throw new Error(`positionId not persisted: ${JSON.stringify(pickerVerify.data)}`);
  }
  await rpc(BASE_URL, 'NopAuthPosition__delete', { id: positionId }, token).catch(() => {});

  // 浏览器: 恢复已删除用户
  const uiRecover = makeUserData('uirecover');
  const uiRecoverSaved = await saveUser(token, uiRecover);
  createdUserIds.push(uiRecoverSaved.id);
  await rpc(BASE_URL, 'NopAuthUser__delete', { id: uiRecoverSaved.id }, token);
  await users.goto();
  await safeGoto(ft, baseUrl() + '/#/pages/NopAuthUser/deleted');
  await users.waitForList();
  await users.waitForRow(uiRecover.userName);
  await users.rowActionWithConfirm(uiRecover.userName, '恢复|Recover');
  await sleep(1500);
  token = await loginRpc();
  const recoverVerify = await rpc(BASE_URL, 'NopAuthUser__get', { id: uiRecoverSaved.id }, token);
  if (!recoverVerify.ok) throw new Error('deleted user not recovered');

  // 清理
  token = await loginRpc();
  await cleanupTestUsers(token);
  createdUserIds.length = 0;
}
