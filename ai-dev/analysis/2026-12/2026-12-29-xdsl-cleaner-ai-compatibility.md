# XDslCleaner 的 AI 兼容边界分析

> 日期：2026-12-29
> 范围：`nop-kernel/nop-xlang` 的 `XDslCleaner`，以及它在 AI XML 后处理链中的调用方式
>
> **后续修订**：用户复核指出本报告下表“attr→child 自动转换 = 不做”“大小写/连字符标签映射 = 不做”两项结论过严；现已由 [名称与位置恢复分析](2026-12-29-xdsl-cleaner-name-and-position-recovery.md)（2707）修正。本报告其余结构恢复、wildcard/body/namespace 与 validator 收口结论仍然有效；2705 已完成计划保留原文，2707 是当前 live 边界。

## 结论

`XDslCleaner` 值得增加两类**纯结构**兼容：把错位的子节点放回 xdef 唯一声明的容器，以及拆掉 xdef 没有定义、但内容全部合法的透明 wrapper。它们只重挂已有节点，不改变节点值、不补语义默认值，也不替代 `XDslValidator`。

还应修正与 xdef/validator 实际判定不一致的误删：`xdef:unknown-attr`、`getXdefBeanBodyProp()`、支持 body 的 `xdef:value`，以及 validator 认可的带名字空间扩展属性/子节点不能被 cleaner 删除。这是“不要误删合法内容”，不是新的猜测规则。

不建议把属性反转成子节点、自动做标签别名/大小写映射、自动去重 unique-attr 冲突、补必填值或做类型转换。这些做法会接受 xdef 本来要拒绝的 authoring 形式，或者隐式选择一份数据，不能用“兼容”作为理由。

实现位置继续留在 **`nop-xlang` 的 `io.nop.xlang.xdsl` 包**。它是只依赖 XNode/XDef 的通用显式工具，不应成为 `DslNodeLoader` / `XDslValidator` 的默认行为；也不应为了“只有 AI 调用”把它搬进 `nop-ai`，从而让通用 XDSL 能力倒依赖 AI 模块。真正只适合 AI、需要靠概率猜测的策略以后应另设显式 AI 策略，不能混进默认 cleaner。

## 现状

当前 `XDslCleaner` 有三类行为：

1. 删除 xdef 未显式声明的属性；
2. 删除 xdef 未定义的子节点；如果被删子节点有文本、父节点有同名属性且尚未赋值，则把文本回填为属性；
3. 内容恰为 `...` 时清空内容，表示 AI 占位符。

它保留 xdef 已定义的子节点，不检查唯一性、必填、顺序或类型。现有调用方都在 AI 侧，并且都是先 clean、再由调用方决定是否 validate。比如 `AiCoderHelper.cleanAndValidateDslNode` 明确串联了 `clean` 和 `validate`，`ModelBasedPromptTemplate` 的 prompt-output xdef 路径也在 validator 前调用。

因此它合适的定位是“容错预处理”，不是“宽松版 XDSL 解析器”。调用方仍需用 validator 决定某个结构最终是否合法。

## 两个需要兼容的形状

### 1. `prop` 没有放进 `<props>`

xdef 常见形状：

```xml
<root>
  <props xdef:body-type="list" xdef:key-attr="name">
    <prop name="!string" value="string"/>
  </props>
</root>
```

AI 可能省略中间层，直接输出：

```xml
<root>
  <prop name="a" value="1"/>
</root>
```

在父定义 `root` 下，`prop` 不是直接子节点，而 `props` 是唯一一个直接子定义、且其定义包含 `prop` 的容器。这足以无歧义地恢复为：

```xml
<root>
  <props>
    <prop name="a" value="1"/>
  </props>
</root>
```

若父级只有一个 def 候选项，且现有 `<props>` 实例为 0 个，则在原 `<prop>` 的位置创建空 `<props>` 并把节点移进去；已有 1 个实例则追加到该实例；有 2 个或更多实例则不选目标。候选 def 不唯一也不搬。容器候选只从父 def 的 `getChildren()` 中枚举，并检查容器 def 的 `getChildren()` 是否直接包含 `prop`，不能用带回退的 `getChild()` 枚举（它会返回 `xdef:unknown-tag`，把任意 tag 都认成候选）。

父级同时有同名属性定义时，只有直接子节点是“可回填的纯文本叶”（无子元素、有内容、同名属性尚未存在）才优先走 child→attr；若是带属性和子结构的 `<prop name="a" value="1"/>`，仍允许进入容器，不能因为属性同名把整个值删掉。若同名属性已经存在而子节点是有内容的纯文本叶，旧行为是不覆盖也不搬，最终删除该子节点；它不会被当成容器成员。

“不搬”不等于原节点被保留：它是未定义的子节点，会落到既有清理规则——能满足 child→attr 就回填，否则删除。结构恢复失败时不会专门滞留坏节点给 validator；这里不改变原有未知子节点清理契约。

### 同层修复的总优先级

一个未知子节点可能同时满足多种修复，必须按固定顺序裁决，不能由代码里“先写哪段”决定结果：

1. 若命中 `xdef:check-ns` 且不是显式定义，按 validator 的拒绝方向处理（cleaner 删除，不保留成 ignorable，也不搬/拆）。
2. `getChild(tag) != null`（显式定义，或 `xdef:unknown-tag` wildcard 接管）或 `xdef:bean-body-prop`/支持 body 的 `xdef:value` 接管：只按对应 def 递归清理或保留，不做结构恢复。
3. 名字空间可忽略且不在 `xdef:check-ns` 中：保留，不做结构恢复。
4. 同名属性定义存在，且子节点是“有内容的纯文本叶”：走 child→attr；属性缺失就回填，属性已存在就删除子节点，不搬不拆。
5. 否则若是无属性、无非空文本、至少一个元素子节点的透明 wrapper：拆包。
6. 否则若父 def 唯一候选容器且现有实例 0/1 个：移入容器。
7. 其余按未知子节点回退：能回填就回填，否则删除。

例如 `<items><item/></items>` 既是父级直接定义的 `<item>` 的透明包装，其中的 `items` 又恰好是某个唯一容器的合法子 tag。按第 5 步先拆成父级直接的 `<item>`，不先搬进那个容器。再如父级声明了 `prop` 属性、该属性已经有值，输入的 `<prop>v</prop>` 是纯文本叶：按第 4 步删除它，不改走容器搬移。

### 2. unique-attr 的直接重复子节点被多包了一层

`xdef:unique-attr` 的含义不是“必须用容器”。它让同一父节点下可以出现多个同名子节点，再由属性值检查唯一性。例如：

```xml
<root>
  <item name="!string" xdef:unique-attr="name"/>
</root>
```

合法的直接形状是两个 `<item>`：

```xml
<root>
  <item name="a"/>
  <item name="b"/>
</root>
```

AI 可能画蛇添足写成：

```xml
<root>
  <items>
    <item name="a"/>
    <item name="b"/>
  </items>
</root>
```

`items` 不是 `root` 的合法子节点；但它是没有属性、没有有效文本、所有元素子节点都直接由 `root` 定义的透明 wrapper。拆掉 wrapper 后，`item` 按原顺序接在原 wrapper 的槽位，回到 `root` 的直接子层；重复子节点是否合法、`name` 是否唯一仍由 `XDslValidator` 判定。cleaner 不删除、合并或重排 `item`，也不替用户选哪份胜出。只做一层：遇到带属性、带非空文本/内容、混入未定义子节点或空 wrapper 都不拆。

## 兼容候选的取舍

| 候选 | 裁定 | 理由 |
| --- | --- | --- |
| 错位节点移入 xdef 唯一声明的容器 | 做 | 结构目标唯一，只重挂已有节点，能覆盖 `<prop>` 直接挂在祖父节点下的情况 |
| 拆透明 wrapper，让 unique-attr 子节点直接重复 | 做 | wrapper 没有数据、子节点全部是父级合法定义；最终唯一性仍交给 validator |
| 保留 `xdef:unknown-attr` 允许的未知属性 | 做 | xdef 已明确允许，cleaner 删除它就是误删；`x:` 属性继续按原白名单处理（显式声明的保留，未声明的剥离） |
| 保留 `getXdefBeanBodyProp()` 与支持 body 的 `xdef:value` 子树 | 做 | 用 validator 同一组 API 判定（body prop 可能由 parser 自动补出），cleaner 不应先删掉 |
| 保留 validator 忽略的名字空间扩展属性/子节点 | 做，但遵守 `check-ns` | 不在 `xdef:check-ns` 中时，`xmlns`、带前缀的属性以及非 `x`/`c` 前缀子节点由 validator 忽略；在 `check-ns` 中的名字空间未显式声明时 validator 会拒绝，cleaner 不得把它们当 ignorable |
| 现有的 child→attr 回填 | 保留并收紧 | 只在无子元素的纯文本叶节点上回填，避免把混合内容截断成属性 |
| attr→child 自动转换 | 不做 | 与 authoring 约束相反。例如 nop-constraint 明确“`when`/`expr` 只能写子节点，属性形式出现即拒绝”；默认转换会把这个故意保留的区别抹掉 |
| 大小写、连字符、单复数、同义标签映射 | 不做 | xdef 没有别名声明；猜测会改变语义，还会掩盖真正的拼写错误 |
| 按 unique-attr 自动去重 | 不做 | 要隐式选择保留哪份数据；重复键应作为校验失败暴露 |
| 合并多个同名容器 | 不做 | 多个容器可能代表不同分组；没有数据约束时不能判断全体可合并。先保留为证据不足的后续候选 |
| 递归拆任意多层 wrapper、拆带属性/文本/未知子节点的 wrapper | 不做 | 当前只接受无数据的透明 wrapper；其余有丢信息或改变语义的风险 |
| 补必填节点、补默认值、做类型转换 | 不做 | 这是值/语义猜测，cleaner 不拥有执行默认值和类型转换的职责 |
| 修正 XML 语法、实体、缺闭标签 | 不做 | 属 XML parser 层；cleaner 接收的是已经解析出的 XNode |

## 实现约束

- 只在父级 `getChild(tag) == null` 且该 tag 不被 `xdef:unknown-tag` 接受、也不由 body 声明接管时尝试结构恢复；已经定义的同名子节点绝不移动或拆包。
- `xdef:check-ns` 只来自根 `IXDefinition`；像 validator 一样把它向下传给递归清理，不能按“有冒号就可忽略”处理。受检名字空间内没有**显式** `getAttributes()` 声明的属性会被 validator 报错；子节点在 `defNode.getChildren()` 非空时按同样规则报错（cleaner 沿用这个门槛）。cleaner 对这类内容不保留为 ignorable（仍按未知内容删除）；显式声明的内容正常递归。不在受检集合内的名字空间、`xmlns` 和非 `x`/`c` 前缀的子节点才按 validator 的 ignorable 规则保留。
- 候选容器必须来自父 def 的 **`getChildren()` map 直接子定义**，且容器 def 的 `getChildren()` 直接包含该 tag；不靠 `props` 这类名称判断，也不让 wildcard 成为候选。候选 def 必须唯一。现有容器实例数为 0 时在原位置创建，为 1 时追加，为 2+ 时不搬。
- 只匹配精确 tag；不做大小写折叠、单复数转换或别名。
- wrapper 必须没有属性、没有非空文本/内容，且至少有一个元素子节点、每个元素子节点都是父 def 的 `getChildren()` 直接定义。拆包保持内部顺序，并把子节点放回 wrapper 原来的槽位。带属性、混入未知子节点或嵌套深层 wrapper 都不拆；它们继续按未知子节点的既有规则处理（可回填则回填，否则删除），不会被“保持原状”留给 validator。
- 内容已经由 `getXdefBeanBodyProp()` 或支持 body 的 `xdef:value` 接管的未知子节点不得删除，也不能再搬、拆或回填。判断使用与 `XDslValidator` 相同的 API；cleaner 沿用同一个默认 `StdDomainRegistry.instance()`，不新增自定义 registry 注入。
- `x:`/`c:` 控制子节点不参与透明 wrapper 拆包或容器搬移；未声明的 `x:` 属性仍按旧 `clearAttrs` 策略剥离，即使 `xdef:unknown-attr` 放行未知属性也不保留；显式声明的 `x:` 属性按旧白名单保留。
- 不创建有字段值的节点；创建的唯一节点是 xdef 已声明的空容器。
- 回填属性要求子节点没有子元素（纯文本叶），且同名属性尚不存在。已有属性仍不可被覆盖。
- 所有结果仍由调用方用 `XDslValidator` 验证。`unique-attr` 的唯一性、必填子节点、重复子节点和类型检查都留在 validator，不在 cleaner 里重做。

## 包归属

**保留在 `nop-xlang`，包名 `io.nop.xlang.xdsl`。** 理由：

- 机制只依赖 `XNode`、XDef 元模型接口与 `SchemaLoader` 等 xlang 公共 API（具体包括 `IXDefNode`、`IXDefinition`、`XLangConstants`、`StdDomainRegistry`、`StringHelper`），没有 AI 类型，也不依赖 `nop-ai`；这是通用 XDSL 元模型能力。
- 现有调用方通过 `nop-ai -> nop-xlang` 的正常依赖方向使用它。搬到 `nop-ai` 后，非 AI 的 XDSL 工具想复用就得反向依赖 AI 模块，或复制一份实现。
- 位置在 core 不等于加载器会自动采用这些规则。保持“显式调用”，普通 `DslModelLoader`/`XDslValidator` 的行为不变；否则会把 AI 容错误变成 XDSL 语言契约。
- 如果以后出现必须依赖 LLM 概率或业务配置的兼容策略，应另建 AI 层的显式策略，不放在这个通用 cleaner 的默认语义里。

## 本次代码落点

- `XDslCleaner`：实现上述结构恢复、body/unknown-attr 保护，并收紧纯文本子节点→属性的回填。
- `TestXDslCleaner`：新增容器缺失/已存在、透明 wrapper、不满足前提时不乱搬的**后置树**断言，以及 wildcard/body、unknown-attr、名字空间扩展、纯文本回填收紧等回归测试。
- 不修改 `XDslValidator` 或默认 XDSL 加载路径；不新增公共默认开关。
