# nop-db-migration 方言与 DDL 渲染

**范围**：`IDialect` / `DialectFeatures` / `dialect.xml`、`DdlSqlCreator` 与 `ddl_*.xlib`、变更模型到 DDL 的渲染管线、零裸 JDBC 约束、多库验证
**状态**：active（目标架构）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。
> 模型语义见 [02-migration-model.md](02-migration-model.md)。

---

## 一、设计结论

1. **方言只有一个入口**：`IDialect`（由 `IJdbcTemplate.getDialectForQuerySpace(querySpace)` 提供）。渲染逻辑不得读取数据库产品名做分支。
2. **优先模板，其次能力位，最后才是名字**：能用 `ddl_{dialect}.xlib` 模板封装的语法差异，不新增 Java 分支；必须由引擎行为分流的差异，用 `DialectFeatures` 能力位；`getName()` 只允许出现在诊断信息和用户可见的 `dbms` 前置条件中。
3. **DDL 由 `DdlSqlCreator` 的 xlib 标签渲染**，迁移模块不手写 `StringBuilder` SQL。
4. **变更模型不伪造 `IEntityModel`**：在 nop-orm 引入最小的 DDL 输入模型，由 ORM 模型与迁移模型分别适配。
5. **不支持的能力响亮失败**：错误码携带方言名、能力名与变更 id；绝不生成“看起来能跑”的 SQL。
6. **零裸 JDBC 是可证明约束**：禁止导入与禁止调用点由自动化规则和测试持续证明。

## 二、方言访问契约

- 引擎持有 `IDialect`（来自 `MigrationContext`），不自行查找方言；调用方按 querySpace 或显式配置解析。
- 整轮迁移在 `ReadWriteHint.runWithPrimary` 内执行：方言解析、账本与元数据探测都走主库，禁止读写分离把迁移读取路由到副本。
- 允许使用的 `IDialect` 面：
  - 类型：`stdToNativeSqlType`、`getNativeType`
  - 标识符：`escapeSQLName`、`normalizeTableName`、`normalizeColumnName`、`getTableNameCase`、`getColumnNameCase`、`isReservedKeyword`
  - 字面量：`getStringLiteral`、`getBooleanValueLiteral`、`getDateLiteral`、`getTimeLiteral`、`getDateTimeLiteral`、`getTimestampLiteral`、`getValueLiteral`
  - 结构：`getDropTableSql`、序列方法、`getSelectFromDualSql`
  - 能力：`isSupport*` 方法、`getDialectModel().getFeatures()`
- 方言族名：仅诊断、过滤与允许的 H2 失败分类使用稳定名称归一（`DbTypeNames.currentDbType` / `isH2Dialect`）；不得改成各调用点的字符串分支。`sqlFile.dbTypeFilter` 按同一归一名称做大小写不敏感匹配，`sqlserver` 别名归一为 `mssql`；空白元素是配置错误，空或缺省过滤集合表示不限方言。
- 禁止使用的 `IDialect` 面：`jdbcGet*` / `jdbcSet*`（接收 `ResultSet` / `PreparedStatement`，属于 nop-dao 内部实现细节）。
- `dialect.xml` 通过 `x:extends` 组合；迁移引擎只读组合后的模型，不读单个 XML。

## 三、能力位模型

`DialectFeatures` 是 `dialect.xdef` 中 `<features>` 的生成物，字段是 `Boolean`，未配置归一为保守的 `false`。

**判定顺序**：

1. 语法差异能在 xlib 模板内封装 → 只改模板，不加能力位。
2. 引擎必须据此改变**行为**（是否开事务、是否允许某命令、采用哪条执行协议）→ 加能力位。
3. 只有诊断/报告需要产品名 → 用 `IDialect.getName()`。

迁移引擎已确定需要的能力位：

| 能力位 | 为什么必须由引擎分流 | 缺省 |
|---|---|---|
| `supportDdlTransaction` | 决定失败时是回滚事务还是进入检查点/补偿协议 | `false` |
| `alterColumnRequiresFullDefinition` | 整列定义改列 pre-check：true = 改 nullability/default 必须携带新类型，缺 newType 在计划阶段响亮失败（消费点 `AlterColumnHandler`，WI16 Phase 2 起取代名字前缀集合） | `false`（true 面：mysql 族 [文档]、oracle 族 [文档]、mssql [T3 实测 2026-12-25]；false 面：h2 族 [H2 实测]、postgres 族 [T3 实测 2026-12-25]/duckdb [文档]、db2/dm/es/tdengine [未实测，保守缺省——plan 2679 裁决为不翻转（无取证渠道），successor 归 WI22]） |
| `supportIfExists`（若模板无法封装） | 账本/守卫对象的引导建表与删除 | `false` |
| `supportAlterColumn` | 不支持时在计划阶段拒绝，而不是生成错误 DDL | 按模板可达性 |

其余差异（注释内联还是 `COMMENT ON`、自增形态、`ALTER COLUMN` 语法、索引删除是否带表名）优先由 `ddl_*.xlib` 模板封装；只有确实需要 Java 行为分支时才新增能力位。新增能力位必须同步 `dialect.xdef`、官方生成器重生成的 `_gen`、以及各 `dialect.xml` 的显式取值（不得依赖 null→false 的隐式默认来表达“支持”）。

**`supportDdlTransaction` 的取值纪律**：该能力位已在 `dialect.xdef` 的 `<features>` 声明，accessor 为 `IDialect.isSupportDdlTransaction()`（未配置/片段归一为 `false`，不存在 null→true）。语义严格限定为「该方言的 DDL 可以在显式事务中回滚」，不得复用已软弃用的 `supportTransaction`（后者是未接线的旧位，true 只表示“普通事务”）。`geo-support` / `window-expr-support` 是组合片段，不写该属性；其余每个可加载的方言文件（含 `default` 合并基线）都显式写值，不靠继承。当前取值以本档 §八取值表为准（`mssql` = `true`，其余全部生产方言为 `false`）：`mssql` 是唯一取得真库 DDL 回滚证据的方言（plan 2679 Phase 4 五判据全过）。H2 族的 DDL 是隐式提交的（事务内建表后 `rollback`，表仍存在），MySQL 族与 Oracle 族同理，因此这些方言永不为 `true`，也不得作为「DDL 失败零残留」的证据。翻转判据见 §八。

## 四、DDL 渲染管线

```mermaid
flowchart LR
    CH[DbChangeModel<br/>语义变更] --> MS[MigrationStatement<br/>Ddl / Eql / EscapeHatch]
    MS --> AD[DDL 输入适配<br/>table/column/index/key/view]
    AD --> DSC[DdlSqlCreator<br/>按方言选 ddl_xlib]
    DSC --> XT[ddl.xlib / ddl_{dialect}.xlib]
    XT --> SQL[方言 SQL 文本 + 参数]
    MS --> EQLC[EQL 编译]
    EQLC --> SQL
    SQL --> EX[IJdbcTemplate / IOrmTemplate]
```

### 4.1 语句表示

`IMigrationRenderer` 输出有序的 `MigrationStatement`，恰好六种：

- `DdlStatement`：身份（变更 id、迁移版本、changeset 序号、DDL 种类）+ 中性输入模型（逻辑表/列/索引等）+ 渲染后的 SQL 与有序参数。
- `EqlStatement`：EQL 编译后的方言 SQL 与绑定参数。生产者是 EQL 编译器，不是结构变更处理器。
- `DmlStatement`：已渲染的 DML SQL + 有序参数 + 变更 id + `unsafeLegacyWhere` 标记。`insert` / `update` / `delete` 是可执行的已渲染 DML：既不是 DDL，也不是已编译 EQL，更不是逃生舱。谓词来自 legacy SQL 文本时 `unsafeLegacyWhere=true`，受 `sql-escape-hatch` 策略约束。
- `EscapeHatchStatement`：`sql` / `customChange` 产生，带 `UNSAFE_SQL` 标记与来源；内联 `sql` 携带与预览共用的脚本解析结果与 strip 选项。
- `LoadDataStatement`：已校验源指纹和 mapping 的批量装载变更。
- `SqlFileStatement`：来自单个 `sqlFile` 的外部脚本单元；保存源资源路径、原始字节读一次得到的解析结果、单元序号/总数、是否不透明及 `UNSAFE_SQL` 来源。被过滤时为不使用该变更对象的零语句结果，不产生占位语句。

语句是纯数据：不含执行器、回调、连接或渲染器。它是预览与执行共用的唯一中间表示（A9）：`plan --sql`、`migrate --dry-run` 与真实执行看到的是同一组语句，执行期不得重新渲染。

预览对语句的消费方式：`plan --sql` 按执行顺序（版本顺序、changeset 顺序、语句顺序）逐条呈现渲染器返回的语句，SQL 文本与有序参数原样输出（不补/删终止符、不做参数替换、不改大小写或空白），参数以 JSON 数组编码；不另建渲染器、不复制 SQL。每个变更同时给出语句属性（guard 声明、逆摘要、风险标记、逃生舱来源/unsafe/multiStatement）与 `replayClass` / `atomicity` / `reversibility`；`customChange`（XPL）与 execution-only probe 没有语句模型，必须输出显式的不可预览标记，而不是省略。`sql` 逃生舱的每条语句（多语句 payload 按执行侧同一拆分逐条）都经过 §8.4 的共享边界校验，预览与执行得到同一类型化错误。

`DmlStatement` 单独存在的原因：数据变更既不能伪装成 DDL（它不是结构变更），也不能在 WI18 之前伪装成 `EqlStatement`（本基线没有 EQL 运行时）。把「已渲染 DML」显式建模，才能在保留现有字面量渲染行为的同时，让参数列表与 legacy 谓词风险成为可审阅的语句属性。

### 4.2 DDL 输入模型

`DdlSqlCreator` 现有 API 接收 `IEntityModel` / `IColumnModel`。迁移变更模型不应伪造完整 ORM 元数据（大量方法无关，空实现会制造脆弱契约）。设计是在 `nop-orm` 提供一个最小的 DDL 输入模型：

- 表：逻辑名、注释、列列表、主键、唯一键、外键、索引。
- 列：逻辑名、`StdSqlType`、precision/scale、nullable、类型化缺省值、自增、注释。
- 索引/键：名称、列顺序、唯一性。

`DdlSqlCreator` 增加面向该模型的入口；既有 `IEntityModel` 入口与迁移模型入口都适配到同一套 xlib 标签。这样“模型驱动建表”和“迁移建表”共享同一条方言模板链，而不是两套 DDL 生成器。

**确定性**：适配层必须定义全部集合的规范顺序——列按声明顺序（列顺序是建表语义），索引/唯一键/外键按逻辑名排序，索引列按声明顺序。渲染两次必须字节相等，并有测试门禁；否则“同一模型在不同机器得到同一计划”不成立。

**元数据契约（WI15 D3，lead 已裁定 2026-12-24）**：结构变更所需的全部列属性（nullable/default/precision/scale/comment/PK/自增）来自**声明面**——迁移变更模型自带（02 §4.1）或 `IEntityModel` 声明；最小输入模型是这些方面的唯一载体。运行期活库反推（`IJdbcTemplate.getTableMeta` → `IDataFieldMeta`，位于 `nop-kernel/nop-dataset`）的能力边界维持 WI11 结论：只有字段名/类型/计算列，**不可恢复方面（nullable/default/precision/scale/comment/PK）保持显式类型化不可用**，before-image 结构捕获不得伪造这些方面。本 WI 不扩展 nop-dao 元数据 API、不引入 `ISchemaMetaProvider`；diff SPI 与 `generate` 归 WI19 plan-first，届时以 `OrmDbDiffer` 为主要消费方重新核实能力缺口。最小输入模型落在 `io.nop.orm.ddl.model`（`DdlTableDef`/`DdlColumnDef`/`DdlUniqueKeyDef`/`DdlForeignKeyDef`/`DdlIndexDef`/`DdlViewDef`/`DdlSequenceDef`），是 nop-orm 内部的渲染输入契约（纯数据、非新 SPI），全部 `DdlSqlCreator` 公开入口收敛到「输入模型 → xlib 标签」单一形态，旧 `IEntityModel`/`IColumnModel` 签名保留为兼容重载（内部适配后委托）。

### 4.3 模板标签

`ddl.xlib` 已覆盖迁移的全部结构变更（WI15 plan 2677 Phase 2 落地，H2 实测执行）。T1 渲染金样矩阵（plan 2679 Phase 1，11 变更 × 15 方言 = 165 格点）已把全部方言输出冻结：`mysql`/`postgresql`/`mssql`/`oracle`（经 `gvenzl/oracle-free` 容器）在 T3 真库矩阵实测（`mssql` 的 DropIndex 模板据实测修正为 `drop index ... on ...`）；`h2gis`/`mysql5.7` 继承 `h2`/`mysql` 覆盖面；`duckdb`/`db2`/`dm`/`es`/`tdengine` 维持基础通用形态或类型化不支持，标 `[未实测]`：

- `CreateView` / `DropView`（视图体作为编译后的 SQL 文本参数传入；基础形态 `CREATE VIEW ... AS` / `DROP VIEW [IF EXISTS]`）
- `RenameTable`（基础模板类型化不支持；`ddl_h2.xlib` 实测覆盖，`ddl_h2gis.xlib` 经继承获得同一覆盖）
- `RenameColumn`（WI16 plan 2678 D4a：基础模板类型化不支持；`ddl_{mysql,mariadb,postgresql,oracle,h2,duckdb}.xlib` 逐文件覆盖真实语法，h2gis 继承 h2；`ddl_mysql5.7.xlib` 显式覆盖回类型化不支持，阻断经 mysql 继承静默翻转）
- `CreateSequence` / `DropSequence`（经 `IDialect` 序列方法渲染；`supportSequence=false` 的方言，如 mysql，类型化失败）
- `AddForeignKey` / `DropForeignKey`（基础形态 `ALTER TABLE ... ADD/DROP CONSTRAINT ... FOREIGN KEY ... REFERENCES ...`）
- `AddUniqueKey` / `DropUniqueKey`（已存在，与 `createTable` 内联唯一键共用同一 xlib 方言事实源，一致性金样 `testUniqueKeyInlineAndStandaloneConsistency`）

标签中的方言差异（例如 `ALTER TABLE ... RENAME COLUMN` vs `ALTER TABLE ... CHANGE COLUMN`）只在 `ddl_{dialect}.xlib` 中表达；基础 `ddl.xlib` 定义通用形态（`RenameTable`/`RenameColumn` 除外：无通用形态，最小实现即类型化不支持）。

**`RenameTable` 的最小实现与失败语义**：`DdlSqlCreator.renameTable(tableName, newTableName)` 是唯一入口。基础 `ddl.xlib` 没有可移植的改名语法，因此**抛类型化的“不支持”**（nop-dao `ERR_SQL_FEATURE_NOT_SUPPORTED`，`sqlText=renameTable`），绝不渲染猜测 SQL；已实测方言在 `ddl_{dialect}.xlib` 覆盖为真实语法（当前为 H2 的 `ALTER TABLE ... RENAME TO ...`）。调用方（迁移引擎/账本升级）把该模板错误翻译为 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`，携带 `dialect` 与 `capability=renameTable`；无覆盖方言不回落其他方言模板。其余方言的模板由 WI15 复用该最小实现补全。

**模板归属**：这些标签属于 `nop-orm` 的 DDL 模板库，不属于 `nop-db-migration`。迁移引擎是调用方，不是第二个模板所有者；否则 dbtool 与迁移会对同一方言给出不同 DDL。该决策触碰 `nop-orm` 受保护区域，实施前须走 plan-first。

## 五、类型、字面量与标识符

- **类型**：只用 `StdSqlType` + precision/scale，经 `stdToNativeSqlType` 映射；映射抛错即方言不支持，包装为迁移错误（带方言、类型、变更 id）。
- **缺省值**：迁移模型中的 `defaultValue` 是类型化值（字符串/数值/布尔/日期时间），渲染器按类型调用对应字面量方法。旧模型中的裸字符串缺省值只在 legacy 兼容档解析，并标记为可能方言相关。
- **标识符**：模型内永远是逻辑名（不带引号、不带 schema 前缀之外的修饰）；渲染时经 `escapeSQLName`。schema 名与表名分开建模，不做字符串拼接。
- **大小写**：由方言的 `getTableNameCase` / `getColumnNameCase` 与 `normalize*` 决定；迁移文件不写数据库大小写形式。
- **保留字**：`isReservedKeyword` 命中时由转义处理，不靠用户手工加引号。

**before-image 列的方言边界**：图像头部（状态、已捕获方面、原因）是普通 `VARCHAR`，图像内容是账本 ORM 模型声明的 `CLOB`；两者的列名与类型都由 `IEntityModel` 经 `DdlSqlCreator` 渲染，迁移模块不手写类型或 DDL。`IDialect` 不暴露 CLOB 上限，因此捕获把方言声明的单值最大字符载荷当作**已知的保守容量**判界；若数据库仍以 data-too-long 类错误拒绝写入，按 nop-dao 的**类型化错误码**（不是错误文本）映射为「未捕获」，绝不让 apply 失败。读取与投影边界见 [01-architecture-baseline.md](01-architecture-baseline.md) §6.1。

## 六、不支持的方言能力

当渲染器发现方言不支持某个变更所需的能力时：

- 抛出 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`，携带 `dialect`、`capability`、`changeId`、`migrationVersion`。
- `plan` 阶段即失败（不是执行到一半才失败）；同一迁移中后续变更不再渲染。
- 不回退到“另一个方言的 SQL 模板”，不忽略该变更，不静默跳过。
- 如果某变更在该方言上可被等价改写（例如用两条语句替代一条），改写规则必须写在 xlib 模板或显式的“能力降级表”中，并同样经过多库测试。

## 七、零裸 JDBC

### 7.1 禁止清单

在 `nop-persistence/nop-db-migration/src/main/java` 中：

- 禁止导入 `java.sql.*`、`javax.sql.*`（包括 `Connection`、`Statement`、`PreparedStatement`、`CallableStatement`、`ResultSet`、`DatabaseMetaData`、`DriverManager`、`DataSource`、`SQLException`、`Timestamp` 等）。驱动 `SQLException` 的 SQLState 类判定属于 JDBC 层职责：迁移模块调用 `nop-dao` 提供的只读分类门面，不在迁移模块直接捕获或反射该类型。
- 禁止调用 `IJdbcTemplate.runWithConnection(...)`（它把 `Connection` 交给回调）。
- 禁止调用 `IDialect.jdbcGet*` / `jdbcSet*`。
- 禁止 `new` 任何 JDBC 实现或使用 `DriverManager` / `DataSource`。
- 时间用 `java.time` / `CoreMetrics`；结果集读取用 `IDataRow`（`IJdbcTemplate.executeQuery` 的回调）。

### 7.2 允许的替代

| 需求 | 替代 |
|---|---|
| 执行 DDL/DML | `IJdbcTemplate.executeUpdate(SQL)` / `executeMultiSql` |
| 查询 | `IJdbcTemplate.executeQuery(SQL, callback)` + `IDataRow` |
| 表/列/索引/外键/视图/序列是否存在 | `IJdbcTemplate.exists*` |
| 事务 | `ITransactionTemplate.runInTransaction(...)` 或 `IJdbcTemplate.txn()` |
| 方言 | `IJdbcTemplate.getDialectForQuerySpace(...)` |
| 实体/ORM 语义 | `IOrmTemplate` / `IOrmSession` |
| 参数化 | `SQL.begin().sql(text, args...)` |
| 异常 | `NopException` + `ErrorCode` |

### 7.3 证明方式

1. **Checkstyle/静态规则**：模块级 `IllegalImport`（`java.sql`、`javax.sql`）与禁用调用点规则。
2. **源码扫描测试**：JUnit 测试定位模块 `src/main/java`，拒绝禁止清单中的类型名与调用名（覆盖全限定名与 lambda 参数，不依赖 import）。
3. **API 面审计**：迁移 SDK 只暴露允许的接口；`customChange` 的 XPL 上下文不注入 `Connection` / `DataSource`。
4. 三项都必须进入模块构建门禁；任一项失败即构建失败。

## 八、多库验证

| 层级 | 内容 | 门禁 |
|---|---|---|
| T1 渲染金样 | 每种变更 × 每个可加载方言：断言渲染出预期 SQL，或断言类型化的“不支持”错误；不允许空语句 | 每次构建，无需容器 |
| T2 能力一致性 | 枚举 `DialectFeatures` 与 `IDialect.isSupport*`，断言渲染器使用的每个能力都在方言模型中有显式取值 | 每次构建 |
| T3 真库集成 | H2 全路径（默认必跑面）；MySQL / PostgreSQL / Oracle（`gvenzl/oracle-free`）/ SQL Server 跑 migrate / rollback / validate / 能力位探针（并发 / 崩溃恢复归 WI22） | docker 门控：`@Tag("db-migration-docker")` + surefire 属性间接（`-Dnop.test.docker.groups=db-migration-docker -Dnop.test.docker.excluded-groups=`，见 nop-db-migration pom 与 CI job；默认构建排除该 tag） |
| T4 CI | T1/T2 必跑；T3 在 docker job（ubuntu-latest，≤30 分钟预算）跑并保留日志；docker job 的 surefire 计数断言保证 T3 实际执行数 > 0 | CI 配置（`.github/workflows/maven.yml`：`db-migration-multi-db-fast` / `db-migration-multi-db-real`） |

多库结论纪律：T3 未覆盖的方言，文档与 `info` 只能标 `[未实测]`，不得写成已支持。

**能力位验证**：`supportDdlTransaction` 在测试中允许显式覆盖。对每个候选方言分别运行 `true`（事务路径）与 `false`（检查点路径）；只有两条路径都通过、且 `true` 路径在失败注入下确实零残留，才允许在该方言的 `dialect.xml` 中置 `true`。运行期缺省始终 `false`。

**`supportDdlTransaction` 翻转判据（缺一不可）**：

1. T2 测试证明该方言文件有显式取值（不是继承或 null 缺省）。
2. 该方言的真库上，`true` 路径的失败注入证明零残留（变更效果与账本半行都不存在）。
3. 同一方言的 `false` 路径通过，且失败残留可检测（`RUNNING` / `DIRTY` 可读，不盲重放、不记成功）。
4. 本档的能力位取值表与多库验证矩阵同步更新。
5. 不得仅凭 H2 或其它隐式提交方言的能力位覆盖翻转。

隐式提交方言（H2 族、MySQL 族、Oracle 族）永远不满足判据 2，因此永远保持 `false`。H2 的 DDL 实测为隐式提交（事务内建表后 `rollback`，表仍存在），所以 H2 只能用于 `true` 路径的 **DML** 接线证据，不能用于 DDL 零残留证据。

**`supportDdlTransaction` 取值表**（生产方言；取值以 `dialect.xdef` 与各 `*.dialect.xml` 为准）：

| 方言 | 取值 | 证据 / 理由 |
|---|---|---|
| `h2`、`h2gis` | `false` | H2 的 DDL 隐式提交：**不可回滚**，永不翻转 |
| `mysql`、`mysql5.7`、`mariadb` | `false` | MySQL 族 DDL 隐式提交：**不可回滚**，永不翻转 |
| `oracle`、`oracle-reverse` | `false` | Oracle 族 DDL 隐式提交：**不可回滚**，永不翻转 |
| `mssql` | `true` | [T3 真库双路径实测 2026-12-25，plan 2679 Phase 4]：SQL Server DDL 在显式事务中可回滚（MS Learn）；mssql 2022 容器真库上两类失败注入（DDL 语句失败、账本结果写失败）零残留 + 检查点路径 DIRTY/RUNNING 可检测、不盲重放，五判据全过后翻转 |
| `postgresql`、`postgis`、`duckdb` | `false` | postgresql [T3 双路径实测 2026-12-25]：判据 2 未成立——true 路径上 createTable 守卫的存在性探针（`existsTable` 错误探测形态）在 REQUIRES_NEW unit 事务内 42P01 使 pg 事务 aborted，DDL 失败于注入点之前，零残留证据为空洞；翻转前置条件是存在性探针的事务安全化（successor）。postgis 无独立取证、duckdb 未进矩阵，维持 `[未实测]` |
| `db2`、`dm`、`es`、`tdengine` | `false` | 无 docker 矩阵安排，无取证渠道：裁决为不翻转 `[未实测]`（plan 2679 D6/D8）；翻转需后续真库证据渠道，successor 归 WI22 |
| `default` | `false` | 合并基线；子方言逐文件显式取值，不靠继承 |
| `geo-support`、`window-expr-support` | 不声明 | mixin 片段；写值会污染全部子方言 |

生产方言的 `true` 取值只属于取得真库双路径零残留证据的方言（当前仅 `mssql`，[T3 实测 2026-12-25]）。在未取得真库翻转前，`true` 路径的机制证据只在测试中通过显式能力位覆盖 + 可事务化的 DML 取得；隐式提交方言的 DDL 永远不能作为事务性证据。

**证据外延披露（多库结论纪律）**：本档全部 `[T3 实测]` 标注的取证容器均为公开社区镜像，与生产部署版存在证据外延差异——Oracle 经 `gvenzl/oracle-free`（社区免费版，非 Oracle 官方发行；版本系与 EE 特性、分区/Diagnostic Pack 等特性面与生产 Oracle 不一致），SQL Server 经 `mcr.microsoft.com/mssql/server:2022-latest` 容器镜像（与生产许可版在 Edition 特性面、版本升级上仍有差异）。因此 `[T3 实测]` ≠ 生产环境已验证：按实际部署版本评估特性面后才可外推结论；能力位取值变更仍须按五判据在生产可比渠道重新取证。

**真库验证交接**（方言翻转不在本档声明范围内）：

1. 翻转判据：见上，五条缺一不可。
2. H2 不可用证据：H2 DDL 隐式提交（`TestH2DdlTransactionProbe`），H2 永不 true。
3. 隐式提交方言清单：H2 族、MySQL 族、Oracle 族。
4. 两路径测试形态：true 路径用显式能力位覆盖 + DML；false 路径用 DDL 验证残留可检测、`DIRTY`/检查点、不盲重放。覆盖层只改 `supportDdlTransaction` 查询，其它方言能力与已废弃的 `supportTransaction` 取值不变。
5. 半提交验收：账本结果写失败、提交结果未知、误配 true 的 DDL 失败三种场景都不得得到 `SUCCEEDED`；误配 true 的 H2 DDL 失败留下文档化的 `RUNNING` 交恢复流程。

真库矩阵、两路径矩阵与翻转由 `ai-dev/backlog/nop-db-migration-v2-roadmap.md` 中的真库验证工作项承接。

## 九、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| `dialect.getName().toLowerCase()` 的族分支 | 无法表达能力差异，新增方言必须改 Java；`DdlSyntax` 这类 mini-dialect 是反面教材 |
| 在迁移模块里维护第二套 DDL 模板 | 与 dbtool/ORM 建表产生两份方言事实，必然漂移 |
| 让迁移变更模型实现完整 `IEntityModel` | 大量无关方法只能返回 null，契约脆弱且误导调用方 |
| 用 `dbTypeFilter` 绕开能力位 | 用户手写的数据库名分支不可测试、不可验证，等于把方言问题推给迁移作者 |
| 在引擎内直接使用 `Connection` / `ResultSet` | 绕过 nop-dao 的连接治理、异常翻译与方言感知；也是用户明确禁止的 |
| 未配置的能力位按“支持”处理 | null→true 会在不支持的真库上生成错误 SQL；必须保守 false 并响亮失败 |
| 让集合迭代顺序决定 DDL 输出 | `IEntityModel` 的索引/键集合没有稳定顺序；不规范化就无法复现计划与校验和 |
| 迁移读取走只读副本 | 陈旧账本会把“已应用”误判为“未应用”，守卫也会误判；必须强制主库 |
