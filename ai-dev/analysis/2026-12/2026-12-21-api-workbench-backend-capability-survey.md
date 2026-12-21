# API 调试工作台后端能力底账（GraphQL/REST 入口、内省、远程访问、伺服与装配）

> Status: resolved
> Date: 2026-12-21
> Scope: `nop-quarkus/nop-quarkus-web`、`nop-service-framework/nop-graphql/nop-graphql-core`、`nop-service-framework/nop-biz`、`nop-auth/nop-auth-service`、`nop-network/nop-rpc`、`nop-dev-tools/*`
> Conclusion: 工作台后端无需新造调用链——复用 `/graphql`、`/r/*`、`/p/*`、`/px/*` 端点与 `DevDoc.graphql()`/actuator schema 端点做内省；跨应用经服务端代理（SSRF 防护）优于纯前端直连（远端默认无 CORS 头）。
> Owner roadmap: `ai-dev/backlog/api-workbench-roadmap.md`（R1 项）

## Context / Background

为可选模块「API 调试工作台」建立后端证据底账：入口、认证、内省、远程访问、静态伺服、模块装配与测试惯例。只读调研，全部实测当前工作树。

## 1. GraphQL HTTP 入口

- 入口路径 **`POST /graphql`**，由 `QuarkusGraphQLWebService` 声明：`nop-quarkus/nop-quarkus-web/src/main/java/io/nop/quarkus/web/service/QuarkusGraphQLWebService.java:67-71`（`@POST @Path("/graphql")` → `runGraphQL(body, this::buildJaxrsGraphQLResponse)`）。整类以 `@IfBuildProperty(name="nop.quarkus.graphql-web-service.enabled", enableIfMissing=true)` 门控（同文件:40-41）。
- 抽象基类 `GraphQLWebService`：`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/web/GraphQLWebService.java:67`；`runGraphQL` 在 :93 解析 body 为 `GraphQLRequestBean`。
- 请求/响应字段：`GraphQLRequestBean` = `operationId/operationName/query/variables/extensions`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/beans/graphql/GraphQLRequestBean.java:21-25`）；`GraphQLResponseBean` = `errors/data/extensions`（`.../GraphQLResponseBean.java:34-38`）。
- 认证：`/graphql*` 在 authPaths 与 servicePaths 中（`nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/beans/auth-service.beans.xml:283,302`）；公开路径仅 `/r/LoginApi_*`、`/q/health*` 等（:272-277）。凭证机制：cookie `nop-token`（`nop-service-framework/nop-biz-auth-core/src/main/java/io/nop/auth/core/AuthCoreConstants.java:27`，Secure 时加 `__Host-` 前缀，`AuthHttpServerFilter.java:96-108`）+ header `x-access-token` / `authorization`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConstants.java:86,88`）。审计开关 `nop.auth.graphql.enable-audit`（auth-service.beans.xml:211）。

## 2. REST 入口

- BizModel 以 REST 风格暴露：**`POST /r/{operationName}`、`GET /r/{operationName}?__args=...`**，另有分页查询 `GET/POST /p/{query}`（`QuarkusGraphQLWebService.java:73-107`）。`operationName` 即 `BizObj__method` 形式（如 `NopCredential__reencryptAll`，`nop-credential/.../TestNopCredentialBizModel.java:349`）。
- 映射代码：`GraphQLWebService.runRest`（`GraphQLWebService.java:320-347`）→ `engine.initRpcContext(context, expectedOpType, operationName, request)` → `executeRpcAsync`。鉴权路径 `/r/*`、`/p/*`（auth-service.beans.xml:285,289）。

## 3. 内省能力

- `DevDocBizModel`（`@BizModel("DevDoc")`，`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevDocBizModel.java:55`）提供：`graphql()`（合并 SDL 源码，:62-67）、`globalFunctions()`（:71）、`globalVars()`（:101）、`methods`（BizLoader，:124）、`beans()`（:214-220）、`configVars()`（:223-241）、`dependsSet(path)`（:244-251）。全部 `@Auth(roles="admin")`。
- `dumpGraphQLSchema` 在 `BizObjectManager`（`nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectManager.java:158-167`），开关 **`nop.graphql.dump-schema-enabled`**（`GraphQLConfigs.java:60`），dump 到 `/nop/main/graphql/schema.graphql`。
- GraphQL 标准 introspection 引擎支持但默认关：`nop.graphql.schema-introspection.enabled` 默认 false（`GraphQLConfigs.java:53`），错误码 `ERR_GRAPHQL_INTROSPECTION_NOT_ENABLED`（`GraphQLErrors.java:293`），`BuiltinSchemaLoader` 按 flag 加载 `/nop/graphql/introspection.graphql`（`BuiltinSchemaLoader.java:76-115`）。
- `IGraphQLEngine` 无 `getSchema()/dumpSchema()`；只有 `getSchemaLoader()`（`nop-service-framework/.../engine/IGraphQLEngine.java:43`）。运行时取 SDL 的既有先例：`DevDoc.graphql()` 与 actuator 端点 `NopActuatorGraphQLSchemaEndpoint.graphqlSchema`（`@BizModel("NopActuator")`，`nop-dev-tools/nop-actuator/src/main/java/io/nop/actuator/endpoint/NopActuatorGraphQLSchemaEndpoint.java:25-42`，经 `ActuatorGraphQLCollector.collectSchema(..., engine.getSchemaLoader())`）。

## 4. 远程访问能力

- 通用 RPC SPI：`io.nop.api.core.rpc.IRpcServiceInvoker`。HTTP 客户端实现：`HttpRpcService`（`nop-network/nop-rpc/nop-rpc-http/src/main/java/io/nop/rpc/http/HttpRpcService.java:27-42`，IHttpClient + IRpcUrlBuilder，POST JSON）；集群版 `HttpRpcServiceInvoker`/`ClusterRpcServiceInvoker`（`nop-cluster/nop-rpc-cluster/src/main/java/io/nop/rpc/cluster/http/HttpRpcServiceInvoker.java:28`）。底层 `IHttpClient`：nop-http-client-jdk|okhttp|apache（如 `JdkHttpClient.java:75`）。
- 反向代理端点 **`POST /px/{serviceName}/{serviceMethod}`**（`QuarkusGraphQLWebService.java:46-58`）→ `GraphQLWebService.runProxy`（`GraphQLWebService.java:252`），用 bean `nopProxyRpcServiceInvoker`（`GraphQLConstants.java:185`）转发，鉴权 `/px/*`（auth-service.beans.xml:294）。
- CORS：全仓唯一 CORS 设施是 devtools 网关的 `DevToolsCorsFilter`（`nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/cors/DevToolsCorsFilter.java:23-82`，开关 `nop.devtools.cors.enabled` / `allowed-origins` / `path-prefixes`，`DevToolsGatewayConfigs.java:42-52`）。Quarkus 侧无 CORS。**推论：纯前端直连远程 Nop 实例默认被浏览器 CORS 拦截，跨应用调试需服务端代理或远端显式开启 cors 开关。**

## 5. 静态资源服务

- Quarkus 形态：SPA 放 `META-INF/resources`；`ZipContentEncodingFilterRegistrar` 对 `/` 与 `/index.html` reroute（`nop-quarkus/nop-quarkus-web/src/main/java/io/nop/quarkus/web/filter/ZipContentEncodingFilterRegistrar.java:35-52`）。
- `nop-xlang-debug-web` 不伺服任何 HTML。仓内自带 .html 资产（排除 target/_dump/_tmp）仅：`nop-web-site` index.html、`tools/mission-driver/web/index.html`、`nop-spring-demo/.../META-INF/resources/test.html`。

## 6. 可选模块模式

- Bean 发现是文件式的：`_vfs/**/*.beans.xml`，app 自动加载 `/{moduleId}/beans/app.beans.xml` 与 `app-*.beans.xml`；`_vfs/{moduleId}/_module` 零字节标记文件是模块被发现的前提（`docs-for-ai/02-core-guides/ioc-and-config.md:154-162`）。
- 条件启停惯例：`<ioc:condition><if-property .../></ioc:condition>`（`nop.auth.graphql.enable-audit`，auth-service.beans.xml:209-212；actuator 三层门控 `nop.actuator.enabled` + 端点开关 + `on-bean`，`nop-dev-tools/nop-actuator/src/main/resources/_vfs/nop/actuator/beans/app-actuator.beans.xml:14-41`）。Java 侧 `@IfBuildProperty`（QuarkusGraphQLWebService.java:41）。
- opt-in = app pom 加依赖 + jar 自带 `_vfs` beans 自动装载。

## 7. 模块命名与分组

- 归属开发调试工具组 `nop-dev-tools/`（`docs-for-ai/01-repo-map/module-groups.md:29-32`）；组内现有 `nop-actuator`、`nop-devtools-gateway`、`nop-devtools-recorder`、`nop-xlang-debug-web`（`nop-dev-tools/pom.xml:21-28`）。
- 聚合器：根 `pom.xml:556`；子模块 parent 直接是 `io.github.entropy-cloud:nop-entropy:2.0.0-SNAPSHOT`（`nop-dev-tools/nop-devtools-gateway/pom.xml:7-11`），**不是** parent=nop-dev-tools。
- 建议名称：`nop-api-workbench`（落 `nop-dev-tools/`）。

## 8. 测试惯例

- `nop-devtools-gateway` 纯 JUnit 5（pom 仅依赖 `junit-jupiter`，`pom.xml:36-40`）：协议一致性、端到端链路、Mock 依赖（`TestDevToolsGatewayEndToEnd`、`protocol/TestProtocolConformance`、`ws/MockWsSession`）。`nop-xlang-debug-web` 同形态。需容器装配时用 `_vfs` 测试 beans（`nop-actuator/src/test/resources/_vfs/nop/actuator/beans/test-actuator.beans.xml`）。

## 关键底账事实（F1–F14）

1. F1 GraphQL 入口 = `POST /graphql`（QuarkusGraphQLWebService.java:67-71）。
2. F2 REST 入口 = `/r/{BizObj__method}`（POST/GET）+ `/p/{query}` 分页（QuarkusGraphQLWebService.java:73-107）。
3. F3 请求/响应 bean 字段 `query/variables/operationName/extensions` ↔ `data/errors/extensions`（GraphQLRequestBean.java:21-25、GraphQLResponseBean.java:34-38）。
4. F4 auth 白名单：`/graphql*`、`/r/*`、`/p/*`、`/px/*` 均需认证（auth-service.beans.xml:272-302）。
5. F5 凭证 = cookie `nop-token`（AuthCoreConstants.java:27）或 header `x-access-token`/`authorization`（ApiConstants.java:86,88）。
6. F6 REST→BizService 映射 = `GraphQLWebService.runRest` → `initRpcContext/executeRpcAsync`（GraphQLWebService.java:320-347）。
7. F7 远程代理端点 = `/px/{serviceName}/{serviceMethod}` → `runProxy`，bean `nopProxyRpcServiceInvoker`（QuarkusGraphQLWebService.java:46、GraphQLWebService.java:252、GraphQLConstants.java:185）。
8. F8 运行时取 SDL 既有能力 = `DevDoc.graphql()`（admin）与 `NopActuator.graphqlSchema`（NopActuatorGraphQLSchemaEndpoint.java:25-42）；`IGraphQLEngine` 仅 `getSchemaLoader()`（IGraphQLEngine.java:43）。
9. F9 introspection 默认关：`nop.graphql.schema-introspection.enabled=false`（GraphQLConfigs.java:53）；dump 开关 `nop.graphql.dump-schema-enabled`（:60，BizObjectManager.java:158-167）。
10. F10 HTTP RPC 客户端现成：`HttpRpcService` + `IHttpClient`（HttpRpcService.java:27-42）。
11. F11 全仓唯一 CORS 设施 = DevToolsCorsFilter（双开关 `nop.devtools.cors.*`，DevToolsCorsFilter.java:23-82）。
12. F12 静态 HTML 伺服先例 = `META-INF/resources/index.html`（ZipContentEncodingFilterRegistrar.java:35-52）。
13. F13 模块 opt-in = jar 自带 `_vfs/{moduleId}/beans/app-*.beans.xml` + `_module` 标记 + `if-property` 条件 bean（ioc-and-config.md:154-158；app-actuator.beans.xml:14-41）。
14. F14 新模块落位 = `nop-dev-tools/` 组，pom parent=`io.github.entropy-cloud:nop-entropy:2.0.0-SNAPSHOT`，纯 JUnit5 + Mock/E2E 测试（gateway/pom.xml:7-11,36-40）。

⚠️ 局限说明：只读调研，未运行构建/服务；均为源码静态实测。
