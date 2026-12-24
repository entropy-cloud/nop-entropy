# 2675 WI7 用量/配额/管理面收口（per-user 用量记账 + 虚拟 key 配额执行 + 审计日志 + 管理页 + 文档收口）

> Plan Status: completed
> Last Reviewed: 2026-12-25
> Source: `ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md` WI7（line 34/121-127）；`ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md` §3.3/§3.5/§3.6/§3.7；plan 2674 WI6 Deferred #1（E-2.7 配额半行）与 Deferred #5（E-2.2 live defect）；plan 2671 WI3 缺陷清单
> Related: plan 2672（WI4 done：token 表 + GatewayTokenIdentity.quotaLimit 字段就位）、plan 2673（WI5 done：user-account 表 + BizModel + 凭据 SPI）、plan 2674（WI6 deferred：E-2.7 配额半行移交本计划）

## Purpose

把 roadmap WI7 收口到：每个经网关的 LLM 请求可归属到 (userId, backend account, model) 的用量记账；虚拟 key 的 `quotaLimit` 从「字段就位」变为「真实执行」（超出即 429/403 wire 拒绝）；请求审计日志落档且凭据/token 绝不落日志；nop-ai-web 提供虚拟 key 自助生成、user-account 绑定 CRUD 与用量报表管理面；`docs-for-ai` owner doc 与三家 agent 接入指南收口。plan 2674 移交的 E-2.7 配额拒绝半行在本计划补测。

## Current Baseline（逐项核实，带 file:line）

### 用量数据面

- `ChatUsage` 结构已具备全部记账所需字段：promptTokens/completionTokens/totalTokens/cacheHitTokens/cacheCreationTokens/cacheMissTokens/rawUsage（`nop-ai/nop-ai-api/src/main/java/io/nop/ai/api/chat/messages/ChatUsage.java:23-56`）。
- `ChatResponse.usage` 已挂接（`nop-ai/nop-ai-api/src/main/java/io/nop/ai/api/chat/ChatResponse.java:41,174-178`）。
- 流式 usage 通道已通（WI2 裁定⑧）：OpenAI 请求侧强制 `stream_options.include_usage=true`（`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/dialect/OpenAiDialect.java:208-215`），终端 usage 帧（空 choices + usage）解析有 fixture 回归（`nop-ai/nop-ai-core/src/test/java/io/nop/ai/core/dialect/TestDialectProtocolFixtures_C3_028.java:121-139`）。
- **gap：nop-ai-gateway 全模块无任何 `ChatUsage` 消费点**（grep `getUsage|ChatUsage` 于 `nop-ai/nop-ai-gateway/src/main` 零命中）——用量数据到达 `AiGatewayFailoverInterceptor`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/failover/AiGatewayFailoverInterceptor.java:93`，缓冲层 onComplete `recordSuccess` 在 :527）后即被丢弃，无记账出口。聚合表不存在。

### 虚拟 key 配额面

- `nop_ai_gateway_token` 表字段全部就位：tokenHash（uk）/userId/scope/expireTime/**quotaLimit**（`quota_limit BIGINT`，ORM 注释明文「执行属 WI7；null=不限」，`nop-ai/nop-ai-dao/src/main/resources/_vfs/nop/ai/orm/_app.orm.xml:1335-1338`）/enabled/version/审计四列（同文件 :1319-1355）。
- 解析侧已把配额带上链路：`GatewayTokenIdentity.quotaLimit` 字段就位（`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/auth/GatewayTokenIdentity.java:22,32-37`，注释「执行属 WI7」）——**gap：无任何消费点读它做拒绝判定**。
- 配额窗口键裁定已有 owner：03-multi-user-access-design.md §3.5——per-user 配额缓存键 = `(token hash, 计量窗口)`，窗口长度 TTL，由配额执行点维护；`ConcurrencyRegistry` 键**保持 `(provider, accountKey)` 不扩 user 维度**（设计结论 4 + §四.5 拒绝记录 5），per-user 限额与账号并发正交。
- wire 语义已备好出口：QUOTA_EXCEEDED → HTTP 429 + `insufficient_quota`（error wire 映射表 owner，`03-multi-user-access-design.md` §五映射表）；scope 不足 → 403 由 auth 拦截器出口（§3.6）。E-2.7 的「上游 429→RATE_LIMITED」半行依赖上游产出 429，本地 llama-server 不产（plan 2674 §E-2.7 行裁定），**本计划同样只在配额拒绝侧闭合 429 语义，上游 429 半行不纳入**。

### 管理面现状

- **nop-ai-web 有现成页面框架**（`main.page.yaml` + `view.xml` + `lib.xjs` + `_gen/` 的 AMIS 页面形态），且 **NopAiGatewayToken 与 NopAiUserAccount 两个实体的列表/详情页已存在**（`nop-ai/nop-ai-web/src/main/resources/_vfs/nop/ai/pages/NopAiGatewayToken/`、`NopAiUserAccount/`）——CRUD 后端也已存在：`NopAiGatewayTokenBizModel extends CrudBizModel`（`nop-ai/nop-ai-service/src/main/java/io/nop/ai/service/entity/NopAiGatewayTokenBizModel.java:13`）、`NopAiUserAccountBizModel extends CrudBizModel` + save 类级唯一校验（`NopAiUserAccountBizModel.java:28-35`）。
- **gap：无「自助生成」语义**——03-design §3.3 契约「生成只发生一次（管理面创建时返回明文），之后不可找回」，现 CRUD 页面无生成动作（明文→hash 的生成端点缺失）；无用量报表页面。

### 审计日志面

- 网关 logging 拦截器形态现成：`nopLoggingGatewayInterceptor` = `io.nop.gateway.core.interceptor.LoggingInterceptor`（`nop-service-framework/nop-gateway/src/main/resources/_vfs/nop/gateway/beans/gateway-defaults.beans.xml:25-28`，`nop.gateway.logging.enabled` 条件 bean），deployment 挂载链首位于 auth 之前（`nop-demo/nop-spring-gateway/src/main/resources/_vfs/nop/main/app.gateway.xml` `wi3-logging`）。
- 脱敏纪律已固化并有测试钉子：`AiAuthGatewayInterceptor.maskKey`（前 4 位 + 长度，`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/interceptor/AiAuthGatewayInterceptor.java:136`；回归测试 `AiAuthGatewayInterceptorTest.java:88-94`）；03-design §3.6 明文 token/apiKey/Authorization 头绝不落日志。

### 文档与素材面

- owner doc `docs-for-ai/03-modules/nop-ai-gateway.md` 已有多用户接入节（:47「WI4/WI5 已落地，WI6/WI7 随路线图推进」），**gap：无用量/配额/管理面节、无接入指南**。
- 三家 agent 配置样例素材齐备：E-1 fixtures 工具（`ai-dev/testing/fixtures/e1/tools/zcode-e1-config.md` + `capture_proxy.mjs`/`run_capture.sh`）+ WI6 实测 agent 配置样例（plan 2674 Phase 5「agent 配置样例随记录入库，记录 §6.4」）——整理进 docs-for-ai 的归属已由 2674 Non-Blocking Follow-ups 显式移交本计划。

### 裁定依赖面（Deferred / 遗留 follow-up 的归属裁定）

- **E-2.7 配额半行（plan 2674 Deferred #1）→ 纳入本计划 Phase 4**：successor path 明文「WI7 owner plan（配额实现后补测 E-2.7 配额拒绝半行）」。补测范围 = 配额拒绝语义（429/`insufficient_quota` wire 正确）；上游 429→RATE_LIMITED 半行维持环境不可测裁定，随 2674 归档注记不再追。
- **WI3 缺陷④（流式出口无 `data: [DONE]` 终止帧，plan 2671 :226 登记）→ 不纳入本计划**：缺陷面在 nop-gateway StreamingProcessor 流式出口（plan 2671 Deferred 明确 owner 面），与 WI7 的用量/配额/管理面结果平面不相交，属 WI3 遗留 defect successor（非「优化可延期」项，不能因路过而顺手扩 scope，也不能降级吞掉——在 Non-Goals 显式裁定 + successor 归属留 WI3 面处置）。与本计划的唯一交互：配额拒绝发生在流式首字节后时，沿用既有终止性 SSE error chunk 语义（03-design §五.1），不新增 wire 形态。
- **E-2.2 网关缺陷（plan 2674 Deferred #5，tool_calls 多轮 FAIL）→ 显式 Non-Goal**：successor 独立（nop-ai-gateway converter/buildMessages 面）。roadmap G-5 重判依赖它：G-5 当前 gating 保持，E-2.2 修复补测后才可重判（plan 2674 Closure Status Note）——本计划完成不解除 G-5，也不因 G-5 未满足而阻塞本计划交付。
- 多实例近似性（03-design §3.7）：配额计数为**进程内近似值**，不实现集中化共享存储（设计 §四.6 已拒绝）——计划内只落声明，不落代码。

## Goals

- per-user 用量记账：每次成功请求（含流式）按 (userId, backend account, model) 聚合计账（tokens/请求数），ORM model-first 新表 + 记账点接线到响应路径。
- 虚拟 key 配额执行：`quotaLimit` 真实生效——超限请求在 auth/路由预检被拒，wire 语义 429/`insufficient_quota`（QUOTA_EXCEEDED）或 403（scope 不足），配额窗口语义落档；null=不限零回归。
- 请求审计日志：(userId, model, backend account, token hash masked, 结果) 落结构化日志，凭据/token/Authorization 头绝不落日志（maskKey 纪律）。
- 管理面：虚拟 key 自助生成（one-api 模式：创建时明文仅展示一次）、user-account 绑定 CRUD（复用既有页面/BizModel 补缺）、用量报表页。
- 文档收口：owner doc 用量/配额/管理面节 + 三家 agent 接入指南（`docs-for-ai`）；INDEX/source-anchors 对账；doc link checker 0 error。
- E-2.7 配额半行补测闭环（plan 2674 Deferred #1 清账）。

## Non-Goals

- **E-2.2 网关缺陷修复（plan 2674 Deferred #5）**：独立 successor（nop-ai-gateway converter/buildMessages 面分析修复 + 补测）；本计划不修。roadmap G-5/WI6 重判依赖该 successor——G-5 gating 在本计划完成后仍保持，与本文档无关地等待 E-2.2 修复。
- **WI3 缺陷④流式 `[DONE]` 终止帧**：owner 面 = nop-gateway 流式出口（WI3 缺陷 successor 处置），不纳入本计划。
- 上游 429→RATE_LIMITED 半行实测（本地后端不产 429，环境不可测，plan 2674 已裁定）；并发饱和语义（plan 2674 Phase 3 已钉死）。
- 多实例集中化配额/熔断状态（03-design §四.6 已拒绝；§3.7 进程内近似性声明落档即可）。
- Keycloak JWT 用户的配额（quotaLimit 是虚拟 key 表字段；JWT 形态无配额载体，其限额不在本图——随 owner doc 如实声明）。
- 计费/成本换算（tokens→金额）、配额告警推送。

## Decision

- **D1（记账点）**：记账挂在 **failover 出口/响应路径**（非 auth 预检）——usage 只在响应完成时存在：非流式于缓冲层 onComplete（`AiGatewayFailoverInterceptor` recordSuccess 同位出口），流式于终端 usage chunk（`stream_options.include_usage` 已强制开启，数据源现成）。auth 预检只做配额**预检拒绝**（D2），不做记账。失败请求不记 tokens（无 usage），仅审计日志记结果。
- **D1b（tokenHash 载体裁定，评审 Major-1）**：`GatewayTokenIdentity` **新增 tokenHash 字段**（SHA-256 hex，与 `GatewayTokenHashes`/ORM 库值同算法），由两个 resolver 实现填充（VirtualKey 查表时取库值；JWT resolver 无表行 → hash = SHA-256(token) 本地计算）。SPI 形态变更回归面 = 两个 resolver + `AiAuthGatewayInterceptor` 构造点 + 既有测试构造器（列 Phase 1 执行项）。03-design §3.5 键裁定维持 token hash 不变。Phase 2 审计 tokenHash(masked) 同源。
- **D2（配额执行点）**：配额预检挂在 **auth 解析后、路由前的快路径**（复用 03-design §3.2 落地补节「403 快路径」形态：attempt 循环之前，NopException 建议状态码经 error wire 出口直出）——每请求一次判定（has quotaLimit 且累计窗口用量 ≥ limit → 429 QUOTA_EXCEEDED），不逐 attempt 判。键与窗口按 03-design §3.5：`(token hash, 窗口)` 进程内计数，DB 聚合表为持久事实源（近似性声明 §3.7）。**计量单位钉死 = totalTokens（ChatUsage.totalTokens，one-api 惯例；请求计数列仅审计参考不参与判定）**。**窗口语义钉死 = 固定栅格窗**：窗口长度配置项 `nop.gateway.ai-auth.quota.window-ms` 缺省 3600000（1h），起点对齐 epoch 固定栅格（windowStart = floor(now/window)*window），跨窗自然重置；聚合键「窗口起始」= 该栅格值（D3 良构）。`quotaLimit=null = 不限` 零回归；**无 userPrincipal attribute（本地适配器/直通形态）预检直通零改动**（§3.2 先例，测试钉子）。**计数器/DB 协议钉死（评审 Major-3）**：预检惰性初始化——窗口键首次出现时从 DB 窗口行读初始值（无行 = 0），内存增量；每请求记账同步 UPSERT 聚合行（与响应同事务面外、fire-and-forget 除外：写失败 log-and-continue 不影响响应，落档为已知近似性——重启窗口内的未落库增量会丢，§3.7 进程内近似声明覆盖）；预检读内存计数器（不逐请求读 DB）。**429 wire 机制钉死（评审 Major-5）**：配额预检异常携带专用错误码 `nop.err.ai.gateway.quota-exceeded`（新码，建议 httpStatus 429），`OpenAiGatewayErrorResponseMapper` 为该码产出 `type=insufficient_quota, code=insufficient_quota` 专用映射分支（不经 ErrorClassification，同 2673 预检形态）——E-2.7 补测断言即此形态。
- **D3（聚合表形态）**：ORM model-first 新表（Protected Area：ORM 模型 plan-first——本计划即 plan，先例 WI4/WI5 同路径），聚合键 (userId, accountKey, model, 窗口起始)，含 tokens 累计列与请求计数列；计入方向 = 窗口内增量累加（UPSERT），不做逐请求明细行（审计走日志面，明细不在 DB）。
- **D4（管理页形态）**：nop-ai-web 已有 AMIS 页面框架 + 两实体既有页面，裁定**沿用既有页面形态**：`NopAiGatewayToken` 页补「生成」自助动作（BizModel 新增生成方法：入参 scope/quotaLimit/expireTime；normalize+hash 复用 `GatewayTokenHashes` 同算法——生成 key 必须能过 auth 校验；明文仅创建响应返回一次）、`NopAiUserAccount` 页补绑定 CRUD 缺口、新建用量报表页（读聚合表 BizModel 查询方法）；不引入新前端框架。
- **D5（审计日志形态）**：新增 AI 路由审计拦截器（挂载链 auth 之后）或扩展 LoggingInterceptor AI 分支，二选一在 Phase 2 执行时按实现面最小化裁定；日志字段 = userId/modelClass/model/backend accountKey(masked)/tokenHash(masked)/结果(状态码或错误分类)/耗时/用量摘要；脱敏沿用 `maskKey` 先例并有防泄漏测试钉子（先例 `AiAuthGatewayInterceptorTest`）。

## Execution Plan

### Phase 1 - per-user 用量记账 + 虚拟 key 配额执行

Status: completed
Targets: `nop-ai/nop-ai-dao`（新聚合表 ORM model-first）、`nop-ai/nop-ai-gateway`（记账点 + 配额预检）、`nop-service-framework/nop-gateway`（配额预检挂接面，若需）

- Item Types: `Feature | Decision`

- [x] D3 聚合表 model-first 落地：ORM 模型 + 生成 `_gen`（Protected Area 纪律：改 model 不改 `_gen`）+ H2 DDL 兼容验证
- [x] 记账点接线（D1）：非流式 onComplete 与流式终端 usage chunk 两条路径均把 ChatUsage 按 (userId, accountKey, model) 聚合写入（含流式——本地后端 usage 帧已有 `include_usage` 数据源）
- [x] **流式 usage 捕获机制核实**（评审 Minor-6）：确认终端 usage 帧在流元素/缓冲层可见且可在 recordSuccess 同位出口读取；若缓冲重放层不透 usage 帧则记录最小接面方案（避免临时改设计）
- [x] **GatewayTokenIdentity.tokenHash 字段扩展**（D1b）：两个 resolver 填充 + 拦截器构造点 + 既有测试构造器同步（SPI 变更回归面）
- [x] 配额预检执行（D2）：quotaLimit 消费点落地（读 `GatewayTokenIdentity.quotaLimit`），超限 429/QUOTA_EXCEEDED 快路径拒绝（零 attempt 消费），null=不限直通；配额窗口计数维护（03-design §3.5 键）
- [x] scope 不足 → 403 语义核对（auth 出口已有，补钉子确认配额路径不绕过）
- [x] 多实例近似性声明落 owner doc（§3.7 引用，不实现集中化）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 聚合表 ORM 模型存在且生成物一致（`_gen` 与 model 同步，无手改）
- [x] **新增功能测试**（rule #25）：聚合写入单测（非流式/流式两路径各一）、配额预检单测（超限 429 / 未超限直通 / null 不限 / 窗口滚动各一）、scope-403 钉子
- [x] **端到端验证**（rule #22）：测试用户带 quotaLimit 虚拟 key 经 `/v1/chat/completions` 发请求 → 响应成功后聚合表出现该 (userId, accountKey, model) 行且 tokens>0；随后把窗口用量推到 limit → 同 key 再发请求 → 429 + `insufficient_quota` wire（流式首字节前形态）
- [x] **接线验证**（rule #23）：断言/mock verify 记账组件在响应路径被运行时调用（非仅 bean 存在）；配额预检在 auth 之后、failover attempt 之前被调用
- [x] **无静默跳过**（rule #24）：quotaLimit 消费分支无空实现；usage 缺失（上游未回 usage）时记账行为显式定义并测试（记 0/跳记的裁定落档，不留 TODO）
- [x] 零回归：无 quotaLimit（null）既有链路测试全绿
- [x] owner doc：`docs-for-ai/03-modules/nop-ai-gateway.md` 用量/配额节已更新（含 §3.7 近似性声明）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 请求审计日志

Status: completed
Targets: `nop-service-framework/nop-gateway` 或 `nop-ai/nop-ai-gateway`（D5 二选一落点）、`nop-demo/nop-spring-gateway`（挂载）

- Item Types: `Feature`

- [x] D5 落点裁定（新拦截器 vs LoggingInterceptor AI 分支，按最小面裁定并记录理由）
- [x] 审计字段落地：userId/model/backend accountKey(masked)/tokenHash(masked)/结果/耗时/用量摘要
- [x] 脱敏纪律执行：token/apiKey/Authorization 头绝不落日志；maskKey 复用先例
- [x] 拦截器挂载进 gateway 拦截器链（MOUNT CONTRACT：bean 注册 + 显式挂载）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] **新增功能测试**（rule #25）：审计拦截器单测——字段完整性（流式/非流式各一）+ **防泄漏断言**（日志输出不含明文 token/apiKey，masked 形态与 `AiAuthGatewayInterceptorTest` 同级钉子）
- [x] **接线验证**（rule #23）：拦截器在 `/v1/**` 路由运行时被调用（日志输出证据/测试 verify）
- [x] **无静默跳过**（rule #24）：身份缺失（userPrincipal null）时审计行为显式定义并测试
- [x] 端到端验证：一次经网关请求产生一条含全部字段的审计日志记录（测试内断言；live 旁证见 `ai-dev/testing/2026-12-25-wi7-e27-quota-live-test.md` §4）
- [x] owner doc 更新：审计日志字段与脱敏纪律节（若 Phase 1 已建节则并入）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - nop-ai-web 管理页

Status: completed
Targets: `nop-ai/nop-ai-web/src/main/resources/_vfs/nop/ai/pages/`、`nop-ai/nop-ai-service`（BizModel 生成/查询方法）

- Item Types: `Feature`

- [x] 虚拟 key 自助生成（D4/one-api 模式）：`NopAiGatewayTokenBizModel` 新增生成方法（随机明文 → 仅存 hash → 明文仅本次响应返回）；页面补生成动作 + 一次性展示
- [x] `NopAiUserAccount` 绑定 CRUD 页面缺口补齐（复用既有 BizModel save 校验：类级绑定唯一）
- [x] 用量报表页：读 Phase 1 聚合表（BizModel 查询方法，按 userId/accountKey/model/窗口过滤）
- [x] 页面经既有 codegen 流程生成（`gen-page.xgen`，不手改 `_gen`）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] **新增功能测试**（rule #25）：生成方法单测（明文不落库、hash 一致、两次生成不同 key）、报表查询方法单测；页面存在性测试（先例 `NopAiWebPagesTest`）
- [x] **无静默跳过**（rule #24）：生成失败（如随机源异常）显式抛错，不返回空明文
- [x] 端到端验证：生成 → 用该 key 过网关发请求 → 报表页查询可见该 key 的用量行（管理面闭环；live 旁证 = H2 直插虚拟 key（同 hash 算法/同库 schema）经网关 200 → 聚合表出现该用户用量行，见 `ai-dev/testing/2026-12-25-wi7-e27-quota-live-test.md` §4；管理页生成动作 GraphQL 面经 `NopAiGatewayTokenBizModel` 单测钉住）
- [x] 管理端页面手工验收记录落 `ai-dev/testing/`（roadmap WI7 出口明文要求）
- [x] owner doc 更新：管理面使用说明节
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - E-2.7 配额半行补测 + 接入指南文档收口

Status: completed
Targets: `ai-dev/testing/`（补测记录）、`docs-for-ai/03-modules/nop-ai-gateway.md`、`docs-for-ai/`（接入指南新文件）、`docs-for-ai/INDEX.md`、`docs-for-ai/04-reference/source-anchors.md`；依赖 Phase 1 配额执行

- Item Types: `Proof | Follow-up`

- [x] E-2.7 配额拒绝半行实测（清 plan 2674 Deferred #1）：真实虚拟 key 超限 → 429/`insufficient_quota` wire 证据，命令+输出落 `ai-dev/testing/`；上游 429 半行照 2674 裁定注记为环境不可测
- [x] 三家 agent 接入指南写入 `docs-for-ai`（素材：`ai-dev/testing/fixtures/e1/tools/zcode-e1-config.md` + WI6 记录 §6.4 配置样例；dsh/opencode/zcode 各含 baseURL+token/JWT 配置形态）
- [x] owner doc 收口：多用户接入节状态更新（WI7 落地）、配额/用量/管理面节复核与 Phase 1-3 产出一致
- [x] `docs-for-ai/INDEX.md` 与 `docs-for-ai/04-reference/source-anchors.md` 对账（新增指南文件路由）
- [x] plan 2674 Deferred #1 清账注记（该文件为 deferred 终态历史计划，按 guide rule #20 默认不回写——清账状态由本计划 Closure + roadmap 状态块承担，仅在 coordinator 确认下做最小注记；实测记录 `ai-dev/testing/2026-12-25-wi7-e27-quota-live-test.md` 即清账证据）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] E-2.7 配额半行实测记录完整（命令 + wire 输出 + 判定），2674 移交语义闭合
- [x] 接入指南三家 agent 各有可复制配置样例，与实测记录一致
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（roadmap WI7 出口明文要求）
- [x] doc-redundancy 基线不新增命中（规范性文档无状态 token/计划引用违规；命中则同变更内 `scan-doc-redundancy.mjs --update` 收缩）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects 已修复或显式移出（本计划无自认缺陷修复项；E-2.2/缺陷④归属已在 Non-Goals 裁定且 successor 明确）
- [x] 交付行为达成：记账/配额执行/审计日志/管理页/文档五面均有 live 证据（非仅接口存在）
- [x] 配额执行端到端接线验证通过（Phase 1 Exit Criteria 端到端项）
- [x] 每个 Phase 的 Exit Criteria 全部 `[x]`
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步（`docs-for-ai/03-modules/nop-ai-gateway.md`、INDEX、source-anchors）
- [x] **与 WI6/G-5 的关系裁定（显式记录）**：本计划完成 = E-2.7 配额半行闭合，但 **G-5 gating 不因此解除**——G-5 重判唯一依赖 E-2.2 网关缺陷修复（plan 2674 Deferred #5 独立 successor）；roadmap WI7 状态流转（todo→planned→done）由 coordinator 在独立 closure audit 后串行写状态块
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（写入本文件 Closure 段）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai-gateway --severity high` 退出码 0
- [x] 构建/测试经 nop-ib 服务（AGENTS.md Commands：`ib-run check --paths <变更文件>`；受影响模块 `nop-ai-dao`/`nop-ai-gateway`/`nop-gateway`/`nop-ai-service`/`nop-ai-web` 测试全绿）——非纯文档计划，构建验证不可豁免
- [x] checkstyle / 代码规范检查通过

## Deferred But Adjudicated

### 上游 429→RATE_LIMITED 半行实测

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本地 llama-server 不产 429（plan 2674 E-2.7 行已裁定环境不可测），验证对象不存在；配额拒绝侧 429 语义已由 Phase 1/4 闭合，RATE_LIMITED 分类映射既有实现（`AiGatewayFailoverInterceptor.java:416-417`）不在本计划变更面。
- Successor Required: `no`（可在可产 429 的真实上游环境随时补测）

### JWT 形态用户配额

- Classification: `watch-only residual`
- Why Not Blocking Closure: quotaLimit 是 `nop_ai_gateway_token` 表字段，JWT 形态无配额载体（设计 §3.3/§3.4 语义分立）；本计划目标面是虚拟 key 配额执行，JWT 限额属新需求非缺陷，owner doc 如实声明边界。
- Successor Required: `no`（若有产品需求另行立项）

## Non-Blocking Follow-ups

- 执行偏差注记（orm-interceptor-cache 防御性清理、E2E harness 宽松 parse 的 usage-按-0-记路径、他人 WIP 面未触碰）：见 `ai-dev/logs/2026/12-25.md` WI7 条目（commit 61bd0a7fed 提交消息所指偏差明细实际落点）

- WI3 缺陷④⑤⑦⑧其余项处置进度跟踪（owner 面 = WI3 缺陷 successor / failover 面，与本计划结果平面不相交）
- 用量报表的导出/图表形态增强（优化候选，核心报表数据面 Phase 3 已覆盖）

## Closure

Status Note: 四 Phase 全部完成；E-2.7 配额半行补测 PASS（plan 2674 Deferred #1 清账：quotaLimit=1 → 429 insufficient_quota wire，NULL 对照 200，聚合表/审计 live 旁证）。独立 closure audit APPROVED-with-corrections，修正项已落（Closure 勾选/scan-hollow 模块名/偏差注记落点）。roadmap WI7 → done；G-5 gating 不因此解除（E-2.2 successor 独立）。
Completed: 2026-12-25

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2675（独立子 agent，fresh session @ 61bd0a7fed）
- Evidence:
  - D1b/D2/D3/D4/D5 逐条源码级核对 PASS（tokenHash 两 resolver 填充、checkQuota 在 precheckMultiUserAccess 同位快路径、quota-exceeded 专用分支不经 ErrorClassification、固定栅格窗+uk 四键、generateToken hash 一致性断言、审计脱敏防泄漏钉子）
  - 记账接线两路径源码追踪 PASS；usage 缺失按 0 记为显式 rule#24 路径（测试在位）
  - 测试抽查 PASS（Manager 15 / Quota wire 4 / ChainE2E 3 / Audit 6 / Generate+Report 4）；E-2.7 live 记录 wire/DB/审计三面旁证
  - 零回归面 PASS（autowire-candidate 模式保留、既有测试仅构造器同步、断言未削弱、live NULL 对照 200）
  - 门禁：check-plan-checklist --strict exit 0；check-doc-links --strict exit 0；scan-hollow --module nop-ai/nop-ai-gateway --severity high exit 0
  - Deferred 分类检查：无 in-scope live defect 被静默降级；G-5 gating 不因本计划解除（Closure Gate 明文）

Follow-up:

- 执行偏差注记落点：ai-dev/logs/2026/12-25.md WI7 条目（orm-interceptor-cache 防御性清理、E2E harness usage-按-0-记路径）
- 观察：审计 result 字段成功态记 biz-ok 的 0（javadoc 已声明语义）；上游 429→RATE_LIMITED 半行环境不可测（2674 裁定）
