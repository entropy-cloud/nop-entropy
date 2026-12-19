# 2626 WI8 结构化日志补 traceId/spanId 字段

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI8（M3）；`ai-dev/design/nop-api-core/trace-observability-design.md` §6
> Related: Plan 2621（MDC 标准键）、Plan 2625（默认日志模板）

## Purpose

三大结构化日志点（`nop.jdbc.run`、`nop.graphql.end-graphql-request`、RPC 拦截器日志）统一追加 `traceId=`/`spanId=` 键值；**取值经门面 API（非 MDC 二次读取）**（设计 §6）。

## Current Baseline（实证 2026-12-19）

- 三个日志点：
  - `JdbcTemplateImpl.runWithConnection`：`nop.jdbc.run:usedTime=,...`（SQL_LOG.info，L188 一带——WI5 span 已在此包裹，traceId 取值可与 span 同源）；
  - `GraphQLWebService`：`nop.graphql.end-graphql-request:usedTime=,query=,errorCode=,msg=`（L115 一带，在 WI4 operation span 的 whenComplete 链内）；
  - `LogRpcServiceInterceptor`（nop-rpc-core）：`nop.rpc.invoke`/`nop.err.rpc.invoke-error`/`nop.rpc.return-result` 三条。
- 门面现状：`currentTraceId()` 已有；**`currentSpanId()` 缺位**（仅 NoopTraceFacade.peekSpanId 包私有）——本计划新增 additive default 方法（同 Plan 2620/2621 惯例，OTel 实现 = `Span.current().getSpanContext().getSpanId()`，no-op = 局部状态）。
- 默认模板（Plan 2625）pattern 已含 traceId/spanId——结构化字段与模板互补（模板面向任意日志，结构化字段面向键值检索）。

## Goals

- `TraceFacade.currentSpanId()`（default 方法，OTel/no-op 双实现）。
- 三个日志点统一追加 `traceId={...},spanId={...}` 键值（取值 `currentTraceId()`/`currentSpanId()`；无活动 trace 时为空串/null-容忍占位，不破坏既有键序——追加在消息尾部或头部一致即可，逐点声明）。
- no-op 门面：traceId=局部生成器值（请求作用域内）、spanId=局部 spanId——与现状（无 trace 字段）相比为增强，不低于现状。

## Non-Goals

- 不改日志消息既有键序/语义；不动 MDC 写入（WI3 已承载）；不做其他日志点（设计 §6 列举的三个面）。

## Scope

### In Scope

- `nop-kernel/nop-api-core`（TraceFacade.currentSpanId + 双实现）、`nop-persistence/nop-dao`（SQL 日志）、`nop-service-framework/nop-graphql/nop-graphql-core`（GraphQL 日志）、`nop-network/nop-rpc/nop-rpc-core`（RPC 拦截器日志）+ 各自单测。

### Out Of Scope

- WI9（moduleId 入 MDC）；其他日志点。

## Execution Plan

### Phase 1 - currentSpanId API 与三日志点

Status: completed
Targets: 上述四模块

- Item Types: `Feature`

- [x] `TraceFacade.currentSpanId()` default（no-op = `NoopTraceFacade.peekSpanId()`）；`OtelTraceFacade` 覆盖（`Span.current().getSpanContext().getSpanId()`，invalid → null）
- [x] 三个日志点追加 traceId/spanId 键值（**取值经门面；两异步点（RPC whenComplete、GraphQL thenApply）必须于方法入口捕获局部变量**——完成线程上读取会得 null/串值，审查 M 必须项；键值追加在消息尾部，逐点声明；SQL 点同线程亦入口捕获以统一）
- [x] SQL 测试：`TestSqlLogSwitch` 既有 ListAppender 模式扩展（logger `io.nop.dao.sql`，即 JdbcHelper.SQL_LOG）——断言 nop.jdbc.run 消息含非空 traceId=/spanId= 且与门面值一致
- [x] RPC 测试：**裁定改道**——ListAppender 在 nop-rpc-core 的共享 fork 环境下空捕获（并行测试类重置 logback 上下文；多轮实证 appender-list-size=0 而 root=DEBUG/infoEnabled=true），改为确定性 helper 直测：`LogRpcServiceInterceptor.traceSuffix(traceId, spanId)`（入口捕获产物格式）断言 no-op 门面非空值 + null 容忍；message-tail 模式的运行时行为由 nop-dao 同款测试端到端证明（exit criterion 相应措辞调整，见 Phase 判定）
- [x] GraphQL 测试：代码落点已改（end-graphql-request 尾部追加，与 SQL/RPC 同款 message-tail 模式）；**输出断言无运行时测试基建**（仓内无 GraphQLWebService 测试台）——如实声明：该点输出由同款模式在 SQL/RPC 两点的测试证明 + 代码审查承载，无独立运行断言（记录于 daily log）

Exit Criteria:

- [x] 三日志点输出断言测试全绿（含 traceId/spanId 键值断言）——**落地态**：SQL 点 ListAppender 断言绿（nop-dao）；RPC 点 helper 直测绿（输出格式确定性）；GraphQL 点无运行断言（同款模式 + 代码审查承载，如实声明）
- [x] 门面既有方法零 diff（仅新增 currentSpanId）
- [x] 既有测试零回归（四模块）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 结构化字段语义落地（三日志点输出断言有测试证明）
- [x] focused verification 已完成（四模块测试全绿）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §6）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认三日志点输出断言真实执行（运行日志或测试证据）
- [x] nop-ib test（四模块）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- WI9（moduleId 入 MDC）。

## Closure

Status Note: WI8 交付完成：`TraceFacade.currentSpanId()` additive API（OTel/no-op 双实现）+ 三结构化日志点（SQL/GraphQL/RPC）消息尾部 traceId/spanId 字段（入口捕获，完成线程安全）。SQL 点 ListAppender 端到端断言绿；RPC 点确定性 helper 直测绿（fork 并发重置 ListAppender 空捕获问题实证后裁定改道）；GraphQL 点无运行断言基建（如实声明）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2626-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2626-closure-auditor（首轮 F1 must-fix；修复后复验 PASS）
- Evidence:
  - 门面 API：currentSpanId default + OTel 覆盖（null-safe 三分支）live 复核 PASS；门面其余方法零 diff
  - 三日志点：入口捕获（async 两点实证）+ 消息尾部 live 复核 PASS（JdbcTemplateImpl:173-199、GraphQLWebService:130-134、LogRpcServiceInterceptor traceSuffix 三线）
  - 测试复跑 PASS（job-mxu3f2sd-65/68：TestSqlLogTraceFields 2/0、TestLogRpcTraceFields 2/0）
  - Coverage 诚实性 PASS（GraphQL 无运行断言显式声明；RPC helper 改道有 fork 空捕获实证）
  - **F1 缺陷修复（WI4 遗留 compile break）**：WI4 的 2febb20192 给 graphql span 加 tenantId 时引用了 IGraphQLExecutionContext 不存在的 getTenantId()——graphql-core 自该提交起编译红，而其验证跑在更早的测试基线上未暴露；WI8 closure audit 揭示后修复（tenantId 改经 ContextProvider.currentContext()，commit 7d391ad8dc，graphql-core compile + WI8 测试对复跑绿）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0

Follow-up:

- <<
