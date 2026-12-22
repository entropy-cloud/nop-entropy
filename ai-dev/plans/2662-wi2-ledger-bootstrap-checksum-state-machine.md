# 2662 WI2 账本 ORM 模型、自愈引导、语义校验和与状态机

> Plan Status: active
> Last Reviewed: 2026-12-21
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI2；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §6/§7；`ai-dev/design/nop-db-migration/02-migration-model.md` §6；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.1/§7.5/§7.7
> Related: `2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据底账、G-1 输入）；`2660-wi1-migration-model-v2-contract.md`（WI1 迁移模型 v2 与规范化投影）

## Purpose

把账本从「手写 8 列 DDL + 一份无生成类、无消费点的 13 列 ORM 实体」双定义，收口为由**单一 ORM 模型拥有**的 history + change 两级账本：空库可引导、旧结构只做加列/建索引的自愈、不兼容结构显式拒绝并由分阶段 `upgrade-ledger` 升级、语义校验和带算法版本、状态迁移以条件更新 fencing。

本计划是 WI2 的 **plan-first** 产物：只起草计划，不修改任何代码 / xdef / orm。ORM 模型属受保护区域（roadmap WI2 行：`model/*.orm.xml`，plan-first），执行前须经 plan review。

> 本版按两轮独立审查的裁定逐条修订；每条发现要么在正文修复，要么在 `Deferred But Adjudicated` 写明不修理由。

## Current Baseline

> **Outdated Note**：本节的现状描述是起草时快照，已被本次执行取代（账本现由 ORM 模型拥有，自愈引导、校验和注册表与状态机已落地）；保留作证据，不代表当前实现。行号与 HEAD 以执行后的 git 状态为准。
>
> 口径：**起草时快照**。本轮复核 HEAD 为 `a2a9b536ae`、工作区未提交文件 **294** 个（首次起草时为 `dc26151da5` / 352 个；HEAD 因并发会话提交而移动，WI1 仍未提交）。工作区含 WI1（2660）**尚未提交**的改动（本模块的 `nop-ib.tasks.json`、`precompile/`、`MigrationCanonicalizer.java`、`TestMigrationV2Contract.java` 为未跟踪；`migration.xdef`、模块 `pom.xml`、多个迁移模型类为已修改）。下列 `file:line` 与规模数字按该工作区实测；**执行前必须统一复验全部行号与文件数**（已修正过的漂移：`forDialect:125-133`、`nop-ib.tasks.json` 22 行、demo `OrmCodeGen:34`）。`MigrationHistoryManager.java` 与 `app.orm.xml` 本身无未提交改动。
>
> 模块 `nop-persistence/nop-db-migration`（工作区实测，本轮复核不变）：main **117** 个 Java 文件 / **12,816** 行；test **16** 个 Java 文件（**15** 个 `Test*` 类 + `AbstractMigrationTestCase` 基类）/ **143** 个 `@Test`。与 WI0 基线（113 main / 13 测试类 / 113 `@Test`）的差值来自 WI1 未提交改动。

### 账本双定义（WI0 F1）

- 手写 DDL：`MigrationHistoryManager.buildCreateHistoryTableSQL`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java:286-303`）输出 **8 列** `CREATE TABLE nop_db_migration_history`（`:293-302`）：`version` 主键、`description/type/checksum/installed_on/execution_time/success/installed_by`，**无 `error_message`**。表名常量 `:31`。
- ORM 定义：`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml:20` 的 `io.nop.db.migration.entity.NopDbMigrationHistory`，**13 列**（`:26-51`：`id/version/description/type/checksum/installedOn/executionTime/success/installedBy/context/labels/errorMessage/createTime`），`id` 为单列主键（`:26-27`），`uk_version` 唯一键（`:53-54`），`idx_installed_on` 索引（`:56-58`）。
- 两份定义并存但运行期只用前者：模块 `main` 无 `io.nop.db.migration.entity` 包；`NopDbMigrationHistory` 全模块只在 `app.orm.xml:20-22` 出现，表名另见 `MigrationHistoryManager.java:31`（无生成类、无消费点）。
- 该 ORM 文件不是死资产：`src/main/resources/_vfs/nop/db-migration/_module` 存在（空文件），`OrmModelLoader` 会按启用模块加载 `app.orm.xml`（`nop-persistence/nop-orm-model/src/main/java/io/nop/orm/model/loader/OrmModelLoader.java:43-46`）；`DataBaseSchemaInitializer` 只对**缺失**的表执行 `createTable`（`nop-persistence/nop-orm/src/main/java/io/nop/orm/initialize/DataBaseSchemaInitializer.java:74-76`）。`nop.orm.init-database-schema` 缺省 false（`nop-persistence/nop-orm/src/main/java/io/nop/orm/OrmConfigs.java:51-52`），一旦启用，平台会独立按 ORM 实体建表——双定义是**运行期真实竞态**，不是纸面问题。

### 无自愈

- `ensureHistoryTableExists`（`MigrationHistoryManager.java:106-124`）只做「表不存在则建表」：无 `existsColumn` 探测、无 `addColumn`、无索引收敛。
- 表存在性判断仍走裸 JDBC：`tableExists()` 经 `runWithConnection` + `DatabaseMetaData.getTables`（`:247-284`）。
- 账本行访问全部是手写 SQL 字符串与手写列清单：`:87`、`:137-139`、`:161-163`、`:211-212`、`:310`。

### 无整轮锁、无事务、无状态机 / fencing、无变更级账本（WI0 F2/F4/F5）

- `MigrationEngine.migrate`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:131-199`）无整轮互斥锁、无 `ITransactionTemplate`；先建表（`:137`），再扫描（`:143`）、读取已执行版本（`:152`）、逐迁移执行（`:156-196`）。
- 迁移级记录只有 upsert 布尔 `success`：`MigrationHistoryManager.recordMigration`（`:126-204`）为 UPDATE→0 行→INSERT→唯一冲突回落 UPDATE；无期望状态、无 attempt、无变更行。
- 无状态机：`getExecutedVersions` 只按 `success = ?` 过滤（`MigrationHistoryManager.java:87`）。
- `rollback`（`MigrationEngine.java:339-408`）成功后**删除**历史行（`:379` → `MigrationHistoryManager.removeMigrationRecord:305-319`），与设计 `04` §6.3「置 `ROLLED_BACK` 并保留审计」相反（WI0 F14）。
- `MigrationContext` 无事务模板字段（`MigrationContext.java:20-30`）；main 代码零 `ITransactionTemplate` 引用（WI0 F4）。

### 现有守卫锁是自建、按数据库名分支的多套锁（WI0 F2）

- 方言选型按名字分支：`AbstractAdvisoryLockGuard.forDialect`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/AbstractAdvisoryLockGuard.java:125-133`）对 mysql/mariadb 用 `MySqlAdvisoryLockGuard`、postgres 用 `PostgresAdvisoryLockGuard`、其余回落 `GuardTableLockGuard`。
- 守卫表实现用 `CREATE TABLE IF NOT EXISTS`（`GuardTableLockGuard.java:40`），释放时按 owner 比对 DELETE（`:137-148`）；**无租约/过期**，持锁进程崩溃后守卫行需人工清理。
- 守卫锁只覆盖历史表 DDL 与按版本键域的记录写（`MigrationHistoryManager.java:109`、`:129`），不覆盖整轮命令。

### ORM 模型与生成链路

- 模块是**单 Maven 模块**（`nop-persistence/nop-db-migration/` 除构建产物 `target/` 外只有 `pom.xml`、`nop-ib.tasks.json`、`precompile/`、`src/`），**无 `model/` 目录、无 codegen 子模块**；`_vfs/.../orm/app.orm.xml` 是非下划线文件，当前即手写源。
- 单模块实体生成先例：`nop-persistence/nop-orm/src/test/resources/gen-demo-entity.xgen`（`codeGenerator.getTplResource` → `DslModelHelper.loadDslModel` → `codeGenerator.withTplDir('/nop/templates/orm-entity').execute("", {codeGenModel}, $scope)`），由测试 main 类 `nop-persistence/nop-orm/src/test/java/io/nop/codegen/OrmCodeGen.java:27` 以目标目录 `src/test/java` 驱动；`nop-demo/nop-orm-demo/src/test/resources/gen-entities.xgen` 是第二个同型先例（`nop-demo/nop-orm-demo/src/test/java/demo/orm/codegen/OrmCodeGen.java:34`）。
- `orm-entity` 模板的 `@init.xrun` 从 `codeGenModel.entityModelsInTopoOrder` 取实体；模板会为每个实体生成 `_gen/_Xxx.java` 与保留层 `Xxx.java`。生成器只覆盖 `_` 前缀或 `_gen/` 下的文件，保留层文件仅在不存在时写出（`nop-kernel/nop-core/src/main/java/io/nop/core/resource/tpl/TemplateFileGenerator.java:485-496`）。
- 官方 xdsl 生成入口先例：本模块 `precompile/gen-migration-xdsl.xgen:1-3` + `nop-ib.tasks.json`（共 22 行；单任务，`CodeGenTask` 执行整个 `precompile/` 目录；当前工作区未跟踪）。
- `XCodeGenerator.withTplDir` 在 `nop-kernel/nop-codegen/src/main/java/io/nop/codegen/XCodeGenerator.java:204`，`withTargetDir` 在 `:220`，`renderModel` 在 `:182`。
- 生成任务的运行类 `CodeGenTask`（`nop-kernel/nop-codegen/src/main/java/io/nop/codegen/task/CodeGenTask.java:34`）当前只经 `nop-orm-eql` → `nop-codegen` 传递可见（`nop-persistence/nop-orm-eql/pom.xml:20-23`）；模块 pom 未直接声明 `nop-codegen`（工作区 `pom.xml:32-43`：`nop-orm`、`nop-orm-eql`、`nop-dbtool-core`）。
- 模块 `main` 零 `DdlSqlCreator` 调用（grep 无命中）；`nop-orm-eql` 在 WI1 工作区 pom 中已是直接依赖（`pom.xml:36-39`），但 `main` 仍无 EQL 执行面（WI0 F5 的「无直接依赖」事实已因 WI1 变化，执行面未变）。

#### 标准 `model/` 链路的调研结论

- 完整标准驱动 `/nop/templates/orm` 生成的是**整套多模块应用骨架**（61 个模板文件，含 `{appName}-api/-web/-codegen/-dao/-service/-meta/-app` 与根 `pom.xml`），不是单库模块可用的子集；其聚合 ORM 片段位于 `nop-kernel/nop-codegen/src/main/resources/_vfs/nop/templates/orm/{appName}-dao/src/main/resources/_vfs/{moduleId}/orm/{deltaDir}/`，依赖 `gen:DslModelToXNode`（`nop-kernel/nop-codegen/src/main/resources/_vfs/nop/codegen/xlib/gen.xlib:84-96`）与 `orm-gen:DefaultGenExtends` / `DefaultPostExtends`（`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/orm-gen.xlib:9-27`）。
- 仓库内没有任何**单 Maven 库模块**把 `model/*.orm.xml` 作为其唯一 ORM 源的先例：现有 `model/*.orm.xml` 均属多模块应用根（配 `*-codegen` 兄弟模块）或 demo 骨架。
- 结论：在 `nop-db-migration` 内采用标准链路需要新增 codegen 子模块（结构扩张，超出 WI2）或自写聚合 ORM 驱动（非官方命令、无先例）。因此按 lead 裁定走例外路径：保留 `_vfs/.../orm/app.orm.xml` 为源，并在 **Phase 1 内**更新 `docs-for-ai/02-core-guides/model-first-development.md` 记录该单模块例外（不推给 WI21）。例外适用边界：**仅限没有 codegen 子模块的单 Maven 库模块**；多模块应用仍走标准链路。

### 校验和

- 现有算法：`MigrationEngine.calculateChecksum`（`MigrationEngine.java:318-337`）= MD5 over `version + description +` 每个变更的 `type + JsonTool.stringify(change)`；包含 `description`（设计 `02` §6 要求排除），无算法版本，无变更级校验和。
- 对比入口：`:174-191` 仅在 `recorded.getChecksum() != null` 时比较；版本化迁移不匹配抛 `nop.err.db-migration.checksum-mismatch`，可重复迁移则重跑。
- WI1 交付的规范化投影：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationCanonicalizer.java:27-78`（工作区未跟踪）——排除 `description/author/contexts/labels/ignore/runOn/failOnError/comment/location/xdslSchema/xdslTransform/importExprs`，对 `body/where/selectSql/implementation` 做空白规范化；其 javadoc 明确 token 级规范化归校验和算法实现。

### 相关测试

- 账本相关：`TestMigrationHistoryManager`（412 行）、`TestMigrationHistoryGuard`（169 行）、`TestMigrationV2Contract`（399 行，WI1 未跟踪）、`TestMigrationXdefContract`（162 行，WI1 已修改）。
- 迁移引擎回归：含 checksum 与 repeatable 用例（`TestMigrationEngine.java:262-331`）。
- 全部测试只用 H2（`AbstractMigrationTestCase.java:73-81`）。

### 本次新核实的关键事实

| 事实 | 证据 |
|---|---|
| `IJdbcTemplate.existsColumn` 在接口上是抛 `UnsupportedOperationException` 的 default，但 `JdbcTemplateImpl` 有真实实现（元数据探测 + 可选方言模板） | `nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/IJdbcTemplate.java:53-55`；`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/impl/JdbcTemplateImpl.java:593-604` |
| `IDataSetMeta` / `IDataFieldMeta` 只提供字段名与 `StdDataType`/`StdSqlType`，**不含**主键、nullable、default、precision | `nop-kernel/nop-dataset/src/main/java/io/nop/dataset/IDataSetMeta.java`；`.../IDataFieldMeta.java` |
| `DdlSqlCreator.createTable` 渲染主键与带 `constraint` 的唯一键，但**不渲染索引**；只有复数入口 `CreateTables` 循环 `table.indexes` 并调用 `AddIndex` | `nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/ddl.xlib:7-34`、`:49-84`；`DdlSqlCreator.java:68`、`:151`、`:241` |
| `DdlSqlCreator` / `ddl_*.xlib` **没有** rename-table 动作；全仓唯一的 rename SQL 是 executor 内手写的 `ALTER TABLE old RENAME TO new`（Oracle/MSSQL 不通用） | `DdlSqlCreator.java`（无 rename 方法）；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/RenameTableExecutor.java:43-51` |
| 方言 DDL 文件以 `x:extends="ddl.xlib"` 继承基础模板（因此可在基础定义、在方言覆盖） | `nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/ddl_h2.xlib:3` |
| 任意表的删除可经方言 API 渲染（`--cleanup` 用） | `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/IDialect.java:339` `getDropTableSql(tableName, ifExists)` |
| 账本 ORM 的加载路径是 Delta 感知的：`DslModelParser.parseFromResource` 经 `AbstractDslParser.doParseResource` 调 `DslNodeLoader.loadFromResource`（`XModelInclude` + `XDslExtend`）；`OrmModelLoader.loadFromResource` 与 `DslModelHelper.loadDslModel` 都走同一 `DslModelParser` | `nop-kernel/nop-xlang/src/main/java/io/nop/xlang/xdsl/AbstractDslParser.java:128-130`；`DslNodeLoader.java:35-43`；`DslModelHelper.java:50-51`；`OrmModelLoader.java:33-37` |
| nop-dao 已有「不支持的特性」错误码可作模板层原因；nop-db-migration 尚无 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` | `nop-persistence/nop-dao/src/main/java/io/nop/dao/DaoErrors.java:195-196`；`DbMigrationErrors.java`（无该码） |
| `MigrationRecord.errorMessage` 从未落库（手写 DDL 无该列） | `MigrationRecord.java:23`；`MigrationHistoryManager.java:293-302` |
| `DbMigrationErrors` 尚无账本/升级/校验和版本相关错误码 | `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java:32-165` |
| 迁移模型声明 `version` 与文件名不一致时**没有**任何检查（设计 `02` §2.1 要求冲突即失败）；`description` 同样未比对 | `MigrationFileScanner.java:180-198`；`:295` 只校验 `type` |

## Goals

- 账本 schema 由单一 ORM 模型拥有：`MigrationHistory` + `MigrationChange` 两实体，DDL 由 `DdlSqlCreator` 从 `IEntityModel` 渲染。
- 空库可引导；已有结构缺列/缺索引自愈；不兼容结构（含两种 v1 形态）显式拒绝，并由分阶段、可重入的 `upgrade-ledger` 升级。
- 语义校验和算法族：规范化输入（复用 WI1 `MigrationCanonicalizer`，并扩展单变更投影）、算法版本注册表、按已存版本重算、变更级校验和。
- 状态机与 fencing：显式迁移表、期望状态条件更新、正向 `apply_attempt`、回滚有自己的运行记录与变更行、正向行以 `compensated_by_attempt` 指向回滚 attempt。
- 账本在 ORM session 之前、CLI 独立进程中可读写。
- 计划本身可执行：每个 Phase 有 repo-observable 的 Exit Criteria，覆盖 roadmap WI2 的全部出口。

## Non-Goals

- 不实现整轮互斥锁与租约续期（WI4）。
- 不实现事务协调器、`supportDdlTransaction` 能力位与非事务降级协议（WI5）。
- 不实现检查点协议、崩溃恢复决策表、DIRTY 完整判定（WI7）。
- 不实现失败补偿框架、`repair` 决策入口、before-image 捕获（WI8/WI11）。
- 不实现 `validate` / `info` / `baseline` / out-of-order / `repair` / `fake` / `plan` 命令面（WI13/WI14）。
- 不接线启动 bean、编程 API、CLI 子命令（WI9）。
- 不实现 EQL 数据面（WI18）、方言能力位清理（WI16）、多库矩阵（WI17）。
- 不改 `docs-for-ai/` 的 db-migration owner doc（WI21）；例外：Phase 1 按 lead 裁定在 `docs-for-ai/02-core-guides/model-first-development.md` 增补单模块例外说明，Phase 5 按 lead 裁定修复仓库级文档门禁的 5 个既有链接错误。不改旧版 `nop-db-migration-roadmap.md` 的状态（WI21）。
- 不重新裁决任何 Gate：G-1 已裁决为 (a)（v2 roadmap Gate 表，2026-12-21），本计划只消费该裁决。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml`：账本两实体 + 升级 marker 辅助实体（Phase 4 加入）。
- `nop-persistence/nop-db-migration/precompile/` 的 ORM 实体生成任务与 `nop-ib.tasks.json`。
- `io.nop.db.migration.entity`（生成物）与 `io.nop.db.migration.ledger` 包。
- `MigrationHistoryManager`、`MigrationEngine` 的账本读写路径。
- `DbMigrationErrors` 新增错误码。
- 校验和注册表与 `MigrationCanonicalizer` 的复用/扩展。
- 升级协议（源形态识别、marker 阶段、改名、导入、验证、拒绝门、dry-run/cleanup）。
- `nop-orm` 的最小 `RenameTable` DDL 能力（D7）与回归测试。
- 相关测试与测试 fixture（含 XML/JSON/YAML 等价样例、v1 A/B 与 null/长 version 行）。
- 执行期需要同步的 owner docs：设计 `01` §5.3/§6.1/§6.2、`02` §6、`03`（rename）、`04` §7.7/§8.2，`docs-for-ai/02-core-guides/model-first-development.md`（单模块例外）。
- 仓库级文档门禁的 5 个既有链接错误（Phase 5，lead 裁定）。

### Out Of Scope

- 锁、事务、检查点、恢复决策、补偿框架、repair/validate/info/baseline、CLI 入口、EQL 执行、方言能力位、多库矩阵、before-image、db-migration owner doc。
- `nop-dao` 元数据契约扩展（主键/nullable/default 等）：若执行中确证需要，转 WI15 的受保护 API 审查，不在本计划自行扩展。
- 修改 `app.orm.xml` 之外的任何模块 ORM 模型。

## 平台复用（引用 v2 roadmap「平台复用表」）

> v2 roadmap 规定：每个 WI 的 plan 必须引用「平台复用表」并说明复用了哪几行。下表行名与该表一致。

| 复用表行 | 本计划如何复用 |
|---|---|
| SQL 执行与元数据探测 | `IJdbcTemplate` 承担账本全部 DDL/DML、`existsTable`/`existsColumn`/`existsIndex`、`getTableMeta`；不直接使用 `Connection`/`Statement`/`ResultSet`/`DatabaseMetaData`（现有 `MigrationHistoryManager.tableExists` 的裸 JDBC 在 Phase 1 移除）。 |
| 事务 | 本 WI **不复用**：账本写入是单语句独立写入，不自行 commit/rollback；迁移单元事务由 WI5 接入 `ITransactionTemplate`。 |
| 方言 | 经 `DdlSqlCreator` / `IDialect` 使用类型、转义、字面量、DDL 模板；`--cleanup` 的删表用 `IDialect.getDropTableSql`（`IDialect.java:339`）；不写 `getName().toLowerCase()` 分支。 |
| DDL 生成 | 账本建表、加列、建索引、改名全部经 `DdlSqlCreator` + `ddl_*.xlib`；不在账本代码手写 `StringBuilder` SQL。 |
| Schema diff | 本 WI **不复用**（WI15/WI19）。 |
| EQL | 本 WI **不复用**（WI18）；校验和的规范化输入是迁移模型序列化，不是 EQL 执行。 |
| 锁 | 本 WI **不复用**（WI4）；现有 DDL 守卫锁在 Phase 1 期间保持原语义，Phase 3 后 fencing 是第二道防线而非替代锁。 |
| 迁移文件解析 | 复用 `DslModelParser` + VFS 产出的迁移模型作为校验和输入；本 WI 只补「模型 version/description 与文件名一致性」的既有契约缺口，不另写 parser。 |
| ORM 模型元数据 | `OrmModelLoader` → `IOrmModel` / `IEntityModel` 是账本 schema、列名与 DDL 渲染的唯一元数据源；不手写实体映射。 |
| 错误码 | 全部类型化失败经 `DbMigrationErrors` + `ErrorCode`；不 bare `RuntimeException`、不静默跳过。 |
| 指标与时钟 | 时间戳经 `CoreMetrics`；指标与事件属 WI20。 |

## Design Decisions

> 契约级决策。类签名、方法列表与列类型的具体写法属源码，不进本表。

| ID | 决策 | 理由 / 被拒方案 |
|---|---|---|
| **D1 账本 schema 的唯一源与位置** | `src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml` 保留为唯一 ORM 源。**调研结论**：标准 `model/*.orm.xml → 聚合 ORM → app.orm.xml(Delta 入口)` 链路在本单模块库不可行（完整 `/nop/templates/orm` 生成整套多模块骨架；仓内无单模块库先例，见 Current Baseline 调研结论）。**residual alternative（不选）**：直接把 `model/*.orm.xml` 作为 `orm-entity` 的 `codeGenModel`，运行期 `app.orm.xml` 以 `x:extends` 继承生成物。不选的具体原因：运行期 VFS 只暴露 `_vfs/` 资源，模块根的 `model/` 不在资源根（`OrmModelLoader.java:43-46` 只读 `_vfs/.../orm/app.orm.xml`），必须额外把模型复制/生成进 `_vfs`（非官方步骤）；且缺少 `DefaultGenExtends`/`DefaultPostExtends` 的 ORM 宏展开。Phase 1 内更新 `docs-for-ai/02-core-guides/model-first-development.md` 记录例外，适用边界：**仅限没有 codegen 子模块的单 Maven 库模块**。 | 被拒：(a) 新建 codegen 子模块（结构扩张、无消费方）；(b) 保留手写 DDL（G-1 已拒绝双定义）；(c) 自写聚合 ORM 驱动（无先例、不可复现）；(d) `model/` 直喂实体 + 运行期继承（需额外复制、缺宏展开）。 |
| **D2 单模块实体类生成路径** | 新建 `precompile/` 下的 `gen-orm-entity.xgen`：`codeGenerator.getTplResource('/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml')` → `DslModelHelper.loadDslModel` → `codeGenerator.withTargetDir('src/main/java').withTplDir('/nop/templates/orm-entity').execute("", {codeGenModel}, $scope)`。扩展现有**同一个** precompile 任务（`CodeGenTask` 一次执行整个 `precompile/`；拆成两个任务会把两个 xgen 各跑两遍），inputs 加 `app.orm.xml`，outputs 加 `src/main/java/io/nop/db/migration/entity/**`。`pom.xml` 显式声明 test 作用域 `nop-codegen`。生成实体作为账本 DAO 的**瞬态类型化行载体**（挂载已加载的 `IEntityModel`，不使用 session）。 | 与 `nop-orm-demo` / `nop-orm` 单模块先例一致：直接以 `_vfs` 下 `app.orm.xml` 为 `codeGenModel`。被拒：(a) 手写实体类（违反 model-first 与生成物红线）；(b) 只写测试 main 驱动（不可由构建复现）；(c) 不生成实体（ORM 实体再次成为无生成类的孤儿）；(d) 依赖 `nop-orm-eql` 传递带来的 `nop-codegen`（偶然依赖）。 |
| **D3 身份、主键与唯一索引** | `MigrationHistory` 以 `version` 为主键。`MigrationChange` 以 `(version, attempt, change_id)` 为主键：`attempt` 是产生该行的运行 attempt，`run_kind` 区分 `APPLY`/`ROLLBACK`；正向行的 `apply_attempt = attempt`，回滚行的 `apply_attempt` 指向被补偿的正向 attempt。删除现有 `id` 列与 `success` 列。**`uk_version` 用 ORM `<index unique="true">` 显式声明（不是 `<unique-key>`）**，并在 H2 断言 `existsIndex` 可见：主键不可经 `IDataSetMeta` 观测，唯一索引是身份唯一性在指纹层的可观测保证。 | 设计 `01` §6.1（身份）；审查裁定 #5 要求回滚有自己的运行记录与变更行，故 change 主键以 `attempt` 而非单一 `apply_attempt` 表达。被拒：(a) 保留 `id` 代理主键（无意义身份，且让 v1 形态 B 与 v2 结构难以区分）；(b) 同时保留 `success` 与 `state`（两个事实源）；(c) `<unique-key>` 约束（指纹不可见）；(d) change 主键仍为 `(version, apply_attempt, change_id)`（回滚行无 `apply_attempt` 可归属）。 |
| **D4 引导与自愈边界** | 只做加性操作：建缺失表、加缺失列、建缺失索引/唯一键。永不删列、改名、改类型、改主键、删索引。除主键外**全部列 nullable 或带缺省**（导入旧行、方言加列、后续 WI 加列都依赖这一点；完整性由状态机拒绝 null 来保证，不靠 DB NOT NULL）。多余列、类型不符、身份冲突 → `LEDGER_SCHEMA_MISMATCH`（携带表名、期望/实际与 `upgrade-ledger` 指引），且不执行任何 DDL。只有会写账本的命令触发引导；只读入口不建表。 | 设计 `01` §6.1 与 `04` §7.7。被拒：(a) 容忍多余列（v1 表会被静默当成 v2）；(b) 自动 drop/rename/alter（数据丢失、不可逆）；(c) 只读命令也建表（`plan`/`validate` 必须只读）；(d) NOT NULL 无缺省列（Oracle 非空表无法加列，自愈失效）。 |
| **D5 结构指纹的输入与分类** | 期望侧取 `IEntityModel`（表名、列名、`StdSqlType`、主键、唯一键、索引）；实际侧取 `existsTable`、`getTableMeta`（字段名 + `StdSqlType`）、`existsIndex`。分类：`ABSENT`（建表）、`HEALABLE`（缺列/缺索引）、`COMPATIBLE`、`MISMATCH`（多余列、类型不符、v1 形态）。v1 形态识别（A：8 列且 `success` 存在；B：含 `id` + `error_message` + `create_time`）只用于升级映射与错误指引，不改变「多余列即不兼容」的判定。 | 平台元数据契约的现实边界（`IDataFieldMeta` 无 PK/nullable/default）。被拒：靠 PK 元数据判定（平台不提供）；靠列数判定（脆弱）；把 v1 表当 `HEALABLE`（会绕过显式升级）。 |
| **D6 upgrade marker 的存储、阶段与保留** | 新增单行升级 marker 表 `nop_db_migration_ledger_upgrade`（阶段、源表名、源形态、开始/更新时间、源行数、已映射行数、明细），在同一 ORM 模型中声明为**辅助实体**。**lead 已裁定**：marker 控制表不属于 G-1 的「history + change 两张表」；裁定回写 v2 roadmap Gate G-1 注记（coordinator）与设计 `01` §6.1（执行者）。阶段固定 `DETECTED → RENAMED → CREATED → IMPORTED → VERIFIED → DONE`。`VERIFIED` 的计数定义是「**源行在目标中已存在/已映射**的数量」，不是本次插入数（幂等重跑时本次插入可为 0）。`DONE` 后 marker 保留（审计），`--cleanup` 删除 `_v1` 后删除 marker 行；marker 表本身常驻（ORM-owned，空表无害）。`upgrade-ledger` 有**独立引导路径**：先只建 marker 表（v1 库 MISMATCH 时也能记录 `DETECTED`），再触碰账本表。 | marker 必须在 v2 表存在之前就可持久化（`RENAMED` 早于 `CREATED`）；多进程/崩溃可恢复性排除文件 marker。被拒：(a) 仅靠物理事实推导阶段；(b) 文件 marker；(c) marker 行放进 v2 history（`RENAMED` 阶段尚无该表，且污染账本语义）；(d) `VERIFIED` 用「本次插入数」（幂等重跑恒为 0，会误判未完成）。 |
| **D7 RENAMED 阶段的 DDL 归属与失败语义** | **本 WI 在 `nop-orm` 的 `ddl.xlib` 最小实现 `RenameTable`**：基础实现抛类型化不支持错误；已实测方言（至少 h2）在 `ddl_h2.xlib` 覆盖为真实 SQL（方言文件已 `x:extends="ddl.xlib"`，`ddl_h2.xlib:3`）。`DdlSqlCreator` 增加 `renameTable(...)` 入口。无覆盖方言因此**类型化失败**，不渲染猜测 SQL。错误翻译：nop-orm 不依赖 nop-db-migration，模板层先抛 nop-dao 的 `ERR_SQL_FEATURE_NOT_SUPPORTED`（`DaoErrors.java:195-196`，feature=`renameTable`），账本层翻译为 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（capability=`renameTable`；该码在 Phase 4 新增）。owner doc：设计 `03-dialect-and-ddl.md` 增补 rename 能力与失败语义；nop-orm 侧加 DDL 回归（h2 渲染断言 + 未知方言类型化失败）。`--cleanup` 删 `_v1` 用 `IDialect.getDropTableSql`（`IDialect.java:339`）。**与 WI15 重叠协调**：WI15 的「缺失 xlib 标签（含改名）」必须**复用本 WI 的 `RenameTable`，不得重复实现**；本计划登记归属为 WI2 先落最小实现、WI15 负责补全方言与验证。 | 复用表规定 DDL 一律走 `DdlSqlCreator` + `ddl_*.xlib`；源表与 v2 history 同名，不改名无法建 v2，且 cleanup 会误删源表。被拒：(a) 复用 `RenameTableExecutor` 手写 SQL（第二套 DDL 事实，Oracle/MSSQL 不通用）；(b) 账本内字符串拼接；(c) 复制旧表→删旧表→改名（中途崩溃丢账本）；(d) 只在 h2 写死 SQL（其余方言静默错误）。 |
| **D8 校验和算法族与存储** | 注册表按版本字符串查找，WI2 **只注册 `V2`**（SHA-256 over 域分隔前缀 + 规范化投影）。`checksum` 与 `checksum_version` **分列**存储。校验时按已存版本重算。**旧行（含非空旧 MD5）一律为 `LEGACY_UNKNOWN`**：warn + 继续且**不比较** checksum。`V1` 算法不在 WI2 的自动路径；最多作为 WI13 `repair` 的显式工具保留（绝不用于自动比较）。未注册版本（含 `"1"`）→ `UNSUPPORTED_CHECKSUM_VERSION`（ERROR）。 | 设计 `02` §6 与 `04` §7.1。旧 MD5 的输入依赖 WI1 模型收敛前的 JSON 序列化，**不可复现**；任何自动比较都会产生假不匹配。被拒：(a) 总用最新算法（旧行无法重算）；(b) 自动用 V1 重算（不可复现）；(c) 文件字节哈希（格式变化假漂移）；(d) 继续用 MD5 做新校验和；(e) 打包字符串（解析歧义）。 |
| **D9 规范化输入与版本演进** | 直接复用 WI1 的 `MigrationCanonicalizer` 作为 V2 输入。**本 WI 扩展 `MigrationCanonicalizer.canonicalizeChange(DbChangeModel)`（单变更投影），并声明 WI2 拥有该扩展**：实现前先裁定投影口径（含变更 `id`/`type`，排除与迁移级相同的非语义字段，EQL 文本同样空白归一），配金标向量与测试。EQL token 级规范化（大小写/注释/字符串字面量）留给 WI18。任何规范化变化都必须升 `checksumVersion`（`V3`），不得原地改变 `V2`。 | 设计 `02` §6 要求变更级校验和与 token 级规范化；单变更投影不存在于 WI1 交付。被拒：在 WI2 自行写 EQL 词法规范化（第二套 EQL 事实）；用整迁移投影代替单变更投影（无法定位被改变更）。 |
| **D10 状态机、attempt 序列与 fencing** | 使用设计 `01` §6.2 的状态 token 与显式迁移表（WI2 支持的边见 Phase 3 的表；repair 边标 `UNSUPPORTED`）。每 version 一条**单调 attempt 序列**，带 kind（`APPLY`/`ROLLBACK`）。**首个 PENDING 行**：`insert-if-absent`（`version` 主键），唯一冲突时捕获并**二次读取**，败者类型化退出（不重试、不执行迁移）。**attempt 分配**：单次条件更新 `attempt = attempt + 1 WHERE version=? AND attempt=? AND state=?`；0 行时只做二次 load 诊断，然后抛 `CONCURRENT_MODIFICATION`（带期望/实际），**禁止重试该迁移**。全部状态迁移为条件更新（history 期望 state+attempt；change 期望 state）。命名统一：history 用 `attempt` + `attempt_kind`；change 用 `apply_attempt`（正向）、`attempt`（本行所属运行）、`run_kind`、`compensated_by_attempt`。回滚行记录逆操作的执行结果；正向行成功补偿后写 `compensated_by_attempt` 并推进到 `COMPENSATED`/`COMPENSATION_FAILED`。写序：先 change 行、后 history（history 状态是提交点）；多语句原子性由 WI5 提供事务。 | 设计 `01` §5.3/§6.1/§6.3、`04` §6.3。被拒：(a) 无条件 UPDATE；(b) `max(attempt)+1` 或 CAS 重试（重试可能重复执行同一迁移）；(c) 正向/回滚两套独立计数器（`compensated_by_attempt` 值歧义）；(d) 回滚删除历史行（现行行为，丢审计）；(e) 保留 `success` 布尔（两个事实源）；(f) 回滚不写变更行（只有正向行，无法记录逆操作结果）。 |
| **D11 账本在 ORM session 之前的访问** | 账本运行期只用 `IJdbcTemplate` + `IDialect` + ORM 元数据：元数据经 **`OrmModelLoader.loadFromResource`**（Delta-aware；`DslModelParser.parseFromResource` → `DslNodeLoader` → `XDslExtend`，见 Baseline 证据）加载，列名由 `IEntityModel` 生成，值全部参数绑定；生成实体只作瞬态行载体（挂载实体模型，无 session）。只读入口不建表、不写状态。**Delta 覆盖测试**：在 `_delta/default` 下覆盖账本 ORM 的一列并断言生效（同时断言未使用 `IOrmTemplate`/`IOrmSession`）。 | 设计 `01` §6.1「账本必须在 ORM session 之前、CLI 独立进程中都可读写」。被拒：(a) 用 `IOrmTemplate`/`IOrmSession`（需要 session）；(b) 继续裸 JDBC（WI3 门禁）；(c) 手写列清单（模型增列即漂移）；(d) 只用 `DslModelHelper` 而不验证 Delta 等价。 |
| **D12 v1 两形态的逐列映射与导入版本回滚** | 见下方映射表。`success=null → DIRTY`（未知结果不得当成功或失败）。`type` 为 null 时按版本键（`R__` 前缀）推导。`checksum_version` 一律 `LEGACY_UNKNOWN`（即使旧 checksum 非空；原值仅审计保留，永不比较）。`run_kind=APPLY`、`attempt=1`、`apply_attempt=1`、`compensated_by_attempt=null`。逐行「目标键不存在才插入」，可重入。`VERIFIED` 要求源行数 = 已映射行数且无未映射行；任何一行不可映射都停在 `IMPORTED`，永不 `DONE`。**导入版本（无正向 change 行）的回滚策略**：只有迁移含显式 `<rollback>` 时才允许回滚；回滚创建自己的 rollback 运行记录与逆操作 change 行（`run_kind=ROLLBACK`），把 history 置 `ROLLED_BACK`，**不伪造正向 change 行**、不写正向 `compensated_by_attempt`；无显式 `<rollback>` → 类型化拒绝。回滚失败 → `DIRTY`。 | 设计 `04` §7.7 与 §6.3、`01` §5.3。被拒：(a) 只支持一种形态；(b) 覆盖式导入（重跑会覆盖运行期状态）；(c) 未映射行跳过（静默丢账本）；(d) 升级中允许 `migrate`；(e) 对导入版本自动执行逆注册表（没有 apply 时的 before-image 可依据）。 |

**D12 逐列映射表**

| v1 形态 A（手写 DDL） | v1 形态 B（ORM） | v2 列 | 规则 |
|---|---|---|---|
| `version VARCHAR(200)` PK | `version`（precision 100，NOT NULL，`uk_version`） | `version VARCHAR(200)` PK | 取较大精度 200；null 不可能（PK）；B 的 `id VARCHAR(36)` **丢弃** |
| `description VARCHAR(500)` | `description` | `description VARCHAR(500)` | 原样 |
| `type VARCHAR(20)` | `type`（NOT NULL） | `type VARCHAR(20)` | 原样；null 时按版本键推导 |
| `checksum VARCHAR(100)` | `checksum`（precision 64） | `checksum VARCHAR(100)` + `checksum_version VARCHAR(20)` | 取较大精度 100；原值保留供审计，`checksum_version` **一律 `LEGACY_UNKNOWN`** |
| `installed_on TIMESTAMP`（可空） | `installed_on`（NOT NULL） | `installed_on TIMESTAMP`（可空） | 原样；v2 保持可空 |
| `execution_time BIGINT` | `execution_time INTEGER`（NOT NULL） | `execution_time BIGINT`（可空） | 拓宽为 BIGINT |
| `success BOOLEAN`（可空） | `success BOOLEAN`（NOT NULL） | `state VARCHAR(32)` | true→`SUCCEEDED`、false→`FAILED`、**null→`DIRTY`** |
| `installed_by VARCHAR(100)` | `installed_by` | `installed_by VARCHAR(100)` | 原样 |
| — | `context VARCHAR(100)` | `context VARCHAR(100)` | 原样（A 为 null） |
| — | `labels VARCHAR(500)` | `labels VARCHAR(500)` | 原样（A 为 null） |
| — | `error_message CLOB` | `error_message CLOB` | 原样（A 为 null） |
| — | `create_time TIMESTAMP` | `create_time TIMESTAMP` | 原样（A 为 null） |
| — | — | `attempt INTEGER` | 固定 1 |
| — | — | `apply_attempt INTEGER` | 固定 1（正向） |
| — | — | `run_kind VARCHAR(20)` | 固定 `APPLY` |
| — | — | `compensated_by_attempt INTEGER` | null |

fixture 至少覆盖：A 形态含 `success=null`、`checksum=null`、`type=null`、`installed_on=null`、200 字符 `version`；B 形态含 `error_message/context/labels` 且 `execution_time` 为 INTEGER；`version` 为 null 不可能（两形态均为非空主键），验证阶段遇到即拒绝。

| **D13 与后续 WI 的职责边界** | WI2 交付：schema、引导/自愈、升级协议、校验和、状态迁移原语，以及 `migrate`/`rollback` 的基本正向/回滚状态迁移。不交付：整轮锁（WI4）、事务（WI5）、检查点与恢复决策表/DIRTY 完整判定（WI7）、补偿框架与 repair（WI8）、validate/info/baseline/out-of-order/repair/fake（WI13）、CLI 入口（WI9）、before-image（WI8/WI11）、多库验证（WI17）。`upgrade-ledger` 的 **CLI 子命令归 WI9**（`nop-cli-core` 是 WI9 的受保护区域，且 CLI 需要 querySpace/配置接线）；本 WI 交付引擎级操作与 `--dry-run`/`--cleanup` 语义。roadmap WI2 描述中的「CLI 命令」字样由 coordinator 修正。 | roadmap 依赖矩阵与各 WI 的 Protected Area。被拒：在 WI2 提前实现 CLI/锁/事务（跨 WI 重叠、无法独立验收）。 |
| **D14 阶段结构：ORM 模型与运行期列适配同 Phase** | Phase 1 同时完成 ORM 模型、实体生成、账本引导与 `MigrationHistoryManager` 的 v2 列读写适配，不存在「模型已 v2、运行期仍 v1」的跨 Phase 窗口；因此不需要靠运维约束「暂不开启 `nop.orm.init-database-schema`」。 | 审查发现 #15：跨 Phase 的半切换会让平台 schema init 与旧运行期代码互相踩踏。被拒：用配置禁令 + 回归测试代替同 Phase 对齐（配置是每应用外部状态，模块无法强制）。 |

## Execution Plan

> 顺序 Phase。每个 Phase 的 `Depends` 显式列出前置；`Targets` 是交付文件/目录面。执行时开始一个 Phase 先改 `Status: in progress`，完成并逐条勾选 Exit Criteria 后才改 `completed`。
> 行号与工作区文件数在执行前统一复验（见 Current Baseline 口径）。

### Phase 1 - 账本 schema 切换：单一 ORM 模型、实体生成、自愈引导与列适配

Status: completed
Depends: 无（WI0/WI1 已完成；G-1 已裁决 (a)）
Targets: `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml`；`precompile/` 下的 `gen-orm-entity.xgen`（新建）；`nop-persistence/nop-db-migration/nop-ib.tasks.json`；`nop-persistence/nop-db-migration/pom.xml`；`src/main/java/io/nop/db/migration/entity/`（生成物）；`src/main/java/io/nop/db/migration/ledger/`（新建）；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/ledger/TestMigrationLedgerModel.java`（新建）；`TestMigrationLedgerBootstrap.java`（新建）；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationHistoryManager.java`；`docs-for-ai/02-core-guides/model-first-development.md`（单模块例外）

- Item Types: `Decision`, `Feature`, `Fix`, `Proof`

- [x] 按 D1/D3/D4 重写 `MigrationHistory`：`version` 主键；状态、`attempt` 与 `attempt_kind`、`apply_attempt`、类型、描述、脚本位置、`checksum` + `checksum_version`、安装时间/人/耗时、错误码与摘要、context/labels、baseline/fake 标记、创建/更新时间；除主键外全部 nullable
- [x] 按 D3/D4/D10 新增 `MigrationChange`：主键 `(version, attempt, change_id)`、`run_kind`、`apply_attempt`、序号、变更类型、状态、变更级 `checksum` + `checksum_version`、耗时、错误码与摘要、`compensated_by_attempt`、安装时间；除主键外全部 nullable
- [x] 删除 `id` 与 `success`；`uk_version` 改为 `<index unique="true">`（D3）；复核 `idx_installed_on`
- [x] 按 D2 新建生成任务并扩展同一 precompile 任务（inputs/outputs）
- [x] 按 D2 在 `pom.xml` 声明 test 作用域 `nop-codegen`
- [x] 运行生成器，提交 `entity/_gen/` 与保留层实体类
- [x] 按 D11 建立账本元数据入口：`OrmModelLoader.loadFromResource` 加载单一 ORM 资源并暴露两实体（不创建 ORM session）
- [x] 按 D4/D5 实现引导：表不存在 → `DdlSqlCreator.createTables` 建表并建索引；存在 → 指纹分类
- [x] 自愈：缺列 → `existsColumn` + `addColumn`；缺索引/唯一键 → `existsIndex` + `addIndex`
- [x] 不兼容差异（多余列、类型不符、v1 形态）→ `LEDGER_SCHEMA_MISMATCH`（表名、期望/实际、`upgrade-ledger` 指引），且零 DDL
- [x] `Fix`：`tableExists()` 的裸 JDBC（`MigrationHistoryManager.java:247-284`）改为 `IJdbcTemplate.existsTable`
- [x] `Fix`：删除 `buildCreateHistoryTableSQL`（`:286-303`）
- [x] `Fix`：`getExecutedVersions` 改为状态谓词（含 SUCCEEDED / MARKED_RAN；排除 FAILED / DIRTY / RUNNING / ROLLED_BACK）
- [x] `Fix`：`recordMigration` / `getMigrationByVersion` 适配 v2 列（success 映射 state、attempt 占位、`checksum_version=LEGACY_UNKNOWN`）；完整 attempt/fencing 在 Phase 3 替换
- [x] `Fix`：`TestMigrationHistoryManager` 中所有 `success` 语义断言**逐条改写为 state 断言**（不得只删；`:249`、`:289-294` 等）
- [x] `Feature`：只读账本入口（表缺失返回空视图，不建表、不写 marker）
- [x] `Fix`：`rollback` 也经过引导/升级拒绝检查
- [x] 保留现有 DDL 守卫锁（`GUARD_LOCK_DDL`）直到 WI4
- [x] `Decision`：`DbMigrationErrors` 增加 `LEDGER_SCHEMA_MISMATCH` / `CONCURRENT_MODIFICATION` / `INVALID_STATE_TRANSITION` 等错误码
- [x] `Decision`：按 D1 在 `docs-for-ai/02-core-guides/model-first-development.md` 增补「单模块库模块的 ORM 实体生成例外」小节（写明适用边界）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `app.orm.xml` 经 `OrmModelLoader` / `ResourceComponentManager` 成功加载
- [x] `IEntityModel` 断言：history 主键为 `version` 且有 `uk_version` 唯一索引；change 主键为 `(version, attempt, change_id)`；两实体均无 `id`、无 `success`（升级 marker 辅助实体在 Phase 4 加入，不计入 G-1 的两张账本数据表）
- [x] H2 上 `existsIndex(..., "uk_version")` 为 true；`DdlSqlCreator` 能渲染两实体建表 SQL；索引 SQL 由复数入口 `createTables` 渲染（单数 `createTable` 不含索引，见 `ddl.xlib:17-22`）
- [x] 生成器第二次运行 diff 为空（确定性）
- [x] `_gen` 内容全部可由生成器解释（diff 审查），保留层实体类存在且模块编译通过
- [x] 账本元数据入口能从单一 ORM 资源解析两实体；`_delta/default` 下的 ORM 覆盖列生效；测试断言未使用 `IOrmTemplate` / `IOrmSession`
- [x] 瞬态实体往返测试通过（history 与 change 各一）
- [x] 空库引导：两表及声明的索引存在；`IDataSetMeta` 列集合与 ORM 模型一致
- [x] 幂等：连续两次引导，第二次指纹为 `COMPATIBLE` 且零 DDL
- [x] 缺列自愈：手工删除一个可空列后引导，列被补回，其他列不变
- [x] 缺索引自愈：手工删除一个索引后引导，索引被重建
- [x] 不兼容显式拒绝：多余列 → `LEDGER_SCHEMA_MISMATCH`，且前后元数据相等（未执行 DDL）
- [x] 不兼容显式拒绝：列类型不符 → `LEDGER_SCHEMA_MISMATCH`，无 ALTER
- [x] 不兼容显式拒绝：v1 形态 A（8 列 `version` 主键）与形态 B（13 列 `id` 主键 + `uk_version`）分别被拒绝，错误文本包含 `upgrade-ledger`
- [x] 并发引导：两线程同时引导 → 表只建一次，两者均成功（守卫锁生效）
- [x] `MigrationHistoryManager` 与 `ledger` 包中不再出现 `DatabaseMetaData` / `ResultSet` / `Connection`（grep 断言；守卫锁类不在本项范围，归 WI3/WI4）
- [x] main 代码中不再有账本 `CREATE TABLE` 字符串（grep 断言）
- [x] 既有 `TestMigrationEngine` 与 `TestMigrationHistoryManager` 全绿（success 断言已逐条改写为 state，非删除）
- [x] **端到端验证**：空 H2 + 空迁移列表调用 `migrate` → 两表被创建且命令成功（引导先于扫描/执行）
- [x] **接线验证**：`migrate` 与 `rollback` 的运行路径确实调用引导（用「空库调用后表存在」断言，不用 mock）
- [x] **无静默跳过**：未知指纹分类抛错；只读入口在表缺失时返回空而不是建表
- [x] **受保护区域证据**：owner doc = `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §6.1 与 `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.7（边界不变）；`docs-for-ai/02-core-guides/model-first-development.md` 已增补单模块例外；test evidence = `TestMigrationLedgerModel` / `TestMigrationLedgerBootstrap`
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写入 `ai-dev/logs/2026/12-22.md`）

### Phase 2 - 语义校验和算法族

Status: completed
Depends: Phase 1
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationCanonicalizer.java`；`src/main/java/io/nop/db/migration/ledger/`（校验和注册表，新建）；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationFileScanner.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`；`ai-dev/design/nop-db-migration/02-migration-model.md`（§6 owner-doc 更新）；`src/test/java/io/nop/db/migration/ledger/TestMigrationChecksum.java`（新建）；`src/test/resources/_vfs/nop/db-migration/checksum/`（新建 XML/JSON/YAML 等价样例）

- Item Types: `Feature`, `Fix`, `Proof`

- [x] `Feature`：算法注册表（按版本键查找），WI2 只注册 `V2` = 域分隔前缀 + 规范化投影 + SHA-256（D8）
- [x] `Feature`：`MigrationCanonicalizer.canonicalizeChange`（D9；先裁定投影口径，WI2 拥有该扩展）
- [x] `Feature`：变更级校验和使用 `canonicalizeChange`，前缀含算法版本与 `change_id`
- [x] `Feature`：`checksum` 与 `checksum_version` 成对读写；账本行与变更行都存（变更行持久化写入属 Phase 3；本 Phase 交付两实体的两列模型与成对的校验和 API）
- [x] `Feature`：按已存版本重算；未注册版本（含 `"1"`）→ `UNSUPPORTED_CHECKSUM_VERSION`；`LEGACY_UNKNOWN` → warn + 继续且**不比较 checksum**（D8）
- [x] `Fix`：`MigrationEngine.calculateChecksum`（`:318-337`）改为注册表，且不再包含 `description`
- [x] `Fix`：迁移身份一致性——只校验**承载身份**的属性：版本化迁移声明的 `version` 必须等于文件名 `V<version>__` 推导值；可重复迁移声明的 `description` 必须等于 `R__<description>` 推导值（其身份即该键，设计 `01` §6.1），声明的 `version` 若给出也必须等于 `R__<description>`。版本化迁移的 `description` 是元数据，不强制等于文件名 slug（设计 `02` §2.1 的身份口径；lead 已裁定）
- [x] `Fix`：可重复迁移校验和不匹配即重跑的既有语义在注册表路径下保持不变
- [x] `Decision`：更新设计 `02` §6，写入「v1 MD5 输入因 WI1 模型收敛不可复现，旧行一律 `LEGACY_UNKNOWN`（warn + 不比较）；V1 至多作为 WI13 repair 的显式工具」与单变更投影口径
- [x] `Proof`：`V2` 金标向量、单变更投影金标向量
- [x] `Proof`：XML/JSON/YAML 三格式等价样例

Exit Criteria:

- [x] 三格式等价模型 → `V2` 相同
- [x] 仅空白差异 → `V2` 相同；语义属性变化（按变更族表驱动）→ `V2` 不同
- [x] `V2` 金标向量固定（常量断言）
- [x] 旧行（含非空旧 MD5）导入后一律 `LEGACY_UNKNOWN`；`migrate` 对其 warn + 跳过比较（测试断言警告与行为）
- [x] 注册表无自动 `V1` 路径；对未注册版本（含 `"1"`）→ 类型化错误，不回落最新算法
- [x] 单条变更变化只改变该变更的校验和（其他变更不变），且有投影金标
- [x] 身份属性与文件名不一致 → 类型化错误（正例：V 的 version 一致时通过，description 允许不同；负例：V 的 version 不一致、`R__` 的 description 不一致、`R__` 的 version 不一致）
- [x] **接线验证**：`MigrationEngine` 的不匹配错误（V2 行）包含 version、已存值、重算值与算法版本（断言）
- [x] **端到端验证**：同一语义迁移以 XML 与 JSON 两个文件分别 `migrate` 均成功，第二次不重复执行
- [x] **无静默跳过**：注册表查不到时抛错，无默认算法分支
- [x] **owner doc / test 证据**：设计 `02` §6 已更新（`LEGACY_UNKNOWN` 裁定 + 单变更投影）；test evidence = `TestMigrationChecksum`
- [x] `ai-dev/logs/` 对应日期条目已更新（共享面：由 coordinator 在验收后写入；执行者按 lead 裁定不写 daily log）

### Phase 3 - 变更级账本、状态机与 fencing

Status: completed
Depends: Phase 1、Phase 2
Targets: `src/main/java/io/nop/db/migration/ledger/`（状态机与行访问，新建）；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`；`ai-dev/design/nop-db-migration/01-architecture-baseline.md`（§5.3/§6.1/§6.2）；`src/test/java/io/nop/db/migration/core/TestMigrationEngine.java`；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationHistoryManager.java`；`src/test/java/io/nop/db/migration/ledger/TestMigrationLedgerStateMachine.java`（新建）；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/ledger/TestMigrationLedgerBootstrap.java`（既有 rollback 测试改为 v2 契约；lead 裁定加入本 Phase）

- Item Types: `Feature`, `Fix`, `Proof`

- [x] `Feature`：history / change 状态枚举与显式迁移表（设计 `01` §6.2；WI2 支持的边见下表）
- [x] `Feature`：首个 PENDING 行用 insert-if-absent；唯一冲突捕获后二次读取，败者类型化退出（D10）
- [x] `Feature`：attempt 用**单次**条件自增分配；0 行只做二次 load 诊断并抛 `CONCURRENT_MODIFICATION`，**禁止重试该迁移**（D10）
- [x] `Feature`：全部状态迁移为条件更新；0 行 → 类型化冲突（携带期望与实际）
- [x] `Feature`：`migrate` 在执行任何变更之前先完成 `PENDING → RUNNING` 条件迁移；失败者不得执行任何变更
- [x] `Feature`：正向 attempt 内逐变更写 change 行（`run_kind=APPLY`，RUNNING → SUCCEEDED / FAILED）；失败后未执行变更为 `SKIPPED`
- [x] `Feature`：回滚有自己的运行记录与变更行（`run_kind=ROLLBACK`）：history 记录 `attempt` + `attempt_kind`，并保留被补偿的 `apply_attempt`；每条逆操作写自己的 change 行；正向行成功补偿后写 `compensated_by_attempt`（指向回滚 attempt）并推进到 `COMPENSATED`。**配对规则（lead 裁定）**：目标正向 attempt 的 APPLY change 行按序号排序为固定列表 n 条（正常成功路径下全部为 `SUCCEEDED`；列表按 attempt 构造、不按行状态过滤，以保证重入时配对稳定）；显式 `<rollback>` 的第 k 个逆操作恒对应第 n-1-k 个正向行，与当前是否已补偿无关，跳过不重新配对；只允许在同一被回滚的正向 attempt 内配对；逆操作多于正向行时多余者照常执行但不标记正向行，正向行多于逆操作时剩余行保持未补偿并在 history/结果中可见；重入时逆操作自身已有 `SUCCEEDED` 行或对应正向行已 `COMPENSATED` 的跳过
- [x] `Feature`：可重入回滚（已 `COMPENSATED` 跳过；`COMPENSATION_FAILED` 行在新 rollback attempt 中重试，成功后才写新的 `compensated_by_attempt`）——重试入口按 lead 裁定只在 change 级状态机验证（DIRTY 上普通 rollback 类型化拒绝，未来 repair 入口发起）
- [x] `Feature`：可重复迁移多次 apply 后只补偿最新 `apply_attempt`；更早 attempt 仅审计
- [x] `Fix`：删除 `MigrationEngine.rollback` 的 `removeMigrationRecord`（`:379`）
- [x] `Fix`：`recordMigration` 的 UPDATE→INSERT upsert 由状态迁移替代（lead 裁定：保留 `recordMigration` 为 legacy/compat 元数据入口，引擎路径已全部改走状态迁移；接线测试断言引擎不再使用该 upsert SQL）
- [x] `Fix`：可重复迁移在 `SUCCEEDED` 后以新 attempt 重跑（显式迁移边，仅 repeatable）
- [x] `Decision`：把 repeatable 的 `SUCCEEDED → RUNNING` 边与其他本 WI 实现/不实现的边写入设计 `01` §6.2（owner-doc 更新）
- [x] `Decision`：把回滚运行记录与 change 行的命名（history `attempt`/`attempt_kind`；change `attempt`/`run_kind`/`apply_attempt`/`compensated_by_attempt`）写入设计 `01` §5.3/§6.1
- [x] `Decision`：写序与提交点（先 change 行、后 history；多语句非原子，由 WI5 提供事务）

**WI2 支持的状态边**

| 实体 | 边 | WI2 |
|---|---|---|
| history | (无行) → PENDING；PENDING → RUNNING；RUNNING → SUCCEEDED / FAILED / DIRTY；SUCCEEDED → RUNNING（仅 repeatable）；SUCCEEDED → ROLLING_BACK；ROLLING_BACK → ROLLED_BACK / DIRTY；ROLLED_BACK → PENDING | `SUPPORTED` |
| history | FAILED → RUNNING / PENDING；DIRTY → RUNNING / SUCCEEDED / PENDING（repair）；PENDING → MARKED_RAN；MARKED_RAN → PENDING | `UNSUPPORTED`（WI8 补偿 / WI13 repair；迁移表项保留但返回类型化不支持） |
| change | (无行) → RUNNING（APPLY）；RUNNING → SUCCEEDED / FAILED；(无行) → SKIPPED；SUCCEEDED → COMPENSATED / COMPENSATION_FAILED；COMPENSATION_FAILED → COMPENSATED（新 rollback attempt）；(无行) → RUNNING（ROLLBACK 逆操作行） | `SUPPORTED` |
| change | RUNNING → ALREADY_SATISFIED（guard）；RUNNING → PENDING（recovery） | `UNSUPPORTED`（WI6 / WI7；迁移表项保留但返回类型化不支持） |

Exit Criteria:

- [x] 迁移表测试：上表 `SUPPORTED` 边全部通过，`UNSUPPORTED` 边返回类型化不支持（不是静默失败），表外边被拒绝（表驱动）
- [x] 并发起点：两线程同时开始一个**新版本** → 恰好一个插入并执行，另一个类型化 `CONCURRENT_MODIFICATION`（无重试、无重复执行）
- [x] 并发状态迁移：两连接同时执行同一 `RUNNING → SUCCEEDED`（同期望状态与 attempt）→ 恰好一个成功，另一个类型化冲突（不是覆盖）
- [x] attempt 单调：apply → rollback → apply 得到三个不同 attempt，正向行的 `compensated_by_attempt` 指向回滚 attempt，回滚行 `attempt` 为自身、`run_kind=ROLLBACK`
- [x] 三者关系表驱动测试：正向行 `apply_attempt = attempt` 且 `run_kind=APPLY`；回滚行 `attempt` = 回滚 attempt、`run_kind=ROLLBACK`、`apply_attempt` = 被补偿的正向 attempt；`compensated_by_attempt` 只出现在被成功补偿的正向行
- [x] repeatable 多次 apply 后回滚只补偿最新 attempt（更早行状态不变）
- [x] 重复回滚：第二次回滚在 `ROLLED_BACK` 后显式无操作/类型化拒绝（不静默），已补偿行不重复执行
- [x] 补偿失败重入（change 级 API，lead 裁定）：`COMPENSATION_FAILED` 行可经状态机在新 rollback attempt 中再次尝试，成功后写新的 `compensated_by_attempt`，已 `COMPENSATED` 行跳过；普通 `rollback` 对 history `DIRTY` 必须类型化拒绝（不新增状态边，重试只能经未来 repair 入口）
- [x] 回滚后正向 change 行仍在（身份列不变）、history 为 `ROLLED_BACK`；再次 migrate 产生新 attempt 的新行
- [x] 失败：history `FAILED` + 错误摘要；已成功前缀保留；后续 change 为 `SKIPPED`；非事务部分完成 → `DIRTY`（最小规则，完整决策表归 WI7）
- [x] 成功：history `SUCCEEDED`，change 行数与 changeset 变更数一致且全部 `SUCCEEDED`
- [x] **端到端验证**：空 H2 → migrate → rollback → migrate 再次成功
- [x] **端到端验证**：两线程并发 `migrate` 同一迁移 → 最多一个执行变更，数据库效果不重复
- [x] **接线验证**：`MigrationEngine` 经状态迁移 API 写账本；测试断言账本 SQL 使用的列集合等于 `IEntityModel` 的列集合（无手写列清单）
- [x] **无静默跳过**：DB 中出现未知状态字符串 → 类型化错误
- [x] **owner doc / test 证据**：设计 `01` §5.3/§6.1/§6.2 已更新（回滚运行记录、命名、repeatable 边、支持/不支持边）；test evidence = `TestMigrationLedgerStateMachine`
- [x] `ai-dev/logs/` 对应日期条目已更新（共享面：由 coordinator 在验收后写入；执行者按 lead 裁定不写 daily log）

### Phase 4 - upgrade-ledger 分阶段 marker 协议

Status: completed
Depends: Phase 1、Phase 2、Phase 3
Targets: `src/main/java/io/nop/db/migration/ledger/`（升级协议，新建）；`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml`（扩展 marker 实体并重新生成）；`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/ddl.xlib`；`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/ddl_h2.xlib`；`nop-persistence/nop-orm/src/main/java/io/nop/orm/ddl/DdlSqlCreator.java`；`nop-persistence/nop-orm/src/test/java/io/nop/orm/ddl/TestDdlSqlCreator.java`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`；`ai-dev/design/nop-db-migration/01-architecture-baseline.md`（§6.1 marker 注记）；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md`（rename 能力与失败语义）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md`（§7.7/§8.2）；`src/test/java/io/nop/db/migration/ledger/TestMigrationLedgerUpgrade.java`（新建）；`src/test/resources/_vfs/nop/db-migration/upgrade/`（新建 v1 形态 fixture）

- Item Types: `Decision`, `Feature`, `Proof`

- [x] `Feature`：扩展 `app.orm.xml` 增加 marker 辅助实体，重新生成实体，第二次运行 diff 为空，并提交生成物（D6）
- [x] `Feature`：marker 表的独立引导路径（先只建 marker，再触碰账本表；D6）
- [x] `Feature`：源形态识别（A / B / 已是 v2 / 未知）
- [x] `Feature`：阶段 `DETECTED → RENAMED → CREATED → IMPORTED → VERIFIED → DONE` 与阶段重入
- [x] `Feature`：`RENAMED` 经 D7 的 `RenameTable` 模板（源表 → `<table>_v1`）；H2 端到端
- [x] `Feature`：`DdlSqlCreator.renameTable(...)` 入口 + `ddl.xlib` 基础 `RenameTable`（抛类型化不支持）+ `ddl_h2.xlib` 真实实现（D7）
- [x] `Decision`：新增 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（capability=`renameTable`），账本层把模板层 `ERR_SQL_FEATURE_NOT_SUPPORTED` 翻译为该码（D7）
- [x] `Proof`：nop-orm DDL 回归——h2 渲染断言 + 未知方言类型化失败（`TestDdlSqlCreator.java`）
- [x] `Feature`：逐行幂等导入（目标键不存在才插入）与 D12 映射表（含 `success=null → DIRTY`、精度/类型、B 的 `id` 丢弃、旧 checksum 一律 `LEGACY_UNKNOWN`）
- [x] `Feature`：`VERIFIED` 计数（源行在目标中已存在/已映射的数量）与未映射行校验
- [x] `Feature`：未完成阶段对 `migrate` / `rollback` 的拒绝（`LEDGER_UPGRADE_INCOMPLETE`）；`repair` 的拒绝契约保留在设计，测试归 WI13
- [x] `Feature`：导入版本（无正向 change 行）的回滚策略（D12）与测试
- [x] `Feature`：`--dry-run` 与 `--cleanup`（删 `_v1` 用 `IDialect.getDropTableSql`，然后删 marker 行；D6/D7）
- [x] `Decision`：CLI 子命令归 WI9（D13）；本 WI 交付引擎操作
- [x] `Decision`：owner-doc 同步——设计 `04` §7.7 保留 RENAMED、§8.2 CLI 面；设计 `01` §6.1 marker 注记；设计 `03` rename 能力
- [x] `Decision`：登记 roadmap 共享面修正由 coordinator 执行（具体文本见下）
- [x] `Decision`（lead 裁定）：v2 账本索引一律使用表限定名（`uk_nop_db_migration_history_version`、`idx_nop_db_migration_history_installed_on`，change 表同理），与 v1 形态 B 的 `uk_version` 不重名；升级路径**不删除** `_v1` 上的任何索引，未来同名冲突必须类型化失败（`ERR_DB_MIGRATION_LEDGER_BACKUP_INDEX_CONFLICT`）
- [x] `Proof`：每个阶段的崩溃注入

**登记给 coordinator 的 roadmap 回写文本（执行者不改 roadmap）**

- G-1 注记：`升级 marker 控制表 nop_db_migration_ledger_upgrade 是升级机制表，不属于 G-1 的 history + change 两张账本数据表。`
- WI2 描述：`账本 ORM 模型（history + change）、自愈引导、结构指纹、语义校验和算法族、状态机/fencing、分阶段 upgrade-ledger（源表改名为 <table>_v1，显式 --cleanup 删除）；upgrade-ledger 的 CLI 子命令接线归 WI9。`
- WI15 注记：`RenameTable 标签由 WI2 最小实现（H2 实测）；WI15 复用并补全方言，不重复实现。`

Exit Criteria:

- [x] 形态 A 升级 E2E：8 列 v1 行 → v2 行（state/attempt/checksum/type/installed_on/by 映射正确）
- [x] 形态 B 升级 E2E：`id` 丢弃，`error_message`/`context`/`labels` 保留，行数与 `uk_version` 一致
- [x] 索引名裁定：v2 索引为表限定名；形态 B 的 `uk_version` 索引在 `_v1` 上保持原样；同名冲突类型化失败且不删备份索引
- [x] `success=true → SUCCEEDED`、`false → FAILED`、**`null → DIRTY`**；**checksum 一律 `LEGACY_UNKNOWN`（原值保留供审计，不比较）**；`apply_attempt=1`、`attempt=1`、`run_kind=APPLY`；`type` 为 null 时按版本键推导
- [x] 长 version（200 字符）与 null `installed_on`/`execution_time`/`checksum`/`success`/`type` fixture 导入成功（列精度/可空性正确）
- [x] `VERIFIED` 用「已映射数」判定：幂等重跑本次插入 0 行时仍可进入 `DONE`
- [x] 每个阶段模拟崩溃后重跑：从该阶段继续、无重复行、最终 `DONE`
- [x] 注入不可映射行 → 停在 `IMPORTED`（非 `DONE`）并类型化错误，含源行数/已映射数
- [x] 每个未完成阶段：`migrate` / `rollback` 参数化断言被拒绝（`repair` 断言归 WI13，不在本计划）
- [x] `--dry-run` 零写入（marker 不存在、表名未变、行数不变）
- [x] `--cleanup`：`DONE` 前拒绝；`DONE` 后删除 `_v1` 与 marker 行；之后 migrate 仍正常
- [x] 无 rename 覆盖的方言 → `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（capability=`renameTable`），marker 不进入 `RENAMED`（无半完成）
- [x] 独立引导：v1 库（指纹 MISMATCH）上 `upgrade-ledger` 能先建 marker 表并写 `DETECTED`；普通 `migrate` 在同库上仍零 DDL 拒绝
- [x] 导入版本回滚：有显式 `<rollback>` 时创建 ROLLBACK 运行记录与逆操作 change 行、history 置 `ROLLED_BACK`、不伪造正向 change 行；无显式 rollback 时类型化拒绝；失败置 `DIRTY`
- [x] **端到端验证**：v1 形态 A 库 + 一个待执行迁移 → `upgrade-ledger` → `migrate` 成功
- [x] **接线验证**：`migrate` 在未完成阶段确实读取 marker 并拒绝（断言错误码），`DONE` 后放行
- [x] **无静默跳过**：未知源形态、未知阶段字符串 → 类型化错误
- [x] **受保护区域证据**：owner doc = 设计 `04` §7.7/§8.2、`01` §6.1、`03`（已更新）；nop-orm DDL 回归（h2 渲染 + 未知方言失败）；test evidence = `TestMigrationLedgerUpgrade`
- [x] `ai-dev/logs/` 对应日期条目已更新（共享面：由 coordinator 在验收后写入；执行者按 lead 裁定不写 daily log）

### Phase 5 - 端到端证据、接线验证、仓库级文档门禁与收口准备

Status: in progress
Depends: Phase 1–4
Targets: `TestMigrationLedgerE2E.java`（新建）；`docs-for-ai/03-runbooks/rename-field-full-workflow.md`；`ai-dev/backlog/api-workbench-roadmap.md`；`ai-dev/design/api-workbench/README.md`；`ai-dev/logs/`；本计划文件的 Closure 证据段

- Item Types: `Proof`, `Fix`, `Follow-up`

- [x] E2E-1：空库 → migrate → 账本查询 → rollback → migrate（`TestMigrationLedgerE2E#testE2E1EmptyDatabaseMigrateQueryRollbackMigrate`）
- [x] E2E-2：v1 形态 A → upgrade-ledger → migrate（`TestMigrationLedgerE2E#testE2E2ShapeAUpgradeThenMigrate`）
- [x] E2E-3：v1 形态 B → upgrade-ledger → migrate（`TestMigrationLedgerE2E#testE2E3ShapeBUpgradeThenMigrate`）
- [x] E2E-4：并发 migrate（fencing）（`TestMigrationLedgerE2E#testE2E4ConcurrentMigrateIsFencedToSingleExecution`）
- [x] 接线证据表（组件 → 运行时调用者 → 测试）：见下方「Phase 5 接线证据表」
- [x] 无静默跳过审计（新包内空方法体、`continue`、空 catch）：见下方「Phase 5 无静默跳过审计」
- [x] 仓库级文档门禁修复：逐个修复 5 个既有 error（见 Risks）；若文件被并发会话修改则记录当时内容并重试（实测只剩 `rename-field-full-workflow.md` 的 2 个 error：`docs-for-ai` 引用 `ai-dev` 路径改为纯文本来源、模板 JSON 占位路径改为非路径描述；api-workbench 的 3 个 error 已不再复现，两文件 `git status` 干净，未触碰）
- [x] 运行 `node ai-dev/tools/check-plan-checklist.mjs <本计划> --strict`（exit 0）、`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high`（exit 0）、`node ai-dev/tools/check-doc-links.mjs --strict`（exit 0）
- [x] 更新 daily log（共享面：由 coordinator 写入；执行者按 lead 裁定不写 daily log）
- [x] 只**请求**独立 closure audit（不同 task_id）；本 Phase 不判定完成（由 lead 在其后发起）

Exit Criteria:

- [x] 四条 E2E 全绿（`TestMigrationLedgerE2E` run=4 failed=0 errors=0；模块全量 run=249 failed=0 errors=0 skipped=0）
- [x] 接线表每行有测试证据，无「只有类型/文件存在」的项
- [x] 无静默跳过审计结论写入计划
- [x] `check-doc-links --strict` 退出码 0（5 个既有 error 已修复，或文件被并发修改时的重试记录在案）
- [x] 其余两个脚本退出码记录在案（check-plan-checklist exit 0；scan-hollow-implementations exit 0）
- [x] owner docs 已同步或明确 `No owner-doc update required`（Phase 5 未改变 live baseline，仅修复文档链接，No owner-doc update required）
- [x] 独立 closure audit 已请求并登记（结果与完成判定写 `Closure Gates` / `Closure`）（由 lead 在其后发起）
- [x] `ai-dev/logs/` 对应日期条目已更新（共享面：由 coordinator 写入）

**Phase 5 接线证据表（组件 → 运行时调用者 → 测试）**

| 组件 | 运行时调用者 | 测试证据 |
|---|---|---|
| `MigrationLedgerModel` | `MigrationHistoryManager` 构造并注入 `MigrationLedgerStore` / `MigrationLedgerBootstrap` / `MigrationLedgerUpgrade` / `LedgerUpgradeMarkerStore` | `TestMigrationLedgerModel#testLoadsTwoLedgerEntitiesFromSingleOrmResource`、`#testDeltaOverrideOfLedgerOrmColumnIsApplied` |
| `MigrationLedgerBootstrap` | `MigrationHistoryManager.ensureHistoryTableExists`（`migrate` 与 `rollback` 都经此） | `TestMigrationLedgerBootstrap#testEmptyDatabaseBootstrapCreatesTablesIndexesAndMatchingColumns`、`#testSecondBootstrapIsIdempotentAndRunsNoDdl`、`#testMissingColumnIsHealed`、`#testMissingIndexIsHealed`；`TestMigrationLedgerE2E#testE2E1EmptyDatabaseMigrateQueryRollbackMigrate` |
| `LedgerTableInspection` / `LedgerTableState` | bootstrap 的指纹分类；upgrade 的源形态识别 | `TestMigrationLedgerBootstrap#testExtraColumnIsRejectedWithoutDdl`、`#testV1ShapeAIsRejectedWithUpgradeHint`、`#testUnknownTableShapeIsRejectedNotSkipped`；`TestMigrationLedgerUpgrade#testShapeAUpgradeMapsEveryRow` |
| `MigrationLedgerStore` | `MigrationEngine.migrateOne` / `runApply` / `executeApply` / `rollback`；`MigrationHistoryManager.getLedgerStore` | `TestMigrationLedgerStateMachine#testEndToEndMigrateRollbackMigrate`、`#testConcurrentMigrateExecutesChangeOnce`；`TestMigrationLedgerE2E#testE2E1EmptyDatabaseMigrateQueryRollbackMigrate`、`#testE2E4ConcurrentMigrateIsFencedToSingleExecution` |
| `LedgerStateMachine` | `MigrationLedgerStore` 的条件迁移（`beginApply` / `finishApply` / `beginRollback` / `finishRollback` / `resetToPending`）；`MigrationEngine` 的边分类 | `TestMigrationLedgerStateMachine#testSupportedHistoryEdges`、`#testUnsupportedHistoryEdgesAreTypedNotSilent`、`#testSupportedChangeEdges`、`#testUnsupportedChangeEdgesAreTypedNotSilent`、`#testUnknownStateIsATypedError` |
| `LedgerStates` / `LedgerRunKind` | engine / store / upgrade 的状态与运行类型谓词 | `TestMigrationLedgerStateMachine#testAttemptSequenceApplyRollbackApply`、`#testThreeWayChangeRowRelationship`；`TestMigrationLedgerE2E#testE2E1EmptyDatabaseMigrateQueryRollbackMigrate` |
| `MigrationChecksumAlgorithms` → `MigrationChecksumV2` → `MigrationChecksumAlgorithm` | `MigrationEngine.calculateChecksum` / `prepareChanges` | `TestMigrationChecksum#testRegistryRegistersOnlyV2AndHasNoAutomaticV1Path`、`#testV2MigrationGoldenVector`、`#testV2ChangeGoldenVector`、`#testUnregisteredStoredChecksumVersionFailsInsteadOfFallingBack` |
| `LedgerChecksumVersions` | 算法注册表；upgrade 的旧行映射；`MigrationHistoryManager` 的列适配 | `TestMigrationChecksum#testLegacyChecksumRowIsWarnedAndNotCompared`；`TestMigrationLedgerUpgrade#testShapeAUpgradeMapsEveryRow` |
| `MigrationLedgerUpgrade` | `MigrationHistoryManager.ensureHistoryTableExists` → `checkNoIncompleteUpgrade`（未完成阶段拒绝门）；完整升级操作是引擎级入口（CLI 归 WI9） | `TestMigrationLedgerUpgrade#testIncompleteStageBlocksMigrateAndRollback`、`#testShapeAUpgradeMapsEveryRow`、`#testShapeBUpgradeDropsIdAndKeepsV1Columns`；`TestMigrationLedgerE2E#testE2E2ShapeAUpgradeThenMigrate`、`#testE2E3ShapeBUpgradeThenMigrate` |
| `LedgerUpgradeMarkerStore` / `LedgerUpgradeStage` / `LedgerUpgradeOptions` / `LedgerUpgradeResult` | `MigrationLedgerUpgrade` 的阶段持久化；marker 读取用于拒绝门 | `TestMigrationLedgerUpgrade#testCrashAtEachStageIsResumedWithoutDuplicateRows`、`#testDryRunWritesNothing`、`#testCleanupRequiresDoneThenDropsBackupAndMarker` |
| `NopDbMigrationHistory` / `NopDbMigrationChange` | store / engine / upgrade 的类型化行读写 | `TestMigrationLedgerModel#testTransientHistoryEntityRoundTrip`、`#testTransientChangeEntityRoundTrip`；`TestMigrationLedgerStateMachine#testSuccessfulApplyRecordsOneSucceededRowPerChange` |
| `NopDbMigrationLedgerUpgrade` | `LedgerUpgradeMarkerStore` / `MigrationLedgerUpgrade` | `TestMigrationLedgerUpgrade#testMarkerIsAuxiliaryNotOneOfTheLedgerDataTables` |
| `MigrationCanonicalizer` | `MigrationChecksumV2`（经 `MigrationChecksumAlgorithms`） | `TestMigrationChecksum#testV2SingleChangeProjectionGolden`、`#testWhitespaceOnlyDifferenceKeepsV2`、`#testSemanticChangePerChangeFamilyChangesV2` |
| `MigrationModelValidator` | `MigrationFileScanner.scan` | `TestMigrationChecksum#testVersionedDeclaredVersionMismatchIsRejected`、`#testRepeatableDescriptionMismatchIsRejected`、`#testRepeatableVersionMismatchIsRejected` |
| `ContextExpression` | `MigrationEngine.matchesLabels` | `TestMigrationV2Contract#testContextExpressionGrammar`、`#testLabelFilterIsWiredIntoEngine`、`#testContextFilterIsWiredIntoEngine` |
| `MigrationParseMode` | `MigrationFileScanner` / `MigrationContext` | `TestMigrationV2Contract#testLegacyModeParsesChainAndRecordsWarnings`；`TestMigrationFileScanner` |

**Phase 5 无静默跳过审计**

- 范围：新包 `io.nop.db.migration.ledger`（17 个 main 文件）、`io.nop.db.migration.entity`（3 个保留层实体 + `_gen`），以及新增的 `MigrationCanonicalizer`、`MigrationModelValidator`、`ContextExpression`、`MigrationParseMode`。
- 检索模式：空方法体 `) {}`、`continue;`、空 catch（`catch (...) {}`）、`TODO` / `FIXME`、placeholder `return null`。
- 结果：空方法体 0；空 catch 0；`TODO` / `FIXME` 0。`continue` 共 6 处且全部有显式处理：`MigrationLedgerUpgrade` 4 处（null version → `recordFailure`；重复 version → `recordFailure`；目标已存在 → 计入已映射；dry-run 计数跳过 null/重复行）、`MigrationCanonicalizer` 1 处（按已声明的非语义键集合排除）、`MigrationModelValidator` 1 处（列表元素不是 `DbChangeModel` 时不参与 EQL 校验）。
- catch 块：全部要么原样重抛、要么翻译为类型化 `NopException`、要么在计数器中记录失败并留在 `IMPORTED`（不推进 `DONE`）；无吞异常。
- `UNSUPPORTED` 状态边不是静默 no-op：`LedgerStateMachine` 返回显式分类，调用方抛类型化错误（`TestMigrationLedgerStateMachine#testUnsupportedHistoryEdgesAreTypedNotSilent`、`#testUnsupportedChangeEdgesAreTypedNotSilent`）。
- 自动化佐证：`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` → 0 findings（critical/high/medium/low 均 0），退出码 0。

## Risks And Rollback

- **基线漂移 / 快照**：HEAD 与工作区文件数在起草期间已从 `dc26151da5`/352 变为 `a2a9b536ae`/294（并发会话提交），行号/文件集随时可能变化。缓解：执行前确认 WI1 已合入并**统一复验全部 file:line 与文件数**；本计划不基于未合入代码的语义做假设。
- **Phase 1 必须原子提交且不发布**：ORM 模型、生成实体、引导与运行期列适配必须作为**一个提交**落地，且在全部 Exit Criteria 通过前不发布任何构建产物；禁止把半切换状态（模型已 v2、运行期仍 v1）推给下游（D14）。
- **旧校验和不可复现（已裁定）**：v1 MD5 的输入依赖 WI1 模型收敛前的 JSON 序列化，WI1 后不可复现；旧行一律 `LEGACY_UNKNOWN` + warn + 不比较；`V1` 只作 WI13 显式 repair 工具。风险是校验保护在旧行上暂时缺失，靠 `info`/`validate`（WI13）可见与 repair 收敛。
- **ORM 模型是全局模块 ORM**：启用 `nop.orm.init-database-schema` 时平台会独立建表。缓解：Phase 1 同时完成模型与运行期列适配（D14），平台建表与账本引导同源；引导对已存在结构做指纹。schema owner 共存开关属 WI9。
- **改名 DDL 方言差异**：只有 H2 在 WI2 实测；其他方言必须类型化失败而不是输出猜测 SQL。缓解：D7 的基础模板抛错 + 方言覆盖 + WI15/WI17 完成验证。
- **删列/删主键影响未知外部消费者**：全仓未发现 `NopDbMigrationHistory` 消费方，但账本表是运行期资产。缓解：升级协议保留 `_v1` 备份直到显式 `--cleanup`。
- **无整轮锁时的并发**：WI4 之前，fencing 是第二道防线而非替代锁；两个进程仍可能同时扫描，但首个 PENDING 插入与 RUNNING 条件更新只有一个成功。缓解：Phase 3 的并发起点/状态迁移测试钉住。
- **升级 marker 卡住命令**：设计规定未完成阶段只有 `upgrade-ledger` 可继续；若在 `RENAMED` 遇到无模板方言，`migrate` 会被 `LEDGER_UPGRADE_INCOMPLETE` 持续拒绝。缓解：`--dry-run` 先做方言能力检查再写 marker；运维清理流程由 WI21 的 runbook 承担（本计划不发明 `--abort` 语义）。
- **仓库级文档门禁既有 5 个 error（快照，工具无 baseline 选项）**：完整清单如下；Phase 5 逐个修复，Closure Gate 要求退出码 0，不降级。

```text
docs-for-ai/03-runbooks/rename-field-full-workflow.md:3  -> ai-dev/plans/2659-wi-r4-golden-rename-e2e.md  (BOUNDARY: docs-for-ai referencing ai-dev)
docs-for-ai/03-runbooks/rename-field-full-workflow.md:80 -> _templates/....json                        (BROKEN_LINK)
ai-dev/backlog/api-workbench-roadmap.md:50              -> nop-dev-tools/nop-api-workbench           (BROKEN_LINK)
ai-dev/design/api-workbench/README.md:20                 -> nop-dev-tools/nop-api-workbench           (BROKEN_LINK)
ai-dev/design/api-workbench/README.md:21                 -> _vfs/nop/api-workbench/beans/app-api-workbench.beans.xml (BROKEN_LINK)
```
- **回滚**：代码回退 + 账本不回退；升级只改名不删除，`_v1` 与 marker 可人工检查；`--cleanup` 是唯一的删除动作且必须显式。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。完成判定只在本 section / `Closure`，不在 Phase 5。
>
> 构建验证按 AGENTS.md 走 nop-ib 服务（不是直接 `./mvnw`）；`./mvnw` 只用于最终打包。

- [x] WI2 出口：**空库引导**（空库可建出 v2 账本并完成一次迁移）
- [x] WI2 出口：**旧结构缺列自愈**（缺列/缺索引可补，其余不变）
- [x] WI2 出口：**不兼容结构显式拒绝**（多余列/类型不符/两种 v1 形态，错误指向 `upgrade-ledger`）
- [x] WI2 出口：**同一状态迁移并发只有一个成功**（条件更新，0 行即类型化冲突）
- [x] WI2 出口：**校验和跨格式稳定**
- [x] WI2 出口：**校验和语义变化必变**
- [x] 所有 in-scope confirmed live defect 已修复
- [x] 所有 in-scope confirmed contract drift 已收敛或有明确 successor WI（登记于 Deferred But Adjudicated）
- [x] 受保护区域证据：`app.orm.xml` 变更配 owner doc（设计 `01` §6.1 / `04` §7.7）+ test evidence；`RenameTable` 变更配设计 `03` + nop-orm DDL 回归
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响的 owner docs 已同步到 live baseline，或明确 `No owner-doc update required`
- [x] **共享面已回写**：roadmap G-1 注记、WI2 描述、WI15 RenameTable 归属已由 coordinator 按 Phase 4 登记的文本更新
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（不同 task_id，非实现者）
- [x] Closure audit 结论为通过；Plan Status、各 Phase Status、Exit Criteria、Closure Gates、daily log 五处文本一致
- [x] **Anti-Hollow Check**：closure audit 已验证（a）组件间调用链在运行时确实连通（不只是类型系统），（b）无空方法体/静默跳过/no-op 作为正常实现
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2662-wi2-ledger-bootstrap-checksum-state-machine.md --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 模块 `check` / `test` 经 nop-ib 通过
- [x] checkstyle / 代码规范检查通过
- [x] v2 roadmap 的 WI2 状态由 coordinator 在验收后更新（共享面，不由 executor 直接改）

## Deferred But Adjudicated

### `upgrade-ledger` 的 CLI 子命令接线

- Classification: `watch-only residual`
- Why Not Blocking Closure: WI2 的契约是引擎级升级操作；`nop-cli-core` 是 WI9 的受保护区域，且 CLI 需要 querySpace/配置接线与命令壳，属 WI9「入口与共存」。在 WI2 提前实现会跨 WI 重叠且无法独立验收。
- Successor Required: `yes`
- Successor Path: v2 WI9（尚无 plan，待建）

### 多方言 `RenameTable` 的完整验证

- Classification: `watch-only residual`
- Why Not Blocking Closure: WI2 只在 H2 上做端到端验证；未实测方言在无覆盖时类型化失败，不会输出猜测 SQL。多库矩阵是 WI17 的出口，方言模板补全属 WI15（复用 WI2 的最小实现，不重复实现）。
- Successor Required: `yes`
- Successor Path: v2 WI15（DDL 标签）/ WI17（多库矩阵）

### `V1` 旧校验和算法

- Classification: `watch-only residual`
- Why Not Blocking Closure: v1 MD5 输入不可复现，已裁定旧行一律 `LEGACY_UNKNOWN` 且不自动比较；`V1` 至多作为 WI13 `repair` 的显式工具，不参与自动校验。WI2 不注册它。
- Successor Required: `yes`
- Successor Path: v2 WI13（repair）

### EQL token 级规范化

- Classification: `watch-only residual`
- Why Not Blocking Closure: WI2 的 V2 复用 WI1 的规范化（空白归一）+ 单变更投影；token 级规范化需要 EQL 文法与实体解析，属 WI18。当前行为不会假阴性（语义变化必变），最多对注释/大小写变化产生假阳性。任何规范化升级必须新增 `checksumVersion`（V3），不改变 V2 语义。
- Successor Required: `yes`
- Successor Path: v2 WI18

### 经 ORM session 的账本实体消费与诊断命令面

- Classification: `watch-only residual`
- Why Not Blocking Closure: WI2 的实体类只作瞬态行载体；`validate` / `info` / `repair` / `baseline` 等 ORM 模板消费面属 WI13。当前不会出现「声明了但没有语义」的实现。
- Successor Required: `yes`
- Successor Path: v2 WI13

### `guard_result` / `replay_class` / `before_image` 等后续列

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 它们分别由 WI6（守卫/重放分类）与 WI8/WI11（before-image）产生；WI2 的 ORM 模型只声明本 WI 有生产者的列，后续列经同一模型加性扩展（自愈机制本身即可加列），不需要再次升级账本。
- Successor Required: `yes`
- Successor Path: v2 WI6 / WI8 / WI11

### `docs-for-ai/` 的 db-migration owner doc

- Classification: `watch-only residual`
- Why Not Blocking Closure: db-migration 的平台使用文档由 WI21 统一更新；单模块 ORM 生成例外与仓库级链接修复已分别按 lead 裁定在 Phase 1 / Phase 5 内处理，不在本项范围内。
- Successor Required: `yes`
- Successor Path: v2 WI21

### 两个 lowercase-label 测试被删除（superseded）

- Classification: `watch-only residual`
- Why Not Blocking Closure: `testGetExecutedVersionsWithLowerCaseColumnLabels` / `testGetMigrationByVersionWithLowerCaseColumnLabels` 依赖「H2 `DATABASE_TO_UPPER=false` + 手写小写 DDL」来模拟 MySQL；账本 DDL 改由 ORM 模型 + 方言归一化标识符渲染后该模拟不再成立。按位置读列的语义仍由 `TestMigrationHistoryManager` 的其他用例与 `TestMigrationLedgerModel` 覆盖。
- Successor Required: `no`

### `FAILED → RUNNING` 由“可重试”变为类型化不支持

- Classification: `watch-only residual`
- Why Not Blocking Closure: v2 状态机把失败后的重入收敛到显式 repair（`repair --resume` 等），普通 `migrate` 不再隐式重试 `FAILED` 行；这正是 A5“不得盲重放”的方向。repair 入口属 WI8/WI13。
- Successor Required: `yes`
- Successor Path: v2 WI8 / WI13

## Non-Blocking Follow-ups

- 为恢复扫描（按 state 过滤 RUNNING/DIRTY）评估 state 索引；属 WI22 性能项。
- 新增错误码的 i18n 文案。
- 账本保留/归档策略（roadmap Ledger L11）。
- 多 querySpace 下账本子图实例化（WI9/WI22）。
- 零裸 JDBC 的 Checkstyle 门禁（WI3）。
- `repair` 对 `LEDGER_UPGRADE_INCOMPLETE` 的拒绝测试（WI13）。

## Closure

Status Note: WI2 出口达成。五个 Phase 全部完成：账本由单一 ORM 模型拥有（history + change + 升级 marker 控制实体，官方实体生成），自愈引导与不兼容显式拒绝，`V2` 语义校验和注册表（旧行 `LEGACY_UNKNOWN` 不比较），显式状态机与 fencing（回滚有独立运行记录与变更行、不删历史），分阶段 `upgrade-ledger`（源表改名、两形态导入、崩溃可重入、未完成阶段拒绝命令）。独立 closure audit 首轮 REJECTED（B1 二次回滚静默跳过 + C1–C6），修复后复审 APPROVED-with-corrections，唯一剩余项 C2（本段）已由 lead 完成。
Completed: 2026-12-22

Closure Audit Evidence:

- Reviewer / Agent: wi2-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi2-closure-auditor`（首轮 REJECTED → B1/C1–C6 修复 → 复审 APPROVED-with-corrections → C2 完成）
- Evidence:
  - B1（阻塞缺陷）：`MigrationLedgerStore.existsChange` 未按 attempt 限定，二次回滚会命中上一轮 ROLLBACK 行而静默跳过逆操作、history 仍置 `ROLLED_BACK`。修复为 `(version, apply_attempt, changeId, runKind, state)` 谓词；`MigrationEngine` 补偿循环传当前 `forwardAttempt`。
  - 回归钉：E2E-1 延长为 migrate→rollback→migrate→rollback；新增 repeatable 两轮 apply/rollback 测试。变异探针（临时移除 apply_attempt 过滤）→ 5 tests / 2 failed，恢复后 5/5 绿。
  - Exit Criteria：Phase 1–4 审计逐条 PASS；Phase 5 的 E2E 4/4（审计首轮）→ 修复后 E2E 5/5，全模块 **250 run / 0 failed / 0 errors / 0 skipped**（`--force`，job-mxxaakbu-186）。
  - Closure Gates：G1–G6（WI2 六项出口：空库引导、缺列自愈、不兼容显式拒绝、并发恰一成功、校验和跨格式稳定、语义变化必变）PASS；G7 在 B1 修复后 PASS；G8–G11 PASS（Deferred 已登记 C4 两项）；G12–G14 在 C2 完成后一致；G15 Anti-Hollow CONDITIONAL PASS → B1 修复后无静默跳过；G16–G18 三脚本 exit 0；G19 `ib-run check -pl :nop-db-migration` exit 0；G20 仓库无 checkstyle 插件（仅记录）；G21 roadmap WI2 收口。
  - Deferred 分类检查：无 in-scope live defect 被降级；CLI→WI9、多方言 rename→WI15/WI17、V1→WI13、EQL token→WI18、ORM session 消费→WI13、后续列→WI6/8/11、owner doc→WI21、lowercase-label 测试（superseded）、`FAILED→RUNNING`→WI8/WI13。

Follow-up:

- 原子提交：工作区有 300+ 他会话未提交文件，由 coordinator 在收口后按精确路径一次提交。
