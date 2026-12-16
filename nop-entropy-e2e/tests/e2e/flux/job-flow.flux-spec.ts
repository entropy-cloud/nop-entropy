/**
 * Migration of packages/nop-job-e2e/tests/job-flow.spec.ts to flux-test
 * (roadmap W4). Full schedule lifecycle via FtCrudPage + perm seeding via RPC.
 *
 * Requires: backend via scripts/e2e-server.sh job start (override BASE_URL).
 */
import { FtCrudPage } from './_crud';
import { baseUrl, safeGoto, BASE_URL, FtLike, login, loginRpc, rpc, sleep } from './_shared';

const E2E_JOB_PREFIX = 'e2e_job_';
const TEST_ID = `${E2E_JOB_PREFIX}${Date.now()}`;

const FIRE_STATUS_SUCCESS = 30;
const FIRE_STATUS_FAILED = 40;

interface ScheduleItem {
  id: string;
  jobScheduleId: string;
  jobName: string;
}
interface FireItem {
  jobFireId: string;
  jobName: string;
  fireStatus: number;
  jobScheduleId: string;
}
interface TaskItem {
  jobTaskId: string;
  jobFireId: string;
  taskStatus: number;
}
interface FindPageResult<T> {
  total: number;
  items: T[];
}

const E2E_ROLE_ID = 'e2e-admin';
const SCHEDULE_PERMISSIONS = [
  'NopJobSchedule:query',
  'NopJobSchedule:mutation',
  'NopJobSchedule:triggerNow',
  'NopJobSchedule:enableSchedule',
  'NopJobSchedule:disableSchedule',
  'NopJobSchedule:pauseSchedule',
  'NopJobSchedule:resumeSchedule',
  'NopJobSchedule:archiveSchedule',
];

// 权限播种链（等价 perm-seed.ts，均经 RPC 幂等）：必须先于页面首次加载
async function seedE2ePermissions(token: string, warmupPages: string[]): Promise<void> {
  await rpc(BASE_URL, 'NopAuthSite__save', {
    data: { siteId: 'main', displayName: 'Main', orderNo: 0, status: 1 },
  }, token);
  await rpc(BASE_URL, 'NopAuthRole__save', {
    data: { roleId: E2E_ROLE_ID, roleName: 'E2E Admin', isPrimary: 0 },
  }, token);
  await rpc(BASE_URL, 'NopAuthResource__save', {
    data: {
      resourceId: 'test-orm-nop-job', resourceType: 'TOPM', siteId: 'main',
      displayName: '测试nop-job', orderNo: 10000, status: 1,
    },
  }, token);
  for (const perm of SCHEDULE_PERMISSIONS) {
    const entityId = perm.split(':')[0];
    await rpc(BASE_URL, 'NopAuthResource__save', {
      data: {
        resourceId: `${entityId}-main`, resourceType: 'SUBM', siteId: 'main',
        parentId: 'test-orm-nop-job', displayName: entityId, orderNo: 0, status: 1,
      },
    }, token);
    const resourceId = `FNPT:${perm}`;
    await rpc(BASE_URL, 'NopAuthResource__save', {
      data: {
        resourceId, resourceType: 'FNPT', siteId: 'main',
        parentId: `${entityId}-main`, displayName: perm, orderNo: 0, status: 1,
      },
    }, token);
    await rpc(BASE_URL, 'NopAuthRoleResource__save', {
      data: { roleId: E2E_ROLE_ID, resourceId },
    }, token);
  }
  const userResp = await rpc<{ items: { userId: string }[] }>(
    BASE_URL,
    'NopAuthUser__findPage',
    { query: { offset: 0, limit: 1, filter: { $type: 'eq', name: 'userName', value: 'nop' } } },
    token,
  );
  const userId = userResp.data?.items?.[0]?.userId;
  if (userId) {
    await rpc(BASE_URL, 'NopAuthUserRole__save', { data: { userId, roleId: E2E_ROLE_ID } }, token);
  }
  // 等 site-map 缓存（cache-timeout=1s）过期并重建；预热页面冻结授权快照
  await sleep(1500);
  await rpc(BASE_URL, 'SiteMapApi__getSiteMap', { includeFunctionPoints: true }, token);
  for (const path of warmupPages) {
    await rpc(BASE_URL, 'PageProvider__getPage', { path }, token);
  }
}

async function findSchedule(token: string, jobName: string): Promise<ScheduleItem | undefined> {
  const resp = await rpc<FindPageResult<ScheduleItem>>(
    BASE_URL,
    'NopJobSchedule__findPage',
    { query: { offset: 0, limit: 10, filter: { $type: 'eq', name: 'jobName', value: jobName } } },
    token,
  );
  return resp.ok && resp.data && resp.data.total > 0 ? resp.data.items[0] : undefined;
}

async function cleanupTestSchedules(token: string): Promise<void> {
  const resp = await rpc<FindPageResult<{ id: string; jobName: string }>>(
    BASE_URL,
    'NopJobSchedule__findPage',
    { query: { offset: 0, limit: 200 } },
    token,
  );
  if (!resp.ok || !resp.data) return;
  for (const item of resp.data.items) {
    if (item.jobName.startsWith(E2E_JOB_PREFIX)) {
      await rpc(BASE_URL, 'NopJobSchedule__delete', { id: item.id }, token).catch(() => {});
    }
  }
}

async function pollUntilFireTerminal(token: string, jobScheduleId: string): Promise<FireItem | null> {
  for (let i = 0; i < 30; i++) {
    const resp = await rpc<FindPageResult<FireItem>>(
      BASE_URL,
      'NopJobFire__findPage',
      {
        query: {
          offset: 0, limit: 10,
          filter: { $type: 'eq', name: 'jobScheduleId', value: jobScheduleId },
        },
      },
      token,
    );
    if (resp.ok && resp.data && resp.data.total > 0) {
      const fire = resp.data.items[0];
      if (fire.fireStatus >= FIRE_STATUS_SUCCESS) return fire;
    }
    await sleep(1500);
  }
  return null;
}

/** 在调度页新建调度（字典选项偶发加载失败 → 关窗重开重试，等价 SchedulePO.createSchedule）。 */
async function createSchedule(
  schedule: FtCrudPage,
  data: { jobName: string; displayName: string },
): Promise<void> {
  let lastError: unknown;
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      await schedule.clickAdd();
      await schedule.fillField('jobName', data.jobName);
      await schedule.fillField('displayName', data.displayName);
      await schedule.selectOption('executorKind', 'test');
      await schedule.selectOption('triggerType', '4');
      await schedule.fillField('partitionIndex', '0');
      await schedule.selectOption('scheduleStatus', '0');
      await schedule.selectOption('blockStrategy', '1');
      await schedule.clickSave();
      await schedule.waitForDialogClosed();
      return;
    } catch (e) {
      lastError = e;
      const msg = e instanceof Error ? e.message : String(e);
      if (!/组合框选择失败|加载选项失败|combobox option not selectable/.test(msg)) throw e;
      await sleep(500);
    }
  }
  throw lastError;
}

export default async function jobFlowSpec(ft: FtLike) {
  let token = await loginRpc();
  await seedE2ePermissions(token, ['/nop/job/pages/NopJobSchedule/main.page.yaml']);
  await cleanupTestSchedules(token);

  if (!(await login(ft))) return;
  const schedulePage = new FtCrudPage(ft, 'NopJobSchedule-main');

  // ── 完整流程: 新建调度 → 启用 → 触发 → 查看批次 → 查看任务 ──
  const jobName = `${TEST_ID}_lifecycle`;
  await schedulePage.goto();
  await createSchedule(schedulePage, { jobName, displayName: 'E2E生命周期测试' });

  await schedulePage.deepFindRow(jobName, '作业名');
  const rowCount = await schedulePage.getRowCount();
  if (rowCount < 1) throw new Error('schedule row not visible after create');

  await schedulePage.rowActionWithConfirm(jobName, '启用调度');
  await schedulePage.rowActionWithConfirm(jobName, '立即触发');

  token = await loginRpc();
  const schedule = await findSchedule(token, jobName);
  if (!schedule) throw new Error('schedule not found via RPC after UI create');

  const fire = await pollUntilFireTerminal(token, schedule.jobScheduleId);
  if (!fire) throw new Error('fire never reached terminal state');
  if (fire.fireStatus !== FIRE_STATUS_SUCCESS && fire.fireStatus !== FIRE_STATUS_FAILED) {
    throw new Error(`unexpected fire terminal status: ${fire.fireStatus}`);
  }

  // 浏览器: fire 页面定位行并打开详情，验证 fireStatus_label 与后端终态一致
  const firePage = new FtCrudPage(ft, 'NopJobFire-main');
  await firePage.goto();
  await firePage.deepFindRow(jobName, '作业名');
  const fireRowCount = await firePage.getRowCount();
  if (fireRowCount < 1) throw new Error('fire page has no rows');
  const fireStatusView = await firePage.viewRowField(jobName, 'fireStatus_label');
  if (!fireStatusView.includes(String(fire.fireStatus))) {
    throw new Error(`fire view status mismatch: expected ${fire.fireStatus}, got ${fireStatusView}`);
  }

  const taskListResp = await rpc<FindPageResult<TaskItem>>(
    BASE_URL,
    'NopJobTask__findPage',
    {
      query: {
        offset: 0, limit: 10,
        filter: { $type: 'eq', name: 'jobFireId', value: fire.jobFireId },
      },
    },
    token,
  );
  if (taskListResp.ok && taskListResp.data && taskListResp.data.total > 0) {
    const task = taskListResp.data.items[0];
    const taskPage = new FtCrudPage(ft, 'NopJobTask-main');
    await taskPage.goto();
    await taskPage.deepFindRow(fire.jobFireId);
    const taskRowCount = await taskPage.getRowCount();
    if (taskRowCount < 1) throw new Error('task page has no rows');
    const taskStatusView = await taskPage.viewRowField(fire.jobFireId, 'taskStatus_label');
    if (!taskStatusView) throw new Error('task view taskStatus_label empty');
  }

  // ── 状态切换: 已禁用 → 已启用 → 已暂停 → 已启用 → 已禁用 ──
  const statusJob = `${TEST_ID}_status`;
  await schedulePage.goto();
  await createSchedule(schedulePage, { jobName: statusJob, displayName: 'E2E状态切换' });
  await schedulePage.deepFindRow(statusJob, '作业名');

  token = await loginRpc();
  const statusSchedule = await findSchedule(token, statusJob);
  if (statusSchedule) { /* 记录清理目标 */ }

  await schedulePage.rowActionWithConfirm(statusJob, '启用调度');
  await schedulePage.rowActionWithConfirm(statusJob, '暂停调度');
  await schedulePage.rowActionWithConfirm(statusJob, '恢复调度');
  await schedulePage.rowActionWithConfirm(statusJob, '禁用调度');

  // 清理
  token = await loginRpc();
  await cleanupTestSchedules(token);
}
