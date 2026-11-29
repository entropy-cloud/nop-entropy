# 2026-11-29 【open】multi-JVM S1 恢复后 TAKEOVER pattern 零输出——收敛缺口

> Status: **open**（根因收窄至 cep-3 链恢复后零消费/零输出，尚未闭合；本轮映射重建修复未消除）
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

## Affected Files（调查涉及）

- `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/coordinator/JobCoordinator.java`（节点替换恢复）
- `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/PollingJdbcMessageService.java`（订阅游标语义）
- `nop-stream/nop-stream-cep/src/main/java/io/nop/stream/cep/operator/CepOperator.java`（NFA keyed 状态）
- 工件：`_tmp/mini-stream-cluster/1795945581251-1/`、`1795946763631-1/`、`1795948359761-1/`（payload 解码脚本 `_tmp/DecodeMsg2.java`）
