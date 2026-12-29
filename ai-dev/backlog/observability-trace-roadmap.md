# Observability Trace Roadmap（平台 Trace 体系完善）

> 状态约定同 `deep-analysis-roadmap.md`：工作项粒度对应一个可独立交付的 plan
> （2–6 phases）；完成以 checkbox 勾选为准，勾选以独立审计通过为前提。
>
> **2026-12-29 复核：** WI13/WI14 已改回 `[ ]`，不再代表当前完整交付。Plan 2630 已交付 `errorStats`/`findTraces(errorCode, limit)`/`spanSummaries` 三查询；`getTrace(traceId)` 曾被 deferred，现由 R1.3（Plan 2712）交付。分析控制台页面不在已交付范围，最小“错误→trace→录制”体验由 `fullstack-trace-recorder-completion-roadmap.md` 的 R5.1 接续。

## 目的

把平台从"扁平 traceId + 指标 + 开发期录制器"升级为符合行业标准（OpenTelemetry）
的 trace 体系，并补齐日志关联、错误聚合与链路分析工具，使任一请求可以：
按 traceId 还原完整调用链、按 errorCode 反查链路、识别重复异常并定位慢环节。

现状基线（调研证据见设计文档 §2）：

- 已有：`nop-trace` traceId 全链传播（HTTP filter / RPC ContextBinder / 出站 enhancer / MDC 常量）、
  micrometer 指标（SQL Timer/RPC 统计）、`GlobalStatManager` 慢 SQL 统计、
  `DevStat`/`DevDoc`/`DevTool` 诊断 BizModel、`nop-devtools-recorder` 边界 span 采集（开发期录制会话制）、
  `NopException` 的 errorCode+seq+`@_loc` 异常自描述
- 缺失：span 树（spanId/parentSpan）、标准 trace 上下文与传播协议（历史基线：日志 pattern 未携带 traceId 的 MDC 值，修订前旧键为 `nop-trace`，本 roadmap 将规范为标准键 `traceId`/`spanId`；仓库无默认 logback/log4j2 模板）、
  biz 方法与 XDSL 加载无统一耗时埋点、错误码无聚合去重与 traceId 索引、
  无构建期重复 errorCode 校验、无按 traceId 的链路还原查询

## 框架复用（不得重建的能力）

- trace API/SDK：OpenTelemetry Java（API + SDK + context 传播），不自研 span 树协议
- 运行时适配：Quarkus 侧用 `quarkus-opentelemetry` 扩展；Spring 侧用
  `micrometer-tracing` + `micrometer-tracing-bridge-otel`（micrometer-core 已在依赖树）
- 自动埋点：优先利用 Quarkus 扩展 / JDBC instrumentation 的自动埋点
  （Javaagent 为部署期可选增强，与 SDK 方式互斥，见设计 §3.2），
  平台只补框架特有边界（XDSL 加载、biz 方法、GraphQL）
- 现有传播链改造而非替换：线上传播统一为标准 W3C `traceparent`/`baggage` 头；
  旧私有头 `nop-trace` 直接移除，**不做兼容期**（调用方均为平台可控内部系统，随本版本同步升级）
- 统计与诊断面：`GlobalStatManager`/`JdbcSqlStat`、`DevStat`、`DevDoc` 的 BizModel+`@Auth` 范式
- 录制器：`nop-devtools-recorder` 的 RecordingServiceBoundaryCollector + `nop-devtools-gateway` 的 SpanCorrelator 作为开发期深录制的补充通道

## 工作项

### M1 — 标准底座（OTel 门面与双运行时适配）

- [x] WI1 内部 trace 门面：在 nop-api-core 定义 `ITraceSpan`/`TraceScope` 薄门面 + no-op 默认实现（本地 traceId 生成/读取 API 单测证明；no-op 路径行为不低于现状的**运行时 parity 验收归 WI3**，Plan 2616 裁定，见设计 §9.5），核心模块（nop-core/nop-xlang/nop-orm/nop-biz）只依赖门面，不出现 OTel import（Plan: `ai-dev/plans/2616-wi1-trace-facade.md`；Owner: `ai-dev/design/nop-api-core/trace-observability-design.md`；deps: 无）
- [x] WI2 OTel 适配模块：新增顶层模块 `nop-observability`（运行时组件，不放入 nop-dev-tools 开发期工具面）提供 OTel-backed 实现——Quarkus 运行时桥接 `quarkus-opentelemetry`，Spring 运行时桥接 `micrometer-tracing` + `micrometer-tracing-bridge-otel`；采样策略可配（默认 parent-based sampling）（Plan: `ai-dev/plans/2620-wi2-observability-otel-adapter.md`；deps: WI1；应用级自动装配端到端验证归部署面/WI15，裁定见该 plan Deferred But Adjudicated）
- [x] WI3 传播协议规范化：线上传播统一为 W3C `traceparent`/`baggage`（出站 baggage 键白名单 + 总长上限）；旧私有头 `nop-trace` **直接移除，不做兼容期**——删除 `ApiConstants.HEADER_TRACE`/`MDC_NOP_TRACE` 常量与 `ApiHeaders.setTrace/getTrace`，`ContextHttpServerFilter` 改为标准协议（入站仅识别 `traceparent`，响应回写 `traceparent`）；`IContext.traceId` 改为 OTel Context 只读视图（`setTraceId` 存量调用方清单迁移：BatchTask/ContextProvider/DelegateContext/ContextHttpServerFilter/ContextBinder）；MDC 键直接改用 micrometer-tracing 标准键 `traceId`/`spanId`（`AuthMDCHelper` 等写入点同步迁移），tenant/session/user 键保留 `nop-` 前缀；破坏性变更在发布说明列明（Plan: `ai-dev/plans/2621-wi3-propagation-protocol.md`；deps: WI2；DevToolsCorsFilter CORS 列表同步迁移为实证新增点；traceresponse 与 reactive 专项裁定见该 plan）

### M2 — 关键路径埋点补齐

- [x] WI4 HTTP/RPC/GraphQL 边界 span：确认自动 instrumentation 覆盖面，平台侧补齐缺失边界（GraphQL resolver、RPC 服务拦截器改造为 span 创建点），span 属性统一携带 tenantId/moduleId/bizMethod（Plan: `ai-dev/plans/2622-wi4-boundary-spans.md`；deps: WI2；ROOT 入站面拦截器 + GraphQL operation span；makeRpcProxy 路径与 biz 本地调用覆盖面裁定见该 plan；**顺带修复 WI2 模块 `_module` 标记缺失装配缺口**）
- [x] WI5 SQL span 与耗时：JDBC 层接入 OTel JDBC instrumentation 或在 `JdbcTemplateImpl` 建 span（sql 文本、usedTime、rows），与 `DaoMetricsImpl` 并存不重复计数（Plan: `ai-dev/plans/2623-wi5-sql-spans.md`；deps: WI4；落地为 `runWithConnection` 单一收口 span——OTel JDBC instrumentation 移交 WI15 部署面裁定；rows 由 DaoMetrics readCount 承载）
- [x] WI6 biz 方法与 XDSL 加载埋点：biz 方法统一耗时——挂载点为 `IRpcServiceInterceptor` 链新增 span 拦截器（与 `StatRpcServiceInterceptor` 并列）或 `BizInterceptorModel` 声明式挂接（非 RPC 暴露的本地 biz 调用缺口如实声明）；`ResourceComponentManager` 正常加载路径补耗时日志（debug 级 + 慢加载阈值 warn），支撑"加载即分析"链路观测（deps: WI4；biz-RPC 面由 Plan 2622 拦截器交付、biz 本地缺口维持 watch-only；XDSL 耗时由 Plan `ai-dev/plans/2624-wi6-xdsl-load-timing.md` 交付）

### M3 — 日志与 trace 关联

- [x] WI7 默认日志模板：nop-log 提供默认 logback/log4j2 配置模板，pattern 含 `%X{traceId}`/`%X{spanId}`（micrometer-tracing 标准 MDC 键）及 tenant/user，应用未自定义时自动生效（Plan: `ai-dev/plans/2625-wi7-default-log-templates.md`；deps: WI3；log4j2 运行时端到端验证裁定 watch-only——仓内无 log4j2 应用测试台）
- [x] WI8 结构化日志补 traceId 字段：`nop.jdbc.run`、`nop.graphql.end-graphql-request`、RPC 拦截器日志增加 traceId/spanId 键值（Plan: `ai-dev/plans/2626-wi8-structured-log-fields.md`；deps: WI3；TraceFacade.currentSpanId additive API；GraphQL 点无运行断言基建如实声明；**顺带修复 WI4 graphql span tenantId 引用不存在的 getTenantId 导致的 graphql-core 编译红**）
- [x] WI9 moduleId 入 MDC：核心 biz/orm 组件在日志点携带所属模块（Plan: `ai-dev/plans/2627-wi9-moduleid-mdc.md`；deps: WI7；覆盖 ROOT 入站 actions-map 路径，query-fetcher 与 biz 本地调用不覆盖——plan 裁定；**顺带修复 WI2 缺 `_module` 标记导致模块 beans 未装载的装配缺口**）

### M4 — 错误编号体系增强

- [x] WI10 构建期重复 errorCode 校验：扫描全部 `XxxErrors.java`/`app.errors.yaml`，检测重复/冲突码并在 CI 门禁失败（Plan: `ai-dev/plans/2617-wi10-duplicate-error-code-gate.md`；含存量 13 处重复码修复；前缀/i18n-key 检测按 owner 约定裁定不做，见该 plan Deferred But Adjudicated）
- [x] WI11 错误聚合与去重：按 errorCode 聚合内存/可持久化计数器（首次/最近 seq、发生次数、最近参数），重复异常识别与可选限流——只做聚合计数，traceId 索引归 WI12 避免双写；`NopException.alreadyTraced` 语义贯通（Plan: `ai-dev/plans/2628-wi11-error-stats.md`；deps: WI1；可选限流缺省关闭——`nop.error-stats.rate-limit.*`；非 NopException 不计数为显式契约）
- [x] WI12 errorCode→traceId 索引：异常发生时记录 (errorCode, traceId, 时间) 环形缓冲，供反查（Plan: `ai-dev/plans/2629-wi12-trace-id-index.md`；deps: WI11, WI3；hook-time traceId 语义限制已声明——设计 §7；spanId 一并记录）

### M5 — 链路分析工具

- [x] WI13 DevTrace BizModel：完整 span 树还原、错误反查与慢环节排行（deps: WI4, WI12）。Plan 2630 交付 `errorStats`、`findTraces(errorCode, limit)`、`spanSummaries`；`getTrace(traceId, limit)` 由 Plan 2712（R1.3）补齐（found/spans/unavailableReason 契约 + 真实 ERP 联调证据 `evidence:2026-12-29-r13-gettrace-erp-proof`），并修复了 WI13 遗留的 bean 未注册 live defect。`slowSpans` 继续以 `spanSummaries` 客户端排序承载（Plan 2630 既有裁定）。分析控制台页面仍归 R5.1。
- [ ] WI14 分析控制台页面：链路瀑布图 + 错误排行 + 慢 SQL/RPC 视图。Plan 2632 只裁定了前端开发边界；页面未交付，数据面的三查询不等于页面完成。最小“错误→trace→录制”体验由 `fullstack-trace-recorder-completion-roadmap.md` 的 R5.1 接续（完整独立分析控制台不在其承诺内）。
- [x] WI15 导出集成（可选）：OTLP exporter 开关化配置，对接外部 APM（Plan: `ai-dev/plans/2631-wi15-otlp-exporter.md`；deps: WI2；`nop.trace.otlp.enabled`/`endpoint` 配置键，自建 SDK 路径条件挂接 OtlpGrpcSpanExporter；运行时端到端验证归部署面外部 APM 接入）

## 依赖图

```mermaid
graph TD
  WI1 --> WI2 --> WI3 --> WI7 --> WI9
  WI2 --> WI4 --> WI5
  WI4 --> WI6
  WI3 --> WI8
  WI3 --> WI12
  WI1 --> WI11 --> WI12 --> WI13
  WI4 --> WI13
  WI13 --> WI14
  WI2 --> WI15
  WI10
```

## 跨领域关注点

- **标准优先**：一切协议（传播头、span 模型、exporter）以 OTel/W3C 为准；自研只保留内部门面，无任何私有协议头。
- **零依赖原则**：nop-kernel 核心模块不得新增 OTel 编译依赖，只依赖 WI1 门面。
- **性能**：span 创建需走采样开关；默认采样率保守（如 parent-based 1.0 开发期、生产可配），环形缓冲有界防内存膨胀。
- **响应式兼容**：context 传播必须覆盖 reactive 路径（OTel context-propagation 集成），不得只挂 ThreadLocal。
- 错误聚合属于诊断数据，不进业务 ORM 实体，走独立存储（内存 + 可选文件）。
