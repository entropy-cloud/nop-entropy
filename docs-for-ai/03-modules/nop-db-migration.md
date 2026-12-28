# nop-db-migration — 数据库 Schema 迁移引擎

## 模块定位

nop-db-migration 是平台的数据库 schema 演进引擎：以版本化迁移文件（`migration.xdef` 模型）为输入，提供迁移执行、回滚、校验、账本管理与迁移文件生成能力。使用者有三个入口：

- **引擎 facade**：`MigrationEngine`（Java API，嵌入应用运行时调用）；
- **CLI**：`nop-cli` 的 `db-migration` 命令族（运维/离线操作）；
- **启动集成**：`DbMigrationStartupInitializer`（应用启动时按配置自动执行迁移路径）。

设计决策（架构基线、迁移模型、方言与 DDL、执行恢复与运维四篇规范性设计文档，位于 AI 开发记录区 design 目录的 nop-db-migration 子目录，编号 00-04）是各主题的权威 owner；本页只写使用面结论，不复制设计内容。

## 命令面速查

引擎 facade（Java API）公开 11 个方法（10 个命令面：migrate/validate/info/plan/baseline/repair/rollback 及其重载与 dry-run；`rollback` 有版本键与选择集两个重载），锚点：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`（行号为 2026-12-27 实测）：

| 方法 | 行 | 用途 |
|------|----|------|
| `migrate(MigrationContext)` | :666 | 执行迁移到最新版本 |
| `migrateDryRun` | :708 | 干跑：只生成执行计划不落库 |
| `validate` | :1180 | 校验迁移模型与库内状态一致性 |
| `info` | :1204 | 查看当前版本与待执行迁移 |
| `plan` | :1234 | 生成迁移执行计划 |
| `upgradeLedger(LedgerUpgradeOptions, MigrationContext)` | :1746 | 账本升级（v1 单表历史 → v2 双表账本） |
| `repair(MigrationRepairRequest, MigrationContext)` | :3697 | 修复账本/脏状态 |
| `rollback(RollbackSelection, MigrationContext)` | :4888 | 按选择集回滚 |
| `rollback(String version, MigrationContext)` | :154 | 按版本键回滚（重载） |
| `baseline(String version, boolean confirm, MigrationContext)` | :137 | 显式基线接管（须确认） |
| `planRollback` | :4905 | 生成回滚计划 |

CLI 侧 9 个子命令（`nop-cli db-migration <sub>`）：`migrate` / `plan` / `validate` / `info` / `baseline` / `rollback` / `repair` / `upgrade-ledger` / `generate`。注册面锚点：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationCommand.java`（:25 subcommands 声明，前 8 个子命令各对应一个 `CliDbMigration*Command` 类）；`generate` 是给 gen 作者的迁移文件生成包装，锚点：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliGenMigrationCommand.java`（:10, :55；diff SPI 默认装配点在同目录 `CliDbMigrationGenerateCommand.java` :108-112）；命令工厂：同目录 `NopDbMigrationCommandFactory.java` :30。

`generate` 语法（规范语法行的权威是 design 04 §8.2，本页不复制全文）：`nop-cli db-migration generate (--from-orm PATH | --from-db-url URL) --to-orm PATH [--out DIR] [--dry-run] [--on-unsupported fail|report] [--description DESC] [--json]`。实现锚点：`CliDbMigrationGenerateCommand.java`。

## 配置键

- `nop.orm.schema-owner`（`init | auto-upgrade | migrate | none`，大小写不敏感）：schema 演进路径的唯一 owner 仲裁键。未设置时由已启用的路径开关推导；显式值与已启用开关不一致时启动失败。声明锚点：`nop-persistence/nop-orm/src/main/java/io/nop/orm/OrmConfigs.java` :60（`CFG_ORM_SCHEMA_OWNER`）。
- `nop.db.migration.enabled`：迁移路径开关（默认 false）。语义 owner 是本模块；nop-orm 侧只读取该键做共存判定（见 OrmConfigs 同文件相邻声明）。
- 引擎侧消费锚点：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/initialize/DbMigrationStartupInitializer.java` :99, :158, :163。

## 可观测面（事件 / 指标 / 日志）

使用要点（命名与清单的权威是 design 04 的可观测节，本节不复制指标名表）：

- **事件**：引擎在命令/迁移/change 三层发布类型化事件，事件类型枚举见 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/MigrationEventType.java`（COMMAND_STARTED/FINISHED、MIGRATION_STARTED/SUCCEEDED/FAILED/DIRTY、CHANGE_STARTED/SUCCEEDED/FAILED/COMPENSATED、ROLLBACK/REPAIR/BASELINE/FAKE）；监听器接口为同目录 api 包的 `IMigrationEventListener`。默认无监听器时保持 SLF4J 日志面。每个事件携带 querySpace 身份（缺失降级为 `-`，见 MigrationEngine :321-324）。终态 CHANGE_* 事件另带四个可空非负数值槽 `sourceBytes/dataRows/processedRows/insertedRows`（不适用为 null）：loadData 报源字节/数据行/已尝试处理/已提交插入；sqlFile 的终态事件只报原始源字节数，三个行槽为 null；内联 sql 不报源字节；部分失败只计已提交事实；DDL 事务方言的成功终态事件延迟到外层提交后发布，回滚单元不发布成功事件、未提交行不计插入；其他变更类型为空，不新增事件类型、不进入账本、不承载数据值或 chunk 进度。
- **指标**：五个 Micrometer meter（1 counter + 2 timer + 1 gauge + 1 counter，前缀 `nop.db.migration.`），在引擎发布缝上随事件自动更新，不依赖注册监听器。名称与 tag 的唯一权威是 design 04 的指标清单；新增名称或 tag 属违规。实现锚点：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationMetrics.java`。
- **日志**：默认 SLF4J 输出命令执行与迁移状态转移；接监听器可消费结构化事件面。

## 账本与回滚语义使用要点

- 账本两张表：`nop_db_migration_history`（版本历史，唯一索引 + 时间索引）与 `nop_db_migration_ledger_upgrade`（账本升级记录）。ORM 模型锚点：`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml` :44（唯一索引 :96、时间索引 :99）、:165。
- 从 v1 单表历史升级用 `upgradeLedger`（引擎方法 :1746 / CLI `upgrade-ledger`），一次性动作，升级记录落第二张表。
- 回滚按选择集执行：先用 `planRollback` 生成计划确认影响面，再 `rollback`。存在歧义版本目标时拒绝执行（负例钉在 `nop-persistence/nop-db-migration/src/test/java/` 下 `TestRollbackByVersion` :107-109）。
- 迁移进入 DIRTY（脏）态不会静默续跑：需要人工确认后走 `repair` 修复路径；dirty 观测量由上述 gauge 持续反映。
- 跨进程互斥：历史表 DDL 与版本落账走咨询锁互斥（实现锚点见 `04-reference/source-anchors.md` 的 ORM 迁移编排并发契约行中 `MigrationHistoryManager` 条目）。

## 迁移文件编写要点

- 迁移文件是 `migration.xdef` 模型（权威 xdef：`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`；加载锚点：`MigrationFileScanner.java` :92）。文件命名遵循版本前缀约定（`V<version>__<desc>`），VERSIONED / REPEATABLE 类型由版本前缀推导。
- 结构变更类型（xdef 声明的 change 模型族）：`CreateTableChange` / `DropTableChange` / `RenameTableChange` / `AddColumnChange` / `DropColumnChange` / `RenameColumnChange` / `AlterColumnChange` / `CreateIndexChange` / `DropIndexChange` / `CreateViewChange` / `DropViewChange` / `DbTypeFilterChange` 等；数据变更类型：`InsertDataChange` / `DeleteDataChange` / `SqlChange` / `CustomChange` / `EqlChange`。
- **数据面优先用 EQL**：`EqlChange` 以平台方言无关的 EQL 表达数据变更，由引擎翻译为方言 SQL；`SqlChange` 是 escape hatch，每次执行都会计数并计入 `nop.db.migration.unsafe-sql` 指标（整段成功计一次），应少用并审计。
- **`<sqlFile path>` 外部脚本**：顶层变更，缺省 `splitStatements=true`、`stripComments=false`、`relativeToMigrationFile=false`，可选 `dbTypeFilter`；与 `sql` 共用 `nop.db.migration.sql-escape-hatch` 策略（默认 forbid，且先于路径/存在性/方言过滤）。严格 UTF-8 且只去除一个前导 BOM；结构预检定位未闭合引号/注释，空脚本是类型化错误，仅支持通用 SQL 引号/注释/分号切分（不支持存储过程 delimiter/`GO`）；不透明整脚本用 `splitStatements=false`。指纹是原始字节 SHA-256，`rowCount` 为实际执行单元数；过滤命中仍校验并记录字节与零单元指纹但零执行。`unsafe-sql` 按成功执行单元计数；H2 以外、不透明脚本或已有成功前缀失败进入 DIRTY，不自动补偿前序成功变更。完整失败分类与行号/preview 合同以 design 04 §4.2、§6.1、§8.4、§九 和 design 02 §4.3 为准。
- **`<script>` 变更（一等可编程变更类型）**：`<body>`（xpl 正向体，装载期编译）+ 可选 `<compensate>`（xpl 反向体）+ `dryRun="skip|execute"`（缺省 skip，`execute`=作者声明只读）。plan/preview 报告编译产物的 sourceLocation（指向迁移 XML 出处）；legacy 的 `customClegacy 的 `customChange`/`custom` 在 STRICT 档类型化拒绝，仅 LEGACY 档可解析。脚本上下文注入变量：`isDryRun`（布尔，是否 dry-run 执行）、`querySpace`、`version`、`changeId`；SDK 经 `sdk` 变量暴露数据库接口，`context` 暴露引擎上下文。作者契约（引擎不可验证，xdef 注记 + 威胁模型承载）：`dryRun="execute"` 的 body 必须只读（design 04 零写入不变量的唯一显式 carve-out）；`<compensate>` 必须是 `<body>` 的语义反向；compensate 只允许在一处定义（inline 或顶层 rollback 变更集反向 script，双定义类型化拒绝 `ERR_DB_MIGRATION_SCRIPT_DUAL_COMPENSATE`）。plan/`--dry-run --sql` 输出可报告 script 变更（id / kind / dryRun 策略 / body 全文）；script 变更不可预览豁免仅对 script 生效，`customChange` 恒为 NOT PREVIEWABLE。
- **`<loadData>` 批量 CSV**：`file/tableName` 指定迁移资源空间内的 CSV 与目标表，`<column name header index type optional>` 声明类型化绑定；`charset/separator/quoteChar/header/batchSize/maxBytes/maxRows/deleteKey/dryRun` 控制解析、资源上限、分块与补偿。默认 `header=true` 只按 CSV 表头标签绑定（省略 `header` 时取 `name`，文件列顺序和声明顺序都无语义）；`header=false` 每列必须显式给 0-based `index`；`optional=true` 仅在整列不存在时省略 INSERT 列，存在但空单元格仍是值。未声明来源列只进入预览诊断，不自动导入。默认不可逆；显式 `deleteKey` 才生成按 CSV 键值并校验指纹的删除补偿：补偿删除流在单一 `REQUIRED` 事务中消费并校验到 EOF 后才提交，render 后改源文件（含跨多个 batch）是类型化指纹 mismatch 且全部回滚、零删除。`dryRun=skip` 不读文件，`dryRun=execute` 用同一解析/转换路径预检但零 INSERT、零账本写入、零 before-image；`batchSize` 的每个 chunk 经 `REQUIRED` 事务执行：在 `supportDdlTransaction=true` 的迁移单元中并入外层事务，任一后续失败整单元回滚（干净 FAILED）；在不支持 DDL 事务的方言上单元无外层事务，每个 chunk 各自提交，失败只回滚当前 chunk、已提交前缀留 DIRTY/repair。整个文件从不被假定为跨方言原子。默认 `maxBytes=64 MiB`（原始字节）、`maxRows=1,000,000` 数据行（不含表头），超限在首插前类型化失败。原始文件指纹（SHA-256、字节数、数据行数）写入既有 `beforeImage` CLOB 的 `sourceFingerprint` JSON 子键，不扩账本 schema；读方只用指纹专用 codec。细节以 design 04 §4.2、§4.3 与 §九为准。
- **回滚三分类**：结构可逆（引擎自动生成逆变更，before-image 证据）/ 声明可逆（script 带 `<compensate>`，或 loadData 带 `deleteKey`，回滚=执行补偿，账本 guard 防双重补偿；补偿正确性是作者契约）/ 不可逆（script 无 `<compensate>` 或 loadData 无 `deleteKey` 即归此类，`rollback` 类型化拒绝 `ERR_DB_MIGRATION_ROLLBACK_IMPOSSIBLE`）。
- 前置条件（precondition）族支持列/表/索引/外键/序列存在性、DBms、行数与自定义条件检查，可组合 And/Or/Not。
- **解析档**：v2 缺省 strict 解析（枚举 `MigrationParseMode`，锚点：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/MigrationParseMode.java` :10）；v1 时代迁移文件需显式声明 legacy 档才能解析。既有 v1 资产的处置见下文「从旧文档迁移」。legacy 档行为 fixture 目录（14 个活引用示例，供契约测试消费，非模板库）：`nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/migrations/`。
- 生成迁移文件的辅助路径：CLI `generate` 子命令基于新旧 ORM 模型 diff 生成变更集（gen 作者辅助包；依赖边界说明见 design 00 架构基线的依赖声明节）。

## 存量库接管（generate --from-db-url）

`--from-db-url` 让 `generate` 直接以**存量库**为旧模型来源：内部经 nop-dbtool 既有 `JdbcMetaDiscovery` 反向发现为投影 ORM 模型，与 `--from-orm` 互斥（二者取一，同给类型化拒绝 usage exit 2）；`--to-orm` 照旧 required。规范语义（来源二选一、发现开关、哨兵）以 design 04 §8.2 为准；方面覆盖逐项清单的权威是 ai-dev 分析区 2026-12-27 的 2686 方面覆盖篇（按仓库惯例纯文本指引不建链，见 `../02-core-guides/chart-static-render.md` 同例），本节只写使用面结论。

使用要点：

 - 仅接受无凭据的 H2 URL（`jdbc:h2:...`）；发现固定 `discover(null, "PUBLIC", null)`——schemaPattern 为 null 会卷入系统表，PUBLIC 是唯一实测可用值；空库（PUBLIC 无表）类型化报错，无产物。真库接管由使用方以自己的连接配置按同参数执行（密码不入 argv，连接串不进日志/JSON 输出）。
 - CLI 侧 post-discovery 过滤 VIEW（`tableView=true` 剔除）；uniqueKeys/外键不采集（`includeUniqueKeys=false`，衍生命名不可对齐会触发 unsupported churn）；索引采集。
 - **衍生命名**：`basePackageName`（衍生命名规则）与 `commentAsDisplayName`（comment→显示名）只影响发现模型的可读性，diff 以 tableName 为 key 不受影响；反向基线是物理投影，逻辑命名需作者后续精修。
 - **已知静默点**（接管前人工核对）：H2 `NUMERIC(18,2)` 发现为 DECIMAL——目标模型须写 DECIMAL 才能零差异；无主键表被静默把首列置为主键并重排 propId（触发 propIdSetChanged 诊断、迁移落 add/drop，往返正确性不受影响但语义已改）。
 - 接管执行：generate 出接管迁移后用引擎 `migrate` 落库需显式 `--allow-existing`（存量表已存在时的接管语义）。

实现锚点：`CliDbMigrationGenerateCommand.java` `discoverFromDb()`；接管往返验证锚点：`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliDbMigrationFromDbTakeover.java`。

## 错误码

本模块错误码统一定义在 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`（自 :90 起，`ERR_DB_MIGRATION*` 前缀，129 个）。示例锚点：`ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE` :90、`ERR_DB_MIGRATION_PRECONDITION_FAILED` :95。错误处理两级策略与用法见 `../02-core-guides/error-handling.md`；错误码全表以源文件与 design 对应篇为准，本页不复制。

## 从旧文档迁移

历史遗留设计稿位于仓库 docs 目录的 db-migration 子目录（6 个文件），全部**非权威**，仅供追溯设计过程；当前能力与用法以本页为准，规范性设计以 AI 开发记录区 design 目录 nop-db-migration 子目录的五篇（00-04）为准。逐文件指针：

| 旧文件 | 现在看哪里 |
|--------|-----------|
| `docs/db-migration/README.md` | 本页（使用面）+ design 00（架构基线）；其"当前状态"节已过时 |
| `docs/db-migration/design.md` | design 00（架构基线）+ design 01（迁移模型） |
| `docs/db-migration/design-summary.md` | design 00-04 各篇开头结论节 |
| `docs/db-migration/quick-reference.md` | 本页「命令面速查」「迁移文件编写要点」两节 |
| `xdef-corrections.md` | design 02（迁移模型）的 xdef 修订节；权威 xdef 见上文锚点 |
| `xdef-usage-clarification.md` | design 02（迁移模型）+ 本页「迁移文件编写要点」 |

v1 → v2 语义变化最小集（详细裁定见 design 与计划记录，此处仅列使用面差异）：

1. strict 解析为缺省档；旧文件需显式启用 legacy 档（否则解析失败，按 location 显式标注）。
2. 账本从单表历史升级为双表账本，存量库用 `upgradeLedger` 一次性升级。
3. `executeMark` 概念已删除；`<custom>` 节点改为 `customChange` 变更类型。
4. 14 个 v1 迁移 fixture 保留为 legacy 档契约测试资产（消费锚点：`nop-persistence/nop-db-migration/src/test/java/` 下 `TestMigrationV2Contract` :60, :142, :145-148）。
