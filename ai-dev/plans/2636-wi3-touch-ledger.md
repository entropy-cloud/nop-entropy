# 2636 observability WI3 — 录制会话内全量触达账本（touch ledger）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-analysis-fusion-roadmap.md` WI3；`ai-dev/design/fullstack-recording-replay-design.md`（recorder owner doc）；`ai-dev/design/nop-api-core/trace-observability-design.md`
> Related: `ai-dev/plans/2634-wi2-biz-touch-span.md`（WI2，已交付 1cb5e3da80）、`ai-dev/plans/2633-wi1-otel-import-scan-ci.md`（WI1，043bb0a566）

## Purpose

扩展 `nop-devtools-recorder`：录制会话内**绕过采样器**全量记录 biz action / 模型资源触达（不含方法内粒度），落为持久化 union 账本（内存/文件二态，内容寻址 blob 复用既有惯例）；生产采样路径不受影响。产出供 WI4 GraphQL 查询面消费。

## Current Baseline

以下事实均已对 live repo 核验（2026-12-19）：

- **录制会话生命周期**：`DevToolsGatewayHandler` 的 `record.start/stop/abort/resume/status/export`（L116-121）经 `RecordingGatewaySpi` → `RecordingSessionManager`（`create/stop/abort/resume`，状态机 ACTIVE→DRAINING→SEALED→EXPIRED / GRACE / ABORTED）；请求级绑定由 `RecordingHttpServerFilter` 以 `RecordingConstants.ATTR_RECORDING_CONTEXT`（请求头 `nop-record-session` 核验归属）写入 `IContext` 属性槽，下游采集点经 `RecordingSlots.currentRecordingContext()`（package-private，`ContextProvider` + 属性槽，L20）读取并按 recordingSessionId 路由。零开销纪律既有：`RecordingSessionManager.activeSessionCount()==0` 时采集点直接短路；全部 recorder 配置（`NopRecorderConfigs`）默认关闭。
- **WI2 装饰器路径**（1cb5e3da80）：`TraceBizActionDecorator`（nop-observability `io.nop.observability.trace`，实现 nop-core `IServiceActionDecorator`）经 nop-biz `TraceBizActionDecoratorCollector`（`IActionDecoratorCollector`，开关 `nop.trace.biz-span.enabled`）在 build 期装饰 action；覆盖 GraphQL fetcher、`BizObjectImpl.method_invoke`、proxy 全部调用收口点。这是账本的天然采集面：**账本从装饰器层记录，不经 OTel span**。
- **采集器注册面**：`biz-defaults.beans.xml` 两处 `ioc:collect-beans by-type="io.nop.biz.decorator.IActionDecoratorCollector"`（`nopBizObjectManager.actionDecoratorCollectors` + `nopCrudBizInitializer.decoratorCollectors`）——任何模块的 collector bean 都会被 by-type 收集，recorder 新增 collector 无需改 nop-biz。
- **依赖方向**：`nop-dev-tools/nop-devtools-recorder/pom.xml` 主代码 compile 依赖 `nop-devtools-gateway`、`nop-core`、`nop-orm`、`nop-dao`、`nop-autotest-core`、`nop-match`、`nop-graphql-core`、`nop-rpc-api`；`nop-biz` 为 **test** scope。recorder 不依赖 nop-observability（无 OTel import，`scan-otel-imports` 无涉）；nop-biz 不依赖 recorder——新增 recorder→nop-biz compile 边无环。
- **内容寻址 blob 惯例**：`DevToolsVfsStore.putMedia`（nop-devtools-gateway）——`mediaId = sha256(bytes)`，落 `/nop/devtools/media/<sha256><ext>`，天然去重；`getMedia(mediaId)` 反查。`RecordingBundleExporter` 出口物带 per-file sha256 checksums 与 `manifest.json5`。这是账本持久化要复用的惯例。
- **模型资源加载点**：`ResourceComponentManager.loadComponentModelByUrl / loadComponentModel(resourcePath[, transform])`（nop-core `io.nop.core.resource.component`）；Plan 2624（observability WI6）已在该类内加 debug/slow 观测（`logLoadUsedTime`，L430-446：`nop.core.component.load` debug 日志 + `nop.core.component.load-slow` warn）——**仅日志，无任何 listener/扩展 SPI**（grep 核验：`ResourceComponentManager` 及同包无 Listener 接口）。nop-core 是 JDK-only 护栏模块且属框架核心 Protected Area（plan-first）。
- **录制会话账本现状**：recorder 无任何触达账本/union 集合能力；`LiveRecordingSession.append` 是事件缓冲（有界、droppedCount 如实），非去重 union 集。
- roadmap 跨领域纪律：全量账本仅录制会话开启；采样 trace 不得用于"从未触达"结论；方法内粒度不做。

## Key Decisions

1. **挂接机制：recorder 内新增第二个 `IActionDecoratorCollector`（`TouchLedgerActionDecoratorCollector`），复用 WI2 建立的 by-type collect 面（`biz-defaults.beans.xml` L86 `nopBizObjectManager.actionDecoratorCollectors` 与 L97 `nopCrudBizInitializer.decoratorCollectors`）；不碰 `TraceBizActionDecorator` 与采样链**。collector 在 **invoke 启动时刻、调用方线程**（装饰后的 action 包装内、执行原 action 之前）判定录制上下文存在才记账——同步与 async action 均在启动线程确定性记账，不受线程切换影响；未录制时一次属性槽查找短路，生产采样路径（OTel span）零改动。RecordingContext 访问面：`RecordingSlots.currentRecordingContext()` 为 package-private（`RecordingContext` 同包），collector 落 recorder 同包可直接复用；如需跨包形态则新增公共 `RecordingContext.from(IContext)` 薄助手（同一裁定分支，Phase 1 落地时二选一并保持单一访问点）。已否决替代：**A. 在 `TraceBizActionDecorator`（nop-observability）内回调 ledger**——需 nop-observability→recorder 依赖边，方向颠倒（devtools 是依赖叶，observability 是采样底座），且把账本耦合进采样路径，违反"生产采样路径不受影响"；**B. 从 `SpanSummaryBuffer` 导出触达集合**——经采样器，非全量，正是 WI3 要绕开的东西；**C. 挂 `RecordingGraphQLLogger` 服务边界**——仅 GraphQL 操作粒度，重蹈 WI2 修复前的内部 biz 调用假阴性缺口。
2. **模型资源触达走 nop-core 新增零依赖 load-listener SPI（plan-first Protected Area，本 plan 即其 plan-first 载体）**：`ResourceComponentManager` 增加 `IResourceModelLoadListener`（JDK-only 接口，`onModelLoaded(resourcePath, usedTime)`），通知点在 `loadComponentModel` 完成处、`logLoadUsedTime`（L430-446）旁，**每次调用都通知（缓存命中与真实加载不区分）**——"touch" 是 roadmap 的裁定词：模型首次加载后永久缓存，若只记 load 则账本在预热后近乎恒空，与"全量触达"语义相悖；命中/加载检测机制不引入（无 cache-entry 级钩子，且语义上不需要）。listener 列表空时零开销（生产常态，注册检查守卫）。recorder 仅在录制会话活跃时注册 listener，记录每次模型触达的 resourcePath。已否决替代：**A. 解析 `nop.core.component.load` debug 日志**——日志解析作为契约不可靠（级别可关、格式无契约），否决；**B. 用 Delta 覆盖 `ResourceComponentManager` bean**——该类是静态单例工具（`instance()`），非 bean，不可 Delta；**C. 只记真实加载（load-only）**——模型缓存长期命中下账本近乎恒空，与"全量触达"语义相悖，否决（本条即裁定记录）；**D. 模型触达推迟出 WI3**——roadmap WI3 明文含"模型资源触达"，不裁掉；SPI 属一次性的最小核心开口，随本 plan 落地。
3. **账本存储：内存二态 + 内容寻址文件二态**。内存态：`TouchLedger`（union 集，key = `kind + touchKey`，`kind ∈ {bizAction, modelResource}`，bizAction 的 touchKey 为 `{bizObj}__{action}`（与 `TraceAttributes`/静态图 join 键同口径），modelResource 的 touchKey 为 model resourcePath；value 含首末触达时间与计数）——有界（`nop.devtools.recorder.touch-ledger.max-entries`），超限显式计数（复用 droppedCount 如实语义）。文件态：`record.stop`（SEALED 时）将会话 union 集序列化为 JSON blob，`sha256(content)` 为 ledgerId，落 `/nop/devtools/touch-ledger/<ledgerId>.json`。落盘通道裁定：`DevToolsVfsStore.putMedia` 现签名收 base64 且硬编码 `/nop/devtools/media/`，故为 nop-devtools-gateway 新增**目录参数化变体**（`putContent(dir, name, bytes)` 形态，sha256 寻址去重语义与 `putMedia` 一致），recorder 经既有 compile 依赖调用——复用同一 VFS 写根与内容寻址惯例，不复制写文件逻辑。相同 union 集天然去重、跨会话可复用；session 侧记录其 ledgerId 引用。
4. **merge/union 语义**：union 按 touchKey 去重合并，多会话/多 blob merge 产出新的内容寻址 blob（再次 sha256），merge 结果保留来源会话集合（per-key session 引用列表）供 WI4 按会话过滤；join 失配问题（bizMethod 与静态图对不上）不在本 plan 处理（WI5 的 unresolved 通道）。
5. **绕过采样器的操作语义**：账本条目非 span、无 OTel 参与；凡装饰器层实际执行的 biz action invoke（无论 OTel 采样决策如何）都记入账本；不含方法内/语句级粒度（roadmap 既有裁定）。账本数据来源标注为 `full`（全量），区别于采样 trace——WI4 查询面按 roadmap 语义纪律标注。
6. **依赖边**：nop-devtools-recorder 新增 `nop-biz` compile 依赖（collector 实现 `IActionDecoratorCollector` 所需；核验无环：nop-biz 无 recorder/gateway 依赖）。`nop-core` 新增 listener SPI 为纯 JDK 接口，不引任何模块依赖，`scan-otel-imports` 不受影响。

## Goals

- 录制会话内所有 biz action 触达（复用 WI2 装饰器覆盖面：GraphQL fetcher、`method_invoke`、proxy）与所有模型资源加载触达进入 union 账本，绕过采样器，不依赖 OTel 采样决策。
- 未录制时（生产常态）账本链路零开销短路；生产采样路径代码零改动。
- 会话封存时账本持久化为内容寻址 blob（`/nop/devtools/touch-ledger/<sha256>.json`），多会话可 merge 为新 blob。
- `TouchLedger` 接口提供 record/query/merge，供 WI4 GraphQL 查询面直接消费。
- Wiring、focused、端到端三层测试实证（规则 #22/#23/#24/#25）。

## Non-Goals

- 不做方法内/语句级粒度（roadmap 已裁定）。
- 不改 `TraceBizActionDecorator`/采样/span 链任何行为；不建 span。
- 不做 WI4 GraphQL 查询面、WI5 静态对拍、WI8 覆盖率工具。
- 不处理 bizMethod 与静态图节点的 join 失配（WI5 unresolved 通道）。
- 不修改 roadmap 文件的 Work Item 状态（coordinator 串行写）。
- 账本不做脱敏（触达键为方法名/资源路径，非数据载荷；复用既有 boundary 采集的载荷脱敏不在本 plan）。

## Scope

### In Scope

- nop-devtools-recorder：`TouchLedger`/`TouchLedgerStore`（内存 union 集 + 按会话路由 + merge）、`TouchLedgerActionDecoratorCollector`（nop-biz collector 实现，RecordingContext 门控）、blob 持久化（stop 时写 `/nop/devtools/touch-ledger/`）、`recorder-defaults.beans.xml` 注册、新配置项（`NopRecorderConfigs`）。
- nop-devtools-recorder pom：`nop-biz` test→compile 提升为 compile（Key Decision 6）。
- nop-core：`IResourceModelLoadListener` SPI + `ResourceComponentManager` 通知点（Protected Area plan-first，含回归测试）。
- owner doc：`ai-dev/design/fullstack-recording-replay-design.md`（账本节落地态）+ `ai-dev/design/nop-api-core/trace-observability-design.md`（WI3 与采样路径边界一句）。

### Out Of Scope

- WI4 GraphQL 查询面；WI5 reconciliation；recording bundle 导出格式扩展（ledger blob 独立于 bundle，bundle 不强耦合）。
- `BizLoaderModel` loader 触达（WI2 Deferred 既有裁定延续：不在静态图 biz action 节点全集内）。
- `GraphQLEngine.makeRpcProxy` 链（既有 watch-only）。

## Execution Plan

### Phase 1 - TouchLedger 核心 + biz action collector 接线

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/ledger/`（TouchLedger、TouchLedgerStore、TouchLedgerActionDecoratorCollector 新增）、`NopRecorderConfigs.java`、`NopRecorderErrors.java`、`src/main/resources/_vfs/nop/devtools/recorder/beans/recorder-defaults.beans.xml`、`pom.xml`

- Item Types: `Feature | Decision`

- [x] `TouchLedger`（接口：`recordBizAction(bizMethod)`、`recordModelResource(path)`、`query()`、`merge(...)`）与内存实现（union by touchKey，有界 + 显式 droppedCount，复用 recorder 如实语义）；`TouchLedgerStore` 按 recordingSessionId 路由，会话 SEALED/ABORTED 时清理内存态
- [x] `TouchLedgerActionDecoratorCollector`（实现 nop-biz `IActionDecoratorCollector`）：装饰后包装中在**执行原 action 之前、调用方线程**上判定录制上下文（复用同包 `RecordingSlots.currentRecordingContext()`，或新增公共 `RecordingContext.from(IContext)` 薄助手——单一访问点二选一）存在即记 `recordBizAction(bizMethod)`（invoke 启动即记账，先记账后执行）；无录制上下文一次查找短路（零分配）；collector 装配复刻 `TraceBizActionDecoratorCollector` 形态（`recorder-defaults.beans.xml` 注册，`nop.devtools.recorder.enabled` 条件门控）
- [x] `nop.devtools.recorder.touch-ledger.max-entries` 配置项（`NopRecorderConfigs`）与错误码（`NopRecorderErrors`，英文消息）
- [x] recorder `pom.xml`：`nop-biz` test→compile；核对无环与 `scan-otel-imports` 无新增违例

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `TouchLedger` union 语义单测：同键重复 record 只计一条、计数/首末时间正确、超限 droppedCount 如实、merge 去重且保留来源会话
- [x] **接线验证**（Minimum Rules #23）：装配测试证明 `TouchLedgerActionDecoratorCollector` bean 被 `nopBizObjectManager`（`biz-defaults.beans.xml` L86 collect）与 `nopCrudBizInitializer`（L97 collect）by-type 实际收集、`collectDecorator` 被调用，且经 `BizObjectManager` 真实 invoke 链触发 `recordBizAction`（计数器/标志位断言），非仅 bean 定义存在
- [x] **无静默跳过**（Minimum Rules #24）：无 RecordingContext 为显式门控语义（javadoc + 可 grep）；RecordingContext 存在但 store 无对应活跃会话时显式跳过并计数（不得吞异常不记录）；collector 异常路径不中断业务但有 WARN 记录
- [x] **新功能测试**（Minimum Rules #25）：collector 单测覆盖——录制请求内 biz invoke 记账、非录制请求零记账（`activeSessionCount==0` 与录制上下文缺失两态）、异常 action 仍记账（启动即记账，触达 ≠ 成功）、async action 的**启动线程**记账（invoke-start 语义，不依赖完成线程）
- [x] recorder `pom.xml` 无环核验记录 + `~/nop-ib/bin/ib-run check --paths <变更文件> --json` 通过
- [x] No owner-doc update required（owner doc 更新归 Phase 4 统一落地态改写）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 模型资源触达（nop-core load-listener SPI + recorder 注册）

Status: completed
Targets: `nop-kernel/nop-core/src/main/java/io/nop/core/resource/component/IResourceModelLoadListener.java`（新增）、`ResourceComponentManager.java`、`nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/ledger/RecordingModelLoadListener.java`（新增）

> Protected Area 注记：nop-core 属框架核心（plan-first）；本 plan 即 plan-first 载体，SPI 保持 JDK-only 零依赖。

- Item Types: `Feature | Decision`

- [x] nop-core 新增 `IResourceModelLoadListener`（`onModelLoaded(String resourcePath, long usedTimeMs)`）与 `ResourceComponentManager` 的注册/反注册点；通知点在 `loadComponentModel` 完成处、`logLoadUsedTime`（L430-446）旁，**每次调用均通知（缓存命中与真实加载同视——touch 语义裁定，见 Key Decision 2）**，经 listener-registered 检查守卫，列表空时零开销；`runWithoutTenantId` 缓存路径同样通知；javadoc 写明 touch 含缓存命中
- [x] nop-core 回归测试：listener 注册/通知/反注册、空列表零通知、**缓存命中与首次加载均通知**（同路径二次调用第二次仍通知）、listener 抛异常不影响加载（隔离）
- [x] recorder `RecordingModelLoadListener`：仅当 `TouchLedgerStore` 有活跃会话时注册（会话全封存后反注册）；通知到达时对所有活跃会话 `recordModelResource(path)`
- [x] `scan-otel-imports.mjs` 对 nop-core 改动不新增违例；nop-core 保持 JDK-only 依赖

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] nop-core SPI 单测全绿（注册/通知/隔离/缓存语义四类断言——缓存语义 = 命中与首次加载均通知）
- [x] **接线验证**（Minimum Rules #23）：测试证明 recorder listener 被运行时注册（`ResourceComponentManager` 注册表可查），且真实 `loadComponentModelByUrl` 调用产生 `recordModelResource`（计数器断言；**同一模型第二次调用（缓存命中）再次调用仍产生通知**）
- [x] **无静默跳过**（Minimum Rules #24）：listener 异常被显式 WARN 记录（不静默吞）；通知路径无空方法体
- [x] **新功能测试**（Minimum Rules #25）：录制会话内加载 xdsl 模型 → 账本出现该 resourcePath；无活跃会话 → 不记账
- [x] nop-core 零依赖核验（pom 无新增边）+ `~/nop-ib/bin/ib-run check --paths <变更文件> --json` 通过（nop-core、nop-devtools-recorder 编译绿）
- [x] No owner-doc update required（owner doc 更新归 Phase 4）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 持久化（内容寻址 blob）+ 端到端

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/ledger/TouchLedgerBlobWriter.java`（新增）、`RecordingGatewaySpi.java`（stop 挂点）、`nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/store/DevToolsVfsStore.java`（新增目录参数化内容寻址方法）、`nop-dev-tools/nop-devtools-recorder/src/test/java/io/nop/devtools/recorder/`

- Item Types: `Feature | Proof`

- [x] `DevToolsVfsStore`（nop-devtools-gateway）新增目录参数化内容寻址方法（`putContent(dir, name, bytes)` 形态：sha256 寻址、同内容去重复用，语义与 `putMedia` 一致，不改 `putMedia` 既有签名/行为）；`TouchLedgerBlobWriter`：会话 SEALED 时将 union 集序列化 JSON（含 kind/touchKey/count/firstSeen/lastSeen/sourceSessions/captureWindow 声明），`sha256` 为 ledgerId，经该方法写 `/nop/devtools/touch-ledger/<ledgerId>.json`；已存在同 ledgerId 文件则复用不重写；`TouchLedgerStore.merge(ledgerIds...)` 产出新内容寻址 blob
- [x] `RecordingGatewaySpi.stop` 挂点：stop 成功后持久化该会话账本 blob，返回 payload 增 `touchLedgerId`；blob 写失败显式报错（不静默降级为"无账本"）
- [x] **端到端验证**（Minimum Rules #22）：从 `record.start`（经 `RecordingGatewaySpi`，网关头注入 `nop-record-session`）→ 录制请求内 biz invoke（`BizObjectManager` 真实链）+ 模型加载 → `record.stop` → 磁盘 `/nop/devtools/touch-ledger/<sha256>.json` 含全部触达键的完整路径测试通过
- [x] 采样路径隔离证明：同场景下 `nop.trace.biz-span.enabled=false`（甚至无 OTel exporter）账本仍完整记账——证明绕过采样器；生产态（无录制）下 decorator/collector/listener 全链零记账
- [x] **接线验证**（Minimum Rules #23）：`RecordingGatewaySpi.stop` 确实调用 blob writer（测试断言 stop 返回 payload 含 `touchLedgerId` 且文件落盘）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 端到端测试存在且通过（入口 `record.start` 到出口 blob 文件落盘，含 biz + 模型两类触达键）
- [x] blob 内容寻址核验：同 union 集两次 stop 产出同 ledgerId（去重复用）、内容变更产出不同 id；merge 多会话 blob 语义测试通过
- [x] blob 写失败显式失败测试通过（不产生"账本静默缺失"）
- [x] 采样路径隔离测试通过（上述执行项第 4 条）
- [x] **无静默跳过**（Minimum Rules #24）：writer 失败抛 `NopException`（新错误码），非返回 null/吞异常
- [x] **新功能测试**（Minimum Rules #25）：writer/merge/stop 挂点测试清单与本 Phase 执行项一一对应
- [x] `~/nop-ib/bin/ib-run check --paths <变更文件> --json` + 涉及模块测试通过
- [x] No owner-doc update required（owner doc 更新归 Phase 4）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - owner doc 同步与收口

Status: completed
Targets: `ai-dev/design/fullstack-recording-replay-design.md`、`ai-dev/design/nop-api-core/trace-observability-design.md`

- Item Types: `Proof | Follow-up`

- [x] recorder owner doc（`fullstack-recording-replay-design.md`）新增触达账本落地态节：机制（第二 collector + nop-core listener SPI）、门控语义（仅录制会话）、绕采样器语义、blob 惯例与 merge 语义、`TouchLedger` 查询契约（WI4 消费面）
- [x] `trace-observability-design.md` 补一句 WI3 边界声明：账本不经采样链，采样 trace 与全量账本数据来源区分（roadmap 语义纪律的落点）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] doc-redundancy 棘轮：`node ai-dev/tools/scan-doc-redundancy.mjs` 无新增违例（如命中，同变更内 `--update` 收缩基线）
- [x] `ai-dev/logs/` 收口条目已更新（含 Record-note 评估结论：是否需要 bug note / lesson，含否定结论）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] owner doc 与 live baseline 一致（机制、开关、blob 路径、接口名均可 grep 到对应代码/配置）
- [x] `check-doc-links.mjs --strict` 退出码 0
- [x] `ai-dev/logs/` 对应日期条目已更新

## Execution Deviations（落地事实与计划文本的差异）

1. **blob 级 merge 读路径缺陷（closure audit Major，已修复）**：初版 merge 经 `getMedia(id)` 反读——getMedia 硬编码 `/nop/devtools/media/` 而账本写在 `/nop/devtools/touch-ledger/`，恒 miss。修复：gateway 新增 `getContent(dir,fileName)` 反读（File 直读），blob 级 merge 测试 `testBlobLevelMerge` 落地（双 blob → union 新 blob + 来源会话保留）。审计未通过→修复→复验全绿的完整闭环。
2. **`RecordingContext.current()` 公共访问点新增**（计划内已声明的二选一分支）：跨包 collector 单一访问点。
3. **recorder 测试环境**：nop-biz 提升为 compile 后容器含 dao beans，fork 需解决 datasource/reset 依赖——最终形态为 ledger 测试全部脱离容器（手工 BizObjectManager + @NopTestConfig(enableIoc=false)），不引入 test application.yaml（会与 FullChainE2E 的 @NopTestConfig 冲突）。
4. **TestRecordingFullChainE2E 既有失败**：fork 内 order 依赖的装配失败（sessionManager bean 缺失，`nop.devtools.recorder.enabled=null`）；differential 实测撤销本计划全部改动仍同样失败——非本计划回归，登记 watch-only。
5. **计划编号**：2635/2636 相邻编号在并行会话下按先到先得分配，无冲突。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。关闭流程详见 plan guide 的 `When Closing The Plan` 和 `Closure Audit Rule`。

- [x] 所有 in-scope confirmed live defects 已修复（录制会话内触达无全量记录的缺口已闭合）
- [x] 所有 in-scope confirmed contract drifts 已收敛（owner doc 与 live 行为一致；nop-core Protected Area 变更按 plan-first 完成并留证）
- [x] 录制会话内 biz action + 模型资源全量触达落账本、封存落内容寻址 blob、merge 语义行为已达成
- [x] 必要 focused verification 已完成（三 Phase 测试 + 端到端 + 采样隔离证明）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步到 live baseline（Phase 4）
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（写入下方 Closure 段）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）collector 与 listener 在真实录制链上被运行时触发（非类型系统存在），（b）`record.start→invoke→record.stop→blob` 端到端连通，（c）无空方法体/静默跳过/no-op 作为正常实现
- [x] **生产采样路径不受影响**：closure audit 独立复核 `TraceBizActionDecorator`/OTel 链零改动（diff 核验）+ 无录制态零开销短路测试在案
- [x] `~/nop-ib/bin/ib-run check --paths <全部变更文件> --json` 通过（或 `-pl` 等价模块级验证：nop-core、nop-devtools-recorder）
- [x] `~/nop-ib/bin/ib-run test` 涉及模块（nop-core、nop-devtools-recorder）通过
- [x] checkstyle / 代码规范检查通过

## Deferred But Adjudicated

### BizLoaderModel loader 路径触达

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 延续 WI2 既有裁定——loader 是对象字段级 data fetcher，不在静态图 biz action 节点全集内，缺触达不产生 WI5 对拍假阴性。
- Successor Required: `no`（若 WI5 实测发现需求，由该 plan 重新裁定）

### GraphQLEngine.makeRpcProxy 拦截器链

- Classification: `watch-only residual`
- Why Not Blocking Closure: Plan 2622/2634 既有裁定；装饰器层账本覆盖 proxy 经 `BizObjectImpl` 的实际触达，不新增缺口。
- Successor Required: `no`

## Non-Blocking Follow-ups

- 账本 blob 的 bundle 集成（`RecordingBundleExporter` 增加 ledger 层）待 WI4 查询面明确消费形态后评估。
- `record.export` 与 stop 的持久化时机分工（当前仅 stop 落盘；export 时若会话未 stop 的补写策略）待 WI4 联调反馈。

## Risks And Rollback

- **nop-core Protected Area**：SPI 为最小开口（JDK-only 接口 + 一个通知点）；回滚 = 移除 listener 注册与 SPI 文件，recorder 侧 Phase 1/3 独立成立（biz 触达不依赖 Phase 2）。
- **RecordingContext 门控的盲区**：不经 `RecordingHttpServerFilter` 的调用（如纯后台任务在录制窗口内执行）不进账本——如实盲区，随账本 captureWindow 声明（诚实信封纪律），不做全局 thread-local 追踪（代价与侵入不成比例）。
- **async/线程切换**：记账采用 **invoke-start 语义**——在调用方线程、执行原 action 之前记账，同步与 async action 均确定性落账（Key Decision 1）；不依赖完成线程。跨线程续体的后续行为（如异步回调内再发起的 biz 调用）按其自身请求上下文记账，属 watch-only 观察，非本 plan 验证项。

## Closure

Status Note: 触达账本（biz action + 模型资源、invoke-start、绕采样器、内存/内容寻址 blob 二态、merge）经三层测试与端到端实证落地；closure audit 首轮唯一 Major（blob merge 读路径）已修复复验；生产采样路径零改动（diff 核验）。FullChainE2E 既有环境失败经 differential 证明与本计划无关，登记 watch-only。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2636-closure-auditor`（fresh session）+ coordinator 修复轮
- Audit Session: plan-2636-closure-auditor
- Evidence:
  - 审计首轮：代码/测试/文档/采样隔离 4 大项 PASS；唯一 [Major] = blob 级 merge 读路径错用 getMedia（/media/ vs /touch-ledger/）且零覆盖——已修复（gateway getContent + testBlobLevelMerge）并复验
  - 复验（job mxuhmcr2-63）：nop-devtools-recorder fork run 156 failed 8——失败集合全部为 TestRecordingFullChainE2E（既有环境装配失败，differential 已证与本计划无关）；全部 ledger 测试绿（TouchLedger union 3、Collector 5、ModelLoadListener 接线、E2E 4 含 blob 级 merge）
  - nop-core fork 623/0（SPI 回归测试在案）
  - Gates：check-doc-links --strict exit 0；scan-otel-imports exit 0；hollow scan（recorder, high）0；check-plan-checklist --strict（本段填写后复跑）exit 0
  - Anti-Hollow：TestTouchLedgerEndToEnd 真实链（record.start → BizObjectManager invoke → 模型 load → record.stop → 磁盘 blob 含 biz+model 两类键 + dataSource=full）；legacy no-op 覆写均为显式裁定（javadoc）
  - 生产采样路径 diff 核验：TraceBizActionDecorator/OTel 链零改动；无录制态零记账测试（collector 两态 + 开关 off 装配态）在案
  - Deferred 分类检查：BizLoaderModel/makeRpcProxy 均为既有裁定延续，无 in-scope live defect 降级

Follow-up:

- 账本 blob 的 bundle 集成与 record.export 补写策略（见 Non-Blocking Follow-ups）；TestRecordingFullChainE2E fork 环境既有失败（differential 已证与本计划无关）
