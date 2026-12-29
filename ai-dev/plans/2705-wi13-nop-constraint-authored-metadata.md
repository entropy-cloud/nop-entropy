# 2705 WI13 authoring code/message 收口（Watch ① Fix）

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（Watch ① + WI13 条目）、`ai-dev/design/nop-constraint/02-model-semantics.md`（§5.3 diagnostic）、`ai-dev/design/nop-constraint/04-runtime-and-integration.md`（§3.4 错误码与 i18n）、`ai-dev/design/nop-constraint/03-dsl-and-xdef.md`（§三 code/message 语义）
> Related: `ai-dev/plans/2696-wi1-nop-constraint-core-model.md`、`ai-dev/plans/2697-wi2-nop-constraint-dsl-compiler.md`、`ai-dev/plans/2698-wi3-nop-constraint-engine.md`、`ai-dev/plans/2699-wi4-nop-constraint-validator-adapter.md`（均 completed）

## Purpose

修复 WI1 canonical `Check` 类型省略 authored 元数据的契约缺口（roadmap Watch ①）：authoring surface 声明的 `constraint`/`check` 的 `id`/`code`/`message`/`severity` 进入 canonical 模型并被 engine 诊断与 adapter i18n 消费。这是 WI11 conformance（severity/i18n 按 authored 值断言）的前置。

## Current Baseline

- WI2 authoring xdef 在 RuleNode/CheckNode 上声明 `id`/`code`/`message`/`severity`（constraint-rule.xdef:23,126），`ConstraintRuleDsl` 已承载这些字段。
- WI1 canonical `ConstraintRule.Check` 只含 `BoolExpr`，无 authored 元数据字段——compiler 丢弃 `id/code/message/severity`（WI3 closure audit Watch W1 证实：engine 统一发 `nop.constraint.check`，constraintId null）。
- engine 诊断：`EngineState` 有 violation 构造路径带 code/dataPath/severity；`nop.constraint.check` 硬编码于 engine（EngineState:35 附近）。
- WI4 adapter/mapper 已把 constraintId/obligationId/messageKey 映射进 ErrorBean（messageKey 语义：显式 getErrorDescription + fallback）；i18n 三语义测试用合成诊断构造——不依赖 authored per-check code。
- 设计语义（03 §三）：`code` 是稳定错误码；`message` 是 i18n key 或模板 fallback；`severity` 可选默认 ERROR；设计 04 §3.4：`ConstraintErrors` 集中稳定码 + `nop.err.constraint.*`——authored `message` 即 messageKey 的来源。

## Review Findings（Stage 1, 2026-12-29）

1. [Minor→已修复] 继承语义：原文声称「check 未声明时继承所在 rule/rule-set 声明」，但 authoring surface 的 ConstraintSetDsl / constraint-model xdef 的 constraintSet 节点**没有** `code/message/severity` 字段（set 级只有 `id/subjectType`），set 级继承无来源。裁定并钉住：**check 级属性覆盖所在 rule（constraint 节点）属性；check 未声明时仅从所在 rule 节点继承；无 set 级来源**。roadmap WI13 的「ConstraintSet 级携带」由 rule 级承载满足（set 级 authoring 面不存在这些属性）。与设计 03 §三样例一致（constraint 携带 id/code/message，内部 check 不带 → 继承）。
2. [Major→已修复] `Check.equals/hashCode` 必须纳入 authored 元数据：parity 测试按字段相等比较 canonical 计划，元数据若不进 equals，两路径元数据漂移将不可检。同时 `TraceIndex` 按 `IdentityHashMap` 键控（identity 语义），equals 变更不影响 obligationId 解析。既有 1-arg 调用点（`ConstraintRule.Check.of(expr)` package-private + `ConstraintModelBuilder.check(expr)` public）保留，新增重载不破坏 WI1 测试（元数据 null 时与旧构造相等）。
3. [Major→已修复] dsl `severity` 是 String（xdef `severity="string"` 无枚举校验）：compiler 必须显式解析为 `ConstraintSeverity`，**非法值是编译错误**（新增 ConstraintCompileError 码），不得静默回退。
4. [Minor→已修复] engine 落点裁定：authored 元数据由 `Check` 节点直接携带（`RuleEvaluator.evalCheck` 现场读取），**无需 WI8 TraceIndex 参与代码/消息/severity**——TraceIndex 仅继续承担 obligationId 解析（identity 键控不变）。
5. [Minor→已修复] 测试面补全：engine 未声明回退钉住测试（code=`nop.constraint.check`、severity=ERROR、constraintId=null、obligationId 仍解析）；compiler 继承四象限测试（check-only / rule-only / both / neither）；severity 非法值编译错误测试；adapter 集成用 `I18nMessageManager.registerMessages` 注册 authored key（既有 TestConstraintErrorBeanMapper 模式）。TestVisibility/TestImmutability 无需改动即可保持绿（新增字段均为 final 不可变 + package-private 构造）。

## Goals

- authored `id/code/message/severity` 经 compiler 进入 canonical `Check`（rule 级与 check 级，check 级优先、rule 级继承缺省——authoring 语义：check 属性覆盖 constraint 属性）。
- engine 诊断使用 authored code/messageKey/severity（未声明时保持现行为 `nop.constraint.check` + ERROR 缺省）。
- adapter i18n 对 authored messageKey 走既有解析/fallback 链路（复用 WI4 mapper，无需改动其逻辑）。

## Non-Goals

- 不改 authoring surface 语法（xdef 已声明这些属性，无需变更）；不改 WI4 mapper 语义；不做 i18n 资源补齐（zh-CN 仍为 follow-up）。
- proof 面不受影响（obligationId/origin 不变；authored message 不进 proof IR）。

## Scope

### In Scope

- `ConstraintRule.Check` 增加 authored 元数据（`constraintId`（来自 id）、`code`、`messageKey`（来自 message）、`severity`（可选，ConstraintSeverity））——canonical 不可变风格与 WI1 一致（package-private 构造 + 工厂重载，既有调用点兼容）。
- `ConstraintSet`/rule 级 `id/code/message/severity` 的继承语义：check 未声明时继承所在 rule/rule-set 声明（compiler 在 WI2 已有结构，落点在 compiler lower/构建时解析）。
- compiler：`ConstraintRuleDsl` → canonical 时透传 authored 元数据（dsl 两条编译路径同一 pass——既有约束）。
- engine：诊断构造从当前节点取 authored 元数据（经 WI8 TraceIndex 或节点直接携带——以实现最小侵入为准），code=messageKey=authored，severity=authored；未声明回退 `nop.constraint.check`/ERROR（现行为，测试钉住）。
- adapter：无需逻辑改动（mapper 已消费 messageKey/severity/constraintId）——集成断言即可。
- 测试：compiler 透传断言（两条路径 parity）；engine 诊断 authored code/messageKey/severity 断言 + 未声明回退断言；adapter 端到端（authored messageKey i18n 解析 + severity fatal 边界按 authored 值）；WI1 不可变/visibility 测试不回归。

### Out Of Scope

- xdef/dsl 语法变更；zh-CN i18n；proof 面；文档收口（WI12 统一）。

## Execution Plan

### Phase 1 - canonical 元数据、compiler 透传与 engine 消费

Status: completed
Targets: model/ConstraintRule、compiler、engine、测试

- Item Types: `Fix`（修复 WI1 契约缺口——已确认的 contract gap，不降级）

- [x] `Check` 增加 authored 元数据字段（工厂重载兼容既有调用）
- [x] compiler 透传（check 级覆盖 rule 级、rule 级继承缺省；severity String→ConstraintSeverity 解析，非法值编译错误）
- [x] engine 诊断消费 authored 元数据（evalCheck 直接读 Check 节点；未声明回退现行为）
- [x] parity/compiler/engine/adapter 四层测试

Exit Criteria:

- [x] parity 测试扩展：authored 元数据在 XML 与 builder 两路径产出一致
- [x] compiler 继承钉住测试：check-only / rule-only / both（check 覆盖）/ neither 四象限；severity 非法值编译错误断言
- [x] engine 诊断断言：声明 code/message/severity 的 check 诊断携带 authored 值；未声明 check 回退 `nop.constraint.check`/ERROR（现行为不变）
- [x] adapter 端到端：authored messageKey 经 i18n 解析（ErrorBean.description=messageKey 文案，errorCode=authored code）；authored severity=WARN 时不 fatal（Default(100) 收集）
- [x] 既有全量测试不回归（基线 434 → 现 443/0/0，新增 9 测试零回归）
- [x] 编译与测试经 nop-ib check 通过（job-my7dlqa8-129 exit 0）
- [x] No owner-doc update required（行为对齐设计既有契约，属缺口修复）
- [x] 当日 daily log 更新（ai-dev/logs/2026/12-29.md）

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] **接线验证**：authored 值从 xdef → dsl → canonical → engine 诊断 → adapter ErrorBean 全链路非空（integration 断言）
- [x] **无静默跳过**：未声明 authored 值的回退行为显式测试（现行为钉住）
- [x] **Anti-Hollow Check**：audit 验证 authored 值真实消费（红绿矩阵）
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] roadmap Watch ① 关闭并在 roadmap 状态体现
- [x] roadmap WI13 状态更新（勾选需独立 closure audit）
- [x] `ai-dev/logs/` 收口条目已写入
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2705-wi13-nop-constraint-authored-metadata.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（不与其它计划产物混入）

## Closure

Status Note: WI13 全部交付物落地并经独立 closure audit PASS（auditor 自跑 job-my7dlqa8-130 fresh：443/0/0；四象限继承、回退行为、非法 severity 编译错、adapter i18n e2e 逐项实证）。roadmap Watch ① 关闭；WI11 conformance 前置就绪。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-13`（fresh session，未参与起草/执行；含执行前对计划本身的对抗审查，5 项 findings 已修）
- Evidence:
  - 元数据链路：Check final 字段 + equals/hashCode（ConstraintRule.java:39-121,93-106）；compiler ruleStack 继承（ConstraintDslLowerer:175/216/277-291，check 级逐属性覆盖 rule 级 innermost-out）；非法 severity → AUTHORED_METADATA_ILLEGAL（ConstraintCompileError.java:52）
  - engine 消费：RuleEvaluator.evalCheck:96-105 authored 消费；全 null → 精确旧行为（nop.constraint.check/ERROR/null constraintId，测试钉住）；obligationId 仍经 TraceIndex（设计不变）
  - adapter e2e：WARN 由 Default(100) 收集、description=i18n 解析文本、errorCode=authored code、constraintId param；ERROR fatal（TestConstraintIValidatorAdapter:252-292）
  - 审计者 fresh run：443/0/0（30+ 类；TestVisibility 6/0/0、TestImmutability 6/0/0、CompilerNegative 32/0/0 无回归）
  - 审计 Minor：commit/roadmap tick 为预期 coordinator 顺序（本 Closure 即其完成）
  - Deferred 分类：无 in-scope live defect 降级；zh-CN i18n 保持 WI4 follow-up
Follow-up:

- 无 remaining plan-owned work
## Non-Blocking Follow-ups

- zh-CN i18n 仍为 WI4 既有 follow-up。

