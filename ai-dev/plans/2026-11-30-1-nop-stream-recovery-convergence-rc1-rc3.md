# 1 恢复收敛时序收口：数据面派发池诊断（RC-1）+ sub-0 订阅饥饿（RC-2）+ E2E 稳定化（RC-3）

> Plan Status: in-progress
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

### Phase 0 - RC-2b finished-source checkpoint continuation（2026-11-30 深夜确诊的欠交付主根因）

Status: in progress
Targets: checkpoint 触发/协调面（`tryTriggerCheckpointWithReason` 所在协调器）、E2E 工件

- Item Types: `Fix | Proof`

- [ ] source terminal 后周期 checkpoint 触发改为无 barrier 的 synthetic epoch：ACK 集排除 terminal source，直接从存活参与者快照组装（机制骨架复用显式 savepoint 的 terminal tombstones 组装路径），需 JobTerminationMode 兼容裁定。
- [ ] 单测：terminal source 场景下 periodic checkpoint 能完成且 ACK 集不含 terminal source。

Exit Criteria:

- [ ] 恢复重放数据在 source-terminal 场景提交落表（ledger 出现 post-restore epoch 双 subtask 行）+ `too many pending checkpoints (1/1)` 不再出现
- [ ] focused 单测绿
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Non-Goals

- 不改协议语义（cut cursor 队列面 + 源抑制维持 fix4 裁定；2026-11-30 翻转试验已证伪并回退）。
- 不改协议语义（cut cursor 队列面 + 源抑制维持 fix4 裁定；2026-11-30 翻转试验已证伪并回退）。
- 不引入新 checkpoint 协议（pending 持久性仍属 Deferred，除非诊断证明其为本轮红态根因）。
- RC-4/RC-5 归后续 plan（roadmap 表内独立跟踪）。

## Execution Plan

### Phase 1 - RC-1 池竞争诊断

Status: pending
Targets: `PollingJdbcMessageService`（dataPoller 构造/调度）、E2E 工件日志

- Item Types: `Proof | Decision`

- [ ] 量化：恢复窗口内 dataPoller 池参数（线程数/队列）与并发 topic 数；poll 周期实测（现有 INFO 日志 + 必要时临时 DIAG，用毕删除）。
- [ ] Decision：隔离方案（扩池/每 topic 池/维持现状证据关闭）落档本 plan。

### Phase 2 - RC-2 sub-0 激活覆盖诊断与修复

Status: pending
Targets: `RemoteTaskDeploySupport.activateRestoredInputSubscriptions`、`SubtaskPlanBuilder`、E2E 工件

- Item Types: `Proof | Fix`

- [ ] 比对恢复轮次逐通道激活日志 vs edge topic 队列行分布（H2 只读 dump 或 payload 解码，同 11-29 手法）。
- [ ] 定位 sub-0 滞留批次去向；若有激活/订阅缺口 → Fix + 单测；若为纯时序 → 归 Phase 3。

### Phase 3 - RC-3 E2E 稳定化

Status: pending
Targets: `TestParallel2PcMultiJvmE2E`、S1 gated 场景、金额小数格式差异

- Item Types: `Fix | Proof`

- [ ] S1 alert 金额小数格式差异修复（期望集/序列化口径裁定）。
- [ ] `TestParallel2PcMultiJvmE2E` 3 轮连续 60/60（kill 相位矩阵：emit 前/中/后各 ≥1 轮）。
- [ ] S1MultiJvm 4/4 ×3 轮。
- [ ] 证据回写 runbook（替换勘误为实测绿色记录）+ plan 2026-11-29-1 关闭联动 + roadmap RC-1/2/3 状态流转 + daily log。

## Verification Checklist

- [ ] E2E 3 轮连续绿（非措辞）
- [ ] 诊断证据留档
- [ ] 门禁复跑（invariants mjs + TestInvariantTableCompleteness）exit 0
