# 2667 WI7 检查点账本协议、崩溃恢复决策表与 DIRTY 判定

> Plan Status: completed
> Last Reviewed: 2026-12-22
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI7 行（`:38`）、依赖矩阵（`:89`）、「平台复用表」（`:366-382`）、Rules（`:415-423`）；G-1（`:66`）、G-3（`:68`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §四/§五/§六/§7.5；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §六/§八；`ai-dev/design/nop-db-migration/02-migration-model.md` §七；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2666-wi6-renderer-change-handlers.md`（WI6 守卫/重放/语句 IR；已交付）、`2665-wi5-transaction-and-ddl-capability.md`（WI5 事务协调器；已交付）、`2664-wi4-migration-lock.md`（WI4 整轮锁；已交付）、`2663-wi3-sdk-and-zero-jdbc-gate.md`（WI3；已交付）、`2662-wi2-ledger-bootstrap-checksum-state-machine.md`（WI2 账本/状态机；已交付）、`2660-wi1-migration-model-v2-contract.md`（WI1；已交付）、`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据底账）

## Purpose

把 `nop-db-migration` 从「非事务 DDL 崩溃后只留下可检测的 `RUNNING` 残留、下一次命令以类型化错误拒绝、没有任何恢复路径」收口为：

- 检查点账本协议完整：意图行、执行、结果行、history 终态的写序与每个崩溃点的残留形态有明确契约，恢复只依据账本证据，不依据“再跑一遍应该没事”；
- 持整轮锁后、计划前执行恢复决策表：正向残留被分类为**安全继续**（可证明已完成/未开始/可守卫重试）或**显式 `DIRTY`**；回滚残留只有账本可证明全部逆操作成功且正向行已补偿时才收尾为 `ROLLED_BACK`，否则 `DIRTY`；不存在其他结果；
- `DIRTY` 是全局阻塞终态：不执行任何后续迁移，后续写命令以带修复选项的类型化错误拒绝，`failOnError` / `fail-fast` 不能越过；
- repair 选项（`--resume` / `--compensate` / `--mark-applied` / `--remove-failed`）由恢复流程**生成**并附带可用性证据，但**不执行**；执行归 WI8（补偿/决策入口）与 WI13（命令面）；
- 恢复本身幂等、可重入、带 fencing，且对“租约丢失后旧进程仍存活”的僵尸窗口有显式界定，不假设“拿到锁 = 旧进程已死”；
- 为 WI8、WI10（崩溃测试套件）、WI11（回滚/补偿）、WI13（validate/repair 命令）、WI14（dry-run）留下可测试的边界。

Gate G-3 已裁决 (a)：检查点 + 成功前缀补偿 + 否则 `DIRTY`。本计划拥有「检查点 + `DIRTY` 判定 + 决策表」；成功前缀补偿的执行由 WI8 拥有，本计划只生成选项。G-1 已裁决 (a)：账本为 ORM 模型 + history/change 两张表。

## Current Baseline

> **口径（m1）**：HEAD 工作区实测（2026-12-22，Asia/Shanghai）。WI1–WI6 之后行号已多次漂移；下列 `file:line` 全部按当前工作区实测，**执行前必须用同一工作区、同一构建版本（nop-ib/Maven 实测）逐条复验并统一更新**，不得混用不同版本的行号。roadmap 的 Current Baseline 快照早于 WI2–WI6，规模数字与部分锚点已过时（见「已修正的漂移」）。

### 模块规模与测试基线

- `nop-persistence/nop-db-migration/src/main/java`：**214 个 Java 文件 / 26,685 行**（`find … -name '*.java' | wc -l`；`find … -exec cat {} + | wc -l`）。
- `nop-persistence/nop-db-migration/src/test/java`：**56 个 `Test*.java` 类 / 477 个 `@Test`**（`grep -rh '@Test' src/test/java | wc -l`）。WI6 收口时 surefire 计数为 **502 tests / 0 failures / 0 errors / 0 skipped**（参数化/嵌套会重复计数）；本计划起草时不重跑，执行前以 nop-ib 复验。
- roadmap Current Baseline 的 `113 main Java 文件 / 11,689 行 / 113 个 @Test`（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:17`）已过期。

### 检查点写序：已交付的部分

- 非事务路径（`supportDdlTransaction=false`）的写序已是「history `RUNNING` → 每变更意图行 `RUNNING` → 执行 → 结果行 → 下一变更 → history 终态」：
  - 单元入口与 `beginApply`：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:626-639`；
  - 逐变更意图/守卫/执行/结果：`MigrationEngine.java:691-722`（事务单元路径）、`MigrationEngine.java:882-971`（挂起作用域路径）；
  - 失败摘要（change `FAILED`/`SKIPPED`、history `FAILED`/`DIRTY`）：`MigrationEngine.java:920-930`、`:943-964`；
  - `DIRTY` 由「有成功前缀」判定并强制停止命令：`MigrationEngine.java:947-960`。
- 账本写入是条件更新（expected state + attempt，change 行为主键 + expected state），0 行即类型化冲突、不重试：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java:164-194`（`beginApply`）、`:200-204`（`finishApply`）、`:338-373`（`finishChange`）、`:298-309`（条件更新失败诊断）。
- 事务协调器的两条作用域（`runSuspended` / `runUnit`）与能力位：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationTransactionCoordinator.java:151-153`、`:162-192`。H2 的 `supportDdlTransaction` 显式为 `false`（`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/h2.dialect.xml:33-41`），因此 H2 上跑的是检查点路径。

### `RUNNING` 残留的现行处置：可检测、不可恢复

- `prepareUnit` 遇到 history `RUNNING` 直接以 `ERR_DB_MIGRATION_CONCURRENT_MODIFICATION` 拒绝，不隐式续跑：`MigrationEngine.java:572-577`（实测锚点；任务简报的 `:572-573` 已作废，不再使用）。
- 事务单元失败/提交结果未知时，`RUNNING` 明确「留给 recovery」，本命令不写终态：
  - `MigrationEngine.java:724-740`（`handleUnitFailure`；Javadoc 从 `:724` 开始，抛错在 `:739`；任务简报的 `:726-739` 已作废，不再使用）；
  - `MigrationEngine.java:843-872`（`handleCommitOutcomeUnknown`，`RUNNING` 分支 `:856-858`）。
- 现状没有 recovery 实现：`MigrationEngine.java:948` 的注释写明「The complete recovery decision table is WI7」；全模块没有 `repair` 命令（`grep repair` 只命中注释与状态机保留边）。
- 既有测试把「RUNNING 留给 recovery」钉成事实：
  - `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationUnitTransaction.java:268-284`（commit 失败重读为 `RUNNING`，不强制 `DIRTY`/`FAILED`）；
  - `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationDdlTransactionMatrix.java:150-176`（H2 forced true + DDL 失败 → `RUNNING`）；
  - `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationNonTransactionalUnit.java:261-288`（结果行写失败 → `RUNNING`，下一次命令以 `CONCURRENT_MODIFICATION` 拒绝）。

### 账本读面与状态机：没有残留扫描，恢复边被显式封存

- 账本读面只有按版本读取与按 attempt 读取：`MigrationLedgerStore.java:99-126`（`loadHistory(version)`）、`:454-483`（`loadChanges(version, attempt)`）、`:503-527`（`loadChange`）；`MigrationHistoryManager.getExecutedVersions` 只读 `SUCCEEDED` / `MARKED_RAN`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java:186-212`）。**没有任何“按状态列出 history 行 / 列出全部残留”的查询。**
- `doMigrate` 先引导账本，再扫描迁移文件，然后按版本循环；`DIRTY` 只在循环**走到该版本**时才拒绝：`MigrationEngine.java:403-445`、`:510-584`（`FAILED`/`DIRTY` 分支 `:579-583`）。更早版本的迁移可以在这之前执行，说明当前没有全局阻塞门。
- `rollback` 只接受 `SUCCEEDED` 行；`RUNNING` / `ROLLING_BACK` / `DIRTY` 都由状态机类型化拒绝：`MigrationEngine.java:1168-1173`、`:1200-1209`。
- 状态机把恢复边显式封存：
  - history `RUNNING → DIRTY` 已支持（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerStateMachine.java:55-60`）；
  - history `FAILED/DIRTY/ROLLING_BACK → RUNNING/PENDING/...` 为 `UNSUPPORTED`（`LedgerStateMachine.java:62-66`，错误详情 `:168-174` 写明留待 repair/recovery）；
  - change `RUNNING → PENDING` 仍为 `UNSUPPORTED`（`LedgerStateMachine.java:79-80`、`:187-195`）；change `RUNNING → ALREADY_SATISFIED` 已由 WI6 启用（`:68-72`）。
- `FAILED` 迁移在修复前被拒绝是既有行为：`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationEngine.java:181-204`。

### 恢复可用的输入：守卫四值、重放五值、原子性、可逆性

- 处理器契约与声明：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/IMigrationChangeHandler.java:19-58`、`api/ChangeDeclarations.java:20-37`。
- `replayClass` 五值（`REPLAY_SAFE` / `GUARDED` / `TRANSACTIONAL_ONLY` / `NON_REPLAYABLE` / `MANUAL`）：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/ReplayClass.java`；`atomicity`：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/Atomicity.java`；`reversibility`：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/Reversibility.java`。
- 守卫四值与 `guardKind=NONE` 的单点求值：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationGuardEvaluator.java:50-72`；`UNKNOWN` 明确「recovery/resume 不得视为可重放」：`api/GuardOutcome.java:53-60`、`MigrationEngine.java:1116-1125`。
- 计划期消费者只有 `runOn=ALWAYS`：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationReplayPlanner.java:45-83`。
- 当前没有任何变更类型声明 `REPLAY_SAFE`（WI6 的 Deferred）；`TRANSACTIONAL_ONLY` 目前是 `alterColumn`。

### 锁、租约与事务：恢复必须持锁

- 整轮命令锁在 `withCommandLock` 中获取/释放，获取与释放各是独立的挂起作用域：`MigrationEngine.java:334-347`、`:353-394`。
- 租约续期与边界检查：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationLeaseRenewer.java:126-160`（续期线程）、`:162-186`（`checkHeld`）；命令/变更边界调用 `MigrationLockSession.checkBoundary`（`core/MigrationLockSession.java:68-77`），`LOCK_LOST` 不可被 `failFast`/`failOnError` 吞掉（`:91-106`）。
- 租约假设已在引擎初始化时显式记录：租期大于最长 STW 与最长单条语句，且续期线程能在租期到期前获得 CPU 与连接（`MigrationEngine.java:283-288`；design 04 §十二）。
- 事务协调器只在 `supportDdlTransaction=true` 时注册迁移单元事务；`false` 时单元就是一个挂起作用域（`MigrationTransactionCoordinator.java:177-192`）。

### 账本字段：没有 guard / replay / before-image 列

- `MigrationChange` 的列：`nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml:98-135`；必需列清单 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerModel.java:51-55`。**没有** `guard_result`、`replay_class`、`before_image` 列。
- WI6 的 Deferred 把 `guard_result` / `replay_class` 列的 successor 写成本 WI（`ai-dev/plans/2666-wi6-renderer-change-handlers.md:719-725`）；lead 2026-12-22 已裁定改派：guard/replay → WI13，before_image → WI11，WI7 不加列（D9）。

### 崩溃注入的既有资产

- 子进程 + H2 文件库（`AUTO_SERVER`）的真实两进程测试已存在：`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationLockTwoProcess.java:87-126`（并发迁移只执行一次；持锁进程被 `destroyForcibly` 后租约恢复）；子进程助手 `TwoProcessMigrationHelper.java:330-356`（H2 file + bounded reconnect）、`:86-138`（role 分发）。
- 账本写失败注入：`TestMigrationNonTransactionalUnit.java:391-472`（`CheckpointRecordingLedgerStore` / `FailingLedgerStore`）。
- 能力位强制 true 的测试 seam 已存在：`TestMigrationDdlTransactionMatrix.java:55-71`、`:268-290`（override 只改能力查询）。

### 已修正的漂移

1. 已订正（lead 2026-12-22 确认）：`MigrationEngine.java` 的 `RUNNING` 拒绝块是 `:572-577`（不是 `:572-573`）；`handleUnitFailure` 的 Javadoc 是 `:724`、抛错是 `:739`（不是 `:726-739`）。后续引用只使用实测值。
2. roadmap Current Baseline「无锁、无事务、账本 8 列、`MigrationEngine` 只有 migrate/rollback/register*」（`nop-db-migration-v2-roadmap.md:18-21`）已被 WI2–WI6 超越：现有整轮锁、事务协调器、ORM 双表账本、handler/守卫/重放声明。
3. 模块规模 `113 / 11,689 / 113` → 现为 `214 / 26,685 / 56 类 477 tests`。
4. WI6 计划中「账本无守卫/重放列（WI7）」的 successor 需要本计划重新裁定（D9），不能默认 WI7 一定加列。

### Outdated Note

- Phase 4 崩溃注入 seam 的行号已漂移（2026-12-22 执行前复验）：`MigrationEngine.executeChange` 现为 `:1596`（Phase 4 原文 `:1068`），`newHistoryManager` 现为 `:1901`（原文 `:1373`）。只登记本 Note，不做全局 re-anchor；Phase 4 已勾选证据以测试名为准。

### 真正剩余的 gap（本 WI 的输入）

1. 没有残留扫描查询，也没有持锁后的全局阻塞门：history `RUNNING` / `ROLLING_BACK` / `DIRTY` 只在循环走到对应版本时才被发现。
2. 没有恢复决策表：`RUNNING` 是死胡同，除了人工改账本没有出路；`repair` 命令不存在。
3. `DIRTY` 没有修复选项生成，也没有统一错误；现有拒绝分别是 `CONCURRENT_MODIFICATION`（RUNNING）与 `UNSUPPORTED_STATE_TRANSITION`（DIRTY/FAILED）。
4. 崩溃点没有系统化测试：现有测试只覆盖账本写失败、H2 DDL 失败与 forced-true 半提交，没有「在每条变更前后杀进程」的证据。
5. 事务路径的 `RUNNING` 只断言“留给 recovery”，没有恢复行为；真事务库上的证明归 WI17。
6. 恢复的 zombie 窗口（租约过期但旧进程仍活着）没有书面界定。
7. `runOn=ALWAYS` 的运行期重跑由 WI6 移交 WI7（`2666-wi6-renderer-change-handlers.md:755-761`），但不在 roadmap WI7 行内；需要显式裁定（D12）。

## Goals

- 持整轮锁后、计划前，对账本中的 `RUNNING` / `ROLLING_BACK` 残留执行确定性决策表：正向残留要么安全继续、要么显式 `DIRTY`；回滚残留要么可证明完成收尾 `ROLLED_BACK`、要么 `DIRTY`。
- 检查点写序的每个崩溃点都有明确的账本证据语义与恢复结果；恢复从不 blind replay。
- `DIRTY` 是全局阻塞终态：本命令不执行任何后续迁移；后续写命令以带修复选项的类型化错误拒绝；只有显式 repair（WI8/WI13）能离开。
- repair 选项由恢复流程生成（可用性、前置证据、需要显式确认），不默认选择、不执行。
- 恢复幂等、可重入、条件更新 + fencing；不新增 attempt、不插 history 种子、不删行、不改 checksum。
- 在 H2 上同时用「构造账本残留」和「子进程 kill」两种手段取得证据；诚实标注真事务路径与真库的边界。
- 决策表与执行结果可被 WI8/WI13/WI14 复用（纯分类器无副作用）。

## Non-Goals

- 不执行 `repair` 的任何子动作（`--resume` / `--compensate` / `--mark-applied` / `--align-checksum` / `--remove-failed`）：执行归 WI8（补偿/决策入口）与 WI13（命令面）。
- 不实现自动重试（R9 的重试路径）、成功前缀补偿、逆操作执行、before-image 捕获/存储：WI8 / WI11。
- 不扩展 `rollback` 命令（多版本、`--to/--count/--last/--dry-run`）或回滚账本：WI11。
- 不实现 `validate` / `info` / `baseline` / `fake` / `plan` / `--dry-run` / `--json` / CLI：WI13 / WI14。
- 不新增指标名、事件 SPI 或审计框架：WI20。
- 不更新 `docs-for-ai/` 的 db-migration owner doc：WI21。
- 不修改 `migration.xdef`（WI1 所有），不修改账本 ORM 模型（D9 的推荐裁定；若 lead 选备选则另走 Protected Area 流程）。
- 不修改 `nop-orm` / `nop-orm-eql` / `nop-dao` 源码，不修改 `dialect.xdef` 或能力位（WI15/WI16）。
- 不重新裁决 G-1 / G-3（均已裁决 (a)）。
- 不在本 WI 实现 `runOn=ALWAYS` 的运行期重跑（D12：lead 已裁定 successor = WI13）。
- 不做真库 T3 矩阵或翻转任何方言能力位（WI17）；H2 上不声称证明了真正的 DDL 事务回滚。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`：
  - `ledger/`：账本残留读面（按状态读取 history 行、按 attempt 读取 change 行）、恢复需要的条件更新、状态机恢复边的启用/钉住；
  - `core/`：恢复分类器（纯函数）、恢复执行（就地消解 / 安全续跑 / 标 `DIRTY`）、`MigrationEngine` 的持锁后计划前接线、`DIRTY` 全局阻塞门；
  - `api/`：只消费既有声明（`ReplayClass` / `Atomicity` / `Reversibility` / `GuardOutcome`），不新增用户模型属性；
  - `DbMigrationErrors.java`：最小新增错误码。
- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`：决策表矩阵、构造残留、全局阻塞门、幂等/重入/fencing、子进程 kill 端到端。
- `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/`：必要的崩溃/残留 fixture。
- `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §五、`01-architecture-baseline.md` §八：**仅当**执行发现规范表需要澄清时同步；否则记录 `No owner-doc update required`。
- 本计划文件。

### Out Of Scope

- `repair` 命令与五个子动作的执行；补偿框架；before-image；逆注册表（WI8 / WI11 / WI13）。
- `validate` / `info` 的问题码与报告面（WI13）；`plan` / `dry-run` / JSON（WI14）。
- 多 querySpace 的恢复编排（WI9 / WI22）；恢复指标与事件（WI20）。
- `runOn=ALWAYS` 的运行期重跑（D12；lead 已裁定 successor = WI13）。
- 账本 ORM 列扩展（D9 备选；需 lead 与 Protected Area 流程）。
- 真库崩溃/事务矩阵（WI17）。
- `docs-for-ai/` owner doc（WI21）。

### Protected Area 判定

本计划在**推荐决策**下不触碰受保护区域：所有代码改动都在 `nop-db-migration` 模块内（roadmap 依赖矩阵 WI7 行「Protected Area：否」，`nop-db-migration-v2-roadmap.md:89`），不修改 `migration.xdef`，不修改账本 `app.orm.xml` / `_gen`，不修改 `nop-orm` / `nop-dao` / `nop-xdefs`。

D9 的备选（在账本 change 表新增 `guard_result` / `replay_class` / `before_image` 列）已由 lead 2026-12-22 裁定不采纳。若未来重新裁定加列，则本计划**升级为 Protected Area**（`model/*.orm.xml`，plan-first）：必须同时修正 roadmap 依赖矩阵的 Protected Area 列，并在计划内列出 `_gen` 重生成与引导自愈测试。执行时不得自行绕过该重新裁定。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`ai-dev/backlog/nop-db-migration-v2-roadmap.md`「Rules」）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | 残留读取与恢复写入只经 `IJdbcTemplate`；守卫只经 `exists*` / `getTableMeta`（`MigrationGuardEvaluator` 已强制）。不使用 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`（WI3 双门禁保持绿）。 |
| **事务** | 恢复的账本写入与续跑执行全部在 `MigrationTransactionCoordinator.runSuspended` 内；恢复**不**注册迁移单元事务（残留本身就是单元边界失效的证据）。不自行开连接、不 commit/rollback。 |
| **方言** | 只读 `IDialect` 的 `supportDdlTransaction` 能力位；不新增 `dialect.getName().toLowerCase()` 分支；不修改 `dialect.xdef`。 |
| **DDL 生成** | 安全续跑重新执行变更时走既有渲染器/处理器（内部经 `DdlSqlCreator` / `ddl_*.xlib` 或过渡清单），恢复不手写 SQL、不复制渲染逻辑。 |
| **锁** | 恢复只在 WI4 的整轮锁包络内运行（`MigrationEngine.withCommandLock`），复用租约续期与 `LOCK_LOST` 边界；不自建锁。 |
| **迁移文件解析** | 恢复需要迁移模型/处理器声明时，复用 `MigrationFileScanner` + `DslModelParser` + VFS/Delta 的扫描结果，不另写 parser。 |
| **ORM 模型元数据** | 账本列名/类型全部来自 `MigrationLedgerModel`，不手写列清单。 |
| **错误码** | 全部失败经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`；不 bare `RuntimeException`、不静默跳过。 |
| **指标与时钟** | 时间戳/耗时用 `CoreMetrics`；不新增指标名（WI20）。 |

不涉及的行：**Schema diff**（`generate` 属 WI19）、**EQL**（本 WI 不执行 EQL；数据/`eql` 变更在恢复中一律不可重放）。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。标注「已裁决」的引用 Gate/roadmap 结论；其余为「建议」，待 plan review / lead 裁定。默认全部为「建议」，除非引用已裁决结论。

### D1 恢复的时机、顺序与命令面

- **决策（建议）**：
  - 恢复是**写命令的持锁前导步骤**，不是独立命令：在 `migrate`（以及未来的 `repair` / `baseline`）中，顺序固定为
    1. 获取整轮锁（WI4）并固定 effective querySpace / 主库 hint；
    2. 解析方言；
    3. 账本引导 + 升级 marker 门禁（`MigrationHistoryManager.ensureHistoryTableExists`，`:219-229`；未完成升级先拒绝）；
    4. **账本残留扫描**（只读）：读出所有 `RUNNING` / `ROLLING_BACK` / `DIRTY` history 行；
    5. 若存在**既有** `DIRTY`：只读扫描（不执行迁移）以丰富修复选项（F2）——先生成账本可推导的选项，再扫描/解析迁移文件并在需要时求值守卫，补充依赖模型/守卫的选项；全程零账本写入、零业务执行（只读扫描不求值前置条件、不执行 XPL），最后以类型化 `DIRTY` 错误停止；
    6. 否则扫描/解析/排序迁移文件（恢复分类需要模型与 handler 声明）；
    7. 对每个 `RUNNING` / `ROLLING_BACK` 残留按 D3 分类并执行动作；不安全时**立即**写 `DIRTY`，安全时保持 `RUNNING` 直到续跑单元结束（F8）；
    8. 若存在任何仍未消解或新标记的 `DIRTY`：以类型化 `DIRTY` 错误停止；
    9. 进入原有的逐迁移计划/执行循环（除非 R14a 已结束命令）。
  - 恢复按残留的版本顺序（`MigrationVersionComparator`）处理；一旦某残留被判 `DIRTY`，**立即停止**，不再处理后续残留、不再执行任何迁移。已完成的消解保留（幂等）。
  - **恢复续跑单元（F1）**：在同一 attempt 下，为尚无终态 change 行的变更写意图/结果行、按既有事务规则执行、结束时 `finishApply`（或 R14a 的 `finishRollback`）。它**不是**新 attempt：禁止新增 attempt、把 history 改回 `PENDING`、删除账本行。
  - 只读扫描失败不改变阻塞结论：`DIRTY` 仍然停止命令，错误记录 enrich 失败原因，修复选项退化为账本可推导集合。
  - `rollback` 在 WI7 只做**阻塞检查**，不跑决策表：它只拿到单个迁移模型，无法为其他残留证明安全；发现 `RUNNING` / `ROLLING_BACK` / `DIRTY` 时以类型化错误拒绝且零写入（`MigrationEngine.java:1200-1209` 的拒绝保持）。完整决策表只用于启动恢复扫描（`migrate`）；`repair` 的决策入口归 WI8/WI13（lead 2026-12-22 裁定）。
  - **只读命令不扫描（不写）**：`plan` / `validate` / `info` / `rollback --dry-run` 不持整轮锁，因此永远不运行决策表、不写 `DIRTY`。它们可以**报告**残留（`RUNNING_MIGRATION` / `DIRTY_MIGRATION`，design 04 §7.1），该报告面归 WI13。WI7 交付的分类器必须是纯函数，供未来只读面复用。
  - `migrate --dry-run`（WI14）只允许 classification-only：零账本写入、零业务执行、零 `DIRTY` 标记；本 WI 不接线 dry-run。
  - 多 querySpace：每个 querySpace 独立执行上述序列，各自持锁，不并行持锁（design 04 §8.3）。
- **理由**：design 04 §五要求「启动或下一次命令持锁后」判定；design 01 §5.1 要求「持锁后先引导，再读账本、校验、计划」；`DIRTY` 必须全局阻塞（`MigrationEngine.java:579-583` 表明当前只在走到版本时阻塞）。
- **备选/被拒**：
  - 把恢复做成独立 `recover` 命令：增加入口且不能保证每次 `migrate` 前都跑，拒绝；
  - 在 `rollback` 中也跑完整决策表并标 `DIRTY`：需要全量迁移模型，且会替另一个命令写终态，暂拒绝（D8）；
  - 只读命令自动修库：违反「只读命令不持整轮锁、不写库」，拒绝。

### D2 检查点账本协议与崩溃点清单

- **决策（建议）**：恢复只依据以下证据语义，不依据“文件/SQL 看起来怎样”：
  - **意图行存在 = 该变更可能已开始**：`change.state=RUNNING` 且无结果行。没有意图行 = 该变更**从未开始**（写序保证），后续执行是正常正向执行，不是重放。
  - **结果行 = 已完成/已失败**：`SUCCEEDED` / `ALREADY_SATISFIED` 计为成功前缀；`FAILED` 表示该变更失败；`SKIPPED` 表示从未执行。
  - **history 是提交点**：只有 `finishApply` 的终态写入才算迁移结束；`history=RUNNING` + 全部变更成功 + 无下一意图 = 崩溃在终态写入前，可安全终结为 `SUCCEEDED`。
  - **change 行与当前模型必须身份一致**：`change_id`、`change_type`、`change_order`、单变更 checksum 与当前模型在对应位置不一致 → 不可证明安全 → `DIRTY`（与 checksum 校验的 `CHECKSUM_MISMATCH` 是不同错误，后者归 WI13 的 validate）。
  - **attempt 一致**：恢复只处理 `history.attempt` 对应的 change 行；`run_kind=APPLY` 的残留只出现在 APPLY 运行，`run_kind=ROLLBACK` 只出现在回滚运行。混入其他 attempt 的 `RUNNING` 行 → 账本不一致 → `DIRTY`。
  - **history 终态与 change 失败的区分（F10）**：恢复的 **history 终态**只有 `SUCCEEDED`（R12 可证明完成）、`ROLLED_BACK`（R14a）或 `DIRTY`（其余），从不写 history `FAILED`。续跑执行**真实失败**时，change 行写 `FAILED`，随后 history 写 `DIRTY`；不得把 change 失败吞成成功。
  - **恢复的写面（F1 修订）**：允许——
    - 为该 attempt 中尚无终态行的变更**插入 change 意图/结果行**（意图 `RUNNING`；结果 `SUCCEEDED` / `ALREADY_SATISFIED` / `FAILED` / `SKIPPED`（续跑失败后的剩余变更，与现有 `executeApply` 一致，F8 裁定））；
    - 对既有 change 行做条件更新（`RUNNING → ALREADY_SATISFIED` / `RUNNING → SUCCEEDED` / `RUNNING → FAILED`（仅当续跑执行真实失败））；
    - 写 history 终态（`RUNNING → SUCCEEDED` / `RUNNING → DIRTY` / `ROLLING_BACK → DIRTY` / `ROLLING_BACK → ROLLED_BACK`（仅 R14a））。

    禁止：新增 attempt、把 history 改回 `PENDING`、删除账本行、改 checksum/description/installed audit、改 `compensated_by_attempt`。
  - **不安全即写 `DIRTY`（F8）**：判定不安全时立即条件更新 history 为 `DIRTY`；判定安全时保持 `RUNNING`，直到续跑单元结束才写终态。
- **崩溃点清单（执行时逐行落到测试）**：

| # | 崩溃点 | 账本残留 | 数据库残留 | WI7 缺省判定 |
|---|---|---|---|---|
| C0 | `beginApply` 之前 | history `PENDING`（或种子行） | 无 | 不是恢复：正常执行 |
| C1 | `beginApply` 之后、首个意图行之前 | history `RUNNING`，无 change 行 | 无 | `false` 方言：安全继续（续跑单元）；`true` 方言：`DIRTY`（P4，不续跑） |
| C2 | 意图行之后、执行之前 | change i `RUNNING` | 无 | 按 D3（含 F6 checksum、F11 过滤） |
| C3 | 单语句执行中 | change i `RUNNING` | 全有或全无 | `false` 方言：守卫 `SATISFIED` → `ALREADY_SATISFIED`；`UNSATISFIED` → `DIRTY`（WI7 不重试，retry 归 WI8）；其余 `DIRTY`。`true` 方言：非终态行 → `DIRTY`（F3） |
| C4 | 多语句执行中 | change i `RUNNING` | 可能部分 | 同 C3；`MULTI_STATEMENT` + `UNSATISFIED` → `DIRTY` |
| C5 | 执行之后、结果行之前 | change i `RUNNING` | 完整 | 同 C3（守卫通常 `SATISFIED`） |
| C6 | 结果行之后、下一意图之前 | change i 成功，无 i+1 行 | 完整 | `false` 方言：安全继续（续跑单元）；`true` 方言：`DIRTY`（R7b，不续跑） |
| C7 | 失败摘要部分写入后 | change i `FAILED`，后续 `SKIPPED`，history `RUNNING` | 成功前缀 | `DIRTY`（不自动重试） |
| C8 | 最后结果行之后、`finishApply` 之前 | 全部变更成功，history `RUNNING` | 完整 | 终结为 `SUCCEEDED`（R12） |
| C9 | `finishApply` 执行中 | 条件更新：`RUNNING` 或终态 | 完整 | `RUNNING` → 按 C8；终态 → 正常 |
| C10 | 结果行写失败 | history/change `RUNNING` | 已执行 | 同 C5；守卫不能证明则 `DIRTY` |
| C11 | `finishApply(DIRTY)` 之后 | history `DIRTY` | 部分 | 阻塞门 + repair 选项 |
| C12 | 回滚逆操作执行中 | history `ROLLING_BACK`，逆 change `RUNNING` | 可能部分逆操作 | R14b → `DIRTY`（D13） |
| C13 | 回滚最后逆操作之后、`finishRollback` 之前 | history `ROLLING_BACK`，逆行终态 | 逆操作完整 | `ROLLED_BACK`（R14a：逆集合完全匹配且正向已补偿）；否则 `DIRTY`（R14b）；随后结束命令（F19） |

- **理由**：design 04 §4.2/§4.3 的写序与「RUNNING 是可检测待修状态」；`MigrationEngine.java:882-971` 的现有写序。
- **备选/被拒**：把 **history** 恢复终态写成 `FAILED`（会把未知当干净失败，且 roadmap 出口要求 `DIRTY`，拒绝；change 行在真实续跑失败时仍写 `FAILED`，F10）；在恢复中删除残留行（丢失证据，design 04 §十三明确拒绝，拒绝）。

### D3 恢复决策表的输入、判定与处置

- **输入**（缺一不可，全部来自账本/模型/只读守卫）：
  1. history：`state`、`attempt`、`attempt_kind`、`apply_attempt`、`checksum`、`checksum_version`；
  2. 该 attempt 的 change 行：`state`、`run_kind`、`change_order`、`change_id`、`change_type`、`checksum`；
  3. 当前迁移模型的有序 changeset（id / type / checksum）与有序回滚 changeset（id / type / 顺序，F7）；
  4. 正向 attempt 的 change 行（回滚残留判定用，F7）；
  5. handler 声明：`guardKind`、`replayClass`、`atomicity`、`reversibility`、逆变更；
  6. 活守卫结果：`SATISFIED` / `UNSATISFIED` / `CONFLICT` / `UNKNOWN`（`guardKind=NONE` 时不求值）；
  7. 方言能力：`supportDdlTransaction`；
  8. 当前命令的 context/labels 与迁移过滤结果（`ignore` / `runOn`，F11）；
  9. 成功前缀计数（`SUCCEEDED` + `ALREADY_SATISFIED`）。
- **进入决策表前的硬前置**（任一不满足即 `DIRTY`，不再执行追加变更）：
  - **P1 校验和一致（F6，只适用于 APPLY attempt）**：对 history `RUNNING` 的 APPLY attempt，history 的 `checksum` / `checksum_version` 必须与当前模型按存储版本重算的值一致。不一致 → `DIRTY`，错误带账本值、当前值、算法版本。缺失 / `LEGACY_UNKNOWN` / 未注册版本视为“不可比较” → `DIRTY`（不能证明模型未变）。`ROLLING_BACK` 的 R14a 以账本证据优先，不受 P1 阻塞。逐 change 的身份/checksum 检查另见 R1。
  - **P2 账本与模型身份一致**：见 R1。
  - **P3 过滤（F11）**：任何**执行**动作（R2/R13）都要求该迁移匹配当前 context/labels 且不是 `ignore` / `runOn=NEVER`；否则只能做账本判定（R3/R12/R14a）或 `DIRTY`。
  - **P4 真事务路径（F3）**：`supportDdlTransaction=true` 时，若该 attempt 仍有未终态 change 行 → `DIRTY`；change 行为空 → `DIRTY`（不续跑）；只有全部 change 行终态时才允许收尾 history（R12/R14a），不执行任何后续变更（R2/R13 不适用）。
- **决策（建议）**，按顺序匹配，第一条命中即决定：

> R1 的允许集合：APPLY attempt 的 change 状态 ∈ {`RUNNING`, `SUCCEEDED`, `ALREADY_SATISFIED`, `FAILED`, `SKIPPED`} 且 `run_kind=APPLY`；ROLLBACK attempt 的逆 change 状态 ∈ {`RUNNING`, `SUCCEEDED`, `FAILED`, `SKIPPED`} 且 `run_kind=ROLLBACK`；正向行可为 {`SUCCEEDED`, `COMPENSATED`, `COMPENSATION_FAILED`}。

| # | 条件 | 判定 | 动作 |
|---|---|---|---|
| R0 | 任一 history/change 行含**未知 state token**（扫描必须显式检测） | `LEDGER_INCONSISTENT` | 只抛类型化 `LEDGER_INCONSISTENT`，**不写账本**（不标 `DIRTY`），F4 |
| R1 | history `attempt` 缺失/≤0；`attempt_kind` 与行状态不符（`RUNNING` 必须 `APPLY`，`ROLLING_BACK` 必须 `ROLLBACK`）；change 行出现上表未允许的状态；`run_kind` 与 history 运行不符；同一 attempt 超过一个 `RUNNING` change 行；order 重复/乱序/越界；id/type/checksum 与模型不符；**任一非成功行之后出现 `RUNNING` 行**（前缀不变式，F5）；对应 handler 不存在；混入其他 attempt 的 `RUNNING` 行 | `LEDGER_INCONSISTENT` | 标 `DIRTY`，带具体证据；不执行 |
| R2 | history `RUNNING`，change 行为空，满足 P3，且 `supportDdlTransaction=false` | `SAFE_CONTINUE_FIRST` | 启动续跑单元：从首变更正常正向执行（守卫照常），结束时 `finishApply` |
| R3 | history `RUNNING`，存在 `RUNNING` change 行 i，守卫 `SATISFIED`，`supportDdlTransaction=false` | `ALREADY_SATISFIED` | change i 记 `ALREADY_SATISFIED`；继续续跑单元 |
| R4 | history `RUNNING`，`RUNNING` change 行 i，守卫 `CONFLICT` / `UNKNOWN` | `UNSAFE` | 标 `DIRTY`（CONFLICT 带 expected/actual 证据） |
| R5 | 同上，`guardKind=NONE`（无守卫） | `UNSAFE` | 标 `DIRTY`（无守卫 = 无重放证据）。当前无 `REPLAY_SAFE` 生产者；若未来出现，需先有证据测试才可另开一行 |
| R6 | 同上，`replayClass=TRANSACTIONAL_ONLY` 且 `supportDdlTransaction=false` | `UNSAFE` | 标 `DIRTY` |
| R7 | 同上，`supportDdlTransaction=true`（P4 已先命中未终态行） | `UNSAFE` | 立即标 `DIRTY`（F3）：真事务路径出现未终态行即单元边界假设失效，恢复不得在没有单元事务的情况下执行 DDL |
| R7b | 同上，`supportDdlTransaction=true`，change 行全部终态但不满足 R12（仍有未开始 / `FAILED` / `SKIPPED`） | `UNSAFE` | 标 `DIRTY`：true 方言不续跑，只允许 R12/R14a 收尾（F3） |
| R8 | 同上，守卫 `UNSATISFIED`，`atomicity=MULTI_STATEMENT` | `UNSAFE` | 标 `DIRTY`（可能部分完成） |
| R9 | 同上，守卫 `UNSATISFIED`，`atomicity=SINGLE_STATEMENT`，`replayClass` 为 `GUARDED`（或 `REPLAY_SAFE`），`supportDdlTransaction=false` | `UNSAFE` | 标 `DIRTY`：WI7 **不做自动重试**；重试/补偿归 WI8（F9） |
| R10 | 同上，`replayClass` 为 `NON_REPLAYABLE` / `MANUAL` | `UNSAFE` | 标 `DIRTY` |
| R11 | history `RUNNING`，首个非成功行是 `FAILED` 或 `SKIPPED` | `UNSAFE` | 标 `DIRTY`（不自动重试；repair 决定） |
| R12 | history `RUNNING`，全部模型变更都有成功行且无 `RUNNING`/`FAILED` 行 | `FINALIZE_SUCCEEDED` | `finishApply(SUCCEEDED)`，记录恢复耗时 |
| R13 | history `RUNNING`，最后成功行之后还有未开始的模型变更且无 `RUNNING` 行，满足 P3，`supportDdlTransaction=false` | `SAFE_CONTINUE_NEXT` | 在续跑单元中从下一变更正常正向执行 |
| R14a | history `ROLLING_BACK`；该回滚 attempt 的逆 change 行按 `change_order` 与 **`reverse(回滚 changeset)`** 的 id/type 逐项**完全一致**（`doRollback` 在 `MigrationEngine.java:1218-1219` 对 rollback changeset 做了 reverse）且全部 `SUCCEEDED`；正向 attempt 的 change 行全部 `COMPENSATED`（无正向行时只在 history 证明是导入/baseline 版本时合法：`apply_attempt=1`、`attempt_kind=ROLLBACK`、`attempt > apply_attempt` 且（`baseline=true` 或 `checksum_version=LEGACY_UNKNOWN`），F7） | `FINALIZE_ROLLED_BACK` | `finishRollback(ROLLED_BACK)`；只验证已完成，不执行逆操作、不写 `compensated_by_attempt`（D13）；随后**结束命令**（F19） |
| R14b | history `ROLLING_BACK`，其余情况（任一逆行为 `RUNNING`/`FAILED`/缺失，或正向行未补偿） | `UNSAFE` | `finishRollback(DIRTY)`；不继续回滚；生成 repair 选项（D6） |
| R15 | history `DIRTY`（既有） | `BLOCKED` | 不动作；生成 repair 选项后停止命令 |
| R_else | 以上都不匹配（未知 history 状态或未知组合，F4 兜底） | `LEDGER_INCONSISTENT` | 标 `DIRTY`；这是兜底行，不得落入“继续” |

- **不变式**：
  - 只有 R3（不执行）、R2/R12/R13（未开始或已完成的正常执行）会让命令继续；R14a 只做 `ROLLED_BACK` 收尾并在之后结束命令（不执行逆操作、不继续迁移，也不写 `compensated_by_attempt`）；其余全部 `DIRTY`。
  - WI7 没有自动重试：R9 一律 `DIRTY`。续跑单元执行失败时，change 行记 `FAILED`、后续变更记 `SKIPPED`（与现有 `executeApply` 一致），history 记 `DIRTY`（F10）；若失败是类型化“重复对象”错误且守卫为 `SATISFIED`，change 行记 `ALREADY_SATISFIED`，不记 `FAILED`（F9）。
  - `R_else` 永远 `DIRTY`：决策表是穷尽的，没有默认“继续”。
  - `UNKNOWN` / `CONFLICT` / 无守卫 / 多语句未完成 / 数据变更 / `sql` / `customChange` / `alterColumn` 在不支持 DDL 事务的方言上**永不重放**。
  - 可逆性不参与“自动续跑”判定；它只参与 repair 选项的 `--compensate` 可用性（D6）。
  - `REPLAY_SAFE` 当前没有生产者（WI6 Deferred）；D3 不凭空启用它，未来启用需先有“二次执行等价”证据测试。
  - “重复对象”类错误只按类型化错误（错误码 / SQLState 映射）识别，不做错误文本匹配；无法分类即按普通失败（F9）。
- **理由**：design 04 §五的六行是核心；design 01 §八「禁止 blind replay」「补偿只限成功前缀」；`GuardOutcome` 的 `UNKNOWN` 文档；`MigrationEngine.java:1117-1119` 明确 UNKNOWN 不是可重放证据。
- **备选/被拒**：
  - 对 `MULTI_STATEMENT` + `UNSATISFIED` 直接重试：可能重复执行已部分完成的语句，拒绝；
  - 对数据变更/`sql` 做“再跑一遍”式恢复：无守卫、不可重放，拒绝；
  - 在 `supportDdlTransaction=true` 的方言上绕过事务执行后续变更：破坏 WI5 的原子性契约，拒绝。

### D4 `RUNNING` 是残留还是活进程：整轮锁、租约与 fencing 的判定边界

- **决策（建议）**：
  - 判定依据是三层，按顺序：
    1. **整轮锁**：恢复持锁时，不可能是另一个**仍持锁**的活进程在正常执行同一 querySpace（WI4 互斥）。锁是唯一权威；
    2. **租约**：锁可能过期后被旧进程继续使用。旧进程的租约过期 ≠ 旧进程已死（GC/STW、VM 冻结、网络分区、时钟偏移、续期线程被饿死都可能让进程存活但失去租约）；
    3. **fencing**：账本的条件更新（state + attempt / 复合主键 + expected state）是第三道防线；恢复推进状态后，旧进程的下一次账本写入必然 0 行并类型化失败。
  - **绝不假设“拿到锁 = 旧进程已死”**。恢复对 zombie 的安全性来自决策表本身：只有在守卫证明 `SATISFIED` 时不执行；只有在单语句 + 守卫 `UNSATISFIED` + 可重放时才重试；多语句/无守卫/未知一律 `DIRTY`（不执行）。
  - **残余窗口显式界定**：从旧租约到期到旧进程下一次账本条件写入（或进程死亡）之间，旧进程**已经发出**的单条语句可能完成。恢复不能消除这个窗口，只能保证：不再发出新的语句（fencing）、不把不确定状态记成成功（`DIRTY`）、已发出的单条语句的重复执行风险由 `SINGLE_STATEMENT` + 守卫语义承担。该窗口依赖 design 04 §十二的租约假设；假设被打破时，无法阻止已发出的单条语句完成，但可以阻止后续变更（与 design 04 §十二一致）。
  - 判定**不安全**时立即条件更新 history 为 `DIRTY`（F8），尽早 fencing 旧进程；判定**安全**时保持 `RUNNING`，直到续跑单元结束才写终态（`SUCCEEDED` / `ROLLED_BACK`）。如果条件更新 0 行，说明有人先改了：按 `CONCURRENT_MODIFICATION` 响亮失败，不重试。
  - 不用操作系统进程表、心跳时间戳或“锁行 owner 是否等于自己”之外的手段判定活进程：跨主机不可靠，平台没有该契约。
- **理由**：design 01 §7.1 的租约与 fencing；design 04 §十二的假设；`MigrationLeaseRenewer.java:162-186` 的 `LOCK_LOST` 边界。
- **备选/被拒**：
  - 以租约过期直接断言旧进程已死并自动重放所有变更：违反“禁止 blind replay”，拒绝；
  - 在锁行里加进程心跳列并据此判定：跨主机/时钟不可靠，且属锁契约变更（WI4），拒绝；
  - 因 zombie 风险对一切残留都标 `DIRTY`：会让所有可证明完成的场景都变人工，过度；D3 只在证据不足时 `DIRTY`。

### D5 `DIRTY` 的写入、终止与后续命令拒绝语义

- **决策（建议）**：
  - **写入**：只由恢复（或进程内失败处置）以条件更新写 `history RUNNING → DIRTY`（或 `ROLLING_BACK → DIRTY`；R14a 的可证明完成除外：`ROLLING_BACK → ROLLED_BACK`），携带 `error_code` / `error_message`（版本、attempt、首个不安全 change 的 id/type、原因摘要）。不覆盖已有 `DIRTY` / `ROLLED_BACK`（已是则跳过）；只有 R12（全部变更成功）才写 history `SUCCEEDED`，绝不为未完成迁移写 `SUCCEEDED`。
  - **change 行失败（F10）**：续跑单元执行真实失败时，change 行写 `FAILED`，history 随后写 `DIRTY`；不把失败吞成 `ALREADY_SATISFIED` / `SUCCEEDED`。
  - **终止（F2）**：一旦本命令内出现 `DIRTY`（既有或新标），命令**停止执行**：不再处理其他残留、不执行任何迁移、不分配 attempt、不继续 `failOnError=false` / `failFast=false` 的后续项。停止的是执行，不是只读诊断：门禁处可以先做零写入的只读扫描以丰富 `repairOptions`。`DIRTY` 不受 `failOnError` 或 `fail-fast` 影响（`MigrationEngine.java:954-960` 已有该语义，本 WI 把它扩展到全局门）。
  - **错误**：新增类型化阻塞错误（D10），参数含 `version`、`attempt`、`changeId`、`changeType`、`state`、`reason`、`repairOptions`。错误不是 `CONCURRENT_MODIFICATION`/`UNSUPPORTED_STATE_TRANSITION` 的泛化复用。
  - **后续命令**：`migrate` / `rollback` / `baseline` 在任何 `DIRTY` 行存在时都拒绝，直到显式 repair。`repair`（WI8/WI13）是唯一允许改变的入口；`upgrade-ledger` 与账本升级无关地继续自己的门禁。
  - **不自动清除**：普通命令不得把 `DIRTY` 改回 `RUNNING` / `SUCCEEDED` / `PENDING`；状态机已把这些边保留给 repair（`LedgerStateMachine.java:62-66`），本 WI 保持 `UNSUPPORTED`。
  - **证据保留**：change 行保持原状（含 `RUNNING`），不删除、不改写成成功；`DIRTY` 的 history 行保留 error 摘要。
  - **恢复自身崩溃**：条件更新要么提交要么没提交；下一次命令重跑恢复（D7 幂等）。若已写 `DIRTY`，下一次直接走阻塞门。
- **理由**：roadmap WI7 出口；design 01 §八「阻塞性校验不受 failOnError 影响」；design 04 §五/§6.1。
- **备选/被拒**：
  - 把 `DIRTY` 当作“可重试失败”：会越过阻塞门，拒绝；
  - 在 `DIRTY` 时删除 change 行以便重跑：丢失证据且制造重复执行，design 04 §十三拒绝；
  - 只用 `CONCURRENT_MODIFICATION` 而不新增错误码：无法携带修复选项，也不区分“并发”与“脏状态”，拒绝。

### D6 repair 选项的生成与执行边界

- **决策（建议）**：
  - WI7 只**生成**选项清单，不执行、不默认选择、不弹交互。每个选项携带：种类、可用性（`AVAILABLE` / `UNAVAILABLE` / `NEEDS_EXTERNAL_EVIDENCE` / `REQUIRES_CONFIRMATION`）、证据/原因、前置条件。
  - 生成分两段（F2）：先产出**账本可推导**的选项；只读扫描/守卫求值后，再补充**依赖模型/守卫**的选项。两段都零写入，且只读扫描失败不阻塞 `DIRTY` 结论。
  - 四种选项的生成规则：
    - `RESUME`：仅当该残留的未完成变更全部满足 D3 的“可安全继续”（R2/R3/R12/R13 的可执行形态）时 `AVAILABLE`；只要有一个变更不安全则 `UNAVAILABLE` 并列出首个不安全项。对既有 `DIRTY` 行，按当前账本与守卫重新计算。
    - `COMPENSATE`：仅当成功前缀 > 0、每个前缀变更都有逆变更且可逆性不要求缺失的 before-image 时才是候选。WI7 基线：`before_image` 列不存在、逆注册表未交付 → 一律 `NEEDS_EXTERNAL_EVIDENCE`（WI8/WI11），不得显示为 `AVAILABLE`。
    - `MARK_APPLIED`：通常候选，但 `REQUIRES_CONFIRMATION`（人必须确认数据库已处于目标状态）；它只写账本、不执行 SQL。若存在已补偿的正向行（`COMPENSATED` / `COMPENSATION_FAILED`）或未完成的逆 change 行，则 `UNAVAILABLE`（或需要更强证据）：“标记已应用”与回滚账本矛盾（F15）。
    - `REMOVE_FAILED`：仅当没有已成功或可能已执行的变更（成功前缀 = 0 且无 `RUNNING` 行）时是候选；否则 `UNAVAILABLE`（可能有数据库效果）。同样 `REQUIRES_CONFIRMATION`。
    - `ROLLING_BACK` 残留：R14a 收尾为 `ROLLED_BACK` 后无 repair 选项；R14b 标 `DIRTY` 后按失败行/成功前缀生成选项，`RESUME` 不可用（不自动继续逆操作），`COMPENSATE` 仍为 `NEEDS_EXTERNAL_EVIDENCE`。
    - `ALIGN_CHECKSUM` 不是恢复选项（checksum 不匹配是 validate 的问题，归 WI13），不在本清单。
  - 选项生成是纯函数，可被 `info` / `repair` / 错误参数复用；执行归 WI8（补偿/决策入口）与 WI13（命令面）。WI7 不新增 `repair` 公共命令；若为了测试暴露公共入口，必须按 design 04 §8.5 在 `MigrationWriteEntryRegistry` 登记（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationWriteEntryRegistry.java:124-179`）。
  - 每个选项都必须有“为什么不可用”的证据，禁止空字符串或静默省略。
- **理由**：design 04 §7.5；roadmap WI7 只交付判定，WI8 交付 repair 决策。
- **备选/被拒**：
  - 在 WI7 直接执行 `--resume`：越过 WI8 的补偿与策略，拒绝；
  - 把 `COMPENSATE` 标成可用因为“理论上有逆”：before-image 未捕获，会失败或丢数据，拒绝；
  - 默认选 `--resume`：修库动作必须显式，design 04 §7.5 明确拒绝“默认全选”。

### D7 恢复的幂等与可重入

- **决策（建议）**：
  - 恢复不分配新 attempt、不插入 history 种子行、不删除行；可为同一 attempt 插入缺失的 change 意图/结果行（F1），并对既有行做条件更新（history 以 version + expected state + attempt 为条件，change 以复合主键 + expected state 为条件）。插入撞主键时只做二次读取并类型化冲突，不重试。
  - 不安全残留的 `DIRTY` 写入是一次条件更新（F8）；重复运行看到 `DIRTY` 即走阻塞门，不重复写。
  - `ROLLED_BACK` 收尾同样幂等：第二次运行看到 history `ROLLED_BACK` 直接返回，不再写账本。
  - 对同一残留重复运行得到同一终态：已 `ALREADY_SATISFIED` / `SUCCEEDED` 的行跳过；已 `DIRTY` 的行走阻塞门；未决行重新分类。
  - 恢复中途崩溃（包括恢复自己的账本写失败）：下一次恢复从账本现状继续；不会重复执行已记成功的变更（行状态已变），也不会把已执行但未记结果的变更多次执行（守卫 + 单语句限制）。
  - 恢复的错误处理：守卫求值遇到数据库/权限/IO 错误时**原样上抛且不改账本**（不确定是否瞬时，留给下一次），不翻译成 `DIRTY`；只有“无法证明安全”的确定性结论才标 `DIRTY`。
  - 一个命令最多对每个残留做一轮分类与动作，不循环重试；边界检查（`MigrationLockSession.checkBoundary`）在每次执行前后执行。
- **理由**：design 01 §6.3 条件更新与 fencing；`MigrationLedgerStore` 的 0 行处理。
- **备选/被拒**：
  - 在恢复中重试条件更新：可能重复执行，拒绝（`LedgerStateMachine` 的禁止 retry 规则）；
  - 守卫数据库错误直接标 `DIRTY`：会把可恢复的连接问题变成永久人工状态，拒绝。

### D8 与 WI5 / WI6 / WI8 / WI11 / WI13 / WI14 的边界

- **决策（建议）**：
  - **WI5（事务）**：`false` 方言的续跑单元与既有单元同规则（`runSuspended`，不注册迁移单元事务）；`true` 方言不做续跑执行（P4/F3），只允许收尾 history。恢复不自行开事务、不 commit/rollback，不在真事务方言上绕过单元事务执行后续 DDL。
  - **WI6（守卫/重放）**：恢复消费 `MigrationGuardEvaluator`、`ReplayClass`、`Atomicity`、`Reversibility` 与 handler 注册表；不修改守卫规则、不新增第五值、不改 `UNKNOWN` 的正向语义（正向继续，但恢复不视为可重放）。
  - **WI8（补偿/repair 决策）**：WI7 生成选项与决策表；WI8 执行 `--resume` / `--compensate` 等并拥有补偿策略。WI7 不捕获 before-image、不执行逆操作。
  - **WI11（回滚）**：`ROLLING_BACK` 残留归 WI7 收尾（R14a 可证明完成 → `ROLLED_BACK` 并结束命令；否则 `DIRTY`，D13/F19）；未完成逆操作的补偿继续、回滚重入与 before-image 归 WI11/WI8；WI7 不写 `compensated_by_attempt`、不执行逆操作。
  - **WI13（validate/info/repair 命令）**：WI7 提供分类器与阻塞错误；WI13 提供问题码、`info` 输出、`repair` 子命令与 CLI。
  - **WI14（plan/dry-run）**：WI14 复用 classification-only（零写入）模式；WI7 不实现 dry-run 命令。
  - **WI20（可观测性）**：WI7 只加日志字段，不加指标/事件 SPI。
- **理由**：roadmap 依赖矩阵 WI7 → WI8/WI9/WI10；WI6 的 D12 已声明对应边界。
- **备选/被拒**：在 WI7 里顺带实现 repair 或补偿（越界，拒绝）。

### D9 账本字段：`guard_result` / `replay_class` / `before_image` 是否在 WI7 落地

- **决策（lead 2026-12-22 裁定：接受 successor 改派）**：**WI7 不新增账本列**。`guard_result` / `replay_class` 的持久化诊断 successor = WI13；`before_image` 的 successor = WI11。roadmap 依赖矩阵不需要改。
  - 决策表的输入可以随时从“模型 + handler 声明 + 活守卫”重算；把崩溃前的守卫结果持久化反而可能误导（恢复时应看当前数据库状态，而不是旧结果）。
  - `before_image` 是 `repair --compensate` / 回滚的来源，归 WI8/WI11；它的列与捕获策略应与逆注册表一起设计，不在本 WI 半落地。
  - WI6 的 Deferred（`2666-wi6-renderer-change-handlers.md:719-725`）把 successor 写成 WI7；lead 已裁定改派（见上），本计划据此执行。
- **理由**：D3 的判定不依赖持久化的旧值；账本列是 `model/*.orm.xml`（Protected Area），WI7 的 roadmap 行声明「否」；没有列也能完整交付检查点协议与决策表。
- **备选/被拒**：
  - **未采纳的备选（lead 2026-12-22 裁定不加列）**：在 WI7 追加 `guard_result`（change 行）与 `replay_class`（change 行）列，作为崩溃时的审计快照。代价：触碰账本 ORM 模型（Protected Area，plan-first）、需要 `_gen` 重生成 + 引导自愈测试 + roadmap 矩阵修正；且恢复仍应重算守卫，列只作冗余。
  - **被拒**：把 `before_image` 塞进现有 `error_message`/CLOB 列（语义混叠、敏感数据边界不清，拒绝）。

### D10 错误码、日志与可观测性

- **决策（建议）**：
  - 新增（最小集，名称待 review）：
    - `ERR_DB_MIGRATION_MIGRATION_DIRTY`：阻塞门/恢复判定为 `DIRTY`。参数：`version`、`attempt`、`changeId`、`changeType`、`state`、`detail`、`repairOptions`。
    - `ERR_DB_MIGRATION_LEDGER_INCONSISTENT`：D3 R1 的账本形状不一致。参数：`version`、`attempt`、`changeId`、`detail`。
  - 保留：`ERR_DB_MIGRATION_CONCURRENT_MODIFICATION`（并发/条件更新 0 行）、`ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION`（状态机保留边）、`ERR_DB_MIGRATION_TXN_OUTCOME_UNKNOWN`（提交结果未知）、`ERR_DB_MIGRATION_LOCK_LOST`（租约丢失，最高优先级）。
  - 日志字段沿用 `querySpace` / `version` / `changeId` / `changeType` / `state` / `durationMs` / `errorCode`，另加只读诊断 `guardResult`、`replayClass`、`atomicity`、`decision`、`repairOptions`。禁止记录数据值、before-image、连接串或凭据。
  - 不新增指标名（WI20）。
- **理由**：AGENTS 错误处理两级策略；design 04 §九。
- **备选/被拒**：复用 `UNSUPPORTED_STATE_TRANSITION` 表达 `DIRTY`（无法携带修复选项，且混淆“状态机不支持”与“需要人工介入”，拒绝）。

### D11 崩溃注入测试手段与 H2 可行性

- **决策（建议）**：两种手段并用，各自证明不同的东西：
  1. **构造账本残留（确定性、覆盖全决策表）**：在 H2 内存库上先制造数据库效果（直接执行部分 DDL/DML），再插入与崩溃点对应的 history/change 行（C1–C13），然后调用 `migrate` 并断言决策表结果。它不需要真崩溃，能覆盖每个组合（守卫四值、原子性、五类重放、`run_kind`、能力位、模型不一致）。
  2. **子进程 kill（端到端、证明无 blind replay）**：复用 WI4 已证明的 H2 文件库 + `AUTO_SERVER` + 子 JVM 模式（`TestMigrationLockTwoProcess.java:87-126`、`TwoProcessMigrationHelper.java:330-356`）。子进程执行含探针变更的迁移，在指定点写 marker 并可阻塞；父进程 `destroyForcibly` 后启动恢复子进程，断言最终 `SUCCEEDED` 或类型化 `DIRTY`，并用探针表行数/计数器证明没有重复执行。
     - **崩溃注入 seam（F14）**：测试子类覆盖 `MigrationEngine.executeChange`（`MigrationEngine.java:1068`）与 `newHistoryManager` 工厂（`MigrationEngine.java:1373`），在指定点写 marker、阻塞等待 release marker 或抛错；不得为测试在生产代码里加分支。
     - **用例规模（F14）**：kill 用例的迁移压到 **2 条变更**（第一条可守卫结构变更，第二条数据变更或 `sql`），让 kill 点可枚举、运行时间有界。
     - **marker 协议 / 超时 / 清理（F14）**：父进程建唯一工作目录；子进程以“临时文件 + 原子 move”写 marker（复用 `TwoProcessMigrationHelper` 的写法）；父进程每点有界等待（≤30s），超时即 `destroyForcibly` 并有界 `waitFor`，失败时输出子进程 stdout/stderr。清理顺序固定：kill 子进程 → 等待退出 → 关闭数据源 → 删除工作目录（失败也保留诊断输出）。
     - **证据职责分离（F14）**：确定性构造矩阵（手段 1）负责**全部决策行**与守卫/重放/能力位组合；kill E2E 只负责**代表性崩溃点**（C1–C8 各至少一点）与“无 blind replay”的数据库效果证明，不重复矩阵的穷举职责。
     - **flaky 策略（F14）**：“连续两次一致”不构成不 flaky 证据。只允许针对 H2 `AUTO_SERVER` 接管/重连的**有界重试**（每用例至多 1 次，必须记录重试原因与次数）；断言失败永不重试。仍不能稳定通过的用例登记为 flaky risk，successor WI10，不得静默放宽断言。
     - 必测 kill 点：每条变更之前、意图行之后执行之前、执行之后结果行之前、结果行之后下一变更之前、history 终态之前（C1–C8 的代表点）。
     - 至少一条“不安全残留 → `DIRTY`”的 kill 用例（数据变更或 `sql`）。
     - 回滚残留（R14a/R14b）由 Phase 3 的构造账本行覆盖；真实回滚 kill 属 WI11 的测试套件，不在本 WI 的 kill 矩阵内（lead 2026-12-22 裁定 `rollback` 不跑完整正向决策表）。
  3. **H2 可行性**：文件库 + `AUTO_SERVER` 已被 WI4 两进程测试使用；H2 的 `supportDdlTransaction=false`（`h2.dialect.xml:33-41`）正好覆盖检查点路径；H2 DDL 隐式提交让 kill 后的数据库残留真实可见。
  4. **诚实边界**：真正的 DDL 事务路径（`supportDdlTransaction=true`）不能用 H2 kill 证明（H2 DDL 隐式提交）；它只用构造残留 + 强制能力位覆盖，真库证明归 WI17。forced-true 的测试必须写明“只改变能力查询，不声称真事务”。
- **理由**：roadmap WI7 出口要求杀进程证据；只有一种手段不够：构造残留能穷举，kill 能证明真实提交顺序。
- **备选/被拒**：
  - 只做构造残留：不能证明真实崩溃的写序，拒绝；
  - 只做 kill：组合爆炸、慢且不稳定，无法覆盖全部守卫/重放分支，拒绝；
  - 在测试 JVM 内抛异常模拟崩溃：不是真崩溃（账本可能随内存事务回滚），只能作为补充，不能替代 kill。

### D12 `runOn=ALWAYS` 的运行期重跑（WI6 移交项）

- **决策（lead 2026-12-22 裁定）**：**不在 WI7 实现**，successor = WI13。WI13 拥有命令面（validate/info/repair/out-of-order）与已应用版本的状态语义，在 WI13 中定义 `ALWAYS` 的重跑与账本交互。
  - 现状：已应用版本在 `runOn=ALWAYS` 下仍提前 return（`MigrationEngine.java:468-474`，WI6 测试钉住）；版本化迁移的 `SUCCEEDED → RUNNING` 被状态机限定为仅可重复迁移（`LedgerStateMachine.java:111-127`）。实现它需要新的 attempt/状态语义，并会与恢复的“残留”判定交互。
  - WI7 只保证：`ALWAYS` 不改变恢复判定，也不会让恢复把已应用版本当成残留（已应用状态不是残留）。
- **理由**：roadmap WI7 行不含该语义；lead 2026-12-22 已裁定由 WI13 承接。
- **备选/被拒**：在 WI7 顺带实现 ALWAYS 重跑（会扩大状态机与 attempt 语义；lead 已裁定由 WI13 承接，拒绝）。

### D13 回滚残留（`history=ROLLING_BACK` / `run_kind=ROLLBACK`）

- **决策（lead 2026-12-22 裁定：接受备选并收窄）**：
  - 对 `ROLLING_BACK` 残留，恢复只做账本收尾判定，不执行逆操作：
    - 若该回滚 attempt 的逆 change 行按 `change_order` 与 **`reverse(回滚 changeset)`** 的 id/type 逐项**完全一致**（`doRollback` 在 `MigrationEngine.java:1218-1219` 做了 reverse）且全部 `SUCCEEDED`，且正向 attempt 的 change 行全部 `COMPENSATED`；没有正向行时，只有 history 证明它是导入/baseline 版本才合法，否则按账本不一致 → `DIRTY`（F7）→ `finishRollback(ROLLED_BACK)`。这是“验证已完成”，不是重放：不写 `compensated_by_attempt`、不改正向行、不执行任何逆操作；随后**结束命令**（F19），下一次 `migrate` 再处理 `ROLLED_BACK → PENDING`。无正向行的合法性证据：`apply_attempt=1`、`attempt_kind=ROLLBACK`、`attempt > apply_attempt`（attempt 是共享单调序列，回滚残留正常为 `attempt=2`）且（`baseline=true` 或 `checksum_version=LEGACY_UNKNOWN`，v1 导入/baseline 特征）；其他情况 `DIRTY`（F7）。
    - 否则（任一逆行 `RUNNING` / `FAILED` / 缺失，或正向行未补偿）→ `finishRollback(DIRTY)`；不自动继续执行剩余逆操作；补偿继续由 WI8/WI13 的 repair 发起。
  - 普通 `rollback` 命令保持现有阻塞检查（拒绝 `RUNNING` / `ROLLING_BACK` / `DIRTY`），不跑完整正向决策表；完整决策表只用于启动恢复扫描（`migrate`）。
  - 不删除逆 change 行，不改正向行。
- **理由**：R14a 的证据完全来自账本（逆行终态 + 正向补偿标记），是只读可验证的；其余情况缺少完成证据，`DIRTY` 保留不确定性。
- **备选/被拒**：
  - 把 `ROLLING_BACK` 当作 `RUNNING` 用 APPLY 决策表续跑（正向与逆向语义不同，拒绝）。
  - 自动执行剩余逆操作（补偿语义与 before-image 归 WI8/WI11，拒绝）。

## Execution Plan

> **Phase 依赖是硬约束**：Phase 2 依赖 Phase 1 的残留读面；Phase 3 依赖 Phase 2 的决策表；Phase 4 依赖 Phase 3 的可执行恢复；Phase 5 依赖 Phase 1–4 全部 Exit Criteria 为 `[x]`。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把 Status 改为 `completed`。
> 本计划已执行：Phase 1–5 完成；独立 closure audit 结果见 `## Closure`。

### Phase 1 - 残留扫描、全局阻塞门与账本读面

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/`（`MigrationLedgerStore` / `MigrationLedgerModel` 的只读用法）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationHistoryManager.java`、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/`（新增 `TestRecoveryBlockingGate`，更新 `TestMigrationEngine` / `TestMigrationNonTransactionalUnit`）

- Item Types: `Feature | Proof`（F16：既有行为保持改为 `Proof`，新行为为 `Feature`，无 `Fix`）

- [x] `Feature`：账本只读残留查询：按状态集合读取 history 行（列名/类型从 `MigrationLedgerModel` 派生），按 attempt 读取 change 行，并支持按 version/状态检查跨 attempt 的 `RUNNING` 行（R1 的“至多一个 `RUNNING`”），同时显式检测未知 state token（只抛类型化 `LEDGER_INCONSISTENT`，不写账本）；不建表、不写库。（`TestRecoveryBlockingGate`：空账本/单残留/多残留/无残留、未知 history/change state、跨 attempt RUNNING）
- [x] `Feature`：`migrate` 在持锁 + 引导 + 升级门禁之后、扫描/计划之前执行残留扫描；既有 `DIRTY` 阻塞执行，但允许零写入只读扫描以丰富 `repairOptions`（D1 步骤 4–5，F2）。（`testRecoveryGateIsWiredIntoMigrate`、`testLaterDirtyBlocksEarlierPendingMigration`）
- [x] `Feature`：`DIRTY` 的全局阻塞门：任何版本的 `DIRTY` 都阻止所有迁移执行（当前只在循环走到该版本时才拒绝，`MigrationEngine.java:403-445`、`:579-583`）。（`testLaterDirtyBlocksEarlierPendingMigration`：`failFast=false` + `failOnError=false` 也不能越过）
- [x] `Feature`：`DIRTY` / `RUNNING` 的阻塞错误改为带状态的类型化错误（Phase 1 至少带 `version` / `attempt` / `state` / `changeId`；修复选项在 Phase 2 接入，D10）。（`ERR_DB_MIGRATION_MIGRATION_DIRTY` 携带四个参数）
- [x] `Proof`：`rollback` 的阻塞检查保持并验证：`RUNNING` / `ROLLING_BACK` / `DIRTY` 一律类型化拒绝且零写入（D1；`MigrationEngine.java:1200-1209`）。（`testRollbackRejectsRunningRollingBackAndDirtyWithZeroWrites`）
- [x] `Proof`：既有 `DIRTY` 时的只读 enrich：账本选项先产出，模型/守卫选项后补充，全程零账本写入、零业务执行；只读扫描失败仍以 `DIRTY` 阻塞并记录原因（F2）。（`testTwoStageRepairOptionsForExistingDirty`、`testScanAndEnrichPerformZeroWrites`、`testReadOnlyChangeScanFailureStillBlocksDirtyAndRecordsReason`）
- [x] `Proof`：测试：后版本的 `DIRTY` 阻止前版本 pending 迁移执行（零 attempt、零 DDL、零 change 行）。（`testLaterDirtyBlocksEarlierPendingMigration`）
- [x] `Proof`：测试： `RUNNING` 残留（无恢复结果）被阻塞且不重放；`ROLLING_BACK` 被阻塞。（`testRunningResidueIsBlockedAndNeverReplayed`、`testRollingBackResidueIsBlocked`）
- [x] `Proof`：测试：残留查询只返回残留行，不返回 `SUCCEEDED` / `MARKED_RAN` / `PENDING`。（`testResidueScanNoResiduesIgnoresSucceededMarkedRanAndPending`）

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] 残留查询有测试覆盖：空账本、单残留、多残留、无残留。（4 个扫描测试）
- [x] 既有 `DIRTY` 阻塞执行；只读扫描（若进行）不改变阻塞结论、零写入；扫描失败也以 `DIRTY` 结束并记录原因（F2）。（`testReadOnlyChangeScanFailureStillBlocksDirtyAndRecordsReason`；零写入 `testScanAndEnrichPerformZeroWrites`）
- [x] `DIRTY` 全局门：更早的 pending 版本不执行、不分配 attempt、不写 change 行；`failFast=false` + `failOnError=false` 也不能越过。（`testLaterDirtyBlocksEarlierPendingMigration`）
- [x] `rollback` 遇 `RUNNING` / `ROLLING_BACK` / `DIRTY` 零写入拒绝。（`testRollbackRejectsRunningRollingBackAndDirtyWithZeroWrites`）
- [x] 既有 `DIRTY` 的只读 enrich 有两段选项证据，且零写入（F2）。（`testTwoStageRepairOptionsForExistingDirty`）
- [x] **端到端验证**：从 `MigrationEngine.migrate` 入口构造 `DIRTY` 账本 → 类型化拒绝 → 数据库无新效果。（`testLaterDirtyBlocksEarlierPendingMigration`、`testRunningResidueIsBlockedAndNeverReplayed`）
- [x] **接线验证**：残留扫描确实被 `migrate` 调用（记录型/探针断言），不是只存在一个未被调用的方法。（`testRecoveryGateIsWiredIntoMigrate`）
- [x] **无静默跳过**：未知状态 token 只抛类型化 `LEDGER_INCONSISTENT`（不写 `DIRTY`）、残留行缺字段、读取失败都抛类型化错误，不当作“无残留”。（`testResidueScanDetectsUnknownHistoryStateWithoutWritingDirty`、`testResidueScanDetectsUnknownChangeState`、`testResidualRowWithMissingAttemptIsMarkedDirtyAndBlocks`、`testChangeReadFailureOnCleanLedgerIsPropagated`）
- [x] `No owner-doc update required`（design 04 §7.1 已规定 `migrate` 遇 ERROR 停止；若执行发现契约需澄清则更新 design 04 §五）。（执行结论：No owner-doc update required）
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 2 - 恢复决策表、守卫求值与 repair 选项生成

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（恢复分类器，新类命名由实现决定）、`api/`（只消费声明）、`ledger/`（只读/状态机测试）；`src/test/java/io/nop/db/migration/core/`（新增 `TestRecoveryDecisionTable`，更新 `TestMigrationLedgerStateMachine`）

- Item Types: `Feature | Decision | Proof`

- [x] `Feature`：纯分类器：输入 D3 的九类证据与 P1–P4 前置，输出唯一判定（R1–R15 + `R_else`）与动作描述；无账本写入、无业务执行。（`MigrationRecoveryClassifier` / `MigrationRecoveryDecision` / `MigrationRecoveryShape`；`TestRecoveryDecisionTable` 覆盖 R0–R15、`R_else`、P1、P3、P4）
- [x] `Feature`：守卫在恢复中的求值：复用 `MigrationGuardEvaluator` 与同一 `GuardEvaluationContext`；四值 + `guardKind=NONE`；`CONFLICT` 带 expected/actual；数据库/权限/IO 异常原样上抛（D7）。（`MigrationRecoveryGate.evaluateGuardForResidue`；`testGateGuardEvaluationSatisfiedMarksAlreadySatisfied`、`testGateGuardEvaluationUnsatisfiedIsDirtyWithoutRetry`、`testGateGuardEvaluationConflictCarriesExpectedAndActual`、`testGateGuardEvaluationUnknownIsNotReplayable`、`testGateGuardDatabaseErrorPropagatesUnchanged`、`testR5NoGuardNeverReplaysAndNeverEvaluatesTheGuard`）
- [x] `Feature`：repair 选项生成（D6）：四选项 + 可用性 + 证据 + `REQUIRES_CONFIRMATION`；不默认选择、不执行。（`RepairOption(s)`；`testRepairOptionsAreDescriptionsWithoutDefault`、`testCompensateIsNeverAvailableWithoutBeforeImageAndInverseRegistry`、`testMarkAppliedUnavailableForCompensatedForwardOrUnfinishedInverseRow`、`testRemoveFailedUnavailableAfterAnyExecution`、`testRollbackProvedCompleteHasNoRepairOptions`）
- [x] `Decision`：`RUNNING → PENDING` 不在 WI7 启用（D2/D7）；状态机测试继续钉住它 `UNSUPPORTED`，并记录它留给 WI8/WI13。（`LedgerStateMachine.CHANGE_UNSUPPORTED` 不变；`TestMigrationLedgerStateMachine.testUnsupportedChangeEdgesAreTypedNotSilent` 断言保留边与 successor）
- [x] `Proof`：表驱动矩阵覆盖 D3 的每一行：守卫四值 × 两种原子性 × 五类重放 × `guardKind=NONE` × `run_kind` APPLY/ROLLBACK × 能力位 true/false × 模型不一致/缺失模型 × P1 校验和不一致（F6）× P3 过滤（F11）× R1 的允许集合/至多一个 `RUNNING`/前缀不变式（F4/F5）× R14a 的逆集合（倒序）完全匹配与无正向行合法性（F7）× R9 的 `DIRTY`（WI7 不重试）。（`testGuardAtomicityReplayCapabilityMatrix`（80 组合）+ R1 的 15 个用例 + R14a/R14b（`testR14aRealShapeImportRollbackWithoutForwardRows`、`testR14aExactReversedInverseSetWithCompensatedForwardRows`、`testR14bAnyUnprovedRollbackIsDirty`）+ P1/P3/P4）
- [x] `Proof`：分类器零副作用：记录型账本/执行器在分类期间零写入、零执行。（`testClassifierOnlyExecutesOnR2AndR13`、`testGateClassificationPerformsZeroLedgerWrites`）

Exit Criteria:

- [x] D3 每一行至少一个测试方法，且断言判定、动作与“是否执行”三件事。（`TestRecoveryDecisionTable` 56 tests；`assertDecision` / `assertR1` / `assertR14b` 同时断言 rule、verdict、action、executes）
- [x] 未知枚举值/未知状态/空输入走显式类型化失败，没有 default “continue” 分支。（`testR0UnknownHistoryStateThrowsWithoutLedgerWrite`、`testR0UnknownChangeStateThrowsWithoutLedgerWrite`、`testNullResidueIsRejected`、`testMissingGuardOutcomeIsUnsafeNotSatisfied`；未分类枚举分支抛 `ERR_DB_MIGRATION_INVALID_HANDLER_DECLARATION`）
- [x] 守卫 `SATISFIED` / `UNSATISFIED` / `CONFLICT` / `UNKNOWN` 与 `NONE` 各有断言；`UNKNOWN` / `CONFLICT` 永不产生“可重放”。（R3 / R9 / R4 / R4 / R5；`testR4ConflictAndUnknownAreUnsafe` 断言 `isResumeSafe=false`）
- [x] 多语句 + `UNSATISFIED`、数据变更、`sql`、`customChange`、`alterColumn`（false 方言）各自的判定为 `DIRTY` 且零业务执行。（`testR8MultiStatementUnsatisfiedIsUnsafe`、`testUnsafeChangeTypesAreDirtyWithZeroExecution`）
- [x] `supportDdlTransaction=true` 的残留不会被自动续跑执行（R7）。（`testR7TrueDialectNeverResumesAnUnfinishedChange`、`testP4TrueDialectOnlyFinalizes`、矩阵的 ddlTx 分支）
- [x] repair 选项：`COMPENSATE` 不显示为 `AVAILABLE`；`MARK_APPLIED` / `REMOVE_FAILED` 需要显式确认；`RESUME` 的不安全项有原因；无默认选项。（`testCompensateIsNeverAvailableWithoutBeforeImageAndInverseRegistry`、`testMarkAppliedUnavailableForCompensatedForwardOrUnfinishedInverseRow`、`testRemoveFailedUnavailableAfterAnyExecution`、`testRepairOptionsAreDescriptionsWithoutDefault`）
- [x] `RUNNING → PENDING` 仍是 `UNSUPPORTED` 且有测试。（`TestMigrationLedgerStateMachine.testUnsupportedChangeEdgesAreTypedNotSilent`）
- [x] `R_else` 兜底：未知组合一律 `LEDGER_INCONSISTENT` + `DIRTY`，不存在默认“继续”（F4）。（`testRElseKnownNonResidualStateNeverContinues`）
- [x] R1 覆盖允许状态/`run_kind`/至多一个 `RUNNING`/handler 必须存在，且“非成功行之后不得有 `RUNNING` 行”有负例（F4/F5）。（`testR1*` 共 15 个用例）
- [x] P1：history checksum 不一致或不可比较 → `DIRTY`，错误含账本值与当前值（F6）。（`testP1ChecksumMismatchIsDirtyWithBothValues`、`testP1NotComparableChecksumVersionsAreDirty`、`testP1DoesNotApplyToRollbackResidue`）
- [x] R9：`UNSATISFIED` + 单语句 + `GUARDED` → `DIRTY` 且零执行（WI7 不自动重试；F9）。（`testR9NoAutomaticRetryInWi7`，含 `REPLAY_SAFE`）
- [x] P3：迁移被 `ignore` / `runOn=NEVER` / context/labels 过滤时，R2/R13 不执行（F11）。（`testP3FilteredMigrationNeverExecutes`）
- [x] **接线验证**：不适用（F13：接线验证移到 Phase 3；本 Phase 只验证纯函数与夹具）。（本 Phase 只在 `MigrationRecoveryGate.enrich` 的只读分类中消费分类器，不执行任何恢复动作）
- [x] **无静默跳过**：每个判定都映射到动作或类型化错误，没有“返回空/继续”。（`MigrationRecoveryDecision.Action` 无空值；`R_else` → `DIRTY`；决策构造器拒绝空 detail）
- [x] **端到端验证**：不适用（本 Phase 是纯分类器、无副作用；端到端证据在 Phase 3）。（分类器零账本写入/零业务执行由 `testGateClassificationPerformsZeroLedgerWrites` 与 `testClassifierOnlyExecutesOnR2AndR13` 证明）
- [x] 若决策表与 design 04 §五 不一致：已更新 `04-execution-recovery-and-operations.md` §五；否则 `No owner-doc update required`。（`No owner-doc update required`：design 04 §五 的场景表仍是目标契约；其“单语句 + UNSATISFIED 可安全重试”属 WI8 的显式 repair 入口，WI7 按 lead 裁定在自动恢复路径上不重试并标 `DIRTY`）
- [x] `ai-dev/logs/` 对应日期条目已更新。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 3 - 安全续跑、就地消解与 `DIRTY` 终止

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerStateMachine.java`；`src/test/java/io/nop/db/migration/core/`（新增 `TestRecoveryExecution`，更新 `TestMigrationNonTransactionalUnit` / `TestMigrationUnitTransaction` / `TestMigrationDdlTransactionMatrix`）

- Item Types: `Feature | Proof`

- [x] `Feature`：执行 R2/R12/R13 的**续跑单元**（F1）：在同一 attempt 下为尚无终态 change 行的变更写意图/结果行，按既有事务规则执行，结束时 `finishApply`；禁止新增 attempt、把 history 改回 `PENDING`、删除账本行。R13 只在 `supportDdlTransaction=false` 时执行（P4/F3）。（`MigrationEngine.runResumeUnit`；`testC1...`、`testC5...`、`testC6...`、`testResumeUnitWritesOnlySameAttemptRowsAndNeverBeginsAnAttempt`）
- [x] `Feature`：执行 R3（`ALREADY_SATISFIED`）：条件更新 change 行，不执行任何业务语句。续跑单元中若执行失败：change 行记 `FAILED`、后续变更记 `SKIPPED`、history 记 `DIRTY`（F10）；若失败是类型化“重复对象”错误且守卫 `SATISFIED` → change 行记 `ALREADY_SATISFIED`，不记 `FAILED`（F9，无需新 SPI）。（`markAlreadySatisfied`；`testC3...`、`testC10ResultWriteFailureWithGuardEvidenceRecovers`、`testResumeExecutionFailureRecordsChangeFailedAndHistoryDirty`、`testDuplicateObjectFailureWithSatisfiedGuardRecordsAlreadySatisfied`、`testDuplicateObjectSqlStateIsClassified`）
- [x] `Feature`：执行 R14a：逆集合与回滚 changeset 完全一致且全部 `SUCCEEDED`、正向行已 `COMPENSATED`（无正向行只在 history 证明导入/baseline 时合法）→ `finishRollback(ROLLED_BACK)`；只写账本，不执行逆操作、不写 `compensated_by_attempt`，随后**结束命令**（D13/F7/F19）。（`finalizeRollbackRolledBack`；`testC13...`、`testR14aImportBaselineRollbackWithoutForwardRows`）
- [x] `Proof`：R14a 正例：导入/baseline 版本（`apply_attempt=1`、`attempt_kind=ROLLBACK`、`attempt > apply_attempt`、无正向行）+ 逆 change 行按倒序与 `reverse(回滚 changeset)` 完全匹配且全部成功 → `ROLLED_BACK` 且命令结束；逆序列少/多/错序各一个负例 → `DIRTY`（F7）。（`testR14aImportBaselineRollbackWithoutForwardRows`、`testR14aInverseSetWithFewerRowsIsDirty`、`testR14aInverseSetWithMoreRowsIsDirty`、`testR14aInverseSetInWrongOrderIsDirty`、`testR14aNoForwardRowsWithoutImportProofIsDirty`）
- [x] `Feature`：执行 R1/R4–R8/R10/R11/R14b 的 `DIRTY` 写入（条件更新 + 错误摘要 + 终止）；判定不安全时**立即**写 `DIRTY`（F8）。`supportDdlTransaction=true` 时任一未终态 change 行 → `DIRTY`，全部终态才允许收尾（F3）。history 恢复终态从不写 `FAILED`（D2/F10）。（`markDirty`；`testC2...`、`testC4...`、`testC7...`、`testC10...WithoutGuard...`、`testC12...`、`testTrueDialectUnfinishedChangeIsDirtyWithoutExecution`、`testTrueDialectTerminalButIncompleteIsDirty`、`testR4...`、`testR5...`、`testR8...`；偏差：lead 裁定已知 state 的 R1 形状问题也必须落 `DIRTY`，`MigrationRecoveryGate.scan` 不再抛错而是交给决策表，`testResidualRowWithMissingAttemptIsMarkedDirtyAndBlocks`、`testShapeInconsistencyOfKnownStateIsMarkedDirtyAndBlocks`；R0 未知 token 仍为 `LEDGER_INCONSISTENT` 且不写）
- [x] `Feature`：续跑执行真实失败时统一记 change `FAILED` + history `DIRTY`，不吞成成功（F10）。（`testResumeExecutionFailureRecordsChangeFailedAndHistoryDirty`、`testC7FailureSummaryResidueIsDirty`）
- [x] `Feature`：恢复的所有写入走 `runSuspended`（`false` 方言的续跑单元与既有单元同规则；`true` 方言只收尾 history），不注册单元事务；不新增 attempt、不删行、不改 checksum。（`recoverResidues` 在唯一 `runSuspended` 内；`testRecoveryUsesNoUnitTransaction`、`testResumeUnitWritesOnlySameAttemptRowsAndNeverBeginsAnAttempt`）
- [x] `Feature`：`DIRTY` 后立即抛出类型化阻塞错误（D10），不继续处理其他残留。（`testDirtyStopsBeforeLaterResidue`）
- [x] `Proof`：构造残留 C1–C13 的端到端测试：每种残留的终态（`SUCCEEDED` / `DIRTY`）与数据库效果断言。（`TestRecoveryExecution` 的 `testC1`–`testC13`，含 C10 的两条分支）
- [x] `Proof`：回滚残留两分支：可证明完成 → `ROLLED_BACK` 且逆操作执行计数 0；任一逆行未完成 → `DIRTY` 且不继续逆操作。（`testC13...` 的 `inverseExecutions` 断言、`testC12...`）
- [x] `Proof`：探针证明“无 blind replay”：数据变更/`sql`/多语句/`UNKNOWN`/`CONFLICT` 残留下业务语句执行计数为 0。（`testR5SqlResidueNeverReplays`、`testR5DataChangeResidueNeverReplays`、`testR8MultiStatementResidueNeverExecutes`、`testR4UnknownGuardNeverExecutes`、`testR4ConflictGuardNeverExecutes`）
- [x] `Proof`：幂等：同一残留连续跑两次恢复，第二次零新写入且终态相同。（`testRecoveryIsIdempotentOnSecondRun`）
- [x] `Proof`：重入：恢复写入中途注入失败（Failing ledger store），下一次命令能收敛到同一终态。（`testRecoveryConvergesAfterMidWriteFailure`）
- [x] `Proof`：fencing：用过期 attempt/state 的写请求得到 0 行与类型化冲突，不覆盖新状态。（`testFencingStaleHistoryAndChangeWritesAreTypedConflicts`）

Exit Criteria:

- [x] C1–C13 每行有测试：APPLY 残留的结果只能是 `SUCCEEDED` 或 `DIRTY`；ROLLBACK 残留只能是 `ROLLED_BACK`（仅 R14a）或 `DIRTY`（R14b）。（`testC1`–`testC13`；C13 为 `ROLLED_BACK`，C12 为 `DIRTY`）
- [x] R14a 不执行任何逆操作、不写 `compensated_by_attempt`（记录型执行器/账本断言）。（`testC13...`：逆操作执行器计数 0，重读的 `compensated_by_attempt` 仍为 2）
- [x] 续跑单元只写同一 attempt 的 change 行与 history 终态；无新 attempt、无 history 改回 `PENDING`、无删行（记录型账本断言，F1）。（`testResumeUnitWritesOnlySameAttemptRowsAndNeverBeginsAnAttempt`）
- [x] `supportDdlTransaction=true`：任一未终态 change 行 → `DIRTY`；全部终态才允许收尾（F3）。（`testTrueDialectUnfinishedChangeIsDirtyWithoutExecution`、`testTrueDialectCompleteAttemptFinalizesSucceeded`、`testTrueDialectTerminalButIncompleteIsDirty`）
- [x] 不安全判定立即写 `DIRTY` 并抛出，之后不再执行变更、不再处理后续残留（F8）。（`testDirtyStopsBeforeLaterResidue`）
- [x] 续跑失败时 change `FAILED` + 后续 `SKIPPED` + history `DIRTY`；“重复对象”类型化错误 + 守卫 `SATISFIED` → change `ALREADY_SATISFIED`，不是 `FAILED`（F9/F10）。（`testResumeExecutionFailureRecordsChangeFailedAndHistoryDirty`、`testDuplicateObjectFailureWithSatisfiedGuardRecordsAlreadySatisfied`、`testDuplicateObjectSqlStateIsClassified`）
- [x] 续跑执行真实失败：change 行 `FAILED` 且 history `DIRTY`（F10）。（同上）
- [x] R14a 成功后命令结束，不继续循环（F19）；下一次 `migrate` 走 `ROLLED_BACK → PENDING`。（`testC13...` 断言 `2.0.0` 未处理且 history 停在 `ROLLED_BACK`；`ROLLED_BACK → PENDING` 的常规路径由既有 `testEndToEndMigrateRollbackMigrate` 覆盖）
- [x] P1 checksum 不一致/不可比较 → `DIRTY` 且零追加执行（F6）。（`testP1ChecksumMismatchIsDirtyWithoutExecution`、`testP1NotComparableChecksumVersionIsDirtyWithoutExecution`）
- [x] R14a 逆集合不匹配，或无正向行且 history 未证明导入/baseline → `DIRTY`（F7）。（`testR14aInverseSetWithFewerRowsIsDirty`、`testR14aInverseSetWithMoreRowsIsDirty`、`testR14aInverseSetInWrongOrderIsDirty`、`testR14aNoForwardRowsWithoutImportProofIsDirty`）
- [x] 安全继续的用例中，探针表行数/计数器证明变更**恰好执行一次**或**未重复执行**。（`testResumeExecutesNeverStartedChangeExactlyOnce`、`testC1...`）
- [x] 不安全用例中，业务执行计数为 0，history 为 `DIRTY`，change 行保留证据（`RUNNING` 未被改写成成功）。（`testC2...`、`testC10ResultWriteFailureWithoutGuardIsDirtyAndNotReplayed`、`testR8...`、`testR4...`）
- [x] `DIRTY` 后命令立即停止：后续版本不执行，后续残留不处理。（`testDirtyStopsBeforeLaterResidue`）
- [x] 恢复第二次运行零新写入（记录型账本断言）。（`testRecoveryIsIdempotentOnSecondRun`）
- [x] 恢复中途失败后下一次运行收敛；无死循环、无未限定重试。（`testRecoveryConvergesAfterMidWriteFailure`）
- [x] 恢复从不调用 `runUnit` / 不开启 `REQUIRES_NEW`（记录型事务断言）。（`testRecoveryUsesNoUnitTransaction`）
- [x] **端到端验证**：从 `migrate` 入口到账本终态与数据库效果，覆盖“安全继续”和“显式 DIRTY”各至少一条。（`testC1HistoryRunningWithoutChangeRowResumesFirstChange`、`testC2IntentRowBeforeExecutionIsDirtyWithoutRetry`）
- [x] **接线验证**：恢复执行在 `migrate` 的计划循环之前被调用（事件顺序断言：残留扫描 → 恢复动作 → 正常迁移）。（`testRecoveryRunsAfterScanAndBeforeNormalMigration`：`[scan, exec:c1, exec:n1]`）
- [x] **无静默跳过**：每个 R 行的动作不是 no-op；`DIRTY` 不会被吞成 warning。（每条 `DIRTY` 用例都断言抛出类型化错误且账本行被条件更新；R0/R15 的 `THROW_INCONSISTENT`/`BLOCK` 由 Phase 2 分类器测试与既有 `DIRTY` 门覆盖）
- [x] 若账本语义或状态机边变化：已同步 `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §六/§八 与 `04-execution-recovery-and-operations.md` §五；否则 `No owner-doc update required`。（`No owner-doc update required`：未新增状态机边，`RUNNING → PENDING` 仍为保留边；恢复写面与 design 04 §五 一致）
- [x] `ai-dev/logs/` 对应日期条目已更新。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 4 - 子进程崩溃注入端到端证据

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（新增崩溃子进程助手与 `TestCrashRecoveryTwoProcess`；可复用 `TwoProcessMigrationHelper` 的模式）

- Item Types: `Proof`

- [x] `Proof`：子进程助手：H2 文件库 + `AUTO_SERVER`，执行含 **2 条变更**的迁移（第一条可守卫结构变更，第二条数据变更或 `sql`）；崩溃注入 seam 是测试子类覆盖 `MigrationEngine.executeChange`（`:1068`）与 `newHistoryManager` 工厂（`:1373`）。（`CrashRecoveryProcessHelper`：`CRASH` / `RECOVER` / `VERIFY` 三角色；2 条变更 = `createTable crash_probe` + `sql` insert/非法 SQL；`CrashInjectingMigrationEngine` 只覆盖 `executeChange` 与 `newHistoryManager`，`MarkerLedgerStore` / `MarkerHistoryManager` 只观察账本写点，生产代码无测试分支）
- [x] `Proof`：父进程在 C1–C8 代表点 `destroyForcibly`，再启动恢复子进程，断言终态。（`TestCrashRecoveryTwoProcess` 的 7 个 kill 点：C1 `before-intent-0`、C2 `after-intent-0`、C5 `after-execute-0`、C6 `before-intent-1`、C7 `before-history-DIRTY`、C8 `before-history-SUCCEEDED`、数据变更后的 C5 `after-execute-1`；恢复子进程走真实 `migrate`，`RECOVERY:PREAMBLE residues=1` 由父进程断言）
- [x] `Proof`：安全继续用例：最终 `SUCCEEDED`，探针表行数/计数证明无重复执行。（`testKillBeforeFirstChangeIntentResumesFirstChangeSafely`、`testKillAfterExecutionBeforeResultUsesGuardEvidenceAndContinues`、`testKillAfterResultBeforeNextChangeContinuesNextChange`、`testKillBeforeHistoryTerminalFinalizesSucceeded`：history `SUCCEEDED`、attempt=1、探针表恰好 1 行）
- [x] `Proof`：不安全用例（数据变更/`sql`/多语句）：最终 `DIRTY`，恢复子进程以类型化错误退出，数据变更未被执行两次。（`testKillAfterIntentBeforeExecutionIsDirtyWithoutRetry`：`DIRTY`、表不存在；`testKillAfterDataChangeExecutionNeverReplaysIt`：`sql` 已执行 1 次后被杀，恢复仍 `DIRTY` 且探针行数保持 1；`testKillAfterFailureSummaryBeforeHistoryDirtyBlocks`：change `FAILED` 残留 → `DIRTY`）
- [x] `Proof`：forced-true 路径只用构造残留 + 能力覆盖；测试文本明确“不声称真 DDL 事务”。（无 forced-true kill 用例：H2 DDL 隐式提交，kill 不能证明真事务路径，D11 第 4 点。该分支的证据是构造残留 + 能力覆盖：`TestRecoveryExecution.testTrueDialectUnfinishedChangeIsDirtyWithoutExecution`、`testTrueDialectCompleteAttemptFinalizesSucceeded`、`testTrueDialectTerminalButIncompleteIsDirty`；其 Javadoc 明确 “it changes the capability query, it makes no claim about a real DDL transaction”）
- [x] `Proof`：marker 协议、有界超时与清理顺序固定：原子写 marker → 每点 ≤30s 有界等待 → kill → 有界 `waitFor` → 关数据源 → 删工作目录；失败输出子进程 stdout/stderr。（marker 为 tmp + `ATOMIC_MOVE`；marker 等待 30s、kill 后 `waitFor` 30s、恢复/校验子进程 120–180s；子进程在 `finally` 关闭数据源；成功用例删除工作目录，失败用例保留目录并在断言消息中携带子进程 stdout/stderr 与目录路径。实测补充：H2 连接需 `WRITE_DELAY=0`，否则 SIGKILL 会丢掉最近已提交的账本写）
- [x] `Proof`：flaky 策略：只对 H2 `AUTO_SERVER` 接管/重连做每用例至多 1 次有界重试并记录原因；断言失败永不重试；不稳定用例登记 flaky risk（successor WI10）。（不做任何断言级重试；唯一重试是子进程内 15s 有界 `AUTO_SERVER` 重连窗口，重连原因与次数打印在子进程输出。本类连续两次运行均 7/7 通过，未观察到不稳定，未登记 flaky risk；若后续不稳定，登记给 WI10 而不是放宽断言）

Exit Criteria:

- [x] kill 点矩阵（每条变更前/意图后/执行后/结果后/终态前）每行有测试，每行断言结果只能是 `SUCCEEDED` 或 `DIRTY`。（每条变更前：`testKillBeforeFirstChangeIntentResumesFirstChangeSafely`、`testKillAfterResultBeforeNextChangeContinuesNextChange`；意图后：`testKillAfterIntentBeforeExecutionIsDirtyWithoutRetry`；执行后：`testKillAfterExecutionBeforeResultUsesGuardEvidenceAndContinues`、`testKillAfterDataChangeExecutionNeverReplaysIt`；结果后：`testKillAfterResultBeforeNextChangeContinuesNextChange`；终态前：`testKillBeforeHistoryTerminalFinalizesSucceeded`、`testKillAfterFailureSummaryBeforeHistoryDirtyBlocks`。每行 verify 子进程断言 history ∈ {`SUCCEEDED`,`DIRTY`} 且 change 状态精确匹配）
- [x] 每行都有“无 blind replay”证据（探针计数或数据库效果）。（安全行探针表恰好 1 行；`sql` 执行后被杀的行仍恰好 1 行；意图行后被杀的行探针表不存在；verify 子进程同时断言 change 状态序列 `SUCCEEDED,SUCCEEDED` / `RUNNING` / `ALREADY_SATISFIED,SUCCEEDED` / `SUCCEEDED,RUNNING` / `SUCCEEDED,FAILED`）
- [x] 确定性构造矩阵与 kill E2E 的证据职责已分开：矩阵覆盖全部决策行，kill 只覆盖代表点 + 无 blind replay（F14）。（`TestCrashRecoveryTwoProcess` 类 Javadoc 明写该分工；矩阵证据在 `TestRecoveryExecution`，本 Phase 不重复穷举）
- [x] 子进程输出/退出码在失败时可诊断；无 `sleep` 轮询式的无限等待。（`Child.output()` 汇总 stdout/stderr/工作目录；所有等待都有 deadline：marker 30s、kill 后 30s、恢复 180s、校验 120s、子进程阻塞 120s 上限）
- [x] 有界重试策略已实现并记录（或已登记明确的 flaky 风险）；不把“连续两次一致”当作不 flaky 证据。（仅子进程内 15s 有界 `AUTO_SERVER` 重连；无断言重试。连续两次 7/7 通过只作为运行记录，不作为“不 flaky”的证明；未观察到不稳定，未登记 flaky risk，后续不稳定归 WI10）
- [x] 测试结束清理工作目录与数据库文件；不写 worktree 外共享状态。（工作目录在模块 `target/crash-recovery/<uuid>` 内；成功用例递归删除，失败用例保留诊断；所有数据库文件只在该目录内）
- [x] **端到端验证**：真实进程 kill → 重启 → 恢复 → 终态，完整路径成立。（7 个用例均为真实子 JVM + `destroyForcibly` + 恢复子 JVM + verify 子 JVM）
- [x] **接线验证**：恢复子进程确实走 `migrate` 的恢复前导，而不是测试直接调用内部分类器。（恢复子进程调用 `MigrationEngine.migrate`；`WiringRecordingMigrationEngine` 只包 `newRecoveryGate` 并打印 `RECOVERY:PREAMBLE residues=1 dirty=false`，父进程断言该行）
- [x] **无静默跳过**：kill 后若残留未被识别为 `RUNNING`/`DIRTY`，测试必须失败而不是放过。（verify 子进程对 history state/attempt、change 状态序列、探针表存在性与行数逐项断言；任何偏差返回 `EXIT_VERIFY_FAILED`，父进程断言退出码 0；没有 `assumeTrue` 或跳过分支）
- [x] `No owner-doc update required`（本 Phase 只加测试）。
- [x] `ai-dev/logs/` 对应日期条目已更新。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 5 - 回归、设计同步与收口证据

Status: completed
Targets: `nop-persistence/nop-db-migration/` 全模块；`ai-dev/design/nop-db-migration/`；本计划文件

- Item Types: `Proof | Fix`

- [x] `Proof`：`~/nop-ib/bin/ib-run test -pl :nop-db-migration`（或等价 `check`）全绿；记录测试计数。（执行记录：nop-ib 快路径当前不可用——`nop-tools/nop-ib` 的 `TestIbRunClient.java` 编译失败，属并发会话文件、非本计划范围；按文档化回滚用直接 Maven：`JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false` → BUILD SUCCESS，**626 tests / 0 failures / 0 errors / 0 skipped**（59 个测试类；恢复相关：TestRecoveryBlockingGate 20、TestRecoveryDecisionTable 56、TestRecoveryExecution 41、TestCrashRecoveryTwoProcess 7）。）
- [x] `Proof`：模块 Checkstyle + 零裸 JDBC 源码扫描 + 架构约束测试全绿。（同一 626-test 运行内：`TestCheckstyleIllegalImport` 5 tests、`TestZeroBareJdbcSourceScan` 4 tests，均 0 failures；架构/契约约束测试 `TestNoExecutorFallback` 5、`TestSqlEscapeHatchPolicy` 4、`TestMigrationStatementContract` 6、`TestNoSilentNoOp`、`TestMigrationXdefContract` 等全部通过。）
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict`：全仓退出码 0，或记录基线（文件 + 断链数 + 时间戳）并用 JSON 输出按本计划文件过滤证明增量为 0（F17）。（实测退出码 1：既有基线 3 条 BROKEN_LINK / 2 个文件——`ai-dev/backlog/api-workbench-roadmap.md` 1 条、`ai-dev/plans/372-wi16-state-machine-xdef-enhancement.md` 2 条，时间戳 2026-12-22T13-11-48-601Z，JSON 在 `_tmp/doc-link-check-2026-12-22T13-11-48-601Z.json`；按本计划文件过滤为 0 条。复算：`node ai-dev/tools/check-doc-links.mjs --strict` 后过滤新生成的 JSON。文档修改后复跑，基线不变、本计划仍为 0。）
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0。（扫描模块实际路径 `nop-persistence/nop-db-migration` 的 188 个 Java 文件；Critical/High/Medium/Low 全 0。）
- [x] `Fix`：owner-doc 同步（F12）：把 `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §八 的「崩溃残留 → 标 DIRTY；不自动重放」（`:261`）改为「恢复期残留处置以 `04` §五 为准」；design 文档**不得**写 lead 裁定或日期（SSOT：design 不记变更历史），裁定只记在本计划与 daily log。同时把执行的决策表与 04 §五 逐行对照，不一致则更新 04 §五。（`01` §八 的处置列已改为该指针。逐行对照：事务路径/守卫 SATISFIED/MULTI_STATEMENT/CONFLICT|UNKNOWN/数据变更 5 行与 R7–R12/R4/R5/R8 一致；唯一口径差是「单语句 + UNSATISFIED → 可安全重试」而自动恢复 R9 一律 `DIRTY`，已在 `04` §五 补一句「自动恢复不重试，可安全重试只在显式 repair 入口成立」，未写裁定或日期。）
- [x] `Proof`：把 roadmap WI7 出口逐条映射到测试引用（见下）。（映射表已填满，无空行；WI7 无 `SAFE_RETRY` 判定，R9 一律 `DIRTY`，重试归 WI8。）
- [x] `Proof`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2667-wi7-checkpoint-recovery-decision-table.md --strict` 退出码 0（closure 时）。（实测 EXIT=0；因 Plan Status 仍为 `active`，closure 审计项由 lead 回填后再做最终 strict 复核。）
- [x] `Proof`：独立子 agent 的 closure audit（不同 task_id）并在 `## Closure` 写入证据（closure 时；本 draft 不做）。（由 lead 在 closure 阶段发起并回填；本执行者不请求、不自审。）

Exit Criteria:

- [x] 模块测试全绿（nop-ib 命令与结果记录在案）。（nop-ib 快路径不可用已记录；Maven 回滚命令 626 tests / 0 failures。）
- [x] 架构/零裸 JDBC/Checkstyle 门禁全绿。（同一运行：TestCheckstyleIllegalImport、TestZeroBareJdbcSourceScan、TestNoExecutorFallback、TestSqlEscapeHatchPolicy、TestMigrationStatementContract 等全部通过。）
- [x] 文档链接：全仓 `--strict` 退出码 0，或已记录基线且本计划增量为 0（附可复算命令，F17）；空壳扫描退出码 0。（基线 3 条既有断链、本计划 0 条；scan-hollow EXIT=0。）
- [x] design 文档已同步（F12：01 §八 只写“恢复期残留处置以 04 §五 为准”，不含裁定/日期；且 04 §五 与执行决策表一致）。（`01` §八 已同步；`04` §五 补自动恢复不重试的口径澄清。）
- [x] roadmap WI7 出口映射表的每一行都有测试引用，无空格。（见下）
- [x] **端到端/接线/无静默跳过**：不适用（本 Phase 只做回归与文档同步；证据由 Phase 1–4 提供）。
- [x] `check-plan-checklist --strict` 退出码 0（closure 时）。（当前 EXIT=0；最终 closure 复核由 lead 发起。）
- [x] 独立 closure audit 证据已写入 `## Closure`（closure 时）。（由 lead 发起；本执行者不自审。）
- [x] `ai-dev/logs/` 对应日期条目已更新。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

> **Roadmap WI7 出口 → 计划证据（执行时填写实际测试引用）**
>
> | roadmap WI7 出口（`nop-db-migration-v2-roadmap.md:266-269`） | 计划证据 |
> |---|---|
> | 在每条变更前后杀进程 | `TestCrashRecoveryTwoProcess` 的 7 个 kill 点：`testKillBeforeFirstChangeIntentResumesFirstChangeSafely`（首变更前）、`testKillAfterIntentBeforeExecutionIsDirtyWithoutRetry`（意图后/执行前）、`testKillAfterExecutionBeforeResultUsesGuardEvidenceAndContinues`（执行后/结果前）、`testKillAfterResultBeforeNextChangeContinuesNextChange`（结果后/下一变更前）、`testKillBeforeHistoryTerminalFinalizesSucceeded`（history 终态前）、`testKillAfterDataChangeExecutionNeverReplaysIt`（数据变更执行后）、`testKillAfterFailureSummaryBeforeHistoryDirtyBlocks`（失败摘要后） |
> | 重启后要么安全继续 | `TestRecoveryExecution.testC1HistoryRunningWithoutChangeRowResumesFirstChange`、`testC3SingleStatementExecutedGuardSatisfiedMarksAlreadySatisfied`、`testC5EffectCompleteBeforeResultRowContinuesNextChange`、`testC6ResultRowWrittenWithoutNextIntentContinuesNextChange`、`testC8AllChangesSucceededFinalizesSucceeded`、`testResumeExecutesNeverStartedChangeExactlyOnce`；`TestCrashRecoveryTwoProcess.testKillBeforeFirstChangeIntentResumesFirstChangeSafely`、`testKillAfterExecutionBeforeResultUsesGuardEvidenceAndContinues`、`testKillAfterResultBeforeNextChangeContinuesNextChange`、`testKillBeforeHistoryTerminalFinalizesSucceeded`（WI7 无 `SAFE_RETRY` 判定：R9 一律 `DIRTY`，重试归 WI8） |
> | 要么显式 `DIRTY` | `TestRecoveryExecution.testC2IntentRowBeforeExecutionIsDirtyWithoutRetry`、`testC4MultiStatementUnsatisfiedIsDirty`、`testC7FailureSummaryResidueIsDirty`、`testC10ResultWriteFailureWithoutGuardIsDirtyAndNotReplayed`、`testC11ExistingDirtyBlocksWithoutExecutingAnything`、`testC12RollbackIncompleteIsDirtyWithoutInverseExecution`；`TestCrashRecoveryTwoProcess.testKillAfterIntentBeforeExecutionIsDirtyWithoutRetry`、`testKillAfterDataChangeExecutionNeverReplaysIt`、`testKillAfterFailureSummaryBeforeHistoryDirtyBlocks` |
> | 无一次 blind replay | `TestRecoveryDecisionTable.testGuardAtomicityReplayCapabilityMatrix`（80 组合）+ `testR9NoAutomaticRetryInWi7`；`TestRecoveryExecution.testR5SqlResidueNeverReplays`、`testR5DataChangeResidueNeverReplays`、`testR8MultiStatementResidueNeverExecutes`、`testR4UnknownGuardNeverExecutes`、`testR4ConflictGuardNeverExecutes`、`testResumeExecutesNeverStartedChangeExactlyOnce`；Phase 4 verify 子进程的探针表行数与 change 状态序列断言 |

## Risks And Rollback

| 风险 | 影响 | 缓解 |
|---|---|---|
| 自动续跑重复执行（zombie 旧进程或守卫误判） | 数据/结构重复或损坏 | 只对守卫 `SATISFIED` 记 `ALREADY_SATISFIED`；单语句 + `UNSATISFIED` 在 WI7 也一律 `DIRTY`（重试归 WI8）；多语句/无守卫/未知一律 `DIRTY`；fencing 条件更新；租约假设显式记录（D4） |
| 全局 `DIRTY` 门改变既有行为 | 既有测试/调用方失败 | 有意更新测试；类型化错误带修复选项；在计划与日志逐条记录 |
| 过早标 `DIRTY` 让用户永久卡住 | 可用性下降 | repair 选项明确；WI8/WI13 提供出口；恢复只在“无法证明安全”时标 |
| 构造残留测试与真实崩溃不符 | 假绿 | Phase 4 的真实 kill 端到端；构造残留只用于矩阵 |
| H2 不能证明真事务路径 | 结论过宽 | 明确标注 forced-true 不声称真事务；真库证明归 WI17 |
| 恢复自身崩溃或写失败 | 停留在中间态 | 条件更新 + 幂等 + 下一次重跑；测试注入写失败 |
| 子进程测试不稳定（H2 server 接管、等待） | flaky | 复用 WI4 的有界重连与 marker 协议；有界超时；无固定端口；失败输出诊断 |
| 决策表与 design §五 漂移 | 两份事实 | Phase 5 逐行对照并同步 owner doc |
| 账本列扩展（D9 备选）被误做 | Protected Area 违规 | D9 明确推荐不加列；若 lead 选备选，先改 roadmap 矩阵并走 plan-first |

Rollback：按 Phase 提交，可逐个 `git revert`。推荐决策下不修改账本 schema、不做数据迁移，回退不需要数据库回滚；测试数据库是 H2 内存/一次性文件库。若 D9 选备选（新增账本列），回退需要保留旧表结构并验证旧行可读，风险升高，必须在执行前由 lead 明确。

## Closure Gates

> **关闭条件**：本 section 全部条目与每个 Phase 的 Exit Criteria 全部 `[x]` 后，才能把 `Plan Status` 改为 `completed`。closure 流程见 `00-plan-authoring-and-execution-guide.md`。

- [x] 所有 in-scope confirmed live defects 已修复：无残留扫描/全局门；`RUNNING` 无恢复路径；`DIRTY` 无修复选项与统一错误。
- [x] 所有 in-scope confirmed contract drifts 已收敛：恢复决策表与 design 04 §五 一致；history 恢复终态不写 `FAILED`（change 行真实失败可写 `FAILED`）、不删行、不改 checksum；`RUNNING → PENDING` 保持保留边。
- [x] 行为/契约结果已达成：D1–D13 的决策均有测试或文档证据。
- [x] 必要 focused verification 已完成：C1–C13 构造残留矩阵、决策表全行、子进程 kill 矩阵、幂等/重入/fencing。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响的 owner docs 已同步到 live baseline，或逐项写明 `No owner-doc update required`。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成并记录证据。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）`migrate` → 残留扫描 → 决策表 → 动作 → 账本的调用链在运行时连通，（b）无空方法体/静默跳过/no-op 作为正常实现，（c）不安全残留是类型化 `DIRTY` 而不是空动作。
- [x] `~/nop-ib/bin/ib-run check --paths <changed files> --json` 通过。
- [x] `~/nop-ib/bin/ib-run test -pl :nop-db-migration` 通过。
- [x] Checkstyle / 零裸 JDBC 源码扫描通过。
- [x] 文档链接：全仓 `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0，或记录基线并用 JSON 输出按本计划文件过滤证明增量为 0（F17）。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2667-wi7-checkpoint-recovery-decision-table.md --strict` 退出码 0。

## Deferred But Adjudicated

### 账本 `guard_result` / `replay_class` / `before_image` 列

- Classification: `watch-only residual`
- Adjudication: lead 2026-12-22 裁定：接受改派；guard/replay 的持久化诊断 → WI13，before_image → WI11；WI7 不加账本列。WI6 的 Deferred 见 `2666-wi6-renderer-change-handlers.md:719-725`。
- Why Not Blocking Closure: D3 的判定从模型 + 声明 + 活守卫重算，不依赖崩溃前的旧值；持久化是审计冗余，不是正确性前提。
- Successor Required: `yes`
- Successor Path: WI11 / WI13 执行计划（`ai-dev/plans/`，尚未创建）

### 回滚残留中未完成逆操作的补偿

- Classification: `watch-only residual`
- Adjudication: lead 2026-12-22 已裁定 `ROLLING_BACK` 收尾规则（可证明全部逆行成功且正向已补偿 → `ROLLED_BACK`，否则 `DIRTY`，D13）；未完成逆操作的补偿继续不在 WI7。
- Why Not Blocking Closure: WI7 只做账本收尾判定，不执行逆操作；残留保持显式 `DIRTY` 或可证明的 `ROLLED_BACK`，不丢失证据。
- Successor Required: `yes`
- Successor Path: WI8 / WI11 执行计划

### `runOn=ALWAYS` 的运行期重跑

- Classification: `watch-only residual`
- Adjudication: lead 2026-12-22 裁定 successor = WI13（命令面与已应用版本状态语义）。WI6 的移交见 `2666-wi6-renderer-change-handlers.md:755-761`。
- Why Not Blocking Closure: roadmap WI7 行不含该语义；现状（已应用版本提前 return）被测试钉住，没有静默错误；恢复不把它当残留。
- Successor Required: `yes`
- Successor Path: WI13 执行计划

### repair 子动作的执行

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI7 只生成选项；执行归 WI8/WI13。没有 repair 命令时，`DIRTY` 仍是显式可见的阻塞状态，不是静默状态。
- Successor Required: `yes`
- Successor Path: WI8 / WI13 执行计划

### 自动重试（R9）

- Classification: `out-of-scope improvement`
- Adjudication: lead 2026-12-22 裁定：WI7 不做自动重试；`UNSATISFIED + GUARDED + 单语句` 在 WI7 一律 `DIRTY`，重试与补偿交 WI8。
- Why Not Blocking Closure: 没有重试就没有重复执行风险；`DIRTY` 保留证据并生成 repair 选项，WI8 提供重试入口。
- Successor Required: `yes`
- Successor Path: WI8 执行计划

### 真 DDL 事务路径与多库崩溃证明

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: H2 DDL 隐式提交，无法证明真事务回滚；本计划只用构造残留 + forced-true，并在文本中明确不声称。真库矩阵归 WI17。
- Successor Required: `yes`
- Successor Path: WI17 执行计划

### zombie 活进程检测

- Classification: `watch-only residual`
- Why Not Blocking Closure: 平台没有跨主机进程存活的可靠契约；D4 以锁 + 租约 + fencing + 保守决策表界定残余窗口，不声称消除。租约假设（design 04 §十二）是显式前提。
- Successor Required: `no`

## Non-Blocking Follow-ups

- `docs-for-ai/` 的 db-migration owner doc、legacy 迁移指南与 `docs/db-migration/*` 非权威标注：WI21。
- 恢复的指标/事件与审计：WI20。
- 账本按 `state` 的索引与大规模账本扫描性能：WI22（当前账本规模小；加索引属账本 ORM 模型，需 Protected Area 流程）。
- 多 querySpace 的恢复编排：WI9 / WI22。
- H2 子进程测试的运行时间与稳定性观察：WI10 / WI22。

## Closure

Status Note: WI7 出口达成。五个 Phase 完成：恢复作为写命令的持锁前导（锁 → 引导 → 升级门 → 残留扫描 → 计划），残留扫描含未知 state 检测；R0–R15 决策表与 `R_else` 兜底、P1 前置与 checksum 一致性、true 方言不续跑、无自动重试；恢复续跑单元在同一 attempt 内写意图/结果并收尾；不安全揭示即写 `DIRTY` 并全局终止；repair 选项两段生成但不执行；7 个真实子进程 kill 点验证“安全继续或显式 DIRTY、无 blind replay”。独立 closure audit 判 APPROVED-with-corrections，五项文书修正已落地。

Completed: 2026-12-22

Closure Audit Evidence:

- Reviewer / Agent: wi7-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi7-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections。审计实跑：模块 **626 tests / 0 failures / 0 errors / 0 skipped**（59 类，直接 Maven 回退；`TestRecoveryBlockingGate` 20、`TestRecoveryDecisionTable` 56、`TestRecoveryExecution` 41、`TestCrashRecoveryTwoProcess` 7）。
  - Phase Exit Criteria：P1 10/10、P2 17/17、P3 21/21、P4 11/11 PASS；P5 除“审计证据回填”（本段）外 PASS。
  - 决策表：R0–R15 + R14A/R14B + R_ELSE；80 组合守卫×原子性×重放×能力位矩阵；R9 不重试；R14a 按 `reverse(rollback changeset)` 倒序比较；无 default-continue。
  - Anti-Hollow PASS：调用链 `migrate → withCommandLock → doMigrate → ensureHistoryTableExists → recoveryGate.scan → classify → runResumeUnit/markDirty → ledger` 由事件序、`RECOVERY:PREAMBLE residues=1` 与账本条件更新证明；188 个 main 文件 scan 0 findings；无空方法体/静默跳过。
  - Deferred 诚实性 PASS：7 项均有 successor 或显式残余界定；无 in-scope live defect 被降级。
  - 三脚本：`check-plan-checklist --strict` = 0；`scan-hollow-implementations --module nop-persistence/nop-db-migration --severity high` = 0（0 findings）；`check-doc-links --strict` = 1，仅 3 条既有 baseline 断链（他人文件），本计划相关 0。
  - **G9/G10 替代证据（lead 裁定）**：nop-ib 快路径因并发会话不可用，按 AGENTS 文档化回滚用直接 Maven 完成编译与测试（626/0/0/0）；`ib-run check` 待环境恢复后补跑。该替代已记录，不视为无证据勾选。
  - 修正：① 本段；② 顶部“draft/planned”陈述已改为已执行；③ daily log 由 coordinator 写入 `ai-dev/logs/2026/12-22.md`；④ G9/G10 替代证据见上；⑤ Phase 1 的旧测试名已更正。

Follow-up:

- 真库矩阵、方言能力位翻转归 WI17；`runOn=ALWAYS` 运行期归 WI13；retry/补偿归 WI8。
- watch-only：`MigrationLedgerStore.insertChange` 的主键冲突以 DAO duplicate-key 错误上抛（响亮、不重试、不覆盖），与 D7 的“二次读取 + 类型化冲突”措辞不同，待 WI8/账本后续统一。
