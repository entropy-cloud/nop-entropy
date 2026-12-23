Q15: NopConfig 的配置变量引用语法（@ConfigInject 或 cfg:）是什么？
Answer:
Nop 不用 Spring 的 @Value/@ConfigInject，配置注入语法是 `@InjectValue("@cfg:key|defaultValue")`，`|` 后为缺省值，例如 `@InjectValue("@cfg:app.timeout|30")`（docs-for-ai/02-core-guides/ioc-and-config.md:21-24、146-147）。
`@cfg:` 前缀是平台统一的 value-resolver 语法：IoC 容器中由 `ConfigExpressionProcessor` 处理；YAML/JSON/XML DSL 加载阶段由 `ValueResolverCompilerRegistry.DEFAULT` 处理，同一写法不同实现（ioc-and-config.md:149；docs-for-ai/02-core-guides/value-resolvers.md）。
敏感配置另有 `@sec:` 前缀，经 DefaultConfigValueEnhancer 在配置加载期解密（ioc-and-config.md:387）。
ToolCalls: 2
