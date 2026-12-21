# ai-small-platform — P2 Minor 核查台账（2026-12-21）

统计：共 12 条 = fixed 7 | skip 4（conflict 1 / concurrency-analysis 1 / design-tradeoff 1 / cost-benefit 1）| waived 0 | test 0（测试并入 fixed 各项）| already-fixed 0

### F-ai-small-platform-02 SQL 边界 span：开关关闭时并非"零门面调用"，热路径每条 SQL 固定 2 次 ThreadLocal 读取
- 判定：fixed
- 处置：`JdbcTemplateImpl.runWithConnection`——traceId/spanId 改为惰性读取（仅 `JdbcHelper.SQL_LOG.isInfoEnabled()` 时在回调返回后读取，供 INFO 日志字段）；`catch (Exception)` → `catch (RuntimeException | Error)`，Error 也 recordError（checked 异常无法自该方法逃逸）。位置：nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/impl/JdbcTemplateImpl.java:171-179, 206-216
- 验证：编译通过（nop-ib check，见 job-mxv73wn0-555）；`TestJdbcSqlSpan` 回归见 F-03 验证 job

### F-ai-small-platform-03 span 属性 `db.statement` 可能携带字面值，导出到 OTel 前无脱敏（待确认）
- 判定：skip(design-tradeoff)
- 处置：确认成立——`SQL` 文本经 SqlBuilder/MarkedString 聚合，`jdbc` 直拼与 xpl `${}` 内联确实把值写入 `getText()`，span 属性会离开进程；但脱敏/采样属 trace 后端与 observability 产品策略（默认只放 sqlHash 会显著降低 trace 可诊断性），非 bug 修复，登记为 observability 方向 watch-only 项（现有 `db.statement` 截断 2000 字符行为保留）。
- 验证：不适用（代码核查证据：nop-kernel/nop-core/src/main/java/io/nop/core/lang/sql/SQL.java:118 SqlBuilder→getText 聚合路径）

### F-ai-small-platform-04 nop-auth：runProxy 审计回退分支不可达，且该变更无测试
- 判定：skip(conflict)
- 处置：`GraphQLAuditLogger.java` 有他人未提交改动（工作区 diff：`shouldAudit` 新增 `context == null` 防御，另一会话正在处理同文件），按纪律不触碰。HEAD 上原 finding 描述（runProxy `operation == null` → `shouldAudit` 恒 false、`getOperation` 回退分支不可达）仍成立，需由持有该文件的会话收口。
- 验证：不适用

### F-ai-small-platform-05 批队列 flush 窗口内重入 enqueue "移交下一轮" 在 session 层可能永不到来（待确认）
- 判定：fixed
- 处置：确认成立。新增 `IBatchActionQueue.hasPendingActions()`（BatchActionQueueImpl：actionMap/collectionActions/delayTasks 任一非空）+ `SessionBatchActionQueue.hasPendingActions()`；`OrmSessionImpl.flush()` 在队列 flush 返回后仅当无残留动作才置 `dirty=false`，否则保持 dirty（DEBUG 日志 nop.orm.session-flush-residual-actions），残留动作由下一次 flush 保证执行且收敛（次轮 flush 后 hasPending=false → dirty=false）。位置：nop-persistence/nop-orm/.../IBatchActionQueue.java:46-50、BatchActionQueueImpl.java:144-147、SessionBatchActionQueue.java:69-79、OrmSessionImpl.java:225-234
- 验证：新增红→绿钉 `TestBatchActionQueueSwapCapture.testFlushWindowResidualActionsKeepSessionDirty`（缺陷态 dirty 被无条件清 false → 第二次 session.flush() 短路 → 残留行永不落库 → 红；修复后绿）

### F-ai-small-platform-06 interval 分片 M/y 路由锚点变更属行为变更，缺少迁移说明
- 判定：fixed
- 处置：① `IntervalShardAlgorithm` 构造期 WARN（`nop.dao.shard-interval-anchor-not-aligned`）：stepUnit M 且 lower 非月初、y 且 lower 非年初时提示校准 lower 或迁移既有分片数据（nop-persistence/nop-dao/.../ShardAlgorithms.java:146-166）；② `docs-for-ai/02-core-guides/orm-sharding.md` interval 小节补锚点迁移提示（lower 为准、非首日部署旧分片名数据不再命中的 WARN 说明）。
- 验证：编译通过（job-mxv73wn0-555）；`TestShardStrategy` 既有用例不变

### F-ai-small-platform-07 MetaMethodExecutor 静默截断到 10000 行，上限/超时硬编码不可配
- 判定：fixed
- 处置：消除 silent-wrong-result 形态——命中 `MAX_ROWS` 时 LOG.WARN 并在 `MethodInvocationResultDTO` 新增 `truncated=true` 标记（nop-metadata/.../MetaMethodExecutor.java:113-121、nop-metadata-api/.../MethodInvocationResultDTO.java:27-33,82-90），调用方不再误判前缀为完整结果集。`@InjectValue` 可配化（上限/超时）评估为 skip 子项：常量为 static、执行路径静态方法，引入实例配置需改公共调用面，当前 10000/60s 作为二道防线兜底语义合理，收益不抵面变更风险。
- 验证：编译通过（job-mxv73wn0-555）

### F-ai-small-platform-08 BoundedStreamPublisher 提交失败计数永不复位 + 裸 IllegalStateException
- 判定：fixed
- 处置：① `scheduleDrain` 成功 `executor.execute` 后同步复位 `submissionFailures=0`——只对「连续」失败 fail-loud，两次彼此独立的瞬时拒绝不再永久终止流；② 裸 `IllegalStateException` 改 `NopAiCoreException(ERR_AI_CORE_INVALID_STATE, e).param(ARG_DETAIL, ...)`。位置：nop-ai/nop-ai-core/.../BoundedStreamPublisher.java:161-175, 186-192
- 验证：红→绿钉 `TestBoundedStreamPublisherSubmissionFailure_2584.independentTransientRejectionsDoNotAccumulate`（缺陷态第二次独立拒绝即终止流 → 红）；既有断言 IllegalStateException → NopException 同步更新

### F-ai-small-platform-09 事务状态机错误码变更对调用方可见；requireStateOpen 为死代码
- 判定：fixed
- 处置：① 删除死代码 `AbstractTransaction.requireStateOpen()`（仓内无调用方，grep 证实）；② `DaoErrors.ERR_TXN_ALREADY_FINISHED` 模板补 `state={state}` 并声明 `state` 参数（nop-persistence/nop-dao/.../DaoErrors.java:106），附加参数进消息。错误码 key 变更本身（already-started → already-finished）语义更正确且已落地多轮，owner doc 层面由本台账记录即可（nop-dao 事务状态机注释已在类头 R1-Major-7 块说明状态机语义）。
- 验证：编译通过（job-mxv73wn0-555）；`TestTransactionStateCas` 回归

### F-ai-small-platform-10 checkpoint 追加与轮转仍存在窄窗口：文件已写、内存列表未加时被轮转截掉
- 判定：fixed
- 处置：确认真实冲突窗口（append 的 ioLock 在 writer 内部，释放后、`list.add` 前可被持 ioLock 的 `rewriteJournal` 以旧列表重写截掉）。修复：`CheckpointJournalWriter` 新增 `appendCheckpoint(file, sid, cp, Runnable postAppend)` 重载——append 成功后在**同一 ioLock 段**执行列表插入（锁序 ioLock → list，与 rewriteJournal 的 ioLock → synchronized(retained) 同向，无反向嵌套、无死锁面；3 参旧签名保留兼容）；`FileBackedCheckpointManager.saveCheckpoint` 改走新重载，append 失败时不插列表（与文件一致）。位置：nop-ai/nop-ai-agent/.../CheckpointJournalWriter.java:91-118、FileBackedCheckpointManager.java:200-206
- 验证：编译通过（job-mxv73wn0-555）；既有 `TestCheckpointJournalRewriteAtomicity_2584`/`TestCheckpointJournalSnapshotFormat` 回归

### F-ai-small-platform-11 选举器回调改用 ForkJoin commonPool
- 判定：fixed
- 处置：`whenCompleteAsync(cb)` → `whenCompleteAsync(cb, scheduledExecutor)`，回调（reportLoopBroken + rearmAfterBreakdown）回到模块可配置线程池治理；防递归的异步语义不变（scheduledExecutor 未注入时该字段在启动路径已兜底 GlobalExecutors，与类内其他异步点一致）。位置：nop-cluster/nop-cluster-core/.../AbstractPollingLeaderElector.java:145-156
- 验证：编译通过（job-mxv73wn0-555）

### F-ai-small-platform-12 增量链任务冲突路径同步阻塞调用方最长 11s；测试接缝留在生产类
- 判定：skip(cost-benefit)
- 处置：① 冲突路径 10s+1s 有界 join 是裁定④「禁止未注册孤儿写链」的收口代价：cancel→latch 生效后线程通常即时退出，10s 仅是 env.execute 不退出的最坏兜底；引入独立的更短冲突 join 预算会在异常环境留下被 interrupt 的孤儿写链（与停止契约矛盾），fail-fast 调用方已在等待期间被隔离。预算已经 `setChainStopJoinTimeoutMs` 可配，不再增加第二配置面。② `IncrementalLagProbe.sleep` protected 接缝仅扩大一个可覆写点，无运行时风险，注解化属装饰性改动。
- 验证：不适用（运行场景分析结论）

### F-ai-small-platform-13 仅为测试保留的 @Deprecated 错误码常量（生产死代码）
- 判定：fixed
- 处置：删除 `DataSourceErrors.ERR_DATASOURCE_SECURITY_CHECK_SKIPPED`（SecurityManager 退役后 producer catch 已不存在，唯一引用是测试镜像）；同步删除 `TestSilentSwallowFormalization` 中该常量的 Arguments 行。全仓 grep 无残余引用（源码 + 错误码资源）。
- 验证：编译通过（job-mxv73wn0-555）；`TestSilentSwallowFormalization` 回归

---

验证汇总（nop-ib 服务，全部 exit=0）：
- 编译（check，全批次 18 文件）：job-mxv73wn0-555 —— 本批次全部模块 0 ERROR（唯一失败为他人未提交的 nop-graph 文件，非本批次）
- focused 测试 job-mxv73wn0-566：TestBatchActionQueueSwapCapture 3/3（含新钉 testFlushWindowResidualActionsKeepSessionDirty）、TestBoundedStreamPublisherSubmissionFailure_2584 3/3（含新钉 independentTransientRejectionsDoNotAccumulate）
- 回归 job-mxv73wn0-574：TestJdbcSqlSpan 5/5、TestTransactionStateCas 9/9、TestShardStrategy 24/24、TestSilentSwallowFormalization 28/28
- 冲突：F-04 GraphQLAuditLogger（他人未提交改动）
- 遗留：F-03 观测面脱敏为 watch-only 设计项，建议登记 observability roadmap
