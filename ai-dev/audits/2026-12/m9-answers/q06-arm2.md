Q6: codegen 模板如何访问 model 属性？
Answer:
codegen 用 XPL/XGen 模板 + `codeGenerator.renderModel(modelPath, templatePath, ...)` 指定 ORM 模型与模板目录（nop-file/nop-file-codegen/postcompile/gen-orm.xgen:2-6）。
模板内通过 XPL 表达式遍历模型对象属性，如 `${codeGenModel.entities}`、`${entity.name.$simpleClassName()}`、`${entity.columns}`、`${col.javaClassName}`、`${entity.toOneRelations}/${entity.toManyRelations}`、`${rel.refEntityName}`、`${rel.name}` 等（nop-kernel/nop-codegen/src/main/resources/_vfs/nop/templates/orm-model/model/{appName}.orm.java.xgen:3-14）。
即模型加载为 XPL 作用域中的对象后，属性按 getXxx 反射链访问，配合简单函数（$simpleClassName）做派生计算。
ToolCalls: 2
