# nop-stream 结构精简与整洁度重构 roadmap（refactor：注释/死代码/契约卫生/重复类/演示代码治理）

> Status: done（2026-11-30 RF-1~RF-9 全批执行完毕，三 Phase 全 done；独立 closure audit 见本文件收口段与 `ai-dev/logs/2026/11-30.md`。原立项审查：R1 1B+4M、R2 4M 均已修复，R3 仅 Minor 放行）
> Created: 2026-11-30
> Source: 2026-11-29 深审三件套（`ai-dev/analysis/2026-11-29-nop-stream-deep-design-implementation-analysis.md`、`ai-dev/audits/2026-11-29-{deep,open}-audit-nop-stream.md`）+ 2026-11-30 全模块代码扫描（本次会话证据底账）+ `ai-dev/analysis/2026-06-30-nop-stream-code-audit.md` 残留项
> Mission: nop-stream-refactor
> Scope 边界: **本 roadmap 只承接结构性/整洁度问题**；恢复协议/一致性类归 `ai-dev/backlog/nop-stream-recovery-convergence-roadmap.md`（RC-1~5），巨型类拆分与块级重复/Stage-NN 注释家族归 `ai-dev/backlog/nop-stream-r5-successors.md`（RD-05/06/07/08/13），上一轮结构重构见 `ai-dev/backlog/nop-stream-structure-refactor-roadmap.md`（标题易混，以其收口宣告为准，以此消歧）。上游 plan/roadmap 状态一律以各文件内 Status 块为准，本文不转述。

## 证据底账（10–15 条载荷事实，每条带 file:line）

1. `RemoteTaskDeploySupport.java`（~246-267/269-274，并行提交后行号漂移，执行时 grep 重锚）重复 javadoc 整块 ×2；`PollingJdbcMessageService.java:93` 类声明缩进破坏；`SubtaskPlanBuilder.java:108-127` javadoc 位置漂移（AUD-7，出处 `ai-dev/audits/2026-11-29-deep-audit-nop-stream.md:40`，无现存 plan owner，**本 roadmap 承接**）。
2. `AbstractStreamOperator.java:348` 注释掉的代码行（`//this.latencyStats.reportLatency(marker);`）——扫描实证唯一确定的死代码行。
3. `WatermarkEstimator.java:22-24` 整接口 `@Deprecated`（Stage 49 D1 defer，自述为 successor plan 保留类查找锚；defer 裁定原始出处 `ai-dev/plans/nop-stream-production/2026-08-04-0900-1-source-split-flip27.md:189` "Successor Required: yes"），main 无生产调用方（仅 `SourceReaderContext.java:13` 注释引用）——删除需先裁定推翻 Stage 49 defer（owner = source-side watermark successor 归属，见 RF-2）。
4. `ISqlStreamCompiler.java:76/:104` 两个 `@Deprecated` default 兼容 wrapper：前者 javadoc 自述 XML 读回路径已移除，后者自述 WI37 兼容 overload；两者 `compileSql` 实际调用方均仅 test——删除 wrapper + 迁移 test。
5. `MemoryBudget.java:34` `@Deprecated(since="8.42")` 是 R4-02 裁定的机械载体（javadoc 自述待 state-management design §9.2 executor 落地后解除），被 `DeploymentPlan.java:18/:85`、`DefaultDeploymentPlanProvider.java:59`、`DeploymentPlanGenerator.java:17/:45/:79` 正常使用；测试钉 `TestMemoryBudgetRecordOnlyDeclarationR402.java:36-37` 硬断言注解必须存在——**维持标记**，§9.2 executor 落地时解除。
6. `MemoryStateBackend.java:93` / `RocksDBStateBackend.java:113` deprecated alias `getShardCount()`——核验调用方后删。
7. ~~`CheckpointBarrierTracker` trim `barrierId-8` 魔数~~ **已由 plan 2026-11-29-1 Phase 3 消除**（裁定删除死代码 `cursorThroughBarrier` map + trim 魔数一并移除，代码零命中；`InputGate.java:1222` 残留一处注释级提及，RF-2 顺带清理，勿重开）。
8. `CheckpointBarrierTracker.java:52` `INPUT_CHANNEL_CURSORS_KEY` 裸字符串跨层契约无注册表保护（WIP-7，仍开放）。
9. 同名类（均为命名/边界问题，非拷贝关系）：`WindowSpec` 实为 3 份（core/operators、core/model/graph、`StreamSqlCompiler.java:515` 嵌套 static class）；`TimerService` **3 接口 2 真链 + 1 冗余**：`core/time/TimerService`（6 方法，ProcessFunction 用户 API，活面非 deprecated，`TimerService.java:26-32`）与 `cep/time/TimeContext`（2 方法，PatternProcessFunction/IterativeCondition 父接口）均必要；`cep/time/TimerService`（`@Internal` 单方法 `currentProcessingTime`）是 TimeContext 的严格子集——唯一实现 `CepOperator.TimerServiceImpl`（`CepOperator.java:1580`）纯转发、唯一消费方 `NFA`（`NFA.java:1150`）只调该方法，**冗余应删**；`StreamModel`（core IR vs flow 生成模型，命名冲突易混）；`State`（cep/nfa vs core/common/state，语义不同）。
10. `nop-stream-fraud-example` main 含演示/生成代码：`FraudDetectionDemo.java:54-86+`（System.out 17 处）、`util/MockTransactionGenerator`、`state/DemoKeyedStateStore`、`scenario/ReplayableCdcSourceFunction`；pom 直接依赖 11 条（main 9 + test 2），rocksdb 仅 `DemoKeyedStateStore` 一处引用。
11. `nop-stream-format-avro` main 仅 3 类——模块存续必要性待评估。
12. 06-30 审计残留待核验：通配符 import 残留 1 文件；InputGate Optional 返回 raw null（旧 6 处，重构后位置待核）；硬编码值（InputGate 10ms parkNanos、TaskManager 心跳 5s/lease 15s）；6 处 UOE 桩（`forceNonParallel` 等）；runtime→cep 幽灵依赖。
13. 交付卫生（过程项，RF-1 启动时以实时 git status 为准）：工作区可能混入 nop-stream 任务无关 diff；`nop-stream-fraud-example/MULTI_JVM_GATE` marker 常驻（AUD-4）。
14. `System.err + printStackTrace` 集中在 launch/CLI 入口（`TaskManagerMain.java:267/:289-290`、`JobCoordinatorMain.java:577/:597-598`、maintain CLI 3 命令）——入口处可接受，需统一策略而非逐点改。
15. 已消化项（勿重开）：05-20 重复代码审计全 resolved；structure-refactor roadmap WI1-12 全 done；TODO/FIXME 全仓 main 源码零命中；吞异常零命中；空壳模块已移除；`ShardPrefixedKey` 已单份。
16. 接口必要性全扫描（2026-11-30，869 main 文件，grep 实证）发现的强候选：**死接口** `cep/EventComparator`（字段 `CepOperator.java:222` 存而从不调用、未传入 NFA——断钩子非扩展点）、`core/common/functions/IterationRuntimeContext`（全仓零实现，仅 `RichFunction.java:104` 返回类型 + `RichIterativeCondition.java:65` 抛异常桩）；**单实现微小接口** `DataStreamSource`（唯一匿名实现 `StreamExecutionEnvironment.java:990`）、`FunctionInitializationContext`/`FunctionSnapshotContext`（唯一匿名实现 `AbstractUdfStreamOperator.java:91-132`）、`MergingWindowSet.MergeFunction`（唯一匿名实现 `WindowOperator.java:994`）、`SimpleSerializer`（唯一实现 `SimpleTypeSerializer.java:19`）；**子集接口** `cep/time/TimeContext`（仅被 2 个 Context 子接口继承，无独立持有——合并候选，与 #9 TimerService 合并同批处理）；**单子类抽象类** `RichIterativeCondition`（唯一子类 RichCompositeIterativeCondition）；**待核验** `RecoveryTailResumeSource`（main 零实现，消费点 `RemoteTaskDeploySupport.java:379` 属恢复收敛领域，与 RC 协调）、`ITableLookup`（main 生产链路缺失，基础实现仅 test 有）。

## 范围与 Non-Goals

**承接**：注释/死代码清理、契约卫生（魔数/裸字符串/矛盾标记）、同名类收敛、演示代码治理、06-30 残留核验、交付卫生。

**Non-Goals（显式排除，已有 owner）**：
- 巨型类拆分（JobCoordinator 3161 / StreamModelDslBuilder 2917 / WindowOperator 2806 / CheckpointCoordinator 2424 等）→ RD-05（`nop-stream-r5-successors.md`）；**代码块级重复**（executor 双实现 / 窗口 adapter / fraud-example ~50 行重复）→ RD-06/07/08；**Stage-NN 考古注释家族全量清理**（main 273 处/117 文件）→ RD-13。RF-2/RF-5 仅处理底账点名项，块级重复与 Stage-NN 家族归 successors 波次。
- 恢复协议正确性/收敛 → RC-1~5（`nop-stream-recovery-convergence-roadmap.md`）；其中 DA-F5a/F5b、AUD-3/5/6、OA-6 注记、DA-CEP4 已被 RC-5 点名，本 roadmap 只链接不重复。
- 性能优化（AUD-6 正则静态化等已归 RC-5；其余性能项有历史裁定）。
- core 内部包级强连通（Flink 血统固有形态，已有裁定）。
- `nop-*-api` 公共 API 变更（Protected Area plan-first，本 roadmap 不触碰）。

## 工作项

| WI | 内容 | 验收 | 状态 |
|----|------|------|------|
| RF-1 | 交付卫生：剔除工作区混入的 nop-ib diff（移回独立分支或 stash）；清 `MULTI_JVM_GATE` marker | git status 无 nop-stream 任务无关 diff | `done`（2026-11-30：RC-1/RC-2b wip + nop-ib syncMissing + nop-rule db artifacts park 至分支 `park/nop-ib-rc-wip-2026-11-30`（commit e8bd613437，可回收）；MULTI_JVM_GATE 随 park 移除；master 干净） |
| RF-2 | 注释与死代码清理批：底账 #1/#2/#4/#5/#6（重复 javadoc、缩进、注释代码行、ISqlStreamCompiler wrapper 删除 + test 迁移、deprecated alias 清理）；WatermarkEstimator（底账 #3）**先裁定是否推翻 Stage 49 defer**，推翻才删，否则登记 defer 维持。边界：仅处理底账点名项，Stage-NN 考古注释家族归 RD-13 | 各文件 diff 零逻辑变化（编译 + 受影响模块测试绿）；删除项 grep 无调用方证据落档；MemoryBudget 仅链接 R4-02 裁定不改标记 | `done`（2026-11-30 commit 87c5914221：#1 双 javadoc 归位（RemoteTaskDeploySupport provisioning 块→provisionStateBackends；SubtaskPlanBuilder 两块→buildSubtaskPlan/resolvePipelineSpec）；#2 死代码行删除；#4 wrapper 删除 + TestWi16 迁 node form（grep 实证生产调用方均走 compileSqlNode/compileTransformNode，DslBuilder javadoc 链接同步）；#6 getShardCount alias ×2 删除（生产调用方走 KeyedStateBackend 包级方法，grep 证据见 commit diff），test 改 getMaxParallelism；#3 裁定推翻 Stage 49 D1 的占位类保留——defer 决策仍归 connector-design.md §4.0，接口 0 实现 0 引用 + R6 审计同判，WatermarkEstimator 删除；#5 MemoryBudget 维持 R4-02 标记未动；PollingJdbcMessageService:93 缩进已由先前提交修复（核验无需动码）；编译 + rocksdb162/flow330/runtime149/sql190 全绿） |
| RF-3 | 契约卫生批：`INPUT_CHANNEL_CURSORS_KEY`（底账 #8）入注册表/常量契约（barrierId-8 魔数已由 plan 2026-11-29-1 消除，勿重开） | 裸字符串消除 + 契约常量单一出处 + CheckpointBarrierTracker 相关测试绿 | `done`（2026-11-30 核验性关闭，零动码：常量已是 `CheckpointBarrierTracker.INPUT_CHANNEL_CURSORS_KEY`（core :52，public static final，javadoc 点名跨层消费方 RemoteTaskDeploySupport）；全仓 grep 实证生产面 0 处裸字符串，writer（tracker :466）与 reader（runtime deploy :277）均引用常量；core 测试 2028/0 绿） |
| RF-4 | 同名类收敛批（均先裁定后动码）：**TimerService 合并**——删除 `cep/time/TimerService`（TimeContext 严格子集，底账 #9），`NFA` 4 处参数 + 内部字段改 `TimeContext`，`CepOperator.TimerServiceImpl` 删除改直接适配（cep 模块内 3 文件，无 checkpoint/序列化契约）；WindowSpec 3 份边界裁定（合并或 doc 澄清）；StreamModel/State 命名冲突裁定（rename 或 javadoc 澄清）。每个接口动码前先做必要性核验（调用方零 → 删；单方法子集 → 合并入父接口；真链 → 保留 + 边界 doc） | `cep/time` 收敛为单一接口 `TimeContext`；NFA 相关 CEP 测试套全绿；其余各组出具裁定（代码收敛 or 边界 doc），Rename 类需全仓引用更新 + 编译测试绿 | `done`（2026-11-30 commit 13390c68d2：TimerService 合并落地——`cep/time` 现仅剩 `TimeContext` 单接口；NFA 5 处改 TimeContext，CepOperator 删 TimerServiceImpl、userTimerService 直连 ContextFunctionImpl（两者同为 internalTimerService.currentProcessingTime 代理，零行为变化），cep 测试 195/0 绿。其余各组裁定=保留+边界 doc：WindowSpec×3（graph 声明 DataBean / operators 类型化运行时构建 / sql 编译期局部 DTO，分层互不替代）、StreamModel×2（core Java DSL 声明模型 vs flow XDSL codegen 模型）、State×2（NFA 匹配自动机状态 vs keyed state 访问接口）——5 处 javadoc 同名类消歧已落） |
| RF-5 | fraud-example 治理：demo/gen 代码（底账 #10 清单）迁 test 或独立 sample 面；pom 直接依赖（11 条）逐项裁剪核验（rocksdb 等）；System.out 输出策略从 RF-7 裁定继承（Phase C 内 RF-7 先行）；`MULTI_JVM_GATE` 为 untracked 文件按 untracked 清理（配合 RF-1）。边界：块级重复归 RD-08 | main 仅留可复用示例模型代码；依赖清单有逐项存在理由 | `done`（2026-11-30：demo/test-harness 类迁 test scope——FraudDetectionDemo、util/MockTransactionGenerator、state/DemoKeyedStateStore、scenario/ReplayableCdcSourceFunction、scenario/DirectoryFileSourceFunction（grep 实证消费方全在 test 面；spawned JVM 继承 test JVM classpath——`ClusterPipelineFactory` 契约，移动安全；demo stream.xml 的 bean 装配点全在 test 支撑类）；main 保留 16 个可复用示例模型类（model/pattern/scenario transforms/CdcChangeDecoder/UserTransactionHistory）。pom：main scope 收敛为 cep+debezium（core 经 cep 传递），flow/connector-jdbc/connector/runtime/rocksdb 全部降为 test scope，逐项存在理由落 pom 注释。System.out 按 RF-7 入口策略保留；MULTI_JVM_GATE 已随 RF-1 清除；块级重复归 RD-08 不动） |
| RF-6 | 06-30 残留核验批：底账 #12 全项逐条核验（wildcard import、InputGate raw null、硬编码值配置化/命名常量、UOE 桩实现或删除、runtime→cep 幽灵依赖） | 每条出具核验结论（修复 / 证据性关闭）落档 | `done`（2026-11-30 全部证据性关闭，零动码：① wildcard import main 零命中（仅 test 侧常规 static-star/util-star）；② InputGate `return null` 零命中，全 Optional.empty()（旧 6 处已重构）；③ 硬编码值均已命名常量化：`InputGate.IDLE_PARK_NANOS`、`TaskManager.DEFAULT_HEARTBEAT_INTERVAL_MS=5000`（构造校验 fail-fast）、`InMemoryClusterRegistry.LEASE_TIMEOUT_MS=15000`/`JdbcClusterRegistry.DEFAULT_LEASE_TIMEOUT_MS`；④ UOE 桩已消化：forceNonParallel 完整实现 + TestForceNonParallel/TestParallelismLockedPropagation 钉子，现存 9 处 `throw new UnsupportedOperationException` 均为 rule-#24 typed fail-fast 拒绝（normalize <sql>/<sqlTransform>、GroupPattern 不支持子句、DemoKeyedStateStore 归 RF-5）；⑤ runtime→cep import 零命中） |
| RF-7 | launch/CLI 日志策略统一：底账 #14（不逐点改，先定策略：入口 stderr 保留 vs 统一 logger） | 策略裁定落档 + 按 strategy 执行 | `done`（2026-11-30 裁定：**CLI 入口 stderr 保留**。全仓 main 17 处 System.err/printStackTrace 全部位于 CLI 入口 main 方法（TaskManagerMain/JobCoordinatorMain/StreamMaintenanceMain + 3 个 maintain command）——usage 输出与 logger 初始化前/失败时的 fatal 报告走 stderr 是 CLI 惯例且不依赖 logger 装配；服务/框架运行时面继续 SLF4J（LOG.*），禁止在非入口代码新增 System.err/printStackTrace。按此策略执行 = 零动码） |
| RF-8 | format-avro 模块存续评估：3 类归并 connector/format 层 or 确认独立必要 | 裁定落档；若归并则模块删除 + 依赖面更新 | `done`（2026-11-30 裁定：**确认独立必要**。WI18（plan 2341）交付的 Confluent wire-format 编解码（AvroWireFormat magic+schemaId+binary + AvroSchemaRegistryClient + StreamAvroException，3 main + 3 test），pom 仅 core+avro 依赖；零模块依赖它——刻意的可选 codec 面，connector 层按需挂接（DslBuilder <coders> 错误信息即指向该挂接点）。归并将把 avro 依赖强加给不需要的 connector 模块，不动码） |
| RF-9 | 接口必要性核验批（底账 #16，必要性三分类原则同 RF-4）：删除 `cep/EventComparator`（断钩子：字段存而零调用）与 `IterationRuntimeContext`（零实现 + RichFunction API 瘦身，**先裁定 Flink 兼容面保留边界**）；`TimeContext` 合并（随 RF-4 TimerService 批同点执行）；`DataStreamSource`/`FunctionInitializationContext`+`FunctionSnapshotContext`/`MergeFunction`/`SimpleSerializer` 单实现面收敛；`RichIterativeCondition` 扁平化裁定；`RecoveryTailResumeSource` 仅核验登记（与 recovery-convergence 协调，本批不动码）；`ITableLookup` 生产链路缺失核验 | 每项出具删除/合并/保留裁定 + grep 实证落档；动码项编译 + CEP/core 受影响测试绿 | `done`（2026-11-30 核验落档，仅 RF-4 已携带的动码项：① **EventComparator 裁定保留**——底账"断钩子"已失效：live 链 `CepOperator:1050`（null 分支）+`:1387`（`stream.sorted(comparator)` 真调用），公开 API `CEP.comparator`/`PatternStream.withComparator`/`PatternStreamBuilder` 全链贯通，2 个 cep 测试在用；② **IterationRuntimeContext 保留**——Flink 兼容面（RichFunction.getIterationRuntimeContext 公开 API + AbstractRichFunction 转发 + RichIterativeCondition typed UOE 拒绝），零实现属 Flink 形态忠实复刻，不瘦身边界登记于此；③ TimeContext 合并随 RF-4 完成（cep/time 单接口）；④ DataStreamSource（env.addSource/fromElements 公开返回类型，Flink parity）、FunctionInitialization/SnapshotContext（CheckpointedFunction 用户 API 参数面，多测试实现）、MergeFunction（addWindow 回调策略点，生产+测试多形态）、SimpleSerializer（BasicTypeInfo 类型层级抽象）——均**保留**，单实现不构成删除理由；⑤ RichIterativeCondition 保留（Flink parity 结构，单子类非坏味道）；⑥ RecoveryTailResumeSource 核验：main 实现已存在（fraud-example ReplayableCdcSourceFunction/DirectoryFileSourceFunction），消费链 RemoteTaskDeploySupport:360 活——底账"零实现"失效，域归 RC 不动码；⑦ ITableLookup 核验：生产链缺失确认（仅 test 构造实现；main 侧 CachingTableLookup 无生产构造点）——接口保留，watch-only 登记 successor=connector dim-lookup 装配 plan） |

## 阶段状态

- Phase A（RF-1/RF-2，低风险纯清理）：`done`（2026-11-30）
- Phase B（RF-3/RF-6，契约 + 核验）：`done`（2026-11-30，双双证据性关闭零动码）
- Phase C（RF-4/RF-5/RF-7/RF-8/RF-9，结构裁定类；执行顺序 RF-7 先于 RF-5，RF-4 与 RF-9 的 TimeContext 合并同批执行）：`done`（2026-11-30）

## 风险

- RF-2 中 WatermarkEstimator 删除与 MemoryBudget 处置均涉及既有裁定（Stage 49 D1 defer / R4-02）——删除或去标记前必须先推翻原裁定并登记 reversal owner，否则维持现状。
- RF-4 rename 面波及全仓引用，需 grep 全引用 + 编译测试全绿；拿不准时降级为 doc 澄清。
- 删除 @Deprecated 项前必须保留 grep 无调用方证据（防止文档/反射引用漏网）。

## 执行约定

- 底账行号为立项时快照，并行提交会漂移：**每个 WI 执行时先按类名 grep 重锚**，以实测为准。

## 复触发条件

- 深审/审计新增结构性条目且无现有 owner 时；
- 巨型类拆分（RD-05）执行前，先扫一遍本 roadmap 是否有可顺带的清理项。

## Closure

Status Note: RF-1~RF-9 全部 done（2026-11-30）。执行面 commits：e8bd613437（RF-1 park）、87c5914221（RF-2）、13390c68d2（RF-4；fraud 文件迁移随并行 RC 会话 33308d3dd8 入库）、b6b6566457（RF-5 pom 收敛 + RF-7/8/9 裁定）、52af7f726f（收口文档）。RF-3/RF-6 证据性关闭零动码；RF-9 产出为裁定落档（两条底账删除判定被 live 证据推翻或裁定为 Flink parity 面），符合 WI 验收「每项出具裁定 + grep 实证落档」。
Completed: 2026-11-30

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent（本会话外派 fresh closure auditor，与实现会话隔离）
- Evidence: 9/9 WI 逐项 PASS（live repo 核验：commit 存在性 + diff 覆盖、grep 零残留、cep/time 单接口、fraud main 16 类 + demo 类在 test、pom main scope 裁定一致、WatermarkEstimator/EventComparator 等判定与 live 代码吻合）；文本一致性 PASS（Status 头/三 Phase/九 WI 无 todo/in-progress 残留；`ai-dev/logs/2026/11-30.md` 顶部收口条目在位）。审计备注（非缺口）：磁盘 MULTI_JVM_GATE 为 .gitignore 忽略的本地残留（已随手删除）；SourceReaderContext/RemoteTaskDeploySupport 注释级提及非代码引用。
- 验证收据：core 2028/0、flow 330/0、runtime 149/0、rocksdb 162/0、sql 190、cep 195/0、fraud 120/0（nop-ib junit-fork，job-6，重构后 pom 下全量绿）；`node ai-dev/tools/check-doc-links.mjs --strict` 本任务引入 0 错误（余 9 处 deepwiki 既有断链，沿立项会话既有裁定登记）。

Follow-up:

- ITableLookup 生产链装配（RF-9 watch-only 登记，successor = connector dim-lookup 装配 plan，无现有 owner 时按复触发条件立项）；
- 巨型类拆分 / 块级重复 / Stage-NN 注释家族归 RD-05/06/07/08/13（`nop-stream-r5-successors.md`），本 roadmap 不承接。
