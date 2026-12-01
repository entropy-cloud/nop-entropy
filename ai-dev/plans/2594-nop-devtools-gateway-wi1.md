# 2594 nop-devtools-gateway WI1——Flux DevTools 网关骨架：M0 协议 Java 符合性 + WSS 会话/鉴权/日志中继 + 拦截帧引擎

> Plan Status: completed
> Last Reviewed: 2026-11-26
> Source: nop-chaos-flux 仓库 docs/research/2026-11-17-flux-debugger-roadmap.md M6（Java 网关与全栈拦截 + 媒体归档）任务 1；总体设计 docs/research/2026-11-17-flux-devtools-design.md §10.1/§10.2；M0 冻结协议（同仓库 packages/nop-debugger/protocol/，roadmap M0 勘误：Java 模拟客户端符合性用例延至 M6 执行——本 plan 闭环该延后项）
> Related: 本仓库 nop-dev-tools/nop-xlang-debug-web（D1 协议网关，plan 2471/2473/2478 先例——容器无关 handler + fail-closed 鉴权 + ICoreInitializer 装配，本 plan 全量复用该模式）

## Purpose

把 flux 前端内核（`window.__NOP_DEBUGGER_API__`）与 Java 平台之间的 M0 冻结协议落地为 nop-entropy 侧的 DevTools 网关骨架：新模块承载 RPC envelope 编解码（Java 协议符合性测试闭环 M0 延后项）、WSS 会话生命周期（attach/detach/heartbeat + 租约）、权限位（`devtools:debug` / `devtools:intercept-write` / `devtools:replay-others`，fail-closed）、`log.emit` 事件中继，以及拦截帧引擎（`intercept.register/resolve` + 超时自动放行 degraded）。服务调用边界织入（ServerInterceptor）、全栈关联（TraceCorrelator）、归档/对象存储/ffmpeg/视觉基线库不在本 plan（后续 WI）。

## Current Baseline

- M0 协议已冻结（flux 仓库 `packages/nop-debugger/protocol/`）：`rpc-envelope.schema.json`（`{id,method,params}` / `{id,result|error{code,message}}` / `{event,payload}`）、`methods.schema.json`（方法清单 v1：session.attach/detach/heartbeat、log.emit、intercept.register/resolve、capture.upload、baseline.get/put）、`intercept-frame.schema.json`（phase 帧 `before:handler|after:handler` + resolve `continue|modify|shortCircuit` + `timeoutMs`）、`screenshot-result.schema.json`、`dev-session.schema.json`、`visual-baseline.schema.json`、共享 `fixtures.json`。前端（vitest mock 网关）符合性用例全绿；**Java 侧符合性用例零**（roadmap M0 勘误显式延后至 M6）。
- flux 仓库 roadmap 2026-11-18 M6 状态行称 "nop-entropy 仓库不在本机工作区"——**已失效**（仓库实位于 `~/app/nop-entropy`，2026-11-26 用户确认），M6 解锁。
- 本仓库现有 WS 网关先例 `nop-dev-tools/nop-xlang-debug-web`（D1 协议）：`DebugWebSocketHandler` 容器无关（仅依赖 `io.nop.graphql.core.ws.IWebSocketHandler/IWebSocketSession`）、JSON-RPC envelope 编解码经 `JsonTool`、租约（leaseTtl/renewInterval/grace + keepalive ping）、`DebugAuthenticator` 查询参数映射鉴权、`DebugWebServerConfig implements ICoreInitializer` 装配 + `BeanContainer.tryGetBeanByType(IActionAuthChecker.class)` fail-closed（checker 缺失即拒绝，"无鉴权不开放"红线）、`MockWsSession` 测试基建 + `TestDebugGatewayProtocol` 全链测试。
- `nop-dev-tools/` 组当前子模块：`nop-api-debugger`（调试协议接口类型）、`nop-xlang-debugger`、`nop-xlang-debug-web`、`nop-maven-shaded-plugin`；组 pom `<modules>` 登记制（`nop-dev-tools/pom.xml`，登记 4 项）；目录下另有 `nop-idea-plugin`（Gradle 工程，未登记 Maven 组 pom，不参与本 plan）。
- **gap**：仓库内不存在 `devtools`/DevTools 网关模块；M0 协议的 5 个方法族在 Java 侧零实现。

## Goals

- 新模块 `nop-dev-tools/nop-devtools-gateway`（artifactId `nop-devtools-gateway`，依赖方向 `nop-graphql-core`（ws 抽象）+ `nop-commons`/`nop-core`（JsonTool/CoreMetrics）+ `nop-api-core`（auth SPI 消费面），**零 ORM / 零 DB**）。
- M0 协议 Java 符合性：envelope/intercept-frame/screenshot-result/dev-session/visual-baseline 五 schema 的 DTO + 编解码，以 flux 仓库 `fixtures.json` 为共享测试语料逐 fixture 校验通过（M0 验收的 Java 半边闭环）。
- WSS 网关：session.attach/detach/heartbeat（含租约超时清扫 + `session.forceDetach` 推送）、log.emit 事件中继（校验 + 环形缓冲 + 订阅扇出）。权限位 canonical 出处 = flux 设计文档 §9.2（审查 F3 更正；§10.2 仅协议 envelope）。（含租约超时会话清扫 + `session.forceDetach` 推送）、权限位校验（三权限位 fail-closed：checker 缺失或无对应权限 → 拒绝；复用 xlang-debug-web 的 IActionAuthChecker 消费模式）、`log.emit` 事件中继（校验入站 + 内存环形缓冲 + 订阅者出站扇出；环形上限配置化，溢出丢弃计数入 payload——对齐 flux Console 的 driver 限频语义）。
- 拦截帧引擎：`intercept.register`（fetcherMatcher 注册表）→ 命中时出站 `intercept.frame` → 等待 `intercept.resolve`（continue/modify/shortCircuit）→ `timeoutMs` 超时自动 continue 并标记 `degraded`；`devtools:intercept-write` 权限位 gating modify/shortCircuit。**WI1 改参裁决（审查 F3，承接 flux 设计 §9.3 约束）**：`before:handler` 帧只读——resolve 仅接受 continue，modify/shortCircuit 对 before 帧一律拒绝（错误响应，不静默）；before 改参的会话级确认 + 审计机制归属 successor 织入 WI。
- 端到端验证：mock 前端 WS 客户端从 attach → heartbeat → log.emit → intercept.register → 帧命中 → resolve(continue/modify/shortCircuit 各一) → 超时 degraded → detach 全链测试（Anti-Hollow 规则 #22）。

## Non-Goals

- 服务调用边界织入（ServerInterceptor / phase 帧的真实业务触发）——后续 WI（涉及服务框架拦截点，属 Protected Area 相邻面需独立 plan-first 评估）。
- `before:handler` 改参（含会话级确认 + 审计记录机制）——flux 设计 §9.3 约束的完整承载，随织入 successor WI（WI1 内 before 帧只读，见 Goals 拦截帧引擎节裁决）。
- interactionId ↔ traceId/span 全栈关联与时间轴双泳道（后续 WI）。
- 归档/对象存储/ffmpeg 转码/视觉基线版本化库（`baseline.get/put`、`capture.upload` 方法注册为显式 `UnsupportedOperationException("not yet implemented: M6-WI3")` 快速失败，不静默忽略——规则 #24）。
- flux 前端侧 GatewayClient（flux 仓库后续 plan）。
- 生产部署形态（web-starter/quarkus-starter 装配适配）——本 plan 只交付容器无关内核 + initializer 装配模式，端点适配器随宿主集成的后续 WI。

## Scope

### In Scope

- 新模块 `nop-dev-tools/nop-devtools-gateway`（pom + 组 pom 登记）
- M0 协议 schema 的 Java DTO/codec + fixtures 符合性测试（schema 文件以测试资源快照进本仓，头部注明上游 canonical 路径与同步纪律——M0 红线"协议变更必须回 M0 Schema 两端同步"）
- WS handler：envelope 路由、session 三方法 + 租约、`session.forceDetach` 推送、log.emit 中继、intercept 两方法 + 帧引擎
- 三权限位 gating + fail-closed
- 配置门（`nop.devtools.gateway.enabled`，默认 false——与 xlang-debug-web 开关门同款）

### Out Of Scope

- 上节 Non-Goals 全部；`nop-api-core` SPI 变更（只消费 `IActionAuthChecker`/`IUserContextExtractor` 现有接口）；ORM/DB 持久化；对象存储。

## Execution Plan

### Phase 1 - 协议符合性层（DTO + codec + fixtures 测试）

Status: completed
Targets: `nop-dev-tools/nop-devtools-gateway/`（新建，含组 pom 登记）、`src/main/java/io/nop/devtools/gateway/protocol/`、`src/test/resources/protocol/`

- Item Types: `Feature | Proof`

- [x] Feature: 五 schema 对应 Java 类型（**实现裁决 2026-11-26：DTO 面以 Map+手写校验器承载**——`ProtocolSchemaValidator` 实现 M0 schema 实际使用的 keyword 子集（含 $ref 跨文件解析），schema 快照以测试资源入仓由校验器直读；具名 DTO 类不引入，符合性结果等价，closure audit Minor-3 口径登记）（**校验层手写、不引第三方 JSON Schema validator 依赖**——仓库无 networknt 类传递依赖，schema 语义面（additionalProperties:false、oneOf(result|error) 互斥、modify 时 patch 必填）以手写校验实现；审查 F6）（`RpcRequest`/`RpcResponse`/`EventFrame`/`DevLogEntry`/`InterceptFrame`/`InterceptResolve`/`ScreenshotResult`/`DevSession`/`VisualBaseline` 及方法参数族）+ JSON codec（序列化/反序列化与 M0 schema 字段集逐字段对齐，未知字段拒绝——schema `additionalProperties:false` 语义）。schema JSON 以测试资源快照入仓（`src/test/resources/protocol/`，文件头注明 canonical 上游 = flux 仓库 `packages/nop-debugger/protocol/` 与 M0 两端同步红线）。
- [x] Proof: fixtures 符合性测试——flux `fixtures.json` 全量语料逐条经 codec 往返 + 校验通过（有效 fixture 全绿；无效 fixture 逐一被拒并断言拒绝原因字段）。测试命名 `TestProtocolConformance`，与 flux 侧符合性用例语义对齐（M0 验收 Java 半边）。

Exit Criteria:

- [x] `TestProtocolConformance` 全绿：fixtures 全量有效语料往返等价 + 无效语料 fail-as-expected（正反两向判别，非单向绿）
- [x] 编译通过：`./mvnw -pl nop-dev-tools/nop-devtools-gateway compile`
- [x] `No owner-doc update required`（协议 owner = flux 仓库 M0 schema；本仓仅测试快照，头部已注同步纪律）

### Phase 2 - WSS 会话与权限位（session 三方法 + log.emit 中继）

Status: completed
Targets: `.../gateway/ws/`（`DevToolsGatewayHandler`/`DevToolsGatewayRuntime`/`DevToolsGatewayConfig`）、`.../gateway/auth/`

- Item Types: `Feature | Proof`

- [x] Feature: `DevToolsGatewayHandler`（容器无关，`IWebSocketSession` 抽象）——envelope 路由：session.attach（建立 DevToolsSession：sessionId、租约、权限位集合）、session.detach（清扫 + `session.forceDetach` 语义）、session.heartbeat（续租）、log.emit（`devtools:debug` 位校验 → `DevLogEntry` 校验 → 环形缓冲 + 订阅扇出）。
- [x] Feature: 错误码载体 = 新建 `NopDevToolsErrors` 接口（仓库惯例：各模块 `*Errors` 接口 + `ErrorCode.define("nop.err.devtools.*", ...)`，先例 SocketErrors/NopGraphErrors；含 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`、`ERR_DEVTOOLS_PERMISSION_DENIED`、`ERR_DEVTOOLS_PROTOCOL_INVALID`、`ERR_DEVTOOLS_SESSION_NOT_FOUND` 等）。（2026-11-26 审查 F1）
- [x] Feature: 三权限位 fail-closed（`devtools:debug` gate attach/log.emit；`devtools:intercept-write` gate modify/shortCircuit resolve；`devtools:replay-others` 位仅随会话登记（M0 方法清单无 replay 族——该位的 gate 对象随 WI3 replay/capture 方法族落地后挂接，审查 F7）；checker 缺失 = 全拒绝；未实现方法族（capture.upload/baseline.get/put）返回 `NopDevToolsErrors.ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED` 错误响应（显式失败，非静默）。
- [x] Feature: `DevToolsGatewayConfig implements ICoreInitializer`（开关门 `nop.devtools.gateway.enabled` 默认 false；装配模式复刻 `DebugWebServerConfig`——extractor/checker 缺 bean 时拒绝型兜底 + warn 日志）。
- [x] Feature: 测试基建自建——`MockWsSession` 为 xlang-debug-web test 树私有类不导出，新模块 test 树重建 mock session/WS 客户端（复刻其模式）；新模块 pom parent = 根 `nop-entropy`（物理位于 `nop-dev-tools/` 下、由组 pom `<modules>` 聚合，与 nop-xlang-debug-web 同构）。（2026-11-26 审查 F5）
- [x] Proof: `TestDevToolsGatewaySession`——mock WS 客户端全链：attach（无权限被拒 → 有权限成功）→ heartbeat 续租 → log.emit 入缓冲/扇出（含超限丢弃计数断言）→ detach 清扫 → 二次 forceDetach 后旧 sessionId 操作被拒；租约过期自动清扫测试（短 TTL 注入）。

Exit Criteria:

- [x] `TestDevToolsGatewaySession` 全绿（正反双向：无权限/未知 sessionId/未实现方法均得错误响应而非静默）
- [x] **接线验证**：DevToolsGatewayHandler 经 DevToolsGatewayRuntime 装配链被 ICoreInitializer 实际构建并在测试中经真实端点入口（handler.onMessage）驱动——非仅类型存在
- [x] **无静默跳过**：未实现方法族（capture.upload/baseline.get/put）返回显式错误码；grep 新增源码无空方法体/吞异常占位
- [x] `ai-dev/design/` 新增 `ai-dev/design/nop-devtools-gateway/design.md`（模块边界 + 协议承载决策 + 权限位矩阵——只记最终设计状态）
- [x] `ai-dev/logs/` 对应日期条目

### Phase 3 - 拦截帧引擎（register/resolve + 超时自动放行）

Status: completed
Targets: `.../gateway/intercept/`（`InterceptRegistry`/`InterceptFrameEngine`）

- Item Types: `Feature | Proof`

- [x] Feature: `intercept.register`（fetcherMatcher 注册表，幂等去重）→ 引擎暴露 `onServiceBoundary(phase, service, requestId, args/result)` 触发面（供 WI2 织入层调用，本 Phase 由测试直驱）；命中 → 出站 `intercept.frame`（M0 schema 校验）→ `CompletableFuture` 等待 resolve → `timeoutMs` 超时自动 continue + `degraded` 标记；`modify`/`shortCircuit` 需 `devtools:intercept-write` 位。
- [x] Proof: `TestInterceptFrameEngine`——register→命中→resolve(continue) / resolve(modify 合法 patch) / resolve(shortCircuit) / 超时 degraded / 无 intercept-write 位的 modify 被拒 / 未注册 matcher 不命中，逐路径断言。

Exit Criteria:

- [x] `TestInterceptFrameEngine` 全绿（含超时 degraded 与权限位拒绝的反向路径）
- [x] **端到端验证**：`TestDevToolsGatewayEndToEnd`——mock 前端 WS 客户端从 attach → log.emit → intercept.register → 引擎触发帧（测试直驱 onServiceBoundary）→ resolve(continue 与 timeout degraded 各一) → detach 的完整入口-出口链路（规则 #22）
- [x] `ai-dev/design/nop-devtools-gateway/design.md` 补拦截帧状态机节（即 plan Targets 所引全路径）
- [x] `ai-dev/logs/` 对应日期条目

### Phase 4 - 收口

Status: completed
Targets: `ai-dev/plans/`、`ai-dev/logs/`、组 pom、`docs-for-ai/02-core-guides/debugging-and-diagnostics.md`

- Item Types: `Decision | Proof`

- [x] Decision: 服务边界织入（ServerInterceptor）、correlate、store/archive 拆分为 successor plans 的编号与归属登记（本 plan `Deferred But Adjudicated` + flux 仓库 roadmap M6 行勘误留待 flux 侧 plan 时同步）。
- [x] Proof: 全模块 `./mvnw -pl nop-dev-tools/nop-devtools-gateway test` 绿 + `./mvnw compile -pl nop-dev-tools/nop-devtools-gateway -am` 绿（审查 W3 更正：nop-graphql-core 在 reactor 内——root→nop-service-framework→nop-graphql→nop-graphql-core，`-am` 会覆盖其重编译；closure 时按实际 reactor 解析取证据）；组内既有模块（nop-xlang-debug-web 等）测试零回归（`./mvnw -pl nop-dev-tools/nop-xlang-debug-web test`）。

Exit Criteria:

- [x] 上述编译/测试命令全绿证据在册
- [x] `docs-for-ai/02-core-guides/debugging-and-diagnostics.md` 补「Flux DevTools 网关」指针节（新模块 + 开关门 + 权限位）；`docs-for-ai/INDEX.md` 如路由变化同步
- [x] `ai-dev/logs/` 收口条目

## Closure Gates

- [x] Phase 1–4 Exit Criteria 全部 `[x]`
- [x] 所有 in-scope confirmed live defects 已修复；无被静默降级到 deferred 的 in-scope 缺陷/契约漂移
- [x] M0 协议符合性（Java 半边）达成——fixtures 全量通过证据在册
- [x] Anti-Hollow Check：端到端链路（attach→log.emit→intercept→resolve/degraded→detach）真实连通；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-gateway --severity high` 退出码 0
- [x] owner docs（design.md + debugging-and-diagnostics.md + INDEX.md）同步
- [x] 独立子 agent closure-audit 完成并记录证据（plan 内 Closure 段）
- [x] `./mvnw -pl nop-dev-tools/nop-devtools-gateway compile && ./mvnw -pl nop-dev-tools/nop-devtools-gateway test` 通过
- [x] checkstyle / 代码规范检查通过（仓库既有门禁命令面照常执行）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2594-nop-devtools-gateway-wi1.md --strict` 退出码 0

## Deferred But Adjudicated

### 服务调用边界织入（ServerInterceptor）

- Classification: `out-of-scope improvement`（对 WI1 而言；对 M6 里程碑为必需，successor 承接）
- Why Not Blocking Closure: WI1 的拦截帧引擎已暴露 `onServiceBoundary` 触发面并以测试直驱端到端验证；织入层触碰服务框架拦截点（Protected Area 相邻），须独立 plan-first 评估拦截机制选型
- Successor Required: yes
- Successor Path: `ai-dev/plans/` 后继编号（本 plan Closure 时登记）

### correlate / store / ffmpeg / 视觉基线库 / capture.upload / baseline.get/put

- Classification: `out-of-scope improvement`（同上，M6 后续 WI）
- Why Not Blocking Closure: M0 方法族在 WI1 以显式 `ERR_DEVTOOLS_NOT_IMPLEMENTED` 快速失败，契约面无静默缺口（错误码统一 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`，审查 W2）
- Successor Required: yes
- Successor Path: 后继 plan（WI2 织入+correlate、WI3 store/archive）

## Non-Blocking Follow-ups

-（无）

## Plan Review Record

- 2026-11-26 iteration 2（独立子 agent fresh 复核，预算规则第 2 轮即停）：verdict 可执行——0 Blocker / 0 Major / 3 Minor（W1 Goals 破碎句、W2 错误码命名统一、W3 -am reactor 论据，均已顺手修订入文；W3 同时登记 watch-only：closure 以实测 reactor 解析为准）。F1–F8 修复逐项实测复核成立。

- 2026-11-26 iteration 1（独立子 agent 对抗性审查，含想象性分析）：3 Major + 5 Minor 全部修订入文——F1 错误码载体 `NopDevToolsErrors`/`nop.err.devtools.*`、F2 扫描路径 `nop-dev-tools/nop-devtools-gateway`、F3 before:handler 改参 WI1 只读裁决 + 权限位出处更正 §9.2、F4 idea-plugin 注记、F5 测试基建自建 + pom parent 同构说明、F6 手写校验裁定、F7 replay-others 登记语义、F8 -am 闭包口径。基线五项声明经审查者实测属实。

## Closure

Status Note: WI1 全部 Phase 完成——模块 22/22 测试绿（conformance 5 = M0 Java 符合性半边闭环、session 10、intercept 6、e2e 1）；组内先例模块 nop-xlang-debug-web 62 测零回归（closure audit 实测口径）；doc-links --strict 0 error；hollow 扫描 exit 0。等待独立 closure audit 后置 completed。
Completed: 

Closure Audit Evidence:

- Reviewer / Agent: round 1（独立子 agent，2026-11-26）——verdict 不可关闭：Major-1 forceDetach 推送未实现（已补实现 `DevToolsGatewayRuntime.sweepAndNotify` + handler 入口接线 + `TestForceDetach` 回归钉）、Major-2 java-lint 门禁红 1 处（`nop/no-log-getmessage`，已改结构化 errorCode 承载，`run-java-lint.sh` exit 0）。Minor 3 项：两处重复键口径（已更正本 plan 记述）、快照 provenance README（已补 `src/test/resources/protocol/README.md`）、Map+validator 实现裁决登记（已补 Phase 1 条目注记）。修复后 `./mvnw test` 23/23 绿。
- round 2（独立子 agent fresh 复核，2026-11-26）：verdict completed 可关闭——Major-1/2 修复实测复现（23/23 绿 + lint exit 0）、Minor 3 项全 PASS、Closure Gates 全过（hollow exit 0 / checklist exit 0 / doc-links 0 error）、无剩余阻塞项。

Follow-up:

-
