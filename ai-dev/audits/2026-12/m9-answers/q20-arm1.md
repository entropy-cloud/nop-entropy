Q20: 前端（nop-web/antd）页面定义文件（.view.xml）的结构是什么？
Answer:
1. 根节点 `<view x:schema="/nop/schema/xui/xview.xdef" bizObjName="NopAuthPosition">`，绑定业务对象名（nop-auth/nop-auth-web/src/main/resources/_vfs/nop/auth/pages/NopAuthPosition/_gen/_NopAuthPosition.view.xml:2）。
2. `<objMeta>` 指向 xmeta 元数据、`<controlLib>` 指向控件库 `/nop/web/xlib/control.xlib`（同文件:5-8）。
3. 代码生成扩展：`<x:gen-extends>` 调 `view-gen:DefaultViewGenExtends`（xpl:lib="/nop/web/xlib/view-gen.xlib"），`<x:post-extends>` 调 DefaultViewPostExtends（同文件:10-17）。
4. `<grids>` 定义表格：`<grid id="list">` 内 `<col id sortable mandatory>` 列声明，可 `x:abstract`/`x:prototype` 复用（如同文件:19-41 的 list 与 pick-list）。
5. 页面组件：`<crud name="main" grid="list" asideFilterForm="asideFilter" filterForm="query">`（列表页）、`<picker name="picker" grid="pick-list">`（选择器）（同文件:67-107）。
6. 手写层 `NopAuthPosition.view.xml` 用 `x:extends="_gen/_NopAuthPosition.view.xml"` 继承生成物做差量定制（nop-auth/nop-auth-web/src/main/resources/_vfs/nop/auth/pages/NopAuthPosition/NopAuthPosition.view.xml:2）；同目录还有 main.page.yaml / picker.page.yaml 入口与 .lib.js/.lib.xjs 逻辑（nop-auth/nop-auth-web/src/main/resources/_vfs/nop/auth/pages/NopAuthPosition/）。
ToolCalls: 3
