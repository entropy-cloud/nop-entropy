# 2624 WI6 XDSL 加载耗时观测（debug 日志 + 慢加载阈值 warn）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI6（M2）；`ai-dev/design/nop-api-core/trace-observability-design.md` §5
> Related: Plan 2621/2622（WI3/WI4 已覆盖 RPC/GraphQL/biz-RPC 面）

## Purpose

`ResourceComponentManager` 正常加载路径补耗时日志：debug 级逐次加载耗时 + 慢加载阈值（可配，缺省 200ms）warn——支撑「加载即分析」链路观测。biz 方法埋点已由 WI4 以 RPC 边界拦截器交付（biz 本地非 RPC 暴露调用缺口如实声明维持 watch-only）；本计划剩余面仅 XDSL 加载耗时。

## Current Baseline

- 加载路径：`ResourceComponentManager`（nop-core）三个公共加载方法——`loadComponentModelByUrl`（L303，URL 解析 + sub/transform 分派）、`loadComponentModel(String)`（L422）、`loadComponentModel(String, String transform)`（L343）——实际装载经 `ResourceLoadingCache.require`（缓存命中/重载语义由 CACHE-001 契约承载，本计划不触碰）。
- 现状无逐次加载耗时日志；慢加载无 warn。
- 配置惯例：`CoreConfigs`（nop-core）静态 `varRef`（如 `nop.core.component.resource-cache.*` 族，CACHE-001 同文件）。
- WI4 已交付 RPC 边界拦截器（`TraceRpcServiceOnGraphQLInterceptor`）与 GraphQL operation span——biz-RPC 面已覆盖。

## Goals

- 三个公共加载方法增加耗时观测：debug 级 `nop.core.component.load:resource=,usedTime=`（每次加载）；超过阈值时 warn `nop.core.component.load-slow:resource=,usedTime=,threshold=`。
- 新配置：`nop.core.component.load-slow-threshold`（`CoreConfigs`，缺省 200ms，整数毫秒）。
- 不建 span（设计 §5：加载发生在编译/启动期，常不在请求 trace 树内）。

## Non-Goals

- 不改 `ResourceLoadingCache` 缓存语义（CACHE-001 面）；不做 biz 本地调用埋点（既有 watch-only 裁定维持）；不做编译期整体耗时统计面。

## Scope

### In Scope

- `nop-kernel/nop-core/.../ResourceComponentManager.java`（三方法耗时日志）+ `CoreConfigs` 新配置 + 单测。

### Out Of Scope

- span 创建；WI5 已交付面；biz 本地埋点。

## Execution Plan

### Phase 1 - 耗时日志与阈值 warn

Status: completed
Targets: `nop-kernel/nop-core/`

- Item Types: `Feature`

- [x] `CoreConfigs` 新增 `nop.core.component.load-slow-threshold`（缺省 200）
- [x] `ResourceComponentManager` 私有 helper `logLoadUsedTime(resourcePath, beginTime)`：debug 日志 + 阈值 warn
- [x] 计时落点裁定（审查 m2）：耗时仅在两个叶方法（`loadComponentModel(String)` / `(String,transform)`）记录；`loadComponentModelByUrl` 不另计时（其内部委托叶方法，避免 URL 加载双重日志）——URL 解析开销不单独观测（如实声明）
- [x] 单测（参照既有 `TestResourceComponentManager` 测试模型基建）：阈值 warn 触发/不触发两路（updateConfigValue 设极小阈值 + **独立 manager 实例/新资源路径**避免缓存命中干扰；restore 原值）；debug 日志不破坏既有加载行为（加载结果一致）
- [x] 范围明示：`parseComponentModel`（绕过缓存的 parse-only 路径，生产调用罕见）排除在外

Exit Criteria:

- [x] 单测全绿（nop-core 模块受影响面零回归）
- [x] 配置缺省 200ms；阈值语义可观测（warn 两路测试证明）
- [x] 设计 §5 XDSL 行落地态收敛
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 耗时观测语义落地（debug/warn 两路有测试证明）
- [x] focused verification 已完成（nop-core 受影响面零回归）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §5）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认日志点在真实加载路径被触发（测试或运行证据）
- [x] nop-ib test（nop-core）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

（无——biz 本地缺口维持既有 Plan 2622 watch-only 裁定，不重复登记）

## Non-Blocking Follow-ups

- WI7（默认日志模板）、WI8（结构化日志字段）。

## Closure

Status Note: WI6 交付完成：XDSL 加载耗时观测（debug 逐次 + 负阈值 warn 触发实证、加载行为/结果零变化、URL 委托叶方法不重复计时、parseComponentModel 排除声明）。biz 本地缺口维持 Plan 2622 watch-only。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2624-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2624-closure-auditor
- Evidence:
  - 实现 live 复核 PASS（两叶方法计时 + helper debug/warn 语义、URL 无双重计时、早退路径同样记录——L354/L386/L390 三记录点）
  - 审计者复跑 job-mxu3f2sd-37 exit 0（nop-core 模块全量 surefire 623/0，含 TestComponentLoadTiming 4 测试）；Live warn 证据：日志实测 `WARN nop.core.component.load-slow:resource=/test/t1/my-file.myext,usedTime=0,threshold=-1`
  - Anti-Hollow PASS（warn 分支可达——阈值 -1 语义；ListAppender 断言 warn+debug 事件）
  - Coverage PASS（parseComponentModel 排除声明；biz-local 维持 2622 watch-only 不重复登记）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0
  - Watch-only：TestRoundRobinSupplier 单次失败为既有 flaky（先于本计划、零 nop-commons 改动，审计者核实并在其复跑中通过）
  - CompletionException 失败路径 debug/warn 双记为外观性重复（审计 minor，非阻塞）

Follow-up:

- <<
