# nop-constraint 设计证据底账

> Status: closed
> Date: 2026-12-28
> Scope: nop-entropy 平台通用对象树约束模型（ConstraintModel）的设计依据
> Conclusion: 待设计定稿后填写

## Context

用户要求把 constraint 从扁平规则目录重构为面向任意对象树、可组合、同时支持单对象与集合、可在编程中直接使用的通用模型，并在 nop-entropy 中形成最终设计与实现 roadmap。本底账先固定载荷事实，避免设计建立在未核实的 API/命名假设上。

## Evidence Ledger

| # | 载荷事实 | 证据 |
|---|----------|------|
| 1 | Nop 已有 `IValidator<T>`，提供同步/异步 `validate`，默认收集器为 `IValidationErrorCollector.THROW_ERROR` | `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/validate/IValidator.java:14-39` |
| 2 | `IValidationErrorCollector` 只有 `addError(ErrorBean)`；默认实现直接抛错 | `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/validate/IValidationErrorCollector.java:15-23` |
| 3 | `ErrorBean` 已有 `sourceLocation`、`errorCode`、`params`、`severity`、`details` 字段 | `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/beans/ErrorBean.java:30-45` |
| 4 | `ModelBasedValidator` 实现 `IValidator<IVariableScope>`，用 `FilterBeanEvaluator` 和 `BeanVariableScope` 执行 `ValidatorModel` | `nop-kernel/nop-core/src/main/java/io/nop/core/model/validator/ModelBasedValidator.java:24-44` |
| 5 | `ValidatorModel` 是扁平 `checks` + `condition`，不是对象树/集合模型 | `nop-kernel/nop-core/src/main/java/io/nop/core/model/validator/ValidatorModel.java:16-35` |
| 6 | 现有 `validator.xdef` 根为 `<validator>`、`xdef:name="ValidatorModel"`，`<check>` 直接挂 `filter-bean` | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/validator.xdef:7-28` |
| 7 | `table-validator.xdef` 已有 `rowValidators`/`statChecks`/`tableChecks`，但仍是表级专用模型 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/table-validator.xdef:1-48` |
| 8 | `xmeta.xdef` 根为 `<meta>`、`xdef:name="ObjMetaImpl"`，`selections` 使用 GraphQL `field-selection` | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/xmeta.xdef:7-61` |
| 9 | `record-file.xdef` 根 `<file>`、`xdef:name="RecordFileMeta"`，通过 `xdef:ref="record-definitions.xdef"` 复用定义 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/record/record-file.xdef:9-13` |
| 10 | `record-mapping.xdef` 根 `<mapping>`、`xdef:name="RecordMappingConfig"`；`record-mappings.xdef` 根 `<definitions>`、`xdef:name="RecordMappingDefinitions"` | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/record/record-mapping.xdef:6-9`；`record-mappings.xdef:1-4` |
| 11 | `orm/view-entity.xdef` 根 `<view-entity>`、`xdef:name="OrmViewEntityModel"`，是数据库视图实体，不是 DTO 计算投影 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/orm/view-entity.xdef:3-5` |
| 12 | `xdef.xdef` 支持 `xdef:name`、`xdef:body-type`、`xdef:unique-attr`、`xdef:ref`、`xdef:check-require`、`xdef:mandatory` 等结构能力 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/xdef.xdef:36-64,158` |
| 13 | `XNode` 提供 `getLocation()` 与 `attrLoc(name)`；`SourceLocation` 有 `path`、`line`、`col` | `nop-kernel/nop-core/src/main/java/io/nop/core/lang/xml/XNode.java:399,669`；`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/util/SourceLocation.java:39-63,151,287-291` |
| 14 | `XDefinitionParser`/`XDefinitionLoader` 是 xdef 解析入口；`DslNodeLoader` 可按 schema 加载 DSL 节点 | `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdef/parse/XDefinitionParser.java:98,142-153`；`XDefinitionLoader.java:16-21` |
| 15 | `nop-kernel` 已有 `nop-record-mapping` 作为独立模型模块，依赖 `nop-xlang`/`nop-markdown`，可作为新模块布局参照 | `nop-kernel/pom.xml:443-459`；`nop-kernel/nop-record-mapping/pom.xml:1-60` |
| 16 | nop-entropy 当前没有 `constraint-dsl.xdef`；唯一的 `<constraints>` xdef 元素是 `ai/agent.xdef` 的 `AgentConstraintsModel`（maxIterations/toolTimeout 等），与通用约束模型无关 | `git ls-files` 无 `constraint-dsl`；`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/ai/agent.xdef:36-37` |
| 17 | `nop-persistence` 已有 `nop-orm` 模块；ORM adapter 可放在同级的 `nop-orm-constraint`，依赖 `nop-orm` 与 `nop-constraint`，core 不反向依赖 ORM | `nop-persistence/pom.xml:26-34`；`nop-persistence/nop-orm` |
| 18 | `filter.xdef` 根为 `<filter>`，`xdef:bean-class="TreeBean"`、`xdef:ref="FilterCondition"`；支持 and/or/not、比较、in/between/isNull/regex 与 `<expr>` escape hatch | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/query/filter.xdef:3-11,151` |
| 19 | `FilterBeanEvaluator` 在 `IVariableScope` 上执行 filter-bean；`FilterBeanExpressionCompiler.compilePredicate` 编译为 XLang 表达式，`visitUnknown` 委托 `compiler.parseTag` | `nop-kernel/nop-core/src/main/java/io/nop/core/model/query/FilterBeanEvaluator.java:23-42`；`nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xpl/tags/FilterBeanExpressionCompiler.java:71-73,235-239` |
| 20 | `QueryBean` 有 `aggregates: List<QueryAggregateFieldBean>`；`QueryAggregateFieldBean` 字段为 `aggFunc`/`name`/`sourceField`/`formula`/`filter` | `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/beans/query/QueryBean.java:48-49,363-370`；`QueryAggregateFieldBean.java:8-13` |
| 21 | `query.xdef` 只声明 `fields`/`filter`/`orderBy`/`groupBy`，没有 `aggregates` 节点；复用 `QueryBean.aggregates` 的 Java 字段形状，不声称 `xdef:ref="query.xdef"` | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/query/query.xdef:7-15` |
| 22 | Nop `expr` 域由 `XplStdDomainHandlers.ExprType` 解析，调用 `compileSimpleExpr`；`filter-bean` 是独立 domain，编译为 predicate | `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdef/domain/XplStdDomainHandlers.java:413-436` |
| 23 | record xdef 用 `<when>` 子节点承载条件，body 为 `xpl-fn:(source,target,ctx)=>boolean`；同类表达式还有 `<computeExpr>`/`<valueExpr>`/`<itemFilterExpr>` 子节点 | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/record/record-mapping.xdef:38-40,78-80`；`docs-for-ai/02-core-guides/record-mapping.md:87,162` |
| 24 | `ExprType.supportXmlChild()` 为 false，`XplFnType.isFullXmlNode()` 为 true；因此本设计的 `<when>`/`<expr>` 子节点使用 `xpl-fn`，不提供 `expr` 属性形式 | `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdef/domain/XplStdDomainHandlers.java:268-282,397-410` |

## Existing Adjudications

- 现有 `validator.xdef` / `ValidatorModel` 是扁平 checks，不应被当作通用对象树模型；新模型应独立，Nop `IValidator` 只作为适配边界。
- XMeta 是对象形状/类型的唯一描述；ORM 是存储映射/alias/计算属性；ConstraintModel 独立承担动态约束与治理语义。
- XMeta 是唯一 type owner；`IConstraintSchema` 只是只读查询 facade，不能声明内联类型；`IPropertyResolver` 只解析逻辑属性。
- 新模型命名统一为 `Constraint*`，避免与 Nop 现有 `Validation*`/`Validator*` 冲突。
- xdef 只定义 XML authoring surface；canonical model 是 typed core plan，运行时与 proof adapter 共享。
- authoring surface 复用 Nop `xpl-fn` 子节点、`filter-bean` 与 `QueryBean.aggregates` 字段形状；canonical typed AST 是 compiler 的输出，不是作者手写的第二套 DSL。
- 集合是 subject value，不是“很多 subject”；集合整体检查、`ForEach` 元素检查、布尔量词必须分开。
- DTO 视图是独立 projection 层，不是集合验证的替代品。

## Review Inputs

- `model-reviewer`（对早期草案）：REJECT；方向正确，但缺少 typed subject、expression、quantifier、outcome、effect boundary。
- `proof-reviewer`（对早期草案）：APPROVE-WITH-CHANGES；对象树方向正确，但 proof lowering 需要全称/存在量词、guard/anyOf/oneOf/not 语义、verdict/disposition 分离。
- `nop-reviewer`（对早期草案）：APPROVE-WITH-CHANGES；`IValidator`/`ErrorBean`/severity/i18n/xdef/source location 集成需要收紧。
- `constraint-arch-reviewer`（对骨架）：APPROVE-WITH-CHANGES；B1/B2/M1–M6 已解决。
- `model-reviewer`（最终审查）：APPROVE-WITH-CHANGES；2 Blocker（NA 组合/proof 语义、`IFactResolver` 不可达）+ 4 Major（`Focus`/PATH、aggregate binder、builder 验证、derived property 契约）。Delta 复核：APPROVE，无剩余 Blocker/Major。
- `proof-reviewer`（最终审查）：APPROVE-WITH-CHANGES；3 Blocker（proof 代数、`ForEach`/quantifier 区分、params）+ 4 Major（blanket unprovable、registry 复合 constructor、branch evidence、`GuardSat`）。Delta 复核剩 2：参数全称绑定与 assumptions 规则矛盾、common witness 未比较 params；`ProofValue` 与 pointwise `RuleResult` 同层。已改为 universal 参数契约、完整 assignment 比较、最终 `CheckVerdict` 与 pointwise `RuleResult` 分离。最终 Delta 复核：APPROVE，无剩余 Blocker/Major。
- `constraint-arch-reviewer`（最终审查）：APPROVE-WITH-CHANGES；2 Blocker（结果代数、proof denotation）+ 3 Major（roadmap 依赖、registry key set、ORM 模块）。Delta 复核：APPROVE，无剩余 Blocker/Major。
- `nop-reviewer`（最终审查）：APPROVE-WITH-CHANGES；无 Blocker，2 Major（`ConstraintViolation` 与 Jakarta Bean Validation 重名、`messageKey` 经 `resolveErrorBean` 的 `errorCode` 查表无法按独立 key 解析）。已分别改为 `ConstraintDiagnostic` 与显式 `getErrorDescription(locale, messageKey, params)` 解析。Delta 复核剩 1 Major：解析后未设置 `ErrorBean.resolved=true` 会被 `DefaultValidationErrorCollector` 按 `errorCode` 重译；已补充递归 `setResolved(true)` 与 collector 测试。最终 Delta 复核：APPROVE，无剩余 Blocker/Major。
- 用户设计反馈：authoring DSL 过于复杂；应使用 `when="expr"` 这类表达式属性，复用 `filter-bean.xdef` 做集合过滤、复用 `query-bean` 的 `aggregates` 格式做汇总。已改为复用 Nop 表达面，canonical AST 只作为 compiler 输出；`filter-bean`/`QueryBean.aggregates` 不成为第二语义源。
- 用户澄清：`when` 也可以是子节点，仿照 record 的设计即可；这只是方向性提议，不是强制属性写法，应参考此前的 xdef 采用类似设计。曾改为 `<when>` 子节点（`xpl-fn`）与 `when` 属性（`expr`）并存、`<check><expr>` 子节点与 `check expr` 属性并存。
- 用户最终澄清：只使用一种 authoring 结构；已经使用子节点，就不再使用属性。已收敛为 `<when>` 子节点与 `<check><expr>`/`<check><filter>` 子节点，移除 `when`/`check expr` 属性简写。

## Conclusion

设计定稿为单一 canonical `ConstraintModel`：`ConstraintDslModel`/`ConstraintModelDraft` 经 `ConstraintModelCompiler` 编译为不可变 plan；运行时与 proof 共享 `RuleResult` 四值语义。v1 覆盖 typed object-tree rules、`Focus`/`ForEach`/quantifier、`CollectionCheck`、`FactCall`、`Select`/aggregate、derived properties、total obligation lowering、witness/traceability、Nop `IValidator` adapter 与 XMeta/ORM SPI；ORM adapter 位于 `nop-orm-constraint`。authoring surface 沿用 record 的 `<when>` 子节点风格，复用 Nop `xpl-fn` 子节点域、`filter-bean` 与 `QueryBean.aggregates` 字段形状；when/check 只使用子节点，不提供属性简写，canonical AST 只作为 compiler 输出。最终审查中 model/proof/constraint-arch/nop 四个 reviewer 均为 APPROVE-WITH-CHANGES，其 Blocker/Major 已修订；最终 delta 复核四个 reviewer 均 APPROVE，无剩余 Blocker/Major。

## Open Questions

- [ ] `expr` 的 v1 lower 覆盖边界：哪些形式进入 canonical AST，哪些保留为 opaque runtime-only；opaque 判定必须稳定并可测试。
- [ ] `filter-bean` 的 `<expr>` escape hatch 在 v1 是否全支持；若支持，必须走 XLang 编译路径，不能直接交给 `FilterBeanEvaluator`。
- [ ] Projection/DTO 是否在 M3 落地，还是延后到独立 roadmap。
- [ ] 是否需要扁平 `ConstraintCatalog` 兼容视图；nop-entropy 当前没有 `constraint-dsl.xdef` 可迁移。
- [ ] proof adapter 的 v1 参考实现覆盖哪些 constructor；哪些只登记 `UNSUPPORTED_CONSTRUCT`。
- [ ] `ConstraintModelManager` 的缓存键/失效策略如何与 Nop 资源版本机制对齐。
- [ ] `nop-constraint` 与 `nop-orm-constraint` 的模块边界何时再拆出 `api/core/xdef/nop`。

## References

- `ai-dev/design/00-design-writing-guide.md`
- `ai-dev/lessons/19-doc-ssot-and-evidence-first.md`
- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/validator.xdef`
- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/xmeta.xdef`
- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/record/record-mapping.xdef`
