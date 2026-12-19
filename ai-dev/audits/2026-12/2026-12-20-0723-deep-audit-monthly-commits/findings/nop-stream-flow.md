# nop-stream-flow 审查结果

## 范围与覆盖
- 读取的 patch 文件：
  - `parts/nop-stream_nop-stream-flow.part1.patch`（4247 行，分 4 段完整读完：FlowKindResolvers / IrStreamLauncher / SqlIrExpander / AdvancedTransforms / SideOutputTapOperator / StreamModelDslBuilder / WindowTriggerCatalog / XplWatermarkStrategy / maintain/* / model 与 `_gen/*`）
  - `parts/nop-stream_nop-stream-flow.part2.patch`（1321 行，分 2 段完整读完：StreamModelNormalizer / ISqlStreamCompiler / StreamEdgeSchemaValidator / StreamModelLinter）
- 未覆盖/跳过：无。未运行编译/测试（只读审查）。

## Findings

### [Major] F-nop-stream-flow-01 IR 路径 join 的 left/right 按 stream id 排序决定，与 DSL 路径「按声明边序」不一致
- 位置：`nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/assembly/FlowKindResolvers.java:189-198`
- 证据：
  ```java
  ins.sort(java.util.Comparator.comparing(
          io.nop.stream.core.model.graph.GraphStream::getId));
  String[] sides = {"left", "right"};
  String[] keyExprParams = {"leftKeyExprs", "rightKeyExprs"};
  for (int side = 0; side < 2; side++) {
      io.nop.stream.core.model.graph.GraphStream edge = ins.get(side);
  ```
  对照 DSL 路径 `AdvancedTransforms.java:698`：`// declared edge order determines left/right; DECLARED EDGES`。
- 问题：normalizer 把 streams 按 id 排序成 canonical 形态，声明边序在 IR 中已丢失；`rewriteJoin` 又以 stream id 字典序指派 left/right。当 join 的两条入边 id 字典序与声明序相反（DSL v2 命名绑定下边 id = 通道名，尤为常见），`leftKeyExprs` 会作用在右侧流上：键错配导致匹配丢失，LEFT join / leftTimeout/rightTimeout 语义静默互换。同一份 DSL 走 Path A 与 IR Path B 结果不同。
- 建议：在 `<join>` 声明面引入显式左右绑定（如 `<edge ... side="left">` 或 join 的 `leftInput`/`rightInput`），normalizer 把 side 写入 IR param；`rewriteJoin` 按 side 指派，缺 side 时 typed fail 而非按 id 猜测。补「声明序与 id 序相反」的回归测试。

### [Major] F-nop-stream-flow-02 `SqlIrExpander.expand` 在模型级 `<sql>` 替换后仍遍历替换前收集的 `<sqlTransform>` 节点
- 位置：`nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/assembly/SqlIrExpander.java:42-68`
- 证据：
  ```java
  List<XNode> sqlTransforms = new ArrayList<>();
  ... for (XNode t : c.getChildren()) { if ("sqlTransform".equals(t.getTagName())) sqlTransforms.add(t); }
  if (sql != null) {
      expandSqlModel(streamNode, sql, compiler);   // 移除并替换 transforms/edges
  }
  for (XNode v : sqlTransforms) {
      expandSqlTransformVertex(streamNode, v, compiler);
  }
  ```
- 问题：`expandSqlModel` 会 `removeChild` 原 `<transforms>`/`<edges>` 并采用编译产物；随后对旧树里（已 detached）的 `sqlTransform` 顶点做 splice，按 vid 在新 edges 中查上游 → 抛 `must have exactly one upstream edge, found 0`（或 id 偶合时错拼）。DSL 路径（`StreamModelDslBuilder` 659/745 行）是重新解析模型后再展开，不受影响。同时声明的 `<sql>` + `<sqlTransform>` 在 IR launch 路径必然失败。
- 建议：`expandSqlModel` 之后重新扫描 `streamNode` 收集 `sqlTransform`；或按 legacy 语义「顶层生成器优先、替换后产物中的 sqlTransform 才展开」。补组合用例测试。

### [Major] F-nop-stream-flow-03 `rewriteJoin` 实际原地修改输入 IR，与 javadoc「never mutates the input IR」矛盾
- 位置：`FlowKindResolvers.java:153-160, 229-232`
- 证据：
  ```java
  * WI6 join graph rewrite (launch-time, never mutates the input IR): ...
  edge.setFromOperator(tapId);                       // 输入 IR 的 stream 对象
  edge.getPartitioning().setType("HASH");
  edge.getPartitioning().setKeyExpr("joinSideKey");
  replaceRef(upstream.getOutputs(), edge.getId(), feed.getId());
  replaceRef(join.getInputs(), edge.getId() + "-feed", edge.getId());
  ```
- 问题：`newOperators/newStreams` 只是浅拷贝列表，`GraphNode`/`GraphStream` 元素仍与调用方共享；重写后调用方持有的 GraphIR 已被改写（from/partitioning/outputs），影响 fingerprint 与复用。同一文件的 `rewriteCepMultiPattern` 已按 E3 R2 m5 修为全拷贝，join 侧遗漏。另外 `edge.getPartitioning()` 未判空（程序化构建的 IR 可为 null，`buildCompiler` 里对同一字段做了 null 检查），此处直接 `.setType` 会 NPE；`replaceRef(join.getInputs(), edge.getId()+"-feed", edge.getId())` 为无效语句（inputs 中不存在 `-feed` id）。
- 建议：对 edge/upstream/join 做拷贝后再改写；`getPartitioning()` 判空；删除无效的 `replaceRef`。

### [Major] F-nop-stream-flow-04 `StreamModelNormalizer` 违反错误处理约定：抛 JDK `IllegalArgumentException`/`UnsupportedOperationException`/`IllegalStateException`，且部分消息中英混排
- 位置：`StreamModelNormalizer.java:86, 89-93, 147, 422-425, 432-435, 783` 等（全文件约 50 处）
- 证据：
  ```java
  if (streamNode == null)
      throw new IllegalArgumentException("normalize: stream node is null");
  ...
  throw new IllegalArgumentException("normalize: edge " + id
          + " (" + from + " -> " + to + ") declares partition=" + declared
          + " on a keyBy→consumer edge — keyBy 摊平强制 HASH+keyExpr，"
          + "声明的分区被静默丢弃属文法错误");
  ```
- 问题：AGENTS.md 硬性约定——框架/公共入口用 `NopException`+`ErrorCode`，模块内部用模块级异常类，消息必须英文。`normalize` 是 public 入口，DSL 用户错误得到的是无定位（`.loc`）、无错误码的 JDK 异常，且无法与 `StreamException` 处理链统一（`StreamConfValidateCommand.run` 只 catch `IllegalArgumentException|StreamException`，`UnsupportedOperationException`/`IllegalStateException` 会直接穿出）。
- 建议：统一改抛 `StreamException(ERR_STREAM_INVALID_ARG).param(ARG_ELEMENT/ARG_DETAIL,…).loc(...)`，消息改英文（含 `→`、`摊平` 等中文片段）。

### [Major] F-nop-stream-flow-05 `ISqlStreamCompiler` SPI 破坏性变更：删除抽象方法 `compileTransform`/`compileSql(5 参)`，新增抽象方法
- 位置：`ISqlStreamCompiler.java:63-71`
- 证据：
  ```java
  -    String compileTransform(String sql, Map<String, String> schema, StreamEmitMode emit, Map<String, Long> fieldLateness);
  +    io.nop.core.lang.xml.XNode compileTransformNode(String sql, Map<String, String> schema, ...);
  -    String compileSql(String sql, Map<String, String> schema, String sinkBean, StreamEmitMode emit, Map<String, Long> fieldLateness);
  +    io.nop.core.lang.xml.XNode compileSqlNode(String sql, Map<String, String> schema, String sinkBean, ...);
  ```
- 问题：SPI（`io.nop.stream.flow.spi`）既删 abstract 方法又加 abstract 方法，第三方/扩展实现源与二进制均不兼容；仓内仅 `nop-stream-sql` 的 `StreamSqlCompiler` 一个实现（已同步改），但 SPI 演进未保留 default 过渡。
- 建议：新增方法保留为 default 过渡（default 实现 `XNode.parse(compileSql(...))`，旧抽象方法保留并标 `@Deprecated`），至少一个大版本后再切换。

### [Minor] F-nop-stream-flow-06 `<cep>` 既无 `patternRef` 也无 `<pattern>` 子节点时 normalize 抛裸 NPE
- 位置：`StreamModelNormalizer.java:783-789`
- 证据：
  ```java
  String patternRef = t.attrText("patternRef");   // xdef: <cep patternRef="string"> 可选
  ...
  if (patternRef.equals(p.attrText("name")))      // patternRef == null → NPE
  ```
- 问题：xdef 允许 `patternRef` 缺省；DSL 路径给了 typed 错误（`AdvancedTransforms` 的 ERR_STREAM_REQUIRED_ATTR），IR 路径 NPE。
- 建议：null 检查后 typed fail。

### [Minor] F-nop-stream-flow-07 `IrStreamLauncher` 多处吞异常/未判空/非类型化解析
- 位置：`IrStreamLauncher.java:514, 566-571, 716`
- 证据：
  ```java
  env.setParallelism(Integer.parseInt(parallelism.trim()));     // 514: 非 NumberFormatException 捕获
  } catch (Exception e) { return null; }                         // 566-571: resolveOrNull 丢原因
  + bean.getClass().getName()                                    // 716: resolver 返回 null 时 NPE
  ```
- 问题：`applyModelEnvironment` 对非法 `parallelism`/`watermarkInterval` 抛裸 NumberFormatException（无元素定位）；`resolveOrNull` 把 bean 不存在与解析失败一律折成 null，诊断信息丢失（仅在 core 侧报「no bound object」）；`validateCheckpointParticipants` 在 resolver 返回 null 时 NPE。
- 建议：类型化解析并 `.loc`；`resolveOrNull` 保留 cause 或区分「未找到」与「解析失败」；判空后给 typed 消息。

### [Minor] F-nop-stream-flow-08 `compileInternal` 向调用方传入的 `ctx` 写入绑定（与注释「decorated context wraps, not shares」不符）
- 位置：`IrStreamLauncher.java:173-174, 182-183, 191-192`
- 证据：
  ```java
  ctx.functionById(t.getId(), adapted);
  launchCtx.functionById(t.getId(), adapted);
  ```
- 问题：`compile()` 被描述为纯编译入口，但对传入 `AssemblyContext` 产生副作用（重复 compile 会累积、调用方 resolver 映射被改写）。
- 建议：只写 `launchCtx`（decorated context 自带 `functionById` 覆盖能力）。

### [Minor] F-nop-stream-flow-09 `upstreamDeclaresWatermarks` 只沿 `input=` 命名绑定回溯，显式边拓扑下恒为 false
- 位置：`AdvancedTransforms.java:1120-1135`
- 证据：
  ```java
  if (upstream != null && upstream.getInput() != null) {
      pending.add(upstream.getInput());
  }
  ```
- 问题：基于 `<edges>` 的拓扑中 transform 的 `getInput()` 为 null，BFS 在第一层即停止；timeAndWatermarks 在两跳之上时仍打出「no watermark will ever fire」误告警（日志噪音，不影响执行）。
- 建议：按 `model.getEdges()` 构建 upstream 索引做回溯。

### [Minor] F-nop-stream-flow-10 `StreamConfValidateCommand.resolveResource` 与 `StreamLintCommand.resolveResource` 完全重复
- 位置：`StreamConfValidateCommand.java:104`、`StreamLintCommand.java:135`；`parseFileArg` 同样重复
- 问题：两份同逻辑（VFS→本地回退），后续修一处漏一处；违反「单一实现」。
- 建议：抽到包内工具类。

### [Minor] F-nop-stream-flow-11 `StreamSampleCommand` 反射失败时丢失 cause
- 位置：`StreamSampleCommand.java:162-163`
- 证据：
  ```java
  } catch (ReflectiveOperationException e) {
      throw new StreamException(ERR_STREAM_INVALID_ARG).param(ARG_DETAIL, "Failed to assemble ...: " + e);
  ```
- 建议：`new StreamException(ERR_STREAM_INVALID_ARG, e)`。

### [Minor] F-nop-stream-flow-12 `joinSideTag` 对非法 `side` 静默当作 right
- 位置：`FlowKindResolvers.java:66`
- 证据：`boolean left = "left".equals(side);`
- 问题：`side="Left"`/`"l"` 等拼错不会报错，key 作用边静默反转（公共静态入口，程序化 IR 可直接触发）。
- 建议：非 `left`/`right` 时 typed fail。

### [Nit] F-nop-stream-flow-13 导入分组/格式不规范
- 位置：`FlowKindResolvers.java:10-28`、`IrStreamLauncher.java:17-33`、`StreamConfValidateCommand.java:11-16`、`SqlIrExpander.java:4-16`（static import 夹在中间）；`FlowKindResolvers.java:51` 同一行两条语句 `resolvers.put("cep", ...);        return resolvers;`；大量全限定类名内联（`io.nop.stream.core.model.graph.GraphStream` 等）。
- 建议：按 `io.nop.*` → jakarta → 第三方 → `java.*`，static import 置末；全限定名改 import。

## 已核对无问题项
- `_gen/` 文件：三处改动（`_StreamCepModel`/`_StreamCepPatternModel`/`_StreamEdgeModel`/`_StreamSourceModel`/`_StreamTransformModel`）对应提交 `696ad2da54`、`c9c050d346`、`f2a6dcf20a` 均同时修改了源模型 `nop-kernel/nop-xdefs/.../stream.xdef`，字段（patterns/as/bean/name、schema、script、as/input）与 xdef 声明一致，无手改迹象。
- `WindowTriggerCatalog` 抽取正确：duration 解析、trigger/evictor 语法与原实现逐行一致，嵌套深度限制保留。
- `XplWatermarkStrategy` 从 `AdvancedTransforms` 内部类平移，逻辑等价。
- `rewriteCepMultiPattern`：不修改输入 IR（entry/stream 均拷贝），pattern id 唯一性校验到位。
- `StreamEdgeSchemaValidator`：自环/旁路输出排除、未知 schema typed fail、字段兼容性检查逻辑正确。
- 命名绑定（as/input）在 normalizer 与 DSL builder 两侧的冲突规则（重复生产者/别名 transform id/与显式边并存/keyBy、sink 禁用）对齐。
- `StreamFlowMaintenanceMain` 退出码契约（0/1/2）一致；`StreamSampleCommand` 在 finally 中关闭容器。
- 并发：新增类均为无状态静态方法或局部集合，无共享可变状态/无界缓存。
- 测试配套：区间内 `nop-stream-flow/src/test` 有 33 文件 ~5.6k 行增量（含 `TestEdgeSchemaValidation`、corpus baseline）。

## 统计
- Blocker: 0, Major: 5, Minor: 7, Nit: 1
