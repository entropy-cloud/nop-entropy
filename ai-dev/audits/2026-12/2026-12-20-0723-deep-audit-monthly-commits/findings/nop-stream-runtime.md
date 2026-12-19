# nop-stream-runtime 审查结果

## 范围与覆盖
- 读取的 patch 文件：
  - `parts/nop-stream_nop-stream-runtime.part1.patch`（4286 行，分 3 段完整读完）
  - `parts/nop-stream_nop-stream-runtime.part2.patch`（1403 行，分 2 段完整读完）
- 未覆盖/跳过：无。patch 未触及任何 `_` 前缀生成文件或 `_gen/`（已 grep 核对）。
- 说明：nop-stream-runtime 不依赖 nop-ioc，diff 中无 `@Inject` 字段注入、无 `@Value/@Component`，D.2 不适用；D.4 导入分组见 F-13。

## Findings

### [Major] F-nop-stream-runtime-01 存量库永远不会补 `instance_id` 列，升级后 `getActiveNodes` 直接 SQL 报错
- 位置：`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/cluster/JdbcClusterRegistry.java:441-453`、`:518-527`、`:198`
- 证据：
  ```
  private void ensureTables() {
      if (tablesInitialized) { return; }
      synchronized (this) {
          ...
          if (coordinatorTableExists() && nodeTableExists() && taskAssignmentTableExists()) {
              tablesInitialized = true;
              return;                      // <-- 存量库在此提前返回
          }
  ...
  // createNodeTable() 末尾（仅新建路径执行）
  "ALTER TABLE " + NODE_TABLE + " ADD COLUMN IF NOT EXISTS instance_id VARCHAR(64) DEFAULT ''"
  ...
  .sql("SELECT node_id, endpoint, capacity, registered_at, last_heartbeat_at, instance_id FROM " + NODE_TABLE + ...
  ```
- 问题：注释写的是「存量库补列」，但 `ALTER TABLE ... ADD COLUMN` 放在 `createNodeTable()` 里，而 `ensureTables()` 对「三张表都已存在」的旧库提前返回，所以补列语句对真正需要它的存量库一次都不会跑。升级后首次 `getActiveNodes()`（`detectFailures` 每轮调用）即因列不存在抛 SQL 异常；同时 `registerNode/renewLease` 写 `instance_id` 也失败，节点无法注册。附带两点：(a) `ADD COLUMN IF NOT EXISTS` 在 MySQL / 旧版 Oracle、SQL Server 上语法不支持，而外层 `catch (Exception e)` 一律 DEBUG 吞掉，无法察觉；(b) 列顺序假设 `mapNodeInfoFromRow` 固定读下标 5。
- 建议：把补列从建表流程中拆出，作为独立的幂等 migration（`nodeTableExists()` 为真时也执行），按 `IDialect` 生成 `ADD COLUMN` 语句并用 `information_schema`/元数据判断列是否存在；失败时 WARN 而非 DEBUG。补一个「旧 schema 无 instance_id → 升级后 getActiveNodes 正常」的回归测试。

### [Major] F-nop-stream-runtime-02 `RemoteInputChannel` 整文件被反编译产物覆盖（源码质量回退）
- 位置：`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/transport/RemoteInputChannel.java:9-75`、`:122-128`、`:460`
- 证据：
  ```
  public class RemoteInputChannel
  extends InputChannel
  implements WireDecodeFailureAware,
  RestoreDeferrableInputChannel {
  ...
  import io.nop.stream.runtime.transport.ChannelQueueGauges;   // 同包自导入
  ...
  LOG.info("... topic={}, epochId={}", (Object)topic, expectedEpochId);
  ...
  boolean bl = dataFaceReplay = RemoteInputChannel.this.recoveryReplayMode && ...;
  ```
- 问题：净差异显示该文件几乎整体重写为反编译器输出风格：类声明每个标识符独占一行、全部字段访问加 `this.`、SLF4J 参数出现 `(Object)topic` / `(Object)cause` 强转、`(StreamMessageEnvelope)envelope` 冗余强转、`\u2014` 字面转义、同包类多余 import、`boolean bl = dataFaceReplay = ...` 的无用变量、原有约 200 行 Javadoc（fencing 语义、liveness 超时、overflow 契约说明）被删除、`import` 顺序变为 io.api → io.stream → 同包 → java → org.slf4j（违反分组约定 `io.nop.* → jakarta → 第三方 → java.*`）。引入提交为 `675cfa9832`（AR-1/AR-8）。这会让后续所有 diff 噪声化，且丢失了约束说明（如「wrong-epoch 消息不得刷新 liveness」的文档）。
- 建议：以引入前版本为基础重新手工应用功能性改动（`RestoreDeferrableInputChannel`、`recoveryReplayMode`、dispatch-id 跟踪、非破坏性 `captureInFlightData`），恢复 Javadoc 与 import 分组，删除 `bl`、`(Object)` 强转与同包 import。

### [Major] F-nop-stream-runtime-03 dispatch id 与元素队列 FIFO 错位：消息被 fence 丢弃/入队失败时 id 仍入队，checkpoint 游标偏低
- 位置：`RemoteInputChannel.java:437`、`:245-250`、`:466-478`；`PollingJdbcMessageService.java:950-953`
- 证据：
  ```
  // PollingJdbcMessageService 轮询
  if (consumer instanceof DispatchIdAwareMessageConsumer) { ....onDispatch(topic, message, ctx, row.id); }
  consumer.onMessage(topic, message, ctx);
  // RemoteInputChannel
  public void onDispatch(...) { RemoteInputChannel.this.pendingDispatchIds.add(dispatchId); }
  ...
  if (envelope.getEpochId() != expectedEpochId && !dataFaceReplay) { ++staleEpochDrops; ...; return null; }  // 元素丢弃
  ...
  if (!finished && !queue.offer(element, ...)) { overflowError = ...; }   // 入队失败
  ...
  private void trackConsumedDispatchId() { Long id = pendingDispatchIds.poll(); if (id != null) lastConsumedDispatchId = id; }
  ```
- 问题：`onDispatch` 在 fence 判定之前无条件把 id 入队，但 `onMessage` 在 finished、非 envelope、epoch 被丢弃、`queue.offer` 超时这几条路径上不会入队元素，于是 `pendingDispatchIds` 中残留孤儿 id。任务线程「每消费一个元素弹一个 id」，之后每个元素都会对到前一条（更小）的 id，`lastConsumedDispatchId` 持续落后；持久化到 checkpoint 的消费游标偏小，恢复时重复回放（依赖下游 2PC ledger 去重兜底，违背「replay exactly once」的注释承诺）。fence 丢弃在恢复窗口（陈旧生产者 + `recoveryReplayMode` 之外的通道）恰恰是最常见场景。另外入队失败的元素其 id 也留在队列中。
- 建议：`onDispatch` 只暂存「最近一次 dispatch id」（单个 `volatile long pendingId`），在 `onMessage` 中元素**成功入队后**再把 id 放入队列（入队与 id 入队之间需原子，可在同一线程内先 `queue.offer` 成功后再 `pendingDispatchIds.add`，因轮询线程单线程按序派发）；或改为把 id 与元素封装成一条队列项。增加测试：fence 丢弃 N 条后消费 M 条，断言 `consumedMessageCursor` 等于最后一条**实际消费**消息的 id。

### [Major] F-nop-stream-runtime-04 `SupervisionLoop` 区域重启对 provider-held（IR 编译）顶点 `getOperatorChains().get(0)` 越界
- 位置：`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/SupervisionLoop.java:846-847`
- 证据：
  ```
  OperatorChain newChain = jobVertex.getOperatorChains().get(0).toProvider()
          .setup(new io.nop.stream.core.assembly.SubtaskCtx(copyLocation));
  ```
- 问题：WI6 S-E2 引入的 IR 编译顶点是 provider-held（模板链为空 `List`），同一提交族已在 `RemoteGraphExecutionPlanBuilder.java:339-343` 做了 `isEmpty()` 分支，但 `SupervisionLoop` 的 region restart 路径只把 `deepCopy` 换成 `toProvider().setup(...)`，没有分支。IR 编译作业任一 region 重启会抛裸 `IndexOutOfBoundsException`，而不是走 `ERR_STREAM_REGION_RESTART_UNSUPPORTED` 的类型化路径，且发生在 `resolveConsistentCutEpochAndRestoreOperators` 之前，恢复中断。本地执行面（`GraphModelCheckpointExecutor` → `SupervisionLoop.run`）同样接受 IR 编译的 JobGraph。
- 建议：与 `RemoteGraphExecutionPlanBuilder` 对齐：`original.hasChainProvider()`/链为空时用 `jobVertex.getChainProvider().setup(ctx)`，否则走 `get(0).toProvider()`；补 IR 作业 region restart 测试。

### [Major] F-nop-stream-runtime-05 requirements 消费门重复实现两份（`gateTwoPhaseRequiresConfig` 与 `GraphRequirementsConsumptionMatrix.validate`）
- 位置：`GraphModelCheckpointExecutor.java:1934-1959`（gate 内新增段）与 `:143`、`:206`、`:347`（同一入口紧接着又调用 `validate`）
- 证据：
  ```
  // executeWithCheckpoint
  gateTwoPhaseRequiresConfig(jobGraph, checkpointConfig);   // 内含 STRICT_EXACTLY_ONCE / DURABLE_CHECKPOINT 校验
  if (requirementsIr != null) { GraphRequirementsConsumptionMatrix.validate(requirementsIr, checkpointConfig, ...); }
  // gateTwoPhaseRequiresConfig 内
  if (reqs.contains(GraphRequirement.STRICT_EXACTLY_ONCE) && ... != ProcessingGuarantee.STRICT_EXACTLY_ONCE) { throw ... }
  if (reqs.contains(GraphRequirement.DURABLE_CHECKPOINT) && !checkpointConfig.isCheckpointEnabled()) { throw ... }
  ```
- 问题：同一组 requirement（STRICT_EXACTLY_ONCE、DURABLE_CHECKPOINT）在两个类中各写了一份判定与错误文案，且每个入口两处都会执行；`validate` 还额外覆盖 EFFECTIVELY_ONCE/AT_LEAST_ONCE/UNALIGNED_CHECKPOINT 等。两处规则今后必然漂移（例如 `gate` 用 `!=`，`validate` 的 `guaranteeSatisfied` 语义更宽），违反 SSOT；错误信息也不一致。`gateTwoPhaseRequiresConfig` 原本只负责 2PC，职责被扩大。
- 建议：删除 `gateTwoPhaseRequiresConfig` 中的 guarantee/DURABLE 段，只保留 `TWO_PHASE_COMMIT_SINK` 分支（或整体委托给 `validate`，由它返回「是否 2PC」），保证每个 requirement 只有一处判定。

### [Minor] F-nop-stream-runtime-06 `GraphRequirementsConsumptionMatrix.REPORTS` 是按 jobId 无界增长的 static Map，且异常被静默吞掉
- 位置：`GraphRequirementsConsumptionMatrix.java:154`、`:160-178`
- 证据：
  ```
  private static final Map<String, AtomicLong[]> REPORTS = new ConcurrentHashMap<>();
  ...
  } catch (Exception e) {
      // metrics face is best-effort; never fail the consumption gate on it
  }
  ```
- 问题：每个 jobId 首次校验即永久登记两个 Micrometer Gauge 和一个 Map 条目，作业结束后没有任何移除路径；长期运行的共享进程（OpsJobManager 托管多作业、每次提交新 jobId）中 Gauge 与 Map 条目线性增长。`computeIfAbsent` 的映射函数有副作用（注册 Gauge），若 `register` 抛异常后会重试，但异常完全无日志。
- 建议：提供 `unregister(jobId)`（`Gauge` 需以 `StrongReferenceGauge`/持有 `Meter.Id` 方式 `registry.remove`）并在 `JobCoordinator.stop()`/`OpsJobManager` 终态清理中调用；catch 中至少 `LOG.debug`。

### [Minor] F-nop-stream-runtime-07 `isUnsetPlaceholderJobId` 用「UUID 形状」猜测未设置，会覆盖调用方显式指定的 UUID jobId
- 位置：`GraphModelCheckpointExecutor.java:608-613`、`:149-152`
- 证据：
  ```
  private static boolean isUnsetPlaceholderJobId(String jobId) {
      return jobId != null && jobId.matches("[0-9a-fA-F]{8}-...-[0-9a-fA-F]{12}");
  }
  ```
- 问题：注释断言「调用方显式固定的 id 绝不会是裸 UUID」，这是对调用方的假设而非不变式；用户以 UUID 作为 jobId（很常见）提交时，会被静默改写成 sanitized jobName，跨运行恢复落到另一个存储命名空间，表现为「找不到 checkpoint、从零开始」而没有任何日志。另外每次调用编译正则。
- 建议：在 `CheckpointConfig` 内显式记录 jobId 是否被设置（如 `jobIdExplicit` 标志或让默认值为 `null`），不要用形状推断；至少在被改写时打 WARN。

### [Minor] F-nop-stream-runtime-08 `staleEpochDrops` 非线程安全自增，且 fence 丢弃由 DEBUG 提升为逐条 WARN
- 位置：`RemoteInputChannel.java:81`、`:194-197`、`:476-477`
- 证据：
  ```
  private long staleEpochDrops;
  ...
  ++RemoteInputChannel.this.staleEpochDrops;
  LOG.warn("Discarding fenced message: expected epochId={}, got={} ... drops={}", ...);
  ```
- 问题：RC-1 之后 DATA poller 池是多线程（`availableProcessors/4`），同一 topic 的派发可并发进入 `onMessage`，`++` 丢失更新且 `getStaleEpochDropCount()` 可读到撕裂值（指标失真）。同时旧实现为 `LOG.debug`，现改为逐条 `WARN`：恢复/epoch 不同步时每个数据记录一条 WARN，高频 topic 会刷爆日志与磁盘。
- 建议：改为 `AtomicLong`/`LongAdder`；WARN 用 `PeriodicFailureSuppressor`（仓内已有）做限频，或首次 WARN 后转 DEBUG。

### [Minor] F-nop-stream-runtime-09 `OpsJobManager` 恢复失败改为抛异常后，已创建的 `CheckpointCoordinator` 未关闭
- 位置：`OpsJobManager.java:150-190`
- 证据：
  ```
  CheckpointCoordinator checkpointCoordinator = new CheckpointCoordinator(jobId, "pipeline-0", idCounter, checkpointStorage, checkpointConfig);
  ...
  try { restored = checkpointCoordinator.restoreFromCheckpoint(); }
  catch (Exception e) { throw new StreamException(ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED, e) ...; }
  ```
- 问题：fail-loud 方向正确，但抛出前没有 `checkpointCoordinator.shutdown()`；`CheckpointCoordinator` 内部有执行器/定时器（周期 checkpoint、重试状态机），提交失败重试会累积泄漏。
- 建议：catch 中先 best-effort `shutdown()` 再抛；或用 try/finally 包住「构造 → 成功注册到 `jobs`」区间。

### [Minor] F-nop-stream-runtime-10 `verifyDeclaredSemantics` 的 `ir.getStates()` 在结构校验段未判空，且错误文本含非 ASCII 破折号
- 位置：`CheckpointPlanBuilder.java:387`、`:460`
- 证据：
  ```
  java.util.Set<String> liveAll = new java.util.TreeSet<>(liveParticipantScan(executionPlan));        Map<String, List<String>> nodeToVertex = nodeToVertex(executionPlan);
  ...
  for (io.nop.stream.core.model.graph.GraphStateDecl st : ir.getStates()) {   // 上文 428 行有 != null 守卫，此处没有
  ```
- 问题：keyed 段对 `getStates()` 做了判空，结构 scope 段直接迭代；若 `GraphIR.getStates()` 可返回 `null`（待确认：查看 `GraphIR` 是否默认空列表），fail-closed 校验会以裸 NPE 崩溃。另有一行两条语句的格式问题。
- 建议：统一 `if (ir.getStates() != null)`；拆分 387 行。

### [Minor] F-nop-stream-runtime-11 数据面 topic 前缀由 `nop-stream` 改为 `nop-stream.data`，属线上不兼容变更且无迁移说明
- 位置：`StreamTopicNaming.java:57`、`:80`
- 证据：
  ```
  public static final String TOPIC_PREFIX = "nop-stream.data";
  String candidate = TOPIC_PREFIX + "." + sanitizeSegment(jobId) + "." + sanitizeSegment(edgeId)
  ```
- 问题：public 常量语义改变，所有边 topic 名称随之变化。升级/滚动重启时，旧版本写入 durable 队列（`nop_stream_msg_queue`）或 Kafka 的未消费消息留在旧 topic 下，新版本订阅新 topic → 恢复游标 `subscribeFromCursor` 指向的旧 topic 积压成为孤儿，Kafka 下还会遗留大量旧 topic。注释只说明动机，没有兼容/迁移策略。
- 建议：在发布说明与 owner doc 中登记为 breaking change；考虑按配置项选择前缀或在启动时对旧前缀 topic 做一次告警/排空。

### [Minor] F-nop-stream-runtime-12 `RemoteTaskDeploySupport` 用合成名 `"operator-i"/"operator-i-keyed"` 重写映射，可能与真实状态名不一致（待确认）
- 位置：`RemoteTaskDeploySupport.java:152-161`
- 证据：
  ```
  authoritative.add(new OperatorStateMapping(i, "operator-" + i, "operator-" + i + "-keyed", is2pc));
  ```
- 问题：重写后的 mapping 对所有算子一律给出非空 `keyedStateStorageKey`（`collectSubtaskStates` 仅在存在 keyed backend 时才给 keyed 键），且状态键是按位置合成而非取自算子声明；若快照中的状态名与合成名不同，恢复时会「按名找不到」或把非 keyed 算子当作 keyed 处理。确认方法：对照 `GraphModelCheckpointExecutor` 恢复侧按 `getKeyedStateStorageKey()` 取数的逻辑与测试夹具的键名。
- 建议：复用 `CheckpointPlanBuilder.collectSubtaskStates` 的同一段逻辑（把算子判定抽为可对 `deployedChain` 调用的方法），避免两份形状。

### [Nit] F-nop-stream-runtime-13 文档/格式类
- `CheckpointPlanBuilder.java:117-127`：新插入的 `chainsFrom` 把 `collectSubtaskStates` 的 Javadoc 挤成了孤立 `/** ... */`（悬空注释，方法失去文档）。
- `TaskManager.java:132` `processInstanceId` 初始化为非 null，`:572-575` 的 `if (processInstanceId == null)` 是死代码；字段非 final 非 volatile。
- `InMemoryClusterRegistry.java:66-78`：`registerNode` 内 `synchronized` 块缩进错位。
- `OpsJobManager.java:345-353`：Javadoc 首段中间被插入 `<p>AR-9 adjudication (2026-12-01 audit)…`，导致首句「Stops a hosted job with … (explicit validation —」被截断；并含日期/审计标记。
- `RemoteInputChannel.java` import 顺序违反分组约定（见 F-02）。
- 多处异常/日志文案含「—」与中文注释混排（`CheckpointPlanBuilder`、`CheckpointSerDe`、`JobCoordinator`），消息应为纯英文。
- `JdbcLeaderElector.java:409-411`：`advanceCounterPastForTest` 的 Javadoc 被插在原方法 Javadoc 与方法之间，原 Javadoc 悬空。

## 已核对无问题项
- 未手改 `_` 前缀/`_gen` 生成文件（D.3 通过）。
- 无裸 `new RuntimeException`；新增异常均为 `StreamException + ErrorCode + param`，`IllegalArgumentException` 仅出现在 `PollingJdbcMessageService.subscribe` 既有路径（沿用）；`javaDeserialize` 外层 `IllegalStateException` 为既有代码。
- 无 NopIoC `@Inject private`、无 Spring 专有注解（本模块不走 IoC）。
- `ClusterRegistry`/`IStreamTaskRpcService`/`IStreamCoordinatorRpcService` 新增方法均为 `default`，旧实现/测试替身兼容；`ICheckpointExecutorFactory` 删除的 `executeWithCheckpoint(StreamModel,…)` 重载在接口中已不存在，无残留调用方。
- `JobStatus.FINISHED` 为枚举追加，仓内无对 `JobStatus` 的穷尽 `switch`，wire 兼容；`failJob`/`assignTasks` 改用 `isTerminal()` 正确。
- `CheckpointCoordinator.graphIRFingerprint` 为 `volatile`；`RestoreGates.applyIrFingerprintGate` 在 failover 与本地入口共用；`CheckpointSerDe` 对「字段存在但不完整」fail-closed。
- `JdbcLeaderElector` 刷新租约加入 `leader_epoch` CAS；`advanceCounterPast` 的 seed 仅吞 duplicate-key，其余上抛；`isDuplicateKeyFailure` 同时走 `NopException` 码与 SQLState。
- `TaskManager.jobFencingEpochs` 为 `ConcurrentHashMap`，scoped epoch 采用 CAS 单调旋转；`cancelStaleTasksInScope` 在 `removeIf` 内释放信号量且用 CAS 防重复释放；`releaseJobFencingScope` 带 epoch 栅栏。
- `JobCoordinator.remoteCommitRetryParticipant` 用锁保证单例注册（REG-2）；`deployedInstanceByNode` 为 `ConcurrentHashMap`。
- `PollingJdbcMessageService.javaDeserialize`：`resolveClass`/`resolveProxyClass` 双门 + JEP 290 DENIED-DEFAULT + 深度/引用/字节上限；`io.nop.` 整前缀放行属已声明的取舍（建议后续收紧为精确闭包，记 watch-only）。
- `validateFingerprintCompatibility` 对「manifest 有 v1 指纹但当前无 v1 生产者」保持 fail-fast，未放宽。
- `RemoteGraphExecutionPlanBuilder.validateDeclaredShardability` 与 core 侧 `probeShardableDeclaration` 语义一致（探针内部 `validateParallelism` 会抛）。
- 测试：runtime `src/test` 在区间内有 79 文件变更（+3827），新增 `RemoteInputChannel` 系列测试与 `TestGraphRequirementsConsumptionMatrix` 存在；F-01/F-03/F-04 对应场景未见覆盖。

## 统计
- Blocker: 0, Major: 5, Minor: 7, Nit: 1（含 6 个子项）
