# nop 平台 Trace 体系完善设计（对齐 OpenTelemetry 标准）

Status: draft
Roadmap: `ai-dev/backlog/observability-trace-roadmap.md`
Related: `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConstants.java`（HEADER_TRACEPARENT 与 MDC 常量）、
`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/context/IContext.java`（traceId）、
`nop-dev-tools/nop-devtools-recorder/`（现有边界 span 采集）

## 1. 目标与非目标

目标：

- 任一 HTTP/RPC/GraphQL 请求可用标准工具（任何 OTel 兼容后端）还原完整调用链
- 平台框架特有的执行环节（biz 方法、XDSL 资源加载、XPL 编译）纳入同一 trace 树
- 日志与 trace 双向可关：日志带 traceId，trace 引用关键日志事件
- 重复异常按 errorCode 可识别（聚合计数 + 最近发生列表 + traceId 索引），构建期防错误码冲突
- 提供诊断查询面：按 traceId 还原、按 errorCode/耗时反查、慢环节排行

非目标：

- 不自研 span 树协议、传播协议或 exporter——全部采用 OpenTelemetry / W3C 标准
- 不内置完整 APM 后端：平台侧只做采集 + 有限环形缓冲 + 查询面；长期存储交给外部（OTLP 导出）
- 首版日志↔trace 关联靠 traceId 字符串（MDC + 结构化日志键），不引入 OTel Logs 信号；metrics exemplar 同样不在首版范围（micrometer 已支持，后续可作为增强项）
- 不改造 `nop-devtools-recorder` 的录制/回放语义（它继续作为开发期深录制通道）
- 第一版不做 XLang 表达式级 span（粒度过细），XPL 模板编译以整体 span 为界

## 2. 现状基线（调研事实）

| 已有 | 位置 |
|---|---|
| W3C `traceparent` 生成/透传（HTTP 入口与异常路径回写） | `nop-http-api/.../ContextHttpServerFilter.java` |
| RPC 入口复制 traceId 到 IContext | `nop-rpc-api/.../ContextBinder.java` |
| 出站 HTTP 透传 | `nop-http-api/.../TraceContextHttpClientEnhancer.java` |
| MDC 常量与绑定（tenant/session/user/trace） | `ApiConstants.java:301-304`、`AuthMDCHelper`、`ContextHttpServerFilter` |
| SQL 指标与慢查询参数 | `DaoMetricsImpl`、`GlobalStatManager`/`JdbcSqlStat` |
| 日志耗时埋点（部分） | `JdbcTemplateImpl`（nop.jdbc.run）、`GraphQLWebService`（end-graphql-request）、RPC 拦截器 |
| 异常自描述（errorCode+seq+`@_loc`+XPL 栈） | `NopException.java` |
| 诊断 BizModel 范式 | `DevStatBizModel`/`DevDocBizModel`（`@Auth(roles="admin")`） |
| 开发期 span 采集 | `nop-devtools-recorder` 的 RecordingServiceBoundaryCollector + `nop-devtools-gateway` 的 SpanCorrelator |

| 缺失 | 后果 |
|---|---|
| spanId/parentSpan 树 | 只能按单级 traceId 标记，无法还原调用链 |
| 标准传播协议 | 须使用 W3C `traceparent`/`baggage`，否则外部系统无法接续 |
| 默认日志 pattern 须携带 `traceId`/`spanId` MDC 值（规范键 `%X{traceId}`/`%X{spanId}`；仓库无 logback/log4j2 模板） | 否则 traceId 采集了但默认不落盘 |
| biz 方法、XDSL 加载统一埋点 | 框架核心路径不可观测 |
| errorCode 聚合去重、构建期重复码校验 | 重复异常不可识别，码冲突靠 review |
| 按 traceId 的链路还原查询 | DevStat 只有全局聚合 |

## 3. 选型决策：采用 OpenTelemetry 标准 + 内部薄门面

### 3.1 为什么用标准实现

平台是 **Spring/Quarkus 双运行时**（`nop-spring`、`nop-quarkus`，Quarkus platform 4.0.0.Beta1）。两个生态的 trace 标准已经收敛到 OTel：

- Quarkus 官方 trace 方案是 `quarkus-opentelemetry` 扩展（自动覆盖 REST 客户端/服务端、JDBC 等）
- Spring Boot 3 官方方案是 Micrometer Tracing，通过 `micrometer-tracing-bridge-otel` 落到 OTel
- `micrometer-core` 已在平台依赖树（nop-commons），metrics 与 trace 同栈
- 采用标准即免费获得：Javaagent 自动埋点、W3C traceparent 互操作、OTLP/各 APM exporter 生态

自研 span 栈的替代方案被否决：协议无法与两个生态的自动埋点互通，长期维护成本高于适配层。

### 3.2 采集方式取舍与依赖分层（零依赖原则）

**裁决：首选 SDK 方式（Quarkus 扩展 / micrometer-tracing bridge），Javaagent 仅作可选增强、默认排除。** 理由：agent 自注入的 span 与平台门面自建 span 属两条创建路径，agent 接管 `GlobalOpenTelemetry` 后采样/processor 归属与门面取到的实例是否同一套难以保证；SDK 方式下平台与框架 span 天然同一 TracerProvider。Javaagent 可作为部署期增强开关（文档明示与 SDK 方式二选一）。

门面实例获取顺序约定：`TraceFacade` 惰性调用 `GlobalOpenTelemetry.get()`——优先返回运行时（quarkus 扩展 / bridge-otel）已注册的实例，无则适配模块自行初始化 SdkOpenTelemetry，无适配模块则 no-op。

```
nop-kernel 核心模块（nop-core/nop-xlang/nop-orm/nop-biz/nop-graphql）
        │  仅依赖 nop-api-core 的门面接口
        ▼
nop-api-core: ITraceSpan / TraceScope / TraceFacade（no-op 默认实现，
        │      内部保留本地 traceId 生成路径作为降级后备，见 §9.5）
        ▼
nop-observability（已落地，Plan 2620）: OTel 适配
  ├── OpenTelemetrySdk 初始化（可被运行时注入的 SdkOpenTelemetry 覆盖）
  ├── Quarkus 运行时: 让位给 quarkus-opentelemetry 的全局 OTel（GlobalOpenTelemetry）
  └── Spring 运行时: micrometer-tracing-bridge-otel（OTel API 相同，bridge 不同）
```

- 核心模块的 pom 不出现 `opentelemetry-*` 依赖；违反者以 CI 门禁检查（import 扫描：`ai-dev/tools/scan-otel-imports.mjs`，护栏模块 nop-core/nop-xlang/nop-orm/nop-biz/nop-graphql/nop-api-core）。
- **门面落地契约（已实现，Plan 2616）**：接口集 `io.nop.api.core.trace`（TraceFacade/TraceScope/ITraceSpan）；持有器 `TraceFacadeProvider` 注册契约与 `ContextProvider` 一致（重复注册非 null 抛错、两段式替换）；默认 no-op 实现——无锁、无 I/O，span 为共享无状态单例，局部 traceId 生成器（SecureRandom，W3C 形状 32-hex traceId / 16-hex spanId），作用域 close 恢复进入前局部状态；traceId 读取顺序「当前 trace 上下文有效值 → 局部生成器当前值」的 OTel 分支点由 WI2 适配实现注入，WI1 门面为 JDK-only、无 OTel 分支。采样语义不在门面接口定义（归 WI2 适配层的 OTel Sampler）。运行时 parity（「no-op 路径不低于现状」）在 WI3 接线 `IContext` 视图/MDC/HTTP 入口后按 WI3 验收。
- Quarkus 运行时优先使用扩展自身初始化的 OTel 实例；适配模块检测已注册的全局实例则不重复初始化。
- 无适配模块时门面退化为 no-op，但**不得劣于现状**：本地 traceId 生成/MDC 沿用现有路径（见 §9.5；跨进程传播头已由 §4 规范为标准协议，无兼容分支）。
- **落地态（Plan 2620）**：模块 pin opentelemetry-bom 1.58.0 供自建 SDK 后备路径（Quarkus platform 仅管 api 1.63.0）；门面只编译/调用 otel api（向后兼容），运行时由 quarkus-opentelemetry（starter optional）或 micrometer-tracing-bridge-otel（SB 4.1.1 BOM 管 1.7.1）初始化全局 OTel 后被惰性复用；采样经 `nop.trace.sampler`/`nop.trace.sampler.arg` 配置；`OtelTraceFacadeRegistrar` bean 在容器启动时两段式注册门面。Boot/Quarkus 应用级自动装配端到端验证需应用运行时测试台（仓内测试基建无 Boot/Quarkus app harness），归部署面验收（裁定见 Plan 2620）。

### 3.3 采样与性能

- 采样交给 OTel `Sampler`：SDK API 层默认 `ParentBased(alwaysOn())`（开发期），生产建议 `ParentBased(TraceIdRatioBased(ratio))` 可配；对应 `OTEL_TRACES_SAMPLER` 环境值分别为 `parentbased_always_on` / `parentbased_traceidratio`。
- 平台自建 span 走门面 `TraceFacade.startSpan(name, attributes)`，no-op 路径零分配。
- span 属性值避免大对象（SQL 只带文本与耗时，不带参数值；参数已有 `lastSlowParameters` 通道）。

## 4. 传播与上下文映射（WI3）

**传播与日志键**：线上传播协议对齐 W3C Trace Context 规范，仅使用标准 `traceparent`/`baggage` 头。MDC 键使用 trace 的 **`traceId`/`spanId`** 与请求关联键 **`requestId`**（默认日志模板的 `%X{traceId}`/`%X{spanId}`/`%X{requestId}` 与之配套），业务维度键 `nop-tenant`/`nop-user`/`nop-session` 保留现有 `nop-` 前缀。

- **入站**：有 `traceparent` 则解析为远端 SpanContext（traceId+spanId+flags 齐全），入口 span 挂为其子 span；无则采样决定新建 root（IdGenerator 生成全新 traceId）。不存在第三分支。`ContextHttpServerFilter` 的响应回写改为 `traceparent`（W3C Trace Context Level 2 draft 语义，正式响应头为 `traceresponse`，规范转正后再切换）。
- **出站**：HTTP 客户端 enhancer 仅注入 `traceparent`/`baggage`；RPC 出站通道经 `ClientContextRpcServiceInterceptor` 注入 `traceparent`。**baggage 治理**：出站 baggage 键采用白名单（仅平台键：tenant/user 等经显式允许的键），过滤第三方注入的任意键；设总长上限（对齐 W3C 建议的头部大小约束，默认 4KiB 内），多租户下 tenantId 不得经 baggage 外泄到白名单外域名。
- **IContext 映射**：`IContext.traceId` 保持为只读便捷视图（getter 从当前 OTel Context 取 traceId），写入口删除，改为创建 span 隐式更新——避免双源冲突。RPC `ContextBinder` 改为绑定 OTel context。
- **MDC**：适配模块注册 OTel Context 存储 → MDC 桥，键为 `traceId`/`spanId`（标准）+ `requestId`（请求关联）+ `nop-tenant`/`nop-user`/`nop-session`（业务），logback pattern 即可消费。注意官方事实：OTel Java SDK/Javaagent 均不自动填充 SLF4J MDC（agent 长期已知缺口），官方路径是 micrometer `context-propagation` + `Context.currentContextStorage()`；Spring 侧由 Observation 自动接通，Quarkus/裸 SDK 侧依赖本设计的自建桥——**Javaagent 部署形态下 MDC 可能不被填充**，WI7 验收按运行时×部署方式矩阵覆盖。
- **响应式路径**：统一经 OTel `ContextPropagationOperators`/micrometer `context-propagation` 注册，确保 reactive 链路不断链（非 ThreadLocal 单通道）。

### 4.1 单树复用、上下文交接与 requestId

- **宿主 span 优先**：`OtelTraceFacade.extractFromHeaders` 仅当当前 OTel SpanContext 有效时复用该宿主（如容器的 SERVER span），不另起平行的 `trace-context` span；并把非空 `requestId` 写到宿主 span 上（宿主在请求结束前结束，因此必须在借用时写入）。没有有效当前 span 时按 W3C `traceparent` 提取并只建立一个 Nop 入口 span；头缺失或非法时建立单一 root，不产生第二条 trace。响应 `traceparent` 取同一当前上下文。
- **捕获与恢复分离**：`TraceFacade.captureScope()` 返回线程无关的快照句柄（`OtelContextSnapshot`），其 `close`/`detach` 不结束、也不改变任何线程状态。`resumeScope(snapshot)` 在目标线程恢复完整 OTel Context（真实 parent 链），只拥有线程绑定，关闭时仅还原线程 current，不结束快照中的 span。`startSpan` 返回的 owned scope 才负责结束自己创建的 span。
- **IContext 跨线程交接**：`runOnContext` 在发起线程捕获当前上下文；入口（如 `ContextHttpServerFilter`）在建立请求 scope 后调用 `IContext.captureTraceContext()`，使从 worker 调用的 `executeWithContext` 也能使用请求线程快照而非 worker 的当前上下文。两者恢复完整 OTel Context，并同步保存/绑定/还原 `traceId`、`spanId`、`requestId` 三个 MDC 键；无值时清除，不把上一请求的值留在复用线程。`DelegateContext` 转发快照读写，自定义实现可沿用默认 no-op/null 而不破坏兼容性。
- **requestId 契约**：值只来自入站 `nop-id`（`ContextHttpServerFilter` 写入 `IContext`），缺失时为 null，禁止用入口序号、spanId、serverSeq 或新 UUID 兜底。`startSpan` 为所有 Nop span 自动附加当前 requestId；SQL `nop.jdbc.run` 与 GraphQL/HTTP 结构化日志也携带同一字段。recorder 的 `nop-id` 仅作请求输入，不回写响应；CORS 暴露头只为 `traceparent,nop-server-seq`，`nop-id` 允许作为入站请求头但不出现在响应暴露列表。

## 5. 埋点清单（WI4–6）

| 环节 | 方式 | span/属性 |
|---|---|---|
| HTTP 入口/出口 | Quarkus 扩展/Javaagent 自动；平台只校验属性补齐 | http.method/status，tenantId |
| RPC 服务 | `StatRpcServiceInterceptor` 旁新增（或合并）span 创建 | rpc.method，moduleId |
| GraphQL | resolver 级 span（复用 `GraphQLWebService` 请求边界 + operation 名） | graphql.operation，errorCode |
| biz 方法 | **已落地（Plan 2634）**：action 装饰器机制——`BizObjectBuildHelper.decorateAction` 在 build 期为 biz action 挂 `TraceBizActionDecorator`（nop-observability，span 经门面），由 `TraceBizActionDecoratorCollector`（nop-biz `io.nop.biz.decorator`，实现 `IActionDecoratorCollector` 携带 bizObjName 的 default 重载）产出并经 biz-defaults by-type collect 装配；覆盖全部调用收口（GraphQL fetcher、本地 `BizObjectImpl.method_invoke`、proxy），`buildFetcher` 同步装饰后 `serviceAction`（否则本地路径绕过装饰器——落地时由运行时测试抓出的接线缺口）。RPC-over-GraphQL 入站另有 `TraceRpcServiceOnGraphQLInterceptor` 边界 span，与本装饰器为父子嵌套、属性可区分，非重复建 span。`GraphQLEngine.makeRpcProxy` 路径拦截器链为空（既有已声明缺口）。开关 `nop.trace.biz-span.enabled`（缺省 true）。BizLoaderModel query loader（字段级 fetcher）不在 span 覆盖面（显式裁定，非 biz action）。采集实现落 nop-biz 的依赖方向裁定：collector 接口在 nop-biz，nop-observability 反向实现会构成 Maven 环；属性命名 SSOT 仍为 nop-observability `TraceAttributes` | bizMethod（`{bizObj}__{action}`），moduleId，tenantId |
| SQL | **已落地（Plan 2623）**：`JdbcTemplateImpl.runWithConnection` 单一收口点建 span（开关 `nop.trace.sql-span.enabled`）；OTel JDBC instrumentation（javaagent 面）移交 WI15 部署期裁定 | sql 文本摘要（2KiB 截断）、querySpace、range、name；usedTime 由既有 `nop.jdbc.run` 日志承载、rows 由 DaoMetrics readCount 承载（span 不重复带） |
| XDSL 资源加载 | **已落地（Plan 2624）**：`ResourceComponentManager` 两个叶加载方法 debug 耗时日志（`nop.core.component.load`）+ 超过阈值（`nop.core.component.load-slow-threshold`，缺省 200ms）warn（`nop.core.component.load-slow`）；`loadComponentModelByUrl` 委托叶方法不重复计时；首版不建 span（加载发生在编译/启动期，常不在请求 trace 树内） | resource path、usedTime、threshold |
| XPL 编译 | 编译器入口整体 span（debug 场景），标签 compiledTagExpr 沿用现日志 | template path |

与 `nop-devtools-recorder` 的关系：recorder 的边界采集改为从门面取数（同一 span 流），SpanCorrelator 继续承担开发期会话式深录制与前端双泳道展示；两者不重复创建 span。

## 6. 日志关联（WI7–9）

- nop-log 默认模板 **已落地（Plan 2625）**：nop-log-logback 的 logback.xml + nop-log-log4j2 的 log4j2.xml（console + root INFO），pattern 显式含 `%X{traceId}`/`%X{spanId}`（micrometer-tracing 标准 MDC 键）与 `%X{nop-tenant}`/`%X{nop-user}`；生效机制为日志框架原生 classpath 探测（logback：logback-test.xml > logback.xml；log4j2：log4j2.xml）——应用自带配置时优先，不覆盖。Quarkus starter 不含两绑定 jar（exclusions 维持）。
- 结构化日志事件补键：`nop.jdbc.run`、`nop.graphql.end-graphql-request`、RPC 拦截器日志统一追加 `traceId=,spanId=`（值从门面取，非 MDC 二次读取）。
- moduleId 入 MDC **已落地（Plan 2627）**：常量 `ApiConstants.MDC_MODULE`（键 `nop-module`），biz 侧单点收口——`BizObjectBuilder` 动作构建时派生模块标识（biz 模型 VFS 路径 → bean 包名 → null 显式契约）写入 BizObjectImpl，动作入口 `MDC.put`/finally `remove`；覆盖 ROOT 入站 actions-map 路径（query-fetcher 动作与 biz 本地调用不覆盖，如实声明）。ORM 侧裁定 deferred（orm 为应用级聚合、entity 无模块 1:1 映射）。

## 7. 错误编号增强（WI10–12）

- **构建期校验（WI10，已落地 Plan 2617）**：CI 门禁（compliance.yml `duplicate-error-codes` job）扫描全部 `*Errors.java` 的四种 define 形态（literal / static-import / status-overload / 前缀常量折叠）与 `app.errors.yaml` 映射，检测跨平台重复码 ID 与不可解析 code 实参；存量 13 处 copy-paste 重复码已随门禁落地一并修复（第二常量获得语义正确的独立码 ID）。§7 原列的「码与 i18n key 一致、`nop.err.<module>` 前缀与所属模块不符」两项检测不做：与 `docs-for-ai/02-core-guides/error-handling.md`「ID 命名空间跨模块为有意为之」的既有裁定冲突，无正确规则可依（裁定记录见 Plan 2617 Deferred But Adjudicated）。
- **聚合去重（WI11）已落地（Plan 2628）**：`io.nop.api.core.errorstats`——`IErrorStatsRegistry`（record/snapshot/reset）+ `ErrorStatsRegistryProvider`（两段式注册，缺省即内存实现，无需注册即可计数）+ `InMemoryErrorStatsRegistry`（JDK-only；per-code count/firstSeq/lastSeq/firstAt/lastAt/lastParams + windowStart；entries 上限 `nop.error-stats.max-codes` 缺省 4096，超限 best-effort 单次扫描淘汰最旧 lastAt——诊断损失已声明；`record` synchronized 保证并发计数精确）。挂钩：`NopException.logIfNotTraced` 在 `alreadyTraced` 去重通过后 record——首打计数一次，重复打印经 alreadyTraced 先于计数跳过（「计数在门面处统一累加」语义）；非 NopException 不计数（显式契约）；注册表异常静默（不得阻断打印）。可选同码限流（`nop.error-stats.rate-limit.*`，缺省关闭）：启用后 windowStart 滚动窗口内超 min-count 抑制打印不抑制统计。traceId 索引完全归 WI12（避免双写）。
- **traceId 索引（WI12）已落地（Plan 2629）**：`io.nop.api.core.errorstats.TraceIdIndex`（定长数组环形缓冲，容量 `nop.trace-index.size` 缺省 10⁴）+ `TraceIdIndexProvider`（两段式注册，缺省即内存实现）。挂钩与 WI11 同点：`NopException.logIfNotTraced` 在 errorstats record 后并列写 (errorCode, traceId, spanId, 时间)。**语义限制：索引 traceId = 打印时上下文 traceId，非异常创建时**（无 trace 上下文记录为 traceId=null——WI13 查询面不将 null 作为可匹配 traceId）；「最新」排序以索引本地写序号为准（timestamp 可回退不作排序依据）；findByErrorCode(null) 返回空列表。

## 8. 分析工具（WI13–14）

`DevTraceBizModel`（沿用 DevStat 的 admin `@Auth` 范式，纯诊断只读，`nop.debug` 门控注册）**已交付 `errorStats`/`findTraces`/`spanSummaries`/`getTrace` 四查询**；分析控制台页面未交付（见下）。

- `errorStats()` → WI11 聚合快照
- `findTraces(errorCode, limit)` → WI12 环形索引反查（最新优先）
- `spanSummaries(limit)` → WI4/WI5 span 摘要缓冲（SimpleSpanProcessor onEnd 抽取，自建 SDK 路径）
- **`getTrace(traceId, limit)` 已交付（R1.3，Plan 2712）**：按 traceId 从 span 摘要缓冲取回该 trace 的全部 span 条目（traceId/spanId/parentSpanId 父子关系、durationMs、error、bizObject/bizMethod/moduleId 业务属性，按 startAt 升序）；返回 `{found, spans[], unavailableReason}` 结构化 Map。未命中时 `found=false` 且 `unavailableReason` 明确不可用原因（采样未入缓冲或环形容量覆盖）；traceId 为空显式拒绝。语义边界：global OTel 复用路径（Quarkus 部署形态）下摘要缓冲不可附加（OTel 1.55+ 全局实例不可重建），该形态 `getTrace` 恒返回不可用原因——长期分析仍归 WI15 OTLP/外部后端；`slowSpans` 独立排序继续由 spanSummaries 客户端等价承载
- **bean 注册（Plan 2712 Fix）**：`DevTraceBizModel` 此前无任何 bean 注册（`ioc:collect-beans by-annotation="BizModel"` 只收集已注册 bean），查询面自 WI13 交付起不可经容器访问；现已按 DevDoc/DevTool 开发期诊断面范式注册（`nop.debug` 门控，动作仍 admin `@Auth`）

数据源与缓冲边界：`SpanSummaryBuffer` 以 `SimpleSpanProcessor` 挂到自建 SDK `TracerProvider`——span 结束时（onEnd 同步，无批处理导出延迟）抽取摘要条目（traceId/spanId/parentSpanId/名称/耗时/error/errorCode/bizObject/bizMethod/moduleId）进有界环形缓冲（容量 `nop.span-summary.size` 缺省 4096，满时覆盖最旧）；**全量 span 仍交给 OTel `BatchProcessor`/OTLP 导出，自建缓冲不复制完整 span 对象**（内存双重占用上界 = 摘要条目 × 容量，与 §9.4 风险同层管控）。采样语义：未采样的 span 不进 onEnd，`getTrace` 未命中可能因采样或环形覆盖；exporter 失败不影响业务（F-02 契约），摘要缓冲同理。由此本地摘要缓冲与 WI15 导出读的是同一 span 流，互不旁路。无适配模块（no-op）时缓冲不存在，查询面如实返回空。WI15 开启 OTLP 后，长期分析由外部后端承担，平台查询面只保证"最近窗口"。

分析控制台页面（链路瀑布图、错误排行表、慢环节表）**未交付**：最小“错误→trace→录制”体验由 `fullstack-trace-recorder-completion-roadmap.md` R5.1 接续，完整独立分析控制台不在其承诺内；页面数据面只按上述三查询读取。

## 9. 风险与开放问题

1. **双运行时行为差异**：quarkus-opentelemetry 与 micrometer-tracing 的自动埋点覆盖面不同（如 JDBC 自动化在两者间配置方式不同）。对策：WI4 以"平台侧补齐缺口"收敛差异，验收按运行时矩阵分别跑通。
2. **版本对齐**：Quarkus platform 4.0.0.Beta1 与所选 OTel API 版本的兼容矩阵需在 WI2 落地时锁定（pom dependencyManagement 统一管理 opentelemetry-bom）。
3. **GlobalOpenTelemetry 冲突**：SDK 方式为首选（§3.2 裁决）；若应用另引入 Javaagent 会与 SDK 双重初始化——文档明示互斥（agent 或 SDK 二选一），适配模块检测已注册全局实例则复用、不重复初始化。
4. **内存占用**：环形缓冲只存摘要不存全量 span（§8）；no-op 路径零分配作为 CI 可测目标。
5. **降级路径不得劣于现状**：现状为"UUID traceId 生成 + MDC 可落盘"。无适配模块（no-op）时，门面内部保留本地 traceId 生成路径作为后备（仅供本进程日志关联，不再跨进程传播）：`IContext.traceId` 视图的取值顺序 = OTel Context 有效值 → 无 OTel 时直接读门面本地生成器的当前值（只读视图，无需写方法，与 §9.6 的"写入口删除"不冲突）。验收拆分（Plan 2616 裁定）：WI1 验收含生成器与读取顺序的单测证明；运行时 parity（MDC 可落盘、入口路径接线）归 WI3 验收。
6. **traceId 双源**：IContext.traceId 改为视图后，存量 `setTraceId` 调用方需迁移（grep 实证清单：BatchTask、ContextProvider、DelegateContext、ContextHttpServerFilter、ContextBinder）——作为 WI3 迁移 checklist；写方法直接删除，调用点编译期即暴露。`BaseContext.traceId` 普通字段废弃后，其序列化/toString 行为变化需随版本说明。

### 10.1 与触达账本的数据来源区分（observability-analysis-fusion WI3 落地）

本设计的采样 span 体系（门面 → OTel 采样器）与 devtools 触达账本（`nop-devtools-recorder` 的 `TouchLedgerActionDecoratorCollector` + `IResourceModelLoadListener`，见 `fullstack-recording-replay-design.md` §8.5）是两条独立采集通道：账本不经采样链、非 span——「从未触达」类结论只出自账本（`dataSource=full`），采样 trace 不得用于该类结论（未见 ≠ 没发生）。WI2 的 biz action 装饰器层是两者的共享挂接面（span 与账本各自独立产出）。

## 10. 里程碑映射

| Roadmap WI | 设计章节 |
|---|---|
| WI1–2 | §3.2, §3.3 |
| WI3 | §4 |
| WI4–6 | §5 |
| WI7–9 | §6 |
| WI10–12 | §7 |
| WI13–14 | §8 |
| WI15 | §3.1（exporter 生态）、§8 数据源说明 |
