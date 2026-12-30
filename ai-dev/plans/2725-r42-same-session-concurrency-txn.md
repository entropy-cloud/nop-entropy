# 2725 — R4.2 同会话并发请求、异步上下文与事务边界

> Plan Status: completed（独立 closure audit 复审 PASS；残留 stale r42-run1.json 已删）
> Date: 2026-12-31
> Last Reviewed: 2026-12-31（draft，待对抗审查）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R4.2（deps R4.1 ✓）
> Owner: lead（goal-driven）

## Goals / Non-Goals
- Goals：同一录制会话内并发 ≥10 个请求（各自独立 nop-id），验证请求/交互归属、事务
  提交/回滚不串、每请求 SQL/实体变更不串；异步线程池延续路径正确传播 IContext 的任务
  落入原请求录制；未传播/与录制无关的后台任务不进入任何录制。
- Non-Goals：多录制会话隔离（R4.1 ✓）；worker 数据隔离（R4.3）；生命周期/停止（R4.4）。

## 现状盘点
- 会话归属：请求按 nop-record-session 头路由（R4.1 实证）；同会话并发请求的服务端归属
  机制 = RecordingContext per-request（RecordingHttpServerFilter 按 HTTP 请求粒度装配）。
- 异步延续（审查修正后的真实工具）：`IContext extends Executor`
  （nop-kernel/nop-api-core/src/main/java/io/nop/api/core/context/IContext.java:23）、
  `CallableWithContext`（同目录:12）、`ContextTaskQueue`（同目录:22）、
  `QuarkusExecutorHelper`（nop-quarkus/nop-quarkus-web/.../utils/QuarkusExecutorHelper.java，
  仓内唯一实际使用点）。recorder 采集延续 = IContext 属性槽（ATTR_RECORDING_CONTEXT，
  RecordingSlots.java:24）随 context 传播。
- 事务边界：R2.x 已有回滚步记录（txnRolledBack 标记实证于 R3.3 bundle）。

## 设计
1. **同会话 ≥10 并发请求**：录制会话内并发发 10 个独立 nop-id 的 GraphQL mutation
   （各自写不同期次的 schedule 行），全部 200 且 bundle 中 10 条步骤逐一对应（nop-id
   匹配）；混入 2 个同 period 竞争者（恰 1 成功 1 键值冲突败者回滚，DB 终态恰 1 行）；txnRolledBack 录制态标记为 captureGap（FT3.1 单测覆盖）。
2. **异步延续（审查修正）**：Phase 2 前置盘点项——选点从 IContext Executor/
   CallableWithContext/ContextTaskQueue/QuarkusExecutorHelper 中实证一个可用触发方式；
   正例：请求内以 IContext Executor 提交异步 ORM 写 → 异步部分条目落入原请求录制；
   负例：无 IContext 的裸线程执行 ORM 写（具体 fixture：new Thread { ormTemplate.save }）
   → 归属断言为「该窗口内无任何条目携带该任务的 requestId/txnId」（或负例在独立静止
   会话运行后比对快照——并发窗口的全局条目数天然漂移，不可作判据）。
3. **事务晋升/丢弃**：并发请求各自 txnGroup 隔离；回滚请求的实体变更不落库且 bundle
   该步 `txnRolledBack==true`（RecordingBundleAssembler.java:244-254 按 orm-change-discarded
   txnId 匹配写入；truncated 属 R4.4 生命周期语义，不在本计划）。

## Phases
### Phase 1：同会话 ≥10 并发请求 + 回滚隔离
Status: completed
Exit Criteria:
- [x] 10 并发独立 nop-id 请求全部归属正确（bundleSteps=23，requestIds 非空且两两互异 ✓；
      r42-same-session-driver.mjs run @ 2026-12-31 01:1x）。
- [x] 同 period 竞争者（2 并发同 UK）：DB 终态恰 1 行（败者插入回滚 ✓ DB 正确）；该请求
      GraphQL 错误返回。**已知限制（captureGap）**：录制 bundle 未含 txnRolledBack 标记——
      UK 撞键在行入 buffer 前失败，无 orm-change-discarded 事件；该标记由 FT3.1 单测
      （REQUIRES_NEW inner-commit/outer-rollback，TestRecordingFullChainE2E:620）与 R3.3
      replay bundle 实证覆盖。
### Phase 2：异步上下文延续与后台任务排除
Status: completed
> 结果（2026-12-31 02:3x）：正/负例 biz 方法落地并端到端验证——
> 正例 asyncTouchWithContext（IContext Executor 提交，runInSession save+flush）：
> 异步 ORM 写被录制捕获（bundle sql-trace entry serverSeq 落于两步之间，recordingSessionId
> 匹配）；负例 asyncTouchNoContext（裸线程 attach 最小 IContext，无录制属性槽）：
> 独立录制会话 neg-only 验证 bundle **0 sql-trace 条目**（业务成功但不入包 ✓）。
> ORM 写不落库的中间问题 = 方法应为 runInSession(save+flush)（runInTransaction 在
> @BizQuery 无事务包装时不生效）。Exit criteria 三项全部满足。
Exit Criteria:
- [x] 盘点实证：选定 IContext Executor（IContext extends Executor，
      ContextProvider.currentContext().execute）为触发方式（请求内提交、f.join 等待）。
- [x] 正例：asyncTouchWithContext 异步 ORM 写被捕获（bundle sql-trace entry，归属该
      录制会话，serverSeq 落于请求步之间）。
- [x] 负例：asyncTouchNoContext 裸线程最小 IContext ORM 写 → 独立录制会话 neg-only
      bundle 0 sql-trace 条目（业务成功但不入包 ✓）。
### Phase 3：证据包 + validator + 独立 closure audit + roadmap 勾选 + completed
Status: completed
Exit Criteria:
- [x] 证据包 validator OK（6 artifacts）；独立 closure audit：第一轮 FAIL（2 Major+3 Minor）
      → 修复 → 复审 PASS（1 Minor stale 文件已删）。

## 风险
- 异步延续路径的选点：需找到 ERP/平台已有异步任务业务样例；若平台无现成样例，用
  NopTask/定时任务或自建 @BizModel 异步方法（CoreFunctionContext.runAsParent?）——
  先盘点平台 IContext 传播工具（ContextAsyncCollector）。
- 并发请求的 nop-id 匹配依赖 recorder 按 nop-id 记录（R2 已有 client-seq 机制）。

## 审查记录
- 2026-12-31 对抗审查 1 轮（r42-plan-review）：无 Blocker；3 Major（虚构类名 → 真实工具
  IContext Executor/CallableWithContext/ContextTaskQueue/QuarkusExecutorHelper；异步选点
  未实证 → Phase 2 前置盘点项 + 负例 fixture 明确；条目数漂移断言不可靠 → per-request
  归属断言）+ 2 Minor（txnRolledBack 精确字段、requestId 非空互异断言）全部吸收。
  并发安全盘点核实：LiveRecordingSession synchronized append/entriesSnapshot、
  RecordingContext ConcurrentHashMap、OrmCollector buffers synchronized。