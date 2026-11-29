# 2026-11-29 远程恢复部署 checkpoint 映射缺失——链尾算子 keyed 状态被跳过

> Status: fixed（bb1d88b4 映射权威重建 + f834502c 诊断固化）
> 关联：graph-ir roadmap WI6 恢复收敛专项；daily log 2026-11-28/11-29

## Problem

multi-JVM gated S1 场景 kill→恢复重部署后，TM 侧恢复日志出现
`Restored state for operator index 0` + `No mapping found for operator index 1, skipping keyed state`——
融合链第二算子（如 enrich 的 keyed 用户历史）的 keyed 状态被静默跳过，恢复后算子带空状态继续跑。

## Diagnostic Method

1. 先怀疑 IR 身份迁移/并行度布线回归——对 HEAD 与 stash 后基线各跑一遍受影响测试，确认 2 例布线"失败"实为测试探针写死旧 id（红鲱鱼），真实回归需另找。
2. msg_queue payload 解码（ObjectInputStream + runtime classpath，按 envelope type 分组计数）证明数据面各边消息等量流动——排除上游断流。
3. 对比 pre-kill 与 post-recovery 部署日志：warning 只出现在恢复重部署（初始部署零次）——锁定恢复部署路径。
4. wireDeployedSubtask 处 checkpointPlan 由 TM 侧重建 plan（SubtaskPlanBuilder.buildSubtaskPlan）构建——其链长与实际部署 invokable 链长的关系用临时 DIAG 日志（chainOps/mappings/indexes）实证。

## Root Cause

1. carried JobGraph 的 provider-held 顶点不携带模板链（chainProvider transient、chains 空）——TM 侧经 RemoteGraphExecutionPlanBuilder 重建的 plan 顶点链长可能小于实际部署的 invokable 链（descriptor 携带完整链 spec）。
2. CheckpointPlanBuilder.collectSubtaskStates 按该（可能更短的）链生成 OperatorStateMapping——链尾算子无映射，恢复侧 `buildSnapshotFromTaskState` 对无映射 index 走 `found=false` 回退并跳过 keyed 状态。

## Fix

`RemoteTaskDeploySupport.wireDeployedSubtask`：checkpointPlan 构建后，以实际部署 invokable 的链为权威重建该 subtask 的 OperatorStateMapping（per-operator `"operator-{i}"` + keyed 标记 `"operator-{i}-keyed"` + 2PC 标记，与 collectSubtaskStates 同形状），并保留常驻 INFO 诊断（映射数 < 链长时输出）。

## Tests

- `TestCheckpointPlanDeclaredSemantics`（结构 scope 反例）
- 既有 `TestCheckpointDualRunDifferential` / `TestLegacyCheckpointFixtureRestore` / XdslScenario E2E 全绿回归
- multi-JVM S1 单类直跑实证（工件保留于 `_tmp/mini-stream-cluster/`）

## Affected Files

- `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/deploy/RemoteTaskDeploySupport.java`
- `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/checkpoint/CheckpointPlanBuilder.java`（durable-state 结构 scope 校验，同任务落地）

## 残留（未闭合）

TAKEOVER pattern 恢复后零输出与映射缺失是**两个独立问题**：本修复消除 keyed 跳过失败模式；cep-3（takeover）链零匹配零输出仍在排查（payload 解码证明其输入全流到达、输出仅 watermark/barrier，可复现），根因方向 = 恢复重部署后订阅恢复/消费游标，见 daily log 2026-11-29。
