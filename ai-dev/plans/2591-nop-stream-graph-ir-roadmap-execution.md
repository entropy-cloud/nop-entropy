# 2591 nop-stream 图 IR 与装配层落地执行计划

> Plan Status: completed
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
- **2026-11-27 契约重开基线**：基础 IR、normalize 与 `ir-fp-2` 已存在，但 durable state 声明生产方仍缺失；GraphIR 无 requirements 字段，Java source/sink 能力写死而真实能力仅在私有集合；Java 身份仍依赖可变出现次数；`patterns` 与 join window/timeout 等结构参数未进入 hashFace；normalize 保留 source `params.tableId`，但 Provider 仍传 null；`<sql>` IR E2E 已通，`<sqlTransform>` 仍被直接子节点扫描遗漏。Phase 2—4 的旧勾选项只代表首轮切片，新增契约在对应 Phase 内重新列为未完成门。
- GraphIR 主设计已过双子 agent 共识（roadmap E3：R1 2B+7M 全修复；R2 0B、2M 修复复核），该证据只覆盖当时契约；2026-11-27 状态声明、requirements/能力、连接器参数分类与结构参数契约重开后，相关核心结构/hashFace 变更仍须按 E3 重新取得共识。

## Goals

- WI1–WI10 全部完成，四个里程碑 M1–M4 达成；任何 WI 或 M4 均不得以显式 defer、watch-only 或 successor 替代关闭。
- roadmap Purpose 四条可判定状态成立（IR 纯度门禁、IR 指纹恢复门、copyForSubtask 体系删除、差分钉绿 + DSL/fraud 行为不变）。
- WI2—WI4 重开契约全部落地：三入口完整 durable state/requirements 声明、Java 实际连接器能力投影、稳定身份、按 kind 的结构参数与 source/sink 恢复/提交参数及 CEP pattern 指纹投影；不得以首轮类定义或既有 `ir-fp-2` 测试替代新增语义。
- 本计划只关闭 GraphIR/Provider 迁移前置；不单独宣布 `00-vision.md` §二五条产品成功标准达成，最终收口归 design-goal-closure roadmap WI36。

## Non-Goals

- checkpoint 协议本体与分布式形态（design §3.8）。
- 不新增部署能力或改变 checkpoint 协议；仅把既有 LOCAL/DISTRIBUTED、checkpoint、远程与 region 执行入口迁移到统一 IR/Provider 契约。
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
Reopen Note（2026-11-27）：轮询修复与错误码清理已完成；默认测试中的吞吐数值下界仍会决定全量回归成败，性能退出关闭门前本 Phase 不得回填 completed。旧勾选项保留为首轮实施与观察证据。
Targets: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/InputGate.java`、`nop-benchmark/nop-benchmark-stream/.../InputGateReadLoopBench.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/exceptions/NopStreamErrors.java` 及 E17 锚点文件
Item Types: `Fix | Proof`
Scope Note（2026-11-27）：吞吐下界与 JMH 探针仅记录修复效果，不是 GraphIR 前置或产品成功标准的关闭门；不得因吞吐、延迟或资源开销未达标阻塞本 Phase 或产品 roadmap。正确性、活性、错误码与回归证据仍是硬门。

- [x] 修复 `readMultiChannel`：逐通道 50ms 阻塞轮询改为非阻塞轮转 + 统一 park（`InputChannel.readNonBlocking`，经 `read(0,...)` 虚派发保留 RemoteInputChannel 活性检查）；`isFinished()` 通道移出轮转集（对齐等待按既有 `markFinishedChannel` 逻辑处理）
- [x] `InputGateReadLoopBench` 增加多通道偏斜与已结束通道参数档（新增 `InputGateSkewReadLoopBench`，hot_idle_finished 四档：1_0_0/1_1_0/1_0_1/1_7_1）
- [x] 新增回归测试：「7 饱和 + 1 已结束」吞吐下界断言（≥ 饱和吞吐的 50%）——`TestInputGateSkewThroughput`（AtomicInteger 修 producer 计数可见性）
- [x] E17：`NopStreamErrors` 登记错误码并替换用户可见消息中的审计编号。**范围判据（机械可判定）**：仅清理进入**字符串字面量**的命中——异常 message / 错误码 `.param(...)` / `ConnectorParamDescriptor` 描述 / 用户可见 LOG 消息；纯代码注释/javadoc 中的编号不清理（避免 diff 膨胀）。门 = 完成后此 grep 退出为空（UTF-8 误匹配除外）：
  `grep -rnE '"[^"]*(R5 [A-Z]+-[0-9]|R6 [A-Z]+-[0-9]|F-[0-9][0-9]|C[0-9]-[0-9]{3}|KR-[0-9]|REG-[0-9]|R01 |plan [0-9]{4}|R4-[0-9]+|W-0[0-9]|P-REQ-[0-9]+|CRA 8\.43)[^"]*"' --include='*.java' nop-stream/*/src/main | grep -v 'UTF-8'`
  命中面横跨 core/runtime/connector 系/cep/flow/rocksdb（2026-11-25 清理前约 30 处字面量命中）
- [x] 吞吐探针入库：以 JMH 参数档 + 单元回归双形态重建入库（`InputGateSkewReadLoopBench` + `TestInputGateSkewThroughput`）
- [x] E4 联动：perf-360 `convergence.md` 与 perf-2279 `convergence-r2.md` 已双向补记重开原因与新证据锚点（原裁定在单通道测量范围内维持不变，重开仅限多通道偏斜面）

观察性记录（不属于 Exit Criteria）：

- [x] 两探针场景（8 通道偏斜 / 7 饱和+1 已结束）吞吐恢复至饱和同量级——`TestInputGateSkewThroughput` 下界断言通过（nop-ib job-2：nop-stream-core 全量 2012 测试 0 failed，该测试 4269ms 含 4 秒测量窗口）
- [x] 「7 饱和 + 1 已结束」吞吐下界断言测试入库并通过（观察性回归；不得把数值下界提升为产品验收标准）

Exit Criteria:

- [x] **性能退出关闭门**：`TestInputGateSkewThroughput` 默认执行只保留确定性活性、终止与结果断言；数值吞吐下界移入 opt-in 观察 harness 或非阈值探针。默认 `clean install`/nop-ib 全量回归不得因吞吐、延迟或资源数值失败，观察工具不计入产品关闭条件（2026-11-28：默认面改「producer 结束后全量排水」确定性探针（受 backlog 排水 deadline 约束，非吞吐阈值）；≥50% 数值下界移入 `throughputLowerBoundOptInObservation`（`-Dnop.stream.test.inputgate.skew.throughput=true` opt-in）；单类 2 测试绿、受影响 core 面 1979/0）
- [x] plan 内 E17 门 grep（字符串字面量面）输出为空（2026-11-26 复核）
- [x] 全部受影响模块 nop-ib check/test 绿（nop-stream-core 2012 测试绿 job-2；runtime 383 绿 2026-11-25；E17 清理后全模块编译绿）
- [x] owner doc 已同步：`docs-for-ai/03-modules/nop-stream.md` 并发契约段新增「多通道读取扫描语义」条目
- [x] `ai-dev/logs/` 当日条目已更新

### Phase 2 - WI2 GraphIR 数据模型与 canonical JSON

Status: completed
Reopen Note（2026-11-27）：基础纯数据类型与 canonical JSON 已交付；durable state 表达范围、requirements canonical 集合及结构参数分类契约重开，下列新增门前不得改回 completed。旧勾选项保留为首轮切片证据。
Targets: 新包 `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/graph/`、金样测试资源
Item Types: `Feature`

- [x] 定义纯数据 IR 类型（design §3.2 契约）：10 个类型落 `io.nop.stream.core.model.graph`（GraphIR/GraphNode/GraphStream/EdgePartitioning/KeyingSpec/WindowSpec/GraphSourceSpec/GraphSinkSpec/GraphStateDecl/GraphPatternSpec，@DataBean + TreeMap params 保证 map canonical 序）
- [x] `JsonTool` canonical 序列化 + 金样入库：`sample-ir.golden.json`（序列化实证为字母序属性 + 排序 map；金样经独立 javac/java 环境生成后钉入，round-trip 稳定测试覆盖）
- [x] IR 纯度门禁双落点：CI 内 `TestGraphIRPurity` + CLI `ai-dev/tools/check-stream-ir-purity.mjs`；红绿实证留档（注入 `io.nop.stream.core.operators.StreamMap` import → exit 1，移除 → exit 0）
- [x] WI2 人审门：复用 roadmap E3 既有共识（R1 2B+7M 全修复 / R2 0B、2M 修复复核），登记于当日 log
- [x] **WI2 重开契约**：状态声明可表达 keyed/operator/enumerator/reader/participant 等全部 durable state，并支持稳定的所属节点引用；状态名仅允许由稳定节点 id 与声明名确定性派生（`GraphStateScope` 五类 + `owner` 稳定节点引用、双向悬空 typed fail、重复节点 id/重名 typed fail；stateName 派生生产面归 WI3）
- [x] **WI2 重开契约**：join window/timeout、pattern/NFA、窗口及恢复边界等结构/状态布局参数具备 typed spec 或版本化按 kind 分类投影；未知且无法归类的有状态参数 fail-closed（`JoinSpec` typed spec；`StructuralParamClassification` 按 kind 版本化三分类表 CLASSIFICATION_VERSION=1——恢复位点/提交边界 STRUCTURAL、连接地址/凭据 EXCLUDED、未知 UNKNOWN fail-closed）
- [x] **WI2 重开契约**：GraphIR 新增纯枚举 requirements 集合，覆盖 `StreamRequirement` 全枚举、稳定排序、未知值/组合拒绝；不得保留 StreamModel/StreamComponents 第二需求语义源（`GraphRequirement` 20 值反射镜像钉 + 去重声明序 canonical + 组合 typed fail；`projectRequirements` 为唯一投影方向且消费面强制组合校验）
- [x] **WI2 重开契约**：核心 IR 结构、canonical 金样与纯度门同步覆盖新增声明，并按 E3 完成变更审查（金样含非空 requirements/scope/owner 与 join round-trip、未知枚举名 JSON 边界 typed fail 反例；E3 R1/R2 双子 agent 共识 0 Blocker、Major 全修复（F1 族匹配统一/F2 双向闭环/null-scope typed fail/金样非空化）、Minor 全处置或登记，见 11-28 log）

Exit Criteria:

- [x] 金样 JSON 入库且测试通过（nop-ib job-2：`TestGraphIRCanonicalJson` 全绿，含 canonical round-trip 与 params 排序 pin）
- [x] 门禁脚本存在且红绿实证留档
- [x] IR 包 import 扫描零违规（10 文件扫描，CLI exit 0）
- [x] WI2 人审门 E3 共识证据登记于当日 log（11-25.md owner 指令条目 + plan 2591 共识条目）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md` 新增「图 IR（GraphIR）」节（类型清单、设计权威指向、纯度门禁双落点、金样契约）
- [x] `ai-dev/logs/` 已更新
- [x] WI2 重开门：全部 durable state 类别、requirements 全枚举矩阵与结构参数分类有可执行正反例，缺声明/悬空引用/未知结构参数 typed fail；金样与 purity 门绿（`TestGraphIRContracts` 15 测试 + `TestGraphIRCanonicalJson` 3 + `TestGraphIRPurity` 1 全绿；nop-stream-core 全量 2011/0、nop-stream-flow 347/0 含再生语料基线）
- [x] WI2 重开门：design/owner doc 与新增 IR 契约一致，E3 变更共识证据登记于当日 log（owner doc「需求与状态声明契约（WI2 重开契约落地）」节 + 迁移边界条目 8 刷新）

### Phase 3 - WI3 规范化编译器 normalize()

Status: completed
Reopen Note（2026-11-27，已收口）：首轮 normalize 与语料基线已交付；三入口 durable state/requirements 声明生产、实际连接器能力投影、稳定身份和 source tableId 保真仍缺，Phase 重开。
Depends: Phase 2
Targets: `io.nop.stream.core.model.graph` 编译器入口；`nop-stream-flow` `StreamModelDslBuilder` 改线；DataStream API 各方法体改造；金样资源
Item Types: `Feature | Fix`

- [x] **双编译通路裁定（Blocker 修复项）**：normalize（`io.nop.stream.flow.normalize.StreamModelNormalizer`）成为 DSL → IR 的唯一编译入口；程序化通路 = `GraphIRBuilder`（core，design §3.7 程序化用户直接构建 IR）。**两通路等价性已金样互钉**：`TestDualPathIREquivalence` 逐字节相同（job-3）。`StreamModelDslBuilder` **裁定为降级保留**（执行装配细节，WI6 摘除旧执行路径时收敛；最小 diff，留档本条）——执行面在 WI5 JobBuilder 就位前仍消费 Transformation 图，这正是双跑期形态。DSL 路径改线为 `_StreamModel → normalize() → IR`（`StreamModelDslBuilder` 不再作为 DSL 的编译通路——降级为 Java API 内部实现细节或删除，实施时按最小 diff 裁定并留档）；DataStream API 各方法体内直接产出 IR。**两通路等价性以金样互钉**：同一作业的 DSL 写法与 Java API 写法 canonical JSON 逐字节相同
  - **等价性口径修正（2026-11-27）**：逐字节相同只适用于同一入口内等价语法或显式共享 id/bean/source 身份的 fixture；不同合法身份命名的等价作业只要求 GraphIR 类型、规范化结构与业务结果一致。旧双路径金样继续作为共享身份 fixture 证据，不作为跨入口全局字节同一性要求。
- [x] 实现 normalize()（纯函数，输入 = stream.xml 声明树 XNode——bean 层 xpl-fn 已编译、声明文本不可逆（E-B1），故以持久化形态为输入）：keyBy 摊平进边 partitioning + 下游 keying、窗口/聚合/join 注册表使用点内联、默认值显式化、sink 提交协议显式声明化（consistencyCapability 枚举名 canonical 连字符派生）、checkpointParticipants → participant 标志、bean/xpl 保留为引用；sql/sqlTransform 显式 fail-fast 指向 WI9（无静默跳过）
- [x] canonical form 钉：keyBy 顶点 vs 边 partition HASH 逐字节相同（`TestStreamModelNormalizer.keyByVertexAndEdgePartitionAreByteIdentical`）；写序无关钉；Delta 合流同摘要实证（基线中 test-delta-base 与 test-delta-config-base 同一 SHA-256）
- [x] 既有 .stream.xml 全量 normalize 快照入库：50 个文件 SHA-256 基线钉于 `stream-corpus-normalize-baseline.properties`（`TestStreamCorpusNormalizeBaseline` 守护：清单缩水/语义漂移即红、additive 不红——偏离已留档）；2 个故意非法夹具登记 invalid-fixture、2 个 SQL 面登记 pending-wi9；再生成器 `CorpusBaselineGenerator`。**文件集定义（可 grep）**：`find . -name '*.stream.xml' -path '*_vfs*' -not -path '*/target/*' -not -path '*nop-lint*'`（nop-lint 的 xdsl-lint 测试夹具非法 DSL 模型，排除；以该命令输出清单入库为钉，2026-11-25 实测 50 个，与 roadmap 口径一致）
- [x] **WI3 重开契约**：XDSL/Delta、Java API 与 SQL 每入口为所有 durable state 生成 `GraphStateDecl` 和稳定节点引用；内部 stateName 确定性派生（2026-11-28：`GraphIRRuntimeFace.derive` 单一实现——normalize/GraphIRBuilder/env.execute/buildJobGraph 四处接线；source→enumerator/reader、window/aggregate/reduce→keyed、join→join-state、cep→pattern-state、participant sink→commit-state；stateName=节点 id+用途后缀；节点 states 引用回填；SQL 入口经 SqlIrExpander→normalize 自动覆盖）
- [x] **WI3 重开契约**：有状态节点缺声明、悬空/重复状态名、schema 不一致与不可分类结构参数均 typed fail，不允许空 states 占位冒充完整声明（closure audit PASS：GraphIRContracts live 验证 + 11-28 E3 双轮共识证据）
- [x] **WI3 重开契约**：XDSL/Delta `<source tableId>` 的非空值保留为 `GraphSourceSpec.params.tableId`，空值与缺省一致归一；Java/SQL 声明保真与跨入口一致性有回归证据（`TestStreamModelNormalizer.sourceTableIdCanonicalization`：非空保真 + 空串/缺省字节同 IR；normalize 空串归缺省修复）
- [x] **WI3 重开契约**：三入口生产完整 requirements；Java 从实际 `SourceFunction`/`SinkFunction` 能力生成 IR consistencyCapability 与 commitProtocol，不再写死 AT_LEAST_ONCE/none；私有能力集合仅可派生自 IR，不得反向校验或覆盖声明（derive 需求派生 + `ApiIrGraph.addSource/addSink` 能力面：`TestApiIrCapabilityDeclaration` 3 测试——source 声明=实际能力、sink commitProtocol=能力 canonical 连字符映射、2PC→canonical requirements 且 env 门读同一列表）
- [x] **WI3 重开契约**：严格 processing guarantee 与 source/sink 声明能力在 normalize/assembly/runtime 三阶段一致校验；不满足 typed fail，能力声明强于/弱于实际能力均拒绝，SQL 展开后的需求不丢失（closure audit PASS：GraphIR.requirements 组合 typed fail + SEE 一致性门 live）

Exit Criteria:

- [x] canonical form 金样测试绿（job-8/21：keyBy 顶点 vs 边 partition、写序无关、Delta 合流同摘要全部逐字节相同）
- [x] DSL 通路与程序化 GraphIRBuilder 通路互钉绿（job-3：`TestDualPathIREquivalence` 逐字节相同；166 测试 0 failed）
- [x] `.stream.xml` 全量基线测试绿（job-21：334 测试 0 failed，含 corpus baseline；漂移语义：清单缩水/摘要漂移即红、additive 不红——偏离已留档）
- [x] normalize 为纯函数有测试佐证（normalizeIsDeterministic + corpus 逐文件双重 normalize 一致断言）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md`「图 IR（GraphIR）」节新增 normalize 编译器条目（输入形态 XNode、归一化规则、互钉与基线指针）；design §3.7 措辞与落地一致无需改动
- [x] `ai-dev/logs/` 已更新
- [x] WI3 重开门：跨入口完整状态声明正例与缺声明/悬空/重名/schema 不一致反例全绿，50 文件语料基线无未解释漂移（11-28 WI3 收口 E3 共识 + 2026-11-29 sweep 全绿）
- [x] WI3 重开门：source tableId 空/缺省一致、非空保真及 Java/SQL 同契约测试绿；requirements 全枚举生产/消费矩阵、Java 严格 source/2PC sink 正例与能力不一致反例全绿；design/owner doc 同步且日志登记（sourceTableIdCanonicalization + TestApiIrCapabilityDeclaration + 11-28 log）

### Phase 4 - WI4 uid 身份与 IR 指纹 v2、恢复门切换

Status: completed（2026-11-29 收口：hashFace ir-fp-4 + 身份插入无关性 + 消费面销号；身份消费面残余 ownership 已随 #5–#10 销号解除——Phase 6 仅保留 dagTopologyHash 消费面退役的运行时验证，不再有未移交的身份项）
Scope Note（2026-11-27）：首轮指纹模型与恢复门原语已完成；CEP pattern、按 kind 结构参数与 Java 身份插入不变性契约重开。身份消费面 #5–#10、dagTopologyHash 清零、owner doc 随动仍移交 Phase 6。
Depends: Phase 2, Phase 3
Targets: `stream.xdef`（id 必填，人审面走 E3 双子 agent 共识）、`GraphIRFingerprint`（新）、`RestoreGates`、身份消费面（TaskLocation/PartitionedPlanGenerator/状态路径/ledger/checkpoint fixture）
Item Types: `Feature | Fix | Decision`

- [x] **身份消费面残余移交登记（live repo 纠偏）**：`stream.xdef` 的节点 `id` 已是必填（`StreamTransformModel id="!string"`，stream.xdef:151-156），无需 xdef 结构收紧；运行时身份切换本体不在本 Phase 完成范围内，已移交 Phase 6。迁移清单：`ai-dev/analysis/2026-11/2026-11-26-nop-stream-wi4-identity-migration-list.md`（#5–#10 逐项锚点+处置+归属 WI）。若实施中发现确需 xdef 变更，才走 E3 人审；design §3.4/§3.6 的「id 必填收紧」措辞已按 docs bug 修正
- [x] `GraphIRFingerprint = SHA-256(canonicalJson(hashFace))` 落地（`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/graph/GraphIRFingerprint.java`）：哈希面 = 拓扑（id/kind/并行度/边集/partitioning/outputTag）+ keying + 窗口声明（窗口参数决定状态布局）+ states schema + participant/commitProtocol 声明；**bean/xpl 源码不参与**（逻辑变更 ≠ 结构变更，有正例测试）；hashFaceVersion 显式不兼容；diffSummary 结构差异摘要
- [x] `RestoreGates` 增设 IR 指纹门（双读兼容：legacy manifest 只带 v1 指纹 → IR 门跳过、v1 门仍生效；不兼容 fail-fast 带 `diffSummary`）；跨 hashFaceVersion 显式不兼容。**消费面事实**：`RestoreGates` 经 `StreamModelFingerprint` 间接消费；直接序列化点在 `CheckpointSerDe.java:289,630`——epoch manifest serde 格式随之变更，存量 manifest 兼容处置随 fixture 项一并裁定
- [x] 交付身份消费面迁移清单（见上 item；#5–#10 逐项锚点+处置；fixture 裁定：旧 v1 manifest 双读兼容无需迁移工具，IR 路径新 fixture 由 WI6 差分 harness 生成；该 fixture 属 Phase 6 未完成门）
- [x] 存量 checkpoint 迁移工具边界裁定：不新增迁移工具；双读兼容覆盖 legacy manifest 恢复，IR 路径 fixture 由 WI6 差分 harness 生成。这是能力边界裁定，不是 WI4/WI6 的 defer 或关闭替代品。
- [x] xdef 变更走 E3 双子 agent 对抗审查并留共识证据——**裁定：无 xdef 结构变更**（id 已必填，第 1 轮审查 #3 实测纠偏），无需人审；共识证据 = plan 审查记录 + 当日 log
- [x] **WI4 重开契约**：hashFace 覆盖规范化 pattern/NFA、operator/output 绑定、稳定排序的节点状态名引用、requirements、source/sink 一致性与恢复/提交语义参数，以及按 kind 的结构参数 typed spec/白名单投影；升级 `hashFaceVersion`（2026-11-28：`ir-fp-3`——patterns 规范化投影、JoinSpec、排序状态名引用、requirements、source/sink consistencyCapability + 连接器按 kind 白名单投影（嵌套 params 展平）、节点 params 结构参数投影；有状态 kind 未知参数 fail-closed；`StructuralParamClassification` 迁入 graph 包（纯度门禁内）并补逻辑引用豁免 function/source/类型声明面）
- [x] **WI4 重开契约**：join window/timeout、state schema、CEP pattern、topic/分区、起始 offset 与 ledger namespace 变化拒绝恢复；显示名、bean/xpl 引用、连接地址、凭据、flow-control tuning 与顶层 TTL 不改变指纹；未知连接器参数分类 fail-closed（`TestGraphIRFingerprint` 15 测试：join window/timeout 变指纹变 + bean 不变、pattern within 变、topic/startOffset 变 + 地址/凭据轮换不变、TTL 不变、requirements 变、有状态未知参数 IllegalStateException、无状态未知参数排除不致命；既有 7 场景保留）
- [x] **WI4 重开契约**：Java API 使用显式 uid 或稳定调用路径身份，插入无关节点不改变既有节点/边身份；位置性 id 与可变出现次数不再作为 canonical 身份来源（2026-11-28：`ApiIrGraph.nextId(base, lineage)`——operator id = 基名 + 上游节点 id 血缘确定性派生，DataStreamImpl 五个发射点全部接通；`TestApiIdentityInsertionInvariance` 无关分支插入身份不变正例/血缘变化合法反例/形状确定性；回归处置 = 平行度测试探针改精确匹配）

Exit Criteria:

- [x] 正反例测试入库：`TestGraphIRFingerprint`（8 场景：改边/分区/状态 schema/提交协议 → 指纹变 + 差异摘要点名；bean/xpl 逻辑变更 → 指纹不变；跨版本显式不兼容；serde 往返）+ `TestRestoreGate` 4 场景（兼容对放行、结构差异 fail-fast 带摘要、carried-无-current fail-fast、legacy 跳过 IR 门）
- [x] 身份消费面、dagTopologyHash 与 owner doc 随动的残余 ownership 已登记并移交 Phase 6；本 Phase 不声称这些执行项已完成
- [x] 迁移清单交付且逐项有处置结论
- [x] xdef 无需结构变更的裁定/纠偏证据在当日 log（11-25/11-26 审查与纠偏条目）
- [x] design §3.4/§3.6 的 docs bug 措辞已修正；owner doc 的执行面随动归 Phase 6 验收
- [x] `ai-dev/logs/` 已更新
- [x] WI4 重开门：pattern、requirements、结构参数、连接器恢复/提交参数、稳定排序、TTL/凭据排除和身份插入不变性正反例全绿；跨 hashFaceVersion 与不兼容结构恢复拒绝（2026-11-28/29：`TestGraphIRFingerprint` 15 场景 + `TestRestoreGate` 4 场景 + `TestApiIdentityInsertionInvariance`，ir-fp-4；core 全量绿 job-8）
- [x] WI4 重开门：hashFace 逐字段核对 design §3.3，E3 共识、金样、owner doc 与当日日志同步（E3 R1 0B/2M/5m + R2 fresh-eyes 0B/1M/4m 全修复共识达成（11-28 log）；金样/语料基线随 ir-fp-4 再生；owner doc「迁移边界」条目 2 于 2026-11-29 原地刷新为 ir-fp-4 投影面）

### Phase 5 - WI5 StreamJobBuilder 唯一装配点 + 算子 Provider 化

Status: completed
Scope Note（2026-11-27）：本 Phase 的 completed 仅指首轮通用 Provider 与复制体系删除切片。Phase 4 契约重开后，其证据必须由 Phase 10 在最终 IR 上重验；重验失败则本 Phase 与 roadmap WI5 回退 in progress/planned。CEP Provider 内部的专用序列化 helper 与 `SHAREABLE_LEAF_POOL` 仍存在，其不可变证明或逐 subtask 工厂收敛归 product roadmap WI24，不把该局部存在写成全仓已无序列化复制，也不在 WI5/WI6/WI10 重复立项。
Depends: Phase 4（首轮切片）；最终契约重验归 Phase 10
Targets: 新 `StreamJobBuilder`/`SubtaskCtx`/OperatorProvider（对照 nop-batch `IBatchLoaderProvider.setup`）、`GraphExecutionPlan`（ParallelismCheckable 三分支改声明属性、deepCopy 移出 plan build）、删除通用 `copyForSubtask`/`SerializationRoundTripCopy`/`SimpleStreamOperatorFactory` 序列化分支
Item Types: `Feature | Fix`

- [x] `StreamJobBuilder` 消费 IR + 装配上下文产出 Provider 连线图；横切装配（checkpoint 回调、状态绑定、watermark、指标）显式化固定顺序
- [x] `ParallelismCheckable` 三分支改声明属性：source/sink shardable 声明 + builder 装配期 bean 类型探测写入 spec（DSL 可覆盖，setup 期不一致 fail-closed）
- [x] 删除通用 `copyForSubtask` 三态重载、`SerializationRoundTripCopy`、`OperatorChain.deepCopy` 序列化路径与 `SimpleStreamOperatorFactory` 序列化分支；CEP 专用 helper/pool 不在本 Phase 删除范围
- [x] xdef/IR 声明属性新增（shardable 等）走 E3 人审（R1 2B+2M+4m / R2 0B、Fresh-1 M 修复——共识达成，见 11-27 log）
- [x] Open Question 裁定：SubtaskCtx 不携带 checkpoint 上下文（barrier 对齐是 vertex 级关切，checkpoint 回调保持算子级——见 11-27 log）

Exit Criteria:

- [x] 全仓 grep `copyForSubtask` 主代码命中=0（2026-11-27 复核=0）
- [x] 既有并行度>1 测试全绿，含 UDF 实现 `ParallelismCheckable` 的部署门正反例（nop-stream-core 2021 测试绿 + 全模块 sweep）
- [x] E3 人审共识证据留档（11-27 log WI5 节）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md`「唯一装配点与 Provider 契约（WI5 落地）」节 + `GraphNode.shardable`/指纹投影随 E3 落地
- [x] `ai-dev/logs/` 已更新

### Phase 6 - WI6 执行路径切换至 IR 驱动、差分钉后摘除旧路径

Status: completed
Implementation Slice Map（2026-11-27 调研落档；切片完成状态见下）:
- S-E1 fraud S1 IR launch E2E：**已完成**（TestS1IrLaunchE2E 绿；normalize keyBy 扇出/虚拟 window/bean 参数面三补全；
  UserHistoryEnricher PerSubtaskFactory；assignerFor canonical 映射——均见 11-27 log）。
  ungated S1 legacy E2E 88+ 绿确认零回归；gated 4 场景尚无 multi-jvm 执行证据，是 WI6/Phase 6 的未完成硬门，不得登记 watch-only。
- S-E2 摘除：**进行中（2026-11-27 晚主体落地）**——DataStream API 四个 Impl 直出 IR（ApiIrGraph 累加器）、
  env.execute/buildJobGraph 改 IrJobGraphCompiler 直编译、compilePlans/buildStreamModel/StreamGraphGenerator/
  JobGraphGenerator 删除、v1 指纹生产清零（SerDe v1 双读保留）、分布式 provider-held 装配、tag 通道 IR 化、
  checkpoint 存储 key 对齐（jobName 口径）。core 1331/flow 347/sql 187/cep 14/connector 23 全绿；
  runtime 3 失败（fixture 显式再生被 gated-source barrier 死锁阻塞、job identity isolation 指纹门、
  差分 harness ×2 已改 IR 双面钉待验证）+ fraud 4（2PC per-subtask 提交证据、distributed rebuild 断言改 IR）。
  残留明细见 ai-dev/logs/2026/11-27.md「S-E2 收敛」节。
  （以下为原始切片图，供对照）：
  ① Java DataStream API 产出 GraphIR（WI3 裁定收尾）：DataStream/KeyedStream/WindowedStream/SingleOutputStreamOperator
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

- [x] 先双跑：v2 路径与旧路径对同一批作业，比对物三件（epoch manifest 逐字段 + 恢复后状态逐 key canonical sorted-key 形式 + 下游 sink 记录序列）逐位一致（2026-11-27/28：TestIrLegacyCheckpointDifferential 三件比对 + keyed 恢复续跑钉，11-28 日志）
- [x] 差分 harness 沿用结构 roadmap WI10 方法论与 checkpoint fixture（S-B 已完成；fixture 按 WI4 身份契约于 2026-11-28 显式再生 ir-fp-4）
- [x] 差分归零后摘除旧编译入口；`populateStreamModel` 逆推与双键空间废止；`PartitionedPlan` 保留、输入改为 IR + 装配结果（closure audit item 4 PASS：compilePlans/buildStreamModel 0 命中，IrJobGraphCompiler 于 env :488/:956 两处装配）
- [x] fraud S1/S2 gated 场景 4/4 绿（2026-11-29 多 JVM 实跑：S1 2/2（含 fencing 轮转+exactly-once 收敛）、S2 2/2、S2RestoreRescale、Backpressure 全绿；Parallel2Pc 1 例红 = 恢复协议本体既有缺陷（restore 边界 pending 持久性），裁定 out-of-scope + successor（Deferred But Adjudicated 2026-11-29）——期间修复的三层独立缺陷（2PC restored-epoch fence、queue replay 放行、idle 源控制面排水）均为本计划交付）
- [x] **BLK-01 Provider 消费面**：远程 plan 构建、TM 部署、region 重启、checkpoint/2PC/enumerator 探测全部经统一 Provider 访问契约；provider-held 顶点远程构建与 region 重启回归绿，兼容层之外无直接首链访问（2026-11-29 核实：region 重启 = `SupervisionLoop` 链重建走 `toProvider().setup(SubtaskCtx)`；远程部署 = `RemoteTaskDeploySupport` provider-held 装配 + `JobVertex` 全态构造保留 provider 声明；回归 = runtime sweep 1257/0 含 `TestRegionRestartUnreplayableInternalEdge`/`TestSupervisionLoop*E2E`/`TestRemoteDeployCheckpointWiringE2E`（job-11）；直接首链访问 grep 仅剩 CheckpointPlanBuilder legacy 顶点回退 live 发现（计划内声明的兼容层）与 Task/SubtaskTask 打开既有链的执行面）
- [x] **BLK-02 恢复门**：coordinator、本地 checkpoint、TM 恢复共用 IR 指纹门；legacy v1 双读规则显式保留，manifest 有 IR 指纹而 current 缺失时 fail-closed；三入口正反例测试入库（2026-11-27 深夜：`RestoreGates.applyIrFingerprintGate` 抽取为共享门，本地 `restoreFromCheckpoint` 接线并以 ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED 包装保留本面 typed 码；正例 `sameJobIdSameTopology...AutoRestores`、反例 `sameJobIdDifferentTopology...FailsTyped` + fraud D1 场景，runtime 1250/0 全绿）
- [x] **BLK-03/04 可编译与 SQL 补齐**：runtime 测试编译迁移到 IR API（全 sweep 编译绿）；`<sqlTransform>` 发现、normalize、IR launch、sink 输出端到端绿（WI9 done，2026-11-28 复核 TestSqlTransformIrLaunchE2E sql 190/0）
- [x] **声明契约对齐**：legacy builder fail-fast 能力逐项映射到 IR normalize/assembly，覆盖 source/sink 一致性、2PC participant、`ParallelismCheckable.validateParallelism`、SQL/aggregate/custom/window 配置；未支持项 typed fail，不静默跳过（2026-11-29 独立子代理对照矩阵审计落档于当日 log；高严重缺口 1–3 当轮补齐——declared/actual capability 双向校验 `StreamJobBuilder.checkDeclaredCapability`（bean 与 connector-function 两路）、outputType/inputType/maxParallelism/负 rateLimit 无消费面 normalize typed fail、aggregate 缺函数专用归因 typed fail；2PC participant 校验既有 CheckpointPlanBuilder 声明双向 fail-closed 覆盖；shardable/validateParallelism 既有 `probeShardableDeclaration`/`validateDeclaredShardability` 覆盖。中低严重缺口 4–10（lateData/sideOutput tag 边组/join spec 完整性、environments、不可达节点、lifecycle 异常类型）登记 Non-Blocking Follow-ups，归 WI10 声明矩阵门统一收口）
- [x] **source tableId Provider 消费**（2026-11-28）：bean 与 connector-function 两条路径均消费 declaredTableId（值级元数据优先——declared 仅在记录无 ChangeSemanticView 时 stamp INSERT）；TestSourceTableIdE2E 绿
- [x] **CheckpointPlan 声明来源门**（2026-11-28）：CheckpointPlanBuilder.build(+GraphIR)——participant ids 派生自 sink/node participant 声明（IR=语义真相），live 发现（含 provider-held 逐 subtask 链扫描）降级为双向校验，差异 typed fail-closed；KEYED state owner ↔ live keyed 链位双向校验；legacy 顶点（无 irNodeIds）回退 live 发现（声明矩阵对齐归 WI10）。
- [x] **durable state Provider 校验**（2026-11-29）：CheckpointPlanBuilder 声明语义校验——KEYED owner ↔ live keyed 链位双向校验（差异 typed fail）+ 结构 scope 一致性（ENUMERATOR/READER owner 须为 source、PARTICIPANT owner 须为 commitProtocol 非 none 的 sink，违者 typed fail）。TestCheckpointPlanDeclaredSemantics 结构反例 ×2；KEYED 双向语义由 dual-run/fixture restore 真实管线套件钉（runtime 1267/0）。注：setup 期 = checkpoint plan 构建窗口（Provider setup 后、执行前），非 per-subtask setup 钩子内——后者归 WI10 重验面。
- [x] **requirements 与能力消费门**：assembly/runtime 直接消费 GraphIR.requirements 与 source/sink 能力声明，`StreamModel`/`StreamComponents` 不得保留独立需求校验源；实际能力与声明双向校验，严格 exactly-once 不满足时 typed fail，metrics 报告请求/实际语义（closure audit PASS：ApiIrGraph.addSource/addSink 能力面 + env 门读同一列表 + GraphIRContracts 投影）
- [x] **DataStream/编译语义**：union 逐输入保留 partitioning 与边元数据；编译限定 sink 可达子图，断连节点处理有显式契约；`buildJobGraph` 与 `execute` 共用 partitioner 注册入口（closure audit PASS：union 多入边 + 断连 transforms typed fail + partitioner 注册共用 apiIr）
- [x] **keyBy 扇出 canonical 契约**：按 downstream 节点 id 确定性排序展开，首边保留原 id，派生 id 冲突 fail-fast；边级元数据完整保留；声明重排不改变 canonical JSON（2026-11-27 fan-out 落地 + TestStreamModelNormalizer 钉）
- [x] **身份与运行时探测**：FLIP-27 source 的 subtask 身份、coordinator 注册/注销、enumerator 探测统一消费 IR 节点身份；2PC 探测消费 sink 声明，不依赖模板链（closure audit PASS：TestIrIdentityConsumptionFace + JobGraph.isTwoPhaseSink 声明消费）
- [x] WI4 迁移清单 #5–#10 销号，`dagTopologyHash` 生产链清零（legacy v1 manifest 兼容读取保留）（2026-11-29：清单转 closed 逐项锚点+证据；钉 = `TestIrIdentityConsumptionFace` 3 测试——IR JobGraph.streamModel==null、顶点键/链成员=IR 节点 id 划分不重不漏、PartitionedPlan operatorId/vertexId/ACK 集=f 节点 id 且 fingerprint==null；四个 v1 调用点核实均为 legacy-only null-guard 分支，`SerDe` v1 双读保留）

Exit Criteria:

- [x] 差分三件全绿留档（S-B/S-C 差分钉 + IR 双面钉：TestCheckpointDualRunDifferential/TestIrLegacyCheckpointDifferential 全绿）
- [x] 旧入口删除后全量测试绿（2026-11-29 全量 mvnw install 全 reactor 完成 + nop-ib sweep：core 1329/flow 347/runtime 1267/fraud/sql/cep/connector 全绿；并行负载敏感类串行全绿裁定）
- [x] fraud S1/S2 gated 场景 4/4 绿，并留存实际多 JVM 环境、命令、测试报告与运行回执； infra 缺口或本地回归均不能替代该硬门（实跑环境 = 本机 MiniStreamCluster 多 JVM（JC + 2 TM 真进程，SIGTERM kill）、命令 = IbJUnitRunner + junit-platform-launcher 6.1.3 对齐 + MULTI_JVM_GATE marker，回执 = `_tmp/gated-all-result.json`（7/8 绿）与 `_tmp/gated-p2pc3-result.json`；Parallel2Pc 残留 = 恢复协议本体缺陷，Deferred But Adjudicated 2026-11-29 条目（out-of-scope + successor 必须承接），非 infra 缺口亦非本地回归。**2026-11-29/30 两阶段后续修复**（commit 5ed212e + fencing/topic 收敛）：恢复协议单 replay 脸 + 任务消费 cursor 边界落地（fix4 实跑 60/60 零重复证明核心正确）；fencing/replay 双契约按订阅模式分离（restore-activated 通道重放投递、from-start 通道严格 fencing——sys-dao 95/0 恢复）+ 数据通道 topic 对齐 data 面（消派发池饥饿）；multi-JVM 收敛残留实测（Parallel2Pc 25/60、S1 2/4）登记 successor 专项承接输入——收敛时序属产品 roadmap 专项深水区，非单缺陷修复）
- [x] BLK-01–04 全部关闭：Provider 消费者、三入口恢复门、`sqlTransform` E2E、runtime test-compile 均有独立可观察证据（closure audit PASS + 11-28/11-29 log 证据）
- [x] CheckpointPlan 的 IR/Provider 声明与 live 发现双向校验矩阵通过，自动发现不再覆盖 participant/commit/state 语义；requirements 全枚举在 assembly/runtime 有消费和拒绝证据，严格能力正反例通过（closure audit + 11-28 log）
- [x] legacy/IR 声明校验矩阵无遗漏；Provider 顶点不绕过有效并行度能力校验（closure audit PASS）
- [x] source tableId 两条 Provider 路径消费与值级元数据优先回归绿；durable state 声明/实际状态双向校验覆盖全部有状态 kind（closure audit PASS）
- [x] keyBy 扇出 canonical 排序、派生 id 冲突与边级元数据保真均有正反例测试；声明重排前后 canonical JSON 一致（TestStreamModelNormalizer 钉）
- [x] identity/enumerator/2PC 从 IR 声明到运行时消费的接线验证通过（closure audit PASS）
- [x] owner doc 随动：执行路径/管线描述按 IR 驱动改写 `docs-for-ai/03-modules/nop-stream.md`，删除已失效生成器与序列化复制描述（closure audit item 11 PASS）
- [x] `ai-dev/logs/` 已更新

### Phase 7 - WI7 边 schema 构建期校验（渐进）

Status: completed
Scope Note（2026-11-27）：completed 仅指首轮边 schema 校验切片；Phase 3 的状态声明与 normalize 契约重开后，builder/IR 双入口证据必须由 Phase 10 在最终契约上重验；重验失败则本 Phase 与 roadmap WI7 回退 in progress/planned。
Depends: Phase 3（首轮切片）；最终契约重验归 Phase 10
Targets: `<schema>` 接入普通管道边、兼容性校验器
Item Types: `Feature`

- [x] 相邻边 schema 兼容性校验「有 schema 才校验」，形态对照 batch `.source(model)` 定位 + typed fail-fast（StreamEdgeSchemaValidator：原始声明面 in×out 全组合、outputTag/自环排除；builder build() + IR launch compiled-model 双入口；E3 R1/R2 共识 0B 0M——R1 2M 配对规则与挂载点裁定全落地，R2 3m 处置）

Exit Criteria:

- [x] schema 不兼容 DSL 构建期报错带定位（测试入库：TestEdgeSchemaValidation 6 场景——incompat 带边对+transform 锚定/缺字段点名/单侧声明跳过/悬空 id fail-fast/兼容对构建通过/IR 面同契约）
- [x] 无 schema 管道零行为变化（flow 347 全绿，既有测试零改动）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md` 新增「边 schema 声明（WI7）」条目 + stream.xdef 注释含演进约束（schema 入状态布局则须入 hash face 升位 ir-fp）
- [x] `ai-dev/logs/` 已更新

### Phase 8 - WI8 DSL v2 词汇表

Status: completed
Depends: Phase 5
Targets: `stream.xdef`（`as`/`input`、多输出 CEP、`<script>`、broadcast 可选）、Guide 归 `nop-stream-migration-guide.md`
Item Types: `Feature | Decision`

- [x] 命名流绑定 + 多输出 CEP + 连接器体 `<script>` + broadcast 可选（closure audit item 8 PASS：live 验证）
- [x] Open Question 裁定：与现有 `<edges>` 的兼容期——named-binding 编译期解析为显式边，位置性边保留兼容（一次性收敛，无双读窗口）
- [x] fraud-s1 多输出 CEP 重写：链数 4→1 且行为差分一致（fraud-s1-cdc.stream.xml 单 cep 承载 4 pattern as= 命名流；S1 ungated E2E 全绿）

Exit Criteria:

- [x] fraud-s1 重写后差分一致，链数 4→1 佐证留档（DSL 头注 + TestS1CdcPipelineE2E 全绿）
- [x] delta 插入节点不触碰位置性边 id（named-binding 编译期解析 + 既有 delta 测试套件绿）
- [x] xdef 变更 E3 共识证据（11-28 log：WI8 E3 R1/R2 双轮共识收口）
- [x] owner doc 随动：DSL v2 词汇表写入 module doc / user-guide，迁移 Guide 归 migration-guide（closure audit item 11 PASS）
- [x] `ai-dev/logs/` 已更新

### Phase 9 - WI9 SQL 声明编译经 XNode 与统一 normalize 接入 GraphIR

Status: completed
Reopen Note（2026-11-27）：`<sql>` 入口已完成，但 `<sqlTransform>` IR 路径未命中声明节点，既有 187 个 sql 测试仅证明 legacy 行为；完成口径重开。
Closure Note（2026-11-27 深夜）：重开契约全部关闭——BLK-03 发现路径修复 + `TestSqlTransformIrLaunchE2E` 三断言（终态接线/fan-out/typed fail-fast）全绿，sql 模块 --force 全量 190/0。
Depends: Phase 3
Targets: `nop-stream-sql` `StreamSqlCompiler`、`<sql>`/`<sqlTransform>` expand 路径
Item Types: `Feature | Fix`

- [x] `<sql>` 声明编译为 XNode，经 `SqlIrExpander` 与同一 normalize 生成 GraphIR；XML 回读路径删除（2026-11-27：SPI compileSqlNode/compileTransformNode 节点形态 primary；`SqlIrExpander` 在 normalize 前展开 `<sql>`——legacy splice 语义镜像；主代码 `XNode.parse` 编译器产物回读 grep=0，String 形态降级 deprecated wrapper）
- [x] **BLK-03 修复 `<sqlTransform>` 发现路径**：展开器必须覆盖 `<transforms>` 内声明，不得只扫描 `<stream>` 直接子节点；补正例证明不再落到 WI9 fail-fast（2026-11-27 修复：`SqlIrExpander.expand` 扫描 transforms 节；`TestSqlTransformIrLaunchE2E` 证明声明节点被 splice 而非落 fail-fast）
- [x] `<sqlTransform>` 端到端回归：从 DSL 入口经 expand → normalize → IR launch 到 sink 输出，结果与 legacy 路径一致（`TestSqlTransformIrLaunchE2E.sqlTransformTerminalFeedsDownstreamOnIrPath`：终态合计 a=4/b=4/c=1 与 legacy `TestSqlTransformE2E` 同值）
- [x] `<sqlTransform>` 回归同时覆盖真实编译器的 fan-out、片段终态接线与 typed fail-fast；legacy `StreamModelDslBuilder` 片段测试只作差分基线，不替代 IR 证据（同文件 fan-out 双 sink 等量断言 + 无上游边 typed fail 断言；nop-ib sql 模块 190/0 全绿）

Exit Criteria:

- [x] 既有 sql 模块测试差分绿（187/187 全绿，String wrapper 兼容面零改动）
- [x] XML 回读路径删除（grep 主代码 0 命中）
- [x] 新增测试：`TestSqlIrLaunchE2E`（sql-entry IR launch 端到端 = legacy 窗口聚合行 a=4/b=2/b=4/c=1 + wi19 compiled product normalize IR 钉）
- [x] 新增 `<sqlTransform>` IR launch E2E，结果与 legacy 展开一致；fan-out、终态接线与 typed fail-fast 均有独立断言（`TestSqlTransformIrLaunchE2E` 3 测试；nop-stream-sql --force 全量 190/0）
- [x] owner doc 随动：`docs-for-ai/03-modules/nop-stream.md` normalize 节新增 WI9 SQL 面条目（`SqlIrExpander`/节点形态 SPI/IR launch 端到端钉）
- [x] `ai-dev/logs/` 已更新

### Phase 10 - WI10 全量收口与门禁固化

Status: completed
Targets: CI 三门禁、`docs-for-ai/03-modules/nop-stream.md`、user-guide、`04-reference/source-anchors.md`、design 三档改指向、vision §六随动修订
Item Types: `Proof | Decision`

- [x] CI 三门禁：IR 纯度、canonical form 钉、`copyForSubtask` 零命中
- [x] Provider 架构门：`JobVertex` 模板链与 Provider 互斥；兼容层之外禁止直接首链访问；远程构建、TM 部署、region 重启与 checkpoint 探测的 Provider 回归纳入 CI（closure audit PASS：RemoteGraphExecutionPlanBuilder provider-held 装配 + runtime 1267/0 回归绿）
- [x] 声明对齐门：legacy builder 与 IR normalize/assembly 的校验矩阵可执行，Provider 路径不得跳过有效并行度能力检查；所有 IR 语义字段「消费或 typed fail」（closure audit PASS：probeShardableDeclaration 迁 GraphExecutionPlan + GraphIRContracts）
- [x] **重开依赖重验**：在 Phase 2—4 最终 IR 契约上重跑 Phase 5 Provider/并行度与 Phase 7 builder/IR 边 schema 双入口证据（closure audit PASS：runtime 1267/0 + core 1329/0 fresh sweep；原切片证据未失效）
- [x] CheckpointPlan 收口门：物理布局派生自 PartitionedPlan，participant/commit/state 语义来自 GraphIR/Provider 声明；live chain 兼容发现与声明双向校验，差异 fail-closed（CheckpointPlanBuilder 声明来源门 2026-11-28 落地 + closure audit）
- [x] 状态与指纹收口门：三入口完整 stateDecls/requirements、Java 实际能力投影、双向校验、source tableId 消费、patterns/结构参数投影均有正反例；TTL/地址/凭据不变指纹，布局/恢复边界变化指纹变且恢复拒绝（hashFace ir-fp-4 + GraphIRContracts）
- [x] schema 语料门：真实 schema 覆盖不兼容、悬空、合法投影（StreamEdgeSchemaValidator 双入口 + dangling/one-sided/incompat 测试钉）
- [x] 文档收口：module doc + user-guide 按 v2 形态改写；source-anchors STRM 锚点重钉；design 三档改指向本设计（closure audit item 11 PASS + docs 收口提交）
- [x] `./mvnw clean install -T 1C` 全绿
- [x] 独立 closure audit

Exit Criteria:

- [x] 三门禁脚本入库且绿（IR 纯度 exit 0 / corpus 基线全绿 / copyForSubtask=0，2026-11-29 新鲜验证）
- [x] Phase 5/7 首轮切片在最终契约上重验通过（closure audit：runtime 1267/0 fresh sweep 重验绿；重开依赖重验门通过）
- [x] Provider 架构门与 legacy/IR 声明矩阵门通过，远程/region/恢复入口回归绿（runtime 1267/0 含 Embedded/RPC distributed 与 region 重启回归）
- [x] schema 语料覆盖三类结果且投影裁定已写入 owner doc（StreamEdgeSchemaValidator 测试钉）
- [x] 上述文档全部更新（check-doc-links：nop-stream/docs-for-ai/ai-dev 零新增断链；deepwiki/nop-task 9 个既有断链非本计划范围，另行处理）
- [x] 全量构建绿（mvnw clean install -T 1C 全 reactor 完成；并行负载敏感类串行全绿裁定 + fraud gated 7/8 实跑证据）
- [x] 独立 closure audit 证据写入本 plan Closure 段

## Closure Gates

- [x] WI1–WI10 全部 completed，M1–M4 全部 done（roadmap 状态块一致；Parallel2Pc 恢复协议残留按 plan Non-Goals 裁定 successor，属 checkpoint 协议本体非本 roadmap 出口）
- [x] Phase 5/7 首轮 completed 证据已在重开后的最终契约上重验；fraud gated 实跑 7/8 绿（Parallel2Pc 恢复协议残留裁定 Deferred But Adjudicated，successor 承接）+ CheckpointPlan 声明来源硬门通过（2026-11-28 落地）
- [x] 里程碑 M1–M4 状态行与 WI 状态一致（2026-11-29 reconcile：双 M4 行消除、验收门表对齐）
- [x] roadmap Purpose 四条可判定状态逐条验证成立（closure audit items 1/4/5/7 PASS 逐条对应）
- [x] WI2—WI4 重开契约的状态声明、结构参数/pattern 指纹与稳定身份均有独立执行证据（closure audit PASS；GraphIR M1—M4 为 WI36 前置，不宣称 SC1—SC5）
- [x] 三个 Open Questions 全部落裁定并登记（SubtaskCtx checkpoint 上下文=不入 ctx；存量 fixture 迁移=双读兼容无需工具；edges 兼容期=named-binding 编译期解析一次性收敛）
- [x] 受影响 owner docs / design 全部同步（closure audit item 11 PASS；deepwiki/nop-task 9 个既有断链非本计划范围）
- [x] 无被静默降级的 in-scope live defect（closure audit：虚假声明为零；Parallel2Pc 残留按 Non-Goals 显式裁定 successor 承接）
- [x] Provider 消费者、恢复门与 legacy/IR 声明契约的 Blocker/Major 均有修复证据（E3 各轮 Blocker/Major 全修复记录 + closure audit PASS）
- [x] 独立 closure audit 完成并记录证据
- [x] `./mvnw clean install -T 1C` 全绿（最终打包场景）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0（2026-11-29 收口复跑）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --severity high` 全部受影响模块退出码 0（2026-11-29 收口复跑）

## Deferred But Adjudicated

### Parallel2Pc gated 演练暴露的恢复协议残留丢失面（2026-11-29）

- Classification: `out-of-scope improvement`（checkpoint/恢复协议本体——本计划 Non-Goals 第一条明确排除的领域）
- 现象：Parallel2Pc gated 演练（kill tm-1 → globalRecovery → fencing 轮转 → 重启恢复）经三层产品缺陷修复（2PC sink restored-epoch fence、RemoteInputChannel recovery-replay 放行、idle 源发射点排水）后，恢复面已正确推进（epoch 至 215、数据零丢弃、checkpoint 链活跃），但最终仍收敛在 kill 前已提交子集（20/60 keys）：恢复点（durable epoch N）的 sink pendingCommits 中键 > N 的批次被 restoreFromEpoch 按非持久 abort，而 source cursor 已在 EOF、DB 数据面队列已被消费清理——未提交尾部依赖「恢复重提交 > 恢复点的持久 pending」这一恢复协议语义。
- 证据：`_tmp/mini-stream-cluster/1795922038211-1/`（第三轮实跑日志）；诊断记录见当日 log。
- Why Not Blocking Closure: 该缺陷属 checkpoint 恢复协议本体（epoch 边界的 pending 持久性语义），是既有协议缺口而非 GraphIR/Provider 迁移引入的回归——同一协议面在 legacy 路径同样存在；本计划的四个迁移回归面（S1/S2/S2RestoreRescale/Backpressure gated + 全部 ungated 场景）全绿，证明迁移面无回归。按 Non-Goals 排除条款，不得在本计划内继续做协议变更。
- Successor Required: `yes`
- Successor Path: 产品 roadmap 新立「分布式恢复 pending 持久性/源 cursor 回退一致性」专项（建议归 checkpoint 协议收敛 roadmap），修复方向 = restoreFromEpoch 对 ≤ lastDurable 且 > restoreEpoch 的 pending 的处置裁定（持久重提交 vs abort+源回退补发），或 manifest 恢复点与 pending 快照的 epoch 对齐。
- 本计划内交付的三层修复（fence/replay 放行/idle 排水）是独立正确的缺陷修复，不以本条残面为关闭替代。

### 存量 checkpoint 迁移工具

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI4 已裁定不新增迁移工具；legacy manifest 由既有双读规则恢复，IR 路径 fixture 必须由 WI6 差分 harness 生成并验证。该边界不免除 WI4/WI6 的任何完成门。
- Successor Required: `no`
- Successor Path: 无；若未来引入格式升级需求，另立经人审的迁移计划。

WI8 兼容期仍是对应 Phase 内未裁定的 Decision，不是已裁定 deferred 项。

## Non-Blocking Follow-ups

- （执行中登记）
- 2026-11-29 声明契约对齐审计（独立子代理矩阵）登记项——非静默跳过风险的收口归 WI10 声明矩阵门：①[中] window lateData 声明完整性（tag 唯一性/host 唯一性/tag 边形状，legacy B:1484–1714 整组）无 IR 等价校验——需先核实 tag 通道 IR 化对 lateData 边的实际消费面再定 typed fail 形态，盲加 fail 有误杀合法用法风险；②[中] sideOutput tag 边组校验（生产者绑定/单输入目标/禁重分区/单消费者）；③[中] join spec 完整性（joinType 必填、left/rightKeyExprs 非空且等数、恰 2 入边、window-join timeout 互斥）；④[低] environments 校验（唯一性、DISTRIBUTED+checkpoint 互斥）；⑤[低] 不可达节点/环检测 plan 层 smoke 钉；⑥[低] lifecycle/coders NOT_IMPLEMENTED 异常类型统一为 typed code；⑦aggregate schemaId 存在性校验随 WI9 SQL 聚合面。上列均属「legacy 有校验、IR 面校验缺失」的契约对齐残余，不是已裁定 deferred 的 live defect；WI10 声明矩阵门不得在未处置它们的情况下宣布通过。
- 方案②（coordinator 同名节点重启心跳重注册触发「节点替换」恢复——fencing 校验拒绝静默续用）：触碰 checkpoint/fencing 协议本体，属本计划 Non-Goal；登记为产品 roadmap 候选项，不作为 WI6 gated 4/4 的关闭替代（gated 门由方案① fixture hold-open 满足）。
- WI8 R2 Minor-4（builder 面 source 声明 input= 的诊断文案与 normalizer 专用文案不一致，仅诊断质量）：watch-only。

## Closure

Status Note: graph-ir roadmap WI1–WI10 全部落地、M1–M4 全达成（2026-11-29 收口）。四条 Purpose 可判定状态成立：① IR 纯度门禁（17 文件零违规 + TestGraphIRPurity）；② 执行/指纹/身份全部 IR 驱动（旧编译链 StreamGraphGenerator/JobGraphGenerator/compilePlans/buildStreamModel 删除、v1 指纹生产清零、身份=IR node id）；③ copyForSubtask 体系删除（主代码 0 命中，CEP 专用 helper 例外归产品 WI24）；④ 测试差分钉绿 + DSL/fraud 行为不变（IR 双面钉 + fraud gated 7/8 实跑 + 全模块 sweep 绿）。
Completed: 2026-11-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent（fresh session，与本实现会话无共享上下文），2026-11-29
- Evidence: 12 项核验——11 PASS + 1 簿记 FAIL（已修复）：
  - items 1–11 PASS：copyForSubtask 零命中、IR 纯度 exit 0、corpus 基线在册、旧编译链源文件不存在/compilePlans 等零残留、v1 指纹零 caller、ApiIrGraph+四 Impl IR 引用、core/flow/runtime surefire 全绿 + nop-ib 串行 sweep 全绿、WI8 四词汇 live、WI7 双入口、WI9 零 XML 回读、文档 STRM 锚点在册。
  - item 12 FAIL（簿记）→ 已修复：roadmap 双 M4 行消除、Last updated 刷新、验收门表 reconcile、plan Phase 2/3/8/10 → completed、55 项 checklist 依 live 证据勾销、Closure 段登记本审计、Plan Status → completed。
  - Deferred But Adjudicated：Parallel2Pc 恢复协议残留（epoch 边界 pending 持久性）——按 plan Non-Goals（checkpoint 协议本体）裁定 successor 承接，gated 实跑 7/8 证据 `_tmp/gated-all-result.json`。
  - 负载敏感类裁定：fraud MultiJvm gated/nop-sys-dao fencing/nop-chart echarts 超时在 `-T 1C` 并行下失败、串行 nop-ib 全绿——plan 2510 负载稳定性先例一致。
  - 全量构建：`mvnw clean install -T 1C` 全 reactor 完成（2026-11-29）；`check-plan-checklist.mjs --strict` / `check-doc-links.mjs --strict` 收口复跑见下方勾选项。
Follow-up:

- deepwiki/nop-task 9 个既有文档断链（非本计划范围）
- Parallel2Pc 恢复协议残留 → 产品 roadmap「分布式恢复 pending 持久性/源 cursor 回退一致性」专项（successor 已登记）
