# XDslCleaner：属性位置错误与名称格式变体的可判定恢复

> 日期：2026-12-29
> 范围：`nop-kernel/nop-xlang` 的 `XDslCleaner` 显式 AI 预处理路径
> 修订关系：本文修正 [2026-12-29-xdsl-cleaner-ai-compatibility.md](2026-12-29-xdsl-cleaner-ai-compatibility.md) 中被用户复核指出的两项过严结论——attr→child 与大小写/camelCase/hyphen 等名称格式。2705 的其余结构恢复、wildcard/body/namespace 边界仍有效，默认 XDSL parser/validator 契约不变。
> 取代关系：2705 计划的历史 Deferred 条目“attr→child 与其他语义级兼容”已被本计划取代；2705 的 completed 正文保留为不可改写的交付历史，不再作为当前能力边界的结论。当前裁定以本文和 2707 计划为准。

## 结论

当 AI 把本应写成 XDef 子节点的值写成了属性，或把名称写成同一种字段的另一种常见格式时，`XDslCleaner` 可以在**目标唯一、且不覆盖已有数据**时恢复：

- 一个未声明的属性名，若规范化后唯一对应父 xdef 的一个可直接接收文本的子节点定义（`xdef:value` 非空），把属性值搬成该子节点，属性删除；新建子节点按属性在父节点 `attrValueLocs()` 中的顺序追加。
- 一个未声明的子节点 tag，若规范化后唯一对应父 xdef 的一个显式子节点定义，改名为该定义的标准 tag 后按正常流程递归清理。
- 一个未声明的纯文本叶节点，若规范化后唯一对应父 xdef 的一个属性定义，仍按既有的 child→attr 方向回填标准属性名；已有该属性时不覆盖，节点删除。
- 一个未声明的属性名，若规范化后唯一对应父 xdef 的一个属性定义，改名为标准属性名并保留值及 source location；已有该属性时不覆盖，原属性删除。

名称等价只使用**无歧义的书写格式归一**：不区分大小写，并忽略 `-` 与 `_`。例如 `itemName`、`ItemName`、`item-name`、`item_name` 和 `ITEM_NAME` 同键；不处理单复数、缩写、同义词、拼写相似度或带 XML 名字空间的名称。

这不是把默认 XDSL 变成宽松 parser。`XDslValidator`、`DslNodeLoader` 和 nop-constraint 的 authoring 约束不变；cleaner 仍是调用方显式选择的 AI 输出预处理，清理后照常 validate。若 schema 故意只收子节点，最终节点已经是正确形状；若由于值类型、必填、唯一性或结构仍不合法，validator 继续拒绝。cleaner 不补值、不做类型转换，也不猜应保留哪份冲突数据。

## 为什么这两项现在做

上一版分析把“xdef 没有别名声明”“某些组件故意拒绝 attr 形式”当成不做恢复的理由。用户复核指出，这里混淆了**默认 authoring 契约**和**显式容错工具的修复能力**：工具恰好应在不改变 validator 严格性的前提下，把只有一个明显意图的 AI 结构/写法错误还原成标准形状。只要目标集合唯一、转换不丢值、不覆盖已有值、无法判定时不猜，就可以做，不应该让用户手工返工。

仍然不做没有边界的“宽松化”：单复数、同义 tag、冲突 unique-attr 合并、缺必填值、类型转换、XML 语法修复，以及任何需要从两个候选中选一个的情况，都不属于可判定恢复。

## 名称规范化规则

```
namingKey(name) = 仅无 XML namespace 的名字：去掉所有 '-' 和 '_'，其余字符用 Character.toLowerCase 做与 default locale 无关的小写
```

- 带 `:` 的名字（包括 `x:`、`c:`、`xmlns` 前缀属性与 `xdef:check-ns` 名称空间扩展）不参与规范化匹配；`xmlns` 是属性保留规则单独处理，不做字段映射。
- **exact 永远优先**。输入若 exact 命中一个显式声明，就按该声明处理，不能再按它的 canonical 兄弟声明改名。例：schema 同时声明 child `fooBar` 和 child `foo_bar`，输入 `<fooBar>` 保持 `fooBar`；attr/attr 与 attr/child 同理。
- 候选集同时来自当前父 def 的 `getAttributes()` 与 `getChildren()`（显式定义，不含 wildcard fallback 和 `getChild()` 的 unknown-tag 回退）。**总候选数必须恰好为 1**。例如 schema 同时声明属性 `foo-bar` 和子节点 `fooBar`，输入 `foo_bar` 有 2 个候选，不转换；两个声明名 conflicts 同一个 key 也不转换。exact 命中的声明不参与 canonical 候选计数。
- **accepted-first**：child 来源先 exact child → `xdef:unknown-tag` → body/ignorable，只有这些都没接受才用 `namingKey` 找显式 child/attr；attr 来源先 exact 属性 → `xdef:unknown-attr`/ignorable，只有都没接受才用 `namingKey`。`unknown-attr` 已接受的属性保留原样，不为归一而转换；wildcard/body 已接受且没有 exact child 的 tag 也不改名。
- body/wildcard 只适用于 child，不适用于 attribute：它们不能阻断 attr→child，但没有显式 child 名命中时仍先由它们接受 child，不能为了 canonical 改名而反向压过已接管的分支。
- `namingKey` 使用 `Character.toLowerCase`（或等价的 `Locale.ROOT` 操作），不依赖 JVM default locale；例如土耳其语环境也得到同一 key。
- `xdef:check-ns` 的拒绝方向先于所有恢复；带 namespace 的名字本来就不参与规范化。
- 规范化子节点定义/容器候选时，先在本层找 exact；找不到再用 `namingKey`。有多个同键声明候选（无论属性还是子节点）即歧义，走原有回退。
- `namingKey` 为空串的极端名字不匹配；数字和其余字符保留。该规则不等价于 Java bean 命名算法，也不使用 `StringHelper.xmlNameToPropName`（它不做需要的全部折叠）。

## attr→child 的判定顺序与边界

1. 父节点 `content` 恰为 `...`（既有 AI 占位清理）时，不把占位属性搬成子节点；仍按旧规则清理属性（属性名 canonical 重命名仍可做）。
2. 属性名会被 `check-ns` 拒绝、或属于需要剥离的 `x:` 控制属性时，走既有删除，不转换（带 namespace 的名字不参与 canonical 匹配）。
3. 属性名 exact 命中 `getAttributes()` 时保留，不转换，即使同名 child 也存在。
4. 属性已被 `xdef:unknown-attr` 或可忽略 namespace 接受时保留原样，不规范化、不转换。body/wildcard 是 child 接受分支，不适用于 attribute，因此它们不会阻断下一步的 attr→child。
5. 只有上面都未接受，才解析跨 attributes + children 的唯一 canonical 目标。
6. 唯一目标是属性定义：目标属性尚不存在，且没有另一个 variant 属性也归一化到同一目标时，改名并保留 `ValueWithLocation`。目标已存在或来源多于一个时不覆盖，原属性按未知属性删除。
7. 唯一目标是子节点定义：该 child def 的 `getXdefValue()` 非空（能接收文本），父级没有 canonical 等价的既有子节点，且没有第二个属性归一到同一 child 时，删除原属性，并在父节点追加由属性值构造的该 tag 子节点。保留值文本和来源位置；空属性值同样保留为空文本节点，是否合法交给 validator。追加顺序按原属性在 `attrValueLocs()` 中的顺序；属性本来就无序，不试图伪造一个 source-order 位置。
8. 若目标 child 只接受属性/子结构（`getXdefValue()==null`），一个属性字符串不足以重建它，不转换（不创建半截节点、不补必填字段）。
9. 若已有 child 按 `namingKey` 等价于目标（即便其 tag 尚未被本层规范化），不转换、不覆盖；该已有节点随后按子节点名称规则修正。原属性按未知属性删除。

例如 xdef 只声明 `<when>string</when>` 而不声明 `when` 属性时，`when="a && b"` 的唯一目标是该文本子节点：clean 后为 `<when>a &amp;&amp; b</when>`，没有 `when` 属性。若 schema 已有 `<when>old</when>`，属性版被丢弃，保留旧节点。若 xdef 只声明复杂容器 `<props>...</props>`，`props="..."` 没有可承载的 value 语义，不转换。

## 同层修复的固定优先级

保持 2705 的 accepted-first：wildcard/body/unknown-attr 已经接受的内容保留原样，canonical 恢复只发生在这些分支都不接受之后。

1. `check-ns` 拒绝 → 删除。
2. exact 显式 child → 按该 def 递归清理，不做猜测。
3. `xdef:unknown-tag` wildcard → 按该 def 递归清理，不做猜测。
4. body 接管 / 可忽略名字空间子节点 → 原样保留。
5. exact 同名属性且子节点是“无子元素、有内容的纯文本叶” → 既有 child→attr（缺失则回填，已存在则只删除 child）。
6. 上述都未接受时，才做**唯一 canonical 目标**匹配：跨 attributes+children 唯一命中显式 child 时改名并递归 clean；唯一命中属性且 child 是纯文本叶时回填标准属性名（已存在则不覆盖）。目标歧义或不能承载当前内容 → 不猜，继续后续既有回退。
7. canonical 判定后的透明 wrapper：wrapper 自身必须仍无属性、无非空文本；其中一个子元素要么 exact 命中父 def 的显式 child，要么 canonical 唯一命中显式 child（跨属性+子节点唯一且不是 attr 目标）。拆包保持顺序并回到原槽位。
8. canonical 判定后的容器搬迁：对父级每个直接容器 def，先在它的显式 child 中找 exact，再找 canonical 唯一命中（跨该容器的 attributes+children）；canonical 只在该容器 def 没有 wildcard/body 接受该 tag 时使用。在整个父级中候选容器必须唯一。容器实例只把与容器 def 标准 tag **exact 相等**的节点计为实例；对非 exact 的 sibling tag，只有当父 def 没有 wildcard/body/ignorable 接受该 tag、没有 exact 命中另一个显式声明、且父 def 的 attributes+children 唯一 canonical 目标正是该容器 def 时才计为变体实例。绝不把某个 exact 显式 child/attr 的节点改名为容器的变体。0 个时在原槽位创建标准 tag 的空容器，1 个时把 child 的 tag 规范成容器定义名后追加（若实例 tag 是无歧义的容器变体也改成标准名），2 个及以上不搬。一个 child 同时命中属性和子节点候选时第 6 步已判歧义，不再搬迁。
9. 其余按既有未知子节点回退删除；新建/改名的标准节点继续由同一循环处理。

属性来源与 child 来源按 accepted-first 分开看：属性没有 wildcard/body 分支，所以 body 父 def 不会阻断 attr→child；但 `unknown-attr` 先接受时属性保留原样，不进入 canonical。child 来源仍由 wildcard/body 先接管，只有都没接受才进入 canonical。wrapper/容器路径只在第 6 步没有唯一 canonical 显式 child 目标时才尝试。

## 有效的旧边界

- 容器搬迁仍只重挂已存在节点；不同时去重 unique-attr、不合并多个已存在容器、不拆带属性/文本/未知子节点的 wrapper。
- wildcard/body/unknown-attr 已接受的内容不删除、不搬、不拆、不规范化；`check-ns` 的拒绝优先于 ignorable 与 wildcard。
- `x:`/`c:` 控制节点保留、移出或按既有策略剥离，不参与名称猜测。
- clean 不自动设置缺失默认值，不修复 XML 语法，不校验类型；结果仍交给 `XDslValidator`，unique-attr、必填、重复数组/容器规则仍在那里失败或通过。
- 不修改 `XDslValidator`、默认 parser/loader，也不把唯一规则推广到其他 AI 文本解析组件。

## nop-ib 宽测试行为的裁定

上轮 `ib-run check --paths nop-kernel/.../XDslCleaner.java --json` 展开为 288 个 compile modules、288 个 test modules 和 287 个 fullTestModules，跑了约 29 分钟仍停在 modulesDone=74/288，最后主动取消，不能算绿。这不是 nop-ib 的隐藏缺陷：

- [nop-ib 引擎设计 §6.4/§6.5](../../design/nop-incremental-build/05-nop-ib-engine-design.md) 明确要求：上游 `MAIN_JAVA` / `MAIN_RESOURCE` / `CONFIG_RESOURCE` 变更时，受影响下游模块纳入 `fullTestModules`，理由是不可观测的反射/SPI/IoC 或传递链依赖不能被粗粒度测试图证明为空；§6.5 的总原则是“宁可多跑，不可漏跑”。
- 邻接的生效测试 [TestCrossModuleTestImpact.java](../../../nop-tools/nop-ib/src/test/java/io/nop/ib/scope/TestCrossModuleTestImpact.java) 的 `unknownDynamicDependencyCannotExcludeDownstreamTests` 钉住的是保守输出：其 `ConsumerTest` 并未引用 changed class，仍因上游 MAIN_JAVA 而被纳入 full tests；测试本身不区分具体动态依赖推断。因此不拿它过度表述“已证明动态依赖”，但结合设计 §6.4/§6.5 与 `ScopePlanner.isWidenedModule` 的注释，足以确认本轮不改这一契约。该行为在多个近期 change 中保留，不是本轮回归。
- `nop-xlang` 被约 287 个下游模块依赖，所以这个保守闭包的规模如此大；工作区里 `nop-ib` 的 `JUnitForkExecutor.java` / `TestForkLogDump.java` 还是其他会话未提交改动，与本轮无关，不能借机修改。

**裁定：不改 nop-ib。** 把它改窄会削弱已写进文档和测试的“不可漏跑”契约，也没有本轮证据表明有实现缺陷。可执行的替代是精准验证变更入口：`ib-run compile --paths .../XDslCleaner.java`（编译作用域）和 `ib-run test --class nop-xlang:...TestXDslCleaner`（目标测试），并在验证段如实记录未跑完的 broad check 及原因。接受这条边界是本轮验证纪律的一部分，不是忽略 nop-ib 问题；若未来产品要提供更低成本的受影响面提示或显式 opt-in 的剪枝模式，应另起 requirement/design，不在本轮 hotfix 中偷改。
