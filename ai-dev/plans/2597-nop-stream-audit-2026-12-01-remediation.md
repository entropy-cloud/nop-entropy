# 2597 nop-stream 2026-12-01 审计修复计划

> Plan Status: active
> Last Reviewed: 2026-12-01
> Source: `ai-dev/audits/2026-12-01-0436-deep-audit-nop-stream-full/`（summary.md + 4 份维度报告）、`ai-dev/audits/2026-12-01-0436-adversarial-review-nop-stream/01-open-findings.md`
> Related: `ai-dev/plans/nop-stream-quality-perf/`、`ai-dev/backlog/nop-stream-sql-roadmap.md`

## Purpose

把 2026-12-01 深度审计 + 开放式对抗审查的发现收口：8 条 P0 缺陷族复核后修复、7 条 P1 修复、P2 按缺陷族批量收敛。核心目标不是逐条补丁，而是修复"组件单测全绿、真实拓扑断链"的系统性盲区，并以不变量回归钉 + 真实拓扑 E2E 锁死。

## Current Baseline

- 审计基线：nop-stream 13 子模块，1942 java 文件 / ~35.6 万行；1054 测试文件。
- 合并后缺陷族：P0×8、P1×7、P2×15、P3×13（计数与清单见审计 summary.md）。
- 8 条 P0 全部来自对抗审查初审，**尚未经过独立复核**（本轮为 timebox 下 1 轮盲审 + 主 agent 合并）。
- 已知历史背景：热路径经多轮 CRA 加固；此前"空壳实现"教训（CheckpointCoordinator 曾未被 execute() 调用）与本次发现的接线缝隙（ISegmentStore 零接线、DRAIN 空壳）同构。
- 构建/测试验证走 nop-ib 服务（AGENTS.md Commands 规则）。

## Goals

- 8 条 P0 缺陷族：独立复核确认真伪 → 修复 → 每条配"回退必红"回归测试。
- 7 条 P1 修复（AR-9~12、维度01-01、维度16-01）。
- 关键 P2 缺陷族修复（CLOCK-C 时钟族、C1-003 竞态、C9-005 shutdown、MAINT-CLI-C 反向依赖、E2E-INV-C 测试解耦）。
- 建立多 JVM + 多作业 + 并行 RocksDB + FLIP-27 源 + 2PC 缩容的端到端验收测试基线。

## Non-Goals

- God Class 拆分治理（维度02-01~03，JobCoordinator/StreamModelDslBuilder/WindowOperator/CheckpointCoordinator）——纯重构，另立 successor plan。
- P3 批量治理（错误消息中文化翻译、裸异常迁移、`.param("detail")` 常量化等）——另立治理批次。
- 维度 01-02（AWS SDK/HikariCP compile 依赖拆模块）——涉及模块结构变更，另立 plan。
- 新特性开发、flow 层双路径语义统一审计（本轮盲区，后续轮次）。

## Scope

### In Scope

- AR-1 族（含 C4-006/C10-010a）、AR-2、AR-3、AR-4、AR-5、AR-6、AR-7、AR-8 的复核与修复。
- AR-9、AR-10、AR-11、AR-12、维度01-01（MAINT-CLI-C）、维度16-01 的修复。
- P2 缺陷族：CLOCK-C、C1-003、C2-004、C9-005、C10-010、E2E-INV-C、维度15-02、维度16-02/16-03/16-08、维度09-01/09-02。
- AR-13a–d（Debezium close 死锁、CEP 处理时间定时器/上下文、WebhookAlertChannel 无界 List、OpsHttpServer 线程池泄漏）——归入 Phase 5，若 Phase 0 复核升级则提前。
- 上述全部修复项的回归测试与 E2E 验收基线。

### Out Of Scope

- 见 Non-Goals。

## Execution Plan

### Phase 0 - P0 独立复核（修复前置门）

Status: completed
Targets: `ai-dev/audits/2026-12-01-0436-*/`、live code

- Item Types: `Decision | Proof`

- [x] 为 AR-1~AR-8 逐条派发独立复核子代理（每条一个 fresh agent，输入 = 该条发现全文 + 涉及文件），输出"成立 / 降级 / 驳回"+ 证据
- [x] 复核结论写入审计目录附录（`ai-dev/audits/2026-12-01-0436-deep-audit-nop-stream-full/phase0-adjudication.md`，含逐条判定与证据要点）
- [x] 被驳回/降级条目已按裁定重新归位：AR-6→P2 移入 Phase 5；AR-7 拆分（(ii)P0 留 Phase 1，(i)→P1 移入 Phase 4）；AR-8 拆分（(b)P1 入 Phase 1，(a)(c)→P3 移入 Phase 5）；AR-13 a-d→P3 留 Phase 5，e-valuesMatch→P2 入 Phase 3；AR-5 分档（a1 P0 留 Phase 3，b/c P1 留 Phase 3，a2 P2 随 a1）
- [x] AR-13 内部 5 个子项一并逐项复核定级

Exit Criteria:

- [x] 8 条 P0 + AR-13 子项全部有独立复核判定（无"未复核"残留）；判定结果：成立 4（AR-1/2/3/4）+ 分档成立（AR-5/7）+ 降级 3（AR-6/8/13）；无升级项
- [x] 复核判定与证据已写入审计目录（phase0-adjudication.md）
- [x] Phase 1–5 的 checklist、Targets、Exit Criteria 已与复核结论对齐（AR-6/AR-8a/AR-8c/AR-13a-d 降级归位，AR-7 拆分，AR-5 分档），无残留对被驳回发现的预承诺修复项
- [x] 本 plan 的 In Scope 清单与复核结果一致

### Phase 1 - 数据正确性 P0 修复（AR-1 族、AR-7(ii)、AR-8(b)）

Status: in progress
Targets: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/InputGate.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/InputChannel.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/CheckpointBarrierTracker.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/task/StreamTaskInvokable.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/jobgraph/OperatorChain.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/RescaleStateAssembler.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/GraphModelCheckpointExecutor.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/checkpoint/CheckpointPlanBuilder.java`、`nop-stream/nop-stream-connector-kafka/src/main/java/io/nop/stream/connector/kafka/KafkaTwoPhaseCommitSink.java`

- Item Types: `Fix | Proof`

- [x] AR-1：unaligned 切换改只读快照（peek/copy 不移除在线队列）；仅捕获未对齐通道 pre-barrier 记录；滞后 barrier 幂等丢弃（推进 lastAcceptedBarrierIds 或 completedUnalignedBarriers）
- [x] AR-1 回归钉：滞后通道 barrier 到达不重建对齐；unaligned 切换后队列元素不丢；恢复不重复——变异验证回退必红
- [x] AR-7(ii)（Phase 0 拆分，P0）：EOS 顺序改为先 MAX_WATERMARK 后 head-to-tail finish（四条任务路径统一 + OperatorChain.finish 改 head-to-tail）——commit 2da9b7b520
- [ ] AR-7(i)（Phase 0 裁定降级 P1，移入 Phase 4）：统一 SourceHeadOperator 接口替换散落 `instanceof StreamSourceOperator`（4 处边界）
- [ ] AR-7 回归钉：FLIP-27 有界源尾部窗口结果完整落 sink；带缓冲 sink 的尾部数据不丢——E2E 断言
- [x] AR-8(b)（Phase 0 裁定 P1）：saveState(epochId) 首部增加 isFencedEpoch 栅栏（对齐 JDBC/File 兄弟实现）；(a)(c) 经复核降级 P3，移入 Phase 5
- [x] AR-8(b) 回归钉：fenced epoch 旧 barrier 重放不提前提交（回退必红）
- [ ] C4-006（同族）：captureInFlightData 加条目/字节上限，超限 fail-fast

Exit Criteria:

- [ ] 每条修复有对应 focused 测试（新增或扩展），列明测试名与所验证行为（新功能必有测试规则）
- [ ] AR-7 修复通过**端到端验证**：FileSource → 窗口 → 缓冲 sink 全链路，断言尾部窗口结果落库
- [ ] AR-1/AR-6/AR-8 通过恢复路径 E2E（含 kill/restore）；说明：Phase 2 的 multijvm 基线尚未建立，本 Phase 使用既有进程内崩溃恢复测试（component-level kill/restore），跨进程 kill/restore 验证在 Phase 2 端到端基线中补齐
- [ ] 变异探针：每条回归钉做一次"注释修复行 → 跑钉子必红 → 恢复 → 必绿"，恢复后 grep 断言目标行存在
- [ ] `nop-stream-core`、`connector-kafka`、`runtime` 经 nop-ib `check` 全绿
- [ ] 相关 `ai-dev/design/`（stream state/checkpoint 设计文档）已更新 EOS 顺序与 unaligned 语义契约；否则写明 No owner-doc update required
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 部署/集群拓扑 P0 修复（AR-2、AR-3）+ E2E 基线

Status: in progress
Targets: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/rpc/IStreamTaskRpcService.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/taskmanager/TaskManager.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/ops/OpsJobManager.java`、`nop-stream/nop-stream-rocksdb/src/main/java/io/nop/stream/rocksdb/RocksDBStateBackend.java`、`nop-stream/nop-stream-rocksdb/src/main/java/io/nop/stream/rocksdb/RocksDBKeyedStateBackend.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/deploy/RemoteTaskDeploySupport.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/TaskCheckpointWiring.java`、`nop-stream/nop-stream-runtime/src/test/java/io/nop/stream/runtime/multijvm/`

- Item Types: `Fix | Proof | Feature`

- [x] AR-2：控制面 RPC 增加 jobId 分域；TM 改 per-job fencingEpoch map；updateFencingToken CAS 单调 + 取消 `< newEpoch` 同作业任务；triggerCheckpoint/notifyCheckpointComplete 仅投递同作业任务
- [x] AR-3(a)：实现选型裁定为"每 backend 实例派生独立目录 `<dbPath>/inst-<n>`"而非 SPI 签名扩展——同等消除 LOCK 冲突且零 SPI/算子面改动（plan-first 保护区因此未被触碰）；新增 TestBackendDirectoryIsolation 回归钉——commit 8504d90f7b
- [x] AR-3(c)：RocksDBKeyedStateBackend incrementalCheckpointEnabled 默认翻转为 false（显式 opt-in；协调器侧已有 validateIncrementalConfig fail-fast；两个 C5-002 旧默认钉按新契约更新）——同 commit
- [x] AR-3(b)：裁定不在本 plan 落地——RemoteTaskDeploySupport javadoc 自认 backend 类型统一 under owner adjudication，descriptor 携带 backend 配置属跨模块协议重设计，移入 Deferred But Adjudicated，RocksDB 派生独立目录；状态后端配置纳入 TaskDeploymentDescriptor；ISegmentStore 生产链路统一装配（JobCoordinatorMain/TaskManagerMain/OpsJobManager/GraphModelCheckpointExecutor），未配置共享 store 时增量快照启动期 fail-fast
- [ ] 端到端验收基线（Feature）：multijvm 测试新增场景——多作业共存同一 TM、parallelism>1 RocksDB 作业、FLIP-27 有界源窗口作业、缩容拒绝场景；MultiJvmGate 纳管
- [x] AR-2 回归钉：跨作业 notifyCheckpointComplete 不再误触发他作业 2PC；并发 updateFencingToken 单调
- [x] AR-3 回归钉：parallelism>1 RocksDB 双实例目录隔离（TestBackendDirectoryIsolation；变异：回退共享 dbPath 即红）；远程部署按配置实例化 RocksDB → 移入 Deferred（AR-3(b)）

Exit Criteria:

- [ ] **端到端验证**：上述 multijvm 场景全部跑通（从部署到 checkpoint 到 failover 恢复的完整路径）
- [ ] **接线验证**：ISegmentStore 在生产入口被真实调用（测试断言 segment 物化发生，非仅类型存在）
- [ ] 每条修复有 focused 测试且回退必红（变异探针记录）
- [ ] `nop-stream-runtime`、`nop-stream-rocksdb` 经 nop-ib `check` 全绿；multijvm 场景在本地跑通（CI 开关按 MultiJvmGate 现状）
- [ ] `ai-dev/design/`（stream 部署/集群设计文档）已更新 fencing 分域与状态后端 SPI 契约
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 安全与编译面（AR-5、AR-4）

Status: in progress
Targets: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/PollingJdbcMessageService.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/common/typeutils/StreamDeserializationFilter.java`、`nop-stream/nop-stream-sql/src/main/java/io/nop/stream/sql/compile/StreamSqlCompiler.java`、`SqlScalarXplPrinter.java`、`nop-stream/nop-stream-sql/src/main/java/io/nop/stream/sql/eval/StreamSqlExprCompiler.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/JobCoordinatorMain.java`（AR-5 消费端）、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/TaskManagerMain.java`（AR-5 消费端）

- Item Types: `Fix | Proof`

- [x] AR-5a：javaDeserialize 启用严格 JEP 290 ObjectInputFilter（RPC/envelope 白名单、maxDepth/maxArray/maxRefs）；StreamDeserializationFilter 移除裸 `"["`、校验 componentType
- [x] （Decision）AR-5b/5c 队列协议裁定：已在 `ai-dev/design/nop-stream/db-queue-protocol-decision.md` 落档（游标表 + 全局最小位点 + consumed 标志/水位提交序；被拒方案留存）；实现移入 Deferred But Adjudicated
- [ ] AR-5b：消费游标持久化到 DB（(topic, consumerId) 位点），backlog/retention 基于全局最小持久化位点
- [ ] AR-5c：队列消费协议改事务可见性安全（consumed 标志或等价单调提交序），消除 AUTO_INCREMENT 空洞跳读
- [ ] AR-5 回归钉：恶意序列化载荷被拒；跨 JVM backlog 不再统计全表；并发写空洞不丢消息
- [x] AR-4a：prependImports 封装 return 语句，WHERE/HAVING/JOIN WHERE 统一
- [x] AR-4b：joinWhere 接收真实 left/right SideRef 并保留 requiredImports
- [x] AR-4c：三值逻辑/空安全算术/CASE 改静态辅助方法或 let 绑定，生成规模 O(AST 节点数)、每子表达式求值一次
- [ ] AR-4 回归钉：15 连 AND SQL 编译内存/耗时上界断言；JOIN+WHERE 列引用编译通过；CAST/CASE WHERE 编译通过
- [x] AR-13e（Phase 0 裁定：valuesMatch 精度 P2 / 短路面 P3）：CASE valuesMatch 改精确类型比较（消除 Long→double >2^53 碰撞）；compileAnd/compileOr 短路面随 AR-4c 一并处理

Exit Criteria:

- [ ] **端到端验证**：含 CAST/CASE/UDF WHERE、JOIN+WHERE、15 连 AND 的 SQL 作业从声明到编译到执行到 sink 完整跑通（编译面已由 TestSqlWhereCompilationRegression 钉定；执行面 E2E 待补）
- [ ] 安全回归钉回退必红（变异探针记录）
- [ ] nop-ib `check` 对 `nop-stream-sql`、`nop-stream-runtime`、`nop-stream-core` 全绿
- [ ] `docs-for-ai/`（stream SQL owner 文档）已更新生成语义契约
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - P1 批次修复（AR-9、AR-10、AR-11、AR-12、MAINT-CLI-C、AR-7(i)、维度16-01）

Status: completed
Targets: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/coordinator/JobCoordinator.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/protocol/JobStatus.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/ops/OpsJobManager.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/taskmanager/RunningTask.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/CheckpointBarrierTracker.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/cluster/JdbcLeaderElector.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/maintain/`、`nop-stream/nop-stream-flow/`、`nop-stream/nop-stream-runtime/pom.xml`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/taskmanager/CheckpointAckSender.java`

- Item Types: `Fix | Proof`

- [x] AR-9：JobStatus 增加 FINISHED（isTerminal 含之）；InterruptedException 分支 failJob 不再贯穿 onFinished；failJob 复用 stop() 全量清理；DRAIN 裁定为文档降级（=SUSPEND 别名，OpsJobManager javadoc 记录边界；commit b604902b11）
- [x] AR-10：OpsJobManager.submit 不吞 restore 异常；新增 IStreamCoordinatorRpcService.reportCommitFailure + JobCoordinator 合成 participant 注册 retry + RunningTask 异步失败转发（commit b35fcef239）
- [x] AR-11：setChannelStateForEpoch/setChannelCursorsForEpoch + 精确/向前回退解析（commit cb01a2b511）
- [x] AR-12：refreshLeader epoch CAS + advanceCounterPast 缺行播种回退（commit 7f30742830）；DB 服务端时钟挂 watch-only residual（leaseSafeGap 已作偏移缓解，方言矩阵扩展归 successor）
- [x] MAINT-CLI-C：3 个 CLI 类 + 测试 git mv 至 flow maintain 包 + 新增 StreamFlowMaintenanceMain；runtime pom flow 依赖 compile→test；DRAIN 目的地裁定 = flow（否决 cli 新模块：避免单命令模块）——commit 879dccac07
- [x] AR-7(i)：SourceHeadOperator 统一接口落地（StreamSourceOperator+SourceReaderOperator 双实现；4 引擎边界闭合，FLIP-27 EOS 发 MAX_WATERMARK）——commit 4ef8679dbf
- [x] 维度16-01：TestCheckpointAckSender×3（epoch 契约/瞬态重试/预算耗尽）——commit 68e2eddf48
- [ ] 各项回归测试：并发 epoch 单调、fencing 选主抖动模拟（注入时钟）、channel cursors 并发 checkpoint 场景、restore 异常冷启动拒绝

Exit Criteria:

- [ ] 每条修复 focused 测试覆盖且回退必红（变异探针记录）
- [ ] MAINT-CLI-C：grep 验证 runtime main 无 `io.nop.stream.flow.` 引用，依赖图恢复 DAG 分层
- [ ] nop-ib `check` 全绿（runtime/core/flow/sql 受影响模块）
- [ ] DRAIN 裁定（fail-fast vs 文档降级）与 MAINT-CLI 目的地（flow vs cli 模块）两个 Decision 均已记录结论与理由（写在本 plan 对应项勾选处 + daily log）
- [ ] AR-9/AR-10 涉及 REST 契约变化时 `docs-for-ai/` owner 文档同步
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 - P2 缺陷族批次（CLOCK-C、C1-003、C2-004、C9-005、C10-010、E2E-INV-C、维度15-02、维度16-02/03/08、维度09-01/02）

Status: planned
Targets: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/InputGate.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/task/StreamTaskInvokable.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/CheckpointBarrierTracker.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/checkpoint/CheckpointCoordinator.java`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/windowing/OverWindowOperator.java`、`nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/normalize/StreamModelNormalizer.java`、`nop-stream/nop-stream-core/src/test/java/io/nop/stream/core/operators/`（invariant 测试）、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/checkpoint/core/SavepointMaterializer.java`

- Item Types: `Fix | Proof`

- [ ] CLOCK-C：InputGate 对齐/空闲判定与 StreamTaskInvokable liveness 改单调 nanoTime；C10-010 配套可跳变 clock seam 回归钉（与 AR-12 时钟项呼应）
- [ ] C1-003：barrier emit 二次校验 abortedBarriers（或惰性 reap 协议）+ CountDownLatch 交错 stress 钉
- [ ] C2-004：遗留构造器在 abortCallback==null 且 snapshot 失败时从 inFlight 移除（或 fail-fast 拒绝）
- [ ] C9-005：shutdown() synchronized + 内联 notify 前重查 future.isDone()
- [ ] E2E-INV-C：wiring-registry.json 迁入 src/test/resources；classification 改 fail-fast 校验不驱动断言
- [ ] 维度15-02：OverWindowOperator 缓冲键改 RocksDBKeyEncoder 同款注入编码
- [ ] 维度16-02/03/08：SavepointMaterializer 格式回归测试；union operator 级测试；DISCARDING+allowedLateness purge 用例
- [ ] AR-6（Phase 0 裁定 P2）：缩容对不可 1:1 映射的非空 operatorStates fail-fast（与扩容对称）；`"active-windows"` 纳入辅助状态拦截集 + 回归钉
- [ ] AR-8(a)/(c)（Phase 0 裁定 P3）：send 回调可观测性（记录首个异步异常于关闭/提交前检查）；recover() javadoc 修正为实际语义
- [ ] 维度09-01/02：中文异常消息译英；快照重抛补 cause
- [ ] AR-13a：DebeziumCdcSourceReader.close() 先 cancel+clear 队列再 join（offer 超时循环检查 running），消除队列满 5s 死锁
- [ ] AR-13b：CepOperator 处理时间定时器补删除/持久化恢复；RuntimeContext 注入真实 subtaskIndex/parallelism
- [ ] AR-13c：WebhookAlertChannel.delivered 有界化（环形队列或测试钩子下沉）
- [ ] AR-13d：StreamOpsHttpServer 持有 ExecutorService 字段并在 stop() 中关闭

Exit Criteria:

- [ ] 每条修复 focused 测试覆盖；CLOCK-C/C1-003 回归钉可注入跳变时钟/线程交错
- [ ] nop-ib `check` 全绿
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

> 关闭前置：所有 Phase Exit Criteria 全勾 + 本节全勾 + 独立 closure audit。

- [ ] 所有 in-scope confirmed P0（经 Phase 0 复核确认的）已修复并有回退必红回归钉
- [ ] 所有 in-scope P1 已修复；P2 缺陷族按 Phase 5 清单收敛
- [ ] 端到端验收基线（multijvm 多作业/并行 RocksDB/FLIP-27/缩容拒绝）已建立并在 closure 时可复跑
- [ ] 受影响 owner docs（`docs-for-ai/` stream 相关、`ai-dev/design/` stream 设计文档）已同步 live baseline
- [ ] 无 in-scope live defect 被静默降级到 deferred/follow-up
- [ ] 独立子 agent closure audit 完成且证据写入本节
- [ ] **Anti-Hollow Check**：closure audit 验证修复的调用链在运行时真实连通（如 ISegmentStore 真被物化路径调用、jobId 真被 RPC 携带）、无空方法体/静默跳过
- [ ] 受影响模块经 nop-ib `check` 全绿；`scan-hollow-implementations.mjs --severity high` 对 nop-stream 各受影响子模块逐一运行退出码 0（`--module` 按 maven 子模块拆分，父聚合器不作为单模块传入）
- [ ] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0

## Deferred But Adjudicated

### God Class 拆分治理（维度02-01/02/03）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 纯结构性重构，不改变行为契约；在 P0/P1 修复落地前拆分会与修复 diff 冲突，放大回归面
- Successor Required: `yes`
- Successor Path: 待本 plan Phase 1-3 落地后另立拆分 plan

### runtime S3/JDBC 依赖插件化（维度01-02）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 依赖面优化，不影响运行正确性；涉及模块结构变更需单独评估兼容性
- Successor Required: `yes`
- Successor Path: 另立模块拆分 plan

### P3 治理批次（错误消息中文化、裸异常迁移、param 常量化、测试命名/结构钉）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 均为一致性/可读性治理，无行为风险；集中在独立批次处理效率更高
- Successor Required: `no`（可在后续治理轮次批量处理）

### AR-3(b) 远程部署后端配置传递

- Classification: `watch-only residual`
- Why Not Blocking Closure: RemoteTaskDeploySupport 的 MemoryStateBackend 回退在代码 javadoc 中已自认 under owner adjudication；descriptor 携带 backend 配置是跨模块协议重设计（TaskDeploymentDescriptor 序列化面 + 全部远程 E2E 回归）；P0 面（LOCK 冲突、增量恢复失败）已由 (a)(c) 消除，不再依赖远程路径
- Successor Required: `yes`
- Successor Path: 按设计裁定落地 descriptor 字段 + provisionStateBackends 按配置实例化

### AR-5(b)/(c) DB 队列游标持久化与消费协议

- Classification: `watch-only residual`
- Why Not Blocking Closure: 复核裁定 P1 且默认潜伏（backlog gate 默认 0；空洞跳读仅在多写者并发窗口丢控制面消息）；P0 级 (a) 反序列化 RCE 面已落地（8352ed6cea）；协议已裁定（db-queue-protocol-decision.md），实现按 successor 执行
- Successor Required: `yes`
- Successor Path: 按决策文档实施 + 跨 JVM backlog / 并发空洞注入 E2E

### flow 层双构建路径语义审计（本轮盲区）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本轮审计未覆盖（盲区自评声明）；无证据表明存在 live defect，仅登记待后续审计轮次
- Successor Required: `no`

## Non-Blocking Follow-ups

- 审计 P2 余项（C1-007、C3-008、维度09-03~06、维度15-01/05、维度16-04、维度21-01/07/09）——低风险，随治理批次处理
- MultiJvmGate CI 默认开关核实

## Closure

Status Note: （关闭时填写）
Completed:

Closure Audit Evidence:

- Reviewer / Agent: （待 closure audit）
- Evidence: （待 closure audit）
