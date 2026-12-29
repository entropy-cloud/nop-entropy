# 2711 R1.1 真实 HTTP → Biz → SQL 的单 trace 与 requestId 贯穿

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R1.1
> Related: `ai-dev/design/nop-api-core/trace-observability-design.md`、`docs-for-ai/03-modules/nop-devtools-recorder.md`、`docs-for-ai/02-core-guides/observability-defaults.md`、`ai-dev/audits/evidence/fullstack-trace-recorder/README.md`

## Purpose

把真实 HTTP 请求的 W3C trace context 收敛成**一棵 OTel span 树**：宿主 HTTP SERVER（存在时）就是入口，Nop 的 GraphQL / REST / RPC、BizModel action 与事务 SQL 都是它的后代；不能用平行的 Nop trace 或重造父 span。服务端只从请求头 `nop-id` 读取 requestId，并把同一个值写入该请求的日志与 span，使日志、span 和后续查询可用同一 requestId / traceId 互相定位。同时兑现 R0.3 明确留给 R1.1 的三项 recorder 契约偏差，不把纠正只写在文档里。

最终必须有一条**真实 ERP HTTP API 请求**的导出 span 证据，展示完整父子链并包含一次真实事务 SQL；`/q/health`、探针、直调 GraphQL engine 或录制 handler 直驱都不算 Proof。证据按 R0.2 合同归档。

## Current Baseline

- 路线图 R1.1 同时承载 R0.3 已确认的三项 live 偏差：录制响应仍把入口 `serverSeq` 写成 `nop-id`；无 `nop-id` 时 recorder boundary span 仍以入口 `serverSeq` 兜底 requestId；CORS expose 列表仍含 `nop-id`。现有测试并不完整钉住现状：`TestRecordingHttpServerFilter.java:123` 只写注释未断言响应头，CORS 没有专测，`TestRecordingServiceBoundaryCollector.java:90` 反而断言旧兜底；必须把旧断言改成新契约并补红测试，不能删覆盖掩盖。
- requestId 兜底不只在 boundary span：`RecordingOperationInvoker.java:61` 缺头时用 operation `spanId`；`RecordingGraphQLLogger.java:61`、`:119` 缺头时用 `serverSeq` 作为拦截帧和 `recordSpan`/`recordInterceptApplied` 的 requestId。只改 `RecordingServiceBoundaryCollector` 仍会在录制条目/拦截帧里留下伪造 requestId，必须逐点排尽。
- `ContextHttpServerFilter` 先 init Nop context，再 `extractFromHeaders`；它在异步 future 完成时 close，但 `next.get()` 返回后没有 detach 当前线程的 trace scope。同步立即完成的既有测试覆盖不到这条路径。
- `OtelTraceFacade.extractFromHeaders` 从 `Context.root()` 提取并总是新起 `trace-context` span；Quarkus/宿主已经建立当前 SERVER span 时，这会形成与 SERVER 平行的新根或另一 trace，而不是复用该请求已有的当前 span。`OtelTraceFacade.attachTraceId` 只造一个远端随机 spanId；`BaseContext` 的跨线程交接只携带 traceId，不携带完整 OTel Context（真实父 span、flags、baggage/state），因此 async 后父子链会退化。
- `TraceRpcServiceOnGraphQLInterceptor` 在调用 `inv.proceedAsync()` **之前** detach，下游 Biz/SQL span 看不到入站边界 span 为当前父；`TraceBizActionDecorator` 与 `GraphQLWebService.runGraphQL` 的调用顺序在同步段正确，但这不能弥补 core 跨线程丢失的父上下文。
- `GraphQLWebService.runGraphQL` 已有 `graphql.operation` span（含 `operationName`），但 REST 形式的真实 ERP API 走 `runRest`，该路径没有同等的 operation span；Biz action span 只有合并的 `bizMethod=BizObj__action`，没有独立的 `bizObject` / `method` 字段。仅凭现有 JDBC span 不能定位到哪个业务方法。
- `ApiConstants` 已有 `HEADER_ID="nop-id"` 与 MDC `traceId` / `spanId`，没有 requestId 的 IContext 字段或 MDC key。HTTP filter 不读 `nop-id`；SQL/GraphQL 日志只写 traceId/spanId，span 也不带 requestId。默认 log4j2/logback pattern 不含 requestId。缺头时不得由服务端补造 id 或拿入口序号兜底。
- 2026-12-23 的 ERP 试点记录：抽样 span 的 parentSpanId 全为 0，HTTP SERVER 与 Nop `trace-context`/JDBC span 的 traceId 不同，且当时无真实 `/r/*` 或 `/gql` 业务请求样本。它是历史症状基线，不是 R1.1 的修复后 Proof。现 ERP 诊断 exporter（`app-erp-all/src/main/java/app/erp/all/LoggingSpanExporter.java:20-25`）只打印 ids/name/kind/duration，**不导出任何属性**，无法直接证明 requestId、operationName、bizObject、method；证明必须用保留并输出真实属性的 exporter，不能由人工汇总替代原始 span 数据。
- 本次基线已跑（`_tmp/r11-baseline-tests.json`、`.nop-ib/jobs/job-my8b0mnw-71.log`，job exit 0，均为**临时工作线索**，不是登记证据）：`TestOtelTracePropagation` 9/9、`TestTraceBizActionDecorator` 8/8、`TestTraceRpcServiceOnGraphQLInterceptor` 6/6、`TestW3CTracePropagationFilter` 4/4、`TestJdbcSqlSpan` 5/5，全部都绿——说明现有断言不覆盖真实跨层父子链。第二次运行 `TestBizTouchSpanRuntime` 4/4；`TestGraphQLWebServiceTraceScope` 有一个顺序相关的既有失败：前一测试留下 static `syncException` 未清，使后续 red test 误报 "sync-exception path taken"；与 R1.1 行为无关，但修改该测试文件时顺手隔离，不能把旧失败当成通过。`TestContextBinderTracePropagation` 尚未用正确 class selector 重跑。
- R0.2 manifest 只允许 `repositories.backend` 与 `repositories.frontend`，且 `additionalProperties:false`；`notes` 不能代替结构化字段。R1.1 的真实 Proof 同时依赖 nop-entropy 与独立 ERP 仓（当前 HEAD、dirty 集和历史与平台不同），现有合同无法如实表达两个仓的来源；必须给证据合同增加结构化的 app/附加仓字段并回归校验器，否则 CG3 与 EC5 不能同时成立。
- recorder owner doc 仍有一段已确认的实现偏差待本项修复；`observability-defaults.md` 仍有“当前没有 OTel 依赖”的过期描述，与已有 `nop-observability` 和 `quarkus-opentelemetry` 实际能力冲突，本项必须一并校准。

## Goals

- 入站 HTTP 已有有效宿主 span 时复用它作为当前父，不再产生第二个入口 span / traceId；没有宿主 span 时才由 Nop 按 W3C `traceparent` 建立唯一入口 span。Nop 的 GraphQL/operation、RPC、Biz action 和 SQL span 共享该 traceId 并沿真实父子链嵌套。
- 跨线程/异步 continuation 恢复完整 OTel Context（至少真实父 spanId、traceId、采样 flags 与相关 baggage/state；无需凭空复制未捕获的日志 MDC），不能退化成随机 spanId 父。`runRest`、`runGraphQL`、RPC interceptor、Biz decorator 与 JDBC 都不得因 detach 顺序导致根 span。
- HTTP 线程离开同步段后恢复进入前的 trace state；跨线程完成不污染请求线程，无 scope 泄漏。RPC 边界在调用下游前保持 span 为当前，下游完成后才在正确位置关闭。
- requestId 唯一权威是请求头 `nop-id`。存在时保存在请求上下文中、跨异步传递，并成为该请求 span 属性（含借用的宿主 SERVER span）和可检索日志字段；缺头时保持缺失，不回写响应、不生成、不用 spanId/serverSeq/入口序号兜底。异步 context 交接必须同时保存/恢复/清理 traceId、spanId、requestId 的日志 MDC，使 worker 线程的默认 pattern 也能用同一 requestId/traceId 检索。
- 真实 ERP API 的导出 span 树含 SERVER（或等价真实 HTTP 入口）→ GraphQL/operation → BizModel action → 事务 SQL 的完整链；同一请求日志可按相同 requestId 与 traceId 找到。用途是证明真实业务请求，不使用探针。
- 纠正三项 recorder 偏差：响应不写 `nop-id=entrySeq`；boundary span 不再回退 requestId 到 entry serverSeq；CORS expose 仅 `traceparent,nop-server-seq`。既有非相关行为与测试覆盖不降级。
- owner docs、设计决策、daily log、路线图和证据一致；先有独立对抗式计划审查再实施，最后有独立 closure audit。

## Non-Goals

- 不实现 R1.2 浏览器 requestId 生成/注入、不实现 R1.3 trace 查询体验、不实现 R1.4 前端调试闭环或 P2+ 任何工作项；本项只消费请求已经带来的 `nop-id` 并证明真实后端链路。
- 不为 recorder 新增录制能力、不改 Noop 语义以外的无关埋点、不做全仓所有异步原语的 OTel 化（只覆盖本请求链实际经过的 Nop context / GraphQL / RPC / Biz / DAO 边界，并为通用 context 交接提供可复用能力）。
- 不把普通日志替换成新的日志系统，不要求每条第三方库日志都带 requestId；结构化关键日志、默认 pattern 的 MDC 字段与 span 属性可检索即可。
- 不更改 ERP 业务行为/权限/数据；真实 ERP 只用于运行与取证明。若必须添加纯测试/诊断手段，限于最小 span/log 观察面，并如实记录其 commit、dirty 状态和与 nop-entropy 版本关系。
- 不重置、stash、revert 或顺手提交共享工作树及 ERP 仓里别人的 dirty 改动；不改历史 plan/evidence，不回退 R0.3。
- 不通过关闭采样、放宽断言或跳过测试来制造绿色。

## Scope

### In Scope

- `nop-kernel/nop-api-core`：requestId 在公共请求上下文/常量的最小契约，完整 trace context 快照/恢复 API 的兼容扩展，BaseContext 的两条跨线程交接路径及其测试。
- `nop-observability`、`nop-network/nop-http/nop-http-api`、GraphQL WebService、RPC/ Biz 装饰路径：提取与复用、detach/close 生命周期、operation/requestId/biz 属性、REST operation span、JDBC/GraphQL/HTTP 关键日志字段及聚焦回归测试。
- `nop-dev-tools` recorder/gateway：三项偏差修复与相应测试；CORS 契约测试。
- `ai-dev/audits/evidence/fullstack-trace-recorder/` 合同、schema、校验器及其 self-test：增加可选的结构化附加仓库来源（如 `repositories.app`，与 backend 相同的 commit/dirty/dirtyPaths/diff 证据语义），使 nop-entropy + ERP 的双仓 Proof 可校验；不改既有 backend/frontend 必填语义。
- 真实 ERP HTTP 请求的一次完整证据采集及 R0.2 合同要求的 manifest/raw 归档。
- owner docs/source anchors、trace design、daily log、roadmap R1.1 与计划自身状态。

### Out Of Scope

- 上面列出的后续 roadmap 项与其他 trace 盲区（xlang/batch/workflow 等）；不新建通用 exporter/collector 平台。
- 与 R1.1 无直接关系的 recorder 功能、历史文档和证据包重写。
- 全仓格式化、依赖升级或构建体系改造。

## Execution Plan

### Phase 1 - 钉住可复现的红契约与边界

Status: completed
Targets: 相关模块的既有测试及新增回归测试（HTTP filter / OTel facade+context 交接 / GraphQL runRest+runGraphQL / RPC interceptor / Biz decorator / JDBC / recorder boundary+CORS / 默认日志 pattern）

- Item Types: `Decision`、`Fix`、`Proof`

- [x] 先记录失败证据：为现有真实缺陷加入最小断言并运行（或保留在最终证据包中），至少覆盖：已有当前 SERVER span 时 HTTP 提取不新起平级 trace；异步线程恢复真实父 span 而非随机 spanId；RPC 下游 span 的 parent 是边界 span；`runRest` 有 operation span；Biz span 有独立 `bizObject`/`method`；requestId 从 `nop-id` 进入 context/MDC/span/log 且缺头不复用 serverSeq/spanId，worker 线程默认日志 pattern 也有同一 requestId/traceId；HTTP future 在别线程完成后请求线程无 scope 残留；三项 recorder 偏差的新契约。修复前红、修复后绿，不用改弱旧断言。
- [x] 明确“有效当前 span”的判定：仅当当前 OTel span context 为 valid 时复用；否则按 W3C 提取（无合法入站头则新 root）。缺头和非法 traceparent 都只能产生一个 trace；与宿主已有 span 冲突时以宿主当前 span 为入口，不制造第二 trace。
- [x] 明确采集/恢复语义：捕获的句柄只 transfer 上下文；`close`/`detach` 不得 end 被捕获的父 span。owned scope 与 borrowed/resumed scope 的生命周期必须可区分并测试，支持在多线程完成回调中保持父链且不泄漏。
- [x] 修复/隔离 `TestGraphQLWebServiceTraceScope` 的共享 static 失败状态，使类的测试顺序不影响结果；保留其正常路径、异常路径、业务错误路径与恢复调用线程状态的断言。

### Phase 2 - 修单 trace 传播、业务定位和 requestId 贯穿

Status: completed
Targets: `nop-kernel/nop-api-core`、`nop-observability`、`nop-network/nop-http/nop-http-api`、`nop-service-framework/nop-graphql/nop-graphql-core`、`nop-observability` 的 JDBC 埋点调用点、默认日志配置

- Item Types: `Fix`、`Decision`、`Proof`

- [x] HTTP 入口：在宿主已有有效 SERVER span 时借用当前上下文，不再在 `extractFromHeaders` 中重起平行 `trace-context`；无宿主 span 时只起一个由 W3C 入站 parent 决定父子的 Nop 入口 span。任何分支都只保留一棵 trace 树，并把同一 traceparent 暴露/回写。
- [x] 同步段结束立即解除本层 scope；owned span 只在对应完成回调 end；completed/error/同步异常路径都按“记录 error、end、恢复进入前状态”的顺序处理。HTTP 异步完成在另一线程时不得操作或污染请求线程的原 scope。
- [x] core 的上下文交接捕获并恢复完整 OTel Context，而不是 traceId 加随机 parent；保证 `BaseContext` 的 runOnContext / executeWithContext（以及实际链路过到的等价 helper）不丢父链。保留无 OTel/Noop 时的零依赖降级。
- [x] RPC 边界在调用 `proceedAsync` 下游之前不提前 detach；下游调用/回调在正确上下文运行，完成后只关闭自己的 span/scope。GraphQL operation 与 Biz decorator 同样验证异步 continuation 的父链与 scope 恢复。
- [x] 给 REST 真实 API 路径补 GraphQL operation span，带非空 `operationName`（对 runGraphQL 保持现有属性）；Biz action span 同时带合并名与独立的 `bizObject`、`method`（以及既有 module/tenant）；operation 类型等定位属性按需补齐，不靠 span 名称猜业务方法。JDBC 与 GraphQL/SQL span 都继承同一 trace 和 requestId。
- [x] `nop-id` → requestId：在请求 init/入口读取头，存入请求上下文并沿异步传递；存在时绑定 MDC 并在请求日志中出现（默认 pattern 与关键结构化 SQL/GraphQL/HTTP 日志至少一种稳定可检索），Nop 自己起的 span 与该请求借用的宿主 SERVER span 都带 `requestId` 属性（后者必须在结束前 setAttribute，不能只对 Nop wrapper 生效）。缺头时 requestId 为 null，不写伪造值、不拿入口 seq 兜底；MDC 恢复不污染后续请求。补 SPI 实现回归面与测试，不破坏 IContext/DelegateContext 兼容性。
- [x] 异步 MDC 一致性：Nop context 的跨线程交接（`runOnContext` / `executeWithContext` 及链路实际使用的 helper）在恢复完整 OTel Context 的同时，保存/绑定/恢复 traceId、spanId、requestId 三个 MDC 键；无值时清除而非遗留旧请求值。用真实 worker 线程的默认 `%X{...}` 日志测试断言同一 requestId 与 traceId；关键 SQL/GraphQL/HTTP 结构化日志也从请求上下文写同一字段，不依赖每处调用都手工抄写。
- [x] recorder 契约排尽：响应不再把 entrySeq 写成 `nop-id`；缺失 requestId 时 boundary span 不再取 entry serverSeq；CORS expose 严格缩为 `traceparent,nop-server-seq`。同时扫描并移除 `RecordingOperationInvoker` 的 spanId 兜底、`RecordingGraphQLLogger` 的 serverSeq 兜底及其传给 boundary/拦截帧/应用记录的路径，使缺头时所有录制产物都不含伪造 requestId。新增缺头回归，补 CORS 专测，并把既有兜底断言改成新契约；保留录制载荷、序号、导出等现有覆盖，Noop/缺失路径安全。
- [x] 聚焦运行受影响模块的既有与新增测试（经 nop-ib），确认 HTTP/GraphQL/RPC/Biz/JDBC/context 测试和 recorder/CORS 测试全绿；记录明确计数与 job 证据。

### Phase 3 - 真实 ERP HTTP 证明、文档和长期证据

Status: completed
Targets: 真实 ERP 服务（`/Volumes/data2/app/nop-app-erp`）、`ai-dev/audits/evidence/fullstack-trace-recorder/`、trace design、recorder owner doc、observability defaults、source anchors、daily log、roadmap

- Item Types: `Proof`、`Fix`、`Decision`

- [x] 准备能运行真实 ERP 的构建/启动（不在共享 ERP 仓 reset 或覆盖别人的改动）：确保 ERP 消费到本计划修改后的平台工件；用真实的 HTTP 请求访问 ERP 业务 API（不是 `/q/health`、探针、engine 直调或录制 handler），并取得一次包含**事务 SQL** 的成功请求。请求携带可核对的 `nop-id`（另验证无头场景不入 span），响应确认业务成功。
- [x] 导出/采集该请求的 span 与日志：逐 span 核对 name、traceId、spanId、parentSpanId、requestId 属性及 SERVER/operation/Biz/SQL 顺序；确认完整父链从真实入口到事务 SQL、没有第二 trace / root 0 断点。用同一 requestId 与 traceId 从日志定位到该请求及 SQL；保存原始 span/log 字节和请求/响应说明。
- [x] 在采 ERP Proof 前扩展 R0.2 合同：README、manifest schema、校验器与 self-test 支持可选的结构化 `repositories.app`（repo/commit/dirty/dirtyPaths/dirtyPathsComplete/dirtyDiffSha256/provenanceNote，语义同 backend；backend/frontend 必填不变，旧包继续通过）。加入正例和缺字段/类型/路径类反例测试；校验器可对两个仓分别校验，不把 ERP 状态塞进 notes 或冒充 nop-entropy HEAD。
- [x] 为真实 ERP Proof 使用保留属性的诊断 exporter：基于当前 ERP 的 `LoggingSpanExporter` 扩展/替换为输出真实 spanId/parentSpanId/traceId/name/kind/duration 以及 requestId、operationName、bizObject、method 等非敏感属性（完整排序/转义，保留其它不敏感定位属性），限本次采样进程/日志；记录该 ERP 文件的 commit/dirty 与确切 diff。证明取自该 exporter 的原始输出，不从业务响应反推属性。若改用标准 OTLP exporter，则同样必须保留并归档其真实属性数据。
- [x] 按 R0.2（含新增 app 仓字段）建立新的不可变证据包（不覆盖旧包），包含 manifest（命令、环境、起止时间、退出码、计数、nop-entropy 与 ERP 两端 commit/dirty 与真实 dirty 路径、artifact 字节数/SHA-256、已知采集缺口）、原始输出和校验结果。可核对的 Proof 引用写到计划和证据摘要；`_tmp` 只作工作线索。真实 ERP 独立仓库来源写结构化字段，不能伪造。
- [x] 更新 `ai-dev/design/nop-api-core/trace-observability-design.md`：记录单树复用/完整上下文恢复/borrowed scope/requestId 契约与请求关联语义。更新 recorder owner doc 去除“待 R1.1 修复”的偏差并如实描述 `nop-id` 请求头、响应/CORS 与 requestId；更新 `observability-defaults.md` 的过期 OTel 描述，必要时更新 source anchors 来源行。所有规范性文档只写当前结论，不写时间演化或计划编号。
- [x] 更新 daily log（reverse chronological）与路线图 R1.1 状态（仅在独立 closure audit 通过后标完成），把 Evidence 链接到新 manifest 和关键原始 artifact；保留 R1.2+ 未完成。执行相关 doc gates、证据校验器和 `git diff --check`。

### Phase 4 - 独立复验与收口

Status: completed
Targets: 本计划、路线图 R1.1、daily log、交付提交

- Item Types: `Proof`、`Decision`

- [x] 独立 closure audit（不同于实施者的只读 subagent）按 EC/CG 逐条核对 live 代码、测试、真实 ERP Proof 和证据合同；无 Blocker/Major，记录 PASS 与剩余 watch-only。
- [x] 复核证据 manifest SHA-256、校验器 exit 0、原始文件确实纳入 git（非 ignore）且未改写旧包；跑计划检查相关门禁与 diff check；确认只提交本计划拥有的显式路径，未吞共享树/R1.2+ 的改动。
- [x] 仅在全部 EC/CG 满足后把计划标 completed、更新 roadmap R1.1 与 daily log，最后提交显式路径并记录 commit/证据摘要。

## Exit Criteria

- EC1 **单 trace**：真实 HTTP（无论宿主是否已有 SERVER span、有无合法入站 traceparent）及 GraphQL/REST/RPC/Biz/事务 SQL 都在同一 traceId 下形成正确父子链；无第二个入口 root、无随机父 spanId、无 parent=0 的断点；每个子 span 的 parent 是真实上层 span（并以测试断言）。
- EC2 **生命周期**：同步返回后请求线程的 trace/MDC 状态恢复；异步在别线程完成不污染调用线程、没有 scope 残留；owned span 在完成时 end 并记录错误，借用/恢复的父 span 不被误 end；RPC/GraphQL/Biz 调用下游前不提前移除父上下文。
- EC3 **业务定位**：GraphQL/REST operation span 带 `operationName`；BizModel span 带独立 `bizObject`、`method`（并有可用合并名）；从 trace 能找到具体业务方法，而不只看 JDBC。
- EC4 **requestId**：仅从请求 `nop-id` 读取；存在时在请求上下文、日志和 span（包括借用的宿主 SERVER span）上使用同一个值并可检索，异步 worker 仍一致；缺头时日志/span/录制条目/拦截帧都不出现伪造 requestId，不使用 `serverSeq` 或 `spanId` 兜底。默认日志 pattern 和关键 SQL/GraphQL/HTTP 日志的可见性有 worker 测试或真实输出证明。
- EC5 **真实 ERP Proof**：一次真实 ERP 业务 HTTP 请求（非 `/q/health`、探针、直调或 mock）的**保留属性的真实导出 span**展示真实 HTTP 入口 → GraphQL/operation → Biz → 事务 SQL 的完整链；至少一次真实事务 SQL 被包含，入口及 Nop span 的 requestId/operationName/bizObject/method 等关键属性可逐项核对。原始输出、命令、计数、nop-entropy 与 ERP 两端 commit/dirty、SHA 与 manifest 已按扩展后的 R0.2 合同归档并通过校验器；同一 requestId/traceId 可在日志中找到该请求。ERP 运行来自当前平台构建，版本关系在证据中可核对。
- EC6 **recorder 偏差**：录制响应不含 `nop-id=entrySeq`；缺失 requestId 时不从入口 serverSeq 回退；CORS expose 仅 `traceparent,nop-server-seq`。三处均有符合新契约的测试且既有相关覆盖未削弱。
- EC7 **质量与边界**：受影响模块聚焦测试全绿、新增回归在修复前能抓住缺陷；无无关重构、无对 R1.2+ 的抢跑、无 reset/stash/覆盖别人的改动；daily log、roadmap、设计/owner docs、source anchors 与实现一致。
- EC8 **独立闭合**：独立 closure audit 无 Blocker/Major，证据/计划/live 代码对齐；计划检查与文档/证据门禁通过，证据包 SHA 与 manifest 原样。

## Closure Gates

- CG1 聚焦测试：经 nop-ib 运行 HTTP filter/OTel propagation/context handoff/GraphQL(runGraphQL+runRest)/RPC/Biz/JDBC/recorder+CORS 受影响测试和新增回归，全绿；报告实际测试数/失败/错误/跳过与 job id，保留原始输出入证据。
- CG2 真实 ERP：有真实 HTTP 业务请求的 curl/请求记录、服务日志、导出 span 原始文件；断言单树、完整父链、事务 SQL、requestId 贯穿；不用健康检查或测例替代。保留命令与退出码及环境/版本。
- CG3 证据合同：扩展后的 manifest schema/README/校验器接受并校验 `repositories.app`（旧包仍通过），self-test 含该字段正反例；新 manifest 通过 `node ai-dev/tools/check-fullstack-evidence.mjs ai-dev/audits/evidence/fullstack-trace-recorder/<新包>`；`node --test ai-dev/tools/check-fullstack-evidence.test.mjs` 通过；manifest/raw 已被 git 跟踪且非 ignore；旧包未改。
- CG4 文档门禁：`node ai-dev/tools/check-doc-links.mjs --strict` exit 0（已知仅历史 warning 如实记录）、`node ai-dev/tools/scan-doc-redundancy.mjs --strict` 无新增错误（必要时按指南更新基线）、`git diff --check` 对 owned 路径 exit 0；规范性文档无计划号/时间演化标记。
- CG5 独立审计与提交范围：先行计划审查无 Blocker 才实施；最终 closure audit PASS；`git status --short` 区分共享/R1.2+ 改动，提交用显式路径且只含本计划 owned 文件；记录交付 commit 与后续文档回填 commit。证据 manifest SHA-256 记入计划结尾。

## Plan Review

- 第一轮独立对抗式审查 `r11-plan-review`（2026-12-29）：HAS-MAJOR、无 Blocker，暂不许实施。要求先修：证据合同无法结构化记录 ERP 仓；recorder 仍有 operation spanId 与 GraphQL/serverSeq 的 requestId 兜底；借用的宿主 SERVER span 需在结束前写入 requestId；异步 worker 的 requestId MDC 贯穿未指定；ERP exporter 不导出证明所需属性。另有计划状态 token、旧测试断言/新红测试描述、`_tmp` 临时性三处 minor。
- 修订：新增 `repositories.app` 证据合同扩展与 self-test；排尽 recorder 全部 requestId 兜底并补缺头/CORS 测试；要求给借用的当前 SERVER span 写 requestId；context 交接同时恢复 trace/span/requestId MDC 并加 worker 日志断言；扩展现有 ERP 诊断 exporter 并归档原始属性输出与 ERP dirty 证据；修正状态 token、baseline 与临时线索措辞。修订后须经第二轮独立复查确认无 Blocker/Major 才能开始实施。
- 第二轮独立复查 `r11-plan-review`（2026-12-29）：**PASS，无剩余 Blocker/Major，可开始实施**。确认五项 Major 均按 live file:line 关闭、三项 minor 已修，新增的 MDC/证据合同/exporter 项未引入新阻塞。

## Closure

Status Note: R1.1 完成；最终独立 closure audit 为 PASS、0 Blocker / 0 Major。首轮独立审计发现并关闭 2 Major：两份规范性设计仍把已修复的 CORS/响应 `nop-id` 偏差写成当前事实；`BaseContext.runOnContext` 已有实现但缺真 parent/MDC 回归。修复文档、补回归并新鲜复跑后复审 PASS；未实现 R1.2+。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: `r11-closure-audit`（fresh 只读 subagent，独立于实施者与 `r11-plan-review`）。
- Audit: 首轮 FAIL（2 Major，无 Blocker）；修复后复审 **PASS，0 Blocker/Major**。仅留 watch-only：`IContext` 新增 abstract requestId 方法需树外实现适配；无 `nop-id` 时 recorder 不生成伪造拦截帧；ERP 包捕获时间早于测试/Javadoc 修补但运行时逻辑未变；bootstrap-runner 复制 workaround 与 ERP 全控制台未归档（已记录原因）。
- 测试：`nop-ib` 15 个新鲜 job `job-my8b0mnw-158..172` 全 exit 0，**299 tests / 0 failed / 0 errors / 0 skipped**（直接聚焦 248；recorder 调用附带 51）。含 `runOnContext` 真 parent + 三 MDC 键、畸形 `traceparent` 单 root、HTTP/GraphQL/Biz/RPC/JDBC/recorder/CORS/默认日志模板回归；原始 JSON、job log、stderr/exit、脚本与索引在 v2 包。
- 真实 ERP：`POST /r/ErpMdPartner__save`（请求 `nop-id=r11-20261229-proof-http-003`）返回 HTTP 200 / status 0，7-span 单树 SERVER（父为入站 W3C parent）→ `graphql.operation` → Biz save → `defaultPrepareSave` → 3 个 SQL span；所有 span 与 SQL/GraphQL 日志同 traceId/requestId，事务 2379 记录单行 `INSERT` 与 after-commit。无 `nop-id` 的 `ErpMdPartner__get` 为 4-span 单树且 requestId 不落 span/日志（GraphQL log null）。
- 证据包（不可变，校验器 exit 0）：`2026-12-29-r11-erp-http-proof` manifest SHA-256 `f19b7312040999e11ddf8916fe624d1bec2757b29a4e15a0b45a218c5d3b98bc`；`2026-12-29-r11-focused-tests-v2` SHA-256 `1d32c0df857c3b886fae86f6b835cfa33455d1a02b80c7fc9e283e9066eb8d31`（supersedes 审计前 297-test 包，旧包未改）；旧 `r01-baseline` 校验仍通过。
- 门禁：证据包校验与 self-test 18/18 exit 0；doc-links strict exit 0、doc-redundancy strict exit 0、staged/worktree `git diff --check` exit 0、plan checklist strict exit 0；最终复审确认 v2 `backend-change.patch` SHA-256 `45c36dbd5b620aa69b1ec0f2914c2edd8c24dceaa071622766776d4028cd3eae` 与交付索引 43 个 dirtyPaths 限定 diff 逐字节一致。
- Delivery commit: `dd8e9098a2cf38fcedaa3c9ed1c890c4b36f8ad8`（仅 201 个本计划 owned 路径；closure 回填随后提交并由 daily log 记录）。

Follow-up:

- Watch-only 项已登记；无剩余 plan-owned 工作。R1.2+ 保持未完成。
