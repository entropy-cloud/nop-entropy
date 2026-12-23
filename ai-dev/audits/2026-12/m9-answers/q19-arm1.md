Q19: 分库分表或 sharding 在 NopOrm 中如何配置？
Answer:
1. 模型级：orm entity 声明 `useShard="true"` + `shardProp`（分片键属性），schema 定义 `useShard [是否启用分库分表]`（nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/orm/entity.xdef:11,49）。
2. 部署级：JSON 配置键 `nop.orm.shard` 声明策略（算法/分片数/绑定实体/缺分片键策略），如 `{"strategies":{"order-mod":{"type":"hash-mod","shard-count":16,"table-pattern":"{table}_{shard}","query-space-pattern":"ds_{shard}","entities":["app.entity.NopOrder"]}},"default-strategy":"order-mod"}`（docs-for-ai/02-core-guides/orm-sharding.md:5-33）。
3. 路由结果为 ShardSelection(querySpace, shardName)：表分片=表名 `_N` 后缀，库分片=querySpace 切换（docs-for-ai/02-core-guides/orm-sharding.md:3）。
4. 内置算法：mod / hash-mod / range / interval / inline（XScript 表达式）（docs-for-ai/02-core-guides/orm-sharding.md:20-22）。
5. 缺分片值缺省 fail-fast；`missing-shard-policy: fanout`（需 `nop.orm.shard.fanout-enabled=true`）按分片全集展开执行；配置错误启动即抛 ERR_DAO_SHARD_CONFIG_INVALID（docs-for-ai/02-core-guides/orm-sharding.md:3,24,33）。
6. 读路径：EQL/QueryBean 编译时定位 shardProp 等值条件，执行期 GenSqlTransformer 改写表名并切 querySpace（docs-for-ai/02-core-guides/orm-sharding.md:46-48）。
ToolCalls: 5
