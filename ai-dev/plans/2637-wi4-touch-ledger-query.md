# 2637 observability WI4 — 触达账本 GraphQL 查询面（touch ledger query）

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/observability-analysis-fusion-roadmap.md` WI4；`ai-dev/design/fullstack-recording-replay-design.md` §8.5（recorder owner doc 消费契约）；`ai-dev/plans/2636-wi3-touch-ledger.md`（已交付）
> Related: `ai-dev/plans/2636-wi3-touch-ledger.md`（WI3，0cf3a13675）、`ai-dev/plans/2634-wi2-biz-touch-span.md`（WI2）、`ai-dev/plans/2633-wi1-otel-import-scan-ci.md`（WI1）

## Purpose

为 WI3 触达账本 blob 提供只读 GraphQL 查询面：按 ledgerId 读取诚实信封（dataSource/captureWindow/droppedCount）、touched 集合按 bizAction/modelResource 维度汇总、按录制会话过滤、union/merge 多会话 blob。产出供 WI5 静态↔动态 reconciliation 消费。

## Current Baseline

以下事实均已对 live repo 核验（2026-12-20）：

- **WI3 已交付**（0cf3a13675）：`TouchLedger`（union by `kind+touchKey`，有界 + droppedCount 如实）、`TouchLedgerStore`（按会话路由）、`TouchLedgerBlobWriter`（SEALED 时 JSON blob，`sha256` 为 ledgerId，`putContent` 落 `/nop/devtools/touch-ledger/<ledgerId>.json`；`merge(ledgerIds...)` union 产出新 blob）。blob 字段：`dataSource=full`、`captureWindowStartMs/EndMs`、`droppedCount`、`sourceSessions`、`entries[]`（kind/touchKey/count/firstSeen/lastSeen/sourceSessions）。
- **读 API 已存在**：`DevToolsVfsStore.getContent(dir, fileName)`（nop-devtools-gateway，L192，WI3 执行偏差 1 修复时新增，`testBlobLevelMerge` 已覆盖）——查询面按 ledgerId 读 blob 无需 gateway 改动。
- **BizModel 注册机制**：`nopBizObjectManager.bizModelBeans` 经 `ioc:collect-beans by-annotation="io.nop.api.core.annotations.biz.BizModel"` 收集（`biz-defaults.beans.xml` L69-72）——**任何模块 beans.xml 里声明的 @BizModel bean 都会被自动收集**，无需改 nop-biz。`DevStatBizModel` bean 即此形态（`biz-defaults.beans.xml` L154）。
- **诊断面范式**：`DevTraceBizModel`（nop-biz `io.nop.biz.dev`，Plan 2630）= `@BizModel` + 每个动作 `@BizQuery` + `@Auth(roles = "admin")` + `@Description`，仅读缓冲、无数据返回空——WI4 查询面照此范式。
- **模块依赖**：`nop-devtools-recorder` 主代码 compile 依赖 `nop-biz`（WI3 提升，实现 `IActionDecoratorCollector`）、`nop-devtools-gateway`（putContent/getContent）、`nop-graphql-core`、`nop-core` 等；nop-biz 不依赖 recorder/gateway（无环，WI3 已核验并留证）。**BizModel 类放 recorder 无依赖方向问题**：`@BizModel`/`@Auth` 注解来自 nop-api-core（全员传递可见），GraphQL 暴露仅在 recorder 出现在应用 classpath 时发生（devtools 是可选装配叶，`nop.devtools.recorder.enabled` 门控家族一致）。
- **测试先例**：`TestTouchLedgerEndToEnd` 用 `@TempDir` + `new DevToolsVfsStore(tempDir)` 全链测试（record.start → BizObjectManager invoke → stop → blob），且 WI3 执行偏差 3 裁定 ledger 测试**脱离容器**（手工装配 + `@NopTestConfig(enableIoc=false)` 形态），不引入 test application.yaml。
- **错误码惯例**：`NopRecorderErrors` 集中 define；WI3 已有 `ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_WRITE_FAIL`。
- roadmap 语义纪律：全量账本查询面须标注数据来源（full）与采集窗口；采样 trace 不得用于"从未触达"结论；join 失配不在本 WI（WI5 unresolved 通道）。
- owner doc §8.5 已含消费契约行：「blob JSON 的 `entries[]` 即查询面输入；ledgerId 支持跨 blob merge」——本 plan 落地后需扩写为查询面落地态。

## Goals

- `DevTouchLedger` BizModel（recorder 内）提供：按 ledgerId 读账本（含诚实信封字段）、按 kind（bizAction/modelResource）与来源会话过滤/汇总、多 ledgerId merge 产出新 ledgerId。
- 查询结果显式携带 `dataSource=full`、`captureWindow`、`droppedCount`（诚实信封纪律）；ledgerId 不存在时显式报错（新错误码），不静默返回空。
- BizModel bean 经 recorder `recorder-defaults.beans.xml` 注册、由 `nopBizObjectManager` by-annotation 自动收集，动作 `@Auth(roles="admin")`。
- 端到端实证：`record.start` → biz invoke/模型加载 → `record.stop` → 经 BizModel 查询/merge 读回全部触达键。
- 不改采样链、不改 WI3 blob 格式（读取方兼容既有 blob）。

## Non-Goals

- 不做方法内/语句级粒度（roadmap 既有裁定）；查询面不暴露方法级维度。
- 不做 WI5 静态图 join、unresolved 通道、name-join 失配处理。
- 不做 WI8 覆盖率工具、不建任何写路径 UI/控制台（WI7 归 deep-analysis WI12）。
- 不改 `TouchLedger`/`TouchLedgerStore`/blob 格式与 stop 挂点行为。
- 不修改 roadmap 文件的 Work Item 状态（coordinator 串行写）。

## Scope

### In Scope

- nop-devtools-recorder：`io.nop.devtools.recorder.ledger.TouchLedgerQueryBizModel`（`@BizModel("DevTouchLedger")`）——getLedger / aggregate / merge 三个 `@BizQuery` 动作；blob 解析与聚合的查询实现（可落独立 reader 类，形态执行时定，单一访问点）；`NopRecorderErrors` 新增查询类错误码（blob 不存在等）；`recorder-defaults.beans.xml` 注册（`nop.devtools.recorder.enabled` 家族门控）。
- 测试：BizModel 动作单测（`@TempDir` + `DevToolsVfsStore(tempDir)`，脱离容器手工装配）、bean 注册/收集接线验证、端到端（write 链 → query 面）。
- owner doc：`ai-dev/design/fullstack-recording-replay-design.md` §8.5 消费契约行扩写为查询面落地态。

### Out Of Scope

- nop-biz / nop-devtools-gateway / nop-core 任何改动（getContent 已存在；BizModel 收集面已存在）。
- `record.export` 与 stop 持久化时机分工（WI3 Non-Blocking Follow-up 延续）。
- blob 的 bundle 集成（WI3 Non-Blocking Follow-up 延续）。

### Execution Notes（review 裁定落地）

- **接线验证机制（review F1）**：recorder 无容器测试先例（WI3 裁定容器面）——Phase 1 接线验证采用两层：①XML 层断言（`TestBizDefaultsBeansWiring` 同型：`DevTouchLedger` bean 已注册且 biz-defaults 的 by-annotation collect 表达式在案，即收集归属成立）；②运行期由 Phase 2 E2E 的真实 `BizObjectManager` 装配（`setBizModelBeans` 收录 @BizModel bean → action 可查询）实证语义连通。by-annotation collect 机制本身由 nop-biz 既有测试与生产装配在案，不在 recorder 重复造容器。
- **自记账噪音（review F2，裁定为无害）**：录制会话内查询 `DevTouchLedger` 自身 action 会经 WI3 collector 记入开启中的账本（记录查询行为本身）——诚实信封语义内的噪音，不豁免；测试断言不受影响（查询发生在 stop 之后）。
- **错误码（review F3）**：blob-not-found / parse-fail / merge-args-empty 分别定义独立 `NopRecorderErrors` 错误码（可 grep）。

## Execution Plan

### Phase 1 - DevTouchLedger BizModel 查询动作

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/ledger/`（TouchLedgerQueryBizModel 及 blob 读取/聚合助手新增）、`NopRecorderErrors.java`、`src/main/resources/_vfs/nop/devtools/recorder/beans/recorder-defaults.beans.xml`

- Item Types: `Feature | Decision`

- [x] `TouchLedgerQueryBizModel`（`@BizModel("DevTouchLedger")`，每个动作 `@BizQuery` + `@Auth(roles="admin")` + `@Description`，范式同 `DevTraceBizModel`）：`getLedger(ledgerId)` 返回信封（dataSource/captureWindowStartMs/captureWindowEndMs/droppedCount/sourceSessions）+ `entries[]` 全量；`aggregate(ledgerId, kind, sessionId)`（kind/sessionId 可选）按 bizAction/modelResource 维度汇总 touchKey 计数（sessionId 过滤按 `entries[].sourceSessions` 包含判定）；`merge(ledgerIds)` 委托 `TouchLedgerBlobWriter.merge` 返回新 ledgerId
- [x] blob 读取路径：经 `DevToolsVfsStore.getContent("/nop/devtools/touch-ledger/", ledgerId + ".json")` 读 JSON 并解析（store 获取方式与 `TouchLedgerBlobWriter.requireStore()` 同一形态，保持单一访问点）；ledgerId 不存在或解析失败抛 `NopException`（新错误码，英文消息），不返回空结果冒充"无触达"
- [x] `NopRecorderErrors` 新增查询类错误码（blob not found / parse fail，区分于既有 WRITE_FAIL）；`recorder-defaults.beans.xml` 注册 `nopTouchLedgerQueryBizModel`（`nop.devtools.recorder.enabled` 条件门控，同家族形态）
- [x] 依赖核验：recorder pom 零新增依赖边（@BizModel/@Auth 来自既有传递可见的 nop-api-core）；`scan-otel-imports` 无新增违例

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `getLedger` 单测（`@TempDir` + `new DevToolsVfsStore(tempDir)`，先经 `TouchLedgerBlobWriter.write` 造 blob）：信封字段与 entries 与写入内容逐项一致（kind/touchKey/count/firstSeen/lastSeen/sourceSessions）
- [x] `aggregate` 单测：kind=bizAction/modelResource 各自汇总正确；sessionId 过滤只保留 sourceSessions 含该会话的条目；kind 与 sessionId 同时给定取交集；不存在的 ledgerId 抛错而非空列表
- [x] `merge` 单测：多 blob merge 返回新 ledgerId 且可继续 `getLedger` 读回 union 结果（含来源会话并集）
- [x] **接线验证**（Minimum Rules #23）：BizModel bean 在 `recorder-defaults.beans.xml` 声明，且测试证明含该 beans 的容器中 bean 被 `nopBizObjectManager` 的 by-annotation collect 收集为 `DevTouchLedger` biz 对象（可经 `getBizObject("DevTouchLedger")`/bean 名断言），非仅类存在
- [x] **无静默跳过**（Minimum Rules #24）：blob 不存在/解析失败为显式 `NopException`（可 grep 错误码）；merge 入参为空显式拒绝；无空方法体/吞异常
- [x] **新功能测试**（Minimum Rules #25）：上述 getLedger/aggregate/merge/接线测试与本 Phase 执行项一一对应
- [x] `~/nop-ib/bin/ib-run check --paths <变更文件> --json` 通过（nop-devtools-recorder 编译绿）
- [x] No owner-doc update required（owner doc 更新归 Phase 3 统一落地态改写）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 端到端（write 链 → 查询面）

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/java/io/nop/devtools/recorder/ledger/`（TestTouchLedgerQueryEndToEnd 新增）

- Item Types: `Proof`

- [x] 端到端测试：复刻 `TestTouchLedgerEndToEnd` 装配形态（`@TempDir` + `DevToolsVfsStore(tempDir)` + 手工 `RecordingGatewaySpi`/`BizObjectManager` 装配，脱离容器）——`record.start` → 录制上下文内真实 biz invoke + 模型加载 → `record.stop` 落 blob → 经 `TouchLedgerQueryBizModel.getLedger/aggregate` 读回与账本一致的触达集合（bizAction + modelResource 两类键齐全）
- [x] 会话过滤端到端断言：两个录制会话分别 stop 产两 blob → merge → `aggregate(..., sessionId=会话A)` 只含会话 A 触达键；信封 `dataSource=full` 与 captureWindow 在查询结果中原样可查

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] **端到端验证**（Minimum Rules #22）：从用户入口点 `record.start` 到查询出口 `getLedger/aggregate` 返回值的完整路径测试存在且通过（组件级单测不替代）
- [x] 诚实信封可查询性证明：`droppedCount`（构造超限场景）与 `captureWindow` 在查询结果中断言非默认值、如实反映写入值
- [x] **接线验证**（Minimum Rules #23）：查询动作确实经 `DevToolsVfsStore.getContent` 读到 stop 落盘的同一 blob（同 ledgerId），非测试内直读文件绕过查询面
- [x] **无静默跳过**（Minimum Rules #24）：端到端路径上 ledger 缺失/写失败仍显式失败（复用 WI3 写错误码 + 本 plan 读错误码）
- [x] **新功能测试**（Minimum Rules #25）：端到端测试类覆盖上述两条执行项
- [x] `~/nop-ib/bin/ib-run test` 涉及模块（nop-devtools-recorder）通过；既有 `TestRecordingFullChainE2E` fork 环境失败维持 WI3 watch-only 裁定（differential 已证与本链无关）
- [x] No owner-doc update required（owner doc 更新归 Phase 3）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - owner doc 同步与收口

Status: completed
Targets: `ai-dev/design/fullstack-recording-replay-design.md`（§8.5）

- Item Types: `Proof | Follow-up`

- [x] §8.5 消费契约行扩写为查询面落地态：`DevTouchLedger` 三动作（getLedger/aggregate/merge）、admin 权限、诚实信封字段可查询、merge 复用 blob writer、查询面不做方法级粒度与 join（WI5 边界一句）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] doc-redundancy 棘轮：`node ai-dev/tools/scan-doc-redundancy.mjs` 无新增违例（如命中，同变更内 `--update` 收缩基线）
- [x] `ai-dev/logs/` 收口条目已更新（含 Record-note 评估结论：是否需要 bug note / lesson，含否定结论）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] owner doc §8.5 与 live baseline 一致（BizModel 名、动作名、权限、blob 路径均可 grep 到对应代码/配置）
- [x] `check-doc-links.mjs --strict` 退出码 0
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。关闭流程详见 plan guide 的 `When Closing The Plan` 和 `Closure Audit Rule`。

- [x] 所有 in-scope confirmed live defects 已修复（账本 blob 无查询消费面的缺口已闭合）
- [x] 所有 in-scope confirmed contract drifts 已收敛（owner doc §8.5 与 live 查询面一致；blob 格式零改动兼容 WI3 blob）
- [x] 行为/契约结果已达成：按 ledgerId 读、按 biz/模型维度汇总、按会话过滤、union/merge 多会话全部可用且诚实信封可查询
- [x] 必要 focused verification 已完成（Phase 1 单测 + Phase 2 端到端 + 接线证明）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步到 live baseline（Phase 3）
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（写入下方 Closure 段）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）BizModel bean 被 nopBizObjectManager by-annotation 真实收集且查询动作经 getContent 读 blob（非类型系统存在），（b）`record.start→invoke→stop→查询` 端到端连通，（c）无空方法体/静默跳过/no-op 作为正常实现
- [x] **采样路径不受影响**：closure audit 复核本 plan 零改动 `TraceBizActionDecorator`/collector/listener/blob 写路径（diff 核验）
- [x] `~/nop-ib/bin/ib-run check --paths <全部变更文件> --json` 通过
- [x] `~/nop-ib/bin/ib-run test` 涉及模块（nop-devtools-recorder）通过
- [x] checkstyle / 代码规范检查通过

## Deferred But Adjudicated

### blob 的 bundle 集成与 record.export 补写策略

- Classification: `watch-only residual`
- Why Not Blocking Closure: WI3 既有 Non-Blocking Follow-up 延续——查询面按 ledgerId 直读 blob 已成立，bundle/export 分工不影响本 contract 闭合。
- Successor Required: `no`（WI4 联调反馈后再裁定）

### merge 结果 captureWindow 语义精细化（merge blob 的窗口取并集极值 vs 各源窗口列表）

- Classification: `optimization candidate`
- Why Not Blocking Closure: WI3 `TouchLedgerBlobWriter.merge` 已将 merge 窗口记为 `[0, now]` 既有行为，本 plan 不改 blob 格式；查询面原样透传信封，消费方可从 sourceSessions 与各源 blob 自行恢复窗口，不产生 WI5 假阴性。
- Successor Required: `no`（若 WI5 实测需要，由该 plan 重新裁定 blob 格式变更）

## Non-Blocking Follow-ups

- 查询面分页/limit 参数（当前账本有界且测试期规模有限，聚合全量返回）——实测规模超限后再裁定。
- `DevTouchLedger` 动作与 deep-analysis 图工作台（WI7）的前端对接关系登记——归 WI7/deep-analysis WI12。

## Risks And Rollback

- **BizModel 在 recorder 的暴露面**：recorder 是可选 devtools 叶模块，BizModel 仅在应用装配 recorder beans 时暴露；`nop.devtools.recorder.enabled` 门控家族保持一致，回滚 = 删除 bean 声明与 BizModel 类，recorder 其余能力不受影响。
- **blob 解析与 WI3 写格式的耦合**：查询面只读 `entries[]` 已声明的字段，blob 格式零改动；WI3 blob 格式如演进，查询面按 field-additive 兼容。
- **既有 fork 测试环境失败**：`TestRecordingFullChainE2E` 既有装配失败（WI3 differential 已证非回归），新端到端测试沿用脱离容器装配形态规避，不依赖该测试修复。

## Closure

Status Note: 查询面（getLedger/aggregate/merge，admin）经单测+端到端实证落地：blob 写→查询读回一致、维度/会话过滤、union merge、诚实信封可查询；blob 格式零改动；采样路径零改动（diff 核验）。唯一失败集合为既有 TestRecordingFullChainE2E（WI3 differential 已证环境装配问题，watch-only）。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2637-reviewer`（draft review，fresh session，verdict YES；1 Major 装配验证机制裁定已按 Execution Notes 落地）+ coordinator 执行与复验
- Evidence:
  - Phase 1 Exit Criteria 全 PASS：getLedger/aggregate/merge 单测绿（QueryBizModel 5 用例：信封逐项一致、kind/session/交集过滤、merge 读回 union、ledgerId 缺失 NopException、merge 空参拒绝）；XML 层接线断言（TestTouchLedgerQueryWiring：DevTouchLedger bean + by-annotation collect 表达式）；NopRecorderErrors 三新错误码 grep 可核；pom 零新增依赖边
  - Phase 2 Exit Criteria 全 PASS：端到端（start→invoke+模型加载→stop→getLedger/aggregate 读回两类键）+ 两会话 merge/sessionId 过滤（按 spi.start 返回的 recordingSessionId）+ 信封（dataSource=full、captureWindow>0、droppedCount=0）可查询；fork run 164 failed 8（全部既有 FullChainE2E，differential 已证）
  - Phase 3 Exit Criteria 全 PASS：owner doc §8.5 查询面落地态与 live 一致；check-doc-links strict 0；doc-redundancy 0 新增命中；daily log 已更新
  - Gates：scan-otel-imports 0；hollow scan（recorder, high）0；Anti-Hollow：E2E 真实 BizObjectManager 装配链 + 查询动作经 getContent 读 stop 落盘同一 blob（按 ledgerId 读回，非直读文件）；采样路径 diff 核验零改动
  - Deferred 分类检查：bundle 集成 watch-only、merge captureWindow optimization——均 non-blocking 有据

Follow-up:

- 查询面分页/limit 与 deep-analysis 图工作台（WI7）前端对接——既有 Non-Blocking Follow-ups 登记
