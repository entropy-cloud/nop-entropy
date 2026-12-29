# 2712 R1.3 按 traceId 还原 span 树（DevTrace.getTrace）

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R1.3；`ai-dev/design/nop-api-core/trace-observability-design.md` §8/§9（getTrace deferred 移交裁定）
> Related: `ai-dev/plans/2711-r11-real-http-biz-sql-trace.md`（completed，R1.1 前置已交付）

## Purpose

把 Plan 2630 Deferred 的 `getTrace(traceId)` 交付为可用的按 traceId 查询面：给定一个真实请求的 traceId，取回该 trace 的全部 span（含父子关系、耗时、错误与业务定位属性），无数据时明确显示不可用原因；为 R1.4「错误→trace」演练提供查询入口。

## Current Baseline

- **执行期发现的 live defect（Fix，归 Phase 2）**：`DevTraceBizModel` 全仓无 `<bean>` 注册（`biz-defaults.beans.xml` 仅注册 DevDoc/DevTool/DevStat；`ioc:collect-beans by-annotation="BizModel"` 只收集已注册 bean），Plan 2630 既有测试 `testDevTraceBizModelRegistered` 在容器中确定性失败（`unknown-bean-for-name: DevTrace`）——DevTrace 查询面自交付起即不可经容器访问。
- `DevTraceBizModel`（`nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevTraceBizModel.java`）现有 `errorStats` / `findTraces(errorCode, limit)` / `spanSummaries(limit)` 三查询（admin `@Auth`）；无按 traceId 的查询。
- `SpanSummaryBuffer`（`nop-observability/src/main/java/io/nop/observability/trace/SpanSummaryBuffer.java`）以 `SimpleSpanProcessor` 挂接 SDK（onEnd 同步入缓冲，无批处理延迟），但 `SpanSummary` 只存 name/durationMs/error/moduleId/bizMethod/startAt，**不含 traceId/spanId/parentSpanId**，无法还原树。
- `SpanData` 本身提供 `getTraceId/getSpanId/getParentSpanId` 及属性/状态，exporter 回调处可直接取到，不需要新采集通道。
- R1.1（Plan 2711，commit `dd8e9098a2`）已让真实 ERP HTTP 请求的 W3C trace 贯穿 HTTP→Biz→SQL，ERP proof 中存在父链完整的真实 span 导出——getTrace 的数据源已成立。
- `TraceIdIndexProvider.findByErrorCode` 返回含 traceId 的条目（`io.nop.api.core.errorstats.TraceIdIndexEntry`），与 getTrace 构成「错误反查→按 traceId 取树」链路。
- 设计裁定（trace-observability-design.md §8/§9）：自建缓冲只存摘要条目不复制全量 span 对象；内存上界 = 条目 × 容量；`getTrace` 由本 plan 交付，OTLP/外部后端长期分析仍归 WI15 部署面。

## Goals

- `SpanSummaryBuffer` 摘要条目扩展 traceId/spanId/parentSpanId（additive，不破坏既有 `spanSummaries` 输出字段）。
- `DevTraceBizModel.getTrace(traceId, limit)`：返回该 traceId 的 span 列表（含父子关系、耗时、错误、moduleId/bizObject/bizMethod 等业务属性）与结果状态；traceId 未命中时返回明确的不可用原因，不返回误导性的空成功。
- 文档化采样、保留窗口（环形覆盖）、无数据时的可观察结果；owner doc（trace-observability-design.md）与 roadmap R1.3 勾选同步。

## Non-Goals

- 不做长期 trace 存储/持久化、不接外部 APM 查询（WI15 部署面）。
- 不改采样策略、不改 OTel 门面/F-02 失败隔离契约。
- 不做独立 `slowSpans` 动作（Plan 2630 裁定：spanSummaries 客户端排序等价承载）。
- 不做 R1.4 演练（后续独立 plan）；不做分析控制台 UI（R5.1）。
- 不改 `nop-api-core` 公共 API 签名（`TraceIdIndexEntry` 等只读使用）。

## Scope

### In Scope

- `nop-observability`：`SpanSummaryBuffer` 条目字段扩展 + 按 traceId 查询 API。
- `nop-service-framework/nop-biz`：`DevTraceBizModel.getTrace` 查询动作。
- 测试：buffer 层单测扩展 + `DevTrace` 查询单测/端到端复用（参照 `TestDevTraceQuery` / `TestObservabilityE2E`）。
- 文档：trace-observability-design.md 查询面章节更新；roadmap R1.3 勾选与证据登记。

### Out Of Scope

- ERP/flux 前端任何改动（R1.2/R1.4 归属）。
- recorder 模块。

## Execution Plan

### Phase 1 - span 数据通道扩展（nop-observability）

Status: completed
Targets: `nop-observability/src/main/java/io/nop/observability/trace/SpanSummaryBuffer.java`、对应测试

- Item Types: `Feature`

- [x] `SpanSummary` 增加 traceId/spanId/parentSpanId 字段（构造器更新，既有字段与语义不变；spanSummaries 调用方兼容）。
- [x] 构造器兼容策略：保留旧 6 参构造器（委托新构造器，id 置空）并新增带 id 构造器；同步核对全部调用方（已知仅 `SpanSummaryBuffer.export()` 自身与 `nop-biz` 的 `TestDevTraceQuery`），保证跨模块编译不破。
- [x] `export()` 回调从 `SpanData` 填充三个 id 字段；parentSpanId 为空（根 span）时如实存空值。
- [x] `export()` 同步抽取 `bizObject` 属性键（R1.1 的 Biz span 已携带该属性，见 evidence `2026-12-29-r11-erp-http-proof/raw/erp-spans.log`），使 getTrace 输出含 bizObject/bizMethod/moduleId 业务定位属性。
- [x] 新增按 traceId 检索：`findByTraceId(String traceId, int limit)` 返回该 trace 的 span 条目（环形缓冲内有界遍历，按 startAt 升序），不引入第二份持久索引、不复制全量 span 对象。
- [x] 既有 `TestSpanSummaryBuffer` 扩展：id 字段填充正确、根 span 空 parent、环形覆盖后旧 trace 不可查。

Exit Criteria:

- [x] `SpanSummary` 含三个 id 字段且既有字段/getter 不变（additive）
- [x] `findByTraceId` 只返回匹配 traceId 的条目，顺序按 startAt 升序，limit 生效
- [x] 环形覆盖语义有测试：旧 trace 被覆盖后 `findByTraceId` 返回空
- [x] **无静默跳过**：不新增空方法/占位返回；本 Phase 无未实现分支
- [x] `nop-ib check`（nop-observability + 依赖方 nop-biz）退出码 0（observability focused rerun exit 0，40/40；nop-biz 编译随 Phase 2 一并验证）
- [x] No owner-doc update required（本 Phase 为内部缓冲扩展，文档统一在 Phase 3 更新）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - DevTrace.getTrace 查询动作（nop-biz）

Status: completed
Targets: `nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevTraceBizModel.java`、对应测试

- Item Types: `Feature`

- [x] 新增 `getTrace(traceId, limit)` 查询（admin `@Auth`，范式同既有三查询）：返回结构化结果——`found`、spans（含 parentSpanId 关系、durationMs、error、moduleId/bizObject/bizMethod 等业务属性）、`unavailableReason`（未命中/被覆盖/空 traceId 时给出原因）。
- [x] 返回类型用 `Map<String,Object>`/既有可序列化结构（范式同 errorStats），不引入需要新 GraphQL 类型注册的裸 POJO。
- [x] `Fix`：在 `biz-defaults.beans.xml` 注册 `nopDevTraceBizModel`（`<if-property name="nop.debug"/>`，范式同 DevDoc/DevTool 开发期诊断面）。
- [x] 更新 `DevTraceBizModel` 类 Javadoc：删除「getTrace 完整 span 树还原归 WI15 部署面（设计 §8 裁定）」的过时表述（与本次交付矛盾）。
- [x] traceId 参数为空/blank 时显式返回不可用原因，不当作普通未命中吞掉。
- [x] 扩展 `TestDevTraceQuery`（或新增 focused test）：真实 SDK span 流（参照 `TestObservabilityE2E` 的门面用法）→ buffer → getTrace 取回父子链完整（GraphQL/Biz/SQL 层级至少 3 层）、错误 span 标记正确、未知 traceId 的不可用原因正确。
- [x] `Fix`（执行期发现，见 Current Baseline）：修复 `TestObservabilityE2E` 4 个自 WI13 交付起即结构性不可满足的断言——(a) MyObject__get 无 SQL，jdbc.run 断言改用真实 `nopJdbcTemplate`；(b) `nop.rpc.invoke` 日志源 LogRpcServiceInterceptor 仅在 nop-rpc-cluster 注册（非本容器依赖），改为断言本容器装配的 TraceRpcServiceOnGraphQLInterceptor 边界 span；(c) 用例间门面注销后重新 init 真实门面。修复后 nop-biz 191/191 全绿，未删除/放宽任何能力断言。

Exit Criteria:

- [x] `getTrace` 对多层级 span 链返回全部 span 且 parentSpanId 可还原树（测试断言 ≥3 层链）
- [x] 未知/空 traceId 返回 `found=false` 且 `unavailableReason` 非空（测试断言）
- [x] **端到端验证**：从真实 SDK tracer 建 span（入口→Biz→SQL）到 `DevTrace.getTrace` 取回完整树的路径在测试中连通（Anti-Hollow）
- [x] **接线验证**：`getTrace` 运行时消费的是 `SpanSummaryBuffer.findByTraceId`（SimpleSpanProcessor onEnd 已入缓冲的数据），非旁路数据源（测试断言 + 代码追踪）
- [x] 无静默跳过：查询不 fallback 到时间窗口扫描或日志拼接
- [x] `nop-ib check`（nop-biz 及上游模块）退出码 0（job-188：nop-biz 191/191 全绿 exit 0；含修复后的 TestObservabilityE2E）
- [x] No owner-doc update required（同 Phase 1，Phase 3 统一）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 文档收口与证据

Status: completed
Targets: `ai-dev/design/nop-api-core/trace-observability-design.md`、`ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md`、`ai-dev/audits/evidence/fullstack-trace-recorder/`

- Item Types: `Decision`、`Proof`

- [x] trace-observability-design.md 查询面章节：`getTrace` 已交付、语义（found/spans/unavailableReason）、保留窗口=环形容量 `nop.span-summary.size`、采样语义（未采样 span 不入缓冲 → 未命中可能因采样或覆盖）、SimpleSpanProcessor onEnd 无批处理延迟、exporter 失败不影响业务（F-02 既有契约）。
- [x] 清理 trace-observability-design.md 中「getTrace 完整 span 树未交付」的过时 deferred 表述（§9 gap 列表等），改为当前交付状态，保留 slowSpans 由 spanSummaries 承载的既有裁定。
- [x] **ERP 真实 traceId 联调验证（roadmap R1.3 完成判定的直接证据）**：已完成——真实 ERP（Quarkus 宿主，app 侧新增 CDI `SpanSummaryBufferExporter` 委托平台缓冲）真实 HTTP `ErpMdPartner__save` 请求，以响应 `traceparent` 的真实 traceId 调 `DevTrace__getTrace`，`found=true` 10 span 覆盖 SERVER（`POST /r/{operationName}`）/graphql.operation/Biz（bizObject/bizMethod 属性）/jdbc.executeQuery/runWithConnection。证据 `evidence:2026-12-29-r13-gettrace-erp-proof#verdict`（[manifest](../audits/evidence/fullstack-trace-recorder/2026-12-29-r13-gettrace-erp-proof/manifest.json)，校验器 exit 0）。浏览器侧演练仍归 R1.4。
- [x] 按证据合同归档本 plan 的测试运行输出（manifest 含命令/退出码/测试计数/SHA-256）。
- [x] roadmap R1.3 勾选并登记证据链接 `evidence:2026-12-29-r13-gettrace-erp-proof#verdict`；完成判定以 ERP 联调验证直接满足（真实请求 traceId → getTrace 取回含 SERVER、GraphQL、SQL 节点的完整树）。勾选以独立 closure audit 通过为前提（见 Closure）。

Exit Criteria:

- [x] owner doc 与 live 行为一致（无悬空/过时 deferred 表述残留）
- [x] 证据 manifest 入库且含可复跑命令与摘要
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（0 errors；9 个 warning 均为无关旧 plan 2698 存量）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] Phase 1/2/3 Exit Criteria 全部勾选
- [x] `DevTrace.getTrace(traceId)` 从真实 SDK span 流取回可还原父子关系的完整 span 集（端到端测试证明）
- [x] 无数据时 `unavailableReason` 契约成立且有测试
- [x] 无 in-scope live defect 被降级为 deferred/follow-up
- [x] owner doc 已同步（Phase 3）
- [x] `nop-ib check` 相关模块退出码 0；既有 recorder/observability 测试不回归
- [x] Anti-Hollow 检查（closure audit）：调用链 tracer→SDK onEnd→buffer→DevTrace.getTrace 连通
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-observability --severity high` 与 `--module nop-biz` 退出码 0

## Deferred But Adjudicated

（无——本 plan 不延期任何 in-scope 项；ERP 真实 traceId 联调已列入 Phase 3 in-scope；浏览器侧错误→trace 演练归 R1.4 为 roadmap 既有依赖划分，非本 plan deferred。）

## Non-Blocking Follow-ups

（无。）

## Closure

Status Note: 完成。getTrace(traceId) 查询面按 roadmap R1.3 完成判定交付并经真实 ERP HTTP 联调证明（证据 evidence:2026-12-29-r13-gettrace-erp-proof）；顺带修复两个 WI13 遗留 live defect（DevTrace bean 未注册、TestObservabilityE2E 结构性不可满足断言），未删除/放宽任何能力断言。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure auditor（fresh session，与本实现会话不同 task）
- Audit Session: agent-2（本 harness 会话内独立子 agent）
- Evidence:
  - Exit Criteria 逐条 PASS：live code（SpanSummaryBuffer id 字段/findByTraceId、DevTraceBizModel.getTrace 契约、nopDevTraceBizModel 注册）、Anti-Hollow 端到端（TestDevTraceQuery 真实门面三层链 → buffer → getTrace，父链可还原 + bizObject/bizMethod 断言）、WI13 defect 修复未弱化（E2E 各断言重新指向真实能力：真实 nopJdbcTemplate SQL 的 jdbc.run、TraceRpcServiceOnGraphQLInterceptor 边界 span、no-op 门面路径）、证据包校验 exit 0 且 verdict/gettrace-response 与声明一致（found=true、10 span、SERVER/graphql/Biz/jdbc 全覆盖）、gates（checklist/hollow×2/doc-links）exit 0、roadmap R1.3 勾选与 owner doc 无矛盾残留。
  - `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0（completed 后 0 unchecked）
  - Anti-Hollow：tracer→SimpleSpanProcessor onEnd→SpanSummaryBuffer→findByTraceId→DevTrace.getTrace 调用链经代码追踪 + 端到端测试确认连通；scan-hollow-implementations（nop-observability、nop-biz）均 0 findings。
  - Deferred 项分类检查：无 in-scope live defect 被降级；Quarkus global-OTel 形态下摘要缓冲需宿主 CDI exporter 桥接的边界已写入 owner doc 并在 proof provenance 中记录。
  - F2/F3 Minor 观察已记录（manifest dirty 集合含无关并行 WIP，为共享 worktree 既有状态；bizObject/bizMethod 仅 Biz span 携带，符合设计的等价属性条款）。

## Optional Sections

### Risks And Rollback

- `SpanSummary` 为 GraphQL 输出类型，加字段为 additive 变更；若下游有严格 schema 校验需同步 `_` 生成物——不手改生成文件，走模型重新生成。
- 回滚：revert buffer/查询扩展即可，`spanSummaries` 旧字段不受影响。
