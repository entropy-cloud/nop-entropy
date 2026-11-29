# 1 恢复面单一权威收口：Parallel2Pc 游标/epoch 同源 + 边界路径补全 + 证据闭合（OA-1 + WIP-1/2/3 + AUD-1）

> Plan Status: in-progress（2026-11-30 阶段落档：Phase 1-3 代码修复完成 + 单测/门禁绿；Phase 4 多 JVM E2E 仍红 26/60——残留 = 前会话已登记的收敛 flaky 面（数据面 topic 前缀不匹配 DATA_TOPIC_PREFIX + sub-0 饥饿，fix4 曾实测 60/60、fix6 54/60， successor roadmap 承接）。夜间曾试「收敛翻转」（END bootstrap + 源重放权威）经实测定级为更差（恢复源零重发）已回退至 fix4 语义；本 plan 交付的确定性修复 = OA-1 epoch 同源 + capture 三旁路 + 丢弃可观测 + 死码清理 + 门禁登记。多 JVM 绿色证据未取得，本 plan 不关闭。
> Created: 2026-11-29
> Mission: nop-stream-deep-audit-2026-11-29
> Source: `ai-dev/audits/2026-11-29-open-audit-nop-stream.md` OA-1/OA-2/OA-3；`ai-dev/audits/2026-11-29-deep-audit-nop-stream.md` AUD-1；基线分析 WIP-1~8
> Related: `ai-dev/plans/2591-nop-stream-graph-ir-roadmap-execution.md` Deferred But Adjudicated（残留承接登记）；open bug `ai-dev/bugs/2026-11/2026-11-29-takeover-recovery-convergence-open.md`（本 plan 即其承接 successor）

## Purpose

当前工作区 WIP「Parallel2Pc recovery protocol residual fix」主链闭合但审计裁定**不可交付**：OA-1 epoch 双源漂移静默丢现行代数据（S1 根因）、WIP-1 三条 checkpoint 完成路径不捕获游标、WIP-2 非 PollingJdbc transport 静默降级、OA-3 trim 魔数可构造反例、WIP-3 零测试且权威门禁实测红（欠交付 35/60）+ runbook「证明」措辞背离。本 plan 以「恢复面单一 epoch/游标权威」为收口原则完成修复与证据闭合。

## Current Baseline

- OA-1：`RemoteInputChannel.java:795-802` epoch 过滤按 `descriptor.getFencingEpoch()`（=1）丢弃 producer epoch 2/3 的 STREAM_RECORD/WATERMARK（tm-1.log 191 条 drop，DEBUG 级）；状态面用 manifest epoch（3）。
- WIP-1：`captureChannelCursors` 唯一调用点 `InputGate.java:1146`；`emitCompletedAlignment:1206-1213`/`emitPendingBarriers:842-857`/`switchToUnalignedAndEmit:942-1003` 三旁路无 capture（探针实证 consumePendingChannelCursors 返回 null）。
- WIP-2：`AdaptingConsumer`（DataPlaneMessageServiceAdapter:118-163）不转发 `CursorStartSubscribe`/`DispatchIdAwareMessageConsumer`，且 adapter 在接线中（RpcDistributedExecutor:352、EmbeddedDistributedExecutor:293）；缺游标通道仅 LOG.info from-start 回退。
- OA-3：trim `removeIf(k < barrierId - 8)`（RemoteInputChannel onDispatch）≥9 in-flight barrier 即清掉仍需 capture 的条目（探针实证）。
- AUD-1：`TestParallel2PcMultiJvmE2E` 实测红（35/60 key 欠交付）；`distributed-runbook.md:157` 声称「证明」。
- WIP-4：`setChannelCursors` most-recent 附加多 in-flight 错 epoch 竞态。WIP-8：重复 javadoc ×2、类声明缩进。交付卫生：`MULTI_JVM_GATE` marker 残留、diff 混入 `nop-tools/nop-ib` 2 文件。

## Goals

- 恢复重部署后数据面 epoch 与状态面同源（manifest epoch），`got > expected` 的 data-face 丢弃升级为可观测（WARN + 计数器）。
- 全部 checkpoint 完成路径（aligned fullyReceived / emitCompletedAlignment / emitPendingBarriers / unaligned 回退显式裁定）的 cut 游标捕获闭合；unaligned 回退按显式裁定登记（capture or documented no-cursor semantics）。
- 非 `CursorStartSubscribe` transport 遇 restored cursor 时 fail-loud（typed WARN 级以上 + 指标），adapter 转发 dispatch id（或显式声明不支持面）。
- trim 改为按「已完成最大 barrierId」生命周期清理，消除魔数。
- 先红后绿测试：三旁路 capture 用例 + epoch 同源用例 + `TestParallel2PcMultiJvmE2E` 多 JVM 绿色证据（runbook 回写实测记录）。
- 交付卫生：marker 清理、nop-ib 文件剔除、重复 javadoc/缩进修复、successor 登记落 roadmap。

## Non-Goals

- 不做多 in-flight checkpoint 快照扩展（WIP-4 以 javadoc 契约声明单 in-flight 前提 + 防御注释收口，不改协议）。
- 不处理 OA-4/OA-5/OA-6（归 plan 3 / plan 4）。
- 不重构 `IMessageService` 公共接口（保持 runtime 内 seam）。

## Scope

### In Scope

- `RemoteGraphExecutionPlanBuilder` / `SubtaskPlanBuilder` / `RemoteTaskDeploySupport`：恢复路径 epoch 同源（restored.epochId 与数据面 fencing epoch 对齐）。
- `InputGate`：三旁路 capture 补全 + unaligned 回退语义裁定落档。
- `RemoteInputChannel`：trim 生命周期化 + got>expected 可观测。
- `DataPlaneMessageServiceAdapter`：dispatch id 转发或 fail-loud。
- `PollingJdbcMessageService` / `RemoteTaskDeploySupport`：格式修复（缩进、重复 javadoc、javadoc 位置）。
- 测试：`TestParallel2PcMultiJvmE2E`、core InputGate 游标单测（三旁路）、epoch 同源单测。
- 文档：`distributed-runbook.md` 实测记录回写、roadmap successor 条目、daily log。

### Out Of Scope

- Kafka 等 transport 的 cursor 能力实现（仅 fail-loud 门禁）。
- 设计档语义改动（checkpoint 协议不变式保持）。

## Execution Plan

### Phase 1 - OA-1 epoch 同源（P1，先于游标修复——否则 S1 场景仍零输出）

Status: pending
Targets: `RemoteGraphExecutionPlanBuilder.java`、`RemoteTaskDeploySupport.java`、`RemoteInputChannel.java`、`SubtaskPlanBuilder.java`

- Item Types: `Fix | Proof`

- [ ] 复现测试（先红）：恢复重部署场景 channel expectedEpoch == restored manifest epoch 的断言（现红：expected=descriptor epoch）。
- [ ] Fix：恢复重部署路径数据面 epoch 取 `restoreDeployedSubtaskFromStorageDetailed` 返回的 `restored.epochId()`（或 max(descriptor, restored)），单点接线。
- [ ] Fix：`got > expected` 且非 replay 的 data-face 丢弃 → WARN + drop 计数器（消除 DEBUG-only 静默）。
- [ ] Proof：单测绿 + 日志形态断言。

### Phase 2 - WIP-1/OA-2 三旁路 capture + unaligned 裁定

Status: completed（emitCompletedAlignment capture + unaligned 显式 no-cursor 裁定落码）
Targets: `InputGate.java`

- Item Types: `Fix | Proof | Decision`

- [ ] 探针复现测试（先红）：finished-channel 路径 / pending emissions 路径断言 `consumePendingChannelCursors()` 非空（现红）。
- [ ] Fix：`emitCompletedAlignment`（覆盖 finished 与 pending emissions 两入口）同样 capture。
- [ ] Decision：unaligned 回退路径语义——capture（channel cursor 仍可查）或登记 documented no-cursor semantics；裁定落 plan 注记。
- [ ] Proof：InputGate 三旁路单测绿。

### Phase 3 - WIP-2/OA-3 能力门禁与 trim 契约

Status: completed（OA-3 裁定改为删除死代码 cursorThroughBarrier map——cut 实际由 lastConsumedDispatchId 承载，map 为 write-only 死代码 + trim 魔数一并消除；capability 门禁 WARN 化在 activateRestoredSubscription）
Targets: `DataPlaneMessageServiceAdapter.java`、`RemoteInputChannel.java`、`RemoteTaskDeploySupport.java`

- Item Types: `Fix | Proof`

- [ ] Fix：adapter 转发 `DispatchIdAwareMessageConsumer`（或该形态 + restored cursor 时 typed fail）。
- [ ] Fix：restore-deferred 通道遇非 `CursorStartSubscribe` service 且带 restored cursor → WARN 级 + 指标（不再 INFO-only）。
- [ ] Fix：trim 改按已完成最大 barrierId 生命周期清理；`barrierId - 8` 魔数移除。
- [ ] Proof：单测（adapter 形态 / trim 10-in-flight 探针序列反转）。

### Phase 4 - 证据闭合与交付卫生（WIP-3/AUD-1/WIP-8）

Status: pending
Targets: `TestParallel2PcMultiJvmE2E`、`distributed-runbook.md`、WIP 文件卫生、roadmap

- Item Types: `Proof | Fix | Docs`

- [ ] `TestParallel2PcMultiJvmE2E` 修复后多 JVM 实跑绿（60/60 收敛），实测记录回写 runbook（替换「证明」措辞为带日期实测证据）。
- [ ] 三旁路 + epoch 同源先红后绿证据落 plan/日志。
- [ ] 卫生：重复 javadoc 删除、`PollingJdbcMessageService` 缩进修复、`MULTI_JVM_GATE` marker 处置、确认 nop-ib 文件不入交付 commit。
- [ ] successor 登记进 roadmap（graph-ir roadmap Deferred 条目指向本 plan）；S1 open bug note 更新根因（OA-1）并闭合。
- [ ] 门禁复跑（wiring/不变式 mjs）+ `nop-ib test -pl nop-stream -am` 全绿。

## Verification Checklist

- [ ] `nop-ib compile/test` nop-stream 全绿
- [ ] TestParallel2PcMultiJvmE2E 绿（实测，非措辞）
- [ ] runbook 与实测一致
- [ ] 先红后绿证据在案
