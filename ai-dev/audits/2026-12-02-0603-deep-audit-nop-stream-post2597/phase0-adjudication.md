# Phase 0 独立复核裁定（plan 2026-12-02-nop-stream-audit-post2597-remediation）

> 日期：2026-12-02
> 方法：10 条 P1 由独立 fresh 子代理逐条复核（REG-1/BS-1 含运行验证）；25 条 P2/P3 由 1 个独立批量复核子代理逐条判定。复核子代理均未参与初审。

## P1 逐条裁定（10 条）

| 编号 | 判定 | 证据要点 |
|---|---|---|
| AR-1 | **成立（P1）** | GraphModelCheckpointExecutor.java:996-999 守卫放行 `SourceReaderOperator` 后无条件强转 `StreamSourceOperator`（平行类，无 getSourceFunction）；触发链 :263 每次 resubmission 携带 SKIP_GAP 即遍历 reader head（:662-690 正式支持形态）；CCE 违背方法自声明 typed fail-fast 契约（:1007-1013）。触发窗口比初审描述更宽 |
| REG-1 | **成立（P1）** | StreamSqlCompiler.java:1069-1070 GROUP BY key 装配仍是裸 printer，无 drainBindings；git 对照确认 c423476eb1（2597-AR-4c）引入 bind() 后漏改，属真回归。**运行验证**：`GROUP BY amount % 10` 红——keyExpr 引用 `__e0` 但未绑定，首个记录 keyBy 求值抛 `nop.err.xlang.exec.scope-var-is-undefined`（fail-loud）；纯列名控制组绿。机制修正：编译期不失败（allowUnregisteredScopeVar 放行），失败在运行时首求值。复现测试保留：`TestReg1GroupByCompileRepro` |
| REG-2 | **成立（P1）** | RunningTask.java:356-366 每次失败上报、JobCoordinator.java:1560-1620 每次匿名 addParticipant 无查重不可移除、CheckpointCoordinator.java:481-484 直 add；每后续成功 checkpoint 做 N+1 次全作业扇出。细化：fanout 自身持续失败时受 W-03 escalation 阈值约束为有界滞留；主场景（fanout 成功仅外部写失败）无界增长成立 |
| BS-1 | **成立（P1）** | 静态链条 5 环全实（WindowOperator.java:751-755 Tuple2 descriptor 无 serializer → MemoryStateSerDe:252-268 → SnapshotCopyUtil:32-38 + CoreConfigs:184-186 默认门 true → Tuple2 非 DataBean → 恢复侧 :615-618/:942-945 泛型擦除）。**运行验证**：默认门下 snapshotState typed 抛 `nop.err.core.json.only-data-bean-is-serializable`（checkpoint 必败）；关门 + 全量恢复后合并映射键退化 LinkedHashMap——恢复的新事件开出全新窗口、在途 session 静默不触发（静默丢窗口输出）。复现测试保留：`TestBs1SessionWindowCheckpointRepro`（Phase 2 修复后应双绿） |
| FDP-1 | **成立（P1）** | 路径 B 写 `"tableId"`（Normalizer:628-630），消费侧仅认 `"declaredTableId"`（StreamJobBuilder:293,340），raw key 全仓零消费 |
| FDP-2 | **降级 P1→P2** | 初审误报排除判断错误：connector 形态 source 经 StreamJobBuilder:314-330 → StreamConnectorConfig → KafkaSourceConnectorFactory:98-102 / FileSourceConnectorFactory:73-74 真实消费生效。残余缺口：bean/xpl 形态（bean 分支 :283-296 不包装 limiter）。改写立案为「bean/xpl 形态 rateLimit IR 面无消费」 |
| FDP-3 | **成立（P1）** | Normalizer:558-577 仅记录声明；IrStreamLauncher:126-133 裸绑定无 scope；core 装配全文件无 sideInputs 读取；Supplier 不调用、校验缺失属实 |
| FDP-4 | **成立（P1）** | 装配侧 StreamJobBuilder:449-461 硬编码 EventTimeTrigger，normalizer 写入的 triggerId/evictorId/earlyResultsPeriod/lateData 全 main 源零读取；路径 A AdvancedTransforms 全消费属实 |
| FDP-5 | **成立（P1），子项①降级** | ②③④ 成立且②加重：inlineJoin window 写 JSON Map（Normalizer:830），`instanceof Number` 恒 false → windowDuration=null——window join 在 IR 路径**静默退化为无窗 join**；③ timeout 同机制静默丢 0L；④ B 缺省 key arity 不校验。① 降级为错误面漂移（B 抛 typed "unknown joinType 'null'" 而非静默 INNER） |
| FDP-6 | **成立（P1）** | A typed reject（DslBuilder:2173-2189）；B 原样复制进 GraphStream（Normalizer:488-493），launch/assembly 零消费（core 消费走 EdgeConfig，无桥接）；StreamModelLinter 仅维护命令 warning 不构成反证 |

**P1 裁定汇总：成立 8（AR-1、REG-1、REG-2、BS-1、FDP-1、FDP-3、FDP-4、FDP-5、FDP-6 中 9 条——FDP-5 含子项降级）、降级 1（FDP-2→P2）、驳回 0。**

## P2/P3 批量裁定（25 条）

| 判定 | 条目 |
|---|---|
| 成立 | AR-2(P2)、AR-5(P2)、AR-6(P3)、AR-7(P3)、AR-8(P3)、REG-3(P2)、REG-4(P2)、REG-6(P2，欠账声明经 plan checklist + test grep 双重核实)、REG-7(P3)、REG-8(P3)、REG-9(P3)、BS-2(P2)、BS-3(P3)、BS-4(P2)、BS-5(P2)、BS-6(P3)、FDP-7(P2)、FDP-8(P2)、FDP-9(P2)、FDP-10(P2)、FDP-14(P2) |
| 降级 | FDP-11（P2→P3，DSL 遗留守卫与 design 方向不一致，无数据正确性风险）、FDP-12（P2→P3，校验器滞后）、FDP-13（P2→P3，xdef 无 connector 属性，触发前提不可达，漂移收窄为「A 拒 vs B 收死数据」） |
| 驳回 | FDP-15（路径 A 已有 per-cep-node 重名 typed fail——AdvancedTransforms.java:1166-1174；跨节点同名经同一只读 model 解析，不存在 last-write-wins 错绑机制） |

**P2/P3 汇总：成立 21、降级 3、驳回 1。**

## 工单合并与深复核标注

- **AR-7 ≡ REG-10**（同一缺陷：JdbcLeaderElector.java:434-437 counter 播种 `catch (Exception)` 吞一切异常为 debug）——两案合并为一个修复工单。
- **需逐条深复核（进入修复前补动态验证）**：REG-9（crash-after-crash 残留 LOCK 是否真被持有，静态无法闭合）、BS-4（重启后 AT_LEAST_ONCE 是否语义漂移取决于部署配置与在途对齐时序——修复前先在 phase 内补一条动态推演/测试确认漂移真实发生）。

## 修复选型裁定登记（plan 各 Phase 引用）

- REG-6 归属裁定：**归本 plan Phase 1 落地**——2597-AR-10 的代码在本轮 REG-2 修复中再次变动，其回归钉随本轮落地最自然；2597-AR-5(a1)/2597-AR-7(i) 的钉子同样在本 plan Phase 1 补齐（回退必红），落地后在 plan 2597 Phase 3 对应项 cross-link 勾选。
- AR-1 修复选型（接口能力查询 vs instanceof 双分支）：**裁定 = instanceof 双分支**（`applySkipGapToSourceFunction` / `applySkipGapToReaderSource`）。理由：两种 source head 是无继承关系的平行类型，能力面天然不相交（SourceFunction 层级 vs FLIP-27 Source 描述符），当前不存在可复用的 replay-capability 接口；新造接口属跨模块公共 API 变更（Protected Area plan-first），收益不抵成本。reader 形态无 deterministic latest 位置 → typed `ERR_STREAM_SKIP_GAP_UNSUPPORTED_SOURCE`（fail-fast 契约保持）。owner doc `docs-for-ai/03-modules/nop-stream.md` 逐源支持矩阵已同步。
- AR-2（progressMarker 消费端 vs 移除）：**裁定 = 接通消费端**。理由：commit 4ef8679dbf 声明意图即 per-record progress 接 liveness 通道，wiring 面（StreamTaskInvokable wireMailboxToHeadSource → setProgressMarker）已存在且被调用，唯一缺口是 run loop 不调 marker——补 `markProgress()` 每记录调用即闭合。closure audit 修正表述：该更新的是 task 的 `lastProgressTime` 数据进度戳（经 terminal status report 外显）；心跳 aliveness 通道（TaskManager.heartbeat）**有意不读**该值（AR-01 闲置源防误杀），两面对接耦——原「接入心跳 liveness 通道」措辞过誉，已修正。钉：`TestSourceReaderOperatorProgressMarker`（移除调用即红）。
- REG-8（null-output run vs fail-fast）：**裁定 = 继续无条件 run**（discarding output + WARN 声明边界，invokeSource 与 invokeSelfContained 双入口）。理由：headless source-only vertex 是既有合法拓扑（如 `TestParallelCheckpoint` 的单算子链），typed fail-fast 实测误杀存量用法；「静默跳过」的危害（records + EOS/finish 无迹丢失）以「显式丢弃 + 日志声明」消除，运行/EOS/finish 语义全部保留。钉：`TestSourceHeadNullOutputAndReaderEos` 两条 stillRuns 钉（恢复旧 gate 即红）。
- REG-6 执行发现（2026-12-02 Phase 1）：2597-AR-10(a)（OpsJobManager.submit restore fail-loud）commit e7fba298f9 声明落地但 diff 实际未含 OpsJobManager——属**修复漏做**而非测试欠账；已在本 Phase 内补齐（typed `ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED`，null 冷启动不变）并配钉 `TestAr10OpsJobManagerRestoreFailLoud`。2597 plan 收口时应核对该偏差。
- BS-2（onMerge fail-fast vs 合并语义）、EPOCH-ATTACH-C（fail vs 挂更早已知）：**待各 Phase 执行时裁定并回填**。
- BS-2 执行裁定（2026-12-02 Phase 2）：**裁定 = (b) 为主 + (a) 兜底**。`WindowedStreamImpl.trigger()` 补 merging assigner × `canMerge()==false` 的 typed `ERR_STREAM_UNSUPPORTED` 守卫（声明面早失败，`TestWindowedStreamMergingTriggerGuard` 回归钉）；`CountTrigger.onMerge` 同步改 fail-fast 对齐基类契约（兜底防御编程式构造的算子面，`TestCountTrigger.testOnMergeFailsFast` 回归钉）。理由：声明面守卫覆盖全部 DSL 使用（含未来新增的不可合并 trigger），运行时 fail-fast 覆盖绕过 DSL 的编程式 wiring；两者回退任一，对应钉必红。
- BS-1 执行记录（2026-12-02 Phase 2）：merging-window-set 元素由非 DataBean `Tuple2<W,W>` 换为 `@DataBean MergingWindowEntry`（字段 `window`/`stateWindow` 均为具体 `TimeWindow` 类型——本模块全部 MergingWindowAssigner 只产 TimeWindow，checkpoint 面本就限定 `TW:start,end` 可逆 namespace）。默认门下快照可成功、JSON 往返字段类型不退化；**存量 Tuple2 形态 checkpoint 不兼容**（默认门下本就无法成功 checkpoint，无存量可损）。回归钉 `TestBs1SessionWindowCheckpointRepro#testDefaultGateSnapshotAndRestoreMergesCorrectly`（回退 descriptor 即红）。

## Phase 3 执行裁定登记（2026-12-02 Phase 3）

- **Decision（FDP-7~10、14 守卫缺失面收敛策略）**：**分面收敛，不做单一共享校验器的大抽取**。理由：路径 A 校验器（DslBuilder validateDag 族）操作 xdef 解析后的 bean 模型（StreamModel/StreamEdgeModel），IR 面守卫的操作面是 XNode 声明树（normalize/expander）与 GraphIR/AssemblyContext（launcher）——两个面不同构，强行抽共享校验器需新建双面适配层，成本高于逐项守卫且本身引入新漂移面。分面落地：
  - **XNode/GraphIR 声明面（normalize / SqlIrExpander / IrJobGraphCompiler）**：FDP-6（边 flow-control 四属性）、FDP-7（sqlTransform 入边 partition/outputTag/outDegree）、FDP-8（HASH-into-union/join）、FDP-9 的 id 存在性、FDP-10（断连节点/sideOutput 无消费者）逐项 typed reject，语义与错误锚点对齐路径 A；一致性由「同 fixture 双路径」回归钉保证。
  - **launcher 面（唯一同时持有 compiledModel + AssemblyContext 的 IR 面）**：FDP-9 的 bean instanceof 深校验、FDP-3 的 sideInputs 物化注入、FDP-4 的 trigger/evictor 声明解析在 IrStreamLauncher 落地；可复用件真复用（DslBuilder.freezeSnapshot、isParticipantCapable 公开复用；AdvancedTransforms 的 trigger/evictor 目录语法抽取为 `WindowTriggerCatalog` 供两路径共用；applyCheckpointConfig 静态化供 launch 复用）——避免语义双写的漂移。
  - **装配面（core StreamJobBuilder）**：FDP-2（bean 形态 rateLimit 包装 RateLimitedSourceFunction）、FDP-4 的 config 消费（earlyResultsPeriod/lateData 直接消费；triggerId/evictor 消费 launcher 预解析绑定，未绑定即 typed reject）、WI37 三面互斥校验。
  - **FDP-14**：在 launch 入口消费 env 级 parallelism/watermarkInterval/checkpoint（复用静态化 applyCheckpointConfig）；compile()（无 env 的纯编译 API）声明为「env 级配置由 launch 承载」的显式边界（javadoc + normalizer:55-57 边界注释同步）。
  - 替代方案「逐项补校验且零复用」被否决：trigger/evictor 目录语法、checkpoint 配置映射、snapshot 冻结这些纯逻辑件存在低成本真复用路径，双写必漂移。

## Phase 4 执行裁定登记（2026-12-02 Phase 4）

- **EPOCH-ATTACH-C（fail vs 挂更早已知）**：**裁定 = 丢弃切点（return null + WARN），不 fail、不挂更早**。理由：tracker 运行在 task barrier 路径上，throw 会中断 checkpoint 协调；目标 epoch 已不在飞时唯一残留条目都是更晚 epoch，把切点挂给更晚 epoch 正是缺陷本体，而丢弃只损失该次 attach 且以 WARN 显式化（不再违反「绝不落到更晚 epoch」不变量）。钉：`TestBarrierTrackerEpochScopedAttach` 扩展（兜底分支断言 null + 无更晚挂载）。
- **AR-5（SQL 双通道短路对齐 vs 声明差异）**：**裁定 = 对齐短路**。`SqlScalarXplPrinter.printAnd/printOr` 的右操作数绑定改为条件三元（左为 FALSE/TRUE 时右绑定为 null，FALSE/TRUE 支配体不消费它），statement-let 与 inline 两种发射形态都天然短路；等价性钉 `TestAr5DualChannelShortCircuit`（副作用表达式在两通道行为一致）。
- **REG-4（回退 legacy vs typed 错误）**：**裁定 = 回退 legacy**（对称于 `triggerCheckpointForJob`/`notifyCheckpointCompleteForJob` 的既有 null 守卫）。钉：`TestPerJobFencingIsolation#nullJobIdFallsBackToLegacyRotationInsteadOfNpe`。
- **BS-5（TTL vs 仅注册失效）**：**裁定 = 两者叠加**——`registerSchema` 成功即失效同 subject 缓存 + 负缓存，`getLatestSchema` 加 TTL（默认 30s，约定键 `nop.stream.avro.latest-schema-ttl`，构造注入）。钉：`TestAvroRegistryCacheInvalidationBS5`。
- **DESER-FILTER-C（io.nop. 前缀收窄评估）**：**裁定 = 保留全前缀放行 + javadoc 如实声明残余面**。理由：消息信封携带多 `io.nop.*` 模块的 bean 类型，枚举精确闭包对重构脆弱、升级即断消息往返；补偿面 = proxy 接口门 + 数组按 component 裁定 + `java.lang.reflect.*` 硬拒。JEP 290 filter 改 verdict 型（移除尾 `*`，默认 REJECTED + 资源上限保留）。
- **执行中断与恢复（诚实记录）**：Phase 3/4 executor 因账号用量上限中断于变异探针中间态（修复行被注释的红探针：PROBE-1/3/4/5）。协调器全量扫描恢复 4 处修复行（grep 断言：TaskManager.java:1448、AvroSchemaRegistryClient.java:200、PollingJdbcMessageService.java:686、SqlScalarXplPrinter.java:353），红探针下的失败即「回退必红」证据（job-326：avro 17/1、runtime 1280/1），恢复后全绿（job-328）。FDP-4 由协调器收尾：evictor 消费测试期望修正为「触发时驱逐」的 Flink/路径 A 等价语义（[3]，原期望 [4] 与自身注释矛盾）；unbound-evictor 测试的 keySelector 绑定键修正为 `0`（对齐 DSL keyExpr="0"）；协调器另补 FDP-1 独立探针（回退 declaredTableId key → job 红 4 失败 → 恢复绿）。

## 对 Phase 1~5 的对齐指令

1. FDP-2 从 Phase 3 的 P1 项改记为 P2（bean/xpl 形态立案改写），仍在 Phase 3 IR 闭环内处理。
2. FDP-11/12/13 移入 Phase 5（P3）；FDP-15 驳回，从 Phase 5 移除。
3. AR-7 与 REG-10 合并为一个工单（Phase 5）。
4. REG-9、BS-4 修复前先补动态验证；若动态验证不成立，按驳回处理并在本文件追加记录。

## Phase 5 执行记录（2026-12-02，P3 批次全 10 项）

- **AR-6（第 5 处源头边界统一）**：`offerBarrier(CheckpointBarrier)` 纳入 `SourceHeadOperator` 接口，`StreamSourceOperator` 与 `SourceReaderOperator` 补 `@Override`，`CheckpointBarrierTracker#triggerCheckpoint` 消除 `instanceof StreamSourceOperator / SourceReaderOperator` 双分支，统一经 `SourceHeadOperator` 分派（含拒绝回滚）。钉：`TestBarrierTrackerSourceHeadDispatch`（自定义 `SourceHeadOperator` 实现可接收 barrier 且拒收可回滚重试）。
- **AR-7 ≡ REG-10（合并工单，counter 播种异常分级）**：`JdbcLeaderElector#advanceCounterPast` 播种 `catch (Exception dup)` 改走本仓唯一键判定 `UpsertStatements.isDuplicateKeyException(dialect, dup)`（并识别 cause 链内已翻译的 `ERR_SQL_DUPLICATE_KEY`）：仅 dup-key 冲突保持 DEBUG 良性放行，其余异常 WARN 并向上传播；原 `advanceCounterPast` 外层非致命吞错收敛到 `changeLeader` 调用点（lease 行已赢场景保 `onBecomeLeader`；`restartElection` 已有外层捕获）。钉：`TestJdbcLeaderElectorLeaseEpochCas#counterSeedNonDupKeyFailurePropagates` + `counterSeedDuplicateKeyConflictIsBenign`。变异探针：注释 `throw dup;` → `job-336` 红（1282/1，精确命中断言）→ 恢复 → `job-337` 绿，残留=0。
- **AR-8（`TaskManager.jobFencingEpochs` 终态回收）**：`IStreamTaskRpcService` 增默认空实现 `releaseJobFencingScope(String jobId, long fencingEpoch)`；`TaskManager` 覆写并以 `computeIfPresent` 原子守卫 `fencingEpoch < current`（陈旧协调器不得驱逐新一代命名空间），同时 `TaskManager.stop()` 清空 `jobFencingEpochs`；`JobCoordinator.stop()`（`FINISHED`/`CANCELED`/`FAILED` 含 `failJob()` 与显式 `stop()` 的统一汇聚点）仅在 `active || jobStatus.isTerminal()` 时向全部 `taskRpcServices` 扇出回收（非终态 standby 停止不碰在任 leader 命名空间）。钉：`TestPerJobFencingIsolation#releaseJobFencingScopeReclaimsEntryAndIgnoresStaleEpoch` + `jobCoordinatorStopAndFailJobReclaimTaskManagerFencingScope`。
- **REG-7（`TaskManager#receiveAssignment` not-running 分支上报 scoped epoch）**：`TaskManager.java:684` 由 `currentFencingEpoch.get()` 改为 `epochScopeFor(assignment != null ? assignment.getJobId() : null).get()`，与同方法门禁保持一致（无 namespace 时回退全局）。钉：`TestPerJobFencingIsolation#notRunningReceiveAssignmentReportsScopedEpochAndFallsBackToGlobal`。
- **REG-9（动态验证 → 成立修复）**：
  - **修复前动态验证（`job-342`，未改产品代码）**：实测 `deadLockFailed=false, rootHasLock=true, inst1Exists=true, secondFactorySlot0Collided=true, inst1StillExistsAfterClose=true, freshFactorySlot0ReadBack=stale-from-run1`。机制修正：dead OS 进程遗留的未持有 `LOCK` 在 POSIX（内核自动释放 `fcntl` 锁）不阻塞打开；但缺陷核心成立——① slot 0 落裸 `dbPath` 与 `inst-1+` 混存，且同 root 二次工厂（反序列化/重启重叠）直接在 slot 0 撞 `LOCK` 失败；② `inst-N` 目录无清理致磁盘堆积，且新工厂 slot 0 静默继承上一轮本地残留状态（`stale-from-run1`）。
  - **修复与安全清理裁定**：① slot 0 统一派生 `<dbPath>/inst-0`（全槽位 `inst-<n>` 布局，无裸 root 混存）；② 进程内静态 `ACTIVE_INSTANCE_DIRS` 注册在用规范路径并在 `RocksDBKeyedStateBackend#close()` 经回调注销，确保同 JVM 并发工厂认领不冲突槽位且**绝不触碰**在用目录的 `LOCK` fd（规避 POSIX `fcntl` 同进程 close 释放锁陷阱）；③ 每工厂首次打开执行一次性启动期孤儿清理，仅清理匹配 `^inst-\d+$`、不在 `ACTIVE_INSTANCE_DIRS` 且 `LOCK` 可获非阻塞排他 `FileChannel#tryLock()`（或无 `LOCK`）的目录——绝不删除用户非 `inst-N` 目录、同 JVM 活跃实例或其他 OS 进程持有锁的目录。同步更新 `TestRocksDBStateBackendE2E#testLargeStateSpillsToSstFiles` 按 `getDbPath()` 检查 SST。钉：`TestBackendDirectoryIsolation` 扩展（slot-0 派生、裸 root 零泄漏、并发双工厂不碰撞、启动清理回收孤儿且保留活跃与非 `inst-N` 目录）。变异探针：恢复 slot 0 用裸 root → `job-345` 红 → 恢复 → `job-346` 绿，残留=0。
- **BS-3（`FileTwoPhaseCommitSink` 原子 rename 启动期预检）**：
  - **动态验证与修复**：在 `checkConnection()` 左移增加一次性 `probeAtomicRenameSupport()`（写 `.atomic-rename-probe[.sK].tmp` → `Files.move(..., ATOMIC_MOVE)` → `finally` 清理源与目标探针文件）；本地 FS 动态验证通过且零残留，不支持 `ATOMIC_MOVE` 时（如不兼容挂载抛出 `AtomicMoveNotSupportedException`）在连接期即以 typed `StreamException(ERR_STREAM_CHECKPOINT_ERROR)` 快速失败并清理临时文件，不再拖延到每次 commit 循环失败。钉：`TestFileTwoPhaseCommitSink#checkConnectionRunsAtomicRenameProbeOnceAndLeavesNoResidue` + `checkConnectionFailsFastTypedWhenAtomicMoveUnsupportedAndCleansTempFile`。变异探针：注释 `checkConnection()` 内 `probeAtomicRenameSupport()` 调用 → `job-351` 红 → 恢复 → `job-352` 绿，残留=0。
- **BS-6（Avro 次要面 4 点）**：① `AvroSchemaRegistryClient#registerSchema` 与 `#getLatestSchema` 的 subject 路径段统一 RFC 3986 百分号编码（`urlEncode`，避免空格/`+`/斜杠污染路径或 `URI.create` 失败）；② `StreamAvroException` 增加结构化 `statusCode`（`withStatusCode`/`getStatusCode`），`AvroWireFormat#isSubjectMissing` 改为 `e.getStatusCode() == 404` 消除消息字符串匹配；③ `requireId(resp, operation)` 统一校验响应中数字型 `"id"`，缺键抛携带操作名与响应体的 typed `StreamAvroException` 而非裸 NPE；④ **WI18 close 链接线裁定**：在最小公共算子关停点 `StreamSourceOperator#close()` 补 `sourceFunction instanceof AutoCloseable` 的 WARN 容错关闭（与既有 `StreamSinkOperator#close()` 对称，零跨模块协议侵入；针脚 `TestStreamSourceOperator#testCloseReleasesAutoCloseableSourceFunction`）；至于将 `AvroWireFormat` 绑定到具体 Kafka/File 连接器工厂的构造与宿主释放，因连接器层尚未消费 `AvroWireFormat`（`AvroWireFormat` 当前仅经 `Function` 闭包手动注入），保持 javadoc 声明并登记留给 WI18 连接器装配 successor。钉：`TestAvroWireFormatBs6`（4 测全绿）。变异探针：三项分别回退（去 URL encode `job-356` 红；去 statusCode 附着 `job-357` 红；回退裸强转 NPE `job-359` 红）→ 全恢复 → `job-360` 绿，残留=0。
- **FDP-11（Decision：keyed 阶段并行度守卫裁定）**：**裁定 = 移除 `StreamModelDslBuilder#applyDeclaredParallelism` 中过时的 R5 FLOW-5 `KeyedStream` 守卫**。证据与理由：① 全文件 grep 证实 `buildKeyBy` 是唯一向 `applyDeclaredParallelism` 传入 `KeyedStream` 的调用点，该 `KeyedStream` 本质是携带 `KeySelectorPartitioner` 的 HASH 分区边界（`PartitionTransformation`），而非 FORWARD；② R6（plan 2322，`applyEdgePartition:2833-2843`）与 `graph-ir-and-builder-design.md` §3.2 / `stream-dsl-design.md` §6 已明确 HASH 边界可按目标并行度扩缩容，且路径 B（`StreamModelNormalizer`）将 `<keyBy>` 摊平为 HASH 边天然放行，旧守卫造成路径 A 与设计及路径 B 的直接矛盾。同步更新 `TestPerTransformParallelismWiring#keyedStageResizesPartitionBoundaryToDeclaredParallelism`。
- **FDP-12（路径 A requirements 校验器对齐 GraphIR 全枚举）**：`StreamModelDslBuilder#validateDeclaredRequirements` 改为复用 SSOT `GraphIRContracts.parseRequirement` + `GraphIRContracts.validateRequirements`（覆盖全部 20 项枚举、processing guarantee 互斥、`INCREMENTAL_CHECKPOINT`/`UNALIGNED_CHECKPOINT` 依赖 `DURABLE_CHECKPOINT`），同时保留 `TWO_PHASE_COMMIT_SINK` 与已解析 sink bean 的构建期一致性校验。钉：`TestWi12RegistryFamilies#fullGraphRequirementEnumAndCombinationRulesAligned`。
- **FDP-13（路径 B 统一 typed reject `<params>`）**：`StreamModelNormalizer` 在 `buildSources` / `buildSinks` / `buildOperators(custom)` 检测非空 `<params>` 子元素即 typed 拒绝（`IllegalArgumentException`），与路径 A（`failFastOnUnsupportedSourceConfig` / `failFastOnUnsupportedSinkConfig` / `AdvancedTransforms`）语义统一，移除死数据复制 `childParams`；并同步更新语料基线 `stream-corpus-normalize-baseline.properties` 中刻意声明 `<params>` 的负样本 `test-loc-bad-source-config.stream.xml` 为 `invalid-fixture`。钉：`TestStreamModelNormalizer#declaredParamsTypedRejectOnSourceSinkCustom` + `TestStreamCorpusNormalizeBaseline`。

