# 2591 nop-stream 图 IR 与装配层落地执行计划

> Plan Status: active
> Last Reviewed: 2026-11-27
> Source: `ai-dev/backlog/nop-stream-graph-ir-roadmap.md`（执行拆分对象）；设计权威 `ai-dev/design/nop-stream/graph-ir-and-builder-design.md`；证据底账 `ai-dev/analysis/2026-11/2026-11-24-nop-stream-design-deep-analysis.md`（E1–E17/D1–D11）
> Related: `ai-dev/backlog/nop-stream-structure-refactor-roadmap.md`（先钉后拆方法论）、`nop-stream-r5-successors.md`、`nop-stream-migration-guide.md`

## Purpose

执行 graph-ir roadmap 的 WI1–WI10 直至收口：把 nop-stream 从「Transformation 活对象图驱动」迁移到「纯数据图 IR 驱动 + StreamJobBuilder 唯一装配点 + Provider 运行时」，达成 roadmap Purpose 的四条可判定状态。

## Current Baseline

> Outdated Note（2026-11-27）：以下「全部 todo / GraphIR 包不存在」是 2026-11-25 初始基线，仅保留为起点，不代表当前状态。当前 baseline 以 Phase 状态、roadmap 与 `ai-dev/analysis/2026-11/2026-11-27-nop-stream-deep-review.md` 为准。

- 2026-11-25 初始事实：roadmap 全部 WI 为 `todo`，无任何 IR 代码落地；`io.nop.stream.core.model.graph` 包不存在。
- 既有结构事实（分析底账锚点，已抽查复核 2026-11-25）：
  - `copyForSubtask` 主代码命中 31 个文件（operators 系为主）+ `OperatorChain`/`SerializationRoundTripCopy`。
  - `dagTopologyHash` 在 `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/StreamModel.java`、`StreamModelFingerprint`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/checkpoint/core/RestoreGates.java`。
  - `InputGate.readMultiChannel`（`core/execution/InputGate.java:731`）逐通道 50ms 阻塞轮询；`InputGateReadLoopBench` 仅有单通道档。
  - 用户可见消息含审计编号的文件：`DataStreamImpl`、`OverWindowOperator`、`EquiJoinOperator`、`PerKeyOrderedBuffer`、`TaskExecutor`、`JoinSideRecord`、`StreamExecutionEnvironment`（`NopStreamErrors` 已存在）。
  - `stream.xdef` 位于 `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/stream/`。
- 既有测试基线可用（nop-stream 全模块约 4718 个 @Test）；构建验证走 nop-ib 服务（AGENTS.md 约束），最终打包才用 mvn。
- GraphIR 主设计已过双子 agent 共识（roadmap E3：R1 2B+7M 全修复；R2 0B、2M 修复复核），WI2 人审门视为已过。

## Goals

- WI1–WI10 全部落地或显式 defer（M4 允许 defer），四个里程碑 M1–M4 达成。
- roadmap Purpose 四条可判定状态成立（IR 纯度门禁、IR 指纹恢复门、copyForSubtask 体系删除、差分钉绿 + DSL/fraud 行为不变）。

## Non-Goals

- checkpoint 协议本体与分布式形态（design §3.8）。
- 执行路径收敛（LOCAL/DISTRIBUTED 三分叉，归其既有裁决线 roadmap）。
- 模块边界类遗留（RD-05 等归 r5-successors）、功能声明面归 productization/xdsl-full-coverage roadmaps。
- 巨型类职责拆分。

## Scope

### In Scope

- roadmap WI1–WI10 全部执行项及其 owner-doc/design 随动更新（E5 文档债随 WI 结清）。

### Out Of Scope

- 见 Non-Goals。

## Execution Plan

### Phase 1 - WI1 前置止血（InputGate 修复 + 基准补盲 + 错误消息去审计编号）

Status: completed
Targets: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/InputGate.java`、`nop-benchmark/nop-benchmark-stream/.../InputGateReadLoopBench.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/exceptions/NopStreamErrors.java` 及 E17 锚点文件
Item Types: `Fix | Proof`

- [x] 修复 `readMultiChannel`：逐通道 50ms 阻塞轮询改为非阻塞轮转 + 统一 park（`InputChannel.readNonBlocking`，经 `read(0,...)` 虚派发保留 RemoteInputChannel 活性检查）；`isFinished()` 通道移出轮转集（对齐等待按既有 `markFinishedChannel` 逻辑处理）
- [x] `InputGateReadLoopBench` 增加多通道偏斜与已结束通道参数档（新增 `InputGateSkewReadLoopBench`，hot_idle_finished 四档：1_0_0/1_1_0/1_0_1/1_7_1）
- [x] 新增回归测试：「7 饱和 + 1 已结束」吞吐下界断言（≥ 饱和吞吐的 50%）——`TestInputGateSkewThroughput`（AtomicInteger 修 producer 计数可见性）
- [x] E17：`NopStreamErrors` 登记错误码并替换用户可见消息中的审计编号。**范围判据（机械可判定）**：仅清理进入**字符串字面量**的命中——异常 message / 错误码 `.param(...)` / `ConnectorParamDescriptor` 描述 / 用户可见 LOG 消息；纯代码注释/javadoc 中的编号不清理（避免 diff 膨胀）。门 = 完成后此 grep 退出为空（UTF-8 误匹配除外）：
  `grep -rnE '"[^"]*(R5 [A-Z]+-[0-9]|R6 [A-Z]+-[0-9]|F-[0-9][0-9]|C[0-9]-[0-9]{3}|KR-[0-9]|REG-[0-9]|R01 |plan [0-9]{4}|R4-[0-9]+|W-0[0-9]|P-REQ-[0-9]+|CRA 8\.43)[^"]*"' --include='*.java' nop-stream/*/src/main | grep -v 'UTF-8'`
  命中面横跨 core/runtime/connector 系/cep/flow/rocksdb（2026-11-25 清理前约 30 处字面量命中）
- [x] 吞吐探针入库：以 JMH 参数档 + 单元回归双形态重建入库（`InputGateSkewReadLoopBench` + `TestInputGateSkewThroughput`）
- [x] E4 联动：perf-360 `convergence.md` 与 perf-2279 `convergence-r2.md` 已双向补记重开原因与新证据锚点（原裁定在单通道测量范围内维持不变，重开仅限多通道偏斜面）

Exit Criteria:

- [x] 两探针场景（8 通道偏斜 / 7 饱和+1 已结束）吞吐恢复至饱和同量级——`TestInputGateSkewThroughput` 下界断言通过（nop-ib job-2：nop-stream-core 全量 2012 测试 0 failed，该测试 4269ms 含 4 秒测量窗口）
- [x] 「7 饱和 + 1 已结束」吞吐下界断言测试入库并通过
- [x] plan 内 E17 门 grep（字符串字面量面）输出为空（2026-11-26 复核）
- [x] 全部受影响模块 nop-ib check/test 绿（nop-stream-core 2012 测试绿 job-2；runtime 383 绿 2026-11-25；E17 清理后全模块编译绿）
- [x] owner doc 已同步：`docs-for-ai/03-modules/nop-stream.md` 并发契约段新增「多通道读取扫描语义」条目
- [x] `ai-dev/logs/` 当日条目已更新

### Phase 2 - WI2 GraphIR 数据模型与 canonical JSON

Status: completed
Targets: 新包 `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/graph/`、金样测试资源
Item Types: `Feature`

- [x] 定义纯数据 IR 类型（design §3.2 契约）：10 个类型落 `io.nop.stream.core.model.graph`（GraphIR/GraphNode/GraphStream/EdgePartitioning/KeyingSpec/WindowSpec/GraphSourceSpec/GraphSinkSpec/GraphStateDecl/GraphPatternSpec，@DataBean + TreeMap params 保证 map canonical 序）
- [x] `JsonTool` canonical 序列化 + 金样入库：`sample-ir.golden.json`（序列化实证为字母序属性 + 排序 map；金样经独立 javac/java 环境生成后钉入，round-trip 稳定测试覆盖）
- [x] IR 纯度门禁双落点：CI 内 `TestGraphIRPurity` + CLI `ai-dev/tools/check-stream-ir-purity.mjs`；红绿实证留档（注入 `io.nop.stream.core.operators.StreamMap` import → exit 1，移除 → exit 0）
- [x] WI2 人审门：复用 roadmap E3 既有共识（R1 2B+7M 全修复 / R2 0B、2M 修复复核），登记于当日 log

Exit Criteria:

- [x] 金样 JSON 入库且测试通过（nop-ib job-2：`TestGraphIRCanonicalJson` 全绿，含 canonical round-trip 与 params 排序 pin）
- [x] 门禁脚本存在且红绿实证留档
- [x] IR 包 import 扫描零违规（10 文件扫描，CLI exit 0）
- [x] WI2 人审门 E3 共识证据登记于当日 log（11-25.md owner 指令条目 + plan 2591 共识条目）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md` 新增「图 IR（GraphIR）」节（类型清单、设计权威指向、纯度门禁双落点、金样契约）
- [x] `ai-dev/logs/` 已更新

### Phase 3 - WI3 规范化编译器 normalize()

Status: completed
Depends: Phase 2
Targets: `io.nop.stream.core.model.graph` 编译器入口；`nop-stream-flow` `StreamModelDslBuilder` 改线；DataStream API 各方法体改造；金样资源
Item Types: `Feature | Fix`

- [x] **双编译通路裁定（Blocker 修复项）**：normalize（`io.nop.stream.flow.normalize.StreamModelNormalizer`）成为 DSL → IR 的唯一编译入口；程序化通路 = `GraphIRBuilder`（core，design §3.7 程序化用户直接构建 IR）。**两通路等价性已金样互钉**：`TestDualPathIREquivalence` 逐字节相同（job-3）。`StreamModelDslBuilder` **裁定为降级保留**（执行装配细节，WI6 摘除旧执行路径时收敛；最小 diff，留档本条）——执行面在 WI5 JobBuilder 就位前仍消费 Transformation 图，这正是双跑期形态。DSL 路径改线为 `_StreamModel → normalize() → IR`（`StreamModelDslBuilder` 不再作为 DSL 的编译通路——降级为 Java API 内部实现细节或删除，实施时按最小 diff 裁定并留档）；DataStream API 各方法体内直接产出 IR。**两通路等价性以金样互钉**：同一作业的 DSL 写法与 Java API 写法 canonical JSON 逐字节相同
- [x] 实现 normalize()（纯函数，输入 = stream.xml 声明树 XNode——bean 层 xpl-fn 已编译、声明文本不可逆（E-B1），故以持久化形态为输入）：keyBy 摊平进边 partitioning + 下游 keying、窗口/聚合/join 注册表使用点内联、默认值显式化、sink 提交协议显式声明化（consistencyCapability 枚举名 canonical 连字符派生）、checkpointParticipants → participant 标志、bean/xpl 保留为引用；sql/sqlTransform 显式 fail-fast 指向 WI9（无静默跳过）
- [x] canonical form 钉：keyBy 顶点 vs 边 partition HASH 逐字节相同（`TestStreamModelNormalizer.keyByVertexAndEdgePartitionAreByteIdentical`）；写序无关钉；Delta 合流同摘要实证（基线中 test-delta-base 与 test-delta-config-base 同一 SHA-256）
- [x] 既有 .stream.xml 全量 normalize 快照入库：50 个文件 SHA-256 基线钉于 `stream-corpus-normalize-baseline.properties`（`TestStreamCorpusNormalizeBaseline` 守护：清单缩水/语义漂移即红、additive 不红——偏离已留档）；2 个故意非法夹具登记 invalid-fixture、2 个 SQL 面登记 pending-wi9；再生成器 `CorpusBaselineGenerator`。**文件集定义（可 grep）**：`find . -name '*.stream.xml' -path '*_vfs*' -not -path '*/target/*' -not -path '*nop-lint*'`（nop-lint 的 xdsl-lint 测试夹具非法 DSL 模型，排除；以该命令输出清单入库为钉，2026-11-25 实测 50 个，与 roadmap 口径一致）

Exit Criteria:

- [x] canonical form 金样测试绿（job-8/21：keyBy 顶点 vs 边 partition、写序无关、Delta 合流同摘要全部逐字节相同）
- [x] DSL 通路与程序化 GraphIRBuilder 通路互钉绿（job-3：`TestDualPathIREquivalence` 逐字节相同；166 测试 0 failed）
- [x] `.stream.xml` 全量基线测试绿（job-21：334 测试 0 failed，含 corpus baseline；漂移语义：清单缩水/摘要漂移即红、additive 不红——偏离已留档）
- [x] normalize 为纯函数有测试佐证（normalizeIsDeterministic + corpus 逐文件双重 normalize 一致断言）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md`「图 IR（GraphIR）」节新增 normalize 编译器条目（输入形态 XNode、归一化规则、互钉与基线指针）；design §3.7 措辞与落地一致无需改动
- [x] `ai-dev/logs/` 已更新

### Phase 4 - WI4 uid 身份与 IR 指纹 v2、恢复门切换

Status: completed
Scope Note（2026-11-27）：本 Phase 的完成范围为指纹模型、恢复门原语与迁移清单；身份消费面 #5–#10、dagTopologyHash 清零、owner doc 随动已显式移交 Phase 6，不在 Phase 4 隐藏保留未完成项。
Depends: Phase 2, Phase 3
Targets: `stream.xdef`（id 必填，人审面走 E3 双子 agent 共识）、`GraphIRFingerprint`（新）、`RestoreGates`、身份消费面（TaskLocation/PartitionedPlanGenerator/状态路径/ledger/checkpoint fixture）
Item Types: `Feature | Fix | Decision`

- [x] **身份消费面残余移交登记（live repo 纠偏）**：`stream.xdef` 的节点 `id` 已是必填（`StreamTransformModel id="!string"`，stream.xdef:151-156），无需 xdef 结构收紧；运行时身份切换本体不在本 Phase 完成范围内，已移交 Phase 6。迁移清单：`ai-dev/analysis/2026-11/2026-11-26-nop-stream-wi4-identity-migration-list.md`（#5–#10 逐项锚点+处置+归属 WI）。若实施中发现确需 xdef 变更，才走 E3 人审；design §3.4/§3.6 的「id 必填收紧」措辞已按 docs bug 修正
- [x] `GraphIRFingerprint = SHA-256(canonicalJson(hashFace))` 落地（`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/graph/GraphIRFingerprint.java`）：哈希面 = 拓扑（id/kind/并行度/边集/partitioning/outputTag）+ keying + 窗口声明（窗口参数决定状态布局）+ states schema + participant/commitProtocol 声明；**bean/xpl 源码不参与**（逻辑变更 ≠ 结构变更，有正例测试）；hashFaceVersion 显式不兼容；diffSummary 结构差异摘要
- [x] `RestoreGates` 增设 IR 指纹门（双读兼容：legacy manifest 只带 v1 指纹 → IR 门跳过、v1 门仍生效；不兼容 fail-fast 带 `diffSummary`）；跨 hashFaceVersion 显式不兼容。**消费面事实**：`RestoreGates` 经 `StreamModelFingerprint` 间接消费；直接序列化点在 `CheckpointSerDe.java:289,630`——epoch manifest serde 格式随之变更，存量 manifest 兼容处置随 fixture 项一并裁定
- [x] 交付身份消费面迁移清单（见上 item；#5–#10 逐项锚点+处置；fixture 裁定：旧 v1 manifest 双读兼容无需迁移工具，IR 路径新 fixture 归 WI6 差分 harness——defer 已登记）
- [x] 存量 checkpoint 迁移工具：**defer**（双读兼容已覆盖 legacy manifest 恢复；IR 路径 fixture 由 WI6 差分 harness 生成；已登记于迁移清单 §三与 roadmap Open Questions 回答）
- [x] xdef 变更走 E3 双子 agent 对抗审查并留共识证据——**裁定：无 xdef 结构变更**（id 已必填，第 1 轮审查 #3 实测纠偏），无需人审；共识证据 = plan 审查记录 + 当日 log

Exit Criteria:

- [x] 正反例测试入库：`TestGraphIRFingerprint`（8 场景：改边/分区/状态 schema/提交协议 → 指纹变 + 差异摘要点名；bean/xpl 逻辑变更 → 指纹不变；跨版本显式不兼容；serde 往返）+ `TestRestoreGate` 4 场景（兼容对放行、结构差异 fail-fast 带摘要、carried-无-current fail-fast、legacy 跳过 IR 门）
- [x] 身份消费面、dagTopologyHash 与 owner doc 随动的残余 ownership 已登记并移交 Phase 6；本 Phase 不声称这些执行项已完成
- [x] 迁移清单交付且逐项有处置结论
- [x] xdef 无需结构变更的裁定/纠偏证据在当日 log（11-25/11-26 审查与纠偏条目）
- [x] design §3.4/§3.6 的 docs bug 措辞已修正；owner doc 的执行面随动归 Phase 6 验收
- [x] `ai-dev/logs/` 已更新

### Phase 5 - WI5 StreamJobBuilder 唯一装配点 + 算子 Provider 化

Status: completed
Depends: Phase 4
Targets: 新 `StreamJobBuilder`/`SubtaskCtx`/OperatorProvider（对照 nop-batch `IBatchLoaderProvider.setup`）、`GraphExecutionPlan`（ParallelismCheckable 三分支改声明属性、deepCopy 移出 plan build）、删除 `copyForSubtask`/`SerializationRoundTripCopy`/`SHAREABLE_LEAF_POOL`/`SimpleStreamOperatorFactory` 序列化分支
Item Types: `Feature | Fix`

- [x] `StreamJobBuilder` 消费 IR + 装配上下文产出 Provider 连线图；横切装配（checkpoint 回调、状态绑定、watermark、指标）显式化固定顺序
- [x] `ParallelismCheckable` 三分支改声明属性：source/sink shardable 声明 + builder 装配期 bean 类型探测写入 spec（DSL 可覆盖，setup 期不一致 fail-closed）
- [x] 删除 `copyForSubtask` 三态重载、`SerializationRoundTripCopy` 与 `SHAREABLE_LEAF_POOL`、`OperatorChain.deepCopy` 序列化路径、`SimpleStreamOperatorFactory` 序列化分支
- [x] xdef/IR 声明属性新增（shardable 等）走 E3 人审（R1 2B+2M+4m / R2 0B、Fresh-1 M 修复——共识达成，见 11-27 log）
- [x] Open Question 裁定：SubtaskCtx 不携带 checkpoint 上下文（barrier 对齐是 vertex 级关切，checkpoint 回调保持算子级——见 11-27 log）

Exit Criteria:

- [x] 全仓 grep `copyForSubtask` 主代码命中=0（2026-11-27 复核=0）
- [x] 既有并行度>1 测试全绿，含 UDF 实现 `ParallelismCheckable` 的部署门正反例（nop-stream-core 2021 测试绿 + 全模块 sweep）
- [x] E3 人审共识证据留档（11-27 log WI5 节）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md`「唯一装配点与 Provider 契约（WI5 落地）」节 + `GraphNode.shardable`/指纹投影随 E3 落地
- [x] `ai-dev/logs/` 已更新

### Phase 6 - WI6 执行路径切换至 IR 驱动、差分钉后摘除旧路径

Status: in progress
Implementation Slice Map（2026-11-27 调研落档；切片完成状态见下）:
- S-E1 fraud S1 IR launch E2E：**已完成**（TestS1IrLaunchE2E 绿；normalize keyBy 扇出/虚拟 window/bean 参数面三补全；
  UserHistoryEnricher PerSubtaskFactory；assignerFor canonical 映射——均见 11-27 log）。
  ungated S1 legacy E2E 88+ 绿确认零回归；gated 4 场景 multi-jvm infra 不可本地执行（watch-only）。
- S-E2 摘除：**进行中**——执行面设计盘点（2026-11-27）：
  ① DataStream API 直出 IR（WI3 裁定收尾）：DataStream/KeyedStream/WindowedStream/SingleOutputStreamOperator
  四 Impl 共 2232 行，各方法体内经 GraphIRBuilder 产出 IR 节点（函数对象经 AssemblyContext.functionById 绑定），
  env.execute 只消费 IR→IrJobGraphCompiler JobGraph；
  ② env.execute 摘除 compilePlans/buildStreamModel/populateStreamModel（StreamExecutionEnvironment:418-484/:577/:899）；
  ③ checkpoint/distributed 面：executeWithCheckpointEngine 改 IR 指纹 choke point（S-C 已落）+
  PartitionedPlan 输入改 IR+装配结果；RemoteTaskDeploySupport/JobCoordinatorMain/OpsJobManager 消费面随动；
  ④ dagTopologyHash 生产面清零（StreamModel.computeFingerprint/StreamModelFingerprint 新产出废止；
  v1 恢复门对 legacy manifest 保留）+ 测试面（TestEpochManifestPersistence:138/TestCheckpointManifestChecksum:78/
  TestStreamModelDeltaFingerprint）；⑤ WI4 迁移清单 #5–#10 销号（IR 顶点键已是 node id，legacy 侧随摘除消失）。
  语料迁移：119 个 env.execute 测试文件（106 经 StreamModelDslBuilder——builder 内部补 IR 编译后行为不变；
  其余为 core DataStream 编程面测试）。
- S-A 编译链：`IrJobGraphCompiler`——**已完成**（FORWARD/HASH 融合、keyBy KeySelectorPartitioner 路由、
  shardable 声明门、JobVertex.fromProvider、env.executeCompiledJobGraph seam、
  registerEdgePartitioner/多入边保留）
- S-B 差分 harness：**已完成**（`TestIrLegacyCheckpointDifferential` 三件比对 + keyed 恢复续跑钉；
  legacy 双跑绿）
- S-C IR 指纹注入：**已完成**（JobGraph.setGraphIRFingerprint + skeleton 单 choke point +
  buildEpochManifest 落 manifest）
- S-D 全 kind 接入：**已完成**（map/filter/flatMap/reduce/process/union/timestamps 内建；
  window/aggregate 声明式工厂；join/sideOutput/custom/cep 经 NodeKindResolver SPI + flow
  FlowKindResolvers；join 图重写 rewriteJoin + 多入边保留；IrStreamLauncher compiled-model
  functionById 绑定 + Xpl 适配器）。expr 聚合（fnId/expr）随 WI9。
- S-E 摘除：**进行中**——前置 fraud S1/S2 IR launch 验证（gated multi-jvm 场景需分布式 infra，
  ungated S1 E2E 88 测试绿确认无回归）；摘除 compilePlans 旧链/populateStreamModel/双键空间/
  dagTopologyHash 主代码清零（SerDe v1 门保留）；WI4 迁移清单 #5–#10 销号。
Depends: Phase 4, Phase 5, Phase 9
Targets: LOCAL 与 checkpoint 路径入口、`populateStreamModel`、双 StreamModel 键空间、差分 harness
Item Types: `Feature | Proof | Fix`

- [ ] 先双跑：v2 路径与旧路径对同一批作业，比对物三件（epoch manifest 逐字段 + 恢复后状态逐 key canonical sorted-key 形式 + 下游 sink 记录序列）逐位一致
- [ ] 差分 harness 沿用结构 roadmap WI10 方法论与 checkpoint fixture
- [ ] 差分归零后摘除旧编译入口；`populateStreamModel` 逆推与双键空间废止；`PartitionedPlan` 保留、输入改为 IR + 装配结果
- [ ] fraud S1/S2 gated 场景 4/4 绿
- [ ] **BLK-01 Provider 消费面**：远程 plan 构建、TM 部署、region 重启、checkpoint/2PC/enumerator 探测全部经统一 Provider 访问契约；provider-held 顶点远程构建与 region 重启回归绿，兼容层之外无直接首链访问
- [ ] **BLK-02 恢复门**：coordinator、本地 checkpoint、TM 恢复共用 IR 指纹门；legacy v1 双读规则显式保留，manifest 有 IR 指纹而 current 缺失时 fail-closed；三入口正反例测试入库
- [ ] **BLK-03/04 可编译与 SQL 补齐**：runtime 测试编译迁移到 IR API；`<sqlTransform>` 发现、normalize、IR launch、sink 输出端到端绿（WI9 验收联动）
- [ ] **声明契约对齐**：legacy builder fail-fast 能力逐项映射到 IR normalize/assembly，覆盖 source/sink 一致性、2PC participant、`ParallelismCheckable.validateParallelism`、SQL/aggregate/custom/window 配置；未支持项 typed fail，不静默跳过
- [ ] **DataStream/编译语义**：union 逐输入保留 partitioning 与边元数据；编译限定 sink 可达子图，断连节点处理有显式契约；`buildJobGraph` 与 `execute` 共用 partitioner 注册入口
- [ ] **keyBy 扇出 canonical 契约**：按 downstream 节点 id 确定性排序展开，首边保留原 id，派生 id 冲突 fail-fast；outputTag/flowControlPolicy/queueCapacity/receiveWindow/packetSize 等边级元数据完整保留；声明重排不改变 canonical JSON
- [ ] **身份与运行时探测**：FLIP-27 source 的 subtask 身份、coordinator 注册/注销、enumerator 探测统一消费 IR 节点身份；2PC 探测消费 sink 声明，不依赖模板链
- [ ] WI4 迁移清单 #5–#10 销号，`dagTopologyHash` 生产链清零（legacy v1 manifest 兼容读取保留）

Exit Criteria:

- [ ] 差分三件全绿留档
- [ ] 旧入口删除后全量测试绿（nop-ib；收口时 mvn）
- [ ] fraud S1/S2 gated 场景绿，或按 infra 缺口登记 watch-only 并以可本地执行的远程/region 回归补足
- [ ] BLK-01–04 全部关闭：Provider 消费者、三入口恢复门、`sqlTransform` E2E、runtime test-compile 均有独立可观察证据
- [ ] legacy/IR 声明校验矩阵无遗漏；Provider 顶点不绕过有效并行度能力校验
- [ ] keyBy 扇出 canonical 排序、派生 id 冲突与边级元数据保真均有正反例测试；声明重排前后 canonical JSON 一致
- [ ] identity/enumerator/2PC 从 IR 声明到运行时消费的接线验证通过
- [ ] owner doc 随动：执行路径/管线描述按 IR 驱动改写 `docs-for-ai/03-modules/nop-stream.md`，删除已失效生成器与序列化复制描述
- [x] `ai-dev/logs/` 已更新

### Phase 7 - WI7 边 schema 构建期校验（渐进）

Status: completed
Depends: Phase 3
Targets: `<schema>` 接入普通管道边、兼容性校验器
Item Types: `Feature`

- [x] 相邻边 schema 兼容性校验「有 schema 才校验」，形态对照 batch `.source(model)` 定位 + typed fail-fast（StreamEdgeSchemaValidator：原始声明面 in×out 全组合、outputTag/自环排除；builder build() + IR launch compiled-model 双入口；E3 R1/R2 共识 0B 0M——R1 2M 配对规则与挂载点裁定全落地，R2 3m 处置）

Exit Criteria:

- [x] schema 不兼容 DSL 构建期报错带定位（测试入库：TestEdgeSchemaValidation 6 场景——incompat 带边对+transform 锚定/缺字段点名/单侧声明跳过/悬空 id fail-fast/兼容对构建通过/IR 面同契约）
- [x] 无 schema 管道零行为变化（flow 347 全绿，既有测试零改动）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md` 新增「边 schema 声明（WI7）」条目 + stream.xdef 注释含演进约束（schema 入状态布局则须入 hash face 升位 ir-fp）
- [x] `ai-dev/logs/` 已更新

### Phase 8 - WI8 DSL v2 词汇表

Status: planned
Depends: Phase 5
Targets: `stream.xdef`（`as`/`input`、多输出 CEP、`<script>`、broadcast 可选）、Guide 归 `nop-stream-migration-guide.md`
Item Types: `Feature | Decision`

- [ ] 命名流绑定 + 多输出 CEP + 连接器体 `<script>` + broadcast 可选（依赖 WI5）
- [ ] Open Question 裁定：与现有 `<edges>` 的兼容期（一次性切换 vs 双读一版）
- [ ] fraud-s1 多输出 CEP 重写：链数 4→1 且行为差分一致

Exit Criteria:

- [ ] fraud-s1 重写后差分一致，链数 4→1 佐证留档
- [ ] delta 插入节点不触碰位置性边 id（验收测试）
- [ ] xdef 变更 E3 共识证据
- [ ] owner doc 随动：DSL v2 词汇表写入 `docs-for-ai/03-modules/nop-stream.md` / user-guide，迁移 Guide 归 `nop-stream-migration-guide.md`
- [x] `ai-dev/logs/` 已更新

### Phase 9 - WI9 SQL 编译器直出 IR

Status: in progress
Reopen Note（2026-11-27）：`<sql>` 入口已完成，但 `<sqlTransform>` IR 路径未命中声明节点，既有 187 个 sql 测试仅证明 legacy 行为；完成口径重开。
Depends: Phase 3
Targets: `nop-stream-sql` `StreamSqlCompiler`、`<sql>`/`<sqlTransform>` expand 路径
Item Types: `Feature | Fix`

- [x] `<sql>` 入口输出目标改为 GraphIR；expand 路径改走 IR 拼接；XML 回读路径删除（2026-11-27：SPI compileSqlNode/compileTransformNode 节点形态 primary；`SqlIrExpander` 在 normalize 前展开 `<sql>`——legacy splice 语义镜像；主代码 `XNode.parse` 编译器产物回读 grep=0，String 形态降级 deprecated wrapper）
- [ ] **BLK-03 修复 `<sqlTransform>` 发现路径**：展开器必须覆盖 `<transforms>` 内声明，不得只扫描 `<stream>` 直接子节点；补正例证明不再落到 WI9 fail-fast
- [ ] `<sqlTransform>` 端到端回归：从 DSL 入口经 expand → normalize → IR launch 到 sink 输出，结果与 legacy 路径一致

Exit Criteria:

- [x] 既有 sql 模块测试差分绿（187/187 全绿，String wrapper 兼容面零改动）
- [x] XML 回读路径删除（grep 主代码 0 命中）
- [x] 新增测试：`TestSqlIrLaunchE2E`（sql-entry IR launch 端到端 = legacy 窗口聚合行 a=4/b=2/b=4/c=1 + wi19 compiled product normalize IR 钉）
- [ ] 新增 `<sqlTransform>` IR launch E2E，结果与 legacy 展开一致
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md` normalize 节新增 WI9 SQL 面条目（`SqlIrExpander`/节点形态 SPI/IR launch 端到端钉）
- [x] `ai-dev/logs/` 已更新

### Phase 10 - WI10 全量收口与门禁固化

Status: planned
Targets: CI 三门禁、`docs-for-ai/03-modules/nop-stream.md`、user-guide、`04-reference/source-anchors.md`、design 三档改指向、vision §六随动修订
Item Types: `Proof | Decision`

- [ ] CI 三门禁：IR 纯度、canonical form 钉、`copyForSubtask` 零命中
- [ ] Provider 架构门：`JobVertex` 模板链与 Provider 互斥；兼容层之外禁止直接首链访问；远程构建、TM 部署、region 重启与 checkpoint 探测的 Provider 回归纳入 CI
- [ ] 声明对齐门：legacy builder 与 IR normalize/assembly 的校验矩阵可执行，Provider 路径不得跳过有效并行度能力检查；所有 IR 语义字段「消费或 typed fail」
- [ ] schema 语料门：真实 schema 覆盖不兼容、悬空、合法投影；owner doc 明确上游丢字段投影的接受/拒绝裁定
- [ ] 文档收口：module doc + user-guide 按 v2 形态改写；source-anchors STRM 锚点重钉；`core-design.md`/`graph-model-design.md`/`stream-dsl-design.md` 改指向本设计 + design README 阅读顺序；vision §六措辞随动
- [ ] `./mvnw clean install -T 1C` 全绿
- [ ] 独立 closure audit

Exit Criteria:

- [ ] 三门禁脚本入库且绿
- [ ] Provider 架构门与 legacy/IR 声明矩阵门通过，远程/region/恢复入口回归绿
- [ ] schema 语料覆盖三类结果且投影裁定已写入 owner doc
- [ ] 上述文档全部更新且 `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [ ] 全量构建绿
- [ ] 独立 closure audit 证据写入本 plan Closure 段

## Closure Gates

- [ ] WI1–WI10 全部 completed 或显式 defer（defer 项登记 successor/watch-only）
- [ ] 里程碑 M1–M4 状态行与 WI 状态一致
- [ ] roadmap Purpose 四条可判定状态逐条验证成立
- [ ] 三个 Open Questions 全部落裁定并登记
- [ ] 受影响 owner docs / design 全部同步，doc link checker 0 错
- [ ] 无被静默降级的 in-scope live defect
- [ ] Provider 消费者、恢复门与 legacy/IR 声明契约的 Blocker/Major 均有修复证据，不以 watch-only 替代
- [ ] 独立 closure audit 完成并记录证据
- [ ] `./mvnw clean install -T 1C` 全绿（最终打包场景）
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --severity high` 对全部受影响模块（core/runtime/flow/sql/cep/connector 系）退出码 0

## Deferred But Adjudicated

（暂无；WI4 存量 checkpoint 迁移工具、WI8 兼容期两项 Open Question 在对应 Phase 内裁定后落位）

## Non-Blocking Follow-ups

- （执行中登记）

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent:
- Evidence:
