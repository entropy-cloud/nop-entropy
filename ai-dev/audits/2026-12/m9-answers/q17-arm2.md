Q17: 依赖注入 @Inject 在 NopIoC 中的字段可见性要求是什么？
Answer:
字段不能是 `private`——NopIoC 不支持注入 private 字段，推荐 `protected` 或包私有字段，或改用 setter 注入（docs-for-ai/02-core-guides/ioc-and-config.md:7-18；AGENTS.md "Nop IoC vs Spring" 节）。
根因：`ClassModelBuilder` 收集字段时跳过 private 字段，因此 `@Inject private Foo foo;` 不是可靠写法（ioc-and-config.md:140）。
补充：`@Inject` 只做字段注入元数据，不触发 bean 自动注册；所有 bean 仍需在 beans.xml 显式定义（ioc-and-config.md:154）。配置值注入用 `@InjectValue`（ioc-and-config.md:8）。
ToolCalls: 2
