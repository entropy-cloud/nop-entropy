# nop-ai-gateway — AI 网关：LLM failover + channel 消息网关 + 扫码登录编排

## 功能概览

`nop-ai-gateway` 提供 **AI 网关能力**：AI 请求的格式转换（`AiDialectBackendMessageConverter`）、网关形态的路由拦截，以及 **透明账号切换（account failover）**——访问 AI 后端失败时（限额/限流 429、连接中断/超时、余额不足 402、key 失效 401）自动切换到下一个可用账号（可同时切换模型与协议风格），对前端透明。

透明切换（failover）能力是 W1-W8 生产化收口后的完整能力，包含：

- **两种部署形态共享同一套能力**：nop-gateway 独立网关（拦截器链形态）与本地 `IChatService` 适配器（伪装本机接口形态）。账号链/熔断/错误分类/并发限流/模型类路由/选择策略/指标全部复用同一套机制。
- **主动 + 被动触发**：请求发出前检查账号并发上限（`concurrencyLimit`）；失败后按错误分类决定切换/重试/失败。
- **流式 failover**：首段缓冲窗口（前 N 元素 / T 毫秒）内失败 → 从头重订阅到新账号；已转发数据后失败 → 断流报错（无法保证透明）。
- **模型类路由组 + 动态选择策略**：模型按"级别/类"组织，类内候选集按可插拔策略选择（默认健康度 + 并发感知 + 声明序；可选规则策略）。
- **可观测性指标**：micrometer 指标族 `nop.ai.gateway.failover.*`。

> 需求规格（权威）：设计文档 02-account-failover-requirement.md（§3 行为契约、§3.6 指标契约）——位于 ai-dev/design/nop-ai-gateway/ 目录（platform-dev 文档，非 docs-for-ai 路由）。

## 模块实际承载能力

`nop-ai-gateway` 实际承载 **三块能力**（每块可独立使用；failover 是历史主线，channel 消息网关与扫码登录编排为 W1-W6 生产化落地的另外两块）：

| 能力块 | 说明 | 章节 |
|--------|------|------|
| LLM failover 网关 | 路由格式转换 + 透明账号切换（两种形态 + 流式重订阅 + 并发限流 + 模型类路由 + 选择策略 + 指标） | 下文「两种部署形态」起 |
| Channel 消息网关 | 外部消息渠道（Feishu 等）↔ agent 引擎双向桥接 + 业务消息层 + 会话映射持久化 | [Channel 消息网关](#channel-消息网关) |
| 扫码登录编排 | 渠道扫码登录四步编排（provider 解析 → 绑定反查 → 会话引导 → accessCode 签发），暴露 GraphQL/REST 端点 | [扫码登录编排](#扫码登录编排) |

引入 channel/login 两块时的连带依赖清单见 [连带依赖清单](#连带依赖清单)。

## Channel 消息网关

外部消息渠道（Feishu、DingTalk、WeCom、Webhook 等）↔ agent 引擎的双向桥接（W1/W2/W5；设计文档 nop-ai-agent-channel-connector.md 位于 ai-dev/design/nop-ai-agent/ 目录，platform-dev 文档）。分为三层：

- **传输层（transport）**：`IChannelConnector`（`io.nop.ai.gateway.channel.IChannelConnector`）——渠道协议 ↔ agent 引擎桥接抽象：入站用户消息转发到 `IAgentEngine.sendMessage`，agent 响应经引擎事件流回发；新增渠道只需实现该接口并注册 bean（引擎零改动）。具体连接器：`FeishuConnector`（`io.nop.ai.gateway.channel.feishu.FeishuConnector`，Feishu 流式消息 → agent：群聊 @bot 触发 + 私聊直达；@bot 判定为 bot open_id 精确匹配，M6-P1 round-2 收严）。连接器生命周期由 `ChannelConnectorManager`（`io.nop.ai.gateway.channel.ChannelConnectorManager`）统一管理——按类型自动收集全部 `IChannelConnector` bean 后 start/stop。
- **会话映射**：`ChannelSessionStoreImpl`（`io.nop.ai.gateway.channel.ChannelSessionStoreImpl`，`IChannelSessionStore` 默认实现）——`NopAiChannelSession` ORM 实体（nop-ai-dao）持久化 userId ↔ channelType ↔ channelUserId ↔ sessionId 映射。
- **业务消息层（usage layer）**：`ChannelMessageServiceImpl`（`io.nop.ai.gateway.channel.ChannelMessageServiceImpl`，`IChannelMessageService`，bean `nopChannelMessageService` 为默认实现）——出站 `sendToUser(userId, OutboundChannelMessage)` 经 `UserChannelResolver`（部署侧提供，`ioc:optional`；无装配时返回 NO_BINDING）解析渠道绑定后分发出站消息；入站经 `subscribeInbound`/消息总线扇出（mode 2 经 `nopLocalMessageService` 可选装配，未部署时 mode 1 直连扇出）。

装配入口（`ai-gateway-defaults.beans.xml`，经 `/nop/autoconfig/nop-ai-gateway.beans` 模块自动装配，与 nop-ai-agent/core/tools/toolkit 同机制）：`nopChannelConnectorManager`、`nopChannelSessionStore`、`nopFeishuConnector`、`nopChannelMessageService`（`ioc:default=true`）。

## 扫码登录编排

渠道扫码登录回调端点（W4，`@BizModel("ChannelLoginApi")`，`@Auth(publicAccess=true)`）：GraphQL `ChannelLoginApi__loginByScan` / REST `/r/ChannelLoginApi__loginByScan`。

- **编排**：`ChannelLoginScanProcessor`（`io.nop.ai.gateway.login.ChannelLoginScanProcessor`）四步——provider 解析 → 绑定反查（`IChannelBindService`，nop-auth-api）→ 会话引导（`ISessionBootstrap`）→ accessCode 签发（`IAuthTokenProvider`，nop-biz-auth-core）+ MFA 适配；错误码容器 `NopAiGatewayErrors`（`io.nop.ai.gateway.login.NopAiGatewayErrors`，ID 为 `nop.err.ai.channel-login.*`）。
- **装配**：`io.nop.ai.gateway.login.ChannelLoginApiBizModel`（`ai-gateway-defaults.beans.xml`，FQCN id + `ioc:type="@bean:id"`）；`IChannelBindProvider` 实现按类型 collect-beans 自动收集（无提供者时 `loginByScan` 首次调用显式失败，不静默）。
- **暴露**：BizModel 薄入口 + Processor 承载编排（审计 AI-7 拆分）。

## 多用户接入（WI4-WI7 已落地）

外部 agent 以「网关 URL + token」接入：token 为虚拟 key 或 Keycloak JWT，网关解析用户后按 (user, model) 换取真实凭据并过滤授权后端。三个 SPI（token 解析 / user 凭据解析 / 候选过滤）与失败语义、拦截器挂载链、Responses 语义子集、部署约束——设计文档 03-multi-user-access-design.md（位于 ai-dev/design/nop-ai-gateway/ 目录，platform-dev 文档，非 docs-for-ai 路由）为权威来源。三家 agent（opencode/dsh/zcode）接入配置样例见 [nop-ai-gateway-agent-onboarding.md](nop-ai-gateway-agent-onboarding.md)。

token resolver 链已落地（plan 2672 WI4）：`IGatewayTokenResolver` 下沉 nop-gateway，`nopAiAuthGatewayInterceptor` 按注册序尝试；部署配置面 `nop.gateway.ai-auth.multi-user` / `nop.gateway.ai-auth.token-table.enabled` / `nop.gateway.ai-auth.valid-keys` 与 JWT（`nop.gateway.ai-auth.jwt.*`）——契约以 03-multi-user-access-design.md 为准。

user 凭据/候选过滤 SPI 已落地（plan 2673 WI5）：`IUserModelCredentialResolver`（DB 表 `nop_ai_user_account` 主实现 + 外部发证接口 HTTP 适配器，配置 `nop.gateway.ai-auth.credential-service.*`）与 `IUserModelEntitlement`（缺省 AllowAll），消费点 = failover 拦截器预检快路径（403 fail-closed）与 per-attempt 认证头下沉、`/v1/models` 用户收缩——契约以 03-multi-user-access-design.md 为准。

### 用量记账与配额执行（plan 2675 WI7）

- **记账**：每次成功请求（含流式）由 `UsageQuotaManager`（bean `nopAiUsageQuotaManager`，failover 拦截器 recordSuccess 同位出口消费）按 (userId, backend accountKey, model, 窗口起始) UPSERT 聚合表 `nop_ai_usage_aggregate`——tokens 累计（prompt/completion/total）+ 请求计数；逐请求明细不走 DB（审计走日志面）。流式终端 usage 帧经 `stream_options.include_usage` 捕获；usage 缺失按 0 记（请求计数仍 +1）。DB 写失败 log-and-continue（不影响响应）。
- **配额执行**：虚拟 key 的 `quotaLimit` 在 auth 解析后、failover attempt 循环前的快路径判定（零 attempt 消费）。计量单位 = totalTokens；窗口 = 固定栅格窗（`nop.gateway.ai-auth.quota.window-ms`，缺省 3600000 = 1h，起点对齐 epoch，跨窗自然重置）；进程内计数器惰性初始化自聚合表，预检不逐请求读 DB。超限 → 429 + OpenAI error wire `type=insufficient_quota, code=insufficient_quota`（专用错误码 `nop.err.ai.gateway.quota-exceeded`）。`quotaLimit=null = 不限`（零回归）；无 userPrincipal（本地适配器/直通形态）预检直通。
- **多实例近似性**（03-design §3.7）：配额计数为进程内近似值，不实现集中化共享存储；重启窗口内未落库增量会丢。JWT 形态无配额载体（quotaLimit 是虚拟 key 表字段），其限额不在本图。

### /v1/responses 入口（OpenAI Responses API wire，plan 2690 R1）

- deployment gateway.xml 声明 `<route id="..." backendMessageConverter="RESPONSES_ENTRY" wrapResponse="true" unwrapResponse="true">` + `<match path="/v1/responses" httpMethod="POST"/>` 即获得入口；`/v1/**` 拦截器链零改动继承（auth / 双闸 / 记账 / 错误 wire）。converter bean `nopBackendMessageConverter_RESPONSES_ENTRY`（`ResponsesEntryBackendMessageConverter`，frontendLlm=responses + delegate AI_DIALECT）；failover 接管形态需为拦截器注入 frontendLlm=responses 的 converter（部署配置面）。错误 mapper bean 照 `nopGatewayErrorResponseMapper_<routeId>` 约定注册。
- R1 组合承诺：仅 backend apiStyle=responses 近透传（`store=false` 无状态）；backend≠responses 时 converter 显式 fail-loud `nop.err.ai.gateway.responses-backend-unsupported`（400 error wire），无静默转译（design 05 D3；R2 转译/R3 多模态为演进项）。
- usage 记账：`UsageQuotaManager.extractUsageTotals` 双形态归一（chat 顶层 usage/prompt_tokens 优先；responses `response.usage` 嵌套 + `input_tokens/output_tokens` 兜底，total 缺失求和）——流式 `response.completed` 终帧与非流式共用收口；SSE 出口 data-only（无 `event:` 行再生，String 透传快径除外）。
- 多用户凭据覆盖（resolver 装配形态）下 `/v1/responses` 候选覆盖语义与 `/v1/chat/completions` 一致；回归 `TestResponsesEntryGateway`。

### 成本维度（分时段计价 + 预算感知选路，plans 2682-2688）

**权威来源（SSOT）**：架构决策、配置键完整表（D10）、指标名称完整表（D9）、slot 语义（D3）、双闸序（D4）——以 nop-ai-gateway 设计文档 04（cost-aware pricing and selection design；platform-dev design，位于设计文档目录，非 docs-for-ai 路由，惯例同上「多用户接入」节 03-design）为准，本节只写使用要点，不复制表。

- **总开关**：`nop.ai.gateway.cost.enabled`，缺省 `false` = 全链直通零回归（价格表不读、钱包不闸不入账、聚合列 `cost_credit` 不写、无 `nop.ai.gateway.cost.*` 指标、策略面无成本视图——plan 2689 B1 Fix 后含 `record` 持久面逐位）。
- **三配置态**（enabled=true）：无价格表 = 计价缺失透明直通（不构成不可用）；有价格表无钱包 = 价格排序生效、预算维度透明；全配（价格表 + 钱包）= 双闸（token 配额闸 → 钱包信用闸）+ 钱包 day/month 结算。
- **quotaUnit 双计量**：虚拟 key 列 `quota_unit`（`token`（缺省/null 回退全局键 `nop.ai.gateway.cost.quota-unit`）| `credit`）——credit 模式下 `quotaLimit` 语义 = credit 上限，窗口计数累加聚合列 `cost_credit`（缺价按 0 记，漏拒不误拒）。
- **429 wire**：钱包信用超限错误码 `nop.err.ai.gateway.credit-exceeded`（定义于 `NopAiGatewayErrors`） 与 token 配额闸 `nop.err.ai.gateway.quota-exceeded` 同出 `429 + insufficient_quota` wire（含流式首字节前 fallback 分支）；precheck 钱包闸在请求入口生效（流式零上游触达）。
- **指标族**：`nop.ai.gateway.cost.*`（request.credit / selection.skipped-budget 等，enabled=false 无 meter）——名称/维度/语义以 design 04 D9 为准。
- **管理页入口**（nop-ai-web，AMIS）：钱包 CRUD `/nop/ai/pages/NopAiQuotaWallet/`（main/picker/balance；手工建行仅 `periodType=fixed`，day/month 行由记账 UPSERT 生成，管理面只补 `creditLimit`）、余额查询 `balance.page.yaml`（`NopAiQuotaWallet__queryBalance`，写入校验 `NopAiQuotaWalletBizModel`：手工建行仅 fixed / periodStart·periodType 不可变 / creditUsed 不可直写；DB 行为准、进程内计数近似）、价格表只读校验页 `/nop/ai/pages/AiPricingAdmin/main.page.yaml`（`AiPricingAdmin__listPricing`，bean `nopAiPricingAdminBizModel`，校验唯一来源 = PricingConfigHelper 加载时 fail-fast）。
- **部署**：成本相关 schema（`nop_ai_usage_aggregate.cost_credit` 列、`nop_ai_quota_wallet` 表、`nop_ai_gateway_token.quota_unit` 列）属首版落地，建表语句已含于 `nop-ai/deploy/sql/{mysql,oracle,postgresql}/_create_nop-ai.sql`，**无增量升级脚本**；存量库升级时用 `_create` 中对应表/列定义对照补齐。

### 请求审计日志（plan 2675 WI7 Phase 2）

`AiAuditGatewayInterceptor`（bean `nopAiAuditGatewayInterceptor`，部署须在 gateway.xml 显式挂载，auth 之后）：每请求一条结构化日志（logger `nop.ai.gateway.audit`），字段 = userId / model / backend accountKey(masked) / tokenHash(masked) / 结果（状态码或 error 类名）/ 耗时 ms / 用量摘要（prompt/completion/total）。脱敏纪律：token / 真实 apiKey / Authorization 头绝不落日志（maskKey 语义：前 4 位 + 长度）；身份缺失（userPrincipal null）显式记 null 不跳过审计。

### 管理面（nop-ai-web，plan 2675 WI7 Phase 3）

- 虚拟 key 自助生成：`NopAiGatewayToken__generateToken`（AMIS 页 `/nop/ai/pages/NopAiGatewayToken/generate.page.yaml`）——入参 scope/quotaLimit/expireTime，明文仅创建响应返回一次（03-design §3.3），库中只存 `GatewayTokenHashes` 同算法 SHA-256 hash（生成的 key 必能过 auth 查表）；归属用户 = 当前上下文身份（缺失显式拒绝）。
- user-account 绑定 CRUD：`NopAiUserAccount` 既有列表/详情页（类级绑定去重由 `NopAiUserAccountBizModel` save 校验承担）。
- 用量报表：`NopAiUsageAggregate` 列表页（codegen 生成，按 userId/accountKey/model/窗口过滤）+ 汇总页 `/nop/ai/pages/NopAiUsageAggregate/report.page.yaml`（`NopAiUsageAggregate__report` 汇总查询）。

## 连带依赖清单

引入 channel/login 能力时随 nop-ai-gateway 一并引入的依赖（均为 compile scope，除非标注可选）：

| 能力块 | 依赖 | 说明 |
|--------|------|------|
| 公共 | `nop-gateway` / `nop-ai-api` / `nop-ai-core` | 网关拦截器形态 / `IChatService` / 消息契约 |
| channel | `nop-ai-agent` | `ChannelConnectorContext` 携带 `IAgentEngine`/`IAgentEventPublisher`（无反向依赖边） |
| channel | `nop-ai-dao` | `ChannelSessionStoreImpl` 读 `NopAiChannelSession`（ORM 实体） |
| channel | `nop-integration-api` | `IChannelMessageService`/`OutboundChannelMessage`/`ChannelTypeCodes` |
| channel | `nop-integration-feishu` | `FeishuConnector` 消费 `FeishuClient`/`FeishuCredentials`（仅 Feishu 渠道需要） |
| channel（部署可选） | `nop-auth-service` | 生产 `UserChannelResolverImpl`（部署侧引入，`ioc:optional` 装配） |
| channel（部署可选） | `nop-message-core`/`nop-message-kafka`/`nop-message-pulsar` | 入站 mode-2 消息总线（`ioc:optional`；未部署走 mode 1 直连扇出） |
| login | `nop-biz-auth-core` | `IAuthTokenProvider`/`ISessionBootstrap`/`IUserContextCache` |
| login | `nop-auth-api` | `IChannelBindService`/`ChannelBindingInfo` |
| login（部署可选） | 各渠道 `IChannelBindProvider` 实现 | `ChannelLoginApiBizModel` 按类型 collect-beans 收集（部署侧提供） |

> 仅使用 failover 能力的部署仍可按旧路径只引 nop-ai-gateway 本体；但模块坐标本身已连带 `nop-ai-dao`/`nop-auth-api`/`nop-integration-feishu`（compile scope），引入前请核对上表。

## 两种部署形态

| 形态 | 载体 | 适用场景 |
|------|------|---------|
| 形态 A：网关拦截器 | `AiGatewayFailoverInterceptor`（`IGatewayInterceptor`）+ nop-gateway 缓冲层（`BufferedStreamingPublisher`） | 已有/需要 nop-gateway 独立网关，走拦截器链处理 HTTP 请求 |
| 形态 B：本地适配器 | `ChatServiceFailoverAdapter`（`IChatService` 实现，包装 `nopChatService`） | 无真实网关，业务代码直接调用 `IChatService` |

两种形态共享进程级单例 bean：`nopFailoverCircuitBreaker`（`ThresholdBreaker`，熔断三态 + 冷却 + 探活，粒度 `provider:model`）与 `nopFailoverConcurrencyRegistry`（每账号进程内并发计数）。两形态的熔断/并发状态互相累计（同一进程共享）。

**复用优先**：账号链 `<accounts>`、熔断、双源错误分类、凭证链（`accountKey > credentialId > resolveApiKey`）全部复用 nop-ai-core 既有机制，failover 只新增缺口（流式重订阅、两种形态、并发限流、模型类路由、动态选择、指标）。

## 形态 B：本地 `IChatService` 适配器

bean 已在 `nop-ai-gateway` 的 `ai-gateway-defaults.beans.xml` 注册（经 `/nop/autoconfig/nop-ai-gateway.beans` 模块自动装配），无需额外注册：

```xml
<!-- ai-gateway-defaults.beans.xml（模块内置，无需手写） -->
<bean id="nopChatServiceFailoverAdapter"
      class="io.nop.ai.gateway.failover.ChatServiceFailoverAdapter"
      ioc:type="io.nop.ai.api.chat.IChatService">
    <property name="delegate"><ref bean="nopChatService"/></property>
    <property name="breaker"><ref bean="nopFailoverCircuitBreaker"/></property>
    <property name="registry"><ref bean="nopFailoverConcurrencyRegistry"/></property>
    <property name="metrics"><ref bean="nopAiFailoverMetrics"/></property>
    <!-- strategy 省略 = null = DefaultSelectionStrategy；需规则策略时注入 nopAiRuleBasedSelectionStrategy -->
    <property name="bufferSize"  value="@cfg:nop.ai.gateway.failover.buffer-size|10"/>
    <property name="bufferTimeMs" value="@cfg:nop.ai.gateway.failover.buffer-time-ms|1000"/>
    <property name="retryBudget" value="@cfg:nop.ai.gateway.failover.retry-budget|2"/>
</bean>
```

**部署启用方式（W6 D4 裁定）**：`nopChatServiceFailoverAdapter` 是**非默认** bean——`ioc:default` 仍保留在 nop-ai-core 的 `nopChatService` 上，既有 by-type `IChatService` 消费者（如 nop-wf-ai `WfAiHelper`）保持零回归。**部署方需显式把注入目标切换到 `nopChatServiceFailoverAdapter`**（如在自己 app 的 beans.xml 中把 `IChatService` 类型的注入点 ref 到该 bean id），适配器不会自动覆盖默认注入。

**配置键**：

| 配置键 | 默认值 | 语义 |
|--------|--------|------|
| `nop.ai.gateway.failover.buffer-size` | `10` | 流式首段缓冲窗口元素数 N（>=1；先到者越窗） |
| `nop.ai.gateway.failover.buffer-time-ms` | `1000` | 流式首段缓冲窗口时长 T 毫秒（先到者越窗） |
| `nop.ai.gateway.failover.retry-budget` | `2` | 重试预算（初始 attempt 之后最多重试/重订阅次数）；总延迟上限默认不设（仅次数预算） |

## 形态 A：nop-gateway 拦截器

### bean 注册

```xml
<!-- ai-gateway-defaults.beans.xml（模块内置，无需手写） -->
<bean id="nopAiGatewayFailoverInterceptor"
      class="io.nop.ai.gateway.failover.AiGatewayFailoverInterceptor"
      ioc:type="io.nop.gateway.core.interceptor.IGatewayInterceptor">
    <property name="breaker"><ref bean="nopFailoverCircuitBreaker"/></property>
    <property name="registry"><ref bean="nopFailoverConcurrencyRegistry"/></property>
    <property name="converter"><ref bean="nopBackendMessageConverter_AI_DIALECT"/></property>
    <property name="metrics"><ref bean="nopAiFailoverMetrics"/></property>
    <property name="retryBudget" value="@cfg:nop.ai.gateway.failover.retry-budget|2"/>
    <property name="primaryProvider" value="@cfg:nop.ai.gateway.failover.primary-provider|"/>
</bean>
```

### 挂载契约（M-7）：bean 注册 ≠ 挂载

**仅在 beans.xml 注册 bean 不会让任何路由生效**。部署必须在自己的 `gateway.xml` 中把拦截器 bean **引用到路由拦截器链**（`GatewayInterceptorModel.getOrCreateInterceptor` 按 bean 名解析）：

```xml
<gateway x:schema="/nop/schema/gateway.xdef" xmlns:x="/nop/schema/xdsl.xdef">
    <interceptors>
        <interceptor id="ai-failover" bean="nopAiGatewayFailoverInterceptor">
            <match path="/{*path}"/>
        </interceptor>
    </interceptors>
    <routes>
        <route id="chat-stream" unwrapResponse="false">
            <match path="/chat/stream" httpMethod="POST"/>
            <invoke url="${'https://llm.example.com' + '/v1/chat/completions'}"/>
            <streaming enabled="true" contentType="text/event-stream"
                       bufferEnabled="true" bufferSize="10" bufferTimeMs="1000"/>
        </route>
    </routes>
</gateway>
```

流式 failover 路由前置条件：

- **F1**：流式路由不得配置 `requestMapping`/`onRequest` xpl（请求实例一致性）。
- **B-18**：流式路由不得配置会吞错的 route 级 `onError`（错误必须透传到拦截器链）。

### 缓冲窗口（gateway.xdef `streaming`）

| 属性 | 默认值 | 语义 |
|------|--------|------|
| `streaming.enabled` | — | 流式开关（非流式路由不需要缓冲配置） |
| `streaming.bufferEnabled` | `false` | 首段缓冲开关；缺省 false = 既有零缓冲直通（零回归）。**注意：缓冲关闭不解除 failover 接线**——生命周期计数/重订阅仍生效（计数与缓冲解耦） |
| `streaming.bufferSize` | `10` | 首段缓冲窗口元素数 N（>=1；先到者越窗） |
| `streaming.bufferTimeMs` | `1000` | 首段缓冲窗口时长 T 毫秒（先到者越窗） |

窗口内（尚未向客户端转发任何数据）失败 → 分类 → 切换/重订阅；窗口外（已转发）失败 → 断流报错（无法保证透明）。

### 配置键

| 配置键 | 默认值 | 语义 |
|--------|--------|------|
| `nop.ai.gateway.failover.retry-budget` | `2` | 重试预算（初始之后最多重订阅/重发次数） |
| `nop.ai.gateway.failover.primary-provider` | 空（回退 `nop.ai.service.default-llm`） | provider 链扩展的 primary 键 |

## 模型类与账号配置

### 模型类路由组（`model-class.xdef`）

模型按"级别/类"组织：每个模型类 = 逻辑路由组 + 候选集（备选模型 + 账号组合）。请求携带的 model 归属某类后，在该类候选集内游走。**opt-in**：配置文件 `_default.model-class.xml`（VFS 路径 nop/ai/llm/ 下，见 `model-class.xdef` 注释）；缺省（无文件）= 无路由组 = 零回归（沿用既有单 provider 行为）。请求 model 未归属任何类同样解析为"无路由组"（零回归）。

示例（示意片段）：

```xml
<modelClass x:schema="/nop/schema/ai/model-class.xdef" xmlns:x="/nop/schema/xdsl.xdef">
    <modelClasses>
        <!-- members = 归属本类的 model 名清单（csv，全局匹配，首个声明命中） -->
        <modelClass id="tier-deepseek" members="deepseek-v4,deepseek-v4-lite">
            <candidates>
                <!-- provider 必填；model 省略 = provider defaultModel；
                     accountRef 省略 = 主账号 + 该 provider 有序账号链展开 -->
                <candidate provider="deepseek" model="deepseek-v4"/>
                <candidate provider="volcengine" model="doubao-pro"/>
                <candidate provider="deepseek" model="deepseek-v4" accountRef="backup-1"/>
            </candidates>
        </modelClass>
    </modelClasses>
</modelClass>
```

候选展开语义（`LlmConfigHelper`）：`accountRef` 未配置 → "主账号 + 该 provider 有序账号链"（主账号在前）；`accountRef` 配置 → 只展开该账号（未知 id 解析期 fail-fast）；未知 provider 解析期 fail-fast（不静默吞）。

### 账号与并发上限（`llm.xdef`）

账号沿用 `{provider}.llm.xml` 的 `<accounts>` 结构（`id`/`apiKey`/`baseUrl`/`quotaLimit`/`renewAt`/`concurrencyLimit`），主账号 = `nop.ai.llm.{provider}.api-key` 配置变量（或 secret 文件，或 `credentialId` 凭证库，凭证链 `accountKey > credentialId > resolveApiKey`）。备用账号 `apiKey` 直接下沉为 `accountKey`（凭证链不作用于备用账号）。

`concurrencyLimit`（in-flight 并发上限）层级语义：账号级未配置 → 回退 provider 级缺省（`<llm concurrencyLimit="...">` 根属性）；均未配置 = 不限制；显式 0/负数 = 显式不限制（不回退）。**注意与 `rateLimit` 的区别**：`rateLimit` 是每秒 QPS（排队语义），`concurrencyLimit` 是 in-flight 计数（**跳过**语义——超限换账号），两者并存不互斥。

示例（示意片段）：

```xml
<llm x:schema="/nop/schema/ai/llm.xdef" xmlns:x="/nop/schema/xdsl.xdef"
     x:extends="default.llm.xml" apiStyle="openai"
     defaultModel="deepseek-v4" concurrencyLimit="8">
    <baseUrl>https://api.deepseek.com</baseUrl>
    <chatUrl>/v1/chat/completions</chatUrl>
    <accounts>
        <account id="backup-1" apiKey="@sec:..." concurrencyLimit="4"/>
        <account id="backup-2" apiKey="@sec:..." baseUrl="https://proxy.example.com"
                 concurrencyLimit="2"/>
    </accounts>
</llm>
```

### 行为契约摘要（错误分类 → 动作）

失败分类复用双源归一化（响应级 `parseErrorResponse` + `<errorMappings>`；传输异常级 `LlmErrorClassifier`）：

| 分类 | 典型来源 | 动作 |
|------|---------|------|
| QUOTA_EXCEEDED | 429 insufficient_quota / 402 billing | 账号链切换 + 熔断记账 + 消耗预算 |
| AUTH_INVALID | 401/403 key 失效 | 账号链切换 + 熔断记账 + 消耗预算 |
| RATE_LIMITED | 429 rate_limit_exceeded | 账号链切换（语义扩展，见下） |
| TRANSIENT | 5xx / 连接中断 / 超时 | 账号链切换（语义扩展，见下） |
| NON_TRANSIENT | 400 等 | **不切换**直接失败（不消耗预算） |
| CACHE_STATE_LOST | 经 `<errorMappings>` 配置可达（如 409） | **原地重发同一候选一次**（不切换账号，消耗预算，不记熔断） |

> **语义扩展（产品决策 Q5）**：RATE_LIMITED/TRANSIENT 在网关/适配器语义下同样触发账号切换（与 agent 引擎 `LlmCallCoordinator` 仅 QUOTA/AUTH 走账号链不同）。

**并发语义**：请求发出前检查 + acquire 后复查，保证单进程内任一账号不超并发；**主动切换（并发饱和跳过）不记熔断、不消耗重试预算**；类内全部候选并发/健康饱和 → **fail-loud**（`ERR_AI_MODEL_CLASS_SATURATED`，不排队不无限等待）。熔断粒度 `provider:model`，同模型类内多账号失败跨账号累计。

**透明边界（§3.5）**：前端只可能感知（1）延迟增加（重试耗时）、（2）流式首段缓冲的首包延迟、（3）全部账号失败/流已转发后失败的最终错误或流中断。不承诺 token 级幂等/请求语义变换/失败补偿。

## 规则选择策略（可选）

选择策略 = `ISelectionStrategy` 接口（nop-ai-gateway `io.nop.ai.gateway.routing`——自 nop-ai-core 迁入；模型类配置类型与解析 helper 仍留守 nop-ai-core）。默认策略 = `DefaultSelectionStrategy`（健康度 + 并发感知 + 声明序），无需配置。规则策略 `RuleBasedSelectionStrategy` 为可插拔替换实现（XLang 规则 DSL）。

### IoC 绑定

```xml
<!-- ai-gateway-defaults.beans.xml（模块内置） -->
<bean id="nopAiRuleBasedSelectionStrategy"
      class="io.nop.ai.gateway.routing.RuleBasedSelectionStrategy"
      ioc:type="io.nop.ai.gateway.routing.ISelectionStrategy">
    <property name="ruleManager">
        <ref bean="nopRuleManager" ioc:optional="true"/>
    </property>
    <!-- 规则身份（规则文件位于 /nop/rule 下，见下）；空 = 未配置 → 首用 fail-fast -->
    <property name="ruleName" value="@cfg:nop.ai.gateway.rule-selection.rule-name|"/>
    <!-- ruleVersion 省略 = null = 该规则最新版本 -->
</bean>
```

- **部署 opt-in**：`ioc:default` 仍归默认策略——部署方把 `ChatServiceFailoverAdapter`/`AiGatewayFailoverInterceptor` 的 `strategy` 属性 ref 到 `nopAiRuleBasedSelectionStrategy` 即启用。
- `ruleManager` ref 为 `ioc:optional`：未部署 nop-rule 的容器可启动，首用 fail-fast（`ERR_AI_AGENT_INVALID_ARG`，不静默回退）。
- 规则文件路径约定：`/nop/rule/rule-selection/{ruleName}/v{version}.rule.xml`（`resolve-rule` 版本化解析；version 省略 = 最新）。

### 规则输入/输出契约

- **输入**（固定，不含账号敏感信息）：`model`、`provider`、`candidates`（候选列表，**不含 accountKey**——备用账号 apiKey 明文安全裁定）、`health`（健康视图，键 = 候选 index）、`attempted`（本轮已尝试候选 index 集）。
- **输出**：`selectedIndex`（int，**不得声明 mandatory**——未命中也校验输出；越界/命中已尝试 → `ERR_AI_AGENT_INVALID_ARG` fail-loud）；未命中/无输出 → null（调用方 fail-loud）。
- **谓词编写模式**：XML 规则文件一律用 **computed 输入**派生辅助变量做条件（`<expr>` filter op 在 XML 中不可用——body 文本不编译进 value attr，执行期实证）。
- 单例 stateless：每 select 新建 rule runtime，规则可热更新（规则文件按版本解析）。

## 指标清单（OBS-01 契约摘要）

指标经平台 micrometer 设施暴露，命名族 `nop.ai.gateway.failover.*`，缺省恒定启用、零行为影响（观测面独立于控制面）。bean `nopAiFailoverMetrics`（`ioc:default="true"`）恒注册——部署方不可移除（容器启动 fail-fast），可注册自定义 `IFailoverMetrics` 实现覆盖。完整契约（维度/单位/触发事件/近似语义）见需求文档 §3.6。

| 类别 | 指标名 |
|------|--------|
| 切换 | `nop.ai.gateway.failover.switch.total` |
| 重订阅 | `nop.ai.gateway.failover.resubscribe.total` |
| 熔断迁移 | `nop.ai.gateway.failover.circuit-transition.total`（**近似观测**——`ThresholdBreaker.getState` 无锁读，并发交错下可能重复计数/错误归因） |
| 冷却期 | `nop.ai.gateway.failover.cooldown.total`（type ∈ started/rejected/probe-rejected） |
| 成功率 | `nop.ai.gateway.failover.request-success.total` / `request-failure.total` |
| 延迟 | `nop.ai.gateway.failover.request.duration`（Timer，outcome ∈ success/failure） |
| 饱和 | `nop.ai.gateway.failover.saturation.total` |
| 并发配对 | `nop.ai.gateway.failover.concurrency-acquire.total` / `concurrency-release.total` |
| 接管 | `nop.ai.gateway.failover.takeover.total`（网关流式首次候选下沉） |
| 降级终止 | `nop.ai.gateway.failover.degraded.total`（流式 NON_TRANSIENT 降级响应） |
| 反向转换 | `nop.ai.gateway.failover.stream-element.total`（onStreamElement per-attempt 转换） |

维度约定：`provider`/`model`/`account`（主账号 accountKey null → 空串维度）/`model-class`/`to-state`/`type`/`outcome`。

## 流式 failover 缓冲与并发契约（2.3-C3-003 同族）

`FailoverStreamFlow` 的缓冲/需求/终态语义（实现锚点见 `../04-reference/source-anchors.md` `FGW-001`；选型与语义权威 = AI 开发记录区 concurrency 设计集 stream-buffer-unification-and-failover-flow-concurrency.md，此处不直接链接）：

- **共享有界缓冲核**：与 2.3 网关侧 `BufferedStreamingPublisher` 共享同一泛型状态核 `BoundedWindowBuffer`（buffer/窗口/demand/pendingComplete/cancel 六合一 + disabled 直通档；组件不加锁、宿主 monitor 保护）。越窗后缓冲深度 ≤ bufferSize；**溢出 = 类型化不可重试终态**（`StreamingBufferOverflowException`——不进重选/记账/重订阅决策，直接断流 + WARN + 溢出计数）。
- **attempt 配对**：attempt 的 acquire/release 经取消分支漏斗单行 + released CAS exactly-once（取消×重订阅 TOCTOU 已闭合）；窗口内失败清理入锁、flush 信号携带 attempt 引用投递前 identity 复检（放弃 attempt 的缓冲前缀永不交付）。
- **终态交付**：成功终态缓冲非空时挂起（`pendingComplete` 先例），`request()` 冲空后补发 onComplete——流式响应不以成功截断；error 终态豁免维持（flushAll 尽力交付 + onError）。
- **出锁投递**：全部下游信号（元素/冲刷/终态/request 补发六点）经 Signal 队列 + 单一 drain-loop 守卫出锁投递——锁内仅状态机与记账，monitor 持有窗内不执行用户回调；信号序 = 入队序（终态最后）。
- **选择门控**：`allowCall` 消费双面收敛——`healthOf` 视图第 5 标量为纯读投影（承载 `ThresholdBreaker.cooldownElapsed` 只读查询，不占探针槽），权威状态迁移 allowCall 在两策略「选中后、返回前」唯一调用点（HALF_OPEN 单探针语义保持）；超限重选的 attempted 标记经 allowCall 冷却复查自然恢复可达（零额外簿记）。
- **降级终态**：降级响应为显式降级终态（清缓冲 + 不经元素通路交付），不与缓冲内容交错；可切换失败仍走既有 failover 决策。取消短路由 adapter/interceptor 承担（取消后零记账零预算）。

## 源码锚点

| 组件 | 路径 |
|------|------|
| 本地适配器 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/failover/ChatServiceFailoverAdapter.java` |
| 流式重订阅 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/failover/FailoverStreamFlow.java` |
| 网关拦截器 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/failover/AiGatewayFailoverInterceptor.java` |
| 重执行回调 / 生命周期监听器 | `GatewayStreamingRetryCallback.java` / `GatewayStreamingLifecycleListener.java` |
| 指标 | `IFailoverMetrics.java` / `FailoverMetricsImpl.java` |
| 缓冲/重订阅层（nop-gateway） | `nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/executor/BufferedStreamingPublisher.java` |
| 模型类路由组 / 选择策略（nop-ai-gateway） | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/ModelClassRouter.java` / `ISelectionStrategy.java` / `RuleBasedSelectionStrategy.java` |
| 熔断/错误分类（nop-ai-core） | `nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/reliability/ThresholdBreaker.java` / `LlmErrorClassifier.java` |
| 配置面 xdef | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/ai/model-class.xdef` / `llm.xdef` / `gateway.xdef` |
| 传输层桥接抽象 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/channel/IChannelConnector.java` / `ChannelConnectorManager.java` / `ChannelConnectorContext.java` |
| Feishu 连接器 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/channel/feishu/FeishuConnector.java` |
| 会话映射存储 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/channel/ChannelSessionStoreImpl.java` / `IChannelSessionStore.java` |
| 业务消息层 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/channel/ChannelMessageServiceImpl.java` |
| 扫码登录端点 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/login/ChannelLoginApiBizModel.java` |
| 扫码登录编排 / 错误码 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/login/ChannelLoginScanProcessor.java` / `NopAiGatewayErrors.java` |
| 成本：定价配置 / 折算 | `nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/service/PricingConfigHelper.java` / `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/cost/CostCalculator.java` |
| 成本：钱包 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/wallet/QuotaWalletManager.java` |
| 成本：预算感知选路 | `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/CostAwareSelectionStrategy.java` / `CostAwareHealthView`（装饰器，同目录 IModelClassHealth 成本视图） |

## 时钟口径

- **本地令牌桶**（`AiRateLimitGatewayInterceptor.TokenBucket`，nop-gateway 拦截器形态）：回填计时整域换源 `CoreMetrics.nanoTime()`（墙钟回拨不再冻结桶、前跳不再集中回填；`Math.min(capacity,...)` 钳制保留）。测试锚点：`TestAiRateLimitTokenBucket_C8_005`。
- **failover 窗口时长**（`FailoverStreamFlow`）：`windowStart` 与 `onRequestSuccess/onRequestFailure` 时长消费成对同源换源 `CoreMetrics.nanoTime()`（差值域=单调纳秒，metrics 契约 `durationMs` 经 `CoreMetrics.nanoToMillis` 换算）。测试锚点：`TestFailoverStreamWindowClock_C7_002`。
- **入站滚动窗预留（防扩）**：`FeishuConnector.tryAcquireInbound`（:465）入站滚动窗尚未纳入单调时钟设施；设施激活回升时并入，届时按单调时钟换源准则裁定（滚动窗本地时戳列表换 nanoTime 化为单调列表）。

## 相关文档

- `../reusable-modules-overview.md`
- `../03-modules/nop-ai.md`
- 需求规格与架构：02-account-failover-requirement.md、01-architecture.md（ai-dev/design/nop-ai-gateway/ 目录，platform-dev 文档）