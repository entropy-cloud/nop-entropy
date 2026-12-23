# 2674 WI12 前置条件 v2：嵌套、`onFail` 四值、`MARK_RAN`、`eqlCheck` 与未知类型响亮失败

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI12 行（`:43`）、依赖矩阵（`:94`）、WI12 详情（`:297-300`）、G-4（`:69`，已裁决 (a)）、「平台复用表」（`:366-382`）、Rules（`:415-423`）；`ai-dev/design/nop-db-migration/02-migration-model.md` §八（`:184-192`）、§4.2（`:77-91`）、§五（`:109-124`）；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §6.2（`:187-225`）、§五（`:106-149`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.2（`:229-231`）、§7.3（`:233-237`）、§6.3（`:192-206`）、§7.6（`:256-258`）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2660-wi1-migration-model-v2-contract.md`（xdef v2 契约；已交付）、`2666-wi6-renderer-change-handlers.md`（渲染器/handler 分派；已交付）、`2673-wi11-inverse-registry-and-rollback.md`（`MARKED_RAN` 的回滚拒绝面；已交付）、`2668-wi8-failure-compensation-repair-entry.md`（失败处置/repair；已交付）、`2667-wi7-checkpoint-recovery-decision-table.md`（检查点/恢复；已交付）

## Purpose

把 `nop-db-migration` 的前置条件从「扁平的 5 种存在性检查 + 布尔返回 + 失败即抛」收口为设计 02 §八 的 v2 语义：

- **模型 v2**：`preconditions` 是可嵌套的 `and` / `or` / `not` 树，叶子是类型化条件；每个节点有 `id` 与 `onFail`，容器可给缺省值。
- **`onFail` 四值语义**：`HALT`（缺省）/ `CONTINUE` / `MARK_RAN` / `WARN` 在命令与账本上有确定、可测试的行为，并与 `failOnError` / `fail-fast` 划清边界。
- **`MARK_RAN` 落账本**：写一条 `MARKED_RAN` 历史行；之后视为已应用，但它不是成功执行。
- **新叶子**：`eqlCheck`（EQL SELECT 经 ORM 执行；无 ORM 运行时类型化拒绝）、`dbms`、`changeSetApplied`、`tableIsEmpty` / `rowCount`，并在同一契约下补齐 `viewExists` / `sequenceExists`。
- **未知类型永远响亮失败**：没有 `strict=false` 例外，也没有「注册表里没有就跳过」的静默分支。
- 用 H2 端到端矩阵、每种 `onFail` 的行为测试、`MARK_RAN` 之后不执行且 applied-state 投影（未来 `validate` 的同一谓词）视为已运行、未知类型错误码，证明上述语义。

G-4 已裁决 (a)：EQL 用于 DML/视图体/谓词/只读检查四处；`eqlCheck` 是「只读检查」这一处。

依赖面：roadmap 中 WI12 依赖 WI1（迁移模型 v2 契约）与 WI6（渲染器/变更处理器），两者均已 `done`；G-4 已裁决，因此本计划通过 draft review 后可进入 `planned`，执行前仍需一次独立 plan audit（xdef 受保护面，见「Protected Area 判定」）。

## Current Baseline

> **口径**：HEAD 工作区抽样实测（2026-12-23，Asia/Shanghai）。工作区含 WI11 等未提交改动；WI1–WI11 之后行号已多次漂移，下列 `file:line` 是抽样值，**执行前必须用同一工作区、同一构建版本逐条复验并统一更新**，不得混用不同版本的行号。构建验证以 nop-ib 为准（AGENTS.md Commands）；若并发会话导致快路径不可用，按 AGENTS.md 记录回退原因。
>
> **Closure 复验（2026-12-23）**：执行结束后实测 `migration.xdef` 为 **798 行**（`<preconditions>` 现位于 `:61-305`），`MigrationEngine.java` 的行号也因本 WI 改动整体漂移。本节是执行前快照，按本节自己的口径不再混入执行后行号；此处只登记复验结果，不回写上面的锚点。

### 前置条件模型与 xdef（受保护的公共契约）

- `migration.xdef` 共 **589 行**。`<preconditions>` 实测位于 `:50-124`（任务书写的 `:48-122` 已过期）。它是**扁平 list**：`xdef:body-type="list"`、`xdef:key-attr="id"`、`xdef:bean-sub-type-prop="type"`、`xdef:bean-child-name="precondition"`、`xdef:bean-body-type="List<io.nop.db.migration.model.DbPreconditionModel>"`（`:50-54`）。
- 只有 5 种叶子：`tableExists`（`:61`）、`columnExists`（`:75`）、`indexExists`（`:90`）、`foreignKeyExists`（`:105`）、`customCondition`（`:118`），闭合于 `:124`。**没有** `and` / `or` / `not`、没有 `onFail`，也没有 `eqlCheck` / `dbms` / `changeSetApplied` / `viewExists` / `sequenceExists` / `tableIsEmpty` / `rowCount`。
- 叶子共用属性 `id="!string"` 与 `expect="enum:io.nop.db.migration.PreconditionExpect"`（如 `:64`、`:78`、`:93`、`:108`、`:122`）；注释写的是 `exists(存在) | notExists(不存在)`。
- `PreconditionExpect` 只有 `EXISTS` / `NOT_EXISTS`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/PreconditionExpect.java:9-12`）。现存 fixture 同时出现大写与 camelCase 拼写：`nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/v2-contract/V2.0.0__v2_all_elements.migration.xml:13-14`（`EXISTS` / `NOT_EXISTS`）与 `nop-kernel/nop-xdefs/src/test/resources/_vfs/nop/schema/db-migration/examples/V1.0.1__add_user_fields.migration.xml:27-29`（`exists` / `notExists`）。
- 解析产物是 `List<DbPreconditionModel>`，顶层按 `id` 建键：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/_gen/_DbMigrationModel.java:319-359`。
- 现有 xdef 契约测试只断言每种叶子继承 `DbPreconditionModel` 且有 `id`：`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationXdefContract.java:97-113`。

### checker 注册与求值路径

- `MigrationEngine` 以**模型 Class** 注册 5 个 checker：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:252-257`；注册表字段 `:176`；公共注册入口 `:260-262`，并在 `core/MigrationWriteEntryRegistry.java:160-163` 登记为**非命令**（只改内存表）。
- `IPreconditionChecker` 只有 `getPreconditionType()` 与 `boolean check(AbstractComponentModel, MigrationContext)` 两个方法：`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/IPreconditionChecker.java:6-11`。它无法表达 `onFail`、诊断或「条件为假」与「求值出错」的区别。
- 求值入口 `MigrationEngine.checkPreconditions`：`MigrationEngine.java:1703-1719`。**未知 checker 被静默跳过**：`:1710-1711` 是 `if (checker == null) continue;`；条件为假时抛 `ERR_DB_MIGRATION_PRECONDITION_FAILED`（`:1712-1716`，错误码定义见 `DbMigrationErrors.java:89-92`）。
- 三个调用点：`:818`（`runResumeUnit`，续跑）、`:1346`（`applyChangesInUnit`，事务单元内）、`:1545`（`executeApply`，非事务执行）。
- checker 自身的静默/越界行为：模型类型不匹配时返回 `false`（`precondition/TableExistsChecker.java:22-24` 及其余 checker）；`customCondition` 在表达式为空时返回 `true`（`precondition/CustomConditionChecker.java:27-29`）；`tableExists` / `columnExists` / `foreignKeyExists` **手写 `INFORMATION_SCHEMA` 查询**（`TableExistsChecker.java:39-72`、`ColumnExistsChecker.java:40-73`、`ForeignKeyExistsChecker.java:40-87`），而 `IJdbcTemplate` 已提供 `exists*`（`nop-persistence/nop-dao/src/main/java/io/nop/dao/jdbc/IJdbcTemplate.java:47-69`），设计 02 §八 最后一条明确禁止手写 `INFORMATION_SCHEMA`（`02-migration-model.md:192`）。只有 `IndexExistsChecker` 走 `existsIndex`（`precondition/IndexExistsChecker.java:51-68`）。
- `customCondition` 的 XPL 作用域只暴露 `context` / `jdbcTemplate` / `dialect`（`CustomConditionChecker.java:31-35`），不含 `Connection` / `DataSource`（符合 WI3 的零裸 JDBC 约束）。

### 失败语义与账本状态

- 新执行（非事务路径）在前置失败且成功前缀为 0 时，`FailureDisposition` 把 history 写成 `FAILED`（`core/FailureDisposition.java:82-90`）；续跑路径的前置失败却直接 `finishApply(..., DIRTY, ...)`（`MigrationEngine.java:818-826`）。**同一类前置失败有两种终态**。
- 当前 `HALT` 并不是命令级阻塞：失败处置为 `FAILED` 后，是否抛出取决于 `failFast && failOnError`（`MigrationEngine.java:1609-1619`）；`failFast=false` 时命令继续下一条迁移。现有回归测试 `TestMigrationEngine.testFailedPreconditionBlocksMigration`（`src/test/java/io/nop/db/migration/core/TestMigrationEngine.java:340-367`）正是在 `failFast=false` 下断言「返回失败记录、不抛异常」。
- `MARKED_RAN` 已经是「已应用」：`ledger/LedgerStates.java:25-32`（`isApplied` = `SUCCEEDED` 或 `MARKED_RAN`）；历史查询包含两者：`core/MigrationHistoryManager.java:182-199`；回滚拒绝 fake / `MARKED_RAN`：`MigrationEngine.java:3392-3398`、`:3449-3455`。
- 结果载体的 `isSuccess()` 也由 `isApplied` 派生（`core/MigrationRecord.java:180-184`），因此 `MARKED_RAN` 记录当前会显示为 success；与设计 02 §八「它不是成功执行」存在命名漂移（见 D4）。
- `MigrationResult` 只有 records / success / errorMessage（`core/MigrationResult.java:13-17`），没有结构化诊断载体；`getExecutedCount()` 以 `isSuccess` 计数（`:51-55`），而 `MARKED_RAN` 会满足 `isSuccess`（见 D4 的执行计数口径）。
- 但状态机把 `PENDING → MARKED_RAN` 与 `MARKED_RAN → PENDING` 都列为 `UNSUPPORTED`：`ledger/LedgerStateMachine.java:62-66`；测试显式钉住：`src/test/java/io/nop/db/migration/ledger/TestMigrationLedgerStateMachine.java:121-122`。没有任何写 `MARKED_RAN` 的迁移路径。
- `info` 的目标状态集包含 `MARKED_RAN`（设计 04 §7.2，`04-execution-recovery-and-operations.md:231`），但 `validate` / `info` 命令尚不存在：`api/IMigrationEngine.java:31-34` 明确后续 WI 才有；当前公共命令只有 `migrate` / `repair` / `rollback` / `planRollback`（`MigrationEngine.java:469`、`:1838`、`:2996`、`:3007`、`:3029`、`:3050`）。

### EQL 与 ORM 接缝

- 现有 EQL 校验只有语法层：`core/EqlSupport.java:21-30`（明确不是数据面）、单语句 `:98-105`、DML `:52-61`、SELECT `:66-72`。
- `MigrationModelValidator` 只校验 `EqlChange` / `CreateViewChange` / `DbTypeFilterChange`（`core/MigrationModelValidator.java:27-60`），**完全不看 preconditions**；扫描器在 `core/MigrationFileScanner.java:212` 调用它。
- `eql` 语句在执行器中尚无生产者：`executor/MigrationStatementExecutor.java:62-67` 对 `EQL` 类型化失败（归 WI18）。
- `IOrmTemplate` 是可选接缝：`core/MigrationContext.java:46`、`:247-252`；SDK 在缺失时类型化失败：`sdk/MigrationSdk.java:40-47`、`DbMigrationErrors.java:421-425`（`ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`）。入口已注入 ORM：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/NopDbMigrationCommandFactory.java:55`、`initialize/DbMigrationStartupInitializer.java:120,211`；上下文工厂：`core/MigrationContextFactory.java:139-148`。
- 平台已有 EQL 编译/执行能力：`IOrmSessionFactory.compileSql`（`nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmSessionFactory.java:66-70`）、`IOrmSession.executeQuery`（`:245`）、`EqlCompiler`（`nop-persistence/nop-orm-eql/src/main/java/io/nop/orm/eql/compile/EqlCompiler.java:53,56`）。本模块尚未接这条路径。

### `dbms` 与方言名

- `dbTypeFilter` 用 `DbTypeNames.normalizeDbType(context.getDialect().getName())` 与 `dbTypes` 比较：`render/DbTypeFilterHandler.java:82-95`；`DbTypeNames` 做 trim/lowercase 并把 `sqlserver` 归一为 `mssql`：`executor/DbTypeNames.java:21-30`；`dbTypes` 是 `csv-set`（`migration.xdef:496-499`）。
- `MigrationContext` 有 `parseMode`（`:38`）与 `getParseMode` / `getParseModeForLocation`（`:132-142`、`:160`）。

### 代码生成与受保护面

- `_gen` 由官方生成器从 xdef 生成：`nop-persistence/nop-db-migration/nop-ib.tasks.json:1-24`（precompile 任务把 `migration.xdef` 列为输入、把 `src/main/java/**/_gen/**` 列为输出）；模板 `nop-persistence/nop-db-migration/precompile/gen-migration-xdsl.xgen:1-3` 调用 `codeGenerator.renderModel('/nop/schema/db-migration/migration.xdef', ...)`。**禁止手改 `_gen`**（AGENTS.md 生成物红线）。
- `migration.xdef` 位于 `nop-kernel/nop-xdefs`，是公共契约；AGENTS.md 把「生成管线（`_gen/`、`_*.xml`、codegen 模板）」和框架核心列为 `plan-first`。roadmap WI12 行现为「是（nop-xdefs 公共契约 + `_gen`，plan-first）」（`nop-db-migration-v2-roadmap.md:94`，lead 2026-12-23 已同步；此前为「否」）。

### 测试基线

- 现有前置条件测试：`src/test/java/io/nop/db/migration/precondition/TestPreconditionCheckers.java`（11 个 `@Test`）；引擎接线回归：`TestMigrationEngine.java:340-390`；xdef 契约：`TestMigrationXdefContract.java:97-113`。
- WI11 收口证据为 **1007 tests / 0 failures / 0 errors / 0 skipped**（Maven 回退；`ai-dev/plans/2673-wi11-inverse-registry-and-rollback.md:780`）。本计划执行前以一次完整运行复验，不得低于该基线。
- roadmap 的 Current Baseline（`nop-db-migration-v2-roadmap.md:17-24`）已落后于 WI1–WI11 的实际规模（同 WI11 plan 的 Outdated Note），本计划只引用实测值。

### 真正剩余的 gap（本 WI 的输入）

1. **模型没有 v2 形状**：无嵌套容器、无 `onFail`、无 `eqlCheck` / `dbms` / `changeSetApplied` / `viewExists` / `sequenceExists`。
2. **未知类型被静默跳过**：`MigrationEngine.java:1710-1711` 直接 `continue`，违反设计 02 §一.7 与 §八「永远响亮失败」。
3. **checker 契约不能表达 `onFail`**：只有布尔返回，没有诊断、动作或「求值出错」通道。
4. **`MARKED_RAN` 不可写**：状态机不支持 `PENDING → MARKED_RAN`，前置条件又在 `beginApply` 之后求值，无法在 `RUNNING` 上合法落该状态。
5. **前置失败终态不一致**：`FAILED`（新执行）与 `DIRTY`（续跑）并存；`HALT` 不阻塞命令。
6. **元数据探测越界与静默布尔**：3 个 checker 手写 `INFORMATION_SCHEMA`；类型不匹配返回 `false`；空表达式返回 `true`。
7. **没有行为证据**：四种 `onFail`、`MARK_RAN` 不执行、`validate` 视为已运行、未知类型错误码都没有测试。

## Goals

- 交付 `and` / `or` / `not` 可嵌套的前置条件模型与 `onFail` 四值，语义、缺省继承、组合规则和诊断全部有测试。
- 交付 `MARK_RAN` 的账本写入、后续命令的「已应用」语义、`rollback` 的既有拒绝面，以及与 `WI13` 展示面的清晰边界。
- 交付 `eqlCheck`、`dbms`、`changeSetApplied`、`viewExists`、`sequenceExists`、`tableIsEmpty`、`rowCount` 叶子；`eqlCheck` 只经 ORM 执行，无 ORM 运行时类型化拒绝；计数类叶子经 `IJdbcTemplate` 的计数查询。
- 消灭前置条件的静默跳过、静默布尔与越界元数据查询；未知类型、未知 `onFail`、非法容器一律有错误码。
- 把前置条件求值收敛到一个生命周期位置与一个求值器，消除三处重复求值和两种失败终态。
- 用 H2 端到端证据覆盖「文件解析 → 求值 → 执行/跳过 → 账本 → 第二次命令」，每种 `onFail` 至少一个行为测试。

## Non-Goals

- 不实现 `validate` / `info` / `baseline` / `fake` / out-of-order / `rollback --fake` 的命令面：WI13。本 WI 只保证 `MARKED_RAN` 在共享判定与账本读面上被当作已应用，并记录 WI13 的展示验收边界。
- 不实现 `eql` 变更、EQL 谓词、视图体、计划器的逻辑 schema 投影或 EQL 数据面的重构：WI18。本 WI 只交付 `eqlCheck` 的只读 ORM 查询及其前置条件模型。
- 不实现 `plan` / `migrate --dry-run` / `--sql` / JSON 输出：WI14。
- 不清理渲染路径的方言名分支、不改 `dialect.xdef` / `DialectFeatures`：WI16。`dbms` 是用户选择器，不是渲染分支。
- 不实现真库方言矩阵或能力位翻转：WI17；本 WI 只在 H2 上给证据。
- 不新增指标名、事件 SPI 或审计框架：WI20；本 WI 只写结构化日志与结果诊断。
- 不更新 `docs-for-ai/` 的 db-migration owner doc：WI21。
- 不重新裁决 G-4（已裁决 (a)）；不改变「禁止 blind replay」「`DIRTY` 必须停止」「失败迁移绝不记 `SUCCEEDED`」。
- 不实现 `MARKED_RAN → PENDING` 或 `rollback --fake`（WI13）。

## Scope

### In Scope

- `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`：**受保护的公共契约变更**（嵌套容器、`onFail`、新叶子、块级 `onFail` 缺省）；只做增量，不删除/改名既有叶子与属性。
- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`：
  - `model/` 与 `model/_gen/`：由官方生成器从 xdef 重生成（不手改 `_gen`）；新增 `onFail` 枚举与必要的手写模型辅助。
  - `precondition/`：checker 契约、求值器、嵌套组合、新叶子 checker、既有 checker 的元数据与静默布尔修复。
  - `core/`：`MigrationEngine` 的前置条件生命周期收敛与 `MARK_RAN` 落账、命令入口的程序化模型校验、`MigrationModelValidator` 的前置条件校验、`MigrationCommandSession` / 只读账本视图接线、`MigrationResult` 的结构化诊断、`MigrationContext`（不新增账本字段）。
  - `ledger/`：`PENDING → MARKED_RAN` 的显式状态边与条件更新写入。
  - `sdk/`：**无代码变更**；`eqlCheck` 复用 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE` 错误码（缺失 ORM 时类型化失败）。
  - 根包 `io.nop.db.migration`：`DbTypeNames` 从 `executor/` 移入；只读 applied/history 视图接口。
  - `DbMigrationErrors.java`：最小新增错误码。
  - `MigrationWriteEntryRegistry.java`：若公共注册入口的参数契约变化，同步登记与覆盖测试。
- `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`：模型契约、求值真值表、`onFail` 行为、`MARK_RAN` 账本、各叶子、EQL 检查、端到端与「无静默跳过」架构测试。
- `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/`：必要的迁移 fixture（嵌套前置条件、`MARK_RAN`、`eqlCheck`）。
- `ai-dev/design/nop-db-migration/02-migration-model.md` §八、`01-architecture-baseline.md` §6.2、`04-execution-recovery-and-operations.md` §7.2/§7.6：只在实际语义需要澄清处原地同步（见各 Phase 的 owner-doc 项）。
- 本计划文件。

### Out Of Scope

- `validate` / `info` / `baseline` / `fake` / `repair` 新子动作 / out-of-order（WI13）。
- EQL 数据面：`eql` 变更、EQL 谓词、视图体、逻辑 schema 投影（WI18）。
- `plan` / dry-run / SQL 预览 / JSON（WI14）。
- 方言能力清理、`dialect.xdef` / `DialectFeatures`（WI16）。
- 真库矩阵（WI17）。
- 指标、事件 SPI、审计（WI20）。
- `docs-for-ai/` owner doc（WI21）。

### Protected Area 判定

- 本计划**必须修改** `nop-kernel/nop-xdefs/.../migration.xdef` 并重生成 `_gen`。按 AGENTS.md，这属于 `plan-first` 的受保护区域。**本计划就是 plan-first 的载体**：执行前必须经过独立 plan audit / lead 批准，不得直接实施。
- **lead 2026-12-23 已裁定**：roadmap 矩阵 WI12 行已改为「是（nop-xdefs 公共契约 + `_gen`，plan-first）」（`nop-db-migration-v2-roadmap.md:94`）。计划必须写明 owner doc（设计 02 §八；设计 03 仅在涉及方言/DDL 能力描述时同步）、官方生成器重生成 `_gen`、以及契约测试三项证据。
- 本 WI 不修改 `dialect.xdef` / `DialectFeatures` / DDL 渲染，因此 `03-dialect-and-ddl.md` 预期不涉及；若执行中发现 `dbms` 或 `existsView` / `existsSequence` 的能力描述需要落在该 owner doc，则同 Phase 同步，否则明确写 `No owner-doc update required`。
- `nop-db-migration` 模块内部的 checker/求值器/账本读写不是跨模块公共 API；但 `api/` 包与 `registerPreconditionChecker` 是模块公共面，变更需在计划中显式记录并更新写入口登记。
- 不触碰 ORM 模型（`app.orm.xml`）与账本列；`MARKED_RAN` 复用既有 state 列。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap Rules 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`nop-db-migration-v2-roadmap.md:415-423`）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | 全部元数据叶子只经 `IJdbcTemplate.exists*`（`IJdbcTemplate.java:47-69`）；删掉 `INFORMATION_SCHEMA` 手写查询。数据读取只经 ORM/EQL，不直接开 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`（WI3 双门禁保持绿）。 |
| **事务** | `MARK_RAN` 的账本写与 `eqlCheck` 的只读查询都在命令已有的作用域内；不新建事务模板、不 commit/rollback、不绕开 `MigrationTransactionCoordinator`。 |
| **方言** | `dbms` 只比较 `IDialect.getName()` 经 `DbTypeNames` 归一后的族名；不新增 `getName().toLowerCase()` 渲染分支，不修改 `dialect.xdef` / `DialectFeatures`。不支持 `existsView` / `existsSequence` 时用既有 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` 类型化失败。 |
| **DDL 生成** | 本 WI 不改任何 DDL/结构变更；不涉及 `DdlSqlCreator`。 |
| **Schema diff** | 不涉及 `OrmDbDiffer`（`generate` 属 WI19）。 |
| **EQL** | `eqlCheck` 只接受一条只读 SELECT，经 `IOrmTemplate` / `IOrmSession` 与平台的 EQL 编译器执行；无 ORM 运行时类型化拒绝，绝不退回裸 SQL；不把 DDL 塞进 EQL，不拼接参数。 |
| **锁** | `MARK_RAN` 写在整轮迁移锁内（既有 `IMigrationLock`）；不新增锁载体、不绕过锁。 |
| **迁移文件解析** | 嵌套前置条件复用 `MigrationFileScanner` + `DslModelParser` + VFS/Delta；不另写 parser。 |
| **ORM 模型元数据** | `eqlCheck` 通过 `IOrmTemplate` 的 ORM 模型解析实体/列（`OrmModelLoader` → `IOrmModel`）；不手写实体映射。 |
| **错误码** | 未知类型、非法模型、`MARK_RAN` 不适用等全部经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`；不 bare `RuntimeException`，不静默跳过。 |
| **指标与时钟** | 不新增指标名（WI20）；耗时/时间戳沿用 `CoreMetrics`。 |

不涉及的行：**DDL 生成**、**Schema diff**、**锁**中的锁载体选择（只复用既有整轮锁）。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。引用已裁决结论时标「已裁决」；其余为「建议」，待 plan review / lead 裁定。G-4 已裁决 (a)，本计划不再重开。lead 2026-12-23 已裁定：`HALT` 为命令级停止且新执行保持 `PENDING`（D3/D12）、`eqlCheck` 在 WI12 完整执行（D6）、Protected Area 为是（D13）、`validate` 验收边界（D14）；这些条目标「已裁决」。

### D1 前置条件模型 v2 的形状与身份

- **决策（已裁决：块级 `onFail` 合成根 `and`、新属性无 xdef 缺省；其余建议）**：
  - `preconditions` 是一个可递归的树：容器 `and` / `or` / `not` 与叶子同属 `DbPreconditionModel` 家族；每个节点都有必填 `id` 与可选 `onFail`。
  - `<preconditions>` 保持 **List 形状**（不引入 wrapper 对象）。块级 `onFail` 由 `MigrationFileScanner` 在读 **raw XNode** 时处理并合成为一棵根 `and` 节点（携带该 `onFail`，子节点为声明的全部前置条件）；没有块级 `onFail` 时不合成节点。缺省继承按 D2。
  - 合成根使用保留 id `__preconditions_root__`；用户声明同名 id 是类型化错误，保证身份不冲突。
  - 合成根**豁免**「`and` 至少 2 个子条件」的 arity：只有一个子条件 + 块级 `onFail` 是合法形态（根只承载缺省动作）；用户手写的 `and` 仍要求至少 2 个。块级 `onFail` 但零子条件是模型错误。
  - `and` / `or` 至少 2 个子条件（合成根除外）；`not` 恰好 1 个；空容器是类型化错误。
  - `id` 在**一棵前置条件树内全局唯一**（不只在兄弟间），重复或缺省都是类型化错误。
  - 叶子：保留既有 `tableExists` / `columnExists` / `indexExists` / `foreignKeyExists` / `customCondition`；新增 `viewExists` / `sequenceExists` / `eqlCheck` / `dbms` / `changeSetApplied` / `tableIsEmpty` / `rowCount`（D9）。
  - **新 xdef 属性一律不带 xdef 缺省**（不写 `!`、不写 `=HALT` 等默认值）：解析后为 null，运行期解析为 `HALT`；`expect` 等既有属性保持原样。
  - **只做增量**：既有叶子名、`expect` 属性与既有属性语义不变；既有 v2-contract fixture（`V2.0.0__v2_all_elements.migration.xml`）在 strict 档仍可解析（G-6；其他旧资产由 WI21 逐条追踪）。
  - **checksum 金样**：对现有含前置条件的 fixture，在改动前记录 V2 语义 checksum，改动后断言完全相同；新属性为 null 时不得进入规范化投影。
  - 递归 xdef 有平台先例：`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/xt.xdef:37-87` 中 `XtRuleGroupModel` 自引用（`:74`、`:81`）；仍以契约测试钉住本模型的递归解析。
- **理由**：设计 02 §八 明确「可嵌套的 `and` / `or` / `not`，叶子为类型化条件」；全局唯一 id 让错误定位、诊断和后续引用有稳定身份。
- **备选/被拒**：
  - 扁平列表 + `parentId` 属性：放弃 XML 自然嵌套，设计无此语义；拒绝。
  - 固定嵌套层数：任意深度是设计语义，固定层数是假实现；拒绝。
  - 只在兄弟间唯一 id：子树迁移或诊断时 id 冲突难以解释；拒绝。
  - 把块级 `onFail` 解析成 wrapper 对象：改变 `preconditions` 的 List 契约与既有 `_gen` 形状；lead 已裁定拒绝。
  - 给新属性写 xdef 缺省：会把缺省语义复制到契约层，且可能改变既有 fixture 的 checksum；lead 已裁定拒绝。

### D2 `onFail` 的继承与求值语义

- **决策（建议）**：
  - 枚举四值：`HALT`（缺省）、`CONTINUE`、`MARK_RAN`、`WARN`。
  - **有效 `onFail`**：节点自己声明的值 > 最近祖先容器（含解析期合成的根 `and`）的有效缺省 > `HALT`。容器的 `onFail` 是后代缺省值，不是对后代显式值的覆盖；`onFail=null` 在运行期解析为 `HALT`，不在模型层写死。
  - 块级缺省的解析/继承必须有测试：`<preconditions onFail="CONTINUE">` 合成根 `and` 并让未声明 `onFail` 的顶层子节点继承 `CONTINUE`；子节点显式 `HALT` 覆盖；嵌套容器缺省逐层覆盖。
  - **布尔语义与 `onFail` 无关**：`and` = 全部子条件满足，`or` = 任一满足，`not` = 否定唯一子条件；`expect` 在叶子先求反。为收集全部确定性失败，求值**不短路**（前置检查是元数据/EQL 只读查询，成本可控）。
  - 根满足 → 迁移继续，忽略所有动作。
  - 根不满足 → 动作取「对根不满足有贡献的失败节点」的有效 `onFail` 中**严重度最高**者。贡献规则：`and` 不满足取全部不满足子节点；`or` 不满足取全部不满足子节点；`not` 不满足取 `not` 节点自身（子条件满足时，其失败动作不参与）。严重度全序：`HALT > MARK_RAN > WARN > CONTINUE`（阻断 > 跳过 > 告警后执行 > 静默执行）。
  - **异常不是 false**：元数据不可用、未知类型、ORM 缺失、EQL 编译失败等异常永远响亮失败，**不经过 `onFail`**，不能被 `CONTINUE` / `WARN` 吞掉。
- **理由**：设计 02 §八「每个条件有 `onFail`；容器可给缺省值」。把 `onFail` 与布尔组合分离，能保证 `and` / `or` 的真值语义不被动作 downgrade 污染，同时让嵌套节点的动作有确定优先级。
- **备选/被拒**：
  - 短路 + 第一个失败节点的动作：动作依赖声明顺序，且后面的 `HALT` 可能被前面的 `CONTINUE` 掩盖；拒绝。
  - `CONTINUE` / `WARN` 把失败改写成「满足」：`and` 语义被动作改变，失败条件被隐藏；拒绝。
  - `onFail` 只在根生效：与「每个条件有 `onFail`」矛盾；拒绝。
  - 严重度 `CONTINUE > WARN`：两者都执行，`WARN` 至少留下可见告警；拒绝。

### D3 `onFail` 四值的命令与账本行为

- **决策（已裁决：`HALT` 为命令级停止且新执行保持 `PENDING`；`CONTINUE` / `MARK_RAN` / `WARN` 的建议语义如下）**：
  - `HALT`（已裁决）：不执行 changeset；**停止整个命令**，不受 `failOnError` / `fail-fast` 影响；抛既有 `ERR_DB_MIGRATION_PRECONDITION_FAILED`，错误码参数新增 `ARG_PRECONDITION_ID`（与 `preconditionType` / `version` 并列，纳入 `TestDbMigrationErrors` 的参数一致性检查）。求值在 `beginApply` 之前：**新执行保持 `PENDING`，不写 `FAILED`、不分配 attempt**，修好条件后可直接重试。若 HALT 发生在 `RUNNING` 续跑场景，按既有语义写 `DIRTY` 并给出可见原因。完整状态矩阵见 D12。
  - `CONTINUE`：继续求值其余节点；若根最终满足则正常执行 changeset。记录 `severity=INFO` 的结构化诊断（id / type / message），不写账本状态。
  - `WARN`：与 `CONTINUE` 执行结果相同，但产生 `severity=WARN` 的结构化诊断；不写账本状态，不改变迁移成败。诊断写入 `MigrationResult` 的结构化诊断列表（severity / 前置 id / type / message），测试断言 `WARN` 与 `CONTINUE` 的 severity 不同，不依赖日志文本。
  - `MARK_RAN`：不执行 changeset；写 `MARKED_RAN` 历史行（D4）；它不是失败，因此后续迁移继续执行；不写任何 change 行，不写 `SUCCEEDED`。**所有 repeatable 迁移（`R__`）一律拒绝 `MARK_RAN`**（包括首次 `PENDING`），因为标记会把本应每次重跑的可重复迁移永久跳过。
  - 任何 `onFail` 都不改变 checksum，不让失败迁移被记成成功。
  - 与 `failOnError` 的关系：`HALT` 是阻塞性停止，`failOnError` 不能越过；`MARK_RAN` 是跳过，不是失败；`CONTINUE` / `WARN` 继续执行。`failOnError` 仍只控制普通变更失败之后是否继续下一条迁移。
- **理由**：设计 02 §八把 `MARK_RAN` 定义为「写 `MARKED_RAN` 历史行，之后视为已应用，不是成功执行」；`HALT` 的语义应是停止而不是可被 `failOnError` 绕过的普通失败。设计 01 §八「阻塞性校验不受 `failOnError` 影响」的原则同样适用于前置条件。
- **已记录的偏差**：现有 `TestMigrationEngine.testFailedPreconditionBlocksMigration` 在 `failFast=false` 下期望命令继续；按新契约翻转为「`HALT` 仍抛错/停止」。这是有意行为变更，测试与 owner doc 必须同时更新，不得以保留旧测试的方式暗中维持旧语义。
- **备选/被拒**：
  - `HALT` 按普通迁移失败受 `failOnError` 控制（旧行为，`MigrationEngine.java:1609-1619`）：与 `HALT` 名称和阻塞语义冲突；lead 已裁定不采用。
  - `HALT` 在 `beginApply` 后写 `FAILED`：能保留失败行，但为一次未执行的迁移付出 attempt；lead 已裁定不采用（新执行保持 `PENDING`）。
  - `WARN` 与 `CONTINUE` 完全无差别：无法测试也无法运维区分；拒绝。
  - `MARK_RAN` 后停止后续迁移：它不是失败，停止会把「跳过」升级为「阻塞」；拒绝。

### D4 `MARK_RAN` 的账本形态与 applied 语义

- **决策（已裁决：所有 repeatable 的 `MARK_RAN` 一律拒绝；其余建议）**：
  - 仅当迁移是版本化迁移、history 为 `PENDING`（或不存在、由既有 seed 逻辑先建 `PENDING`）、`attempt == 0` 且当前 attempt 没有成功 change 行时允许。**所有 repeatable 迁移（`R__`）一律类型化拒绝 `MARK_RAN`，包括首次 `PENDING`**；可重复迁移的 `SUCCEEDED` 重跑、非零 attempt、以及有成功前缀的续跑同样拒绝。错误码 `ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE`，且不改变账本。
  - 写 history：`state = MARKED_RAN`，保存当前模型的 `checksum` / `checksumVersion`、`installed_on` / `installed_by`；**不分配新的 APPLY attempt**，保留 seed 行的 `attempt=0` / `attempt_kind=APPLY` 形态（`MigrationEngine.newPendingRow`，`MigrationEngine.java:4027-4035`），不写 change 行。`fake` 保持 false；`MARKED_RAN` 状态本身就是「未执行」的信号（与 `fake=true`、`type=BASELINE` 三者互不替代）。
  - 状态边：把 `PENDING → MARKED_RAN` 从 `UNSUPPORTED` 改为 `SUPPORTED`（`LedgerStateMachine.java:62-66` 与测试 `TestMigrationLedgerStateMachine.java:121-122` 同步）。`MARKED_RAN → PENDING` 仍 `UNSUPPORTED`（`rollback --fake` 归 WI13）。
  - 后续 `migrate`：`LedgerStates.isApplied` 为真 → 不执行（既有路径）。
  - checksum：`MARKED_RAN` 行**跳过** checksum 比较（它不是已执行内容；文件变化不应阻塞未来迁移）。差异只记 info；`repair --align-checksum` 已接受该状态（`MigrationEngine.java:2042`）。`validate`（WI13）可另加非阻塞提示码。
  - `info`：状态 token 原样保留，设计 04 §7.2 已列 `MARKED_RAN`；实际展示归 WI13。
  - `rollback`：继续拒绝并给出可执行路径（既有 `MigrationEngine.java:3392-3398`、`:3449-3455`）。
  - `MigrationRecord.isSuccess()`：保持既有的「applied 派生视图」含义（`MigrationRecord.java:180-184`），但任何代码不得把它当作「已成功执行」的证明；`MARK_RAN` 结果记录必须带 `state=MARKED_RAN`，测试与 WI13 的 `info` 以 state 为准。
  - **执行计数口径**：`MARK_RAN` 产生一条 `state=MARKED_RAN` 的结果记录，但零 change 执行。`MigrationResult.getExecutedCount()` 只统计真正执行成功的记录（`SUCCEEDED`），不把 `MARKED_RAN` 计入执行数；`MARKED_RAN` 通过记录状态可见。`info` 中的展示口径归 WI13。
- **理由**：设计 02 §八「写一条 `MARKED_RAN` 历史行，之后视为已应用；它不是成功执行」；设计 01 §6.2 的状态图明确 `PENDING --> MARKED_RAN: baseline / migrate --fake`（`:202`）。本 WI 增加前置 `MARK_RAN` 触发，必须同步该标签（baseline / fake 仍归 WI13）。
- **备选/被拒**：
  - 同时设 `fake=true`：两个信号表达同一事实，必然漂移；拒绝。
  - 分配一个 APPLY attempt 并写 `SUCCEEDED` change 行：伪造执行证据；拒绝。
  - `MARKED_RAN` 参与 checksum 比较：一个从未执行的迁移会因文件变化阻塞命令；拒绝。
  - 允许在 repeatable 重跑上 `MARK_RAN`：会把已应用迁移降级成「未执行」；lead 已裁定全部 repeatable 一律拒绝。
  - 让 `getExecutedCount()` 继续把 `MARKED_RAN` 计入执行数：会把「跳过」显示成「执行」，与 D3 的「不是成功执行」冲突；拒绝。

### D5 `expect` 与 `not` 的统一表达

- **决策（已裁决：保留 enum、raw XNode 预检归一、null 保持 null）**：叶子保留 `expect`，表示对同一探测结果取反；`not` 容器表示对子树的结构性否定。两者可组合（双重否定合法且有定义），解析期不自动化简。**保留 enum `PreconditionExpect` 与 xdef 的 enum 声明**，不迁移既有 67 处引用；`MigrationFileScanner` 在读 raw XNode 时预检并把 `exists` / `notExists` 规范化为 `EXISTS` / `NOT_EXISTS`，再交给 enum 解析。`null` 保持 `null`：不在 setter 写缺省（checksum 不变），由求值器把 null 解释为 `EXISTS`。任何其他值是类型化错误，不存在第三种语义。契约测试覆盖两种拼写 + null + 非法值。
- **理由**：设计 02 §八「`expect=exists|notExists` 统一表达正反」；既有资产不能破坏（G-6 strict 缺省 + 兼容）。
- **备选/被拒**：删除 `expect` 只留 `not`：破坏既有迁移文件；拒绝。把 `not` 编译成 `expect` 取反：容器可包含多个子条件，无法一一映射；拒绝。

### D6 `eqlCheck` 契约

- **决策（已裁决：`eqlCheck` 在 WI12 完整执行，经 `IOrmTemplate`；WI18 只共享同一 seam。其余细节建议如下）**：
  - 叶子体是一条 EQL SELECT 文本；扫描/计划期用 `EqlSupport.requireSingleSelect` 校验恰好一条只读 SELECT，拒绝 DML、DDL、事务控制与多语句（复用 `EqlSupport.java:66-72`、`:98-105`）。
  - 执行只经命令的 `IOrmTemplate`：通过 ORM session factory 的 `compileSql` 编译（`IOrmSessionFactory.java:66-70`），经 `IOrmSession.executeQuery` 执行（`:245`）。**无 ORM 运行时** → 复用 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`（`DbMigrationErrors.java:421-425`），绝不退回 `IJdbcTemplate` 裸 SQL。
  - 结果判定：SELECT 返回至少一行 = 条件成立；零行 = 不成立；`expect=notExists` 取反。文档必须提示聚合查询（如 `count(*)`）恒返回一行，若需按值判断应写成返回零行的谓词。
  - 参数：本 WI 不支持运行时参数；迁移 `<properties>` 的显式替换在解析后生效并参与 checksum（沿用既有扫描语义）。
  - **实体/列解析在 `prepareUnit`（计划期）完成**：用 `IOrmTemplate.getOrmModel()` 对 `eqlCheck` 的 EQL 做可解析性预检；求值期只执行已通过预检的查询。解析失败是类型化错误，不是 false。这与设计 02 §五「同一迁移在缺少对应 ORM 模型时于计划阶段失败」一致。**实体级解析必须前移**；**列级**若平台编译器不支持计划期解析，则记录为偏差（含原因、风险与求值期兜底），不得静默留在执行期。
  - **测试 ORM 模型**：复用既有测试 ORM `/nop/db-migration/test/orm/biz-customer.orm.xml`（`nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/test/orm/biz-customer.orm.xml`，已被 `BeforeImageTestSupport.java:44,56` 使用），不新增 ORM 资产；若该模型不能表达所需 SELECT，再新增最小测试 ORM 并在 Plan 中记录。
  - 只读：禁止 `executeUpdate`，禁止在 `eqlCheck` 中执行 DML。
  - **与 WI18 的边界（已裁决）**：WI12 拥有前置条件叶子与其只读 ORM 查询并完整执行；WI18 拥有 `eql` 变更、EQL 谓词、视图体、计划器逻辑 schema 投影，只共享同一 EQL 执行 seam。两边不得各写一套 EQL 执行器。
- **理由**：G-4 已裁决 EQL 用于只读检查；设计 02 §五「只读检查：前置条件 `eqlCheck` 的 EQL SELECT」；复用平台编译/执行能力，不重建 ORM。
- **备选/被拒**：
  - 直接把 EQL 文本交给 `IJdbcTemplate` 执行：绕过 ORM 实体解析，等于裸 SQL；拒绝。
  - 结果按标量布尔解释（要求单列单行）：类型强制矩阵复杂且 EQL 表达式类型不唯一；拒绝（存在性语义更简单、可测试）。
  - 把执行全部推给 WI18：会在本 WI 留下一个已知但不可用的叶子；拒绝。
  - 允许 `eqlCheck` 带任意参数：参数绑定属于 WI18 的数据面设计；拒绝。

### D7 `dbms` 契约

- **决策（建议）**：`<dbms dbTypes="h2,mysql,..." expect="..."/>`，`dbTypes` 为 `csv-set`；当前方言名经 `DbTypeNames.normalizeDbType` 归一后与集合比较（`DbTypeNames.java:21-30`）。无匹配是正常 false，不是错误（方言集合是开放的）；`expect` 取反。为避免 `precondition → executor` 的包依赖，把 `DbTypeNames` 移到模块根包 `io.nop.db.migration`（唯一实现，不复制）；根包已有 `precondition-><root>` 与 `executor-><root>` 边，移动不应新增包边。若实际边集变化，必须在 `TestModulePackageBoundaries` 的 shrink-only ratchet 中记录（只允许删除旧边，不允许新增边）。
- **理由**：与 `dbTypeFilter` 的既有用户语义一致（`DbTypeFilterHandler.java:82-95`），避免 `sqlserver` / `mssql` 两套拼写。
- **备选/被拒**：直接比较 `dialect.getName()`：拼写不一致；拒绝。对未知方言名报错：方言集合开放且新增方言不应要求改迁移文件；拒绝。新建第二份归一化：必然漂移；拒绝。
- **边界**：WI16 清理的是**渲染/能力判定**中的方言名分支；`dbms` 是用户显式选择器，不是渲染分支，不在 WI16 的删除范围。`dbms` 不使用 `DialectFeatures`。

### D8 `changeSetApplied` 契约

- **决策（建议）**：`<changeSetApplied version="1.2.3" expect="..."/>`；当账本中该 version 的 history 行存在且 `LedgerStates.isApplied(state)`（`SUCCEEDED` 或 `MARKED_RAN`）时为真；不存在为 false；未知账本状态经 `LedgerStateMachine.requireKnownHistoryState` 类型化失败。可重复迁移用稳定键 `R__<description>`。本 WI 不支持 `changeId` 级判定。
- **依赖边界（#8）**：在模块根包 `io.nop.db.migration` 定义只读视图接口（applied versions、history state），由命令的账本读面实现并注入 checker；接口只返回 state 字符串或已类型化结果，**不暴露 ledger 类型**（如 `NopDbMigrationHistory`）。checker 只依赖该根包接口，不 import `ledger`（`precondition` 的包边界硬规则禁止 `precondition->ledger`，见 `TestModulePackageBoundaries` 的 H1–H5）。不新增 JDBC 查询。
- **理由**：`isApplied` 是规划面的唯一已应用谓词（`LedgerStates.java:25-32`）；`MARK_RAN` 之后的下一条迁移可以用它做条件。只读视图来自命令的账本读面，checker 没有写能力。
- **备选/被拒**：增加 `changeId`：需要 attempt 语义与 change 行读取，归 WI18/WI13；拒绝。直接用 ORM 实体查询账本：绕开账本读面与投影规则；拒绝。未知状态当 false：会把账本损坏误判成「未应用」；拒绝。

### D9 其余内置叶子的纳入

- **决策（已裁决：`tableIsEmpty` / `rowCount` 纳入本 WI；其余建议）**：
  - 本 WI 纳入 `viewExists` / `sequenceExists`：经 `IJdbcTemplate.existsView` / `existsSequence`（`IJdbcTemplate.java:65-70`）；`UnsupportedOperationException` → 既有 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`（带 capability），与 `IndexExistsChecker.java:62-67` 同构。
  - `tableIsEmpty`（`tableName` + 可选 `schemaName`）：经 `IJdbcTemplate.executeQuery` 执行 `SELECT COUNT(*)`，计数为 0 时成立；`expect=notExists` 取反（表达「非空」）。
  - `rowCount`（`tableName` + 可选 `schemaName`，`min` / `max` 至少一个）：同一计数查询，`min <= count <= max` 时成立；`expect` 取反；`min > max` 是类型化错误。
  - **标识符不是可绑定参数**：表/模式名先按严格标识符正则校验（例如 `[A-Za-z_][A-Za-z0-9_$]*`，模式与表分开），再经 `IDialect` 归一/转义（`normalizeTableName` / `escapeSQLName`，`IDialect.java:282-298`、`:365`）后拼入 `COUNT(*)`；不得把任意字符串拼进 SQL。不查 `INFORMATION_SCHEMA`、不按方言分支（`COUNT(*)` 是 ANSI 形态）。表不存在时查询失败 → 类型化错误，不返回 false；需要时在同一迁移前置条件中先声明 `tableExists`。
  - 设计澄清：设计 02 §八 的「只经 `exists*` / ORM / XPL」没有覆盖计数查询；本 WI 按 lead 裁定用 `IJdbcTemplate` 的计数查询，并把该澄清同步到设计 02 §八（属于契约澄清，不是静默偏离）。
  - 保留 `customCondition`（XPL）：绑定 `dialect`、只读 `jdbcTemplate`、`change`；旧名字 `context` / `jdbcTemplate` / `dialect` 仍可读，但 `context` 改为**只读 getter 视图**（移除可写 context）。这是**有意破坏**：修改 context 的旧脚本会失败；兼容说明写入设计 02 §八与迁移指南边界。
  - `jdbcTemplate` 是**默认拒绝**的只读门面：未列入白名单的方法一律拒绝；白名单至少包含 `executeQuery`、`exists*`、`getTableMeta`、`getDialectForQuerySpace`，并逐方法测试允许/拒绝。拒绝 `executeUpdate`、DDL、`runWithConnection` / `openConnection` / `txn` 等写或裸连接入口。这样前置条件求值可移到单元事务之外而不丢失写入保护。
- **理由**：lead 2026-12-23 裁定计数类叶子纳入本 WI，避免留下「已知但不可用」的类型；`viewExists` / `sequenceExists` 能用现有平台元数据零新增能力完成；只读门面（含只读 context）让「单元外求值」与零裸 JDBC 约束同时成立。
- **备选/被拒**：把 `tableIsEmpty` / `rowCount` 推给 WI18：lead 已裁定不采用。让 `customCondition` 直接拿到可写 `IJdbcTemplate`：单元外求值会失去事务/写入保护；拒绝。改掉 `customCondition` 的旧绑定名：破坏既有 XPL 迁移；拒绝。

### D10 checker 求值输入与分派契约

- **决策（已裁决：以模型类为键的单一类型表派生 type、新增 string 注册 API 并保留旧重载；其余建议）**：
  - **单一类型表 `PreconditionTypes`（位于 `precondition/` 包）**：以模型 Class 为键，提供 `typeOf(Class)` 派生 type token；查找沿超类链回溯（子类可复用父类声明的 type）。分派按该 token；模型必须先是 `DbPreconditionModel`。对 XML 解析模型，若声明 `type` 与 `typeOf(class)` 不一致 → 类型化错误；对程序化模型，`type` 可为 null，由 `typeOf(class)` 派生，**不要求手写 type**。
  - **注册 API**：新增规范入口 `registerPreconditionChecker(String type, IPreconditionChecker)`；旧的 `registerPreconditionChecker(Class, IPreconditionChecker)` 保留为兼容重载，注册时使用 `checker.getPreconditionType()`（不查 Class 表）。注册表允许通过注册引入新 type；**分派**遇到未注册 type 永远是 `ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE`，**永不** `continue`。同一 type 重复注册 → 类型化错误。
  - checker 返回结构化结果：是否满足 + 可选的诊断贡献；异常原样传播（由引擎统一转类型化错误），不返回 null、不吞异常。
  - 求值输入是每命令构造的只读上下文：迁移身份（version / type）、`querySpace` / `IJdbcTemplate` / `IDialect`、可选 `IOrmTemplate`、根包的只读 applied/history 视图、必要的当前 attempt 信息。`MigrationContext` **不新增账本字段**；只读视图由 `MigrationCommandSession`（`core/MigrationCommandSession.java:57-70`）的账本读面实现，checker 只读。
  - 两个注册重载都是构造/初始化期的非命令入口，必须在 `MigrationWriteEntryRegistry.java:160-163` 登记，并有覆盖测试。
- **理由**：类型 token 是迁移文件的公共契约；单一类型表避免「Class 分派」和「手写 type」两套事实。结构化结果才能表达 `onFail` / `WARN`，而只读上下文保持分层。
- **备选/被拒**：继续只按 Class 分派：Delta 扩展或生成类改名会静默失配；拒绝。要求程序化模型手写 `type`：容易漏写/写错，单一类型表已能派生；拒绝。把 `MigrationLedgerStore` 直接塞进 checker：checker 获得写能力、层次反转；拒绝。checker 返回 boolean（现状）：无法区分 false 与错误；拒绝。

### D11 未知类型、未知 `onFail` 与非法模型永远响亮失败

- **决策（已裁决：接受平台底层错误码；未知类型校验前移；未知属性不报错）**：
  - 运行期未知类型 → `ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE`（参数至少含 version / preconditionId / preconditionType）。该校验在模型校验阶段完成（早于 `prepareUnit` 的种子行），因此「未知类型零账本写」可达成。
  - 非法模型（空 `and`/`or`、`not` 子条件数不为 1、重复/缺失 id、非 `DbPreconditionModel` 节点、叶子缺必填字段、模型类与 type 不一致、运行期未知或空字符串 `onFail`；`null` 解析为 `HALT`）→ `ERR_DB_MIGRATION_PRECONDITION_MODEL_INVALID`（带 version / id / detail）。
  - `MARK_RAN` 不适用（续跑有前缀、repeatable 重跑）→ `ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE`。
  - XML 层**未知元素**与**未知枚举值**由 xdef 解析期拒绝；`parse-mode=legacy` **不**放宽前置条件未知类型（无 `strict=false`，不新增放宽配置键）。**未知属性不报错**：按平台 XDSL 语义进入模型的 ext props，前置条件求值不消费它们；计划与测试不把「未知属性全部拒绝」当作契约。
  - **错误码口径**：解析期的结构性问题可以暴露平台底层错误码（例如重复键 `nop.err.commons.list-not-allow-duplicate-key`，`CommonErrors.ERR_LIST_NOT_ALLOW__DUPLICATE_KEY`），测试断言该精确错误码；迁移自有校验（未知 type、非法容器、MARK_RAN 不适用等）使用上表的迁移错误码。不做 raw XNode 预检来强行改写平台错误码。
  - checker 抛出的异常永远不被 `onFail` 转换成继续。
- **理由**：设计 02 §一.7 与 §八「未知条件类型：永远响亮失败，没有 `strict=false` 的例外」；设计 01 §十「没有关闭 A7 失败的开关」。
- **备选/被拒**：`onFail=CONTINUE` 时允许未知类型继续：直接违反设计；拒绝。legacy 档把未知前置条件当忽略：同拒。把模型错误复用为普通 `ERR_DB_MIGRATION_PRECONDITION_FAILED`：无法区分「条件为假」与「模型坏了」；拒绝。把平台重复键错误改写成迁移错误码：需要 raw XNode 预检、重复平台逻辑；lead 已裁定接受平台错误码。

### D12 前置条件在命令生命周期中的位置

- **决策（已裁决：新执行 `HALT` 保持 `PENDING`；有 attempt 的续跑 `HALT` 写 `DIRTY`。单一求值入口与 fail-closed 续跑为建议）**：
  - 前置条件每个迁移 attempt **只求值一次**，位置在 `prepareUnit` 之后、`beginApply` 之前（整轮锁内、PENDING seed 行之上）。`MARK_RAN` 在这里执行 `PENDING → MARKED_RAN`；`HALT` 在这里抛出且不写 `FAILED`；`CONTINUE` / `WARN` 继续进入 attempt。
  - 删除 `applyChangesInUnit:1346` 与 `executeApply:1545` 的重复求值；`runResumeUnit:818` 保留**fail-closed 复核**：已有成功前缀时任何不满足的前置条件一律按 `HALT`/`DIRTY` 处理，`MARK_RAN` / `CONTINUE` / `WARN` 不能跳过或掩盖半完成迁移。
  - `MARK_RAN` 只允许在没有成功前缀的 `PENDING` 状态（D4）；续跑或 repeatable 重跑上类型化拒绝。
  - `HALT` 的账本效果严格按下面的状态矩阵；除 `RUNNING` 续跑外一律**保持原状态并抛错**，绝不覆盖 `SUCCEEDED`。

  | HALT 时的 history 状态 | attempt | 效果 |
  |---|---|---|
  | `PENDING`（新执行） | 0 | 保持 `PENDING`，不分配 attempt，无 change 行，抛错 |
  | `PENDING`（非零 attempt） | > 0 | 保持 `PENDING`，不改 attempt，抛错 |
  | `SUCCEEDED`（repeatable 重跑） | > 0 | 保持 `SUCCEEDED`（保留原 attempt/checksum），抛错，绝不覆盖 |
  | `RUNNING`（续跑） | > 0 | 写 `DIRTY` 并给出可见原因，停止命令 |
  | 其他状态 | — | 由既有状态门类型化拒绝，不进入前置求值 |

  > **lead 2026-12-23 更正**：此前一条消息误述为「`PENDING` attempt>0 写 `DIRTY`」；以上表为准——`PENDING`（含非零 attempt）保持 `PENDING`、不改 attempt、抛错。

- **理由**：`MARKED_RAN` 是设计状态图中的 `PENDING → MARKED_RAN`，不能从 `RUNNING` 合法到达；三处重复求值会产生重复副作用（尤其 `MARK_RAN` 的账本写）和不一致终态。fail-closed 复核保证续跑安全。
- **备选/被拒**：
  - 保持现有「attempt 内求值」：需要新增 `RUNNING → MARKED_RAN` 边，偏离设计 01 §6.2；拒绝。
  - `HALT` 走 `beginApply` 后写 `FAILED`（现状）：能保留 `FAILED` 行，但为 HALT 付出了不必要的 attempt；作为备选记录，不推荐。
  - 续跑时完全跳过前置条件：可能掩盖环境变化；拒绝。

### D13 xdef 契约变更与代码生成（受保护，已裁决）

- **决策（已裁决）**：`migration.xdef` 只做增量扩展；`_gen` 必须经官方生成器（nop-ib 的 precompile 任务，`nop-ib.tasks.json:1-24` + `gen-migration-xdsl.xgen:1-3`）重生成，禁止手改。契约测试扩展 `TestMigrationXdefContract.java:97-113`：全部节点继承 `DbPreconditionModel`、声明 `id`、容器的嵌套 body 类型正确、叶子保留既有属性。xdef 变更与 `_gen` 变更必须同一提交。owner doc 为设计 02 §八；设计 03 仅在涉及方言/DDL 能力描述时同步。lead 2026-12-23 已把 roadmap WI12 行改为「是」。
- **理由**：AGENTS.md 生成物红线；设计 01 §九「模型是唯一事实源」。
- **备选/被拒**：手写模型类补齐：会被下一次生成覆盖且违反红线；拒绝。保持 xdef 不变、在 Java 里做嵌套：模型契约与实现分叉；拒绝。

### D14 与 WI13 / WI16 / WI18 的边界

- **WI13（validate / info / baseline / fake / repair / out-of-order）（已裁决验收边界）**：`MARKED_RAN` 的状态 token、`isApplied`、checksum 例外与回滚拒绝由 WI12 提供；`validate` / `info` 的命令输出、问题码、`baseline` / `migrate --fake` / `rollback --fake` 由 WI13 实现。WI12 用引擎的 applied-state 投影（与未来 `validate` 同一谓词）证明「`MARK_RAN` 后视为已运行」；WI13 必须把它暴露为 `validate` 输出。不得用不存在的 `validate` 命令当证据，也不冒充已交付该命令。
- **WI16（方言能力清理）**：`dbms` 的名称匹配是用户选择器，不是渲染分支；`DbTypeNames` 只有一份。WI16 不删除 `dbms` 语义。
- **WI18（EQL 数据面）**：`eqlCheck` 的只读查询由 WI12 交付；`eql` 变更、EQL 谓词、视图体、计划器 schema 投影由 WI18 交付；两边共享同一 EQL 执行 seam，不重复实现。lead 2026-12-23 负责同步 roadmap WI18 行（注明 `eqlCheck` 由 WI12 交付、WI18 共享 seam）；本计划以该裁定为准，不再声称边界未裁定。
- **WI14（plan/dry-run）**：前置条件结果在 plan 输出中的展示归 WI14；WI12 只保证结果结构化、可被展示。
- **WI17（多库）**：`eqlCheck` / `dbms` 的真库矩阵归 WI17；WI12 只给 H2 证据。

## Execution Plan

> **Phase 依赖是硬约束**：Phase 1（模型/xdef/生成物）是全部后续 Phase 的前置。Phase 2（求值器/onFail）依赖 Phase 1 的模型树。Phase 3（`MARK_RAN` 落账）依赖 Phase 2 的动作解析与 D3 的行为定义；Phase 4（叶子）依赖 Phase 1 模型与 Phase 2 求值上下文，可与 Phase 3 在同一求值器上顺序推进但不越过其契约。Phase 5（端到端/回归/收口）依赖 Phase 1–4 的全部 Exit Criteria 为 `[x]`。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把 Status 改为 `completed`。
>
> 本计划串行执行：所有 Phase 都触碰 `precondition/` 与 `MigrationEngine` 的同一调用面，不满足并行文件集不相交门。

### Phase 1 - 前置条件模型 v2、xdef 契约与官方代码生成

Status: completed
Targets: `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/db-migration/migration.xdef`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/model/` 与 `model/_gen/`（官方生成器）；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationFileScanner.java`（raw XNode 的块级 `onFail`/`expect` 归一）；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/PreconditionExpect.java`、新增 `onFail` 枚举与单一类型表 `PreconditionTypes`；`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/TestMigrationXdefContract.java`、新增 `TestPreconditionModelV2`

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D1 模型形状（嵌套容器、块级 `onFail` 合成根 `and`、叶子、全局唯一 id、容器 arity、只做增量、新属性无 xdef 缺省）。
- [x] `Decision`：D5 保留 enum，raw XNode 预检把 `exists` / `notExists` 归一为 `EXISTS` / `NOT_EXISTS`；null 保持 null，无第三种语义。
- [x] `Decision`：D13 xdef 受保护面的执行前提（独立 plan audit / lead 批准；roadmap 行已由 lead 同步为「是」）。
- [x] `Feature`：xdef 增加 `and` / `or` / `not`（可递归引用同一 body）、节点级 `onFail`（无 xdef 缺省）、块级 `onFail`（由 `MigrationFileScanner` 的 raw XNode 合成根 `and`，`preconditions` 保持 List）、`viewExists` / `sequenceExists` / `eqlCheck` / `dbms` / `changeSetApplied` / `tableIsEmpty` / `rowCount` 叶子；既有 5 叶子与属性不变。
- [x] `Feature`：`onFail` 枚举与 `PreconditionExpect` 的拼写归一（`MigrationFileScanner` 的 raw XNode 预检）；未知值不在运行期回落缺省（`onFail=null` 运行期解析为 `HALT`；`expect=null` 由求值器解释为 `EXISTS`）。
- [x] `Feature`：单一类型表 `PreconditionTypes`（Class → type，`typeOf(Class)`）；`registerPreconditionChecker(String type, ...)` 为规范入口，旧 `Class` 重载保留兼容。
      （Phase 1 交付 `PreconditionTypes`；String 注册重载与 type-token 分派按 D10 属 Phase 2，`MigrationEngine` 不在 Phase 1 Targets，见汇报的偏差项。）
- [x] `Fix`：`MigrationModelValidator` 增加前置条件树校验：id 唯一/必填、容器 arity、未知 type（经 `PreconditionTypes`）、叶子必填字段、`eqlCheck` 的单 SELECT 语法（复用 `EqlSupport`）。
- [x] `Proof`：既有 `V2.0.0__v2_all_elements.migration.xml` 在 strict 档仍解析；新嵌套 fixture 可解析。
- [x] `Proof`：块级 `onFail` 的解析形状：`<preconditions onFail="CONTINUE">` 解析为单个根 `and` 节点（`onFail=CONTINUE`），`preconditions` 仍是 List；无块级 `onFail` 时不合成。
- [x] `Proof`：单子条件 + 块级 `onFail` 合法（合成根豁免 arity）；零子条件 + 块级 `onFail` 报错；用户 id 与保留 id 冲突报错。
- [x] `Proof`：XML 未知元素、未知枚举值、空 `and`/`or`、`not` 子条件数错误、缺 id 全部拒绝且错误可定位；重复 id 断言平台底层错误码（实测同容器重复为 `nop.err.xlang.xdsl.multiple-node-has-same-unique-attr-value`，跨容器为迁移错误码；平台在 XML list body 不产生 `nop.err.commons.list-not-allow-duplicate-key`，不做 raw XNode 预检改写）。
- [x] `Proof`：未知属性按平台 XDSL 语义进入 ext props，不作为迁移错误（不写「未知属性全部拒绝」的断言）。
- [x] `Proof`：checksum 金样：对现有含前置条件的 fixture，改动前后 V2 语义 checksum 相同（`230fe0b370d59cd1329bd7ee9e05a80f54d1ebbd7ee97002b3b61c685976bc5c`）。
- [x] `Proof`：`expect` 契约：`exists` / `notExists` 经 raw XNode 预检归一为 `EXISTS` / `NOT_EXISTS`；null 保持 null（checksum 不变，求值器解释为 `EXISTS`）；非法值为类型化错误。
- [x] `Proof`：`_gen` 由官方生成器重生成（`ib-run compile -pl :nop-db-migration` 的 `nop-db-migration-precompile` 任务 executed），无手改；`TestGeneratedArtifactBoundary` 绿。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] xdef 中 `and` / `or` / `not` / `onFail` / 新叶子全部存在，且既有 5 叶子属性集合未减少；契约测试覆盖每个节点继承 `DbPreconditionModel` 并声明 `id`（`TestMigrationXdefContract`）。
- [x] `_gen` 由官方生成器产出（有命令与日志证据），`git diff` 中无手改的 `_gen` 行。
- [x] 非法模型矩阵（未知元素、未知枚举值、空容器、`not` arity、缺 id、未知 type）全部拒绝，错误码与 detail 可定位；重复 id 断言平台底层错误码。
- [x] 未知属性进入 ext props 且不被前置条件求值消费（平台 XDSL 语义，不作为错误）。
- [x] 既有 v2-contract fixture 在 strict 档解析通过；legacy 档不放宽未知前置条件。
- [x] 块级 `onFail` 解析/继承：合成根 `and` 的形状、缺省传播（`PreconditionOnFail.effective`）、子节点显式覆盖都有断言。
- [x] checksum 金样：现有含前置条件的 fixture 改动前后 V2 checksum 相等。
- [x] **端到端验证**：迁移 XML 文件经 `MigrationFileScanner` 解析后，得到完整嵌套模型树（不是测试直接 new 模型）；引擎可见性与 type-token 分派验证在 Phase 2。
- [x] **接线验证**：块级 `onFail` 合成的根 `and` 在模型树中可观察，且没有 wrapper 对象（`preconditions` 仍是 List）。
- [x] **无静默跳过**：未知 type、非法容器、重复 id 在模型校验阶段显式失败；不存在「解析不到就忽略」的分支。
- [x] owner-doc：`ai-dev/design/nop-db-migration/02-migration-model.md` §八 已同步最终模型形状；`03-dialect-and-ddl.md` 不涉及方言/能力描述，`No owner-doc update required`；`docs-for-ai/` 无 db-migration owner doc，明确归 WI21。
- [x] `ai-dev/logs/` 对应日期条目已更新（共享面由 coordinator 串行写入时，本执行者按指令不直接写并记录待写内容）。
      （本执行者按 lead 指令不写共享面。待写内容：WI12 Phase 1 完成模型 v2/xdef/官方重生成；nop-ib 全量 1040 tests / 9 个 surefire-fork 环境失败（surefire.test.class.path 未设置），Maven 回退 1041/0/0；checksum 金样不变；`TestPreconditionModelV2` 32 tests。）

### Phase 2 - 嵌套求值器、`onFail` 四值与未知类型响亮失败

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/`（checker 契约与求值器）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`（`checkPreconditions`、命令入口的模型校验与调用点）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationCommandSession.java`（只读视图）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationResult.java`（结构化诊断）、根包只读视图接口、`DbMigrationErrors.java`、`MigrationWriteEntryRegistry.java`；`src/test/java/io/nop/db/migration/precondition/`（新增 `TestPreconditionEvaluation`、`TestPreconditionOnFail`，更新 `TestPreconditionCheckers`）、`src/test/java/io/nop/db/migration/core/TestMigrationEngine.java`、`src/test/java/io/nop/db/migration/core/TestModulePackageBoundaries.java`、`src/test/java/io/nop/db/migration/TestDbMigrationErrors.java`

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D2 继承/组合/严重度语义与 D3 四值行为。
- [x] `Decision`：D10 checker 输入、结构化结果与 type-token 分派。
- [x] `Decision`：D11 错误码分配与「异常不受 onFail 影响」。
- [x] `Feature`：递归求值器（`and` / `or` / `not`、`expect`、有效 `onFail` 继承、严重度动作解析）。
- [x] `Feature`：`HALT` 命令级停止；`CONTINUE` / `WARN` 的结构化诊断写入 `MigrationResult` 的诊断列表（severity / 前置 id / type / message），`WARN` 与 `CONTINUE` 以 severity 区分，不只日志。
- [x] `Fix`：未知 checker 不再 `continue`，改抛 `ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE`。
- [x] `Fix`：checker 模型类型不匹配不再返回 `false`；`customCondition` 空表达式不再返回 `true`；二者均为类型化错误。
- [x] `Fix`：checker 抛出的异常不被 `onFail` 吞掉（含 `CONTINUE` / `WARN`）。
- [x] `Fix`：删除 `applyChangesInUnit` 与 `executeApply` 的重复求值，把前置条件求值前移到 `migrateOne` 单一入口（`MigrationEngine.java:587,1105`）；`MARK_RAN` 落账在 Phase 3。
- [x] `Fix`：`customCondition` 的 XPL 绑定 `dialect`、只读 `jdbcTemplate`、`change`；旧 `context` 名字保留但改为只读 getter 视图（有意破坏可写 context）。门面默认拒绝未列入白名单的方法（白名单至少 `executeQuery`、`exists*`、`getTableMeta`、`getDialectForQuerySpace`），逐方法测试。
- [x] `Fix`：`migrate` / `rollback` 命令入口对程序化模型调用同一 `MigrationModelValidator`（跨容器重复 id、空容器、`not` arity、未知 type）。
- [x] `Fix`：`ERR_DB_MIGRATION_PRECONDITION_FAILED` 增加 `ARG_PRECONDITION_ID` 参数并纳入 `TestDbMigrationErrors` 参数一致性检查。
- [x] `Proof`：`and` / `or` / `not` × `expect` 的真值表（含空/单元素边界被拒绝）。
- [x] `Proof`：`onFail` 继承矩阵（块级合成根缺省、容器缺省、叶子显式覆盖、深层覆盖、`null` 运行期解析为 `HALT`）。
- [x] `Proof`：严重度混合时的动作选择（`HALT` 胜出、`MARK_RAN` 次之、`WARN` 再次、`CONTINUE` 最后）。
- [x] `Proof`：每种非 `MARK_RAN` 值的行为：`HALT` 不执行且抛；`CONTINUE` 执行；`WARN` 执行且有可见告警。
- [x] `Proof`：未知类型、checker 异常在 `CONTINUE` / `WARN` 下仍失败。
- [x] `Proof`：未知类型在 `prepareUnit` 种子行之前被模型校验拒绝（零账本写：无 history/change 行）。
- [x] `Proof`：程序化模型（不手写 `type`）经 `PreconditionTypes.typeOf(Class)` 正确分派；未知类类型化失败。
- [x] `Proof`：写入口登记覆盖 `registerPreconditionChecker(String, ...)` 与旧 `Class` 重载。
- [x] `Proof`：包边界测试覆盖新只读接口（`precondition-><root>` 既有边；若 `DbTypeNames` 移动则边集不新增）。
- [x] `Proof`：`customCondition` 的 `context` 只读、`dialect` / `change` 可读、`jdbcTemplate` 白名单逐方法允许/拒绝。

Exit Criteria:

- [x] 真值表全矩阵有测试，容器嵌套至少三层。
- [x] `onFail` 继承与严重度顺序有逐格测试；不存在依赖声明顺序的隐藏规则。
- [x] 块级 `onFail` 的继承有测试：合成根 `and` 的缺省被顶层子节点继承，子节点显式值覆盖，嵌套容器逐层覆盖。
- [x] `HALT` 在有 `failOnError=false` / `fail-fast=false` 时仍停止命令（行为测试；`testFailedPreconditionBlocksMigration` 的旧期望按新契约翻转，作为已记录偏差）。
- [x] `CONTINUE` / `WARN` 都执行 changeset，且 `WARN` 在 `MigrationResult` 的结构化诊断列表中有可断言条目（`severity=WARN`，区别于 `CONTINUE` 的 `INFO`；含前置 id / type / message；不是只断言日志文本）。
- [x] 未知类型有精确错误码 `ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE`，且在 `prepareUnit` 种子行之前被拒绝：无 history 行、无 change 行（零账本写）。
- [x] checker 异常在 `CONTINUE` / `WARN` 下不被吞：测试断言异常/错误码，而不是静默通过。
- [x] 嵌套 XML → 模型树 → `MigrationEngine.checkPreconditions` 看到同一棵树（对象断言，含容器/叶子 id 与 type）。
- [x] 解析出的容器/叶子按 type token 分派（记录型 checker 探针），而不是按生成 Class 名分派；程序化模型不手写 type 也能分派。
- [x] `migrate` / `rollback` 入口对程序化模型执行同一套模型校验（跨容器重复 id、空容器、`not` arity、未知 type），且错误可定位。
- [x] 包边界：checker 只依赖根包只读接口与既有允许包，不新增 `precondition->ledger` 边；若 `DbTypeNames` 移动，`TestModulePackageBoundaries` 不新增边。
- [x] `customCondition` 绑定面：`context` 只读（修改失败）、`dialect` / `change` 可读、`jdbcTemplate` 白名单逐方法允许/拒绝；有意破坏已记录并附兼容说明。
- [x] 同一迁移只求值一次（源码/架构断言：`checkPreconditions` 在正常新执行路径只有一个调用点；续跑的 fail-closed 复核单独标记）。
- [x] **端到端验证**：H2 上文件驱动迁移，用嵌套 `and/or/not` 控制是否建表；满足与不满足两条路径都从 XML 入口跑到最终结果。
- [x] **接线验证**：引擎真实调用求值器（探针计数），不是测试直接调用求值器。
- [x] **无静默跳过**：`grep`/源码测试证明不存在「未注册 checker 就 continue」、不存在空方法体或吞异常分支。
- [x] owner-doc：`02-migration-model.md` §八 的求值语义、诊断与 `customCondition` 绑定面已同步；`01-architecture-baseline.md` §八 的阻塞性校验清单已加入前置条件 `HALT`。
- [x] `ai-dev/logs/` 对应日期条目已更新。
      （本执行者按 lead 指令不写共享面。待写内容：WI12 Phase 2 完成嵌套求值器、`onFail` 四值动作解析、`HALT` 命令级停止、`CONTINUE` / `WARN` 结构化诊断、未知类型响亮失败与 type-token 分派；nop-ib 快路径因服务内 precompile 用旧 nop-xdefs 快照重生成 `_gen` 不可用，按 AGENTS.md 用 Maven 回退；模块全量 1081 tests / 0 failures。）

### Phase 3 - `MARK_RAN` 落账本、applied 语义与续跑边界

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerStateMachine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/LedgerStates.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`（`MARK_RAN` 写入、`prepareUnit` applied 路径、`runResumeUnit` 边界；求值入口由 Phase 2 交付）、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/ledger/TestMigrationLedgerStateMachine.java`、`src/test/java/io/nop/db/migration/core/TestMigrationEngine.java`、新增 `TestMarkRanPrecondition`

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D4 账本形态与 applied 语义；D12 的 `HALT` 状态矩阵（求值入口归 Phase 2）。
- [x] `Feature`：`PENDING → MARKED_RAN` 状态边与条件更新写入（fencing，不新增 attempt）。
- [x] `Feature`：`MARK_RAN` 在 Phase 2 交付的 `migrateOne` 前置条件入口落账（`PENDING → MARKED_RAN`）并跳过 changeset；本 Phase 不重复实现求值前移。
- [x] `Fix`：`HALT` 按 D12 状态矩阵落账：新执行/非零 attempt 的 `PENDING` 保持原状态并抛错；repeatable 重跑保持 `SUCCEEDED` 并抛错；`RUNNING` 续跑写 `DIRTY`。
- [x] `Fix`：`MARKED_RAN` 行跳过 checksum 比较（不阻塞后续迁移）；`repair --align-checksum` 既有语义不变。
- [x] `Fix`：`MARK_RAN` 在所有 repeatable 迁移（含首次 `PENDING`）与有成功前缀的续跑上类型化拒绝：不分配 attempt、不写 change 行；`RUNNING` 续跑按 D12 fail-closed 为 `DIRTY`（lead 2026-12-23 裁定）。
- [x] `Proof`：`PENDING → MARKED_RAN` 支持；`MARKED_RAN → PENDING` 仍不支持；`rollback` 仍拒绝。
- [x] `Proof`：`MARK_RAN` 后零 change 行、零 changeset 语句执行；第二次 `migrate` 为 no-op。
- [x] `Proof`：`MARK_RAN` 记录的执行计数口径：`getExecutedCount()` 不计入 `MARKED_RAN`，记录状态仍可见。
- [x] `Proof`：`validate` 等价判定（applied 谓词 + checksum 路径）把 `MARKED_RAN` 视为已运行，不报 pending、不因 checksum 变化阻塞。
- [x] `Proof`：`MARK_RAN` 后下一条迁移继续执行（它不是失败）。
- [x] `Proof`：`info` 面状态 token 保留为 `MARKED_RAN`（命令输出归 WI13，Phase 5 记录边界）。

Exit Criteria:

- [x] 状态机测试改为 `PENDING → MARKED_RAN` 支持、`MARKED_RAN → PENDING` 不支持；`MARKED_RAN` 仍被回滚选择门拒绝。
- [x] 行为测试断言 `MARK_RAN` 迁移的 changeset 零语句执行（表不存在/探针零调用），history 为 `MARKED_RAN`，无 change 行。
- [x] 第二次 `migrate` 不执行、不新增 attempt、不改状态；`isApplied` 与 checksum 路径都有断言。
- [x] `MARKED_RAN` 行在文件内容变化后不抛 `CHECKSUM_MISMATCH`（与 legacy checksum 的告警路径区分）。
- [x] 所有 repeatable 迁移（含首次 `PENDING`）与有前缀续跑的 `MARK_RAN` 都类型化拒绝，错误码为 `ERR_DB_MIGRATION_PRECONDITION_MARK_RAN_NOT_APPLICABLE`；`PENDING`/attempt==0 场景账本不变，`RUNNING` 续跑按 D12 写 `DIRTY` 并以该具体错误码上报（lead 2026-12-23 裁定）。
- [x] `MARK_RAN` 之后的后续迁移继续执行（`failOnError` 不参与）。
- [x] `HALT` 状态矩阵逐行有测试：`PENDING`（attempt=0）保持、`PENDING`（attempt>0）保持、repeatable `SUCCEEDED` 保持且绝不覆盖、`RUNNING` 续跑写 `DIRTY`；下一次 `migrate` 在条件修复后按原状态继续。
- [x] `getExecutedCount()` 不把 `MARKED_RAN` 计入执行数；`MARKED_RAN` 记录状态可见。
- [x] **端到端验证**：两个迁移 V1（`MARK_RAN`）/ V2（建表）文件驱动执行：V1 不执行、V2 执行；再跑一次零执行。
- [x] **接线验证**：前置条件动作 → 账本状态写的调用链在运行时连通（账本行断言，不是测试直接调用 store）。
- [x] **无静默跳过**：`MARK_RAN` 不写 `SUCCEEDED`、不伪造 change 行；不适用场景显式报错。
- [x] owner-doc：`01-architecture-baseline.md` §6.2 的状态边说明（`PENDING → MARKED_RAN` 已支持）**与 `:202` 的触发标签**已更新为包含前置 `MARK_RAN`；baseline / `migrate --fake` 作为尚未交付的命令面保留（规范文档按 SSOT 规则不写 WI 编号，WI13 归属在 roadmap 记录）；`04-execution-recovery-and-operations.md` §7.2/§7.6 的 `MARKED_RAN` 语义已同步。
- [x] `ai-dev/logs/` 对应日期条目已更新。
      （本执行者按 lead 指令不写共享面。待写内容：WI12 Phase 3 完成 `MARK_RAN` 落账（`PENDING → MARKED_RAN`、attempt 0、无 change 行）、applied 投影与 checksum 豁免、repeatable/续跑类型化拒绝、`HALT` 矩阵补全；nop-ib 全量 1098 tests / 9 个 surefire-fork 环境失败（`surefire.test.class.path` 未设置），Maven 回退 1098/0/0/0 BUILD SUCCESS；`TestMarkRanPrecondition` 14 tests、`TestMigrationLedgerStateMachine` 29 tests、`TestMigrationEngine` 25 tests。）

### Phase 4 - 叶子补齐：`eqlCheck`、`dbms`、`changeSetApplied`、`viewExists` / `sequenceExists`

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/`（新 checker 与元数据修复）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/DbTypeNames.java`（执行时移到根包 `io.nop.db.migration`，连同引用）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/EqlSupport.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationModelValidator.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationCommandSession.java`、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/precondition/`（新增 `TestPreconditionLeaves`、`TestEqlCheckPrecondition`，更新 `TestPreconditionCheckers`）、`src/test/resources/_vfs/nop/db-migration/`（EQL fixture）

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D6 `eqlCheck` 契约与 WI18 边界；D7 `dbms`；D8 `changeSetApplied`；D9 叶子纳入。
- [x] `Feature`：`viewExists` / `sequenceExists` 经 `IJdbcTemplate.existsView` / `existsSequence`；不支持时类型化。
- [x] `Feature`：`dbms` 经 `DbTypeNames` 归一匹配；`DbTypeNames` 单实现并移到根包。
- [x] `Feature`：`changeSetApplied` 经只读账本视图判定 applied（含 `MARKED_RAN`），未知状态类型化。
- [x] `Feature`：`eqlCheck` 单 SELECT 校验 + `prepareUnit` 实体/列解析 + ORM 编译/只读执行 + 存在性结果；无 ORM 类型化拒绝、无裸 SQL 回退。
- [x] `Feature`：`tableIsEmpty` / `rowCount` 经 `IJdbcTemplate` 的计数查询；标识符严格正则校验 + `IDialect` 归一/转义；无 `INFORMATION_SCHEMA`、无任意 SQL 片段、无方言分支。
- [x] `Fix`：`tableExists` / `columnExists` / `foreignKeyExists` 改走 `IJdbcTemplate.exists*`，删除手写 `INFORMATION_SCHEMA`。
- [x] `Fix`：`customCondition` 使用新求值上下文：`context` 只读视图、`dialect` / `change` 绑定、`jdbcTemplate` 默认拒绝门面（白名单逐方法），仍不暴露 `Connection` / `DataSource`。
- [x] `Proof`：每个叶子的正例/反例/`expect` 取反；不支持方言的类型化失败。
- [x] `Proof`：`eqlCheck` 的 DML/DDL/多语句/事务控制拒绝；空结果 false、有行 true；无 ORM 精确错误码；ORM-backed H2 真执行（复用 `/nop/db-migration/test/orm/biz-customer.orm.xml`）；不可解析实体在 `prepareUnit` 被拒绝。
- [x] `Proof`：`changeSetApplied` 对 `SUCCEEDED` / `MARKED_RAN` 为真，对 `FAILED` / `DIRTY` / `RUNNING` / `PENDING` / 缺失为假；未知状态报错。
- [x] `Proof`：`dbms` 对 h2 命中、mysql 不命中、`sqlserver` 与 `mssql` 归一、`expect` 取反。
- [x] `Proof`：`tableIsEmpty` 空表/非空表、`rowCount` 的 min/max 边界、`min > max` 类型化、非法标识符拒绝、表不存在类型化、`expect` 取反。
- [x] `Proof`：`customCondition` 的 `context` 只读（修改抛错）、`dialect` / `change` 可读、`jdbcTemplate` 白名单逐方法（允许 `executeQuery` / `exists*` / `getTableMeta` / `getDialectForQuerySpace`；拒绝 `executeUpdate` / DDL / `runWithConnection` / `openConnection` / `txn`）。
- [x] `Proof`：`precondition/` main 代码不存在 `INFORMATION_SCHEMA` 字面量；不存在 `executeUpdate` 的 `eqlCheck`。

Exit Criteria:

- [x] 存在性叶子只经 `IJdbcTemplate.exists*`（记录型代理断言没有 `executeQuery` / `runWithConnection`）；计数叶子只经“严格标识符校验 + 方言转义”的 `SELECT COUNT(*)`（断言无 `INFORMATION_SCHEMA`、无任意 SQL 片段、无 `runWithConnection`）。
- [x] `tableIsEmpty` / `rowCount` 的空表、非空、min/max 边界、`min > max` 类型化、非法标识符拒绝、表不存在类型化、`expect` 取反全部有测试；表/模式名不是可绑定参数。
- [x] `eqlCheck` 在无 ORM 时抛 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`，且没有任何 `IJdbcTemplate` 执行（记录型断言）。
- [x] `eqlCheck` 在有 ORM 的 H2 fixture（`biz-customer.orm.xml`）上执行真实 EQL SELECT，并正确返回 true/false；`expect=notExists` 取反；不可解析实体在 `prepareUnit` 被拒绝且零执行；列级解析若不能前移，偏差已记录。
- [x] `eqlCheck` 拒绝 DML、DDL、多语句、事务控制语句，错误码为 `ERR_DB_MIGRATION_INVALID_EQL`。
- [x] `changeSetApplied` 覆盖 applied / not applied / unknown state 三类，且不额外查询 JDBC。
- [x] `dbms` 覆盖命中、未命中、归一、`expect` 取反。
- [x] `viewExists` / `sequenceExists` 覆盖存在、不存在、方言不支持三类。
- [x] `customCondition`：`context` 只读（写失败）、`dialect` / `change` 可读；`jdbcTemplate` 白名单逐方法有允许与拒绝测试；有意破坏已记录。
- [x] `DbTypeNames` 移到根包后 `TestModulePackageBoundaries` 通过且未新增边。
- [x] **端到端验证**：一条迁移文件同时使用 `dbms` + `changeSetApplied` + `eqlCheck`（ORM-backed H2），从 XML 解析到 migrate 结果完整跑通。
- [x] **接线验证**：每个新叶子都由 `MigrationEngine` 的注册表按 type token 解析并调用（探针断言），不是测试直接 new checker。
- [x] **无静默跳过**：每个叶子在不支持/缺运行时/非法输入时都有类型化错误；没有返回 false/true 冒充。
- [x] owner-doc：`02-migration-model.md` §八 的叶子清单与 `eqlCheck` 语义已同步；`03-dialect-and-ddl.md` 仅在方言/能力描述涉及 `dbms` 或 `existsView` / `existsSequence` 时同步，否则写 `No owner-doc update required`；`04-execution-recovery-and-operations.md` §8.4 若需要补充只读 SELECT 边界则同步，否则写 `No owner-doc update required`。
      （实际：`02-migration-model.md` §八 已同步叶子语义；`03-dialect-and-ddl.md`：No owner-doc update required（`dbms` 是用户选择器，`existsView` / `existsSequence` 是既有平台元数据探测，无方言/DDL 能力描述变化）；`04-execution-recovery-and-operations.md` §8.4：No owner-doc update required（`eqlCheck` 是前置条件只读检查，不改变执行/恢复边界）。）
- [x] `ai-dev/logs/` 对应日期条目已更新。
      （本执行者按 lead 指令不写共享面。待写内容：WI12 Phase 4 完成叶子补齐——`eqlCheck`（ORM 编译/只读执行、计划期实体/列解析、无 ORM 类型化拒绝、拒绝运行期参数）、`dbms`（`DbTypeNames` 移至根包）、`changeSetApplied`（只读 history 视图，含 `MARKED_RAN`）、`viewExists` / `sequenceExists`、`tableIsEmpty` / `rowCount`（严格标识符 + 方言转义计数查询）；`tableExists` / `columnExists` / `foreignKeyExists` / `indexExists` 改走 `IJdbcTemplate.exists*`，`precondition/` 无 `INFORMATION_SCHEMA`；Maven 回退 1123 tests / 0 failures / 0 errors / 0 skipped；nop-ib 全量仅 9 个 surefire-fork 环境失败（`surefire.test.class.path` 未设置）。）

### Phase 5 - 端到端矩阵、回归与收口

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`（新增 `TestPreconditionsEndToEnd`、`TestPreconditionNoSilentSkip`）、`src/test/resources/_vfs/nop/db-migration/`、`ai-dev/design/nop-db-migration/`、本计划文件

- Item Types: `Proof | Fix | Decision`

- [x] `Proof`：`onFail` 四值的端到端矩阵（同一嵌套模型，分别触发 HALT / CONTINUE / WARN / MARK_RAN）。
      （`TestPreconditionsEndToEnd`：`testHaltCellStopsTheCommandAndStaysPendingRetryable`、`testContinueCellExecutesAndRecordsAnInfoDiagnostic`、`testWarnCellExecutesAndRecordsAWarnDiagnostic`、`testMarkRanCellSkipsAndIsAppliedThenTheSecondCommandIsANoOp`。四个 fixture 共用同一 `and/or/not` 树，只改失败叶子的 `onFail`。）
- [x] `Proof`：`MARK_RAN` 之后不执行且 applied 判定为已运行；第二次命令 no-op。
      （`TestPreconditionsEndToEnd.testMarkRanCellSkipsAndIsAppliedThenTheSecondCommandIsANoOp` 断言 `MigrationCommandSession.isApplied` / `getHistoryState`、零 change 行、第二次 no-op 且 attempt/checksum 不变；`TestMarkRanPrecondition.testSecondMigrateIsANoOpAndTheAppliedProjectionSeesMarkedRan`。）
- [x] `Proof`：未知类型（XML 解析期平台错误码 + 程序化运行期 `ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE` 两条）零账本写。
      （`TestPreconditionsEndToEnd.testUnknownXmlElementUsesThePlatformCodeAndWritesNothing` 断言 `nop.err.xlang.xdsl.undefined-child-node`；`testUnknownProgrammaticTypeFailsBeforeTheSeedRowWithZeroLedgerWrite`；`TestPreconditionNoSilentSkip.testUnregisteredCheckerIsATypedErrorNeverASkip`、`testUnknownModelClassIsATypedError`。四条都断言无 history / change 行。）
- [x] `Proof`：嵌套三层 + `expect` + `not` 的组合真值表。
      （`TestPreconditionsEndToEnd.testThreeLevelAndOrNotExpectTruthTableFromFile`：文件解析出的三层 `and/or/not` + `expect="notExists"`，16 种控制表组合逐一断言 `(absent || present) && (second || !never)`；`testTruthTableControlsTheChangesetAtTheCommand` 覆盖命令级满足/不满足。）
- [x] `Proof`：无静默跳过架构测试：未注册 checker、空容器、未知状态、无 ORM 的 `eqlCheck` 都是类型化失败。
      （`TestPreconditionNoSilentSkip`：`testUnregisteredCheckerIsATypedErrorNeverASkip`、`testEmptyContainerIsATypedError`、`testUnknownHistoryStateIsATypedErrorNeverNotApplied`（命令路径 `LEDGER_INCONSISTENT`，只读视图 `UNKNOWN_LEDGER_STATE`）、`testEqlCheckWithoutOrmIsATypedErrorAndTheChangesetNeverRuns`；源码扫描 `testPreconditionSourcesHaveNoSilentSkipBranch`、`testEngineHasNoClassKeyedPreconditionLookup`。）
- [x] `Proof`：块级 `onFail` 合成根 `and`、checksum 金样、`HALT` 状态矩阵、repeatable `MARK_RAN` 拒绝、`MARKED_RAN` 执行计数、平台重复键错误码、未知属性 ext props、`customCondition` 只读 context 与白名单门面。
      （逐项测试：`TestPreconditionModelV2.testBlockOnFailSynthesizesRootAndWithoutWrapper`；`testChecksumGoldenSampleUnchanged`；HALT 矩阵 `TestPreconditionOnFail.testHaltStopsCommandEvenWhenFailFastAndFailOnErrorAreFalse` / `testHaltLeavesTheSeedRowPendingWithoutAttemptOrChangeRows` / `testHaltOnRepeatableRerunKeepsThePriorSucceededRow` 与 `TestMarkRanPrecondition.testHaltKeepsPendingWithAllocatedAttempt` / `testHaltOnRunningResumeMarksDirty`；repeatable `MARK_RAN` `TestMarkRanPrecondition.testRepeatableFirstPendingMarkRanIsRejected` / `testRepeatableSucceededRerunMarkRanIsRejected`；执行计数 `testMarkRanWritesMarkedRanAndExecutesNoChange` / `testFollowingMigrationStillRuns`；平台重复键 `TestPreconditionModelV2.testDuplicateIdInSameContainerUsesPlatformErrorCode`；未知属性 `testUnknownAttributesLandInExtProps`；`customCondition` `TestPreconditionCheckers.testCustomConditionReadsContextButCannotWriteIt` / `testCustomConditionBindsDialectAndChange` / `testCustomConditionJdbcTemplateIsADefaultDenyFacade` / `testReadOnlyJdbcFacadeAllowsOnlyTheQuerySurface`。全部在同一模块全量运行中通过。）
- [x] `Fix`：完整回归中发现的缺陷（按 `Fix` 处理，不降级为 follow-up）。
      （完整回归无本 WI 缺陷：Maven 回退全绿。nop-ib 一次运行中 `TestMigrationLockRenewal.testRenewalFailureAbortsCommand` 时序失败，同一代码在随后的 nop-ib 运行与 Maven 运行均通过，判定为既有测试的时序 flake，不是本 WI 引入的缺陷；两进程测试的 9 个 `surefire.test.class.path` 失败是 nop-ib fork 的已知环境限制，Maven 下全绿。）
- [x] `Decision`：WI13 的展示验收边界写入 plan（本 WI 不交付 `validate` 命令）。
      （边界：本 WI 只交付共享判定面 `MigrationCommandSession.isApplied` / `getHistoryState`（与未来 `validate` 同一谓词）、`MigrationHistoryManager.getExecutedVersions`、`MARKED_RAN` 状态 token、checksum 例外与回滚拒绝。WI13 必须把 applied-state 投影暴露为 `validate` 输出，并负责 `info` / `baseline` / `fake` / `rollback --fake` / out-of-order 的命令面。任何测试不得调用不存在的 `validate` / `info` 命令。）
- [x] `Proof`：`~/nop-ib/bin/ib-run test -pl :nop-db-migration` 全绿（或记录原因后 Maven 回退），测试数不低于 1007 基线。
      （nop-ib：1139 tests、0 errors、0 skipped、9 failed，9 个失败仅为两进程测试（`TestCrashRecoveryTwoProcess` 7、`TestMigrationLockTwoProcess` 2）的 `surefire.test.class.path` 环境限制。Maven 回退（文档化命令）：1139 tests / 0 failures / 0 errors / 0 skipped，BUILD SUCCESS。基线 1007 已超过。）
- [x] `Proof`：`~/nop-ib/bin/ib-run check --paths <changed files> --json` 通过。
      （`ib-run check --paths <两个新测试类> --json`：编译成功；测试阶段 exit=1 只由上述 9 个已知环境失败导致。按 AGENTS.md 记录原因并用 Maven 回退回验全绿；未降级任何断言。）
- [x] `Proof`：三脚本：`check-doc-links.mjs --strict` = 0、`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` = 0、`check-plan-checklist.mjs <this plan> --strict` = 0（closure 时）。
      （`check-doc-links.mjs --strict` 退出码 0；`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0；`check-plan-checklist.mjs ai-dev/plans/2674-wi12-preconditions-v2.md --strict` 当前退出码 0（非 completed plan 仅有未勾选项 warning）。closure audit 写入 `## Closure` 后必须复跑，届时须在没有未勾选项的情况下仍为 0。）
- [x] `Proof`：独立 closure audit（不同 subagent / task_id）完成并写入 `## Closure`。
      （由 lead 发起，`wi12-closure-auditor` 执行；本执行者不请求、不自审（`00-plan-authoring-and-execution-guide.md` 的 Closure Audit Rule）。裁决与证据见 `## Closure`。）

Exit Criteria:

- [x] roadmap WI12 出口逐条有命名测试：每种 `onFail` 有行为测试；`MARK_RAN` 之后不执行且 applied-state 投影（未来 `validate` 的同一谓词）视为已运行；未知类型有错误码。WI13 必须把该投影暴露为 `validate` 输出（跨 WI 验收义务，不用不存在的命令当证据）。
      （映射见本节末尾「WI12 roadmap 三出口 → 证据」。）
- [x] 四种 `onFail` 在端到端（文件 → migrate → 账本/结果）中各至少一条测试，且断言的是行为而非日志文本。
      （四个矩阵测试 + `testOneMigrationSequenceCoversAllFourActionsAndThenRunsToCompletion`：同一命令序列内 CONTINUE/WARN 执行、MARK_RAN 跳过、HALT 停止；第二次命令在修复后执行，第三次 no-op。断言行为/账本/表状态，不断言日志文本。）
- [x] `MARK_RAN` 的 applied 判定与 checksum 例外有测试；`rollback` 拒绝有回归。
      （`TestMarkRanPrecondition.testSecondMigrateIsANoOpAndTheAppliedProjectionSeesMarkedRan`、`testMarkedRanSkipsChecksumComparison`、`testRollbackSelectionRejectsMarkedRan`；`TestPreconditionsEndToEnd.testMarkRanCellSkipsAndIsAppliedThenTheSecondCommandIsANoOp`。）
- [x] 未知类型：XML 解析期断言平台 XDSL/XDef 精确错误码；程序化运行期断言 `ERR_DB_MIGRATION_UNKNOWN_PRECONDITION_TYPE` 且零账本写；没有 `strict=false` 或 legacy 放宽。
      （XML：`nop.err.xlang.xdsl.undefined-child-node`（`TestPreconditionsEndToEnd.testUnknownXmlElementUsesThePlatformCodeAndWritesNothing`、`TestPreconditionModelV2.testUnknownElementIsRejected`）；运行期：`nop.err.db-migration.unknown-precondition-type` 且零账本写；legacy 不放宽：`TestPreconditionModelV2.testLegacyModeDoesNotRelaxUnknownPreconditionType`。）
- [x] 重复 id 断言平台错误码 `nop.err.commons.list-not-allow-duplicate-key`；未知属性进入 ext props 且不被消费。
      （实测更正：XML list body 的同容器重复 id 实际抛 `nop.err.xlang.xdsl.multiple-node-has-same-unique-attr-value`（Phase 1 item 已记录；D11 裁定接受平台底层错误码，不做 raw XNode 预检改写），跨容器为迁移错误码：`TestPreconditionModelV2.testDuplicateIdInSameContainerUsesPlatformErrorCode` / `testDuplicateIdAcrossContainersIsRejected`；`testUnknownAttributesLandInExtProps`。）
- [x] checksum 金样：既有含前置条件的 fixture 在模型/xdef 改动前后 V2 checksum 相等。
      （`TestPreconditionModelV2.testChecksumGoldenSampleUnchanged`，金样 `230fe0b370d59cd1329bd7ee9e05a80f54d1ebbd7ee97002b3b61c685976bc5c`。）
- [x] `HALT` 状态矩阵（`PENDING` attempt=0、`PENDING` attempt>0、repeatable `SUCCEEDED`、`RUNNING` 续跑）逐行有测试；`MARKED_RAN` 不计入 `getExecutedCount()`。
      （矩阵四行：`TestPreconditionOnFail.testHaltLeavesTheSeedRowPendingWithoutAttemptOrChangeRows`（PENDING/0）、`TestMarkRanPrecondition.testHaltKeepsPendingWithAllocatedAttempt`（PENDING/>0）、`TestPreconditionOnFail.testHaltOnRepeatableRerunKeepsThePriorSucceededRow`（repeatable SUCCEEDED 不覆盖）、`TestMarkRanPrecondition.testHaltOnRunningResumeMarksDirty`（RUNNING→DIRTY）；计数：`TestMarkRanPrecondition.testMarkRanWritesMarkedRanAndExecutesNoChange`。）
- [x] 嵌套 `and/or/not` + `expect` 至少三层组合有真值表。
      （`TestPreconditionsEndToEnd.testThreeLevelAndOrNotExpectTruthTableFromFile`；另有 Phase 2 的程序化 `TestPreconditionEvaluation.testThreeLevelAndOrNotTruthTable`。）
- [x] **端到端验证**：一条完整 H2 迁移序列覆盖「嵌套条件满足执行 / HALT / CONTINUE / WARN / MARK_RAN / 第二次 no-op」，从文件入口到最终账本与表状态。
      （`TestPreconditionsEndToEnd.testOneMigrationSequenceCoversAllFourActionsAndThenRunsToCompletion`（V1 CONTINUE、V2 WARN、V3 MARK_RAN、V4 HALT → 修复 → V4 执行 → 第三次 no-op）+ 四个 onFail 矩阵测试 + truth-table 命令级测试。）
- [x] **接线验证**：`MigrationEngine` 在真实 migrate 路径调用前置条件求值器；没有测试绕过入口直接调用 checker 来冒充接线。
      （`TestPreconditionOnFail.testEngineEvaluatesTheTreeOncePerAttempt` 的探针计数；`testSourceHasOneNormalEvaluationAndNoSilentSkip` 断言正常路径只有一个 `checkPreconditions` 调用点；Phase 5 的端到端测试全部经 `engine.migrate`。）
- [x] **无静默跳过**：源码扫描/架构测试证明没有未注册 checker 的 `continue`、没有空 checker、没有吞异常；每个不可用路径有错误码。
      （`TestPreconditionNoSilentSkip` 的源码扫描 + 四个类型化失败行为测试；`TestPreconditionOnFail.testSourceHasOneNormalEvaluationAndNoSilentSkip`。）
- [x] owner-doc：`02-migration-model.md` §八、`01-architecture-baseline.md` §6.2、`04-execution-recovery-and-operations.md` §7.2 与 live 语义一致；`docs-for-ai/` owner doc 明确归 WI21。
      （已核对：`02-migration-model.md` §八（模型/求值/叶子/诊断/`customCondition` 绑定面）、`01-architecture-baseline.md` §6.2 与 `:202` 状态边标签、`04-execution-recovery-and-operations.md` §7.2/§7.6 与 live 语义一致；`docs-for-ai/` 的 db-migration owner doc 明确归 WI21。）
- [x] `ai-dev/logs/` 收口条目已写入（或由 coordinator 串行写入并记录待写内容）。
      （本执行者按 lead 指令不写共享面。待写内容：WI12 Phase 5 完成；新增 `TestPreconditionsEndToEnd` / `TestPreconditionNoSilentSkip`（共 16 tests）与 4 组 fixture（`onfail-matrix` 4 格、`e2e-sequence` 4 文件、`truth-table`、`unknown-type`）；Maven 回退 1139 tests / 0 failures / 0 errors / 0 skipped；三脚本 0/0/0；roadmap 三出口映射见 plan；Phase 5 唯一剩余项是 lead 发起的独立 closure audit。）
- [x] 独立 closure audit 记录在 `## Closure`，且 `check-plan-checklist.mjs --strict` 退出码为 0。
      （由 lead 发起并收口，`wi12-closure-auditor` 执行；本执行者不请求、不自审。收口后 `check-plan-checklist.mjs ai-dev/plans/2674-wi12-preconditions-v2.md --strict` 退出码 0、0 未勾选项。）

#### WI12 roadmap 三出口 → 证据

> roadmap WI12 出口（`ai-dev/backlog/nop-db-migration-v2-roadmap.md:299`）逐条映射到命名测试。`validate` 尚未交付（WI13），因此第二条用 applied-state 投影证据，不用不存在的命令。

| roadmap 出口 | 证据（命名测试） |
|---|---|
| 每种 `onFail` 有行为测试 | `HALT`：`TestPreconditionOnFail.testHaltStopsCommandEvenWhenFailFastAndFailOnErrorAreFalse`、`testHaltLeavesTheSeedRowPendingWithoutAttemptOrChangeRows`、`testHaltOnRepeatableRerunKeepsThePriorSucceededRow`、`TestMarkRanPrecondition.testHaltKeepsPendingWithAllocatedAttempt`、`testHaltOnRunningResumeMarksDirty`、`TestPreconditionsEndToEnd.testHaltCellStopsTheCommandAndStaysPendingRetryable`；`CONTINUE`：`TestPreconditionOnFail.testContinueExecutesAndRecordsInfoDiagnostic`、`TestPreconditionsEndToEnd.testContinueCellExecutesAndRecordsAnInfoDiagnostic`；`WARN`：`TestPreconditionOnFail.testWarnExecutesAndIsDistinguishedBySeverity`、`TestPreconditionsEndToEnd.testWarnCellExecutesAndRecordsAWarnDiagnostic`；`MARK_RAN`：`TestMarkRanPrecondition.testMarkRanWritesMarkedRanAndExecutesNoChange`、`testFileDrivenMarkRanThenFollowingMigration`、`TestPreconditionsEndToEnd.testMarkRanCellSkipsAndIsAppliedThenTheSecondCommandIsANoOp` |
| `MARK_RAN` 之后不执行且 `validate` 视为已运行 | `TestPreconditionsEndToEnd.testMarkRanCellSkipsAndIsAppliedThenTheSecondCommandIsANoOp`（`MigrationCommandSession.isApplied` / `getHistoryState`，与未来 `validate` 同一谓词）、`TestMarkRanPrecondition.testSecondMigrateIsANoOpAndTheAppliedProjectionSeesMarkedRan`、`testMarkedRanSkipsChecksumComparison`。WI13 必须把该投影暴露为 `validate` 输出 |
| 未知类型有错误码 | 运行期：`TestPreconditionOnFail.testUnknownCheckerIsRejectedBeforeTheSeedRow`、`TestPreconditionsEndToEnd.testUnknownProgrammaticTypeFailsBeforeTheSeedRowWithZeroLedgerWrite`、`TestPreconditionNoSilentSkip.testUnregisteredCheckerIsATypedErrorNeverASkip` / `testUnknownModelClassIsATypedError`（`nop.err.db-migration.unknown-precondition-type`）；XML 解析期：`TestPreconditionsEndToEnd.testUnknownXmlElementUsesThePlatformCodeAndWritesNothing`（`nop.err.xlang.xdsl.undefined-child-node`）、`TestPreconditionModelV2.testUnknownElementIsRejected` / `testLegacyModeDoesNotRelaxUnknownPreconditionType` |

## Recorded Deviations

> 记录 Phase 4 的已落地偏差与本 WI 引入的行为变化登记（2026-12-23）。每条写明当前证据、影响、口径与归属；偏差不是 follow-up。

### 1. `existsTable` 的大小写口径（Phase 4）

- 事实：`tableExists` / `columnExists` / `foreignKeyExists` / `indexExists` 改走 `IJdbcTemplate.exists*`（平台 probe）。平台 probe 对未加引号的标识符使用方言大小写（H2 `tableNameCase=upper`）；旧的手写 `INFORMATION_SCHEMA` 查询按声明字符串精确比较。
- 影响：未加引号的小写声明现在能匹配数据库按方言折叠后的名字（与 changeset 建表时的实际解析一致）；带引号的混合大小写名字必须按引号声明，见 `TestPreconditionCheckers.testTableExistsMatchesQuotedLowerCaseStoredName`。
- 口径：与平台 probe 对齐，不是迁移文件契约漂移（`tableName` 仍原样来自迁移文件，由平台 probe 解释）。残余风险（真库方言差异）归 WI17 矩阵；用户文档说明归 WI21。
- Successor Required: `no`

### 2. `eqlCheck` 的 AST 级语句种类检测（Phase 4）

- 事实：除了 `EqlSupport.requireSingleSelect` 的文本级校验，`EqlCheckChecker.preflightEqlCheck` 还在 `prepareUnit` 用 ORM 编译后的 `ICompiledSql.getStatementKind()` 断言 `SELECT`；checker 的 `check` 仍重复文本级校验。
- 影响：DML/DDL/多语句在文本层先被拒绝；AST 检测是编译期的第二道门，只在有 ORM 时执行（无 ORM 先得到 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`）。
- 口径：增强而非漂移；WI18 共享同一 EQL seam。
- Successor Required: `no`

### 3. Phase 4 新增的 2 个错误码

- `ERR_DB_MIGRATION_PRECONDITION_HISTORY_UNAVAILABLE`（`nop.err.db-migration.precondition-history-unavailable`）：`changeSetApplied` 没有命令 history 视图时类型化失败，绝不回答 false。
- `ERR_DB_MIGRATION_PRECONDITION_QUERY_FAILED`（`nop.err.db-migration.precondition-query-failed`）：`tableIsEmpty` / `rowCount` 的计数查询失败（含表不存在、零行结果）时类型化失败，绝不返回计数 0。
- 口径：D11 只列了 3 个迁移错误码；这 2 个是 Phase 4 为「不可用 → 类型化失败」新增的，参数一致性由 `TestDbMigrationErrors` 覆盖。不是契约漂移。
- Successor Required: `no`

### 4. `tableNameCase` 归一的入口行为登记

- 事实：本 WI 没有修改 `tableNameCase` 本身（`IDialect.normalizeTableName` / `DialectImpl` 不在改动集内）。行为差异来自 changeset 入口与前置条件入口的口径不同：`<changeset>` 的 DDL 渲染走 `IDialect.escapeSQLName`（不做 `tableNameCase` 折叠，数据库再按自身规则折叠未加引号的名字）；前置条件侧，计数叶子（`tableIsEmpty` / `rowCount`）用 `IDialect.normalizeTableName` 拼 `SELECT COUNT(*)`，存在性叶子经 `IJdbcTemplate.exists*`（平台 probe），账本表名一直经 `normalizeTableName`。
- 影响：对未加引号的表名，前置条件探测与数据库对 changeset 建表的实际解析一致（H2 折叠为大写）；对带引号的混合大小写名，前置条件必须同样带引号声明（`TestPreconditionCheckers.testTableExistsMatchesQuotedLowerCaseStoredName`）。`PreconditionTableCounts` 的严格标识符正则会拒绝带引号的名字，因此计数叶子只支持普通标识符（`TestPreconditionLeaves.testCountLeavesRejectNonIdentifierNames`）。
- 裁定：不属 contract drift（迁移文件语法/语义不变，只是探测口径与平台 probe 对齐）；无需 successor。残余风险（真库大小写行为）归 WI17，用户文档归 WI21。
- Successor Required: `no`

## Risks And Rollback

| 风险 | 影响 | 缓解 |
|---|---|---|
| xdef 公共契约变更破坏既有迁移文件 | 生产迁移无法解析 | 只做增量；旧 fixture strict 解析测试；legacy 档不放宽未知类型；xdef 与 `_gen` 同一提交 |
| 嵌套 xdef 递归不被解析器支持 | Phase 1 无法落地 | 先用契约测试钉住（平台先例 `xt.xdef:37-87`）；若失败，回到 lead 重新裁定模型形状（D1 备选），不静默降级为固定层数 |
| `onFail` 语义歧义 | 不同实现/测试各有解释 | D2 单一求值器 + 全真值表 + 严重度全序写入 owner doc |
| `MARK_RAN` 被误当成功 | 用户以为迁移已执行 | 独立状态 `MARKED_RAN`、绝不写 `SUCCEEDED`/change 行；`rollback` 拒绝；测试钉住 |
| `MARKED_RAN` 参与 checksum | 从未执行的迁移阻塞命令 | D4 明确跳过 checksum；专项测试 |
| 前置条件前移导致漏检/重复 | 迁移在不该跑时跑了 | D12 单一入口 + 续跑 fail-closed + 架构测试/探针 |
| `eqlCheck` 退回裸 SQL 或吞 ORM 缺失 | 方言/安全边界被绕过 | D6：只经 ORM；无 ORM 精确错误码；记录型 JDBC 断言 |
| `HALT` 从「受 failOnError 控制」改为命令级停止 | 调用方行为变化 | D3 已由 lead 裁定；把 `testFailedPreconditionBlocksMigration` 的翻转记录为偏差；design 02 §八 / 01 §6.2 同步；`MigrationResult` 语义有测试 |
| `validate` 尚未存在 | 出口「视为已运行」无法用命令验证 | D14 已裁定：用引擎 applied-state 投影（同一谓词）证明；WI13 必须暴露为 `validate` 输出，不拿不存在的命令当证据 |
| H2 证据被当成真库结论 | 过度声称 | 明确只 H2；`eqlCheck` / `dbms` 真库矩阵归 WI17 |

Rollback：按 Phase 提交，可逐 Phase `git revert`。xdef、`_gen` 与模型枚举必须同一次提交一起回退；禁止手改 `_gen`。既有 v2-contract fixture 的兼容是增量变更，回退后仍可解析该 fixture（其他旧资产由 WI21 逐条追踪）。测试数据库是 H2 内存库。

## Closure Gates

> **关闭条件**：本 section 全部条目与每个 Phase 的 Exit Criteria 全部 `[x]` 后，才能把 `Plan Status` 改为 `completed`。closure 流程见 `00-plan-authoring-and-execution-guide.md`。

- [x] 所有 in-scope confirmed live defects 已修复：未知 checker 静默跳过、`INFORMATION_SCHEMA` 手写查询、模型类型不匹配返回 false、空 `customCondition` 返回 true、前置失败两种终态。
- [x] 所有 in-scope confirmed contract drifts 已收敛：设计 02 §八 的模型/求值/叶子语义、设计 01 §6.2 的 `PENDING → MARKED_RAN`、设计 04 §7.2 的 info 状态。
- [x] 行为/契约结果已达成：D1–D14 的决策均有测试或 owner-doc 证据。
- [x] 必要 focused verification 已完成：嵌套真值表、四值行为、`MARK_RAN` 账本、各叶子、`eqlCheck` ORM/无 ORM、端到端。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响的 owner docs 已同步到 live baseline，或逐项写明 `No owner-doc update required`。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成并记录证据。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）前置条件从解析 → 求值 → 动作 → 执行/跳过 → 账本的调用链在运行时连通，（b）无空方法体/静默跳过/no-op 作为正常实现，（c）未知类型/不支持路径是类型化错误而不是空动作。
- [x] `~/nop-ib/bin/ib-run check --paths <changed files> --json` 通过（或记录原因后用 Maven 回退）。
- [x] `~/nop-ib/bin/ib-run test -pl :nop-db-migration` 通过（或记录原因后用 Maven 回退），测试数不低于 WI11 的 1007 基线。
- [x] Checkstyle / 零裸 JDBC 源码扫描 / 包边界测试通过。
- [x] 文档链接：`node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0，或记录基线并用 JSON 输出按本计划文件过滤证明增量为 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2674-wi12-preconditions-v2.md --strict` 退出码 0。

## Deferred But Adjudicated

### `validate` / `info` 的 `MARKED_RAN` 展示、`baseline` / `fake` / `rollback --fake`

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 交付 `MARKED_RAN` 状态、applied 判定、checksum 例外与回滚拒绝；命令面与展示归 WI13。WI12 的出口以共享判定路径的测试为证据，并在 Phase 5 记录 WI13 验收边界。
- Successor Required: `yes`
- Successor Path: WI13 执行计划

### 真库上的 `eqlCheck` / `dbms` / 元数据叶子矩阵

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: H2 只能证明语义与接线；真库方言行为归 WI17，且本 WI 明确标注 `[未实测]`。
- Successor Required: `yes`
- Successor Path: WI17 执行计划

### `eqlCheck` 的标量布尔模式与运行时参数

- Classification: `optimization candidate`
- Why Not Blocking Closure: 存在性语义已覆盖「只读检查」的核心用法；标量解释需要类型强制矩阵，参数绑定属于 WI18 的数据面设计。
- Successor Required: `no`

### `WARN` 的指标/事件字段

- Classification: `watch-only residual`
- Why Not Blocking Closure: 事件 SPI 与指标名归 WI20；本 WI 的结果诊断已可测试、可运维。
- Successor Required: `no`

## Non-Blocking Follow-ups

- `docs-for-ai/` 的 db-migration owner doc：WI21。
- `plan` / `info` / JSON 中的前置条件输出：WI14 / WI13。
- `WARN` 的指标与事件：WI20。
- 真库方言矩阵：WI17。
- `nop-kernel/nop-xdefs/.../examples/V1.0.1__add_user_fields.migration.xml` 是旧的扁平示例（无 `id`），当前未被测试解析；若它被当作规范示例使用，应在 WI21 文档迁移中更新，不在本 WI 扩大范围。
- `MARKED_RAN → PENDING` 与 `rollback --fake`：WI13。

## Closure

Status Note: WI12 已收口。Phase 1–5 均为 completed；独立 closure audit（`wi12-closure-auditor`，未参与本计划执行）裁决 **APPROVED-with-corrections**、**0 个代码缺陷**，corrections 仅为收口文书（本段证据与 checklist 勾选），已在本次收口中完成。全模块 1139 tests / 0 failures / 0 errors / 0 skipped（Maven 回退），三脚本 0/0/0。

Completed: 2026-12-23

Closure Audit Evidence:

- Reviewer / Agent: `wi12-closure-auditor`（独立子 agent，未参与本计划执行；不同 task_id）
- Audit Session: subagent `wi12-closure-auditor`
- Evidence:
  - 裁决：**APPROVED-with-corrections**，**0 个代码缺陷**；corrections 仅为收口文书（Closure 证据与 checklist 勾选），已在本文件完成。
  - Exit Criteria：**72 条中 71 条已有执行证据并勾选**，第 72 条为独立 closure audit 记录项（本段）；逐 Phase：Phase 1 = 12/12、Phase 2 = 18/18、Phase 3 = 13/13、Phase 4 = 15/15、Phase 5 = 14/14。
  - Closure Gates：**14 条全部通过**；审计时 12 条 PASS（缺陷修复、契约收敛、D1–D14 证据、focused verification、无静默降级、owner docs、`ib-run check`、`ib-run test`、Checkstyle/零裸 JDBC/包边界、文档链接、hollow 扫描），另 2 条为审计/checklist 项（独立 closure audit、`check-plan-checklist --strict`），现由本段与本次勾选满足。
  - 全模块测试：**1139 tests / 0 failures / 0 errors / 0 skipped**（Maven 回退；`nop-persistence/nop-db-migration/target/surefire-reports` 聚合），不低于 WI11 的 1007 基线。nop-ib 快路径的 9 个失败仅为两进程测试（`TestCrashRecoveryTwoProcess` 7、`TestMigrationLockTwoProcess` 2）的 `surefire.test.class.path` 环境限制（已知，非代码缺陷）。
  - 8 个关键测试类全绿：`TestPreconditionModelV2` 32、`TestPreconditionEvaluation` 17、`TestPreconditionOnFail` 14、`TestMarkRanPrecondition` 14、`TestPreconditionLeaves` 18、`TestEqlCheckPrecondition` 7、`TestPreconditionsEndToEnd` 9、`TestPreconditionNoSilentSkip` 7（0 failures / 0 errors / 0 skipped）。
  - 锚点抽查：**12 项 PASS**（`LedgerStates.isApplied`、rollback 拒绝 `MARKED_RAN`、`MigrationRecord.isSuccess`、`MigrationResult.getExecutedCount`、`LedgerStateMachine` 的 `PENDING → MARKED_RAN`、`TestMigrationLedgerStateMachine` 的 `MARKED_RAN` 断言、ORM 缺失错误码、`IJdbcTemplate.existsView/existsSequence`、`MigrationContext` 的 ORM seam、xdef `eqlCheck` 叶子、设计 02 §八、`TestPreconditionNoSilentSkip` 源码扫描）。
  - **Anti-Hollow：PASS**。端到端测试经 `engine.migrate` 覆盖解析 → 求值 → 动作 → 执行/跳过 → 账本；无空方法体/静默跳过/no-op 作为正常实现；未知类型与不支持路径均为类型化错误。`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0（0 findings）。
  - **Deferred 诚实性：PASS**。`Deferred But Adjudicated` 只有 out-of-scope improvement / optimization candidate / watch-only residual，且每项带 `Why Not Blocking Closure` 与 `Successor Required`；无 in-scope live defect、contract drift、owner-doc drift 或硬门禁失败被降级到 non-blocking 区域。
  - 三脚本：`check-doc-links.mjs --strict` **退出码 0**（0 errors；6 warnings 均在非本计划的 `2670-wi2-wire-codec-roundtrip.md`）；`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` **退出码 0**；`check-plan-checklist.mjs ai-dev/plans/2674-wi12-preconditions-v2.md --strict` 收口后 **退出码 0（0 未勾选项）**。

Follow-up:

- 无剩余 plan-owned work。`## Non-Blocking Follow-ups` 与 `## Deferred But Adjudicated` 的条目均已归属 successor（WI13 / WI14 / WI17 / WI20 / WI21）。
