Q12: GraphQL 的 batch 加载（DataLoader）在 Nop 中如何配置或实现？
Answer:
1. Nop GraphQL ORM 层内置 DataLoader：使用 facebook `org.dataloader` 库，`OrmBatchLoader implements BatchLoader<Supplier<Object>, Object>`（nop-service-framework/nop-graphql/nop-graphql-orm/src/main/java/io/nop/graphql/orm/fetcher/OrmBatchLoader.java:13-23）。
2. 通过静态工厂 `OrmBatchLoader.makeDataLoader(IOrmTemplate ormTemplate, ...)` 创建 DataLoader 实例（同文件:40-42），依赖注入 IOrmTemplate 完成按主键批量加载。
3. 关联字段的 fetcher 自动应用批量加载：`OrmEntityRefFetcher`（to-one）、`OrmEntitySetFetcher`（to-many）、`OrmDependsPropFetcher` 等（同目录 fetcher/ 下，如 OrmEntityRefFetcher.java、OrmEntitySetFetcher.java）。
4. 即开发者无需手工配置 DataLoader：xmeta/xview 声明关联后，GraphQL 引擎按实体引用自动走 batch fetcher，避免 N+1 查询。
ToolCalls: 4
