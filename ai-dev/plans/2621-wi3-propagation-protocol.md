# 2621 WI3 传播协议规范化（W3C traceparent/baggage + IContext 只读视图 + MDC 标准键）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI3（M1）；`ai-dev/design/nop-api-core/trace-observability-design.md` §4/§9.5/§9.6/§9.7
> Related: Plan 2616（门面）、Plan 2620（nop-observability）

## Purpose

线上传播协议完全对齐 W3C Trace Context：入站识别 `traceparent`、出站注入 `traceparent`/`baggage`（白名单 + 4KiB 上限）；旧私有头 `nop-trace` 直接移除（**无兼容期**，调用方为平台可控内部系统）；`IContext.traceId` 改为门面只读视图（删除写入口）；MDC 键规范化为标准 `traceId`/`spanId`。破坏性变更在 CHANGELOG 列明。

## Current Baseline（grep 实证 2026-12-19）

- 门面与适配模块已落地：Plan 2616（`io.nop.api.core.trace`，no-op 默认）、Plan 2620（`nop-observability` OTel 实现 + Registrar）。全仓零 `io.opentelemetry` import 于护栏模块。
- `nop-trace` 引用面（全部）：
  - `ApiConstants.java` L58 `HEADER_TRACE`、L304 `MDC_NOP_TRACE`；
  - `ApiHeaders.java` L228-242 `setTrace`/`getTrace`/`getTrace(msg,value)`（后者已 @Deprecated）；
  - `ContextHttpServerFilter`（入站读 `nop-trace`/UUID 兜底、响应回写 `nop-trace`、MDC 写 `MDC_NOP_TRACE`）；
  - `TraceContextHttpClientEnhancer`（出站补 `nop-trace`）；
  - `ContextBinder`（RPC 入站复制 `nop-trace` → `IContext.setTraceId`）；
  - `ClientContextRpcServiceInterceptor`（RPC 出站注入，具体行号落地时核对）；
  - `docs/dev-guide/microservice/rpc-design.md` L333 与 `docs-en` 对应行（遗留文档事实行）。
- `IContext.setTraceId` 写入方（全部，含声明）：`ContextProvider.copyContext`（L294）、`BatchTask`（L393）、`ContextHttpServerFilter.initContext`、`ContextBinder.initContext`、`IContext`/`BaseContext`/`DelegateContext` 声明。`IContext.getTraceId()` 主代码读取方（全部）：ContextHttpServerFilter L49/L55、TraceContextHttpClientEnhancer L53、ClientContextRpcServiceInterceptor L131、ContextProvider L294——全部在本计划迁移面内。IContext 实现者仅 BaseContext + DelegateContext（另有测试 JDK-proxy——default 方法对 Proxy 透明）；BaseContext 无 clone/equals/toString/Serializable 触及 traceId，字段删除低风险。
- MDC：`AuthMDCHelper` 只写 `nop-tenant`/`nop-session`/`nop-user`（保留不变）；traceId 的 MDC 写点仅 `ContextHttpServerFilter`。
- `DevToolsCorsFilter`（nop-devtools-gateway）经 **`ApiConstants.HEADER_TRACE` 常量**引用 `nop-trace`（L38 Allow-Headers、L44 Expose-Headers；字面 grep 因经常量不可见）——按设计 §9.7 需替换为 `traceparent`。
- 门面接口当前无传播方法（extract/inject 缺位——本计划新增）。
- `traceparent`/`baggage` 解析依赖 OTel propagator：OTel import 只允许在 nop-observability（OTel allow-zone），故传播逻辑经**门面新增 API** 承载（见 Goals），http-api/rpc-api 只依赖 api-core 门面。

## Goals

- `TraceFacade` 新增传播 API（默认方法，additive，no-op 实现同步落地）：
  - `extractFromHeaders(Map<String,Object> headers)` → `TraceScope`（值可能为 String 或 List，沿用 `ApiHeaders.getHeader` 既有解包语义）：契约「scope 存续期间 `currentTraceId()` 返回本次请求 traceId」；header 名大小写不敏感解析（servlet 可能混写、vertx 小写——实现统一 lower-case 归一）；多个 `traceparent` 值存在 → 按 W3C 规则视为非法 → 新 root。OTel 实现：W3C propagator 解析 `traceparent`（+`baggage`）→ remote parent child span current；无头 → 新 root（采样决定）。no-op 实现：局部生成器 scope（生成 UUID 形 traceId，`IContext.getTraceId()` 可读——**不低于现状**）。返回 null 属非法（实现禁止），调用方按空安全处理。
  - `currentTraceparent()` → 当前上下文的 W3C `traceparent` 字符串（无有效 OTel span 时返回 null——no-op 不跨进程传播，为有意语义）。
  - `injectToHeaders(Map<String,List<String>> headers)` → 写 `traceparent` + 白名单内 `baggage`（键白名单 `nop.trace.baggage.allowed-keys` 缺省 `tenantId,userId`；总长上限 4KiB，超出截断丢弃 baggage 保留 traceparent）。no-op 实现：空操作。
- HTTP 边界（`ContextHttpServerFilter`）：入站 `facade.extractFromHeaders` 包裹整请求；响应回写 `traceparent`（有值时）；MDC 写标准键 `traceId`（新常量 `ApiConstants.MDC_TRACE_ID`），finally 恢复逻辑同构迁移。
- HTTP 出站（`TraceContextHttpClientEnhancer`）：改为 `facade.injectToHeaders`（删除 `nop-trace` 写入）。
- RPC 边界：`ContextBinder` 入站改 `extractFromHeaders`；`ClientContextRpcServiceInterceptor` 出站改 `injectToHeaders`。
- `IContext` 视图化：`setTraceId` 删除；`getTraceId()` 变为门面只读视图（接口 default 方法 → `TraceFacadeProvider.instance().currentTraceId()`）；`BaseContext.traceId` 字段与读写器删除；`DelegateContext`/`ContextProvider`/`BatchTask` 迁移。
- 常量清理：`HEADER_TRACE`、`MDC_NOP_TRACE` 删除；新增 `MDC_TRACE_ID="traceId"`、`MDC_SPAN_ID="spanId"`；`ApiHeaders.setTrace/getTrace` 删除。
- 发布说明：`CHANGELOG.md` 增破坏性变更条目（删除清单 + 迁移点）；`docs/dev-guide/microservice/rpc-design.md` 与 `docs-en` 的 `nop-trace` 行更新为 `traceparent`（docs/ 为遗留目录，仅事实修正）。

## Non-Goals

- 不做 baggage 的响应式 context-propagation 集成面重构（reactive 路径当前依赖 OTel scope 机制，仅如实验证既有异步用例不回归）。
- 不做 HTTP/RPC 边界 span 属性补齐（tenantId/moduleId——WI4）。
- 不改 `nop-record-session` 等录制头透传逻辑（enhancer 既有三录制头透传保持）。
- 出站注入签名适配：`ApiRequest.getHeaders()` 为 `Map<String,Object>` 单/多值混合——inject 目标类型与调用面之间加最小适配（单值写入），不改变 ApiRequest 语义。
- 不改 WI7 日志模板（仅落地 MDC 键）。

## Scope

### In Scope

- `nop-kernel/nop-api-core`：`TraceFacade` 传播默认方法、`ApiConstants`、`ApiHeaders`、`IContext`/`BaseContext`/`DelegateContext`/`ContextProvider`（含对应测试更新）。
- `nop-observability`：OTel extract/inject 实现 + W3C roundtrip 测试。
- `nop-network/nop-http-api`、`nop-network/nop-rpc-api`、`nop-network/nop-rpc-core`：边界改造 + 测试。
- `nop-batch/nop-batch-core`：`BatchTask` 迁移。
- `nop-dev-tools/nop-devtools-gateway`：CORS Allow/Expose 列表 `HEADER_TRACE` → `traceparent`（常量删除的编译面）。
- `CHANGELOG.md`（已实证存在于仓库根）、`docs/dev-guide/microservice/rpc-design.md` L333、`docs-en` L335。

### Out Of Scope

- WI4+ 埋点；`nop-devtools-recorder` 改造；前端/devtools CORS（实证 N/A）。

## Execution Plan

### Phase 1 - 门面传播 API 与双实现

Status: planned
Targets: `nop-kernel/nop-api-core/.../trace/`、`nop-observability/`

- Item Types: `Feature`

- [x] `TraceFacade` 新增三个 default 方法（extractFromHeaders/currentTraceparent/injectToHeaders），javadoc 明确契约（scope 语义、null 禁止、no-op 语义）
- [x] no-op 实现：extract 生成局部 traceId scope；currentTraceparent 返回 null；inject 空操作
- [x] OTel 实现：W3C Trace Context propagator（extract/inject，header 名 lower-case 归一 + List 解包 + 多值非法→新 root）+ baggage 白名单与 4KiB 上限（`nop.trace.baggage.allowed-keys`，AppConfig 读取；白名单仅约束 inject 出站方向——入站外来 baggage 进入上下文但不转发、不落 span 属性）
- [x] 单测：OTel roundtrip（父 traceparent → child 同 traceId；inject 产物可再解析；baggage 白名单外键不写入；超长丢弃）；no-op 路径 extract 产 traceId（独立局部作用域语义，非 startSpan 复用——spanId 无关紧要但 traceId 必须与 currentTraceId/视图读数一致）、inject 空操作

Exit Criteria:

- [x] 门面既有公共方法零 diff（仅新增 default 方法）
- [x] `nop-observability` 测试全绿（roundtrip/白名单/上限/no-op 委托）
- [x] 护栏扫描 exit 0（OTel import 仅在 allow-zone）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - HTTP 边界改造

Status: planned
Targets: `nop-network/nop-http-api/`

- Item Types: `Fix`、`Feature`

- [x] `ContextHttpServerFilter`：入站 extract 包裹、响应回写 `traceparent`（有值时）、MDC 标准键迁移、finally 恢复逻辑同构；`BaseContext.runOnContext/executeWithContext` 捕获/恢复门面 scope（F2 跨线程契约的承载点）
- [x] `TraceContextHttpClientEnhancer`：改 `injectToHeaders`，删 `nop-trace` 写入
- [x] 测试：stub IHttpServerContext（复用模块内既有 FakeContext 测试基建）—— (a) 入站带 `traceparent` → scope 内 `IContext.getTraceId()` 等于远端 traceId、响应含 `traceparent`；(b) 无头 → 新 traceId 生成、MDC `traceId` 落盘；(c) no-op 门面（未注册 OTel）路径不低于现状（`IContext.getTraceId()` 非空 + MDC 落盘 + 响应头缺失为有意语义断言）；(d) **跨线程可见性**：scope 内捕获 IContext，经 `BaseContext.runOnContext/executeWithContext` 在工作线程读取 `getTraceId()`——契约「视图值随门面 scope 走，跨线程读取需 runOnContext/executeWithContext 承载（其实现须捕获/恢复门面 scope，随本 Phase 落地）」

Exit Criteria:

- [x] nop-http-api 测试全绿（含既有用例零回归）
- [x] `nop-trace` 在 nop-http-api 无残留（grep）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - RPC 边界与 IContext 视图迁移

Status: planned
Targets: `nop-network/nop-rpc-api/`、`nop-network/nop-rpc-core/`、`nop-kernel/nop-api-core/context/`、`nop-batch/`

- Item Types: `Fix`

- [x] `ContextBinder`：入站 `extractFromHeaders`（ApiRequest headers 扁平化 helper），删除 `setTraceId` 复制
- [x] `ClientContextRpcServiceInterceptor`：出站 `injectToHeaders`
- [x] `IContext.setTraceId` 删除、`getTraceId` 视图化；`BaseContext` 字段删除；`DelegateContext`/`ContextProvider`/`BatchTask` 迁移（编译期暴露全部遗漏点）
- [x] 测试：RPC 入站带 `traceparent` → scope 内 `IContext.getTraceId()` 一致；api-core 既有 context 测试零回归（`TestApiCoreSpiSurface` 等如引用 setTraceId 随迁）

Exit Criteria:

- [x] 全仓 `setTraceId(` 引用为 0（grep）；`HEADER_TRACE`/`MDC_NOP_TRACE`/`ApiHeaders.setTrace/getTrace` 零残留
- [x] nop-rpc-api/nop-rpc-core/nop-api-core/nop-batch-core/nop-observability/nop-http-api 六模块 nop-ib test 全绿
- [x] `CHANGELOG.md` 破坏性变更条目 + docs/docs-en 事实行更新完成
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 传播协议语义落地（W3C 入站/出站 + 白名单 + 上限有测试证明；no-op 退化不低于现状有测试证明）
- [x] focused verification 已完成（六模块测试 + grep 零残留）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] 破坏性变更已在 CHANGELOG 与遗留文档列明（owner doc 同步完成）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者复跑 roundtrip 测试与 grep 残留检查，确认门面传播方法被 filter/binder 运行时消费
- [x] nop-ib test（六受影响模块 + 全量编译面）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### traceresponse 响应头

- Classification: `watch-only residual`
- Why Not Blocking Closure: W3C Trace Context Level 2 的正式响应头为 `traceresponse`（draft 状态），设计 §4 已裁定首版回写 `traceparent`、规范转正后切换。
- Successor Required: `no`
- Successor Path: 无（W3C 转正后跟随）

### reactive 路径的 context-propagation 专项集成

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本计划覆盖既有异步用例零回归 + OTel Scope 机制天然覆盖 ThreadLocal 快照恢复；专门的 reactive 管道（Reactor/WebFlux 自定义调度）属 WI4+ 边界埋点时按运行时矩阵再验。
- Successor Required: `no`
- Successor Path: WI4 运行时矩阵

## Non-Blocking Follow-ups

- WI4（边界 span 属性补齐）、WI7（默认日志模板消费 MDC 标准键）。

## Closure

Status Note: WI3 交付完成：全平台传播协议规范化为 W3C Trace Context（入站 extract 贯穿请求、出站 inject traceparent+白名单 baggage 4KiB 上限、确定性注入兜底）；旧私有头 nop-trace 及全部常量/方法删除（无兼容期）；IContext.traceId 只读视图 + 跨线程恢复（runOnContext/executeWithContext 内建 attachTraceId）；MDC 标准键 traceId/spanId。审计者复跑 grep（功能引用零残留）、双工具门禁、测试新鲜绿（job-mxu3f2sd-4/5）。破坏性变更已落 CHANGELOG 专段与遗留文档行。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2621-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2621-closure-auditor
- Evidence:
  - Gate1：grep 复核——setTraceId/HEADER_TRACE/MDC_NOP_TRACE/ApiHeaders.setTrace|getTrace 功能引用 0（仅注释迁移说明）；nop-trace 字面 0 功能使用（OTel 探测 span 显示名 "nop-trace-facade-probe" 为 watch-only 外观项，非协议使用）
  - Gate2：duplicate-error-codes 2879 码 exit 0；scan-otel-imports exit 0
  - Gate3：审计者新鲜复跑 TestOtelTracePropagation（job-mxu3f2sd-4，11/0）与 TestW3CTracePropagationFilter（job-mxu3f2sd-5，4/0，surefire 实证）
  - Gate4 Anti-Hollow：filter/enhancer/binder/interceptor/BaseContext/IContext 全链路读码，无空方法/静默跳过；作用域生命周期（filter 贯穿、binder 持有随 close 关闭、跨线程 attach 恢复）连通
  - Gate5：no-op ≥现状 断言实证（getTraceId 非空 + MDC + 无响应头=有意语义）
  - Gate7：CHANGELOG 破坏性专段 + docs/docs-en 行更新 + CORS 列表 traceparent
  - Gate8：deferred 分类诚实（traceresponse watch-only；reactive→WI4 带回归理由）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0
  - Watch-only 备注：探测 span 显示名含旧字符串，后续 WI 可顺手改（非协议使用）

Follow-up:

- <<
