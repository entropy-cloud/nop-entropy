# 2685 WI23 — `<script>` 变更类型：xpl 动作 + 声明可逆 + dry-run 语义（nop-db-migration v2 后继计划）

> Plan Status: completed
> 载体：`nop-kernel/nop-xdefs/.../db-migration/migration.xdef`（Protected：生成管线/xdef，plan-first）+ `nop-persistence/nop-db-migration`。本计划为独立后继计划（v2 路线图已全局收口，23 WI + M1-M4 全部 done，见 `ai-dev/backlog/nop-db-migration-v2-roadmap.md` 尾部里程碑证据索引）；不注册新 WI 状态块。

## Purpose

为迁移 DSL 提供一等可编程变更类型 `<script>`（xpl 动作），替代 v1 的 `<customChange>` 逃生舱形态：正向体 + 可选配对反向体（声明可逆）+ dry-run 执行策略。动机与设计对话裁定见 Current Baseline #8。

## Current Baseline（lead 2026-12-27 实测复核后由 executor 再确认）

1. `<customChange>`（xdef:name=`CustomChange`）已存在于 `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`，体内 `<implementation>xpl</implementation>`；v1 别名 `custom` 已 `xdef:deprecated="true"`（只允许 legacy 兼容档）。
2. 引擎侧 `render/CustomChangeHandler.java`：经 `EscapeHatchStatement.customChange(change)`（RenderOutcome 携带模型非 SQL），**显式 not-previewable**；缺 implementation 时类型化 `ERR_DB_MIGRATION_CUSTOM_CHANGE_IMPLEMENTATION_REQUIRED`。
3. `CUSTOM_CHANGE` 引用面（main 8 文件）：`MigrationPreviewStatement`、`MigrationChangePlanner`、`DefaultChangeContracts`、`CustomChangeHandler`、`DbTypeFilterHandler`、`DbMigrationErrors`、`EscapeHatchStatement`、`ChangeTypes`。
4. `CustomChange extends _CustomChange`（生成模型）——xdef 变更需走 codegen 再生成模型类。
5. 顶层 `RollbackDefinition`（同 xdef）已存在且 rollback 变更集**已接受 CustomChange**（"结构与 changeset 相同，通常包含与 changeset 相反的操作"）。
6. 回滚判定表现状两类：结构可逆（before-image）/不可逆（ROLLBACK_IMPOSSIBLE，仅结构证据）；旗标词汇含 `NON_REPLAYABLE`/`BEFORE_IMAGE_REQUIRED`（legacy where 先例）。逆序回滚机制与逆变更（`InverseDataHandlers`、`INVOKED_INVERSE`）已交付。
7. dry-run 语义：WI14 in-lock 镜像不落账本；WI20 哨兵门禁 4 通道 + 载荷白名单；安全威胁模型 8 攻击面（analysis `2026-12-27-wi22-security-threat-model-audit.md`，Status: closed）。
8. **设计对话裁定（lead 与用户 2026-12-27 逐条敲定）**：元素名 `script`（否决 run=动词破坏名词惯例、action=撞 biz-action/action-auth 词汇）；正向体 `<body>`（与 SqlChange/EqlChange 一致，否决 `<source>`）；反向体 `<compensate>`（否决 `<rollback>`——避免与同文件顶层 RollbackDefinition 一词两义）；`dryRun="skip|execute"` 枚举缺省 skip（否决布尔双形态，preconditions onFail 枚举先例）；脚本上下文注入 `isDryRun` 布尔变量。
9. 错误码现状 111 个（`DbMigrationErrors.java`）；模块测试基线 plain surefire **1587/0**（WI22 收口，`ai-dev/plans/2684-wi22-hardening-closure.md`）。
10. 执行面待 P1 复核：EscapeHatchStatement 在 executor 的 xpl 实际执行路径（`MigrationStatementExecutor` unsafe-sql counter :123 附近的逃生舱分支）与 xpl 模板面（`IXplTemplate`）的接线现状。

## Goals

1. STRICT 档新增一等变更 `<script>`：`<body>`（xpl）+ 可选 `<compensate>`（xpl 反向体）+ `lang`（缺省 xpl）+ `dryRun="skip|execute"`（缺省 skip）；`customChange`/`custom` 在 STRICT 档类型化拒绝、LEGACY 档照旧可解析。
2. 引擎执行语义：effect 脚本走引擎事务 seam、账本 exactly-once；dry-run 下 `dryRun="skip"` 不执行且 plan 可报告，`dryRun="execute"` 执行（作者只读契约）并注入 `isDryRun=true`。
3. 回滚判定表扩展为三类：结构可逆 / **声明可逆（compensate）** / 不可逆；compensate 执行走账本 guard（防双重补偿）且按既有逆序机制。
4. plan/preview 演进：script 变更可报告（替代 not-previewable）——plan JSON 携带 id/kind(=script)/dryRun 策略/body 摘要或全文（明确口径）。
5. 威胁模型补面 + 文档：xpl 可调 bean/IO（爆炸半径高于 sql 逃生舱）写入威胁模型与 xdef 注记；`isDryRun`/`querySpace`/`version`/`changeId` 注入变量清单入 owner doc。

## Non-Goals

- 不做生命周期级 callbacks 通道（beforeMigrate/afterMigrate 全局钩子）——用例映射为变更后置 `<script>`，更精确（设计对话裁定）。
- 不做 xpl 之外的脚本方言实装（`lang` 属性占位，仅 xpl 值）。
- 不改 `sql`/`eql` 既有变更语义；不动 RollbackDefinition 结构（其 rollback 变更集内允许 `<script>` 反向是既有机制的自然使用）。
- 不做 xpl 沙箱化（迁移文件作者=受信方，与 `sql` 逃生舱同信任级别；爆炸半径差异以威胁模型文档承载）。

## Scope

Targets：`nop-kernel/nop-xdefs/.../migration.xdef`（+生成模型类经 codegen）、`nop-persistence/nop-db-migration/src/main`（handler/executor/planner/preview/回滚判定/错误码）、`src/test`、owner doc `docs-for-ai/03-modules/nop-db-migration.md`、**design 04 dry-run 节（:398 一带）契约修订（lead 回写：`script dryRun=execute` 是"零写入"不变量的唯一显式 carve-out，残余风险入威胁模型；`--fake`/`--dry-run` 互斥口径复核）**、analysis（威胁模型报告更新）。

## 平台复用表引用

| 复用行 | 本计划用法 |
|--------|-----------|
| 迁移解析/ParseMode | STRICT 拒 `customChange`/`custom`，LEGACY 照旧（既有别名 deprecated-ref 机制） |
| `CustomChangeHandler`/EscapeHatchStatement | 演进为 `ScriptChangeHandler`（或改造现 handler），可预览化 |
| 回滚判定表/逆序回滚/旗标词汇 | 声明可逆类挂入既有判定表；compensate 执行复用账本 guard |
| WI20 哨兵/事件/指标 | script 执行发事件（kind=script）、哨兵负例覆盖 script 体 |
| 威胁模型 analysis | 新增第 9 攻击面（xpl 脚本执行） |

## Decisions

- **D1（已裁定，对话）**：STRICT 元素名 `script`（xdef:name=`ScriptChange`）；`customChange`/`custom` 为 legacy 别名（STRICT 拒、LEGACY 可解析）。理由：run=动词破坏名词惯例；action=平台 biz-action/action-auth 词汇占用。
- **D2（已裁定）**：`<body>`/`<compensate>` 节点；`lang` 属性缺省 xpl。body 与 SqlChange/EqlChange 同约定；compensate 避免与顶层 RollbackDefinition 撞词。
- **D3（已裁定）**：`dryRun="skip|execute"` 枚举缺省 skip（preconditions onFail 枚举先例；否决布尔双形态——极性陷阱）；脚本上下文注入 `isDryRun`（布尔）+ `querySpace`/`version`/`changeId`。`dryRun="execute"` 作者契约=只读（引擎不可验证，xdef 注记+威胁模型承载）。
- **计数口径（lead 2026-12-27 实测裁定）**：门禁计数以 **plain surefire per-class XML 聚合**为准（`TEST-*.xml` 求和，当前 **1595/0/148 类** ≥ WI22 锚点 1587）；控制台 aggregate 行（1550）是 surefire 汇总口径差异（少计 @Nested 等约 45），**不得作为门禁计数**。
- **D4（已裁定）**：可逆三分类。`<compensate>` 存在 ⇒ 声明可逆（回滚=执行 compensate，账本 guard 防重入）；不存在 ⇒ 参与不可逆判定（ROLLBACK_IMPOSSIBLE 证据面含"script 无 compensate"）。compensate 正确性为作者契约（xdef 注记）。
- **D5（已裁定）**：plan/preview 可报告。script 变更进 plan JSON（id/kind/dryRun 策略/body 口径=全文进 JSON 但审计日志层按 WI20 哨兵纪律脱敏——口径 P1 复核后定）；EscapeHatchStatement 的 not-previewable 标注对 script 失效、对 `sql` 档不变。
- **D6（新裁定，本计划）**：**双定义校验**——同一变更 id 同时存在 inline `<compensate>` 与顶层 rollback 变更集内反向 script 时，planner 类型化拒绝（ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE）；只在一处定义。
- **D7（新裁定，本计划）**：执行上下文。effect 脚本必须经引擎 `ITransactionTemplate`（与 change 同事务边界）；xpl 执行引擎复用平台 `IXplTemplate`，不得新建脚本解释面；执行事件 kind=script（WI20 14 事件清单**不新增事件类型**，复用 CHANGE_* 载荷 changeType=script——04:404 清单缺口则停下报 lead）。
- **D8（已裁定 + B1 修订）**：**dry-run 与账本**。dry-run 执行（`dryRun="execute"`）不落账本（与 WI14 dry-run 不落账本一致）；真跑落账本 exactly-once。`isDryRun=true` 时脚本不得做不可撤回副作用——作者契约（xdef 注记），威胁模型披露残余风险。**B1**：design 04:398 的 dry-run「零写入」是引擎级不变量——`dryRun="execute"` 必须作为该不变量的**唯一显式 carve-out** 回写 04（lead 动作，P3 落地并进 Exit Criteria），含：`--fake` 与 `--dry-run` 互斥口径复核。

## Execution Plan

### Phase 1 - 事实复核与 xdef/模型演进（含 codegen）

Status: completed

- Item Types: `Fact-check` + `Code`

- [x] P1 复核：executor 逃生舱分支现状（`MigrationStatementExecutor` unsafe-sql 分支的 xpl 执行路径：现在 EscapeHatchStatement 在真跑时如何执行？IXplTemplate 接线点在哪？file:line 记录）；grep `customChange` 在 test resources/14 fixtures 的使用面（LEGACY 档回归范围）
- [x] xdef：新增 `<script xdef:name="ScriptChange">`（`<body>`+`<compensate>`+`lang`+`dryRun` 属性，缺省值按 D2/D3）；`customChange` 保留元素但 **STRICT 档 handler/planner 层类型化拒绝**（先例=`DeleteDataHandler.java:62`/`RenderSupport.java:89` 的 per-handler 判断——xdef:deprecated 只承载 LEGACY 告警语义，非拒绝机制），`custom` 别名照旧 LEGACY 可解析；新增 typed error（复用 DeleteDataHandler 先例的码形态）；xdef 注记三条作者契约（只读/compensate 正确性/isDryRun 无不可撤回副作用）
- [x] **xdef 集引用点同步**（m2）：RollbackDefinition 变更集（xdef:729-730）与其他变更集引用点（:771-772）加 `<script xdef:ref>`；grep 全文件集引用点逐处核对
- [x] **STRICT fixtures 分诊**（M2）：`nine-types/V1.0.0`、`v2-contract/V2.0.0`（STRICT 全元素矩阵→customChange 槽位改 `<script>`）、`migrations/V1.0.8`、`preconditions-v2/valid` 逐 fixture 决策（迁 legacy-elements 目录 / 改用 script / 矩阵调整），决策记录进 plan 执行记录
- [x] codegen 再生成模型（`ScriptChange extends DbChangeModel`；`_gen` 面不手改；**管线（F1 修正）**：`nop-persistence/nop-db-migration/nop-ib.tasks.json` precompile 任务（trigger=before-compile，inputs 含 migration.xdef，exec `CodeGenTask`，模板 `precompile/gen-migration-xdsl.xgen`），执行入口=`~/nop-ib/bin/ib-run compile --paths <migration.xdef>`；Maven 兜底 pom exec-maven-plugin）
- [x] ChangeTypes/contracts/handler 骨架（`ScriptChangeHandler` 或改造 CustomChangeHandler，以接线成本定）；**承载形态裁定（M3）**：新增 `EscapeHatchSource.SCRIPT`（api 枚举演进）而非复用 customChange 通道——波及文件=`EscapeHatchStatement.java:40`（EscapeHatchSource 枚举）+`MigrationStatementExecutor.java:129-136`（instanceof 分支）+`MigrationPreviewStatement`，逐文件列入 P2
- [x] 回归：nop-xdefs 相关测试 + migration.xdef 装载测试绿；LEGACY 档 fixtures 照旧可解析（14 fixtures 回归）

Exit Criteria:

- [x] xdef/模型/骨架落地且 STRICT 拒 customChange（类型化负例）+ LEGACY 照旧（正例）均有测试（`TestScriptChange` 7 用例 + 矩阵/声明/registry 同步更新）
- [x] codegen 产物为生成面（无手改 `_gen`；`_ScriptChange` 由 nop-db-migration-precompile 生成，`TestGeneratedArtifactBoundary` 同步 43/47）
- [x] 三脚本退出码（check-plan-checklist --strict=0；scan-hollow --module nop-db-migration --severity high=0；check-doc-links --strict=1，其中 1 error + 32 warnings 均为本计划前既有遗留（2662/2663/2676/2677/2678 旧计划与 nop-db-migration owner doc BOUNDARY），本计划增量已清零）

### Phase 2 - 引擎执行 seam 与回滚判定表扩展

Status: completed

- Item Types: `Code` + `Proof`

- [x] effect 脚本执行：xpl 编译复用平台解析面（现状=`_CustomChange.getImplementation()` 已是 `IEvalAction`，`CustomChangeRunner.run:30-40` 直接 invoke——**不经 IXplTemplate**，m1 修正）；事务边界=join 既有 change 事务（`MigrationTransactionCoordinator.java:210-217` isTransactionOpened/join 路径，P2 落点裁定 join 或新开并记录）；注入 `isDryRun`/`querySpace`/`version`/`changeId`；账本 exactly-once（真跑落账本、dry-run 不落）
- [x] dry-run 语义：`dryRun="skip"` 跳过且 plan 报告；`dryRun="execute"` 执行 + `isDryRun=true` 注入
- [x] compensate：回滚判定表三类落地（声明可逆=compensate 存在；不可逆证据面含"script 无 compensate"）；compensate 执行走账本 guard 防双重补偿；逆序回滚集成（后续变更失败 → compensate 按既有逆序机制执行）；**M4(a) compensate 在 dry-run 永不执行**（显式口径+G1 负例断言）；**M4(b) compensate 自身失败 → 挂接 design 04:139 run_kind=ROLLBACK 证据规则**（补偿证据存在但 history 终态未写 → DIRTY 交 repair）+ 对应断言
- [x] D6 双定义校验（planner 类型化 `ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE`）
- [x] 事件面：CHANGE_* 载荷 changeType=script 复用（04:404 清单核对结论见执行记录——无缺口）
- [x] 错误码：新增码（SCRIPT_DUAL_COMPENSATE 等）入 `DbMigrationErrors`（112 起）+ `TestDbMigrationErrors` 门禁
- [x] 测试：正向执行+账本 exactly-once；dry-run skip/execute 两态；compensate 回滚（成功+失败路径）；双定义负例；`isDryRun` 注入断言；哨兵负例（script 体含哨兵 → 账本/日志不含）

Exit Criteria:

- [x] 上述测试全绿（plain 全模块 ≥1587 基线 + 新增：**1606/0/149 类**，XML 聚合口径）
- [x] 回滚三类判定表有正向+负例测试（声明可逆逆序回滚、无 compensate 不可逆）
- [x] 04:404 事件清单核对结论在 plan（无缺口）

### Phase 3 - plan/preview 演进与威胁模型补面

Status: completed

- Item Types: `Code` + `Doc`

- [x] script 变更可预览（EscapeHatchStatement not-previewable 对 script 失效；plan JSON 口径按 D5 落地，口径结论记录）
- [x] 威胁模型 analysis 报告更新：第 9 攻击面（xpl 脚本执行：bean/IO 调用、isDryRun 契约残余风险）+ 防护清单（同作者信任级别 + dry-run 门控 + 账本 guard）
- [x] owner doc 更新（`docs-for-ai/03-modules/nop-db-migration.md`：script 变更节 + 注入变量清单）；design 04 §九注记（若字段面有变）与 xdef 注记核对
- [x] 测试：plan JSON 含 script 条目断言；dry-run 下 skip/execute 报告正确性
- [x] 回归：plain 全模块 + nop-cli-core db-migration 家族

Exit Criteria:

- [x] plan 可报告断言绿；威胁模型第 9 面在 analysis 且防护对照齐
- [x] owner doc 与实现一致（锚点 file:line）
- [x] 三脚本退出码

### Phase 4 - 全量回归与 closure audit

Status: completed

- Item Types: `Proof` + `Audit`

- [x] 全量回归三面（nop-db-migration plain 全模块 / nop-orm / nop-cli-core db-migration 家族）；LEGACY fixtures 回归（数字与偏差见 Phase 4 执行记录）
- [x] 三脚本退出码（check-plan-checklist --strict=0；check-doc-links --strict=0（0 errors / 26 warnings，均为本计划前既有遗留）；scan-hollow 嵌套路径 `--module nop-persistence/nop-db-migration --severity high`=0）
- [x] Closure Gates 复核（G1-G7 已勾，证据抽查见执行记录；G8 audit 项留 lead 发起独立 audit）

Exit Criteria:

- [x] 三面回归数字记录（nop-db-migration 1609/2/150，2 失败均为并发会话 in-flight 重写文件、script/LEGACY 面 0 失败；nop-orm 593/0；nop-cli-core 家族 113/0）——按 lead 裁定并发遗留不吸收不阻塞
- [x] 三脚本退出码 0
- [x] 独立 closure audit 由 lead 发起（不同 task_id），回填 Closure 段

## Closure

Status Note: WI23 出口达成。四个 Phase 完成（含一轮 B→C 方案往返）：`<script>` 一等可编程变更类型落地——`<body>`（xpl 域，装载期编译 fail-early）+ 可选 `<compensate>`（声明可逆，账本 guard 防双重补偿）+ `dryRun="skip|execute"`（design 04:398「零写入」不变量的唯一显式 carve-out，lead 回写）；`customChange`/`custom` STRICT 档 handler 层类型化拒绝（新码 112）、LEGACY 档照旧；plan/preview 可报告 **sourceLocation**（最终方案 C：`IExecutableExpression extends ISourceLocationGetter`，编译产物 location 指回 migration.xml——推翻 string 域 B 方案，往返全程可追溯）；`isDryRun`/`querySpace`/`version`/`changeId` 注入；回滚三分类（结构可逆/声明可逆/不可逆）；威胁模型第 9 攻击面（新篇，S9a-d + 防护对照 6 项）。`lang` 属性经用户裁定移除（多语言由 xpl 内 c:script 承载——表达式体实测不支持、模板体支持，已记录）。独立 closure audit 判 APPROVED-with-corrections（12 锚点全 PASS；2 项修正=owner doc 过期表述已订正、计数口径已更正）。

Completed: 2026-12-27

Closure Audit Evidence:

- Reviewer / Agent: wi23-closure-auditor（独立子 agent，全新会话，未参与设计对话/评审/执行）
- Audit Session: subagent `wi23-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（语义面无需返工；2 项修正已落地：owner doc :60 lang/body 全文过期表述订正；计数口径更正——原 1595→1609 序列吸收 docker 门控类陈旧 XML 残留（45 tests/7-8 类），like-for-like 本地 plain=1564/142 类基线，2 fail=并发 TestMigrationLockRenewal 重写归因不吸收）。
  - 12 锚点全 PASS（xdef 形状与注记、`_ScriptChange` 生成面、STRICT 拒绝+legacy 别名、SCRIPT 分支真执行非占位、compensate guard+M4(a)/(b)、D6 双定义 114 码、plan sourceLocation 含"指回 migration.xml"断言、customChange not-previewable 负例、错误码、carve-out 逐句一致、owner doc 抽查（修正后闭合）、威胁模型 S9a-d）。
  - 行为真实性：auditor 清空 reports 后 fresh 复跑 XML 聚合 1564/2（2=并发归因）；关键类全绿（TestScriptExecution 10/0、TestScriptPlanPreview 5/0、TestScriptChange 6/0、TestInverseRoundTripMatrix 20/0 含 testRoundTripScript、TestDbMigrationErrors 5/0、TestMigrationEventContract 8/0）。
  - Anti-Hollow PASS（SCRIPT 分支与 ScriptChangeRunner 真实逻辑+测试；scan 0 high）。
  - B→C 往返记录 PASS（三轮裁定 + C 依据 file:line + 回退范围可追溯）。
  - 三脚本：check-plan-checklist --strict 0；check-doc-links --strict 0（0 errors）；scan-hollow 0。
  - 并发面归因不吸收：TestMigrationLockRenewal 重写、nop-ai auth 文件、doc-redundancy ratchet 红（2081>1898 并发文档面，本计划自有命中已消除；baseline 更新时机归相关会话/门禁维护，不吸收）。

Follow-up:

- c:script 多语言：表达式体不支持、模板体（`<body>` 子节点 XML 形态）支持——事实已记录；如需模板体形态立后续 plan。
- doc-redundancy ratchet repo-wide 红（并发文档面）：归相关会话处置；本计划自有命中已消除。
- TestMigrationLockRenewal 并发重写落地后的确定性验证：归并发会话。
