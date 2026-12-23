Q20: 前端（nop-web/antd）页面定义文件（.view.xml）的结构是什么？
Answer:
根元素 `<view bizObjName="NopAuthUser" x:schema=... xmlns:x/j/c...>` 绑定业务对象（nop-auth/nop-auth-web/_dump/nop-app/nop/auth/pages/NopAuthUser/NopAuthUser.view.xml:6）。
主体按区块组织：`<grids>` 内多个 `<grid id="list|pick-list|simple-list">` 定义列表视图（NopAuthUser.view.xml:15-80）；`<forms>` 内多个 `<form id="view|add|edit" editMode="..." title="...">` 定义表单（:83-107）；另有 actions/批量操作等。
DSL 支持 `x:gen-extends`/`x:post-extends` 差量继承：构建时由 gen-page.xgen 从 xmeta 生成 `_gen/_Xxx.view.xml` 骨架，非下划线 view.xml 做扩展定制；运行时 `main.page.yaml` 经 `GenPage` 标签渲染（docs-for-ai/02-core-guides/frontend-rendering-pipeline.md:64-67）。表达式 `${xxx}` 在 view 主体中不转义、直接输出给前端（xpl-escaping-reference.md:10-13）。
ToolCalls: 3
