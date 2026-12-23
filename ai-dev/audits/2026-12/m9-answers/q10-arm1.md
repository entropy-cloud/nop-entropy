Q10: xmeta 与 orm 模型的关系是什么？前端表格如何用 xmeta 渲染？
Answer:
1. xmeta 从 ORM 实体模型生成：codegen 模板 `_{shortName}.xmeta.xgen` 依据 orm 实体生成 `_NopAuthUser.xmeta`（下划线生成物，docs-for-ai/02-core-guides/model-first-development.md:110,177）。
2. 手写层 xmeta 通过 `x:extends="_NopAuthUser.xmeta"` 继承生成物，只写差量：如 `<prop name="password" published="false" insertable="true" updatable="false">`、`ui:maskPattern`、字典 `dict="obj/NopAuthTenant"`、`allowFilterOp` 等（nop-auth/nop-auth-meta/src/main/resources/_vfs/nop/auth/model/NopAuthUser/NopAuthUser.xmeta:3-18）。
3. 关联属性上会透传 `biz:moduleId` 供前端运行时定位 picker 页面（docs-for-ai/02-core-guides/model-first-development.md:154,177）。
4. 前端 view.xml 通过 `<objMeta>/nop/auth/model/NopAuthPosition/NopAuthPosition.xmeta</objMeta>` 引用 xmeta，grid 从中取列、过滤、编辑配置；生成的 view 含 `<grid id="list">` 与 `<crud grid="list" filterForm="query">` 等组件（nop-auth/nop-auth-web/src/main/resources/_vfs/nop/auth/pages/NopAuthPosition/_gen/_NopAuthPosition.view.xml:5,17-41,67-72）。
5. xmeta 中 ui:show、ui:filterOp 等标记（如 orm 列的 `ui:show="X"/"C"`）控制列显示与筛选行为（nop-auth/nop-auth-dao/src/main/resources/_vfs/nop/auth/orm/_app.orm.xml:47-49）。
ToolCalls: 8
