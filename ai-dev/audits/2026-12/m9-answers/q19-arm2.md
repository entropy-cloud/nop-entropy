Q19: 分库分表或 sharding 在 NopOrm 中如何配置？
Answer:
模型级：实体声明 `useShard` + `shardProp` 指定分片键；部署级：JSON 配置 `nop.orm.shard` 声明策略（docs-for-ai/02-core-guides/orm-sharding.md:3）。
配置项含 `algorithm`（mod/hash-mod/inline）、`shard-count: 16`、`table-pattern: "{table}_{shard}"`（表分片，物理表名加 _N 后缀）、`query-space-pattern: "ds_{shard}"`（库分片切换数据源）、`missing-shard-policy`（fail-fast 或 fanout）、`default-shard: "0"`、inline 算法的 `algorithm-expression`（XScript 表达式，变量 value/shardProp）与 `shard-names`（orm-sharding.md:15-36）。
读写路径共用同一 `IShardSelector` 扩展点，路由结果为 `ShardSelection(querySpace, shardName)`，库分片、表分片、库+表组合统一表达（orm-sharding.md:3）。
ToolCalls: 2
