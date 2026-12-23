Q3: Delta 定制如何覆盖基线模型？
Answer:
1. 覆盖已有模型、beans、xbiz、view 时优先放在 `_vfs/_delta/...` 下，且 Delta 文件路径必须与原始路径一一对应（docs-for-ai/02-core-guides/delta-customization.md:9-10）。
2. Delta 文件必须使用 `x:extends="super"` 表示继承原文件内容做差量修改（同文件:11）。
3. 只有确实是保留层或源模型时，才直接修改非 Delta 文件（同文件:12）。
4. 除 Delta 外，仓库还大量使用"非下划线文件扩展下划线文件"的保留层方式，例如非 `_gen` 页面文件覆盖 `_gen` 产物（同文件:66-69）。
选择规则：在已有产品/基础模块上做差量覆盖用 Delta；想稳定覆盖生成结果但不改生成物用保留层（同文件:74-79）。
ToolCalls: 3
