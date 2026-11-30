# 4 P3 卫生批：fence 单调 + 双路径注记 + 测试名实相符 + 冷路径正则 + 契约注释（OA-5/OA-6 + AUD-3/5/6 + DA-CEP4）

> Plan Status: completed
> Completed: 2026-11-30
> Created: 2026-11-29
> Mission: nop-stream-deep-audit-2026-11-29
> Source: `ai-dev/audits/2026-11-29-open-audit-nop-stream.md` OA-5/OA-6；深度审计 AUD-3/5/6；基线分析 DA-CEP4/WIP-5（下调 P3）

## Purpose

P3 级卫生批：边界防御加固、测试名实相符、冷路径优化与契约注释，单批清账避免 backlog 长尾。

## Goals

- **OA-5**：`TwoPhaseCommitSinkFunction.restoreFromEpoch:310` fence 改 `max(fence, epochId)` + 低位重恢复重置 pendingCommits 裁定（javadoc 落档）；负例测试（S<N savepoint 重恢复 stale barrier 仍被 fence）。
- **OA-6**：`RpcDistributedExecutor`/`EmbeddedDistributedExecutor` 4 参 `buildRemoteOnly` 与 5 参 deferral 双路径契约注释（绕过 deferral 的部署面后果声明）。
- **AUD-3**（即 backlog P2-07/P2-08）：`TestTaskDeploymentDescriptor.partitionedPlanEdgePlanIsSerializable` 补真序列化断言或改名；`defaultConstructorAndSettersInteract` 同批处置。
- **AUD-5**：`JobCoordinator` stop/start 对称性与不可重启契约注释。
- **AUD-6**：`FileTwoPhaseCommitSink` sweep 正则静态化；`RecordColumnAccess` 反射优化仅登记不实施（有缓存兜底）。
- **DA-CEP4**：CEP 测试 NotSerializableException 负例改 `assertThrows` 显式收口。
- **WIP-5（下调 P3）**：`activateRestoredInputSubscriptions` getInputGate()==null 分支改 fail-loud 或加「仅 source 顶点」契约注释。

## Non-Goals

- 不实施 MethodHandle/LambdaMetafactory 优化（仅登记）；不动 plan 1/2/3 范围。

## Execution Plan

### Phase 1 - 防御加固（OA-5 + WIP-5）

Status: completed
Targets: `TwoPhaseCommitSinkFunction.java`、`RemoteTaskDeploySupport.java`

- Item Types: `Fix | Proof`

- [x] fence max 单调（OA-5，2026-11-30 上午批交付，commit 4263ca31b2 面）。
- [x] getInputGate()==null 分支契约注释（「Only source-only vertices ... Documented no-op」，交付面验收取注释形态）。

### Phase 2 - 测试卫生与注释批（AUD-3/5/6 + OA-6 + DA-CEP4）

Status: completed
Targets: `TestTaskDeploymentDescriptor.java`、`JobCoordinator.java`、`FileTwoPhaseCommitSink.java`、`RpcDistributedExecutor.java`、`EmbeddedDistributedExecutor.java`、CEP 测试

- Item Types: `Fix | Docs`

- [x] 名实相符修复（AUD-3/P2-07：`partitionedPlanEdgePlanIsSerializable` 改真序列化 round-trip 断言 + 期望字段；P2-08 `defaultConstructorAndSettersInteract` 复核为真实 setter/getter 交互断言，名实相符维持）；JobCoordinator stop 契约注释（AUD-5）；sweep 正则懒编译单实例化（AUD-6，RecordColumnAccess 反射优化按原裁定仅登记）；buildRemoteOnly 双路径契约注释（OA-6：Embedded 3 参面补注，Rpc 4 参面已有文档）；CEP 负例收紧 `assertThrows(NotSerializableException)`（DA-CEP4）。2026-11-30 晚交付。
- [x] backlog P2-07/P2-08 状态流转登记（roadmap RC-5 行 + 本 plan）。

## Verification Checklist

- [x] `nop-ib test` 分模块绿（本批触及 flow/runtime/cep/connector 模块 check 绿；全量门禁见 2026-11-30 daily log）
- [x] backlog 状态流转零悬挂（本 plan 关闭 + roadmap RC-5 行同步）

## Closure

Status Note: 全部 Goals 落地。计划关闭。
Completed: 2026-11-30

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure audit（见 2026-11-30 daily log 收口条目）
- Evidence: 逐 Goal 对照 live code（`TwoPhaseCommitSinkFunction.restoreFromEpoch` Math.max fence、`activateRestoredInputSubscriptions` documented no-op 注释、`TestTaskDeploymentDescriptor` 真 round-trip、`JobCoordinator.stop` 契约注释、`FileTwoPhaseCommitSink.epochPattern()` 懒编译、`EmbeddedDistributedExecutor` OA-6 注、`TestSimpleConditionSerialization` typed assertThrows）；check-plan-checklist --strict exit 0
