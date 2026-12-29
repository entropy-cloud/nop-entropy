# Runtime and Integration — 编程入口、Nop 适配与 XMeta/ORM

**范围**：`ConstraintEngine`、`ConstraintModelCompiler`、`ConstraintModelBuilder`、`ConstraintIValidatorAdapter`、XMeta/ORM SPI、projection/DTO、错误码与 i18n。

**状态**：WI1-WI3 已落地（`ConstraintEngine`/`ConstraintModelCompiler`/`ConstraintModelBuilder`/`ConstraintIValidatorAdapter` 已实现并有测试覆盖，v1，nop-constraint 2.0.0-SNAPSHOT）；真实求解器为 SPI（`ReferenceProofAdapter` 未接入 `ConstraintEngine`），XMeta/ORM 自动挂接为后续工作项。

## 一、编程入口

### 1.1 模型构造

```java
ConstraintModelDraft draft = ConstraintModelBuilder.model("app.Order")
        .targetType("app.Order")
        .schema("/app/order.xmeta")
        .param("maxItems", TypeRef.INT, true)
        .set("OrderItem", set -> set.subjectType("app.OrderItem").rule(...))
        .root(rule -> rule.allOf(...))
        .buildDraft();
ConstraintModel model = ConstraintModelCompiler.compile(draft);
```

- `ConstraintModelBuilder` 只构造 `ConstraintModelDraft`，不经过 `ConstraintDslModel`；draft 不是 canonical plan。
- `ConstraintModelCompiler.compile(draft)` 运行与 XML 路径相同的验证 pass，返回不可变 `ConstraintModel`；canonical 构造器不公开。
- 编程构造的 draft 没有 source；编译后的 `ConstraintModel` 使用 `SourceRef.NONE`。`buildDraft()` 冻结 draft；canonical plan 不可变、线程安全。

### 1.2 XML 加载

- `ConstraintDslModel` 继承 `AbstractComponentModel`，提供 `toNode()`；由 `DslModelParser` / `ResourceComponentManager` 加载。
- `constraint.register-model.xml` 注册 `constraint-model.xml` 的 xdsl loader；XDSL registry 缓存 `ConstraintDslModel`。
- `ConstraintModelCompiler.compile(ConstraintDslModel)` 与 `compile(ConstraintModelDraft)` 做同一套语义验证并产出不可变 `ConstraintModel`。
- `ConstraintModelManager` 按资源路径/版本缓存编译结果；资源变化时失效。
- 不新增平行的 `ConstraintModelLoader`；加载走 Nop 既有资源/模型机制。

### 1.3 求值

```java
ConstraintResult result = ConstraintEngine.validate(value, model, context);
CompletionStage<ConstraintResult> async = ConstraintEngine.validateAsync(value, model, context);
```

- `ConstraintEngine` 是纯求值器：只读输入、只返回结果；不写 collector、不应用 waiver、不修改模型。
- `ConstraintValidationContext` 显式携带 params、locale、facts、collection strategy、unknown policy、limits、可选 `IServiceContext`/`IEvalContext`。
- 同步入口不阻塞：`FactCall` 返回 `PENDING` 时结果是 `UNKNOWN`；异步入口通过 `IFactResolver` 等待异步事实。`FactResult` 的 `MISSING`/`ERROR`/`TIMEOUT`/`CANCELLED` 都映射为 `UNKNOWN`，不是 `Missing` 或 false。
- 没有 ThreadLocal；context 显式传递。

### 1.4 表达式、过滤与聚合的求值

- `<when>`/`<expr>` 子节点承载表达式源文本（plain string，不经 xpl-fn 域）；compiler 把保守集合内的形式 lower 到 canonical `BoolExpr`/`ValueExpr`（lower 集合见 `03-dsl-and-xdef.md` §六），运行时优先执行 canonical AST。不能 lower 的形式进入 `OpaqueExpr` canonical node，由 `ExprEvaluator` 经 XLang（`SimpleExprHelper.compileSimpleExpr`）惰性编译并缓存后求值。
- `filter-bean` 的结构化操作由 `FilterBeanEvaluator`/`FilterBeanExpressionCompiler` 执行；`<expr>` escape hatch 走 XLang 编译路径。`filter` 的 `name` 相对当前元素解析，`$this` 是当前元素，`$root` 是 root subject。
- `<aggregate>` 的 `aggFunc`/`name`/`sourceField`/`formula`/`filter` 是 `QueryBean.aggregates`/`QueryAggregateFieldBean` 的字段形状；compiler lower 到 canonical `Aggregate`/`Select`，由 `ConstraintEngine` 在内存对象树上求值。它不调用 `QueryBean`、ORM 或 SQL。
- `<when>` 子节点、`<check><expr>`/`<check><filter>` 子节点、`filter-bean`、`aggregate` 都只产生 canonical `When`/`Check`/`BoolExpr`/`Select`/`Aggregate`；运行时与 proof 不读取 XML，也不维护第二套语义。
- opaque expr 的运行时结果仍按 `RuleResult` 四值处理；proof 对无法 lower 的 expr 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`，不能把 opaque expr 当作 true/false。

## 二、结果与诊断

`ConstraintResult`：

```text
ConstraintResult {
  outcome: EvalOutcome,             // SATISFIED | VIOLATED | UNKNOWN
  applicability: Applicability,     // APPLICABLE | NOT_APPLICABLE | UNKNOWN
  diagnostics: List<ConstraintDiagnostic>,
  summary: { satisfied, violated, unknown, notApplicable }
}
```

- 内部组合使用 `RuleResult` 四值；`outcome`/`applicability` 是它的投影。`isValid()` 定义为 `outcome == SATISFIED`：`NOT_APPLICABLE` 被接受（没有适用规则），`UNKNOWN` 为 false。`isApplicable()` 单独检查 `applicability == APPLICABLE`。
- `effectiveDiagnostics()` 排除 `WAIVED`/`NOT_REGISTERED`；`diagnostics` 保留全部 typed 诊断。
- `toErrorBeans()` 通过 `ErrorMessageManager` 解析 i18n；`toCollector(collector)` 逐条 `addError`，不吞异常。

`ConstraintDiagnostic`：

```text
ConstraintDiagnostic {
  code, messageKey, params, severity,
  dataPath, source, constraintId, obligationId,
  causes, disposition
}
```

- `code` 是稳定错误码；`messageKey` 是 i18n key 或模板 fallback；`params` 不预本地化。
- `dataPath` 是运行时数据路径；`source` 是文件/行/列/attr；两者分开。
- `causes` 用于 `AnyOf`/`ExactlyOne`/`Not`/`Cases` 的组合失败；`AnyOf` 保留所有 branch cause，`ExactlyOne` 区分零个/多个满足，`Not` 带被否定 predicate 的 origin。

## 三、Nop `IValidator` 适配

### 3.1 适配器

```java
ConstraintIValidatorAdapter<T> adapter =
    new ConstraintIValidatorAdapter<>(model, context);
adapter.validate(value, collector);
```

- `ConstraintIValidatorAdapter<T> implements IValidator<T>`；名字避免 `ConstraintValidator`（Jakarta 已有同名接口）和 `ConstraintModelValidator`（读作“验证 ConstraintModel 的验证器”）。
- 构造时绑定 `ConstraintValidationContext`；`validate(T, collector)` 使用绑定 context。
- `IValidator<T>` 没有 context 参数；需要 per-call context 的调用方使用 `ConstraintEngine.validate(value, model, context)`。adapter 不提供 per-call context 重载。
- adapter 不读取 ThreadLocal；locale 默认从 `ContextProvider.currentLocale()` / `ErrorMessageManager` 获取，显式 override 只用于测试。
- `validateAsync` 只在真正异步时 override；默认 `IValidator.validateAsync` 是 same-thread `futureRun`。override 时必须捕获 context，并保证 collector 调用顺序安全。
- adapter 不吞 `collector.addError` 抛出的异常；`DefaultValidationErrorCollector` 的 fatal 行为原样传播。

### 3.2 ErrorBean 映射

| `ConstraintDiagnostic` | `ErrorBean` |
|-----------------------|-------------|
| `code` | `errorCode` |
| `messageKey` | `description`（`toErrorBeans()` 按 `messageKey` 解析；见 §3.4） |
| `params` + `dataPath` + `constraintId` + `obligationId` + `sourcePath` + `line` + `attr` | `params` |
| `severity` | `severity`（int） |
| `source` | `sourceLocation`（`ErrorBean.loc(SourceLocation)`） |
| `causes` | `details`（递归映射） |
| `disposition` | 不进入 `ErrorBean`；adapter 只发 effective diagnostics |

- `ErrorBean.sourceLocation` 用 `SourceLocation`，不是只放 params；`dataPath` 放 params。
- `ErrorBean` 的 `errorStatus`、`bizFatal`、`forPublic` 在 v1 不设置；`errorDescription`/`errorParams` 是旧字段，新模型使用 `description`/`params`。
- `ErrorBean` 的 `severity` 是 int，越高越严重；`ErrorBean.compareTo` 按 severity 降序。
- `ConstraintResult.toErrorBeans()` 与 `toCollector()` 都解析 i18n；`ListValidationErrorCollector` 不解析，因此不能把未解析的 bean 直接交给它作为最终结果。
- `code` 与 `messageKey` 是独立字段，允许 `code != messageKey`。`toErrorBeans()` 不依赖 `ErrorMessageManager.resolveErrorBean` 的 `errorCode` 查表来解析 `messageKey`：它显式调用 `ErrorMessageManager.instance().getErrorDescription(locale, messageKey, params)` 填入 `description`，并保持 `errorCode = code`。`resolveErrorBean` 只用于 `errorCode == messageKey` 的兼容路径。
- 若 `messageKey` 没有对应消息，按 `messageKey` 作为模板 fallback（用 `params` 插值）；不静默改用 `code` 的翻译。`code` 只承担稳定错误码/机器匹配职责。
- `messageKey` 解析/fallback 完成后，`toErrorBeans()` 必须对 bean 及其递归 `details` 子 bean 调用 `ErrorBean.setResolved(true)`；`toCollector()` 在 `collector.addError` 之前也必须完成同样的标记。否则 `DefaultValidationErrorCollector.addError` 会再次调用 `resolveErrorBean(error, true)`，按 `errorCode` 覆盖已解析的 `description`。

### 3.3 severity 与 collector

`ConstraintSeverity` 映射：

| DSL | int | 语义 |
|-----|-----|------|
| `ERROR` | 100 | 默认；fatal |
| `WARN` | 50 | 可收集，不 fatal |
| `INFO` | 10 | 可收集 |

- `ConstraintIValidatorAdapter` 默认 `fatalSeverity=100`；`DefaultValidationErrorCollector(100)` 对 `ERROR` 抛错，对 `WARN`/`INFO` 收集。
- `IValidationErrorCollector.THROW_ERROR` 对任何 error 都抛；这是调用方选择，不改变 severity 映射。
- `enforce=GUARD` → `ERROR`；`enforce=AUDIT` → `WARN`；`enforce=OFF` → `NOT_REGISTERED`（不进入 effective diagnostics）。
- `waiver` 是 `Disposition.WAIVED`，不是 severity；waived diagnostic 不进入 effective diagnostics，但保留在 `diagnostics` 中供审计。
- `unknownPolicy=FAIL_CLOSED` 时，adapter 把 `UNKNOWN` 映射为 `nop.err.constraint.unknown` violation（默认 ERROR）；`INDETERMINATE` 时保留 `UNKNOWN` 结果、不伪造 violation，但 `isValid()` 仍为 false。默认 adapter 使用 `FAIL_CLOSED`。

### 3.4 错误码与 i18n

- `ConstraintErrors` 集中定义稳定错误码：`ERR_CONSTRAINT_UNKNOWN`、`ERR_CONSTRAINT_TYPE`、`ERR_CONSTRAINT_REF`、`ERR_CONSTRAINT_REQUIRED`、`ERR_CONSTRAINT_UNIQUE`、`ERR_CONSTRAINT_SIZE`、`ERR_CONSTRAINT_SORTED`、`ERR_CONSTRAINT_CASE` 等。
- i18n key 使用 `nop.err.constraint.*`；`messageKey` 是 `description` 的权威 key，也是无消息时的模板 fallback。`code` 是稳定错误码，二者可以不同。
- 不把本地化文本写进 `ConstraintDiagnostic`；由 `ErrorMessageManager` 解析。
- `toErrorBeans()`/`toCollector()` 必须测试：`code != messageKey` 时按 `messageKey` 解析；`messageKey` 无消息时按模板 fallback；`errorCode` 仍为 `code`。
- 必须测试 `code` 与 `messageKey` 都有不同 i18n 消息时，bean 经过 `DefaultValidationErrorCollector` 后仍保留 `messageKey` 文本且 `isResolved() == true`；不能依赖 `resolveErrorBean` 的 `errorCode` 路径。
- `ConstraintCompileError` 也有稳定错误码与 `SourceRef`；编译错误不是运行时 violation。

## 四、XMeta / ORM 集成

- `ConstraintModel.targetType` 引用 XMeta 类型；`schema` 是 XMeta/schema 引用/id。
- `XMetaConstraintSchema implements IConstraintSchema`：只读查询 kind/member/optional/null/union tag/element type；不能声明新类型。
- `IPropertyResolver` 解析逻辑属性名、alias、计算属性；XMeta/ORM 适配器实现它。`ConstraintModel` 不引用数据库列。
- `ConstraintModel.derivedProperties` 声明纯、确定性、typed 的 derived property；运行时优先使用声明定义，proof 只内联声明定义。只有 resolver 实现、没有声明的计算属性是 opaque：proof 在 truth 或 witness 依赖它时返回 `UNPROVABLE`，witness replay 必须使用同一 resolver。
- `ConstraintModel.factDeclarations` 声明 `FactCall`；`IFactResolver` 是运行时事实入口，proof 只接受 assumption，不执行 I/O。
- XMeta 是对象形状/类型的唯一 owner；ORM 是存储映射 owner；ConstraintModel 是约束 owner。三者可以多对多引用，但不互相复制定义。
- `XMeta.selections` 是 GraphQL field selection，不是 DTO projection；`orm/view-entity.xdef` 是数据库 view entity，不是计算 DTO。
- `ConstraintModel` 可以按场景/入口/phase 有多份；都引用同一个 XMeta 类型。
- XMeta adapter 可放在 `nop-constraint`（依赖 `nop-xlang`）；ORM adapter 放在 `nop-persistence` 下的 `nop-orm-constraint` 模块，依赖 `nop-orm` 与 `nop-constraint`。`nop-constraint` 不依赖 `nop-orm`。

## 五、Projection / DTO

`ProjectionModel` 是独立可选层：

```text
ProjectionModel {
  sourceType, targetType, params,
  fields: [ { name, expr, source } ]
}
```

- 纯、确定性、只读；不调用外部服务，不产生副作用。
- `ProjectionEvaluator` 从源对象树计算 DTO；`ConstraintModel` 可以以 DTO 的 `targetType` 验证 DTO。
- 例：`Order + items -> OrderSummary { itemCount, totalAmount, duplicateSkuCount }`。
- `ProjectionModel` 不替代集合语义：元素级验证仍用原集合上的 `ForEach`，集合整体约束仍用 `CollectionCheck`；projection 只计算值树，不判断合法。
- projection 字段以 declared derived property 的形式内联进约束模型：`ProjectionConstraintInliner` 把 projection field 定义作为 derived property 写到 base draft 的副本上（不改原 draft/model），再经同一个 `ConstraintModelCompiler` 编译验证；因此 DTO 约束享受与手写 derived property 相同的 proof 内联语义。
- `ConstraintDiagnostic.dataPath` 指向 DTO 字段；`origin` chain 包含 projection field 与源路径。
- proof adapter 必须能看到 projection 定义；外部服务、非确定性函数或不可判定计算返回 `UNPROVABLE`。
- `projection-model.xdef` 独立于 `constraint-model.xdef`；不把 projection 塞进 constraint model。

## 六、确定性与去重

- violation 顺序稳定：severity 降序，然后 `dataPath`、`code`、`obligationId`。
- 去重键：`(obligationId, dataPath, code)`；共享 `Ref` 在同一 focus 的重复诊断只保留一次。
- `AnyOf`/`ExactlyOne`/`Not` 的组合失败必须保留 branch causes；不能只给一个无来源的 code。
- `ForEach` 的元素顺序：`Seq` 按 index；`Map` 按 key；`Set` 按 schema 提供的稳定顺序或 element key。没有稳定顺序时，诊断按 `dataPath`/element key 排序。
- 每轮求值可对 `(setId, focus identity, args)` 做 memoization；memoization 不得改变诊断顺序或 disposition。

## 七、验证边界

- `ConstraintEngine` 的纯求值测试：单对象、嵌套对象、集合整体、`ForEach`、空集合、`Missing`/`Null`、`Unique`、`AnyOf`/`ExactlyOne`/`Not`、`Ref`、`Let`、`Cases`。
- `ConstraintEngine` 的语义测试：`RuleResult` 四值组合、`ExactlyOne` 的 `SATISFIED+UNKNOWN`、`When`/`Cases` 的 `NOT_APPLICABLE`、`Focus`、`Select`/`Aggregate`、`FactCall` 的 `UNKNOWN`、derived property。
- authoring surface 测试：`<when>` 子节点的 false/unknown、`<check><expr>`/`<check><filter>` 子节点、`filter-bean` 的 `<filter>`（含 `<expr>` escape hatch）、`QueryBean.aggregates` 形状的 `count`/`sum`/`min`/`max`、opaque expr 的 runtime/proof 边界。
- `ConstraintModelCompiler` 的负例：ref 缺失/环、subject type 不匹配、`Not` 非 pure、缺少 `LoweringRule`、表达式类型错误、fact/derived 声明不匹配。
- builder/XML parity：同一模型产生同一 canonical plan；同一 invalid model 被两条路径以同样错误拒绝。
- `ConstraintIValidatorAdapter` 的测试：severity/fatal、collector 抛异常、i18n（`code != messageKey`、未解析 key 的模板 fallback、`setResolved(true)` 后经 `DefaultValidationErrorCollector` 不被 `errorCode` 重译）、`ErrorBean.loc`、`details`、`UNKNOWN` 的 `FAIL_CLOSED`/`INDETERMINATE`。
- XMeta/ORM 适配器测试：alias、计算属性、optional/null、union tag。
- projection 测试：纯函数、确定性、DTO 路径、proof 边界。
- proof adapter 测试：witness 重放、common witness、branch evidence、`UNPROVABLE` 原因、引擎能力边界。
