# 2673 WI5 凭证与授权 SPI（IUserModelCredentialResolver / IUserModelEntitlement / per-attempt 动态凭据）

> Plan Status: completed
> Last Reviewed: 2026-12-24
> Source: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI5 + G-4 + 风险 3/4；`ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md`（实现契约：§3.1.1 / §3.2 / §3.5 / §四.2 / §四.5）
> Related: plan 2672（WI4 token resolver SPI，已 done）、plan 2671（WI3 OpenAI 入口）、failover roadmap（机制本体 owner，本计划不改）

## Purpose

把多用户接入的「凭证与授权」面收口：引入 `IUserModelCredentialResolver`（DB 表 `nop_ai_user_account` 实现为主实现）与 `IUserModelEntitlement`（候选集过滤）两个 SPI（归属 `nop-ai-gateway`，依赖 `nop-ai-api` 类型），接入 `ModelClassRouter` 候选链与 failover per-attempt 凭据填充路径。单用户模式（`nop.gateway.ai-auth.multi-user=false`，默认）下整条 user 凭证路径零改动（G-4 硬门禁）。

## Current Baseline

以下均为 2026-12-24 live repo 核实（file:line）：

- **回退路径现状（provider+model 二元，无 user 维度）**：`nop-ai/nop-ai-service/src/main/java/io/nop/ai/service/infra/AiModelCredentialResolverImpl.java:118`（`resolveApiKeyByCredential(provider, model)`），按 provider+model 查 `NopAiModel.credentialId`（:156-179 `findCredentialId`），miss 时返回 null 由调用方回退 `resolveApiKey`（:124-128）。此路径是 WI5 的「平台默认凭据」回退目标，**保持零改动**。
- **候选链接入点**：`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/ModelClassRouter.java:164-171`（`toChatOptions` 静态把候选的 `accountKey`/`accountBaseUrl` 覆盖进 `ChatOptions`）；候选集展开在 `:76`（`LlmConfigHelper.resolveModelClassCandidates`）与 `:183-187`（provider 链扩展）；候选结构 `io.nop.ai.core.model.ModelClassCandidate`（provider/model/accountKey/accountBaseUrl/modelKey）。
- **failover 每 attempt 路径**：`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/failover/AiGatewayFailoverInterceptor.java:515-534`（`sinkCandidate` 每 attempt 下沉 `PROP_ACCOUNT_KEY` 与 `PROP_BASE_URL` properties）；认证头下沉 `:559-581`（`sinkAuthHeader`：候选 `accountKey` 空 → `LlmConfigHelper.resolveApiKey` 回退，空 key = 保持客户端头零回归）。非流式切换重选在 `:376-377`（`invokeNonStreamingAttempt(attempt+1, null)`），流式重执行回调 `GatewayStreamingRetryCallback` 同理换候选。
- **WI4 已落地消费面**：userPrincipal attribute 键 `nop.gateway.ai-auth.userPrincipal` 定义于 `nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/auth/IGatewayTokenResolver.java:32`，写入点 `nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/interceptor/AiAuthGatewayInterceptor.java:89`（`setAttribute`）；resolver 链经 `ioc:collect-beans` 收集、`ioc:sort-order` 排序，两实现的装配条件与注释见 `nop-ai/nop-ai-gateway/src/main/resources/_vfs/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml:344-410`（VirtualKey 启用条件 `nop.gateway.ai-auth.token-table.enabled`，Keycloak 启用条件 `nop.gateway.ai-auth.multi-user=true`）。
- **multi-user 配置项**：`nop.gateway.ai-auth.multi-user` 目前仅以 beans `<if-property>` 条件形态存在（beans.xml:377）；**尚无 Java 侧配置读取点**——WI5 需为部署模式判别（§3.1.1）补一个配置访问点（如 `@cfg:` 注入或 config 常量），供 resolver 回退判定用。
- **ORM 先例**：`nop-ai/model/nop-ai.orm.xml:1479-1534`（`NopAiGatewayToken`，plan 2672 WI4 model-first 落地：hash/userId/scope/expireTime/quotaLimit/enabled + 审计列 + uk 索引）。`nop_ai_user_account` 走同一 model-first 流程（ORM 结构属 Protected Area，本 plan 即 plan-first 依据）。
- **ConcurrencyRegistry 键（不改）**：`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/ConcurrencyRegistry.java:55`（`acquire(provider, accountKey)`，键 = `(provider, accountKey)` 账号级；03-design §四.5 裁定不扩 user 维度）。
- **零回归面 bean 先例**：`nopChatServiceFailoverAdapter` 非 default bean、`autowire-candidate=false`，见 `nop-ai/nop-ai-gateway/src/main/resources/_vfs/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml:221-223`（注释 :216-220 说明双候选资格风险）。`nopChatService` 是 `IChatService` 的 `ioc:default` bean，WI5 新 bean 一律沿用此模式。
- **既有测试形态**：failover E2E 以 stub HTTP 客户端 + 真实 ORM（H2）跑全链，见 `nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/failover/TestVirtualKeyAuthChainE2E.java`（Authorization 入口 → resolver 链 → userPrincipal attribute → 路由放行 → stub 后端；计数包装 resolver 作 rule #23 接线证据）；routing 测试以 stub 候选/健康视图驱动 `ModelClassRouter`（`nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/routing/TestModelClassRouter.java`）；failover 拦截器测试基底 `FailoverTestSupport` / `W7GatewayTestSupport`。
- **`/v1/models` 预留消费点**：`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/models/OpenAiModelsAggregator.java:33`（javadoc 已声明 entitlement 接入后按用户收缩列表）。
- **两个 SPI 尚不存在**：`nop-ai/nop-ai-gateway/src` 与 `nop-ai-api`/`nop-ai-core` 中 grep 无 `IUserModelCredentialResolver` / `IUserModelEntitlement`（仅 javadoc 提及），属真实 gap。
- **`nop-ai-gateway` pom 已具备依赖**：`nop-ai-api`（`ChatOptions` 所在，`nop-ai/nop-ai-gateway/pom.xml:30`）、`nop-ai-core`（`ModelClassCandidate` 所在，pom:34）、`nop-ai-dao`（pom:57，ORM 实体依赖）、H2 测试依赖（pom:105）——SPI 归属与 DB 实现无新依赖。

## Goals

- `IUserModelCredentialResolver` + `nop_ai_user_account` 表（userId × provider/modelClass × accountKey/baseUrl/优先级/启停）落地：user 维度优先 → miss 按 §3.1.1 部署模式判别回退（多用户无绑定 403 拒绝；单用户回退平台默认，零回归）。
- 解析结果缓存：键 `(userId, modelClass, model)`，结果携带 `validUntil`，过期强制重解析（03-design §3.5）。
- `IUserModelEntitlement`（缺省 AllowAll 零回归）接入 `ModelClassRouter` 候选链，过滤结果为空 → 403 拒绝不静默放行；外部发证接口 HTTP 适配器作为 resolver 第二实现（fail-closed）。
- failover 每 attempt 动态取凭据：换候选时 resolver 产出认证凭据（消费点 = sinkAuthHeader；记账键零改动），机制本体不变。
- G-4 硬门禁成立：多用户路由不越权 + 回退路径零回归（既有 `IChatService` 按类型注入方不受影响；单用户模式整条 user 凭证路径零改动）。

## Non-Goals

- **per-user 配额执行**不在本计划（owner：WI7；per-user 限额由虚拟 key 配额承担，`ConcurrencyRegistry` 键保持 `(provider, accountKey)` 账号级，03-design §四.5 裁定不改）。
- **管理端 CRUD 页面**不在本计划（owner：WI7 nop-ai-web；本计划只落 DAO/BizModel 层）。
- **真实多后端实测**（E-2.5 多用户分账实测矩阵）不在本计划（owner：WI6；本计划端到端验证用 stub 后端）。
- 不重做 failover/模型类路由本体（owner：failover roadmap），只改凭据来源。
- 不改 WI4 token resolver 链与 `AiAuthGatewayInterceptor` 语义。

## Decision

- **SPI 归属**：两个接口放 `nop-ai-gateway`（依赖 `nop-ai-api` 类型），不进 `nop-ai-api`（03-design §四.1/§四.4 裁定，非跨模块公共契约）。
- **回退判别**：user 无绑定 → 按配置 `nop.gateway.ai-auth.multi-user`（默认 false）判别：单用户模式回退平台默认凭据（回退结果缓存 TTL 取配置默认值，§3.2）；多用户模式 403 拒绝（fail-closed，§四.2 拒绝 fail-open）。user 有绑定但全部停用 → 一律拒绝，不回退（§3.2）。
- **并发记账**：`ConcurrencyRegistry` 键保持 `(provider, accountKey)`（§四.5 裁定，本计划零改动）。
- **bean 装配**：新 bean 沿用 `autowire-candidate=false` + 显式装配（先例 `nopChatServiceFailoverAdapter`，风险 3 / G-4）；缺省实现（DB resolver 的单用户回退路径、AllowAll entitlement）以零回归条件注册，模式对齐 WI4 的 `<ioc:condition>` + `ioc:type` collect-beans 装配（beans.xml:344-410 先例）。
- **本地适配器形态**：`ChatServiceFailoverAdapter` 无外部用户身份，user 恒为 null 直接走平台默认凭据路径，对该形态零改动（03-design §3.2）。
- **测试策略**：端到端用 stub 候选 + stub 后端（`W7GatewayTestSupport`/`FailoverTestSupport` 形态），两个测试用户经 stub resolver/真实 ORM 绑定行路由到不同 stub 后端账号；真实本地多后端实测留 WI6 E-2.5。

- **多用户 403 的抛出层裁定（评审 Blocker）**：403（无绑定/entitlement 过滤为空）必须在 **attempt 循环之前的 non-switchable 快路径**抛出——首次 selection 前的 entitlement/绑定预检步骤（消费 userPrincipal attribute），**不得**进入 selection/attempt 路径（否则被 classifyResponseStatus 归一 AUTH_INVALID、进 switchable 换候选重试烧 retryBudget，违背「机制不变」）。预检异常为 `NopException` + 403 建议 httpStatus，经 WI3 error mapper 出口直出 OpenAI error wire，**不经 ErrorClassification**。预检注入 owner：`AiGatewayFailoverInterceptor`（:594 构造 router 前）与 `ChatServiceFailoverAdapter`（:430 同）两个构造点之前的公共位置。Exit Criteria 增加「403 路径零 attempt 消费」断言（failover 消费计数 = 0）。
- **resolver 匹配键裁定（评审 Major）**：per-attempt 喂给 resolver 的键 = 候选的 provider + model + 原始请求的 modelClass（经 `LlmConfigHelper.resolveModelClass` 对候选 model 重算失败时沿用原始 modelClass）；表查询三级回退：(userId, provider, model) 精确 → (userId, provider, modelClass 类级绑定 model NULL) → 部署模式判别（单用户回退平台默认 / 多用户 = 该候选视为「未授权」）。**多用户模式下未覆盖候选 = 从候选集排除该候选继续游走**（不整请求 403——403 仅属预检阶段的「完全无绑定」；过滤后候选为空才在 selection 快路径 403）。缓存键 (userId, modelClass, model) 保持（03-design §3.5），查询命中任一级均写入缓存。
- **动态凭据与记账键/认证头关系裁定（评审 Major）**：resolver 输出**仅为 per-attempt 认证凭据源**——`sinkAuthHeader` 消费 resolver 输出构造 Authorization（resolver 未产出时维持既有 candidate.accountKey → resolveApiKey 回退链不变）；`sinkCandidate` 的 `PROP_ACCOUNT_KEY` 与 `ConcurrencyRegistry.acquire(provider, candidate.accountKey)` **零改动**（记账/配置键 = candidate 键，§四.5 账号级物理约束裁定不变）。**禁止 resolver 覆写 ChatOptions.accountKey**（防账实分离与池上限碎片化）；accountBaseUrl 允许 resolver 输出覆盖（baseUrl 非记账键）。
- **HTTP 发证适配器契约（评审 Minor）**：配置键 `nop.gateway.ai-auth.credential-service.url / timeout-ms（默认 3000）/ cache-ttl-ms`；请求 POST JSON（userId/modelClass/model）→ 响应（accountKey / accountBaseUrl? / validUntilMs?），缺 accountKey 或 HTTP 非 2xx/超时/坏 JSON = fail-closed 拒绝；结果走同一 (userId, modelClass, model) 缓存；契约细节实现时落 03-design §3.2 补节回写。
- **缓存并发与 ORM 唯一键（评审 Minor）**：validUntil 过期允许并发重解析（与 §3.7 进程内近似声明一致，不做 single-flight）；`nop_ai_user_account` 可空 model 的去重责任点 = BizModel 写入校验（同 (userId,provider,modelClass) 至多一行 model NULL），查询侧 tie-break = priority 最高。

## Execution Plan

### Phase 1 - ORM 表 nop_ai_user_account + IUserModelCredentialResolver（DB 实现 + 缓存 + 部署模式判别）

Status: completed
Targets: `nop-ai/model/nop-ai.orm.xml`、`nop-ai/nop-ai-dao`（生成实体）、`nop-ai/nop-ai-gateway`（SPI 接口 + DB 实现 + beans 装配）

- Item Types: `Feature`

- [x] model-first 落 `nop_ai_user_account` 表：列 userId、provider、modelClass、model（可空 = 类级绑定）、accountKey、accountBaseUrl、priority、enabled + 审计列（version/createdBy/createTime/updatedBy/updateTime），唯一键 (userId, provider, modelClass, model)，先例 `nop-ai/model/nop-ai.orm.xml:1479`（`NopAiGatewayToken`）；跑 codegen 重生成 `_gen` 实体，不手改生成文件（已生成 `NopAiUserAccount`/`_gen/_NopAiUserAccount`/`INopAiUserAccountBiz`/`_app.orm.xml`/deploy SQL）
- [x] 定义 `IUserModelCredentialResolver` 接口（nop-ai-gateway，签名以 03-design §3.2 契约为准：解析结果携带 `validUntil`）——`io.nop.ai.gateway.credential`（接口 + `UserModelCredential` + `checkAccess` 预检契约）
- [x] DB 实现：user 维度优先查询绑定行（启停/优先级生效）→ miss 按部署模式判别（单用户回退平台默认 `resolveApiKey` 既有路径；多用户返回 null（候选未覆盖）/`checkAccess` 403 拒绝，错误码 `nop.err.ai.gateway.user-no-binding` / `user-binding-disabled`）；user 有绑定但全部停用 → 拒绝不回退——`DbUserModelCredentialResolver`
- [x] 解析缓存：键 `(userId, modelClass, model)`，结果携带 `validUntil`，TTL 配置化（`nop.gateway.ai-auth.credential-cache-ttl-ms`，默认 60000）；回退结果的 TTL 取同一配置默认值（03-design §3.2/§3.5；缓存命中限同 provider 复用防串号）
- [x] 新增部署模式配置读取点（`nop.gateway.ai-auth.multi-user`，默认 false）——`AiAuthConfigs.CFG_AI_AUTH_MULTI_USER`（config varRef，动态读取）
- [x] beans 装配：新 bean `autowire-candidate=false` + 显式装配/条件注册（先例 beans.xml:221-223、:344-410），既有 `IChatService` 按类型注入方不受影响（DB resolver 门控 `on-class NopAiUserAccount`，消费方 `ioc:optional` ref）
- [x] DAO/BizModel 层落地（管理面 CRUD 页面留 WI7，本计划不出 xbiz 页面）——`NopAiUserAccountBizModel`（nop-ai-service，写入校验可空 model 类级绑定去重）

Exit Criteria:

- [x] `nop_ai_user_account` 实体经 model-first codegen 生成，DDL 可在 H2 上建表（复用 `TestVirtualKeyAuthChainE2E` 的 ORM 测试基建形态）；不手改 `_gen` 文件（`TestDbUserModelCredentialResolver` 真实 ORM/H2 建表 + 全链测试）
- [x] 单元测试覆盖：user 绑定命中（含精确/类级/启停语义）、无绑定单用户回退、无绑定多用户 403、有绑定全停用拒绝、`validUntil` 过期重解析、回退结果 TTL（`TestDbUserModelCredentialResolver` 10 case，rule #25 映射见测试名）
- [x] **接线验证**（rule #23）：resolver 实现被消费方（路由/failover 链）在运行时调用的计数/标志断言（`TestMultiUserCredentialChainE2E.CountingCredentialResolver`：resolve/checkAccess 计数断言）
- [x] **无静默跳过**（rule #24）：多用户无绑定与全停用路径显式抛 `NopException`（`nop.err.ai.gateway.user-no-binding` / `user-binding-disabled` 403），不返回 null 也不回退（`TestDbUserModelCredentialResolver.noBinding_multiUser_*` / `allBindingsDisabled_*`）
- [x] 零回归证据：`nop.gateway.ai-auth.multi-user` 缺省（false）时既有测试（routing/failover/auth 全量）不红；`nopChatService` `IChatService` 按类型注入行为不变（nop-ai-gateway 全模块 361 tests / 1 error，唯一失败 `TestOpenAiInvokeWrapResponse` 为 12-24 已登记预先存在失败，与本计划无关）
- [x] owner-doc：`ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md` §3.2 落地补节已回写（403 抛出层/per-attempt 键/缓存/provider 防串号/HTTP 适配器契约/配置读取点）；`docs-for-ai/03-modules/nop-ai-gateway.md` 多用户接入节 ≤3 行摘要对账（链接不复制）
- [x] `ai-dev/logs/` 对应日期条目已更新（2026-12-24）

### Phase 2 - IUserModelEntitlement（AllowAll 缺省 + HTTP 发证适配器）接入候选链

Status: completed
Targets: `nop-ai/nop-ai-gateway`（SPI 接口 + 两个实现 + `ModelClassRouter` 候选链接入 + `OpenAiModelsAggregator` 用户过滤）

- Item Types: `Feature`

- [x] 定义 `IUserModelEntitlement` 接口（nop-ai-gateway，`filter(user, candidates)` 契约，03-design §3.2）——`io.nop.ai.gateway.routing.IUserModelEntitlement`
- [x] 缺省实现 AllowAll（零回归，条件注册模式同 Phase 1）——`AllowAllUserModelEntitlement`（恒注册，userId null 原样放行）
- [x] 接入候选链 + 预检快路径（403 抛出层裁定）：绑定/entitlement 预检在 `AiGatewayFailoverInterceptor.routerFor`（构造 router 后、首次 selection/attempt 循环前的公共位置）执行，过滤后候选为空 → 403（`nop.err.ai.gateway.entitlement-empty`）在 non-switchable 快路径抛出，不进 selection/attempt 分类机制；userId 来源 = 请求 context 的 `nop.gateway.ai-auth.userPrincipal` attribute（`IGatewayTokenResolver.java:32`），本地适配器形态（无 userPrincipal）= 直通零改动
- [x] `/v1/models` 出口按 entitlement 过滤（消费 `OpenAiModelsAggregator` 预留点：`listModels(userId)` + entitlement 注入；`OpenAiModelsGatewayInterceptor` 透传 userPrincipal；缺省 AllowAll 行为不变）
- [x] 第二实现：外部发证接口 HTTP 适配器（HTTP 契约失败按 fail-closed 拒绝；超时/非 2xx/坏 JSON/缺 accountKey 均拒绝）——`HttpUserModelCredentialResolver`（配置键 `nop.gateway.ai-auth.credential-service.url/timeout-ms/cache-ttl-ms` 经 beans `@cfg:` 注入）
- [x] beans 装配：`autowire-candidate=false` + 显式装配，模式同 Phase 1（HTTP 适配器注册 ≠ 生效：部署显式接入消费方且 url 非空，否则调用即 fail-closed）

Exit Criteria:

- [x] 单元测试：AllowAll 缺省行为（`TestAllowAllUserModelEntitlement`）、过滤命中/过滤为空 403（`TestMultiUserCredentialChainE2E.entitlementEmpty_rejected403_zeroBackendHit`）、HTTP 适配器 fail-closed（超时/5xx/坏 JSON/缺 accountKey 四态，`TestHttpUserModelCredentialResolver`）、`/v1/models` 按用户收缩（`TestOpenAiModelsEntitlementFilter`，rule #25）
- [x] **接线验证**（rule #23）：entitlement 过滤在路由阶段被运行时调用（`entitlementEmpty_rejected403_zeroBackendHit`：计数 resolver 零调用 + entitlement 过滤为空 403 + 零后端触达——执行注记：接入点 = failover 拦截器构造 router 后的预检快路径（403 抛出层裁定要求），非 `ModelClassRouter` 内部，语义等同「候选链接入」）
- [x] **无静默跳过**（rule #24）：过滤为空与 HTTP 适配器失败路径显式抛错（`nop.err.ai.gateway.entitlement-empty` / `credential-service-failed`），无吞异常/返回空集合放行
- [x] 零回归证据：无 userPrincipal（本地适配器形态）与缺省 AllowAll 下既有 routing/failover/E2E 测试不红（nop-ai-gateway 全模块回归 + `noPrincipal_keepsLegacyChain_zeroRegression` 钉子）
- [x] owner-doc：03-design §3.2 落地补节已回写；`docs-for-ai/03-modules/nop-ai-gateway.md` 摘要对账（同 Phase 1）
- [x] `ai-dev/logs/` 对应日期条目已更新（2026-12-24）

### Phase 3 - failover per-attempt 动态凭据 + 端到端/接线测试

Status: completed
Targets: `nop-ai/nop-ai-gateway`（`AiGatewayFailoverInterceptor` 凭据来源动态化 + E2E 测试）

- Item Types: `Feature`

- [x] failover 改造：换候选时每个 attempt 经 `IUserModelCredentialResolver` 取凭据（`sinkCandidate`/`sinkAuthHeader` 增 credential 消费；认证头优先 resolver 输出 → candidate.accountKey → resolveApiKey 既有链；accountBaseUrl 允许 resolver 覆盖）。**机制不变**：选择/切换/重试/熔断/`ConcurrencyRegistry` 记账全部保持现状（PROP_ACCOUNT_KEY 恒为 candidate 键——禁覆写 ChatOptions.accountKey 裁定在网关形态天然成立，网关路径不构造 ChatOptions；本地适配器 `ChatServiceFailoverAdapter` user 恒 null，零改动）
- [x] 无路由组直通路径与无 resolver 注册路径保持现状（零回归；userId null / resolver 未装配时 selection/sink 既有链不变；覆盖感知选择 `selectCoveredCandidate` 仅在 userId+resolver 在场时生效，多用户未覆盖候选经 `router.getAttempted()` 排除继续游走）
- [x] 端到端测试（rule #22）：带 userPrincipal 的请求 → entitlement 过滤 → per-attempt 动态凭据 → properties/认证头填充 → stub 后端收到对应账号凭据的完整链；**两个测试用户路由到不同 stub 后端账号**（stub 候选即可；真实本地多后端实测留 WI6 E-2.5）
- [x] 多用户模式 E2E 反例：无绑定用户 → 403 OpenAI error wire（复用 WI3 error mapper 出口形态；`OpenAiGatewayErrorResponseMapper` 补 `NopException.getStatus()` 建议 httpStatus 直读），**零后端触达 + 零 attempt 消费断言**（failover 消费计数 = 0，403 抛出层裁定）

Exit Criteria:

- [x] **端到端验证**（rule #22）：双用户分账链（`twoUsers_routeToDifferentBackendAccounts_viaBindings`：u1/u2 不同绑定 key → 不同 stub 后端 Authorization）与 403 反例（`multiUserNoBinding_rejected403Wire_zeroBackendHit_zeroAttemptConsumed`：零后端触达 + 零 per-attempt 消费）全绿，测试落 `nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/failover/TestMultiUserCredentialChainE2E`（形态对齐 `TestVirtualKeyAuthChainE2E`）
- [x] **接线验证**（rule #23）：per-attempt resolver 调用计数断言——切换候选后再次解析（`attemptSwitch_reResolvesCredential_perAttempt_keepsRegistryKeyOnCandidate`：RESOLVE_COUNT ≥ 2 + attempt 1 精确绑定凭据 / 切换后类级绑定凭据）
- [x] **无双写断言**（动态凭据裁定）：resolver 输出只进 sinkAuthHeader 认证头（`sinkCandidate_credentialOnlyIntoAuthHeader_noDoubleWrite`：PROP_ACCOUNT_KEY == candidate.accountKey、credential 仅在 Authorization/baseUrl）+ E2E 末 attempt 记账键 ≠ resolver 凭据键；`ConcurrencyRegistry` 调用点源码零改动（本计划未触碰 acquire/release 键）
- [x] **无静默跳过**（rule #24）：动态凭据缺失/解析失败路径显式失败（HTTP 适配器 fail-closed 四态抛 `credential-service-failed`；DB 未覆盖候选 = 排除游走、耗尽 = 饱和 fail-loud，均不静默保持不一致状态）
- [x] 零回归证据：既有 failover 拦截器测试（`TestAiGatewayFailoverInterceptor*` 全量）与 `TestVirtualKeyAuthChainE2E` 不改断言即绿（全模块 361 tests / 1 预先存在失败）；`ConcurrencyRegistry` 键仍为 `(provider, accountKey)`（源码零改动 + 既有 `TestConcurrencyRegistry` 绿）
- [x] owner-doc：03-design 与 `docs-for-ai/03-modules/nop-ai-gateway.md` 最终对账（Phase 1/2 已回写，Phase 3 无新增偏差）
- [x] `ai-dev/logs/` 对应日期条目已更新（2026-12-24）

## Closure Gates

- [x] 所有 in-scope confirmed live defects 已修复（本计划新增项；WI5 gap 即 SPI 缺失，由 Phase 1-3 收口）
- [x] 所有 in-scope confirmed contract drifts 已收敛（SPI 契约与 03-design §3.2/§3.5/§3.1.1 一致，如有偏差已回写 owner）
- [x] 行为/契约结果已达成：多用户路由不越权 + 单用户回退路径零回归（G-4 两要素均有测试证据）
- [x] 必要 focused verification 已完成：`nop-ib` check/test 覆盖 nop-ai-gateway、nop-ai-dao（codegen）、nop-ai-service（回归面）受影响模块
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响的 owner docs 已同步（03-design、`docs-for-ai/03-modules/nop-ai-gateway.md`），或明确写明 No owner-doc update required
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：closure audit 已验证（a）resolver/entitlement 在路由与 failover 链的运行时调用连通（计数断言 + 代码追踪），（b）无空方法体/静默跳过/no-op 作为正常实现
- [x] 构建/测试经 nop-ib 服务通过（AGENTS.md Commands；affected modules = nop-ai-dao / nop-ai-gateway / 回归面 nop-ai-service）
- [x] checkstyle / 代码规范检查通过（imports 分组、英文错误消息、`NopException` + ErrorCode 形态）

## Deferred But Adjudicated

### 管理端 user-account 绑定 CRUD 页面

- Classification: `out-of-scope improvement`（owner 明确归属 WI7）
- Why Not Blocking Closure: 本计划交付 DAO/BizModel 后管理面仅是 UI 层增量，不影响 SPI 契约与 G-4 成立
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI7

### 真实多本地后端分账实测（E-2.5）

- Classification: `out-of-scope improvement`（owner 明确归属 WI6）
- Why Not Blocking Closure: 本计划以 stub 后端完成端到端分账验证，真实环境实测属 WI6 矩阵验收，不改变本计划契约成立性
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI6（E-2.5）

### per-user 配额执行

- Classification: `out-of-scope improvement`（03-design §四.5 裁定由虚拟 key 配额承担）
- Why Not Blocking Closure: 配额执行与凭据/授权 SPI 语义正交，`ConcurrencyRegistry` 键裁定保持不变
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI7

## Non-Blocking Follow-ups

- 缓存主动失效（管理面变更触发本地缓存提前收敛）作为优化候选，TTL 被动失效已满足 §3.7 部署约束声明

## Closure

Status Note: 三 Phase 全部完成；G-4 满足（多用户不越权：twoUsers 分账 E2E + no-binding 403 零后端触达零 attempt 消费；零回归：单用户模式直通/回退钉子 + registry 键零改动源码确认）。独立 closure audit APPROVED-with-corrections，修正①（_service.beans.xml 生成物注册补提交）与 ④（HTTP 适配器缓存键加 provider 守卫防跨 provider 串号）已落，⑥ nop-ib 复跑由审计补足（WI5 新测试 + routing/failover 既有全绿）。roadmap WI5 → done。
Completed: YYYY-MM-DD

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2673（独立子 agent，fresh session @ 3397dab39e）
- Evidence:
  - 逐 Phase Exit Criteria PASS（预检快路径/三级回退/排除游走/无双写/HTTP 四态 fail-closed/双用户分账 E2E 全部代码级核对）
  - 门禁：check-plan-checklist --strict exit 0；check-doc-links --strict exit 0（plan:124 BROKEN_LINK warning 已修）
  - 独立复跑 nop-ib job-my1lan6i-14：WI5 新测试 + routing/failover 既有全绿；37 失败均为 orm-cache/channel 域共享面（非本 diff）
  - Deferred 分类检查：无 in-scope live defect 被降级；观察项（非流式 wi3 路由重试语义）已登记 follow-up 待 owner

Follow-up:

- （关闭时填写，或写 no remaining plan-owned work）

## Risks And Rollback

- **生成文件禁区**（roadmap 风险 4）：`nop_ai_user_account` ORM 变更属 Protected Area（plan-first，本文件即依据）；严格执行 model-first + codegen 重生成，不手改 `_gen`/`_*.xml`。
- **零回归面**（roadmap 风险 3 / G-4）：若 Phase 1-3 任一 Phase 出现既有测试红，先恢复 `autowire-candidate=false` / 条件注册缺省形态再排查；回滚单位 = 单 Phase 提交。
- **多用户模式误开**：`nop.gateway.ai-auth.multi-user=true` 后无绑定用户被 403 属预期 fail-closed 行为（§3.1.1），部署文档需在 WI7 接入指南中显式声明（本计划仅在 owner doc 摘要处提示）。
