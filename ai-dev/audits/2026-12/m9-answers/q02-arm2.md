Q2: orm.xml 中 entity 的 tableName 是怎么配置的？
Answer:
在 `<entity>` 元素上直接用 `tableName` 属性配置物理表名，例如 nop-auth 模块：
`<entity className="io.nop.auth.dao.entity.NopAuthUser" ... tableName="nop_auth_user" ...>`（nop-auth/model/nop-auth.orm.xml:32-34）。
entity 上还可同时配置 registerShortName、tagSet（如 mapper/no-tenant）、createTimeProp/updateTimeProp 等映射属性；table 名可省略，由代码生成阶段按命名约定推导。其余实体如 `tableName="nop_auth_role"` 同样位于该文件（nop-auth/model/nop-auth.orm.xml:181、239）。
ToolCalls: 2
