# Model Semantics — 值、规则、表达式与结果

**范围**：`ConstraintModel` 的 typed value model、subject/schema 契约、rule/expression AST、outcome 组合、集合语义、引用与效果边界。

**状态**：WI1-WI3 已落地（value model / rule/expression AST / outcome 组合语义已实现并有测试覆盖，v1，nop-constraint 2.0.0-SNAPSHOT）；Transition/DynamicForAll 发射路径为后续工作项。

## 一、Value model

约束求值面对的是 typed value，不是裸 Java 对象：

| Value | 语义 |
|-------|------|
| `Missing` | 路径不存在；与 `Null` 不同 |
| `Null` | 路径存在但值为 null |
| `Scalar` | string / integer / decimal / boolean / date / datetime 等标量 |
| `Object` | 有成员的对象；成员访问由 schema 提供 |
| `Seq` | 有序、保留重复的序列 |
| `Set` | 无序、按 schema 提供的稳定顺序迭代的集合 |
| `Map` | 按 key 访问的映射 |
| `Union` | 带 tag 的 union；分支由 schema 提供 |

`Seq` 与 `Set` 不混用：`Seq` 的路径用 index，`Set` 的路径用稳定 element key 或 schema 提供的迭代顺序；`Map` 的路径用 key。`Missing`、`Null`、`blank`、`empty` 是不同概念：

- `Missing`：没有这个值。
- `Null`：有值，值为 null。
- `blank`：字符串为空或仅空白（policy 可配置）。
- `empty`：字符串长度为 0、集合/Map size 为 0。

## 二、Schema 与 subject

### 2.1 Schema facade

`IConstraintSchema` 是 XMeta 的只读查询 facade，提供：

- `kindOf(value)`：scalar/object/seq/set/map/union；
- `members(objectType)`：字段名、类型、optional/null；
- `elementType(collectionType)`、`keyType(mapType)`；
- `unionTag(unionType)`、`branches(unionType)`；
- `propertyType(objectType, name)`、`isOptional`、`isNullable`。

它不能声明新类型，也不能内联类型定义。`ConstraintModel.schema` 是 XMeta/schema 的引用/id，或编程调用方提供的只读 `IConstraintSchema`。`IPropertyResolver` 只解析逻辑属性名、alias、计算属性；它不定义类型。XMeta 是对象形状/类型的唯一 owner。

### 2.2 Subject

`ConstraintSubject` 描述一个 rule 的 focus：

```text
ConstraintSubject {
  ref: ConstraintSubjectRef,          // ROOT | CURRENT | PATH(ValueExpr)
  declaredType: TypeRef | DYNAMIC,
  cardinality: SINGLE | COLLECTION
}
```

- root subject 由 `ConstraintEngine.validate(value, model, context)` 的 `value` 提供。
- `CURRENT` 是当前 rule focus；`Ref` 在同一个 focus 上应用 fragment；`ForEach` 把 focus 移到元素。
- `ConstraintSet.subjectType` 声明 fragment 期望的 subject 类型。`Ref` 在编译期检查当前 focus 的静态类型是否可赋给 `subjectType`；`ForEach` 检查集合元素类型是否可赋给 body 的 subject type。`DYNAMIC` 允许运行时检查，但 proof 返回 `UNPROVABLE`。
- `ConstraintSubjectRef.PATH(expr)` 是显式导航；它不改变 schema 的类型归属。
- `Focus(ValueExpr target, Rule body)` 是 rule-level 的单对象 focus 操作：把 `$this` 移到 `target`，给诊断路径加前缀，并保留目标类型。`Focus` 是单次选择，不是量词；`target` 为 `Missing`/`Null` 时返回 `NOT_APPLICABLE`，非对象时返回 `UNKNOWN`，静态类型不匹配是编译错误。嵌套单对象 fragment 用 `Focus(path, Ref(setId))` 复用；集合用 `ForEach`。

### 2.3 Quantifier 与 ForEach

`ConstraintQuantifier` 是布尔表达式：

```text
ConstraintQuantifier {
  kind: ALL | ANY | NONE,
  domain: ValueExpr,
  elementVar: String,
  elementType: TypeRef | DYNAMIC,
  body: BoolExpr
}
```

`ForEach` 是 rule-level diagnostic lifting：

```text
ForEach {
  collection: ValueExpr,
  elementVar: String,
  indexVar: String?,
  body: ConstraintRule
}
```

两者都绑定元素变量，但只有 `ForEach` 产生元素级诊断和数据路径。`ForEach` 不是 `ConstraintQuantifier` 的语法糖；`ConstraintQuantifier` 也不是 `ForEach` 的布尔投影。

## 三、Rule AST

`ConstraintRule` 是封闭的 AST：

```text
Rule :=
    Check(BoolExpr)
  | AllOf(Rule...)
  | AnyOf(Rule...)
  | ExactlyOne(Rule...)
  | Not(Rule)                         // 仅 pure predicate
  | When(BoolExpr guard, Rule body)
  | Cases(GuardedRule..., Rule? elseRule)
  | Let(String name, ValueExpr value, Rule body)
  | Ref(String setId, Map<String, ValueExpr> args)
  | Focus(ValueExpr target, Rule body)
  | ForEach(ValueExpr collection, String elementVar, String? indexVar, Rule body)
  | CollectionCheck(CollectionCheckSpec)

GuardedRule := { guard: BoolExpr, body: Rule }
```

`Check` 是唯一的原子断言。`required`、`range`、`size`、`unique` 等是 authoring surface 的 sugar，编译后落到 `Check` 或 `CollectionCheck`。

`Not` 只接受 pure predicate：`Check`、`AllOf`、`AnyOf`、`ExactlyOne`、`Not` 的 pure 组合，以及 pure 的 `Ref`/`Let`。`When`、`Cases`、`ForEach`、`Focus`、`CollectionCheck` 不是 pure predicate；需要否定时改写为 `When(guard, Not(body))` 或显式 `AnyOf`/`ExactlyOne`，不能对 guard 做 `Not(When(...))`。

### 3.1 Authoring surface 与 canonical AST

XML authoring surface 不直接暴露 canonical `BoolExpr`/`ValueExpr` 节点；它沿用 record 的 `<when>` 子节点风格，复用 Nop 既有表达面，由 compiler 单向 lower 到 canonical AST：

- `<when>` 子节点（CDATA 表达式源文本）→ `When(guard, body)`；`<check><expr>...</expr></check>` 或 `<check><filter>...</filter></check>` → `Check(BoolExpr)`；不使用 `when`/`expr` 属性。
- `<filter>`（`filter-bean`）→ `BoolExpr`；`name` 相对当前元素解析，`<expr>` escape hatch 走 XLang 编译路径。
- `<select>` → `Select(domain, elementVar, value, where)`；`<aggregate aggFunc="..." sourceField="...">` → `Aggregate(kind, Select(domain, elementVar, Nav(elementVar, sourceField), filter))`。
- `QueryBean.aggregates`/`QueryAggregateFieldBean` 的 `aggFunc`/`name`/`sourceField`/`formula`/`filter` 是 authoring 字段形状；`name` 是别名，`formula` 是可选 `expr`，不执行 `QueryBean` 或 SQL。
- `<when>`/`<expr>` 子节点由 Nop `xpl-fn` 域解析；compiler 把可识别形式 lower 到 canonical `BoolExpr`/`ValueExpr`。不能 lower 的 opaque expr 进入 runtime-only `OpaqueExpr`，仍可运行时求值，但 proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`。

canonical AST 仍是封闭的；authoring surface 不产生第二套 evaluator、filter 语义或 proof 语义。新增 authoring 形式必须 lower 到已有 canonical node。

## 四、Expression AST

### 4.1 BoolExpr

```text
BoolExpr :=
    Literal(Boolean)
  | Var(String)
  | FactBool(String name, List<ValueExpr> args)
  | Nav(ValueExpr target, PathSegment segment)
  | Compare(CompareOp, ValueExpr, ValueExpr)
  | And(BoolExpr...) | Or(BoolExpr...) | Not(BoolExpr)
  | IsPresent(ValueExpr target, PresencePolicy)
  | IsNull(ValueExpr target)
  | IsMissing(ValueExpr target)
  | TypeOf(ValueExpr target, TypeRef)
  | Quantifier(ConstraintQuantifier)
  | AggregateCompare(AggregateKind, ValueExpr collection, CompareOp, ValueExpr rhs)
  | OpaqueExpr(String source, TypeRef resultType)
```

`Var` 解析到：`$this`（当前 focus）、`$root`（root subject）、params、`Let` 绑定、`ForEach`/`Quantifier` 元素变量。`$parent` 不在 v1 中；需要父级时用 `$root` 或显式 `Focus`/`PATH`。`FactBool` 是 `FactCall` 的布尔结果形式；`FactCall` 是唯一能到达 `IFactResolver` 的表达式。

### 4.2 ValueExpr

```text
ValueExpr :=
    Literal(Object)
  | Var(String)
  | Derived(String)
  | Nav(ValueExpr target, PathSegment segment)
  | Arith(ArithOp, ValueExpr, ValueExpr)
  | Select(ValueExpr domain, String elementVar, ValueExpr value, BoolExpr? where)
  | Aggregate(AggregateKind, ValueExpr collection)
  | ListLiteral(ValueExpr...)
  | FactCall(String name, List<ValueExpr> args, TypeRef resultType)
  | OpaqueExpr(String source, TypeRef resultType)
```

`PathSegment := Property(String) | Index(ValueExpr) | Key(ValueExpr)`。

`OpaqueExpr` 是 runtime-only 的 canonical node：它保存表达式源文本与 expected type，运行时由 `ExprEvaluator` 经 XLang 惰性编译（`SimpleExprHelper.compileSimpleExpr`，允许未注册 scope 变量）并缓存为 `IEvalAction`，按 `RuleResult` 四值求值；proof lowerer 对它返回 `UNPROVABLE(UNSUPPORTED_EXPR)`。它只用于 compiler 无法 lower 到 typed AST 的 `expr`，不得用来绕过类型检查或作为普通表达式的默认表示。

`AggregateKind := COUNT | SUM | MIN | MAX`。`Select(domain, elementVar, value, where?)` 是集合 comprehension：`domain` 为 `Missing`/`Null` 时结果为 `UNKNOWN`；空集合得到空序列；`where` 为 `UNKNOWN` 时结果为 `UNKNOWN`。`Aggregate` 消费 `Select` 或集合：`COUNT` 统计元素个数；`SUM`/`MIN`/`MAX` 忽略 `Null`/`Missing`；空集合的 `SUM=0`，`MIN`/`MAX=Missing`。`AVG` 不在 v1。authoring 的 `<aggregate>` 复用 `QueryBean.aggregates`/`QueryAggregateFieldBean` 字段形状；`aggFunc` 映射到 `AggregateKind`，`sourceField` 映射到元素上的属性路径，`filter` 映射到 `Select.where`。

### 4.3 Presence

`PresencePolicy := EXISTS | NOT_NULL | NOT_BLANK | NOT_EMPTY`：

- `EXISTS`：不是 `Missing`。
- `NOT_NULL`：不是 `Missing` 且不是 `Null`。
- `NOT_BLANK`：不是 `Missing`/`Null`，且字符串不是 blank；非字符串按 `NOT_NULL`。
- `NOT_EMPTY`：不是 `Missing`/`Null`，且字符串/集合/Map 的 size > 0；标量按 `NOT_NULL`。

`Required(policy)` 是 rule-level sugar：编译为 `Check(IsPresent(target, policy))`，并使用 required 专用 code/message。`NotNull` 是 `IsPresent(NOT_NULL)`；`Required` 与 `NotNull` 不合并。

### 4.4 Facts 与 derived properties

`FactCall`/`FactBool` 是访问 `IFactResolver` 的唯一 AST 入口。`ConstraintModel.factDeclarations` 声明 `name`、`argTypes`、`resultType`、`async`；compiler 检查调用与声明匹配。`FactResult` 状态为 `VALUE | MISSING | ERROR | PENDING | TIMEOUT | CANCELLED`；除 `VALUE` 外都映射为 `UNKNOWN`，不是 `Missing`，也不是 false。同步 `validate` 不阻塞：`PENDING` 返回 `UNKNOWN`；`validateAsync` 等待异步结果。proof lowerer 把 `FactCall` 当作 assumption；没有 assumption 时返回 `UNPROVABLE(MISSING_FACT)`，proof 不执行 I/O。

`ConstraintModel.derivedProperties` 声明 `name`、`sourceType`、`resultType`、`expr`、`dependencies`、`opaque`。derived property 必须是纯、确定性、typed、无环的；compiler 检查依赖环和类型。运行时优先使用声明的定义；`IPropertyResolver` 可解析 alias/未声明的计算属性。proof 只内联声明的纯定义；`opaque=true` 或未声明的计算属性在 proof 中返回 `UNPROVABLE`，witness replay 必须使用同一个 resolver。derived property 是值定义，不是类型定义；XMeta 仍是唯一 type owner。

## 五、Outcome 与组合

### 5.1 组合值与公开轴

内部组合使用一个封闭的四值 `RuleResult`：

```text
RuleResult := SATISFIED | VIOLATED | UNKNOWN | NOT_APPLICABLE
```

`ConstraintResult` 的公开轴是 `RuleResult` 的投影：

| `RuleResult` | `EvalOutcome` | `Applicability` |
|--------------|---------------|-----------------|
| `SATISFIED` | `SATISFIED` | `APPLICABLE` |
| `VIOLATED` | `VIOLATED` | `APPLICABLE` |
| `UNKNOWN` | `UNKNOWN` | `UNKNOWN` |
| `NOT_APPLICABLE` | `SATISFIED` | `NOT_APPLICABLE` |

`Disposition := EVALUATED | WAIVED | NOT_REGISTERED` 是独立的 post-evaluation 轴；`WAIVED` 不参与布尔组合。`NOT_APPLICABLE` 只表示 guard 为 false、collection 缺失或 `Focus` 目标缺失；它不是 truth value，也不是 governance disposition。`UNKNOWN` 不是 false；任何组合都不能把 `UNKNOWN` 静默降为 `SATISFIED` 或 `VIOLATED`。

`ConstraintResult` 携带 `outcome`、`applicability`、diagnostics、summary。`isValid()` 定义为 `outcome == SATISFIED`：`NOT_APPLICABLE` 被接受（没有适用规则），`UNKNOWN` 为 false。`isApplicable()` 单独检查 `applicability == APPLICABLE`。adapter 对 `NOT_APPLICABLE` 不产生 diagnostic，对 `UNKNOWN` 按 `unknownPolicy` 处理；两者与 `isValid()` 一致。

### 5.2 组合表

| 组合 | 规则 |
|------|------|
| `AllOf` | 任一 `VIOLATED` → `VIOLATED`；否则任一 `UNKNOWN` → `UNKNOWN`；否则全部 `NOT_APPLICABLE` → `NOT_APPLICABLE`；否则 `SATISFIED` |
| `AnyOf` | 任一 `SATISFIED` → `SATISFIED`；否则任一 `UNKNOWN` → `UNKNOWN`；否则全部 `NOT_APPLICABLE` → `NOT_APPLICABLE`；否则 `VIOLATED` |
| `ExactlyOne` | 统计 `SATISFIED`：多于一个 → `VIOLATED`；恰好一个且无 `UNKNOWN` → `SATISFIED`；恰好一个且有 `UNKNOWN` → `UNKNOWN`；零个且有 `UNKNOWN` → `UNKNOWN`；零个且全部 `NOT_APPLICABLE` → `NOT_APPLICABLE`；否则 `VIOLATED` |
| `Not` | 仅 pure；`SATISFIED`↔`VIOLATED`；`UNKNOWN`→`UNKNOWN`；`NOT_APPLICABLE`→`NOT_APPLICABLE` |
| `When(G,C)` | `G=false` → `NOT_APPLICABLE`；`G=UNKNOWN` → `UNKNOWN`；`G=true` → `C` |
| `Cases` | 多于一个 guard true → `VIOLATED`；存在 unknown 且无多于一个 true → `UNKNOWN`；恰好一个 true → 该 branch；零个 true → else 或 `VIOLATED` |
| `ForEach` | collection `Missing`/`Null` → `NOT_APPLICABLE`；空集合 → `SATISFIED`；非空 → 元素结果按 `AllOf` 组合 |
| `Focus` | target `Missing`/`Null` → `NOT_APPLICABLE`；非对象 → `UNKNOWN`；否则在 target 上求值 body |
| `CollectionCheck` | collection `Missing`/`Null` → `NOT_APPLICABLE`；非集合 → `UNKNOWN`；否则按检查结果 |

`AnyOf` 的失败诊断必须保留每个 branch 的 cause；`ExactlyOne` 的失败诊断必须区分“零个满足”和“多个满足”；`Not` 的失败诊断必须带被否定 predicate 的 origin，不能只给一个无来源的 code。

### 5.3 Diagnostic

`ConstraintDiagnostic` 是 typed diagnostic：

```text
ConstraintDiagnostic {
  code: String,
  messageKey: String,
  params: Map<String,Object>,
  severity: ERROR | WARN | INFO,
  dataPath: DataPath,
  source: SourceRef?,
  constraintId: String?,
  obligationId: String?,
  causes: List<ConstraintDiagnostic>,
  disposition: Disposition
}
```

`dataPath` 是运行时数据路径（如 `items[2].sku`），与 `source`（文件/行/列/attr）分开。`code` 是稳定错误码；`messageKey` 是 i18n key 或模板 fallback；`params` 不预本地化。`causes` 用于 `AnyOf`/`ExactlyOne`/`Not`/`Cases` 的组合失败。

## 六、集合语义

### 6.1 三层

1. **集合整体**：`CollectionCheck` 的 `Size`、`Unique`、`Sorted`、`Distinct`。
2. **元素级**：`ForEach(collection, elementVar, body)`；错误路径如 `items[2].sku`。
3. **布尔量词**：`ConstraintQuantifier` 的 `ALL`/`ANY`/`NONE`；只返回布尔，不产生诊断。

### 6.2 空集合与缺失

- `ALL([])=true`、`ANY([])=false`、`NONE([])=true`。
- `ForEach([])` → `SATISFIED`；`ForEach(Missing/Null)` → `NOT_APPLICABLE`。
- `CollectionCheck(Missing/Null)` → `NOT_APPLICABLE`；`Size([])=0`。
- 只有显式 `Size`/`minSize` 才要求存在元素；`ForEach`/`ALL`/`NONE` 不隐式要求非空。
- `ConstraintQuantifier` 的 domain 为 `Missing`/`Null` → `UNKNOWN`（不是空集合，不能 vacuous true）。

### 6.3 Unique / Sorted

`Unique` 参数：

```text
Unique {
  key: ValueExpr?,                 // null 表示 identity
  ignoreNull: boolean,
  keyMissing: IGNORE | VIOLATION | UNPROVABLE,
  equivalence: VALUE | CASE_INSENSITIVE | NUMERIC | CUSTOM
}
```

- 先按 `ignoreNull`/`keyMissing` 过滤/判定，再比较 key。
- `keyMissing=VIOLATION` 时，缺失 key 本身产生 violation；`IGNORE` 跳过；`UNPROVABLE` 在 proof 中返回 unprovable。
- `Unique` 的 violation 路径是集合路径（如 `items`），`params` 带重复元素的 index/key；不把集合整体错误伪装成某个元素错误。
- `Distinct` 是 identity unique；`Unique(key=null)` 与 `Distinct` 等价。
- `Sorted` 参数：`comparator`（NATURAL/CASE_INSENSITIVE/CUSTOM）、`direction`（ASC/DESC）、`nullPolicy`（IGNORE/INCLUDE/UNPROVABLE）；violation 路径是集合路径，`params` 带首个失序 index。

### 6.4 聚合

`COUNT`/`SUM`/`MIN`/`MAX` 是 `ValueExpr`；`AggregateCompare` 是 `BoolExpr`。聚合不产生诊断；需要诊断时用 `Check(AggregateCompare(...))` 或 `CollectionCheck`。`Select` 提供元素 binder：`sum(items.amount)` 写成 `Aggregate(SUM, Select(items, "item", Nav(item, "amount")))`；条件计数用 `Select(..., where)`。

## 七、引用、递归与循环

- `Ref(setId, args)` 在当前 focus 应用 `ConstraintSet`；参数按 `ConstraintSet.params` 做类型检查；绑定是 capture-avoiding。
- v1 的 `Ref` 图必须 acyclic；编译期检测环并报 `ConstraintCompileError`。递归 fragment 的 least fixed point 不在 v1。
- 对象图循环（不是 fragment 递归）由 `ConstraintValidationContext.limits.maxDepth` 保护；超限返回 `UNKNOWN`，不无限递归。
- `Let` 是词法绑定；`ForEach`/`Quantifier` 的元素变量遮蔽外层同名变量；`Ref` 的参数表达式在调用者作用域求值，fragment 内部不能捕获调用者的局部变量。

## 八、效果边界与 context

`ConstraintValidationContext`：

```text
ConstraintValidationContext {
  params: Map<String,Object>,
  locale: Locale,
  facts: IFactResolver,
  collectionStrategy: COLLECT_ALL | FAIL_FAST,
  unknownPolicy: INDETERMINATE | FAIL_CLOSED,
  limits: { maxErrors, maxDepth, timeout },
  serviceContext: IServiceContext?,
  evalContext: IEvalContext?
}
```

- `ConstraintEngine` 是纯的：只读输入、只返回 `ConstraintResult`；不写 collector、不应用 waiver、不修改模型。
- `IFactResolver` 只读；缺失事实返回 `UNKNOWN`。`unknownPolicy=FAIL_CLOSED` 只影响 adapter 是否把 `UNKNOWN` 映射为 violation，不改变 engine 的四值语义。
- `FactCall` 是 `IFactResolver` 的唯一入口；`FactResult` 的 `MISSING`/`ERROR`/`PENDING`/`TIMEOUT`/`CANCELLED` 都映射为 `UNKNOWN`。同步入口不阻塞；`validateAsync` 等待异步结果。
- `ConstraintModel.derivedProperties` 是运行时与 proof 共享的 derived property 定义；`opaque` 属性在 proof 中返回 `UNPROVABLE`，witness replay 使用同一 resolver。
- `collectionStrategy=FAIL_FAST` 只影响诊断收集，不改变 `AllOf`/`AnyOf` 的语义；`COLLECT_ALL` 是默认。
- 异步事实通过 `validateAsync` 进入；同步入口不阻塞，`PENDING` 返回 `UNKNOWN`。没有 ThreadLocal；context 显式传递。
- `ConstraintIValidatorAdapter` 在构造时绑定 context；per-call context 只通过 `ConstraintEngine` API 提供。

## 九、v1 边界

v1 支持：

- 单对象、嵌套对象、`Seq`/`Set`/`Map`、union 的基本导航；
- `Check`、`AllOf`、`AnyOf`、`ExactlyOne`、`Not`、`When`、`Cases`、`Let`、`Ref`、`ForEach`；
- `Focus` 单对象嵌套、`FactCall`/`FactBool`、`Select` 元素 binder、derived properties；
- `Size`、`Unique`、`Sorted`、`Distinct`；
- presence/null/type/比较/算术/量词/聚合表达式；
- acyclic `Ref`；
- 运行时同步/异步入口与 Nop adapter；
- proof adapter 的受支持子集与 `UNPROVABLE` 边界。

v1 不承诺：

- 递归 fragment 的通用不动点；
- 任意跨对象 lookup 的自动证明；
- 外部服务/远程事实的证明；
- projection/DTO 的完整证明；
- 任意动态 schema 的完备证明；
- `$parent` 导航、`AVG` 聚合、任意自定义 comparator 的 proof。
