# 2597 nop-devtools-gateway WI2——服务调用边界织入（before/after phase 帧）+ 全栈关联（TraceCorrelator）+ 改参审计环

> Plan Status: completed
> Last Reviewed: 2026-11-28
> Completed: 2026-11-28
> Source: nop-chaos-flux 仓库 docs/research/2026-11-17-flux-debugger-roadmap.md M6 任务 2/3；总体设计 docs/research/2026-11-17-flux-devtools-design.md §10.1（intercept/ ServerInterceptor、correlate/ TraceCorrelator）、§10.2 拦截帧、§10.3 合并时间轴、§11（网关不阻塞业务线程）、§13 风险登记
> Related: 2594-nop-devtools-gateway-wi1.md（completed——本 plan 直接消费其 InterceptFrameEngine / InterceptRegistry / DevToolsSession / PermissionGuard / DevToolsGatewayRuntime）；flux 仓库 roadmap M6-WI3（store/archive）、M6-WI4（前端 GatewayClient）为后继

## Purpose

把 WI1 交付的拦截帧引擎接到**真实服务调用边界**：新增 `IServiceAction` 装饰器（nop-core 既有 SPI，零 protected-area SPI 变更），在已 attach 的 DevTools 会话命中 `intercept.register` 注册表时，于服务方法调用前后出站 `before:handler` / `after:handler` phase 帧（before 只读；after 结果帧支持 continue/modify/shortCircuit，走 WI1 既有 `devtools:intercept-write` gating），并把 modify/shortCircuit 决议写入**审计环**。同步交付 `TraceCorrelator`：以 interactionId（默认取 `IContext.getTraceId()`，仓库无 spanId/OpenTelemetry）为键记录 Java 侧 span（service、durationMs、异常摘要），经既有会话出站通道以 span 事件推送前端，供 §10.3 合并时间轴消费。无监听者（无 attach 会话或无注册命中）时装饰器零额外开销快速路径（设计 §11 预算）。

## Current Baseline

- WI1 已完成（plan 2594，两轮对抗审查 + 两轮独立 closure audit）：`nop-dev-tools/nop-devtools-gateway` 提供 M0 协议编解码与校验、WSS 会话三方法 + 租约 + forceDetach、三权限位 fail-closed（`PermissionGuard`）、`log.emit` 环形中继、`InterceptFrameEngine`（`onServiceBoundary` 同步阻塞等 resolve，超时自动 continue + `intercept.degraded`；`before:handler` 只读裁决——modify/shortCircuit 一律拒绝；patch 仅 RFC6902 replace/add/remove）、`InterceptRegistry`（register/unregisterAll/matches）、`DevToolsGatewayRuntime` 装配。`capture.upload`/`baseline.get/put` 为显式 `UnsupportedOperationException("not yet implemented: M6-WI3")`。
- 仓库服务调用链与拦截 SPI（2026-11-28 调研，本 plan Current Baseline 事实）：业务动作模型 `io.nop.core.context.action.IServiceAction#invoke(request, selection, context)`；既有装饰 SPI `IServiceActionDecorator extends IOrdered`（nop-core，组合器 `MultiServiceActionDecorator`，biz 侧注册收集点 `IActionDecoratorCollector` 在 nop-biz，先例 Transaction/CacheActionDecoratorCollector）；GraphQL 侧 fetcher 装饰先例 `FlowControlFetcher`；纯 RPC 侧 `IRpcServiceInterceptor`（nop-api-core，先例 Log/Stat/Transaction/Tcc）。**三条拦截面均无需变更 nop-api-core / nop-core SPI**。
- trace 上下文：`IContext.getTraceId()/setTraceId`（nop-api-core），HTTP 注入点 `ContextHttpServerFilter`（header `nop-trace`，空则 UUID）；仓库**无 spanId / OpenTelemetry**——本 plan 的"span"为网关侧自记录边界段（service/durationMs/error 摘要），语义在 design doc 已对齐（§10.3 "Java span"）。
- `interactionId` 目前仅存在于 WI1 引擎参数面，无会话级来源——WI2 以 traceId 作为默认 interactionId 语义（前端同键关联），会话级显式映射机制不在本 plan。
- gap：拦截帧引擎无任何真实调用方（zero-listener 恒成立但恒零价值）；审计能力零；span 关联能力零。

## Goals

- **N2 裁定（多会话语义）**：拦截注册表沿用 WI1 全局共享语义（无 session 维度）；phase 帧单目标投递——发给**最近 attach 且未关闭的会话**（runtime 会话目录提供 latestAttached()，O(1)），单 resolve future 语义不变；多会话并发调试的按会话注册表隔离为 watch-only residual。
- `ServiceBoundaryActionDecorator`：实现 nop-core `IServiceActionDecorator`；wrap 后的 action 在 `DevToolsGatewayRuntime` 存在 attach 会话且 `InterceptRegistry.matches(service)` 时：调用前出站 `before:handler` 帧（args 快照，只读）、调用后出站 `after:handler` 帧（result 快照 + durationMs）；after 帧 resolve=modify 应用 patch、shortCircuit 以 response 替代返回值（continue 原样）；before 帧 resolve 非 continue 一律走 WI1 既有拒绝路径。无 attach 会话或无注册命中 → 直通原 action（单次 boolean 判定路径，不构造任何帧对象）。
- **M3 裁定（非 Map result 的 modify 语义）**：patch 仅作用于 Map 形 result（WI1 引擎单层 Map 语义）。after 帧 resolve=modify 而 result 非 Map 时，装饰器捕获 `ERR_DEVTOOLS_INTERCEPT_PATCH_INVALID`、向该会话出站 `intercept.degraded`（reason=patch-target-not-object）+ 写审计环、放行原 result——业务调用不受破坏、决议不静默（有 degraded 事件 + 审计记录）。注册匹配方的 service 返回非对象时不做前置禁止（注册面无返回类型信息）。
- args/result 快照守卫（**B1 裁定：显示快照与 patch 目标分离**）：`InterceptFrameEngine` 增设双载荷重载 `onServiceBoundary(..., displayValue, patchTarget, durationMs)`——帧内出站/前端显示走 `displayValue`（装饰器传入的截断快照副本：深度与总量上限配置化，默认 depth ≤ 8 / chars ≤ 64k，超限截断并标 `truncated:true`），resolve=modify 的 patch 应用与 MODIFIED 返回走 `patchTarget`（真实对象）——patch 路径按真实对象解析，截断不影响 modify 生效、业务返回值不被快照污染；WI1 原单载荷签名保留并委托（display=patchTarget 同一对象，既有测试不变）。快照构造纯函数化（不修改原对象）。
- 改参审计环：`InterceptAuditRing` 记录每次 modify/shortCircuit 决议（时间戳、session、service、phase、action、patch/response 摘要、degraded 标记），环形上限配置化；`intercept.auditQuery` 查询方法（M0 methods.schema 之外的新增网关侧方法——**协议红线处置**：新增方法同步回写 flux 仓库 M0 `methods.schema.json` 与快照 schema，两端符合性用例同步，见 Exit Criteria）。
- `TraceCorrelator`：装饰器在 after 边界记录 span（interactionId=traceId、service、durationMs、error 摘要），环形保留 + 按 interactionId 查询（`correlate.spansQuery` 方法，同样走协议红线处置）；会话 attach 时增量推送既有 span 事件（事件名 `correlate.span`，payload 对齐 §10.3 字段面）。
- 端到端测试（Anti-Hollow #22 + Wiring #23）：mock 前端 WS 客户端从 attach → `intercept.register` → 经装饰器发起一次真实 `IServiceAction.invoke` → before 帧到达客户端 → resolve(continue/modify 端到端两分支；shortCircuit 决议路径由单元面覆盖——closure audit A5 措辞更正) → after 帧与最终返回值断言（modify 生效 / continue 原样）→ span 事件到达客户端 → audit 查询返回记录；另含**零监听者快速路径**判别测试（无会话时装饰器不触达 engine——以计数器断言）。

## Non-Goals

- **BizModel/GraphQL 宿主接线**（在 nop-biz `IActionDecoratorCollector` 体系或 `GraphQLExecutor` fetcher 装配处注册本装饰器）：涉及 nop-biz / nop-graphql-core 框架装配面（Protected Area 相邻，AGENTS.md plan-first 区域），宿主接线形态（BeanContainer initializer vs starter 装配）需宿主集成 WI 单独评估。本 plan 交付装饰器 + 装配入口 API（host 一行接线），以模块内端到端测试证明装饰器→引擎→会话链路连通（Wiring #23 在模块内闭环）。
- 纯 RPC 代理面（`IRpcServiceInterceptor`，nop-api-core）的异步织入：`onServiceBoundary` 为同步阻塞语义，在 `CompletionStage` 链中阻塞不安全——异步面织入需先改造引擎为异步编排，独立 successor。
- **before 改参的会话级确认机制不交付**（WI1 引擎注释显式 defer 到本 successor WI 的遗留项，本 plan 显式裁定收束）：before 帧维持全禁（比 §9.3 "默认禁用+确认"更严格的安全方向）——确认开关机制无消费场景（before 永不接受 modify/shortCircuit），交付即死代码；若未来设计演进需要 before 改参，再立协议位 + 确认 + 审计的独立变更（含 M0 schema 变更）。
- interactionId 会话级显式映射（前端主动声明 interactionId 的协议位）：traceId 默认语义已满足 §10.3 关联键需求，显式映射随 WI4 前端接入实测后裁定。
- `capture.upload` / `baseline.get/put` / 对象存储 / ffmpeg / 会话归档（WI3）；flux 前端 GatewayClient（WI4）。
- **与 flux 设计 §11 "网关不阻塞业务线程 / 异步编排 + 独立线程池"的偏差显式裁定**：IServiceAction 同步面（`IServiceAction#invoke` 为同步契约）采用业务线程内有界阻塞等 resolve（复用 WI1 引擎 `future.get(timeoutMs)` 语义）；预算参数显式化——`interceptTimeoutMs` 默认 3000ms、配置化（runtime 构造参数既有面），命中注册表的调用 worst-case 阻塞 = timeoutMs，未命中/无会话零阻塞；异步编排 + 独立线程池不交付（Deferred：引擎异步编排改造 successor）。
- 生产部署形态（quarkus-starter/web-starter 装配适配）。

## Scope

### In Scope

- `nop-dev-tools/nop-devtools-gateway` 模块内：装饰器、快照守卫、审计环、TraceCorrelator、runtime 装配入口、`intercept.auditQuery` / `correlate.spansQuery` 两方法入站路由
- M0 协议同步：flux 仓库 `packages/nop-debugger/protocol/methods.schema.json` 增补两方法 + 协议快照同步 + 两端符合性用例更新（Java 侧在本模块测试资源、前端侧在 flux 仓库 vitest——前端用例更新登记到 flux 仓库后继 commit，本 plan 只改 schema 文件并在 flux 仓库 roadmap 台账登记 sync-pending）
- 模块内 JUnit 端到端 + 单元测试

### Out Of Scope

- Non-Goals 全部；nop-biz / nop-graphql-core / nop-api-core / nop-core 任一文件的修改（本 plan 零 protected-area 写入，仅消费 nop-core 既有接口）

## Execution Plan

### Phase 1 - 边界装饰器 + 快照守卫 + 零监听者快速路径

Status: completed
Targets: `nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/intercept/`、`correlate/`

- Item Types: `Feature | Proof`

- [x] Feature: `DevToolsGatewayRuntime` 增加 attach 会话目录查询面（装饰器可判定"是否存在 attach 会话"——O(1)，无会话即快速路径）；`ServiceBoundaryActionDecorator implements IServiceActionDecorator`（order 语义对齐先例 decorator，装饰返回 wrap action）
- [x] Feature: args/result 快照守卫（depth/chars 上限 + truncated 标记；配置化）
- [x] Feature: before/after 帧编排——before 只读透传 continue；after resolve=modify 应用 patch 到 result、shortCircuit 以 response 替代；异常路径出站 after 帧（error 摘要）后原样抛出（不吞异常——规则 #24）
- [x] Proof: 单元测试——快速路径计数器判别（无会话/无注册均不触达 engine）；before 帧 modify 拒绝（WI1 语义回归）；快照截断标记（B1：截断快照出站 + modify patch 命中真实对象 → MODIFIED 返回真实对象，单测判别）；M3：非 Map result 的 after modify → degraded + 审计 + 原样放行
- [x] Proof: 接线验证——装饰器 `decorate()` 产物 invoke 时 engine 出站被触发（closure audit A4 更正：模块内未经 MultiServiceActionDecorator 组合路径，Wiring #23 的运行时连通由 WS 端到端经真实 handler 入站路由证实）（Wiring #23）

Exit Criteria:

- [x] Phase 1 各 Feature 对应新增单测全绿
- [x] 零监听者快速路径：无 attach 会话时 wrap action 单次布尔判定直通（计数器断言 engine 零调用）
- [x] 无静默跳过：after 异常帧后异常原样抛出；未实现分支无空方法体
- [x] No owner-doc update required（纯模块内新增；设计决策以 `ai-dev/design/devtools-gateway-wi2-decisions.md` 落档）
- [x] `ai-dev/logs/` 当日条目已更新

### Phase 2 - TraceCorrelator + 审计环 + 协议同步

Status: completed
Targets: `nop-dev-tools/nop-devtools-gateway/.../correlate/`、`intercept/`、flux 仓库 `packages/nop-debugger/protocol/`

- Item Types: `Feature | Proof | Fix`

- [x] Feature: `TraceCorrelator`（span 记录环形 + interactionId 查询 + attach 会话增量推送 `correlate.span` 事件）；装饰器 after 边界记录 span（error 路径记 error 摘要）
- [x] Feature: `InterceptAuditRing`（modify/shortCircuit 决议审计，环形上限配置化）；`intercept.auditQuery` / `correlate.spansQuery` 两方法入站路由（权限位：`devtools:debug`）
- [x] Feature: 协议同步（M0 红线处置）——flux 仓库 `packages/nop-debugger/protocol/methods.schema.json` 增补 `intercept.auditQuery` / `correlate.spansQuery`（params/result schema），模块内协议快照同步 + 符合性用例覆盖两方法正反例；flux 仓库 roadmap 台账登记 schema sync-pending（前端 vitest 符合性用例更新归 flux 仓库后继 commit）
- [x] Proof: 端到端测试全链（见 Goals 末条）——attach → register → invoke → before/resolve 三分支 → after → span 事件 → audit/spans 查询断言
- [x] Proof: 审计环/spans 环溢出丢弃计数断言

Exit Criteria:

- [x] Phase 2 各 Feature 对应新增单测全绿
- [x] **端到端验证**：mock 客户端全链测试通过（attach → frame → resolve → result 断言 → span → audit 查询，规则 #22）
- [x] **接线验证**：`intercept.auditQuery`/`correlate.spansQuery` 经 WS handler 入站分发实测可达（规则 #23）
- [x] 协议红线：methods.schema 两端同步（flux 仓库 schema 文件实际变更 + 模块快照同步 + 符合性用例）；无静默跳过
- [x] `ai-dev/logs/` 当日条目已更新

### Phase 3 - Closure

Status: completed
Targets: plan、daily log

- [x] 全模块 `./mvnw test -pl nop-dev-tools/nop-devtools-gateway -am` 绿（42/42，closure audit 修缮后复跑）
- [x] 独立子 agent closure audit（逐条 Exit Criteria + Closure Gates 对 live 代码验证）并回写证据（见 Closure 段）

Exit Criteria:

- [x] Closure Gates 全勾选 + `check-plan-checklist.mjs --strict` exit 0

## Closure Gates

- [x] 行为/契约结果达成：装饰器 before/after 帧 + modify/shortCircuit + 审计环 + TraceCorrelator 端到端全链测试绿
- [x] 零监听者零开销快速路径有判别性测试
- [x] 协议红线处置完成：M0 methods.schema 两端同步（逐字节一致）+ 符合性用例（flux 侧 nop-debugger vitest 285/285；schema/fixture 变更于 flux 仓库独立 commit——audit A1 处置）
- [x] 无被静默降级的 in-scope defect / contract gap（宿主接线为显式 Non-Goal + successor 路径，非静默）
- [x] owner docs：`ai-dev/design/devtools-gateway-wi2-decisions.md` 已落档（D1–D8）
- [x] `./mvnw test -pl nop-dev-tools/nop-devtools-gateway -am` exit 0（42/42）
- [x] import 分组规范符合（io.nop.* → java.* → static，组间空行；audit A2 指出两文件顺序颠倒，已修缮并 lint gate 0 diagnostics 复跑确认——本模块无独立 checkstyle 执行面，仓库 checkstyle 面为 `-Pqa` profile 全仓工具，不纳入模块级 gate）
- [x] 独立子 agent closure audit 完成并回写 plan Closure 段证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2597-nop-devtools-gateway-wi2.md --strict` exit 0

## Deferred But Adjudicated

### 引擎异步编排 + 独立网关线程池（flux 设计 §11 偏差，M2 裁定）

- Classification: `optimization candidate`
- Why Not Blocking Closure: IServiceAction 同步契约下有界阻塞（默认 3000ms，命中注册表才发生）是当前引擎既有语义的保守延伸；异步编排需重造 pending/resolve 生命周期，独立成项不阻塞本 WI。
- Successor Required: yes
- Successor Path: 后继 plan（引擎异步编排改造，与纯 RPC 异步面织入合并评估）

### 按会话隔离的拦截注册表（N2 裁定）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 多会话并发调试是低频场景；全局注册表 + 最近会话单目标投递已满足 §10.2 协议语义。
- Successor Required: no
- Successor Path: 观察项，出现真实多会话冲突场景再立变更

### before 改参的会话级确认机制（M1 裁定，WI1 遗留项收束）

- Classification: `watch-only residual`
- Why Not Blocking Closure: before 维持全禁（更严格安全方向），确认机制无消费场景；若设计演进需要 before 改参，另立含 M0 schema 变更的独立计划。
- Successor Required: no
- Successor Path: 观察项

### BizModel/GraphQL 宿主接线

- Classification: `out-of-scope improvement`（显式 Non-Goal）
- Why Not Blocking Closure: 涉及 nop-biz `IActionDecoratorCollector` 注册体系与 graphql fetcher 装配（Protected Area 相邻，plan-first 区域），宿主装配形态需宿主集成 WI 独立评估；模块内端到端已证明装饰器链路连通。
- Successor Required: yes
- Successor Path: 宿主集成 WI（随 WI4 前端接入联调一并立 plan）

### 纯 RPC 异步面织入（IRpcServiceInterceptor）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: `onServiceBoundary` 同步阻塞语义在 CompletionStage 链不安全；异步编排改造独立成项。
- Successor Required: yes
- Successor Path: 后继 plan（引擎异步编排改造）

### interactionId 会话级显式映射

- Classification: `watch-only residual`
- Why Not Blocking Closure: traceId 默认语义满足 §10.3 关联键；显式映射待 WI4 前端接入实测后裁定协议位。
- Successor Required: no（随 WI4 裁定）
- Successor Path: flux 仓库 WI4 plan

## Closure

> Completed: 2026-11-28

Status Note: 本 plan 按.Execution Plan Phase 1–3 全部完成关闭；Phase 3 的 closure audit 修缮（A1–A5）后复跑验证全绿。原 Phase 3 标题"兼容层删除"经用户裁决 B 改述为永久白名单终态（见 Phase 3 注记），不构成未完成项。

Reviewer / Agent: 独立子 agent closure audit（对抗性全文审计，基线 commit 2eeb031da2；draft review 亦为独立子 agent iteration 1 rejected → 修订）

Evidence:
- Phase 1/2 Exit Criteria 逐条实证：`./mvnw test -pl nop-dev-tools/nop-devtools-gateway -am` 42/42 全绿（audit 实测 + 修缮后复跑）；
- `ai-dev/tools/run-java-lint.sh nop-dev-tools/nop-devtools-gateway` → "diagnostics: 0 in gate rules"（audit 实测 + A2 修缮后复跑）；
- 协议两端逐字节一致（audit diff 实测 IDENTICAL）+ flux 侧 `pnpm --filter @nop-chaos/nop-debugger test` 285/285（audit 实测）；
- 非 Goal 面零侵入：`git diff master..HEAD --stat` 仅 gateway 模块 + 3 文档（audit 核对）；
- 修缮记录：A1 flux 协议文件独立 commit、A2 import 归位、A3 javadoc 对齐、A4/A5 plan 措辞更正 + applyResolve 死代码移除。

- **独立 closure audit**（独立子 agent，commit 2eeb031da2 基线，2026-11-28）：**PASS**——Phase 1/2 全部 Exit Criteria 逐条实证（42/42 mvnw 实测绿；lint gate 0 diagnostics；协议两端逐字节一致 + flux 侧 285/285 实测绿；端到端经真实 DevToolsGatewayHandler 入站路由覆盖 #22/#23；非 Goal 面 git diff 核对零 protected-area 写入）。
- **Audit findings 处置**：A1 = flux 仓库协议文件/roadmap 勘误独立 path-scoped commit（本 closure 同步执行）；A2 = import 分组两文件已修缮复跑；A3 = argsSnapshotTarget javadoc 对齐实现；A4/A5 = plan 措辞更正（MultiServiceActionDecorator 路径描述、shortCircuit 端到端覆盖面）+ 死代码 applyResolve 移除；修缮后 42/42 复跑绿。
- **Verification**：`./mvnw test -pl nop-dev-tools/nop-devtools-gateway -am` exit 0（42 tests）；`run-java-lint.sh nop-dev-tools/nop-devtools-gateway` gate rules 0 diagnostics；flux 侧 `pnpm --filter @nop-chaos/nop-debugger test` 285/285。

## Draft Review Record

- dispatch review to 独立子 agent（对抗性 draft review，2026-11-28）
- iteration 1：**rejected**——B1（快照截断与 WI1 引擎"patch 即入参对象"契约互斥，无衔接机制）+ M1（WI1 defer 的"before 改参确认+审计"未显式裁定）+ M2（§11 异步编排偏差未裁定、timeoutMs 默认值未写）+ M3（非 Map result 的 modify 未裁定）+ N1（baseline patch 语义失真：仅根 Map 顶层 key）+ N2（多会话投递语义未裁定）+ N3（协议同步项类型应为 Feature 非 Fix）+ N5（checkstyle gate 无机械命令）。Baseline 技术事实全部核实无误；结构合规（#22/#23/#24/#25、Anti-Slacking、协议红线闭环）确认。
- 修订：B1 = 引擎增设双载荷重载（displayValue 快照 / patchTarget 真实对象，WI1 单载荷签名保留委托）；M1/M2/M3/N2 = 四项显式裁定落 Non-Goals/Goals/Deferred；N1 = baseline 改述；N3 = item 类型改 Feature；N5 = gate 改述为 closure audit 逐文件核验。Plan Status → active。
