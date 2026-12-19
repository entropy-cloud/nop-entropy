# 2623 WI5 SQL span：JdbcTemplateImpl 单一收口的 JDBC 边界埋点

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI5（M2）；`ai-dev/design/nop-api-core/trace-observability-design.md` §5
> Related: Plan 2616（门面）

## Purpose

在 JDBC 层建 SQL 边界 span（sql 文本摘要、usedTime、querySpace、range），与 `DaoMetricsImpl` 指标并存不重复计数。OTel JDBC instrumentation 不引入（Javaagent/扩展面属部署期，设计 §3.2 裁决 SDK 优先），平台侧在 `JdbcTemplateImpl` 单一收口点建 span。

## Current Baseline（实证 2026-12-19）

- **单一收口点**：`nop-persistence/nop-dao/.../JdbcTemplateImpl.runWithConnection(String title, SQL sql, LongRangeBean range, Function<Connection,T> callback)`（L162）覆盖全部 SQL 执行路径——`jdbc.executeQuery`/`executeUpdate`/`executeStatement`/`runWithConnection`/`existsTable` 等元数据探查（L158-617 共 12+ 调用点全部经此方法）。callback 为**同步** `Function`，无异步复杂度。
- 现有观测：`JdbcHelper.SQL_LOG.info("nop.jdbc.run:usedTime=...")`（L177）耗时日志；`DaoMetricsImpl`（`IDaoMetrics.onQuery/endQuery/endExecuteUpdate/endBatchUpdate`）指标面——本计划不触碰，span 与指标并存（设计 §5「不重复计数」= 不在 span 侧重复计数器语义）。
- 门面（Plan 2616/2621）：`TraceFacadeProvider.instance().startSpan(name, attrs)` 同步 scope 即用即闭；`nop-dao` 依赖 nop-api-core ✓（无需依赖 nop-observability——零分层倒置）。

## Goals

- `JdbcTemplateImpl.runWithConnection` 内经门面建 span：span 名 = `title`（既有调用点已具语义：`jdbc.executeQuery` 等）；属性 = `db.statement`（`SQL.getText()` 截断 2000 字符）、`db.querySpace`、`db.range`（非空时）、`db.name`（`SQL.getName()`）；`recordError` 标注异常（含 RuntimeException）；span 在 finally 中 end。
- 开关：`nop.trace.sql-span.enabled`（AppConfig，缺省 true）——关闭时零门面调用（零开销路径）。
- no-op 门面下行为与现状完全一致（零回归）。

## Non-Goals

- 不动 `DaoMetricsImpl`/`GlobalStatManager`/慢 SQL 统计（并存语义）。
- 不做 JDBC 参数值记录（设计 §3.3：避免大对象；参数已有 `lastSlowParameters` 通道）。
- 不改 `nop.jdbc.run` 日志（WI8 结构化日志字段面）。

## Scope

### In Scope

- `nop-persistence/nop-dao/.../JdbcTemplateImpl.java`（span 包裹）+ 配置项 + 单测。
- 设计 §5 SQL 行落地态收敛。

### Out Of Scope

- OTel JDBC instrumentation 部署面；WI6（XDSL 耗时）；WI8（日志字段）。

## Execution Plan

### Phase 1 - span 包裹与测试

Status: completed
Targets: `nop-persistence/nop-dao/`

- Item Types: `Feature`

- [x] `runWithConnection` span 包裹：开关判定（`DaoConfigs.CFG_TRACE_SQL_SPAN_ENABLED`，ConfigVar 惯例缓存读取）→ `startSpan(title, attrs)` → try/finally `recordError`+`end`；sql 文本截断 2000 字符 helper；**sql==null（existsTable 等 6 处元数据探查）时跳过 db.statement 属性**，querySpace 走 `getQuerySpace` 既有 DEFAULT 归一
- [x] 单测（nop-dao 测试面，复用 `JdbcTestCase` H2 基建）：注册内存 exporter 门面（teardown 必须 `registerInstance(null)` 回 no-op，防同 JVM 污染）——(a) 执行 SQL 后 span 导出含 db.statement/querySpace；(b) callback 抛异常 → recordError + span 仍结束 + 异常透传；(c) 开关关闭 → 零 span 且关闭路径无门面调用；(d) no-op 门面零回归；(e) sql=null 元数据探查调用（existsTable）不产生 db.statement 且不 NPE
- [x] 设计 §5 SQL 行落地态收敛

Exit Criteria:

- [x] 单测 (a)-(d) 全绿（既有 nop-dao 测试零回归）
- [x] `nop.trace.sql-span.enabled=false` 时行为等价：dumpSql/SQL_LOG 日志输出逐字节一致；DaoMetrics 指标面 untouched（span 关闭路径无门面调用）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] SQL span 语义落地（覆盖/错误/开关有测试证明）
- [x] focused verification 已完成（nop-dao 测试全绿）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §5）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认 span 在 runWithConnection 运行时路径被创建并导出（非 import-only）
- [x] nop-ib test（nop-dao 及受影响模块）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### OTel JDBC instrumentation（javaagent/扩展自动埋点）

- Classification: `moved to explicit successor ownership`
- Why Not Blocking Closure: 设计 §3.2 裁决 SDK 方式优先、Javaagent 为部署期可选增强且与 SDK 互斥；平台侧单一收口 span 已满足 WI5 目标。
- Successor Required: `yes`
- Successor Path: WI15（部署期集成一并裁定 agent/SDK 二选一）

### rows 属性裁剪

- Classification: `watch-only residual`
- Why Not Blocking Closure: roadmap 提及的 rows 由 `DaoMetrics.endQuery(readCount)` 指标面承载（span 内不重复带），设计 §5 收敛时注明。
- Successor Required: `no`
- Successor Path: 无

## Non-Blocking Follow-ups

- WI6（biz 本地 + XDSL 耗时埋点）、WI8（`nop.jdbc.run` 结构化字段补 traceId/spanId）。

## Closure

Status Note: WI5 交付完成：`JdbcTemplateImpl.runWithConnection` 单一收口点 SQL 边界 span（db.statement 截断 2KiB/db.querySpace/db.range/db.name、异常 recordError、开关 `nop.trace.sql-span.enabled` 缺省 true、关闭路径零门面调用、sql=null 元数据探查路径守卫）；DaoMetrics 指标面 untouched 并存语义实证（metric 调用在 callback 内=计数器语义，span=duration 语义）。5/5 H2 真实 SQL 测试绿。rows 由 metric 承载（watch-only 裁定）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2623-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2623-closure-auditor
- Evidence:
  - span 包裹 live 复核（L163-208：CFG 门控/null 守卫 + 2KiB 截断/db.range 守卫/recordError catch/finally end）；DaoConfigs 开关缺省 true
  - 审计者复跑测试（job-mxu3f2sd-28 exit 0，TestJdbcSqlSpan 5/0；model-stale 全量委托 nop-dao 366/0 零回归）
  - Anti-Hollow：span 在 runWithConnection 运行时体内创建（14 调用点全经收口；含 callFunc/getDbCurrentTimestamp 与 8 个 sql=null 元数据探查点）；关闭路径零门面调用（测试 (c) 断言 0 span）
  - 缓存命中绕过收口=无 SQL 执行无 span，metrics 由 onQueryCacheHit 承载（实证 L386 在 L409 之前）；rows 由 DaoMetricsImpl.endQuery readCount 承载（L95），span 不重复带
  - 扫描：scan-otel-imports exit 0（nop-dao 仅引 api-core 门面，JdbcTemplateImpl.java:188 唯一门面引用）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0

Follow-up:

- <<
