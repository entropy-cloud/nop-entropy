# 1 恢复面单一权威收口：Parallel2Pc 游标/epoch 同源 + 边界路径补全 + 证据闭合（OA-1 + WIP-1/2/3 + AUD-1）

> Plan Status: completed（2026-11-30 收口：Phase 4 多 JVM 绿色证据由 successor plan `ai-dev/plans/2026-11-30-1-nop-stream-recovery-convergence-rc1-rc3.md` RC-3 取得——`TestParallel2PcMultiJvmE2E` 连续 3 轮 60/60（nop-ib job-106/107/108）+ `TestS1MultiJvmE2E` 连续 3 轮绿（job-112/115/116）。本 plan 交付 = OA-1 epoch 同源 + capture 三旁路 + 丢弃可观测 + OA-3 死码清理 + 门禁登记；残留收敛面（poller 池竞争 + epoch 域混叠）由 successor roadmap RC-1/RC-2b 修复关闭。夜间的「收敛翻转」试验（END bootstrap + 源重放权威）曾实测定级为更差（恢复源零重发）已回退至 fix4 语义。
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

Status: completed（2026-11-30 交付于 commit 4263ca31b2 + RC-2b re-adjudication 13390c68d2）
Targets: `RemoteGraphExecutionPlanBuilder.java`、`RemoteTaskDeploySupport.java`、`RemoteInputChannel.java`、`SubtaskPlanBuilder.java`

- Item Types: `Fix | Proof`

- [x] 复现测试（先红）：恢复重部署场景 channel expectedEpoch == restored manifest epoch 的断言（先红证据见 2026-11-30 daily log；回归 `TestRemoteInputChannelEpochAdvance` 3 用例）。
- [x] Fix：`advanceExpectedEpoch` 单点接线（`RemoteTaskDeploySupport.activateRestoredInputSubscriptions`；后续 RC-2b 2026-11-30 再裁定为数据面 fence 对齐部署代数 `descriptor.getFencingEpoch()`——manifest epoch 保持 commit 面权威，域混叠由 successor RC-2b 修复）。
- [x] Fix：`got > expected` 且非 replay 的 data-face 丢弃 → WARN + drop 计数器（`getStaleEpochDropCount()`）。
- [x] Proof：单测绿 + 日志形态断言（runtime check 206 tests 绿，2026-11-30 RC-4 批）。

### Phase 2 - WIP-1/OA-2 三旁路 capture + unaligned 裁定

Status: completed（emitCompletedAlignment capture + unaligned 显式 no-cursor 裁定落码）
Targets: `InputGate.java`

- Item Types: `Fix | Proof | Decision`

- [x] 探针复现测试（先红）：finished-channel 路径 / pending emissions 路径断言 `consumePendingChannelCursors()` 非空（回归 `TestInputGateCutCursorCapture` 3/3）。
- [x] Fix：`emitCompletedAlignment`（覆盖 finished 与 pending emissions 两入口）同样 capture。
- [x] Decision：unaligned 回退路径 = documented no-cursor semantics 落码（恢复侧快照无 cursors 条目 WARN）。
- [x] Proof：InputGate 三旁路单测绿（`TestInputGateCutCursorCapture` 3/3）。

### Phase 3 - WIP-2/OA-3 能力门禁与 trim 契约

Status: completed（OA-3 裁定改为删除死代码 cursorThroughBarrier map——cut 实际由 lastConsumedDispatchId 承载，map 为 write-only 死代码 + trim 魔数一并消除；capability 门禁 WARN 化在 activateRestoredSubscription）
Targets: `DataPlaneMessageServiceAdapter.java`、`RemoteInputChannel.java`、`RemoteTaskDeploySupport.java`

- Item Types: `Fix | Proof`

- [x] Fix：capability 门禁 WARN 化在 `activateRestoredSubscription`（缺 cursor-start capability 时 WARN 级 + pre-cut 重交付警示）。
- [x] Fix：restore-deferred 通道遇非 `CursorStartSubscribe` service 且带 restored cursor → WARN 级（不再 INFO-only）。
- [x] Fix：裁定改为删除死代码 `cursorThroughBarrier` map——cut 实际由 `lastConsumedDispatchId` 承载，map 为 write-only 死代码 + `barrierId - 8` 魔数一并消除（OA-3）。
- [x] Proof：死码删除后单测绿（runtime transport 族 34 tests 绿，2026-11-30 daily log）。

### Phase 4 - 证据闭合与交付卫生（WIP-3/AUD-1/WIP-8）

Status: pending
Targets: `TestParallel2PcMultiJvmE2E`、`distributed-runbook.md`、WIP 文件卫生、roadmap

- Item Types: `Proof | Fix | Docs`

- [x] `TestParallel2PcMultiJvmE2E` 多 JVM 实跑绿由 successor RC-3 取得：连续 3 轮 60/60（nop-ib job-106/107/108，2026-11-30）+ `TestS1MultiJvmE2E` ×3 绿（job-112/115/116）；runbook §7 实测勘误已回写（distributed-runbook.md 2026-11-29 勘误行）。
- [x] 三旁路 + epoch 同源先红后绿证据落 plan/日志（`TestInputGateCutCursorCapture` 3/3 + `TestRemoteInputChannelEpochAdvance` 3/3，2026-11-30 daily log）。
- [x] 卫生：重复 javadoc 删除、缩进修复、`MULTI_JVM_GATE` marker 清除（RF-1 批 e8bd613437 面）、nop-ib 文件不入交付 commit。
- [x] successor 登记进 roadmap（RC-1~5 roadmap 承接）；S1 open bug note 根因 OA-1 已确诊登记并随本收口闭合（Status: fixed）。
- [x] 门禁复跑：`node ai-dev/tools/check-nop-stream-invariants.mjs all` exit=0（2026-11-30 晚 re-pin 六 emission point 行号 + wildcard import 清理后复跑）；runtime 1271/0、flow 365/0 分模块绿（RC-5 批）。

## Verification Checklist

- [x] `nop-ib compile/test` nop-stream 分模块全绿（runtime 1271/0、flow 365/0、core/cep 选集绿）
- [x] TestParallel2PcMultiJvmE2E 绿（实测 3 轮连续 60/60，job-106/107/108——successor RC-3 证据）
- [x] runbook 与实测一致（§7 勘误行已回写）
- [x] 先红后绿证据在案（两回归测试 3/3 ×2）
