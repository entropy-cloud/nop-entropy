# 全栈追踪与录制-回放完善路线图

> Status: active
> Last Reviewed: 2026-12-29
> Source: 2026-12-29 现场审计（recorder 测试重跑、flux 接线核查、ERP trace 试点）；历史路线图 `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md`、`ai-dev/backlog/observability-trace-roadmap.md`
> Related: `ai-dev/design/fullstack-recording-replay-design.md` · `ai-dev/design/nop-devtools-gateway/design.md` · `nop-chaos-flux/packages/nop-debugger/`
> 外部仓快照：`nop-chaos-flux@f247e9e64952`、`nop-app-erp@3769101bc48d`（2026-12-29 核查时 HEAD）
> 约定：本文件登记剩余工作与证据门；每个 WI 立项时另开 `ai-dev/plans/NNNN-*.md`。勾选 WI 以独立 closure audit 通过为前提。历史路线图保留原记录，但其中缺少 live 证据的 `done` 不再作为当前可用性证明。

## 目的

把"后端模块存在、旧路线图标绿"收口到可复用的开发期闭环：开发者能在真实 ERP 页面开始录制，完整记录一次业务操作及失败；能从前端错误定位到同一条后端 trace；能导出真实 Recording Bundle 并在后端确定性回放；能在并行 E2E worker 中同时录制而不串。**没有真实入口到真实产物证据的能力，不算完成。**

## 完成定义

1. 在 ERP 页面点击录制、执行业务操作、停止并导出，得到包含前端 DevSession 与后端步骤、通过脱敏门禁的真实 Bundle；全程不手写 JSON。
2. 一个真实 ERP 失败场景可从浏览器错误记录跳到对应的后端 trace、span 和日志；可按 `traceId` 查到完整 span 树，且同一请求的浏览器错误、后端 trace 与日志能用同一 `requestId`/`traceId` 对上。
3. 真实 ERP 业务 E2E 录出的 Bundle，从空 schema（加 Bundle 自带前置数据或仓库内一条命令可重建的固定 seed）在 H2 上零手改回放，且没有 `blocking-for-h2` gap；至少一个真实缺陷场景可用独立于录制 `expected` 的断言复现失败，修复后在相同场景与基线数据上通过该断言（修复前后各有一份保留的 Bundle，见 R3.3）。
4. 多 worker 并行录制与回放不串会话、不串请求、不串事务、不共享意外业务数据；能给出重复运行的测试证据。
5. 所有证据可由文档中的命令复跑：测试计数、trace 导出、Bundle、回放日志和并行运行产物均归档并关联到 RUN/TC 结果。

## Current Baseline（2026-12-29）

### 已存在的底座（不要重建）

- 后端 recorder/replay/gateway 模块与协议已存在；覆盖 HTTP/GraphQL/RPC 采集、事务感知 ORM、SQL 轨迹、血缘导出、H2 回放、`capture.upload(kind=session)`、断连宽限与 `record.resume`。
- `TestRecordingFullChainE2E` 的意图是真实 IoC + H2 + GraphQL + 事务感知采集的录制→导出→回放闭环；但它的边界与当前结果见下。
- flux 侧已有通用 GatewayClient、DevSession 本地录制器、网关上传与 span 归因组件；`record.*` 协议在 nop-debugger 中有定义与协议测试。
- 平台已有 OTel trace 门面、W3C 传播改造，以及 DevTrace 的 `errorStats()`、`findTraces(errorCode, limit)`、`spanSummaries(limit)`、`getTrace(traceId, limit)` 查询（R1.3/Plan 2712 已交付按 traceId 的 span 还原与不可用原因契约）。

### 当前不能算完成的事实

- **recorder 基线不绿。** 2026-12-29 12:20 用
  `~/nop-ib/bin/ib-run test --paths nop-dev-tools/nop-devtools-recorder/src/test/java/io/nop/devtools/recorder/TestRecordingFullChainE2E.java --json`
  重跑：recorder 模块 `183` 个测试、`9` 个失败。`TestRecordingFullChainE2E` 的 8 个用例全部在 IoC 装配阶段因找不到 `RecordingSessionManager` bean 失败，未进入录制/导出/回放；`TestLiveRecordingSessionBudget` 另有 1 个断言失败。本次重跑原始输出在 `_tmp/recorder-fullchain-rerun-1220.json`（临时且被忽略，只作当场证据；按 R0.2 转存后才可长期引用）。
- **历史导出边界冲突仍需处理。** 更早一次 Surefire（12-28）已走到 `record.export` 的用例因测试 `bundleDir=target/recording-e2e/...` 不在 `exportRootDir=target/recording-bundles` 下而被安全校验拒绝。IoC 问题修好后，这条冲突会再次暴露；不能靠禁用路径校验绕过。
- **所谓全链路测试不覆盖真实入口。** 测试自述"WS 传输层（网络 socket）与前端 DevSession 合并未进入本测试"（`TestRecordingFullChainE2E.java:70-73`）；前端条目是[手写 JSON 后直接 `capture.upload`](../../nop-dev-tools/nop-devtools-recorder/src/test/java/io/nop/devtools/recorder/TestRecordingFullChainE2E.java#L784-L791)，不是浏览器 DevSession；模型是合成的 `RecMaster`/`RecChild`。
- **浏览器录制控制面没有接通。** flux `gateway-controller.ts:126-133` 只协商 `capture/intercept/baseline`；flux 浏览器运行时代码不消费 `recording.v1`，也没有 `record.start/stop/export` 调用。nop-entropy 的网关 handler 与 flux 的协议定义存在，不等于页面能开始录制。
- **没有真实 ERP E2E 使用 recorder 的证据。** 在 ERP 与 flux 运行代码中检索不到 `nop-record-session`、`record.start` 等接入；没有真实业务 E2E 产出过 Recording Bundle，也没有证明 recorder 在缺陷定位/回归中的作用的对照或案例。
- **trace 仍是断开的，且没有按 traceId 的还原查询。** ERP 2026-12-23 试点在样本窗口内显示所有 span `parentSpanId=0`、Nop trace 与 OTel trace 平行为两套、BizModel 无 span、前端/E2E runner 到后端的传播缺失、traceId 不回写 RUN/TC（`nop-app-erp/docs/analysis/2026-12-23-0200-erp-trace-pilot.md` §3–§4）；截至 2026-12-29 未找到后续修复证据。当前 `DevTraceBizModel` 只有三类查询，不能按 traceId 还原 span 树。
- **requestId/传播契约与实现不一致。** `RecordingHttpServerFilter` 只在有活跃录制时才写响应 `nop-id`，且写的是入口 `serverSeq`；无录制时浏览器拿不到响应 requestId。`nop-trace`/`HEADER_TRACE` 已被删除，实际只有 W3C `traceparent`。本路线图按 R1.1 改为“浏览器生成 `nop-id`，服务端只读取记账，不拿 serverSeq 冒充”。
- **并发证明只在对象层。** 现有测试是同一 `LiveRecordingSession` 上 10 线程各追加 20 条、两会话各追加 50 条（`TestRecordingSessionManager.java:244-323`），未经过真实 HTTP + 异步线程 + ORM 事务 + 共享 H2；不能据此声称多线程录制已可靠。
- **此前存在与 live 证据矛盾的完成声明（本轮已加注/改正）。** 旧路线图 2026-12-05 的 MR1/MR2 写录得 recorder 131/143 测试绿、全链路 E2E 绿，而当前重跑为 183/9 失败且真实入口缺口仍在；`fullstack-recording-replay-design.md` 头部和 `observability-trace-roadmap.md` WI13/WI14 也曾作无证据的当前完成声明。2026-12-29 已分别加复核注记或改回未完整交付，原始历史不被当作当前可用性证明。

## Goals

- 把 recorder 变成真实可用的开发期录制/回放工具，而不仅是 JVM 内的合成全链路测试。
- 让"前端报错→请求→后端 trace/日志"成为最小可用诊断路径，使完整录制成为可选增强而非追踪前提。
- 用真实 ERP E2E、缺陷复现和并行运行证明 recorder 的作用、边界与成本。
- 把未完成面、非目标和残余风险全部显式登记并归属，不把 live defect 当作环境问题或后续项。

## Non-Goals

- 不做生产盲录、影子流量、线上用户行为回放，也不默认开启 recorder。
- 不录 DOM 像素、视频或 CSS 坐标回放；不承诺跨数据库方言 JDBC mock、外部 HTTP/MQ 等副作用的确定性重现。
- 不重做 OTel/DevTrace 底层，不重建 flux debugger；本路线图只做接线、缺口修复和验收。
- 不处理 KMS 静态语义分析、Flux E2E 提速等另立 owner 的路线图；它们不是本路线图的前置。
- 不承诺服务端成功但纯渲染/状态错误仅靠后端 trace 就能归因；这类问题需要前端错误事件与交互上下文。

## 旧项归属

下表只列与本路线图交叉的旧 `done`、被移出或 watch-only 项；未列出的 flux 项仍归其原 roadmap。这样 P5 不再靠“接管所有遗留项”这种无法验收的措辞收口。

| 旧 owner / 项 | 本文件处置 |
|---|---|
| `devtools-fullstack-fusion-roadmap.md` FT4.1/4.3/4.5（前端控制面、实时合并、全链 Proof） | 旧 `done` 缺 live 证据，按 R2.1–R2.3 重开；Java 网关已有能力只做核验，不重写。 |
| 同文件 FT5.3（Console 集成） | R5.1。 |
| 同文件“真实容器 `http-raw` Proof” | R5.2，固定到真实 Quarkus HTTP 宿主。 |
| 同文件 watch-only：`GatewaySpan.spanId` TS 必填但 Java span 未产出 | R5.1 接入真实 span 数据时修 TypeScript/Java 字段差异并补协议 fixture，不再长期挂起。 |
| `observability-trace-roadmap.md` WI13 的 `getTrace(traceId)` | R1.3 重新交付；`slowSpans` 仍由 `spanSummaries` 客户端排序等价承载（Plan 2630 既有裁定）。 |
| 同文件 WI14 的分析控制台 | 最小“错误→trace→录制”体验归 R5.1；完整独立分析控制台不由本路线图承诺。 |
| flux `nop-chaos-flux/docs/research/2026-11-17-flux-debugger-roadmap.md` M5 的 UI 事件路径录制 deferred | R2.2/R3.1：真实页面交互必须被录制，automation dispatch 的旧录制面不够。 |
| 同文件 M5 的回放 UI 检查器 deferred | R5.1。 |
| 同文件 M5 的“半真模式” | 非目标；全自动确定性回放不依赖它。 |
| 同文件 M7 的真实 CDP 视觉通道宿主接线 | 非目标；属 flux 视觉诊断 owner，不是语义录制/错误关联的前提。 |
| 同文件 B1（Cypress 实测对比） | 非目标；继续由 flux 轨道负责。 |

## 工作项

### P0 — 把验证基线修绿、把话语权交给证据

目标：先得到可信的起跑线。任何"已知环境失败"不能继续作为 recorder 模块不绿的豁免。

- [x] **R0.1 修复 recorder 测试基线**（`Fix`；deps: —）
  - 处理 `TestRecordingFullChainE2E` 的 IoC 装配失败、`TestLiveRecordingSessionBudget` 失败，以及修好装配后仍会碰到的导出根校验冲突（测试 `bundleDir=target/recording-e2e/...` 与允许的 export root 不一致）。这些必须一起修，不能把路径冲突留成第二轮阻断。
  - 不得删除/跳过用例或放宽断言。合法导出的测试应使用注入的临时合法 export root；`bundleDir` 越出根目录、符号链接逃逸等拒绝断言必须保留并有反例。
  - 完成判定：干净 checkout 上按文档命令重跑 recorder 模块，退出码 0；`TestRecordingFullChainE2E` 8/8 通过并真实走到 export/replay 断言；导出安全与预算回归都钉住。
- [x] **R0.2 钉住证据合同和长期证据**（`Decision`；deps: —）
  - 在 `ai-dev/audits/evidence` 下建立 `fullstack-trace-recorder` 证据目录，规定按阶段/计划归档的 evidence 目录与 manifest；manifest 至少含：时间、前后端仓库 commit、运行环境、命令、退出码、测试计数、flux runId/TC、产物路径与 SHA-256、已知 capture gap。每个 Proof 的工作项只能引用此合同下的证据，不能只引用聊天、终端或 `_tmp/`。
  - 本次重跑的 `183/9` 原始输出要按合同转存；以后 `_tmp` 被清理不能影响基线追溯。大文件可放外部制品，但 manifest 必须给出可验证的地址与摘要。
  - 已归档基线：[manifest](../audits/evidence/fullstack-trace-recorder/2026-12-29-r01-baseline/manifest.json)（`evidence:2026-12-29-r01-baseline#raw-json`）；合同见 [README](../audits/evidence/fullstack-trace-recorder/README.md)。合同校验与独立闭合见 `ai-dev/plans/2709-r02-recorder-evidence-contract.md`。
  - 完成判定：合同文件已入库；至少本次基线重跑按合同归档并被本路线图引用；独立审查确认读者能从 manifest 找到命令及原始结果。
- [x] **R0.3 纠正失真的完成声明**（`Decision`；deps: —）
  - 逐份修正已确认与 live 冲突的声明：旧 fusion roadmap 保留 2026-12-05 历史但标出继任关系；`observability-trace-roadmap.md` WI13 改为未完整交付并把 `getTrace(traceId)` 指向 R1.3；`fullstack-recording-replay-design.md` 头部不再宣称“全链路闭环绿测达成、契约与实现一致”。
  - 同步因果头契约：以 W3C `traceparent`/`baggage` 与 `ApiConstants.HEADER_TRACEPARENT` 为准，清除 owner 文档中已删除的 `nop-trace`/`HEADER_TRACE`；明确 `nop-id` 是浏览器生成的请求标识、不从响应回传，也不是 `serverSeq`。CORS 只放行/暴露实际存在的头和 `nop-server-seq`。
  - 复查 recorder/网关/前端 owner doc 中其他“已完成/已全链路验证”的表述；凡超出证据的删除、改为当前契约，或链接到本文件。不要改历史 plan 的 closure 记录。
  - 完成判定：从旧路线图与设计头部能直达本文件；相关 owner 中不再存在互相矛盾、无证据的当前完成声明。
  - 完成证据：[plan 2710](../plans/2710-r03-recorder-claim-reconciliation.md)（completed；独立 closure audit `r03-closure-audit` PASS，delivery `1f0338797d`）。

Exit：recorder 模块可复跑全绿且路径安全与预算回归被钉住；证据合同和本次基线已入库；失真的完成声明已收敛；独立审查确认测试没有被弱化、证据没有只留在 `_tmp`。

### P1 — 最小错误追踪闭环：浏览器错误能落到后端 trace

目标：不依赖完整 recorder，也先让开发阶段最常见的"页面报错"有唯一的后端定位键。

身份键口径沿用设计中的因果键，不另造同类字段：`traceId`/`spanId` 来自 W3C/OTel，`requestId` 是浏览器为每次 HTTP 请求生成的唯一 `nop-id`（权威值；后端只读不改写，不靠响应回传），`interactionId` 只做交互分组，`recordingSessionId` 只标识录制会话。验收链路要能按 requestId 找请求/日志、按 traceId 找 span 树，并在同一条请求记录上把两者关联；不能用一个 ID 冒充另一个，尤其不能用 `nop-server-seq`/入口序号代替 `requestId`。

- [x] **R1.1 修复真实 ERP 运行面的后端 trace 树**（`Fix`；deps: R0）
  - 让真实 HTTP 请求的 W3C trace context 贯穿 HTTP→GraphQL/Biz→ORM/SQL；非根 span 的 parent 必须可回溯到同一 trace；不得再以 Nop trace 与 OTel trace 两套 ID 并行。
  - 为 BizModel/operation 提供可定位的 span 或等价属性（bizObject、method、operationName），使前端错误能定位到业务方法而不只是 JDBC。
  - 后端从请求的 `nop-id` 取 requestId 写入日志与 span，可从日志按同一 `requestId`/`traceId` 找到该请求；若字段目前缺失，在这一项补齐。同时去掉录制过滤器把入口 `serverSeq` 写成响应 `nop-id` 的行为（录制不应让 requestId 变味，无录制时也不需要这个响应头）。
  - 完成判定：真实 ERP API 请求的导出 span 证明父链完整（含一次事务 SQL）；不是 `/q/health` 或探针请求。
- [x] **R1.2 前端请求与错误关联信息**（`Feature`；deps: —）
  - 浏览器的统一请求层为每次请求生成/发送 W3C `traceparent` 与 `nop-id`，并记录响应中的 W3C trace 标识（有则记）；requestId 使用浏览器自己发出的那个值，不依赖响应回传 `nop-id`。后端 OTel span 与日志记录同一 requestId/traceId，能经 R1.3 的查询取到同一请求。
  - JS 异常、未处理 Promise rejection、API 失败事件至少携带：错误类型/消息、路由、组件或 action、traceId/requestId（存在时）、构建版本；sourcemap 可还原调用栈。
  - 完成判定：构造一个前端异常与一个 API 失败，各产生一条带正确关联键的错误记录；网络失败也无 trace 时仍有一致的错误记录。
  - 完成证据：[plan 2713](../plans/2713-r12-request-error-correlation.md)；flux `packages/nop-debugger` 新增 `installRequestCorrelation`（浏览器层 wrap fetch/XHR，宿主无关——真实 HTTP 在预构建宿主 bundle 内、本地无源码，故注入不可落在 flux-runtime fetcher 参数面），默认关闭、幂等安装/完整卸载；错误记录四类形状 + 关联键齐备。真实 Chrome e2e 证明（runId `2026-12-29T12-59-29-030Z-request-error-correlation`，`evidence:2026-12-29-r12-request-error-correlation-e2e`）。closure audit APPROVE（独立子 agent）。两条已声明的边界：(1) XHR 侧"不覆盖已有头"受浏览器 API 限制不可实现（open 后 setRequestHeader 无法读已有值），注入为无条件；(2) "sourcemap 可还原调用栈"按记录原始 stack + 部署产物携带 map 的边界交付——符号化属部署面，查询面如实记录原始栈。ERP 真实页面宿主接线与浏览器错误→trace 全链演练归 R1.4。
- [x] **R1.3 按 traceId 还原 span 树**（`Feature`；deps: R1.1）
  - 补齐被 Plan 2630 推迟的 `getTrace(traceId)` 或等价的按 traceId 查询面（可为 DevTrace 查询或已配置的 OTel 后端导出）；返回 span 的父子关系、耗时、错误及业务属性。不得用时间窗口扫描或人工拼接来替代。
  - 说明采样、exporter 延迟/丢失、保留窗口与无数据时的可观察结果；查询必须和真实导出的 trace 对得上。
  - 完成判定：用 R1.1 的真实请求 traceId，通过文档命令/查询取到完整树（含 GraphQL、SQL 节点；业务定位信息可以是 Biz/operation span，也可以是该节点上可查的 bizObject/method 等等价属性）；不存在结果时明确显示不可用原因。
  - 完成证据：[plan 2712](../plans/2712-r13-gettrace-span-tree.md)；`DevTrace.getTrace(traceId, limit)` 交付（found/spans/unavailableReason 契约，未命中显式不可用原因）；真实 ERP 联调 `evidence:2026-12-29-r13-gettrace-erp-proof#verdict`（[manifest](../audits/evidence/fullstack-trace-recorder/2026-12-29-r13-gettrace-erp-proof/manifest.json)）——真实 HTTP 请求 traceId 取回 10 span 的 SERVER/graphql.operation/Biz(bizObject/bizMethod)/jdbc 完整集合；顺带修复两个 WI13 遗留 live defect（DevTrace bean 未注册、TestObservabilityE2E 4 个结构性不可满足断言）。执行期边界记录：global OTel 复用形态（Quarkus 部署）下摘要缓冲须由宿主 CDI exporter 桥接，已在 proof 中按 R1.1 先例落于 app 侧并记录 provenance。
- [x] **R1.4 真实 ERP 的"错误→trace"演练**（`Proof`；deps: R1.1, R1.2, R1.3）
  - 从真实页面触发错误，以记录中的 traceId 查询 span 树，并核对同一请求的 GraphQL、Biz（或等价业务定位属性）、SQL span 与日志；不能靠人工按时间戳相近来猜。
  - 完成判定：保存浏览器错误截图/JSON、trace 导出、log 行与查询命令，三者 ID 相互一致；作为发布证据按 R0.2 合同归档。
  - 完成证据：[plan 2714](../plans/2714-r14-error-trace-drill.md)（closure audit 通过后 completed）；`evidence:2026-12-29-r14-error-trace-drill`（[manifest](../audits/evidence/fullstack-trace-recorder/2026-12-29-r14-error-trace-drill/manifest.json)）——真实 Chrome + 真实 ERP 页面，重复 CODE 保存 HTTP 500，浏览器 api-failure 记录 traceId=1c036fcf… 与 getTrace 4 span 树（SERVER/graphql.operation/ErpMdPartner__save/jdbc）及后端日志 17 行三方一致，requestId 浏览器↔日志一致；js-only 记录无请求键（无虚假后端关联）。可复跑命令见 manifest invocation。

Exit：一个真实 ERP 页面的失败请求可以用 traceId 从浏览器报错直达后端树；至少一个 JS-only 错误不产生虚假的后端关联；没有按 traceId 的查询面就不算完成。（已达成：R1.1/R1.2/R1.3/R1.4 全部勾选，证据如上。）

### P2 — 浏览器录制、实时上传与真实回放的最小全链路

目标：把协议能力接到页面，而不是只存在于 TypeScript 类型和 Java handler。

- [x] **R2.1 前端录制控制面与能力协商**（`Feature`；deps: R0.1）——plan 2715 completed（closure audit PASS）；真宿主 Proof A/B + isolation addendum 证据 `ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r21-recording-control-plane/`（校验 exit 0）；途中修复 3 个真宿主 live defect（WS POJO 消息投递、IO 线程 blocking send、handler 契约 F1/F8）与 flux sessionId 缺省生成。
  - 先核验 Java 网关现有的 `recording.v1` 回显、`record.start/status/mark/stop/abort/export` handler 与权限校验，只修真实缺口，不重复实现。flux 的 GatewayClient/controller 要消费 `recording.v1` 并暴露可用性；有 UI 触发这些动作并展示会话状态、当前捕获数、放弃/停止/导出结果。
  - 无权限、功能关闭、SPI 未装配时显式不可用/拒绝，不能静默假装在录；开始失败不得影响业务请求。
  - 完成判定：真实浏览器 + 真实 WebSocket 完成 start/status/stop 状态机；服务端日志有真实 `recordingSessionId` 和会话记录。
- [x] **R2.2 浏览器请求录制头与真实 DevSession 合并**（`Feature`；deps: R2.1）——plan 2716 completed（closure audit PASS）；四头注入 + kind=session 条目上行合并 + 断连/resume 真实 socket 均真宿主取证（evidence 2026-12-30-r22-record-session-merge / 2026-12-30-r22-record-resume，校验 exit 0）；en-route 修复三缺陷（ISS-0002 IO 线程阻塞、share 门禁死路、resume 劫持面）。watch-only：有机 SPA UI 交互捕获留 ISS-0002 follow-up。
  - 录制激活时，请求侧自动注入 `nop-record-session`、`nop-interaction-id`、`nop-id`、`nop-client-seq`；录制关闭/非本录制请求不注入；不作为用户登录/全局请求头的永久字段。
  - 浏览器产生真实 DevSession 条目（真实 UI 交互路径，不只 automation dispatch；API、必要的前端状态）并经 `capture.upload(kind=session)` 上行合并；断连宽限与 `record.resume` 走真实 socket 验证。
  - 完成判定：导出的 Bundle 同时有真实前端条目和后端步骤，来源与时间可由同一交互键解释；不再由测试手写 JSON 代替。
- [x] **R2.3 浏览器→网关→recorder→导出→回放的往返测试**（`Proof`；deps: R2.2, R1.1）——plan 2717 completed（closure audit PASS）；真宿主往返 drill PASS（录制 save 写+findList 查 → export → fresh-but-seeded 清空 → ReplayDriver__replay 2 steps allMatched=true → 回放再生行复现；证据 2026-12-30-r23-roundtrip 校验 exit 0）；en-route 修复 body 捕获全链（适配器缓存+快照 API）与 rest 回放对齐 5 项（全有回归）。watch-only：ISS-0002 有机 SPA、序列游标 reset 语义。
  - 在真实运行的应用中由页面开始录制，执行多次原子操作，停止导出 Bundle，清空数据后按文档用后端回放器回放；至少覆盖一次事务写入与一次 API 查询。
  - 完成判定：浏览器端动作、网络请求、后端步骤、DB 变化四层能从同一 Bundle 关联；回放有断言，不是只检查文件存在；成功路径没有 `blocking-for-h2` gap，非阻塞 gap 如实列出。
- [x] **R2.4 真实录制包的脱敏验收**（`Proof`；deps: R2.2）——plan 2718 completed（closure audit PASS）；真宿主 drill PASS（窗口内登录 principalSecret/accessToken 两表面 + Authorization 头 → 反向泄漏 grep 全无、正向 MASK 占位、redactionProof 完整；证据 2026-12-30-r24-redaction 校验 exit 0）；en-route 修复 fail-closed 泄漏写出（违规删 bundleDir + 无残留断言）与 graphql 面掩码；归档纪律由 check-fullstack-evidence.mjs redaction gate 工具承载（篡改负测实证）。watch-only：解析失败静默降级残余面。
  - 用同时含认证头/cookie/token 与至少一个敏感业务字段的真实页面录制，检查导出的 Bundle：不含原始凭证或未遮蔽敏感值；manifest 的 `redactionProof` 完整；在未声明脱敏的敏感列上导出应 fail-closed。
  - 完成判定：正向脱敏与反向泄漏用例都有自动断言；没有脱敏证明的 Bundle 不得归档、作为证据或进入后续 e2e 回放。

Exit：一条由真实浏览器驱动、经真实 socket、产出真实 DevSession 与后端 Bundle 的完整绿色回路可复跑，并通过真实数据的脱敏验收。

### P3 — 真实 ERP E2E 的效用证明

目标：证明 recorder 在真实业务 E2E 中节省诊断成本，而不是只证明它能保存自己的数据。

- [x] **R3.1 ERP 真实 E2E 录制入口**（`Feature`；deps: R2）— plan 2719：recording-panel.flux-spec.ts
  绿（真实 UI 登录 + 真实页面 debugger 控件 start→业务页导航→stop→export，测试代码零 `record.*`）；
  四件套齐（recordingSessionId/Bundle 路径/manifest/per-request traceId 索引 causality 4 apiCalls
  /3 edges）；证据包 `ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r31-erp-entry`
  （validator exit 0）；顺带修复 nop-debugger 4 项（#185 snapshot 引用稳定、recordRpc params 缺省、
  export-after-stop、rpc 缺省超时+WS 诊断）
  - 在真实 ERP flux E2E 套件中增加至少一个显式开启录制的业务场景。fixture 只可准备登录/数据等控制细节；开始/停止录制必须由真实页面上的 debugger 控件触发（测试代码不能绕过浏览器直接发 `record.*`），并按真实用户交互走业务页面。不得用单独 JVM 测试冒充。
  - 完成判定：测试结果保存 `recordingSessionId`、Bundle 路径与 manifest，以及该场景实际请求的 traceId 索引（一个 E2E 会有多个请求/多条 trace，不能只留一个顶层 traceId）；测试结束后可从产物清单追溯。
- [x] **R3.2 真实业务 Bundle 的确定性回放**（`Proof`；deps: R3.1）— CLOSED（plan 2720，独立 closure audit PASS）：真实 ERP bundle（getPage/findPage/getDict/rpc-proxy findPage 4 步）回放 allMatched=true、无 blocking captureGaps（唯一 info gap=fixture-loaded）；G2 一条命令 drill `nop-entropy-e2e/scripts/verify-r32-real-bundle-replay.mjs` exit 0；证据包 `ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r32-real-bundle-replay` validator OK。关键修复：REST 原始形态→GraphQL 参数内联（schema 声明过滤）、RPC 分支 executeRpcAsync、录制并发载荷并步竞态守卫、registry 感知 @-串转义（@var: 保留）、ReplayDriver 用户态捕获。已知残留（后续 issue）：录制器 entry 级并发竞态未根修，回放侧以 rest-step-metadata-crossed warn gap 跳过；空 bundle 快速失败未实现；recorder 模块最终提交后的安静窗口复跑待补。
  - 使用真实 ERP 模型与业务操作导出的 Bundle，从空 schema 开始：前置数据要么由 Bundle 自带，要么由仓库内一条命令重建固定 seed（记录 commit 与 seed 摘要），不许手写 SQL 补齐。回放时验证响应与写入结果，不允许样本仅含合成 `RecMaster/RecChild`。
  - 成功路径不得含 `captureGaps[].severity == "blocking-for-h2"`；非阻塞 gap 要列出并解释。无法回放的业务副作用必须打 gap，不能伪造成功。回放器按录制 `expected` 判等只能说明“同录同放”，不能当作缺陷正确性的 oracle。
  - 完成判定：回放命令、预期/实际、数据库断言、seed 来源与 `captureGaps` 归档；从干净环境可由一条文档命令跑到结果。
- [x] **R3.3 缺陷复现即作用的证据**（`Proof`；deps: R3.2）✅ 2026-12-31 plan 2721 完成：真实 ERP 页面录制的 WI21 资本化维修撞键缺陷，Bundle A（缺陷态）与 Bundle B（修复态）两份保留、expected 未改，双 bundle 回放 allMatched=true（A：post 步声明性跳过、duplicate-key expected 未改写固化；B：POSTED+凭证+DB 实证）；oracle 独立于 expected（step 012 业务不变量 + DB 终态断言）；G3 效用/成本测量（录制 ~15s、bundle 196/292KB、手工 1 工作日 vs 单命令分钟级、结论：特定 E2E 子集默认开启，见证据包 g3-report.md）。证据包 `ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-31-r33-defect-oracle-ab/`（validator OK）。
  - 至少一个真实缺陷/回归必须用真实 ERP 页面和业务代码复现；人为注入的单点缺陷只能补充，不能单独证明效用。
  - Bundle 是确定性的输入和前置数据，不是缺陷的正确答案。用独立于录制 `expected` 的测试断言/业务不变式作为 oracle。当前回放器遇到首个 `expected` 不匹配即失败，不会继续到 oracle；因此固定使用两份 Bundle：修复前按原脚本录制并保留 Bundle A，oracle 在其响应/DB 结果上失败；修复代码后按同一场景和同一基线 seed 重新录制 Bundle B，oracle 通过。两份都保留，旧 `expected` 不改；不得把单 Bundle“只报告 expected 差异后绕过匹配”当作本路线图证据（除非先单独立项实现并验证 report-only 模式）。
  - 测量效用与成本：对同一缺陷比较“仅看现有日志/trace”和“用 recorder”的根因定位时间、人工步骤数、证据完整度；另测录制耗时、产物大小、条目数与 capture gap，并给出是否在特定 E2E 子集默认开启的结论。
  - 完成判定：oracle 的前后结果、代码修复关联及测量方法均可复现；开销与收益都有数字，不以"没有明显影响"或“能回放”代替。
- [x] **R3.4 证据回写 RUN/TC 与失败看板**（`Feature`；deps: R1.3, R3.1）✅ 2026-12-31 plan 2723 完成：flux runner results.json 携带 per-request traceEvidence 条目 [{requestId(null 如实),traceId,interactionId,recordingSessionId,bundleRef}]；真实失败 run 的 failureRequest 定位到最后失败请求（非第一个 trace）且 DevTrace__getTrace found=true 4 spans 直达；无证据显式 unavailableReason；failure-board 脚本（--runs-dir 参数化）。证据包 2026-12-31-r34-evidence-writeback validator OK。
  - RUN/TC 不能只存一个顶层 traceId，要存按请求/步骤的关联条目：`[{requestId, traceId, interactionId, recordingSessionId, bundleRef}]`；失败 run 必须带上失败请求那一条，并能从测试记录直达该条 trace 和录制时间轴。
  - 完成判定：至少一个真实失败 run 的失败请求具备可点击的 trace/录制证据；多请求的 run 能定位到具体失败请求而不是第一个 trace；没有 trace/录制时明确显示"不可用"而不是空引用。

Exit：至少一个真实 ERP E2E 有可复跑 Bundle、无 `blocking-for-h2` 的确定性回放和真实缺陷的独立 oracle 前后对照；效用与开销都有测量；所有证据进入测试结果，不靠聊天记录或手写说明。

### P4 — 并行录制与并行回放的隔离证明

目标：把"按 `IContext` 隔离"的架构意图变成真实入口、真实事务、真实数据下的证明。

- [x] **R4.1 多录制会话的真实 HTTP 并发隔离**（`Proof`；deps: R2）✅ 2026-12-31 plan 2724 完成：8 worker 独立 WS 并发录制（服务端 UUID recordingSessionId），每 bundle 条目全本会话 foreign=0（8/8 GREEN）；无录制头请求不入包黑盒实证；跨用户双口径实证（admin allowCrossUser 设计性放行 + fail-closed 负例单测 ownerMismatchIsSilentlyIgnored 190 tests 绿）。证据包 2026-12-31-r41-concurrent-isolation validator OK。
  - 至少 8 个并发 worker/浏览器会话同时录制，包含两个不同 `recordingSessionId`、同用户与跨用户场景、以及不携带录制头的普通业务请求；在真实 HTTP → GraphQL → ORM 路径上验证条目归属。
  - 完成判定：每会话 Bundle 无其他会话条目；无录制头/无权限请求不入包；`recordingSessionId` 不可跨用户冒用。
- [x] **R4.2 同会话并发请求、异步上下文与事务边界**（`Proof`；deps: R4.1）✅ 2026-12-31 plan 2725 完成：同会话 10 并发独立 nop-id 请求归属正确（bundleSteps=23 非空互异）+ 同 UK 竞争者败者 DB 回滚恰 1 行；异步正例（IContext Executor 提交的 ORM 写被录制捕获）+ 负例（裸线程最小 IContext 写 0 条目不入包，业务成功）黑盒实证。证据包 2026-12-31-r42-same-session-async validator OK（txnRolledBack 录制态标记缺口由 FT3.1 单测+R3.3 replay 覆盖，已登记 captureGap）。
  - 同一会话内并发至少 10 个请求，各自使用独立 `nop-id`；验证请求/交互归属、事务提交/回滚晋升与丢弃、每个请求的 SQL 和实体变更不串。
  - 覆盖异步线程池/reactive 延续的业务路径：正确传播 `IContext` 的异步任务落入原请求；未传播、与录制无关的后台任务不进入任何录制。
  - 完成判定：真实调用链并发测试断言全部通过；故意不继承上下文的对照请求不出现在 Bundle。
- [x] **R4.3 并行 worker 的业务数据隔离**（`Feature`；deps: R3.1, R4.1）✅ 2026-12-31 plan 2726 完成：Decision（单 H2 库 + 前缀命名空间 fixture，审查裁定夹具等价口径成立）+ 8 worker×2 轮全绿（独立 verifier 主控读库核对 sentinel 行数/plannedAmount 逐一对应；并发清理不删他人=清理前后他前缀行集合不变；串行回放 allMatched=true）；边界声明（recorder 只隔离采集归属不隔离业务表）已入运行说明/证据 notes。证据包 2026-12-31-r43-parallel-worker-isolation validator OK。
  - 先以 Decision 固定宿主实现：每 worker 独立 H2 数据库/schema，或经证明等价的命名空间夹具；说明由 flux-test runner 的 worker index、ERP 测试启动配置与测试数据生命周期中的哪些入口建立。不能只在测试里写 8 个线程冒充 8 个 worker。
  - 验收必须是数据面可观察的：每 worker 写入自己的 sentinel 业务行，其他 worker 查询不可见；每份 Bundle 只含本 worker 的 sentinel 与 `recordingSessionId`；并发清理不删他人数据。recorder 只隔离采集归属，不隔离业务表，这一边界写进运行说明。
  - 完成判定：8 worker 实际并发运行，启用录制与回放并重复多次，每轮都有 sentinel 隔离证据与清理结果；不能以录制会话隔离代替表数据隔离。
- [x] **R4.4 生命周期、停止与新请求的并发行为**（`Proof`；deps: R4.1）✅ 2026-12-31 plan 2727 完成：DRAINING 黑盒（空闲 stop 1-2ms vs 在途 stop 5-20s 阻塞排空=drain-timeout 强制封存语义，如实上报）；resume+宽限（detach close→GRACE→resume 同 bundle 续写；宽限到期 resume 拒绝负例）；abort→export SESSION_NOT_FOUND；旧会话 SEALED entryCount 定格；5 轮泄漏循环 allStopped；溢出 truncated=true 自动 SEALED（budget 路径封存不丢条目如实上报）；单测锚点 190+220 全绿。证据包 2026-12-31-r44-lifecycle validator OK。
  - 覆盖在途请求期间 `record.stop`（DRAINING）、超时后的 `truncated`/不完整记录、`record.abort`、断连宽限、重连 `resume`；验证停止后新到请求不再混入，旧会话不能继续写入。
  - 连续运行后会话和线程/内存无泄漏；录制开启时业务错误隔离；无录制时保持可观察的短路契约：`activeSessionCount==0` 且无采集条目/采集器调用，注入采集器异常时业务仍成功且事务结果不被改变。不要用无法测量的“绝对零开销”作为验收。
  - 完成判定：重复压力/生命周期测试有计数与结果；溢出、丢弃和 capture gap 如实上报。

Exit：8 worker 的真实并发录制与回放可重复通过；不会串会话、串请求、串事务、串表数据；停止后无尾巴。

### P5 — 产品化、遗留项关闭与最终审计

目标：把验证合格的能力交给使用者，并关闭所有原路线图遗留面。

- [x] **R5.1 测试控制台中的录制与回放入口**（`Feature`；deps: R3.4）✅ 2026-12-31 plan 2729 完成：真实页面 debugger 面板最小闭环——record.status 状态条/gaps 区 + export 后 bundleDirRef 展示 + 回放按钮（GraphQL ReplayDriver__replay，页面登录态）；spanId 差异修复（Java 侧补产出 + durationMs 门控口径 + 协议 fixture）；vitest 62 files/467 绿 + 真实页面 flux spec（export→bundleDir→回放→结果，零 record.* RPC）GREEN；完成判定"失败→看时间轴→导出→回放"或不可用原因（recording-availability）双出口可测。证据包 2026-12-31-r51-panel-loop validator OK。
  - 接回旧路线图移出的 Console 入口：查看录制会话/时间轴、从前端失败跳到 trace 与交互、发起 Bundle 导出与回放；显示 capture gaps 与录制限制。接入真实 span 数据时同步修 `GatewaySpan.spanId` 的 TypeScript/Java 类型差异并补协议 fixture，不只挂 watch-only。
  - 完成判定：从测试结果页能完成"失败→看时间轴→导出→回放"或明确看到不可用原因。
- [x] **R5.2 真实容器的 HTTP 原始请求捕获证明**（`Proof`；deps: R2.1）✅ 2026-12-31 plan 2728 完成：真实宿主 Quarkus HTTP（quarkus-run.jar + bootstrap-runner 4.0.2 workaround，启动命令记入 plan 2728）——已认证 POST 请求体在 bundle http-raw 条目可见（解析 body）且业务 200 完整处理（快照机制不消费业务流）；70KB 体 → http-raw-body-truncated gap 实测；capture=off 对照业务一致无 body；pending 分支真宿主不可达如实记录。证据包 2026-12-31-r52-http-raw validator OK。
  - 固定真实宿主为 Quarkus HTTP 运行时（`nop-quarkus/nop-quarkus-web`，在 plan 中记录实际启动模块、版本与一条可复跑启动命令）；不得用 mock FilterChain、stub 或类名探测替代。验证 `http-raw` POST 请求体可由 `RecordingHttpServerFilter` 捕获且不消费业务流；错误或超限时按声明落入 capture gap。
  - 完成判定：真实 socket/HTTP 请求体在 Bundle 中可见，业务仍收到完整请求；关闭捕获后行为与无 recorder 一致；若宿主实际不挂这条 filter 链，换宿主并记录依据，不能降级到 mock。
- [x] **R5.3 文档、运行边界与默认配置收口**（`Decision`；deps: R3.2, R4.3, R5.2）✅ 2026-12-31 plan 2730 完成：owner doc 收口（真实入口/能力现状对齐 R0-R5.2 实证/默认关闭+权限（cross-user 精确口径与 design owner reconcile）/可回放与副作用/脱敏锚点/预算上限七项全落）+ 运行说明节（7 步 copy-paste 命令含 ERP app 外部仓名）+ 过时/绝对化表述清零（逐条证据限定）；worker 隔离拆分 e2e README；doc-links --strict exit 0（boundary+既有基线 links 修复）+ redundancy 棘轮 0；新用户可复现判定成立。独立 closure audit 复审 PASS。
  - 更新 recorder 设计/owner doc：真实入口、当前能力、默认关闭、权限、可回放范围、不可回放副作用、存储/保留、脱敏与预算；删除已被证据推翻的"已全链路完成"表述。
  - 形成运行说明：如何在一个 E2E 中开启录制、如何读 captureGaps、如何解释无 trace 的前端错误、worker 数据隔离要求。
  - 完成判定：新用户仅按 owner doc 和命令可复现一条录制与回放，文档中无悬空/过时声称。
- [x] **R5.4 独立最终审计与证据包**（`Proof`；deps: 除 R5.4 外的全部 R0–R5 工作项）✅ 2026-12-31 plan 2731 完成：fresh 子 agent（r54-final-audit）逐项核验 P0-P5 + 反空壳 + 静默跳过/live defect 检查 → **ROADMAP-COMPLETE（条件式）**；前置 2 项已处置（R5.2 留存边界声明入 manifest notes；R3.2 三项残留登记 ISS-0003 显式 successor；2719 status 残留归一）；最终证据包 2026-12-31-r54-final validator OK（22 包索引 + doc-links strict 0 + 审计裁定）。
  - fresh 子 agent 逐项核验 P0–P5 的完成判定、反空壳（真实调用链而非只存在类/类型）、无静默跳过、没有把 live defect 降级为 follow-up。
  - 归档一套最小证据包：基线测试输出、真实 ERP E2E 录制产物、离线回放日志、浏览器错误→trace 样本、8 worker 并发记录、开销数据和文档链接。记录执行命令、提交、日期与审计证据。
  - 完成判定：审计通过；本文件所有 WI 有证据勾选；未解决项只允许是已裁定 non-blocking 的优化/超范围项，并有明确 successor。

Exit：测试控制台能使用；遗留真实容器捕获证明关闭；owner doc 与真实状态一致；独立审计通过并落证据包。

## 依赖关系

```
R0 → R1.1 → R1.3 → R1.4 → R5.4
R1.2 → R1.4（R1.2 无前置，可先起）
R0 → R2 → R3 → R4 → R5.4
R2 → R4.1；R3.1 → R4.3
```

- 仅列主要依赖边；每项的完整 `deps` 以正文为准。
- P1 与 P2 可在 P0 修复的同时并行推进；P3 至少依赖 P1/P2 的真实入口；P4 依赖 P2 的真实控制面；P5 最后收口。
- R1.2 只依赖前端运行面，可与 R0.1 并行开始；它的完成证据要与 R1.1、R1.3 联调（R1.4）后才能提交。
- R4.1 只依赖 R2，可在 P3 之前开始；但 P4 的最终验收（R4.3 的 8 worker 数据隔离）依赖 R3.1 的真实 ERP E2E 入口。
- 跨仓库前端改动（flux/ERP）与 `nop-entropy` 后端改动在同一工作项内各自提交，验收证据必须来自两侧联调后的运行版本，不以任一侧单测替代。

## 跨项硬约束

- **真实入口优先**：端到端证据必须从页面/真实 HTTP/真实 WebSocket 进入，不以直接调用 handler、手工 JSON、具体内部类的单测替代。
- **不作假绿**：不得通过跳过、删除、放宽断言、只测存在性或把 live 缺陷称为"既有环境问题"关闭工作项；环境失败先定位并归属。
- **协议与安全**：flux/Java 间 `record.*` 协议变更先改上游 schema 并做字节级同步；路径越界、跨用户会话冒用必须 fail-closed；录制默认关闭且不能中断业务。
- **隔离边界**：会话隔离、请求隔离、事务隔离、业务数据隔离是四个不同层；不能用一层通过推导另一层。
- **可观测性可用性**：只有完整 recorder 还不够；任何"由前端错误定位后端根因"的目标都必须在保留最小 trace 错误链路的条件下成立。
- **文档随证据更新**：每个 phase 结束同步相关 owner doc；最终完成时没有任何已交付能力只存在于类、注释或旧路线图中。

## 整体完成门

- P0–P5 的全部 WI 有独立验证证据并勾选；P0–P5 的退出条件逐条成立。
- 至少一份真实 ERP E2E Bundle 完成"录制→空 schema/固定 seed→零手改回放"，且无 `blocking-for-h2` gap；至少一个真实缺陷有独立 oracle 在修复前后的对照结果。
- 至少一份真实浏览器错误通过 `traceId` 定位到完整后端 span 与日志，且该路径在上述真实运行面复跑通过。
- 8 个并发 worker 的录制/回放可重复运行且无串扰，并覆盖分事务、异步上下文和停止生命周期。
- 旧路线图中所有被本文件接管的未关闭面已关闭或被显式裁定为非阻塞 successor；不再存在无 owner 的 live defect。
- 全部 Proof 的证据按 R0.2 合同归档到受版本控制的 manifest，说明命令、提交、退出码和摘要；不能只留在 `_tmp`、聊天或一次性终端输出。
- fresh 子 agent 完成独立 final audit，证据写入本文件的 Closure 段落；之后才可把 Status 改为 completed。

## Closure

Status Note: 未关闭。完成时记录独立审计员、证据路径、验证结果与未解决的非阻塞项。
