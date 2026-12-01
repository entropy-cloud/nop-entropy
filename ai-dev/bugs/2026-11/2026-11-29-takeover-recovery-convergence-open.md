# 2026-11-29 【open】multi-JVM S1 恢复后 TAKEOVER pattern 零输出——收敛缺口

> Status: **fixed（2026-11-30 闭合）**——OA-1 修复随 plan `ai-dev/plans/2026-11-29-1-nop-stream-parallel2pc-recovery-protocol-closure.md` 交付（已 completed）；残余收敛面由 successor roadmap `ai-dev/backlog/nop-stream-recovery-convergence-roadmap.md` RC-1~5 全部关闭：RC-2b 将 OA-1 的 manifest-epoch fence 再裁定为 epoch 域混叠并改为数据面 fence 对齐部署代数（`descriptor.getFencingEpoch()`），RC-1 poller 池按 CPU 预算缩放。绿色证据 = `TestParallel2PcMultiJvmE2E` 连续 3 轮 60/60（nop-ib job-106/107/108）+ `TestS1MultiJvmE2E` 连续 3 轮绿（job-112/115/116）——本 bug 登记的 dave ACCOUNT_TAKEOVER 缺失随 fence 域对齐消失，S1 kill→恢复 4/4 场景稳定收敛。
> 关联：graph-ir roadmap WI6 gated 4 场景；daily log 2026-11-28/11-29

## Problem

multi-JVM gated S1 kill→恢复场景：fencing rotation 门已转绿（节点替换恢复），但恢复后 alert 集收敛失败——
`FRAUD_ALERTS_SUMMARY` 6/7 行到位（RAPID/UNUSUAL/GEO 恢复重放全部正确），唯独 **dave ACCOUNT_TAKEOVER** 缺失：
`FRAUD_LEDGER_TAKEOVER` 全 run **0 行**（pre-kill 也未 commit），baseline（同代码、同拓扑、无 kill/无扩展事件）takeover 正常。

## Diagnostic Evidence（两次运行可复现 + payload 解码）

- 保留工件：`_tmp/mini-stream-cluster/1795945581251-1/`（17:46 run）、`1795946763631-1/`（18:06 run，含 DIAG）。
- msg_queue payload 解码（StreamMessageEnvelope 按 type 分组，跨两次 run 一致）：
  - kb→cep-3 边：~1006 条 STREAM_RECORD（全流到达 ✓，与其它链等量）；
  - cep-3→tap 边：**0 条 STREAM_RECORD**（仅 WATERMARK ~1057 + BARRIER ~172）——cep-3 零匹配零输出；
  - cep-base/1/2 分别输出 5/2/1 条 FraudAlert ✓。
- CepOperator 输入 trace（`nop.stream.cep.input-trace`，经 harness 属性透传到达子 JVM）：takeover 链实例 kill 前消费 ~100 条后随 kill 中断；**恢复重部署的新实例消费 0 条**——输入订阅恢复未生效或游标语义问题。
- 红鲱鱼排除：ledger guard = 幂等重提交正常路径；"No mapping found for operator index 1" = 无状态 tap 的回退告警（映射重建修复后仍存在，无状态丢失）。

## 当前根因假设（按可能性）

1. 恢复重部署后 cep-3 的输入订阅游标语义错误（新订阅跳过 backlog / 未按 unconsumed 语义恢复），导致重放事件未送达——PollingJdbcMessageService 订阅游标在 kill→重部署生命周期的恢复行为。
2. cep-3 恢复实例的 keyed NFA 状态（`computationStates`）恢复后与重放流错位（epoch-3 快照的 NFA 部分 match 状态 + 偏移错位 → 永不完成）。
3. 订阅本身失效（buildRemoteOnly 的 singleton 订阅激活对重部署顶点的覆盖缺口）。

## Next Steps

1. 在 cep-3 恢复实例加订阅/消费诊断（subscription topic + cursor + 每 50 条计数）跑一轮，区分假设 1/3。
2. dump 恢复所用 durable epoch 的 cep-3 keyed 快照内容（nfaStateName 反序列化）核对假设 2。
3. 修复后 gated 4/4（S1 + Parallel2Pc + S2 + Backpressure）回归，关闭 WI6。

## 根因确诊（2026-11-29 开放式对抗审计，日志工件取证）

**OA-1：恢复重部署数据面 epoch 失配。** 恢复从 `EpochManifest epoch 3` 恢复状态（tm-1.log:782/:1142），但重部署 cep-3 的 `RemoteInputChannel` 以 `expectedEpochId=1` 构造/订阅（tm-1.log:941/:1117，descriptor 的 deployment-generation fencingEpoch）；在产 producer 写 epoch 2/3 信封 → `expected=1, got=2/3 type=STREAM_RECORD/WATERMARK` 全部被 epoch 过滤丢弃（tm-1 共 191 条 drop，仅 DEBUG 级）——即「输入订阅恢复未生效」的表象：订阅/轮询完全正常（cursor=0 起步、轮询推进到队尾 3143 次查询），记录在 channel 层被按 fencing 方向"正确地"丢弃。原假设 1（游标跳过 backlog）/3（订阅失效）证伪；假设 2（NFA 错位）不相关（记录未进本地队列）。

**已实施修复**：`RemoteInputChannel.advanceExpectedEpoch(manifestEpoch)`（单调提升，volatile）+ `RemoteTaskDeploySupport.activateRestoredInputSubscriptions` 在订阅激活前对全部 remote channel 提升 fence 到 restore manifest epoch；`got>expected` 数据面丢弃升级 WARN + `getStaleEpochDropCount()` 计数器。回归 `TestRemoteInputChannelEpochAdvance`（3 用例）+ `TestParallel2PcMultiJvmE2E` 修复后验证。

**Next Steps 更新（2026-11-29 深夜第三轮）**：OA-1 修复后 E2E 三轮实测仍红（25→22→21/60，欠交付形态不变）：① epoch 同源生效（advance 日志 + drop WARN 可观测）；② 游标 capture 三旁路补全生效；③ 2026-11-29 深夜协议收敛翻转（源 checkpoint 游标重放为唯一权威面 + 恢复订阅 END bootstrap，`subscribeFromEnd`/`activateRestoredSubscriptionDurable`）后 tm-0 恢复实例**零重发活动**（`_tmp/mini-stream-cluster/1795968213957-1/` 实测：END bootstrap 10 次激活、advance 10 次、但恢复后源 0 emit）。**收敛翻转（END bootstrap + 源重放权威）已试并回退**：翻转态实测恢复源零重发 → 21/60（更差）；回退至 fix4 语义（cut-cursor 队列面 + 源抑制）后 E2E 26/60——与 fix6（54/60 flaky）同族，确证当前红 = 前会话已登记的收敛 flaky 残留面（数据面 topic 前缀不匹配 `DATA_TOPIC_PREFIX`（数据 topic 落 control poller 池）+ sub-0 订阅饥饿），非本轮新缺陷。遗留产物：`subscribeFromEnd`/`activateRestoredSubscriptionDurable` 已回退删除；`RemoteInputChannel.java` 源文件在试验中意外损坏，由 23:50 已验证编译态反编译重建（注释降级，逻辑与 TestRemoteInputChannelEpochAdvance 3/3 + TestRemoteInputChannelLiveness 实证一致）——review 须知。下一轮排查入口：数据面 topic 前缀对齐/独立 poll 池 + sub-0 订阅激活覆盖（successor roadmap 条目）。注意：源文件曾在修复过程中意外损坏并从 HEAD 恢复（DirectoryFile/ReplayableCdc 两文件 = HEAD 原样，其 resumeAtTail 已不被框架调用），`RemoteInputChannel.java` 由 23:50 已验证编译态反编译重建（注释降级，逻辑与单测实证一致）——代码 review 时须知。

## Affected Files（调查涉及）

- `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/coordinator/JobCoordinator.java`（节点替换恢复）
- `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/PollingJdbcMessageService.java`（订阅游标语义）
- `nop-stream/nop-stream-cep/src/main/java/io/nop/stream/cep/operator/CepOperator.java`（NFA keyed 状态）
- 工件：`_tmp/mini-stream-cluster/1795945581251-1/`、`1795946763631-1/`、`1795948359761-1/`（payload 解码脚本 `_tmp/DecodeMsg2.java`）


## 闭合记录（2026-11-30）

- **修复链**：OA-1 epoch 同源（commit 4263ca31b2：`advanceExpectedEpoch` + WARN + drop 计数器）→ RC-2b epoch 域混叠再裁定与修复（commit 13390c68d2：数据面 fence 对齐 `descriptor.getFencingEpoch()`，manifest epoch 保持 2PC commit 面权威）→ RC-1 poller 池缩放（`max(2, cores/4)` + `nop.stream.launch.{data,control}-poller-threads` 显式覆盖）。
- **原问题现象消除**：S1 gated kill→恢复场景 dave ACCOUNT_TAKEOVER alert 与 `FRAUD_LEDGER_TAKEOVER` 零行现象随 fence 域对齐消失；cep-3 恢复实例恢复消费（原「消费 0 条」为 epoch 过滤丢弃数据面信封）。
- **验收**：`TestS1MultiJvmE2E` 连续 3 轮绿（run=2 failed=0 ×3，job-112/115/116）+ `TestParallel2PcMultiJvmE2E` 连续 3 轮 60/60（job-106/107/108）。详见 roadmap RC-1~5 行与 plan `ai-dev/plans/2026-11-30-1-nop-stream-recovery-convergence-rc1-rc3.md`（completed）。
- **残余（successor，不阻塞）**：mid-emission kill 尾行补投需 source-position dedup 设计（queue-face-authoritative 语义下该 kill 相位不可满足，roadmap RC-3 行登记，watch-only）。
