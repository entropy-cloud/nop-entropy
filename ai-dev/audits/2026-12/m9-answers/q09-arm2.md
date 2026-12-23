Q9: Nop 平台的增加/修改/删除 SQL 如何通过 EQL 执行？举例。
Answer:
业务层通过 CrudBizModel 标准 GraphQL 动作驱动 ORM：`save(data)` 新增、`update(data)` 修改、`saveOrUpdate/upsert`、`delete(id)` 按 ID 删除、`batchDelete(ids)`、`deleteByQuery(query)`（docs-for-ai/02-core-guides/api-and-graphql.md:376-383）；服务端最终经 IOrmTemplate/ORM 引擎把实体操作翻译为对应方言 SQL。
BizModel 代码内用 `requireEntity()` / `save()` / `updateEntity()` 等方法（api-and-graphql.md:181）。
EQL 语句层面支持 `insert into AppUser (id, name) values (?, ?) returning id, name`、EQL `upsert`（撞键转 `on conflict do update` / `on duplicate key update`）与 `delete ... returning`（docs-for-ai/02-core-guides/eql-and-database-compatibility.md:980-1063）。
ToolCalls: 3
