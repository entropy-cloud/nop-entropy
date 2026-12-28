# 2698 WI3 nop-constraint ConstraintEngine v1

> Plan Status: completed
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI3 + M1 Exit Criteria）、`ai-dev/design/nop-constraint/02-model-semantics.md`（§一/§五/§六/§七/§八）、`ai-dev/design/nop-constraint/04-runtime-and-integration.md`（§一.3/§一.4/§二/§六/§七）
> Related: `ai-dev/plans/2696-wi1-nop-constraint-core-model.md`（completed）、`ai-dev/plans/2697-wi2-nop-constraint-dsl-compiler.md`（completed）

## Purpose

落地 roadmap WI3：`ConstraintEngine` 纯求值器 v1——在内存对象树上对 canonical `ConstraintModel` 求值，产出 `ConstraintResult`（`RuleResult` 四值组合表 + 公开轴投影 + 诊断），覆盖全部 rule AST 变体、presence/null/empty、集合三层语义、`Select`/aggregate、derived property、`FactCall`/`IFactResolver` 的 UNKNOWN 语义、`OpaqueExpr` 的 XLang 回退求值、确定性顺序与去重、limits。WI4 adapter 与 WI5 SPI 适配在其上构建。

## Current Baseline

- WI1/WI2（completed）：canonical AST 全变体 + compiler（dsl/draft 同 pass）+ parity 全绿（107/0/0）；`OpaqueExpr` 携带 source + `TypeRef`，运行时求值载体（XLang `IEvalAction` 绑定）尚未实现（WI2 明确遗留 WI3）。
- `RuleResult` 四值与投影映射已实现并有测试（WI1）；组合表求值逻辑（02 §5.2）属本计划。
- `IConstraintSchema`/`IPropertyResolver` 接口尚不存在（roadmap 归 WI5 交付）；但 engine 导航（成员访问、collection element type、union tag）依赖只读 schema facade——本计划需在 core 引入这两个 SPI 接口 + 面向测试/普通 Java 对象的默认实现（XMeta/ORM 适配仍归 WI5）。
- `FilterBeanEvaluator`（nop-core）可在 `IVariableScope` 上执行 filter-bean；运行时优先执行 canonical AST（02 §3.1 单语义源），filter 的 `<expr>` escape hatch 与 opaque expr 走 XLang 编译（04 §1.4）。
- Nop XLang：`XLang.newCompileTool().compileSimpleExpr(loc, text)`（或 `SimpleExprHelper.compileSimpleExpr`，nop-xlang `expr/SimpleExprHelper.java:26-27`）把表达式源文本编译为 `ExprEvalAction`；求值 scope 需 `allowUnregisteredScopeVar(true)`，root 绑定 `$this`/`$root`/params/Let/元素变量；XLang 运行时异常/null 一律包成 UNKNOWN（不抛穿）。
- `ConstraintValidationContext` 类型尚不存在；设计 02 §八定义其字段（params/locale/facts/collectionStrategy/unknownPolicy/limits/serviceContext/evalContext）。
- nop-ib 验证链路与 surefire 的 stale-artifact 教训（plan 2697 audit）：涉及 nop-xdefs/xdef 的验证必须确认 `~/.m2` artifact 新鲜。

## Goals

- `ConstraintEngine.validate(value, model, context)` 纯函数式求值：只读输入、只返回 `ConstraintResult`；无 ThreadLocal、无副作用。
- 02 §5.2 组合表逐条实现并有红绿测试（含 `NOT_APPLICABLE` 不参与 AnyOf/ExactlyOne 计数、ExactlyOne 的 SATISFIED+UNKNOWN→UNKNOWN）。
- 集合三层（整体 CollectionCheck / 元素 ForEach / 布尔量词 Quantifier）与空集合、Missing/Null 语义逐条落地。
- 确定性：violation 顺序稳定（severity 降序 → dataPath → code → obligationId）、去重键 `(obligationId, dataPath, code)`。
- limits：maxErrors/maxDepth/timeout 生效（超限 → UNKNOWN，不无限递归、不挂起）。

## Non-Goals

- adapter（WI4）、XMeta/ORM 适配实现与 `nop-orm-constraint` 模块（WI5）、proof（WI6+）、projection（WI9）。
- 不执行 `QueryBean`/SQL；不读 XML（canonical plan 是唯一运行时输入）。
- 不实现递归 fragment 不动点、`$parent` 导航、`AVG`（02 §九 v1 边界外）。
- 不做 i18n 解析与 ErrorBean 映射（`toErrorBeans()`/`toCollector()` 归 WI4 adapter 面）。

## Scope

### In Scope

- **值模型**（`io.nop.constraint.core.value` 或 core 内合适包）：`ConstraintValue` 包装（MISSING/NULL/SCALAR/OBJECT/SEQ/SET/MAP/UNION 的运行时判定），基于 raw Java 值 + `IConstraintSchema`；`Missing`/`Null`/`blank`/`empty` 四概念分离（02 §一）。
- **SPI 接口**（core）：`IConstraintSchema`/`IPropertyResolver` 的接口定义归本计划（engine 导航前置）；WI5 交付其 XMeta/ORM 实现——此解释已记入 roadmap WI5 条目。`IConstraintSchema`（kindOf/members/elementType/keyType/unionTag/branches/propertyType/isOptional/isNullable，02 §2.1）、`IPropertyResolver`（逻辑属性名/alias/计算属性解析）；core 提供 plain-Java-object 默认实现（bean/Map 属性 + 集合判定），供引擎默认与测试使用（XMeta/ORM 适配归 WI5）。
- **context**：`ConstraintValidationContext`（builder 构造；params/locale/facts/collectionStrategy COLLECT_ALL|FAIL_FAST/unknownPolicy INDETERMINATE|FAIL_CLOSED/limits{maxErrors,maxDepth,timeout}/serviceContext/evalContext）+ `IFactResolver`/`FactResult`（VALUE/MISSING/ERROR/PENDING/TIMEOUT/CANCELLED → 除 VALUE 外 UNKNOWN）。`IFactResolver` 为同步 `resolve(name,args)`；`validateAsync` 依赖 `default CompletionStage<FactResult> resolveAsync(name,args)`（默认返回 `completedFuture(同步结果或 PENDING)`），异步事实实现方 override 它——`validateAsync` 对 PENDING 经该 stage 等待。
- **schema 解析**：`ConstraintModel.schema` 是 String 引用而 WI1 无 schema 对象字段（live 已核实），context 增加 `schemaResolver`（`Function<String, IConstraintSchema>` 或等价小接口）显式携带——engine 由它把 schema id 解析为 `IConstraintSchema`；未提供且 schema 引用非空 → fail-fast `UNKNOWN`+诊断（WI5 提供 XMeta resolver；W3 测试用 identity/plain resolver）。不违反纯求值（context 显式传递）。
- **engine**（`io.nop.constraint.core.engine` 或 core 内合适包）：`ConstraintEngine.validate/validateAsync`；
  - rule 求值：Check/AllOf/AnyOf/ExactlyOne/Not/When/Cases/Let/Ref/Focus/ForEach/CollectionCheck（02 §5.2 全部组合规则，含诊断 cause 语义：AnyOf 保留 branch causes、ExactlyOne 区分零/多满足、Not 带被否定 origin）；
  - 表达式求值：BoolExpr/ValueExpr 全变体（Nav 按 PathSegment Property/Index/Key；presence 四 policy；TypeOf；Quantifier ALL/ANY/NONE 及空集合/Missing domain 语义；AggregateCompare）；`OpaqueExpr` 经 XLang `IEvalAction`（懒编译缓存于 engine 侧，编译失败 → UNKNOWN + 诊断）求值；`FactCall`/`FactBool` 唯一事实入口；
  - `Select`/`Aggregate`（COUNT/SUM/MIN/MAX；忽略 Null/Missing；空集合 SUM=0、MIN/MAX=Missing；domain Missing/Null → UNKNOWN；where UNKNOWN → UNKNOWN）；
  - derived properties（按声明定义求值，优先于 resolver；resolver 仅在无声明时使用）；
  - 集合：Size/Unique/Sorted/Distinct（02 §6.3 参数：ignoreNull/keyMissing/equivalence、comparator/direction/nullPolicy；violation 路径是集合路径 + params 带 index/key）；
  - 确定性与去重（04 §六）：排序、去重键、ForEach 元素顺序（Seq index/Map key/Set 稳定顺序）、`(setId, focus, args)` memoization（可选，不改变顺序）；
  - limits：maxDepth 超限 → UNKNOWN；maxErrors（FAIL_FAST 提前终止）；timeout 超限 → UNKNOWN；
  - `RuleResult` 组合表 + 投影（复用 WI1 枚举）；`ConstraintResult` summary 统计。
- 测试（02 §八 / 04 §七 的 engine 面）：单对象/嵌套/集合整体/ForEach/空集合/Missing/Null/Unique/Ref/Focus/AnyOf/ExactlyOne/Not/Cases/Let；组合表全组合抽样红绿；Select/aggregate；FactCall UNKNOWN 全状态；derived；OpaqueExpr 回退与编译失败 UNKNOWN；确定性顺序/去重；limits 三项；`validateAsync` 对异步事实等待、同步入口 PENDING→UNKNOWN。

### Out Of Scope

- `ConstraintIValidatorAdapter`/ErrorBean/i18n/severity 映射（WI4）；`XMetaConstraintSchema`/ORM（WI5）；obligation lowering（WI6）；projection（WI9）。

## Execution Plan

### Phase 1 - 值模型、SPI 接口、context 与基础求值

Status: completed
Targets: core（value/schema/context/facts 基础设施）、engine 标量与对象路径

- Item Types: `Feature`

- [x] `IConstraintSchema`/`IPropertyResolver` 接口 + plain-object 默认实现
- [x] `ConstraintValue` 值包装与 MISSING/NULL/SCALAR/OBJECT/SEQ/SET/MAP/UNION 判定
- [x] `ConstraintValidationContext` + `IFactResolver`/`FactResult` + limits
- [x] Nav/PathSegment、presence 四 policy、IsNull/IsMissing、TypeOf、Compare、Arith、Let、Var 解析（$this/$root/params/Let/元素变量）
- [x] Check/When/Let/Focus 求值 + 诊断生成（dataPath/constraintId/severity/source）

Exit Criteria:

- [x] 单对象/嵌套对象/路径导航/presence 四 policy/TypeOf/比较算术的引擎测试通过（含 Missing vs Null vs blank vs empty 区分断言）
- [x] When guard false→NOT_APPLICABLE、unknown→UNKNOWN、true→body（组合表前 3 行）
- [x] FactCall 五状态映射 UNKNOWN 逐状态断言；同步入口 PENDING 不阻塞
- [x] 编译与测试经 nop-ib check 通过
- [x] No owner-doc update required（实现 `02/04` 已定稿语义）
- [x] 当日 daily log 更新

### Phase 2 - 组合子、集合三层、Select/aggregate、derived 与确定性

Status: completed
Targets: engine 组合子/集合/聚合/derived/limits、全量测试

- Item Types: `Feature`

- [x] AllOf/AnyOf/ExactlyOne/Not/Cases/Ref（capture-avoiding 参数求值；memoization 未实现，见 Non-Blocking Follow-ups）
- [x] ForEach（元素 subject=CURRENT、元素 dataPath、Seq/Map/Set 顺序）与 Quantifier（ALL/ANY/NONE，domain Missing/Null→UNKNOWN）
- [x] CollectionCheck：Size/Unique/Sorted/Distinct 全参数语义；violation 集合路径 + params
- [x] Select/Aggregate（COUNT/SUM/MIN/MAX）与 AggregateCompare；derived properties 求值（声明优先、resolver 兜底）
- [x] OpaqueExpr XLang 回退求值（懒编译缓存；编译失败→UNKNOWN+诊断）；filter `<expr>` escape hatch 一致路径
- [x] 确定性排序 + 去重键 + maxDepth/maxErrors/timeout。timeout 契约：入口一次性取 deadline（nanoTime）；在既定 yield points 检查——每个 rule/BoolExpr 节点求值前 + Quantifier/ForEach/Aggregate 每元素迭代前；只约束 engine 内部工作，`OpaqueExpr` 的 XLang 执行与 `IFactResolver` 自身超时（FactResult.TIMEOUT）属信任边界（javadoc 注明）
- [x] `validateAsync`（异步事实等待）与同步 PENDING→UNKNOWN
- [x] 全量引擎测试（Goals 清单逐项）；`isValid()`：`NOT_APPLICABLE`→true、`UNKNOWN`→false、`VIOLATED`→false 显式断言；去重把 null `obligationId` 视为独立桶（不与已分配 id 的诊断合并，避免 WI8 引入稳定 id 后语义漂移）

Exit Criteria:

- [x] 02 §5.2 组合表逐行红绿测试通过（AnyOf/ExactlyOne 含 NOT_APPLICABLE 不计数、SATISFIED+UNKNOWN→UNKNOWN；Cases 多 guard true→VIOLATED）
- [x] 集合语义：`ALL([])=true/ANY([])=false/NONE([])=true`、`ForEach([])`→SATISFIED、`ForEach(Missing/Null)`→NOT_APPLICABLE、CollectionCheck(Missing/Null)→NOT_APPLICABLE、Size([])=0、Unique/Sorted violation 路径与 params 断言
- [x] Select/Aggregate 边界：空集合 SUM=0、MIN/MAX=Missing、domain Missing/Null→UNKNOWN、where UNKNOWN→UNKNOWN
- [x] derived：声明定义优先于 resolver；resolver-only 计算属性可求值
- [x] OpaqueExpr：可求值源文本得到值；编译失败→UNKNOWN+诊断（不抛穿）
- [x] 确定性：同输入两次求值诊断序列相等；去重键命中合并；severity 降序→dataPath→code→obligationId 排序断言
- [x] limits：maxDepth 超限→UNKNOWN、maxErrors(FAIL_FAST) 提前终止、timeout→UNKNOWN
- [x] validateAsync 等待异步事实后完成；同步入口 PENDING→UNKNOWN 不阻塞
- [x] M1 引擎部分用例（roadmap M1 Exit Criteria 的 engine 面）逐条对应测试通过
- [x] 编译与测试经 nop-ib check 通过；`scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] No owner-doc update required
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1/2 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] **接线验证**：TestEngineIntegration 3/3——manager.compile → engine.validate 全链路（audit file:line 核对）
- [x] **无静默跳过**：未知 AST 变体 IllegalStateException fail-fast（ExprEvaluator:116/224/265）；OpaqueExpr 失败→UNKNOWN+诊断不抛穿（TestOpaqueExpr 8/0/0）
- [x] **Anti-Hollow Check**：audit 逐 file:line 核对组合表红绿矩阵与集合边界；无空方法体（hollow scan 0 findings）
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0（executor + auditor 双跑 0 findings）
- [x] M1 引擎面达成（roadmap M1 Exit Criteria 的 engine 用例面全部对应测试通过）；M1 整体待 WI4/WI5 完成后在 roadmap 宣告
- [x] roadmap WI3 状态更新（独立 closure audit PASS，见 Closure）
- [x] `ai-dev/logs/` 收口条目已写入（2026-12-28 条目，memoization 降级如实记录）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2698-wi3-nop-constraint-engine.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（不与其它计划产物混入）

## Closure

Status Note: WI3 全部交付物落地并经独立 closure audit PASS（auditor 自跑 job 独立复现 210/0/0，21 类全绿；nop-xlang 无回归）。组合表逐行、集合边界、诊断 cause/确定性/去重、limits 三项、purity、integration 链路全部实证。
Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-3`（fresh session，未参与起草/执行）
- Evidence:
  - 组合表 TestCombinationTable 31 用例逐行核对 02 §5.2（file:line 引用见审计消息）；集合边界（空/缺失/null）与 Focus/CollectionCheck NA 语义逐条 PASS
  - 确定性/去重：EngineState:239-260 + ConstraintEngine:80-108（null obligationId 独立桶）；TestDeterminism 排序与桶隔离断言
  - Purity：grep 无 ThreadLocal/模型变更；未知 AST 变体 IllegalStateException fail-fast（ExprEvaluator:116/224/265）；OpaqueExpr 失败→UNKNOWN 不抛穿；limits 三项（TestLimits depth/FAIL_FAST/timeout）
  - 接线验证：TestEngineIntegration 3/3——manager.compile(demo) → engine.validate 全链路 + 确定性重复断言
  - 审计者独立 fresh run：exit 0，run=210 failed=0 errors=0；TestXDefParse 5/0/0 无回归
  - Deferred 裁定：memoization 降级 watch-only（Non-Blocking Follow-ups 已记录 Why-Not-Blocking，TestDeterminism 钉住）
  - Watch（移交后续 WI）：W1 = WI2 authoring 的 check id/code/message/severity 未进 canonical Check 类型，engine 统一 `nop.constraint.check`；已通知 WI4 executor 适配 null code，roadmap 记录 watch 项（WI11 conformance 需 per-check code，届时以小型 Fix WI 收口）
Follow-up:

- W1 authored-code carriage：roadmap watch 项（WI11 前以 Fix WI 收口）
- zh-CN/多语言 i18n 面归 WI4 follow-up
## Non-Blocking Follow-ups

- `(setId, focus, args)` memoization：已裁定 watch-only residual（2026-12-28；不改变语义仅影响性能，TestDeterminism 钉住确定性不受影响）。
- W1 authored-code carriage（见 Closure Watch）。

  - 裁定（2026-12-28，WI3 executor）：未实现 memoization，降级为 watch-only residual——Ref fragment 每次直接求值，语义与诊断顺序不受影响（TestDeterminism/testSharedRefDuplicateDiagnosticsCollapse 钉住）。
