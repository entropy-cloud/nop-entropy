Q17: 依赖注入 @Inject 在 NopIoC 中的字段可见性要求是什么？
Answer:
1. 硬规则：`@Inject` 字段不能是 `private`（docs-for-ai/02-core-guides/testing.md:9；docs-for-ai/02-core-guides/ioc-and-config.md:7 同义："字段注入可以使用 @Inject，但字段不能是 private"）。
2. 推荐用 `protected` 或包可见字段：`@Inject protected MyDependency dependency;`（docs-for-ai/02-core-guides/ioc-and-config.md:18-19）。
3. 需要显式依赖时优先 setter 注入（docs-for-ai/02-core-guides/ioc-and-config.md:11）；实例：DefaultActionAuthChecker 用 `@Inject public void setSiteMapProvider(...)`（nop-auth/nop-auth-service/src/main/java/io/nop/auth/service/auth/DefaultActionAuthChecker.java:29-31）。
4. 不要把 Spring 的 @Autowired/@Value 等注解搬过来；配置值注入用 @InjectValue（docs-for-ai/02-core-guides/ioc-and-config.md:8,12）。
5. NopIoC 不做 classpath 注解扫描注册 bean，`@Inject` 只是注入元数据，bean 仍需 beans.xml 显式定义（AGENTS.md Nop IoC vs Spring 节）。
ToolCalls: 4
