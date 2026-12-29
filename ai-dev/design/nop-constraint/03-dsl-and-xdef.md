# DSL and XDef — XML 作者面

**范围**：`constraint-*` xdef 文件、`ConstraintDslModel` authoring DTO、XML 结构验证与语义验证的边界、源码定位。

**状态**：WI1-WI3 已落地（constraint-* xdef 与 authoring DTO 已实现并有测试覆盖，v1，nop-constraint 2.0.0-SNAPSHOT）。

## 一、命名与边界

- 新模型统一使用 `Constraint*` 前缀，不使用 `ValidationModel`/`ValidationContext`/`ConstraintValidator`。
- `ConstraintModel` 是编译后的 canonical plan；xdef 绑定的是 `ConstraintDslModel`，不是 `ConstraintModel`。
- `ConstraintModelCompiler` 把 `ConstraintDslModel` 或 `ConstraintModelDraft` 编译成不可变 `ConstraintModel`；xdef 只负责局部语法，语义验证在 compiler。`ConstraintModelBuilder` 只产出 `ConstraintModelDraft`。
- 现有 `validator.xdef` / `ValidatorModel` 保持原样；新模型不修改它们。
- nop-entropy 当前没有 `constraint-dsl.xdef`。如果未来需要扁平兼容视图，它叫 `ConstraintCatalog`，只能单向 lower 到 `ConstraintModel`，不保留独立 proof 语义。

## 二、xdef 文件

xdef 放在：

```text
nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/constraint/
```

| 文件 | 根元素 | `xdef:name` | 作用 |
|------|--------|-------------|------|
| `constraint-model.xdef` | `<constraintModel>` | `ConstraintDslModel` | 模型入口：`targetType`、`schema`、`phase`、params、facts、derivedProperties、fragments、root rule |
| `constraint-set.xdef` | `<constraintSet>` | `ConstraintSetDsl` | 命名、可复用 fragment；`id`、`subjectType`、params、rules |
| `constraint-rule.xdef` | `<constraint>` | `ConstraintRuleDsl` | 单条规则：单一 `<when>` 子节点（CDATA 表达式源文本，不使用 `when` 属性）、`check`、`allOf`、`anyOf`、`exactlyOne`、`not`、`cases`、`let`、`ref`、`focus`、`forEach`、`collectionCheck` |
| `constraint-expr.xdef` | `<expr>` | `ConstraintExprDsl` | 表达式 authoring：只用 `<expr>` 子节点（CDATA 表达式源文本，可选 `resultType`），不使用 `expr` 属性；不再定义封闭表达式节点集 |
| `constraint-select.xdef` | `<select>` | `ConstraintSelectDsl` | 集合选择：`var`、`domain`、`<filter>`（`filter-bean`）、`<expr>`（表达式源文本 value） |
| `constraint-aggregate.xdef` | `<aggregate>` | `ConstraintAggregateDsl` | 聚合：复用 `QueryBean.aggregates`/`QueryAggregateFieldBean` 的字段形状（`aggFunc`、`name`、`sourceField`、`formula`、`<filter>`） |
| `constraint-definitions.xdef` | `<definitions>` | `ConstraintDefinitionsDsl` | 命名 fragment 集合，类似 `record-mappings.xdef` 的 `<definitions>` |
| `constraint-param.xdef` | `<param>` | `ConstraintParamDsl` | 参数声明：name/type/required/default |
| `constraint-fact.xdef` | `<fact>` | `ConstraintFactDsl` | fact 声明：name/argTypes/resultType/async |
| `constraint-derived.xdef` | `<derivedProperty>` | `ConstraintDerivedPropertyDsl` | derived property 声明：name/sourceType/resultType/value（`expr`/`select`/`aggregate`）/dependencies/opaque |
| `projection-model.xdef` | `<projectionModel>` | `ProjectionDslModel` | 可选 DTO projection；独立于 constraint model |

`xdef:bean-package` 使用 `io.nop.constraint.model.dsl`；canonical plan 类型在 `io.nop.constraint.model`。`ConstraintDslModel` 继承 `AbstractComponentModel`，提供 `toNode()` 往返；由 `DslModelParser` / `ResourceComponentManager` 加载，由 `constraint.register-model.xml` 注册。XDSL registry 缓存 `ConstraintDslModel`；`ConstraintModelManager` 缓存编译后的 `ConstraintModel`。

过滤不新增 xdef：`forEach`/`select`/`aggregate`/`collectionCheck` 的 `<filter>` 直接 `xdef:ref="filter.xdef"`，复用 `filter-bean`。表达式 authoring 形状为子节点 CDATA 源文本（xdef 以 plain string 捕获，保证 compiler 可拿到完整源文本做保守 lower；xpl-fn 域声明会在 parse 期把文本编译掉，因此表达式子节点不声明 xpl-fn 域；运行期对 opaque expr 的 XLang 求值由 `ExprEvaluator` 完成）；不提供属性简写，不定义第二套表达式语法。

## 三、XML 概念样例

以下样例表达 authoring surface 的形状，不是最终 xdef 的逐字语法：

```xml
<constraintModel targetType="app.Order" schema="/app/order.xmeta" phase="submit">
  <params>
    <param name="maxItems" type="int" required="true"/>
  </params>
  <facts>
    <fact name="customerTier" argTypes="string" resultType="string" async="true"/>
  </facts>
  <derivedProperties>
    <derivedProperty name="itemTotal" sourceType="app.Order" resultType="decimal"
                     dependencies="items.amount">
      <aggregate aggFunc="sum" name="total" sourceField="amount">
        <filter>
          <eq name="status" value="ACTIVE"/>
        </filter>
      </aggregate>
    </derivedProperty>
  </derivedProperties>

  <fragments>
    <constraintSet id="OrderItem" subjectType="app.OrderItem">
      <constraint id="skuRequired"
                  code="app.order.item.sku.required"
                  message="app.order.item.sku.required">
        <when><![CDATA[sku != null]]></when>
        <check>
          <expr><![CDATA[sku.trim() != '']]></expr>
        </check>
      </constraint>
    </constraintSet>
  </fragments>

  <constraint id="orderValid"
              code="app.order.invalid"
              message="app.order.invalid">
    <allOf>
      <check>
        <expr><![CDATA[items != null && !items.isEmpty()]]></expr>
      </check>
      <collectionCheck kind="size" collection="items" op="ge" value="1"/>
      <collectionCheck kind="unique" collection="items" key="sku">
        <filter>
          <eq name="status" value="ACTIVE"/>
        </filter>
      </collectionCheck>
      <forEach collection="items" var="item">
        <filter>
          <eq name="status" value="ACTIVE"/>
        </filter>
        <ref set="OrderItem"/>
      </forEach>
      <focus target="shippingAddress">
        <when><![CDATA[shippingAddress != null]]></when>
        <ref set="ShippingAddress"/>
      </focus>
      <check>
        <when><![CDATA[maxItems > 0]]></when>
        <expr><![CDATA[items.size() <= maxItems]]></expr>
      </check>
    </allOf>
  </constraint>
</constraintModel>
```

要点：

- `targetType` 引用 XMeta 类型；`schema` 是引用/id，不是内联类型定义。
- `subjectType` 声明 fragment 的 subject 类型；`Ref`/`ForEach` 在编译期做类型检查。
- `collectionCheck kind="size"` 是集合整体检查；`forEach` 是元素级诊断 lifting；两者不是同一种节点。
- `focus` 是单对象 focus 操作，不是量词；`select` 是聚合的元素 binder；`fact`/`factBool` 是访问 `IFactResolver` 的唯一表达式入口。
- `<when>` 子节点（CDATA 表达式源文本）是 rule-level guard 的唯一 authoring 形式；不使用 `when` 属性。它编译为 canonical `When(guard, body)`；`when` 为 false 时 `NOT_APPLICABLE`，为 unknown 时 `UNKNOWN`。
- `<check>` 的谓词只接受 `<expr>` 子节点（表达式源文本）或 `<filter>` 子节点；不使用 `expr` 属性。两者都编译为 `Check(BoolExpr)`。
- `<filter>` 是 `filter-bean`，`name` 相对当前元素解析；`forEach`/`select`/`aggregate`/`collectionCheck` 共用它，不新增过滤 DSL。
- `<aggregate>` 复用 `QueryBean.aggregates`/`QueryAggregateFieldBean` 的字段形状；`aggFunc` 为 `count`/`sum`/`min`/`max`，`sourceField` 相对当前元素，`name` 是别名，`formula` 是可选 `expr`。它不执行 `QueryBean`，不生成 SQL。
- 表达式只通过 `<when>`/`<expr>` 子节点承载（CDATA 源文本）；compiler 把可识别形式 lower 到 canonical `BoolExpr`/`ValueExpr`，不能 lower 的 opaque expr 仍可由 `ExprEvaluator` 经 XLang 运行时求值，但 proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`。
- `not` 只作用于 pure predicate；`when` 不是 pure predicate。
- `code` 是稳定错误码；`message` 是 i18n key 或模板 fallback；不预本地化。
- `severity` 可选，默认 `ERROR`；`error` 不是新 xdef 的属性。

## 四、结构验证与语义验证

### 4.1 xdef 能做的

- 根元素、子元素、属性、枚举、必填属性、重复子节点结构；
- `xdef:body-type="list"`、`xdef:key-attr`、`xdef:unique-attr`、`xdef:mandatory`；
- `xdef:ref` 复用结构；递归树用 `xdef:define` + `xdef:ref` 表达（参考 `query/filter.xdef` 的 `FilterCondition`）；
- `xdef:check-require` / `xdef:check-mutex` 的属性级约束；
- `xdef:check-unique` 的文档级唯一性（如 fragment id）。

### 4.2 xdef 不能做的

- `xdef:check-ref` 当前只解析、不执行；`XDefConstraintValidator` 遇到它会抛 `ERR_XDEF_CHECK_NOT_IMPLEMENTED`。不能用它校验 `<ref set="...">` 指向的 `constraintSet` 是否存在。
- `xdef:check-require` / `xdef:check-mutex` 只检查属性，且“存在”是非空字符串；不能要求子元素、子元素个数或“恰好一个子元素”。
- 重复同名子节点需要 wrapper（`xdef:body-type="list"`）或 `xdef:unique-attr`/`key-attr`；不能直接写多个同名 `<constraint>` 而不加容器。
- `xdef:mandatory` 只保证至少一次出现，没有 `minItems`/`maxItems`。
- `xdef:unique-attr` 是 sibling-scoped；文档级唯一性用 `xdef:check-unique scope="document"` 或语义验证。
- `xdef:ref` 复制结构，不是 Java 继承；需要公共节点类型时用 `xdef:bean-class`/`bean-tag-prop` 或手工 base/interface。
- xdef 校验失败是 fail-fast 的单个 `NopException`，不聚合多个诊断。

### 4.3 语义验证

`ConstraintModelCompiler` 负责：

- `ref` 指向的 `ConstraintSet` 存在、参数个数/类型匹配、无环；
- 组合节点 cardinality：`check` 恰好一个 `<expr>`/`<filter>` 子节点，`allOf`/`anyOf`/`exactlyOne` 至少一个子规则，`<when>` 子节点至多一个，`cases` 至少一个 guarded branch；
- 同一 rule 上 `<when>` 子节点至多一个；`check` 的 `<expr>` 与 `<filter>` 子节点不能同时出现，也不能出现多个；`when`/`expr` 属性不属于 authoring surface，出现即拒绝；
- selector/导航的静态类型、`subjectType` 可赋值性、`ForEach` 元素类型、`Focus` 目标类型、`Select` binder 类型；
- `<when>` 子节点表达式必须是 boolean；`check` 的 `<expr>`/`<filter>` 子节点必须 lower 为 `BoolExpr`；`let`/`select`/`derivedProperty` 的值表达式必须与声明类型匹配；
- `filter-bean` 的 `name` 路径相对当前元素解析；`<expr>` escape hatch 走 XLang 编译路径；`filter` 只能出现在有集合语义的节点上；
- `<aggregate>` 的 `aggFunc` 只接受 `count`/`sum`/`min`/`max`；`sourceField` 相对当前元素；`name` 是别名；`formula` 是可选 `expr`；不接受 `QueryBean` 的 `sourceName`/`joins`/`limit` 等执行字段；
- `expr` 的 lower 覆盖：`<when>`/`<expr>` 子节点源文本的可识别形式进入 canonical `BoolExpr`/`ValueExpr`；不能 lower 的 opaque expr 进入 runtime-only `OpaqueExpr`，proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`；
- `Not` 只接受 pure predicate；
- `FactCall` 与 `ConstraintModel.factDeclarations` 匹配；derived property 依赖无环、类型匹配、`opaque` 标记合法；
- 每个封闭 plan node kind 在 `ConstraintObligationRegistry` 中有 `LoweringRule`；
- `ConstraintModelBuilder` 的 `ConstraintModelDraft` 与 XML 路径经过同一个 compiler/verification pass；两条路径对同一 invalid model 给出同样的拒绝；
- `targetType`/`schema` 可解析；`DYNAMIC` 标记；
- 结构化 `ConstraintCompileError`，带 `SourceRef` 与错误码。

## 五、源码定位

`SourceRef`：

```text
SourceRef {
  sourcePath: String,
  line: int,          // 1-based
  col: int,
  attr: String?,
  nodeId: String?
}
```

- 内部保留完整 `SourceLocation`；对外暴露 `sourcePath` + `line`，`attr` 可选。
- `XNode.getLocation()` / `attrLoc(name)` 返回 `SourceLocation`；`SourceLocation` 的 `path` 必填、`line` 1-based。
- v1 以 **node-level location** 为准。`DslBeanModelParser` 只给解析出的 bean 设置 node location；生成 bean 不保留 attribute location。attribute-level 精度只在 loader 捕获 XNode 时尽力提供，不承诺。
- xdef 默认值没有 attribute location；回退到 node location。
- 编程构造的 `ConstraintModelDraft` 没有 source；编译后的 `ConstraintModel` 使用 `SourceRef.NONE`。文件加载的模型必须有 node source；缺失是 loader defect。
- `dataPath`（运行时数据路径）与 `source`（文件/行/列/attr）分开；`ErrorBean.sourceLocation` 用 `SourceLocation`，`dataPath` 放 `params`。

## 六、表达式、过滤与聚合的 authoring surface

v1 不定义新的封闭 XML 表达式树。authoring surface 沿用 record 的 xdef 风格，并复用 Nop 既有表达面：

- **表达式子节点**：`<when>`、`<expr>` 等承载子节点 CDATA 表达式源文本（xdef 以 plain string 捕获）；不使用属性简写。表达式可访问 `$this`、`$root`、params、`Let`/`ForEach`/`Quantifier` 变量和已注册纯函数。
- **`filter-bean`**：直接 `xdef:ref="filter.xdef"`，用于 `forEach`/`select`/`aggregate`/`collectionCheck` 的 `<filter>` 子节点，也可作为 `check` 的谓词。`name` 相对当前元素解析；`<expr>` escape hatch 走 XLang 编译路径。
- **`query-bean` aggregate shape**：`<aggregate>` 复用 `QueryBean.aggregates`/`QueryAggregateFieldBean` 的字段形状：`aggFunc`、`name`、`sourceField`、`formula`、`filter`。v1 支持 `count`/`sum`/`min`/`max`；不执行 `QueryBean`，不生成 SQL，不引入 ORM 依赖。
- **`<when>` 子节点**是 rule-level guard，编译为 canonical `When(guard, body)`；**`<check>` 的 `<expr>`/`<filter>` 子节点**编译为 `Check(BoolExpr)`；`filter-bean` 编译为同一 `BoolExpr`；`aggregate` 编译为 `Aggregate`/`Select`。
- canonical `BoolExpr`/`ValueExpr` 仍是唯一语义源；authoring surface 不产生第二套 evaluator 或 proof 语义。compiler 对可识别 expr 做类型化 lower；不能 lower 的 opaque expr 进入 runtime-only 的 `OpaqueExpr` canonical node，仍可由运行时 XLang 求值，但 proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`。
- 新增 authoring 形式必须 lower 到已有 canonical node；不得新增与 canonical AST 平行的表达式节点。

表达式子节点源文本必须 lower 到 canonical `When`/`Check`/`BoolExpr`/`ValueExpr`，不能产生两套语义；同一位置不接受属性形式。compiler 的 expr lower 是保守的正向集合（`ConstraintExprLowerer`）：布尔/字符串/数字字面量、六个比较运算符（一侧为 `null` 时 lower 为 `IsNull`/`Not(IsNull)`）、`&&`/`||`/`!`、括号布尔组、标识符点导航链（`$this`/`$root`、params、let/forEach 变量、derived property、当前 focus 属性）lower 到 canonical 节点；其余形式（方法调用、算术、索引、三元、集合字面量、不可解析文本）一律进入 runtime-only `OpaqueExpr`，proof 返回 `UNPROVABLE(UNSUPPORTED_EXPR)`。lowerer 纯语法、不求值、不编译 XLang。`filter-bean` 的结构化操作由 `FilterBeanEvaluator`/`FilterBeanExpressionCompiler` 执行；`<expr>` escape hatch 必须走 XLang 编译路径，不能直接交给 `FilterBeanEvaluator`。`QueryBean` 的 `aggregates` 是 Java bean 字段，`query.xdef` 当前没有 `aggregates` 节点；因此复用字段形状，不声称 `xdef:ref="query.xdef"`。

## 七、兼容与迁移

- 现有 `validator.xdef` / `ValidatorModel` 不变；新模型独立。
- 不新增第二套表达式/过滤/聚合引擎；`expr`、`filter-bean`、`QueryBean.aggregates` 字段形状只做 authoring，compiler 单向 lower 到 canonical AST。
- 没有现成的 `constraint-dsl.xdef` 可迁移；不要假设存在。
- 如果未来需要扁平 catalog，命名 `ConstraintCatalog`；它只能单向 lower 到 `ConstraintModel`，并测试等价性。
- `ConstraintModel` 的 `toNode()` 往返由 `ConstraintDslModel` 承担；canonical plan 不直接作为 xdef bean。
