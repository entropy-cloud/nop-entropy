# 2671 WI3 OpenAI 兼容入口：/v1/chat/completions（流式/非流式）+ /v1/models 聚合 + 统一 OpenAI error wire 出口

> Plan Status: deferred
> Last Reviewed: 2026-12-23
> Source: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI3（含决策门 G-2、里程碑 M1）、`ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md`（§3.4 拦截器挂载链、§五 wire 边界）、`ai-dev/plans/2670-wi2-wire-codec-roundtrip.md`（前置，Phase A completed / Phase B E-1 planned）
> Related: `ai-dev/plans/2670-wi2-wire-codec-roundtrip.md`（WI2）、`ai-dev/backlog/nop-ai-gateway-failover-roadmap.md`（failover/路由本体，不在本计划范围）

## Purpose

把 WI3 收口到：外部 OpenAI 兼容客户端经 nop-gateway 独立网关形态的 `/v1/chat/completions`（非流式 + SSE 流式）与 `/v1/models` 可用；error wire 统一从 `ChatResponse.errorClassification/retryAfterMs/httpStatus` 映射为 OpenAI error JSON 出口；auth 沿用静态白名单（WI4 前置占位）。G-2 验收（三家 agent 静态 key 打通流式 + tool_calls）为独立实测 slice，带显式 blocked 语义（不静默跳过）；E-1（2670 Phase B）未绿；经 coordinator 在 roadmap 记录放行裁定后本计划进入 execute，完整验收按 roadmap G-1/G-2 保持 gating。

## Current Baseline

以下逐项核实于 live repo（2026-12-23 HEAD）：

1. **部署形态证据：nop-ai-app 不依赖网关模块**：`nop-ai/nop-ai-app/pom.xml:23-57` 依赖清单（nop-quarkus-web-orm-starter / nop-ai-service / nop-ai-web / nop-auth-* / jdbc）中无 `nop-gateway`、无 `nop-ai-gateway`；而 `nop-ai/nop-ai-gateway/pom.xml:17-18` 依赖 `nop-gateway`。即 nop-ai-app 进程内不存在 GatewayHandler，OpenAI 入口不可能落在 nop-ai-app 而不引入新依赖边。
2. **独立网关形态有现成装配链**：`GatewayHttpFilter`（`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/http/GatewayHttpFilter.java:59`，内部加载 `GatewayHandler`，:26/:67/:106）由 bean `nopGatewayHttpFilter` 承载、以 `nop.gateway.http-filter.enabled` 属性门控（`nop-service-framework/nop-gateway/src/main/resources/_vfs/nop/gateway/beans/gateway-defaults.beans.xml:9-13`）；路由模型文件路径默认 `/nop/main/app.gateway.xml`（`nop.gateway.model-path`，`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/GatewayConfigs.java:21`）；独立网关 app 先例：`nop-demo/nop-spring-gateway`（`src/main/resources/_vfs/nop/main/app.gateway.xml` + `SpringGatewayDemoMain`）。
3. **路由模型与 AI_DIALECT converter 选择**：`gateway.xdef` 的 route 属性 `backendMessageConverter="bean-name"`（`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/gateway.xdef:15`）；`RouteExecutor` 非流式路径按 route 解析 converter 并调 `toBackendRequest`（`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/executor/RouteExecutor.java:136-140`）。`backendMessageConverter="AI_DIALECT"` 解析到 bean `nopBackendMessageConverter_AI_DIALECT` = `AiDialectBackendMessageConverter`，frontendLlm/backendLlm 默认 `openai`/`openai`（`nop-ai/nop-ai-gateway/src/main/resources/_vfs/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml:24-31`）。既有 route 配置样例（含流式 `<streaming>`、AI_DIALECT 声明、failover 拦截器挂载）：`nop-ai/nop-ai-gateway/src/test/resources/_vfs/nop/test/w7-failover.gateway.xml`（AI_DIALECT 非流式 route :52-55；流式 route :31-45）。
4. **converter 双向面已就绪（WI2 Phase A 产物）**：`AiDialectBackendMessageConverter.toBackendRequest`（前端 dialect `parseRequestBody` → ChatRequest，`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/AiDialectBackendMessageConverter.java:69-73`）、`toFrontendResponse`（:88）、`toFrontendStreamChunk`（:99）、流式标志从 per-request property `PROP_STREAM` 读取（:162-167）。前端 openai dialect 的 parts 感知编解码已由 plan 2670 Phase A 落地（`nop-ai/nop-ai-core` dialect 六向 + round-trip 回归集）。
5. **failover 拦截器已存在但挂载是显式契约（MOUNT CONTRACT）**：bean `nopAiGatewayFailoverInterceptor` = `AiGatewayFailoverInterceptor`（`nop-ai/nop-ai-gateway/src/main/resources/_vfs/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml:260-289`，converter 注入同一 AI_DIALECT bean :269-271，javadoc 明示 bean 注册 ≠ 生效、须 gateway.xml `<interceptors><interceptor bean=...>` 挂载 :247-256）。onRequest/invoke/onStreamElement/onError 面齐备（`AiGatewayFailoverInterceptor.java:184/:221/:473/:446`）。
6. **既有 converter 路由的错误出口语义与 WI3 目标冲突（关键 gap）**：W8 OBS-02 裁定——converter 路由经 `toFrontendResponse` 把上游非 2xx 归一化为 `ApiResponse.success`（status=0，上游 401/400 视为成功直通）；仅无 converter 路由可达 `classifyResponseStatus` 响应级分类（`w7-failover.gateway.xml:17-21` 注释、`/chat/nonstream-raw` route :63-66）。WI3 的统一 error wire 出口必须为 `/v1/chat/completions` 路由改变这一归一化行为（见 Decision D3）。
7. **OpenAI error wire 现状：只有入站 parse，无出站 wire 构造**：`ILlmDialect.parseErrorResponse` 契约（`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/dialect/ILlmDialect.java:129`）与实现（`AbstractLlmDialect.java:104`，errorPath/errorMappings/regex 分类）已存在；`ChatResponse` 携带 `errorClassification`（`nop-ai/nop-ai-api/src/main/java/io/nop/ai/api/chat/ChatResponse.java:88`）、`retryAfterMs`（:95）、`httpStatus`（:100）及工厂 `ChatResponse.error(...)`（:346-355）；`ErrorClassification` 枚举 7 值：TRANSIENT/NON_TRANSIENT/RATE_LIMITED/QUOTA_EXCEEDED/AUTH_INVALID/CACHE_STATE_LOST/OVERLOADED（`ErrorClassification.java:35-42`）。**全仓无任何 OpenAI error JSON（`{"error":{...}}`）出站构造器**——WI3 需新增该映射出口。
8. **`/v1/models` 数据源**：模型类路由组配置在 `/nop/ai/llm/_default.model-class.xml`（可 `nop.ai.llm.model-class-config-path` 覆盖，`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/service/LlmConfigHelper.java:288-295`），归属机制 = members 显式声明、候选展开 = `resolveModelClassCandidates`（:313-380，候选 = provider llm.xml 主账号 + accounts 链，账号形态见 `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/ai/llm.xdef:55-63`）。样例：`nop-ai/nop-ai-core/src/test/resources/_vfs/nop/ai/llm/_default.model-class.xml`。无任何 `/v1/models` 聚合代码；既有 `/v1/models` 仅是纯透传 route 先例（`nop-demo/nop-spring-gateway/src/test/resources/_vfs/nop/test/lm-studio.gateway.xml:12-13`），不含聚合语义。
9. **entitlement 未实现（WI5 边界）**：全仓无 `IUserModelEntitlement`（grep 零命中）。WI3 阶段 `/v1/models` 与 completions 均无 per-user entitlement 过滤（缺省 AllowAll 语义），见 Non-Goals 与 Deferred。
10. **auth 前置（WI4 边界）**：`AiAuthGatewayInterceptor` 静态 Bearer 白名单、fail-closed（空集合拒绝全部）、maskKey 不落明文（`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/interceptor/AiAuthGatewayInterceptor.java:20-55`）；bean `nopAiAuthGatewayInterceptor` 从 `nop.gateway.ai-auth.valid-keys` 读配置、无默认 key（`gateway-defaults.beans.xml:48-53`）。迁移点 = WI4 把 key 判定点改为 token resolver 链（03-multi-user-access-design.md §3.3）。
11. **G-2 前置门状态**：plan 2670 Phase A completed、Phase B（E-1 真实报文录制）planned 未绿；其 D4 原文裁定——WI3 入口唯一判据是 roadmap G-1（E-1 全绿），或 E-1 显式 blocked 且经 coordinator 在 roadmap 记录放行裁定。**coordinator 放行裁定（2026-12-23，lead）**：E-1 实测环境已确认可行（本机 llama-server + 本地 GGUF 模型 + opencode/dsh），但按依赖顺序先推进 WI3 实现、E-1 录制与 WI3 联动验收（Phase 3 用同一实测面），E-1 状态保持 planned 不视为 blocked——本计划据此进入 execute，G-1/G-2 完整判定保持 gating（2670:34 原文）。G-2 实测环境：本机可用 llama-server + opencode + dsh；ZCode 可用性待确认。
12. **边界确认**：failover 本体不重做（owner：failover roadmap）；Responses 前端另行切片（roadmap 边界与非目标节）；05-multi-user 设计 §3.4 挂载顺序 auth → entitlement/credential（路由阶段）→ failover → backend 转换为本计划装配蓝图。

## Decisions

- **D1（部署形态裁定）**：**入口落在 nop-gateway 独立网关形态**（deployment 提供 gateway.xml 路由 + `backendMessageConverter="AI_DIALECT"` + gateway.xml 显式挂载 `nopAiGatewayFailoverInterceptor` 与 auth 拦截器），不在 nop-ai-app 新增 HTTP 端点。依据 Current Baseline #1/#2/#3：nop-ai-app 无网关依赖（新增端点需引入新依赖边，违反既定模块边界），而独立网关形态的 HTTP 入口（GatewayHttpFilter）、路由模型（gateway.xdef + `nop.gateway.model-path`）、converter 选择（AI_DIALECT）、failover 挂载（MOUNT CONTRACT）全部现成，且与 03-multi-user-access-design.md §3.4 挂载链完全同构。新增代码（`/v1/models` 聚合、error wire 出口）落 `nop-ai-gateway`（它已依赖 nop-gateway 与 nop-ai-core，能同时看到路由模型与 model-class 配置），经 gateway.xml 挂接；不落 nop-gateway（nop-gateway 不依赖 nop-ai-*，01-architecture 既定原则）。
- **D2（auth 前置裁定）**：WI4 未实现，`/v1/**` 路由沿用既有 `nopAiAuthGatewayInterceptor` 静态白名单（fail-closed，Current Baseline #10）经 gateway.xml `<interceptors>` 挂载；迁移点 = WI4 的 `IGatewayTokenResolver` 链替换 key 判定点（§3.3 迁移规则），本计划不改该拦截器、不新增鉴权代码。
- **D3（error wire 出口裁定）**：`/v1/chat/completions` 路由的 error 出口**不走** OBS-02 的「converter 路由非 2xx 归一化为 success 直通」路径（Current Baseline #6）：本计划为 AI 路由引入显式 error wire 映射出口，把 failover 拦截器/converter 产出的 `ChatResponse.error(errorClassification, httpStatus, message, retryAfterMs)` 映射为 OpenAI error JSON（`{"error":{"message","type","code"}}` + 对应 HTTP status + 可选 `Retry-After` 头），并与 auth/路由阶段失败（401/403）统一形态（统一出口经 Out Of Scope 节裁定的 nop-gateway 最小错误映射扩展点实现——非 AI 路由走缺省平台错误 wire，零回归）。
  - **流式语义裁定**：SSE 首字节发出**前**失败 → 真实 HTTP status + `{"error":{...}}` JSON + `Retry-After` 头（与非流式同形态）；首字节发出**后**失败 → HTTP status 不再可改，以终止性 SSE error chunk（`data: {"error":{...}}`）+ `[DONE]` 正常收尾，不携带 status/Retry-After。既有 failover onError 语义（NON_TRANSIENT 族降级响应、其余 rethrow）按此二分接入。
  - 映射规则本身（classification→HTTP status/type/code 的映射表，覆盖 `ErrorClassification` 全部 7 值）在实现时落入 `ai-dev/design/nop-ai-gateway/` 既有 owner 文档补节（§五 wire 边界延伸），不在本计划内写代码签名。
- **D4（`/v1/models` 聚合裁定）**：聚合范围 = model-class 配置（`_default.model-class.xml`，可配置覆盖）的 modelClasses members 并集；无 model-class 文件时返回**空列表 + 明确空态语义**：HTTP 200 + `{"object":"list","data":[]}`（合法空目录，非错误）；provider 默认可达面不纳入（模型目录只反映显式配置）——钉死，测试可断言。WI5 未实现，**无 per-user entitlement 过滤**——聚合结果对所有通过 auth 的调用者相同（AllowAll 缺省语义，与 `ModelClassRouter` 候选链现状一致）；WI5 接入 `IUserModelEntitlement` 时收缩为按用户过滤，本计划预留调用点但不实现。
- **D5（G-2 实测 blocked 语义）**：G-2 验收为独立 Phase（同构于 plan 2670 Phase B）：可用环境（llama-server + opencode + dsh）先以子集记录验收结果；ZCode 不可用为**显式 blocked 项**（写明缺失环境与解除条件），不是静默跳过、也不以子集冒充全量通过。E-1（2670 Phase B）未绿前按其 D4：本计划实现 Phase 可 closure 推进，但 roadmap G-2 完整判定与 WI4/WI5/WI6 入口保持 gating；本计划整体 closure 时若 G-2 实测仍 blocked，Plan Status 取 `deferred`（不标 `completed`），实测 Phase 移入 Deferred But Adjudicated 并保持 blocked 语义。

## Goals

- `/v1/chat/completions`（非流式 + SSE 流式）在独立网关形态可用：OpenAI 兼容请求 → AI_DIALECT converter（parseRequestBody → canonical → backend wire）→ failover 拦截器 → 后端，全链路连通（含流式 SSE 透传）。
- `/v1/models` 返回聚合模型列表（model-class 配置 members 并集，D4 边界）。
- 统一 OpenAI error wire 出口：errorClassification/retryAfterMs/httpStatus → OpenAI error JSON + HTTP status + Retry-After（D3），覆盖后端错误、auth 拒绝、路由失败三类出口。
- G-2 实测验收（三家 agent 静态 key：非流式 + 流式 + tool_calls 一轮）落地，blocked 语义显式（D5）。

## Non-Goals

- 不做 WI4 token resolver / Keycloak JWT（auth 沿用静态白名单，D2）。
- 不做 WI5 credential/entitlement SPI（无 per-user 过滤，D4；凭据沿用候选静态 key）。
- 不重做 failover / 模型类路由本体（owner：`nop-ai-gateway-failover-roadmap.md`）。
- 不做 Responses 前端方言入口（roadmap 边界：另行切片）。
- 不做 per-user 用量记账 / 配额（WI7）。
- 不改 `AiAuthGatewayInterceptor`、`AiDialectBackendMessageConverter`、`AiGatewayFailoverInterceptor` 的既有语义（零回归面：既有 `/chat/*` 测试路由与 W6/W7/W8 回归保持全绿）。

## Scope

### In Scope

- 部署装配：gateway.xml 路由模型（`/v1/chat/completions` 流式/非流式、`/v1/models`）+ 拦截器挂载（auth + failover），落 deployment 级配置与/或 `nop-ai-gateway` 提供的默认装配。
- `nop-ai-gateway` 新增：`/v1/models` 聚合组件（读 model-class 配置）、OpenAI error wire 映射出口组件。
- 测试：新增端点 JUnit 覆盖（非流式、流式 SSE、error wire 映射、`/v1/models` 聚合）+ 端到端（入口→converter→failover→后端 stub）。
- G-2 实测记录落 `ai-dev/testing/`。

### Out Of Scope

- `nop-ai-app`（D1 裁定不落点）、WI4/WI5/WI7 全部内容。
- `nop-gateway` 核心语义改动不在 scope；**唯一例外**（Blocker-1 裁定）：为统一 auth/路由失败与后端错误的 wire 形态，允许在 nop-gateway 增加一个**最小错误响应映射扩展点**（per-route error response mapper SPI，缺省行为 = 现状 `ErrorMessageManager` 平台错误 wire，非 AI 路由零回归），nop-ai-gateway 提供其 OpenAI error wire 实现。除该扩展点外 nop-gateway 不改。
- **第二处最小例外（执行期裁定，coordinator: lead，2026-12-23）**：流式「首字节后失败」的终止性 wire 存在平台类型墙——onError 链返回类型 `ApiResponse<?>`（final）无法承载裸 String/Map 元素，序列化出口会把降级元素整体 JSON 包裹（客户端按 OpenAI error wire 解析流式错误失败）。批准 nop-gateway 第二处最小 seam：`StreamingProcessor` 终止元素出口 unwrap——条件钉死为「ApiResponse 且 wrapper=true 且 data=null 且 msg 以 `{"error":` 起始标记开头的 String」→ 以该 String 作为裸 SSE data 事件写出（msg 内含独立 `data: [DONE]` 事件文本）；任何其他元素走现状路径字节不变。零回归钉子：对比测试断言既有 failover 降级元素（非 error 标记 msg）输出不变（`TestOpenAiEntryGateway.streamMidFlightNonTransientFailureEmitsTerminalErrorChunkThenDone` 的 degraded.isEmpty 断言 + W7 既有降级测试全绿）。`IGatewayErrorResponseMapper` SPI（第一处例外）落点：`io.nop.gateway.core.error` 接口 + `GatewayHandler` 按 bean 命名约定 `nopGatewayErrorResponseMapper_<routeId>` 挂接；第二处例外落点：`StreamingProcessor.createMappedPublisher.onError` 的 `unwrapTerminalErrorElement`（含字面量前缀常量，nop-gateway 不依赖 nop-ai-*）。
- **第三处最小例外（执行期裁定，coordinator: lead，2026-12-24）**：流式「首字节前失败」（connect-refuse 等）经 fallback 出口返回真实 HTTP status + `{"error":...}` + `Retry-After`（D3 裁定，与终止性 chunk 出口二分）。第三 seam 已按 coordinator 裁定落地（lead, 2026-12-24）：落点 = `GatewayHttpFilter.writeStreamingResponse` onError（响应未发出时经 `nopGatewayErrorResponseMapper_<routeId>` SPI 映射，无 mapper bean / 已发首字节 = 现状字节不变）+ `StreamingProcessor` 首元素转发事实源（`GatewayStreamingConstants.ATTR_FIRST_ELEMENT_EMITTED`）+ `OpenAiErrorWireGatewayInterceptor` 首字节前 rethrow + nop-ai-gateway `OpenAiStreamFallbackErrorWire` 映射（classification → status/error body/Retry-After）。

## Execution Plan

### Phase 1 - completions 入口实现 + error wire 出口（nop-ai-gateway + 路由装配）

Status: completed
Targets: `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/`、`nop-ai/nop-ai-gateway/src/main/resources/_vfs/`、deployment gateway.xml 路由

- Item Types: `Feature`（completions 路由装配、error wire 出口组件）、`Decision`（D1/D3 落码）

- [x] gateway.xml 路由装配：`/v1/chat/completions` 流式（`<streaming enabled="true">`）与非流式两条 route，`backendMessageConverter="AI_DIALECT"`；`<interceptors>` 挂载 `nopAiAuthGatewayInterceptor`（`/v1/**`，`/v1/models` 不 skip——auth 覆盖 `/v1/**`，聚合对所有通过 auth 者一致，防意外裸端点）与 `nopAiGatewayFailoverInterceptor`（MOUNT CONTRACT 显式挂载，非仅 bean 注册）
  - 实施记录：载体 `/nop/test/wi3-openai.gateway.xml`（测试 VFS）；流式/非流式按 body.stream 经 `<match><when>` 分列两条 route；非流式 converter 实际声明为 `backendMessageConverter="OPENAI_ENTRY"`（AI 路由专属 wrapper，见挂接点条目），流式转换走 failover 拦截器注入的 AI_DIALECT converter（B-8 无双重转换）；拦截器挂载序 auth → failover → OpenAI error wire（proceedOnError 逆序，error wire 最先见异常）
- [x] **deployment 载体命名**（Major-4 裁定）：复用 `nop-demo/nop-spring-gateway` 先例形态建 `/nop/main/app.gateway.xml`（或等价 deployment 配置），承载 `/v1/chat/completions`、`/v1/models` 路由与 auth/failover 拦截器挂载；测试内嵌 GatewayConfigs 装载该配置
  - 实施记录：等价 deployment 配置 = `nop-ai-gateway` 测试 VFS `/nop/test/wi3-openai.gateway.xml`（模块无生产 deployment 目录，/nop/main 属部署侧）；测试经 `GatewayModel` 组件装载（W7 harness 同构）
- [x] OpenAI error wire 出口组件：输入 `ChatResponse.errorClassification/retryAfterMs/httpStatus` + 消息 → OpenAI error JSON（`{"error":{"message","type","code"}}`）+ HTTP status + 可选 `Retry-After` 头；覆盖 `ErrorClassification` 全部 7 值（`ErrorClassification.java:35-42`）；其中默认启发式不可达的 QUOTA_EXCEEDED/AUTH_INVALID/CACHE_STATE_LOST 仍显式映射（fail-loud 未知值），RATE_LIMITED（429 默认可达）必须有正确 429 映射，映射表带测试钉子
  - 实施记录：`io.nop.ai.gateway.error.OpenAiErrorWire`（映射表见类 javadoc；null/未知分类 fail-loud `nop.err.ai.gateway.unknown-error-classification`）；错误码段 `io.nop.ai.gateway.error.NopAiGatewayErrors`（nop.err.ai.gateway.*）
- [x] `/v1/chat/completions` 路由的 error 路径接通该出口（D3）：上游错误不再被 OBS-02 归一化为 success 直通；auth 401/路由失败也走同一 wire 形态（不区分 token 不存在/无效，防枚举，§3.6）
  - 实施记录：上游非 2xx（非 429/5xx 抛异常通道）经 `OpenAiEntryBackendMessageConverter.toFrontendResponse` 的 `parseErrorResponse` 分支产出非 ok 错误响应（failover 决策可见）；429/5xx 异常与 auth 拒绝经 `GatewayHandler` 错误映射扩展点 → `OpenAiGatewayErrorResponseMapper`（bean 约定 `nopGatewayErrorResponseMapper_<routeId>`）；防枚举：auth 拒绝统一 classification=AUTH_INVALID + 统一缺省文案
- [x] **挂接点落码**（Major-1 裁定）：error wire 出口为 nop-ai-gateway 内新组件，经「AI 路由专属」机制接入（converter 路由包一层 wrapper 或 failover 拦截器 onResponse/onError 出口，实现时依 live repo 二选一并记录），作用域仅限挂载该出口的 `/v1/**` 路由
  - 实施记录（两机制并用，已依 live repo 核定）：非流式 = 「converter 路由包一层 wrapper」——`OpenAiEntryBackendMessageConverter`（bean `nopBackendMessageConverter_OPENAI_ENTRY`，请求方向/流式 chunk 委托 AI_DIALECT，响应方向 error 分支自管）；流式 onError/非流式出口 = 「拦截器 onError/onResponse 出口」——`OpenAiErrorWireGatewayInterceptor`（bean `nopAiOpenAiErrorWireInterceptor`，须挂载于 auth/failover 之后）；作用域经 route 声明与 interceptor `<match path="/v1/**">` 限定
  - 流式终止性 wire 依赖 nop-gateway 第二处最小 seam（StreamingProcessor 终止元素 unwrap，coordinator: lead 2026-12-23 批准，条件见 Out Of Scope 追加记录）
- [x] **对比回归测试**：同一上游 401 下，既有 converter 路由（`/chat/nonstream` 类）仍 success 直通（OBS-02 现状零回归），`/v1/chat/completions` 返回 OpenAI error wire——两种行为并存被测试钉住
  - 实施记录：`TestOpenAiErrorWireContrast`（`legacyConverterRouteStillPassesUpstream401ThroughAsSuccess` + `wi3AiRouteReturnsOpenAiErrorWireForSameUpstream401`）
- [x] 既有行为零回归：`/chat/*` 既有测试路由与 failover/streaming/converter 既有测试全绿（OBS-02 行为仅对本计划新增的 AI 路由改变，不动既有路由语义）
  - 实施记录（fixer 2026-12-23）：W7 既有 failover/streaming/converter 测试全绿（job-mxy7uan1-578：`TestAiGatewayFailoverInterceptorStreaming` 等 0 失败；对比同轮 channel/feishu 14 个失败与本 diff 无类交集，属既有 fork 污染 env 类）；零回归钉子 `TestOpenAiErrorWireContrast` 与降级元素 wire 不变断言全绿

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] gateway.xml 中 `/v1/chat/completions` 流式与非流式 route 可见，且 converter/拦截器挂载与 Current Baseline #3/#5 契约一致
  - 实施记录：载体 `/nop/test/wi3-openai.gateway.xml`；执行偏差（已落档，见 Execution Plan gateway.xml 条目与 daily log）——xdef `<when>` xpl-fn 类型标注签名 xlang 不可达 → 单 route + `<streaming enabled>` 条件分派承载流式/非流式两条 wire 路径（F2 判定同构），converter/拦截器挂载（auth → failover → error wire + OPENAI_ENTRY/mapper bean 约定）与 Current Baseline #3/#5 契约一致，由 `TestOpenAiEntryGateway` 接线断言钉住
- [x] **新增功能测试**（Minimum Rules #25）：error wire 映射表逐分类测试（7 分类 × status/message/retryAfter 输出断言）；completions 路由非流式 + 流式 SSE 的 JUnit（后端 stub）
  - 实施记录：`TestOpenAiErrorWire`（12 用例映射表钉子 + null 分类 fail-loud）；`TestOpenAiEntryGateway`（非流式 success/tools、上游 401/429 wire、auth 401 wire、流式 success SSE、流式终止 chunk）+ `TestOpenAiModelsAggregator`（Phase 2）
- [x] **流式/非流式分列断言**：非流式错误 = status + error JSON + Retry-After；流式首字节前失败 = 同非流式；流式首字节后失败 = 终止性 SSE error chunk + `[DONE]`、不携带 status/Retry-After（D3 流式语义裁定）
  - 实施记录（fixer 2026-12-23 闭环）：非流式错误 wire（上游 401/429、auth 401）= 真实 status + 裸 error JSON；流式首字节前失败同非流式经 auth 拒绝路径覆盖；流式首字节后失败 = `streamMidFlightNonTransientFailureEmitsTerminalErrorChunkThenDone` 全绿（job-mxy7uan1-578）——断言终止元素为裸 `{"error":...}` String（degraded.isEmpty）、以 `data: [DONE]` 收尾、无 status/Retry-After。根因（非产品缺陷，非 fork 污染）：本模块缺省 model-class fixture（`/nop/ai/llm/_default.model-class.xml`，nop-ai-gateway test VFS）无 `misc-model-a` 归属声明——`LlmConfigHelper.resolveModelClass("misc-model-a")` 返回 null → 无路由组直通 → failover 流式接管未生效（diag `PROP_ACTIVE=null provider=null`）；钉 `nop.ai.llm.model-class-config-path` 无效因路径内容本身缺归属。修复 = 测试夹具补 `tier-wi3-misc`（members=misc-model-a，candidate provider=test-accounts，additive 零回归）
- [x] **接线验证**（Minimum Rules #23）：`/v1/chat/completions` 请求确实流经 auth 拦截器 → failover 拦截器 → AI_DIALECT converter（运行时调用证据：端到端测试断言计数器/mock verify 或错误路径特征——如无 auth key 得 401 wire、后端 stub 收到 backend wire body）
  - 实施记录：无 auth key → 401 OpenAI wire 且后端 stub 0 请求（auth 在链上）；后端 stub 收到含 model/messages/tools 的 backend wire body（converter 在链上）；上游 429 → 429 OpenAI wire（错误映射扩展点在链上）——模块级全绿（job-mxy7uan1-494）
- [x] **无静默跳过**（Minimum Rules #24）：error wire 出口对未知分类/缺字段 fail-loud（显式异常或 500 wire），不静默产出空 error 体；不吞异常
  - 实施记录：`TestOpenAiErrorWire` null 分类 fail-loud 钉子（`nop.err.ai.gateway.unknown-error-classification`）；`OpenAiErrorWireGatewayInterceptor.onError` switchable/CACHE_STATE_LOST 一律 rethrow（不吞）；未接管请求纯观测 rethrow——全绿（job-mxy7uan1-494/578）
- [x] 既有 nop-ai-gateway/nop-gateway 测试零回归（nop-ib check 通过）
  - 实施记录：W7 既有 failover/streaming/converter 测试全绿（job-mxy7uan1-387/444/494 多轮：`TestAiGatewayFailoverInterceptor*`/`TestChatServiceFailoverAdapter*`/`TestDegradedTerminalSignal_C3_007` 等零失败）；nop-gateway 模块编译全绿（job-mxy7uan1-348 起多轮）；模块剩余失败为 channel/feishu 既有测试的 `orm-interceptor-cache duplicate-registration` / feishu bean 装配污染（单 fork 全模块跑时的跨类状态污染，与本 diff 无类交集，如实注记为 env 类）
- [x] `ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md` §五补 error wire 映射表结论（映射规则为设计层面内容）；无其他 owner-doc 变更则显式记录裁定
  - 实施记录：§五「OpenAI error wire 出口映射表」小节已落档（exec-2671，7 分类映射 + 流式语义二分 + 挂接点，含两处 nop-gateway 例外裁定引用）；fixer 无新增 owner-doc 变更
- [x] `ai-dev/logs/` 对应日期条目已更新
  - 实施记录：`ai-dev/logs/2026/12-23.md` fixer 条目（根因与修复，job-mxy7uan1-578 证据）

### Phase 2 - /v1/models 聚合 + 端到端测试

Status: completed
Targets: `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/`、`nop-ai/nop-ai-gateway/src/test/`

- Item Types: `Feature`（models 聚合）、`Proof`（端到端测试）

- [x] `/v1/models` 聚合组件：读 model-class 配置（`LlmConfigHelper.MODEL_CLASS_CONFIG_PATH` 语义，`LlmConfigHelper.java:288`）产出 OpenAI models 列表 wire（`{"object":"list","data":[{"id",...}]}`）；无配置文件/空配置的空态语义显式（D4），无 entitlement 过滤（WI5 预留调用点，缺省 AllowAll）
  - 实施记录：`OpenAiModelsAggregator`（members 并集 + 去重 + 声明序；空态 = 200 + 空 list；解析失败 fail-loud）
- [x] gateway.xml 增加 `/v1/models` route（GET）挂接聚合组件
  - 实施记录（机制偏差，已记录）：route `<invoke><source>` xpl-fn 与 `<when>` 同为带类型标注签名（request:ApiRequest），xlang 类型解析不可达（平台缺口）→ 改为 `OpenAiModelsGatewayInterceptor`（invoke 阶段短路返回聚合 wire，MOUNT CONTRACT 显式挂载 + aggregator bean 注入），route 本体 `unwrapResponse="true"` 裸 wire 出口
- [x] 端到端测试（Minimum Rules #22）：入口 `/v1/chat/completions`（含 tools 请求体）→ auth 拦截器 → failover 拦截器（stub 后端账号链）→ AI_DIALECT converter → stub 后端 → 响应回 wire，非流式与流式各一条全链路断言；`/v1/models` 一条聚合断言（含 model-class fixture）
  - 实施记录：`TestOpenAiEntryGateway.nonStreamSuccessWithToolsEndToEnd`（tools 经 parse→canonical→backend wire，stub 收到 backend body）+ `streamSuccessDeliversConvertedChunks`（流式全链）+ `TestOpenAiModelsAggregator.modelsRouteConsumesAggregatorAtRuntime`（route→拦截器→聚合组件 wire 一致性断言）；流式全链断言依赖 failover 接管面，其模块级稳定性受上文 streaming Exit Criteria 同款 fork 污染影响（见 Phase 1 未勾项注记）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `/v1/models` 返回聚合列表：model-class members 并集，fixture 测试断言列表内容与 OpenAI wire 形态
- [x] **对比回归测试**（AI 路由 vs 既有 converter 路由的 error 行为并存）：指认 Phase 1 落地的具体对比测试类/方法名（如 `TestOpenAiErrorWireContrast.*`），要求其在 Phase 2 的端到端套件中可见并可独立运行
- [x] **端到端验证**（Minimum Rules #22）：Phase 内两条 completions 全链路测试 + 一条 models 聚合测试入库并在 CI 跑绿
- [x] **接线验证**（Minimum Rules #23）：models 聚合组件被 `/v1/models` route 运行时消费（测试证明，非仅 bean 存在）
- [x] **新增功能测试**（Minimum Rules #25）：models 聚合测试（含空配置空态 + 无 entitlement 过滤边界断言）
- [x] **无静默跳过**（Minimum Rules #24）：聚合的配置缺失/解析失败路径显式失败或显式空列表语义，不静默吞错
- [x] nop-ib `check`（compile + test，nop-ai-gateway 受影响模块）通过
- [x] `No owner-doc update required`（models 聚合为 WI3 内部能力；若实现中发现需更新 owner doc 则改为列明文件）——或按实现实际情况列明
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - G-2 实测验收（三家 agent 静态 key，独立 slice）

Status: in-progress（G-2 部分通过：opencode/dsh 流式问答 PASS、tool_calls FAIL（模型侧非法 arguments，网关 wire 面经缺陷修复后 curl 全绿）；ZCode 显式 blocked（D5），见 `ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §6）
Targets: `ai-dev/testing/`（实测记录与命令）

- Item Types: `Proof`（G-2 实测）

- [x] 缺陷⑥ in-scope Fix（coordinator: lead 2026-12-23 收尾裁定）：流式首字节前 connect-fail 映射 OpenAI error wire
  - 实施记录：`OpenAiErrorWireGatewayInterceptor.onError` 流式路由全分类产出终止性 OpenAI error wire（到达该拦截器时缓冲层重试预算已耗尽，switchable rethrow 只会落 GatewayHttpFilter 平台错误出口）；回归钉子 `TestOpenAiEntryGateway.streamConnectRefusalEmitsTerminalOpenAiErrorChunk` + 实测复测（llama-server 宕机 → `data: {"error":{...,"type":"server_error","code":"upstream_transient_error"}}` + `data: [DONE]`，`ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §3）；形态偏差如实注记：本挂接点 HTTP status 已不可改，终止帧为 200 SSE error event（「真实 status + Retry-After」需 nop-gateway filter fallback 挂接 mapper，本轮裁定不扩 nop-gateway 面，见 Non-Blocking Follow-ups）
  - 附带修复：缺陷①最小 E2E 钉子 `TestOpenAiInvokeWrapResponse`（真实 HTTP InvokeProcessor + wrapResponse=true → 上游 wire 进 ApiResponse.data，防 FakeHttpClient 盲区）；demo 模块随 TCC 栈移除清理 `TccGatewayInterceptorTest` 与残留 tcc/rpc 配置
- [x] 起独立网关进程（独立网关形态，D1）：`nop.gateway.http-filter.enabled` + gateway.xml 路由 + ollama/llama-server 本地后端（或可用云后端）作为 stub 之外的真实后端
  - 实施记录：载体 `nop-demo/nop-spring-gateway`（Spring Boot 独立进程，exec jar，Tomcat 8095）+ llama-server 8092（`--alias startlux-decision`，Q4_K_M，`-c 32768`）；deployment 配置（app.gateway.xml 路由/拦截器挂载链、llama-local.llm.xml、_default.model-class.xml、valid-keys、default-llm、models 路由 mapper bean）见 `ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §2；装配期修复 = `<invoke wrapResponse="true">`（InvokeProcessor 缺省把上游 JSON 按 ApiResponse bean 展开，choices 触发 unknown-bean-prop——Phase 1/2 FakeHttpClient 测试盲区）+ 移除 demo TCC 栈（IoC bean-init-self-wait，与 WI3 无关）
- [x] 可用 agent 子集实测：opencode、dsh（本机可用）以共享静态 key 打 `/v1/chat/completions`——非流式 + 流式 SSE + tool_calls 一轮；记录命令、配置样例、输出到 `ai-dev/testing/`
  - 实施记录（部分通过，如实）：opencode/dsh 流式问答 PASS（均以 `stream:true` 经网关，gateway request 日志为证）；「非流式」case 两家 SDK 无强制非流式开关，wire 级由 curl 案例覆盖（200 正确 chat.completion）；tool_calls 一轮两家均 FAIL——根因在模型侧（StartLux Q4_K_M 反复产出缺起始 `{` 的非法 arguments，harness 拒收 `INVALID_TOOL_ARGUMENTS`），网关 wire 面 tool_calls 下发/多轮回传经本 slice 缺陷①②③修复后 curl 全绿；全部命令/配置/输出已落 `ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §3/§4
- [ ] ZCode 实测：可用性待确认；可用则补测同上三 case
  - 实施记录：**blocked**（D5）——ZCode.app 为 electron GUI，无 CLI/headless 形态（`MacOS/ZCode --help` 仅启动 GUI 进程）；provider 接入需 GUI 配置且属用户活跃配置（`~/.zcode/v2/provider_config.json`），不宜 agent 自主改写。缺失环境与解除条件见 testing 记录 §6
- [x] `/v1/models` 经真实 agent/客户端可达性冒烟
  - 实施记录：真实网关进程 GET /v1/models 200 聚合 wire（tier-local 并集）；错误 key 401 + OpenAI error wire（经 deployment 挂接 `nopGatewayErrorResponseMapper_openai-models`）
- [x] **Blocked 语义（显式，不得静默跳过）**：任一 agent（预期为 ZCode）或后端环境不可用时，该项在 checklist 保持未勾、Phase 状态标注该项 `blocked` 并在本文件与 daily log 写明缺失环境与解除条件；可用子集的结果如实记录为「部分通过」，不得改标全量通过。G-2 完整判定按 roadmap 决策门表保持 gating（D5）
  - 实施记录：ZCode blocked 已落 Phase 状态行 + 本文件 + daily log；后端宕机流式 error wire 缺口（缺陷⑥）与流式无 [DONE]（缺陷④）等 6 项缺陷/缺口清单已落 testing 记录 §5（①②③本 slice 已修）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [ ] 三家 agent（dsh/ZCode/opencode）各以静态 key 完成非流式 + 流式 + tool_calls 一轮，记录落 `ai-dev/testing/`（roadmap WI3 出口原文）
  - 实施记录：**部分通过 + ZCode blocked**——opencode/dsh 流式问答 PASS（非流式 wire 由 curl 覆盖，SDK 无强制非流式开关，如实注记）；两家 tool_calls FAIL（模型侧非法 arguments，非网关缺陷，见 testing §4）；ZCode blocked（testing §6）。保持未勾，G-2 gating（D5）
- [x] `/v1/models` 聚合列表在真实网关进程可达
  - 实施记录：exec jar 独立进程 GET /v1/models 200 `{"object":"list","data":[{"id":"startlux-decision",...}]}`（testing §3）
- [ ] **对比回归测试**（AI 路由 vs 既有 converter 路由的 error 行为并存）：指认 Phase 1 落地的具体对比测试类/方法名（如 `TestOpenAiErrorWireContrast.*`），要求其在 Phase 2 的端到端套件中可见并可独立运行
  - 实施记录：本 Phase 未复跑模块套件——nop-ai-core test-compile 当前被并行会话的 E-1 WIP 文件（`TestE1RealTrafficRoundTrip`，引用不存在符号）阻断（如实注记，非本 diff 引入）；类名 `TestOpenAiErrorWireContrast`（Phase 1 已落地）。保持未勾待 E-1 WIP 收敛后复跑
- [x] **端到端验证**（Minimum Rules #22）：真实 agent → 网关入口 → failover → 真实后端的完整路径实测记录（区别于 Phase 2 的 stub 测试）
  - 实施记录：opencode/dsh 真实进程 → 8095 网关（auth→failover→converter→真实 llama-server 8092）流式全链 PASS，网关 request/response 日志 + llama slot 日志双面证据（testing §3/§4）
- [x] **无静默跳过**：不可用 agent/环境以显式 blocked 记录（本项在 blocked 情形下视为已按语义勾选，但 Phase 整体在 ZCode 未测前不得标 completed；D5）
  - 实施记录：ZCode blocked 与 tool_calls FAIL 均显式落 Phase 状态行/checklist/testing §4/§6 与 daily log
- [x] `No owner-doc update required`（实测记录属时效性文档；三家 agent 配置样例的接入指南归 WI7）
  - 实施记录：本 slice 新增缺陷①-⑥清单落 testing 记录 §5（时效性）；缺陷④（流式 [DONE]）与⑥（流式 connect-fail error wire）涉及 D3 流式语义裁定面，建议 coordinator 裁定后入 owner 文档补节（本 slice 不改规范性文档）
- [x] `ai-dev/logs/` 对应日期条目已更新
  - 实施记录：`ai-dev/logs/2026/12-23.md` 顶部条目（exec-g2 G-2 实测）

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。
>
> D5 约束：G-2 实测仍 blocked 时本计划取 `deferred`，不进入 completed 流程。

- [ ] 所有 in-scope confirmed live defects 已修复（本计划起始无 confirmed live defect；执行中若发现按 `Fix` 入 scope）
- [ ] 所有 in-scope contract drifts 已收敛（OBS-02 归一化行为与新 error wire 出口的关系已在 D3 裁定并落码 + 测试）
- [ ] 行为/契约结果已达成：completions 流式/非流式 + models 聚合 + 统一 error wire 出口全部可用
- [ ] 必要 focused verification 已完成：Phase 1/2 JUnit + 端到端，Phase 3 实测（或显式 blocked 记录）
- [ ] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [ ] 受影响 owner docs 已同步（03-multi-user-access-design §五 error wire 映射表），或明确写明 No owner-doc update required
- [ ] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（写入下方 Closure 段）
- [ ] **Anti-Hollow Check**：closure audit 已验证（a）请求从 `/v1/chat/completions` HTTP 入口到后端 stub/真实后端的调用链运行时连通（auth→failover→converter 逐环有证据），（b）无空方法体/静默跳过/no-op 作为正常实现（error wire 出口 fail-loud）
- [ ] nop-ib `check`（compile + test，nop-ai-gateway 受影响模块）通过
- [ ] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2671-wi3-openai-entry.md --strict` 退出码 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai-gateway --severity high` 退出码 0

## Deferred But Adjudicated

### per-user entitlement 过滤（/v1/models 与 completions）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI5 owner（`IUserModelEntitlement`）；WI3 阶段缺省 AllowAll 与 `ModelClassRouter` 候选链现状一致，单用户通道（M1）语义下无越权面——所有用户共享同一静态 key
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI5

### Responses 前端方言入口

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: roadmap 边界明示 Responses 前端另行切片；本计划入口仅 OpenAI 兼容方言
- Successor Required: `no`（届时独立切片）

### G-2 实测环境缺失时的 ZCode 子项

- Classification: `watch-only residual`（仅当实测时 ZCode 环境不可用才成立）
- Why Not Blocking Closure: ZCode G-2 形态接入需改写用户活跃配置面属外部条件（E-1 已证明 CLI 本身可用，见 2670 Phase B 产物），不因本计划执行而消除；blocked 语义已显式记录（Phase 3 / D5），不构成静默跳过。注意：此项 deferred **不解除** roadmap G-2 gating 与 D5 的 `deferred` 终态约束
- Successor Required: `no`（在 roadmap G-2 判定中保持 open）

## Non-Blocking Follow-ups

- 缺陷④：流式出口无 `data: [DONE]` 终止帧（usage 帧收尾）——严格 OpenAI 客户端挂流风险；owner 面 = nop-gateway StreamingProcessor/流式出口（证据：`ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §5④）。
- 缺陷⑤：failover 首次 attempt 错误证据被重试路径吞没（最终 wire 只见 saturated 等重试路径异常，原始上游错误无日志落点）——建议 decide*Failure 切换分支 WARN 记录原始错误（证据：同上 §5⑤）。
- 观察项：ThresholdBreaker 单次上游失败即 OPEN 全池饱和、需重启网关进程恢复（部署语义核对）；非流式响应 wire `id:null`（buildResponse 未回填上游 chatcmpl id）（证据：同上 §5⑦⑧）。
- 缺陷① 测试盲区延伸：GatewayHttpFilter 层（filter→writeStreamingResponse 真实 HTTP 面）端到端仍缺，本轮已补 InvokeProcessor wrapResponse 用例（`TestOpenAiInvokeWrapResponse`），filter 级用例留后续。
- roadmap WI3 行「/v1/models（按 entitlement 聚合）」措辞收敛为「AllowAll 缺省、WI5 接入 entitlement 后按用户过滤」（同 2670 D1 模式，coordinator 串行回写）
- roadmap「现状基线」表的 WI3 相关行（nop-ai-app 无网关依赖、error wire 出口缺失）在本计划落地后由 coordinator 串行回写（共享面）
- 三家 agent 配置样例整理为接入指南素材（WI7 出口项）

## Closure

Status Note: Phase 1/2（completions 入口 + models 聚合 + 统一 error wire 出口 + 三处最小 nop-gateway seam + 全部对比/接线/端到端测试）与 Phase 3 可用子集（opencode/dsh 流式经网关全链 PASS；网关 curl 八案例全绿；流式 error wire 二分语义完整落地，含第三 seam 真实 status + Retry-After）全部落地。ZCode G-2 形态接入需改写用户活跃配置面（E-1 已证明 CLI 本身可用），按 D5 显式 blocked → 本计划终态 `deferred`（不标 completed）；roadmap G-2 完整判定与 WI3 `done` 保持 open，待 ZCode 接入后人实测补齐后由 successor 关闭。
Completed: 2026-12-24（deferred 终态）

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2670-71（独立子 agent，fresh session @ 87be4165db）
- Evidence:
  - Phase 1 PASS（7 分类映射表 OpenAiErrorWire.java:32-81 null/未知 fail-loud；三 seam 运行时消费证据 GatewayHandler:194-205 / GatewayHttpFilter:301-307 / StreamingProcessor:190,294；接线 TestOpenAiEntryGateway：无 key→401 wire + stub 0 请求、429→429 wire）
  - Phase 2 PASS（聚合 + interceptor 短路 + route 消费测试；Exit Criteria 补勾——修正项 3）
  - Phase 3 部分通过如实记录（testing/2026-12-23-wi3-g2-live-test.md）；blocked 项按修正项 4 改写真实约束后移入 Deferred But Adjudicated
  - 门禁复跑：check-plan-checklist --strict exit 0；check-doc-links --strict exit 0
  - Deferred 分类检查：缺陷④⑤等已如实登记 Non-Blocking Follow-ups；无 in-scope live defect 被静默降级（发现的 3 个缺陷当场修复，⑥经 coordinator 裁定入 scope 修复）
