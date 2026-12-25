# AI 网关多用户接入路线图（AI Gateway Multi-User Routing & Local-LLM Verification）

> **来源调研**：`ai-dev/analysis/2026-12/2026-12-22-agent-aimessage-survey-and-nop-ai-improvement.md`（dsh 0.3.0-rc.4 / ZCode 4.2.0 / opencode 2.0 三方 AiMessage 抽象对比 + nop-ai 缺口矩阵 + 网关 SPI 设计草案）
> **既有资产**：`ai-dev/design/nop-ai-gateway/`（01-architecture、02-account-failover-requirement——failover 需求规格与缺口清单）、`ai-dev/backlog/nop-ai-gateway-failover-roadmap.md`（failover/模型类路由既有路线，本图不重复其范围）、`ai-dev/design/nop-ai-responses-migration-design.md`（ResponsesDialect）
> **Last updated**：2026-12-22（v1 初版）

## Purpose

让外部 coding agent（dsh / ZCode / OpenCode）以「网关 URL + token」接入 nop 平台：token 为虚拟 key（用户名形态）或 Keycloak JWT，网关解析出用户后按 (user, model) 经接口换取真实 apiKey，路由到多个异构后端（不同用户可用后端不同），对外统一暴露 OpenAI 兼容入口。落地路径：**完善设计文档 → 消息 wire 编解码与兼容性实验 → OpenAI 兼容入口 → 鉴权与凭证 SPI → 本地 LLM 服务实测中转 → 用量/配额收口**。

复用边界（不重建）：

- HTTP 入口 / 路由 / 拦截器链：`nop-gateway`（GatewayHandler、`IGatewayInterceptor`、gateway.xdef）
- 前后端协议转换：`nop-ai-gateway` 的 `AiDialectBackendMessageConverter`（frontendLlm/backendLlm 参数化）
- 模型类路由 / failover：`ModelClassRouter` + `ISelectionStrategy` + `ThresholdBreaker`/`ConcurrencyRegistry`（见 failover roadmap，本图只加"凭据动态化"改造点）
- 后端调用与协议：`IChatService` + `LlmDialectFactory`（openai/anthropic/gemini/ollama/responses 五 ApiStyle；**ollama dialect 即本地 LLM 实测的现成后端通道**）
- 产品形态参照：one-api/new-api 的 virtual key（渠道+分组+额度）模式（~/ai/gateway-survey）

## Status values

合法 token：`todo` / `planned` / `done`。流转：draft review 通过 → `todo` 改 `planned`；独立 closure audit 通过 → `planned` 改 `done`（不得提前）。

## Work Item Status

> **全文件唯一的动态状态区。更新状态只改这里。**
> 格式约束：状态必须是该行**最后一个反引号 token**。

- **WI1** 设计文档完善：ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md（三 SPI 契约、拦截器挂载链、wire 编解码边界、语义子集声明、部署约束）+ owner doc `docs-for-ai/03-modules/nop-ai-gateway.md` 多用户接入节（draft review 2 轮通过 + 独立 closure audit APPROVED，plan 2669）: `done`
- **WI2** 消息 wire 编解码实验与实现：`ChatMessage` 全角色 parts 结构化视图（String API 兼容保留）+ OpenAI/Anthropic wire 双向编解码器补齐（含流式；不新建平行接口，裁定见 03-multi-user-access-design.md §五 与 plan 2670 D1）+ **真实 agent 报文 round-trip 实验集**（E-1，⚠️ 阻塞门 G-1）（owner plan 2670；G-1 满足：E-1 fixtures 三家全绿入库，TestE1RealTrafficRoundTrip 全绿）: `done`
- **WI3** OpenAI 兼容入口：`/v1/chat/completions`（流式/非流式）+ `/v1/models`（AllowAll 缺省聚合，WI5 接入 entitlement 后按用户过滤）+ 统一 OpenAI error wire 出口（errorClassification→wire 映射）（⚠️ 阻塞门 G-2）（owner plan 2671，终态 deferred：实现全部落地 + opencode/dsh 流式实测 PASS，ZCode G-2 接入 blocked 保持 open）: `planned`
- **WI4** `IGatewayTokenResolver` SPI：`VirtualKeyTokenResolver`（token 表：hash/scope/过期/配额）+ `KeycloakJwtTokenResolver`（JWKS 缓存验签 + claims 映射）替换 `AiAuthGatewayInterceptor` 静态白名单（⚠️ 阻塞门 G-3）: `done`
- **WI5** 凭证与授权 SPI：`IUserModelCredentialResolver`（DB 表实现 + 外部发证接口适配器，user 维度优先、miss 回退平台默认 `IAiModelCredentialResolver` 保证零回归）+ `IUserModelEntitlement`（候选集过滤）+ failover 每 attempt 动态取凭据 + per-user 限额由虚拟 key 配额承担（`ConcurrencyRegistry` 键保持 `(provider, accountKey)` 账号级，见 03-multi-user-access-design.md §四.5）（⚠️ 阻塞门 G-4）: `done`（owner plan 2673，G-4 满足：双用户分账 E2E + 无绑定 403 零触达零 attempt + 单用户回退零回归钉子）
- **WI6** 本地 LLM 实测中转验证（E-2～E-5）：本地 LLM 服务作后端，真实 agent 作前端，网关全链路实测（⚠️ 阻塞门 G-5，依赖 WI2/WI3/WI4/WI5；owner plan 2674：E-2 矩阵 6 行 PASS + E-2.2 网关面 live defect blocked，deferred 终态；E-2.7 配额/429 半行归 WI7（coordinator 裁定），E-2.2 修复补测后重判 G-5）: （owner plan 2674 deferred 终态 + Release Condition Note：E-2.2 缺陷已修复（1b944c286c）并补测 PASS，E-2 全行 PASS，G-5 解除）: `done`
- **WI7** 用量/配额/管理面收口：per-user 用量记账（复用 `ChatUsage`）+ 请求审计日志（userId/model/backend account，凭据不落日志）+ 管理端 CRUD 页面（nop-ai-web）+ `docs-for-ai` owner doc 与部署说明更新: （owner plan 2675 completed；用量记账/配额执行/审计拦截器/管理面 + E-2.7 配额半行补测 PASS（2674 Deferred #1 清账）；接入指南 docs-for-ai/03-modules/nop-ai-gateway-agent-onboarding.md）: `done`

## 现状基线（HEAD 已核实锚点）

| 事实 | 锚点 | 对本图的意义 |
|---|---|---|
| nop-ai-gateway 入口端点（WI3 落地后）：`/v1/chat/completions` + `/v1/models`（OPENAI_ENTRY converter + error wire 出口） | `nop-demo/nop-spring-gateway` deployment + `OpenAiErrorWireGatewayInterceptor` | WI3 已落地，G-2 实测见 `ai-dev/testing/2026-12-23-wi3-g2-live-test.md` |
| 鉴权是静态 Bearer key 白名单（fail-closed） | `nop-gateway/core/interceptor/AiAuthGatewayInterceptor.java:20-55` | WI4 的替换对象；迁移时消除 beans 明文 key |
| credential 解析无 user 维度 | `nop-ai-service/infra/AiModelCredentialResolverImpl.java:118`（provider+model 二元） | WI5 的回退路径，保留其零回归 |
| 路由候选凭据静态绑定 | `ModelClassRouter.toChatOptions`（候选自带 accountKey） | WI5 改为 per-attempt 动态解析 |
| 转换器流式路径已按 per-request stream 标志实现（原硬编码 false 已修复，缺口 4/5 关闭） | `AiDialectBackendMessageConverter` PROP_STREAM、ILlmDialect 六向方法 | WI2/WI3 出口已覆盖流式（E-1 fixtures 流式 case 全绿） |
| ollama dialect 已注册 | `LlmDialectFactory`（openai/anthropic/gemini/ollama/responses） | WI6 本地后端首选 ollama（平台原生 dialect），次选任意 OpenAI-compatible 本地 server |
| 三家 agent 网关接入面 | opencode `options{baseURL,apiKey}`；ZCode `api{baseUrl,headers}`+显式头优先；dsh baseURL+credential-ref | 网关无需适配客户端，只需自身协议齐备 |

## 工作项说明

### WI1 设计文档完善

交付物（design 是规范性文档，按 `ai-dev/design/00-design-writing-guide.md` 写）：

1. ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md（已创建，2 轮独立评审通过）：
   - 三个 SPI 的 Java 契约与失败语义（`IGatewayTokenResolver` / `IUserModelCredentialResolver` / `IUserModelEntitlement`），全部 fail-closed，错误码走 `NopAiGatewayErrors` 规范形态；
   - 拦截器挂载链与 gateway.xml 装配示例（沿用既有 MOUNT CONTRACT：bean 注册≠生效）；
   - wire 编解码边界与 **Responses 前端的语义子集声明**（服务端 state / previous_response_id / encrypted reasoning 跨方言不保留，同方言透传保留）；
   - 缓存与失效（token→user、user+model→credential 的 TTL 键）、多实例部署约束（进程内 breaker/registry 的近似性声明）；
   - 安全要点：虚拟 key 只存 hash、token 不落日志、401/403 统一出口。
2. `docs-for-ai/03-modules/nop-ai-gateway.md` 增补多用户接入节（链接 design，≤3 行摘要，SSOT 不复制）。

出口：设计评审通过（独立审查 1 轮，`[Blocker|Major]` 清零）；与 `02-account-failover-requirement.md` 缺口清单对账无新增矛盾。

### WI2 消息 wire 编解码（实验先行）

实现：

- `ChatMessage` 增加 `parts: List<ContentPart>` 全角色通用结构化视图（text/reasoning/image/tool_call/tool_result），`getContent()` 保留兼容、dialect 转换 parts 优先 String 兜底；
- wire 双向编解码**补齐既有 ILlmDialect 六向方法**（不新建 `IOpenAiWireCodec`/`IAnthropicWireCodec` 平行接口——裁定见 plan 2670 D1），流式覆盖 tool 参数分片、usage 块、finish 归一；
- 修复 failover 需求缺口 4/5：`AiDialectBackendMessageConverter` 流式转换落地。

**E-1 round-trip 实验**（先于实现、驱动实现）：

1. 用三家 agent 对同一本地 LLM 后端（绕过网关直连）各录制 ≥3 组真实会话报文（普通问答 / tool_calls 多轮 / reasoning / 图片输入），存 ai-dev/testing/fixtures/（E-1 交付物，尚待创建）；
2. 以 wire 报文为输入过 codec 进 canonical 再回 wire，语义 diff 为零（允许字段序/未知字段透传差异，白名单化）；
3. 流式：录制 SSE 流，过 codec 累积器后与一次性响应比对语义等价。
出口：fixture 集入库为回归测试（JUnit），三家前端各至少 1 组流式 case 通过。

### WI3 OpenAI 兼容入口

- nop-ai-app（或 gateway 预置路由模型）暴露 `/v1/chat/completions`（SSE 透传 + 非流式）、`/v1/models`；
- error wire 映射：`ChatResponse.errorClassification/retryAfterMs/httpStatus` → OpenAI error JSON；
- 拦截器链占位：auth（WI4 前 = 现有白名单）→ credential（WI5 前 = 候选静态 key）→ failover（现有 `nopAiGatewayFailoverInterceptor`）。
出口：dsh/ZCode/opencode 以**共享静态 key**打通非流式 + 流式 + tool_calls 一轮（本步尚未接本地 LLM 也可用云后端或 ollama 冒烟）；`/v1/models` 返回聚合列表。

### WI4 鉴权 SPI

- `VirtualKeyTokenResolver`：`nop_ai_gateway_token` 表（token hash、userId、scope、过期、配额上限），fail-closed；
- `KeycloakJwtTokenResolver`：JWKS 本地缓存（TTL + kid 失效刷新）、iss/aud/exp 校验、`preferred_username`/`sub`→userId、`realm_access.roles`→roles；结果缓存 TTL = min(剩余寿命, 配置值)；
- 替换白名单：`AiAuthGatewayInterceptor` 的 key 判定改为按序尝试 resolver，无 resolver 适用即 401。
出口：单测（JWKS 用本地生成密钥对）+ E-3 集成实测（见下）。

**E-3 Keycloak 实测**：docker-compose 起本地 Keycloak，建 realm/client/test user；agent 侧以 client_credentials 或 password flow 取 JWT → 打网关 → 验证身份解析、过期 token 401、刷新后恢复。

### WI5 凭证与授权 SPI

- `nop_ai_user_account` 表（userId × provider/modelClass × accountKey/baseUrl/优先级/启停）+ 管理端 CRUD（WI7 出页面，本 WI 先出 DAO/BizModel）；
- `IUserModelCredentialResolver`：user 维度优先 → miss 回退平台默认（零回归）；解析结果缓存 (userId, modelClass, model)，`validUntil` 失效；外部发证接口适配器（HTTP 契约 + fail-closed）作为第二实现；
- `IUserModelEntitlement.filter(user, candidates)` 接入 `ModelClassRouter` 候选链（缺省 AllowAll 零回归）；
- failover 改造：换候选时每 attempt 调 resolver 填 `ChatOptions.accountKey/accountBaseUrl`（机制不变、来源动态化）；per-user 限额由虚拟 key 配额执行（`ConcurrencyRegistry` 键保持账号级，裁定见 03-multi-user-access-design.md §四.5）。
出口：单测覆盖回退与失效；两个测试用户路由到不同本地后端账号（与 WI6 联合验收）。

### WI6 本地 LLM 实测中转（本图核心验证项）

**E-2 端到端实测矩阵**（所有 case 记录进 `ai-dev/testing/`，含命令与输出）：

| # | 场景 | 前端 | 后端 | 验证点 |
|---|---|---|---|---|
| E-2.1 | 基础对话+流式 | opencode | ollama（本地模型） | SSE 透传、usage 回传、finish 归一 |
| E-2.2 | tool_calls 多轮 | ZCode（openai-compatible 指网关） | 本地 OpenAI-compatible server（如 llama.cpp/vLLM） | tool 参数分片重组、多轮执行闭环 |
| E-2.3 | 虚拟 key 接入 | dsh（baseURL=网关 + credential 头） | ollama | token→user→共享后端账号 |
| E-2.4 | Keycloak JWT 接入 | opencode（auth.provider 钩子取 JWT） | ollama | E-3 链路全通、过期 401 |
| E-2.5 | 多用户分账 | user-A + user-B | 本地后端 ×2（不同账号/端口） | 各自路由到授权后端、互不越权（WI5 联合） |
| E-2.6 | failover 中断流 | 任一 agent | 本地后端 ×2 | 杀掉主后端进程，流式首段缓冲后切备胎续传 |
| E-2.7 | 配额/并发 | 同一虚拟 key 并发打满 | ollama | 429/配额拒绝语义、错误 wire 正确 |

- 本地后端建议：首选 **ollama**（平台已有 ollama dialect 与 `{provider}.llm.xml`，配置面现成）；次选任一 OpenAI-compatible 本地 server（验证 WI2 的 wire codec 在非 ollama 方言下的正确性）。
- agent 侧配置样例（按 2026-12-22 调研核实的能力）随测试记录一并入库，作为 `docs-for-ai` 接入指南素材。
出口：矩阵 7 行全部 PASS 且记录落 `ai-dev/testing/`；失败项按 `00-bug-fix-note-writing-guide.md` 升级 bug 笔记。

### WI7 用量/配额/管理面收口

- per-user 用量记账（`ChatUsage` → 按 (userId, backend account, model) 聚合表）+ 虚拟 key 配额执行；
- 请求审计日志（脱敏：凭据/token 绝不落日志）；
- nop-ai-web 管理页：虚拟 key 自助生成（one-api 模式）、user-account 绑定 CRUD、用量报表；
- owner doc 与接入指南（三家 agent 配置样例）、`docs-for-ai/INDEX.md` / `source-anchors.md` 对账。
出口：管理端页面手工验收记录 + doc link checker 0 error。

## 决策门

| 门 | 内容 | 阻塞 |
|---|---|---|
| G-1 | wire codec round-trip 回归集（E-1 fixtures）全绿 | WI2 出口、WI3 入口 |
| G-2 | 三家 agent 以静态 key 打通 completions 流式 + tool_calls | WI4/WI5/WI6 入口 |
| G-3 | 两种 token 形态 E2E + 过期/无效 fail-closed | WI6 的 E-2.3/2.4、WI5 |
| G-4 | 多用户路由不越权 + 回退路径零回归（既有 `IChatService` 按类型注入方不受影响） | WI6 的 E-2.5、WI7 |
| G-5 | 实测矩阵 E-2 全 PASS（已满足：E-2.2 缺陷修复补测 PASS，见 plan 2674 Release Condition Note） | 本图 M3 收口 |

## 里程碑

- **★ M1「单用户通道」**：WI1+WI2+WI3+G-1/G-2 —— 三家 agent 经网关（静态 key）可达任一后端；
- **★ M2「多用户网关」**：WI4+WI5+G-3/G-4 —— 虚拟 key + Keycloak 两形态、多用户分账、failover 动态凭据；
- **★ M3「实测收口」**：WI6+WI7+G-5 —— 本地 LLM 全矩阵实测 + 用量配额管理面 + 文档收口。

## 边界与非目标

- 不做 Responses API 服务端 state 托管（`previous_response_id` 语义不跨后端保留，客户端须全量传历史——三家 agent 均如此，无实际损失）；Responses 仅作可选前端方言，另行切片。
- 不重做 failover/模型类路由本体（owner：`nop-ai-gateway-failover-roadmap.md`），本图只改其凭据来源。
- 多实例共享熔断/并发状态（集中化存储）不在本图，仅在 WI1 设计文档中作部署约束声明。
- Keycloak 仅作为 JWT issuer 实测对象，不做 Keycloak 侧改造。

## 风险

1. **wire codec 长尾**：三家 agent 对 tool/reasoning/image 的表达各有边缘 case（悬空 tool_use、reasoning 回放、跨模型剥离），E-1 fixture 集是唯一可信防线——fixture 不足不得进 WI3。
2. **本地 LLM 能力差异**：ollama 侧小模型对 tool_calls/reasoning 支持不完整，可能把协议问题误报为网关缺陷——E-2 各行需先有"直连后端（绕网关）"的对照组。
3. **零回归面**：`nopChatService` 是 `IChatService` 的 `ioc:default` bean，WI5 的新 bean 必须沿用 `autowire-candidate=false` + 显式装配模式（先例：`nopChatServiceFailoverAdapter`）。
4. **生成文件禁区**：`nop_ai_gateway_token`/`nop_ai_user_account` 涉及 ORM 模型属 Protected Area（plan-first），WI5 执行前需按规范走 model-first 流程并重生成 `_gen`。
