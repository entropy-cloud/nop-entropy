# sql-subset-and-semantics——D1/D3/D4/D5/D6/D15 六条裁定落档

> Status: active

## 1. D1 结果表语义 = (a) 终值语义降级

| 项 | 内容 |
|---|---|
| 选项 | (a) 终值语义降级：`<reduce>` last-value-wins 加模型语义标注；(b) 算子内模拟 retract 加 upsert sink；(c) `StreamRecord` 加 RowKind |
| 结论 | **(a)**。模型与文档必须显式标注 **last-value-wins 终值语义：非 append-only、非 retract**（引擎无逐条追加式聚合输出面） |
| 理由 | `StreamRecord` 仅 value/timestamp/hasTimestamp 三字段（`StreamRecord.java:38-48`），(c) 触及元素模型契约；`AccumulationMode.ACCUMULATING_AND_RETRACTING` 为 spec-only 且 `WindowOperator.java:449` 对其开期 fail-fast；`SinkConsistencyCapability.UPSERT_BY_KEY` 全仓零调用方，(b) 需首次接线撤回输出路径，范围显著变大；`<reduce>` 语义即逐条 emit 当前归约值（`StreamReduceOperator.java:87-106`，last-value-wins），(a) 直接采用它并显式标注 |
| 落地面 | `<reduce>` 映射带 last-value-wins 语义标注（**不得写成 append-only**）；有序缓冲与 join 保持终值输出 |

### 对 D9-D12 的输入约束

1. D1=(a) 关闭 retract 路线 → D10「(c) 路线下必须放行」分支失效；放行 ACCUMULATING 的必要性不来自 retract 路线。
2. `ACCUMULATING_AND_RETRACTING` 维持 spec-only fail-fast（`WindowOperator.java:449` 既有门禁不因 (a) 改变）。
3. D12 的 per-transform parallelism 与 2PC 门禁不因 (a) 改变（productization per-transform parallelism / builder 强化交付 既有约束原样保持）。

## 2. D3 EQL 窗口语法补全范围 = 语法全集直增（补录）

| 项 | 内容 |
|---|---|
| 选项 | 按方言裁剪语法 / 全集直增 |
| 结论 | **语法全集直增，方言差异不进 grammar**；能力经 dialect `<features>` 下发，缺省不启用，翻译期未启用抛 `ERR_EQL_DIALECT_NOT_SUPPORT_FEATURE` |
| 理由 | D3 分层原则落地机制（roadmap §3.3）：grammar 全集直增单一口径；能力开关下沉 dialect（`dialect.xdef:45-58` 24 能力位、`default.dialect.xml:15-23` 集中缺省）；翻译期裁决点全仓仅一处（`EqlTransformVisitor.java:1477-1483`，错误码 `OrmEqlErrors.java:191`） |
| 落地面 | grammar 全集直增、dialect 能力位、启用矩阵实跑（sql-window-dialect-matrix.md） |

## 3. D4 流时间窗口语法 = TUMBLE/HOP/SESSION 伪表函数

| 项 | 内容 |
|---|---|
| 选项 | `TUMBLE(t, INTERVAL)` 伪表函数 / `WINDOW` 子句 / stream-only 标记 |
| 结论 | **伪表函数**。语法落 nop-persistence/nop-orm-eql/model/antlr/DMLStatement.g4 的 `sqlTableSource`/`sqlSingleTableSource` 表源分支（新增伪表函数变体；该文件 `:144-148 sqlTableSource` 两分支、`:150 sqlSingleTableSource`，`//groupWindow : regularFunction;` 残迹 `:191-192`、TUMBLE 注释残迹 `:216-218` 是历史意图证据）；AST 节点落 `model/ast/io/nop/orm/eql/ast/EqlAST.xjava` |
| 流目标映射 | 窗口 assigner 参数化（windowingStrategies 声明面承接，SQL 编译器消费）；时间列 t 的绑定立场见 D7 §5 时间列绑定 |
| RDBMS 目标 | T1/T2/T3 三档：T1 直通（仅流目标，产物标注 stream-only）；T2 近似（**全部语义不等价，产物必须标注**；仓库内唯一可证映射 `oracle.dialect.xml:184-186` date→trunc；PG date_trunc / TimescaleDB time_bucket 可用性属外部事实，**未在本仓库验证**，各方言映射写法以方言实跑矩阵为准，见 sql-window-dialect-matrix.md）；T3 拒绝并给替代建议 |
| 落地面 | 窗口 grammar 全集、方言能力位与映射矩阵、流目标映射、三档策略（见 4c） |

## 4. D5 全局 ORDER BY 与 LIMIT = keyed TopN 放行、全局排序维持排除

| 项 | 内容 |
|---|---|
| 选项 | 排除 / keyed 缓冲近似 |
| 结论 | **keyed TopN 放行，全局排序维持排除**。放行的语义形态 = 每键分组内取前 N（keyed TopN 近似）；语法载体在实施时实测裁定（参考形态 `WHERE rn <= N` 基于 OVER ROW_NUMBER 构件，非锁定语法；已知边界两处——子查询表源现 fail-fast，同层 WHERE 引用窗口输出的 QUALIFY 类语义未核实）。无 GROUP BY 键的全局 ORDER BY / 全局 LIMIT 维持排除 |
| 被拒方案及理由 | (1) 「引擎无 sort/TopN 设施」曾支撑全局排除：该理由在全局分支仍成立（维持排除）；keyed 分支已失效——PerKeyOrderedBuffer 每键有序缓冲 + ROW_NUMBER frame（OverWindowOperator）已具备。(2) 「keyed 缓冲近似引入全量状态与正确性边界问题」不成立：keyed 形态下状态有界——每键缓冲受 watermark 推进清理，状态规模 O(每键窗口内元素数) 而非全局全量；正确性边界由钉语义测试（乱序/迟到/键内并列秩）承担 |
| 边界注记 | 本裁定不预授实施所需的模型级结构变更：若落地所需声明结构构成注册表结构变更/新条目类型/条目集变更，须另走 vision §六#1 补记；由既有已授权模型类型承载的声明形态不在此列。**放行≠已实施**：全局 ORDER BY / LIMIT 编译期 fail-fast（StreamSqlCompiler compileQuery，pin 码 `nop.err.eql.dialect-not-support-feature`）维持现状 |
| 不支持清单（全局排序部分） | 全局 ORDER BY / LIMIT；非等值 / 范围 join；CDC retract 全链路；Flink SQL 方言兼容；DATE/TIMESTAMP/DECIMAL 列绑定（见 D7 §5）；CEP 级复杂编排 |

## 5. D6 分析窗口流上执行语义 = 事件时间

| 项 | 内容 |
|---|---|
| 选项 | 事件时间 / processing-time 近似 |
| 结论 | **事件时间**。分析窗口（OVER）与双流 join 共用 watermark 与每 key 有序缓冲设施 |
| 理由 | processing-time 近似使两目标（RDBMS 翻译对照 + 流执行）结果不可对照，破坏双目标一致性验证；事件时间与既有 watermark 体系一致（水位合并路径已有多通道合并证据，见 multi-input-model.md） |
| Q2 归属 | 窗口 frame 在事件时间下的「重开/修正」表达：D1=(a) 无 RowKind，不引入修正语义；frame 重开按事件时间重算语义处理，在有序缓冲构件设计中落实，不另开裁定 |
| 落地面 | 每 key 有序缓冲（TestAnalysisWindowEventTime）与 join 共用设施（join-operator.md） |

## 6. D15 多库实跑降级档 = 允许降级 + 强制标注

| 项 | 内容 |
|---|---|
| 选项 | opt-in 实跑为硬门 / 允许 H2 实跑加其余方言快照比对降级 |
| 结论 | **允许降级，但必须在交付说明逐方言标注未实测，禁止无标注收口** |
| 协议 | 默认 H2 实跑（不依赖 Docker）；`-Dnop.test.docker.enabled=true` 可用时实跑 PG / Oracle / MySQL / MariaDB / MSSQL（5 个既有 Testcontainers 方言测试，注解见 `TestPostgreDialect.java:16` 等）；Docker 不可用时其余方言以 SQL 快照比对（golden）降级，交付说明逐方言标注「未实测」 |
| Q1 | CI 是否纳入该 flag 保持未决（本裁定不裁）；窗口相关实跑按 opt-in 执行 |

## 4a. D5 不支持清单

清单对照 live 实现定稿。每项附 fail-fast 形态与代码指认——清单不是愿望列表，每一项都有当前的显式失败路径：

| # | 不支持项 | 当前 fail-fast 形态 | 指认 | 文档锚点 | 建议开关 |
|---|---|---|---|
| 1 | 全局 ORDER BY / LIMIT（D5；**keyed TopN 已放行，放行≠已实施**） | 全局排序（无 GROUP BY 键）维持排除：编译器不支持清单对 SQL 文本报 `nop.err.eql.dialect-not-support-feature`（StreamSqlCompiler compileQuery）；引擎无全局 sort/TopN 设施。keyed TopN（每键取前 N）经 D5 修订放行 | sql-subset-and-semantics §4 |
| 2 | 非等值 / 范围 join | join 声明面仅等值键集（leftKeyExprs/rightKeyExprs 数量相等校验，`nop.err.stream.invalid-arg`） | StreamModelDslBuilder.validateJoinDeclarations；TestParameterizedJoinModel.keyCountMismatchFailsFast | sql-subset §4a#2 / join-operator.md | 无（排序设施缺） |
| 3 | retract / CDC 全链路（D1=(a) 终值语义降级） | 模型语义标注 last-value-wins，非 append-only 非 retract；`<reduce>` 逐条 emit 当前归约值 | sql-subset-and-semantics §1；StreamReduceOperator | sql-subset §4a#3 / sql-subset §1 | D1 裁定重开 |
| 4 | Flink SQL 方言兼容 | 非目标（roadmap Non-Goals），编译器不解析 Flink 方言 | roadmap Purpose | sql-subset §4a#4 / nop-stream-sql.md #2 | 无（非目标） |
| 5 | DATE / TIMESTAMP / DECIMAL 列绑定（D7） | 九受管类型闭集严格解析，集合外类型名 `nop.err.stream.invalid-arg` | StreamSchemaRegistry.resolveManagedType；TestStreamSchemaConsumer | sql-subset §4a#5 / sql-compiler-contract §1.3 | CAST 闭集已覆盖字面转换 |
| 6 | DISTINCT 聚合（**已支持**——`DistinctAggregateWrapper` 按求值后参数值去重，merge 重放对侧未见过的新值保证恰一次计数；restore 经 `SqlAccShapeUtil` 形状归一化。仍排除：SELECT DISTINCT 非聚合 dedup、UNION DISTINCT） | DISTINCT 聚合不在 fail-fast 清单 | TestStreamSqlAggregations.distinctFiltersDuplicates / distinctMergeReplaysOnlyUnseenValues / distinctCompositeAccumulatorSurvivesSnapshotCopyAndContinues、TestStreamSqlCompiler.distinctAggregateShape | sql-subset §4a#6 | — |
| 7 | 标量子集外表达式（正则函数调用 / IN 子查询 / 参数标记 / null AST；CASE/CAST 已放行且 CAST 目标限九受管闭集——DECIMAL/NUMBER/DATE/TIMESTAMP 仍排除） | StreamSqlExprCompiler 分派默认分支抛 `nop.err.stream.invalid-arg`（含 AST 节点类型）；CAST 闭集外经 SqlCastHelper typed fail-fast | TestStreamSqlExprCompiler.outOfSubsetFailsFastWithStreamSideCode / castOutsideClosedSetFailsFast | sql-subset §4a#7 / nop-stream-sql.md #2 | UDF 见 AI 开发记录区对应 roadmap |
| 8 | FULL 窗口 join（窗口补齐语义） | join 声明面校验：窗口 join 的 joinType 限 INNER/LEFT，`nop.err.stream.invalid-arg`（FULL 非 window 补齐属 join-operator.md 评估项，非窗口 FULL join 不受限） | TestParameterizedJoinModel.fullWindowJoinFailsFast | sql-subset §4a#8 / join-operator.md | join-operator.md 评估项 |
| 9 | CEP 级复杂编排 | 非 SQL 子集目标（CEP 独立设计，见 cep-design.md） | vision Non-Goals | sql-subset §4a#9 / nop-stream-cep | 需真实需求+owner 裁定 |

## 4b. 纳入面总表

| 能力 | 纳入形态 | 依据 |
|---|---|---|
| SELECT 投影 | 标量子集：列引用（含限定名）/字面量/算术（+ - * / %，除法恒 double）/比较/AND-OR-NOT/IS NULL/BETWEEN/IN 值列表 + CASE（简单/搜索）与 CAST（目标限九受管闭集——EQL StdSqlType 名映射） | StreamSqlExprCompiler；TestStreamSqlExprCompiler |
| WHERE | 既有 filter 通路（xpl-fn 内联）+ 编译器形态（同标量子集） | stream.xdef filter |
| 聚合 | sum/count/avg/min/max 五 id（与 BaseRule.g4 五关键字对齐）；COUNT(*) 无参形态；DISTINCT 聚合支持（supersede 4a#6——参数值域去重，COUNT(*) DISTINCT 以整记录为去重域）；精确去重的内存代价 = 每组去重值数量（窗口聚合随窗清除，持续聚合随作业生命周期） | StreamSqlAggregations.builtinIds 钉子；DistinctAggregateWrapper |
| HAVING | GROUP BY + 聚合路径编译为 aggregate 后 filter（windowed + continuous 两路径，AggregateRef 解析 `event[N]` 槽位）；canonical 形态（聚合仅出现在 HAVING 不在 SELECT）支持；无 GROUP BY 的 HAVING 与 join + HAVING typed 拒绝；无 GROUP BY 聚合已放行（合成单键单归约），全局聚合 + HAVING 组合维持排除 | StreamSqlCompiler.insertHavingFilter；TestStreamSqlCompiler.havingFilterShapeWindowed / havingOnlyAggregateCanonicalShape / havingOnJoinFailsFast / havingWithoutGroupByFailsFast |
| GROUP BY | keyBy（keyExpr）+ 窗口聚合（aggregatorRef）或持续聚合（keyBy + reduce，D1=(a) last-value-wins 终值语义——非 append-only 非 retract，中间归约值逐条 emit；标注见 StreamReduceOperator/AdvancedTransforms.buildReduce javadoc） | stream.xdef；TestContinuousGroupBy |
| 流时间窗口 | 伪表函数三变体（D4 形态全集）：`TUMBLE(t, INTERVAL)` + **`HOP(t, slide, size)`（Flink TVF 参数序）与 `SESSION(t, gap)`**——grammar 规则↔AST 类一一对应（sqlHopTableSource/sqlSessionTableSource，prop label 与 AST prop 恒等）；间隔三原则（常量/正值/短单位）对 HOP 双 interval 分别适用，本仓裁定 slide<=size（sql 层+DSL 层双守卫，引擎不校验）；流目标映射：TUMBLE/HOP/SESSION→keyBy+window+aggregate（strategy windowFnId=tumbling/sliding/session-event-time，HOP 增 slide 属性）/无伪表函数有 GROUP BY→keyBy+reduce 持续聚合（D1 last-value-wins）/无 GROUP BY→全局聚合（合成单键 keyBy 单归约，HAVING 组合维持排除）/窗口伪表源+全局聚合 fail-fast/HOP 与 SESSION 的 plain 管道声明 fail-fast；窗口列命名契约 window_start/window_end（保留名 typed 拒绝，剩余暴露项状态见 AI 开发记录区对应 roadmap）；ORM 通道 resolve fail-fast `nop.err.eql.table-source-not-resolved`（stream-only，T1 直通），toSQL 渲染逐字回显；RDBMS 目标 T1/T2/T3 三档（见 4c） | sql-subset-and-semantics §3；TestEqlTumbleGrammarParse；TestEqlHopSessionGrammarParse；TestStreamSqlCompiler；TestSqlHopSessionDeclaration |
| `<sql>` 声明面 | 顶层 `<sql sinkBean>` 元素（sql 文本 + 内嵌 schema + sinkBean）——模型级生成器而非 transform：builder.build() 前经 ISqlStreamCompiler SPI（flow 定义 / nop-stream-sql 实现）编译为完整流模型 XML 回读替换；`<sql>` 必须是模型唯一内容（并存 fail-fast）；无 provider fail-fast 点名 nop-stream-sql | stream.xdef；TestSqlModelExpansion（flow fake 展开/无 provider）；TestSqlModelDeclarationE2E（sql 真实接线反空壳） |
| 双流等值 join | 声明面（joins/joinRef，恰两条上游边）+ 运行时；HASH 边禁入；非对称宽限（leftTimeout/rightTimeout 与对称 timeout 互斥、恰一或双声明、未声明侧缺省 0——配对面≡对称 min，LEFT 完成时点解耦，vision §六#1 字段扩展补记授权） | validateJoinDeclarations；join-operator.md |
| 静态维表 lookup | process 桥接形态：ITableLookup 注入（应用实现包 IJdbcTemplate/IBatchLoader） | ITableLookup |
| union 多流 | DataStream.union；重复声明边=重复合流 | multi-input-model.md |
| 窗口声明 | windowingStrategies（duration 参数化 + D9 allowedLateness 放行 + D10 ACCUMULATING 声明接线——DISCARDING/ACCUMULATING 双档声明即所得，A&R 双层拒绝 + emit 两档——`<sql>/<strategy emit="UPDATE|CLOSE">`，UPDATE 逐记录发射隐含 ACCUMULATING，仅窗口聚合查询合法，其余路径与 join 引用 fail-fast + D25 时间列 lateness——`<field lateness>` 列级形态，仅伪表函数（TUMBLE/HOP/SESSION）时间列生效映射 strategy allowedLateness，非时间列/负值/无 strategy 路径 fail-fast；查询级水位延迟声明状态见 AI 开发记录区对应 roadmap） | window-failfast-decisions |

## 4c. W2 三档确认（D4 落点复核）

| 档 | 语义 | 确认结论 |
|---|---|---|
| T1 直通 | 仅流目标，产物标注 stream-only | 确认：TUMBLE/HOP/SESSION 在 RDBMS 无原生对应（外部事实未在本仓库验证），直通产物必须带 stream-only 标注 |
| T2 近似 | RDBMS 侧映射近似函数，**语义不等价必须标注** | 确认：仓库内唯一可证映射为 oracle date→trunc；各方言映射写法以方言实跑矩阵为准（sql-window-dialect-matrix.md） |
| T3 拒绝 | 无近似即拒绝并给替代建议 | 确认：拒绝时给 T1 降级建议（stream-only 执行） |

## 4d. SQL 链路错误码表（零新增码）

全部复用既有 `nop.err.*` 码；按链路阶段分组，每项与钉码测试对账：

**声明面（DSL 构造期，StreamModelDslBuilder / AdvancedTransforms）**

| 码 | 触发 | 钉码测试 |
|---|---|---|
| nop.err.stream.invalid-arg | aggregate bean/aggregatorRef 并存或双缺；join 上游非恰两条边；joinType 缺失；键集缺失/数量不等；timeout 依赖窗口或格式非法；union 无上游 | TestAdvancedTransforms（恰一两用例）、TestParameterizedJoinModel（六用例）、TestAdvancedTransforms.unionWithoutUpstreamFailsFast |
| nop.err.stream.ref-unknown | 未知 aggregatorRef/joinRef/windowStrategyRef | TestAdvancedTransforms.aggregateUnknownAggregatorRefFailsFast、TestParameterizedJoinModel（两用例） |
| nop.err.stream.upstream-type | aggregate 上游非 WindowedStream；union 上游 KeyedStream/WindowedStream | TestAdvancedTransforms（既有 + unionRejectsKeyedUpstream） |
| nop.err.stream.edge-hash-redundant | HASH 边入 keyBy/union/join | TestAdvancedTransforms.hashEdgeIntoUnionFailsFast、TestParameterizedJoinModel.hashEdgeIntoJoinFailsFast |
| nop.err.stream.not-implemented | sideOutput | TestParameterizedJoinModel.selfJoinTopologyWalksValidationToRuntimePlaceholder |

**编译期（SQL 文本 → AST → 求值器/声明面）**

| 码 | 触发 | 钉码测试 |
|---|---|---|
| nop.err.stream.invalid-arg | 标量子集外表达式（含 null AST）；聚合 fnId 未知；expr 编译失败；参数个数/类型不符；SELECT DISTINCT / UNION DISTINCT（DISTINCT 聚合不触发本码）；HAVING 无 GROUP BY 或 join + HAVING；schema 受管类型名未知；多入边 gate 配置冲突；无 resolver provider | TestStreamSqlExprCompiler.outOfSubsetFailsFastWithStreamSideCode、TestStreamSqlAggregations、TestStreamSchemaConsumer、TestMultiEdgeGateConfigConsistency、TestAdvancedTransforms.aggregateRefWithoutProviderFailsFastNamingDependency、TestStreamAggregatorFunctionResolver（unknownFnIdFailsFast/exprCompileFailureFailsFast/missingArgumentOnNonCountFailsFast/sumOfNonNumericColumnFailsFastWithSchema）、TestStreamSqlCompiler（distinctSelectFailsFast/unionDistinctFailsFastBagUnionOnly/havingOnJoinFailsFast/havingWithoutGroupByFailsFast） |

**运行期（方言能力与执行）**

| 码 | 触发 | 钉码测试 |
|---|---|---|
| nop.err.eql.dialect-not-support-feature | 方言未启用窗口能力位（既有消费点） | TestEqlCompileSql（既有断言） |
| nop.err.stream.invalid-state / job-execute-failed 等 | 既有执行期错误面（不在 SQL 子集新增范围） | 既有测试 |

## 4e. ASOF 时间就近 join 维持排除裁定

| 项 | 内容 |
|---|---|
| 选项 | 认定「时间就近匹配」单列于非等值 join 排除之外 / 维持排除 |
| 结论 | **维持排除**。「时间就近匹配」（ASOF join）仍归入非等值/范围 join 排除，不单列放行 |
| 引用边界母条款 | vision §四 Non-Goals「双流 Join」排除行——「非等值/范围/广播 join」；本档 §4a#2（非等值 / 范围 join）为其流侧清单条目 |
| 理由 | 放行需新增第二 join 类型（`EquiJoinOperator` 之外的时间就近匹配算子形态）与有序状态设施；真实需求未出现——比照多引擎对照裁定判例「roadmap 立项属缺口登记不构成真实用户需求」。Feldera LEFT ASOF + MATCH_CONDITION 仅 `>=` 的限制式 fail-fast 模板保留为未来放行时的形态素材 |
| 重开触发条件 | 真实用户需求出现，且 owner 认定「就近匹配≠范围 join」单列放行；届时实施另立（承接项见 AI 开发记录区对应 roadmap 的 Follow-up Backlog） |

## 7. 裁定一致性备注

- 本档为 D1/D3/D4/D5/D6/D15 的落档权威文本。
- 本档不裁 D7/D8/D13（归 sql-compiler-contract.md）、D14（归 sql-landing-decision.md）、D9-D12（归 window-failfast-decisions.md）。

## 8. transform 级 SQL 声明面

`<sqlTransform>` 顶点：EQL 子集/emit 两档/lateness 注解/错误码表（4d）与顶层 `<sql>` **完全共用**——`compileTransform` 与 `compileSql` 走同一 parse→分派管线，差异仅在产物形态：

| 维度 | 顶层 `<sql>` | transform 级 `<sqlTransform>` |
|---|---|---|
| 产物 | 完整模型（含 sink，替换全部内容） | 完整 `<stream>` 形态片段（无 sink；FROM source id=保留常量 `sqlTransformEntry`，builder 剥离拼接） |
| 位置约束 | 模型唯一内容 | 图中顶点：入度恰一（FORWARD、无 outputTag）、≥1 出边、fan-out 合法 |
| 多 source 形态（join/UNION） | 支持（编译入图） | fail-fast（片段单入口） |
| id 语义 | 编译器自命名（前缀 `s`） | builder 以顶点 id 前缀改名去重（transforms/edges/registries+引用同步） |

锚点：`StreamSqlCompiler.compileTransform`、`StreamModelDslBuilder.expandSqlTransforms`；测试 `TestSqlTransformFragmentCompile`/`TestSqlTransformExpansion`/`TestSqlTransformE2E`。
## 9. sum 聚合数值提升契约

**契约**：`sum` 聚合的数值语义不因输入类型分布改变。累加器为三通道精确累加器 `{long, double, BigDecimal}` + 双单调旗标 `sawFloating`/`sawDecimal`；结果阶梯：`sawDecimal → BigDecimal`（三槽归一相加）、else `sawFloating → Double`（long 槽并入）、else `Long`、else `null`。旗标一经置位不回落——消除旧实现的 0.0 类型塌缩。

**强制裁定（两分叉）**：
1. BigDecimal/BigInteger 超 double 域（≥1e308）不产生静默 Infinity：BigDecimal 通道精确累加；若混入 double 记录，`BigDecimal.valueOf(double)` 对 Infinity 抛 NumberFormatException（fail-loud，非静默）。
2. long + BigDecimal 混流：sawDecimal 优先，输出 BigDecimal（回归钉 sumLongPlusBigDecimalMixRuling）。

**merge 契约**：三槽各自相加 + 双旗标 OR（SumAgg.merge 与 SqlRowCompositeFunction 委托链同步；回归钉 sumMixedMergeCombinesAllSlotsAndFlags）。

**静态契约不变量**：`StreamSqlExprCompiler.aggregateResultType` 与 `TestStreamSqlAggregations.resultTypesFollowD7StyleRules` 零改动——schema DECIMAL 绑定在 SQL 子集外，BigDecimal 只经无型 Map 记录到达，静态类型规则天然不受影响。

**边界**：MinMaxAgg 混型 CCE 为独立条目不在本契约；Avg/Count 混型行为已正确。
