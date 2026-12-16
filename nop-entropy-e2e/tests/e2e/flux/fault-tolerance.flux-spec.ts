/**
 * Migration of packages/nop-job-e2e/tests/fault-tolerance.spec.ts to flux-test
 * (roadmap W4). Pure RPC cases — Node fetch only, no browser.
 *
 * Requires: backend via scripts/e2e-server.sh job start (override BASE_URL).
 */
import { baseUrl, safeGoto, settle, BASE_URL, FtLike, loginRpc, rpc, sleep } from './_shared';

const E2E_JOB_PREFIX = 'e2e_fault_';

const SCHEDULE_STATUS_DISABLED = 0;
const SCHEDULE_STATUS_ENABLED = 10;

const FIRE_STATUS_SUCCESS = 30;
const FIRE_STATUS_FAILED = 40;
const FIRE_STATUS_TIMEOUT = 50;

const TASK_STATUS_SUCCESS = 30;
const TASK_STATUS_FAILED = 40;

interface ScheduleItem {
  id: string;
  jobScheduleId: string;
  jobName: string;
  scheduleStatus: number;
  retryPolicyId: string | null;
  namespaceId: string | null;
  groupId: string | null;
}

interface FireItem {
  jobFireId: string;
  jobName: string;
  fireStatus: number;
  jobScheduleId: string;
  errorCode: string | null;
  errorMessage: string | null;
  durationMs: number | null;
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

const createdScheduleIds: string[] = [];

// 轮询到 fire 进入终态（>= SUCCESS：30/40/50/60）。RUNNING(20) 阶段 invoker 已返回
// 但完成处理器要等下个扫描周期才落终态（dev 环境 ~15-20s）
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

export default async function faultToleranceSpec(ft: FtLike) {
  // in-page fetch needs a same-origin document first
  await settle();
  await safeGoto(ft, baseUrl() + '/#/auth/login');
  let token = await loginRpc();
  await cleanupTestSchedules(token);

  // Phase 1: 集群 HA - Schedule 按 partitionIndex 正确创建
  const partitionJob = `${E2E_JOB_PREFIX}partition_${Date.now()}`;
  const partitionResp = await rpc<ScheduleItem>(BASE_URL, 'NopJobSchedule__save', {
    data: {
      jobName: partitionJob,
      displayName: 'E2E Partition Test',
      executorKind: 'test',
      triggerType: 4,
      scheduleStatus: SCHEDULE_STATUS_DISABLED,
      blockStrategy: 1,
      partitionIndex: 5,
    },
  }, token);
  if (!partitionResp.ok || !partitionResp.data?.id) {
    throw new Error('partition schedule save failed: ' + JSON.stringify(partitionResp));
  }
  createdScheduleIds.push(partitionResp.data.id);
  const partitionFind = await rpc<FindPageResult<ScheduleItem>>(
    BASE_URL,
    'NopJobSchedule__findPage',
    { query: { offset: 0, limit: 1, filter: { $type: 'eq', name: 'jobName', value: partitionJob } } },
    token,
  );
  if (!partitionFind.ok || !partitionFind.data || partitionFind.data.total < 1) {
    throw new Error('partition schedule not found after save');
  }

  // Phase 2: retryPolicyId 可设置到 Schedule
  const retryJob = `${E2E_JOB_PREFIX}retry_${Date.now()}`;
  const retryResp = await rpc<ScheduleItem>(BASE_URL, 'NopJobSchedule__save', {
    data: {
      jobName: retryJob,
      displayName: 'E2E Retry Policy Test',
      executorKind: 'test',
      triggerType: 4,
      scheduleStatus: SCHEDULE_STATUS_DISABLED,
      blockStrategy: 1,
      partitionIndex: 0,
      retryPolicyId: 'test-retry-policy',
    },
  }, token);
  if (!retryResp.ok || !retryResp.data?.id) {
    throw new Error('retry schedule save failed: ' + JSON.stringify(retryResp));
  }
  createdScheduleIds.push(retryResp.data.id);
  const retryFind = await rpc<FindPageResult<ScheduleItem>>(
    BASE_URL,
    'NopJobSchedule__findPage',
    { query: { offset: 0, limit: 1, filter: { $type: 'eq', name: 'jobName', value: retryJob } } },
    token,
  );
  if (!retryFind.ok || !retryFind.data || retryFind.data.total < 1) {
    throw new Error('retry schedule not found after save');
  }
  if (retryFind.data.items[0].retryPolicyId !== 'test-retry-policy') {
    throw new Error(`retryPolicyId mismatch: ${retryFind.data.items[0].retryPolicyId}`);
  }

  // Phase 5: Fire 失败时触发告警（验证 fire error 字段）。
  // rpc invoker 缺 jobParams.serviceName → fire 期 ERR_RPC_INVOKER_MISSING_PARAM
  const alarmJob = `${E2E_JOB_PREFIX}alarm_${Date.now()}`;
  const alarmResp = await rpc<ScheduleItem>(BASE_URL, 'NopJobSchedule__save', {
    data: {
      jobName: alarmJob,
      displayName: 'E2E Alarm Test',
      executorKind: 'rpc',
      triggerType: 4,
      scheduleStatus: SCHEDULE_STATUS_ENABLED,
      blockStrategy: 1,
      partitionIndex: 0,
      timeoutSeconds: 5,
    },
  }, token);
  if (!alarmResp.ok || !alarmResp.data?.id) {
    throw new Error('alarm schedule save failed: ' + JSON.stringify(alarmResp));
  }
  createdScheduleIds.push(alarmResp.data.id);
  await rpc(BASE_URL, 'NopJobSchedule__triggerNow', { id: alarmResp.data.id, overrideParams: {} }, token);
  const alarmFire = await pollUntilFireTerminal(token, alarmResp.data.jobScheduleId);
  if (!alarmFire) throw new Error('alarm fire never reached terminal state');
  if (alarmFire.fireStatus === FIRE_STATUS_FAILED || alarmFire.fireStatus === FIRE_STATUS_TIMEOUT) {
    if (!alarmFire.errorCode) throw new Error('failed fire has no errorCode');
  }

  // 完整生命周期
  const fullJob = `${E2E_JOB_PREFIX}full_${Date.now()}`;
  const fullResp = await rpc<ScheduleItem>(BASE_URL, 'NopJobSchedule__save', {
    data: {
      jobName: fullJob,
      displayName: 'E2E Full Lifecycle',
      executorKind: 'test',
      triggerType: 4,
      scheduleStatus: SCHEDULE_STATUS_ENABLED,
      blockStrategy: 1,
      partitionIndex: 0,
      retryPolicyId: null,
      namespaceId: 'default',
      groupId: 'e2e-test',
    },
  }, token);
  if (!fullResp.ok || !fullResp.data) {
    throw new Error('full lifecycle save failed: ' + JSON.stringify(fullResp));
  }
  const fullSchedule = fullResp.data;
  createdScheduleIds.push(fullSchedule.id);
  if (fullSchedule.namespaceId !== 'default') throw new Error('namespaceId mismatch');
  if (fullSchedule.groupId !== 'e2e-test') throw new Error('groupId mismatch');

  await rpc(BASE_URL, 'NopJobSchedule__triggerNow', { id: fullSchedule.id, overrideParams: {} }, token);
  const fullFire = await pollUntilFireTerminal(token, fullSchedule.jobScheduleId);
  if (!fullFire) throw new Error('full lifecycle fire never reached terminal state');
  if (fullFire.fireStatus !== FIRE_STATUS_SUCCESS && fullFire.fireStatus !== FIRE_STATUS_FAILED) {
    throw new Error(`unexpected fire terminal status: ${fullFire.fireStatus}`);
  }

  const taskResp = await rpc<FindPageResult<TaskItem>>(
    BASE_URL,
    'NopJobTask__findPage',
    {
      query: {
        offset: 0, limit: 10,
        filter: { $type: 'eq', name: 'jobFireId', value: fullFire.jobFireId },
      },
    },
    token,
  );
  if (!taskResp.ok || !taskResp.data) throw new Error('task findPage failed');
  if (taskResp.data.total > 0) {
    const st = taskResp.data.items[0].taskStatus;
    if (st !== TASK_STATUS_SUCCESS && st !== TASK_STATUS_FAILED) {
      throw new Error(`unexpected task status: ${st}`);
    }
  }

  const disableResp = await rpc(BASE_URL, 'NopJobSchedule__update', {
    data: { id: fullSchedule.id, scheduleStatus: SCHEDULE_STATUS_DISABLED },
  }, token);
  if (!disableResp.ok) throw new Error('disable schedule failed');

  // 清理
  token = await loginRpc();
  for (const id of createdScheduleIds) {
    await rpc(BASE_URL, 'NopJobSchedule__delete', { id }, token).catch(() => {});
  }
  createdScheduleIds.length = 0;
}
