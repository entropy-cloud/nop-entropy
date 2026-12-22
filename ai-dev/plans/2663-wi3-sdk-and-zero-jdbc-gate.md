# 2663 WI3 迁移 SDK 门面与零裸 JDBC 强制

> Plan Status: active
> Last Reviewed: 2026-12-22
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI3；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §7
> Related: `2662-wi2-ledger-bootstrap-checksum-state-machine.md`（WI2 账本）、`2664-wi4-migration-lock.md`（WI4 锁载体，已完成）
> Revision Note: 第一版计划在 WI4 之前起草并被独立审查判 FAIL（7 Blocker）。WI4 已先执行并收口，本版按「WI4 之后」的 live 基线重写：锁族裸 JDBC 已由 WI4 清除，本计划只剩 SDK 门面、时间戳/元数据清理与双门禁。

## Purpose

给 `customChange` 等扩展点一个**只含平台抽象**的迁移 SDK 门面，并把「零裸 JDBC」从愿景变成模块构建的硬门禁：Checkstyle `IllegalImport` 与源码扫描测试同时禁止 `java.sql`/`javax.sql` 导入、`runWithConnection` 与 `jdbcGet`/`jdbcSet` 调用。为通过门禁，清理模块内剩余的裸 JDBC 面（`java.sql.Timestamp`、索引元数据探测）。

## Current Baseline

> 口径：基线提交 **`99c1eeb131`**（本会话 WI0/WI1/WI2/WI4 已提交；并发会话的其他改动不在本计划文件面）。模块测试基线：WI4 收口时 312 tests / 0 failed（直接 Maven 回退；nop-ib 快路径因上游 `nop-ioc` JDK class 版本不匹配暂不可用）。

- `java.sql`/`javax.sql` 导入共 **6** 个手写 main 文件：
  - 仅 `java.sql.Timestamp`（5）：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java:14`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerUpgradeMarkerStore.java:13`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerUpgrade.java:22`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java:26`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:63`。
  - 真实 JDBC 对象（1）：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/IndexExistsChecker.java:11-14`（`Connection`/`DatabaseMetaData`/`ResultSet`/`SQLException`）。
- 生成的 ORM 实体也导入 `java.sql.Timestamp`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/entity/_gen/_NopDbMigrationHistory.java`、`_NopDbMigrationChange.java`、`_NopDbMigrationLedgerUpgrade.java`）——来自 `app.orm.xml` 的时间域（如 `createTime` 为 `stdSqlType="TIMESTAMP"`，`app.orm.xml:30`）。生成物不得手改。
- 禁止调用点：`jdbcTemplate.runWithConnection` 仅 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/IndexExistsChecker.java:52`；`jdbcGet*`/`jdbcSet*` main 零命中。
- 锁族裸 JDBC 已由 WI4 清除：`AbstractAdvisoryLockGuard`/`MySqlAdvisoryLockGuard`/`PostgresAdvisoryLockGuard` 已删除，`GuardTableLockGuard` 已重写为 `IJdbcTemplate` + 租约。
- `customChange` 的 XPL scope 只注入 `context` / `dialect` / `change`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/CustomChangeExecutor.java`），**无** `Connection`/`DataSource`；无 `IMigrationSdk`。
- `IJdbcTemplate.existsIndex(querySpace, schemaName, tableName, indexName)` 是 default 方法，基接口抛 `UnsupportedOperationException`（`IJdbcTemplate.java:57`）；`JdbcTemplateImpl` 有实现，`tableName` 为空时返回 false。
- 模块无 checkstyle 配置或插件；本机 `~/.m2` 有 `checkstyle 10.21.4` 与 `maven-checkstyle-plugin 3.6.0`（可离线）。
- `nop-ib check` 是 compile + JUnit，不跑 Maven 生命周期；绑定在 `verify` 的 checkstyle 插件不会被它执行。

## Goals

- `IMigrationSdk` 只暴露 `IJdbcTemplate` / `IOrmTemplate` / `ITransactionTemplate` / `IDialect` / `MigrationContext`，并注入到 `customChange` 的 XPL scope。
- 模块 `src/main/java`（含生成物）对 `java.sql` / `javax.sql` 零导入，对 `runWithConnection` / `jdbcGet*` / `jdbcSet*` 零调用，由 Checkstyle `IllegalImport` 与源码扫描测试双门禁证明；两者都在 `ib test` 的日常路径中执行。
- 门禁逻辑在隔离 fixture 上可证明「违规即红」，不靠污染共享工作区。
- `IndexExistsChecker` 改走 `IJdbcTemplate.existsIndex`。

## Non-Goals

- 不实现整轮锁、租约、载体选择（WI4，已完成）。
- 不实现账本形态、状态机、升级协议（WI2，已完成）。
- 不实现事务协调器与 DDL 事务能力位（WI5）。
- 不改 `nop-cli-core` / 启动入口（WI9）。
- 不改 `docs-for-ai/` owner doc（WI21）；不改 v1 路线图状态。
- 不裁决任何门（G-9 已由裁决人于 2026-12-21 裁决）。
- 不收紧全仓其他模块的裸 JDBC。

## Scope

### In Scope

- 新增 `io.nop.db.migration.sdk`（`IMigrationSdk` + 实现）。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/CustomChangeExecutor.java` 的 XPL scope 注入。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/IndexExistsChecker.java`。
- 时间域与时间戳消费点（`app.orm.xml` 时间域、5 个手写文件、生成实体重生成）。
- `nop-persistence/nop-db-migration/pom.xml`（test 作用域 checkstyle）与模块内 checkstyle 规则文件。
- 新增源码扫描测试、Checkstyle 门禁测试、SDK 测试。

### Out Of Scope

- 锁的实现（WI4 已完成）。
- 其他模块的裸 JDBC。
- 真库矩阵（WI17）。

## 平台复用（引用 v2 roadmap「平台复用表」）

| 复用表行 | 本计划如何复用 |
|---|---|
| SQL 执行与元数据探测 | 全部数据库访问经 `IJdbcTemplate`（`existsIndex`、`executeUpdate`、`executeQuery` + `IDataRow`）；禁止 `Connection`/`Statement`/`ResultSet`/`DatabaseMetaData` |
| 方言 | `IDialect` 的类型、转义、字面量；`existsIndex` 内部按方言处理元数据 |
| ORM 模型元数据 | 账本实体由 `app.orm.xml` 生成；时间戳类型由 ORM 模型决定，不在 `_gen` 手改 |
| 错误码 | 全部类型化失败经 `DbMigrationErrors` + `ErrorCode` |
| 指标与时钟 | 时间值统一 `java.time` 与 `CoreMetrics` |

## Design Decisions

| ID | 决策 | 理由 / 被拒方案 |
|---|---|---|
| D1 | **SDK 形态**：`IMigrationSdk` 是只读门面接口（`getJdbcTemplate` / `getOrmTemplate` / `getTransactionTemplate` / `getDialect` / `getMigrationContext`），实现 `MigrationSdk` 只由 `MigrationContext` 构造（dialect 从 context 取，不另收参数）；“只读”指接口面，不承诺返回对象不可变（`MigrationContext` 有 setter，文档写明）。`customChange` scope 注入 `sdk`，保留既有 `context`/`dialect`/`change`。`getOrmTemplate` 在无 ORM template 时**抛类型化 `UnsupportedOperationException`（带错误码）而不是返回 null**；测试断言显式失败。 | 设计 01 对象表与 03 §7.2/§7.3。被拒：(a) 只暴露 context；(b) 删除旧变量（破坏既有脚本）。 |
| D2 | **消除 `Timestamp` 的根因在 ORM 模型**：给时间域**以及全部 5 个显式声明 `stdDataType="timestamp"` 的时间列**同时改为 `stdDataType="datetime"`（保留 `stdSqlType="TIMESTAMP"`），否则 `OrmModelInitializer` 以 `ERR_ORM_MODEL_COL_DATA_TYPE_NOT_MATCH_DOMAIN_DEFINITION` 拒绝加载。生成实体字段因此为 `java.time.LocalDateTime`；手写代码同步改用 `LocalDateTime` 并处理 `MigrationRecord` 边界；经官方生成器重生成 `_gen` 并加 ORM 加载测试。**不采用** `stdSqlType="DATETIME"` 回退（MySQL TIMESTAMP→DATETIME(3) 丢毫秒、PG/Oracle/MSSQL 映射不同、既有表不会自动 ALTER）；datetime 仍不行则上报 lead。**不允许**把 `_gen` 手改或永久排除出门禁。 | 生成物不得手改；门禁覆盖 `src/main/java` 就必须让模型产出干净代码。被拒：(a) 给 `_gen` 开永久例外；(b) 保留 `Timestamp` 并降级门禁。 |
| D3 | **`IndexExistsChecker` 改 `jdbcTemplate.existsIndex(querySpace, schemaName, tableName, indexName)`**；`tableName` 为空时抛新增类型化错误 `ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED`（xdef 说 tableName 可选，但平台实现空表名返回 false，不能把“未知”当“不存在”）。`expect=NOT_EXISTS` 的语义保持：对 `existsIndex` 结果取反。 | 平台复用表已列 `existsIndex`；设计 03 §7.2。被拒：保留 `DatabaseMetaData`（门禁禁止）；空表名静默返回 NOT_EXISTS（语义错误）。 |
| D4 | **双门禁都在 JUnit 中执行**：(a) `TestCheckstyleIllegalImport` 用 checkstyle **库**（test 作用域依赖，模块内 **nop-persistence/nop-db-migration/config/checkstyle/checkstyle.xml**（待建） 只启用 `IllegalImport`）对 `src/main/java` 跑 `Checker`；(b) `TestZeroBareJdbcSourceScan` 用文本扫描拒绝禁止导入与 `runWithConnection`/`jdbcGet*`/`jdbcSet*`。两者在 `ib test` 中执行。**不加**绑定 `verify` 的 Maven 插件作为唯一门禁。 | `ib check` 不跑 Maven 生命周期，`verify` 绑定的插件是纸面门禁（第一轮审查 Blocker 3）。被拒：(a) 只加插件（日常不执行）；(b) 只靠人工审查。 |
| D5 | **门禁范围**：`src/main/java` 全部（含 `_gen`），不含测试代码；扫描器参数化根目录，以便对隔离 fixture 做红证。 | 设计 03 §7.1。 |
| D6 | **红证在隔离 fixture 上做**：在 `src/test/resources/zero-jdbc-violation/` 放**按规则分离**的样例：import-only、call-only（`runWithConnection`）、FQN-only（`java.sql.Connection`）、lambda 参数、comment-only（负例）。测试以该目录为根逐文件断言失败规则与行号，而不是笼统“有 violation”；同一逻辑对真实 `src/main/java` 断言通过。不在共享工作区临时改真实源码。 | 第一轮审查 Major 11（恢复不可验证、污染并发构建）。 |
| D7 | 扫描器规则：用小状态机剥离行/块注释（尊重字符串字面量，避免 `"jdbc:h2:...//..."` 误剥）；字符串内部出现 `java.sql` 视为内容而非导入（只在 import/类型上下文判定）；匹配 import 的简单名与全限定名、以及 `runWithConnection`/`jdbcGet*`/`jdbcSet*` 调用名；`_gen` 不豁免。正/负例覆盖注释、字符串、全限定名、lambda。 | 避免“扫描空目录即通过”与注释误报。 |
| D8 | **门禁失败即构建失败**：两个测试类对**真实源码树**都必须做到「扫描/检查的文件数 > 0 且包含 core/ledger/precondition」的覆盖断言，否则失败；隔离 fixture 只断言违规数与具体规则，不做包覆盖断言。 | Anti-Hollow：空目录不得通过。 |

## Execution Plan

### Phase 1 - SDK 门面与 customChange 接线

Status: completed
Targets: **nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/sdk/**（待建）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/CustomChangeExecutor.java`、**nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/sdk/**（待建）

> Deviation: Phase 1 需要两个新 ErrorCode（空 `implementation`、`getOrmTemplate` 不可用）。错误码 SSOT 是 `DbMigrationErrors.java`（Phase 2 的 Target）；经 lead 裁定，Phase 1 只在该文件追加这两个 ErrorCode，不触碰 Phase 2 的其他内容。

- Item Types: `Feature`, `Proof`

- [x] 新增 `IMigrationSdk`（只读门面）与 `MigrationSdk` 实现（按 D1：只由 `MigrationContext` 构造，dialect 从 context 取）
- [x] `CustomChangeExecutor` 注入 `sdk`，保留 `context`/`dialect`/`change`
- [x] 测试：scope 变量集合断言（含 `sdk`，无 `Connection`/`DataSource`）；`sdk` 暴露的接口类型断言；`getOrmTemplate` 不可用时抛类型化异常

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] `IMigrationSdk` 只声明 5 个访问器，返回类型为平台抽象（`TestMigrationSdk.testInterfaceDeclaresOnlyTheFivePlatformAccessors`）
- [x] `customChange` 运行时 scope 无 `Connection`/`DataSource`（测试断言；`TestCustomChangeExecutorSdk.testScopeInjectsSdkWithLegacyVariablesAndNoRawJdbcObject`）
- [x] `sdk` 在 XPL 中可调用（一个最小的 customChange 端到端用例；`TestCustomChangeExecutorSdk.testXplRunsReadOnlyQueryThroughSdk`）
- [x] **端到端验证**：customChange 经 sdk 执行一条只读查询成功（XPL `select 1` 经 `sdk.getJdbcTemplate()` 返回 1；`TestCustomChangeExecutorSdk.testXplRunsReadOnlyQueryThroughSdk`）
- [x] **接线验证**：`CustomChangeExecutor` 实际注入 `sdk`（测试断言 scope；`TestCustomChangeExecutorSdk.testScopeInjectsSdkWithLegacyVariablesAndNoRawJdbcObject`）
- [x] **无静默跳过**：`implementation` 为空时**类型化失败**（不再静默 return），并加负例测试（`TestCustomChangeExecutorSdk.testEmptyImplementationFailsTypedInsteadOfSilentReturn`）
- [x] No owner-doc update required（设计 `03-dialect-and-ddl.md` §7 已定义 SDK 职责；设计 01 对象表不含 `IMigrationSdk`）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写）——executor 不触碰共享面，由 coordinator 验收后串行写入

### Phase 2 - 时间戳与索引元数据清理

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml`、`entity/`（重生成）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerUpgradeMarkerStore.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerUpgrade.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationRecord.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/IndexExistsChecker.java`、`DbMigrationErrors.java`

- Item Types: `Fix`

- [x] 按 D2 调整时间域与时间列的 `stdDataType`（live 模型为 6 个显式 `timestamp` 列：history.installedOn/createTime/updateTime、change.installedOn、marker.startedOn/updatedOn，计划原文写 5 个为旧计数），经官方生成器重生成实体，确认 `_gen` 零 `java.sql`。实际重生成入口：`CodeGenTask . precompile`（`precompile/gen-orm-entity.xgen`，同一官方生成器）；可执行命令（nop-ib 不可用时）：
  `JAVA_HOME=.../zulu-26.0.1 ./mvnw -o -pl nop-persistence/nop-db-migration exec:java -Dexec.mainClass=io.nop.codegen.task.CodeGenTask -Dexec.args=". precompile" -Dexec.classpathScope=test`
- [x] 5 个手写文件的 `Timestamp` 改 `LocalDateTime`（绑定、读取、比较同改）：`MigrationLedgerStore`、`LedgerUpgradeMarkerStore`、`MigrationLedgerUpgrade`、`MigrationHistoryManager`、`MigrationEngine`
- [x] 按 D3 改 `IndexExistsChecker`，新增 `ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED`
- [x] `MigrationRecord` 的 `installedOn` 边界（`Date` ↔ `LocalDateTime`）显式转换并测试（`TestMigrationHistoryManager.testInstalledOnDateRoundTripsThroughLocalDateTimeBoundary`）
- [x] 检查按 ORM 列 `stdDataType` 分支的 switch（`MigrationLedgerStore`、`LedgerUpgradeMarkerStore`、`MigrationHistoryManager`、`MigrationLedgerUpgrade` 的 raw 元数据路径）：补 `DATETIME` case（或两 case 并存），加读写往返回归（`TestMigrationLedgerStateMachine.testDatetimeColumnsRoundTripThroughLedgerStore`），避免落到 `default:getObject` 后强转 CCE
- [x] 全模块零裸 JDBC：以扫描器输出为准（`grep` 前先剥注释，或直接引用扫描器结果，避免注释误报）——剥注释后 `src/main/java` 零 `java.sql`/`javax.sql` 导入、零 `runWithConnection`/`jdbcGet*`/`jdbcSet*` 调用

Exit Criteria:

- [x] 生成物无手改痕迹（重生成 diff 可由模型解释）：`_gen` diff 只有 `java.sql.Timestamp` → `java.time.LocalDateTime` 及对应 `ConvertHelper.toTimestamp` → `toLocalDateTime`；同一生成器二次运行文件哈希完全一致
- [x] `grep` 零命中（含 `_gen`）：剥注释后零命中（仅两处注释散文提到 `Connection`，非导入/调用）
- [x] 索引检查：存在/不存在/空表名（类型化错误）三个用例（`TestPreconditionCheckers.testIndexExistsChecker` / `testIndexExistsCheckerWithoutTableNameFailsTyped`）；另加 `NOT_EXISTS` 取反与方言不支持两用例
- [x] 时间戳：账本读写往返与既有测试全绿（323 tests / 0 failed）
- [x] **端到端验证**：模块测试全绿（nop-ib 不可用时的等价回退：nop-ib 物化 test classpath + `javac` + JUnit ConsoleLauncher；原因见汇报）
- [x] **接线验证**：`IndexExistsChecker` 的调用点确实走 `existsIndex`（`TestPreconditionCheckers.testIndexExistsCheckerUsesJdbcTemplateExistsIndex` 记录调用序列，断言 `existsIndex` 被调且无 `runWithConnection`）
- [x] **无静默跳过**：空表名不被当作 NOT_EXISTS（抛 `ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED`）
- [x] No owner-doc update required（设计 03 §7 已是 owner）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写）

### Phase 3 - 双门禁与隔离红证

Status: completed
Targets: `nop-persistence/nop-db-migration/pom.xml`、**nop-persistence/nop-db-migration/config/checkstyle/checkstyle.xml**（待建）、**nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestCheckstyleIllegalImport.java**（待建）、**nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestZeroBareJdbcSourceScan.java**（待建）、**nop-persistence/nop-db-migration/src/test/resources/zero-jdbc-violation/**（待建）

- Item Types: `Feature`, `Proof`

- [x] pom 加 test 作用域 `checkstyle` 依赖，**显式 pin `10.21.4`**（本机已存在），并记录 `mvn -o` 解析结果（另加 `commons-logging` test 依赖：checkstyle 10.21.4 的 `Checker` 运行期需要它，但其 pom 排除了该传递依赖）
- [x] 规则文件只启用 `IllegalImport`（`java.sql`、`javax.sql`）
- [x] `TestCheckstyleIllegalImport`：对 `src/main/java` 运行 checkstyle 断言 0 violation；对违规 fixture 断言有 violation
- [x] `TestZeroBareJdbcSourceScan`：按 D7 规则扫描；真实树通过、fixture 失败
- [x] 覆盖断言（D8）：两个测试都断言扫描文件数 > 0 且包含 core/ledger/precondition
- [x] 红证：fixture 违规 → 两测试红；真实树 → 绿（记录命令与输出）

Exit Criteria:

- [x] 两个门禁测试随模块测试执行（`ib test`，或文档化 Maven 回退；Closure 记录实际命令）
- [x] 违规 fixture 使两个门禁都失败（红证记录）
- [x] 真实 `src/main/java` 通过两个门禁
- [x] 空目录/无文件时测试失败（覆盖断言）
- [x] **端到端验证**：一次模块测试运行同时执行门禁与业务测试
- [x] **接线验证**：门禁读取的是模块真实源码根（路径断言）
- [x] **无静默跳过**：注释中的禁用词不误报、真实违规不漏报（正负例）
- [x] No owner-doc update required（设计 03 §7.3 已定义证明方式）
- [x] `ai-dev/logs/` 对应日期条目已更新（由 coordinator 验收后串行写入；executor 按职责不触碰共享面）

Phase 3 验证证据（本次执行记录）:

- 离线解析：`./mvnw -o -pl nop-persistence/nop-db-migration dependency:tree -Dincludes=com.puppycrawl.tools:checkstyle,commons-logging:commons-logging` → `com.puppycrawl.tools:checkstyle:jar:10.21.4:test`、`commons-logging:commons-logging:jar:1.3.5:test`，`BUILD SUCCESS`。
- 红证：`java -Dnop.db.migration.gate.root=src/test/resources/zero-jdbc-violation ... --select-class io.nop.db.migration.core.TestZeroBareJdbcSourceScan --select-class io.nop.db.migration.core.TestCheckstyleIllegalImport` → 7 passed / 2 failed（两门禁各红 1 个）。扫描器：`CallOnly.java:3 FORBIDDEN_CALL`、`FqnOnly.java:3/4 FORBIDDEN_FQN`、`ImportOnly.java:1 FORBIDDEN_IMPORT`、`LambdaParameter.java:3 FORBIDDEN_TYPE_NAME`；Checkstyle：`ImportOnly.java:1 IllegalImportCheck`。
- 真实树绿：同两测试类默认 root → 9 tests / 0 failed；全模块回退运行 332 tests / 0 failed（回退命令见本次执行汇报）。

### Phase 4 - 出口证据与收口准备

Status: in progress
Targets: 本计划文件、`ai-dev/logs/`

- Item Types: `Proof`, `Follow-up`

- [x] 汇总 roadmap WI3 出口证据（门禁红/绿、SDK 端到端、无裸 JDBC）
- [x] 运行 `check-plan-checklist --strict`、`scan-hollow-implementations --severity high`、`check-doc-links --strict`
- [x] 更新 daily log
- [x] 请求独立 closure audit（由 lead 发起）

Exit Criteria:

- [x] roadmap WI3 两条出口逐条有测试名/命令证据
- [x] 三脚本退出码记录（收口时须为 0；全局既有例外显式登记）
- [x] 无未分类 in-scope 项
- [x] owner docs 已同步或明确 `No owner-doc update required`
- [x] 独立 closure audit 已请求并登记
- [x] `ai-dev/logs/` 对应日期条目已更新

## Risks And Rollback

- **风险**：ORM 生成器不接受 `stdDataType="datetime"`。缓解：改用 `stdSqlType="DATETIME"`；两者都失败时上报 lead，不得给 `_gen` 开例外。
- **风险**：Checkstyle 库在测试中运行的配置/类路径问题。缓解：先用最小 `Checker` 实测；失败则改为 maven 插件 + 明确的 `./mvnw checkstyle:check` 门禁命令并上报（不静默降级）。
- **风险**：`existsIndex` 在某些方言不支持（default 抛 UOE）。缓解：捕获并转为类型化方言不支持错误，不改为 false。
- **回滚**：ORM 域变更与实体重生成同一提交内回退；门禁测试与扫描器独立可删。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] WI3 出口：门禁在模块构建中失败即红；`customChange` 的 XPL 上下文无 `Connection`/`DataSource`
- [x] 所有 in-scope confirmed live defects 已修复
- [x] 所有 in-scope confirmed contract drifts 已收敛或有明确 successor WI
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响的 owner docs 已同步到 live baseline，或明确 `No owner-doc update required`
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（不同 task_id，非实现者）
- [x] **Anti-Hollow Check**：closure audit 已验证调用链在运行时连通，无空方法体/静默跳过/no-op
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2663-wi3-sdk-and-zero-jdbc-gate.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`：本计划相关文件 0 error。**登记例外**：全局唯一 error 为 `ai-dev/backlog/api-workbench-roadmap.md:65 → core/openapi.js`（api-workbench 工作流的文档，非本计划 Targets；正确目标为 `nop-dev-tools/nop-api-workbench/.../core/openapi.js`），由该文档 owner 修复，不在本计划改动面
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] 模块 `check` / `test` 通过（nop-ib 或文档化 Maven 回退）

## Deferred But Adjudicated

### 真库上的 existsIndex 与时间类型差异

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本 WI 只要求走平台抽象并保持 H2 行为；MySQL/PostgreSQL/Oracle/SQL Server 的元数据差异属 WI17 真库矩阵。
- Successor Required: `yes`
- Successor Path: v2 WI17（尚无 plan，待建）

### `getOrmTemplate` 的 ORM-backed successor

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本 WI 的门面契约是「只暴露平台抽象、不可用时类型化失败」；当前 `MigrationContext` 没有 ORM template 来源，因此访问器恒抛类型化异常，调用方得到响亮失败而不是 null。提供真实 `IOrmTemplate` 属 ORM 执行面（EQL 数据面 / ORM 入口）。
- Successor Required: `yes`
- Successor Path: v2 WI18（EQL 数据面）/ WI9（入口装配）

## Non-Blocking Follow-ups

- `nop-db-migration` 之外的模块裸 JDBC 收紧不在本 WI 范围。
- `docs-for-ai/` 的 db-migration owner doc（含零 JDBC 契约）归 WI21。
- nop-ib 快路径的上游 JDK class 版本不匹配是共享环境问题，由环境 owner 恢复；本计划用文档化 Maven 回退验证。

## Closure

Status Note: WI3 出口达成。四个 Phase 完成：`IMigrationSdk` 门面（5 个只读访问器，`getOrmTemplate` 不可用时类型化失败）注入 `customChange`；`java.sql.Timestamp` 在 ORM 模型根因处消除（时间域 + 全部时间列改 `stdDataType="datetime"`，官方重生成实体，`_gen` 零 `java.sql`）；`IndexExistsChecker` 改 `IJdbcTemplate.existsIndex`；Checkstyle `IllegalImport` 与源码扫描双门禁以 JUnit 执行，隔离 fixture 按规则红证、真实树绿。独立 closure audit 判 APPROVED-with-corrections，六项修正（SDK owner doc、index NOT_EXISTS 测试与注释、doc-links 例外登记、`getOrmTemplate` successor、Phase 4 收口、checkstyle/红证证据）已全部落地。
Completed: 2026-12-22

Closure Audit Evidence:

- Reviewer / Agent: wi3-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi3-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections：Phase 1–4 Exit Criteria 逐条 PASS（除下述修正项）；roadmap WI3 两条出口（门禁红/绿、`customChange` scope 无 `Connection`/`DataSource`）PASS；Anti-Hollow PASS（`customChange → sdk → IJdbcTemplate.findLong` 实查 H2；两门禁都先测真实树再测 fixture）。
  - 审计实跑：全模块 **332 tests / 0 failed / 0 skipped**（`ib-run classpath` + `javac --release 21` + JUnit ConsoleLauncher 的文档化回退；nop-ib 快路径因上游 `nop-ioc` JDK class 版本不匹配不可用）。
  - 生成物：3 个 `_gen` 文件 36/36 变更行均为 `Timestamp→LocalDateTime` / `toTimestamp→toLocalDateTime` 纯替换，无手改。
  - 零裸 JDBC：剥注释扫描 156 个 main 文件（含 `_gen`）0 违规；两门禁真实树 0 violation，fixture 红证（扫描器 5 处、Checkstyle `ImportOnly.java:1`）。
  - 修正：① 设计 `02-migration-model.md` SDK 面改为 5 访问器；② `TestPreconditionCheckers#testIndexExistsCheckerExpectNotExists` + 注释改正；③ doc-links 例外登记（唯一 error 在并发工作的 `api-workbench-roadmap.md`，非本计划）；④ `getOrmTemplate` successor 登记 WI18/WI9；⑤ 本段；⑥ checkstyle pin 解析与红证摘要写入计划。
  - 三脚本：`check-plan-checklist --strict` = 0；`scan-hollow-implementations --severity high` = 0（0 findings）；`check-doc-links --strict` = 1（上述非本计划例外已登记）。

Follow-up:

- 真库上的 `existsIndex` 与时间类型差异归 WI17。
- `nop-db-migration` 之外的模块裸 JDBC 收紧不在本计划范围。
