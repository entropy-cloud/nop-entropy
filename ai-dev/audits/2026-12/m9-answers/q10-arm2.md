Q10: xmeta 与 orm 模型的关系是什么？前端表格如何用 xmeta 渲染？
Answer:
xmeta 是实体的展示/接口元模型（`<meta x:schema="/nop/schema/xmeta.xdef">`），按 ORM 实体逐 prop 声明 displayName、schema 类型、tagSet（seq/disp/masked/not-pub 等）与 key 定义（nop-auth/nop-auth-meta/src/main/resources/_vfs/nop/auth/model/NopAuthUser/NopAuthUser.xmeta:2-39），并叠加 graphql:* 控制接口暴露（docs-for-ai/02-core-guides/api-and-graphql.md:336-403）。
前端渲染链：构建时 codegen 用 xmeta 生成 `_gen/_Xxx.view.xml`、`Xxx.view.xml`、`main.page.yaml`（*-web/precompile/gen-page.xgen）；运行时前端请求 `PageProvider__getPage`，用 view.xml + xmeta 渲染为框架 JSON（docs-for-ai/02-core-guides/frontend-rendering-pipeline.md:64-67）。表格列、过滤操作符（allowFilterOp 白名单）等都取自 xmeta prop（api-and-graphql.md:430）。
ToolCalls: 3
