# 2026-11-29 nop-stream 深度审计报告（维度深审，第二轮）

> Audit Status: adjudicated（P1 三项经独立 agent 复核 CONFIRM；P0 = 0）
> Audit Type: multi-dimensional
> Mission: nop-stream-deep-audit-2026-11-29
> Source: 基线 `ai-dev/analysis/2026-11-29-nop-stream-deep-design-implementation-analysis.md`（DA-*）
> 执行: 独立审计 agent（与首轮 5-agent 核查独立），只读 + 两次实跑目标测试；维度 = A 测试有效性 / B 资源生命周期与并发 / C 错误处理与错误码 / D 性能热点 / E DA-* P1 复核
> 环境事实: `nop-stream-fraud-example/MULTI_JVM_GATE` marker 常驻（gitignored，WIP 会话残留），gated 测试处于启用态

## 按严重程度分布

| 级别 | 数量 | 条目 |
|---|---|---|
| P0 | 0 | — |
| P1 | 1（升级） | AUD-1（覆盖并升级 WIP-3） |
| P2 | 1 | AUD-2 |
| P3 | 5 | AUD-3/4/5/6/7 |

## P1

### [AUD-1] TestParallel2PcMultiJvmE2E 实测红：恢复后欠交付 35/60 key（输出丢失面），且 runbook 已改「证明」措辞形成文档-事实背离

- **实跑证据（两次，均确定性红）**：`./mvnw test -pl nop-stream/nop-stream-fraud-example -Dtest=TestParallel2PcMultiJvmE2E -o` → `Tests run: 1, Failures: 1`，失败于 `TestParallel2PcMultiJvmE2E.java:155`（180s 收敛超时）。失败输出：`expected=60 keys, actual={25 keys, 各=1}`。
- **定性升级**：红色形态是**欠交付（at-least-once 都不保）**，非 WIP 修复动机中的 duplicate-commit 重复面。机制 = `RecoveryTailResumeSource` 抑制源重放 + WIP-1 capture 缺口 → 恢复侧既无游标又无源重放。（与开放式审计 OA-1 epoch 失配丢数据相互印证，见 open-audit 报告 §③。）
- **文档背离**：`ai-dev/design/nop-stream/distributed-runbook.md:157` 现记载该测试「**证明**」exactly-once（2026-11-24 `aac3e17725` WI9 去历史化收敛后仅 159 行）；实测红。no-silent-no-op/证据诚实纪律的正面违反，须与 WIP 修复同批纠正。
- **裁定**: WIP「Parallel2Pc residual fix」**不可交付**（阻塞项首位）。

## P2

### [AUD-2] 恒真断言：窗口 join 发射零保护

- `nop-stream-runtime/src/test/.../acceptance/TestXdslScenarioE4.java:66`：`assertTrue(!E4Stores.PAIRS.isEmpty() || true, ...)` —— `X || true` 恒真；「LEFT join emitted its pairs」完全未被断言。新实例（backlog P2-07/08/09 弱测试族不含此文件）。建议改 `assertFalse` + 期望集合断言。

## P3

- **AUD-3**（去重确认 live）：`TestTaskDeploymentDescriptor.partitionedPlanEdgePlanIsSerializable:117-121` 名实不符零序列化；即 backlog P2-07/P2-08 原文实例仍 todo。
- **AUD-4**（流程/交付卫生）：`MULTI_JVM_GATE` marker 常驻使本地全量构建隐性红源；WIP 交付时必须清理。
- **AUD-5**：`JobCoordinator.stop()`（:648-653/:761-764）裸 volatile check-then-act + `initialized` 永不复位（stop 后不可重启）——现生产形态无触发面，建议契约注释。
- **AUD-6**：冷路径正则每 sweep 重编译（`FileTwoPhaseCommitSink.java:811-812`）；SQL 通道 per-record 反射（`RecordColumnAccess.java:71/:73`，已有缓存兜底）——优化候选非缺陷。
- **AUD-7**（实见确认）：`RemoteTaskDeploySupport.java:262-267/:269-274` 重复 javadoc 整块 ×2（= WIP-8）。

## DA-* P1 复核裁定表

| 编号 | 首轮定级 | 裁定 | 关键独立证据 |
|---|---|---|---|
| DA-F1 sql owner doc 反向误导 | P1 | **CONFIRM** | owner doc `nop-stream-sql.md:31/:80` 仍声明 typed fail；`SqlIrExpander.java:43-58` 已双面扫描 + IR E2E 测试在案 |
| WIP-1 capture 单点接线 | P1 | **CONFIRM** | `captureChannelCursors` 唯一调用点 `InputGate.java:1146`；`emitCompletedAlignment:1206-1213` / `emitPendingBarriers:842-857` / `switchToUnalignedAndEmit:942-1003` 三旁路无 capture |
| WIP-2 静默降级 + adapter | P1 | **CONFIRM** | adapter 仅 INFO（`RemoteTaskDeploySupport.java` getOrDefault+LOG.info）；`AdaptingConsumer:118-163` 不转发 `CursorStartSubscribe`；且 adapter **在接线中**（`RpcDistributedExecutor.java:352`、`EmbeddedDistributedExecutor.java:293`） |
| WIP-3 零测试+门禁红 | P1 | **CONFIRM（升级，见 AUD-1）** | 实跑红 + runbook 措辞背离；DA 原引 runbook:354-361 已失效（修正引用） |

## 维度正面结论

- **B 资源生命周期/并发**：关闭链总体对称且质量高（PollingJdbc close 全收、Kafka 2PC 有界 close+abort、JobCoordinator stop 顺序有论证）；未发现 volatile 误用/锁内回调新实例。
- **C 错误处理**：关键路径 catch 全 typed 化 + 裁定编号注释；无新吞异常实例；裸异常族 = 已登记 P2-02 无新面。
- **A 测试有效性**：除 AUD-2/AUD-3 无零断言主测试；wiring-registry 门禁兜底 mock 注入面。
- **D 性能**：无 per-record 锁竞争/正则/Class.forName 新实例。

## 总体判断

首轮 DA 三项 P1 全部独立 CONFIRM 无一误报；WIP-3 升级为「实测红 + 欠交付形态 + runbook 背离」。生命周期/并发/错误处理三面质量扎实。新增独立发现 4 项，无 P0。**本轮审计闭合 WIP 交付阻塞裁定：修复边界 + 补先红后绿测试 + 取得多 JVM 绿色证据 + runbook 措辞纠正 + 交付卫生（marker/nop-ib 剔除）后方可交付。**
