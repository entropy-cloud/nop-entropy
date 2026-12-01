# 维度 16+21：测试覆盖与质量 / 单元测试有效性

- 审计日期: 2026-12-01（盲审，仅 live code）
- 审计方式: 独立子代理，抽样 15+ 测试文件 + 全树机械扫描；复核状态见 summary.md

**总体结论**: 测试覆盖广度与深度显著高于一般工程——InputGate 约 20 个专项测试、checkpoint 目录约 80 个、JobCoordinator 约 27 个、multijvm 有真实多进程 failover 测试、2PC abort-after-preCommit/crash-restore 路径均有行为断言。问题是**局部的**：少量生产类零覆盖、两个 invariant 门测试与 src 树之外的 ai-dev registry 工件耦合、少量已自标 low-value 的 getter 测试（P3）、少数反射结构钉（P3）。

## 一、Per-submodule 测试清单（main/test java 文件数）

| 子模块 | main | test | 备注 |
|---|---|---|---|
| nop-stream-core | 467 | 352 | execution/operators/windowing 测试密集 |
| nop-stream-runtime | 137 | 348 | test > main；checkpoint/coordinator/execution 极密 |
| nop-stream-cep | 73 | 68 | NFA、aftermatch、operator E2E 均有 |
| nop-stream-flow | 103 | 79 | 61 个 main 类未被按类名引用（多为 DTO/_gen） |
| nop-stream-rocksdb | 20 | 33 | TTL/restore/key-cache/family×backend 矩阵 |
| nop-stream-sql | 17 | 41 | E2E 编译执行测试密集 |
| nop-stream-connector | 19 | 24 | |
| nop-stream-connector-debezium | 9 | 22 | |
| nop-stream-connector-jdbc | 6 | 11 | 2PC sink 深度测试 |
| nop-stream-connector-kafka | 4 | 4 | 每 main 类 1 测试 |
| nop-stream-fraud-example | 16 | 54 | MultiJvm 稳定性演练 |
| 其余 (batch/format-avro/quickstart) | 17 | 18 | |

约 185 个 main 类未出现在任何测试类名引用中（含 package-info、`_gen`、SAM 接口；实质缺口见 16-01/02/03）。

## 二、Critical-area 覆盖矩阵

| 风险区域 | 直接测试 | happy | error | boundary | 并发/恢复 | exactly-once 失败路径 | 评价 |
|---|---|---|---|---|---|---|---|
| InputGate | ~20 专项 | ✔ | ✔ | ✔ | ✔ | ✔ | 强 |
| StreamTaskInvokable | 6 类 | ✔ | ✔ | ✔ | ✔ | ✔ | 中强 |
| WindowOperator | ~25 文件 | ✔ | ✔ | ✔✔ | ✔ | ✔ | 强 |
| CheckpointCoordinator | ~80 文件 | ✔ | ✔ | ✔ | ✔ | ✔ | 强 |
| GraphModelCheckpointExecutor | EntryPinning+E2E | ✔ | ✔ | ✔ | ✔ | ✔ | 强 |
| JobCoordinator | 27 文件 + MultiJvm | ✔ | ✔ | ✔ | ✔✔ | ✔ | 强 |
| SupervisionLoop | 7 类 | ✔ | ✔ | ✔ | ✔ | ✔ | 强 |
| RocksDBKeyedStateBackend | 33 测试 | ✔ | ✔ | ✔ | ✔ | ✔ | 强 |
| CepOperator | 8+ E2E | ✔ | ✔ | ✔ | ✔ | ✔ | 强 |
| StreamSqlCompiler | 41 测试 | ✔ | 部分(CompileErrors 未测) | ✔ | ✔ | — | 中强 |
| JdbcTwoPhaseCommitSink | Deep/Ledger/Concurrency 等 | ✔ | ✔✔ | ✔ | ✔ | ✔✔ | 强 |

## 第 1 轮（初审）

### [维度16-01] CheckpointAckSender（ACK 上行路径）零测试

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/taskmanager/CheckpointAckSender.java`（99 行）
- **证据片段**:
  ```java
  public final class CheckpointAckSender {   // TaskManager 用它发送 checkpoint ACK
  ```
  grep 全部 `nop-stream*/src/test`：类名零引用；唯一生产调用方 TaskManager.java。
- **严重程度**: P1（缺失覆盖）
- **现状**: checkpoint ACK 发送侧（失败重试、异常处理、序号）完全无单元测试。
- **风险**: ACK 丢失/重复/发错 checkpointId 直接破坏 CheckpointCoordinator 完成判定与 exactly-once 语义；回归无红灯。
- **建议**: 增加 ACK 序列化/失败重试/发送异常单测，或 runtime E2E 中断言 ACK 计数。
- **信心水平**: 高
- **误报排除**: 非 SAM 接口——final 类且被 TaskManager 真实调用。
- **复核状态**: 未复核

### [维度16-02] SavepointMaterializer 与 runtime 传输辅助类零测试

- **文件**: `runtime/checkpoint/core/SavepointMaterializer.java`（106 行）、`runtime/transport/DbBacklogGauges.java`、`transport/DispatchIdAwareMessageConsumer.java`、`rpc/StreamControlRpcTransformer.java`
- **证据片段**:
  ```java
  public final class SavepointMaterializer {
      public static String materialize(CheckpointCoordinator coordinator, ...
  ```
- **严重程度**: P2（缺失覆盖）
- **现状**: materialize 是 savepoint 落盘核心静态入口，约 80 个 checkpoint 测试无一直接命名它；传输辅助类同样零引用。
- **风险**: savepoint 物化格式损坏或半写文件只能靠人工发现；RPC 控制面转换错误在分布式联调才暴露。
- **建议**: 补临时目录快照格式回归测试；RpcTransformer 补 encode/decode 对称测试。
- **信心水平**: 高（SavepointMaterializer）/ 中（传输类可能被集成间接覆盖）
- **误报排除**: materialize 为静态方法，无法经接口注入测试。
- **复核状态**: 未复核

### [维度16-03] StreamUnionOperator、RestoreDeferrableInputChannel、cep/time/TimeContext 无 operator 级测试

- **文件**: `core/operators/StreamUnionOperator.java`（56 行）、`core/execution/RestoreDeferrableInputChannel.java`、`cep/time/TimeContext.java`
- **证据片段**: 全仓测试仅 TestUnionTransformation（transformation 层），operator 执行路径无测试。
- **严重程度**: P2
- **现状**: union 仅 jobgraph 层有测试；恢复期 deferred channel 与 cep TimeContext 零引用。
- **风险**: operator 层 union 合并顺序/水位取 min 回归不可见；deferred channel 逻辑错误只在大规模恢复时暴露。
- **建议**: 补双输入 union operator 级行为测试（含 barrier 对齐下的合并）。
- **信心水平**: 中高
- **误报排除**: grep 命中的 "union" 多为 SQL/transform 层，非该 operator 类。
- **复核状态**: 未复核

### [维度16-04] `CompileErrors`（SQL 错误码目录）与 `SqlAccShapeUtil` 无测试

- **文件**: `nop-stream-sql/src/main/java/io/nop/stream/sql/compile/CompileErrors.java`、`sql/eval/SqlAccShapeUtil.java`
- **严重程度**: P3
- **现状/风险**: 错误码漂移会与按码匹配的测试/文档静默失配。
- **建议**: 低优先级补齐。
- **信心水平**: 高
- **复核状态**: 未复核

### [维度16-05] `low-value` 标记的 getter/toString 测试是唯一成片"数量撑数"点

- **文件**: `core/src/test/java/io/nop/stream/core/windowing/assigners/TestSlidingProcessingTimeWindows.java:117-130`、`TestSlidingEventTimeWindows.java:118-121`
- **证据片段**:
  ```java
  @Tag("low-value")
  @Test
  public void testGetters() {
      assertEquals(SIZE, assigner.getSize());
  ```
- **严重程度**: P3
- **现状**: 作者已自觉 `@Tag("low-value")`；同文件有手算常量的 `testWithOffset`（`[97,107)`）行为测试，真窗口逻辑有保护。
- **风险**: 极低。
- **建议**: 保留标记，勿扩散此模式。
- **信心水平**: 高
- **误报排除**: 同文件其余测试非镜像断言。
- **复核状态**: 未复核

### [维度16-06] 两个"invariant 门"测试依赖 src 树之外的 `ai-dev/audits/*.json` registry

- **文件**: `core/src/test/java/io/nop/stream/core/operators/TestWiringExistenceInvariant.java:81`、`TestOutputContractInvariant.java:93`
- **证据片段**:
  ```java
  static final String REGISTRY_REL_PATH = "ai-dev/audits/nop-stream-invariants/wiring-registry.json";
  ...
  throw new IllegalStateException("wiring-registry.json not found (searched up from ...
  ```
- **严重程度**: P2
- **现状**: 测试向上遍历 8 层目录找 JSON registry（缺失 fail-loud，非 silent skip）；测试含真实行为断言，但 `switch (classification)` 按登记分类选择断言方向——登记错→断言错方向。
- **风险**: (a) 维护审计文档=维护测试的隐式耦合；(b) registry 分类错误被测试当真值执行。
- **建议**: registry 迁入 src/test/resources 或改为代码内常量表；classification 只做 fail-fast 校验，不驱动断言选择。
- **信心水平**: 高
- **误报排除**: 这些测试含反射实例化+运行时行为断言，属 P2 弱耦合而非 P1 无保护。
- **复核状态**: 未复核

### [维度16-07/16-08]（正面记录）multijvm kill/restart 与 windowing 边界覆盖充分

- multijvm 有真实进程级 kill/restart（TestMultiJvmCoordinatorFailover、TestMultiJvmExactlyOnceRecovery），确定性时间用 latch 而非 sleep。
- windowing 空窗/迟到期/allowedLateness 判据覆盖充分（TestWindowOperatorAllowedLateness 等）。
- 唯一已知盲点：DISCARDING+allowedLateness 的 purge 分支仅结构正确性无行为区分用例（该文件注释自述"P2 边缘"）——建议增加 DISCARDING 模式同场景用例。

## 维度 21 发现（反模式抽样）

### [维度21-01] P-4 反射结构钉：断言私有字段类型/volatile 修饰符而非行为

- **文件**: `core/src/test/java/io/nop/stream/core/execution/TestStreamCoreGroupAConcurrency.java:235-264`
- **证据片段**:
  ```java
  Field field = InputGate.class.getDeclaredField("currentWatermarks");
  assertEquals(AtomicLongArray.class, field.getType(), ...);
  Field reader = SourceReaderOperator.class.getDeclaredField("reader");
  assertTrue(Modifier.isVolatile(reader.getModifiers()), ...);
  ```
- **严重程度**: P3
- **现状**: 作者注释明示"JMM 未定义行为无稳定红，故以结构断言承载"，且同文件有撕裂 hammer 行为测试。变异验证：去 volatile → 红 ✔；换并发安全结构 → 红而行为未必坏（假阳性）。
- **建议**: 最小化保留；新代码勿效仿。
- **信心水平**: 高
- **误报排除**: 同文件含行为测试，非纯结构断言文件。
- **复核状态**: 未复核

### [维度21-02] P-2 元数据测试：registry 完整性断言对核心逻辑错误无保护

- **文件**: `core/operators/TestWiringExistenceInvariant.java`、`runtime/invariant/TestRuntimeInvariantTableCompleteness.java`
- **证据片段**:
  ```java
  // every service injection API on AbstractStreamOperator consumed by main code
  // must be registered in ai-dev/audits/.../wiring-registry.json
  ```
- **严重程度**: P2
- **现状**: 故意写错 ProcessingTimeService 注入逻辑 → 不红（只断言 API 存在且登记）；与 16-06 是同一现象的两个侧面。
- **建议**: registry 完整性部分降级为构建期脚本，测试只保留运行时连通性断言。
- **信心水平**: 高
- **复核状态**: 未复核

### [维度21-03] P-1 getter 恒等断言（镜像常量）— 与 16-05 同点，P3（已标记 low-value）

### [维度21-04]（正面）2PC 深度测试断言内部 pendingCommits 结构但语义是 epoch 不变量

- TestJdbcTwoPhaseCommitSinkDeep.java:142-163 覆盖 saveState→preCommit→crash→restore→durable re-commit / non-durable abort，正是 kill-between-preCommit-and-commit 场景，行为级覆盖。

### [维度21-05/21-06/21-08]（零命中确认）

- 全树机械扫描：assertNotNull-only / assertDoesNotThrow-only 测试零命中；@TestMethodOrder/@Order 零命中；窗口计算用手算常量非镜像公式（P-9 未命中）。

### [维度21-07] P-3 命名误导：TestTimestampedCollectorJavadoc 实为复用语义行为测试

- **文件**: `core/operators/TestTimestampedCollectorJavadoc.java:19-33`
- **现状**: 类名暗示"测 Javadoc"，实际测 record 对象复用（assertSame + 值断言，有效）；建议更名 TestTimestampedCollectorReuse。
- **严重程度**: P3

### [维度21-09] P-2/P-3：TestRocksDBBackendSkeleton 中 getCurrentKey/getCurrentKey 恒等往返

- **文件**: `rocksdb/src/test/java/io/nop/stream/rocksdb/TestRocksDBBackendSkeleton.java:52-58`
- **现状**: setCurrentKey→getCurrentKey 往返只测字段；但 TestStateFamilyBackendMatrix/TestRocksDBStateTtl 已用真实 put/get 覆盖 key 路由，整体覆盖不降级。保留为冒烟即可。

## 最终保留项

| 编号 | 严重程度 | 文件 | 摘要 |
|---|---|---|---|
| 维度16-01 | P1 | CheckpointAckSender.java | ACK 上行路径零测试 |
| 维度16-02 | P2 | SavepointMaterializer.java 等 | savepoint 物化/RPC transformer 零测试 |
| 维度16-03 | P2 | StreamUnionOperator.java 等 | operator 级 union/deferred channel 零测试 |
| 维度16-06+21-02 | P2 | TestWiringExistenceInvariant.java:81 | invariant 门测试与 ai-dev registry 工件耦合 + 分类驱动断言 |
| 维度16-08 | P2 | TestWindowOperatorAllowedLateness.java | DISCARDING+allowedLateness purge 分支无行为区分用例 |
| 维度21-01 | P3 | TestStreamCoreGroupAConcurrency.java:235 | 反射结构钉（有行为测试配合） |
| 维度21-07 | P3 | TestTimestampedCollectorJavadoc.java | 命名误导 |
| 维度21-09 | P3 | TestRocksDBBackendSkeleton.java:52 | 恒等往返冒烟 |
| 维度16-04 | P3 | CompileErrors.java | 零测试 |
