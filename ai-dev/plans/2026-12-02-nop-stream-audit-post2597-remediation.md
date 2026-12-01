# 2026-12-02 nop-stream post-2597 审计修复计划

> Plan Status: draft
> Last Reviewed: 2026-12-02
> Source: `ai-dev/audits/2026-12-02-0603-deep-audit-nop-stream-post2597/`（summary.md + 00/30/31/40 四份报告）
> Related: `ai-dev/plans/2597-nop-stream-audit-2026-12-01-remediation.md`（仍 active，Phase 3 未收口）

## Purpose

收口 2026-12-02 post-2597 审计的 37 条合并后发现（P0×0、P1×10、P2×17、P3×10）。三条主线：(1) 修复 plan 2597 修复批次自身引入的回归（fix-of-fix）并补齐欠账回归钉；(2) 修复窗口状态持久化与区域重启配置保真的数据正确性风险；(3) flow IR 路径声明消费闭环。核心方法论约束：**P1 修复前必须单条独立复核；每个修复配「回退必红」回归钉；验证覆盖缺陷族全部入口，不只测试走过的路径。**

## Current Baseline

- 审计基线：本轮 4 个独立子代理初审 39 条，合并裁定后 37 条（EPOCH-ATTACH-C = AR-3+REG-5；DESER-FILTER-C = AR-4+REG-3），全部「未复核」。
- plan 2597（上轮修复）仍 active：Phase 3 `in progress`（AR-5b/c 未做、Exit Criteria 未勾），其遗留项归 2597 自身收口，不迁入本计划；但 REG-6 所指「欠账回归钉」与 2597 Phase 3 Exit Criteria 重叠，归属在 Phase 1 中裁定。
- 上轮 P0 修复（AR-1/2/3/4 主体、AR-9/AR-12）经本轮逐 hunk 审查语义成立；回归集中在修复自身新写路径（AR-1 强转、REG-1 GROUP BY 装配点、REG-2 participant 泄漏）。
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

Status: planned
Targets: `ai-dev/audits/2026-12-02-0603-deep-audit-nop-stream-post2597/`、live code

- Item Types: `Decision | Proof`

- [ ] 为 AR-1、REG-1、REG-2、BS-1、FDP-1~6 逐条派发独立复核子代理（每条一个 fresh agent，输入 = 该条发现全文 + 涉及文件），输出「成立 / 降级 / 驳回」+ 证据
- [ ] BS-1 复核必须包含运行验证：session window → local JSON checkpoint → restore 的最小复现测试
- [ ] 复核结论写入审计目录附录（`phase0-adjudication.md`），被驳回/降级条目按裁定重新归位
- [ ] P2/P3 条目按文件或模式批量复核（低风险），高危项逐条

Exit Criteria:

- [ ] 10 条 P1 全部有独立复核判定（无「未复核」残留）
- [ ] 判定结果与证据写入 phase0-adjudication.md
- [ ] Phase 1~5 checklist 与复核结论对齐，无残留对被驳回发现的预承诺修复项

### Phase 1 - 修复批次回归修复（fix-of-fix：AR-1、REG-1、REG-2）+ 欠账回归钉

Status: planned
Targets: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/GraphModelCheckpointExecutor.java`、`nop-stream-sql` 编译器装配点、`nop-stream-runtime` 2PC 回传路径、`nop-stream-connector-kafka`/`KafkaTwoPhaseCommitSink`、`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/SourceReaderOperator.java` 相关边界

- Item Types: `Fix | Proof`

- [ ] AR-1：SKIP_GAP 校验改为类型判别（接口能力查询或 instanceof 双分支），移除对 `SourceReaderOperator` 的 `StreamSourceOperator` 强转；非法源类型走 typed `SKIP_GAP_UNSUPPORTED_SOURCE` 错误
- [ ] REG-1：恢复/补齐 GROUP BY key 装配点（`StreamSqlCompiler.java:1069` 附近）的 let 绑定改造，计算型 GROUP BY 键恢复可编译；补编译面回归测试（计算键 GROUP BY 编译通过且求值正确）
- [ ] REG-2：reportCommitFailure 的 participant 注册去重（同 job+operator 幂等），或失败通道改用不累积的一次性通知；补扇出不放大回归测试
- [ ] REG-6 欠账回归钉：AR-5（安全过滤）、AR-10（restore fail-loud + 提交失败回传）、AR-7(i)（SourceHeadOperator 统一边界）补「回退必红」测试；先裁定与 plan 2597 Phase 3 Exit Criteria 的归属（若归 2597 则在 2597 勾选并 cross-link，本 plan 只登记）
- [ ] AR-2：`SourceReaderOperator.progressMarker` 补消费端（liveness 通道接线）或移除字段并修正 commit 声明；禁止保留只写字段
- [ ] REG-8：invokeSource 对 null-output reader 的行为显式化（继续 run 或 fail-fast，按 owner 裁定），不得静默跳过

Exit Criteria:

- [ ] 每条修复有 focused 测试（列明测试名与所验证行为）
- [ ] 变异探针：每条回归钉「注释修复行 → 钉子必红 → 恢复 → 必绿」，恢复后以 grep 断言目标可执行行真实存在（防恢复脚本半写入假绿）
- [ ] `nop-stream-runtime`、`nop-stream-sql`、受影响模块经 nop-ib `check` 全绿
- [ ] owner docs（`ai-dev/design/` stream 相关）已更新受影响契约；否则写明 No owner-doc update required
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 窗口状态持久化与重启配置保真（BS-1、BS-2、BS-4）

Status: planned
Targets: `nop-stream/nop-stream-core` window 包（`WindowOperator.java`）、SupervisionLoop 重建路径、`trigger()` Java API 面

- Item Types: `Fix | Proof`

- [ ] BS-1：会话窗口 `merging-window-set` 状态元素改为 DataBean（或经裁定走可靠序列化通道）；先以 Phase 0 的最小复现测试确认根因，再修复
- [ ] BS-1 回归钉：session window → checkpoint → restore → 合并/fire 输出完整（默认 `nop.core.json.serialize-only-data-bean=true` 门下），回退必红
- [ ] BS-2：`WindowedStreamImpl.trigger()` 补 canMerge 守卫（对齐 DSL 面）；`CountTrigger.onMerge` 空体改 fail-fast 或正确合并语义（按 owner 裁定）
- [ ] BS-4：SupervisionLoop 重建 InputGate 携带原 EdgeConfig 与一致性语义（STRICT_EXACTLY_ONCE/对齐超时/unaligned 标志/流控），不得硬编码 AT_LEAST_ONCE + null
- [ ] BS-4 回归钉：区域重启后顶点的 checkpoint 一致性切面与背压包络与初建一致（回退必红）

Exit Criteria:

- [ ] 端到端验证：session window 作业从 source → 窗口 → sink 完整跑通且含 checkpoint/restore 循环（Anti-Hollow 规则）
- [ ] 每条修复有 focused 测试 + 变异探针记录
- [ ] `nop-stream-core` 经 nop-ib `check` 全绿
- [ ] `ai-dev/design/`（窗口状态序列化契约、SupervisionLoop 重建契约）已更新；否则写明 No owner-doc update required
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - flow IR 路径声明消费闭环（FDP-1~6，含 FDP-7~14 批量）

Status: planned
Targets: `nop-stream/nop-stream-flow` IR 展开与装配面（IrStreamLauncher、FlowKindResolvers、GraphStream 消费点）、`StreamConfValidator`

- Item Types: `Fix | Decision`

- [ ] Decision：IR 路径守卫缺失面（FDP-7~14）统一裁定收敛策略——「复用路径 A 的 typed 校验器」还是「IR 面逐项补校验」；拒绝静默分叉（design 不变量：声明消费或显式失败）
- [ ] FDP-1：source `tableId` param key 统一（normalize 写 key = 装配读 key）
- [ ] FDP-2：IR 路径 rateLimit 声明接线（包 RateLimitedSourceFunction）或 typed reject
- [ ] FDP-3：sideInputs 在 IR 路径物化注入 + 目标/bean 校验补齐
- [ ] FDP-4：窗口 triggerId/evictorId/earlyResultsPeriod/lateData/emit 分层在 IR 装配面消费；未支持项 typed reject，不得固定 EventTimeTrigger
- [ ] FDP-5：join joinType/window 形态/timeout/key arity 校验对齐路径 A
- [ ] FDP-6：边 flow-control 四属性 IR 面 typed reject（对齐 WI14 裁定）
- [ ] FDP-7~14：按 Phase 内 Decision 的裁定批量收敛
- [ ] 回归钉：每条 FDP 修复配「声明 X 在 IR 路径被消费/被拒」的行为断言测试（消费端断言，非仅类型存在）

Exit Criteria:

- [ ] 每条 P1 FDP 有 focused 测试 + 变异探针记录
- [ ] IR 路径对「声明未被支持」一律 typed reject，无静默分叉残留（扫描验证）
- [ ] `nop-stream-flow` 经 nop-ib `check` 全绿
- [ ] `ai-dev/design/`（flow 双路径契约）已更新收敛裁定；否则写明 No owner-doc update required
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - P2 批次（DESER-FILTER-C、EPOCH-ATTACH-C、AR-5、REG-4、BS-5）

Status: planned
Targets: 反序列化过滤链、`resolveEpochForAttach`、SQL 双执行通道、`TaskManager.updateFencingTokenForJob`、`AvroSchemaRegistryClient`

- Item Types: `Fix | Proof`

- [ ] DESER-FILTER-C：反序列化白名单严格化——移除尾部 `*`、覆写 `resolveProxyClass`、评估收窄 `io.nop.` 前缀放行；清理死 `"["` 条目；javadoc 与实际防御层级一致
- [ ] EPOCH-ATTACH-C：`resolveEpochForAttach` 兜底分支消除「挂到更晚 epoch」路径（fail 或挂更早已知 epoch，按 owner 裁定）
- [ ] AR-5：SQL 双执行通道（eval / XPL 编译）AND/OR 短路语义对齐或声明差异；补等价性回归钉
- [ ] REG-4：updateFencingTokenForJob 对 jobId=null 的处理统一（回退 legacy 或 typed 错误），三个 scoped 方法对称
- [ ] BS-5：Avro schema 缓存加 TTL/版本失效机制

Exit Criteria:

- [ ] 每条修复有 focused 测试 + 变异探针记录
- [ ] 受影响模块经 nop-ib `check` 全绿
- [ ] owner docs 已更新；否则写明 No owner-doc update required
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 - P3 批次与治理收尾

Status: planned
Targets: 见各项

- Item Types: `Fix | Follow-up`

- [ ] AR-6：第 5 处源头边界（`CheckpointBarrierTracker.triggerBarrier`）纳入 SourceHeadOperator 统一接口
- [ ] AR-7 / REG-10：elector counter 播种异常分级——仅 dup-key/唯一键冲突良性，其余 warn+传播
- [ ] AR-8：jobFencingEpochs 随作业完成回收
- [ ] REG-7：receiveAssignment "not running" 分支上报 scoped epoch
- [ ] REG-9：inst-N 目录清理策略 + slot0 撞锁 fail-loud 预检
- [ ] BS-3：File 2PC commit 前预检目标文件系统原子 rename 能力（左移 fail-fast）
- [ ] BS-6：avro 次要面（URL encode、404 判定去字符串匹配、id 缺键 typed 错误、close 链接线）
- [ ] FDP-15：cep pattern 唯一性校验双路径对齐

Exit Criteria:

- [ ] 每条修复有对应验证（测试或显式裁定 watch-only）
- [ ] 受影响模块经 nop-ib `check` 全绿
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [ ] 所有 in-scope P1（经复核成立）已修复且回归钉回退必红
- [ ] 所有 in-scope confirmed live defects 已修复；无被静默降级到 deferred 的 in-scope live defect
- [ ] 受影响 owner docs 已同步，或明确 No owner-doc update required
- [ ] 独立子 agent closure-audit 已完成并记录证据（fresh session，不复用实现 session）
- [ ] **Anti-Hollow Check**：closure audit 验证调用链运行时连通 + 无空方法体/静默跳过（本计划重点：progressMarker 消费端、IR 路径声明消费断言）
- [ ] `nop-stream` 受影响模块经 nop-ib `check` 全绿
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-stream --severity high` 退出码 0

## Deferred But Adjudicated

### IR 路径与路径 A 运行时等价性全量验证

- Classification: `watch-only residual`
- Why Not Blocking Closure: IR 路径当前无生产流量，Phase 3 已保证声明面无静默分叉；运行时等价性 diff 属独立验证工单
- Successor Required: `yes`
- Successor Path: 另立 plan（双路径执行等价性 diff 测试基线）

## Non-Blocking Follow-ups

- 「修复工单验证标准」方法论（缺陷族入口枚举 + 消费端断言 + 回退必红）沉淀进 `ai-dev/lessons/`
- 上轮盲区仍未覆盖面（XDSL 语义、文档-代码一致性维度 18、sql 全语法面）登记下一轮审计候选

## Closure

Status Note: <<完成时填写>>
Completed: <<YYYY-MM-DD>>

Closure Audit Evidence:

- Reviewer / Agent: <<独立子 agent>>
- Evidence: <<逐条 Exit Criterion / Closure Gate 验证结果>>

Follow-up:

- <<只记录 non-blocking follow-up>>
