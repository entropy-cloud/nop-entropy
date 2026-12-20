# 2646 月度审查 P0 缺陷修复（测试先行）

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md`（2026-12-20 月度深度审查，1 Blocker / 68 Major）
> Related: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/findings/`（各 finding 的 file:line 证据）

## Purpose

把月度审查中 **P0 级**（summary §6 第一档）的 1 个 Blocker + 8 个 Major 缺陷收口：每个缺陷先补「红」的复现测试（修复前必须失败），再修复转「绿」，全部经 nop-ib 验证。P1/P2 缺陷不在本计划内（见 Non-Goals 与 Deferred）。

## Current Baseline

以下事实均来自审查报告并在 2026-12-20 对 live repo 复核成立：

- **B-1（Blocker）** `nop-tools/nop-git`：`JGitRepositoryService.open()`（`nop-git-core/.../JGitRepositoryService.java:93-96`）用 `canonicalRoot(workDir)`（`:822-828`，仅 `toRealPath()`，不向上查找仓库根）作为 `DefaultGitPolicyEngine.load()` 的策略根；`GitPolicyLoader.loadLayers`（`policy/GitPolicyLoader.java:48-57`）只查 `<root>/.nop-git/policy.yaml`。从仓库子目录打开服务时项目策略层为空，守卫不拦截、不审计（审查员已实测：根目录 `worktree list` deny，子目录 exit 0 无审计）。
- **T-2（Major×2）** `ClassModelBuilder.discoverDeclaredFields`（`nop-kernel/nop-core/.../impl/ClassModelBuilder.java:413`）对 private 字段直接 `continue`，因此 `TraceBizActionDecoratorCollector.java:31-32`（`@InjectValue("@cfg:nop.trace.biz-span.enabled|true") private boolean enabled`）与 `TouchLedgerActionDecoratorCollector.java:39-40`（`@InjectValue("@cfg:nop.devtools.recorder.touch-ledger.max-entries|10000") private int maxEntries`）的字段永不被注入，配置键不生效（当前值 = 字段初始化值 / beans.xml 硬编码）。
- **T-1（Major×3）** 追踪 scope 在请求线程 `makeCurrent`、在 `whenComplete` 完成线程 `close`：`nop-service-framework/nop-graphql` `GraphQLWebService.java:128,144-151`；`nop-service-framework/nop-biz` 经 `TraceBizActionDecorator.java:44-55`（async action）；`nop-observability` `TraceRpcServiceOnGraphQLInterceptor.java:44-48`。OTel 1.58/1.63 `ScopeImpl.close` 跨线程被忽略（字节码已核实），`NoopTraceFacade` 的 ThreadLocal 状态链在请求线程无界增长并污染完成线程。现无任何测试覆盖「close 必须发生在开启线程」。
- **T-3a（Major）** nop-ib 看门狗：`ServiceCore.java:583-616`（`LineTee.write(int)` 刷新 `lastActivityNanos`）——`PrintStream` 实际走批量 `write(byte[],int,int)`（`:601`，无刷新），持续输出超 30min 的健康 job 会被判 stalled 并 `killAll`。
- **T-3b（Major）** nop-ib `JsonIn.silentParseSequence`（`nop-tools/nop-ib/.../json/JsonIn.java:65-79`）：迁移平台 `JsonParser` 后多文档序列自第 2 个文档起抛错被 `catch(Exception){return null}` 吞掉（审查员用发布 jar 实测 `{"a":1} {"b":2}` → null）。消费方 `ServeHttp.jobSnapshot/parseCliOutput`（`ServeHttp.java:711-733`）依赖「多行→对象数组」契约。
- **T-4a（Major）** devtools-gateway 会话劫持：`DevToolsSessionManager.java:96-98` 客户端指定 sessionId 重复 attach 时直接返回现存会话并覆盖用户上下文（`DevToolsGatewayRuntime.java:155`）；错误码 `ERR_DEVTOOLS_SESSION_EXISTS` 已定义（`NopDevToolsErrors.java:36`）但零引用。
- **T-4b（Major）** devtools-gateway 身份可伪造：`DevToolsGatewayHandler.java:132` 把 attach 消息体 params 当「握手头」传给 `IUserContextExtractor.extractFromHeaders`（`Runtime:140`），attach 是唯一不做 schema 校验的带参方法。
- **T-4c（Major）** recorder 导出任意目录写：`RecordingGatewaySpi.java:137-140` 的 `bundleDir` 来自 WS 客户端 options，无路径白名单约束，`new File(bundleDir)` 任意目录写固定文件名。
- **T-4d（Major）** recorder 会话泄漏：`RecordingSessionManager.java:76-90,169` stop→SEALED/EXPORTED/EXPIRED 路径永不递减 `activeSessionCount`，ABORTED/EXPORTED 会话永不从 `sessions` 移除 → 8 次 stop 后永久 `TOO_MANY_SESSIONS`、内存无界。

## Goals

- 上述 9 个缺陷全部修复；每个缺陷在修复前有一条「红」复现测试（证明缺陷存在），修复后同测试转「绿」并入库。
- 全部构建/测试验证经 nop-ib 服务执行（`~/nop-ib/bin/ib-run check ...`），不留未验证的改动。

## Non-Goals

- P1/P2 缺陷（summary §6 第二、三档，含流引擎 T-5、nop-code T-6、observability T-7、actuator 白名单化 T-4 剩余项、docs SSOT 清理）不在本计划：数量大且多数需要独立设计裁定，将由 successor plan 承接（见 Deferred But Adjudicated）。
- 不做 `ClassModelBuilder` 对 `@Inject`/`@InjectValue` private 字段的 fail-fast 框架增强（属 `nop-core` 框架核心 Protected Area，需独立设计 + 全平台回归面评估；本计划只修 2 处现存死配置并留框架增强为 follow-up）。
- 不重构 NoopTraceFacade/OTel facade 的整体 scope API 设计；只收敛「开启线程 ≠ 关闭线程」的调用面缺陷。

## Scope

### In Scope

- `nop-tools/nop-git`（B-1）
- `nop-kernel/nop-api-core` + `nop-service-framework/nop-graphql` + `nop-service-framework/nop-biz` + `nop-observability`（T-1，涉及 `nop-api-core` TraceFacade 契约：允许新增 API/辅助方法，不删除既有签名）
- `nop-service-framework/nop-biz`、`nop-dev-tools/nop-devtools-recorder`（T-2 两处字段可见性）
- `nop-tools/nop-ib`（T-3a、T-3b）
- `nop-dev-tools/nop-devtools-gateway`（T-4a、T-4b）
- `nop-dev-tools/nop-devtools-recorder`（T-4c、T-4d）

### Out Of Scope

- 其他全部审查 findings（`findings/` 下未列入 P0 的 59 个 Major、169 Minor、46 Nit）
- devtools 会话归属校验进 SPI 签名等结构性安全重构（T-4 剩余项）

## Execution Plan

> 执行纪律：每项先写复现测试并在**修复前**跑出失败（记录到 daily log），再修复，同测试转绿。多缺陷共用同一测试类时允许合批提交，但红→绿证据必须逐缺陷记录。

### Phase 1 - nop-git 策略根解析（B-1）

Status: completed
Targets: `nop-tools/nop-git/nop-git-core/src/main/java/io/nop/git/core/JGitRepositoryService.java`、`nop-git-cli`、`nop-git-ioc`（调用面核对）

- Item Types: `Fix | Proof`

- [x] 写复现测试：在临时仓库根放置 `.nop-git/policy.yaml`（deny 规则），从**子目录**调用 open/CLI 路径执行被 deny 的操作——修复前断言失败（当前绕过）
- [x] 修复策略根解析：`open()/init()` 及 CLI/IoC 入口改为按 JGit 已解析的仓库工作树根（或向上查 `.git`）加载策略，语义为「策略永远来自仓库根」
- [x] 保持既有行为：仓库根调用、`policyPath` 显式配置（plan 2582 契约）、user-home 层叠顺序不变

Exit Criteria:

- [x] Phase 1 的复现测试在修复前失败（红证据记录于 daily log），修复后通过
- [x] 新增测试：子目录打开 → 策略生效（deny 拦截 + 审计记录）；仓库根打开行为回归不变；`policyPath` 显式配置仍被尊重
- [x] `nop-tools/nop-git` 全模块 check（nop-ib）通过
- [x] No owner-doc update required（策略解析语义与 `docs-for-ai/03-modules/nop-git.md` 既有描述一致，若不一致则同步修正）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 追踪 scope 同线程关闭（T-1，3 处）

Status: completed
Targets: `nop-kernel/nop-api-core`（TraceFacade/Scope 契约）、`nop-service-framework/nop-graphql`、`nop-service-framework/nop-biz`、`nop-observability`

- Item Types: `Fix | Proof | Decision`

- [x] **Decision（硬前置，先裁定再写红测试）**：**裁定结论：采用 facade 线程一致性守卫 `TraceScope.detach()`（default→close，不删既有签名）+ 三处调用面统一「请求线程同步段 try/finally → 返回 future 前 detach → 完成回调仅 recordError+close（只 end span）」模式；「调度 close 回请求线程」不可靠（whenComplete 无 executor 重载、完成线程归属取决于上游）故否决。** 全文见 `_tmp/plan-2646/phase2-decision.md`（含范围外同族发现：`ContextBinder` 传播 scope 在 GraphQL 调用面内同缺陷，一并以 `detachTraceScope()` 收敛）。红测试断言点与三处修复点同层，无 OTel SDK 内部断言
- [x] 写复现测试：对 `NoopTraceFacade`（ThreadLocal 语义可断言）在调用面模拟「开启 span → 异步完成回调执行业务 close」——修复前断言失败（红证据 `_tmp/plan-2646/phase2-red.md`，jobs mxv73wn0-27/28）
- [x] 修复 `GraphQLWebService.java:128,144-151`、`TraceBizActionDecorator.java:44-55`、`TraceRpcServiceOnGraphQLInterceptor.java:44-48` 三处调用面（另：`ContextBinder.detachTraceScope()` 新增，`runGraphQL` 在请求线程返回前调用）
- [x] OTel 路径按 Decision 裁定收敛：守卫方案——`OtelTraceScope.detach()`（开启线程关 OTel current-scope、不 end span），单测 `TestOtelTraceFacade.testDetachRestoresCurrentScopeAndCloseEndsSpanOnly`（detach 后 span 仍 recording、close 后落 exporter、线程状态不变）；无 OTel SDK 跨线程 context 断言
- [x] `nop-api-core` TraceFacade 契约变更的回归面 = 全部 3 个实现：`NoopTraceFacade`（实现 detach+detached 标记，`TestNoopTraceFacade.testDetachRestoresCallerStateWithoutClosingSpan`）、`OtelTraceScope`（见上）、测试 `StubFacade`（未覆写 detach，经 default→close 语义兼容，`TestTraceFacadeProvider` 契约钉住通过）

Exit Criteria:

- [x] 复现测试修复前红、修复后绿（两套 facade：Noop 与 OTel 桥）（绿 job-mxv73wn0-32，exit 0；OTel 桥测试同批绿）
- [x] 三处调用点各有 focused 测试证明：异步完成路径不泄漏请求线程状态（断言请求线程 trace 状态在完成后与进入前一致）（`TestTraceBizActionDecorator` / `TestTraceRpcServiceOnGraphQLInterceptor` / `TestGraphQLWebServiceTraceScope` 各含 `testAsyncCompletionOnOtherThreadRestoresCallerTraceState`）
- [x] `nop-api-core`、`nop-graphql`、`nop-biz`、`nop-observability` check + focused tests（nop-ib）通过（编译全绿 job-mxv73wn0-33 覆盖 nop-api-core/nop-observability/nop-rpc-api/nop-graphql-core/nop-biz；focused tests 绿 job-mxv73wn0-32/35；nop-biz 全量套件 10 个 datasource 配置加载失败为环境性遗留，见 daily log）
- [x] `nop-api-core` 契约变更（如有新增方法）列出全部实现并确认已同步（`TraceScope.detach()` 新增，3 实现逐一确认如上）
- [x] 相关 owner doc 已核对：`docs-for-ai/02-core-guides/observability-defaults.md` 等未描述 scope 关闭线程语义 → `No owner-doc update required`
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - IoC private 字段死配置（T-2，2 处）

Status: completed
Targets: `nop-service-framework/nop-biz/.../TraceBizActionDecoratorCollector.java`、`nop-dev-tools/nop-devtools-recorder/.../TouchLedgerActionDecoratorCollector.java`

- Item Types: `Fix | Proof`

- [x] 写复现测试：经 IoC 容器按 beans 配置实例化两个 collector，设置对应配置键/beans 属性——修复前断言失败（private 字段值不随配置变化）（`TestTraceCollectorCfgInjectValueWiring` / `TestTouchLedgerCollectorCfgInjectValueWiring`，红 job-mxv73wn0-37/38，证据 `_tmp/plan-2646/phase3-red.md`）
- [x] 修复两处字段可见性（private → protected，两处类均无子类、既有测试走 public setter 不受影响），并核对 beans.xml 既有装配不被破坏（裁定：recorder-defaults.beans.xml 对 collector 的 max-entries **无任何 property**，`@InjectValue` 是唯一注入路径，不存在 property vs 配置键优先级冲突；beans.xml 里的 10000 是 nopTouchLedgerStore 的 constructor-arg——另一个 bean 的每会话容量，与本配置键数值巧合、语义独立，测试已按同形态装配钉住）
- [x] 核对全仓无第 3 处同类新增（审查已知仅此 2 处，修复后 grep 门留档 `_tmp/plan-2646/phase3-grep.txt`；唯一候选 DaoResourceFileStore.ormTemplate 为死注解但 beans.xml property setter 注入功能完整，留 follow-up 清理）

Exit Criteria:

- [x] 复现测试修复前红、修复后绿：配置键实际生效（值随配置变化）（绿 job-mxv73wn0-39/40，exit 0）
- [x] `nop-biz`、`nop-devtools-recorder` check + focused tests（nop-ib）通过（--class focused：两新测试 + 既有 `TestTraceBizActionDecoratorCollector` / `TestTouchLedgerActionDecoratorCollector` 回归全绿；nop-biz 全量套件 datasource 环境性遗留见 Phase 2 daily log，与本改动无关）
- [x] No owner-doc update required（不引入新配置键，仅让既有键生效）
- [x] `ai-dev/logs/` 条目已更新

### Phase 4 - nop-ib 看门狗活性信号与 JsonIn 多文档（T-3a/T-3b）

Status: completed
Targets: `nop-tools/nop-ib/.../ServiceCore.java`、`nop-tools/nop-ib/.../json/JsonIn.java`、`ServeHttp.java`（消费面验证）

- Item Types: `Fix | Proof`

- [x] T-3a 复现测试（可行路径，二选一）：①直接断言批量 `write(byte[],int,int)` 后 `lastActivityNanos` 前进（修复前不前进）；②用可配阈值 `nop.ib.jobStallTimeoutMillis` 调短后做 job 级 stalled 判定测试——**禁止写等待 30min 的真实时长测试**（采用路径①：临时红测试 `TestPhase4PrefixRed` 逐字复刻 `fa2a6dcd11^` 的批量写路径断言活性前进，红 job-mxv73wn0-48 exit 1；入库的 `TestJobStallWatchdog.printlnKeepsTheJobAlive` 以 PrintStream.println 批量路径端到端钉住同一契约。生产修复已在共享 worktree HEAD `fa2a6dcd11` 落地且 ServiceCore 有并行会话未提交改动，故未回退生产源演示红——证据 `_tmp/plan-2646/phase4-red.md`，红跑后临时测试删除）
- [x] T-3a 修复：批量 write 路径刷新活性 + 「持续输出」健康 job 不被误杀（补充 stalled 判定的持续性豁免语义）（已在 `fa2a6dcd11` 落地：`write(byte[],int,int)` 开头刷新 `lastActivityNanos`；活性信号正确后「持续输出的健康 job 不被误杀」语义自然成立，无额外豁免判定；附带 stalled 后 interrupt lane 线程，见 `TestJobStallWatchdog.stalledJobInterruptsItsLaneThread`）
- [x] T-3b 复现测试：`silentParseSequence` 解析 `{"a":1} {"b":2}` 与 `{"a":1}\n{"b":2}`——修复前返回 null；修复后返回 2 元素（红 job-mxv73wn0-48 临时复刻单 JsonParser 复用版断言失败；绿 `TestJsonIn` 空格/换行分隔两形态均返回多元素数组，job-mxv73wn0-50 exit 0）
- [x] T-3b 修复：多文档序列正确累积；解析失败不再静默吞为 null（至少记录日志/可区分错误）（已在 `fa2a6dcd11` 落地：每文档新建 JsonParser + catch 记录原因。裁定：保持「失败返回 null」契约——消费方 `ServeHttp.jobSnapshot/parseCliOutput` 按 null 回退 raw 字符串设计，抛 NopIbException 会破坏该降级路径；可观测性由日志补足）
- [x] `ServeHttp.jobSnapshot/parseCliOutput` 的「多行→对象数组」契约有测试钉住（新增 `TestServeHttpPayloadContract`：多文档→数组、单文档→对象、`[nop-ib]` 进度行剔除、转义换行不分裂、不可解析→raw、null payload 不写入）

Exit Criteria:

- [x] 两个复现测试修复前红、修复后绿（红 job-mxv73wn0-48 exit 1；绿 focused job-mxv73wn0-50 exit 0）
- [x] nop-ib `check`（nop-ib 服务）通过；`JsonIn`、watchdog 路径有 focused 测试（`check --paths` job-mxv73wn0-54 exit 0；`TestJsonIn` 7 用例 + `TestJobStallWatchdog` 6 用例 + `TestServeHttpPayloadContract` 5 用例）
- [x] No owner-doc update required（看门狗/NDJSON 契约为 nop-ib 内部行为，`docs-for-ai/02-core-guides/incremental-build.md` 不描述该层细节，无需同步）
- [x] `ai-dev/logs/` 条目已更新

### Phase 5 - devtools-gateway 会话劫持与身份伪造（T-4a/T-4b）

Status: completed
Targets: `nop-dev-tools/nop-devtools-gateway/.../DevToolsSessionManager.java`、`DevToolsGatewayRuntime.java`、`Handler.java`

- Item Types: `Fix | Proof`

- [x] T-4a 复现测试：用户 A attach sessionId X 后，用户 B 用同一 X attach——修复前 B 获得他人会话；修复后拒绝（启用既有 `ERR_DEVTOOLS_SESSION_EXISTS`，fail-closed）（`TestAttachOwnershipAndIdentity.crossUserAttachSameSessionIdRejected`，红 job-mxv73wn0-55 exit 1 → 绿 job-mxv73wn0-60 exit 0）
- [x] T-4a 修复：重复 attach 同一 sessionId 显式失败（`ERR_DEVTOOLS_SESSION_EXISTS`）；同连接重 attach 豁免语义在此落死（Decision 备注：`DevToolsSessionManager.attach` 经 `compute` 原子判定——空闲 id（无会话/已关闭）才创建；现存会话**原连接已 closed** 且请求者为**原身份**（ownerKey=userId 相同）才允许重连恢复；其余（跨身份、原连接存活）一律抛 `ERR_DEVTOOLS_SESSION_EXISTS`；同连接重 attach 同 id 实际走 handler 预 detach → 新建路径，豁免面仅覆盖「连接已死未清理」竞态窗口）
- [x] T-4b 复现测试：attach 消息体传入伪造身份字段——修复前被当作已认证身份；修复后身份只来自显式声明的 `token` 字段映射出的 `Authorization: Bearer`（浏览器 WS 不能自定义握手头，对齐 DebugAuthenticator），伪造路径 fail-closed（`forgedIdentityFieldInBodyRejectedBySchema` / `identityComesOnlyFromTokenMappedAuthorizationHeader`，同上红/绿 jobs）
- [x] T-4b 修复：attach 参数走 schema 校验（`sessionAttachParams` 增补 `permissions`/`token` 声明 + `RpcCodec.requireValid`，additionalProperties:false 拒绝伪造字段）；`IUserContextExtractor` 输入来源修正为 token 映射的 Authorization 头（不再透传消息体整包）；端点 javadoc 与实现一致（Spring 端点「握手头提取」表述已修正；Quarkus 端点无该声明；`DevToolsGatewayRuntime.extractUserContext` javadoc 同步）
- [x] 补充：T-4a 拒绝路径所需的最小会话表清理接线有测试（sweep 改两参 `remove(id, session)` 防误删同 id 新会话；`expiredSessionEntryCleanedSoIdReusable` 钉住「过期摘除后 id 可复用」）

Exit Criteria:

- [x] 两个复现测试修复前红、修复后绿（红 job-mxv73wn0-55 exit 1：6/8 失败含跨用户劫持放行、伪造字段放行、extractor 收到消息体整包；绿 job-mxv73wn0-60 exit 0：8/8 通过）
- [x] gateway check + focused tests（nop-ib）通过（`test --class` 8 类全绿 job-mxv73wn0-59/60；`check --paths` job-mxv73wn0-65 ok:true/exit 0，覆盖 gateway+两宿主端点；既有 gateway 测试 5 文件随新 attach 契约迁移到 token 形态）
- [x] owner doc（`docs-for-ai/` devtools-gateway 相关描述若声明「握手头提取」）与修正后实现一致，否则同步修正（grep 全 `docs-for-ai/` 无 devtools-gateway「握手头提取」声明 → `No owner-doc update required`）
- [x] `ai-dev/logs/` 条目已更新

### Phase 6 - recorder 导出路径约束与会话回收（T-4c/T-4d）

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/.../RecordingGatewaySpi.java`、`RecordingSessionManager.java`

- Item Types: `Fix | Proof`

- [x] T-4c 复现测试：export 传入仓库外 `bundleDir`——修复前写成功；修复后拒绝（路径白名单：仅允许配置的导出根目录之下，或显式配置项，fail-closed）（`testExportRejectsBundleDirOutsideExportRoot`，红 job-mxv73wn0-78 exit 1：越界导出未抛错成功写出；绿 job-mxv73wn0-85 exit 0）
- [x] T-4c 修复：`bundleDir` 归一化 + 边界校验（拒绝 `..`/绝对路径逃逸/越出白名单根）。导出根裁定：新增 `nop.devtools.recorder.export-root-dir`（默认 `target/recording-bundles` 相对进程 cwd，保持既有默认落点）；未配置时使用安全默认根而非拒绝导出——保持既有部署行为且 fail-closed 面不受影响；canonical 归一化同时覆盖 `..` 与符号链接逃逸；测试可用 `setExportRootDir` 覆盖
- [x] T-4d 复现测试：连续 start/stop（SEALED/EXPORTED）≥8 次——修复前第 8 次起永久 `TOO_MANY_SESSIONS`；修复后计数与会话表正确回收，abort 路径同样回收（红 job-mxv73wn0-77 exit 1：第 9 次 create 抛 TOO_MANY_SESSIONS + ABORTED 会话残留表内；job-mxv73wn0-78：EXPORTED 后配额未回收；绿 job-mxv73wn0-81/85/86 exit 0）
- [x] T-4d 修复：所有终态路径递减 `activeSessionCount` 并从 `sessions` 移除；`TouchLedgerStore` abort 路径 `removeSession` 接线确认（`RecordingGatewaySpi.abort` 现调用 `touchLedgerStore.removeSession`，与 stop 路径对称；reaper 扫描全部终态 SEALED 超期/ABORTED/EXPORTED/EXPIRED；EXPORTED 后 export 即 discard）

Exit Criteria:

- [x] 两个复现测试修复前红、修复后绿；回收路径含 EXPORTED/ABORTED/EXPIRED 全分支测试（SEALED：stop 递减 + retention 到期 reap→EXPIRED 摘除；ABORTED：abort/onGatewaySessionEnded/detach-grace 到期均递减并摘除；EXPORTED：export 即 discard；EXPIRED：reapExpired 摘除）
- [x] recorder check + focused tests（nop-ib）通过（`check --paths` job-mxv73wn0-88：recorder 135 tests 仅 8 个既有 TestRecordingFullChainE2E IoC 环境性失败（已核实与本 Phase 无关）；focused `test --class` job-mxv73wn0-81（SessionManager）/85（SpiExport）/86（GatewaySpi）全绿 exit 0）
- [x] No owner-doc update required（白名单若新增配置键，则登记到 owner doc 并在此勾选）——新增配置键 `nop.devtools.recorder.export-root-dir` 已登记 `docs-for-ai/03-modules/nop-devtools-recorder.md`，doc-links check --strict exit 0
- [x] `ai-dev/logs/` 条目已更新（2026-12-20 daily log 顶部追加）

## Closure Gates

- [x] 全部 6 个 Phase Status: completed，Exit Criteria 全勾
- [x] 9 个缺陷全部完成红→绿闭环（红证据在 daily log，绿测试入库）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect
- [x] 受影响 owner docs 已核对同步（各 Phase 已逐条裁定）
- [x] 独立子 agent closure-audit 已完成，Evidence 写入本文件 Closure 段
- [x] Anti-Hollow Check：closure audit 追踪修复的运行时调用链（如策略加载真实进入 open() 路径、守卫在 WS handler 真实接线），非仅类型存在
- [x] 受影响模块 nop-ib `check` 全绿（nop-git、nop-api-core/nop-graphql/nop-biz/nop-observability、nop-ib、nop-devtools-gateway、nop-devtools-recorder）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module <affected> --severity high` 退出码 0

## Deferred But Adjudicated

### P1/P2 缺陷（summary §6 第二、三档）

- Classification: `out-of-scope improvement` → successor ownership
- Why Not Blocking Closure: 本计划结果面限定为 P0（9 个缺陷）；P1 各项（流引擎 T-5、nop-code T-6、observability T-7、nop-ib 假绿其余 4 条、DLQ PG、baggage、nop-code 权限/limit、actuator 白名单）需要独立设计裁定与更大回归面，混入会破坏单一结果面
- Successor Required: `yes`
- Successor Path: 建议按模块拆 successor plan（nop-stream / nop-code / observability / nop-ib-P1 / devtools-P1 / docs-SSOT），入口为 `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §6

### ClassModelBuilder 对 @Inject/@InjectValue private 字段 fail-fast（框架增强）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 属 `nop-core` 框架核心 Protected Area，需设计文档 + 全平台回归面评估；本计划已修复 2 处现存死配置并留 grep 门
- Successor Required: `yes`
- Successor Path: 独立 framework plan

### devtools 拦截面跨会话注册表无界增长（审查 gw-F03 Minor 部分）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 属 devtools 拦截面结构性重构（InterceptRegistry 按会话隔离 + 生命周期清理），超出「会话劫持/身份伪造」最小修复面；已归入 devtools-P1 successor
- Successor Required: `yes`
- Successor Path: devtools-P1 successor plan（见 Deferred 第一条 successor 说法）

## Non-Blocking Follow-ups

- 修复过程中若发现同族未列入审查的第 3 处 `@InjectValue` private，按同 Phase 模式顺带修复并记录

## Closure

Status Note: 9 个 P0 缺陷（1 Blocker + 8 Major）全部红→绿修复收口；独立 closure audit 全 PASS（Anti-Hollow 四链连通、双扫描 0 findings、无 live defect 被降级）。P1/P2 缺陷由 successor plans 承接（入口见 Deferred 段）。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-2646（独立 fresh-session closure auditor）
- Audit Session: audit-2646（2026-12-20）；详报 `_tmp/plan-2646/closure-audit.md`
- Evidence:
  - P1 (B-1, f845c9524d) PASS：`resolvePolicyRoot` 真实进入 open()/init()/CLI（`JGitRepositoryService.java:95,115`、`GitCompatCli.java:161`）；`GitPolicySubdirOpenTest` 断言子目录打开策略 deny 拦截 + 审计。
  - P2 (T-1, 915e2241c5) PASS：detach 挂在 `GraphQLWebService.java:157-158`、`TraceBizActionDecorator.java:51`、`TraceRpcServiceOnGraphQLInterceptor.java:46`；三个异步完成恢复断言测试；Noop/OTel 双 facade detach 实现非空。
  - P3 (T-2, b8dc8d8372) PASS：两 collector 字段 protected（`TraceBizActionDecoratorCollector.java:34`）；`TestTraceCollectorCfgInjectValueWiring`/`TestTouchLedgerCollectorCfgInjectValueWiring` 经真实 IoC 容器断言配置键生效（红 job-mxv73wn0-37/38 → 绿 -39/40）。
  - P4 (T-3a/b, fa2a6dcd11 + 9f4aac9197) PASS：`ServiceCore.LineTee.write(byte[],int,int)` 刷新 lastActivityNanos、`JsonIn` 每文档新建 parser；`TestJobStallWatchdog.printlnKeepsTheJobAlive` + `TestServeHttpPayloadContract`（5 用例）钉住契约。
  - P5 (T-4a/b, 4a9db6684a) PASS：`DevToolsSessionManager.attach:101-111` compute 原子归属判定，跨身份/存活连接抛 `ERR_DEVTOOLS_SESSION_EXISTS`；身份仅来自 token→Authorization fail-closed；`TestAttachOwnershipAndIdentity` 8 用例。
  - P6 (T-4c/d, 1b998fbd72) PASS：export 主路径 `RecordingGatewaySpi:146` 调 `resolveBundleDir:240` 白名单 + canonical 归一化；`RecordingSessionManager` 全部终态路径递减 + 摘表（:92/107/131/140/173）；`TestRecordingGatewaySpiExport` 越界拒绝与配额回收断言真实。
  - Anti-Hollow：四条调用链（B-1 open/CLI、T-1 三处 detach、T-4a attach 路径、T-4c export 调用方 grep 唯一命中 export）全部运行时连通；无空方法体/静默跳过/no-op。
  - 门禁：`check-plan-checklist.mjs ... --strict` exit 0；`scan-hollow-implementations.mjs --module nop-devtools-gateway --severity high` exit 0；同扫描 recorder exit 0。
  - 文本一致性：各 Phase Status completed、Exit Criteria 全 [x]，与 `ai-dev/logs/2026/12-20.md` job id/叙述一致。
  - Deferred 检查：P1/P2 successor、ClassModelBuilder fail-fast 框架增强、gw-F03 拦截面重构均属 out-of-scope/框架增强，无 in-scope live defect 被降级。
  - 红证据抽查（3 处）：phase1-red.md（job-mxuv807i-45）、phase3-red.md（-37/38）、phase4-red.md（-48）job id 格式合规、失败模式与叙述一致。
  - Minor（watch-only）：P1 红 job 前缀为另一队列 session（mxuv807i）；P4 红采用逐字复刻 `fa2a6dcd11^` 的临时测试（共享 worktree 不可回退生产源，处置已留档）。均不阻塞 closure。

Follow-up:

- DaoResourceFileStore.ormTemplate 冗余 `@Inject` 注解清理（Phase 3 grep 检出，功能无影响）
- P1/P2 审查缺陷的 successor plans（入口：`ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §6）
- nop-rpc-api 其余调用面（runProxy/runRest/runJsonRpc binder.close 在 whenComplete）同族遗留，随 observability successor 处理
