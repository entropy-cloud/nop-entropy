# 2668 WI8 失败处置、补偿框架与 repair 决策入口

> Plan Status: completed
> Last Reviewed: 2026-12-22
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI8 行（`:39`）、依赖矩阵（`:90`）、WI8 详情（`:271-275`）、「平台复用表」（`:366-382`）、Rules（`:415-423`）；G-3（`:68`）、G-8（`:73`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §五/§六/§7.5；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §四/§五/§六/§八/§十；`ai-dev/design/nop-db-migration/02-migration-model.md` §七；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2667-wi7-checkpoint-recovery-decision-table.md`（WI7 恢复前导/决策表/`DIRTY`/repair 选项生成；已交付）、`2666-wi6-renderer-change-handlers.md`（WI6 handler 声明/守卫/重放；已交付）、`2665-wi5-transaction-and-ddl-capability.md`（WI5 事务协调器；已交付）、`2664-wi4-migration-lock.md`（WI4 整轮锁；已交付）、`2662-wi2-ledger-bootstrap-checksum-state-machine.md`（WI2 账本/状态机；已交付）、`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`（WI0 证据底账）

## Purpose

把 `nop-db-migration` 从「失败后只有 `DIRTY` 一个出口 + repair 选项只是描述、没有任何 repair 执行入口」收口为：

- **失败处置有确定语义**：非事务 DDL 路径失败且已有成功前缀时，按可补偿性进入「成功前缀补偿」或「显式 `DIRTY`」；事务路径失败仍由单元事务整体回滚，不做补偿；`failOnError` 只决定失败迁移之后是否继续执行后续迁移，永远不能让失败迁移被记成成功。
- **补偿框架成立**：`IMigrationRecovery`（决策/编排）与 `IMigrationCompensator`（逆操作执行）职责分离；只补偿失败迁移的成功前缀、按稳定逆序执行、每条逆操作有独立账本状态、任一失败即 `DIRTY` 并停止；永不跨迁移、永不回滚更早迁移。
- **可补偿性可判定**：`reversibility` + 逆操作来源 + before-image 可用性 + `allow-destructive-rollback` 策略共同决定，缺一项就给出类型化原因，不猜。
- **repair 决策入口存在且显式**：引擎级 API（不是 CLI）承载 `--resume` / `--compensate` / `--mark-applied` / `--align-checksum` / `--remove-failed` 五个互相独立的子动作；每个子动作有自己的前置、显式参数、审计事件与终态；一次调用恰好一个动作，没有默认、没有全选、没有交互式猜测。
- **before-image 的边界明确**：WI8 定义消费契约与缺失时的类型化失败；捕获、存储、保留策略与账本列由 WI11 实现。
- 用故障注入矩阵证明四类结果：**可补偿 / 不可补偿 / 补偿失败 / 后续迁移继续与否**。

本计划不重复 WI11 的逆注册表、before-image 捕获、`rollback` 命令；不重复 WI13 的 CLI/`validate`/`info`；不重复 WI5 的事务协调器、WI7 的恢复决策表。

G-3 已裁决 (a)：检查点 + 成功前缀补偿 + 否则 `DIRTY`。G-8 已裁决 (a)：缺省捕获破坏性变更，回滚/补偿破坏性逆操作需 `allow-destructive-rollback`。

## Current Baseline

> **口径（m1）**：HEAD 工作区抽样实测（2026-12-22，Asia/Shanghai）。WI1–WI7 之后行号已多次漂移；下列 `file:line` 是抽样值，**执行前必须用同一工作区、同一构建版本（nop-ib/Maven 实测）逐条复验并统一更新**，不得混用不同版本的行号。验证命令以 nop-ib 为准；若并发会话导致快路径不可用，按 AGENTS.md 的记录回退到直接 Maven，并在证据中写明原因。

### 模块规模与测试基线

- `nop-persistence/nop-db-migration/src/main/java`：**224 个 Java 文件 / 29,543 行**（`find … -name '*.java' | wc -l`；`find … -exec cat {} + | wc -l`）。
- `nop-persistence/nop-db-migration/src/test/java`：**60 个 `Test*.java` 类 / 601 个 `@Test`**（`grep -rh '@Test' src/test/java | wc -l`）。WI7 收口时 surefire 计数为 **626 tests / 0 failures / 0 errors / 0 skipped**（参数化/嵌套会重复计数）；本计划起草时不重跑，执行前以 nop-ib 复验。
- roadmap Current Baseline 的 `113 main Java 文件 / 11,689 行 / 113 个 @Test`（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:17`）与「`MigrationEngine` 只有 `migrate` / `rollback` / `register*`」（`:18`）已过期（见「已修正的漂移」）。

### WI7 已交付的恢复面（本计划的输入）

- 写命令的恢复前导：持锁 → 账本引导/升级门 → 残留扫描 → 分类/动作 → 计划循环，见 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:414-488`（`doMigrate`）与 `:542-610`（`recoverResidues` / `resolveResidue`）。
- 纯决策表 `R0`–`R15` + `R_else`：`MigrationRecoveryClassifier.java`；唯一判定与动作：`core/MigrationRecoveryDecision.java:72-101`（`Action`）、`:148-151`（`isResumeSafe`）；账本形状不变式：`MigrationRecoveryShape.java`。
- `DIRTY` 全局终止：既有 `DIRTY` 行在计划循环前阻塞（`MigrationEngine.java:444-469`）；恢复判定不安全时立即条件更新为 `DIRTY` 并抛出（`:809-838`）。
- repair 选项的**生成**（不执行）：`core/RepairOption.java:17-22`（只有 `RESUME` / `COMPENSATE` / `MARK_APPLIED` / `REMOVE_FAILED`）、`:24-34`（四值可用性）、`RepairOptions.java`、`core/MigrationRecoveryGate.java:306-345`（账本可推导选项）、`:506-560`（模型/守卫精化）。`MigrationRecoveryGate.java:67-71` 明确「本阶段不执行任何 repair 动作」。
- `COMPENSATE` 在 WI7 一律不能是 `AVAILABLE`：`MigrationRecoveryGate.java:324-325`、`:557-559`（「before-image capture and the inverse registry are not available in this phase」）。
- 对既有 `DIRTY` 行的只读诊断候选：`core/MigrationRecoveryClassifier.java:166-175`（R15）、`:590-607`（`repairCandidate`，只诊断不执行）。

> 精确口径：WI7 **会**在 `migrate` 前导中执行决策表的安全动作（R2/R3/R12/R13/R14a：续跑单元、`ALREADY_SATISFIED`、收尾 `SUCCEEDED`/`ROLLED_BACK`）；它**不执行**任何 repair 子动作（补偿、标记已应用、对齐校验和、删除失败行），也没有 repair 公共入口。

### repair 入口与 repair 选项执行：不存在

- `MigrationEngine` 的公共命令只有 `migrate`（`MigrationEngine.java:407`）与 `rollback`（`:1696`）；没有 `repair`、`plan`、`validate`、`info`、`baseline`。
- `core/MigrationWriteEntryRegistry.java:128-132` 只登记了 `migrate` / `rollback` 两个命令；`:41` 明确「`repair` / `baseline` 等命令实现落地时加入」；反射覆盖测试见 `src/test/java/io/nop/db/migration/core/TestMigrationWriteEntryRegistry.java:32,45`。
- `repair` 选项只作为 `ARG_REPAIR_OPTIONS` 参数挂在 `ERR_DB_MIGRATION_MIGRATION_DIRTY` 上（`DbMigrationErrors.java:609-614`），没有任何消费者执行它们。
- `nop-runner/nop-cli-core` 没有 `repair` 子命令（只有 `CliGenMigrationCommand`）；命令面属 WI13。

### 补偿的账本面：状态与列已存在，执行面不存在

- 状态 token：`COMPENSATED`、`COMPENSATION_FAILED`：`ledger/LedgerStates.java:21-22`；变更级状态机边 `SUCCEEDED → COMPENSATED|COMPENSATION_FAILED`、`COMPENSATION_FAILED → COMPENSATED`：`ledger/LedgerStateMachine.java:68-72`。
- 列：`run_kind`（`_vfs/nop/db-migration/orm/app.orm.xml:110-111`）、`compensated_by_attempt`（`:130-131`）；生成实体字段：`entity/_gen/_NopDbMigrationChange.java:37-38`、`:77-78`、`:154`、`:184`。**没有 `before_image` 列**（整个 change 实体 `app.orm.xml:98-135`）。
- 写面只有「正向行已补偿/补偿失败」两个条件更新：`ledger/MigrationLedgerStore.java:463-493`（`markCompensated`）、`:503-537`（`markCompensationFailed`）；`rollback` 命令的逆操作执行使用它们：`MigrationEngine.java:1812-1828`。
- 账本**没有**：从 `FAILED`/`DIRTY` 分配补偿 attempt 的方法、删除 change 行的方法、按 repair 动作更新 history 的方法、对齐 checksum 的方法（`MigrationLedgerStore.java` 无 `delete` 相关方法；`beginRollback` 只接受 `SUCCEEDED`，`:250-278`）。

### 可逆性/原子性声明：已有，逆执行尚缺

- 每个 handler 静态声明 `guardKind` / `replayClass` / `atomicity` / `reversibility` / `inverseChangeType` / `beforeImageRequirement`：`api/ChangeDeclarations.java:21-26`、`:51-60`；`api/Reversibility.java:13-22`；`api/BeforeImageRequirement.java:14-19`。
- 18 个变更类型的声明表：`render/DefaultChangeContracts.java:57-113`（`declarations.put` 见 `:59-110`）。注册表强制 `IMPOSSIBLE` 与 `inverseChangeType` 恰好互斥：`core/MigrationHandlerRegistry.java:146-151`。
- `IMigrationChangeHandler` 契约里**没有**逆变更的渲染/执行方法（`IMigrationChangeHandler.java`）；逆注册表与 before-image 捕获属 WI11。

### 策略配置：设计已命名，代码未承载

- 设计已命名 `nop.db.migration.allow-destructive-rollback`（缺省 false）与 `nop.db.migration.capture-before-image`（`never` / `destructive` / `always`，缺省 `destructive`）：`ai-dev/design/nop-db-migration/01-architecture-baseline.md:316,318`。
- `MigrationContext` 的现有选项只有 parse mode / sql escape hatch / checksum validation / failFast / lock 相关（`core/MigrationContext.java:24-39`）；**没有** `allow-destructive-rollback`，也**没有** `capture-before-image`；`withJdbcTemplate` 的拷贝清单同样没有（`:199-218`）。
- 配置键的 CLI/启动接线属 WI9/WI13。

### 崩溃/故障注入的既有资产

- 子进程 + H2 文件库（`AUTO_SERVER`）的真实两进程崩溃测试：`src/test/java/io/nop/db/migration/core/TestCrashRecoveryTwoProcess.java`、`CrashRecoveryProcessHelper.java`；锁的两进程基线：`TestMigrationLockTwoProcess.java`、`TwoProcessMigrationHelper.java`。
- 账本写失败注入：`TestMigrationNonTransactionalUnit.java:398`（`CheckpointRecordingLedgerStore`）、`:447`（`FailingLedgerStore`）。
- 能力位强制 true 的测试 seam：`TestMigrationDdlTransactionMatrix.java:58-64`（Javadoc 声明）、`:265-290`（override 只改能力查询，不声称真 DDL 事务）。
- H2 的 `supportDdlTransaction` 显式为 `false`：`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/h2.dialect.xml:33-41`。
- `failOnError` 的既有钉子：`TestMigrationEngine.java:443`（`failOnError=false` 在 `FAILED` 后继续）、`TestMigrationNonTransactionalUnit.java:214`（`DIRTY` 即使 `failOnError=false` + `failFast=false` 也停止）、`TestMigrationEngine.java:182`（失败版本在 repair 前被拒绝）。

### 已修正的漂移

1. roadmap Current Baseline 的模块规模与「引擎只有 migrate/rollback」已被 WI2–WI7 超越（`nop-db-migration-v2-roadmap.md:17-24`）；本计划引用实测值。
2. WI7 计划起草时的基线 `214 / 26,685 / 56 类 477 @Test` 是 WI7 执行前测量；WI7 自己又新增了恢复/崩溃测试，当前工作区实测为 `224 / 29,543 / 60 类 601 @Test`。二者都是真实测量，只是时点不同；本计划只用当前值，并在执行时复验。
3. 任务简报「WI7 不执行任何 repair 动作」需要精确化：WI7 不执行 **repair 子动作**，但会执行恢复决策表的安全动作（见上）。

### Outdated Note

- `MigrationEngine` 的行号在 WI7 执行后已再次漂移（例如 WI7 计划里的 `:572-577` 现在对应 `prepareUnit` 的 `RUNNING` 拒绝在 `:1100-1111`）。本计划只登记此 Note，不做全局 re-anchor；执行时逐条复验本计划引用的锚点。

### 真正剩余的 gap（本 WI 的输入）

1. **没有 repair 入口**：引擎、CLI 都没有；`RepairOptions` 无法被执行。
2. **没有补偿执行器**：`IMigrationCompensator` 只是设计名字（`01-architecture-baseline.md:101`），代码中不存在；没有成功前缀逆序执行、没有逐条逆操作状态、没有补偿失败处理。
3. **失败处置仍是「有成功前缀就 `DIRTY`」**：`MigrationEngine.java:1471-1492` 固定 `succeeded > 0 ? DIRTY : FAILED`，没有尝试补偿。
4. **没有 before-image 消费契约**：没有列、没有提供者、没有「缺失时类型化失败」的边界。
5. **没有破坏性策略输入**：`allow-destructive-rollback` 只在设计里；自动补偿与显式补偿都无法判定。
6. **repair 需要的账本状态边仍封存**：history `FAILED/DIRTY → RUNNING/PENDING/SUCCEEDED`、change `RUNNING → PENDING` 都是 `UNSUPPORTED`（`LedgerStateMachine.java:62-66,79-80`）。
7. **没有 `repair` 审计事件**，也没有「无默认动作」的契约与测试。
8. **没有故障注入矩阵**：可补偿 / 不可补偿 / 补偿失败 / 后续迁移继续与否都无证据。

## Goals

- 交付引擎级 repair 决策入口：五个独立子动作、显式目标与显式确认、无默认、无全选；写命令持整轮锁并在 `MigrationWriteEntryRegistry` 登记。
- 交付补偿框架：`IMigrationRecovery` 决策/编排与 `IMigrationCompensator` 逆操作执行职责分离；只补偿失败迁移的成功前缀、稳定逆序、逐条状态、失败即 `DIRTY`、永不跨迁移。
- 交付可补偿性判定：`reversibility` + 逆操作来源 + before-image 可用性 + `allow-destructive-rollback`；每个拒绝都有类型化原因。
- 定义 before-image 消费契约（WI11 负责捕获与存储），缺失时响亮失败而不是静默跳过。
- 把失败处置接进非事务 DDL 路径：可补偿且策略允许 → 成功前缀补偿并记 `FAILED`（绝不记成功）；否则 `DIRTY`；`failOnError` 只控制后续迁移。
- 以故障注入矩阵覆盖四类结果，并给出端到端、接线、无静默跳过的 repo-observable 证据。
- 保持 H2 上的诚实边界：真 DDL 事务路径只用能力位覆盖，不声称真库证明；真库矩阵归 WI17。

## Non-Goals

- 不实现逆变更注册表、before-image 的捕获/存储/保留策略/账本列：WI11。
- 不扩展 `rollback` 命令（`--to/--count/--last/--dry-run`）或 `ROLLED_BACK` 生命周期：WI11。
- 不实现 `repair` 的 CLI 子命令、参数解析、退出码、`validate` / `info` / `baseline` / `fake` / out-of-order：WI13。
- 不实现 `plan` / dry-run / SQL 预览 / JSON 输出：WI14。
- 不修改事务协调器（WI5）、整轮锁（WI4）、恢复决策表（WI7）的既有契约；只在其上接线。
- 不修改 `migration.xdef`、账本 ORM 模型或 `_gen`；不新增 `before_image` 列（WI11 的 Protected Area 流程）。
- 不涉及 `ISchemaMetaProvider` / `ISchemaDiffProvider` 或 dbtool 元数据：整体归 WI19 / WI11。
- 不实现 EQL 数据面（WI18）；`eql` 变更的补偿按 `IMPOSSIBLE` 处理。
- 不新增指标名、事件 SPI 或审计框架：WI20；本 WI 只写结构化日志与账本行。
- 不更新 `docs-for-ai/` 的 db-migration owner doc：WI21。
- 不做多 querySpace 的 repair 编排（WI9/WI22）或真库方言矩阵（WI17）。
- 不重新裁决 G-3 / G-8（均已裁决 (a)）；不改变「禁止 blind replay」「补偿只限成功前缀」。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`：
  - `core/`：repair 决策入口与请求/结果契约、补偿决策与编排（`IMigrationRecovery` 的实现）、失败处置接线、`MigrationEngine` 的命令入口；
  - `ledger/`：repair 所需的显式状态迁移与条件更新（补偿 attempt 分配、终态写、删除失败 attempt 行、checksum 对齐）、状态机 repair-only 边；
  - `api/`：before-image 消费契约与补偿声明的只读消费（不新增用户模型属性）；
  - `render/` / `executor/`：只复用既有渲染与执行，不新增变更类型；
  - `DbMigrationErrors.java`：最小新增错误码；
  - `MigrationWriteEntryRegistry.java`：登记 repair。
- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`：repair 入口、五个子动作、补偿矩阵、失败处置、故障注入矩阵。
- `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/`：必要的迁移/回滚 fixture。
- `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §六/§7.5、`01-architecture-baseline.md` §六/§八：**仅当**执行发现契约需要澄清时原地同步；否则记录 `No owner-doc update required`。
- 本计划文件。

### Out Of Scope

- 逆注册表、before-image 捕获/存储、`rollback` 命令扩展、回滚账本（WI11）。
- CLI 命令面、`validate` / `info` / `baseline` / `fake` / out-of-order、配置键映射与退出码（WI13）。
- `plan` / dry-run / JSON（WI14）。
- 真库方言矩阵、能力位翻转（WI17）；EQL 数据面（WI18）。
- 指标、事件 SPI、审计框架（WI20）；`docs-for-ai/` owner doc（WI21）。
- 多 querySpace repair 编排（WI9/WI22）。

### Protected Area 判定

本计划在推荐决策下**不触碰受保护区域**：所有代码改动都在 `nop-db-migration` 模块内（roadmap 依赖矩阵 WI8 行「Protected Area：否」，`nop-db-migration-v2-roadmap.md:90`），不修改 `migration.xdef`、账本 `app.orm.xml` / `_gen`、`nop-orm` / `nop-dao` / `nop-xdefs` 或 `dialect.xdef`。

若执行中裁定要新增 `before_image` 账本列、修改 ORM 模型或配置模型，则本计划**升级为 Protected Area**（`model/*.orm.xml`，plan-first）：必须先改 roadmap 矩阵、列 `_gen` 重生成与引导自愈测试，并由 lead 重新裁定。执行者不得自行绕过。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`nop-db-migration-v2-roadmap.md:415-423`）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | 逆操作执行、账本读写全部经 `IJdbcTemplate`；可补偿性判定只经既有 `exists*` / `getTableMeta`（若有）。不使用 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`（WI3 双门禁保持绿）。 |
| **事务** | repair 的账本写入与逆操作执行在 `MigrationTransactionCoordinator.runSuspended` / `runUnit` 内，按 `supportDdlTransaction` 决定是否有单元事务（`MigrationTransactionCoordinator.java:162,177`）；不自行开连接、不 commit/rollback。 |
| **方言** | 只读 `IDialect` 的 `supportDdlTransaction` 能力位；不新增 `dialect.getName().toLowerCase()` 分支；不修改 `dialect.xdef`。 |
| **DDL 生成** | 逆操作作为普通变更模型经既有 `IMigrationRenderer` / handler / executor 渲染执行；补偿不手写 SQL、不复制渲染逻辑。 |
| **锁** | repair 是整轮命令写入口，复用 `MigrationEngine.withCommandLock`（`:345-405`）与租约续期/`LOCK_LOST` 边界；不自建锁、不绕过锁包装。 |
| **迁移文件解析** | repair 的目标迁移模型复用 `MigrationFileScanner` + `DslModelParser` + VFS/Delta 的解析结果，不另写 parser。 |
| **ORM 模型元数据** | 账本列名/类型全部来自 `MigrationLedgerModel`，不手写列清单。 |
| **错误码** | 全部失败经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`；不 bare `RuntimeException`、不静默跳过。 |
| **指标与时钟** | 时间戳/耗时用 `CoreMetrics`；不新增指标名（WI20）。 |

不涉及的行：**Schema diff**（`generate` 属 WI19）、**EQL**（本 WI 不执行 EQL；`eql` 变更声明为 `IMPOSSIBLE`，补偿不会执行它）。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。标注「已裁决」的引用 Gate/roadmap 结论；其余为「建议」，待 plan review / lead 裁定。默认全部为「建议」，除非引用已裁决结论。

### D1 repair 入口的形态、锁定与写入口登记

- **决策（建议）**：
  - 引擎层新增唯一的 repair 公共入口；它是**命令**，不是 `migrate` 的模式开关。
  - 一次调用**恰好一个**子动作：`RESUME` / `COMPENSATE` / `MARK_APPLIED` / `ALIGN_CHECKSUM` / `REMOVE_FAILED`。零个、多个、未知动作都是类型化用法错误。**没有默认动作**、没有交互式选择、没有 “repair all”、没有 “repair the first residue”。
  - **动作词表只定义一次**：`RepairOption.Kind` 扩展为五值（加 `ALIGN_CHECKSUM`），repair 请求、`RepairOptions`、错误参数共用；不得出现第二套 token。
  - **目标版本必须显式**：每个子动作都要求 `version`（包括 `ALIGN_CHECKSUM`）；不接受「最新 / 全部 / 第一个残留」。
  - 请求携带显式确认位：`MARK_APPLIED`、`REMOVE_FAILED`、`ALIGN_CHECKSUM` 必须确认；`COMPENSATE` 在需要破坏性逆操作时必须显式 `allow-destructive`；`RESUME` 至少要求显式版本与动作。确认位没有默认 true。
  - 固定执行顺序：整轮迁移锁 → querySpace 归一/主库 hint → 账本引导 + 升级 marker 门禁 → 只读残留扫描/分类（复用 WI7）→ 解析目标迁移模型 → 子动作前置校验 → 执行 → 写终态/审计 → 返回结构化结果。全程在 `withCommandLock` 包络内（`MigrationEngine.java:345-405`）。
  - repair 只处理**显式命名的版本**；扫描到的其他残留只报告、不修改、不执行迁移。repair 结束后命令返回，不进入迁移循环。
  - 公共入口必须在 `MigrationWriteEntryRegistry` 登记为 `COMMAND` 并写明理由（`MigrationWriteEntryRegistry.java:128-132` 的既有模式；`:41` 已预告）；`TestMigrationWriteEntryRegistry.java:45` 的反射覆盖会强制。
  - 返回值是结构化结果（动作、版本、源状态/终态、受影响 change id、是否破坏性、是否 fake、失败原因），不是裸 boolean；成功/失败/不适用可区分。
- **理由**：design 04 §7.5 明确每个动作显式参数、审计事件、不允许默认全选；design 04 §8.5 要求写命令持整轮锁并登记；design 01 §5.4 说 repair 子动作互相独立。
- **备选/被拒**：
  - `migrate --repair`：把修库动作藏进迁移命令，无法表达「只修不跑」，拒绝。
  - 默认 `--resume` 或按可用性自动选：修库不可逆，design 04 §十三明确拒绝「自动猜」。
  - CLI 先行：WI13 拥有命令面；WI8 只交付引擎 API，避免两套参数语义。

### D2 repair 子动作的前置、写面与终态

- **决策（建议）**：五个动作互相独立，按目标版本的 history 行状态判定；不满足即类型化 `REPAIR_NOT_APPLICABLE`（携带实际状态与允许集合），零写入。

| 动作 | 可调用状态 | 显式参数 | 关键前置 | 写面 | 终态 |
|---|---|---|---|---|---|
| `RESUME` | APPLY attempt 的 `RUNNING`（既有续跑单元，同一 attempt）或 `FAILED` / `DIRTY`（按设计边 `FAILED|DIRTY → RUNNING` 开新 attempt） | version | 模型与 change 身份一致、P1 checksum 一致、命令过滤匹配、候选可安全重放或满足 D15 的显式重试；`R__` 时 `repeatable=true`；`FAILED`/`DIRTY` 只执行决策表判定可安全重放的剩余变更 | `RUNNING`：同一 attempt 的 change 意图/结果行 + history 终态；`FAILED`/`DIRTY`：新 APPLY attempt（B2 分配器）从索引 0 覆盖完整 changeset 写 change 行，此前已成功变更只求值守卫并记 `ALREADY_SATISFIED`（不执行）+ history 终态；均不改回 `PENDING`、不删行 | `SUCCEEDED` 或 `DIRTY` |
| `COMPENSATE` | `DIRTY` 且 `attempt_kind=APPLY`（若已有先前补偿行，按 D6 的重入规则继续）；`RUNNING` / `ROLLING_BACK` 必须先经 `migrate` 恢复前导收口 | version；破坏性时 `allow-destructive` | 可补偿前缀（`SUCCEEDED` 行）> 0；每个前缀变更可补偿（D4）；失败变更已证明未执行（守卫 `UNSATISFIED` + `SINGLE_STATEMENT`）；未完成逆操作按 D6 的 RUNNING 逆操作规则处理；`rollback/impossible=true` 拒绝 | 新 ROLLBACK attempt（B2 分配器）的逆操作 change 行；正向行 `COMPENSATED` / `COMPENSATION_FAILED` + `compensated_by_attempt`；history 保持 `DIRTY`（D6） | `PENDING`（全部逆操作成功）或 `DIRTY`（部分成功/失败） |
| `MARK_APPLIED` | `DIRTY`（APPLY attempt） | version + confirm | 无 `RUNNING` change 行、无 `COMPENSATED` / `COMPENSATION_FAILED` 正向行、无未完成逆操作行、模型存在、显式确认数据库已是目标状态 | history `SUCCEEDED` + `fake=true`，清 error；change 行保持 | `SUCCEEDED`（fake） |
| `ALIGN_CHECKSUM` | 已有 history 行且状态 ∈ {`SUCCEEDED`, `FAILED`, `DIRTY`, `MARKED_RAN`} | version + confirm | 模型存在、算法已注册、存储值 ≠ 当前值 | history 的 checksum（checksumVersion 不变）；当前 APPLY attempt 的 `SUCCEEDED`/`ALREADY_SATISFIED` change 行单变更投影；不改 state/attempt/`compensated_by_attempt` | 状态不变 |
| `REMOVE_FAILED` | APPLY attempt 的 `FAILED` / `DIRTY` | version + confirm | 无 `RUNNING`、没有未补偿的 `SUCCEEDED` 行（`ALREADY_SATISFIED` 允许：未执行语句）、无 `COMPENSATION_FAILED`、无未完成逆操作行、显式确认数据库未受影响 | 删除该 attempt 的 APPLY 行与其补偿逆操作行；history 置 `PENDING` 并清 error，保留 version 与 attempt 序列 | `PENDING` |

- 任何其他状态：类型化拒绝，带状态与允许集合；不是空操作。
- 其他残留：只报告，不修改。
- **选项生成同步**：`MigrationRecoveryGate` 不再硬编码 `COMPENSATE` 恒不可用，按 D4 推导其可用性；`ALIGN_CHECKSUM` 只在 D13 条件成立时生成。`RepairOption(s)` 与 gate 是 Phase 1–3 的 Targets/Exit 项。
- **可重复迁移（`R__`）**：
  - 身份是 `R__<description>`；`beginApply` / 状态机调用传 `repeatable=true`（版本化迁移传 false）。
  - 所有 repair 动作只作用于当前 `apply_attempt`；更早的 apply attempt 只作审计，不补偿、不改写。
  - `RESUME`：`RUNNING` 走既有续跑单元；`FAILED`/`DIRTY` 开新 attempt。
  - `COMPENSATE`：仅 `DIRTY`；只补偿当前 `apply_attempt`。
  - `MARK_APPLIED` / `REMOVE_FAILED`：按上表状态。
  - `ALIGN_CHECKSUM`：对 `R__` 类型化拒绝——可重复迁移的 checksum 变化是重跑信号（design 02 §六），不是漂移。
  - Phase 1/2/3 各至少一个 `R__` 用例。
- 所有状态迁移只使用 design 01 §6.2 已列出的边：`DIRTY|FAILED → RUNNING`（resume）、`DIRTY → SUCCEEDED`（mark-applied）、`DIRTY → PENDING`（compensate）、`FAILED|DIRTY → PENDING`（remove-failed；`DIRTY → PENDING` 在设计图中标为 compensate，本计划把 remove-failed 作为同一目标边的显式替代动作，因为无成功前缀时 compensate 不可用）。**没有 `FAILED → SUCCEEDED`**，也没有任何 `→ ROLLING_BACK` 的 repair 边。
- **理由**：design 04 §7.5 的五行动作表；design 01 §6.2 的 repair 边与 §5.4。
- **备选/被拒**：
  - `MARK_APPLIED` 允许 `PENDING`：那是 `migrate --fake`（WI13）的语义，不是 repair，拒绝。
  - `REMOVE_FAILED` 在仍有未补偿成功前缀时可用：会丢证据并可能重复执行，design 04 §十三拒绝。
  - 多个动作一次执行：无法审计到单一意图，拒绝。

### D3 补偿框架的对象与职责（`IMigrationRecovery` / `IMigrationCompensator`）

- **决策（建议）**：
  - `IMigrationRecovery`（设计 `01-architecture-baseline.md:100`）= **决策与编排**：消费残留行、迁移模型、handler 声明与策略，判定「可补偿 / 不可补偿 / 需人工」，确定补偿顺序，调用补偿器，把结果映射为 history 终态、`RepairOptions` 与类型化错误。它**不执行 SQL、不写 change 行本身**。
  - `IMigrationCompensator`（`01-architecture-baseline.md:101`）= **逆操作执行**：对一条 history 行的一个正向 attempt，解析成功前缀的逆操作，按 before-image 消费契约检查证据，稳定逆序执行逆变更（同一渲染器/处理器/执行器），写每条逆操作的 change 行与正向行补偿标记，返回结构化结果（全部成功 / 在某变更不可补偿 / 在某变更失败）。它**不判定策略是否允许**（由 recovery 传入裁定），**永不跨迁移**。
  - WI7 的 `MigrationRecoveryGate` / `MigrationRecoveryClassifier` / `MigrationRecoveryDecision` / `MigrationRecoveryScan` 继续是唯一只读分类器；repair 复用，不另写第二套决策表。
- **理由**：design 01 §四的对象职责是规范性边界；把决策与执行混在一个类里无法分别测试「拒绝」与「失败」。
- **备选/被拒**：
  - 全部塞进 `MigrationEngine`：不可测试、职责混乱，拒绝。
  - 直接复用 `rollback` 命令：入口语义（`SUCCEEDED` 才可回滚）与失败前缀不同，会迫使 `rollback` 承担 repair 语义，拒绝。

### D4 可补偿性判定：reversibility + before-image + allow-destructive

- **决策（建议）**：对可补偿前缀（`SUCCEEDED` 行）中的每个变更，以下条件**全部**成立才可补偿；第一个不成立的条件给出类型化原因（change id/type、reversibility、缺失的证据）：

| # | 条件 | 判定 |
|---|---|---|
| 1 | handler 已注册且声明可读 | 否则不可补偿 |
| 2 | 有逆操作来源 | 显式 `<rollback>` 在稳定逆序位置有对应条目（当前可用）；或 handler 声明 `inverseChangeType` 且逆注册表可用（WI11）。都没有 → 不可补偿 |
| 3 | `EXACT` | 有来源即可补偿 |
| 4 | `CONDITIONAL` | 优先需要按其 `beforeImageRequirement`（STRUCTURE / DATA / STRUCTURE_AND_DATA）取得已捕获 before-image。没有 before-image 时，只有「显式 `<rollback>` + allow-destructive 生效值 true」才可通过（用户显式承担丢数据风险）；否则不可补偿。数据行永远只能来自 apply 时捕获 |
| 5 | `LOSSY` | 还需要 `allow-destructive-rollback` 生效值为 true |
| 6 | `IMPOSSIBLE` | 只有显式 `<rollback>` 时才是候选，且仍需要 `allow-destructive-rollback` 生效值为 true（保守：handler 无法证明逆操作无损）。`rollback/impossible=true` **永远拒绝**，即使 allow-destructive 生效 |
| 7 | 失败变更已裁定 | 其守卫 `UNSATISFIED` 且 `SINGLE_STATEMENT`（证明未执行）；否则不可补偿：自动路径置 `DIRTY`，显式 repair 以类型化错误拒绝且零写入（失败变更自身的逆操作属 `rollback`/WI11，不属成功前缀补偿） |

- **lead 2026-12-22 已裁决**：接受本表的保守规则；`allowDestructiveRollback` 加入 `MigrationContext`（缺省 false），因为它决定自动与显式补偿的可行性。repair 请求还可带显式 allow-destructive 参数，生效值为二者 OR。`captureBeforeImage` 策略与真实捕获归 WI11；**WI11 之前 `CONDITIONAL` 自动补偿不可用（保守）**：没有 before-image 时只剩「显式 `<rollback>` + allow-destructive」这一条路。
- **与 design 02 §七 的偏差（需 owner-doc 更新）**：design 02 §七 只写「`IMPOSSIBLE` 回滚直接拒绝」。本计划对 `repair --compensate` 允许「handler `IMPOSSIBLE` + 显式 `<rollback>` + allow-destructive 生效」；理由：显式 `<rollback>` 是用户声明的逆操作，且 G-8(a) 要求破坏性操作显式授权。`rollback` 命令与 `rollback/impossible=true` 不受此例外影响。Phase 3 的 Exit Criteria 含 design 02 §七 / 04 §6.2 的同步项。
- 每个拒绝原因都必须进入 repair 结果与阻塞错误参数，不允许空字符串。
- **理由**：G-8(a)；design 02 §七（`:147-168`，尤其 `:160-165`）；design 04 §6.2。
- **备选/被拒**：
  - 缺省允许破坏性逆操作：违反 G-8(a)，拒绝。
  - 从当前数据库重建 before-image：可能已被后续迁移改变，且自动补偿不允许，拒绝（design 02 §七）。
  - 把 `IMPOSSIBLE` 一律视为不可补偿：显式 `<rollback>` 是用户声明的逆操作，design 04 §6.2 允许；但保留 `allow-destructive` 要求。

### D5 补偿的范围、顺序、逐条状态与失败语义

- **决策（建议）**：
  - **范围**：恰好一个失败 APPLY attempt 的**可补偿前缀**（只含 `SUCCEEDED`；`ALREADY_SATISFIED` 显式跳过：它未执行语句、无需逆操作、状态不改写），**永不跨迁移**、永不补偿更早版本、永不补偿可重复迁移的更早 apply attempt（只补偿当前 `apply_attempt`）。
  - **顺序**：按 `change_order` 的稳定逆序（最高位置先执行）；逆操作与正向行按稳定逆序位置一对一配对，不因已补偿状态重新配对（与 `rollback` 的配对一致，`MigrationEngine.java:1782-1799`）。
  - **配对规则（B4）**：设正向行按序 `f[0..n-1]`、失败前缀成功行数 `p`、回滚 changeset 逆序 `inv[0..n-1]`，则 `inv[n-1-j] ↔ f[j]`（`j∈[0,p)`）。回滚 changeset 与正向 changeset 必须位置一一对应；计数不一致或配对位置缺失/不可渲染/类型不支持 → **类型化拒绝**（不得 warn 后继续），且在任何逆操作执行前零写入。
  - **逐条状态**：每条逆操作写自己的 change 行：`RUNNING` → `SUCCEEDED` / `FAILED`，带错误摘要与耗时，`run_kind=ROLLBACK`。
  - **正向行**：逆操作成功后写 `COMPENSATED` + `compensated_by_attempt`；失败时写 `COMPENSATION_FAILED`，**不写** `compensated_by_attempt`。
  - **失败即停**：任一逆操作 `IMPOSSIBLE` / 失败 / 被拒绝：立即停止，不再执行后续逆操作，history 置/保持 `DIRTY`，抛出类型化错误（携带失败 change id 与原因）。剩余正向行保持原状态，不删除、不改写成成功。
  - **可重入**：同一正向行的逆操作已 `SUCCEEDED` 时跳过；正向行已 `COMPENSATED` 时跳过；绝不重复执行。补偿失败后 history 仍是 `DIRTY` + `attempt_kind=APPLY`，重入由 `--compensate` 按 `apply_attempt` 查找既有补偿行继续，不需要新状态。
  - 逆操作是普通变更模型：同一渲染器、handler、执行器、账本；不做字符串反转。
- **理由**：design 04 §6.2（`:174-179`）；design 01 §八「补偿只限失败迁移的成功前缀」「补偿失败即 `DIRTY`」。
- **备选/被拒**：
  - 失败后继续补偿剩余项：会掩盖第一个失败并扩大数据风险，拒绝。
  - 删除正向行或逆操作行：丢失审计，design 04 §十三拒绝。
  - 在 apply attempt 内写逆操作行：change 主键 `(version, attempt, changeId)` 会冲突且 `compensated_by_attempt` 指向自身，拒绝（见 D6）。

### D6 补偿在账本中的运行身份与状态（lead 2026-12-22 已裁决）

- **决策（已裁决）**：不新增 history 状态，也不新增 design 01 §6.2 之外的边。
  - `repair --compensate` 执行期间：history 行**保持 `DIRTY`**；不进入 `ROLLING_BACK`，不引入 `COMPENSATING`。
  - 成功：全部逆操作成功后按设计既有的 `DIRTY → PENDING` 落终态；部分成功/失败：**保持 `DIRTY`**。
  - change 行：逆操作成功的正向行记 `COMPENSATED`，失败记 `COMPENSATION_FAILED`；不把失败写成成功。
  - 自动失败处置（D8）：补偿期间 history 保持 `RUNNING`，完成后走设计既有的 `RUNNING → FAILED`；同样不经过 `ROLLING_BACK`。
  - 若实现确需中间态做崩溃恢复：先更新 design 01 §6.2 并写明理由，再改；本计划不预授权。
- **运行身份（lead 2026-12-22 已裁决）**：history 的 `attempt` / `attempt_kind` **保持正向 APPLY attempt 不变**；补偿 attempt 只活在 change 行。
  - **所有新 attempt（APPLY、ROLLBACK、补偿）统一由同一分配器分配**：`max(history.attempt, 该版本已有 change 的最大 attempt) + 1`，条件更新且 0 行类型化冲突。当前 `beginApply` / `beginRollback` 使用 `expectedAttempt + 1`（`MigrationLedgerStore.java:206,231,254`），WI8 统一替换；分配后不得混用两套算法。
  - 逆操作行 `run_kind=ROLLBACK`、`attempt=补偿 attempt`、`apply_attempt=正向 attempt`；正向行保留 `apply_attempt`，只写 `compensated_by_attempt=补偿 attempt`。
  - 重入查找规则（按 `apply_attempt`）：取该 attempt 的正向行；已有补偿 attempt 取正向行 `compensated_by_attempt` 与该版本 `run_kind=ROLLBACK` 且 `apply_attempt` 相等的行的最大值。逐正向行：已 `COMPENSATED` → 跳过；配对逆操作在旧补偿 attempt 中已 `SUCCEEDED` 而正向未标记 → 只补写 `compensated_by_attempt`（不重复执行）；旧逆操作 `FAILED` → 在新 attempt 重试。
  - **旧逆操作 `RUNNING`（不是永久死局）**：先在新单元把该 `RUNNING` 逆操作行记 `FAILED`（原因 `crashed inverse`，审计可见）；再求值对应正向变更的守卫：`SATISFIED` → 正向行直接记 `COMPENSATED`（不执行逆操作）；`UNSATISFIED` 且单语句 → 在新 attempt 下重试该逆操作；`CONFLICT` / `UNKNOWN`（含 `guardKind=NONE`）→ 类型化拒绝、保留 `DIRTY`，错误中列出 `--mark-applied` / `--remove-failed` 可选动作。
  - 成功：以 `version + state=DIRTY + attempt=正向 attempt` 为 fencing 谓词写 `PENDING`（repair）；失败/部分成功：history 保持 `DIRTY`（只可条件更新 error 摘要）。自动补偿终态走既有 `RUNNING → FAILED`。
  - 复用既有 `markCompensated` / `markCompensationFailed`（`MigrationLedgerStore.java:463-493`、`:503-537`）；新增的是「分配补偿 attempt」「按 apply_attempt 读取既有补偿行」「终态写」等条件更新。
  - 崩溃：`repair` 路径 history 仍是 `DIRTY`（`attempt_kind=APPLY`），下一次 repair 可按上一条规则重入；自动路径 history 是 `RUNNING`（`attempt_kind=APPLY`），补偿行属于更高 attempt：若有 `RUNNING` 逆操作行，WI7 的形状检查判 `R1` 并落 `DIRTY`；若逆操作已全部成功但 history 终态未写，R12 不得收尾为 `SUCCEEDED`（D8 的崩溃窗口加固），也落 `DIRTY`。绝不 blind replay。
  - 不删除任何正向/逆操作行；不覆盖 `apply_attempt`。
  - **M4 owner-doc 例外**：设计 01 §5.3/§6.1 必须写入「repair 的补偿 attempt 只活在 change 行，history 保持 APPLY attempt」这一例外与理由；普通 `rollback` 命令的 history attempt 行为按设计不变。
- **理由**：lead 2026-12-22 裁定；design 01 §5.3 的回滚命名契约（`:139-141`）与 §6.1 身份契约；design 04 §6.3。
- **备选/被拒**：
  - 在失败 apply attempt 内写逆操作：主键冲突、语义混淆，拒绝。
  - 只标正向行不写逆操作行：失去逆操作审计与重入依据，拒绝。
  - 把 history attempt/attempt_kind 改成补偿 attempt：lead 2026-12-22 撤销并拒绝（会让后续 repair 的 APPLY 前置失效、二次 `--compensate` 无法重入）。
  - 新增 `COMPENSATING` 状态，或把补偿运行放进 `ROLLING_BACK` 的任何边：lead 已裁定不采纳；除非先更新 design 01 §6.2，否则不得实现。

### D7 repair 与恢复决策表 / `DIRTY` 的交互

- **决策（建议）**：
  - `migrate` 的自动前导只处理 `RUNNING` / `ROLLING_BACK`（R0–R14），遇到既有 `DIRTY` 一律 R15 阻塞；它**永不**修改 `DIRTY` / `FAILED`（现有 `MigrationEngine.java:444-469` 保持）。
  - `repair` 是唯一允许改变 `FAILED` / `DIRTY` 的命令。它先做只读扫描/分类并报告全部残留，但只修改显式命名的版本；其他残留保持原状。
  - repair 的补偿动作不经过 `ROLLING_BACK`：`--compensate` 期间 history 保持 `DIRTY`，成功后走设计既有的 `DIRTY → PENDING`（D6）。
  - 目标为 `RUNNING` 时只允许 `RESUME`；目标为 `ROLLING_BACK` 时 repair 不直接动作（先 `migrate` 让 WI7 收口成 `ROLLED_BACK` 或 `DIRTY`），避免两个命令竞争同一条运行。
  - `DIRTY` 的全局阻塞对 `migrate` 保持不变；repair 成功后，目标行变成 `PENDING` / `SUCCEEDED`，下一次 `migrate` 才继续。
  - repair 若把目标写回 `DIRTY`（补偿失败等），命令立即以类型化错误结束。
  - `--resume` 对 `DIRTY` 行使用 WI7 的 `repairCandidate`（`MigrationRecoveryClassifier.java:590-607`）重新分类，不接受旧结论。
- **理由**：design 01 §6.2「history 的 `FAILED` / `DIRTY` 复位只允许由显式的 `repair` 子动作执行」（`:213`）；design 04 §五。
- **备选/被拒**：
  - repair 也自动执行其他残留的恢复动作：会把「显式修一个」变成「隐式修全部」，无法审计，拒绝。
  - repair 后继续跑迁移循环：混淆「修库」与「执行」，拒绝。

### D8 失败处置与自动补偿（`migrate` 非事务路径）

- **决策（lead 2026-12-22 已裁决：接受）**：非事务 DDL 路径的单元失败且有成功前缀时，终态不再无条件 `DIRTY`（现状 `MigrationEngine.java:1471-1492`）：
  1. 失败变更记 `FAILED`，后续变更记 `SKIPPED`（保持现状）。
  2. 裁定失败变更：守卫 `UNSATISFIED` + `SINGLE_STATEMENT`（证明未执行）；否则 `DIRTY`。
  3. 判定成功前缀全部可补偿（D4）且策略允许；否则 `DIRTY`。
  4. 在独立挂起作用域执行补偿（D5/D6；补偿期间 history 保持 `RUNNING`）。成功：`SUCCEEDED` 前缀行 `COMPENSATED`（`ALREADY_SATISFIED` 保持），history 经既有 `RUNNING → FAILED` 记 `FAILED`（带错误摘要），**绝不记 `SUCCEEDED`**；失败：history `DIRTY`。
  5. history 为 `FAILED` 时：`failFast && failOnError` 抛错，否则继续下一条迁移。history 为 `DIRTY` 时：无论 `failOnError` / `failFast` 都抛错并停止。
- 事务路径失败不做补偿：单元事务已整体回滚（WI5/WI7 契约），history 仍按既有规则记 `FAILED`/交由恢复。
- design 04 §6.1 的返回 `COMPENSATED` 在账本中没有同名 history 状态；lead 已裁决映射为 `history=FAILED` + 成功前缀 change 行 `COMPENSATED` + 命令结果摘要，不新增 history 状态。备选 `PENDING` 会把失败迁移变成下一次自动重跑，拒绝。
- 自动路径没有确认位，也不得使用 repair-only 参数；它只用 `MigrationContext` 的策略。
- 未尝试补偿时必须把类型化原因写进错误/`RepairOptions`，不能静默。
- **崩溃窗口加固（Phase 4 必做）**：只要 `apply_attempt` 存在 `run_kind=ROLLBACK` 行，或正向行处于 `COMPENSATED` / `COMPENSATION_FAILED`，WI7 的恢复不得以 R12 把该 attempt 收尾为 `SUCCEEDED`，必须判 `DIRTY` 交 repair 重入。这是分类前置的收紧，不新增状态或边。

### D9 `failOnError` 的不可协商语义

- **决策（建议/钉住）**：
  - `failOnError` 只决定**该失败迁移之后是否继续执行后续迁移**；它不改变失败迁移自身的历史行、不把 `DIRTY` 改成 `FAILED`、不把失败迁移记成成功、不重跑失败迁移的剩余变更、不重置账本。
  - `failOnError=false` 只允许在失败迁移终态为 `FAILED`（干净失败或成功前缀已完全补偿）时继续；终态为 `DIRTY` 时永远停止。
  - `failFast` 是命令级开关；迁移头 `failOnError=false` 只对该迁移覆盖（现有 `MigrationEngine.java:1489-1491` 的语义保持）。
- **理由**：design 01 §八硬规则（`:263-269`）；design 04 §6.1（`:168-170`）。
- **备选/被拒**：用 `failOnError=false` 越过 `DIRTY`：会产生半完成数据库上的后续执行，拒绝；把失败迁移记录成 `SUCCEEDED` 以便继续：拒绝。

### D10 before-image 的消费契约（WI11 实现捕获）

- **决策（建议）**：
  - 账本当前没有 `before_image` 列（`app.orm.xml:98-135`）；捕获、列、上限、保留策略与 `capture-before-image` 配置全部归 WI11。WI8 只定义**消费契约**。
  - 契约按正向变更的账本身份（version、正向 apply attempt、change id）请求 before-image；结果是三值之一：**已捕获**（带声明种类 STRUCTURE / DATA / STRUCTURE_AND_DATA）、**未捕获**（类型化原因）、**不可读/损坏**（类型化失败）。绝不以 null/空串表示「不需要」。
  - 补偿**永不**为了取得 before-image 去读当前数据库；before-image 只能来自 apply 时捕获。
  - WI8 的生产缺省提供者是「before-image 存储不可用」的类型化失败，因此 `CONDITIONAL` 变更在 WI11 之前不会被自动补偿；测试用记录型提供者覆盖「可用 / 未捕获 / 损坏」三条路径。
  - 注入面：engine setter（若为公共方法，必须在 `MigrationWriteEntryRegistry` 登记为非命令）或包级测试 seam；接线验证必须证明 provider 被补偿器真实调用，而不只是注册。
  - before-image 内容永不进入日志、错误消息或指标。
- **理由**：G-8(a)；design 02 §七（`:160-165`）；design 04 §6.2、§十一。
- **备选/被拒**：
  - 本 WI 顺手加列并捕获：越界且触碰 Protected Area，拒绝。
  - 复用 `error_message` CLOB：语义混叠、敏感数据边界不清（WI7 D9 已拒绝），拒绝。
  - 缺失时静默当作「不需要」：会把不可逆当可逆，拒绝。

### D11 与 WI5 / WI7 / WI11 / WI13 / WI20 的职责边界

- **决策（建议）**：
  - **WI5（事务）**：不修改协调器；补偿的账本写入与逆操作按能力位走 `runSuspended`（false）或 `runUnit`（true），不自行开事务、不 commit/rollback。
  - **WI7（恢复）**：复用残留扫描、决策表、`RepairOptions`、续跑单元；WI8 只新增「执行 repair 动作」，不另写决策表、不改变 `DIRTY` 全局门。
  - **WI11（逆执行/回滚）**：拥有逆注册表、before-image 捕获/存储、`rollback` 命令与 `ROLLED_BACK` 生命周期；WI8 拥有补偿的消费契约与执行、repair 入口。WI8 的生产逆操作来源只有显式 `<rollback>`；WI11 交付后自动可用逆注册表。
  - **WI13（命令面）**：拥有 CLI 子命令、参数解析、退出码、`validate`/`info`/`baseline`/`fake`/out-of-order 与配置键映射；WI8 只交付引擎 API 与类型化错误。
  - **WI20（可观测性）**：WI8 只写结构化日志与账本行，不新增指标名/事件 SPI。
  - **WI9（入口）**：启动 bean 不自动执行 repair；repair 只由显式调用触发。
- **理由**：roadmap 依赖矩阵（`nop-db-migration-v2-roadmap.md:90-95`）；各 WI 的行边界。
- **备选/被拒**：把 CLI 一起做进 WI8：违反 WI13 的命令面归属，且会与 WI9 的入口工作重叠，拒绝。

### D12 审计事件与可观测性

- **决策（建议）**：
  - 每次 repair 调用产生一条结构化审计日志，至少含：action、version、attempt、compensationAttempt（补偿时）、源状态、终态、受影响的 change id、是否破坏性、是否 fake、确认位、checksum 变更前后值、installedBy。禁止记录数据值、before-image 内容、连接串或凭据。
  - 自动失败处置的补偿写同一组字段（action=`auto-compensate`、可补偿前缀数、结果、change ids、终态）；失败 WARN。
  - 账本行本身是持久审计：逆操作行、`compensated_by_attempt`、history 终态与 error 摘要。
  - 成功 INFO、拒绝/失败 WARN（并抛出带错误码与参数的类型化异常）。
  - 不新增指标名或事件 SPI（WI20）。
  - 测试用日志捕获断言：审计行包含 action+version；不含 before-image/数据值。
- **理由**：design 04 §九；AGENTS 错误处理两级策略。
- **备选/被拒**：本 WI 自建事件 SPI：与 WI20 重复，拒绝。

### D13 `--align-checksum` 的语义

- **决策（建议）**：
  - 它是 repair 动作，但不要求存在残留：history 行存在、状态 ∈ {`SUCCEEDED`, `FAILED`, `DIRTY`, `MARKED_RAN`}、模型存在、存储的 checksum 与当前模型不一致（`prepareUnit` 抛 `CHECKSUM_MISMATCH` 的唯一出口，`MigrationEngine.java:1068-1077`）。
  - 用**已存 checksumVersion** 重算（按存储版本，不回落最新算法）；未注册或 `LEGACY_UNKNOWN` → 类型化拒绝。
  - **只写 checksum 值，checksumVersion 保持不变**；本 WI 不提供版本升级。将来若升级必须显式选项 + 理由 + 审计，不得默认。
  - 写面：history checksum 总是更新；当前 APPLY attempt 的 `SUCCEEDED` / `ALREADY_SATISFIED` change 行更新单变更投影；`FAILED` / `SKIPPED` 行**不更新**（保留失败证据）；`RUNNING` 行整体拒绝；逆操作行不触碰。
  - 无 APPLY change 行（baseline / 导入 / `MARKED_RAN`）：只写 history checksum，不伪造 change 行。
  - 拒绝：无 history 行、无模型、算法未注册/legacy、已相等（类型化 no-op）、状态 `RUNNING` / `ROLLING_BACK` / `ROLLED_BACK`、可重复迁移（`R__` 的 mismatch 是重跑信号，D2）。
  - 对齐后 `validate` 不再报 `CHECKSUM_MISMATCH`（WI13 的测试消费）。
- **理由**：design 04 §7.5；design 02 §六（`:137-145`）；design 01 §十「没有关闭 A7 失败的开关」。
- **备选/被拒**：
  - 只对齐 history 不对齐 change 行：诊断会长期显示旧值；本计划建议两者都对齐。
  - 自动对齐：违反显式修复，拒绝。

### D14 `--remove-failed` 的证据删除政策

- **决策（建议）**：
  - 只在「该 attempt 没有未补偿的数据库效果」时允许：无 `RUNNING`；所有 `SUCCEEDED` 正向行必须是 `COMPENSATED`；`ALREADY_SATISFIED` 允许（未执行语句）；无 `COMPENSATION_FAILED`；无未完成逆操作行。
  - 必须显式 confirm「数据库未受影响」。
  - 写面：删除该 history attempt 的 APPLY change 行以及补偿它们的逆操作行，history 置 `PENDING`、清 error，保留 version 行与 attempt 序列（下一次 `beginApply` 继续递增）。
  - 审计记录被删除行的身份与旧 error 摘要。
  - 不删除 history 行，不碰其他 attempt。
- **理由**：design 04 §7.5；design 01 §6.2 `FAILED → PENDING: repair --remove-failed`；design 04 §十三拒绝「失败后删除失败行、从头重跑」的**自动**做法，`--remove-failed` 是显式、受限、可审计的例外。
- **备选/被拒**：
  - 删除整条 history 行：丢失 attempt 序列与审计，拒绝。
  - 保留 change 行只改 history：旧的 `RUNNING` 行会毒化后续恢复，拒绝。
  - 在仍有未补偿的 `SUCCEEDED` 效果时删除：会把已执行效果从账本抹掉，拒绝。

### D15 `--resume` 的续跑、显式重试与 R12 边界（R9）

- **决策（建议）**：
  - 状态分流（lead 裁定）：`RUNNING` 走 WI7 的既有续跑单元（同一 attempt）；`FAILED`/`DIRTY` 按设计边开新 APPLY attempt（B2 分配器，`repeatable` 按 `R__`），只对决策表判定可安全重放的剩余变更执行，不可安全则拒绝。
  - **新 APPLY attempt 的写面（B1）**：一律从索引 0 写完整 changeset 的 change 行；此前已成功的变更只做守卫求值并记 `ALREADY_SATISFIED`，不执行语句；不得从「第一个非成功位置」开始。
  - R3：先把旧 `RUNNING` change 行记 `ALREADY_SATISFIED` 再进入新 attempt（或由新 attempt 的守卫求值覆盖）。
  - **R12（attempt 已完整）**：`--resume` 不写任何行、不新开 attempt。`DIRTY` 只报告并要求显式 `--mark-applied`；`FAILED` 只报告并要求显式 repair 决策（`--remove-failed` 或人工裁定），不得自行 `DIRTY → SUCCEEDED`，也不得产生空 attempt。
  - 对 `RUNNING` 变更只在以下全部成立时重试：守卫 `UNSATISFIED`、`SINGLE_STATEMENT`、`replayClass` 为 `GUARDED`（或未来有证据的 `REPLAY_SAFE`）、`supportDdlTransaction=false`、没有更晚的已开始变更、模型身份与 checksum 一致、迁移未被过滤。
  - 执行前**重新**求值守卫：`SATISFIED` → 记 `ALREADY_SATISFIED` 不执行；仍 `UNSATISFIED` → 恰好执行一次；失败 → change `FAILED`、后续 `SKIPPED`、history `DIRTY`。
  - 拒绝：`MULTI_STATEMENT`、`guardKind=NONE`、`NON_REPLAYABLE`/`MANUAL`、`CONFLICT`/`UNKNOWN`、true 方言、ROLLBACK attempt、模型不一致、P1 checksum 不一致、被过滤。
  - 这是**唯一**的重试入口；`migrate` 的自动恢复仍不重试（WI7 lead 裁定保持）。
- **理由**：design 04 §五（`:133`：「可安全重试只在显式 repair 入口成立」）；WI7 计划 Deferred「自动重试（R9）」的 successor 是 WI8（`2667-wi7-checkpoint-recovery-decision-table.md:705-711`）。
- **备选/被拒**：在自动恢复中重试：WI7 已裁定不做，拒绝；无守卫也重试：无重放证据，拒绝。

## Execution Plan

> **Phase 依赖是硬约束**：Phase 1 是入口与 `--resume`；Phase 2（账本型动作）与 Phase 3（补偿）都依赖 Phase 1 的请求/审计/前置框架；Phase 3 与 Phase 2 共享 repair 分派文件，因此按顺序执行而不是并行；Phase 4（失败处置接线）依赖 Phase 3 的补偿执行；Phase 5（故障注入矩阵与收口）依赖 Phase 1–4 全部 Exit Criteria 为 `[x]`。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把 Status 改为 `completed`。

### Phase 1 - repair 决策入口、请求契约与 `--resume`

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（`MigrationEngine` 的新命令入口、repair 请求/结果、恢复复用）、`MigrationLedgerStore.java`（统一 attempt 分配器）、`RepairOption.java`、`RepairOptions.java`、`MigrationRecoveryGate.java`、`MigrationWriteEntryRegistry.java`、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/`（新增 `TestRepairEntry`、`TestRepairResume`，更新 `TestMigrationWriteEntryRegistry` / `TestMigrationLedgerStateMachine`）

- Item Types: `Feature | Decision | Proof`

- [x] `Feature`：引擎级 repair 入口：恰好一个子动作、显式 version、显式确认位、无默认；零/多/未知动作是类型化用法错误。
- [x] `Feature`：repair 作为整轮命令写入口：`withCommandLock` → 账本引导/升级门禁 → 只读残留扫描/分类 → 目标模型解析 → 前置校验 → 执行 → 审计；其他残留只报告不修改。
- [x] `Feature`：在 `MigrationWriteEntryRegistry` 登记为 `COMMAND` 并写明理由；反射覆盖测试通过。
- [x] `Feature`：统一 action 词表：`RepairOption.Kind` 加 `ALIGN_CHECKSUM`（五值），repair 请求复用该枚举；`MigrationRecoveryGate` 不再硬编码 `COMPENSATE` 恒不可用（可用性推导在 Phase 3 完成）。
- [x] `Feature`：`RESUME`：`RUNNING` 走 WI7 既有续跑单元（同一 attempt）；`FAILED`/`DIRTY` 按设计边开新 APPLY attempt（`R__` 传 `repeatable=true`），只执行决策表判定可安全重放的剩余变更；不安全则类型化拒绝且零写入。新 attempt 从索引 0 覆盖完整 changeset；此前已成功变更只做守卫求值并记 `ALREADY_SATISFIED`，不执行（B1）。
- [x] `Feature`：统一 attempt 分配器（B2）：APPLY / ROLLBACK / 补偿都用 `max(history.attempt, 该版本已有 change 的最大 attempt) + 1`，条件更新且 0 行类型化冲突；替换 `beginApply` / `beginRollback` 的 `expectedAttempt + 1`。
- [x] `Decision`：R12（attempt 已完整）不自行收尾：`DIRTY` 只报告并要求显式 `--mark-applied`；`FAILED` 不产生空 attempt，只报告并要求显式 repair 决策（M5）。
- [x] `Feature`：`RESUME` 的显式重试（D15）：仅 `UNSATISFIED` + 单语句 + `GUARDED`/`REPLAY_SAFE` + false 方言 + 无后续已开始变更；执行前重新求值守卫，恰好执行一次。
- [x] `Decision`：启用设计 §6.2 已有的 repair 边 `DIRTY|FAILED → RUNNING`（仅供 `--resume`），普通命令仍走 `UNSUPPORTED` 拒绝。
- [x] `Decision`：本 Phase 只注册 `RESUME`；其余动作 token 按未知动作类型化拒绝（不写「TODO/未实现」占位分支）。Phase 2/3 注册后，同一 token 变为可用动作。
- [x] `Feature`：repair 审计日志（D12）。
- [x] `Proof`：`TestRepairEntry`：无动作/多动作/未知动作（固定 token `NO_SUCH_ACTION`）/无版本 → 类型化错误且零账本写入、零 DDL；repair 持整轮锁（记录型锁）；其他残留不被修改。
- [x] `Proof`：`TestRepairResume`：`RUNNING` 走既有单元；`DIRTY`/`FAILED` 开新 attempt 且可安全续跑 → `SUCCEEDED`；不安全（多语句/无守卫/`UNKNOWN`/`CONFLICT`/数据变更/`sql`/true 方言/模型不一致/P1 checksum）→ 类型化拒绝且零写入；显式重试恰好执行一次；自动前导不重试（同一场景下 `migrate` 仍判 `DIRTY`）；`R__` 用例断言 `repeatable=true` 与新 attempt。
- [x] `Proof`：B1 回归：resume 中途崩溃后再次续跑 → 不重复执行、不越位（探针计数与 change_order 断言）。
- [x] `Proof`：M5：`DIRTY` + attempt 已完整 → 只报告并提示 `--mark-applied`，零写入；`FAILED` + attempt 已完整 → 不产生空 attempt，零写入。
- [x] `Proof`：B2：补偿后下一次 `migrate` 的 attempt 跳号（max+1），`loadChanges` 不混合 APPLY/ROLLBACK 行。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] repair 是已登记的整轮命令写入口，且在运行时确实被公共入口调用（记录型锁/事件序断言）。
- [x] 恰好一个子动作 + 显式版本：缺动作、多动作、未知动作、缺版本都有类型化错误，且零账本写入、零业务语句。
- [x] `RESUME` 正例与全部不安全负例有测试；不安全时零写入、history 状态不变。
- [x] `RESUME` 按状态分流：`RUNNING` 不新增 attempt；`FAILED`/`DIRTY` 开新 attempt；`R__` 用例覆盖 `repeatable=true`。
- [x] B1：新 attempt 从索引 0 覆盖完整 changeset；resume 中途崩溃后再次续跑不重复执行、不越位。
- [x] B2：所有新 attempt 走同一分配器；补偿后下一次 `migrate` 跳号且 `loadChanges` 不混合 run kind。
- [x] M5：`DIRTY` 完整 attempt 不自行 `DIRTY → SUCCEEDED`；`FAILED` 完整 attempt 不产生空 attempt。
- [x] 显式重试恰好执行一次，且同一场景在 `migrate` 自动恢复中不重试（两条入口对照）。
- [x] action 词表只有一处定义（五值）；`RepairOption(s)` 编译通过且无第二套 token。
- [x] **端到端验证**：`migrate` 失败产生 `DIRTY` → `repair --resume` → 终态（`SUCCEEDED` 或 `DIRTY`）→ 下一次 `migrate` 行为可断言。
- [x] **接线验证**：repair 入口调用 WI7 分类器/续跑单元，而不是测试直接调用内部方法。
- [x] **无静默跳过**：每个拒绝分支都抛类型化错误；不存在返回 null/false 当作正常的 repair 分支。
- [x] `No owner-doc update required`（若前置与 design 04 §7.5 不一致，则同步 §7.5）。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 2 - 账本型 repair 动作（`--mark-applied` / `--align-checksum` / `--remove-failed`）

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/`（`LedgerStateMachine`、`MigrationLedgerStore`）、`core/`（repair 分派、`MigrationRecoveryGate` 的选项生成）、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/`（新增 `TestRepairLedgerActions`，更新 `TestMigrationLedgerStateMachine`）
Split Note: 本 Phase 含三个独立账本动作；若执行时范围过宽，可经 lead 裁定拆为 successor plans（每个动作独立收口）。不拆分时三者共同在本计划收口。

- Item Types: `Feature | Decision | Proof`

- [x] `Feature`：`MARK_APPLIED`：`DIRTY` + confirm → history `SUCCEEDED` + `fake=true`；拒绝 `RUNNING` 正向 change 行/有补偿证据/未完成逆操作行/未确认。
- [x] `Feature`：`ALIGN_CHECKSUM`：version + confirm → 按**已存** checksumVersion 重算并只写 checksum（版本不变）；history 总是更新，当前 APPLY attempt 的 `SUCCEEDED`/`ALREADY_SATISFIED` 行更新，`FAILED`/`SKIPPED` 行保留；无 APPLY 行/`MARKED_RAN` 只写 history；拒绝 `R__`/无行/无模型/算法未注册或 legacy/已相等/运行中（D13）。
- [x] `Feature`：`REMOVE_FAILED`：无未补偿效果 + confirm → 删除该 attempt 的 APPLY 行与补偿逆操作行并把 history 置 `PENDING`；拒绝 `RUNNING`/未补偿已执行行/`COMPENSATION_FAILED`/未完成逆操作行。
- [x] `Feature`：`ALIGN_CHECKSUM` 的选项生成：`MigrationRecoveryGate` 在 D13 条件成立时产出该选项，否则不产出（与 repair 请求共用同一动作词表）。
- [x] `Decision`：在 `LedgerStateMachine` 启用设计 §6.2 已有的 repair 边（`DIRTY → SUCCEEDED`、`FAILED|DIRTY → PENDING`；`DIRTY|FAILED → RUNNING` 已由 Phase 1 启用）；**不新增** `FAILED → SUCCEEDED` 或任何 `→ ROLLING_BACK` 边；普通 `migrate`/`rollback` 仍走 `UNSUPPORTED` 拒绝。
- [x] `Proof`：每个动作正例 + 至少三个负例（状态不允许、确认缺失、有执行证据/算法未注册/已相等）；`MARK_APPLIED` 必须有「存在 `RUNNING` change 行 → 类型化拒绝」负例。
- [x] `Proof`：`MARK_APPLIED` 零业务语句（探针计数 0）；`ALIGN_CHECKSUM` 不改变 state/attempt/checksumVersion；`REMOVE_FAILED` 后下一次 `migrate` 可从 `PENDING` 开始。
- [x] `Proof`：`R__` 用例：`MARK_APPLIED` / `REMOVE_FAILED` 正例；`ALIGN_CHECKSUM` 对 `R__` 类型化拒绝（mismatch 是重跑信号）。
- [x] `Proof`：repair-only 边不可从普通命令到达（`migrate`/`rollback` 仍类型化拒绝）。
- [x] `Proof`：重复调用第二次是类型化 no-op 拒绝，不是静默成功。

Exit Criteria:

- [x] 三个动作各有正例与负例；所有拒绝零写入。
- [x] `MARK_APPLIED` 只改账本（无 DDL/DML 探针执行）。
- [x] `ALIGN_CHECKSUM` 后校验和不再不匹配，且状态/attempt 未变。
- [x] `ALIGN_CHECKSUM` 保持 checksumVersion 不变；无 APPLY 行、`MARKED_RAN`、`FAILED`/`SKIPPED` 行的写面与 D13 一致。
- [x] `REMOVE_FAILED` 后目标 attempt 无 APPLY 行、其补偿逆操作行已删除、history 为 `PENDING`、其他 attempt 不受影响。
- [x] `MARK_APPLIED` 在存在 `RUNNING` change 行时被拒绝；`R__` 三个动作语义有测试。
- [x] repair-only 状态边在普通命令中仍被拒绝。
- [x] **端到端验证**：`CHECKSUM_MISMATCH` → `repair --align-checksum` → `migrate` 不再因校验和失败；`DIRTY` → `repair --mark-applied` → `migrate` 跳过该版本。
- [x] **接线验证**：三个动作经由同一 repair 公共入口分派，不是测试直接调用账本方法。
- [x] **无静默跳过**：已相等/已应用/有执行证据都抛类型化错误。
- [x] `No owner-doc update required`：`01-architecture-baseline.md` §6.2 已列出本次启用的三条边（`DIRTY → SUCCEEDED` = mark-applied、`FAILED → PENDING` = remove-failed、`DIRTY → PENDING` = compensate/remove-failed 同一目标边），代码只是启用既有设计边，设计文本无需修改。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 3 - 补偿框架与 `--compensate`（before-image 消费契约）

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`（before-image 消费契约、只读声明）、`core/`（补偿决策与执行、`MigrationContext`、`MigrationRecoveryGate`）、`ledger/`（补偿 attempt 与终态写）、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/`（新增 `TestCompensationFramework`）

- Item Types: `Feature | Decision | Proof`

- [x] `Feature`：`IMigrationRecovery` 决策/编排与 `IMigrationCompensator` 执行分离（D3）；不另写决策表。
- [x] `Feature`：逐变更可补偿性判定（D4）：handler、逆操作来源、reversibility、before-image、allow-destructive、失败变更裁定；每个拒绝带类型化原因。
- [x] `Feature`：逆操作来源：显式 `<rollback>` 按稳定逆序位置配对；逆注册表缺失时类型化 `NEEDS_EXTERNAL_EVIDENCE`（WI11 接入）。
- [x] `Feature`：配对算法（B4）：设正向行按序 `f[0..n-1]`、失败前缀成功行数 `p`、回滚 changeset 逆序 `inv[0..n-1]`，则 `inv[n-1-j] ↔ f[j]`（`j∈[0,p)`）；回滚 changeset 与正向 changeset 必须位置一一对应，**计数不一致类型化拒绝**（不得 warn 后继续），在任何逆操作执行前零写入。
- [x] `Feature`：`ALREADY_SATISFIED` 显式跳过（B3）：配对位置仍消耗，但不执行逆操作、不改写该行状态；它不属于需要补偿的成功行。
- [x] `Feature`：before-image 消费契约（D10）：三值结果、生产缺省类型化失败、测试记录型提供者；永不读当前库重建、永不记日志。
- [x] `Feature`：before-image provider 的注入面（D10）：engine setter（若为公共方法，必须在 `MigrationWriteEntryRegistry` 登记为非命令）或包级测试 seam；接线测试必须证明 provider 被补偿器真实调用。
- [x] `Feature`：补偿执行（D5/D6）：新 ROLLBACK attempt 只写 change 行（history attempt/attempt_kind 不变）、逆序、逐条逆操作状态、正向行补偿标记、失败即 `DIRTY` 并停止、可重入（按 `apply_attempt` 查找已有补偿行）。
- [x] `Feature`：`MigrationContext` 的 `allow-destructive-rollback` 策略（缺省 false），repair 请求可显式覆盖为 true；`capture-before-image` 不在本 WI。
- [x] `Feature`：`MigrationContext.withJdbcTemplate` 的拷贝清单同步该策略字段；单测断言副本携带该值且修改副本不影响原对象。
- [x] `Feature`：`repair --compensate` 的前置/终态（D2）。
- [x] `Feature`：`MigrationRecoveryGate` 的 `COMPENSATE` 可用性按 D4 推导（`AVAILABLE` / `REQUIRES_CONFIRMATION` / `NEEDS_EXTERNAL_EVIDENCE` / `UNAVAILABLE`），不再固定为 `NEEDS_EXTERNAL_EVIDENCE`。
- [x] `Decision`：补偿运行期间 history 保持 `DIRTY`；全部逆操作成功后走设计既有的 `DIRTY → PENDING`，部分成功/失败保持 `DIRTY`（D6 已裁决）；不新增状态或边。
- [x] `Proof`：可补偿成功（每条 `SUCCEEDED` 正向行 `COMPENSATED` + `compensated_by_attempt`，每条逆操作 `SUCCEEDED`；`ALREADY_SATISFIED` 行保持原状）。
- [x] `Proof`：不可补偿原因矩阵（`IMPOSSIBLE`、`CONDITIONAL` 无 before-image、`LOSSY` 无 allow-destructive、无逆操作来源、失败变更可能已执行）→ 类型化拒绝或 `DIRTY`，逆操作执行计数 0。
- [x] `Proof`：补偿失败（逆操作 SQL 失败）→ 该逆操作 `FAILED`、对应正向行 `COMPENSATION_FAILED` 且无 `compensated_by_attempt`、后续正向行不变、history `DIRTY`、后续逆操作执行计数 0。
- [x] `Proof`：RUNNING 逆操作行三分支（M3）：先把该行记 `FAILED`（原因 `crashed inverse`）；守卫 `SATISFIED` → 正向行记 `COMPENSATED` 且零执行；`UNSATISFIED` + 单语句 → 新 attempt 重试；`CONFLICT`/`UNKNOWN`（含 `guardKind=NONE`）→ 类型化拒绝、保留 `DIRTY`、错误列出 `--mark-applied` / `--remove-failed`。
- [x] `Proof`：可重入（第二次 `--compensate` 不重复执行已完成逆操作）、不跨迁移（更早版本行不变）。
- [x] `Proof`：`R__` 用例：只补偿当前 `apply_attempt`，更早 attempt 行不变。
- [x] `Proof`：配对计数不一致（回滚 changeset 少于/多于正向 changeset）→ 类型化拒绝、零逆操作执行。
- [x] `Proof`：before-image 可用/未捕获/损坏三条路径；日志捕获断言不含内容。
- [x] `Proof`：provider 接线：记录型 provider 在补偿过程中被调用（不是只注册未使用）。
- [x] `Proof`：破坏性逆操作在 `allow-destructive` 未生效时被拒绝，生效时执行。

Exit Criteria:

- [x] 成功补偿后：每条 `SUCCEEDED` 前缀正向行 `COMPENSATED`、`compensated_by_attempt` = 补偿 attempt、逆操作行逐条 `SUCCEEDED`、`ALREADY_SATISFIED` 行保持、history 为裁定终态。
- [x] 任一不可补偿原因都有测试；拒绝时零逆操作执行、零正向行改写。
- [x] 补偿失败即停：后续逆操作零执行、history `DIRTY`、错误携带失败 change id。
- [x] 状态机与 design 01 §6.2 对照：没有新增状态，也没有 `→ ROLLING_BACK` 等设计之外的边；普通 `migrate`/`rollback` 仍拒绝 repair 边。
- [x] 重入不重复执行；更早迁移的行完全不变。
- [x] `R__` 用例通过：只补偿当前 `apply_attempt`；`repeatable=true` 传给状态机。
- [x] before-image 缺失是类型化失败，不是静默跳过；日志不含 before-image/数据值。
- [x] provider 被真实调用（接线验证）；若新增公共 setter，写入口登记覆盖测试通过。
- [x] `withJdbcTemplate` 拷贝策略字段的单测通过。
- [x] `MigrationRecoveryGate` 的 `COMPENSATE` 可用性按证据推导，有 `AVAILABLE` / `UNAVAILABLE` / `NEEDS_EXTERNAL_EVIDENCE` 至少三类断言。
- [x] `LOSSY`/`IMPOSSIBLE` 的破坏性补偿必须显式允许。
- [x] **端到端验证**：构造失败前缀 → `repair --compensate` → 账本与数据库效果一致 → 下一次 `migrate` 可重跑。
- [x] **接线验证**：repair/recovery 确实调用补偿器（探针/记录型断言），不是只存在一个未被调用的类。
- [x] **无静默跳过**：每个前缀变更要么被补偿，要么给出类型化原因并停止。
- [x] `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.3/§6.1 已写入 M4 的例外与理由（repair 的补偿 attempt 只活在 change 行，history 保持 APPLY attempt；普通 `rollback` 不变）。
- [x] `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §6.2 与 `01-architecture-baseline.md` §6.2 已按最终状态语义同步。
- [x] `ai-dev/design/nop-db-migration/02-migration-model.md` §七 / `04` §6.2 已写明 M6 的例外（`rollback` 对 `impossible=true` 永远拒绝；`repair --compensate` 仅对 handler `IMPOSSIBLE` + 显式 `<rollback>` + allow-destructive 允许）及理由；除 M4 的必需更新外，其余 owner doc 若无变化明确写 `No owner-doc update required`。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。

### Phase 4 - 失败处置接线与 `failOnError`

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`（非事务单元失败路径）、`core/`（失败处置策略）、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/`（新增 `TestFailureDisposition`，更新 `TestMigrationNonTransactionalUnit` / `TestMigrationEngine`）

- Item Types: `Feature | Decision | Proof`

- [x] `Feature`：非事务单元失败且有成功前缀时先裁定再写终态（D8）：可补偿且策略允许 → 补偿；否则 `DIRTY`。
- [x] `Feature`：终态映射：补偿成功 → history `FAILED`（`SUCCEEDED` 前缀行 `COMPENSATED`，`ALREADY_SATISFIED` 保持，绝不 `SUCCEEDED`）；补偿失败或不可补偿 → `DIRTY`。
- [x] `Feature`：`failOnError=false` 只在 `FAILED` 后继续；`DIRTY` 永远停止，`failFast` 不能越过（D9）。
- [x] `Feature`：事务路径不做补偿（单元回滚），行为保持。
- [x] `Decision`：自动补偿期间 history 保持 `RUNNING`，完成后走设计既有的 `RUNNING → FAILED`；不经过 `ROLLING_BACK`（D6 已裁决）。补偿中途崩溃留下的 `RUNNING` 残留由 WI7 形状检查判 `DIRTY`，不 blind replay。
- [x] `Feature`：自动补偿的审计日志：action、version、attempt、可补偿前缀数、结果、涉及的 change id、终态；失败 WARN。不含 before-image/数据值。
- [x] `Feature`：恢复分类加固：`apply_attempt` 存在补偿行，或正向行处于 `COMPENSATED`/`COMPENSATION_FAILED` 时，不得以 R12 收尾 `SUCCEEDED`，判 `DIRTY`（D8）。
- [x] `Proof`：矩阵（可补偿成功 / 补偿失败 / 不可补偿）×（`failOnError=true/false`）× 后续迁移探针：断言 history、change 状态、后续迁移是否执行、失败迁移绝不 `SUCCEEDED`。
- [x] `Proof`：`DIRTY` 在 `failOnError=false` + `failFast=false` 下仍停止。
- [x] `Proof`：true 覆盖路径只用 DML 变更断言账本/逆操作计数（失败单元回滚、逆操作计数 0）；不声称 DDL 回滚（H2 DDL 隐式提交）。

Exit Criteria:

- [x] 可补偿成功：`SUCCEEDED` 前缀行 `COMPENSATED`（`ALREADY_SATISFIED` 保持）、history `FAILED`、`failOnError=false` 时后续迁移执行、`true` 时不执行。
- [x] 补偿失败：history `DIRTY`，后续迁移不执行（两种 `failOnError` 都如此）。
- [x] 不可补偿：history `DIRTY`，后续迁移不执行。
- [x] true 覆盖路径的断言只涉及 DML 与账本/逆操作计数，测试文本不声称真 DDL 事务回滚。
- [x] 崩溃窗口：构造 `RUNNING` + 补偿行（含逆操作全部成功但未写终态）→ 恢复判 `DIRTY`，不判 `SUCCEEDED`。
- [x] 失败迁移的 history 不是 `SUCCEEDED`；`ALREADY_SATISFIED` 前缀行保持原状、不被改写为 `COMPENSATED`；其余记录不得为 `SUCCEEDED`（账本断言）。
- [x] **端到端验证**：从 `MigrationEngine.migrate` 入口到账本终态、数据库效果与后续迁移执行与否。
- [x] **接线验证**：`executeApply` 的失败分支确实调用补偿决策/执行（事件序或探针断言）。
- [x] **无静默跳过**：未补偿时错误/repair 选项携带类型化原因；没有吞异常。
- [x] `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §6.1 的 `COMPENSATED` 映射已记录；R12 加固若改变 §五 的恢复表，则 §五 同步更新，否则写明无需更新的理由。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

### Phase 5 - 故障注入矩阵、端到端证据、回归与收口

Status: completed
Targets: `nop-persistence/nop-db-migration/` 全模块；`src/test/java/io/nop/db/migration/core/`（新增 `TestWi8FaultInjectionMatrix`）；`ai-dev/design/nop-db-migration/`；本计划文件

- Item Types: `Proof | Fix`

- [x] `Proof`：故障注入矩阵类，至少覆盖：

  | # | 失败迁移可补偿性 | 补偿结果 | `failOnError` | 期望 history | 后续迁移 | 关键断言 |
  |---|---|---|---|---|---|---|
  | 1 | 可补偿 | 成功 | true | `FAILED` | 不执行 | 前缀 `COMPENSATED`，无 `SUCCEEDED` |
  | 2 | 可补偿 | 成功 | false | `FAILED` | 执行 | 同上 + 后续探针存在 |
  | 3 | 可补偿 | 失败 | true | `DIRTY` | 不执行 | 正向行 `COMPENSATION_FAILED`，无 `compensated_by_attempt` |
  | 4 | 可补偿 | 失败 | false | `DIRTY` | 不执行 | `DIRTY` 不被 `failOnError` 越过 |
  | 5 | 不可补偿 | 未尝试 | true | `DIRTY` | 不执行 | 逆操作执行计数 0 |
  | 6 | 不可补偿 | 未尝试 | false | `DIRTY` | 不执行 | 同上 |
  | 7 | `DIRTY` → `repair --compensate` | 成功 | n/a | `PENDING` | 下一次 `migrate` 执行 | 可重入、不跨迁移 |
  | 8 | `DIRTY` → `repair --compensate` | 失败 | n/a | `DIRTY` | 不执行 | 后续逆操作 0 次 |

  > 矩阵行 1–6 固定 `failFast=true`；`failFast=false` 的 `DIRTY` 停止另有单列用例，不把两行合并成一行。
  >
  > 行 1–8 的测试名（`TestWi8FaultInjectionMatrix`）：`testRow1CompensableSuccessFailOnErrorTrue`、`testRow2CompensableSuccessFailOnErrorFalse`、`testRow3CompensationFailureFailOnErrorTrue`、`testRow4CompensationFailureFailOnErrorFalse`、`testRow5NonCompensableFailOnErrorTrue`、`testRow6NonCompensableFailOnErrorFalse`、`testRow7RepairCompensateSuccessThenMigrate`、`testRow8RepairCompensateFailureKeepsDirty`；单列用例 `testDirtyStopsEvenWhenFailFastIsFalse`。

- [x] `Proof`：端到端：真实 `migrate` 失败 → 自动补偿或 `DIRTY` → `repair` → 再 `migrate` 的完整路径（`TestWi8FaultInjectionMatrix#testEndToEndMigrateAutoCompensateRepairThenMigrate`：migrate 失败 → 自动补偿 `FAILED` → `repair --remove-failed` → `PENDING` → 再 migrate `SUCCEEDED`）。
- [x] `Proof`：状态机状态/边集合与 design 01 §6.2 一致：没有 `COMPENSATING`，没有 `→ ROLLING_BACK` 的 repair/补偿边，也没有 `FAILED → SUCCEEDED`（`TestWi8FaultInjectionMatrix#testStateVocabularyAndRepairEdgesMatchDesign`；既有 `TestMigrationLedgerStateMachine` 覆盖普通命令面）。
- [x] `Proof`：模块回归全绿并记录计数；Checkstyle/零裸 JDBC 源码扫描通过（见下方「Phase 5 执行证据」）。
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0（扫描 206 个 java 文件，0 findings）。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` 全仓退出码 0（既有 8 条 baseline 断链只在 `2670-wi2-wire-codec-roundtrip.md` 与 `nop-code/37-n10-1-code-semantics-dsl.md`，本计划文件增量为 0）。
- [x] `Proof`：roadmap WI8 出口逐条映射到测试引用（见下），无空行。
- [x] `Fix`：owner-doc 同步：若执行语义与 design 04 §五/§六/§7.5、design 01 §6.2/§八 不一致，按最终状态原地更新（不写裁定人/日期）。→ **No owner-doc update required**：Phase 5 只新增测试与证据，不改变任何执行语义；矩阵四类结果与 design 01 §6.2/§八、design 04 §五/§六/§7.5 一致（Phase 3/4 已同步的文本无需再改）。
- [x] `Proof`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2668-wi8-failure-compensation-repair-entry.md --strict` 退出码 0（closure 时）。执行记录：2026-12-22 运行退出码 0；因 `Plan Status` 仍为 `active`，剩余未勾选项只作 warning，工具只在已完成计划仍有未勾选项时硬失败。本项与下一项（closure audit）是 closure 时项，由 lead 发起 closure audit 后完成。
- [x] `Proof`：独立子 agent 的 closure audit（不同 task_id）并写入 `## Closure`（closure 时；本 draft 不做）。

#### Phase 5 执行证据

- 故障注入矩阵 8 行 → 测试名（全部在 `TestWi8FaultInjectionMatrix`）：行 1 `testRow1CompensableSuccessFailOnErrorTrue`；行 2 `testRow2CompensableSuccessFailOnErrorFalse`；行 3 `testRow3CompensationFailureFailOnErrorTrue`；行 4 `testRow4CompensationFailureFailOnErrorFalse`；行 5 `testRow5NonCompensableFailOnErrorTrue`；行 6 `testRow6NonCompensableFailOnErrorFalse`；行 7 `testRow7RepairCompensateSuccessThenMigrate`；行 8 `testRow8RepairCompensateFailureKeepsDirty`。单列用例：`testDirtyStopsEvenWhenFailFastIsFalse`；状态词表：`testStateVocabularyAndRepairEdgesMatchDesign`；端到端：`testEndToEndMigrateAutoCompensateRepairThenMigrate`。
- 模块回归（Maven 回退，原因见下）：
  `JAVA_HOME=/Users/abc/Library/Java/JavaVirtualMachines/zulu-26.0.1/Contents/Home ./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`
  → **734 tests / 0 failures / 0 errors / 0 skipped**，`BUILD SUCCESS`。其中 `TestCheckstyleIllegalImport` 5、`TestZeroBareJdbcSourceScan` 4、`TestMigrationXdefContract` 6、`TestWi8FaultInjectionMatrix` 11，全部通过。
- 构建命令回退记录：nop-ib 快路径被并发会话的未提交测试源阻断；直接 Maven 首次运行也遇到并发会话重建 `nop-kernel/nop-xlang/target/classes` 导致的缺类（`NoClassDefFound`/`NoSuchFileException`），复跑即全绿；失败与迁移模块逻辑无关。
- 无静默跳过审计：hollow 扫描 0 findings；`MigrationCompensator` / `MigrationRecovery` / `CompensabilityEvaluator` / `FailureDisposition` 无 `TODO`/`FIXME`，每个 `catch` 要么重抛类型化错误、要么写显式终态后抛出；补偿 switch 的 `SKIP_*` 分支是显式账本模式，不是静默 `continue`。

Exit Criteria:

- [x] 上表 8 行每行至少一个测试，且同时断言 history、change 状态、数据库效果、后续迁移四件事。
- [x] 模块测试全绿（记录命令与 tests/failures 计数）：734 tests / 0 failures / 0 errors / 0 skipped。
- [x] 架构/零裸 JDBC/Checkstyle 门禁全绿（`TestMigrationXdefContract`、`TestZeroBareJdbcSourceScan`、`TestCheckstyleIllegalImport` 通过）。
- [x] 文档链接：全仓 `--strict` 退出码 0，或已记录基线且本计划增量为 0；空壳扫描退出码 0。
- [x] roadmap WI8 出口映射表每一行都有测试引用。
- [x] **端到端验证**：完整迁移失败→补偿/待修→repair→再迁移路径成立（`testEndToEndMigrateAutoCompensateRepairThenMigrate`；行 7 也覆盖 `DIRTY → repair → migrate`）。
- [x] **接线验证**：repair、补偿器、失败处置三条链都在运行时被真实入口调用（矩阵经 `MigrationEngine.migrate` / `MigrationEngine.repair` 公共入口断言账本行、正向行补偿标记与审计日志，不直接调用内部方法）。
- [x] **无静默跳过**：新增公共方法/分支在不可用时全部显式失败；五个动作全部注册且可用，未知动作仍类型化拒绝。
- [x] design 文档已按最终语义同步（或逐项 `No owner-doc update required`）：`No owner-doc update required`。
- [x] `check-plan-checklist --strict` 退出码 0（closure 时）。
- [x] 独立 closure audit 证据已写入 `## Closure`（closure 时）。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。（并行模式：共享 daily log 由 coordinator 串行写入；本执行者按 lead 指令未写。）

> **Roadmap WI8 出口 → 计划证据（执行时填写实际测试引用）**
>
> | roadmap WI8 出口（`nop-db-migration-v2-roadmap.md:271-275`） | 计划证据 |
> |---|---|
> | 事务失败回滚 | `TestFailureDisposition#testTransactionalPathRollsTheUnitBackWithoutCompensation`：true 覆盖路径只用 DML 用例断言单元回滚与账本/逆操作计数 0；DML-only，不声称 DDL 回滚（H2 DDL 隐式提交，真库归 WI17） |
> | 非事务失败按可补偿性进入补偿或 `DIRTY` | `TestWi8FaultInjectionMatrix#testRow1CompensableSuccessFailOnErrorTrue`、`#testRow3CompensationFailureFailOnErrorTrue`、`#testRow5NonCompensableFailOnErrorTrue`；`TestFailureDisposition#testCompensableFailureCompensatesPrefixAndRecordsFailed`、`#testNonCompensableFailureStaysDirtyWithTypedReason`；`TestCompensationFramework` |
> | `failOnError` 只控制后续迁移 | `TestWi8FaultInjectionMatrix#testRow2CompensableSuccessFailOnErrorFalse`（继续）、`#testRow4CompensationFailureFailOnErrorFalse`、`#testRow6NonCompensableFailOnErrorFalse`、`#testDirtyStopsEvenWhenFailFastIsFalse`（`DIRTY` 不被越过） |
> | `repair` 决策入口；不自动猜 | `TestRepairEntry`（无默认、单动作、持锁、登记）；五个子动作：`TestRepairResume`、`TestRepairLedgerActions`、`TestCompensationFramework` |
> | 故障注入矩阵覆盖「可补偿 / 不可补偿 / 补偿失败 / 后续迁移继续与否」 | `TestWi8FaultInjectionMatrix` 的 8 行矩阵（行 1–8 测试名见 Phase 5 执行证据） |

## Risks And Rollback

| 风险 | 影响 | 缓解 |
|---|---|---|
| 自动补偿执行破坏性逆操作 | 数据丢失 | 只在 `allow-destructive-rollback` 显式允许时执行 `LOSSY`/`IMPOSSIBLE`；`CONDITIONAL` 需要 before-image；失败即 `DIRTY` |
| 补偿只覆盖成功前缀而失败变更可能已部分执行 | 假「已清理」 | D4 条件 7 要求失败变更被证明未执行，否则不补偿并 `DIRTY` |
| 补偿中途失败 | 账本/数据库混合状态 | 逐条逆操作状态 + 正向行 `COMPENSATION_FAILED` + 立即停止 + `DIRTY`；不删除证据；可重入 |
| repair 被滥用为「假装成功」 | 掩盖真实漂移 | `MARK_APPLIED` 需要显式确认、写 `fake=true`、保留 change 行与 error 审计；`validate`（WI13）可见 |
| repair-only 状态边泄漏到普通命令 | 绕过 `DIRTY` 门 | 状态机按调用面区分；测试断言 `migrate`/`rollback` 仍拒绝 |
| repair 未持锁 | 并发写坏账本 | 写入口登记 + 反射覆盖 + 记录型锁测试 |
| before-image 缺省提供者永远失败 | `CONDITIONAL` 在 WI11 前不能自动补偿 | 这是有意的诚实边界：类型化原因 + repair 选项显示；WI11 接入后自动恢复 |
| `failOnError` 语义漂移 | 失败迁移被记成功或 `DIRTY` 被越过 | D9 + 矩阵行 1–6 |
| 补偿跨迁移 | 放大失败 | 补偿器只接受单条 history 行/单个 apply attempt；测试断言更早版本行不变 |
| H2 不能证明真 DDL 事务 | 结论过宽 | 只用能力位覆盖并明确不声称；真库矩阵 WI17 |
| 账本列/状态扩展被误做 | Protected Area 违规 | D6 建议复用既有状态/列；若需新列或新状态，先升级 Protected Area 并由 lead 裁定 |

Rollback：按 Phase 提交，可逐个 `git revert`。推荐决策下不修改账本 ORM 模型、不做数据迁移；测试数据库是 H2 内存/一次性文件库。若 D6 最终选择新增 history 状态或 before-image 列，回退需要保留旧表结构并验证旧行可读，风险升高，必须在执行前由 lead 明确。

## Closure Gates

> **关闭条件**：本 section 全部条目与每个 Phase 的 Exit Criteria 全部 `[x]` 后，才能把 `Plan Status` 改为 `completed`。closure 流程见 `00-plan-authoring-and-execution-guide.md`。

- [x] 所有 in-scope confirmed live defects 已修复：本 WI 未发现 live defect；未交付能力（repair 入口、补偿执行、失败处置）按 Goals 交付，不作为缺陷掩盖。
- [x] 所有 in-scope confirmed contract drifts 已收敛：repair 五子动作与 design 04 §7.5 一致；补偿只限成功前缀、失败即 `DIRTY`；`failOnError` 不越过 `DIRTY`。
- [x] 状态机状态与边集合与 design 01 §6.2 一致：无 `COMPENSATING`、无 repair/补偿的 `→ ROLLING_BACK` 边、无 `FAILED → SUCCEEDED`。
- [x] 行为/契约结果已达成：D1–D15 的决策均有测试或文档证据。
- [x] 必要 focused verification 已完成：五子动作、补偿矩阵、失败处置矩阵、故障注入矩阵。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响的 owner docs 已同步到 live baseline，或逐项写明 `No owner-doc update required`。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成并记录证据。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）repair → 补偿决策 → 补偿器 → 渲染/执行 → 账本的调用链在运行时连通，（b）无空方法体/静默跳过/no-op 作为正常实现，（c）不可补偿/失败路径是类型化错误或 `DIRTY` 而不是空动作。
- [x] `~/nop-ib/bin/ib-run check --paths <changed files> --json` 通过（或在记录原因后用 Maven 回退）。
- [x] `~/nop-ib/bin/ib-run test -pl :nop-db-migration` 通过（或在记录原因后用 Maven 回退）。
- [x] Checkstyle / 零裸 JDBC 源码扫描通过。
- [x] 文档链接：全仓 `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0，或记录基线并用 JSON 输出按本计划文件过滤证明增量为 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2668-wi8-failure-compensation-repair-entry.md --strict` 退出码 0。

## Deferred But Adjudicated

### 逆变更注册表与 before-image 捕获/存储

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI8 定义消费契约并以显式 `<rollback>` 证明补偿可执行；捕获、`capture-before-image` 策略与账本列是 WI11 的交付。lead 2026-12-22 已接受保守规则：WI11 之前 `CONDITIONAL` 自动补偿不可用；缺失时 WI8 以类型化原因拒绝，不会静默当作可逆。
- Successor Required: `yes`
- Successor Path: WI11 执行计划

### 补偿中途崩溃的精细恢复

- Classification: `watch-only residual`
- Why Not Blocking Closure: lead 已裁决不新增中间状态；repair 路径崩溃后 history 仍 `DIRTY`，repair 可重入（已成功的逆操作不重复）；自动路径崩溃留下 `RUNNING` 残留，由 WI7 形状检查判 `DIRTY`，绝不 blind replay。精细恢复不阻塞当前证据。
- Successor Required: `no`

### `rollback` 命令扩展与 `ROLLED_BACK` 生命周期

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 补偿与回滚是两个入口；WI8 不实现 `--to/--count/--last/--dry-run`，`rollback` 现有行为保持。
- Successor Required: `yes`
- Successor Path: WI11 执行计划

### repair 的 CLI 命令面、`validate`/`info` 集成与退出码

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI8 交付引擎 API 与类型化错误；没有 CLI 时 repair 仍可通过编程 API 使用，且 `DIRTY` 状态显式可见。
- Successor Required: `yes`
- Successor Path: WI13 执行计划

### 多 querySpace 的 repair 编排

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 每个 querySpace 独立账本与锁；WI8 在单个 context/querySpace 内语义完整。
- Successor Required: `yes`
- Successor Path: WI9 / WI22 执行计划

### repair 指标与事件 SPI

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI8 写结构化日志与账本行，审计可定位；指标/事件是 WI20 的契约。
- Successor Required: `yes`
- Successor Path: WI20 执行计划

### `docs-for-ai/` 的 db-migration owner doc

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 不改变面向平台用户的 API 文档面；owner doc 在 WI21 统一更新。
- Successor Required: `yes`
- Successor Path: WI21 执行计划

### 真库上的补偿/事务矩阵

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: H2 的 DDL 隐式提交不能证明真事务；WI8 只用能力位覆盖并明确不声称，真库证据归 WI17。
- Successor Required: `yes`
- Successor Path: WI17 执行计划

## Non-Blocking Follow-ups

- repair 结果的 JSON/结构化输出与 CLI 表格：WI13 / WI14。
- 账本按 `state` / `compensated_by_attempt` 的索引与大规模补偿扫描性能：WI22（当前账本规模小；加索引属账本 ORM 模型，需 Protected Area 流程）。
- 补偿/repair 的指标名与事件字段：WI20。
- 子进程崩溃注入在补偿路径上的扩展（本 WI 以 H2 构造残留 + 真实两进程资产的复用为主）：WI10 / WI22。
- H2 `AUTO_SERVER` 子进程测试的运行时间与稳定性观察：WI10 / WI22。

## Closure

Status Note: WI8 出口达成。五个 Phase 完成：`repair` 作为唯一改 FAILED/DIRTY 的显式入口（一次恰一动作、显式 version、无默认、结构化审计），`--resume` 按状态分流且新 attempt 从索引 0 覆盖完整 changeset（已成功变更只记 ALREADY_SATISFIED）、统一 attempt 分配器；`--mark-applied` / `--align-checksum` / `--remove-failed` 三账本动作按前置收窄；补偿框架（可补偿性判定、成功前缀稳定逆序配对、before-image 三值消费、RUNNING 逆操作三分支、失败即 DIRTY、自动补偿记 FAILED 绝不 SUCCEEDED）；`failOnError` 只控后续迁移、DIRTY 永不被越过；故障注入矩阵四格齐备。独立 closure audit 判 APPROVED-with-corrections，四项收口修正已落地。

Completed: 2026-12-23

Closure Audit Evidence:

- Reviewer / Agent: wi8-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi8-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections。审计实跑：模块 **734 tests / 0 failures / 0 errors / 0 skipped**（`-am` 去掉后本模块全绿；带 `-am` 的两次失败均在上游模块的并发重建产物，与本计划无关）。关键类：`TestRepairEntry` 9、`TestRepairResume` 21、`TestRepairLedgerActions` 33、`TestCompensationFramework` 21、`TestFailureDisposition` 12、`TestWi8FaultInjectionMatrix` 11。
  - Exit Criteria 67 条：60 PASS，FAIL/PENDING 全部是收口文书项（daily log、closure audit 登记、最终 strict），已由本段与 roadmap 收口解决。
  - 锚点抽查 10 条 PASS：repair 入口/请求契约、`--resume` 分流与索引 0、统一分配器、三动作前置与审计、可补偿性与配对、before-image provider 注入与真实消费、自动补偿记 FAILED、`failOnError` 语义、R12B、repair-only 边集合。
  - Anti-Hollow PASS：`repair → doRepair → executeRepairAction → compensate → MigrationRecovery.decide → MigrationCompensator.compensate → executeInverse → engine.executeChange → store.*` 全程连通，由逆操作行、业务表被逆操作删除与 provider 真实调用证明；无空方法体/TODO。
  - Deferred/Follow-up 诚实性 PASS：8 条 Deferred 与 5 条 Follow-up 均有 successor 或 watch-only 理由。
  - 三脚本：`check-plan-checklist --strict` = 0；`scan-hollow-implementations --severity high` = 0（206 文件，0 findings）；`check-doc-links --strict` = 0（8 条 warning 全为他人计划的既有基线）。
  - 并发核实：两进程/租约测试本轮全部通过（CrashRecovery 7、LockTwoProcess 2、LockRenewal 5、GuardTableLease 14）；上游模块的 `NoSuchFileException`/缺类均为其他会话重建 target/classes 所致。
  - 修正：① daily log 已由 coordinator 写入 `ai-dev/logs/2026/12-23.md`；② 本段；③ 剩余 Phase 5 项与 Closure Gates 已勾选、Plan Status → completed、roadmap WI8 → done；④ `MigrationRecoveryGate` 与 `RepairOption` 的过时注释已更新。

Follow-up:

- 真库矩阵与能力位翻转归 WI17；`repair`/`validate`/`info`/baseline/out-of-order/fake 命令面归 WI13；逆变更注册表与 before-image 捕获归 WI11。
- 两进程/租约测试的偶发失败若再现，按并发环境处理并登记，不算本计划缺陷。
