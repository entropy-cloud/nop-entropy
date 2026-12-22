# Agent AiMessage 抽象调研（dsh / ZCode / OpenCode）与 nop-ai 改进 + AI 网关方案分析

> Status: open
> Date: 2026-12-22
> Scope: ~/ai/deepseek-harness (dsh 0.3.0-rc.4)、~/ai/ZCode (v4.2.0)、~/ai/opencode (branch 2.0)；本仓 nop-ai-api / nop-ai-core / nop-ai-gateway / nop-gateway
> Conclusion: 三家 agent 均已采用「自建 canonical 消息模型 + content-block/part 粒度 + 边界处转换到 provider wire」的统一范式，且原生支持自定义 baseURL+token 指向网关；nop-ai 的 ChatMessage 是 String content + 消息类型拆分模型的过渡形态，接入外部 agent 前【必须】补齐 OpenAI wire 兼容入口与可插拔 token 解析；AI 网关需求可在现有 nop-gateway（HTTP 入口/拦截器/协议转换）+ nop-ai-gateway（failover/模型类路由）基础上以新增 3 个 SPI（TokenResolver / UserCredentialResolver / UserEntitlement）+ 1 组 beans 落地，无需推翻现有结构。

---

## 1. Context

三个问题：

1. dsh / ZCode / OpenCode 最新代码中 AI 消息（"AiMessage"）如何抽象封装？
2. nop-ai 现有 ChatMessage / ChatService 是否需要改进？
3. 需求：在 dsh/zcode 等 agent 中配置网关 URL + token（token 可能是用户名，也可能是 Keycloak 动态获取的 JWT），网关根据 model + token 解析出的用户信息，经接口换取真实 apiKey，再调用多个异构后端服务（不同用户可用后端不同），对外统一暴露。如何基于现有实现落地？

术语澄清：**三个代码库中均不存在名为 `AiMessage` 的核心类型**。各自的实际 canonical 类型为：

| 项目 | canonical 消息类型 | 内容粒度 | 持久化 | Provider 层 |
|---|---|---|---|---|
| dsh | `Message` 判别联合（`AssistantMessage` 等 5 角色） | `ContentBlock[]`（7 种核心块，merge-extensible map） | Session 事件日志 JSONL+zstd（另有 sqlite） | 自研 `LlmAdapter`（直连 fetch）+ pi-ai 库承载 |
| ZCode | `ModelInputMessage` / `ModelMessageContentBlock` | content block 联合（7 种） | SQLite（message 表 + part 表二级存储） | Vercel AI SDK v5 适配层 + fetch 装饰器栈 |
| OpenCode | `MessageV2.Info`（User/Assistant）+ 12 种 Part | Part 粒度（一 Part 一行） | SQLite/drizzle（data JSON 列） | AI SDK v6 + models.dev 注册表 + npm 动态装包 |

---

## 2. 三家 AiMessage 抽象逐项分析

### 2.1 dsh（DeepSeek Harness）

（完整 path:line 证据由本调研核实于 0.3.0-rc.4 源码，下同）

- **消息模型**（`packages/llm/llm/src/message.ts`、`types.ts`）：`MessageBase{id, content: ContentBlock[], source}`；角色封闭 map：system/developer/user/assistant/tool；`ToolResultMessage` 是一等 tool 角色（`toolCallId` + `isError`）。`source` 是第二个可扩展 sum type（谁生产）并与 `ContextForm`（instructions/catalog/snapshot/notice/relay/recall，是什么）分离。构造即 `structuredClone + deepFreeze`，消息深度不可变。
- **内容块**：text / reasoning（thinking 与正文分离）/ image（引用附件服务，`offloaded` 标记）/ file（从不原生发 provider）/ tool-call（`arguments` 保留模型原始 JSON 串）/ tool-addition / tool-removal。所有 union 采用「merge-extensible map 派生」模式，插件声明即扩宽。
- **流协议**：`StreamChunk`：`block-start → text/reasoning/tool-call delta（按 index 关联交错）→ block-end → usage → finish`；`ReplayEnvelope` 是适配器私有重放元数据的不透明外壳（响应级 + 逐块对齐），跨适配器自动剥离（`forAdapter`）。适配器异常被 `LlmRuntime.stream()` 归一化为终态 error/aborted finish。
- **Provider 抽象**：`LlmAdapter` 唯一必须实现 `stream(options): AsyncIterable<StreamChunk>`；canonical→provider 的通用投影（文件→handle 文本、纯文本模型 image→占位、工具变更投影）上收在 runtime，适配器只做 wire 翻译（deepseek 直连适配器 serialize/translate 两文件；pi-ai 适配器带 `openai-completions / openai-responses / anthropic-messages` 协议门与大量 compat 开关）。
- **端点/凭据解析（网关相关）**：deepseek 适配器 `baseURL = config.baseURL ?? env ?? 默认`（校验为无凭据 HTTP(S) 根），凭据经 `resolveAuth` 注入 headers，另有 `resolveHeaders(requestIdentity)` 钩子——**指向自建网关 = 配 baseURL + 兼容凭据头**，且 pi-ai 路由级 `apiKeyEnv` 是 `credential-ref`（每请求经 `ctx.credentials` 解析，支持动态 token）。
- **中间件**：唯一请求级中间件面是 cordis waterfall `llm/stream`（可包裹/替换整条 chunk 流）；`prepareCall` 产出一次性冻结的 `PreparedLlmCall` 防 config 漂移；所有出站请求强制 attribution 头。
- **评估**：扩展性最系统化（map-union + 不透明 replayState + runtime 上收通用投影）；弱点是 tool-call arguments 无边界 schema 校验、replayState 契约只靠约定、双适配器栈 wire 归一化逻辑两处实现。

### 2.2 ZCode

- **消息模型**（`apps/zcode-cli/packages/contracts/src/model/index.ts`）：角色 system/user/assistant/tool（工具结果独立 tool 角色）；content block 联合：tool_reference/text/reasoning/image/video/file/resource_link；`ModelToolCall{id,name,input,providerExecuted?,providerReplay?}`；`ModelInputMessage` 带 `cacheControl`、`signedReasoningReset` 等回放控制字段。contracts 同时维护 JSON Schema（跨进程传输）。core 层 runtime 超集把「协议消息」与「来源语义」（real_user/interrupt_marker/system-reminder 等）分离，隐藏 context 在请求投影时才渲染。
- **持久化**：SQLite `message` 表（整条 JSON）+ `part` 表（内容块二级存储，支撑流式部分落盘）+ `model_usage` 表（按 `logical_request_id + attempt_index` 记录每次物理请求的细粒度 usage，含 cache/reasoning token、first_token_at、retry_count、raw_usage_json）。
- **Provider 层**：contracts 纯接口 → `ModelExecutor{streamText(): AsyncIterable<ModelEvent>}`（自有 20+ 种流事件：text/reasoning/tool_input 的 start/delta/end + tool_call + finish + compact provenance 边界）→ AI SDK v5 适配（anthropic/openai-responses/openai-chat-completions/google 四协议家族）。
- **端点/凭据（网关相关）**：provider 配置 `api{type, baseUrl, headers}` + `access{apiKey...}`，**任意 provider 均可配自定义 baseUrl + apiKey + 静态 headers**；Anthropic 分支自动补 `Authorization: Bearer <apiKey>`（显式配置优先）、自动给网关根补 `/v1`；**动态鉴权是一等公民**：`ModelRequestAuthSource.resolve` 在每个物理请求 attempt 前解析（支持短期 token 刷新、失败 fail-closed、先剥离静态认证头防旧凭据）。
- **中间件**：组合式 fetch 装饰器栈（代理/CA → 观测 → endpoint 路由 → 请求安全 → 业务错误归一 → option 映射改写 body → 协议 compat），叠加请求准入与重试预算。
- **评估**：网关/自定义端点支持最成熟（含 `/v1` 约定、显式头优先、per-attempt 动态凭据）；弱点是对 AI SDK 行为的隐性 compat 依赖多、contracts 与 core 双消息模型需人工同步、usage 依赖 provider 诚实上报（openai-compatible 需显式 includeUsage）。

### 2.3 OpenCode

- **消息模型**（`packages/opencode/src/session/message-v2.ts`）：自建 zod 双层模型——消息层（User/Assistant：model、agent、system、tools、format、cost/tokens/finish/error union）+ **Part 层（12 种 discriminated union）**：text/reasoning/file/tool/step-start/step-finish/snapshot/patch/agent/subtask/retry/compaction。工具调用是 `ToolPart{callID, tool, state: pending/running/completed/error}` 四态状态机（pending 带 raw 原始参数流）。**不直接采用 AI SDK 类型作为存储/内部模型**，只在 LLM 边界经 `toModelMessagesEffect` 转成 AI SDK `ModelMessage[]`（版本：`ai@6.0.158`，v6）。
- **流式**：delta 不落盘，走事件总线 `PartDelta` 事件；持久层存最终态 Part；`processor.ts` 把 AI SDK `fullStream` 事件映射为 Part 写库 + 发 delta。错误经 `MessageV2.fromError` 归类为结构化 error union。
- **Provider 层**（`provider/provider.ts`）：models.dev 目录（`OPENCODE_MODELS_URL` 可覆盖，5 分钟 TTL + 内置 snapshot 兜底）→ 22 个常用 SDK 内置直引，其余 **npm 运行时装包动态 import**，默认 `@ai-sdk/openai-compatible`；custom loader（azure/copilot/gitlab 等内置 + 插件注册）。
- **端点/凭据（网关相关）**：`opencode.json` provider `options{apiKey, baseURL}` + model `headers`，支持 `${VAR}` 插值——**任意 OpenAI 兼容网关只需 baseURL + apiKey**；auth 层（`provider/auth.ts`）支持 OAuth/API 两种 Method，插件可注册 `auth.provider` 钩子做动态 OAuth 刷新；插件钩子 `chat.headers`（每请求注入任意头）、`chat.params`。
- **中间件**：插件钩子（system.transform/params/headers/auth.provider/models）+ `wrapLanguageModel` middleware（`transformParams` 做 provider 级 prompt 改写）+ `options.fetch` 传输层定制 + `experimental_repairToolCall`。
- **评估**：存储模型与 AI SDK 解耦最干净（升级只影响 2 个文件）、边缘情况处理最完备（悬空 tool_use 补 output-error、`_noop` 桩工具、跨模型剥离 providerMetadata、合成媒体消息）；弱点是 provider.ts/prompt.ts God-file、兼容补丁靠 npm 包名匹配、`@ts-expect-error` 类型洞。

### 2.4 横向比较：收敛出的范式

三家高度收敛于同一范式，这本身就是对 nop-ai 的设计指向：

1. **自建 canonical 消息模型**（不与任何 provider wire 格式同构），存储格式版本化、可迁移（dsh v0→v4 迁移链；ZCode/OpenCode SQLite schema migration）。
2. **内容块/part 粒度**：text/reasoning/tool-call/tool-result/image(/file) 是共同核心集；thinking/reasoning 全部是一等块而非拼串。
3. **tool-call 与 tool-result 分离表达**，用 callId 关联（dsh/ZCode 独立 tool 角色；OpenCode ToolPart 状态机）——与 Anthropic 同构，向 OpenAI `tool_calls` 数组的映射收在边界转换层。
4. **持久化存最终态、delta 走事件**，流式增量不进存储。
5. **usage/失败模型 provider 中立**：usage 含 cache/reasoning 细分 + raw 透传兜底；finish/error 结构化。
6. **凭据/端点解析都支持「自定义 baseURL + token」**，且 ZCode/dsh 已有 per-attempt 动态凭据刷新 hook——即**网关场景是三家的一级用例，接入成本仅在网关侧协议兼容**。
7. 转换层单一方向收敛：canonical→wire 在边界一次性完成，兼容性开关（compat）集中在适配器/transform 层。

差异点主要在：扩展机制（dsh map-union 插件化 vs OpenCode zod union vs ZCode contracts+JSON Schema 双维护）、运行时模型与存储模型是否分层（三家均分层，dsh 最严格——deepFreeze + branded id）、动态凭据成熟度（ZCode ≥ dsh > OpenCode）。

---

## 3. nop-ai ChatMessage / ChatService 是否需要改进

### 3.1 现状（均已核实 file:line）

- `ChatMessage`（nop-ai-api `io.nop.ai.api.chat.messages.ChatMessage`）：抽象基类 + Jackson `type` 判别 7 子类型（user/assistant/system/tool_call/tool_output/reasoning/compaction）；**`getContent()` 是纯 `String`**；多模态仅 user 侧 `attachments` + `parts`（OpenAI vision 风格）；`providerHints` 做 provider 专有提示。
- `ChatResponse`：messages 序列 + usage（含 cache 细分 + rawUsage）+ `errorClassification` + `retryAfterMs` + `httpStatus`——失败/用量模型已相当 provider 中立。
- `ChatStreamChunk`：itemType(text/reasoning/toolCall) + phase(added/delta/done) + usage 块——provider-neutral 流块设计优于裸 OpenAI delta。
- `IChatService`：`callAsync` + `callStream(): Flow.Publisher<ChatStreamChunk>`（JDK Flow，非 Reactor）。
- 实现：`ChatServiceImpl`（按 provider 加载 `{provider}.llm.xml` → `LlmDialectFactory`（openai/anthropic/gemini/ollama/responses 五 ApiStyle）→ SSE 解析 + `BoundedStreamPublisher` 背压）；apiKey 三级解析 `accountKey(options) > credentialResolver > config var/secret file`；`IAiModelCredentialResolver` 唯一实现按 **provider+model**（无 user 维度）查凭证库。
- 可靠性：nop-ai-core service/reliability（RetryPolicy/ThresholdBreaker/AccountChain/LlmErrorClassifier）+ nop-ai-gateway failover/routing（ModelClassRouter 模型类路由、ISelectionStrategy、ConcurrencyRegistry）。
- 网关现状：nop-ai-gateway **无任何 HTTP 端点**；对外 HTTP 由 nop-gateway 提供（gateway.xdef 路由 + `IBackendMessageConverter` AI_DIALECT 前后端协议转换）；鉴权 `AiAuthGatewayInterceptor` 是**静态 Bearer key 白名单**（fail-closed）；路由候选的 `accountKey` 随配置静态绑定。

### 3.2 结论：需要改进，且改进项与第 4 节网关需求是同一件事的两面

对照第 2.4 节范式，nop-ai 缺的不是概念（reasoning 一等消息、流块、usage 细分、错误分类都已有），缺的是：

| # | 缺口 | 证据 | 严重度 |
|---|---|---|---|
| 1 | content 无结构化块表达：`ChatMessage.getContent()` 强制 String，assistant 侧无 image/tool_use 混排、多 part 有序表达；与 OpenAI/Anthropic wire 无兼容视图，外部 agent（三家均以 OpenAI 协议为主）无法无损进出 | ChatMessage.java getContent；ChatAttachment/ContentPart 仅 user 侧 | **Blocker**（网关入口必需） |
| 2 | 无对外 OpenAI 兼容 HTTP 服务端入口（/v1/chat/completions、/v1/models、SSE） | nop-ai-gateway 无 controller/xbiz；nop-gateway 需手写 gateway.xml | **Blocker**（网关入口必需） |
| 3 | 鉴权是静态 key 白名单，无 JWT 验签、无 token→user、无 per-user key 解析 | AiAuthGatewayInterceptor.java:20-55 | **Blocker**（网关入口必需） |
| 4 | `IAiModelCredentialResolver` 签名 provider+model，无 user 维度；`accountKey` 随路由候选静态配置 | AiModelCredentialResolverImpl.java:118；ModelClassRouter.toChatOptions | **Major**（网关落点接口） |
| 5 | reasoning 只有一个 `enableThinking` 布尔，无 effort/budget；ChatToolDefinition 无 strict/parallel | ChatOptions.java:104 | Minor |
| 6 | apiKey/baseUrl 解析内联在 ChatServiceImpl 私有方法，不可替换 | ChatServiceImpl.java:348-432 | Minor |
| 7 | dialect 双向转换残余 default-throw 路径；AiDialectBackendMessageConverter 流式转换曾硬编码 false | ai-dev/design/nop-ai-gateway/02-account-failover-requirement.md 缺口 4/5 | Major |

改进方向（与三家范式对齐）：

- **ChatMessage 结构化内容**：不必推翻 String API——保持 `getContent()` 兼容，新增 `parts: List<ContentPart>` 全角色通用（text/reasoning/image/tool_call/tool_result 块），dialect 转换以 parts 优先、String 兜底；这与 ChatStreamChunk 已有的 itemType/phase 模型自然衔接。
- **ChatService**：把 apiKey/baseUrl 解析抽出为可注入策略（网关层覆写的缝）；补全 dialect 双向转换；reasoning effort 进 ChatOptions。
- **不建议**：把 nop-ai 消息模型改得与某家 agent 内部模型对齐（三家彼此都不同构）；统一的外部契约只能是 OpenAI（+可选 Anthropic）wire，即网关转换层职责。

---

## 4. AI 网关需求实现方案（基于现有 nop-gateway + nop-ai-gateway）

### 4.1 需求重述与外部约束（来自第 2 节事实）

- agent 侧配置：`baseURL = 网关` + `apiKey/token`。三家验证：
  - OpenCode：provider `options{baseURL, apiKey}` 即可（OpenAI 兼容），插件可注入头；
  - ZCode：`api{baseUrl, headers}` + access.apiKey，Anthropic/openai-compatible 均可，显式 Authorization 头优先；
  - dsh：deepseek 直连适配器配 baseURL + 凭据头，或 pi-ai 路由（openai/anthropic 协议门 + credential-ref 动态解析）。
- 因此网关对外只需两个入口：**OpenAI 兼容 `/v1/chat/completions`（含 SSE）与 `/v1/models`（可选 Anthropic `/v1/messages`，覆盖 ZCode/dsh 的 anthropic 协议门）**。现有 `AiDialectBackendMessageConverter`（frontend=openai）正是为此准备的转换缝。
- token 两种形态：①明文/用户名式虚拟 key；②Keycloak JWT（登录流程动态获取、会过期、需刷新）。网关据此解析 user，再按 (user, model) 换真实 apiKey，后端是多个异构服务且按用户授权不同。

### 4.2 现有资产的复用点与缺口

复用（不新建）：

- nop-gateway：HTTP 入口、gateway.xdef 路由、`IGatewayInterceptor` 链、`IBackendMessageConverter`（AI_DIALECT，frontend openai ↔ backend dialect）；
- nop-ai-gateway：`ModelClassRouter`（model→模型类→候选链）、`ISelectionStrategy`/`DefaultSelectionStrategy`/`RuleBasedSelectionStrategy`、`ThresholdBreaker`/`ConcurrencyRegistry`/failover 拦截器（流式首段缓冲重订阅）、`AiDialectBackendMessageConverter`；
- nop-ai-core：`IChatService`/dialect 层/errorClassification（后端调用形态 B）；
- one-api/new-api 已验证的 **virtual key（渠道+分组+额度）** 模式（~/ai/gateway-survey 调研结论）作为产品形态参照。

缺口（第 3.2 节 #1–#4）→ 本方案新增组件。

### 4.3 目标架构

```
dsh/zcode/opencode ──(baseURL=网关, Bearer token)──▶ nop-gateway
   /v1/chat/completions | /v1/models | (可选 /v1/messages)
        │
        ▼ 拦截器链（gateway.xml 挂载，顺序固定）
 1) GatewayTokenResolveInterceptor   ← 新 SPI: IGatewayTokenResolver
 2) UserCredentialResolveInterceptor ← 新 SPI: IUserModelCredentialResolver
 3) UserEntitlementInterceptor       ← 新 SPI: IUserModelEntitlement（可并入 2)
 4) AiGatewayFailoverInterceptor     ← 现有（改造：候选凭据动态取）
        │
        ▼ AiDialectBackendMessageConverter（frontend openai ↔ backend dialect）
   后端候选（ModelClassRouter 过滤后）：
   - 直连 provider（openai/anthropic/gemini dialect, per-user apiKey）
   - 内部第二跳：其它 nop-ai 服务 / 第三方中转（http url + key）
```

### 4.4 三个新 SPI 设计

**(1) `IGatewayTokenResolver`（token → GatewayUserContext）**——替换 `AiAuthGatewayInterceptor` 的白名单判断，鉴权逻辑插件化，多实现按序尝试：

```java
interface IGatewayTokenResolver {
    GatewayUserContext resolve(String authHeader, RouteContext ctx); // null = 不适用
}
// GatewayUserContext { userId, displayName, roles, tokenType(VIRTUAL_KEY|JWT),
//                      expiresAt, rawToken, attributes }
```

- `VirtualKeyTokenResolver`：token 即用户名/虚拟 key——查 `nop_ai_gateway_token` 表（token hash → userId, 过期, scope, 配额）。虚拟 key 支持用户在门户自助生成（one-api 模式），**解决「token 是用户名」形态**，并避免真实 JWT 每请求验签。
- `KeycloakJwtTokenResolver`：JWKS 验签（本地缓存 keys，TTL + kid 失效刷新），校验 iss/aud/exp，claims 映射（`preferred_username`/`sub` → userId，`realm_access.roles` → roles）；**解决「Keycloak 动态获取」形态**，agent 侧凭据刷新由 ZCode `ModelRequestAuthSource` / dsh `credential-ref` / OpenCode `auth.provider` 钩子承接，网关无状态、无需 refresh token 托管。
- 可选 `DelegationTokenResolver`：对需要下游也用 Keycloak 语义的后端，做 token-exchange（on-behalf-of），换到目标 client 的短时 token 作为该用户在该后端的凭据——即 per-user 动态凭据的一种实现。
- 结果缓存：(token hash) → GatewayUserContext，TTL 取 token 剩余寿命与配置较小值；401 语义统一（OpenAI error wire 出口）。

**(2) `IUserModelCredentialResolver`（GatewayUserContext + model → 上游凭据）**——本需求的核心接口，落点接在第 3.2 #4 的扩展上：

```java
interface IUserModelCredentialResolver {
    UserAccountCredential resolve(GatewayUserContext user, ModelClass modelClass, String model);
}
// UserAccountCredential { accountKey, baseUrl, extraHeaders, validUntil }
```

- 实现一（主路径，DB）：`nop_ai_user_account` 表（userId × modelClass/provider × accountKey/baseUrl/优先级/启停），管理端 CRUD（复用 nop-ai-web 管理面 + NopAiModel）；带 `validUntil` 缓存失效。
- 实现二（动态）：接口适配器——调外部「凭据发放服务」（用户提到的「通过一个接口获取真正 apiKey」），网关侧只定义该 HTTP 契约 + 结果缓存 + fail-closed；可再包一层 Keycloak token-exchange 实现。
- 解析结果缓存键 (userId, modelClass, model)，TTL 配置化；**并发记账键从现在的 account 扩为 user+account**（ConcurrencyRegistry 改造点）。
- 与现有 `IAiModelCredentialResolver`（provider+model）的关系：保留其为「平台默认/共享账号」路径；user 维度解析优先，miss 时回退平台默认——保持零回归。

**(3) `IUserModelEntitlement`（user+model → 可用后端候选集）**——「不同用户的服务可能不同」：

- `List<ModelClassCandidate> filter(GatewayUserContext, List<ModelClassCandidate>)`；缺省实现 `AllowAllEntitlement`（零回归），DB 实现读授权表。
- 接入点：`ModelClassRouter.selectNext` 之前/内部过滤候选链——这样 failover 扩链天然只会在该用户有权的服务间游走；用户级配额/限流挂同一处（复用 ChatUsage 记账）。

### 4.5 对现有组件的改造点

1. **AiGatewayFailoverInterceptor / ChatServiceFailoverAdapter**：重试换候选时，凭据不能再来自候选静态 `accountKey`，改为每 attempt 调 `IUserModelCredentialResolver`（对齐 ZCode per-attempt auth source 的成熟做法）；`ChatOptions.accountKey/accountBaseUrl` 已是现成下沉通道，机制不变，只是来源动态化。
2. **OpenAI 兼容入口**：在 nop-gateway 增加预置路由模型（或 nop-ai-app 提供 default gateway.xml）：`/v1/chat/completions`（流式/非流式）、`/v1/models`（按 user entitlement 聚合视图）、`/v1/messages`（可选，Anthropic 前端方言；frontendLlm 已参数化，转换器加 anthropic frontend 即可）。SSE 透传 + 错误统一映射为 OpenAI error wire（errorClassification 已有，补 wire 映射）。
3. **流式转换**：确认 `AiDialectBackendMessageConverter` 流式路径落地（02-account-failover-requirement.md 缺口 4），否则流式请求在后端 dialect ≠ openai 时不可用。
4. **无状态与水平扩展**：JWT 验签用 JWKS 本地缓存；虚拟 key/凭据缓存用本地 + 可选集中缓存；熔断/并发注册表（ThresholdBreaker/ConcurrencyRegistry 现为进程内单例）多实例部署需迁移到共享存储或接受 per-instance 近似——作为部署约束写明，不是首期阻塞项。
5. **审计**：请求日志记录 (userId, model, backend account, usage, latency)，用量聚合直接复用 ChatUsage（OpenCode/ZCode 的 per-attempt usage 持久化是很好的表设计参照）。

### 4.6 安全要点

- 虚拟 key 只存 hash；token 不落日志（现在 `AiAuthGatewayInterceptor` 白名单是 beans 明文注入，迁移时一并消除）。
- fail-closed 原则贯穿：无 resolver、验签失败、凭据解析失败一律 401/403 + OpenAI error wire，绝不回退共享 key 静默放行（与 nop-ai-gateway 现有 fail-closed 约定一致）。
- per-user 速率/配额在 entitlement 拦截器强制；429 语义与后端限流区分（retryAfterMs 透传已有字段）。

### 4.7 实施切片建议

| 切片 | 内容 | 退出标准 |
|---|---|---|
| S1 | ChatMessage parts + OpenAI/Anthropic wire 编解码器（含流式） | 外部 agent 的请求/响应经转换器无损往返（含 tool_calls、image、reasoning） |
| S2 | OpenAI 兼容入口 + error wire 映射 | dsh/zcode/opencode 以静态共享 key 打通 /v1/chat/completions 流式 |
| S3 | TokenResolver SPI（VirtualKey + Keycloak JWKS）替换白名单 | 两种 token 形态 E2E + 过期/无效 token 401 |
| S4 | UserCredentialResolver + Entitlement + failover 动态凭据 | 不同用户路由到不同后端账号；failover 扩链内权限不越界 |
| S5 | 用量/配额/管理面 + 多实例部署约束文档 | 管理端 CRUD + 用量报表 + 水平扩展部署说明 |

S2 之后即可先用「共享 key + 白名单」灰度，S3/S4 再引入用户维度，风险分层。

---

## 5. 总结

1. 三家 agent 的消息抽象高度收敛：自建 canonical 模型 + 块/part 粒度 + 边界转换 + 最终态持久化 + delta 事件化 + provider 中立 usage/失败模型；且「自定义 baseURL + token 指向网关」是三家的一级用例（OpenCode options.baseURL/apiKey、ZCode api.baseUrl/headers + per-attempt 动态凭据、dsh baseURL/credential-ref）。
2. nop-ai ChatMessage/ChatService 的骨架（流块、错误分类、usage 细分、dialect 层）并不落后，落后在：String content 无结构化视图（对接外部 agent 的硬伤）、credential 解析无 user 维度、无对外 OpenAI 兼容入口、鉴权白名单占位。前两条是第 4 节网关方案的前置。
3. AI 网关不需要新起炉灶：nop-gateway（入口/拦截器/协议转换）+ nop-ai-gateway（模型类路由/failover）已覆盖一半，补齐三个 SPI（TokenResolver / UserCredentialResolver / Entitlement）并把 failover 的候选凭据从静态配置改为 per-attempt 动态解析即可；one-api/new-api 的 virtual key 模式与 ZCode 的 per-attempt auth source 是可直接借鉴的成熟参照。
