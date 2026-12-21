# P2 Minor 核查台账 — nop-stream-runtime（批次：nop-stream-runtime）

统计：7 条 = waived 0 / test 0 / fixed 5 / skip 2 / already-fixed 0（其中 1 条 fixed 附 WARN 缓解 + 遗留说明）

验证 job id（nop-ib，模块级/focused）：
- job-mxv73wn0-529：`TestGraphRequirementsConsumptionMatrix` 7/7 绿（含新 `unregisterRemovesTheJobMetricFace`；首次红→修键名→绿）+ nop-stream-runtime 编译绿。
- job-mxv73wn0-443：`TestAr10OpsJobManagerRestoreFailLoud` 3/3 绿（含新 `restoreFailureShutsDownTheCreatedCoordinator` 红转绿钉）。
- job-mxv73wn0-453：`TestRemoteInputChannelEpochAdvance` 4/4、`TestRemoteInputChannelConsumptionCursor` 2/2、`TestCheckpointPlanDeclaredSemantics` 3/3 绿。
- 环境性受阻记录：共享 reactor 一度被他人未提交的 nop-observability 改动（TraceScope 缺失）阻塞编译（job 469/489），其修复后本批次全部验证绿；早前 check 快路径的 nop-stream-flow `nop-precompile` NoClassDefFoundError 亦为环境性失败，与本批次改动无关。

### F-nop-stream-runtime-06 REPORTS 无界增长 + 异常静默吞掉
- 判定：fixed
- 处置：`GraphRequirementsConsumptionMatrix` 改为持有 Gauge 引用的 holder（`RequirementsReport`），新增 `unregister(jobId)`（移除 Map 条目 + `registry.remove` 两个 gauge，best-effort）；catch 中补 `LOG.debug`；`OpsJobManager.stop()` 终态锚点调用 unregister（以 `coordinator.getJobGraph().getJobName()` 为键，与 validate 注册键一致）。位置：`GraphRequirementsConsumptionMatrix.java`（holder/unregister/catch）、`OpsJobManager.java:384-395`。
- 验证：`TestGraphRequirementsConsumptionMatrix.unregisterRemovesTheJobMetricFace`（注册→断言两 gauge 在→unregister→断言移除+幂等）；job id 见最终回复。

### F-nop-stream-runtime-07 UUID 形状猜测覆盖显式 jobId
- 判定：fixed（部分：WARN 化 + 正则预编译；显式标志为遗留）
- 处置：完整修复（`jobIdExplicit` 标志/默认 null）需改 `nop-stream-core` 的 `CheckpointConfig`（跨模块公共面，非本批次模块），本轮做模块内缓解：`isUnsetPlaceholderJobId` 改用预编译 `UUID_SHAPE_PATTERN`；改写发生时打 WARN 点名「pinned UUID jobId is NOT preserved」。位置：`GraphModelCheckpointExecutor.java:606-622`、改写点 `:159-168`。
- 验证：不适用（日志面缓解，无行为断言面；遗留：nop-stream-core 增加 jobIdExplicit 标志后可移除形状推断）。

### F-nop-stream-runtime-08 staleEpochDrops 非线程安全自增 + 逐条 WARN
- 判定：fixed
- 处置：并发分析——仓内唯一 dispatch 后端 `PollingJdbcMessageService` 用 `scheduleWithFixedDelay`（同一 subscription 任务不并发，JDK 保证 at-most-one concurrent execution），但 `IMessageService` 接口契约不承诺单线程派发，线程化后端（Kafka 等）可并发进入 `onMessage`；修复成本低且无风险 → `AtomicLong` 自增/读取；WARN 用仓内 `PeriodicFailureSuppressor` 限频（首条全量，30s 窗口一条聚合，计数仍全量可观测）。位置：`RemoteInputChannel.java`（字段、getStaleEpochDropCount、onMessage fence 分支）。
- 验证：既有 pin `TestRemoteInputChannelEpochAdvance`/`TestRemoteInputChannelConsumptionCursor`（getStaleEpochDropCount 计数断言）继续通过；job id 见最终回复。

### F-nop-stream-runtime-09 恢复失败抛异常未关闭 CheckpointCoordinator
- 判定：fixed
- 处置：确认 live——构造器即创建 `timeoutScheduler`（`CheckpointCoordinator.java:457`），restore 抛出前无 shutdown。catch 中先 best-effort `checkpointCoordinator.shutdown()`（吞 shutdown 异常打 WARN）再抛 typed；抽出 `protected restoreFailure(jobId, cc, e)` 缝（同既有 `postAssignTasks` 缝先例）；`CheckpointCoordinator` 增加 `public isShutdown()` 观测面。位置：`OpsJobManager.java:190-216`、`CheckpointCoordinator.java:2075+`。
- 验证：`TestAr10OpsJobManagerRestoreFailLoud.restoreFailureShutsDownTheCreatedCoordinator`（缝捕获 coordinator，断言 typed 抛出前 `isShutdown()`=true；pre-fix 红、post-fix 绿）；job id 见最终回复。

### F-nop-stream-runtime-10 verifyDeclaredSemantics 的 getStates() 未判空 + 387 行双语句
- 判定：fixed
- 处置：结构 scope 段加 `if (ir.getStates() != null)`（与 428 行 keyed 段守卫一致；`GraphIR.setStates` 接受 null，防御性 fail-closed 不裸 NPE）；387 行拆为两条语句。位置：`CheckpointPlanBuilder.java:387-388`、`:490-517`。
- 验证：随 `TestCheckpointPlanDeclaredSemantics` 等既有 builder 测试编译+回归通过；job id 见最终回复。

### F-nop-stream-runtime-11 topic 前缀 nop-stream → nop-stream.data 不兼容
- 判定：skip(deliberate-documented-change)
- 处置：该前缀是 2026-11-29 Parallel2Pc 收敛残差的刻意修复（代码注释已记录动机：裸前缀使数据通道落在 control poller 池被饿死），且仓内默认数据面 `PollingJdbcMessageService` 的队列为 per-run（启动清空），跨版本残留积压仅存在于外部 Kafka 面且要求跨版本滚动恢复（当前恢复 redeploy 不跨版本）。加前缀配置项会重新打开平面混淆面。需发布的 breaking-change 登记（release notes / owner doc）属 lead 统一收口范围，不改码。
- 验证：不适用。

### F-nop-stream-runtime-12 RemoteTaskDeploySupport 合成状态名（待确认）
- 判定：skip(false-positive)
- 处置：对照后确认无缺陷：(1) 合成名 `"operator-i"`/`"operator-i-keyed"` 与 `CheckpointPlanBuilder.collectSubtaskStates`（`:149/:156`）的命名约定逐字节相同——全仓状态名即按位置合成，不存在「真实状态名」可对照；(2) 该重写正是修复「TM 侧重建链小于部署链时 index>0 keyed 状态丢失」的收敛修复（`RemoteTaskDeploySupport.java:121-126` 注释），且 wire 时 `getKeyedStateBackend()` 尚未 open、collectSubtaskStates 会把 keyedKey 全判 null（正是要修的 bug）；(3) 非 keyed 算子被标 `hasKeyedState=true` 无实害：快照侧（`CheckpointBarrierTracker.migrateOperatorStates`）只在算子实际产出 keyed states 时写入，恢复侧按同一份 mapping 前缀读取，非 keyed 算子无条目可读。两侧共用同一 mapping，命名空间自洽。
- 验证：不适用（代码对照分析）。
