Q5: XPL 模板引擎如何输出表达式结果？
Answer:
1. 表达式插值：在模板中直接写 `${model.name}` 这样的 XLang 表达式即可输出其结果（docs-for-ai/02-core-guides/xlang-and-xpl-basics.md:46-49）。
2. 输出模式控制：`<c:unit xpl:outputMode="text">` 表示该节按文本模式输出而非普通 XML 树（同文件:23-28）；节点可继承上下文输出模式，xpl.xdef 中 `@xpl:outputMode 指定本节点的输出模式，如果不指定，则继承上下文环境的输出模式`（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/xpl.xdef:28）。
3. 控制流配合输出：`<c:for var="item" items="${items}">`、`<c:if test="${condition}">` 中的 `${}` 也是表达式输出（同文件:31-44）。
4. 属性输出：`xpl:attrs="expr"`、`xpl:slotArgs="expr"` 等属性也接受表达式（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/xpl.xdef:53-56）。
ToolCalls: 4
