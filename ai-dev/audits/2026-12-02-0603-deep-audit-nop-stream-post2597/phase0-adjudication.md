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

- AR-1 修复选型（接口能力查询 vs instanceof 双分支）：**待 Phase 1 执行时裁定并回填本文件**。
- AR-2（progressMarker 消费端 vs 移除）、REG-8（null-output run vs fail-fast）、BS-2（onMerge fail-fast vs 合并语义）、EPOCH-ATTACH-C（fail vs 挂更早已知）：**待各 Phase 执行时裁定并回填**。

## 对 Phase 1~5 的对齐指令

1. FDP-2 从 Phase 3 的 P1 项改记为 P2（bean/xpl 形态立案改写），仍在 Phase 3 IR 闭环内处理。
2. FDP-11/12/13 移入 Phase 5（P3）；FDP-15 驳回，从 Phase 5 移除。
3. AR-7 与 REG-10 合并为一个工单（Phase 5）。
4. REG-9、BS-4 修复前先补动态验证；若动态验证不成立，按驳回处理并在本文件追加记录。
