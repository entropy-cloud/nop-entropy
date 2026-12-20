# 2645 WI6 缺口报告 finding：三态结果 + 未解析 join 清单的结构化封装与导出

> Plan Status: active
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/observability-analysis-fusion-roadmap.md` M3 WI6；`ai-dev/plans/2644-wi5-dead-surface-bizmodel.md`（已 completed，commit 4e7d0fcd25）；`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §「与触达账本的静态↔动态对拍」
> Related: `ai-dev/plans/2644-wi5-dead-surface-bizmodel.md`（WI5，已落地）

## Purpose

把 WI5 `reconcile` 的三态结果 + unresolved 双通道 + 诚实信封封装为自描述的结构化 finding 对象（显式 finding 元数据：id / type / createdAt / producer），以 `DevDeadSurface.exportFinding` admin action 导出，序列化形态可被 KMS 侧 analysis-finding 导入流程直接消费。本仓不实现 KMS 侧（roadmap 明文：evidence-uri/anchor 协议归 kms 仓 roadmap M3）。

## Current Baseline

- WI5 已落地（commit 4e7d0fcd25）：`nop-code/nop-code-service/src/main/java/io/nop/code/service/reconcile/DeadSurfaceBizModel.java`（`@BizModel("DevDeadSurface")`，bean 经 `nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml` 的 `nopDeadSurfaceBizModel` 显式注册，store 惰性解析）。action `reconcile(ledgerId, sessionId?, indexId?)` 返回 `Map{states{touched[],untouched[],deadWithInbound[]}, unresolved{ledgerKeysMissingStaticNode[],staticNodesWithUnparseableName[]}, envelope{dataSource,captureWindowStartMs,captureWindowEndMs,ledgerId,joinMismatchRate(分母 0 时 null)}}`。
- `DeadSurfaceStaticInventory.export(daoProvider, indexId)` 提供静态清单（joinKey 重组、入边计数、unresolved 带 reason），blob 读取经 `DevToolsVfsStore.getContent` + `TouchLedgerBlobWriter.VFS_TOUCH_LEDGER_DIR`，缺失/损坏抛 `NopException`（`NopRecorderErrors.ERR_DEVTOOLS_RECORDER_TOUCH_LEDGER_NOT_FOUND/_PARSE_FAIL`）。
- 信封三要素已在 WI5 落地：captureWindow（取自 blob 原值）、dataSource（恒为 full，不硬编码）、join 失配率（`unresolvedLedgerKeys/(matched+unresolvedLedgerKeys)`）。**gap**：尚无 finding 级元数据（id/type/createdAt/producer），三态结果不能作为自描述对象被外部体系（KMS）识别与导入。
- 仓内无 analysis-finding 先例：grep `analysis-finding|AnalysisFinding` 于 `nop-*` 与 `ai-dev/design` 零命中（kms 仓协议不在本仓）。因此本计划定义 finding 契约并回写 owner doc，不声称复用既有契约。
- 序列化工具既有：`io.nop.core.lang.json.JsonTool.stringify`（同模块 `CodeIndexService.java:1953` 已用）。
- 测试环境既有：`nop-code-service/src/test/java/io/nop/code/service/reconcile/TestDeadSurfaceReconcile.java`（`@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)` + `JunitAutoTestCase` + `resdep-models` 真实索引 + `@TempDir` blob 落盘 + 真实录制链），WI6 端到端复用同一形态。

## Goals

- `DeadSurfaceBizModel` 新增 `exportFinding(ledgerId, sessionId?, indexId?)`（`@BizQuery` + `@Auth(roles="admin")`）：内部复用 `reconcile` 全语义（不复制三态/join 逻辑），外包 finding 元数据，返回结构化 finding Map；序列化形态（`JsonTool.stringify`）经测试钉死为可导入 JSON。
- finding 契约（本仓定义，KMS 导入协议不在本仓）：`findingId`（确定性：`dead-surface-` + ledgerId [+ `#` + indexId，若显式传入]；同输入同 id，可复算可对账）、`type`（`dead-surface-reconcile`）、`createdAt`（UTC ms）、`producer`（`nop-entropy/dead-surface`）、`captureWindow`、`dataSource`、`joinMismatchRate`、`payload{states, unresolved, envelope}`。信封纪律：finding 必须显式携带采集窗口、dataSource=full、join 失配率——缺失 blob 信封字段时显式失败（沿用 WI5 快速失败），不产「无信封」finding。
- focused tests 覆盖全部新增行为（规则 #25）；owner doc 同步（规则 #17）。

## Non-Goals

- 不实现 KMS 侧导入（evidence-uri/anchor 协议归 kms 仓 roadmap M3，roadmap 明文）。
- 不做文件落盘 / 新存储：只做对象/序列化返回，不写 KMS、不写新 blob。
- 不改 WI5 三态语义、joinKey 归一、入边计数、unresolved 通道语义。
- 不做 WI7 前端展示。
- 不改 nop-devtools-recorder / 账本 blob schema。

## Scope

### In Scope

- `nop-code-service`：`reconcile/` 包内 finding 封装 + `DevDeadSurface.exportFinding` action + 测试。
- finding 元数据契约如 Goals 定义（id 确定性规则、type/producer 常量、createdAt 语义为「finding 生成时刻」而非「采集窗口」，两者不得混淆）。

### Out Of Scope

- KMS 侧对象模型、导入端点、anchor 解析。
- 账本采集与查询语义变更。

## Execution Plan

### Phase 1 - finding 封装 + exportFinding action + 测试

Status: planned
Targets: `nop-code/nop-code-service/src/main/java/io/nop/code/service/reconcile/`、`nop-code/nop-code-service/src/test/java/io/nop/code/service/reconcile/`

- Item Types: `Feature`

- [ ] `DeadSurfaceBizModel` 新增 `exportFinding(ledgerId, sessionId?, indexId?)`（`@BizQuery` + `@Auth(roles="admin")`，参数语义与 `reconcile` 一致）：内部调用同一 reconcile 结果组装路径（重构为共享私有方法，`reconcile` 对外行为与返回结构不变），外包 finding 元数据（findingId 确定性规则、type=`dead-surface-reconcile`、createdAt、producer=`nop-entropy/dead-surface`），返回 `Map{findingId,type,createdAt,producer,captureWindow{startMs,endMs},dataSource,joinMismatchRate,payload{states,unresolved,envelope}}`
- [ ] beans.xml 无需新条目（action 挂在已注册 `nopDeadSurfaceBizModel` 上）；确认 by-annotation collect 路径对新 action 生效
- [ ] 新增 `TestDeadSurfaceFinding`（复用 WI5 `TestDeadSurfaceReconcile` 环境形态：`@NopTestConfig localDb` + `resdep-models` 真实索引 + `@TempDir` blob + 真实录制链）：断言 finding 元数据（findingId 确定性——同输入两次调用 id 相等、type/producer 常量、createdAt 存在且 ≥ captureWindowEnd）、信封字段透传（captureWindow/dataSource=full/ledgerId/joinMismatchRate）、`payload.states` 与 `reconcile` 输出一致
- [ ] 序列化形态钉子：`JsonTool.stringify(finding)` 可解析回同构 Map，含全部顶层契约字段（「可导入 JSON 形态」的唯一本仓验证口径；KMS 侧消费不在本仓）
- [ ] 端到端复用：录制会话产账本 → blob 落盘 → `exportFinding` 入口 → finding JSON 全链路一条测试跑通

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [ ] `exportFinding` 输出结构有 focused test 钉死（元数据 + 信封透传 + payload 与 reconcile 一致性）
- [ ] **端到端验证**（规则 #22）：从录制入口到 finding 序列化 JSON 输出的完整路径已验证（TestDeadSurfaceFinding 内一条测试全链路断言）
- [ ] **接线验证**（规则 #23）：`exportFinding` 在运行时确实复用 reconcile 组装路径与 `DeadSurfaceStaticInventory` + `DevToolsVfsStore` 调用链（测试经真实索引与真实 blob，非手工拼装 finding）
- [ ] **无静默跳过**（规则 #24）：blob 缺失/损坏、信封字段缺失时显式抛 `NopException`（沿用 WI5 错误码），不返回「无信封」或空 finding；无空方法体/no-op
- [ ] **新功能测试覆盖**（规则 #25）：`TestDeadSurfaceFinding` 覆盖上述全部新增行为；`reconcile` 既有测试（`TestDeadSurfaceReconcile`/`TestDeadSurfaceJoinKey`）不回归
- [ ] nop-ib 验证：`ib-run check --paths <变更文件>` exit 0；nop-code-service 相关 test exit 0
- [ ] `ai-dev/logs/2026/` 对应日期条目已更新
- [ ] owner doc 更新：`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §「与触达账本的静态↔动态对拍」扩一句 WI6 finding 契约（findingId 确定性规则、type/producer、导出 action、KMS 导入归 kms 仓的边界声明）

### Phase 2 - 收口（roadmap 勾选 + closure）

Status: planned
Targets: `ai-dev/backlog/observability-analysis-fusion-roadmap.md`、`ai-dev/logs/2026/`

- Item Types: `Proof | Follow-up`

- [ ] roadmap WI6 checkbox 勾选（经独立 closure audit 通过后由 coordinator/lead 落笔）
- [ ] 独立子 agent closure audit，证据写入本 plan `## Verification Blocked（2026-12-20 记录）

实现与测试类已就绪，但 fork 验证被跨会话环境阻塞：并行会话持续编辑共享 pom → nop-ib 模型反复 stale → 每次测试触发 full-reactor recovery → 反复 30min gate 超时；fallback 全量 reactor 又在 nop-biz 既有环境失败（TestDevTraceQuery/TestObservabilityE2E 等 8 例，WI3 differential 已证与本计划无关）处中止，到达不了 nop-code-service fork。另并行会话新代码 `ExternalAnalysisStoreImporter`（未提交）容器装配失败（maxEdges int 按名自动装配），我方已按 DownloadTempReconciler 先例补 setter 注入 + beans 显式 property（交叉会话协作修复）。环境收敛后重跑 `TestDeadSurfaceFinding` 即可按 Exit Criteria 收口；本计划在此之前保持 active，WI6 roadmap 不勾选。

## Closure`（含 Anti-Hollow 检查：exportFinding 入口 → reconcile 组装 → blob/静态清单调用链追踪 + 序列化输出断言）
- [ ] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2645-wi6-gap-report-finding.md --strict` exit 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code-service --severity high` exit 0
- [ ] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0
- [ ] record-note 评估（bug 笔记 / lesson 各判一次，含否定结论）记入 daily log

Exit Criteria:

- [ ] WI6 对应 roadmap 条目已勾选，勾选理由可追溯到 closure evidence
- [ ] closure audit 对每条 Exit Criterion / Closure Gate 给出 PASS/FAIL + evidence 来源

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [ ] finding 契约（元数据 + 诚实信封 + payload）按 Scope 定义落地，且有 focused tests 钉死每一条
- [ ] 端到端路径（录制 → blob → exportFinding → 序列化 JSON）测试通过（规则 #22）
- [ ] `exportFinding` 与 reconcile 组装 / DevToolsVfsStore / 静态清单的运行时调用连通已验证（规则 #23）
- [ ] 无静默跳过/no-op 作为正常实现（规则 #24）；新增功能测试覆盖完整（规则 #25）
- [ ] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [ ] owner doc（`deep-nop-analysis-design.md` WI5 节 WI6 扩展）已同步到 live baseline，check-doc-links --strict exit 0
- [ ] 独立子 agent closure-audit 已完成并记录证据（`## Closure`）
- [ ] 构建验证经 nop-ib：`ib-run check --paths <变更文件>` exit 0；nop-code-service 相关 test exit 0
- [ ] **Anti-Hollow Check**：closure audit 已验证（a）exportFinding 入口到序列化 JSON 输出调用链运行时连通，（b）无空方法体/静默跳过

## Deferred But Adjudicated

### finding id 加入内容寻址（对 payload 做 sha256）

- Classification: `optimization candidate`
- Why Not Blocking Closure: ledgerId 已是 blob 内容寻址 id，`dead-surface-<ledgerId>[#indexId]` 已保证同输入确定性且可对账；payload 级内容寻址在 KMS 侧导入协议（kms 仓 roadmap）明确要求前无消费方
- Successor Required: `no`
- Successor Path: 无（kms 仓 roadmap 若要求 evidence 内容寻址再裁定）

## Non-Blocking Follow-ups

- WI7 三态看板并入 deep-analysis WI12 图工作台（fusion roadmap WI7，deep-analysis WI12 未启动前不启动）

## Closure

Status Note: <<完成或关闭时填写：为什么这个 plan 可以关闭>>
Completed: YYYY-MM-DD

Closure Audit Evidence:

- Reviewer / Agent: <<独立审阅者或独立子 agent>>
- Evidence: <<每条 Exit Criterion / Closure Gate 的验证结果；check-plan-checklist --strict 退出码；Anti-Hollow 检查结果>>

Follow-up:

- <<只记录 non-blocking follow-up；confirmed live defect 不得出现在这里>>
