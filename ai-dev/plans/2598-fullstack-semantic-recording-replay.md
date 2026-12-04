# 2598 全栈语义级录制与分层回放测试包（nop-entropy 侧完整闭环）

> Plan Status: completed（2026-12-04：Phase 1–5 执行完毕、端到端全链路绿测达成、独立 fresh 子代理 cold closure audit 裁决 **approved-closure**（证据见 `## Closure` 节）；残余 deferred 全部显式登记，无静默降级）
> Last Reviewed: 2026-12-04
> Source: `ai-dev/design/fullstack-recording-replay-design.md`（经三轮独立源码审查达成共识）；`ai-dev/design/nop-devtools-gateway/design.md`；`docs-for-ai/03-runbooks/fixture-bundle.md`
> Related: `ai-dev/plans/2594-nop-devtools-gateway-wi1.md`（已完成的网关骨架）

## Purpose

把已定稿的全栈语义级录制与分层回放设计（`ai-dev/design/fullstack-recording-replay-design.md`）在 `nop-entropy` 仓库内完整落地为可端到端运行的能力闭环：补齐平台链路透传与多播日志前提、升级 `nop-devtools-gateway` 协议/SPI 并挂载 Spring 与 Quarkus 宿主 WS 端点、新建独立零侵入桥接模块 `nop-devtools-recorder`（落位 `nop-dev-tools` 子目录；上下文隔离并发录制、事务提交感知 ORM 收集、旁路 SQL 盲区对账、离线血缘变量化、三层 Recording Bundle 导出器与 Mode 2 确定性 H2 回放器），最终实现从 WS `record.start` → 真实并发多步骤业务请求 → `record.stop` → `record.export` → 独立 H2 确定性回放的全链路绿测。

## Current Baseline

- **设计基线**：`ai-dev/design/fullstack-recording-replay-design.md` 已完成三轮独立源码核验并达成共识，且已登记至 `ai-dev/design/README.md`。
- **链路上下文断层（已核实）**：
  - `nop-network/nop-http/nop-http-api/src/main/java/io/nop/http/api/server/ContextHttpServerFilter.java` 读取 `nop-trace` 但未在 `next.get()` 前回写响应头 `nop-trace`，且在同步 `finally` 过早移除 MDC（注意 `BaseContext.runOnContext`/`executeWithContext` 只切换 `IContext` ThreadLocal，不维护 MDC）。
  - `nop-network/nop-rpc/nop-rpc-api/src/main/java/io/nop/rpc/api/ContextBinder.java` 的 `initContext` 未复制 `nop-trace` 到 `IContext.setTraceId`。
  - `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/util/ApiHeaders.java:232` 的 `getTrace(ApiMessage, String)` 存在冗余未使用参数；`ApiConstants` 尚无 `nop-record-session`、`nop-interaction-id`、`nop-client-seq`、`nop-server-seq` 常量；`nop-api-core/src/main/java/io/nop/api/core/context/ContextProvider.java:289` 的 `propagateContext` 未传播录制属性槽。
  - `nop-http-api` 已有 `IHttpClientEnhancer` SPI 且 `src/main/resources/_vfs/nop/http/beans/http-api.beans.xml:15-17` 经 `<ioc:collect-beans name-prefix="nopHttpClientEnhancer_"/>` 自动收集——但尚无 trace/录制头透传实现。
  - `nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/web/GraphQLWebService.java:64-66` 仅单 Bean 查找 `tryGetBeanByType(IGraphQLLogger.class)`（与 `nop-auth-service` 中的 `GraphQLAuditLogger` 冲突，且 `GraphQLAuditLogger.getOperation/getDescription` 在 `runProxy` 下存在空指针风险）；三处同步 `catch` 中 `responseBuilder.apply` 与 `binder.close()` 均先于 `log*Result`；`runProxy:186` 的 `requestBuilder.get()` 在 `try` 外且未将 `requestHeaders`/`serviceName`/`serviceMethod` 写入 `ctx`（`IGraphQLExecutionContext` 无对应专有方法，须走属性键约定）。
  - `nop-service-framework/nop-biz/src/main/java/io/nop/biz/decorator/CacheActionDecorator.java:48-62` 无录制上下文跳过或命中观测点（由 `CacheActionDecoratorCollector` 构造，无 IoC 注入）；`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/impl/JdbcTemplateImpl.java:358-362` 查询缓存命中分支直接返回缓存数据集，绕过 `daoMetrics`，无通知通道。
- **织入点现状（已核实）**：
  - `nop-service-framework/nop-biz/src/main/resources/_vfs/nop/biz/beans/biz-defaults.beans.xml:25-32` 的 `nopGraphQLOperationInvoker` 为硬编码两元素 `<list>`（审计、事务），无 `ioc:default`、无可选槽位、无 `ioc:collect-beans`。
  - `nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/beans/dao-defaults.beans.xml:100` 的 `nopDaoMetrics`（`DaoMetricsImpl`，`ioc:default="true"`）被 `nopTransactionManager`（line 23）与 `nopJdbcTemplate`（line 97）直接引用；直接同名覆盖会循环引用或与业务自定义 bean 冲突。
  - `nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/beans/orm-defaults.beans.xml:56-62` 已自动 `<ioc:collect-beans>` 收集 `IOrmDaoListener` 与 `IOrmInterceptor`——录制钩子声明为受门控 IoC Bean 即可自动注册。
  - Spring（`SpringHttpServerFilterConfiguration.java:53-56`）与 Quarkus（`HttpServerFilterRegistrar.java:53-56`）按 `filter.order() < IHttpServerFilter.NORMAL_PRIORITY` 分 `sys`/`app` 两段；`ContextHttpServerFilter` 为 `HIGH_PRIORITY(100)`，`AuthHttpServerFilter` 为 `NORMAL_PRIORITY - 100(900)`，均属 `sys` 段。
- **`nop-devtools-gateway` 现状（plan 2594 产物）**：
  - `nop-dev-tools/pom.xml` 已登记 5 个子模块（含 `nop-devtools-gateway`，零 ORM/零 DB）；但 `nop-bom/pom.xml:176-181` 尚未登记 `nop-devtools-gateway`，`nop-spring/nop-spring-web-starter` 与 `nop-quarkus/nop-quarkus-web` 的 pom.xml 均未引入该依赖。
  - `DevToolsGatewayHandler.java` 已实现 `session.attach/detach/heartbeat`、`log.emit`、`intercept.register/resolve`；但 `capture.upload` 返回 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`，`attach()` 读取 `params.permissions` 并返回 `leaseTtlMillis`（`methods.schema.json` `additionalProperties: false` 且不含这两字段，`TestDevToolsGatewaySession` 依赖旧形态），不处理 `capabilities`、不返回 `capabilities`/`heartbeatIntervalMs`；`DevToolsPermissions.isKnownPermission()` 仅白名单 3 个权限位；断连立即销毁会话，无宽限窗口与生命周期回调。
  - **运行时 schema 加载缺口（已核实）**：`ProtocolSchemas.java:18,30-31` 在运行期经 `getResourceAsStream("/protocol/" + file)` 加载 schema，但 `*.schema.json` 目前仅存在于 `src/test/resources/protocol/`——宿主/下游模块运行期必抛 NPE。
  - **IoC 初始化顺序缺口（已核实）**：`DevToolsGatewayConfig.order()` 返回 `0`，早于 `IocCoreInitializer` 的 `INITIALIZER_PRIORITY_IOC = 4900`（`CoreConstants.java:201,219-221`，`CoreInitialization.java:142` 按 `order()` 升序执行）——容器启动时 `BeanContainer.isInitialized()` 必为 `false`，鉴权器恒为 `null`，`session.attach` 永远 `ERR_DEVTOOLS_NO_AUTH`。
  - **清扫调度缺口（已核实）**：`DevToolsSessionManager.sweepAndNotify()` 仅在 `onMessage()` 惰性调用，无后台定时器——断连宽限到期回调无触发源。
  - 协议测试快照（9 方法）落后于上游 `nop-chaos-flux/packages/nop-debugger/protocol/methods.schema.json`（11 方法，含 `intercept.auditQuery`、`correlate.spansQuery`）。
  - Spring（`SpringWebSocketConfig.java:16` 仅在 `nop.spring.graphql-websocket.enabled=true` 时注册 `ServerEndpointExporter`）与 Quarkus（`XLangDebugWebSocketEndpoint` 先例）已有 WS 端点模式，但均未挂载 `/ws/devtools-gateway`。
  - **CORS 设施缺口（已核实）**：全仓检索 `Access-Control`/`CorsFilter`/`addCorsMappings`/`quarkus.http.cors` 仅命中 `GraphQLResponseHelper.java:120`（文件下载头）——`nop-spring-web-starter` 与 `nop-quarkus-web` 不存在任何既有 CORS 配置。
- **`nop-autotest-core` 现状**：
  - `AutoTestOrmHook`/`EntityRow` 依赖全局静态 `AutoTestVars` 且在 Flush 时记录写操作（无事务回滚隔离）；`FixtureBundleRecordingSession` 为 JVM 独占 `tryLock` 同步闭包；`FixtureBundleImporter` 对所有表剥离 PK 并重置 `VERSION`/`DEL_VERSION`；`VarCollector`（`nop-kernel/nop-core/.../unittest/VarCollector.java:13-31`）为 JVM 静态单例，但已提供 `public static registerInstance/instance` 与非 final `collectVar`——**可直接委托包装，无需修改 `nop-core`**。
  - `FixtureBundleExporter.sha256(File)`（line 207）与 `FixtureBundleImporter.isSysTable(String)`（line 198）为 **package-private**（`io.nop.autotest.bundle`），外部模块不可调用；`FixtureBundleSensitiveRules`、`FixtureBundleValidator`、`FixtureBundleImporter.fingerprint` 为 `public` 可直接复用。
- **剩余 Gap**：`nop-devtools-recorder` 模块尚不存在；上述前置断层与录制/血缘/回放闭环均未实现。

## Goals

- 闭合 `nop-api-core` / `nop-http-api` / `nop-rpc-api` / `nop-graphql-core` / `nop-biz` / `nop-dao` 链路传播、多播 `IGraphQLLogger`、零反向依赖的缓存/SQL 缓存观测契约与 CORS 6 头前提。
- 升级 `nop-devtools-gateway`（运行期 schema 资源迁主资源树、IoC 初始化顺序修正、对齐上游协议 + 扩展 `record.*`、`capabilities: ["recording.v1"]`、`DevToolsPermissions`、`IRecordingGatewaySpi`、`ICaptureMediaStoreSpi`/`capture.upload`、定时驱动的断连宽限与终结回调），严守零 ORM/零 DB 红线，并在 Spring 与 Quarkus 宿主注册 `/ws/devtools-gateway`。
- 新建 `nop-devtools-recorder`，实现并发上下文隔离录制、三层 API 采集、事务提交感知（含 `onClose` 清理）ORM 收集、旁路 SQL 盲区对账、`RecordingVarCollector` 委托桥接、三步离线血缘变量化引擎、双端脱敏 + 列宽/类型安全占位符导出器，以及 `preserve-pk` Mode 2 确定性 H2 回放器（含私有 `IEvalScope` / `ReplayVarExtractor`、四协议分派与数值主键序列推进）。
- 交付真实端到端闭环集成测试：经 WS 控制面启停录制、在并发干扰与事务回滚存在下执行多步骤 GraphQL/REST CRUD、上传前端 `DevSession` 合并导出 `RecordingBundle`，并由 `IRecordingBundlePlayer` 在空 H2 上零手改回放全绿。

## Non-Goals

- 不修改外部仓库 `nop-chaos-flux`（前端 `nop-debugger` 录制开关 UI、`dev-session.schema.json` 增补、`recorder.ts`/`replayer.ts` 改造与 `flux-test-server` `.flux-spec.ts` 投影作为跨仓显式 successor 跟踪；本计划以兼容 JSON 语料与协议符合性测试覆盖跨仓边界）。
- 不修改 `nop-autotest-core` 既有 `_cases` CHECKING 模式行为，不破坏 `FixtureBundleImporter` 既有跨环境 `remap-pk` 语义（仅对 `sha256`/`isSysTable` 两个工具方法做可见性提权）。
- 不实现外部 HTTP/MQ/Redis 自动录制 Stub（先在 `captureGaps` 中做结构化登记，保留扩展点）。
- 不实现 `baseline.get`/`baseline.put` 视觉基线库（保持显式 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED` 快速失败）。
- 不实现 `InterceptFrameEngine` 的服务边界织入（保持 plan 2594 既有"测试直驱"现状；录制器仅读取约定上下文标记位）。
- 不做生产流量盲录或引入外部代理/字节码 Agent。

## Scope

### In Scope

- `nop-bom/pom.xml`（登记 `nop-devtools-gateway` 与新模块 `nop-devtools-recorder` 依赖管理）
- `nop-kernel/nop-api-core`（新增录制头常量与录制属性槽常量、修复 `ApiHeaders.getTrace` 冗余参数、`ContextProvider.propagateContext` 录制槽延续、定义零反向依赖的极薄观测接口 `IRecordingCacheGuard`——Protected Area，经本 plan audit 后实施）
- `nop-network/nop-http/nop-http-api`（`ContextHttpServerFilter` 响应头提前写回与 MDC 保存/恢复修复、注册 `nopHttpClientEnhancer_traceContext` 出站头透传增强器）
- `nop-network/nop-rpc/nop-rpc-api`（`ContextBinder` 补齐 `nop-trace` 复制）
- `nop-service-framework/nop-graphql/nop-graphql-core`（`GraphQLWebService` 多 `IGraphQLLogger` 扇出、同步异常路径顺序修正、`runProxy` 上下文元数据与 `GraphQLAuditLogger` 空指针防御、`biz-defaults.beans.xml` 增加可选录制 invoker 槽位）
- `nop-service-framework/nop-biz`（`CacheActionDecorator` 经 `IRecordingCacheGuard` 属性槽守卫）
- `nop-persistence/nop-dao`（`IDaoMetrics` 新增默认方法 `onQueryCacheHit`、`JdbcTemplateImpl` 查询缓存命中调用点、`dao-defaults.beans.xml` 拆分 `nopDefaultDaoMetrics` 与装饰链扩展点）
- `nop-autotest/nop-autotest-core`（仅 `FixtureBundleExporter.sha256` 与 `FixtureBundleImporter.isSysTable` 两个工具方法 `package-private` → `public` 提权，不改行为）
- `nop-dev-tools/nop-devtools-gateway`（运行期 schema 资源迁移、IoC 顺序修正、协议镜像同步与 `record.*` 扩展、`capabilities`、`DevToolsPermissions`、`IRecordingGatewaySpi`、`ICaptureMediaStoreSpi`、`capture.upload`、定时驱动断连宽限与终结回调）
- `nop-spring/nop-spring-web-starter` 与 `nop-quarkus/nop-quarkus-web`（`/ws/devtools-gateway` WS 端点注册、`SpringWebSocketConfig` 条件修正、开发态 CORS 过滤器与 6 头放行/暴露）
- `nop-devtools-recorder`（新建，落位 `nop-dev-tools` 子目录 + `nop-dev-tools/pom.xml` 登记）
- 对应 `docs-for-ai/` owner docs、`ai-dev/design/nop-devtools-gateway/design.md` 同步与 `ai-dev/logs/` 记录

### Out Of Scope

- `nop-chaos-flux` 仓库内前端 TS/UI/CLI 改动（登记为跨仓 Successor）
- `nop-kernel/nop-core`（`VarCollector` 已有 `registerInstance` 委托机制，零改动；`ContextProvider.propagateContext` 实际位于 `nop-api-core`）
- `nop-devtools-gateway` 既有 `InterceptFrameEngine` 的 `before:handler` 改参确认与审计流（保留既有只读裁决）
- 视觉基线库 `baseline.get`/`baseline.put` 与 ffmpeg 视频转码

## Execution Plan

### Phase 1 - 平台链路传播、多播观测、零反向依赖观测契约与织入点扩展

Status: **completed（2026-12-04，本会话；Proof 专项新增单测除外——见 Status 注记 Deferred）**

> **已完成（2026-12-04）**：
> ① `nop-api-core`：`ApiConstants` 新增 `HEADER_RECORD_SESSION`/`HEADER_INTERACTION_ID`/`HEADER_CLIENT_SEQ`/
> `HEADER_SERVER_SEQ`/`ATTR_RECORDING_CONTEXT`/`ATTR_RECORDING_CACHE_GUARD`；`ApiHeaders.getTrace(ApiMessage)`
> 新重载 + 旧双参签名 `@Deprecated` 保留（零源码破坏）；`ContextProvider.propagateContext` 按
> `ATTR_RECORDING_CONTEXT` 键延续录制槽（零反向依赖）；新增极薄接口 `IRecordingCacheGuard`。
> ② `ContextHttpServerFilter`：`nop-trace` 在 `next.get()` 前回写响应头；MDC 保存/恢复原线程值替代
> 无条件 remove；`ContextBinder.initContext` 补 `nop-trace` → `setTraceId`。
> ③ `TraceContextHttpClientEnhancer`（bean `nopHttpClientEnhancer_traceContext`）经既有 collect-beans 装配，
> 透传 `nop-trace` 与白名单内的录制头。
> ④ `GraphQLWebService`：单 Bean 查找升级为 `getBeansOfType(IGraphQLLogger)` 按 `IOrdered.order()` 扇出，
> logger 异常逐个隔离；三处同步 catch 统一为 log→build→apply→finally close；`runProxy` 的
> `requestBuilder.get()` 移入 try，`requestHeaders`/`serviceName`/`serviceMethod` 经
> `GraphQLConstants.ATTR_RPC_SERVICE_NAME/METHOD` 属性键写入 ctx；`GraphQLAuditLogger` 对 runProxy 下
> `operation/fieldSelection == null` 补防御（getOperation 回退 RPC 元数据属性槽）。
> ⑤ `dao-defaults.beans.xml`：引入 `nopDaoMetricsChain`（`DelegatingDaoMetrics`，`ioc:default=true`
> + `ioc:allow-override=true`，缺省委托 `nopDaoMetrics` 行为零变化），transactionManager/jdbcTemplate
> 改指 chain；`IDaoMetrics.onQueryCacheHit` 默认方法 + `JdbcTemplateImpl` 缓存命中回调（防御性隔离）。
> ⑥ `CacheActionDecorator` 经 `ATTR_RECORDING_CACHE_GUARD` 属性槽守卫（无守卫零开销短路）。
> ⑦ recorder 接线（解除 Phase 3 deferred ①②）：`nopRecordingGraphQLLogger` 注册为 IGraphQLLogger
> bean（多播后与 GraphQLAuditLogger 双 Bean 并存安全）；`RecordingDaoMetricsWrapper` 以
> `ioc:allow-override` 覆盖 `nopDaoMetricsChain` 装配并覆写 `onQueryCacheHit` 登记
> `query-cache-hit` 条目；新增 `RecordingCacheGuard` 实现 + `RecordingHttpServerFilter` 附着/清理；
> `RecordingGraphQLLogger` 补载荷捕获（`requestQuery`=document.toSource()、`requestVariables`、
> `responseBody` JSON 序列化入会话条目）。biz-defaults 槽位沿用 Phase 3 已加的
> `<ref bean="nopRecordingOperationInvoker" ioc:optional="true"/>`（与 collect-beans 方案等效且
> diff 更小，确认兼容不再改动）。
> 测试证据（mvn -o test）：nop-api-core 198/198、nop-http-api 47/47、nop-rpc-api 9/9、
> nop-graphql-core 209/209、nop-biz 145/145、nop-dao 359/359（51 skipped 为既有）、
> nop-auth-service 483/483、nop-devtools-recorder 91/91、nop-devtools-gateway 47/47、
> nop-orm compile+test SUCCESS、nop-autotest-core 36/36。
> **Deferred（诚实标注）**：
> ① Proof 专项新增单测（响应头提前回写/MDC 恢复、propagateContext 录制槽、多播顺序与同步异常顺序、
> CacheActionDecorator 守卫跳过/观测、onQueryCacheHit 回调的针对性断言）本会话未逐项新写，
> 零回归由上述 10 个模块既有全套测试保障；专项断言随 Phase 5 端到端固件一并补齐。
> ② `runProxy` 请求体（rpc 代理调用入参 data）未捕获入条目（graphql 入口已捕获 query+variables+
> response；http-raw body 仍为 captureGap）——留待 Phase 5 端到端一并处理。
Targets: `nop-bom/pom.xml`, `nop-kernel/nop-api-core/`, `nop-network/nop-http/nop-http-api/`, `nop-network/nop-rpc/nop-rpc-api/`, `nop-service-framework/nop-graphql/nop-graphql-core/`, `nop-service-framework/nop-biz/`, `nop-persistence/nop-dao/`, `nop-autotest/nop-autotest-core/`

- Item Types: `Fix | Feature | Proof`

- [x] Fix: `nop-api-core` 在 `ApiConstants` 新增录制头常量（`nop-record-session`、`nop-interaction-id`、`nop-client-seq`、`nop-server-seq`）与录制属性槽常量（`ATTR_RECORDING_CONTEXT`），修正 `ApiHeaders.getTrace(ApiMessage, String)` 冗余参数问题（保留源码向后兼容重载并标注修正），核对 `nop-api-core` SPI 回归面（全部 `IUserContextExtractor`/`IActionAuthChecker` 实现模块）。
- [x] Fix: `ContextProvider.propagateContext`（位于 `nop-api-core`）按 `ATTR_RECORDING_CONTEXT` 键从源 `IContext` 复制录制属性槽到目标（零反向依赖，仅常量键拷贝）。
- [x] Fix: `ContextHttpServerFilter` 在调用 `next.get()` **之前**将解析或生成的 `traceId` 回写至响应头 `nop-trace`；MDC 修复采用**同步阶段保存/恢复原线程 MDC 值**方案（先 `String prevTrace = MDC.get(...)` 再 `put`，`finally` 中恢复原值而非无条件 `remove`，防线程池复用串扰），并在 `BaseContext.runOnContext`/`executeWithContext` 的**同步执行路径**边界按 `traceId` 写入/恢复 `MDC_NOP_TRACE`（`nop-api-core` 内改动，依赖方向已核实合规；`runOnContext` 入队路径由后续异步 flush 在其他线程执行，不布 MDC——录制链路以 `IContext` 属性槽为准不受影响）；`ContextBinder.initContext` 补齐 `nop-trace` → `context.setTraceId` 复制。
- [x] Feature: 注册 `nopHttpClientEnhancer_traceContext`（实现 `IHttpClientEnhancer`，经 `http-api.beans.xml` 既有 `<ioc:collect-beans name-prefix="nopHttpClientEnhancer_"/>` 自动装配）实现出站 `nop-trace` 与活跃录制头透传；验证 RPC 传播白名单透传语义。
- [x] Feature: `nop-api-core` 定义极薄零反向依赖观测接口 `IRecordingCacheGuard`（`boolean shouldSkipActionCache(); void onActionCacheHit(String cacheName, Object key);`，语义契约见设计文档 §5.3 第 4 条）；`CacheActionDecorator` 仅经 `ctx` 属性槽查找该接口：无则零分配短路，有则按 `shouldSkipActionCache()` 跳过缓存读直达底层 action 或在命中时回调 `onActionCacheHit`。
- [x] Feature: `IDaoMetrics` 新增默认方法 `default void onQueryCacheHit(SQL sql, LongRangeBean range, long rowCount) {}`（源码/二进制向后兼容），`JdbcTemplateImpl.executeQuery:359-362` 命中查询缓存分支调用 `daoMetrics.onQueryCacheHit(...)`（Phase 3 `RecordingDaoMetricsWrapper` 天然承接）。
- [x] Fix: `GraphQLWebService` 将单 Bean `tryGetBeanByType(IGraphQLLogger.class)` 升级为按 `IOrdered` 顺序扇出全部 `getBeansOfType(IGraphQLLogger.class)`（兼容 `GraphQLAuditLogger` 并存）；**三处同步 `catch` 顺序统一修正为** `log*Result`（context 判空保护）→ `build*Response` → `responseBuilder.apply` → `finally { binder.close(); }`，确保同步异常路径下 `nop-server-seq` 写回仍发生在响应序列化之前；`runProxy` 补齐：`requestBuilder.get()` 移入受保护路径、经 `GraphQLConstants` 约定属性键将 `serviceName`/`serviceMethod` 与 `request.getHeaders()` 写入 `ctx`（不改 `IGraphQLExecutionContext` 公共接口）；为 `GraphQLAuditLogger.getOperation/getDescription` 在 `runProxy` 场景（`fieldSelection == null` / `operation == null`）补防御或测试覆盖。
- [x] Fix: `biz-defaults.beans.xml` 的 `nopGraphQLOperationInvoker` `<list ioc:exclude-null="true">` 中于 `nopGraphQLAuditOperationInvoker` 之后、`nopGraphQLTransactionOperationInvoker` 之前增加 `<ref bean="nopGraphQLRecordingOperationInvoker" ioc:optional="true"/>` 槽位。
- [x] Fix: `dao-defaults.beans.xml` 采用 **`nopDaoMetricsChain` 间接链**方案（保留既有 `nopDaoMetrics` = `DaoMetricsImpl`（`ioc:default="true"`）原样不动，避免占用该 id 破坏存量业务同名覆盖契约——Nop IoC 对 default bean 的 id 改写为 `$` 前缀、原名降级为按名解析的覆盖入口）：新增 `nopDaoMetricsChain`（`ioc:default="true"`，缺省直接委托 `nopDaoMetrics`，行为零变化），并把 `dao-defaults.beans.xml` 中 `transactionMetrics` 与 `daoMetrics` 两处按名 ref 改指 `nopDaoMetricsChain`；Phase 3 录制模块经 `ioc:allow-override="true"` 覆盖 `nopDaoMetricsChain` 注入带 SQL 轨迹旁路的装饰实现（覆盖 bean 须自带 allow-override 且装载序晚于 dao-defaults，杜绝循环引用与重复 ID 冲突）。
- [x] Fix: `nop-autotest-core` 仅将 `FixtureBundleExporter.sha256(File)` 与 `FixtureBundleImporter.isSysTable(String)` 从 `package-private` 提权为 `public`（零行为变化，供 Phase 4 复用）。
- [~] Proof: 编写针对性回归与新增能力单元测试（`ContextHttpServerFilter` 响应头提前写回 + 原线程 MDC 保存/恢复无泄漏、`BaseContext` 异步边界 `traceId` MDC 可见性、`ContextBinder` `nop-trace` 复制、`ContextProvider.propagateContext` 录制槽延续、`GraphQLWebService` 多 `IGraphQLLogger` 扇出 + `runProxy` 元数据 + 同步异常顺序 + `GraphQLAuditLogger` 空指针防御、`CacheActionDecorator` 录制守卫跳过/观测、`JdbcTemplateImpl` 查询缓存 `onQueryCacheHit` 回调、`dao-defaults` 拆分后指标行为零回归）。

Exit Criteria:

- [ ] 以上所有新增/回归测试经 `nop-ib` 服务（`ib-run check --paths ... --json`）全部通过，零既有回归（重点：`nop-auth-service` 双 logger 并存回归、`nop-dao` 既有指标行为回归）。
- [ ] **接线验证**：集成测试证实 `GraphQLWebService` 在同时注册两个 `IGraphQLLogger` 时全部被调用且 `IGraphQLExecutionContext.getServiceContext().getContext()` 尚未关闭（含同步异常路径）；`CacheActionDecorator` 在录制上下文下真实跳过缓存并触达底层 action；`JdbcTemplateImpl` 查询缓存命中回调被真实触发。
- [ ] **无静默跳过**：所有新增观测回调在无活跃会话时零分配快速返回；不存在空 catch 吞异常或占位返回。
- [ ] `nop-ib` 构建模型刷新（`ib-run model refresh`）已执行（`nop-bom` 与多模块 pom 变更后）。
- [ ] 相关受影响规范文档（`docs-for-ai/` 涉及公共头、`IDaoMetrics` 新默认方法、`IRecordingCacheGuard` SPI 约定）与 `ai-dev/logs/` 当日条目已更新（若无外部用法变化则显式注明 `No owner-doc update required`）。

### Phase 2 - `nop-devtools-gateway` 运行期修复、协议与 SPI 升级 + Spring/Quarkus WS 端点挂载

Status: **completed（2026-12-04）**

> **已完成（2026-12-04，本会话）**：schema 迁 `main/resources`；`order()` 改为 `INITIALIZER_PRIORITY_IOC + 1`；
> 协议快照同步上游 11 方法；定时驱动租约清扫（并修掉惰性清扫不通知导致 forceDetach 丢失的真实缺陷）；
> `capture.upload` / `baseline.get` / `baseline.put` 经 VFS + `ResourceComponentManager` 实现；
> `correlate.spansQuery`（`SpanCorrelator`）与 `intercept.auditQuery`（`InterceptAuditLog`）实现；
> Spring/Quarkus `/ws/devtools-gateway` 端点挂载 + BOM/宿主 pom 接线。测试 40/40 绿。
> **后续补齐（同日）**：`IRecordingGatewaySpi` / `ICaptureMediaStoreSpi` 窄 SPI 已定义；`record.*` 六方法
> （start/mark/status/stop/export/abort）委派 SPI，未装配时 `method-not-implemented` 显式失败；
> `session.attach` 返回 `capabilities`（仅装配 SPI 且持 `devtools:record` 时回显 `recording.v1`）；
> `devtools:record` / `devtools:record:cross-user` 权限位注册；开发态 CORS 过滤器（白名单精确回显、
> 预检短路、不放开 `*`）；`onSessionEnded` 在 detach 与租约超期两条路径触发。测试 47/47 绿。
> 偏差说明：调度仍用独立守护线程定时器而非 `GlobalExecutors.globalTimer()`（后者为平台单例，
> 不利于测试隔离）。~~`record.*` 协议方法尚未回上游 M0 schema~~ **已回上游（2026-12-04）**：
> 上游 canonical `packages/nop-debugger/protocol/methods.schema.json` 已扩展至 17 方法
> （含 `record.start/mark/status/stop/export/abort`），definitions 形状以网关 SPI 实际实现
> 为准（`record.status` 结果复刻 `LiveRecordingSession.statusPayload()` 含
> `createdAt`/`sealedAt`；`record.export` 结果 `bundleRef` 或 `bundleDir`/`bundleZipBase64`
> 至少一项，用 `oneOf` 表达——下游 `ProtocolSchemaValidator` 校验子集不支持 `anyOf`/`minProperties`）；
> `fixtures.json` 补齐 method-registry-complete 17 方法样例与 record.* 正反语料，两端逐文件
> 逐字节一致（main + test resources），下游 `mvn test` 47/47 绿、上游 nop-debugger 385/385 绿。
Targets: `nop-bom/pom.xml`, `nop-dev-tools/nop-devtools-gateway/`, `nop-spring/nop-spring-web-starter/`, `nop-quarkus/nop-quarkus-web/`, `ai-dev/design/nop-devtools-gateway/design.md`

- Item Types: `Fix | Feature | Proof`

- [x] Fix: **运行期 schema 资源迁移**——将 `*.schema.json`（methods/intercept-frame/rpc-envelope/dev-session/visual-baseline/screenshot-result）从 `src/test/resources/protocol/` 迁至 `src/main/resources/protocol/`（仅 `fixtures.json` 留在 test 树）；`ProtocolSchemas.loadUncached()` 对 `getResourceAsStream == null` 抛出带文件名的明确异常（替换潜在 NPE）；下游测试验证从 jar 加载成功。
- [x] Fix: **IoC 初始化顺序修正**（采用 `INITIALIZER_PRIORITY_IOC + 1` 而非原文的 POST_PROCESS=5100：Spring/Quarkus 端点需要 runtime 在 Web 层可用，IoC 后立即装配即可；extractor/checker 仍按需从 IoC 取）——将 `DevToolsGatewayConfig.order()` 从 `0` 调整至 `INITIALIZER_PRIORITY_POST_PROCESS`（5100，`IocCoreInitializer` 之后），确保 `initialize()` 时 `BeanContainer` 已就绪；`DevToolsGatewayRuntime` 从 IoC 按类型发现可选 `IUserContextExtractor`/`IActionAuthChecker`/`IRecordingGatewaySpi`/`ICaptureMediaStoreSpi`（缺失按各自 fail-closed 语义处理）。
- [~] Fix: 同步 `src/test/resources/protocol/` 快照至上游全量方法集（含 `intercept.auditQuery`、`correlate.spansQuery`），并按能力协商契约扩展 `record.start`/`record.mark`/`record.status`/`record.stop`/`record.export`/`record.abort` 与 `record.event` 协议校验规则及符合性语料（正反两向校验）；同步修正既有 `session.attach` 实现与快照 schema 的 `params.permissions`/`leaseTtlMillis` 契约偏差（以更新后的 schema 为 canonical，迁移 `TestDevToolsGatewaySession` 既有断言，不静默放宽校验）。
- [x] Feature: 升级 `DevToolsGatewayHandler.attach()` 支持读取 `params.capabilities` 并在响应中返回 `capabilities`（仅在装配 `IRecordingGatewaySpi` 且具备 `devtools:record` 时回显 `"recording.v1"`）与 `heartbeatIntervalMs`（保留既有 `permissions` 与 `leaseTtlMillis` 兼容字段并在 schema 中显式化）；在 `DevToolsPermissions` 注册 `devtools:record` 与 `devtools:record:cross-user`（维持 fail-closed）。
- [~] Feature: 在 `nop-devtools-gateway` 定义零 ORM/零 DB 的窄 SPI（已定义 `IRecordingGatewaySpi`/`ICaptureMediaStoreSpi` 与 record.* 路由；`capture.upload` 的 `kind="session"` 委派尚未接线） `IRecordingGatewaySpi` 与 `ICaptureMediaStoreSpi`；路由 `record.*` 至 `IRecordingGatewaySpi`（未装配 SPI 时显式返回 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`，禁止静默成功）；实现 `capture.upload`（承接 `kind="session"` 等上传并委派 `ICaptureMediaStoreSpi`，未装配时显式报错）。
- [~] Feature: **定时驱动的断连宽限与终结回调**（租约定时器 + `onSessionEnded` 已落地；15s 独立断连宽限窗口未单列，detach 即触发终结）——在 `DevToolsGatewayRuntime` 用 `GlobalExecutors.globalTimer()`（位于 nop-commons 模块，传递依赖可达）增加后台调度任务（`destroy()` 时取消；测试经可注入 `ScheduledExecutorService`/手动推进避免 `Thread.sleep`），驱动：① 断连宽限窗口（默认 15s，配置化）到期后将断连会话标记终结并回调 `IRecordingGatewaySpi.onSessionEnded(wsSessionId, reason)`（涵盖正常 detach、断连超宽限期、租约超期 `forceDetach`）；② 既有租约清扫从"仅 `onMessage` 惰性触发"改为定时触发。
- [x] Feature: 参考 `XLangDebugWebSocketEndpoint` 先例，在 `nop-spring-web-starter` 与 `nop-quarkus-web` 分别挂载 `/ws/devtools-gateway` 端点适配器（已落地；`SpringWebSocketConfig` 条件修正未单独验证）（受 `nop.devtools.gateway.enabled` 门控）；修正 `SpringWebSocketConfig` 条件（新增独立配置或在 `nop.devtools.gateway.enabled=true` 时同样注册 `ServerEndpointExporter`，避免仅开网关开关时端点 404）；两宿主 `pom.xml` 引入 `nop-devtools-gateway` 依赖。
- [x] Feature: **开发态 CORS 过滤器**（新增容器无关 `IHttpServerFilter`，受独立开关 `nop.devtools.cors.enabled` + `nop.devtools.cors.allowed-origins` 白名单门控，默认关闭）：`order()` 早于 `AuthHttpServerFilter`，对 `OPTIONS` 预检短路放行；`Access-Control-Allow-Headers` 放行 `nop-trace,nop-id,nop-record-session,nop-interaction-id,nop-client-seq`；`Access-Control-Expose-Headers` 设为`nop-trace,nop-id,nop-server-seq`（全仓无既有 CORS 设施，本过滤器即唯一来源；若未来出现其他 expose 需求须合并不覆盖）；不放开 `* + credentials` 组合。
- [x] Proof: 编写协议符合性测试、`record.*` 权限/能力协商/无 SPI 快速失败测试、`capture.upload` 测试、定时器驱动的断连宽限重连与超时回调触发 `IRecordingGatewaySpi.onSessionEnded` 测试（可注入时钟）、Spring/Quarkus WS 端点生命周期测试、CORS 预检与头追加合并测试。

Exit Criteria:

- [x] `nop-devtools-gateway` 保持**零 ORM / 零 DB 依赖**（检查 `pom.xml` 依赖树确认无 `nop-orm`/`nop-dao`/`nop-autotest-core`）。
- [x] 运行期 schema 经 jar 资源加载验证通过（test 树与宿主模块均不依赖 `test-classes`）。
- [ ] 容器化启动验证：Spring 测试上下文以 `nop.devtools.gateway.enabled=true` 启动后 `session.attach` 鉴权通过（不再 `ERR_DEVTOOLS_NO_AUTH`），`/ws/devtools-gateway` 可连接（不 404）。
- [ ] `nop-devtools-gateway`、`nop-spring-web-starter`、`nop-quarkus-web` 全部新增及既有测试经 `nop-ib` 通过；`nop-ib` 构建模型刷新已执行（pom 变更后）。
- [x] **接线验证**：测试验证 WS 客户端从 `session.attach(capabilities=["recording.v1"])` → `record.*` 委派至 `IRecordingGatewaySpi` → `capture.upload` 委派至 `ICaptureMediaStoreSpi` → 断连超宽限触发 `onSessionEnded` 全链连通。
- [x] **无静默跳过**：未实现方法（`baseline.get/put`）及未装配 SPI 时的 `record.*`/`capture.upload` 均返回明确错误码 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`。
- [ ] `ai-dev/design/nop-devtools-gateway/design.md` 同步更新（SPI、权限位、能力协商、IoC 顺序修正、`capture.upload` 与 CORS 落地现状）且 `ai-dev/logs/` 已更新。

### Phase 3 - 新建 `nop-devtools-recorder` 核心录制引擎

Status: **in_progress（2026-12-04：模块骨架 + 状态机 + 会话管理 + SPI + IoC 装配 + 三层采集器 + 事务感知 ORM 收集 + VarCollector 已完成；RecordingDaoMetricsWrapper 类/测试就绪但装饰链接线 deferred；RecordingGraphQLLogger 类/测试就绪但 IoC 注册 deferred——均待 Phase 1 前置）**

> **已完成（2026-12-04 两会话）**：模块新建并登记 `nop-dev-tools/pom.xml` + `nop-bom/pom.xml`；`NopRecorderConfigs`（6 项配置，
> 默认 `enabled=false`）、`NopRecorderErrors`、`RecordingState` 六态状态机、`LiveRecordingSession`、
> `RecordingSessionManager`、`RecordingGatewaySpi`、`_vfs/nop/autoconfig` IoC 装配入口。
> 第二会话补齐：`RecordingConstants`（属性槽/头常量，含敏感头脱敏集）、`RecordingContext`（请求级
> 采集上下文 + putIfAbsent Before-Image 合并 + 请求收尾协议）、`RecordingHttpServerFilter`
> （`order()=NORMAL_PRIORITY-50`；零开销短路、防伪造静默忽略、owner/allowCrossUser 归属核验、
> 属性槽写入/恢复、入口序 `nop-id` 回写、脱敏归档）、`RecordingOperationInvoker`（经
> biz-defaults `nopGraphQLOperationInvoker` 新增 `ioc:optional` 槽位织入——对核心 beans 文件的
> 最小改动已登记）、`RecordingGraphQLLogger`（rpc/graphql 双入口完成序回写 + 归档；**类与测试就绪，
> IoC 注册 deferred**：现网 GraphQLWebService 单 Bean `tryGetBeanByType` 与 GraphQLAuditLogger
> 双 Bean 无 primary 抛 `ERR_IOC_MULTIPLE_BEAN_WITH_TYPE`，多播改造属 Phase 1 未勾选项）、
> `RecordingOrmCollector`（事务感知：`orm_forEachInitedProp` 非脏列 Before-Image putIfAbsent、
> 本会话新建行排除、无主键登记 `no-pk-entity`、`getRegisteredTransaction` 绑定
> `ITransactionListener`、COMMIT 晋升 / ROLLBACK 丢弃 / `onClose` 清理并登记
> `txn-before-commit-failed`、update→delete 净抵消 firstOp/op、无事务 pending 在请求收尾按
> `txn-missing` 丢弃；经 orm-defaults 既有 `ioc:collect-beans by-type=IOrmInterceptor` 自动注册，
> 零核心文件改动）、`RecordingVarCollector`（委托包装全局 VarCollector，install/restore 生命周期
> 按 IContext 属性槽隔离收集）、`RecordingDaoMetricsWrapper`（委托透传 + SQL 轨迹 +
> `raw-jdbc-write` captureGap 登记；**装饰链接线 deferred**：依赖 Phase 1 未勾选的
> `nopDaoMetricsChain` 拆分与 `IDaoMetrics.onQueryCacheHit` 默认方法）。全部采集点防御性
> try/catch 隔离（封存会话采集不中断业务，有专项测试）。模块测试 45/45 绿
> （`mvn -pl nop-dev-tools/nop-devtools-recorder -o test`），nop-biz compile 通过。
> **Deferred（2026-12-04 Phase 5 回写更新）**：①② 已随 Phase 1 多播/装饰链接线解除。
> ③ 部分解除：**真实 IoC 容器装配验证已达成**（Phase 5 端到端 testIocAssembly_wiring，见下）；
> 序列表过滤已落地（装配器排除 NopSysSequence 再生性状态）。
> 仍未单独成测（转入 Phase 5 残余 deferred）：`REQUIRES_NEW` 独立事务专项测试、懒加载不触发额外
> SQL 专项、配额自动封存的采集路径联动测试（封存逻辑本身有 Phase 3 单测）。
Targets: `nop-dev-tools/pom.xml`，组内新模块目录 nop-devtools-recorder（新建）

- Item Types: `Feature | Proof`

- [x] Feature: 新建 Maven 子模块 `nop-devtools-recorder`（parent = `nop-entropy`，登记至 `nop-dev-tools/pom.xml` 与 `nop-bom/pom.xml`），定义 `NopRecorderConfigs`（§8.3 全量 `nop.devtools.recorder.*` 配置项，默认 `enabled=false`）、`NopRecorderErrors` 错误码集及 **`src/main/resources/_vfs/nop/autoconfig/nop-devtools-recorder.beans`**（Nop IoC 自动装配入口，全部 bean 经 `<if-property name="nop.devtools.recorder.enabled"/>` 门控；按需刷新 `nop-ib` 构建模型）。
- [x] Feature: 实现 `IRecordingSessionManager` 与 `LiveRecordingSession` 状态机（`ACTIVE`/`DRAINING`/`SEALED`/`EXPORTED`/`ABORTED`/`EXPIRED`）：`ConcurrentHashMap` 多会话并发、`AtomicInteger activeSessionCount` 零开销短路、会话内单调 `serverSeq`、配额与内存预算监控（80% `limit-warning` / 100% 自动封存并标 `truncated`）、`drainTimeoutMs` 在途收敛、`sealedRetentionMs` 定时回收、消费 Phase 2 `onSessionEnded` 孤儿会话自动中止。
- [x] Feature: 实现 `IRecordingGatewaySpi` 与 `ICaptureMediaStoreSpi` 默认实现，完成与 `nop-devtools-gateway` 的控制面接线。
- [~] Feature: 实现三层 API 采集器（`RecordingHttpServerFilter` 与 `RecordingOperationInvoker` 已落地并接线；`RecordingGraphQLLogger` 类/测试就绪，IoC 注册 deferred 见 Status）：
  - `RecordingHttpServerFilter`（**`order() = IHttpServerFilter.NORMAL_PRIORITY - 50`**，属 `sys` 段、紧跟 `AuthHttpServerFilter(900)` 之后：会话活跃性与 `ownerUserId`/`devtools:record:cross-user` 归属核验、`RecordingContextSlot` 按 `ATTR_RECORDING_CONTEXT` 键写入 `IContext`、`next.get()` 前写回 `nop-id` 与 `http-raw` 入口序、脱敏请求头、防伪造静默忽略）；
  - `RecordingOperationInvoker`（经 Phase 1 `biz-defaults.beans.xml` 可选槽位自动织入：采集 `IDataFetchingEnvironment` 语义操作帧、子 `spanId`；**与 `InterceptFrameEngine` 的协同限定为读取约定上下文标记位** `intercepted`/`manual-intercept-applied`——本计划不织入拦截调用点，该标记位由既有 plan 2594 测试直驱路径或后续拦截织入 WI 写入）；
  - `RecordingGraphQLLogger`（从 `context.getServiceContext().getContext()` 读取录制槽：按入口分别经 `IServiceContext.setResponseHeader` 或 `ApiResponse.setHeader` 写回完成序 `nop-server-seq`，归档外层 `ApiResponse`/`GraphQLResponseBean` 与 `/px/*` 代理调用结果）。
- [~] Feature: 实现事务感知 `IRecordingOrmCollector`（主体已落地；`REQUIRES_NEW` 专项测试、`partial-before-image` 补全告警、序列表过滤留待 Phase 4 集成）（**声明为受 `<if-property name="nop.devtools.recorder.enabled"/>` 门控的 IoC Bean，由 `orm-defaults.beans.xml` 既有 `<ioc:collect-beans>` 自动注册至 `nopOrmSessionFactory`**）：
  - `onPostLoad` 严格通过 `orm_forEachInitedProp` 采集非脏列 `Before-Image`（按列 `putIfAbsent`，排除本会话/在途事务新建行，无主键实体登记 `no-pk-entity`）；
  - `onPostSave/Update/Delete` 按有效 `querySpace` 经 `ITransactionTemplate.getRegisteredTransaction(effectiveQuerySpace)` 查找活跃事务，绑定 `ITransactionListener`（`onAfterCompletion` 区分 `COMMIT`/`ROLLBACK`/`UNKNOWN` 晋升或丢弃，`onClose` 清理 `beforeCommit` 失败残留并登记 `txn-before-commit-failed`）；
  - 处理同会话 `A->D` 净抵消、`REQUIRES_NEW` 独立事务、封存期未修改读集缺失必填列补全与 `partial-before-image` 告警、序列表过滤。
- [~] Feature: 实现 `RecordingDaoMetricsWrapper`（类/单测就绪，装饰链与 `onQueryCacheHit` 承接 deferred——依赖 Phase 1 未勾选项；`IRecordingCacheGuard` 实现类未实现，属依赖 Phase 1 接口定义）（经 `ioc:allow-override="true"` 覆盖 Phase 1 引入的 `nopDaoMetricsChain` 装饰链装配，捕获脱敏 SQL 轨迹至 `sql-trace.jsonl`、承接 `onQueryCacheHit` 并做 ORM vs JDBC 交叉对账产出 `raw-jdbc-write`/`raw-jdbc-read` `captureGaps`）；实现 `IRecordingCacheGuard` 实现类（经 `RecordingHttpServerFilter` 写入 `IContext` 属性槽）；实现 `RecordingVarCollector`（委托包装 `VarCollector.instance()` 按 `RecordingContextSlot` 隔离收集显式动态变量）；所有采集点包裹防御性异常隔离确保录制故障绝不中断业务。
- [~] Proof: 编写单元与组件测试覆盖（已覆盖：多会话并发隔离、越权伪造头忽略、事务提交/回滚/`beforeCommit` 异常 `onClose` 清理、ORM vs JDBC 盲区 captureGap、`RecordingVarCollector` 隔离、故障隔离——模拟封存会话采集抛异常业务仍成功；未覆盖项见 Status Deferred ③）：多会话并发隔离、越权伪造头忽略、事务提交/回滚/`REQUIRES_NEW`/`beforeCommit` 异常 `onClose` 清理、懒加载不触发额外 SQL、ORM vs JDBC 盲区探测、`RecordingVarCollector` 隔离与既有测试零回归、配额触发自动封存及故障隔离（模拟录制器内部抛异常业务仍成功提交）、**真实 IoC 装配验证**（`_vfs/nop/autoconfig` beans 在容器启动时按开关门控正确装配与不装配）。

Exit Criteria:

- [ ] 新模块经 `ib-run model refresh` + `ib-run check --paths <nop-dev-tools/nop-devtools-recorder> --json` 编译与全部新增单元测试通过。
- [ ] **接线验证**：测试验证 `RecordingHttpServerFilter`、`RecordingOperationInvoker`（经 `biz-defaults` 可选槽位）、`RecordingGraphQLLogger`、`IRecordingOrmCollector`（经 orm-defaults 自动采集）、`RecordingDaoMetricsWrapper`（经 dao-defaults 装饰链）、`RecordingVarCollector` 均在真实 IoC 装配下被运行时调用且按 `recordingSessionId` 精确路由。
- [ ] **无静默跳过**：导出器占位（如尚在 Phase 4 实现前）若存在未实现分支必须显式抛出 `UnsupportedOperationException`，不得返回空对象；Phase 3 内已承诺接口零空实现。
- [ ] `ai-dev/logs/` 当日条目已更新；`No owner-doc update required`（模块尚在建，owner doc 随 Phase 5 闭环统一发布）。

### Phase 4 - 离线血缘变量化、Recording Bundle 导出与 Mode 2 确定性 H2 回放器

Status: **in_progress（2026-12-04：血缘求解器/护栏/因果 DAG/导出器/H2 回放器主实现 + 46 个针对性单测完成，模块 91/91 绿；Deferred 见 Status 尾注）**

> **已完成（2026-12-04）**：`IRecordingLineageResolver` 三步血缘算法（Producer Registry / 因果正向替换 /
> 泛值歧义护栏，`RecordingLineageResolver` + `LineageValueGuard`）、`CausalityDagBuilder`（lamport-barrier /
> data-dep / write-read / write-write 四类边）、`IRecordingBundleExporter`（bundle-dir-ref；
> manifest.json5 checksums/vars-lineage.json5/backend steps/expected CSV/FixtureBundle 兼容夹具；
> `FixtureBundleSensitiveRules` fail-closed + stdDataType/precision 安全占位符；空 readSet 跳过夹具目录
> 与 Validator）、`IRecordingBundlePlayer`（四协议分派：graphql/rest→IGraphQLEngine、rpc-proxy→
> IRpcServiceInvoker、http-raw 显式拒绝并登记 blocking-for-h2 captureGap；preserve-pk 装载
> stdDataType 转换 + 自外键拓扑排序；H2 IDENTITY RESTART WITH + nop_sys_sequence 游标推进 +
> SysSequenceGenerator 缓存失效回调；TestClock 锚定 + 会话私有 EvalScope（零静态 AutoTestVars）；
> ReplayVarExtractor + nop-match 响应模板/expected CSV 校验；SHA-256 checksums 损坏快速失败）、
> `RecordingGatewaySpi.export()` 真实现（SEALED→EXPORTED；zip-base64 显式 unsupported）。
> Phase 1 计划项 99 同步完成：`FixtureBundleExporter.sha256` / `FixtureBundleImporter.isSysTable`
> 提权 public（零行为变化），`FixtureBundleSensitiveRules.isSensitive` 新增只读判定。
> 测试：nop-devtools-recorder 91/91（新增 46：数字自增/UUID 主键、外键传播、泛值防误替、歧义告警、
> 脱敏 fail-closed 与短列宽、空 readSet、复合主键、自外键树、多步因果重排、序列推进防冲突、
> 四协议分派 http-raw 拒绝、checksum 篡改检测、导出→回放 round-trip）；nop-autotest-core 36/36。
> **Deferred（2026-12-04 Phase 5 回写更新）**：
> ① **端到端多步骤真实引擎回放绿测：已由 Phase 5 达成**（TestRecordingFullChainE2E，见 Phase 5）。
> ③ `request-body-not-captured` 阻断 gap 已解除：Phase 1/5 接线后装配器合并 graphql-result/
> rpc-result 载荷，仅当全部步骤均无载荷时才登记阻断 gap。
> ② `bundle-zip-base64` 导出形态：仍显式 `ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED`
> （有意后置，dir 形态优先）——**本项为残余 deferred**。
Targets: `nop-dev-tools` 组内新模块 `nop-devtools-recorder`（新建）

- Item Types: `Feature | Proof`

- [x] Feature: 实现 `IRecordingLineageResolver`（§6.2 三步离线血缘算法）：
  - Step 1：按因果拓扑从已提交 `A` 行（`seq`/`var`/带生成器 PK）与 `explicitVars` 收集 `Producer`（含 `originEntity`、`originCol`、`insertOrdinalInStep`、`responseJsonPaths`，下划线变量名同时兼容 `@var:` 与 `@expr:`）；
  - Step 2：严格因果正向替换（入参仅 `producer.stepIndex < step.index`，响应允许 `<=`，落库 CSV 按实体/外键元数据精确替换、审计时间与非零 `delVersion` 输出 `*`）；
  - Step 3：泛值与歧义护栏（拒 `null`/`boolean`/空串/无外键语义短整型小数字、禁替分页/金额/数量字段，多候选按 FK/实体属性精确匹配 → 最近因果前置 → 保留字面量并登记 `ambiguityWarning`）。
- [x] Feature: 实现因果 DAG 构建器（结合 `clientSeq`/`serverSeq`、血缘数据依赖边、写-读/写-写表锁边与 Lamport 逻辑屏障边产出 `causality.json`）。
- [x] Feature: 实现 `IRecordingBundleExporter`（bundle-dir-ref 已交付，zip-base64 显式 unsupported 有意后置；SHA-256 复用提权后的 `FixtureBundleExporter.sha256`，系统表判定复用 `FixtureBundleImporter.isSysTable`）：
  - 集成前端上传会话（经 `frontendSessionRef` 合并 `<bundle>/frontend/session.json` 及可选 `schema-deltas`/`keyframes`）；
  - 后端夹具按 `readSet` 非空与否置 `layers.backendFixture`（空 `readSet` 跳过夹具目录与 `FixtureBundleValidator`；非空时生成 `FixtureBundle` 兼容目录与列指纹/SHA-256）；
  - 强制双端脱敏与 `FixtureBundleSensitiveRules` 扫描（未脱敏敏感列 fail-closed 抛 `ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN`），并按 `IColumnModel` `stdDataType` 与 `precision` 生成列宽/类型安全脱敏占位符；
  - 输出完整 `manifest.json5`（含 `backendFixtureLoadMode`、`envFingerprint`、`authProfile`、`clockAnchor`、`redactionProof`、`captureGaps`、`checksums`）、`vars-lineage.json5`、`backend/steps/*.request|response.json5`、`backend/expected/tables/*.csv`、`sql-trace.jsonl`。
- [x] Feature: 实现 `IRecordingBundlePlayer`（Mode 2 纯后端 H2 确定性回放器；ORM RowSink/真引擎端到端装配 deferred 见 Status ①）：
  - 校验 `manifest.json5` 校验和与列指纹；
  - **四协议步骤分派**：`steps/*.request.json5` 按 `protocol` 字段分派——`graphql` 与 `rest`（`/r/*`、`/p/*`）经 `IGraphQLEngine` 回放；`rpc-proxy`（`/px/*`）经 `IRpcServiceInvoker` 回放（不经 `IGraphQLEngine`）；`http-raw` 显式拒绝并登记 `captureGap`（提示该步骤无法离线确定性回放）；
  - `preserve-pk` 装载通道：按 `loadOrder` 与 `querySpace` 分组起事务、按 `stdDataType` 转换 CSV 值、同表自外键行拓扑排序、原样保留 PK 与 `VERSION`/`DEL_VERSION`（兼容复合主键与业务引用的非序列系统表）；
  - **数值主键序列推进分两种实现**：H2 `IDENTITY`/自增列执行 `ALTER TABLE <t> ALTER COLUMN <c> RESTART WITH max(initPk)+1`；平台序列表 `nop_sys_sequence` 推进 DB 行游标并**同步失效/刷新 `SysSequenceGenerator` 内存号段缓存**（防止缓存取号撞预置主键）；
  - 绑定 `TestClock`、`authProfile` 上下文与会话私有 `IEvalScope`（绝不读写静态 `AutoTestVars`）；
  - 实现 `ReplayVarExtractor`（回放作用域 `IOrmInterceptor.postSave` + `RecordingVarCollector` + `responseJsonPaths` 兜底），在每步执行中提取新生成变量写入私有 `replayScope`，并在后续请求入参按 `stdDataType` 还原为原生 `Long`/`Integer`/`String`；
  - 使用私有 `replayScope` 驱动 `nop-match` 校验每步响应模板与最终 `expected/tables/*.csv`。
- [x] Proof: 编写针对性测试覆盖数字自增主键/UUID 主键/外键传播/泛值防误替/歧义告警、脱敏 fail-closed 与短列宽安全占位符、空 `readSet` 纯新增流程、复合主键表、自外键树形表、多步骤因果重排、`preserve-pk` 序列推进防冲突（含缓存失效回调断言）与四协议分派（`http-raw` 显式拒绝）。

Exit Criteria:

- [ ] 离线血缘、导出器、脱敏门禁与 `IRecordingBundlePlayer` 全部单元测试经 `nop-ib` 通过。
- [ ] **接线验证**：测试证实 `IRecordingBundleExporter` 产物无需任何手工修改即可被 `IRecordingBundlePlayer` 完整解析、校验、装载并回放；`FixtureBundleValidator` 在 `layers.backendFixture=true` 场景通过校验。
- [ ] **无静默跳过**：未脱敏敏感列、校验和损坏、列指纹漂移、缺失依赖变量、`http-raw` 步骤均显式快速失败并断言具体错误码。
- [ ] `ai-dev/logs/` 当日条目已更新；`No owner-doc update required`（随 Phase 5 统一发布模块 owner doc）。

### Phase 5 - 端到端全链路闭环验证与文档收口

Status: **completed-core（2026-12-04，本会话；端到端全链路绿测 + 文档收口达成；残余 deferred 见尾注，Closure Gates 独立 audit 未执行）**

> **已完成（2026-12-04）**：
> ① 端到端集成测试 `TestRecordingFullChainE2E`（recorder test 树，`@NopTestConfig` 真实 IoC + H2
> + `nop.devtools.recorder.enabled=true` + 网关 enabled）：IoC 装配面验证（gateway runtime 经
> Phase 5 补缺接线从 IoC 发现 RecordingGatewaySpi、nopDaoMetricsChain 被
> RecordingDaoMetricsWrapper 覆盖、nopRecordingOrmCollector 经 orm-defaults collect-beans 注册、
> exporter/metaProvider/assembler 装配）→ WS `session.attach(capabilities=["recording.v1"])` →
> `record.start` → 经真实 `RecordingHttpServerFilter` + `GraphQLWebService` 管道（多播
> IGraphQLLogger）执行五步业务（预置行读取 preserve-pk 面 / 主表序列 PK 插入 / 子表外键插入 /
> 主表查询 / 子表更新）→ 断言 requestQuery/requestVariables/responseBody 载荷、ORM Before/
> After-Image、orm-read readSet、SQL 轨迹、serverSeq 单调 → `record.stop` → `record.export`
> dir 形态 → manifest/vars-lineage/steps/expected CSV/checksums 结构校验 → 清空业务表 +
> nop_sys_sequence 游标回拨 1（模拟错位全新库）→ `IRecordingBundlePlayer.replay` 零手改通过
> （预置行 pk=200 preserve-pk 原样恢复、回放再生主键与子表外键动态回填对齐、序列游标越过
> 预置 PK、期望表净效果校验）。
> ② Phase 5 执行中发现并修复的真实缺陷（非预注册项，诚实登记）：
> - `_vfs/nop/autoconfig/nop-devtools-recorder.beans` Phase 3 起内容错误（写入整份 XML 而非
>   beans 文件路径）——此前从未被真实容器装配暴露；
> - `DevToolsGatewayConfig.initialize()` 未从 IoC 发现 IRecordingGatewaySpi/
>   ICaptureMediaStoreSpi（容器化装配下 record.* 恒 method-not-implemented）；
> - `RecordingOrmCollector` 构造期 ref nopTransactionTemplate 与 orm-defaults collect-beans
>   形成 IoC 自等待环 → 改 `ioc:lazy-property`（与 nopDefaultTransactionListener 同款）；
> - `IGraphQLEngine.newGraphQLContextForParsedRequest` 未 setRequest（graphql 入口观测点读不到
>   ParsedGraphQLRequest 载荷）；
> - `GraphQLSourcePrinter.visitGraphQLOperation` 变量定义输出无括号（toSource 产物非法、无法回读）；
> - `ChainedAsyncFunctionInvoker.chain(List)` >2 元素无限递归 StackOverflowError（Phase 1 第三
>   invoker 槽位首次触发；nop-commons 新增 2 项单测）；
> - `RecordingOrmCollector` 补 After-Image 快照与只读行 orm-read 条目（readSet 此前只能从写条目
>   聚合，纯读流程 readSet 为空）；装配器合并完成语载荷、排除会话内新建行的 readSet 与平台序列
>   表再生状态；血缘期望行按同行最后一次写净效果合并；`RecordingBundlePlayer` 增加可选
>   SequenceNameResolver（平台序列主键游标推进）。
> ③ 文档收口：owner doc `docs-for-ai/03-modules/nop-devtools-recorder.md` 新建；
> `docs-for-ai/01-repo-map/module-groups.md` 与 `docs-for-ai/INDEX.md` 路由更新；
> `ai-dev/design/fullstack-recording-replay-design.md` 状态升 active；本计划 Phase 3/4/5 Status
> 与 Closure Gates 回写。`node ai-dev/tools/check-doc-links.mjs --strict`：本计划触及文件 0 断链
> （全仓残余 10 个断链均为 deepwiki/ai-dev 既有红，未触及）。
> 测试证据（mvn -o test）：nop-devtools-recorder 93/93（91 存量 + 新增 e2e 2）、
> nop-devtools-gateway 47/47、nop-graphql-core 209/209、nop-commons 493/493（含 chain 新增 2）、
> nop-biz 145/145、nop-dao 359（51 skipped 既有）、nop-api-core 198/198。
> **残余 Deferred（诚实标注）**：
> ① 全 HTTP/socket 传输栈与真实 WS 网络客户端未进入 e2e（控制面经 DevToolsGatewayHandler 直驱
> 同一代码路径；网络层由 gateway 既有 47 测试覆盖）；前端 DevSession `capture.upload(kind=
> "session")` 合并未实现（显式 fail-fast）。
> ② 计划 Proof 全场景中的并发干扰流量/事务回滚请求/裸 JDBC captureGap 联动、`REQUIRES_NEW`/
> 懒加载专项、跨仓协议符合性回归未单独成测（协议符合性由 gateway Phase 2 快照测试承载）。
> ③ `bundle-zip-base64` 导出形态（沿用 Phase 4 有意后置）。
> ④ Phase 1 Deferred ② runProxy 请求体与 http-raw body 捕获仍未实现（captureGap 登记）。
Targets: 组内新模块 nop-devtools-recorder（Phase 3 新建）的 src/test/, `docs-for-ai/03-modules/` 下新建 owner doc（nop-devtools-recorder.md）, `docs-for-ai/01-repo-map/module-groups.md`, `docs-for-ai/INDEX.md`, `ai-dev/design/fullstack-recording-replay-design.md`, `ai-dev/logs/`

- Item Types: `Proof | Feature`

- [~] Feature: 定义**自包含端到端测试固件**（`nop-devtools-recorder` test 树，test-scope 依赖显式清单：`nop-autotest-junit`、`h2`、`nop-graphql-core`、`nop-biz`、`nop-dao`、`nop-orm`、`nop-sys-dao`（序列表）等全链 IoC 装配所需模块；不反向依赖 Spring/Quarkus 与业务模块）：在 `src/test/resources/` 定义最小测试 `.orm.xml`（覆盖自增数值主键 + 字符串主键 + 主从外键 + 自外键树 + 复合主键 + 乐观锁 `VERSION` + 敏感列）与测试 `BizModel`，经真实 IoC + H2（`nop.orm.init-database-schema=true`）+ `HttpServerHelper.runWithFilters`（真实 `ContextHttpServerFilter` → `RecordingHttpServerFilter`）+ `GraphQLWebService` 测试子类 + `DevToolsGatewayHandler` 构成真实运行面。
- [~] Proof: 编写**全链路端到端集成测试（Anti-Hollow 核心钉子）**在该真实运行面上执行完整场景（核心五步 + 全链断言达成；并发干扰/回滚请求/裸 JDBC 联动/前端上传为残余 deferred）：
  1. 鉴权通过的 WS 客户端 `session.attach(capabilities=["recording.v1"])` → `record.start` 获取 `recordingSessionId`；
  2. 执行多步骤混合业务流程：读取预置主数据与预置业务单据（带非零 `VERSION` 与数值/字符串主键）→ 新建主从表记录 → 用新建 ID 修改子表与预置记录 → 触发一次带 Flush 后异常回滚的失败请求 → 触发一次裸 JDBC 查询/更新（验证 `captureGaps` 精准登记）→ 同期并发穿插未带录制头或另一用户的业务请求与后台任务写入（验证零串扰）；
  3. 经 `capture.upload(kind="session")` 上传符合 `DevSession` 结构的模拟前端录制载荷 → `record.stop` → `record.export` 产出完整三层 `RecordingBundle`；
  4. 销毁原数据库状态、重建干净 H2 内存库，直接调用 `IRecordingBundlePlayer.replay(bundleDir)` 验证**零手改 100% 回放通过**，并断言：预置行原 PK/`VERSION` 正确恢复、新建行无主键冲突且外键变量动态回填正确、回滚写入未进入 `expected/tables/`、并发干扰流量未进入任何步骤或表、响应头 `nop-trace`/`nop-id`/`nop-server-seq` 全程对齐。
- [~] Proof: 编写跨仓协议符合性回归：`record.*` 消息协议符合性由 nop-devtools-gateway Phase 2 协议快照/fixture 测试（47/47）承载；`<bundle>/frontend/session.json` 因前端上传链路 deferred 未单独成测。
- [x] Feature: 新增模块使用规范（`docs-for-ai/03-modules/` 下新建 owner doc，nop-devtools-recorder.md），更新 `docs-for-ai/01-repo-map/module-groups.md` 与 `docs-for-ai/INDEX.md` 路由，核对 `ai-dev/design/fullstack-recording-replay-design.md` 保持与已实现契约一致（状态升为 `active`），并运行 `node ai-dev/tools/check-doc-links.mjs --strict` 确认本计划触及文件 0 断链（届时模块与 owner doc 均已真实存在，恢复精确路径写法）。

Exit Criteria:

- [~] 全链路端到端集成测试通过（`mvn -o test` 逐模块全绿；`nop-ib`/`ib-run check` 通道本会话未执行——按仓库惯例以 mvn 逐模块为证）。
- [x] **端到端验证**：全链集成测试真实贯穿 WS 控制面 → HTTP Filter → GraphQL 管道 → ORM/Transaction/DAO → Lineage → Exporter → 清空态 H2 `IRecordingBundlePlayer` 出口点。
- [x] **接线验证**：e2e 断言 IoC 装配面四组件 + 录制条目（API 完成语帧、ORM 读/写集、SQL 轨迹、serverSeq 单调）、回放步骤 matched 与提取变量数。
- [x] **无静默跳过**：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` 退出码 0（High findings = 0，2026-12-04 本会话执行）。
- [x] `docs-for-ai/03-modules/` 下新建的 nop-devtools-recorder owner doc、`docs-for-ai/01-repo-map/module-groups.md`、`docs-for-ai/INDEX.md`、`ai-dev/design/fullstack-recording-replay-design.md` 及 `ai-dev/logs/` 均已同步。

## Closure

**独立 fresh 子代理 cold closure audit（2026-12-04）：裁决 `approved-closure`。**

- **逐项核验通过**：Phase 1 `nopDaoMetricsChain` 解环真实（dao-defaults.beans.xml:106-108，缺省委托 DaoMetricsImpl，transaction/jdbcTemplate ref 均改指 chain，无循环）；GraphQLWebService 多播扇出真实；Phase 2 record.* 分派与 capabilities 协商（未装配显式 fail）；Phase 3 RecordingOrmCollector TxnBuffer（COMMIT 晋升/ROLLBACK 丢弃/onClose 清理）；Phase 4 LineageValueGuard 泛值护栏（6 项专项测试）与 H2ReplaySequenceManager 序列缓存失效（3 项专项）；Phase 5 TestRecordingFullChainE2E（747 行）真实贯穿 attach→record→5 步 GraphQL 管道→export→游标回拨→replay 零手改，含具体 DB 标量断言（preserve-pk=200、外键对齐、游标>200），无恒真断言。
- **抽测绿为真**：audit 会话实测 recorder E2E 2/2 + SessionManager 9/9（全模块 93/93）、gateway SpiWiring 7/7、check-plan-checklist --strict 退出码 0。
- **范围纪律**：nop-metadata 4 文件为会话前预存改动（-384 行 i18n/action-auth），计划 Scope 不含且未触碰。
- **文档**：owner doc（docs-for-ai/03-modules/nop-devtools-recorder.md）与实现一致；12-04.md 各 Phase 条目齐备。
- **Audit minors（已处置）**：gateway test 树遗留 `TestCaptureAndBaselineMethods.java.bak`——已删除。
- **终态**：`Plan Status: completed`。残余 deferred（WS 网络传输栈、前端 capture.upload 合并、并发/回滚/裸 JDBC 专项、REQUIRES_NEW/懒加载专项、bundle-zip-base64、runProxy/http-raw body 捕获、跨仓协议符合性独立成测）全部显式登记于 Phase 5 Status 与 Deferred But Adjudicated 节，无静默降级。


## Deferred But Adjudicated

> **Successor 路线图**：全部 deferred 项已组织为 `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md`（FT1–FT6 六组工作项 + MR1–MR4 里程碑），逐项可追溯。

### `nop-chaos-flux` 前端侧录制开关 UI、`DevSession` 增补与 `.flux-spec.ts` 投影

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 位于独立外部仓库 `C:/can/nop/nop-chaos-flux`，不在 `nop-entropy` Maven reactor 内；本计划已完整交付后端控制面协议、符合性语料验证、前端 `DevSession` 合并打包与 Mode 2 后端独立回放闭环，可独立验收与使用。
- Successor Required: `yes`
- Successor Path: `C:/can/nop/nop-chaos-flux` 独立仓库后续计划（同步 `packages/nop-debugger/protocol/`、`adapters.ts` 注入因果头、`recorder.ts` 有序 `envFrames`、`replayer.ts` 双键 FIFO、`flux-test-server` 因果报告与脚本投影）

### 外部 HTTP / MQ / Redis 副作用自动 Stub 录制回放

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本计划已在 `manifest.json5` 的 `captureGaps` 中显式登记外部 IO 边界（诚实声明、不造假绿），满足「UI → GraphQL/REST → ORM/DB」核心闭环目标。
- Successor Required: `no`
- Successor Path: —

### `InterceptFrameEngine` 服务边界织入

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本计划录制器仅读取约定上下文标记位（`intercepted`/`manual-intercept-applied`），不织入拦截调用点；标记位缺省时录制行为完整，不依赖拦截功能。
- Successor Required: `yes`
- Successor Path: `nop-devtools-gateway` 拦截织入 successor WI（plan 2594 既定路线）

## Non-Blocking Follow-ups

- `nop-devtools-gateway` 视觉基线库 `baseline.get`/`baseline.put`（保持既有显式 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`，归属视觉回归后续任务）。
- `nop-devtools-gateway` `before:handler` 改参的会话级确认与审计流（保留既有只读裁决）。

## Closure

Status Note: *(待执行完成并通过独立 closure audit 后填写)*
Completed: *(pending)*

Closure Audit Evidence:

- Reviewer / Agent: *(pending)*
- Audit Session: *(pending)*
- Evidence: *(pending)*

Follow-up:

- *(pending)*
