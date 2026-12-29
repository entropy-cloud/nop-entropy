# nop-constraint Roadmap — 通用对象树约束模型

> Last updated: 2026-12-29（WI0–WI6、WI8 closure audit PASS，M0+M1 达成，M2 差 WI7。Watch：① WI2 authoring 的 check id/code/message 尚未进 canonical Check 类型，需在 WI11 前以小型 Fix WI 收口；② Traced.equals 非对称性 watch-only）
> 位置：`ai-dev/backlog/`
> 设计基线（规范文档，当前结论的唯一来源）：`ai-dev/design/nop-constraint/README.md`
> 相关契约：`docs-for-ai/02-core-guides/xdef-and-xdsl.md`、`docs-for-ai/02-core-guides/model-first-development.md`
> 完整证据底账：`ai-dev/analysis/2026-12/2026-12-28-nop-constraint-design-evidence.md`

## Purpose

把约束从扁平的 `ValidatorModel` checks 提升为面向任意对象树的 typed、composable 模型：单对象与集合统一、集合整体检查与元素级诊断分开、运行时与 proof 共享同一 plan、编程 API 与 XML authoring surface 共用同一语义核心，并通过 Nop `IValidator` 适配层接入现有验证通道。

本 roadmap 只编排工作项与里程碑，不写实现细节，也不复制设计结论。设计决策见 `ai-dev/design/nop-constraint/`；每个 WI 由独立执行计划承载（`ai-dev/plans/00-plan-authoring-and-execution-guide.md`）。

## 范围硬边界

改动须先改本节。

**做：**

- 新增 `nop-constraint` 模块（位于 `nop-kernel`）、`nop-orm-constraint` 模块（位于 `nop-persistence`）与 `nop-xdefs` 中的 `constraint-*` xdef。
- typed value model、subject/schema facade、rule/expression AST、outcome/applicability/disposition。
- authoring surface 沿用 record 的 `<when>` 子节点风格，复用 Nop `xpl-fn` 子节点域、`filter-bean` 与 `QueryBean.aggregates` 字段形状；`<when>` 子节点、`<check><expr>`/`<check><filter>` 子节点是唯一 rule-level authoring 形式，不提供属性简写。
- 单对象、嵌套对象、`Seq`/`Set`/`Map`、union 的基本导航。
- 集合整体检查（size/unique/sorted/distinct）、`ForEach` 元素诊断、布尔量词。
- 可复用 `ConstraintSet`、`Ref`、`AllOf`/`AnyOf`/`ExactlyOne`/`Not`/`When`/`Cases`/`Let`、`Focus`。
- `ConstraintModelDraft`、`ConstraintModelBuilder`、`ConstraintDslModel` + `ConstraintModelCompiler`、`ConstraintModelManager`。
- `FactCall`/`IFactResolver`、`Select`/aggregate binder、derived property 定义。
- `ConstraintEngine`、`ConstraintIValidatorAdapter`、`ErrorBean`/i18n/severity 映射。
- XMeta/ORM 的只读 `IConstraintSchema`/`IPropertyResolver` SPI；ORM adapter 位于 `nop-orm-constraint`。
- `ConstraintObligationRegistry`、total `ConstraintObligationLowerer`、`ConstraintProofAdapter`、witness/origin。
- 可选 `ProjectionModel`/`IConstraintProjection` DTO 层。
- 条件性 `ConstraintCatalog` 扁平兼容视图（只有确有需要才做）。

**不做：**

- 修改 `validator.xdef` / `ValidatorModel` / `ModelBasedValidator`；它们保持扁平 checks 兼容。
- 把约束塞进 XMeta；XMeta 仍是唯一 type owner。
- 在 core 中依赖 `nop-orm`、业务模块、proof engine；`nop-orm-constraint` 是唯一允许依赖 `nop-orm` 的 adapter 模块。
- 实现 proof engine 算法；只定义 adapter/obligation 契约。
- 不引入第二套表达式/过滤/聚合引擎；`expr` 由 Nop XLang 编译，`filter-bean` 复用 `query/filter.xdef`，`aggregate` 复用 `QueryBean.aggregates` 字段形状；canonical typed AST 仍是唯一语义源；不直接执行 `QueryBean`/SQL。
- 递归 fragment 的 least fixed point；v1 只支持 acyclic `Ref`。
- 任意跨对象 lookup、外部服务、远程事实的自动证明。
- UI 规则编辑器、报表查询语言。
- 迁移不存在的 `constraint-dsl.xdef`；nop-entropy 当前没有该文件。

## Evidence Ledger

完整底账见 `ai-dev/analysis/2026-12/2026-12-28-nop-constraint-design-evidence.md`。本表只列影响工作项排序的载荷事实。

| # | 事实 | 证据 |
|---|------|------|
| 1 | `IValidator<T>` 只有 `(T, IValidationErrorCollector)`；没有 facts/policies/context 参数 | `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/validate/IValidator.java:14-39` |
| 2 | `ErrorBean` 有 `sourceLocation`/`errorCode`/`params`/`severity`/`details`；severity 越高越严重；`loc(SourceLocation)` 可设置来源 | `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/beans/ErrorBean.java:30-45,119-121,206-223` |
| 3 | `ModelBasedValidator` 用 `FilterBeanEvaluator` 执行扁平 `ValidatorModel`；`ValidatorModel` 是 `checks` + `condition` | `nop-kernel/nop-core/src/main/java/io/nop/core/model/validator/ModelBasedValidator.java:24-44`；`ValidatorModel.java:16-35` |
| 4 | 现有 `validator.xdef` 是扁平 `<check>`；`xmeta.xdef` 的 `selections` 是 GraphQL field-selection；`record-*` xdef 提供命名/定义复用模式 | `validator.xdef:7-28`；`xmeta.xdef:7-61`；`record/record-mappings.xdef:1-4` |
| 5 | `xdef:check-ref` 当前只解析不执行；`check-require`/`check-mutex` 只检查属性；重复同名子节点需要 wrapper | `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/XDefConstraintValidator.java:76-80,170-190` |
| 6 | `XNode.getLocation()`/`attrLoc()` 返回 `SourceLocation`；`DslBeanModelParser` 只给 bean 设置 node location | `XNode.java:399,669`；`SourceLocation.java:39-63`；`DslBeanModelParser.java:71` |
| 7 | `nop-kernel` 已有 `nop-record-mapping` 独立模型模块，可作为新模块布局参照 | `nop-kernel/pom.xml:443-459`；`nop-kernel/nop-record-mapping/pom.xml:1-60` |
| 8 | nop-entropy 当前没有 `constraint-dsl.xdef`；唯一 `<constraints>` xdef 元素是无关的 `AgentConstraintsModel` | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/ai/agent.xdef:36-37` |
| 9 | `nop-persistence` 已有 `nop-orm` 模块；ORM adapter 可放在同级 `nop-orm-constraint` | `nop-persistence/pom.xml:26-34` |
| 10 | `filter.xdef` 根为 `<filter>`，`xdef:bean-class="TreeBean"`、`xdef:ref="FilterCondition"`；支持 and/or/not、比较、in/between/isNull/regex 与 `<expr>` escape hatch | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/query/filter.xdef:3-11,151` |
| 11 | `FilterBeanEvaluator` 在 `IVariableScope` 上执行 filter-bean；`FilterBeanExpressionCompiler.compilePredicate` 编译为 XLang 表达式，`visitUnknown` 委托 `compiler.parseTag` | `nop-kernel/nop-core/src/main/java/io/nop/core/model/query/FilterBeanEvaluator.java:23-42`；`nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xpl/tags/FilterBeanExpressionCompiler.java:71-73,235-239` |
| 12 | `QueryBean` 有 `aggregates: List<QueryAggregateFieldBean>`；`QueryAggregateFieldBean` 字段为 `aggFunc`/`name`/`sourceField`/`formula`/`filter` | `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/beans/query/QueryBean.java:48-49,363-370`；`QueryAggregateFieldBean.java:8-13` |
| 13 | `query.xdef` 只声明 `fields`/`filter`/`orderBy`/`groupBy`，没有 `aggregates` 节点；复用 `QueryBean.aggregates` 的 Java 字段形状，不声称 `xdef:ref="query.xdef"` | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/query/query.xdef:7-15` |
| 14 | Nop `expr` 域由 `XplStdDomainHandlers.ExprType` 解析，调用 `compileSimpleExpr`；`filter-bean` 是独立 domain，编译为 predicate | `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdef/domain/XplStdDomainHandlers.java:413-436` |
| 15 | record xdef 用 `<when>` 子节点承载条件，body 为 `xpl-fn:(source,target,ctx)=>boolean`；同类表达式还有 `<computeExpr>`/`<valueExpr>`/`<itemFilterExpr>` 子节点 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/record/record-mapping.xdef:38-40,78-80`；`docs-for-ai/02-core-guides/record-mapping.md:87,162` |
| 16 | `ExprType.supportXmlChild()` 为 false，`XplFnType.isFullXmlNode()` 为 true；因此本设计的 `<when>`/`<expr>` 子节点使用 `xpl-fn`，不提供 `expr` 属性形式 | `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdef/domain/XplStdDomainHandlers.java:268-282,397-410` |

## Current Baseline

已存在：

- `IValidator<T>` / `IValidationErrorCollector` / `ErrorBean` / `NopValidateException`。
- `ValidatorModel` / `ModelBasedValidator` / `validator.xdef`：扁平 checks，适合简单字段检查。
- `XMeta`：对象形状/类型描述；`selections` 是 GraphQL field-selection。
- ORM：存储映射、alias、计算属性；`orm/view-entity.xdef` 是数据库 view entity。
- `nop-record-mapping`：独立模型模块的布局参照。
- `xdef` 的 `xdef:ref`/`xdef:define`/`xdef:body-type`/`xdef:unique-attr`/`xdef:check-require` 等结构能力。
- Nop `xpl-fn` 子节点域、`filter-bean`（`query/filter.xdef`、`FilterBeanEvaluator`、`FilterBeanExpressionCompiler`）、`QueryBean.aggregates`/`QueryAggregateFieldBean` 字段形状。
- record xdef 的 `<when>` 子节点（`xpl-fn`）风格；when/check 只使用子节点，不提供属性简写。

主要缺口：

- 没有面向任意对象树的 typed constraint model。
- 没有单对象/集合统一的 rule/expression AST。
- 没有集合整体检查、`ForEach` 元素诊断、布尔量词的三层语义。
- 没有 `ConstraintModel`/`ConstraintSet`/`ConstraintRule`/`ConstraintEngine`。
- 没有 `ConstraintDslModel` + `ConstraintModelCompiler` 的 authoring/plan 边界。
- 没有把 `expr`/`filter-bean`/`QueryBean.aggregates` 作为 authoring surface 并 lower 到 canonical AST 的约束模型。
- 没有 `FactCall`/`IFactResolver`、`Select`/aggregate binder、derived property 的共享契约。
- 没有 `ConstraintIValidatorAdapter` 与 `ErrorBean`/severity/i18n 映射。
- 没有 `ConstraintObligationRegistry`/total lowerer/proof adapter。
- 没有 XMeta/ORM 的 `IConstraintSchema`/`IPropertyResolver` SPI。
- 没有 projection/DTO 层。
- 没有 `constraint-*` xdef。

## Work Item Status

> 本文件唯一动态状态块。勾选 = 独立 closure audit 通过；未勾选 = `todo`（无计划），起草 plan 并通过 draft review 后标注 `planned`。WI 编号全文件递增不重排；**deps 是唯一并行屏障**。每个 WI 以独立 plan 承载。设计结论一律链接 `ai-dev/design/nop-constraint/`，不在 WI 正文复制。

### M0 — 契约与骨架

- [x] WI0 `nop-constraint` 模块骨架：Maven 子模块、包结构（model/core/xdef/nop/projection）、依赖方向守卫、`constraint.register-model.xml`、`constraint-*` xdef 文件骨架（含 `constraint-expr.xdef`/`constraint-select.xdef`/`constraint-aggregate.xdef`，过滤复用 `query/filter.xdef`）；`ConstraintDslModel` 继承 `AbstractComponentModel` 并有 `toNode()`；`nop-orm-constraint` 的模块边界在 WI5 建立。（Deliverable: 可编译骨架 + 依赖守卫 + xdef 解析测试；deps: 无；Item Type: Scaffold）
- [x] WI1 Core model + builder：`ConstraintModelDraft`/`ConstraintModel`/`ConstraintSet`/`ConstraintRule`/`BoolExpr`/`ValueExpr`/`ConstraintSubject`/`ConstraintQuantifier`/`RuleResult`/`EvalOutcome`/`Applicability`/`Disposition`/`ConstraintDiagnostic`/`ConstraintResult`/`ConstraintFactDecl`/`ConstraintDerivedProperty`；`Focus`、`FactCall`、`Select`、`Derived`、`OpaqueExpr`；`ConstraintModelBuilder` 只产出 draft；不可变/freeze；程序化模型测试。（Deliverable: core 类型 + draft builder + 单测；deps: WI0；Item Type: Core）
- [x] WI2 Authoring DTO + compiler：`ConstraintDslModel`/`ConstraintSetDsl`/`ConstraintRuleDsl`/`ConstraintExprDsl`/`ConstraintSelectDsl`/`ConstraintAggregateDsl`/`ConstraintFactDsl`/`ConstraintDerivedPropertyDsl`；`constraint-expr.xdef`/`constraint-select.xdef`/`constraint-aggregate.xdef`/`constraint-fact.xdef`/`constraint-derived.xdef`；`<when>` 子节点（`xpl-fn`）、`<check><expr>`/`<check><filter>` 子节点、`filter-bean` `<filter>`、`QueryBean.aggregates` 字段形状的解析与 lower；只接受子节点形式，不提供 `when`/`expr` 属性；`ConstraintModelCompiler` 完成默认值、类型绑定、ref 解析、subject type 检查、表达式类型化、`Focus`/`Select`/`FactCall`/derived 检查；`compile(ConstraintDslModel)` 与 `compile(ConstraintModelDraft)` 使用同一验证 pass；`ConstraintModelManager` 缓存；结构化 `ConstraintCompileError`；xdef 负例与 builder/XML parity。（Deliverable: XML/draft → plan 编译链 + 负例/parity 测试；deps: WI0、WI1；Item Type: Contract）

### M1 — 运行时垂直切片

- [x] WI3 `ConstraintEngine` v1：`Check`/`AllOf`/`AnyOf`/`ExactlyOne`/`Not`/`When`/`Cases`/`Let`/`Ref`/`Focus`/`ForEach`/`CollectionCheck`；presence/null/empty；`Size`/`Unique`/`Sorted`/`Distinct`；`Seq`/`Set`/`Map` 路径；`RuleResult` 四值组合表与公开轴投影；`isValid()` 对 `NOT_APPLICABLE` 为 true、对 `UNKNOWN` 为 false；`FactCall`/`IFactResolver` 的 `UNKNOWN` 语义；`Select`/aggregate；derived property；`expr`/`filter-bean`/`QueryBean.aggregates` 形状的运行时求值；确定性顺序与去重；limits/timeout/maxDepth。（Deliverable: engine + 单测；deps: WI1；Item Type: Feature）
- [x] WI4 Nop adapter：`ConstraintIValidatorAdapter<T> implements IValidator<T>`；构造时绑定 `ConstraintValidationContext`；`ErrorBean` 映射（`errorCode`/`description`/`params`/`severity`/`sourceLocation`/`details`）；`ConstraintSeverity` 映射；`ConstraintErrors` + i18n；`DefaultValidationErrorCollector`/`THROW_ERROR`/`ListValidationErrorCollector` 行为测试；async 只在真正异步时 override。（Deliverable: adapter + ErrorBean/i18n/severity 测试；deps: WI3；Item Type: Integration）
- [x] WI5 XMeta/ORM SPI（接口 `IConstraintSchema`/`IPropertyResolver` 定义归 WI3，本 WI 交付 XMeta/ORM 适配）：`XMetaConstraintSchema implements IConstraintSchema`；`IPropertyResolver` 的 XMeta/ORM 适配；`nop-persistence` 下的 `nop-orm-constraint` 模块与 `OrmConstraintSchema`/`OrmPropertyResolver`；alias/计算属性/optional/null/union tag；`ConstraintModel.derivedProperties` 的 resolver 契约；core 不依赖 `nop-orm`；`targetType`/`schema` 引用解析。（Deliverable: SPI + XMeta/ORM adapter + 测试；deps: WI1、WI3；Item Type: Integration）

### M2 — Proof 与可追溯性

- [x] WI6 Obligation registry + total lowerer：`ConstraintObligationRegistry` 的 key set 覆盖每个封闭 plan node kind（Rule/BoolExpr/ValueExpr/CollectionCheck，含 `OpaqueExpr`），每个 key 注册 `LoweringRule`；`ConstraintObligationLowerer` 对每个 node 返回 `Obligations` 或 `Unprovable`；父组合使用与运行时相同的四值代数，sound short-circuit 允许，`AnyOf`/`ExactlyOne` 的 composite violation 需要 common witness；缺失 `LoweringRule` 是编译/加载错误；constructor 表覆盖 `Present`/`NotNull`/`TypeOf`/`Size`/`Unique`/`Sorted`/`RuleForAll`/`QuantifierForAll`/`QuantifierExists`/`ArithEq`/`Invariant`/`Transition`/`DynamicForAll`/`Select`/`Aggregate`/`Fact`/`Focus`/`Derived` 等；`GuardSat` 不在 v1 required coverage；`OpaqueExpr` 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`；proof 不直接读取 `filter-bean`/`QueryBean.aggregates`。（Deliverable: registry + lowerer + 负例测试；deps: WI1、WI2、WI3；Item Type: Proof）
- [x] WI7 Proof adapter + witness：`ConstraintProofAdapter` SPI；最终 `CheckVerdict`、pointwise `RuleResult`、`Witness`/`ProofResult`；证明目标包含 params；`canSolve` 按 obligation AST/assumptions；顶层 conjunction 拆分；复合 `AnyOf`/`ExactlyOne`/`Not`/`When`/`Cases` 整体求解；`PROVED` 需 completeness；有界搜索只能 `VIOLATED`/`UNPROVABLE`；witness 由参考 evaluator 重放；witness 带 params、`branchStatuses`/`causes`；common witness 比较完整 assignment；记录 engine/version/assumptions/bounds。（Deliverable: adapter SPI + reference/test adapter + witness 测试；deps: WI3、WI6；Item Type: Proof）
- [x] WI8 Traceability：`obligationId` 稳定分配；origin chain（RULE/GUARD/QUANTIFIER/REF_DEFINITION/REF_USE/COLLECTION_CHECK/GENERATED/PARAM/FACT/DERIVED/PROJECTION）；`ConstraintDiagnostic` 带 `obligationId`/`source`/`dataPath`/`causes`；`ProofResult` 带 origin/witness/branchStatuses；source 与 dataPath 分离。（Deliverable: traceability 实现 + 测试；deps: WI2、WI6；Item Type: Feature）

### M3 — Projection 与兼容

- [x] WI9 Projection/DTO：`ProjectionModel`/`IConstraintProjection`/`ProjectionDslModel`；`projection-model.xdef`；纯、确定性、只读；DTO 字段 provenance；`ConstraintModel` 可 target DTO；proof adapter 必须看到 projection 定义，外部/非确定性计算 → `UNPROVABLE`；不替代 `ForEach`/`CollectionCheck`。（Deliverable: projection model + evaluator + 测试；deps: WI2、WI3、WI6；Item Type: Feature）
- [x] WI10 `ConstraintCatalog` 扁平兼容视图（条件性）：**已裁定不实施（2026-12-29）**——前提条件未满足：nop-entropy 当前没有 `constraint-dsl.xdef` 或任何待迁移的扁平约束目录（roadmap Open Questions 第 4 项与设计 05 §七同此判定），且当前无消费方需要扁平兼容视图；引入它只会带来第二语义源风险（roadmap Risks 末行）。若未来出现迁移需求，按本条原始范围另立计划。（Deliverable: 无；deps: —；Item Type: Compatibility）

### M4 — Conformance 与文档

- [x] WI13 Authoring code/message 收口（Watch ① Fix）：WI2 authoring surface 声明的 `check`/`constraint` 的 `id`/`code`/`message`/`severity` 需进入 canonical 模型与诊断链——compiler 在 ConstraintSet/Rule 级携带 authored 元数据，engine 诊断使用 authored code/message/severity（缺省回退现行为 `nop.constraint.check`）；WI4 adapter i18n 按 authored messageKey 解析。（Deliverable: canonical 元数据字段 + compiler 透传 + engine 消费 + i18n 测试；deps: WI4、WI3；Item Type: Fix——修复 WI1 canonical Check 类型省略 authored 元数据的契约缺口）
- [x] WI11 Conformance suite：单对象/嵌套对象/集合整体/`ForEach`/空集合/`Missing`/`Null`/`Unique`/`Ref`/`Focus`/`AnyOf`/`ExactlyOne`/`Not`/`Cases`/`Let`；`RuleResult` 四值组合与 `NOT_APPLICABLE`；`FactCall`/`Select`/derived property；`<when>` 子节点、`<check><expr>`/`<check><filter>` 子节点、`filter-bean`/`QueryBean.aggregates` 形状；opaque expr 的 runtime/proof 边界；xdef 负例；builder/XML parity；Nop adapter severity/i18n（`code != messageKey`、未解析 key fallback、`setResolved(true)` 防重译）/collector 异常；XMeta alias/计算属性；projection；witness 重放/common witness/branch evidence；`UNPROVABLE` 原因。（Deliverable: conformance 测试集 + 报告；deps: WI2、WI3–WI9；Item Type: Proof）
- [x] WI12 文档收口：`docs-for-ai` owner doc（实现后）、`ai-dev/design/README.md` 索引、`source-anchors`、当日 `ai-dev/logs/`；设计/roadmap 链接检查。（Deliverable: 文档变更 + 检查结果；deps: WI4、WI5、WI7、WI9、WI11；Item Type: Docs）

- ★ **Milestone M0：契约与骨架就绪**（WI0–WI2 完成）
- ★ **Milestone M1：运行时垂直切片可用**（WI3–WI5 完成）——**已达成（2026-12-29，plan 2698/2699/2700 closure audit PASS）**
- ★ **Milestone M2：Proof 与可追溯性可信**（WI6–WI8 完成）——**已达成（2026-12-29，plan 2701/2702/2703 closure audit PASS）**
- ★ **Milestone M3：Projection 与兼容面就绪**（WI9–WI10 完成）——**已达成（2026-12-29，plan 2704 closure audit PASS；WI10 经裁定不实施）**
- ★ **Milestone M4：Conformance 与文档收口**（WI11–WI12 完成）——**已达成（2026-12-29，plan 2706 closure audit PASS + WI12 docs closure audit PASS）**

## Milestone Exit Criteria

- **M0**：`nop-constraint` 可编译；依赖守卫通过；`constraint-*` xdef 可解析；`ConstraintModelBuilder` 的 draft 与 XML 编译产出同一 canonical plan；ref 环/subject type 不匹配/`Not` 非 pure/表达式类型错误/fact 或 derived 声明不匹配均被 compiler 拒绝。`ConstraintObligationRegistry` 覆盖检查在 M2 完成。
- **M1**：单对象、嵌套对象、集合整体、`ForEach` 元素路径、空集合、`Missing`/`Null` 的运行时用例通过；`ConstraintIValidatorAdapter` 产出 `ErrorBean` 并保留 source/dataPath；XMeta alias/计算属性可用；core 不依赖 ORM。
- **M2**：每个封闭 plan node kind 有 `LoweringRule`；lowerer 对每个 node 有定义；父组合使用同一四值代数，sound short-circuit 允许，composite violation 有 common witness；witness 可重放且带 branch evidence；`PROVED` 带 completeness；`UNPROVABLE` 原因可追溯。
- **M3**：projection 纯/确定性/只读；DTO 路径与 provenance 正确；projection 不替代集合语义；`ConstraintCatalog` 若存在则与 `ConstraintModel` 等价且不成为第二语义源。
- **M4**：conformance suite 覆盖设计中的成功标准；`docs-for-ai` owner doc 与设计索引更新；文档检查无新增问题。

## Cross-Cutting Rules

- **设计 SSOT**：设计决策只在 `ai-dev/design/nop-constraint/` 写一次；本 roadmap 只写状态与工作项。
- **不修改既有验证模型**：`validator.xdef` / `ValidatorModel` / `ModelBasedValidator` 保持兼容；新模型独立。
- **命名**：使用 `Constraint*`；不使用 `ValidationModel`/`ValidationContext`/`ConstraintValidator`/`ConstraintContext`；adapter 用 `ConstraintIValidatorAdapter`，compiler 用 `ConstraintModelCompiler`。
- **类型 owner**：XMeta 是唯一 type owner；`IConstraintSchema` 只是只读 facade；不内联类型定义；`IPropertyResolver` 不定义类型。
- **单语义源**：`ConstraintModel` + `ConstraintObligationRegistry`；xdef 只做 authoring surface；proof adapter 不读 XML、不维护第二张 kind→guard 表。
- **表达面复用**：沿用 record 的 `<when>` 子节点风格；`xpl-fn`/`expr`、`filter-bean`、`QueryBean.aggregates` 字段形状只做 authoring；compiler 单向 lower 到 canonical `BoolExpr`/`ValueExpr`/`Select`/`Aggregate`；不直接执行 `QueryBean`/SQL。
- **总 lowering**：每个封闭 node kind 必须注册 `LoweringRule`；缺失注册是编译/加载错误；父组合使用与运行时相同的四值代数；`UNPROVABLE` 是 unknown，不得静默当作 true/false；composite violation 需要 common witness；不得静默近似。
- **效果边界**：`ConstraintEngine` 纯求值；adapter 写 collector/应用 disposition；无 ThreadLocal；context 显式传递。
- **不 fail-open**：`UNKNOWN` 不是 false；adapter 默认 `FAIL_CLOSED`；`ConstraintResult.isValid()` 对 `UNKNOWN` 为 false、对 `NOT_APPLICABLE` 为 true。
- **测试**：每个 WI 必须有 JUnit 5 测试；跨模块能力优先 Nop AutoTest；E2E 用 H2。
- **验证命令**：编译/测试使用 `~/nop-ib/bin/ib-run`；不直接跑 `mvn`。文档检查使用仓库现有脚本；未运行不得报绿。
- **文档**：代码变更后更新 `docs-for-ai/` owner doc、设计索引与当日 `ai-dev/logs/`。

## Risks

| 风险 | 可能性 | 影响 | 缓解 |
|------|--------|------|------|
| authoring surface 与 canonical AST 漂移 | 中 | 高 | `expr`/`filter-bean`/`QueryBean.aggregates` 只做 authoring；compiler 单向 lower 到同一 canonical AST；新增形式必须注册 evaluator + `LoweringRule` |
| `<when>`/`<check>` 子节点 authoring 与 canonical AST 漂移 | 中 | 中 | compiler 只接受子节点 authoring；属性形式在结构验证拒绝；lower 结果只保留一个 `When`/`Check`；测试覆盖 false/unknown 与 source location |
| `expr`/`filter-bean`/`query-bean` 语义漂移 | 中 | 高 | 复用 Nop 既有实现；filter-bean 不成为第二语义源；opaque expr 在 proof 中返回 `UNPROVABLE(UNSUPPORTED_EXPR)` |
| 把 `QueryBean` 误当对象树执行模型 | 中 | 中 | 只复用 `aggregates`/`QueryAggregateFieldBean` 字段形状与 `filter-bean`；不调用 ORM/SQL；core 不依赖 `nop-orm` |
| proof engine 能力与语义不一致 | 中 | 高 | registry + total lowerer；父组合使用同一四值代数；`canSolve` 按 obligation AST；不支持 → `UNPROVABLE` |
| XMeta/ORM 适配耦合进 core | 中 | 中 | `IConstraintSchema`/`IPropertyResolver` SPI；core 不依赖 ORM |
| source location 精度不足 | 高 | 中 | v1 以 node-level 为准；attribute-level 只在 loader 捕获时提供；不承诺生成 bean 的 attr 精度 |
| ErrorBean severity/i18n 语义偏差 | 中 | 中 | 固定 severity 映射；`DefaultValidationErrorCollector`/`THROW_ERROR`/`ListValidationErrorCollector` 行为测试 |
| xdef 结构能力不足 | 高 | 中 | xdef 只做局部语法；语义验证在 compiler；负例测试 |
| Projection 范围蔓延 | 中 | 中 | 独立可选里程碑；不替代集合语义；proof 外部计算 → `UNPROVABLE` |
| `nop-constraint`/`nop-orm-constraint` 模块边界漂移 | 低 | 中 | core 不依赖 `nop-orm`；ORM adapter 只在 `nop-orm-constraint`；依赖守卫 |
| `ConstraintCatalog` 变成第二语义源 | 低 | 高 | 条件性 WI；只允许单向 lower；等价性测试 |

## Open Questions

- [x] `expr` 的 v1 lower 覆盖边界：已裁定——保守集合（字面量/六种比较含 null→IsNull/布尔组合/点导航链）→ canonical；其余 → OpaqueExpr → UNPROVABLE(UNSUPPORTED_EXPR)；集合在 `ConstraintExprLowerer` javadoc 与 WI11 conformance 测试中钉住。（设计 03 §六现行为契约）
- [x] `filter-bean` 的 `<expr>` escape hatch：支持——走 XLang 编译路径（源经 ExprEvalAction.getExpr().display() 恢复，WI11 修复静默恒假缺陷后由 conformance 测试钉住）。（设计 03 §六；WI11 live defect ①）
- [x] Projection/DTO：已在 M3 落地（WI9/plan 2704，closure audit PASS）；完整自动证明仍为 out-of-scope（显式 UNSUPPORTED_EXPR）。
- [x] `ConstraintCatalog`：已裁定不实施（WI10，2026-12-29）——无待迁移 DSL、无消费方；将来如出现需求按原 WI 范围另立计划。（roadmap WI10 行）
- [x] proof adapter v1 覆盖：`ReferenceProofAdapter` 支持 atoms（presence/eq/arith/in/typeof/collection specs/invariant/fact）与 composite 组合；Quantifier/AggregateCompare→UNSUPPORTED_CONSTRUCT，OpaqueExpr→UNSUPPORTED_EXPR，FactBool 无 assumption→MISSING_FACT。（设计 05 已更新为现行为契约；plan 2703）
- [x] Manager 缓存：path + last-modified（mtime）键 + 显式 invalidate/invalidateAll，测试钉住命中与失效。（设计 01 现行为契约；plan 2697 Phase 2）
- [x] 模块边界：v1 维持包级边界（io.nop.constraint.{model,core,xdef,nop,projection}），不做 Maven 再拆分；`nop-orm-constraint` 已独立成模块。（设计 01 现行为契约）
