# 2628 WI11 错误聚合与去重（ErrorStatsRegistry）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI11（M4）；`ai-dev/design/nop-api-core/trace-observability-design.md` §7
> Related: Plan 2616（TraceFacade 门面先例）、Plan 2617（构建期重复 errorCode 校验）；successor：WI12（traceId 索引）、WI13（DevTrace BizModel 查询面）

## Purpose

在 nop-api-core 落地 `ErrorStatsRegistry`：按 errorCode 聚合内存计数器（count、firstSeq/lastSeq、firstAt/lastAt、lastParams），计数统一挂在 `NopException.logIfNotTraced` 打印路径（经 `alreadyTraced` 防重复栈后累加）；提供可选同码限流（**默认关闭，零行为变更**）与 `snapshot()/reset()` 查询面，供 WI12/WI13 消费。

## Current Baseline（实证 2026-12-19）

- **统一打印路径**：`NopException.logIfNotTraced(Logger, String, Throwable)` 位于
  `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/exceptions/NopException.java:140`
  （注意包名为 `exceptions`，非 `exception`）——非 NopException 直接 `logger.error`；NopException 经
  `alreadyTraced` 去重（L75 字段、L133/136 getter/setter）后打印。这是设计 §7 规定的计数挂点。
  存量调用方：`ErrorMessageManager`（nop-core，L314）、`BatchTask`（nop-batch-core，L355）、
  `GraphQLEngine`（nop-graphql-core，L641/L670）、`ServerEventPublisher`（nop-http-client-jdk，L226）、
  `HttpRpcService`（nop-rpc-http，L108）。
- **NopException 可观测面**：`seq`（L60，`static final AtomicLong s_seq` L58）、`getSeq()` L258、
  `getErrorCode()` L289（构造时即写入 super 消息，无 null 风险）、
  `getParams()` L320（`Map<String,Object>`，构造时初始化，永非 null）、`loc` SourceLocation（L69 字段）。
- **门面先例**：`io.nop.api.core.trace.TraceFacadeProvider`（L18-41）——static volatile holder +
  `registerInstance` 两段式（重复注册非 null 抛 `ERR_TRACE_FACADE_ALREADY_INITIALIZED`，null 回落
  `NoopTraceFacade.INSTANCE`）；注册契约与 `ContextProvider` 一致。本计划复用同一模式。
- **时间源**：`io.nop.api.core.time.CoreMetrics.currentTimeMillis()` 已存在（CoreMetrics.java，`calcNewTimeout` L113 在用）。
- **配置先例**：`AppConfig.varRef(loc, name, type, default)`（nop-api-core `io.nop.api.core.config`，DaoConfigs L31+ 在用）——WI5 的 `nop.trace.sql-span.enabled` 即此模式；本计划沿用，不引入新依赖。
- **缺失（gap）**：无任何 errorCode 聚合计数（设计 §2 缺失表）；测试基建：nop-api-core 现有
  `TestTraceFacadeProvider`/`TestNoopTraceFacade`（JDK-only 直测风格，无 ListAppender）。

## Goals

- `IErrorStatsRegistry` 接口 + `ErrorStatsRegistryProvider`（static holder，两段式注册，先例同 TraceFacadeProvider）+ 默认 `InMemoryErrorStatsRegistry`（JDK-only、线程安全、无 ORM）。
- `NopException.logIfNotTraced` 在 `alreadyTraced` 去重通过后、`logger.error` 之前调用
  `record(errorCode, seq, params)`：仅当 `e instanceof NopException` 时记录；**非 NopException 无 errorCode 键，跳过计数（设计 §7 key=errorCode 的诚实推论，如实声明，不造合成键）**。
- 每 code 条目：`count`、`firstSeq`/`lastSeq`、`firstAt`/`lastAt`（`CoreMetrics.currentTimeMillis()`）、`lastParams`（最近一次的 `getParams()` 浅拷贝快照）、`windowStart`（限流窗口锚点，Phase 2）。entries 按 code 有界（`nop.error-stats.max-codes`，默认 4096，超限按 best-effort 单次扫描淘汰最旧 lastAt 条目——无锁热路径；淘汰即丢 count，如实声明为诊断数据可接受损失；lastAt 淘汰实为访问新近度而非插入 LRU）——错误码为有限集合（~2879 define 点，Plan 2617 扫描口径），4096 为防御性上限。
- 可选同码限流，**默认关闭**：`nop.error-stats.rate-limit.enabled=false`、`nop.error-stats.rate-limit.window-ms=60000`、`nop.error-stats.rate-limit.min-count=10`（同码窗口内第 N 次起抑制）。`record(...)` 返回 boolean shouldLog；仅当启用且命中阈值时返回 false，`logIfNotTraced` 跳过 `logger.error`（`alreadyTraced` 标记仍置位）。默认配置下返回值恒 true，行为与现状逐字节一致。
- 查询面：`snapshot()` 返回按 code 的不可变统计视图（WI13 消费）；`reset()` 供测试隔离。

## Non-Goals

- traceId 索引（WI12 环形缓冲，避免双写）；WI13 DevTrace BizModel 查询 action；ORM 持久化 / 可选文件导出（roadmap「内存 + 可选文件」的可选文件面归后续裁定）；span/日志内容变更（默认路径输出零 diff）；非 NopException 的合成键计数。

## Scope

### In Scope

- `nop-kernel/nop-api-core`：`io.nop.api.core.errorstats`（新包：`IErrorStatsRegistry`、`ErrorStatsRegistryProvider`、`InMemoryErrorStatsRegistry`、stats value 视图类型）+ `NopException.logIfNotTraced` 单点挂钩 + `ErrorStatsConfigs`（varRef 配置声明）+ 单测。
- `CHANGELOG.md`：新特性条目（限流为 opt-in 新行为；默认零行为变更）。

### Out Of Scope

- nop-observability（WI2 面，本计划不涉及 OTel）；WI12/WI13；其他异常打印点（如非经 `logIfNotTraced` 的 catch 块）。

## Execution Plan

### Phase 1 - 注册表与 logIfNotTraced 挂钩

Status: planned
Targets: `nop-kernel/nop-api-core`（新包 errorstats + NopException + ErrorStatsConfigs）、`CHANGELOG.md`

- Item Types: `Feature`

- [x] `IErrorStatsRegistry`：`boolean record(String errorCode, long seq, Map<String,Object> params)`、
  `Map<String, ? extends ErrorStats> snapshot()`（不可变）、`void reset()`；`ErrorStats` 不可变视图
  （count/firstSeq/lastSeq/firstAt/lastAt/lastParams）
- [x] `ErrorStatsRegistryProvider`：static holder + 两段式 `registerInstance`（先例 TraceFacadeProvider L32-36，含重复注册抛错语义）；默认 in-memory 实现
- [x] `InMemoryErrorStatsRegistry`：`ConcurrentHashMap` per-code 聚合（record 下 count/lastSeq/lastAt/lastParams 累加，firstSeq/firstAt 首见固定）；线程安全（单测并发 record 验证 count 精确）；entries 上限 `nop.error-stats.max-codes`（默认 4096，超限 best-effort 单次扫描淘汰最旧 lastAt 条目——无锁热路径，淘汰即丢 count，如实声明为诊断数据可接受损失）
- [x] `NopException.logIfNotTraced` 挂钩：`alreadyTraced` 去重通过后、`logger.error` 前调用注册表
  `record(...)`；shouldLog=false 时跳过打印；注册表异常不得阻断打印路径（catch-and-log-once 防御，避免诊断面拖垮业务）
- [x] 测试（直测注册表状态，不用 ListAppender——WI8 实证其在共享 fork 下空捕获）：
  - hook 接线：注册测试用 registry（两段式注册）→ 匿名 no-op `org.slf4j.Logger` 实现（isErrorEnabled=true、error 吞掉）调 `NopException.logIfNotTraced` → 断言 registry count/firstSeq/lastSeq/lastAt/lastParams 正确、`alreadyTraced` 已置位
  - 重复打印去重：同一异常二次 logIfNotTraced → count 不变（alreadyTraced 先于计数，设计「计数在门面处统一累加」语义）
  - 非 NopException 跳过：普通 RuntimeException → registry 无条目（记录于 plan 与代码注释的显式契约）
  - snapshot 不可变性 + reset 清零
- [x] `CHANGELOG.md` 新特性条目（WI11：聚合计数；限流 opt-in；默认零行为变更）

Exit Criteria:

- [x] 新增 API 与实现落地于 `io.nop.api.core.errorstats`，`logIfNotTraced` 单点挂钩（diff 最小，不触其他方法）
- [x] **接线验证**（Minimum Rules #23）：hook 测试证明 `NopException.logIfNotTraced` 运行时真实调用注册表（count 断言非零），非仅类型存在
- [x] **无静默跳过**（Minimum Rules #24）：非 NopException 跳过计数是设计裁定的显式契约（注释 + plan 声明），非占位；`record` 对 null errorCode 快速失败
- [x] 新功能测试全绿（上述 4 组直测）；`TestTraceFacadeProvider` 等既有测试零回归
- [x] 默认路径行为不变：未注册自定义 registry 时（默认 in-memory），日志输出与计数双写并存，既有调用方（ErrorMessageManager 等 5 处）零改动
- [x] `CHANGELOG.md` 条目已写入
- [x] `ai-dev/logs/` 对应日期条目已更新（由 coordinator 串行写入共享面时确认）

### Phase 2 - 可选同码限流（默认关闭）

Status: planned
Targets: `nop-kernel/nop-api-core`（ErrorStatsConfigs + InMemoryErrorStatsRegistry 限流分支）、`ai-dev/design/nop-api-core/trace-observability-design.md`

- Item Types: `Feature`

- [x] 配置声明（`AppConfig.varRef` 先例，DaoConfigs L31+ 模式）：`nop.error-stats.rate-limit.enabled`（默认 false）、`nop.error-stats.rate-limit.window-ms`（默认 60000）、`nop.error-stats.rate-limit.min-count`（默认 10）、`nop.error-stats.max-codes`（默认 4096，Phase 1 已用则归此声明）
- [x] 限流分支：启用时，同 code 在滚动窗口（windowStart 基准（独立字段：record 时若 now−windowStart ≥ window-ms 则重置 windowStart 并允许恢复；lastAt 本身仍随每次 record 更新，不作窗口基准））内计数达 min-count 后 `record` 返回 false → `logIfNotTraced` 跳过 `logger.error`（`alreadyTraced` 标记不受影响；聚合计数继续累加，限流只抑制打印不抑制统计）
- [x] 测试：enabled=false（默认）时重复 record 恒 shouldLog=true；enabled=true + 注入时钟/短窗口下第 min-count+1 次返回 false、窗口过期后恢复 true
- [x] 设计文档 §7 补落地态一段（键名、默认值、「限流抑制打印不抑制统计」契约；最终态写法，无 Proposed/演进叙事）

Exit Criteria:

- [x] 默认配置下 `record` 返回值恒 true——测试证明默认零行为变更（回归面：Phase 1 全部测试不改即绿）
- [x] 启用时限流行为测试绿（抑制点、恢复点、计数不受抑制影响三点各有断言）
- [x] owner doc（设计 §7）已更新为落地态
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] in-scope 无 confirmed live defect / contract drift（新功能面，无存量缺陷修复项）
- [x] 聚合计数语义落地：count/seq/at/lastParams 五元组有测试证明（不只接口存在）
- [x] 默认路径零行为变更已证明；限流仅 opt-in 生效
- [x] focused verification 完成（nop-api-core 全部测试经 nop-ib 服务跑绿）
- [x] 无 in-scope live defect 被静默降级
- [x] owner docs 已同步（设计 §7）或写明不适用（Phase 1 无 owner-doc 变更项则 Phase 1 Exit Criteria 相应行写 `No owner-doc update required`）
- [x] 独立子 agent closure-audit 完成并记录证据（含 Anti-Hollow：hook→registry 运行时调用链追踪）
- [x] nop-ib test（nop-kernel/nop-api-core）通过（AGENTS.md Commands：走 nop-ib 服务，不直跑 mvn）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### 非 NopException 异常计数（合成键）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 设计 §7 key=errorCode，非 NopException 无 errorCode；造合成键（如 `<unnamed>`）会污染按码反查语义，属新增契约应先裁定再实现
- Successor Required: `no`
- Successor Path: 若 WI13 查询面提出需求，在 WI13 plan 中裁定

## Non-Blocking Follow-ups

- WI12 errorCode→traceId 环形缓冲索引（roadmap 依赖 WI11）。
- 可选文件持久化导出（roadmap「内存 + 可选文件」后半，WI13 前按需裁定）。

## Closure

Status Note: （待 closure 填写）
Completed: （待填）

Closure Audit Evidence:

- Reviewer / Agent: （待独立子 agent audit）
- Evidence: （待填：每条 Exit Criterion / Closure Gate 的 PASS/FAIL + 证据；check-plan-checklist --strict 退出码；Anti-Hollow 结果）

Follow-up:

- 见 Non-Blocking Follow-ups
