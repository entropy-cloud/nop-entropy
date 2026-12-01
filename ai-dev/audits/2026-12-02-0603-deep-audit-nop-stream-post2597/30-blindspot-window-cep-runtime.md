# 30 · nop-stream 盲区定点深挖：窗口合并 / CEP skip+SharedBuffer / File 2PC / SupervisionLoop / format-avro

- Status: open
- Date: 2026-12-02
- Scope: 上一轮自评声明未覆盖的 5 个盲区，只审 live code（禁止阅读 ai-dev/audits|plans|bugs|lessons 历史记录，遵守盲审纪律）。
- Method: 逐行推演实现 + 交叉验证平台侧依赖（JsonTool 序列化门、BeanModel 公共字段反射、InputGate 装配路径）。每个发现先做误报自我质疑再保留。

---

## 盲区 1：WindowOperator 合并窗口语义

读过：`WindowOperator.java`（全文 2806 行）、`MergingWindowSet.java`、`TimeWindow.java`、`EventTimeSessionWindows.java`、`ProcessingTimeSessionWindows.java`、`HeapInternalTimerService.java`、triggers（EventTime/ProcessingTime/Count/ContinuousEventTime/ContinuousProcessingTime/EmitUpdate/Purging/ProcessingTimeout/Delta/ContinuousIntervalTrigger）、`WindowOperatorBuilder.java`、`WindowOperatorFactoryImpl.java`、`MemoryStateSerDe.java`、`ContainerValueCodec.java`、`MemoryInternalListState.java`、`SnapshotCopyUtil.java`、`PerWindowKeyedStateStore.java`、`WindowingStrategy`/D9-D12 裁定文档。

逐项核对结论（未上升为发现的检查）：
- 合并回调链（triggerContext.onMerge → 逐 merged window clear/removeTriggerAccumulators/paneTracking/activeWindow/pendingMaxDelay/userState/cleanup timer → transferActiveWindow → registerMaxDelayTimer → mergeWindowContents）：与 Flink MergingWindowSet.addWindow 语义逐分支对齐，含 `mergedWindows.contains(mergeResult) && size==1` 自包含特例、stateWindow 复用（mergedStateWindows 为空）的 G-3 清理。归属正确。
- onTimer 先 `setCurrentKey` 修复跨 key 状态读；cleanup 分支 retire 的是 mapping KEY（实际窗口）；removeTriggerAccumulators 严格置于最后一次 `triggerContext.clear()` 之后（getSimpleAccumulator miss 会重建条目）。正确。
- DISCARDING × allowedLateness 的 skipPurgeForLateness、maxDelay 兜底（pending 标志先行、FIRE 不清、merge/cleanup 时撤销）、late event 侧输出与 numLateRecordsDropped 计数、事件时间/处理时间双路径 cleanup 极性——均正确。
- EventTimeTrigger/ProcessingTimeTrigger/EmitUpdateTrigger/CETT/CPTT 的 onMerge 均有条件注册防双发；旧窗口 timer 由 merge 回调逐窗口 `triggerContext.clear()`（trigger.clear 删除旧 timer）。

### [BS-1] 合并窗口集（merging-window-set）键控状态快照在平台 DataBean-only JSON 门下必然失败；门关闭时恢复退化为 LinkedHashMap 键 → 会话窗口 checkpoint/恢复损坏
- 文件：
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/windowing/WindowOperator.java:751-761`（`ListStateDescriptor<>("merging-window-set", Tuple2.class)`）
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/common/state/backend/memory/MemoryStateSerDe.java:249-263`（writeListPayload → `SnapshotCopyUtil.defensiveCopy(v)`）
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/util/SnapshotCopyUtil.java:32-37`
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-kernel/nop-core/src/main/java/io/nop/core/CoreConfigs.java:184-186`（`nop.core.json.serialize-only-data-bean` 缺省 **true**）
- 证据：
  ```java
  // WindowOperator.open(): MergingWindowAssigner 分支
  final Class<Tuple2<W, W>> typedTuple = (Class<Tuple2<W, W>>) (Class<?>) Tuple2.class;
  final ListStateDescriptor<Tuple2<W, W>> mergingSetsStateDescriptor =
          new ListStateDescriptor<>("merging-window-set", typedTuple);
  ```
  ```java
  // MemoryStateSerDe.writeListPayload：descriptor 无自定义 serializer → 每 Tuple2 元素走 defensiveCopy
  serializedList.add(valueSer == null
          ? SnapshotCopyUtil.defensiveCopy(v)   // → JsonTool.serialize(Tuple2)
          : serializeWithSerializer(v, valueSer));
  ```
  ```java
  // CoreConfigs: JSON 序列化门缺省开启
  IConfigReference<Boolean> CFG_JSON_SERIALIZE_ONLY_DATA_BEAN = varRef(..., "nop.core.json.serialize-only-data-bean", Boolean.class, true);
  ```
- 严重程度：**P1**（会话窗口/任何 MergingWindowAssigner 作业在有在途窗口时执行 checkpoint 必然在 `snapshotState` 抛 `ERR_JSON_ONLY_DATA_BEAN_IS_SERIALIZABLE` → 任务失败 → 无法跨过任何 checkpoint；全链路不可用而非边角）
- 现状：`MergingWindowSet.persist()` 以 `Tuple2<W,W>`（实际窗口→状态窗口映射）写入 `merging-window-set` 键控 ListState。`io.nop.commons.tuple.Tuple2` 无 `@DataBean` 注解、f0/f1 为公共字段且未被 JsonWhitelist 注册；`SnapshotCopyUtil.defensiveCopy` → `JsonTool.serialize` 在缺省门下对非 DataBean 直接抛 typed 异常（与 CepOperator 内注释描述的同一道门：`"every checkpoint persist of a CEP operator failed with only-data-bean-is-serializable"`）。nop-stream 全仓无 `serialize-only-data-bean=false` 或 Tuple2 白名单配置。
- 风险：缺省配置下，会话窗口作业一旦有第一个在途 session，checkpoint 即失败（fail-loud，作业不可运行）；若部署侧关闭该门（合法配置），则另一条更糟的静默路径打开：快照写成 `{"f0":{"start":..,"end":..},"f1":{...}}`，恢复侧 `restoreListState` 以无类型 `ListStateDescriptor<Object>` 重建、`JsonTool.parseBeanFromText(json, Tuple2.class)` 因字段擦除（T0/T1 → Object）把 f0/f1 还原为 `LinkedHashMap` —— `MergingWindowSet` 构造后 mapping 键不再 equals `TimeWindow`，下一次 `addWindow` 中 `TimeWindow.mergeWindows` 排序/`intersects` 直接 CCE，或 `getStateWindow` 返回 null → `ERR_STREAM_INVALID_STATE`（onTimer 路径则是静默 return 丢窗口输出）。与同族已修缺陷（timer key / active-window key 的 Long→Integer rematerialize、AR-22/R5 ST 系列）完全同构，但此状态族（Tuple2 嵌套 TimeWindow）未被任何 rematerialize 机制覆盖。
- 建议：为 `merging-window-set` 换成 JSON 友好载体（如 `@DataBean` 的 WindowPair，或对 Tuple2 元素在 snapshot/restore 两侧做 TimeWindow-aware re-materialize，复用 `MemoryStateSerDe.deserializeNamespace` 的 `@type:TimeWindow` 形态）；或给 ListStateDescriptor 挂 IStreamSerializer。并补一个「session window → local JSON checkpoint → restore → 继续合并」回归测试（当前 `TestMergingWindowSet`/session 系测试均不含 checkpoint-restore 面）。
- 信心水平：高（静态逐行推演，未执行运行时验证；门缺省值、BeanModel 公共字段反射 `BeanModelBuilder.isInvalid` 公共字段回退、无白名单注册三环均已交叉验证）
- 误报排除：①考虑过「Tuple2 公共字段可序列化所以没事」——可序列化成立，但反序列化回 Object 擦除字段的类型漂移仍成立，且门缺省 ON 时连快照都过不去；②考虑过「该状态也许根本不持久化」——`mergingSetsState` 是注册进 keyedStateBackend 的标准状态族，走 `MemoryInternalListState` 快照分支（`snapshotOneState` instanceof 顺序已验证）；③考虑过「已有 session+checkpoint 集成测试兜住」——检索全部 session/merging 测试，无一带 local JSON checkpoint-restore。
- 复核状态：未复核

### [BS-2] Java API 可将 canMerge=false 的 trigger（CountTrigger 系）配到会话窗口：CountTrigger.onMerge 是空实现而非基类 fail-fast，合并时静默丢弃被并窗口的计数
- 文件：
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/windowing/triggers/CountTrigger.java:70-77`
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/datastream/WindowedStreamImpl.java:196-198`
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/windowing/WindowOperator.java:1021-1024, 2712-2715`
- 证据：
  ```java
  // CountTrigger：canMerge=false 但 onMerge 覆盖为空体
  @Override public boolean canMerge() { return false; }
  @Override public void onMerge(W window, OnMergeContext ctx) { }   // 基类此处抛 ERR_STREAM_UNSUPPORTED
  ```
  ```java
  // WindowedStreamImpl.trigger()：无 merging-assigner × canMerge 守卫
  public WindowedStreamImpl<T, K, W> trigger(Trigger<? super T, ? super W> trigger) {
      this.trigger = (Trigger<? super T, W>) trigger;
  ```
  ```java
  // WindowOperator 合并回调：无条件调用 onMerge（不查 canMerge）
  triggerContext.onMerge(mergedWindows);   // → trigger.onMerge(window, ctx)
  ```
- 严重程度：P2
- 现状：DSL 面（AdvancedTransforms.java:301-304, 322-327）有 `canMerge=false × merging assigner` 的 typed 门；但 Java API `WindowedStreamImpl.trigger()` 无等价守卫。`CountTrigger.onMerge` 空体绕过了基类 fail-fast（`Trigger.onMerge` 默认抛 ERR_STREAM_UNSUPPORTED）。合并发生时：旧窗口的计数条目被 `triggerContext.clear()`（CountTrigger.clear → `getSimpleAccumulator(...).clear()`）删掉，mergeResult 窗口从 0 重新计数 —— 窗口早触发输出按元素数少于实际归属，静默数据正确性漂移。
- 风险：CountTrigger+session 组合（Java API 可达）合并时窗口提前 fire 且计数被清零；非 fail-fast、无观测信号。
- 建议：①在 `WindowedStreamImpl.trigger()`（或 `WindowOperator` open/合并入口）加 `windowAssigner instanceof MergingWindowAssigner && !trigger.canMerge()` 的 typed 拒绝（对齐 Flink WindowedStream 语义）；②`CountTrigger.onMerge` 至少保留基类抛错或实现计数合并。
- 信心水平：中高（代码路径确定；实际触发需要用户经 Java API 构造该组合）
- 误报排除：①「ProcessingTimeoutTrigger/PurgingTrigger 也不实现 canMerge」——它们委托嵌套 trigger，能正确传播 fail-fast；CountTrigger 是唯一空体覆盖且 canMerge=false 的实现。②「onMerge 空体是有意设计」——与其自身 canMerge()=false 的契约和 Trigger.java:47-49 的 javadoc 矛盾，且基类默认就是 fail-fast，无裁定文档支持空体。
- 复核状态：未复核

---

## 盲区 2：CEP NFA AfterMatchSkipStrategy + SharedBuffer 引用计数

读过：`AfterMatchSkipStrategy.java` 及全部策略子类（NoSkip/SkipToNext/SkipPastLast/SkipToFirst/SkipToLast/SkipToElement/SkipRelativeToWholeMatch）、`SharedBuffer.java`、`SharedBufferAccessor.java`、`SharedBufferNode/Edge/Lockable/EventId/NodeId/DeweyNumber`、`NFA.java`（全文）、`NFAState/ComputationState/State/StateTransition`、`NFACompiler/NFAStateNameHandler`、`CepOperator.java`（全文 1711 行）。

逐项核对结论（零新 P0/P1 发现）：
- **skip 策略 × 引用计数释放**：`prune()` 对每个应剪枝的 partial/completed match 调 `releaseNode(previousBufferEntry, version)`；`releaseNode` 的栈 lockstep 不变式（curNode==null 时同步 pop version）、`releaseOrDetach` 零引用视为已 detach、边 detach 后从 node 移除（每边至多跟进一次，遍历必终止）、重复入栈是有意的多入度偿还——逻辑闭合。与 Flink 上游实现逐分支一致（含 `processMatchesAccordingToSkipStrategy` 的 earliestMatch 排序门、`matchedResult.isEmpty()` 时的 releaseNode、materialize 后 releaseNode）。
- **超时路径**：`timeoutPartialMatches` 对 pending 状态经 potentialMatches → prune 释放（注释自证），非 pending 直接 `releaseNode`；`handleTimeout` 时先 materializeMatch 再释放。无泄漏路径。
- **stop-state 放弃路径**：`doProcess` 中 `shouldDiscardPath` 分支对 statesToRetain 逐个 releaseNode，且有 null previousBufferEntry 守卫（re-added start state）。
- **EventWrapper**：registerEvent 惰性 + close 时 releaseEvent，恰好平衡初始 lock=1。
- **多并行度 keyBy 隔离**：SharedBuffer 全部状态走 keyed state store（按 stream key 隔离）；cache 键 `ScopedId(scope=stream key, id)` 隔离（scoped accessor close 是 no-op、写穿保一致）；timer ledger 按 key 分桶 + watermark drain 逐 key `setCurrentKey`；NFA/条件图/user function 经 `serializationRoundTripCopy` 每 subtask 私有（ShareRef 池有 1024 上限与 typed 失败）。已知边界（RocksDB 组合 typed 拒绝、恢复后 bufferedEvents 从 0 起算、elementQueue 单桶同质性）均为 owner doc 已声明裁定，非新发现。
- `registerEvent` 的 EventId 溢出双守卫（循环内 + 循环外 Integer.MAX_VALUE 检查）正确。
- `drainDueBuckets` 的 dueOnly/limit 语义（OA-4 修复）与 ledger 链式 re-arm（R6 CEP-01）自洽。

检查结论：skip 策略与 SharedBuffer 引用计数在重复匹配、部分匹配放弃、超时三条路径上未发现新的泄漏或过早释放；keyBy 隔离经 provider 序列化复制 + keyed state + scoped cache 三层闭合。本盲区零新发现（既有已知边界均已在 owner doc 声明）。

---

## 盲区 3：FileTwoPhaseCommitSink ATOMIC_MOVE 回退路径

读过：`FileTwoPhaseCommitSink.java`（全文 1114 行）、`TwoPhaseCommitSinkFunction.java`（接口面）、`FileTwoPhaseCommitSinkConnectorFactory.java`。

核对结论（正向确认）：
- saveState-first：temp 写盘 + `forcePath` fsync 先于 checkpoint ACK（R5 CON-04）；commit 时 `forcePath(temp)` 再 rename 再 manifest（manifest temp 也 fsync 后 ATOMIC_MOVE+REPLACE_EXISTING）；目录 fsync best-effort。崩溃窗口闭合正确。
- pre-commit 崩溃（checkpoint durable 后 kill）：恢复载入 pendingCommits（`setPendingCommits` 归一化 LinkedHashMap → FilePendingCommit 并登记 `recoveredEntryKeys`）→ re-commit 命中 manifest 则幂等跳过、final-exists-manifest-missing 则修复 manifest。正确。
- 重放幂等：manifest 已记录 + restored 来源 → skip；fresh-run 碰撞 → typed 拒绝（R6 CON-01 裁定）。正确。
- 并行子任务：路径/manifest key 按子任务后缀隔离；manifest 读改写经 JVM ReentrantLock + OS FileLock 双层有界等待（lock-order JL→FL 固定）。
- 孤儿 temp 清扫（beginTransaction 钩子）白名单保守（manifest + pending 双白名单）。

### [BS-3] ATOMIC_MOVE 无回退且无预检：在不支持原子 rename 的文件系统上每次 commit 必失败并陷入崩溃-重启循环；checkConnection 预检不覆盖该能力
- 文件：
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-connector/src/main/java/io/nop/stream/connector/file/FileTwoPhaseCommitSink.java:543-549`（数据文件）、`:1008-1009`（manifest）、`:910-918`（checkConnection）
- 证据：
  ```java
  try {
      Files.move(tempPath, finalPath, StandardCopyOption.ATOMIC_MOVE);
  } catch (IOException e) {
      throw new StreamException(ERR_STREAM_CHECKPOINT_ERROR, e)
              .param(ARG_EPOCH_ID, checkpointId)
              .param(ARG_DETAIL, "Atomic move failed: " + tempPath + " -> " + finalPath);
  }
  ```
  ```java
  Files.move(tempManifest, finalManifest,
          StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
  ```
- 严重程度：P3（裁定明确「保持 ATOMIC_MOVE、fail-loud」，语义本身正确；风险仅在部署面）
- 现状：`AtomicMoveNotSupportedException`（IOException 子类）无任何回退（ST-7 注释明确拒绝 FileResource.renameTo 包装），pendingCommits 条目保留、下一 epoch 重试同样失败。`checkConnection()` 只做 `beginTransaction()+rollback()`（建目录 + temp 清扫），不探测目标文件系统的 ATOMIC_MOVE 能力。
- 风险：部署在部分网络文件系统/某些对象存储 FUSE 挂载上时，作业首个 checkpoint commit 即 typed 失败 → 任务失败 → 恢复 → 再失败（提交风暴），且 pre-submit 校验（宣称 dry-run 连通性探测）不会提前暴露。失败信息可定位（带 epoch/路径），故为 P3 而非 P2。
- 建议：在 `checkConnection()` 加一次 temp→final 的 ATOMIC_MOVE 试探（fail-fast 于提交前，错误信息带「文件系统不支持原子 rename，请更换输出目录」）；或在 connector 文档能力矩阵显式声明该前提。
- 信心水平：高
- 误报排除：①「是否该加非原子回退」——裁定已否（非原子 rename 在崩溃窗口内会破坏 exactly-once 承诺），本发现只主张把失败左移到预检，不主张回退。②孤儿 final 文件（crash-after-rename-before-manifest 且 epoch 未 durable → 新 run 命中 fresh-run collision typed 报错）同样是有意的 fail-loud（R6 CON-01），且需人工干预的窗口极窄，不单列。
- 复核状态：未复核

---

## 盲区 4：SupervisionLoop 物化点一致性

读过：`SupervisionLoop.java`（全文 1334 行）、`GraphExecutionPlan.java`（InputGate 装配段）、`InputGate.java`（AlignmentMode 定义）、`IMaterializationPoint/InMemoryMaterializationPoint`（接口面）、`RegionDecomposer/Region`（分类面）、`failover-design.md` §引用面。

逐项核对结论（未上升为发现的检查）：
- CC-02/AR-04 四步重放（T1 残量排水 → T3 store 快照 → T3' 二次排水 → T4 单次 attach）+ 身份去重（IdentityHashMap 同实例判定，dual-write 先 store 后 enqueue 的顺序前提有注释锚定）+ 陈旧 barrier 丢弃（id ≤ cut）+ 控制事件保全：exactly-once 论证闭合。
- REG-01 fail-fast（COMPLETED 生产者 × 非物化内部边 × 消费者状态回卷 = 不可恢复数据丢失）先于 rebuild 循环 hoist，region 不会半重启。
- 僵尸任务：`waitForTerminal` 有界预算 + 超时 typed 抛错（不再静默重建第二实例）；cancel 走 signalCancel + interrupt 协作协议。
- 重启计数：per-region in-memory 计数 + 全局 restartCount 兜底，超限 typed 抛出；COMPLETED 任务跳过重提交（finished partition 复用）；`rewireCheckpointPipeline` 去注册旧链 listener/participant + barrier 注入列表 replace（非 append）+ 按 checkpoint plan 定位（非 exec plan）。
- `restoredActiveWindowSnapshot` key rematerialize（窗口侧）与本文件无关，已修。

### [BS-4] 区域重启重建的 InputGate 硬编码 AT_LEAST_ONCE + null EdgeConfig，丢失原门的 barrier alignment / unaligned-checkpoint / flow-control 配置 → 重启顶点的 checkpoint 语义与背压包络静默降级
- 文件：
  - `/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/SupervisionLoop.java:1116-1121`
  - 对照（原装配）：`/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/GraphExecutionPlan.java:682-683`
- 证据：
  ```java
  // SupervisionLoop.rebuildConsumerInputGateWithReplay — 尾部构造
  return new InputGate(newChannels, (EdgeConfig) null,
          InputGate.AlignmentMode.AT_LEAST_ONCE);
  ```
  ```java
  // GraphExecutionPlan（初始装配）— 携带完整对齐/非对齐/超时配置
  return new InputGate(channels, gateConfig, InputGate.alignmentModeFor(barrierAlignment),
          barrierAlignmentTimeout, unalignedCheckpointEnabled, unalignedThreshold);
  ```
- 严重程度：P2
- 现状：初始部署时 InputGate 由 `alignmentModeFor(barrierAlignment)` 决定 STRICT_EXACTLY_ONCE 或 AT_LEAST_ONCE，并携带 barrierAlignmentTimeout、unalignedCheckpointEnabled/Threshold 与逐边收敛校验过的 `EdgeConfig`（queueCapacity/receiveWindow/flowControlPolicy，WI6 多输入一致性门）。SupervisionLoop 重建消费门时把全部四个面硬编码丢弃：对齐模式恒 AT_LEAST_ONCE、EdgeConfig 恒 null（流控/容量回默认）、对齐超时与非对齐 checkpoint 标志恒缺省。
- 风险：①若作业声明了 barrier alignment（exactly-once 一致性切面），重启后的该顶点在后续 checkpoint 上不再对齐 barrier —— 其快照会跨 barrier 混入其他通道的 post-barrier 记录，区域级 exactly-once 语义静默漂移；②流控/容量配置丢失改变重启顶点的背压包络（与 owner doc 的「内存边界由 EdgeConfig 逐边容量承载」契约相抵）。重启是故障路径，观测面弱，漂移难以归因。
- 建议：重建时从 `oldInputGate` 读取原 alignmentMode / EdgeConfig / barrierAlignmentTimeout / unaligned 标志并透传（InputGate 需补 getter，或由 `checkpointConfig`/deploymentPlan 重新解析）。
- 信心水平：中高（构造差异确凿；运行时影响取决于部署是否启用 barrier alignment / 声明 EdgeConfig——未启用时无行为差异）
- 误报排除：①「重启后或许就该 AT_LEAST_ONCE」——代码无裁定注释，且 stale-barrier 丢弃逻辑恰恰为「重建任务参与在途 checkpoint 对齐」设计（appendDrainedElements 保留 live barrier 的注释），与恒 AT_LEAST_ONCE 自相矛盾；②「多通道场景才受影响」——单通道时 alignment 无实效，但 EdgeConfig 丢失与单通道无关；两者合并为一条配置保真缺陷。
- 复核状态：未复核

---

## 盲区 5：format-avro

读过：`AvroWireFormat.java`、`AvroSchemaRegistryClient.java`、`StreamAvroException.java`（全文）。

核对结论（正向确认）：
- 编解码错误路径：magic/schemaId 校验、decode/encode 的 IOException 均包装 typed `StreamAvroException`（带 subject/schemaId 上下文）；registry 请求带 request 级 timeout（10s 缺省），HTTP I/O 在 CHM bin 锁外（get→miss→fetch→putIfAbsent）。
- 负缓存（reader-schema 失败退化为 writer schema）：TTL 窗口内零 registry 调用、窗口边界 WARN 一次、404 subject-missing 采光 carved-out——调用放大与零信号两面均闭合；成功查询清除负缓存条目恢复演进读。
- 资源关闭：client close 幂等（AtomicBoolean + HttpClient.close）；wire-format close 透传。生命周期为文档化调用方义务。

### [BS-5] getLatestSchema 的「latest」reader schema 进程生命周期内永久缓存、无失效机制：运行中的读者永远观察不到 schema 演进
- 文件：`/Users/abc/app/nop-entropy-wt/nop-entropy-master/nop-stream/nop-stream-format-avro/src/main/java/io/nop/stream/format/avro/AvroSchemaRegistryClient.java:192-205`
- 证据：
  ```java
  public CachedSchema getLatestSchema(String subject) {
      CachedSchema cached = latestBySubject.get(subject);
      if (cached != null) {
          return cached;                       // 命中即返回，永不过期
      }
      ... 
      latestBySubject.put(subject, cachedSchema);   // 无 TTL、无版本失效
      schemaByIdCache.put(id, schema);
      return cachedSchema;
  }
  ```
- 严重程度：P2
- 现状：`latestBySubject` 与 `schemaByIdCache` 均为无 TTL 的永久 CHM；负缓存只治理「查询失败」，不治理「查询成功但过期」。`AvroWireFormat.decode` 用该 latest 作为 reader schema 做演进解析。
- 风险：长时运行的流作业（CEP/窗口作业的典型生命周期为数天到数周）在 Producer 注册 v2 schema 后，reader 仍以首查时的 v1 作为 reader schema——writer v2 的新增字段被静默丢弃、类型演进按 v1 解析，直到作业重启才恢复演进。这正是 schema registry 接入要解决的场景（下游不重启消费新版本），当前实现对该场景承诺为空。owner doc/用户指南若声明「latest reader schema 演进兼容」则构成契约缺口。
- 建议：给 `latestBySubject` 加 TTL（复用 readerSchemaFallbackTtl 或独立键），或在 `registerSchema` 成功后失效同 subject 条目（至少覆盖本作业自演进）。
- 信心水平：高
- 误报排除：①「schemaByIdCache 按 id 缓存是正确的」——id 寻址内容不可变，该缓存无问题；缺陷仅在 subject→latest 映射。②「每条记录查 latest 太贵所以缓存」——是的，但缺省 TTL=30s 的负缓存模式证明作者接受按 TTL 探测的代价，latest 正缓存套同一 TTL 即可，不与性能裁决冲突。
- 复核状态：未复核

### [BS-6] avro 次要面：subject 未做 URL 编码、404 判定靠异常消息字符串匹配、getLatestSchema 对缺 id 响应裸 NPE、宿主 close 链（WI18）仍未接线
- 文件：`AvroSchemaRegistryClient.java:163,197,208,246`；`AvroWireFormat.java:176-179`；两文件类注释（W-03/WI18）
- 证据：
  ```java
  .uri(URI.create(baseUrl + "/subjects/" + subject + "/versions"))   // subject 未 encode
  ...
  private static boolean isSubjectMissing(StreamAvroException e) {
      String message = e.getMessage();
      return message != null && message.contains("HTTP 404");         // 字符串匹配消息
  }
  ...
  int id = ((Number) resp.get("id")).intValue();                      // 缺键 → 裸 NPE
  ```
- 严重程度：P3
- 现状/风险：①Confluent subject 合法字符有限（`[.\-]`），含 `/` 或空格的 subject 会构造出错误 URI（typed 失败，可定位）；②`readJsonResponse` 改动消息文案即静默破坏 404 carved-out（退化为 WARN 通道，非正确性问题）；③registry 返回异常 body 时 NPE 丢失 typed 上下文；④`AvroWireFormat.avroSerializer/avroDeserializer` 的 close 责任仍由「装配方」手工承担（WI18 未落地），当前若无任何 host 调 close，则 HttpClient selector 线程在作业停止后泄漏。
- 建议：subject 走 URI encode；404 判定改为携带结构化状态码字段；`resp.get("id")` 缺失时抛 StreamAvroException；WI18 落地 host close 链。
- 信心水平：高（均为代码事实）
- 误报排除：「host 泄漏是否已在别处接线」——检索 nop-stream 内 `AvroWireFormat.close`/`avroDeserializer` 消费点，无生产接线（类注释自证 WI18 待落地）。
- 复核状态：未复核

---

## 盲区覆盖自评

| 盲区 | 覆盖度 | 新发现 |
|---|---|---|
| 1 窗口合并 | WindowOperator 全文逐行 + 合并/触发/迟到/maxDelay/生命周期事件/恢复面全查；serde 侧下沉到 MemoryStateSerDe/ContainerValueCodec/平台 JSON 门 | BS-1 (P1), BS-2 (P2) |
| 2 CEP skip+SharedBuffer | 全部策略子类 + SharedBuffer/Accessor + NFA 全文 + CepOperator 全文；释放路径 6 条逐一推演 | 零新发现（既有边界均为已声明裁定） |
| 3 File 2PC | FileTwoPhaseCommitSink 全文（含锁协议/清扫/manifest escape） | BS-3 (P3) |
| 4 SupervisionLoop | 全文 + InputGate/GraphExecutionPlan 装配对照 | BS-4 (P2) |
| 5 format-avro | 两主类全文 | BS-5 (P2), BS-6 (P3) |

局限：BS-1/BS-4 为静态推演结论（未跑运行时验证/未写回归测试；本审计不修改代码）；BS-4 的运行时影响面依赖部署配置（barrier alignment / EdgeConfig 是否启用）。未覆盖剩余面：OverWindowOperator、connector 族其余 sink、runtime checkpoint coordinator 细节（属上一轮已覆盖范围）。
