# 并发·异步·资源专项审计（C1–C10）

- 审计日期: 2026-12-01（盲审，仅 live code）
- 审计方式: 独立子代理，C1-C10 维度适配执行；复核状态见 summary.md
- 范围: core 执行引擎热路径（InputGate/TaskMailbox/CheckpointBarrierTracker/ResultPartition/RecordWriter/ProcessingTimeServiceDriver/StreamTaskInvokable）、runtime（CheckpointCoordinator/JobCoordinator/GraphModelCheckpointExecutor/TaskManager/SupervisionLoop）、rocksdb、connector-jdbc

**总体结论**: 热路径已被多轮审计硬化（大量 CRA 8.41–8.44 加固注释与守卫），绝大多数 C 类缺陷已修复；本轮残留发现集中在**时钟源选择**（2 项）、**abort/emit 竞态窗口**（1 项）、**shutdown 非同步**（1 项）及若干资源治理残留。

## 第 1 轮（初审）

### [C6-001] barrier 对齐超时/unaligned 逃逸阈值使用墙钟，NTP 跳变可误杀任务或延迟逃逸

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/InputGate.java:890-923`（checkAlignmentElapsed）、`:724-735`；时间源 `nop-kernel/nop-api-core/.../time/CoreMetrics.java:23-24`（`System.currentTimeMillis()`）
- **证据片段**:
  ```java
  long elapsed = CoreMetrics.currentTimeMillis() - oldest.startTime;
  if (unalignedCheckpointEnabled && degradable && elapsed > unalignedThreshold) {
      return Optional.of(switchToUnalignedAndEmit(oldest));
  }
  if (elapsed > barrierAlignmentTimeout) {
      throw new StreamException(ERR_STREAM_BARRIER_ALIGNMENT_TIMEOUT)...
  ```
- **严重程度**: P2
- **现状**: 对齐耗时、unaligned 逃逸阈值（默认 1s）、fail-fast 超时（默认 30s）、idle-return 阈值全部基于墙钟；同文件 C8 相关路径正确使用了 `System.nanoTime()`。
- **风险**: 墙钟向前跳（NTP 步进、VM 挂起恢复）一次跳过 30s 即误判健康任务对齐超时，触发不必要的 region restart；向后跳变使 unaligned 逃逸与 idle-return 无限延迟。CheckpointCoordinator.scheduleTimeout 同根因。
- **建议**: 对齐/空闲判定改单调时钟（nanoTime 存 startTime）；至少对 ALIGNMENT_TIMEOUT 增加"时钟跳变护栏"（与 nanoTime 复核不一致时重置 startTime 而非抛出）。
- **信心水平**: 高
- **误报排除**: 对齐 elapsed 是纯相对时长测量，无语义要求跟随日历时间；同文件热路径已用 nanoTime，属遗漏而非设计取舍。调用线程为任务线程自身，纯时钟源选错。
- **复核状态**: 未复核

### [C6-002] 任务 liveness 心跳时间戳注释声称"monotonic"实为墙钟，协调端可因时钟跳变误判任务僵死

- **文件**: `nop-stream/nop-stream-core/.../execution/task/StreamTaskInvokable.java:131, 148, 605-640`；读取方 `TaskManager.heartbeat()`（runtime/taskmanager/TaskManager.java:463-567）→ JobCoordinator taskTimeoutMs 路径
- **证据片段**:
  ```java
   * only ever assigned monotonically non-decreasing values.
   */
  private volatile long lastProgressTime = CoreMetrics.currentTimeMillis();
  public void markProgress() { this.lastProgressTime = CoreMetrics.currentTimeMillis(); }
  ```
- **严重程度**: P2
- **现状**: 任务线程写（volatile 正确）、TM 心跳线程读并上报，协调器用墙钟 clock 与 taskTimeoutMs 比较，超时判定僵死并触发恢复。
- **风险**: 墙钟向前跳 > taskTimeoutMs 时，每毫秒都在 markActivity 的健康任务瞬间被判僵死，触发整组 region restart（生产事故级误杀）；向后跳变延迟真实僵死检测。注释"never decreases"依赖墙钟本身，不成立。
- **建议**: liveness 改单调 nanoTime（或心跳携带单调 age）；协调端检测到墙钟回退时重置所有 liveness 基线。
- **信心水平**: 高
- **误报排除**: 读写确为两个线程；markActivity 的全部意义就是僵死检测，墙钟跳变使其双向失效，破坏设计目标。
- **复核状态**: 未复核

### [C1-003] InputGate 已中止 epoch 的 barrier 仍可在 abort 检查与 emit 之间的窗口被发出（check-then-act 竞态）

- **文件**: `nop-stream/nop-stream-core/.../execution/InputGate.java:842-854`（emitPendingBarriers）、`:1217-1236`（emitCompletedAlignment）、`:1287-1297`（abortBarrierAlignment）
- **证据片段**:
  ```java
  // task thread:
  BarrierAlignment pending = pendingBarrierEmissions.pollFirst();
  if (abortedBarriers.contains(pending.checkpointId)) { ... continue; }
  return emitCompletedAlignment(pending);
  // abort handler thread (并发):
  abortedBarriers.add(checkpointId);
  BarrierAlignment removed = inFlightAlignments.remove(checkpointId);
  ```
- **严重程度**: P2
- **现状**: abort 由 checkpoint 超时/降级线程调用，任务线程同时在 read() 循环中执行 contains 检查后返回 barrier；check-then-act 无原子性。
- **风险**: 窗口内刚被 abort 的 epoch 的 barrier 仍被发出，下游执行一次完整 O(snapshot) 工作量并将 ACK 回传给已删除该 pending 的 coordinator（"unknown checkpoint" WARN 分支丢弃）。数据不损坏，但浪费且增加状态机混淆面。
- **建议**: emitCompletedAlignment 返回前二次校验 abortedBarriers；或 abort 只标记、发射路径惰性 reap。
- **信心水平**: 高（竞态确凿）/ 影响中等
- **误报排除**: ConcurrentHashMap 只解决元素级原子性，不提供 check-then-act 复合原子性；两条调用线程的并发关系在代码注释中明确记录。
- **复核状态**: 未复核

### [C2-004] CheckpointBarrierTracker 无 abortCallback 构造路径下，operator snapshot 失败被静默吞掉，checkpoint 挂到超时

- **文件**: `nop-stream/nop-stream-core/.../execution/CheckpointBarrierTracker.java:62-67, 76-87, 214-236, 322-336`
- **证据片段**:
  ```java
   * Nullable for back-compat with test constructors that do not inject an abort sink.
   */
  private final CheckpointFailureListener abortCallback;
  // abortCallback == null 且 snapshot.hasError(): callbackToFire 保持 null,
  // snapshot 不投递、abort 不上报 → 仅 LOG.error 于 acknowledgeOperator
  ```
- **严重程度**: P2（生产路径已注入时降为 P3）
- **现状**: 遗留构造器（completionCallback 无 abort 通道）下，失败的 ACK 既不完成 epoch 也不中止 epoch——inFlight 条目保留，只能等 checkpointTimeout（默认 600s）后超时 abort。
- **风险**: 使用遗留构造器的集成路径把"立即失败"退化为"最长 10 分钟静默阻塞"，期间 maxConcurrent=1 卡死后续所有 checkpoint，DRAIN/SAVEPOINT bounded 等待全部超时。
- **建议**: abortCallback == null 且 abortError != null 时至少把该 epoch 从 inFlight 移除；或让遗留构造器 fail-fast 拒绝用于带 checkpoint 的执行。
- **信心水平**: 高
- **误报排除**: LOG.error 不改变状态机——epoch 既不终止也不通知 coordinator，属 C2 典型"异常被吞、future 永不完成"。
- **复核状态**: 未复核

### [C9-005] CheckpointCoordinator.shutdown() 非同步，可与完成路径并发产生对同一 epoch 的双重 finishCommit（true/false 各一次）

- **文件**: `nop-stream/nop-stream-runtime/.../checkpoint/CheckpointCoordinator.java:2075-2159`（shutdown）、`:1217-1240`、`:1496-1560`
- **证据片段**:
  ```java
  public void shutdown() {          // 注意：非 synchronized
      fe.shutdown(); ... awaitTermination(5000ms) ...
      for (PendingCheckpoint pending : pendingCheckpoints.values()) {
          notifyParticipantsFinishCommit(checkpointId, false);  // 内联在调用线程执行
  ```
- **严重程度**: P2
- **现状**: shutdown 由外部线程调用不持 monitor；先关 commitFanoutExecutor（5s 宽限）再内联对 pendingCheckpoints 执行 success=false 通知。若某 epoch 恰在关停窗口内完成持久化，成功 fan-out 任务可能在宽限窗口内执行，而 shutdown 尾部循环再次以 false 通知同一 epoch。
- **风险**: participant 先收 finishCommit(true) 再收 finishCommit(false)——对 JDBC/file sink 因 ledger/幂等可收敛，但 CheckpointParticipant 是开放接口，非幂等自定义 participant 会经历 commit 后 abort 的反向序列；checkpointSuccessMap 终端标记两条路径竞争移除。
- **建议**: shutdown() 声明为 synchronized；内联 notify 前对每个 pending 重查 future.isDone() 跳过已完成 epoch。
- **信心水平**: 高（竞态窗口确凿）/ 触发概率低
- **误报排除**: notifyParticipantsFinishCommit 的 javadoc 契约声明 success 是终态指令，同一 id 收到相反指令即违反契约；内置 sink 幂等只是恰好自愈的特例。三方线程并发（shutdown hook / persist executor / fanout）证据确凿。
- **复核状态**: 未复核

### [C4-006] unaligned 逃逸携带全量 in-flight ChannelState，受 maxConcurrent 间接约束而无独立水位

- **文件**: `nop-stream/nop-stream-core/.../execution/InputGate.java:942-990`（switchToUnalignedAndEmit）、`:232-238`
- **证据片段**:
  ```java
  ChannelState channelState = new ChannelState();
  ...
  java.util.List<StreamElement> captured = channels.get(i).captureInFlightData(received);
  if (captured != null && !captured.isEmpty()) channelState.putRecords(i, captured);
  this.pendingChannelState = channelState;
  ```
- **严重程度**: P3
- **现状**: unaligned 逃逸把每个 channel 整队内容（容量 1024 × channel 数）抽到 ChannelState 持久化。门级有单 in-flight 约束，快照条目受 maxConcurrentCheckpoints 上界，总量有界。
- **风险**: 持续背压 + 每周期逃逸时，每个 pending epoch 持有 O(channels × capacity) 堆引用；大 payload 下可达数十 MB/epoch，持久化后进入保留集。
- **建议**: captureInFlightData 增加条目/字节数上限，超限 fail-fast。
- **信心水平**: 高 / OOM 概率中低
- **误报排除**: ResultPartition 队列有界，但 unaligned 捕获是唯一把有界队列内容整体搬到 checkpoint 保留期生命周期的路径——有界性不传递给 ChannelState；设计固有语义但缺配套水位声明。
- **复核状态**: 未复核

### [C1-007] Micrometer 刮取线程读取任务线程非同步写的 channelIdle 布尔数组（gauge 陈旧读）

- **文件**: `nop-stream/nop-stream-core/.../metrics/MicrometerStreamTaskMetrics.java:248-260`；写方 `InputGate.java:207, 666-671, 1343-1368`
- **证据片段**:
  ```java
  private final boolean[] channelIdle;   // task thread 写，无同步
  // metrics scraping thread: gate.getCurrentWatermark(); 读 channelIdle[i]
  ```
- **严重程度**: P3
- **现状**: currentWatermarks 用 AtomicLongArray（已裁定撕裂面），同语义 channelIdle 是普通 boolean[]。仅影响 gauge 正确性，功能路径调用方在任务线程内。
- **风险**: 一旦未来有人把 gauge 读结果用于控制面（按 lag 触发自动处理），非同步读从良性变缺陷。
- **建议**: 改 AtomicIntegerArray 位掩码，或字段注释登记"gauge-only 陈旧"口径。
- **信心水平**: 高 / 影响低
- **误报排除**: 登记理由是 getCurrentWatermark 为功能与观测共用入口，需防止演化。
- **复核状态**: 未复核

### [C3-008] JdbcEpochLedgerCleaner 每个 sink 副本各起一条调度链，对同一 ledger 表的清理并发无协调

- **文件**: `nop-stream/nop-stream-connector-jdbc/.../JdbcTwoPhaseCommitSink.java:542-608`
- **证据片段**:
  ```java
  private void startLedgerRetentionCleaner() {
      if (ledgerCleaner != null) return;
      synchronized (this) { if (ledgerCleaner != null) return;
          JdbcEpochLedgerCleaner cleaner = JdbcEpochLedgerCleaner.forConfig(...);
          cleaner.start();   // 每个 sink 实例一条
  ```
- **严重程度**: P3
- **现状**: 同步块只保证单实例内不重复；P 并行度 × K sink 分支 = P×K 个并发 DELETE 扫描同一张 stream_epoch_ledger_v2 表。
- **风险**: 行锁竞争/死锁面、DB 周期性尖峰；清理随并行度线性放大。功能正确性不受影响（删除幂等）。
- **建议**: 清理器按 (querySpace, ledgerTableName) 进程级去重，或仅 subtaskIndex==0 启动。
- **信心水平**: 高
- **误报排除**: 锁对象粒度与共享资源（同一张物理表）粒度不一致，共享性在构造参数可见。
- **复核状态**: 未复核

### [C9-009]（正向确认）barrier 对齐/ACK/两阶段提交主链未发现 P0/P1 竞态

- **文件**: CheckpointCoordinator.java:771-800, 810-813；PendingCheckpoint.java:83；InputGate.java:1085-1166；TaskMailbox.java:95-111；StreamTaskInvokable.java:1137-1196；JdbcTwoPhaseCommitSink.java:833-912；RocksDBKeyedStateBackend.java:1374-1463
- **要点**: ACK 侧 duplicate/stale/over-ack 三重守卫 + per-operator 去重；pending 状态机 CAS 化且完成/失败/中止 fan-out 均下放 commitFanout 执行器（monitor 外 I/O）；TaskMailbox poll→sync 复检消除丢通知窗口；背压链完整（有界队列 + 全局许可，BLOCKING_QUEUE 强制）；RocksDB native handle 全路径关闭。经全量阅读核查成立。

### [C10-010] 并发回归测试保护力：快照/ACK/执行器饱和面有红钉测试，跨线程 abort 竞态与时钟跳变面保护薄弱

- **文件**: CheckpointCoordinator.java:352-356（A2 钉）、:262-266（S1 seam）；InputGate.java:1287 abort 竞态仅协议描述、无回归钉
- **严重程度**: P2（保护缺口）
- **现状**: 强保护——A2 有界生命周期钉、S1 饱和 seam、W-13 日志窗口钉、2PC ledger 隔离、虚拟时钟 seam 均有定向测试。弱保护——C1-003（abort vs emit）、C6-001/002（墙钟跳变）为时序/时钟敏感缺陷，未见能在时钟注入或线程交错下失败的测试。
- **风险**: 这三类缺陷在重构（改锁粒度、换时间源）时最易回归且无红灯。
- **建议**: 为 C1-003 补"abort 与 emit 并发"stress 钉（CountDownLatch 交错）；为 C6-001/002 用可跳变 clock seam 做回归钉。
- **信心水平**: 中高
- **误报排除**: "注释提到测试"≠覆盖到竞态窗口；A2/S1/W-13 钉的缺陷形态与 C1-003 窗口不同。

## 最终保留项

| 编号 | 严重程度 | 文件 | 摘要 |
|---|---|---|---|
| C6-001 | P2 | InputGate.java:890 | 对齐超时/逃逸阈值用墙钟 |
| C6-002 | P2 | StreamTaskInvokable.java:131 | liveness 心跳用墙钟，注释虚称 monotonic |
| C1-003 | P2 | InputGate.java:842 | abort 检查与 emit 间 check-then-act 窗口 |
| C2-004 | P2 | CheckpointBarrierTracker.java:62 | 遗留构造器无 abort 通道，snapshot 失败挂 600s |
| C9-005 | P2 | CheckpointCoordinator.java:2075 | shutdown 非同步，双重 finishCommit 竞态 |
| C4-006 | P3 | InputGate.java:942 | unaligned ChannelState 无独立水位 |
| C1-007 | P3 | MicrometerStreamTaskMetrics.java:248 | channelIdle 非同步跨线程读 |
| C3-008 | P3 | JdbcTwoPhaseCommitSink.java:542 | ledger cleaner 每副本一条 |
| C10-010 | P2 | （测试面） | abort/时钟敏感缺陷无回归钉 |
