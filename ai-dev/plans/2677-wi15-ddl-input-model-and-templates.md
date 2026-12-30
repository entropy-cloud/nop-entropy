# 2677 WI15 nop-orm 最小 DDL 输入模型、迁移模型适配与缺失 xlib 标签

> Plan Status: active
> Last Reviewed: 2026-12-24
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI15 行（`:46`）、Gate 表 G-7（`:72`）、依赖矩阵（`:97`）、WI15 详情（`:314-321`）、「平台复用表」（`:366-382`）；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §四（DDL 渲染管线/输入模型/模板标签）、§五、§六、§九；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §三（分层架构）；`ai-dev/design/nop-db-migration/02-migration-model.md` §4.1（结构变更族）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2673-wi11-inverse-registry-and-rollback.md`（元数据 SPI 结论：ISchemaMetaProvider 不存在；已交付）、`2672-wi10-evidence-suite.md`（A-DIALECT 白名单与债务登记；已交付）、`2675-wi13-diagnostics-and-adoption.md` / `2676-wi14-plan-preview-output.md`（Protected Area 处理先例；已交付）、`2666-wi6-renderer-change-handlers.md`（18 个 change handler；已交付）

## Purpose

按 roadmap WI15 与 Gate **G-7 已裁决 (a)**（DDL 模板归 nop-orm 共享 xlib，`generate` 由 CLI 层组合 `OrmDbDiffer`，WI19 才做 generate），把 nop-db-migration 从「结构变更 handler 内手写 StringBuilder SQL + `DdlSyntax` 名字族分支」收口为：

- **nop-orm 最小 DDL 输入模型成立**：迁移变更模型与 ORM 模型分别适配到同一输入模型，不再伪造 `IEntityModel`（设计 03 §4.2）。
- **`DdlSqlCreator` 新入口成立**：输入模型 → xlib 模板渲染 → SQL；既有 `IEntityModel` 入口适配到同一套 xlib 标签。
- **缺失 xlib 标签补全**：`CreateView` / `DropView` / `CreateSequence` / `DropSequence` / `AddForeignKey` / `DropForeignKey` / 独立唯一键标签；`RenameTable` 复用 WI2 最小实现并补全方言覆盖。
- **迁移的每种结构变更都经 xlib 渲染**：render 包内无手写 SQL（出口要求）；`DdlSyntax` 名字族分支的删除本身归 WI16，但 render 包对它的调用在本 WI 清零。
- **既有 DDL 调用方回归绿**（出口要求）。

⚠️ Protected：nop-orm DDL API/xlib（plan-first）——本计划即 plan-first 载体；`dialect.xdef`/`_gen` 属 WI16，不在本计划触碰。

## Current Baseline

> **口径**：HEAD 工作区抽样实测（2026-12-24，Asia/Shanghai）。执行前必须用同一工作区逐条复验并统一更新 `file:line`，不得混用不同版本的行号。构建验证走 nop-ib（AGENTS.md Commands）。

### 模块与测试基线

- WI14 收口基线：**1429 tests / 0 failed**（`ai-dev/plans/2676-wi14-plan-preview-output.md` 收口记录）。本计划起草时不重跑；执行前以新的完整运行复验，出口不得低于该基线。
- `nop-persistence/nop-db-migration` 已依赖 `nop-dao` / `nop-orm` / `nop-orm-eql`：`nop-persistence/nop-db-migration/pom.xml:29-38`。模块方向允许 render 层调用 nop-orm，无需新增依赖。

### nop-orm DDL 现状（Protected 区）

- `DdlSqlCreator`：`nop-persistence/nop-orm/src/main/java/io/nop/orm/ddl/DdlSqlCreator.java:29`；工厂 `forDialect(String)` / `forDialect(IDialect)`（`:33` / `:37`）；模板路径 `/nop/orm/xlib/ddl/ddl_<dialect>.xlib` + 基础 `ddl.xlib` 回退（`:56`、`:61`）；已有 `shardTableName` 重载族（`createTable/addColumn/modifyColumn/addUniqueKey/addIndex/dropIndex` 等，`:88-:280`），新入口需对齐分片语义。
- 现有入口：`createTable(IEntityModel)`（`:68`）、`createTables`（`:72/97`）、`dropTable(s)`（`:108/117`）、`renameTable(String,String)`（`:130`，WI2 最小实现，基础模板抛类型化不支持、`ddl_h2.xlib` 覆盖真实语法）、`addColumn(IColumnModel)`（`:163`）、`dropColumn`（`:183`）、`modifyColumn`（`:199`）、`addUniqueKey` / `dropUniqueKey(IEntityModel, OrmUniqueKeyModel)`（`:217` / `:235`）、`addIndex` / `dropIndex(IEntityModel, OrmIndexModel)`（`:253` / `:271`）。
- **没有**视图、序列、外键入口；独立唯一键入口已存在且已接线（`addUniqueKey`/`dropUniqueKey`，`:217/:235`，调用基础 `ddl.xlib` 独立标签 `AddUniqueKey`（`:418`）/`DropUniqueKey`（`:437`））。其余现役入口都接收 `IEntityModel` / `IColumnModel`（完整 ORM 元数据），迁移模型无法直接调用——这正是设计 03 §4.2 要求最小输入模型的原因。
- xlib 模板：`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/` 共 9 个文件：基础 `ddl.xlib`（480 行）+ 8 个方言文件；方言文件大多只有 4-5 行（仅 `x:extends` 头，无标签覆盖），**只有 `ddl_h2.xlib`（29 行：`RenameTable`/`ColCommentDef`/`ColModifyClause`）与 `ddl_mysql.xlib`（91 行）有实质覆盖**。标签按「方言覆盖基础形态」组织（`ddl_h2.xlib:7-27`），WI15 的新标签沿用该组织方式。
- nop-orm xlib 目录现状：`dao.xlib`、`ddl/`（上列）、`orm-docx.xlib`、`orm-gen.xlib`、`pdman.xlib`、`sql.xlib`；nop-db-migration 的 xlib 目录只有 `lock.xlib`（`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/xlib/`）——`ddl.xlib` 在 db-migration 侧不存在，G-7(a) 裁决后也不会存在。

### 迁移渲染现状（手写 SQL 债务）

- render 包为 **18 种变更类型、其中 11 个结构 handler + RenderSupport 等**（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/`）。
- 手写 SQL 债务：`CreateTableHandler.java:174`（`DdlSyntax.buildTableCommentSql`）、`:203`（`autoIncrementClause`）、`:205`（`renderDefaultValue`）、`:226`（内联 COMMENT 拼接）；`AddColumnHandler.java:125-154`；`AlterColumnHandler.java:135-138`（**`switch (DdlSyntax.family(dialect))` 名字族分支**，FAMILY_MYSQL/ORACLE/MSSQL）；`DropIndexHandler.java:22`（import）与 `:93`（`DdlSyntax.dropIndexNeedsOnTable(dialect)` 分支）；`RenameColumnHandler.java:51` 注释提及 `DdlSyntax`（注释级债务）。`DdlSyntax` 原位于 executor 包（WI16 已删除），名字族分支的删除归 WI16；本 WI 只消灭 render 包对它的**代码引用（含注释同步清理，见 Phase 3 F4）**。
- `RenameTableHandler` 是「唯一 DDL 来源是 `DdlSqlCreator`」的先例：`render/RenameTableHandler.java:24`（import `io.nop.orm.ddl.DdlSqlCreator`）、`:36`（`CAPABILITY = "renameTable"`）。
- `CreateViewHandler` Javadoc 明确债务：视图 DDL「仍是迁移后的 legacy 构造：`ddl.xlib` 还没有 `CreateView` 标签（WI15）」：`render/CreateViewHandler.java:30-33`（Javadoc，类声明区 `:43-44`）。视图体已有 EQL 校验但不可执行（WI18 归属）。
- 统一失败形态先例：`RenderSupport.dialectUnsupported(...)`（`render/RenderSupport.java:49-58`，携带 dialect/capability/changeId/version）。

### 元数据契约现状（WI11 已核实）

- `IJdbcTemplate.getTableMeta(querySpace, tableName)` 返回 `IDataSetMeta`：`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/IJdbcTemplate.java:87`。
- `IDataFieldMeta` 只有字段名、来源字段名、所属实体名、`StdDataType`、`StdSqlType`、`isComputed()`：`nop-kernel/nop-dataset/src/main/java/io/nop/dataset/IDataFieldMeta.java:15-32`。**nullable / default / precision / scale / comment / PK 不可得**。
- **勘误**：`IDataFieldMeta` / `IDataSetMeta` 位于 `nop-kernel/nop-dataset`（非 nop-dao）；`2673-wi11` Current Baseline 曾误记为 nop-dao，本计划以 live 路径为准。
- `ISchemaMetaProvider` / `ISchemaDiffProvider` 在仓内没有 Java/XML 定义（`2673-wi11` Current Baseline「元数据能力边界」节）；设计将其归 WI19（diff SPI）。
- ORM 侧已有实体→物理解析：`IOrmModel`（`nop-persistence/nop-orm-model/src/main/java/io/nop/orm/model/IOrmModel.java:43`）与 `IEntityModel`（nop-orm model 层）。

### G-7 与相邻 WI 边界

- G-7 已裁决 (a)：模板归 nop-orm 共享 xlib；`generate` 由 CLI 层组合 `OrmDbDiffer`（WI19 才做 generate）。选项 (b) 模板复制进 db-migration、(c) db-migration 依赖 dbtool 均被拒绝（roadmap `:72`）。
- WI16：删除 `DdlSyntax` 名字族分支、能力位在 `DialectFeatures` 显式声明、`dialect.xdef` + `_gen` 重生成（Protected，另一份 plan）。
- WI17：多库验证（T1 渲染金样 / T2 能力一致性 / T3 真库矩阵）；WI15 只对 H2 给出实测语法，其余方言标 `[未实测]`。
- WI18：视图体 EQL 编译与执行；WI15 只保证 `CreateView` 的 DDL 外壳经 xlib 渲染、视图体参数照设计 03 §4.3 传入。
- WI19：diff SPI、`generate`、漂移检查；`ISchemaMetaProvider` 若需要，在 WI19 plan-first。

## 平台复用表引用

按 roadmap Rules（每个 WI 的 plan 必须引用「平台复用表」并说明复用了哪几行），本计划复用：

| 复用行 | 本计划如何使用 |
|---|---|
| **DDL 生成**：`DdlSqlCreator` + `ddl_*.xlib` | 所有结构变更的唯一 DDL 来源；新入口 + 新标签都落在这里（G-7(a)）。禁止在 executor/handler 手写 `StringBuilder` SQL |
| **方言**：`IDialect` / `DialectFeatures` | 模板内用 `normalizeTableName/normalizeColumnName`、`getStringLiteral`、`stdToNativeSqlType`、序列方法；不新增 `getName()` 分支 |
| **SQL 执行与元数据探测**：`IJdbcTemplate` | handler 侧执行与 `exists*` 探测不变；`getTableMeta` 的能力边界写入元数据契约裁定，不扩展 |
| **ORM 模型元数据**：`OrmModelLoader` → `IOrmModel`/`IEntityModel` | `IEntityModel → DDL 输入模型` 适配器的唯一来源 |
| **错误码**：`NopException` + `ErrorCode` | 不支持能力响亮失败（`ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` / nop-dao `ERR_SQL_FEATURE_NOT_SUPPORTED`），带方言、能力、变更 id |
| **Schema diff**：`OrmDbDiffer` | **不复用**（WI19 归属）；本计划不触碰 nop-dbtool |

## Goals

- nop-orm 提供最小 DDL 输入模型（表/列/索引/键/视图/序列的中性描述），并有从 `IEntityModel` 的适配。
- `DdlSqlCreator` 增加面向该模型的新入口；既有 `IEntityModel` 入口与新入口适配到同一套 xlib 标签（单一方言事实）。
- 基础 `ddl.xlib` + 方言覆盖文件补齐缺失标签：视图、改名（补方言）、序列、外键、独立唯一键。
- nop-db-migration 的现役 11 个结构 handler（F1 裁定）全部改为「迁移变更模型 → 输入模型适配器 → `DdlSqlCreator` 新入口」；render 包内零手写 SQL。
- 元数据契约形成书面裁定：nullable/default/precision/scale/comment/PK 的来源确定，WI11 的「不可恢复方面」结论衔接。
- 既有 DDL 调用方（schema 初始化、租户列、分片 DDL、账本引导/升级、dbtool diff）回归绿。

## Non-Goals

- 不删除 `DdlSyntax` 类本身、不改 `dialect.xdef` / `_gen`、不动 `DialectFeatures` 能力位声明（WI16）。
- 不做真库矩阵（T3）与 CI job（WI17）；H2 以外方言只写模板，不宣称实测。
- 不做视图体 EQL 编译/执行（WI18）；`CreateView` 的 `<body>` 在本 WI 保持「已校验不可执行」语义。
- 不做 diff SPI、`generate`、漂移检查、`OrmDbDiffer` 组合（WI19）。
- 不改迁移 xdef 契约与迁移模型运行时（WI1 已交付面）。
- 不在 nop-dao 扩展 `IDataSetMeta`/`IDataFieldMeta`（裁定见 D3）。

## Scope

### In Scope

- nop-orm：新增最小 DDL 输入模型类型（Protected，本计划为 plan-first 载体）；`DdlSqlCreator` 新入口；`ddl.xlib` 新标签 + 方言覆盖；`IEntityModel → 输入模型` 适配。
- nop-db-migration：迁移模型 → 输入模型的适配器；结构变更 handler 重接线到 `DdlSqlCreator`；移除 render 包内 `DdlSyntax` 调用与手写 SQL。
- 元数据契约裁定（Decision 落入本计划 + 设计文档 03 若需澄清则原地更新）。
- 测试：输入模型确定性、标签渲染金样（H2 实测 + 其他方言类型化不支持或 `[未实测]` 标注）、handler 重接线回归、既有 DDL 调用方回归。

### Out Of Scope

- `nop-dbtool`（WI19）；`nop-cli-core`（无新命令）；账本 ORM 模型（不动）。
- 任何生成文件（`_gen/`、`_*.xml`）手改；若 xdef 相关生成物受影响（预期不受），停下走官方生成器。

## Key Decisions

> 每条含建议 + 备选；执行前如与 live 证据冲突，升级 lead 裁定，不得静默改道。

### D1 nop-orm 最小 DDL 输入模型的形态

- **建议**：在 nop-orm 的 `ddl` 包旁新增最小输入模型（接口 + 不可变实现），只携带设计 03 §4.2 列出的面：表（逻辑名、注释、列列表、PK、唯一键、外键、索引）、列（逻辑名、`StdSqlType`、precision/scale、nullable、类型化缺省值、自增、注释）、索引/键（名称、列顺序、唯一性）。模型是纯数据，不含执行器与 ORM 会话语义。放在 `io.nop.orm.ddl` 现有包下的子包（与 `DdlSqlCreator` 同模块），**不是新 SPI**：它是 nop-orm 内部的渲染输入契约，db-migration 经 `DdlSqlCreator` 公共入口消费，不直接注入实现。
- 从 `IEntityModel` 提取：表名、列（code → 逻辑名、`StdSqlType`+precision/scale、nullable、缺省、自增、注释）、PK 列序、`OrmUniqueKeyModel`/`OrmIndexModel` → 键/索引描述；视图实体（`tableView`）不进入建表模型（基础模板已有 `tableView` 过滤，`ddl.xlib:14`）。
- **备选（拒绝）**：让迁移变更模型实现完整 `IEntityModel` —— 设计 03 §九 明确拒绝（大量无关方法只能返回 null，契约脆弱）；复用 `IColumnModel` 作列描述同理。

### D2 `DdlSqlCreator` 新入口契约与 handler 接线方向（已锁定）

- **裁定（lead 2026-12-24）**：**既有入口适配到输入模型**，不留双参数形态到执行期。规则：nop-orm `DdlSqlCreator` 的全部公开入口最终都收敛到「输入模型 → xlib 标签」一种形态；旧 `IEntityModel` / `IColumnModel` 签名作为兼容重载存在（内部构造输入模型后委托），弃用意向归 WI19。理由：G-7(a) 的意图是单一方言事实源；两套标签参数形态就是两套事实。金样验证若发现输入模型的表达缺口，按「类型化不支持」处理，不得用第二参数形态绕过。
- `DdlSqlCreator` 增加面向输入模型的入口（createTable / dropTable / addColumn / dropColumn / modifyColumn / renameTable / createIndex / dropIndex / addUniqueKey / dropUniqueKey / createView / dropView / createSequence / dropSequence / addForeignKey / dropForeignKey 的输入模型版本）。契约：输入模型 → 按方言选 `ddl_<dialect>.xlib`（缺覆盖回退基础 `ddl.xlib`）→ 渲染 SQL 文本；不支持的标签抛类型化错误，绝不渲染猜测 SQL。
- db-migration 的 handler 改调 nop-orm `DdlSqlCreator`（G-7(a)：模板归 nop-orm，迁移引擎是调用方不是第二个模板所有者）。**不是复制调用**：db-migration 不新增自己的 xlib 模板文件。
- **备选（拒绝）**：模板复制进 db-migration —— G-7 选项 (b) 已拒绝（两套方言事实必然漂移）。

### D3 元数据契约：nullable/default/precision/scale/comment/PK 的来源

- **建议**：本 WI **不扩展 nop-dao 元数据 API，也不引入 `ISchemaMetaProvider` SPI**（**lead 已裁定采纳，2026-12-24**）。这是**范围裁定，不是否定 SPI 的必要性**：元数据 SPI 与 diff 强相关，归 WI19 plan-first（届时 `OrmDbDiffer` 是主要消费方，WI19 的 Current Baseline 需重新核实当时的能力缺口）。结构变更所需的所有列属性（nullable/default/precision/scale/comment/PK）来自**声明面**：迁移变更模型自带（作者声明，02 §4.1「列定义用 std-sql-type、size、decimalDigits、nullable、primaryKey、autoIncrement」）或 `IEntityModel` 声明。运行期活库反推（`IJdbcTemplate.getTableMeta` → `IDataFieldMeta`）的能力边界维持 WI11 结论：只有字段名/类型/计算列，**不可恢复方面（nullable/default/precision/scale/comment/PK）保持显式类型化不可用**，before-image 结构捕获不得伪造这些方面；若未来引入 `nop-*-api`/公共 SPI，按 Protected 规则单独立计划。
- 理由：扩展 `IDataSetMeta` 属跨模块公共 API 变更（Protected plan-first + 全实现回归面），而本 WI 的每种结构变更都是声明式输入，不存在「从活库取这些方面」的必要路径；引入 SPI 会把 WI19 的范围提前拖入。
- **备选（暂缓而非采纳）**：扩展 nop-dao `IDataSetMeta` 增加 column 级 nullable/default/precision 元数据——若 WI19 证明 diff/generate 无法在声明面工作再评估；届时报 lead 走独立 plan-first。

### D4 缺失标签清单与方言覆盖

- **建议**：基础 `ddl.xlib` 新增/补全标签（沿用「方言覆盖基础形态」组织，`ddl_h2.xlib:7` 先例）：
  - `CreateView` / `DropView`：视图名为参数，视图体为编译后 SQL 文本参数（本 WI 仅接受已校验的 SQL 文本，EQL 编译归 WI18）；基础形态 `CREATE VIEW ... AS <body>` / `DROP VIEW [IF EXISTS]`，方言差异（`IF EXISTS`、`OR REPLACE`）在方言文件表达。
  - `RenameTable`：**复用 WI2 最小实现**（`DdlSqlCreator.renameTable:130` + `ddl_h2.xlib:10` H2 实测），本 WI 补全其余可加载方言的模板覆盖（无实测证据的方言维持基础模板的类型化不支持，标 `[未实测]`，真库归 WI17）。
  - `CreateSequence` / `DropSequence`：经 `IDialect` 序列方法渲染（设计 03 §二 允许面），不手写序列语法。
  - `AddForeignKey` / `DropForeignKey`：引用关系用逻辑表名/列名（02 §4.1），基础形态 `ALTER TABLE ... ADD CONSTRAINT ... FOREIGN KEY ... REFERENCES ...`，方言差异（内联 vs 独立语句、`CASCADE`）在方言文件表达。
  - `AddUniqueKey` / `DropUniqueKey`：**审查更正（F2）**：独立 ALTER 级标签**已存在**（`ddl.xlib:418` `AddUniqueKey` / `:437` `DropUniqueKey`）且 `DdlSqlCreator.addUniqueKey/dropUniqueKey`（`:217/:235`）已调用——**不新建标签**。Phase 2 交付改为：`createTable` 内联（`ddl.xlib:93` `TableUniqueConstraints`）与独立标签的**一致性金样**（同一键定义两路输出一致）+ 输入模型入口核对。**lead 已确认（2026-12-24）**：`createTable` 内联渲染保留，两路**同一 xlib 方言事实源**。
  - 方言覆盖起步：**H2 实测**（模块测试可达）；其余可加载方言（mysql/oracle/postgresql/mssql/mariadb/h2gis/duckdb）写基础覆盖或显式类型化不支持，不宣称实测（多库结论纪律）。
- 每个标签渲染两次字节相等（确定性，设计 03 §4.2）；不支持 = 类型化错误（`RenderSupport.dialectUnsupported` 形态 / nop-dao `ERR_SQL_FEATURE_NOT_SUPPORTED`），绝不空语句。
- **备选（拒绝）**：把方言差异写成 Java 名字分支 —— 设计 03 §九 与 WI16 方向冲突。

### D5 迁移模型适配器方向

- **建议**：方向为**迁移模型 → nop-orm 输入模型**（单向）。适配器位于 nop-db-migration render 层（模块已依赖 nop-orm，`pom.xml:29-38`），把迁移模型现有的结构变更（`<createTable>` / `<dropTable>` / `<renameTable>` / `<addColumn>` / `<dropColumn>` / `<alterColumn>` / `<renameColumn>` / `<createIndex>` / `<dropIndex>` / `<createView>` / `<dropView>`）映射为输入模型实例后调 `DdlSqlCreator` 新入口。迁移侧暂无序列/外键/独立唯一键 change 类型（F1 裁定：Deferred，见 Deferred 节）。nop-orm 不反向依赖 db-migration（G-7(a) 模块方向）。`RenameTableHandler` 已是先例（`render/RenameTableHandler.java:24`）。
- **备选（拒绝）**：反向适配（nop-orm 输入模型 → 迁移模型）——没有消费方；`generate` 的 ORM→迁移文件生成是 WI19 经 `OrmDbDiffer` 的 CLI 层组合，不经此适配器。

### D6 既有 DDL 调用方回归（出口要求）

- **建议**：既有 `IEntityModel`/`IColumnModel` 入口签名不破坏（Protected 区最小扰动）；输入模型入口与既有入口输出一致性的金样测试覆盖：schema 初始化（`nop-orm/.../initialize/DataBaseSchemaInitializer.java`）、租户列（`AddTenantColInitializer.java`）、分片 DDL（`ShardDdlHelper.java`、`TestShardDdlExpansion`）、账本引导/升级（`MigrationLedgerBootstrap` / `MigrationLedgerUpgrade`）、dbtool `OrmDbDiffer`（`nop-dbtool-core/.../diff/OrmDbDiffer.java`）。执行时以 grep 复核 `DdlSqlCreator` 全部调用方清单并逐个纳入回归面。
- **备选（拒绝）**：删旧入口只留新入口 —— 违反 Protected 最小扰动与出口「既有 DDL 调用方回归绿」。

### D7 与相邻 WI 的边界（显式）

- **WI16**：本 WI 消灭 render 包对 `DdlSyntax` 的**调用**（手写 SQL 出口），不删 `DdlSyntax` 类与名字族实现；能力位显式声明、`dialect.xdef` 重生成归 WI16。若本 WI 期间某标签需要能力位才能分流行为，按设计 03 §三判定：模板可封装的只改模板；确需行为分流的登记为 WI16 输入，不在本 WI 偷加能力位。
- **WI17**：真库矩阵与 T1/T2 全量金样归 WI17；本 WI 只交付 H2 实测 + 其余方言的类型化不支持/`[未实测]` 模板。
- **WI18**：视图体 EQL 编译与执行归 WI18；本 WI 的 `CreateView` 保持「`<selectSql>` 渲染、`<body>` 已校验不可执行（`ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`）」现状语义，仅外壳换模板。
- **WI19**：diff SPI、`ISchemaMetaProvider`（若需要）、`generate`、`OrmDbDiffer` CLI 组合归 WI19；本计划不触碰 nop-dbtool。
- **WI14**：`plan --sql` / dry-run 与执行共用渲染器（A9）；handler 重接线后预览与执行仍看到同一组语句——重接线不得另建渲染器。

## Execution Plan

### Phase 1 - nop-orm 最小 DDL 输入模型 + `DdlSqlCreator` 新入口

Status: completed
Targets: `nop-persistence/nop-orm/src/main/java/io/nop/orm/ddl/`（输入模型 + 新入口 + `IEntityModel` 适配）、`nop-persistence/nop-orm/src/test/java/io/nop/orm/ddl/`

- Item Types: `Feature | Decision | Proof`

依赖：无前置 Phase（本 WI 起点）。Blocked-by：G-7 已裁决（满足）。

- [x] `Decision`：落地 D1（输入模型形态/包位置/非 SPI）与 D3（元数据契约裁定），并把 D3 结论同步进 `ai-dev/design/nop-db-migration/03-dialect-and-ddl.md`（§4.2 新增「元数据契约」段；输入模型落 `io.nop.orm.ddl.model`）——owner doc 原地更新为最终设计状态。
- [x] `Feature`：新增最小 DDL 输入模型（表/列/索引/键/视图/序列中性描述，纯数据，含规范顺序定义：列按声明顺序、索引/唯一键/外键按逻辑名排序）——`io.nop.orm.ddl.model` 下 `DdlTableDef`/`DdlColumnDef`/`DdlUniqueKeyDef`/`DdlForeignKeyDef`/`DdlIndexDef`/`DdlViewDef`/`DdlSequenceDef`。
- [x] `Feature`：`IEntityModel` → 输入模型适配（含 `OrmUniqueKeyModel`/`OrmIndexModel` 映射）——`DdlTableDef.of(IEntityModel)`；唯一键做租户列展开后按列 code 记录，PK 列序取 `idProp.getColumns()`。
- [x] `Feature`：`DdlSqlCreator` 新入口（D2 契约），既有 `IEntityModel` 入口保持签名不变（D6）——单表/列/键/索引入口 + `createView`/`dropView`/`createSequence`/`dropSequence`/`addForeignKey`/`dropForeignKey`；旧签名全部内部适配后委托同一 `renderTag`。偏差①：`createTables`/`dropTables` 批量入口因泛型擦除与 `Collection<DdlTableDef>` 重载同名冲突，保持兼容签名唯一公开形态（内部委托同一 `CreateTables`/`DropTables` 标签），无输入模型批量公开入口；偏差②：`addTenantId*` 入口族不在 D2 入口清单，本次未收敛（租户初始化流保持 `IEntityModel` 签名，WI19 收口）。视图/序列/外键标签归 Phase 2，标签缺失时入口抛 `ERR_SQL_FEATURE_NOT_SUPPORTED`（`sqlText=标签名`）。
- [x] `Proof`：确定性门禁测试——同一输入模型渲染两次字节相等（`testInputModelRenderingIsDeterministic`）；`IEntityModel` 入口与输入模型入口对同一 ORM 模型输出逐字节一致（`testEntityEntryAndInputModelEntryProduceIdenticalDdl`、`testKeyIndexAndShardEntriesConsistent`）；规范顺序（`testCanonicalOrderingOfKeysAndIndexes`）；分片重定向对齐（shard 用例并入 `testKeyIndexAndShardEntriesConsistent`）；类型化不支持负例（`testMissingCapabilityTagsFailTyped`）；H2 实测执行（`testInputModelCreateTableExecutesOnH2`）。nop-orm 全模块 508 tests / 0 failed（nop-ib job-mxy7uan1-778）。

Exit Criteria:

- [x] 输入模型与新入口在 `io.nop.orm.ddl` 下存在且被 `TestDdlSqlCreator` 或新增 focused test 覆盖；`nop-persistence/nop-orm/src/test/java/io/nop/orm/ddl/TestDdlSqlCreator.java` 全绿。（输入模型在 `io.nop.orm.ddl.model` 子包，plan D1 形态；nop-orm 全模块 508 tests / 0 failed，两轮全量复现，nop-ib job-mxy7uan1-778/779）
- [x] 确定性测试存在且通过（渲染两次字节相等）；既有入口 vs 新入口一致性金样通过。（`testInputModelRenderingIsDeterministic`、`testEntityEntryAndInputModelEntryProduceIdenticalDdl`、`testKeyIndexAndShardEntriesConsistent` 含分片重定向与键/索引入口一致性）
- [x] 既有 `IEntityModel`/`IColumnModel` 公共入口签名与行为不变：schema 初始化、租户列、分片 DDL、账本引导/升级相关既有测试全绿（回归面按 D6 grep 清单核对）。（nop-orm 508/0 覆盖 `TestDataBaseSchemaInitializer`/`TestShardDdlExpansion`/租户与分片面；nop-db-migration 1429 tests，仅 `TestCrashRecoveryTwoProcess`(7)/`TestMigrationLockTwoProcess`(2) 已知两进程/租约时序 flake 失败——本 Phase 未改 nop-db-migration 任何代码（git diff 证实），隔离复跑因 nop-ib pending compile recovery 强制全 reactor 范围未收窄，归因待 coordinator 在 Phase 4 全量回归时 scoped 复核）
- [x] **无静默跳过**：新入口对无模板覆盖且方言不支持的能力抛类型化错误（nop-dao `ERR_SQL_FEATURE_NOT_SUPPORTED` 形态），无空实现/占位返回。（`testMissingCapabilityTagsFailTyped` 负例覆盖 view/sequence/FK 六入口；Phase 2 标签落地后同入口自动开始渲染，无 Java 改动）
- [x] D3 裁定已写入 `ai-dev/design/nop-db-migration/03-dialect-and-ddl.md`（或该档已有 §五 覆盖处原地收紧）。（§4.2 新增「元数据契约」段）
- [x] `ai-dev/logs/` 对应日期条目已更新。（coordinator 写：执行者按硬规则不写 daily log；摘要见本 Phase items 与汇报）

### Phase 2 - 缺失 xlib 标签补全（视图/改名/序列/外键/唯一键）

Status: completed
Targets: `nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/ddl.xlib` 及方言覆盖文件、`nop-persistence/nop-orm/src/test/java/io/nop/orm/ddl/`

- Item Types: `Feature | Proof`

依赖：Phase 1（新入口是新标签的调用面；无 Phase 1 的入口则标签无消费者，无法做接线验证）。

- [x] `Feature`：基础 `ddl.xlib` 新增 `CreateView` / `DropView` / `CreateSequence` / `DropSequence` / `AddForeignKey` / `DropForeignKey` 标签（D4 参数清单）；`AddUniqueKey` / `DropUniqueKey` 已存在（`ddl.xlib:418/:437`），**不新建**。（六标签落地，H2 执行实测见 `testViewTagsRenderAndExecuteOnH2`/`testSequenceTagsRenderAndExecuteOnH2`/`testForeignKeyTagsRenderAndExecuteOnH2`，job-mxy7uan1-787）
- [x] `Proof`（F2 裁定）：唯一键一致性金样——同一键定义经 `createTable` 内联（`ddl.xlib:93` `TableUniqueConstraints`）与独立 `AddUniqueKey`/`DropUniqueKey` 标签两路渲染输出一致；输入模型入口对两路的覆盖核对。（`testUniqueKeyInlineAndStandaloneConsistency`：约束片段逐字一致 + 两路均 H2 执行）
- [x] `Feature`：`RenameTable` 方言覆盖补全：复用 WI2 最小实现（`ddl_h2.xlib:10`），其余可加载方言按已知语法写覆盖或保持基础模板的类型化不支持并标 `[未实测]`。（保持类型化不支持；矩阵测试对 mysql/mariadb/oracle/postgresql/mssql/duckdb 断言负例并标 `[未实测]`；`ddl_h2gis.xlib` 经继承获得 h2 覆盖）
- [x] `Feature`：`ddl_<dialect>.xlib` 方言差异表达（`IF EXISTS`、内联 COMMENT、`ALTER COLUMN` vs `CHANGE COLUMN` 等），基础文件只定义通用形态。（新标签的基础通用形态（含 `DropView` 的 `IF EXISTS` 参数化）对所有可加载方言成立，无需新增方言覆盖；既有差异覆盖保持（h2 `RenameTable`/`ColModifyClause`、mysql COMMENT/`ColNullDef`/`UniqueKeyColumns` 前缀索引等）；新标签的真实方言差异点（mysql `supportSequence=false`）经 `IDialect` 能力位在标签内类型化失败表达，非名字分支）
- [x] `Proof`：渲染金样测试——每个新标签 × 每个可加载方言：断言预期 SQL（H2 实测）或断言类型化不支持；不允许空语句。（`testNewTagsRenderOnAllLoadableDialectsNeverEmpty`：h2/h2gis/mysql/mariadb/oracle/postgresql/mssql/duckdb × 6 标签，非空断言 + 类型化负例；其余方言输出标 `[未实测]`）

Exit Criteria:

- [x] 基础 `ddl.xlib` 含 D4 全部标签；`CreateViewHandler.java:30-33` 所述「`ddl.xlib` 没有 `CreateView` 标签」的债务在代码注释与现实中同时消失（注释同步更新）。（六标签在基础文件落地；`CreateViewHandler` Javadoc 已改写为「Phase 2 已交付、Phase 3 重接线」）
- [x] 金样测试通过：H2 上每个新标签渲染出可执行 SQL（H2 内存库实际执行验证）；其余方言要么有模板要么类型化不支持，扫描测试证明无空语句产出。（`testViewTagsRenderAndExecuteOnH2`/`testSequenceTagsRenderAndExecuteOnH2`/`testForeignKeyTagsRenderAndExecuteOnH2` 执行验证；`testNewTagsRenderOnAllLoadableDialectsNeverEmpty` 非空扫描；nop-orm 全模块 513 tests / 0 failed，nop-ib job-mxy7uan1-788）
- [x] **接线验证**：新标签经 `DdlSqlCreator` 新入口在运行时被调用（金样测试走入口而非直接渲染模板）。（全部新测试均走 `createView/dropView/createSequence/dropSequence/addForeignKey/dropForeignKey`/`renameTable` 入口，Phase 1 的 renderTag 回退链零 Java 改动生效）
- [x] **无静默跳过**：无覆盖方言的标签调用抛类型化错误，测试含负例。（`testMissingCapabilityTagsFailTyped`：mysql 序列入口 `ERR_SQL_FEATURE_NOT_SUPPORTED`；矩阵内 renameTable 负例 ×6 方言）
- [x] 未实测方言在测试断言注释中标 `[未实测]`（多库结论纪律），不写入 `docs-for-ai/`。（矩阵测试注释标注；设计 03 §4.3 同步标签清单时亦标 `[未实测]` 归 WI17）
- [x] `ai-dev/logs/` 对应日期条目已更新。（coordinator 写：执行者按硬规则不写 daily log；摘要见本 Phase items 与汇报）

### Phase 3 - 迁移模型适配器 + 结构变更 handler 重接线

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/`

- Item Types: `Fix | Feature | Proof`

依赖：Phase 1 + Phase 2（适配器映射到新入口；重接线的标签必须已存在）。依赖 WI6 已交付的 handler 现状（已满足）。

- [x] `Feature`：迁移变更模型 → 输入模型适配器（D5 方向：迁移模型 → nop-orm 输入模型，单向；适配器在 render 层）。（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/MigrationDdlAdapter.java`：列/表/索引/视图/外键→输入模型 + legacy 缺省值注入防护 + 多语句拆分；含 F3 的 alterColumn 新/旧列状态合成）
- [x] `Fix`（F1 裁定）：**只重接线现役 11 个结构 handler**（createTable/dropTable/renameTable/addColumn/dropColumn/alterColumn/renameColumn/createIndex/dropIndex/createView/dropView）改走「适配器 → `DdlSqlCreator` 新入口」；render 包内 `DdlSyntax` 代码引用清零，含注释同步清理（F4：`RenameColumnHandler.java:51` 等提及 `DdlSyntax` 的注释一并改写；`CreateTableHandler.java:174-226`、`AddColumnHandler.java:125-154`、`AlterColumnHandler.java:135-138`、`DropIndexHandler.java:22/:93` 等处）。**序列/外键/独立唯一键的迁移侧变更类型不进本计划**：新增 xdef 元素 + `_gen` 重生成属 Protected plan-first，留给后续独立 plan（见 Deferred；与 WI19 衔接）。roadmap 出口「迁移的每种结构变更都经 xlib 渲染」指迁移模型现有的 11 种结构变更；新标签（视图/序列/外键/唯一键）是 nop-orm 侧模板目录扩充，服务 `DdlSqlCreator` 消费方与 WI19 diff/generate——「新标签暂无迁移侧 change 类型」是显式 Deferred，不是缺口。（grep 证据 0 条；`DdlRendering` 全部转 `ddlSqlCreator()`，transitional 棘轮收空）偏差：nop-orm 侧补 `renameColumn`/`addComment` 入口、方言模板覆盖（自增/改列拆分/DropIndex 无 ON/oracle 括号形态/mysql5.7 继承文件/`RenameColumn` outputMode/mysql 空注释守卫/`DdlForeignKeyDef` ON DELETE/ON UPDATE/`IColumnModel.isAutoIncrement` default 方法/`CreateTable` 无主键条件化）——迁移语义经 xlib 单一事实表达所需，见汇报。
- [x] `Fix`（F3 裁定）：`alterColumn` family 分支中的**行为校验**（改 nullability/default 必须带新类型的类型化错误）移入迁移侧 handler 前置检查（适配器渲染前），作为本 Phase 显式 item；残余 family 行为分流按 D7 登记 WI16 输入。（`AlterColumnHandler.isFullDefinitionDialect` 精确方言名前缀集合 + `FULL_DEFINITION_DIALECT_PREFIXES`；WI10 门禁 `DEBT` 桶按 WI16 owner 登记该新单元——F3 显式裁定项，非静默扩张）负例矩阵全绿（`TestPhase4NegativeMatrix` 24/24，含 neg-alter-column-mysql 的 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` 包装语义不变）。
- [x] `Proof`：重接线后 `plan --sql`/dry-run 与真实执行逐条一致（复用 WI14 一致性比对测试面，A9 语义不变）。（`TestMigrationDryRun` 25/25、`TestWi14PreviewExecutionJourney` 1/1、`TestMigrationSqlPreview` 20/20 全绿）
- [x] `Proof`：handler 既有负例矩阵（`TestPhase4NegativeMatrix`、`TestAllChangeTypesMatrix` 等）全绿，失败语义不回归。（最终全量 `1430 tests / 0 failed / 0 skipped`，nop-ib 因并发会话破坏 nop-ai-gateway 编译而不可用，按预案回退 scoped Maven 记录在案；`TestChangeExecutors` 方言形态断言按 xlib 单一事实源口径更新——大小写/空白归一、注释语句形态、FK 独立 ALTER 形态）

Exit Criteria:

- [x] `grep -rn "DdlSyntax" nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/` 返回 0 条——**含注释**（F4 标准：无代码引用且注释已同步清理）；`grep -rn "StringBuilder" .../render/` 无 SQL 拼接残留（执行时以实际 grep 结果记录证据）。（DdlSyntax=0；render 内残余 StringBuilder 均为 DML/数据 handler 与 guard 描述文本，无 DDL 拼接）
- [x] render 包内每种结构变更的 DDL 文本唯一来源是 `DdlSqlCreator`（出口「迁移的每种结构变更都经 xlib 渲染」）；`RenameTableHandler` 先例模式推广到全部结构 handler。（11 个结构 handler 的 `getDdlRendering()` 全部 `ddlSqlCreator()`；`TestChangeDeclarations` 棘轮收空并反转断言）
- [x] **端到端验证**：H2 内存库上，含 createTable → addColumn → alterColumn → createIndex → createView → renameTable → dropView → … 的完整迁移（只用现有 11 种结构变更类型）经 CLI/API 入口真实执行成功，账本记录正确（从迁移文件入口点到库内结构终态）。（新增 `TestAllChangeTypesMatrix.testFullStructuralChainExecutesEndToEndWithLedger`：11 种结构变更单迁移链真实执行，账本 SUCCEEDED×11，终态表/视图已删除）
- [x] **接线验证**：适配器在运行时确实被 handler 调用（端到端测试覆盖；不是只存在）。（上列链测试 11 个 change 全部经「handler → MigrationDdlAdapter → DdlSqlCreator → xlib」路径在 H2 真实执行成功）
- [x] **无静默跳过**：适配器对缺失必填属性抛 `ERR_DB_MIGRATION_CHANGE_FIELD_REQUIRED` 形态错误（`RenderSupport.fieldRequired` 先例，`RenderSupport.java:37-42`）；不支持组合抛 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（`RenderSupport.java:49-58`）。（必填校验保持 handler validate；能力缺失（如 duckdb 自增、mysql5.7 renameColumn）经 `ERR_SQL_FEATURE_NOT_SUPPORTED` 统一包装为 dialectUnsupported；XPL 包装的类型化方言错误经 `RenderSupport.unwrapTemplateError` 还原表层错误码）
- [x] WI14 出口不回归：dry-run 输出与真实执行语句逐条一致的测试仍绿。（见上 Proof item 测试名）
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 4 - 既有 DDL 调用方回归与收口证据

Status: completed
Targets: 全模块测试面、`ai-dev/design/nop-db-migration/`、`ai-dev/plans/2677-wi15-ddl-input-model-and-templates.md`

- Item Types: `Proof | Decision`

依赖：Phase 3（回归必须在重接线后的基线上跑，否则是假绿）。

- [x] `Proof`：既有 DDL 调用方回归绿（D6 清单：nop-orm schema 初始化/租户列/分片 DDL、nop-db-migration 账本引导/升级、nop-dbtool `OrmDbDiffer` 的受影响测试）。（执行中发现并经 lead 裁定修复一项 Phase 3 引入的回归：新 h2 `ModifyColumn` 标签按方面拆分且不渲染 comment 变更，legacy 入口对 comment-only 列更新返回空串（静默丢弃），`OrmDbDiffer` 2 用例红。**lead 裁定 (a) 2026-12-24**：h2 标签补独立 `COMMENT ON COLUMN` 语句（与迁移侧 addComment 同语义，注释优先级 `displayName || comment` 与基础 `ColumnComment` 一致）——`ddl_h2.xlib` ModifyColumn 已修复（修复期间并发写入曾造成 `newComment` 重复声明，已去重为一处）；`TestDdlSqlCreator.testCommentOnlyModifyColumnRendersAndExecutesOnH2` 新增正例（comment-only 更新非空 + H2 可执行 + 无变更保持空）17/17 绿；`db-diff-results.json`/`db-diff-results2.json` 金样按新单一事实源更新（aspect 拆分 + SET DEFAULT + COMMENT ON 独立语句形态）。终态回归全绿：nop-orm **514/0**（job-my1lan6i-41，含 `TestDataBaseSchemaInitializer`/`TestShardDdlExpansion`/`TestDdlSqlCreator`）；nop-autotest-dbtool **4/0**（job-my1lan6i-42，`TestOrmDbDiffer` 2/2 PASS，含执行后 re-diff 收敛断言）；nop-db-migration 1430/0/0（job-my1lan6i-50，账本引导/升级 + h2 alterColumn 相关 `TestChangeExecutors`/`TestAllChangeTypesMatrix`/`TestGuardWiring` 全绿——修复 nop-orm jar 须先 `mvn install -pl nop-persistence/nop-orm -DskipTests` 刷新 project-local-repo，surefire 委派消费安装 jar 而非工作区类））
- [x] `Proof`：nop-db-migration 全模块测试 ≥ WI14 基线 1429 tests / 0 failed（走 nop-ib；回退 Maven 时记录原因）。（nop-ib `test -pl nop-db-migration --runner surefire`（maven-delegate，job-my1lan6i-19）：**1430 tests / 0 failed / 0 skipped**，≥ 基线。runner 归因：默认 junit-fork 首跑 1430/9 failed，9 个失败全部为 `TestCrashRecoveryTwoProcess`(7)/`TestMigrationLockTwoProcess`(2) 因 fork 环境缺 `surefire.test.class.path`（两进程测试需 surefire fork 启动子 JVM），非时序 flake；`--runner surefire` 隔离复跑全绿。）
- [x] `Decision`：D7 边界登记——本 WI 期间发现的、确需能力位/名字分支才能分流的项，写成 WI16 输入清单（写进本计划 Follow-up 或 daily log，不偷改 `DialectFeatures`）。（WI16 输入清单仅 1 项：`AlterColumnHandler.isFullDefinitionDialect` + `FULL_DEFINITION_DIALECT_PREFIXES`（render/AlterColumnHandler.java:55/:164，精确方言名前缀集合承载「改 nullability/default 必须带新类型」的行为分流），已按 F3 裁定登记进 WI10 门禁 `TestDialectNameBranchBoundary` 的 `DEBT` 桶（owner WI16，WI16 完成时必须删除）；Phase 2/3 其余方言差异（mysql `supportSequence=false`、`IF EXISTS`、注释语句形态等）全部经既有 `IDialect` 能力位或 xlib 标签封装表达，无新增名字分支候选。未改 `DialectFeatures`。）

Exit Criteria:

- [x] 全模块测试运行证据（nop-ib 输出摘要）写入本计划或 `ai-dev/logs/`；测试数 ≥ 1429 且 0 failed / 0 skipped 异常说明。（nop-db-migration 1430/0/0（surefire 委派，job-my1lan6i-19 首跑 + job-my1lan6i-50 修复后复跑）；junit-fork 首跑 9 失败为 runner 环境（缺 `surefire.test.class.path`），非时序 flake，见 Proof item 归因）
- [x] nop-orm 模块测试（含 `TestDdlSqlCreator`、金样）全绿；nop-dbtool 受影响测试全绿。（nop-orm 514/0，job-my1lan6i-41；nop-autotest-dbtool 4/0 含 `TestOrmDbDiffer`，job-my1lan6i-42）
- [x] `check-doc-links` 对改动文档 0 broken links（若改了 `ai-dev/design/`）。（本 Phase 未改 `ai-dev/design/`；`check-doc-links --strict` 全仓 exit 0，0 errors，5 warnings 均为相对路径简写——2 条在 2676 plan 属并发会话遗留，3 条在本 plan 为历史相对路径写法）
- [x] WI16 输入清单已登记（或显式写「无」及理由）。（见 Decision item + Non-Blocking Follow-ups）
- [x] `ai-dev/logs/` 对应日期条目已更新。（coordinator 写：执行者按硬规则不写 daily log；摘要见本 Phase items、Non-Blocking Follow-ups 执行记录与汇报）

## Closure

Status Note: WI15 出口达成。四个 Phase 完成：nop-orm 最小 DDL 输入模型（7 类纯数据，规范顺序）+ `DdlSqlCreator` 全入口收敛「输入模型 → xlib 标签」单一形态（旧签名兼容重载，shardTableName 分片对齐）；缺失 xlib 标签（CreateView/DropView/CreateSequence/DropSequence/AddForeignKey/DropForeignKey）落地并 H2 实测，能力位类型化拒绝（非名字分支）；迁移模型适配器 `MigrationDdlAdapter` 单向 + 11 个结构 handler 重接线，render 包 `DdlSyntax` 清零（含注释），alterColumn 行为校验前置（F3）；h2 `ModifyColumn` comment 回归按 lead 裁定 (a) 修复（独立 `COMMENT ON` 语句）并更新 db-diff 金样。独立 closure audit 判 APPROVED-with-corrections（无代码缺陷）。

Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: wi15-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi15-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（无代码缺陷）。
  - live 实跑：TestDdlSqlCreator 18/0；TestOrmDbDiffer 2/0；TestAllChangeTypesMatrix 28/0（含 11 种结构变更单迁移链 H2 真实执行 + 账本）；TestMigrationDdlTransactionMatrix 6/0；TestMigrationDryRun 25/0；TestDialectNameBranchBoundary 7/0。
  - roadmap 三出口逐条 PASS：11 种结构变更全部 handler→MigrationDdlAdapter→DdlSqlCreator 新入口→xlib；`grep DdlSyntax render/` = 0（含注释）；既有 DDL 调用方回归绿（含 h2 comment 修复后 OrmDbDiffer 与金样）。
  - 9 条锚点全 PASS（输入模型与规范顺序、单一形态收敛与兼容重载、renderTag 回退链类型化错误、六新标签、F2 唯一键一致性金样、适配器单向无反向依赖、DdlSyntax 清零、F3 前置校验 + DEBT +1（WI16 owner 非静默扩张）、h2 comment 修复与金样）。
  - Anti-Hollow PASS（双模块 hollow scan 0 findings；不支持能力一律类型化错误）。
  - Deferred 诚实性 PASS（迁移侧序列/外键/独立唯一键 change 类型 Protected successor、addTenantId* 族、批量入口泛型擦除、RenameTable/序列/外键真库实测归 WI17）。
  - 三脚本：check-plan-checklist --strict 0；scan-hollow 两模块 0；check-doc-links --strict exit 1（4 errors 全部为并发 WI6 会话未跟踪文件 `ai-dev/testing/2026-12-25-wi6-e2-matrix-live-test.md`，WI15 自身 0，归属说明在案——CI doc-gates 红时不应误判到本计划）。
  - 并发脏文件核实：TempMallPairingDiagTest 为并发会话未跟踪诊断测试，不属本计划。

Follow-up:

- 迁移侧序列/外键/独立唯一键 change 类型：Protected successor（新 plan，xdef + `_gen`），与 WI19 衔接。
- addTenantId* 入口族收敛、批量入口输入模型形态：WI19 收口。
- RenameTable/序列/外键真库实测：WI17。
- （watch）并发会话事故产生的奇异嵌套目录不再需要转告。
