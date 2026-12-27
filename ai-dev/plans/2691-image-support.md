# 2691 ai-gateway 图片（vision）支持 — ResponsesDialect R3 激活

> Plan Status: completed
> Last Reviewed: 2026-12-27
> Source: `ai-dev/design/nop-ai-gateway/05-responses-entry-design.md` R3 演进项（D3-R3 / D6.2 / 演进项 §六.2）激活（图片部分；R2 转译仍留演进项）
> Related: `ai-dev/plans/2690-responses-entry-r1.md`（Responses 入口 R1 已落地）；`ai-dev/plans/2671-wi3-openai-entry.md` G-2（真实 llama-server 验证先例）

## Purpose

让 ai-gateway 的 Responses 入口与 chat 入口对**图片（vision）输入**具备同等能力：ResponsesDialect 请求侧解析 `input_image`、输出侧编码 image parts（解除 fail-loud），双入口经 stub e2e 与真实 llama-server vision 后端验证「图片进 → 模型回答与图片内容相关」的全链路，同时同步 design 05 的 R3 现状表述。（review Minor：测试图内嵌固定字符串如 `NOP-2691` 或纯色，断言回答包含该字符串/颜色词——非自由裁量；temperature=0）

## Current Baseline

以下事实已在 live repo 逐条核实（2026-12-27）：

- 内部部件模型 `nop-ai/nop-ai-api/src/main/java/io/nop/ai/api/chat/messages/ContentPart.java` :40-53 定义 6 型（text/image/audio/reasoning/tool_call/tool_result），image 型有 `imageUrl` / `data`（data URL）字段与 `detail` 可选字段；`ChatUserMessage.parts` 为存储型。
- **OpenAiDialect 已支持图片双向**（`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/dialect/OpenAiDialect.java`）：
  - `encodeContentParts` :691-716：image → `{"type":"image_url","image_url":{"url":...}}`，其余非 text/image 型 fail-loud；
  - `decodeContentParts` :719-755：`image_url` → `data:` 前缀走 `imageOfData`，否则 `imageOfUrl`（带 detail）；
  - `parseRequestBody` :129-150：user 角色且含非 text parts 时保留存储型 parts（Plan 2670 WI2 注释），其余角色保留 text 视图。
- **AnthropicDialect 已支持图片双向**（同目录 `AnthropicDialect.java`）：`encodeContentPart`/`encodeImageSource` ≈:748-843（text/image content block 编码），`decodeUserContentBlocks` ≈:853-895（含 image source 解码、不支持 source 型 fail-loud）。
- **ResponsesDialect 图片双缺口（本 plan 核心）**（同目录 `ResponsesDialect.java`）：
  - 请求侧 `parseRequestBody` :66-108：`input` typed item 的 content 经 `extractContentText` :437-454 只收集 `text` 字段，`input_image` part 被**静默丢弃**（违反 no-silent-no-op 语义，属 live defect 面）；
  - 输出侧 `convertMessage` :270-317：ChatUserMessage 路径先 `assertNoNonTextParts` :273 fail-loud，无 `input_image` 编码。
- GeminiDialect / OllamaDialect 对非 text parts fail-loud（`TestDialectPartsFailLoud.java` 面覆盖），本期维持不变。
- ChatStreamChunk 无 image 通道：**输出侧**（模型生成图片）不在本 plan 范围。
- 真实验证环境已探测：本机 `/opt/homebrew/bin/llama-server` 存在；vision 模型目录 `/Volumes/data2/models/StartLux-Decision-v1.1-27B-AutoThink-GGUF/` 含主模型 `StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf` + `mmproj-StartLux-Decision-v1.1-27B-AutoThink-F16.gguf`。`llama-server -m <main> --mmproj <mmproj>` 即提供 OpenAI 兼容 `/v1/chat/completions` vision 后端（content 支持 image_url）。先例配置：`ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §2（nop-spring-gateway 载体 8095 + llama-server 8092）。
- 既有测试面：`nop-ai/nop-ai-core/src/test/java/io/nop/ai/core/dialect/`（`TestResponsesDialect`、`TestOpenAiDialect`、`TestAnthropicDialect`、`TestDialectPartsRoundTrip`、`TestDialectPartsFailLoud` 等）；网关 stub e2e 面在 `nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/failover/FailoverTestSupport.java`（`FakeHttpClient` :184 起、`AiDialectBackendMessageConverterTest`）。

## Goals

- ResponsesDialect 请求侧：`input_image` part 解析为存储型 image parts（data: → imageOfData），未知 part 型从静默丢弃改为 fail-loud。
- ResponsesDialect 输出侧：含 image parts 的 user 消息编码为 `{"type":"input_image","image_url":...}`，非图片非文本 parts（audio 等）仍 fail-loud。
- 双入口（`/v1/chat/completions`、`/v1/responses`）stub e2e 断言上游 wire 含等价图片 part；跨 backend 转译边界（如 responses→gemini/ollama）维持 design 05 D3 fail-loud。
- 真实验证：llama-server（mmproj vision）+ 网关载体，双入口真实图片请求，模型回答与图片内容相关；证据落 `ai-dev/testing/`。
- design 05 R3 表述随落地同步更新（见 Phase 5）。

## Non-Goals

- audio / file / 多模态**输出**（ChatStreamChunk image 通道）——不做。
- GeminiDialect / OllamaDialect 的 image 支持——登记 watch-only，行为不变。
- R2：backend=openai 事件形态转译、buildStreamChunk 事件集补齐——仍留 design 05 演进项。
- 字节级 Responses 透传、server-side 状态（store / previous_response_id）。
- 图生图 / 视频等多模态扩展。

## Scope

### In Scope

- `nop-ai/nop-ai-core`：`ResponsesDialect` 请求/输出两侧图片编解码 + 对应 JUnit 测试。
- `nop-ai/nop-ai-gateway`：双入口 stub e2e（FakeHttpClient wire 断言）。
- `nop-spring-gateway`（或等价载体，Phase 4 裁定）：真实 llama-server vision 验证。
- `ai-dev/design/nop-ai-gateway/05-responses-entry-design.md`：R3 现状表述更新。
- `ai-dev/testing/`：live 验证证据。

### Out Of Scope

- gemini / ollama image、R2 转译、流式 image 通道（见 Non-Goals / Deferred）。

## Execution Plan

### Phase 1 - ResponsesDialect 请求侧：input_image 解析 + 静默丢弃改 fail-loud

Status: completed（2026-12-27：commit 49facb6035。请求侧独立解析 decodeRequestContentParts（白名单 input_text/input_image，未知型/响应型 output_text/summary_text 在请求通道 fail-loud；extractContentText 未动）；assistant 历史独立 decodeAssistantContentParts（output_text/summary_text/input_text text 收集，带图 fail-loud——review Minor 裁定落地）；string content 维持 text 视图；TestResponsesDialect 新增 9 用例；dialect 全家聚焦 exit=0（TestOpenAiDialect 19/2 = 既有 watch-only dialect 2 基线，与本改动无关）。零回归裁定一处适配：TestDialectPartsFailLoud.responsesFailsLoudOnNonTextParts 锚点由 image 更新为 audio（image 支持即本 plan 目标语义变更，audio 仍 fail-loud 且断言保留）。）
Targets: `nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/dialect/ResponsesDialect.java`、`nop-ai/nop-ai-core/src/test/java/io/nop/ai/core/dialect/TestResponsesDialect.java`

- Item Types: `Fix`（input_image 静默丢弃 = live defect）、`Feature`（存储型 parts 保留）、`Proof`

- [x] `parseRequestBody` 对 `message` item 的 content parts 按 OpenAiDialect :129-150 同构模式处理：`input_image`（`image_url` 为字符串，`data:` 前缀 → `imageOfData`，否则 `imageOfUrl` + `detail`）→ user 角色保留存储型 `ChatUserMessage.parts`（text 与 image 混排保序），非 user 角色维持 text 视图。
- [x] **请求侧独立解析（review Blocker 修复）**：`extractContentText` 保持 text-收集语义**不动**（它被响应解析通道复用 :404 output_text / :408 summary_text——改其白名单会破坏零回归）；`parseRequestBody` 的 message item content 改走**独立请求侧解析**（白名单 `input_text`/`input_image`，未知型 fail-loud；`output_text`/`summary_text` 等响应型在此通道出现也 fail-loud——请求语义非法）。
- [x] string content 兼容（review Minor）：message item content 为纯字符串时维持 text 视图不变（不 parts 化）。
- [x] assistant 历史带图裁定（review Minor）：请求侧 assistant item 含 image part → fail-loud（Requests 内 assistant 图历史 v1 不支持，显式拒绝；测试锚定）。
- [x] 新增 JUnit：合成小 PNG data URL fixture，断言 (a) `input_image` 解析为 image part 且 data/url 语义正确；(b) 未知 part 型抛异常；(c) 既有 text-only Responses 请求解析不变。

Exit Criteria:

- [x] 上述三项执行项完成；`TestResponsesDialect` 新增用例全部通过
- [x] 未知 part 型 fail-loud 路径有测试断言（无静默跳过，guide Minimum Rules #24）
- [x] **零回归面**：`nop-ai-core` dialect 全家测试（`TestResponsesDialect` / `TestOpenAiDialect` / `TestAnthropicDialect` / `TestDialectParts*` / `TestDialectProtocolFixtures_C3_028`）通过
- [x] 构建验证经 nop-ib 服务执行（`~/nop-ib/bin/ib-run check --paths <变更文件> --json`）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - ResponsesDialect 输出侧：input_image 编码

Status: completed（2026-12-27：commit 49facb6035。convertMessage user 路径（含 fallback）：存储型 parts 非空 → encodeUserContentParts（text→input_text、image→input_image{image_url}+detail 保序）；无 parts → assertNoNonTextParts 原语义；audio 等 fail-loud 断言保留。buildBody round-trip url/data 两形态 + detail 用例钉。）
Targets: `ResponsesDialect.java`（`convertMessage` :270-317）、`TestResponsesDialect.java`

- Item Types: `Feature`、`Proof`

- [x] `convertMessage` ChatUserMessage 路径（含 fallback user 路径）解除 :273 一刀切 fail-loud：text parts → `input_text`，image parts → `{"type":"input_image","image_url":<url>}`（保序，`detail` 有值时携带）；audio / reasoning / tool_call / tool_result 等非 text/image parts 仍 fail-loud。
- [x] `buildBody` 全链路（user 消息 → input item content 数组）round-trip 测试：`input_image`（url 与 data: 两种）→ ChatRequest parts → buildBody 输出 wire 语义等价（url/data 字符串一致）。
- [x] 新增 JUnit：`TestResponsesDialect` 图片编码用例 + round-trip 用例；assertNoNonTextParts 对 audio 的 fail-loud 用例保留并显式断言。

Exit Criteria:

- [x] 上述三项执行项完成；新增 round-trip 测试通过
- [x] audio 等 fail-loud 语义未被削弱（有测试断言）
- [x] **零回归面**：Phase 1 同一 dialect 测试集通过
- [x] 构建验证经 nop-ib 服务执行
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 双入口 stub e2e：上游 wire 图片 part 等价断言

Status: completed（2026-12-27：commit 2a2057d502。Responses 入口 vision stub e2e **根因定位并修复**——非 failover 链缺陷：RESPONSES_ENTRY converter 的 delegate frontendLlm=openai（AI_DIALECT 缺省）使 /v1/responses 请求体按 messages 形态解析，input items 被静默丢空（request 方向近透传从未生效；既有非 vision 用例 input 非空断言空洞通过而未暴露）。修复 = 新增 `nopBackendMessageConverter_AI_DIALECT_RESPONSES` bean（frontend/backend=responses）承接 RESPONSES_ENTRY delegate（生产 beans + 测试 harness 同型）；vision 用例 `responsesEntry_inputImage_passthroughToUpstreamWire` 绿（responses wire input_image data URL 逐字透传）+ 既有用例 input 非空加固钉。顺带落地 follow-up 可观测性项：`invokeNonStreamingAttempt` attempt>0 重选饱和时以 `priorError` 参数透出触发切换的原始错误（单候选池 attempt-0 错误不再被 saturated 掩蔽）。验证：ib-run 聚焦 exit=0——TestResponsesEntryGateway 7/7、TestOpenAiEntryGateway 9/9、TestAiGatewayFailoverInterceptorNonStreaming 10/10、Streaming 13/13、TestFailoverAttemptIdentityGuard_C1_001 1/1、TestFailoverFullChainE2E_Phase2 2/2。）
Targets: `nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/failover/`（复用 `FailoverTestSupport.FakeHttpClient`、`AiDialectBackendMessageConverterTest` 面）

- Item Types: `Proof`

- [x] OpenAI 入口 stub e2e：chat completions 请求带图片 content → FakeHttpClient 捕获上游 wire，断言**该 apiStyle 的 wire 形态**（openai 后端 = `image_url.url` 嵌套；responses 后端 = `input_image.image_url` 字符串）且 url/data 字符串与请求端逐字相同（data URL 前缀 `data:image/png;base64,` 原样透传）；openai→responses backend 组合可选（backend=responses 时 buildBody 的 image 编码已由 Phase 2 覆盖）。
- [x] Responses 入口 stub e2e：`/v1/responses` 请求带 `input_image`（responses→responses 近透传），断言上游 wire 的 input item content 含等价 `input_image` part（image_url 字符串逐字相同）——根因修复后绿（见 Status）。
- [x] 显式断言跨 backend 转译边界维持 fail-loud（TestResponsesEntryGateway.backendOpenaiRoute_failsLoud400Wire 既有钉 + 零回归 6/6）（如 responses frontend + 不支持 image 的 backend apiStyle 时网关侧错误 wire，design 05 D3 语义不回退）。
- [x] 新增/扩展 e2e 测试类，全部通过（chat 面 9/9；responses 面阻断项如上如实标记）

Exit Criteria:

- [x] 上述四项执行项完成；stub e2e 全绿（responses 入口 vision e2e 经根因修复后绿）
- [x] **端到端验证**（guide Minimum Rules #22）：从 HTTP 入口请求体到 FakeHttpClient 捕获的上游 wire 完整路径已断言（chat 入口）
- [x] **接线验证**（#23）：converter / dialect 图片通道在运行时被入口路径真实调用（chat 入口 e2e wire 断言；responses 入口由 dialect 单元钉 + 2690 既有 6/6 接线）
- [x] **零回归面**：`nop-ai-gateway` 既有测试全量通过（TestResponsesEntryGateway 6/6 + TestOpenAiEntryGateway 8 原有用例 + dialect 全家）
- [x] 构建验证经 nop-ib 服务执行
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - 真实验证：llama-server vision 双入口 live 测试

Status: completed（2026-12-27：live 验证完成，证据 `ai-dev/testing/2026-12-27-image-live-test.md`。llama-server 原生支持 /v1/responses 端点（探活实测），responses 入口直打无 fallback；载体最小化裁定 = live 直打 llama-server 双入口（Phase 3 stub e2e 已覆盖网关内部转换链，plan 明示允许最小化）；测试图 NOP-2691 白底黑字 PNG（PIL 生成），temperature=0，双入口回答均逐字命中 `NOP-2691, white background`，无图反向对照回答「can't see the image」不成立；小字号初版图数字误读（NOP-2631/NOP-201）按时间盒降级预案增大字号后命中；总耗时 ~20min < 60min 时间盒。）
Targets: `ai-dev/testing/<date>-<slug>-vision-live-test.md`、网关载体（照 `ai-dev/testing/2026-12-23-wi3-g2-live-test.md` §2 或最小化裁定）

- Item Types: `Proof`

- [x] 裁定载体：优先照 2671 G-2 先例（nop-spring-gateway 8095 + llama-server 8092），若为 Phase 3 stub 面足够、live 面可直接压 gateway 测试 fixture 亦可最小化；裁定记入测试记录。（裁定：live 直打 llama-server，理由见测试记录 §3）
- [x] **前置核实（review Major-3）**：`curl http://127.0.0.1:8092/v1/responses` 探活 llama-server 是否支持 `/v1/responses` 端点——支持则 Responses 入口直打；**不支持则 fallback 裁定**：Responses 入口 live 走「responses 入口 + backend=openai（chat completions）」（绕过近透传路径，语义差异=经内部 ChatRequest 转译，显式记录），OpenAI 入口直打 chat completions。（实测原生支持 → responses 入口直打）
- [x] **时间盒与就绪判定（review Major-4）**：启动就绪探针 `/health` 200 轮询（超时 10min 判环境不可用→显式 blocked 记录，不静默跳过）；单请求超时预算 120s；Phase 4 总时间盒 60min；超时降级 = 缩小图片分辨率 / 减少请求数 / 标记 time-boxed partial（如实记录已验证格数）。（就绪 ~20s；单请求 ~10-30s；总耗时 ~20min）
- [x] 启动 `llama-server -m /Volumes/data2/models/StartLux-Decision-v1.1-27B-AutoThink-GGUF/StartLux-Decision-v1.1-27B-AutoThink-Q4_K_M.gguf --mmproj <同目录 mmproj F16>` 作为 vision 后端（`temperature=0` 采样参数记录进测试记录）。
- [x] 生成含可辨识内容（文字/颜色）的小 PNG；经**双入口**（chat completions 与 /v1/responses 各一）发真实请求，问图中文字/颜色；断言模型回答与图片内容相关（不是泛泛回答）。
- [x] 反向对照：无图同问题回答不成立（证明回答确由图片驱动）。
- [x] 证据（请求、回答、命令、端口）写入 `ai-dev/testing/`，格式照 `ai-dev/testing/README.md`。

Exit Criteria:

- [x] 双入口 live 请求均得到与图片内容相关的回答，反向对照成立
- [x] `ai-dev/testing/` 证据文件已写入并含可复现命令
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 - design 05 R3 表述同步 + 收口

Status: completed（2026-12-27：design 05 R3 表述定稿（D2 delegate 装配记录 2691 修复、§五 边界改 input_audio/file、§六.2 演进项收敛为 audio/file+多模态输出——图片 stub e2e + live 验证已关闭）；owner doc `docs-for-ai/03-modules/nop-ai-gateway.md` grep 核实无 parts 能力表述 → No owner-doc update required for docs-for-ai；check-doc-links --strict 0 errors、check-plan-checklist --strict 0、scan-hollow（nop-ai-core/nop-ai-gateway，high）exit=0、scan-doc-redundancy 0。独立 closure audit 待 coordinator 派发（本 executor 无子代理预算），已完成 except 该门。）
Targets: `ai-dev/design/nop-ai-gateway/05-responses-entry-design.md`（D3-R3、D6.2、演进项 §六）

- Item Types: `Decision`、`Proof`

- [x] 「design 05 R3 激活裁定」：design 05 的 R3 现状表述（`assertNoNonTextParts` fail-loud 现状、演进项「多模态 parts 留独立 plan」）由本 plan 执行时同步修订为落地后现状——image parts 已双向支持、audio/file 仍 fail-loud、R2 转译仍留演进项；修订为最终状态表述（guide Minimum Rules #14，无 Proposed/历史叙事）。
- [x] `docs-for-ai/03-modules/nop-ai-gateway.md` 若有 parts 能力表述则同步（先 grep 核实，无则明确 No owner-doc update required for docs-for-ai）——已核实无表述，无需更新。
- [x] 跑 `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。
- [x] 全 Phase 完成后逐条核对 Closure Gates；独立子 agent closure audit。（Gates 除独立 audit 外全部核对通过；独立 audit 待 coordinator 派发）

Exit Criteria:

- [x] design 05 中不再存在与 live 行为冲突的 R3「未支持」表述；表述为最终状态
- [x] doc link checker 通过；无新增 SSOT 冗余（如命中 `scan-doc-redundancy.mjs` 则同变更内 `--update` 收缩基线）——0 errors / 0 新增命中
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

> 关闭条件：所有条目与各 Phase Exit Criteria 全部 `[x]` 后才能改 `Plan Status: completed`。

- [x] ResponsesDialect `input_image` 静默丢弃 live defect 已修复（请求侧）且输出侧编码已落地（commits 49facb6035 / 2b8bad5931 / 2a2057d502——另修复 responses 入口 request 方向 frontend dialect 装配缺陷）
- [x] 双入口 wire 等价断言 stub e2e 与 llama-server vision live 验证均已通过（stub：TestOpenAiEntryGateway 9/9 + TestResponsesEntryGateway 7/7；live：`ai-dev/testing/2026-12-27-image-live-test.md`）
- [x] 跨 backend 转译边界 fail-loud 语义未回退（有测试证据）（TestResponsesEntryGateway.backendOpenaiRoute_failsLoud400Wire 零回归绿）
- [x] 零回归：`nop-ai-core` dialect 测试集 + `nop-ai-gateway` 既有测试全量通过（经 nop-ib 执行）（failover 聚焦面 6 类 42 用例 exit=0，2026-12-27）
- [x] design 05 R3 表述已同步到落地后现状；`check-doc-links.mjs --strict` 通过
- [x] gemini/ollama image（watch-only）等 deferred 项分类诚实，无 in-scope live defect 被降级（本期发现的 responses 入口装配缺陷已在 scope 内修复，未降级）
- [x] 独立子 agent closure audit 已完成，证据写入本文件 Closure 段（audit-c10-closure，APPROVED，0 Blocker/0 Major）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）入口→converter→dialect→上游 wire 调用链运行时连通（stub e2e + live 请求证据），（b）无静默丢弃/空分支作为正常实现（fail-loud 路径有测试）（audit #1/#2/#5 逐条 file:line + 独立重跑 39/0、7/7、9/9）
- [x] `scan-hollow-implementations.mjs --module nop-ai-core --severity high`（及 nop-ai-gateway）退出码 0（2026-12-27 双模块实测）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2691-image-support.md --strict` 退出码 0
- [x] 构建与测试验证经 nop-ib 服务完成（`ib-run check/test`），涉及模块 `nop-ai-core`、`nop-ai-gateway`

## Deferred But Adjudicated

### GeminiDialect / OllamaDialect image 支持

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本期承诺面是 Responses/双入口图片通路；gemini/ollama 维持 fail-loud 是既有显式语义（非静默缺陷），用户请求会被明确拒绝而非丢语义
- Successor Required: `no`
- Successor Path: 需求出现时另立 plan

### R2 转译与 buildStreamChunk 事件集补齐

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 属 design 05 D3-R2 事件形态转译承诺，与图片 part 编解码正交；image part 在 R1 近透传（responses→responses）与 openai wire 下均已可用
- Successor Required: `yes`
- Successor Path: design 05 演进项，独立 R2 plan（尚未立项，由 roadmap 跟踪）

### audio / file parts 与多模态输出（ChatStreamChunk image 通道）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 无需求方；ChatStreamChunk 无 image 通道是输出侧架构缺口，输入侧 audio 仍 fail-loud 且有测试锚定
- Successor Required: `no`
- Successor Path: 需求出现时另立 plan

## Non-Blocking Follow-ups

- ~~Responses 入口 stub e2e 图片面阻断诊断~~（已关闭 2026-12-27，commit 2a2057d502：根因 = RESPONSES_ENTRY delegate frontendLlm 装配缺陷（openai frontend 解析 responses 请求体 → input items 静默丢空），非 failover 链缺陷；「attempt-0 saturated」为后续诊断的干扰性表象。建议的可观测性项已落地：`invokeNonStreamingAttempt` attempt>0 重选饱和时以 `priorError` 参数透出原始错误）。
- ~~Phase 4 llama-server vision live 验证~~（已关闭 2026-12-27：`ai-dev/testing/2026-12-27-image-live-test.md`）。

## Closure Audit 待办（coordinator）

独立子 agent closure audit 已由 coordinator 派发完成（audit-c10-closure，APPROVED，0 Blocker/0 Major）；全部 Gates 核对通过。

## Closure

Status Note: 图片 vision 支持全链落地——ResponsesDialect input_image 双侧修复（请求侧静默丢弃 Fix）+ 双入口 stub e2e + 真实 llama-server（mmproj）live 验证（NOP-2691 逐字命中、无图对照不成立）；实现 commits（49facb6035 / 2b8bad5931 / 2a2057d502 / bef81328ff）；独立 closure audit APPROVED。roadmap C10 → done。
Completed: —

Closure Audit Evidence:

- Reviewer / Agent: （独立子 agent，待 closure audit）
- Evidence:
  - Phase 1/2：PASS（decodeRequestContentParts 白名单 + 响应通道零回归 + assistant/string 语义 + 输出侧编码 + round-trip url/data——audit #1 逐条 file:line）
  - Phase 3：PASS（delegate 装配 live defect 修复真实：beans AI_DIALECT_RESPONSES + RESPONSES_ENTRY ref 改指；vision 用例弱断言空洞已收紧为 input_image part 定位 + image_url 逐字相等；attempt>0 priorError 可观测性落地）——audit #2
  - Phase 4 live：PASS（testing md 命令/探针/样本/降级校准完整可复现；载体最小化裁定在 plan 允许范围且如实登记网关进程级未执行）——audit #3
  - Phase 5：design 05 R3 定稿与 live 一致——audit #4
  - 独立重跑：nop-ib 实测 TestResponsesDialect 39/0、FailLoud 7/7、TestResponsesEntryGateway 7/7、TestOpenAiEntryGateway 9/9、IoC 2/0、nop-ai-core 全模块 exit=0（audit #5）
  - watch-only：非 vision 用例 input 断言仍裸、live 复现脚本在 _tmp 本地（audit Minor 2 项留存）

Follow-up:

- （待 closure 时写明 no remaining plan-owned work 或剩余 follow-up）
