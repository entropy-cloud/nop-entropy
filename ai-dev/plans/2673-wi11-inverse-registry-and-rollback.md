# 2673 WI11 逆变更注册表、before-image 捕获与 rollback 命令

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI11 行（`:42`）、依赖矩阵（`:93`）、WI11 详情（`:291-295`）、「平台复用表」（`:366-382`）、Rules（`:415-423`）；G-3（`:68`）、G-8（`:73`）；`ai-dev/design/nop-db-migration/02-migration-model.md` §四/§七；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §6.2/§6.3/§7.5；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.3/§六；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §三/§六；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2668-wi8-failure-compensation-repair-entry.md`（补偿框架与 before-image 消费契约；已交付）、`2672-wi10-evidence-suite.md`（证据套件与 867 测试基线；已交付）、`2666-wi6-renderer-change-handlers.md`（handler 声明面；已交付）、`2660-wi1-migration-model-v2-contract.md`（rollback 契约；已交付）、`2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`

## Purpose

把 `nop-db-migration` 从「补偿框架已存在、但逆变更只能靠用户手写 `<rollback>`，before-image 只有消费契约，`rollback` 只能回滚单个最新版本」收口为：

- **逆变更注册表成立**：每个变更处理器声明它能生成的逆变更模型（或显式 `IMPOSSIBLE`）；显式 `<rollback>` 优先；逆操作是普通变更模型，走同一渲染器、执行器与账本，不做 SQL 字符串反转。
- **before-image 捕获成立**：在 apply 时按 `capture-before-image` 策略捕获可读的 before-image（数据行经 ORM 查询，列类型经 `IDataSetMeta`，索引/视图/外键等无来源时显式不可用），有行数/字节上限，内容只入账本、绝不入日志；`IBeforeImageProvider` 的三值消费契约保持不变。
- **`rollback` 命令完整**：`--to/--count/--last/--dry-run` 的选择与顺序语义确定；破坏性逆操作需显式 `allow-destructive-rollback`；每个迁移独立回滚 attempt，`compensated_by_attempt` 记录在正向行上且不覆盖正向行；失败进入 `DIRTY` 且不回滚更早迁移；可重入不重复执行。
- 用往返矩阵（apply → rollback → 结构等价）证明每类可逆变更，用负例证明不可逆变更被明确拒绝、回滚失败进入 `DIRTY`。

G-3 已裁决 (a)：检查点 + 成功前缀补偿 + 否则 `DIRTY`。G-8 已裁决 (a)：缺省捕获破坏性变更、回滚需显式 `allow-destructive-rollback`。

## Current Baseline

> **口径**：HEAD 工作区抽样实测（2026-12-23，Asia/Shanghai）。WI1–WI10 之后行号已多次漂移；下列 `file:line` 是抽样值，**执行前必须用同一工作区、同一构建版本（nop-ib/Maven 实测）逐条复验并统一更新**，不得混用不同版本的行号。构建验证以 nop-ib 为准；若并发会话导致快路径不可用，按 AGENTS.md 记录回退到直接 Maven，并在证据中写明原因。

### 模块规模与测试基线

- `nop-persistence/nop-db-migration/src/main/java`：**272 个 Java 文件 / 40,815 行**（Phase 5 复测，`find … -name '*.java' | wc -l`；`find … -exec cat {} + | wc -l`）。
- `nop-persistence/nop-db-migration/src/test/java`：**93 个 `Test*.java` 类 / 979 个 `@Test` 注解**（Phase 5 复测；`grep -rh '@Test' | wc -l`；`@ParameterizedTest` 未计入注解数，但会在 surefire 中展开）。
- WI10 收口时 surefire 汇总为 **867 tests / 0 failures / 0 errors / 0 skipped**（`ai-dev/plans/2672-wi10-evidence-suite.md:605-607`、`ai-dev/logs/2026/12-23.md:6`）。本计划起草时不重跑；执行前以新的完整运行复验，出口不得低于该基线。
- Phase 2 执行后实测（2026-12-23，Maven 回退运行）：**943 tests / 0 failures / 0 errors / 0 skipped**（`TestCrashRecoveryTwoProcess` 7/7、`TestMigrationLockTwoProcess` 2/2）。一次负载下的运行曾在 `TestCrashRecoveryTwoProcess` 出现 2 例偶发失败，随后连续重跑全绿。
- Phase 5 收口实测（2026-12-23，Maven 回退运行，含全部 WI11 新增测试与回退演练）：**1001 tests / 0 failures / 0 errors / 0 skipped**（`TestCrashRecoveryTwoProcess` 7/7、`TestMigrationLockTwoProcess` 2/2；连续两次完整运行全绿，无 flaky）。
- roadmap Current Baseline 的 `113 main Java 文件 / 11,689 行 / 113 个 @Test`（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:17`）与「`MigrationEngine` 只有 `migrate` / `rollback` / `register*`」（`:18`）已过期（见「已修正的漂移」）。

### WI8 已交付的补偿框架（本计划的输入）

- 可补偿性判定：`core/CompensabilityEvaluator.java:62-181`（`evaluate`）、`:183-258`（`reversibility` + before-image + 破坏性），`:372-379`（`inverseChanges` 只读显式 `<rollback>` 并逆序）。
- 决策/编排与执行分离：`core/MigrationRecovery.java:50-58`（`decide`）、`:61-89`（`recover`）、`:95-155`（`plan`，按 `inv[n-1-j] ↔ f[j]` 固定配对）；`core/MigrationCompensator.java:74-125`（`compensate`）、`:202-250`（`executeInverse`）、`:252-255`（补偿 attempt 分配）；契约见 `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/IMigrationRecovery.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/IMigrationCompensator.java`。
- 请求携带策略与 provider：`core/CompensationRequest.java:33-38`（字段）、`:80-82`（provider 访问器）。
- 补偿计划的步骤模式（跳过已满足/已补偿/已成功逆操作、解析崩溃逆操作、重试、执行）：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/CompensationStep.java`。
- 可补偿性原因（含 `INVERSE_REGISTRY_UNAVAILABLE`、`BEFORE_IMAGE_REQUIRED`、`BEFORE_IMAGE_UNREADABLE`）：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/CompensabilityReason.java`。

### before-image：只有消费契约，没有捕获

- 三值消费契约：`api/IBeforeImageProvider.java:29-38`（唯一方法 `lookup`，无内容字段）；`api/BeforeImage.java:38-40`（只有 `status` / `captured` / `reason` 三个字段）、`:48-68`（三个工厂）、`:88-99`（`satisfies`）。
- 身份：`api/BeforeImageKey.java:23-27`（version、正向 applyAttempt、changeId 字段与构造，不含内容或数据库引用）；需求枚举：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/BeforeImageRequirement.java`（`NONE/STRUCTURE/DATA/STRUCTURE_AND_DATA`）。
- 生产缺省 provider 是「存储不可用」的类型化失败：`core/MigrationEngine.java:201-202`；注入面 `:224-230`（setter）、`:232-234`（getter）；setter 登记为非命令：`core/MigrationWriteEntryRegistry.java:157-160`。
- 仓内**没有**真实捕获：`grep -rn 'captureBeforeImage' src/main` 无结果；变更表**没有** before-image 列（见下）。

### 逆变更：不是注册表

- `IChangeExecutor` 只有执行方法，没有逆 SQL 方法：`executor/IChangeExecutor.java:11-14`；退役断言见 `src/test/java/io/nop/db/migration/core/TestNoExecutorFallback.java:88`（`generateRollbackSql`/`supports` 已退役）。
- handler 只声明 `reversibility` 与逆变更**类型字符串**：`api/ChangeDeclarations.java:20-37`（字段）、`:55-65`（`inverseChangeType` / `hasInverse`）；注册表强制 `IMPOSSIBLE` 与逆类型恰好互斥：`core/MigrationHandlerRegistry.java:146-151`。
- 18 个类型的静态声明表：`render/DefaultChangeContracts.java:56-113`。
- 没有「生成逆变更模型」的契约；`CompensabilityEvaluator.java:152-165` 在需要自动逆时固定报 `INVERSE_REGISTRY_UNAVAILABLE`（`WI11` 接入点）。

### rollback 命令：单迁移、只认显式 `<rollback>`

- 公共门面只声明单版本入口：`api/IMigrationEngine.java:54`（`rollback(String version, MigrationContext)`）。
- 引擎入口：`core/MigrationEngine.java:2987`（`rollback(DbMigrationModel, MigrationContext)`）、`:3004`（按版本，要求是最新已应用版本）、`:3089`（`doRollback`）。
- 没有显式 rollback changeset 即拒绝，不查逆注册表：`MigrationEngine.java:3096-3100`。
- 正向行与逆变更计数不一致时只 `LOG.warn` 后继续：`MigrationEngine.java:3145-3150`。
- 回滚 attempt 与终态：`MigrationEngine.java:3163`（`beginRollback`）、`:3225`（失败写 `DIRTY`）、`:3238`（成功写 `ROLLED_BACK`）；账本方法 `ledger/MigrationLedgerStore.java:296-324`（`beginRollback` 只接受 `SUCCEEDED`）、`:330-334`（`finishRollback`）。
- 没有 `--to/--count/--last/--dry-run`：CLI 只有必填 `--version`，且 Javadoc 明确多版本选择属后续工作项：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationRollbackCommand.java:16-18`、`:24`。
- `--allow-destructive-rollback` 的 CLI 选项已存在：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/DbMigrationOptions.java:69-71`。

### 账本：已支持回滚状态与列

- 状态 token：`ledger/LedgerStates.java:16-17`（`ROLLING_BACK` / `ROLLED_BACK`）、`:21-22`（`COMPENSATED` / `COMPENSATION_FAILED`）。
- 运行种类：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerRunKind.java`（`APPLY` / `ROLLBACK`）。
- history 合法边含 `SUCCEEDED → ROLLING_BACK → ROLLED_BACK | DIRTY`：`ledger/LedgerStateMachine.java:60-73`。
- change 实体已有 `runKind` / `applyAttempt` / `compensatedByAttempt`，**没有 before-image 列**：`src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml:98-135`（列清单 `:106-133`）。

### 元数据能力边界

- `IDataFieldMeta` 只有字段名、来源字段名、所属实体名、`StdDataType`、`StdSqlType`、是否计算列：`nop-kernel/nop-dataset/src/main/java/io/nop/dataset/IDataFieldMeta.java:15-32`。
- `IDataSetMeta` 只有列名/列数/字段类型/字段元数据等：`nop-kernel/nop-dataset/src/main/java/io/nop/dataset/IDataSetMeta.java:19-72`。
- 迁移可用的元数据探测：`IJdbcTemplate.exists*`（`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/IJdbcTemplate.java:47-69`）、`getTableMeta`（`:87`）。
- 实体解析（tableName → 实体）存在：`nop-persistence/nop-orm-model/src/main/java/io/nop/orm/model/IOrmModel.java:43`。
- `ISchemaMetaProvider` / `ISchemaDiffProvider` 在仓内没有 Java/XML 定义（仅设计文档引用）；归 WI19。

### 策略配置与 ORM 接缝

- `MigrationContext` 已有 `allowDestructiveRollback`，**没有** `capture-before-image`：`core/MigrationContext.java:27-44`。
- 入口配置只有 `allow-destructive-rollback` / `sql-escape-hatch` 等键，没有 before-image 策略：`core/MigrationEntryConfig.java:51-60`；上下文工厂拷贝 `:150-151`。
- `MigrationContext` 没有 ORM 模板；SDK 的 `getOrmTemplate` 因缺失而类型化失败：`sdk/MigrationSdk.java:41-47`、`DbMigrationErrors.java:411`。
- 入口不传 ORM 模板：`MigrationContextFactory.create(querySpace, jdbcTemplate)`（`core/MigrationContextFactory.java:125`）只有 JDBC；CLI 工厂只注入 context factory / engine / JDBC（`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/NopDbMigrationCommandFactory.java:48-51`）；启动入口只注入 JDBC 并调用同一工厂（`initialize/DbMigrationStartupInitializer.java:109,200`）。
- before-image provider 当前是 `MigrationEngine` 的单例字段（`core/MigrationEngine.java:201`），经公共 setter 注入（`:224-230`），并在写入口登记表中登记为非命令（`core/MigrationWriteEntryRegistry.java:157-160`）。
- 数据变更模型当前以 `tableName` + `where` 表达，没有实体名：`model/_gen/_UpdateDataChange.java:150,188`、`_DeleteDataChange.java:98,136`、`_InsertDataChange.java:143`。

### Outdated Note / 已修正的漂移

1. roadmap Current Baseline 的模块规模、`MigrationEngine` 公共方法清单与「回滚只执行显式 `<rollback>`」已被 WI2–WI10 部分超越（`nop-db-migration-v2-roadmap.md:17-24`）；本计划只引用实测值。
2. WI8 计划把 before-image 列、保留策略与捕获全部留给 WI11；WI11 必须同时给出存储形态，否则 `IBeforeImageProvider` 永远只能返回「不可用」。
3. WI6 计划 D6 已声明「逆变更是变更模型」；当时只落成 `inverseChangeType` 字符串，WI11 补齐生成契约。
4. 数据变更模型用 `tableName` + `where`（`model/_gen/_UpdateDataChange.java:150,188`、`_DeleteDataChange.java:98,136`）而 design 02 §4.2 写实体名 + 属性名；该模型契约归 **WI1**。本 WI 用 `IOrmModel.getEntityModelByTableName` 兼容两种形态，不在 WI11 改模型。

### 真正剩余的 gap（本 WI 的输入）

1. 没有逆变更**生成**契约：handler 只声明逆类型字符串，无法产出逆变更模型。
2. 没有 before-image **捕获/存储**：只有无内容的三值消费契约，缺省 provider 永远不可用。
3. `rollback` 只支持单迁移、只认显式 `<rollback>`，没有多版本选择器与 dry-run。
4. `rollback` 不消费 `reversibility` / before-image / 破坏性策略；配对计数不一致只警告。
5. 恢复分类器只认显式 rollback 的逆集合（`core/MigrationRecoveryClassifier.java:706-715`），与生成逆不一致。
6. 没有往返矩阵、不可逆拒绝矩阵与「回滚失败 → `DIRTY`」的多版本证据。

## Goals

- 交付逆变更注册表：handler 声明可生成的逆变更模型或 `IMPOSSIBLE`；显式 `<rollback>` 优先；生成逆是普通变更模型。
- 交付 before-image 捕获、存储、`capture-before-image` 策略、上限与敏感数据边界；保持 `IBeforeImageProvider` 的无内容三值消费契约。
- 交付 `rollback --to/--count/--last/--dry-run`：选择、顺序、预检、破坏性门、独立 attempt、`compensated_by_attempt`、不覆盖正向行、失败 `DIRTY` 且不回滚更早迁移、可重入。
- 让补偿框架、rollback 命令与恢复分类器共用同一逆解析与同一破坏性判定，不产生第二套策略。
- 以往返矩阵（apply → rollback → 结构等价）覆盖每类可逆变更，以负例覆盖不可逆拒绝与回滚失败 `DIRTY`。
- 在 H2 上给出可重复证据，并明确不声称 DDL 事务回滚（H2 DDL 隐式提交；真库矩阵归 WI17）。

## Non-Goals

- 不实现 `ISchemaMetaProvider` / `ISchemaDiffProvider` 或其消费者：WI19。没有该 SPI 时 index/view/FK/列细节的逆一律 `IMPOSSIBLE`。
- 不实现 `repair` / `validate` / `info` / `baseline` / `fake` / out-of-order 的命令面：WI13（本 WI 只保证 rollback 结果可被既有状态词表读取）。
- 不实现 EQL 数据面：WI18；`eql` 变更的逆在 WI18 前一律 `IMPOSSIBLE`。
- 不实现 `plan` / `migrate --dry-run` / `--sql` / JSON 输出：WI14（本 WI 只做 rollback 的 dry-run）。
- 不实现真库方言矩阵或能力位翻转：WI17。
- 不新增指标名、事件 SPI 或审计框架：WI20；本 WI 只写结构化日志与账本行。
- 不更新 `docs-for-ai/` 的 db-migration owner doc：WI21。
- 不实现 before-image 的保留期清理或归档：L11 / WI22。
- 不重新裁决 G-3 / G-8（均已裁决 (a)）；不改变「禁止 blind replay」「补偿只限成功前缀」「`DIRTY` 必须停止」。
- 不实现复合/分组逆（一次正向变更对应多条独立逆操作序列）；本 WI 保持设计的位置一一对应契约（见 D2 备选）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`：
  - `api/`：逆生成契约与声明（不新增用户迁移模型属性）；before-image 内容访问 seam（保持公共 provider 无内容）。
  - `render/`：18 个类型的逆生成器与声明一致性；不新增变更类型。
  - `core/`：逆注册表/解析、配对与优先级、before-image 捕获与策略、`MigrationContext` / `MigrationEntryConfig` / `MigrationContextFactory`、`CompensabilityEvaluator` / `MigrationRecovery` / `MigrationCompensator` 的逆来源收敛、`MigrationEngine` 的多版本 rollback 与预检、恢复分类器的逆集合收敛。
  - `ledger/`：before-image 列的专用读写、投影排除、回滚 attempt 的既有方法与必要的条件更新。
  - `sdk/`：`MigrationSdk` 暴露 context 的 ORM 模板（存在时可用，缺失时仍类型化失败）。
  - `initialize/`：启动入口把容器中的 ORM 模板传给共享 context factory。
  - `DbMigrationErrors.java`：最小新增错误码。
  - `MigrationWriteEntryRegistry.java`：登记新增公共入口。
- `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml` 与生成实体：lead 2026-12-23 已批准 Protected Area 升级（见 D5）。
- `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`：`NopDbMigrationCommandFactory` 把容器中的 ORM 模板传给共享 context factory；`rollback` 的选择器/dry-run/capture 选项薄适配（不复制选择或预检逻辑）。
- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`、`nop-runner/nop-cli-core/src/test/java/`：逆注册表、捕获策略、选择器、多版本账本、往返矩阵、端到端。
- `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/`：必要的迁移/回滚 fixture。
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.3/§6.1、`02-migration-model.md` §七、`04-execution-recovery-and-operations.md` §6.3/§8.2：仅当执行发现契约需要澄清时原地同步（见各 Phase 的 owner-doc 项）。
- 本计划文件。

### Out Of Scope

- `ISchemaMetaProvider` / `ISchemaDiffProvider`（WI19）。
- `repair` / `validate` / `info` / `baseline` / `fake` / out-of-order 命令（WI13）。
- `plan` / `migrate --dry-run` / `--sql` / JSON（WI14）。
- 真库方言矩阵、能力位翻转（WI17）。
- EQL 数据面（WI18）。
- 指标、事件 SPI、审计框架（WI20）；`docs-for-ai/` owner doc（WI21）。
- 复合/分组逆与多行数据恢复（见 D2 备选与 Deferred）。
- before-image 保留期清理、归档、加密与访问控制实现（L11 / WI22；本 WI 只定义边界）。

### Protected Area 判定

- 本计划触碰受保护区域的唯一位置是账本 ORM 模型（新增 before-image 列）：AGENTS.md 把 ORM 模型结构列为 `plan-first`。roadmap WI11 行仍写「Protected Area：否」（`nop-db-migration-v2-roadmap.md:93`）；lead 2026-12-23 已批准本计划的 Protected Area（plan-first 载体），该矩阵行需 coordinator 同步为「是（账本 ORM，plan-first）」。在同步前，以本计划的裁定记录为例外依据（不把「否」解释成事实）。
- **lead 2026-12-23 已裁决：批准**。本计划就是 plan-first 的载体：必须含 owner-doc 证据（设计 `01` §6.1 / `03`）、账本自愈加列（可空 CLOB、标准投影排除）与 ORM 加载/读写往返测试；`_gen` 实体由官方生成器重生成。
- `nop-cli-core` 的 CLI 变更：保留 `--version` 兼容别名（lead 2026-12-23 裁定），新增选择器是增量语法、不删除既有选项。**结论：不需要额外的 plan-first 批准**——roadmap WI11 行 Protected Area 为否，且 lead 已明确裁定 CLI 接线；若 plan review 认为仍属保护面，本计划的裁定记录即为 plan-first 依据。
- 其他代码全部在 `nop-db-migration` 模块内。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`nop-db-migration-v2-roadmap.md:415-423`）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | 逆操作执行、账本读写全部经 `IJdbcTemplate`；列类型探测只经 `getTableMeta`（`IDataSetMeta` / `IDataFieldMeta`）；不使用 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`（WI3 双门禁保持绿）。 |
| **事务** | 捕获写、逆操作与账本写在既有 `MigrationTransactionCoordinator` 作用域内，按 `supportDdlTransaction` 决定是否有单元事务；不自行开连接、不 commit/rollback。 |
| **方言** | 逆操作经同一渲染器按目标 `IDialect` 渲染；不新增 `dialect.getName().toLowerCase()` 分支；不修改 `dialect.xdef`。 |
| **DDL 生成** | 生成的逆操作是普通变更模型，经既有 `IMigrationRenderer` / handler / executor 渲染执行；不手写 SQL、不解析已渲染 SQL。 |
| **EQL** | 本 WI 只把 EQL 用于**数据行的 ORM 读取**（实体查询）与既有 EQL 谓词；不把 DDL 塞进 EQL、不字符串拼接参数。`eql` 变更本身仍是 `IMPOSSIBLE` 逆。 |
| **锁** | rollback（除 `--dry-run`）复用 `MigrationEngine.withCommandLock` 与租约续期/`LOCK_LOST` 边界；`--dry-run` 按 design 04 §8.5 为非命令。 |
| **迁移文件解析** | 目标迁移模型复用 `MigrationFileScanner` + `DslModelParser` + VFS/Delta 的解析结果，不另写 parser。 |
| **ORM 模型元数据** | 账本列名/类型来自 `MigrationLedgerModel`；数据行捕获经 `IOrmTemplate` / `IOrmSession` 与 `IOrmModel` 的实体解析（`IOrmModel.java:43`）；不手写实体映射。 |
| **错误码** | 全部失败经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`；不 bare `RuntimeException`、不静默跳过。 |
| **指标与时钟** | 时间戳/耗时用 `CoreMetrics`；不新增指标名（WI20）。 |

不涉及的行：**Schema diff**（`generate` 属 WI19；本 WI 不调用 `OrmDbDiffer`）、**锁**中的锁载体选择（复用既有）。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。引用 Gate 的结论标「已裁决」；其余为「建议」，待 plan review / lead 裁定。默认全部为「建议」，除非引用已裁决结论。lead 2026-12-23 的五项裁定（Protected Area、`IMPOSSIBLE` + 显式 rollback、复合逆、`--version`、`DIRTY` 续跑）已写入 D2/D5/D8/D9/D10。

### D1 逆变更注册表的形态

- **决策（建议）**：
  - 逆注册表是 **handler 表的逆生成视图**，不是第二张分派表。每个 handler 通过一个独立的逆生成契约声明它能生成哪种逆变更；`ChangeDeclarations.inverseChangeType` 仍是唯一声明身份。
  - 注册表构建时做一致性校验（无乐观缺省）：`reversibility=IMPOSSIBLE` ⇔ `inverseChangeType=null` ⇔ 不实现逆生成；`reversibility≠IMPOSSIBLE` ⇔ 有逆类型 ⇔ 实现逆生成；生成的逆变更类型必须等于声明值（逐类型测试）。
  - 逆生成是**纯函数**：输入是正向变更模型、该正向变更已捕获的 before-image（可无）、ORM 模型视图（实体/列解析）与迁移身份；输出是一个普通 `DbChangeModel`（稳定 id、类型、属性）。它不读当前数据库、不渲染 SQL、不写账本。
  - 生成失败是**类型化拒绝**（带 change id、原因、需要的证据），不返回 null/空列表。
  - 逆变更 id：显式 `<rollback>` 保留用户 id；生成的逆变更使用确定性 id（建议 `inv:<forwardId>`；同一正向模型重复生成必须相等），保证账本、重入与恢复比较稳定。
  - 未知类型、未注册逆生成、生成类型不匹配 → 响亮失败。
- **理由**：design 02 §七（逆操作也是变更模型）、design 01 §四（`IMigrationChangeHandler` 职责包含逆变更）、WI6 D6（逆契约是变更模型，不是 SQL 字符串）。单一表避免两套分派漂移。
- **备选/被拒**：
  - 独立 `InverseChangeRegistry`（与 handler 表平行）：两份类型表会漂移，且无法在注册表构建时交叉校验；拒绝。
  - 在 xlib/XML 中声明逆模板：无法表达属性交换与依赖 before-image 的生成；拒绝。
  - 解析渲染后的 SQL 做字符串反转：违反「逆契约是变更模型」；拒绝。

### D2 逆操作的来源、配对与优先级

- **决策（建议）**：
  - **显式 `<rollback>` 优先**：若迁移声明了 rollback 块，则按稳定逆序位置一一配对（`inv[n-1-j] ↔ f[j]`，n = 正向 changeset 大小）。这是现有 rollback 命令与 WI8 补偿的配对语义，保持不变。
  - 每个正向位置仍恰好一个逆位置：逆操作可以是既有变更模型（结构逆）或内部逆变更模型（数据逆，见 D3）；内部模型不改变配对与账本位置。
  - 显式 rollback 与正向 changeset **必须位置一一对应**：计数不一致 → **类型化拒绝**（修正现状 `MigrationEngine.java:3145` 只 WARN），且在任何逆操作执行前零写入。唯一例外：导入的 v1 history 行没有正向 change 行（design 04 §7.7），此时只允许显式 rollback。
  - 没有显式 rollback 块时，逆注册表按正向位置逐条生成，执行顺序是位置的稳定逆序。
  - **不允许显式/生成混用**：显式块存在即整块使用；缺失位置不从注册表回退（位置语义会歧义）。部分覆盖需要新的位置标记契约，归 WI1/后续。
  - `rollback/impossible=true` 永远拒绝（即使有显式块、即使 allow-destructive）。
  - 可重复迁移只对当前 `apply_attempt` 的正向行配对；更早 attempt 只作审计。
- **理由**：design 02 §七（显式 rollback 优先）、04 §6.2（位置一一对应、类型化拒绝）、01 §5.3。
- **备选/被拒**：
  - 计数不一致时 warn 并继续（现状）：会产生错位配对；拒绝。
  - 显式块缺失位置回退注册表：配对位置歧义；暂拒绝。
  - 按 change id 而不是位置配对：逆序执行时同一 id 可能重复；拒绝。
  - **复合/分组逆**（一个正向位置对应多条独立逆操作，用于多行数据恢复或 `dropColumn` 数据回填）：**lead 2026-12-23 已裁决：WI11 只做 roadmap 出口所需的最小集合**（单个变更的逆或显式 rollback 块）；超出出口的批量数据恢复登记为 successor（WI13/WI19 或新 plan），不得隐式留在 scope。理由：它会改变 `inv[n-1-j] ↔ f[j]` 的账本位置契约与恢复分类器期望。

### D3 逐类型逆可行性与数据逆的内部承载

- **决策（建议）**：本表是 WI11 的契约基线；`reversibility` / 逆类型取自 `render/DefaultChangeContracts.java:56-113` 与 `api/ChangeDeclarations.java:55-65`，执行前逐行复核。**「可生成」的判据是：被修改的每个方面都有旧值来源**（B3）；没有来源的方面既不可恢复也不可验证。

| 正向类型 | 声明逆类型 | `reversibility` | before-image 声明 | 当前可用来源 | WI11 逆判定与破坏性 |
|---|---|---|---|---|---|
| `createTable` | `dropTable` | `LOSSY` | `NONE` | 正向属性 | 可生成；drop 可能丢后续数据 → 破坏性，需 allow-destructive |
| `dropTable` | 无 | `IMPOSSIBLE` | `STRUCTURE_AND_DATA` | 结构仅列名/类型；数据需 ORM 实体且大表有上限 | 不生成；只允许显式 `<rollback>` |
| `renameTable` | `renameTable`（交换） | `EXACT` | `NONE` | 正向属性 | 可生成；非破坏性 |
| `renameColumn` | `renameColumn`（交换） | `EXACT` | `NONE` | 正向属性 | 可生成；非破坏性 |
| `addColumn` | `dropColumn` | `LOSSY` | `NONE` | 正向属性 | 可生成；破坏性，需 allow-destructive |
| `dropColumn` | `addColumn`（定义） | `CONDITIONAL` | `STRUCTURE_AND_DATA` | 列类型可读；nullable/default/size/comment/PK **不可读**（`IDataFieldMeta` 只有字段名/类型） | **不生成**（B3：被删列的多个方面无旧值来源，逆不可验证）；只允许显式 `<rollback>`；before-image 仍按策略捕获供审计/人工恢复 |
| `alterColumn` | `alterColumn`（旧定义） | `CONDITIONAL` | `STRUCTURE` | 旧类型可读；旧 nullable/default/size/precision/comment/PK **不可读** | 仅当被修改的每个属性都有旧值来源（如只改类型/改名）才生成；参数化类型（size/precision）或 nullable/default/comment 被设置 → **不生成**，只允许显式 `<rollback>` |
| `createIndex` | `dropIndex` | `EXACT` | `NONE` | 正向属性 | 可生成；非破坏性 |
| `dropIndex` | `createIndex`（定义） | `CONDITIONAL` | `STRUCTURE` | 索引定义：无（需 `ISchemaMetaProvider`，WI19） | 不生成；只允许显式 `<rollback>` |
| `createView` | `dropView` | `EXACT` | `NONE` | 正向属性 | 可生成；非破坏性 |
| `dropView` | `createView`（体） | `CONDITIONAL` | `STRUCTURE` | 视图体：无（需 SPI） | 不生成；只允许显式 `<rollback>` |
| `sql` | 无 | `IMPOSSIBLE` | `NONE` | 无 | 不生成 |
| `customChange` | 无 | `IMPOSSIBLE` | `NONE` | 无 | 不生成 |
| `eql` | 无 | `IMPOSSIBLE` | `NONE` | 无（EQL 数据面 WI18） | 不生成 |
| `dbTypeFilter` | 无 | `IMPOSSIBLE` | `NONE` | 无 | **`IMPOSSIBLE`**（声明即如此；嵌套未实现，当前只允许包 `sql` / `customChange`） |
| `insertData` | `deleteData`（按 PK） | `CONDITIONAL` | `DATA` | 变更列值 + ORM 主键元数据 | 内部逆模型：参数化 delete；PK 列值不全（生成键）→ 不生成 |
| `updateData` | `updateData`（旧值） | `CONDITIONAL` | `DATA` | ORM 查询 + EQL 谓词 + 实体映射 | 内部逆模型：参数化 update（旧值 + PK 谓词；若正向改 PK，则以**新 PK** 为谓词、**旧 PK** 为 SET 值）；单行、非 legacy 谓词、ORM 映射齐全才生成 |
| `deleteData` | `insertData`（旧行） | `CONDITIONAL` | `DATA` | ORM 查询 + EQL 谓词 + 实体映射 | 内部逆模型：参数化 insert（整行旧值）；单行、非 legacy 谓词、ORM 映射齐全才生成 |

- **数据逆的内部承载（B2/Blocker，lead 已批准方向）**：
  - 不扩展用户迁移模型（不新增 `migration.xdef` 元素/属性）。数据逆使用**手写的内部 `DbChangeModel` 子类**（专用内部 type token，不出现在 `migration.xdf`，`DslModelParser` 不会产出它）+ **内部 handler 注册**（同一 handler 注册表，非用户可见）。
  - 内部 handler 把逆变更渲染为既有 `DmlStatement`（SQL 文本 + 有序参数）：标识符全部经 `IDialect` 转义/规范化，值全部是 `?` 占位符绑定；随后由既有 `executeChange` → 渲染器 → 语句执行器 → 账本执行。**没有第二执行路径**，也不绕过 handler。
  - 身份：逆 change id、配对的正向 change id/位置、账本用的声明逆类型 token、目标列类型元数据。
  - 它由正向变更 + 已捕获 before-image 生成，不经 `DslModelParser`，不写回迁移文件；读取经 ORM（`IOrmTemplate` / `IOrmSession`）。
  - **无字符串拼接**：SQL 文本只含占位符；测试断言最终 SQL 不含数据字面量，且参数按序等于期望值（参数绑定断言）。
  - 列类型只支持 ORM 元数据可表达的标量类型；不可保真（BLOB/CLOB，以及实测不能往返的 TIMESTAMP/DECIMAL 等）→ `IMPOSSIBLE` 并写原因。
  - `dbTypeFilter` 逆保持 `IMPOSSIBLE`（声明即 `IMPOSSIBLE/null/NONE`；嵌套未实现）。
  - 若改为保留固定模板执行路径，必须先改 design 02 §七/04 并记录偏离；本计划不采用。
- **`alterColumn` 的正向语义逐属性定义**：`newType`=列类型；`newSize` / `newDecimalDigits`=类型参数（需要旧值来源，当前无）；`newNullable`=可空性；`newDefault*`=缺省值；`newRemark`=注释；`newColumnName`=改名。逆只恢复每个被设置属性的旧值；旧 nullable/default/comment/size/precision 不可读时，只要该属性被设置就整体 `IMPOSSIBLE`。等价测试比较**可读的 native type 文本**（`IDialect` 对读到的 `StdSqlType` + 已知参数稳定渲染），不只比较 `StdSqlType`；precision/scale 不可读列入不覆盖方面。
- **数据变更的实体解析与模型归属**：当前数据变更模型用 `tableName` + `where`（`model/_gen/_UpdateDataChange.java:150,188`、`_DeleteDataChange.java:98,136`、`_InsertDataChange.java:143`），而 design 02 §4.2 写实体名 + 属性名；该模型契约归 **WI1**。本 WI 用 `IOrmModel.getEntityModelByTableName`（`IOrmModel.java:43`）兼容两种形态，不在 WI11 改模型。
- **最小列投影**：`update` 捕获被更新列 + PK；`delete` 捕获整行；`dropColumn` 捕获被删列 + PK（仅审计，逆仍 `IMPOSSIBLE`）。测试断言未选列不出现在图像中。
- **等价判据**：可观察方面 = `existsTable/Column/Index/View`、`getTableMeta` 的字段名与 `StdSqlType`、数据行值（数据逆）；**不可观察方面** = nullable、default、size、precision/scale、comment、PK 标记、索引/视图/外键定义。不可观察方面本轮测试明确不覆盖（需 WI19 的 `ISchemaMetaProvider`），测试注释必须列出。
- 多行批量数据恢复超出 WI11 出口（lead 2026-12-23 已裁决），登记为 successor；本 WI 对相应位置给出类型化拒绝，不隐式保留在 scope。
- **理由**：design 02 §七的来源分级；design 03 §三/§六（元数据能力边界）；`IDataFieldMeta` / `IDataSetMeta` 的实际字段；ORM 元数据 `IOrmModel.java:43`。
- **备选/被拒**：
  - 为不可逆类型生成「尽力」逆：会制造假可逆；拒绝。
  - 用当前数据库重建缺失定义：违反「只消费 apply 时捕获」；拒绝。
  - 在数据逆中拼接 PK 谓词字符串：注入与方言风险；拒绝，改为参数化内部模型。

### D4 before-image 的内容模型

- **决策（建议）**：
  - 版本化自描述文档（`formatVersion` + 分节）：
    - 身份：version、applyAttempt、changeId、changeType。
    - `status`：`CAPTURED` / `NOT_CAPTURED` / `UNREADABLE`（与既有三值消费契约一致）。
    - `capturedAspects`：`STRUCTURE` / `DATA` / `STRUCTURE_AND_DATA`。
    - `reason`：类型化 token + 简短说明；**只含原因，不含内容**。
    - `structure`：逐方面条目（列类型、nullable、default、comment、PK、索引定义、视图定义、外键定义、表列清单）。每个条目要么 `CAPTURED(value)`，要么 `UNAVAILABLE(reason, requiredSource)`；**不允许静默缺失**。
    - `data`：逻辑实体/表名、列清单（逻辑名 + `StdSqlType`）、按稳定顺序的行、行数、每行的行标识（PK/唯一键）。
  - 不存渲染后的 SQL；只存逻辑名与类型化值，因此可对任意目标方言重新渲染。
  - 来源分级严格按 design 02 §七：数据行只能来自 `IOrmTemplate` / `IOrmSession` 实体查询；列类型只能来自 `IJdbcTemplate.getTableMeta` 的 `IDataSetMeta` / `IDataFieldMeta`；列细节与索引/视图/外键定义只能来自 `ISchemaMetaProvider`（当前不存在，归 WI19）。
  - 旧账本行缺列（头部与内容为 null）→ provider 返回 `NOT_CAPTURED`（类型化原因：legacy row has no before-image）；只有未知 `formatVersion` 或内容损坏 → `UNREADABLE`（类型化失败），不做 best-effort 解析。
  - 内容访问是**内部 seam**：`IBeforeImageProvider` 保持无内容字段；只有逆生成器在同一次调用内读取内容。内容不得返回给补偿器、日志、错误消息或指标。
  - **序列化契约**：JSON + `formatVersion`；值编码必须保真（DECIMAL 用十进制字符串保留精度、TIMESTAMP 用 ISO-8601、null 显式、每个值带列逻辑名与 `StdSqlType`）。文档往返测试：写入 → 读出 → 生成同一逆（同一 SQL 模板与参数序列）。未知 `formatVersion` 或损坏 → `UNREADABLE`，不做 best-effort 解析。
  - **头部与内容分离**：`status` / `capturedAspects` / `reason` 是可单独读取的小列或头部；只有内容是大 CLOB。可补偿性判定只读头部，不加载内容。
- **理由**：design 02 §七（来源唯一且分级）、04 §6.2（只消费 apply 时捕获）、`IBeforeImageProvider` 的既有契约（`:10-28`）。
- **备选/被拒**：
  - 存渲染后的 SQL：方言绑死、无法跨库重放、无法审计；拒绝。
  - 只存不透明 blob：无法表达「哪些方面已捕获」；拒绝。
  - 扩展 `IBeforeImageProvider` 暴露内容：违反 WI8 的内容隔离契约；拒绝。

### D5 before-image 的存储与账本形态（Protected Area）

- **决策（建议）**：
  - `NopDbMigrationChange` 增：`beforeImageStatus`（可空 VARCHAR）、`beforeImageKind`（可空 VARCHAR）、`beforeImageReason`（可空 VARCHAR）三个小列 + `beforeImage`（可空 CLOB，内容是 D4 的版本化文档）。头部可单独读取，内容只在逆生成时读取。头部三列是**唯一事实源**：CLOB 文档只含身份与 payload（structure/data），不重复 status/aspects/reason；读取时若文档含同名头字段，必须与列相等，否则 `UNREADABLE`。
  - 标准账本读路径**永不选择这些列**（尤其内容 CLOB）：`MigrationLedgerStore` 的列投影显式排除它们，行映射不触碰它们；头部由一个轻量读取入口按 `(version, attempt, changeId)` 返回，内容只有一个专用入口返回且只被逆生成器调用。
  - 不新建第三张账本数据表：G-1(a) 已裁决 history + change 两张；第三张会重开 Gate。
  - 不复用 `error_message`（WI8 D10 已拒绝）。
  - 引导：新增可空列属于既有「只加列/建索引」自愈范围（`existsColumn` + `DdlSqlCreator.addColumn`），不需要 `upgrade-ledger` 新阶段；但必须回归旧账本自愈测试，并证明标准查询不读该列。
  - 保留：随 change 行存在；`repair --remove-failed` 删除行即删除图像；本 WI 不做自动清理（L11 账本归档另属）。
  - **provider 的生命周期（B1，lead 已批准）**：before-image provider 是**每命令**创建的命令会话对象（基于该命令的账本 store + ORM 模板），不是 `MigrationEngine` 的单例字段；`setBeforeImageProvider` 从公共面移除，写入口登记表同步删除该非命令条目，覆盖测试同步。这是**有意的公共 API 破坏**：同 Phase 更新全部调用方/测试（`FailureDisposition`、`TestMigrationWriteEntryRegistry` 及引擎/仓库测试）。
  - **命令会话载体**：每命令创建的会话对象携带账本 store、ORM 模板、before-image provider 与策略；`FailureDisposition`、`MigrationRecoveryGate`、`MigrationRecovery` 都从该会话取得 provider（不再从 engine 单例读取）。接线测试断言三者收到的是**同一命令**的 provider。
  - ORM 模板由容器接进 `NopDbMigrationCommandFactory` 与 `DbMigrationStartupInitializer`，经 `MigrationContextFactory` 传入 context；缺失时捕获给出类型化 `NOT_CAPTURED`，不静默用当前库重建。
- **Protected Area（lead 2026-12-23 已裁决：批准）**：该列改 `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml`，并需官方生成器重生成实体 `_gen`（禁止手改）。它确属 ORM Protected Area；本计划就是 plan-first 的载体，必须交付 owner-doc 证据（设计 `01` §6.1 与 `03-dialect-and-ddl.md`）、账本自愈加列（可空 CLOB、标准投影排除）与 ORM 加载/读写往返测试。roadmap 矩阵仍写「否」，需 coordinator 同步为「是（账本 ORM，plan-first）」；在同步前以本计划的裁定记录为例外依据（不把「否」解释成事实）。
- **理由**：design 01 §6.1（`MigrationChange` 承载 before-image）、02 §七（写入变更账本）、04 §十一（敏感数据只写账本）。
- **备选/被拒**：
  - 独立 before-image 表：违反 G-1(a) 的两表裁决；除非重开 Gate；暂拒绝。
  - 侧车文件/外部存储：账本与图像不一致、不可事务、不可移植；拒绝。
  - 放 `error_message`：语义混叠、敏感数据边界不清；拒绝。

### D6 捕获时机、上限、失败语义与敏感数据

- **决策（建议）**：
  - **时机**：正向 apply 循环中，插入 change 的 `RUNNING` 意图行、守卫判定为 `UNSATISFIED`（即确实要执行）之后，执行语句之前。守卫 `SATISFIED`（记 `ALREADY_SATISFIED`）不捕获。
  - **写面**：捕获结果写回同一 change 行（按主键 + `state=RUNNING` 条件更新；不改变状态）。
  - **策略不满足 / 来源缺失 / 超限**：写 `NOT_CAPTURED` + 类型化原因，迁移继续（捕获是回滚证据，不是 apply 的前置）。绝不静默。
  - **存储/写入失败**：按账本写失败处理——立即中止，行保持 `RUNNING`（design 04 §4.3），不执行后续变更。
  - **序列化失败**：`NOT_CAPTURED`（类型化原因），绝不存半截内容。
  - **上限**：每变更 `max-rows`（建议缺省 10000）与 `max-bytes`（建议缺省 1 MiB），可配置；查询以 `max-rows+1` 探测溢出，绝不无界加载。超限 → `NOT_CAPTURED`（原因写明触发的上限），不截断、不存部分图像。
  - **容量而非存储失败**：写入前按序列化字节数与已知方言 CLOB 容量判定；若数据库仍以 data-too-long 类错误拒绝，按 nop-dao 的**类型化错误码**映射为 `NOT_CAPTURED`（不按错误文本判断），不得让 apply 失败；其余账本写失败才中止并保留 `RUNNING`。边界测试：`max-bytes`、`max-bytes+1`、CLOB 容量、容量+1。
  - **事务作用域（Major）**：捕获写与变更执行在同一个迁移单元（支持 DDL 事务时）；非事务路径各自独立提交。ORM 读取必须绑定同一 `MigrationTransactionCoordinator` 单元事务与同一 querySpace（不另开 session/连接、不路由从库）；测试断言 read-your-writes（捕获读到的行与随后 DML 的作用域一致）与连接预算（单元事务 1 + 锁续期 1 = 2，捕获不新增连接）。
  - **两条 apply 路径都接线**：支持/不支持 DDL 事务的路径各有捕获探针（`supportDdlTransaction=true` 覆盖路径只用 DML 证据，不声称 DDL 回滚）。
  - 捕获写成功而变更未执行是允许的残留证据（补偿只配对已执行行）。
  - **敏感数据**：内容只进账本；日志/错误/指标/`toString` 只允许 status、capturedAspects、reason、change id。测试用哨兵值断言日志与错误消息不含内容。
  - 捕获查询只经 `IOrmTemplate` / `IOrmSession` 与 `IJdbcTemplate.getTableMeta`，不经裸 JDBC。
  - ORM 运行时缺失、实体映射缺失、legacy SQL 谓词 → `NOT_CAPTURED` 类型化原因（不是猜测）。
- **理由**：G-8(a)、design 02 §七、04 §十一、零裸 JDBC 约束。
- **备选/被拒**：
  - 捕获失败即让 apply 失败：会把「回滚证据不足」升级成「迁移不能执行」，与「捕获是证据」冲突；除非未来引入显式策略（本计划不引入）；暂拒绝。
  - 超限时截断保存：会把不完整当完整，回滚会丢数据；拒绝。
  - 捕获放在守卫之前：会对不执行的变更浪费读取，且与意图行不一致；拒绝。

### D7 `capture-before-image` 与 `allow-destructive-rollback` 的消费

- **决策（建议）**：
  - `capture-before-image` 三值：
    - `never`：不捕获。
    - `destructive`（缺省）：当 `beforeImageRequirement != NONE` 且 `reversibility ∈ {CONDITIONAL, LOSSY, IMPOSSIBLE}` 时捕获。
    - `always`：当 `beforeImageRequirement != NONE` 时捕获（包含 `EXACT` 但有结构需求的类型）。
    - 未知值 → 配置类型化错误，不回落缺省。
  - 策略只在**捕获时**生效；provider 只按账本内容返回三值结果，绝不用当前策略重新解释已捕获图像（改变策略不追溯）。
  - `allow-destructive-rollback` **只控制执行**，不控制捕获：缺省捕获破坏性变更（G-8(a)）；`--allow-destructive` 只是本次命令的显式覆盖。
  - 破坏性判定与 WI8 `CompensabilityEvaluator` 同一实现（单一策略表），扩展到 rollback 命令；不另写第二套。
  - `destructive` 的定义基于声明（`reversibility` + `beforeImageRequirement`），不基于类型名清单。
  - rollback/compensation 在以下情况要求 allow-destructive：`LOSSY` 逆；`CONDITIONAL` 逆但 before-image 不满足逆实际消费的方面；`IMPOSSIBLE` handler 且存在显式 rollback（lead 2026-12-23 已裁决：允许但必须 allow-destructive，见 D9）。
  - `capture-before-image` 加入 `MigrationContext`、`MigrationEntryConfig`、`MigrationContextFactory`、`withJdbcTemplate` 拷贝与 CLI 共享选项。
- **理由**：G-8(a)、design 01 §十配置表、02 §七、04 §6.2。
- **备选/被拒**：
  - 只在 `always` 时捕获：违反 G-8(a)；拒绝。
  - 破坏性判定按类型白名单：WI6 已裁定声明派生；拒绝。

### D8 `rollback` 的选择器与顺序语义

- **决策（建议）**：
  - 恰好一个选择器：`--last` / `--count N`（N≥1）/ `--to V`；零个或多个 → 类型化用法错误。
  - `--last`：最近一个**已应用行**的版本（`SUCCEEDED` 或 `MARKED_RAN`）；若它不是 `SUCCEEDED` → 类型化拒绝（不静默跳过）。
  - `--count N`：最近 N 个**已应用行**；不足 N → 类型化错误（不静默截断）；其中任一不是 `SUCCEEDED` → 类型化拒绝。
  - `--to V`：回滚所有版本号严格大于 V 的已应用行；**V 及其以下保持不动**。V 必须已知（账本已应用或解析集合中存在）→ 防笔误；V 未应用时仍以 V 为下界（不清空、不猜测）；选择为空 → 类型化错误；选中行中任一不是 `SUCCEEDED` → 类型化拒绝。
  - 旧 `--version V` / `rollback(String version, ...)`：**保留**（lead 2026-12-23 已裁决：保留为 `--to` 的兼容别名，不能破坏 WI9 已交付的公共 CLI 契约）。实现口径：与 `--to` 共用选择/预检管线，但 `--version V` 的选择集合固定为 `{V}` 且要求 V 是最新已应用（WI9 既有语义）；若把别名字面解释为 `--to V`（V 保持已应用），会改变 WI9 行为，故不采用。文档注明规范形态是 `--to/--count/--last`（设计 04 §8.2）。`--version` 与三选择器互斥；它同时是 D10 中 `ROLLING_BACK` 续跑的入口（该场景例外于「V 必须最新已应用」）。
  - **参数形状校验在 picocli（退出码 2）**：恰好一个选择器、`--count N` 的 N≥1；**语义错误在 engine（退出码 1）**：N 超过可用数、`--to` 未知版本、空选择、选中行不可回滚。
  - 顺序：按 `MigrationVersionComparator` 降序，不按字符串序。
  - 选择在**全部非 baseline 已应用行**（`SUCCEEDED` 与 `MARKED_RAN`）上按版本序计算；被选中的 fake / `MARKED_RAN` 行 → **整个命令类型化拒绝**并提示 `rollback --fake`（WI13）；baseline 行排除且不阻塞。理由：跳过会让较新行保持已应用而回滚较旧行，形成乱序回滚；baseline 行按 design 04 §7.3 不参与回滚。
  - 执行前完成全部目标的预检（D9），任一目标不合格 → 零写入、零 DDL。
  - 每个目标迁移独立回滚 attempt；失败即停，不回滚更早迁移。
- **理由**：design 04 §6.3（选择目标、倒序、每迁移一个尝试）、01 §5.3、§7.3（baseline 不参与回滚）。
- **备选/被拒**：
  - `--count` 不足时回滚全部：静默改变用户意图；拒绝。
  - `--to` 不要求 V 已知：一个笔误会回滚全部；拒绝。
  - 字符串序：`1.10 < 1.9`；拒绝。

### D9 `rollback` 的预检、破坏性判定与拒绝面

- **决策（建议）**：对选择中的每个版本，在任何写入前完成：
  1. 对**高于选择下界的全部 history 行**做状态门：`SUCCEEDED` 通过；`MARKED_RAN`（fake）→ 拒绝并给出可执行路径；`FAILED` / `DIRTY` / `RUNNING` → 拒绝并要求先 `repair` / `--resume` / 恢复；`ROLLING_BACK` → 拒绝，除非是 `--version V` 的 ROLLBACK attempt 续跑且无 `RUNNING` 逆操作行（D10）；`history.baseline=true` 的行排除且不阻塞；`ROLLED_BACK` 不在已应用集合内。
  2. 迁移模型可解析且唯一（缺失、重复 → 类型化拒绝）。
  3. `rollback/impossible=true` → 拒绝。
  4. 显式 rollback 或逆注册表能为**每个**正向位置给出逆操作；否则拒绝并列出位置。
  5. 每对逆操作可渲染（用目标方言预渲染，不执行）。
  6. 破坏性判定：任一逆需要破坏性权限而 `allow-destructive-rollback` 未生效 → 拒绝（`--allow-destructive` 可覆盖）。
  7. 无 `RUNNING` 正向/逆操作行、无混合 attempt 形状。
  - 拒绝携带 version、change id、原因与可选动作；零写入。
  - `MARKED_RAN` 的可执行路径：该行没有数据库效果；若确认无效果，由 DBA 做显式账本修正（记审计），或等待 `rollback --fake`（WI13）。不把未交付命令作为唯一出路。
  - **lead 2026-12-23 已裁决（与 WI8 既定裁定一致）**：`rollback/impossible=true` **永远拒绝**；handler 级 `IMPOSSIBLE` 只有在配对位置存在显式 `<rollback>` 且 `allow-destructive-rollback=true` 时才允许，否则拒绝。设计 02 §七 的两种表述（「无来源时要求显式 rollback」 vs 「IMPOSSIBLE 回滚直接拒绝」）列为 owner-doc 澄清项，统一口径为：handler `IMPOSSIBLE` 没有自动逆；显式 `<rollback>` 是唯一来源；破坏性由 `allow-destructive-rollback` 授权。
- **理由**：design 04 §6.3、02 §七、01 §5.3。
- **备选/被拒**：回滚前不预检、边执行边发现 → 会留下半完成状态；拒绝。

### D10 `rollback` 的运行身份、账本、可重入与失败终态

- **决策（建议）**：
  - 每个版本一条独立 ROLLBACK attempt：history `attempt`=回滚 attempt、`attempt_kind=ROLLBACK`、`apply_attempt` 保持被补偿的正向 attempt；逆操作 change 行 `run_kind=ROLLBACK`、`attempt`=回滚 attempt、`apply_attempt`=正向 attempt；正向行只写 `compensated_by_attempt` 与 `COMPENSATED`，永不覆盖/删除。
  - 逐条逆操作 `RUNNING → SUCCEEDED/FAILED`；失败时正向行 `COMPENSATION_FAILED`（不写 `compensated_by_attempt`），history 置 `DIRTY`（`ROLLING_BACK → DIRTY`），剩余逆操作写 `SKIPPED`，**不继续更早版本**；`failFast` / `failOnError` 不能越过 `DIRTY`。
  - **正向行循环规则（Major）**：按位置稳定配对；正向行 `ALREADY_SATISFIED` → 跳过逆操作、不写 `compensated_by_attempt`、不改变该行状态；预检拒绝其他非 `SUCCEEDED` / `ALREADY_SATISFIED` 的正向行。加回归测试。
  - 成功：`ROLLING_BACK → ROLLED_BACK`，保留审计；下一次 `migrate` 从 `PENDING` 新 attempt 重新应用。
  - 可重入：
    - 同一 attempt 内：已 `SUCCEEDED` 的逆操作行跳过；正向行已 `COMPENSATED` 跳过；绝不重复执行。
    - **lead 2026-12-23 已裁决：`rollback` 不能从 `DIRTY` 直接续跑**，不新增 `DIRTY → ROLLING_BACK` 边。`DIRTY` 必须先经 `repair`（`--compensate` / `--remove-failed` / `--mark-applied`）或 `--resume` 处理；普通 `rollback` 对 `DIRTY` 类型化拒绝并有测试。
    - **可重入的具体场景（公共入口测试）**：回滚进程在逆操作中途被杀 → history 为 `ROLLING_BACK`（`attempt_kind=ROLLBACK`），已有部分逆操作 `SUCCEEDED`、部分正向行 `COMPENSATED`。以 `--version V` 再次调用 rollback：若没有 `RUNNING` 逆操作行，则在**同一 attempt** 续跑（不改状态、不新增边），跳过已成功逆操作与已补偿正向行，最终写 `ROLLED_BACK`；若存在 `RUNNING` 逆操作行 → 类型化拒绝，先走恢复/repair。
    - 重入查找按 `apply_attempt` + `run_kind=ROLLBACK`（复用 WI8 的 `loadChangesByApplyAttempt`）。
  - 不删除 history/change 行来掩盖失败。
  - `repair --compensate` 的命名例外（history 保持 APPLY attempt）不适用于本命令。
- **理由**：design 01 §5.3（回滚命名契约）、§6.1/§6.2、04 §6.3。
- **备选/被拒**：
  - 失败后继续回滚更早迁移：G-3/设计明确拒绝（放大数据丢失）。
  - 回滚 attempt 覆盖 `apply_attempt`：破坏重入与审计；拒绝。
  - 成功后删除 history 行：丢失审计；拒绝。

### D11 `rollback --dry-run`

- **决策（建议）**：
  - 只读：不写账本、不执行 DDL/DML；按 design 04 §8.5 属非命令，不持整轮锁（但读主库）。
  - 使用与真实运行相同的选择、预检、逆生成与破坏性**计算**；输出逐版本逆计划（change id、正向类型、逆类型/id、是否破坏性、before-image 状态），不输出内容。
  - 与真实运行的差别只有两点：不执行、不写账本；且不**强制** `allow-destructive-rollback`（只标注「真实运行会被拒绝」）。其余阻塞原因（缺失模型、不可生成逆、`impossible`、选中行不可回滚）与真实运行同样判定，但**汇总全部 finding** 而不是首个即抛：每个版本/位置都有条目，命令整体 `success=false`，CLI 退出码 1。
  - 零账本写入、零业务语句由测试断言（探针计数）。
- **理由**：design 04 §6.3（支持 `--dry-run`）、§8.5（只读入口）、WI14（渲染器共用；本 WI 只做 rollback 预览）。
- **备选/被拒**：
  - dry-run 持整轮锁：design 04 §8.5 明确非命令；拒绝。
  - dry-run 不校验逆可生成：会给出虚假成功预览；拒绝。

### D12 与恢复分类器、补偿框架的单一事实源

- **决策（建议）**：
  - **一个逆解析实现，两种模式**：内容模式（返回可执行逆，供 rollback 命令、`CompensabilityEvaluator`、`MigrationRecovery.plan`、`MigrationCompensator` 使用）与 **identity-only 模式**（只返回确定性的逆 id/type/位置/计数/状态，不读 before-image 内容）。`MigrationRecoveryClassifier.classifyRollback`（现 `rollbackInverseChanges`，`core/MigrationRecoveryClassifier.java:706-715`）只用 identity-only 模式；它依赖该模式，不依赖内容。
  - identity-only 模式的期望集合**排除 `ALREADY_SATISFIED` 正向位置**（它们不产生逆行），或为跳过位置写显式账本行；两向测试（R14A 可收尾 `ROLLED_BACK` / R14B 判 `DIRTY`）覆盖两种选择。
  - 显式 `<rollback>` 仍按既有位置比较。
  - 破坏性判定同样只有 `CompensabilityEvaluator` 一份。
  - `CompensabilityReason.INVERSE_REGISTRY_UNAVAILABLE` 的语义改为「该位置没有可用的逆生成器」，不再是「注册表尚未实现」。
- **理由**：SSOT；WI8 D3/D4；design 01 §四。
- **备选/被拒**：rollback 与 repair 各写一套逆解析：必然漂移；拒绝。

### D13 与 WI8 / WI13 / WI17 / WI19 的边界

- **决策（建议）**：
  - **WI8**：拥有补偿决策/执行、repair 入口、before-image 消费契约；WI11 扩展逆来源与捕获，不重写补偿器。
  - **WI13**：拥有 `repair` / `validate` / `info` / `baseline` / `fake` / out-of-order 的命令面；WI11 不实现这些命令，只保证 rollback 结果落账本后可被既有状态词表读取（`ROLLED_BACK` 已存在）。
  - **WI17**：真库矩阵；WI11 只在 H2 上证明，H2 DDL 隐式提交，不声称 DDL 事务。
  - **WI19**：`ISchemaMetaProvider` / `ISchemaDiffProvider`；WI11 不定义、不实现 SPI，只把无来源的逆标 `IMPOSSIBLE` 并在 manifest 记 `UNAVAILABLE(requiredSource=ISchemaMetaProvider)`；WI19 交付后可机械扩展 D3 表中受影响行。
  - **WI18**：EQL 数据面；`eql` 逆在 WI18 前 `IMPOSSIBLE`。
- **理由**：roadmap 依赖矩阵（`nop-db-migration-v2-roadmap.md:93-101`）与各 WI 行边界。
- **备选/被拒**：在本 WI 顺手定义元数据 SPI：会与 WI19 的范围和保护面重叠；拒绝。

### D14 CLI 面、写入口登记与审计

- **决策（建议）**：
  - CLI：`db-migration rollback` 增 `--to/--count/--last/--dry-run`，保留 `--version` 兼容别名（lead 2026-12-23 裁定）；共享 `--allow-destructive-rollback` 已有；新增 `--capture-before-image`（或只走配置键）。CLI 是薄适配器，不复制选择/预检逻辑。
  - 写入口登记：新增的 `MigrationEngine` 公共方法（多版本 rollback、dry-run、可能的选择型重载）必须在 `MigrationWriteEntryRegistry` 登记为 `COMMAND`（写）或非命令（dry-run），并由 `TestMigrationWriteEntryRegistry` 反射覆盖；未登记视为契约缺口。
  - 审计：每次 rollback 每个版本写结构化日志：command、version、forwardAttempt、rollbackAttempt、inverseCount、destructive、terminalState、duration；失败 WARN。禁止 before-image/数据值/连接串。
  - 不新增指标名/事件 SPI（WI20）。
- **理由**：design 04 §8.2/§8.5/§九；`MigrationWriteEntryRegistry` 既有契约。
- **备选/被拒**：CLI 自己实现选择/预检：会与引擎语义漂移；拒绝。

## Execution Plan

> **Phase 依赖是硬约束**：Phase 1（逆注册表与配对）是 Phase 2–4 的前置；Phase 2（before-image）依赖 Phase 1 的逆生成契约；Phase 3（rollback 选择器/账本）依赖 Phase 1，并在 Phase 2 的破坏性判定可用后完成全部门；Phase 4（往返与端到端证据）依赖 Phase 1–3；Phase 5（回归与收口）依赖 Phase 1–4 全部 Exit Criteria 为 `[x]`。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把 Status 改为 `completed`。

### Phase 1 - 逆注册表契约、EXACT 结构逆与配对优先级

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`（逆生成契约与声明）、`render/`（18 类型逆生成器与声明一致性）、`core/`（`MigrationHandlerRegistry`、`CompensabilityEvaluator`、`MigrationRecovery`、`MigrationCompensator`、`MigrationEngine` 的单版本 rollback 路径）、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/`（新增 `TestInverseRegistry`、`TestRollbackPairing`，更新 `TestCompensationFramework`、`TestRollbackByVersion`、`TestChangeDeclarations`）

- Item Types: `Feature | Decision | Proof | Fix`

- [x] `Decision`：D1 注册表形态（handler 表上的逆生成视图、注册表构建期一致性校验、纯生成、确定性 id）。
- [x] `Feature`：逆生成契约（输入正向模型 + before-image + ORM 视图；输出普通变更模型；失败类型化）；不返回 null/空列表。
- [x] `Feature`：注册表一致性校验：`IMPOSSIBLE ⇔ 无生成 ⇔ inverseChangeType=null`，且生成类型等于声明类型。
- [x] `Feature`：`EXACT` 类型逆生成：`renameTable`（交换）、`renameColumn`（交换）、`createIndex → dropIndex`、`createView → dropView`。
- [x] `Feature`：`LOSSY` 类型逆生成：`createTable → dropTable`、`addColumn → dropColumn`；接入破坏性门（`allow-destructive-rollback`）。
- [x] `Fix`：显式 `<rollback>` 优先；计数不一致从 WARN 改为类型化拒绝（D2）。
- [x] `Feature`：补偿框架消费注册表（`CompensabilityEvaluator` 不再固定报 `INVERSE_REGISTRY_UNAVAILABLE`；`MigrationRecovery.plan` / `MigrationCompensator` 使用同一逆解析）。
- [x] `Decision`：导入的 v1 history 行没有正向 change 行时只允许显式 `<rollback>`（design 04 §7.7）。
- [x] `Proof`：逐类型矩阵测试——18 个类型每行都有显式判定（可生成 / `IMPOSSIBLE` + 原因），没有 null 或空实现。
- [x] `Proof`：注册表一致性正例 + 三类负例（`IMPOSSIBLE` 却声明逆类型、可逆却无生成、生成类型与声明不符）。
- [x] `Proof`：配对测试（显式优先、计数少于/多于正向、导入行、`R__` 只配对当前 attempt）。
- [x] `Proof`：破坏性逆未授权拒绝、授权执行；`rollback/impossible=true` 永远拒绝。
- [x] `Proof`：没有第二张分派表（反射/源码断言只有一处类型→逆映射）。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] 18 个变更类型每个都有显式逆判定并逐行有测试引用；不存在返回 null / 空列表 / 静默跳过的逆生成。
- [x] 注册表构建期一致性校验有正例与三类负例。
- [x] `EXACT` 四类生成的逆类型与关键属性正确（属性断言测试）。
- [x] `createTable` / `addColumn` 的 `LOSSY` 逆在未授权时类型化拒绝、授权时执行。
- [x] 显式 rollback 计数不一致 → 类型化拒绝且零逆操作执行（替换现有 WARN）。
- [x] 同一位置同时可生成与显式声明时，执行的是显式逆。
- [x] `rollback/impossible=true` 永远拒绝。
- [x] 补偿（`repair --compensate`）使用同一逆解析：`INVERSE_REGISTRY_UNAVAILABLE` 只在无可生成逆时出现。
- [x] **端到端验证**：文件驱动迁移 apply → 单版本 rollback → 结构等价 + 账本 `ROLLED_BACK`。
- [x] **接线验证**：rollback 入口调用逆解析（探针/记录型断言），不是测试直接调用生成器。
- [x] **无静默跳过**：禁止无状态、无原因的 `continue` / 空体 / `TODO`。允许的跳过清单只有：(a) 正向行 `ALREADY_SATISFIED`（位置已消费，账本有状态）；(b) 正向行已 `COMPENSATED`；(c) 配对逆操作已 `SUCCEEDED`（只补写正向标记）。每个跳过都有账本状态与结构化日志原因。
- [x] owner-doc：若 §七 需要澄清（逆生成失败原因、显式/生成不混用），同 Phase 更新 `ai-dev/design/nop-db-migration/02-migration-model.md` §七；否则 `No owner-doc update required`。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入；本执行者按指令不写共享面，待 coordinator 写入后勾选）。

### Phase 2 - before-image 捕获、存储与 `capture-before-image` 策略

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`（内容访问 seam；保持 `IBeforeImageProvider` 无内容）、`core/`（捕获器、策略、`MigrationContext`、`MigrationEntryConfig`、`MigrationContextFactory`、ORM 接缝）、`ledger/`（列专用读写、投影排除）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/sdk/MigrationSdk.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/initialize/DbMigrationStartupInitializer.java`、`src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml` 与生成实体（lead 2026-12-23 已批准）、`render/`（`CONDITIONAL` 逆生成）、`DbMigrationErrors.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/NopDbMigrationCommandFactory.java`；`src/test/java/io/nop/db/migration/`（新增 `TestBeforeImageCapture`、`TestBeforeImagePolicy`、`TestBeforeImageWiring`，更新 `TestMigrationLedgerModel`、`TestMigrationContextFactory`、`TestMigrationHandlerRegistry`、`TestMigrationWriteEntryRegistry`）；`nop-runner/nop-cli-core/src/test/java/`（CLI 入口接线）

- Item Types: `Decision | Feature | Proof | Fix`

- [x] `Decision`：D4 内容模型（分节、逐方面 CAPTURED/UNAVAILABLE、不存 SQL、版本化）。
- [x] `Decision`：D5 存储形态（change 行列 + 投影排除；Protected Area 升级 lead 2026-12-23 已批准）。
- [x] `Decision`：D6 捕获时机、上限、失败语义与敏感数据边界。
- [x] `Decision`：D7 `capture-before-image` 三值与 `allow-destructive-rollback` 的消费。
- [x] `Feature`：`MigrationContext` 的可选 ORM 接缝（`IOrmTemplate`），带 `withJdbcTemplate` 拷贝语义；SDK 在缺失时仍类型化失败、存在时可用。
- [x] `Fix`：ORM 模板从容器经 CLI/startup 入口 → `MigrationContextFactory` → context 传入（B1，lead 已批准；`MigrationContext` 缺 `ormTemplate` 是与设计 04 §8.3 的已确认 drift）。
- [x] `Feature`：before-image provider 改为每命令创建（基于该命令的账本 store + ORM 模板）；删除 `MigrationEngine` 的单例 provider 字段与公共 setter，同步写入口登记表与覆盖测试（B1）。
- [x] `Feature`：apply 循环的捕获钩子（`RUNNING` 意图行之后、守卫 `UNSATISFIED` 之后、执行之前）。
- [x] `Feature`：`capture-before-image` 配置键接入 `MigrationEntryConfig` / `MigrationContextFactory` / CLI 共享选项；未知值类型化失败。
- [x] `Feature`：有界捕获（行数/字节上限、`max-rows+1` 溢出探测）与 `NOT_CAPTURED` 原因；CLOB 容量超限映射为 `NOT_CAPTURED`。
- [x] `Feature`：序列化契约（JSON + `formatVersion` + 值编码保真）与最小列投影（D3/D4）。
- [x] `Feature`：两条 apply 路径（事务/非事务）都接线捕获，各有探针。
- [x] `Feature`：provider 从账本读取三值结果（专用读取入口），永不读当前库重建。
- [x] `Proof`：ORM 加载/读写往返：写入 before-image → 专用读取 → 三值结果；标准投影不加载该列。
- [x] `Feature`：`CONDITIONAL` 逆生成：`alterColumn`（仅旧类型/改名等有旧值来源的方面）与单行 `insert` / `update` / `delete`；`dropColumn` 按 B3 不生成（只允许显式 `<rollback>`）。
- [x] `Feature`：manifest 与内部内容访问不进入日志/错误/指标/`toString`。
- [x] `Proof`：策略矩阵（`never` / `destructive` / `always` × 破坏性/非破坏性 × 有/无 before-image 需求）。
- [x] `Proof`：上限（恰好上限、超一行、超一字节）、有界查询、无部分内容落库。
- [x] `Proof`：provider 三值 + 无 null + 不读当前库（记录型 JDBC 断言没有重建查询）。
- [x] `Proof`：无 ORM 运行时、无实体映射、legacy SQL 谓词、生成键 → 类型化 `NOT_CAPTURED`，逆不生成。
- [x] `Proof`：旧账本自愈新增列并可读写；标准 `loadChanges` / 残留扫描不读取该列（SQL/投影断言）；旧行缺列（值为 null）→ `NOT_CAPTURED`（legacy 原因），损坏/未知版本 → `UNREADABLE`。
- [x] `Proof`：D3 表中可生成的 `CONDITIONAL` 行各有往返；不可生成的每行有类型化拒绝。
- [x] `Proof`：破坏性逆未授权拒绝、授权执行（与 WI8 同一策略实现）。
- [x] `Proof`：哨兵值断言日志与异常消息不含 before-image 内容。

Exit Criteria:

- [x] `capture-before-image` 三值各有行为测试；未知值类型化失败；缺省 `destructive`（G-8(a)）。
- [x] 破坏性变更在 `destructive`/`always` 下被捕获，非破坏性在 `destructive` 下不捕获、`always` 下捕获。
- [x] 捕获发生在 `RUNNING` 意图行之后、执行之前；`ALREADY_SATISFIED` 不捕获（事件序/探针断言）。
- [x] 超限 → `NOT_CAPTURED` + 原因，无部分内容落库；查询有界。
- [x] 内容不出现在日志/异常/指标/`toString`（哨兵值断言）。
- [x] provider 三值都有测试；无 null；永不读当前库重建。
- [x] 无 ORM、无实体、legacy where、生成键都有类型化原因。
- [x] 新列被自愈添加且标准查询不读取它。
- [x] CLI 与 startup 两个入口各有接线测试：容器中的 ORM 模板进入 context、provider 每命令创建（不是测试手工注入）；`MigrationEngine` 不再有单例 provider 设置面（反射/源码断言）。
- [x] read-your-writes 与连接预算（2 连接）断言通过；事务/非事务两条 apply 路径各有捕获探针。
- [x] 序列化往返（写入 → 读出 → 生成同一逆）通过；未知版本/损坏 → `UNREADABLE`；CLOB 容量边界超限 → `NOT_CAPTURED` 且 apply 成功。
- [x] 最小列投影：`update` / `delete` / `dropColumn` 三类图像只含规定列，未选列不出现。
- [x] 删除公共 `setBeforeImageProvider` 的有意破坏已记录，全部调用方/测试已更新；`FailureDisposition`、`MigrationRecoveryGate`、`MigrationRecovery` 从命令会话取得同一 provider（接线断言）。
- [x] `alterColumn`（仅类型/改名）与单行 `insert` / `update` / `delete` 各有往返测试；`dropColumn` 及 D3 表其余不可生成行各有拒绝测试。
- [x] **端到端验证**：apply 捕获 → 失败/显式 rollback → provider → 逆生成 → 执行 → 账本。
- [x] **接线验证**：捕获器在 apply 循环被真实调用；provider 在逆生成/补偿中被真实调用（探针）。
- [x] **无静默跳过**：每个不可用原因都写入 manifest；没有空 section 冒充已捕获。
- [x] Protected Area：lead 2026-12-23 已批准（本计划为 plan-first 载体）；`app.orm.xml` 变更经官方生成器重生成 `_gen`；`TestGeneratedArtifactBoundary` 绿。
- [x] 账本自愈加列（可空 CLOB）与标准投影排除各有测试；ORM 加载/读写往返（写入 → 专用读取 → 三值结果）通过。
- [x] owner-doc 证据：`01-architecture-baseline.md` §6.1（before-image 存储与读取边界）、`03-dialect-and-ddl.md`（列类型/方言渲染）、`02-migration-model.md` §七（内容模型/上限/来源）已同步；否则明确 `No owner-doc update required` 并给理由。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。
### Phase 3 - `rollback` 选择器、破坏性门与回滚账本

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/IMigrationEngine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`（多版本循环、预检、dry-run）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationRecoveryClassifier.java`（逆解析收敛）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java`（必要的回滚路径方法）、`MigrationWriteEntryRegistry.java`、`DbMigrationErrors.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationRollbackCommand.java`、`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/DbMigrationOptions.java`、`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliDbMigrationCommand.java`、`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestNopDbMigrationCommandFactory.java`；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（新增 `TestRollbackSelection`、`TestRollbackMultiVersion`）

- Item Types: `Feature | Decision | Proof | Fix`

- [x] `Decision`：D8 选择器与顺序语义（`--to` / `--count` / `--last`，兼容 `--version`）。
- [x] `Decision`：D9 预检、破坏性判定与拒绝面（含 `IMPOSSIBLE` + 显式 rollback 的已裁决口径）。
- [x] `Decision`：D10 运行身份、账本、可重入与失败终态。
- [x] `Decision`：D11 dry-run 语义。
- [x] `Decision`：D12 与恢复分类器/补偿框架的单一事实源。
- [x] `Feature`：引擎多版本 rollback 入口（选择 → 预检 → 逐版本执行）；`--dry-run` 只读入口。
- [x] `Feature`：CLI `rollback` 增 `--to` / `--count` / `--last` / `--dry-run`，保留 `--version` 兼容别名；互斥与用法错误退出码 2。
- [x] `Feature`：选择门对高于选择下界的全部 history 行做状态门（D9）；baseline 排除不阻塞；`MARKED_RAN` 拒绝并给出可执行路径。
- [x] `Feature`：正向行循环跳过 `ALREADY_SATISFIED`（不执行逆、不写 `compensated_by_attempt`），预检拒绝其他非 `SUCCEEDED` / `ALREADY_SATISFIED` 行。
- [x] `Feature`：参数形状校验在 picocli（退出码 2），语义错误在 engine（退出码 1）。
- [x] `Feature`：每个版本独立 ROLLBACK attempt；`compensated_by_attempt` 只写正向行，不覆盖正向行；失败 `DIRTY` 且停止。
- [x] `Feature`：可重入跳过（已成功逆操作、已补偿正向行）。
- [x] `Fix`：恢复分类器用无内容判定（逆 id/type/位置/计数/状态，不读 before-image）判定 ROLLBACK 残留（R14A/R14B 两向）。
- [x] `Feature`：新增公共入口在 `MigrationWriteEntryRegistry` 登记（COMMAND / 非命令）。
- [x] `Proof`：选择矩阵（三个选择器正例；零/多选择器、N=0、N 超可用、`--to` 未知版本、空选择 → 类型化错误且零写入）。
- [x] `Proof`：顺序（构造 1.9 / 1.10）。
- [x] `Proof`：预检任一失败 → 零写入、零 DDL（探针）。
- [x] `Proof`：破坏性未授权拒绝、`--allow-destructive` 执行。
- [x] `Proof`：多版本成功：每个版本独立 attempt、正向行状态 `COMPENSATED`、`apply_attempt` 不变、`compensated_by_attempt` = 各回滚 attempt。
- [x] `Proof`：第二个版本失败 → 该版本 `DIRTY`，第一个版本记录保留，更早版本零执行。
- [x] `Proof`：可重入具体场景（D10）：`ROLLING_BACK` + 部分已成功逆操作 → `--version V` 续跑 → `ROLLED_BACK`，已成功逆操作零重复执行；存在 `RUNNING` 逆操作时类型化拒绝。
- [x] `Proof`：`--dry-run` 零账本写入、零业务语句，且逆集合与真实运行一致（测试比对）。
- [x] `Proof`：baseline / fake / `MARKED_RAN` 行被显式排除或拒绝（不静默）。
- [x] `Proof`：`rollback` 对 `DIRTY`（及 `ROLLING_BACK`）类型化拒绝，提示 `repair` / `--resume`；不新增状态边。
- [x] `Proof`：缺失迁移模型、重复版本、`rollback/impossible=true` 在预检被拒绝。

Exit Criteria:

- [x] 三个选择器与兼容 `--version` 各有正例；全部非法组合有类型化错误且零写入。
- [x] 顺序按版本比较降序。
- [x] 预检失败零写入、零 DDL。
- [x] 破坏性门在未授权/授权两种情况下都有断言。
- [x] 每个版本独立 ROLLBACK attempt；正向行不被覆盖（state、`apply_attempt`、`compensated_by_attempt` 断言）。
- [x] 失败版本 `DIRTY`，更早版本零执行，已完成记录保留。
- [x] 可重入不重复执行（公共入口测试；接管方为 recovery/repair，见 D10）。
- [x] `ALREADY_SATISFIED` 正向行被稳定跳过：零逆执行、状态不变、无 `compensated_by_attempt`；非 `SUCCEEDED/ALREADY_SATISFIED` 正向行被预检拒绝。
- [x] 选择门覆盖高于下界的全部 history 行；baseline 不阻塞；`MARKED_RAN` 拒绝且错误给出可执行路径。
- [x] 恢复分类器两向测试通过（R14A / R14B），且判定不读取 before-image 内容。
- [x] `DIRTY` 的 rollback 被类型化拒绝并提示 repair/--resume；状态机边集合不变（无 `DIRTY → ROLLING_BACK`）。
- [x] `--dry-run` 零写入且逆集合与真实运行一致。
- [x] CLI 选项可解析、`--version` 兼容、未知组合退出码 2。
- [x] 新公共入口有写入口登记分类且反射覆盖测试通过。
- [x] **端到端验证**：多迁移文件 → migrate → `rollback --count 2` → 账本/结构断言 → `rollback --to` → 再 migrate。
- [x] **接线验证**：CLI → engine → ledger 全链；rollback 复用逆解析而不是 CLI 内逻辑。
- [x] **无静默跳过**：baseline 行排除并报告；fake/`MARKED_RAN` 行拒绝并给出可执行路径；每个逆位置有状态。
- [x] 恢复分类器对生成逆的回滚残留判定与 rollback 预期一致（R14A/R14B 两向测试）。
- [x] owner-doc：`04-execution-recovery-and-operations.md` §6.3（选择器/可重入/失败）与 §8.2（CLI 语法，含 `--version` 兼容别名）已按最终语义同步；`02-migration-model.md` §七 的 `IMPOSSIBLE` 歧义已按 lead 2026-12-23 口径澄清；`01-architecture-baseline.md` §5.3 若需澄清则同步，否则 `No owner-doc update required`。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。

### Phase 4 - 往返矩阵、不可逆拒绝与端到端证据

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`（新增 `TestInverseRoundTripMatrix`、`TestRollbackLedgerLifecycle`）、`src/test/resources/_vfs/nop/db-migration/`（迁移/回滚 fixture）

- Item Types: `Proof`

- [x] `Proof`：每类可逆变更至少一个 apply → rollback → **结构等价**测试，并写明等价判据（`exists*` / `getTableMeta` / 行值）。
- [x] `Proof`：等价判据表逐类列出可观察与不可观察方面；不可观察方面在测试注释中明确「不覆盖，需 WI19 SPI」；类型等价比较 `IDialect` 渲染的 native type 文本，不只 `StdSqlType`。
- [x] `Proof`：`updateData` 改 PK 的往返：谓词用**新 PK**、SET 用**旧 PK**；断言行回到旧 PK 且其余列恢复。
- [x] `Proof`：不可逆类（`sql` / `customChange` / `eql` / `dropTable` / `dropColumn` / 无 SPI 的 `dropIndex` / `dropView`）被明确拒绝，错误携带 change id 与原因。
- [x] `Proof`：注入逆操作失败 → history `DIRTY`，已成功逆操作保留，后续逆操作零执行。
- [x] `Proof`：端到端文件驱动：migrate → rollback → 再 migrate（新 attempt）。
- [x] `Proof`：接线：捕获 → 存储 → provider → 可补偿性判定 → 逆生成 → 渲染 → 执行 → 账本，由账本行与探针证明，不直接调用内部方法。
- [x] `Proof`：禁止无状态、无原因的 `continue`（允许清单同 Phase 1）；每个位置要么执行、要么显式账本状态、要么类型化拒绝（源码审计 + 测试）。
- [x] `Proof`：before-image 内容不出现在日志/异常（哨兵值）。

Exit Criteria:

- [x] 每个可逆类至少一个往返测试，结构等价判据在测试注释/断言中可见。
- [x] 不可观察方面清单已写入测试并明确不覆盖。
- [x] 每个不可逆类至少一个拒绝测试，零逆操作执行。
- [x] 逆操作失败 → `DIRTY`，后续零执行，已成功记录保留。
- [x] 端到端文件驱动路径成立，第二次 migrate 使用新 attempt。
- [x] H2 边界声明：不声称 DDL 事务回滚，只用结构/账本断言。
- [x] **端到端验证**、**接线验证**、**无静默跳过**三条都有具体测试引用。
- [x] owner-doc：`No owner-doc update required`（只增测试）或按发现同步。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。

### Phase 5 - 回归、门禁、owner-doc 同步与收口

Status: completed
Targets: `nop-persistence/nop-db-migration/` 全模块；`ai-dev/design/nop-db-migration/`；本计划文件

- Item Types: `Proof | Fix`

- [x] `Proof`：模块全量测试至少一次完整运行并记录 tests/failures/errors/skipped；不得低于 WI10 的 867 基线；若出现 flaky，按仓库惯例连续 3 次。证据（2026-12-23）：`./mvnw -o -pl nop-persistence/nop-db-migration -am test -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false`（`JAVA_HOME=zulu-26.0.1`）→ **Tests run: 1001, Failures: 0, Errors: 0, Skipped: 0**（含新增回退演练测试；新增前同一命令为 1000/0/0/0）。连续两次完整运行全绿，无 flaky；`TestCrashRecoveryTwoProcess` 7/7、`TestMigrationLockTwoProcess` 2/2。回退原因：nop-ib 快路径的 surefire fork 未设置 `surefire.test.class.path`，两进程测试无法启动子 JVM（9 例环境断言失败，非产品失败），按 AGENTS.md 回退直接 Maven。收口修正后复跑同一命令：**Tests run: 1007, Failures: 0, Errors: 0, Skipped: 0**（BUILD SUCCESS，含新增 `TestBeforeImageValues` 6 例）。
- [x] `Proof`：零裸 JDBC / Checkstyle 门禁通过（`TestCheckstyleIllegalImport`、`TestZeroBareJdbcSourceScan`）。证据：两者均在全量运行中通过（0 failures）。
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0。证据：0 findings（Critical/High/Medium/Low 全为 0，扫描 236 个 main Java 文件）。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0，或记录既有基线并证明本计划增量为 0。证据：退出码 0；本计划文件不在问题清单（唯一有既有问题的文件是 `2670-wi2-wire-codec-roundtrip.md`，6 个 BROKEN_LINK，与本计划无关，增量为 0）。
- [x] `Proof`：roadmap WI11 出口逐条映射到测试引用（见下）。
- [x] `Fix`：owner-doc 按最终语义同步：`01-architecture-baseline.md` §5.3/§6.1、`02-migration-model.md` §七、`04-execution-recovery-and-operations.md` §6.3/§8.2；其余明确 `No owner-doc update required`。证据：01 §5.3（选择器/预检/逐版本 attempt/重入/失败语义，细节链接 04 §6.3）与 §6.1（before-image 存储与读取边界）、02 §七（逆注册表、显式优先、before-image 内容模型、数据逆承载）、04 §6.3/§8.2（选择器、重入、dry-run、`--version` 兼容别名、`--allow-destructive-rollback` 选项名）已同步；`03-dialect-and-ddl.md` 的 before-image 方言边界已在 Phase 2 同步。其余 owner doc：`No owner-doc update required`（本 WI 未改变其契约）。
- [x] `Fix`：roadmap WI11 行的 Protected Area 矩阵与 lead 2026-12-23 批准同步（共享面由 coordinator 串行写入；同步前以本计划裁定记录为例外依据）。说明：roadmap WI11 行已由 coordinator 同步为「是（账本 ORM，plan-first）」，例外依据见本计划「Protected Area 判定」。
- [x] `Proof`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2673-wi11-inverse-registry-and-rollback.md --strict` 退出码 0（closure 时）。证据：closure 时退出码 0（全部 checklist 已勾选，`## Closure` 证据已写入）。
- [x] `Proof`：回退演练：在已有 before-image 列的账本上演练回退流程（见 Risks And Rollback），证明不会落入 `LEDGER_SCHEMA_MISMATCH` 的死角。证据：新增 `ledger/TestLedgerBeforeImageRollbackDrill`（1/1 通过）——已部署账本含四列时，旧模型视图明确判 `LEDGER_SCHEMA_MISMATCH` 并列出列名（不是静默死角）；按文档先 `DROP COLUMN` 后旧模型结构通过；重新部署 WI11 代码时自愈加回四列。
- [x] `Proof`：独立子 agent 的 closure audit（不同 task_id）并写入 `## Closure`（closure 时；本 draft 不做）。说明：由 lead 发起，执行者不自审。
- [x] `Decision`：不新增指标名/事件 SPI（归 WI20）；本 WI 只写结构化日志与账本行。证据：main 代码 diff 只新增 `CoreMetrics.currentTimeMillis()`（时间源），无新指标名/事件 SPI。

Exit Criteria:

- [x] 模块测试全绿并记录 tests/failures/errors/skipped；不低于 867。证据：1001/0/0/0（审计基线）；收口修正后 1007/0/0/0。
- [x] 零裸 JDBC / Checkstyle 通过。
- [x] hollow 扫描退出码 0。
- [x] doc-links 退出码 0（或增量为 0）。
- [x] roadmap WI11 出口映射表每行都有测试引用。
- [x] owner docs 已同步或逐项写明 `No owner-doc update required`。
- [x] roadmap WI11 Protected Area 矩阵已同步（或记录 coordinator 例外依据）。证据：以本计划「Protected Area 判定」的 lead 批准记录为例外依据；矩阵行同步归 coordinator 串行写入。
- [x] `check-plan-checklist --strict` 退出码 0（closure 时）。证据：closure 时实测退出码 0。
- [x] 回退演练记录通过（`TestLedgerBeforeImageRollbackDrill` 1/1）。
- [x] 独立 closure audit 证据写入 `## Closure`（closure 时）。说明：由 lead 发起，未在本执行范围内。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。

> **Roadmap WI11 出口 → 计划证据（实际测试引用，2026-12-23）**
>
> | roadmap WI11 出口（`nop-db-migration-v2-roadmap.md:291-295`） | 计划证据 |
> |---|---|
> | 每类可逆变更有往返测试（apply → rollback → 结构等价） | `TestInverseRoundTripMatrix#testRoundTrip{CreateTable,RenameTable,RenameColumn,CreateIndex,CreateView,AddColumn,AlterColumnType,InsertData,UpdateDataPrimaryKeyChange,DeleteData}`（每行含结构等价判据）；覆盖钉子 `#testEveryRoundTrippableClassHasARoundTripTest`（每个可生成类型要么有往返、要么有记录在案的拒绝） |
> | 不可逆变更被明确拒绝 | `TestInverseRoundTripMatrix#testIrreversibleChangeIsRejectedWithChangeIdAndReason`（8 个参数化类型：dropTable/dropColumn/dropIndex/dropView/sql/customChange/eql/dbTypeFilter；断言错误含 change id 与 reason、零逆行写入、history 不变）；`TestInverseRegistry#testEveryChangeTypeHasAnExplicitInverseDecision` |
> | 回滚失败进入 `DIRTY` | `TestRollbackMultiVersion#testSecondVersionFailureSetsDirtyAndStopsEarlierVersions`；`TestRollbackLedgerLifecycle#testInverseFailureLeavesDirtyAndSkipsTheRemainingInverses` |
> | 逆注册表 | `TestInverseRegistry`（18 类型判定、`EXACT` 属性断言、双条件一致性正/三类负例、`#testThereIsNoSecondTypeToGeneratorTable`）；`TestRollbackPairing#testRollbackEntryInvokesTheRegisteredGenerator` |
> | before-image 捕获 | `TestBeforeImageCapture`（最小投影/上限/序列化/哨兵值）；`TestBeforeImagePolicy`（三值策略、三值 provider、投影排除）；`TestBeforeImageWiring`（捕获时机、两条 apply 路径、连接预算、每命令 provider） |
> | 显式 `<rollback>` 优先 | `TestRollbackPairing#testExplicitRollbackWinsOverTheGeneratedInverse`；配对负例 `#testExplicitRollbackWithFewerChangesIsATypedRejection` / `#testExplicitRollbackWithMoreChangesIsATypedRejection` |
> | `rollback --to/--count/--last/--dry-run` | `TestRollbackSelection#test{LastSelectsTheNewestAppliedVersion,CountSelectsTheNewestN,ToKeepsTheTargetVersionAndEverythingBelow,ToWithAKnownButUnappliedVersionUsesItAsTheLowerBound,OrderIsVersionOrderNotStringOrder}`；`TestRollbackMultiVersion#testDryRunWritesNothingAndMatchesTheRealInverseSet` |
> | 回滚结果落账本（`ROLLED_BACK`；`compensated_by_attempt`，不覆盖正向行） | `TestRollbackMultiVersion#testMultiVersionSuccessWritesIndependentAttempts`；`TestRollbackLedgerLifecycle#testFileDrivenMigrateRollbackMigrateUsesANewAttempt` |
> | 破坏性逆操作需显式允许 | `TestRollbackPairing#test{LossyGeneratedInverse,LossyAddColumnInverse,ExplicitRollbackOfAnImpossibleHandler}RequiresTheDestructivePermission`；`TestRollbackMultiVersion#testDryRunAnnotatesDestructiveWithoutPermission`；`TestCompensationFramework#testLossyInverseWithoutDestructivePermissionIsRejected` |
> | 回滚可重入 | `TestRollbackMultiVersion#testResumeOfARollingBackAttemptSkipsSucceededInverses`、`#testResumeRejectedWhileAnInverseRowIsRunning`；`TestCompensationFramework#testSecondCompensateDoesNotRepeatCompletedInverses` |

## Risks And Rollback

| 风险 | 影响 | 缓解 |
|---|---|---|
| 账本 ORM 列与 `_gen` 不同步 | 编译/运行不一致或生成物红线违规 | lead 已批准；官方生成器重生成；`TestGeneratedArtifactBoundary`；ORM 模型与 `_gen` 同一次提交回退 |
| 逆生成不完整却被当成完整 | 回滚失败或数据丢失 | 逐类型矩阵；不生成优于假生成；类型化拒绝；`IMPOSSIBLE` 必须显式 `<rollback>` |
| 数据逆只能单行/结构恢复 | 用户误以为数据已恢复 | 破坏性标记；结果摘要；before-image 状态由 WI13 的 `info` 展示 |
| before-image 敏感数据泄露 | 安全/合规事故 | 内容只入账本；日志/错误/指标禁入；标准查询投影排除；哨兵值测试 |
| 大表捕获拖慢迁移或撑大账本 | 迁移超时/账本膨胀 | 行数/字节上限；有界查询；超限 `NOT_CAPTURED`；保留策略归 L11/WI22 |
| 多版本回滚中途失败 | 混合状态 | 每版本独立 attempt；失败 `DIRTY` 即停；已完成记录保留；不回滚更早迁移 |
| 恢复分类器与 rollback 预期漂移 | 残留被误判或 blind replay | D12 单一逆解析；R14A/R14B 两向测试 |
| provider 仍是单例或只由测试手工注入 | CLI/startup 实际不捕获，hollow 接线 | B1：每命令创建；两入口接线测试；反射断言无单例设置面 |
| ORM 读取不在单元事务或错误 querySpace | 读到旧值/从库，图像与执行不一致 | D6：绑定同一 coordinator 与 querySpace；read-your-writes + 2 连接预算断言 |
| CLOB 容量超限被当成写失败 | apply 失败 | 超容量映射 `NOT_CAPTURED`；只有真实写失败才中止 |
| `ALREADY_SATISFIED` 正向行被错误补偿 | 空执行逆操作或状态错写 | D10 稳定跳过规则 + 回归测试 |
| 显式/生成混用导致位置错位 | 配错逆操作 | 整块使用；计数不一致类型化拒绝 |
| H2 不能证明真 DDL 事务 | 结论过宽 | 只用结构/账本断言；真库矩阵归 WI17 |
| `--version` 兼容与设计 CLI 语法冲突 | 破坏既有调用方或两套语义 | lead 已裁决保留兼容别名；与三选择器互斥；文档注明规范形态 |

Rollback：按 Phase 提交，可逐个 `git revert`。before-image 列是可空新增列，回退时 ORM 模型与 `_gen` 必须同一次提交一起回退（禁止手改 `_gen`）。**回退演练**：已部署账本已有该列时，先手工 `DROP COLUMN`（或经显式账本修正）再回退，否则结构指纹会判 `LEDGER_SCHEMA_MISMATCH`；演练步骤与结果写入 Phase 5 证据。测试数据库是 H2 内存/一次性文件库。

## Closure Gates

> **关闭条件**：本 section 全部条目与每个 Phase 的 Exit Criteria 全部 `[x]` 后，才能把 `Plan Status` 改为 `completed`。closure 流程见 `00-plan-authoring-and-execution-guide.md`。

- [x] 所有 in-scope confirmed live defects 已修复：本 WI 的 gap 是未交付能力，按 Goals 交付；执行中发现的行为缺陷按 `Fix` 处理。
- [x] 所有 in-scope confirmed contract drifts 已收敛：逆解析单一事实源；显式 rollback 优先级与位置配对；破坏性策略单一实现；`rollback` 状态机与 design 01 §6.2 一致。
- [x] 行为/契约结果已达成：D1–D14 的决策均有测试或文档证据。
- [x] 必要 focused verification 已完成：逆注册表、捕获策略、选择器、多版本账本、往返矩阵、失败 `DIRTY`。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响的 owner docs 已同步到 live baseline，或逐项写明 `No owner-doc update required`。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成并记录证据。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）apply 捕获 → 存储 → provider → 判定 → 逆生成 → 渲染 → 执行 → 账本的调用链在运行时连通，（b）无空方法体/静默跳过/no-op 作为正常实现，（c）不可逆/失败路径是类型化错误或 `DIRTY` 而不是空动作。
- [x] `~/nop-ib/bin/ib-run check --paths <changed files> --json` 通过（或在记录原因后用 Maven 回退）。证据：模块编译通过；nop-ib 测试面受已知两进程限制与下游 `nop-cli-core` 环境配置缺失影响（见 Phase 5），按文档回退 Maven 全量 1001/0/0/0；变更后 focused nop-ib 74/0。
- [x] `~/nop-ib/bin/ib-run test -pl :nop-db-migration` 通过（或在记录原因后用 Maven 回退）。证据：Maven 回退全量 1001/0/0/0（Phase 5，审计基线）；nop-ib 快路径的两进程限制见 Phase 5 证据。
- [x] Checkstyle / 零裸 JDBC 源码扫描通过。证据：变更后 `TestCheckstyleIllegalImport` 5/5、`TestZeroBareJdbcSourceScan` 4/4。
- [x] 文档链接：全仓 `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0，或记录基线并用 JSON 输出按本计划文件过滤证明增量为 0。证据：`check-doc-links.mjs --strict` 退出码 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2673-wi11-inverse-registry-and-rollback.md --strict` 退出码 0。证据：closure 时实测退出码 0。

## Deferred But Adjudicated

### 复合/分组逆（多行数据恢复、`dropColumn` 数据回填）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: lead 2026-12-23 已裁决 WI11 只做 roadmap 出口所需的最小集合（单个变更的逆或显式 rollback 块）；多行恢复需要改变配对/账本位置契约与恢复分类器期望，属设计级扩展。不可逆时本 WI 以类型化拒绝加显式 `<rollback>` 兜底，不会静默丢数据。
- Successor Required: `yes`
- Successor Path: WI13（诊断展示）/ WI19（结构元数据 SPI）或新 plan（需先更新 design 02 §七与 04 §6.2）

### `ISchemaMetaProvider` 驱动的完整结构逆（`dropIndex` / `dropView` / `alterColumn` 缺失方面）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: SPI 归 WI19；本 WI 把无来源的逆显式标 `IMPOSSIBLE` 并在 manifest 记 `UNAVAILABLE(requiredSource=ISchemaMetaProvider)`，用户可以显式 `<rollback>` 兜底。
- Successor Required: `yes`
- Successor Path: WI19 执行计划

### 真库上的 rollback/before-image 矩阵

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: H2 的 DDL 隐式提交不能证明真事务；本 WI 只用 H2 结构/账本断言并明确不声称，真库证据归 WI17。
- Successor Required: `yes`
- Successor Path: WI17 执行计划

### `info` 对 before-image 状态的展示与 `rollback --fake`

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 命令面与展示归 WI13；本 WI 只保证账本状态可读。
- Successor Required: `yes`
- Successor Path: WI13 执行计划

### per-location legacy 覆盖下 capturer 只看全局 parse mode

- Classification: `watch-only residual`
- Why Not Blocking Closure: `BeforeImageCapturer#eqlFilter` 用全局 `context.getParseMode()` 判断谓词是否为 legacy SQL，而迁移位置可经 `--location-mode PATH=MODE` 单独覆盖（`MigrationContext#getParseModeForLocation`）。在「全局 strict + 某位置 legacy」的混合配置下，legacy SQL 谓词会被当作 EQL 尝试解析：解析失败按既有分类归为类型化 `NOT_CAPTURED`（安全），解析成功则可能以不同语义推导行标识；反过来「全局 legacy + 位置 strict」会保守地不捕获。缺省配置（全局 strict、无位置覆盖）与纯 legacy 配置行为正确，且逆生成对不完整证据一律类型化拒绝、不盲写。不阻塞本 WI 出口：roadmap 出口与缺省路径证据完整，混合覆盖需要单独的捕获语义裁定与 per-location 接线（捕获器当前不接收 location）。
- Successor Required: `yes`
- Successor Path: 新 plan（把 location 传入捕获器、改用 `getParseModeForLocation` 并补混合覆盖的捕获测试）或 WI22 执行计划

### before-image 的保留期、归档、加密与访问控制

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本 WI 定义「只入账本、不入日志」与随行删除的边界；保留期与访问控制是部署者职责（design 04 §十一），清理策略在 L11 暂缓。
- Successor Required: `no`

## Non-Blocking Follow-ups

- before-image 捕获的性能与账本索引：WI22（当前账本规模小；加索引属账本 ORM 模型，需 Protected Area 流程）。
- before-image 的加密、脱敏列清单与访问控制部署建议：WI22 安全审查。
- rollback/捕获的指标名与事件字段：WI20。
- `docs-for-ai/` 的 db-migration owner doc：WI21。
- `rollback --json` 与结构化输出：WI14。
- H2 子进程/AUTO_SERVER 测试的运行时间与稳定性观察：WI10 / WI22。2026-12-23 观察：连续两次全量运行 `TestCrashRecoveryTwoProcess` 7/7、`TestMigrationLockTwoProcess` 2/2 全绿；Phase 2 基线记录过负载下一次运行出现 2 例偶发失败、随后连续重跑全绿。两进程测试不使用 assumeTrue 跳过；若再次 flaky，按并发环境连续重跑判定。

## Closure

Status Note: 五个 Phase 的 Exit Criteria 与 Closure Gates 已全部勾选；独立 closure audit 判 APPROVED-with-corrections（无代码/契约缺陷），收口修正已落地，本计划可关闭。

Completed: 2026-12-23

Closure Audit Evidence:

- Reviewer / Agent: `wi11-closure-auditor`（独立子 agent，非本计划执行者）
- Audit Session: subagent `wi11-closure-auditor`
- Evidence:
  - 裁决：APPROVED-with-corrections（无代码/契约缺陷）；修正项已落地，含 `BeforeImageValues.encode` 的 `java.util.Date` 分支与 `decode(TIMESTAMP)` 对称性修复及 `TestBeforeImageValues`（6 tests）。
  - 模块测试：1001 tests / 0 failures / 0 errors / 0 skipped（审计基线，Maven 回退；连续两次全绿）。
  - 收口修正后模块全量（Maven 回退）：1007 tests / 0 failures / 0 errors / 0 skipped（BUILD SUCCESS；较基线 +6 为新增 `TestBeforeImageValues`）。
  - focused 复验：7 个关键测试类 106 tests / 0 失败。
  - roadmap WI11 出口锚点：12 条全部 PASS。
  - Anti-Hollow：PASS（apply 捕获 → 存储 → provider → 判定 → 逆生成 → 渲染 → 执行 → 账本调用链运行时连通；无空方法体/静默跳过/no-op 作为正常实现）。
  - Deferred 诚实性：PASS（无 in-scope live defect / contract drift 被降级为 deferred / follow-up）。
  - 三脚本：`check-doc-links.mjs --strict` = 0；`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` = 0；`check-plan-checklist.mjs --strict` = 0。
  - before-image 生成物：`_gen` 实体由官方生成器产出、无手改；审计未直接重跑生成器，属已知证据边界（由 `TestGeneratedArtifactBoundary` 与生成物边界检查兜底）。
  - 修正后 focused 运行（nop-ib 快路径）：`TestBeforeImageValues` 6/6、`TestCheckstyleIllegalImport` 5/5、`TestZeroBareJdbcSourceScan` 4/4、`TestBeforeImageCapture` 23/23、`TestBeforeImagePolicy` 9/9、`TestBeforeImageWiring` 8/8、`TestInverseRoundTripMatrix` 19/19，共 74 tests / 0 失败。

Follow-up:

- 无剩余 plan-owned work；非阻塞跟进项见 `## Non-Blocking Follow-ups` 与 `## Deferred But Adjudicated`。
