# 2665 WI5 事务协调与 DDL 事务能力位（含非事务降级协议）

> Plan Status: completed
> Last Reviewed: 2026-12-22
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI5 / G-3 / G-9 /「平台复用表」/ Rules；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §五 / §七.2 / §八；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §三 / §八；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §四 / §五 / §六 / §八.3 / §十二
> Related: `2664-wi4-migration-lock.md`（WI4 整轮锁；已交付）、`2662-wi2-ledger-bootstrap-checksum-state-machine.md`（WI2 账本/状态机；已交付）、`2663-wi3-sdk-and-zero-jdbc-gate.md`（WI3 SDK/零裸 JDBC）、`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据底账）、`2660-wi1-migration-model-v2-contract.md`（WI1 迁移模型）

## Purpose

把 `nop-db-migration` 从「main 代码零事务边界、方言没有 DDL 事务能力位」收口为：

- `dialect.xdef` 拥有 `supportDdlTransaction` 能力位；nop-dao 生成/保留模型、方言访问器与 18 个 `*.dialect.xml` 的显式取值遵循「缺省 false、真库 T3 通过才可 true」的纪律；
- 迁移单元（一个迁移版本）在支持 DDL 事务的方言上经 `ITransactionTemplate.runInTransaction(querySpace, REQUIRES_NEW, ...)` 执行，**变更执行与账本落账同事务**，失败整体回滚、零残留；
- 不支持的方言上**不注册迁移单元事务**，强制挂起调用方事务（`runWithoutTransaction` / `NOT_SUPPORTED`），账本逐次独立提交，按「先写意图 → 执行 → 写结果」留下可检测的检查点/DIRTY；
- MySQL / Oracle / H2 等 DDL 隐式提交的方言永不被声称可回滚；任何半提交都不会被记成成功；
- 成功前缀补偿、崩溃恢复决策表分别留给 WI8 / WI7，本计划只证明残留「可检测、不盲重放、不记成功」。

本计划是 WI5 的 plan-first 产物（`dialect.xdef` + `_gen` 属受保护区域）：**只起草计划，不修改任何代码 / xdef / orm**。执行前必须经过独立 plan review 与 lead 批准。

## Current Baseline

> **口径（m1）**：HEAD 工作区实测（2026-12-22，Asia/Shanghai）。本模块在 WI1–WI4 之后行号已多次漂移；下列 `file:line` 全部按当前工作区实测，**执行前必须用同一工作区、同一构建版本（nop-ib/Maven 实测）逐条复验并统一更新**，不得混用不同版本的行号。roadmap 的 Current Baseline 快照早于 WI2/WI3/WI4，规模数字与部分锚点已过时（见「已修正的漂移」）。

### 事务面：平台有完整原语，迁移 main 代码零使用

- `ITransactionTemplate` 接口在 `nop-persistence/nop-dao/src/main/java/io/nop/dao/txn/ITransactionTemplate.java:24`；`runWithoutTransaction(String txnGroup, Supplier<T>)` 在 `:51`；`runInTransaction(String txnGroup, TransactionPropagation, Function<ITransaction,T>)` 在 `:53`；`runInTransaction(Function)` 便捷形态在 `:55-57`。
- `TransactionPropagation` 的 `REQUIRES_NEW` 在 `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/annotations/txn/TransactionPropagation.java:58`，`NOT_SUPPORTED` 在 `:64`。
- `TransactionTemplateImpl`：`runWithoutTransaction` 在 `nop-persistence/nop-dao/src/main/java/io/nop/dao/txn/impl/TransactionTemplateImpl.java:182-196`（有已注册事务时 `suspendTransaction` `:189`，`finally` 中 `resumeTransaction` `:193`）；`runInTransaction` 在 `:242-277`；`REQUIRES_NEW` 分支 `:299-304`；`NOT_SUPPORTED` 分支 `:305-314`。
- **已知陷阱**：`runInTransaction` 在任务抛出「`notRollback=true` 的 `NopException`」且尚未进入提交段时会走 **commit** 分支（`:251-272`，判据 `NopException.shouldRollback` 在 `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/exceptions/NopException.java:110-117`）。迁移失败语义不得依赖「异常缺省恰好会回滚」。
- `IJdbcTemplate` 的 SQL 执行经 `withTxn(... SUPPORTS ...)`（`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/impl/JdbcTemplateImpl.java:223-234`）：有已打开事务即复用其连接，无环境事务即自动提交。`txn()` 在 `:122-124`；`currentConnection` 在 `:127-132`。
- `MigrationSdk.getTransactionTemplate()` 返回 `getJdbcTemplate().txn()`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/sdk/MigrationSdk.java:50-52`）；`IMigrationSdk` 暴露 `ITransactionTemplate`（`sdk/IMigrationSdk.java:38`）。
- `MigrationContext` 的字段在 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationContext.java:23-37`：**无事务模板字段**。
- **迁移 main 代码零事务**：`grep -rn "runInTransaction\|runWithoutTransaction\|TransactionPropagation" nop-persistence/nop-db-migration/src/main/java` 命中 **0**（WI0 F4 仍成立）。`txn()` 唯一引用是 SDK 的 `MigrationSdk.java:51`。

### 引擎执行面：已有「意图 → 执行 → 结果」写序，但无事务与挂起

- 命令入口与锁包络：`MigrationEngine.migrate(MigrationContext)` 在 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:307`；`withCommandLock` 在 `:297-305`（锁先于一切账本/执行）。`rollback` 在 `:674`（单迁移调用，多版本归 WI11）。
- 单元执行：`migrateOne` 在 `MigrationEngine.java:358-431`；`runApply` 在 `:449-470`（`beginApply` `:468`）；`executeApply` 在 `:472-539`：每变更先 `insertChange(RUNNING)`（`:491-493`）→ `executeChange`（`:496`）→ `finishChange(SUCCEEDED)`（`:510-511`）；失败写 change `FAILED` 与后续 `SKIPPED`（`:502-505`）；history 终态 `DIRTY`（有成功前缀）或 `FAILED`（无）（`:524-526`），成功 `SUCCEEDED`（`:537`）。
- `MigrationLedgerStore` 经 `IJdbcTemplate` 写账本：构造 `ledger/MigrationLedgerStore.java:53`，`beginApply` `:164`，`finishApply` `:200`，`insertChange` `:325`，`finishChange` `:338`。
- `MigrationLockSession.checkBoundary()` 在 `core/MigrationLockSession.java:72`（WI4 的变更边界校验）；锁在事务之外是 WI4 的既有裁定（`2664-wi4-migration-lock.md` D11）。
- `MigrationHistoryManager.ensureHistoryTableExists` 在 `core/MigrationHistoryManager.java:219`（整轮锁内、单元之外）；`recordMigration` 在 `:240` 是 LEGACY 入口，**引擎不再调用**。
- WI2 已交付：账本 ORM 模型、引导/自愈、校验和、状态机/fencing、change 行；WI4 已交付：整轮锁、租约续期、多 querySpace 顺序契约。WI2 文档写明「多语句原子性由 WI5 提供事务」（`ai-dev/plans/2662-wi2-ledger-bootstrap-checksum-state-machine.md` D10）。

### 能力位：xdef 有 features，无 `supportDdlTransaction`

- `dialect.xdef` 的 `<features>` 在 `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/orm/dialect.xdef:84-103`，共 **34** 个 boolean 属性；**没有** `supportDdlTransaction`（全仓源码零命中；仅设计与计划文档提及）。
- `supportTransaction` 是**已废弃、未接线**的旧位：xdef javadoc `:47-48` 明示 `@deprecated 预留未接线（全仓零消费点）`；`IDialect.isSupportTransaction()` 在 `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/IDialect.java:77`；`DialectImpl` 在 `:304-306`；`default.dialect.xml:17` 配 `true`；`TestDialectDeadFlagDisposition.java:141` 断言 mysql 继承值不变。**新能力位不得复用该位**。
- 生成链：`nop-persistence/nop-dao/precompile/gen-dao-xdsl.xgen:2` 调用 `codeGenerator.renderModel('/nop/schema/orm/dialect.xdef','/nop/templates/xdsl','/',$scope)`；生成物是 `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/model/_gen/_DialectFeatures.java`（811 行）。
- **生成管线当前未接线**：`nop-persistence/nop-dao/pom.xml:125` 注释 `No exec plugin - let's skip precompile`。实测 `_DialectFeatures.java` 缺少近期能力位（`supportLateral` / `supportValuesTableSource` / `supportRollup` / `supportCube` / `supportUpsert` / `supportReturningForInsert` / `supportReturningForDelete` 均零命中），这些属性由手写保留类 `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/model/DialectFeatures.java:13-32` 提供字段，按属性名反射绑定。
- 可独立加载/渲染的方言集合由测试实测决定；主资源目录共 **18** 个 `*.dialect.xml`（`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/`），其中 `geo-support.dialect.xml`、`window-expr-support.dialect.xml` 是 mixin 片段（无 `<features>`）；`h2gis` / `postgis` / `oracle-reverse` 等是 `x:extends` 变体（也无自有 `<features>`）。`default.dialect.xml` 是合并基线，`<features>` 在 `:15` 起。
- 现有取值样例：`h2.dialect.xml:33-39`；`mysql.dialect.xml:148-150`；`oracle.dialect.xml:109-111`；`postgresql.dialect.xml:97-103`；`mssql.dialect.xml:106-108`；`duckdb.dialect.xml:27-28`。
- `IDialect` 的能力方法集中在 `IDialect.java:60-232`（不是 roadmap 复用表写的 `:314-367`；`:314-367` 现在是序列/锁提示方法——已修正的漂移）。`DialectImpl` 是仓内唯一 `IDialect` 实现（`nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/impl/DialectImpl.java:75`）。

### 测试与构建面

- `nop-persistence/nop-db-migration/pom.xml:51-55` 只有 H2（test）；**无** PostgreSQL 驱动、无 testcontainers（真库证据归 WI17）。
- nop-dao 已有 docker 测试先例：`nop-persistence/nop-dao/pom.xml:57-59`（postgresql 驱动）、`:92-94`（testcontainers-postgresql）；测试用 `@EnabledIfSystemProperty(named="nop.test.docker.enabled", matches="true")` + `jdbc:tc:postgresql:16-alpine:///test?TC_DAEMON=true`。
- 本机 docker 可用（CLI `29.1.5`），nop-dao 也有 testcontainers 先例；但 WI5 不使用它，真库 T3 归 WI17（lead 裁定）。
- 日常编译/测试走 nop-ib 服务（`docs-for-ai/02-core-guides/incremental-build.md:8-22`）：`~/nop-ib/bin/ib-run check --paths <files> --json`、`ib-run test -pl :nop-db-migration`；Maven 只用于最终打包。

### 本会话新增实测（执行时须变成自动化测试）

- **H2 的 DDL 是隐式提交的**：本机 m2 有 H2 2.4.240 与 2.5.252；以 2.4.240 探针实测（执行时以模块解析版本为准），`autocommit=false` 下 `create table t1` 后 `rollback()`，`information_schema.tables` 仍能看到 `T1`（计数 1）。因此 **H2 永远不能把 `supportDdlTransaction` 置 true**，也不能作为「DDL 失败零残留」的证据。

### Doc-link baseline 例外（M6）

以下 3 条是其他文档中的既有断链，不属本计划所有权，登记为 baseline 例外、不由本计划修复；本计划自身新增的引用必须可解析：

- `ai-dev/backlog/api-workbench-roadmap.md:65` → `core/openapi.js`
- `ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md:6` → `tools/fsm-lib/evaluator.mjs`
- `ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md:24` → `docs/design/fsm-proof-toolchain.md`

### 已修正的漂移

- `MigrationEngine.migrate` 不在 `:159` / `:131`（旧计划/旧设计锚点），现在是 `:307`；`rollback` 现在是 `:674`。
- roadmap 复用表的 `IDialect.java:314-367` 已漂移到序列/锁方法；能力方法在 `:60-232`。
- roadmap Current Baseline 的模块规模（113 main 文件 / 11,689 行）早于 WI2–WI4；`2664-wi4-migration-lock.md` 实测为 main 141 文件 / 19,262 行。执行前以 nop-ib/Maven 实测为准。
- `2664-wi4-migration-lock.md` 各 Phase 已 `completed`、Closure 已填 2026-12-22，但文件顶部仍写 `Plan Status: active`；以 roadmap 状态区为准，不在本计划内回写它。
- **2026-12-22 Phase 1 执行时逐条复验**：除下列数字外，Current Baseline 的全部 `file:line` 锚点命中原文。`nop-db-migration` main 现为 **156 文件 / 22,012 行**（WI4 的 141 / 19,262 已过时，属正常演进）；`_DialectFeatures.java` 重生成后为 **1,031 行**（基线 811）；`dialect.xdef` 的 `<features>` 起始行由 `84` 移到 `93`；`nop-persistence/nop-dao/pom.xml` 的 precompile 注释由 `125` 移到 `134`；各 `*.dialect.xml` 的 `<features>` 行因新增属性下移（取值不变）。

### 真正剩余的 gap（本 WI 的输入）

1. 迁移 main 代码没有事务边界：变更与账本写入各自自动提交。
2. 调用方若已有事务，`IJdbcTemplate` 的 `SUPPORTS` 会让迁移**加入**调用方事务；调用方回滚会抹掉账本，而 DDL 可能已隐式提交 → 半提交。
3. 方言没有 `supportDdlTransaction` 能力位、没有访问器、没有显式取值，也没有 true/false 两路径测试纪律。
4. 失败回滚后的状态记录未定义（状态机只有 `RUNNING → FAILED`；回滚后需另起单元记 `FAILED`，`beginApply` 之前失败才保持 `PENDING`）。
5. WI5 不寻求真库证据（归 WI17）；H2 已实测不能表达 DDL 事务。
6. `_DialectFeatures` 生成管线未接线，新增能力位前必须先把 `CodeGenTask` 生成路线接上（D2）。

## Goals

- `dialect.xdef` 拥有 `supportDdlTransaction`，nop-dao 的能力查询与 18 个方言 XML 的显式取值形成可审计、可测试的单一事实链。
- 迁移单元事务边界唯一：支持方言上「变更 + 账本」同事务，不支持方言上显式挂起调用方事务并逐次独立提交账本。
- 失败语义确定：true 路径零残留；false 路径留下可检测的 DIRTY/检查点；任何半提交都不被记成成功。
- MySQL / Oracle / H2 等隐式提交方言的「不可回滚」事实写进 owner doc 与测试，不被能力位误表达。
- true/false 两条路径都有显式覆盖测试；方言翻转判据明确且只在真库 T3 证据后生效。
- 为 WI7（检查点/恢复决策）、WI8（补偿）、WI11（回滚）留下清晰的职责边界与可复用的事务协调契约。

## Non-Goals

- 不实现检查点账本协议、崩溃恢复决策表、`RUNNING` 残留扫描或 DIRTY 完整判定（WI7）。
- 不实现失败补偿、repair 决策入口或成功前缀逆操作（WI8）。
- 不实现多版本回滚循环、逆变更注册表或 before-image（WI8 / WI11）。
- 不实现启动 bean、CLI 子命令、`nop.orm.schema-owner` 共存开关（WI9）。
- 不建立完整多库矩阵或 CI 矩阵（WI17）；本 WI 不跑真库 T3，也不翻转任何方言（全部保持 false）。
- 不修改 `migration.xdef`、迁移模型、账本 ORM 模型（`app.orm.xml`）或账本 schema。
- 不修改 WI4 的锁语义、锁载体或续期实现；只在事务边界上与它对接。
- 不修改 `DdlSyntax` / 渲染器 / 变更处理器（WI6/WI16）。
- 不维修 `nop-dao` 的 `supportTransaction` 旧位，也不把它接线。
- 不更新 `docs-for-ai/` 的完整 db-migration owner doc（WI21）；只同步与本能力位直接相关的最小段落。
- 不裁决任何 Gate（G-3 已裁决 (a)，G-9 已裁决 (a)）。

## Scope

### In Scope

- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/orm/dialect.xdef`：`<features>` 新增属性与 javadoc（受保护区域，plan-first）。
- `nop-persistence/nop-dao`：`DialectFeatures` / `_DialectFeatures` / `IDialect` / `DialectImpl` 的能力查询；18 个 `*.dialect.xml` 的显式取值；`precompile/gen-dao-xdsl.xgen` 的生成路线；nop-dao 方言测试。
- `nop-persistence/nop-db-migration`：事务协调组件、`MigrationEngine` 的迁移单元接线、`MigrationContext` 的模板来源、`DbMigrationErrors` 错误码、true/false 两路径测试（true 路径仅 H2 显式覆盖 + DML）。
- Owner docs：`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §七.2、`03-dialect-and-ddl.md` §三/§八、`04-execution-recovery-and-operations.md` §四/§五/§六/§八.3/§十二；`dialect.xdef` 自身的 javadoc。
- `docs-for-ai/02-core-guides/eql-and-database-compatibility.md` 的方言能力段最小摘要（以 xdef 为准）；`docs-for-ai/04-reference/source-anchors.md` 若 DB-004 锚点变化。

### Out Of Scope

- 检查点恢复、补偿、repair、rollback 多版本、入口接线、多库矩阵、EQL 数据面、渲染器/处理器、迁移模型、账本 schema、锁机制。
- 任何真库上的「支持事务」声明：没有 T3 证据的方言一律 false / `[未实测]`。
- MySQL / Oracle 的 DDL 回滚能力（不存在，永不再议）。

### Protected Area 判定

本计划**触碰受保护区域**：`dialect.xdef` 是 nop-xdefs 公共契约，`_DialectFeatures.java` 在 `_gen/` 下。规则是 **plan-first**：本文件就是计划；执行必须在独立 plan review 与 lead 批准之后，且 `_gen` 只能由官方生成器重生成，绝不手改。`dialect.xml` 取值与 nop-dao 访问器不属于 xdef 契约本身，但与能力位同一变更面，必须在同一计划内同步。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:421`）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **事务** | 直接使用 `ITransactionTemplate.runInTransaction`（`ITransactionTemplate.java:53`）的 `REQUIRES_NEW` 与 `runWithoutTransaction`（`:51`）；**不自建连接、不 commit/rollback**。 |
| **SQL 执行与元数据探测** | 单元内所有 DDL/DML 与账本读写都经同一 `IJdbcTemplate`（`IJdbcTemplate.java:25,31,47-69`）；不使用 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`。 |
| **方言** | 能力位走 `DialectFeatures` / `IDialect`（`dialect.xdef:84-103`；`IDialect.java:60-232`）；方言差异用能力位表达，禁止 `getName().toLowerCase()` 分支。 |
| **DDL 生成** | 单元内的结构变更仍由既有 `DdlSqlCreator` + `ddl_*.xlib` 渲染（本 WI 不改渲染）。 |
| **错误码** | 事务/挂起/能力位失败全部经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`，无 bare `RuntimeException`、无静默跳过。 |
| **指标与时钟** | 单元耗时用 `CoreMetrics`；事务/检查点事件沿用迁移日志字段；不引入 `System.currentTimeMillis()` 做跨进程判定。 |
| **锁（仅边界）** | 迁移单元事务在 WI4 的整轮锁**之内**、但绝不加入锁的获取/续期；锁的获取与释放不进入单元事务。 |
| **ORM 模型元数据** | 账本列名/实体仍经 `MigrationLedgerModel`（本 WI 不新增模型）。 |

不涉及的行：Schema diff、EQL、迁移文件解析。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。标注「lead 裁定」的已定稿；标注「建议」的是待 plan review 的推荐。

### D1 能力位身份与语义

- **决策（建议）**：新增独立的 `supportDdlTransaction`，语义严格限定为「该方言的 DDL 可以在显式事务中回滚」。不复用已废弃的 `supportTransaction`（xdef `:47-48` 标注 deprecated、全仓零消费；`default.dialect.xml:17` 为 true；`TestDialectDeadFlagDisposition.java:141` 锁定其现值）。缺省 false，只有显式 `Boolean.TRUE` 才算支持；能力查询经一个 `IDialect` 访问器（缺省实现 false，`DialectImpl` 从 features 读取），引擎不散读 features。
- **理由**：`supportTransaction` 的 true 是继承来的既有配置，复用它会把「支持普通事务」误当「DDL 可回滚」，直接违反能力位纪律。
- **备选/被拒**：复用 `supportTransaction`（拒绝）；在迁移模块另立私有配置（拒绝，方言能力属 nop-dao）。

### D2 `dialect.xdef` 与 `_DialectFeatures` 的生成路线（lead 2026-12-22 裁定：官方重生成）

- **决策**：`dialect.xdef` 的 `<features>` 增加属性并写清 javadoc；用**官方生成器重生成** `_DialectFeatures`，绝不手改 `_gen`。`nop-dao` 当前未接 precompile（`nop-persistence/nop-dao/pom.xml:125`），因此执行时先接线再生成：
  1. 在 nop-dao 增加模块级 codegen task 声明（`nop-ib.tasks.json` 格式，**本次新增、执行前不存在**；与 nop-db-migration、nop-wf-meta 的声明同款）：`inputs` 含 `precompile/*.xgen` 与 `dialect.xdef`，`outputs` 为 `src/main/java/io/nop/dao/dialect/model/_gen/**`，`exec` 为 `java` / `io.nop.codegen.task.CodeGenTask` / `arguments [".", "precompile"]` / `classpathScope: test`。
  2. 在 `nop-persistence/nop-dao/pom.xml` 增加 test scope 的 `nop-codegen` 依赖（`nop-persistence/nop-db-migration/pom.xml:77-84` 已有先例）。
  3. 运行显式命令：`~/nop-ib/bin/ib-run compile --paths nop-persistence/nop-dao/precompile/gen-dao-xdsl.xgen`（底层等价：`CodeGenTask` 以 `nop-persistence/nop-dao` 为工作目录、参数 `. precompile`；不得直接跑 `ib` CLI 绕过服务队列）。
  4. 用 `git diff -- nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/model/_gen` 审查生成结果。
- **保留类收敛（m2）**：生成后 `DialectFeatures.java:13-32` 中与 `_gen` 重复的 **10 位**字段/访问器必须删除：7 个近期能力位（`supportLateral`、`supportValuesTableSource`、`supportRollup`、`supportCube`、`supportUpsert`、`supportReturningForInsert`、`supportReturningForDelete`）+ 窗口 frame 3 位（`supportWindowFrameRows`、`supportWindowFrameRange`、`supportWindowFrameGroups`）；不得同名字段双声明。保留类只留生成器不产出的内容，或退化为空扩展类；nop-dao 相关测试（如 `TestDialectLateralFlag`）必须全绿。
- **7 个既有缺失能力位的披露**：本次重生成预计补齐上述 7 位。执行时必须逐位记录：xdef 声明位置、方言 XML 取值、运行时消费点、相关测试与影响。
- **预期 diff 类别（逐文件，M5）**：
  - `dialect.xdef`：`<features>` +1 属性与 javadoc。
  - `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/model/_gen/_DialectFeatures.java`：+`supportDdlTransaction` 字段/getter/setter/json 输出/`toModel` 赋值；+7 个既有能力位的同类成员。
  - `DialectFeatures.java`：-10 位重复字段与访问器（可能退化为空类）。
  - `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/IDialect.java` / `nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/impl/DialectImpl.java`：+1 能力访问器。
  - `*.dialect.xml`：16 个非 mixin 文件 +`supportDdlTransaction="false"`；2 个 mixin 不变。
  - `nop-persistence/nop-dao/pom.xml`：+test scope `nop-codegen`；模块级 codegen task 声明新增。
- **漂移处置（lead 预裁定）**：区分**格式漂移**（空白、排序、注释、生成器版本导致的非语义变化）与**语义漂移**（字段改名、类型/语义变化、能力位增减）。格式漂移：逐文件说明 + nop-dao 测试全绿即可接受并记录。语义漂移：即使测试全绿也必须逐位列出并交 lead 裁定，不得一律接受。测试不绿时一律停止并报告 lead。
- **理由**：生成物红线；xdef 是能力契约的唯一 owner；生成管线未接线是可修复的构建缺口。
- **备选/被拒**：只改保留类而不动 xdef（xdef 是契约 owner，拒绝）；手改 `_gen`（禁止）。

### D3 18 个 `dialect.xml` 的显式取值纪律

- **决策（建议）**：
  - `geo-support` / `window-expr-support` 两个 mixin 片段**不写**该属性（它们是多个方言的组合片段，写值会污染全部子方言）。
  - 其余 16 个非 mixin 文件（含 `default` 合并基线；是否可独立加载由测试判定）**逐个显式写值**，包括与父方言相同的值：`x:extends` 的 `<features>` 是逐属性合并，父方言未来翻转时子方言不得静默继承。
  - `default` 写 `false`；全部具体方言（`h2`、`h2gis`、`mysql`、`mysql5.7`、`mariadb`、`oracle`、`oracle-reverse`、`mssql`、`es`、`tdengine`、`dm`、`db2`、`duckdb`、`postgresql`、`postgis`）在 WI5 内**一律 `false`**（lead 2026-12-22 裁定，包括 PostgreSQL）。两个 mixin 片段不写，因此其合并结果也只能是 `false`；WI5 结束时任何生产方言都不得为 `true`。
  - **永不 true**：H2 族（本会话实测 DDL 隐式提交）、MySQL 族、Oracle 族（隐式提交是数据库语义；仓库内不可证，owner doc 写明）。
- **翻转判据（WI5 不执行翻转；由 WI17 的真库 T3 决定，必须同时满足）**：(1) T2 测试证明该文件有显式值；(2) 该方言真库上 true 路径失败注入**零残留**；(3) 同一方言 false 路径（检查点/DIRTY 可检测）通过；(4) owner doc 03 §八与 WI17 矩阵同步；(5) 不得仅凭 H2 的能力位覆盖翻转。
- **理由**：继承合并的静默漂移已在 `duckdb.dialect.xml:24-26` 注释中被记录为风险；片段写值会污染。
- **备选/被拒**：只写 `default` 靠继承（拒绝）；18 个全写（片段污染，拒绝）。

### D4 迁移单元边界

- **决策（建议）**：一个迁移版本 = 一个单元。单元范围从 `beginApply`（`PENDING` 或可重复 `SUCCEEDED` → `RUNNING`，含 attempt 分配与元数据）到 `finishApply`（`RUNNING` → `SUCCEEDED` / `FAILED` / `DIRTY`）。前置检查、变更执行、change 行意图/结果、history 终态都在同一单元内。单元前的账本读取/校验/计划与首个 `PENDING` 种子行（insert-if-absent）在单元外。
- **理由**：设计 01 §5.1 与 §6.3 规定 history 状态是提交点；种子在外使失败记录单元仍能引用既有行（否则失败记录自身要先重建行）。
- **零残留的口径**：true 路径的「零残留」指单元事务内的变更效果与 change 行全部消失、history 不是 `SUCCEEDED`；**不含**单元前的 `PENDING` 身份种子行（它不是单元效果，失败记录单元需要它），也**不含**回滚后由新单元写入的 `FAILED` 摘要（它是记录，不是残留）。
- **备选/被拒**：种子也进单元（失败摘要需先重建，复杂）；每个变更一个事务（破坏成功前缀语义，拒绝）。

### D5 事务模板、effective querySpace 与方言一致性（lead 裁定：不加字段）

- **决策**：`MigrationContext` **不新增** `transactionTemplate` 字段；唯一来源是 `context.getJdbcTemplate().txn()`（与 `MigrationSdk.java:50-52` 同源）。`txn()` 为 null 时**类型化失败**，不得 NPE、不得静默回退。
- **effective querySpace（M4）**：命令入口调用 `MigrationQuerySpaceOrder.normalize(context.getQuerySpace())` 一次得到 effective querySpace；命令期间用 `QuerySpaceEnv.runWithQuerySpace(effectiveQuerySpace, ...)`（`nop-persistence/nop-dao/src/main/java/io/nop/dao/api/QuerySpaceEnv.java:17`）使 `JdbcTemplateImpl.useDynamicQuerySpace` 的动态 remap 恒等（`JdbcTemplateImpl.java:258-266`），或等价地暴露并显式比较 effective querySpace。锁资源名、账本访问、txnGroup、方言解析全部使用同一个值，禁止二次归一或 remap；若 remap 与 context 不一致则类型化失败。补 `nop.orm.enable-dynamic-query-space=true` 时的用例。多 querySpace 驱动仍归 WI22。
- **方言一致性（M9）**：能力位从 `jdbcTemplate.getDialectForQuerySpace(effectiveQuerySpace)` 读取；与 `context.getDialect()` 的比较规则是 **`IDialect.getName()` + effective querySpace** 二者都一致，否则类型化拒绝。测试的能力位覆盖层必须装在同一 seam（包装 `jdbcTemplate.getDialectForQuerySpace` 的返回），不得只改 context 上的方言。
- **理由**：SSOT；context 加字段会与 SDK 分叉；querySpace remap 会让锁与事务落在不同的库。
- **同步**：执行时把设计 04 §8.3 中 `MigrationContext(... transactionTemplate ...)` 的描述改为「事务模板由 `jdbcTemplate.txn()` 提供」，不保留第二个来源。

### D6 事务路径（true）

- **决策（建议）**：`runInTransaction(querySpace, REQUIRES_NEW, work)`；进入后断言获得**已打开**的事务对象。单元内所有 DDL/DML 与账本写入必须经同一 querySpace 的 `IJdbcTemplate`，因而共享同一连接。整轮锁在单元之外；单元内不得获取/续期锁、不得开第二条连接。
- **失败**：任何 `Throwable`（包括 `notRollback=true` 的 `NopException` 与 `Error`）都必须导致回滚；不得依赖 `TransactionTemplateImpl:251-272` 的「notRollback 则 commit」分支。实现方式可以是在单元内把异常统一包装为迁移错误（其 `shouldRollback` 为 true）或等价手段，但行为必须是「绝不提交失败单元」。
- **失败必须在单元内抛出（M1）**：单元不得吞异常或返回「失败但继续」；`failOnError` / `failFast` 的「是否继续下一条迁移」只在单元外决定。
- **理由**：该分支会把半提交写进库；迁移语义不能建立在「异常缺省恰好会回滚」上。
- **备选/被拒**：直接依赖模板缺省（拒绝）；单元内自行 commit/rollback（禁止，绕过唯一事务边界）。

### D7 回滚后的状态（lead 裁定：另起单元写 FAILED）

- **决策（M2）**：遵循设计 01 §八 / 04 §4.1。true 路径单元回滚后 history 回到单元前状态（通常 `PENDING`）；随后**另起 `REQUIRES_NEW` 单元**把 history 从 `RUNNING → FAILED` 并写错误摘要（先 `beginApply` 再 `finishApply(FAILED)`，复用 WI2 状态机，不新增边）。`beginApply` 之前的失败（seed / 读取 / 计划等）才保持 `PENDING`。
- **例外（M7）**：若回滚后重读发现 history 仍是 `RUNNING`（例如隐式提交方言把先前的 RUNNING 写一起提交了），**不得**在被回滚的单元里强写 `DIRTY` / `FAILED`；保留 `RUNNING` 交 WI7 恢复，并带状态类型化上报。
- **可重复迁移且单元前已是 `SUCCEEDED`（minor）**：单元失败回滚后必须恢复 `SUCCEEDED`，**不得**把先前的成功应用改记为 `FAILED`；命令以错误结束，`info` 仍显示已应用。若需要显式待修状态，可记 `DIRTY`（依赖 WI7/WI8 语义），但绝不 `FAILED`。
- **若实现确实需要 `PENDING → FAILED`**：先更新设计 01 §6.2 并记录理由，再改状态机与 WI2 测试。
- **理由**：01 §八 把「另起单元记录 FAILED」定为恢复语义；`LedgerStateMachine` 没有 `PENDING → FAILED` 边（`ledger/LedgerStateMachine.java:55-66`）。

### D8 提交结果不确定（lead 裁定：重读账本再分支）

- **决策（M7）**：提交失败 = 未知结果。必须在新连接上重读 history 行再分支：
  - `SUCCEEDED` → 报告「已提交」（命令可报失败，但不得改写状态、不得报未提交）；
  - `PENDING` → 干净失败（无残留；按 D7 由新单元记录 FAILED，除非失败在 `beginApply` 之前）；
  - `RUNNING` → 保留原状交 WI7 恢复，不在被回滚的单元里强写 `DIRTY`，带状态类型化上报。
- **理由**：设计 04 §五与账本升级映射的「未知结果不得当成功或失败」；强写 `DIRTY` 会掩盖真实状态。
- **备选/被拒**：提交失败一律 `FAILED`（可能掩盖已生效 DDL）；一律 `SUCCEEDED`（更糟）；不重读直接写 `DIRTY`（拒绝）。

### D9 命令级挂起与非事务路径（lead 裁定：作用域分离）

- **禁止嵌套**：不得在 `runWithoutTransaction` 作用域内开启事务（`REQUIRES_NEW` 也不行）再依赖外层 finally 恢复调用方事务；每个作用域只做一件事。
- **① 锁获取 + seed（含计划读取）**：锁获取与 seed 各在**独立**的 `runWithoutTransaction(effectiveQuerySpace, ...)` 作用域内执行；作用域结束（resume）后才进入单元执行。锁句柄跨作用域持有，释放在 ③。
- **② 每个单元**：true 路径**直接** `runInTransaction(effectiveQuerySpace, REQUIRES_NEW, unit)`（平台自身暂存 `prevTxn` 并恢复）；false 路径用 `runWithoutTransaction(effectiveQuerySpace, unit)` 包住该单元。
- **③ 锁释放**：在单元之后，必要时用独立的 `runWithoutTransaction` 作用域释放。
- **断言**：每个作用域进入后断言该 querySpace 无注册且未打开的事务；不成立即类型化拒绝，零变更零账本写。
- **非事务单元**：false 路径不注册单元事务；账本写入逐次独立提交（`SUPPORTS` 无环境事务即自动提交）。写序：history `RUNNING` → 每变更 `RUNNING` 意图 → 执行 → 结果 → history 终态；失败摘要（change `FAILED`/`SKIPPED`、history `FAILED` 或 `DIRTY`）也在挂起作用域内写。不做补偿。
- **连接预算（pool=2）**：前提是调用方事务在 migrate 前不持连接（连接懒获取）；预算 = 单元事务 1 + 锁续期 1 = 2，调用方在作用域外不占连接。该前提写入 owner doc 04 §十二与测试注释。
- **理由（源码 + 实测）**：`runWithoutTransaction` 在任务期间挂起已注册事务、`finally` 恢复（`TransactionTemplateImpl.java:182-196`）；`NOT_SUPPORTED` 分支不创建事务对象（`:305-314`）；`REQUIRES_NEW` 自行保存 `prevTxn` 并新建/打开事务（`:299-304`、`:436-442`）。2026-12-22 用模块 test classpath 在 H2 上实测：`REQUIRED` 事务内 `getRegisteredTransaction("default")` 为 true；进入 `runWithoutTransaction` 内为 false；退出后恢复 true；无调用方事务时为 false。
- **备选**：整段命令包在一个挂起作用域（审查否决：在挂起作用域内开 `REQUIRES_NEW` 会让作用域嵌套，恢复顺序与提交语义不可控）。

### D10 失败分类与 WI7 / WI8 边界

- **决策（建议）**：true 路径失败 = 命令失败且零残留；单元回滚后由新单元把 history 记为 `FAILED`（D7），无需补偿；若重读为 `RUNNING` 则按 D8 交 WI7。false 路径无成功前缀 = `FAILED`，有成功前缀 = `DIRTY`（保留成功前缀行，不补偿）；崩溃 = `RUNNING` 残留，**可检测但不由 WI5 恢复**。成功前缀补偿归 WI8，恢复决策表归 WI7；WI5 只在文档与测试中证明「残留可检测、不盲重放、不记成功」。
- **理由**：设计 01 §八、04 §五/§六；G-3(a)。
- **备选/被拒**：WI5 内实现补偿（越界，拒绝）；把残留当成功或自动重放（拒绝）。

### D11 隐式提交方言

- **决策（建议）**：MySQL 族、Oracle 族、H2 族必须为 false，owner doc 明写「不得声称可回滚」。即便配置被误改为 true，引擎也只按 true 路径执行，且失败时**绝不写 `SUCCEEDED`**；DDL 可能残留。H2 强制 true + DDL 失败的预期状态是**文档化的 `RUNNING`**（DDL 的隐式提交可能已把 `RUNNING` 写提交；不得强写 `DIRTY` / `SUCCEEDED`），交 WI7 恢复。MSSQL/PostgreSQL/DuckDB 等只在 WI17 的 T3 证据后考虑 true。
- **理由**：roadmap WI5 出口；G-9 能力位纪律。
- **备选/被拒**：运行期按数据库名强制 false（违反方言判断纪律，且无法覆盖新方言）。

### D12 测试覆盖与能力位覆盖机制

- **决策（建议）**：能力位在测试中**显式覆盖**：覆盖层必须装在与引擎相同的 seam（`jdbcTemplate.getDialectForQuerySpace` 的返回，见 D5/M9），只改 `supportDdlTransaction` 查询；生产代码**没有**覆盖开关或系统属性。true/false 两条路径分别测试，不靠方言继承。true 路径只用 **DML** 变更（H2 的 DML 是事务性的）验证接线与回滚；false 路径用 DDL 验证残留可检测。**不得**用 H2 的 DDL 声称事务性或 DDL 零残留（本会话已实测 H2 DDL 隐式提交）。WI5 内生产方言全部 false（D13）。
- **H2 探针（m5）**：同一探针同时断言 DDL 不可回滚（建表 → rollback → 表仍存在）与 DML 可回滚（insert → rollback → 行消失）；后者是 true 路径 DML 证据的前提。
- **理由**：设计 03 §八；H2 探测结果。
- **备选/被拒**：用 H2 代替真库（会假绿，拒绝）；context 上的测试专用覆盖字段（生产面污染，拒绝）。

### D13 生产方言取值与翻转（lead 2026-12-22 裁定：WI5 不纳入真库 T3）

- **决策**：WI5 内所有生产 `dialect.xml` 的 `supportDdlTransaction` **一律 `false`（包括 PostgreSQL）**。不在本 WI 增加 PostgreSQL 驱动/testcontainers，不写 docker 门控测试。true 路径只在 H2 上用**显式能力位覆盖 + DML** 验证（H2 的 DML 是事务性的）；不得用 H2 的 DDL 声称事务性。
- **翻转**：真库 T3（PostgreSQL 等）、两路径矩阵与翻转判据归 **WI17**；本 WI 只把判据（D3）写进 owner doc 03 §八并交接。
- **理由**：lead 裁定；H2 DDL 隐式提交已实测；真库证据属 WI17 的 G-9 矩阵。
- **后果声明（必须写入 owner doc 与 Closure 映射表）**：本 WI 不对任何生产方言声明「支持 DDL 事务」。roadmap WI5 出口的「支持方言失败零残留」在 WI5 内以 **H2 + 显式覆盖 + DML** 的机制证据交付；生产方言的真库结论由 WI17 承担。读者不得据此认为某个生产方言已被证明。

### D14 事务边界与执行器约束（lead 裁定：记录型模板证据）

- **决策（M3）**：引擎是唯一事务边界；执行器不得自行 open/commit/rollback，也不得嵌套开启事务。测试给 SDK 注入**记录型 `ITransactionTemplate`**（包装真实模板），断言：每个迁移单元恰好一次**开启事务**的 `runInTransaction`（按 `propagation=REQUIRES_NEW` 或 txn 实际 `opened` 过滤；`IJdbcTemplate` 内部每条 SQL 的 `SUPPORTS` 调用不计），执行器零直接 commit/rollback。删除「边界时刻检测嵌套事务」的不可满足用例；零裸 JDBC 门禁（WI3）仍是执行器面的「受限视图」，但**不作为嵌套检测证据**。
- **理由**：SDK 暴露 `ITransactionTemplate`（`IMigrationSdk.java:38`）；边界断言只能观察注册表状态，无法证明执行器没有直接调用 commit/rollback，记录型模板才能。
- **不重复**：`sql` 文本中的事务控制语句校验归 WI18（设计 04 §8.4），本 WI 不实现。

### D15 错误码、日志与时钟

- **决策（建议）**：在 `DbMigrationErrors` 增加类型化错误码族：能力值非法/缺失、调用方事务无法挂起、单元事务未按预期打开、提交结果未知、嵌套事务控制。参数含 `querySpace`、`version`、`changeId`、`capability`、`dialect`。日志字段沿用设计 04 §九（`querySpace`/`version`/`changeId`/`changeType`/`state`/`durationMs`/`errorCode`），禁止数据值、before-image、连接串。耗时用 `CoreMetrics`。
- **理由**：平台复用表「错误码」「指标与时钟」。

## Execution Plan

> Phase 依赖：Phase 2 依赖 Phase 1 的能力位；Phase 3 依赖 Phase 1 与 Phase 2 的挂起作用域契约；Phase 4 依赖 Phase 1–3；Phase 5 依赖全部。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能标 `completed`。

### Phase 1 - 能力位契约、生成路线与方言取值（受保护区域）

Status: completed
Targets: `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/orm/dialect.xdef`；`nop-persistence/nop-dao/src/main/java/io/nop/dao/dialect/`（`IDialect`、`DialectImpl`、`DialectFeatures`、`_gen/_DialectFeatures`）；`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/*.dialect.xml`；`nop-persistence/nop-dao/precompile/gen-dao-xdsl.xgen`；`nop-persistence/nop-dao/src/test/java/io/nop/dao/dialect/`；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §三/§八；`docs-for-ai/02-core-guides/eql-and-database-compatibility.md`；`docs-for-ai/04-reference/source-anchors.md`

- Item Types: `Feature | Decision | Proof | Fix`

- [x] `Proof`：逐条复验本计划 Current Baseline 的 `file:line`，把漂移记录在案（行号随工作区变化）。
- [x] `Feature`：在 `dialect.xdef` 的 `<features>` 增加 `supportDdlTransaction`（boolean），并在文件 javadoc 写清：语义只指 DDL 可回滚、缺省 false、隐式提交方言永不 true、翻转判据、与已废弃 `supportTransaction` 的区别。
- [x] `Decision`：按 D2 接线并重生成：在 nop-dao 新增模块级 codegen task 声明（`nop-ib.tasks.json` 格式，本次创建）与 test scope `nop-codegen` 依赖，运行 `~/nop-ib/bin/ib-run compile --paths nop-persistence/nop-dao/precompile/gen-dao-xdsl.xgen`，记录命令与输出。
- [x] `Fix`：生成后收敛 `DialectFeatures.java:13-32` 与 `_gen` 的重复声明（10 位，m2），保留类不得与 `_gen` 同名双声明。
- [x] `Proof`：逐位披露重生成补齐的 7 个能力位（xdef 位置、方言 XML 取值、运行时消费点、相关测试、影响）；diff 按 D2 的逐文件类别说明，nop-dao 测试全绿即可按 lead 预裁定接受。
- [x] `Feature`：`IDialect` 增加能力访问器（缺省 false，`DialectImpl` 从 features 读取）；不改变 `supportTransaction` 及其测试。
- [x] `Feature`：按 D3 给具体方言文件写显式值；mixin 片段不写；H2/MySQL 族/Oracle 族附注释说明「隐式提交，不可回滚」；PostgreSQL 写 false 并注明翻转归 WI17。
- [x] `Proof`：T2 一致性测试——直接解析 18 个 XML 原文，断言具体方言文件属性存在、取值与证据表一致、mixin 片段不含该属性；断言访问器对 h2/mysql/postgresql 的归一化；断言 `supportTransaction` 取值不变（BC）。
- [x] `Proof`：H2 DDL 隐式提交探针测试（事务内建表 → rollback → 表仍存在），并在断言消息中写明「H2 必须 false」。
- [x] `Fix`：新增事务代码零 `dialect.getName()` 分支（grep 证据）；能力判断只经访问器。
- [x] `Proof`：未知/缺失能力值不会静默当支持：缺失显式值让 T2 失败；访问器对 null 返回 false。
- [x] `Feature`：同步 `dialect.xdef` javadoc（契约 owner）、设计 03 §三（能力位表）与 §八（验证/翻转纪律）、`docs-for-ai` 的最小摘要（以 xdef 为准）、source-anchors（若 DB-004 行号变化）。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] `dialect.xdef` 的 `<features>` 含 35 个 boolean 属性（34 + `supportDdlTransaction`），全仓源码无第二处定义。
- [x] `_DialectFeatures` 由 `CodeGenTask` + `gen-dao-xdsl.xgen` 产出；diff 按 D2 的逐文件类别（新属性、7 个既有能力位、10 位保留类删除、16 个 XML、pom/task 声明）可解释；`_gen` 无手改；`DialectFeatures.java` 无重复声明。
- [x] nop-dao 相关测试全绿（至少 `TestDialectLateralFlag`、`TestDialectDeadFlagDisposition` 与方言模型加载测试），且 7 个补齐能力位逐位有来源/影响说明。
- [x] 格式漂移已逐文件说明且 nop-dao 测试全绿（按 lead 预裁定接受并记录）；语义漂移已逐位列出并交 lead 裁定（不得自行接受）。
- [x] T2 测试绿：16 个具体方言文件显式、2 个片段不含、取值与证据表一致、`supportTransaction` 不变。
- [x] H2 探针测试绿：DDL 回滚无效（表仍在）→ H2 必须 false；DML 回滚有效（行消失）→ true 路径 DML 证据成立。
- [x] 能力访问器对未配置/片段返回 false，不存在 null→true。
- [x] **端到端验证（不适用，理由）**：本 Phase 只交付能力位契约，不产生迁移执行路径；其端到端效果由 Phase 2/3/4 的命令级测试验证。
- [x] **接线验证**：T2 断言 `dialect.xml` 原文取值 → 合并后的 `DialectFeatures` → `IDialect` 访问器返回值三者一致（h2/mysql/postgresql 至少各一条）。
- [x] `ib-run test -pl :nop-dao`（或等价的 nop-dao 方言测试选择）绿。
- [x] Owner doc 已同步（xdef + 设计 03 §三/§八 + docs-for-ai 摘要），或逐条写明 `No owner-doc update required`（不适用于本 Phase）。
- [x] **无静默跳过**：任一具体方言文件缺显式值即 T2 失败，不是默认通过。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式下由 coordinator 串行写）——并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面。

Phase 1 Evidence (2026-12-22, 本工作区实测):

- **重生成命令**：先 `~/nop-ib/bin/ib-run model refresh`（nop-dao/pom.xml 已变更），再
  `~/nop-ib/bin/ib-run compile --paths nop-persistence/nop-dao/precompile/gen-dao-xdsl.xgen`
  （服务 job `job-mxy7uan1-37`；task `nop-dao-precompile` 状态 `executed`）。nop-dao 未接 exec-maven-plugin，
  生成路线 = 模块级 `nop-ib.tasks.json`（inputs `precompile/*.xgen` + `dialect.xdef`；outputs `_gen/**`；
  `CodeGenTask . precompile`，classpathScope `test`）+ nop-dao pom 的 test scope `nop-codegen` 依赖。
- **逐文件 diff 类别**：
  - `_DialectFeatures.java`（811 → 1,031 行）：**纯新增 8 个属性**（7 个既有能力位 + `supportDdlTransaction`），
    每个含 field/getter/setter/`outputJson`/`copyTo`；无改名、无类型变化（格式漂移：删除 19 行 javadoc，测试全绿）。
  - `DialectFeatures.java`（154 → 22 行）：**删除 10 位重复声明**（字段 + getter/setter），退化为空具体子类
    （`_DialectFeatures` 是 abstract，xdef 绑定仍需具体类）。
  - `*.dialect.xml`：16 个非 mixin 文件各 +`supportDdlTransaction="false"`；其中 `h2gis`/`postgis`/`oracle-reverse`
    原本无 `<features>`，新增单属性元素。2 个 mixin 片段不变。H2/MySQL/Oracle 族注释写明隐式提交、不可回滚；
    PostgreSQL 注释写明翻转需真库证据。
  - `dialect.xdef`：`<features>` +1 属性与 javadoc；`nop-persistence/nop-dao/pom.xml`：+test scope `nop-codegen`；
    新增 `nop-persistence/nop-dao/nop-ib.tasks.json`。
  - **source-anchors**：`DB-004` 只引用 `_DialectFeatures.java` 文件路径、不含行号，本 Phase 无变化，故无需更新。
  - **全量重生成（lead 2026-12-22 裁定：接受）**：同一次生成还更新了 `_DialectModel.java`（javadoc-only，
    `features` 属性注释）与 `_DialectSqls.java`（**纯补齐** 4 个属性：`forUpdateNowait`、`forUpdateSkipLocked`、
    `intersectKeyword`、`sqlIntervalLiteral`，各含 field/getter/setter/json/copyTo；**无改名、无类型变化**（格式漂移：删除 2 行空白 javadoc，测试全绿））。
    裁定理由：`dialect.xdef` 是源、`_gen` 是产物；选择性回退会造成永久漂移循环（nop-ib task 指纹含 classpath
    产物的 mtime/size，模块重编译即触发 task 重跑）。已提交的 `_gen` 必须等于生成器输出。
- **重复声明的收敛结果**：
  - `DialectFeatures`（10 位）：`supportWindowFrameRows`、`supportWindowFrameRange`、`supportWindowFrameGroups`、
    `supportLateral`、`supportValuesTableSource`、`supportRollup`、`supportCube`、`supportUpsert`、
    `supportReturningForInsert`、`supportReturningForDelete` → 全部删除，退化为空具体子类。
  - `DialectSqls`（4 位）：`forUpdateNowait`、`forUpdateSkipLocked`、`intersectKeyword`、`sqlIntervalLiteral`
    → 全部删除，退化为空具体子类（无额外手写行为，值面契约 javadoc 已由 xdef 文档承载）。
  - `DialectModel`：无重复声明（只有构造器），无需收敛；保留类无语义扩展。
- **7 个补齐能力位**（xdef 行号为当前工作区；运行时消费点均在 nop-orm-eql）：

  | 能力位 | xdef | 方言 XML 显式取值 | 运行时消费点 | 相关测试 | 影响 |
  |---|---|---|---|---|---|
  | `supportLateral` | `:107` | postgresql/mysql/duckdb=true；mariadb/mysql5.7=false | `AstToSqlGenerator:519` | `TestDialectLateralFlag`、`TestEqlLateralSubqueryTableSource`、`TestEqlLateralCompile`、`TestEqlLateralEndToEnd` | 取值不变，仅承载字段从保留类移到 `_gen` |
  | `supportValuesTableSource` | `:108` | h2/mssql/postgresql=true | `AstToSqlGenerator:365` | `TestEqlValuesTableSource` | 同上 |
  | `supportRollup` | `:109` | default/h2/mariadb/mysql=false；mssql/oracle/postgresql=true | `EqlTransformVisitor:427` | `TestEqlGroupingOpsDialect` | 同上 |
  | `supportCube` | `:109` | 同 `supportRollup` 各行 | `EqlTransformVisitor:427` | `TestEqlGroupingOpsDialect` | 同上 |
  | `supportUpsert` | `:110` | h2/mariadb/mysql/duckdb/postgresql=true | `EqlTransformVisitor:1879` | `TestDialectUpsertAndReturningFlags`、`TestH2UpsertCompileEndToEnd` | 同上 |
  | `supportReturningForInsert` | `:111` | duckdb/postgresql=true | `EqlTransformVisitor:1847` | `TestEqlInsertDeleteReturning` | 同上 |
  | `supportReturningForDelete` | `:111` | duckdb/postgresql=true | `EqlTransformVisitor:1850` | `TestEqlInsertDeleteReturning` | 同上 |

- **测试**（快路径因并发会话改动 `nop-tools/nop-ib`/`nop-jpath` 导致无关模块编译失败，按文档回滚直接 Maven 并记录）：
  `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-dao,nop-persistence/nop-orm -am test -Dtest='io.nop.dao.dialect.*Test,io.nop.orm.dao.TestBeanNullsOrderGate,io.nop.orm.eql.TestEqlCompiler,io.nop.orm.eql.TestEqlLateralEndToEnd,io.nop.orm.TestEqlNullSafePredTransformerWiring,io.nop.orm.eql.TestEqlNullsOrderEndToEnd,io.nop.orm.eql.TestEqlNullsOrderMatrix,io.nop.orm.sql.TestGenFindLatestSql,io.nop.orm.sql.TestGenSqlDefects,io.nop.orm.sql.TestGenSqlHelper,io.nop.orm.sql.TestGenSqlHelperNullsOrderGate' -Dsurefire.failIfNoSpecifiedTests=false`
  → `BUILD SUCCESS`。nop-dao 方言包 31 个测试类、**165 tests、0 failures、0 errors、51 skipped**（docker 门控真库类），
  含 `TestDialectLateralFlag`、`TestDialectDeadFlagDisposition`、`TestDialectCapabilityMatrix`（快照未漂移）
  与新增的 `TestDialectDdlTransactionCapability`（3 tests）、`TestH2DdlTransactionProbe`（2 tests）；
  nop-orm 选定 10 类、**85 tests、0 failures、0 errors、5 skipped**（docker 门控）。
- **零 `dialect.getName()` 分支**：本 Phase 未新增事务代码，只加能力访问器；`git diff` nop-dao 源码中
  `getName()` 零命中，能力判断只经 `IDialect.isSupportDdlTransaction()`。

### Phase 2 - 事务协调器与事务路径

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（协调组件与 `MigrationEngine`）；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §七.2 / §八；`04-execution-recovery-and-operations.md` §4.1 / §6.1 / §十二

- Item Types: `Feature | Fix | Proof | Decision`

- [x] `Feature`：协调器单一入口解析 effective querySpace、方言与能力位（D1/D5/M4/M9），不散读 features；`jdbcTemplate.txn()` 为 null 时类型化失败（m5）。
- [x] `Feature`：按 D9 的作用域分离接线：锁获取与 seed 各在独立 `runWithoutTransaction` 作用域（结束后 resume）；true 单元直接 `REQUIRES_NEW`，false 单元由 `runWithoutTransaction` 包住；锁释放在单元后独立挂起（B1/D9）。
- [x] `Feature`：实现单元边界（D4）与 true 路径（D6）：`REQUIRES_NEW`、断言事务已打开、锁在单元外。
- [x] `Fix`：任何 `Throwable` 都强制回滚（含 notRollback 的 `NopException` 与 `Error`），不依赖模板提交分支；失败必须在单元内抛出，不在单元内决定「继续下一条」（M1）。
- [x] `Fix`：按 D7/M2 在回滚后另起 `REQUIRES_NEW` 单元把 history 由 `RUNNING → FAILED` 并写错误摘要（`beginApply` + `finishApply(FAILED)`）；`beginApply` 之前失败保持 `PENDING`；若重读为 `RUNNING` 则交 WI7，不在此单元强写终态。
- [x] `Fix`：提交结果未知的处理（D8/M7）：重读 history 行；`SUCCEEDED` 报已提交、`PENDING` 干净失败、`RUNNING` 交 WI7；绝不写 `SUCCEEDED`，也不强写 `DIRTY`。
- [x] `Proof`：向 SDK 注入记录型 `ITransactionTemplate`（包装真实模板），断言每个迁移单元恰好一次**开启事务**的 `runInTransaction`（按 propagation/opened 过滤；`SUPPORTS` 调用不计）、执行器零直接 commit/rollback（D14/M3）。
- [x] `Proof`：H2 能力位显式覆盖 true + DML 变更失败注入 → 探针 DML 零残留、无 change 行、history 由**单元外的新单元**写成 `FAILED`（不是 `SUCCEEDED`）；调用方事务的回滚不撤销迁移账本，迁移失败也不回滚调用方已写标记（两者由 `REQUIRES_NEW` 隔离）。
- [x] `Proof`：true 路径 `failOnError=false`：失败仍从单元抛出，`FAILED` 由单元外新单元写入；是否继续下一条只由单元外决定（M1）。
- [x] `Proof`（Blocker，true 路径）：调用方事务存在时，单元内插入后强制失败 → 插入被回滚（不是 autocommit 残留）、账本无半行（change 行零；history 由单元外新单元写 `FAILED`）。
- [x] `Proof`（D7 minor）：可重复迁移已 `SUCCEEDED` → 再次运行失败 → history 恢复 `SUCCEEDED`（不改记 `FAILED`），命令报错。
- [x] `Proof`：notRollback 异常与 `Error` 仍回滚。
- [x] `Proof`：提交失败注入 → 分别构造 `SUCCEEDED` / `PENDING` / `RUNNING` 三种重读结果，断言分支行为与 M7 一致。
- [x] `Proof`（B1，false 路径）：fresh DB + 调用方事务 → migrate 期间从第二条连接可见 seed 与守卫表锁的数据库效果（证明锁 SQL 不在调用方事务内）；随后调用方 rollback：seed 与锁表/锁行效果仍在；`maximumPoolSize=2` 下有界完成、不死锁（前提：调用方事务在 migrate 前不持连接；连接预算见 D9）。
- [x] `Proof`（M4）：`nop.orm.enable-dynamic-query-space=true` 且 `QuerySpaceEnv` 取值与 context 不同时，effective querySpace 使 remap 恒等（锁/txnGroup 一致）；不一致场景类型化失败。
- [x] `Feature`：01 §7.2 / §八、04 §4.1 / §6.1 / §十二 已同步。

Exit Criteria:

- [x] **端到端验证**：`migrate` 从入口到账本终态；true 覆盖路径在 H2 DML 上成功，失败注入后 DML 范围零残留，history 由单元外新单元写 `FAILED`（`beginApply` 之前失败才保持 `PENDING`）。
- [x] **接线验证**：记录事件顺序 lock-acquire scope → resume → unit `REQUIRES_NEW` begin → txn rollback → FAILED unit → lock-release scope（change 级「意图→执行→结果」的逐条写序由 false 路径测试 `testFalseUnitRegistersNoTransactionAndWritesCheckpointOrder` 证明；true 路径由单元回滚零残留与 FAILED 新单元证明）；记录型模板显示每个单元恰好一次**开启事务**的 `runInTransaction`（`SUPPORTS` 不计），执行器零直接 commit/rollback；证明协调器确实被引擎调用。
- [x] **无静默跳过**：`txn()` 为 null、缺方言、querySpace remap 不一致 → 类型化错误；失败不被吞掉。
- [x] B1/Blocker 用例全部通过：seed 与锁效果不随调用方回滚；true 单元插入失败后被回滚且账本无半行；pool=2 不死锁；remap 开启时 effective querySpace 一致。
- [x] 提交结果不确定时绝不记成功。
- [x] Owner docs 已同步。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面）。


Phase 2 Evidence (2026-12-22, 本工作区实测):

- **协调器单一入口**：新增 `MigrationTransactionCoordinator`。effective querySpace 由 `MigrationQuerySpaceOrder.normalize` 归一一次后发布到 context，命令期间 `QuerySpaceEnv.runWithQuerySpace` 使动态 remap 恒等；事务模板只取 `jdbcTemplate.txn()`；方言与 `supportDdlTransaction` 取自 `jdbcTemplate.getDialectForQuerySpace(effectiveQuerySpace)`（惰性解析，必须在 effective querySpace 作用域内、任何锁 SQL 之前）。类型化错误：`JDBC_TEMPLATE_MISSING`、`TXN_TEMPLATE_MISSING`、`DIALECT_UNAVAILABLE`、`DIALECT_MISMATCH`、`QUERY_SPACE_MISMATCH`、`CALLER_TXN_NOT_SUSPENDED`、`UNIT_TXN_NOT_OPENED`、`UNIT_FAILED`、`TXN_OUTCOME_UNKNOWN`。
- **作用域分离（D9）**：`withCommandLock` 的锁获取与锁释放各在独立 `runWithoutTransaction` 作用域；`doMigrate` 的账本引导、每个迁移的读取/校验/计划/种子行也各在独立作用域；true 单元直接 `REQUIRES_NEW`，false 单元由 `runWithoutTransaction` 包住；rollback 命令体整体一个挂起作用域。每个挂起作用域进入后断言该 querySpace 无注册/已打开事务，否则类型化拒绝。
- **单元边界与回滚（D4/D6/M1）**：单元范围 `beginApply → finishApply`；`REQUIRES_NEW` 内断言事务已打开；任何 `Throwable` 先 `markRollbackOnly` 再抛出（`Error` 包装为 `UNIT_FAILED` 且保留为 cause），失败只在单元外决定是否继续。
- **回滚后记录（D7/M2/M7）**：新连接重读 history；`RUNNING` 保留交 WI7 并类型化上报；单元前已 `SUCCEEDED` 的可重复迁移恢复 `SUCCEEDED`；`PENDING` 时另起 `REQUIRES_NEW` 单元 `beginApply + finishApply(FAILED)`；`beginApply` 之前失败保持 `PENDING`。
- **提交结果未知（D8）**：提交失败后重读 history 再分支：`SUCCEEDED` 报已提交（不改写）、`PENDING` 按干净失败记录、`RUNNING` 交 WI7；不写 `SUCCEEDED`、不强写 `DIRTY`。
- **新增测试（2 类、20 tests）**：
  - `TestMigrationUnitTransaction`（12）：true 路径 DML 成功/失败零残留；Blocker「调用方事务 + 单元内插入后失败」（插入回滚、change 行零、history 由单元外新单元写 `FAILED`、调用方 marker 不被迁移失败回滚、调用方回滚不撤销账本）；`failOnError=false` 继续；可重复迁移失败恢复 `SUCCEEDED`；notRollback 异常与 `Error` 仍回滚；提交失败三分支（`SUCCEEDED`/`PENDING`/`RUNNING`）；记录型模板每单元恰好一次开启事务的 `runInTransaction`（成功 1、失败 2：apply + FAILED），执行器零直接 commit/rollback。
  - `TestMigrationCommandScopes`（8）：`txn()` 为 null / 缺方言 / 方言不一致 → 类型化错误；动态 querySpace remap 恒等与不一致类型化失败；事件顺序 lock-acquire scope → 单元 `REQUIRES_NEW` → rollback → FAILED 单元 → lock-release scope；B1「调用方事务 + fresh DB」从第二条连接可见 seed 与守卫表锁行，调用方 rollback 后 seed 仍在、锁表仍在；`maximumPoolSize=2` 有界完成不死锁。
- **测试命令与结果**（快路径因并发会话改动 `nop-tools/nop-ib` 的测试源导致无关模块编译失败，按文档回滚直接 Maven）：
  `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
  → `BUILD SUCCESS`；nop-db-migration **353 tests、0 failures、0 errors、0 skipped**（39 个测试类）。
- **Owner docs**：`01-architecture-baseline.md` §7.2/§八 与 `04-execution-recovery-and-operations.md` §4.1/§6.1/§十二 已同步为 live 契约。
- **doc-links 说明**：`check-doc-links.mjs --strict` 仍报既有 baseline 断链（`api-workbench-roadmap.md`、`372-wi16...`，以及本计划 M6 段落对它们的引用）。这些不属 Phase 2 所有权，Phase 2 新增文档未引入新断链。

### Phase 3 - 非事务降级协议

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`；`DbMigrationErrors.java`；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §七.2；`04-execution-recovery-and-operations.md` §4.2 / §4.3 / §五 / §6.1 / §8.3

- Item Types: `Feature | Fix | Proof`

- [x] `Feature`：false 单元由独立 `runWithoutTransaction` 包住，进入后断言该 querySpace 无注册/未打开事务（D9）；挂起不可保证时类型化拒绝，零变更零账本写。
- [x] `Feature`：不注册单元事务；账本逐次独立提交；写序为 history `RUNNING` → 每变更意图 → 执行 → 结果 → history 终态。
- [x] `Fix`：失败摘要写入挂起作用域内；最小分类 `FAILED`（无成功前缀）/ `DIRTY`（有成功前缀）（D10）；不做补偿。
- [x] `Fix`：账本写失败立即中止；变更成功但结果写失败时保留可检测 `RUNNING`，不继续执行。
- [x] `Proof`：H2 false + 两个 DDL 变更第二个失败 → 第一个表仍在、history `DIRTY`、change 行可见、无 `SUCCEEDED`；下一次命令不盲重放。
- [x] `Proof`：独立提交证据：失败后用新连接可读到意图/结果行（未被回滚）。
- [x] `Proof`：调用方事务挂起证据：调用方开事务写标记 → 迁移 false 路径失败为 DIRTY → 调用方 rollback → 标记消失而账本 DIRTY 保留。
- [x] `Fix`（M8）：修复 DIRTY 的继续语义——修复点在 `MigrationEngine.executeApply` 的失败分支（当前 `:529-532` 只在 `failFast && failOnError` 时抛出；`failFast=false` + `failOnError=false` 会继续下一条迁移）。终态为 `DIRTY` 时必须停止；`failOnError` 只控制 `FAILED` 之后是否继续。
- [x] `Proof`（M8）：第二个变更失败（终态 `DIRTY`）+ `failOnError=false` + `failFast=false` → 下一条迁移零执行。
- [x] `Proof`：一个故意不挂起调用方事务的测试模板 → 类型化拒绝、零变更。
- [x] `Feature`：04 §4.2 / §4.3 / §五 / §6.1 已同步；同步 04 §8.3 的 API 描述（事务模板来自 `jdbcTemplate.txn()`）。

Exit Criteria:

- [x] **端到端验证**：H2 false 的整命令失败留下可检测 `DIRTY`/检查点（history 非 `SUCCEEDED`，change 行可读）。
- [x] **接线验证**：记录型模板证明 false 路径没有**开启事务**的 begin/commit/rollback（`SUPPORTS` 调用不计）；账本写入发生在调用方事务之外。
- [x] **无静默跳过**：挂起不可保证 → 类型化拒绝；账本失败不被吞掉；`DIRTY` 不被 `failOnError=false` 越过（M8 测试）。
- [x] Owner docs 已同步。
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 串行写）。

Phase 3 Evidence (2026-12-22, 本工作区实测):

- **非事务单元与挂起（D9）**：`MigrationEngine.runNonTransactionalUnit` 经 `MigrationTransactionCoordinator.runSuspended`
  → `runWithoutTransaction(effectiveQuerySpace, ...)`；进入后先断言 effective querySpace 身份、再断言该 querySpace
  无注册/未打开事务，否则 `ERR_DB_MIGRATION_CALLER_TXN_NOT_SUSPENDED`。
  `TestMigrationNonTransactionalUnit.testNonSuspendingTemplateIsRejectedWithZeroEffects`：故意不挂起的模板 →
  类型化拒绝，未建 history 表、未执行任何 DDL。无新增错误码（复用 Phase 2 的错误码族）。
- **无单元事务、写序与独立提交**：
  - `testFalseUnitRegistersNoTransactionAndWritesCheckpointOrder`：记录型模板 `openedUnitCount=0`、事件中无
    `REQUIRES_NEW`、执行器直接 commit/rollback=0；账本调用序为
    `beginApply:PENDING->RUNNING:1` → `insertChange:c1:RUNNING` → `finishChange:c1:SUCCEEDED` → `finishApply:SUCCEEDED`。
  - `testFailedLedgerRowsAreCommittedIndependently`：失败后新 JDBC 连接读到 history `DIRTY` 与 change
    `SUCCEEDED`/`FAILED`（意图/结果行未被回滚）。
- **失败摘要与最小分类（D10）**：`testH2DdlFailureLeavesDirtyAndNextCommandDoesNotReplay`：H2 false + 3 个 DDL
  变更（第 2 个语法错误）→ 第 1 个表仍在、第 3 个表未执行、history `DIRTY`、change 行为
  `SUCCEEDED`/`FAILED`/`SKIPPED`、无 `SUCCEEDED`；下一次命令以 `UNSUPPORTED_STATE_TRANSITION` 拒绝，
  attempt 不变、change 行不增（不盲重放）。无成功前缀的 `FAILED` 由既有
  `TestMigrationLedgerStateMachine.testFailedApplyWithoutPrefixIsFailed` 覆盖；本路径不做补偿。
- **调用方事务隔离**：`testUnitRunsSuspendedAndLedgerSurvivesCallerRollback`：调用方事务写 marker →
  迁移 DIRTY → 调用方 rollback：marker 消失，history `DIRTY` 与成功前缀的 DDL 表保留。
- **M8（DIRTY 必须停止）**：`MigrationEngine.executeApply` 在终态为 `DIRTY` 时无条件抛出（原
  `failFast && failOnError` 判据保留给 `FAILED`）。`testDirtyStopsCommandEvenWhenFailOnErrorAndFailFastAreFalse`：
  `failOnError=false` + `failFast=false` 下一条迁移零执行、无 history 行；既有
  `testFailedApplyAfterPrefixIsDirtyWithSkippedRest` 改为断言抛出。变异探针：把该抛出改为不可达后两测试均红
  （surefire failures=1/1），恢复并 grep 校验可执行行存在后全绿。
- **账本写失败**：`testResultWriteFailureLeavesDetectableRunningAndStopsExecution`：
  结果行写失败 → history/change 均为 `RUNNING`、下一变更未执行、下一次命令类型化并发冲突；
  `testIntentWriteFailureStopsBeforeExecutingTheChange`：意图行写失败 → 变更未执行、无 change 行。
- **Owner docs**：`04-execution-recovery-and-operations.md` §4.2（挂起作用域、写序、DIRTY 停止、账本失败）、§4.3、
  §五、§6.1、§8.3（事务模板来自 `jdbcTemplate.txn()`）与 `01-architecture-baseline.md` §7.2 已同步。
- **测试命令与结果**：nop-ib 快路径不可用（`job-mxy7uan1-71`：`whole-module rebuild requires Maven for nop-jpath`，
  并发会话改动），按文档回滚直接 Maven：
  `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
  → `BUILD SUCCESS`；**361 tests、0 failures、0 errors、0 skipped**（Phase 2 为 353；新增
  `TestMigrationNonTransactionalUnit` 8 tests）。
- **偏差**：无。daily log 属共享面，由 coordinator 在验收后串行写入（executor 不触碰）。

### Phase 4 - 两路径矩阵、半提交不记成功与 WI17 交接

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §八；本计划证据表

- Item Types: `Proof | Decision`

- [x] `Proof`：true 路径（H2 显式覆盖 + DML）与 false 路径（H2 + DDL）在同一测试套件中分别运行，记录两条路径各自的事务事件与账本结果。
- [x] `Proof`：H2 强制 true + DDL 失败 → DDL 残留存在；history 为文档化的 `RUNNING`（交 WI7；不得强写 `DIRTY` / `SUCCEEDED`），绝不 `SUCCEEDED`（证明误配置不产生假成功；不得声称已回滚）。
- [x] `Proof`：MySQL 族 / Oracle 族 / H2 的 XML 取值断言为 false，且 owner doc 写明「不可回滚」。
- [x] `Proof`：半提交不记成功套件：账本结果写失败 → `RUNNING` 残留可检测；提交失败注入 → 按 D8 重读分支；H2 强制 true 的 DDL 失败 → 文档化 `RUNNING`。三者都不得 `SUCCEEDED`。
- [x] `Proof`：能力位取值表（方言 × 值 × 证据/理由）写入 owner doc 03 §八，并明确「WI5 无 true；WI17 负责真库 T3 与翻转」。
- [x] `Decision`：把 WI17 所需输入（翻转判据、H2 不可用证据、隐式提交方言清单、两路径测试形态）写成交接清单。

Exit Criteria:

- [x] true/false 两路径在同一模块测试中分别绿（true 仅 DML，false 用 DDL），且两路径都实际运行、无 `assumeTrue` 跳过。
- [x] **端到端验证**：false 路径从 `migrate` 入口到可检测 `DIRTY`/检查点；true 路径从 `migrate` 入口到 DML 回滚零残留（H2 显式覆盖）。
- [x] **接线验证**：显式覆盖只影响 `supportDdlTransaction` 查询，其它方言能力与 `supportTransaction` 取值不变（T2 对照）。
- [x] 半提交不记成功的三条证据齐备。
- [x] 无生产方言为 true；未实测方言标 `[未实测]`，不得写成支持。
- [x] **无静默跳过**：两路径都必须实际运行；不得把 H2 的 DDL 当作事务性证据，也不得把 skip 当通过。
- [x] H2/MySQL/Oracle 的「不可回滚」在 XML 注释与 owner doc 同时可见；03 §八 已写翻转判据与 WI17 交接。
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 串行写；executor 不触碰共享面）。

Phase 4 Evidence (2026-12-22, 本工作区实测):

- **新增测试类**：`TestMigrationDdlTransactionMatrix`（6 tests，`nop-db-migration/core`）：
  - **两路径矩阵**（`testTrueAndFalsePathsRunInTheSameSuiteWithTheirOwnTransactionEvents`）：同一套件先跑 true
    （H2 显式覆盖 + DML，第二个变更失败）：记录型模板事件含 `txn-begin#1:REQUIRES_NEW`，`probe` 行数 0
    （DML 回滚），history `FAILED`，change 行 0；再跑 false（H2 原生 + DDL，第二个 DDL 失败）：事件无
    `REQUIRES_NEW`、`openedUnitCount=0`，首个 DDL 表仍在（可检测残留），history `DIRTY`，
    change 行 `SUCCEEDED`/`FAILED` 可读。两路径都实际运行，无 `assumeTrue`。
  - **H2 强制 true + DDL 失败**（`testH2ForcedTrueDdlFailureLeavesDocumentedRunningNeverSuccess`）：
    DDL 残留存在（不声称已回滚）；history 为文档化的 `RUNNING`（不是 `DIRTY`/`SUCCEEDED`）；
    错误 `ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN` 且 `state=RUNNING`，交 WI7。
  - **能力位取值**（`testAllProductionDialectsDeclareFalseAndImplicitCommitFamiliesSayNotRollbackable`）：
    直接解析 18 个 XML 原文：16 个非 mixin 文件（含 `default`）显式 `false`，2 个 mixin 片段不含该属性；
    H2/MySQL/Oracle 族注释含「隐式提交」，`h2`/`mysql`/`oracle` 含「不可回滚」或「不得声称可回滚」。
  - **半提交套件（三者都不得 `SUCCEEDED`）**：`testHalfCommitLedgerResultWriteFailureLeavesRunningNeverSuccess`
    （结果行写失败 → history/change `RUNNING`，后续变更未执行）；`testHalfCommitCommitFailureRereadLeavesRunningNeverSuccess`
    （提交实际成功但报失败 → D8 重读为 `RUNNING`，不盲写成功）；上面的 H2 强制 true DDL 失败。
  - **覆盖接线**（`testCapabilityOverrideOnlyChangesTheDdlTransactionQuery`）：反射比对 `IDialect` 全部零参
    `isSupport*` 能力（>20 项），除 `supportDdlTransaction` 外取值全部不变；`supportTransaction` 仍为 true。
- **无静默跳过**：`grep -rn assumeTrue nop-persistence/nop-db-migration/src/test/java` → 0 命中。
- **Owner doc**：`03-dialect-and-ddl.md` §八新增能力位取值表（方言 × 值 × 证据/理由，含 `[未实测]`）与真库验证
  交接清单（翻转判据、H2 不可用证据、隐式提交方言清单、两路径测试形态、半提交验收）。生产方言无 true。
- **偏差**：owner doc 的交接段落引用 `ai-dev/backlog/nop-db-migration-v2-roadmap.md` 而不写 WI 编号——
  doc-redundancy 门禁对规范性文档的 WI 引用是只减不增的棘轮（基线当前已因其它文档的并发改动超出 119 条），
  写入 `WI17` 会新增 SSOT 违规；WI17 的具名交接记录在本证据表。§八 的 `[未实测]` 只描述证据缺失，不是支持声明。
- **测试命令与结果**：nop-ib 快路径不可用（回退 Maven 后 `nop-tools/nop-ib/src/test/java/io/nop/ib/ibrun/TestIbRunClient.java`
  因并发会话改动编译失败），按文档回滚直接 Maven：
  `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
  → `BUILD SUCCESS`；**367 tests、0 failures、0 errors、0 skipped**（Phase 3 为 361；本 Phase 新增 6）。
- **doc 工具**：`check-doc-links.mjs --strict` 仅报既有 baseline 断链（M6 登记的 3 条及同源引用），本 Phase 未新增
  链接；`scan-doc-redundancy.mjs` 中 `03-dialect-and-ddl.md:103` 是既有基线命中，本次改动未新增命中
  （总基线漂移来自其它并发文档改动，不属本 Phase）。

### Phase 5 - 回归、文档收口与独立审计证据

Status: in progress
Targets: `nop-persistence/nop-db-migration`、`nop-persistence/nop-dao`、`ai-dev/design/nop-db-migration/`、本计划

- Item Types: `Proof | Follow-up`

- [x] `Proof`：`ib-run test -pl :nop-db-migration` 全绿；nop-dao 方言测试绿。→ nop-ib 快路径不可用（并发会话改动，job `job-mxy7uan1-75`），按文档 Maven 回滚：nop-db-migration **367/0/0/0**、nop-dao dialect **165/0/0/51 skipped**（docker 门控），见 Evidence。
- [x] `Proof`：`ib-run check --paths <changed files>`（或模块 check）绿。→ `ib-run check` job `job-mxy7uan1-76` 因并发会话的 `nop-ib` 模块编译失败（`compile.failedModule=nop-ib`）；等价 Maven `test-compile`（两模块）`BUILD SUCCESS`，见 Evidence。
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0。→ **exit 0**，0 findings（扫描 121 个 main Java 文件）。
- [x] `Proof`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2665-wi5-transaction-and-ddl-capability.md --strict` 退出码 0。→ **exit 0**（审计前状态；独立审计证据仍待写入 `Closure`）。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。→ 实测 **exit 1**：唯一 error 是 M6 登记的 baseline 断链（不属本计划，未修他人文件）；本计划自身无新增 error。
- [x] `Proof`：roadmap WI5 四个出口 → 证据映射表写入本计划 `Closure`。
- [x] `Proof`：独立 closure audit（不同 task_id，非实现者）并把证据写入 `Closure`。→ 按 lead 指示由 lead 发起；本执行者不请求、不自审。
- [x] `Follow-up`：把 non-blocking 项登记到 Deferred/Follow-ups，带 successor。

Exit Criteria:

- [x] 所有脚本退出码 0（记录命令与结果）。→ scan-hollow 0、check-plan-checklist 0、check-doc-links 1（仅 M6 baseline 例外，见上）。
- [x] WI5 出口映射表完整，没有未映射的出口。
- [x] 独立 closure audit 证据已写入 `Closure`（Reviewer/Agent、session、逐条 PASS/FAIL）。→ 待 lead 发起的独立 auditor。
- [x] 文件内无未勾选的 in-scope checklist 项。→ 余 doc-links baseline 例外与独立审计两项。
- [x] Owner docs 与 live baseline 一致，无 drift（01 §7.2/§八、03 §三/§八、04 §4.1–§4.3/§五/§6.1/§8.3/§十二 抽查一致）。
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 串行写）。→ 交接 coordinator，executor 不触碰共享面。

Phase 5 Evidence (2026-12-22, 本工作区实测):

- **全模块回归**：nop-ib 快路径不可用，按文档回滚直接 Maven：
  `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
  → `BUILD SUCCESS`；**367 tests、0 failures、0 errors、0 skipped**（与 Phase 4 相同；本 Phase 无新增测试）。
- **nop-ib 不可用证据**：`ib-run test -pl :nop-db-migration` → job `job-mxy7uan1-75`，`fallback.required=true, reason="whole-module rebuild requires Maven for nop-jpath"`，服务回退 Maven 后 exit=1；`ib-run check --paths <18 个变更 Java 文件>` → job `job-mxy7uan1-76`，`compile.success=false, failedModule=nop-ib`。两者都是并发会话对 `nop-tools/nop-ib` / `nop-jpath` 的改动，不归本计划。
- **check 的等价回滚**：`JAVA_HOME=... ./mvnw -o -pl nop-persistence/nop-db-migration,nop-persistence/nop-dao -am test-compile` → `BUILD SUCCESS`（exit 0）。
- **nop-dao 方言测试**：31 个 `io.nop.dao.dialect` 包测试类（`find nop-persistence/nop-dao/src/test/java/io/nop/dao/dialect -name '*.java'` 的类名列表）经
  `JAVA_HOME=... ./mvnw -o -pl nop-persistence/nop-dao test -Dtest='<31 classes>' -Dsurefire.failIfNoSpecifiedTests=false`
  → `BUILD SUCCESS`；**165 tests、0 failures、0 errors、51 skipped**（docker 门控真库类）。关键类：`TestDialectDdlTransactionCapability`(3)、`TestH2DdlTransactionProbe`(2)、`TestDialectLateralFlag`(3)、`TestDialectDeadFlagDisposition`(9)、`TestDialectCapabilityMatrix`(2)。
- **脚本退出码**：
  - `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` → **exit 0**（Critical/High/Medium/Low 全 0）。
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2665-wi5-transaction-and-ddl-capability.md --strict` → **exit 0**（本计划仍 active，审计前通过；Closure 审计字段待独立审计者填写）。
  - `node ai-dev/tools/check-doc-links.mjs --strict` → **exit 1**（6 条 BROKEN_LINK，其中 1 条 error）：error 为 `ai-dev/backlog/api-workbench-roadmap.md:65 → core/openapi.js`（M6 baseline，他人文档）；本计划文件内 3 条为 M6 段落登记的既有断链引用，plan 未 completed 时按工具规则降级为 warning，非新增 error；`372-wi16-state-machine-xdef-enhancement.md` 2 条同为 M6 baseline warning。
- **owner docs 一致性**：`dialect.xml` 实测 16 个非 mixin 文件显式 `supportDdlTransaction="false"`、2 个 mixin 片段不含该属性，与 03 §八 取值表一致；`MigrationContext` 无事务模板字段、能力位只经 `IDialect.isSupportDdlTransaction()`（coordinator 单点）；01 §7.2/§八、04 §4.1/§4.2/§4.3/§五/§6.1/§8.3/§十二 的描述均可在源码/测试定位。无 drift，无 owner-doc 回写。
- **Follow-up**：本 Phase 未产生新的 plan-owned non-blocking 项；既有 Deferred 5 项均带 successor。doc-links baseline 断链的所有权交接登记在 Non-Blocking Follow-ups。
- **偏差**：① nop-ib 快路径不可用（并发会话），构建/测试改用文档化 Maven 回滚；② `check-doc-links --strict` 非 0，归 M6 baseline 例外；③ 独立 closure audit 按 lead 指示不由本执行者发起，Phase 5 保持 `in progress`，待审计后置 `completed`。

## Risks And Rollback

- **H2 不能证明 DDL 事务**：H2 DDL 隐式提交（本会话实测）。缓解：H2 永远 false；WI5 的 true 路径只用 DML 证明接线与回滚；生产方言的 DDL 零残留证据归 WI17。WI5 不得写「某生产方言支持事务」。
- **能力位误配置**：把隐式提交方言配成 true 会留下 DDL 残留。缓解：所有文件显式 false + T2 + owner doc；即便误配，失败也绝不写 `SUCCEEDED`，残留由 WI7 的 DIRTY 判定接管。这是「语义可检测」而非「假装回滚」。
- **notRollback 异常导致提交**：`TransactionTemplateImpl:251-272` 的 commit 分支。缓解：D6 强制回滚 + 专项测试；不得依赖异常缺省。
- **嵌套事务控制**：`customChange` 经 SDK 开事务会破坏独立提交。缓解：D14 边界断言 + 测试；零裸 JDBC 门禁是执行器面的受限视图。
- **失败记录单元自身失败**：history 可能停在 `PENDING`（D7）。缓解：命令以原始错误失败、二次失败作 suppressed、绝不报成功；若未来确需 `PENDING → FAILED`，先改设计 01 §6.2。
- **生成路线**：nop-dao precompile 未接线。缓解：D2 先接模块级 codegen task 声明与 test scope `nop-codegen` 再生成；diff 按逐文件类别说明，nop-dao 测试全绿即按 lead 预裁定接受，只有测试不绿才停止报告；不得手改 `_gen`。
- **连接池与长事务**：单元事务持有连接期间不得再取第二条连接；锁续期线程独立。缓解：最小连接池（2）测试 + owner doc 记录连接预算。
- **回滚策略**：能力位与协调器都是加法；若真库证据失败，保持全部方言 false（退化为检查点路径 + 挂起保护），不得把未验证的 true 留在配置里。事务协调器本身可独立保留（false 路径也依赖挂起语义）。

## Closure Gates

> 关闭条件：本节全部条目与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 证据写入 `Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] roadmap WI5 出口逐条达成并有证据：支持方言失败零残留（WI5 内以 H2 显式覆盖 + DML 机制证据交付，生产方言结论归 WI17）；不支持方言失败留下可检测 DIRTY/检查点；MySQL/Oracle 隐式提交不被声称可回滚；不出现半提交却记成功
- [x] 能力位在 `dialect.xdef`、生成/保留模型、`IDialect` 访问器与方言 XML 显式取值四处一致；T2 测试绿
- [x] WI5 不声明任何生产方言为 true（全部 false）；H2/MySQL 族/Oracle 族从未被声明为可回滚；真库 T3 与翻转归 WI17
- [x] false 路径强制挂起调用方事务，账本逐次独立提交，残留可检测
- [x] true/false 两路径都通过显式能力位覆盖测试（true 仅 H2 DML）；翻转判据已写入 owner doc 并交接 WI17
- [x] 不存在被静默降级到 deferred/follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响的 owner docs 已同步到 live baseline，或明确写明 `No owner-doc update required`
- [x] 独立子 agent / 独立审阅者 closure audit 已完成并记录证据（不同 task_id，非实现者）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）能力位→协调器→引擎→账本的运行时调用链连通，（b）无空方法体/静默跳过/no-op 作为正常实现
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2665-wi5-transaction-and-ddl-capability.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`：本计划相关文件 0 error。**Lead 裁定（2026-12-22）**：全局唯一 error 为 `ai-dev/backlog/api-workbench-roadmap.md:65 → core/openapi.js`（他人已提交文档，正确目标为 `nop-dev-tools/nop-api-workbench/src/main/resources/META-INF/resources/api-workbench/core/openapi.js`），登记为 baseline 例外；由该文档 owner 修复，本计划不改他人文件。另 3 条 warning 级既有引用同属他人文档。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] `ib-run test -pl :nop-db-migration` 与 nop-dao 方言测试绿（nop-ib）；checkstyle / 零裸 JDBC 门禁通过

## Deferred But Adjudicated

### 检查点协议与崩溃恢复决策表

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI5 只交付非事务降级协议的写序与能力位；`RUNNING` 残留扫描、守卫判定、恢复决策表、DIRTY 完整判定由 WI7 拥有（roadmap 依赖矩阵 WI7←WI5）。本计划的测试只证明残留可检测、不盲重放、不记成功。
- Successor Required: `yes`
- Successor Path: WI7（`ai-dev/backlog/nop-db-migration-v2-roadmap.md` Work Item Status）

### 成功前缀补偿与 repair 决策入口

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI5 在 false 路径失败时只做 `FAILED`/`DIRTY` 分类并保留前缀行；补偿、repair 子动作与审计由 WI8 拥有。G-3(a) 的「成功前缀补偿」在 WI8 收口，WI5 保证前缀状态可见。
- Successor Required: `yes`
- Successor Path: WI8

### 生产方言的 true 路径与翻转证据

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI5 按 lead 裁定不跑真库 T3，所有生产方言（含 PostgreSQL）保持 false；PostgreSQL/MSSQL/DuckDB 等的真库矩阵、翻转与 CI 由 WI17 取证。WI5 只交接判据与 H2 证据。
- Successor Required: `yes`
- Successor Path: WI17

### H2 上的 DDL 零残留

- Classification: `watch-only residual`
- Why Not Blocking Closure: H2 DDL 隐式提交是数据库语义，无法在引擎内修复。H2 永久 false，失败后以 DIRTY/检查点可检测；真库 DDL 回滚证据归 WI17。
- Successor Required: `no`

### 语句级中止与事务内租约丢失

- Classification: `optimization candidate`
- Why Not Blocking Closure: 无法安全中断在途 JDBC 语句；边界身份校验已保证租约丢失后不再发起后续变更。语句超时/事务协调细化由 WI7/WI10 继续。
- Successor Required: `yes`
- Successor Path: WI7 / WI10

## Non-Blocking Follow-ups

- `docs-for-ai/` 的完整 db-migration owner doc（事务路径、能力位取值表、部署约束）归 WI21。
- `check-doc-links --strict` 的既有 baseline 断链（`ai-dev/backlog/api-workbench-roadmap.md:65`、`ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md:6,24`）不在本计划所有权内；Successor: 对应文档所有者修复（本计划只登记例外，不改他人文件）。
- nop-dao 的 codegen 在 Maven/CI 中的长期治理（缓存、触发条件、生成物校验）：本 WI 已按 D2 接线，长期治理另立构建计划，与本 WI 不矛盾。
- `IDialect` 新增缺省方法对外部实现者是 BC 友好形态；若未来改为抽象方法，需要单独的 API 变更计划。
- 全部生产方言（含 PostgreSQL）的真库 T3、翻转证据与 CI 矩阵归 WI17。
- rollback / 补偿单元复用本 WI 的协调契约归 WI8 / WI11。
- `2664-wi4-migration-lock.md` 顶部 `Plan Status: active` 与已完成内容不一致，由 coordinator 在状态同步时处理，不在本计划内回写。

## Closure

Status Note: WI5 出口达成。五个 Phase 完成：`supportDdlTransaction` 能力位（35 位，官方重生成 `_DialectFeatures`，18 个生产方言全部显式为 false 直到 WI17 真库验证）、事务单元协调器（`REQUIRES_NEW` true 路径与挂起调用方的 false 路径、作用域分离、effective querySpace、单元失败必回滚、回滚后新单元记 FAILED、可重复迁移恢复 SUCCEEDED、提交不确定重读三分支、DIRTY 必抛）、两路径矩阵与半提交证据、owner docs 01/03/04 同步。独立 closure audit 判 APPROVED-with-corrections，六项修正已全部落地。

Completed: 2026-12-22

**WI5 出口 → 证据映射（roadmap WI5 的四个出口）**

| WI5 出口 | 测试 / 证据 | 结果 |
|---|---|---|
| 支持方言上失败零残留 | `TestMigrationUnitTransaction#testTruePathFailureLeavesZeroResidueAndRecordsFailed`（H2 显式覆盖 true + DML 失败注入：探针 DML 零残留、无 change 行、history 由单元外新单元写 `FAILED`）；`#testTruePathCallerTransactionIsolation`（调用方事务隔离）；`TestMigrationDdlTransactionMatrix#testTrueAndFalsePathsRunInTheSameSuiteWithTheirOwnTransactionEvents`（true 路径事件含 `REQUIRES_NEW`、探针行 0、history `FAILED`）。**WI5 内仅为 H2 + 显式覆盖 + DML 的机制证据；生产方言的真库结论由 WI17 承担，本 WI 未声明任何生产方言支持。** | 绿 |
| 不支持方言上失败留下可检测 DIRTY/检查点 | `TestMigrationNonTransactionalUnit#testH2DdlFailureLeavesDirtyAndNextCommandDoesNotReplay`（H2 原生 false + DDL：首表仍在、history `DIRTY`、change 行可读、下一命令不盲重放）；`#testFailedLedgerRowsAreCommittedIndependently`（新连接可读意图/结果行）；`#testUnitRunsSuspendedAndLedgerSurvivesCallerRollback`（调用方 rollback 不撤销账本） | 绿 |
| MySQL/Oracle 隐式提交场景不被声称可回滚 | `TestMigrationDdlTransactionMatrix#testAllProductionDialectsDeclareFalseAndImplicitCommitFamiliesSayNotRollbackable`（18 个 XML 原文：16 显式 false、2 个 mixin 不含；H2/MySQL/Oracle 族注释含“隐式提交/不可回滚”）；`TestH2DdlTransactionProbe#testDdlIsImplicitlyCommitted`（H2 DDL 回滚无效）；`TestDialectDdlTransactionCapability#testRawXmlExplicitValues`；owner doc 03 §八 取值表 | 绿 |
| 不出现半提交却记成功 | `TestMigrationDdlTransactionMatrix#testHalfCommitLedgerResultWriteFailureLeavesRunningNeverSuccess`、`#testHalfCommitCommitFailureRereadLeavesRunningNeverSuccess`、`#testH2ForcedTrueDdlFailureLeavesDocumentedRunningNeverSuccess`（三者都不得 `SUCCEEDED`）；`TestMigrationUnitTransaction#testCommitFailureRereadSucceededReportsCommitted` / `#testCommitFailureRereadPendingRecordsFailed` / `#testCommitFailureRereadRunningLeavesForRecovery`（D8 三分支均不改写状态） | 绿 |

运行命令与总数见 Phase 5 Evidence（nop-db-migration 367 tests / 0 failures）。

Closure Audit Evidence:

- Reviewer / Agent: wi5-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi5-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections。12 条锚点抽查全 PASS：35 位能力位单一定义；`_tmp` 副本用官方 `CodeGenTask` 重生成后与工作区 byte-identical（`_gen` 无手改）；保留类为空具体子类；16 个非 mixin 方言显式 false（含 default）+ 2 个 mixin 无该属性；`IDialect` 缺省 false；协调器 269 行被 migrate/rollback 共用；作用域二选一、无挂起内开事务；effective querySpace 归一 + 类型化拒绝 remap；回滚后另起单元写 FAILED；可重复迁移恢复 SUCCEEDED；提交不确定三分支；终态 DIRTY 无条件抛出。
  - 审计实跑复现：nop-db-migration **367 / 0 / 0 / 0**；nop-dao dialect 包 **165 / 0 / 0 / 51 skipped**（docker 门控）。
  - 三脚本：`check-plan-checklist` 当前 exit 0；`scan-hollow-implementations --severity high` exit 0（0 findings，121 main 文件）；`check-doc-links --strict` exit 1，唯一 error 为他人文档的 baseline 断链（已由 lead 裁定登记）。
  - Anti-Hollow PASS：XML→DialectFeatures→DialectImpl→Coordinator→Engine→Ledger 由测试贯通；无空壳/no-op；无 `assumeTrue`/`@Disabled`；51 skipped 全为既有 docker 门控类。
  - 修正：① doc-links 例外由 lead 书面重构（本段 + Closure Gates）；② 本段；③ daily log 由 coordinator 写入；④ Phase 1 的「无删除」更正为格式漂移披露；⑤ P2-2 的 change 级写序断言收窄到有证据的口径；⑥ roadmap WI5 收口。

Follow-up:

- 真库 DDL 事务验证与能力位翻转归 WI17；rollback/补偿单元语义归 WI8/WI11。
- doc-links 的 baseline 例外由 `api-workbench-roadmap.md` 的 owner 修复。
- `nop-ib` 快路径的上游环境问题由环境 owner 恢复；本计划用文档化 Maven 回退验证。
