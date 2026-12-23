Q9: Nop 平台的增加/修改/删除 SQL 如何通过 EQL 执行？举例。
Answer:
1. 优先级：业务代码访问数据库默认顺序为 实体写(dao) → EQL → QueryBean → raw SQL（docs-for-ai/02-core-guides/model-first-development.md:603）。
2. `orm().findAll/executeUpdate(SQL)` 等即 EQL，经 EqlCompiler 编译，用实体名/短名而非物理表名；物理下划线名需 `SQL.begin().allowUnderscoreName()`，否则抛 ERR_EQL_UNKNOWN_ENTITY_NAME（同文件:613）。
3. 更新示例：`SQL sql = SQL.begin().update(NopSysLock.class.getName()).set().eq(PROP_NAME_version, v+1).comma().eq(PROP_NAME_expireAt, t).where().eq(PROP_NAME_lockName,...).end(); if (session.executeUpdate(sql) == 1) {...}`（nop-sys/nop-sys-dao/src/main/java/io/nop/sys/dao/lock/SysDaoResourceLockManager.java:237-247）。
4. 删除示例：`SQL.begin().deleteFrom().append(NopSysLock.class.getName()).where().eq(...).and().eq(...).end(); session.executeUpdate(sql)`（同文件:153-156）。
5. 条件更新/删除返回 affected rows 可做 CAS；也可用 `SQL.begin().update(实体名)` + `orm().executeUpdate`；结构化管理推荐 `sql-lib.xml` 的 eql 类型 item（同文件:639）。
6. 新增通常走 ORM 实体（dao.save），EQL 主要用于条件 update/delete（同文件:603,620）。
ToolCalls: 4
