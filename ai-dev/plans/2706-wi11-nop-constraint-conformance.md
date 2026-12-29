# 2706 WI11 conformance suite

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI11 + M4 Exit Criteria）、`ai-dev/design/nop-constraint/04-runtime-and-integration.md`（§七 验证边界清单）、`ai-dev/design/nop-constraint/02-model-semantics.md`（§九 v1 边界）、`ai-dev/design/nop-constraint/05-proof-and-traceability.md`（§七 proof adapter 测试清单）
> Related: 全部前序计划（WI0–WI13，除 WI10 裁定不实施）

## Purpose

落地 roadmap WI11：conformance suite——把设计中的成功标准收敛为一个跨面测试集（单对象/嵌套/集合/量词/ref/focus/combinators、四值组合、facts/derived、authoring surface 形状、opaque 边界、xdef 负例、parity、adapter severity/i18n、XMeta alias/计算属性、projection、witness 重放/common witness/branch evidence、UNPROVABLE 原因），并输出覆盖报告。WI11 完成后仅剩 WI12 文档收口。

## Current Baseline

- WI0–WI13 全部落地（WI10 裁定不实施）：模块测试 443/0/0（30+ 测试类），各面已有逐面测试——conformance 的增量是**设计成功标准 → 现有测试的映射审计**：找出已覆盖（引用）、覆盖薄弱（补强）、遗漏（新增），而非重写。
- 各面已有测试锚点（部分）：组合表 TestCombinationTable 31；compiler 负例 32；parity 2；engine integration 3；adapter 9；xmeta 20；orm 24；projection 21；proof 43+18；authored metadata 9。
- 设计 §七（04）逐条清单与 §八（05）proof 清单是映射基准。
- 已知薄弱点（需映射审计确认）：`<when>` false/unknown 的 authoring 形状路径测试、`<check><filter>` filter-bean 谓词路径、Map focus CollectionCheck、`Set` kind 稳定顺序、union tag 导航——以映射审计结果为准。

## Goals

- 设计 §七/§八 每一条成功标准映射到具体测试（已存在 → 引用；缺失 → 新增），形成 coverage report（`ai-dev/generated/` 派生物或 plan 内表格）。
- 薄弱面补齐后全量绿（当前 443 基线 + 新增）。
- 跨面端到端：authoring XML → compiler → engine/adapter 与 compile → lower → proof adapter 两条链各有一条贯穿性 conformance 测试。

## Non-Goals

- 不新增产品行为；只补测试与（必要时）暴露的缺陷修复——执行中发现的 live defect 按指南升级为 Fix item 不得降级。
- 不做 zh-CN i18n 补齐（WI4 follow-up）；不做性能测试。

## Scope

### In Scope

- coverage report：设计 §七（04-runtime）与 §八（05-proof）逐条 → 测试类/方法映射表（放本 plan 或 `ai-dev/generated/conformance-coverage.md`，标注派生视图）。
- 映射审计驱动的补强测试（预期薄弱面，以审计实际结果为准）：
  - authoring 形状路径：`<when>` false/unknown、`<check><expr>`/`<check><filter>`、filter-bean `<filter>`（含 `<expr>` escape hatch）、`<aggregate>` count/sum/min/max、opaque expr runtime/proof 边界（经 XML 全链路而非手工 AST）；
  - 集合/导航：Map focus、Set 稳定顺序、union tag 导航、嵌套对象路径；
  - 跨链端到端：XML→compiler→engine→adapter（ErrorBean 断言）与 XML→compiler→lower→proof adapter（ProofResult/witness 断言）；
  - WI13 authored metadata 的 severity/i18n conformance 断言。
- 执行中发现的 live defect：升级为 Fix item（记录 root cause + 修复 + 回归测试）。

### Out Of Scope

- zh-CN i18n；性能；WI12 文档收口（独立计划）。

## Execution Plan

### Phase 1 - 映射审计与 coverage report

Status: completed
Targets: coverage report、缺口清单

- Item Types: `Proof`

- [x] 逐条映射设计 §七/§八 成功标准到现有测试（类.方法）
- [x] 输出 coverage report（含薄弱/缺失清单）
- [x] 缺口分级：新增测试 vs 已覆盖但需补强

Exit Criteria:

- [x] coverage report 覆盖设计 §七 全部条目与 §八 proof adapter 清单，无未映射条目
- [x] 薄弱/缺失清单逐条带处置决定（新增/补强/已覆盖引用）
- [x] coverage report 落点裁定已记录（本 plan 附录 vs `ai-dev/generated/`）并给出理由
- [x] `ai-dev/logs/` 更新

### Phase 1 Review裁定（2026-12-29 映射审计前审查）

- 覆盖报告落点：**本 plan 附录**（见下方 Coverage Report）。理由：该报告是逐条人工映射审计（需读测试源验证断言），`ai-dev/generated/README.md` 要求每个生成物带可重跑的生成命令/脚本，本报告无脚本化生成工作流；Scope 已允许"放本 plan 或 ai-dev/generated/"，取更简单的合规选项。
- 预判薄弱面核实结果（读源验证）：
  - `<when>` false/unknown：已有覆盖均为 builder AST 路径（TestCombinationTable / TestObligationCombination），**无 XML 全路径**（xdef 仅负例）→ WEAK，补 XML→compiler→engine。
  - `filter-bean` `<filter>`：lowering 已覆盖（TestConstraintFilterLowering，程序化 TreeBean）；**XML authored 全路径（含 `<expr>` escape hatch 经 parse）缺失** → 补 XML 路径。
  - `QueryBean.aggregates`：engine 语义已覆盖（TestSelectAggregateDerived）；**XML authored aggregate（derivedProperty/aggregate 形状）→ engine 未覆盖** → 补。
  - Map focus：ForEach-over-Map 已覆盖（TestCollections.testForEachMapIteratesByKeyWithKeyValue）；CollectionCheck over Map focus 需审计确认。
  - Set 稳定顺序：ForEach 已覆盖（testForEachSetStableOrderAndRef）；CollectionCheck over Set 补强。
  - union tag：仅 schema 层（TestXMetaConstraintSchema）；**engine 导航 union 分支缺失** → 补。
  - authored severity/i18n：覆盖好于预期（TestCheckAuthoredMetadata + TestEngineAuthoredDiagnostics + TestConstraintErrorBeanMapper + TestConstraintIValidatorAdapter.testAuthoredMetadataEndToEndThroughAdapter）→ 引用。

### Phase 2 - 补齐测试与缺陷处置

Status: completed
Targets: 测试（nop-constraint 各测试包）、（如有）缺陷修复

- Item Types: `Proof` / `Fix`（如有 live defect）

- [x] 按 Phase 1 清单补齐缺失/薄弱测试
- [x] 跨链端到端 conformance 测试两条
- [x] （如有）live defect 修复 + 回归测试（3 项，见上方 Phase 2 执行发现的 live defect）
- [x] 全量回归

Exit Criteria:

- [x] Phase 1 清单全部处置完成（新增测试通过；如发现 live defect：root cause + Fix + 回归测试，不得降级）
- [x] 跨链端到端两条 conformance 测试通过（TestConformanceAuthoringXml.testEndToEndXmlToErrorBeansThroughAdapter；TestConformanceProofXml.testXmlAuthoredWhenFalseProvesThroughFullChain）
- [x] 全量测试绿（nop-constraint 462/0/0，基线 443 + 新增 19；nop-orm-constraint 24/0/0；nop-xlang 928/0/0）
- [x] 编译与测试经 nop-ib check 通过；`scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] No owner-doc update required（行为对齐设计 04 §七 authoring-surface 既有契约，属实现缺口修复）
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1/2 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] M4 Exit Criteria 的 conformance 面达成（M4 整体需 WI12）
- [x] **接线验证**：两条跨链端到端 conformance 测试（authoring→runtime 与 authoring→proof）
- [x] **无静默跳过**：coverage report 无"跳过"条目；每条成功标准要么有测试要么有明确 N/A 依据
- [x] **Anti-Hollow Check**：audit 抽查 conformance 测试真实性（断言非恒真）
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] roadmap WI11 状态更新（勾选需独立 closure audit）
- [x] `ai-dev/logs/` 收口条目已写入
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2706-wi11-nop-constraint-conformance.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（不与其它计划产物混入）

## Closure

Status Note: WI11 全部交付物落地并经独立 closure audit PASS（auditor 自跑 job-my8b0mnw-174 fresh：462/0/0；coverage report 52 条逐行核对 41/4/5/2；3 个 live defect 修复均有"无修复即红"的回归测试；两条跨链端到端 conformance 全链路断言）。conformance 面达成，M4 差 WI12 文档收口。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-11`（fresh session，未参与起草/执行）
- Evidence:
  - Coverage report 52 条（04 §七 43 + 05 proof 9）：COVERED 41/WEAK 4/MISSING 5/N-A 2（均带设计引证）；抽查 7 个锚点测试真实断言
  - 3 个 live defect（Fix 处置，未降级）：① ConstraintFilterLowerer filter `<expr>` escape hatch 源经 ExprEvalAction.getExpr().display() 恢复 + safe-nav 归一（原静默恒假）；② ExprEvaluator.evalVar 补 derived 名解析（原静默 UNKNOWN）；③ ExprEvaluator.bindScope 先绑 focus 属性（原 bare name→null→false）。各有失败即红的回归测试（audit 逐条 reasoning 核对）
  - 两条跨链端到端：Chain A XML→compiler→engine→adapter→collector（ErrorBean code/severity/resolved/dataPath/constraintId/obligationId/sourceLocation 断言）；Chain B XML→compiler→lowerer→ReferenceProofAdapter（PROVED 参数枚举/VIOLATED witness+branchStatuses/UNPROVABLE(UNSUPPORTED_EXPR)）
  - 审计者 fresh run：462/0/0 + nop-orm-constraint 24/0/0（job-my8b0mnw-174/-175）
  - Coverage report 位置裁定（plan 附录而非 ai-dev/generated——无再生脚本）已记录
  - Deferred 分类：无 in-scope live defect 降级；3 个 defect 全部 Fix + 回归
Follow-up:

- 无 remaining plan-owned work
## Non-Blocking Follow-ups

- conformance report 持续再生的脚本化：optimization candidate。


## Coverage Report（Phase 1 交付，派生视图）

> 派生视图，以 `ai-dev/design/nop-constraint/04-runtime-and-integration.md` §七 与 `ai-dev/design/nop-constraint/05-proof-and-traceability.md` §七/§八 为准。逐行经读测试源验证（2026-12-29）。图例：COVERED=引用现有测试；WEAK=已有测试但断言路径不达设计条目；MISSING=无测试；N/A=带设计引文的 v1 边界外。再生成方式：人工映射审计（无脚本），设计条目变更时重审。

### 04-runtime §七

| # | 设计条目 | 状态 | 测试锚点 / 处置 |
|---|---------|------|----------------|
| 1 | 纯求值：单对象 | COVERED | core/engine/TestEngineIntegration.testDemoModelEvaluatesEndToEnd |
| 2 | 纯求值：嵌套对象 | COVERED | core/engine/TestEngineNav.testFocusMovesThisAndPrefixesPath + testArraysAreSequencesForNavigation |
| 3 | 纯求值：集合整体 | COVERED | core/engine/TestCollections.testCollectionCheckSize |
| 4 | 纯求值：ForEach | COVERED | core/engine/TestCollections.testForEachElementDataPathAndIndexVar |
| 5 | 纯求值：空集合 | COVERED | core/engine/TestCollections.testForEachEmptyIsSatisfiedMissingNullNotApplicable |
| 6 | 纯求值：Missing/Null | COVERED | core/engine/TestEngineNav.testPresencePoliciesDistinguishMissingNullBlankEmpty + testMissingPropertyIsMissingNotANullValue |
| 7 | 纯求值：Unique | COVERED | core/engine/TestCollections.testCollectionCheckUniqueIdentityAndKey（+ UniqueIgnoreNull/KeyMissingPolicies） |
| 8 | 纯求值：AnyOf/ExactlyOne/Not | COVERED | core/engine/TestCombinationTable.testAnyOf* / testExactlyOne* / testNot* |
| 9 | 纯求值：Ref | COVERED | core/engine/TestEngineNav.testRefAppliesFragmentWithCallerArgs + testRefUnknownSetIdIsUnknown |
| 10 | 纯求值：Let | COVERED | core/engine/TestEngineNav.testLetBindingAndParamResolution |
| 11 | 纯求值：Cases | COVERED | core/engine/TestCombinationTable.testCases* |
| 12 | 语义：RuleResult 四值组合 | COVERED | core/engine/TestCombinationTable（全表）+ model/TestRuleResultProjection |
| 13 | 语义：ExactlyOne SATISFIED+UNKNOWN | COVERED | core/engine/TestCombinationTable.testExactlyOneSatisfiedPlusUnknownIsUnknown + testExactlyOneZeroPlusUnknownIsUnknown |
| 14 | 语义：When/Cases NOT_APPLICABLE | WEAK | TestCombinationTable.testWhenGuardFalseIsNotApplicable 走 builder AST；设计条目属 authoring surface——补 XML 全路径 → conformance/（Phase 2） |
| 15 | 语义：Focus | COVERED | core/engine/TestEngineNav.testFocusMissingOrNullTargetIsNotApplicable + testFocusNonObjectTargetIsUnknown + testFocusDataPathPrefix |
| 16 | 语义：Select/Aggregate | COVERED | core/engine/TestSelectAggregateDerived.testCountFilteredSelect + testAggregateSumMinMax（XML authored 形状见 #21） |
| 17 | 语义：FactCall UNKNOWN | COVERED | core/engine/TestFacts.testAllNonValueStatusesMapToUnknown + testNoResolverConfiguredIsUnknown |
| 18 | 语义：derived property | COVERED | core/engine/TestSelectAggregateDerived.testDeclaredDerivedPreferredOverResolver + testDerivedCycleAtRuntimeIsUnknown |
| 19 | authoring：`<when>` false/unknown（XML 路径） | MISSING | xdef 仅有负例；builder AST 已有（#14）→ 新增 conformance XML→compiler→engine 测试 |
| 20 | authoring：`<check><expr>`/`<check><filter>` 子节点（XML 路径） | MISSING | lowering 已有（TestConstraintFilterLowering 程序化 TreeBean；TestConstraintExprLowering 单点）；XML parse→compile→engine 全路径无 → 新增 |
| 21 | authoring：filter-bean `<filter>` 含 `<expr>` escape hatch（XML 路径） | MISSING | escape hatch lowering 已有（TestConstraintFilterLowering.testExprEscapeHatchLowersToOpaque）；XML authored 全路径无 → 新增 |
| 22 | authoring：`QueryBean.aggregates` count/sum/min/max 形状 | WEAK | engine 语义 #16 已覆盖；XML `<derivedProperty><aggregate aggFunc=...>` authored 形状→engine 无 → 新增 |
| 23 | authoring：opaque expr runtime/proof 边界 | WEAK | runtime 已覆盖（TestOpaqueExpr 全套，builder AST）；XML authored opaque（方法调用 expr）经 compile+engine+proof 无 → 新增（proof 侧 UNPROVABLE(UNSUPPORTED_EXPR) 引用 TestProofAdapterCapability.testCanSolveFalseForUnsupportedConstructs + TestTotalLowering） |
| 24 | compiler 负例：ref 缺失/环/arg | COVERED | core/TestConstraintModelCompilerNegative.testUnknownRefSetIsRejected / testRefCycleIsRejected / testRefUnknownArgIsRejected / testRefMissingRequiredArgIsRejected |
| 25 | compiler 负例：subject type 不匹配 | COVERED | TestConstraintModelCompilerNegative.testSubjectTypeMismatchIsRejected（+ testDynamicSubjectTypeIsAllowed） |
| 26 | compiler 负例：`Not` 非 pure | COVERED | TestConstraintModelCompilerNegative.testNotOfWhenIsRejectedAsImpure + testNotOfImpureRefIsRejected |
| 27 | compiler 负例：缺 LoweringRule | COVERED | core/proof/TestRegistryCoverage（registry 全覆盖守卫） |
| 28 | compiler 负例：表达式类型错误 | COVERED | TestConstraintModelCompilerNegative.testNonBooleanLiteralInBoolPositionIsRejected + testFactResultMismatchIsRejected + testDerivedTypeMismatchIsRejected |
| 29 | compiler 负例：fact/derived 声明不匹配 | COVERED | TestConstraintModelCompilerNegative.testUnknownFactCallIsRejected / testFactArgMismatchIsRejected / testDerivedUnknownDependencyIsRejected |
| 30 | builder/XML parity（同 plan；同错同拒） | COVERED | core/TestConstraintModelParity.testXmlAndDraftProduceFieldEqualPlans + testXmlPathIsCompilerInputWired |
| 31 | adapter：severity/fatal | COVERED | nop/TestConstraintIValidatorAdapter.testFatalSeverityThrowsAndIsNotCollected + testWarnAndInfoAreCollectedByFatalCollector100 |
| 32 | adapter：collector 抛异常 | COVERED | TestConstraintIValidatorAdapter.testCollectorExceptionPropagatesUnswallowed + nop/TestConstraintErrorBeanMapper.testCollectorAddErrorThrowsPropagatesThroughMapper |
| 33 | adapter：i18n（code!=messageKey、未解析 key fallback、setResolved 防重译） | COVERED | TestConstraintErrorBeanMapper.testI18nMessageKeyResolvedNotCodeTranslation + testUnresolvedMessageKeyFallsBackToTemplate + testListCollectorDoesNotResolveErrorBean |
| 34 | adapter：ErrorBean.loc / details | COVERED | TestConstraintErrorBeanMapper.testMappingRowByRow 断言 sourceLocation 与 causes→details 递归映射；跨链 E2E 复核通过（Phase 2 复核裁定） |
| 35 | adapter：UNKNOWN 的 FAIL_CLOSED/INDETERMINATE | COVERED | TestConstraintIValidatorAdapter.testFailClosedUnknownSynthesizesUnknownViolation + testIndeterminateUnknownKeepsNoSyntheticViolation |
| 36 | XMeta：alias / 计算属性 / optional/null | COVERED | xmeta/TestXMetaConstraintSchema（kind/member 映射全套）+ TestXMetaPropertyResolver + TestXMetaEngineIntegration.testEngineNavigatesBeanPropertyAndAlias / testEngineEvaluatesResolverComputedProperty |
| 37 | XMeta：union tag（engine 导航） | WEAK | schema 层 COVERED（TestXMetaConstraintSchema union kind/tag/branches/elementType）；engine 经 union 分支导航无 → 新增 |
| 38 | projection：纯/确定性/DTO 路径/proof 边界 | COVERED | projection/TestProjectionEvaluator + TestProjectionIntegration + TestProjectionParse |
| 39 | proof adapter：witness 重放 | COVERED | core/proof/TestWitnessReplay + TestProofAdapterIntegration.testFullChainViolatesAndReplays |
| 40 | proof adapter：common witness | COVERED | core/proof/TestCommonWitness |
| 41 | proof adapter：branch evidence | COVERED | core/proof/TestObligationCombination（branchStatuses/causes）+ TestWitnessReplay |
| 42 | proof adapter：UNPROVABLE 原因 | COVERED | core/proof/TestProofAdapterCapability.testUnsupportedSolveReturnsExplicitUnprovable + TestTotalLowering（OpaqueExpr→UNSUPPORTED_EXPR） |
| 43 | proof adapter：引擎能力边界 | COVERED | core/proof/TestProofAdapterCapability.testCanSolveFalseForUnsupportedConstructs + testAndSplitsAcrossTwoAdapterInstances |

### 05-proof §七（扁平 catalog 与兼容）与 §八（v1 proof 边界）

| # | 设计条目 | 状态 | 测试锚点 / 处置 |
|---|---------|------|----------------|
| N1 | 无 `constraint-dsl.xdef`；无扁平 catalog | N/A | 设计 05 §七 明示 nop-entropy 当前没有 constraint-dsl.xdef；WI10 裁定不实施（roadmap 2706-12-29）——无测试对象 |
| N2 | presence/比较/算术/Size/Unique/Sorted | COVERED | TestEngineNav.testCompareOps + testArithmetic + TestCollections.testCollectionCheckSize/Unique/Sorted + TestTotalLowering.testAggregateCompareEqLowersToEqWithEmbeddedAggregate |
| N3 | Focus/Fact assumption/Select/Aggregate/derived | COVERED | TestEngineNav.testFocus* + TestFacts + TestSelectAggregateDerived |
| N4 | AnyOf/ExactlyOne/Not/When/Cases 整体求解或 UNPROVABLE | COVERED | core/proof/TestObligationCombination + TestProofAdapterCapability |
| N5 | ForEach 的 RuleForAll + QuantifierForAll/Exists | COVERED | core/proof/TestObligationLoweringShapes + TestTotalLowering.testForEachLowersToRuleForAll + testQuantifierLowersPerKind |
| N6 | witness 重放/common witness/branch evidence/origin chain | COVERED | TestWitnessReplay + TestCommonWitness + core/proof/TestOriginChain + TestDiagnosticObligationId + TestObligationIdStability |
| N7 | v1 不承诺项（递归 fragment/远程事实/有界搜索 PROVED 等） | N/A | 设计 05 §八 "v1 不承诺"；TestProofAdapterCapability.testCanSolveFalseForUnsupportedConstructs 锚定边界 |
| N8 | 跨链 E2E：XML→compiler→engine→adapter→ErrorBeans | MISSING | 既有 E2E 分散（adapter.testIntegrationCompileModelToCollector 为 builder AST）；贯穿 XML 资源的链 A 无 → Phase 2 新增 |
| N9 | 跨链 E2E：XML→compiler→lower→proof adapter | MISSING | TestProofAdapterIntegration 全链但 builder AST 单 check；贯穿 XML 资源的链 B 无 → Phase 2 新增 |

**统计**：52 条目——COVERED 41（含 Phase 2 复核升格的 #34）· WEAK 4（#14/22/23/37）· MISSING 5（#19/20/21/N8/N9）· N/A 2（N1/N7，带设计引文）。处置：WEAK/MISSING 全部进 Phase 2；N/A 不补测试。

### Phase 2 执行发现的 live defect（均已在 nop-constraint 内修复 + 回归测试）

1. **Filter `<expr>` escape hatch 源文本丢失**（ConstraintFilterLowerer）：`query/filter.xdef` 的 `<expr>` std domain 在 parse 时把文本编译成 `ExprEvalAction` 存于 `body` attr，lowerer 只读 `value`/`src` attr → 降到 opaque 占位符 `"expr"`/`"null"`，谓词恒假且静默。修复：从 `ExprEvalAction.getExpr().display()` 恢复源文本。回归：TestConformanceAuthoringXml.testCheckFilterExprEscapeHatchViaXml + TestConstraintFilterLowering 既有用例不回归。
2. **声明 derived property 的裸标识符在 engine 中解析为 UNKNOWN**（ExprEvaluator.evalVar）：ConstraintExprLowerer 把声明 derived 名作为 scope name 降为 `ValueExpr.Var`，但 evalVar 只解析 $this/$root/let 局部/params → XML 表达式引用 derived aggregate 恒 UNKNOWN。修复：evalVar 末尾回退 `st.findDerived(name)` → `derivedValue(...)`。回归：TestConformanceAuthoringXml.testAggregatesCountSumMinMaxViaXml。
3. **Opaque 求值缺 focus 属性绑定**（ExprEvaluator.bindScope）：filter-bean `<expr>` 约定 element-relative 裸名（FilterBeanExpressionCompiler 语义），但 XLang opaque 编译/求值只绑定 `$this`/`$root`/词法/params → 裸名静默为 null→false。修复：bindScope 先绑定 focus 属性名（Map 直接绑定；bean 经 property resolver），$this/$root/词法/params 保持优先。回归：TestConformanceAuthoringXml.testOpaqueExprEvaluatesAtRuntimeViaXml（`items.size() >= 0`）。

以上均为 nop-constraint 模块内修复，未触碰 nop-xlang/nop-xdefs（filter.xdef 的 std-domain 行为本体未改）。
