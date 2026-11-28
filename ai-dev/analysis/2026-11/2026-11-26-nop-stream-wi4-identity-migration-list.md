# nop-stream WI4 身份消费面迁移清单（逐项处置）

> Status: closed（2026-11-29 全部消费面销号；销号证据 = `TestIrIdentityConsumptionFace` + `TestApiIdentityInsertionInvariance`，锚点见下表）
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

## 二、待迁移消费面（2026-11-29 全部销号——WI6 S-E2 摘除后身份键已统一为 IR 节点 id）

| # | 消费面 | 处置结论 | 销号证据 |
|---|---|---|---|
| 5 | 算子身份推导 | 旧「显示名 + 出现序号」推导随 Transformation 编译链摘除整体消失；DataStream API 四个 Impl 直出 IR，operator id = `ApiIrGraph.nextId(base, lineage)` 血缘确定性派生 | `TestApiIdentityInsertionInvariance`（无关分支插入身份不变/血缘变化合法反例/形状确定性） |
| 6 | operatorId 来源 | IR 路径 `IrJobGraphCompiler` 顶点 head=IR 节点 id，`PartitionedPlan.VertexPlan.operatorId == vertexId == 链头节点 id`（显示名 fallback 仅 legacy 顶点触达） | `TestIrIdentityConsumptionFace.partitionedPlanIdentityFacesAreIrNodeIds` |
| 7 | TaskLocation vertexId | JobGraph 顶点键 = `vertex.getId()` = 链头 IR 节点 id；checkpoint ACK 集合同键 | `TestIrIdentityConsumptionFace.vertexKeysAndChainMembersAreIrNodeIds`（链成员划分不重不漏钉） |
| 8 | 状态路径 | `StatePath.forKeyedState` 中性拼装 operatorId——上游传入已是节点 id（随 #7 自然迁移），无独立推导链需改 | `TestIrIdentityConsumptionFace` 顶点键钉 + `TestStatePath` 既有契约 |
| 9 | 2PC ledger 命名 | `TwoPhaseCommitSinkFunction.forTaskLocation(TaskLocation)` 钩子 + JDBC sink 以 location（节点 id）派生 namespace；`ledgerNamespace/ledgerTable` 入结构参数分类（进指纹） | `StructuralParamClassification`（ir-fp-4）+ `TestTwoPhaseCommitSinkParallelismChangeRestoreE2E` |
| 10 | 指标标签 | `MicrometerStreamTaskMetrics.TAG_VERTEX_ID` 注入值 = 顶点键 = 链头节点 id（IR 路径），语义已统一；运维文档措辞随 WI10 收口 | `TaskManager.java` 注入链 + 本表锚点；WI10 doc 项核对 |

双键空间废止钉：`TestIrIdentityConsumptionFace.irJobGraphCarriesNoStreamModel`（IR JobGraph.streamModel==null，v1 dagTopologyHash 生产不可达；`PartitionedPlan.fingerprint==null` 同类钉）。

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
