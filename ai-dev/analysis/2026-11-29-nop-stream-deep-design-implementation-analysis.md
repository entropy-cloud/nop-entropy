# 2026-11-29 nop-stream 深度设计-实现核查分析报告

> Type: analysis（设计目标达成度 + 实现质量核查）
> Scope: `/Users/abc/app/nop-entropy/nop-stream/` 全 13 子模块（~1940 Java 文件），含工作区未提交 WIP「Parallel2Pc recovery protocol residual fix」（12 文件 +572/-22 + 4 新文件）
> Method: 5 个并行核查 agent（core 执行与检查点 / runtime 部署与恢复 / CEP-Window-Time / flow-sql-connectors-rocksdb 九模块 / 历史审计基线核验），设计锚点 = `ai-dev/design/nop-stream/00-vision.md`（5 成功标准、8 约束、15 设计不变量）
> Dedup baseline: invariant-loop 三 Cycle 全部 P0/P1（2026-08-12/13）+ 15 份 nop-stream roadmap backlog
> 关联审计: `ai-dev/audits/2026-11-29-deep-audit-nop-stream.md`（深度审计）、`ai-dev/audits/2026-11-29-open-audit-nop-stream.md`（开放式审计）——本报告为其输入基线

---

## 一、设计目标达成度总评

**总评：设计目标整体达成度高，无 P0 级「设计目标未达成」。** 两条保留意见：

1. 恢复语义的**证据级闭合**未完成——今天工作区的 Parallel2Pc WIP 主链结构闭合但边界路径有缺口（见 §三 WIP 节）且零测试、多 JVM 权威门禁无绿色证据（DA-F3）。
2. 恢复语义的**transport 泛化**未完成——协议只对 `PollingJdbcMessageService` 单一实现闭合（DA-F2/F4）。

### 逐条成功标准（vision §二）

| # | 标准 | 达成度 | 证据 |
|---|------|--------|------|
| 1 | Java DataStream API 构建 source→window/aggregate→sink 并正确执行 | ✅ 达成 | `env.execute` 统一走图模型路径；backlog 多轮 E2E 绿 |
| 2 | GraphIR 唯一 canonical 入口（Java API/XDSL/SQL 三路归一） | ✅ 达成 | `StreamModelDslBuilder`/`StreamModelNormalizer`/`StreamSqlCompiler` 三路归一 normalize 实证；`<sqlTransform>` WI9 于 2026-11-29 收口（但 sql owner doc 未同步，DA-F1） |
| 3 | Checkpoint 从 durable epoch 恢复、savepoint 显式入口、端到端 exactly-once 可独立验证 | ⚠️ 主路径达成、边界与证据未闭合 | restore 链（manifest→deploy→重订阅→2PC fence）逻辑自洽；缺口 = WIP 边界路径（§三）+ design-goal-closure WI10–WI18（恢复终止 P0 族）全未开工 |
| 4 | DISTRIBUTED 多 TaskManager、三面分离 | ✅ 达成 | launch 双 main、`IStreamTaskRpcService`/`IMessageService`/编排面分离与设计档一致；`mvn compile` 绿 |
| 5 | CEP 独立使用 + 接入统一状态后端 | ✅（限 Memory）达成 | CEP×RocksDB 为**代码级 typed 强制拒绝**（CepOperator.java:622-632）而非纸面声明，与 owner doc 能力边界一致 |

### 15 条设计不变量（vision §八）

抽查面全部未发现违反；重点验证：#4 barrier 由 source 读取线程注入（ mailbox/read 循环结构一致）、#5 manifest durable 前 sink 不 commit（`TwoPhaseCommitSinkFunction` restored-epoch fence 在案）、#7 语义不降级（capability 矩阵与实例返回值双面对齐抽查 4 端点全一致）、#8 fencing（restored-epoch fence + supervision unwire/wire 对偶）。

### 历史修复真实性（基线核验 agent 专项）

三轮 invariant-loop 审计的 **25+ 项 P0/P1 全部在当前代码实证在位**（claimed-but-missing = 0，still-open = 0），含抽查实跑：CEP elementQueueState JSON round-trip 回归 4/4 绿、ContainerValue 单元 5/5 绿。修复非纸面。

---

## 二、存量代码发现汇总（跨 agent 去重后）

严重度分布：P0 = 0；P1 = 1（存量）+ 3（WIP，见 §三）；P2 = 14；P3 = 3。

### P1（存量）

| # | 发现 | 位置 | 说明 |
|---|------|------|------|
| DA-F1 | sql owner doc 反向误导：`<sqlTransform>` IR 通路已落地，owner doc 仍声明 typed fail 不可用 | `docs-for-ai/03-modules/nop-stream-sql.md` §1/§6 vs `SqlIrExpander.java:43-58` | 代码正确、文档会阻断合法用法；WI9 收口链的文档同步义务未登记 |

### P2（存量，全部为新发现，已对照 backlog 去重）

| # | 发现 | 位置 |
|---|------|------|
| DA-F6 | `ContainerValueCodec.isWrapperMap` 与用户数据键碰撞无防护（保留键 `nopContainerType`/`nopItems` 无转义/拒存） | `ContainerValueCodec.java:157-165` |
| DA-CEP2 | owner doc「能力边界」未显式声明 bufferedEvents restore 弱化（代码自述已声明） | `CepOperator.java:206-209` vs owner doc :38-40 |
| DA-CEP3 | CEP elementQueue 单桶异构元素仅首元素类型被恢复（同质性假设未声明） | `ContainerValueCodec.java:116` |
| DA-CEP4 | JavaStreamSerializer 不可序列化负例在测试中以裸栈日志出现，未 `assertThrows` 收口 | CEP 测试日志 |
| DA-WIN1 | `applyRestoredActiveWindowSnapshot` 恢复键未按 keyType 重物化（Integer/Long 漂移 → equals 失配），与已修 timer/key-class 同构，可复用 `StateKeyRematerializer` | `WindowOperator.java:766-775` |
| DA-F2 | connector-design §8.4 ADR 表两项翻转（batch-loader/debezium parallelism）无 supersession 注记 | `connector-design.md` |
| DA-F3 | 限速参数同名跨连接器 kind 不一致（kafka=STRING 手工 parse vs file=INT） | `KafkaSourceConnectorFactory.java:63-67` vs `FileSourceConnectorFactory.java:43-49` |
| DA-F4 | JDBC 2PC 台账 namespace 缺省回落 tableName（仅 WARN），削弱跨 sink 防碰撞守卫 | `JdbcTwoPhaseCommitSink.java:523-527` |
| DA-F5a | flow normalize `rateLimitRowsPerSecond` 裸 `NumberFormatException` 无错误码/位置锚定 | `StreamModelNormalizer.java:620-621` |
| DA-F5b | `<param type>` 声明全链路零消费且不校验（同族 outputType/inputType 均零消费即 typed fail） | `stream.xdef:184,262,277` vs `StreamModelNormalizer.childParams:862-866` |
| DA-F7 | container decode warn-and-continue vs timer key fail-fast 语义不对称（R6 已裁定留痕，列复查建议） | `ContainerValueCodec.java:254-289` |
| DA-F8 | 异构容器首元素类型代表全容器——已知取舍但 state-encoding 设计档未明示 | `ContainerValueCodec.encode:86-118` |

### P3（存量）

- DA-F6b（信息级）：Avro `getLatestSchema` 并发回填 `put` 而非 `putIfAbsent`（语义无损，与文档措辞不一致）。

---

## 三、未提交 WIP「Parallel2Pc recovery protocol residual fix」专项评估

两路 agent（core / runtime）独立核查，发现交叉印证一致。

### 链路四环判定

capture（`InputGate.captureChannelCursors` → per-barrierId `cursorThroughBarrier`）→ persist（`setChannelCursors` 搭载既有 ACK→storage 链）→ restore（`GraphModelCheckpointExecutor` → `RemoteTaskDeploySupport.activateRestoredInputSubscriptions`，JSON key 归一化在案）→ resubscribe（`subscribeFromCursor` 排他下界 `id > barrierId`，跳过 legacy bootstrap）+ 源面抑制（`RecoveryTailResumeSource.resumeAtTail`）。**主路径（全 channel 存活 aligned 完成）结构闭合，`mvn compile` 绿。** stub 覆盖核验：全仓唯一主源子类 `RemoteInputChannel` 已 override，无缺口。

### WIP 缺陷（合并去重后 3 P1 + 4 P2 + 2 P3）

| # | 级 | 发现 | 位置 |
|---|----|------|------|
| WIP-1 | **P1** | cursor capture 只接一条完成路径：`markFinishedChannel`→`emitCompletedAlignment`、`emitPendingBarriers`、aligned→unaligned 回退（`switchToUnalignedAndEmit`）均**无 capture**——经这些路径完成的 checkpoint 恢复时回退 from-start 全量重放，恰好重新引入本 fix 要治的 duplicate-commit 面 | `InputGate.java:1206-1213 / :843-851 / :940-985` vs `:1146` |
| WIP-2 | **P1** | 部分/全部游标缺失 = 静默混合回退（仅 INFO 日志）；且协议仅对 `PollingJdbcMessageService` 闭合——`DataPlaneMessageServiceAdapter` 不转发 `CursorStartSubscribe`/`DispatchIdAwareMessageConsumer`，该形态整面静默降级，违反 no-silent-no-op 纪律 | `RemoteTaskDeploySupport.java:305-309`、`DataPlaneMessageServiceAdapter.java:111-163` |
| WIP-3 | **P1** | 零新增测试 + 权威多 JVM 门禁 `TestParallel2PcMultiJvmE2E` 在 runbook 记录为红且无 post-WIP 绿色证据——实现闭合、证据未闭合 | 无测试文件；`distributed-runbook.md:354-361` |
| WIP-4 | P2 | `setChannelCursors` 用 `mostRecentInFlight()`，aligned 多 in-flight 下有错 epoch 竞态（`setChannelState` 依赖的单 in-flight 前提在 aligned 路径不成立） | `CheckpointBarrierTracker.java:460-467` |
| WIP-5 | P2 | `getInputGate()==null` 时静默 return——deferred channel 永不激活、任务无超时停摆 | `RemoteTaskDeploySupport.java:280-282` |
| WIP-6 | P2 | 游标表 trim 魔数 `barrierId - 8` 无契约依据 | `RemoteInputChannel.java:~744` |
| WIP-7 | P2 | `INPUT_CHANNEL_CURSORS_KEY` 裸字符串跨层契约无注册表/schema 保护 | `CheckpointBarrierTracker.java:52` |
| WIP-8 | P3 | 重复 javadoc 整块 ×2（`RemoteTaskDeploySupport.java:262/:271`）、`PollingJdbcMessageService.java:93` 类声明缩进破坏、`SubtaskPlanBuilder.java:108-127` javadoc 位置漂移 | 同左 |

### 流程归属

WIP 是 plan 2591「Deferred But Adjudicated」残留的合法承接，但 successor roadmap/plan 未立项（「代码先于登记」半悬空态）；且 diff 混入 2 个无关 `nop-tools/nop-ib` 文件，交付时必须剔除。姊妹 open bug：`ai-dev/bugs/2026-11/2026-11-29-takeover-recovery-convergence-open.md`（S1 takeover 零输出）。

---

## 四、打过地鼠风险区（第二轮审计靶区，继承基线核验 + 本轮验证）

1. **JSON serde 重物化族第五变体**：key→timer key→MapState 容器值已修三轮；本轮 WIN-1（activeWindows 恢复键）正是同族第四变体实证。剩余面：MapState 内层 key（P2-15-01b）、NFAState PriorityQueue（P2-INV-6）、RocksDB 分组键碰撞（AR-19）。
2. **接线/触发完整性第四层**：CEP PT 定时器不做快照（1930-open AR-02，本轮未推翻，仍在）；通道 watermark 不进 checkpoint（P2-INV-7）。
3. **状态生命周期只增不删族**：FIRE 不清、merge purge 不 clear、pane 键错位、AR-20 toString 键仍 open。
4. **恢复路径 × 组合机制**：本轮 WIP-1/WIP-2 即属此族新实例。
5. **connector「声明 ≠ 实现」族**：本轮抽查 4 端点 capability 双面对齐 ✅，但 fallback 路径（DA-F4）与 adapter 转发面（WIP-2）是新的「第二张脸」。

---

## 五、结论与后续

- 设计目标：**达成度高**；15 不变量抽查零违反；历史修复全部实证在位。
- 需收口的三件事：① WIP 按 WIP-1~3 补边界语义 + 测试 + 绿色证据后才能交付（建议以 successor plan 承接）；② DA-F1 owner doc 同步；③ P2 批量按族入 backlog。
- 本报告移交 `ai-dev/audits/2026-11-29-deep-audit-nop-stream.md`（维度深审）与 `2026-11-29-open-audit-nop-stream.md`（对抗性开放式审计）作为基线，两份审计需独立探索新面而非复述本报告。
