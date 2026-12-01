# 31. nop-stream-flow 双构建路径算子语义漂移比对（盲审）

- **日期**: 2026-12-02
- **审计对象**: `nop-stream/nop-stream-flow`（DslBuilder 直接构建路径 vs Normalizer+GraphIR 规范化路径）及 `nop-stream/nop-stream-core` 装配层
- **方法**: 盲审 live code（未读 ai-dev/audits、plans、bugs、lessons 历史记录）；逐算子比对 + 声明消费追踪
- **Status**: open（复核状态逐条标注：未复核）
- **设计基线**: `ai-dev/design/nop-stream/graph-ir-and-builder-design.md`（§3.2 归一化规则、不变量 4「声明字段消费或显式失败」、§3.6 SQL 入口契约）

## 两条路径的流水线

**路径 A（DslBuilder 直接构建，当前生产面）**：
```
stream.xml → DslModelParser → StreamModel(xdef bean, xpl 已编译为 IEvalFunction)
  → StreamModelDslBuilder.build()   (nop-stream-flow/builder/StreamModelDslBuilder.java:247)
      expandSqlModel / expandSqlTransforms → StreamEdgeSchemaValidator.validate
      validateDag(命名绑定/边声明/join/sideOutput/sideInput/participant/reachability)
      → 拓扑序 walk buildTransform → DataStream API 调用链 → Transformation DAG
  → env.execute()（checkpoint 引擎 / LOCAL / DISTRIBUTED 分支）
```
生产调用方：`StreamConfValidator.buildGraph`（nop-stream-flow/validate/StreamConfValidator.java:123）、quickstart `QuickstartSupport.java:76`。

**路径 B（Normalizer+GraphIR 规范化，绞杀式接入面）**：
```
stream.xml → XNode(xdef 校验后声明树)
  → SqlIrExpander.expand（sql/sqlTransform 展开）
  → StreamModelNormalizer.normalize(XNode) → GraphIR（纯数据，canonical JSON）
  → FlowKindResolvers.rewriteJoin / rewriteCepMultiPattern
  → IrJobGraphCompiler(ir, ctx) + flow kind resolvers → JobGraph
  → env.executeCompiledJobGraph / executeWithCheckpoint(JobGraph,…)
```
入口：`IrStreamLauncher.compile`（nop-stream-flow/assembly/IrStreamLauncher.java:77-180）。**当前仓库内无生产调用方**（仅测试/文档引用），全部用户流量走路径 A——因此下述漂移多为「未来切换路径时引爆」与「conf-validate 校验面 ≠ IR 执行面」类风险。

---

## 逐算子语义比对表

图例：✅=比对过，一致；⚠️=有差异（立案编号）；🚫=仅一条路径支持。

| 算子/面 | 并行度 | watermark | 时间语义 | 状态/声明消费 | name/uid | edge 元数据 | 错误处理 | 结论 |
|---|---|---|---|---|---|---|---|---|
| **source** | 两路径均 attr parallelism>0 生效、缺省继承 env/1（Dsl:2442-2450 / IR: N:632, C:204-207）✅ | env 级 watermarkInterval 仅路径 A 消费（见 FDP-14）⚠️ | event-time 由 tW 节点决定 ✅ | consistencyCapability 双路径均做 declared-vs-actual 校验（Dsl:2424-2436 / C:404-419）✅；**tableId 双路径 param key 不一致**（FDP-1）；**rateLimit 仅路径 A 包装**（FDP-2）；`<params>` 路径 A 拒绝、路径 B 消费（FDP-13）；outputType/maxParallelism 双路径均拒 ✅ | A: `Source:<id>`；B: 节点 id（声明差异，design §3.4）| — | 双路径均 bean/xpl 缺失 fail-fast ✅ | ⚠️ |
| **sink** | A: sink(…, declared) 显式；B: spec.parallelism ✅ | — | — | consistencyCapability 校验 ✅；inputType/maxParallelism 双拒 ✅；**`<params>` 反向差异**（FDP-13）；exactly-one-input 双路径一致（Dsl requireSingleInput / N:664-667）✅ | 同上 | — | — | ⚠️ |
| **map** | ✅（attr>0 setParallelism） | — | — | bean/xpl 语义一致（launcher 绑定同款 XplMapFunction, IRL:125-127）✅；**sideInputs 注入仅路径 A**（FDP-3） | — | — | — | ⚠️ |
| **filter** | ✅ | — | — | 同 map（FDP-3） | — | — | — | ⚠️ |
| **flatMap** | ✅ | — | — | 同 map（FDP-3） | — | — | — | ⚠️ |
| **keyBy** | A: keyBy 虚拟顶点带 parallelism；B: 摊平为边 HASH（声明差异 design §3.2）✅ | — | — | keyExpr 缺失双路径均 typed fail（Dsl:2620-2624 / N:312-316）✅ | B 无节点（声明差异）| HASH+keyExpr 边元数据保留 ✅ | ✅ | ✅（形态差异已声明） |
| **window**（虚拟构建点） | 路径 A: 窗口 parallelism 声明拒绝、须在 aggregate/reduce 上（Adv:185-193）；B: 无 window 节点 ✅ | — | event-time assigner 映射大致对齐（C:539-582 vs Adv resolveWindowAssigner）| **triggerId/evictorId/earlyResultsPeriod/lateData/emit 消费面仅路径 A**（FDP-4）；allowedLateness 双路径消费 ✅；accumulationMode 双路径消费 ✅；非 keyed window 双路径均拒 ✅ | 虚拟节点一致 ✅ | — | multi-downstream window 双路径均 typed fail（Adv / N:439-448）✅ | ⚠️ |
| **aggregate** | ✅ | — | — | aggregatorRef 内联双路径一致（N:787-805 / A4 顺序 IRL:148-161 vs Adv resolveAggregatorRef）✅；expr 聚合在 B 的 core 装配 typed fail（C:471-483，声明缺口）| — | — | — | ⚠️(声明) |
| **reduce** | ✅ | — | — | ✅（launcher 绑定 XplReduceFunction） | — | — | — | ✅ 比对过，一致（除 FDP-3 sideInputs 面） |
| **join** | ✅（rewrite 后 HASH joinSideKey） | window join 双路径均走 windowStrategyRef | — | **joinType 缺省/key arity/window-join 类型/timeout 无 window 校验全部漂移**（FDP-5） | tap 派生 id `<join>-tap-left/right`（B 特有，launch rewrite）| ✅ | ✅ | ⚠️ |
| **union** | ✅ | — | — | HASH-into-union：路径 A typed reject；路径 B 静默接受（FDP-8） | — | 多输入逐边保留 partitioning ✅（design §3.2） | ≥1 输入校验一致（Adv:967 / B 无显式检查）⚠️ | ⚠️ |
| **process** | ✅ | — | — | RichFunction fail-closed 双路径一致（C:203-218 / ProcessOperator.provider）✅ | — | — | — | ✅ 比对过，一致 |
| **custom** | ✅ | — | — | customType→params.bean 映射一致（N:521-524 / C:224-239）✅ | — | — | — | ✅ 比对过，一致 |
| **cep** | WI8 multi-pattern 双路径均展开（N:680-709 + IRL rewriteCepMultiPattern / Adv per-pattern）✅ | 无 watermark 时 CEP 停滞的处理在路径 A 有（Adv:1071 附近）；路径 B 依赖 tW 节点 | — | pattern XML canonical 保留一致 ✅；patternRef 双声明互斥 ✅；pattern id 唯一性仅路径 B（N:117-123），路径 A 由 sideOutput/tag 校验间接覆盖 ⚠️ | `id@channel` 派生（B） | — | — | ⚠️(轻微) |
| **timestampsAndWatermarks** | — | 节点级 watermarkInterval 双路径消费（C:260-262 / Adv）✅，缺省 200 一致 ✅ | ✅ | xpl assigner/generator 双路径同款 XplWatermarkStrategy（IRL:136-147）✅；watermarkStrategyBean ✅ | — | — | — | ✅ 比对过，一致 |
| **sideOutput** | ✅ | — | — | tag/condition 语义一致（FlowKindResolvers.sideOutput / SideOutputTapOperator）✅；**tag pairing 校验（无消费者/多消费者/目标类型）仅路径 A**（FDP-10） | — | outputTag 边 ✅ | — | ⚠️ |
| **edge partition** | HASH 双路径均需 keyExpr（Dsl:2114-2117 / C:144-158 HASH 无 keyExpr 落入 else typed fail）✅；REBALANCE 双路径均拒（Dsl:2145-2148 / C:155-158）✅；BROADCAST 双路径支持 ✅ | — | — | — | — | **flowControl 四属性：路径 A typed reject、路径 B 静默接受不消费**（FDP-6） | — | ⚠️ |
| **named bindings (as=/input=)** | — | — | — | 语义一致（Dsl:1282-1404 / N:212-296）：keyBy/sink as、source input、别名 transform id、双绑定、派生 id 冲突全部 typed fail ✅ | ✅ | ✅ | ✅ | ✅ 比对过，一致 |
| **sideInputs** | — | — | — | broadcast=false 双路径均拒（Dsl:1761-1769 / N:564-567）✅；**materialization/target 校验仅路径 A**（FDP-3） | — | — | — | ⚠️ |
| **sql / sqlTransform** | — | — | — | splice 语义镜像（SqlIrExpander 复用 DslBuilder.prepareSqlFragmentNode）✅；**入边 partition/outputTag/outDegree 校验仅路径 A**（FDP-7） | prefix 重命名一致 ✅ | — | — | ⚠️ |
| **requirements** | — | — | — | 路径 A 只接受 TWO_PHASE_COMMIT_SINK/DISTRIBUTED_EXECUTION；路径 B 接受全 20 枚举（GraphIRContracts.validateRequirements）→ 同一声明一条路径拒、另一条收（FDP-12，方向性已由 design §3.2 声明，DSL 面滞后） | — | — | — | ⚠️(声明) |
| **checkpoint/env 配置** | env parallelism/watermarkInterval 仅路径 A（FDP-14）| — | — | normalizer 声明边界「checkpoint/env 不入 IR」（N:55-57，已声明差异）；但 launcher 未补偿（FDP-14） | — | — | — | ⚠️ |

---

## 立案发现

### [FDP-1] source tableId 声明在 IR 路径因 param key 不一致被静默丢弃
- **严重程度**: P1
- **路径 A**: `nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/builder/StreamModelDslBuilder.java:2460-2490` — 写入 key `"declaredTableId"`
```java
// StreamModelDslBuilder.java:2471-2474
for (io.nop.stream.core.model.graph.GraphSourceSpec spec : env.apiIr().ir().getSources()) {
    if (irNodeId.equals(spec.getId())) {
        spec.getParams().put("declaredTableId", t.getTableId());
```
- **路径 B**: `nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/normalize/StreamModelNormalizer.java:627-630` — 写入 key `"tableId"`
```java
// StreamModelNormalizer.java:628-630
String tableId = t.attrText("tableId");
if (tableId != null && !tableId.isEmpty())
    putIfNotNull(s.getParams(), "tableId", tableId);
```
消费侧只读 `declaredTableId`：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/assembly/StreamJobBuilder.java:293-296、340-343`
```java
Object tableId = spec.getParams().get("declaredTableId");
final String declaredTableId = tableId != null ? String.valueOf(tableId) : null;
return fnCtx -> new io.nop.stream.core.operators.StreamSourceOperator<>(fn, declaredTableId);
```
- **现状**: 同一 `<source tableId="t1">` 走路径 A 时 IR spec 带 `declaredTableId`（operator 能盖变更元数据戳）；走路径 B 时 spec 只有 `tableId`，`StreamSourceOperator` 收到 null。
- **触发条件**: 任何带 tableId 声明的 source 走 `IrStreamLauncher` 编译执行。
- **后果**: 路径 B 用户丢失记录级变更元数据声明（下游依赖 tableId 的逻辑静默拿不到），违反 design §3.2「`<source tableId>` Provider 必须传入 source operator」与不变量 4。
- **建议**: normalizer 改写/补写 `declaredTableId`，或 StreamJobBuilder 双 key 回退读取；加双路径同 fixture 产出同 IR spec 的回归钉。
- **信心**: 高（三处代码直接对照）。
- **误报排除**: 检查过 `params.tableId` 是否经 StreamConnectorConfig 间接消费——bean/connector-function 路径的 operator 戳只认 `declaredTableId`；split-source 路径按设计不盖章（已声明），不受影响。
- **复核状态**: 未复核

### [FDP-2] source rate-limit 声明仅路径 A 消费，IR 路径静默不限速
- **严重程度**: P1
- **路径 A**: `StreamModelDslBuilder.java:2440` + `2500-2518`
```java
fn = applyRateLimitDeclaration(fn, t);
...
if (rows == 0 && bytes == 0) { return fn; }
return new RateLimitedSourceFunction<>(fn, new SourceRateLimiter(rows, bytes));
```
- **路径 B**: `StreamModelNormalizer.java:615-626` 只把数值放进 params：
```java
s.getParams().put("rateLimitRowsPerSecond", rateLimitRows);
s.getParams().put("rateLimitBytesPerSecond", rateLimitBytes);
```
消费侧无任何读取：`grep rateLimit nop-stream-core/src/main/java/.../StreamJobBuilder.java` 零命中；负值校验也只在 normalizer（N:620-624）有，core 装配不消费也不校验。
- **现状**: 声明被复制进 IR params 后死亡。
- **触发条件**: 带 `rateLimitRowsPerSecond="100"` 的 source 走 IR launch。
- **后果**: 限速声明静默失效（违反不变量 4「声明字段消费或显式失败」），下游/外部系统可能被全速数据冲击——与路径 A 行为（token bucket 阻塞源线程）实质相反。
- **建议**: core sourceProvider 统一包装 RateLimitedSourceFunction（params 在 IR 上，core 可直接消费），或在 normalize/assembly 期 typed fail 指向缺口。
- **信心**: 高。
- **误报排除**: 确认 connector catalog 未透传消费该 param（StreamConnectorConfig 只透传给 connector 工厂，引擎级 token bucket 在 wrapper 层，非工厂职责）。
- **复核状态**: 未复核

### [FDP-3] sideInputs 快照仅在路径 A 物化注入；IR 路径声明惰性且缺目标/bean 校验
- **严重程度**: P1
- **路径 A**: `StreamModelDslBuilder.java:1746-1816`（validateSideInputs：目标须 map/filter/flatMap xpl-form、拒绝 bean-form、Supplier bean 存在性/类型校验）+ `1835-1863`（materializeSideInputs：Supplier.get() 一次、freezeSnapshot 只读化、注入 xpl `sideInputs` 绑定，供 `XplMapFunction<>(body, sideInputScopes.get(t.getId()))` 使用，见 2598/2606/2614）。
- **路径 B**: `StreamModelNormalizer.java:558-578`
```java
XNode sideInputs = ctx.root.childByTag("sideInputs");
if (sideInputs != null) {
    List<Map<String, Object>> injected = new ArrayList<>();
    for (XNode si : sideInputs.getChildren()) {
        if (id.equals(si.attrText("to"))) {
            if (!"true".equals(si.attrText("broadcast", "false")))
                throw new IllegalArgumentException(...);
            Map<String, Object> one = new TreeMap<>();
            one.put("id", si.attrText("id"));
            one.put("from", si.attrText("from"));
            injected.add(one);
```
仅记录 `{id, from}` 到节点 params；随后 `IrStreamLauncher.java:126-133` 绑定的是**无 scope** 的裸包装：
```java
adapted = new io.nop.stream.flow.builder.functions.XplMapFunction<>(body);
```
core 装配（StreamJobBuilder map/filter/flatMap 分支）不读 `params.sideInputs`（grep 零命中）。
- **触发条件**: 带 `<sideInputs>` 的模型走 IR launch（broadcast=true 时两路径都不报错）。
- **后果**: ① 声明永不物化（Supplier 不调用）；② xpl 体引用 `sideInputs` 绑定时行为与路径 A 分叉；③ bean-form 目标、非 map/filter/flatMap 目标等路径 A 的 typed reject 在路径 B 全部消失（normalize 只拦 broadcast=false）。
- **建议**: launcher 侧复用 materializeSideInputs（编译面在 compiledModel 上已有），把 sideInputScopes 传入 Xpl*Function 构造；normalize 补齐目标类型/bean-form 拒绝或由 assembly fail-closed。
- **信心**: 高。
- **误报排除**: 确认 `ctx.functionById` 预解析优先级（StreamJobBuilder.resolve:588-597）不会从其他渠道补 scope；launcher 绑定的就是裸包装。
- **复核状态**: 未复核

### [FDP-4] 窗口声明面（triggerId/evictorId/earlyResultsPeriod/lateData/emit 分层）仅路径 A 消费，IR 路径固定 EventTimeTrigger
- **严重程度**: P1
- **路径 A**: `nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/builder/AdvancedTransforms.java:211-339` — 消费 merged allowedLateness、`windowed.sideOutputLateData(...)`（lateData tag，219-236）、`accumulationMode(mode)`（246）、WI37 两层 emit/trigger slot 互斥校验（247-290）、resolveTrigger（node 覆盖 strategy）。
- **路径 B**: `StreamModelNormalizer.java:760-784` 把 triggerId/evictorId/earlyResultsPeriod/lateData 写进 WindowSpec.config；但消费侧 `StreamJobBuilder.java:449-461`
```java
io.nop.stream.core.operators.WindowSpec.builder(assigner, keySelector, String.class)
    .trigger(io.nop.stream.core.windowing.triggers.EventTimeTrigger.create())
    ...
    .allowedLateness(spec.getAllowedLatenessMs() ...)
    .accumulationMode("UPDATE".equals(spec.getEmit()) ? ... : ...)
    .build();
```
trigger 固定 EventTimeTrigger；evictorId/earlyResultsPeriod/lateData/triggerId 无任何读取（grep 零命中），代码注释自认「triggerId override resolves via the bean surface later」。
- **触发条件**: `<windowingStrategies>` 声明 triggerId/evictorId/earlyResultsPeriod，或 `<window lateData="tag">`，走 IR launch。
- **后果**: 同一 XML 在路径 A 按声明触发/驱逐/早结果/迟数据路由，在路径 B 全部退化为默认 EventTimeTrigger+迟数据丢弃——触发语义漂移，且无 typed fail（不变量 4 违反）。
- **建议**: core 装配消费 WindowSpec.config 的这五个键，未支持的键在 normalize 或 assembly typed fail（design §3.2「窗口/触发器/驱逐器/早结果/迟数据 assembly 必须消费，暂不支持则 typed fail-fast」已明确要求）。
- **信心**: 高。
- **误报排除**: earlyResultsPeriod 在 normalizer 只进 config、无其他消费面；`emit` 两层（节点 vs strategy）在路径 A 是 typed reject 互斥，路径 B 只读 WindowSpec.emit 单值——已并入本条。
- **复核状态**: 未复核

### [FDP-5] join 声明校验漂移：IR 路径对非法/缺省 join 声明静默取默认语义
- **严重程度**: P1
- **路径 A**: `StreamModelDslBuilder.java:2202-2315`（validateJoinDeclarations 八项：joinType 必填 2219-2224、key 非空+arity 相等 2226-2243、window join 仅 INNER/LEFT 2271-2278、timeout 与 left/rightTimeout 互斥 2284-2295、timeout 必须有 window 2305-2312、时长格式解析）。
- **路径 B**: `StreamModelNormalizer.java:807-832`（inlineJoin 无任何校验，`params.put("joinType", join.attrText("joinType"))` 可为 null）+ `nop-stream-flow/assembly/FlowKindResolvers.java:257-274`
```java
String joinType = String.valueOf(node.getParams().getOrDefault("joinType", "INNER"));
...
type = io.nop.stream.core.model.JoinType.valueOf(joinType);   // FULL/RIGHT 也接受
...
long timeout = node.getParams().get("timeout") instanceof Number t ? t.longValue() : 0L;
```
以及 join rewrite 缺 keyExprs 时静默默认（`FlowKindResolvers.java:201-204`）：
```java
tap.getParams().put("keyExprs", keyExprs != null ? String.valueOf(keyExprs) : "event");
```
- **触发条件/后果**: 同一 joinSpec XML：① 缺 joinType — A 拒绝，B 静默 INNER；② FULL/RIGHT window join — A 拒绝（WI13 评估项），B 直接构造 EquiJoinOperator；③ 声明 timeout 但无 windowStrategyRef — A 拒绝，B 把 timeout 传给无窗 join；④ leftKeyExprs/rightKeyExprs 缺失或 arity 不等 — A 拒绝，B 每侧静默按 `event` 整记录当 key（等值 join 语义完全改变）。违反 design §3.2「未知/无法满足的声明 typed fail」精神与 P1-XDSL-5「声明消费或拒绝」惯例。
- **建议**: normalize/inlineJoin 复刻 validateJoinDeclarations 的判定（声明树在手上，校验成本低）；rewriteJoin 的 `: "event"` 默认改 typed reject。
- **信心**: 高。
- **误报排除**: EquiJoinOperator 本身对 FULL/RIGHT 无窗口场景是合法能力——但 window join（window!=null）下路径 A 判 FULL/RIGHT 为未完成语义，两路径对该声明可观察行为不同即成立。
- **复核状态**: 未复核

### [FDP-6] 边 flow-control 四属性：路径 A typed reject，IR 路径静默接受且永不消费
- **严重程度**: P1
- **路径 A**: `StreamModelDslBuilder.java:2173-2189`（WI14 adjudicated keep-reject，所有边声明 flowControlPolicy/queueCapacity/receiveWindow/packetSize 即 `ERR_STREAM_EDGE_ATTR_UNSUPPORTED`）。
- **路径 B**: `StreamModelNormalizer.java:488-493` 对普通边原样复制进 GraphStream：
```java
s.setFlowControlPolicy(e.attrText("flowControlPolicy"));
s.setQueueCapacity(attrIntOrNull(e, "queueCapacity"));
s.setReceiveWindow(attrIntOrNull(e, "receiveWindow"));
s.setPacketSize(attrIntOrNull(e, "packetSize"));
```
仅 keyBy→consumer 边上这些属性被 typed reject（N:404-414）；`IrJobGraphCompiler`/`StreamJobBuilder` 对 GraphStream 的这四个字段零消费（grep 零命中）。
- **触发条件**: 普通边声明任一 flow-control 属性走 IR launch。
- **后果**: 路径 A 用户看到 typed reject（WI14 已裁定无执行载体），路径 B 用户拿到「声明被写进 canonical IR 但引擎无视」的假象——同一声明的合法性判定相反；且这些字段进 GraphIRFingerprint hashFace 之外的与否未验证，canonical 化了死数据。
- **建议**: normalize 对普通边同样 typed reject（与 WI14 裁定对齐），或在 IR 编译期 fail-closed。
- **信心**: 高。
- **误报排除**: 确认 WI14 在路径 A 是 keep-reject（注释明确「declarative wiring is deferred to an engine-level successor」），因此路径 B 的接受不是「先行实现」，因为没有任何执行载体读它们。
- **复核状态**: 未复核

### [FDP-7] sqlTransform 入边契约校验漂移：IR 展开器不校验 partition/outputTag/outDegree
- **严重程度**: P2
- **路径 A**: `StreamModelDslBuilder.java:791-802`
```java
if (inEdge.getPartition() != null && inEdge.getPartition() != PartitionPolicy.FORWARD) {
    throw invalidSqlTransform(v, "input edge must be partition=FORWARD ...");
}
if (inEdge.getOutputTag() != null) { throw invalidSqlTransform(v, "input edge must not declare outputTag ..."); }
if (outDegree == 0) { throw invalidSqlTransform(v, "has no outgoing edge ..."); }
```
- **路径 B**: `nop-stream-flow/assembly/SqlIrExpander.java:126-140` 只查 in-degree：
```java
if (inCount != 1 || inEdge == null) {
    throw invalid(v, "must have exactly one upstream edge, found " + inCount);
}
String upstream = inEdge.attrText("from");
```
splice（188-203）直接丢弃原入边（其 HASH/outputTag 声明随之消失），outDegree==0 不检查。
- **触发条件**: `<sqlTransform>` 上游边声明 HASH/outputTag，或 sqlTransform 无下游，走 IR launch。
- **后果**: HASH keyBy 效果静默丢失（正是路径 A 错误信息里点名的危害「a deleted edge's HASH keyBy effect would be silently dropped」）；无下游时产物不可达但无报错。附带 P3：`SqlIrExpander.latenessOf`（261 行）裸 `Long.parseLong`，非法 lateness 抛无锚点 NumberFormatException（normalizer 已有 typed parse 惯例，DA-F5a）。
- **建议**: SqlIrExpander 补齐三项校验；lateness 解析走 typed helper。
- **信心**: 高。
- **误报排除**: two 路径的 splice/strip/rename 主体复用同一 `prepareSqlFragmentNode`（SqlIrExpander.java:145），无漂移；差异仅在入边前置校验。
- **复核状态**: 未复核

### [FDP-8] HASH 边指向 union/join：路径 A typed reject，IR 路径静默接受
- **严重程度**: P2
- **路径 A**: `StreamModelDslBuilder.java:2127-2144`
```java
if (byId.get(e.getTo()) instanceof StreamUnionModel) {
    throw new StreamException(ERR_STREAM_EDGE_HASH_REDUNDANT) ...
}
if (byId.get(e.getTo()) instanceof StreamJoinModel) { ... }
```
- **路径 B**: `StreamModelNormalizer.java:846-857`（attachBindings）对 HASH 入边无条件生成 keying：
```java
if ("HASH".equals(s.getPartitioning().getType())
        && s.getPartitioning().getKeyExpr() != null) {
    KeyingSpec k = new KeyingSpec();
    k.setKeyExpr(s.getPartitioning().getKeyExpr());
    n.setKeying(k);
```
union 节点得到无意义 keying；join 节点随后被 rewriteJoin 覆写为 joinSideKey HASH（FlowKindResolvers:220-223），声明的 keyExpr 静默被替换。
- **触发条件/后果**: 模型含 `partition="HASH" keyExpr=...` 边 into `<union>`/`<join>`：路径 A 构建失败，路径 B 编译通过且语义与声明不同（union 不携带 keyBy；join key 以 joinSpec 为准）。路径 B 用户拿不到路径 A 的防误用保护。
- **建议**: normalize/编译期对 HASH-into-{union,join} typed reject（与路径 A 同码 ERR_STREAM_EDGE_HASH_REDUNDANT）。
- **信心**: 高。
- **误报排除**: join rewrite 覆写是 WI6 既定分解（声明差异），立案点是「上游误声明 HASH 不报错」，不是 rewrite 本身。
- **复核状态**: 未复核

### [FDP-9] checkpointParticipants：路径 A 深校验（bean instanceof / xpl 拒绝），IR 路径仅打 flag 无任何校验
- **严重程度**: P2
- **路径 A**: `StreamModelDslBuilder.java:527-575` — id 存在性、participant-capable 类型、xpl-form 拒绝、bean 必须 `instanceof CheckpointParticipant`（563-573）。
- **路径 B**: `StreamModelNormalizer.java:319-322`
```java
XNode participants = ctx.root.childByTag("checkpointParticipants");
if (participants != null)
    for (XNode p : participants.getChildren())
        ctx.participants.add(p.attrText("value"));
```
participant flag 只进 `GraphNode.participant`/`GraphSinkSpec.participant`（进指纹，GraphIRFingerprint:116/174）；runtime 对 participant 的实际识别是 `instanceof` 探测（nop-stream-runtime/RunningTask.java:319-325），不消费 IR flag。
- **触发条件/后果**: 拼错的 participant id、xpl-form 目标、未实现接口的 bean 在路径 B 全部静默通过——声明是惰性的（指纹语义与实际能力脱钩）；路径 A 同模型构建失败。恢复判定读 participant flag（指纹面）而运行时按 instanceof——错误声明可能造成跨路径指纹不一致。
- **建议**: launch 期（有 compiledModel/bean resolver 时）复用 validateCheckpointParticipants；normalize 期至少做 id 存在性检查。
- **信心**: 高（结构清晰）；中高（flag 的下游消费面只核到指纹与 GraphIRContracts 注释，未穷尽 runtime）。
- **误报排除**: 已确认 runtime 按接口探测（RunningTask:319），因此运行行为本身不会因假 flag 损坏——危害限于校验面与指纹一致性，定 P2 而非 P1。
- **复核状态**: 未复核

### [FDP-10] 拓扑完整性/sideOutput 配对守卫仅路径 A：IR 路径将断连节点静默升格为 chain head、tag 无消费者不报错
- **严重程度**: P2
- **路径 A**: `StreamModelDslBuilder.java:1992-2044`（validateSinkReachability：非 sink 可达 transform 列表 typed reject）+ `1450-1723`（sideOutput tag 配对：无消费边/多消费边/目标类型均 reject）。
- **路径 B**: `nop-stream-core/assembly/IrJobGraphCompiler.java:224-241`
```java
java.util.function.Predicate<List<GraphStream>> isHeadInput =
        in -> in.size() != 1 || isNetworkPartitioning(in.get(0));
```
零入边节点满足 `in.size() != 1` → 直接成为 chain head，生成独立 vertex 执行；design §3.7 要求「无法处理的断连节点必须显式失败而非整图盲编译」。sideOutput 方向：normalize/编译均不校验 tag 是否有消费边（路径 A 的「tap would emit into the void」检查缺失）。
- **触发条件**: 拼错边 id 导致 map 节点零入边，或 sideOutput tag 无下游，走 IR launch。
- **后果**: 路径 A 快速失败；路径 B 静默多跑一个无输入算子 / tag 数据无消费者——同一模型一条路径失败另一条「成功」。
- **建议**: IrJobGraphCompiler compile 期做 sink 可达性检查；normalize 对无消费 tag typed reject。
- **信心**: 高。
- **误报排除**: sink input 悬空已有 fail-closed（IrJobGraphCompiler:113-129），但仅覆盖 sink 入边，不覆盖算子断连。
- **复核状态**: 未复核

### [FDP-11] keyed 阶段并行度守卫仅路径 A：IR 路径允许 HASH 入边后任意并行度
- **严重程度**: P2
- **路径 A**: `StreamModelDslBuilder.java:2846-2865`（applyDeclaredParallelism：KeyedStream 上并行度与上游路由并行度不一致即 `ERR_STREAM_EDGE_PARTITION_UNSUPPORTED`，R5 FLOW-5 防 subtask-0 集中/状态-流量分裂）。
- **路径 B**: 节点并行度独立生效（IrJobGraphCompiler:199-213 `nodeParallelism`；HASH 入边即断链 272-274），无守卫；design 形态下 HASH 边本就是分区边界，宽窄皆合法（R6 plan 2322 注释亦承认旧 reject 与设计矛盾）。
- **触发条件/后果**: 同一 `<keyBy>` + 下游 `parallelism="4"` 模型：路径 A 按声明可能 typed reject，路径 B 正常编译运行。用户可见判定不一致；但方向上路径 B 更符合 design（分区边界允许 rescale）——立案为「DSL 面遗留守卫与 IR 面/设计不一致」，建议以 IR 语义为准收敛路径 A 守卫或显式声明两路径差异。
- **信心**: 中高（守卫触发条件依赖 KeyedStream 形态组合，未逐分支复演）。
- **误报排除**: HASH 边 target parallelism 在路径 A 已由 applyEdgePartition:2822-2834 消费（不再 reject），本条只覆盖 keyed-stage 后续声明的守卫。
- **复核状态**: 未复核

### [FDP-12] requirements 声明面：同一条 requirements 声明在两条路径接受集合不同
- **严重程度**: P2（方向性差异已由 design §3.2 部分声明，DSL 面滞后）
- **路径 A**: `StreamModelDslBuilder.java:472-505` — 只接受 `TWO_PHASE_COMMIT_SINK`（对照 resolved sinks）与 `DISTRIBUTED_EXECUTION`，其余 typed reject。
- **路径 B**: `StreamModelNormalizer.java:126` `GraphIRContracts.validateRequirements(ir.getRequirements())` 按 design §3.2 全 20 枚举校验（`STATEFUL_PROCESSING`、`KEYED_STATE_PROCESSING`…）。
- **触发条件/后果**: `<requirements><requirement value="KEYED_STATE_PROCESSING"/>`：conf-validate（走路径 A build()）报错，IR launch 通过——提交前校验面与执行面判定相反，用户会被校验器挡住一条合法（按 IR 契约）的声明。
- **建议**: 路径 A 的 validateDeclaredRequirements 放宽到全枚举 + build 期可静态判定项（或明确文档两路径枚举子集差异）。
- **信心**: 高。
- **误报排除**: design §3.2 明确全枚举为 IR 契约（声明差异）；立案点是路径 A 面未跟上，而非路径 B 越权。
- **复核状态**: 未复核

### [FDP-13] `<source>/<sink>` 内 `<params>`：路径 A typed reject「无消费者」，路径 B 实际消费（交给 connector 工厂）
- **严重程度**: P2
- **路径 A**: `StreamModelDslBuilder.java:2530-2553 / 2676-2699`
```java
if (t.hasParams()) {
    throw new StreamException(ERR_STREAM_NOT_IMPLEMENTED)...
        .param(ARG_DETAIL, "<params> on <source> has no execution consumer; " ...);
}
```
- **路径 B**: `StreamModelNormalizer.java:610-612 / 655-657` 复制 `childParams` 进 spec params；`StreamJobBuilder.java:308-343 / 369-378` 将 `spec.getParams()` 传入 `StreamConnectorConfig` 给 connector 工厂——真实消费。
- **触发条件/后果**: 带 `<params>` 的 connector 模型：conf-validate（路径 A build）必报 NOT_IMPLEMENTED，IR 执行面却能正常装配——提交前校验器系统性误杀 IR 路径可运行的模型；两路径对同一声明的「有无语义」判定相反。
- **建议**: 路径 A 的 fail-fast 收窄为「bean/xpl 形态下 params 无消费者」（params 只在 connector 形态有消费面），或校验器双跑两条构建路径。
- **信心**: 高。
- **误报排除**: 路径 A 的 connector 形态 source/sink（connector attr）在 DslBuilder 中如何装配未逐行核（AdvancedTransforms 之外可能有 connector build 分支）——若路径 A connector 形态也消费 params 则本条仅剩「bean 形态 vs IR 通用面」差异，降 P3；已按现状保守立案 P2。
- **复核状态**: 未复核

### [FDP-14] env 级 parallelism/watermarkInterval/checkpoint 声明在 IrStreamLauncher 面未被任何一方消费
- **严重程度**: P2（scope 边界已由 normalizer 声明，但 launcher 未补偿，构成路径入口面漂移）
- **路径 A**: `StreamModelDslBuilder.java:258-268`
```java
if (model.getParallelism() > 0) { env.setParallelism(model.getParallelism()); }
if (model.getWatermarkInterval() >= 0) { env.setWatermarkInterval(model.getWatermarkInterval()); }
applyCheckpointConfig(env);
```
- **路径 B**: `StreamModelNormalizer.java:55-57` 声明「checkpoint/env 配置…由 DSL 模型继续承载」不入 IR；`IrStreamLauncher.launch/compile`（185-197）从不读 `compiledModel.getParallelism()/getWatermarkInterval()/getCheckpoint()`，也不对 env 做等效设置。
- **触发条件**: 同一模型（根 `parallelism="8" watermarkInterval="0"`）分别经 `StreamModelDslBuilder.build()+execute()` 与 `IrStreamLauncher.launch()` 执行。
- **后果**: IR 面作业以默认并行度/watermark 间隔运行——声明静默失效；一旦运行时切到 IR 主路径，所有依赖根级 env 声明的存量模型行为漂移。
- **建议**: IrStreamLauncher.launch 增加模型级 env 配置的显式消费（或 typed fail 提示该面未接线）。
- **信心**: 高。
- **误报排除**: normalizer 的 scope 注释声明了「IR 不含 env 配置」，但 design §3.1 要求三入口平等且 runtime 只消费 IR 派生结果——launcher 作为 DSL 入口必须由自己或调用方承载；现状是谁都不承载。
- **复核状态**: 未复核

### [FDP-15] cep pattern id 唯一性与多 pattern 输出绑定校验：路径 B 有、路径 A 依赖间接覆盖
- **严重程度**: P3
- **路径 B**: `StreamModelNormalizer.java:115-123` — patterns[] id 全局唯一 typed fail（防 AssemblyContext.patternXml last-write-wins 静默绑错）。
- **路径 A**: `AdvancedTransforms`（cep 段，727-1236 附近）按 patternRef 逐个解析，无等价的「pattern name 全局唯一」前置检查；重名 pattern 的绑定结果取决于解析顺序。
- **触发条件/后果**: `<patterns>` 中重名 pattern 声明 + 两个 cep 节点引用同名：路径 B 拒绝，路径 A 可能静默 last-write-wins。方向与 FDP-9/10 相反（这条是路径 A 缺守卫），一并归入「守卫面漂移」。
- **建议**: 路径 A build 期补 pattern name 唯一性检查。
- **信心**: 中（路径 A cep 段较大，未逐行穷尽；以 grep 未命中唯一性检查为据）。
- **误报排除**: patternRef/子 pattern 互斥两路径均有 ✅。
- **复核状态**: 未复核

---

## 「已声明的路径差异」（不立案）

| 差异 | 声明位置 |
|---|---|
| keyBy 不再是节点、摊平为边 partitioning；`as/input` 命名流、扇出派生 id 规则 | design §3.2 归一化规则表；两路径实现一致 ✅ |
| checkpoint/env/coders/requirements 配置不入 IR | StreamModelNormalizer.java:55-57（但见 FDP-14 入口面缺口） |
| requirements 全枚举是 IR 契约、DSL 面子集 | design §3.2 requirements[] 定义（DSL 面滞后见 FDP-12） |
| join node → per-edge tap 分解、`id-tap-left/right` 派生 id | FlowKindResolvers.java:42-46、162-241（WI6 声明） |
| cep 多 pattern 展开为 per-pattern 节点 | WI8 声明；两路径均有对应实现 ✅ |
| `custom` 的 `<source>` 体不入 IR（无死数据） | StreamModelNormalizer.java:521-524（R5-AR-02） |
| split-source 路径不应用 tableId 静态盖章 | design §3.2 sources[] 条目 |
| Java API uid 派生 vs DSL 必填 id | design §3.4 |

## 总结

- 双路径在**算子主干语义**（map/filter/flatMap/reduce/process/custom/timestamps/命名绑定/一致性能力校验/HASH/BROADCAST 分区）上比对过且一致；xdef 声明消费纪律（P1-XDSL-5）在两侧都有落实。
- 漂移集中在**声明式配置面的消费闭环**：tableId（FDP-1）、rateLimit（FDP-2）、sideInputs（FDP-3）、窗口五面（FDP-4）在 IR 路径声明进 IR 后死亡或行为分叉——均为 design 不变量 4（声明字段消费或显式失败）的违反；join/flow-control/守卫面（FDP-5/6/8/9/10）则是「路径 A 拒、路径 B 收」的合法性判定相反。
- 当前生产流量全部走路径 A，故 P1 项暂不构成线上事故；但 `StreamConfValidator`/conf-validate 只跑路径 A（StreamConfValidator.java:123），意味着「校验通过 ≠ IR 面可等价执行」，路径切换（graph-ir roadmap 摘除旧路径）时 P1 项将批量引爆。建议在 WI9+ 收敛窗口内按 FDP-1→4→6→5 顺序闭环。
