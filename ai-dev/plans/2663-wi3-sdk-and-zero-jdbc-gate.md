# 2663 WI3 迁移 SDK 门面与零裸 JDBC 强制

> Plan Status: draft
> Last Reviewed: 2026-12-22
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI3；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §7
> Related: `2662-wi2-ledger-bootstrap-checksum-state-machine.md`（WI2 账本）、`2664-wi4-migration-lock.md`（WI4 锁载体，已完成）
> Revision Note: 第一版计划在 WI4 之前起草并被独立审查判 FAIL（7 Blocker）。WI4 已先执行并收口，本版按「WI4 之后」的 live 基线重写：锁族裸 JDBC 已由 WI4 清除，本计划只剩 SDK 门面、时间戳/元数据清理与双门禁。

## Purpose

给 `customChange` 等扩展点一个**只含平台抽象**的迁移 SDK 门面，并把「零裸 JDBC」从愿景变成模块构建的硬门禁：Checkstyle `IllegalImport` 与源码扫描测试同时禁止 `java.sql`/`javax.sql` 导入、`runWithConnection` 与 `jdbcGet`/`jdbcSet` 调用。为通过门禁，清理模块内剩余的裸 JDBC 面（`java.sql.Timestamp`、索引元数据探测）。

## Current Baseline

> 口径：WI4 收口后的工作区（HEAD 随并发会话移动，执行前复验）。模块测试基线：WI4 收口时 312 tests / 0 failed（直接 Maven 回退；nop-ib 快路径因上游 `nop-ioc` JDK class 版本不匹配暂不可用）。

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
| D1 | **SDK 形态**：`IMigrationSdk` 是只读门面接口（`getJdbcTemplate` / `getOrmTemplate`（可空）/ `getTransactionTemplate` / `getDialect` / `getMigrationContext`），实现 `MigrationSdk` 由 `MigrationContext` + `IDialect` 构造。`customChange` scope 注入 `sdk`，保留既有 `context`/`dialect`/`change`。`getOrmTemplate` 不可用时返回 null，并在接口文档写明；调用方必须显式判断。 | 设计 01 对象表与 03 §7.2/§7.3。被拒：(a) 只暴露 context；(b) 删除旧变量（破坏既有脚本）。 |
| D2 | **消除 `Timestamp` 的根因在 ORM 模型**：给时间域加 `stdDataType="datetime"`（保留 `stdSqlType="TIMESTAMP"`），使生成实体字段为 `java.time.LocalDateTime`，手写代码同步改用 `LocalDateTime`；经官方生成器重生成 `_gen`。若 ORM 生成器仍产出 `Timestamp`，改用 `stdSqlType="DATETIME"`（H2 等价，MySQL 无时区换算）并在计划记录。**不允许**把 `_gen` 手改或永久排除出门禁。 | 生成物不得手改；门禁覆盖 `src/main/java` 就必须让模型产出干净代码。被拒：(a) 给 `_gen` 开永久例外；(b) 保留 `Timestamp` 并降级门禁。 |
| D3 | **`IndexExistsChecker` 改 `jdbcTemplate.existsIndex(querySpace, schemaName, tableName, indexName)`**；`tableName` 为空时抛新增类型化错误 `ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED`（xdef 说 tableName 可选，但平台实现空表名返回 false，不能把“未知”当“不存在”）。`expect=NOT_EXISTS` 的语义保持：对 `existsIndex` 结果取反。 | 平台复用表已列 `existsIndex`；设计 03 §7.2。被拒：保留 `DatabaseMetaData`（门禁禁止）；空表名静默返回 NOT_EXISTS（语义错误）。 |
| D4 | **双门禁都在 JUnit 中执行**：(a) `TestCheckstyleIllegalImport` 用 checkstyle **库**（test 作用域依赖，模块内 **nop-persistence/nop-db-migration/config/checkstyle/checkstyle.xml**（待建） 只启用 `IllegalImport`）对 `src/main/java` 跑 `Checker`；(b) `TestZeroBareJdbcSourceScan` 用文本扫描拒绝禁止导入与 `runWithConnection`/`jdbcGet*`/`jdbcSet*`。两者在 `ib test` 中执行。**不加**绑定 `verify` 的 Maven 插件作为唯一门禁。 | `ib check` 不跑 Maven 生命周期，`verify` 绑定的插件是纸面门禁（第一轮审查 Blocker 3）。被拒：(a) 只加插件（日常不执行）；(b) 只靠人工审查。 |
| D5 | **门禁范围**：`src/main/java` 全部（含 `_gen`），不含测试代码；扫描器参数化根目录，以便对隔离 fixture 做红证。 | 设计 03 §7.1。 |
| D6 | **红证在隔离 fixture 上做**：在 `src/test/resources/zero-jdbc-violation/` 放一个含 `import java.sql.Connection;` 与 `runWithConnection` 调用的样例文件，测试以该目录为根断言 Checkstyle 与扫描器都失败；同一逻辑对真实 `src/main/java` 断言通过。不在共享工作区临时改真实源码。 | 第一轮审查 Major 11（恢复不可验证、污染并发构建）。 |
| D7 | 扫描器规则：剥离行/块注释后再匹配（避免注释误报）；匹配 import 的简单名与全限定名、以及方法调用名；`_gen` 不豁免。正/负例各含注释、字符串、全限定名、lambda。 | 避免“扫描空目录即通过”与注释误报。 |
| D8 | **门禁失败即构建失败**：两个测试类都必须做到「扫描/检查的文件数 > 0 且包含 core/ledger/precondition」的覆盖断言，否则失败。 | Anti-Hollow：空目录不得通过。 |

## Execution Plan

### Phase 1 - SDK 门面与 customChange 接线

Status: planned
Targets: **nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/sdk/**（待建）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/CustomChangeExecutor.java`、**nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/sdk/**（待建）

- Item Types: `Feature`, `Proof`

- [ ] 新增 `IMigrationSdk`（只读门面）与 `MigrationSdk` 实现（由 `MigrationContext` + `IDialect` 构造）
- [ ] `CustomChangeExecutor` 注入 `sdk`，保留 `context`/`dialect`/`change`
- [ ] 测试：scope 变量集合断言（含 `sdk`，无 `Connection`/`DataSource`）；`sdk` 暴露的接口类型断言；`getOrmTemplate` 不可用时的文档化行为

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [ ] `IMigrationSdk` 只声明 5 个访问器，返回类型为平台抽象
- [ ] `customChange` 运行时 scope 无 `Connection`/`DataSource`（测试断言）
- [ ] `sdk` 在 XPL 中可调用（一个最小的 customChange 端到端用例）
- [ ] **端到端验证**：customChange 经 sdk 执行一条只读查询成功
- [ ] **接线验证**：`CustomChangeExecutor` 实际注入 `sdk`（测试断言 scope）
- [ ] **无静默跳过**：`implementation` 为空时的行为显式（类型化失败或记录在案的兼容语义 + 测试）
- [ ] No owner-doc update required（设计 01/03 已定义 SDK 职责）
- [ ] `ai-dev/logs/` 对应日期条目已更新（coordinator 写）

### Phase 2 - 时间戳与索引元数据清理

Status: planned
Targets: `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml`、`entity/`（重生成）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerUpgradeMarkerStore.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerUpgrade.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/IndexExistsChecker.java`、`DbMigrationErrors.java`

- Item Types: `Fix`

- [ ] 按 D2 调整时间域的 `stdDataType`，经官方生成器重生成实体，确认 `_gen` 零 `java.sql`
- [ ] 5 个手写文件的 `Timestamp` 改 `LocalDateTime`（绑定、读取、比较同改）
- [ ] 按 D3 改 `IndexExistsChecker`，新增 `ERR_DB_MIGRATION_INDEX_TABLE_REQUIRED`
- [ ] 全模块 `grep -rn 'java.sql\|javax.sql\|runWithConnection\|jdbcGet\|jdbcSet' src/main/java` 零命中

Exit Criteria:

- [ ] 生成物无手改痕迹（重生成 diff 可由模型解释）
- [ ] `grep` 零命中（含 `_gen`）
- [ ] 索引检查：存在/不存在/空表名（类型化错误）三个用例
- [ ] 时间戳：账本读写往返与既有测试全绿
- [ ] **端到端验证**：模块测试全绿（nop-ib 或文档化 Maven 回退）
- [ ] **接线验证**：`IndexExistsChecker` 的调用点确实走 `existsIndex`（测试或代码追踪）
- [ ] **无静默跳过**：空表名不被当作 NOT_EXISTS
- [ ] No owner-doc update required（设计 03 §7 已是 owner）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 双门禁与隔离红证

Status: planned
Targets: `nop-persistence/nop-db-migration/pom.xml`、**nop-persistence/nop-db-migration/config/checkstyle/checkstyle.xml**（待建）、**nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestCheckstyleIllegalImport.java**（待建）、**nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestZeroBareJdbcSourceScan.java**（待建）、**nop-persistence/nop-db-migration/src/test/resources/zero-jdbc-violation/**（待建）

- Item Types: `Feature`, `Proof`

- [ ] pom 加 test 作用域 `checkstyle` 依赖
- [ ] 规则文件只启用 `IllegalImport`（`java.sql`、`javax.sql`）
- [ ] `TestCheckstyleIllegalImport`：对 `src/main/java` 运行 checkstyle 断言 0 violation；对违规 fixture 断言有 violation
- [ ] `TestZeroBareJdbcSourceScan`：按 D7 规则扫描；真实树通过、fixture 失败
- [ ] 覆盖断言（D8）：两个测试都断言扫描文件数 > 0 且包含 core/ledger/precondition
- [ ] 红证：fixture 违规 → 两测试红；真实树 → 绿（记录命令与输出）

Exit Criteria:

- [ ] 两个门禁测试在 `ib test` 中随模块测试执行
- [ ] 违规 fixture 使两个门禁都失败（红证记录）
- [ ] 真实 `src/main/java` 通过两个门禁
- [ ] 空目录/无文件时测试失败（覆盖断言）
- [ ] **端到端验证**：一次模块测试运行同时执行门禁与业务测试
- [ ] **接线验证**：门禁读取的是模块真实源码根（路径断言）
- [ ] **无静默跳过**：注释中的禁用词不误报、真实违规不漏报（正负例）
- [ ] No owner-doc update required（设计 03 §7.3 已定义证明方式）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - 出口证据与收口准备

Status: planned
Targets: 本计划文件、`ai-dev/logs/`

- Item Types: `Proof`, `Follow-up`

- [ ] 汇总 roadmap WI3 出口证据（门禁红/绿、SDK 端到端、无裸 JDBC）
- [ ] 运行 `check-plan-checklist --strict`、`scan-hollow-implementations --severity high`、`check-doc-links --strict`
- [ ] 更新 daily log
- [ ] 请求独立 closure audit（由 lead 发起）

Exit Criteria:

- [ ] roadmap WI3 两条出口逐条有测试名/命令证据
- [ ] 三脚本退出码记录（收口时须为 0；全局既有例外显式登记）
- [ ] 无未分类 in-scope 项
- [ ] owner docs 已同步或明确 `No owner-doc update required`
- [ ] 独立 closure audit 已请求并登记
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Risks And Rollback

- **风险**：ORM 生成器不接受 `stdDataType="datetime"`。缓解：改用 `stdSqlType="DATETIME"`；两者都失败时上报 lead，不得给 `_gen` 开例外。
- **风险**：Checkstyle 库在测试中运行的配置/类路径问题。缓解：先用最小 `Checker` 实测；失败则改为 maven 插件 + 明确的 `./mvnw checkstyle:check` 门禁命令并上报（不静默降级）。
- **风险**：`existsIndex` 在某些方言不支持（default 抛 UOE）。缓解：捕获并转为类型化方言不支持错误，不改为 false。
- **回滚**：ORM 域变更与实体重生成同一提交内回退；门禁测试与扫描器独立可删。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [ ] WI3 出口：门禁在模块构建中失败即红；`customChange` 的 XPL 上下文无 `Connection`/`DataSource`
- [ ] 所有 in-scope confirmed live defects 已修复
- [ ] 所有 in-scope confirmed contract drifts 已收敛或有明确 successor WI
- [ ] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [ ] 受影响的 owner docs 已同步到 live baseline，或明确 `No owner-doc update required`
- [ ] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（不同 task_id，非实现者）
- [ ] **Anti-Hollow Check**：closure audit 已验证调用链在运行时连通，无空方法体/静默跳过/no-op
- [ ] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2663-wi3-sdk-and-zero-jdbc-gate.md --strict` 退出码 0
- [ ] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [ ] 模块 `check` / `test` 通过（nop-ib 或文档化 Maven 回退）

## Deferred But Adjudicated

### 真库上的 existsIndex 与时间类型差异

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本 WI 只要求走平台抽象并保持 H2 行为；MySQL/PostgreSQL/Oracle/SQL Server 的元数据差异属 WI17 真库矩阵。
- Successor Required: `yes`
- Successor Path: v2 WI17（尚无 plan，待建）

## Non-Blocking Follow-ups

- `nop-db-migration` 之外的模块裸 JDBC 收紧不在本 WI 范围。
- `docs-for-ai/` 的 db-migration owner doc（含零 JDBC 契约）归 WI21。
- nop-ib 快路径的上游 JDK class 版本不匹配是共享环境问题，由环境 owner 恢复；本计划用文档化 Maven 回退验证。

## Closure

Status Note: 尚未收口；等待独立 closure audit。
Completed:

Closure Audit Evidence:

- Reviewer / Agent: pending
- Audit Session: pending
- Evidence: pending

Follow-up:

- pending
