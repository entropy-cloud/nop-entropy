Q2: orm.xml 中 entity 的 tableName 是怎么配置的？
Answer:
entity 节点直接用 `tableName` 属性配置数据库表名，如 NopAuthUser：`<entity className="io.nop.auth.dao.entity.NopAuthUser" ... tableName="nop_auth_user" ...>`（nop-auth/nop-auth-dao/src/main/resources/_vfs/nop/auth/orm/_app.orm.xml:42-45）。
该 `_app.orm.xml` 是生成物（下划线前缀），源模型在模块的 model 目录（如 xmeta + excel）经 codegen 生成后合并进 `_app.orm.xml`；列上还有 `code`（物理列名）如 `code="USER_ID" name="userId"` 映射 Java 属性与物理列（同文件:47-49）。
若不配置 tableName，通常按实体 name 派生；`tagSet="mapper,no-tenant"` 等标记控制 mapper 生成与租户策略（同文件:44）。
规范说明见 docs-for-ai/02-core-guides/model-first-development.md（ORM 模型先行的开发流程）。
ToolCalls: 7
