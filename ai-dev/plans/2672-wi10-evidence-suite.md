# 2672 WI10 证据套件：并发/崩溃 + H2 端到端 + 架构约束

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI10 行（`:41`）、依赖矩阵 WI10 行（`:92`）、WI10 详情与出口（`:284-287`）、M1 里程碑（`:54`、`:209`）、Gate G-9（`:74`，已裁决 (a)）、「平台复用表」（`:366-382`）、Rules（`:415-423`）、Cross-cutting concerns（`:384-396`）；`ai-dev/design/nop-db-migration/00-vision.md` S3/S4/S5（`:72-74`）与 A2/A3/A7/A9/A10（`:30-64`）；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §七（`:229-255`）、§八（`:257-274`）、§九（`:276-302`）；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §7.3（`:152-157`）、§八（`:159-203`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §五（`:124-148`）、§8.5（`:314-321`）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2671-wi9-entry-wiring-and-schema-owner.md`（WI9 入口接线；已 completed）、`2668-wi8-failure-compensation-repair-entry.md`、`2667-wi7-checkpoint-recovery-decision-table.md`、`2665-wi5-transaction-and-ddl-capability.md`、`2664-wi4-migration-lock.md`、`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`

## Purpose

WI10 是 M1「可信执行」的最后一项（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:54`、`:209`）。WI0–WI9 已分别交付迁移模型、账本、SDK/零 JDBC 门禁、整轮锁、事务协调、渲染器、检查点/恢复、失败处置/补偿/repair、三入口接线。本计划不新增引擎能力，只把「这些能力真的按要求一起工作、可重复、且约束不会被悄悄删掉」变成可运行证据：

- **跨 WI 的 H2 端到端**：从真实迁移文件、经公共门面 `IMigrationEngine`、走锁 → 事务/检查点 → 渲染 → 执行 → 账本 → 失败 → `repair` → `rollback` → 再应用，断言最终数据库效果与账本状态。
- **并发/崩溃/故障注入**：不新增场景，引用既有矩阵（两进程锁、两进程崩溃、恢复决策表、repair、补偿、故障注入矩阵）；用两组连续 3 次运行给出「无 flaky」证据。
- **架构约束**：把已存在但分散的门禁收成一套可盘点的断言面，并补上目前没有任何机械约束的几条（方言名分支 ratchet、包边界、生成物红线、错误码形态、门禁清单、测试源卫生）。
- **全部测试可重复**：不 `assumeTrue` 静默跳过，不 rerun-on-failure，缺环境显式失败。

**本计划只起草计划文档，不修改任何代码 / xdef / orm。** 执行阶段允许新增/扩展测试代码与测试资源，不修改 `src/main/java`（见 D3、Non-Goals）。

## Current Baseline

> **口径**：工作区 2026-12-23（Asia/Shanghai）。规模数字与 `file:line` 按当前工作区实测；行号随工作区漂移是常态，**执行前必须统一复验**，不得混用不同版本的行号。构建验证：日常走 nop-ib；WI10 的出口命令是 roadmap 指定的 `./mvnw test -pl nop-db-migration -am`，双进程测试需要 Maven surefire 的 `surefire.test.class.path`（已知 nop-ib fork 限制，见下）。

### 模块规模与测试基线

- `nop-persistence/nop-db-migration/src/main/java`：**248 个 Java 文件 / 35,366 行**（`find … -name '*.java' | wc -l`；`cat | wc -l`）。
- `src/test/java`：**84 个 Java 文件 / 29,454 行**，其中 **77 个 `Test*.java`** = **76 个 JUnit 测试类 + 1 个共享 helper**（`TestHandlers.java`，无 `@Test`）；另有 `AbstractMigrationTestCase.java` 与 6 个测试支持类（`RecordingLockManager`、`NonExcludingLockManager`、`MigrationTransactionTestSupport`、`RecordingMigrationLock`、`TwoProcessMigrationHelper`、`CrashRecoveryProcessHelper`）。
- 静态注解：**803 个 `@Test` + 6 个 `@ParameterizedTest`**（`grep -rh` 计数）。最近一次完整运行的 surefire 汇总为 **76 个 suite / 832 tests / 0 failures / 0 errors / 0 skipped**（`target/surefire-reports/TEST-*.xml` 聚合；参数化方法展开为多次调用，因此 832 > 809）。本计划起草时不重跑；执行前以新的完整运行复验。
- 迁移模型：**18 种变更类型**（`src/main/java/io/nop/db/migration/api/ChangeTypes.java:23-40`，集合在 `:43`）。
- 错误码：**86 个 `ErrorCode` 常量 + 69 个 `ARG_*` 常量**（`src/main/java/io/nop/db/migration/DbMigrationErrors.java`；86 个常量全部经 `ErrorCode.define(...)` 声明）。
- 生成物：**36 个 `_gen` Java 文件**（`entity/_gen` 4 + `model/_gen` 32），全部由 `precompile/*.xgen` 生成。
- 测试资源：**72 个文件**（`src/test/resources`，含 `_vfs` fixtures 与 zero-JDBC 违规样例）。

### WI0–WI9 已交付（本 WI 的输入）

- roadmap 状态块：WI0–WI9 全部 `done`（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:31-40`）；WI10 是 M1 唯一剩余项（`:41`、`:54`）。
- WI9 计划已收口：`ai-dev/plans/2671-wi9-entry-wiring-and-schema-owner.md:3`（`Plan Status: completed`），closure 证据在 `:712-743`；其 Phase 6 记录 `nop-db-migration` **832 run**、9 个双进程测试在 nop-ib fork 中因缺 `surefire.test.class.path` 失败、直接 Maven 重跑 9/9 通过（`:620`、`:632-635`）。
- M1 出口判据：并发实例不重复执行；杀进程后可恢复或进入显式 DIRTY；H2 全路径绿（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:209`）。

### 并发 / 崩溃 / 故障注入的既有覆盖（WI10 只引用，不重复）

| 证据面 | 既有测试类（surefire 用例数） | 已覆盖的出口 |
|---|---|---|
| 整轮锁并发（线程） | `core/TestMigrationLockConcurrency.java:41`（1） | 两线程独立连接/独立引擎，probe 只执行一次 |
| 整轮锁并发（双进程） | `core/TestMigrationLockTwoProcess.java:40`（2） | 并发 migrate 只执行一次；持锁进程被杀后租约恢复（`:88`、`:109`） |
| 锁租约/续期/超时/载体 | `TestGuardTableLeaseLock.java:51`（14）、`TestMigrationLeaseRenewal.java:38`（5）、`TestMigrationLockRenewal.java:54`（5）、`TestMigrationLockTimeout.java`（2）、`TestMigrationLockProviderSelection.java`（10）、`TestMigrationLockCarrierFrozen.java`（6）、`TestMigrationLockCommandWiring.java`（5）、`TestMigrationLockMainPath.java`（3）、`TestMigrationLockSqlTemplates.java`（4）、`TestMigrationHistoryGuard.java`（5） | WI4 出口：单执行、崩溃租约恢复、续期失败中止、超时类型化 |
| 两进程崩溃注入 | `core/TestCrashRecoveryTwoProcess.java:47`（7 个 kill point） | WI7 出口：每条变更前后杀进程，重启后安全继续或显式 DIRTY，无 blind replay |
| 恢复决策表/执行 | `core/TestRecoveryDecisionTable.java:89`（56）、`core/TestRecoveryExecution.java:81`（41）、`core/TestRecoveryBlockingGate.java:71`（20）、`core/TestPhase4NegativeMatrix.java:92`（24） | `04` §五 每一行、R1/R14a/R14b、阻塞门、负例矩阵 |
| 失败处置/补偿/故障注入 | `core/TestFailureDisposition.java:69`（12）、`core/TestCompensationFramework.java:77`（21）、`core/TestWi8FaultInjectionMatrix.java:65`（11，含 `:402` 的 migrate → 自动补偿 → repair → migrate E2E） | WI8 出口：可补偿 / 不可补偿 / 补偿失败 / 后续迁移继续与否 |
| repair 入口与动作 | `core/TestRepairEntry.java:54`（9）、`core/TestRepairResume.java:78`（21）、`core/TestRepairLedgerActions.java:71`（33） | repair 五子动作的前置、幂等、账本效果 |
| DDL 事务两路径 | `core/TestMigrationDdlTransactionMatrix.java:64`（6） | true/false 两条路径、半提交三场景、能力位取值表 |

结论：并发不重复执行、崩溃恢复、故障注入这三面在 WI10 之前已有场景级覆盖；WI10 的缺口是**重复性/稳定性证据**与**跨 WI 组合路径**，不是新场景。

### 架构约束的既有形态

- 零裸 JDBC 双门禁：
  - Checkstyle 半：`core/TestCheckstyleIllegalImport.java:50`（5 tests），规则文件 `nop-persistence/nop-db-migration/config/checkstyle/checkstyle.xml`（只启用 `IllegalImport`，`illegalPkgs=java.sql, javax.sql`）。
  - 源码扫描半：`core/TestZeroBareJdbcSourceScan.java:49`（4 tests），扫描 `src/main/java`（含 `_gen`），并带红证明 fixture `src/test/resources/zero-jdbc-violation/`（6 个文件）；可复用 helper：`realSourceRoot()`（`:134`）、`mask(String)`（`:234`）。
- 单一分派：`core/TestMigrationHandlerRegistry.java:37`（7）、`TestMigrationEngineRegistry.java`（3，含 `:132` 的 `testSingleConcurrentRegistryAndNoSecondDispatchTable`）、`core/TestNoExecutorFallback.java:35`（5，含 `:43` 只允许过渡 wrapper 调旧 executor）。
- 写入口登记：`core/TestMigrationWriteEntryRegistry.java:33`（6，反射覆盖 `MigrationEngine` + `MigrationLedgerUpgrade` 的全部 public 方法），登记表 `MigrationWriteEntryRegistry.java`。
- 无静默 no-op（变更级）：`TestNoSilentNoOp.java`（2，`:75`、`:126`）。
- 错误码形态（部分）：`TestDbMigrationErrors.java`（2）已断言 `nop.err.db-migration.` 前缀、错误码唯一、`argNames` 是标识符而不是描述句（`:30`、`:57`）。
- **缺失的机械约束**（本 WI 要补）：方言名分支、包边界、生成物红线、错误码「常量名 ↔ 码后缀」与「占位符 ↔ argNames」、门禁清单本身、测试源卫生（skip/retry 构造）。

### 可重复性与环境门控现状

- 测试树中**零** `assumeTrue` / `assumeFalse` / `Assumptions.*` / `@Disabled` / `@EnabledIf*` / `@DisabledIf*`（grep 实测；唯一出现是 `TestMigrationDdlTransactionMatrix.java:60` 的 javadoc 说明「两条路径都跑，不用 assumeTrue」）。
- **零** `@RepeatedTest` / `@Tag` / `@Timeout` / `@TestFactory`（grep 实测）；没有连续 N 次运行的机制，也没有 flaky 处理记录。
- 子进程测试的 classpath 来自 `surefire.test.class.path`：缺失/为空/只剩 surefire booter jar 时**显式失败**，不是跳过（`core/TestMigrationLockTwoProcess.java:198-205`、`core/TestCrashRecoveryTwoProcess.java:248-255`）。
- nop-ib 的 junit-fork 不设置该属性，因此双进程测试在 nop-ib 下失败（已有记录：`2671:620`、`:632-635`；回退直接 Maven）。
- 根 surefire 配置：`pom.xml:176-203`；`testFailureIgnore=false`（`:188`），无 `rerunFailingTestsCount`、无 `skipTests`（`grep` 实测，模块 pom 也无）。
- 既有 flaky 交接声明：`core/TestCrashRecoveryTwoProcess.java:43-45`「no assertion is ever retried … an unstable case would be registered as flaky risk for WI10, never silently relaxed」。
- 并行执行（F10）：根 surefire 配置为 `forkCount=4`（`pom.xml:214`）、`reuseForks=true`（`:221`）、`parallel=classes`（`:228`）、`threadCount=1`（`:236`）——4 个 JVM 并行、每个 JVM 内串行。双进程测试可能与其他测试类并行，见 Risks。
- 运行时间（最近一次完整运行，surefire 汇总）：**各类耗时之和 78.9s**；最大 `TestCrashRecoveryTwoProcess` **41.6s**，`TestMigrationLockTwoProcess` 9.0s，其余均 < 3s。该和是 surefire XML 的 time 字段聚合，不是墙钟：4 fork 并行时墙钟时间单独记录，不能由该和推断。

### H2-only 事实

- 进程内测试统一 H2 mem（每测试独立库 + `DROP ALL OBJECTS`）：`AbstractMigrationTestCase.java:75`（`jdbc:h2:mem:<uuid>;DB_CLOSE_DELAY=-1`）。
- 双进程测试统一 H2 file + `AUTO_SERVER`：`core/TwoProcessMigrationHelper.java:337`、`core/CrashRecoveryProcessHelper.java:439`（后者多 `WRITE_DELAY=0`）。
- 所有实际打开的数据库连接都是 H2（mem 或 file）；测试树中没有其他数据库的 `jdbc:` 连接 URL（`src/test/resources/zero-jdbc-violation/StringOnly.java:3` 的 `jdbc:h2:` 只是零 JDBC 门禁的样例字符串）。MySQL/PostgreSQL/Oracle/MSSQL/ES 只作为**渲染/负例输入**经 `DialectManager.getDialect(...)` 使用，不建连接（grep 实测）。
- H2 的 DDL 隐式提交：`TestMigrationDdlTransactionMatrix.java:60-63` 的类注释与 `ai-dev/design/nop-db-migration/03-dialect-and-ddl.md:180`；因此 H2 永远不是 `supportDdlTransaction=true` 的零残留证据。

### 方言名分支现状（架构约束的输入）

`IDialect.getName()` 的完整站点（2026-12-23 实测；接收者包含 `IDialect` 局部变量别名 `resolved` / `contextDialect` 与 `context.getDialect()` 链）：

| 站点 | 用途 | 分桶 |
|---|---|---|
| `core/LockSqlTemplates.java:40`（模板解析 `:55`） | 按 `lock_<dialect>.xlib` 的模板存在性选择 | 允许：模板存在性 |
| `core/MigrationTransactionCoordinator.java:137-141` | 方言一致性校验 / 类型化拒绝 | 允许：校验 |
| `core/MigrationTransactionCoordinator.java:261` | 锁/事务身份证据 | 允许：身份证据 |
| `ledger/MigrationLedgerUpgrade.java:731` | 错误参数 | 允许：诊断 |
| `precondition/IndexExistsChecker.java:65` | 错误参数 | 允许：诊断 |
| `render/RenderSupport.java:54` | 错误参数 | 允许：诊断 |
| `render/SqlChangeHandler.java:88` | 用户声明的 `dbSpecific` SQL 变体选择 | 允许：用户模板 |
| `render/DbTypeFilterHandler.java:84` | 用户声明的 `dbTypeFilter` 选择 | 允许：用户模板 |
| `render/RenameColumnHandler.java:129`（+ `:53-54` 名字集合） | 名字能力判定 | **债务（owner WI16）** |
| `executor/DdlSyntax.java:54`、`:57`（+ `:40-48` 常量/集合、`:65-70` switch） | 方言族语法分支 | **债务（owner WI16）** |

名字字面量 / 集合成员 / switch case 的额外实测：`DdlSyntax.java:40-48`（族常量、`MYSQL_LIKE`、`POSTGRES_LIKE`）、`:65-70`（`case "oracle" / "mssql" / "h2" / "h2gis"`）、`RenameColumnHandler.java:54`（`SUPPORTED_DIALECTS`）、`executor/DbTypeNames.java:27`（`return "mssql"`：用户 dbType 归一，允许）。`"default"` 是 querySpace 名，不属于方言分支。

### 包依赖现状（从 main 源码 import 实测）

节点归一：模块根包 `io.nop.db.migration` → `<root>`；其余取模块包之后的**第一段**（`_gen` 归入父包，例如 `entity._gen` → `entity`，因此 `entity → entity._gen` 是自边、不计）。2026-12-23 实测的**完整边集**（12 个节点，`<root>` 无出边）：

| 源 | 目标 |
|---|---|
| `<root>` | （无） |
| `api` | `core`, `ledger`, `model` |
| `core` | `<root>`, `api`, `entity`, `executor`, `ledger`, `model`, `precondition`, `render` |
| `entity` | （无；只引用自己的 `_gen`） |
| `executor` | `<root>`, `api`, `core`, `model`, `render`, `sdk` |
| `gen` | `executor`, `model` |
| `initialize` | `<root>`, `api`, `core` |
| `ledger` | `<root>`, `core`, `entity`, `model` |
| `model` | `<root>` |
| `precondition` | `<root>`, `core`, `model` |
| `render` | `<root>`, `api`, `core`, `executor`, `model` |
| `sdk` | `<root>`, `core` |

`_gen` 只被自己的门面包（`model` / `entity`）引用；其他包不直接引用 `_gen`（生成物红线的依据）。因此「严格无环分层」今天不成立（`api ↔ core`、`core ↔ ledger/render/executor`）。本 WI 只能钉住**完整边集合的只减不增** + 几条今天为真的硬规则（见 D3），不能在 WI10 做包重构。

### 生成物红线现状

- 代码生成任务在 `nop-ib.tasks.json` 声明：`nop-db-migration-precompile`，`trigger: before-compile`，输入含 `precompile/*.xgen`、`src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml`、`nop-kernel/nop-xdefs/.../migration.xdef`，输出为 `src/main/java/**/_gen/**` 与 `src/main/java/io/nop/db/migration/entity/**`。构建会重生成 `_gen`，手改会被覆盖。
- 生成器族与实测标记（2026-12-23 扫描全部 36 个 `_gen` 文件；B1）：

  | 族 | 文件数 | 要求 | 实测 |
  |---|---|---|---|
  | xdsl 生成（`model/_gen`） | 32 | `CPD-OFF` + `generate from /nop/schema/...` | 32/32 两者都有（`generate from /nop/schema/db-migration/migration.xdef`） |
  | orm-entity 模板（`entity/_gen/_*`） | 3 | `CPD-OFF`（不要求 `generate from`） | 3/3 有 `CPD-OFF`；0 个 `generate from` |
  | orm-entity PK builder（`NopDbMigrationChangePkBuilder.java`） | 1 | 模板产物；缺标记则登记精确例外 | 0 个 `CPD-OFF`、0 个 `generate from` → 精确例外（owner：nop-orm entity codegen 模板；理由：该模板不输出 CPD-OFF） |

  例外是逐文件登记的，不得放宽成「全部可选」。
- `_gen` 只被门面包引用：36 处 `import io.nop.db.migration.*._gen.*` 全部来自 `model/*.java` 或 `entity/*.java`（grep 实测）。

### 真正剩余的 gap（本 WI 的输入）

1. 方言名分支没有机械约束；两处债务（`DdlSyntax`、`RenameColumnHandler`）与四处允许形态混在一起，新增违规不会被发现。
2. 包边界没有机械约束；当前图有环，但没有测试钉住「不允许新增边」。
3. 生成物红线没有测试：`_gen` 标记/位置/引用约束、以及「precompile 任务仍声明 `_gen` 输出」都没有断言。
4. 错误码形态只测了一半：没有断言「常量名 ↔ 错误码后缀」与「描述占位符 ↔ 声明 argNames」。
5. 门禁清单本身没有断言：删掉/改名一个门禁测试不会被发现。
6. 测试源卫生没有断言：可以静默加入 `assumeTrue` / `@Disabled` / rerun-on-failure。
7. 没有连续 N 次运行证据；没有 flaky 记录；`TestCrashRecoveryTwoProcess` 单类 41.6s。
8. 没有一条「文件驱动 + 公共门面 + 全 M1 生命周期（apply → failure → repair → rollback → re-apply）」的端到端 journey；既有 E2E 各覆盖一段且多用程序化模型/具体引擎。
9. 双进程的 **rollback/补偿中断** 注入不存在（本 WI 归 WI11，见 D7）。
10. 多 querySpace 的完整执行驱动只有 helper 测试（`TestMigrationQuerySpaceOrder.java:28`，其 javadoc 明说不是完整 driver），归 WI22（见 D7）。
11. 真库矩阵不存在（归 WI17，见 D6）。

### Outdated Note

roadmap 的 `Current Baseline`（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:17-24`）是 WI0 的 HEAD 快照（113 main 文件 / 11,689 行 / 113 个 `@Test` / 13 个测试类），已被 WI1–WI9 超越（本计划实测 248 main 文件 / 803 `@Test` / 76 测试类）。本计划引用实测值；roadmap 的更新由 coordinator 在其状态面维护，本计划不改 roadmap。

## Goals

- **G1 跨 WI 的 H2 端到端**：新增一条从真实迁移文件到最终数据库+账本状态的 journey，覆盖 apply、失败、阻塞、repair、rollback、再次应用，并含负例。
- **G2 并发/崩溃/故障注入的稳定性证据**：在同一套既有场景上全模块连续 3 次 + 双进程子集连续 3 次全绿，记录无 flaky；不新增 kill point。
- **G3 架构约束的统一断言面**：方言名分支 ratchet、包边界、生成物红线、错误码形态、门禁清单、测试源卫生；既有门禁只引用不重写。
- **G4 无静默跳过**：测试树中没有 `assumeTrue` / `@Disabled` / 条件禁用 / rerun-on-failure；缺环境显式失败；双进程测试在每次证据运行中真实执行。
- **G5 roadmap WI10 出口**：`./mvnw test -pl nop-db-migration -am` 全绿，且测试包含负例而不只是 happy path（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:287`）。
- **G6 边界清晰**：真库矩阵归 WI17；多 querySpace/性能/安全归 WI22；rollback 崩溃注入归 WI11；owner doc 归 WI21。

## Non-Goals

- 不新增引擎功能、不修改 `src/main/java`、不修改 `migration.xdef` / 账本 ORM 模型 / `dialect.xdef` / 任何 `_gen/`。
- 不修复方言名分支债务（`DdlSyntax`、`RenameColumnHandler`）：它属于 WI16（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:322-327`）。本 WI 只建立只减不增的 ratchet。
- 不做包重构、不消除现有包环（见 D3）。
- 不在 H2 之外建立任何数据库连接；不引入 docker/testcontainers；不写多库结论（WI17）。
- 不新增双进程 kill point、不注入 rollback/补偿中断（WI11）。
- 不实现多 querySpace 的完整执行驱动与隔离策略（WI22）。
- 不实现 `plan` / `validate` / `info` / `baseline` / `fake` / `generate`（WI13 / WI14 / WI19）。
- 不新增事件、指标、审计（WI20）；不新建 `docs-for-ai/` db-migration owner doc（WI21）。
- 不重跑/重写既有测试的断言；只允许在 `TestDbMigrationErrors` 上**追加**两条不变量断言。
- 不裁决 Gate（G-9 已裁决 (a)）。
- 本计划不修改任何代码/配置/文档（只产出本计划文件）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`：新增架构约束测试类、跨 WI journey 测试类、卫生/清单测试类。
- `nop-persistence/nop-db-migration/src/test/resources` 下新增 `wi10-journey` 目录：journey 用的新迁移 fixtures（语义变更，不用 SQL 逃生舱）。
- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/TestDbMigrationErrors.java`：追加两条形态不变量。
- `nop-persistence/nop-db-migration/src/test/resources/…`：架构门禁的红证明合成输入。**已裁定**：在测试内构造字符串或 `@TempDir` 临时目录，不新增长期 fixture。
- 本计划文件的 `Closure` 段（执行与独立审计后回填）。

### Out Of Scope

- 生产代码、xdef、ORM 模型、`_gen`、`nop-orm` / `nop-dao` / `nop-dbtool` / `nop-cli-core` 的实现。
- `pom.xml` / surefire 配置：**已裁定不改**；重复运行在证据阶段用命令循环完成（D4/D5）。
- 真库矩阵、docker、CI job（WI17）。
- 多 querySpace 驱动、性能、安全审查、M1–M4 里程碑 closure audit（WI22）。
- 新 owner doc（WI21）。
- 容器级启动矩阵：已由 `nop-cli-core` 的 `TestDbMigrationContainerMatrix` / `TestDbMigrationThreeEntryE2E` 覆盖（`2671:603-620`）；本模块不新增 `nop-ioc` 测试依赖（见 D5）。

### Protected Area 判定

- **不是 Protected Area**：roadmap 依赖矩阵把 WI10 标为「否」（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:92`）；本 WI 只改 `nop-db-migration` 的测试面，不触碰公共 xdef/ORM/CLI 契约。
- 不触碰 `nop-api-core`、`nop-xdefs`、`dialect.xdef`、`migration.xdef`、`model/*.orm.xml`、任何 `_gen/`。
- 若执行时发现必须改 `src/main/java` 才能让某条约束成立：停止并把该债务登记为 WI16（或另立裁定），不得在本 WI 内顺手修。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用哪几行（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:421`）。本 WI 是证据套件，**不新增平台实现**：所有测试只经既有抽象驱动或观察。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测**（`IJdbcTemplate`） | journey 的 `MigrationContext` 按 live 字段设置（与 D2 一致，`MigrationContext.java:27-43`，至少 `dialect` / `querySpace` / `migrationPaths`）；断言只经 `IJdbcTemplate` / `IDataRow` 读结果。测试 harness 的子进程 verifier 里出现的裸 JDBC 属于测试代码（`TwoProcessMigrationHelper`），不在零裸 JDBC 门禁范围内（门禁只扫 `src/main/java`，`TestZeroBareJdbcSourceScan.java:49`）。 |
| **事务**（`ITransactionTemplate`） | journey 不自己开事务、不 commit/rollback；只断言引擎的账本/事务结果。能力位 true 路径仅在测试 seam 显式覆盖（既有 `TestMigrationDdlTransactionMatrix`）。 |
| **方言**（`IDialect` / `DialectFeatures`） | 架构门禁把「渲染路径不得按方言名分支」机械化；能力位一致性由既有 `TestMigrationLockSqlTemplates` 与 `TestMigrationDdlTransactionMatrix:179` 覆盖，不重复。 |
| **DDL 生成**（`DdlSqlCreator` + `ddl_*.xlib`） | journey 只消费既有渲染结果，不手写 SQL；不新增模板。 |
| **Schema diff**（`OrmDbDiffer`） | 本 WI 不涉及（WI15 / WI19）。 |
| **EQL** | 本 WI 不涉及（EQL 运行时归 WI18）；journey 不使用 `eql` 变更。 |
| **锁**（`IResourceLockManager` / 守卫表） | journey 走真实命令锁（H2 上守卫表），重复运行压测既有载体；不新建锁。 |
| **迁移文件解析**（`DslModelParser` + VFS + Delta） | journey 通过既有 `MigrationFileScanner` 读取新 `_vfs` fixtures；不自写 parser。 |
| **ORM 模型元数据**（`OrmModelLoader`） | 本 WI 不新增/修改 ORM 模型；账本模型来源不变（`MigrationLedgerModel.java:30`）。 |
| **错误码**（`NopException` + `ErrorCode`） | 扩展既有形态断言；不新增错误码。 |
| **指标与时钟**（`GlobalMeterRegistry` / `CoreMetrics`） | 本 WI 不新增指标；不引入 `System.currentTimeMillis()` 做判定。 |

## Design Decisions

> 计划不写实现代码或类签名；以下每条是行为/契约裁定，已由 lead 于 2026-12-23 裁定（N=3 两组重复运行、不新增 nop-ioc、方言名 ratchet、允许扩展 `TestDbMigrationErrors`、包边界钉完整边集合）。

### D1 证据范围与「不重复已有测试」的判据（lead 已裁定 2026-12-23）

**决策**：一个 WI10 新测试只有在至少满足下列一条时才成立：

1. **跨 WI 路径**：从公共入口（`IMigrationEngine`、启动入口、CLI）到最终可观察状态（数据库效果 + 账本行），中间跨越两个以上 WI 的交付面，且没有单个 WI 的测试走过这条完整路径。
2. **该路径的负例**：类型化错误 + 零效果（数据库与账本都没有被进一步改变），且既有测试没有对该路径断言过。
3. **机械约束**：设计文档已规定（A2/A3/A7/A10 等）但当前没有任何自动化门禁的不变式。
4. **可重复性/卫生策略**：普通测试无法表达的运行策略（N 次运行、禁止 skip/retry）。

不满足以上任一条的测试视为重复，拒绝。判据是「断言的**区别性属性**」，不是「换了 fixture / 换了载体」：只把同一断言换一个测试类或换一种数据库，仍是重复。

每个新测试的类注释必须写明它「与哪个既有测试的区别」。本 WI 唯一的新 journey 与四个最接近的既有测试逐条对照（B2/B3）：

| 既有测试 | 它已覆盖 | journey 的区别性断言（它没有的） |
|---|---|---|
| `TestMigrationLedgerE2E`（`:80`、`:149`、`:180`、`:186`、`:234`） | 程序化模型的 apply → 查询 → rollback → 再 apply；v1 → upgrade → migrate；并发 fencing | 同一序列里包含 **v1→v2 账本升级** + **失败/补偿** + **repair** + **rollback** + **再 apply**，并断言每个版本的 attempt 连续演进；既有 E2E 各段分离且无失败/repair 段 |
| `TestWi8FaultInjectionMatrix`（`:402`） | 程序化模型、具体引擎的 migrate → 自动补偿 → repair remove-failed → migrate | 迁移模型来自 **VFS 文件**；入口是 **`IMigrationEngine` 门面**；序列含 **账本升级** 与 **rollback**；断言跨版本的 history/attempt/run_kind 演进 |
| `TestRollbackByVersion`（`:170` 等） | 程序化模型、具体引擎的 rollback 选择、锁临界区、三类负例 | rollback 与 **升级 + 失败 + repair** 在同一库状态上串联；断言 rollback attempt 与正向 `compensated_by_attempt` 的配对关系 |
| `TestMigrationFileScanner`（`testMigrateFromXmlFilesExecutesChanges`、`testXmlDataChangesExecute`） | VFS XML 文件 → scanner → 引擎的 migrate happy path | 文件路径之后继续走 **账本升级、失败、repair、rollback、再 apply** 并断言账本形态；既有测试只断言表效果 |

不满足该表的「区别性属性」的 journey 直接删除，把差异并入既有测试（本计划不建议合并，理由：既有测试已 completed，改动它们会扩大回归面且违反「既有测试只读」的纪律）。

**理由**：M1 已有 832 个用例，WI10 的价值在组合路径与机械约束，不在再堆变更类型矩阵。

**被拒方案**：(a) 把所有既有测试按 WI 重命名分组（零新证据）；(b) 为每种变更类型再跑一遍端到端（重复 `TestAllChangeTypesMatrix`）；(c) 在 WI10 补 rollback/多 querySpace 矩阵（越界到 WI11/WI22）。

### D2 跨 WI H2 journey 的场景定义（lead 已裁定 2026-12-23）

**决策**：新增**一个** journey 测试（JUnit 5 + H2 mem + `AbstractMigrationTestCase`），只依赖 `IMigrationEngine` 接口类型，迁移模型来自 VFS 文件。它必须断言既有测试没有的组合：**v1→v2 账本升级 + 文件驱动 apply + 失败/补偿 + repair + rollback + 再 apply 在同一库状态上连续发生，并断言每个版本的 attempt / apply_attempt / run_kind 演进**（B2/B3）。

**场景 `testLedgerUpgradeThenLifecycleFromFilesThroughTheFacade`**：

0. 种子：**专用 v1 seed fixture**（v1 账本 DDL + 仅一行 `0.9.0 SUCCEEDED` + 其业务表）。**不复用 `shape-a.sql`**：它含 FAILED 1.0.1、DIRTY 1.0.2、`R__seed` 与 200 字符版本，`DIRTY` 会全局挡住 journey（B2）。
1. `upgradeLedger(defaults, context)`（门面）→ `DONE`；断言 v2 两表存在、导入行 `0.9.0`：`SUCCEEDED`、`attempt=1`、`apply_attempt=1`、`checksum_version=LEGACY_UNKNOWN`；marker `DONE`。
2. `migrate`（VFS：V1.0.0 成功迁移 + V1.0.1 第二个变更必然失败；两版本都带显式 `<rollback>`）。context 显式 `setAllowDestructiveRollback(true)`（F4），只设置 live 字段（`MigrationContext.java:27-43`）：`jdbcTemplate`、`dialect`、`querySpace`、`migrationPaths`、`installedBy`、`failFast`、`sqlEscapeHatchPolicy`、`allowDestructiveRollback`。
   - V1.0.0 成功：history `SUCCEEDED`、`attempt=1`，change 行 `SUCCEEDED`。
   - V1.0.1 失败：断言类型化错误码；history 终态**钉为 `FAILED`**、`attempt=1`（保持正向 APPLY attempt，不改成补偿 attempt）；**补偿 attempt=`2`**，成功前缀行 `COMPENSATED` 且 `compensated_by_attempt=2`，逆操作行 `run_kind=ROLLBACK`、`attempt=2`、`SUCCEEDED`；失败 attempt 内没有正向 `SUCCEEDED` 行。**不写 `DIRTY` 分支**（若执行时证明该前缀不可补偿，则必须改用 `repair --compensate` / `--resume` 的步骤并在此 Decision 中改写，而不是放宽断言）。
3. 再次 `migrate` → 类型化阻塞；**零新 change 行、零新 DDL 效果**（前后 history/change 行数与表集合快照相等，负例：不 blind replay）。
4. `repair --remove-failed --version 1.0.1 --confirm` → history `PENDING`；失败 attempt 的 change 行按动作语义删除；`0.9.0` 与 V1.0.0 行不受影响。
5. 测试 DDL 创建缺失的目标表（模拟外部条件修复）。
6. 再次 `migrate` → V1.0.1 成功；其 **history attempt** 严格大于该版本此前所有 history attempt；最终对象只有一份、数据行数精确。
7. `rollback("1.0.1")`（门面）→ `ROLLED_BACK`；history 的 attempt 是新的 rollback attempt、`attempt_kind=ROLLBACK`；正向行 `compensated_by_attempt` 指向该 rollback attempt；逆操作行 `run_kind=ROLLBACK`、`SUCCEEDED`。
8. 再次 `migrate` → V1.0.1 以**新 attempt** 重新应用。
9. 跨版本不变量（M1）：**history attempt** 每版本单调递增，且同一 attempt 号不被另一个 run kind 复用。**change 级补偿 attempt 是例外**：显式 `repair --remove-failed` 删除补偿行后，该号码可被下一次 apply 重新分配（实测形态：1 apply → 2 补偿 → 删除 → 2 再 apply）；测试显式断言该行为，**不声称「从不复用」**。`apply_attempt` 指向产生当前已应用状态的正向 attempt；导入的 `0.9.0` 全程不被改写。
10. 负例：`rollback("9.9.9")`（未应用）→ 类型化拒绝，数据库与账本零变化。

**区别性断言**（D1 表）：账本形态从 v1 变为 v2 之后，同一序列中的 history/change 行继续演进，且 attempt/run_kind 的配对关系可逐行核对——`TestMigrationLedgerE2E`、`TestWi8FaultInjectionMatrix`、`TestRollbackByVersion`、`TestMigrationFileScanner` 都没有这个组合。

**理由**：这是唯一把「文件解析（WI1）→ 账本升级/状态机（WI2）→ 语句/渲染（WI3/WI6）→ 锁（WI4）→ 事务/检查点（WI5/WI7）→ 失败处置/补偿/repair（WI8）→ 门面（WI9）→ rollback」串在一条用户路径上的测试。

**被拒方案**：(a) 保留两条 journey（J1/J2）——与既有 E2E 重复，lead 裁定 FAIL；(b) 删除 journey 并把差异并入既有测试——既有测试已 `completed`，改动会扩大回归面且违反「既有测试只读」；(c) 在 journey 中引入 EQL/视图——EQL 运行时归 WI18，会变成未交付能力的假依赖。

### D3 架构约束清单与实现方式（lead 已裁定 2026-12-23）

**决策**：新增四条门禁 + 扩展一条既有门禁 + 最终加一张门禁清单。全部是**测试代码**，不修改 `src/main/java`。

| ID | 不变式 | 规范来源 | 实现方式 | 红证明 |
|---|---|---|---|---|
| **A-DIALECT** | 不得按方言名分支；只允许模板存在性、诊断、校验/身份证据、用户声明的 dbType/dbSpecific 选择 | `00-vision.md:30-32` A2；`03-dialect-and-ddl.md:13-18`、`:209` | 扫描 `src/main/java`（先 mask，复用 `TestZeroBareJdbcSourceScan.mask` / `realSourceRoot`）；finding 单元 =（文件，方法），每条 finding 携带**排序后的归一化表达式集合**：`call:<receiver>.getName()`、`literal:<name>`、`set:<symbol>{<sorted members>}`、`case:<name>`；三桶；集合精确相等（F6） | 新增 `case "db2"`、新集合成员或新 `getName` 调用 → 集合不等 → 失败；删除仍匹配的条目 → 失败；债务条目必须写 owner=WI16 |
| **A-PACKAGE** | 硬规则 + 包边只减不增 | `01-architecture-baseline.md:276-302`（分层包）；实测图见 Current Baseline | 解析 main 源码 import，映射到顶层子包；硬规则 H1–H6 + 全边集合 ratchet | 合成 import 图新增一条边 → 失败；删除一条边但未更新 ratchet → 失败 |
| **A-GENERATED** | `_gen` 是生成物：按生成器族断言标记/位置/引用，且再生成任务仍在 | `AGENTS.md` 生成物红线；roadmap `:391` | 先跑真实树，再按 B1 族表断言：xdsl `model/_gen` 需 `CPD-OFF` + `generate from /nop/schema/...`；orm-entity `entity/_gen/_*` 需 `CPD-OFF`（不要求 `generate from`）；PK builder 是单独族，缺 `CPD-OFF` 时只允许精确例外。另：必须在 `_gen/` 下，非 `_gen` 文件不得带标记；`_gen` 只能被门面包（`model` / `entity`）引用；`nop-ib.tasks.json` 仍声明 `src/main/java/**/_gen/**` 与 `entity/**` 输出 | 每族缺标记/错位置/越界引用/任务输出被删 → 逐条失败；例外只能逐文件，不能放宽成「全部可选」 |
| **A-ERRORCODE** | 错误码形态：常量名 ↔ 码后缀；描述占位符 ↔ 声明 argNames（双向）；argNames 都来自 `ARG_*` 常量（2 处既有例外，只减不增）。错误码唯一性已由既有断言覆盖（`TestDbMigrationErrors.java:52-53`），不重复新增 | `04…operations.md` §八；`TestDbMigrationErrors` 既有两条 | **扩展** `TestDbMigrationErrors`，对 86 个 `ErrorCode` 字段执行；占位符与 argNames 都解析 `ARG_*` 常量与内联字符串字面量 | 合成一个占位符与 argName 不一致、或 argName 非 `ARG_*` 的 `ErrorCode` → 检查器报错 |
| **A-GATE-INVENTORY** | 门禁清单可盘点：每个不变式映射到一个活的测试类 + 方法 | `00-vision.md` A7；本计划 | 清单（常量表）逐条 `Class.forName` + 反射找 `@Test` 方法；清单共 11 条（既有 5 + 新增 5 + 扩展 1，含清单自身，见下表） | 合成清单含不存在类/方法 → 失败 |

**统一门禁清单（A-GATE-INVENTORY 的内容）**：

| # | 门禁 ID | 不变式 | 归属测试（类#方法） | 来源 |
|---|---|---|---|---|
| 1 | `ZERO-JDBC-CHECKSTYLE` | 零裸 JDBC（静态规则） | `TestCheckstyleIllegalImport#testRealSourceTreePassesGate` | 既有 |
| 2 | `ZERO-JDBC-SCAN` | 零裸 JDBC（源码扫描） | `TestZeroBareJdbcSourceScan#testRealSourceTreePassesGate` | 既有 |
| 3 | `SINGLE-DISPATCH` | 单一变更分派，无第二张 executor 表 | `TestMigrationEngineRegistry#testSingleConcurrentRegistryAndNoSecondDispatchTable`、`TestMigrationHandlerRegistry#testAllEighteenChangeTypesAreRegisteredFromDayOne`、`TestNoExecutorFallback#testOnlyTheTransitionalWrapperCallsTheLegacyExecutor` | 既有 |
| 4 | `WRITE-ENTRY` | 公共写入口全部登记为 command/non-command | `TestMigrationWriteEntryRegistry#testEveryPublicMethodIsRegistered` | 既有 |
| 5 | `NO-SILENT-NOOP` | 变更级缺字段/空语句类型化失败 | `TestNoSilentNoOp#testEveryChangeTypeFailsTypedOnItsEmptyRequiredField` | 既有 |
| 6 | `DIALECT-NAME` | 不按方言名分支（白名单三桶） | `TestDialectNameBranchBoundary#testNoUnregisteredDialectNameBranch` | 新增 |
| 7 | `PACKAGE` | 硬规则 + 包边只减不增 | `TestModulePackageBoundaries#testHardRulesAndEdgeRatchet` | 新增 |
| 8 | `GENERATED` | 生成物标记/位置/引用 + 再生成任务仍在 | `TestGeneratedArtifactBoundary#testGeneratedMarkersLocationsAndImports` | 新增 |
| 9 | `HYGIENE` | 无 skip/retry 构造，缺环境显式失败 | `TestTestSourceHygiene#testNoSkipOrRetryConstructs` | 新增 |
| 10 | `ERRORCODE` | 常量名 ↔ 码后缀；占位符 ↔ argNames | `TestDbMigrationErrors#testConstantNamesMatchCodeSuffix`、`#testPlaceholdersMatchDeclaredArgNames` | 扩展 |
| 11 | `GATE-INVENTORY` | 清单自身可盘点（自引用） | `TestArchitectureGateInventory#testEveryRegisteredGateExists` | 新增 |

**硬规则 H1–H6（今天为真）**：

- H1 `model`（含 `model/_gen`）不得依赖 `core` / `render` / `executor` / `ledger` / `precondition` / `sdk` / `gen` / `initialize` / `entity` / `api`；只允许根包错误类与 `model/_gen`。
- H2 `api` 不得依赖 `render` / `executor` / `initialize` / `gen`。
- H3 `sdk` 不得依赖 `render` / `executor` / `ledger`。
- H4 `precondition` 不得依赖 `render` / `executor` / `ledger`。
- H5 `gen` 不得依赖 `core` / `ledger` / `render`。
- H6 `_gen` 只能依赖自己的门面包、同名 `_gen` 与根包（在归一之前按原始包路径检查）。

**全边 ratchet**：节点归一含 `<root>`（规则见 Current Baseline），把那张 12 节点完整边表写进测试常量，只允许删除、不允许新增；**不做无环断言**。这样即使硬规则没覆盖到，也不会出现新的反向依赖（例如未来把 `initialize` 引进 `render`）。

**白名单纪律**：

- 三桶：`ALLOWED_BY_DESIGN`（冻结，必须有理由并指向规范）、`DEBT`（只减不增，必须写 owner WI 与理由）、`FORBIDDEN`（其余全部）。
- **F6：`ALLOWED_BY_DESIGN` 也是精确冻结集合**。新增一条必须同时（a）修改对应规范文档（`00-vision.md` / `03-dialect-and-ddl.md` 等），（b）由 lead 裁定。只有 `DEBT` 可减是不够的。
- 每条 `DEBT` 在 WI16 完成时必须能被删除；删除后若源码仍匹配，测试失败。
- 不得用行号作为键；不得用通配整文件豁免（必须精确到方法/表达式）。
- **A-DIALECT 的记录值（2026-12-23 扫描；集合精确相等）**：
  - 集合成员的快照只对**显式列出的方言名集合符号**（如 `MYSQL_LIKE`、`POSTGRES_LIKE`、`SUPPORTED_DIALECTS` 与 `DdlSyntax` 的族常量集合）做，键形如 `set:<symbol>{<sorted members>}`；不把所有字符串字面量都记入集合（M2）。
  - `ALLOWED_BY_DESIGN`（8 个方法 + 1 个字面量归一方法）：
    1. `LockSqlTemplates.<init>` — 模板存在性选择。
    2. `MigrationTransactionCoordinator.resolveDialect` — 一致性校验。
    3. `MigrationTransactionCoordinator.dialectName` — 身份证据。
    4. `MigrationLedgerUpgrade.dialectUnsupported` — 诊断。
    5. `IndexExistsChecker.checkIndexExists` — 诊断。
    6. `RenderSupport.dialectUnsupported` — 诊断。
    7. `SqlChangeHandler.getSqlForDialect` — 用户 `dbSpecific` 模板选择。
    8. `DbTypeFilterHandler.render` — 用户 `dbTypeFilter` 选择。
    9. `DbTypeNames.normalizeDbType` — 用户 dbType 归一（字面量 `"mssql"`）。
  - `DEBT`（2 条，owner WI16，按表达式逐条登记，不整文件豁免）：`DdlSyntax` 的 family 判定及其下游语法选择（含族常量、两个集合、四个 switch case）；`RenameColumnHandler` 的方言能力判定（含 `SUPPORTED_DIALECTS`）。WI16 完成后必须归零。
  - 执行时先运行扫描器，把实际条目键（文件 + 方法 + 表达式集合）写入测试常量，再断言集合相等；计划中的上表是 2026-12-23 基线，偏差必须显式裁定。
- **A-ERRORCODE 的内联 argName 例外（只减不增）**：例外定义为 **ErrorCode 名集合** `{ERR_DB_MIGRATION_TYPE_MISMATCH, ERR_DB_MIGRATION_INVALID_EQL}`（精确相等）。这两个错误码共有 **3 个内联 argName 字面量**（`declaredType`、`derivedType`、`detail`，见 `DbMigrationErrors.java:202-205`、`:213-216`）；argNames 已正确声明，只是未用 `ARG_*` 常量，下次触碰时统一。

**理由**：既有门禁分散在各测试类，且没有任何一条覆盖方言名/包边界/生成物/错误码全形态；用 ratchet 而不是硬禁止，才能在不越界修 WI16 债务的前提下立即阻止新增违规。

**被拒方案**：(a) 直接硬禁止方言名分支——当前必红，等于强制在 WI10 做 WI16；(b) 只写文档约定、不加测试——不可持续；(c) 把现有包环重构成无环分层——大范围生产代码改动，不在 WI10 范围；(d) 为每条约束各建一个独立 Maven profile/脚本——与模块测试脱节，容易不跑。

### D4 可重复性、flaky 与显式环境门控（lead 已裁定 2026-12-23）

**决策**：

1. **默认构建只跑一次**；closure 证据要求两组连续运行（lead 裁定 2026-12-23）：
   - **全模块套件连续 3 次**全绿；
   - **子进程重的类单独连续 3 次**：`TestCrashRecoveryTwoProcess`（7）+ `TestMigrationLockTwoProcess`（2），共 9 个用例，每次都必须执行并通过。

   每次记录 surefire 聚合（tests / failures / errors / skipped）与耗时。运行预算见 D5。
2. **禁止任何形式的失败重跑**：不加 `rerunFailingTestsCount`、不写「失败后重试一次」的测试逻辑、不把断言放宽成 eventually。唯一允许的有界重试是既有子进程内 H2 `AUTO_SERVER` 接管/重连（`TwoProcessMigrationHelper.java:325-356`），它重试的是环境连接，不是断言。
3. **禁止静默跳过**：不得使用 `assumeTrue` / `assumeFalse` / `Assumptions.*` / `@Disabled` / `@EnabledIf*` / `@DisabledIf*` / `@EnabledOnOs` 等条件禁用。缺环境必须显式失败并给出修复命令（既有形态：`TestMigrationLockTwoProcess.java:198-205`、`TestCrashRecoveryTwoProcess.java:248-255`）。
4. **双进程测试必须真跑**：在 N 次证据运行中，`TestCrashRecoveryTwoProcess`（7）与 `TestMigrationLockTwoProcess`（2）必须执行并通过。若在 nop-ib 下因缺 `surefire.test.class.path` 失败，按已记录的规则回退直接 Maven（`2671:632-635`）并在证据中写明原因；**不得**跳过、不得删测试、不得把失败记为已知限制而通过。
5. **flaky 裁定**：任何一次间歇失败都是 blocker。必须定位根因并使其确定性（有界等待、独立数据库、固定清理顺序），或在 plan 中显式登记为 flaky risk 并给出 successor。不得通过重跑取得绿色。既有交接声明见 `TestCrashRecoveryTwoProcess.java:43-45`。
6. **新增卫生门禁 A-HYGIENE**（F7）：
   - 扫描前先用 `TestZeroBareJdbcSourceScan.mask` 剥离注释与字符串（否则检测器里的 `"assumeTrue"` 等常量会自命中）。
   - 扫描器自身的源文件必须 0 命中（显式断言，不用「排除自己」掩盖规则）。
   - `src/test/java` 中出现 `assumeTrue` / `assumeFalse` / `Assumptions.*` / `@Disabled` / `@EnabledIf*` / `@DisabledIf*` / `@EnabledOnOs` 即失败（当前白名单为空）。
   - 有界 early-return 扫描：`@Test` 方法内「条件含 `System.getenv` / `System.getProperty` / `Files.exists` / OS 判定，且分支体为 `return;`」的模式即失败；登记残余：这是启发式，不做完整数据流证明，由 review 兜底。
   - 模块 pom 与根 surefire 配置不得有 `rerunFailingTestsCount` / `skipTests` / `testFailureIgnore=true`。
   - 子进程 classpath 的结构钉**只扫描** `TestCrashRecoveryTwoProcess.java` 与 `TestMigrationLockTwoProcess.java` 两个文件：断言它们从 `surefire.test.class.path` 取值并显式失败。

**理由**：roadmap 的出口要求「全部测试可重复」；M1 的并发/崩溃证据只有在重复运行下才可信。`assumeTrue` 会把「没跑」伪装成「通过」。

**被拒方案**：(a) 用 JUnit `InvocationInterceptor` 在构建内按属性重复所有测试——改变测试执行语义、与子进程超时/临时目录清理交互复杂，收益与简单循环相同；(b) 只记录一次运行结果；(c) 把双进程测试标 `@Tag("slow")` 并从默认构建排除——会违反「出口命令必须包含并发/崩溃证据」。

### D5 测试载体与运行时间预算（lead 已裁定 2026-12-23）

**决策**：

| 证据类型 | 载体 | 理由 |
|---|---|---|
| 引擎级 journey / 架构扫描 / 卫生 / 清单 | JUnit 5，进程内，H2 mem（`AbstractMigrationTestCase.java:75`） | 最快、独立库、无外部依赖 |
| 双进程并发/崩溃 | 既有子进程 helper + H2 file `AUTO_SERVER`（`TwoProcessMigrationHelper.java:337`、`CrashRecoveryProcessHelper.java:439`） | 唯一能证明跨进程互斥/崩溃残留的载体；不新增 harness |
| 手工 nop-ioc 容器 | **本模块不新增**（lead 裁定 2026-12-23：不加依赖） | 容器级启动矩阵已由 `nop-cli-core` 的 `TestDbMigrationContainerMatrix` / `TestDbMigrationThreeEntryE2E` 覆盖（`2671:603-620`）；本模块没有 `nop-ioc` 测试依赖。本 WI 只用既有载体：H2 mem/file、子进程、反射、源码扫描。 |
| 真库 | 无（D6） | WI17 |

**运行时间预算**：

- **计时口径**：以「各类耗时之和」为准（surefire XML 的 time 字段聚合，基线 78.9s）；根 surefire 为 4 fork 并行（`pom.xml:214`、`:221`、`:228`），**墙钟时间**单独记录、不设硬上限。
- 基线：各类耗时之和 78.9s（一跑；`TestCrashRecoveryTwoProcess` 41.6s，`TestMigrationLockTwoProcess` 9.0s）。
- 本 WI 新增测试：**≤ 20s**（架构扫描与一个 journey；不含双进程，因为不新增场景）。
- 单次完整模块测试：各类耗时之和 **≤ 120s**。
- 证据运行预算：全模块 3 × ~79s ≈ 4 分钟；双进程重类 3 × ~50s ≈ 2.5 分钟（两者可先后执行，合计约 6–7 分钟测试时间，不含 `-am` reactor 构建）。
- `-am` reactor 的总墙钟时间只记录、不设硬上限。
- N 次证据运行在默认构建之外执行。

**不修改 pom / surefire 配置**（已裁定）：重复运行在证据阶段用命令循环完成，不新增 Maven profile 或 execution。

**被拒方案**：提高并行度（根 surefire 已是 `forkCount=4` / `parallel=classes`，提高只会放大双进程测试的时序风险）；给双进程测试加更短的超时（会制造假失败）；为 journey 单独加 surefire execution（不必要的配置面）。

### D6 真库矩阵归 WI17（lead 已裁定 2026-12-23）

**决策**：WI10 只使用 H2。不添加 docker、testcontainers、`jdbc:tc:`、其他方言的连接或 CI job。

- 依据：roadmap WI17 明确承接 T1 渲染金样、T2 能力一致性、T3 docker 真库矩阵、T4 CI（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:329-333`）；设计 03 §八（`:159-203`）。
- `supportDdlTransaction=true` 只允许在测试 seam 显式覆盖，且只配 DML（H2 DDL 隐式提交，`03-dialect-and-ddl.md:180`）；生产方言全部 false（`TestMigrationDdlTransactionMatrix.java:179`）。
- 任何非 H2 的结论在本 WI 一律标 `[未实测]`，不得写入文档或断言。

### D7 与 WI11 / WI17 / WI22 的边界（lead 已裁定 2026-12-23）

| 后续 WI | 本计划不做什么 | 为什么 |
|---|---|---|
| **WI11**（逆变更与 rollback） | 不注入 rollback/补偿中途崩溃；不扩展 `rollback --to/--count/--last/--dry-run` | rollback 语义与崩溃面由 WI11 拥有；本 WI 只在 journey 中消费已实现的单版本 `rollback(version)` |
| **WI13 / WI14** | 不实现 `plan` / `validate` / `info` / `baseline` / `fake` / dry-run | 门面当前只有四个命令（`IMigrationEngine.java:42-78`） |
| **WI17** | 不做多库矩阵、docker、CI | D6 |
| **WI20** | 不新增事件/指标/审计断言 | 可观测性由 WI20 交付 |
| **WI21** | 不新建 db-migration owner doc、不改文档树 | owner doc 归 WI21 |
| **WI22** | 不做多 querySpace 完整驱动、性能、安全、全量里程碑 closure audit | WI22 的出口包含这些（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:361-364`）；本 WI 只做自己的 plan-level closure audit |

## Execution Plan

> **Phase 间依赖**：Phase 2（journey）与 Phase 1（架构门禁）互不依赖，可并行；Phase 3 依赖 Phase 1 + Phase 2 的全部产出（它要盘点门禁并对全套做两组各 3 次运行）。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把该 Phase 标为 `completed`。
> **执行纪律**：先跑一次基线（现有 832 用例）再动手；每个新门禁必须先有红证明（合成违规会失败）再断言真实树通过；任何失败都必须定位，不得用重跑取得绿色。

### Phase 1 - 架构约束门禁套件

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（新增架构门禁测试）、`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/TestDbMigrationErrors.java`（追加两条不变量）

- Item Types: `Decision`, `Proof`, `Fix`

- [x] `Decision`：固化白名单三桶格式（`ALLOWED_BY_DESIGN` / `DEBT` / `FORBIDDEN`）、条目键（文件 + 方法 + 归一化表达式集合，非行号）、`ALLOWED_BY_DESIGN` 与 `DEBT` 都精确冻结（F6）、以及 A-DIALECT 的记录值（`DdlSyntax`、`RenameColumnHandler` 债务 owner WI16）（D3）
- [x] `Proof`：A-DIALECT 门禁（真实树通过 + 合成新分支失败 + 白名单条目消失失败 + 债务 owner 必填）
- [x] `Proof`：A-PACKAGE 门禁（硬规则 H1–H6 + 全边 ratchet；真实图通过 + 合成新边失败 + 收缩未更新失败）
- [x] `Proof`：A-GENERATED 门禁（按 B1 族表：xdsl `model/_gen` 的双标记、orm-entity `entity/_gen/_*` 的 `CPD-OFF`、PK builder 的精确例外；位置/引用受限；`nop-ib.tasks.json` 仍声明再生成输出；每族合成违规各自失败）
- [x] `Fix`：扩展 `TestDbMigrationErrors`：常量名 ↔ 错误码后缀；描述占位符 ↔ 声明 argNames（双向，解析 `ARG_*` 与内联字面量）；argNames 均来自 `ARG_*` 常量（2 处既有例外只减不增）；错误码唯一性沿用既有断言（`:52-53`）
- [x] `Proof`：错误码检查器的红证明（合成不匹配的 `ErrorCode` 会报错，不是恒真）
- [x] `Decision`：确认本 Phase 不修改 `src/main/java`；两处方言名债务登记为 WI16 successor（不是 non-blocking follow-up）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] A-DIALECT：真实树通过；执行时先把扫描结果写入测试常量，之后白名单集合**精确相等**（2026-12-23 基线：8 个 `getName` 允许方法 + 1 个名字归一方法，2 条债务）；不得有未分类条目、不得新增；每条债务写 owner=WI16 与规范理由；无行号键；合成 `case "db2"` / 新集合成员 / 新 `getName` 调用失败；删除一条仍匹配的白名单条目 → 失败（`TestDialectNameBranchBoundary`）
- [x] A-PACKAGE：六条硬规则在真实树上通过；全边 ratchet 与实测图一致；合成新增边失败；合成删除边但未更新 ratchet 失败（`TestModulePackageBoundaries`）
- [x] A-GENERATED：真实树通过；xdsl `model/_gen` 32/32 有 `CPD-OFF` + `generate from /nop/schema/...`；orm-entity `entity/_gen/_*` 3/3 有 `CPD-OFF`（不要求 `generate from`）；PK builder 的缺标记只以逐文件例外登记；缺标记、非 `_gen` 目录带标记、`_gen` 被门面外包引用、`nop-ib.tasks.json` 丢失 `_gen` 输出声明，每类合成违规失败（`TestGeneratedArtifactBoundary`）
- [x] A-ERRORCODE：86 个错误码全部满足「常量名 ↔ 码后缀」与「占位符 ↔ argNames」双向一致；argNames 全部来自 `ARG_*` 常量，例外集合精确等于 2 处既有内联字面量且不得新增；错误码唯一性由既有断言覆盖；合成不匹配样例被检查器报错（`TestDbMigrationErrors` 新增方法）
- [x] 无生产代码改动：执行开始时记录 `git status --porcelain` 快照；收口时只比较**非生成文件**（排除 `target/`、`_tmp/`、`_gen/` 与起始快照里已存在的他人改动），本计划归属的改动只有测试文件，`src/main/java` 为空
- [x] 新增测试耗时 ≤ 10s（架构门禁扫描；surefire 单类时间之和 1.7s，记录在 `Closure`；与 Phase 2 的 journey 合计 ≤ 20s）
- [x] **端到端验证**：不适用（本 Phase 只做源码/构建描述级约束，没有用户入口到输出的运行路径）；运行时端到端路径由 Phase 2 的 journey 承接，Phase 3 在重复运行中再次执行它
- [x] **接线验证**：每个门禁都指向真实模块源码根/真实 pom/真实任务描述（不是空目录、空集合或临时假树），且覆盖断言在目标为空时失败（复用 `TestZeroBareJdbcSourceScan` 的 coverage 思路）
- [x] **无静默跳过**：所有门禁在真实树上运行；任何无法判定的输入显式失败，不 `return` 通过
- [x] **No owner-doc update required**（已裁定）：WI10 只把既有规范性不变式机械化，不改变任何契约；`ai-dev/design/` 与 `docs-for-ai/` 不更新
- [x] `ai-dev/logs/2026/12-23.md` 对应条目已更新（并行模式：由 coordinator 串行写入；执行者按 lead 指令未写，已移交 coordinator）

### Phase 2 - 跨 WI H2 端到端 journey

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`（新增 journey 测试）、`nop-persistence/nop-db-migration/src/test/resources`（新增 `wi10-journey` 迁移 fixtures 目录）

- Item Types: `Proof`, `Feature`

- [x] `Feature`：journey fixtures（V1.0.0 成功迁移 + 显式 rollback；V1.0.1 带一个成功前缀变更与一个必然失败的变更 + 显式 rollback），只使用 H2 已有的语义变更，不使用 SQL 逃生舱（`wi10-journey/V1.0.0__create_order.migration.xml`、`V1.0.1__create_item_then_fail.migration.xml`；context `sqlEscapeHatchPolicy=FORBID` 下整条 journey 通过）。注：上述相对路径在 `check-doc-links --strict` 中记为 1 条 warning（相对仓库根不可解析）；fixtures 实际位于 `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/wi10-journey/`，不影响退出码 0
- [x] `Proof`：**一条**合并 journey `testLedgerUpgradeThenLifecycleFromFilesThroughTheFacade`（门面 + 文件驱动）：v1 账本种子 → `upgradeLedger` → migrate（V1.0.0 成功、V1.0.1 失败且 `allowDestructiveRollback=true`、终态钉 `FAILED` + 补偿细节）→ 再次 migrate 被类型化阻塞且零新效果 → `repair --remove-failed` → 外部条件修复 → migrate 成功 → `rollback("1.0.1")` → 再 migrate；含未应用版本 rollback 负例（D2）（`ledger/TestWi10LifecycleJourney`）
- [x] `Proof`：断言账本细节（history 的 state/attempt/attemptKind/applyAttempt；change 行的 state/runKind/compensatedByAttempt），不只断言表存在
- [x] `Decision`：类注释写明与 `TestMigrationLedgerE2E`、`TestWi8FaultInjectionMatrix`、`TestRollbackByVersion`、`TestMigrationFileScanner` 的区别（D1 对照表）

Exit Criteria:

- [x] 合并 journey 通过：升级后账本为 v2 形态（导入行 `LEGACY_UNKNOWN` 不被改写）；失败迁移 history 终态**钉为 `FAILED`**、正向 `attempt=1`、`compensated_by_attempt=2` 指向 `ROLLBACK` 补偿 attempt、逆操作行 `SUCCEEDED`（无 `DIRTY` 分支）；第二次 migrate 被类型化阻塞，数据库与账本零新效果（不 blind replay）；repair 后为 `PENDING`；外部条件修复后 migrate 成功、**history attempt** 递增、无重复对象或数据；rollback 后 `ROLLED_BACK` + 逆操作行 + 正向行配对；再 migrate 是新 history attempt；**history attempt 每版本单调且不复用于其他 run kind；change 级补偿 attempt 在 `remove-failed` 后允许被重新分配（显式断言，不声称从不复用）**
- [x] **端到端验证**：入口是 `IMigrationEngine`（接口类型），出口是数据库效果 + 账本行；迁移模型来自 VFS 文件（不是程序化构造）
- [x] **接线验证**：journey 使用的 `migrate` / `repair` / `rollback` 都产生真实数据库或账本效果（证明不是 stub）；不接受「只断言返回非空」
- [x] **无静默跳过**：无 `assumeTrue`；每一步都有断言；失败分支用 `assertThrows` 并断言错误码与零效果（首次失败 `nop.err.dao.sql.bad-sql-grammar`；阻塞 `UNSUPPORTED_STATE_TRANSITION`；未应用 rollback `ROLLBACK_VERSION_NOT_APPLIED` + 快照相等）
- [x] 新增测试耗时 ≤ 10s（surefire 单类 8.242s；**例外记录**：4 fork 并行争用时单次 12.987s > 10s，原因是并行 fork 争用而非 journey 本身；该值仍在 D5「本 WI 新增测试合计 ≤ 20s」预算内，**lead 已裁定以 D5 合计预算为准**。构建通道：nop-ib 快路径被并发会话占用，排队约 10 分钟后报 `-pl module not in reactor`，按文档化回滚改用直接 Maven，命令见执行报告）
- [x] **No owner-doc update required**：只新增测试，不改变行为契约
- [x] `ai-dev/logs/2026/12-23.md` 对应条目已更新（并行模式：coordinator 串行写入；执行者按 lead 指令未写，已移交 coordinator）

### Phase 3 - 可重复性、统一门禁清单与 WI10 出口

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（卫生门禁 + 门禁清单）、本计划 `Closure` 段

- Item Types: `Proof`, `Decision`, `Fix`

- [x] `Proof`：A-HYGIENE 门禁（mask 后扫描；扫描器自身 0 命中；无 skip/retry 构造；有界 early-return 扫描 + 残余登记；pom/surefire 无 rerun/skip；只扫两个子进程测试文件的 classpath 显式失败）
- [x] `Proof`：A-GATE-INVENTORY 门禁（11 条门禁逐条映射到活的类与方法，含清单自身；缺一即失败）
- [x] `Proof`：全模块套件连续 3 次运行（记录每次 surefire 聚合与耗时）
- [x] `Proof`：双进程重的类（`TestCrashRecoveryTwoProcess` + `TestMigrationLockTwoProcess`，9 个用例）单独连续 3 次运行（记录每次聚合与耗时）
- [x] `Proof`：分别记录「本模块绿」`./mvnw test -pl nop-db-migration`（N=3 全绿，867/0/0/0）与 **reactor 完整命令** `./mvnw test -pl nop-db-migration -am`：**上游 `nop-dao` 阻断（非本 WI）**；**lead 已明确裁定为 reactor 例外**——模块级 867/0/0/0 与过滤 reactor（22 模块 SUCCESS）为 WI10 证据，reactor 字面出口的上游失败归 nop-dao owner（见 `Closure`）
- [x] `Fix`：把 roadmap WI10 出口 → 证据映射表写入 `Closure`
- [x] `Proof`：三脚本（`check-plan-checklist --strict`、`scan-hollow-implementations --module … --severity high`、`check-doc-links --strict`）

Exit Criteria:

- [x] A-HYGIENE：真实树通过（mask 后零 skip/retry 构造）；扫描器自身源文件 0 命中；合成含 `assumeTrue` / `@Disabled` / `rerunFailingTestsCount` / 环境条件 early-return 的输入失败；模块 pom 与根 surefire 配置无重跑/跳过；只对 `TestCrashRecoveryTwoProcess.java`、`TestMigrationLockTwoProcess.java` 断言 `surefire.test.class.path` 显式失败逻辑被钉住；启发式残余已登记（`TestTestSourceHygiene`）
- [x] A-GATE-INVENTORY：清单中每个门禁都解析到存在的测试类与 `@Test` 方法；合成缺一个门禁 → 失败（`TestArchitectureGateInventory`）
- [x] 全模块连续 **3 次**运行全绿：每次 867 tests（基线 832 + 本 WI 新增 35：Phase 1 门禁 22 + journey 1 + Phase 3 门禁 9 + `TestDbMigrationErrors` 新增 3），failures=0，errors=0，skipped=0（记录在 `Closure`）
- [x] 双进程子集连续 **3 次**运行全绿：每次 9 tests / 0 failures / 0 errors / 0 skipped（`TestCrashRecoveryTwoProcess` 7 + `TestMigrationLockTwoProcess` 2）
- [x] 无 flaky：两组 3 次运行中没有一次间歇失败（全模块 3/3、双进程 3/3 全绿）；无需登记 flaky risk（D4）
- [x] **本模块绿**：`./mvnw -o -pl nop-persistence/nop-db-migration test` BUILD SUCCESS（3 次运行均 867/0/0/0，上游 SNAPSHOT 已在本地仓库，无需先 install）
- [x] **reactor 完整命令：上游 `nop-dao` 阻断（非本 WI）**：`./mvnw test -pl nop-db-migration -am` 未绿（roadmap WI10 出口的完整命令，`ai-dev/backlog/nop-db-migration-v2-roadmap.md:287`）；**lead 已明确裁定为 reactor 例外**：模块级 867/0/0/0 与过滤 reactor（22 模块 SUCCESS）为 WI10 证据，reactor 字面出口的上游失败归 nop-dao owner。**2026-12-23 实测**：`-pl nop-db-migration` 在 Maven 4 无法解析；路径形式的完整命令被上游 `nop-dao` 的 `TestSqlLogTraceFields`（2 tests，确定性失败）阻断，`nop-db-migration` SKIPPED（已归因）；文档化过滤 reactor 命令 `-Dtest='io.nop.db.migration.**'` BUILD SUCCESS，本模块 867/867
- [x] **端到端验证**：全模块 3 次运行每次都包含 Phase 2 的 journey（文件 → 门面 → 数据库/账本）；双进程子集 3 次运行包含 9 个跨进程用例；证明完整路径在重复运行下稳定，而不是只跑组件单测
- [x] **接线验证**：A-GATE-INVENTORY 证明清单里每个门禁测试类与方法都真实存在、可被反射找到并有 `@Test`（不是只写在文档或清单里）
- [x] roadmap WI10 出口映射表已写入 `Closure`（全绿 + 负例）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2672-wi10-evidence-suite.md --strict` 退出码 0（closure 时；draft 阶段允许 warning）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（2026-12-23 实测 0 errors / 13 warnings：`2670` 6 条、nop-code 计划 41 的 6 条、本计划 Phase 2 文本里的相对路径 1 条）
- [x] **No owner-doc update required**（已裁定）：本 WI 不改行为/契约，不更新 `ai-dev/design/` 或 `docs-for-ai/`
- [x] `ai-dev/logs/2026/12-23.md` 对应条目已更新（并行模式：coordinator 串行写入；执行者按 lead 指令未写，已移交 coordinator）

## Risks And Rollback

- **把约束写成恒真**：门禁只断言「没有违规」而不证明「有违规时会红」，等于空壳。缓解：每条门禁必须有红证明（合成输入），并断言真实树非空/覆盖到目标文件。
- **白名单变成垃圾场**：以后每次违规都往白名单塞。缓解：三桶格式 + `DEBT` 只减不增 + owner 必填 + 条目消失即失败；review 时逐条核对。
- **行号漂移**：白名单/清单若按行号会天天红。缓解：按文件 + 方法 + 归一化表达式。
- **双进程测试在 nop-ib 下失败被误当作「已知限制」而通过**：缓解：D4 第 4 条；证据必须记录 9 个用例在每次运行中执行并通过。
- **并行 fork 下的双进程测试 flaky 风险**（F10）：根 surefire 以 `forkCount=4` / `parallel=classes` / `threadCount=1` 运行，双进程测试可能与其它测试类并发，CPU 与文件系统争用会影响 30s marker 等待和 120s/180s 子进程等待。缓解：每个测试独立 UUID 工作目录（现状）、有界等待带子进程输出、N=3 重复验证。**不改 pom**：若实测 flaky，记录（类、次数、子进程输出）并重跑；持续出现则上报 lead 裁定，**不修改测试断言**，也不新增 surefire 独立 execution。
- **reactor 与模块结果混淆**（F9）：`-am` 会构建上游模块；上游失败必须逐条归因（模块 + 错误），既不算本 WI 实现失败，也不算本 WI 成功。
- **工作区并发改动**：其他会话在同一 worktree 改动文件（当前有大量未提交改动）。缓解：执行开始时记录 `git status --porcelain` 快照，收口时只比较非生成文件并排除起始快照里已存在的他人改动；无归属的 diff 不计入本计划。
- **journey 变成第二个变更类型矩阵**：缓解：D1 判据 + 类注释写明区别；journey 只选少量变更。
- **N 次运行放大时间**：3 × ~80s 测试可接受；若环境慢，先记录基线再决定 N，不降低证据（改为记录更长耗时，而不是减少次数）。
- **H2 特有行为被误当作通用结论**：缓解：所有结论限定 H2；非 H2 交 WI17 并标 `[未实测]`。
- **修改既有测试**：只允许追加 `TestDbMigrationErrors` 的两条不变量；其他既有测试只读。若发现既有测试本身有缺陷，记录为 `Fix` 并单独裁定，不顺手改。
- **回滚**：本 WI 只增测试；若某门禁造成不可接受的维护负担，回滚该门禁测试并记录理由（不得回滚为零门禁）。

## Closure Gates

> 关闭条件：本 section 所有条目、每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 证据写入 `Closure` 后，才能把 `Plan Status` 改为 `completed`。
> 本计划不是纯文档计划：执行会新增测试代码，因此保留构建验证条目。

- [x] roadmap WI10 出口达成（reactor 例外已裁定）：本模块 `./mvnw test -pl nop-db-migration` 3/3 绿（867/0/0/0）；reactor 完整命令 `./mvnw test -pl nop-db-migration -am` 被上游 `nop-dao` 阻断（非本 WI）——**lead 已明确裁定为 reactor 例外**：模块级 867/0/0/0 与过滤 reactor（22 模块 SUCCESS）为 WI10 证据，reactor 字面出口的上游失败归 nop-dao owner；测试含负例（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:287`）
- [x] 所有 in-scope 项已 landed；没有被静默降级到 deferred/follow-up 的 in-scope 项
- [x] 无生产代码改动：按 Phase 1 的快照比较规则（起始 `git status` 快照 + 只比较非生成文件）证明本计划归属的改动不含 `src/main/java`、xdef、ORM、`_gen`
- [x] 架构门禁全部通过且有红证明：A-DIALECT、A-PACKAGE、A-GENERATED、A-ERRORCODE、A-GATE-INVENTORY、A-HYGIENE；既有零裸 JDBC/单一分派/写入口/无静默 no-op 门禁仍绿
- [x] 跨 WI H2 journey（合并为一条）通过，负例断言错误码 + 零效果
- [x] 全模块连续 3 次 + 双进程子集连续 3 次全绿、无 flaky、9 个跨进程用例每次执行
- [x] 无 `assumeTrue` / `@Disabled` / rerun-on-failure；缺环境显式失败
- [x] 真库/多 querySpace/rollback 崩溃注入/文档/可观测性等越界项已显式登记 successor（WI11/WI17/WI20/WI21/WI22）
- [x] owner docs：`No owner-doc update required`（已裁定：不更新）
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据（不同 task_id，非实现者）
- [x] **Anti-Hollow Check**：closure audit 已验证（a）journey 的调用链在运行时连通（门面 → 引擎 → 执行 → 账本），（b）门禁在真实树上非空运行且红证明成立，（c）无空方法体/静默跳过/no-op 作为正常实现
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2672-wi10-evidence-suite.md --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（2026-12-23 实测 0 errors / 13 warnings：`2670` 6 条、nop-code 计划 41 的 6 条、本计划 Phase 2 文本里的相对路径 1 条）
- [x] M1 出口逐条证据映射已写入 `Closure`（并发不重复执行 / 杀进程后可恢复或显式 DIRTY / H2 全路径绿）

## Deferred But Adjudicated

### 方言名分支债务（`DdlSyntax` 与 `RenameColumnHandler`）

- Classification: `out-of-scope improvement`（显式 successor ownership）
- Why Not Blocking Closure: 这两处是 A2 的已知债务，WI16 的交付就是「消灭名字分支、补齐能力位、不支持能力响亮失败」（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:322-327`）；WI10 的出口是证据套件，A-DIALECT ratchet 已阻止新增债务，并会在债务被修复时强制收缩白名单。
- Successor Required: `yes`
- Successor Path: roadmap WI16（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:322-327`）

### rollback / 补偿中途崩溃注入

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 恢复决策表已对 rollback 残留有构造化覆盖（`TestRecoveryDecisionTable` 的 R14a/R14b、`TestRecoveryExecution:363-500`）；真实双进程 rollback 崩溃面由 WI11（逆变更与 rollback）拥有。
- Successor Required: `yes`
- Successor Path: roadmap WI11（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:291-295`）

### 多 querySpace 完整执行驱动与端到端

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 顺序契约 helper 已有测试（`TestMigrationQuerySpaceOrder.java:28`），其 javadoc 明说完整 driver 不在该阶段；WI22 的出口包含多 querySpace 加固与全量回归。
- Successor Required: `yes`
- Successor Path: roadmap WI22（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:361-364`）

### 真库矩阵（MySQL / PostgreSQL / Oracle / SQL Server）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 的证据按 roadmap 只要求 H2；真库矩阵是 WI17 的交付（T3 docker 门控），未实测方言必须标 `[未实测]`。
- Successor Required: `yes`
- Successor Path: roadmap WI17（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:329-333`）

### 两个错误码使用内联 argName 字面量

- Classification: `watch-only residual`
- Why Not Blocking Closure: `ERR_DB_MIGRATION_TYPE_MISMATCH`（`DbMigrationErrors.java:202-205`）与 `ERR_DB_MIGRATION_INVALID_EQL`（`:213-216`）的 argNames 已正确声明，只是用字符串字面量而不是 `ARG_*` 常量；无行为差异，A-ERRORCODE 的语义不变量（占位符 ↔ argNames）对它们成立。
- Successor Required: `no`
- Successor Path: 无（下次触碰这两个错误码时统一为 `ARG_*` 常量）

### A-DIALECT / A-PACKAGE 的启发式盲区（别名数据流、全限定引用）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 两条门禁都是源码文本/import 级启发式，不做完整数据流证明。A-DIALECT 以（文件，方法）+ 归一化表达式集合为键，跨方法/字段传递的方言名别名可能漏检；A-PACKAGE 只解析 import 语句，直接写在代码里的全限定引用（如 `io.nop.db.migration.core.X`）不会进入边集。当前真实树的实测集合已精确冻结，任何显式新增的分支调用或 import 边都会失败；盲区只是更隐蔽的写法，不影响本 WI 证据成立，由 review 兜底。
- Successor Required: `no`
- Successor Path: 无（后续增强对应门禁测试时收敛）

## Non-Blocking Follow-ups

- WI11 接多版本回滚选择、`--dry-run` 与 rollback 崩溃注入。
- WI13 / WI14 在门面上追加 `plan` / `validate` / `info` / `baseline` / `fake` / dry-run；届时 journey 可扩展为覆盖诊断命令（本 WI 不预写）。
- WI16 删除方言名分支后，A-DIALECT 的白名单必须收缩到只剩允许形态（ratchet 会强制）。
- WI17 建立多库矩阵与 CI 后，本计划中所有 `[未实测]` 结论才可升级。
- WI21 撰写 db-migration owner doc 时，可引用本计划的证据面清单。
- WI22 收口多 querySpace、性能、安全与 M1–M4 里程碑 closure audit。
- `2670` 的 6 个 doc-link warning 不属本计划，由该计划 owner 决定是否清理；当前 `check-doc-links --strict` 实测退出码 0（closure audit 时 0 errors / 13 warnings：`2670` 6 条、nop-code 计划 41 的 6 条、本计划 Phase 2 文本里的相对路径 fixture 引用 1 条；本计划标记 completed 后该工具跳过 completed plan 的引用，复跑为 0 errors / 12 warnings）。

## Closure

Status Note: Phase 1–3 执行完毕。独立 closure audit 由 `wi10-closure-auditor` 完成：APPROVED-with-corrections（无行为/代码缺陷；门禁、journey、N=3 均经 live 复核成立；M1 三条判据在模块层达成）。两组 N=3 全绿且无 flaky；本模块 3/3 867/0/0/0。reactor 完整命令被上游 `nop-dao` 的既有失败阻断（非本 WI）：lead 已明确裁定为 reactor 例外，模块级 867/0/0/0 与过滤 reactor（22 模块 SUCCESS）为 WI10 证据，reactor 字面出口的上游失败归 nop-dao owner。`ai-dev/logs/2026/12-23.md` 条目按 lead 指令由 coordinator 串行写入。
Completed: 2026-12-23

**改动面（本 WI 全部为测试面）**：`TestDbMigrationErrors.java`（修改，追加 3 个方法）；新增 `TestDialectNameBranchBoundary.java`、`TestModulePackageBoundaries.java`、`TestGeneratedArtifactBoundary.java`、`TestTestSourceHygiene.java`、`TestArchitectureGateInventory.java`、`TestWi10LifecycleJourney.java` 与 `wi10-journey` 迁移 fixtures 目录。`src/main/java`、xdef、ORM 模型、`_gen` 零改动（`git status --porcelain` 只列出上述文件）。

**N=3 可重复性证据**

全模块套件：`./mvnw -o -pl nop-persistence/nop-db-migration test`（4 fork 并行，`pom.xml:214`/`:228`）。

| Run | 结果 | tests | failures | errors | skipped | 各类耗时之和 | 墙钟 |
|---|---|---|---|---|---|---|---|
| 1 | BUILD SUCCESS | 867 | 0 | 0 | 0 | 213.47s | 129s |
| 2 | BUILD SUCCESS | 867 | 0 | 0 | 0 | 194.69s | 102s |
| 3 | BUILD SUCCESS | 867 | 0 | 0 | 0 | 151.16s | 88s |

- 867 = 基线 832 + 本 WI 新增 35（Phase 1 门禁 22 + `TestDbMigrationErrors` 新增 3 + journey 1 + Phase 3 门禁 9）。
- 每次运行都包含 `TestWi10LifecycleJourney`（1）、`TestCrashRecoveryTwoProcess`（7）、`TestMigrationLockTwoProcess`（2），全部 0 skipped。
- 各类耗时之和超过 D5 的 120s 预算（基线 78.9s），原因是共享 worktree 的并发会话同时跑测试（4 fork × 多会话争用 CPU）；墙钟 88–129s。不是本 WI 新增测试导致：本 WI 新增测试合计约 10s（journey 7.9s、A-DIALECT 1.8s、其余 <0.2s）。

双进程子集：`./mvnw -o -pl nop-persistence/nop-db-migration test -Dtest='TestCrashRecoveryTwoProcess,TestMigrationLockTwoProcess' -Dsurefire.failIfNoSpecifiedTests=false`

| Run | 结果 | tests | failures | errors | skipped | 各类耗时之和 | 墙钟 |
|---|---|---|---|---|---|---|---|
| 1 | BUILD SUCCESS | 9（Crash 7 + Lock 2） | 0 | 0 | 0 | 56.03s | 52s |
| 2 | BUILD SUCCESS | 9（Crash 7 + Lock 2） | 0 | 0 | 0 | 57.44s | 51s |
| 3 | BUILD SUCCESS | 9（Crash 7 + Lock 2） | 0 | 0 | 0 | 55.70s | 51s |

注：双进程子集首轮采集时未清理 surefire reports 目录，聚合脚本把上一轮全模块报告也算进去了（日志本身 3 次均为 9/9 通过）；清理目录后重跑 3 次，上表以重跑为准。这不是为取得绿色而重跑，第一次运行没有失败。

**Reactor 证据**

| 命令 | 结果 |
|---|---|
| `./mvnw test -pl nop-db-migration -am`（roadmap 原文） | 项目选择失败：Maven 4 报 `The requested required projects nop-db-migration do not exist`（`-pl` 需相对路径或 `groupId:artifactId`） |
| `./mvnw -o -pl nop-persistence/nop-db-migration -am test`（等价路径形式） | **BUILD FAILURE**（57s）：上游 `nop-dao` 的 `io.nop.dao.jdbc.TestSqlLogTraceFields` 2 tests 失败（`expected: <true> but was: <false>`；`nop.jdbc.run` 日志尾部的 traceId/spanId 与门面取值不一致）。该测试单独重跑仍是同 2 个失败（确定性），与 `nop-db-migration` 无关。`nop-db-migration` 因此 SKIPPED。此失败既不算本 WI 的实现失败，也不算本 WI 成功 |
| `./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`（lead 文档化回退命令） | **BUILD SUCCESS**（65s）：22 个模块全部 SUCCESS；`nop-db-migration` 867 tests / 0 failures / 0 errors / 0 skipped |

**裁定**：lead 已明确裁定为 **reactor 例外**——模块级 867/0/0/0 与过滤 reactor（22 模块 SUCCESS）即 WI10 证据；reactor 字面出口的上游失败归 `nop-dao` owner（非本 WI）。

**Roadmap WI10 Exit → Evidence Map**（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:287`）

| roadmap WI10 出口 | 证据 | 结果 |
|---|---|---|
| `./mvnw test -pl nop-db-migration -am` 全绿 | 本模块：上述 N=3（3/3 BUILD SUCCESS，867/0/0/0）。reactor：完整命令被上游 `nop-dao` 阻断（见 Reactor 证据），过滤 reactor 命令 BUILD SUCCESS（22 模块）且本模块 867/867；lead 已裁定为 reactor 例外 | 本模块 PASS；reactor 完整命令的上游失败按裁定归 `nop-dao` owner |
| 测试包含负例，不只是 happy path | A-DIALECT/A-PACKAGE/A-GENERATED/A-ERRORCODE/A-HYGIENE 的红证明（合成违规失败）；journey 的阻塞/未应用 rollback 负例；既有 `TestPhase4NegativeMatrix`/`TestRecoveryDecisionTable` 等 | PASS（全模块 3 次运行均含） |

**M1 Exit → Evidence Map**（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:209`）

| M1 出口条件 | 既有证据 | WI10 补充 | 结果 |
|---|---|---|---|
| 并发实例不重复执行 | `TestMigrationLockTwoProcess#testConcurrentMigrateExecutesOnce`、`TestMigrationLockConcurrency#testTwoThreadsOnlyOneExecutes`、`TestMigrationLedgerE2E#testE2E4ConcurrentMigrateIsFencedToSingleExecution`、`TestMigrationLedgerStateMachine#testConcurrentMigrateExecutesChangeOnce` | 双进程子集 N=3（每次 9 用例，0 skipped） | PASS |
| 杀进程后可恢复或进入显式 DIRTY | `TestCrashRecoveryTwoProcess`（7 kill points）、`TestRecoveryDecisionTable`、`TestRecoveryExecution` | 双进程子集 N=3（`TestCrashRecoveryTwoProcess` 每次 7/7） | PASS |
| H2 全路径绿 | 832 用例基线 | journey（文件 → 门面 → 数据库/账本）在 3 次全模块运行中均通过 + 全模块 N=3 + 过滤 reactor 运行 | PASS（H2；reactor 例外已裁定，见上） |

**三脚本退出码**

| 脚本 | 命令 | 退出码 |
|---|---|---|
| Checklist | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2672-wi10-evidence-suite.md --strict` | 0 |
| Hollow scan | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` | 0（0 findings） |
| Doc links | `node ai-dev/tools/check-doc-links.mjs --strict` | 0（0 errors / 13 warnings：6 条属 2670、6 条属 nop-code 计划 41、1 条是本计划 Phase 2 文本里的相对路径引用） |

Closure Audit Evidence:

- Reviewer / Agent: `wi10-closure-auditor`（独立子 agent，非实现者）
- Audit Session: subagent `wi10-closure-auditor`
- Evidence:
  - 裁决：**APPROVED-with-corrections**——无行为/代码缺陷；门禁、journey、N=3 均经 live 复核成立；M1 三条判据在模块层达成。
  - 独立重跑 3× 全模块：每次 867/0/0/0（0 skipped）。
  - 双进程子集：9/9 用例 ×3 次全绿。
  - 包边独立重算：37 条 = `FROZEN_EDGES`（精确相等）。
  - 方言名：9 个 `ALLOWED_BY_DESIGN` + 2 条 `DEBT`（owner WI16）。
  - 生成物：36 个 `_gen` Java 文件（32 xdsl + 3 orm-entity + 1 PK builder）。
  - 错误码：86 个 `ErrorCode` / 69 个 `ARG_*` / 3 个内联 argName 字面量（2 个错误码，冻结例外）。
  - 三脚本：`check-plan-checklist --strict` 0、`scan-hollow-implementations` 0、`check-doc-links --strict` 0（0 errors / 13 warnings）。
  - Anti-Hollow：**PASS**（journey 调用链门面 → 引擎 → 执行 → 账本运行时连通；门禁在真实树非空运行且红证明成立；无空方法体/静默跳过/no-op 作为正常实现）。
  - M1 三判据：**达成**（并发不重复执行 / 杀进程后可恢复或显式 DIRTY / H2 全路径绿）。
  - Deferred 诚实性：**PASS**（无 in-scope live defect 或 contract drift 被降级到 deferred/follow-up）。

Follow-up:

- reactor 完整命令的上游 `nop-dao` `TestSqlLogTraceFields` 失败：不属本 WI；lead 已裁定为 reactor 例外，该命令的字面绿由 `nop-dao` owner 修复后达成。
- `ai-dev/logs/2026/12-23.md` 的本计划条目由 coordinator 串行写入（lead 指令）。
- owner docs：`No owner-doc update required`（已裁定）。
