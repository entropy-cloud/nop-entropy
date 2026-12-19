# ai-small-platform 审查结果

## 范围与覆盖
- 读取的 patch 文件（均用 read 工具完整读完）：
  - nop-ai_nop-ai-agent.patch（829 行，读完）
  - nop-ai_nop-ai-toolkit.patch（482 行，读完）
  - nop-ai_nop-ai-core.patch（76 行，读完）
  - nop-ai_nop-ai-rag.patch（68 行，读完）
  - nop-ai_nop-ai-service.patch（18 行，读完）
  - nop-ai_nop-ai-tools.patch（44 行，读完）
  - nop-ai_nop-ai-dao.patch（37 行，读完）
  - nop-auth.patch（53 行，读完）
  - nop-autotest.patch（46 行，读完）
  - nop-benchmark.patch（257 行，读完）
  - nop-cluster.patch（21 行，读完）
  - nop-duckdb.patch（27 行，读完）
  - nop-job.patch（33 行，读完）
  - nop-message.patch（48 行，读完）
  - nop-metadata.patch（215 行，读完）
  - nop-persistence_nop-dao.patch（328 行，读完）
  - nop-persistence_nop-nosql.patch（83 行，读完）
  - nop-persistence_nop-orm.patch（82 行，读完）
  - nop-persistence_nop-orm-migration.patch（44 行，读完）
  - nop-retry.patch（44 行，读完）
- 未覆盖/跳过：无。（未运行编译/测试，结论基于 HEAD 源码静态核对。）

## Findings

### [Major] F-ai-small-platform-01 DLQ 幂等分支在 PostgreSQL 上不可达且会污染事务，毒消息仍无限重试
- 位置：`nop-ai/nop-ai-agent/src/main/java/io/nop/ai/agent/message/DBMessageService.java:965-983`
- 证据：
  ```
  conn.setAutoCommit(false);
  try {
      try (PreparedStatement ps = conn.prepareStatement(insertSql)) { ... ps.executeUpdate(); }
      catch (SQLIntegrityConstraintViolationException dupKey) {
          LOG.warn("nop.ai.message.dlq-duplicate: ... advancing main-row status only", ...);
      }
      try (PreparedStatement ps = conn.prepareStatement(updateSql)) { ... ps.executeUpdate(); }
      conn.commit();
  ```
- 问题：该修复的目标场景（DLQ 行已存在、主表仍 PENDING）在 PostgreSQL 上有两个问题：(1) pgjdbc 对服务端约束错误抛 `PSQLException`（仅 extends `SQLException`），并不映射为 `SQLIntegrityConstraintViolationException`，catch 不命中 → 直接进外层 `catch (SQLException)` → rollback；(2) 即便驱动抛出该子类，PG 中事务内语句失败后事务进入 aborted 状态，随后的 UPDATE 必然失败（"current transaction is aborted"）→ rollback。两种情况下主表都停留 PENDING，每次轮询重试，正是该提交声称修复的"redelivery cap never took effect"。本模块其他类（`DbDaemonCoordinator.java:82/307`）明确声明支持 Postgres。回归测试 `TestDBMessageServiceAtomicDeadLetter_2584` 跑在 H2 上（H2 会抛该子类且语句级回滚），掩盖了该问题。
- 建议：不要在同一事务内"撞主键再继续"。改为事务内先 `SELECT` 判存在，或按方言生成 `INSERT ... ON CONFLICT DO NOTHING` / `MERGE`，或在 INSERT 前设置 savepoint 并在失败时回滚到 savepoint；同时补 PostgreSQL（Testcontainers）回归钉。

### [Minor] F-ai-small-platform-02 SQL 边界 span：开关关闭时并非"零门面调用"，热路径每条 SQL 固定 2 次 ThreadLocal 读取
- 位置：`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/impl/JdbcTemplateImpl.java:172-180`
- 证据：
  ```
  io.nop.api.core.trace.TraceFacade traceFacade = io.nop.api.core.trace.TraceFacadeProvider.instance();
  String logTraceId = traceFacade.currentTraceId();
  String logSpanId = traceFacade.currentSpanId();
  // 开关关闭时零门面调用（no-op 门面的 startSpan 亦有 ThreadLocal 成本）。
  io.nop.api.core.trace.TraceScope sqlSpan = null;
  if (CFG_TRACE_SQL_SPAN_ENABLED.get()) {
  ```
- 问题：注释与代码矛盾：`currentTraceId()/currentSpanId()` 在开关判断之前无条件执行，且仅用于 `nop.jdbc.run` INFO 日志。开关默认 `true`，开启时每条 SQL 额外分配 `HashMap` + 最多 2000 字符的 `db.statement` 属性字符串并创建 span（批量写每行一条）。另 `catch (Exception e)` 不覆盖 `Error`，此时 span 在 finally 关闭但未 `recordError`。
- 建议：把 traceId/spanId 读取移入 `LOG.isInfoEnabled()`/span 开关内，或在开关关闭时不输出这两个字段；`catch (Throwable)` 后 `recordError`；补关闭开关下的基准或分配断言。

### [Minor] F-ai-small-platform-03 span 属性 `db.statement` 可能携带字面值，导出到 OTel 前无脱敏（待确认）
- 位置：`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/impl/JdbcTemplateImpl.java:183-185`
- 证据：
  ```
  String text = sql.getText();
  spanAttrs.put("db.statement", text == null ? null
          : (text.length() > 2000 ? text.substring(0, 2000) : text));
  ```
- 问题：`SQL.getText()` 通常是 `?` 占位符形态，但 xpl `${}` 内联、ORM 分页/动态表名及 `jdbc` 直拼 SQL 会把值写进文本；span 属性会离开进程进入 trace 后端，缺少统一脱敏/采样控制。
- 建议：确认方法：对含 `${}` 的 sql-model 与分页查询跑 `TestJdbcSqlSpan` 断言属性中不含参数值。若可能含值，默认只放 `db.name`/`sqlHash`，`db.statement` 受独立开关控制。

### [Minor] F-ai-small-platform-04 nop-auth：runProxy 审计回退分支不可达，且该变更无测试
- 位置：`nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/audit/GraphQLAuditLogger.java:75-76,148-155`
- 证据：
  ```
  GraphQLOperation operation = context.getOperation();
  if (operation == null) return false;          // shouldAudit
  ...
  if (selection == null) {                       // getOperation：仅 shouldAudit 通过后才可达
      Object serviceName = context.getContext().getAttribute(GraphQLConstants.ATTR_RPC_SERVICE_NAME);
  ```
- 问题：改动性质核对：仅空指针防御（NPE → 跳过审计），**不涉及权限/认证模型**，不触发 ask-first 的模型变更。但 `runProxy` 构造的上下文 `operation == null`，`shouldAudit` 恒返回 false，新增的 serviceName/method 回退在 `getOperation` 中永远不会执行（死代码），等于声明支持而未实现。提交 `f8312aecdd` 未带 nop-auth 测试，owner doc（`docs-for-ai/03-modules/nop-auth.md`）无对应记录；本批次 `git diff --stat -- nop-auth/nop-auth-service/src/test` 为空。当前仓内无 `runProxy` 生产调用方，故未升级为 Major。
- 建议：若需覆盖代理 RPC 审计，在 `shouldAudit` 中对 `operation == null` 用 `ATTR_RPC_SERVICE_METHOD` 匹配 patterns；否则删除不可达分支。补 `TestGraphQLLogger` 对 null operation 的用例。

### [Minor] F-ai-small-platform-05 批队列 flush 窗口内重入 enqueue "移交下一轮" 在 session 层可能永不到来（待确认）
- 位置：`nop-persistence/nop-orm/src/main/java/io/nop/orm/persister/BatchActionQueueImpl.java:253-258`；`nop-persistence/nop-orm/src/main/java/io/nop/orm/session/OrmSessionImpl.java:225-227`
- 证据：
  ```
  } finally {   // flushAsync
      this.flushing = false;      // 不清空 actionMap/delayTasks/collectionActions
  }
  // OrmSessionImpl.flush()
  this.batchActionQueue.flush();
  this.dirty = false;
  this.cache.clearDirty();
  ```
- 问题：去掉 finally 清空后，flush 窗口内（delay task / 集合动作回调）追加的动作留在字段容器中；但 `OrmSessionImpl.flush()` 在队列 flush 返回后无条件 `dirty=false`，下一次 `flush()` 被 `!dirty` 短路，残留动作只有在此后又有实体变脏时才被执行，否则随 session 关闭丢失。相比修复前（确定丢弃）是改善，但注释"移交下一轮 flush 执行"没有触发保证。`TestBatchActionQueueSwapCapture` 只在队列层显式再调 `flush()`。
- 建议：`flushAsync` 在 `finally` 前检查新容器非空则有界重入一轮；或 session 层在队列 flush 后若仍有待处理动作则保持 `dirty=true`。确认方法：delay task 内 `session.saveUpdate` 且不重入 flush，断言提交后行已落库。

### [Minor] F-ai-small-platform-06 interval 分片 M/y 路由锚点变更属行为变更，缺少迁移说明
- 位置：`nop-persistence/nop-dao/src/main/java/io/nop/dao/shard/ShardAlgorithms.java:170-177`
- 证据：
  ```
  case 'M': {
      long months = java.time.temporal.ChronoUnit.MONTHS.between(lower, date);
      return lower.plusMonths((months / stepCount) * stepCount);
  ```
- 问题：修复正确（与 `shardNames()` 枚举同源），但 `datetime-lower` 非月初/年初的既有部署，`1M/1y` 分片名会从自然月/年首日变为 lower 的日偏移，已写入旧分片名的数据将不再被路由命中。已有测试（`TestShardStrategy` +23 行）与 `orm-sharding.md` 更新，但无迁移/兼容说明。
- 建议：在 `docs-for-ai/02-core-guides/orm-sharding.md` 的 interval 小节注明锚点以 lower 为准，并提示 lower 应取月初/年初；对非首日 lower + My 启动时 WARN。

### [Minor] F-ai-small-platform-07 MetaMethodExecutor 静默截断到 10000 行，上限/超时硬编码不可配
- 位置：`nop-metadata/nop-metadata-service/src/main/java/io/nop/metadata/service/method/MetaMethodExecutor.java:96-105,123-124`
- 证据：
  ```
  public static final int MAX_ROWS = 10_000;
  public static final int QUERY_TIMEOUT_SECONDS = 60;
  ...
  st.setMaxRows(MAX_ROWS);
  st.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
  ```
- 问题：类注释原契约"执行器不再截断"被改为静默截断，但读结果循环在 `rows.size() == MAX_ROWS` 时不记日志、不向调用方发信号，调用方拿到的是看似完整的前缀（silent-wrong-result 形态）；60s 超时同样硬编码，超过的既有合法方法将开始失败。
- 建议：两个值改为 `@InjectValue` 配置项（带校验）；命中上限时 LOG.WARN 并在返回元数据中标记 `truncated=true`。

### [Minor] F-ai-small-platform-08 BoundedStreamPublisher 提交失败计数永不复位 + 裸 IllegalStateException
- 位置：`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/service/BoundedStreamPublisher.java:148-156,170`
- 证据：
  ```
  submissionFailures++;
  failLoud = submissionFailures >= 2;
  ...
  closeExceptionally(new IllegalStateException("BoundedStreamPublisher: executor repeatedly rejected ...", e));
  ```
- 问题：字段注释写明"成功投递后不复位"，长生命周期流只要历史上出现过两次彼此独立的瞬时拒绝（如线程池瞬时打满的 AbortPolicy），流即被永久终止；且使用裸 `IllegalStateException`，违反模块级异常类约定（nop-ai-core 有 `NopAiException`）。
- 建议：仅对"连续"失败计数（成功调度后复位）；改用 `NopAiException` + ErrorCode。

### [Minor] F-ai-small-platform-09 事务状态机错误码变更对调用方可见；requireStateOpen 为死代码
- 位置：`nop-persistence/nop-dao/src/main/java/io/nop/dao/txn/impl/AbstractTransaction.java:74-80,226,356`
- 证据：
  ```
  throw newError(ERR_TXN_ALREADY_FINISHED).param("state", st.name());
  ```
- 问题：终态后 commit/rollback 的错误码由 `nop.err.dao.txn.already-started` 改为 `nop.err.dao.txn.already-finished`，按错误码分支的调用方/监控规则会受影响（语义更正确，但属对外可见变更）；`ERR_TXN_ALREADY_FINISHED` 定义只声明 `ARG_TXN_GROUP`，附加的 `state` 参数不进消息。另外 `private void requireStateOpen()` 在仓内已无调用方（本次却修改了它）。
- 建议：在事务 owner doc 标注错误码变更；删除 `requireStateOpen`；错误码定义补 `{state}`。

### [Minor] F-ai-small-platform-10 checkpoint 追加与轮转仍存在窄窗口：文件已写、内存列表未加时被轮转截掉
- 位置：`nop-ai/nop-ai-agent/src/main/java/io/nop/ai/agent/reliability/FileBackedCheckpointManager.java:205-207,364`
- 证据：
  ```
  journalWriter.appendCheckpoint(journalFile, sid, checkpoint);   // ioLock 内写文件
  ...
  bySession.computeIfAbsent(sid, ...).add(checkpoint);             // 之后才入列表
  ```
- 问题：线程 A 完成 append 释放 `ioLock`、尚未 `add` 到列表时，线程 B 的 `rewriteJournal` 持 `ioLock` 以旧列表重写文件，新 checkpoint 从文件消失（内存仍在，下次轮转才补回）。崩溃恢复在此窗口会丢该 checkpoint。锁序 `rotateLock → ioLock → list` 本身未见反向嵌套。
- 建议：先入列表再 append（或 append 与 add 放入同一 `synchronized(list)` 段，保持 ioLock → list 锁序）。

### [Minor] F-ai-small-platform-11 选举器回调改用 ForkJoin commonPool
- 位置：`nop-cluster/nop-cluster-core/src/main/java/io/nop/cluster/elector/AbstractPollingLeaderElector.java:146`
- 证据：
  ```
  future.whenCompleteAsync((r, e) -> {
  ```
- 问题：无 executor 参数的重载落到 `ForkJoinPool.commonPool()`；回调内的 `reportLoopBroken` + 重新调度不再受模块 `scheduledExecutor`（可配置线程池）治理，commonPool 饥饿时会延迟 leader 选举的告警与重臂。防递归的意图正确。
- 建议：`whenCompleteAsync(cb, scheduledExecutor)` 或 `thenOnContext`，与类内其他异步点一致。

### [Minor] F-ai-small-platform-12 增量链任务冲突路径同步阻塞调用方最长 11s；测试接缝留在生产类
- 位置：`nop-persistence/nop-orm-migration/src/main/java/io/nop/orm/migration/IncrementalJobManager.java:278-291`；`IncrementalLagProbe.java:106`
- 证据：
  ```
  thread.join(chainStopJoinTimeoutMs);          // 默认 10_000ms
  if (thread.isAlive()) { thread.interrupt(); thread.join(CHAIN_STOP_GRACE_JOIN_MS); }
  ```
- 问题：冲突分支（fail-fast 语义）现在在抛出 `ERR_MIG_CHAIN_JOB_CONFLICT` 前同步等待最多 `10s + 1s`；若 `env.execute` 在 cancel 后不退出，仍会留下被 interrupt 的线程。`IncrementalLagProbe.sleep` 由 private 改 protected 仅作测试接缝，扩大了子类可覆写面。
- 建议：冲突路径使用单独的短 join 预算配置；`sleep` 接缝标注 `@VisibleForTesting` 或抽接口。

### [Minor] F-ai-small-platform-13 仅为测试保留的 @Deprecated 错误码常量（生产死代码）
- 位置：`nop-metadata/nop-metadata-service/src/main/java/io/nop/metadata/service/DataSourceErrors.java:119-131`
- 证据：
  ```
  /** Retired define, kept only as a compile-time constant for callers still holding it. ... */
  @Deprecated
  ErrorCode ERR_DATASOURCE_SECURITY_CHECK_SKIPPED = ErrorCode.define(...)
  ```
- 问题：`src/main` 无引用，唯一引用是 `TestSilentSwallowFormalization` 的"不变式镜像"，形成测试钉住死代码的循环依赖；错误码字典/国际化资源仍需承载它。
- 建议：删除常量并同步删除测试镜像断言；若需保留历史码，登记到错误码归档清单而非源码。

### [Nit] F-ai-small-platform-14 terminalStatuses 注释称 LRU，实为插入序 FIFO
- 位置：`nop-ai/nop-ai-agent/src/main/java/io/nop/ai/agent/engine/AgentSessionLifecycle.java:78-99`
- 证据：
  ```
  Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, false) {   // accessOrder=false
  ```
- 问题：`accessOrder=false` 即按插入顺序淘汰，不是 LRU；`getEvictedTerminalStatus` 的读取不会续期。类内大量内联全限定名（`java.util.concurrent.ConcurrentHashMap` 等）。
- 建议：注释改为 FIFO，或设 `accessOrder=true`；导入改为 import。

### [Nit] F-ai-small-platform-15 ChatServiceImpl onDrop 返回值注释与实现不符
- 位置：`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/service/ChatServiceImpl.java:301-304`
- 证据：
  ```
  // return false = drop the overflow item; returning true would make offer retry/spin forever
  return false;
  ```
- 问题：`BoundedStreamPublisher.offer`（:104-106）忽略 `onDrop.test` 的返回值，`true/false` 行为完全相同，注释描述的"自旋"不存在。每个 chunk 分配 `AtomicBoolean overflow`（既有）。
- 建议：修正注释或移除无用的 BiPredicate 返回值。

### [Nit] F-ai-small-platform-16 JqToolExecutor `backup=true` 且未 `write/dryRun` 时产生无意义副本
- 位置：`nop-ai/nop-ai-toolkit/src/main/java/io/nop/ai/toolkit/tools/JqToolExecutor.java:457-459`
- 证据：
  ```
  if (backup) { fs.copy(path, path + ".bak", false, true); }
  ```
- 问题：只读查询带 `backup` 时也覆盖 `.bak`，且覆盖既有备份无提示。
- 建议：`backup` 仅在 `write` 路径生效，并在工具描述中注明。

### [Nit] F-ai-small-platform-17 基准类细节
- 位置：`nop-benchmark/nop-benchmark-stream/src/main/java/io/nop/benchmark/stream/InputGateSkewReadLoopBench.java:113-119`；`TriggerAccumulatorCleanupBench.java:202-203,247-256`
- 证据：
  ```
  /** old implementation: no index, prefix scan */
  Map<String, List<String>> index;
  ```
- 问题：`TriggerAccumulatorCleanupBench.index` 注释与字段含义相反；`cleanupPrefixScan` 每次调用向 `index[prefix]` 追加 3 个重复键（`removeIf` 不清索引），长跑下线性增长且 `list.contains` 变慢，污染对比结果。`InputGateSkewReadLoopBench.tearDown` 只关闭 hot 分区，idle 分区未 close。两文件均含 plan/审计编号注释（非 docs，可接受）。
- 建议：修正注释；`cleanupPrefixScan` 中同步清理索引；tearDown 关闭全部分区。

### [Nit] F-ai-small-platform-18 其他风格项
- `JdbcTemplateImpl.java:172,192` 内联全限定类名 `io.nop.api.core.trace.*`、`new java.util.HashMap<>()`，未走 import；`OrmErrors.java` 末尾无换行。
- `LettucePubSubService.java:158` `throw new IllegalStateException("lettuce pubsub service already stopped")` 为裸异常（与既有 RejectedExecutionException 同族，可接受）。
- `SandboxProcessCleanup.java:189` 每个 chunk 分配一个 `ByteBuffer`（4096+4），可复用。
- `AgentSessionLifecycle`/`DeferredAckMailbox` 内联 `java.util.ArrayDeque`/`java.util.concurrent.atomic.AtomicLong`。
- `DefaultOrphanRecoveryHandler`/`DefaultSessionTimeoutHandler` 静态导入顺序正确。

## 已核对无问题项
- nop-auth（ask-first 区域）：改动仅为 GraphQLAuditLogger 空指针防御（operation/selectionSet/fieldSelection 判空），未触及权限/认证模型、未改 beans/orm/配置键；`GraphQLConstants.ATTR_RPC_SERVICE_NAME/METHOD` 存在且由 `GraphQLWebService.runProxy:268-269` 写入（残留问题见 F-04）。
- `DslToolImpl.resolveFile`：`..` 改为分段判定 + 规范路径前缀带分隔符，消除了 `my..data.xml` 误拒与 `/a/b` vs `/a/bc` 同级目录穿越；仍拒绝 `:`。
- `ApplyDeltaExecutor/ApplyDeltaFormatCodec/ApplyDeltaJsonMerger`：所用 API 均存在（`XDslKeys.of`、`DslModelHelper.dslModelToXNode/dslNodeToJsonLossless`、`SchemaLoader.loadXDefinition`、`IJsonTool.buildDeltaBean(Map,Type,DeltaJsonOptions)`、`ResourceConstants.*_FILE_EXTS`、`XNode.addJsonPrefix`）；读写均经 `IToolFileSystem` 沙箱；有 `ApplyDeltaExecutorTest` + xdef 夹具。
- `JqToolExecutor`：`JqFileSupport.detectFormat/parse/serialize/normalizeNumbers/requireSingleOutput` 与 `IToolFileSystem.copy(from,to,recursive,overwrite)` 签名一致；保留 deadline/cancel/env 沙箱；导入分组正确；有端到端测试。
- `AgentSessionLifecycle`：`Collections.synchronizedMap` 下 `removeEldestEntry` 在 put 的互斥区内执行，有界 8192；无其他迭代点。
- `DBMessageService.claimMessage`：UPDATE + 读 generation 同连接同事务，异常路径 rollback + 恢复 autoCommit，逻辑正确。
- `DeferredAckMailbox`：sweptDeliveryIds 仅在 `lock` 内访问，FIFO 有界 256，仅 miss 时线性扫描。
- `CheckpointJournalWriter.rewriteJournal`：临时文件 + `ATOMIC_MOVE` + 回退 + 失败清理；rotation 循环改为估算字节并始终保留最新 checkpoint，消除 `while(Files.size()>max)` 的 drain 缺陷。
- `SandboxProcessCleanup`：有状态 `CharsetDecoder` 正确跨 chunk 携带不完整 UTF-8 序列（pending ≤4 字节，UTF-8 最多 4），EOF flush，cap 语义保持。
- `TeamTaskFlowOrchestrator`：移除共享 `volatile currentRun`，改为传参，消除跨 run 串扰；`shutdownNow` 返回值只记录一次。
- `FileBackedCheckpointManager.purgeTerminal`：null 判定前移，符合 no-op 文档。
- `BoundedStreamPublisher`：失败路径复位 `delivering` 守卫在锁内；`terminated/error` 读取加锁。
- nop-ai-dao/service/rag 的 `@Deprecated` 标注：未手改 `_gen`/`_` 前缀生成文件；RAG 用 `forRemoval`、KB 实体用普通 `@Deprecated` 的理由自洽。
- `LettucePubSubService`：`stopped` 为 volatile，`doStart`（:182）复位，所有 `getOrCreateLink()` 调用点均判空，停机窗口不再重建连接。
- `DebeziumConfig`：`ConcurrentHashMap` 可序列化，null 键值在写入前被过滤。
- `DuckDbEngine`：按消息匹配 Windows 共享冲突文案，仅扩展识别面。
- `JobLedgerCleaner`：`addOrderField(field, false)` 为升序，`LOG_TIME` 为 `mandatory=true` 列，break 语义成立；tasks/fires 分支无 break。
- `RetryScannerImpl`：`ERR_RETRY_SCANNER_CONFIG_INVALID/ARG_CONFIG_KEY/ARG_CONFIG_VALUE` 存在并已静态导入，负值 fail-fast，默认 0 保持行为。
- `nop-dao`：`nopDaoMetricsChain` 已在 `dao-defaults.beans.xml:97,106` 接线；`IDaoMetrics.onQueryCacheHit` 为 default 方法，源码/二进制兼容；`ITraceSpan.recordError`/`TraceScope` API 存在；`AbstractTransaction.commit` before* 失败后收口到 ROLLED_BACK + UNKNOWN；`close()` 双 close no-op。
- `nop-orm`：`ITransactionListener.onClose` 为接口 default 方法且由 `invokeCloseListener` 调用，`pendingTxnEvictKeys` 放弃路径泄漏修复成立；`OrmException` 已导入；`ERR_ORM_INVALID_DAO_PATH` 修正了复制粘贴的错误码与消息，`ARG_PATH` 存在；`OrmSessionImpl` 裸 ISE 收敛为 `OrmException`。
- `nop-metadata`：`toLowerCase(Locale.ROOT)`、`ARG_DATASOURCE_TYPE` 补参、`invariant-ok`/lint 标注均合理；`entity-with-same-key-already-exists` 错误码存在。
- `nop-autotest`：三个方法可见性 package → public，供录制模块复用，无逻辑变更。
- `IncrementalJobManager`：`chainStopJoinTimeoutMs`/`CHAIN_STOP_GRACE_JOIN_MS` 常量存在，冲突路径先 `source.cancel()` 再 start + 有界 join。
- 导入分组与 4 空格缩进在各 patch 中一致；未发现 `@Inject private`、Spring 专有注解或手改生成文件。

## 统计
- Blocker: 0, Major: 1, Minor: 12, Nit: 5
