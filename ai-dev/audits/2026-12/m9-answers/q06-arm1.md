Q6: codegen 模板如何访问 model 属性？
Answer:
1. codegen 模板（xgen/xpl）在渲染时把解析后的模型对象作为 `model` 变量注入，模板中用 `${model.name}` 这样的 XLang 表达式直接访问属性（docs-for-ai/02-core-guides/xlang-and-xpl-basics.md:46-49）。
2. 实例：xmeta 生成模板 `_{shortName}.xmeta.xgen` 中用 `${rel.refEntityModel['biz:moduleId']}` 访问关联实体的扩展属性（docs-for-ai/02-core-guides/model-first-development.md:177）。
3. 属性路径不存在时返回 null 而不报错（上例中 biz:moduleId 为空即触发运行时回退分支，同文件:177）。
4. 模板通过 xgen/xrun 机制执行，`xpl:lib` 引入 xlib 库扩展能力（docs-for-ai/02-core-guides/xlang-and-xpl-basics.md:13-21）。
ToolCalls: 2
