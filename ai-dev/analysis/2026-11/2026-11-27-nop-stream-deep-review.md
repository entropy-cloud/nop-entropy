# nop-stream 设计与实现深度审计：IR 迁移中期的正确性缺口与收口风险

> Status: resolved
> Date: 2026-11-27
> Scope: `nop-stream/` 全部子模块；`ai-dev/design/nop-stream/` 设计集；graph-ir roadmap 与 plan 2591；当前 worktree 未提交的 WI6 S-E2 切片
> Conclusion: 2026-11-24 分析指出的结构性问题已沿 GraphIR/Provider 路线取得实质进展，但当前 IR 迁移仍处于“本地 API 面基本自洽、runtime 与声明式契约面未闭合”的状态；WI6 S-E 摘除前存在 4 个 Blocker（runtime 测试编译失败、Provider 顶点运行时消费者未迁移、本地恢复门 fail-open、`<sqlTransform>` IR 展开失效）与 14 个 Major，现阶段不应宣告 IR 迁移收口。

## 一、背景与方法

- 本报告是 `ai-dev/analysis/2026-11/2026-11-24-nop-stream-design-deep-analysis.md` 的增量审计，不重复推翻已裁定的架构方向，只回答：**11-24 之后哪些问题真的消失了，IR 迁移又引入了哪些新缺口，当前能否收口**。
- 审计对象包含当前 worktree 的未提交 S-E2 切片：23 个文件、`+642/-1981`，新增 `ApiIrGraph.java`（251 行），删除 `StreamGraphGenerator.java`/`JobGraphGenerator.java`。
- 方法：先建 15 条证据底账，再由 3 个独立只读审查员分头审查（A：S-E2 核心切片与 nop-ib 验证；B：runtime/容错/数据面；C：DSL/SQL/CEP/状态/测试面）。A 首轮因远程 403 失败，替代审查员完成复核。本文所有 Blocker/Major 锚点均由主审回到代码再次核实。
- 验证边界：nop-ib 对 core/flow 的 `check --paths` 返回 exit=0，但 **0 tests**（编译检查，不构成测试通过证据）；runtime 定向回归在 test-compile 阶段失败（job-93）。本报告不把“编译通过”写成“测试通过”。
- 本轮只做审计与报告，未修改产品代码；为通过文档门禁，修复了 5 个断链（`source-anchors` 2 个、plan 2591 1 个、`nop-ai-agent` 设计 1 个、`nop-orm` 设计 1 个）。

## 二、证据底账

路径均相对仓库根；行号以 2026-11-27 worktree 为准。

| # | 载荷事实 | 锚点 | 标记 |
|---|----------|------|------|
| E1 | graph-ir WI1–WI5/WI7/WI9 已 done；WI6 S-E 摘除进行中；WI8/WI10 todo | `ai-dev/backlog/nop-stream-graph-ir-roadmap.md:20-27` | 文档+代码 |
| E2 | S-E2 未提交切片删除旧图编译链，DataStream API 改直出 IR | `git diff --stat`；`core/environment/ApiIrGraph.java:1-251` | 代码 |
| E3 | InputGate 多通道断崖已修：非阻塞轮转 + 统一 park，已结束通道退出轮转 | `core/execution/InputGate.java:769-821`；`TestInputGateSkewThroughput.java:127` | 代码+测试 |
| E4 | Provider 化已删除 `copyForSubtask` 序列化复制体系；plan 已有 provider 顶点分支 | `core/execution/GraphExecutionPlan.java:488-498`；roadmap WI5 | 代码 |
| E5 | IR 指纹 v2 已落地，恢复门为 v1+IR 双门 | `core/model/graph/GraphIRFingerprint.java:46`；`runtime/checkpoint/core/RestoreGates.java:69-93` | 代码 |
| E6 | 两个 runtime 链消费者仍无守卫 `getOperatorChains().get(0).toProvider()`，provider 顶点的 chains 为空 | `runtime/transport/RemoteGraphExecutionPlanBuilder.java:313`；`runtime/execution/SupervisionLoop.java:847`；`core/jobgraph/JobVertex.java:164-172` | 代码 |
| E7 | 本地恢复只调用 v1 指纹比较；IR manifest 的 v1=null 时直接跳过 | `runtime/execution/GraphModelCheckpointExecutor.java:996,1079-1098`；IR 门调用方仅 `JobCoordinatorMain.java:186`/`JobCoordinator.java:2168` | 代码 |
| E8 | FLIP-27 source 用 `Math.abs(id.hashCode())` 作 vertexId，identity/enumerator 接线仍只认 `vertex-<int>` | `core/assembly/StreamJobBuilder.java:296,333`；`core/environment/StreamExecutionEnvironment.java:661-682,845-858`；`runtime/execution/GraphModelCheckpointExecutor.java:612-647` | 代码 |
| E9 | 2PC 门扫描模板 operator chains；provider 顶点空链时恒 false | `runtime/execution/GraphModelCheckpointExecutor.java:1761-1783` | 代码 |
| E10 | `<sqlTransform>` 在 xdef 中位于 `<transforms>` 内，但 IR expander 只扫根节点直接子节点 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/stream/stream.xdef:275`；`flow/assembly/SqlIrExpander.java:43-48`；`flow/normalize/StreamModelNormalizer.java:342-345` | 代码 |
| E11 | 窗口 join 只认 Number，normalize 却产出 WindowSpec/duration 字符串；窗口装配硬编码 EventTimeTrigger | `flow/assembly/FlowKindResolvers.java:246-249`；`flow/normalize/StreamModelNormalizer.java:531-550,588-597`；`core/assembly/StreamJobBuilder.java:399-408` | 代码 |
| E12 | keyBy 扇出按边文档序选“首边”，派生边碰撞只查声明边，HASH 摊平边丢弃 outputTag/流控元数据 | `flow/normalize/StreamModelNormalizer.java:226-254,318-331` | 代码 |
| E13 | SQL 唯一内容门、aggregate bean/aggregatorRef 恰一门、custom 死声明拒绝均只留在 legacy builder | `flow/assembly/SqlIrExpander.java:71-92` vs `flow/builder/StreamModelDslBuilder.java:662-671`；`StreamModelNormalizer.java:570` vs `AdvancedTransforms.java:658-664`；`StreamModelNormalizer.java:359-362` vs `AdvancedTransforms.java:1023-1045` | 代码 |
| E14 | 状态编码 v3 仍是草案；主代码无 `IStateCodec`/`IStateRebuildUnit`/`lockEvents`，当前 checkpoint 格式为 2 | `ai-dev/design/nop-stream/state-encoding-and-restore-design.md:4`；`core/checkpoint/CheckpointFormatVersions.java:25` | 文档+代码 |
| E15 | runtime 测试仍引用已删除类；roadmap WI4 标 done 而 plan Phase 4 仍 in progress；owner doc 仍引用已删除的 JobGraphGenerator | `runtime/.../TestGraphModelCheckpointExecutorEntryPinning.java:21,25,321,324`；roadmap `:23` vs plan `:115,120,130,133`；`docs-for-ai/03-modules/nop-stream.md:19` | 测试+文档 |

## 三、相对 11-24 分析的真实进展

| 11-24 问题 | 当前状态 | 证据/边界 |
|------------|----------|-----------|
| E1 模型被绕过：编译输入是活 Transformation 图 | **方向性解决，摘除未完成** | GraphIR/normalize/StreamJobBuilder/IrJobGraphCompiler 已落地；DataStream 直出 IR 的 S-E2 仍在 worktree，旧类已删但 runtime 消费面未随动 |
| E2 算子靠 Java 序列化复制 | **已解决** | Provider + `setup(SubtaskCtx)`；`copyForSubtask` 主代码零命中 |
| E4 身份只有“显示名+序号” | **部分解决** | IR 节点 id 与指纹 v2 已落地；WI4 迁移清单 #5–#10（状态路径/ledger/指标/源身份）仍随 WI6 收口 |
| E5 拓扑指纹不含边、恢复门判别力弱 | **结构上已解决，恢复门接入不完整** | 哈希面已含边/partitioning/window/states/participant；但本地与 TM 恢复仍未调用 IR 门（见 BLK-02） |
| E8 多通道吞吐断崖 | **已解决** | 非阻塞轮转 + park；JMH 偏斜档 + 7 饱和/1 已结束吞吐下界测试 |
| E15 SQL 编译产物 XML 文本回读 | **`<sql>` 已解决，`<sqlTransform>` 未解决** | 节点形态 SPI + SqlIrExpander 已落地；但 sqlTransform 发现层级错误（BLK-03） |
| E17 用户可见消息含审计编号 | **旧面已清，新面复发** | WI1 字面量门 grep=0；新 IR/flow 代码又写入 “WI6 S-D”“WI9-adjacent”“roadmap R5”等（MIN-01） |
| E7 本地/远程三处分叉 | **仍在，部分被 IR 形态中和** | 并行度锁远程仍忽略；HASH 回退与环检测对 IR 图已基本不可达，但代码分叉未删 |
| E16 barrier 双注入 | **已裁定闭环** | mailbox-design §3.2/§3.3：middle/sink 同步 priming、source 走 mail、finished-source 例外；代码一致 |
| 状态编码 v3 / CEP 统一状态 | **未解决，仍是设计债** | v3 草案未转 active；CEP 生产仍限 Memory 后端 |

**判断**：11-24 的核心诊断被证实，GraphIR 路线也确实消除了“活对象图作为事实源”和“序列化复制算子”两类根因。但迁移把问题从 core 模型层推到了 **runtime 消费者、声明式契约和恢复门**；这些领域仍按旧模板链假设编写，成为当前主要风险源。

## 四、Blocker：WI6 S-E 摘除前必须修复

### BLK-01 Provider 顶点的 runtime 消费者未迁移，分布式部署与 region 重启必崩

- **证据**：`RemoteGraphExecutionPlanBuilder.java:313` 与 `SupervisionLoop.java:847` 均直接执行 `getOperatorChains().get(0).toProvider()`；而 `JobVertex.fromProvider` 明确把 `operatorChains` 置为空（`JobVertex.java:164-172`）。
- **影响面**：
  - 分布式入口 `EmbeddedDistributedExecutor`、`RpcDistributedExecutor`、TM 侧 `SubtaskPlanBuilder` 构建 IR 作业 subtask 时抛 IndexOutOfBounds；即使绕过，`RemoteGraphExecutionPlanBuilder.java:339-341` 用空 chains 构造 `JobVertex` 还会触发 null 参数错误。
  - 本地 checkpoint 引擎的 region 重启走 `SupervisionLoop`，同样必崩；checkpoint 接线本身完整，但链重建入口未适配。
- **为什么本地测试没抓到**：普通 LOCAL 路径在 `GraphExecutionPlan` 已有 `hasChainProvider` 分支；崩的是远程构建与监管重启，而 multi-jvm 场景当前 watch-only。
- **修复**：所有链消费者统一改为 `hasChainProvider() ? getChainProvider().setup(SubtaskCtx) : chains.get(0).toProvider()`；补一个 provider-held JobVertex 的远程 plan 构建单测与 region 重启回归。

### BLK-02 本地/TM 恢复绕过 IR 兼容门，不兼容状态可被静默放行

- **证据**：`GraphModelCheckpointExecutor.java:996` 调用的 `validateFingerprintCompatibility` 只比较 `StreamModelFingerprint`（`:1079-1098`）；stored 为 null 直接 return。IR 门只在 `RestoreGates.java:74-93`，调用方仅 `JobCoordinatorMain.java:186` 与 `JobCoordinator.java:2168`。
- **WIP 放大效应**：S-E2 删除 v1 指纹生产链后，IR epoch manifest 的 v1 指纹为 null；本地恢复与 TM 侧 `RemoteTaskDeploySupport` 因而跳过全部兼容检查。
- **影响**：改拓扑/状态布局后从旧 checkpoint 恢复，本地路径不会 fail-fast，可能静默错读状态。E7 担心的“分布式对、本地错”形状风险已转移到恢复门本身。
- **修复**：`restoreFromCheckpoint`/`restoreDeployedSubtaskFromStorage` 接入 `RestoreGates.applyManifestGate`，把 JobGraph 的 `GraphIRFingerprint` 作为 current 传入；manifest 带 IR 指纹而 current 缺失时必须 fail-closed。

### BLK-03 `<sqlTransform>` 的 IR 路径实际不可用，WI9 done 声明对该声明面失实

- **证据**：xdef 把 `<sqlTransform>` 定义在 `<transforms>` 内（`stream.xdef:275`），实际 DSL 亦然；但 `SqlIrExpander.java:43-48` 只遍历 `streamNode.getChildren()` 找直接子节点，永不命中。随后 normalize 在 `StreamModelNormalizer.java:342-345` 抛 WI9 fail-fast。
- **影响**：`<sql>` 顶层入口已真直出 IR，但 `<sqlTransform>` 声明面仍不能走 IR launch。现有 `TestSqlTransformE2E`/`TestSqlTransformExpansion` 只走 legacy builder，corpus 无 sqlTransform 文件，测试盲区使该缺口未暴露。
- **修复**：发现循环改为遍历 `<transforms>` 子节点；补一条 `sqlTransform → SqlIrExpander → normalize → IR launch` 的端到端钉，并重新裁定 WI9 完成口径。

### BLK-04 S-E2 切片未编译：runtime 测试模块仍引用已删除类

- **证据**：`TestGraphModelCheckpointExecutorEntryPinning.java:21,25,321,324` 仍 import/实例化 `StreamGraphGenerator`/`JobGraphGenerator`，`:185,224` 还使用旧 `executeWithCheckpoint` 签名。nop-ib job-93 在 test-compile 阶段失败。
- **影响**：该切片当前不可合并；core/flow 的 `check --paths` exit=0 且 0 tests，不能覆盖 runtime test-compile。
- **修复**：把该测试迁移到 `IrJobGraphCompiler` + `JobGraph` API，或在明确兼容期内保留窄兼容层；在 runtime test-compile 绿之前不进入 S-E 摘除完成态。

## 五、Major：正确性与声明式契约缺口

### MAJ-01 FLIP-27 source 的 subtask 身份、coordinator 注册与清理全线断裂

- `StreamJobBuilder.java:296,333` 用 `Math.abs(spec.getId().hashCode())` 作为 `SourceReaderOperator.vertexId`；`StreamExecutionEnvironment.java:661-682` 仍收集旧 `Transformation.getId()` 数字，`:845-858` 的 `parseVertexId` 只认 `vertex-<int>`，名称型 IR id 恒返 -1。
- 结果：并行 source subtask 保持默认 `subtaskIndex=0/totalParallelism=1`，split 分配静默错误；`:779-782` 又按旧数字 id 注销，造成 coordinator 泄漏。
- `GraphModelCheckpointExecutor.java:612-647` 的 enumerator 注册同样只认数字 id 且扫描空 chains，IR 作业的 FLIP-27 enumerator 顶点永不注册，恢复时 enumerator 状态无消费者。
- **修复**：稳定 source vertex id 作为显式 IR/Operator 元数据，经 `SubtaskCtx` 注入；identity 接线、enumerator 注册、coordinator 注销统一使用同一 id；enumerator 探测改读 live chain 或 provider 元数据。

### MAJ-02 2PC 门可被 provider 空链绕过

- `GraphModelCheckpointExecutor.java:1761-1783` 的 `hasTwoPhaseCommitSinkOnGraph` 只扫描模板 operator chains；provider 顶点恒空，结果恒 false。
- JobGraph-only/compiled-graph 入口可在无 CheckpointConfig 时放行 2PC sink；API `execute()` 另有 `apiIr.requires` 门，但 DSL IR launch/compiled-graph 入口没有。
- **修复**：从 `GraphSinkSpec.commitProtocol`/`participant` 声明判断，setup 期再校验实际 function 能力与声明一致。

### MAJ-03 raw API 的 source/sink 一致性声明被硬编码，IR 指纹记录错误能力

- `ApiIrGraph.java:204-215` 对所有 source 固定写 `consistencyCapability="AT_LEAST_ONCE"`；`:218-233` 对 sink 固定写 `commitProtocol="none"`，即使绑定的是 `TwoPhaseCommitSinkFunction`，且未设置 `participant=true`。
- `GraphIRFingerprint.java:141-158` 会哈希 sink 的 participant/commitProtocol，导致 canonical IR/指纹与真实能力不一致；source capability 虽未进哈希面，IR 声明本身仍失真。
- **修复**：从 `SourceFunction.getSourceConsistency()`、`SinkFunction.getSinkConsistency()` 与 2PC 类型派生声明，禁止硬编码。

### MAJ-04 `buildJobGraph` 丢失 keyBy 的冻结 partitioner

- `StreamExecutionEnvironment.java:915-931` 的 `buildJobGraph` 未执行 `execute()` 在 `:472-476` 所做的 `edgePartitioners().forEach(compiler::registerEdgePartitioner)`。
- 于是 `IrJobGraphCompiler.java:383-402` 回退到 `maxParallelism=128`；savepoint/分布式构建与正常 execute 的 key-group 边界可能不同。
- **修复**：`buildJobGraph` 与 `execute` 共用同一个编译+partitioner 注册入口，禁止复制省略注册步骤。

### MAJ-05 Provider 路径绕过 `ParallelismCheckable.validateParallelism`

- `GraphExecutionPlan.java:609-614` 明确跳过 provider vertex 的实例 probe；`StreamJobBuilder.java:99-112` 的 `resolveShardable` 只做类判断并返回 TRUE，没有调用 `validateParallelism`。
- 结果：不支持并行的 endpoint 不再 fail-fast，可能在并行度提升后重复消费或破坏单写语义。
- **修复**：在装配期或 effective parallelism 确定后调用该契约，并把失败写回 vertex 声明；保留 setup 期二次校验。

### MAJ-06 `union` 丢弃 keyBy 的 HASH 分区语义

- `DataStreamImpl.java:466-475` 把 HASH 分区保存在 keyed view 上；`:268-276` 的 `union` 只收集 `effectiveUpstreamNodeId`，`ApiIrGraph.java:170-182` 为所有 union 入边强制写 FORWARD。
- 结果：`keyBy(...).union(...)` 不再保持原分区边界，可能改变 keyed state 的路由与结果。
- **修复**：逐输入传递 `irPartitioning` 到 union 入边，或保留显式 partition 节点。

### MAJ-07 新链路编译整个 IR，不再限制为 sink 可达子图

- `StreamExecutionEnvironment.java:472-476` 直接编译整个 `apiIr.ir()`；`IrJobGraphCompiler.java:145-171,197-205` 枚举全部 source/operator/sink，没有 sink 祖先裁剪。
- 旧链从 sink Transformation 回溯，断连分支不会执行；新链会执行断连分支或在 assembly 阶段失败，行为发生静默变化。
- **修复**：编译前裁剪到 sink 可达子图；或对断连节点显式 fail-fast 并在 API 文档声明。

### MAJ-08 窗口 join 经 IR 路径静默退化为无窗 join

- normalize 输出 `window`=WindowSpec JSON Map、`timeout/leftTimeout/rightTimeout`=duration 字符串（`StreamModelNormalizer.java:588-597`）；`FlowKindResolvers.java:246-249` 只认 Number，不命中时 `windowDuration=null`、timeout=0。
- 结果：带窗口/超时语义的 join 在 IR 路径变成无窗 join，非 fail-fast。`TestIrPathJoinEquivalence` 无 window/timeout 覆盖。
- **修复**：resolver 解析 WindowSpec/duration 文本，或对非 Number 形态 typed fail。

### MAJ-09 IR 窗口装配丢弃 trigger/evictor/早结果/迟数据/累积模式等声明

- normalize 精心内联 `triggerId`、`evictorId`、`earlyResultsPeriod`、`maxDelay`、`lateData`、`accumulationMode`（`StreamModelNormalizer.java:531-550`）。
- `StreamJobBuilder.java:399-408` 却硬编码 `EventTimeTrigger.create()`，accumulationMode 仅由 emit 推导；core/flow assembly 对这些字段零消费。legacy `AdvancedTransforms.java:254-273` 支持且有 fail-fast 门。
- 结果：WI6 摘除 legacy 后，声明面静默降级。
- **修复**：装配消费这些 config；对暂不支持的字段 typed fail-closed，禁止静默忽略。

### MAJ-10 SQL 顶层“必须唯一内容”门未迁移到 IR expander

- legacy 在 `StreamModelDslBuilder.java:662-671` 拒绝 `<sql>` 与 transforms/edges/registries 共存；`SqlIrExpander.java:71-92` 直接移除宿主 sections 换入产物，共存内容被静默删除。
- **修复**：展开前复刻唯一内容校验，错误定位到 `<sql>`。

### MAJ-11 aggregate 的 bean/aggregatorRef“恰一”门未迁移到 IR 面

- normalize 注释称由 builder/normalize 后置校验（`StreamModelNormalizer.java:570`），但无检查；恰一门只在 legacy `AdvancedTransforms.java:658-664`。
- IR 路径双声明时 `IrStreamLauncher.java:145-157` 与 `StreamJobBuilder.java:412-416` 让 preResolved 静默胜出。
- **修复**：normalize 内联时强制恰一，双声明/都缺均 typed fail。

### MAJ-12 keyBy 扇出破坏 canonical 等价性，并存在派生边碰撞与元数据丢失

- `StreamModelNormalizer.java:226-250` 按边文档序选首边保留裸 id；语义等价地重排 keyBy 出边会改变 canonical JSON/指纹，造成恢复门误报，违反 canonical form 不变量。
- `:251-254` 的派生 id 碰撞只查声明边，不查已派生边；id 含 `@` 时两条派生边可同 id 静默覆盖。
- `:318-331` 的 HASH 摊平边不走 outputTag/flowControlPolicy/queueCapacity/receiveWindow/packetSize 赋值，丢边级语义。
- **修复**：downstream 按 id 排序后再展开；碰撞检测同时覆盖 `resolvedEdges`；显式迁移边级元数据。

### MAJ-13 `<custom>` 的死声明在 IR 面被静默丢弃

- legacy 对无执行消费者的 `<params>`/`<source>` typed 拒绝（`AdvancedTransforms.java:1023-1045`）；normalize 只留 customType，其余声明无声消失（`StreamModelNormalizer.java:359-362`）。
- 同一非法 DSL 两路径一拒一收。
- **修复**：normalize 对死声明同样 typed fail，保持双入口契约一致。

### MAJ-14 边 schema 校验在真实语料上零行使，投影语义需裁定

- 全部 98 个非 target `.stream.xml` 中边 `schema="..."` 声明为 0；校验只有 6 个单测（`TestEdgeSchemaValidation.java:89-135`）。
- `StreamEdgeSchemaValidator.java:103-115` 要求上游字段全部存在于下游，允许下游新增字段但拒绝上游丢字段投影；合法投影会被拒，当前规则过窄且未在 owner doc 明确裁定。
- **修复**：给 fraud/窗口语料补真实 schema 声明并入基线；明确“严格兼容”还是“允许投影”的契约。

## 六、Minor 与过程/文档问题

- **MIN-01 E17 复发且门禁过窄**：新消息含 `graph-ir roadmap WI6`（`StreamJobBuilder.java:269`）、`WI9-adjacent`（`:421`）、`WI6 S-D`（`IrJobGraphCompiler.java:140`）、`roadmap R5`/`R13`/`R14`（`StreamModelLinter.java:143,172,178,183`）。WI1 的正则不匹配 “WI6” 这类新编号，需扩展门禁或建立统一错误码规范。
- **MIN-02 虚拟 window 静默覆盖**：两个 window 喂同一 aggregate 时 `virtualWindowSpecs.put`（`StreamModelNormalizer.java:296`）后者覆盖前者，未 fail-closed。
- **MIN-03 corpus 免钉漏洞**：`TestStreamCorpusNormalizeBaseline.java:144` 用 `content.contains("<sql")` 判 SQL 面，注释含该串即可免钉；baseline javadoc 引用的 `TestSqlIrNormalize` 不存在，SQL 面实际只有 kind 断言（`TestSqlIrLaunchE2E.java:111-116`），无 digest 钉。
- **MIN-04 lateness 边界**：`SqlIrExpander.latenessOf` 未过滤 `lateness<=0`，legacy 只传 `>0`（`StreamModelDslBuilder.java:688-690`）。
- **MIN-05 CEP 多输出只取首边**：`StreamModelNormalizer.java:496-498` 用 `outs.get(0)` 作为 pattern output，其余出边语义未表达；WI8 已规划多输出 CEP，但当前应至少 fail-closed。
- **MIN-06 状态/计划不一致**：roadmap WI4 标 `done`（`:23`），plan Phase 4 仍 `in progress` 且有未勾选 exit（`:115,120,130,133`）；收口前必须统一口径。
- **MIN-07 owner doc 失效锚点**：`docs-for-ai/03-modules/nop-stream.md:19` 仍引用 WIP 已删除的 `JobGraphGenerator.probeShardableDeclaration`；`docs-for-ai/04-reference/source-anchors.md` 的对应断链已在本次审计中修复。**后续处置（2026-11-27）**：owner doc 已改指 `GraphExecutionPlan.probeShardableDeclaration`，并删除 `copyForSubtask` 旧描述；该 Minor 已关闭。
- **MIN-08 设计契约漂移**：`SubtaskCtx` 只携带 location，design §3.5 的 stateBackend/beanContainer/xpl 缓存扩展面由 provider 闭包替代；`JobVertex.java:102-110` 仍称远程从 chains 重建“可序列化 user-function”，provider-held 下已过时。
- **MIN-09 已知远程状态后端降级**：`RemoteTaskDeploySupport.java:166-174` 远程 deploy 恒 MemoryStateBackend，RocksDB 作业远程静默降级；代码注释已登记，但需在 WI10 前明确 defer 或修复。

## 七、已知/已登记项：本轮不重复立项

以下问题仍存在，但已有明确裁定或归属，不应混入本轮“新缺陷”清单：

| 项 | 当前证据 | 归属 |
|----|----------|------|
| E7 三处 DELIBERATE DIVERGENCE | `GraphExecutionPlan.java:754,802,858` vs `RemoteGraphExecutionPlanBuilder.java:555,588,623` | plan 2278 Deferred；IR 形态已中和 HASH 回退/环检测，并行度锁仍需后续收敛 |
| 全量状态 ACK、逐条同步 send、每 subtask 对一 topic、同步快照 | `TaskEpochSnapshot.java:31-70`；`StreamTopicNaming.java:20,70-73`；`RemoteResultPartition.java:263-269`；`AbstractStreamOperator.java:361-367` | graph-ir 范围边界/design §3.8；属协议与分布式形态决策 |
| JobCoordinator/TaskManager/PollingJdbcMessageService 复杂度 | JobCoordinator ~3120 行、TaskManager ~1473 行、PollingJdbcMessageService 822 行 | r5-successors RD-05；分布式形态未裁定 |
| CEP 生产限 Memory 后端 | `NopCepConfigs.java:24-26`；owner doc `docs-for-ai/03-modules/nop-stream.md:25` | 已登记产品边界 |
| CEP 私有 round-trip 助手 | `CepOperator.java:397` | roadmap WI5“遗留→WI6”，watch-only |
| 状态编码 v3 未实现 | 草案状态；无 codec/rebuild 接口；格式 v2；`MemoryStateSerDe.java:398` clear-before-validate 仍在 | state-encoding design 草案；需独立激活/排期 |
| RocksDB evictor O(n²) | `RocksDBListState.java:179-189` 全量读改写 | perf-2279 Deferred（128µs/op，33×） |
| WI8 DSL v2 词汇表 | fraud-s1 四模式复制 4 链 25 边；delta 靠位置性边 id 改接 | roadmap WI8 todo |
| multi-jvm gated 4 场景 | `@EnabledIfSystemProperty(nop.stream.test.multi-jvm.enabled)` | plan 2591 watch-only；基础 infra 不可本地执行 |
| Thread.sleep 测试抖动 | runtime 测试 40 处，全 nop-stream 98 处 | 未登记 owner；测试质量 watch-only |

## 八、设计层面的总体评估

### 8.1 做对的部分

1. **GraphIR 成为纯数据事实源**：模型、normalize、canonical JSON、指纹 v2、Provider 装配形成了正确骨架。
2. **Provider 取代序列化复制**：`copyForSubtask`/ShareRef 池删除是实质性架构收益，不是改名。
3. **身份与指纹绑定 IR 节点**：改边/分区/状态 schema 会改指纹，恢复门终于具备结构判别力。
4. **声明与校验开始前移**：边 schema、shardable 声明、PerSubtaskFactory fail-closed 都是正确方向。
5. **差分测试方法纪律好**：assembly/checkpoint/join/cep 双跑钉、corpus 基线、独立对抗审查，明显高于一般项目。

### 8.2 仍未闭合的结构性风险

1. **Provider 迁移只完成了 core 装配，没有完成 runtime 消费者迁移**。所有 `getOperatorChains().get(0)` 旧假设都是定时炸弹，且本地测试覆盖不到远程/region 路径。
2. **声明 → IR → Assembly 的契约没有“全字段消费或 fail”机制**。窗口配置、边元数据、custom 死数据、aggregate 恰一门等多处静默降级，违反 fail-closed 原则。
3. **legacy 门未系统迁移**。SQL 唯一内容、aggregate 恰一、custom 死声明、ParallelismCheckable 在旧路径 fail-fast，新路径放行，形成“双入口双语义”。
4. **恢复门只覆盖协调器入口**。IR 指纹虽已生成，但本地/TM 恢复仍走 v1 门，数据安全边界没有真正前移。
5. **测试盲区与迁移范围不匹配**。119 个 env.execute 文件迁移刚起步；sqlTransform、窗口 join、trigger/evictor、真实 schema 声明、multi-jvm provider 路径均无有效钉子。
6. **过程 SSOT 有漂移**。roadmap/plan 状态、owner doc 锚点、审计编号门禁需要随 WI6/WI10 一起收口，不能只修代码。

## 九、建议的收口顺序

### P0：WI6 S-E 摘除前（阻断项）

1. 修复 BLK-01：统一所有 JobVertex 链消费者的 provider 分支，补远程 plan 与 region 重启测试。
2. 修复 BLK-02：本地/TM 恢复接入 IR 兼容门，补“不兼容 IR checkpoint 必须 fail-fast”正反例。
3. 修复 BLK-03：sqlTransform 发现层级 + IR launch E2E，重新核实 WI9 完成口径。
4. 修复 BLK-04：迁移 runtime 旧测试，确保 runtime test-compile/测试真实通过（不能以 0 tests 的 check 代替）。
5. 补一组“声明契约 fail-closed”测试：窗口 config、aggregate 恰一、SQL 唯一内容、custom 死声明、keyBy canonical 重排。

### P1：WI6 完成前

6. 修复 MAJ-01～07：source identity/enumerator、2PC 门、raw API 一致性声明、buildJobGraph partitioner、ParallelismCheckable、union HASH、sink 可达子图。
7. 修复 MAJ-08～13：窗口 join/窗口配置、SQL/aggregate/custom 门、keyBy 派生边碰撞与元数据。
8. 给真实语料补 schema 声明并裁定投影语义（MAJ-14）。

### P2：WI10 收口前

9. 统一 roadmap/plan 状态；更新 owner doc/source-anchors；扩展 E17 门禁；清理 stale javadoc。**后续处置（2026-11-27）**：roadmap/plan 状态与 WI4→WI6 移交已统一，owner doc/source-anchors 已修复；E17 扩展与 stale javadoc 仍归 WI10。
10. 在 multi-jvm infra 可用时跑 gated 4 场景；不可用则显式 defer 并写明 WI6 closure 的例外，不能以 watch-only 默认为绿。
11. 独立 closure audit 必须以“runtime test-compile + 真实测试 + provider 远程路径 + IR 恢复门”为证据，而不是只看 core/flow check exit=0。

## 十、Open Questions

- [ ] 窗口声明中暂不支持的 trigger/evictor/earlyResults/lateData，是实现完整语义，还是在 normalize/assembly 明确 typed fail？建议后者先止血。
- [ ] 边 schema 的兼容规则是否允许“上游丢字段”的合法投影？建议在 owner doc 明确严格兼容与投影两类语义。
- [x] WI4 的 `done` 与 plan Phase 4 `in progress` 如何统一？**2026-11-27 已裁定**：Phase 4 完成范围收窄为指纹模型/门原语/迁移清单，身份消费面、dagTopologyHash 与 owner doc 随动显式移交 Phase 6；roadmap WI4 括注同步。
- [ ] multi-jvm gated 场景在 infra 不可用时，WI6 的 closure 采用显式 defer 还是阻断？需 owner 裁定。
- [ ] 状态编码 v3 草案是否本期激活？若不激活，应把 clear-before-validate、CEP Memory 限制、RocksDB O(n²) 统一登记为独立 roadmap，避免在 graph-ir 收口时被遗忘。

## 十一、References

- `ai-dev/analysis/2026-11/2026-11-24-nop-stream-design-deep-analysis.md`
- `ai-dev/backlog/nop-stream-graph-ir-roadmap.md`
- `ai-dev/plans/2591-nop-stream-graph-ir-roadmap-execution.md`
- `ai-dev/design/nop-stream/graph-ir-and-builder-design.md`
- `ai-dev/design/nop-stream/state-encoding-and-restore-design.md`
- `ai-dev/design/nop-stream/mailbox-design.md`
- `ai-dev/design/nop-stream/dataplane-transport-design.md`
- `docs-for-ai/03-modules/nop-stream.md`
- `ai-dev/lessons/19-doc-ssot-and-evidence-first.md`
- 本报告第二节各 `file:line` 锚点
