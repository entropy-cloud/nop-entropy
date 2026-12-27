# 2686 `--from-db` 反向发现的方面覆盖清单与入口形态定案

> Status: open
> Date: 2026-12-27
> Scope: nop-persistence/nop-dbtool/nop-dbtool-core `JdbcMetaDiscovery`（零改动消费）+ nop-runner/nop-cli-core `db-migration generate` 接线面
> Conclusion: （Phase 1 事实复核；结论供 plan 2686 D1/D2 引用，Phase 2 实现后收敛）

## Context

plan `ai-dev/plans/2686-generate-from-db-reverse-baseline.md` Phase 1：在写任何生产代码前，实测 `JdbcMetaDiscovery` 在 D2 开关组合（`includeRelations(false)/includeIndexes(true)/includeUniqueKeys(false)/ignoreUnknownType(false)`）下产出的 OrmModel 方面覆盖，钉死 H2 catalog/schemaPattern 取值，并复核 D1 入口形态与零 bare-JDBC 门禁对接线落点的约束。

实测载体：`nop-persistence/nop-dbtool/nop-dbtool-core/src/test/java/io/nop/dbtool/core/discovery/jdbc/TestW2686DiscoveryAspectCoverage.java`（test-scope，不影响生产面）。
复跑命令（仓根）：

```bash
~/nop-ib/bin/ib-run test --class nop-dbtool-core:TestW2686DiscoveryAspectCoverage --json
```

## Analysis

### 1. 发现保真度实测（H2，大写 DDL seed：2 表 + 1 无 PK 表 + 1 小写往返表 + 1 索引/唯一索引/注释 + 1 视图）

实测输出标记 `[2686-P1]`（surefire stdout）。结果：

实测运行：**run=2, failed=0**（全部断言通过）；完整记录见仓根 `_tmp/w2686-aspect-coverage.txt`（test 内 record() 先写模块相对 `_tmp/`，已归档至仓根）。

| 实测项 | 结果 |
|--------|------|
| schemaPattern=null | **39 张表**——INFORMATION_SCHEMA 系统表全部卷入（污染实测成立） |
| schemaPattern=PUBLIC | 4（2 表 + 1 视图 + 1 小写引号表；恰好等于用户对象数） |
| schemaPattern=NO_SUCH_SCHEMA | 0（空库判定口径可用：PUBLIC 表数=0） |
| VIEW 混入 | **成立**：`V_ORDER` 被收进，`tableView=true`，PUBLIC 钉死也挡不住 |
| 表名派生 | tableName=T_ORDER；entityName=TOrder（camelCase）；className=`app.TOrder`（缺省 packageName=app） |
| 列名→属性名 | ORDER_CODE→orderCode（`col.code` 保留原列名，`col.name` 为属性名） |
| 类型映射 | VARCHAR(raw CHARACTER VARYING)→stdSqlType VARCHAR precision=50；CLOB→CLOB；TIMESTAMP→TIMESTAMP；BIGINT/NUMERIC 正常。**`DECIMAL` 触发 `data-type-not-supported` 硬错**（H2 dialect native 映射只收 NUMERIC；`ignoreUnknownType=false` 下 getNativeType 直接抛 NopException，JdbcMetaDiscovery.java:343→SqlDataTypeMapping:74） |
| nullable→mandatory | NOT NULL→mandatory=true；可空列→false |
| 注释→displayName | COMMENT 进 displayName（'order master'/'biz code'），comment 字段恒 null（commentAsDisplayName=true 分支） |
| 索引 | IDX_ORDER_CODE（unique=false，列名转属性 orderCode）；**unique 索引 UDX_ORDER_AMT 在 includeUniqueKeys=false 下仍进 indexes（unique=true）**——不产生 uniqueKey 集合，无双写 churn |
| PK | 声明主键列 pk=true；**`dbPkName` 恒为 null**（PK_NAME 读取被注释，constraint 从未 set——方面清单披露点） |
| PK 缺失静默首列 PK | **成立**：NO_PK_T 首列 CODE 被静默置 pk=true（:412-414） |
| 保留短名 | **`ID`/`id` 被强制改名为 `id_`**（`colCodeToPropName` 对 PROP_ID 的保留字映射，StringHelper）——接管后目标模型若作者写 `id`，与发现面 `id_` 命名不一致，diff 以 tableName keyProp 对齐不受影响，但列名级往返需注意 |
| 小写标识符往返 | `"low_tab"` 表 key 归一为 **LOW_TAB**（dialect tableNameCase 大写），小写精确 key=null；列 `"code_col"`→CODE_COL 正常发现；**索引 `"idx_low"` 丢失**（归一后的 LOW_TAB 去 getIndexInfo 查不到实际名 low_tab 的索引）——引号小写 DDL 的索引在发现面不可恢复，实测记录在案 |

### 2. 方面覆盖清单（D2 开关组合口径）

| 方面 | available / not-available | 说明 |
|------|---------------------------|------|
| 表（TABLE） | available | `getTables` 收 TABLE+VIEW（JdbcMetaDiscovery.java:265-287） |
| 视图（VIEW） | 排除（Phase 2 需过滤或登记超界） | `tableView=true` 实测混入；2681 已知偏差：OrmModel 不携带视图清单，createView 走 EQL 体不可自动判定 |
| 列名→属性名 | available | `StringHelper.colCodeToPropName`（:332） |
| SQL 类型映射 | available | `dialect.getNativeType` + `StdSqlType.fromJdbcType` 兜底（:343-361）；`ignoreUnknownType=false` 下 OTHER 只 warn 不 fail |
| precision/scale | available | `isAllowPrecision/isAllowScale` 路径 |
| default value | available（带引号转义值注意点） | 代码注释 :337-339 |
| nullable→mandatory | available | `"No".equalsIgnoreCase(IS_NULLABLE)`（:376） |
| 注释（table/column） | available | `commentAsDisplayName=true` 时进 displayName，comment 字段为空 |
| 主键 | available + 静默点 | PK 缺失时强制首列为主键（:412-414）——接管语义静默点，文档须披露 |
| 关系/外键（FK→toOne） | 排除 | D2：`includeRelations(false)`；generate/diff 面不支持 FK（unsupported change） |
| 索引 | available | `discoverIndexes`（:551-573），主键索引被 `isPrimary` 剔除 |
| 唯一键 | not-available（初版排除）| D2：`includeUniqueKeys(false)`——uniqueKeys 名来自 H2 唯一索引派生名（`uniqueConstraintByIndexName` 剥 `_INDEX_$` 后缀，:653-663），与目标模型作者命名不可对齐 ⇒ DefaultSchemaDiffProvider:470-495 判 unsupported ⇒ generate 缺省 fail；同一唯一索引双写 indexes/uniqueKeys 造成 createIndex churn。P1 实测若证明名字可对齐再开并回记 |
| 自增列 | not-available（读取处被注释） | `IS_AUTOINCREMENT` 读取被注释（:330），generated 列走 insertable/updatable=false（:386-389） |
| 衍生命名（basePackageName/commentAsDisplayName） | available，纯文档性 | D3：`OrmModelDiffer.java:50-53` entitySelection 以 tableName 为 keyProp，className 只影响展示；逻辑命名需作者精修 |

### 3. H2 catalog/schemaPattern 钉死

- **定案：`discover(null, "PUBLIC", null)`**。实测 null→39 表（INFORMATION_SCHEMA 卷入）、PUBLIC→4（恰为用户对象）、NO_SUCH_SCHEMA→0。预期成立。
- 空库判定：PUBLIC schema 下表数 = 0（不含系统表）——以 PUBLIC 计数为准，不可用 null schemaPattern 计数。

### 4. 索引名大小写往返

- 大写 DDL 建表/索引（未加引号）：H2 存储为大写，`normalizeTableName/normalizeColName` 按 dialect 大小写 case 归一（DataBaseMeta.java:134-140）；`IDX_ORDER_CODE` 等大写索引名往返无损。
- 小写引号标识符实测（§1）：表/列名经 dialect case 归一后可比（LOW_TAB/CODE_COL），但**索引名不可恢复**（见上）。投影侧先例 `H2SchemaProjector.java:149`（indexName.toLowerCase()）与发现面大写归一对像：接管往返用例的 DDL 应统一未加引号大写，避开引号小写路径。
- 投影侧先例：`H2SchemaProjector.java:149` toLowerCase——漂移闭环比较前统一大小写，发现面实测确认往返一致性后即可复用。

### 5. D1 入口形态定案（CLI 配置习惯复核）

- 既有形态：CLI 不长第二套连接配置解析——`DbMigrationOptions.java:22-23`："the factory builds the context"，mixin 只把选项拷到 `MigrationEntryConfig`；`NopDbMigrationCommandFactory.java:44-62` 是唯一装配点（contextFactory/engine/template 全部来自 IoC container）；`MigrationContextFactory.java:126` `create(querySpace, IJdbcTemplate)`——连接面只经 `IJdbcTemplate` 进入 db-migration。
- **定案**：`generate` 的 `--from-db` 旧模型源也走 config/IoC 形态——CLI 侧从 container 解析 datasource（复用既有 datasource 配置键）获取连接，argv 面只允许**无敏感值**的 H2 URL 形态；**密码不得作为 CLI option**（shell history/`ps` 泄漏面）。发现接线落 CLI 侧（`CliDbMigrationGenerateCommand`），DataBaseMeta→OrmModel 消费在 CLI 完成，db-migration 模块零接触 java.sql/DataSource。

### 6. CLI 改动点清单（Phase 2 实施基准）

| 改动点 | 位置 | 内容 |
|--------|------|------|
| 1 | `CliDbMigrationGenerateCommand.java:69-71` | `--from-orm` 去 required；新增 `--from-db`（config 引用）与/或 `--from-db-url`（仅无敏感值 H2 URL）选项 |
| 2 | `CliDbMigrationGenerateCommand.java:123` | `generate()` 旧模型来源分支：`loadOrmModel` vs discovery 接线（`JdbcMetaDiscovery.forConnection(...).includeRelations(false).includeIndexes(true).includeUniqueKeys(false).discover(null,"PUBLIC",null).getOrmModel()`），空库类型化报错 |
| 3 | `CliDbMigrationGenerateCommand.java:91-94` + D5 | `--from-orm`+`--from-db` 互斥类型化校验（usage/exit 2 口径）；可复用 `DbMigrationErrors.java:1108 ERR_DB_MIGRATION_SCHEMA_DIFF_INPUT_INVALID` 或新增专用码 |
| 4 | `CliDbMigrationGenerateCommand.java:36-38,49` | javadoc "never connects to a database" 契约修订（Phase 3，lead 确认后） |
| 5 | `nop-runner/nop-cli-core/pom.xml:98` | dbtool-core 依赖已存在（WI19），零新依赖 |
| 6 | 测试面 | CLI 接管往返 + 互斥/空库负例（Phase 2 item） |

### 7. 门禁影响实测（item 4）

- 门禁本体：`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestZeroBareJdbcSourceScan.java`——扫描根 = **仅** `nop-persistence/nop-db-migration/src/main/java`（:30 `realSourceRoot()`、:33 模块定位、:43-46 `testWiringTargetsTheRealModuleSourceRoot` 断言路径）。`FORBIDDEN_TYPE_NAME` 正则含 `DataSource|Connection|ResultSet|DatabaseMetaData|SQLException` 等（:55-57）。
- 落点结论：接线落 **CLI 侧**（nop-cli-core）⇒ 门禁零触碰；若未来落 db-migration helper，则 `javax.sql.DataSource`/`java.sql.*` 标识符即红——已有 red-proof fixture（`src/test/resources/zero-jdbc-violation/`，`testViolationFixtureFailsGateWithExpectedRulesAndLines` 覆盖 `FORBIDDEN_TYPE_NAME:3` 规则+行号断言），无需另写临时样例（以最小成本读门禁代码 + 既有 fixture 覆盖为准）。

## Conclusion

- Phase 2 按 §5 定案与 §6 清单实施；方面覆盖按 §2 口径写入 owner doc（Phase 3）。
- 被否决方案：argv 传完整连接配置（含密码）——D1 泄漏面否决；db-migration helper 落点——FORBIDDEN_TYPE_NAME 含 DataSource 否决，定 CLI 侧。

## Open Questions

- [x] ~~唯一索引派生名是否可与作者命名对齐~~ 实测补记：unique 索引在 includeUniqueKeys=false 下仍以 unique=true 进入 indexes 集（无双写 uniqueKeys churn），D2 初版排除口径成立；命名对齐留待 Phase 2 往返实测。
- [ ] `--from-db` config 引用的具体键形态（datasource bean 名 vs querySpace 名）——Phase 2 与 lead 确认。

## References

- `ai-dev/plans/2686-generate-from-db-reverse-baseline.md`（D1-D5）
- `nop-persistence/nop-dbtool/nop-dbtool-core/src/main/java/io/nop/dbtool/core/discovery/jdbc/JdbcMetaDiscovery.java`
- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestZeroBareJdbcSourceScan.java`
- `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/DbMigrationOptions.java`
- `ai-dev/design/nop-db-migration/04-*`（generate 语法 §8.2，Phase 3 补记）
