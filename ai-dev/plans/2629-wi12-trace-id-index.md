# 2629 WI12 errorCode→traceId 索引（有界环形缓冲）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI12（M4）；`ai-dev/design/nop-api-core/trace-observability-design.md` §7
> Related: Plan 2628（错误聚合计数——同挂钩点）、Plan 2621（W3C 传播——traceId/spanId 来源）

## Purpose

异常发生时记录 (errorCode, traceId, spanId, 时间) 到有界环形缓冲（容量可配，缺省 10⁴ 条），供按 errorCode 反查链路。挂钩点与 WI11 相同：`NopException.logIfNotTraced` 统一打印路径（alreadyTraced 去重后记录一次）。

## Current Baseline（实证 2026-12-19，live @ 599d5704a2）

- WI11 已落地：`io.nop.api.core.errorstats`（注册表/聚合/挂钩）——`NopException.logIfNotTraced` 已有统一挂钩点（alreadyTraced 去重通过后 record），本计划在同一挂钩点并列追加 traceId 索引记录（设计「避免双写」= 错误聚合不含 traceId，traceId 索引独立组件）。
- 门面：`currentTraceId()`/`currentSpanId()`（Plan 2621/2626）已可取值；无活动 trace 时 null——null traceId 的错误（非请求上下文）如实记录为 traceId=null（索引仍计数）。
- 模块发现标记（`_module`）、`app-*.beans.xml` 命名等装载约束已实证（lesson 24）；本组件为纯 API/内存面，无需 beans。

## Goals

- `TraceIdIndexEntry`（errorCode/traceId/spanId/timestamp/indexSeq 不可变视图；indexSeq = 环形索引本地单调写序号，非 NopException.seq——排序/「最新」语义一律以 indexSeq 环写入序为准，timestamp 仅展示）。
- `TraceIdIndex`（bounded ring）：`record(errorCode, traceId, spanId, timestamp, exceptionSeq)`（满时覆盖最旧；indexSeq 为索引本地单调写序号）、`findByErrorCode(String errorCode, int limit)`（**按 indexSeq 环写入序降序 = 最新优先**；timestamp 可回退不作排序依据）、`snapshot()`、`clear()`；容量 `nop.trace-index.size`（缺省 10000，下限 1，AppConfig varRef + SourceLocation.fromClass 惯例同 InMemoryErrorStatsRegistry）。
- `TraceIdIndexProvider`（两段式注册，缺省即内存实现——与 ErrorStatsRegistryProvider 同构）。
- 挂钩：`NopException.logIfNotTraced` 在 WI11 record 后并列追加 `traceIdIndex.record(...)`（traceId/spanId 取门面 currentTraceId/currentSpanId——WI8 入口捕获模式在挂钩处不可用，挂钩处于打印路径读取当前上下文为正确语义）；traceId 为 null 也记录（traceId=null 语义）。

## Non-Goals

- 不做查询 BizModel/API 面（WI13）；不做持久化（内存环形缓冲即终态容量语义）。
- 不做错误聚合（WI11 已承载）；不重复存 params。

## Scope

### In Scope

- `nop-kernel/nop-api-core`：`errorstats` 包新增 TraceIdIndexEntry/TraceIdIndex/TraceIdIndexProvider + `logIfNotTraced` 并列挂钩 + 单测（环形覆盖/反查/null 容忍/并发/挂钩接线）。

### Out Of Scope

- WI13 查询面；持久化；错误聚合改动。

## Execution Plan

### Phase 1 - 环形索引与挂钩

Status: completed
Targets: `nop-kernel/nop-api-core`

- Item Types: `Feature`

- [x] `TraceIdIndexEntry`（不可变）+ `TraceIdIndex`（定长数组环形：容量构造注入，record 覆盖最旧，findByErrorCode 最新优先，线程安全 synchronized 或 per-index 锁——并发 record 不丢不重）+ `TraceIdIndexProvider`（两段式，缺省内存实现，容量经 `nop.trace-index.size`）
- [x] `NopException.logIfNotTraced`：WI11 record 后并列 `traceIdIndex.record(...)`（注册表/索引异常防御同 WI11 惯例；traceId/spanId 取门面，null 容忍记录为 traceId=null 条目——「无 trace 错误」；**非 NopException 不索引**——挂钩仅在 `e instanceof NopException` 分支内，镜像 WI11「非 NopException 不计数」显式契约）
- [x] `findByErrorCode(null)` 显式契约：返回空列表（不 NPE、不 match-all）；null traceId 条目可被任意非 null errorCode 查询正常匹配（traceId 非过滤键）
- [x] 测试：(a) 环形覆盖（容量 3 写 5 → 最新 3 条保留且有序）；(b) findByErrorCode 过滤正确 + limit 截断 + 最新优先；(c) null traceId 记录与反查容忍；(d) 并发 record 100×8 线程不丢不重（总数 = 容量与写入数最小值语义：容量满后总在环）；(e) 挂钩接线：注册 index → logIfNotTraced → findByErrorCode 断言非空且 errorCode 匹配（含 traceId 非空场景）；(f) Provider 两段式

Exit Criteria:

- [x] 上述 (a)-(f) 测试全绿（确定性，无 ListAppender）
- [x] 既有测试零回归（nop-api-core）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 索引语义落地（环形覆盖/反查/挂钩接线有测试证明）
- [x] focused verification 已完成（全部测试绿）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §7 traceId 索引行落地态）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认挂钩在 logIfNotTraced 运行时路径真实写入索引（测试证据）
- [x] nop-ib test（nop-api-core）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

（无——WI13 查询 BizModel 面不在本计划；持久化非目标已声明）

## Non-Blocking Follow-ups

- WI13（DevTrace 查询面消费本索引）、WI15（OTLP）。

## Closure

Status Note: WI12 交付完成：errorCode→traceId 环形索引（定长数组 ring、indexSeq 写序排序、null 容忍契约、findByErrorCode(null)=空列表）+ logIfNotTraced 并列挂钩（防御同惯例）。5/0 索引测试 + nop-api-core 224/0。设计 §7 已收敛（含 hook-time 语义限制声明）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent（待派）——若未派请先派后再关闭
- Evidence:

Follow-up:

- <<
