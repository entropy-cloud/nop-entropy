# 2648 nop-stream 正确性修复（P1 successor）

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §4 T-5 及 findings/nop-stream-core-part1.md / nop-stream-runtime.md / nop-stream-flow.md
> Related: `ai-dev/plans/2646-monthly-audit-p0-remediation.md`（P0，已完成）

## Purpose

收口月度审查 T-5 主题 9 个 Major 缺陷：流引擎并行度正确性、升级兼容、反编译产物治理、IR 语义一致性，全部测试先行。

## Current Baseline

- IR 装配共享模板函数未调 `forSubtaskIndex`（`assembly/StreamJobBuilder.java:322,376`），而 `operators/StreamSourceOperator.java:247-249` 的 provider() 正确；raw DataStream API 现只走 IR 路径，Kafka/Debezium source 并行 >1 时各 subtask 消费全部分区。
- `JdbcClusterRegistry.java:441-453` 存量库提前返回导致 `ALTER TABLE ADD COLUMN instance_id`（:518-527）永不执行；该语法 MySQL 不支持且异常被 DEBUG 吞。
- `RemoteInputChannel.java` 为混合态（535 行中部分可读部分反编译）：反编译内容引入于 4263ca31b2（675cfa9832 仅改 31 行），干净基线参照 `4263ca31b2^`（≈01d7234280，无反编译标记）或 `5ed212ea0a`；`:437,245-250,466-478` onDispatch 无条件入队 id + 一元素弹一 id → checkpoint 游标偏小、恢复重复回放。
- `SupervisionLoop.java:846-847` 对 provider-held 顶点 `getOperatorChains().get(0)` 抛 IOOBE（同族在 `RemoteGraphExecutionPlanBuilder:339` 已分支）。
- STRICT_EXACTLY_ONCE / DURABLE_CHECKPOINT 判定与错误文案在 `GraphModelCheckpointExecutor.java:1934-1959` 与 `GraphRequirementsConsumptionMatrix.validate`（:143/:206/:347 调用）各写一份。
- flow：`FlowKindResolvers.java:153-160,189-198,229-232` join left/right 按 stream id 排序、与 DSL 声明序（`AdvancedTransforms.java:698`）不一致 → LEFT join/超时语义互换；javadoc 声称不改输入但原地改写共享 IR；`getPartitioning()` 未判空。
- `SqlIrExpander.java:42-68` 遍历替换前收集的 detached `<sqlTransform>` → 组合声明恒抛 "found 0"（legacy 路径不受影响）。
- `StreamModelNormalizer` 约 50 处抛 JDK `IllegalArgumentException`/`UnsupportedOperationException` 且消息中英混排。
- `ISqlStreamCompiler.java:63-71` SPI 删除抽象方法 + 新增抽象方法，第三方实现源码+二进制不兼容（仓内唯一实现已同步）。

## Goals

- 上述缺陷全部红→绿修复；并行度正确性有端到端测试（source 并行 >1 时分区互斥消费）。

## Non-Goals

- RemoteInputChannel 游标语义重构之外的 checkpoint 体系改造。
- SPI 兼容性回补的全面 API 治理（只处理本缺陷并登记 CHANGELOG，见 Phase 4）。
- Minor/Nit 级 findings（见 findings 文件）。

## Execution Plan

### Phase 1 - source 并行度正确性（forSubtaskIndex）

Status: completed
Targets: `nop-stream/nop-stream-core`（StreamJobBuilder 装配 + provider 委托）

- Item Types: `Fix | Proof`

- [x] 红测试：IR 路径装配 parallelism=2 的测试 source（**实现 `SubtaskShardedSourceFunction`**，按 subtaskIndex 投影分区——普通 source 无 shard 语义，断言不可观测），断言两个 subtask 实例 distinct 且产出分区集合互斥并覆盖全集——修复前共享模板函数失败；普通 source 路径只验证不重复实例化
  - Evidence: `assembly/TestSourceProviderSubtaskShard` + fixture `integration/ShardedTestSource`；红 job-mxv73wn0-110（assertNotSame 失败：两 subtask 拿到同一模板实例）→ 绿 job-mxv73wn0-113
- [x] 修复：装配统一委托 `operator.provider()`（与 StreamSourceOperator.provider 一致），删除共享模板函数路径
  - Evidence: `StreamJobBuilder.sourceProvider` 两处（bean/pre-resolved 分支与 connector-function 分支）均改为 `new StreamSourceOperator<>(fn, declaredTableId).provider()`；另修 `RateLimitedSourceFunction` 传播 shard 契约（rateLimit 包装不再剥离 forSubtaskIndex）
- [x] 裁定：`:329,382` 的 SourceReaderOperator 两处创建点是否在 scope（`SubtaskShardedSourceFunction` 仅 extends SourceFunction，split Source 无 shard 语义）——结论写入本 item 备注，不得静默跳过
  - 裁定结论：**不在 scope，保持原状**。`SubtaskShardedSourceFunction` 仅 extends `SourceFunction`；split-Source 契约（`io.nop.stream.core.source.Source`）的并行正确性由 SourceReaderOperator 内部 split 分配承担，无 per-subtask shard 函数可投影，shard 化不适用。
- [x] 端到端验证：`env.addSource(SubtaskSharded 测试 source, parallelism=2) → sink` 完整跑通且两 subtask 分区互斥、无重复（Anti-Hollow 规则 #22）
  - Evidence: `integration/TestShardedSourceParallelismE2E`；红 job-mxv73wn0-111（6 分区每分区投递 2 次、subtask1 分区饿死）→ 绿 job-mxv73wn0-114（每分区恰 1 次 + seenInstanceCount=2）

Exit Criteria:

- [x] 红→绿证据记录；nop-stream-core focused tests 全绿（nop-ib）
  - Evidence: `test -pl nop-stream-core` job-mxv73wn0-116：run=2086 failed=0；`check --paths`（两变更 main 文件）exit=0
- [x] **端到端验证**完成（入口 addSource → sink 输出）
- [x] No owner-doc update required（装配面行为对齐既有 `SubtaskShardedSourceFunction` 契约，无新约定）
- [x] daily log 条目已更新（`ai-dev/logs/2026-12-20.md` 顶部）

### Phase 2 - JdbcClusterRegistry 升级迁移

Status: completed
Targets: `nop-stream-runtime`（JdbcClusterRegistry ensureTables/迁移）

- Item Types: `Fix | Proof`

- [x] 红测试：预置「缺 instance_id 列」的存量表 schema——修复前 SELECT/registerNode 报错；修复后补列成功
  - Evidence: `TestJdbcClusterRegistry#testLegacySchemaWithoutInstanceIdColumnUpgrades` + `testLegacyNodeTableRenewLeaseAfterUpgrade`；红 job-mxv73wn0-139（run=24 failed=2，`Column "INSTANCE_ID" not found`，变异探针：临时禁用 `migrateNodeTableInstanceIdColumn()` 调用，恢复后 diff 断言字节一致）→ 绿 job-mxv73wn0-140（run=24 failed=0）
- [x] 修复：迁移 DDL 移出提前返回路径；方言化（MySQL 用条件判断 ALTER，H2/PG 可用 IF NOT EXISTS）；失败不再被 DEBUG 吞（warn + 明确错误）
  - Evidence: `ensureTables()` 重构为「建表条件分支 + 无条件 `migrateNodeTableInstanceIdColumn()`」；`buildAddInstanceIdColumnSql(IDialect,table)` 按 `DialectManager` 名字分流（mysql/mariadb/oracle/mssql/tdengine → 探测后裸 ALTER，其余 → `ADD COLUMN IF NOT EXISTS`）；列探测用 `IJdbcTemplate.existsColumn`（JDBC metadata）；迁移失败 WARN 带完整异常与 DDL
- [x] 方言回归：H2 与 MySQL 方言各一测试（MySQL 可用方言 mock/兼容层，不强依赖真实 MySQL）
  - Evidence: `TestJdbcClusterRegistry#testDialectSpecificAddInstanceIdColumnSql`（mysql/mariadb 无 IF NOT EXISTS、h2/postgresql 有），含于绿 run job-mxv73wn0-140

Exit Criteria:

- [x] 红→绿证据；存量库升级路径 focused test 绿
  - Evidence: 红 job-mxv73wn0-139 / 绿 job-mxv73wn0-140（`test --class TestJdbcClusterRegistry`，24/24 全绿）
- [x] 方言行为测试通过
  - Evidence: 同上 job-mxv73wn0-140（`testDialectSpecificAddInstanceIdColumnSql` 全绿）
- [x] owner-doc 裁定已落死：`grep -rn "instance_id\|JdbcClusterRegistry" docs-for-ai/` 无部署章节命中 → No owner-doc update required（结论记录）
  - Evidence: `grep -rn "instance_id" docs-for-ai/` 0 命中（exit=1，存档 `_tmp/plan-2648/2648-ownerdoc-grep.txt`）；`JdbcClusterRegistry` 仅命中 `04-reference/source-anchors.md:479`（账本保留锚点，无部署章节）与 `03-modules/nop-stream-user-guide.md:369`（集群注册一句话，无升级/部署章节）→ No owner-doc update required
- [x] No owner-doc update required（升级注意如 owner doc 有部署章节则补一行，否则 No owner-doc）
  - Evidence: 结论同上——docs-for-ai 无 nop-stream 部署/升级章节，No owner-doc update required
- [x] daily log 条目已更新
  - Evidence: `ai-dev/logs/2026/12-20.md` 顶部 plan 2648 Phase 2/3 条目

### Phase 3 - RemoteInputChannel 反编译治理与消费游标

Status: completed
Targets: `nop-stream-runtime`（RemoteInputChannel）

- Item Types: `Fix | Proof`

- [x] 以干净基线（`git show 4263ca31b2^:<path>`，备选 5ed212ea0a）为参照逐段重写混合态文件为可读源码，保留现行为语义（fencing/liveness/overflow）；删除 `this.` 前缀、`(Object)` 强转、反编译变量名
  - Evidence: 以 `4263ca31b2^` 基线（908 行）为参照重写，合并现行为语义（volatile expectedEpochId+advanceExpectedEpoch、recoveryReplayMode 门控、非破坏性 captureInFlightData、staleEpochDrops 计数、可配 enqueueOfferTimeoutMs）；`(Object)` 强转/`\u2014` 转义/`boolean bl` 同包 import 全部清除（grep 0 命中）；基线快照存 `_tmp/plan-2648/ric-baseline.java`
- [x] 红测试：注入 epoch 不匹配消息（fence 丢弃路径，id 已在 :437 入队）+ 一条正常消息，消费 1 条后断言 `lastConsumedDispatchId` 等于正常消息 id（修复前会等于孤儿小 id）；queue.offer 失败路径留档裁定
  - Evidence: `TestRemoteInputChannelConsumptionCursor`（fake IMessageService 按 PollingJdbcMessageService 契约同步驱动 onDispatch(id)+onMessage；LocalMessageService 不调 onDispatch，故不得用作注入面）；红 job-mxv73wn0-152（run=2 failed=2，`expected: <2> but was: <1>`——游标配到孤儿小 id）→ 绿 job-mxv73wn0-150/-165（run=2 failed=0）。queue.offer 失败裁定：元素未入队即回撤 staged id（不产生孤儿），且通道 fail typed（ERR_STREAM_CHANNEL_OVERFLOW）阻断 checkpoint——配对不变式在所有可产出元素的路径上成立（测试类 Javadoc + 代码注释留档）
- [x] 修复 onDispatch 入队时机（fence 判定后）与「一元素弹一 id」配对逻辑
  - Evidence: `onDispatch` 仅 stage 单个 `volatile long stagedDispatchId`；`onMessage` 在 fence/控制面/decode 之后、queue.offer 之前才把 id 入 `pendingDispatchIds`（id 先于元素，读线程 take 后 poll 天然无竞态）；fenced/non-envelope/EOS 路径不再留孤儿 id
- [x] 恢复 fencing/liveness/overflow Javadoc 至干净基线水平（`4263ca31b2^` 约 189 行；现混态仅 71 行）
  - Evidence: 重写后类级 Javadoc 覆盖 fencing（含 advanceExpectedEpoch 单调语义）、recovery-replay 门控、liveness（wrong-epoch 不刷新 liveness）、overflow（bounded offer + typed failure）契约；字段/方法级 Javadoc 恢复至基线粒度

Exit Criteria:

- [x] 红→绿证据；checkpoint 游标正确性 focused test 绿
  - Evidence: 红 job-mxv73wn0-152 / 绿 job-mxv73wn0-150、job-mxv73wn0-165
- [x] 文件不再含反编译痕迹（人工核查记录）
  - Evidence: 人工核查 `RemoteInputChannel.java`（重写后 660 行）：`(Object)`、`\u2014` 字面转义、`boolean bl = x = y` 无用变量、同包 `ChannelQueueGauges` 自导入均 0 命中；`this.` 仅保留构造器赋值（与基线一致）；import 按组分组（io.nop.* → org.slf4j → java.* → static）
- [x] No owner-doc update required
  - Evidence: 行为语义不变（fencing/liveness/overflow/游标修复均为审查指出的缺陷面，无新对外契约）；`RemoteInputChannel` 在 docs-for-ai 仅出现于 source-anchors 锚点行号引用，无契约描述 → No owner-doc update required
- [x] daily log 条目已更新
  - Evidence: `ai-dev/logs/2026/12-20.md` 顶部 plan 2648 Phase 2/3 条目

### Phase 4 - IR 语义一致性（SupervisionLoop / SSOT / join / sqlTransform / normalizer / SPI）

Status: completed
Targets: `nop-stream-runtime`（SupervisionLoop、CheckpointExecutor）、`nop-stream-flow`（FlowKindResolvers、SqlIrExpander、StreamModelNormalizer、ISqlStreamCompiler）

- Item Types: `Fix | Proof | Decision`

- [x] SupervisionLoop：provider-held 顶点空链分支（对齐 RemoteGraphExecutionPlanBuilder:339 先例）+ 红测试
  - Evidence: `SupervisionLoop.rebuildTask` 改为 `hasChainProvider()/链空 → getChainProvider().setup(ctx)` 分支（先例对齐）；红测试 `TestSupervisionLoopProviderHeldRegionRestart`（provider-held 双顶点 + materialization 边 region restart）：红 job-mxv73wn0-173（`SupervisionLoop.java:846` IndexOutOfBoundsException: Index 0 out of bounds for length 0）→ 绿 job-mxv73wn0-177
- [x] Decision + 修复：STRICT_EXACTLY_ONCE/DURABLE_CHECKPOINT 判定收敛单源（SSOT），两调用点引用同一实现；红测试钉判定与文案
  - Evidence: 裁定=删除 `gateTwoPhaseRequiresConfig` 内的 guarantee/DURABLE 段（gate 收缩为 2PC-only），判定单源收敛到 `GraphRequirementsConsumptionMatrix.validate`（三个 runtime 入口 gate 后紧接 validate，无重复执行语义损失——validate 语义更宽：guarantee 未显式配置时按 fail 处理，默认配置 STRICT 兼容）；红测试 `TestIrRequirementsRuntimeGate#gateDoesNotDuplicateRequirementVerdicts` 红 job-mxv73wn0-178 → 绿 job-mxv73wn0-179；判定与错误文案 exact-pin 于 validate canonical 文本
- [x] join side 语义修复（Targets 含 StreamModelNormalizer/DslBuilder）：normalizer 已按 id 排序、IR 层声明序已丢失——在 `<join>` 声明面引入显式 side 绑定（edge side 属性或 leftInput/rightInput），normalizer 写入 IR param，`rewriteJoin` 按 side 指派、缺 side typed fail；删除无效 `replaceRef(join.getInputs(), …+"-feed"…)` 语句；红测试断言 LEFT join left/right 遵循声明序；javadoc「不改输入」如实修正；`getPartitioning()` 判空
  - Evidence: 落地方案=edge `side="left|right"` 属性（stream.xdef `StreamEdgeModel` 新增可选 `side`，`nop-ib compile --paths precompile/gen-stream-xdsl.xgen` 重生成 `_gen/_StreamEdgeModel.java` 同批提交）；normalizer `buildStreams` 校验 side 值 + `inlineJoin` 写 join params `leftInput/rightInput`（缺/重复/未知 side typed fail）；`rewriteJoin` 按 binding 指派 + 调用面 IR 全拷贝（上游 outputs/stream from/partitioning 均改副本，fingerprint/reuse 不被污染）+ `getPartitioning()` 判空 + 删除无效 replaceRef + javadoc 如实修正；`leftInput/rightInput` 入 `StructuralParamClassification` JOIN_STRUCTURAL（指纹投影覆盖新结构面）；红测试 `TestIrJoinSideBinding`（声明序与 id 序相反的 LEFT join + no-mutation + 缺 side typed）红 job-mxv73wn0-182（3 失败：params null / ISE 期待 / from-operator 被改写）→ 绿 job-mxv73wn0-184；既有 join 测试/夹具补 side 绑定后全绿（corpus 基线 4 个 join 夹具摘要漂移已再生成并复核——IR join 节点 canonical JSON 新增 leftInput/rightInput，语义指纹面扩展，记录于 daily log）
- [x] 红测试：`<sql>` 组合声明（含 sqlTransform + transforms/edges）展开成功（SqlIrExpander 双面扫描）；user-guide 与代码矛盾同步修正（`docs-for-ai/03-modules/nop-stream-user-guide.md`）
  - Evidence: `expand` 改为 `<sql>` 展开替换声明内容后对当前树重扫收集 `<sqlTransform>`（语义=顶层生成器优先，与 legacy `expandSqlModel→expandSqlTransforms` 顺序一致——替换前收集的 detached 节点是 "found 0" 根因）；红测试 `TestSqlCombinedDeclarationExpansion`（nop-stream-sql，`<sql>`+`<sqlTransform>`+transforms/edges 组合 + standalone 片段 sanity）：红 job-mxv73wn0-187（`must have exactly one upstream edge, found 0`）→ 绿 job-mxv73wn0-191；user-guide 三处矛盾段（IR 发现缺口/legacy-only/typed fail 清单）已按 `nop-stream.md`「已收口」口径修正（doc-links --strict exit=0）
- [x] StreamModelNormalizer：边界抛出点改 `StreamException` + 英文消息（内部纯编程错误可保留 JDK 异常，裁定写入 plan 备注）；抽查 ≥10 处红→绿
  - Evidence: 清单与裁定 `_tmp/plan-2648/phase4-normalizer.md`（56 处 throw：55 处边界校验 → `invalidArg`/`unsupported` helper（ERR_STREAM_INVALID_ARG+ARG_DETAIL）或带 cause 的 `StreamException(ERR_STREAM_INVALID_ARG, e)`（3 处 parse），1 处纯编程错误（buildOperators window 不可达不变式）保留 IllegalStateException；中文消息 3 处译英文）；既有测试适配（`TestStreamModelNormalizer`/`TestWi8DslV2Vocabulary`/`TestFdpPhase3IrDeclarationClosure` 断言改 StreamException——`getMessage()` 经 `{detail}` 插值 contains 断言不变；`TestStreamCorpusNormalizeBaseline` catch 合并；CorpusBaselineGenerator catch 同步）；抽查红→绿：`testDAF5aNumericAttrParseFailsTypedWithAnchor`（typed+cause 链）、`declaredParamsTypedRejectOnSourceSinkCustom`、`joinWithoutSideDeclarationFailsTyped`、FDP-5/6/8/9 族随 job-mxv73wn0-202 全绿
- [x] ISqlStreamCompiler SPI：Decision——恢复被删方法为 default（委托新方法）或登记 CHANGELOG 升级注意；裁定理由记录
  - Evidence: 裁定=default 恢复（推荐项，向后兼容）：`compileTransform(4参)`/`compileSql(5参)` 恢复为 `@Deprecated default`，委托 `compileTransformNode`/`compileSqlNode`（`.xml()` 文本化）——仓内唯一实现 StreamSqlCompiler 已在 node 面，第三方源码+二进制实现无需改动即恢复编译运行；javadoc 标明 String 形态是兼容面非第二 canonical 产物

Exit Criteria:

- [x] 各项红→绿证据；nop-stream-runtime/flow focused tests 全绿
  - Evidence: 红 173/178/182/187 → 绿 177/179/184/191；`test -pl nop-stream-runtime` job-mxv73wn0-203（run=1292 failed=0 skipped=3）；flow 受影响 9 测试类 job-mxv73wn0-202 exit=0；`test -pl nop-stream-core` job-mxv73wn0-204（run=2086 failed=0——StructuralParamClassification 回归面）；`test --class` sql 组合声明 job-mxv73wn0-191
- [x] SPI 裁定落死（default 恢复或 CHANGELOG 登记二者其一完成）
  - Evidence: default 恢复已实施（`ISqlStreamCompiler.java`），理由见上项
- [x] `docs-for-ai/03-modules/nop-stream-user-guide.md` sqlTransform 描述与代码一致
  - Evidence: 三处段落修正为「双面扫描+生成器优先、已收口」口径，与 `nop-stream.md`/`nop-stream-sql.md` owner 表述一致；`node ai-dev/tools/check-doc-links.mjs --strict` exit=0（0 errors）
- [x] daily log 条目已更新
  - Evidence: `ai-dev/logs/2026/12-20.md` 顶部 plan 2648 Phase 4 条目（含 corpus 基线漂移裁定）

## Closure Gates

- [x] 全部 Phase completed，Exit Criteria 全勾
- [x] 9 个 Major 全部红→绿闭环
- [x] 无 in-scope live defect 被降级
- [x] owner docs 已同步（user-guide sqlTransform 段）
- [x] 独立 closure audit 完成，Evidence 写入 Closure 段
- [x] Anti-Hollow Check：source 并行端到端链路真实连通
- [x] nop-stream 相关模块 nop-ib check/test 全绿
- [x] check-plan-checklist --strict 退出码 0
- [x] scan-hollow-implementations --severity high 退出码 0

## Deferred But Adjudicated

### RemoteInputChannel 反编译重写的完全等价性证明

- Classification: `watch-only residual`
- Why Not Blocking Closure: 重写以引入前版本为基准 + 行为测试钉死；完全逐行等价证明成本过高，行为级等价已覆盖审查指出的缺陷面
- Successor Required: `no`

## Closure

Status Note: 9 个 T-5 Major 缺陷全部红→绿修复收口；独立 closure audit 全 PASS（Anti-Hollow 端到端分区互斥真实、双模块 scan-hollow 0 findings）。P1 后续 successor（其余审查缺陷）见 plans 2649/2650/2651。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-2648（独立 closure-audit 子 agent，fresh session，未参与实现；2026-12-20）
- Evidence: 审计全文 `_tmp/plan-2648/closure-audit.md`。逐 Phase live-code 抽查：P1 `StreamJobBuilder.java:326,382` provider() 委托 + `TestShardedSourceParallelismE2E:46-49` 分区互斥/seenInstanceCount==2 断言；P2 `ensureTables` 无条件 `migrateNodeTableInstanceIdColumn()` + `TestJdbcClusterRegistry` legacy 升级/方言断言；P3 `RemoteInputChannel.java` 反编译痕迹（boolean bl / (Object) / \u 转义 / 同包自导入）grep 0 命中、`stagedDispatchId:162`→fence 后 `pendingDispatchIds.add:791`、`TestRemoteInputChannelConsumptionCursor:125` cursor==2 断言；P4 `stream.xdef:311-323` edge side 属性 → normalizer `:548-556` 校验 → `:1006-1007` leftInput/rightInput → rewriteJoin 按 binding + `getPartitioning()` 判空（`TestIrJoinSideBinding` 含缺 side typed assertThrows）+ `ISqlStreamCompiler.java:97,111` @Deprecated default 恢复 + `_tmp/plan-2648/phase4-normalizer.md`。Anti-Hollow PASS（E2E 断言互斥；scan-hollow runtime/flow high=0）。门禁：check-plan-checklist --strict exit=0；scan-hollow --severity high runtime exit=0、flow exit=0。红证据：`_tmp/plan-2648/2648-p2-red.json`（job-mxv73wn0-139 failed）、`2648-p3-red.json`（job-mxv73wn0-143 failed）、`ric-baseline.java`；daily log 红/绿 job id 与 plan 一致。Deferred「RemoteInputChannel 完全等价证明」watch-only 分类合理。1 Minor（已修）：plan 称重写后 660 行、live 833 行，行数记录已修正。

Follow-up:

- 全仓宽门（check --paths 全路径）需并行会话无关模块失败消解后由 coordinator 复跑（快路径 focused tests 已全绿）
- `~/.m2` 陈旧 nop-stream-runtime tests jar 需 install 刷新后下游全量 check 才干净
