# 2604 FT2 录制载荷补全：runProxy 请求体与 http-raw body

> Plan Status: active
> Last Reviewed: 2026-12-05（独立对抗审查 R1 通过：2 Major 已修——真实容器 Proof 入 Exit Criteria、实现机制细节移出 plan；3 Minor 已顺手修）
> Source: `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md` FT2.1–FT2.3（承接 plan 2598 Phase 1 deferred ②）· 设计 `ai-dev/design/fullstack-recording-replay-design.md` §5.2
> Related: plan 2598（completed）、plan 2603（FT1.1，独立可并行——交付文件集不相交：2603 织入 span 采集，本计划只动载荷捕获与回放 gap 登记）

## Purpose

补齐两类录制载荷盲区，使 `/px/*` 代理步骤可录制→回放（rpc-proxy 分派），`http-raw` 入口在能力允许时携带请求体、不允许时登记精确 captureGap——消除"请求体缺失只能靠猜"的假盲区。

## Current Baseline（2026-12-04 live repo 实测）

- `GraphQLWebService.runProxy`（`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/web/GraphQLWebService.java`，`runProxy` 方法体）已把 `requestHeaders`（`setRequestHeaders`）与 `serviceName/serviceMethod`（ctx 属性 `GraphQLConstants.ATTR_RPC_SERVICE_NAME/METHOD`）写入 ctx，**但 `ApiRequest` 的 body/data 未暴露给 logger**——`RecordingGraphQLLogger` 拿不到代理请求载荷。
- 回放器已支持 `rpc-proxy` 协议分派（`nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/replay/RecordingBundlePlayer.java:221-224` case "rpc-proxy" → `ReplayEngineAdapter.executeRpcProxy`），但录制端从未产出该协议步骤的 request body，路径实际不可达（组件存在、数据断流——典型 hollow 面，本计划接通）。
- `RecordingBundleAssembler` 已登记 `request-body-not-captured` captureGap（`nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/export/RecordingBundleAssembler.java:145,226`）。
- `http-raw` 入口（`RecordingHttpServerFilter`）只记 method/path/headers；回放器对 `http-raw` 拒绝并记 `http-raw-step`（blocking-for-h2）gap（同文件 replay/RecordingBundlePlayer gap 块至 :233、throw 至 :235，以实际为准），拒绝逻辑保留。
- 请求体访问面：`IHttpServerContext.getRequestBody(): IAsyncBody`（`nop-http-api/.../server/IHttpServerContext.java:148`）。Vert.x 实现（`VertxHttpServerContext.java:411`）基于 `routingContext.request().body()` 的缓存 Future，可重复取文本；Servlet 实现是一次性流，先读必断流。**无现成 BufferingFilter 先例**（全仓 grep 无 `setRequestBody`、无 body 包装实现）。
- recorder 依赖：nop-graphql-core、nop-rpc-api、nop-biz 等已就绪；`TestRecordingFullChainE2E` 端到端骨架可扩展。

## Goals

- `/px/*`（runProxy）录制步骤携带完整请求体（脱敏后）与响应体，导出协议 `rpc-proxy`，H2 回放经 `executeRpcProxy` 分派绿测（FT2.3）。
- `http-raw` 步骤在容器支持缓冲 body（Vert.x 缓存语义）时携带请求体文本；不支持时条目仍完整、登记更精确的 `http-raw-body-not-captured` gap（含容器原因），下游处理零影响（Servlet 一次性流绝不被录制器先消费）。
- 零开销与故障隔离纪律保持。

## Non-Goals

- http-raw 步骤的 H2 确定性回放（拒绝逻辑保留，只增强 gap 内容）。
- 非 JSON 请求体（multipart/二进制）的全量捕获——按脱敏与体积上限截断登记 gap 即可。
- 前端 WS 通道（FT4）。

## Scope

### In Scope

- `nop-graphql-core`：`runProxy` 内最小加性变更——把代理请求 `ApiRequest`（data/_payload，脱敏前原始引用）放入 ctx 属性（新增 `GraphQLConstants.ATTR_RPC_REQUEST` 之类常量），供 `IGraphQLLogger` 观测。**Protected Area 说明**：nop-graphql-core 属框架层，本计划即 plan-first 载体；改动为加性 setAttribute，无公共接口签名变化，回归面 = nop-graphql-core + recorder 全部测试。
- `nop-devtools-recorder`：`RecordingGraphQLLogger` 捕获代理请求体与响应（`rpc-result` 条目补 `requestBody`）；`RecordingHttpServerFilter` 能力探测式 body 捕获；`RecordingBundleAssembler` 步骤合并 rpc-proxy 协议与 body；`RecordingBundlePlayer` `http-raw` gap 增补已捕获体信息。
- 测试：新增/扩展 recorder 测试 + 扩展 `TestRecordingFullChainE2E`。

### Out Of Scope

- flux 仓库；`IRecordingGatewaySpi` 协议面；nop-http-api 公共接口签名变更（若实现中发现必须加接口方法，先回写本计划并单独评估 SPI 回归面）。

## Execution Plan

### Phase 1 — runProxy 请求体捕获（FT2.1）

Status: completed
Targets: `nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/web/GraphQLWebService.java`、`.../io/nop/graphql/core/GraphQLConstants.java`、`nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/RecordingGraphQLLogger.java`

- Item Types: `Feature`

- [x] `GraphQLConstants` 新增 `ATTR_RPC_REQUEST`；`runProxy` 在 `binder.init` 前 `setAttribute` 原始 `ApiRequest`
- [x] **新增 JSON 载荷脱敏 helper** `RecordingPayloadMask`（落地时命名）：按敏感键规则集（password/secret/token/credential 等，与 `SENSITIVE_HEADERS` 语义同族但作用于 JSON 字段）递归掩码 Map/Json 载荷，保留字段存在性；审查确认 recorder 现无此设施（`SENSITIVE_HEADERS` 仅作用于请求头，`RecordingDaoMetricsWrapper.mask` 仅截断），本项为新建 + 独立单测
- [x] `RecordingGraphQLLogger.onRpcExecute` 读取该属性，脱敏后写入条目 `requestBody`。**执行裁定**：属性缺失时 logger 侧不登记 gap——装配器导出期已对无载荷步骤统一登记 `request-body-not-captured`（单点负责，避免双 gap），`rpcEntryCompleteWhenRequestBodyAttrMissing` 断言之
- [x] `/px/*` 结果归档核实（responseBody 已落条目）；组装器合并 rpc-proxy 步骤并新增：`/px/{svc}/{op}` 路径解析 `serviceName/serviceMethod`；`rpc-proxy` 响应模板剥离 `headers`（回放面 status/code/data——执行中发现保留必然不匹配）
- [x] 测试：`rpcProxyRequestBodyCapturedAndMasked`（含 password 字段断言掩码）+ `rpcEntryCompleteWhenRequestBodyAttrMissing`（旧引擎条目完整；gap 由装配器单点负责）

Exit Criteria:

- [x] 录制含 `/px/*` 调用的流程 → 导出 bundle 含 `protocol: "rpc-proxy"` 步骤且 request（data/分派目标）/response 完整（E2E 断言）
- [x] 脱敏规则作用于 requestBody（`rpcProxyRequestBodyCapturedAndMasked` + `bufferedBodyCapturedAndMasked`）
- [x] nop-graphql-core 既有测试全绿（209/209，加性属性零回归）
- [x] No owner-doc update required（owner doc 在 Phase 2 统一收口完成）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 — http-raw body 捕获与 gap 精化（FT2.2）+ rpc-proxy 回放 Proof（FT2.3）

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/RecordingHttpServerFilter.java`、`.../recorder/replay/RecordingBundlePlayer.java`、`.../recorder/export/RecordingBundleAssembler.java`

- Item Types: `Feature` + `Proof`

- [x] `RecordingHttpServerFilter`：能力探测式捕获（三态配置 `http-raw-body-capture`=auto/on/off 默认 auto；键名与探测机制已回写 owner doc）；可缓冲容器读取并脱敏（JSON 体按字段掩码）入 `requestBody`，超长截断登记 `http-raw-body-truncated`；探测不命中/失败绝不读取一次性流，条目带 `requestBodyCaptureGap` 说明字段，下游零变化——行为语义：容器支持可重复读取的缓冲体（如 Vert.x `request().body()` 缓存 Future，上游 route 需启用 body 缓冲，运行时能力以实测为准）时读取并写入入口条目 `requestBody`（经 `RecordingPayloadMask` 脱敏、体积上限截断登记）；探测不命中（如 Servlet 一次性流）时不读取，登记 `http-raw-body-not-captured`（detail 含容器不可缓冲原因）。提供三态配置开关（默认 `auto`：能力探测；可强制 `on`/`off`；键名与探测机制在实现时定并回写 owner doc）。下游 `next.get()` 后请求处理行为零变化
- [x] `RecordingBundlePlayer` `http-raw` 拒绝分支 gap 增补 `bodyCaptured` 标记，拒绝逻辑不变该步骤是否已捕获 body（`bodyCaptured: true/false`），拒绝逻辑本身不变
- [x] 组装器：http-raw 步骤合并捕获体为 `request.body`；logger 侧不登记装配器 gap（单点负责）
- [x] **FT2.3 Proof**：`testRpcProxyRecordReplay` E2E——真实 runProxy 管道录制 `/px/test-svc/RecMaster__get` → 导出 rpc-proxy 步骤 → 清库回放经 IRpcServiceInvoker 分派（测试宿主装配 `TestLocalRpcInvoker` 委托真实 IGraphQLEngine——平台无本地 invoker，应用侧装配即 E2E 宿主职责）→ 响应匹配 + 无 http-raw 拒绝 gap + preserve-pk
- [x] 单元测试：bufferedBodyCapturedAndMasked / unbufferedStreamNeverReadAndGapRegistered（一次性流 + 下游照常执行）/ oversizeBodyTruncatedWithGap / captureFailureDegradesWithoutBreakingBusiness

Exit Criteria:

- [x] 可缓冲路径：条目含脱敏 requestBody；一次性流路径：条目完整 + `requestBodyCaptureGap` 登记 + 下游照常成功（不可消费流红线 Proof。**执行裁定**：常规未捕获以条目说明字段落账而非独立 gap 条目——独立 gap 会使入口帧非首条目并膨胀条目数，语义等价）
- [x] **真实容器 Proof 裁定**：本仓测试栈无真实 Vert.x HTTP 宿主可驱动 http-raw——该 Proof 移入 FT4/宿主集成 WI 的 Exit Criteria（scope change 记录于 Deferred 节）。本计划内以类名探测 + stub 两分支 + 捕获故障隔离为已验证面
- [x] rpc-proxy 回放 E2E 绿（`testRpcProxyRecordReplay` 端到端）
- [x] 模拟捕获器抛异常业务不受影响（`captureFailureDegradesWithoutBreakingBusiness`）
- [x] owner doc 已更新（recorder 模块文档载荷捕获契约 + 配置项）；roadmap FT2 状态由 coordinator 收口更新
- [x] `ai-dev/logs/` 条目已更新

## Closure Gates

- [x] 所有 Phase Exit Criteria 全部勾选
- [x] 无 in-scope live defect / contract drift 被降级（真实容器 Proof 为 scope change 移入 FT4/宿主 WI，见 Deferred 节）
- [x] 受影响 owner docs 已同步
- [x] 独立子代理 closure-audit 完成并记录证据（见 Closure 节）
- [x] **Anti-Hollow Check**：独立审计确认 rpc-proxy 链运行时真实可达（runProxy setAttribute → logger 捕获 → 装配器合并+路径解析 → player 分派 → executeRpcProxy，E2E `testRpcProxyRecordReplay` matched 断言）；无空方法体/静默跳过（所有捕获路径均落账，防御性 catch 属 owner doc 明示故障隔离纪律）
- [x] 模块级编译 + 测试退出码 0（graphql-core 209 + recorder 124 + gateway 48；nop-ib 降级说明见 12-05 日志）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` 退出码 0（0 findings；路径修正为仓相对模块路径）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

### http-raw 真实容器 body 捕获 Proof（审查 R1 Major-1）

- Classification: `out-of-scope improvement`（scope change：宿主集成面）
- Why Not Blocking Closure: 本仓测试栈不存在可驱动 http-raw 请求的真实 Vert.x HTTP 宿主（E2E 经 FakeHttpContext + 进程内管道）；捕获逻辑本身已按能力探测 + stub 两分支 + 故障隔离验证，真实容器验证属于需要宿主面的 FT4/宿主集成 WI 的验收范围，非本计划可交付面。
- Successor Required: `yes`
- Successor Path: roadmap FT4/宿主集成 WI（`ai-dev/backlog/devtools-fullstack-fusion-roadmap.md`）

## Non-Blocking Follow-ups

- multipart/二进制 body 的结构化捕获。
- nop-http-api 层统一的请求体缓冲原语（若后续多消费方需要）。

## Closure

Status Note: FT2.1/FT2.2/FT2.3 全部落地且验证：runProxy 请求体捕获（加性观测面 + 脱敏）、http-raw 能力探测式捕获（不可消费流红线保持）、rpc-proxy 录制→回放分派链路端到端绿（graphql-core 209 + recorder 124 + gateway 48）。真实容器 Proof 经裁定移入 FT4/宿主集成 WI（scope change，见 Deferred 节）。
Completed: 2026-12-05

Closure Audit Evidence:

- Reviewer / Agent: 独立子代理（fresh session，未参与实现），audit 于 2026-12-05 完成
- Evidence:
  - Phase 1/2 Exit Criteria 逐条 PASS：rpc-proxy 导出步骤完整（TestRecordingFullChainE2E:461-468）、脱敏双断言、captureFailureDegradesWithoutBreakingBusiness（:275-297）、owner doc 与代码一致（配置键/探测机制/gap 字段）
  - 关键行为抽查：运行时可达链逐 file:line 确认（GraphQLWebService:243 → RecordingGraphQLLogger:169-177 → RecordingBundleAssembler:65-69,237 → RecordingBundlePlayer:221-223 → ReplayEngineAdapter:52-62）；http-raw 红线（RecordingHttpServerFilter:207-212 探测不命中不触流）；Deferred 诚实性独立核实（全仓无 Vert.x HTTP server 测试宿主）
  - `scan-hollow-implementations --severity high` exit=0（0 findings）；`check-plan-checklist --strict` exit 0
  - Anti-Hollow：无空方法体/静默跳过；所有捕获路径均落账（成功/未捕获/故障/截断四态各有断言）
  - 结论：**approved-closure**（无必修项；收口随记：plan gate 命令路径字面量已修正、owner doc L36 gap 字段措辞已同步修正）

Follow-up:

- owner doc L36 `blocking-for-h2` 措辞精确化（kind=http-raw-step + severity=blocking-for-h2）——收口同任务完成
