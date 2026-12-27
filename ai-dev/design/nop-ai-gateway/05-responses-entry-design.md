# 05 — /v1/responses OpenAI Responses API 外部入口设计

> 定位：本文是 nop-ai-gateway 对外新增 `/v1/responses` 入口（OpenAI Responses API wire）
> 的需求规格与架构决策，与 04-cost-aware-pricing-and-selection-design.md（成本维度）、
> 03-multi-user-access-design.md（per-user 授权）并列。代码层事实以源码为准；
> 入口组件集先例见 `/v1/chat/completions` 入口（测试 fixture
`nop-ai/nop-ai-gateway/src/test/resources/_vfs/nop/test/wi3-openai.gateway.xml`、
> `ai-gateway-defaults.beans.xml` 的 MOUNT CONTRACT 注释）。

## 一、问题与目标

网关现有对外入口只暴露 OpenAI Chat Completions wire（`/v1/chat/completions`、`/v1/models`）。
OpenAI Responses API 已成为上游生态的收敛形态（typed items、具名 SSE 事件、
`response.completed` usage 终帧），且 nop-ai 已具备完整 Responses 方言
（`ResponsesDialect`，注册于 `LlmDialectFactory`）。缺口：客户端若使用 Responses wire
SDK，无法经网关接入，必须降级改写为 chat.completions 调用。

目标：deployment gateway.xml 声明 `/v1/responses` POST route 即获得 Responses 入口，
零平台代码改动；auth / failover / 错误 wire / 双闸成本控制 / usage 记账全部经既有
`/v1/**` 拦截器链天然覆盖。**零回归**：不声明该 route 时网关行为与现状逐位一致；
backend 为 openai 的转译属 R2，不在最小可用承诺内。

## 二、术语

| 术语 | 定义 |
|------|------|
| frontend wire | 客户端 ↔ 网关的 API 形态；本入口 frontendLlm = `responses` |
| backend wire | 网关 ↔ 上游 provider 的 API 形态；由 route 命中的 llm 配置 apiStyle 决定 |
| 近透传 | frontend 与 backend 同为 responses wire 时经 dialect 往返的等构转换（非字节级直通） |
| 事件形态压缩 | converter 流式通道多 chunk merge 导致 Responses 具名事件被合并改形的问题（D3/R2） |

## 三、决策

### D1 入口挂载：gateway.xml route 声明，拦截器链零改动继承

`/v1/responses` 入口由 deployment gateway.xml 声明 route 承载：
`<route id="responses-entry" backendMessageConverter="RESPONSES_ENTRY" unwrapResponse="true">`
+ `<match path="/v1/responses" httpMethod="POST"/>` + 条件 `<streaming>`（body.stream，
与 openai-chat route 同一求值面）。auth / failover / error-wire 拦截器沿用既有
`/v1/**` match 声明，不新增拦截器——因此成本双闸预检（04-design D4/D5）、
usage 记账出口（`AiGatewayFailoverInterceptor` onStreamElement →
`UsageQuotaManager.captureStreamUsage` / recordSuccess 同位出口）、流式错误语义二分
全部天然覆盖，无第二套记账/鉴权链。

**拒绝**：为该入口新开独立网关实例或新拦截器链（双闸与记账将出现第二事实源，
成本/配额语义漂移）；拒绝在平台 nop-gateway 内硬编码 `/v1/responses` 路由
（入口集是 deployment 配置面，MOUNT CONTRACT 既有裁定）。

### D2 converter：bean 命名约定扩展，零平台代码

新增 bean `nopBackendMessageConverter_RESPONSES_ENTRY`（类
`ResponsesEntryBackendMessageConverter`，落 nop-ai-gateway），经
`RouteExecutor.getConverter` 既有 bean-name 约定
（`"nopBackendMessageConverter_" + route.getBackendMessageConverter()`）解析——
该扩展点是平台既有机制，本次不改任何 nop-gateway 代码。

converter 形态与 `OpenAiEntryBackendMessageConverter` wrapper 同构：
- frontendLlm 固定 `responses`；delegate 注入
  `nopBackendMessageConverter_AI_DIALECT_RESPONSES`（plan 2691 修复：delegate 的
  frontendLlm 必须 = responses——若复用 openai frontend 的 AI_DIALECT，
  `/v1/responses` 请求体按 messages 形态解析，input items 静默丢空，request 方向
  转换失效；由 vision stub e2e 暴露后修复，plan 2691 Phase 3）；
- backend 侧不做固定绑定——per-request 动态 dialect 通道（failover 拦截器按 route 的
  llm 配置 apiStyle 写入 properties）自然分派：backend=responses 时近透传，
  backend=openai/anthropic 等时经 dialect 双向转译（转译的正确性承诺见 D3 分阶段）；
- 请求方向 `parseRequestBody(responses) → ChatRequest → buildBody(backend)`，
  非流式响应 `parseResponse → buildResponse(responses)`——均在
  `AiDialectBackendMessageConverter` 既有链内，wrapper 仅承担上游非 2xx 的
  错误规范化出口（OpenAiErrorWire 同构，形态见 D4）。

**拒绝**：frontend 复用 `openai` dialect + 请求体字段别名映射（Responses typed items
与 messages 语义不等构，别名层不可维护）；拒绝为 responses 入口另立
converter 接口（`IBackendMessageConverter` 三方法契约足够）。

### D3 组合分阶段：R1 仅承诺 backend=responses

- **R1（本设计的最小可用承诺）**：backend apiStyle=responses，近透传 +
  usage 记账。backend 非 responses 时**显式 fail-loud**：converter 在
  `toBackendRequest` 检测 per-request backend apiStyle ≠ responses 时抛
  `NopException`（module 级错误码，HTTP 映射为既有 error-wire 形态），
  不做静默降级转译——转译正确性未承诺前，静默转译即静默丢语义
  （typed items / reasoning / 事件形态）。
- **R2**：backend=openai 转译。核心实现取向裁定：Responses 具名事件
  （`response.created` / `response.output_text.delta` / `response.completed` 等）
  与 chat.completions chunk 之间的转换必须**逐事件直通或多事件枚举**，不得落入
  `toFrontendStreamChunk` 的多 chunk merge 压缩通道——merge 会把多个 Responses
  事件合并为单 wire chunk，破坏事件的 `type`/`sequence_number`/`item_id` 一致性
  （chat.completions 场景该 merge 是必要的，Responses 场景事件是一等公民）。
  具体通道选型（绕过 merge 或 converter 侧枚举返回多元素）在 R2 plan 裁定。
- **R3（已激活，plan 2691）**：图片（vision）parts 已支持——请求侧
  `parseRequestBody` 独立解析白名单 `input_text`/`input_image`（`image_url` 字符串或
  `{url, detail}` 对象，`data:` 前缀 → `imageOfData`，否则 `imageOfUrl`；未知型/
  响应型 `output_text`/`summary_text` 出现在请求通道 fail-loud；assistant 历史带图
  显式拒绝；`extractContentText` 保持 text-收集语义不动，被响应解析通道复用）。
  输出侧 user 消息存储型 parts 编码：text → `input_text`、image → `input_image`
  （`image_url` 字符串 + 可选 `detail`，保序）；audio 等 非 text/image parts 仍
  fail-loud。chat 入口（OpenAiDialect 双向）已有能力不变；**input_audio / file 与
  多模态输出（ChatStreamChunk image 通道）仍留演进项**。

**拒绝**：R1 即承诺任意 backend 组合（未验证的转译承诺 = 静默语义丢失）；
拒绝把 fail-loud 做成可配置开关（未承诺能力不提供 opt-in 幻觉）。

### D4 错误 wire：复用 OpenAiErrorWire 与既有错误 mapper

错误形态与 `/v1/chat/completions` 入口同构 `{"error": {...}}`：
- 非 2xx 上游响应：wrapper converter 错误规范化路径（`parseErrorResponse` →
  `OpenAiErrorWire.toErrorResponse`），与 OPENAI_ENTRY wrapper 先例一致；
- 网关侧错误（auth 拒绝 / 双闸拒绝 / 饱和 fail-loud / R1 组合 fail-loud）：
  复用 `nopGatewayErrorResponseMapper_<routeId>` bean 命名约定 +
  `nopAiOpenAiErrorWireInterceptor` 流式终止出口，零新增 mapper；
- 流式终止错误 unwrap seam：`StreamingProcessor.unwrapTerminalErrorElement` 以
  `{"error":` JSON 前缀判定解包——Responses 错误 wire 采用同前缀，该 seam
  兼容，无需改动。此判定为字符串前缀契约，若未来 Responses 错误形态
  演进出非 `{"error":` 开头的合法错误 wire，属该 seam 的既有限制，届时
  在本节原地更新裁定。

**拒绝**：为 responses 入口定义独立 error wire 形态（客户端生态的错误解析面
`{"error":` 已统一，双形态徒增排障成本）。

### D5 记账与成本：链路复用，一处形态差异须核实

usage 归一链既有闭环：后端 `response.completed` 事件 →
`ResponsesDialect.parseStreamChunk` 归一（`parseUsageFromResponses`：
input/output/total_tokens + cached_tokens）→ ChatStreamChunk.usage →
前端 `buildStreamChunk` 回填（usage 编进 `response.completed` 的
`response.usage`，`ResponsesDialect` :690-700 已实现）→ 记账出口捕获。

成本维度零改动继承：04-design 的双闸预检在 auth/failover 拦截器链上按 route 维度
执行，**但 precheck 估参与记账对 wire 形态有一处依赖（R2 偏离已修正）**：`AiGatewayFailoverInterceptor.messagesOf` 读 `data.messages`，Responses 请求体是 `input`（无 messages）——若不归一，钱包信用闸预检的 input 估算恒 0（超额请求可过预检、事后透支记账）。**裁定：`extractUsageTotals`（流式捕获 + 非流式 recordUsage + 审计 usage 三消费方的单一收口）扩展为双形态回退读取**——`responses` 形态读顶层 `response` 之 `usage` 嵌套与 `input_tokens/output_tokens` 键名；`chat` 形态键名（顶层 usage + prompt/completion_tokens）优先且互不误读（两形态无同名字段冲突，已核实）。同时 **input 归一读取**：预检估算取 `data.input`（responses）或 `data.messages`（chat）序列化长度——单一收口修复 precheck/estIn/记账/审计四面。

**前提核实项（R1 实施必须验证，存在已知形态差异）**：流式记账捕获
`UsageQuotaManager.extractUsageTotals` 现读取「顶层 `usage` 键 +
`prompt_tokens`/`completion_tokens`/`total_tokens` 键名」，而 responses 前端
wire 的 usage 位于 `response.completed` 事件的 `response.usage` 嵌套且键名为
`input_tokens`/`output_tokens`。两端形态当前**不匹配**——若不补归一读取分支，
流式 usage 将按 0 记账（静默）。R1 范围包含：为 capture 链补 responses wire
形态的归一读取（含嵌套解包与键名映射），或裁定等价方案；非流式路径
（`recordUsage` 读 `data.usage`）同口径核实。此为 R1 验收断言，不是可选项。

### D6 已知缺口显式声明

1. **事件形态生成侧**：`ResponsesDialect.buildStreamChunk` 未生成
   `response.in_progress` / `response.failed` / `response.incomplete` 事件，
   亦缺 `sequence_number` / `item.id` 字段——近透传形态不完整（功能可用但事件集
   为子集）。补齐属 R2 转译范围，随转译裁定一并收敛。
2. **parts 非文本**：fail-loud（`assertNoNonTextParts`）。R3（plan 2691）后：
   user 图片 part 支持编解码；audio 等 仍 fail-loud（测试锚定
   `TestDialectPartsFailLoud` 锚点已更新为 audio）。
3. **SSE `event:` 行**（已核实，review 修正）：nop-gateway `GatewayHttpFilter.serializeStreamElement`
   对 Map 元素只发 `data: {json}\n\n`，**无 event: 再生机制**（event: 行仅在上游 String
   透传快径存留，converter 变换路径元素恒为 Map → 具名事件行丢失）。R1 裁定：**接受
   data-only 输出**——OpenAI 官方 SDK 与主流客户端按 payload 内 `type` 字段分派事件，
   data-only 兼容；`event:` 行再生（平台出口扩展）列为演进项，不破坏 D1「零平台代码」
   （plan 2690 Phase 1 源码核实：GatewayHttpFilter.serializeStreamElement —— Map 元素恒
   `data: {json}\n\n`，`event:` 行仅在上游 String 透传快径存留，与本段结论一致）

## 四、组件与数据流

```mermaid
flowchart LR
    C[客户端\nResponses wire] -->|POST /v1/responses| AUTH[auth 拦截器\n/v1/** match 既有]
    AUTH --> PRE[双闸预检\ntoken 闸 → 钱包闸\n04-design 既有]
    PRE --> FO[failover attempt 循环\nper-request apiStyle properties]
    FO --> CVT[RESPONSES_ENTRY converter\ndelegate AI_DIALECT_RESPONSES]
    CVT -->|backend=responses R1| UP1[上游 Responses 后端]
    CVT -.->|backend=openai R2| UP2[上游 chat 后端]
    UP1 --> REC[recordUsage / captureStreamUsage\nD5 归一核实项]
    REC --> AGG[(usage aggregate\n+costCredit 既有)]
```

模块归属：converter bean 落 nop-ai-gateway（OPENAI_ENTRY 同位）；`ResponsesEntryBackendMessageConverter`
与既有 wrapper 共享错误规范化路径；nop-gateway 平台零改动（bean-name 扩展点 + 既有
unwrap seam 均为现状）。

## 五、边界与非目标

- backend=openai 转译的正确性承诺（R2）；
- input_audio / file 等非 text/image parts（image 已由 R3 支持并验证，见
  `ai-dev/testing/2026-12-27-image-live-test.md`）；
- 字节级 Responses 透传（本入口是 dialect 等构转换，不承诺 wire 逐字节一致；
  事件子集差异见 D6.1）；
- Responses 侧 server-side 状态（`store`/`previous_response_id`）：方言层固定
  `store=false` 多轮回放靠 input 序列，网关不代维护会话状态；
- 独立鉴权 / 独立记账 / 独立错误 wire（D1/D4/D5 全部复用）。

## 六、演进项（显式 deferred）

1. R2：backend=openai 转译 + buildStreamChunk 事件集补齐
   （in_progress/failed/incomplete、sequence_number/item.id）；
2. R3 残余：input_audio / file parts 与多模态输出（ChatStreamChunk image 通道）。
   （图片 stub e2e + live 验证已随 plan 2691 Phase 3/4 关闭：responses 入口
   vision stub e2e 绿 + llama-server vision 双入口 live 记录
   `ai-dev/testing/2026-12-27-image-live-test.md`；原 request 方向 frontend dialect
   装配缺陷已修复。）
3. backend=anthropic/gemini 等其余组合按需评估（未承诺）。

## 相关文档

- `04-cost-aware-pricing-and-selection-design.md`（双闸与记账语义，本设计零改动继承）
- `03-multi-user-access-design.md`（per-user 授权，拦截器链前置）
- `docs-for-ai/03-modules/nop-ai-gateway.md`（使用文档 owner；落地后入口清单补 `/v1/responses` 行）
- `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C9 条目为本设计的落地 WI）
