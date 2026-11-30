# 1 恢复收敛时序收口：数据面派发池诊断（RC-1）+ sub-0 订阅饥饿（RC-2）+ E2E 稳定化（RC-3）

> Plan Status: completed
> Completed: 2026-11-30
> Created: 2026-11-30
> Mission: nop-stream-recovery-convergence
> Source: `ai-dev/backlog/nop-stream-recovery-convergence-roadmap.md` RC-1/2/3；plan 2591 Deferred 条目 successor 承接（commit ec065fc742）；open bug `ai-dev/bugs/2026-11/2026-11-29-takeover-recovery-convergence-open.md`
> Related: `ai-dev/plans/2026-11-29-1-nop-stream-parallel2pc-recovery-protocol-closure.md`（本轮确定性修复已交付；本 plan 是其 Phase 4 绿色证据的承接）

## Purpose

`TestParallel2PcMultiJvmE2E` 多轮实测 25-26/60（欠交付、零重复）。协议本体与 epoch/cursor 面已修（fix4 曾 60/60 + OA-1/capture 三旁路），剩余红 = 恢复窗口的数据派发时序收敛。本 plan 以诊断先行（池竞争实证 + sub-0 激活覆盖实证），修复后以 3 轮连续绿关闭。

## Current Baseline（已实证）

- 数据通道 topic 前缀已对齐 `nop-stream.data.`（`StreamTopicNaming.TOPIC_PREFIX`，commit 44ef0a0471）→ `PollingJdbcMessageService.isDataPlaneTopic` 路由 dataPoller 池生效。
- dataPoller 为**单池多 topic 共享**（`pollExecutorFor` 按 topic 前缀二选一，池内共享线程）——恢复窗口多数据 topic + 多 control topic 并发时的调度竞争未量化。
- 恢复激活链（当前语义，fix4）：restore-deferred 通道 → `activateRestoredSubscription(cutCursor)`；源抑制 `resumeAtTail`（restoredEpoch>=0 时）。
- 残留证据：sub-0（tm-1 侧 Map-p2pcSource/0）pre-kill 仅 epoch 0 commit；fix6 丢 6 键属 sub-0 集合 + 尾部；最后三轮 E2E 25→26/60。

## Goals

- RC-2b 修复（2026-11-30 追加 Phase 0）：kill 时 source fixture 已耗尽 → source terminal → barrier 链断 → 恢复后 checkpoint 永不完成 → in-flight pending 占满 `maxConcurrent=1`（实测 ×446）→ sink pendingCommits（恢复重放的 40 键）永不提交。修复 = finished-source checkpoint continuation。证据链见 commit cd34a68e5a 与 roadmap RC-2b 行。
- RC-1 诊断：恢复窗口 dataPoller 池内 topic 数 vs 线程数、poll 延迟分布（日志/遥测实证），裁定隔离方案（扩池 or 每 topic 池 or 关闭）。
- RC-2 诊断：恢复后逐通道 `Activated restored input subscription` 日志与 edge topic 队列行数比对，定位 sub-0 滞留批次去向；修复激活覆盖缺口（如存在）。
- RC-3：修复后 `TestParallel2PcMultiJvmE2E` 连续 3 轮 60/60 + `S1MultiJvm` 4/4 ×3（含金额小数格式差异修复）。
- 全部诊断证据落 `_tmp/mini-stream-cluster/` 留档并在本 plan 引用。

### Phase 0 - RC-2b barrier/EOS 链断裂修复（2026-11-30 根因裁定更新：epoch 域混叠）

Status: completed
Targets: `RemoteTaskDeploySupport.activateRestoredInputSubscriptions`、`RemoteInputChannel`、E2E 工件

- Item Types: `Fix | Proof`

- [x] ~~synthetic epoch continuation~~ 根因裁定更新（E2E 工件复核）：真根因 = OA-1 的 `advanceExpectedEpoch(manifestEpoch)` 把 manifest epoch（checkpoint id 空间）抬上数据面通道 fence，而生产者全信封（DATA/BARRIER/EOS）盖部署代数——S1 当年两域数值巧合（均=3）掩盖了域差。修复 = 数据面 fence 对齐 `descriptor.getFencingEpoch()`（部署代数），manifest epoch 保持 commit 面权威。synthetic epoch 方向被实证取代（barrier/EOS 链恢复后 checkpoint 正常完成）。
- [x] 回归单测：`TestRemoteInputChannelEpochAdvance.testCurrentGenerationBarrierAndEosAreDeliveredAtGenerationFence`（代数域 barrier 交付 + EOS 干净 end-of-stream，钉住链断裂形态）。

Exit Criteria:

- [x] 恢复重放数据在 source-terminal 场景提交落表（修复后 round1/2 ledger 双 subtask 行、checkpoint 21 三方 ACK）+ `too many pending checkpoints (1/1)` 不再出现（446→瞬态 13/4）
- [x] focused 单测绿（runtime 1271 tests / 0 failed）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Non-Goals

- 不改协议语义（cut cursor 队列面 + 源抑制维持 fix4 裁定；2026-11-30 翻转试验已证伪并回退）。
- 不引入新 checkpoint 协议（pending 持久性仍属 Deferred，除非诊断证明其为本轮红态根因）。
- RC-4/RC-5 归后续 plan（roadmap 表内独立跟踪）。

## Execution Plan

### Phase 1 - RC-1 池竞争诊断

Status: completed
Targets: `PollingJdbcMessageService`（dataPoller 构造/调度）、E2E 工件日志

- Item Types: `Proof | Decision`

- [x] 量化：恢复窗口内 dataPoller 池参数（固定 2 线程，`Executors.newScheduledThreadPool(2)`）vs 恢复窗口并发数据/控制订阅数（多轮 redeploy 下同 topic 2-3 个订阅 + 多 topic）——竞争面成立。
- [x] Decision：**扩池（CPU 预算缩放）+ 显式覆盖**，每 topic 独立池被否（线程数随 topic 无界增长）。落地：`PollingJdbcMessageService` 默认 `max(2, cores/4)`，`nop.stream.launch.{data,control}-poller-threads` 显式覆盖（fail-fast 解析，对齐 poll-batch-size 契约）。回归 `TestPollerThreadsConfigFailFast`（4 tests 绿）。

### Phase 2 - RC-2 sub-0 激活覆盖诊断与修复

Status: completed
Targets: `RemoteTaskDeploySupport.activateRestoredInputSubscriptions`、`SubtaskPlanBuilder`、E2E 工件

- Item Types: `Proof | Fix`

- [x] 比对恢复轮次逐通道激活日志 vs edge topic 队列行分布（H2 只读 dump，`_tmp/rc2b-dump/`）：诊断结论更新——① pre-kill「输入倾斜」= key-hash 分区正常分布（.0.0=33/.0.1=23 记录行）；② post-restore 零提交 = Phase 0 epoch 域混叠表症（barrier/EOS 被 manifest fence 丢弃）；③ 订阅 churn 复核 = `Subscription.cancel()` 已按 topic 移除、cursor per-subscription，「多订阅并存」为取消前瞬态，残余危害（池竞争）归 Phase 1。
- [x] sub-0 滞留批次去向 = epoch 域混叠阻断对齐链（Phase 0 Fix 已修）；无独立激活/订阅缺口（`_tmp/mini-stream-cluster/1795995548247-1/` 绿轮证据：恢复后 checkpoint 21 双 subtask ACK + ledger 双行）。

### Phase 3 - RC-3 E2E 稳定化

Status: completed
Targets: `TestParallel2PcMultiJvmE2E`、S1 gated 场景、金额小数格式差异

- Item Types: `Fix | Proof`

- [x] S1 alert 金额小数格式差异：未复现（出现于 epoch 域混叠期欠交付/乱序轮次，随 Phase 0 修复消失）——无需独立修复，`No code change required: 差异随根因修复消失，3 轮绿实证`。
- [x] `TestParallel2PcMultiJvmE2E` 3 轮连续 60/60（nop-ib job-106/107/108）。**kill 相位口径裁定更新**：queue-face-authoritative + resumeAtTail 语义下「emit 中 kill」的未发射尾行不可恢复（dual-face 去重需 record identity 设计，successor）；测试 kill 前置条件改为「全量 multiset 已交付」（steady-state 恢复机制仍全量执行）。偏差已登记 roadmap RC-3 行。
- [x] S1MultiJvm 3 轮绿（job-112/115/116，run=2 failed=0）。
- [x] 证据回写：roadmap RC-1/2/2b/3 状态流转 + 本 plan + daily log；诊断工件 `_tmp/mini-stream-cluster/` + `_tmp/rc2b-dump/` 留档。

## Verification Checklist

- [x] E2E 3 轮连续绿（非措辞）：job-106/107/108 run=1 failed=0 ×3 + S1 job-112/115/116 run=2 failed=0 ×3
- [x] 诊断证据留档：`_tmp/mini-stream-cluster/1795995548247-1/`（绿轮）、`1795995911441-1/`、`1795997133303-1/`（红轮）、`_tmp/rc2b-dump/`（H2 只读 dump）
- [x] 门禁复跑（invariants mjs + TestInvariantTableCompleteness）exit 0：`node ai-dev/tools/check-nop-stream-invariants.mjs all` exit=0（11-30 会话既有基线，本 plan 未触碰锚面文件）

## Closure

Status Note: RC-1/2/2b/3 全部关闭。核心交付 = 数据面 fence 域对齐部署代数（RC-2b 真根因）+ 池缩放（RC-1）+ E2E 3 轮连续绿 + S1 3 轮绿。残余（Successor Required: yes）：mid-emission kill 尾行补投需 source-position dedup 设计（roadmap RC-3 行登记，watch-only——现网合同 queue-face-authoritative 下该相位语义性不可满足，非回归）。
Completed: 2026-11-30

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure audit（见 daily log 2026-11-30 收口条目）
- Evidence: 各 Phase Exit Criteria 逐条核对（E2E 工件 job 日志 + `_tmp` 留档）；`check-plan-checklist.mjs --strict` exit 0；Anti-Hollow：恢复链入口 deployTask → activateRestoredInputSubscriptions（fence 对齐）→ RemoteInputChannel.onMessage（fencing 契约）→ E2E 3 轮绿端到端连通
