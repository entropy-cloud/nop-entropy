# Proof Lowering and Traceability — 从 plan 到 obligation

**范围**：`ConstraintModel` 到 proof obligation 的 total lowering、verdict/disposition、witness、引擎能力边界与可追溯性。

**状态**：WI1-WI3 已落地（plan→obligation total lowering、witness/trace 已实现并有测试覆盖，v1，nop-constraint 2.0.0-SNAPSHOT）；Transition/DynamicForAll 发射路径为后续工作项。

## 一、证明目标

运行时组合使用四值 `RuleResult`：

```text
RuleResult := SATISFIED | VIOLATED | UNKNOWN | NOT_APPLICABLE
```

proof 的 pointwise denotation 使用同一 `RuleResult`；最终 verdict 是下面全称目标的结果，不是 pointwise 值：

```text
CheckVerdict := PROVED | VIOLATED(witness) | UNPROVABLE(reason)
```

证明目标是：

```text
∀p : Params(M), ∀x : Domain(M)(x) → ⟦M⟧_{p}(x) ∈ {SATISFIED, NOT_APPLICABLE}
```

- `Params(M)` 是 `ConstraintModel` 声明的参数域；`p` 是总参数赋值。参数由目标中的 `∀p` 绑定，不要求 assumptions 提供参数值；`MISSING_PARAM` 只用于未声明或未解析的参数引用。assumptions 可以显式限制参数范围，但不能挑选单个参数值；限制必须记录在 `ProofResult.assumptions` 中。`Witness.assignment` 必须包含参数。
- `Domain(M)` 由 `targetType`/`schema` 声明；没有声明 domain 时，proof 返回 `UNPROVABLE(MISSING_DOMAIN)`。
- `DYNAMIC` fragment、动态 schema、外部事实、projection 外部计算都使 domain 不完整；proof 返回 `UNPROVABLE`。
- 对象节点是 **单 focus 上的直接谓词**，不是隐式 `ForAll`。`ForAll` 只来自显式 `ForEach` 或 `ConstraintQuantifier`。
- `⟦N⟧_E : Value → RuleResult` 是 total denotation；`UNKNOWN` 是证明失败，不是 false；`NOT_APPLICABLE` 是“没有适用规则”，不是 truth value。
- 运行时 `EvalOutcome` 与 proof 的 pointwise `RuleResult` 共享同一语义；proof 的最终 `CheckVerdict` 是 `∀p,x` 目标的结果。proof 不产生运行时诊断；proof 只产生 verdict/witness/origin。

## 二、Selection 与节点 denotation

`sel_N(x)` 返回带状态的 selection，而不是裸序列：

```text
Selection {
  status: MISSING | NULL | EMPTY | NON_EMPTY,
  values: Seq<Value>
}
```

`status` 必须进入 obligation；`ForEach`、`ConstraintQuantifier`、`CollectionCheck` 对 `MISSING`/`NULL` 的策略不同，不能都压成 `[]`。

| 形状 | 语义 |
|------|------|
| `single` | `ExactlyOne`/`AtMostOne` over `Selection`；缺失/空按节点策略 |
| `each` | `ForEach`：`MISSING`/`NULL` → `NOT_APPLICABLE`；`ConstraintQuantifier`：`MISSING`/`NULL` → `UNKNOWN` |
| `some` | `∃y ∈ sel. P(y)`；`MISSING`/`NULL` → `UNKNOWN` |
| `none` | `∀y ∈ sel. ¬P(y)`；`MISSING`/`NULL` → `UNKNOWN` |
| `size` | `|sel| ⋈ n`；`CollectionCheck` 的 `MISSING`/`NULL` → `NOT_APPLICABLE` |
| `unique` | 过滤后不存在两个不同元素具有相等 key；`ignoreNull`/`keyMissing` 显式 |
| `sorted` | `∀i<j. comparator(y_i,y_j) ≤ 0`（ASC）或 `≥ 0`（DESC）；`nullPolicy` 显式 |

节点 denotation（与 `02-model-semantics.md` 的四值表一致）：

```text
⟦Check(B)⟧       = SATISFIED if B=true; VIOLATED if B=false; UNKNOWN if B=unknown
⟦AllOf(Ri)⟧      = combineAllOf(⟦Ri⟧)
⟦AnyOf(Ri)⟧      = combineAnyOf(⟦Ri⟧)
⟦ExactlyOne(Ri)⟧ = combineExactlyOne(⟦Ri⟧)
⟦Not(R)⟧         = combineNot(⟦R⟧)                 // R 必须 pure
⟦When(G,C)⟧      = if G=false then NOT_APPLICABLE; if G=unknown then UNKNOWN; else ⟦C⟧
⟦Cases(Gi,Ci,E)⟧ = if >1 guard true then VIOLATED; if any guard unknown and no >1 true then UNKNOWN;
                    if exactly 1 true then ⟦Ci⟧; if 0 true then ⟦E⟧ or VIOLATED
⟦ForEach(S,v,R)⟧ = if Selection.status in {MISSING,NULL} then NOT_APPLICABLE;
                    if EMPTY then SATISFIED; else combineAllOf(⟦R⟧[v:=y] for y in values)
⟦Focus(P,R)⟧     = if P is MISSING/NULL then NOT_APPLICABLE; if P is not an object then UNKNOWN;
                    else ⟦R⟧ at focus P
⟦CollectionCheck⟧ = if Selection.status in {MISSING,NULL} then NOT_APPLICABLE;
                    if not a collection then UNKNOWN; else size/unique/sorted/distinct 的显式谓词
⟦Ref(S,args)⟧    = ⟦S⟧[params:=args]
⟦Let(x,v,R)⟧     = ⟦R⟧[x:=⟦v⟧]
⟦FactCall⟧       = VALUE -> value; MISSING/ERROR/PENDING/TIMEOUT/CANCELLED -> UNKNOWN
⟦Select⟧         = domain MISSING/NULL -> UNKNOWN; empty -> empty; where UNKNOWN -> UNKNOWN
```

- `When` 不是 material implication；不能把 `When(G,C)` 写成 `G→C`。`AnyOf` 的 guarded branch 不是 `∨(G_i∧C_i)`；它按 `When` 的 `NOT_APPLICABLE` 语义参与四值组合。
- `Cases` 必须包含 `else` 分支；没有 else 时零个 guard true 是 `VIOLATED`；有 else 时走 else。`Cases` 不是 `(∃!i.G_i) ∧ ⋀(G_i→C_i)` 的简单公式。
- `ExactlyOne` 只统计 `SATISFIED`；一个 `SATISFIED` 加一个 `UNKNOWN` 是 `UNKNOWN`，不是 `SATISFIED`。`AnyOf` 是至少一个，不是 exactly-one。
- `Not` 只作用于 pure predicate；`NOT_APPLICABLE` 在 `Not` 下仍是 `NOT_APPLICABLE`。不使用 `¬(G→C)` 作为 `When` 的改写；`¬∀ ≡ ∃¬` 只对 pure 量词成立，且必须保留四值语义。量词位置按语法保留，不能把 `∀`/`∃` 分配到 `∧`/`∨` 上做等价变换，除非经过显式、可验证的 rewrite。
- `ForEach` 的 `∀` 是 rule-level diagnostic lifting；`ConstraintQuantifier` 的 `∀/∃` 是布尔表达式。两者在 proof 中使用不同的 constructor：`RuleForAll`（`onMissing=NOT_APPLICABLE`）与 `QuantifierForAll`/`QuantifierExists`（`onMissing=UNKNOWN`），不能共享一个裸 `ForAll`。
- `Unique` 的语义是“过滤后不存在两个不同元素具有相等 key”；identity unique（`key=null`）下相等 key 就是相等值，重复值必须 `VIOLATED`。`keyMissing=VIOLATION` 时缺失 key 本身是 violation；`IGNORE` 跳过；`UNPROVABLE` 返回 unprovable。`Sorted` 的 comparator/direction/nullPolicy 必须显式。

## 三、Obligation registry 与 total lowering

`ConstraintObligationRegistry` 的 key set 是 **封闭 AST 的全部 node kind**，不是只有 leaf obligation。每个 key 映射到一个 `LoweringRule`；`LoweringRule` 可以是组合规则，也可以发射一个或多个 `ConstraintObligation`。缺失 key 是编译/加载错误。

proof lowerer 只消费 canonical AST，不直接读取 XML、`filter-bean` 或 `QueryBean.aggregates`。authoring surface 的 `<when>` 子节点、`<check><expr>`/`<check><filter>` 子节点、`<filter>`、`<aggregate>` 在 compiler 中 lower 到 `When`/`Check`/`BoolExpr`/`Select`/`Aggregate`；不能 lower 的 opaque expr 进入 runtime-only 的 `OpaqueExpr` canonical node，proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`。`filter-bean` 与 `QueryBean.aggregates` 不是第二套 proof 语义。

key set：

```text
Rule:            Check, AllOf, AnyOf, ExactlyOne, Not, When, Cases, Let, Ref, Focus, ForEach, CollectionCheck
BoolExpr:        Literal, Var, FactBool, Nav, Compare, And, Or, Not, IsPresent, IsNull, IsMissing,
                 TypeOf, Quantifier, AggregateCompare, OpaqueExpr
ValueExpr:       Literal, Var, Derived, Nav, Arith, Select, Aggregate, ListLiteral, FactCall, OpaqueExpr
CollectionCheck: Size, Unique, Sorted, Distinct
```

`ConstraintObligationLowerer.lower(node)` 是 total function：

```text
LoweringResult :=
    Obligations(List<ConstraintObligation>)
  | Unprovable(reason, node)
```

父组合规则：

- 使用与运行时相同的四值代数；`UNPROVABLE` 是 unknown，不得静默当作 true/false，也不得丢弃子节点。
- sound short-circuit 允许：`AllOf` 的任一 `VIOLATED` 子节点给出 `VIOLATED`；`AnyOf` 的任一 `PROVED` 子节点给出 `PROVED`；`ExactlyOne` 的至少两个 `PROVED` 子节点给出 `VIOLATED`。
- `AnyOf`/`ExactlyOne` 的 composite `VIOLATED` 需要同一 ground value 上的 common witness；只有不同 branch 的独立 witness 时返回 `UNPROVABLE(COMMON_WITNESS_UNAVAILABLE)`。
- `AllOf`/`AnyOf`/`ExactlyOne`/`Not`/`When`/`Cases`/`ForEach`/`Focus`/`Ref`/`Let` 都有明确的组合规则；没有“默认跳过”。
- 组合规则由 lowerer 拥有；proof engine 不决定组合语义。
- obligation 的 `obligationId`/`origin` 由 compiler 分配，经 `ProofTracer` 以 `Traced` 装饰器回填到 obligation 树；`Traced` 的相等性只委托被包装 obligation，trace 元数据是非语义簿记，不改变 obligation 树比较与 lowering。声明式纯 derived property 在 lowerer 内联（`Derived(name)` 展开为声明定义）；`opaque` 或未声明的计算属性返回 `UNPROVABLE`。

`ConstraintObligation` 是 proof 目标 AST，包含复合与原子 constructor：

| 复合 obligation | 语义 |
|-----------------|------|
| `And(Obligation...)` | 四值 `AllOf` |
| `Or(Obligation...)` | 四值 `AnyOf` |
| `Not(Obligation)` | 仅 pure；四值 `Not` |
| `ExactlyOne(Obligation...)` | 四值 `ExactlyOne` |
| `When(Obligation guard, Obligation body)` | guard false → `NOT_APPLICABLE`；guard unknown → `UNPROVABLE` |
| `Cases(GuardedObligation..., Obligation? else)` | 四值 `Cases`，含 else |
| `RuleForAll(Selection, var, Obligation)` | `ForEach` 的 rule-level 全称；missing/null → `NOT_APPLICABLE` |
| `QuantifierForAll(Selection, var, Obligation)` | `ConstraintQuantifier` 的全称；missing/null → `UNPROVABLE` |
| `QuantifierExists(Selection, var, Obligation)` | `ConstraintQuantifier` 的存在；missing/null → `UNPROVABLE` |
| `Let(name, ValueExpr, Obligation)` | 绑定 |
| `Ref(setId, args)` | substitution |
| `Focus(path, Obligation)` | 单对象 selection，不是量词 |
| `CollectionCheck(CollectionCheckSpec)` | size/unique/sorted/distinct |
| `Select(domain, var, value, where)` | 元素 binder |
| `Aggregate(kind, collection)` | 聚合 |
| `Fact(FactCall)` | 外部事实 assumption；无 assumption → `UNPROVABLE(MISSING_FACT)` |

| 原子 obligation | 语义 |
|-----------------|------|
| `Present(path, policy)` | `path` 满足 `EXISTS`/`NOT_NULL`/`NOT_BLANK`/`NOT_EMPTY` |
| `Absent(path)` | `path` 为 `Missing` |
| `AnyPresent(paths)` | 至少一个 path 满足 `Present` |
| `NotNull(path)` | `path` 不是 `Missing`/`Null` |
| `TypeOf(path, type)` | 值的 schema kind/type 匹配 |
| `In(path, values)` | 值属于枚举/集合 |
| `Range(path, min, max)` | 数值/日期范围 |
| `Regex(path, pattern)` | 字符串匹配；pattern 语义固定 |
| `Eq(lhs, rhs)` | 值相等；类型/精度按 schema |
| `Size(collection, op, n)` | 集合 size 比较；missing/null 策略显式 |
| `Unique(collection, key, ignoreNull, keyMissing, equivalence)` | 唯一性；策略显式 |
| `Sorted(collection, comparator, direction, nullPolicy)` | 排序；策略显式 |
| `Distinct(collection)` | identity unique |
| `ArithEq(lhs, rhs, precision, rounding, tolerance)` | 算术等式；精度/舍入/容差显式 |
| `Invariant(expr)` | 纯谓词不变式 |
| `Transition(prev, next, expr)` | 状态迁移约束 |
| `DynamicForAll(schemaRef, dataRef, keyFields, requiredFlag, policies, onMissing, onMalformed)` | 动态 schema 的全称；缺失/畸形策略显式 |
| `Sum/Count/Min/Max` | 聚合；空集合/Null 语义显式 |
| `Derived(name)` | 声明的 derived property；opaque 时 `UNPROVABLE` |

v1 必须覆盖的 constructor：`Present`、`NotNull`、`TypeOf`、`Size`、`Unique`、`Sorted`、`RuleForAll`、`QuantifierForAll`、`QuantifierExists`、`ArithEq`、`Invariant`、`Transition`、`DynamicForAll`、`Select`、`Aggregate`、`Fact`、`Focus`、`Derived`。`GuardSat` 不在 v1 的 required coverage 中；guarded constructs 使用 `When`/`Cases` 的四值语义，vacuous 结果记录为 `NOT_APPLICABLE`。如果未来 proof engine 需要 guard satisfiability 覆盖，另立 obligation，不改变 v1 语义。

`OpaqueExpr` 不在 v1 required coverage 中；lowerer 对它直接返回 `Unprovable(UNSUPPORTED_EXPR)`，不尝试猜测其语义。

## 四、Verdict、disposition 与 proof value

```text
CheckVerdict := PROVED | VIOLATED(witness) | UNPROVABLE(reason)
RuleResult   := SATISFIED | VIOLATED | UNKNOWN | NOT_APPLICABLE
Disposition  := EVALUATED | WAIVED | NOT_REGISTERED
```

- `CheckVerdict` 是 `∀p,x` 目标的最终 verdict：`PROVED` 当且仅当每个点都产生 `SATISFIED` 或 `NOT_APPLICABLE`；`VIOLATED` 当且仅当存在可重放的 `VIOLATED` 点；否则 `UNPROVABLE`。
- `RuleResult` 是 pointwise 值；`NOT_APPLICABLE` 只作为 pointwise 结果和 branch evidence，不是最终 verdict。`BranchStatus.result` 使用 `RuleResult`。
- 最终 verdict 映射到 `EvalOutcome`：`PROVED` → `SATISFIED`；`VIOLATED` → `VIOLATED`；`UNPROVABLE` → `UNKNOWN`。pointwise `NOT_APPLICABLE` 被 `PROVED` 目标接受，不产生单独的最终 `NOT_APPLICABLE`。
- `Disposition` 是 post-evaluation 治理状态，独立于 verdict；`WAIVED` 不参与 `AnyOf`/`ExactlyOne`/`Not`。
- `NOT_APPLICABLE` 是 pointwise `RuleResult`/`Applicability`，不是 `Disposition`；guard false 不产生 `WAIVED`。
- `PROVED` 必须带 `completeness=true`，并证明每个点都产生 `SATISFIED` 或 `NOT_APPLICABLE`；有界搜索只能产生 `VIOLATED` 或 `UNPROVABLE`，不能产生 `PROVED`。
- `VIOLATED` 必须带 witness；witness 必须由参考 evaluator 重放验证。重放失败 → `UNPROVABLE(WITNESS_REPLAY_FAILED)`。
- `ProofResult` 记录 engine、engineVersion、assumptions、bounds、obligationId、origin、verdict、witness。

`UNPROVABLE` 原因至少包括：

```text
MISSING_PARAM
MISSING_DOMAIN
DYNAMIC_SCHEMA
UNSUPPORTED_CONSTRUCT
UNSUPPORTED_EXPR
MISSING_FACT
BOUND_EXCEEDED
TIMEOUT
ENGINE_ERROR
WITNESS_REPLAY_FAILED
COMMON_WITNESS_UNAVAILABLE
```

## 五、引擎能力边界

- `ConstraintProofAdapter.canSolve(obligation, assumptions)` 按 obligation AST 与 assumptions 判断，不按“kind”或“fragment 名字”判断。
- 顶层 conjunction 可以拆分给多个 engine；`AnyOf`/`ExactlyOne`/`Not` 等复合 obligation 必须整体求解，不能把未知 branch 丢掉。
- 引擎不支持某 constructor → `UNPROVABLE(UNSUPPORTED_CONSTRUCT)`；不得静默近似。
- compiler 无法把 `expr` lower 到 canonical AST 时，proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`；运行时仍可按 XLang 求值，但 proof 不把 opaque expr 当作 true/false。
- 引擎返回 `PROVED` 时必须声明 completeness；有界搜索/采样只能返回 `VIOLATED`/`UNPROVABLE`。
- `AnyOf`/`ExactlyOne` 的 composite violation 需要 common witness；common witness 必须在同一完整 assignment（含 params、量词/`ForEach` 变量）上重放，不能只比较 `groundValue`。没有 common witness 时返回 `UNPROVABLE(COMMON_WITNESS_UNAVAILABLE)`，不能把独立 branch witness 拼成一个 composite witness。
- 引擎能力登记只回答“这个 engine 能解哪些 obligation”；它不改变 `ConstraintObligationRegistry` 的语义，也不改变 lowerer 的总性。
- nop-constraint 自带 `ReferenceProofAdapter` 参考实现：proof 目标 `∀p,x` 由有限枚举的 ground domain（assumptions 提供）与参数域完备枚举求解，缺 ground domain → `UNPROVABLE(MISSING_DOMAIN)`，被引用参数无枚举域 → `UNPROVABLE(MISSING_PARAM)`，超出枚举上界 → `UNPROVABLE(BOUND_EXCEEDED)`；只有完备枚举产生 `PROVED`（completeness=true）。原子 obligation 经 `IPropertyResolver` 对具体 ground value 逐点求值；`Invariant` obligation 用 adapter 自带的封闭解释器求值 canonical `BoolExpr`（quantifier、aggregate-compare、fact-bool、opaque 布尔节点按原因返回 `UNPROVABLE`，不静默当 true/false）；组合 obligation 经 `ObligationCombinator` 在同一完整 assignment（params + 元素变量）上产 common witness；顶层 `And` 可按 part router 拆给不同 engine。

## 六、Witness 与 traceability

`Witness`：

```text
Witness {
  groundValue: Value,
  assignment: Map<String, Value>,     // 包含 params、量词/ForEach 变量
  obligationId: String,
  dataPath: DataPath,
  source: SourceRef?,
  branchStatuses: List<BranchStatus>,
  causes: List<Witness>
}

BranchStatus {
  obligationId: String,
  origin: Origin,
  result: RuleResult,
  witness: Witness?
}
```

- `groundValue` 是 domain 中的具体值；`assignment` 覆盖参数、量词/`ForEach` 变量。common witness 的相等性比较完整 `assignment`，包括参数。
- composite violation 的 `Witness` 必须带 `branchStatuses` 与 `causes`：`AnyOf` 列出所有失败 branch；`ExactlyOne` 区分零个/多个满足；`Not` 带被否定 predicate 的 witness。每个 failing leaf 都有 `obligationId` 与 origin；重放必须重放所有 causes。
- `obligationId` 由 compiler 稳定分配；同一模型/同一 rule 在多次运行中保持稳定。
- `origin` chain：

```text
Origin {
  role: RULE | GUARD | QUANTIFIER | REF_DEFINITION | REF_USE | COLLECTION_CHECK | GENERATED | PARAM | FACT | DERIVED | PROJECTION,
  source: SourceRef?,
  nodeId: String
}
```

- 每个 leaf obligation 都有 origin chain；`Ref` 同时记录 definition 与 use；生成的 guard/quantifier 记录 `GENERATED`；fact/derived/projection 记录对应 role。
- `ConstraintDiagnostic` 带 `obligationId`、`source`、`dataPath`、`causes`；`ProofResult` 带 `obligationId`、`origin`、`verdict`、`witness`、`branchStatuses`。
- `sourcePath`/`line`/`attr` 是模型来源；`dataPath` 是运行时数据路径；`obligationId` 是语义身份。三者不能互相替代。

## 七、扁平 catalog 与兼容

- nop-entropy 当前没有 `constraint-dsl.xdef`；不要假设存在。
- 如果未来需要扁平兼容视图，命名 `ConstraintCatalog`；它只能单向 lower 到 `ConstraintModel`，并测试等价性。
- 扁平 catalog 不是独立 proof 语义源；profile 语义（如 qa/nop guard、emptyPolicy、exprLang）在 lowerer 中进入同一 tree/IR。
- `ConstraintModel` + `ConstraintObligationRegistry` 是唯一语义源；proof adapter 不直接读 XML，不维护第二张 kind→guard 表。

## 八、v1 proof 边界

v1 支持：

- presence、比较、算术、`Size`、`Unique`、`Sorted`、acyclic `Ref`、顶层 conjunction；
- `Focus`、`Fact` assumption、`Select`/`Aggregate`、声明的纯 derived property；
- `AnyOf`/`ExactlyOne`/`Not`/`When`/`Cases` 在引擎支持时整体求解；否则 `UNPROVABLE`；
- `ForEach` 的 `RuleForAll` 与 `ConstraintQuantifier` 的 `QuantifierForAll`/`QuantifierExists`；
- witness 重放、common witness、branch evidence 与 origin chain。

v1 不承诺：

- 递归 fragment 的 least fixed point；
- 任意跨对象 lookup 的自动证明；
- 外部服务/远程事实的证明；
- projection/DTO 的完整证明；
- 动态 schema 的完备证明；
- 自定义 comparator/自定义 equality 的 proof；
- 有界搜索的 `PROVED`；
- `GuardSat` 作为独立 obligation（deferred）。
