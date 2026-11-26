# nop-stream WI4 身份消费面迁移清单（逐项处置）

> Status: open（随 WI5/WI6 执行面改造推进，逐项销号后收敛进 owner doc）
> Date: 2026-11-26
> Scope: graph-ir roadmap WI4 交付物——身份消费面从「显示名 + 出现序号」迁移到「节点 id（IR 必填身份）」的完整消费面清单
> 裁定权威：`ai-dev/design/nop-stream/graph-ir-and-builder-design.md` §3.4；roadmap WI4

## 一、已落地（本轮 WI4）

| # | 消费面 | 处置 | 锚点 |
|---|---|---|---|
| 1 | 恢复兼容门 | `RestoreGates` 增设 IR 指纹门（`GraphIRFingerprint`，双读兼容：legacy manifest 只带 v1 指纹 → IR 门跳过、v1 门仍生效；不兼容 fail-fast 带结构差异摘要 `diffSummary`） | `runtime/checkpoint/core/RestoreGates.java` |
| 2 | manifest 承载 | `EpochManifest` 增 optional `graphIRFingerprint`（setter 形态避免 12 参构造链 churn）；`CheckpointSerDe` 双写双读 + canonical 字段序登记 | `core/checkpoint/EpochManifest.java`、`runtime/checkpoint/storage/CheckpointSerDe.java` |
| 3 | coordinator 注入点 | `CheckpointCoordinator.setGraphIRFingerprint(...)`（双跑期 optional，WI5 JobBuilder / WI6 IR 构建路径注入） | `runtime/checkpoint/CheckpointCoordinator.java` |
| 4 | 不变式注册表 | 新增公共方法已登记 `gate-inventory.json`（`TestRuntimeInvariantTableCompleteness` 两向相等门恢复绿） | `ai-dev/audits/nop-stream-invariants/gate-inventory.json` |

## 二、待迁移消费面（随执行面改造，归属 WI5/WI6）

| # | 消费面 | 现状语义 | 锚点 | 处置 | 归属 |
|---|---|---|---|---|---|
| 5 | 算子身份推导 | `StreamExecutionEnvironment` 内「显示名 + 出现序号」合成节点键 | `core/environment/StreamExecutionEnvironment.java:868-880`（E4 锚点） | DataStream API 各方法改为产出 IR 节点（id = API 确定性派生，规则对外文档化）；Transformation 图废止后该推导整体消失 | WI5（API 改造）/ WI6（废止） |
| 6 | operatorId 来源 | `operatorId = vertex.getName() != null ? vertex.getName() : vertexId`——取自 JobVertex 显示名（链拼接名） | `core/graph/PartitionedPlanGenerator.java:51` | PartitionedPlan 保留、生成输入改为 IR + 装配结果（design §3.8）；operatorId 取 IR 节点 id | WI6 |
| 7 | TaskLocation vertexId | `vertexId` 即 JobGraph 顶点键（链拼接名），checkpoint ACK 集合以它为键 | `core/checkpoint/TaskLocation.java:22-28`、`core/graph/PartitionedPlanGenerator.java:49-55` | IR 驱动的 JobGraph 顶点键 = 节点 id（design §3.4「checkpoint 状态路径、ledger 命名、指标标签统一使用 id」）；存量 checkpoint fixture 按 §三 处置 | WI6 |
| 8 | 状态路径 | `StatePath.forKeyedState(checkpointNamespace, epochId, ...)`——namespace 含 operator 身份面 | `core/common/state/shard/StatePath.java` | 随 #7 的身份键切换自然迁移；fixture 双读 | WI6 |
| 9 | 2PC ledger 命名 | ledger namespace 派生自算子身份（`TwoPhaseCommitSinkFunction` 默认实现 + 子类覆盖点） | `core/common/functions/sink/TwoPhaseCommitSinkFunction.java:154` 附近 | 同 #7；`TestTwoPhaseCommitSinkParallelismChangeRestoreE2E` 等既有 fixture 做双读验证 | WI6 |
| 10 | 指标标签 | 指标以顶点显示名为标签（运维面可观测） | runtime metrics 装配点 | IR 驱动后标签取节点 id；运维文档随 WI10 更新 | WI6/WI10 |

## 三、存量 checkpoint 兼容裁定

- **旧 manifest（仅 v1 指纹）**：IR 门跳过、v1 门照常——**双读兼容，无需迁移工具**（本轮已实现并有测试：`TestRestoreGate.legacyManifestSkipsIRGate`）。
- **旧 manifest 尝试在 IR 驱动新作业上恢复**：fail-fast 带结构差异摘要（`carriedIRFingerprintWithoutCurrentFailsClosed`）——语义即「显式迁移要求」，不做静默兼容（design §3.3）。
- **fixture 重生成**：既有 checkpoint fixture（`TestLegacyCheckpointFixtureGenerator` 面）保持 v1 形态即可被旧路径测试消费；IR 驱动路径的新 fixture 由 WI6 差分 harness 生成。**裁定：不交付独立迁移工具，defer 至 WI6 差分 harness 一并处理**（登记为 roadmap Open Question 的回答）。

## 四、验证

- `TestGraphIRFingerprint`（8 场景：逻辑变更不换指纹、改边/分区/状态 schema/提交协议 → 指纹变 + 差异摘要点名、跨版本显式不兼容、serde 往返）。
- `TestRestoreGate` 新增 4 场景（兼容对放行推进 counter、结构差异 fail-fast 带摘要、carried-但无 current fail-fast、legacy 跳过 IR 门）。
- 门禁：nop-stream-core 2019 测试 / nop-stream-runtime 1250+833 测试（2026-11-26，nop-ib job 记录）。

## 五、遗留

- Java API 确定性派生 id 的具体规则（design §3.4「等价于 DSL 路径」）在 WI5 API 改造时定义并文档化（本清单 #5）。
- infra 教训（本次排查发现并修复）：`.m2-repo` 缺失已安装 SNAPSHOT 会毒化 refresh（reactor dependency:list 需兄弟构件已安装）；`ModelRefresher` 每调用超时 15min 不可配置；ib-run 客户端两处 E2BIG + FINAL 写回缺失。均已修复（refresh 超时可配置默认 30min；诊断透出；一次性 `mvnq install -DskipTests` 补齐后 unresolved 归零）。
