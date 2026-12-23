Q15: NopConfig 的配置变量引用语法（@ConfigInject 或 cfg:）是什么？
Answer:
1. Nop 不使用 Spring 的 @Value/@ConfigInject；配置值注入用 `@InjectValue` 注解（docs-for-ai/02-core-guides/ioc-and-config.md:8）。
2. 配置变量引用语法是 `@cfg:key|default`（前缀 @cfg:），支持缺省值，如 `@InjectValue("@cfg:app.config-value|default-value")` 与 `@InjectValue("@cfg:app.timeout|30")`（docs-for-ai/02-core-guides/ioc-and-config.md:21-24）。
3. 速查表同样记录：注入配置值 → `@InjectValue("@cfg:key|default")`（docs-for-ai/02-core-guides/ioc-and-config.md:147）。
4. 配置文件为 bootstrap.yaml、application.yaml、application-{profile}.yaml，通过 nop.profile 激活 profile（docs-for-ai/02-core-guides/ioc-and-config.md:9-11）。
5. 配置键到环境变量名有反向映射 `StringHelper.configVarToEnv()`（docs-for-ai/02-core-guides/ioc-and-config.md:78）；敏感值用 `@sec:` 前缀加密（docs-for-ai/02-core-guides/ioc-and-config.md:359-368）。
ToolCalls: 4
