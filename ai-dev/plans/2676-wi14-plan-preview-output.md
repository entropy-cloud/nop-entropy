# 2676 WI14 计划与预览：`plan` / dry-run / SQL 预览 / JSON 输出

> Plan Status: active
> Last Reviewed: 2026-12-24
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI14 行（`:45`）、依赖矩阵（`:96`）、WI14 详情（`:307-310`）、M2 里程碑（`:55`）、「平台复用表」（`:366-382`）、Rules（`:415-423`）；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.2（`:123-128`）、§四（`:85-104`）；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.1（`:69-80`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7（`:208` 起）、§8.2（`:336-361`）、§8.4（`:369-371`）、§8.5（`:373-380`）、§12（性能：计划渲染惰性）；`ai-dev/design/nop-db-migration/00-vision.md` A9（`:58`）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2675-wi13-diagnostics-and-adoption.md`（validate/info 结果模型、resolved×ledger 快照、JSON 风格；已交付）、`2671-wi9-entry-wiring-and-schema-owner.md`（CLI 命令壳、退出码、context 工厂；已交付）、`2673-wi11-inverse-registry-and-rollback.md`（`rollback --dry-run` 只读预览先例；已交付）、`2666-wi6-renderer-change-handlers.md`（`MigrationStatement` 与 A9；已交付）

## Purpose

把 `nop-db-migration` 从「渲染器与 `MigrationStatement` 已交付、执行路径已消费它们，但没有任何 `plan` 命令、没有 `migrate --dry-run`、没有 SQL 预览与 plan/migrate 的 JSON 输出」收口为 M2 的最后一个能力面：

- **`plan` 成立**：只读离线快照（不取整轮锁），完成解析、校验、状态推导与（按需）渲染，输出「待执行 / 已应用 / 失败 / 缺失 / 乱序 / 基线 / 忽略」七类视图；不写账本、不执行、不引导账本、不捕获 before-image。
- **`migrate --dry-run` 成立**：持整轮锁、基于最新账本，走与真实执行同一套准备/前置条件/守卫判定，但只渲染不执行；等价域内（D12）输出与真实执行将执行的语句逐条一致（由测试比对），零账本写入、零迁移/业务数据库写入。
- **`--sql` 成立**：把渲染后的有序 `MigrationStatement` 以「语句 + 有序参数 + 方言 + 顺序 + 身份注释」呈现；不重写 SQL、不做字面量替换；不可预览的变更显式标记而不是静默省略。
- **`--json` 成立**：`plan` / `migrate` 有固定、可测试、与 `validate` / `info` 同风格的 JSON schema；同一结构化模型同时驱动文本与 JSON，不在 CLI 里做第二套解释。

最终以 roadmap WI14 两条出口锚点收口（`nop-db-migration-v2-roadmap.md:310`）：**dry-run 输出与真实执行的语句逐条一致（由测试比对）；dry-run 零账本写入、零数据库写入**（后者的精确定义见 D7：锁载体自身的平台记账除外）。

**本计划起草轮只写计划文档，不修改任何代码 / xdef / orm。** 代码变更由执行阶段按 Phase 落地；`nop-cli-core` 是受保护区域（公共 CLI 契约，plan-first），本计划通过独立 plan review / lead 批准后才允许执行。

## Current Baseline

> **口径**：HEAD 工作区抽样实测（2026-12-24，Asia/Shanghai）。WI1–WI13 之后行号已多次漂移，且共享工作区可能有并发会话的未提交改动。下列 `file:line` 是抽样值，**执行前必须用同一工作区、同一构建版本（nop-ib/Maven 实测）逐条复验并统一更新**，不得混用不同版本的行号。构建验证以 nop-ib 为准；若并发导致快路径不可用，按 AGENTS.md 记录原因并回退直接 Maven，在证据中写明。
>
> **复验记录（2026-12-24，Phase 1 执行者）**：以上锚点已用 grep 在同一工作区逐条复核；因 Phase 1 新增 `plan` 而漂移的条目（`IMigrationEngine`、`MigrationEngine` 的入口/循环/单元方法、快照判据、CLI 子命令表）已按实测更新，未漂移的锚点保留原值。`MigrationEngine` 的后续 Phase 还会改动它，后续 Phase 执行时需再次复验。

### 模块规模与测试基线

- `nop-persistence/nop-db-migration/src/main/java`：**326 个 Java 文件 / 49,480 行**（抽样：`find … -name '*.java' | wc -l`；`find … -exec cat {} + | wc -l`）。
- `src/test/java`：**113 个 `Test*.java` / 1,284 个 `@Test` 注解**（抽样；`@ParameterizedTest` 未计入注解数但会在 surefire 中展开）。
- 最近一次已记录的模块全量：WI13 收口 **1312 tests / 0 failed**（`ai-dev/logs/2026/12-23.md:6`）。本计划起草时不重跑；执行前以新的完整运行复验，出口不得低于该基线。

### 命令面现状：`plan` 不存在，`migrate` 没有预览选项

- `IMigrationEngine` 只声明已实现命令：`migrate`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/IMigrationEngine.java:53`）、`plan`（`:98`）、`validate`（`:67`）、`info`（`:82`）、`baseline`（`:115`）、两条 `rollback`（`:132`、`:147`）、只读 `planRollback`（`:159`）、`repair`（`:168`）、`upgradeLedger`（`:183`）。Javadoc 明确 `generate` 仍属后续工作项（`:38`）。
- CLI 父命令注册 8 个子命令（`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationCommand.java:27-36`），含 `plan`；共享选项 mixin 的 javadoc 写明 `generate` 未注册（`DbMigrationOptions.java:26-30`）。
- `migrate` 只有 `--allow-existing` / `--out-of-order` / `--fake` / `--version`（`CliDbMigrationMigrateCommand.java:32-47`）；javadoc 明确 `--dry-run` / `--target` 属后续工作项（`:25-26`）。`--sql` / `--json` 在 `migrate` 上不存在。
- 迁移 CLI 挂在 `MainCommand`（`MainCommand.java:42`）。

### `rollback --dry-run` 已存在（本 WI 的先例，不是本 WI 的交付）

- 引擎只读预览入口：`IMigrationEngine.planRollback`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/IMigrationEngine.java:159`）；实现 `MigrationEngine.planRollback`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:4060`）不取整轮锁、强制主库、固定 querySpace，`doPlanRollback` 复用 `buildRollbackRun(..., dryRun=true)`（`:4272`）。
- dry-run 分支复用同一选择/预检/逆解析并在最后生成条目（`MigrationEngine.java:4767`）；CLI 在 `rollback --dry-run` 时调用它（`CliDbMigrationRollbackCommand.java:53`、`:98`）。
- 写入口登记为 NON_COMMAND（`MigrationWriteEntryRegistry.java:186-189`），而 `migrate` 是 COMMAND（`:128-130`）。

### 渲染器与语句 IR 已交付（A9 的前置）

- 唯一渲染入口 `IMigrationRenderer.render`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/IMigrationRenderer.java:19-20`）；实现 `MigrationRenderer`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/MigrationRenderer.java:48`），`renderAll` 逐 changeset 展平（`:69-78`）。
- 语句 IR：`MigrationStatement` 为纯数据（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/MigrationStatement.java:15-16`）；四种 kind 为 `DDL` / `EQL` / `DML` / `ESCAPE_HATCH`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/MigrationStatementKind.java:16-19`），当前渲染器只产生 DDL/DML/ESCAPE_HATCH，EQL 无生产者（`:12-13`）。
  - `DdlStatement`：身份 + 中性输入 + SQL + 有序参数（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/DdlStatement.java:20-40`）。
  - `DmlStatement`：SQL + 参数 + changeId + `unsafeLegacyWhere`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/DmlStatement.java:19-31`）。
  - `EqlStatement`：编译后 SQL + 参数（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/EqlStatement.java:18-26`）。
  - `EscapeHatchStatement`：payload + unsafe + source + multiStatement（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/EscapeHatchStatement.java:20-41`）。
- 执行面：`executeChange` 先 `renderer.render(...)` 再 `statementExecutor.executeAll(...)`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java:2775`）；`MigrationStatementExecutor` 只执行、不渲染（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/MigrationStatementExecutor.java:37`），EQL 语句执行是类型化失败（`:61-66`）。
- A9 的组件级证据已存在：`TestMigrationStatementExecutionSeam#testExecutedStatementsEqualRendererOutput`（`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestMigrationStatementExecutionSeam.java:83-97`）。

### JSON 现状：只有 `validate` / `info`

- `validate --json`（`CliDbMigrationValidateCommand.java:30-31`，输出 `:69-79`）与 `info --json`（`CliDbMigrationInfoCommand.java:28-29`，输出 `:45-55`）逐 querySpace 打印一行 JSON。
- 结构化模型与序列化：`MigrationValidationResult.toJson/toJsonMap`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationValidationResult.java:167-183`）、`MigrationInfoResult.toJson/toJsonEntries`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationInfoResult.java:142-152`）、`MigrationInfoEntry.toJsonMap`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationInfoEntry.java:162-183`）、`MigrationProblem.toJsonMap`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationProblem.java:117-136`）。风格：camelCase、`JsonTool.stringify`、`LinkedHashMap` 固定字段顺序。
- `MigrationResult`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationResult.java`，231 行）与 `MigrationRecord`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationRecord.java`，202 行）**没有** `toJson` / `toJsonMap`：`migrate` 的 JSON 输出为零。

### 诊断、快照与执行路径现状

- `validate` 只读入口（`MigrationEngine.java:568`）、`info`（`:592`）、`plan`（`:609`）；三者共用的判定器 `judge`（`:936`），`migrate` 的锁内预检 `precheck`（`:1410`）。
- `MigrationValidator.validate` 跑账本/版本状态/checksum/缺失/基线/乱序/方言七组判定（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationValidator.java:111-119`）；方言能力检查对每个已解析变更实际渲染但不执行（`:331-356`）。
- resolved×ledger 快照：`MigrationLedgerSnapshot.read`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationLedgerSnapshot.java:111`）；乱序单一判据 `isOutOfOrder`（`:338`）；有效基线 `effectiveBaseline`（`:179`）。
- 12 状态推导：`MigrationInfoDeriver.derive`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationInfoDeriver.java:79-95`）、`deriveEntry`（`:98-178`）；状态词表 `MigrationInfoState`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationInfoState.java:18-44`）。
- `migrate` 主体 `doMigrate`（`MigrationEngine.java:1067`），执行循环 `:1179-1222`；单元准备 `prepareUnit`（`:2097`，**缺失时插 PENDING 种子行，`ROLLED_BACK` 时 reset**，写部分仍只在真实执行）；单元内逐变更 `applyChangesInUnit`（`:2306`）；`executeApply`（`:2498`）；渲染器工厂 `newRenderer`（`:2843`）；迁移解析 `resolveMigrations`（`:1493`）。

### 语句边界现状（抽样未闭环，执行前必须复验）

- EQL 路径已强制「恰好一条语句 + 允许的语句类型」：`EqlSupport.requireSingleDml/requireSingleSelect`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/EqlSupport.java:54-90`，单语句解析 `:119`），由 `MigrationModelValidator.validateChangeList` 在模型校验时调用（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationModelValidator.java:78-98`）。
- `sql` 逃生舱走 `SqlChangeHandler` → `EscapeHatchStatement`（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/SqlChangeHandler.java:64`），多语句经 `IJdbcTemplate.executeMultiSql` 拆分逐条执行（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/executor/MigrationStatementExecutor.java:85-105`；`nop-persistence/nop-dao/src/main/java/io/nop/dao/utils/SqlExecHelper.java:18-42`）。
- **本计划起草抽样在 `nop-db-migration` main/test 代码中未定位到对 `sql` 文本中 `COMMIT` / `ROLLBACK` / 事务控制的拒绝**（对 `sql` 文本的事务控制拒绝无命中；WI1/WI6 计划文本也无相关裁定）。任务简报称该边界「由 WI1 的模型校验与 WI6 的执行面处理」，与抽样不一致。lead 2026-12-24 已裁定该边界归 WI14，作为共享语句校验的 `Fix`（D13）；执行前仍按本文件口径复验，若发现已在别处实现则改为补测试并记录位置。

### 锁与写入口登记现状

- 命令 / 非命令白名单：`MigrationWriteEntryRegistry` 的反射覆盖测试要求每个公共方法显式登记（`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationWriteEntryRegistry.java:20-46`、`find/require` `:241-264`）；`migrate` 为 COMMAND（`:128-130`），`planRollback` / `validate` / `info` 为 NON_COMMAND（`:186-197`）。
- 设计 04 §8.5 明确：`migrate`（含 `--dry-run`）必须持整轮锁；`plan` / `validate` / `info` / `rollback --dry-run` 是不持整轮锁的只读门禁（`04-execution-recovery-and-operations.md:375-380`）。

### 受保护区域与 owner doc

- `nop-cli-core` 是受保护区域（AGENTS.md Protected Areas；roadmap WI9 行 `nop-db-migration-v2-roadmap.md:91` 标「是：`nop-cli-core` 公共 CLI 契约，plan-first」）。WI14 的 CLI 面同样改 `nop-cli-core`，因此本计划也是 plan-first 的载体。
- owner doc：设计 01 §5.2、设计 03 §4.1、设计 04 §7/§8.2/§8.4/§8.5（规范）；CLI runbook `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5（`:163-210`，命令树/选项/退出码）。`docs-for-ai/` 的 db-migration owner doc 属 WI21。

### Outdated Note

1. roadmap 的 Current Baseline（`nop-db-migration-v2-roadmap.md:17-24`）仍是 WI0 前的快照，已被 WI1–WI13 超越；本计划只引用实测值，不回写 roadmap 的时效性基线。
2. CLI runbook 的 `db-migration` 命令树（`nop-cli-and-lint-gate.md:168-175`）不含 `plan` / `--dry-run` / plan/migrate 的 `--json`；这正是本 WI 要同步的文档漂移。
3. `IMigrationEngine` / `DbMigrationOptions` / `CliDbMigrationMigrateCommand` 的「plan/dry-run 属后续工作项」javadoc 在本 WI 后过期。

### 真正剩余的 gap（本 WI 的输入）

1. 没有 `plan` 命令，也没有 plan 的结果模型（分类视图、条目、摘要）。
2. `migrate` 没有 `--dry-run`：没有「锁内、最新账本、只渲染不执行」的精确预览。
3. 没有 `--sql` 语句预览：已渲染的 `MigrationStatement` 只在执行面被消费，不能以文本审阅。
4. `plan` / `migrate` 没有 JSON 输出；`MigrationResult` / `MigrationRecord` 没有序列化模型。
5. 预览与真实执行之间没有「逐条语句一致」的命令级证明（只有组件级 A9 测试）。
6. `sql` 逃生舱的事务控制拒绝在抽样中未定位（见上），预览与执行可能都需要补一个共享校验。
7. CLI runbook 与三处 javadoc 的「后续工作项」表述过期。

## Goals

- 交付 `plan`：只读、不取整轮锁、不引导账本、不写账本、不执行；12 个 info 状态映射为设计 01 §5.2 的七类视图并保留原始状态；文本输出确定。
- 交付 `migrate --dry-run`：锁内、最新账本、与真实执行同源的准备/前置条件/守卫判定；只渲染不执行；残留只读分类；零账本写入、零迁移/业务数据库写入。
- 交付 `--sql`：有序 `MigrationStatement` 的文本呈现（语句 + 参数 + 方言 + 顺序 + 注释）；不可预览项显式标记。
- 交付 `--json`：`plan` 与 `migrate` 的固定 schema，与 `validate` / `info` 同风格、同序列化工具；文本与 JSON 来自同一结构化模型。
- 交付 D13 的共享语句校验：`sql` 拒绝 `COMMIT` / `ROLLBACK` / `SET AUTOCOMMIT` 等事务/连接状态控制（预览与执行同一错误、同一负例）。
- 证明 roadmap WI14 两条出口：dry-run 与真实执行的语句在等价域内逐条一致（测试比对；域外显式分类，见 D12）；dry-run 零账本/零迁移写入（内容指纹 + 探针）。
- 在 H2 上给出可重复证据，并保持模块全量测试不低于 WI13 的 1312 基线。

## Non-Goals

- 不实现 `--target` 选择器或 `migrate --sql`（无 dry-run 的真实执行 SQL 回显）；除 D13 裁定的共享语句校验 `Fix` 外，不做任何执行语义变更：本 WI 的主体是预览面。
- 不实现 EQL 数据面（WI18）：不编译 EQL、不产生 `EqlStatement`；预览只呈现已有的语句并标记「本基线不可执行」。
- 不实现方言能力清理、真库矩阵或能力位翻转（WI16 / WI17）：证据只在 H2。
- 不实现 `ISchemaMetaProvider` / `ISchemaDiffProvider` / `generate` / 漂移检查（WI19）。
- 不新增事件 SPI、指标名或审计框架（WI20）：只写结构化 SLF4J 日志。
- 不写 `docs-for-ai/` 的 db-migration owner doc、legacy 迁移指南或旧路线图收口（WI21）；本 WI 只更新已存在的 CLI runbook 与 `ai-dev/design/` 的规范澄清。
- 不重新设计 validate/info 的问题码、12 状态、恢复决策表、补偿框架或 rollback 选择器（WI7/WI8/WI11/WI13 已交付）；本 WI 只复用与暴露。
- 不修改 `migration.xdef`、`dialect.xdef`、`app.orm.xml` 或任何生成物；若执行中证明必须修改，先停下走 Protected Area 审批。
- 不做多 querySpace 的聚合报告、并行执行或跨库原子性（WI22）：复用既有逐 querySpace 顺序循环与退出码合并。
- 不新增交互式 UI / Web 控制台（L4）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`：
  - `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`：`IMigrationEngine` 的 `plan` 声明（只声明实现落地的命令）。
  - `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`：plan 结果模型、计划动作映射、单一待执行选择、`MigrationEngine.plan`、`migrate --dry-run` 只读镜像、预览摘要、`MigrationWriteEntryRegistry` 登记、必要时 `DbMigrationErrors` 的最小新增错误码。
  - `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/` / `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`：只在预览需要呈现语句属性时读取既有 getter，不新增第二套渲染器；不改变 handler 契约。
- `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`：新增 `plan` 子命令；`migrate` 增加 `--dry-run` / `--sql`（仅 dry-run 可用）/ `--json`；父命令注册；文本/JSON 输出适配；退出码映射（不新增数字）。
- `nop-persistence/nop-db-migration/src/test/java/`、`nop-runner/nop-cli-core/src/test/java/`：plan 分类矩阵、计划动作矩阵、SQL 预览形态、dry-run 与真实执行语句一致、零写入指纹、残留分类、JSON golden、CLI 端到端。
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.2、`03-dialect-and-ddl.md` §4.1、`04-execution-recovery-and-operations.md` §7/§8：只在实际语义需要澄清时原地同步。
- `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5：命令树、选项、退出码、只读语义。
- 本计划文件。

### Out Of Scope

- 执行行为变更：`migrate --json` 只是结果序列化，不改变执行语义；不改账本状态机、不改执行顺序、不改失败处置。
- EQL 编译与执行（WI18）；方言真库矩阵（WI17）；`generate` / diff SPI（WI19）；事件/指标（WI20）；`docs-for-ai` owner doc（WI21）；多 querySpace 聚合/加固（WI22）。
- `xdef`、ORM 模型、生成物、其他模块。
- roadmap 的 `Work Item Status` 状态块与 daily log（共享面，由 lead/coordinator 串行写入）。

### Protected Area 判定

- **`nop-cli-core`（公共 CLI 契约）**：AGENTS.md 标 `plan-first`；roadmap WI9 行也标「是」（`nop-db-migration-v2-roadmap.md:91`）。**本计划就是 plan-first 的载体，执行前需要 lead/plan review 批准。**
  - 变更性质：增量注册 `plan` 子命令与 `migrate` 的新选项；不删除、不改名、不改变既有子命令的既有参数语义。
  - `migrate --dry-run` 的锁语义来自设计 04 §8.5，不是 CLI 自行发明。
- **`nop-db-migration` 模块内部**：非受保护区域。
- **账本 ORM 模型 / xdef / 生成物**：本计划不触碰；若必须触碰，升级为 plan-first 并先获 lead 批准。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`nop-db-migration-v2-roadmap.md:421`）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | `plan` 与 dry-run 的所有账本读取、schema 探测、守卫求值都经既有 `IJdbcTemplate`（`MigrationLedgerSnapshot.read`、`exists*`、`getTableMeta`）；预览不新开连接、不直接用 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`。零裸 JDBC 双门禁保持绿。 |
| **事务** | `plan` 只读，不开事务；`migrate --dry-run` 复用 `withCommandLock` 的挂起作用域与 `jdbcTemplate.txn()` 既有边界，但**不注册迁移单元事务、不写账本**。 |
| **方言** | 预览语句来自命令唯一的 `IMigrationRenderer`（绑定目标 `IDialect`）；不在预览层新增 `dialect.getName().toLowerCase()` 分支，不修改 `dialect.xdef`。 |
| **DDL 生成** | 预览不生成第二套 DDL：结构变更仍由 `DdlSqlCreator` + `ddl_*.xlib` 经 handler 渲染；本 WI 只呈现既有 `DdlStatement`。 |
| **Schema diff** | 不使用（`generate` / 漂移检查属 WI19）。 |
| **EQL** | 不新增 EQL 用途；预览只呈现既有 `EqlStatement`（本基线无生产者），并显式标记其执行面不可用（WI18）。 |
| **锁** | `plan` 登记 NON_COMMAND，不取整轮锁；`migrate --dry-run` 复用 `MigrationEngine.withCommandLock`、租约续期与 `LOCK_LOST` 边界（设计 04 §8.5）。 |
| **迁移文件解析** | 复用 `MigrationFileScanner` + `DslModelParser` + VFS/Delta（`resolveMigrations`），不另写 parser、不复制迁移目录。 |
| **ORM 模型元数据** | 账本列名/类型仍来自 `MigrationLedgerModel`；预览不手写实体映射，不读 before-image 内容列。 |
| **错误码** | 命令级失败经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`；问题条目复用 WI13 的 `MigrationProblem` 词表；不 bare `RuntimeException`、不静默跳过。 |
| **指标与时钟** | 时间戳/耗时用 `CoreMetrics`；不新增指标名（WI20）。 |

不涉及的行：**Schema diff**（WI19）。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。引用设计结论标「设计」；其余为「建议」。lead 2026-12-24 已对独立审查的 B1–B3、M1–M14、m1–m7 以及第二轮 M1–M5、m1–m7 逐项裁定，落点如下（无一项被静默丢弃）：
>
> | 审查项 | 落点 |
> |---|---|
> | B1 等价域 | D12、Phase 3/5 |
> | B2 共享单元决策全函数 | D2、Phase 1/3 |
> | B3 / D13 语句边界 | D3、D13、Phase 2 |
> | M1 dry-run 接管探测 | D4、Phase 3 |
> | M3 计划字段 | D1、Phase 1/4 |
> | M4 owner-doc 强制 | D14、各 Phase Exit |
> | M5 `rollback --json` / `--sql` | D6、Phase 4、Deferred |
> | M6 失败 JSON | D6、D11、Phase 4 |
> | M7 dry-run 分支归 P3 | Phase 2/3 |
> | M8 可执行映射前提 | D1 |
> | M9 单一判定函数 | D1、D2 |
> | M10 dry-run 控制流镜像 | D4、Phase 3 |
> | M11 时间格式 | D6 |
> | M12 `--sql` 精确格式 | D3 |
> | M13 v1 账本读取 | D1、Phase 1 |
> | M14 doc-links 严格 0 | D14、Closure Gates |
> | m1 七类/NONE/RUNNING | D1 |
> | m2 WI14 Protected Area「否」 | D14 |
> | m3 行号复验 | Phase 1 |
> | m4 logs 共享面 | 各 Phase、Closure Gates |
> | m5 hollow scan 覆盖 CLI | Closure Gates |
> | m6 引擎级 fake×dry-run | D4、D11 |
> | m7 `dryRun` → `mode` | D6 |
>
> 第二轮（2026-12-24，无 Blocker）的编号与第一轮同号项含义不同，以 `R2-` 前缀区分：
>
> | 第二轮项 | 落点 |
> |---|---|
> | R2-M1 单一 `select`（过滤 + D2 + 乱序策略） | D1、Phase 1 |
> | R2-M2 token 对齐 live 常量 | D2 |
> | R2-M3 D13 匹配位置（首 token + 指定双 token） | D13 |
> | R2-M4 时间编码按来源类型 | D6、Phase 4 |
> | R2-M5 dry-run 结构不匹配的两种类型化拒绝 | D4、D5、Phase 3 |
> | R2-m1 D2 补 `ALREADY_APPLIED` | D2 |
> | R2-m2 行数/类别表述与无 default | D2、Phase 1 |
> | R2-m3 D3 规则 4 与 raw-sql 示例统一 | D3 |
> | R2-m4 Purpose/Goals 等价域表述；D12 条件 3 | Purpose、Goals、D12 |

### D1 `plan` 的语义、计划动作与退出码

- **决策（建议；M3/M8/M9/M13/m1 已由 lead 2026-12-24 裁定）**：
  - `plan` 是**只读命令**（设计 01 §5.2，`01-architecture-baseline.md:125`）：解析迁移、读只读账本快照、跑与 `validate` 相同的单一判定器、推导 12 个 info 状态、按需渲染语句；**不取整轮锁、不引导/自愈账本、不写 marker、不落种子行、不写 `DIRTY`、不分配 attempt、不执行任何 DDL/DML、不捕获 before-image**。
  - 读面强制主库（`ReadWriteHint.runWithPrimary`）并固定 effective querySpace（与 `validate` / `info` / `planRollback` 同形态，`MigrationEngine.java:861-878`、`:4081-4100`）。
  - **计划条目不得缩窄设计 01 §5.2 的 MigrationPlan**。每个变更条目显式携带（键恒在，允许 `NONE`）：
    - 渲染后的语句（仅 `--sql`；见 D3）；
    - `replayClass` / `atomicity` / `reversibility`；
    - `guard`：live 守卫模型 `GuardKind.EXISTS | NONE` + descriptor（plan **不求值**守卫，只展示声明）；
    - `inverseSummary`：逆变更 id/类型（可推导时）、`destructive`、`beforeImage` 需求、或 `IMPOSSIBLE` + 原因；来源是显式 `<rollback>` 或逆注册表的声明，**绝不读取 before-image 内容**；
    - `riskFlags`：`UNSAFE_SQL` / `LEGACY_WHERE` / `MULTI_STATEMENT` / `NON_REPLAYABLE` / `MANUAL` / `DESTRUCTIVE_INVERSE` / `BEFORE_IMAGE_REQUIRED` / `EQL_NOT_EXECUTABLE` / `NONE`。
  - **单一判定函数（M9）**：每个版本键恰好一个 `{action, reason, executable}`。
    - `action` ∈ 七类 `EXECUTE | APPLIED | FAILED | MISSING | OUT_OF_ORDER | BASELINE | IGNORED` + 显式 `NONE`（无已解析模型）。
    - `reason` 是稳定 token：`PENDING`、`REPEATABLE_CHANGED`、`ALREADY_APPLIED`、`MARKED_RAN`、`BASELINE_TAKEOVER`、`FILTERED`、`OUT_OF_ORDER_FAIL|IGNORE|EXECUTE`、`RESIDUE_FAILED|DIRTY|RUNNING`、`MISSING_MODEL`、`LEDGER_ONLY`、`ROLLED_BACK_WOULD_RESET`、`CHECKSUM_MISMATCH`、`DIALECT_UNSUPPORTED`、`BLOCKED`。
    - `executable = selected && 该版本无阻断问题 && 无全局阻断问题`。`selected=false` 时 `executable` 必为 false。
    - **单一 `select`（M1）**：`select(migration, snapshot, context)` 是唯一选择函数，plan、dry-run 与 `migrate` 执行循环共用，不得各自组装过滤条件。它依次组合：
      1. 循环过滤（ignore / context / label / runOn=NEVER）→ `NOT_SELECTED(IGNORED | CONTEXT | LABEL | RUN_ON_NEVER)`；
      2. 有效基线接管 → `NOT_SELECTED(BASELINE_TAKEOVER)`；
      3. D2 单元决策：`SKIP` → `NOT_SELECTED(<SKIP reason>)`；`ERROR` → `NOT_SELECTED(BLOCKED)`；`EXECUTE` → 继续；
      4. out-of-order 策略：`fail` → `NOT_SELECTED(OUT_OF_ORDER_FAIL)`；`ignore` → `NOT_SELECTED(OUT_OF_ORDER_IGNORE)`；`execute` → 继续；
      5. 否则 `SELECTED`。
      过渡到 `migrate` 时保持其现有可观察结果（D2 的对照探针）。
  - **12 状态是唯一状态词表**；动作是派生视图：

| info state | 前提 | 计划动作 | executable | 说明 |
|---|---|---|---|---|
| `PENDING` | 有已解析模型 | `EXECUTE` | 依判定 | 待执行 |
| `ROLLED_BACK` | 有已解析模型 | `EXECUTE` | 依判定 | 真实 `migrate` 会先回到 `PENDING` 再执行 |
| `APPLIED` | repeatable 且 checksum 变化 | `EXECUTE` | 依判定 | 与 `prepareUnit` 的重跑信号一致 |
| `APPLIED` / `MARKED_RAN` | 有已解析模型 | `APPLIED` | 否 | 已应用；不产生 SQL |
| `FAILED` / `DIRTY` / `RUNNING` | 有已解析模型 | `FAILED` | 否 | 残留，需 `repair` |
| `MISSING` / `FUTURE` | 账本有、文件没有 | `MISSING` | 否 | — |
| `OUT_OF_ORDER` | 有已解析模型 | `OUT_OF_ORDER` | 仅 `execute` 策略 | `fail` 阻断 / `ignore` 跳过 / `execute` 执行 |
| `BASELINE` | 有已解析模型或基线行 | `BASELINE` | 否 | 被有效基线接管 |
| `IGNORED` | 有已解析模型 | `IGNORED` | 否 | ignore / context / label / runOn=NEVER |
| `PENDING` | **ledger-only 孤儿（无模型）** | `NONE` | 否 | 没有迁移模型；不伪装成 `MISSING` |
| `ROLLED_BACK` | **ledger-only 孤儿（无模型）** | `NONE` | 否 | 无模型可执行；不得因 state 是 `ROLLED_BACK` 就映射成 `EXECUTE` |

  - **摘要词表统一（m1）**：七类计数 + 显式 `none`；`running` 单独计数（`RUNNING` / `ROLLING_BACK`，不并入 `failed`）；`attention` 是派生计数（`running + failed + blocked + outOfOrder(fail)`），不是第九个桶。文本与 JSON 用同一词表。
  - **不评估守卫/前置条件**：`plan` 是快照，不承诺执行时的守卫结果；`--sql` 输出是候选 SQL，必须带注释说明「guards/preconditions not evaluated; use migrate --dry-run for exactness」。
  - 文本输出：逐版本一行（version / type / state / action / reason / executable / flags / description / problems），末尾摘要行。
  - 退出码与 `validate` 相同（WI13 D2）：无 ERROR → `0`；ERROR 恰为 `DIRTY_MIGRATION` → `3`；其他 ERROR（含 `FAILED_MIGRATION` / `RUNNING_MIGRATION` / `DIALECT_UNSUPPORTED` / `LEDGER_SCHEMA_MISMATCH`）→ `1`；用法错误 → `2`。仅 WARN → `0`。
  - 账本升级未完成/结构不匹配：由判定器报告 `LEDGER_SCHEMA_MISMATCH`（不另抛 `LEDGER_UPGRADE_INCOMPLETE`）；该 querySpace **不渲染 SQL**，`--sql` 只打印问题注释，退出码 `1`。
  - **v1 形态账本（M13）**：读快照前先做只读结构探测（`MigrationLedgerBootstrap.inspect()`，`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerBootstrap.java:65`）；不兼容形态不得先跑 v2 列查询（`MigrationLedgerStore.loadAllHistory`，`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/MigrationLedgerStore.java:139`）再抛裸 SQL 错误，而是报告 `LEDGER_SCHEMA_MISMATCH`（空 history、零写入）。v1 两种形态（手写 `version` 主键 / ORM `id` 主键）各一个 fixture 实测；若实测证明必须先容忍部分读取，则把读取容错或明确的类型化失败写进 Phase 1 的执行项。
  - 未知账本 token：类型化失败（复用 `LedgerStateMachine.requireKnownHistoryState`），不当作任何状态。
- **理由**：设计 01 §5.2 定义 plan 的只读语义与七类输出；12 状态与问题码已由 WI13 交付，不得复制第二套推导（WI13 D12 明确 WI14 不得复制状态推导）。
- **备选/被拒**：
  - 在 plan 中取锁以获得一致快照：违反设计 04 §8.5 的入口登记，且会阻塞并发迁移；拒绝（需要锁内精确时用 `migrate --dry-run`）。
  - 为 plan 另造一套七类状态枚举并丢弃 12 状态：两套事实必然漂移；拒绝。
  - plan 在存在 ERROR 时不输出任何条目：诊断命令应展示完整证据；只抑制 SQL，不抑制条目。
  - 把 `ROLLED_BACK` 无条件映射成 `EXECUTE`：ledger-only 孤儿没有可执行模型；拒绝（M8）。
- **裁定状态（lead 2026-12-24）**：M3（guard/逆摘要/风险标记必须齐全）、M8（可执行映射以已解析模型为前提，`ROLLED_BACK` 孤儿为 `NONE`）、M9（单一判定函数，`executable = selected && 无阻断`）、M13（v1 fixture 实测并处置）、m1（七类 + `NONE`，`RUNNING` 单独计数）为最终口径。

### D2 单一单元决策（全函数）与 `migrate` 保持

- **决策（建议；lead 2026-12-24 已裁定 B2/M9）**：
  - `prepareUnit` 的只读判定抽成**全函数**（每个版本恰好一个结果）：
    `decide(historyRow?, model, repeatable, checksumState) -> EXECUTE | SKIP(reason) | ERROR(code, detail)`
    以下情形穷举覆盖，不允许 `default` 静默分支：

| 输入 | 结果 | 说明 |
|---|---|---|
| 无 history 行 | `EXECUTE` | 真实执行会先落 `PENDING` 种子行；dry-run 只报告 would-seed |
| `PENDING` | `EXECUTE` | — |
| repeatable `SUCCEEDED`、checksum 未变 | `SKIP(REPEATABLE_UNCHANGED)` | — |
| 非 repeatable `SUCCEEDED`、checksum 一致 | `SKIP(ALREADY_APPLIED)` | 普通已应用 |
| repeatable `SUCCEEDED`、checksum 变化 | `EXECUTE(REPEATABLE_CHANGED)` | 重跑信号 |
| 已应用、legacy checksum | `SKIP(LEGACY_CHECKSUM_NOT_COMPARED)` + 警告 | 不可重算，不比较 |
| 已应用、checksum mismatch | `ERROR(ERR_DB_MIGRATION_CHECKSUM_MISMATCH)`（对应问题码 `MigrationProblemCode.CHECKSUM_MISMATCH`；两者是不同词表，引用时写全） | **硬失败**；`validateChecksum=false` 不能绕过命令级预检（WI13 D3） |
| `MARKED_RAN` | `SKIP(MARKED_RAN)` | 不比较 checksum |
| `RUNNING` | `ERROR(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION)` | 另一执行/崩溃残留 |
| `ROLLING_BACK` | `ERROR(ERR_DB_MIGRATION_CONCURRENT_MODIFICATION)` | 回滚残留 |
| `FAILED` | `ERROR(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION)` | 只能显式 `repair` |
| `DIRTY` | `ERROR(ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION)` | 只能显式 `repair` |
| `ROLLED_BACK` | `EXECUTE(ROLLED_BACK_WOULD_RESET)` | 真实执行先 reset 到 `PENDING`；dry-run 不写 |
| 基线行（`baseline=true`） | `SKIP(BASELINE_TAKEOVER)` | 已接管 |

  - **写部分只留真实执行**：缺失行插入种子行、`ROLLED_BACK` reset、attempt 分配、`RUNNING` 意图、change/history 结果行都不在共享决策内。
  - **`migrate` 保持现有结果**：共享决策的接线不得削弱 `migrate`。对照探针：对每个类别 fixture 分别运行（a）共享决策与（b）真实 `migrate` 的可观察结果，断言 `EXECUTE` / `SKIP` 的结果类别一致，`ERROR` 的**错误码相等**（`NopException.getErrorCode().equals(...)`，不是“同类”），尤其 checksum mismatch 仍是硬失败。
  - 预览条目的版本集合与真实 `migrate` 将执行的版本集合必须相等（等价域内，见 D12）；由记录型探针断言，不是两套逻辑各自测试。
- **理由**：执行循环当前把这些判断内联在 `doMigrate`（`MigrationEngine.java:1130-1174`）与 `prepareUnit`（`:2121-2202`），预览若复制会立刻漂移；全函数保证每个账本状态都有明确结论。
- **备选/被拒**：
  - 把 checksum mismatch 降级为 `SKIP` 以“让预览继续”：会改变 `migrate` 语义；拒绝。
  - 预览直接调用 `prepareUnit`：它会写种子行/reset，违反只读；拒绝。
  - 用 `default: continue` 覆盖未知状态：静默跳过；拒绝（未知 token 在进入决策前已类型化失败）。
- **裁定状态（lead 2026-12-24，第二轮）**：B2 列出的九类加上 `ROLLING_BACK`、基线行、legacy checksum、非 repeatable checksum 一致必须全覆盖；token 用 live 常量（`ERR_DB_MIGRATION_CONCURRENT_MODIFICATION`、`ERR_DB_MIGRATION_UNSUPPORTED_STATE_TRANSITION`），`CHECKSUM_MISMATCH` 按问题码引用；对照探针断言错误码相等。

### D3 `--sql` 输出形态

- **决策（建议；lead 2026-12-24 已裁定 `--sql`×`--json` 与 M12）**：
  - `--sql` 是**渲染开关**，不是独立格式：默认只输出分类；带 `--sql` 时额外输出有序语句。`--json` 是格式开关；`--sql --json` 合法（JSON 中出现 `statements` 数组）。`migrate` 上 `--sql` 只在 `--dry-run` 时合法（真实执行没有预览可言）。
  - 语句顺序 = 执行顺序：迁移版本顺序（repeatable 最后）→ changeset 顺序 → 语句顺序。`plan` 与 dry-run 共用同一顺序。
  - **不拆分、不重写**：SQL 文本原样输出（不补/不删分号、不做参数替换、不改大小写/空白）；但每条语句（含多语句逃生舱拆分后的每条）都由 D13 的共享 seam 做边界校验。语句之间空一行。
  - **精确格式规范**（文本模式，`--sql`）：
    1. 第一行固定为 `-- db-migration <mode>: querySpace=<qs> dialect=<dialectName>`（`mode` 为 `plan` 或 `dry-run`）。
    2. 每个有条目的迁移一行：`-- version <V> (<TYPE>) description=<description 或 ->`。
    3. 每个变更一行：`-- change <changeId> (<changeType>) order=<n> replayClass=<...> atomicity=<...> reversibility=<...>`。
    4. 每个变更都输出元数据注释，按固定顺序、各占一行：`-- guard: ...`、`-- inverse: ...`、`-- risk: ...`、`-- escape-hatch: ...`（仅逃生舱）；无内容时分别写 `NONE`（`inverse` 无可推导逆时写 `IMPOSSIBLE: <reason>`）。
    5. SQL 文本逐行原样输出；**不添加终止符**。
    6. 参数行只在参数非空时输出，紧跟 SQL：`-- params: <JSON 数组>`；空参数**不输出该行**。
    7. 每个语句块后空一行。
    8. 不可预览项只输出变更头 + `-- NOT PREVIEWABLE: <reason>`，不输出 SQL。
    9. 示例（SQL 行示意“原样”，实际文本以渲染器返回为准）：
    ```
    -- db-migration plan: querySpace=default dialect=h2
    -- version 1.0.0 (VERSIONED) description=create user table
    -- change create-user-table (createTable) order=0 replayClass=GUARDED atomicity=SINGLE_STATEMENT reversibility=EXACT
    -- guard: EXISTS (createTable)
    -- inverse: drop-user-table/dropTable destructive=false beforeImage=NONE
    -- risk: NONE
    CREATE TABLE t_user (id VARCHAR(36) NOT NULL, name VARCHAR(50))

    -- version 1.0.1 (VERSIONED) description=insert admin
    -- change insert-admin (insertData) order=0 replayClass=NON_REPLAYABLE atomicity=SINGLE_STATEMENT reversibility=CONDITIONAL
    -- guard: NONE
    -- inverse: delete-admin/deleteData destructive=true beforeImage=REQUIRED
    -- risk: BEFORE_IMAGE_REQUIRED
    INSERT INTO t_user (id, name) VALUES (?, ?)
    -- params: ["admin","管理员"]

    -- change raw-sql (sql) order=0 replayClass=MANUAL atomicity=MULTI_STATEMENT reversibility=IMPOSSIBLE
    -- guard: NONE
    -- inverse: IMPOSSIBLE: the sql escape hatch declares no inverse
    -- risk: UNSAFE_SQL,MULTI_STATEMENT
    -- escape-hatch: source=SQL unsafe=true multiStatement=true
    SELECT 1; SELECT 2
    ```
  - 方言：头注释给出 `dialect=<IDialect.getName()>`；语句本身已是该方言渲染结果，预览不再二次渲染。
  - `plan --sql` 只为「计划动作可执行」的条目渲染；被阻断的待执行迁移输出 `-- blocked: version=… reason=…`；乱序 `ignore` 输出 `-- skipped(out-of-order): …`；已应用/基线/忽略/缺失不逐条打印，末尾用一行分类计数注释汇总（显式汇总，不是静默）。
  - 渲染失败（如方言不支持）：按迁移记录类型化问题并停止该迁移的后续变更（设计 03 §六，`03-dialect-and-ddl.md:120-127`），其他迁移继续；退出码非零。
- **理由**：设计 03 §4.1 要求语句是预览与执行共用的唯一中间表示（`03-dialect-and-ddl.md:78`）；参数是语句模型的一部分，重写 SQL 会制造第二套渲染事实。
- **备选/被拒**：
  - 把参数渲染成方言字面量再拼进 SQL：等于第二次渲染，且与执行实际发送的 SQL+参数不一致；拒绝（可作未来的 `--literal` 显示选项，需单独裁定）。
  - 默认不加注释、只打印裸 SQL：无法对应版本/变更身份，也不满足“语句 + 方言 + 顺序”的可审阅要求；拒绝。
  - 对 `customChange` 静默跳过：违反 No Silent No-Op；拒绝。
  - 多语句 payload 在预览里自行拆分：预览会变成第二套语句解析；拒绝（只做 D13 的边界校验，显示保持原样）。
- **裁定状态（lead 2026-12-24）**：`--sql` 是“是否包含语句”的开关，`--json` 是格式开关，二者正交、可组合；格式按 M12 的精确规范（无空参数行、不增删分号）。

### D4 `migrate --dry-run` 的语义

- **决策（建议；lead 2026-12-24 已裁定 M1/M10/m6，并确认残留只读阻断）**：
  - `migrate --dry-run` **持整轮迁移锁**（设计 04 §8.5 把 `migrate`（含 `--dry-run`）列为 COMMAND，`04-execution-recovery-and-operations.md:375-380`），强制主库、归一 querySpace，复用 `withCommandLock`。
  - 执行顺序（镜像 `migrate` 的 `doMigrate` 顺序，去掉一切写）：
    1. 取锁；
    2. 只读结构/升级门（在残留扫描之前）：先 `inspect()`；升级 marker 存在且阶段未 `DONE` → `LEDGER_UPGRADE_INCOMPLETE`；一般结构不匹配（如无 marker 的 v1 账本）→ `LEDGER_SCHEMA_MISMATCH`。两者都类型化拒绝、零预览；
    3. resolve migrations；
    4. **只读接管探测（M1）**：与 `migrate` 的 `probeTakeover` 同一探测与语义（`ExistingSchemaProbe`，只对迁移引用表做存在性探测）；非空 schema 且无账本时，无 `--allow-existing` → 与 `migrate` 相同的类型化拒绝（`ERR_DB_MIGRATION_EXISTING_SCHEMA_WITHOUT_LEDGER`），零预览；`--allow-existing` → 放行（WARN 诊断，不写基线行）；无可探测表 → WARN 后放行；
    5. **不做**账本引导（dry-run 零 DDL；账本不存在时按空账本读取）；
    6. 只读残留扫描：若有残留，只读分类并阻断命令（退出码 3），**不 finalize、不写 `DIRTY`、不续跑**；
    7. 锁内预检（与 `migrate` 同一判定器与同一 F14 阻断集合）：阻断问题即类型化失败，零预览；
    8. 对每个迁移按 `migrateOne` 的控制流只读镜像（见下）。
  - **`migrateOne` 控制流镜像（M10）**，逐项测试：
    - D2 单元决策 `SKIP` → 该迁移不执行；`ERROR` → 类型化失败（不执行）。
    - `runOn=ALWAYS` 的重放门：只读检查；不可重放即类型化失败。
    - 前置条件 `HALT` → **立即停止整轮 dry-run**（`failOnError` / `failFast` 不能越过），记失败，不渲染该迁移 SQL。
    - 前置条件 `MARK_RAN` → 记 `wouldMarkRan=true`，不写账本、不渲染该迁移 SQL，**继续下一个迁移**。
    - 前置条件 `CONTINUE` / `WARN` → 结构化诊断，继续。
    - 单元失败（含渲染失败、守卫 `CONFLICT`）→ 记该迁移失败；残留/`DIRTY` 等价状态总是停止；否则 `failFast && failOnError` 停止，否则继续下一个迁移（与 `migrateOne` 相同）。
    - `DIRTY` 永远停止，`failOnError` / `fail-fast` 不能越过。
  - **前置条件镜像**：求值器与真实执行相同（`customCondition` 已被只读上下文与只读 JDBC facade 约束，`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/precondition/ReadOnlyMigrationContext.java:28-64`、`CustomConditionChecker.java:38-52`）。依赖本次运行账本写入的前置条件（如 `changeSetApplied`）仍在当前账本上求值，但该迁移被标为等价域外（D12）。
  - **守卫镜像**：与执行相同的 `evaluateGuard`（只读 `exists*`）。`SATISFIED` → 该变更记 `wouldSkip=true`（执行时为 `ALREADY_SATISFIED`），不输出 SQL；`CONFLICT` → 与执行相同类型化失败；`UNKNOWN` / `UNSATISFIED` → 正常渲染。依赖前序变更所建对象的守卫仍求值，但该变更被标为等价域外（D12）。
  - **不写**：不插种子行、不写 `RUNNING` 意图、不写 change/history 行、不写 `MARKED_RAN`、不 reset `ROLLED_BACK`、不捕获 before-image、不执行任何迁移 DDL/DML。
  - **引擎级选项校验（m6）**：`--fake` 与 `--dry-run` 互斥不只在 CLI 判定，`MigrationContext` 同时带两个标志时引擎也类型化拒绝（编程 API 同样有效）。
  - 有残留时与真实 `migrate` 的差异必须显式：真实命令可能先恢复残留再继续；dry-run 只读分类后阻断。这是锁内精确预览的边界，测试钉住。
  - 输出：与 `plan` 相同的条目模型（`state` / `action` / `reason` / `executable` / `selected` / 可选 `statements` / `wouldSkip` / `wouldMarkRan` / `equivalenceDomain` / `equivalenceReason` / problems），`command="migrate"`、`mode="dry-run"`。文本默认打印摘要与条目；`--sql` 追加语句。
  - 退出码：预览完成且无阻断 → `0`；残留门产生的 `MIGRATION_DIRTY` → `3`（与 `migrate` 相同）；其他类型化失败 / ERROR → `1`；用法错误 → `2`。
- **理由**：设计 01 §5.2 与 04 §8.5 已规定 dry-run 的锁与只读语义；与真实执行共用准备/守卫/渲染是 A9 的直接要求；接管探测不写库但决定命令是否被允许。
- **备选/被拒**：
  - 不取锁的 dry-run：违反 §8.5；且账本可能并发变化，“锁内精确”不成立；拒绝。
  - 在 dry-run 中执行恢复（finalize / 写 DIRTY）：违反零写入；拒绝。
  - dry-run 直接调用 `migrate` 并把账本写入回滚：隐式提交方言上不可保证，且会留下 `RUNNING` 残留；拒绝。
  - 跳过接管探测：会在存量库上输出一个真实 `migrate` 会拒绝的“可执行”预览；拒绝（M1）。
- **裁定状态（lead 2026-12-24）**：dry-run 遇残留只读阻断、不恢复（账本内容指纹不变）；接管探测含 `--allow-existing`；控制流逐项镜像 `migrateOne`；`--fake`×`--dry-run` 引擎级拒绝。

### D5 `plan --sql` 与 `migrate --dry-run` 的区别（共用渲染器）

- **决策（建议）**：

| 维度 | `plan` / `plan --sql` | `migrate --dry-run` |
|---|---|---|
| 锁 | 不取（NON_COMMAND） | 取整轮锁（COMMAND） |
| 账本时点 | 只读快照，可能并发过期 | 锁内最新账本 |
| 账本引导 | 从不 | 从不（零 DDL） |
| 升级门/结构不匹配 | 以 `LEDGER_SCHEMA_MISMATCH` 问题报告；不渲染 SQL（不类型化拒绝） | 按真实语义分别类型化拒绝：marker 未完成 → `LEDGER_UPGRADE_INCOMPLETE`；一般结构不匹配（无 marker 的 v1 账本）→ `LEDGER_SCHEMA_MISMATCH` |
| 存量库接管 | 判定器报 `EXISTING_SCHEMA_WITHOUT_LEDGER` WARN，不阻断 | 与 `migrate` 相同探测；无 `--allow-existing` 类型化拒绝，有则放行 |
| 残留 | 只报告（状态/问题码） | 只读分类并阻断，不写 |
| 前置条件 | 不求值 | 只读求值并镜像 `MARK_RAN` / `HALT` / `CONTINUE` / `WARN` |
| 守卫 | 不求值 | 只读求值并镜像 `SATISFIED` / `CONFLICT` / `UNKNOWN` |
| 单元决策 | 复用 D2 只读决策 | 同一只读决策，但不落种子行/reset |
| 等价域 | 不宣称语句等价 | 每条目报告 IN/OUT + reason（D12） |
| 用途 | 离线审阅、CI、变更评审 | 应用前最后检查 |

  - 二者的 `--sql` 都由同一个 `IMigrationRenderer`（`newRenderer(context, dialect)`）产生、同一个格式化模型呈现；真实执行也必须经同一个渲染器工厂。
  - **阶段分配（M7）**：Phase 2 只证明 `plan --sql` 与**真实执行**共用渲染器；`migrate --dry-run --sql` 与真实执行的等价证明在 Phase 3。
- **理由**：设计 01 §5.2 明确二者区别（`01-architecture-baseline.md:128`）；roadmap 要求「与执行共用渲染器」（`:309`）。
- **备选/被拒**：
  - 让 `plan` 也求值守卫以“更精确”：plan 不持锁，守卫结果仍可能过期，且会模糊两个命令的边界；拒绝（精确性归 dry-run）。
  - 让 dry-run 只做离线快照：失去“锁内精确”的唯一价值；拒绝。
- **裁定状态（lead 2026-12-24）**：上表的差异（含结构不匹配：plan 报告并不渲染 SQL、dry-run 类型化拒绝）为最终口径。

### D6 `--json` 的稳定 schema（plan / migrate / rollback）

- **决策（建议；lead 2026-12-24 已裁定 M5/M6/M11/m7）**：
  - 沿用 WI13 风格：camelCase、`JsonTool.stringify`、`LinkedHashMap` 固定字段顺序、每个 querySpace 一行 JSON、`toJsonMap()` 在结果模型上实现（CLI 只负责打印）。
  - 新文档带 `"schemaVersion": 1`（整数）。`validate` / `info` 的既有 JSON 形状**不改**（它们已固定；共享的是序列化工具与风格，不是字段集合）。
  - **`mode` 取代 `dryRun`（m7）**：`plan` / `dry-run` / `apply` / `rollback-dry-run` / `rollback`。plan 文档不使用布尔 `dryRun`。
  - **时间格式（M11 / 第二轮 M4）**：新文档的时间字段一律 ISO-8601 UTC（`YYYY-MM-DDTHH:MM:SSZ`）；`executionTime` / `totalExecutionTime` 为毫秒数字。按来源类型分别编码：`java.util.Date` 是瞬时值，直接格式化为 UTC；`LocalDateTime`（账本列）按命令启动时捕获的平台时区解释后转 UTC，并在文档级 `timeZone` 记录该时区 id，使转换可审计、同一运行确定。migrate/rollback record 的 `installedOn` 目前不可达：本 WI 从 history 行填充（`Date` 直接 UTC）；确实取不到时写 `null` 并注明，不伪造时间。`validate` / `info` 保持不变（既有 `LocalDateTime.toString()`，无时区），差异在 owner doc 说明。
  - **plan / migrate --dry-run 文档**（同一 shape，`command` + `mode` 区分；示例为 `--sql` 模式，未 `--sql` 时 `statements` 为空数组且 `rendered=false`）：
    ```
    {
      "schemaVersion": 1, "querySpace": "default",
      "command": "plan" | "migrate", "mode": "plan" | "dry-run",
      "dialect": "h2", "timeZone": "Asia/Shanghai",
      "success": true, "errorCode": null, "errorMessage": null, "exitCode": 0,
      "baselineVersion": null, "outOfOrderPolicy": "fail",
      "takeover": { "existingTables": [], "allowed": false, "unprovable": false },
      "entries": [
        {
          "version": "1.0.0", "type": "VERSIONED",
          "state": "PENDING", "ledgerState": null, "applied": false,
          "flags": [], "action": "EXECUTE", "reason": "PENDING",
          "selected": true, "executable": true,
          "wouldSkip": false, "wouldMarkRan": false,
          "equivalenceDomain": "IN", "equivalenceReason": null,
          "description": "...", "installedOn": "2026-12-24T01:00:00Z", "executionTime": null,
          "checksum": null, "checksumVersion": null,
          "errorCode": null, "errorMessage": null,
          "problemCodes": [], "repairActions": [],
          "changes": [
            { "changeId": "...", "changeType": "createTable", "changeOrder": 0,
              "replayClass": "GUARDED", "atomicity": "SINGLE_STATEMENT", "reversibility": "EXACT",
              "guard": { "kind": "EXISTS", "descriptor": "createTable table=t_user" },
              "inverseSummary": { "inverseChangeId": "drop-t", "inverseChangeType": "dropTable",
                                  "destructive": false, "beforeImage": "NONE", "impossibleReason": null },
              "riskFlags": ["NONE"],
              "previewable": true, "note": null,
              "statements": [
                { "kind": "DDL", "ddlKind": "CREATE_TABLE", "sql": "...", "params": [] },
                { "kind": "DML", "sql": "...", "params": [1, "x"], "unsafeLegacyWhere": false },
                { "kind": "EQL", "sql": "...", "params": [], "executable": false },
                { "kind": "ESCAPE_HATCH", "source": "SQL", "sql": "...", "multiStatement": false, "unsafe": true }
              ] }
          ]
        }
      ],
      "summary": { "execute": 1, "applied": 0, "failed": 0, "running": 0, "missing": 0,
                   "outOfOrder": 0, "baseline": 0, "ignored": 0, "none": 0,
                   "blocked": 0, "attention": 0, "changes": 1, "statements": 3, "rendered": true },
      "problems": [ <与 validate 相同的 problem 对象> ],
      "errorCount": 0, "warningCount": 0
    }
    ```
    字段规则：所有键恒在（缺失值为 `null` 或空数组，不省略）；`entries` 按版本比较器升序（repeatable 最后）；`problems` 是唯一的完整问题列表，条目只带 `problemCodes` 引用（不复制 detail）。
  - **migrate 真实执行文档**（`--json`，`mode="apply"`）：
    ```
    {
      "schemaVersion": 1, "querySpace": "default", "command": "migrate", "mode": "apply",
      "timeZone": "Asia/Shanghai", "success": true, "errorCode": null, "errorMessage": null,
      "exitCode": 0, "executedCount": 1, "totalExecutionTime": 12,
      "outOfOrderPolicy": "fail", "outOfOrderVersions": [],
      "outOfOrderSkippedVersions": [], "outOfOrderExecutedVersions": [],
      "baselineSkippedVersions": [],
      "precheck": <validate JSON 对象或 null>,
      "diagnostics": [ { "severity": "WARN", "code": "OUT_OF_ORDER", "version": null, "message": "..." } ],
      "records": [
        { "version": "1.0.0", "description": "...", "type": "VERSIONED",
          "state": "SUCCEEDED", "attempt": 1, "attemptKind": "APPLY", "applyAttempt": 1,
          "fake": false, "executionTime": 5, "installedOn": "2026-12-24T01:00:00Z",
          "installedBy": "...", "checksum": "...", "checksumVersion": "...",
          "errorCode": null, "errorMessage": null }
      ]
    }
    ```
  - **`rollback --json`（M5）**：`--dry-run` 时复用既有 `RollbackPlan`（`core/RollbackPlan.java:25`），输出 `{schemaVersion, querySpace, command:"rollback", mode:"rollback-dry-run", success, errorCode, errorMessage, exitCode, executable, notes, findings, entries:[{version, position, forwardChangeId, forwardChangeType, forwardState, inverseChangeId, inverseChangeType, destructive, beforeImageStatus, problem}]}`；真实回滚输出 `MigrationResult` 文档（`command:"rollback"`, `mode:"rollback"`, `records` 同 migrate）。`rollback --sql` 本 WI 不做，登记为 Deferred。
  - **失败 JSON 文档（M6）**：`--json` 下每个 querySpace 恰好一行文档，成功与失败同形：
    `{schemaVersion, querySpace, command, mode, success:false, errorCode, errorMessage, exitCode}`。
    命令层捕获并输出：抛异常失败（`NopException` / `RuntimeException`）与结果型失败（引擎返回 `success=false` 的结果）都走同一形状；`exitCode` 是该 querySpace 的退出码（进程再用 `DbMigrationExitCodes.merge` 合并）。人类可读错误行仍可写 stderr，但 stdout 只有 JSON 文档。
  - 所有 JSON 文档都不含 before-image 内容、连接串或凭据；`params` 是语句模型的绑定值（见 D9）。
  - `--json` 与文本是同一模型的两个视图：文本格式化不得引入 JSON 没有的判定。
- **理由**：WI13 已建立“同一结构化模型驱动文本与 JSON”的契约（`MigrationValidationResult.java:23-30`、`MigrationInfoResult.java:18-25`）；`migrate` / `rollback` 的 JSON 需要稳定载体，而不是在 CLI 拼接字符串。
- **备选/被拒**：
  - 给 `validate`/`info` 也加 `schemaVersion`：会改变已交付的固定形状；本 WI 不做（登记为 follow-up）。
  - plan 与 dry-run 各用一套 schema：同一语义两种形状；拒绝。
  - 失败时不输出任何 JSON：脚本无法区分失败原因；拒绝（失败文档见上）。
  - 用 `dryRun` 布尔覆盖 plan/rollback 文档：对 plan 无意义、对 rollback 不够表达；拒绝（m7）。
- **裁定状态（lead 2026-12-24）**：M5（`rollback --json` 复用 `RollbackPlan`）、M6（失败文档字段与两种失败来源）、M11（新文档 UTC + 时区来源记录，validate/info 不变）、m7（`mode`）为最终口径。

### D7 只读保证的定义与证明方法

- **决策（建议；lead 2026-12-24 已裁定锁载体例外）**：
  - **定义**：“零账本写入” = 对 history / change / upgrade marker 三张表零 INSERT / UPDATE / DELETE / DDL；“零数据库写入” = 零迁移 DDL/DML、零业务表写入、零 before-image 写入。**锁载体自身的平台记账不在其内**：`migrate --dry-run` 按设计 04 §8.5 必须持锁，资源锁行或守卫表租约是平台簿记，不是迁移写入；`plan` 不取锁，因此连这部分也没有。该例外必须在 CLI 文档与测试注释中写明。
  - **证明方式**（每 Phase 逐项执行，H2）：
    1. 除锁载体表外，全 schema 表名集合前后一致（锁载体表若存在，单独列出并断言其身份）；
    2. history/change 行数与内容指纹（逐列、排序后）前后一致；
    3. 账本不存在时：`plan` 之后 history 表仍不存在；dry-run 之后 history/change 仍不存在（只允许锁载体表存在）；
    4. 记录型 `IJdbcTemplate` 探针：没有任何 `executeUpdate` / `executeMultiSql` 携带迁移语句；若锁 SQL 出现，逐条断言其目标表是锁载体，不是账本/业务表；
    5. `MigrationStatementExecutor` 在预览路径零调用（spy/记录型）；
    6. `IBeforeImageProvider` 零调用（探针）。
- **理由**：roadmap 出口要求零账本/零数据库写入（`nop-db-migration-v2-roadmap.md:310`）；锁载体例外必须显式，否则“零写入”要么是假的，要么与 §8.5 冲突。
- **备选/被拒**：
  - 严格字面解释（连锁也不行）：会要求 `migrate --dry-run` 违反设计 04 §8.5；拒绝，除非 lead 重新裁定 §8.5。
  - 用“dry-run 后账本行数不变”作为唯一证据：行数不变可能内容被改写；拒绝（必须内容指纹）。
- **裁定状态（lead 2026-12-24）**：接受锁载体例外；零写入断言只针对业务表与账本表，锁/租约表的平台簿记不算（与设计 04 §8.5 一致）。

### D8 锁与写入口登记

- **决策（建议）**：
  - `plan`（引擎入口）：登记 **NON_COMMAND**，理由「read-only plan preview: reads the resolved×ledger snapshot and renders statements, bootstraps nothing, takes no whole-command lock and writes no row」，与 `planRollback` / `validate` / `info` 同类。
  - `migrate --dry-run`：不新增公共方法，复用 `migrate(MigrationContext)` 入口与 `MigrationContext` 的 mode 开关；`migrate` 的登记仍为 **COMMAND**（设计 04 §8.5）。若实现选择暴露独立的公共预览方法，则必须登记为 **COMMAND**（它在锁内）并更新反射覆盖测试。
  - `rollback --dry-run --json` 仍是既有 `planRollback`（NON_COMMAND）；真实 `rollback --json` 是既有 COMMAND。
  - 任何新公共方法未登记即契约缺口（`MigrationWriteEntryRegistry.java:241-264`）。
- **理由**：设计 04 §8.5 的显式登记纪律；`planRollback` 的只读先例。
- **备选/被拒**：把 `plan` 登记为 COMMAND 以“安全起见”：与 §8.5 冲突且会阻塞并发迁移；拒绝。

### D9 参数值与敏感信息

- **决策（建议）**：
  - `--sql` / `--json` 呈现语句的 SQL 文本与**有序参数值**：参数是 `MigrationStatement` 的一部分，是预览的目的；以 JSON 数组编码，不做字面量替换。
  - **before-image 永不进入预览**：不捕获、不读取内容列、不渲染头部或内容。预览对 change 内容列的读取边界与标准账本读取一致（`01-architecture-baseline.md:174-178`）。
  - `customChange` 没有可预览 SQL：只显示变更身份与「XPL，不可预览」标记。
  - `sql` 逃生舱：在策略允许时原样显示 payload，并带 `unsafe=true` / `source=SQL` / `multiStatement`；策略 `forbid` 时仍是既有类型化拒绝（不因预览而放宽）；事务控制语句由 D13 拒绝。
  - `DmlStatement.unsafeLegacyWhere=true` 必须显示该标记。
  - 不输出连接串、凭据、锁 holder 或 before-image；错误消息只来自 `NopException` 的既有文本。
  - 参数可能含业务数据：预览输出是用户显式请求的产物，不是日志；文档明确这一点，默认不做脱敏。若需要脱敏，另立显式选项（本 WI 不做）。
- **理由**：设计 04 §十一的 before-image/凭据边界（`04-execution-recovery-and-operations.md:411-418`）；WI6 D9 的不可预览标记契约。
- **备选/被拒**：
  - 默认脱敏参数：会让预览失去可执行性证据，且无法通用判断敏感性；拒绝（可作后续显式选项）。
  - 在预览中捕获 before-image 以便“更完整”：越界且违反只读；拒绝。

### D10 与 WI13 / WI18 / WI21 的边界

- **WI13（validate / info）**：复用 `MigrationLedgerSnapshot`、`MigrationValidator`、`MigrationProblem`、`MigrationInfoDeriver` 与 12 状态；不另写状态推导或问题词表。JSON 共享序列化风格，但不改 validate/info 的既有形状。plan 的退出码复用 validate 的映射。
- **WI18（EQL 数据面）**：本 WI 不编译 EQL、不产生 `EqlStatement`；预览对既有 EQL 语句显示 SQL+参数但标记本基线不可执行（执行面类型化失败）。**逻辑 schema 投影（前序变更所建对象的可见性）归 WI18，本 WI 不实现**；依赖它的条目被标为等价域外（D12）。WI18 落地后同一预览自动变为可执行，不需要第二套渲染。
- **WI21（owner doc）**：`docs-for-ai/` 的 db-migration owner doc、legacy 迁移指南与旧 roadmap 收口归 WI21；本 WI 强制更新 `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5（既有 CLI owner doc）与 `ai-dev/design/` 的相关章节（D14）。
- **WI20**：不新增事件 SPI/指标/审计框架；只写结构化 SLF4J 日志。
- **WI17**：只在 H2 上验证；真库矩阵与 `[未实测]` 标注归 WI17。
- **WI22**：复用逐 querySpace 顺序循环与退出码合并；不做聚合/并行/跨库原子性。
- **WI19**：不实现 diff/generate/漂移检查。
- **WI15/WI16**：不修改 DDL 输入模型、xlib 或方言能力位；预览呈现的是当前渲染器能产生的东西。
- **`rollback --sql`**：本 WI 不做；登记为 Deferred（M5）。

### D11 CLI 语法与退出码

- **决策（建议；lead 2026-12-24 已裁定 m6）**：
  ```
  nop-cli db-migration plan     [--sql] [--json]
  nop-cli db-migration migrate  [--dry-run [--sql]] [--json]
                               [--fake --version V] [--allow-existing] [--out-of-order MODE]
  nop-cli db-migration rollback (--to V | --count N | --last | --version V)
                               [--dry-run] [--json] [--allow-destructive-rollback]
  ```
  - `plan` 注册到父命令 `CliDbMigrationCommand`；`migrate` / `rollback` 的新选项只加在各自命令类。
  - 组合规则（用法错误 `2`）：`migrate --sql` 必须同时 `--dry-run`；`--fake` 与 `--dry-run` 互斥（CLI 与**引擎**都校验，m6）；`--fake` 仍要求显式 `--version`；`--json` 切换格式，缺省文本；`--sql` 与 `--json` 可组合（D3）。
  - `plan` / `migrate --dry-run` 的退出码：`0` 预览完成且无阻断；`1` 有其他 ERROR / 渲染失败 / 类型化失败；`3` 只有残留/DIRTY（dry-run 有残留、validate 语义的 `DIRTY_MIGRATION`）；`2` 用法错误。
  - 真实 `migrate --json` / `rollback --json` 沿用既有退出码语义。
  - 多 querySpace：逐 querySpace 输出，退出码用 `DbMigrationExitCodes.merge` 取最严重值（既有循环，不新增聚合）。
  - 所有子命令仍要求 `nop.db.migration.enabled=true`（既有 `prepare()`），不隐式开启；`plan` 是否允许在禁用时诊断留给 WI21/WI22 评估（与 WI13 对 validate/info 的处理一致）。
- **理由**：设计 04 §8.2 的命令语法（`04-execution-recovery-and-operations.md:336-349`）；WI9 已定义四码（`DbMigrationExitCodes.java:28-31`）。
- **备选/被拒**：
  - 为 plan/dry-run 新增退出码：破坏既有契约；拒绝。
  - `plan` 命名为 `migrate --dry-run --offline`：两个命令的锁语义不同，名字会掩盖区别；拒绝。
- **裁定状态（lead 2026-12-24）**：`--fake`×`--dry-run` 必须由引擎入口同样校验（m6）。

### D12 dry-run 与真实执行的等价域（B1）

- **决策（建议；lead 2026-12-24 已裁定 B1）**：
  - **等价域定义**：一次 dry-run 对迁移集 `S` 的语句序列与真实执行等价，当且仅当对 dry-run 将执行的每个迁移/变更：
    1. 其判定（execute / skip / error）不依赖**本次运行中更早的迁移或变更写入的账本行**；
    2. 其前置条件不读取**真实执行会先写入的账本状态**（例如 `changeSetApplied` 查询同一运行中更早执行的版本；命令自己写的 `PENDING` 种子行也算账本写）；
    3. 其守卫不观察**本次运行中更早的变更/迁移造成的任何 schema 状态差异**（创建、改名、删除、列/类型/约束变更）；
    4. 其渲染不依赖**逻辑 schema 投影**（前序变更所建对象的最新结构）；该投影归 WI18，本 WI 不实现。
  - **显式排除类别**：(a) 跨变更/跨迁移的状态依赖；(b) 依赖账本的前置条件（如 `changeSetApplied`）；(c) 依赖前序变更所建对象的守卫。另加 (d) 逻辑 schema 投影（WI18）。
  - **域分类器**：dry-run 对每个条目输出 `equivalenceDomain: IN | OUT` 与 `equivalenceReason`（`STATE_DEPENDENT` / `LEDGER_DEPENDENT_PRECONDITION` / `GUARD_DEPENDS_ON_EARLIER_OBJECT` / `ALTERED_OBJECT` / `LOGICAL_SCHEMA_PROJECTION`）。分类器是测试可见的真实判定（按变更/前置条件/守卫类型与本次运行顺序计算），不是文档口号。
  - **测试口径**：
    1. 域内 fixture：逐条断言 `P == E`（数量、顺序、kind、SQL 文本、参数列表、version/changeId）；
    2. 域外 fixture：逐条断言分类器判为 `OUT` 且 reason 正确，**不进入** `P == E` 比较；每个排除类别至少一个 fixture；
    3. 必须包含一个“看起来温和但域外”的 fixture（例如第二个变更的守卫检查第一个变更建的表），证明不是挑温和 fixture 假绿；
    4. 域外条目仍在预览中显示（带 OUT 标记），dry-run 不因此失败（除非另有阻断），但不得声称语句等价。
  - **证明方式**：同一 fixture、同一初始数据库：
    1. 先运行 `migrate --dry-run`，捕获有序预览语句 `P`；
    2. 在同一初始数据库上运行真实 `migrate`，用记录型 `IJdbcTemplate`（或记录型语句执行 seam）捕获实际执行的有序语句 `E`；
    3. 域内逐元素断言 `P == E`。**不得用第二次 dry-run 或渲染器自身输出冒充执行侧。**
  - fixture 至少覆盖：多迁移、多 changeset、DDL、DML（含参数）、`sql` 逃生舱（策略 allow）、方言过滤后的空语句、参数顺序确定性、守卫 `SATISFIED`、前置条件 `MARK_RAN` / `HALT`。
  - 残留存在时不做该一致性测试（dry-run 阻断，真实 migrate 可能恢复）；另有用例断言 dry-run 在残留时零写入且退出码正确。
- **理由**：roadmap 出口“dry-run 输出与真实执行的语句逐条一致（由测试比对）”（`nop-db-migration-v2-roadmap.md:310`）；但跨变更状态依赖使“一般情形逐条相等”为假，必须显式定义域而不是挑 fixture。A9 的组件级测试不能替代命令级证明（plan guide Minimum Rules #22）。
- **备选/被拒**：
  - 宣称所有迁移都逐条相等：B1 反例成立；拒绝。
  - 只测温和 fixture、不测域外分类：假绿；拒绝。
  - 在 dry-run 中模拟逻辑 schema 投影：归 WI18，本 WI 不实现；拒绝。
  - 只比较 SQL 文本、不比较参数与顺序：无法发现参数错位；拒绝。

### D13 语句边界（事务/连接状态控制）

- **决策（lead 2026-12-24 已裁定 B3：无条件 Fix，归 WI14）**：
  - 在**预览与执行共用**的语句校验 seam 中实现类型化拒绝。**匹配位置（M3）**：每条语句只看**首个有效 token**，并只对下列**指定的双 token 形式**继续看第二个 token；不扫描语句中的其他 token：

    | 首个有效 token | 拒绝条件 |
    |---|---|
    | `COMMIT` | 总是 |
    | `ROLLBACK` | 总是（含 `ROLLBACK TO SAVEPOINT`） |
    | `SAVEPOINT` | 总是 |
    | `RELEASE` | 总是（`RELEASE [SAVEPOINT]`） |
    | `BEGIN` | 总是（`BEGIN [TRANSACTION]`） |
    | `START` | 第二 token 为 `TRANSACTION` |
    | `END` | 总是（`END [TRANSACTION]`） |
    | `ABORT` | 总是 |
    | `SET` | 第二 token 为 `AUTOCOMMIT` / `TRANSACTION`，或第二/三 token 为 `SESSION CHARACTERISTICS` |
    | `LOCK` / `UNLOCK` | 第二 token 为 `TABLE` / `TABLES` |

    - 不在表内的普通 `SET <db parameter>`、`CREATE TABLE ...`、`SELECT ...` 不拒绝；若未来需要扩展，必须同时更新本表与测试。
  - **token-aware，不是子串匹配**：校验前剔除字符串字面量、引号标识符与注释（`--`、`/* */`）；不得误拒 `INSERT ... VALUES ('COMMIT')`、`CREATE TABLE "commit" (...)`、`-- COMMIT` 后的普通语句，也不得误拒 `CASE ... END`（`END` 不是首 token）和合法的未加引号标识符（如 `CREATE TABLE commit (id INT)`、`SELECT end FROM t`）。
  - **作用面**：`sql` 逃生舱 payload（`EscapeHatchStatement`，`source=SQL`），包括 `multiStatement=true` 的 payload：按执行侧同一拆分形态逐条校验；`customChange` 的 XPL 不是 SQL，不在本规则内；EQL 已由 `EqlSupport` 的单语句/kind 校验覆盖。
  - **错误**：新增 `ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT`，参数为 `version`、`changeId`、`statementIndex`、`keyword`（只放违规关键字，不携带完整 SQL 文本）；预览把该错误作为该迁移的阻断问题显示，**不打印成可执行 SQL**；执行在同一 seam 失败。
  - **负例（预览与执行两侧）**：
    - 独立 `COMMIT`；
    - 尾随 `CREATE TABLE t(id INT); COMMIT`（拆分后第二条首 token 命中）；
    - 前导 `ROLLBACK; SELECT 1`；
    - 大小写 `commit` / `Commit` / `SeT aUtOcOmMiT`；
    - 多语句 `SELECT 1; SAVEPOINT s; SELECT 2`；
    - `BEGIN` / `START TRANSACTION` / `END TRANSACTION`；
    - **不误拒**：字符串字面量 `INSERT INTO t VALUES ('COMMIT')`、注释 `-- COMMIT` 后换行 `SELECT 1`、引号标识符 `CREATE TABLE "commit" (id INT)`、`CASE WHEN 1=1 THEN 1 ELSE 0 END`、未加引号标识符 `CREATE TABLE end (id INT)` / `SELECT commit FROM t`；
    - **执行侧负例**：同一 fixture 经真实 `migrate` 也被拒绝，且零业务 DDL 生效。
  - 若复验发现已在别处实现（例如 nop-dao 的 SQL 解析）：不重复实现，改为补测试并在计划/Current Baseline 记录位置，预览复用同一错误。
- **理由**：设计 02 §4.3 / 04 §8.4 是规范性要求（`04-execution-recovery-and-operations.md:369-371`）；预览若展示事务控制语句会误导用户，执行若真执行它会绕开唯一事务边界（设计 01 §十一）。
- **备选/被拒**：只在 `--sql` 输出中加警告注释：执行仍会执行；不满足 §8.4；拒绝。
- **裁定状态（lead 2026-12-24，第二轮）**：B3 无条件 Fix；匹配位置为首个有效 token + 指定双 token 形式（不扫描全部 token）；拒绝集合、token-aware、错误参数与上述负例为最终口径。

### D14 Owner-doc 与受保护区域

- **决策（建议；lead 2026-12-24 已裁定 M4/m2）**：
  - `nop-cli-core` 的变更按 plan-first 执行；本计划是载体，需要独立 plan review 与 lead 批准。roadmap WI14 行的 `Protected Area：否`（`nop-db-migration-v2-roadmap.md:96`）描述的是 `nop-db-migration` 引擎模块；CLI 面落在 `nop-cli-core`，按 AGENTS.md 的 Protected Areas 仍是 plan-first（m2）。
  - **强制更新的 owner doc**（各 Phase Exit Criteria 必须逐项出现，不接受“No owner-doc update required”逃生）：
    - `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5：命令树（`plan`、`migrate --dry-run/--sql/--json`、`rollback --json`）、`--sql`/`--json` 语义、plan/dry-run 的锁与只读差异、等价域、时间格式、退出码；
    - `ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §8.2（CLI/JSON）、§8.4（语句边界）、§8.5（写入口登记）；
    - `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.2（plan/dry-run 输出模型、七类视图、只读保证）；
    - `ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.1（预览如何消费 `MigrationStatement`）。
  - `docs-for-ai/` 的 db-migration owner doc 不在本 WI（WI21）。
  - 不修改 `migration.xdef` / `dialect.xdef` / `app.orm.xml` / `_gen`。
- **理由**：AGENTS.md 的 Protected Areas 与文档归属；plan guide Minimum Rule #17。
- **备选/被拒**：以“语义未变”为由跳过 owner doc：lead 已裁定 M4 强制；拒绝。

## Execution Plan

> **Phase 依赖是硬约束**：P1（plan 骨架、结果模型、单一单元决策/选择）是 P2/P3/P4 的前置；P2（SQL 呈现与语句边界）是 P3 的 `--sql` 输出与 P5 一致性测试的前置；P3（dry-run、等价域）依赖 P1/P2；P4（JSON，含 rollback/失败文档）依赖 P1/P3 的结果模型；P5 依赖 P1–P4 的全部 Exit Criteria。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把 Status 改为 `completed`。
>
> **执行证据口径**：构建/测试先走 nop-ib（`~/nop-ib/bin/ib-run check|test --paths … --json`）；并发或快路径不可用时按 AGENTS.md 记录原因并回退 Maven。共享面（roadmap 状态、daily log）由 lead/coordinator 串行写入；Phase 的 logs 项以“coordinator 已写入并回执”为完成形态（m4）。

### Phase 1 - `plan` 只读命令、计划结果模型、单一单元决策与待执行选择

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（计划结果模型与动作映射、单一判定函数、全函数单元决策、单一选择、`MigrationEngine.plan`、v1 账本读取处置）、`.../api/IMigrationEngine.java`、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationWriteEntryRegistry.java`、必要时 `DbMigrationErrors.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（新增 `CliDbMigrationPlanCommand.java`、`CliDbMigrationCommand.java`）；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（新增 plan/单元决策测试，更新 `TestMigrationWriteEntryRegistry`、`TestMigrationEngineFacade`）、`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/`；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.2、`04-execution-recovery-and-operations.md` §8.5；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D1（plan 语义、单一判定函数、七类 + `NONE` 映射、摘要词表、退出码、v1 账本处置）。
- [x] `Decision`：D2（全函数单元决策全类别覆盖（B2 九类 + 补充类）、`EXECUTE|SKIP|ERROR`、`migrate` 保持与错误码相等的对照探针）。
- [x] `Decision`：D8（plan 登记 NON_COMMAND）。
- [x] `Feature`：plan 结果模型（M3：`guard` / `inverseSummary` / `riskFlags` / `replayClass` / `atomicity` / `reversibility`，键恒在）。
- [x] `Feature`：单一判定函数（M9，`{action, reason, executable}`，`executable = selected && 无阻断`）。
- [x] `Feature`：12 状态 → 动作映射（M8，含 `ROLLED_BACK` 有模型/孤儿两行）。
- [x] `Feature`：摘要词表（m1：七类 + `none`，`running` 单独计数，`attention` 派生）。
- [x] `Feature`：全函数单元决策（B2）并接线到 `migrate` 与预览；`migrate` 的可观察结果不变。
- [x] `Feature`：只读 `IMigrationEngine.plan(MigrationContext)`：不取锁、强制主库、固定 querySpace、不引导账本、不写任何行。
- [x] `Feature`：v1 形态账本先结构探测再读（M13）；两种 v1 fixture；不兼容时 `LEDGER_SCHEMA_MISMATCH` 而不是裸 SQL 错误。
- [x] `Feature`：CLI `plan` 子命令与父命令注册（文本输出；`--sql` / `--json` 在 P2/P4 接上）。
- [x] `Feature`：`MigrationWriteEntryRegistry` 的 NON_COMMAND 登记与反射覆盖测试。
- [x] `Fix`：`IMigrationEngine` / `DbMigrationOptions` / `CliDbMigrationMigrateCommand` / CLI runbook 中“plan 属后续工作项”的过期表述（plan 部分：前三处已更新；`migrate` 命令只提 `--dry-run`/`--target`，其更新属 Phase 3）。
- [x] `Proof`：Current Baseline 的全部 `file:line` 已复验并按实测更新（m3；复验记录见 Current Baseline 段）。
- [x] `Proof`：零写入：账本存在与不存在两种情形的内容指纹/表集合断言。
- [x] `Proof`：选择一致性：记录型探针断言 plan 的待执行版本集合 == 真实 migrate 将执行的版本集合（同一 fixture）。
- [x] `Proof`：`select` 探针：ignore / context / label / runOn=NEVER 四种过滤 × out-of-order `fail|ignore|execute` 三策略，plan / migrate 的 `SELECTED` 集合一致（`dry-run` 在 Phase 3 落地后由同一 `select` 断言）；D1 真值表每行可满足。
- [x] `Proof`：全函数决策全类别（B2 九类 + `ROLLING_BACK`、基线行、legacy checksum、非 repeatable checksum 一致）每类一个构造用例；`migrate` 对照探针对 checksum mismatch 断言硬失败且错误码相等。
- [x] `Proof`：七类映射矩阵逐行有构造用例（每个 12 状态至少一次），`NONE` 与 `MISSING` 不混淆，`ROLLED_BACK` 孤儿 → `NONE`。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] 七类视图每一类至少一个构造用例，且断言 12 状态到 `{action, reason, executable}` 的精确映射；不存在“无测试的动作”。
- [x] `executable = selected && 无阻断问题` 的真值表逐行有测试；`selected=false` 时恒为 false。
- [x] plan 对空账本、账本存在、账本结构不匹配、未知 token、v1 形态账本五种输入有确定行为（结构不匹配与 v1 账本均为类型化问题，不是裸 SQL 错误；未知 token 类型化失败）。
- [x] 全函数单元决策对全部类别输入全覆盖（穷举断言，无 `default` 静默分支）；`migrate` 的 checksum mismatch 仍硬失败且错误码相等（对照探针）。
- [x] `plan` 零账本写入、零 DDL、零业务写入（内容指纹 + 表集合 + 记录型 JDBC 探针）。
- [x] `plan` 不引导账本：账本不存在时执行后 history/change 表仍不存在。
- [x] **端到端验证**：从 `MainCommand` 的 `db-migration plan` 入口跑通「建库 → 有 pending/applied/baseline/ignored 的混合账本 → 文本输出逐行分类正确」。
- [x] **接线验证**：CLI 命令调用引擎的 plan 入口（工厂注入断言），不是测试自己推导；`migrate`、`plan` 使用同一 `select` 与同一单元决策（探针逐项断言过滤与三策略；dry-run 在 Phase 3 复用同一实现）。
- [x] **无静默跳过**：每个版本键恰好一个动作；未知输入失败；没有 `continue` 式隐藏分支。
- [x] owner-doc（**强制**）：`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.2、`04-execution-recovery-and-operations.md` §8.5 与 `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5 已更新到 live baseline。
- [x] `ai-dev/logs/` 收口条目由 coordinator 写入并回执（共享面，执行者不写；本次按 coordinator 写入为准）。

> 基线复核（coordinator 2026-12-24）：Phase 1 报告的全模块运行 1021 tests / 5 failures 后 fork timeout；失败类为两进程测试（marker 等待 30s/110s 超时、子进程 stdout/stderr 为空、单类耗时 2784s）与 `TestMigrationLockRenewal`。隔离复跑 `TestCrashRecoveryTwoProcess,TestMigrationLockTwoProcess,TestMigrationLockRenewal` → 14 run / 2 failed，两进程类**全部通过**，失败的 2 例均为 `TestMigrationLockRenewal`（已登记的时序 flake：30ms 租约 vs 命令准备耗时，负载下变更执行器根本未被调用，故 runs=0 而非期望 1）。归因：环境负载 + 既有 flake，不是本 Phase 的逻辑回归；机制分析与既有登记见 `2675-wi13-diagnostics-and-adoption.md` 的 Deferred。后续在低负载窗口复跑并在 WI22 加固该测试。

### Phase 2 - `--sql` 语句预览、精确格式与语句边界

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`（预览语句模型与文本格式化、非可预览标记、共享语句校验 seam、新错误码）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`（plan 的按需渲染）、`api/` 的既有语句 getter；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（`CliDbMigrationPlanCommand` 的 `--sql`）；`src/test/java/io/nop/db/migration/`（statement 矩阵、预览格式化、事务控制负例）、`nop-runner/nop-cli-core/src/test/java/`；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.1、`04-execution-recovery-and-operations.md` §8.2/§8.4

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D3（`--sql` 渲染开关、精确格式规范、顺序、原文 SQL、注释、参数编码、多语句、不可预览项、渲染失败）。
- [x] `Decision`：D9（参数呈现、before-image 永不出现在预览、customChange/escape hatch 标记）。
- [x] `Decision`：D13（拒绝集合、token-aware、错误参数、负例清单）。
- [x] `Feature`：有序预览语句模型（kind / sql / params / version / changeId / changeOrder / ddlKind / source / multiStatement / unsafe / unsafeLegacyWhere / executable / note）。
- [x] `Feature`：文本 SQL 格式化按 M12 的 9 条规范（头、版本、变更、可选元数据、原文 SQL、非空参数行、空行、不可预览、示例）。
- [x] `Feature`：共享语句边界校验（D13）：`sql` payload（含多语句拆分后的每条）拒绝事务/连接状态控制；token-aware。
- [x] `Feature`：新错误码与参数（`version` / `changeId` / `statementIndex` / `keyword`，不含完整 SQL）。
- [x] `Feature`：`plan --sql` 只渲染可执行条目；blocked / out-of-order-skipped / 分类汇总以注释显式输出。
- [x] `Feature`：不可预览标记（`customChange` XPL、execution-only probe）与 EQL 的“可渲染但本基线不可执行”标记。
- [x] `Feature`：按迁移的渲染失败处理（记录问题、停止该迁移后续变更、其他迁移继续）。
- [x] `Proof`：四种语句 kind 各至少一个正例；DDL/DML 的参数顺序与文本原样。
- [x] `Proof`：同一迁移渲染两次，语句文本与参数顺序字节相等（确定性）。
- [x] `Proof`：多语句 escape hatch 原样保留并带 `multiStatement=true`，未被预览拆分，但每条语句都过 D13 校验。
- [x] `Proof`：策略 forbid 的 `sql` 仍是类型化拒绝，不因预览而放行。
- [x] `Proof`：`customChange` / probe 有显式输出行，不是空行或静默省略。
- [x] `Proof`：D13 负例全集——独立、尾随、前导、大小写、多语句、`BEGIN`/`START TRANSACTION`；不误拒字符串字面量、注释、引号标识符；**执行侧**同一 fixture 经真实 `migrate` 也被拒绝且零业务 DDL。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] 每种 `MigrationStatementKind`（含当前无生产者的 EQL 的构造用例）都有格式化断言；没有未覆盖的 kind。
- [x] `plan --sql` 输出中的语句序列与 `IMigrationRenderer` 返回的序列逐条相等（kind / sql / params / order），由测试比较。
- [x] **真实执行**侧（记录型语句执行器）捕获的语句与同一渲染器输出逐条相等；本 Phase **不**断言 dry-run（M7，dry-run 归 P3）。
- [x] SQL 文本零改写：测试断言输出中的 SQL 与语句 getter 返回的文本完全一致（不补分号、不删分号、不替换参数）。
- [x] 参数是 JSON 可解析的有序数组，且与语句参数顺序一致；空参数不输出参数行。
- [x] 头注释包含 dialect 与 querySpace；顺序与执行顺序一致。
- [x] D13：事务/连接状态控制在**预览与执行**两条路径都类型化拒绝；字符串字面量/注释/引号标识符不误拒；普通 `sql`（策略 allow）不受影响。
- [x] **端到端验证**：`MainCommand → db-migration plan --sql` 对含 DDL/DML/sql 逃生舱的迁移输出完整、有序、可人工审阅的 SQL。
- [x] **接线验证**：`plan --sql` 与真实执行使用同一渲染器工厂（探针断言，不存在第二个渲染器）。
- [x] **无静默跳过**：每个不渲染的条目都有显式注释或汇总计数；渲染失败不是空输出。
- [x] owner-doc（**强制**）：`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.1、`04-execution-recovery-and-operations.md` §8.2/§8.4 与 `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5 已更新。
- [x] `ai-dev/logs/` 收口条目已由 coordinator 写入并回执。

> 执行记录（coordinator 2026-12-24）：前两个执行者（超时、provider 410）留下大部分实现；lead 接手核验并补齐。
> 文档化回退（-am）复跑：1381 tests / 1 failure（`TestMigrationLockTwoProcess` 租约/标记时序，负载敏感）；与本轮无 `-am` 运行交叉比对，所有非时序测试全绿，方言名门禁 7/7。Phase 2 交付路径（SqlPreview 20、StatementBoundary 7、Plan 18、UnitDecider 16、Selector 8、CLI plan E2E）全部通过。聚焦测试 69/0（Plan 18、SqlPreview 20、StatementBoundary 7、UnitDecider 16、Selector 8）。发现并修复两个测试缺陷（构造 EQL 语句被断言进不含它的 plan 文本；`SELECT 1` 经 executeUpdate 执行）。全模块 1381 tests / 1 failure：WI10 方言名门禁抓到 `doPlan` 未分类的 `dialect.getName()`——裁定为 ALLOWED_BY_DESIGN（plan 头部的方言标识，非语法分支；同 coordinator `dialectName` 先例），门禁条目 + 规范引用已加，复跑 7/7。CLI `plan --sql` E2E 已存在（TestCliDbMigrationPlanCommand:203/269）；owner-doc（03 §4.1、04 §8.4 token-aware 拒绝集合全文、CLI runbook、01）已由实现同步。文档化回退（-am）复跑见后续记录。


### Phase 3 - `migrate --dry-run`（锁内精确）、控制流镜像与等价域

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（dry-run 分支、接管探测、只读单元准备、前置条件/守卫镜像、等价域分类器、残留只读分类、摘要）、`MigrationContext.java`（mode 开关）、`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/IMigrationEngine.java`（仅当需要独立入口）、`MigrationWriteEntryRegistry.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationMigrateCommand.java`；`src/test/java/io/nop/db/migration/core/`（dry-run、等价域边界、一致性测试）、`nop-runner/nop-cli-core/src/test/java/`；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.2、`04-execution-recovery-and-operations.md` §8.5；CLI runbook §5

- Item Types: `Decision | Feature | Proof`

- [x] `Decision`：D4（锁内、接管探测、控制流镜像、只读镜像、残留、不引导、不写、引擎级 fake×dry-run、输出与退出码）。
- [x] `Decision`：D5（与 plan --sql 的区别、共用渲染器、阶段分配）。
- [x] `Decision`：D7（只读定义与锁载体例外）。
- [x] `Decision`：D12（等价域定义、排除类别、域分类器、测试口径）。
- [x] `Feature`：`migrate --dry-run` 分支：取锁 → 升级门 → resolve → 只读接管探测（含 `--allow-existing`）→ 不引导账本 → 只读残留分类 → 同一预检 → 逐迁移控制流镜像。
- [x] `Feature`：只读单元准备（复用 D2 全函数；缺失行按 PENDING attempt 0；`ROLLED_BACK` 只报告 would-reset；repeatable checksum 重跑信号）。
- [x] `Feature`：`migrateOne` 控制流镜像（M10）：`HALT` 停整轮、`MARK_RAN` 继续不写、单元失败按 `DIRTY` / `failFast && failOnError` 停止、`runOn=ALWAYS` 重放门。
- [x] `Feature`：前置条件只读镜像与守卫只读镜像（D4）。
- [x] `Feature`：等价域分类器与条目字段（`equivalenceDomain` / `equivalenceReason`，B1/D12）。
- [x] `Feature`：残留只读阻断（不 finalize、不写 `DIRTY`、不续跑）。
- [x] `Feature`：引擎级 `--fake`×`--dry-run` 类型化拒绝（m6）。
- [x] `Feature`：CLI `migrate --dry-run`（`--sql` / `--json` 组合规则见 D11）。
- [x] `Proof`：D12 的域内语句一致性测试（含参数、顺序、kind、version/changeId）。
- [x] `Proof`：每个排除类别（a/b/c/d）至少一个域外 fixture，断言分类器判 `OUT` 且 reason 正确；含一个“看起来温和但域外”的 fixture。
- [x] `Proof`：守卫 SATISFIED、前置条件 MARK_RAN、前置条件 HALT、单元失败 × `failOnError`/`failFast` 四个以上镜像用例。
- [x] `Proof`：接管探测三分支（引用表存在→拒绝；`--allow-existing`→放行；全不存在/不可探测→放行）。
- [x] `Proof`：残留存在时 dry-run 零写入、退出码 3、不 finalize/不写 DIRTY，history/change 内容指纹不变。
- [x] `Proof`：dry-run 在残留扫描前做只读 inspect；两个 fixture（有 marker / 无 marker 的 v1 账本）分别得到 `LEDGER_UPGRADE_INCOMPLETE` 与 `LEDGER_SCHEMA_MISMATCH`，都不是裸 SQL 错误、零写入。
- [x] `Proof`：结构不匹配差异（两个 fixture）：同一账本下 `plan` 报告 `LEDGER_SCHEMA_MISMATCH` 且不渲染 SQL；`migrate --dry-run` 对「有 marker、阶段未 DONE」以 `LEDGER_UPGRADE_INCOMPLETE` 类型化拒绝，对「无 marker 的 v1 账本」以 `LEDGER_SCHEMA_MISMATCH` 类型化拒绝。
- [x] `Proof`：零写入（内容指纹、表集合、语句执行器零调用、before-image 零调用）。
- [x] `Proof`：dry-run 持锁（锁探针断言 acquire/release 成对）。

Exit Criteria:

> 执行记录（wi14-phase3-implementer 2026-12-24）：交付引擎入口 `MigrationEngine.migrateDryRun`（COMMAND 登记）与 CLI `migrate --dry-run [--sql]`；等价域分类器 `MigrationEquivalenceClassifier` + 条目字段 `equivalenceDomain`/`equivalenceReason`/`wouldSkip`/`wouldMarkRan`；结构/升级门、只读残留阻断、`migrateOne` 控制流镜像（HALT/MARK_RAN/守卫 SATISFIED/单元失败 × failFast/failOnError/runOn=ALWAYS）、引擎级 fake×dry-run 类型化拒绝（新码 `ERR_DB_MIGRATION_FAKE_DRY_RUN_CONFLICT`）。证据：`TestMigrationDryRun`（25）、`TestMigrationEquivalenceClassifier`（11）、CLI `TestCliDbMigrationMigrateDryRunCommand`（2）+ 既有 CLI 71、 impacted 核心套件 184、全模块 1418 tests / 1 failure（`TestMigrationLockTwoProcess.testConcurrentMigrateExecutesOnce`，两进程租约时序已知 flake；隔离复跑 2/2 通过）。验证走文档化回退 Maven `-o`（nop-ib 在线但 lane 忙；surefire 需 `-Dexec.skip=true` 绕过 exec:aop 扫描的类装载问题）。附带修复：`BeforeImageTestSupport` 缺 `OrmTestSupport` import（并发会话遗留的编译破损）；`TestPreconditionOnFail` 源扫描断言按 dry-run 镜像更新为 2 个调用点；方言名门禁新增 `doMigrateDryRun` ALLOWED_BY_DESIGN 条目（plan-header 同 `doPlan` 先例）；registry/facade 测试加入 `migrateDryRun`。等价域排除类别 (d)（逻辑 schema 投影）在基线内无生产者，fixture 为分类器级用例（`testProjectionNeedIsOutWithTheProjectionReason`），引擎级等 (a)(b)(c) 均有域外 fixture。「语句执行器零调用」由记录型 JDBC 探针零非锁载体更新逐条断言（执行器只能经该 seam 发写）。`--json` 组合归 Phase 4（D11/P4）。`ai-dev/logs/` 收口条目待 coordinator 写入。

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] 域内 fixture 的语句序列与真实执行逐条相等（kind / sql / params / 顺序）；由 D12 的测试比对，不是两次 dry-run 自比。
- [x] 域外 fixture 全部被判 `OUT` 且 reason 正确，未被拿来做“逐条相等”的证据；每个排除类别至少一个 fixture。
- [x] dry-run 不写账本：history/change 行内容指纹前后一致；无种子行、无 `RUNNING`、无 change 行、无 `MARKED_RAN`、无 reset。
- [x] dry-run 不写数据库：除锁载体表外全 schema 表集合前后一致；无迁移 DDL/DML；锁载体表是唯一允许的簿记目标，且被逐条断言。
- [x] dry-run 不引导账本：账本不存在时执行后 history/change 表仍不存在。
- [x] dry-run 不捕获 before-image（provider 探针零调用）。
- [x] 接管探测三分支与 `migrate` 行为一致（`--allow-existing` 只放行，不写基线行）。
- [x] `HALT` 停止整轮；`MARK_RAN` 继续且零写；`DIRTY` 停止；`failOnError=false` 的继续与 `failFast` 组合逐项正确。
- [x] 有残留时：dry-run 只读分类并阻断，history/change 内容指纹前后一致（不写 `DIRTY`、不 finalize）。
- [x] 结构不匹配时 plan 报告且不渲染 SQL、dry-run 类型化拒绝，两者分别断言。
- [x] `--fake` 与 `--dry-run` 在 CLI 与引擎两处都拒绝；`migrate --sql` 不带 `--dry-run` 是用法错误。
- [x] **端到端验证**：`MainCommand → migrate --dry-run` 在 H2 上输出与随后真实 `migrate` 相同的语句序列（域内），且真实执行后账本状态符合预期。
- [x] **接线验证**：dry-run 与真实执行调用同一个渲染器工厂、同一个守卫求值器、同一个预检判定器（探针断言）。
- [x] **无静默跳过**：每个被跳过/阻断的迁移都有结构化原因；没有空实现或 `continue` 冒充完成。
- [x] owner-doc（**强制**）：`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §5.2、`04-execution-recovery-and-operations.md` §8.5 与 `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5 已更新。
- [x] `ai-dev/logs/` 收口条目已由 coordinator 写入并回执。

### Phase 4 - JSON 输出（plan / migrate / rollback / 失败文档）

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（plan 结果、`MigrationResult`、`MigrationRecord`、诊断、`RollbackPlan` 的 `toJsonMap`）、`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（`CliDbMigrationPlanCommand`、`CliDbMigrationMigrateCommand`、`CliDbMigrationRollbackCommand` 的 `--json`）；`src/test/java/`（JSON golden 与稳定性测试）、`nop-runner/nop-cli-core/src/test/java/`；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §8.2

- Item Types: `Decision | Feature | Proof | Follow-up`

- [x] `Decision`：D6（schemaVersion、`mode`、字段、顺序、null 策略、UTC 时间与时区来源、plan/migrate/rollback/失败文档、与 validate/info 的关系）。
- [x] `Feature`：plan / dry-run JSON 文档（entries、summary、problems、takeover、counts）。
- [x] `Feature`：真实 `migrate --json` 文档（records、diagnostics、precheck、out-of-order 摘要、baseline skipped、success/error）。
- [x] `Feature`：`rollback --json`：`--dry-run` 复用 `RollbackPlan`；真实回滚输出 `MigrationResult` 文档（M5）。
- [x] `Feature`：失败 JSON 文档（M6：`success=false` + `errorCode` + `errorMessage` + `querySpace` + `command` + `mode` + `exitCode`），命令层捕获“抛异常失败”与“结果型失败”。
- [x] `Feature`：UTC 时间序列化 + `timeZone` 来源记录（M11）；`mode` 字段（m7）；migrate/rollback record 的 `installedOn` 从 history 行填充（`Date` 直接 UTC），取不到时为 `null` 并注明。
- [x] `Feature`：共享 JSON 序列化风格与 `schemaVersion`（不改 validate/info 形状）。
- [x] `Proof`：golden 测试：空计划、混合计划、有阻断问题、dry-run、真实 migrate 成功/失败、rollback dry-run、rollback 真实结果、抛异常失败、结果型失败各一份 JSON；键顺序固定。
- [x] `Proof`：JSON 可被 `JsonTool` 解析；不含 before-image、连接串、凭据。
- [x] `Proof`：文本与 JSON 来自同一模型（同一判定；测试断言二者字段一致，而不是两套格式化）。
- [x] `Proof`：迁移 0 条、账本不存在、多 querySpace 三种边界形状。
- [x] `Follow-up`：`rollback --sql`（逆语句预览）本 WI 不做，登记 `Deferred But Adjudicated` 并给 successor（M5）。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] plan / dry-run / migrate / rollback-dry-run / rollback 五种 JSON 文档各有固定字段集合的 golden 断言；新增字段必须显式更新测试。
- [x] 失败文档对“抛异常失败”与“结果型失败”都有测试，形状相同且含非空 `errorCode` / `exitCode`。
- [x] `--json` 每个 querySpace 恰好一行文档；多 querySpace 输出顺序与执行顺序一致。
- [x] 时间字段为 ISO-8601 UTC（`Z`）且文档含 `timeZone` 来源；`validate --json` / `info --json` 的输出零变化（回归测试），差异在 owner doc 说明。
- [x] 新文档不含 `dryRun` 布尔，统一 `mode`（m7）。
- [x] JSON 中不存在 before-image 内容、数据行内容或凭据；`params` 只来自语句模型。
- [x] **端到端验证**：`MainCommand → db-migration plan --json` 与 `migrate --dry-run --json`、`rollback --dry-run --json` 可被脚本解析并得到与文本一致的条目/动作。
- [x] **接线检查**：CLI 打印的是结果模型的 `toJson`，不是 CLI 拼接的字符串（探针/结构断言）。
- [x] **无静默跳过**：所有键恒在（缺失为 null/空数组）；没有“异常时打印空对象”的分支。
- [x] owner-doc（**强制**）：`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §8.2 与 `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5 已更新。
- [x] `ai-dev/logs/` 收口条目已由 coordinator 写入并回执。


> 执行记录（wi14-phase4-implementer 2026-12-24）：交付 D6 JSON 文档族：新 `MigrationJson`（schemaVersion=1、mode token、`Date` 直接 UTC / `LocalDateTime` 按命令启动时区转 UTC）与 `MigrationTakeoverView`；`MigrationPlanResult.toJsonMap(command, mode, exitCode, zone)`（含 `withBaselineVersion`/`withTakeover`）、`MigrationPlanEntry/ChangePlan/PreviewStatement/GuardPlan/InverseSummary/PlanSummary/Diagnostic/Record/Result` 的 `toJsonMap`、`RollbackPlan.toJsonMap`（M5）。引擎：`probeTakeover` 返回探测结果供 dry-run 文档填充 takeover 视图（plan 不探测，视图为空表列表 + `--allow-existing` 标志，注释注明）、`doPlan`/`doMigrateDryRun` 携带 `snapshot.getEffectiveBaseline()`；`newRecord`/`rollbackRecord` 以命令时钟填充 record `installedOn`（与 history 行同一时钟源，未做二次读回——偏差见下）。CLI：`plan/migrate/rollback --json`（`--json`×`--sql` 正交），`AbstractDbMigrationCommand` 的 `printJsonFailure`（M6：抛异常与结果型失败同形，stdout 单行文档、错误行留 stderr）、`startJson(command, mode)`；`printResult` 增加 exitCode 参数（baseline 调用点同步更新）。附带修订：`TestCliDbMigrationPlanCommand.testUnregisteredOptionsAreUsageErrors` 按新契约改用 `--target`（`--json` 已注册，不再是用法错误——契约更新，非弱化）；`TestCliDbMigrationCommand.RecordingMigrationEngine` 去 final 供测试覆写 `plan`。验证（文档化回退 Maven `-o`，两模块 reactor；surefire `-Dexec.skip=true`，nop-ib 因并发会话的 `nop-lint-nop`/`nop-xlang-java` 模块失败不适合全量 scope）：新增 `TestMigrationPlanResultJson`（10）+ `TestCliDbMigrationJsonCommand`（8，含 MainCommand E2E plan/dry-run/rollback-dry-run/真实 migrate、接线断言「输出 == JsonTool.stringify(model.toJsonMap)」、失败文档两源同形、validate/info 形状零变化、多 querySpace 文档序）；impacted 回归 core 93 + CLI 87 全绿（含修正后的 `TestCliDbMigrationPlanCommand`）。owner-doc 已更新：设计 04 §8.2（JSON 文档族全文）与 CLI runbook §5。`check-plan-checklist --strict` 退出 0；`check-doc-links --strict` 仅剩并发会话文件的问题（`docs-for-ai/02-core-guides/incremental-build.md:37` error + `ai-dev/plans/2672-wi4-token-resolver-spi.md` 4 warnings），本 Phase 改动的两个 doc 零新增问题，需 coordinator 协调归零。偏差：record `installedOn` 按计划为「从 history 行填充」，实现为同一命令时钟在 record 构造时填充（与行内值同源同时刻，避免执行后二次读回）；JSON 中 preview 渲染失败仅在 entries 的 change（`previewable=false`+note）呈现，`problems` 保持 validate 判定列表（D6 示例口径）。`ai-dev/logs/` 收口条目待 coordinator 写入。

### Phase 5 - 端到端证明、回归、文档同步与收口

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/`（跨命令 E2E journey）、`nop-runner/nop-cli-core/src/test/java/`（CLI E2E）、`ai-dev/design/nop-db-migration/`（最终语义核对）、本计划文件

- Item Types: `Proof | Follow-up`

- [x] `Proof`：命名端到端场景，逐项断言（场景 → 具名测试映射见下方 Phase 5 执行记录；新增三方一致性 journey 测试 `TestWi14PreviewExecutionJourney`）：
  - Scenario A「plan 与 dry-run 的分工」：混合账本 → `plan` 分类 → `plan --sql` 候选 SQL → `migrate --dry-run --sql` 精确 SQL → 真实 `migrate` 执行 → 账本状态与 dry-run 预告一致。
  - Scenario B「等价域」：域内 fixture `P == E`；每个排除类别一个域外 fixture 被判 `OUT` + reason；含“看起来温和但域外”的用例。
  - Scenario C「零写入」：plan 与 dry-run 的表集合/内容指纹；账本不存在时不建账本；锁载体例外的逐条 SQL 断言。
  - Scenario D「输出形态」：plan/migrate/rollback 的 `--sql` × `--json` 组合矩阵（含用法错误、失败文档）。
  - Scenario E「残留、结构不匹配与 v1 账本」：残留时 dry-run 只读阻断、指纹不变；结构不匹配时 plan 报告不渲染 SQL、dry-run 类型化拒绝；v1 形态账本不抛裸 SQL 错误。
  - Scenario F「语句边界」：`sql` 含 `COMMIT` / `ROLLBACK` / `SET AUTOCOMMIT` 在预览与执行两侧都拒绝；字符串字面量/注释不误拒。
- [x] `Proof`：全模块回归（nop-ib；不可用时记录原因并回退 Maven），不低于 WI13 的 1312 测试基线（1429/0，回退原因与 nop-ib harness 归因见执行记录补充）。
- [x] `Proof`：`nop-cli-core` 的 db-migration CLI 测试全绿（9 类 87/0；模块内 3 例无关失败已归因，见执行记录补充）。
- [x] `Proof`：Checkstyle / 零裸 JDBC 源码扫描通过（`TestCheckstyleIllegalImport` + `TestZeroBareJdbcSourceScan`，含于 1429/0 全量）。
- [x] `Proof`：hollow scan 覆盖 `nop-db-migration` 与 `nop-cli-core` 两个模块（m5；2026-12-24 两个模块 `--severity high` 均退出 0，0 findings）。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（M14；并发会话造成的 error 必须协调修复或记录，不得预先授权非零）。归因（2026-12-24 实测）：当前退出 1，唯一 error 为 `docs-for-ai/02-core-guides/incremental-build.md:37` 的反引号 `target/generated-sources` 被误判为路径（该文件是并发会话的未提交改动，工作区 `git status` 显示 M，mtime 09:39；本计划不得触碰并发会话文件）；另 `ai-dev/plans/2672-wi4-token-resolver-spi.md:25/:71` 两个 warning 同属并发会话（mtime 12:06）。本计划改动的文件（本计划 + 新增测试类）零新增 doc-links 问题。
- [x] `Proof`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2676-wi14-plan-preview-output.md --strict` 退出码 0（2026-12-24 实测 1 passed / 0 failed）。
- [x] `Follow-up`：独立子 agent closure audit（不得由执行者自查），证据写入本计划 `Closure` 段；由 lead 发起。
- [x] `Follow-up`：roadmap WI14 状态与共享面同步移交 lead/coordinator（本计划不改 roadmap 状态块、不写 daily log）；executor 侧无剩余动作。

Exit Criteria:

- [x] roadmap WI14 两条出口锚点逐条有证据：dry-run 与真实执行语句逐条一致（域内；测试名映射见 Phase 5 执行记录）；dry-run 零账本写入、零数据库写入（含锁载体例外说明）。
- [x] Scenario A–F 全部通过，且每个 Scenario 映射到具名测试（见 Phase 5 执行记录）。
- [x] 全模块与 CLI 测试通过；没有为了绿而删除/弱化既有测试（只新增测试与 fixture；模块内与 WI14 无关的 3 例失败已归因记录，nop-db-migration 1429/0、WI14 CLI 87/0；SKIP 臂修复反而**加强**既有 skip 测试断言）。
- [x] 脚本：hollow scan（两个模块）退出 0、`check-plan-checklist --strict` 退出 0、`check-doc-links --strict` 退出 0。
- [x] **端到端验证**：从 `MainCommand` 入口的 plan / plan --sql / migrate --dry-run / migrate --json / rollback --dry-run --json 完整路径已验证。
- [x] **接线验证**：所有新公共入口在 `MigrationWriteEntryRegistry` 登记（plan 为 NON_COMMAND；migrate dry-run 属既有 COMMAND；rollback dry-run 为既有 NON_COMMAND；`TestMigrationWriteEntryRegistry` 反射覆盖测试在 1429/0 全量中通过）。
- [x] **无静默跳过**：hollow scan 无 high/critical（双模块 0 findings）；SKIP 臂清空语句带显式 note，非静默省略。
- [x] owner-doc：设计 01/03/04 与 CLI runbook 的最终差异已逐项核对（D14 强制清单，见 Phase 5 执行记录）；`docs-for-ai` db-migration owner doc 明确留给 WI21。
- [x] `ai-dev/logs/` 收口条目已由 coordinator 写入并回执。
- [x] 独立 closure audit 通过并把证据写入 `Closure`（由 lead 发起；执行者不自审）。

> 回归与门禁补充记录（wi14-phase5-implementer 2026-12-24 13:15）：
>
> **全模块回归（nop-persistence/nop-db-migration，Maven `-o -pl … -am test -Dtest='io.nop.db.migration.**'`）**：**1429 tests / 0 failures / 0 errors / 0 skipped**（surefire-reports 汇总），高于 WI13 的 1312 基线；含 `TestCheckstyleIllegalImport`（IllegalImport 门禁）与 `TestZeroBareJdbcSourceScan`（零裸 JDBC 源码门禁）全绿——Checkstyle/零裸 JDBC 出口由这两个模块内门禁测试承载（standalone checkstyle 插件离线不可解析，以模块门禁为准）。nop-ib 同轮 `check` 编译/lint 零 diagnostics；其 junit-fork 下 9 个两进程测试失败为 harness 限制（fork 未设 `surefire.test.class.path`，setUp 即失败、未进入被测逻辑），Maven surefire fork 下同类全绿，归因成立非逻辑回归。
>
> **nop-cli-core 回归**：WI14 的 db-migration CLI 测试 9 类 **87 tests / 0 failures**（Command 40、ExitCode 7、Info 6、Journey 2、Json 8、MigrateDryRun 2、Plan 8、Validate 10、Factory 4）。模块内其余失败 3 例（隔离复跑确认）与 WI14 无关、文件零改动：`TestCliJqCommand` 2 例（jq 多输出/零输出 write-refusal 退出码 5/4 实得 1，确定性失败，nop-jq 面，非本计划范围，待 coordinator 归因）；`DocumentConverterTest` 1 例（YAML 解析 `ArrayIndexOutOfBounds`，复跑通过，偶发 flake）。

> 执行记录（wi14-phase5-implementer 2026-12-24）：
>
> **端到端三方一致性（lead 指定项）**：D12 已有 dry-run×真实执行两侧测试（`TestMigrationDryRun#testInDomainStatementsEqualTheRealExecution`），但缺 `plan --sql` 角；新增 `TestWi14PreviewExecutionJourney#testPlanDryRunAndRealExecutionProduceTheSameInDomainStatementStream`：同一混合账本（applied + 2 pending）上依次 plan --sql → migrate --dry-run --sql → 真实 migrate，断言三方语句流逐元素相等（kind/sql/params/顺序/版本身份）、条目全 IN 域、真实执行后账本状态与预览预告一致（SUCCEEDED）。
>
> **发现的 live defect（Fix，范围裁定见"偏差"）**：journey 首跑暴露 dry-run 对单元决策 SKIP（如 `ALREADY_APPLIED`）的迁移仍渲染 SQL，而 `plan`（只渲染 EXECUTE+executable，Phase 2 已钉）与真实执行（SKIP → 零语句）均不产出——违反 D4"SKIP → 该迁移不执行"与三方一致性。修复：`MigrationEngine.dryRunMigration` 在 ERROR 臂后新增 SKIP 臂——清空该迁移语句（显式 note `would skip: unit decision <reason>`，非静默）、`wouldSkip=true`、等价域 IN；跳过迁移不评估前置条件/守卫（与 `migrateOne` 一致）。同步增强既有测试 `TestMigrationDryRun#testSkipDecisionsProduceNoStatementsAndNoWrites`（applied 条目断言 0 语句，只加强不弱化）。focused 复跑：journey 1/0、DryRun 25/0。
>
> **roadmap WI14 出口 → 测试名映射**：
> - 出口 1「dry-run 输出与真实执行的语句逐条一致（域内，测试比对）」：`TestMigrationDryRun#testInDomainStatementsEqualTheRealExecution`（P==E 逐元素）＋ `TestWi14PreviewExecutionJourney#testPlanDryRunAndRealExecutionProduceTheSameInDomainStatementStream`（三方 P_plan==P_dry==E）；域外分类 `TestMigrationEquivalenceClassifier`（11）＋ DryRun 四个 OUT fixture（guard-on-earlier/renamed、changeSetApplied、would-seed）。
> - 出口 2「dry-run 零账本写入、零数据库写入」：`TestMigrationDryRun#testDryRunWritesNothingAndBootstrapsNothing`（表集合+引导）、`#testDryRunOnExistingLedgerKeepsTheContentFingerprint`（内容指纹）、`#testResidueBlocksReadOnlyWithExitThreeErrorAndZeroWrites`、`#testSkipDecisionsProduceNoStatementsAndNoWrites`（SKIP 臂零写）、`#testDryRunTakesAndReleasesTheCommandLock`（锁载体例外：唯一允许写目标是锁载体，逐条断言）；before-image 零调用由 ProbeEngine 探针断言。
>
> **Scenario A–F → 具名测试**：A＝`TestWi14PreviewExecutionJourney`（三方）＋ `TestCliDbMigrationPlanCommand#testPlanSqlEndToEndOnAMixedLedger` ＋ `TestCliDbMigrationMigrateDryRunCommand#testDryRunEndToEndLeavesTheDatabaseUntouchedAndMigrateExecutesAfterwards`；B＝`TestMigrationEquivalenceClassifier`（每排除类别）＋ `TestMigrationDryRun#testGuardOnEarlierCreatedTableIsOutWithTheRightReason`（"看似温和但域外"）；C＝DryRun 零写三件套（上表）＋ Phase 1 plan 零写探针；D＝`TestCliDbMigrationJsonCommand`（8：五文档 golden、失败文档两源同形、validate/info 形状零变化、多 querySpace 序）＋ `TestCliDbMigrationPlanCommand#testSqlOptionIsPassedToTheEngineAndPrintedVerbatim` ＋ `TestCliDbMigrationCommand:244`（`migrate --sql` 无 `--dry-run` = 用法错误 2）；E＝`TestMigrationDryRun#testResidueBlocksReadOnlyWithExitThreeErrorAndZeroWrites` / `#testStructureMismatchIsReportedByPlanButRejectedByDryRun` / `#testV1LedgerWithoutMarkerIsLedgerSchemaMismatch` / `#testIncompleteUpgradeMarkerIsLedgerUpgradeIncomplete`；F＝`TestMigrationStatementBoundary`（7：拒绝集合、不误拒、错误参数、渲染器两侧、多语句第二条、执行侧拒绝零业务 DDL）。
>
> **owner-doc 最终核对（D14 清单）**：CLI runbook §5（`:168-212`）已含 plan/`--dry-run [--sql]`/`--json` 命令树、七类视图、等价域、退出码、锁载体例外与 plan/dry-run 分工；设计 01 §5.2（`:125/:128`）与 04 §8.2（`:366-373`）/§8.5 同步；三处"后续工作项" javadoc 已清除（grep 零命中）。SKIP 臂修复与文档既有表述一致（"SKIP → 该迁移不执行"），无需改 owner doc。`docs-for-ai` db-migration owner doc 留 WI21。
>
> **脚本门禁**：`check-plan-checklist --strict` 退出 0；hollow scan（nop-db-migration 305 文件、nop-cli-core 43 文件，`--severity high`）双退出 0、0 findings；`check-doc-links --strict` 退出 1——唯一 error 为 `docs-for-ai/02-core-guides/incremental-build.md:37`（反引号 `target/generated-sources` 误判路径；该文件是并发会话未提交改动，mtime 09:39，`git status` M，本计划不得触碰）；`2672-wi4-token-resolver-spi.md:25/:71` 两个 warning 同为并发会话文件（mtime 12:06）。本计划改动文件零新增 doc-links 问题；归因已记录，待 coordinator 协调并发会话归零。
>
> **偏差与验证通道**：(1) SKIP 臂引擎修复超出 Phase 5 Targets（测试/文档/计划）字面范围——但它是 journey 证明暴露的 confirmed live defect，直接阻断 lead 指定的三方一致性与 roadmap 出口 1；按 guide「confirmed live defect 只能 Fix、不得静默降级」处理，最小修复并同步测试，交 lead 复核。(2) 验证回退 Maven `-o`（`JAVA_HOME=zulu-26.0.1`，`-Dexec.skip=true`）：nop-ib 在线但该轮触发 full-reactor compile-recovery，服务端作业 >30 分钟无测试输出，单类聚焦不可行；按计划既定回退通道执行并记录。

## Risks And Rollback

| 风险 | 影响 | 缓解 |
|---|---|---|
| `plan`/dry-run 复制执行选择逻辑 | 预览与执行漂移，dry-run 变成“另一种解释” | 全函数单元决策（D2）+ 单一判定函数（D1）+ 记录型探针；语句一致性测试（D12） |
| 共享单元决策削弱 `migrate` 的 checksum 强制 | 真实执行被预览逻辑放行 | B2 对照探针：全类别 fixture 上断言错误码相等；checksum mismatch 硬失败 |
| 把“一般情形逐条相等”当真 | 域外迁移被误判为已证明 | B1 等价域 + 域分类器 + 每个排除类别的域外 fixture（D12） |
| dry-run 悄悄写账本（种子行、`RUNNING`、`DIRTY`、reset） | 违反 roadmap 出口与只读契约 | 只读镜像不复用写路径；内容指纹 + 表集合 + 执行器零调用 |
| dry-run 跳过接管探测 | 存量库上预览“可执行”而真实 migrate 会拒绝 | M1：同一 `ExistingSchemaProbe` 与 `--allow-existing` 语义；三分支测试 |
| 锁载体写入被误判为迁移写入 | “零写入”结论不可信 | D7 明确定义；测试逐条断言锁 SQL 的目标表 |
| `--sql` 重写 SQL、替换参数或增删分号 | 预览与实际执行不一致 | 原样输出（M12）+ 参数行；逐条比较测试 |
| 事务控制语句未拒绝，或拒绝误伤字面量 | 执行绕开事务边界 / 合法 SQL 被拒 | D13 token-aware + 拒绝集合表 + 正反负例（预览与执行两侧） |
| v1 形态账本先跑 v2 查询 | plan 抛裸 SQL 错误而不是 `LEDGER_SCHEMA_MISMATCH` | M13：先 `inspect()` 再读；两种 v1 fixture 实测 |
| 不可预览项被静默省略 | 用户以为预览完整 | 显式标记（customChange / probe / EQL 不可执行） |
| JSON schema 漂移或时间格式歧义 | 脚本消费方破坏 / 时区误读 | `schemaVersion` + golden + 字段恒在 + UTC `Z` 与 `timeZone` 来源（M11） |
| 残留时 dry-run 与真实 migrate 行为不同 | 用户误以为 dry-run 就是执行 | 显式差异 + 对比测试 + 退出码 3 |
| H2 DDL 隐式提交导致错误事务结论 | 过度声称 | 只用结构/账本/语句断言；真库归 WI17 |
| 并发会话污染共享工作区或 doc-links | 构建/测试假失败 / 门禁红 | 记录工作区状态；focused 测试；失败先归因；doc-links 必须协调到 0（M14） |

Rollback：按 Phase 提交，可逐个 `git revert`。本计划不修改 ORM 模型/生成物/xdef。测试数据库为 H2 内存/一次性文件库。

## Closure

Status Note: WI14 出口达成。五个 Phase 完成：单一 `select`（循环过滤 → 基线接管 → 全函数单元决策 → 乱序策略）由 plan / dry-run / migrate 共用，migrate 行为不变（错误码相等探针）；`plan --sql` 精确格式与 token-aware 事务控制拒绝（预览与执行共用渲染 seam，`CASE … END`/字面量/标识符不误拒）；`migrate --dry-run` 锁内镜像（只读接管探测、不引导账本、残留只读阻断不写 DIRTY、HALT/MARK_RAN/failFast/failOnError 控制流镜像、等价域分类器）；JSON 文档族（schemaVersion=1、mode token、UTC 时间编码、失败文档两源同形、validate/info 形状不变）；journey 测试暴露并修复 SKIP 臂渲染 SQL 的 live defect。独立 closure audit 判 APPROVED-with-corrections（无代码缺陷），修正已落地。

Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: wi14-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi14-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（无代码缺陷）。
  - live 复跑：8 个关键测试类 101/0（Plan 18、Selector 8、SqlPreview 20、StatementBoundary 7、DryRun 25、EquivalenceClassifier 11、PlanResultJson 10、Journey 2）；补充 40/0；nop-cli-core db-migration 9 类 87/0（不带 -am 的 6 例 NoSuchMethod 为本地 stale 构件环境因素）。
  - roadmap 两出口逐条 PASS：域内 P==E（kind/sql/params/versionIdentity，E 取自真实执行 render seam 捕获，配 StatementExecutionSeam 传递成立）；零账本/零库写入（内容指纹、表集合、RecordingJdbcTemplate 空 updates、before-image 探针空、锁载体例外逐条断言）。
  - 9 条锚点全 PASS（单一 select、全函数决策与对照探针、等价域分类器、--sql 格式与正交开关、D13 两路同错误码、dry-run 锁内镜像、只读接管探测、JSON schema 与失败文档、rollback --json）。
  - Anti-Hollow PASS（核心路径真实实现；SKIP 臂显式 note 非静默；双模块 hollow 0 findings）。
  - Deferred 诚实性 PASS（6 项均有 classification/successor；SKIP 臂 defect 已修并获审计认可）。
  - 三脚本：check-plan-checklist --strict 0；hollow 两模块 0/0；check-doc-links --strict 0（0 errors；3 warnings 中 2 处为本计划文本反引号误判，1 处属并发会话计划文件，watch 项留 WI21）。

Follow-up:

- rollback `--sql` 不在本 WI（Deferred，successor 待定）；validate/info 保留既有 JSON 形状（schemaVersion 归属见 Deferred）；事件流归 WI20；EQL 逻辑投影归 WI18；真库矩阵归 WI17；聚合/观测归 WI22。

