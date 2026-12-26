# nop-ai-gateway 多用户接入设计

**范围**：`nop-ai-gateway`、`nop-gateway`（拦截器挂载点）、`nop-ai-service`（凭证解析回退路径）
**状态**：active（2 轮独立评审通过，Blocker/Major 清零）
**灵感来源**：one-api/new-api 的 virtual key（渠道 + 分组 + 额度）产品模式

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. 外部 coding agent（dsh / ZCode / OpenCode）以「网关 URL + token」接入 nop 平台：token 为**虚拟 key**（用户名形态）或 **Keycloak JWT**，网关解析出用户身份后按 (user, model) 动态换取真实 apiKey，路由到多个异构后端；对外统一暴露 OpenAI 兼容入口。
2. 新增三个 SPI，全部 **fail-closed**，按依赖方向分层归属：`IGatewayTokenResolver`（token → 用户身份，纯 JDK 类型）**下沉 `nop-gateway`**——它是 `nop-gateway` 内 `AiAuthGatewayInterceptor` 的挂接点，而 nop-gateway 不依赖任何 nop-ai-* 模块；`IUserModelCredentialResolver`（user+model → 真实凭据，miss 回退平台默认）与 `IUserModelEntitlement`（候选后端过滤）依赖 `nop-ai-api` 类型，归 `nop-ai-gateway`，仅在路由阶段（`ModelClassRouter` 候选链 / failover 拦截器）被消费，不产生跨层依赖。SPI 不进入 `nop-ai-api`（非跨模块公共契约，见 §四.4）。
3. 鉴权从静态白名单迁移为 resolver 链：`AiAuthGatewayInterceptor` 的 key 判定点改为按序尝试 token resolver，无 resolver 适用即 401；白名单形态退化为 `VirtualKeyTokenResolver` 的一种配置退化解。
4. 凭据动态化不改变 failover 机制本体：换候选时**每个 attempt** 调 resolver 填充 `ChatOptions.accountKey/accountBaseUrl`。`ConcurrencyRegistry` 记账键**保持 `(provider, accountKey)` 不扩 user 维度**——账号并发上限是后端账号的物理资源约束，与请求用户无关；per-user 维度的限额由虚拟 key 配额承担（见 §3.5）。
5. wire 编解码边界：前端 OpenAI 兼容方言进 `AiDialectBackendMessageConverter` 既有转换链；Responses 前端仅支持语义子集（服务端 state 不托管，见 §五）。

## 二、背景与动机

现状基线（代码锚点已核实）：

| 事实 | 锚点 |
|---|---|
| 鉴权是静态 Bearer key 白名单（fail-closed，空集合拒绝全部） | `nop-service-framework/nop-gateway/.../interceptor/AiAuthGatewayInterceptor.java` |
| credential 解析无 user 维度（provider+model 二元） | `nop-ai/nop-ai-service/.../infra/AiModelCredentialResolverImpl.java` |
| 路由候选凭据静态绑定（候选自带 accountKey） | `nop-ai/nop-ai-gateway/.../routing/ModelClassRouter.java` |
| 网关无 HTTP 入口端点 | nop-ai-gateway 模块内无 controller/xbiz |
| 错误码 `ErrorCode.define` 规范形态先例 | `nop-ai/nop-ai-gateway/.../login/NopAiGatewayErrors.java`（既有码段为 `nop.err.ai.channel-login.*` / `nop.err.ai.channel-*`） |

痛点：静态白名单无法区分用户；后端账号凭据全局共享，无法按用户授权不同后端；无用量归属主体。多用户接入要求 token 解析、凭据解析、候选过滤三处都可插拔，且单用户部署零回归。

## 三、核心设计

### 3.1 身份与凭据数据流

```mermaid
flowchart LR
    A[Agent 请求<br/>Authorization: Bearer token] --> B[IGatewayTokenResolver 链]
    B --> C[GatewayContext.userPrincipal]
    C --> D[OpenAI 兼容入口<br/>/v1/chat/completions]
    D --> E[IUserModelEntitlement.filter]
    E --> F[ModelClassRouter 候选链]
    F --> G[failover 每 attempt:<br/>IUserModelCredentialResolver]
    G --> H[ChatOptions.accountKey/accountBaseUrl]
    H --> I[后端 Provider]
```

解析顺序契约：token 链按注册序尝试，第一个「适用且成功」的 resolver 胜出；「适用但失败」（如 JWT 签名无效）即拒绝，不继续尝试后续 resolver（防止降级绕过）。

### 3.1.1 部署模式判别

配置项 `nop.gateway.ai-auth.multi-user`（默认 `false`）判别部署模式：

- **单用户模式**（默认，零回归基线）：用户无显式绑定 → 回退平台默认凭据；token 链可用静态白名单退化解。
- **多用户模式**（显式开启）：用户无绑定 → **403 拒绝**（fail-closed）。删除/停用绑定行即刻使该用户失去后端访问权，不存在「删除绑定 → 变为无绑定 → 越权回退平台默认」的绕过路径。

### 3.2 SPI 契约与失败语义

三个接口的职责（接口签名以源码为准，此处定义契约）：

**`IGatewayTokenResolver`**（接口下沉 `nop-gateway`，纯 JDK 类型）— token → 用户身份。
- `supports(token)`：按 token 形态判定（虚拟 key 形态特征 / JWT 三段式结构）。
- `resolve(token)` → `userId + roles + token 元数据（过期、scope、配额）`。
- 失败语义：不适用 → 返回 not-supported（让链继续）；适用但校验失败 → 抛 `NopAiGatewayErrors` 形态错误码，拦截器统一转 401（token 无效/过期）或 403（scope 不足）。解析结果为空（无法确定身份）按失败处理，不产生匿名用户。跨层状态码契约：`IGatewayTokenResolver` 下沉 nop-gateway 后，resolver 实现抛出的异常（无论实现层错误码段属于哪个模块）统一携带 `NopException` 的建议 httpStatus（401/403），nop-gateway 拦截器只读该建议码转换出口，不感知实现模块的错误码段。

**`IUserModelCredentialResolver`** — (userId, modelClass, model) → 真实凭据。
- user 维度优先查询 `nop_ai_user_account` 绑定；**miss 回退平台默认 `IAiModelCredentialResolver`**（provider+model 二元），保证既有单用户部署零回归。
- 解析结果携带 `validUntil`，过期强制重解析。
- 失败语义：user 有绑定但全部停用 → 拒绝（fail-closed，不回退平台默认——回退会越权到未授权后端）；user 无绑定 → 按 §3.1.1 部署模式判别：单用户模式回退平台默认（零回归路径），多用户模式拒绝。外部发证接口适配器是第二实现，HTTP 契约失败按 fail-closed 拒绝。
- 回退结果的缓存：平台默认凭据是静态配置，回退结果同样携带 TTL（取配置默认值，与 user 绑定结果的 `validUntil` 无关），TTL 到期重解析——静态配置变更后最迟一个 TTL 窗口内收敛。
- 零回归约束：新 bean 沿用 `autowire-candidate=false` + 显式装配（先例 `nopChatServiceFailoverAdapter`），既有 `IChatService` 按类型注入方不受影响。本地适配器形态（`ChatServiceFailoverAdapter`）无外部用户身份：user 恒为 null，直接走平台默认凭据路径，多用户改造对该形态零改动。

**`IUserModelEntitlement`** — 过滤 (userId 可用的候选后端集合)。
- 接入 `ModelClassRouter` 候选链，缺省实现 AllowAll（零回归）。
- 失败语义：过滤结果为空 → 拒绝（403，无授权后端），不静默放行。

新增错误码沿用 `NopAiGatewayErrors` 的 `ErrorCode.define` 形态，落新增命名段 `nop.err.ai.gateway.*`（区别于既有 channel-login/channel 段），英文消息，`.param(...)` 携带上下文。

**落地补节（plan 2673 WI5，实现层裁定的当前结论）**：

- **403 抛出层**：绑定预检（`IUserModelCredentialResolver.checkAccess`：无绑定 / 全停用）与 entitlement 过滤为空 → 403 在 attempt 循环之前的 non-switchable 快路径抛出（消费点 = `AiGatewayFailoverInterceptor` 构造 router 后、首次 selection 前；`NopException` 携带建议 httpStatus，经 `nopGatewayErrorResponseMapper_<routeId>` 出口直出 OpenAI error wire，不经 ErrorClassification、零 attempt 消费）。本地适配器形态（无 userPrincipal）预检直通零改动。
- **per-attempt 匹配键**：resolver 键 = 候选 provider + model + 原始请求 modelClass（候选 model 经 `resolveModelClass` 重算失败沿用原始）；表查询三级回退（(userId, provider, model) 精确 → (userId, provider, modelClass, model NULL) 类级 → 部署模式判别）。`uk (userId, provider, modelClass, model)` 下同键行唯一，`priority` 为层间/防并列 tie-break（最高者胜）；可空 model 的类级绑定 (userId, provider, modelClass) 至多一行由 `NopAiUserAccountBizModel` 写入校验承担（标准 SQL 唯一索引对 NULL 不去重）。多用户模式未覆盖候选 = 排除继续游走（`router.getAttempted()` 标记），游走耗尽属饱和语义，非 403。
- **缓存**：键 (userId, modelClass, model)，命中限同 provider 复用（防跨 provider 串号）；TTL = `nop.gateway.ai-auth.credential-cache-ttl-ms`（默认 60000），平台默认回退结果同 TTL。
- **外部发证接口适配器**：POST JSON（userId/modelClass/model）→ 响应（accountKey / accountBaseUrl? / validUntilMs?）；配置 `nop.gateway.ai-auth.credential-service.url / timeout-ms（默认 3000）/ cache-ttl-ms（默认 60000）`；url 为空即调用 = fail-closed 抛错；无列表能力 → `checkAccess` 契约为直通（per-candidate fail-closed 由 resolve 游走期执行）。
- **部署模式配置读取点**：`nop.gateway.ai-auth.multi-user`（默认 false）Java 侧经 `AiAuthConfigs.CFG_AI_AUTH_MULTI_USER` 动态读取。

### 3.3 两种 token 形态

**虚拟 key（`VirtualKeyTokenResolver`）**：
- 存储表 `nop_ai_gateway_token`：token **hash**（不存明文）、userId、scope、过期时间、配额上限、启停。
- 查表用 hash 等值匹配；scope 按模型/路由组限定。
- 生成只发生一次（管理面创建时返回明文），之后不可找回。

**Keycloak JWT（`KeycloakJwtTokenResolver`）**：
- JWKS 本地缓存（TTL + kid 未命中时失效刷新），iss/aud/exp 校验。
- claims 映射：`preferred_username`（缺失回退 `sub`）→ userId，`realm_access.roles` → roles。
- 解析结果缓存 TTL = min(剩余寿命, 配置值)。

迁移规则：resolver 链为空或全部 not-supported → 401（fail-closed）。`AiAuthGatewayInterceptor` 既有 `validKeys` 白名单作为过渡期配置保留，等价于一个内置静态 resolver，最终删除。

### 3.4 拦截器挂载链

沿用 nop-gateway 既有 MOUNT CONTRACT：**bean 注册 ≠ 生效**，必须在 gateway 路由配置中显式挂载。顺序：

1. auth（token resolver 链）→ 2. entitlement/credential 解析发生在路由阶段（`ModelClassRouter` + failover 拦截器内部）→ 3. failover（既有 `nopAiGatewayFailoverInterceptor`）→ 4. backend 转发（`AiDialectBackendMessageConverter`）。

gateway.xml 装配示例（按 `nop-kernel/nop-xdefs/.../_vfs/nop/schema/gateway.xdef` 实际 schema：interceptors 挂 `<gateway>` 顶层，interceptor 用 `id` + `bean` 属性，`<match>` 为执行条件；bean 定义在模块 `_vfs` beans 文件中）：

```xml
<gateway>
  <interceptors>
    <interceptor id="aiAuth" bean="nopAiGatewayAuthInterceptor">
      <match path="/v1/**"/>
    </interceptor>
  </interceptors>
</gateway>
```

拦截器间用户身份传递走 `IGatewayContext`（`IServiceContext` attribute）扩展属性，属性键契约 `nop.gateway.ai-auth.userPrincipal`；后端组件不重复解析 token。

### 3.5 缓存与失效

| 缓存 | 键 | TTL | 失效触发 |
|---|---|---|---|
| token → 身份 | token hash | min(剩余寿命, 配置值) | token 表启停/删除变更、JWKS kid 未命中 |
| user+model → 凭据 | (userId, modelClass, model) | 配置值，结果携带 `validUntil` | 绑定表变更、外部发证失败 |
| per-user 配额 | (token hash, 计量窗口) | 窗口长度 | 由虚拟 key 配额执行点维护（用量收口项） |

账号级并发记账（`ConcurrencyRegistry`）不是本表缓存：其键保持 `(provider, accountKey)` 不扩 user 维度（见设计结论 4），用户维度限额走虚拟 key 配额。

缓存为进程内；失效不要求跨实例广播（见 §3.7 近似性声明）。

### 3.6 安全要点

- 虚拟 key 只存 hash；管理面只在创建时展示一次明文。
- token / 真实 apiKey / Authorization 头绝不落日志（沿用既有 maskKey 纪律：只记前 4 位 + 长度）。
- 身份失败 401 统一从 auth 拦截器出口；授权失败 403 有两个出口点——auth 拦截器（scope 不足）与路由阶段（entitlement 过滤为空 / 多用户模式无绑定），错误体统一形态，且不区分「token 不存在」与「token 无效」（防枚举）。
- 所有 resolver/entitlement 失败路径 fail-closed：拒绝而非降级放行；多用户模式下「无绑定」属于拒绝路径，不属于回退路径（§3.1.1）。

### 3.7 部署约束

- 熔断（`ThresholdBreaker`）与并发记账（`ConcurrencyRegistry`）为**进程内**状态：多实例部署下各实例独立计数，配额/熔断阈值是实例级近似值，非集群精确值。集中化共享状态不在本设计范围。
- token 表 / user-account 绑定表变更后，各实例在缓存 TTL 内收敛，存在短暂旧值窗口；安全敏感变更（禁用 token）可通过管理面主动失效本地缓存缩短窗口，但不承诺即时全局生效。

## 四、拒绝了什么

1. **token 解析放 nop-ai-api**：拒绝。resolver 是网关运行时能力，nop-ai-api 保持纯契约层，避免平台公共 API 膨胀。
2. **多用户部署下无绑定 fail-open 回退平台默认**：拒绝。多用户模式下「删除绑定 = 撤销授权」，若无绑定回退平台默认则撤销绑定反而获得平台任意后端访问权（越权洞）。保留的例外：单用户模式（默认）的无绑定回退，仅服务既有部署零回归，由 `nop.gateway.ai-auth.multi-user` 显式开关控制（§3.1.1）。
3. **JWT 每请求全量验签不缓存**：拒绝。JWKS 拉取 + 验签成本高；TTL 缓存 + kid 失效刷新已满足安全窗口。
4. **token 解析整体放 nop-ai-gateway**：拒绝。鉴权挂接点 `AiAuthGatewayInterceptor` 位于 nop-gateway，而 nop-gateway 不依赖 nop-ai-*（01-architecture 既定原则）——放在 nop-ai-gateway 的接口 nop-gateway 无法引用。折衷：`IGatewayTokenResolver`（纯 JDK 类型）下沉 nop-gateway 作为挂接契约；依赖 `nop-ai-api` 类型的两个 SPI（凭据解析 / 候选过滤）留在 nop-ai-gateway，只在路由阶段消费，不产生跨层依赖。
5. **`ConcurrencyRegistry` 键扩为 user+account**：拒绝。账号并发上限是后端账号的物理资源约束（账号被多用户共享时总上限不变），扩 user 维度会改变「全池饱和 fail-loud」的判定粒度与既有 metrics 维度；per-user 限额由虚拟 key 配额承担，两者语义正交。
6. **用独立进程做 quota/breaker 集中化**：拒绝（本设计 non-goal）。近似计数满足当前需求，引入共享存储把部署复杂度抬升一个量级。

## 五、wire 编解码边界与 Responses 语义子集

- 前端方言统一经 `AiDialectBackendMessageConverter` 既有双向转换链（frontendLlm/backendLlm 参数化），多用户接入不新增 wire 转换路径。
- **parts 边界（plan 2670 WI2 落地）**：全角色 parts 视图是派生层（结构化字段为 canonical 规范态，D2）；wire→canonical 反序列化回填结构化字段（user 角色沿用存储型 parts）；parts 编码仅在 openai/anthropic 支持，其余方言遇非 text parts fail-loud（不静默降级）。
- **Responses 前端语义子集声明**：以下语义在跨方言后端不保留——服务端 state 托管、`previous_response_id`（客户端须全量传历史，三家 agent 均如此）、encrypted reasoning。同方言（responses→responses）透传保留。
- 流式与非流式路径都必须覆盖（failover 需求缺口 4 的约束延续到多用户入口）。

### OpenAI error wire 出口映射表（plan 2671 WI3 D3 落档）

`/v1/**` AI 路由的错误出口统一为 OpenAI error wire（`{"error":{"message","type","code"}}` + 真实 HTTP status + 可选 `Retry-After` 头）。规范化分类（`ErrorClassification`）到 wire 的映射表 owner 在此，实现在 nop-ai-gateway `OpenAiErrorWire`（全 7 值覆盖；null/未知枚举值 fail-loud `nop.err.ai.gateway.unknown-error-classification`，不静默产出空 error 体）：

| classification | default HTTP（保留上游 status） | type | code |
|---|---|---|---|
| TRANSIENT | 502 | server_error | upstream_transient_error |
| NON_TRANSIENT | 400 | invalid_request_error | invalid_request |
| RATE_LIMITED | 429（默认启发式可达） | rate_limit_error | rate_limit_exceeded |
| QUOTA_EXCEEDED | 429 | insufficient_quota | insufficient_quota |
| AUTH_INVALID | 401 | authentication_error | invalid_api_key |
| CACHE_STATE_LOST | 503 | server_error | cache_state_lost |
| OVERLOADED | 503 | server_error | overloaded_error |

`Retry-After`：`retryAfterMs`（毫秒）→ 秒向上取整、最小 1（OpenAI 客户端按秒解析）。

出口形态与挂接（plan 2671 WI3 落码结论）：

1. **流式语义二分**（D3）：SSE 首字节发出**前**失败（auth 拒绝 / 请求构建失败）→ 真实 HTTP status + 裸 `{"error":{...}}` + `Retry-After`，与非流式同形态；首字节发出**后**失败 → 终止性 SSE error chunk（裸 `{"error":{...}}` data 事件 + 独立 `data: [DONE]` 事件）正常收尾，不携带 status/Retry-After。switchable（QUOTA/AUTH/RATE_LIMITED/TRANSIENT/OVERLOADED）与 CACHE_STATE_LOST 一律 rethrow（重试决策归属缓冲层/重执行回调，B-17 契约不变）；仅 NON_TRANSIENT 族产出终止 chunk。
2. **挂接点**（AI 路由专属，plan 2671 Major-1）：非流式 = route 级 `backendMessageConverter="OPENAI_ENTRY"` wrapper converter（上游非 2xx 不再 OBS-02 success 直通；`OpenAiEntryBackendMessageConverter`）；流式/出口 = `OpenAiErrorWireGatewayInterceptor`（挂载序 auth → failover → error wire，proceedOnError 逆序）；auth 拒绝/路由失败 = nop-gateway 最小错误响应映射扩展点（bean 约定 `nopGatewayErrorResponseMapper_<routeId>`，未声明路由保持平台错误 wire 零回归）+ 第二处最小 seam（StreamingProcessor 终止元素 unwrap，裁定记录见 plan 2671 Out Of Scope）。既有 `AiGatewayFailoverInterceptor` / `AiDialectBackendMessageConverter` / `AiAuthGatewayInterceptor` 语义零改动。
3. **出口形态机制**：非流式错误响应最终为 biz-ok + `data` = 裸 error body + 真实 `httpStatus`（AI 路由 `unwrapResponse="true"` → 客户端收裸 JSON），成功响应同为裸 completion body——OpenAI 兼容客户端按 HTTP status + body 判定，不依赖 ApiResponse envelope。
4. auth 拒绝 wire 不区分「key 不存在 / key 无效」（统一 AUTH_INVALID 分类 + 统一缺省文案，§3.6 防枚举）。

## 六、与已有设计的关系

| 文档 | 关系 |
|---|---|
| `01-architecture.md` | 复用其模块边界与 `AiDialectBackendMessageConverter` 数据流；本档不改变依赖方向（token SPI 下沉不引入 nop-gateway 对 nop-ai-* 的新依赖） |
| `02-account-failover-requirement.md` | failover 触发/切换/熔断语义 owner 在该档；本档只把其凭据来源从静态候选改为 per-attempt 动态解析，缺口清单无新增矛盾；路由/failover 本体演进的当前状态见其对应 backlog roadmap（时效性文档） |
| `docs-for-ai/03-modules/nop-ai-gateway.md` | 使用规范 owner；多用户接入节以本档为准 |
