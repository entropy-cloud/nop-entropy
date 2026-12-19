# nop-stream-core-part1 审查结果

## 范围与覆盖
- 读取的 patch 文件：`parts/nop-stream_nop-stream-core.part1.patch`（4397 行，分 4 块完整读完，覆盖 25 个文件：assembly/*、CheckpointConfig、PerKeyOrderedBuffer、2PC/Source 函数契约、StreamDeserializationFilter、CachingTableLookup、DataStream*、ApiIrGraph、StreamExecutionEnvironment、CheckpointBarrierTracker、GraphExecutionPlan、ICheckpointExecutorFactory、InputChannel）
- 未覆盖/跳过：无

## Findings

### [Major] F-nop-stream-core-part1-01 IR 装配路径未执行 SubtaskShardedSourceFunction.forSubtaskIndex，并行 source 共享同一函数实例
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/assembly/StreamJobBuilder.java:322`、`:376`（另 `:329`、`:382`）
- 证据：
  ```
  // StreamJobBuilder.sourceProvider（bean/预解析分支与 connector 分支相同）
  return fnCtx -> new io.nop.stream.core.operators.StreamSourceOperator<>(limitedFn,
          declaredTableId);
  ...
  return fnCtx -> new io.nop.stream.core.operators.StreamSourceOperator<>(fn, declaredTableId);
  ```
  对比 `operators/StreamSourceOperator.java:247-249`（operator 自带 provider 的做法）：
  ```
  if (fn instanceof SubtaskShardedSourceFunction) {
      return ctx -> new StreamSourceOperator<>(sharded.forSubtaskIndex(ctx.getSubtaskIndex()), declaredTableId);
  ```
- 问题：`OperatorProvider` javadoc 与 `SubtaskShardedSourceFunction` 契约都要求「per-subtask 实例在 setup 内通过 forSubtaskIndex 产生」，但 IR 装配（现在是 raw DataStream API 的唯一执行路径，见 `StreamExecutionEnvironment.execute`）直接 new operator 并复用模板函数。Kafka/Debezium source（均实现 `SubtaskShardedSourceFunction`，按 `validateParallelism` 记录的并行度做 shard 路由）在 parallelism>1 时每个 subtask 都会消费全部分区 → 数据重复。同时 `GraphExecutionPlan.validateDeclaredShardability` 对 provider-held vertex 明确不再探测（`!vertex.hasChainProvider()` 才 probe），没有第二道闸。
- 待确认：是否有 Kafka 并行 IR 路径 E2E 覆盖（`TestKafkaConnectorExactlyOnceE2E` 使用的并行度未核对）。
- 建议：两处 `StreamSourceOperator` 构造改为委托 `new StreamSourceOperator<>(limitedFn, declaredTableId).provider()`，或在 `sourceProvider` 内加 `instanceof SubtaskShardedSourceFunction` 分支；补一个 KafkaSourceFunction parallelism=2 的 IR 路径去重测试。

### [Minor] F-nop-stream-core-part1-02 同一目标节点多条 HASH 入边时 key selector 相互覆盖
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/assembly/IrJobGraphCompiler.java:160`、`:428-429`
- 证据：
  ```
  nodeSelectors.put(stream.getToOperator(), (KeySelector<?, ?>) sel);   // 按 target 节点键入
  ...
  KeySelector<?, ?> selector = nodeSelectors.get(st.getToOperator());    // 每条 HASH 边都取同一个
  ```
- 问题：selector 以目标**节点**为键而非以**流**为键；若一个多输入节点有两条 keyExpr 不同的 HASH 入边（非 join 分解形态，未显式 registerEdgePartitioner），后一条流会覆盖前一条，两条边都按后者的 selector 路由，且不报错。
- 建议：`nodeSelectors` 改为 `Map<streamId, KeySelector>`；边发射按 `st.getId()` 取；目标节点存在多个不同 selector 且未注册显式 partitioner 时 typed-fail。

### [Minor] F-nop-stream-core-part1-03 map/filter/flatMap/reduce 共享 RichFunction 实例，与 process 分支的 fail-closed 不一致
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/assembly/StreamJobBuilder.java:188-199`
- 证据：
  ```
  MapFunction<Object, Object> mapper = (MapFunction<Object, Object>) resolve(fnRef(params), node, MapFunction.class);
  return freefn -> new io.nop.stream.core.operators.StreamMap<>(mapper);
  ```
  对比 process 分支（`:226-234`）对 `RichFunction && !declaresSharedSemantics` 抛 `StreamException`。
- 问题：RichMapFunction/RichFlatMapFunction（使用 RuntimeContext/keyed state）在 IR 路径被所有并行 subtask 共享，RuntimeContext 坍缩为最后一个 subtask 的；process 节点会 fail-closed，map 等却静默通过。与 legacy `StreamMap.provider()`（`operators/StreamMap.java:43-45`，同样共享）行为一致，所以不是回归，但与 `PerSubtaskFactory` 新契约不齐。
- 建议：在 map/filter/flatMap/reduce 分支复用 process 分支的 RichFunction 检查，或优先调用 `PerSubtaskFactory.forSubtask`。

### [Minor] F-nop-stream-core-part1-04 KeyedStreamImpl.FieldAggregationReducer 反射元数据惰性缓存无同步发布
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/datastream/KeyedStreamImpl.java:320-321`、`:393-394`
- 证据：
  ```
  private transient Constructor<?> noArgCtor;
  private transient Field[] instanceFields;
  ...
  this.noArgCtor = ctor;
  this.instanceFields = fields.toArray(new Field[0]);   // 先写 noArgCtor 后写 instanceFields
  ```
- 问题：`copyBean` 以 `noArgCtor != null` 作为「已初始化」判据，但 `instanceFields` 在其后写入且字段非 volatile。reducer 按当前装配方式在 subtask 间共享时（见 F-03），另一线程可能看到 `noArgCtor` 非 null 而 `instanceFields` 为 null → NPE；另外只按首个遇到的类缓存（注释已承认单类型假设）。单线程使用时无问题。
- 建议：合并为单个不可变 holder 字段（一次性赋值），或 `synchronized` 初始化；同时比较 `clazz` 与缓存类不一致时 typed-fail。

### [Minor] F-nop-stream-core-part1-05 window 装配：未类型化的解析异常、config 为 null 的 NPE、SESSION 与 SESSION-EVENT-TIME 的 gap 取值不一致
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/assembly/StreamJobBuilder.java:716-724`、`:732`、`:755`、`:671-676`
- 证据：
  ```
  return Long.parseLong(s.substring(0, s.length() - 1).trim()) * 1000L;   // NumberFormatException 未包装
  Map<String, Object> cfg = spec.getConfig();                             // WindowSpec.setConfig(null) 后为 null
  long size = durationMillis(cfg.get("size"), cfg.get("duration"));       // NPE
  case "SESSION-EVENT-TIME": assigner = EventTimeSessionWindows.withGap(size);   // "SESSION" 用 gap
  ...
  final Object fn = ... resolve(String.valueOf(fnRef), Object.class);     // 装配期不校验类型
  (ReduceFunction) fn                                                     // setup 期裸 ClassCastException
  ```
- 建议：`durationMillis` 捕获 `NumberFormatException` 转 `StreamException(ERR_STREAM_INVALID_ARG)`；`cfg == null` 视作空 map；统一 SESSION 系 gap 来源（或在 normalize 层固定）；窗口函数按 `function` 值以期望类型 resolve，装配期 typed-fail。

### [Minor] F-nop-stream-core-part1-06 错误处理约定：装配层使用 IllegalArgumentException / IllegalStateException，静态导入位置不符
- 位置：`assembly/AssemblyContext.java:128`、`assembly/IrJobGraphCompiler.java:56,60,111`、`assembly/StreamJobBuilder.java:58,65,71`、`common/state/backend/ContainerValueCodec.java:98`
- 证据：
  ```
  throw new IllegalArgumentException("IrJobGraphCompiler: ir is null");
  throw new IllegalStateException("MapState container value uses the reserved snapshot wrapper key '" + ...);
  ```
- 问题：同文件其余路径全部使用模块级 `StreamException + ErrorCode`；null 参数与保留键冲突改用 JDK 异常，调用方按 ErrorCode 分派时拿不到 `ERR_STREAM_NULL_ARG`/`ERR_STREAM_INVALID_ARG`。非裸 RuntimeException，消息为英文，故记 Minor。另 `IrJobGraphCompiler.java:15-17`、`StreamJobBuilder.java:21-23` 静态导入夹在 `io.nop.*` 组中间（约定静态导入放最后）。
- 建议：统一改 `StreamException(ERR_STREAM_NULL_ARG/ERR_STREAM_INVALID_ARG).param(...)`；调整导入顺序。

### [Nit] F-nop-stream-core-part1-07 execute() 根因拼接的边角
- 位置：`environment/StreamExecutionEnvironment.java:518-523`、`:592`
- 证据：
  ```
  while (cause.getCause() != null) { cause = cause.getCause(); }
  ... .param(ARG_DETAIL, e + " | root cause: " + cause);
  ... + " exceeds keyBy maxParallelism " + graphMaxParallelism + "");
  ```
- 问题：`e` 无 cause 时消息重复输出同一异常两遍；互为 cause 的链会死循环（极端）；`+ ""` 为删标记后的残留。
- 建议：`cause == e` 时只输出一次；清理 `+ ""`。

### [Nit] F-nop-stream-core-part1-08 CheckpointBarrierTracker.resolveEpochForAttach 内 bestEpochId 为 O(n) 嵌套
- 位置：`execution/CheckpointBarrierTracker.java:490-497`
- 建议：在循环中直接记录 `bestId`，去掉内层扫描（in-flight 很小，仅可读性）。

## 已核对无问题项
- 公共 API 重命名/删除（`copyForSubtask→forSubtaskIndex/forTaskLocation`、`MemoryStateBackend.getShardCount`、`ICheckpointExecutorFactory.executeWithCheckpoint(StreamModel,…)` default 方法、`WatermarkEstimator` 删除）：全仓 grep 无残留调用方；唯一实现 `CheckpointExecutorFactoryImpl` 已切到 `(JobGraph, String, CheckpointConfig)`；剩余 `getShardCount()` 属于 MemoryKeyedStateBackend/RocksDB 自己的方法。
- `CheckpointConfig.pipelineId` 默认值 `"1"→"pipeline-0"`：注释说明旧值通不过 `LocalFileCheckpointStorage.validateId`，不存在以 "1" 落盘的旧数据。
- `TwoPhaseCommitSinkFunction.restoredEpochFence`：volatile + `Math.max` 单调，`finishCommit` 对 fenced epoch 直接返回；恢复后 checkpoint id 由 manifest 推进（`TestE2EManifestRestoreIdAdvance` 存在），不会把新 epoch 误 fence。
- `PerKeyOrderedBuffer`：TreeMap 均以 `TsSeqComparator` 构造，去掉冗余排序/用迭代器 remove/headMap clear 语义等价且返回的 dropped key 仍是同一数组引用（调用方用于删 keyed state）。
- `StreamDeserializationFilter`：由 `java.`/`[` 放宽前缀收紧为具体包、数组按组件类型裁定、拒绝 `java.lang.reflect.`、新增 depth/refs/bytes/array 长度上限——安全加固正确；`arrayComponentName` 边界处理正确。
- `MemoryStateSerDe` VoidNamespace 线格式改为 `"VoidNamespace"`，与 `deserializeNamespace` 已有分支一致。
- `CachingTableLookup` 调度任务 catch RuntimeException 后记录并继续（防止 ScheduledFuture 被静默取消），有日志有计数，非吞异常。
- 并发：`CheckpointBarrierTracker` 新方法均 `synchronized`；`ApiIrGraph`/`AssemblyContext` 为图构建期单线程对象，HashMap 使用合理。
- 无 `_` 前缀生成文件被手改；无 Spring 专有模式或 `@Inject private`。
- 测试：区间内 `nop-stream-core/src/test` 58 个文件变更，含 IrJobGraph/Assembly/SubtaskIsolation 相关测试。
- `IrJobGraphCompiler` 链分组的 `while(grew)` 循环在环图/并行度不匹配下可终止（nodeToVertex 单调增长）。

## 统计
- Blocker: 0, Major: 1, Minor: 5, Nit: 2
