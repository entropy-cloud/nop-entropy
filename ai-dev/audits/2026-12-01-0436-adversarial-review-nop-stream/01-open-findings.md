# 开放式对抗审查：nop-stream（2026-12-01）

- 审计日期: 2026-12-01（发现导向，独立子代理，非固定维度清单）
- 审计方式: 静态代码 + 跨文件调用链分析，全部发现附 file:line 证据；复核状态见 `../2026-12-01-0436-deep-audit-nop-stream-full/summary.md`
- 视角使用: model attacker、10x-scale operator、failure-path detective、doc-vs-reality、cross-boundary、pattern hunt

**严重程度分布**: P0×8（AR-1~8）、P1×4（AR-9~12）、P2×1（AR-13，多项聚合）。最严重的 P0 几乎全部出现在**跨模块/跨角色接线缝隙**上——"每块零件都绿、拼起来即崩"。

---

### [AR-1] Unaligned Checkpoint 破坏性清空在线输入队列导致常态静默丢数据、滞后 Barrier 死锁与恢复重复

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/InputGate.java:952-990, 1085-1166`；`InputChannel.java:129-131`；`nop-stream-runtime/.../transport/RemoteInputChannel.java:303-315`；`StreamTaskInvokable.java:1231-1254`
- **证据片段**:
  ```java
  // InputGate.java:952-983
  ChannelState channelState = new ChannelState();
  for (int i = 0; i < channels.size(); i++) {
      boolean received = align.receivedChannels.contains(i);
      java.util.List<StreamElement> captured = channels.get(i).captureInFlightData(received);
      if (captured != null && !captured.isEmpty()) channelState.putRecords(i, captured);
  }
  this.pendingChannelState = channelState;
  inFlightAlignments.remove(align.checkpointId);
  // InputChannel.java:129-131 — queue.poll() 破坏性移除
  ```
- **严重程度**: P0
- **现状**: unaligned 切换三重缺陷：(1) `captureInFlightData` 将实时队列在途元素**永久移除**仅塞入快照，从不放回处理；(2) `inFlightAlignments.remove` 后未到达通道的 `lastAcceptedBarrierIds[c]` 未推进，滞后 barrier 会为已发射 epoch 重建对齐并永久阻塞；(3) `captureInFlightData(boolean barrierReceived)` 忽略参数，已对齐通道的 post-barrier 记录也被抓入快照。
- **风险**: 无故障常态下静默丢数（记录/Watermark/后续 Barrier 被吞）；滞后通道必现对齐死锁直至 `ERR_STREAM_BARRIER_ALIGNMENT_TIMEOUT`；恢复期重复处理破坏 exactly-once。
- **建议**: unaligned 快照改只读复制（peek/copy）；仅对未对齐通道捕获 pre-barrier 记录；切换时推进未到达通道的 `lastAcceptedBarrierIds` 或登记 completedUnalignedBarriers 集合保证滞后 barrier 幂等丢弃。
- **信心水平**: 确定
- **发现来源视角**: two-subsystems-breaking-each-other + failure-path detective
- **复核状态**: 未复核

### [AR-2] TaskManager 进程级单一 `currentFencingEpoch` 且控制面 RPC 缺失 `jobId`，多作业托管下跨作业误提交 2PC 与互相强杀

- **文件**: `nop-stream-runtime/.../rpc/IStreamTaskRpcService.java:75, 99, 159`；`taskmanager/TaskManager.java:1181-1185, 1247-1264, 1315-1336`；`ops/OpsJobManager.java:192-215`
- **证据片段**:
  ```java
  void triggerCheckpoint(CheckpointBarrier barrier, long fencingEpoch);  // 无 jobId
  public void updateFencingToken(long fencingEpoch) {
      long current = currentFencingEpoch.get();
      if (fencingEpoch < current) throw ...;
      long oldEpoch = currentFencingEpoch.getAndSet(fencingEpoch);   // 非原子 get+getAndSet
      runningTasks.entrySet().removeIf(entry -> {
          if (entry.getValue().getFencingEpoch() == oldEpoch) { ... cancel(); }
  ```
- **严重程度**: P0
- **现状**: OpsJobManager/REST 明确支持多作业共享 TM 集群，但 TM 只有单个全局 epoch；三个控制面 RPC 均不带 jobId；`updateFencingToken` 非原子且仅取消 `== oldEpoch`。
- **风险**: Job A 的 `notifyCheckpointComplete` 触发 Job B 的 2PC `finishCommit`（提前提交外部事务）；epoch 推进取消 Job B 健康任务、后续 RPC 全部 FENCING_TOKEN_MISMATCH；并发 updateFencingToken 可把 epoch 从 5 回滚为 3。
- **建议**: RPC 按 jobId 分域；TM 改 `ConcurrentHashMap<String, AtomicLong>`；`accumulateAndGet` CAS 保证严格单调；取消 `< newEpoch` 的同作业任务。
- **信心水平**: 确定
- **发现来源视角**: cross-boundary (TM ↔ JobCoordinator ↔ OpsJobManager)
- **复核状态**: 未复核

### [AR-3] RocksDB 状态后端在并行、多算子与分布式部署中全面不可用：共享 dbPath 锁冲突、远程部署静默退回内存后端、默认增量快照无 ISegmentStore 接线

- **文件**: `nop-stream-rocksdb/.../RocksDBStateBackend.java:41, 112-119`；`RocksDBKeyedStateBackend.java:126, 318, 1279-1285`；`runtime/deploy/RemoteTaskDeploySupport.java:387-399`；`runtime/execution/TaskCheckpointWiring.java:185-188`
- **证据片段**:
  ```java
  // RocksDBStateBackend.createKeyedStateBackend — SPI 不接收 TaskLocation/vertexId/subtaskIndex
  new RocksDBKeyedStateBackend<>(dbPath, keyType, maxParallelism, optionConfig);
  // RemoteTaskDeploySupport:387 — 远程 TM 强制 MemoryStateBackend
  IStateBackend backend = maxParallelism >= 1
          ? new MemoryStateBackend(maxParallelism) : new MemoryStateBackend();
  // RocksDBKeyedStateBackend:126 — 默认 incrementalCheckpointEnabled = true，但生产链路 setSegmentStore 调用点为 0
  ```
- **严重程度**: P0
- **现状**: (1) parallelism>1 或第二个 keyed 算子共用相同 dbPath 打开 RocksDB → LOCK 冲突崩溃；(2) 分布式部署不传递 CheckpointConfig.getStateBackend()，硬编码 MemoryStateBackend；(3) 增量快照默认开但 ISegmentStore 生产接线 0 处——restoreIncremental 必抛，或被压回全量 JSON 扫描（受 snapshotMaterializeMaxEntries 限制大状态必失败）。
- **风险**: RocksDB 在真实生产拓扑中三层叠加不可用/大状态作业 TM 堆 OOM/checkpoint 失败。
- **建议**: SPI 扩展接收 TaskLocation 派生独立目录 `<dbPath>/<jobId>/<vertexId>/op-<idx>/subtask-<n>`；状态后端配置纳入 TaskDeploymentDescriptor；统一装配 ISegmentStore，未配置时启动期 fail-fast。
- **信心水平**: 确定
- **发现来源视角**: 10x-scale operator + doc-vs-reality + cross-boundary
- **复核状态**: 未复核

### [AR-4] StreamSqlCompiler / SqlScalarXplPrinter 三重编译缺陷：`return import` 非法语法、JOIN WHERE 恒失败、3^N 代码膨胀致编译期 OOM

- **文件**: `nop-stream-sql/.../compile/StreamSqlCompiler.java:428-435, 757-779, 1098-1112, 1152-1196`；`SqlScalarXplPrinter.java:211-242, 244-305`
- **证据片段**:
  ```java
  // 429-434 — printWhere 返回 "import ...;\n<expr>"，调用处拼 "return " + filter + ";"
  filterNode.appendChild(textNode(loc(...), "source", "return " + filter + ";"));
  // 774-779 — joinWhere 用哑 scope "__none_l__"/"__none_r__"，丢弃 requiredImports
  // SqlScalarXplPrinter.printAnd/printOr — 左右子树各展开 3 次（3^N 指数爆炸）
  ```
- **严重程度**: P0
- **现状**: (1) 含 CAST/CASE/UDF 的 WHERE/HAVING 生成 `return import ...` 非法 XLang；(2) 任何含列引用的 JOIN + WHERE 无法编译（哑 scope 双向报错）；(3) printAnd/printOr 3 次、printBinary 2 次、printCase 4 次、printBetween 12-24 次重复展开——15 个 AND 条件（<200 字节）展开 3^14≈478 万次、生成 >500MB XPL 文本瞬间 OOM；同一子表达式被重复求值百万次。
- **风险**: SQL 主链路确定性失效 + 编译期 DoS。
- **建议**: prependImports 内封装 return 语句；joinWhere 接收真实 SideRef；三值逻辑/空安全算术改静态辅助方法（SqlThreeValuedOps）或 let 绑定，生成规模 O(AST 节点数)、每子表达式严格求值一次。
- **信心水平**: 确定
- **发现来源视角**: model attacker + cross-boundary
- **复核状态**: 未复核

### [AR-5] PollingJdbcMessageService：未过滤 ObjectInputStream 反序列化 RCE、跨 JVM backlog() 永久死锁背压门控、并发写 MVCC 空洞丢消息

- **文件**: `nop-stream-runtime/.../launch/PollingJdbcMessageService.java:340-395, 422-435, 598-606, 732-810`；`transport/RemoteResultPartition.java:174-227`；`nop-stream-core/.../typeutils/StreamDeserializationFilter.java:54-59, 103-118`
- **证据片段**:
  ```java
  // backlog — 生产者 JVM 本地无订阅，cursor 恒 0 → 统计全生命周期历史总行数
  List<Subscription> subs = subscriptions.get(topic);
  long cursor = position == null ? 0L : position;
  // javaDeserialize — 无任何 JEP 290 ObjectInputFilter
  ObjectInputStream ois = new ObjectInputStream(bais);
  return ois.readObject();
  // StreamDeserializationFilter 自身把裸 "[" 放入 BASELINE_PREFIXES，depth/arrayLength/references 全放行
  ```
- **严重程度**: P0
- **现状**: JobCoordinatorMain:134 / TaskManagerMain:104 生产入口均直接使用该服务。(1) 裸 readObject：任何能写共享 `nop_stream_msg_queue` 表的主体可注入 gadget 链 RCE；(2) 跨 JVM 时生产者 cursor=0，累计发送量达到 backlog.limit 后即使下游零延迟也永久 SEND_GATE_TIMEOUT 死循环；retention 按本地游标提前删除其他 JVM 未消费行；(3) 多 TM 并发写时 AUTO_INCREMENT 空洞跳读永久丢消息（ACK/状态报告无声丢失）。
- **风险**: 共享 DB 信任边界 RCE + 多 JVM 部署背压死锁 + 消息丢失。
- **建议**: 启用严格 JEP 290 白名单（修 StreamDeserializationFilter 的裸 "["、加 depth/array/refs 上限）；消费游标持久化到 DB 使 backlog/retention 基于全局最小位点；改事务可见性安全协议（consumed 标志 / SKIP LOCKED）。
- **信心水平**: 确定
- **发现来源视角**: model attacker + 10x-scale operator + cross-boundary
- **复核状态**: 未复核

### [AR-6] RescaleStateAssembler 缩容时静默丢弃被裁减 subtask 的全部 OperatorState（2PC 未提交批次、Kafka/CDC 位点、FLIP-27 splits）

- **文件**: `nop-stream-runtime/.../execution/RescaleStateAssembler.java:152-200, 248-257`；`nop-stream-core/.../operators/windowing/WindowOperator.java:876-881`
- **证据片段**:
  ```java
  if (newParallelism < oldParallelism) {
      for (...) { if (isPerKeyAuxiliaryOperatorState(key)) throw ...; }  // 且漏了 "active-windows"
      return; // 放行所有非辅助 operator state！
  }
  // buildRescaledTaskState — 仅 1:1 复制 taskIndex < newParallelism 的旧 subtask
  ```
- **严重程度**: P0
- **现状**: 扩容方向 fail-fast 拒绝任何非空 operatorStates；缩容方向只拦辅助状态白名单（还漏 `"active-windows"`），`taskIndex >= newParallelism` 的旧 subtask operatorStates 既不合并也不拒绝。
- **风险**: 并行度 4→2 缩容时 2PC pending-commits 静默丢弃（违反 exactly-once）；Kafka/CDC 位点丢失 → 重复读或丢数；窗口算子绕过拦截门。
- **建议**: 实现真正 OperatorState 重分布前，缩容对不可 1:1 映射的非空 operatorStates 与扩容一样 fail-fast；`"active-windows"` 纳入拦截集。
- **信心水平**: 确定
- **发现来源视角**: two-subsystems-breaking-each-other (rescale vs 2PC/source state)
- **复核状态**: 未复核

### [AR-7] FLIP-27 SourceReaderOperator 在 4 个引擎边界分叉 + OperatorChain.finish() 与 MAX_WATERMARK 顺序倒置，有界流尾部窗口结果丢失

- **文件**: `nop-stream-core/.../task/StreamTaskInvokable.java:473-492, 914-936, 1083-1102`；`jobgraph/OperatorChain.java:145-163`；`connector-batch/.../BatchConsumerSinkFunction.java:133-147`；`runtime/checkpoint/CheckpointPlanBuilder.java:166-176`；`runtime/execution/GraphModelCheckpointExecutor.java:982-1018`
- **证据片段**:
  ```java
  if (sourceError == null) { operatorChain.finish(); }          // 先 finish（tail-to-head，先刷 Sink！）
  if (head instanceof StreamSourceOperator) {                   // 后发 MAX_WATERMARK；且遗漏 SourceReaderOperator
      ((StreamSourceOperator<?>) head).processWatermark(Watermark.MAX_WATERMARK);
  }
  // OperatorChain.finish(): for (int i = operators.size() - 1; i >= 0; i--) finish();
  ```
- **严重程度**: P0
- **现状**: (1) `instanceof StreamSourceOperator` 硬编码遗漏无继承关系的 `SourceReaderOperator`——不发 MAX_WATERMARK、不注入 progressMarker、不录入 CheckpointPlan.sourceTasks、SKIP_GAP 静默失效；(2) EOS 顺序倒置：tail-to-head finish 先置链尾 Sink `flushed=true`，随后 MAX_WATERMARK 触发的尾部窗口结果写入 Sink 缓冲后在 close() 中被永久丢弃。
- **风险**: 有界流（FileSource/BatchLoaderSource）最后一个窗口聚合结果静默丢弃；带缓冲 Sink 的尾部数据丢失。
- **建议**: 引入统一 `SourceHeadOperator` 接口替代散落 instanceof；先发 MAX_WATERMARK 再 head-to-tail finish。
- **信心水平**: 确定
- **发现来源视角**: pattern hunt + failure-path detective
- **复核状态**: 未复核

### [AR-8] KafkaTwoPhaseCommitSink：异步 send 异常在 flush 中静默吞没、跳过 isFencedEpoch 栅栏、recover 未重建毒化 Producer

- **文件**: `nop-stream-connector-kafka/.../KafkaTwoPhaseCommitSink.java:315-361, 380-386, 417-427`；`nop-stream-core/.../sink/TwoPhaseCommitSinkFunction.java:54-60`
- **证据片段**:
  ```java
  producer.send(new ProducerRecord<>(topic, key, bytes)); // 无 Callback，丢弃 Future
  public void preCommit(long checkpointId) { if (producer != null) producer.flush(); } // flush 不抛异步异常
  public void saveState(long epochId) { ... producer.commitTransaction(); ... }        // 未校验 isFencedEpoch
  public void recover(long checkpointId) { rollback(); transactionOpen = false; beginTransaction(); } // 未 close/null producer
  ```
- **严重程度**: P0
- **现状**: (1) 异步发送失败（鉴权/超限/超时）时 flush 正常返回、事务照常提交——STRICT_EXACTLY_ONCE 静默丢消息；(2) saveState 不查 `isFencedEpoch`（JDBC/File sink 有此栅栏），原地恢复后旧 epoch barrier 提前提交新数据；commitTransaction 成功但 beginTransaction 抛异常时 committedHighWater 不推进；(3) recover() 与 javadoc 矛盾，毒化 Producer 继续被操作无法自愈。
- **风险**: Kafka exactly-once 链路三处一致性缺口。
- **建议**: send(record, callback) 记录首个异步异常并在入口重抛；saveState 首部 isFencedEpoch 检查；recover 先 close 重建 producer。
- **信心水平**: 确定
- **发现来源视角**: failure-path detective + doc-vs-reality
- **复核状态**: 未复核

### [AR-9] JobCoordinator 终止/失败状态机：DRAIN 空壳（truncateForDrain 零调用）、DRAIN/SUSPEND 后 JobStatus 仍 RUNNING、failJob 泄漏线程池与选主监听

- **文件**: `nop-stream-runtime/.../coordinator/JobCoordinator.java:768-827, 875-907, 2574-2702`；`protocol/JobStatus.java:29-38`；`nop-stream-core/.../connector/DrainableSource.java:15-17`
- **证据片段**:
  ```java
  private void terminateDrain() { terminateWithTerminalSavepoint("DRAIN", ...); }
  private void terminateSuspend() { terminateWithTerminalSavepoint("SUSPEND", ...); } // 逻辑完全一致
  } catch (InterruptedException e) { Thread.currentThread().interrupt(); LOG.warn(...); }
  // 直接贯穿到 health.onFinished(mode) + stop()！
  ```
- **严重程度**: P1
- **现状**: (1) `truncateForDrain()` 生产调用点 0，DRAIN 即 SUSPEND；(2) JobStatus 无 FINISHED，终态后 `jobStatus=RUNNING, health=FINISHED` 矛盾，迟到 failJob 绕过守卫非法迁移；(3) InterruptedException 贯穿到 onFinished 伪造成功；(4) failJob 不关 checkpointCoordinator/周期触发/barrierFanoutExecutors/electionListenerHandle/EngineMetrics。
- **风险**: 运维 DRAIN 误以为已排空窗口；每失败一个作业永久泄漏线程池与监听、持续无效 checkpoint。
- **建议**: JobStatus 加 FINISHED 并同步终态守卫；中断分支按未完成终态处理；failJob 复用 stop() 清理；补齐分布式 DRAIN RPC 或明确文档语义边界。
- **信心水平**: 确定
- **发现来源视角**: doc-vs-reality + failure-path detective
- **复核状态**: 未复核

### [AR-10] OpsJobManager.submit() 吞掉 Checkpoint 恢复异常静默冷启动 + 远程 TM 吞掉 2PC finishCommit 异常使协调器重试升级机制失明

- **文件**: `nop-stream-runtime/.../ops/OpsJobManager.java:180-190`；`taskmanager/RunningTask.java:310-339`；`taskmanager/TaskManager.java:1247-1264`；`coordinator/JobCoordinator.java:1502-1544`
- **证据片段**:
  ```java
  } catch (Exception e) {
      LOG.warn("OpsJobManager failed to restore checkpoint view for job {} — continuing fresh", jobId, e);
  }
  // RunningTask:329 — commitExecutor 内吞异常
  TaskManager.LOG.error("finishCommit({}) failed ... subsuming commit / retry will re-cover this epoch", ...);
  ```
- **严重程度**: P1
- **现状**: (1) owner doc 承诺 checkpoint 损坏 fail-loud，但 REST 提交入口宽泛 catch 降级 WARN 并空状态冷启动，新 checkpoint 推进覆盖历史状态；(2) 协调器依赖 `rpc.notifyCheckpointComplete` 抛异常驱动 failedCommitParticipants/retry/escalated failJob，但该 RPC 是 one-way 且 TM 侧异步提交内部吞异常——分布式提交失败协调器完全不可见。
- **风险**: 状态灾难性丢失；持久性外部写入故障下作业照常报告 RUNNING 且有界作业尾部宣告正常结束丢弃最后批次。
- **建议**: submit() 不吞 restore 异常（仅 null 为合法冷启动）；引入 TM→Coordinator 显式 commit-failure 回传接入重试状态机。
- **信心水平**: 确定
- **发现来源视角**: doc-vs-reality + cross-boundary
- **复核状态**: 未复核

### [AR-11] CheckpointBarrierTracker.setChannelCursors 绑定 mostRecentInFlight 而非当前对齐 checkpointId，并发 Checkpoint 下错配游标

- **文件**: `nop-stream-core/.../execution/CheckpointBarrierTracker.java:432-475`；`StreamTaskInvokable.java:1237-1253`
- **证据片段**:
  ```java
  barrierTracker.setChannelCursors(channelCursors);            // 未传 barrier.getId()
  EpochAckState state = mostRecentInFlight();                  // 并发时取 N+1 而非对齐完成的 N
  ```
- **严重程度**: P1
- **现状**: inFlight 按 checkpointId 路由 ACK，但 cursors/channelState 挂载到最新 epoch。maxConcurrent>1 时 epoch N 的游标写入 N+1 快照。
- **风险**: 从 epoch N 恢复退化为 cursor=0 全量重放（重复处理/提交）；N+1 携带过期游标污染恢复切点。
- **建议**: 签名加 checkpointId，在 inFlight.get(checkpointId) 精确挂载。
- **信心水平**: 确定
- **发现来源视角**: two-subsystems-breaking-each-other
- **复核状态**: 未复核

### [AR-12] JdbcLeaderElector：租约续期未校验 leader_epoch、跨节点本地墙钟比对过期时间、epoch counter 纯 UPDATE 静默 0 行

- **文件**: `nop-stream-runtime/.../cluster/JdbcLeaderElector.java:194-206, 216-249, 275-288, 392-408`
- **证据片段**:
  ```java
  .sql("UPDATE " + leaseTable + " SET refresh_at = ?, expire_at = ? "
          + "WHERE cluster_id = ? AND leader_id = ?", ...)      // 缺 AND leader_epoch = ?
  if (now < row.expireAt - getLeaseSafeGap()) { ... }           // 各节点本机墙钟互比
  ```
- **严重程度**: P1
- **现状**: (1) restartElection（递增 epoch、置 expire_at=now）与旧 Leader 续期并发时，旧 epoch 仍能续期延展新 epoch 租约，阻止故障切换；(2) 跨主机墙钟偏移接近 leaseSafeGap 时选主抖动 + 反复 globalRecovery；(3) 存量升级 counter 行缺失时 UPDATE 影响 0 行，删租约行后 epoch 从 1 重发（fencing 回退）。
- **风险**: 脑裂/选主抖动/fencing epoch 回绕。
- **建议**: refreshLeader 加 `AND leader_epoch = ?`；过期判断用 DB 服务端时钟；advanceCounterPast 0 行时回退 INSERT。
- **信心水平**: 确定
- **发现来源视角**: failure-path detective + 10x-scale operator
- **复核状态**: 未复核

### [AR-13] 生命周期与资源 hygiene 聚合：Debezium close() 队列满 5s 死锁、CepOperator 处理时间定时器丢失 + 硬编码 RuntimeContext、WebhookAlertChannel 无界 List、OpsHttpServer 线程池不关、StreamSqlExprCompiler 短路失效 + Long→double 精度碰撞

- **文件**: `connector-debezium/.../DebeziumCdcSourceReader.java:353-397, 483-489`；`cep/operator/CepOperator.java:711-754, 761-773`；`runtime/alert/WebhookAlertChannel.java:67, 180`；`runtime/ops/StreamOpsHttpServer.java:127-128, 179-189`；`sql/eval/StreamSqlExprCompiler.java:186-193, 455-465`
- **证据片段**:
  ```java
  thread.join(CLOSE_JOIN_TIMEOUT_MILLIS);   // runner 阻塞在 queue.put 无法退出！
  public void deleteProcessingTimeTimer(VoidNamespace ns, long time) {}   // 空实现
  private final List<AlertEvent> delivered = new CopyOnWriteArrayList<>(); // 生产路径无界累加
  ```
- **严重程度**: P2（Debezium close 与 CEP 处理时间定时器在对应场景可升级 P1）
- **现状**: (1) close 先 join(5000) 再 clear，队列满时正常取消也卡 5s 并异常退出；(2) CEP 处理时间定时器不可删、不持久化，重启后 `within(...)` 永久滞留 SharedBuffer；RichIterativeCondition 拿到硬编码 subtask=0/1 上下文；(3) delivered CopyOnWriteArrayList 生产无界增长；(4) OpsHttpServer stop 不关 FixedThreadPool(4)；(5) compileAnd/compileOr 与 Javadoc 相反不短路；CASE valuesMatch Long→double 比较，>2^53 雪花 ID 精度碰撞误匹配。
- **风险**: 取消卡死、CEP within 语义错误、告警通道内存泄漏、运维面线程泄漏、SQL 语义错误。
- **建议**: close 先 cancel+clear 再 join；CEP 补定时器取消/持久化并注入真实 subtask 信息；delivered 有界化；线程池持字段 shutdownNow；修复短路与精确比较。
- **信心水平**: 确定
- **发现来源视角**: failure-path detective + 10x-scale operator + doc-vs-reality
- **复核状态**: 未复核

---

## 总评：最值得优先投入的 3 个方向

1. **端到端集成边界优先于局部单测加固**——最严重 P0 几乎全部在跨模块接线缝隙（RocksDB dbPath/ISegmentStore/远程降级、跨 JVM backlog、全局 fencingEpoch、DRAIN 空壳、SourceReaderOperator 分叉）。建议建立真实多 JVM + 多作业 + 并行 RocksDB + FLIP-27 源 + 2PC 缩容的端到端验收基线。
2. **重构数据面/状态面一致性不变量**——AR-1（unaligned 破坏性 drain）、AR-7（EOS 顺序）、AR-6（缩容丢 OperatorState）、AR-8（Kafka 2PC）属正常/恢复路径静默丢数语义级 P0，应先以不变量回归测试锁死。
3. **收口 SQL→XLang 文本代码生成与传输层反序列化信任边界**——AR-4（指数膨胀/拼接错位/DoS）+ AR-5（JEP 290 RCE 面）。

## 审查盲区自评

- flow 层（StreamModelDslBuilder/Normalizer/AdvancedTransforms）15+ 算子语义双路径漂移未逐分支比对；
- WindowOperator 合并窗口/NFA AfterMatchSkipStrategy+SharedBuffer 引用计数未逐行推演；
- format-avro、FileTwoPhaseCommitSink（ATOMIC_MOVE 回退）、SupervisionLoop 物化点一致性未深入；
- 纯静态分析，未运行动态压测暴露调度时序型竞态。

## 严重程度分布

| 严重程度 | 数量 | 编号清单 |
|---|---|---|
| P0 | 8 | AR-1, AR-2, AR-3, AR-4, AR-5, AR-6, AR-7, AR-8 |
| P1 | 4 | AR-9, AR-10, AR-11, AR-12 |
| P2 | 1 | AR-13（聚合） |
| P3 | 0 | — |
