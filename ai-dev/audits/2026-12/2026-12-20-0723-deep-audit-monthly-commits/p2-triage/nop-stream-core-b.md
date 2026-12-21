# nop-stream-core-b 台账（9 条）

统计：waived 0 / test 2 / fixed 8 / skip 1 / already-fixed 0 / conflict 0（其中 2 个测试执行被共享 worktree 上游 nop-core 他人未提交改动阻塞，测试编译已绿）

### F-nop-stream-core-part3-02 RocksDB 目录布局变更缺少迁移说明，遗留根目录文件永不回收
- 判定：fixed
- 处置：RocksDBStateBackend.java 新增 `warnLegacyRootState()`（factory 首开一次性扫描 dbPath 根目录，发现 legacy CURRENT/MANIFEST-*/LOCK/IDENTITY/LOG/*.sst/*.log 即 WARN 提示「本地状态需从 checkpoint 恢复、手工删除」）；javadoc 已登记 inst-N 布局前提
- 验证：编译绿（nop-stream-rocksdb 0 ERROR，job-mxv73wn0-384/385）；WARN 路径为纯诊断输出，无行为变更

### F-nop-stream-core-part3-03 RocksDB 孤儿目录清理与其它进程新建 backend 之间存在竞态
- 判定：fixed
- 处置：`canSafelyReclaim()` 增加 mtime 守卫——`lastModifiedTime >= PROCESS_START_MILLIS` 的目录一律不回收（另一 JVM 已 claim 但尚未 open 出 LOCK 的目录必为新建、mtime 新）；mtime 不可读时保守跳过。运行场景分析：启动清理每 factory 仅一次、先于本地 claim，回收目标只能是「早于本进程启动」的上轮残留；跨进程已在 open 的目录仍由 fcntl tryLock 保护（既有逻辑保留）
- 验证：编译绿（job-mxv73wn0-384/385，nop-stream-rocksdb 0 ERROR）

### F-nop-stream-core-part3-04 SqlScalarXplPrinter 绑定名与输出名脱钩
- 判定：fixed
- 处置：SqlScalarXplPrinter.java `bindings` 改存 `(name, code)` TempBinding 对，`drainBindings()` 按实际 name 输出、`drainBindingsInline()` 按 name 替换——printer 二次 print+drain 不再产生未定义局部变量；`replaceTemp` 改用静态 ConcurrentHashMap 预编译 Pattern（消除每层 compile 正则）
- 验证：新增测试 `TestSqlScalarXplPrinterReuse`（同一 printer 两轮 print+drain，断言引用的 __eN 全部已声明且两轮求值等价）；测试编译绿（job-mxv73wn0-406 nop-stream-sql 0 ERROR、abiChanged=1）；运行被共享 worktree nop-core 他人改动阻塞（job-mxv73wn0-420 见遗留）

### F-nop-stream-core-part3-05 StreamSourceOperator 关闭共享 AutoCloseable source function 无幂等保护
- 判定：fixed
- 处置：StreamSourceOperator.java close() 用静态 `SHARED_CLOSED_FUNCTIONS`（synchronized WeakHashMap-backed set）做 per-function-instance close-once：parallelism>1 时共享（非 sharded）函数只被第一个结束的 subtask 关闭一次，不再 N 次二次 close；weak key 不保留函数引用；sharded 函数每 subtask 独立实例，守卫对其无影响；close 所有权已写入注释
- 验证：编译绿（job-mxv73wn0-385 nop-stream-core 0 ERROR）

### F-nop-stream-core-part3-06 公共 API 兼容性：三处无迁移说明的破坏性变更
- 判定：skip(breaking-change-accepted)
- 处置：live 核实三处删除/变更为 plan 2648 前后整改的既成事实：`RocksDBStateBackend.getShardCount()` 已删（仓内 getShardCount 调用全部指向 MemoryKeyedStateBackend/RocksDBKeyedStateBackend，无外部调用方）；`CachedSchema` 已是三元组（AvroSchemaRegistryClient.java:97，唯一构造点 :270）；cep `TimerService` 接口已删（time/ 目录仅剩 TimeContext.java，仓内 TimerService 命中均为 core InternalTimerService）。nop-stream 为平台内部模块、无已发布外部消费面，恢复 deprecated 桥接与既有「删 @Deprecated 面」整改方向相反；破坏性变更在本台账登记（lead 收口）
- 验证：不适用

### F-nop-stream-core-part3-07 WindowOperator paneKey 备忘字段未声明 transient
- 判定：fixed
- 处置：WindowOperator.java:1552-1554 三字段加 `transient`（与 triggerAccumulatorIndex 一致）
- 验证：编译绿（job-mxv73wn0-385）

### F-nop-stream-core-part3-08 MergingWindowSet.persist 对非 TimeWindow 抛 ClassCastException
- 判定：fixed
- 处置：MergingWindowSet.java persist() 循环内 isinstance 校验，非 TimeWindow 抛 `StreamException(ERR_STREAM_INVALID_STATE)` 携带 window/stateWindow/assigner 类名说明 checkpoint 格式约束
- 验证：新增测试 `TestMergingWindowSetPersistTypeGuard`（非 TimeWindow assertThrows StreamException + TimeWindow 正常 persist）；测试编译绿（job-mxv73wn0-398/403 nop-stream-core 0 ERROR）；运行同样被 nop-core 上游阻塞（见遗留）

### F-nop-stream-core-part3-09 CepOperator 生产代码中的诊断开关与中文注释、INFO 级打印 key 值
- 判定：fixed
- 处置：CepOperator.java 注释改英文并说明不输出 key；`LOG.info(..., getCurrentKey())` 改为 `LOG.debug` 且不再打印业务 key 值（仅类名+计数）。开关 `nop.stream.cep.input-trace` 本身默认关、为专项诊断保留，文档登记留 lead 收口
- 验证：编译绿（job-mxv73wn0-385 nop-stream-cep 0 ERROR）

### F-nop-stream-core-part3-10 2PC sink 的 provider 组装逻辑重复两份
- 判定：fixed
- 处置：抽单一静态工厂 `StreamSinkOperator.providerFor(fn)`（tpc 分派 + 共享路径）；`StreamSinkOperator.provider()` 与 `StreamJobBuilder` 的 sink 分支均委托它，2PC per-subtask 契约只剩一份
- 验证：编译绿（job-mxv73wn0-385 nop-stream-core 0 ERROR）

## 遗留 / 冲突
- 测试运行阻塞（环境性，非本批次改动）：共享 worktree 中他人未提交的 nop-core 改动（CoreErrors.java、ResourceComponentManager.java，随后 JsonTool 缺失，job-mxv73wn0-420）使 nop-ib reactor 保守重建持续红，两个新测试（编译均绿）无法跑到运行绿；nop-core 他人改动期间不可触碰（规则 6 conflict 纪律）。建议 lead 在该 agent 落地后补跑：`ib-run test -pl nop-stream-core --class ...TestMergingWindowSetPersistTypeGuard` 与 `-pl nop-stream-sql --class ...TestSqlScalarXplPrinterReuse`。
- 本批次全部流模块主代码+测试编译绿证据：job-mxv73wn0-385（全 reactor，唯一失败 nop-lint-js 与流模块无关、0 个改动文件）、job-mxv73wn0-406（nop-stream-sql 含新测试 0 ERROR）。
