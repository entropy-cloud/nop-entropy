Q3: Delta 定制如何覆盖基线模型？
Answer:
把同路径文件放到 `_vfs/_delta/{deltaDir}/...`（常见 deltaDir=default），并声明 `x:extends="super"`，加载时对基线模型做差量合并（docs-for-ai/02-core-guides/delta-customization.md:15-36）。
覆盖属性用 `x:override="replace"` 或 merge，删除节点用 `x:override="remove"`；新增字段在 Delta ORM 中声明扩展实体（delta-customization.md:38-58）。
规则：Delta 文件路径必须与原始资源路径一一对应；扩展生成保留层（如 Xxx.xbiz 扩展 _Xxx.xbiz）优先用非下划线文件，覆盖已有产品/基础模块优先用 Delta（delta-customization.md:60-73）。
ToolCalls: 2
