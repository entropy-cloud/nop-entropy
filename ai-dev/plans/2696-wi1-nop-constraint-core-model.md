# 2696 WI1 nop-constraint core model 与 builder

> Plan Status: completed
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI1）、`ai-dev/design/nop-constraint/01-architecture-baseline.md`、`ai-dev/design/nop-constraint/02-model-semantics.md`
> Related: `ai-dev/plans/2695-wi0-nop-constraint-scaffold.md`（依赖，须先完成）

## Purpose

落地 roadmap WI1：在 `nop-constraint` 模块中实现 core 类型集合（canonical plan、rule/expression AST、outcome 轴、subject/quantifier、fact/derived 声明）与 `ConstraintModelBuilder`（只产出 `ConstraintModelDraft`），全部不可变/freeze，配套程序化模型单测。不含 compiler（WI2）、engine（WI3）。

## Current Baseline

- `nop-constraint` 模块骨架已由 plan 2695 建立（WI0）：包 `io.nop.constraint.model`、`core`、`xdef`、`nop`、`projection` 存在；`ConstraintDslModel` 骨架在 `model.dsl`。
- `ConstraintModel` 是唯一 canonical artifact（设计 01 第二节）；`ConstraintModelDraft` 不是 canonical plan，canonical 构造器不公开；`ConstraintModelBuilder` 只产出 draft。
- Rule AST / BoolExpr / ValueExpr / Quantifier / Presence / 组合值定义在 `02-model-semantics.md` 第一、三、四、五节；本计划只建类型结构，四值组合表逻辑归 WI3。
- `AbstractComponentModel` 提供 freeze/location；`IComponentModel` 无 `toNode()`（WI0 已实证，`toNode()` 是普通方法不是 override）。
- `RuleResult` 组合表（02 第五节 5.2）在 WI3 的 engine 中使用；WI1 需要 `RuleResult` 枚举本身。

## Goals

- canonical 类型可实例化（仅限同包）、不可变、线程安全；canonical 构造器与静态工厂一律 package-private，不暴露 public 工厂——WI2 的 compiler 是唯一能把 `ConstraintModelDraft` 变成 canonical plan 的公共入口，该约束在类型层成立。
- `ConstraintModelDraft` 直接持有 canonical AST 节点类型（经 package-private 工厂构造）；不引入第二套 draft 节点层，WI2 不需要 draft→canonical 映射。
- canonical `ConstraintModel` 等计划层类型是普通不可变值对象，不继承 `AbstractComponentModel`（那是 xdef DTO 用的基类，WI0 的 `ConstraintDslModel` 已用）。
- `ConstraintModelBuilder` 能程序化构造完整 `ConstraintModelDraft`（覆盖 Rule/BoolExpr/ValueExpr 全部 v1 变体）。
- 全部 v1 AST 变体在类型层闭合（sealed/enum/工厂方法约束），程序化模型测试通过。

## Non-Goals

- 不做 XML/DSL 解析、compiler、类型检查、ref 解析（WI2）。
- 不做运行时求值、组合表求值逻辑、engine（WI3；WI1 只提供 `RuleResult` 枚举与纯数据访问器）。
- 不做 proof、adapter、schema SPI。
- 不修改 `validator.xdef`/`ValidatorModel` 体系。

## Scope

### In Scope

- `io.nop.constraint.model` 下类型（不可变、canonical 构造器不公开，经静态工厂构建）：
  - 结果轴：`RuleResult`、`EvalOutcome`、`Applicability`、`Disposition`、`ConstraintResult`、`ConstraintDiagnostic`（含 `DataPath`、`SourceRef` 值对象）、`ConstraintSeverity`（ERROR/WARN/INFO）。
  - 计划层：`ConstraintModel`（targetType、schema 引用、params、factDeclarations、derivedProperties、constraintSets、root rule、source）、`ConstraintSet`（id、subjectType、params、rules）、`ConstraintSubject`/`ConstraintSubjectRef`（ROOT/CURRENT/PATH）、`ConstraintQuantifier`（节点类型 {kind, domain, elementVar, elementType, body}，kind 为 `QuantifierKind` 枚举 ALL/ANY/NONE）、`ConstraintFactDecl`、`ConstraintDerivedProperty`。
  - Rule AST：`ConstraintRule` sealed 层级：`Check`、`AllOf`、`AnyOf`、`ExactlyOne`、`Not`、`When`、`Cases`（含 GuardedRule 与可选 else）、`Let`、`Ref(setId, args)`、`Focus`、`ForEach`、`CollectionCheck`（spec：kind=SIZE/UNIQUE/SORTED/DISTINCT 及 02-6.3 参数：`UniqueSpec{key, ignoreNull, keyMissing: KeyMissingPolicy(IGNORE/VIOLATION/UNPROVABLE), equivalence: VALUE/CASE_INSENSITIVE/NUMERIC/CUSTOM}`、`SortedSpec{comparator: NATURAL/CASE_INSENSITIVE/CUSTOM, direction: ASC/DESC, nullPolicy: IGNORE/INCLUDE/UNPROVABLE}`）。
  - 表达式 AST：`BoolExpr` sealed 层级（Literal/Var/FactBool/Nav/Compare/And/Or/Not/IsPresent(policy)/IsNull/IsMissing/TypeOf/Quantifier/AggregateCompare/OpaqueExpr）与 `ValueExpr` sealed 层级（Literal/Var/Derived/Nav/Arith/Select/Aggregate/ListLiteral/FactCall/OpaqueExpr）、`PathSegment`（Property/Index/Key）、`CompareOp`、`ArithOp`、`PresencePolicy`、`AggregateKind`、`UniqueSpec`、`SortedSpec`。
  - `OpaqueExpr` 携带 source 与 resultType（运行时求值载体归 WI3）。
- `io.nop.constraint.model` 下 draft/builder：`ConstraintModelDraft`（可变、可 freeze）、`ConstraintModelBuilder`（只产出 draft；canonical plan 不可直接 new）。
- 测试：程序化构造覆盖全部 AST 变体的 builder 测试；不可变/freeze 负例测试（canonical 构造器不可见由测试包外断言 + API 设计保证）；`RuleResult`→`EvalOutcome`/`Applicability` 投影映射表测试。

### Out Of Scope

- DSL DTO 字段级实现与 xdef 深化（WI2）、组合表求值与 engine（WI3）、`nop-orm-constraint`（WI5）。

## Execution Plan

### Phase 1 - 结果轴与计划层类型

Status: completed
Targets: `io.nop.constraint.model`（outcome/result/diagnostic、ConstraintModel/ConstraintSet/Subject/Quantifier/FactDecl/DerivedProperty）

- Item Types: `Feature`

- [x] 结果轴类型 + 投影映射（`RuleResult` 四值、`EvalOutcome`/`Applicability` 投影）
- [x] `ConstraintModel`/`ConstraintSet`/`ConstraintSubject`/`ConstraintSubjectRef`/`ConstraintQuantifier`（节点+`QuantifierKind`）/`ConstraintFactDecl`/`ConstraintDerivedProperty`（不可变；构造器与工厂 package-private；`Applicability` 携带可选 reason：`APPLICABLE | NOT_APPLICABLE(reason) | UNKNOWN(reason)`）
- [x] `ConstraintResult`/`ConstraintDiagnostic`/`DataPath`/`SourceRef`/`ConstraintSeverity`
- [x] 单测：投影映射表 + 不可变负例

Exit Criteria:

- [x] 投影映射测试通过：`SATISFIED→(SATISFIED,APPLICABLE)`、`VIOLATED→(VIOLATED,APPLICABLE)`、`UNKNOWN→(UNKNOWN,UNKNOWN(reason))`、`NOT_APPLICABLE→(SATISFIED,NOT_APPLICABLE(reason))`
- [x] canonical 类型无公开构造器（静态工厂 + private 构造），freeze 后 setter/添加操作抛异常（负例测试变红→移除验证在 WI0 模式上重演）
- [x] 编译与测试经 nop-ib check 通过（nop-constraint 模块 31 个测试全绿；证据：nop-ib job-my5rq51i-221，surefire 2026-12-28 18:56）
- [x] No owner-doc update required（类型落地与 `02-model-semantics.md` 一致，无行为变更）
- [x] 当日 daily log 更新（`ai-dev/logs/2026/12-28.md` 顶部条目）

### Phase 2 - Rule/Expression AST 与 draft builder

Status: completed
Targets: `io.nop.constraint.model`（Rule/BoolExpr/ValueExpr sealed 层级）、`ConstraintModelDraft`/`ConstraintModelBuilder`

- Item Types: `Feature`

- [x] `ConstraintRule` 全部 v1 变体 + `CollectionCheckSpec`/`UniqueSpec`/`SortedSpec`
- [x] `BoolExpr`/`ValueExpr` 全部 v1 变体 + `PathSegment`/`CompareOp`/`ArithOp`/`PresencePolicy`/`AggregateKind`
- [x] `ConstraintModelDraft`（可变+freeze）与 `ConstraintModelBuilder`（只产出 draft）
- [x] 程序化模型测试：builder 构造覆盖全部变体的模型；draft freeze 负例

Exit Criteria:

- [x] builder 测试通过：一条程序化模型覆盖 roadmap WI1 列出的全部类型（Check/AllOf/AnyOf/ExactlyOne/Not/When/Cases/Let/Ref/Focus/ForEach/CollectionCheck + 全部 BoolExpr/ValueExpr 变体 + Focus/FactCall/Select/Derived/OpaqueExpr）
- [x] `ConstraintModelDraft` freeze 后修改抛异常（负例测试）；`ConstraintModelBuilder` 无任何返回 canonical `ConstraintModel` 的方法（API 层面）
- [x] canonical 类型的构造器与静态工厂均 package-private（同包 `io.nop.constraint.model` 的测试可构造；包外仅能经 builder/draft 触达 AST 节点）
- [x] 编译与测试经 nop-ib check 通过（同 Phase 1 证据：nop-ib job-my5rq51i-221）
- [x] No owner-doc update required
- [x] 当日 daily log 更新（`ai-dev/logs/2026/12-28.md` 顶部条目）

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] WI1 全部类型就位且在 `io.nop.constraint.model`（不含 engine/compiler）
- [x] 投影映射/不可变/builder 覆盖测试全部通过（nop-ib job-my5rq51i-221/225，surefire 31/31 绿）
- [x] 无空壳/静默跳过（`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-kernel/nop-constraint --severity high` 退出码 0；46 files 0 findings，含 WI0）
- [x] **Anti-Hollow Check**：(a) 调用链连通适用面为 builder→draft 构造路径（TestConstraintModelBuilder 实证 builder 产出含全部 AST 变体的 draft），(b) 无空方法体/no-op（scan 0 findings）
- [x] roadmap WI1 状态更新（独立 closure audit PASS，见 Closure）
- [x] `ai-dev/logs/` 收口条目已写入（2026-12-28 顶部条目）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2696-wi1-nop-constraint-core-model.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0

## Closure

Status Note: WI1 全部类型与 builder 落地并经独立 closure audit PASS：39 个 canonical 类型不可变 + package-private 构造/工厂（JLS 限制 records 不能弱化 canonical ctor，改 final class，合理裁定）；builder 无返回 canonical plan 的方法；draft 持有 canonical AST 节点；投影表 4 行精确匹配；surefire 31/31；hollow scan 0。
Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor`（fresh session，未参与起草/执行）
- Evidence:
  - Exit Criteria 逐项 PASS：TestVisibility 反射断言无 public ctor/factory；TestConstraintModelBuilder 56 处变体引用覆盖全部 v1 类型 + 可达性断言；TestRuleResultProjection 4 行投影精确；TestImmutability 6 个 freeze 负例
  - Closure Gates 逐项 PASS：scan-hollow exit 0（46 files，含 WI0）；job-my5rq51i-221/225 check 证据
  - Anti-Hollow：audit 抽查 ConstraintModel/ConstraintQuantifier 构造器可见性与 Guard.notNull/防御拷贝；0 findings
  - 审计 Minor 2 项已修复：Phase Status 统一 completed；Phase 2 的 No owner-doc 行已勾选
  - check-doc-links --strict exit 0
Follow-up:

- no remaining plan-owned work（WI2/WI3 各自承接后续面）

## Non-Blocking Follow-ups

- 无；WI2/WI3 各自承接后续面。
