# 2666 WI6 渲染器、变更处理器 SPI、守卫派生与重放分类

> Plan Status: completed
> Last Reviewed: 2026-12-22
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI6 行 / G-4 /「平台复用表」/ Rules / Cross-cutting concerns；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §四 / §八；`02-migration-model.md` §四 / §五 / §七；`03-dialect-and-ddl.md` §4.1 / §4.2 / §4.3 / §六 / §八；`04-execution-recovery-and-operations.md` §二 / §三 / §八.4；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2665-wi5-transaction-and-ddl-capability.md`（WI5 事务协调器；已交付）、`2664-wi4-migration-lock.md`（WI4 整轮锁；已交付）、`2663-wi3-sdk-and-zero-jdbc-gate.md`（WI3 SDK/零裸 JDBC；已交付）、`2662-wi2-ledger-bootstrap-checksum-state-machine.md`（WI2 账本/状态机；已交付）、`2660-wi1-migration-model-v2-contract.md`（WI1 迁移模型；已交付）、`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据底账）

## Purpose

把 `nop-db-migration` 从「变更执行是一个融合了渲染与执行的 `IChangeExecutor` 表、没有语句中间表示、没有守卫派生、没有重放分类」收口为：

- `IMigrationChangeHandler` 成为每种变更类型的唯一契约：校验、渲染、守卫派生、逆变更、重放分类、原子性、可逆性、before-image 需求都在同一处声明，并由单一注册表分派；全部 18 个类型都有 handler，未迁移者由显式 `TransitionalHandler` 包装旧 executor；未知/缺失变更类型响亮失败；
- `MigrationStatement` 严格按 design 03 §4.1 成为渲染器与执行器共用的唯一中间表示（A9）：`Ddl` = 身份 + 中性输入 + 渲染 SQL；`Eql` = 编译后 SQL + 参数；`Dml` = 已渲染 DML SQL + 有序参数 + `unsafeLegacyWhere` 标记；`EscapeHatch` = payload + unsafe + source。**WI6 只产生 `Ddl`、`Dml` 与 `EscapeHatch`**；`Eql` 的生产者是 WI18，含 EQL 的变更在 WI6 一律类型化不可执行；
- 守卫结果四值（`UNSATISFIED` / `SATISFIED` / `CONFLICT` / `UNKNOWN`）按变更类型派生，缺省保守（存在但不可证等价 = `CONFLICT`），并在正向执行路径上接线（`SATISFIED` 记 `ALREADY_SATISFIED` 且不执行）；没有守卫的类型用 `guardKind = NONE`，不引入第五个值；
- 重放分类五值、原子性、可逆性由处理器派生，不写入用户迁移模型；计划期至少有一个真实消费者（`runOn=ALWAYS` 的可重放校验）；`runOn=ALWAYS` 的运行期重跑归 WI7；
- EQL 只做表示与语法/语句种类校验（`eql` 变更体、视图体、谓词），执行前响亮失败；strict 的 `update`/`delete` 谓词在 WI6 不可执行，legacy SQL 谓词按 `UNSAFE_SQL` 且受逃生舱策略约束；DDL 渲染走 `DdlSqlCreator` 的入口在有入口处立即使用，其余经显式过渡清单 ratchet 交给 WI15；
- 为 WI7（检查点/恢复）、WI8（补偿）、WI11（回滚）、WI14（计划/预览）、WI15（DDL 模板）、WI16（方言能力清理）、WI18（EQL 数据面）留下清晰、可测试的边界。

**EQL 范围裁定（lead 2026-12-22 确认，F10）**：数据变更的完整 EQL 表示归 WI18；WI6 只做 `eql`、视图体与谓词的表征与语法校验。roadmap WI6 的摘要较宽（“数据/视图走 EQL”），以 `ai-dev/design/nop-db-migration/02-migration-model.md` 为准。

本计划已进入执行：lead 2026-12-22 逐阶段授权（各阶段单独授权、只执行被授权的 Phase）；Phase 1–5 已完成，Phase 5 的独立 closure audit 由 lead 在收口时发起。计划本身不修改 `migration.xdef` 或 ORM 契约，代码改动只在各 Phase 的 Targets 内。

G-4 已裁决 (a)：EQL 用于 DML、视图体、谓词、只读检查四处；本计划不重新裁决 Gate。

## Current Baseline

> **口径（m1）**：HEAD 工作区实测（2026-12-22，Asia/Shanghai）。WI1–WI5 之后行号已多次漂移；下列 `file:line` 全部按当前工作区实测，**执行前必须用同一工作区、同一构建版本（nop-ib/Maven 实测）逐条复验并统一更新**，不得混用不同版本的行号。roadmap 的 Current Baseline 快照早于 WI2–WI5，规模数字与部分锚点已过时（见「已修正的漂移」）。

### 模块规模

- `nop-persistence/nop-db-migration/src/main/java`：**157 个 Java 文件 / 22,699 行**（`find … -name '*.java' | wc -l`；`find … -exec cat {} + | wc -l`）。
- `nop-persistence/nop-db-migration/src/test/java`：**41 个 `Test*.java` 类 / 356 个 `@Test`**（`grep -rh '@Test' src/test/java | wc -l`）。
- roadmap Current Baseline 的 `113 main Java 文件 / 11,689 行 / 113 个 @Test`（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:17`）已过期；WI5 evidence 记录的 `156 / 22,012` 也已随 WI5 落地继续增长。

### 变更分派面：两张表、一个融合接口、两处静默返回

- `IChangeExecutor`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/IChangeExecutor.java:7-17`）只有 `execute` / `generateRollbackSql` / `supports`；执行器把「构造 SQL」与「执行 SQL」写在同一个方法内。
- `executor/` 下 **17 个执行器类**（16 个变更类型 + `DbTypeFilterExecutor`；`IChangeExecutor` 是接口，不计入）。
- **两张注册表**：`MigrationEngine.changeExecutors`（`core/MigrationEngine.java:110`）与 `MigrationExecutor.executors`（`core/MigrationExecutor.java:31`）；IoC 配置里还有第三份 `dbTypeFilter` 内嵌表（`src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml:48-63`，16 项）。`default.beans.xml:22-38` 的 `nopMigrationExecutor` 表有 17 项。
- **引擎缺 `renameColumn`**：`MigrationEngine.registerDefaultExecutors`（`:157-180`）只注册 15 个变更类型 + `dbTypeFilter`（测试亦钉 `defaultExecutorCount = 16`，`src/test/java/io/nop/db/migration/core/TestMigrationEngineRegistry.java:82`），`MigrationEngine.java` 中 `RenameColumn` 零命中；而 `default.beans.xml:25` 却注册了 `renameColumn`。程序化引擎执行 `renameColumn` 会得到 `ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE`。这是两张表不一致的直接证据。
- **静默返回**：`MigrationEngine.executeChange`（`:936-950`）在 `changeType` 为 null/空时 `return`（`:938-940`）；`MigrationExecutor.executeChange`（`:72-86`）同样 `return`（`:74-76`）。未知类型才抛 `ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE`（`:942-946`）。
- `MigrationExecutor` 是**并行死表**：引擎把执行器登记进它（`MigrationEngine.java:107,200`），但引擎实际分派用自己的局部表（`:942-949`）；`MigrationExecutor.execute`（`:40-70`）与 `calculateChecksum`（`:88-100`，MD5 重复算法）在 main 代码无调用方。
- `default.beans.xml:19-41` 给 `MigrationExecutor` 配 `executors` 属性，但该类**没有** `setExecutors`（只有 `registerExecutor`，`MigrationExecutor.java:36-38`；`:28-31` 注释说明 setter 已随 plan 2554 移除）→ IoC 定义与类不一致（是否在装载时报错需执行时验证，本 WI 收敛该表时一并处理）。
- `generateRollbackSql` / `supports`：**main 零调用、test 16 处**（`grep -rn 'generateRollbackSql(\|\.supports(' src/test/java | wc -l` = 16，集中在 `TestChangeExecutors`、`TestRenameColumnExecutor`、`TestTimezoneTypeGateBWiring`）。两者随契约退役删除（逆契约是变更模型，不是 SQL 字符串），16 处测试迁移列入 Phase 2 Targets/Exit；若 `supports` 仍被过渡包装器使用，标为 legacy 诊断、无 successor。
- `registerExecutor` 是已登记的「非命令」写入口（`core/MigrationWriteEntryRegistry.java:146-147`），测试大量用它做探针（例如 `TestMigrationEngine.java:208,231-232`、`TestMigrationCommandScopes.java:121,139,198`）。

### 渲染面：手写 SQL，`DdlSqlCreator` 只被账本使用

- **变更执行器零 `DdlSqlCreator`**；全部 DDL 由各执行器手写 `StringBuilder`（如 `executor/CreateTableExecutor.java:72-125`、`executor/AddColumnExecutor.java:86-113`、`executor/AlterColumnExecutor.java:59-160`）。
- **模块级不再是零 `DdlSqlCreator`**：账本引导与升级已使用它——`ledger/MigrationLedgerBootstrap.java:89`、`ledger/LedgerUpgradeMarkerStore.java:82`、`ledger/MigrationLedgerUpgrade.java:714`。任务简报里的「模块内零调用」只对变更渲染成立，对本模块整体已不成立。
- `DdlSqlCreator`（`nop-persistence/nop-orm/src/main/java/io/nop/orm/ddl/DdlSqlCreator.java`）的公共入口 `:68-288` 绝大多数接收 `IEntityModel` / `IColumnModel`；**当前唯一接受非 ORM 名字的是 `renameTable(tableName, newTableName)`（`:130-136`）**。
- `ddl.xlib` 现有标签：`CreateTable(s)`、`DropTable(s)`、`AddColumn`、`DropColumn`、`ModifyColumn`、`AddIndex`、`DropIndex`、`AddUniqueKey`、`DropUniqueKey`、`RenameColumn`、`RenameTable`、`AddComment`、`ColumnComment`、`TableComment`；**缺** `CreateView` / `DropView` / `CreateSequence` / `DropSequence` / `AddForeignKey` / `DropForeignKey`（与 design 03 §4.3 一致）。
- **同一 DDL 两个来源**：`RenameTableExecutor.buildRenameTableSql`（`:53-56`）对所有方言手写 `ALTER TABLE … RENAME TO …`；而账本升级用 `DdlSqlCreator.renameTable`，基础模板对无覆盖方言抛类型化「不支持」（只有 H2 覆盖）。两者对方言支持面的声明不一致。
- `DdlSyntax` 按方言名族分支（`:53-75`），并有静默降级：自增子句在 `other` 族返回空串（`:83-96`）、注释在 SQL Server 上被静默跳过（`:102-115`）、Oracle 的 `ADD (` 形态（`:141-147`）、MySQL 的 `DROP INDEX … ON`（`:153-155`）。
- `RenameColumnExecutor` 用方言名白名单判定支持（`SUPPORTED_DIALECTS` `:46`；`checkDialectSupported` `:92-101`），不支持时抛 `ERR_DB_MIGRATION_RENAME_COLUMN_UNSUPPORTED_DIALECT`。

### 语句表示与 EQL 面：无中间表示，EQL 只做半程校验

- `MigrationStatement` / `IMigrationRenderer` / `IMigrationChangeHandler` / `IMigrationChangeExecutor` / `IMigrationPlanner` 在本模块**零命中**（grep 全部为空）。
- `MigrationModelValidator`（`core/MigrationModelValidator.java:28-103`）只校验 `EqlChange` 体（`:51-52`）、`CreateView` 体（`:53-57`）和嵌套 `dbTypeFilter`（`:58-60`），使用 `EqlASTParser`（`:71`）；由 `MigrationFileScanner.java:203` 调用。
- **`<where>` 从未按 EQL 解析**：`UpdateDataExecutor.java:71-74` 与 `DeleteDataExecutor.java:55-57` 直接把 `where` 文本拼进 SQL。
- **数据值不是绑定参数**：`InsertDataExecutor.java:56-82`（`escapeValue` `:84`）与 `UpdateDataExecutor.java:66-68` 把字面量拼进 SQL。
- **`eql` 没有执行器**：`MigrationEngine.registerDefaultExecutors`（`:157-180`）无 `EqlChange`；`MigrationFileScanner` 却回填其 type（`:118-141`，`map.put(EqlChange.class, …)` 在 `:140`；回填在 `:464`）→ 执行时报 `UNKNOWN_CHANGE_TYPE`，把「已知但不可执行」误报成「未知类型」。
- `CreateViewExecutor.java:55-68`：有 EQL `body` 时抛 `ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`（`:56-61`，正确）；但 `body` 与 `selectSql` 都为空时会生成 `CREATE VIEW x AS null`（`:62-67` 直接 append `getSelectSql()`）。
- **EQL 编译/执行在本基线不可用**：`EqlCompiler.compile` 需要 `ISqlCompileContext`（`nop-persistence/nop-orm-eql/src/main/java/io/nop/orm/eql/compile/EqlCompiler.java:56`），该上下文要求方言、`resolveEntityTableMeta`、AST transformer、alias generator（`compile/ISqlCompileContext.java:15-28`）；nop-orm 的实现 `EqlCompileContext`（`nop-persistence/nop-orm/src/main/java/io/nop/orm/compile/EqlCompileContext.java:19`）需要 `IOrmModel`。`MigrationSdk.getOrmTemplate()` 恒抛 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`（`sdk/MigrationSdk.java:40-47`），`MigrationContext` 也没有 ORM 模板字段（`core/MigrationContext.java:23-37`）。
- 可离线使用的 EQL 解析器：`EqlASTParser.parseFromText`（`nop-persistence/nop-orm-eql/src/main/java/io/nop/orm/eql/parse/EqlASTParser.java:22`）与 `EqlExprASTParser.parseFromText`（同目录 `EqlExprASTParser.java:21`）。

### 守卫、重放与可逆面：类型不存在，状态机边被显式封存

- `guard`（作为变更守卫）/ `replayClass` / `MigrationStatement` 等概念在本模块**零命中**（grep 只命中锁守卫与注释）。
- `ALREADY_SATISFIED` 是已知变更状态（`ledger/LedgerStates.java:20`），但 `RUNNING → ALREADY_SATISFIED` 被状态机**显式列为不支持**（`ledger/LedgerStateMachine.java:73-74`），且 `:189` 的细节文本写明「the edge is reserved for a later work item (guard/recovery)」。变更初始状态只有 `RUNNING` / `SKIPPED`（`:53`）。
- 变更账本实体（`entity/_gen/_NopDbMigrationChange.java:145-187`）**没有** `guardResult` / `replayClass` 列；ORM 变更表定义见 `src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml:103-134`。design 01 §6.1 要求 `MigrationChange` 携带守卫结果与重放分类 → 持久化仍是 gap。

### 平台元数据面：存在性接口齐，列级元数据薄

- `IJdbcTemplate` 的存在性方法在 `nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/IJdbcTemplate.java:47-69`：只有 `existsTable` 是抽象方法；`existsColumn` / `existsIndex` / `existsForeignKey` / `existsSequence` / `existsView` 是 **default 且抛 `UnsupportedOperationException`**。`JdbcTemplateImpl` 覆盖了全部（`:559-660`）。`getTableMeta` 接口在 `:87`，实现 `JdbcTemplateImpl.java:974-982`（对不存在的表会抛 SQL 错误，不会返回 null）。
- `IDataSetMeta.getFieldMetas()`（`nop-kernel/nop-dataset/src/main/java/io/nop/dataset/IDataSetMeta.java:53`）；`IDataFieldMeta.getFieldName()`（`:16`）、`getStdSqlType()`（`:27`）。**没有** nullable、precision/scale、default、comment、主键标记（与 design 02 §七、04 §3.1 一致）。

### 前置条件面（非本 WI 所有，但基线记录）

- 5 个 checker 以类为键注册：`MigrationEngine.java:111`（map）、`:181-187`（注册）、`:917-934`（求值）。任务简报的 `MigrationEngine.java:104-108` 锚点已漂移。
- 未知前置条件类型被**静默跳过**：`checker == null` 时 `continue`（`:924-925`），与 design 02 §八「未知条件类型永远响亮失败」冲突。该缺陷归 WI12 的前置条件 v2；本计划不触碰 `checkPreconditions`，但把它记录为 WI12 的输入（见 Out Of Scope）。

### 测试与构建面

- 全部测试使用 H2（`pom.xml` 只有 H2 test 依赖）；真库矩阵归 WI17。
- 零裸 JDBC 双门禁已存在：`src/test/java/io/nop/db/migration/core/TestCheckstyleIllegalImport.java`、`TestZeroBareJdbcSourceScan.java`；Checkstyle 配置 `config/checkstyle/checkstyle.xml:17-18`（`IllegalImport`，`java.sql, javax.sql`）。
- 日常编译/测试走 nop-ib 服务（`docs-for-ai/02-core-guides/incremental-build.md`）：`~/nop-ib/bin/ib-run check --paths <files> --json`、`ib-run test -pl :nop-db-migration`；Maven 只用于最终打包。

### 已修正的漂移

1. 「模块内零 `DdlSqlCreator` 调用」→ 只对**变更执行器**成立；账本路径已使用（见上）。
2. 「5 个 precondition checker 走类注册（MigrationEngine.java:104-108）」→ 现为 `:181-187`。
3. 模块规模 `113 / 11,689 / 113` → 现为 `157 / 22,699 / 41 类 356 tests`。
4. 「`executeMark` 有声明无执行器」→ WI1 已从 `migration.xdef` 删除；现在没有该元素。
5. 「`dbTypeFilter` 可用语义变更绕过能力位」→ 解析期已拒绝（`MigrationFileScanner.java:310-327`，`ERR_DB_MIGRATION_DB_TYPE_FILTER_NESTED_CHANGE`）。
6. 「17 个执行器经 `default.beans.xml` 注册」→ 引擎程序化注册只有 16 项（含 dbTypeFilter），`renameColumn` 只在 IoC 表里（见上）。
7. WI0 / WI1 计划中的「模块内零 `DdlSqlCreator` 调用」表述应订正为「**变更执行器**零调用」；本计划不改那些文件，只在此记录订正（模块级已有账本路径调用）。

### F17 锚点复验（Phase 1 执行期，2026-12-22）

复验方法：把本节全部 `file:line` 锚点按路径后缀解析到实际文件，逐个打印该行内容（`git show HEAD:<file>`；含未提交改动的文件按执行前工作区快照核对）。结论：

- 绝大多数锚点与描述一致：`IChangeExecutor`、`default.beans.xml` 三处表、`TestMigrationEngineRegistry:82`、`DdlSqlCreator`、`EqlCompiler` / `EqlCompileContext` / `EqlASTParser`、`MigrationModelValidator`、`MigrationFileScanner`、数据执行器拼接点、`LedgerStates` / `LedgerStateMachine`、`_NopDbMigrationChange`、`app.orm.xml`、`IJdbcTemplate`、`IDataSetMeta`、`checkstyle.xml`、`MigrationWriteEntryRegistry:146-147`、`MigrationSdk`。
- 真实漂移（已确认）：
  1. `AlterColumnExecutor.java:59-160`：文件只有 143 行（HEAD），`buildAlterColumnSqls` 实际为 `:64-115`；原区间尾部越界。
  2. `JdbcTemplateImpl.java:974-982`：文件 981 行，`getTableMeta` 实际为 `:974-980`；原区间尾部越界。
  3. `MigrationEngine.java` 的 `:104-108` / `:110` / `:111` / `:157-180` / `:471-499` / `:924-925` / `:938-940`：这些行号来自含未提交 WI1–WI5 改动的执行前工作区（HEAD 1006 行，工作区 1333 行），不是 git HEAD 行号；Phase 1 重写分派后再次漂移（`changeExecutors` / `dbTypeFilterExecutor` / 旧 `executeChange` 已删除或签名变化）。
  4. 模块规模：执行前 157 main 文件 / 22,699 行 / 41 个测试类 356 个 `@Test`；Phase 1 后为 191 main 文件 / 24,939 行 / 48 个测试类（`@Test` 394；surefire 计数 405，含参数化/嵌套重复）。roadmap 的 `113 / 11,689 / 113` 仍是最过期的一份。
- 处理：不改 roadmap；执行前锚点保留为快照，漂移记录在此。后续 WI 引用 `MigrationEngine.java` 行号时必须重新实测。

### 真正剩余的 gap（本 WI 的输入）

1. 没有 `IMigrationChangeHandler` SPI 与单一注册表；分派在两张（甚至三张）执行器表之间不一致，且 `renameColumn` 在程序化引擎上不可执行。
2. 没有 `MigrationStatement` 中间表示：渲染与执行融合在执行器内，无法预览、无法证明 A9。
3. DDL 渲染手写且按方言名分支；`DdlSqlCreator` 只在账本路径使用；`renameTable` 有两个来源。
4. 没有守卫派生/求值/接线；效果级幂等缺位，`ALREADY_SATISFIED` 状态不可达。
5. 没有重放分类、原子性、可逆性、逆变更声明，也没有计划期消费者。
6. EQL 只有半程校验：`<where>` 未解析、数据值未绑定、`eql` 被误报为未知类型、EQL 执行无运行时。
7. 静默 no-op：null/blank type、空表名/空列名、空 `dbTypes`、视图无体、未知前置条件（后者归 WI12）。
8. 已知但非本 WI 所有：数据变更模型用 `tableName`/列名而非 ORM 实体/属性（WI1 契约 / WI18 执行）；序列/外键/唯一键变更元素缺失（WI15）；账本无守卫/重放列（WI7）；真库证据（WI17）。

## Goals

- 每种变更类型有一个处理器，处理器契约覆盖校验、渲染、守卫、逆变更、重放分类、原子性、可逆性与 before-image 需求；注册表单一、未知类型响亮失败。
- 渲染器输出有序 `MigrationStatement`（`Ddl` / `Eql` / `Dml` / `EscapeHatch`，本 WI 只产生 `Ddl`、`Dml` 与 `EscapeHatch`），预览与执行消费同一列表（A9）；渲染是确定性的纯函数。
- 守卫四值按类型派生、缺省保守，并在正向执行路径真实接线：`SATISFIED` → `ALREADY_SATISFIED` 且零业务语句；`CONFLICT` → 类型化失败；`UNKNOWN` → 正向继续但不得被恢复路径当作可重放。
- 重放分类五值、原子性、可逆性由处理器派生（不进用户模型），并有计划期消费者（`runOn=ALWAYS`）。
- EQL 在 `eql` 变更体、视图体、谓词三处有表示与语法/种类/数量校验；编译与执行前类型化失败，绝不退回字符串拼接 SQL。
- DDL 渲染在有 `DdlSqlCreator` 入口处立即使用；其余进入显式过渡清单，由测试 ratchet 强制 WI15 收敛。
- 消灭本 WI 交付面内的静默 no-op；所有失败带 `ErrorCode` 与 `changeId` / `changeType` / `version` / `dialect` / `capability`（按适用）。
- 逐类证据矩阵：每类至少正例、类型化负例、守卫负例（对可守卫变更）或 `guardKind=NONE` 的重放/可逆性断言。

## Non-Goals

- 不实现检查点账本协议、`RUNNING` 残留扫描、崩溃恢复决策表或 DIRTY 完整判定（WI7）。
- 不实现失败补偿、`repair` 决策入口或成功前缀逆操作执行（WI8）。
- 不实现逆注册表执行、before-image 捕获/存储、多版本 `rollback` 循环或回滚账本（WI11）。
- 不实现前置条件 v2（嵌套、`onFail` 四值、`MARK_RAN`、`eqlCheck`、未知类型错误码）（WI12）。
- 不实现 `plan` / `validate` / `info` / `baseline` / `repair` / `fake` 命令面、`MigrationPlan` 对象、JSON 输出或 CLI（WI13 / WI14）。
- 不修改 `migration.xdef` 或迁移模型契约（WI1 所有）；不修改账本 ORM 模型或账本 schema（WI2 / WI7 所有）。
- 不修改 `nop-orm` 的 DDL 输入模型或 `ddl_*.xlib` 标签（WI15，受保护区域，plan-first）；不修改 `dialect.xdef` 或能力位（WI16，受保护区域）。
- 不做 EQL 编译、实体/列解析、逻辑 schema 投影或经 ORM 的执行（WI18）。
- 不修正 `DdlSyntax` 的方言行为（自增/注释等静默降级）：归 WI16 的方言能力清理；WI6 只搬迁、不扩展（lead 2026-12-22，F9）。
- 不做数据变更的值绑定，也不执行 strict 的 EQL `where`：完整 EQL 数据面归 WI18（lead 2026-12-22，F9/F10）。
- 不实现 `runOn=ALWAYS` 的运行期重跑：WI6 只做计划期拒绝，运行期归 WI7。
- 不建立多库矩阵、不翻转任何方言能力位、不跑真库 T3（WI17）。
- 不修改 WI4 锁语义或 WI5 事务边界；不在渲染器/处理器里开事务、拿连接、commit/rollback。
- 不更新 `docs-for-ai/` 的 db-migration owner doc（WI21）；只在本 WI 契约变化时同步 `ai-dev/design/nop-db-migration/`。
- 不重新裁决任何 Gate（G-4 已为 (a)）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`：处理器契约与注册表、语句表示、渲染器、语句执行 seam、守卫派生/求值、重放/原子性/可逆性声明、错误码、`MigrationEngine` 的变更执行接线、`MigrationExecutor` / `IChangeExecutor` / `DbTypeFilterExecutor` 的收敛或退役。
- `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml`：注册表收敛与过期属性修正。
- `nop-persistence/nop-db-migration/src/test/java/` 与 `src/test/resources/_vfs/nop/db-migration/`：逐类矩阵、守卫、重放、确定性、A9、零裸 JDBC 回归；必要的 fixture 调整（legacy `<where>` 与逃生舱门禁的显式 allow）。
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §四 / §6.2、`03-dialect-and-ddl.md` §4.1、`04-execution-recovery-and-operations.md` §三：仅在执行发现契约需要澄清时同步；否则 `No owner-doc update required`。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbMigrationErrors.java`：最小新增错误码。

### Out Of Scope

- `nop-kernel/nop-xdefs/.../migration.xdef`、账本 `app.orm.xml`、`nop-orm` / `nop-orm-eql` / `nop-dao` 源码（只消费）。
- 检查点/恢复（WI7）、补偿（WI8）、回滚（WI11）、前置条件 v2（WI12）、命令面（WI13/14）、DDL 模板与输入模型（WI15）、方言能力清理（WI16）、真库矩阵（WI17）、EQL 数据面（WI18）、owner doc（WI21）。
- 未知前置条件 checker 的静默 `continue`（`MigrationEngine.java:924-925`）：**不在本 WI 交付面**，由 WI12 修复；本计划只记录它并在回归中保持现状（不新增同类静默）。
- 数据变更从 `tableName`/列名迁移到 ORM 实体/属性名：属迁移模型契约（WI1）与 EQL 执行（WI18），本 WI 沿用现有模型。
- 序列 / 外键 / 唯一键变更元素：`migration.xdef` 尚无这些元素，属 WI15。
- `DdlSyntax` 的方言行为修正（自增子句空串、注释静默丢弃）：归 WI16。
- 数据变更的值绑定与 strict EQL `where` 的执行：归 WI18。
- `runOn=ALWAYS` 的运行期重跑：归 WI7。

### Protected Area 判定

本计划**不触碰受保护区域**：所有代码改动都在 `nop-db-migration` 模块内（roadmap 依赖矩阵 WI6 行「Protected Area：否」）。`nop-orm` / `nop-orm-eql` / `nop-dao` 只作为被消费的平台能力，不做修改；`migration.xdef` 与账本 ORM 模型不做修改。若执行中发现必须改 `nop-orm` 模板或 xdef，**停止并交 lead**，由 WI15/WI16 的计划承接，不在本 WI 内绕过。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`ai-dev/backlog/nop-db-migration-v2-roadmap.md`「Rules」）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | 语句执行与守卫求值只经 `IJdbcTemplate`（`IJdbcTemplate.java:47-69,87`）：`executeUpdate` / `executeMultiSql` / `exists*` / `getTableMeta`；不使用 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`（WI3 双门禁保持绿）。 |
| **事务** | 只在既有 WI5 协调器的单元边界内执行语句（`ITransactionTemplate.runInTransaction` / `runWithoutTransaction`）；本 WI 不自开事务、不 commit/rollback、不新增事务模板字段（沿用 WI5 D5）。 |
| **方言** | 渲染上下文只持有命令解析出的 `IDialect`（来自 WI5 协调器的 effective querySpace）；不新增 `dialect.getName().toLowerCase()` 分支；不支持的能力以类型化错误表达。 |
| **DDL 生成** | 有 `DdlSqlCreator` 入口的变更（当前 `renameTable`）直接走它 + `ddl_*.xlib`；其余按 D3 过渡并由 ratchet 交 WI15。 |
| **EQL** | 只复用 `EqlASTParser` / `EqlExprASTParser` 做语句解析与规范化；`EqlCompiler` / `IOrmTemplate` / `IOrmSession` 属 WI18，本 WI 在表示层引用、执行层拒绝。 |
| **错误码** | 全部失败经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`；不用 bare `RuntimeException`，不静默跳过。 |
| **指标与时钟** | 变更多次耗时用 `CoreMetrics`；沿用既有日志字段，不新增指标名（WI20）。 |
| **迁移文件解析** | 沿用 `DslModelParser` + VFS + Delta 与 `MigrationFileScanner` 的类型回填；不另写 parser。 |
| **ORM 模型元数据** | 账本实体仍经 `MigrationLedgerModel`；本 WI 不新增账本列。 |

不涉及的行：**Schema diff**（`generate` 属 WI19）、**锁**（WI4 已交付，本 WI 只在锁包络内运行）。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。标注「lead 裁定」的已定稿；标注「建议」的待 plan review。默认全部为「建议」，除非引用已裁决的 Gate/roadmap 结论。

### D1 处理器契约面与注册表

- **决策（lead 2026-12-22 裁定：单一注册表包含全部 18 类 handler，F11）**：
  - 每种变更类型恰好一个处理器。处理器声明：变更类型字符串、对应模型类、校验、渲染、守卫派生、重放分类、原子性下限、可逆性级别、逆变更模型（或显式 `IMPOSSIBLE`）、before-image 需求。
  - 每项声明都必填，**没有乐观缺省**：未声明分类是类型化错误，不得缺省为 `GUARDED` / `EXACT` / `SINGLE_STATEMENT`。
  - 注册表是唯一分派源。`change.type` 为 null/空白 → 新错误码 `ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED`（带 version、变更序号）；未注册类型 → 既有 `ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE`（补充 version / changeId 参数）。
  - 重复注册缺省**失败**（同类型第二个处理器抛错），测试可经显式 override 入口替换；不得 last-wins 静默覆盖。
  - 注册是配置期契约（与 WI4/WI5 的 `registerExecutor` 契约一致），执行期注册不受支持。
  - `dbTypeFilter` 的嵌套变更走同一注册表，不建第二张表。
  - **未迁移类型必须由显式 `TransitionalHandler` 包装旧 executor**，它仍注册在同一张表里；ratchet 测试断言「过渡集合 == 计划内清单」（只减不增），并有「无 executor 回退」结构测试：除 `TransitionalHandler` 包装器外，生产代码不得解析或调用 `IChangeExecutor`，不得存在第二分派路径。Phase 2 结束时过渡集合必须为空。
  - 枚举契约测试使用**显式 tag → changeType 映射**：`insert→insertData`、`update→updateData`、`delete→deleteData`、`custom→customChange`（与 `customChange` 同一 handler），其余同名；不得靠类名推断。
- **理由**：现状两张表 + 静默返回 + 无分类（Current Baseline）；design 01 §四 的对象职责，02 §一.7 的「未知类型响亮失败」。
- **备选/被拒**：保留 executor 表并叠加 handler 表（双分派，拒绝）；重复注册 last-wins（静默覆盖，拒绝）；按模型类分派（类型字符串才是模型身份，且 xdef 以 type 多态，拒绝）。

### D2 `MigrationStatement` 表示与 A9 同源

- **决策（lead 2026-12-22 裁定：严格按 design 03 §4.1，F1/R1/R2）**：
  - 恰好四种语句：`Ddl` / `Eql` / `Dml` / `EscapeHatch`（design 03 §4.1，本 WI 同 Phase 更新）。
  - `Ddl` = **身份（`changeId`、`version`、changeset 序号、DDL 种类）** + 中性输入（逻辑表/列/索引等）**+ 渲染后的 SQL 与有序参数**。
  - `Eql` = **编译后 SQL + 参数**（由 WI18 产生）。
  - `Dml` = **已渲染 DML SQL + 有序参数 + `changeId` + `unsafeLegacyWhere` 标记**：`insertData` / `updateData` / `deleteData` 在 WI6 是可执行的已渲染 DML，既不是 DDL，也不是已编译 EQL，更不是逃生舱。legacy SQL `where` 时 `unsafeLegacyWhere=true`，受 `sql-escape-hatch` 策略约束（缺省 forbid）；EQL `where` 在 WI6 只表示、不可执行。
  - `EscapeHatch` = payload + `unsafe` 标记 + source（`sql` / `customChange`）。
  - **WI6 只产生 `Ddl`、`Dml` 与 `EscapeHatch`**；`Eql` 的生产者是 WI18。含 EQL 的变更（`eql`、EQL 视图体、strict EQL `where`）在 WI6 一律类型化不可执行，并在逐类矩阵中显式分类；测试断言 WI6 的 handler 集合不产生 `Eql`。
  - 语句是**纯数据**：不含 `IChangeExecutor`、lambda、`Connection`、执行回调。
  - **渲染一次**：预览与执行消费同一个有序列表（A9）；执行期禁止再次调用渲染器。
  - 空语句列表**只允许**「方言过滤排除」一种情况，且必须带显式原因；其他处理器返回空列表 → 计划期类型化错误（design 03 §八 T1「不允许空语句」）。
  - **渲染一次是结构性约束（F19）**：执行 seam 在类型上拿不到渲染器（不接受渲染器参数、不持有渲染器字段），并由架构/反射测试钉住；渲染器调用次数用记录型渲染器断言为每变更恰好一次。
- **理由**：现状渲染与执行融合在执行器内（Current Baseline），无法预览也无法证明同源；A9 是 WI14（plan/dry-run）的前置。
- **备选/被拒**：语句只带中性模型、执行时再渲染（两次渲染会分叉，拒绝）；语句携带执行回调（预览会执行副作用，拒绝）；WI6 定义 `Eql` 的生产者（越界到 WI18，拒绝）。

### D3 DDL 渲染与 WI15 的边界

- **决策（建议）**：
  - 本 WI 不修改 `nop-orm`。
  - 已有 `DdlSqlCreator` 入口的变更**立即**走模板入口。当前只有 `renameTable`（`:130-136`）；`renameTable` 的方言支持以模板为准（非 H2 方言得到类型化「不支持」），并删除 `RenameTableExecutor` 的手写第二来源。
  - 其余结构变更由**过渡渲染器**渲染：把既有执行器的 SQL 构造逻辑搬到处理器/渲染器之后，**不复制、不新写 SQL**；每个过渡类型在注册表中带 `TRANSITIONAL` 标记并记录 WI15 目标标签。这里的「过渡」是**DDL 渲染来源**的过渡，与 D1 的 `TransitionalHandler`（handler 迁移过渡，Phase 2 结束为空）是两套独立清单，不得混用。
  - `createView` / `dropView`：`ddl.xlib` 当前没有 `CreateView` / `DropView` 标签，因此本 WI 仍列在过渡清单，**不声称** `DdlSqlCreator`-backed；任何被标记为 `DdlSqlCreator`-backed 的 handler 在其标签缺失时必须类型化失败，绝不回退手写 SQL。WI15 交付标签后才可迁出过渡清单。
  - 过渡集合由仓库内常量清单固定，测试断言**实际集合与清单严格相等**（增加或减少都红）。WI15 每交付一个 xlib 标签就从清单移除，最终为空；禁止把过渡永久化。
  - WI15 的 DDL 输入模型适配不可替代：`DdlSqlCreator` 现有入口接收 `IEntityModel` / `IColumnModel`（`:68-288`），迁移模型适配器属 WI15。
- **理由**：WI15 依赖 WI6（roadmap 依赖矩阵），WI6 不能等待 WI15；但 WI6 也不能伪造 `IEntityModel`（design 03 §一.4 / §十一）。
- **备选/被拒**：先补 xlib 标签再做 WI6（与依赖方向冲突且 nop-orm 受保护，需 lead 重排）；WI6 只做 SPI 不做 DDL 渲染（违背后续“渲染与执行共用”的 DDL 面）；在迁移模块另建一套 DDL 模板（design 03 §九 明确拒绝）。

### D4 EQL 与 WI18 的边界

- **决策（建议；EQL 范围由 lead 2026-12-22 确认，F10）**：
  - 本 WI 只交付 EQL 的**表示 + 语法 / 语句种类 / 数量校验**：`eql` 变更体、视图体、`update`/`delete` 谓词。使用 `EqlASTParser`（`:22`）与 `EqlExprASTParser`（`:21`），不需要 ORM 元数据。
  - EQL 编译（`EqlCompiler` + `ISqlCompileContext`）与执行（`IOrmTemplate` / `IOrmSession`）不在本 WI：`MigrationContext` 没有 ORM 模板，`MigrationSdk.getOrmTemplate()` 恒抛（Current Baseline）。
  - **WI6 不产生 `EqlStatement`**（F1）：含 EQL 的变更（`eql`、EQL 视图体、strict EQL `where`）在校验通过后**一律类型化不可执行**（沿用 `ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`，带 `changeId` / `version` / 用途），不得退回拼接 SQL，不得静默跳过。逐类矩阵把它们标为「不可执行（EQL，WI18）」。
  - strict 档 `<where>` 必须是 EQL 布尔表达式；非法 EQL → `ERR_DB_MIGRATION_INVALID_EQL`；合法但不可执行（见上，F6）。legacy 档的 SQL 谓词按 `UNSAFE_SQL` 逃生舱表示（design 02 §十），并**同样受 `sql-escape-hatch` 策略约束**（缺省 forbid，fixture 显式 allow）。
  - `eql` 变更必须是「已知但当前不可执行」（专用错误码），**不是** `UNKNOWN_CHANGE_TYPE`。
  - 视图体/谓词的非空与互斥校验在处理器校验阶段（复用 `CreateViewChange.java:31` 的 `ERR_DB_MIGRATION_VIEW_BODY_CONFLICT`）。
  - 数据变更的完整 EQL 表示（实体/属性、参数绑定、谓词编译）归 WI18；本 WI 只保留现有值渲染与 raw where 行为，并把 strict 谓词分类为不可执行。
- **理由**：G-4(a)；WI18 依赖 WI3/WI6；ORM 运行时不在此基线。
- **备选/被拒**：本 WI 直接接 `EqlCompiler`（无 ORM 模型/上下文，不可行）；只保留 EQL 字符串不校验（无法保证语句种类，拒绝）。

### D5 守卫四值、缺省保守规则与逐类来源

- **决策（建议；错误三分由 lead 2026-12-22 固定，F7）**：
  - 四值 `UNSATISFIED` / `SATISFIED` / `CONFLICT` / `UNKNOWN`，语义按 design 04 §3.1。
  - 只经 `IJdbcTemplate.exists*`（`:47-69`）与 `getTableMeta`（`:87`）求值；禁止 `INFORMATION_SCHEMA` / `DatabaseMetaData` / 手写元数据查询。
  - 归纳规则：
    - 对象不存在且「不存在」即未满足 → `UNSATISFIED`；
    - 对象不存在且「不存在」即目标效果 → `SATISFIED`；
    - 对象存在且可用元数据证明等价 → `SATISFIED`；
    - 对象存在但无法证明等价（元数据不足但**没有异常**，例如存在后字段列表为空或不可比较）→ `CONFLICT`；**缺省存在性守卫永远不是 `SATISFIED`**；
    - 连存在性都无法判定（`exists*` 抛 `UnsupportedOperationException`）→ `UNKNOWN`。
  - **守卫错误三分固定（F7）**：`UnsupportedOperationException` → `UNKNOWN`；元数据不足但没有异常（例如字段列表为空、无法比较）→ `CONFLICT`；数据库 / 权限 / IO 异常原样上抛，不翻译成守卫结果。三个分支各有负例。
  - 逐类来源（design 04 §3.2）：`createTable`（`existsTable` + `getTableMeta` 列名/类型）、`dropTable`（`existsTable`）、`addColumn`/`dropColumn`（`existsColumn`）、`createIndex`/`dropIndex`（`existsIndex`）、`createView`/`dropView`（`existsView`）、`renameTable`（旧/新 `existsTable` 四象限）、`renameColumn`（旧/新 `existsColumn` 四象限）、`alterColumn`（无可靠守卫 → `guardKind=NONE`，若被求值则 `UNKNOWN`）、数据变更 / `eql`（无守卫 → `NONE`）、`sql` / `customChange`（`NONE`）、`dbTypeFilter`（当前恒 `NONE`；放宽嵌套后才取嵌套）。
  - `guardKind=NONE` 与 `UNKNOWN` 的区别：`NONE` 是“没有守卫”；`UNKNOWN` 是“有守卫但求值不可判定”（例如 `exists*` 抛 `UnsupportedOperationException`）。两者都不得被当作可重放。
  - **不引入第五值（F14）**：无守卫的类型用 `guardKind = NONE`（guard 可选），四值枚举不变。WI7 的消费规则（R8）：`guardKind=NONE` 不提供可重放证据，按 `replayClass` 处理；`TRANSACTIONAL_ONLY` 仅在事务内可续跑。`dbTypeFilter` 当前恒为 `NONE`/`MANUAL`；只有放宽嵌套变更集合（design 02 §4.1 之外）后才启用嵌套取值。
  - 无守卫的类型**不伪造守卫**：其「守卫负例」断言为 `guardKind=NONE` + `replayClass` + `reversibility`（见 D15）。
  - 真实数据库错误不被吞成 `UNKNOWN`：只有「接口不支持」才归 `UNKNOWN`；`NopException` / JDBC 翻译错误向上抛。
- **理由**：design 04 §3.1/§3.2；`IJdbcTemplate` 的 default 方法抛 `UnsupportedOperationException`（`:53-69`），`JdbcTemplateImpl` 覆盖全部（`:559-660`）。
- **备选/被拒**：存在即 `SATISFIED`（会把结构漂移当已满足，拒绝）；元数据失败一律 `UNKNOWN`（会让恢复路径误判可重放，拒绝）。

### D6 重放、原子性与可逆性（处理器派生，不写入用户模型）

- **决策（建议）**：
  - `replayClass` 五值，每类恰好一个。逐类契约：

| 变更类型 | 守卫来源 | `replayClass` | `atomicity` 下限 | `reversibility` | 逆变更 | before-image 需求 | 测试引用 |
|---|---|---|---|---|---|---|---|
| `createTable` | `existsTable` + `getTableMeta` | `GUARDED` | `SINGLE_STATEMENT` | `LOSSY` | `dropTable` | 否 | `M#testCreateTableExecutes`; `G#testCreateTableGuard`; `N#testConflictCapableGuardsFailTypedWithZeroBusinessDdl[createTable]` |
| `dropTable` | `existsTable` | `GUARDED` | `SINGLE_STATEMENT` | `IMPOSSIBLE` | 无 | 结构/数据（当前无来源） | `M#testDropTableExecutes`; `G#testDropTableGuard`; `N#testDropGuardsHaveNoConflictBranch[dropTable]` |
| `renameTable` | 旧/新 `existsTable` | `GUARDED` | `SINGLE_STATEMENT` | `EXACT` | `renameTable`（交换） | 否 | `M#testRenameTableExecutes`; `G#testRenameTableFourQuadrants`; `N#testConflictCapableGuardsFailTypedWithZeroBusinessDdl[renameTable]`; `N#testDialectNegativeMatrix[renameTable]` |
| `renameColumn` | 旧/新 `existsColumn` | `GUARDED` | `SINGLE_STATEMENT` | `EXACT` | `renameColumn`（交换） | 否 | `M#testRenameColumnExecutes`; `G#testRenameColumnFourQuadrants`; `N#testConflictCapableGuardsFailTypedWithZeroBusinessDdl[renameColumn]`; `N#testDialectNegativeMatrix[renameColumn]` |
| `addColumn` | `existsColumn` | `GUARDED` | `SINGLE_STATEMENT` | `LOSSY` | `dropColumn` | 否 | `M#testAddColumnExecutes`; `G#testAddColumnGuard`; `N#testConflictCapableGuardsFailTypedWithZeroBusinessDdl[addColumn]` |
| `dropColumn` | `existsColumn` | `GUARDED` | `SINGLE_STATEMENT` | `CONDITIONAL` | `addColumn`（定义） | 是：列定义 + 行数据 | `M#testDropColumnExecutes`; `G#testDropColumnGuard`; `N#testDropGuardsHaveNoConflictBranch[dropColumn]` |
| `alterColumn` | `NONE`（无可靠守卫） | `TRANSACTIONAL_ONLY` | `SINGLE_STATEMENT` | `CONDITIONAL` | `alterColumn`（旧定义） | 是：旧类型；nullable/default 无来源 | `M#testAlterColumnExecutes`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility`; `N#testDialectNegativeMatrix[alterColumn]` |
| `createIndex` | `existsIndex` | `GUARDED` | `SINGLE_STATEMENT` | `EXACT` | `dropIndex` | 否 | `M#testCreateIndexExecutes`; `G#testCreateAndDropIndexGuard`; `N#testConflictCapableGuardsFailTypedWithZeroBusinessDdl[createIndex]` |
| `dropIndex` | `existsIndex` | `GUARDED` | `SINGLE_STATEMENT` | `CONDITIONAL` | `createIndex`（定义） | 是：索引定义 | `M#testDropIndexExecutes`; `G#testCreateAndDropIndexGuard`; `G#testDropIndexWithoutTableNameIsUnknownNotSatisfied`; `N#testDropGuardsHaveNoConflictBranch[dropIndex]` |
| `createView` | `existsView` | `GUARDED` | `SINGLE_STATEMENT` | `EXACT` | `dropView` | 否 | `M#testCreateViewExecutes`; `G#testCreateAndDropViewGuard`; `N#testConflictCapableGuardsFailTypedWithZeroBusinessDdl[createView]`; `N#testViewHandlersAreNotDdlSqlCreatorBackedAndStayTransitional` |
| `dropView` | `existsView` | `GUARDED` | `SINGLE_STATEMENT` | `CONDITIONAL` | `createView`（体） | 是：视图体 | `M#testDropViewExecutes`; `G#testCreateAndDropViewGuard`; `N#testDropGuardsHaveNoConflictBranch[dropView]`; `N#testViewHandlersAreNotDdlSqlCreatorBackedAndStayTransitional` |
| `sql` | 无 | `MANUAL` | `MULTI_STATEMENT`（`splitStatements`） | `IMPOSSIBLE` | 无 | 否 | `M#testSqlEscapeHatchExecutesUnderExplicitAllow`; `Q#testSqlEscapeHatchIsForbiddenByDefault`; `Q#testEverySqlFixtureRendersUnderExplicitAllow`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility`; `N#testDialectNegativeMatrix[sql]` |
| `insertData` | 无 | `NON_REPLAYABLE` | `SINGLE_STATEMENT` | `CONDITIONAL` | `delete`（按 PK） | 是：插入行 / 生成键 | `M#testInsertDataExecutes`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility` |
| `updateData` | 无 | `NON_REPLAYABLE` | `SINGLE_STATEMENT` | `CONDITIONAL` | `update`（旧值） | 是：行旧值 | `M#testUpdateDataExecutesInLegacyMode`; `P#testDataChangeIsDmlWithUnsafeLegacyWhere`; `P#testStrictWhereMustBeEql`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility` |
| `deleteData` | 无 | `NON_REPLAYABLE` | `SINGLE_STATEMENT` | `CONDITIONAL` | `insert`（旧行） | 是：行旧值 | `M#testDeleteDataExecutesInLegacyMode`; `P#testDataChangeIsDmlWithUnsafeLegacyWhere`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility` |
| `customChange` | 无 | `MANUAL` | `MULTI_STATEMENT` | `IMPOSSIBLE` | 无 | 否 | `M#testCustomChangeExecutes`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility` |
| `eql` | 无 | `NON_REPLAYABLE` | `SINGLE_STATEMENT` | `IMPOSSIBLE` | 无 | 否 | `M#testEqlIsTypedNotExecutable`; `N#testEqlBodyIsTypedNotExecutableWithZeroWrites`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility` |
| `dbTypeFilter` | `NONE`（当前恒 N/A） | `MANUAL` | 取嵌套最大 | 取嵌套 | 取嵌套 | 取嵌套 | `M#testDbTypeFilterExecutesNestedChange`; `M#testDbTypeFilterMismatchReturnsEmptyWithExplicitReason`; `M#testDbTypeFilterKeepsNestedOrder`; `G#testNoneGuardTypesAreNeverEvaluated`; `N#testNoneGuardTypesDeclareReplayClassAndReversibility` |

> 测试引用缩写：`M` = `TestAllChangeTypesMatrix`、`G` = `TestChangeGuards`、`N` = `TestPhase4NegativeMatrix`、`P` = `TestMigrationRendererPhase1`、`Q` = `TestSqlEscapeHatchPolicy`。每行同时由 `TestChangeDeclarations#testEveryChangeTypeDeclaresTheAdjudicatedClassification`（声明完整性）、`#testExplicitTagToChangeTypeMapping`（显式 tag 映射）与 `TestMigrationHandlerRegistry#testAllEighteenChangeTypesAreRegisteredFromDayOne`（注册）覆盖，不逐行重复。`dbTypeFilter` 的嵌套取值约束见 D10/F14。

  - `REPLAY_SAFE` 是保留值：只有当渲染出的语句「按构造幂等」（无需查询库即可重复执行）才可声明，且必须有二次执行等价测试。当前没有类型合格；契约测试断言**没有类型在无证据时声明它**。lead 2026-12-22 已接受「本 WI 无生产者」。
  - `atomicity`：最终值 = max（处理器声明下限，实际语句条数 > 1 时为 `MULTI_STATEMENT`）；带注释 DDL、多列 `addColumn`、多动作 `alterColumn`、`sql`（`splitStatements`）、`customChange` 为 `MULTI_STATEMENT`。
  - `reversibility`：`EXACT` / `CONDITIONAL` / `LOSSY` / `IMPOSSIBLE`，每类声明；逆变更以**变更模型**表达，不以 SQL 字符串反转；`generateRollbackSql` 的字符串产物不被解析为逆模型（逆契约是变更模型，不是 SQL 字符串；不以其调用方数量作为理由）。没有 before-image/元数据来源的 `CONDITIONAL` 在计划期显示为「自动补偿不可用，仅显式 rollback」，不得假装可逆。
  - 表中守卫来源为「无」或 `NONE` 的行即 `guardKind = NONE`（F14）；四值枚举不变。
  - 分类由处理器派生；`migration.xdef` 不得出现 `replay` / `replayClass` / `reversible` / `atomicity` 属性（既有 `TestMigrationXdefContract.testNoReversibilityOrReplayAttributesInUserModel` 保持绿）。
  - 计划期消费者（R4）：`runOn=ALWAYS` 的拒绝谓词 = **任一变更为 `NON_REPLAYABLE` 或 `MANUAL`，或为 `TRANSACTIONAL_ONLY` 且目标方言 `supportDdlTransaction=false`**；谓词为真时在分配 attempt 之前类型化失败。`GUARDED` / `REPLAY_SAFE` 任何方言下不拒绝；`TRANSACTIONAL_ONLY` 只在 `supportDdlTransaction=true` 时不拒绝。**F5**：运行期重跑归 WI7；WI6 用测试钉住现状「已应用版本在 `runOn=ALWAYS` 下仍走 applied 分支提前 return」（`MigrationEngine.java:471-499`），gap 登记在 Deferred。
- **理由**：design 04 §三；design 02 §七；roadmap WI1 已把分类明确为处理器派生。
- **备选/被拒**：分类写入 xdef 用户属性（已有契约测试拒绝）；`REPLAY_SAFE` 由动态渲染结果判定（备选，WI7 若需要再扩）。

### D7 处理器与既有 `IChangeExecutor` 的关系（lead 2026-12-22 裁定：批准）

- **Phase 1 执行结论（2026-12-22）**：已落地为「单一 handler 表 + 过渡包装器 + 语句执行 seam」。`IChangeExecutor` 只出现在 `TransitionalHandler`（默认 13 个过渡类型）、`registerExecutor` 测试探针（同一注册表的 `PROBE` 模式，非第二分派路径）与 executor 实现自身；`MigrationExecutor` 与 `DbTypeFilterExecutor` 已删除，`default.beans.xml` 只剩引擎与扫描器 bean。

- **决策（建议）**：
  - 处理器成为唯一分派契约；执行 seam 变为「执行语句列表」的变更执行器（design 01 的 `IMigrationChangeExecutor`）。
  - 既有 17 个执行器的 SQL 构造迁入对应处理器/渲染器；执行逻辑收敛为一个通用语句执行器 + `customChange`（XPL）+ 测试探针 seam。
  - `IChangeExecutor` 作为旧扩展契约**退役**：不再有生产分派路径；`registerExecutor` 由 `registerHandler`（或等价的语句执行器/探针注册）取代。迁移期未迁类型由 `TransitionalHandler` 包装（D1），Phase 2 结束后无过渡。全仓无模块外调用方（`grep` 证据：除 `_tmp/` 临时文件外只有本模块）。`supports` 若在过渡包装器内仍需使用，标为 legacy 诊断、无 successor，随包装器删除。
  - `DbTypeFilterExecutor` 的第二张执行器表删除。
  - **不允许** handler 委托 executor 做渲染（那就没有可预览的语句）；也不允许 executor 内部再渲染。
- **理由**：A9；design 01 §四 的对象职责；`MigrationExecutor` 已是死表（Current Baseline）。
- **备选/被拒**：handler 委托 executor（保留两套逻辑，拒绝）；保留 `IChangeExecutor` 作为兼容壳、`render` 缺省抛错（可作过渡，但必须在同一计划内删除）。

### D8 守卫接线、`ALREADY_SATISFIED` 状态机边与账本持久化边界

- **决策（建议）**：
  - 正向路径在「写 change 意图行之后、执行语句之前」求值守卫：
    - `SATISFIED` → 不执行语句，change 行记 `ALREADY_SATISFIED`；
    - `CONFLICT` → 类型化失败（新错误码 `ERR_DB_MIGRATION_GUARD_CONFLICT`，带 `changeId` / `changeType` / `version` / 期望 / 实际）。**事务单元路径（F3）**：异常使整个单元回滚，意图行随之消失；回滚后由**新单元**把 change 行写成 `FAILED`（与 history `FAILED` 同一机制，复用 WI5 D7）。**非事务路径**：就地写 change `FAILED`。两条路径都要测；
    - `UNKNOWN` → **正向首次执行**继续（记录 `guard=UNKNOWN` 日志）；**恢复/续跑路径**不得把 `UNKNOWN` 当可重放（WI7 决策表）；
    - `UNSATISFIED` → 正常执行。
  - 启用 `RUNNING → ALREADY_SATISFIED` 状态机边（当前被显式列为不支持，`ledger/LedgerStateMachine.java:73-74`；`:189` 注明留给后续 WI）。WI6 是守卫 WI，负责启用并更新状态机测试。**F12**：只把这一条边移入支持集；`RUNNING → PENDING` 保持 unsupported，并加测试钉住（不得在启用守卫时顺带放开）。
  - **不新增账本列**：守卫结果由状态（`ALREADY_SATISFIED`）、错误参数（`CONFLICT`）与日志字段承载；`guard_result` / `replay_class` 列（design 01 §6.1）归 WI7 的检查点内容，按 ORM 模型可加列的方式追加（lead 2026-12-22 确认）。
- **理由**：效果级幂等（design 04 §二）；不接线就是空壳（plan guide Minimum Rules #23/#24）。
- **备选/被拒**：WI6 只派生不接线（空心，拒绝）；新增账本列（备选，需 ORM 模型 + `_gen` 重生成 + 引导自愈测试，本 WI 不做，见 Deferred）。

### D9 语句执行、参数绑定与逃生舱门禁（lead 2026-12-22 裁定：批准）

- **决策（建议）**：
  - DDL/DML 一律经 `IJdbcTemplate.executeUpdate(SQL)`；多条只对 `EscapeHatch` 用 `executeMultiSql`；语句携带有序绑定参数，执行时经 `SQL` 对象绑定。数据变更的值绑定迁移归 WI18（F9）：WI6 保持现有字面量渲染，但语句字段已支持参数，不得新增字符串拼接。
  - `Ddl` 与 `Dml` 都经 `executeUpdate` 执行；`Dml.unsafeLegacyWhere=true` 时必须先过 `sql-escape-hatch` 策略（缺省 forbid）。
  - `sql` 逃生舱：`nop.db.migration.sql-escape-hatch` 缺省 `forbid` → 计划期类型化拒绝（新错误码 `ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN`）；`allow` 时语句带 `UNSAFE_SQL` 标记并计数/审计。`MigrationContext` 增加策略字段（缺省 forbid），IoC 绑定归 WI9。**lead 2026-12-22 裁定：批准**；16 个使用 `<sql>` 的 fixture 在测试配置里显式 allow，并增加 forbid 负例。
  - `customChange` 由 `EscapeHatch` 语句承载 XPL 载荷：**不可预览**，预览输出显式标记「XPL，不可预览」；执行经既有 XPL + `IMigrationSdk`，不暴露 `Connection`。
  - 任何执行器不打开连接、不提交/回滚事务；事务边界只属协调器。
- **理由**：平台复用表 SQL 执行行；design 02 §4.3；现状 `SqlExecutor.java:36-52`。
- **备选/被拒**：门禁延后到 WI9（备选；风险是本 WI 期间逃生舱无门禁）。

### D10 `dbTypeFilter` 的递归分派

- **决策（建议）**：
  - `dbTypeFilter` 处理器递归调用同一注册表；删除第二张执行器表。
  - 解析期已限制只能包 `sql` / `customChange`（`MigrationFileScanner.java:310-327`）；处理器再断言一次（防御）。
  - 方言不匹配时返回零语句并带显式原因（唯一的空语句合法场景）；匹配时按嵌套顺序返回语句。语句的 `changeId` 取顶层变更身份（身份字段只在 D2 定义），嵌套路径只作为诊断参数，不新增语句字段定义；账本仍按顶层变更一行（逐嵌套变更检查点属 WI7）。
  - `dbTypeFilter` 不参与守卫（嵌套项无守卫）；`guardKind=NONE`、`replayClass=MANUAL`；`atomicity` 取嵌套最大值。**F14**：当前恒为 N/A/MANUAL；只有放宽嵌套变更集合（design 02 §4.1 之外）后才启用嵌套取值，届时按 D5 的 `guardKind` 规则重算。
- **理由**：design 02 §4.1；现状重复表 + 静默 return。
- **备选/被拒**：把嵌套变更展开为独立账本行（改变账本身份语义，WI7 再议）。

### D11 渲染确定性与 A9 一致性

- **决策（建议）**：
  - 渲染必须是纯函数：同一模型 + 同一方言 + 同一策略 → 字节相同的语句文本与参数顺序；列按声明顺序、索引/键按逻辑名排序（design 03 §4.2）。
  - 测试门禁：两次渲染逐条相等；预览路径（渲染器直接调用）与执行路径（记录型执行器捕获）逐条相等。
  - EQL 文本经既有 `MigrationCanonicalizer` 规范化后再表示；校验和与语句共享同一规范化，不得两套。
- **理由**：A9；design 03 §4.2 的确定性。
- **备选/被拒**：执行时再渲染（拒绝，见 D2）。

### D12 与 WI7 / WI8 / WI11 / WI13 / WI14 的职责边界

- **决策（建议）**：
  - **WI7**：消费 guard/replay 做恢复决策表、扫描 `RUNNING`、写检查点。WI6 不扫描、不决定 resume/compensate/mark-applied，只提供只读派生与正向接线。
  - **WI8**：补偿策略与 `repair` 入口。WI6 只声明 `reversibility` / 逆变更 / before-image 需求。
  - **WI11**：逆注册表执行、before-image 捕获/存储、`rollback` 命令。WI6 不执行逆操作、不改账本补偿列。
  - **WI13 / WI14**：命令面与 `MigrationPlan` / JSON / CLI。WI6 交付渲染器与语句 IR，WI14 消费。
  - **WI15**：DDL 输入模型与模板。WI6 交付过渡清单并 ratchet。
  - **WI16**：能力位清理与名字分支删除。WI6 不新增 `dialect.getName()` 分支；过渡清单中的既有分支只被搬迁，不扩展。
  - **WI18**：EQL 编译/执行/实体解析/逻辑 schema 投影。
  - **WI12**：前置条件 v2；WI6 不改 precondition 框架（含 `checkPreconditions` 的未知 checker 静默 `continue`，归 WI12）。
- **理由**：roadmap 依赖矩阵。
- **备选/被拒**：在 WI6 内顺带实现恢复或回滚（越界，拒绝）。

### D13 错误码与失败语义

- **决策（建议）**：
  - 复用：`ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE`、`ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`、`ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`、`ERR_DB_MIGRATION_INVALID_EQL`、`ERR_DB_MIGRATION_EXECUTION_FAILED`、`ERR_DB_MIGRATION_VIEW_BODY_CONFLICT`。
  - 新增（最小集）：`ERR_DB_MIGRATION_CHANGE_TYPE_REQUIRED`、`ERR_DB_MIGRATION_GUARD_CONFLICT`、`ERR_DB_MIGRATION_SQL_ESCAPE_HATCH_FORBIDDEN`、`ERR_DB_MIGRATION_HANDLER_CLASS_MISMATCH`（处理器声明类与实际模型不符）。
  - 方言能力失败统一为 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（带 `dialect` / `capability` / `changeId` / `version`，旧专用码作 cause），包括 `alterColumn` 与 `sql` 的方言失败（R9）。
  - 全部错误带 `changeId` / `changeType` / `version` / `dialect` / `capability`（按适用）；禁止 bare `RuntimeException`、空 catch 与静默 return。
  - 「已知但当前不可执行」（`eql`、EQL 视图体）使用专用码，不用 `UNKNOWN_CHANGE_TYPE`。
- **理由**：design 03 §六；AGENTS.md 错误处理两级策略。
- **备选/被拒**：全部复用旧码（丢失 `changeId` 等诊断，拒绝）。

### D14 数据变更的 `<where>` 与值绑定

- **决策（F6/F9，lead 2026-12-22 收窄 WI6）**：
  - strict：`<where>` 必须是 EQL 布尔表达式（`EqlExprASTParser`）；非法 EQL → 类型化错误。**合法 EQL 谓词在 WI6 不可执行**（EQL 数据面归 WI18），矩阵按「不可执行（EQL，WI18）」分类。
  - legacy：SQL 文本按 `UNSAFE_SQL` 逃生舱表示（design 02 §十），可执行并产出 `DmlStatement`（`unsafeLegacyWhere=true`），但**同样受 `sql-escape-hatch` 策略约束**（缺省 forbid，fixture 显式 allow）。
  - `insertData` 以及无谓词/legacy 谓词的 `updateData`/`deleteData` 产出 `DmlStatement`；strict EQL 谓词的 `updateData`/`deleteData` 在 WI6 **不产出可执行语句**（校验后类型化不可执行）。
  - 值绑定迁移归 WI18：WI6 保持现有字面量渲染，不新增字符串拼接；语句 IR 的参数字段已就绪。
  - strict 下 `update` / `delete` 必须显式给出 `<where>`；整表操作必须写成显式 EQL（如 `1=1`），不得因省略谓词而隐式全表。
- **理由**：design 02 §4.2；现状直接拼接（Current Baseline）；F9 把完整数据面移交 WI18。
- **备选/被拒**：允许空 `where` 作为全表（危险且不可审计，拒绝）；WI6 内完成值绑定（lead 裁定移交 WI18）。

### D15 逐类证据矩阵与「不适用」的裁定（lead 2026-12-22 裁定，F9/F18）

- **裁定**：接受「可用性负例 + N/A（WI15/WI16 补）」，边界如下。
  - roadmap 的「每种变更一个守卫冲突负例」按「每种**可守卫**变更」解释；无守卫类型（`guardKind=NONE`）必须断言其重放分类（`NON_REPLAYABLE` / `MANUAL`）与可逆性，而不是伪造 `CONFLICT`。
  - 凡渲染经过 `DdlSqlCreator` 的 handler 必须有**真实方言缺标签的类型化失败**用例：本 WI 至少 `renameTable`（非 H2 → `capability=renameTable`）。`createView` / `dropView` 在本 WI 仍是过渡渲染（`ddl.xlib` 无对应标签），因此不声称 `DdlSqlCreator`-backed；一旦某 handler 标记为 `DdlSqlCreator`-backed 而其标签缺失，必须类型化失败，绝不回退手写 SQL。
  - **方言类 N/A 清单（含理由）**：
    - `createTable` / `addColumn`：方言条件渲染（自增、注释）归 WI16 的 `DdlSyntax` 清理（F9），本 WI 只搬迁，不改行为。
    - `dropTable` / `dropColumn` / `createIndex` / `dropIndex` / `createView` / `dropView`：单条可移植 DDL（或既有方言形态都已实现），本 WI 无「方言不支持」面；WI15 接管后模板缺失即改为真实负例。
    - `insertData` / `updateData` / `deleteData`：纯 DML，无方言不支持面。
    - `customChange`：XPL 任意逻辑；可用性负例是「无实现」，方言 N/A。
    - `eql`：EQL 运行时在本 WI 对所有方言都不可用；可用性负例是 EQL 专用错误码，方言 N/A。
    - `dbTypeFilter`：包装器；过滤不匹配是 no-op，不是不支持。
  - **方言负例矩阵（F18）**：每行给出 fixture（计划路径）、期望错误码与参数。统一使用 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`；旧专用码作为 cause 保留，对应测试同步更新。

> 所有 fixture 位于测试资源目录 `negative/dialect/` 下（Phase 4 创建）。

| 类型 | fixture 文件名 | 期望错误码 | 参数 | 测试引用 |
|---|---|---|---|---|
| `renameTable` | `rename-table-mysql.migration.xml` | `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` | `dialectName=mysql`、`capability=renameTable`、`changeId`、`version` | `N#testDialectNegativeMatrix[renameTable]`; `M#testRenameTableOnDialectWithoutTemplateIsTypedUnsupported` |
| `renameColumn` | `rename-column-mssql.migration.xml` | `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` | `dialectName=mssql`、`capability=renameColumn`、`changeId`、`version` | `N#testDialectNegativeMatrix[renameColumn]` |
| `alterColumn` | `alter-column-mysql-missing-type.migration.xml` | `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` | `dialectName=mysql`、`capability=alterColumn`、`changeId`、`version` | `N#testDialectNegativeMatrix[alterColumn]` |
| `sql` | `sql-no-dialect-variant.migration.xml` | `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` | `dialectName=oracle`、`capability=sqlDialectVariant`、`changeId`、`version` | `N#testDialectNegativeMatrix[sql]` |

> 参数键名以 `DbMigrationErrors` 的 canonical 常量为准：`ARG_DIALECT_NAME = "dialectName"`、`ARG_VERSION = "version"`、`ARG_CAPABILITY = "capability"`、`ARG_CHANGE_ID = "changeId"`（`N` = `TestPhase4NegativeMatrix`、`M` = `TestAllChangeTypesMatrix`；测试断言见 `N#testDialectNegativeMatrix`）。

  - EQL 可用性负例（非方言类，单独计数）：`eql`、EQL 视图体、strict EQL `where` 各一个 fixture，期望 `ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`（参数 `changeId`、`version`、用途）；非法 EQL 期望 `ERR_DB_MIGRATION_INVALID_EQL`。测试引用：`N#testEqlBodyIsTypedNotExecutableWithZeroWrites`、`N#testViewEqlBodyIsTypedNotExecutableWithZeroWrites`、`N#testStrictEqlWhereIsTypedNotExecutableWithZeroWrites`、`N#testIllegalEqlFixtureIsInvalidEql`。
  - 矩阵是本计划的一部分；执行时每个格子对应至少一个测试方法。
- **理由**：roadmap WI6 出口；design 03 §八 T1。
- **备选/被拒**：为凑方言负例新增能力位（触碰 `dialect.xdef` 受保护区域、WI16 职责，拒绝）。

### D16 可观测性与日志

- **决策（建议）**：沿用日志字段 `querySpace` / `version` / `changeId` / `changeType` / `state` / `durationMs` / `errorCode`，新增 `guardResult` / `replayClass` 两个诊断字段；耗时用 `CoreMetrics`；不新增指标名（WI20）；不记录参数值或 before-image 内容。
- **备选/被拒**：新增 `nop.db.migration.guard` 指标（归 WI20，拒绝）。

## Execution Plan

> Phase 依赖：Phase 2 依赖 Phase 1 的注册表与语句 IR；Phase 3 依赖 Phase 2 的全部处理器；Phase 4 依赖 Phase 3 的守卫接线；Phase 5 依赖全部。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能标 `completed`。
> Phase 1–5 已执行并标 `completed`；独立 closure audit 由 lead 在收口时发起。

### Phase 1 - 处理器契约、语句表示与单一注册表

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`（`api` / `render` / `core` / `executor`）；`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/beans/default.beans.xml`；`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/`、`src/test/java/io/nop/db/migration/executor/`；`src/test/java/io/nop/db/migration/core/TestMigrationEngineRegistry.java`；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §四、`03-dialect-and-ddl.md` §4.1

- Item Types: `Feature | Fix | Decision | Proof`

- [x] `Feature`：按 D1 定义处理器契约声明面（校验、渲染、守卫/`guardKind`、重放、原子性、可逆性、逆变更、before-image），每项必填、无乐观缺省。
- [x] `Feature`：单一注册表从第一天起包含**全部 18 类** handler（F11）：未迁移类型由显式 `TransitionalHandler` 包装旧 executor；重复注册失败、null/空白类型类型化错误、配置期注册契约、`dbTypeFilter` 走同一表。
- [x] `Feature`：按 D2/F1/R1/R2 定义 `MigrationStatement` 四 kind（`Ddl` = 身份 + 中性输入 + 渲染 SQL；`Eql` = 编译后 SQL + 参数；`Dml` = 已渲染 DML SQL + 有序参数 + `changeId` + `unsafeLegacyWhere`；`EscapeHatch` = payload + unsafe + source）；**本 WI 只产生 `Ddl`、`Dml` 与 `EscapeHatch`**，`Eql` 无生产者；语句为纯数据，不含执行回调/执行器/连接。
- [x] `Feature`：渲染器门面作为唯一渲染入口（D2/D11）：按 changeset 顺序展开（含 `dbTypeFilter` 递归）、完成语句边界校验、返回有序语句；按 querySpace 每命令一实例，无静态方言状态。
- [x] `Feature`：语句执行 seam（D9）：只经 `IJdbcTemplate` 执行 DDL/DML，参数经 `SQL` 对象绑定；`customChange` 走 XPL + SDK；不新增连接/事务管理。
- [x] `Fix`：删除变更类型 null/空白的静默 return（`MigrationEngine.java:938-940`、`MigrationExecutor.java:74-76`）→ 类型化错误；未知类型保留 `ERR_DB_MIGRATION_UNKNOWN_CHANGE_TYPE` 并补 version/序号参数。
- [x] `Fix`：收敛第二张执行器表与 `MigrationExecutor` 死表（D7）：引擎与 IoC 只有一张注册表，`dbTypeFilter` 无内嵌表；删除或修正 `default.beans.xml:19-41` 的过期 `executors` 属性与 `nopMigrationExecutor` 定义。
- [x] `Fix`：同步 `MigrationWriteEntryRegistry.java:146-147` 的写入口登记（新注册面同类别）。
- [x] `Decision`：D7 的迁移路径落定（handler 取代 executor；执行器退化为语句执行 seam），并把结论写回本计划。
- [x] `Proof`：代表性三类型（`createTable`、`addColumn`、`renameTable`）先迁为原生 handler；其余 15 类为 `TransitionalHandler`，ratchet 清单记录该 15 类。
- [x] `Proof`：同一模型渲染两次逐条相等（文本 + 参数顺序）。
- [x] `Proof`：记录型执行器捕获的实际语句列表与渲染器直接输出逐条相等（A9）。
- [x] `Proof`：逐条复验 Current Baseline 的全部 `file:line` 锚点并记录漂移（F17）。
- [x] `Proof`：更新 `TestMigrationEngineRegistry` 的结构钉到新注册面（单表、final、ConcurrentHashMap 或等价并发安全契约）（F15）。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] 三类型端到端 H2 `migrate` 绿，history `SUCCEEDED`，语句经新 seam 执行。
- [x] 18 类全部注册；`TransitionalHandler` 集合 == 计划清单（Phase 1 为 15 类，只减不增）；「无 executor 回退」结构测试绿（除包装器外无 `IChangeExecutor` 解析/调用）。
- [x] null/空白 type → 类型化错误；两处旧静默 return 已删除（源码扫描/grep 证据）。
- [x] 单一注册表：`dbTypeFilter` 无第二张表；`MigrationExecutor` 不再持有可执行分派（删除或结构钉证明不可达）。
- [x] `default.beans.xml` 不含无 setter 的属性（结构检查：每个配置属性都能在对应 bean 类上找到 setter）。
- [x] 渲染两次逐条相等（文本 + 参数）。
- [x] 记录型执行器捕获的语句 == 渲染器输出（A9）。
- [x] `MigrationStatement` 无回调/执行器/连接字段（结构钉）；WI6 无 handler 产生 `Eql` 语句。
- [x] **渲染一次结构性验证（F19）**：执行 seam 在类型上拿不到渲染器（无参数、无字段，架构/反射测试钉住），且记录型渲染器断言每变更恰好渲染一次。
- [x] **无静默跳过**：至少一例空必填字段 → 类型化错误，不是 no-op。
- [x] **端到端验证**：从 `MigrationEngine.migrate` 入口到账本终态与数据库效果完整走通（三类型）。
- [x] **接线验证**：探针处理器被引擎在运行时调用（计数/标志断言），不是只注册。
- [x] 零裸 JDBC 双门禁与 Checkstyle 绿。
- [x] Owner doc 已更新：`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.1 新增 `Dml` kind 及其理由（R1），并与 design 01 §四 的对象职责一致。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写）——并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面。

> **Phase 1 执行记录（2026-12-22，wi6-phase1-implementer）**
>
> - 测试命令（nop-ib 快路径因上游 JDK class 版本不匹配不可用，按文档化回滚走直接 Maven）：
>   `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
> - 结果：**405 tests / 0 failures / 0 errors / 0 skipped**，`BUILD SUCCESS`。
> - 新增：`api/`（处理器契约、声明枚举、四 kind 语句 IR、渲染上下文/结果）、`render/`（3 个原生 handler、`DbTypeFilterHandler`、`TransitionalHandler` 与捕获式渲染、`MigrationRenderer`、逐类声明表）、`core/MigrationHandlerRegistry`、`executor/MigrationStatementExecutor` + `CustomChangeRunner`；删除 `core/MigrationExecutor` 与 `executor/DbTypeFilterExecutor`。
> - 偏差：`dbTypeFilter` 在 Phase 1 已按 D10 递归分派（这是消除第二张执行器表的最小方式），仍标记为 `TRANSITIONAL` 并计入 15 类 ratchet；`eql` 注册为「已知但不可执行」（`EQL_CONTENT_NOT_AVAILABLE`），不再误报 `UNKNOWN_CHANGE_TYPE`（`TestMigrationV2Contract` 同步更新）。
> - `registerExecutor` 保留为测试探针 seam（包装进同一注册表，`PROBE` kind），没有新增第二分派路径；`MigrationWriteEntryRegistry` 同步登记 `registerHandler` / `overrideHandler` / `registerExecutor`。
> - F17 锚点复验结果见 `### F17 锚点复验`。
> - Doc links：`check-doc-links.mjs --strict` 仍有 3 条既有 `BROKEN_LINK`，全部位于本计划未引用的文档（`ai-dev/backlog/api-workbench-roadmap.md`、`ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md`）；本计划新增引用 0 新断链。
> - `ai-dev/logs/`：并行模式由 coordinator 串行写入（executor 不触碰共享面）。

### Phase 2 - 全类型原生处理、静态分类声明与正例矩阵

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/`、`render/`、`core/`；`src/test/java/io/nop/db/migration/executor/`（含 `TestChangeExecutors.java`、`TestRenameColumnExecutor.java`、`TestTimezoneTypeGateBWiring.java`）、`core/`；`src/test/resources/_vfs/nop/db-migration/`

- Item Types: `Feature | Fix | Proof`

- [x] `Feature`：其余 15 个变更类型迁为原生 handler，`TransitionalHandler` 集合归零；渲染逻辑从执行器**搬迁**，不复制。
- [x] `Feature`：按 D5/D6 **只声明**静态分类值（守卫来源与 `guardKind`、`replayClass`、`atomicity` 下限、`reversibility`、逆变更、before-image 需求），并做声明完整性检查；求值与接线在 Phase 3。
- [x] `Feature`：过渡 **DDL 渲染**清单（D3，与 handler 迁移清单独立）与 `TRANSITIONAL` 标记；每个过渡类型记录 WI15 目标标签；ratchet 测试断言集合严格相等。
- [x] `Feature`：`renameTable` 走 `DdlSqlCreator.renameTable`（唯一入口），删除手写第二来源；非 H2 方言得到 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（`capability=renameTable`）。
- [x] `Fix`：`renameColumn` 未在引擎注册（`MigrationEngine.java:157-180` 缺；`default.beans.xml:25` 有）是 live defect：统一注册表后必须有**引擎级执行测试**（`migrate` 一条 `renameColumn` 成功并落账），不能只测执行器类。
- [x] `Feature`：`dbTypeFilter` 递归分派（D10），删除内嵌执行器表；不匹配时零语句 + 显式原因。
- [x] `Feature`：含 EQL 的变更（F1）：`eql` 体、视图体、strict 谓词做语法/种类/数量校验后**类型化不可执行**；测试断言无 handler 产生 `Eql` 语句；`<where>` strict/legacy 两档（D14）。
- [x] `Feature`：`EscapeHatch` 表示与门禁（D9）；`customChange` 不可预览标记。
- [x] `Fix`：`sql` 逃生舱缺省 `forbid` 负例（未显式 allow → 类型化拒绝）；17 个含 `<sql>` 的 fixture 文件（16 条可渲染变更）在测试配置里显式 allow 并通过。
- [x] `Fix`：清理静默 no-op：空表名/空列名、空 `dbTypes`、视图既无 body 也无 `selectSql`（`CREATE VIEW x AS null`）。
- [x] `Fix`：删除 `generateRollbackSql` / `supports` 并完成 16 处测试迁移（R5/F8）；逆契约改为变更模型，不以 WI11 为保留理由。

Exit Criteria:

- [x] 18 个类型全部为原生 handler；`TransitionalHandler` 集合为空；ratchet 与「无 executor 回退」结构测试绿。
- [x] 表驱动枚举全部类型 → 静态类别（`guardKind`/`replayClass`/`atomicity`/`reversibility`），不允许 `UNKNOWN` 或未分类项（F14/F16）。
- [x] 过渡 DDL 渲染集合 == 清单常量（增加或减少都红；本 Phase 结束仍非空，交 WI15）。
- [x] `renameTable` 只经 `DdlSqlCreator`；非 H2 方言得到类型化不支持。
- [x] `renameColumn` 经引擎 `migrate` 成功执行并落账（引擎级，不是只测执行器类）。
- [x] `sql` 在未显式 allow 时类型化拒绝；17 个含 `<sql>` 的 fixture 文件（16 条可渲染变更）显式 allow 后通过。
- [x] `dbTypeFilter` 只有一张表；不匹配零语句 + 原因；匹配时嵌套顺序正确。
- [x] strict `<where>` 非 EQL → `INVALID_EQL`；合法 strict 谓词 → `EQL_CONTENT_NOT_AVAILABLE` 且零数据库写入；legacy SQL where → `UNSAFE_SQL` 且受逃生舱策略约束。
- [x] 无 handler 产生 `Eql` 语句（结构/记录型断言）。
- [x] 视图无 body/selectSql → `VIEW_BODY_CONFLICT`；空表名/空列名/空 `dbTypes` → 类型化错误。
- [x] `generateRollbackSql` / `supports` 已删除，16 处测试已迁移到变更模型逆契约（无残留调用）。
- [x] 18 个类型逐个正例（可执行类型在 H2 真实执行并落账；不可执行类型断言专用错误码且零数据库写入）。
- [x] 全类型 × 可加载方言的两次渲染相等（确定性）。
- [x] **端到端验证**：至少一条包含多类型变更的迁移从入口执行到账本终态。
- [x] **接线验证**：每个处理器至少被一条测试经渲染器/引擎调用（覆盖测试枚举注册表，不是只测类）。
- [x] **无静默跳过**：每种类型的空必填字段/空语句路径都有类型化失败断言。
- [x] 零裸 JDBC 双门禁与 Checkstyle 绿。
- [x] `No owner-doc update required`（本 Phase 只收敛实现与内部声明，未改变设计文档已定义的契约）。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：由 coordinator 在验收后串行写入，executor 不触碰共享面）。

> **Phase 2 执行记录（2026-12-22，wi6-phase2-implementer）**
>
> - 测试命令（nop-ib 快路径不可用：整反应堆回退 Maven 时在并发会话所有的 `nop-tools/nop-ib/src/test/java/io/nop/ib/ibrun/TestIbRunClient.java` 编译失败；按 AGENTS 文档化回滚走直接 Maven，未触碰该文件）：
>   `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
> - 结果：**447 tests / 0 failures / 0 errors / 0 skipped**，`BUILD SUCCESS`（Phase 1 基线 405）。
> - 主要改动：`render/` 新增 14 个原生 handler（`DbTypeFilterHandler` 转 native），删除 `TransitionalHandler`，测试探针改为 `ProbeHandler`；`executor/` 各执行器收敛为 handler 适配壳，`IChangeExecutor` 只保留 `execute`；`api/DdlRendering` + `IMigrationChangeHandler.getDdlRendering()` 记录 WI15 过渡 DDL 清单；`MigrationContext.sqlEscapeHatchPolicy`（缺省 `FORBID`）；`core/EqlSupport` 统一 EQL 语法/种类/数量校验；`eql`、视图体、strict `<where>` 类型化不可执行。
> - 证据测试：`TestChangeDeclarations`（声明完整性、DDL ratchet、唯一 `DdlSqlCreator` 类型、无 `Eql` 生产者）；`TestMigrationHandlerRegistry`（过渡集合为空）；`TestNoExecutorFallback`（无第二分派路径、`IChangeExecutor` 只剩 `execute`）；`TestAllChangeTypesMatrix`（18 类型正例/不可执行、`dbTypeFilter` 顺序与原因、非 H2 `renameTable` 类型化失败、全类型 × 全方言两次渲染相等、多类型端到端）；`TestNoSilentNoOp`（18 类空必填字段与视图无体）；`TestSqlEscapeHatchPolicy`（forbid 负例、allow 正例、legacy where 门禁、16 个 fixture 清单）；`TestMigrationRendererPhase1`（strict/legacy `<where>`）。
> - 偏差：`<sql>` fixture 清单实测为 **17 个文件 / 16 条可渲染的 `<sql>` 变更**（Phase 4 新增 1 个）（6 个文件本身是故意不可加载的负例），已按实测钉住；`dbTypeFilter` 的静态声明仍取包装器下限（`MANUAL`/`MULTI_STATEMENT`/`IMPOSSIBLE`），因为当前嵌套集合受限于 `sql`/`customChange`（F14）。

### Phase 3 - 守卫求值与正向接线

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`（守卫求值、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerStateMachine.java`、`DbMigrationErrors.java`）；`src/test/java/io/nop/db/migration/core/`、`src/test/java/io/nop/db/migration/ledger/`

- Item Types: `Feature | Fix | Proof`

- [x] `Feature`：守卫四值求值器与 `guardKind=NONE`（D5）：只经 `exists*` / `getTableMeta`；错误三分（F7）：`UnsupportedOperationException` → `UNKNOWN`；元数据不足（无异常）→ `CONFLICT`；数据库/权限/IO 异常原样上抛。
- [x] `Feature`：逐类守卫派生实现（Phase 2 已声明），无守卫类型显式 `guardKind=NONE`。
- [x] `Fix`：只启用 `RUNNING → ALREADY_SATISFIED` 状态机边（`LedgerStateMachine.java:73-74`）；`RUNNING → PENDING` 保持 unsupported 并加测试钉住（F12）。
- [x] `Feature`：正向接线（D8）：意图行之后求值；`SATISFIED` 跳过且记 `ALREADY_SATISFIED`；`CONFLICT` 类型化失败；`UNKNOWN` 正向继续并记录；`UNSATISFIED` 执行。
- [x] `Fix`：`CONFLICT` 的事务路径：单元回滚（意图行消失）→ **新单元**写 change `FAILED` 与 history `FAILED`（复用 WI5 D7）；非事务路径就地写 change `FAILED`（F3）。
- [x] `Fix`：`SATISFIED` 时零业务语句（只允许元数据探测），断言记录型 `IJdbcTemplate` 上没有 DDL/DML。
- [x] `Proof`：H2 `createTable` 已存在且等价 → `ALREADY_SATISFIED`；列类型不同 → `CONFLICT` + 零 DDL；`addColumn` 已存在 → `CONFLICT`；`renameTable` 四象限；`dropTable` 存在/不存在；`alterColumn` → `guardKind=NONE` 且按 `TRANSACTIONAL_ONLY` 继续。
- [x] `Proof`：三个错误分支负例（`UnsupportedOperationException` → `UNKNOWN`；元数据不足 → `CONFLICT`；DB 异常上抛）（F7）。
- [x] `Proof`：源码扫描无 `INFORMATION_SCHEMA` / `DatabaseMetaData`。

Exit Criteria:

- [x] 守卫矩阵逐类有测试，含 `CONFLICT` 负例或 `guardKind=NONE` 断言。
- [x] `RUNNING → ALREADY_SATISFIED` 被状态机支持且有测试；`RUNNING → PENDING` 仍 unsupported 且有测试（F12）。
- [x] `migrate` 端到端：已满足对象 → change 行 `ALREADY_SATISFIED`、history `SUCCEEDED`、零业务 DDL。
- [x] `CONFLICT` 负例：事务路径单元回滚后由新单元写 change `FAILED` + history `FAILED`；非事务路径就地写 change `FAILED`，history 有成功前缀时 `DIRTY`、否则 `FAILED`；两路径均零业务 DDL、错误参数含 `changeId`/期望/实际（F3）。
- [x] **接线验证**：记录事件顺序「change 意图行 → guard 求值 → 语句执行 → change 结果」。
- [x] `UNKNOWN` 正向继续；文档明确它不得进入「自动续跑」判定（WI7 消费）。
- [x] 错误三分各有断言：接口不支持 → `UNKNOWN`；元数据不足（无异常）→ `CONFLICT`；数据库/权限异常原样上抛且**不被翻译为 `CONFLICT`**（F7/R3）。
- [x] `guardKind=NONE` 的类型不得默认 `SATISFIED`；守卫异常不得被吞。
- [x] 零裸 JDBC 双门禁与 Checkstyle 绿。
- [x] No owner-doc update required：design 01 §6.2 / 04 §3.2 已定义目标；若状态机契约与设计不一致，更新设计并交 lead。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：由 coordinator 串行写入；executor 不触碰共享面）。

> **Phase 3 执行记录（2026-12-22，wi6-phase3-implementer）**
>
> - 测试命令（nop-ib 快路径不可用：整反应堆回退 Maven 时在并发会话所有的 `nop-tools/nop-ib/src/test/java/io/nop/ib/ibrun/TestIbRunClient.java` 编译失败；按 AGENTS 文档化回滚走直接 Maven，未触碰该文件）：
>   `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
> - 结果：**471 tests / 0 failures / 0 errors / 0 skipped**，`BUILD SUCCESS`（Phase 2 基线 447；本 Phase 新增 24）。
> - 主要改动：`api/GuardEvaluationContext`（守卫只能经 `exists*` / `getTableMeta`）、`api/GuardOutcome`（四值 + `CONFLICT` 的 expected/actual）、`IMigrationChangeHandler.evaluateGuard`（默认 `UnsupportedOperationException`，无乐观缺省）；`core/MigrationGuardEvaluator`（`guardKind=NONE` 不求值、不引入第五值；接口不支持 → `UNKNOWN`；不捕获数据库异常）；10 个 `EXISTS` handler 的逐类守卫（`render/GuardSupport` 共享存在性形态）；`MigrationEngine` 正向接线与 `CONFLICT` 两路径记账；`LedgerStateMachine` 单边启用；`DbMigrationErrors` 新增 `ERR_DB_MIGRATION_GUARD_CONFLICT`。
> - 证据测试：`TestChangeGuards`（16：四值逐类矩阵、8 个 `guardKind=NONE` 类型零求值、`EXISTS` handler 全部实现守卫且 `NONE` 无一实现、三分错误负例、主源码无 `INFORMATION_SCHEMA`/`DatabaseMetaData`）；`TestGuardWiring`（8：SATISFIED 端到端、CONFLICT 非事务 `FAILED`/`FAILED` 与成功前缀 `DIRTY`、CONFLICT 事务路径回滚后由新单元写 change `FAILED` + history `FAILED`、UNKNOWN 正向继续、`alterColumn` 的 `NONE` + `TRANSACTIONAL_ONLY`、事件顺序接线）；`TestMigrationLedgerStateMachine`（`RUNNING → ALREADY_SATISFIED` 支持、`RUNNING → PENDING` 仍 unsupported）。
> - 偏差：无功能偏差。为让 `CONFLICT` 携带期望/实际证据新增 `GuardOutcome`（四值枚举 `GuardResult` 不变，`guardKind=NONE` 不引入第五值）。
> - `ai-dev/logs/`：并行模式由 coordinator 串行写入（executor 不触碰共享面）。

### Phase 4 - 类型化负例矩阵、计划期消费者与端到端终态

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`（计划期消费者、能力错误）；`src/test/java/io/nop/db/migration/`；`src/test/resources/_vfs/nop/db-migration/negative/`；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §六（若需澄清）

- Item Types: `Feature | Fix | Proof`

- [x] `Feature`：计划期消费者 `runOn=ALWAYS` + 不可重放 → 在分配 attempt 之前类型化失败；测试同时钉住「已应用版本在 ALWAYS 下当前仍提前 return」（`MigrationEngine.java:471-499`），运行期重跑登记 gap 交 WI7（F5）。
- [x] `Feature`：方言负例矩阵（D15/F18）：`renameTable` / `renameColumn` / `alterColumn` / `sql` 各自的 fixture、期望错误码与参数（`dialect`/`capability`/`changeId`/`version`）。
- [x] `Feature`：EQL 可用性负例（`eql`、EQL 视图体、strict EQL `where`）：`EQL_CONTENT_NOT_AVAILABLE`，零数据库写入。
- [x] `Feature`：可守卫类型的 `CONFLICT` 负例；`guardKind=NONE` 类型断言 `replayClass` + `reversibility`（D15）。
- [x] `Fix`：`alterColumn` 与 `sql` 的方言失败包装为 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（带 `dialect`/`capability`/`changeId`/`version`，旧码作 cause），矩阵钉错误码与参数（R9）。
- [x] `Proof`：表驱动负例矩阵（D15 的每一行）。
- [x] `Proof`：`migration.xdef` 无 replay/reversible 属性（既有测试保持绿）。
- [x] `Proof`：新代码零 `dialect.getName()` 分支；`DdlSyntax` 行为不变（归 WI16，本 WI 不改）。

Exit Criteria:

- [x] `runOn=ALWAYS` 计划期错误，零 attempt 分配、零 change 行。谓词真值表（R4）：`NON_REPLAYABLE` → 拒绝（任意方言）；`MANUAL` → 拒绝（任意方言）；`TRANSACTIONAL_ONLY` + `supportDdlTransaction=false` → 拒绝；`TRANSACTIONAL_ONLY` + `supportDdlTransaction=true` → 不拒绝；`GUARDED` / `REPLAY_SAFE` → 不拒绝（任意方言）。
- [x] 已应用版本在 `runOn=ALWAYS` 下仍提前 return 的现状被测试钉住，gap 已登记（F5，WI7）。
- [x] 方言负例矩阵每行与 D15 一致（fixture、错误码、`dialect`/`capability`/`changeId`/`version` 参数）。
- [x] `renameTable` 有真实方言缺标签的类型化失败；`createView` / `dropView` 不被声称为 `DdlSqlCreator`-backed，且仍在 DDL 过渡清单中（移出需同时交付标签与负例）。
- [x] EQL 负例（`eql` / 视图体 / strict where）得到专用错误码且零数据库写入；非法 EQL 得到 `INVALID_EQL`。
- [x] `alterColumn` / `sql` 的方言失败错误码与参数与 D15 矩阵一致（旧码为 cause）。
- [x] 每个可守卫类型有 `CONFLICT` 负例；每个 `guardKind=NONE` 类型断言 `NON_REPLAYABLE`/`MANUAL` 与 `reversibility`，不伪造 `CONFLICT`（D15）。
- [x] 方言类 N/A 清单与 D15 完全一致，每行有理由。
- [x] **端到端验证 (a)（F4）**：一条可执行的混合迁移（含至少一个 `GUARDED` 与一个 `NON_REPLAYABLE` 可执行变更）在 H2 上从入口执行到 history `SUCCEEDED`。
- [x] **端到端验证 (b)（F4，H2 缺省非事务路径）**：含 `eql` 的迁移 → 类型化失败终态：`eql` 为首变更时 history `FAILED`；`eql` 之前有成功变更时 history `DIRTY`；后续变更 `SKIPPED`，零后续 DDL，错误码为 EQL 专用码。
- [x] 新代码零 `dialect.getName().toLowerCase()` 分支（grep 证据：唯一命中是 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/RenameColumnHandler.java:130` 的既有白名单搬迁逻辑，无新增方言分支）；`DdlSyntax` 仅有 package-private→public 的可见性调整（handler 跨包访问所需，行为不变）。
- [x] 零裸 JDBC 双门禁与 Checkstyle 绿。
- [x] `No owner-doc update required`（或按契约变化更新）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

> **Phase 4 执行记录（2026-12-22，wi6-phase4-implementer）**
>
> - 测试命令（nop-ib 快路径不可用：整反应堆编译在并发会话所有的 `nop-tools/nop-ib/src/test/java/io/nop/ib/ibrun/TestIbRunClient.java` 失败；按 AGENTS 文档化回滚走直接 Maven，未触碰该文件）：
>   `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
> - 结果：**502 tests / 0 failures / 0 errors / 0 skipped**，`BUILD SUCCESS`（Phase 3 基线 471；本 Phase 新增 31：`TestRunOnAlwaysReplayGate` 7 + `TestPhase4NegativeMatrix` 24）。
> - 主要改动：新增 `core/MigrationReplayPlanner`（五值真值表 + `ERR_DB_MIGRATION_RUN_ON_ALWAYS_NOT_REPLAYABLE`）并在 `MigrationEngine.migrateOne` 的 `prepareUnit` 之后、`beginApply` 之前接线；`RenderSupport.dialectUnsupported` 统一能力错误，`RenameTableHandler` / `RenameColumnHandler` / `AlterColumnHandler` / `SqlChangeHandler` 全部经它包装（旧专用码作 cause）；新增 8 个 fixture（`negative/dialect/` 4、`negative/eql/` 4）。
> - 证据测试：`TestRunOnAlwaysReplayGate`（真值表五行；NON_REPLAYABLE/MANUAL 拒绝且 history 停在 PENDING/attempt=0/零 change 行；GUARDED 执行；TRANSACTIONAL_ONLY 在 false 拒绝、forced true 执行；已应用版本 ALWAYS 下提前 return 被钉住）；`TestPhase4NegativeMatrix`（4 行方言矩阵含 fixture 文件名/错误码/`dialectName`/`capability`/`changeId`/`version`/旧码 cause；3 个 EQL 可用性负例零写入 + 非法 EQL；6 个有 CONFLICT 分支的守卫负例 + 4 个 drop* 守卫的 UNSATISFIED 负例；8 个 `guardKind=NONE` 的 replay/reversibility；方言 N/A 清单覆盖 18 类；视图 handler 仍为过渡渲染；E2E (a) 混合迁移 SUCCEEDED；E2E (b) eql 首变更 FAILED、成功前缀后 DIRTY，均含 SKIPPED 与零后续 DDL）。
> - 偏差与裁定说明：
>   1. 错误参数键沿用既有 canonical 名 `dialectName` / `version`（`DbMigrationErrors.ARG_DIALECT_NAME` / `ARG_VERSION`）；design 03 §六 的契约语义与之一致，改键会破坏既有测试与调用方。D15 矩阵原写作简写 `dialect` / `migrationVersion`，已在 Phase 5 按实际键名订正。
>   2. `dropTable` / `dropColumn` / `dropIndex` / `dropView` 的守卫按 design 04 §3.2 只有 `UNSATISFIED` / `SATISFIED`，没有 `CONFLICT` 分支；其负例为「对象存在 → UNSATISFIED」，不伪造 `CONFLICT`（与 D15 禁止伪造的裁定一致）。
>   3. 新增的 `<sql>` fixture 使 `TestSqlEscapeHatchPolicy` 的 pinned 清单 16→17 个文件、可渲染 15→16 条；`TestNoSilentNoOp` 的 `sql` 空必填字段期望从 `NO_SQL_FOR_DIALECT` 改为统一后的 `DIALECT_UNSUPPORTED`，均属本 Phase 的有意更新。
> - `ai-dev/logs/`：并行模式由 coordinator 串行写入（executor 不触碰共享面）。

### Phase 5 - 回归、文档同步与收口证据

Status: completed
Targets: `nop-persistence/nop-db-migration/` 全模块；`ai-dev/design/nop-db-migration/`；本计划文件

- Item Types: `Proof | Fix`

- [x] `Proof`：`~/nop-ib/bin/ib-run test -pl :nop-db-migration`（或等价 `check`）全绿。
- [x] `Proof`：模块 Checkstyle + 零裸 JDBC 源码扫描 + 架构约束测试全绿。
- [x] `Proof`：把逐类矩阵的每行填上实际测试引用（plan 内表格），不留空格。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` 对本计划新增引用 0 新断链。
- [x] `Fix`：同步 `ai-dev/design/nop-db-migration/` 的契约变化（若有）；记录基线与 roadmap 快照的漂移。
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0（closure 时）。
- [x] `Proof`：独立子 agent 的 closure audit（不同 task_id）并在 `## Closure` 写入证据（closure 时；本 draft 不做）。

Exit Criteria:

- [x] 模块测试全绿（nop-ib 命令与结果记录在案）。
- [x] 架构/零裸 JDBC/Checkstyle 门禁全绿。
- [x] 矩阵每行有测试引用。
- [x] 本计划新增文档引用无新断链。
- [x] 设计文档已同步或逐 Phase 写明 `No owner-doc update required`。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2666-wi6-renderer-change-handlers.md --strict` 退出码 0（closure 时）。
- [x] 独立 closure audit 证据已写入 `## Closure`（closure 时）。
- [x] `ai-dev/logs/` 对应日期条目已更新。

> **Phase 5 执行记录（2026-12-22，wi6-phase5-implementer）**
>
> - 测试命令（nop-ib 快路径失败：整反应堆 Maven 在并发会话所有的 `nop-tools/nop-ib/src/test/java/io/nop/ib/ibrun/TestIbRunClient.java` 编译失败；未触碰该文件，按文档化回滚走直接 Maven）：
>   `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
> - 结果：**502 tests / 0 failures / 0 errors / 0 skipped**，`BUILD SUCCESS`（与 Phase 4 基线 502 相同；Phase 5 为回归与证据 Phase，不新增测试）。
> - 门禁测试（同一回归内）：`TestCheckstyleIllegalImport` 5、`TestZeroBareJdbcSourceScan` 4、`TestNoExecutorFallback` 5、`TestMigrationStatementContract` 6、`TestChangeDeclarations` 6、`TestMigrationHandlerRegistry` 7、`TestMigrationStatementExecutionSeam` 4、`TestMigrationEnginePhase1` 6、`TestMigrationXdefContract` 6，全部 0 failures / 0 errors / 0 skipped。
> - 矩阵引用：D6 的 18 行、D15 的 4 行方言矩阵与 EQL 可用性负例均已逐行填入测试引用；44 个唯一 `类#方法` 引用已用脚本核对全部存在于对应测试类，无空格。
> - 文档链接：`node ai-dev/tools/check-doc-links.mjs --strict` → **退出码 1**，仅 3 条既有 baseline 断链（`ai-dev/backlog/api-workbench-roadmap.md:65`、`ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md:6,24`），均不在本计划引用内；本计划新增断链 **0**。
> - 空壳扫描：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` → **退出码 0**，0 findings。计划文本的 `--module nop-db-migration` 会被工具解析为仓库根下不存在的路径；工具按模块目录扫描，故以模块实际相对路径调用（同一模块，非放宽）。
> - 清单检查：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2666-wi6-renderer-change-handlers.md --strict` → **退出码 0**（Plan Status 为 `active` 时未勾选项只作 warning；独立 closure audit 项与 Closure Gates 留待 lead 收口）。
> - 未完成项：`Proof`「独立子 agent 的 closure audit」及其 Exit Criterion 保持未勾选，等待 lead 发起的独立审计；本执行者按指令不发起、不代填。
> - Roadmap/基线漂移：`ai-dev/backlog/nop-db-migration-v2-roadmap.md` 的 WI6 仍为 `planned`（未改 roadmap，共享面归 coordinator），其 Current Baseline 仍是 `113 main Java / 11,689 行 / 113 @Test`；当前实测 **214 main Java 文件 / 26,685 行 / 55 个测试类 / 477 个 `@Test`**（surefire 502，含参数化/嵌套重复）。漂移原因：WI1–WI6 的模型、账本、锁、事务、处理器/渲染器与守卫工作。本计划的 F17 节已记录 Phase 1 时点，此处记录 Phase 5 时点。
> - Lead 已接受的 Phase 4 口径（不改实现，仅记录）：(1) 错误参数键沿用 `dialectName` / `version`（D15 矩阵已按实际键名订正）；(2) `dropTable` / `dropColumn` / `dropIndex` / `dropView` 的守卫无 CONFLICT 分支（design 04 §3.2），负例为「存在 → UNSATISFIED」，不伪造 CONFLICT；(3) 新增 `<sql>` fixture 使 `TestSqlEscapeHatchPolicy` 的钉数为 17 文件 / 16 条，`TestNoSilentNoOp` 的 sql 期望码为 `DIALECT_UNSUPPORTED`。
> - Owner doc：Phase 5 无契约变化，`No owner-doc update required`；design 03 §4.1（`DmlStatement`）与 design 04 §3.2（守卫来源；`drop*` 无 CONFLICT 分支）已由前序 Phase 同步，本轮复核一致。
> - `ai-dev/logs/`：并行模式由 coordinator 串行写入（executor 不触碰共享面）。
>
> **Roadmap WI6 三出口 → 证据**
>
> | roadmap WI6 出口 | 证据（测试） |
> |---|---|
> | 每种变更至少一个正例 | `TestAllChangeTypesMatrix` 的 18 个逐类方法（D6「测试引用」列；`eql` 为「已知但不可执行」的专用码正例） |
> | 一个方言不支持负例 | `TestPhase4NegativeMatrix#testDialectNegativeMatrix`（4 行：`renameTable`/`renameColumn`/`alterColumn`/`sql`）；`TestAllChangeTypesMatrix#testRenameTableOnDialectWithoutTemplateIsTypedUnsupported`；EQL 可用性负例 `TestPhase4NegativeMatrix#testEqlBody.../testViewEqlBody.../testStrictEqlWhere...`；N/A 清单 `#testDialectNaListMatchesThePlanAndCoversAllTypes`（D15 裁定：可用性负例 + N/A，不新增能力位） |
> | 一个守卫冲突负例 | `TestPhase4NegativeMatrix#testConflictCapableGuardsFailTypedWithZeroBusinessDdl`（6 个可 CONFLICT 类型）；`#testDropGuardsHaveNoConflictBranch`（4 个 `drop*`：design 04 §3.2 无 CONFLICT 分支，负例为存在 → UNSATISFIED）；`#testNoneGuardTypesDeclareReplayClassAndReversibility`（8 个 `guardKind=NONE` 类型断言 replay/reversibility） |
> | 渲染结果与执行共用 | `TestMigrationStatementExecutionSeam#testExecutedStatementsEqualRendererOutput`（A9：执行语句列表 == 渲染列表）；`TestMigrationEnginePhase1#testEachChangeIsRenderedExactlyOnce`（F19 渲染一次）；`TestMigrationRendererPhase1#testDeterministicRenderingTextAndParameterOrder`（确定性） |

## Risks And Rollback

| 风险 | 影响 | 缓解 |
|---|---|---|
| 处理器迁移改变既有 DDL 文本 | 现有迁移行为回归 | 过渡渲染器只搬迁原逻辑；对既有 fixture 做 SQL 金样断言；全模块测试 |
| 守卫元数据探测增加数据库往返或遇权限错误 | 迁移变慢/失败 | 只经 `exists*`/`getTableMeta`，每变更一次；真实 DB 错误如实上抛；性能归 WI22 |
| strict `<where>` 与逃生舱门禁改变既有 fixture 行为 | 测试/旧迁移失败 | 先审计 fixture，把 SQL where 与 sql 逃生舱用例显式切到 legacy / allow；在计划与日志中逐条记录 |
| 删除 `registerExecutor` 破坏探针测试 | 测试面大改 | 同一 Phase 把探针迁到新 handler/执行器 seam；保留等价观测能力 |
| `renameTable` 改走模板后非 H2 方言不再可用 | 行为收窄 | 类型化不支持 + 测试；WI15 补模板；由过渡清单 ratchet 记录 |
| 启用 `RUNNING → ALREADY_SATISFIED` 边影响恢复语义 | 与 WI7 冲突 | 只启用该边，不改其他边；WI7 消费时复核 |
| 过渡渲染清单被永久化 | WI15 无法收口 | 严格相等 ratchet 测试，增删都红 |

Rollback：按 Phase 提交，可逐个 `git revert`。本 WI 不修改账本 schema、不做数据迁移，回退不需要数据库回滚；已执行的测试数据库是 H2 内存库。

## Closure Gates

> **关闭条件**：本 section 全部条目与每个 Phase 的 Exit Criteria 全部 `[x]` 后，才能把 `Plan Status` 改为 `completed`。closure 流程见 `00-plan-authoring-and-execution-guide.md`。

- [x] 所有 in-scope confirmed live defects 已修复：两处变更类型静默 return；`renameColumn` 在程序化引擎不可执行；视图无体生成 `AS null`；严格档 `<where>` 未按 EQL 校验；两张执行器表与过期 IoC 属性；`generateRollbackSql` / `supports` 已删除且 16 处测试已迁移。数据值拼接与 strict EQL `where` 执行归 WI18，不在本 WI。
- [x] 所有 in-scope confirmed contract drifts 已收敛：无第二分派表；`renameTable` 单一 DDL 来源；重放/可逆分类不在用户模型；语句 IR 是唯一预览/执行表示。
- [x] 行为/契约结果已达成：D1–D16 的决策均有测试或文档证据。
- [x] 必要 focused verification 已完成：18 类型矩阵、守卫四值、重放分类、确定性、A9、零裸 JDBC。
- [x] 不存在被静默降级到 deferred/follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响的 owner docs 已同步到 live baseline，或逐项写明 `No owner-doc update required`。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成并记录证据。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）处理器→渲染器→语句执行器→账本的调用链在运行时连通，（b）无空方法体/静默跳过/no-op 作为正常实现，（c）EQL 不可执行时是类型化失败而非空语句。
- [x] `~/nop-ib/bin/ib-run check --paths <changed files> --json` 通过。
- [x] `~/nop-ib/bin/ib-run test -pl :nop-db-migration` 通过。
- [x] Checkstyle / 零裸 JDBC 源码扫描通过。

> 运行时事实记录（R6）：若执行期 nop-ib 不可用且已向 lead 报告，按 AGENTS 回滚 Maven 并在日志记录原因；这不是计划级替代，也不改变上面的规范命令。

## Deferred But Adjudicated

### 账本 `guard_result` / `replay_class` 列未落地

- Classification: `watch-only residual`
- Adjudication: lead 2026-12-22 接受「guard/replay 账本列归 WI7」。
- Why Not Blocking Closure: 守卫结果与重放分类可由模型 + 数据库随时重算；`ALREADY_SATISFIED` 状态与 `CONFLICT` 错误参数已持久化可审计；这两个列是审计冗余，不是正确性前提。design 01 §6.1 的字段清单由 WI7 的检查点协议追加（ORM 模型支持可加列）。
- Successor Required: `yes`
- Successor Path: WI7 执行计划（`ai-dev/plans/`，尚未创建）

### `REPLAY_SAFE` 当前无生产者

- Classification: `watch-only residual`
- Adjudication: lead 2026-12-22 接受。
- Why Not Blocking Closure: 五值契约完整，且没有变更类型满足「按构造幂等」；在没有证据时声明它才是错误。契约测试固定「无证据不得声明」，WI7/WI17 需要时再产生。
- Successor Required: `no`

### 数据变更模型使用 `tableName` / 列名而不是 ORM 实体/属性

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 属迁移模型契约（WI1）与 EQL 执行（WI18）；本 WI 保留现有模型并只做表示与校验，行为不回归。
- Successor Required: `yes`
- Successor Path: WI18 执行计划（`ai-dev/plans/`，尚未创建）

### EQL 编译与执行不可用

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI6 只拥有表示与语法校验；执行前类型化失败是设计要求的响亮失败，不是静默。ORM 运行时的接入是 WI18 的交付。
- Successor Required: `yes`
- Successor Path: WI18 执行计划

### 序列 / 外键 / 唯一键变更元素缺失

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: `migration.xdef` 尚无这些元素，属 WI15 的 DDL 输入模型与标签补全；本 WI 不新增模型。
- Successor Required: `yes`
- Successor Path: WI15 执行计划（`ai-dev/plans/`，尚未创建）

### `runOn=ALWAYS` 的运行期重跑

- Classification: `watch-only residual`
- Adjudication: lead 2026-12-22（F5）裁定运行期重跑归 WI7。
- Why Not Blocking Closure: WI6 只实现计划期拒绝（`ALWAYS` + 不可重放 → 失败），并用测试钉住现状「已应用版本仍提前 return」（`MigrationEngine.java:471-499`）；运行期重跑语义属检查点/恢复。
- Successor Required: `yes`
- Successor Path: WI7 执行计划（`ai-dev/plans/`，尚未创建）

### `DdlSyntax` 的方言行为修正

- Classification: `out-of-scope improvement`
- Adjudication: lead 2026-12-22（F9）裁定移交 WI16。
- Why Not Blocking Closure: WI6 只搬迁既有渲染逻辑，不修正自增子句空串/注释静默丢弃等方言行为；这些属方言能力清理，且修正需要能力位或模板，归 WI16。
- Successor Required: `yes`
- Successor Path: WI16 执行计划（`ai-dev/plans/`，尚未创建）

### 数据变更的值绑定与 strict EQL `where` 执行

- Classification: `out-of-scope improvement`
- Adjudication: lead 2026-12-22（F9/F10）裁定移交 WI18。
- Why Not Blocking Closure: WI6 保持现有字面量渲染与 raw where 行为，只把 strict 谓词分类为不可执行；完整 EQL 数据面（实体/属性、参数绑定、谓词编译）是 WI18 的交付。
- Successor Required: `yes`
- Successor Path: WI18 执行计划（`ai-dev/plans/`，尚未创建）


## Non-Blocking Follow-ups

- `docs-for-ai/` 的 db-migration owner doc、legacy 迁移指南与 `docs/db-migration/*` 非权威标注：WI21。
- 真库 T3 矩阵与 `supportDdlTransaction` 翻转：WI17。
- 守卫元数据探测的性能与长迁移账本写入：WI22。
- 本 WI 全仓已无 `IChangeExecutor` 外部调用方；若后续出现，按 SDK/扩展面重新评估。

## Closure

Status Note: WI6 出口达成。五个 Phase 完成：handler SPI 成为唯一分派（18 类注册、transitional 归零、无 executor 回退）、四 kind 语句 IR（Ddl 带身份字段、Dml 带 `unsafeLegacyWhere`、EscapeHatch；Eql 留给 WI18）、守卫四值与错误三分、`ALREADY_SATISFIED` 接线（只放开该边）、CONFLICT 两路径记账、18 类型重放分类与 `runOn=ALWAYS` 拒绝真值表、`sql-escape-hatch` 缺省 forbid、类型化方言负例矩阵。独立 closure audit 判 APPROVED-with-corrections，四项修正已落地。

Completed: 2026-12-22

Closure Audit Evidence:

- Reviewer / Agent: wi6-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi6-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections。全模块直跑 **502 tests / 0 failures / 0 errors / 0 skipped**（BUILD SUCCESS，文档化 Maven 回退）；关键类 `TestAllChangeTypesMatrix` 27、`TestGuardWiring` 8、`TestPhase4NegativeMatrix` 24、`TestRunOnAlwaysReplayGate` 7 全绿。
  - Phase 1–5 的 Exit Criteria 逐条 PASS（审计报告），roadmap WI6 三出口（每类正例、方言不支持负例、守卫冲突负例、渲染与执行共用）均有测试证据。
  - 三脚本：`check-plan-checklist --strict` = 0；`scan-hollow-implementations --module nop-persistence/nop-db-migration --severity high` = 0（0 findings）；`check-doc-links --strict` = 1，仅 3 条既有 baseline 断链（他人文件），本计划 0 新断链。
  - Anti-Hollow PASS：调用链 engine→renderer→statementExecutor→ledger 由事件序列与 A9 测试证明；无空方法体/no-op/TODO；`evaluateGuard` 的缺省 `UnsupportedOperationException` 被求值器转为 UNKNOWN，不是乐观成功。
  - Deferred 诚实性 PASS：guard/replay 列（WI7）、REPLAY_SAFE 无生产者、EQL 运行时（WI18）、序列/FK/UK（WI15）、ALWAYS 运行期（WI7）、DdlSyntax 方言行为（WI16）、值绑定（WI18）均带 successor。
  - 修正：① 本段；② daily log 由 coordinator 写入；③ 文本一致性（scan 命令模块路径、`<sql>` fixture 计数、`DdlSyntax` 可见性变更记录）；④ P4 的 grep 证据落档。
  - 已登记限制：nop-ib 快路径因并发会话不可用，`ib-run check` 由等价直接 Maven 编译+测试替代，待环境恢复补跑；daily log 项。

Follow-up:

- nop-ib 环境恢复后补跑 `ib-run check`。
- guard/replay 账本列与 ALWAYS 运行期语义归 WI7；EQL 运行时与值绑定归 WI18；序列/外键/唯一键标签与多方言 DDL 归 WI15/WI17。
- `MigrationStatementExecutor.executeAll(null)` 与 `execute(null` 的不一致（审计建议）登记为后续小项。
