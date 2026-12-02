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
- AR-2（progressMarker 消费端 vs 移除）：**裁定 = 接通消费端**。理由：commit 4ef8679dbf 声明意图即 per-record progress 接 liveness 通道，wiring 面（StreamTaskInvokable wireMailboxToHeadSource → setProgressMarker）已存在且被调用，唯一缺口是 run loop 不调 marker——补 `markProgress()` 每记录调用即闭合，删字段反而丢失 liveness 能力。钉：`TestSourceReaderOperatorProgressMarker`（移除调用即红）。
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
