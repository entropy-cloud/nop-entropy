# 2648 nop-stream 正确性修复（P1 successor）

> Plan Status: draft
> Last Reviewed: 2026-12-20
> Source: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §4 T-5 及 findings/nop-stream-core-part1.md / nop-stream-runtime.md / nop-stream-flow.md
> Related: `ai-dev/plans/2646-monthly-audit-p0-remediation.md`（P0，已完成）

## Purpose

收口月度审查 T-5 主题 9 个 Major 缺陷：流引擎并行度正确性、升级兼容、反编译产物治理、IR 语义一致性，全部测试先行。

## Current Baseline

- IR 装配共享模板函数未调 `forSubtaskIndex`（`assembly/StreamJobBuilder.java:322,376`），而 `operators/StreamSourceOperator.java:247-249` 的 provider() 正确；raw DataStream API 现只走 IR 路径，Kafka/Debezium source 并行 >1 时各 subtask 消费全部分区。
- `JdbcClusterRegistry.java:441-453` 存量库提前返回导致 `ALTER TABLE ADD COLUMN instance_id`（:518-527）永不执行；该语法 MySQL 不支持且异常被 DEBUG 吞。
- `RemoteInputChannel.java` 整文件被反编译产物覆盖（引入提交 675cfa9832）；`:437,245-250,466-478` onDispatch 无条件入队 id + 一元素弹一 id → checkpoint 游标偏小、恢复重复回放。
- `SupervisionLoop.java:846-847` 对 provider-held 顶点 `getOperatorChains().get(0)` 抛 IOOBE（同族在 `RemoteGraphExecutionPlanBuilder:339` 已分支）。
- STRICT_EXACTLY_ONCE / DURABLE_CHECKPOINT 判定与错误文案在 `GraphModelCheckpointExecutor.java:1934-1959` 与 `GraphRequirementsConsumptionMatrix.validate`（:143/:206/:347 调用）各写一份。
- flow：`FlowKindResolvers.java:153-160,189-198,229-232` join left/right 按 stream id 排序、与 DSL 声明序（`AdvancedTransforms.java:698`）不一致 → LEFT join/超时语义互换；javadoc 声称不改输入但原地改写共享 IR；`getPartitioning()` 未判空。
- `SqlIrExpander.java:42-68` 遍历替换前收集的 detached `<sqlTransform>` → 组合声明恒抛 "found 0"（legacy 路径不受影响）。
- `StreamModelNormalizer` 约 50 处抛 JDK `IllegalArgumentException`/`UnsupportedOperationException` 且消息中英混排。
- `ISqlStreamCompiler.java:63-71` SPI 删除抽象方法 + 新增抽象方法，第三方实现源码+二进制不兼容（仓内唯一实现已同步）。

## Goals

- 上述缺陷全部红→绿修复；并行度正确性有端到端测试（source 并行 >1 时分区互斥消费）。

## Non-Goals

- RemoteInputChannel 游标语义重构之外的 checkpoint 体系改造。
- SPI 兼容性回补的全面 API 治理（只处理本缺陷并登记 CHANGELOG，见 Phase 4）。
- Minor/Nit 级 findings（见 findings 文件）。

## Execution Plan

### Phase 1 - source 并行度正确性（forSubtaskIndex）

Status: planned
Targets: `nop-stream/nop-stream-core`（StreamJobBuilder 装配 + provider 委托）

- Item Types: `Fix | Proof`

- [ ] 红测试：IR 路径装配 parallelism>1 的 source，断言各 subtask 的 provider 输出（subtaskIndex 分区投影）互斥覆盖全部分区——修复前共享模板函数失败
- [ ] 修复：装配统一委托 `operator.provider()`（与 StreamSourceOperator.provider 一致），删除共享模板函数路径
- [ ] 端到端验证：`env.addSource(Kafka/memory source, parallelism=2) → sink` 完整跑通且两 subtask 分区互斥、无重复（Anti-Hollow 规则 #22）

Exit Criteria:

- [ ] 红→绿证据记录；nop-stream-core focused tests 全绿（nop-ib）
- [ ] **端到端验证**完成（入口 addSource → sink 输出）
- [ ] No owner-doc update required
- [ ] daily log 条目已更新

### Phase 2 - JdbcClusterRegistry 升级迁移

Status: planned
Targets: `nop-stream-runtime`（JdbcClusterRegistry ensureTables/迁移）

- Item Types: `Fix | Proof`

- [ ] 红测试：预置「缺 instance_id 列」的存量表 schema——修复前 SELECT/registerNode 报错；修复后补列成功
- [ ] 修复：迁移 DDL 移出提前返回路径；方言化（MySQL 用条件判断 ALTER，H2/PG 可用 IF NOT EXISTS）；失败不再被 DEBUG 吞（warn + 明确错误）
- [ ] 方言回归：H2 与 MySQL 方言各一测试（MySQL 可用方言 mock/兼容层，不强依赖真实 MySQL）

Exit Criteria:

- [ ] 红→绿证据；存量库升级路径 focused test 绿
- [ ] 方言行为测试通过
- [ ] No owner-doc update required（升级注意如 owner doc 有部署章节则补一行，否则 No owner-doc）
- [ ] daily log 条目已更新

### Phase 3 - RemoteInputChannel 反编译治理与消费游标

Status: planned
Targets: `nop-stream-runtime`（RemoteInputChannel）

- Item Types: `Fix | Proof`

- [ ] 以引入前版本（`git show 675cfa9832^:<path>`）为基准重写可读源码，保留现行为语义（fencing/liveness/overflow）；删除 `this.` 前缀、`(Object)` 强转、反编译变量名
- [ ] 红测试：消息被丢弃/offer 失败时不留孤儿 dispatch id；任务线程消费游标与实际消费一致（修复前游标偏小）
- [ ] 修复 onDispatch 入队时机（fence 判定后）与「一元素弹一 id」配对逻辑
- [ ] 恢复被删的约 200 行 fencing/liveness/overflow Javadoc（以引入前版本为准）

Exit Criteria:

- [ ] 红→绿证据；checkpoint 游标正确性 focused test 绿
- [ ] 文件不再含反编译痕迹（人工核查记录）
- [ ] No owner-doc update required
- [ ] daily log 条目已更新

### Phase 4 - IR 语义一致性（SupervisionLoop / SSOT / join / sqlTransform / normalizer / SPI）

Status: planned
Targets: `nop-stream-runtime`（SupervisionLoop、CheckpointExecutor）、`nop-stream-flow`（FlowKindResolvers、SqlIrExpander、StreamModelNormalizer、ISqlStreamCompiler）

- Item Types: `Fix | Proof | Decision`

- [ ] SupervisionLoop：provider-held 顶点空链分支（对齐 RemoteGraphExecutionPlanBuilder:339 先例）+ 红测试
- [ ] Decision + 修复：STRICT_EXACTLY_ONCE/DURABLE_CHECKPOINT 判定收敛单源（SSOT），两调用点引用同一实现；红测试钉判定与文案
- [ ] 红测试：join left/right 遵循声明边序（stream id 排序路径不再互换语义）；修复 FlowKindResolvers 排序来源 + javadoc「不改输入」改为如实描述或改为拷贝改写；`getPartitioning()` 判空
- [ ] 红测试：`<sql>` 组合声明（含 sqlTransform + transforms/edges）展开成功（SqlIrExpander 双面扫描）；user-guide 与代码矛盾同步修正（`docs-for-ai/03-modules/nop-stream-user-guide.md`）
- [ ] StreamModelNormalizer：边界抛出点改 `StreamException` + 英文消息（内部纯编程错误可保留 JDK 异常，裁定写入 plan 备注）；抽查 ≥10 处红→绿
- [ ] ISqlStreamCompiler SPI：Decision——恢复被删方法为 default（委托新方法）或登记 CHANGELOG 升级注意；裁定理由记录

Exit Criteria:

- [ ] 各项红→绿证据；nop-stream-runtime/flow focused tests 全绿
- [ ] SPI 裁定落死（default 恢复或 CHANGELOG 登记二者其一完成）
- [ ] `docs-for-ai/03-modules/nop-stream-user-guide.md` sqlTransform 描述与代码一致
- [ ] daily log 条目已更新

## Closure Gates

- [ ] 全部 Phase completed，Exit Criteria 全勾
- [ ] 9 个 Major 全部红→绿闭环
- [ ] 无 in-scope live defect 被降级
- [ ] owner docs 已同步（user-guide sqlTransform 段）
- [ ] 独立 closure audit 完成，Evidence 写入 Closure 段
- [ ] Anti-Hollow Check：source 并行端到端链路真实连通
- [ ] nop-stream 相关模块 nop-ib check/test 全绿
- [ ] check-plan-checklist --strict 退出码 0
- [ ] scan-hollow-implementations --severity high 退出码 0

## Deferred But Adjudicated

### RemoteInputChannel 反编译重写的完全等价性证明

- Classification: `watch-only residual`
- Why Not Blocking Closure: 重写以引入前版本为基准 + 行为测试钉死；完全逐行等价证明成本过高，行为级等价已覆盖审查指出的缺陷面
- Successor Required: `no`

## Closure

Status Note: （待关闭时填写）
Completed: （待填写）

Closure Audit Evidence:

- Reviewer / Agent: （待填写）
- Evidence: （待填写）
