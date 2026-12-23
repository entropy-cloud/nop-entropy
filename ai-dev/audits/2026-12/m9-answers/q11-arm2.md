Q11: NopOrm 的主子表（one-to-many）在 orm.xml 中如何建模？
Answer:
在主表实体的 `<relations>` 内声明 `<to-many>`：name 为集合属性名，`refEntityName` 指向子表实体，`refPropName` 指回子表中对应的 `<to-one>` 属性，`cascadeDelete="true"` 表示随主表级联删除；`<join><on leftProp="userId" rightProp="userId"/></join>` 声明关联字段（nop-auth/model/nop-auth.orm.xml:153-159）。
示例：NopAuthUser 的 `roleMappings` → NopAuthUserRole.user，通过 userId 关联；同模式还有 substitutionMappings、groupMappings（nop-auth/model/nop-auth.orm.xml:160-173）。
子表侧对应声明 `<to-one>`（nop-auth/model/nop-auth.orm.xml:151-153），两侧构成双向关系。
ToolCalls: 2
