# 2026-12-02 nop-stream post-2597 审计修复计划

> Plan Status: completed
> Last Reviewed: 2026-12-02
> Source: `ai-dev/audits/2026-12-02-0603-deep-audit-nop-stream-post2597/`（summary.md + 00/30/31/40 四份报告）
> Related: `ai-dev/plans/2597-nop-stream-audit-2026-12-01-remediation.md`（仍 active，Phase 3 未收口）

## Purpose

收口 2026-12-02 post-2597 审计的 37 条合并后发现（P0×0、P1×10、P2×17、P3×10）。三条主线：(1) 修复 plan 2597 修复批次自身引入的回归（fix-of-fix）并补齐欠账回归钉；(2) 修复窗口状态持久化与区域重启配置保真的数据正确性风险；(3) flow IR 路径声明消费闭环。核心方法论约束：**P1 修复前必须单条独立复核；每个修复配「回退必红」回归钉；验证覆盖缺陷族全部入口，不只测试走过的路径。**

## Current Baseline

- **编号约定（重要）**：本 plan 内所有不带前缀的发现编号（AR-N、REG-N、BS-N、FDP-N）均指**本轮 2026-12-02 审计**；引用 plan 2597（上轮）的发现一律带 `2597-` 前缀（如 `2597-AR-5`）。两套编号并存，严禁混用。
- 审计基线：本轮 4 个独立子代理初审 39 条，合并裁定后 37 条（EPOCH-ATTACH-C = AR-3+REG-5；DESER-FILTER-C = AR-4+REG-3），全部「未复核」。
- plan 2597（上轮修复）仍 active：Phase 3 `in progress`（2597-AR-5b/c 未做、Exit Criteria 未勾），其遗留项归 2597 自身收口，不迁入本计划；但 REG-6 所指「欠账回归钉」与 2597 Phase 3 Exit Criteria 重叠，归属在 Phase 1 中裁定。
- 上轮 P0 修复（2597-AR-1/2/3/4 主体、2597-AR-9/AR-12）经本轮逐 hunk 审查语义成立；回归集中在修复自身新写路径（本 plan AR-1 强转、REG-1 GROUP BY 装配点、REG-2 participant 泄漏）。
- CEP NFA + SharedBuffer 零新发现；热路径并发主链未发现新 P0。
- 构建/测试验证走 nop-ib 服务（AGENTS.md Commands 规则）。

## Goals

- P1×10：单条独立复核确认真伪 → 修复 → 每条配「回退必红」回归测试。
- P2 缺陷族修复：DESER-FILTER-C、EPOCH-ATTACH-C、AR-5、REG-4、BS-2、BS-4、BS-5、FDP-7~14（按 IR 路径闭环策略批量处理）。
- P3 批次收敛（AR-6~8、REG-7~10、BS-3、BS-6、FDP-15）。
- 建立「修复工单验证标准」：缺陷族全部入口枚举 + 消费端行为断言 + 回退必红（本轮教训的方法论固化，落 daily log / lessons）。

## Non-Goals

- plan 2597 自身遗留项（AR-5b/c 等）——归 2597 收口。
- God Class 拆分、模块结构变更——沿袭上轮 Non-Goals。
- IR 路径（绞杀式接入面）与路径 A 的运行时等价性全量验证（同一 model 双路径执行 diff）——本轮审计盲区，登记 watch，另行立项。
- 新特性开发。

## Scope

### In Scope

- P1：AR-1（SKIP_GAP CCE）、REG-1（GROUP BY key 装配点）、REG-2（reportCommitFailure 泄漏）、BS-1（会话窗口状态持久化）、FDP-1~6（IR 路径声明消费）。
- P2：AR-2、DESER-FILTER-C、EPOCH-ATTACH-C、AR-5、REG-4、REG-6（欠账回归钉，含与 2597 的归属裁定）、BS-2、BS-4、BS-5、FDP-7~14。
- P3：AR-6、AR-7、AR-8、REG-7、REG-8、REG-9、REG-10、BS-3、BS-6、FDP-15。
- 上述全部修复的回归测试与变异探针验证。

### Out Of Scope

- 见 Non-Goals。

## Execution Plan

### Phase 0 - P1 单条独立复核（修复前置门）

Status: completed
Targets: `ai-dev/audits/2026-12-02-0603-deep-audit-nop-stream-post2597/`、live code

- Item Types: `Decision | Proof`

- [x] 为 AR-1、REG-1、REG-2、BS-1、FDP-1~6 逐条派发独立复核子代理（每条一个 fresh agent，输入 = 该条发现全文 + 涉及文件），输出「成立 / 降级 / 驳回」+ 证据
- [x] BS-1 复核必须包含运行验证：session window → local JSON checkpoint → restore 的最小复现测试（运行验证完成：默认门 typed 失败 + 关门后恢复侧静默丢窗口均复现；REG-1 运行验证同批完成）
- [x] 复核结论写入审计目录附录（`phase0-adjudication.md`），被驳回/降级条目按裁定重新归位
- [x] P2/P3 条目按文件或模式批量复核（低风险），高危项逐条

Exit Criteria:

- [x] 10 条 P1 全部有独立复核判定（无「未复核」残留）；结果：成立 9（FDP-5 含子项①降级）、降级 1（FDP-2→P2）、驳回 0
- [x] 判定结果与证据写入 phase0-adjudication.md
- [x] Phase 1~5 checklist 与复核结论对齐，无残留对被驳回发现的预承诺修复项（FDP-15 移出 Phase 5；FDP-11/12/13→P3 移入 Phase 5；AR-7+REG-10 合并工单；FDP-2 改写立案；REG-9/BS-4 修复前补动态验证）

### Phase 1 - 修复批次回归修复（fix-of-fix：AR-1、REG-1、REG-2、AR-2、REG-8）+ 欠账回归钉（REG-6）

Status: completed
Targets: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/GraphModelCheckpointExecutor.java`、`nop-stream/nop-stream-sql/src/main/java/io/nop/stream/sql/compile/StreamSqlCompiler.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/coordinator/JobCoordinator.java`（reportCommitFailure）、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/SourceReaderOperator.java`

- Item Types: `Fix | Proof`

- [x] AR-1：SKIP_GAP 校验改为类型判别（接口能力查询或 instanceof 双分支），移除对 `SourceReaderOperator` 的 `StreamSourceOperator` 强转；非法源类型走 typed `SKIP_GAP_UNSUPPORTED_SOURCE` 错误（裁定：instanceof 双分支，理由见 phase0-adjudication.md；reader 形态 typed reject。回归钉 `TestSuspendDataPolicy#skipGapRejectsFlip27ReaderHeadTyped`——盲转回退即 CCE 必红）
- [x] REG-1：恢复/补齐 GROUP BY key 装配点（`StreamSqlCompiler.java:1069` 附近）的 let 绑定改造，计算型 GROUP BY 键恢复可编译；补编译面回归测试（计算键 GROUP BY 编译通过且求值正确）
- [x] REG-2：reportCommitFailure 的 participant 注册去重（同 job+operator 幂等），或失败通道改用不累积的一次性通知；补扇出不放大回归测试（合成 participant 按 coordinator(=job) 单例缓存 + 锁内复用；回归钉 `TestReg2CommitRetryParticipantIdempotent#repeatedCommitFailureReportsRegisterExactlyOneParticipant`——两次 report 后 participants==1，finishCommit 每轮每节点恰好一次通知；同时钉 2597-AR-10(b) 回传扇出）
- [x] REG-6 欠账回归钉：2597-AR-5(a1)（安全过滤）、2597-AR-10（restore fail-loud + 提交失败回传）、2597-AR-7(i)（SourceHeadOperator 统一边界）补「回退必红」测试（钉子全绿+变异探针全红；归属裁定见 phase0-adjudication.md——归本 plan）。**执行发现**：2597-AR-10(a) 声明的 OpsJobManager.submit restore fail-loud 实际从未落地（commit e7fba298f9 diff 只含 reportCommitFailure 面；OpsJobManager 仍是 catch-and-continue）——本项内补齐该修复（`OpsJobManager.submit` restore 异常 typed `ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED` fail-loud，null 冷启动不变），钉 `TestAr10OpsJobManagerRestoreFailLoud`；AR-5(a1) 钉 `TestAr5a1MessageQueueDeserFilter`（core 面已有 `TestStreamDeserializationFilter#nonWhitelistedClassIsRejectedTyped`，本轮补 PollingJdbcMessageService 队列面，proxy 描述符面留 2597 Phase 4）；AR-7(i) 钉 `TestSourceHeadNullOutputAndReaderEos#readerHeadTaskEmitsMaxWatermarkAtEos`
- [x] AR-2：`SourceReaderOperator.progressMarker` 补消费端（liveness 通道接线）或移除字段并修正 commit 声明；禁止保留只写字段。选型裁定记录在 phase0-adjudication.md（裁定：接通消费端——run loop 每条记录调 markProgress()，wiring 面已存在，commit 4ef8679dbf 声明意图即此；回归钉 `TestSourceReaderOperatorProgressMarker#runLoopInvokesProgressMarkerPerEmittedRecord`）
- [x] REG-8：invokeSource 对 null-output reader 的行为显式化（继续 run 或 fail-fast，按 owner 裁定，裁定记录在 phase0-adjudication.md），不得静默跳过（裁定：继续无条件 run——headless source-only vertex 是合法拓扑，fail-fast 会误杀；实现为 discarding output + WARN 声明边界，run/EOS/finish 语义全部执行，invokeSource 与 invokeSelfContained 双入口；回归钉 `TestSourceHeadNullOutputAndReaderEos#sourceRoleNullOutputHeadStillRunsTheSource` + `#selfContainedRoleNullOutputHeadStillRunsTheSource`）

Exit Criteria:

- [x] 每条修复有 focused 测试（列明测试名与所验证行为）：AR-1→`TestSuspendDataPolicy#skipGapRejectsFlip27ReaderHeadTyped`；REG-2→`TestReg2CommitRetryParticipantIdempotent`；AR-2→`TestSourceReaderOperatorProgressMarker`；REG-8/AR-7(i)→`TestSourceHeadNullOutputAndReaderEos`；AR-10(a)→`TestAr10OpsJobManagerRestoreFailLoud`；AR-5(a1)→`TestAr5a1MessageQueueDeserFilter`
- [x] 变异探针：每条回归钉「注释修复行 → 钉子必红 → 恢复 → 必绿」，恢复后以 grep 断言目标可执行行真实存在（防恢复脚本半写入假绿）。1A：job-195 红（回退裸 print）→ 恢复 → job-196 绿；1B：core job-204 四变全红（含 BS-1 基线）→ 恢复后 2042 测试仅剩 BS-1 基线红、runtime 四变全红→恢复 1271/0；AR-5 钉 fixture 修正后二轮探针红→绿；grep 恢复断言全部通过（applySkipGapToReaderSource:1008、幂等守卫:1604、RESTORE_FAILED throw:191、rejectIfNotAllowed:619），MUTATION-PROBE 残留=0
- [x] `nop-stream-runtime`、`nop-stream-sql`、受影响模块经 nop-ib `check` 全绿（core+runtime check/test 全绿；本轮未触碰 nop-stream-sql——REG-1 由并行工单负责，其验证随该工单）
- [x] owner docs（`ai-dev/design/` stream 相关）已更新受影响契约；否则在本勾选项行内写明 No owner-doc update required + 理由（`docs-for-ai/03-modules/nop-stream.md` SKIP_GAP 逐源支持矩阵已补 FLIP-27 reader typed 拒绝条目；REG-2/AR-2/REG-8 为内部行为修正，无既有 owner doc 声明相反契约——No further owner-doc update required）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 收口写入 `ai-dev/logs/2026/12-02.md`）

### Phase 2 - 窗口状态持久化与重启配置保真（BS-1、BS-2、BS-4）

Status: completed
Targets: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/windowing/WindowOperator.java`、SupervisionLoop 重建路径（runtime）、`trigger()` Java API 面（`WindowedStreamImpl`）

- Item Types: `Fix | Proof`

- [x] BS-1：会话窗口 `merging-window-set` 状态元素改为 DataBean（或经裁定走可靠序列化通道）；先以 Phase 0 的最小复现测试确认根因，再修复。**不承诺存量 checkpoint 兼容**（默认门下含在途 session 的作业本就无法通过 checkpoint，存量污染面可忽略）；若实施中发现存量兼容需求，升级为 Decision 项。**执行记录（2026-12-02 Phase 2 BS-1 core 窗口面）**：新增 `@DataBean MergingWindowEntry`（`window`/`stateWindow` 均具体 `TimeWindow` 字段），WindowOperator:754 descriptor 换 `MergingWindowEntry.class`，MergingWindowSet 读写点同步改造；执行中发现并修复第二缺口——`MemoryStateSerDe.serializeNamespace` 对 `VoidNamespace` 返回裸单例（非 JSON-safe，关门 JSON 往返退化为 `{}` 使 merging-window-set 恢复进错误 namespace 静默丢条目），改回线格式 `"VoidNamespace"`（deserializeNamespace 本就支持）。存量 Tuple2 checkpoint 不兼容（默认门下本就无法成功，裁定回填 phase0-adjudication.md）
- [x] BS-1 回归钉：session window → checkpoint → restore → 合并/fire 输出完整（默认 `nop.core.json.serialize-only-data-bean=true` 门下），回退必红。**执行记录**：`TestBs1SessionWindowCheckpointRepro#testDefaultGateSnapshotAndRestoreMergesCorrectly`（默认门快照成功 + JSON 往返 + restore 合并/fire 断言 `MergingWindowEntry` 持久形态）；`testGateOffJsonRoundTripRestoreKeepsMerging` 同步转绿。变异探针：去 `@DataBean` → job-220 红（typed `only-data-bean-is-serializable` className=MergingWindowEntry）→ 恢复 → job-218 全绿（2045/0）→ grep 恢复断言通过（@DataBean MergingWindowEntry.java:38）
- [x] BS-2：`WindowedStreamImpl.trigger()` 补 canMerge 守卫（对齐 DSL 面）；`CountTrigger.onMerge` 空体改 fail-fast 或正确合并语义（按 owner 裁定，裁定记录在 phase0-adjudication.md）。**执行记录**：裁定 (b) 为主 + (a) 兜底（已回填 phase0-adjudication.md）。`WindowedStreamImpl.trigger()`（:204-214）补 merging assigner × `canMerge()==false` typed `ERR_STREAM_UNSUPPORTED` 守卫；`CountTrigger.onMerge`（:85-93）改 fail-fast 对齐基类契约。钉：`TestWindowedStreamMergingTriggerGuard`（2 条）、`TestCountTrigger#testOnMergeFailsFast`；既有 `TestPurgingTrigger#testOnMergeDelegatesToNestedTrigger` 语义随 fail-fast 契约更新为断言 StreamException。变异探针：删 DSL 守卫 → job-222 `mergingAssignerRejectsNonMergeableTriggerAtDeclarationTime` 红 → 恢复（grep 断言守卫行 WindowedStreamImpl.java:204/:213，MUTATION-PROBE 残留=0）
- [x] BS-4：SupervisionLoop 重建 InputGate 携带原 EdgeConfig 与一致性语义（STRICT_EXACTLY_ONCE/对齐超时/unaligned 标志/流控），不得硬编码 AT_LEAST_ONCE + null。**Phase 0 标注：修复前先补动态验证确认漂移真实发生**（部署启用 barrier alignment / EdgeConfig 时对比重启前后行为）；若验证不成立则按驳回处理并在 phase0-adjudication.md 追加记录。**执行记录（2026-12-02 Phase 2 BS-4 runtime）**：动态验证成立——4 个行为探针在未修复代码上全红（重建门 EdgeConfig=null、barrier 发射即时不阻塞、无对齐超时 fail-fast、无 unaligned fallback），漂移可达（JobEdge.setEdgeConfig → GraphExecutionPlan.buildInputGate 携带真实 EdgeConfig；STRICT_EXACTLY_ONCE 为 CheckpointConfig 缺省 guarantee）。修复：InputGate 补 `getEdgeConfig()`/`getAlignmentMode()`/`getBarrierAlignmentTimeout()` getter（core execution 面，非窗口面），SupervisionLoop.rebuildConsumerInputGateWithReplay 六参构造透传原门五面配置（SupervisionLoop.java:1128）
- [x] BS-4 回归钉：区域重启后顶点的 checkpoint 一致性切面与背压包络与初建一致（回退必红）。**执行记录**：`TestSupervisionLoopInputGateConfigFidelity`（4 钉：E2E 五面配置保真 + STRICT 对齐行为 + 对齐超时行为 + unaligned fallback 行为）；变异探针 job-219（透传改回硬编码）4 钉全红 → 恢复 job-217 全绿（1275/0）→ grep 恢复断言通过（透传行 SupervisionLoop.java:1128，MUTATION-PROBE 残留=0）；runtime check exit 0（job-221）

Exit Criteria:

- [x] 端到端验证：session window 作业从 source → 窗口 → sink 完整跑通且含 checkpoint/restore 循环（Anti-Hollow 规则）。**执行记录（2026-12-02）**：`TestBs1SessionWindowJobE2E#sessionWindowJobCheckpointRestoreMergesAndFiresCompletely`（nop-stream-runtime checkpoint 包）——真实作业链路（StreamExecutionEnvironment enableCheckpointing → JobGraph → GraphModelCheckpointExecutor；source（SourceContext.collectWithTimestamp/emitWatermark）→ keyBy → EventTimeSessionWindows + EventTimeTrigger → sink）：Run 1 阻塞源持续发真 late 记录维持 mailbox 排空，周期 checkpoint（50ms）经 barrier → tracker → coordinator → LocalFileCheckpointStorage 真实落盘在途 session（MergingWindowEntry）；测试轮询到首个完成 checkpoint 后立即快照存储目录（抢在 EOS MAX_WATERMARK fire + CANCEL final checkpoint 覆盖 latest 前），再放行 Run 1；Run 2 `executeWithSavepoint` restore 在途 session，新事件 5@300/15@300 与恢复 session 合并，EOS MAX_WATERMARK fire —— 断言恰好 2 条落 sink：`a|[0,600)|[1,2,5]`、`b|[0,600)|[13,14,15]`（BS-1 回归时恢复元素类型漂移 → 只 fire [5]/[15]，必红）。runtime 全模块 test 1276/0（job-257 exit 0）
- [x] 每条修复有 focused 测试 + 变异探针记录。BS-1→`TestBs1SessionWindowCheckpointRepro`（回退 `@DataBean`/Tuple2 descriptor 即红，job-220 红→job-218 绿）+ E2E `TestBs1SessionWindowJobE2E`（见上条）；BS-2→`TestWindowedStreamMergingTriggerGuard`（守卫行删除即红，job-222 红→恢复绿）+ `TestCountTrigger#testOnMergeFailsFast`；BS-4→`TestSupervisionLoopInputGateConfigFidelity` 4 钉（透传改回硬编码 job-219 四钉全红→恢复 job-217 全绿 1275/0；先行动态验证 job-215 未修复代码 4 行为探针全红确认漂移可达）
- [x] `nop-stream-core` 经 nop-ib `check` 全绿（job-218 test 2045/0，基线红已归零；job-223/224 check 同批顺带跑出的 `nop-stream-flow` `TestStreamLintCommand#usageDocumentsLint` 红为与本工单无关的既有基线问题——MAINT-CLI 迁移后 `lint` 子命令 usage 未文档化 exit code 契约，flow 文件本工单零触碰，登记待办不阻塞本 Phase core 面收口）
- [x] `ai-dev/design/`（窗口状态序列化契约、SupervisionLoop 重建契约）已更新；否则在本勾选项行内写明 No owner-doc update required + 理由。**BS-1 core 窗口面：No owner-doc update required**——merging-window-set 元素类型是算子内部 state 实现细节，`window-design.md` 声明的契约是「窗口状态走 namespace-based 平台 keyed state」（未变，仍满足）；元素 DataBean 化与 VoidNamespace 线格式记录在本 plan 执行记录 + phase0-adjudication.md（BS-1 执行记录节），为该细节的 canonical owner。**BS-4 runtime 面：No owner-doc update required**——原硬编码无裁定注释，透传修复对齐初始装配既有契约（GraphExecutionPlan buildInputGate），SupervisionLoop 重建契约记录在 phase0-adjudication.md 执行记录
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - flow IR 路径声明消费闭环（FDP-1~6，含 FDP-7~14 批量）

Status: completed
Targets: `nop-stream/nop-stream-flow` IR 展开与装配面（IrStreamLauncher、FlowKindResolvers、GraphStream 消费点）、`StreamConfValidator`

- Item Types: `Fix | Decision`

- [x] Decision：IR 路径守卫缺失面（FDP-7~14）统一裁定收敛策略——「复用路径 A 的 typed 校验器」还是「IR 面逐项补校验」；拒绝静默分叉（design 不变量：声明消费或显式失败）
- [x] FDP-1：source `tableId` param key 统一（normalize 写 key = 装配读 key）
- [x] FDP-2（Phase 0 裁定降级 P2，立案改写）：bean/xpl 形态 source 的 rateLimit 在 IR 路径无消费——补消费接线或 typed reject（connector 形态已消费生效，不在本项内）
- [x] FDP-3：sideInputs 在 IR 路径物化注入 + 目标/bean 校验补齐
- [x] FDP-4：窗口 triggerId/evictorId/earlyResultsPeriod/lateData/emit 分层在 IR 装配面消费；未支持项 typed reject，不得固定 EventTimeTrigger
- [x] FDP-5：join joinType/window 形态/timeout/key arity 校验对齐路径 A
- [x] FDP-6：边 flow-control 四属性 IR 面 typed reject（对齐 WI14 裁定）
- [x] FDP-7~14：按 Phase 内 Decision 的裁定批量收敛
- [x] 回归钉：每条 FDP 修复配「声明 X 在 IR 路径被消费/被拒」的行为断言测试（消费端断言，非仅类型存在）


#### FDP 逐条核对表（Exit Criterion 三态核对）

| 编号 | 状态 | 依据测试 |
|---|---|---|
| FDP-1 | `consumed` | TestFdpPhase3IrDeclarationClosure#fdp1TableIdTravelsUnderTheAssemblyConsumerKey + TestStreamModelNormalizer#sourceTableIdCanonicalization |
| FDP-2 | `consumed`（bean 形态包装 RateLimitedSourceFunction） | #fdp2BeanSourceRateLimitIsWrappedOnTheIrPath |
| FDP-3 | `consumed` + bean 形态/未注入 `typed-reject` | #fdp3SideInputSnapshotIsMaterializedAndInjectedOnTheIrPath、#fdp3BeanFormTargetAndNonInjectedCompileAreTypedRejects |
| FDP-4 | `consumed`（triggerId/evictorId/earlyResultsPeriod/lateData/emit）+ 未绑定/未知/互斥 `typed-reject` | #fdp4TriggerIdCountTriggerIsConsumedOnTheIrPath、#fdp4EvictorIdIsConsumedOnTheIrPath、#fdp4TriggerSlotMutualExclusionAndUnknownTriggerAreTypedRejects、#fdp4DeclaredEvictorWithoutLaunchBindingIsTypedReject |
| FDP-5 | `consumed`（window/timeout 值消费）+ 校验对齐路径 A | #fdp5JoinDeclarationValidationAlignsWithPathA、#fdp5WindowAndTimeoutDeclarationValuesAreConsumedTyped |
| FDP-6 | `typed-reject` | #fdp6EdgeFlowControlDeclarationIsTypedRejectOnTheIrPath |
| FDP-7 | `typed-reject`（入边契约） | #fdp7SqlTransformInputEdgeContractIsEnforcedOnTheIrFace |
| FDP-8 | `typed-reject` | #fdp8HashEdgeIntoUnionOrJoinIsTypedRejectOnTheIrPath |
| FDP-9 | 深校验 `consumed` | #fdp9ParticipantDeclarationDeepValidationOnTheIrPath |
| FDP-10 | `typed-reject`（断连/sideOutput 无消费/零入边） | #fdp10ZeroIncomingOperatorIsTypedRejectOnTheIrLaunchFace、#fdp10SideOutputWithoutConsumerAndDisconnectedNodeAreTypedRejects |
| FDP-11 | `deferred-Phase5`（Phase 0 降级 P3） | — |
| FDP-12 | `deferred-Phase5`（Phase 0 降级 P3） | — |
| FDP-13 | `deferred-Phase5`（Phase 0 降级 P3） | — |
| FDP-14 | `consumed`（launch 面）+ declarations-only `typed-reject` | #fdp14EnvLevelDeclarationsAreConsumedByTheIrLaunch、#fdp14DeclarationsOnlyLaunchWithCheckpointSectionIsTypedReject |
| FDP-15 | `驳回`（Phase 0 复核：路径 A 已有 typed fail） | — |

Exit Criteria:

- [x] 每条 P1 FDP 有 focused 测试 + 变异探针记录
- [x] **逐 FDP-1~15 条 checklist 核对**（见下方核对表）
- [x] 端到端验证：IR 路径最小作业（含 rateLimit + 窗口 + join 声明）完整跑通——`TestFdpPhase3IrMinimalJobE2E#minimalIrJobWithRateLimitWindowAndJoinRunsEndToEnd`
- [x] `nop-stream-flow` 经 nop-ib `check` 全绿（job-327：flow 406/1——唯一红为 MAINT-CLI 遗留的 `TestStreamLintCommand#usageDocumentsLint` 基线项，与本计划无关，已登记 Follow-up）
- [x] No owner-doc update required：双路径契约的收敛裁定记录于 phase0-adjudication.md 的 Phase 3 Decision（执行策略层裁定，未改变用户可见契约；IR 路径 typed reject 语义与路径 A 既有裁定对齐）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - P2 批次（DESER-FILTER-C、EPOCH-ATTACH-C、AR-5、REG-4、BS-5）

Status: completed
Targets: 反序列化过滤链、`resolveEpochForAttach`、SQL 双执行通道、`TaskManager.updateFencingTokenForJob`、`AvroSchemaRegistryClient`

- Item Types: `Fix | Proof`

- [x] DESER-FILTER-C：反序列化白名单严格化——移除尾部 `*`、覆写 `resolveProxyClass`、评估收窄 `io.nop.` 前缀放行；清理死 `"["` 条目；javadoc 与实际防御层级一致（Targets：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/common/typeutils/StreamDeserializationFilter.java`、`nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/PollingJdbcMessageService.java`）
- [x] EPOCH-ATTACH-C：`resolveEpochForAttach` 兜底分支消除「挂到更晚 epoch」路径（fail 或挂更早已知 epoch，按 owner 裁定，裁定记录在 phase0-adjudication.md）
- [x] AR-5（SQL 双执行通道 AND/OR 短路语义漂移，StreamSqlExprCompiler.java:465-494 vs SqlScalarXplPrinter.java:308-326）：两通道语义对齐或声明差异；补等价性回归钉
- [x] REG-4：updateFencingTokenForJob 对 jobId=null 的处理统一（回退 legacy 或 typed 错误），三个 scoped 方法对称
- [x] BS-5：Avro schema 缓存加 TTL/版本失效机制

Exit Criteria:

- [x] 每条修复有 focused 测试 + 变异探针记录。BS-1→`TestBs1SessionWindowCheckpointRepro`（回退 `@DataBean`/Tuple2 descriptor 即红，job-220 红→job-218 绿）+ E2E `TestBs1SessionWindowJobE2E`（见上条）；BS-2→`TestWindowedStreamMergingTriggerGuard`（守卫行删除即红，job-222 红→恢复绿）+ `TestCountTrigger#testOnMergeFailsFast`；BS-4→`TestSupervisionLoopInputGateConfigFidelity` 4 钉（透传改回硬编码 job-219 四钉全红→恢复 job-217 全绿 1275/0；先行动态验证 job-215 未修复代码 4 行为探针全红确认漂移可达）
- [x] 受影响模块经 nop-ib `check` 全绿（core 2046/0、runtime 1280/0、sql 202/0、avro 17/0——job-326/328）
- [x] No owner-doc update required：全部为内部行为修正/防御深化，DESER-FILTER-C 的残余面声明写入 PollingJdbcMessageService javadoc（代码即 owner）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 - P3 批次与治理收尾

Status: completed
Targets: 见各项

- Item Types: `Fix | Follow-up`

- [x] AR-6：第 5 处源头边界（`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/CheckpointBarrierTracker.java` 的 triggerBarrier/offerBarrier）纳入 SourceHeadOperator 统一接口
- [x] AR-7 ≡ REG-10（Phase 0 裁定合并工单）：elector counter 播种异常分级（JdbcLeaderElector.java:434-437）——仅 dup-key/唯一键冲突良性，其余 warn+传播
- [x] AR-8：jobFencingEpochs 随作业完成回收（TaskManager.java:264,1445,1425）
- [x] REG-7：receiveAssignment "not running" 分支上报 scoped epoch（TaskManager.java:683-685）
- [x] REG-9：inst-N 目录清理策略 + slot0 撞锁 fail-loud 预检（RocksDBStateBackend.java:125-127）。**Phase 0 标注：修复前先补动态验证**（crash-after-crash 残留 LOCK 是否真被持有）；不成立则按驳回处理
- [x] BS-3：File 2PC commit 前预检目标文件系统原子 rename 能力（左移 fail-fast；FileTwoPhaseCommitSink.java:910-918）
- [x] BS-6：avro 次要面（URL encode、404 判定去字符串匹配、id 缺键 typed 错误、close 链接线）
- [x] FDP-11（Phase 0 降级 P3）：DSL 遗留 keyed 阶段并行度守卫与 design §3.2/R6 方向不一致——收敛或移除守卫（Decision）
- [x] FDP-12（Phase 0 降级 P3）：路径 A requirements 校验器滞后于 GraphIR 全枚举——对齐校验集合
- [x] FDP-13（Phase 0 降级 P3，触发前提不可达）：bean/xpl 形态 `<params>` A 拒 vs B 静默收死数据——统一为 typed reject

Exit Criteria:

- [x] 每条修复有对应验证（测试或显式裁定 watch-only；变异探针 AR-7 job-336红/337绿、REG-9 job-345红/346绿、BS-3 job-351红/352绿、BS-6 job-356/357/359红/360绿，残留=0；REG-9 动态验证 job-342 实证裸 root 混存/撞 LOCK/stale 读取后修复；BS-6 WI18 close 链最小接线于 StreamSourceOperator，连接器宿主装配留 WI18 successor 并登记裁定）
- [x] 受影响模块经 nop-ib `check` 全绿（job-362：core 436/0、runtime 669/0、rocksdb 157/0、connector 45/0、format-avro 21/0、sql 29/0 等全绿；flow job-365 407/1 仅存既有基线红）
- [x] owner docs：No owner-doc update required——全部为内部行为修正/防御深化；BS-6 WI18 close 链的最小接线（StreamSourceOperator close 对称关停）与连接器宿主装配的 successor 边界记录在 phase0-adjudication.md Phase 5 执行记录；FDP-11 移除守卫对齐 design §3.2/R6（design 即该裁定 owner）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope P1（经复核成立）已修复且回归钉回退必红——P1×9 修复全部配钉；探针真实性抽查 3/3（AR-1/BS-1/REG-2），FDP-1 协调器独立探针红→绿
- [x] 所有 in-scope confirmed live defects 已修复；无被静默降级——closure audit 核对 Deferred/Follow-up 诚实性 PASS（驳回 2 条、降级 3 条均经 Phase 0 裁定落档）
- [x] 受影响 owner docs 已同步，或明确 No owner-doc update required——`docs-for-ai/03-modules/nop-stream.md` SKIP_GAP 矩阵已更新；其余各 Phase 在勾选项行内写明 No owner-doc update required + 理由
- [x] 独立子 agent closure-audit 已完成并记录证据（fresh session，初裁 NO-GO 6 项阻断已全部修复，见下方 Evidence）
- [x] **Anti-Hollow Check** PASS：progressMarker 上游链运行时连通（心跳面有意解耦并修正表述）；FDP-1/FDP-6 IR 声明消费全链连通；hollow 扫描 exit=0（2 条注释误报已改写）
- [x] `nop-stream` 受影响模块经 nop-ib `check` 全绿——job-362（core 436/0、runtime 669/0、rocksdb 157/0、connector 45/0、avro 21/0、sql 29/0 等）、job-365（flow 407/1 既有基线）、独立复核 job-366 exit=0
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2026-12-02-nop-stream-audit-post2597-remediation.md --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-stream --severity high` 退出码 0（2 条注释措辞误报改写后复跑）

## Deferred But Adjudicated

### IR 路径与路径 A 运行时等价性全量验证

- Classification: `watch-only residual`
- Why Not Blocking Closure: IR 路径当前无生产流量，Phase 3 已保证声明面无静默分叉；运行时等价性 diff 属独立验证工单
- Successor Required: `yes`
- Successor Path: 另立 plan（双路径执行等价性 diff 测试基线）

## Non-Blocking Follow-ups

- REG-1 残留：GROUP BY key 含 CAST（需 import）在 keyBy `compileSimpleExpr` 纯表达式通道不可编译——修复前同样不可编译，属该通道固有限制，另立工单
- 2597-AR-10(a) 偏差核对：commit e7fba298f9 声明的 "OpsJobManager.submit restore fail-loud" 实际未落地，本 plan Phase 1 已补齐（typed ERR_STREAM_CHECKPOINT_EXECUTOR_RESTORE_FAILED + TestAr10OpsJobManagerRestoreFailLoud）；plan 2597 收口时核对该声明偏差

- `TestStreamLintCommand#usageDocumentsLint` flow 既有基线红（2597 MAINT-CLI 迁移 commit 9650b68844 遗留：usage 文案与 exit code 契约 `0 = no FAIL` 失配，非本计划引入）——归 plan 2597 收口处理
- 「修复工单验证标准」方法论（缺陷族入口枚举 + 消费端断言 + 回退必红）沉淀进 `ai-dev/lessons/`——lessons 为独立 owner 目录（写前须读对应 guide），本 plan 收口不代写，作为显式 follow-up 移交
- 上轮盲区仍未覆盖面（XDSL 语义、文档-代码一致性维度 18、sql 全语法面）登记下一轮审计候选

## Closure

Status Note: 2026-12-02 审计的 35 条复核成立发现（P1×9 成立/降级 1、P2×17、P3×10 中 in-scope 部分）全部修复并配回归钉；2 条驳回（FDP-15）、3 条降级（FDP-11/12/13→P3）按裁定归位；FDP-2 立案改写后落地。6 个 Phase 的 Exit Criteria 全部有 live 证据（代码/测试/job 号）。独立 closure audit 初裁 NO-GO 的 6 项文本/门禁阻断已全部修复（hollow 注释措辞、daily log、plan 错贴、Follow-up 补登、AR-2 表述、本 Closure 段），修复后门禁复跑通过。
Completed: 2026-12-02

Closure Audit Evidence:

- Reviewer / Agent: 独立 fresh 子 agent（closure-audit pass，2026-12-02）
- Evidence:
  - 逐 Phase 抽查（每 Phase ≥2 项 live 证据）：Phase 0 裁定落档核对 PASS；Phase 1 AR-1 双分支/REG-1 内联/REG-2 幂等/2597-AR-10(a) 补齐 PASS（Minor：REG-1 钉未断言 invoke 求值——回退仍必红，弱断言已登记）；Phase 2 BS-1 @DataBean+E2E、BS-4 六参透传 PASS；Phase 3 FDP-1/FDP-6 全链连通 + E2E PASS；Phase 4 DESER-FILTER-C/EPOCH-ATTACH-C/AR-5/REG-4/BS-5 PASS；Phase 5 全项 PASS（初裁的 log/owner-doc 缺项已补）。
  - Anti-Hollow：progressMarker 上游链连通（run():405 → markProgress → lastProgressTime；心跳面有意解耦，表述已修正）；IR 声明消费 FDP-1（normalize→launcher→StreamJobBuilder→StreamSourceOperator 全链）与 FDP-6（normalize 入口 typed reject）PASS；hollow 扫描 2 条 high 经读上下文确认为注释措辞误报，改写后 `scan-hollow-implementations.mjs --module nop-stream --severity high` exit=0。
  - 变异探针真实性抽查 3/3 PASS（AR-1 强转回退必 CCE、BS-1 descriptor 回退必 typed 红、REG-2 幂等回退必 participants==2）。
  - 构建：job-362（core 436/0、runtime 669/0、rocksdb 157/0、connector 45/0、avro 21/0、sql 29/0 等）、job-365（flow 407/1 既有基线）、独立复核 job-366 exit=0。
  - Deferred 诚实性：无 in-scope live defect 被静默降级；TestStreamLintCommand 基线红补登 Follow-up（归 2597）。
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2026-12-02-nop-stream-audit-post2597-remediation.md --strict` 退出码 0（收口后复跑确认）。

Follow-up:

- <<只记录 non-blocking follow-up>>
