# 2671 WI9 入口接线（启动 bean / 编程 API / 配置）与 schema owner 共存开关

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI9 行（`:40`）、依赖矩阵（`:91`）、WI9 详情（`:277-282`）、「平台复用表」（`:366-382`）、Rules（`:415-423`）；G-2（`:67`）与 G-5（`:70`）均裁决为 (a)；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §四（`:85-104`）/§7.1（`:231-240`）/§十（`:302-329`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §八（`:275-319`）/§十（`:333-347`）；`ai-dev/design/nop-db-migration/00-vision.md` S8（`:77`）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2664-wi4-migration-lock.md`（WI4 整轮锁；已交付）、`2665-wi5-transaction-and-ddl-capability.md`（WI5 事务协调器；已交付）、`2667-wi7-checkpoint-recovery-decision-table.md`（WI7 检查点/恢复决策表；已交付）、`2668-wi8-failure-compensation-repair-entry.md`（WI8 失败处置/补偿/repair 入口；已交付）、`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据底账）

## Purpose

把 `nop-db-migration` 从「引擎能力已就绪、但没有任何生产入口」收口为「三入口同源、默认关闭、schema owner 唯一」：

- **启动入口唯一且独立开关**：普通 IoC bean + `@PostConstruct`，条件 `nop.db.migration.startup.enabled`（缺省 false；与 CLI 的 `nop.db.migration.enabled` 解耦），`ioc:after` ORM session factory 与 dbtool 相关 bean；删除空的 `DbMigrationInitializer` 及其 `META-INF/services` 注册；不存在第二个启动入口。
- **模块 bean 真正可见**：`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml` 经平台既有 `/nop/autoconfig/*.beans` 机制装配（当前它没有被任何应用容器发现，见 Current Baseline）。
- **编程 API 有稳定门面**：`IMigrationEngine` bean（或等价经裁定的构造式门面），调用方提供 `MigrationContext`；`upgrade-ledger` 与 `migrate` 共用同一把已解析的锁载体。
- **CLI 命令壳**：`nop-cli db-migration` 只接已存在的引擎操作 `migrate` / `rollback` / `repair` / `upgrade-ledger`；`plan` / `validate` / `info` / `baseline` / `fake` / `generate` 明确归 WI13 / WI14 / WI19，WI9 不注册占位命令。
- **schema owner 共存**：新增 `nop.orm.schema-owner = init | auto-upgrade | migrate | none`；旧开关映射到 owner；冲突配置启动失败并列出全部冲突开关；缺省推导保持零行为变化。
- **三入口同源**：启动 bean、CLI、编程 API 使用同一个引擎实例、同一份配置契约、同一套解析/计划/执行路径；有端到端与接线证据。

G-2 已裁决 (a)：锁载体为 `IResourceLockManager` 主路径 + 带租约的守卫表回退（WI4 已交付）。G-5 已裁决 (a)：每 querySpace 单一 schema owner，新增 `nop.orm.schema-owner`。

**本计划只起草计划文档，不修改任何代码 / xdef / orm。** 执行前必须经独立 plan review；`nop-cli-core` 属 Protected Area（公共 CLI 契约，plan-first），本计划通过审查后才允许执行。

## Current Baseline

> **口径**：HEAD `755a6c4e84`（2026-12-23，Asia/Shanghai）。工作区有 96 项未提交改动（其中 75 项未跟踪），来自其他并行会话。下列 `file:line` 与规模数字按当前工作区实测；**执行前必须统一复验**（行号随工作区漂移是常态），不得混用不同版本的行号。构建验证一律走 nop-ib；若快路径不可用，按 AGENTS.md 的记录回退直接 Maven 并在证据中写明原因。

### 模块规模与测试基线

- `nop-persistence/nop-db-migration/src/main/java`：**242 个 Java 文件**（`find … -name '*.java' | wc -l`）。
- `nop-persistence/nop-db-migration/src/test/java`：**66 个 `Test*.java` 类 / 709 个 `@Test`**（`grep -rh '@Test' src/test/java | wc -l`）。`nop-persistence/nop-db-migration/target/surefire-reports` 最近一次记录合计 **734 tests / 0 failures / 0 errors / 0 skipped**（65 个报告文件；参数化会重复计数）。本计划起草时不重跑，执行前以 nop-ib 复验。
- roadmap Current Baseline 的 `113 main Java 文件 / 11,689 行 / 113 个 @Test`（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:17`）已被 WI2–WI8 超越，属过期快照（见「已修正的漂移」）。

### 启动入口现状：唯一注册的 initializer 是空的，且先于 IoC

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/initialize/DbMigrationInitializer.java:13` 实现 `ICoreInitializer`；`order()` 返回 `INITIALIZER_PRIORITY_REGISTER_REFLECTION`（`:16-17`）；`initialize()` 为空方法体（`:21-23`）。
- 注册文件：`nop-persistence/nop-db-migration/src/main/resources/META-INF/services/io.nop.core.initialize.ICoreInitializer:1`（全仓该模块唯一注册项）。
- `ICoreInitializer` 契约：`nop-kernel/nop-core/src/main/java/io/nop/core/initialize/ICoreInitializer.java:17`。优先级数值：`INITIALIZER_PRIORITY_REGISTER_REFLECTION = INITIALIZER_PRIORITY_INTERNAL + 20`（`CoreConstants.java:203`、`:207`），`INITIALIZER_PRIORITY_IOC = INITIALIZER_PRIORITY_ANALYZE - 100`（`:219`）；`IocCoreInitializer.order()` 返回 IOC 优先级（`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/initialize/IocCoreInitializer.java:28`）。因此该 initializer 在 IoC 容器创建之前运行，**无法 `@Inject`**。

### 模块 bean 现状：文件存在，但应用容器不发现它

- `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml:11` 定义 `nopMigrationEngine`（`ioc:auto-inject="true"`），`:15` 定义 `nopMigrationFileScanner`；无启动 bean。
- 模块标记存在：`_vfs/nop/db-migration/_module`（0 字节）。
- 但 `AppBeanContainerLoader.isAppBeans` 只接受 `app.beans.xml` 或 `app-*.beans.xml`（`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/AppBeanContainerLoader.java:281-288`）；`nop-db-migration` 没有 `/nop/autoconfig/*.beans` 注册（`find nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/autoconfig` 不存在），仓库内也没有 `nop.ioc.app-beans.files` 指向它。全仓唯一的源码引用是测试：`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestNoExecutorFallback.java:94`。
- 旁证：`nop-runner/nop-cli-core` 依赖该模块（`nop-runner/nop-cli-core/pom.xml:102`），但其合并 beans 导出中没有 `nopMigrationEngine`（`nop-runner/nop-cli-core/_dump/nop-app/nop/main/beans/merged-app.beans.xml`，生成物，仅作旁证）。
- 对照：nop-orm / nop-dbtool / nop-dao 都通过 `/nop/autoconfig/*.beans` 装配自己的 defaults（`nop-persistence/nop-orm/src/main/resources/_vfs/nop/autoconfig/nop-orm.beans`、`nop-persistence/nop-dbtool/nop-dbtool-core/src/main/resources/_vfs/nop/autoconfig/nop-dbtool.beans`、`nop-persistence/nop-dao/src/main/resources/_vfs/nop/autoconfig/nop-dao.beans`）。

### 编程 API 现状：没有 `IMigrationEngine`

- 设计把 `IMigrationEngine` 定为命令门面（`ai-dev/design/nop-db-migration/01-architecture-baseline.md:89`、`:308`；`04-execution-recovery-and-operations.md:304`），但代码中不存在：`git grep -n "IMigrationEngine" -- '*.java'` 零命中（只有设计 md 提及）。
- 现有公共命令在具体类 `MigrationEngine` 上：`migrate(MigrationContext)`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:453`）、`repair(MigrationRepairRequest, MigrationContext)`（`:1753`）、`rollback(DbMigrationModel, MigrationContext)`（`:2904`）。`init()` 已带 `@PostConstruct`（`:301`）。
- `upgrade-ledger` 不在引擎上：`MigrationLedgerUpgrade.upgrade(IDialect, LedgerUpgradeOptions)`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerUpgrade.java:152`）需要显式 `IMigrationLockFactory`（构造器 `:96-103`）。引擎的 `newLockFactory(context)` 是 `protected`（`MigrationEngine.java:370`），其注释声明该工厂「shared by every writing entry (migrate / rollback / upgrade-ledger)」（`:368`），但 upgrade-ledger 目前没有公共路径拿到它。

### CLI 现状：只有迁移文件生成器

- `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/MainCommand.java:20` 注册 `CliGenMigrationCommand`；没有 `db-migration` 子命令。
- `CliGenMigrationCommand` 只做 ORM 模型 diff 生成迁移 XML 文件，不连数据库（`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliGenMigrationCommand.java`）。
- CLI 命令可 `@Inject`（先例：`CliWatchCommand.java:65-66`），也可读 `BeanContainer`（先例：`CliRunTaskCommand.java:65-66`）。
- 退出码现状：`NopExitCodeExceptionMapper.getExitCode` 返回 `ErrorBean.getStatus()`（`nop-runner/nop-cli-core/src/main/java/io/nop/cli/exception/NopExitCodeExceptionMapper.java:28`、`:36`）；`DbMigrationErrors` 的错误码用 `ErrorCode.define(...)` 无 status 重载，缺省 status 为 `-1`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/exceptions/ErrorCode.java:27-29`；`ApiConstants.java:20`）。设计要求的 `0/1/2/3`（`04-execution-recovery-and-operations.md:300`）目前没有映射。

### 配置与三条 schema 路径现状

- `nop.orm.schema-owner` 在代码/配置中不存在：`git grep -n "schema-owner" -- '*.java' '*.xml' '*.yaml' '*.yml' '*.properties'` 零命中（2026-12-23）。
- `nop.db.migration.enabled` 在代码/配置中不存在：`git grep -n "nop.db.migration.enabled"` 只命中设计与计划 md（例如 `01-architecture-baseline.md:306`、`:312`）。
- 已接线的迁移配置只有锁三项：`MigrationLockConfig.CONFIG_LOCK_PROVIDER` / `CONFIG_LOCK_WAIT_TIMEOUT` / `CONFIG_LOCK_LEASE_TIME`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationLockConfig.java:33-35`，缺省 `:38-40`），引擎经 `@InjectValue` 读取（`MigrationEngine.java:167-174`）。
- `MigrationContext` 字段：迁移路径、`jdbcTemplate`、`dialect`、`querySpace`（缺省 `default`）、`validateChecksum`、`failFast`、`parseMode`、`sqlEscapeHatchPolicy`、`lockManager`、`lockProvider`、等待/租期、`allowDestructiveRollback`（`MigrationContext.java:24-40`）。**没有** `ormTemplate`、dry-run、out-of-order、baseline、capture-before-image 字段。
- 路径 1（ORM init）：`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/beans/orm-defaults.beans.xml:90-95`，条件 `nop.orm.init-database-schema`（`:92-94`），`ioc:force-init="true"`（`:91`），`ioc:after="nopOrmSessionFactory"`（`:90`）；缺省 false（`nop-persistence/nop-orm/src/main/java/io/nop/orm/OrmConfigs.java:51-52`）；实现 `@PostConstruct`（`DataBaseSchemaInitializer.java:58-59`）。
- 路径 2（dbtool auto-upgrade）：`nop-persistence/nop-dbtool/nop-dbtool-core/src/main/resources/_vfs/nop/dbtool/beans/dbtool-defaults.beans.xml:11-16`（bean；`ioc:after` 在 `:12`，`if-property` 在 `:14`），`ioc:after="nopOrmSessionFactory,io.nop.orm.initialize.DataBaseSchemaInitializer"`，条件 `nop.orm.db-differ.auto-upgrade-database`；缺省 false（`OrmConfigs.java:66-67`）；实现 `@PostConstruct`（`DataBaseUpgradeInitializer.java:35-36`）。
- 路径 3（迁移引擎）：未接线（见上）。
- `nop.orm.init-database-data` 是数据初始化，与 schema 演进正交（`OrmConfigs.java:55`；bean `orm-defaults.beans.xml:104-108`）。

### 入口相关的额外实测（2026-12-23 复验）

- **布尔语义**：`if-property` 只做字符串精确比较，缺省比较值为 `"true"`（`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/BeanConditionEvaluator.java:324-343`）；`TRUE` / `1` / `y` 不会启用 bean。仲裁器必须使用同一判定，不得用宽松布尔转换。
- **锁载体冻结**：`resolveLockConfig` 一旦解析就返回冻结值，后续 `MigrationContext` 的 provider/manager 被忽略（`MigrationEngine.java:312-330`）；`lockConfig` 只在首次解析时采纳 context 值（`:356-365`）。没有“请求值与已冻结值不一致”的类型化错误。
- **模块可达性**：`nop-orm` 的 pom 不依赖 `nop-dbtool-core` 或 `nop-db-migration`（grep 零命中），因此 owner 解析到某路径时必须在运行期检查该路径的实现类是否存在（不能靠编译依赖）。
- **既有测试配置同时开两条路径**：`nop-autotest/nop-autotest-dbtool/src/test/resources/io/nop/dbtool/core/diff/db-diff-upgrade.yaml` 同时设 `nop.orm.init-database-schema: true` 与 `nop.orm.db-differ.auto-upgrade-database: true`；消费测试是 `nop-autotest/nop-autotest-dbtool/src/test/java/io/nop/dbtool/core/diff/TestDataBaseUpgradeInitializer.java:34`（`@NopTestConfig` 还设 `initDatabaseSchema = OptionalBoolean.TRUE`）。新仲裁器会让该测试启动失败，必须在 Phase 1 的验证矩阵里处置（D5/M1）。
- **`nop-dbtool-core` 依赖漂移**：`nop-persistence/nop-db-migration/pom.xml:42` 依赖 `nop-dbtool-core`，`gen/MigrationChangeGenerator.java:27-29` 导入 `io.nop.dbtool.core.diff.*`；但 `ai-dev/design/nop-db-migration/01-architecture-baseline.md:295` 写「`nop-db-migration` 不依赖 `nop-dbtool`」。这是已确认的契约漂移，WI9 在 owner doc 中按实际边界修正并指定最终拆分归属（D12）。
- **账本模型来源**：`MigrationLedgerModel` 从 VFS `/nop/db-migration/orm/app.orm.xml` 加载（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerModel.java:30`、`:85`），不是 ORM session 的实体元数据。
- **版本→迁移模型解析已存在**：`MigrationEngine.findMigration`（`MigrationEngine.java:1857`），repair 已用它（`:1815`）；rollback 门面可复用。
- **nop-cli 子命令计数文档**：`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md:12` 与 `docs-for-ai/INDEX.md:265` 都写「23 个子命令」，但 `MainCommand` 当前实际注册 **24** 个（含工作区新增的 `gen-migration`，`MainCommand.java:20`）；新增 `db-migration` 后为 **25**，两份文档必须同步为 25。

### 已具备的引擎能力（本 WI 的输入，不重复实现）

- 整轮命令锁与载体选择：`MigrationEngine.withCommandLock`（`MigrationEngine.java:391` 起）、载体只解析一次（`:301-347`）、`MigrationLockFactory`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationLockFactory.java:41`、`:56`、`:82`）。
- 事务协调器：`core/MigrationTransactionCoordinator.java:58`。
- 恢复分类/决策表：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationRecoveryClassifier.java:90`、`.../core/MigrationRecoveryDecision.java`、`.../core/MigrationRecoveryGate.java`。
- repair 入口：`MigrationEngine.repair`（`:1753`）；五种动作统一词汇 `RepairOption.Kind`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/RepairOption.java`）。
- 账本升级：`MigrationLedgerUpgrade`（`ledger/MigrationLedgerUpgrade.java:70`）。
- 多 querySpace 顺序契约 helper：`core/MigrationQuerySpaceOrder.java:33`。
- 写入口登记表：`core/MigrationWriteEntryRegistry.java:129-172`（`migrate` / `rollback` / `repair` / `upgrade` 为 COMMAND）。

### 真正剩余的 gap（本 WI 的输入）

1. 启动入口是空的 `ICoreInitializer`，且先于 IoC，无法注入；没有 IoC 启动 bean。
2. 模块 beans 没有被应用容器发现，`nopMigrationEngine` 不是活的单例。
3. 没有 `IMigrationEngine` 门面；`upgrade-ledger` 没有与 `migrate` 共享锁载体的公共入口。
4. `nop-cli` 没有 `db-migration` 命令壳。
5. 入口配置键（enabled / startup.enabled / locations / location-modes / query-spaces / fail-fast / sql-escape-hatch / allow-destructive-rollback / startup-fail-policy）未接线；没有 `nop.orm.schema-owner`。
6. locations / querySpaces 无预检：空路径与不存在目录会被 scanner 静默当作“无迁移”（`MigrationFileScanner.java:151-153`、`:170-176`）。
7. 三条 schema 演进路径没有 owner 仲裁，可同时启用。
8. CLI 没有 `0/1/2/3` 退出码映射。
9. `--lock-provider` 在锁载体已冻结后会被静默忽略（`MigrationEngine.java:312-330`），没有类型化失败。
10. 启动入口与 CLI 共用 `nop.db.migration.enabled`，无法独立控制；同一进程内可能双重执行。
11. per-location legacy 档未接入，`MigrationContext` 只有一个全局 `parseMode`（`MigrationContext.java:34`）。
12. `rollback` 门面只接受 `DbMigrationModel`（`:2904`），没有版本解析、重复版本、未应用、非最新已应用的类型化拒绝。

### 已修正的漂移

1. 任务 brief 称「模块已有 `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml` 装配」——文件确实存在，但**没有被应用容器发现/装载**（`AppBeanContainerLoader.java:281-288` + 无 autoconfig 注册 + 仅测试引用）。本计划按“未装配”处理，并在 Phase 4 修复。
2. 任务 brief 称「`MigrationEngine` 公共面：`migrate` / `rollback` / `repair` / `register*`」——`repair` 已由 WI8 落地（`:1753`），但 `upgrade-ledger` 仍不在引擎上。
3. roadmap `:17-19` 的模块规模、公共 API 与“无生产调用方”描述已被 WI2–WI8 超越；本计划引用实测值。

## Goals

- **G1 启动入口唯一且默认关闭**：普通 IoC bean + `@PostConstruct`；`if-property nop.db.migration.startup.enabled`（缺省 false，独立于 CLI 的 `nop.db.migration.enabled`）；启动时要求迁移路径 enabled 且 owner=migrate；`ioc:after` ORM session factory 与 dbtool 相关 bean；删除空 initializer 与 services 注册；未启用时零数据库效果。
- **G2 schema owner 唯一**：`nop.orm.schema-owner` 的语义、旧开关映射、布尔语义、模块可达性、冲突错误与缺省推导可判定；冲突时启动失败并列出全部冲突开关。
- **G3 编程 API 门面**：`IMigrationEngine` 接口可由容器解析，`MigrationEngine` 实现它，API 面只暴露接口；调用方提供 `MigrationContext`；`upgrade-ledger` 与 `migrate` 共用同一锁载体并做同一 querySpace 归一。
- **G4 CLI 命令壳**：`nop-cli db-migration` 只注册 WI9 已存在的四个操作；退出码 `0/1/2/3` 明确；`nop-cli-core` 的 owner doc 与测试证据齐全。
- **G5 配置契约单一**：一份配置键总表（键、取值、缺省、归属 WI、优先级）；启动入口与 CLI 共用同一个 context 工厂；不存在第二套配置解析。
- **G6 三入口同源证据**：同一引擎 bean、同一命令实现；启动 bean / CLI / API 在 H2 上对同一迁移集产生一致的账本结果。
- **G7 文档同步**：设计 01 §十、04 §八/§十、CLI owner doc、schema 配置 owner doc（`docs-for-ai/02-core-guides/orm-model-design.md`）同步到 live baseline。

## Non-Goals

- 不实现 `plan` / `validate` / `info` / `baseline` / `fake` / `generate` 命令（WI13 / WI14 / WI19）。
- 不实现多版本回滚选择、`rollback --dry-run`、逆注册表、before-image 捕获（WI11）。
- 不实现 out-of-order 三策略、baseline 接管、repair 五动作的扩展语义（WI13）。
- 不实现事件 SPI、指标、审计（WI20）。
- 不新建 `docs-for-ai/` 的 db-migration owner doc、不写 legacy 迁移指南、不清理 fixture、不收口旧路线图（WI21）。
- 不实现完整多 querySpace 执行驱动、跨库失败隔离策略、性能与安全加固（WI22）。
- 不把 `gen` 包拆到 CLI 层（`nop-dbtool-core` 依赖漂移的最终拆分归 WI19，本 WI 只修正 owner doc 边界）。
- 不实现启动 bean 与 CLI 的进程级编排（只定义并测试互斥/覆盖规则，D14）。
- 不修改迁移引擎内部执行语义（锁、事务、检查点、恢复、补偿、repair 行为）；唯一例外是 D13 的 per-location 扫描模式分组（lead 裁定，属配置接线）。
- 不修改 `migration.xdef`、账本 ORM 模型（`app.orm.xml`）、`dialect.xdef` 或任何 `_gen/`。
- 不修改 `nop-sys-dao`、`nop-dbtool` 的实现代码（schema owner 只读其配置键）。
- 不裁决任何 Gate（G-2、G-5 已裁决 (a)）。
- 本计划不修改任何代码/配置/文档（只产出本计划文件）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml`：启动 bean、引擎 bean 生命周期。
- 新建模块 autoconfig 描述文件（按 IocConstants.VFS_PATH_AUTOCONFIG 约定，文件名为 nop-db-migration.beans）：模块 beans 的自动装配登记。
- `nop-persistence/nop-db-migration/src/main/resources/META-INF/services/io.nop.core.initialize.ICoreInitializer`：删除。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/initialize/`：删除空 initializer，新增启动入口逻辑。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`：`IMigrationEngine` 门面（若采纳 D3）。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`：入口配置载体、context 工厂、schema owner 仲裁、引擎门面方法、启动状态载体、`MigrationWriteEntryRegistry` 登记。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`：迁移入口错误码与参数（owner 冲突错误码归 nop-orm 的 `OrmErrors`）。
- `nop-persistence/nop-orm/src/main/java/io/nop/orm/`：`nop.orm.schema-owner` 配置引用（唯一常量定义）、owner 解析与仲裁支持、`OrmErrors` 错误码；`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/beans/orm-defaults.beans.xml`：仲裁 bean。
- `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/` 与 `MainCommand.java`：`db-migration` 命令树（Protected Area）。
- 测试：`nop-persistence/nop-db-migration/src/test/java/`、`nop-persistence/nop-orm/src/test/java/io/nop/orm/`、`nop-runner/nop-cli-core/src/test/java/`、`nop-autotest/nop-autotest-dbtool/src/test/`（M1 的既有冲突配置处置）。
- 文档：`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §十、`04-execution-recovery-and-operations.md` §八/§十、`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md`、`docs-for-ai/02-core-guides/orm-model-design.md`、`docs-for-ai/INDEX.md`（子命令计数）。

### Out Of Scope

- 引擎内部语义（WI4–WI8 已交付面）与后续 WI13/14/19/20/21/22 的交付物（见 Non-Goals）。
- `nop-runner/nop-cli/` 的打包壳与 uber-jar 构建（本 WI 的 CLI 证据在 `MainCommand`/picocli 层完成，见 D4）。
- GraalVM native-image 的 `nop-vfs-index.txt` 手工维护（该索引由 `nop-codegen` 的 `GraalvmConfigGenerator` 生成，`nop-kernel/nop-codegen/src/main/java/io/nop/codegen/graalvm/GraalvmConfigGenerator.java:98`；native 构建不在本 WI 出口）。
- 平台其他模块的 schema 初始化行为改造（本 WI 只加 owner 声明/仲裁，不重写三条路径）。

### Protected Area 判定

- **`nop-cli-core`：是**。公共 CLI 契约，`plan-first`；本计划是 plan-first 产物，执行前须通过 plan audit。必需证据：owner doc 更新（`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md`）+ CLI 解析/委派/退出码/端到端测试（Phase 5/6）。
- `nop-orm`：不是本 WI 的受保护区域（roadmap 只把 `nop.orm DDL API/xlib` 列在 WI15）。本 WI 增加 owner 配置、仲裁 bean 与错误码，不碰 `model/*.orm.xml`、`ddl_*.xlib` 或 `_gen/`。
- `nop-db-migration`：模块内改动（beans / initialize / core / api），不是公共 API 模块。
- 不触碰 `nop-api-core`、`nop-xdefs`、`dialect.xdef`、`migration.xdef`、`model/*.orm.xml` 或任何 `_gen/`。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用哪几行（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:421`）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | 入口只把 `IJdbcTemplate` 放进 `MigrationContext`；querySpace 方言取 `jdbcTemplate.getDialectForQuerySpace(...)`；locations 存在性走 VFS。**不自建连接**，不新增 `java.sql` 面。 |
| **事务** | 入口不自己开事务；迁移单元、锁、账本引导全部由引擎的 `MigrationTransactionCoordinator` / `ITransactionTemplate` 处理。CLI/启动 bean 不得 `commit`/`rollback`。 |
| **方言** | 每个 querySpace 由 `IJdbcTemplate` 解析方言；入口不出现 `dialect.getName()` 分支，也不在 Java 里按数据库名分支。 |
| **锁** | 入口只传 lock 选项（provider / wait / lease）；`--lock-provider` 在引擎首次初始化前生效，已冻结且不一致则类型化失败；`upgrade-ledger` 复用引擎已解析的 `MigrationLockFactory`，不新建第二把锁、不切换载体（G-2 (a)，WI4 D17）。 |
| **迁移文件解析** | 入口只做 locations 预检（非空、存在且为目录）；location → STRICT/LEGACY 的映射由入口配置，递归发现、XML/JSON/YAML 解析、Delta 覆盖仍由 `MigrationFileScanner` + VFS 完成。 |
| **ORM 模型元数据** | 启动入口 `ioc:after="nopOrmSessionFactory"` 等待平台初始化完成；账本模型来自 VFS `/nop/db-migration/orm/app.orm.xml`（`MigrationLedgerModel.java:30`）；本 WI 不新增 ORM 模型。 |
| **错误码** | 入口失败走 `DbMigrationErrors`，owner 冲突走 nop-orm 的 `OrmErrors`；全部 `ErrorCode` + `.param(...)`；无 bare `RuntimeException`、无静默跳过。 |
| **指标与时钟** | 本 WI 不新增指标（WI20）；必要时只用既有 `CoreMetrics` 时钟，不用 `System.currentTimeMillis()` 做账本判定。 |
| **DDL 生成 / Schema diff / EQL / 前置条件** | 本 WI 不涉及（入口不新增 DDL 模板、不做 diff、不新增 EQL、不新增 precondition）。 |

## Design Decisions

> 计划不写实现代码或类签名；以下每条是行为/契约裁定。lead 2026-12-23 的裁定已并入 D3（接口）、D5（仲裁 bean 在 nop-orm）与 D13（per-location legacy）；其余条目为建议，在 plan review 时定稿。

### D1 启动入口形态（建议）

**决策**：启动入口是 `nop-db-migration` 的普通 IoC bean，在 `@PostConstruct` 中执行 `migrate`。

- 条件：`if-property name="nop.db.migration.startup.enabled"`（缺省 false）。该开关**独立于** CLI 使用的 `nop.db.migration.enabled`（lead 2026-12-23，B3）；CLI 子命令不依赖也不触发它。
- 启动 bean 的前置断言（代码内，不是 bean 条件）：`nop.db.migration.enabled=true` 且 nop-orm 仲裁结果为 owner=`migrate`；否则类型化失败（不静默跳过）。
- `lazy-init` 不能满足启动语义：启动 bean 必须 `ioc:force-init="true"`（否则 `START_LAZY` 启动模式下入口不执行；ORM init bean 同样用 force-init，`orm-defaults.beans.xml:91`）。
- `ioc:after`：`nopOrmSessionFactory`、`io.nop.orm.initialize.DataBaseSchemaInitializer`、`io.nop.dbtool.core.initialize.DataBaseUpgradeInitializer`、nop-orm 的 schema owner 仲裁 bean。`ioc:after` 指向被条件禁用的 bean 是安全的：`BeanTopologySorter` 明确「缺失的目标（被条件禁用/父容器/可选模块）不进 resolvedDepends」（`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/impl/BeanTopologySorter.java:151`）。
- `@PostConstruct` 由 NopIoC 的 bean 内省支持：`DefaultBeanClassIntrospection.java:61` 取 `PostConstruct` 注解方法。
- 引擎 bean 保持单例，但改为 `lazy-init="true"`：默认关闭时不创建引擎实例；CLI/启动 bean 首次请求时创建。
- 删除 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/initialize/DbMigrationInitializer.java` 与 `META-INF/services/io.nop.core.initialize.ICoreInitializer`；不新增任何 `ICoreInitializer`。

**理由**：`ICoreInitializer` 在 IoC 之前运行（order 2820 < 4900，见 Current Baseline），不能注入 `IJdbcTemplate`/引擎；`@PostConstruct` 是平台支持的 bean 生命周期；`ioc:after` 保证 ORM/dbtool 先完成；独立开关让 CLI 使用不必隐含启动期执行。

**被拒方案**：(a) 保留 initializer 并让它调用 bean（仍是 IoC 前，且产生两个入口）；(b) 用 Quarkus/Spring 生命周期回调（standalone 宿主没有 Quarkus，非平台通用）；(c) 把迁移执行塞进 `MigrationEngine` 的 `@PostConstruct init()`（引擎是 API 门面，CLI 取引擎时会被迫执行启动迁移，职责混合）；(d) 启动与 CLI 共用一个 `enabled` 开关（B3 拒绝：无法独立控制）。

### D2 启动失败策略（建议）

**决策**：新增 `nop.db.migration.startup-fail-policy = fail | warn`，缺省 `fail`。

- 解析：trim + 大小写不敏感；非法值类型化失败（不受策略影响）。
- `fail`：`@PostConstruct` 抛出原始类型化异常（保留 errorCode 与 cause），容器启动失败，进程非零退出；不得包装成通用异常或吞掉 cause。
- `warn`：捕获异常，记 ERROR 日志（errorCode、querySpace、完整 cause），并把结果写入启动状态载体（D11）；应用继续启动。若失败发生在账本已写入之后，账本的 `FAILED`/`DIRTY` 状态保持权威，不得改写成成功。
- 该策略**只作用于迁移执行失败**（引擎命令返回失败或抛出迁移执行类错误）；schema owner 冲突、非法配置值、locations 预检失败、锁获取/丢失/配置错误永远让启动失败（D5/D6/D9/D14）。
- 多 querySpace：`fail-fast` 决定失败后是否继续下一个 querySpace；策略决定全部结束后是否让启动失败。

**理由**：设计 04 §8.1 明确 `warn` 也必须记录错误状态、不得静默（`04-execution-recovery-and-operations.md:282`）。

**被拒方案**：(a) `warn` 只打日志（不可查询、不可测试，违反“记录错误状态”）；(b) `warn` 时强行写 `DIRTY` 账本行（锁/配置失败时可能根本连不上库；伪造状态会掩盖原错误）；(c) `warn` 后无视 fail-fast 继续所有 querySpace（把两种策略混为一谈）；(d) 把预检/锁/owner 错误纳入 `warn`（B3/Minor：这些是配置或互斥错误，不能降级为警告）。

### D3 编程 API 形态（lead 裁定 2026-12-23）

**决策**：引入 `IMigrationEngine` 命令门面（`api` 包），声明 WI9 可用的命令：`migrate`、按版本的 `rollback`、`repair`、`upgrade-ledger`。`MigrationEngine` 实现它；IoC bean 以接口类型导出（`ioc:type`），编程 API 面只暴露接口，不暴露具体类。调用方提供 `MigrationContext`。

- API 不读全局单例，不依赖 CLI 参数（`04-execution-recovery-and-operations.md:304`）。
- 事务模板不从 context 新增字段，唯一来源是 `jdbcTemplate.txn()`（`01-architecture-baseline.md:243-244`）。
- `upgrade-ledger` 由引擎门面承接（设计 01 §四把它列在 `IMigrationEngine` 上，`:89`），内部使用引擎已解析的锁工厂（D10）。

**被拒方案**（lead 2026-12-23 裁定采纳接口方案）：(a) 保持具体 `MigrationEngine` 为 bean、不引入接口——改动最小，但设计明确命名 `IMigrationEngine`（01 §四/§十），且 CLI/启动会依赖 3283 行实现类的配置 setter，入口契约不稳定；(b) 构造式门面作为唯一 API——拒绝：IoC 入口无法共享同一实例与同一锁配置，违背三入口同源。

### D4 CLI 命令壳与 WI13/WI14/WI19 边界（建议）

**决策**：在 `MainCommand` 注册 `db-migration` 父命令，WI9 只注册四个子命令：`migrate`、`rollback`、`repair`、`upgrade-ledger`。WI9 的交付限定为**命令壳 + 单迁移调用 + 接线证据**：不实现多版本选择、计划/预览、诊断命令。

- **不注册占位子命令**：`plan` / `validate` / `info` / `baseline` / `fake` / `generate` 由 WI13 / WI14 / WI19 追加；未注册即 picocli usage error（退出码 2），绝不返回 0。
- **WI9 选项面**（只暴露引擎已有参数）：
  - 共享 mixin：`--query-space`、`--locations`、`--location-mode`（`path=mode`，可重复）、`--context`、`--label`、`--parse-mode`、`--fail-fast`、`--sql-escape-hatch`、`--allow-destructive-rollback`、`--lock-provider`、`--lock-wait-timeout`、`--lock-lease-time`、`--installed-by`。
  - `migrate`：无额外选项（`--dry-run` / `--target` / `--fake` 归 WI13/WI14）。
  - `rollback`：**只允许回滚最新已应用版本**；WI9 只提供 `--version V`，且 V 必须等于账本中最新已应用版本，否则类型化拒绝（提示多版本回滚归 WI11）。版本→迁移模型解析在门面内完成（复用 `findMigration`，`MigrationEngine.java:1857`），CLI 不自行扫描。**latest 校验、版本→模型解析、`doRollback` 必须在同一 `withCommandLock` 临界区内完成**（新增门面方法自行取锁或复用内部方法），**不得**先解析再调用自带锁的 `rollback(model, context)`（TOCTOU）。负例：多 location 同版本、未应用版本、非最新已应用版本、解析后并发应用了更新版本。`--to` / `--count` / `--last` / `--dry-run` 归 WI11。
  - `repair`：恰好一个 `--resume | --compensate | --mark-applied | --align-checksum | --remove-failed`，加 `--version V`、`--confirm`、`--allow-destructive`。
  - `upgrade-ledger`：`--dry-run`、`--cleanup`。
- **退出码映射表（确定性，M7）**：

  | 退出码 | 条件 | 至少覆盖 |
  |---|---|---|
  | `0` | 命令成功完成 | `migrate` / `rollback` / `repair` / `upgrade-ledger` 成功 |
  | `3` | 需要人工修复 | `ERR_DB_MIGRATION_MIGRATION_DIRTY`、`ERR_DB_MIGRATION_COMPENSATION_FAILED`（以及显式登记为 repair-required 的错误码） |
  | `1` | 其他失败兜底 | 锁超时/丢失、`LEDGER_UPGRADE_INCOMPLETE`、校验/阻塞失败、未知异常 |
  | `2` | 用法错误 | picocli `ParameterException`（未知子命令/选项、缺必填参数） |

  实现方式：命令层显式分类错误码，**不得**依赖 `ErrorCode` 的缺省 status（`-1`，`ErrorCode.java:27-29`）或 `NopExitCodeExceptionMapper` 的通用映射。该表写入 owner doc 并有逐类测试。**owner 冲突不在命令层**：它发生在容器启动期，由 launcher 决定退出码（Phase 6 容器测试），命令层只测试引擎可产生的错误。
- **依赖获取（B2）**：
  - 命令通过构造器/setter 注入获得 `IMigrationEngine`、context 工厂与输出；**不得**读 `BeanContainer` 全局单例。
  - 单元/E2E 测试用**自定义 picocli `IFactory`** 构造子命令并注入测试替身，E2E 形如 `new CommandLine(new MainCommand(), factory)`；不用全局容器。
  - **容器级真实装配另设一条测试**：在 `nop-cli-core` 用 nop-ioc 手工容器（`BeanContainerHelper` / `AppBeanContainerLoader`）验证生产 beans 能装配命令依赖；成功路径可用 `@QuarkusTest` + `@TestProfile`，启动失败不得用 `@QuarkusTest` 断言（D7/M5）。
- **锁载体选项**：`--lock-provider` 的生效与冻结规则见 D14。
- **CLI 激活**：子命令要求 `nop.db.migration.enabled=true`（不隐式开启；否则退出码 1 并提示该键）。
- **输出**：WI9 只文本摘要（每个迁移 version/state/耗时/错误码）；`--json` 归 WI14。
- **端到端口径**：用户入口点定义为 picocli `MainCommand`（进程内）；uber-jar 打包属于发布形态，不在本 WI 语义证据内（构建成本高，且 `nop-cli` 打包壳不在本 WI Targets）。
- **Protected Area 证据**：owner doc `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` 必须更新（命令树、选项、退出码、互斥规则、保留命令、子命令计数 24→25）；`docs-for-ai/INDEX.md:265` 的计数同步；测试证据见 Phase 5/6。

**被拒方案**：(a) 不接 CLI、留给 WI13（roadmap WI9 明确要求 CLI 入口）；(b) 注册全部设计子命令并在未实现时返回 0（静默 no-op，违反 Minimum Rule #24）；(c) 在 CLI 内实现多版本回滚循环（与 WI11 重复，且没有锁内预览语义）；(d) 命令直接读 `BeanContainer` 取引擎（不可注入测试替身，且隐藏依赖）。

### D5 schema owner 语义与仲裁（lead 裁定 2026-12-23：仲裁 bean 在 `nop-orm`）

**决策**：`nop.orm.schema-owner = init | auto-upgrade | migrate | none`，大小写不敏感、trim；非法值类型化失败。

1. **缺省未设置**：由已启用开关推导——0 个 → `none`；1 个 → 对应 owner；≥2 个 → 启动失败并列出全部冲突开关与实际值。
2. **显式设置**：必须与已启用开关集合一致——该 owner 自己的开关为 true，其余为 false；`none` 要求全部 false。不一致 → 启动失败，错误列出 owner、全部冲突键与实际值（不只第一个）。显式 owner **不静默覆盖**旧开关。
3. **旧开关映射**：`nop.orm.init-database-schema` → `init`；`nop.orm.db-differ.auto-upgrade-database` → `auto-upgrade`；`nop.db.migration.enabled` → `migrate`。`nop.orm.init-database-data` 与 schema 演进正交，不参与。
4. **布尔语义（M2）**：三条路径开关一律按 `if-property` 的判定读取**最终配置字符串**——精确等于 `"true"` 才启用（`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/loader/BeanConditionEvaluator.java:324-343`）。以字符串形式提供的 `TRUE` / `1` / `y` 不启用（YAML 布尔字面量在进入配置系统前已被解析为布尔 `true`，属配置源类型转换，不是仲裁器的宽松解析）。仲裁器不得使用 `ConvertHelper.toBoolean` 等宽松转换，否则会出现“仲裁认为启用、bean 实际未创建”的假冲突。owner doc 写明该规则，并加用例：`assignConfigValue` 注入 `"1"` / `"y"` / `"TRUE"` 断言不启用，YAML 布尔 `true` 断言启用。
5. **模块可达性（M3）**：owner 解析到某路径（显式或推导）但该路径的实现模块不在 classpath 时，必须类型化启动失败，不得静默零执行。判定：`init` → nop-orm 内实现恒在；`auto-upgrade` → `nop-dbtool-core` 的 initializer 是否存在；`migrate` → 迁移引擎类是否存在。类存在性检查经可注入谓词，便于单测覆盖 present/absent；错误参数含缺失模块/类名。唯一避免该失败的方式是关闭对应开关（owner 随之回到其他值或 `none`）。
6. **owner 只声明与校验，不激活/停用路径**：物理激活仍由各路径自己的开关（IoC 条件）决定。原因：beans 条件无法表达“派生值 OR”，`on-expr` 在 `BeanConditionEvaluator.java:222-224` 被注释掉（未实现），且预 IoC 改写配置不在本 WI。
7. **per querySpace**：WI9 把该键视为全局声明，对所有 querySpace 使用同一 owner（设计只给一个键）；per-querySpace owner 表不在本 WI。
8. **仲裁位置（lead 裁定：`nop-orm`）**：在 `nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/beans/orm-defaults.beans.xml` 内放一个常驻、`ioc:force-init="true"`、`ioc:before` 两条 initializer 的仲裁 bean。它读取 `nop.orm.schema-owner` 与三条路径开关（init / auto-upgrade / migration-enabled）并做一致性校验，把解析结果作为只读值暴露。`nop-db-migration` 的启动 bean **消费已解析结果**，不重新判定 owner；owner 不是 `migrate` 时启动 bean 类型化拒绝（正常配置下仲裁器已先失败，这是纵深防御）。
   - **键常量 SSOT（M10）**：`nop.orm.schema-owner` 与两条旧开关在 `OrmConfigs`；`nop.db.migration.enabled` 的语义 owner 是迁移模块，但仲裁器必须读它。建议在 nop-orm 的 owner 支持面上声明一次该键常量（注释注明语义 owner），`nop-db-migration` 复用同一常量（依赖方向 `nop-db-migration → nop-orm` 允许）。**唯一性只约束 Java 常量声明**；beans XML 中 `<if-property name="...">` 的字面量是显式允许的重复（条件必须写字符串）。
   - **错误码归属**：owner 冲突错误码归 `nop-orm`（`OrmErrors`）——nop-orm 不能反向依赖 `DbMigrationErrors`；迁移入口自己的错误（locations、启动策略等）仍归 `DbMigrationErrors`。
   - **被拒**：只校验 init vs auto-upgrade（不覆盖 migrate）——WI9 出口要求三路径冲突有明确错误。
9. **缺省值**：键未设置且全关 = `none`，零行为变化。
10. **推荐部署值**（owner doc `docs-for-ai/02-core-guides/orm-model-design.md`）：生产 `migrate`；开发/临时库 `auto-upgrade`；空库/测试 `init`；关闭 `none`。
11. **错误码**：owner 冲突错误码归 nop-orm 的 `OrmErrors`，参数至少含 owner（或“unset”）、冲突键列表与每个键的实际值；错误文本必须一次列出全部冲突。迁移入口自身的错误（locations、启动策略等）归 `DbMigrationErrors`。
12. **既有测试配置（M1）**：`nop-autotest/nop-autotest-dbtool/src/test/resources/io/nop/dbtool/core/diff/db-diff-upgrade.yaml` 同时启用 init 与 auto-upgrade，新规则下必然冲突。处置：**关闭 `nop.orm.db-differ.auto-upgrade-database`**（保留 init 建基础 schema），并把 `TestDataBaseUpgradeInitializer` 改为直接调用 `DataBaseUpgrader`（不经条件 bean）；`@NopTestConfig(initDatabaseSchema = OptionalBoolean.TRUE)` 保留。验证矩阵必须包含 `nop-autotest-dbtool` 的测试运行。备选：关闭 init，在测试内手工调用 `DataBaseSchemaInitializer`。

**已裁定**（lead 2026-12-23）：显式 owner 与已启用开关冲突时启动失败，同时列出 owner 值与冲突开关；owner 绝不静默激活或关闭某条路径；owner 值与开关一致时正常；旧开关未显式指定 owner 时按设计映射，多个同时启用则失败并列冲突。据此，`owner=init` 而 init 开关为 false 也按“不一致”失败（声明必须与物理状态一致）。

### D6 配置键总表与优先级（建议）

**决策**：以本计划「配置键总表」为 WI9 的单一配置契约；启动入口与 CLI 共用同一个 context 工厂解析（D7），不在两处各写一套缺省。

**优先级**（从高到低，与 `01-architecture-baseline.md:329` 一致）：

1. 变更/回滚上的显式属性（例如迁移文件里的 `<rollback>` 声明、rollback/repair 请求上的显式 `allow-destructive`）。
2. 迁移头属性：`contexts` / `labels` / `runOn` / `ignore` / `failOnError` 由引擎逐迁移求值；它们**不覆盖入口级阻塞判定**（checksum、缺失、乱序、`DIRTY`/`RUNNING`、方言不支持、未知变更类型永远停止）。
3. 全局配置（`application.yaml` / `-D` / 环境变量，按平台配置源优先级）。CLI 选项是本次运行的全局配置覆盖，属本层，不高于迁移头属性。
4. 内置缺省。

注意：`failOnError` 是迁移头属性，只控制该迁移失败后是否继续后续迁移；全局 `fail-fast=false` 不改变 `DIRTY` 必须停止的规则（`01-architecture-baseline.md:329`；`04-execution-recovery-and-operations.md:176`）。

### D7 三入口同源与测试证据归属（建议）

**决策**：三入口必须调用同一个 `IMigrationEngine` bean 的同一命令实现，使用同一个 context 工厂与同一个锁工厂。WI9 只交付「命令壳 + 单迁移调用 + 接线证据」；多版本/计划/诊断语义归 WI11/WI13/WI14。

证据（不只是“类型存在”）：

1. **接线**：recording engine 断言启动 bean、CLI 命令、API 调用拿到同一 bean 实例并调用对应命令方法。
2. **端到端**：同一迁移集分别经启动 bean、CLI、API 执行；三次运行使用独立的全新库状态（独立 H2 库，或同一 H2 在每次运行前 `DROP ALL OBJECTS`），比较 ledger `history`/`change` 的 `version`、`state`、`checksum`、`type`、`attempt`、`run_kind`（`installedBy` 统一后可全等）。CLI 腿必须经自定义 picocli `IFactory`（`new CommandLine(new MainCommand(), factory)`），不是全局容器。
3. **无第二套路径**：入口层源码扫描零直接调用 scanner / executor / ledger（只经引擎门面）。

**测试模块与载体（每类矩阵写明载体，M5/B2）**：

| 矩阵 | 载体 |
|---|---|
| schema owner 冲突 / 缺省 / 顺序 / `warn` | `nop-cli-core` JUnit + **手工 nop-ioc 容器**（`BeanContainerHelper` / `AppBeanContainerLoader`）：每类用独立 beans/config 资源，失败用 `assertThrows` 包裹 `container.start()`；**不**修改共享 `application.yaml`。成功路径可选 `@QuarkusTest` + `@TestProfile` |
| CLI 解析 / 委派 / 退出码 | 纯 JUnit + **自定义 picocli `IFactory`** 注入 recording engine/context 工厂；`new CommandLine(new MainCommand(), factory)` |
| CLI 真实装配 | 手工 nop-ioc 容器（生产 beans 装配命令依赖）；`@QuarkusTest` 只用于成功路径，不做启动失败断言 |
| 三入口 H2 指纹 | 手工 nop-ioc 容器 + 独立 H2 库状态；启动 bean、CLI（IFactory）、API 各跑一次 |

- `nop-db-migration`：配置解析、context 工厂、per-location 扫描模式、启动逻辑直调、门面委派、beans XML 静态断言、services 删除。该模块**没有** `nop-ioc` 测试依赖，本 WI 不新增它。
- `nop-orm`：schema owner 解析与仲裁矩阵、布尔语义、模块可达性、键常量唯一性、beans XML 静态顺序断言（仲裁器的归属模块）。
- `nop-autotest-dbtool`：M1 的既有冲突配置处置后的测试运行。

### D8 模块 beans 的注册方式（建议）

**决策**：按 `IocConstants.VFS_PATH_AUTOCONFIG`（`nop-core-framework/nop-ioc/src/main/java/io/nop/ioc/IocConstants.java:45`）的约定新增模块 autoconfig 描述文件（文件名为 nop-db-migration.beans），内容指向 `/nop/db-migration/beans/default.beans.xml`，与 nop-orm / nop-dbtool / nop-dao 的既有机制一致。

**理由**：`AppBeanContainerLoader.isAppBeans` 只接受 `app.beans.xml` / `app-*.beans.xml`（`AppBeanContainerLoader.java:281-288`）；当前模块的 `default.beans.xml` 没有被任何容器发现（只有测试读它，`TestNoExecutorFallback.java:94`）。`/nop/autoconfig/*.beans` 是平台既有的模块装配机制（`IocConstants.VFS_PATH_AUTOCONFIG`）。

**被拒方案**：(a) 把文件改名为 `app.beans.xml`（与平台模块惯例不一致，且改变既有测试引用路径）；(b) 要求每个应用在 `nop.ioc.app-beans.files` 显式列出（模块自己的装配由消费者重复配置，易漏）。

**默认关闭零行为变化**：引擎 bean `lazy-init`；启动 bean 条件为 false；owner 仲裁在无冲突时无数据库效果。

### D9 locations / querySpaces 预检（建议）

**决策**：`enabled=true` 时，locations 必须非空，且每个 VFS 路径存在并**是目录**（可 `getChildren` 列举；普通文件不是合法 location）；否则类型化失败。

- `query-spaces` 缺省 `default`，去重归一后按字典序逐个执行；同一时刻只处理一个 querySpace（顺序契约由 `MigrationQuerySpaceOrder` helper 表达并有纯 helper 测试；实际多 querySpace 驱动归 WI22，`core/MigrationQuerySpaceOrder.java:33`）。
- 失败处理：`fail-fast=true` 停止后续 querySpace；`false` 继续；全部结束后按 D2 策略决定启动是否失败。
- 每个 location 预检后仍可能 0 个迁移文件：这是合法的“已是最新”，记录 INFO 摘要，不算失败。

**理由**：scanner 对空 paths 返回空列表（`MigrationFileScanner.java:151-153`），对不存在的目录也返回空（`:170-176`）；不预检会把配置错误伪装成“无迁移”。

**被拒方案**：直接改 scanner 在缺失路径时抛错（改变编程 API 语义，可能影响既有调用方；入口层预检即可）。

### D10 upgrade-ledger 锁同源与 querySpace 归一（建议）

**决策**：`upgrade-ledger` 经引擎门面执行，使用引擎已解析的 `MigrationLockFactory`（`MigrationEngine.newLockFactory`，`:370`），不重复获取外层锁，也不构造第二把锁。

- **querySpace 归一（M6）**：门面在调用升级前做与 `migrate` 相同的归一：`MigrationQuerySpaceOrder.normalize(querySpace)`，并在 `QuerySpaceEnv.runWithQuerySpace(qs, …)` 与 `ReadWriteHint.runWithPrimary(…)` 内执行（`migrate` 的同型路径见 `MigrationEngine.java:395`）。门面**不**取外层整轮锁（升级操作自己持锁，`MigrationLedgerUpgrade.java:152`）。
- **一致性断言**：测试用 recording lock + recording jdbc 断言锁的 `resourceId`（`db-migration/<normalized>`）与实际 SQL 使用的 querySpace 相同；`null` / 空白 querySpace 都归一为 `default`。
- **账本模型来源**：`MigrationLedgerModel` 从 VFS `/nop/db-migration/orm/app.orm.xml` 加载（`MigrationLedgerModel.java:30`、`:85`），不是 ORM session 实体元数据；门面不切换该来源。
- CLI 与 API 都调用同一门面；入口层不直接 `new MigrationLedgerUpgrade(...)` 选择载体。
- 理由：`MigrationLedgerUpgrade.upgrade` 自己会 `lock.withLock`（`MigrationLedgerUpgrade.java:152-158`）；若入口另建 `MigrationLockFactory.forGuardTable` 锁（`MigrationLockFactory.java:56-58`）而引擎选的是 `IResourceLockManager`，两把锁在不同存储上，互不排斥（WI4 D15 的混合载体风险）。querySpace 不归一则锁资源名与 SQL 目标可能指向不同库。

**被拒方案**：暴露只读的锁工厂访问器让 CLI 自己构造（调用方可能选错载体；“解析一次”契约被绕过）。

### D11 启动状态载体（建议）

**决策**：一个单例状态载体记录最近一次启动迁移：outcome（`SUCCESS` / `FAILED` / `DIRTY`）、errorCode、message、querySpace、开始/结束时间、每个 querySpace 的结果摘要。`fail` 与 `warn` 都写；`warn` 额外 ERROR 日志。

- 指标归 WI20，本 WI 不新增 meter。
- 备选：只用日志（不可查询、不可测试，拒绝）。

### D12 文档边界（建议）

- **WI9 更新**：
  - `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §十（配置总表）与 §九（`nop-dbtool` 依赖边界的实际形态：引擎运行时不依赖；`gen` 作者辅助包依赖 `nop-dbtool-core`，最终拆分归 WI19）。
  - `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §八/§十（入口与共存）。**必须改写 §十 中与“冲突即失败”矛盾的“显式组合”逃生门**（原文 `04:346` 允许“用户显式要求组合时用 ioc:after 写出顺序并承担重复 ALTER 风险”）：新规则是单一 owner，冲突即启动失败，不存在显式组合的合法配置。
  - `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md`（CLI owner doc：命令树、退出码、互斥规则、24→25 子命令计数）。
  - `docs-for-ai/02-core-guides/orm-model-design.md`（**schema 配置表的 owner**，不是 `model-first-development.md`：记录 `nop.orm.schema-owner`、四条取值、旧开关映射、布尔语义、推荐部署值）。
  - `docs-for-ai/INDEX.md`（`INDEX.md:265` 的子命令计数）。
- **WI21 拥有**：新的 db-migration owner doc、legacy 迁移指南、fixture 清理、旧路线图收口；WI9 不新建该 owner doc。
- `docs-for-ai/` 的改动遵守 SSOT：不写 WI/plan 编号、状态 token 或时间演化标记；`node ai-dev/tools/check-doc-links.mjs --strict` 必须 0 error。

### D13 per-location legacy 解析档（lead 裁定 2026-12-23：WI9 实现）

**决策**：location → `STRICT | LEGACY` 的映射在 WI9 实现，缺省 `STRICT`。

- **配置形态（建议）**：新增 `nop.db.migration.location-modes`（列表，`String[]` 注入，先例 `DataBaseSchemaInitializer.java:43-46`），每项形如 `path=mode`（`mode ∈ {strict, legacy}`，大小写不敏感）。未列出的 location 取全局 `nop.db.migration.parse-mode`（缺省 `strict`）。因此显式 STRICT 与显式 LEGACY 都能表达，缺省仍是 STRICT。
- 解析规则：按**最后一个** `=` 切分（允许路径含 `=`）；mode 非法、路径为空、路径不在 `locations` 中、同一路径重复出现且 mode 不同 → 类型化失败。重复且 mode 相同 → 归一。空白项丢弃。
- **扫描**：`MigrationContext` 携带该映射（`withJdbcTemplate` 拷贝必须包含它），`MigrationEngine.resolveMigrations` 按 location 分组，每组用对应模式调用 `MigrationFileScanner.scan(单 location, mode)`，合并后统一排序。JSON/XML/YAML 解析仍走同一 scanner/XDSL 路径，不出现第二套 parser。
- 无配置或未知 location → `STRICT`（`MigrationParseMode.STRICT` 是缺省，`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/MigrationParseMode.java:11`）。
- CLI：`--location-mode path=mode`（可重复）；全局 `--parse-mode` 保留为未列出 location 的缺省。
- **备选配置形态**：拆成 `locations` + `legacy-locations` 两个列表。更简单（无需解析 `=`），但无法在全局 `parse-mode=legacy` 时把单个 location 显式改回 STRICT；作为备选登记。
- 这是扫描模式选择的最小接线，不改变执行、账本、锁、事务语义。

### D14 启动 bean 与 CLI 互斥、锁载体冻结（lead 裁定 2026-12-23，B3）

**决策**：

1. **两个独立开关**：启动 bean 由 `nop.db.migration.startup.enabled`（缺省 false）控制；CLI 子命令要求 `nop.db.migration.enabled=true`（D4），但绝不依赖/触发 startup 开关。`nop-cli` 的缺省配置保持 `startup.enabled=false`。
2. **同进程互斥规则（Minors）**：`NopCliApplication.main` 在 `Quarkus.run` 之前把 `nop.db.migration.startup.enabled` 置为 false（若用户显式配置了 true，WARN 留痕），因此 **CLI 进程永不触发启动迁移**。启动 bean 只在非 CLI 进程由该开关控制。两者共享同一引擎与锁；CLI 进程的强制关闭是策略，不靠锁兜底。
3. **`--lock-provider` 生效顺序（M1）**：CLI 选项必须在**首次 `Provider.get()` 之前**写入全局配置；该写入由 `NopCliApplication`/命令装配在容器/引擎创建前完成（在 `NopCliApplication.main` 的 `Quarkus.run` 之前解析该选项并 `assignConfigValue`，或等价的启动装配点）。命令持有懒解析的引擎引用（`jakarta.inject.Provider<IMigrationEngine>` 或等价 supplier），只在选项已写入全局配置后取 `get()`。**不允许**把选项直接塞进 `MigrationContext` 绕过全局配置。
4. **冻结即类型化失败**：引擎的 `lockConfig(context)`（`MigrationEngine.java:356-365`；冻结分支在 `resolveLockConfig` `:312-330`）必须在载体已冻结且请求值与冻结值不同时抛 `ERR_DB_MIGRATION_LOCK_FAILED`（参数：requested、resolved、querySpace），**不得静默忽略**。相等则正常。
5. **测试载体**：(a) 写入全局配置 → 从容器取引擎 → recording lock 断言实际选 guard-table（**不得**用未初始化引擎绕过 `init()`）；(b) 已冻结 resource-lock + 请求 guard-table → 类型化失败；(c) 断言 `NopCliApplication.main` 在容器启动前把 startup 开关置 false（配置探针/顺序记录）；(d) `nop-cli` 缺省配置下启动 bean 不存在。

**备选**：(a) 命令急切注入引擎，永不接受 `--lock-provider`（不满足“必须生效”）；(b) 运行期直接改引擎字段（绕过 init 的冻结契约）；(c) 修订 WI4 D17，把载体解析推迟到首条命令（更大的契约变更，需另立裁定）。

## 配置键总表与优先级

> 单一配置契约（D6）。「WI9 接线」列：`是` = 本计划落地；`既有` = 已由平台/引擎提供；`预留` = 本 WI 不接，归后续 WI。

| 键 | 取值 / 类型 | 缺省 | WI9 接线 | 归属 | 备注 |
|---|---|---|---|---|---|
| `nop.db.migration.enabled` | boolean | `false` | 是 | WI9 | 迁移路径开关（CLI 可用性 + owner 映射）；启动入口另见下一行 |
| `nop.db.migration.startup.enabled` | boolean | `false` | 是 | WI9 | 只控制启动 bean（D1/D14）；CLI 子命令不依赖也不触发它；为 true 时要求 `enabled=true` 且 owner=migrate |
| `nop.db.migration.locations` | VFS 路径列表 | 无（enabled 时必须非空） | 是 | WI9 | CLI `--locations` 覆盖；空/缺失路径类型化失败 |
| `nop.db.migration.query-spaces` | 列表 | `default` | 是 | WI9 | CLI `--query-space`（可重复）覆盖；归一 + 字典序 |
| `nop.db.migration.fail-fast` | boolean | `true` | 是 | WI9 | 同时用于 context 与 querySpace 循环；CLI `--fail-fast` 覆盖 |
| `nop.db.migration.startup-fail-policy` | `fail` \| `warn` | `fail` | 是 | WI9 | 仅启动入口（D2）；非法值类型化失败 |
| `nop.orm.schema-owner` | `init` \| `auto-upgrade` \| `migrate` \| `none` | 未设置 = 推导 | 是 | WI9 | 显式值须与开关一致（D5）；全局适用所有 querySpace |
| `nop.orm.init-database-schema` | boolean | `false` | 既有 | nop-orm | 旧开关 → `init`（`OrmConfigs.java:51-52`） |
| `nop.orm.db-differ.auto-upgrade-database` | boolean | `false` | 既有 | nop-dbtool | 旧开关 → `auto-upgrade`（`OrmConfigs.java:66-67`） |
| `nop.db.migration.lock-provider` | `auto` \| `resource-lock` \| `guard-table` | `auto` | 是（透传） | WI4 / WI9 | 引擎初始化解析一次；选定后不切换 |
| `nop.db.migration.lock-wait-timeout` | duration | `30s` | 是（透传） | WI4 / WI9 | CLI 覆盖；只限制获取锁 |
| `nop.db.migration.lock-lease-time` | duration | `60s` | 是（透传） | WI4 / WI9 | 合法值 `>0` 且 `lease/3 >= 1ms` |
| `nop.db.migration.allow-destructive-rollback` | boolean | `false` | 是（context） | WI8 / WI9 | CLI `--allow-destructive-rollback` |
| `nop.db.migration.sql-escape-hatch` | `forbid` \| `allow` | `forbid` | 是（context） | WI6 / WI9 | CLI `--sql-escape-hatch` |
| `nop.db.migration.parse-mode` | `strict` \| `legacy` | `strict` | 是（context / CLI） | WI1 / WI9 | 未在 `location-modes` 中列出的 location 的缺省模式 |
| `nop.db.migration.location-modes` | `path=mode` 列表（`mode ∈ {strict, legacy}`） | 空 | 是 | WI9 | 每 location 显式覆盖；路径须在 `locations` 中，重复且 mode 不同类型化失败（D13） |
| `nop.db.migration.out-of-order` | `fail` \| `ignore` \| `execute` | `fail` | 预留 | WI13 | 无 context 字段 |
| `nop.db.migration.baseline-version` | string | 无 | 预留 | WI13 |  |
| `nop.db.migration.capture-before-image` | `never` \| `destructive` \| `always` | `destructive` | 预留 | WI11 | 无 context 字段 |
| `nop.orm.init-database-data` | boolean | `false` | 正交 | nop-orm | 数据初始化，不参与 schema owner（`OrmConfigs.java:55`） |

补充：

- **布尔键按最终配置字符串精确匹配 `"true"`**（与 `if-property` 相同）：字符串 `TRUE` / `1` / `y` 不启用；YAML 布尔字面量由配置源解析为 `true`（M2）。
- `installedBy` 不新增配置键：缺省取 `nop.application.name`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConfigs.java:49`），CLI 可 `--installed-by` 覆盖。
- `context` / `labels` 是 CLI/context 选项（`--context`、`--label`），不新增全局配置键（设计未列）。
- 迁移头属性（`contexts` / `labels` / `runOn` / `ignore` / `failOnError`）不是全局配置键；优先级见 D6。

## Execution Plan

> Phase 间依赖：Phase 2 依赖 Phase 1 的 owner 词汇与配置常量；Phase 3（编程 API 门面）依赖 Phase 2；Phase 4（启动入口）依赖 Phase 1+2+3，并直接断言 `IMigrationEngine.migrate`（不用具体类）；Phase 5（CLI）依赖 Phase 3+2；Phase 6 依赖 Phase 1–5 全部。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把该 Phase 标为 `completed`。

### Phase 1 - Schema owner 契约、nop-orm 仲裁与文档

Status: completed
Targets: `nop-persistence/nop-orm/src/main/java/io/nop/orm/OrmConfigs.java`、`nop-persistence/nop-orm/src/main/java/io/nop/orm/`（owner 解析与仲裁支持）、`nop-persistence/nop-orm/src/main/java/io/nop/orm/OrmErrors.java`、`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/beans/orm-defaults.beans.xml`、`nop-persistence/nop-orm/src/test/java/io/nop/orm/`、`nop-autotest/nop-autotest-dbtool/src/test/`（M1）、`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §九/§十、`04-execution-recovery-and-operations.md` §十、`docs-for-ai/02-core-guides/orm-model-design.md`

- Item Types: `Decision`, `Feature`, `Fix`, `Proof`

- [x] `Decision`：固化 owner 词汇、显式/推导规则、布尔语义（M2）、模块可达性（M3）、冲突集合与错误参数（D5）
- [x] `Feature`：`OrmConfigs` 增加 `nop.orm.schema-owner` 配置引用（唯一 Java 常量定义；缺省空 = 推导），旧开关缺省不变；仲裁输入的 `nop.db.migration.enabled` 常量只声明一次（注释注明语义 owner）
- [x] `Feature`：nop-orm 常驻仲裁 bean（`orm-defaults.beans.xml`，`ioc:force-init="true"`、`ioc:before` 两条 initializer），读取三个路径键、解析 owner 并暴露只读结果
- [x] `Fix`：`OrmErrors` 新增类型化错误码（owner、冲突键、每个键的实际值、缺失模块参数）
- [x] `Fix`：M1 既有冲突配置处置——`db-diff-upgrade.yaml` 关闭 `nop.orm.db-differ.auto-upgrade-database`（保留 init），`TestDataBaseUpgradeInitializer` 改直接调用 `DataBaseUpgrader`
- [x] `Proof`：nop-orm 单测覆盖解析矩阵（含 `TRUE`/`1`/`y` 不启用、模块缺失）+ beans XML 静态顺序断言（参考 `TestNoExecutorFallback.java:94` 读取 beans 文件的做法）
- [x] `Fix`：同步设计 01 §九/§十、04 §十（含删除“显式组合”逃生门）与 `orm-model-design.md` 的 schema owner 使用规则（不写 WI 编号）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 解析矩阵全绿：未设置 + 0/1/≥2 开关；显式 owner 匹配/不匹配；`none`；非法值（`TestSchemaOwnerArbiter`）
- [x] 布尔语义用例：字符串 `TRUE` / `1` / `y` 都不启用，YAML 布尔 `true` 启用，与 `if-property` 实际行为一致（M2）（`testOnlyExactStringTrueEnables`、`testAssignConfigValueStringValuesDoNotEnable`、`testAssignConfigValueYamlBooleanTrueEnables`）
- [x] 模块可达性用例：owner 解析到 `auto-upgrade` / `migrate` 但对应模块类不存在 → 类型化失败；`init` 恒在（M3）（`testMissingAutoUpgradeModuleFails`、`testMissingMigrationModuleFails`、`testInitAndNoneNeedNoOptionalModule`）
- [x] 冲突错误一次包含 owner（或 `unset`）、全部冲突键与每个键的实际值，不只报第一个（`testMultipleSwitchesWithoutOwnerFails`、`testAllThreeSwitchesWithoutOwnerReportsAllOfThem`、`testExplicitOwnerMismatchFails`）
- [x] 静态断言：仲裁 bean 在 `orm-defaults.beans.xml` 中声明 `ioc:force-init="true"` 且 `ioc:before` 覆盖 `io.nop.orm.initialize.DataBaseSchemaInitializer` 与 `io.nop.dbtool.core.initialize.DataBaseUpgradeInitializer`（`TestOrmDefaultsSchemaOwnerWiring.testArbiterBeanIsDeclaredBeforeBothInitializers`）
- [x] 全关、仅 init、仅 auto-upgrade、仅 migrate 四种单一路径均通过仲裁（零行为变化）（`testAllOffDerivesNone`、`testSingleSwitchDerivesItsOwner`）
- [x] `nop.orm.schema-owner` 的 **Java 常量声明唯一**（grep 零重复声明，测试或 `@Description` 除外）；beans XML 的 `<if-property name="...">` 字面量显式允许（M10）（`TestOrmDefaultsSchemaOwnerWiring.testSchemaOwnerKeyDeclaredOnceInJava`）
- [x] owner 冲突错误码在 `OrmErrors`（nop-orm 不能反向依赖 `DbMigrationErrors`）；迁移入口错误仍在 `DbMigrationErrors`（本 Phase 未改 `DbMigrationErrors`）
- [x] 解析结果可由 `nop-db-migration` 启动 bean 按类型只读获取（不重新判定）（接口经 `ioc:type` 导出 + 只读断言 `testResolutionIsStableAndReadOnly` + 依赖可达 `testMigrationModuleCanResolveTheType`；启动 bean 接线在 Phase 4）
- [x] M1 验证：`nop-autotest-dbtool` 的 `TestDataBaseUpgradeInitializer` 在新仲裁器下通过（不再同时启用 init 与 auto-upgrade）（1 test / 0 failure）
- [x] **端到端验证**：本 Phase 无数据库效果，不适用；容器级条件/顺序证据由 Phase 6 承接（显式依赖，不静默跳过）
- [x] **接线验证**：仲裁 bean 已在 nop-orm beans 文件中声明；Phase 6 的容器测试证明它先于两条 initializer 执行（静态顺序断言已完成，容器级顺序证据由 Phase 6 承接）
- [x] **无静默跳过**：非法 owner 值、冲突组合、缺失模块一律类型化失败
- [x] owner docs 已更新（01 §九/§十、04 §十、`orm-model-design.md`）
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：由 coordinator 在验收后串行写入）。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 2 - 共享入口支撑：配置绑定、context 工厂、per-location 模式、querySpace 顺序、启动状态

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（入口配置与 context 工厂）、`.../core/MigrationContext.java`、`.../core/MigrationEngine.java`（`resolveMigrations` 的按 location 分组、`lockConfig` 的冻结不一致检查）、`.../src/test/java/io/nop/db/migration/core/`、`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §十

- Item Types: `Feature`, `Fix`, `Proof`

- [x] `Feature`：入口配置载体（`@InjectValue`，字段非 private；AGENTS 约定）绑定配置键总表中 WI9 的键（`MigrationEntryConfig`）
- [x] `Feature`：context 工厂——querySpace 归一、方言从 `jdbcTemplate` 解析、locations 预检（存在且为目录）、options 映射、`installedBy` 缺省（`MigrationContextFactory`）
- [x] `Feature`：location → parse mode 映射（`location-modes`，D13）与按 location 分组扫描（`MigrationLocationModes` + `MigrationEngine.resolveMigrations`）
- [x] `Feature`：多 querySpace 顺序契约（顺序契约由 `MigrationQuerySpaceOrder` helper 表达并有纯 helper 测试；实际驱动归 WI22），失败按 fail-fast 停止/继续（`runInOrder(..., failFast)` 与 `BatchResult`）
- [x] `Feature`：启动状态载体（D11）（`MigrationStartupStatus` + `MigrationStartupFailPolicy`）
- [x] `Fix`：锁载体冻结后的请求不一致检测（D14 第 4 条；原 `MigrationEngine.java:312-330` 静默忽略）
- [x] `Proof`：缺省 / 覆盖 / 非法值 / 空 locations / 不存在或非目录路径 / 混合 STRICT+LEGACY location / querySpace 顺序 / 状态矩阵 / 冻结不一致

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 每个 WI9 键都有缺省测试与非法值测试；错误含键名与实际值（`TestMigrationEntryConfig`；`nop.orm.schema-owner` 由 Phase 1 的 `TestSchemaOwnerArbiter` 覆盖）
- [x] enabled 且 locations 为空 → 类型化失败（不是空计划成功）（`TestMigrationContextFactory.testEnabledWithoutLocationsIsTyped`）
- [x] 不存在或不是目录的 VFS location → 类型化失败（明确针对 `MigrationFileScanner.java:151-153` / `:170-176` 的静默风险）（`testMissingLocationIsTyped`、`testFileLocationIsNotADirectory`、`testRelativeLocationIsTyped`）
- [x] `location-modes`：缺省空；未列出的 location 取全局 `parse-mode`（缺省 `STRICT`）；重复且 mode 相同归一、mode 不同类型化失败；空白项丢弃；不在 `locations` 中的路径或非法 mode → 类型化失败（`TestMigrationLocationModes` 全部 9 个用例）
- [x] 混合扫描：同一命令中 strict location 的 legacy 资产被类型化拒绝，legacy location 的同一资产通过；无配置时全部 STRICT（D13）（`TestMigrationPerLocationScan` 6 个用例）
- [x] `MigrationContext.withJdbcTemplate` 拷贝包含 per-location 映射（行为断言或反射字段比对）（`TestMigrationContextFactory.testWithJdbcTemplateCopiesTheLocationModes`）
- [x] 扫描仍只经 `MigrationFileScanner`（源码扫描无第二套 parser / 无 `VirtualFileSystem.getChildren` 直调）（`TestMigrationEntrySourceBoundaries`）
- [x] `query-spaces`：缺省 `default`；重复/空值归一；乱序输入按字典序；任意时刻只处理一个（`testQuerySpacesDefaultToDefault`、`testQuerySpacesAreNormalizedDeduplicatedAndSorted`、`TestMigrationQuerySpaceOrder`）
- [x] `installedBy` 缺省取 `nop.application.name`；CLI 可覆盖（`TestMigrationContextFactory.testInstalledByDefaultsToApplicationNameAndCanBeOverridden`）
- [x] 配置解析阶段零数据库访问（测试断言无连接创建）（`testBuildingTheContextOpensNoDatabaseConnection`）
- [x] 锁载体已冻结且请求 provider 不同 → `ERR_DB_MIGRATION_LOCK_FAILED`（参数 requested/resolved/querySpace）；相同 → 正常（`TestMigrationLockCarrierFrozen` 6 个用例）
- [x] **端到端验证**：不触库，不适用；H2 端到端在 Phase 4/5/6（本 Phase 无数据库效果，显式由后续 Phase 承接）
- [x] **接线验证**：启动 bean 与 CLI 使用同一个 context 工厂（Phase 6 只断言启动 bean、CLI 命令与 API 三者引用同一 `IMigrationEngine` bean；context 工厂实例同一性未单独断言）（Phase 2 已断言唯一 context 创建点：`testTheEntryFactoryIsTheOnlyPlaceThatCreatesAContext`）
- [x] **无静默跳过**：非法枚举、空值、缺失路径、冻结不一致全部响亮失败
- [x] owner doc `01-architecture-baseline.md` §十 配置总表已同步
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入；本执行者按 lead 指令未写共享 daily log）

### Phase 3 - 编程 API 门面（`IMigrationEngine`）、upgrade-ledger 锁同源与单版本 rollback

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`（新建门面）、`.../core/MigrationEngine.java`、`.../core/MigrationWriteEntryRegistry.java`、`.../src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml`、`.../src/test/java/io/nop/db/migration/core/`

- Item Types: `Feature`, `Fix`, `Proof`

- [x] `Feature`：`IMigrationEngine` 命令门面（`migrate` / 单版本 `rollback` / `repair` / `upgrade-ledger`；D3）
- [x] `Feature`：`upgrade-ledger` 门面共享引擎锁工厂并做 querySpace 归一（D10/M6）
- [x] `Feature`：`rollback(version)` 只允许最新已应用版本，版本→模型解析在门面内（复用 `findMigration`；M8），且 latest 校验 + 解析 + `doRollback` 在同一 `withCommandLock` 临界区（M2）
- [x] `Fix`：写入口登记（`upgrade-ledger` 门面、`rollback(version)` 为 COMMAND）
- [x] `Proof`：门面委派、锁载体一致、querySpace 一致、rollback 负例、registry 反射覆盖

Exit Criteria:

- [x] 门面类型存在、`MigrationEngine` 实现它，且 `default.beans.xml` 以 `ioc:type` 导出该接口（静态断言；M11）；容器按类型解析在 Phase 6 断言（`TestMigrationEngineFacade.testMigrationEngineImplementsTheFacade`、`testBeansConfigExportsTheInterfaceType`）
- [x] 四个命令在 H2 上各至少一个成功路径，且都调用真实实现（非 stub）（`testMigrateThroughTheFacade`、`testRollbackByVersionThroughTheFacade`、`testRepairThroughTheFacade`、`testUpgradeLedgerThroughTheFacade`）
- [x] `upgrade-ledger` 与 `migrate` 使用同一 `MigrationLockConfig` 与同一载体（recording lock 断言同一 resourceId 与 provider）（`testUpgradeAndMigrateShareTheSameLockConfigAndCarrier`）
- [x] `upgrade-ledger` 的 querySpace 归一：`null` / 空白 / 显式值 → 锁 resourceId 与实际 SQL querySpace 相同（recording lock + recording jdbc）（`testUpgradeLedgerNormalizesTheQuerySpace`）
- [x] `rollback --version`：最新已应用版本成功；多 location 同版本、未应用版本、非最新已应用版本三个负例均类型化拒绝（M8）（`testRollbackByVersionThroughTheFacade`、`testDuplicateVersionAcrossLocationsIsRejected`、`testUnappliedVersionIsRejected`、`testNonLatestAppliedVersionIsRejected`）
- [x] `rollback --version` 的临界区：latest 校验、版本→模型解析、`doRollback` 在同一 `withCommandLock` 内（记录型锁证明锁的持有区间覆盖三者）；并发负例“解析后另一实例应用了更新版本”被该锁阻塞或二次校验拒绝，不产生回滚非最新版本（M2）（`testLatestCheckResolutionAndRollbackShareOneLock`、`testRogueApplyAfterResolutionIsRejectedByTheSecondCheck`、`testConcurrentMigrateWaitsForTheRollbackCriticalSection`）
- [x] `MigrationWriteEntryRegistry` 反射覆盖测试通过（新公共方法全部登记，未登记即失败）（`TestMigrationWriteEntryRegistry` 6 tests；含 `testEveryFacadeMethodIsARegisteredCommand`）
- [x] **接线验证**：门面方法委派到真实命令（H2 结果或 recording lock 证据），不是空壳；启动 bean/CLI 注入的正是该门面 bean（Phase 6 容器断言）
- [x] **无静默跳过**：未实现的命令不声明；声明即实现；`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0（`testTheFacadeDeclaresOnlyImplementedCommands`；scan 0 findings）
- [x] **端到端验证**：API 直接调用 `migrate` / `rollback` / `repair` 的 H2 结果；Phase 6 与另两入口比对
- [x] owner doc：`01-architecture-baseline.md` §四/§8.3 已描述该契约；若最终形态有差异则原地同步，否则明确 `No owner-doc update required`（No owner-doc update required：§四 已命名 `IMigrationEngine` 及 `upgrade-ledger`/`rollback`，§8.3 已写「接受 `MigrationContext`、不读全局单例、不依赖 CLI 参数」；本 Phase 门面是已命名命令的子集，由后续 WI 扩展，无契约差异）
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入）（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 4 - 启动入口接线与旧 initializer 删除

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml`、新建 `.../src/main/resources/_vfs/nop/autoconfig/nop-db-migration.beans`、`.../src/main/java/io/nop/db/migration/initialize/`、删除 `.../src/main/resources/META-INF/services/io.nop.core.initialize.ICoreInitializer`、`.../src/test/java/io/nop/db/migration/`

- Item Types: `Fix`, `Feature`, `Proof`

- [x] `Fix`：注册模块 beans（D8）
- [x] `Feature`：启动 bean（D1）——`if-property nop.db.migration.startup.enabled`、`ioc:force-init="true"`、`ioc:after`（session factory / 两条 initializer / owner 仲裁）、`@PostConstruct`
- [x] `Feature`：注入 `IMigrationEngine`（接口，不是具体类）与 nop-orm 仲裁器的只读解析结果；断言 `nop.db.migration.enabled=true` 且 owner=`migrate`，否则类型化拒绝
- [x] `Feature`：按 querySpace 执行 `IMigrationEngine.migrate`，聚合结果并按 D2 策略处置；写启动状态载体
- [x] `Fix`：删除空的 `DbMigrationInitializer` 与 services 注册
- [x] `Fix`：引擎 bean 改 `lazy-init="true"`
- [x] `Proof`：H2 直调启动逻辑、beans XML 静态断言、删除证据、注入类型的反射断言

Exit Criteria:

- [x] `META-INF/services/io.nop.core.initialize.ICoreInitializer` 不存在；`DbMigrationInitializer` 不存在；`git grep` 零注册（`TestDbMigrationStartupWiring.testOldInitializerAndServiceRegistrationAreRemoved`）
- [x] 启动 bean 声明含 `if-property nop.db.migration.startup.enabled`（**不是** `nop.db.migration.enabled`）、`ioc:force-init="true"`、`ioc:after` 含 `nopOrmSessionFactory`、两条 initializer、owner 仲裁（`testStartupBeanDeclaration`）
- [x] 反射断言：启动 bean 的引擎依赖字段/参数类型是 `IMigrationEngine`，不是 `MigrationEngine`（B1）；容器级装配在 Phase 6 断言（`testStartupBeanConsumesTheFacadeAndTheArbiterByType`）
- [x] 启动 bean 使用 nop-orm 仲裁器的已解析 owner（注入断言）；owner 非 `migrate` 或 `enabled=false` 时类型化拒绝且零数据库效果（`testOwnerMismatchIsTypedWithZeroDatabaseEffect`、`testUnresolvedOwnerIsTyped`、`testDisabledMigrationPathIsTyped`）
- [x] `/nop/autoconfig/nop-db-migration.beans` 指向模块 beans 文件（内容/路径静态断言）（`testAutoconfigRegistersTheModuleBeans`）
- [x] H2 空库 + 一个迁移：启动逻辑执行一次 `migrate`，history 为 `SUCCEEDED`，目标表存在（`testStartupAppliesThePendingMigrationOnH2`）
- [x] 失败 + `fail`：类型化异常抛出且保留原错误码；失败 + `warn`：不抛、状态载体为 `FAILED`（含 errorCode）、账本无 `SUCCEEDED`（ERROR 日志是运维证据，测试以状态载体断言）（`testFailPolicyRethrowsTheOriginalError`、`testWarnPolicyRecordsTheFailureAndNeverReportsSuccess`、`testWarnPolicyKeepsTheDirtyOutcome`、`testWarnPolicyNeverDowngradesConfigurationFailures`）
- [x] 多 querySpace：顺序执行；`fail-fast=true` 停止，`false` 继续；最终策略生效（`testMigrateRunsOncePerQuerySpaceInOrder`、`testFailFastStopsAfterTheFirstFailure`、`testFailFastFalseRunsEveryQuerySpace`）
- [x] **无静默跳过**：startup.enabled 但无 locations / 路径不存在 / 无 `jdbcTemplate` / owner 不符 → 类型化失败，不空跑（`testNoLocationsIsTyped`、`testMissingLocationIsTyped`、`testMissingJdbcTemplateIsTyped`、`testOwnerMismatchIsTypedWithZeroDatabaseEffect`）
- [x] **接线验证**：启动逻辑调用 `IMigrationEngine.migrate`（recording engine 断言每 querySpace 恰一次）（`testMigrateRunsOncePerQuerySpaceInOrder`）
- [x] **端到端验证**：本 Phase 为入口逻辑级 H2 直调；容器级三入口 E2E 在 Phase 6（显式依赖）
- [x] owner doc `04-execution-recovery-and-operations.md` §八 已同步最终形态
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入）（并行模式：coordinator 串行写入；本执行者按 lead 指令未写共享 daily log）

### Phase 5 - CLI 命令壳（`nop-cli-core`，Protected Area）

Status: completed
Targets: `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（新增 db-migration 命令族）、`.../commands/MainCommand.java`、`.../src/test/java/io/nop/cli/commands/`、`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md`、`docs-for-ai/INDEX.md`

- Item Types: `Feature`, `Fix`, `Proof`

- [x] `Feature`：`db-migration` 父命令 + `migrate` / `rollback` / `repair` / `upgrade-ledger` 四子命令（D4）
- [x] `Feature`：共享选项 mixin + 复用 Phase 2 的 context 工厂
- [x] `Feature`：子命令经自定义 picocli `IFactory` 构造并注入依赖（B2）；命令不读 `BeanContainer` 全局单例
- [x] `Fix`：退出码显式映射 `0/1/2/3`（M7 表，不依赖 `ErrorCode` 缺省 `-1`）
- [x] `Fix`：`--lock-provider` 在首次 `Provider.get()` 前写入全局配置（`NopCliApplication.main`/命令装配），冻结不一致类型化失败（D14）
- [x] `Fix`：`NopCliApplication.main` 在容器启动前把 `nop.db.migration.startup.enabled` 置 false（显式 true 时 WARN；D14）
- [x] `Proof`：注册、用法错误、委派、退出码、`new CommandLine(new MainCommand(), factory)` 端到端
- [x] `Fix`：更新 CLI owner doc（命令树、选项、退出码、互斥规则、保留命令、子命令计数 24→25）与 `INDEX.md` 计数

Exit Criteria:

- [x] `MainCommand` 子命令集合包含 `db-migration`；`db-migration` 的子命令恰为 `migrate` / `rollback` / `repair` / `upgrade-ledger`（`testDbMigrationIsRegisteredWithExactlyTheFourImplementedSubcommands`）
- [x] 未注册子命令（例如 `plan`）→ 退出码 2，零数据库效果（`testUnregisteredSubcommandIsAUsageErrorWithZeroDatabaseEffect`）
- [x] 缺必填参数 → 退出码 2（与 `TestCliGenMigrationCommand.java:74` 的既有测试口径一致）（`testMissingRequiredOptionIsAUsageError`、`testRepairRequiresExactlyOneAction`）
- [x] 退出码四类：成功 → 0；`DIRTY` / 补偿失败 → 3；其他失败（锁超时、升级未完成）→ 1；用法 → 2（每类各有测试；owner 冲突归容器启动，不在此测）（`testDirtyMigrationNeedsRepair`、`testCompensationFailureNeedsRepair`、`testLockTimeoutIsAGenericFailure`、`testLedgerUpgradeIncompleteIsAGenericFailure`、`testFailedMigrationResultIsAGenericFailure`）
- [x] recording engine（经 `IFactory` 注入）：每个子命令恰调用一个对应门面方法；命令层不直接访问 ledger / executor / `IJdbcTemplate` 执行路径，也不读 `BeanContainer`（`testMigrateDelegatesToTheFacade`、`testRollbackDelegatesToTheFacade`、`testRepairDelegatesToTheFacade`、`testUpgradeLedgerDelegatesToTheFacade`、`testCommandLayerReadsNoGlobalContainerAndNoExecutionPath`）
- [x] `--lock-provider`：引擎未初始化时按选项选择（recording lock）；已冻结且不一致 → 类型化失败；一致 → 正常（`testLockProviderOptionIsAppliedBeforeTheEngineIsResolved`）
- [x] `NopCliApplication` 的参数预处理在 `Quarkus.run` 之前执行：把 `nop.db.migration.startup.enabled` 置 false（显式 true 时 WARN）并把 `--lock-provider` 写入全局配置；预处理为包内可测方法，顺序由记录型断言证明；`nop-cli` 缺省配置下启动 bean 不存在（`testStartupSwitchIsForcedOffAndExplicitTrueWarns`、`testLockProviderIsWrittenBeforeTheEngineCouldResolve`、`testPreprocessingRunsBeforeQuarkusStarts`、`testDefaultCliConfigurationKeepsStartupMigrationOff`）
- [x] `nop.db.migration.enabled=false` 时 CLI 子命令 → 退出码 1 并提示该键（不隐式开启、不执行）（`testDisabledMigrationPathFailsWithTheRequiredKey`）
- [x] **端到端验证**：`new CommandLine(new MainCommand(), factory).execute("db-migration", …)` 在 H2 上完成一次真实迁移（`testMigrateEndToEndOnH2ThroughTheMainCommand`）
- [x] **接线验证**：命令从 `IFactory`/构造获得 `IMigrationEngine` 与 context 工厂（不是 `new`，不是全局单例）；容器级真实装配另有一条手工 nop-ioc 测试（D7）（`TestNopDbMigrationCommandFactory.testCommandsAreAssembledFromTheContainer`）
- [x] **无静默跳过**：未实现的选项/子命令不注册；错误不吞、不返回 0（未注册子命令/选项为用法错误；每条失败路径都有退出码断言）
- [x] **Protected Area 证据**：owner doc 已更新 + 上述测试；plan-first 由本计划（审查后）承担
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入；本执行者按 lead 指令未写共享 daily log）

### Phase 6 - 容器级条件/顺序矩阵、三入口同源 E2E、文档收口与 WI9 出口证据

Status: completed
Targets: `nop-runner/nop-cli-core/src/test/java/io/nop/cli/`（容器级测试）、`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §九/§十、`04-execution-recovery-and-operations.md` §八/§十、`docs-for-ai/02-core-guides/orm-model-design.md`、本计划 `Closure` 段

- Item Types: `Proof`, `Fix`, `Decision`

- [x] `Proof`：容器级条件矩阵（默认关闭 / 启用 / owner 冲突 / `warn`；载体见 D7）（`TestDbMigrationContainerMatrix`：`testDefaultOffStartsWithoutStartupBeanAndWithoutLedgerWrites`、`testEnabledStartupBeanRunsTheMigration`、`testSingleInitSwitchKeepsOwnerInitAndRunsOnlyTheInitProbe`、`testOwnerConflictFailsTheContainerAndListsEveryConflictKey`、`testOwnerConflictIsNotDowngradedByTheWarnPolicy`、`testWarnPolicyKeepsTheContainerUpWithAFailedStatusAndNoSucceededLedger`；手工 nop-ioc 容器 + `entry-matrix.beans.xml`，不改共享 `application.yaml`）
- [x] `Proof`：顺序探针只覆盖已声明的边：`owner 仲裁 → ORM init → dbtool → 启动迁移`（不新增到 `nopOrmSessionFactory` 的依赖边；M4/Minor）（`TestDbMigrationContainerMatrix.testDeclaredOrderIsArbiterThenOrmInitThenDbtoolThenStartup`：全开配置下断言拓扑序 arbiter < orm-init < dbtool < startup，且 `start()` 在 arbiter 处失败、两个 probe 从未创建；全链路无法运行期启动——多路径同开按设计必冲突且启动入口要求 owner=migrate，故以容器拓扑序断言声明边，运行时只证明 arbiter 最先）
- [x] `Proof`：三入口 H2 指纹比对（启动 bean / CLI IFactory / API）（`TestDbMigrationThreeEntryE2E.testStartupCliAndApiProduceTheSameLedgerFingerprint`：三次独立运行（每次 `DROP ALL OBJECTS`），history/change 的 version/state/checksum/type/attempt/run kind 指纹全等，`installedBy` 统一为 `nop.application.name`；同测试 `assertSame` 断言启动 bean、CLI 命令与 API 引用容器内同一 `IMigrationEngine` bean）
- [x] `Fix`：设计 01 §九/§十、04 §八/§十 与 `orm-model-design.md` 的最终一致性核对（核对结论：01 §十 两处不一致已修正——CLI 命令列表补 `upgrade-ledger`（与 04 §8.2、`IMigrationEngine` 命令面一致）、API 行删除已被 D3 拒绝的“构造式门面”；其余配置键、缺省值、schema owner 语义、启动入口、退出码与 CLI 子命令计数均与 live baseline 一致，04 §八/§十 与 `orm-model-design.md` 无需改动）
- [x] `Proof`：把 roadmap WI9 出口 → 证据映射表写入 `Closure`（见 `Closure` 段的「Roadmap WI9 Exit → Evidence Map」与「Phase 6 Execution Evidence」）

Exit Criteria:

- [x] 默认配置（三条路径开关 + startup 全关，测试用独立 beans/config 资源显式设置，不改共享 `application.yaml`）：容器启动成功；启动 bean 不存在；H2 上账本零写入（`TestDbMigrationContainerMatrix.testDefaultOffStartsWithoutStartupBeanAndWithoutLedgerWrites`：启动成功、`containsBean(startup)=false`、history/change 两表均未创建、owner=`none`）
- [x] `enabled=true` + `startup.enabled=true` + `owner=migrate` + 两条旧开关关闭：启动 bean 创建；顺序探针证明 `owner 仲裁 → ORM init → dbtool → 启动迁移`（只断言已声明的边）；迁移执行（`testEnabledStartupBeanRunsTheMigration`：启动 bean 创建、`topoIndex(arbiter) < topoIndex(startup)`、启动 bean 注入容器门面、`cli_e2e_t` 存在、history=`SUCCEEDED`、状态载 `SUCCESS`；完整声明链的顺序探针见 `testDeclaredOrderIsArbiterThenOrmInitThenDbtoolThenStartup`）
- [x] owner 冲突（例如 init 开关 + `enabled`，owner 未设；或 owner=init + `enabled`）：手工容器 `start()` 抛类型化错误并列出全部冲突键；即使 `startup-fail-policy=warn` 也失败（策略不适用于配置冲突）（`testOwnerConflictFailsTheContainerAndListsEveryConflictKey`：三开关全开，`nop.err.orm.schema-owner-conflict`，消息含 `unset` 与三个键名；`testOwnerConflictIsNotDowngradedByTheWarnPolicy`）
- [x] `warn`：容器启动成功；状态载体为 `FAILED`；账本无 `SUCCEEDED`（ERROR 日志为运维证据，不作测试断言）（`testWarnPolicyKeepsTheContainerUpWithAFailedStatusAndNoSucceededLedger`）
- [x] 容器测试载体：失败矩阵用 `QuarkusUnitTest` 不适用（本仓无该依赖，D7 登记）→ 使用手工 nop-ioc 容器 + `assertThrows`；成功矩阵可用 `@QuarkusTest` + `@TestProfile`；不改共享 `application.yaml`（M5）（两个测试类均用 `AppBeanContainerLoader.loadFromResource` 的手工容器；键值经配置 provider 赋值并在 `@AfterEach` 恢复，共享 `application.yaml` 未改）
- [x] **三入口同源**：同一迁移集经 startup / CLI（IFactory）/ API 三次独立运行（每次全新库状态），history/change 指纹一致（`installedBy` 统一后全等）；容器内断言三者引用同一 `IMigrationEngine` bean 实例（`TestDbMigrationThreeEntryE2E.testStartupCliAndApiProduceTheSameLedgerFingerprint`）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0（closure 时）（本次实测 EXIT=0；Plan Status 仍为 `active`，剩余未勾选只属 `Closure Gates` 的独立 closure audit 与审计证据（由 lead 发起，执行者不得自审），故只作 warning；标记 `completed` 前审计必须回填。见下方 Phase 6 执行证据）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（全仓 EXIT=0（0 errors）；15 warnings 中 7 条来自本计划，warning 不改变退出码）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0（`nop-cli-core` 如适用同样通过）（EXIT=0：212 个 java 文件，0 findings）
- [x] `nop-db-migration` 全量测试绿；`nop-cli-core` focused 测试绿；`nop-orm` focused 测试绿；`nop-autotest-dbtool` 相关测试绿（nop-ib）（见下方 Phase 6 执行证据：nop-db-migration 832 run；其中 9 个双进程测试在 nop-ib fork 中缺 `surefire.test.class.path`，按文档化回滚用直接 Maven 重跑 9/9 通过；nop-cli-core focused 38 run、nop-orm focused 23 run、nop-autotest-dbtool 1 run，均 0 failure）
- [x] roadmap WI9 出口映射表（三入口同源 / 默认关闭零行为变化 / 冲突配置明确错误）已写入 `Closure`
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入）（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写共享 daily log）

#### Phase 6 执行证据

- 新增测试载体（`nop-runner/nop-cli-core/src/test/`）：
  - `java/io/nop/cli/dbmigration/TestDbMigrationContainerMatrix.java`（8 tests）：容器级条件矩阵、owner 冲突、`warn`、声明顺序探针。
  - `java/io/nop/cli/dbmigration/TestDbMigrationThreeEntryE2E.java`（1 test）：三入口 H2 指纹与同一门面实例。
  - `java/io/nop/cli/dbmigration/TestJdbcSupport.java`、`EntryOrderProbe.java`（测试 bean）。
  - `resources/_vfs/nop/cli/db-migration/beans/entry-matrix.beans.xml`（导入生产模块 beans + 真实 arbiter + 复用生产 id 的顺序 probe + H2 JDBC seam）、`resources/_vfs/nop/cli/db-migration/broken/V1.0.0__broken.migration.xml`。
- 测试命令与结果（nop-ib 快路径）：
  - `~/nop-ib/bin/ib-run test -pl nop-db-migration` → **832 run / 9 failed / 0 errors / 0 skipped**。9 个失败全部是 `TestCrashRecoveryTwoProcess`（7）与 `TestMigrationLockTwoProcess`（2），原因：nop-ib junit-fork 未设置 `surefire.test.class.path`，双进程测试无法拉起子 JVM；与迁移逻辑无关。
  - 回退直接 Maven（记录原因：nop-ib fork 缺少 surefire 属性）：
    `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='TestCrashRecoveryTwoProcess,TestMigrationLockTwoProcess' -Dsurefire.failIfNoSpecifiedTests=false`
    → **9 tests / 0 failures / 0 errors / 0 skipped**，`BUILD SUCCESS`。合计 832/832 通过。
  - `~/nop-ib/bin/ib-run test --class nop-cli-core:...` 五个 focused 类 → **38 run / 0 failed**（`TestCliDbMigrationCommand` 18、`TestNopDbMigrationCommandFactory` 2、`TestNopCliApplicationPreprocessing` 9、`TestDbMigrationContainerMatrix` 8、`TestDbMigrationThreeEntryE2E` 1）。
  - `~/nop-ib/bin/ib-run test --class nop-orm:io.nop.orm.schema.TestSchemaOwnerArbiter --class nop-orm:io.nop.orm.schema.TestOrmDefaultsSchemaOwnerWiring` → **23 run / 0 failed**（19 + 4）。
  - `~/nop-ib/bin/ib-run test --class nop-autotest-dbtool:io.nop.dbtool.core.diff.TestDataBaseUpgradeInitializer` → **1 run / 0 failed**。
- 三脚本退出码：
  - `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` → **EXIT=0**（212 文件，0 findings）。
  - `node ai-dev/tools/check-doc-links.mjs --strict` → **EXIT=0**（0 errors；15 warnings 中 7 条来自本计划，warning 不改变退出码）。
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2671-wi9-entry-wiring-and-schema-owner.md --strict` → **EXIT=0**（审计实测；当时 Plan Status 仍为 `active`，`Closure Gates` 的未勾选项与审计证据占位只产生 warning，不改变退出码；收口后复跑仍为 0）。
- 无静默跳过：新增测试类无空方法体/`return null` 占位；每个矩阵用例要么断言成功路径，要么用 `assertThrows` 断言类型化失败并断言零数据库效果。Phase 6 不新增生产代码。

## Risks And Rollback

- **启动期自动迁移风险**：应用启动即执行 DDL，长迁移会拉长启动、失败会阻断启动。缓解：`startup.enabled` 缺省 false；`startup-fail-policy` 显式选择；owner doc 写明生产使用前提（先 dry-run / 备份，WI14 提供 dry-run）。回滚：关闭 `nop.db.migration.startup.enabled` 即停止启动期执行（CLI 的 `enabled` 独立）；已执行的数据库变更不会自动撤销，靠账本与 `rollback`/`repair` 处置。
- **owner 冲突会让既有双开关部署启动失败**：这是 G-5 (a) 的预期行为，不是回归；仲裁器在 nop-orm 的 ORM init 之前抛错，因此不会出现“先建表再报冲突”。已知既有冲突：`nop-autotest-dbtool` 的 `db-diff-upgrade.yaml`（M1，Phase 1 处置）。缓解：错误文本列出全部冲突键与修复建议；owner doc 给出迁移步骤（先关旧开关再设 owner）。
- **布尔/模块可达性语义**：用宽松布尔转换或忽略缺失模块会让“看起来启用但实际零执行”。缓解：与 `if-property` 相同的精确 `"true"` 判定 + 可注入的类存在性检查 + 类型化失败。
- **锁载体冻结与入口互斥**：`--lock-provider` 在引擎初始化后无法改变；启动 bean 与 CLI 同进程会双重执行。缓解：D14 的“先写全局配置再取引擎”顺序、冻结不一致类型化失败、`NopCliApplication.main` 在容器启动前关闭 startup 开关；`nop-cli` 缺省 `startup.enabled=false`。
- **模块 beans 从“未装配”变为“装配”**：引擎 bean 从不存在变为懒加载单例，owner 仲裁每次启动运行。缓解：引擎 `lazy-init`；仲裁无冲突时零数据库效果；默认关闭的启动 bean 不创建。
- **`nop-cli-core` 是 Protected Area**：不得在 plan audit 前执行。缓解：本计划即 plan-first 产物；执行前独立 review。
- **nop-cli 测试容器的既有配置是 `init-database-schema: true`**（`nop-runner/nop-cli-core/src/test/resources/application.yaml:14`）：owner 推导会得到 `init`。新增迁移 E2E 必须用独立 beans/config 资源或 `@TestProfile`，**不得运行期修改共享 `application.yaml`**；本仓无 `QuarkusUnitTest` 依赖，启动失败断言用手工 nop-ioc 容器（D7/M5）。
- **测试环境**：nop-ib 可能不可用（JDK class 版本不匹配等），需按 AGENTS.md 回退 Maven 并记录；H2 与 Quarkus 容器测试可能对时序敏感。缓解：有界等待、每测试独立 H2、失败带日志。
- **混合载体/混合版本部署**（WI4 D15 遗留）：同一数据库两种锁载体互不排斥。本 WI 只保证入口不自行选载体；部署约束由 owner doc 与 WI22 运维收口。
- **真实数据库差异**：H2 是测试方言；MySQL/PostgreSQL/Oracle/SQL Server 的真库行为归 WI17。

## Closure Gates

> 关闭条件：本 section 所有条目、每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 证据写入 `Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] roadmap WI9 三个出口全部达成：三入口同源；默认关闭零行为变化；冲突配置有明确错误
- [x] 所有 in-scope confirmed live defects 已修复
- [x] 所有 in-scope confirmed contract drifts 已收敛或有明确 successor WI
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 启动入口唯一：`DbMigrationInitializer` 与 services 注册已删除；无第二个 `ICoreInitializer` 入口；启动 bean 只由 `nop.db.migration.startup.enabled` 控制
- [x] 模块 beans 经平台机制可达；`nopMigrationEngine` 在应用容器中可解析
- [x] `IMigrationEngine` 接口落地、`MigrationEngine` 实现、bean 以接口导出（不暴露具体类）；`upgrade-ledger` 与 `migrate` 锁同源且 querySpace 归一一致
- [x] per-location STRICT/LEGACY 映射落地并测试（D13）
- [x] `nop-cli db-migration` 四子命令、退出码 `0/1/2/3` 映射表、`--lock-provider` 冻结不一致类型化失败、CLI 进程启动开关覆盖、owner doc（含 25 子命令计数）与测试证据齐全（Protected Area）
- [x] schema owner 冲突矩阵全绿（nop-orm 仲裁器）；布尔语义与模块可达性有测试；错误一次列出全部冲突键与 owner 值
- [x] M1 的既有冲突配置已处置，`nop-autotest-dbtool` 相关测试绿
- [x] 三入口 H2 指纹一致；默认关闭容器测试无账本写入
- [x] 受影响的 owner docs 已同步到 live baseline，或明确 `No owner-doc update required`
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（不同 task_id，非实现者）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）启动 bean → 引擎 → 执行 → 账本的运行时调用链连通，（b）CLI 命令确实调用引擎门面，（c）无空方法体/静默跳过/no-op 作为正常实现
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2671-wi9-entry-wiring-and-schema-owner.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] 模块 `check` / `test` 通过（nop-ib；不可用时按记录回退 Maven）

## Deferred But Adjudicated

### native-image `nop-vfs-index.txt` 对新 beans 资源的覆盖

- Classification: `optimization candidate`
- Why Not Blocking Closure: 该索引由 `GraalvmConfigGenerator` 生成（`nop-kernel/nop-codegen/src/main/java/io/nop/codegen/graalvm/GraalvmConfigGenerator.java:98`），不是手写文件；WI9 的出口是 JVM CLI/启动入口，native 构建不在本 WI 验证范围。
- Successor Required: `yes`
- Successor Path: WI22 或多库/发布形态收口时验证 native 构建

### per-querySpace owner 表

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 设计只定义单个 `nop.orm.schema-owner` 键；WI9 对所有 querySpace 使用同一 owner，单一 owner 的不变式已满足。需要差异化时再加显式配置语法。
- Successor Required: `no`
- Successor Path: 无（有真实诉求时另立 WI）

## Non-Blocking Follow-ups

- WI11 接多版本回滚选择与 `rollback --dry-run`（WI9 只允许回滚最新已应用版本）。
- WI13 / WI14 / WI19 在 `db-migration` 命令树上追加各自子命令与选项（`plan` / `validate` / `info` / `baseline` / `fake` / `generate`），复用 WI9 的父命令与 context 工厂。
- WI19 拆分 `gen` 作者辅助包到 CLI 层，消除 `nop-db-migration → nop-dbtool-core` 的反向依赖（WI9 只在 owner doc 记录实际边界）。
- WI20 为启动失败补指标与事件（WI9 只有状态载体 + ERROR 日志）。
- WI21 撰写 `docs-for-ai/` 的 db-migration owner doc、legacy 迁移指南并收口旧路线图。
- WI22 收口多 querySpace 完整驱动、per-querySpace 执行隔离与运维部署约束（混合锁载体等）。
- `nop-cli` 的 uber-jar smoke 可作为发布验证补充（本 WI 的语义证据在 `MainCommand`/picocli 层，见 D4）。
- `MigrationLocationModes.modeOf` 当前仅测试调用（生产按 location 查表走 `MigrationContext`）；若后续需要统一，可让生产路径复用它。
- 预启动 WARN（`NopCliApplication.preprocessArgs`）在 Quarkus 启动前读配置，看不到 `application.yaml` 中显式写的 `nop.db.migration.startup.enabled=true`；CLI 仍强制置 false，WARN 只覆盖启动前可见的配置源（系统属性/环境变量/命令行）。

## Closure

Status Note: WI9 出口达成：Phase 1–6 全部完成；独立 closure audit 裁决 APPROVED-with-corrections（无行为缺陷），七项修正已全部落地；`Plan Status` 收口为 `completed`。
Completed: 2026-12-23

**Roadmap WI9 Exit → Evidence Map**

> roadmap WI9 出口（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:277-282`）逐条映射到可运行证据。

| roadmap WI9 出口 | 证据 | 结果 |
|---|---|---|
| 三入口同源 | `TestDbMigrationThreeEntryE2E.testStartupCliAndApiProduceTheSameLedgerFingerprint`：同一迁移集经 startup bean、CLI（`new CommandLine(new MainCommand(), NopDbMigrationCommandFactory)`）、API（`IMigrationEngine.migrate`）三次独立运行（每次 `DROP ALL OBJECTS`），history/change 的 version/state/checksum/type/attempt/run kind 指纹全等，`installedBy` 统一；同测试 `assertSame` 断言启动 bean 字段、CLI 命令与 API 引用容器内同一 `IMigrationEngine` bean。辅助：`TestNopDbMigrationCommandFactory.testCommandsAreAssembledFromTheContainer`、`TestMigrationEngineFacade` | PASS |
| 默认关闭零行为变化 | `TestDbMigrationContainerMatrix.testDefaultOffStartsWithoutStartupBeanAndWithoutLedgerWrites`：四开关全关时容器启动成功、启动 bean 不存在、owner=`none`、H2 上 history/change 两表均未创建；`TestSchemaOwnerArbiter.testAllOffDerivesNone` | PASS |
| 冲突配置有明确错误 | `TestDbMigrationContainerMatrix.testOwnerConflictFailsTheContainerAndListsEveryConflictKey`：三路径同开时 `start()` 抛 `nop.err.orm.schema-owner-conflict`，消息含 owner=`unset` 与三个冲突键；`testOwnerConflictIsNotDowngradedByTheWarnPolicy`：`startup-fail-policy=warn` 不降级配置冲突。辅助：`TestSchemaOwnerArbiter.testMultipleSwitchesWithoutOwnerFails`、`testAllThreeSwitchesWithoutOwnerReportsAllOfThem`、`testExplicitOwnerMismatchFails` | PASS |

**Phase 6 Execution Evidence**

- 容器级条件矩阵（默认关闭 / 启用 / owner 冲突 / `warn`）：`TestDbMigrationContainerMatrix`（8 tests，手工 nop-ioc 容器 + `entry-matrix.beans.xml`，未改共享 `application.yaml`）。
- 顺序探针（只断言已声明的边 `owner 仲裁 → ORM init → dbtool → 启动迁移`）：`TestDbMigrationContainerMatrix.testDeclaredOrderIsArbiterThenOrmInitThenDbtoolThenStartup`（拓扑序 + 运行时 arbiter 先失败、probe 未创建）。全链路无法在合法配置下同时启动：多路径同开必冲突且启动入口要求 owner=`migrate`。
- `warn`：`testWarnPolicyKeepsTheContainerUpWithAFailedStatusAndNoSucceededLedger`（容器启动成功、状态载体 `FAILED`、账本无 `SUCCEEDED`）。
- 三入口 H2 指纹：`TestDbMigrationThreeEntryE2E`（1 test）。
- 文档核对：01 §十 修正两处（CLI 列表补 `upgrade-ledger`、API 行去掉被 D3 拒绝的“构造式门面”）；04 §八/§十 与 `orm-model-design.md` 与 live baseline 一致，无需改动。
- 测试计数：nop-db-migration 832 run（9 个双进程测试经直接 Maven 回退 9/9 通过）；nop-cli-core focused 38 run；nop-orm focused 23 run；nop-autotest-dbtool 1 run；全部 0 failure。
- 三脚本：`scan-hollow-implementations` EXIT=0（212 文件，0 findings）；`check-doc-links --strict` EXIT=0；`check-plan-checklist --strict` EXIT=0（Plan Status 仍为 `active`：Closure Gates 的未勾选项只作 warning；标记 `completed` 前必须由 lead 的 closure audit 回填证据）。

Closure Audit Evidence:

- Reviewer / Agent: `wi9-closure-auditor`（独立子 agent，非实现者）
- Audit Session: subagent `wi9-closure-auditor`
- Evidence: 裁决 APPROVED-with-corrections（无行为缺陷）。审计复跑：nop-orm 23/23、nop-db-migration focused 95/95、nop-cli-core 38/38（合计 156 tests / 0 failed）。Exit Criteria 81 条中 73 条 PASS；6 项 daily-log 条目已补齐（coordinator 写入 `ai-dev/logs/2026/12-23.md`）；2 项未独立证实（M1 测试、Phase 6 全量）已由复跑/配置核对承接。三脚本退出码 0/0/0；Anti-Hollow PASS；Deferred 诚实性 PASS。

Follow-up:

- 无 plan-owned 剩余工作；roadmap WI9 状态块由 coordinator 更新（本计划不改 roadmap）。
