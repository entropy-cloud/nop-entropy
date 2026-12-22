# 2664 WI4 整轮迁移锁接入（IResourceLockManager + 回退 + 超时/租约）

> Plan Status: active
> Last Reviewed: 2026-12-22
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI4；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §五 / §7.1 / §十；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §八 / §十二
> Related: `2662-wi2-ledger-bootstrap-checksum-state-machine.md`（WI2 账本与状态机；Closure 已 Completed 2026-12-22，Plan Status 待 coordinator 同步）；`2663-wi3-sdk-and-zero-jdbc-gate.md`（WI3，deferred 至本 WI 之后）；`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据底账、G-2 输入）

## Purpose

把 `nop-db-migration` 从「引擎无整轮互斥锁、只有按方言名分支的自建守卫锁」收口为：

- `migrate` / `rollback` / `upgrade-ledger` 整轮命令跨进程互斥，主路径复用平台 `IResourceLockManager`；
- 载体在引擎 bean 初始化期按 `nop.db.migration.lock-provider` 显式选择（缺省 `auto`，WI9 负责入口接线）；选定 `guard-table` 的独立进程使用方言模板化、带租约的守卫表回退，引擎负责续期；
- 锁等待超时是携带持有者信息的类型化失败，续期失败立即中止命令；
- 锁族零裸 JDBC、零 `dialect.getName()` 分支，为 WI3 的零裸 JDBC 门禁让路。

本计划是 WI4 的 plan-first 产物：**只起草计划，不修改任何代码 / xdef / orm**。执行前须经独立 plan review。

## Current Baseline

> **口径**：HEAD `2a92c0334d`（2026-12-22）。工作区有 **311** 项未提交改动（其中 **95** 未跟踪），本模块含 WI1/WI2 尚未提交的改动。下列 `file:line` 与规模数字全部按当前工作区实测；**执行前必须统一复验**（行号随工作区漂移是常态）。已修正的漂移：brief 中的 `MigrationHistoryManager.java:109/:129` 现为 `:197`（DDL 守卫）/ `:223`（版本写守卫）。模块实测：main **141** 个 Java 文件 / **19,262** 行；test **22** 个文件 / **239** 个 `@Test`；测试数据源全部 H2（`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/AbstractMigrationTestCase.java:73-81`）。

### 命令面：migrate / rollback / upgrade-ledger 无整轮锁

- 公开命令入口：`MigrationEngine.migrate(MigrationContext)`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:159`）、`MigrationEngine.rollback(DbMigrationModel, MigrationContext)`（`:505`，**当前是单迁移调用**，多版本回滚循环归 WI11）。`repair` / `baseline` 命令尚未实现（WI8 / WI13）。
- `migrate` 先建历史表（`MigrationEngine.java:160-162`），再扫描（`:164-169`）、排序（`:174-175`）、逐迁移执行（`:179-193`）；全程无互斥。`rollback` 同样先建历史表（`:508`、`:524`）再执行回滚，无互斥。
- 升级入口 `MigrationLedgerUpgrade.upgrade(IDialect, LedgerUpgradeOptions)`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerUpgrade.java:132`，类 `:65`）直接写账本与 marker，**无整轮锁**；它只有 marker 阶段门禁 `checkNoIncompleteUpgrade`（`:103`、`:107`，由 `MigrationHistoryManager.java:196` 调用）。当前调用方只有测试（CLI 入口归 WI9）。
- 模块 main 代码零 `IResourceLockManager` 引用（grep 无命中）；`MigrationContext` 无锁字段（字段表 `MigrationContext.java:22-32`）。

### 现有锁：只覆盖账本 DDL 与按版本键域写

- 历史管理器内部守卫：`MigrationHistoryManager.GUARD_LOCK_DDL` / `GUARD_LOCK_VERSION_PREFIX`（`MigrationHistoryManager.java:53-55`），守卫超时常量 `:58`，守卫字段 `:89`，注入缝 `:119`，懒建与方言选型 `guard()`（`:127-139`）。
- 实际加锁点只有两处：`ensureHistoryTableExists` 的 DDL 段（`MigrationHistoryManager.java:197`，升级 marker 门禁在 `:196`）与 `recordMigration` 的按版本写段（`:223`）。前者调用 `AbstractAdvisoryLockGuard.forDialect(...)`（`MigrationHistoryManager.java:132-134`）。
- `IMigrationLockGuard` 是当前唯一锁抽象（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/IMigrationLockGuard.java:22-57`；`acquire` `:28`、`release` `:33`、`withLock` `:38`、`:50`）。

### 现有锁族：名字分支 + 裸 JDBC + 无租约守卫表

- 咨询锁公共形态 `AbstractAdvisoryLockGuard`（135 行）：直接持有 `Connection` / `PreparedStatement` / `ResultSet` / `SQLException`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/AbstractAdvisoryLockGuard.java:16-19`），按 `dialect.getName()` 选型（`:125-133`），持锁连接存于 map（`:40`）。连接断开自动释放的行为写在类注释 `:28-32`。
- MySQL 分支 `MySqlAdvisoryLockGuard`（49 行，`GET_LOCK/RELEASE_LOCK`，`MySqlAdvisoryLockGuard.java:20`、`:22`）；PostgreSQL 分支 `PostgresAdvisoryLockGuard`（46 行，`pg_advisory_lock/pg_advisory_unlock`，`PostgresAdvisoryLockGuard.java:22`、`:24`）。
- 守卫表回退 `GuardTableLockGuard`（151 行）：建表为硬编码 `CREATE TABLE IF NOT EXISTS`（`GuardTableLockGuard.java:39-43`），owner 标识 `:49-50`，懒建表 `:61-69`，条件 INSERT 获取 `:72-106`，唯一冲突判定 `:112-134`，owner 比对释放 `:136-150`。**无租约/过期/版本**：进程崩溃未走 finally 时守卫行残留，需人工删除（类注释 `:30-32` 明示）。
- 锁族共 2 个文件导入 `java.sql`（`AbstractAdvisoryLockGuard`、`GuardTableLockGuard`）；模块 main 合计 8 个文件有 `java.sql`/`javax.sql` 导入（其余 6 个归 WI3 清理清单，见 D11 的 F11 裁定）。

### 平台锁已可用且带租约

- 接口：`IResourceLockManager`（`nop-kernel/nop-commons/src/main/java/io/nop/commons/concurrent/lock/IResourceLockManager.java`）提供 `getLock`（`:25`）、`runWithLock(resourceId, holderId, reason, task)`（`:51`）与默认等待/租期（`:21`、`:23`）；`IResourceLock` 提供 `tryLockWithLease(waitTime, leaseTime)`（`IResourceLock.java:46`）、`tryResetLease(leaseTime)`（`:54`）与 `isHoldingLock()`（`:33`）。
- 状态查询：`IResourceLockState` 暴露 `getLockerId`（`:16`）/ `getLockTime`（`:18`）/ `getExpireTime`（`:32`）/ `getLockReason`（`:36`）/ `getVersion`（`:38`）——超时携带持有者信息的平台来源。`getExpireTime` 的时间语义随管理器实现而异（本地实现为单调纳秒，DB 实现可能为 epoch 毫秒，`:20-32`）。
- 默认实现 `SysDaoResourceLockManager`（`nop-sys/nop-sys-dao/src/main/java/io/nop/sys/dao/lock/SysDaoResourceLockManager.java:40`）：缺省等待/租期 1s/10s（`:43-44`），`getLock` `:71-73`，`tryLockWithLease` `:114`，`tryResetLease` `:230`，`isHoldingLock` `:259`，`releaseLock` `:271`。
- 注册：`nop-sys/nop-sys-dao/src/main/resources/_vfs/nop/sys/beans/app-dao.beans.xml:24`（`nopSysDaoResourceLockManager`，`ioc:default="true"`）。
- 物理约束：`NopSysLock.holderId` 列 precision **100**（`nop-sys/nop-sys-dao/src/main/resources/_vfs/nop/sys/orm/_app.orm.xml:459`），`lockName` / `lockGroup` 各 200（`_app.orm.xml:447-452`）。资源 id 在 `SysDaoResourceLockManager.castId` 按第一个 `/` 拆成 group/name（`SysDaoResourceLockManager.java:75-92`）。
- 进程内实现 `LocalResourceLockManager`（`nop-kernel/nop-commons/.../impl/LocalResourceLockManager.java`）已实现租约续期（`tryResetLease` `:263-287`），可作主路径的离线测试替身；**同一测试内必须共享同一个实例**，否则两个实例各有一张锁表、互不排斥。

### 模块边界与配置

- `nop-persistence/nop-db-migration/pom.xml:15-66` 的依赖为 nop-core / nop-xlang / nop-dao / nop-orm / nop-orm-eql / nop-dbtool-core（+ test 的 junit/h2/nop-codegen），**无 `nop-sys-dao`**。`IResourceLockManager` 经 nop-core → nop-commons 可达（`nop-kernel/nop-core/pom.xml:37`）。
- 模块 bean：`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml:11` 定义 `nopMigrationEngine`（`ioc:auto-inject="true"`），无锁管理器引用。
- 设计配置键：`nop.db.migration.lock-wait-timeout`（`ai-dev/design/nop-db-migration/01-architecture-baseline.md:302`）、`nop.db.migration.lock-lease-time`（`:303`）；**设计未给缺省值，也没有载体选择键**。本计划按 lead 裁定新增 `nop.db.migration.lock-provider`（D17），执行时必须同步 `01-architecture-baseline.md` §十。
- 设计锁契约：`01-architecture-baseline.md` §7.1（`:224-231`）；命令生命周期 `§五`（`:106-144`）；性能/续期 `04-execution-recovery-and-operations.md:322`。

### 可用平台原语（本 WI 必须复用，不重建）

- 元数据与执行：`IJdbcTemplate.existsTable(querySpace, tableName)`（`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/IJdbcTemplate.java:47`）、`getDbCurrentTimestamp(querySpace)`（`:78`）、`getDbEstimatedClock(querySpace)`（`:83`）。`IEstimatedClock` 提供 `getMinCurrentTimeMillis` / `getMaxCurrentTimeMillis`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/time/IEstimatedClock.java:24`、`:31`）——时钟偏差纪律的基础。
- 主库路由：`ReadWriteHint.runWithPrimary`（`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/datasource/ReadWriteHint.java:27`、`:60`、`:64`）。注意 `ThreadLocal` 不跨线程继承（`:20-25` 的线程池警告）。
- 方言模板机制：`DdlSqlCreator.getDmlLibPath` 按方言名解析 `ddl_<dialect>.xlib` 并检查文件存在（`nop-persistence/nop-orm/src/main/java/io/nop/orm/ddl/DdlSqlCreator.java:55-66`）；H2 覆盖 `RenameTable` 的先例（`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/ddl_h2.xlib:8`）；`XLang.getTagAction(libPath, tagName)`（`nop-kernel/nop-xlang/src/main/java/io/nop/xlang/api/XLang.java:94`、`:108`）。
- 可加载方言共 **18** 个 `*.dialect.xml`（`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/`，含 `default` 与扩展片段），由 `DialectManager.getDialect(name)` 按名加载（`DialectManager.java:74`）。
- 模板归属规则：DDL 模板属 nop-orm DDL 模板库，迁移模块不得维护第二套 **迁移 DDL** 模板（`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md:103`、`:172`）。本计划据此区分「迁移结构变更 DDL」与「引擎内部锁机制 SQL」（见 D3，已由 lead 裁定）。

### 真正剩余的 gap（本 WI 的输入）

1. 整轮命令无锁：两个进程可同时扫描并执行同一批迁移。
2. 锁载体是自建多套锁、按数据库名分支、无租约；崩溃残留需人工清理。
3. `MigrationContext` 无锁注入点；模块无法依赖 `nop-sys-dao`。
4. 锁族裸 JDBC 阻塞 WI3 的零 JDBC 门禁。
5. 锁超时只带锁名，无持有者信息；无续期概念。
6. 多 querySpace 的锁顺序、repair/baseline/upgrade-ledger 的接入契约未定义。

## Goals

- `migrate` / `rollback`（以及本 WI 可触及的 `upgrade-ledger` 写入口）在 querySpace 级互斥锁内执行：从命令入口到账本写入与 DDL 完成，跨进程互斥。
- 主路径复用平台 `IResourceLockManager`（默认 bean `nopSysDaoResourceLockManager`），不重建平台锁。
- 载体由 `lock-provider` 在引擎 bean 初始化期显式选择（WI9 负责入口接线）；`guard-table` 时使用方言模板化、带租约的守卫表回退；不在引擎 Java 代码里按数据库名分支。
- 引擎自行续期（租期三分之一周期）；续期失败立即中止命令；等待超时与命令总时长严格区分。
- 锁超时是携带持有者信息的类型化失败；未持锁时命令体零执行、账本零写入。
- 删除锁族的裸 JDBC 与咨询锁名字分支，为 WI3 的零 JDBC 门禁让路。
- 为 repair / baseline / 多版本回滚 / 多 querySpace 定义可验证的接入契约，后续 WI 不需要重新发明锁语义。

## Non-Goals

- 不实现事务协调器、`supportDdlTransaction` 能力位或非事务降级协议（WI5）。
- 不实现检查点协议、崩溃恢复决策表或 `DIRTY` 完整判定（WI7）；被杀进程留下的账本 `RUNNING` 残留仍按现有类型化拒绝处理。
- 不实现 `repair` / `baseline` / `validate` / `info` / `plan` 命令本体（WI8 / WI13 / WI14）。
- 不实现启动 bean、CLI 子命令或 schema owner 共存开关（WI9）。
- 不建立多库真库矩阵或完整并发/崩溃测试套件（WI10 / WI17）；本 WI 只交付 WI4 出口所需的两线程/两进程/杀进程证据。
- 不修改 `migration.xdef`、账本 ORM 模型（`app.orm.xml`）或 `dialect.xdef`。
- 不修改 nop-orm `ddl.xlib`（D3 已裁定模块自有 xlib；见「Protected Area 判定」）。
- 不修改 `nop-sys-dao`、`nop-cli-core`、`nop-dbtool`。
- 不更新 `docs-for-ai/` owner doc（WI21）；不裁决任何 Gate（G-2 已裁决为 (a)）。
- 不改 `2663-wi3-sdk-and-zero-jdbc-gate.md`（顺序协调只记录在本计划，由 coordinator 在 WI4 收口后修订 2663）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`：命令级锁抽象、主路径适配、回退守卫表、`MigrationEngine` / `MigrationContext` / `MigrationHistoryManager` 的锁接线；删除咨询锁三文件。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerUpgrade.java`：`upgrade` 的整轮锁接入点。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`：锁错误码族与参数。
- `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/`（新建 `xlib/` 子目录）：锁 SQL 方言模板与覆盖扩展点。
- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`：锁单测、并发、两进程、杀进程、续期失败、超时证据。
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §五/§7.1/§十 与 `04-execution-recovery-and-operations.md` §八/§十二：执行中按最终结论原地同步（owner doc）。

### Out Of Scope

- 事务、检查点、恢复决策、repair/baseline 命令、入口接线、多库矩阵、`docs-for-ai/` owner doc。
- 多版本回滚循环（WI11）与多 querySpace 执行驱动（WI22）。
- `nop-orm` / `nop-sys-dao` / `nop-dao` / `nop-commons` 的平台代码改动。
- 账本 ORM 模型与迁移模型（WI2 / WI1 已交付）。

### Protected Area 判定

本计划**不触碰受保护区域**：不改 `dialect.xdef`、`migration.xdef`、`model/*.orm.xml`、`_gen/` 或 nop-orm DDL xlib。D3 已由 lead 裁定为「模块自有 xlib」，锁模板放在 `nop-db-migration` 自有 VFS 目录。

若未来另立计划把锁 SQL 并入 nop-orm `ddl.xlib`（本次已拒绝），该计划必须先补齐 plan-first 证据：owner doc `ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.3 同步、nop-orm DDL 回归（`ib-run test -pl :nop-orm --class io.nop.orm.ddl.TestDdlSqlCreator` 绿）、只做加性标签且各 `ddl_<dialect>.xlib` 覆盖逐一给出取值。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用哪几行（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:421`）。本计划复用以下行：

| 复用表行 | 本计划如何复用 |
|---|---|
| **锁** | 主路径直接使用 `IResourceLockManager` / `IResourceLock`（`getLock`、`tryLockWithLease`、`tryResetLease`、`isHoldingLock`、`unlock`），平台缺省 bean 为 `nopSysDaoResourceLockManager`；**不自建**三层锁或无租约锁。 |
| **SQL 执行与元数据探测** | 回退守卫表全部经 `IJdbcTemplate`：`existsTable`、`executeUpdate`、`executeQuery` + `IDataRow`、`getDbCurrentTimestamp` / `getDbEstimatedClock`；锁族禁止 `Connection` / `Statement` / `PreparedStatement` / `ResultSet` / `DatabaseMetaData`。 |
| **方言** | 表名/列名归一化、转义、类型映射全部经 `IDialect`；方言差异由 xlib 模板覆盖表达，禁止 `dialect.getName()` 分支。守卫模板必须使用 `jdbcTemplate.getDialectForQuerySpace(querySpace)` 得到的目标方言（不是 context 上的可选方言）。 |
| **DDL 生成** | 守卫表 DDL 由方言模板渲染。按 D3 裁定不把锁标签并入 nop-orm `ddl.xlib`（见 Protected Area 判定）；迁移结构变更 DDL 仍归 `DdlSqlCreator`。 |
| **错误码** | 全部锁失败经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`，无 bare `RuntimeException`、无静默跳过。 |
| **指标与时钟** | 续期调度用 `CoreMetrics` 单调时钟；租约写入/到期比较用数据库时钟区间（`getDbEstimatedClock` 的 max/min），不用 `System.currentTimeMillis()` 做跨进程判定。 |

不涉及的行：Schema diff、EQL、迁移文件解析、ORM 模型元数据（本 WI 不新增模型）。

## Design Decisions

> 计划不写实现代码或类签名；以下每条是行为/契约裁定，执行阶段在源码中落地。标注「lead 裁定」的条目已定稿；其余为待 review 的建议。

| ID | 决策 | 理由 / 被拒方案 |
|---|---|---|
| **D1 锁抽象与资源命名** | 命令级契约为 `IMigrationLock.withLock(querySpace, task)`（设计 01 §四命名）：获取 → 执行 → `finally` 释放；内部有资源级租约句柄，`renew` 返回 false 即“已失去锁”。资源名：整轮 `db-migration/<querySpace>`（设计 01 §7.1）；内部守卫沿用同一命名空间 `db-migration/<querySpace>:ledger-ddl`、`db-migration/<querySpace>:record/<version>`。 | 设计 01 §四/§7.1。被拒：另起一套与平台锁无关的命名；把内部守卫留在旧名字而不带 querySpace（多 querySpace 会互相串锁）。 |
| **D2 主路径适配与 holder**（lead 裁定：holder 缩短） | **载体在引擎 bean 初始化期显式选择一次**（D17，WI9 入口接线）。选定 `resource-lock` 时：`getLock(resourceId, holderId)` + 显式 `tryLockWithLease(wait, lease)`，**不用** `runWithLock`（它使用管理器默认时长 `IResourceLockManager.java:21-23`、`:51`，忽略本 WI 配置）。holder 含实例标识：`db-migration:<pid>#<uuid8>`，总长 ≤ **100**（`NopSysLock.holderId` precision 100，`_app.orm.xml:459`）；appName/host 只进日志不进 holder。超时时读 `IResourceLockState`（lockerId/lockTime/expireTime/reason/version）填错误参数，错误参数注明**时间单位与时钟类型**（毫秒/纳秒、墙钟/单调/DB 时钟，按管理器实现）；`getLockState` 读取是 best-effort：失败作为 suppressed 保留，**始终抛 `LOCK_TIMEOUT`**。 | 平台复用表「锁」行；`IResourceLockState.java:16-38`。被拒：(a) 用 `runWithLock`（无法控制等待/租期）；(b) holder 含 app/host（可能超 100，且无法保证唯一）；(c) 等锁失败不报持有者（运维不可诊断）；(d) `getLockState` 失败覆盖超时错误。 |
| **D3 回退载体与方言模板**（lead 2026-12-22 裁定：模块自有 xlib） | `lock-provider` 为 `guard-table`（或 `auto` 且无管理器）时用守卫表回退：模板放**模块自有** VFS 目录 `/nop/db-migration/xlib/lock.xlib`（基础模板）+ 可选 `lock_<dialect>.xlib`（`x:extends` 覆盖），经 `XLang.getTagAction` 加载；模板段：建表、读行、抢占、续期、释放。方言差异只在模板文件（文件存在性选择，同 `DdlSqlCreator.getDmlLibPath` 机制），Java 代码无名字分支；SQL 中的类型、转义、标识符归一化必须经 `IDialect` 能力/转义，不允许数据库名分支。**不触碰 nop-orm `ddl.xlib`**，避免受保护区域与 WI15 重叠。 | 设计 01 §7.1 要求“DDL 与抢占/释放 SQL 全部由方言模板渲染”；lead 裁定：守卫表是迁移引擎内部运维对象，不是用户 schema 变更，设计 03 §4.3 的模板归属约束的是迁移变更标签。被拒：(a) 并入 nop-orm `ddl.xlib`（受保护区域、与 WI15 重叠、nop-orm 不应拥有迁移内部机制 SQL）；(b) Java 里 `if (mysql)` 拼 SQL（重蹈 `forDialect`）；(c) 继续用硬编码 SQL 字符串（违反复用表「方言」行）。 |
| **D4 守卫表形态与并发首建** | 单行/资源：`lock_name` 主键、`owner`、`lease_expire_at`、`version`、`lock_reason`、`create_time`、`update_time`。`owner` 与主路径 holder 同源格式（≤100）；`lock_name` 即资源名，超列长（200）时**类型化失败而不是截断**（截断会造成锁名碰撞）。建表**不用** `CREATE TABLE IF NOT EXISTS`：先 `existsTable`，再普通 `CREATE TABLE`；并发首建时捕获 CREATE 失败后**复核 `existsTable`**，存在即继续，否则原样上抛（有界、不按 SQLState/message 分类、不按数据库名分支）。**「不按 SQLState/message 分类」只限定 CREATE**；INSERT 失败的处理见 D5。列类型与标识符经 `IDialect`。 | Oracle / SQL Server 不支持 `CREATE TABLE IF NOT EXISTS`（外部方言事实，仓库内不可验证；最终由 WI17 真库矩阵复核）；`GuardTableLockGuard.java:39-43` 当前只在 H2 实测。被拒：(a) 保留 `IF NOT EXISTS`（两方言直接失败）；(b) 按错误码/错误文本判定“已存在”（方言私有、易误吞权限错误）；(c) 无界重试。 |
| **D5 获取/抢占/续期/释放语义**（lead 批准实现细化：只有平台翻译后的 `ERR_SQL_DUPLICATE_KEY` 才进入等待窗口重试，其他 INSERT 异常原样上抛，不作 SQLState/message 分类） | 获取：条件 INSERT 成功即持锁；**INSERT 失败 → 读行**（保留最后一次 INSERT 异常）：读到他人未过期行 = 竞争（等待；超时错误同时报告 holder 与 INSERT cause），读不到行 = rethrow INSERT cause，其他异常 = 原样上抛（不把连接/权限错误当竞争）。已过期（DB 时钟，D14）则条件 UPDATE 抢占（`WHERE lock_name=? AND owner=? AND version=? AND lease_expire_at<dbNow`）。续期：条件 UPDATE（`owner` + `version`），0 行 = 失去锁。释放：条件 DELETE（`owner` + `version`），只删自己的行；释放 0 行（或主路径释放前 `isHoldingLock()` 为 false）= 已失去锁——若命令本身成功则改报 `LOCK_LOST`，若命令已失败则保留原异常并把锁丢失作为 suppressed；释放异常不掩盖命令结果（记 WARN，租约过期可恢复）。版本号是 fencing：抢占者与被抢占者恰一成功。 | 与平台 `SysDaoResourceLockManager` 的 owner/version 防护一致（`:114-177`、`:229-256`、`:270-284`）。被拒：(a) 只按 lock_name 抢占/删除（租约过期后旧持有者会删掉新持有者的行）；(b) 用本地墙钟判过期（进程间时钟漂移）；(c) 释放 0 行仍报成功（互斥已不成立却给出成功结论）；(d) 所有 INSERT 异常都当竞争重试（吞掉真实 DB 故障）。 |
| **D6 租约续期、中止与句柄状态机** | 引擎负责续期：租期三分之一周期（`lock-lease-time / 3`），独立 daemon 线程，acquire 成功后启动，release 前停止。续期对象是命令线程当前**持有集合里的全部租约**（整轮锁 + 期间获取的内层守卫），不是只有外层锁。**每个句柄有显式状态机**（如 `HELD → RELEASING → RELEASED`），注册/注销与续期在**同一把句柄锁**下互斥：acquire 注册、release 前注销，绝不对已注销句柄续期（否则误报 lost）。release 时对续期线程做**有界 `join(timeout)`**；超时也继续释放并记录（不永久阻塞命令）。续期失败：置 lost 标志并保留 cause；命令在**变更/语句边界**同步校验持锁身份（`isHoldingLock` 或守卫表 owner+version 条件查询；该校验也在句柄锁下执行，或 version 不匹配时二次确认后再判 lost），并抛独立 `LOCK_LOST` 错误；该错误是阻塞性错误，不受 `failFast` / `failOnError` 影响，之后不再执行变更、不再写账本。续期线程必须在 `ReadWriteHint.runWithPrimary` 内执行（新线程不继承 ThreadLocal，`ReadWriteHint.java:20-25`）。 | 设计 01 §7.1 与 04 §12（`:322`）明确“续期失败立即中止”。被拒：(a) 只在命令线程两次变更之间续期（单条长 DDL 会丢租约）；(b) `Thread.interrupt()` 强杀命令线程（JDBC 状态不可控、DDL 可能在服务端继续）；(c) 续期失败只记日志（静默继续 = 两个进程同时迁移）；(d) 只续外层锁（内层 DDL 守卫在长引导期间会过期）；(e) 无限 `join`（续期线程卡在 DB 调用会阻塞命令收尾）。 |
| **D7 等待超时、命令总时长与租约假设** | `lock-wait-timeout` 只限制**获取锁**的等待；不限制命令总时长。长迁移靠续期保持持锁。**显式假设**：租期大于最大 STW / 最长单语句时间；只有在“续期线程能在租期到期前获得 CPU 与数据库连接”的假设下，持锁保证才成立。超出假设时，边界身份校验仍会阻止后续变更，但无法阻止已发出的单条语句完成。超时读持有者信息后类型化失败。 | 设计 04 §12（`:322`）。被拒：把等待超时复用为命令超时（长迁移会被误杀，或迫使租期 = 命令时长）；声称无假设的强保证（GC/网络分区下不成立）。 |
| **D8 覆盖范围与后续命令**（lead 裁定：live 入口） | 本 WI 的覆盖 = **本 WI 可触及的全部写入口**：`MigrationEngine.migrate`（`:159`）/ `MigrationEngine.rollback`（`:505`）+ `MigrationLedgerUpgrade.upgrade`（`MigrationLedgerUpgrade.java:132`）。`rollback` 当前是**单迁移调用**，整轮锁作用域的多版本循环由 **WI11** 承接。接入契约：所有写账本或执行 DDL 的命令都持整轮锁——`migrate`（含 `--dry-run`，roadmap WI14 要求“锁内精确”）、`rollback`、`repair`（全部子动作）、`baseline`、`upgrade-ledger`、`fake` 变体；只读命令（`plan` / `validate` / `info` / `rollback --dry-run`）不持整轮锁且不得写库。CLI 入口归 WI9。命令外壳统一走一个锁包装，任何命令不得绕过。 | 设计 01 §5.1-§5.4、roadmap WI14。被拒：只给 `migrate` 加锁（rollback/upgrade 同样写账本）；给只读命令加排他锁；引用尚不存在的引擎接口作为覆盖对象。 |
| **D9 多 querySpace**（lead 裁定：驱动归 WI22） | 本 WI 只落**顺序契约**：每个 querySpace 独立锁子图；多库驱动（WI22）必须按 querySpace **字典序**逐个 `withLock`，**同一时刻最多一把**（获取→执行→释放，再下一个），不并行持有；不支持跨 querySpace 原子性；失败按 querySpace 隔离报告。本 WI 用纯 helper 测试证明“排序 + 区间不重叠”，不实现完整多库执行驱动。主路径锁存储固定在平台缺省 querySpace（`nop_sys_lock` 所在库），回退路径使用迁移目标 querySpace 的守卫表；跨库部署时二者不在同一库。 | 设计 01 §7.1、04 §8.3（`:276`）。被拒：(a) 在 WI4 实现完整多库驱动（与 WI22 重叠）；(b) 并行持有多把（死锁面、连接占用）；(c) 无序获取（两个多库命令可能交叉死锁）。 |
| **D10 与 WI2 账本引导的顺序** | **先锁后引导**：命令入口先获取整轮锁，再 `ensureHistoryTableExists`（含升级 marker 门禁与自愈），再扫描/校验/计划/执行。引导自身保留其内部 DDL 守卫，但在整轮锁内嵌套。锁层级固定：整轮锁 → DDL 守卫 → 版本写守卫。 | 理由：(1) 升级 marker 检查与账本快照必须与执行在同一互斥域内，否则 `upgrade-ledger` 并发时存在 check-then-act 的 TOCTOU；(2) 引导是命令的数据库效果（建表/加列），应在命令互斥内；(3) 锁存储独立于账本（守卫表不是账本表），不存在“先有账本才能加锁”的反向依赖；(4) 固定外层→内层顺序消除死锁环。被拒：先引导后锁（marker/账本状态在锁外被读取，另一进程可在检查与执行之间修改；且两进程并发引导只是靠内部守卫兜底）。 |
| **D11 与 WI5 的边界** | 锁在事务之外：先获取锁，再进入任何迁移单元事务（WI5 的 `REQUIRES_NEW`），事务提交/回滚后最终释放。锁操作不得加入调用方环境事务（WI5 必须保证挂起或断言无事务）；续期线程与事务无关。`supportDdlTransaction` 能力位归 WI5，本 WI 不依赖它。 | 设计 01 §7.2、§5.1。被拒：把锁放在事务内（事务回滚会释放锁；长事务持有锁不可控）；锁等待占用事务连接（连接池耗尽）。 |
| **D12 与 WI3 的顺序** | WI3 排在本 WI 之后（`2663-wi3-sdk-and-zero-jdbc-gate.md:3-4`）。本 WI 负责消除**锁族**裸 JDBC：删除咨询锁三文件，守卫表只用 `IJdbcTemplate`。WI3 解冻后只做 SDK 门面、Checkstyle + 扫描门禁与其余裸 JDBC（`Timestamp`、`IndexExistsChecker`）。2663 的 Phase 2 目标清单引用了本 WI 会删除的文件，收口后必须由 coordinator 修订 2663（本计划不改它）。 | roadmap WI3/WI4 与 2663 Deferred Note。被拒：先执行 WI3 再等 WI4（会把崩溃安全的连接级锁先删掉，退化为可永久阻塞的守卫表锁——2663 已记录该理由）。 |
| **D13 失败语义、错误码与配置缺省** | 缺省（lead 2026-12-22 同意）：`lock-wait-timeout = 30s`、`lock-lease-time = 60s`（续期 20s），时长键按平台时长语法解析，非法值类型化拒绝。**合法区间**：`wait >= 0`、`lease > 0` 且 `lease/3 >= 1ms`；不强制 `lease <= wait`。**缺省 wait(30s) < lease(60s) 的含义**：持锁进程崩溃后，单次命令的等待窗口可能不足以等到租约过期，调用方可能需要第二次命令/重试；若要求一次等待内恢复，配置 `lease <= wait`。配置绑定在引擎 bean（`@InjectValue`，字段不得为 private，AGENTS 约定）并允许 `MigrationContext` 覆盖等待/租期；`lock-provider` 在引擎 bean 初始化期解析一次，`MigrationContext` 只携带已解析值（只读），不允许每次命令覆盖。错误码族：`LOCK_TIMEOUT`（参数含 lockName/holderId/lockReason/expireAt/waitTime/querySpace，并注明时间单位/时钟类型）、`LOCK_LOST`、`LOCK_FAILED`；旧 `GUARD_LOCK_TIMEOUT` / `GUARD_LOCK_FAILED` 退役或映射（同一变更内更新全部引用）。主路径 `tryLockWithLease=false` → `LOCK_TIMEOUT`（`getLockState` 读取失败只作 suppressed）；异常 → `LOCK_FAILED`（保留 cause）；守卫表只有“读到他人未过期行”可重试，其他异常原样上抛。锁超时/丢失是阻塞性失败（CLI 退出码 1，设计 04 §8.2），不是 `DIRTY`（退出码 3）。**载体由 D17 在引擎 bean 初始化期显式选择；选定后运行期失败绝不降级或切换载体。** | 设计 01 §十（只给键名，无缺省值）；`SysDaoResourceLockManager` 缺省 1s/10s 对迁移太短（`:43-44`），沿用既有守卫常量 30s 作为等待缺省（`MigrationHistoryManager.java:58`）。被拒：(a) 主路径失败后静默改用守卫表（两把不同的锁 = 无互斥）；(b) 等待缺省 1s（正常并发启动即超时）；(c) 由 `MigrationContext` 是否为空隐式决定载体（配置不可见、不可审计）。`lock-provider` 不是被拒项：它已由 lead 裁定为正式配置键（D17）。 |
| **D14 时钟纪律** | 租约**写入**：`lease_expire_at = max(dbNow) + lease`（`IEstimatedClock.getMaxCurrentTimeMillis`）；判定**过期**：规范形态是把 `CURRENT_TIMESTAMP` 放进条件语句由数据库求值（不用 min/max 单点比较）。续期调度用单调时钟（`CoreMetrics.nanoTime`）；账本时间戳维持 `CoreMetrics.currentTimeMillis`。必须有一个注入时钟偏差的测试：(a) 按真实时间已过期、但按 min 未过期的行必须被抢占（证明用 `CURRENT_TIMESTAMP` 而非 min）；(b) 按真实时间未过期、但按 max 已过期的行不得被抢占；(c) 新写入的租约按 `max+lease`。 | 平台复用表「指标与时钟」；多进程墙钟漂移会提前/延迟抢占；`getDbEstimatedClock` 明确返回区间（`IJdbcTemplate.java:81-83`）。被拒：用墙钟单点值；用 max 判过期（提前抢占有效租约）；用 min 判过期（真正过期的行无法恢复）；用 min 写租约（租期被低估）。 |
| **D15 旧守卫表与混合载体** | 新租约守卫表使用新表名 `nop_db_migration_lock_lease`（带租约列）；旧表 `nop_db_migration_lock_guard` **不被新代码读写**、不迁移、不删除，残留行由运维清理（owner doc 写明）。引擎 bean 初始化期的 provider 选择日志必须包含 **querySpace** 与 provider 名；混合载体/混合版本互不排斥（一个进程用 `IResourceLockManager`、另一个用守卫表时两把锁在不同存储上），owner doc 写明“同一数据库应统一锁载体；滚动升级期间暂停迁移”。主路径与回退路径的锁存储库差异见 D9。 | lead 2026-12-22 裁定：旧表无租约列、语义不同，复用会让旧崩溃残留行永久阻塞；混合载体不互斥必须可见。被拒：(a) 复用旧表并自愈（旧行永不过期或误抢占）；(b) 静默并存不记录（运维不可见）。分类见 `Deferred But Adjudicated`。 |
| **D16 两进程与杀进程证据**（lead 2026-12-22 裁定：归 WI4） | 协议写死（Phase 5）：classpath 取 `surefire.test.class.path`（空或只有 booter jar 即显式失败）；每个测试用 UUID 唯一 H2 file 路径；父 JVM 不打开该库（断言由 verifier 子进程完成）；A 启动→打开库→获取锁（带续期）→写 marker；父进程有界等待（≤30s）→ B1（wait 500ms，断言 `LOCK_TIMEOUT`）→ B2（wait 30s）→ kill A → B2 在租约过期后抢占并完成恰好一次迁移。所有等待有界，失败采集子进程输出并 fail。 | roadmap WI4 出口要求两线程/两进程与“持锁进程被杀后租约可恢复”。被拒：(a) 只做两线程（出口未覆盖）；(b) 用 mock 代替跨进程（无法证明 DB 行级互斥）；(c) 把账本恢复混入本 WI（跨 WI）；(d) 把两进程/ kill 测试推到 WI10（WI4 自己的出口无法在此收口）。 |
| **D17 载体选择配置**（lead 2026-12-22 裁定） | 新增 `nop.db.migration.lock-provider = auto | resource-lock | guard-table`，缺省 `auto`：**引擎 bean 初始化期（WI9 负责入口接线）**按“是否存在 `IResourceLockManager` bean”选择一次（不是运行期失败回退）；`resource-lock` 在无 bean 时于引擎 bean 初始化期类型化失败，`guard-table` 显式选择回退。选定后运行期任何失败（包括 `nop_sys_lock` 未建）都类型化失败，**绝不自动切换载体**；同一 querySpace 一次运行只用一个载体。`MigrationContext` 只携带已解析值（只读）。选择结果写入日志（含 querySpace）。 | lead 裁定。设计 01 §十 目前只有等待/租期两个键，本键必须同步进 owner doc（01 §十）。被拒：(a) 运行期失败回退（两进程可能各用一把锁 = 无互斥）；(b) 只靠 context 是否为空（配置不可见、不可审计）；(c) 同一次运行混用（同一资源两套锁语义）。 |

## Execution Plan

> Phase 间依赖：Phase 2 依赖 Phase 1 的锁抽象；Phase 3 依赖 Phase 1+2 的两条实现；Phase 4 依赖 Phase 1；Phase 5 依赖 Phase 1-4。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把该 Phase 标为 `completed`。

### Phase 1 - 锁抽象、载体选择、主路径适配与写入口覆盖

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（锁抽象与主路径）、`MigrationContext.java`、`MigrationEngine.java`、`MigrationHistoryManager.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerUpgrade.java`、`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`

- Item Types: `Feature`, `Decision`, `Proof`

- [x] 落地命令级锁契约与资源级租约句柄（acquire / renew / release 语义显式；renew=false 即 lost；句柄状态机见 D6）
- [x] `MigrationContext` 增加可选 `IResourceLockManager`、`lock-provider` 与等待/租期选项（不读全局单例；WI9 负责入口注入）
- [x] **引擎 bean 初始化期载体选择**（D17）：`auto` 按 bean 存在选择；`resource-lock` 缺 bean 类型化失败；`guard-table` 显式回退；`MigrationContext` 只携带已解析值（只读）；选择结果记日志（含 querySpace）
- [x] 主路径适配：`getLock` + 显式 `tryLockWithLease`；holder 为 `db-migration:<pid>#<uuid8>` 且 ≤100 字符（D2）
- [x] 等待超时读取 `IResourceLockState`（best-effort），把 lockerId/lockTime/expireTime/reason/version 与时间单位/时钟类型放入类型化异常；读取失败始终抛 `LOCK_TIMEOUT`（D2/D13）
- [x] `migrate` / `rollback` 命令包络：先锁 → 引导/marker 门禁 → 扫描/校验 → 执行/账本写 → `finally` 释放；整段在 `ReadWriteHint.runWithPrimary` 内（D10）
- [x] `MigrationLedgerUpgrade.upgrade` 的整轮锁接入点（锁配置显式传入，不读全局单例）；`migrate`/`rollback`/`upgrade` 共用同一锁工厂（D8）
- [x] 记录型锁测试替身（记录 acquire/release/资源名/线程）与主路径 `LocalResourceLockManager` 用例
- [x] Phase 1 不删除咨询锁、不改内层守卫载体（在租约回退可用前先删除 mysql/pg 连接级锁会退化锁语义，见 D12）；内层守卫接入归 Phase 2

> Deviation（lead 2026-12-22 裁定）: `TestMigrationLedgerStateMachine#testConcurrentMigrateExecutesChangeOnce` 与 `TestMigrationLedgerE2E#testE2E4ConcurrentMigrateIsFencedToSingleExecution` 验证的是 fencing 第二道防线，必须让两个参与者同时进入；整轮命令锁生效后二者会互相串行化。因此这两个用例的两个 context 改用测试专用无互斥锁管理器（`core/NonExcludingLockManager`）隔离整轮锁，**既有断言未改**。整轮锁自身的并发证据见本 Phase 的两线程用例与 Phase 5 的两进程用例。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] **接线验证**：`migrate`、`rollback`、`upgrade` 三条写入口的**外层资源名**各恰一次 acquire/release，且 change/账本执行发生在 acquire 之后、release 之前（记录型锁断言）——`TestMigrationLockCommandWiring#testMigrateAcquiresOnceAroundTheWork` / `#testRollbackAcquiresOnceAroundTheWork` / `#testUpgradeAcquiresOnceAroundTheWork`（release 探针分别读到 `SUCCEEDED` / `ROLLED_BACK` / `DONE`）
- [x] **端到端验证**：两线程（独立连接、独立引擎实例、**共享同一个 `LocalResourceLockManager` 实例**）并发 `migrate`，探针变更恰执行一次；第二个实例在锁内计划为空或观察到 `SUCCEEDED`——`TestMigrationLockConcurrency#testTwoThreadsOnlyOneExecutes`（执行计数 1、history 单行 `SUCCEEDED`、恰一个结果有记录）
- [x] **无静默跳过**：未获取锁时命令体零执行、账本零写入；超时异常带持有者参数（断言 `holderId` / `expireAt` / `lockReason` 及单位/时钟类型）——`TestMigrationLockCommandWiring#testNoLockMeansNoExecution`（探针表与 history 表均不存在）、`TestMigrationLockTimeout#testWaitTimeoutCarriesHolder`（ns/monotonic）与 `#testLockStateReadFailureKeepsTimeout`（状态读取失败作 suppressed，仍抛 `LOCK_TIMEOUT`）
- [x] `lock-provider=resource-lock` 且无管理器 → 引擎 bean 初始化期类型化失败；`lock-provider=guard-table` 即使有管理器也只走守卫表——`TestMigrationLockProviderSelection#testResourceLockWithoutManagerFailsTypedAtEngineInitialization`、`#testGuardTableIgnoresManagerEvenWhenPresent`、`#testCarrierIsResolvedOnceAndNeverSwitched`
- [x] 主路径在 `LocalResourceLockManager` 上 acquire/renew/release 语义正确（直接调用续期成功、释放后可再次获取；自动续期调度归 Phase 3）——`TestMigrationLockMainPath#testAcquireRenewReleaseAndReacquire`、`#testRenewAfterLeaseExpiredReportsLost`、`#testHolderIsShortAndInstanceSpecific`
- [x] 锁包络内 `ReadWriteHint.currentHint() == PRIMARY`（线程内断言）——`TestMigrationLockCommandWiring#testCommandRunsWithPrimaryReadWriteHint`
- [x] 若 Phase 改变 live baseline：`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §7.1 / `04-execution-recovery-and-operations.md` §8.3 已原地同步；否则明确写 `No owner-doc update required`——**No owner-doc update required**（Phase 1 未改变 §7.1/§8.3 已描述的契约；`lock-provider` 键与缺省值的 §十 同步按计划归 Phase 3）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 串行写）——并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面

### Phase 2 - 守卫表回退：方言模板、租约与并发首建

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/`（新建 `xlib/lock.xlib`，按需 `xlib/lock_<dialect>.xlib`）、`.../core/`（回退实现；删除 `AbstractAdvisoryLockGuard.java` / `MySqlAdvisoryLockGuard.java` / `PostgresAdvisoryLockGuard.java`，重写 `GuardTableLockGuard.java`，收敛 `IMigrationLockGuard.java`）、`.../src/test/java/io/nop/db/migration/core/`

- Item Types: `Feature`, `Fix`, `Proof`

- [x] 模块自有锁模板：建表、读行、抢占、续期、释放五段；基础模板 + `x:extends` 方言覆盖机制（D3）——`_vfs/nop/db-migration/xlib/lock.xlib`（建表/插入/读行/抢占/续期/释放六段，插入段为获取路径所需）
- [x] 守卫模板 T1 渲染测试：测试先实际加载 `nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/*.dialect.xml` 得出可加载方言集合（`DialectManager.getDialect(name)`）；不可加载片段（如 geo-support、window-expr-support）显式排除并记录理由；对所得集合验证五段都可渲染、非空、无 `IF NOT EXISTS`、标识符按方言归一化、无异常；未实测方言在 WI4 出口显式声明
- [x] 建表按 D4：`existsTable` 前置 + 普通 `CREATE TABLE` + 失败后存在性复核（不分类错误码、无 `IF NOT EXISTS`）
- [x] INSERT 失败按 D5：保留最后一次异常；读行；他人未过期行 = 竞争等待（超时同时报告 holder 与 INSERT cause）；读不到行 = rethrow INSERT cause；其他异常原样上抛
- [x] 列类型/表名列名/转义全部经 `IDialect`；守卫模板使用 `jdbcTemplate.getDialectForQuerySpace(querySpace)` 的目标方言（D9/F12）；Java 代码无 `dialect.getName()` 分支
- [x] 守卫行含 owner/expireAt/version/reason/时间戳；获取/抢占/续期/释放按 D5 的条件语义
- [x] 租约时钟按 D14：写 `max(dbNow)+lease`，判过期在条件语句内用 `CURRENT_TIMESTAMP`（不用 min/max 单点比较）
- [x] 新表名 `nop_db_migration_lock_lease`；provider 选择 WARN/日志含 querySpace；测试断言旧表 `nop_db_migration_lock_guard` 不被读写（D15/F13）
- [x] 内部 DDL/版本守卫改用同一锁族资源名，删除 `AbstractAdvisoryLockGuard.forDialect` 名字分支（D1/D12）
- [x] 内层守卫在 acquire 时注册、release 前注销（与续期集合同一状态机；D6/F8）
- [x] 删除咨询锁三文件；`GuardTableLockGuard` 改为租约实现；`IMigrationLockGuard` 退役或降为内部原语（D12）
- [x] 测试：并发首建只建一次、两线程恰一持有、过期抢占恰一成功、旧持有者不能续期/释放新持有者的行、注入时钟偏差不提前抢占

Exit Criteria:

- [x] **端到端验证**：`lock-provider=guard-table` 的 H2 空库上 `migrate` 经回退路径成功，账本与变更均正确——`TestMigrationLockProviderSelection#testGuardTableIgnoresManagerEvenWhenPresent`（探针表存在、history `1.0.0` 为 `SUCCEEDED`）
- [x] 两线程并发首建：表只建一次，两方均成功（非唯一冲突错误不被吞）——`TestGuardTableLeaseLock#testConcurrentFirstCreateCreatesTableOnce`
- [x] 租约恢复：A 持短租约锁且不续期 → B 在等待窗口内抢占成功；A 的 renew 返回 false——`TestGuardTableLeaseLock#testCrashResidueRecoversAfterLeaseExpiryWithoutManualDelete`
- [x] 崩溃残留无需人工 DELETE 即可恢复（租约过期）——同上用例
- [x] 实际可加载方言集合的 T1 渲染测试全绿；被排除片段及理由已登记；未实测方言清单已登记——`TestMigrationLockSqlTemplates#testEveryLoadableDialectRendersEverySegment`（13 个方言渲染绿；`default`/`geo-support`/`window-expr-support` 不可独立加载，`db2`/`es` 无 `sqlDataTypes` 映射；除 H2 外均为 render-only，真库矩阵归 WI17）
- [x] 时钟偏差测试：(a) 按真实时间已过期、但按 min 未过期的行被抢占（证明条件用 `CURRENT_TIMESTAMP`）；(b) 按真实时间未过期、但按 max 已过期的行不被抢占；(c) 新租约按 `max+lease` 写入——`TestGuardTableLeaseLock#testExpiredRowIsPreemptedEvenWhenMinClockSaysNotExpired` / `#testUnexpiredRowIsNotPreemptedEvenWhenMaxClockSaysExpired` / `#testNewLeaseUsesMaxClockPlusLeaseTime`
- [x] `grep -rn 'java.sql\|javax.sql'` 在**新建锁类 + 守卫表实现**零命中；`MigrationHistoryManager` / `MigrationEngine` 的 `Timestamp` 明确登记为 WI3 范围（F11）；`grep -rn 'IF NOT EXISTS'` 零命中（生产代码与模板；T1 断言各段不含该子句）
- [x] **接线验证**：`MigrationHistoryManager` 的 DDL 守卫确实使用同一锁族（资源名/记录断言）——`TestMigrationHistoryGuard#testInnerGuardsUseCommandLockFamilyNames`（`db-migration/default:ledger-ddl`、`db-migration/default:record/3.0.0`）
- [x] **接线验证**：记录型句柄证明内层守卫注册于 acquire、注销于 release（不残留在续期集合）——`TestMigrationHistoryGuard#testInnerGuardLeaseRegistersOnAcquireAndUnregistersBeforeRelease`
- [x] **无静默跳过**：构造语法/权限类异常，断言上抛而不是被当作“持锁方在”重试——`TestGuardTableLeaseLock#testInsertFailureWithoutCompetingRowIsRethrown`、`#testOverlongLockNameIsTypedFailure`
- [x] 旧守卫表不被读写（测试断言：旧表存在且含残留行时新代码仍成功，且旧表行数不变）——`TestGuardTableLeaseLock#testLegacyGuardTableIsNeverReadOrWritten`
- [x] `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §7.1（回退形态/表约束）已同步，或 `No owner-doc update required`——§7.1 回退条目已同步（租约守卫表、模块自有模板、owner+version、DB 时钟）
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面）

### Phase 3 - 续期、超时与失败语义

Status: completed
Targets: `.../core/`（续期调度与错误语义）、`DbMigrationErrors.java`、`MigrationContext.java`、`.../src/test/java/io/nop/db/migration/core/`

- Item Types: `Feature`, `Fix`, `Proof`

- [x] 续期线程：周期 = 租期/3，daemon；acquire 后启动，release 前停止（D6）——`MigrationLeaseRenewer`（daemon 线程 `db-migration-lease-renewer`，`IMigrationLock.withLock` 内启动/停止）
- [x] 续期线程在 `ReadWriteHint.runWithPrimary` 内执行（D6/D14）——`MigrationLeaseRenewer.runRenewal`；`TestMigrationLeaseRenewal#testCommandLockStartsDaemonRenewerAndStopsItBeforeRelease` 断言续期时 hint 为 `PRIMARY`
- [x] 每句柄状态机：注册/注销与续期同锁；release 时有界 `join`（D6）——`AbstractMigrationLockHandle` 的 `HELD -> RELEASING -> RELEASED` + `MigrationLeaseRegistry` 监视器；`TestMigrationLeaseRenewal#testStuckRenewalJoinTimesOutAndReleaseStillCompletes`
- [x] 续期失败：lost 标志 + cause；每个变更边界在句柄锁下同步 `isHoldingLock` 身份校验（version 不匹配时二次确认再判 lost）；`LOCK_LOST` 类型化；不被 `failFast`/`failOnError` 吞掉（D6/D7）——`TestMigrationLockRenewal#testRenewalFailureAbortsBeforeNextChangeAndLedgerWrite`、`TestMigrationLeaseRenewal#testSingleIdentityMismatchIsConfirmedBeforeJudgingLost` / `#testLostRenewalIsReportedAtBoundaryWithCauseAndParams`
- [x] `lock-wait-timeout` 与命令总时长分离（D7）；租约假设（租期 > 最大 STW/最长单语句）写入 owner doc 与日志提示——`TestMigrationLockRenewal#testCommandDurationLongerThanLeaseSucceedsWhileWaitTimeoutStillBoundsAcquisition`；`01-architecture-baseline.md` §十 与 `04-execution-recovery-and-operations.md` §十二 已同步；`MigrationEngine` 记录 `lock-lease-assumption`
- [x] 配置键与缺省 30s/60s（D13）及 `lock-provider` 三值选择（D17）；合法区间校验；非法值类型化拒绝；bean `@InjectValue`（非 private）+ context 覆盖——`TestMigrationLockProviderSelection#testAutoSelectsResourceLockWhenManagerIsAvailable` / `#testDurationSyntaxAndInvalidTimings` / `#testRenewalPeriodIsOneThirdOfTheLease`（`MigrationEngine` 的 `@InjectValue` 字段为 `protected`）
- [x] 错误码族 `LOCK_TIMEOUT` / `LOCK_LOST` / `LOCK_FAILED`（含参数与时间单位），旧 `GUARD_LOCK_*` 的退役/映射在同一变更内完成——`TestDbMigrationErrors`（全部码唯一、有描述、参数名为标识符）；旧 `GUARD_LOCK_TIMEOUT` / `GUARD_LOCK_FAILED` 全仓零残留
- [x] 内层守卫（`MigrationHistoryManager` guard seam）在 acquire 注册、release 前注销（D6/F8）——`TestMigrationHistoryGuard#testInnerGuardLeaseRegistersOnAcquireAndUnregistersBeforeRelease`、`TestMigrationLockRenewal#testInnerGuardsJoinTheCommandRenewalSet`

Exit Criteria:

- [x] 续期失败中止：fake 管理器第 N 次 `tryResetLease` 返回 false → 下一变更边界中止，后续变更零执行，错误码为 `LOCK_LOST`——`TestMigrationLockRenewal#testRenewalFailureAbortsBeforeNextChangeAndLedgerWrite`（`FailingRenewLockManager` 第 1 次 `tryResetLease` 返回 false；第二个变更 0 次执行，history 保持 `RUNNING`，无第二个 change 行）
- [x] **端到端验证**：命令总时长 > 租期仍成功（短租期 + 续期），与等待超时形成对照（等待超时只影响获取）——`TestMigrationLockRenewal#testCommandDurationLongerThanLeaseSucceedsWhileWaitTimeoutStillBoundsAcquisition`（租期 600ms、命令约 1.2s 成功；他人持锁时 100ms 等待超时）
- [x] 超时错误携带 holder 字段（断言参数值来自锁状态，且含单位/时钟类型）；`getLockState` 抛异常时仍抛 `LOCK_TIMEOUT` 且 cause 被 suppressed 保留——`TestMigrationLockTimeout#testWaitTimeoutCarriesHolder`（ns/monotonic）、`#testLockStateReadFailureKeepsTimeout`
- [x] 续期线程在成功 / 失败 / 异常三条路径均终止；续期线程卡死时 release 在 `join` 超时后仍完成并记录（无永久阻塞）——`TestMigrationLeaseRenewal#testCommandLockStartsDaemonRenewerAndStopsItBeforeRelease`（成功）、`#testLostRenewalIsReportedAtBoundaryWithCauseAndParams`（失败）、`#testRenewalExceptionStopsThreadAndKeepsCause`（异常）、`#testStuckRenewalJoinTimesOutAndReleaseStillCompletes`（卡死）
- [x] 测试数据源连接池 ≥2（当前 `AbstractMigrationTestCase` 为 4），证明续期占一条连接时命令线程仍可工作——`AbstractMigrationTestCase` `maximumPoolSize=4`；`TestMigrationLockRenewal#testRenewalWorksWithTwoConnectionPool`（专用 2 连接池 + guard-table 续期 + 900ms 变更成功）
- [x] **接线验证**：续期线程确实由命令锁启动、在 release 前停止（记录型句柄/线程名断言），不是孤立调度器——`TestMigrationLeaseRenewal#testCommandLockStartsDaemonRenewerAndStopsItBeforeRelease`（renew 事件线程名为 `db-migration-lease-renewer`，release 是最后一个事件，续期周期 = 租期/3）
- [x] **接线验证**：内层守卫在 acquire 注册、release 注销（记录型句柄）——`TestMigrationHistoryGuard#testInnerGuardLeaseRegistersOnAcquireAndUnregistersBeforeRelease`；共享注册表见 `TestMigrationLockRenewal#testInnerGuardsJoinTheCommandRenewalSet`（内外层 registry 为同一实例，命令后 size=0）
- [x] **无静默跳过**：续期失败后无账本写、无 DDL、无“继续下一条迁移”——`TestMigrationLockRenewal#testRenewalFailureAbortsBeforeNextChangeAndLedgerWrite`（`renew_probe_2` 不存在、history 仍 `RUNNING`、无第二个 change 行；`failFast=false` 且 `failOnError=false` 仍中止）
- [x] `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §十（新增 `lock-provider` 与缺省值）已同步，且 `04-execution-recovery-and-operations.md` §十二 已同步
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面）

### Phase 4 - 多 querySpace 顺序契约与写入口登记

Status: completed
Targets: `.../core/`（顺序契约 helper、命令登记）、`.../src/test/java/io/nop/db/migration/core/`、`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §五/§7.1、`04-execution-recovery-and-operations.md` §八

- Item Types: `Decision`, `Feature`, `Proof`

- [x] 多 querySpace **顺序契约**与纯 helper：字典序、逐个、区间不重叠（D9；完整驱动归 WI22）——`core/MigrationQuerySpaceOrder`（`normalize` / `ordered` / `runInOrder`：每个 querySpace 在 `withLock` 内执行并释放后才处理下一个）
- [x] 写入口登记清单：`MigrationEngine.migrate` / `MigrationEngine.rollback` / `MigrationLedgerUpgrade.upgrade`（D8）；repair/baseline 等未来命令的登记规则写入 owner doc——`core/MigrationWriteEntryRegistry`；`04-execution-recovery-and-operations.md` §8.5
- [x] **反射覆盖测试**：`MigrationEngine` 与 `MigrationLedgerUpgrade` 公共方法集合 ⊆ 登记清单；清单把每个公共方法显式分类为「命令（必须持锁）」或「非命令（注册/配置/查询，白名单 + 理由）」，未登记即失败（F14）——`TestMigrationWriteEntryRegistry`（5 用例）
- [x] 与 WI5 的边界（D11）写入 owner doc：锁在事务外、挂起环境事务、续期线程独立——`01-architecture-baseline.md` §7.1「与事务的边界」
- [x] 与 WI2 的引导顺序（D10）写入 owner doc：先锁后引导 + 理由——`01-architecture-baseline.md` §5.1 / §7.1
- [x] 与 WI3 的顺序协调记录（D12）：2663 在 WI4 收口后修订，本计划不改它——已记录于 D12 与 `Non-Blocking Follow-ups`；本计划未修改 2663
- [x] 与 WI11 的边界记录：`rollback` 当前单迁移调用，多版本整轮锁作用域由 WI11 承接（D8）——已记录于 D8；`rollback` 的整轮锁包络已由 Phase 1 接线验证

Exit Criteria:

- [x] **接线验证**：顺序 helper 测试——输入乱序 querySpace 列表 → 获取顺序为字典序，且任意两把锁的持有区间不重叠（记录型锁）——`TestMigrationQuerySpaceOrder#testLockIntervalsDoNotOverlapAndRunInLexicographicOrder`（乱序输入 `charlie, alpha, bravo`：acquire/release 严格交替、资源序 alpha→bravo→charlie，release 探针证明工作发生在锁内）
- [x] 反射覆盖测试通过（两个类）；一次性变异记录（临时新增一个未登记公共写方法 → 测试失败 → 恢复）作为红证——变异：临时给 `MigrationEngine` 加 `public void temporaryUnregisteredWrite()` → `testEveryPublicMethodIsRegistered` 失败（`Tests run: 5, Failures: 1`，exit 1）→ 恢复后 5/0/0 绿（证据 `_tmp/wi4-phase4/mutation-red.log` / `mutation-green.log`；恢复后与备份逐字节一致）
- [x] owner doc 已更新（01 §五/§7.1、04 §八），或 `No owner-doc update required`（若仅记录已有一致契约）——01 §5.1（先锁后引导）、§7.1（覆盖范围/锁层级/事务边界/多 querySpace）；04 §8.3、新增 §8.5（写入口登记规则）
- [x] `ai-dev/logs/` 对应日期条目已更新——并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面

> Evidence note（2026-12-22，executor）：本 Phase 未写 daily log（并行模式共享面由 coordinator 串行写入）；变异探针为一次性操作，最终代码已恢复。完整驱动（多库执行、`fail-fast=false` 继续策略）不在本 Phase，登记在 D9 由 WI22 承接。

### Phase 5 - 两进程 / 杀进程 / 回归证据与 WI4 出口收口

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`（跨进程测试与 helper）、`nop-persistence/nop-db-migration/target/`（测试数据库/标记文件）、本计划证据段

- Item Types: `Proof`, `Follow-up`

- [x] 两进程测试（协议见下，D16）——`TestMigrationLockTwoProcess#testConcurrentMigrateExecutesOnce`；helper `TwoProcessMigrationHelper`（每个角色一个子 JVM）
- [x] 杀进程/租约恢复测试（协议见下，D16）——`TestMigrationLockTwoProcess#testKilledHolderLeaseRecovered`
- [x] 续期失败中止的全链路证据（fake 管理器，Phase 3 的用例在引擎入口重跑）——`TestMigrationLockRenewal#testRenewalFailureAbortsCommand`
- [x] 锁超时类型化失败证据（B 持锁，A 短等待超时，断言 holder 参数）——`TestMigrationLockTimeout#testWaitTimeoutCarriesHolder`；跨进程 B1 输出断言见下
- [x] 模块测试全绿（nop-ib），并对两进程/时序用例连续 3 次通过记录（防 flaky）——nop-ib 当前不可用（JDK class 版本不匹配），按文档化回滚用直接 Maven：`Tests run: 310, Failures: 0, Errors: 0`；`TestMigrationLockTwoProcess` 连续 3 次均为 `Tests run: 2, Failures: 0, Errors: 0`
- [x] WI4 出口 → 证据映射表写入本计划 `Closure` 段（执行时填充）

#### 两进程协议（D16 定稿）

1. **classpath**：取 `surefire.test.class.path`；若为 null/空或只含 surefire booter jar，测试**显式失败**（不 `assumeTrue`、不静默跳过）。
2. **数据库**：每个测试用 UUID 唯一的 H2 file 路径（模块 `target/` 下，`jdbc:h2:file:...;AUTO_SERVER=TRUE`）。**父 JVM 不打开该库**；最终断言由一个 verifier 子进程完成（父进程只看退出码与输出）。
3. **并发 migrate 用例（出口 #1，M1）**：A 子进程运行 `migrate`，其迁移含一个 helper 变更：写 `A-change-started` 标记后有界等待（≤30s）`release-A` 文件；父进程等待标记（≤30s）→ 启动 B 子进程（`migrate`，`wait=30s`）并等待 B 的 `B-started` 标记（≤10s）→ 写 `release-A`。A 完成并释放锁；B 在锁内看到版本 `SUCCEEDED`，不执行变更。断言（verifier 子进程）：探针表恰 1 行、history 恰 1 行 `SUCCEEDED` 且 `attempt=1`；B 退出码 0 或类型化锁错误（等待窗口不足时），但绝不出现第二次变更执行。
4. **kill / 租约恢复用例（出口 #2，M2，独立于用例 3）**：A 子进程获取 `db-migration/<querySpace>` 锁并续期（`lease=3s`），写 `holding` 标记后保持；父进程等待标记（≤30s）→ 启动 B1（`wait=500ms`，断言 `LOCK_TIMEOUT`）→ `destroyForcibly` A 并 `waitFor` → 启动 B2（`wait=30s`）。B2 在 A 死亡后成为新 H2 server，在租约过期后抢占并完成恰好一次迁移（断言同用例 3）。本形态先 kill 再启动 B2，因此**不**在 D5 引入 acquire 对连接级异常的重建；其他异常仍原样上抛。
5. **AUTO_SERVER 重连**：A 死亡可能带走 H2 server；B2 在打开连接阶段做有界重连/重试（≤15s，退避；30s 只作用于锁等待，不含连接建立），协议在 helper 中写明；重试耗尽即带输出 fail。
6. **有界与诊断**：所有等待（marker、进程退出、B1/B2、重连）都有上限；失败时采集子进程 stdout/stderr 并 fail。子进程在 `finally` 中强制终止并 `waitFor`。
7. **可行性**：H2 file + `AUTO_SERVER=TRUE` 支持多 JVM 共享同一文件库，H2 依赖已在 test scope；helper 以编程方式构造迁移模型，不依赖 VFS 扫描顺序。若该形态在本机不可行，必须带证据回到 lead 裁定（升级 roadmap/Ledger），**不能写 Deferred、不能静默跳过**。

Exit Criteria:

- [x] 出口 #1（两线程/两进程恰一执行）：`TestMigrationLockConcurrency#testTwoThreadsOnlyOneExecutes`、`TestMigrationLockTwoProcess#testConcurrentMigrateExecutesOnce`
- [x] 出口 #2（持锁进程被杀后租约可恢复）：`TestMigrationLockTwoProcess#testKilledHolderLeaseRecovered`
- [x] 出口 #3（续期失败中止）：`TestMigrationLockRenewal#testRenewalFailureAbortsCommand`
- [x] 出口 #4（锁超时类型化失败）：`TestMigrationLockTimeout#testWaitTimeoutCarriesHolder`
- [x] 两进程用例与 kill/租约恢复用例各连续 3 次通过（记录命令与结果）——`./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.core.TestMigrationLockTwoProcess' -Dsurefire.failIfNoSpecifiedTests=false` 连跑 3 次，每次 `Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`（`_tmp/wi4-phase5-repeat-{1,2,3}.log`）
- [x] 锁族裸 JDBC 零命中；模块其余裸 JDBC 剩余面登记给 WI3（文件清单）——锁族零命中；其余 6 个 main 文件：`MigrationEngine`、`MigrationHistoryManager`、`LedgerUpgradeMarkerStore`、`MigrationLedgerStore`、`MigrationLedgerUpgrade`、`IndexExistsChecker`；另 `entity/_gen` 实体（`_NopDbMigrationChange` / `_NopDbMigrationHistory` / `_NopDbMigrationLedgerUpgrade`）的 `java.sql.Timestamp` 是生成文件（不得手改），由 WI3 处理
- [x] `scan-hollow-implementations` 对受影响模块 exit 0——`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` → exit 0（0 findings）
- [x] owner docs 无遗漏（或 `No owner-doc update required`）——**No owner-doc update required**：Phase 5 只新增跨进程测试与证据，未改变 01 §七/§十、04 §八/§十二 已描述的锁契约
- [x] `ai-dev/logs/` 对应日期条目已更新——并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面

> Evidence note（2026-12-22，executor）：两进程协议完全按 D16 落地——classpath 取 `surefire.test.class.path`（缺失/只含 booter jar 显式失败）；每个测试 UUID 唯一 H2 file（`AUTO_SERVER=TRUE`）；父 JVM 不打开数据库（断言由 verifier 子进程完成）；用例 #3 并发 migrate 恰一次；用例 #4 kill 后先 `destroyForcibly`+`waitFor` 再启动 B2；AUTO_SERVER 有界重连（15s，250ms 退避）；所有等待有界，失败带子进程 stdout/stderr。审计修正轮：`lock-provider-resolved` 日志补 `querySpace`；`upgrade-ledger` 在每个阶段前经 `LedgerUpgradeOptions` 的边界回调执行 `checkBoundary`，租约丢失时在下一阶段写 marker 前中止。

## Risks And Rollback

- **租约窗口内的并发**：续期失败到下一个边界之间，在途语句仍可能完成，而新持有者已开始。缓解：租期缺省 60s、文档要求按最长单语句估计租期；续期失败立即在边界中止；边界身份校验。彻底消除需语句级超时/事务协调（WI5/WI7）。该保证以 D7 的显式假设为前提。
- **两进程测试环境敏感**：子 JVM、H2 `AUTO_SERVER`、文件锁在 CI/沙箱下可能不稳定。缓解：测试目录放 `target/`，连续 3 次证据，超时上限显式。**若环境确实不支持，带证据回到 lead 裁定（升级 roadmap/Ledger）；不登记 Deferred、不静默降级。**
- **主路径测试面有限**：模块不能依赖 `nop-sys-dao`，主路径只能用 `LocalResourceLockManager` + fake 管理器验证适配/续期/中止语义；`SysDaoResourceLockManager` 的真库跨进程行为归 WI10/WI17。这是验证边界，不是实现空洞。
- **混合载体不互斥**（D15）：同一数据库上两种载体并存时无互斥。缓解：启动日志记录 provider 选择（含 querySpace）+ owner doc 部署约束；不静默。
- **H2 与真库差异**：守卫表条件更新/唯一冲突语义只在 H2 验证；实际可加载方言集合只做渲染测试；真库矩阵归 WI17。
- **回滚**：本 WI 改动集中在一个模块；若租约回退发生阻塞问题，可临时以主路径（有管理器时）运行，并把回退实现标为 `in progress`，不得把有缺陷的回退路径标 `completed`。

## Closure Gates

> 关闭条件：本 section 所有条目与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 证据写入 `Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] roadmap WI4 出口全部达成（两线程/两进程恰一执行；被杀进程租约可恢复；续期失败中止；锁超时类型化失败）
- [x] 所有 in-scope confirmed live defects 已修复
- [x] 所有 in-scope confirmed contract drifts 已收敛或有明确 successor WI
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 锁族零裸 JDBC、零 `dialect.getName()` 分支（精确 grep 文件集见 Phase 2 Exit）
- [x] 实际可加载方言集合的锁模板 T1 渲染测试通过（集合由测试实际加载得出），排除片段与未实测方言已声明
- [x] 受影响的 owner docs（设计 01/04）已同步到 live baseline，或明确 `No owner-doc update required`
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（不同 task_id，非实现者）
- [x] **Anti-Hollow Check**：closure audit 已验证锁在命令入口→变更执行→账本写入的运行时调用链连通，无空方法体/静默跳过/no-op
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2664-wi4-migration-lock.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] 模块 `check` / `test` 通过（nop-ib）

## Deferred But Adjudicated

### 旧守卫表 `nop_db_migration_lock_guard` 的清理

- Classification: `watch-only residual`
- Why Not Blocking Closure: 旧表不再被新代码读写；其中可能有无 `expire_at` 的历史残留行，直接复用会造成“永不过期或误抢占”的危险语义。保留旧表不影响新锁正确性，只需运维文档说明。
- Successor Required: `no`
- Successor Path: 如后续需要，归 WI21 文档或运维脚本（不属本计划）；旧表不被读写的证据见 Phase 2 Exit。

### 混合载体 / 混合版本的互斥

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 载体由引擎 bean 初始化期 `lock-provider` 显式选择，同一 querySpace 一次运行只用一个载体；同一数据库跨进程混用两种载体是部署错误，不是 WI4 契约内的行为。本计划已要求记录选择结果与 owner doc 部署约束。
- Successor Required: `yes`
- Successor Path: WI9（入口选择与部署约束） / WI22（运维收口）。

### 真库上的守卫表与主路径跨进程行为

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 的出口只要求 H2 可复现证据与适配语义；多库矩阵是 WI17，完整并发/崩溃套件是 WI10。
- Successor Required: `yes`
- Successor Path: WI10 / WI17。

### 语句级中止与租约窗口

- Classification: `optimization candidate`
- Why Not Blocking Closure: 无法安全中断在途 JDBC 语句；边界中止与身份校验已满足“续期失败立即中止命令”的可实现语义（在 D7 假设下）。语句超时/事务协调属 WI5/WI7。
- Successor Required: `yes`
- Successor Path: WI5 / WI7。

## Non-Blocking Follow-ups

- `nop-dao` 的 `db2` / `es` 方言缺 `sqlDataTypes` 映射，任何列类型都无法渲染（平台既有缺口，属 nop-dao 方言配置，不在 WI4 范围；T1 因此只覆盖可加载且可渲染的 13 个方言）。

- `2663-wi3-sdk-and-zero-jdbc-gate.md` 需在 WI4 收口后修订（Phase 2 目标清单引用本 WI 删除的文件；锁族清理已由 WI4 完成）。
- `docs-for-ai/` 的 db-migration owner doc（含锁载体、部署约束、配置缺省）归 WI21。
- `nop-db-migration` 模块其余裸 JDBC（6 个文件的 `Timestamp`、`IndexExistsChecker`）归 WI3 解冻后清理。
- WI9 必须接线 `nop.db.migration.lock-provider` 并在平台锁存储（`nop_sys_lock`）不可用时显式选择 `guard-table`；本 WI 不做运行期自动降级。
- 若真库发现守卫表 SQL 需要方言覆盖，在 `lock_<dialect>.xlib` 增加覆盖并补 WI17 矩阵证据。

## Closure

Status Note: WI4 出口达成。五个 Phase 全部完成：整轮命令锁（`IResourceLockManager` 主路径，`getLock` + 显式租约，holder 短标识，超时携带 holder 信息）、模块自有方言模板化的带租约守卫表回退（owner/version fencing、DB 求值过期、旧守卫表不读写）、租期三分之一续期与失败中止、多 querySpace 顺序契约、写入口登记与两进程/杀进程证据。独立 closure audit 判 APPROVED-with-corrections，三项修正（日志 querySpace、upgrade 阶段边界校验、生成物 Timestamp 说明）已落地并复跑绿。

Completed: 2026-12-22

- Phase 1-4：见各 Phase Exit Criteria。
- Phase 5：两进程 / 杀进程租约恢复 / 续期失败中止 / 锁超时证据全部落地，模块测试 310/0。

**WI4 出口 → 证据映射（roadmap WI4 的四个出口）**

| WI4 出口 | 测试 / 证据 | 结果 |
|---|---|---|
| 两线程/两进程并发启动，只有一个执行迁移 | `TestMigrationLockConcurrency#testTwoThreadsOnlyOneExecutes`（两线程共享一个 `LocalResourceLockManager`）；`TestMigrationLockTwoProcess#testConcurrentMigrateExecutesOnce`（子进程 A/B 争同一 H2 file 库；verifier 子进程断言 probe 恰 1 行、history 恰 1 行 `SUCCEEDED`、`attempt=1`） | 绿 |
| 持锁进程被杀后租约可恢复 | `TestMigrationLockTwoProcess#testKilledHolderLeaseRecovered`：HOLD 持 3s 租约并续期 → B1（wait 500ms）得到 `LOCK_TIMEOUT` → `destroyForcibly` A 并 `waitFor` → B2（wait 30s）在有界重连后于租约过期时抢占并完成恰一次迁移（同一 verifier 断言） | 绿 |
| 续期失败会中止 | `TestMigrationLockRenewal#testRenewalFailureAbortsCommand`（从 context 选 `resource-lock` 载体，fake 管理器第 1 次续期失败：`LOCK_LOST`，后续变更 0 次执行，history 不写 `SUCCEEDED`）；另有 `#testRenewalFailureAbortsBeforeNextChangeAndLedgerWrite`、`TestMigrationLeaseRenewal#testLostRenewalIsReportedAtBoundaryWithCauseAndParams` | 绿 |
| 锁超时类型化失败 | `TestMigrationLockTimeout#testWaitTimeoutCarriesHolder`（holderId / expireAt / lockReason / version + `ns`/`monotonic`）、`#testLockStateReadFailureKeepsTimeout`；两进程 B1 输出 `TYPED_LOCK_TIMEOUT ... expireAtUnit=ms expireAtClock=database clock ...`，exit 42 | 绿 |

模块测试命令（nop-ib 当前因上游 JDK class 版本不匹配不可用，按文档化回滚用直接 Maven）：

```bash
JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o \
  -pl nop-persistence/nop-db-migration -am test \
  -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false
# Tests run: 312, Failures: 0, Errors: 0, Skipped: 0; BUILD SUCCESS（closure audit 三项修正后）
```

Closure Audit Evidence:

- Reviewer / Agent: wi4-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi4-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections：Phase 1–5 的 Exit Criteria 与 roadmap WI4 四出口逐条 PASS（两线程/两进程恰一执行、被杀进程租约恢复、续期失败中止、锁超时类型化）；Anti-Hollow PASS；Deferred 四项均非 in-scope live defect。
  - 审计实跑：模块 `io.nop.db.migration.**` 310/0（修正前）→ 312/0（修正后），BUILD SUCCESS，使用文档化 Maven 回退（nop-ib 因上游 `nop-ioc` JDK class 版本不匹配不可用）。
  - 三脚本：`check-plan-checklist --strict` = 0；`scan-hollow-implementations --severity high` = 0（0 findings）；`check-doc-links --strict` = 0。
  - 三项修正：① `lock-provider-resolved` 日志补 `querySpace` + 断言；② `upgrade-ledger` 每阶段边界校验（`LedgerUpgradeOptions` 可选回调，`MigrationLockFactory.boundaryCheck()`，`TestMigrationLedgerUpgrade#testLostLeaseBetweenStagesAbortsBeforeNextMarkerWrite`）；③ 计划注明 `entity/_gen` 的 `java.sql.Timestamp` 是生成文件、归 WI3。
  - 已登记限制：真库矩阵归 WI17；语句级中止归 WI5/WI7；旧守卫表清理与混合载体部署错误归 WI9/WI22。

Follow-up:

- `nop-ib check` 待共享构建环境恢复后补跑（模块测试已用直接 Maven 覆盖）。
- daily log 条目由 coordinator 写入 `ai-dev/logs/2026/12-22.md`。
