Q12: GraphQL 的 batch 加载（DataLoader）在 Nop 中如何配置或实现？
Answer:
Nop GraphQL 基于 graphql-java 的 org.dataloader 实现，无需用户配置，ORM fetcher 自动接入：
- `OrmBatchLoader implements BatchLoader<Supplier<Object>, Object>`，静态工厂 `makeDataLoader(IOrmTemplate, ...)` 用 `DataLoaderFactory` 创建 loader，按 keys 批量经 ORM 加载实体（nop-service-framework/nop-graphql/nop-graphql-orm/src/main/java/io/nop/graphql/orm/fetcher/OrmBatchLoader.java:23-42）。
- ORM 关系字段由 OrmEntityRefFetcher/OrmDependsPropFetcher 等 fetcher 解析（nop-graphql-orm/.../fetcher/ 目录）。
- BizModel 批量方法用 `BeanMethodBatchFetcher`，按 key 在 context 中注册/复用 `DataLoader`，收集 keys 后一次调用 bean 方法（nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/fetcher/BeanMethodBatchFetcher.java:17-67）。
ToolCalls: 2
