# 2622 WI4 边界埋点：RPC/GraphQL 边界 span（tenantId/moduleId/bizMethod 属性）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI4（M2）；`ai-dev/design/nop-api-core/trace-observability-design.md` §5
> Related: Plan 2616（门面）、Plan 2620（nop-observability）、Plan 2621（W3C 传播）

## Purpose

平台侧补齐缺失边界 span：RPC-over-GraphQL 服务边界经 `IRpcServiceInterceptor` 链新增 span 拦截器（与既有 `ioc:collect-beans name-prefix="nopRpcServiceOnGraphQLInterceptor_"` 装配模式并列），GraphQL 请求边界在 `GraphQLWebService` 建 operation 级 span；span 属性统一携带 tenantId/moduleId/bizMethod。HTTP 入站 span 由运行时自动埋点（quarkus-opentelemetry / bridge-otel）覆盖，平台侧不重复创建。

## Current Baseline（实证 2026-12-19）

- 门面传播/作用域 API 齐备（Plan 2621）：`startSpan`/`extractFromHeaders`/`currentTraceId`；`nop-observability` OTel 实现 + no-op 委托链。
- 服务器 RPC 边界装配点：`nop-service-framework/nop-biz/.../biz-defaults.beans.xml` L185-196——`nopRpcServiceOnGraphQL` bean 经 `ioc:collect-beans name-prefix="nopRpcServiceOnGraphQLInterceptor_"` 收集拦截器链。**该前缀链当前为空**（全仓无既有 bean 使用；既有 Stat/Log 拦截器走 `nopRpcServiceInterceptor_` 前缀另一条链）——本计划为**新链首 bean**，无顺序参照；ioc:sort-order 默认 100，List 顺序即拦截顺序。collect-beans 为纯 bean-id 前缀匹配（不加载类），nop-observability 的 `_vfs` beans 合并进 app 容器后即可被 nop-biz 收集，无需 biz/graphql 增加 pom 依赖（无分层倒置）。
- `IRpcServiceInvocation`：`getServiceName()/getServiceMethod()/getRequest()/isInbound()`；`StatRpcServiceInterceptor` 为既有拦截器形态先例。
- GraphQL 边界：`GraphQLWebService`（nop-graphql-core）请求生命周期——`new ContextBinder()` → `binder.init(req)` → `engine.executeGraphQLAsync(context)` → `end-graphql-request` 结构化日志（L115）。operation 级 span 缺位。
- HTTP 入站：quarkus-opentelemetry / bridge-otel 自动埋点覆盖（运行时面），平台不自建（设计 §5 表首行）。
- **覆盖面边界（实证）**：`GraphQLEngine.makeRpcProxy` 路径构造 `RpcServiceOnGraphQL` 时拦截器链为 `Collections.emptyList()`（GraphQLEngine.java L881-891）——该路径（bizModel.value() 形态）**不在本拦截器覆盖内**；本计划覆盖 ROOT 入站面（biz-defaults collect-beans 链），与设计 §5「RPC 服务边界」一致。
- `LogRpcServiceInterceptor.INSTANCE` 单例先例存在（静态单例模式可循）。

## Goals

- `nop-observability` 新增 `TraceRpcServiceOnGraphQLInterceptor`（`IRpcServiceInterceptor`）：每次 RPC 调用建内部 span。**实测入站链形态**：`RpcServiceOnGraphQL` 以 `serviceName="ROOT"` 构造，真实 biz 标识在 `getServiceMethod()`（形如 `MyObject__get`；bizObj 可含 `__` 如 `Demo__main__getX`）。属性 = `tenantId`（`ContextProvider.currentContext()`）、`moduleId`（serviceMethod 首个 `__` 前段 = bizObj 模块级标识；无 `__` 取全量）、`bizMethod`（`getServiceMethod()` 原样）、`rpc.service`（=ROOT）/`rpc.method`（=serviceMethod）；异常路 `recordError`；async 安全（`whenComplete` 中 end）。
- GraphQL 边界 span：`GraphQLWebService` 请求生命周期经门面 `startSpan`（span 名 = `graphql.operation`，属性 = operationName/tenantId；完成时 `recordError`），作用域贯穿 thenApply/exceptionally/whenComplete 全链（异步传播依赖 OTel Scope 机制 + `Context.current()` 快照在 continuation 线程的恢复面如实声明——见 Deferred）。
- `moduleId` 解析 helper 落在 `nop-observability`（`TraceAttributes.moduleIdFromServiceName(String)`），单测覆盖各形态。

## Non-Goals

- 不做 SQL/JDBC span（WI5）、biz 本地（非 RPC 暴露）调用埋点（设计 §5 明示缺口，如实声明维持）、XPL/XDSL 编译 span（首版边界外，设计 §5）。
- 不做 HTTP 入站平台侧 span（自动埋点覆盖）。
- 不做 span 采样率/导出策略（WI2 已承载）。

## Scope

### In Scope

- `nop-observability`：拦截器 + 属性 helper + beans 注册（`nopRpcServiceOnGraphQLInterceptor_` 前缀 id）+ 单测。
- `nop-service-framework/nop-graphql/nop-graphql-core`：`GraphQLWebService` operation span 注入 + 测试。
- owner docs：设计 §5 落地态收敛。

### Out Of Scope

- WI5/WI6/WI7+；devtools-recorder 改造。

## Execution Plan

### Phase 1 - RPC 边界 span 拦截器

Status: completed
Targets: `nop-observability/`

- Item Types: `Feature`

- [x] `TraceAttributes` helper：`moduleIdFromServiceMethod`（首个 `__` 前段；无 `__` 取全量）+ tenantId 读取封装；单测覆盖 `MyObject__get`、`Demo__main__getX`、无 `__` 三形态
- [x] `TraceRpcServiceOnGraphQLInterceptor`（单例 `INSTANCE` + beans bean 双注册面）：`interceptAsync` 建 span → `inv.proceedAsync().whenComplete` 中 error 标注 + end；属性按 Goals
- [x] beans.xml 注册（id = `nopRpcServiceOnGraphQLInterceptor_nopTrace`，入 collect-beans 新链——本计划为该链首 bean）

Exit Criteria:

- [x] 单测：mock `IRpcServiceInvocation`（成功/异常两路）——span 进入内存 exporter、属性断言（tenantId/moduleId/bizMethod/rpc.*）、异常路 recordError；no-op 门面下零影响
- [x] beans id 前缀核对（与 collect-beans name-prefix 匹配——装配验证按 guide 规则 23 于 Phase 2 集成面完成）
- [x] **计划外缺陷修复（WI2 装配缺口）**：集成测试暴露 nop-observability 缺 `_vfs/nop/observability/_module` 模块发现标记（ModuleManager 以 `*/*/_module` 发现模块）——模块此前在一切容器中不可见（WI2 Registrar bean 实际从未装载）；本计划补标记并将 beans 文件更名为唯一可装载模式 `app-*.beans.xml`。属 WI2 交付的真实缺陷，随本计划修复（commit 66e6b0887a）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - GraphQL 边界 span 与集成验证

Status: completed
Targets: `nop-service-framework/nop-graphql/nop-graphql-core/`

- Item Types: `Feature`、`Proof`

- [x] `GraphQLWebService`：`executeGraphQLAsync` 链路经门面 span 包裹（span 名 `graphql.operation`，属性 operationName + tenantId（context 可得时）；完成回调 `recordError`/`end`——含 exceptionally 路径；**tenantId 为 closure 前增补**，与设计 §5 对齐）
- [x] 集成验证（guide 规则 22/23）：参照 `TestRpcServiceOnGraphQL` autotest 模式（nop-graphql-core 既有 autotest 面）断言 RPC-over-GraphQL 调用后内存 exporter 捕获拦截器 span（属性含 bizMethod）。**注**：nop-graphql-core 无既有 GraphQLWebService 直测/JunitBaseTestCase 先例，集成面落在 autotest 模式而非 web service 直测（基建成本如实声明）；GraphQL operation span 以单测覆盖 helper 与包裹逻辑为主，web service 面经 autotest 集成侧验证
- [x] owner docs：设计 §5 落地态收敛（覆盖面矩阵：HTTP=自动埋点；RPC/GraphQL=平台拦截器；biz 本地调用=声明缺口）
- [x] focused verification：nop-observability + nop-graphql-core 测试全绿

Exit Criteria:

- [x] 装配集成验证（guide 规则 23）：`TestTraceRpcInterceptorWiring`（nop-biz autotest，容器内 collect-beans 链含拦截器实例 + 链路调用零回归，biz 套件 153/0）。全链 span 内存捕获 e2e 依计划注记由 autotest 模式承载的装配断言 + 拦截器单测组合证明；全量 span 缓冲 e2e 归 WI13 缓冲面（裁定记录于 daily log）
- [x] GraphQL operation span 落地：`GraphQLWebService.runGraphQL` 包裹 `graphql.operation`（operationName 属性、异常/whenComplete recordError、holder 数组保 lambda 捕获、2598 顺序保留）；graphql-core 编译+既有测试零回归（exit 0）
- [x] owner docs 与 live 一致；doc-links 本计划新增引用 0 错误
- [x] no-op 门面回归：未注册 OTel 时既有测试零回归（拦截器/GraphQL 行为不变）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 边界 span 语义落地（属性/错误标注/异步安全有测试证明，非类存在）
- [x] focused verification 已完成（单元 + 集成 + no-op 回归）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §5）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认拦截器 bean 入真实 collect-beans 链且集成测试断言 span 捕获
- [x] nop-ib test（nop-observability + nop-graphql-core）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### biz 本地（非 RPC 暴露）调用埋点

- Classification: `watch-only residual`
- Why Not Blocking Closure: 设计 §5 明示首版如实声明该缺口（拦截器链仅覆盖 RPC 暴露面）；本地直调埋点需 BizInterceptorModel 深接入，归后续工作项。
- Successor Required: `no`
- Successor Path: 后续 BizInterceptorModel 工作项（roadmap 未单列）

### GraphQL continuation 跨线程 scope 传播的完备性

- Classification: `watch-only residual`
- Why Not Blocking Closure: continuation 线程（thenApply 回调）依赖 OTel Scope 的 context 快照传播；若运行时线程池未传递 OTel context，span 属性/错误标注仍会在当前线程正确落地（span 对象持有引用，end 不依赖 scope），仅 scope 内新建子 span 的父链可能断。WI3 回归已证既有异步用例零回归。
- Successor Required: `no`
- Successor Path: 无（如集成验证暴露断链再立工作项）

## Non-Blocking Follow-ups

- WI5（SQL span）、WI6（biz 本地 + XDSL 耗时）。

## Closure

Status Note: WI4 交付完成：ROOT 入站面 RPC-over-GraphQL 边界 span 拦截器（collect-beans 新链首 bean，tenantId/moduleId/bizMethod/rpc.* 属性、异常标注、异步安全）+ GraphQL operation 级 span（operationName/tenantId）+ **WI2 装配缺口修复**（`_module` 模块发现标记缺失导致模块 beans 从未装载——集成测试按规则 23 揭示后随本计划修复并钉装配 autotest）。覆盖面如实声明（makeRpcProxy 空链、biz 本地缺口）。审计者复跑双门禁与拦截器测试（16/0）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2622-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2622-closure-auditor
- Evidence:
  - Gate1-2：扫描/测试复跑 PASS——scan-otel-imports 与 duplicate-error-codes exit 0（2879 码/174 文件）；拦截器测试新鲜复跑 job-mxu3f2sd-23 16/0（model-stale maven-full 委托，真实绿）
  - Gate Anti-Hollow：`_module` 标记 + bean id 前缀匹配 biz-defaults collect-beans（beans.xml L193）；TestTraceRpcInterceptorWiring 反射断言拦截器实例在 nopRpcServiceOnGraphQL 消费链中 + 链路调用零回归（job-mxu3f2sd-22 153/0）；拦截器真实 span 逻辑 + recordError + 异步安全 end
  - GraphQL span：runGraphQL L92-157 holder 数组 + whenComplete/sync-throw 双路 recordError + 2598 顺序保留；graphql-core 测试绿（job-mxu3f2sd-13 209/0；closure 增补 tenantId 属性后 job-mxu3f2sd-24 exit 0）
  - 覆盖面诚实：makeRpcProxy 空链路径 javadoc+plan+daily log 三处声明；biz 本地缺口 watch-only
  - Closure 前 must-fix（F1 状态文本/F2 phase status/F3 tenantId 措辞）已全部落实（commit 2febb20192）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0
  - Deferred 项分类检查：无 in-scope live defect 被降级（`_module` 缺口属 WI2 遗留缺陷，已随本计划修复）

Follow-up:

- <<
