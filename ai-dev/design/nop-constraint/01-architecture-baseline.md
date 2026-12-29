# Architecture Baseline — 分层、核心对象与边界

**范围**：`nop-constraint` 的架构分层、核心对象职责、模块边界、依赖方向与单语义源。

**状态**：WI1-WI3 已落地（分层、核心对象与模块边界已实现并有测试覆盖，v1，nop-constraint 2.0.0-SNAPSHOT）；真实求解器为 SPI（未接线 `ConstraintEngine`），接线为后续工作项。

## 一、分层

```mermaid
flowchart TB
    A[XML xdef authoring surface] --> D[ConstraintDslModel]
    D --> C[ConstraintModelCompiler]
    B[Java ConstraintModelBuilder] --> D2[ConstraintModelDraft]
    D2 --> C
    C --> P
    P --> R[ConstraintEngine runtime]
    P --> F[ConstraintProofAdapter]
    R --> N[ConstraintIValidatorAdapter]
    R --> X[XMeta/ORM property resolver SPI]
    R --> J[IConstraintProjection optional layer]
    F --> E[Proof engines]
```

- **Authoring surface**：XML xdef 与 Java builder；只负责表达，不定义第二套语义。XML 沿用 record 的 `<when>` 子节点风格，表达式以子节点 CDATA 源文本承载，复用 Nop `filter-bean` 与 `QueryBean.aggregates` 字段形状，不另造表达式/过滤/聚合 DSL。Java builder 产出 `ConstraintModelDraft`，必须经过同一个 compiler 验证。
- **Authoring DTO**：`ConstraintDslModel` 是 xdef 绑定的可变/可序列化对象，继承 `AbstractComponentModel`，提供 `toNode()` 往返。
- **Compiler**：`ConstraintModelCompiler` 对 `ConstraintDslModel` 或 `ConstraintModelDraft` 做结构验证、语义验证、默认值、类型绑定、引用解析、表达式类型化，产出不可变 `ConstraintModel`。
- **Core plan**：`ConstraintModel` 是唯一 canonical artifact；运行时与 proof adapter 只消费它。
- **Runtime**：`ConstraintEngine` 在具体值上求值，产生 `ConstraintResult`。
- **Proof**：`ConstraintProofAdapter` 从同一 plan 派生 obligation；只处理受支持子集。
- **Integration**：`ConstraintIValidatorAdapter`、XMeta/ORM property resolver、可选 projection/DTO。

## 二、Canonical artifact 边界

这是本设计唯一的模型边界，其他对象不得再叫 `ConstraintModel`：

1. **`ConstraintDslModel`**：xdef 绑定的 authoring DTO。继承 `AbstractComponentModel`，有 `toNode()`；由 `DslModelParser` / `ResourceComponentManager` 加载，由 `constraint.register-model.xml` 注册。XDSL registry 缓存的是这个 DTO。
2. **`ConstraintModelCompiler`**：纯编译/验证入口。它完成默认值、类型绑定、`ref` 解析、表达式类型化、subject type 检查、`ConstraintObligationRegistry` 覆盖检查，并返回不可变 `ConstraintModel`。编译错误是结构化的 `ConstraintCompileError`，不是运行时 violation。
3. **`ConstraintModel`**：唯一 canonical plan。不可变、线程安全；运行时与 proof adapter 只消费它。它携带 `targetType`、`schema` 引用、params、`factDeclarations`、`derivedProperties`、`ConstraintSet` 集合、root rule、source/origin 信息。
4. **`ConstraintModelManager`**：按资源路径/版本缓存编译后的 `ConstraintModel`；资源变化时失效。它不是第二套 loader，只是编译结果缓存。
5. **`ConstraintModelBuilder`**：编程构造 `ConstraintModelDraft` 的入口；不经过 XML，也不产生 `ConstraintDslModel`。`ConstraintModelDraft` 不是 canonical plan，必须由 `ConstraintModelCompiler` 验证后才能得到 `ConstraintModel`；canonical 构造器不公开。

`ConstraintModel` 不直接由 XDSL registry 缓存；XDSL registry 缓存 `ConstraintDslModel`，`ConstraintModelManager` 缓存编译结果。这样 authoring DTO 与 canonical plan 不会混为一谈。

## 三、核心对象

| 对象 | 职责 |
|------|------|
| `ConstraintDslModel` | xdef 绑定的 authoring DTO；`toNode()` 往返；只用于加载/编辑 |
| `ConstraintModelDraft` | 编程构造的未验证草稿；只能经 `ConstraintModelCompiler` 变成 canonical plan |
| `ConstraintModel` | 唯一 canonical plan：`targetType`、`schema` 引用、params、`factDeclarations`、`derivedProperties`、`ConstraintSet` 集合、root rule |
| `ConstraintSet` | 命名、可复用、带 `subjectType`/params 的约束片段；不是泛型 `Fragment` |
| `ConstraintRule` | 规则 AST：`Check`、`AllOf`、`AnyOf`、`ExactlyOne`、`Not`、`When`、`Cases`、`Let`、`Ref`、`Focus`、`ForEach`、`CollectionCheck` |
| `BoolExpr` / `ValueExpr` | 封闭的 canonical typed expression AST：导航、字面量、变量、比较、布尔、presence、量词、聚合、算术、`Select`、`FactCall`、`Derived`、runtime-only `OpaqueExpr`；由 compiler 从 `expr`/`filter-bean`/`QueryBean.aggregates` 形状 lower 得到，不是 XML authoring surface |
| `ConstraintSubject` / `ConstraintSubjectRef` | 当前 focus 的 subject 描述：root/current/path、声明类型、cardinality |
| `ConstraintQuantifier` | 布尔量词：domain、element type、all/any/none；不产生诊断 |
| `ConstraintFactDecl` | `FactCall` 的声明：name、argTypes、resultType、async |
| `ConstraintDerivedProperty` | 纯、确定性、typed 的 derived property 定义；`opaque` 时 proof 返回 `UNPROVABLE` |
| `ConstraintValidationContext` | 参数、locale、facts/resolver、collection strategy、unknown policy、limits |
| `RuleResult` | 内部四值组合值：`SATISFIED` / `VIOLATED` / `UNKNOWN` / `NOT_APPLICABLE` |
| `ConstraintResult` | `RuleResult` 投影出的 `EvalOutcome`、`Applicability`、diagnostics、summary |
| `ConstraintDiagnostic` | 数据路径、code、messageKey、params、severity、source、constraintId、obligationId、causes、disposition |
| `EvalOutcome` | `SATISFIED` / `VIOLATED` / `UNKNOWN` |
| `Applicability` | `APPLICABLE` / `NOT_APPLICABLE(reason)` / `UNKNOWN(reason)` |
| `Disposition` | `EVALUATED` / `WAIVED` / `NOT_REGISTERED`；post-evaluation，不是 truth value |
| `CheckVerdict` / `Witness` | proof 的最终 verdict：`PROVED` / `VIOLATED(witness)` / `UNPROVABLE(reason)`；pointwise branch evidence 使用 `RuleResult`；ground witness、assignment、branchStatuses、obligationId |
| `ConstraintObligationRegistry` | 每个封闭 plan node kind 的唯一 `LoweringRule` 注册表；缺失注册是编译/加载错误 |
| `ConstraintObligationLowerer` | 对每个 plan node 的 total lowering：`obligation(s)` 或 `Unprovable(reason, node)` |
| `ConstraintObligation` | proof 目标 AST：复合 `And`/`Or`/`Not`/`ExactlyOne`/`When`/`Cases`/`RuleForAll`/`QuantifierForAll`/`QuantifierExists`/`Let`/`Focus` 与原子 obligation |
| `ConstraintProofAdapter` | 对 obligation 求解的 SPI；不直接读 XML，不维护第二张 kind→guard 表 |
| `IConstraintSchema` | 只读查询 facade：kind/member/optional/null/union-tag；不能引入类型 |
| `IPropertyResolver` | XMeta/ORM 逻辑属性解析，包括 alias/计算属性；不定义类型 |
| `IFactResolver` | 外部事实读取；缺失事实返回 UNKNOWN/unprovable |
| `IConstraintProjection` | 可选 DTO 投影；纯、确定性、typed |
| `ConstraintModelCompiler` | 语义验证/编译 pass；接受 `ConstraintDslModel` 或 `ConstraintModelDraft`，产出不可变 `ConstraintModel` |
| `ConstraintModelBuilder` | 编程构造 `ConstraintModelDraft`；不直接产出 canonical plan |
| `ConstraintIValidatorAdapter` | Nop `IValidator<T>` 适配器；构造时绑定 `ConstraintValidationContext` |

## 四、RuleResult、Outcome / Applicability / Disposition

这些轴不能混用；内部组合使用 `RuleResult` 四值，公开轴是它的投影：

- **`RuleResult`**：`SATISFIED` / `VIOLATED` / `UNKNOWN` / `NOT_APPLICABLE`。组合表在 `02-model-semantics.md` 中定义；`NOT_APPLICABLE` 不参与 `AnyOf`/`ExactlyOne` 的 satisfied 计数。
- **`EvalOutcome`**：`SATISFIED` / `VIOLATED` / `UNKNOWN`。这是公开的求值结果；`UNKNOWN` 不是 false。
- **`Applicability`**：`APPLICABLE` / `NOT_APPLICABLE(reason)` / `UNKNOWN(reason)`。`NOT_APPLICABLE` 投影为 `outcome=SATISFIED`，但 `applicability` 明确标记未求值；`isValid()` 接受 `NOT_APPLICABLE`。
- **`Disposition`**：`EVALUATED` / `WAIVED` / `NOT_REGISTERED`。这是求值后的治理状态，不是 truth value；`waived` 不参与 `AnyOf`/`ExactlyOne`/`Not` 的布尔代数。
- **`CheckVerdict`**：`PROVED` / `VIOLATED(witness)` / `UNPROVABLE(reason)`。它是 `∀p,x` 目标的最终 verdict：`PROVED` 当且仅当每个点产生 `SATISFIED` 或 `NOT_APPLICABLE`；`VIOLATED` 当且仅当存在可重放的 `VIOLATED` 点；否则 `UNPROVABLE`。它映射到 `EvalOutcome`：`PROVED`→`SATISFIED`，`VIOLATED`→`VIOLATED`，`UNPROVABLE`→`UNKNOWN`。pointwise `NOT_APPLICABLE` 不是最终 verdict；branch evidence 使用 `RuleResult`。`Disposition` 独立于 `CheckVerdict`。

`ConstraintResult` 同时携带 `outcome`、`applicability`、diagnostics 与 summary；`ConstraintDiagnostic.disposition` 记录 post-evaluation 状态。`isValid()` 定义为 `outcome == SATISFIED`；`UNKNOWN` 为 false，`NOT_APPLICABLE` 为 true。组合表在 `02-model-semantics.md` 中定义。

## 五、Subject 与量词契约

- **`ConstraintSubject`**：`{ ref: ConstraintSubjectRef, declaredType: TypeRef | DYNAMIC, cardinality: SINGLE | COLLECTION }`。
- **`ConstraintSubjectRef`**：`ROOT`、`CURRENT`、`PATH(ValueExpr)`。root subject 由 `ConstraintEngine.validate(value, model, context)` 的 `value` 提供；`CURRENT` 是当前 rule focus；`PATH` 是显式导航。
- **`Focus`**：`Focus(ValueExpr target, Rule body)` 是 rule-level 单对象 focus 操作；`target` 缺失/为 null 时 `NOT_APPLICABLE`，非对象时 `UNKNOWN`；它不是量词。嵌套单对象 fragment 用 `Focus(path, Ref(setId))`。
- **`ConstraintSet.subjectType`**：声明该 fragment 期望的 subject 类型。`Ref` 在编译期检查当前 focus 的静态类型是否可赋给 `subjectType`；`ForEach` 检查集合元素类型是否可赋给 body 的 subject type。`DYNAMIC` 允许运行时检查，但 proof 返回 `UNPROVABLE`。
- **`ConstraintQuantifier`**：`{ kind: ALL | ANY | NONE, domain: ValueExpr, elementVar, elementType, body: BoolExpr }`。它是布尔表达式，不产生诊断。
- **`ForEach`**：`{ collection: ValueExpr, elementVar, indexVar?, body: ConstraintRule }`。它是 rule-level diagnostic lifting；元素 subject 是 `CURRENT`，带元素类型和元素数据路径。`ForEach` 与 `ConstraintQuantifier` 都会绑定元素变量，但只有 `ForEach` 产生元素级诊断。
- **纯求值边界**：`ConstraintEngine` 是纯的，只返回 `ConstraintResult`；它不写 collector、不应用 waiver、不修改模型或输入。`ConstraintIValidatorAdapter` 负责写 `IValidationErrorCollector`、应用 disposition/waiver、映射 `ErrorBean`。

## 六、Schema 与类型边界

- `ConstraintModel.targetType` 引用 XMeta 类型；`ConstraintModel.schema` 是 XMeta/schema 的引用/id，或编程调用方提供的只读 `IConstraintSchema`。
- `IConstraintSchema` 只是 XMeta 的查询 facade：kind、member、optional/null、union tag、collection element type。它不能声明新类型，也不能内联类型定义。
- `IPropertyResolver` 只解析逻辑属性名、alias、计算属性；它不定义类型。
- `ConstraintModel.factDeclarations` 声明 `FactCall`；`ConstraintModel.derivedProperties` 声明纯、确定性、typed 的 derived property。derived property 是值定义，不是类型定义；`opaque` 属性在 proof 中返回 `UNPROVABLE`。
- XMeta 是对象形状/类型的唯一 owner；ORM 是存储映射 owner；ConstraintModel 不引用数据库列。
- `ConstraintModel` 可以有多个实例（按场景/入口/phase），但都引用同一个 XMeta 类型。

## 七、模块与包边界

首期新增两个 Maven 模块：

```text
nop-kernel/nop-constraint
  io.nop.constraint.model       // ConstraintModel/Set/Rule/BoolExpr/ValueExpr/Outcome
  io.nop.constraint.core        // compiler, ConstraintEngine, result, context, obligation registry
  io.nop.constraint.xdef        // XNode loader, source location, xdef binding
  io.nop.constraint.nop         // ConstraintIValidatorAdapter, ErrorBean mapping
  io.nop.constraint.projection  // optional IConstraintProjection/DTO

nop-persistence/nop-orm-constraint
  io.nop.orm.constraint         // OrmConstraintSchema, OrmPropertyResolver
```

xdef 文件放在：

```text
nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/constraint/
```

`nop-constraint` 不依赖 `nop-orm`、`nop-app-*`、proof engine 或任何业务模块。XMeta adapter 可放在 `nop-constraint`（依赖 `nop-xlang`）；ORM adapter 放在 `nop-orm-constraint`，依赖 `nop-orm` 与 `nop-constraint`。依赖方向是 `nop-orm-constraint -> nop-orm`、`nop-orm-constraint -> nop-constraint`；core 不反向依赖 ORM。

## 八、依赖方向

- `nop-constraint` → `nop-api-core`（`IValidator`、`ErrorBean`、`SourceLocation`）、`nop-commons`、`nop-core`/`nop-xlang`（`XNode`、xdef、filter-bean）。
- `nop-constraint` 不依赖 `nop-orm`；XMeta/ORM 通过 `IConstraintSchema` / `IPropertyResolver` SPI 接入。
- `nop-orm-constraint` 依赖 `nop-orm` 与 `nop-constraint`；`nop-orm` 不依赖 `nop-constraint`。
- `nop-constraint` 不依赖外部 proof engine；`ConstraintProofAdapter` 是 SPI。nop-constraint 自带 `ReferenceProofAdapter` 参考实现（有限枚举 ground domain 与参数域的完备枚举求解器），外部引擎按同一 SPI 接入。
- `nop-constraint` 不依赖业务模块；业务模块通过 API 使用它。
- `ConstraintIValidatorAdapter` 依赖 `nop-api-core`；不把 `IValidator` 类型泄漏进 core plan。

## 九、单语义源与 proof 总契约

- **唯一语义源**：`ConstraintModel` + `ConstraintObligationRegistry`。
- **XML xdef**：authoring surface，只做结构验证；不定义第二套语义。
- **Nop `validator.xdef` / `ValidatorModel`**：既有扁平 checks，保留兼容；不是新模型的核心。
- **扁平 catalog**：nop-entropy 当前没有 `constraint-dsl.xdef`。如果未来需要扁平兼容视图，它叫 `ConstraintCatalog`，只能单向 lower 到 `ConstraintModel`，不保留独立 proof 语义。
- **Proof lowering**：`ConstraintObligationLowerer` 对每个 plan node 是 total function；每个封闭 node kind 必须由 `ConstraintObligationRegistry` 注册 `LoweringRule`。缺失注册是编译/加载错误。父组合使用与运行时相同的四值代数：`UNPROVABLE` 是 unknown，不得静默当作 true/false；`AllOf` 的 violated 子节点、`AnyOf` 的 proved 子节点等 sound short-circuit 允许；`AnyOf`/`ExactlyOne` 的 composite violation 需要同一 ground value 上的 common witness，否则 `UNPROVABLE`。不得丢弃子节点。
- **Engine capability**：`ConstraintProofAdapter.canSolve(obligation, assumptions)` 只回答“这个 obligation 能否由该引擎求解”；它不决定语义，也不改变 lowering 的总性。
- **诊断通道**：`ErrorBean` → `IValidationErrorCollector` → `NopValidateException` 是 Nop 的 canonical channel；`ConstraintDiagnostic` 是 typed view，不是第二套诊断真相。

## 十、IValidator 适配器与 context

`IValidator<T>` 只有 `(T, IValidationErrorCollector)`，不能携带 facts/policies/limits。因此：

- `ConstraintIValidatorAdapter<T>` 在构造时绑定一个 `ConstraintValidationContext`（或由 factory 提供）；`validate(T, collector)` 使用这个绑定 context。
- 需要 per-call context 的调用方使用 `ConstraintEngine.validate(value, model, context)`；adapter 不提供 per-call context 重载。
- adapter 不读取 ThreadLocal；locale 默认从 `ContextProvider.currentLocale()`/`ErrorMessageManager` 获取，显式 override 只用于测试。
- adapter 的 `validateAsync` 只在真正异步时 override；默认 `IValidator.validateAsync` 是 same-thread `futureRun`。override 时必须捕获 context，并保证 collector 调用顺序安全。
- adapter 不吞 `collector.addError` 抛出的异常；`DefaultValidationErrorCollector` 的 fatal 行为必须原样传播。

## 十一、拒绝了什么

| 方案 | 拒绝理由 |
|------|----------|
| 把约束塞进 XMeta | XMeta 是唯一类型描述；约束是上下文相关、可多份、含治理语义；集合/跨对象约束不适合单对象 XMeta |
| 复用 `ValidatorModel` / `validator.xdef` | 扁平 checks，无对象树、集合、组合、typed outcome；会限制模型 |
| 保留扁平规则目录作为 proof 语义源 | 运行时与证明会出现两套语义，必然漂移 |
| 强制 DTO projection 才能验证集合 | 丢失元素路径、空集合语义、重复元素和集合整体约束 |
| 直接照搬 GraphQL | GraphQL 是 typed schema + selection，不是 validation；只借用 fragment/selection/composition 思想 |
| 把 severity/waiver 当 truth value | 会破坏 anyOf/oneOf/not 的布尔代数；治理是 disposition，不是 predicate |
| 让 `ConstraintModel` 同时充当 authoring DTO 与 canonical plan | 编译边界不清；本设计用 `ConstraintDslModel` + `ConstraintModelCompiler` 分离 |
| 自造封闭 XML 表达式树 | 重复 `expr`/`filter-bean`/`query-bean` 已有能力，作者要学第二套语法；改为复用 Nop 表达面，compiler lower 到 canonical AST |
| 直接执行 `QueryBean`/SQL 做对象树聚合 | `QueryBean` 是 ORM/SQL 查询模型，不是内存对象树求值器；只复用 `aggregates` 字段形状与 `filter-bean`，不引入 ORM 依赖 |

## 十二、风险与待定

- authoring surface 沿用 record 的 `<when>` 子节点风格，复用 Nop `xpl-fn` 子节点域/`filter-bean`/`QueryBean.aggregates` 字段形状；canonical typed AST 是编译结果，不是作者面。opaque expr 只能 runtime 求值，proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`。
- `expr`/`filter-bean`/`query-bean` 的语义漂移风险：compiler 必须 lower 到同一 canonical AST；不能直接执行两套 evaluator，也不能让 filter-bean 成为第二语义源。
- v1 以 package 划分边界（`io.nop.constraint.model/core/xdef/nop/projection`），不拆分 Maven 模块；模块边界即第七节的两个 Maven 模块。
- Projection/DTO 在 v1 中作为可选层交付（`io.nop.constraint.projection`，含 `projection.register-model.xml`）。
- proof adapter 的 v1 支持子集由 `ReferenceProofAdapter` 承载；引擎能力登记按 `ConstraintProofAdapter.canSolve(obligation, assumptions)`。
- `ConstraintModelManager` 按资源路径 + 资源 mtime 缓存编译结果，资源变化即失效。
