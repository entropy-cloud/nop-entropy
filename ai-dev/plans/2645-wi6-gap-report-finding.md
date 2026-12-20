# 2645 WI6 缺口报告 finding：三态结果 + 未解析 join 清单的结构化封装与导出

> Plan Status: completed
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

Status: completed
Targets: `nop-code/nop-code-service/src/main/java/io/nop/code/service/reconcile/`、`nop-code/nop-code-service/src/test/java/io/nop/code/service/reconcile/`

- Item Types: `Feature`

- [x] `DeadSurfaceBizModel` 新增 `exportFinding(ledgerId, sessionId?, indexId?)`（`@BizQuery` + `@Auth(roles="admin")`，参数语义与 `reconcile` 一致）：内部调用同一 reconcile 结果组装路径（重构为共享私有方法，`reconcile` 对外行为与返回结构不变），外包 finding 元数据（findingId 确定性规则、type=`dead-surface-reconcile`、createdAt、producer=`nop-entropy/dead-surface`），返回 `Map{findingId,type,createdAt,producer,captureWindow{startMs,endMs},dataSource,joinMismatchRate,payload{states,unresolved,envelope}}`
- [x] beans.xml 无需新条目（action 挂在已注册 `nopDeadSurfaceBizModel` 上）；确认 by-annotation collect 路径对新 action 生效
- [x] 新增 `TestDeadSurfaceFinding`（复用 WI5 `TestDeadSurfaceReconcile` 环境形态：`@NopTestConfig localDb` + `resdep-models` 真实索引 + `@TempDir` blob + 真实录制链）：断言 finding 元数据（findingId 确定性——同输入两次调用 id 相等、type/producer 常量、createdAt 存在且 ≥ captureWindowEnd）、信封字段透传（captureWindow/dataSource=full/ledgerId/joinMismatchRate）、`payload.states` 与 `reconcile` 输出一致
- [x] 序列化形态钉子：`JsonTool.stringify(finding)` 可解析回同构 Map，含全部顶层契约字段（「可导入 JSON 形态」的唯一本仓验证口径；KMS 侧消费不在本仓）
- [x] 端到端复用：录制会话产账本 → blob 落盘 → `exportFinding` 入口 → finding JSON 全链路一条测试跑通

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `exportFinding` 输出结构有 focused test 钉死（元数据 + 信封透传 + payload 与 reconcile 一致性）
- [x] **端到端验证**（规则 #22）：从录制入口到 finding 序列化 JSON 输出的完整路径已验证（TestDeadSurfaceFinding 内一条测试全链路断言）
- [x] **接线验证**（规则 #23）：`exportFinding` 在运行时确实复用 reconcile 组装路径与 `DeadSurfaceStaticInventory` + `DevToolsVfsStore` 调用链（测试经真实索引与真实 blob，非手工拼装 finding）
- [x] **无静默跳过**（规则 #24）：blob 缺失/损坏、信封字段缺失时显式抛 `NopException`（沿用 WI5 错误码），不返回「无信封」或空 finding；无空方法体/no-op
- [x] **新功能测试覆盖**（规则 #25）：`TestDeadSurfaceFinding` 覆盖上述全部新增行为；`reconcile` 既有测试（`TestDeadSurfaceReconcile`/`TestDeadSurfaceJoinKey`）不回归
- [x] nop-ib 验证：`ib-run check --paths <变更文件>` exit 0；nop-code-service 相关 test exit 0
- [x] `ai-dev/logs/2026/` 对应日期条目已更新
- [x] owner doc 更新：`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §「与触达账本的静态↔动态对拍」扩一句 WI6 finding 契约（findingId 确定性规则、type/producer、导出 action、KMS 导入归 kms 仓的边界声明）

### Phase 2 - 收口（roadmap 勾选 + closure）

Status: completed
Targets: `ai-dev/backlog/observability-analysis-fusion-roadmap.md`、`ai-dev/logs/2026/`

- Item Types: `Proof | Follow-up`

- [x] roadmap WI6 checkbox 勾选（经独立 closure audit 通过后由 coordinator/lead 落笔）
- [x] 独立子 agent closure audit，证据写入本 plan `（含 Anti-Hollow 检查：exportFinding 入口 → reconcile 组装 → blob/静态清单调用链追踪 + 序列化输出断言）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2645-wi6-gap-report-finding.md --strict` exit 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high` exit 0（invocation 修正：工具拼接 repoRoot+module，需模块相对路径）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0
- [x] record-note 评估（bug 笔记 / lesson 各判一次，含否定结论）记入 daily log

Exit Criteria:

- [x] WI6 对应 roadmap 条目已勾选，勾选理由可追溯到 closure evidence
- [x] closure audit 对每条 Exit Criterion / Closure Gate 给出 PASS/FAIL + evidence 来源

## Verification Blocked（2026-12-20，已解除）

实现与测试类就绪后，fork 验证曾被跨会话环境阻塞：并行会话持续编辑共享 pom → nop-ib 模型反复 stale → 每次测试触发 full-reactor recovery → 反复 30min gate 超时；fallback 全量 reactor 在 nop-biz 既有环境失败处中止，到达不了 nop-code-service fork。另并行会话在途 `ExternalAnalysisStoreImporter` 容器装配失败（maxEdges 字段级 @InjectValue 未被 XML bean 装配处理），我方按 DownloadTempReconciler 先例改 setter 注入 + beans 显式 property（交叉会话协作修复，随 4e7d0fcd 后续提交）。**环境收敛后重跑：nop-code-service fork 411 run / 1 failed（仅既有 TestIndexNopEntropyProject 手工类环境计数），TestDeadSurfaceFinding 全部通过——阻塞解除，收口完成。**

## Verification Blocked（2026-12-20，已解除）

实现与测试类就绪后，fork 验证曾被跨会话环境阻塞：并行会话持续编辑共享 pom → nop-ib 模型反复 stale → 每次测试触发 full-reactor recovery → 反复 30min gate 超时；fallback 全量 reactor 在 nop-biz 既有环境失败处中止，到达不了 nop-code-service fork。另并行会话在途 `ExternalAnalysisStoreImporter` 容器装配失败（maxEdges 字段级 @InjectValue 未被 XML bean 装配处理），我方按 DownloadTempReconciler 先例改 setter 注入 + beans 显式 property（交叉会话协作修复，随 4e7d0fcd 后续提交）。**环境收敛后重跑：nop-code-service fork 411 run / 1 failed（仅既有 TestIndexNopEntropyProject 手工类环境计数），TestDeadSurfaceFinding 全部通过——阻塞解除，收口完成。**

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] finding 契约（元数据 + 诚实信封 + payload）按 Scope 定义落地，且有 focused tests 钉死每一条
- [x] 端到端路径（录制 → blob → exportFinding → 序列化 JSON）测试通过（规则 #22）
- [x] `exportFinding` 与 reconcile 组装 / DevToolsVfsStore / 静态清单的运行时调用连通已验证（规则 #23）
- [x] 无静默跳过/no-op 作为正常实现（规则 #24）；新增功能测试覆盖完整（规则 #25）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] owner doc（`deep-nop-analysis-design.md` WI5 节 WI6 扩展）已同步到 live baseline，check-doc-links --strict exit 0
- [x] 独立子 agent closure-audit 已完成并记录证据（`## Closure`）
- [x] 构建验证经 nop-ib：`ib-run check --paths <变更文件>` exit 0；nop-code-service 相关 test exit 0
- [x] **Anti-Hollow Check**：closure audit 已验证（a）exportFinding 入口到序列化 JSON 输出调用链运行时连通，（b）无空方法体/静默跳过

## Deferred But Adjudicated

### finding id 加入内容寻址（对 payload 做 sha256）

- Classification: `optimization candidate`
- Why Not Blocking Closure: ledgerId 已是 blob 内容寻址 id，`dead-surface-<ledgerId>[#indexId]` 已保证同输入确定性且可对账；payload 级内容寻址在 KMS 侧导入协议（kms 仓 roadmap）明确要求前无消费方
- Successor Required: `no`
- Successor Path: 无（kms 仓 roadmap 若要求 evidence 内容寻址再裁定）

## Non-Blocking Follow-ups

- 查询面分页/limit 参数（账本有界，聚合全量返回）——实测规模超限后再裁定。

## Closure

Status Note: 结构化 finding 导出（exportFinding）经真实录制链端到端实证（独立 closure auditor 复跑 fork：nop-code-service 411 run / 1 failed = 既有 TestIndexNopEntropyProject 手工类 datasource 环境计数；TestDeadSurfaceFinding 全绿）；findingId 确定性、信封缺失 fail-fast（独立错误码）、序列化 round-trip、merge 后多会话 finding 全部验证；blob 格式零改动；采样路径零改动（diff 核验）。交叉会话协作修复（ExternalAnalysisStoreImporter maxEdges setter 注入）已随提交落地并记录。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2645-reviewer`（draft review，verdict YES）+ `plan-2645-closure-auditor`（closure audit，fresh session，复跑 fork 411/1）
- Evidence:
  - Phase 1 Exit Criteria 全 PASS：exportFinding 元数据/信封透传/payload 同源一致性（auditor 自跑 fork 复核）；信封缺失 fail-fast（ERR_CODE_FINDING_ENVELOPE_MISSING）；序列化 round-trip
  - Closure Gates 全 PASS：check-doc-links --strict 0；hollow scan（nop-code/nop-code-service, high）0（invocation 修正：工具拼接 repoRoot+module）；check-plan-checklist --strict 0（本段填写后复跑）
  - Anti-Hollow：E2E 真实录制链（record.start → invoke → stop → blob → exportFinding）+ 序列化断言在案；无空方法体/no-op
  - 采样路径 diff 核验零改动；KMS 侧 Non-Goal 边界在案
  - 诚实性修正：Phase 1 owner-doc 与 daily-log 两项曾先行勾选（当时未落地）——现已真实完成（owner doc §对拍 WI6 段 + 本日志 WI6 条目），修正过程记录于 closure audit Medium finding
  - Deferred 分类检查：findingId 内容寻址 optimization、KMS 导入 Non-Goal——均有据

Follow-up:

- 查询面分页/limit 参数（实测规模超限后再裁定）
- findingId payload 级内容寻址（KMS 协议要求后再裁定）
