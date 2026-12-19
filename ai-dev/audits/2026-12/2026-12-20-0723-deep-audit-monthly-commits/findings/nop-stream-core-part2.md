# nop-stream-core-part2 审查结果

## 范围与覆盖
- 读取的 patch 文件：`parts/nop-stream_nop-stream-core.part2.patch`（5436 行，分 4 块完整读完）
- 涉及文件（HEAD）：InputGate、RestoreDeferrableInputChannel(新)、ResultPartition、StreamTaskInvokable、StreamElementCodec、StreamGraphGenerator(删)、JobGraph、JobGraphGenerator(删)、JobVertex、OperatorChain、GraphIRContracts(新)、StreamModel、model/graph/*（15 个新文件）、AbstractStreamOperator、ProcessOperator、Shareable、SimpleStreamOperatorFactory、SourceHeadOperator(新)、SourceReaderOperator
- 未覆盖/跳过：无（被删除的 StreamGraphGenerator/JobGraphGenerator 全文为纯删除，按删除处理）

## Findings

### [Minor] F-nop-stream-core-part2-01 `JobGraph`/`JobVertex` 的 IR 指纹与 chainProvider 为 `transient`，跨 JVM 序列化后恢复门静默跳过（待确认）
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/jobgraph/JobGraph.java:93`、`:125`；`jobgraph/JobVertex.java:100`
- 证据：
  ```
  private transient io.nop.stream.core.model.graph.GraphIRFingerprint graphIRFingerprint;
  private transient io.nop.stream.core.model.graph.GraphIR graphIR;
  private final transient io.nop.stream.core.assembly.OperatorChainProvider chainProvider;
  ```
- 问题：`JobGraph implements Serializable`。全仓只有 `IrJobGraphCompiler:459` 调用 `setGraphIRFingerprint`，反序列化后无人重算；消费侧 `JobCoordinatorMain:171`、`GraphModelCheckpointExecutor:231`、`OpsJobManager:175` 均为 `!= null` 判空后才 `setGraphIRFingerprint`，即指纹丢失时 IR 恢复兼容门 **fail-open**（无提示跳过）。同理 provider-held 顶点跨 JVM 后 `hasChainProvider()==false` 且 `operatorChains` 为空。注释称「跨 JVM 部署按 JobVertex/边声明重建即可」，但未见重建代码。
- 待确认：JobGraph/DeploymentArtifacts 是否经 Java 序列化跨进程传递（本次未追到传输代码）。确认方法：在 JobCoordinatorMain 入口对 `getGraphIRFingerprint()==null && graphIR 路径` 打断点/加日志跑一次 remote 部署。
- 建议：若存在跨 JVM 传递，在协调器侧由 `graphIR` 重算指纹并在「IR 路径但指纹为 null」时 typed fail，而非静默跳过。

### [Minor] F-nop-stream-core-part2-02 `SimpleStreamOperatorFactory.createStreamOperator` 用匿名 `SubtaskCtx` 装配 per-subtask 实例
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/SimpleStreamOperatorFactory.java:57-58`
- 证据：
  ```
  return (StreamOperator<OUT>) operator.provider()
          .setup(io.nop.stream.core.assembly.SubtaskCtx.anonymous());
  ```
- 问题：`PerSubtaskFactory` 契约（见 ProcessOperator.provider）要求把部署身份（jobId/vertexId/subtaskIndex）带入 per-subtask 函数，2PC sink 的 ledger 键依赖它。经此公共 SPI 创建的实例一律拿到匿名上下文，多个 subtask 可能派生出相同提交键——与刚移除的「共享模板实例」缺陷同类（静默共享状态）。原实现返回序列化深拷贝，同样不带身份，属延续而非回退，故记 Minor。
- 建议：在 javadoc 明确该 SPI 不提供 subtask 身份、仅用于单实例场景；或为工厂增加带 `SubtaskCtx` 的重载并在 `anonymous()` 时对实现 `PerSubtaskFactory` 的函数 typed fail。

### [Minor] F-nop-stream-core-part2-03 kind 族匹配使用默认 Locale 的 `toLowerCase()`
- 位置：`model/graph/GraphIRFingerprint.java:390-395`；`model/graph/GraphIRRuntimeFace.java:172`
- 证据：
  ```
  && (kind.toLowerCase().contains("window") || ... || kind.toLowerCase().contains("join")
  String k = kind.toLowerCase();
  ```
- 问题：默认 Locale 下（如 tr）大写 `JOIN` → `joın`，不匹配 `join`：join 节点既不派生 `join-state`，指纹白名单也按非 join 族判定。状态声明漏派生 + 指纹面漂移。
- 建议：`toLowerCase(Locale.ROOT)`，并把两处重复的族判定收敛为一个共享谓词（两处列表已不一致：fingerprint 版多 `aggregate`，stateFamily 版一致；注释自认 watch-only）。

### [Minor] F-nop-stream-core-part2-04 `GraphIRContracts.validateStateDecls` 对 source/sink 与 operator 的 id 冲突静默放行
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/model/GraphIRContracts.java:156,161`
- 证据：
  ```
  nodeIds.putIfAbsent(src.getId(), "source");
  nodeIds.putIfAbsent(sink.getId(), "sink");
  ```
- 问题：operator id 重复会 typed fail，但 source/sink id 与 operator id（或 source 与 sink 互相）重复时被 `putIfAbsent` 吞掉。状态 owner 引用无法区分指向哪个节点，与「节点 id 唯一」契约不符。
- 建议：对 sources/sinks 同样用 `containsKey` 检查并 `invalidState(...)`。

### [Minor] F-nop-stream-core-part2-05 `GraphIRBuilder`/IR 数据类的 null 输入导致裸 NPE
- 位置：`model/graph/GraphIRBuilder.java:108-110,136-141`；`GraphNode.setParams/setStates` 允许 null，而 `GraphIRFingerprint.java:129` `n.getStates().isEmpty()` 与 `GraphIRRuntimeFace.derive` 直接解引用
- 证据：
  ```
  if (n.getId().equals(s.getToOperator()))        // id 为 null → NPE
  ir.setOperators(sorted(operators, GraphNode::getId)); // null key → NPE
  ```
- 问题：`operator(null, ...)`、`config==null`、`setStates(null)` 均抛无上下文的 `NullPointerException`，违反「typed fail」约定。
- 建议：`build()` 入口统一校验 id/config 非空并抛 `StreamException(ERR_STREAM_NULL_ARG).param(...)`；setter 对 null 集合归一为空集合。

### [Minor] F-nop-stream-core-part2-06 纯 IR 包以 `IllegalStateException` 表达 fail-closed
- 位置：`model/graph/GraphIRFingerprint.java:405,440,459`
- 证据：
  ```
  throw new IllegalStateException("unclassifiable param '" + e.getKey() + "' on stateful kind '"
  ```
- 问题：项目约定为 `NopException`+`ErrorCode` 或模块级异常类；注释以「纯度门禁」为由解释，但调用面是否把该 `IllegalStateException` 包装成 typed 异常未见（待确认：grep 调用方 `GraphIRFingerprint.of` 的 catch）。
- 建议：在非纯调用面确认存在包装；或为 IR 包增加不依赖 operators 的最小错误类型。

### [Minor] F-nop-stream-core-part2-07 `ProcessOperator` 导入分组违反约定
- 位置：`operators/ProcessOperator.java:8-11`
- 证据：
  ```
  import static io.nop.stream.core.exceptions.NopStreamErrors.ARG_OPERATION;
  import static ...ERR_STREAM_UNSUPPORTED;

  import io.nop.stream.core.exceptions.StreamException;
  ```
- 问题：静态导入插在 `io.nop.*` 普通导入中间，AGENTS.md 要求静态导入放最后、组间空行。
- 建议：把两条 static import 移到导入块末尾。

### [Nit] F-nop-stream-core-part2-08 悬空/重复的 Javadoc 块
- 位置：`execution/ResultPartition.java:514-519`；`jobgraph/JobGraph.java:60-67`；`jobgraph/JobVertex.java:63-70,129-135`
- 证据（ResultPartition）：
  ```
      * @return a list of the buffered elements (possibly empty); never null
      */
  /**
   * AR-1 fix (2026-12-01 audit): non-destructive snapshot ...
  ```
- 问题：新 javadoc 直接插在旧 javadoc 与方法之间，旧块成为悬空文档；JobGraph/JobVertex 同样把新字段插进了构造函数的 javadoc 与构造函数之间。
- 建议：把字段声明移到原 javadoc 之外。

### [Nit] F-nop-stream-core-part2-09 其余风格项
- `GraphIRFingerprint.diffSummary`（:272-277）对同一字符串 `JsonTool.parse` 两次；`structuralParams` 重复调用 `kind.toLowerCase()` 6 次。
- `ProcessOperator.java` 文件末尾缺换行（patch 标记 `\ No newline at end of file`）。
- 大量内联全限定名（`java.util.Map`、`io.nop.stream.core.assembly.OperatorChainProvider` 等）代替 import。
- 已删除的 `StreamGraphGenerator`/`JobGraphGenerator` 仍被 `Transformation.java:44-63`、`StreamNode.java:77`、`Source.java:28`、`EdgeAssembly.java:85`、`RegionDecomposer.java:47` 等的 javadoc 引用；`FileTwoPhaseCommitSink.java:74` 仍引用已删除的 `OperatorChain.deepCopy(subtaskIndex)`。

## 已核对无问题项
- **公共 API 破坏性变更**：删除 `OperatorChain.deepCopy*`、`StreamOperator.copyForSubtask*`、两个 Generator 属有意重构（提交 eebb6a805b、c70719dd07「旧编译链摘除」）；main 源码无残留调用，仅 javadoc 引用（见 Nit-9）。
- **InputGate 非阻塞轮询**：`readNonBlocking()` → `partition.read(0)` → `queue.poll(0)`，不忙等；整轮空转后 `parkNanos(10ms)`；中断处理保留。吞吐修复合理，有 `TestInputGateSkewThroughput`。
- **cut cursor 单槽位**：`pendingChannelCursors` 被 `emitCompletedAlignment` 多次写入，但 `StreamTaskInvokable:1318` 在 `read()` 返回后同轮消费，`pendingBarrierEmissions` 逐个发射时前一个已被取走；逻辑成立（略脆弱）。
- **AR-11 epoch 显式挂接**：`setChannelStateForEpoch/setChannelCursorsForEpoch` 存在且 synchronized，null/empty 守卫齐全。
- **AR-1 unaligned 捕获**：仅捕获非对齐通道、非破坏性快照，对齐通道不取；`lastAcceptedBarrierIds` 防止迟到 barrier 重开对齐。
- **AR-7 EOS 顺序**：MAX_WATERMARK 先于 `finish()`，`finish()` 改为头→尾；`close()` 顺序未动，一致。
- **REG-8 headless source**：`DiscardingOutput` 无状态单例，吸收 barrier 不影响 ACK（ACK 走 `snapshotCallback → barrierTracker.acknowledgeOperator`，不依赖输出）。
- **非 AbstractStreamOperator 的 source head**：两条路径均用 `StreamException(ERR_STREAM_INVALID_STATE).param` typed fail，消息英文。
- **StreamElementCodec**：校验移入 `ConcurrentHashMap.computeIfAbsent`，拒绝的名字不缓存，语义等价。
- **无 `@Inject private`、无 Spring 注解、无 `_` 前缀生成文件、无裸 `RuntimeException`**；静态集合无共享可变状态（`DiscardingOutput.INSTANCE` 无状态）。
- **SourceReaderOperator**：`progressMarker` 为 volatile，`parkNanos` 有界。
- **测试配套**：区间内 nop-stream-core/src/test 变更 58 文件，覆盖 InputGate 游标/unaligned/skew、GraphIR contracts/fingerprint/canonical/purity、SourceHead EOS。

## 统计
- Blocker: 0, Major: 0, Minor: 7, Nit: 2（其中 Nit-09 合并 4 个子项）
