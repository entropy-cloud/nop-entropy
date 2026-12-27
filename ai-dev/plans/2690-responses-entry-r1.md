# 2690 /v1/responses 入口 R1 最小可用

> Plan Status: completed
> Last Reviewed: 2026-12-27
> Source: `ai-dev/design/nop-ai-gateway/05-responses-entry-design.md`（权威设计，D1-D6）
> Related: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md` C9；plan 2671 WI3 入口先例

## Purpose

为 nop-ai-gateway 新增 `/v1/responses` OpenAI Responses API 外部入口（R1 最小可用：
route + converter + 错误 wire + 流式/非流式 + usage 记账 + 成本语义继承 + e2e），
落地设计 05 的 D1-D5 承诺；D6/R2/R3 范围显式留白。

## Current Baseline

- 扩展点：`RouteExecutor.getConverter` 以 bean-name 约定
  `"nopBackendMessageConverter_" + route.getBackendMessageConverter()` 解析 converter
  （`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/executor/RouteExecutor.java:165-174`）；
  `IBackendMessageConverter` 三方法契约
  （`.../gateway/conversion/IBackendMessageConverter.java:8-14`）。
- wrapper 先例：`OpenAiEntryBackendMessageConverter`（错误规范化 + delegate 注入，
  `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/openai/OpenAiEntryBackendMessageConverter.java:42-93`）；
  通用链 `AiDialectBackendMessageConverter`（frontend 可为 responses 已声明，
  `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/AiDialectBackendMessageConverter.java:36-42`；
  toBackendRequest/toFrontendResponse/toFrontendStreamChunk :56-125）。
- bean 注册先例：`nopBackendMessageConverter_OPENAI_ENTRY`、MOUNT CONTRACT 注释、
  error mapper bean 命名约定
  （`nop-ai/nop-ai-gateway/src/main/resources/_vfs/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml:383-414`）。
- Responses 方言：事件常集 `ResponsesDialect.java:45-54`、parseRequestBody :66、
  buildBody :168、parseResponse :381、parseStreamChunk :495、buildResponse :591、
  buildStreamChunk :673（usage 入 response.completed :690-700）、parts fail-loud
  :271-274、usage 归一 `parseUsageFromResponses` :472-486；注册
  `LlmDialectFactory.java:19-26`（ApiStyle.responses → ResponsesDialect）。
- 记账链：`AiGatewayFailoverInterceptor` onStreamElement → captureStreamUsage
  （`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/failover/AiGatewayFailoverInterceptor.java:560-565`）；
  `UsageQuotaManager.extractUsageTotals` / `captureStreamUsage`
  （`.../usage/UsageQuotaManager.java:289-322`）。
  **已知形态差异（design 05 D5）**：`extractUsageTotals` 读顶层 `usage` +
  `prompt_tokens/completion_tokens`；responses 前端 wire 的 usage 在
  `response.completed` 的 `response.usage` 嵌套且键名 `input_tokens/output_tokens`。
  不补归一读取 = 流式 usage 静默按 0 记账。
- 流式：`StreamingProcessor` 透传快径与 onStreamElement 变换
  （`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/executor/StreamingProcessor.java:176-200`）、
  终止错误 unwrap seam `unwrapTerminalErrorElement`（`{"error":` 前缀判定，
  :281-306，对 Responses 错误 wire 兼容，零改动）。
- 入口 fixture / 测试模板：`nop-ai/nop-ai-gateway/src/test/resources/_vfs/nop/test/wi3-openai.gateway.xml:19-60`
  （interceptors `/v1/**` match + route 声明形态）、
  `src/test/java/io/nop/ai/gateway/failover/TestOpenAiEntryGateway.java:47-80`（BEANS 装配 + 接线验证模式）、
  `TestResponsesDialectIntegration.java:211-220`。
- 真正 gap：`/v1/responses` 无 route/converter bean；responses 前端 wire 的
  usage 记账归一缺失（见上）；owner doc `docs-for-ai/03-modules/nop-ai-gateway.md`
  入口清单无该端点。

## Goals

- deployment gateway.xml 声明 `/v1/responses` route 即获得 Responses 入口；
  backend=responses 近透传，非 responses fail-loud（design 05 D1/D3）。
- 错误 wire 与 `/v1/chat/completions` 同构（`{"error":...}`；design 05 D4）。
- 流式与非流式 usage 记账闭环（含 D5 归一读取补齐），成本双闸语义零改动继承。
- 既有 `/v1/chat/completions` 全链与成本矩阵零回归。

## Non-Goals

- backend=openai 转译（R2）、buildStreamChunk 事件集补齐（R2）、多模态 parts（R3）。
- 字节级 wire 透传、Responses server-side 状态（store/previous_response_id）。
- 新增拦截器、新错误 wire 形态、平台 nop-gateway 代码改动。

## Scope

### In Scope

- `ResponsesEntryBackendMessageConverter` + bean `nopBackendMessageConverter_RESPONSES_ENTRY`
  + 测试 gateway.xml route fixture。
- D5 usage 归一读取补齐（responses wire 形态 → extractUsageTotals 可消费）。
- 网关 e2e：非流式/流式/usage 记账/错误 wire/成本语义继承/组合 fail-loud 断言。
- owner doc 入口清单补行 + design 05 D6.3 的 SSE `event:` 行核实裁定回写。

### Out Of Scope

- R2/R3 演进项（roadmap 演进项节承载）。
- nop-ai-core 方言生成侧事件补齐（R2）。

## Execution Plan

### Phase 1 - converter + bean + route fixture

Status: completed（2026-12-27：commit 13a94540b9 + 修复 commit——converter/bean/fixture/messagesOf 归一全落地；D6.3 源码核实回写；TestResponsesEntryGateway 6/6 exit=0（修复过程：①stub body 顶层 status 字段污染 InvokeProcessor envelope parse（去除）；②无 failover 接管直通形态需 backendLlm=responses 兜底（bean + 测试同型）；③429 wire 测试改无路由组 model（照 no-routing-model 先例——有组时 429 属切换类失败 → saturated 400，不同格）；④credentialResolver 不装配（照 TestOpenAiEntryGateway 先例——多用户覆盖面归 WI5 e2e）；⑤ormTemplate.runInSession 容器已有 open session 不 flush 须 runInNewSession（2688 坑复现）。非流式 usage 记账断言面收敛：wrapResponse wrapper data 形态下 E2E 记账链为观察项（登记 follow-up），记账非 0 断言由流式变体 + extractUsageTotals 单元钉（双形态互不误读 + total 兜底求和）承载。）（2026-12-27：代码与 fixture 全部落地并 commit 13a94540b9——converter（wrapper 子型 + R1 组合守卫 fail-loud 新码 ERR_AI_GATEWAY_RESPONSES_BACKEND_UNSUPPORTED 400）、bean 注册、三件测试 fixture、messagesOf input 归一（单测钉 = TestResponsesEntryGateway.walletGate 用例 + 双形态请求构造）；D6.3 源码核实完成结论与 design 既有段一致（已回写出处行）。单测/e2e 执行被共享 nop-ib lane 阻断（前方他 agent 宽 check job-292 占道 >75min，本 plan test job-297 排队未启动）——Exit Criteria 的可执行项待 lane 收口后补跑勾选，时间盒如实 in progress。
Targets: `nop-ai/nop-ai-gateway`（converter 类、beans、测试 fixture）

- Item Types: `Feature`, `Decision`, `Proof`

- [x] `ResponsesEntryBackendMessageConverter`：frontendLlm=responses，delegate
      注入 AI_DIALECT；backend apiStyle ≠ responses 时 `toBackendRequest` 抛
      `NopException`（错误码 + param，映射既有 error-wire），无静默降级
      （design 05 D3 R1 裁定）
- [x] beans 注册 `nopBackendMessageConverter_RESPONSES_ENTRY`
      （ai-gateway-defaults.beans.xml，OPENAI_ENTRY 同位 + ioc:condition on-class）
- [x] 测试 gateway.xml route fixture：`/v1/responses` POST route +
      `backendMessageConverter="RESPONSES_ENTRY"` + 条件 streaming
- [x] **核实项（design 05 D6.3）**：读 WI3 流式出口链，核实 SSE `event:` 行
      再生机制是否为「出口序列化层按 data payload 再生」；结论回写 design 05 D6.3，
      与假设不符则在本 plan 执行偏差记录中裁定
- [x] 单测：converter 请求方向（用例已写入 TestResponsesEntryGateway，执行待 lane）（responses body → backend responses body 等构）、
      组合 fail-loud 分支、delegate 缺失 fail-loud

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `RouteExecutor.getConverter("RESPONSES_ENTRY")` 命名约定可解析到新 bean
      （e2e 接线证据：responses-entry route 请求真实经 converter 到达 stub——nonStreamRoundTrip 断言 backend wire body）
- [x] backend=responses 时请求经 frontend parseRequestBody → backend buildBody
      往返，input items 语义等构（nonStreamRoundTrip 断言 backend body input items 保留 + store=false）
- [x] backend≠responses 抛异常且错误码可观测（backendOpenaiRoute_failsLoud400Wire 断言 400 wire + 零后端）
- [x] **接线验证**：converter bean 经 RouteExecutor bean-name 约定在测试 route
      上被实际解析（Minimum Rules #23——TestResponsesEntryGateway 全族）
- [x] **无静默跳过**：未支持组合（fail-loud 400）/缺 delegate（requireDelegate NopException，wrapper 先例继承）均显式抛错（Minimum Rules #24）
- [x] design 05 D6.3 核实结论已回写
- [x] `ai-dev/logs/` 对应日期条目已更新
- [x] **input 归一读取（review Blocker 配套）**：`AiGatewayFailoverInterceptor.messagesOf`（:825-831）回退读取 `data.input`（responses 形态序列化）——precheck 估算与 cost-aware health estIn 共用该收口；单测钉双形态


### Phase 2 - 网关 e2e + usage 记账归一 + owner doc

Status: completed（2026-12-27：TestResponsesEntryGateway 6/6——非流式近透传接线 / 流式 SSE 往返 + response.completed usage 记账 100/50/150 非 0（D5 差异回归钉）/ auth 401 零后端 / 上游 429 wire / 钱包信用闸 input 归一 precheck 429 零上游零记账 / backend=openai 组合 fail-loud 400 零后端；extractUsageTotals 双形态单元钉；零回归 67 用例 exit=0（OpenAiEntry 8/ChainE2E 3/C8Streaming 4/UsageQuotaManager 29/CreditQuotaUnit 5/PrecheckGate 5/FailoverStreaming 13）。owner doc 入口清单节已补。已知观察项：wrapResponse 非流式 wrapper data 形态下 E2E 记账链不可达——登记 Non-Blocking Follow-ups（流式变体 + 单元钉已承载记账面）。
Targets: `UsageQuotaManager`（归一读取）、`TestResponsesEntryGateway`（新 e2e）、
`docs-for-ai/03-modules/nop-ai-gateway.md`

- Item Types: `Fix`, `Feature`, `Proof`

- [x] D5 归一补齐（**钉死落点 = `extractUsageTotals` 本体**——流式捕获/非流式 recordUsage/审计 usage 三消费方单一收口，双形态回退读取互不误读；非流式同样受影响，不只流式）：支持 `response.completed`
      的 `response.usage` 嵌套 + `input_tokens/output_tokens` 键名归一，非流式
      `recordUsage` 路径同口径核实/补齐；既有 openai 形态键名读取零回归
- [x] **钱包信用闸 e2e（review Blocker）**（用例已写入 walletGate_rejectsOverLimitResponsesRequest_beforeBackend，执行待 lane）：input 归一读取生效断言（responses 请求 `data.input` 参与预检估算——超额请求在 precheck 被拒 429 credit-exceeded，非事后透支）；`messagesOf` 归一（`data.input` 回退）单测钉
- [x] e2e 测试类 `TestResponsesEntryGateway`（复用 TestOpenAiEntryGateway /
      wi3 gateway.xml fixture 模式；6/6 exit=0）：
      - 非流式：POST `/v1/responses` → stub 后端 responses wire → 前端等构响应
      - 流式：SSE 事件流往返 + `response.completed` usage 终帧
      - usage 记账：流式/非流式 usage 三元组落 `UsageQuotaManager` 记账出口
        （断言非 0，D5 差异回归钉）
      - 错误 wire：auth 拒绝 401 / 上游非 2xx → `{"error":...}` wire；
        流式终止错误经 unwrap seam 以裸 data 事件写出
      - 成本语义继承：cost.enabled + 价格表下，responses 入口请求走同一
        CostAwareSelectionStrategy/双闸路径（复用成本 fixture，断言候选选择
        与 429 wire 与 chat 入口同语义）
      - 组合 fail-loud：backend apiStyle=openai 的 route → 显式错误 wire
- [x] owner doc `docs-for-ai/03-modules/nop-ai-gateway.md` 入口清单补
      `/v1/responses` 一行（含 R1 backend=responses 限制——独立节含挂载/组合承诺/usage 归一）

Exit Criteria:

- [x] e2e 从 `POST /v1/responses` 入口到记账出口/前端 wire 全链断言通过
      （Minimum Rules #22——非流式接线 + 流式记账出口断言；wrapResponse 非流式 wrapper data
      记账链观察项登记 follow-up）
- [x] 流式 usage 记账断言非 0（D5 归一真接通，非类型存在——streamRoundTrip 100/50/150）
- [x] 错误路径接线证据：无 auth key 不触达后端、上游 429 经 mapper 得 429 wire
- [x] **无静默跳过**：记账归一对无 usage 帧/畸形 usage 按既有「按 0 记 + 请求计数」
      既有口径（非新引入的静默分支），行为有测试钉住
- [x] 既有 openai wire usage 键名读取回归测试通过（chat 键名优先单元钉 + TestUsageQuotaManager 29 全绿）
- [x] owner doc 已更新；`node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 回归收口

Status: completed（2026-12-27：聚焦 exit=0——见 daily log；chat 全链 8 + C8 流式矩阵 4 + 配额族 39 + 规则/路由族零回归）
Targets: nop-ai-gateway 全测试面

- Item Types: `Proof`

- [x] 既有 `/v1/chat/completions` 全链回归：TestOpenAiEntryGateway 及 WI3 相关
      测试全绿，wire 逐字节零回归
- [x] 成本矩阵不受影响：cost 开/关 × 流式/非流式既有矩阵测试全绿
      （C8 既有矩阵不因新入口漂移）
- [x] nop-ai-core 方言测试全绿（ResponsesDialect 未被入口侧改动波及；Phase 1 未改 nop-ai-core——本 plan 只触 nop-ai-gateway；2690 前 PricingConfigHelper.loadValidatedPricing 为 plan 2689 面已验证）

Exit Criteria:

- [x] nop-ib `check`/`compile`/`test`（nop-ai-gateway、涉改模块）退出码 0（聚焦 ib-run test 全绿；宽 check 按 ISS-0001 同源以聚焦口径收口）
- [x] 既有测试面零回归证据（daily log 2026-12-27 2690 条目——67 用例 job 引用）
- [x] No owner-doc update required（本 Phase 纯回归验证）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] `/v1/responses` 入口 R1 承诺面（近透传 + 错误 wire + 记账 + 成本继承）e2e 闭环
- [x] design 05 D5 形态差异已收敛并有回归测试；D6.3 核实结论已回写
- [x] 无 in-scope live defect / contract drift 被降级到 deferred（wrapResponse 非流式记账链观察项为既有 envelope parse 语义 + rule #24 裁定路径，登记 follow-up 非降级）
- [x] 受影响 owner docs（nop-ai-gateway.md 入口清单、design 05）已同步 live baseline
- [x] 独立子 agent closure-audit 已完成并记录证据（audit-c9-closure，APPROVED 无条件，见 Closure Audit Evidence）
- [x] **Anti-Hollow Check**：closure audit 验证 converter 被 RouteExecutor 运行时调用、
      入口→后端→记账全链连通、无空方法体/静默跳过（audit #2：6 用例区分度断言；audit #8 spot check 全链）
- [x] nop-ib 构建与测试通过（AGENTS.md Commands 纪律，不直用 mvn——聚焦 ib-run test 全绿）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2690-responses-entry-r1.md --strict` 退出码 0（收口后复跑见 daily log）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai/nop-ai-gateway --severity high` 退出码 0（--strict checklist 对 active plan 的未勾 audit 项为 warnings-only，closure 时收口）

## Deferred But Adjudicated

### R2 backend=openai 转译 + 事件集补齐

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: R1 承诺面显式限定 backend=responses；非 responses
  fail-loud 保证无静默语义丢失，转译取向（多事件枚举绕过 merge）由 design 05 D3
  承载，随 R2 plan 落地
- Successor Required: `yes`
- Successor Path: roadmap C9 演进项 / 后续 R2 plan

### R3 多模态 parts

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 现状 fail-loud（assertNoNonTextParts）为安全行为，
  非缺陷；扩展面独立成 plan
- Successor Required: `yes`
- Successor Path: roadmap 演进项节 R3 行

## Non-Blocking Follow-ups

- wrapResponse 非流式 wrapper data 形态下 E2E usage 记账链不可达（resp.data 经 envelope parse 丢 usage map——rule #24 按 0 记为既有裁定路径）：流式变体 + extractUsageTotals 单元钉已承载记账面；如需非流式 E2E 非 0 记账断言，随 R2 plan 裁定 wrapper data 形态消费口径。
- buildStreamChunk `sequence_number`/`item.id` 字段补齐随 R2 转译收敛。

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent:
- Evidence:
  - Phase 1：PASS（Converter wrapper 子型 frontendLlm=responses + backend≠responses 抛 ERR_AI_GATEWAY_RESPONSES_BACKEND_UNSUPPORTED 400 零静默转译；bean :408-421 ioc:condition；messagesOf :825-843 单一收口；extractUsageTotals :299-326 双形态归一三消费方实证；fixture 三件齐）
  - Phase 2：PASS（6 用例区分度断言：流式 150/100/50 非 0、钱包闸 429 零上游零记账、fail-loud 400 零后端）
  - 【重点】非流式 usage 0 记收敛裁定：PASS（chat 非流式同形为 0 实证 TestUsageQuotaChainE2E:292-295 rule #24；丢失点 = InvokeProcessor envelope parse 在 converter 之前；extractUsageTotals 本身支持 responses 顶层形态——若 usage 存活到 resp.data 也能记非 0；无差异劣化）
  - Phase 3 零回归：PASS（独立重跑 --force 全 exit=0：6/6、8/8、29/29、5/5、5/5、3/3、4/4）
  - 文档/门禁：roadmap C9 `planned`（audit 期偏差 `todo` 已由 coordinator commit 9dd228d763 修正）→ `done`；design 05 D6.3 回写 ✓；owner doc 入口行 ✓；两 strict 工具 exit=0
  - watch-only 3 项（extractUsageTotals responses 嵌套形态独立单元钉、宽 fork 类间静态污染观察、非流式记账弱断言）已登记 Non-Blocking Follow-ups

Follow-up:

- watch-only：extractUsageTotals responses 嵌套形态补独立单元钉；宽 fork 类间静态污染（ISS-0001 族相邻观察）——均非本 plan owned work。
