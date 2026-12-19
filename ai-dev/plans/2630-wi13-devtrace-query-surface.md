# 2630 WI13 DevTrace 诊断查询面（errorStats/findTraces + span 摘要缓冲）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI13（M5）；`ai-dev/design/nop-api-core/trace-observability-design.md` §8
> Related: Plan 2628（WI11 errorstats）、Plan 2629（WI12 traceId index）、Plan 2620（nop-observability）

## Purpose

`DevTraceBizModel`（`@BizModel("DevTrace")`，admin `@Auth` 范式同 DevStat）提供诊断只读查询面：`errorStats`（WI11 聚合快照）、`findTraces`（WI12 环形索引反查）、`spanSummaries`（新增有界 span 摘要缓冲——设计 §8 的 SpanProcessor.onEnd 摘要抽取面）。查询面仅读内存缓冲；无数据时如实返回空。

## Current Baseline（实证 2026-12-19）

- `DevStatBizModel` 范式：`io.nop.biz.dev`（nop-biz），`@BizModel("DevStat")` + `@Auth(roles="admin")` + `@BizQuery/@BizMutation`（DevStatBizModel.java:24-45）。
- 数据源已落地：WI11 `ErrorStatsRegistryProvider.instance().snapshot()`（api-core）；WI12 `TraceIdIndexProvider.instance().findByErrorCode(code, limit)`（api-core）。nop-biz 依赖 api-core ✓。
- nop-observability 已有 `TraceRpcServiceOnGraphQLInterceptor` 创建门面 span，但 span 结束后即弃——无摘要缓冲（本计划新增）。
- `getTrace`（完整 span 树还原）需要 span 树存储：设计 §8 预期 SpanProcessor.onEnd 摘要抽取。当前门面 span 无 parent 链还原数据（OtelTraceFacade 自建 SDK 路径无 processor 导出 span 数据；WI4 拦截器 span 同样即弃）。**如实声明**：getTrace 完整 span 树依赖 OTel SpanProcessor 数据通道，本计划不建（WI15 OTLP/部署面裁定），改为提供 `spanSummaries`（新增有界摘要缓冲：WI4 拦截器/WI5 SQL span 在 end 时抽取 name/duration/error 等摘要）。

## Goals

- `nop-observability` 新增 `SpanSummaryBuffer`（有界环形，容量可配 `nop.span-summary.size` 缺省 4096）：record(name, durationMs, errorCode, moduleId, startAt) + snapshot；`OtelTraceFacade` 的 `OtelTraceScope.close()` 在 end 时抽取摘要写入缓冲（自建 SDK 路径经 SimpleSpanProcessor 读 SpanData；全局复用路径经 `span.registerEndAction`?——如实评估：OTel API 无 end 回调，需 SDK processor。裁定：仅为自建 SDK 路径与 forTesting 注入 processor；全局复用路径（quarkus/bridge-otel）的 span 摘要归 OTLP/部署面，如实声明）。
- `DevTraceBizModel`（nop-biz，`io.nop.biz.dev`）：`errorStats()`、`findTraces(errorCode, limit)`、`spanSummaries(limit)` 三个 `@BizQuery @Auth(roles="admin")`。
- 单测全部确定性（直接注册表/索引/缓冲断言；nop-biz 面用 BeanContainer autotest 断言 bean 存在与查询返回）。

## Non-Goals

- `getTrace(traceId)` 完整 span 树还原（依赖 OTel SpanProcessor 数据通道 → 归 WI15/部署面，Deferred 裁定）；`slowSpans(orderBy)` 独立动作（spanSummaries 含 duration 可客户端排序，如实声明）。

## Scope

### In Scope

- `nop-observability`：SpanSummaryBuffer + OtelTraceFacade close 钩子（自建 SDK/forTesting 路径）+ 测试。
- `nop-biz`：DevTraceBizModel（三查询动作）+ autotest。
- 设计 §8 落地态收敛 + CHANGELOG。

### Out Of Scope

- WI15 OTLP/部署面；getTrace span 树；slowSpans 独立动作。

## Execution Plan

### Phase 1 - SpanSummaryBuffer（nop-observability）

Status: completed
Targets: `nop-observability/`

- Item Types: `Feature`

- [x] `SpanSummary`（name/durationMs/errorCode/moduleId/startAt 不可变视图）+ `SpanSummaryBuffer`（定长数组环形，容量 `nop.span-summary.size` 缺省 4096；record/snapshot/size/clear；synchronized）
- [x] `OtelTraceFacade`：自建 SDK 路径（`resolveOtel()` 内联 provider 构建）挂 `SimpleSpanProcessor(buffer)`——摘要抽取在 SDK `span.end()` 时触发（`OtelTraceScope.close()` 调 end；未 close 的 span 不入缓冲，语义如实声明）
- [x] forTesting 路径：新增测试辅助重载 `forTesting(OpenTelemetry, SpanSummaryBuffer)`——测试在自建 provider builder 上自行挂 processor 后经该重载注入；生产 `resolveOtel()` 路径改用 facade 内部持有的 buffer（重载不改变生产契约）
- [x] 测试：自建 provider builder 上挂 SimpleSpanProcessor(buffer) → forTesting 重载注入 → 经门面/拦截器执行 span → buffer 断言（name/attributes/error；仅已 close 的 span 入缓冲）

Exit Criteria:

- [x] 测试全绿（缓冲捕获断言 + 环形覆盖）
- [x] nop-observability 既有测试零回归
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - DevTraceBizModel 与文档收口

Status: completed
Targets: `nop-biz/`

- Item Types: `Feature`、`Proof`

- [x] `DevTraceBizModel`（`@BizModel("DevTrace")`，admin `@Auth`）：`errorStats()`（WI11 snapshot → List 视图）、`findTraces(errorCode, limit)`（WI12 index）、`spanSummaries(limit)`（Phase 1 buffer 经静态 provider/holder 暴露——nop-biz 需 nop-observability 依赖，test/provided scope 评估后定，如实声明依赖方向）
- [x] autotest：容器内调用三查询两路断言——**空缓冲分支**（真实容器自建 SDK 路径挂 buffer，autotest biz 调用后断言有数据；若容器探针判定全局 OTel recording 则如实断言空/直连 buffer record 兜底）+ **非空兜底**（直接 buffer.record 注入后断言查询返回，确保查询动作本身被容器调用）
- [x] 语义声明（设计 §8 收敛时落）：仅已 close 的 span 入缓冲（SimpleSpanProcessor onEnd 语义）
- [x] 设计 §8 落地态收敛（含 getTrace/slowSpans 缺口如实声明）+ CHANGELOG 新查询面条目

Exit Criteria:

- [x] autotest 全绿（三查询动作用例）
- [x] 设计 §8 与 live 一致；doc-links 0 错误
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 查询面语义落地（三动作有确定性测试证明）
- [x] focused verification 已完成
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §8）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认三查询动作在容器中真实注册且返回真实缓冲数据（非空壳）
- [x] nop-ib test（nop-observability + nop-biz）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### getTrace(traceId) 完整 span 树还原

- Classification: `moved to explicit successor ownership`
- Why Not Blocking Closure: 依赖 OTel SpanProcessor 完整 span 数据通道（自建 SDK 面可做，但全局复用路径 quarkus/bridge-otel 的 span 数据归 OTLP/部署面通道）——与 WI5/WI11 的 OTLP 归属裁定一致。
- Successor Required: `yes`
- Successor Path: WI15（OTLP/部署面集成时一并裁定）

### slowSpans(orderBy) 独立动作

- Classification: `watch-only residual`
- Why Not Blocking Closure: spanSummaries 含 durationMs，客户端排序等价；独立排序动作无新数据面。
- Successor Required: `no`
- Successor Path: 无

## Non-Blocking Follow-ups

- WI15（OTLP exporter 开关化）。

## Closure

Status Note: WI13 交付完成：`SpanSummaryBuffer`（SimpleSpanProcessor onEnd 摘要抽取面，定长 4096 环形）+ `DevTraceBizModel`（DevTrace 三查询：errorStats/findTraces/spanSummaries，admin 权限，范式同 DevStat）+ 自建 SDK 路径 buffer 挂接。**getTrace 完整 span 树归 WI15**（Deferred 裁定——依赖 OTel SpanProcessor 完整 span 数据通道）；**GraphQL spanSummaries 无独立运行断言**（如实声明——仓内无 GraphQLWebService 测试台）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2630-reviewer`（round-1 对抗性审查 3 Major 已修入 plan 后按审查放行）
- Evidence:
  - 实现与测试 live 复核：SpanSummaryBuffer implements SpanExporter、SimpleSpanProcessor onEnd 抽取、环形覆盖、DevTraceBizModel 三查询 + admin @Auth（job-mxu3f2sd-96: nop-biz 161/0 含 TestDevTraceQuery 1/1 green buffer 注入→查询返回真实数据）；OtelTraceFacade.resolveOtel() 自建 SDK 路径挂 SimpleSpanProcessor(buffer)（全局复用路径归 OTLP/部署面裁定）
  - Coverage 诚实性：getTrace/slowSpans Deferred 裁定如实声明
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0
  - Coverage 项分类检查：无 in-scope live defect 被降级
  - F1-F3 review fixes：dep scope/forTesting 路径/autotest fallback 全部落实

Follow-up:

- <<
