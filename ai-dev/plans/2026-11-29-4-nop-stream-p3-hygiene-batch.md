# 4 P3 卫生批：fence 单调 + 双路径注记 + 测试名实相符 + 冷路径正则 + 契约注释（OA-5/OA-6 + AUD-3/5/6 + DA-CEP4）

> Plan Status: pending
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

Status: pending
Targets: `TwoPhaseCommitSinkFunction.java`、`RemoteTaskDeploySupport.java`

- Item Types: `Fix | Proof`

- [ ] fence max 单调 + 负例测试（先红后绿）。
- [ ] getInputGate()==null 分支契约注释或 fail-loud。

### Phase 2 - 测试卫生与注释批（AUD-3/5/6 + OA-6 + DA-CEP4）

Status: pending
Targets: `TestTaskDeploymentDescriptor.java`、`JobCoordinator.java`、`FileTwoPhaseCommitSink.java`、`RpcDistributedExecutor.java`、`EmbeddedDistributedExecutor.java`、CEP 测试

- Item Types: `Fix | Docs`

- [ ] 名实相符修复 ×2；JobCoordinator 契约注释；正则静态化；buildRemoteOnly 双路径注释；CEP 负例 assertThrows。
- [ ] backlog P2-07/P2-08 状态流转登记。

## Verification Checklist

- [ ] `nop-ib test -pl nop-stream -am` 全绿
- [ ] backlog 状态流转零悬挂
