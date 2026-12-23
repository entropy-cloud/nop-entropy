Q5: XPL 模板引擎如何输出表达式结果？
Answer:
XPL 用 `${expr}` 内嵌表达式做插值输出，表达式在服务端求值（docs-for-ai/02-core-guides/xpl-escaping-reference.md:3）。
控制流用 `c:for`/`c:if`，属性中写 `test="${condition}"`、`items="${items}"`（docs-for-ai/02-core-guides/xlang-and-xpl-basics.md:39-49）。
输出模式由编译作用域决定（node/text/html 等，`<c:unit xpl:outputMode="text">` 表示输出文本而非 XML 树，xlang-and-xpl-basics.md:26-77）。
`c:print` 把内容原样输出，内部 `${...}` 不求值，可用 `xpl:is="c:print"` 动态绑定（xlang-and-xpl-basics.md:60-85）。
生成前端代码时需写 `${'$'}{xxx}` 转义以输出字面量（xpl-escaping-reference.md:21-22）。
ToolCalls: 2
