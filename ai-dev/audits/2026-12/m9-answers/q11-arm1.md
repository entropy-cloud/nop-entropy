Q11: NopOrm 的主子表（one-to-many）在 orm.xml 中如何建模？
Answer:
1. 在主表 entity 内声明 `<to-many>`：如 NopAuthUser 的 `<to-many cascadeDelete="true" displayName="角色映射" name="roleMappings" refEntityName="io.nop.auth.dao.entity.NopAuthUserRole" refPropName="user" tagSet="pub,cascade-delete,insertable,updatable">`（nop-auth/nop-auth-dao/src/main/resources/_vfs/nop/auth/orm/_app.orm.xml:164-170）。
2. `<join>` 内用 `<on leftProp="userId" rightProp="userId"/>` 指定主子表关联字段（同文件:167-169）。
3. `refPropName="user"` 指向子表实体上的反向 to-one 属性，形成双向关联；`cascadeDelete="true"` 主表删则级联删子表（同文件:164-165）。
4. 子表侧对应 `<to-one>`（如 NopAuthUserRole.user → NopAuthUser，同文件:158 附近的 manager to-one 形式）。
5. tagSet 控制 GraphQL/前端暴露（pub）与 insertable/updatable 行为（同文件:165）。
ToolCalls: 3
