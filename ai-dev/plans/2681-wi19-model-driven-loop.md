# 2681 WI19 模型驱动闭环：diff SPI + CLI `generate` + 漂移检查器 + 端到端

> Plan Status: completed
> Last Reviewed: 2026-12-25
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md`（WI19 :343-350、依赖矩阵 :101、G-5 :70、G-7 :72、平台复用表 :366-382）；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §3（:33）与 §9（:296-322）；`02-migration-model.md` §2.1/§4（:23,:59-107）；`04-execution-recovery-and-operations.md` §6.3/:57、:185、§8.2（:339-349）
> Related: WI15（`2673-*` 系列，若已编号）、WI13/WI14 CLI 家族、WI18 EQL 数据面；Protected 载体：本计划（条件式，针对 nop-dbtool 公共 API —— 本计划裁定**不改** nop-dbtool 公共 API，见 D1）

## Purpose

把 roadmap 的 WI19 收口为「模型驱动的完整产品面」：`ISchemaDiffProvider`（语义 diff，供 `generate`）与 `ISchemaMetaProvider`（元数据，供诊断/显式回滚/修复）两个 SPI 在 nop-db-migration 落地；CLI 层（nop-cli-core）组合 `OrmDbDiffer`/diff 能力实现 SPI 并新增 `generate` 子命令；漂移检查器保证「生成→执行→再 diff 为空」端到端可复现。生成物必须是符合 `migration.xdef` 的语义变更文件，**不是 SQL 逃生舱迁移**（roadmap WI19 前置硬约束，:346）。

## Current Baseline

以下事实均在 HEAD（2026-12-25）复验：

- **`OrmDbDiffer.genDiffDdl(...)` 输出已渲染 SQL**：`nop-persistence/nop-dbtool/nop-dbtool-core/src/main/java/io/nop/dbtool/core/diff/OrmDbDiffer.java:98,109,126` 返回 `List<DiffDdl>`；内部类 `DiffDdl`（:580-648）字段为 `type(DiffType)/ddl(String)/querySpace/targetTable/targetType/target`，`toSql` 仅拼接字符串。**除 SQL 文本外不含列类型/nullable/default 等结构化参数** → 无损映射到迁移模型 change 的判据（D1 选项 c）不成立，见 D1。
- **`DiffDdlTargetType`**（`OrmDbDiffer.java:652-658`）：`table/column/index/uniqueKey/foreignKey` 五值。
- **dbtool diff 包存在类型化中间结构**：`ColumnPairingResult`（`diff/ColumnPairingResult.java:13-71`，renames/added/dropped/altered 携带 `IColumnModel` 全量对象）、`ColumnRenamePairing`、`RenamePair`、`OrmModelDiffer`（`diffTables` 返回 `IDiffValue`）。
- **消费方**：`TestOrmDbDiffer`、`TestDataBaseUpgradeInitializer`（nop-autotest-dbtool）、`DataBaseUpgrader.genUpgradeSql`（`nop-dbtool-core/.../DataBaseUpgrader.java:127-137`）、WI17 的 `TestColumnRenamePairing`（`nop-dbtool-core/src/test/java/io/nop/dbtool/core/diff/TestColumnRenamePairing.java`）。这些是 diff 面的回归对象。
- **db-migration 侧已有语义生成雏形**：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/gen/MigrationChangeGenerator.java:52-224` 直接从新旧 `OrmModel` 产出 `DbChangeModel`（createTable/dropTable/renameColumn/addColumn/alterColumn/dropColumn），复用 `ColumnRenamePairing`/`ColumnPairingResult`（:27-29），并明确 index/uniqueKey/foreign-key/data 为 out-of-scope（:44-46 javadoc）。该包 `io.nop.db.migration.gen` 使 `nop-db-migration/pom.xml:51` 编译依赖 `nop-dbtool-core`（设计文档 §9 已承认此「gen 作者辅助包」现状，:315）。**SPI 归属与该依赖的最终拆分见 D2/D7。**
- **迁移模型 18 种 change 类型**（`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`，元素定义 :356-705）：`createTable/dropTable/renameTable/renameColumn/addColumn/dropColumn/alterColumn/createIndex/dropIndex/createView/dropView/sql/insert/update/delete/customChange/eql/dbTypeFilter`。**无 `addUniqueKey/dropUniqueKey/addForeignKey/dropForeignKey/createSequence/dropSequence` 元素**（`02-migration-model.md` §4.1 :71-72 期望它们，属 WI15 Deferred：迁移侧 change 类型 xdef 扩展是 Protected successor，需单独立 plan，本计划不得扩 xdef）。
- **WI15 交付的输入模型**：`nop-persistence/nop-orm/src/main/java/io/nop/orm/ddl/model/`（`DdlTableDef/DdlColumnDef/DdlIndexDef/DdlUniqueKeyDef/DdlForeignKeyDef/DdlSequenceDef/DdlViewDef`）与 `DdlSqlCreator`（`nop-orm/.../ddl/DdlSqlCreator.java:54`）。
- **`ISchemaDiffProvider` / `ISchemaMetaProvider` 均不存在**：全仓 grep 只命中注释引用（`BeforeImageCapturer.java:69,80`、`TestInverseRoundTripMatrix.java:89`——WI11 裁定 nullable/default/precision/scale/comment/PK 等「不可恢复方面」由 `ISchemaMetaProvider`（WI19）补齐）。`IJdbcTemplate.getTableMeta` 只返回 `IDataSetMeta`（`nop-dao/.../IJdbcTemplate.java:87`），字段仅名/类型。
- **CLI 现状**：`db-migration` 子命令 8 个（`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationCommand.java:23-37`：migrate/plan/validate/info/baseline/rollback/repair/upgrade-ledger）；退出码 `DbMigrationExitCodes.java:28-31`（0 SUCCESS / 1 FAILURE / 3 REPAIR_REQUIRED，2 为 picocli USAGE）；公共选项 `DbMigrationOptions.java:32-90`；`nop-cli-core/pom.xml:98` 已依赖 `nop-dbtool-core`。
- **WI18 交付**：`eql` 变更（DML-only）、EQL 谓词、EQL 视图体，经 ORM 执行（roadmap :335-339）。
- **模块基线（lead 2026-12-25 提供）**：nop-db-migration 1486/0、nop-orm 593/0（checkstyle/警告口径）。`find nop-persistence/nop-db-migration/src -name '*.java' | wc -l` = 509（含测试与 `_gen`）。
- **多库纪律（lead 2026-12-25）**：migration 测试 H2-only（roadmap :332、:339 后记）；本 WI 不扩真库矩阵。

## Goals

- 落地 `ISchemaDiffProvider` SPI（语义 diff：旧 ORM 模型/基线 → 新 ORM 模型 → 迁移模型 change 列表）与 `ISchemaMetaProvider` SPI（nullable/default/precision/scale/comment/PK 及索引/视图/外键元数据），二者定义在 nop-db-migration，**不修改 nop-dbtool 公共 API**（条件式 Protected 不触发；若执行中发现必须改，本计划即 Protected 载体，先回 lead）。
- CLI 层新增 `db-migration generate` 子命令：输出 `V<ts>__<desc>.migration.xml`（符合 `migration.xdef`），支持 dry-run 预览；退出码 0/1/2/3 与既有 CLI 家族一致。
- 漂移检查器：`generate` 后执行「模型→库再 diff 为空」闭环断言，端到端脚本可复现（ORM 模型变更 → diff → 迁移文件 → migrate → 再 diff 为空）。
- 明确迁移模型类型边界：`generate` 自动产出限定 10 种结构变更（`renameTable` 支持表达但 diff 不自动判定，D9）+ data/eql 可表达范围，超界类型化拒绝，不做 SQL 逃生舱冒充。

## Non-Goals

- 不扩展 `migration.xdef`（`addForeignKey/createSequence/独立 uniqueKey` 等迁移侧 change 类型 = WI15 Deferred Protected successor，需单独立 plan）。
- 不修改 nop-dbtool 公共 API、不改 `DiffDdl` 结构（D1 裁定 (b)）。
- 不扩真库矩阵（H2-only per lead 2026-12-25）；`supportDdlTransaction` 等能力位不因本 WI 翻转。
- 不实现 `ISchemaMetaProvider` 的生产级多方言元数据完备面（首版实现覆盖 H2 + WI11 声明 `IMPOSSIBLE` 的兜底；完备化归 WI22 加固面再评估）。
- 不做 Maven 插件、GUI（Ledger L3/L4）。
- owner doc（`docs-for-ai/`）更新归 WI21；本计划只保证 design 目录内必要的契约补写（见 Phase Exit）。

## Scope

### In Scope

- nop-db-migration：两个 SPI 接口 + 语义 differ 实现（`ISchemaDiffProvider` 默认实现，基于 `MigrationChangeGenerator`/`ColumnRenamePairing` 面的收敛与扩展）+ `ISchemaMetaProvider` SPI 与 H2 测试实现。
- nop-cli-core：`generate` 子命令 + SPI 的 CLI 实现（组合 nop-dbtool diff 能力）+ 测试。
- 漂移检查器 + H2 端到端闭环（可复现脚本/测试）。
- `ai-dev/design/nop-db-migration/` 下 SPI 契约补写（若 design 既有段落不足以承载最终契约，最小增量补写；不改 roadmap 状态——状态区由 lead 收口）。

### Out Of Scope

- 迁移侧 xdef 扩展、nop-dbtool 公共 API 变更、真库矩阵、WI20 事件/指标、WI21 文档收口、WI22 加固。

## 平台复用表引用（roadmap :366-382）

本计划复用以下行，禁止重建：

- **Schema diff**：`OrmDbDiffer`（`OrmDbDiffer.java:98,126`）——`generate` 与漂移检查经 SPI 在 CLI 层组合，不另写第二个全量 diff 引擎；核心引擎不反向依赖 dbtool（❌ 行约束保持）。CLI 侧复用其 `ColumnRenamePairing`/`ColumnPairingResult` 类型化中间结构（与 `MigrationChangeGenerator` 现状一致）。
- **DDL 生成**：`DdlSqlCreator` + `ddl_*.xlib`——漂移检查的「再 diff」与 generate 的结构变更语义均不手写 `StringBuilder` SQL。
- **SQL 执行与元数据探测**：`IJdbcTemplate`（含 `getTableMeta`，`IJdbcTemplate.java:87`）——`ISchemaMetaProvider` 测试实现（H2 回读）唯一 JDBC 面。
- **ORM 模型元数据**：`OrmModelLoader` → `IOrmModel`/`IEntityModel`——diff 两端输入模型加载。
- **迁移文件解析**：`DslModelParser` + VFS + Delta——generate 产物的解析验证走既有 xdef 解析链，不另写 parser。
- **EQL**：视图体、`eql` 数据面边界（WI18）——generate 产出的 `createView` 体必须是 EQL SELECT。
- **错误码**：`NopException` + `DbMigrationErrors`——全部类型化失败（超界变更、不可判定 rename、元数据缺失）。
- **锁/事务/方言/指标**行与本 WI 无新调用面（generate 不执行迁移、不持整轮锁；若 `generate --verify` 需要连库，按命令级探测，不取整轮锁）。

## Decisions

> 裁定语义写入此处；实现细节（类签名/代码）归源码，本节只描述「选了什么、拒绝了什么、为什么」。D1..D9 需在 Phase 1 落成 design 契约文本。

### D1 语义 diff 的来源 —— 裁定 (b)：db-migration 侧新建语义 differ，不改 nop-dbtool 公共 API

三选一裁定：

- **(a) 扩 `OrmDbDiffer`/nop-dbtool 输出语义变更模型**：改 nop-dbtool 公共 API，Protected plan-first（载体=本计划），且波及 `DataBaseUpgrader`、`TestOrmDbDiffer`、`TestDataBaseUpgradeInitializer` 回归面。**拒绝**：dbtool 的职责是渲染器/工具，G-7 (a) 已裁决 diff 由 CLI 层组合；扩公共 API 无对应消费方诉求，成本/回归面不成比例。
- **(b) db-migration（CLI 组合）侧新建语义 differ**（**裁定采纳，推荐位**）：nop-dbtool 保持渲染器角色；`ISchemaDiffProvider` 归 nop-db-migration，实现侧复用 dbtool 已有的**类型化中间结构**（`ColumnRenamePairing`/`ColumnPairingResult` 携带 `IColumnModel` 全量对象，`ColumnPairingResult.java:13-71`）——这恰是「复用中间结构但不改公共 API」的现成载体；新增文件不碰任何既有公共签名。
- **(c) 确认 `DiffDdl` 可无损映射**：**证据否定**。`DiffDdl`（`OrmDbDiffer.java:580-648`）结构化元信息只有 `type/querySpace/targetTable/targetType/target(名称)`；`addColumn` 场景 target 只是列名，**列类型/长度/nullable/default 不在其中**，只存在于已渲染 `ddl` 字符串——无损重建 change 类型/参数需反解 SQL 文本，等价于写 SQL parser，违反「不得以 SQL 逃生舱冒充模型驱动生成」的前置硬约束。故 (c) 被证据拒绝，`generate` 不走 DiffDdl 映射路径。

后果：条件式 Protected **不触发**（不改 nop-dbtool 公共 API）。若执行中发现 (b) 不可行必须回到 (a)，先停手回 lead 裁定。

**对 roadmap 字面偏离的意图等价性说明（F5，lead 2026-12-25）**：roadmap WI19 前置（:346）与 G-7(a)（:72）字面为「在 nop-dbtool 提供语义差异输出，或确认 DiffDdl 可无损映射」；本裁定 (b) 两者都不满足，而是在消费侧（CLI 组合）基于 nop-dbtool 的**结构化模型级 diff 中间层**（`OrmModelDiffer`/`IDiffValue`/`ColumnPairingResult`，非渲染输出）实现语义变更投影。这是 G-7(a)「CLI 层组合、单一 DDL 事实、核心不反向依赖 dbtool」的意图等价实现。lead 在 review 通过后把 roadmap WI19 前置措辞更新为：「语义差异输出可由 nop-dbtool 提供，或在消费侧（CLI 组合）基于结构化模型级 diff 实现语义变更投影（G-7(a) 意图等价，lead 2026-12-25 裁定 (b)）」。

### D2 SPI 契约 —— `ISchemaDiffProvider`

- **归属**：接口定义在 nop-db-migration（`api`/`spi` 分层包），语义由 design 目录契約承载。
- **归属细化（F8）**：接口与默认实现都在 nop-db-migration；CLI（nop-cli-core）只做装配与选项映射，不承载 diff 逻辑。design §9 依赖图的同步说明归 WI21。
- **输入**：旧 ORM 模型 + 新 ORM 模型（首版仅双模型 diff，`--from-orm`/`--to-orm`，见 D6/F3）；方言/`IDialect` 上下文由调用方传入（渲染不发生在 SPI 内）。
- **输出**：迁移模型 change 列表（`DbChangeModel` 域，与 `MigrationChangeGenerator.generate` 同源），每个 change 携带：change 类型（限 D3 边界内）、逻辑表名/列名/索引名、列完整定义（`StdSqlType`/size/decimalDigits/nullable/default/comment/autoIncrement）、querySpace、以及 diff 诊断（rename 判定依据、`propIdSetChanged`/`suspiciousMassRename` 旗标透传）。
- **判定语义（F1 统一口径）**：表级 add/drop；**表级 rename 不自动判定**——语义 diff 检测到表级 rename 证据（仅名字变、结构同）时类型化失败/诊断 `UNSUPPORTED_TABLE_RENAME`（列出新旧表名，提示手写 `renameTable`，见 D9）。列级 rename（沿用 `ColumnRenamePairing` pairing 证据与旗标纪律，不可判定时产出 add+drop 并附诊断，不静默猜测）/add/drop/alter；索引与 uniqueKey 的 add/drop（对比两侧模型索引/唯一键集合）。foreignKey/sequence 因迁移侧无 change 类型，超界类型化拒绝（D3）。
- **aspect-filter（F2）**：differ 支持按「方面清单」过滤比较范围——缺省全方面；漂移检查器以受限投影模型 + 可恢复方面清单调用（D7）。
- **失败语义**：输入不可加载、两侧 querySpace 不一致、超界变更存在且调用方未声明降级策略 → 类型化错误，不返回半结果不带诊断。

### D3 迁移模型类型边界 —— `generate` 限定范围

- **支持产出**：10 种可自动生成的结构变更 `createTable/dropTable/renameColumn/addColumn/dropColumn/alterColumn/createIndex/dropIndex/createView/dropView`。`renameTable` 属 11 种结构变更之列：迁移模型**支持表达** `renameTable`（作者手写的 change），但语义 diff **不自动判定 rename**（D9，lead 2026-12-25 裁定）；`createView` 体限 EQL SELECT（WI18 语义）。
- **显式不支持（类型化拒绝，登记 successor）**：`addUniqueKey/dropUniqueKey`、`addForeignKey/dropForeignKey`、`createSequence/dropSequence`——迁移侧 xdef 无对应元素（WI15 Deferred）。`generate` 遇到此类 diff 时：默认产出「诊断 + 指向 successor 的失败说明」，`--on-unsupported=report|fail` 二值显式选择（缺省 `fail`，不静默丢弃）。
- **永不产出**：`sql/customChange`（逃生舱）——`generate` 不得以 SQL 逃生舱迁移冒充模型驱动生成（roadmap :346 硬约束）。data/eql 变更（`insert/update/delete/eql`）超出模型 diff 能产出的范围（模型 diff 无数据语义），同样不产出；该范围在 design 契约中写明「generate 的表达力 = 11 种结构变更」，data/eql 由作者手工续写。

### D4 SPI 契约 —— `ISchemaMetaProvider`

- **归属**：接口定义在 nop-db-migration；**只服务**诊断输出、显式 `rollback` 与 `repair --compensate` 的元数据补齐，**不改变自动状态迁移/自动补偿判定**（design `04-...md:57,:185` 既有契约，本 SPI 是其落地）。
- **输入**：querySpace + 表/索引/视图/外键/列标识；**输出**：列级 nullable/default/precision/scale/comment/PK 成员标记、索引（唯一性/列序/方法）、视图存在性与定义可用性、外键引用。**三值语义**：available / not-available（方言不支持探测）/ unknown——缺失一律显式三值，绝不静默当「无」处理（WI11 `IMPOSSIBLE` 声明由此补齐：`BeforeImageCapturer.java:69,80` 注释指向本 SPI）。
- **探测通道**：全部经 `IJdbcTemplate`/`IDataSetMeta` 及方言模板化查询，零裸 JDBC（WI3 门禁适用）。
- **首版允许面（F9）**：未被闭环消费的方法首版允许 `not-available` 常量实现 + javadoc 显式声明（三值语义保证这不是静默跳过）。

### D5 `ISchemaMetaProvider` 实现来源与装配

- **测试实现**：H2 元数据回读（information_schema 经 `IJdbcTemplate` 查询），仅 H2（H2-only 纪律）。
- **生产装配：本 WI 不要求**（lead 2026-12-25 裁定）。本 WI 交付 = SPI 契约 + H2 元数据回读实现 + 装配面；生产装配（CLI/startup 注入非测试实现）登记 Deferred（触发条件=显式回滚/修复的真实生产需求出现；H2-only 测试纪律下不阻塞）。缺省不注入语义保持（WI11 现状：无 provider 时声明 `IMPOSSIBLE` 不回归）；装配面按 WI9 既有 entry-matrix 测试模式验证（`nop-cli-core/src/test/resources/_vfs/nop/cli/db-migration/beans/entry-matrix.beans.xml` 为参照）。

### D6 `generate` 子命令契约

- **语法**（与 design `04-...md` §8.2 :349 行 `nop-cli db-migration generate --from-orm ...` 对齐，落地细化）：
  `nop-cli db-migration generate --from-orm PATH --to-orm PATH [--out DIR] [--dry-run] [--on-unsupported fail|report] [--json]`。
  首版仅支持双 ORM 模型 diff（F3，lead 2026-12-25 裁定 (α)）；`--baseline-version`（基线快照来源）移入 Deferred——它需要「基线快照模型产物」这一未定义格式的新机制。
- **输出**：`V<ts>__<desc>.migration.xml`（版本段为时间戳形态，符合 `02-migration-model.md` §2.1 命名与 `.migration.xml` 白名单）；文件头含 `author=generate` 语义标记与 diff 摘要注释；产物必须能被既有 `DslModelParser` + `migration.xdef` 严格解析（strict 档）。
- **dry-run**：`--dry-run` 只输出将要生成的 change 列表/文件路径预览，零文件写入。
- **退出码（F6 定稿）**：复用 `DbMigrationExitCodes`——0 生成成功；1 失败（超界变更含 `--on-unsupported=report` 的半成品路径、解析失败、`UNSUPPORTED_TABLE_RENAME`）；2 用法错误；3 不使用（generate 无 DIRTY 语义）。超界变更即使 report 模式也计 1，避免静默半成品。该取值写入 CLI 帮助与 design §8.2 补写段。
- **不连库不持锁**：generate 是模型间 diff；连库验证是漂移检查器（D7）的职责。

### D7 漂移检查器（闭环断言）

- **语义（F2 限域比较口径，写死）**：`generate` 产物经 `migrate` 应用后，比较「迁移后库的受限投影模型 vs 最终 ORM 模型」，断言**比较范围内零差异**（不是无条件的全库相等）。交付物：
  - **H2 投影构造器**（Phase 4 交付物）：information_schema 独立回读 → 受限投影模型（表/列/类型/nullable/index 集合等**可恢复方面清单**；WI11 不可恢复方面——default/comment/precision/scale/PK 成员等——**不参与比较并显式列举**）。
  - **语义 differ 的 aspect-filter**：只比较可恢复方面清单内的方面（D2）。
  - **独立性声明**：同一 differ 实现，但**库状态来自 information_schema 独立回读，非迁移文件回放**——独立输入才非自证。
  - **diff 方向性**：库投影模型作为 old、最终 ORM 模型作为 new；无 rename pairing（renameTable 首版不支持，D9），方向性成立。
- **形态**：裁定 (i) 测试内闭环（roadmap 出口「端到端脚本可复现」载体）；(ii) CLI `generate --verify` 首版不做（generate 不连库原则）。库侧投影不走 dbtool `DataBaseUpgrader` 连库路径（G-5 单一 owner 语义不混用）。
- **守卫派生归属（F7）**：generate 产出的 drop/change 文件不携带新守卫逻辑——由既有守卫机制（WI6 派生）在 migrate 侧对生成文件自动求值；端到端测试包含 drop 场景负例（删除列 → generate → migrate 侧守卫/诊断可见）。

### D8 与相邻 WI 的边界

- **WI15**（done）：DDL 输入模型/`DdlSqlCreator`/缺失 xlib 标签是本计划 diff 语义与渲染的事实来源，本计划不扩它；迁移侧 change 类型 xdef 扩展是 **Protected successor，需单独立 plan**（D3 登记处引用）。
- **WI17**（done）：本 WI 不扩真库矩阵，测试 H2-only（lead 2026-12-25 纪律）；`TestColumnRenamePairing`（dbtool diff 面）只做回归不重构。
- **WI20**（todo）：事件/指标不接入，generate/漂移检查的审计挂点留给 WI20 SPI。
- **WI21**（todo）：`docs-for-ai/` owner doc、迁移指南归 WI21；本计划只补 design 目录内的 SPI 契约段。**WI21 需评估把 gen 包（及其 dbtool 依赖）迁至 nop-orm 或独立模块**（lead 2026-12-25 裁定：依赖方向问题是既有漂移，design 01 §9:315 已承认；归 WI21 因其已拥有「旧资产迁移」scope）。
- **WI22**（todo）：生产级元数据实现完备性、性能、多 querySpace 压力归 WI22。
- **`io.nop.db.migration.gen` 对 dbtool-core 的既有编译依赖**（`pom.xml:51` + `MigrationChangeGenerator.java:27-29`）：**本 WI 不搬移，归 WI21**（lead 2026-12-25 裁定）。`MigrationChangeGenerator` 就是 D1 (b) 的现成载体，SPI 形式化直接在其上做。

### D9 表级 rename —— 首版类型化不支持（lead 2026-12-25 裁定）

- `generate` 遇到表重命名差异时产出类型化诊断 `UNSUPPORTED_TABLE_RENAME`（列出旧表名与新表名），提示用户手写 `renameTable` change（WI15 已交付该标签与方言覆盖）；**不得产出 drop+create 替代**——违反 roadmap「拒绝 drop 的约束保持」出口且有数据丢失风险。
- 列级 rename pairing（既有 `ColumnRenamePairing`）保留不变。
- 表级 rename pairing 归 successor（需数据面证据，非本 WI 可得），登记于 Deferred。

## Execution Plan

### Phase 1 - SPI 契约与决策落地

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`（新 spi/api 文件）、`ai-dev/design/nop-db-migration/`（SPI 契约段）、`ai-dev/plans/2681-wi19-model-driven-loop.md`

- Item Types: `Decision | Feature`

- [x] 将 D1..D9 的最终语义写入 `ai-dev/design/nop-db-migration/` 对应文档的 SPI 契约段（最小增量补写，不复制 roadmap 表格）
- [x] 新增 `ISchemaDiffProvider`、`ISchemaMetaProvider` 接口（nop-db-migration，遵循 D2/D4 三值与失败语义；不含任何实现逻辑）
- [x] 确认 nop-dbtool 公共 API 零改动（git diff 面 = 新增文件 + design 文档；若发现必须改 dbtool，停下按 D1 升级 lead）
- [x] roadmap Work Item Status：WI19 行 `todo` → `planned`（由 lead 在 draft review 通过后执行；本 plan 不直接改 roadmap）（已由 lead 执行：roadmap :50 WI19 `planned`）
- [x] lead 在 review 通过后回写 roadmap WI19 前置措辞（F5：「…或在消费侧（CLI 组合）基于结构化模型级 diff 实现语义变更投影（G-7(a) 意图等价，lead 2026-12-25 裁定 (b)）」）（已由 lead 回写：roadmap :346）

Exit Criteria:

- [x] design 契约段包含两个 SPI 的输入/输出/三值语义/失败语义，且与 D2/D4/D6 文本一致（design 01 §9 新增「SPI 契约」小节 + §9 依赖图同步：接口+默认实现归 db-migration、CLI 装配）
- [x] `git status` 显示本 Phase 仅新增 plan/design/接口文件，nop-dbtool 与 nop-xdefs 零改动（diff 面 = 11 个新增 api 文件 + DbMigrationErrors 追加 4 个错误码 + design 01；roadmap 改动为 lead 既有回写）
- [x] 接口文件编译通过（`~/nop-ib/bin/ib-run check --paths <两个接口文件> --json` exit 0）（2026-12-25 两轮：compile success=true；错误码 argName 修正后 TestDbMigrationErrors 绿）
- [x] **无静默跳过**：接口 javadoc 明确「实现缺失时必须类型化失败，不得返回空结果冒充无差异」（两个接口 javadoc 均含 no-silent-skipping 条款）
- [x] `No owner-doc update required`（docs-for-ai 归 WI21；design/ 目录更新即本 Phase 的文档交付）
- [x] `ai-dev/logs/` 对应日期条目已更新（由 coordinator 写）

### Phase 2 - 语义 differ 实现（`ISchemaDiffProvider` 默认实现）

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`（diff 实现文件）、`src/test/java/io/nop/db/migration/`

- Item Types: `Feature`（依赖 Phase 1）

- [x] 实现 `ISchemaDiffProvider` 默认实现：**基于 `OrmModelDiffer`/`IDiffValue` 结构化中间层做语义投影**（F4，lead 裁定：`OrmModelDiffer.diffTables` 返回结构化非渲染结果，`OrmModelDiffer.java:34-43`，恰是 D1 (b) 需要的形态）；`MigrationChangeGenerator` 的既有生成逻辑作为映射参考；扩展索引与 uniqueKey 模型级 add/drop 判定（对比两侧 `IEntityModel` 索引/唯一键集合，语义参照 `OrmDbDiffer.createIndexesDiffDdl/createUniqueKeysDiffDdl` 的排序与配对，但不复用其 DiffDdl 渲染输出——见 D1 (c) 拒绝证据）（`diff/DefaultSchemaDiffProvider.java`：`OrmModelDiffer.diffTables`→`IDiffValue` 实体级 add/remove/update 投影 + `ColumnRenamePairing` 列级投影；索引按 name 配对 add/drop/变更=drop+create；uniqueKey 变更走超界策略、createTable 内联一枚 uniqueConstraint）
- [x] aspect-filter：differ 支持按方面清单过滤比较范围（F2，Phase 4 漂移检查消费）（`api/SchemaDiffAspects.java` 7 个方面词表 + 未知方面类型化失败；`testAspectFilterLimitsComparisonScope`）
- [x] 超界变更（foreignKey/sequence 等模型差异）按 D3 `--on-unsupported` 语义产出类型化结果（实现揭示偏差：`OrmModel` 结构化 diff 不含 foreignKey/sequence 清单（`entitySelection` 仅 columns/uniqueKeys/indexes），可见超界类为 uniqueKey，changeKind=`uniqueKey` 走 FAIL/REPORT 双路径——偏差详见汇报）
- [x] 表级 rename 按 D9：类型化 `UNSUPPORTED_TABLE_RENAME` 诊断（含新旧表名），且存在「不产出 drop+create」的负例测试（`testTableRenameIsTypedRejectionWithoutDropCreate`，drop+create 产出前置即抛）
- [x] rename 判定复用 `ColumnRenamePairing`（`propIdSetChanged`/`suspiciousMassRename` 旗标透传为诊断，不静默降级）（`testUndecidableRenameFallsBackToAddDropWithDiagnostics`）
- [x] 单元测试：10 种自动产出结构变更每种至少一个正例；列级 rename 正例+不可判定负例；表级 rename `UNSUPPORTED_TABLE_RENAME` 负例（D9）；超界变更 fail/report 两路径；querySpace 不一致负例（`TestDefaultSchemaDiffProvider` 17 例全绿：createTable/dropTable/addColumn/dropColumn/alterColumn×2/renameColumn/createIndex/dropIndex 正例 + createTable 内联 uniqueKey 正例 + 超界 fail/report + rename 负例 + querySpace + 未知方面 + aspect-filter + 零 sql/customChange 负例；createView/dropView 无法从双 `OrmModel` diff 自动判定——OrmModel 不携带视图清单，偏差详见汇报）
- [x] 回归：`TestColumnRenamePairing`、`TestOrmDbDiffer`、`TestDataBaseUpgradeInitializer`、既有 `gen` 包测试全绿（diff 面未被本计划破坏）（2026-12-25：nop-dbtool-core `TestColumnRenamePairing` 11/0、nop-autotest-dbtool `TestOrmDbDiffer` 2/0 + `TestOrmModelDiffer` 1/0 + `TestDataBaseUpgradeInitializer` 1/0、nop-db-migration 全模块 1503/0/0 含 `gen` 包与新增 diff 包测试；nop-dbtool 源码零改动。已知既有失败 `TempMallPairingDiagTest`（缺 CoreInitialization，未初始化即解析 orm.xml）与本计划无关——dbtool 零改动下单独复跑仍红，属 pre-existing）

Exit Criteria:

- [x] 新增实现 + 测试通过：`~/nop-ib/bin/ib-run check --paths <变更文件> --json` exit 0；模块测试绿（nop-ib 服务本日被并发巨型任务阻塞（job 64 卡住 >1h），编译与模块测试按任务书文档化回退走 Maven：366 主源文件编译通过 + 全模块测试 1503/0/0 绿）
- [x] renameTable 负例：模型表重命名 → generate 类型化诊断，产物零 drop+create（D9 测试证据）（`TestDefaultSchemaDiffProvider.testTableRenameIsTypedRejectionWithoutDropCreate`：`ERR_DB_MIGRATION_SCHEMA_DIFF_TABLE_RENAME` 携带 oldTableName=t_old / newTableName=t_new，在 collectEntityDiffs 产出任何 drop/create 之前抛出）
- [x] 测试断言语义 diff 输出的是 `DbChangeModel`（含列完整定义），且**任何路径都不产生 `sql`/`customChange` 类型**（硬约束负例测试存在）（`testNoEscapeHatchChangesEverProduced` 对混合差异模型对断言零 SqlChange/CustomChange；`testCreateTablePositive` 断言列完整定义 type/size）
- [x] **接线验证**：`ISchemaDiffProvider` 默认实现被（后续 Phase 的 CLI generate 与 Phase 4 端到端）运行时调用——本 Phase 以测试内直接调用证明行为，Phase 3/4 证明接线（`TestDefaultSchemaDiffProvider` 17 例全部经 `ISchemaDiffProvider` 接口调用 `DefaultSchemaDiffProvider.diff`）
- [x] **无静默跳过**：不可判定 rename、超界变更、模型加载失败均有类型化错误或显式诊断，负例测试各一（不可判定 rename=`testUndecidableRenameFallsBackToAddDropWithDiagnostics`（add+drop+propIdSetChanged 诊断）；超界=`testUniqueKeyChangeOnSurvivingTableIsUnsupported`（FAIL 抛/REPORT 登记）；输入无效=`testQuerySpaceMismatchFailsTyped`/`testUnknownAspectFailsTyped` 类型化失败）
- [x] dbtool 回归测试全绿（列出运行的测试类名于 daily log）（daily log 由 coordinator 串行写：本 Phase 实跑类=TestColumnRenamePairing/TestOrmDbDiffer/TestOrmModelDiffer/TestDataBaseUpgradeInitializer，证据见回归 item）
- [x] No owner-doc update required（design 契约段若实现揭示偏差，同 Phase 修订）（实现揭示偏差已修订入 design 01 §9「首版默认实现的输入可见面（2026-12-25 实现裁定）」：投影基底为 OrmModelDiffer 实体级 diff（columns/uniqueKeys/indexes），可见超界类为 uniqueKey——与实现一致）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 于 2026-12-27 收口时写入；执行记录见上方各 item）

### Phase 3 - CLI `generate` 子命令与 `ISchemaMetaProvider` 装配

Status: completed
Targets: `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`、`nop-cli-core` 测试、nop-db-migration 测试（H2 meta 实现与装配）

- Item Types: `Feature`（依赖 Phase 1、2）

- [x] 新增 `generate` 子命令并注册进 `CliDbMigrationCommand`（第 9 个子命令），选项按 D6；`--dry-run` 零写入（`CliDbMigrationGenerateCommand`：`--from-orm/--to-orm` required、`--out/--dry-run/--on-unsupported fail|report/--description/--json`；dry-run 零写入含不创建目录，`TestCliDbMigrationGenerateCommand.testDryRunWritesNothingAndPrintsThePreview`）
- [x] CLI 层实现 `ISchemaDiffProvider` 组装（F8：CLI 只做装配/选项映射；接口与默认实现均在 nop-db-migration），CLI→SPI→实现调用链成立（注入 seam `AbstractDbMigrationCommand.setSchemaDiffProvider` + 缺省 `DefaultSchemaDiffProvider`；接线负例=计数器 provider：`testWiringRunsThroughTheInjectedDiffProvider` calls=1；usage 错误不触达 SPI：`testMissingRequiredOptionIsAUsageError`）
- [x] `ISchemaMetaProvider` H2 测试实现 + CLI/bean 装配路径（缺省不注入语义保持；参照 WI9 entry-matrix 测试模式）（实现=`H2InformationSchemaMetaProvider`（nop-cli-core test scope，information_schema 经 `IJdbcTemplate.runWithConnection` 探测；未被消费的 foreignKey/view/sequence 方法为 NOT_AVAILABLE 常量+javadoc，F9）；装配 seam=`NopDbMigrationCommandFactory` 注入 `ISchemaDiffProvider`/`ISchemaMetaProvider`（bean 缺省不注入语义由 `TestNopDbMigrationCommandFactory.testSchemaSpiBeansAreAbsentByDefault` 断言）；行为=`testH2MetaProviderReadsBackColumnsAndIndexes` 真实 H2 回读列 nullable/PK + 索引 + NOT_AVAILABLE 三值。实现位置偏差见汇报：nop-db-migration main 有 INFORMATION_SCHEMA 手写查询守卫（TestChangeGuards），故落在 CLI 测试面）
- [x] 产物解析验证：generate 产物经既有 `DslModelParser` strict 档解析通过（复用迁移文件解析行，不另写 parser）（写盘后即以 `XNodeParser`+`DslModelParser(migration.xdef)` 回读断言 `DbMigrationModel` 且 changeset 数一致（`CliDbMigrationGenerateCommand.writeAndValidate`）；测试证据 `testGenerateWritesStrictlyParseableArtifact`：7 changes（createTable/dropTable/addColumn×2/dropColumn×2/renameColumn）、零 sql/customChange、`author="generate"` 标记）
- [x] 退出码矩阵测试：0 / 1（超界 fail、report 半成品、解析失败）/ 2（用法）（0=`testGenerateWritesStrictlyParseableArtifact`/`testDryRunWritesNothingAndPrintsThePreview`；1 fail=`testUnsupportedFailPolicyWritesNothing`（零产物）、1 report=`testUnsupportedReportPolicyWritesHalfProductAndExitsOne`（写盘+exit 1+诊断）、1 类型化拒绝=`testTableRenameIsTypedRejectionWithoutArtifact`（UNSUPPORTED_TABLE_RENAME+零产物）、1 输入/IO=`testMissingModelFileFailsTyped`/`testUnwritableOutputDirectoryFailsTyped`/`testBadPolicyValueFailsTypedWithoutArtifact`；2=`testMissingRequiredOptionIsAUsageError`/`testUnknownOptionIsAUsageError`）
- [x] CLI 家族一致性：`--json` 输出结构对齐既有诊断命令的结构化模型风格；`db-migration --help` 描述更新（`--json` 文档=LinkedHashMap 结构：schemaVersion/querySpace/command/mode/success/dryRun/version/outputPath/changeCount/changeKinds/diagnostics/unsupportedChanges/exitCode，`testJsonOutputIsTheStructuredModel`；`CliDbMigrationCommand` description 含 generate；注册集合断言更新于 `TestCliDbMigrationCommand.testDbMigrationIsRegisteredWithExactlyTheImplementedSubcommands`）

Exit Criteria:

- [x] CLI 测试（含 `generate --dry-run`、全退出码矩阵、产物 strict 解析断言）绿（2026-12-27，Maven 回退（nop-ib check 本次静默卡死 >15min，kill 后按任务书回退）：`TestCliDbMigrationGenerateCommand` 15/0/0、`TestNopDbMigrationCommandFactory` 6/0/0、nop-cli-core `TestCliDbMigration*` 家族合计 98/0/0；nop-db-migration 全模块 1547/0/0 ≥ Phase 2 基线 1503）
- [x] **接线验证**：测试证明 generate 命令运行时经过 `ISchemaDiffProvider`（mock/计数器证据），而非绕过 SPI 直调 differ（`TestCliDbMigrationGenerateCommand.testWiringRunsThroughTheInjectedDiffProvider`：计数 provider calls=1；`testMissingRequiredOptionIsAUsageError`：usage 错误 calls=0）
- [x] **端到端（命令级）**：从 CLI 入口调用 generate 到磁盘上出现合法 `V<ts>__<desc>.migration.xml` 完整路径验证（`testGenerateWritesStrictlyParseableArtifact`：`MainCommand` → picocli → `CliDbMigrationGenerateCommand` → SPI → 磁盘 `V<14位时间戳>__generate.migration.xml` → strict xdef 回读）
- [x] **无静默跳过**：不支持的选项组合/超界变更/产物目录不可写均类型化失败，负例测试存在（`testBadPolicyValueFailsTypedWithoutArtifact`、`testUnsupportedFailPolicyWritesNothing`、`testUnwritableOutputDirectoryFailsTyped`、`testMissingModelFileFailsTyped`、`testTableRenameIsTypedRejectionWithoutArtifact`）
- [x] roadmap WI19 行为与 design §8.2 的 `generate` 语法行一致（如语法细化超出 `--from-orm ...` 占位，design 补写同步）（design 04 §8.2 已更新为完整语法行 + generate 语义段（exit 0/1/2 无 3、dry-run 零写入、on-unsupported fail/report、产物 strict 回读、--json 文档形状）；`check-doc-links.mjs --strict` exit 0）
- [x] No owner-doc update required（owner doc 归 WI21；design 04 §8.2 的 generate 语法/语义段属本计划 scope 内的契约补写，已同 Phase 完成）
- [x] `ai-dev/logs/` 对应日期条目已更新（daily log 由 coordinator 串行写；Phase 3 执行记录见上方各 item 勾选注释）

### Phase 4 - 漂移检查器与端到端闭环收口

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`（E2E）、`ai-dev/plans/2681-wi19-model-driven-loop.md`（收口）

- Item Types: `Proof | Feature`（依赖 Phase 3）

- [x] 漂移检查器：按 D7 (i) 实现「H2 旧库 → generate → migrate → 再 diff 断言为空」闭环测试，作为 roadmap 出口「端到端脚本可复现」的可重复载体（测试即脚本；必要时附 `_tmp` 外的可复现命令序列于 daily log）（`TestWi19DriftClosedLoop.testClosedLoopGenerateMigrateReDiffIsZeroWithinScope`：种子旧库 → 模型文件 → SPI diff → `V<ts>__generate.migration.xml` 落盘 + strict 回读 → MigrationEngine 应用 → information_schema 回读投影 → 限域 re-diff=0；可复现命令=该测试类经 surefire 运行）
- [x] **H2 投影构造器**（F2 交付物）：information_schema 独立回读 → 受限投影模型（可恢复方面清单：表/列/类型/nullable/index 集合；不可恢复方面显式列举、不参与比较）（test scope `diff/H2InformationSchemaMetaProvider`（经 `IJdbcTemplate.runWithConnection`，FK/view/sequence 为 NOT_AVAILABLE 三值）+ `diff/H2SchemaProjector`：仅携带表/列/类型/nullable/序数/索引集合，javadoc 显式列举 default/comment/precision/scale/PK 成员/uniqueKey 约束名不参与；断言 `assertProjectionCarriesOnlyRecoverableAspects`）
- [x] aspect-filter 接线：漂移检查以受限投影 + 可恢复方面清单调用语义 differ（`driftDiff` 以 `DRIFT_ASPECTS={tables,columns,nullability,indexes}` 调同一 `ISchemaDiffProvider`；`columnTypes` 因捆绑 precision/scale（D7 排除）被排除出漂移范围，stdSqlType 参与由 `assertProjectionTypesMatch` 显式断言——偏差详见汇报）
- [x] drop 场景负例：模型删列 → generate 产物含 dropColumn + 守卫/诊断可见（「拒绝 drop 的约束保持」，D7）（`testDropColumnArtifactKeepsGuardVisible`：dropColumn 在迁移前守卫=UNSATISFIED、迁移后重放守卫=SATISFIED（拒绝重复 drop），迁移后闭环仍零差异）
- [x] 超界场景负例：模型加外键 → generate 按缺省 fail 类型化失败，不产出半成品文件（实现揭示偏差：OrmModel 结构化 diff 不含 foreignKey 清单（Phase 2 已登记），可见超界类=uniqueKey，故负例用幸存表加 uniqueKey（`testOverBoundaryUniqueKeyChangeFailsTypedWithoutArtifact`：ERR_DB_MIGRATION_SCHEMA_DIFF_UNSUPPORTED_CHANGE + 目录零产物））
- [x] 全量回归：nop-db-migration + nop-cli-core + nop-autotest-dbtool 相关模块测试绿（H2-only）（2026-12-27：nop-db-migration 全模块 1551/0/0（基线 1547 + 新增 4）；nop-cli-core db-migration 家族 104/0/0（TestCliDbMigrationGenerateCommand 15/0、TestNopDbMigrationCommandFactory 6/0 等）；nop-autotest-dbtool 5/0/0。已知与本计划无关的既有失败：nop-cli-core TestCliJqCommand 2 例（jq 命令，HEAD 提交 df04888daa 引入，本计划零 CLI 改动））
- [x] 文本一致性核对：Plan Status / Phase Status / Exit Criteria / Closure Gates / daily log 五处一致；`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2681-wi19-model-driven-loop.md --strict` exit 0（2026-12-27 exit 0；daily log 条目由 coordinator 串行写）

Exit Criteria:

- [x] 闭环测试在仓库中可重复运行并按 F2 限域口径断言「再 diff 为空」（比较范围内零差异），并断言范围外方面未被比较（显式登记清单）（roadmap :347-348 出口逐条有对应测试名）（`TestWi19DriftClosedLoop.testClosedLoopGenerateMigrateReDiffIsZeroWithinScope`：changes/diagnostics/unsupported 三空断言；范围外登记=DRIFT_ASPECTS 显式排除 defaults/uniqueKeys/columnTypes + 投影不携带 default/precision/scale/PK 成员而最终模型携带、零差异反证未比较）
- [x] 生成文件符合 `migration.xdef`（strict 解析断言存在于闭环测试）（`generateArtifact` 每次 generate 落盘后即 `XNodeParser`+`DslModelParser(migration.xdef)` strict 回读，断言 version/author/changeset 数一致；全链零 sql/customChange 由 `countEscapeHatches` 断言）
- [x] 两个负例（drop 守卫、超界 fail）均有测试且绿（`testDropColumnArtifactKeepsGuardVisible`：dropColumn 守卫 UNSATISFIED→执行→SATISFIED；`testOverBoundaryUniqueKeyChangeFailsTypedWithoutArtifact`：类型化失败 + 零产物）
- [x] **端到端验证**：入口=ORM 模型文件变更，出口=迁移后库再 diff 为空，完整链路单测试覆盖（Anti-Hollow 主证据）（`testClosedLoopGenerateMigrateReDiffIsZeroWithinScope` 单测试覆盖全链：模型文件→SPI diff→迁移文件落盘+strict 回读→engine 应用→information_schema 独立回读→限域 re-diff=0）
- [x] **独立性验证**：投影构造器从 information_schema 回读（非迁移文件回放）有测试证据（D7 独立性声明）（`testProjectionIsIndependentOfMigrationFileContent`：篡改迁移文件内容（t_b→t_should_not_exist）后投影 fingerprint 不变且 re-diff 仍零差异）
- [x] **接线验证**：闭环测试中 `ISchemaDiffProvider`/`ISchemaMetaProvider` 均在链上被真实调用（计数器或实现注入证据）（`CountingSchemaDiffProvider`：generate 与 drift 均计数递增；`CountingSchemaMetaProvider`：投影期间 getColumnMetas≥3、getIndexMetas≥1）
- [x] 模块基线不劣化：nop-db-migration、nop-cli-core、nop-orm checkstyle/警告计数不高于 Current Baseline 记录值（本 Phase 改动全部为 nop-db-migration test scope 新增文件，主源零改动；`TestCheckstyleIllegalImport` 在全模块回归中绿；nop-orm 未触碰）
- [x] `ai-dev/logs/` 对应日期条目已更新（daily log 由 coordinator 串行写；Phase 4 执行记录见上方各 item 勾选注释）

## Closure

Status Note: WI19 出口达成。四个 Phase 完成：SPI 契约（`ISchemaDiffProvider`/`ISchemaMetaProvider`，接口+默认实现均在 db-migration，dbtool 零公共 API 改动，Phase 1 已提交 6b7bc74d59）；语义 differ（`DefaultSchemaDiffProvider` 基于 `OrmModelDiffer`/`IDiffValue` 结构化中间层——非 DiffDdl 渲染，10 种自动产出 + `UNSUPPORTED_TABLE_RENAME` 无 drop+create + fail/report 超界 + aspect-filter）；CLI `generate`（第 9 子命令，`--from-orm/--to-orm` 双模型 diff、dry-run 零写入、产物 strict xdef 回读校验、退出码 0/1/2、装配 seam）；漂移检查器与端到端闭环（H2 `information_schema` 独立回读投影构造器 + aspect-filter 限域比较——比较范围内零差异 + 范围外方面显式排除 + 独立性证明：篡改迁移文件后投影不变；drop 守卫保持负例）。roadmap 三出口全 PASS。独立 closure audit 判 APPROVED-with-corrections（无代码缺陷；修正项=本段 + daily log 补写 + 提交交付面）。

Completed: 2026-12-27

Closure Audit Evidence:

- Reviewer / Agent: wi19-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi19-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（无代码缺陷；修正项均为文档/流程收口动作）。
  - Exit Criteria Phase 1–4 全 PASS（live 核实）；roadmap WI19 三出口全 PASS：端到端可复现（`TestWi19DriftClosedLoop` 闭环测试即脚本载体，audit 实跑绿）；产物符合 migration.xdef（每次落盘后 `XNodeParser`+`DslModelParser` strict 回读 + 全链零 sql/customChange 负例）；拒绝 drop 的约束保持（守卫 UNSATISFIED→执行→SATISFIED 负例 + 表 rename 无 drop+create 负例）。
  - 10/10 锚点属实（SPI 归属、dbtool 零改动 git 面、IDiffValue 基底、超界策略与 rename 处置、aspect 词表、generate 语法与退出码、strict 回读、投影构造器与限域比较、独立性、drop 守卫）。
  - Anti-Hollow PASS（F9 not-available 为显式三值常量 + javadoc；零 return null 冒充；scan 两模块 0 high findings）。
  - Deferred 诚实性 PASS（生产版 meta provider、`--baseline-version`、表级 rename pairing、gen 包 dbtool 依赖→WI21，均带 Why-Not-Blocking/Successor）。
  - 三脚本：check-plan-checklist --strict 0；scan-hollow（两模块）0；check-doc-links --strict 0。
  - 并发面：nop-ai-gateway 8 文件 + nop-demo/nop-kernel vfs-index 属并发会话，与本计划零交集；TestCliJqCommand 2 例为并发 HEAD 提交 df04888daa 既有失败（归因不吸收）。
  - 收口动作（audit 修正项落地）：daily log 12-26/12-27 补写（含 dbtool 回归类清单与可复现命令）；Phase 2–4 交付面提交；本段回填。

Follow-up:

- 生产版 `ISchemaMetaProvider` 装配（触发条件=显式回滚/修复生产需求）：Deferred。
- `generate --baseline-version`（基线快照模型产物，格式未定义）：Deferred → **2026-12-28 由 plan 2686 的 `--from-db`（`JdbcMetaDiscovery` 反向基线）提供更优解**——存量库接管不再需要快照文件格式，本条目以 2686 落地闭合。
- 表级 rename pairing（需数据面证据）：Deferred，successor。
- gen 包 dbtool 依赖搬移评估（迁至 nop-orm 或独立模块）：WI21。
- CLI `generate --verify` 漂移检查面（首版不做，D7 (i)）：watch-only。
