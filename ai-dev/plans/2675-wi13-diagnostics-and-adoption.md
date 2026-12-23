# 2675 WI13 诊断与接管：validate / info / baseline / out-of-order / repair / fake

> Plan Status: completed
> Last Reviewed: 2026-12-24
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI13 行（`:44`）、依赖矩阵（`:95`）、WI13 详情（`:302-305`）、「平台复用表」（`:366-382`）、Rules（`:415-423`）；G-1（`:66`，已裁决 (a)）、G-6（`:71`，已裁决 (a)）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.1（`:210-227`）、§7.2（`:229-233`）、§7.3（`:235-239`）、§7.4（`:241-246`）、§7.5（`:248-256`）、§7.6（`:258-262`）、§8.2（`:295-313`）、§8.5（`:325-332`）；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §五（`:106-149`）、§六（`:151-235`）、§十（`:311-355`）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`
> Related: `2671-wi9-entry-wiring-and-schema-owner.md`（门面、CLI 壳、退出码；已交付）、`2668-wi8-failure-compensation-repair-entry.md`（repair 入口与恢复决策表消费；已交付）、`2667-wi7-checkpoint-recovery-decision-table.md`（恢复决策表；已交付）、`2674-wi12-preconditions-v2.md`（`MARK_RAN` 与 `MARKED_RAN` 账本语义；已交付）、`2673-wi11-inverse-registry-and-rollback.md`（rollback 选择器、baseline/fake 拒绝面、`rollback --fake` 的 successor；已交付）、`2662-wi2-ledger-bootstrap-checksum-state-machine.md`（账本引导/校验和/状态机；已交付）

## Purpose

把 `nop-db-migration` 从「`repair` 入口与恢复决策表已存在，但没有任何只读诊断命令，`validate`/`info` 的结果模型不存在，`baseline` / out-of-order / `fake` 只有账本列或错误提示里的“后续工作项”，`migrate` 的校验是逐迁移穿插执行而不是锁内预检」收口为：

- **`validate` 成立**：设计 04 §7.1 的 **13 个问题码**（12 个既有 + 本轮同步的 `EXISTING_SCHEMA_WITHOUT_LEDGER`）**+ 1 个 lead 裁定的非设计扩展码 `CHECKSUM_UNKNOWN`** 有唯一词表、严重级与判定来源；命令只读（不持整轮锁、不引导账本、不写任何行），文本与 JSON 输出同一结构化模型；`migrate` 在锁内用**同一个**判定器重新校验，遇阻断问题零执行。
- **`info` 成立**：设计 04 §7.2 的 12 个状态由「已解析迁移集合 × 账本」推导，不存储重复状态；未知账本 token 响亮失败，不当作任何已知状态。
- **`baseline` 成立**：写 `type=BASELINE` 的历史行（`MARKED_RAN` + `baseline=true` + `fake` 不为 true（保持 seed 的 null），不分配新的 APPLY attempt、不产生 change 行）；有效基线以下/等于基线的迁移视为已存在、不执行；非空 schema 且无账本时 `migrate` 默认拒绝，`baseline` 或显式 `--allow-existing` 是接管路径。
- **out-of-order 三策略成立**：`nop.db.migration.out-of-order = fail | ignore | execute`，缺省 `fail`；三策略在计划、执行、账本与 `info` 上有确定且互不静默的语义。
- **`repair` 与诊断对齐**：五个子动作（WI8 已交付）与 validate 问题码 / info 状态共享同一动作词表与决策表；CLI 面补齐且退出码确定。
- **`fake` 成立**：`migrate --fake` / `rollback --fake` 只写账本、不执行 SQL，要求显式参数与审计；与 checksum / baseline / validate 的冲突全部显式失败。

最终以「每个问题码都有构造用例」「baseline 接管存量库」「fake 与 checksum/baseline 冲突显式失败」三条 roadmap 出口锚点收口（`nop-db-migration-v2-roadmap.md:305`）。

Gate 输入：**G-1 已裁决 (a)**（账本 schema 由 ORM 模型拥有、history + change 两张表），**G-6 已裁决 (a)**（strict 缺省 + 按 location 显式 legacy 档）。本计划不重新裁决这两个门。

## Current Baseline

> **口径**：HEAD 工作区抽样实测（2026-12-23，Asia/Shanghai）。WI1–WI12 之后行号已多次漂移，且共享工作区可能有并发会话的未提交改动（本次抽样时 `nop-runner/nop-cli-core` 的 rollback/options 文件处于已修改未提交状态）。下列 `file:line` 是抽样值，**执行前必须用同一工作区、同一构建版本（nop-ib/Maven 实测）逐条复验并统一更新**，不得混用不同版本的行号。构建验证以 nop-ib 为准；若并发会话导致快路径不可用，按 AGENTS.md 记录回退到直接 Maven，并在证据中写明原因。

### 模块规模与测试基线

- `nop-persistence/nop-db-migration/src/main/java`：**313 个 Java 文件 / 45,533 行**（抽样实测：`find … -name '*.java' | wc -l`；`find … -exec cat {} + | wc -l`）。
- `nop-persistence/nop-db-migration/src/test/java`：**102 个 `Test*.java` / 1,117 个 `@Test` 注解**（抽样实测；`@ParameterizedTest` 未计入注解数但会在 surefire 中展开）。
- 最近一次已记录的模块全量：WI12 收口 **1139 tests / 0 failed**（`ai-dev/logs/2026/12-23.md:6`，直接 Maven 回退）。本计划起草时不重跑；执行前以新的完整运行复验，出口不得低于该基线。
- roadmap Current Baseline 的 `113 main Java 文件 / 11,689 行 / 113 个 @Test`（`nop-db-migration-v2-roadmap.md:17`）与「`MigrationEngine` 只有 `migrate` / `rollback` / `register*`」（`:18`）已过期（见「已修正的漂移」）。

### 命令门面与 CLI 现状

- `IMigrationEngine` 只声明已实现命令：`migrate`（`api/IMigrationEngine.java:44`）、`rollback(String, …)`（`:56`）、`rollback(RollbackSelection, …)`（`:71`）、只读 `planRollback`（`:83`）、`repair`（`:92`）、`upgradeLedger`（`:107`）；Javadoc 明确 plan/validate/info/baseline/fake/generate 属后续工作项（`:31-34`）。
- CLI 只注册四类子命令：`migrate` / `rollback` / `repair` / `upgrade-ledger`（`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationCommand.java:27-32`），父命令挂在 `MainCommand`（`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/MainCommand.java:42`）。
- `migrate` 没有 `--dry-run` / `--target` / `--fake`（`CliDbMigrationMigrateCommand.java:17-19`）；`rollback` 有 `--version/--to/--count/--last/--dry-run`，没有 `--fake`（`CliDbMigrationRollbackCommand.java:31-49`）；共享选项没有 `--out-of-order` / `--json`（`DbMigrationOptions.java:37-92`）。
- 确定性退出码 0/1/2/3 已定义：`DbMigrationExitCodes.java:28-31`（常量）、`:37-39`（把 `MIGRATION_DIRTY` / `COMPENSATION_FAILED` 映射为 3）、`:73-78`（多 querySpace 合并取最严重值）。
- CLI owner doc 仍写「尚未注册：plan、validate、info、baseline、fake、generate，以及多版本回滚选择」（`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md:193`）；多版本回滚已在 WI11 注册，该行部分过期，属本 WI 需同步的文档漂移。

### validate / info：类型与命令都不存在

- 全仓没有 `MigrationInfo` / `ValidationResult` / `ValidateResult` / `MigrationStatus` 类型（在 `nop-db-migration` 与 `nop-cli-core` 内 grep 无命中）。
- 设计 04 §7.1 定义 12 个 validate 问题码（`04-execution-recovery-and-operations.md:212-225`），§7.2 定义 info 的 12 个状态（`:231`）。当前没有任何实现或测试引用它们。
- `MigrationDiagnostic` 只有前置条件 `INFO`/`WARN` 两个严重级与前置 id/type/message（`core/MigrationDiagnostic.java:19-37`），是 WI12 的 `CONTINUE`/`WARN` 载体，不是 validate 问题模型。

### baseline / fake：只有账本列与消费者

- 账本列已存在：`type`（`src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml:58-59`）、`baseline`（`:82-83`）、`fake`（`:84-85`）；生成实体同样有这些属性（`entity/_gen/_NopDbMigrationHistory.java:25-105`）。
- **没有任何代码写 `baseline=true`**（grep 只有读）。唯一的 `fake=true` 写入是 `repair --mark-applied`：`core/MigrationEngine.java:2245`、`:2283-2289`；账本方法 `ledger/MigrationLedgerStore.java:472-497`。
- baseline 行只被 rollback 选择排除且不阻塞：`MigrationEngine.java:3392-3398`。
- fake / `MARKED_RAN` 行被 rollback 选择门拒绝，错误文本明确把 `rollback --fake` 指向“后续工作项”：`MigrationEngine.java:3591-3595`、`:3648-3653`。
- 没有 `baseline` 命令，也没有 `nop.db.migration.baseline-version` 键（全仓 grep 无命中）。

### out-of-order：完全不存在

- `nop.db.migration.out-of-order` 在配置类、context、CLI、引擎、测试中都没有出现（grep 无命中）。
- `MigrationEntryConfig` 的键清单止于 before-image/lock（`core/MigrationEntryConfig.java:51-63`）；`MigrationContext` 没有策略字段（`core/MigrationContext.java:27-50`）。
- 设计 01 §十 已列出该键（`01-architecture-baseline.md:329`），但代码未落地。

### migrate 的锁内校验是逐迁移的，不是预检

- `doMigrate` 在账本引导、残留门禁与模型解析之后逐个迁移循环：`core/MigrationEngine.java:568-643`，循环 `:626-640`。
- 每个迁移在 `prepareUnit` 内：先 `insertHistoryIfAbsent` 落 `PENDING` 种子行（`:1255-1264`），再按需比较 checksum（`:1287-1298`）；可重复迁移的 checksum 变化是重跑信号（`:1299-1301`），`MARKED_RAN` 跳过 checksum（`:1270-1276`），legacy checksum 只 WARN（`:1277-1283`）。
- `resolveMigrations` 只做扫描、排序与模型结构校验（`:649-676`）：没有缺失迁移、重复版本、乱序、基线越界检查。
- **后果**：若低版本迁移待执行、高版本已应用且 checksum 已漂移，低版本会先执行、种子行先写入，之后才在更高版本上抛错。设计 01 §5.2 的「`migrate` 在锁内会重新校验」目前只对“恰好轮到该迁移时”成立，不是命令级预检（`01-architecture-baseline.md:126`、`04-execution-recovery-and-operations.md:227`）。
- `validateChecksum` 是 `MigrationContext` 上的公共开关（`core/MigrationContext.java:116-122`），可在逐迁移检查中关闭 checksum 抛错（`MigrationEngine.java:1290`）；设计 01 §十明确「没有关闭 A7 失败的开关」（`01-architecture-baseline.md:353`）。

### repair：WI8/WI12 已交付（本 WI 的输入）

- 请求与动作词表：`MigrationRepairRequest` 五个 token（`core/MigrationRepairRequest.java:44-71`，解析 `:105-120`）；`RepairOption.Kind` 同一词表（`core/RepairOption.java:17-23`）；可用性四值（`:25-34`）。
- 引擎入口：`MigrationEngine.repair`（`:2036-2042`）；五动作分派（`:2150-2193`）；`--align-checksum`（`:2304-2400`）、`--mark-applied`（`:2248-2294`）、`--remove-failed`（`:2411-…`）、`--compensate`（`:2513-…`）、`--resume`（`:2195-…`）。
- 恢复决策表与选项生成：`MigrationRecoveryGate.scan/enrich/blockingError`（`:99-132`、`:264-308`）、账本可推导选项（`:318-358`）、模型/守卫细化（`:392-418`）；决策 `Rule/Verdict/Action`（`core/MigrationRecoveryDecision.java:20-84`）；分类器 `core/MigrationRecoveryClassifier.java`（825 行）。
- CLI `repair` 已有五动作互斥组、`--version`、`--confirm`、`--allow-destructive`（`CliDbMigrationRepairCommand.java:21-55`）。
- 缺口不是动作本身，而是：问题码 → 可用动作的单一决策表、validate/info 输出中的动作暴露、以及每个可修问题码的「构造 → repair → 复验干净」证据。

### 只读读面与账本结构探测已存在

- 只读 history/change 读面：`MigrationLedgerStore.loadHistory`（`:104-131`）、`loadAllHistory`（`:139-165`）、`loadAllChanges`（`:1056-1083`）；账本表不存在时返回空，不建表。
- 只读结构检查：`MigrationLedgerBootstrap.inspect()`（`:65-71`）、`inspect(IEntityModel)`（`:120-176`）；`HEALABLE` 与 `MISMATCH` 已区分（`ledger/LedgerTableState.java`）。
- 只读残留扫描：`MigrationLedgerResidueScanner.scan`（`:43-94`）复用上述读面。
- applied 投影：`MigrationCommandSession.getHistoryState/isApplied`（`core/MigrationCommandSession.java:94-113`）；`LedgerStates.isApplied` 只认 `SUCCEEDED` / `MARKED_RAN`（`ledger/LedgerStates.java:25-32`）。
- 只读入口先例：`planRollback` 不取锁、强制主库、按 querySpace 固定（`MigrationEngine.java:3205-3224`）。

### 状态机与写入口登记

- history 合法边：`PENDING → MARKED_RAN` 已支持（`ledger/LedgerStateMachine.java:56`），`ROLLED_BACK → PENDING`（`:60`）；`MARKED_RAN → PENDING` 仍是 `UNSUPPORTED`（`:65`）。WI12 计划 D4 明确 `rollback --fake` 归 WI13（`ai-dev/plans/2674-wi12-preconditions-v2.md` D4）。
- 每个公共入口必须显式登记为 COMMAND 或 NON_COMMAND：`core/MigrationWriteEntryRegistry.java:128-148`（命令）、`:151-185`（非命令）、`:241-248`（未登记即契约缺口）；覆盖测试在 `TestMigrationWriteEntryRegistry`。

### 受保护区域与 owner doc

- `nop-cli-core` 是受保护区域（AGENTS.md Protected Areas；roadmap WI9 行 `nop-db-migration-v2-roadmap.md:91` 标「是：`nop-cli-core` 公共 CLI 契约，plan-first」）。lead 2026-12-23 已把 roadmap WI13 行同步为「是（`nop-cli-core` 公共 CLI 契约，plan-first）」（见 Protected Area 判定）。
- owner doc：设计 04 §7/§8（规范）、设计 01 §6/§十（规范）、CLI runbook `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md:163-193`。`docs-for-ai/` 的 db-migration owner doc 属 WI21。

### Outdated Note

1. roadmap Current Baseline 的模块规模、`MigrationEngine` 公共方法清单与回滚描述已被 WI2–WI12 部分超越（`nop-db-migration-v2-roadmap.md:17-24`）；本计划只引用实测值，不回写 roadmap 的时效性基线。
2. CLI runbook 的“尚未注册”清单已部分过期：多版本回滚（`--to/--count/--last/--dry-run`）已在 WI11 注册；`validate`/`info`/`baseline`/`fake` 仍属本 WI（`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md:193`）。
3. roadmap WI13 行原来的 `Protected Area：否` 与 AGENTS.md/WI9 行的 `nop-cli-core` 受保护结论不一致；lead 2026-12-23 已同步为「是（`nop-cli-core` 公共 CLI 契约，plan-first）」。

### 真正剩余的 gap（本 WI 的输入）

1. `validate` / `info` 没有结果模型、没有命令、没有 CLI，12 个设计问题码/12 个 info 状态零实现。
2. `migrate` 没有命令级锁内预检：缺失/重复/乱序/基线越界不检查，checksum 与状态检查穿插在执行之间，且 `validateChecksum=false` 可关闭。
3. `baseline` 命令与有效基线语义不存在；存量库接管门不存在；`baseline-version` 键未接线。
4. out-of-order 配置键、执行语义、`info` 标注都不存在。
5. `fake` 两个变体不存在；`MARKED_RAN → PENDING` 边不可用；错误文本指向不存在的命令。
6. `repair` 的动作可用性没有与 validate 问题码对齐成一张可验证的决策表。
7. CLI runbook 与 roadmap 状态/size 基线过期。

## Goals

- 交付 `validate`：**13 个设计码 + 1 个 lead 裁定的非设计扩展码**、严重级、只读语义、文本/JSON 输出，并与 `migrate` 的锁内预检共用同一判定器。
- 交付 `info`：12 状态由「已解析集合 × 账本」推导，文本/JSON 输出，不存储重复状态。
- 交付 `baseline`：`type=BASELINE` 行、有效基线、below-baseline 策略、存量库接管门与 `--allow-existing`、`baseline-version` 配置。
- 交付 out-of-order 三策略：`fail | ignore | execute`，缺省 `fail`，含配置/CLI/上下文接线、执行语义、账本记录与 `info`/`validate` 反映。
- 让 `repair` 的五个子动作与 validate 问题码 / info 状态对齐成单一决策表，并补齐 CLI 面。
- 交付 `migrate --fake` / `rollback --fake`：只写账本、显式审计、与 checksum/baseline/validate 的冲突显式失败。
- 在 H2 上给出可重复证据：每个问题码有构造用例、每个 info 状态有构造用例、baseline 接管存量库、fake 冲突矩阵。

## Non-Goals

- 不实现 `plan` / `migrate --dry-run` / `--sql` / SQL 预览，也不实现 plan/migrate/rollback 的 JSON 输出：WI14（本 WI 只做 validate/info 的 JSON 与结构化模型）。
- 不更新 `docs-for-ai/` 的 db-migration owner doc：WI21。本 WI 只更新已存在的 CLI runbook（它是 CLI 命令树的 owner doc）。
- 不实现多 querySpace 的聚合报告、并行执行或跨库原子性：WI22。本 WI 只复用既有的逐 querySpace 顺序循环与退出码合并。
- 不新增事件 SPI、指标名或审计框架：WI20。本 WI 只写结构化 SLF4J 日志与账本字段。
- 不实现真库方言矩阵或翻转方言能力位：WI17。证据只在 H2。
- 不实现 EQL 数据面：WI18。
- 不实现 `ISchemaMetaProvider` / `ISchemaDiffProvider` 或 `generate`：WI19。
- 不改变账本 ORM 模型/列（`baseline` / `fake` / `type` 列已存在）；若执行中证明必须新增列，先停下走 Protected Area 审批（见 D13 备选）。
- 不重新设计恢复决策表、补偿框架或 rollback 选择器（WI7/WI8/WI11 已交付）；本 WI 只对齐与暴露。
- 不重新裁决 G-1 / G-6（均已裁决 (a)）。
- 不做交互式 UI 或 Web 控制台（L4）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/`：
  - `api/`：`IMigrationEngine` 的 `validate` / `info` / `baseline` 声明（只声明实现落地的命令）。
  - `core/`：validate/info 判定器与结果模型、`MigrationEngine` 的命令入口与 `migrate` 预检、fake 写入口、baseline 写入口、`MigrationContext` / `MigrationEntryConfig` / `MigrationContextFactory`（out-of-order、allow-existing、fake 等命令选项）、`MigrationWriteEntryRegistry`、与 `MigrationRecoveryGate` / `RepairOptions` 的决策表对接。
  - `ledger/`：baseline/fake 的条件更新、`MARKED_RAN → PENDING` 等显式边所需的账本方法；复用现有只读读面。
  - `DbMigrationErrors.java`：最小新增错误码。
- `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`：新增 `validate` / `info` / `baseline` 子命令；`migrate` / `rollback` 的 `--fake`、`migrate` 的 `--allow-existing`、共享 `--out-of-order`（如 D10 裁定）；退出码映射扩展。
- `nop-persistence/nop-db-migration/src/test/java/`、`nop-runner/nop-cli-core/src/test/java/`：问题码矩阵、info 状态矩阵、baseline 接管、out-of-order 三策略、fake 冲突、repair 决策表、migrate 预检、端到端。
- `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/`：必要的迁移 fixture（乱序、基线、fake、不可逆）。
- `ai-dev/design/nop-db-migration/01-architecture-baseline.md` §6/§十、`04-execution-recovery-and-operations.md` §7/§8：只在实际语义需要澄清时原地同步（见各 Phase 的 owner-doc 项）。
- `docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5：CLI 命令树、选项、退出码、未注册清单。
- 本计划文件。

### Out Of Scope

- `plan` / `migrate --dry-run` / `--sql` / plan/migrate/rollback 的 JSON / `--target`（WI14）。
- `docs-for-ai/` db-migration owner doc（WI21）。
- 多 querySpace 聚合、并行、跨库原子性（WI22）。
- 事件 SPI、指标名、审计框架（WI20）。
- 真库方言矩阵（WI17）、EQL 数据面（WI18）、schema meta/diff SPI 与 `generate`（WI19）。
- 账本 ORM 模型变更（除非 D13 备选被 lead 批准）。
- 恢复决策表、补偿框架、rollback 选择器的重新设计（WI7/WI8/WI11 已交付）。
- roadmap 的 `Work Item Status` 状态块更新（共享面，由 coordinator 串行写入）。

### Protected Area 判定

- **`nop-cli-core`（公共 CLI 契约）**：AGENTS.md 的 Protected Areas 明确为 `plan-first`（跨模块公共 API）；roadmap WI9 行也标「是」（`nop-db-migration-v2-roadmap.md:91`），lead 2026-12-23 已把 WI13 行同步为「是」。**本计划就是 plan-first 的载体，执行前需要 lead/plan review 批准。**
  - 变更性质：增量注册新子命令与新选项，不删除、不改名、不改变既有子命令的已有参数语义；`migrate` 的新门禁（预检、baseline、out-of-order）是设计 04 已规定的行为，不是 CLI 自行发明的语义。
  - roadmap WI13 行已由 lead 同步为「是（`nop-cli-core` 公共 CLI 契约，plan-first）」；不再存在「否」的例外解释。
- **`nop-db-migration` 模块内部**：非受保护区域。
- **账本 ORM 模型**：本计划不修改 `app.orm.xml`。若 D13 的备选（显式执行顺序列）被选择，则升级为「ORM 模型结构 → plan-first」，必须先获 lead 批准并单独记录，不在本计划内默认执行。
- **xdef / 生成物**：不触碰。

## 平台复用（引用 v2 roadmap「平台复用表」）

> roadmap 要求每个 WI 的计划必须引用「平台复用表」并说明复用了哪几行（`nop-db-migration-v2-roadmap.md:421`）。

| 复用表行 | 本计划如何复用 |
|---|---|
| **SQL 执行与元数据探测** | 全部账本读写、只读快照、结构探测都经 `IJdbcTemplate`（`loadAllHistory` / `loadAllChanges` / `existsTable` / `getTableMeta`）；不使用 `Connection` / `Statement` / `ResultSet` / `DatabaseMetaData`，WI3 双门禁保持绿。非空 schema 探测只用 `existsTable` 对迁移脚本引用表做尽力而为探测（lead 2026-12-23 裁定），不手写 `INFORMATION_SCHEMA`。 |
| **事务** | `baseline` / fake 与 `migrate` 预检在既有 `MigrationTransactionCoordinator` 作用域内执行，不新建事务模板、不自行 commit/rollback；`validate` / `info` 只读，不开事务。 |
| **方言** | `DIALECT_UNSUPPORTED` 经既有渲染器与目标 `IDialect` 判定；不新增 `dialect.getName().toLowerCase()` 分支，不修改 `dialect.xdef`。 |
| **DDL 生成** | 本 WI 不新增业务 DDL；`baseline` / fake 只写账本行。账本引导仍由既有 `DdlSqlCreator` 渲染。 |
| **Schema diff** | 不使用（`generate` / 漂移检查属 WI19）。 |
| **EQL** | 不新增 EQL 用途；迁移文件解析沿用既有 `DslModelParser`；不从字符串拼接参数。 |
| **锁** | `baseline` 与 fake 变体复用 `MigrationEngine.withCommandLock` 与租约续期/`LOCK_LOST` 边界；`validate` / `info` 按设计 04 §8.5 登记为非命令，不持整轮锁（但仍强制主库）。 |
| **迁移文件解析** | 已解析集合复用 `MigrationFileScanner` + `DslModelParser` + VFS/Delta，不另写 parser、不复制迁移目录。 |
| **ORM 模型元数据** | 账本列名/类型来自 `MigrationLedgerModel`；不手写实体映射。存量库探测按 lead 裁定不依赖 ORM 模型（只用迁移引用表 + `existsTable`）。 |
| **错误码** | 所有命令级失败经 `DbMigrationErrors` + `ErrorCode` + `.param(...)`；validate 的问题条目是独立结构化词表（D1），但命令失败仍用错误码；不 bare `RuntimeException`、不静默跳过。 |
| **指标与时钟** | 时间戳/耗时用 `CoreMetrics`；不新增指标名（WI20）。 |

不涉及的行：**Schema diff**（WI19）。

## Design Decisions

> 计划不写实现代码或类签名；以下是行为/契约裁定。引用设计结论标「设计」；其余为「建议」，待 plan review / lead 裁定。**lead 2026-12-23 的两轮裁定已写入**：第一轮六项（D1/D4/D5/D6/D9/D10），第二轮 F1–F19（见各决策的「裁定状态」行）。执行中的新歧义按 Decision 记录。

### D1 validate 的问题码、严重级与判定来源

- **决策（建议；lead 2026-12-23 已裁定其中的严重级、legacy 码与方言范围）**：
  - 问题模型是**独立的问题词表**：设计 04 §7.1 的 **13 个码**（12 个既有 + 本 WI 同步的 `EXISTING_SCHEMA_WITHOUT_LEDGER`）**+ 1 个 lead 裁定的非设计扩展码 `CHECKSUM_UNKNOWN`**（共 14 个 token），不是 `NopException` 错误码的别名：问题条目携带 `code`、`severity`、`version`（可空）、`message`、`detail`、`source`（ledger/model/config）、以及 D8 推导出的可用 repair 动作。`WARN` 不是异常，问题条目也不等于命令失败。
  - 命令级失败另用 `DbMigrationErrors` 错误码（建议新增一个 `ERR_DB_MIGRATION_VALIDATION_FAILED`，携带问题摘要）；`migrate` 预检失败用它抛出。
  - 判定输入是三元组：已解析迁移集合 `P`（含重复项，按版本比较器排序）、history 行集合 `H`（全量、只读）、有效配置（out-of-order 策略、有效基线、目标方言、迁移锁升级 marker 状态）。
  - 严重级与判定：

| 码 | 严重级 | 判定（P、H、配置） | 豁免/边界 |
|---|---|---|---|
| `RUNNING_MIGRATION` | ERROR | `h.state ∈ {RUNNING, ROLLING_BACK}` | 只读命令无法判断持锁进程是否存活；一律报 ERROR（残留与活进程都需要处置） |
| `DIRTY_MIGRATION` | ERROR | `h.state = DIRTY` | 该行不再做 checksum 比较 |
| `FAILED_MIGRATION` | ERROR | `h.state = FAILED` | 该行不再做 checksum 比较；可用动作含 `RESUME`（D8，测试钉住） |
| `CHECKSUM_MISMATCH` | ERROR | `h∈H` 已应用、非 baseline、非 `MARKED_RAN`、非 repeatable、模型存在、checksumVersion 已注册 → 以**存储版本**重算 ≠ 存储 checksum | repeatable 的 checksum 变化是重跑信号，不报；`MARKED_RAN`/baseline 跳过；模型缺失报 `MISSING_MIGRATION`；未注册版本报 `UNSUPPORTED_CHECKSUM_VERSION`，legacy 值报 `CHECKSUM_UNKNOWN` |
| `UNSUPPORTED_CHECKSUM_VERSION` | ERROR | `h.checksumVersion` 非空、未注册且不是已知 legacy 值 | 无 checksum 的 baseline 行豁免；legacy 值走 `CHECKSUM_UNKNOWN` |
| `CHECKSUM_UNKNOWN` | WARN（**非设计扩展码**：lead 2026-12-23 裁定，不在设计 04 §7.1 码表内） | `h.checksumVersion` 是已知 legacy/不可重算值 | 只提示；不参与 mismatch 判定；`repair --align-checksum` 对 legacy 拒绝 |
| `MISSING_MIGRATION` | ERROR | `h∈H` 且 `P` 中没有同版本迁移，h 不是 baseline 行，且 h 的状态是**已应用（`SUCCEEDED`/`MARKED_RAN`）或残留（`FAILED`/`DIRTY`/`RUNNING`/`ROLLING_BACK`）** | `FUTURE`（版本高于全部已解析版本）在 info 区分显示，但 validate 仍报此码（严格口径）；`PENDING`/`ROLLED_BACK` 孤儿行不报（lead 2026-12-23 裁定，F12） |
| `DUPLICATE_VERSION` | ERROR | `P` 中同一版本键出现 ≥2 次（跨 location；repeatable 同 `R__` 键同样算） | — |
| `OUT_OF_ORDER` | ERROR（策略 `fail`）/ WARN（`ignore`、`execute`；lead 2026-12-23 已裁定） | `p∈P`、versioned、未应用、未被 ignore/context/label/runOn=NEVER 过滤、`version > 有效基线`、`version < maxApplied` | repeatable 不参与；有效基线以下被基线接管，不报；三种策略各有测试 |
| `DIALECT_UNSUPPORTED` | ERROR | 对每个已解析迁移的**每个变更**尝试在目标方言上渲染，任一不支持即报（lead 2026-12-23 已裁定范围） | 逆操作可行性归 `ROLLBACK_IMPOSSIBLE`；渲染不执行任何语句 |
| `LEDGER_SCHEMA_MISMATCH` | ERROR | `MigrationLedgerBootstrap.inspect()` 任一表 `MISMATCH`（含 legacy 形态/类型不符/主键缺失），或升级 marker 未到 `DONE` | `HEALABLE` 不算错误（`migrate` 会自愈） |
| `EXISTING_SCHEMA_WITHOUT_LEDGER` | WARN（lead 2026-12-23 裁定，F13） | 账本不存在（history 表缺失或无行）且 D6 的探测发现任一迁移引用表存在 | 与 `migrate` 的接管拒绝成对测试；`--allow-existing` / `baseline` 是出路 |
| `BASELINE_MISMATCH` | ERROR | 有效基线 `B` 存在，且 `h∈H` 已应用、非 baseline 行、`version < B` | baseline 行自身豁免 |
| `ROLLBACK_IMPOSSIBLE` | WARN | 已应用、非 baseline 的迁移中至少一个变更 `reversibility=IMPOSSIBLE` 且该位置没有显式 `<rollback>` | 只提示；`rollback` 命令仍自行拒绝 |

  - 每版本**可报多个问题**（lead 2026-12-23 裁定，F12/M1）：按**上表声明顺序**排序（状态类 → checksum 类 → 其他）；**声明顺序即动作优先级**，可用动作取排序后第一个问题对应的动作；展示顺序与动作优先级是同一套顺序（不存在双口径）。checksum 类每版本至多一个：无法重算时只报 `MISSING_MIGRATION`、`UNSUPPORTED_CHECKSUM_VERSION` 或 `CHECKSUM_UNKNOWN`（后者为 WARN），不报 `CHECKSUM_MISMATCH`。`DUPLICATE_VERSION` 按版本键只报一次。
  - 输出顺序确定：按版本比较器升序，同版本按上表声明顺序（与动作优先级同一顺序）。
- **理由**：设计 04 §7.1 是**设计码**的唯一来源（`CHECKSUM_UNKNOWN` 是 lead 裁定的非设计扩展，显式标注）；状态行与 checksum 行的证据不同，混报会产生噪声；WARN 与 ERROR 必须能区分而不依赖异常。
- **备选/被拒**：
  - 直接复用 `NopException` 错误码作为问题码：WARN 无法表达、同一码会被迫承载命令失败与诊断两种语义；拒绝。
  - `MISSING_MIGRATION` 对 `FUTURE` 豁免：会让“旧应用连新库”变成静默；暂拒绝（info 仍区分显示）。
- **裁定状态（lead 2026-12-23）**：`OUT_OF_ORDER` 为 `fail→ERROR`、`ignore→WARN`、`execute→WARN`；legacy 校验和使用独立 `CHECKSUM_UNKNOWN`（WARN，非设计扩展码）；`DIALECT_UNSUPPORTED` 覆盖迁移的每个变更；每版本可报多个问题，且**表声明顺序就是唯一优先级**（M1）；`MISSING_MIGRATION` 只用于 applied/residual 行。`EXISTING_SCHEMA_WITHOUT_LEDGER` 需同步进设计 04 §7.1（成为第 13 个设计码，M2）；`CHECKSUM_UNKNOWN` 保持非设计扩展并标注来源。

### D2 validate 的只读语义、输出与退出码

- **决策（建议）**：
  - **只读**：不取整轮锁、不引导/自愈账本、不写 marker、不落种子行、不写 `DIRTY`、不分配 attempt、不执行任何 DDL/DML。账本表不存在时按空账本处理且**不建表**。读面强制主库（`ReadWriteHint.runWithPrimary`）并固定 effective querySpace（与 `planRollback` 同一形态，`MigrationEngine.java:3205-3224`）。
  - **快照语义**：并发迁移期间的结果只是快照；`migrate` 在锁内重新校验，不把快照当授权（设计 01 §5.2，`01-architecture-baseline.md:126`）。
  - **未知账本 token** 是命令级类型化失败，不是问题码，也不当作“未应用”（复用 `LedgerStateMachine.requireKnownHistoryState`）。
  - **输出**：文本逐行 `[SEVERITY] CODE version=… detail=…`，末尾汇总 `errors=N warnings=M`；JSON 为 `{querySpace, problems:[{code,severity,version,message,detail,source,repairActions}], errorCount, warningCount, outOfOrderPolicy}`。字段集合稳定，不含 before-image 内容或数据值。
  - **退出码**：`0` 无 ERROR；`3` **只用于** `DIRTY_MIGRATION`（lead 2026-12-23 裁定，F9；与设计 04 §8.2 一致，不改设计）；`FAILED_MIGRATION` / `RUNNING_MIGRATION` 等其他 ERROR → `1`；`2` 用法错误。仅 WARN → `0`。空问题集 → `0`。
  - 多 querySpace：逐 querySpace 输出，退出码按 `DbMigrationExitCodes.merge` 取最严重值（既有循环，不新增聚合语义）。
- **理由**：设计 04 §8.5 把 `validate` 登记为非命令（`:330`）；设计 01 §5.2 明确只读与快照；`3` 的既有含义是“需要人工修复”（`DbMigrationExitCodes.java:37-39`），诊断命令应能表达它。
- **备选/被拒**：
  - 在 validate 内顺手修复或写 `DIRTY`：违反只读；拒绝。
  - 取锁以判断 `RUNNING` 是否活进程：违反 §8.5 的入口登记；拒绝。
  - validate 统一返回 `1`：简单但丢失“需要 repair”信号；作为备选。
- **已裁定（lead 2026-12-23）**：`--json` 在 WI13 覆盖 `validate` / `info`；`plan` / `migrate` 的 JSON 归 WI14。

### D3 `migrate` 锁内重校验与 validate 的关系

- **决策（建议；lead 2026-12-23 已裁定命令顺序、单一判定器与阻断集合，F2/F5/F14）**：
  - **命令顺序（钉死）**：取整轮锁 → 只读升级门（`LEDGER_UPGRADE_INCOMPLETE`）→ resolve migrations（扫描/解析/排序/模型校验）→ 存量库接管探测（D6）→ 账本 bootstrap → 残留恢复（WI7）→ `validate` 预检 → 执行循环。
  - **错误优先级**（每阶段 fail-closed，先命中者胜）：锁失败 > `LEDGER_UPGRADE_INCOMPLETE` > 迁移模型解析失败 > 接管拒绝 > 账本 bootstrap/结构失败（`LEDGER_SCHEMA_MISMATCH`）> 残留恢复阻断（`MIGRATION_DIRTY`）> 预检失败（`ERR_DB_MIGRATION_VALIDATION_FAILED`）> 单元执行失败。**例外**：模型解析失败后仍要 bootstrap 并做只读残留扫描；若发现残留，残留阻断优先，模型失败作为 suppressed/enrichment failure（保持 WI7 F2「只读模型扫描失败不削弱阻断结论」）。
  - **单一判定器（F2）**：预检聚合问题并抛 `ERR_DB_MIGRATION_VALIDATION_FAILED`，参数携带问题码列表；`OUT_OF_ORDER` 只是其中一个问题码/detail。**删除分类器另抛 `ERR_DB_MIGRATION_OUT_OF_ORDER` 的路径**；D10 退出码表同步。
  - **阻断集合（F14；穷尽表述）**：预检只让 pending/selected 版本的问题与全局码阻断：
    - **阻断**：**待执行/被选择版本**上的任意 ERROR 问题（含 `fail` 策略下的 `OUT_OF_ORDER`、`DIALECT_UNSUPPORTED`），以及全局码。
    - **全局码** = 不归属于单个版本、或使整轮计划不可信的码：`DUPLICATE_VERSION`、`BASELINE_MISMATCH`、`LEDGER_SCHEMA_MISMATCH`，以及任何残留状态码（`FAILED` / `DIRTY` / `RUNNING` / `ROLLING_BACK`，由恢复流程先行处置）。
    - **不阻断（诊断）**：**仅**落在**已应用且不在选择集**的版本上的任意 ERROR 问题（全局码除外）。它们写入 `MigrationResult` 诊断，仍由 `validate` 报 ERROR/WARN。该收窄需在设计 01 §八 / 04 §7.1 记录（owner-doc 项）。
  - 遇阻断问题：**零种子行、零 DDL、零业务语句**。`failOnError` / `fail-fast` / `validateChecksum=false` 都不能越过它（设计 01 §八：阻塞性校验不受 `failOnError` 影响，`01-architecture-baseline.md:281`）。
  - WARN：写入 `MigrationResult` 的结构化诊断后继续；诊断条目携带问题码（`MigrationDiagnostic` 增加 `code` 字段，见 Phase 1b Targets）。
  - `OUT_OF_ORDER` 的严重级按 D1 的策略感知：`fail` 阻断；`ignore` / `execute` 只 WARN，从而三策略可用。
  - 既有的逐迁移 checksum 检查（`MigrationEngine.java:1287-1298`）保留为纵深防御，不删除；但 `validateChecksum=false` 只影响该旧路径，不再能绕过命令级预检。这是一次有意的行为变更（设计 01 §十「没有关闭 A7 失败的开关」，`01-architecture-baseline.md:353`）。
  - 恢复流程（WI7）在预检之前可能已经写 `DIRTY` 或 finalize；那是既有命令语义，不属于 validate 的写。
  - 结果摘要记录到 `MigrationResult`（问题数、策略、被忽略的乱序版本）。
- **理由**：设计 01 §5.2、04 §7.1 明确 `migrate` 在锁内重新 validate 并遇 ERROR 即停；当前实现是逐迁移穿插（见 Current Baseline）。
- **接线验证**：用探针/记录型断言证明 `migrate` 调用的是同一判定器实例，而不是测试直接调用判定器（Minimum Rule #23）。
- **备选/被拒**：
  - 只在 CLI 层先跑 validate 再 migrate：TOCTOU，锁外快照不能当授权；拒绝。
  - 保留逐迁移检查、不加预检：无法满足“遇 ERROR 即停且零执行”；拒绝。

### D4 info 的 12 状态推导与输出

- **决策（建议）**：
  - **纯推导**：对 `P ∪ H` 的每个版本键计算一个显示状态，不写任何“状态”列；账本原始 token 单独保留在 `ledgerState` 字段。
  - 每条记录携带：`version`、`type`（VERSIONED/REPEATABLE/LEDGER_ONLY）、`state`（12 token 之一）、`ledgerState`（原始 token 或 null）、`applied`、flags（`fake`/`baseline`/`markedRan`/`ignored`/`outOfOrder`/`outOfOrderExecuted`）、`installedOn`、`executionTime`、`description`、`checksum`、`checksumVersion`、`errorCode`/`errorMessage`。
  - 推导优先级（每版本取第一条命中）：

| 优先级 | 条件 | 显示 state |
|---|---|---|
| 1 | history 行 `baseline=true` | `BASELINE` |
| 2 | history 行不存在**或** `state=PENDING`（未应用），已解析、versioned、`version ≤ 有效基线` | `BASELINE`（视为已存在）；`DIRTY`/`FAILED`/`RUNNING` 不适用（先命中优先级 5） |
| 3 | history 行存在且 state 为 `MARKED_RAN`（非 baseline） | `MARKED_RAN` |
| 4 | history 行 `SUCCEEDED` | `APPLIED`（`fake=true` 时同时给 fake flag） |
| 5 | history 行 `FAILED` / `DIRTY` / `RUNNING` / `ROLLING_BACK` / `ROLLED_BACK` | `FAILED` / `DIRTY` / `RUNNING`（`ROLLING_BACK` 也显示 `RUNNING`，带 attemptKind flag）/ `ROLLED_BACK` |
| 6 | 无 history 行或 `PENDING`，且已解析但被忽略/context/label/runOn=NEVER 过滤 | `IGNORED` |
| 7 | 无 history 行或 `PENDING`，已解析、versioned、未过滤、`version < maxApplied`、`version > 有效基线` | `OUT_OF_ORDER` |
| 8 | history 行存在、没有对应迁移、非 baseline，且 state 为已应用或残留 | 版本高于全部已解析版本 → `FUTURE`；否则 → `MISSING`（`PENDING` 孤儿落到优先级 9） |
| 9 | 其余（已解析未应用、PENDING 行） | `PENDING` |

  - `FUTURE` 与 `MISSING` 的区分：二者都来自“账本有、文件没有”；**空解析集时账本行一律 `FUTURE`**（lead 2026-12-23 裁定，F16）。`MISSING` 只用于已应用/残留行（F12）。
  - 澄清（closure 2026-12-24）：优先级 5 只适用于**已解析**的迁移；非 baseline 的「账本有、文件没有」行（含 `FAILED`/`DIRTY`/`RUNNING`/`ROLLING_BACK` 残留行）按优先级 8 的 ledger-only 显示——高于全部已解析版本或解析集为空 → `FUTURE`，否则 → `MISSING`（按设计 04 §7.2 的 resolved×ledger 推导与 F16；`PENDING` 孤儿仍为 `PENDING`、`ROLLED_BACK` 保留原 token，原始 token 始终在 `ledgerState` 字段，不丢失）。
  - `APPLIED` 行的 `outOfOrderExecuted` 由 `installedOn` 与更高版本的 `installedOn` 比较推导（乱序执行时，低版本的时间晚于已应用的高版本）；时间缺失/相等时标 `unknown`，不猜测。**不新增账本列**（D13）。
  - 已应用但被 context/label 过滤的迁移：**lead 2026-12-23 已裁定**显示其账本状态（`APPLIED` / `MARKED_RAN` / …）并置 `ignored=true` flag；`IGNORED` 只用于**未应用**且被 `ignore` / context / label / `runOn=NEVER` 排除的行。这样既不隐藏已应用事实，也保留设计 02 §九“被过滤显示 IGNORED”的原意。
  - 排序：版本比较器升序（repeatable 最后）；同一版本键唯一。
  - 输出：文本为对齐表（version / type / state / applied / installedOn / ms / flags / errorCode），JSON 为上述字段数组。`info` 不输出 before-image 内容。
  - 退出码：`0` 正常；`1` 读取/一致性失败（未知 token、账本读失败）；`2` 用法错误。非命令、不持锁、强制主库。
- **理由**：设计 04 §7.2 明确“状态由已解析集合 × 账本推导，不额外存储重复状态”（`04-execution-recovery-and-operations.md:231`）。
- **备选/被拒**：
  - 在 history 表新增 `display_state` 列：重复状态必然漂移；拒绝。
  - 把 `ROLLING_BACK` 当作独立 info 状态：12 状态表没有它；用 `RUNNING` + attemptKind flag 表达。
  - 用 `installedOn` 之外的时间源：没有第二个可靠来源；新增列是受保护变更，见 D13 备选。
- **裁定状态（lead 2026-12-23）**：`FUTURE` = 账本版本无文件且高于已解析最大版本（空解析集时全部账本行都是 `FUTURE`）；`MISSING` = 账本版本无文件且低于等于已解析最大版本，只用于已应用/残留行。优先级 2 接受“无行或 `PENDING` 行”，`DIRTY`/`FAILED`/`RUNNING` 不适用。已应用行显示账本状态（见上）。

### D5 `baseline` 的账本行、有效基线与 below-baseline 策略

- **决策（建议）**：
  - `baseline --version V [--confirm]` 写**一条** history 行：`version=V`、`state=MARKED_RAN`、`type=BASELINE`、`baseline=true`、`fake` **保持 seed 值**（实际为 null；断言 `fake != true`，**不写 false**）、保留 seed 形态（`attempt=0`、`attempt_kind=APPLY`、`apply_attempt=0`；lead 2026-12-23 裁定按 live 断言，**不改 seed 路径**）、无 change 行；checksum/checksumVersion 在模型可解析时写当前值，否则留空；`installedOn`/`installedBy`/`description` 记录审计。它**不分配新的 APPLY attempt**，也不执行任何 DDL。
  - **有效基线 `B`** = max（全部 `baseline=true` 行的最大版本，`nop.db.migration.baseline-version` 配置值）；两者都按版本比较器比较。配置值是**内存下界**（lead 2026-12-23 已裁定）：它同样使迁移被忽略、不执行、不落种子行，但不写账本行。below-baseline 策略：
    - 无 history 行或 `PENDING`（未应用）的已解析迁移 `version ≤ B`：视为已存在，**不执行、不落种子行、不报 `OUT_OF_ORDER`**；`info` 显示 `BASELINE`。
    - 已应用的非 baseline 行 `version < B`：`BASELINE_MISMATCH` ERROR，`migrate` 预检阻断（只能人工修账本或调整基线）。
    - repeatable 迁移不受基线抑制（永远最后执行）；对 `R__` 版本执行 baseline 是类型化拒绝。
  - **命令前置条件**（全部类型化、零写入；lead 2026-12-23 裁定 F6/F7/F8）：
    - 先过 `LEDGER_UPGRADE_INCOMPLETE` 只读门与只读残留检查：账本升级未到 `DONE` → 拒绝；任意残留存在 → 拒绝（退出码 3）。**残留集合统一用 `MigrationLedgerResidueScanner` 的定义**（`RUNNING` / `ROLLING_BACK` / `DIRTY`，`ledger/MigrationLedgerResidueScanner.java:100-104`），不另行只写 `DIRTY`/`RUNNING`。
    - `V` 必填（`nop.db.migration.baseline-version` 是内存下界，不是命令缺省值；缺 `V` 为用法错误 2）。
    - `V` 必须是 versioned（非 `R__`）。
    - `V` 处只接受 **`PENDING` 且 `attempt=0`、无 change 行**的历史行（可条件更新为基线行）；无行时先按 seed 路径写 `PENDING`（attempt=0）。其他任何行（含已有 baseline 行、`SUCCEEDED`（含 fake）、`FAILED`、`DIRTY`、`RUNNING`、`ROLLING_BACK`、`ROLLED_BACK`、非 baseline `MARKED_RAN`）→ 类型化拒绝。
    - `V < B`（降低基线）→ 拒绝。
    - `V == B`：允许写显式基线行（把内存下界落成可审计行），仍需通过 `V` 处的行状态检查。
    - 存在已应用非 baseline 行且 `version < V` → 拒绝（避免立即产生 `BASELINE_MISMATCH`）。
    - `V > B`（提高基线）：**只能向前**（lead 2026-12-23 已裁定），需显式确认（`--confirm`，语法 `baseline --version V [--confirm]`）；区间 `(B, V]` 内不得有已应用非 baseline 行；写第二条 baseline 行，`B` 取最大值。
    - 账本不存在时先引导（它是写命令，持整轮锁）。
  - **`nop.db.migration.baseline-version`**：**lead 2026-12-23 已裁定为内存下界**：低于等于它的已解析迁移被忽略、不执行、不落种子行（与显式 BASELINE 行同一抑制语义，`info` 同样显示 `BASELINE`），但它本身**不写账本行**；`baseline` 命令写入的是显式 `BASELINE` 行。`migrate` 的拒绝消息可引用该值作为建议。
  - `baseline` 持整轮锁，登记为 COMMAND；与 `--fake` 互斥（baseline 命令没有 `--fake` 选项，`migrate --fake` 拒绝基线范围）。
- **理由**：设计 04 §7.3（`:235-239`）、设计 01 §5.4（`:146-149`）、§6.2 的 `PENDING → MARKED_RAN` 标签（`:202`）。WI12 已确定 `MARKED_RAN` 行不分配 attempt、不写 change 行、`fake` 不为 true（`2674-wi12-preconditions-v2.md` D4）。
- **备选/被拒**：
  - 基线写成 `SUCCEEDED+fake`：与 `MARKED_RAN` 的“未执行”语义冲突，且 rollback 选择会把它当可回滚对象；拒绝。
  - 基线自动在启动时写：不可审计的隐式写；拒绝。
  - 降低基线：会让已接管的历史失效；拒绝。
- **裁定状态（lead 2026-12-23）**：`baseline-version` = 内存下界；提高基线允许但只能向前且需显式确认；降低基线类型化拒绝；baseline 行保留 seed 形态（`apply_attempt=0`，不改 seed 路径，设计措辞改为“不分配新的 APPLY attempt”）；`fake` 保持 seed 的 null，不写 false；`baseline` 只接受 `PENDING`+`attempt=0`+无 change 行的行，其他状态类型化拒绝；`baseline` 也必须先过 `LEDGER_UPGRADE_INCOMPLETE` 门与只读残留检查（按 `MigrationLedgerResidueScanner` 的残留集合，退出码 3）；语法为 `baseline --version V [--confirm]`（设计 04 §8.2 同步）。

### D6 存量库接管门（非空 schema + 无账本 → `migrate` 默认拒绝）

- **决策（建议）**：
  - 条件（在整轮锁内、账本引导**之前**取样）：账本不存在（history 表缺失，或存在但没有任何 history 行）且 schema 非空且没有 baseline 行 → `migrate` 抛出类型化错误，提示先 `baseline --version V` 或显式 `--allow-existing`。
  - `--allow-existing` 是 `migrate` 的命令选项（context 携带，缺省 false），只跳过该保护，**不写基线行**。
  - `baseline` 命令不受此门限制（它就是接管路径）。
  - **非空 schema 的探测 = 尽力而为**（lead 2026-12-23 已裁定；平台没有表枚举 API：`IJdbcTemplate` 只有 `existsTable` / `getTableMeta`，`IJdbcTemplate.java:47,87`）：对已解析迁移脚本引用到的表名（`createTable` 等）逐一 `existsTable`。
    1. 任一引用表存在 → 无 `--allow-existing` 时拒绝。
    2. 全部引用表不存在 → 放行。
    3. 没有可探测的迁移引用表 → WARN 后放行，并在命令结果中记录理由（“无法证明 schema 为空”的残余风险由 `baseline`/守卫兜底）。
  - 该门对启动 bean 与编程 API 同样生效；启动 bean 在 `warn` 失败策略下也不能静默（配置/预检错误永远让启动失败，设计 04 §8.1）。
  - `validate` 对同一探测结果发出 WARN 问题码 `EXISTING_SCHEMA_WITHOUT_LEDGER`（只读、不引导账本），与 `migrate` 的接管拒绝成对测试（lead 2026-12-23 裁定，F13）。
- **理由**：设计 04 §7.3 明确这是接管存量库的保护（`:238`）；平台复用表禁止直接使用 `DatabaseMetaData`（`nop-db-migration-v2-roadmap.md:372`）。
- **备选/被拒**：
  - 用 `DatabaseMetaData.getTables`：违反零裸 JDBC；拒绝。
  - 手写各数据库 `INFORMATION_SCHEMA` 查询：引入按库名分支/第二套元数据事实；拒绝（可等 WI19 的 `ISchemaMetaProvider`）。
  - 永远要求 `--allow-existing`：对真正空库也增加摩擦；作为备选。
- **裁定状态（lead 2026-12-23）**：探测只覆盖迁移脚本引用表；无可探测表时 WARN 后放行。`validate` 同步发出 `EXISTING_SCHEMA_WITHOUT_LEDGER` WARN。`--allow-existing` 是否暴露到启动配置面不在本 WI 裁定，登记为 follow-up。

### D7 out-of-order 三策略

- **决策（建议）**：
  - 词表 `fail | ignore | execute`，缺省 `fail`；配置键 `nop.db.migration.out-of-order`（设计 01 §十，`01-architecture-baseline.md:329`），由 `MigrationEntryConfig` 严格解析（未知值类型化失败，不静默回缺省），经 `MigrationContextFactory` 进入 context，并可由 CLI 覆盖。**CLI 选项只声明在 `validate` / `migrate` 两个命令上**（lead 2026-12-23 裁定，F15），不放进全局 mixin。
  - **已应用最大版本** = history 中 `SUCCEEDED`（含 fake）/ `MARKED_RAN`（含 baseline）行的最大 versioned 版本；repeatable 不参与。baseline 行参与最大值但基线以下的待执行迁移已被 D5 抑制。
  - **乱序候选** = 已解析、versioned、未应用、未被过滤、`version > B`、`version < maxApplied`。
  - `fail`：在任何种子行/执行之前类型化失败。它是**单一判定器**的一个问题码 `OUT_OF_ORDER`（detail 含版本与最大已应用版本），由预检聚合后抛 `ERR_DB_MIGRATION_VALIDATION_FAILED`（携带问题码列表）；**不存在**分类器另抛的 `ERR_DB_MIGRATION_OUT_OF_ORDER`（lead 2026-12-23 裁定，F2）。
  - `ignore`：逐个跳过，**零账本写入**；命令结果以结构化列表列出被跳过版本（不靠日志文本）；`info` 显示 `OUT_OF_ORDER`；命令成功（无其他错误时）。
  - `execute`：照常按文件（版本）顺序执行；账本以 `installedOn` 反映实际执行顺序；`info` 对已执行行给 `outOfOrderExecuted` 标注（D4）；`validate` 只 WARN（D1）。
  - 三策略都打印/返回统一的乱序摘要；不存在“默认继续”。
- **理由**：设计 04 §7.4（`:241-246`）。
- **备选/被拒**：
  - 缺省 `execute`：会让乱序成为默认行为，账本顺序不可预期；拒绝。
  - `ignore` 写一条 `MARKED_RAN`：把“暂不执行”变成“已应用”，不可逆；拒绝。
  - 在账本新增 `executed_order` 列：受保护变更，见 D13 备选。
- **裁定状态（lead 2026-12-23）**：`validate` 在 `execute` 下为 WARN（D1）；`fail` 的失败经单一判定器的 `ERR_DB_MIGRATION_VALIDATION_FAILED` 表达（F2）；`--out-of-order` 只声明在 validate/migrate 上（F15）。

### D8 repair 与 validate/info 的决策表

- **决策（建议）**：
  - **单一动作词表**：继续使用 `RepairOption.Kind`（RESUME/COMPENSATE/MARK_APPLIED/ALIGN_CHECKSUM/REMOVE_FAILED），不新增第二个动作枚举或 token 表。
  - 问题码 → 可用动作（`residue` 码的动作来自 `MigrationRecoveryGate` 的 `RepairOptions`；非 residue 码来自**唯一的**显式分类器；枚举/反射断言不存在第二个动作词表。lead 2026-12-23 裁定，F3）：

| 问题码 | 可用动作 | 说明 |
|---|---|---|
| `CHECKSUM_MISMATCH` | `ALIGN_CHECKSUM`（前提满足时） | 否则只能恢复迁移文件；repeatable/legacy/未注册版本不提供 |
| `MISSING_MIGRATION` | 无 | 恢复迁移文件；baseline 行豁免 |
| `OUT_OF_ORDER` | 无 | 改策略或执行 |
| `FAILED_MIGRATION` | `RESUME` / `REMOVE_FAILED` / `MARK_APPLIED` | 按 gate 的可用性 |
| `DIRTY_MIGRATION` | `RESUME` / `COMPENSATE` / `MARK_APPLIED` / `REMOVE_FAILED` | 按 gate 的可用性 |
| `RUNNING_MIGRATION` | `RESUME`（决策表证明安全时） | 否则等待进程或恢复流程 |
| `DUPLICATE_VERSION` | 无 | 修迁移文件 |
| `UNSUPPORTED_CHECKSUM_VERSION` | 无 | align 对 legacy/未注册版本拒绝 |
| `CHECKSUM_UNKNOWN` | 无 | align 对 legacy 值拒绝；只能人工修正或显式重写账本 |
| `DIALECT_UNSUPPORTED` | 无 | 换方言或改迁移 |
| `LEDGER_SCHEMA_MISMATCH` | 无（repair）；`upgrade-ledger` | 不同命令，显式列出 |
| `BASELINE_MISMATCH` | 无 | 人工修基线/账本 |
| `ROLLBACK_IMPOSSIBLE` | 无 | 补显式 `<rollback>` |

  - `validate` / `info` 输出携带这些动作（文本与 JSON），但永不自动选择；`repair` 仍要求恰好一个动作 + 显式版本 + 必要确认。
  - `repair` 的 CLI 面已存在五动作；本 WI 只补文档、错误文本（`rollback --fake` 不再是“后续工作项”）与决策表测试。
- **理由**：设计 04 §7.5（`:248-256`）；WI8 已交付动作；避免第二套动作表。
- **备选/被拒**：
  - 在 validate 内直接执行 repair：诊断命令必须只读；拒绝。
  - 为每个问题码新增专用 repair 动作：动作爆炸且与既有五动作重复；拒绝。
- **裁定状态（lead 2026-12-23，F3）**：动作来源二分已裁定；P6 的 Exit Criteria 必须分别对 residue 码与非 residue 码给出探针，并断言只有一套动作词表。

### D9 fake 的交互契约

- **决策（建议；lead 2026-12-23 已裁定 fake 行形态以设计 04 §7.6 为准，并裁定显式版本与来源确认，F10/F11）**：
  - **`migrate --fake --version V` 的管道与短路点（M5）**：取锁 → 升级门 → **只读残留检查**（有任意残留 → 拒绝，退出码 3）→ resolve migrations → baseline/过滤校验 → 写 fake 行 → 返回。它在 **WI7 恢复之前短路**：不运行恢复、不写 `DIRTY`/finalize，只写 fake 行并返回（测试断言没有任何恢复写入）。
  - **`migrate --fake --version V` 的行形态**：只对显式版本 `V`（必须在已解析集合、未应用、未过滤、高于基线）写 history 行：`state=SUCCEEDED`、`fake=true`、当前模型 checksum/checksumVersion、`installedOn`/`installedBy`、`type=VERSIONED|REPEATABLE`、分配一个 APPLY attempt（`attempt=apply_attempt=旧值+1`），**零 change 行、零 DDL、零业务语句**。写序：缺失时先插 `PENDING` 种子行，再用**单条条件更新**完成 `PENDING → SUCCEEDED(fake)`（不经过 `RUNNING`，避免崩溃留下 RUNNING 残留）。本 WI 不使用 `--target` 机制（F10）。
  - **`rollback --fake --version V`**：fake 模式**只按 V 查找 history 行 + 反向门**（该行必须是可取消的 fake 行：`SUCCEEDED+fake` 或非 baseline `MARKED_RAN`）；**不跑普通选择器/状态门、不要求 latest**（非最新 fake 行同样可取消，M6）。只做账本反向标记：`SUCCEEDED+fake → PENDING`（清 `fake`）或 `MARKED_RAN`（非 baseline）`→ PENDING`；**不执行逆操作、不建 ROLLBACK attempt、不写 change 行、不改 `apply_attempt`/checksum 审计值**。`V` 行不合格（baseline、普通 `SUCCEEDED`、`FAILED`/`DIRTY`/`RUNNING`/`ROLLING_BACK`/`ROLLED_BACK`、未知）时类型化拒绝且零写入。
  - **前置门（F6/M4）**：fake 两变体都先过 `LEDGER_UPGRADE_INCOMPLETE` 只读门与只读残留检查；**任意残留存在** → 类型化拒绝（退出码 3，F8）。残留集合统一用 `MigrationLedgerResidueScanner` 的定义（`RUNNING` / `ROLLING_BACK` / `DIRTY`，`ledger/MigrationLedgerResidueScanner.java:100-104`），不另行只写 `DIRTY`/`RUNNING`。
  - **冲突矩阵（CLI 可达；全部类型化失败、零写入）**：
    - `V` 被 ignore/context/label 过滤 → 拒绝（它本不会进入计划）。
    - `V ≤ B` 或 `V` 处已有 baseline 行 → 拒绝（fake 与 baseline 冲突，而不是被基线静默跳过）。
    - `V` 是 repeatable 迁移 → 拒绝（repeatable 总会重跑，fake 没有稳定意义）。
    - `migrate --fake` 与 `--dry-run` 同时出现 → 用法/类型化错误；`rollback --fake` 与 `--to`/`--count`/`--last`/`--allow-destructive-rollback`/`--dry-run` 同时出现 → 无意义，拒绝。
  - **引擎级显式输入测试（非 CLI 可达/竞态行）**：`V` 已应用（`SUCCEEDED`/`MARKED_RAN`）、`V` 不存在于已解析集合、`V` 在读取与写入之间被并发改动（0 行条件更新 → 类型化冲突，不重试）。
  - **来源区分与确认（F11/M7）**：`rollback --fake` 取消**任何** `SUCCEEDED+fake` 行都必须 `--confirm`（最简单且不可绕过）；审计日志记录**推断来源**供参考（该 attempt 有 change 行 → `REPAIR_MARK_APPLIED`，否则 → `MIGRATE_FAKE`），但来源不决定是否需要确认。`MARKED_RAN`（非 baseline）行不需要确认。
  - **与 checksum 的交互**：fake 行带当前 checksum；之后文件变化时 `validate` 报 `CHECKSUM_MISMATCH`（fake 行按 `SUCCEEDED` 参与比较），`repair --align-checksum` 可修。`MARKED_RAN`/baseline 跳过比较。
  - **与 validate 的交互**：fake 行是已应用，不是 pending；`migrate` 不会重跑（repeatable 除外）；`info` 显示 `APPLIED` + `fake` flag。
  - **审计**：每个 fake 写一条结构化 SLF4J 日志（方向、版本、installedBy、结果）；账本字段（`fake`/`installedOn`/`installedBy`）是持久审计。事件 SPI 归 WI20。
  - **与 `repair --mark-applied` 的关系**：二者写同一行形态（`SUCCEEDED+fake`）；`rollback --fake` 对二者一律要求 `--confirm`（M7），审计只记录推断来源。
- **理由**：设计 04 §7.6（`:258-262`）、§7.2（`:233`）、设计 01 §6.2 末尾（`:383`）。
- **备选/被拒**：
  - `migrate --fake` 写 `MARKED_RAN`（设计 04 §7.2 与状态图 `:202` 的字面写法）：不用新边、但与 §7.6 的 `fake=true` 冲突，且与 precondition `MARK_RAN` 无法区分；**lead 2026-12-23 已裁决排除**，§7.2/状态图改为 owner-doc 同步项。
  - 用 `beginApply` + `finishApply` 两步写 fake：崩溃窗口会留下 `RUNNING` 残留，fake 本应是无执行风险的纯账本操作；拒绝。
  - `rollback --fake` 执行逆操作：那不是 fake；拒绝。
- **裁定状态（lead 2026-12-23）**：以 §7.6 为准（`migrate --fake = SUCCEEDED + fake`；`rollback --fake` 取消标记）。fake 必须带显式 `--version V`（不用 target 机制）；`migrate --fake` 在只读残留检查后、WI7 恢复前短路；`rollback --fake` 只按 V 查行 + 反向门，不跑普通选择器/状态门、不要求 latest；两变体先过升级门与只读残留检查（按 `MigrationLedgerResidueScanner` 的残留集合）；取消任何 `SUCCEEDED+fake` 行需 `--confirm`，审计记录推断来源。设计 04 §7.2 的状态表述、§7.7 的拒绝入口、§8.2 的语法与设计 01 §6.2 的 fake-only 边表作为 owner-doc 同步项修正，而不是反过来改 §7.6。

### D10 CLI 命令面与退出码

- **决策（建议）**：

```
nop-cli db-migration validate [--json] [--out-of-order MODE]
nop-cli db-migration info     [--json]
nop-cli db-migration baseline --version V [--confirm]
nop-cli db-migration migrate  [--fake --version V] [--allow-existing] [--out-of-order MODE]
nop-cli db-migration rollback (--to V | --count N | --last | --version V) [--dry-run] [--allow-destructive-rollback]
nop-cli db-migration rollback --fake --version V [--confirm]
nop-cli db-migration repair   (--resume | --compensate | --mark-applied | --align-checksum | --remove-failed) --version V [--confirm] [--allow-destructive]
nop-cli db-migration upgrade-ledger [--dry-run] [--cleanup]
```

  - `--dry-run` / `--target` 仍归 WI14，不在本 WI 注册；`--json` 本 WI 只给 `validate` / `info`（lead 2026-12-23 已裁定；它们是诊断命令，结构化模型是本 WI 的交付物）；plan/migrate/rollback 的 JSON 归 WI14。
  - `--out-of-order` 只声明在 `validate` / `migrate` 上（lead 2026-12-23 裁定，F15），值写入 `MigrationEntryConfig`；不放进全局 mixin。
  - `--allow-existing` 只属 `migrate`；`--fake` 属 `migrate` 与 `rollback`，且必须带显式 `--version V`（F10）。
  - 既有 `prepare()` 契约保留：所有 `db-migration` 子命令要求 `nop.db.migration.enabled=true`，不隐式开启；`validate`/`info` 是否在禁用时也允许诊断，建议本 WI 保持不变（一致性），由 WI21/WI22 再评估。
  - 退出码（在 WI9 的 0/1/2/3 上扩展，不新增数字）。**唯一定义（lead 2026-12-23 裁定，F8/F9/M4）：任意残留（`MigrationLedgerResidueScanner` 定义：`RUNNING`/`ROLLING_BACK`/`DIRTY`）→ 3；其余前置条件/校验失败 → 1；`validate` 的 3 只用于 `DIRTY`（`FAILED`/`RUNNING` → 1，与设计 04 §8.2 一致）；逐行测试。**

| 命令 | 0 | 1 | 2 | 3 |
|---|---|---|---|---|
| `validate` | 无 ERROR（含仅 WARN） | 其他 ERROR（含 `FAILED`/`RUNNING`） | 用法 | 只有 `DIRTY_MIGRATION` |
| `info` | 正常 | 读取/一致性失败 | 用法 | 不使用 |
| `baseline` | 成功 | 其他前置条件拒绝 | 用法 | 任意残留（含 `ROLLING_BACK`） |
| `migrate --fake` | 成功 | 冲突/失败 | 用法 | 任意残留（含 `ROLLING_BACK`） |
| `rollback --fake` | 成功 | 行状态拒绝 | 用法 | 任意残留（含 `ROLLING_BACK`） |
| `migrate` / `rollback` / `repair` | 既有语义 | 既有语义（含 `ERR_DB_MIGRATION_VALIDATION_FAILED`） | 既有语义 | 既有语义 |

  - 多 querySpace 继续用 `DbMigrationExitCodes.merge`（最严重值优先）。
- **理由**：设计 04 §8.2（`:295-313`）；WI9 已定义四码（`DbMigrationExitCodes.java:28-31`）。
- **备选/被拒**：
  - 为 validate 新增退出码：破坏既有契约；拒绝。
  - `--json` 全部推迟到 WI14：已被 lead 2026-12-23 裁定排除（validate/info 的 JSON 留在本 WI）。

### D11 只读/写入口登记与锁

- **决策（建议）**：
  - `validate` / `info`：登记为 NON_COMMAND（只读门禁，不持整轮锁；设计 04 §8.5 `:330`），但仍强制主库并固定 querySpace。
  - `baseline`：COMMAND（写账本，持整轮锁）。
  - `migrate --fake` / `rollback --fake`：复用 `migrate` / `rollback` 的 COMMAND 入口（若实现为 context 选项则不新增公共方法；若新增独立方法则登记 COMMAND）。
  - `repair`：既有 COMMAND 不变。
  - `MigrationWriteEntryRegistry` 的反射覆盖测试必须更新；`IMigrationEngine` 的每个方法都要登记，`planRollback` 式的只读特例列表要加上 `validate` / `info`。
- **理由**：设计 04 §8.5 的登记纪律；`MigrationWriteEntryRegistry.java:241-248` 未登记即失败。
- **备选/被拒**：让 validate 取锁以获得一致快照：违反 §8.5 且会阻塞并发迁移；拒绝。

### D12 与 WI14 / WI20 / WI21 / WI22 的边界

- **WI14（plan / dry-run / SQL 预览 / JSON）**：本 WI 不做 `plan`、`migrate --dry-run`、`--sql`、`--target`，也不做 plan/migrate/rollback 的 JSON；本 WI 的 validate/info 结果模型与 resolved×ledger 快照应可被 WI14 的 `plan` 复用，WI14 不得复制第二套状态推导。`migrate --dry-run` 的“锁内精确”预检与本 WI 的锁内 validate 预检是两件事：前者预览语句，后者判定问题。
- **WI20（可观测性/审计）**：本 WI 只写结构化 SLF4J 日志与账本字段；不新增指标名、不定义事件 SPI。D9/D5 的审计字段是 WI20 的输入。
- **WI21（owner doc）**：`docs-for-ai/` 的 db-migration owner doc 与 legacy 迁移指南归 WI21；本 WI 只更新 CLI runbook（既有 owner doc）与 `ai-dev/design/` 的规范澄清。
- **WI22（多 querySpace/加固）**：本 WI 复用既有逐 querySpace 顺序循环与退出码合并，不新增并行/聚合/跨库原子性；validate/info 的多 querySpace 输出格式是逐库的。性能与安全审查归 WI22。
- **WI17/WI18/WI19**：真库矩阵、EQL 数据面、schema meta/diff SPI 不在本 WI；本 WI 的方言相关问题只在 H2 上验证。
- **WI12**：`MARK_RAN` 已交付；本 WI 消费它并补 `rollback --fake` 的反向边。

### D13 账本与状态机的最小扩展

- **决策（建议）**：
  - 不修改 `app.orm.xml`：`type` / `baseline` / `fake` 列已存在（`app.orm.xml:58-59,82-83,84-85`）。
  - 新增**只属于显式 fake/baseline 操作**的状态边（与既有 repair-only 边同形态，普通 migrate/rollback 不可用）：
    - fake apply：`PENDING → SUCCEEDED`（单条条件更新，`fake=true`，同一次更新分配 attempt）。
    - fake unapply：`SUCCEEDED(fake) → PENDING`、`MARKED_RAN → PENDING`（后者当前是 `UNSUPPORTED`，`LedgerStateMachine.java:65`）。
    - baseline：无行时先按既有 `insertHistoryIfAbsent` 落 `PENDING` 种子行，再用**已支持的 `PENDING → MARKED_RAN` 边**（`LedgerStateMachine.java:56`）做条件更新并同时写 `baseline=true`；不新增初始状态（初始伪状态仍只有 `PENDING`，`:52`）。
  - 所有写入都是带期望状态的 fencing 更新；0 行 = 并发冲突，类型化失败，不重试（设计 01 §6.3）。
  - **执行顺序**：不新增列，用 `installedOn` 推导（D4）。
  - 这些 fake-only / baseline 边表必须同步进设计 01 §6.2（**不只是状态图标签**，lead 2026-12-23 裁定，F17）。
- **备选/被拒**：
  - 新增 `executed_order` / `fake_origin` 列：更精确但属于 ORM 模型受保护变更，需 lead 批准与 WI2 式升级流程；本 WI 不默认做，登记为 deferred。
  - 用 `attempt` 的全局单调性表达执行顺序：attempt 是每版本序列，不是全局序；拒绝。

## Execution Plan

> **Phase 依赖是硬约束**：P1a（validate 问题模型、判定器、只读命令）是 P1b–P6 的前置；P1b（`migrate` 预检、命令顺序、行为变更）依赖 P1a；P2（info）复用 P1a 的快照与问题模型并成为 P3–P6 的展示证据；P3（baseline）在 P1b 的顺序骨架上插入接管探测，并先于 P4（out-of-order 的基线抑制）与 P5（fake 的 baseline 冲突）；**P4 不依赖 P5**（fake 行用已交付的 `repair --mark-applied` 构造）；P5（fake）先于 P6（repair 决策表需覆盖 fake 行）；P7 依赖 P1a–P6 全部 Exit Criteria 为 `[x]`。每个 Phase 的 Exit Criteria 全部 `[x]` 后才能把 Status 改为 `completed`。
>
> **执行证据口径**：构建/测试一律先走 nop-ib（`~/nop-ib/bin/ib-run check|test --paths … --json`）；并发或快路径不可用时按 AGENTS.md 记录原因并回退 Maven。共享面（roadmap 状态、daily log）在并行模式下由 coordinator 串行写入。

### Phase 1a - `validate` 问题模型、判定器与只读命令

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（问题模型与判定器、`MigrationEngine` 的 validate 入口、`MigrationContext` 的 out-of-order 策略值）、`.../ledger/`（复用只读快照/结构探测）、`.../api/IMigrationEngine.java`（validate）、`MigrationWriteEntryRegistry.java`、`DbMigrationErrors.java`、`MigrationEntryConfig.java`、`MigrationContextFactory.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（`CliDbMigrationCommand.java`、新增 `CliDbMigrationValidateCommand.java`）；`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（新增 `TestMigrationValidate`，更新 `TestMigrationWriteEntryRegistry`、`TestMigrationEngineFacade`）；`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/`（`TestCliDbMigrationCommand`、`TestNopDbMigrationCommandFactory`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.1/§8.2；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D1（问题码词表、严重级、判定来源、豁免、优先级、legacy 处理）。
- [x] `Decision`：D2（只读、快照、输出、退出码、F9 的 3 只用于 DIRTY）。
- [x] `Feature`：问题词表（设计 12 码 + `CHECKSUM_UNKNOWN` + `EXISTING_SCHEMA_WITHOUT_LEDGER`）与结构化问题条目（code/severity/version/message/detail/source）。
- [x] `Feature`：resolved×ledger 只读快照（重复版本、缺失、过滤、有效基线、out-of-order 策略）。
- [x] `Feature`：全部问题码的判定（含 D1 的豁免与优先级、F12 的多问题排序、legacy 校验和的独立 WARN 码、每个变更的方言渲染检查、空解析集一律 FUTURE）。
- [x] `Feature`：`validate` 门面入口与 CLI 子命令（文本 + JSON，D10 裁定 JSON 归属）。
- [x] `Fix`：CLI runbook 的“尚未注册”清单与 validate 条目同步（同时修正 WI11 已注册多版本回滚的过期描述）。
- [x] `Proof`：每个问题码至少一个构造用例（正例）+ 至少一个豁免/不误报负例。
- [x] `Proof`：`validate` 零写入（history/change 行数与内容指纹前后一致；账本不存在时不建表）。
- [x] `Proof`：同一版本多个问题按优先级排序、动作取最高优先级（F12）；`MISSING_MIGRATION` 不含 `PENDING`/`ROLLED_BACK` 孤儿行。
- [x] `Proof`：空解析集时账本行全部显示 `FUTURE`（F16）。
- [x] `Proof`：未知账本 token 是类型化失败，不是 `PENDING`。

Exit Criteria:

> 每个 Phase 完成后必须逐条勾选；全部 `[x]` 后才能把 Status 改为 `completed`。

- [x] 14 个问题码（13 设计码 + 非设计扩展码 `CHECKSUM_UNKNOWN`）每个都有具名测试用例，断言精确的 `code` 与 `severity`；测试清单可逐行对应 D1 表。
- [x] `OUT_OF_ORDER` 三策略严重级矩阵有测试：`fail→ERROR`、`ignore→WARN`、`execute→WARN`（lead 2026-12-23 裁定）。
- [x] 每个“豁免/边界”行都有不误报负例：repeatable checksum、`MARKED_RAN`、baseline、基线以下、模型缺失 vs 未注册 checksum 的互斥、`HEALABLE` 账本不算 mismatch。
- [x] `validate` 文本与 JSON 输出字段集合固定；空问题集、仅 WARN、多 ERROR 三种形态各有断言。
- [x] 退出码按 D2/F9：无 ERROR→0；只有 `DIRTY_MIGRATION`→3；`FAILED`/`RUNNING`/其他 ERROR→1；非法选项→2。
- [x] **端到端验证**：从 `MainCommand` 的 `db-migration validate` 入口跑通“建库→应用→改文件→validate 报 CHECKSUM_MISMATCH→JSON 可解析”的完整路径。
- [x] **无静默跳过**：问题码枚举全覆盖（穷举测试）；未知账本 token 响亮失败；没有返回空列表冒充“全部通过”的分支。
- [x] owner-doc：设计 04 §7.1 已同步 `EXISTING_SCHEMA_WITHOUT_LEDGER`（第 13 个设计码）、`execute→WARN`、方言检查范围与 §8.2 的 validate/info JSON 说明；`CHECKSUM_UNKNOWN` 在计划中标注为非设计扩展码（不入设计码表）；CLI runbook §5 的 validate 条目与“尚未注册”清单已更新。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式由 coordinator 串行写入）。

### Phase 1b - `migrate` 锁内预检、命令顺序与行为变更

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`（预检调用、F5 顺序骨架、F14 阻断集合、`validateChecksum` 行为变更）、`core/MigrationDiagnostic.java`（增加 `code` 字段）、`core/MigrationResult.java`、`DbMigrationErrors.java`；`src/test/java/io/nop/db/migration/core/`（新增 `TestMigrateInLockValidation`，更新 `TestMigrationEngine`）；`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §八、`04-execution-recovery-and-operations.md` §7.1；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D3（单一判定器、F5 命令顺序与错误优先级、F14 阻断集合）。
- [x] `Feature`：钉死顺序骨架：取锁 → 只读升级门 → resolve → （P3 插入接管探测）→ bootstrap → 残留恢复 → validate 预检 → 执行。
- [x] `Feature`：预检聚合问题并抛 `ERR_DB_MIGRATION_VALIDATION_FAILED`（参数为问题码列表，`OUT_OF_ORDER` 只是 detail）。
- [x] `Feature`：F14 阻断集合（pending/selected 版本 + 全局账本/状态问题）。
- [x] `Feature`：WARN 诊断携带问题码（`MigrationDiagnostic.code`）并经 `MigrationResult` 返回。
- [x] `Fix`：删除分类器另抛 `ERR_DB_MIGRATION_OUT_OF_ORDER` 的路径（F2）。
- [x] `Fix`：`validateChecksum=false` 不再能绕过命令级 checksum 预检（有意行为变更，测试钉住）。
- [x] `Proof`：pending 版本自身的问题（`OUT_OF_ORDER` fail / `DUPLICATE_VERSION` / `BASELINE_MISMATCH`）→ 零执行、零种子行（baseline 行经账本 store 直接播种，不依赖 P3 命令）。
- [x] `Proof`：已应用高版本的 checksum 漂移**不永久阻断** pending 低版本（F14），且作为诊断出现在结果中。
- [x] `Proof`：错误优先级逐分支（锁 > 升级门 > 模型 > 接管 > bootstrap > 残留 > 预检）；模型失败 + 残留时残留阻断（WI7 F2）。
- [x] `Proof`：WARN-only（如 `ROLLBACK_IMPOSSIBLE`、`ignore`/`execute` 下的 `OUT_OF_ORDER`）不阻止 `migrate`。

Exit Criteria:

- [x] 顺序骨架有调用顺序探针，逐分支断言错误优先级。
- [x] **接线验证**：`migrate` 的预检调用与 validate 命令同一判定器（探针/记录型断言），不是测试直接调用判定器。
- [x] `nop-persistence/nop-db-migration/src/main/java` 内 grep 不存在 `ERR_DB_MIGRATION_OUT_OF_ORDER`；`fail` 策略的乱序失败由 `ERR_DB_MIGRATION_VALIDATION_FAILED` 携带 `OUT_OF_ORDER` detail。
- [x] F14 阻断/不阻断矩阵逐行有测试（含 applied checksum 不阻断）。
- [x] `validateChecksum=false` 仍被预检阻断的测试通过。
- [x] **端到端验证**：`MainCommand → migrate` 在“待执行低版本 + 已应用高版本 checksum 漂移”场景成功执行低版本并输出诊断；在“pending 版本乱序 fail”场景零执行。
- [x] **无静默跳过**：预检没有 `continue` 式放过；不支持的策略值/未知问题码响亮失败。
- [x] owner-doc：设计 01 §八 与 04 §7.1 记录 F14 的阻断集合收窄与 `validateChecksum` 行为变更；CLI runbook 已更新。
- [x] `ai-dev/logs/` 对应日期条目已更新。

> 执行记录（coordinator 2026-12-23）：前两个执行者分别因 AI provider 错误与超时失败但留下可用改动；第三次接续完成。模块全量：103 suites / **1191 tests / 0 failures / 0 errors / 0 skipped**（直接 Maven）。


### Phase 2 - `info` 12 状态推导与输出

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（info 推导与结果模型、`MigrationEngine.info`）、`.../api/IMigrationEngine.java`、`MigrationWriteEntryRegistry.java`、`DbMigrationErrors.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（`CliDbMigrationCommand.java`、新增 `CliDbMigrationInfoCommand.java`）；`src/test/java/io/nop/db/migration/core/`（新增 `TestMigrationInfo`，更新 `TestMigrationWriteEntryRegistry`、`TestMigrationEngineFacade`）；`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/`；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.2；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Proof`

- [x] `Decision`：D4（12 状态、推导优先级、`FUTURE`/`MISSING`、`IGNORED` 优先级、字段、排序、输出、退出码）。
- [x] `Feature`：resolved×ledger 状态推导（12 token，纯推导不存储）。
- [x] `Feature`：`info` 门面入口与 CLI 子命令（文本表 + JSON）。
- [x] `Feature`：flags（fake/baseline/markedRan/ignored/outOfOrder/outOfOrderExecuted）与 `ledgerState` 原始 token 保留。
- [x] `Proof`：12 个状态每个至少一个构造用例（resolved×ledger 组合表）。
- [x] `Proof`：优先级用例（baseline+fake、filtered+applied、missing vs future、out-of-order vs pending、ROLLING_BACK→RUNNING、`PENDING` 行与无行在 `≤ B` 时都显示 `BASELINE`，`DIRTY`/`FAILED`/`RUNNING` 不适用；baseline 行经账本 store 直接播种，不依赖 P3 命令）。
- [x] `Proof`：`info` 零写入（指纹）；未知 token 类型化失败；排序按版本比较器（repeatable 最后）。
- [x] `Proof`：已应用行不被隐藏（`ledgerState`/`applied` 断言）。

Exit Criteria:

- [x] 12 状态矩阵齐全，每个状态映射到 fixture 与断言；没有“无测试的状态”。
- [x] 未知 history/change state → 类型化失败，不显示为任何 12 状态。
- [x] `info` 不写账本、不建表、不取整轮锁（命令登记为 NON_COMMAND，覆盖测试通过）。
- [x] 文本与 JSON 字段稳定；`--json` 可被解析且不含 before-image 内容。
- [x] 退出码：正常 0；读失败/未知 token 1；用法 2。
- [x] **端到端验证**：`MainCommand → db-migration info` 对“已应用 + pending + marked-ran + baseline + missing”混合账本输出正确行。
- [x] **接线验证**：CLI 命令调用引擎的 info 入口（工厂注入断言），不是测试自己推导。
- [x] **无静默跳过**：`P ∪ H` 中每个版本恰好一个显示状态，无遗漏、无重复；未知输入失败。
- [x] owner-doc：若 `FUTURE`/`IGNORED` 语义需要澄清，已同步设计 04 §7.2；CLI runbook 已更新。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 在验收后串行写入 `ai-dev/logs/2026/12-23.md`）。

### Phase 3 - `baseline` 命令、有效基线与存量库接管门

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/`（baseline 条件插入/更新）、`.../core/`（baseline 入口、有效基线与 below-baseline 解析、migrate 接管门与 `--allow-existing`、`MigrationEntryConfig` 的 `baseline-version`）、`.../api/IMigrationEngine.java`、`MigrationWriteEntryRegistry.java`、`DbMigrationErrors.java`、`MigrationContextFactory.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（新增 `CliDbMigrationBaselineCommand.java`、`CliDbMigrationMigrateCommand.java`、`DbMigrationOptions.java`）；`src/test/java/io/nop/db/migration/core/`（新增 `TestMigrationBaseline`、`TestExistingSchemaGuard`，更新 `TestMigrationWriteEntryRegistry`、`TestMigrationEngineFacade`、`TestMigrationContextFactory`、`TestMigrationEntryConfig`）；`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/`；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.3/§8.1/§8.2；`01-architecture-baseline.md` §十；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D5（BASELINE 行形态、有效基线、below-baseline、命令前置条件、`baseline-version` 语义）。
- [x] `Decision`：D6（接管门条件、探测来源、`--allow-existing`、无法探测时的缺省）。
- [x] `Feature`：baseline 行写入（不分配新的 APPLY attempt、保留 seed 形态 `apply_attempt=0`、无 change 行、`fake` 保持 null 且断言不为 true）。
- [x] `Feature`：有效基线与 below-baseline 解析，被 `migrate` / `validate` / `info` 共用。
- [x] `Feature`：`baseline` 门面入口与 CLI 子命令（`baseline --version V [--confirm]`；提高基线需 `--confirm`）。
- [x] `Feature`：`migrate` 接管门与 `--allow-existing`（锁内、引导前取样）。
- [x] `Feature`：`baseline` 先过 `LEDGER_UPGRADE_INCOMPLETE` 只读门与只读残留检查（任意残留含 `ROLLING_BACK` → 退出码 3）。
- [x] `Fix`：`migrate` 跳过基线以下迁移且不落种子行（当前会执行）。
- [x] `Proof`：接管端到端：已建表存量库 + 无账本 → `migrate` 拒绝；`baseline V` → `migrate` 只执行 `> V`；`≤ V` 的文件零执行、零种子行。
- [x] `Proof`：baseline 行字段断言（type/state/baseline/`fake != true`（保持 null，不写 false）/attempt/`applyAttempt=0`/change 行数）。
- [x] `Proof`：全部拒绝面（repeatable、降低基线、已应用低于 V、V 处非 PENDING 行、V 处 PENDING 但 `attempt≠0` 或已有 change 行、fake 行）。
- [x] `Proof`：`BASELINE_MISMATCH` 的 validate 用例由真实 baseline 命令构造（不是手工塞行）。
- [x] `Proof`：`info` 对 baseline 行与基线以下迁移的显示。
- [x] `Proof`：非空 schema 探测三分支各有测试：引用表存在→拒绝；全不存在→放行；无可探测迁移表→WARN 后放行。
- [x] `Proof`：`validate` 对同一探测发出 `EXISTING_SCHEMA_WITHOUT_LEDGER` WARN，与 `migrate` 拒绝成对断言（F13）。

Exit Criteria:

- [x] `baseline` 成功写一行且只写一行；对同一版本再次执行（行已是 baseline）类型化拒绝、不重复写；其余前置条件拒绝时零写入（内容指纹）。
- [x] 有效基线以下/等于基线的已解析迁移在 `migrate` 中零执行、零种子行；`info` 显示 BASELINE；`validate` 不报 `OUT_OF_ORDER`。
- [x] 已应用版本低于基线 → `BASELINE_MISMATCH` ERROR，`migrate` 预检阻断。
- [x] 存量库接管门：非空库 + 无账本 → 类型化拒绝；`baseline` 后放行；`--allow-existing` 放行但不写基线行；空库不拒绝。
- [x] `baseline` 在升级未完成或存在任意残留（含 `ROLLING_BACK`）时被拒绝；后者退出码 3。
- [x] `nop.db.migration.baseline-version` 作为内存下界：低于等于它的迁移不执行、不落种子行、不写账本行；提高基线只能向前且需显式确认，降低基线类型化拒绝。
- [x] **端到端验证**：存量库（含一张已存在的业务表 + 一个已应用迁移文件）→ baseline 接管 → migrate 只跑新版本 → info 展示 → 再 migrate no-op。
- [x] **接线验证**：`migrate`、`validate`、`info` 三处使用同一有效基线判断器（探针/记录型断言）。
- [x] **无静默跳过**：基线以下被跳过时 `info` 有明确 BASELINE 显示、`migrate` 结果有结构化摘要；不存在“因为 continue 所以看不见”的分支。
- [x] owner-doc：设计 04 §7.3/§8.1/§8.2、设计 01 §十（`baseline-version` 语义）已同步或明确 No owner-doc update required；CLI runbook 已更新。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入）。

> 执行记录（2026-12-23）：nop-ib 快路径因共享工作区 pom 变化导致构建模型过期而不可用（AGENTS.md 记录原因），回退直接 Maven（zulu-26）。模块全量 **1234 tests / 0 failures / 0 errors**；`nop-cli-core` 的 `TestCliDbMigrationCommand` **26 tests / 0 failures**。

### Phase 4 - out-of-order 三策略

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（策略枚举、分类器、`MigrationEngine` 执行路径、`MigrationResult` 结构化摘要、`MigrationContext`/`MigrationEntryConfig`/`MigrationContextFactory`）、`.../ledger/`（如需）、`DbMigrationErrors.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationMigrateCommand.java`、`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationValidateCommand.java`（`--out-of-order` 只在这两个命令上，F15）；`src/test/java/io/nop/db/migration/core/`（新增 `TestOutOfOrderPolicy`，更新 validate/info 测试）；`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/`；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.4/§7.1；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Proof`

- [x] `Decision`：D7（三策略语义、缺省、已应用最大版本、基线抑制、repeatable 排除、账本记录）。
- [x] `Feature`：`nop.db.migration.out-of-order` 严格解析与 context 传递（未知值类型化失败）。
- [x] `Feature`：乱序分类器（`fail`/`ignore`/`execute`）与命令结果结构化摘要。
- [x] `Feature`：`fail` 在任何执行/种子行前类型化失败。
- [x] `Feature`：`ignore` 零账本写入并返回被跳过版本列表。
- [x] `Feature`：`execute` 正常执行，`info` 标注 `outOfOrderExecuted`。
- [x] `Feature`：CLI `--out-of-order` 选项（只声明在 `validate` / `migrate` 上，F15）。
- [x] `Proof`：三策略端到端（已应用 V2 后加入 V1 文件）：fail 阻断；ignore 跳过且零行；execute 执行且账本有时间顺序。
- [x] `Proof`：repeatable 不参与；基线以下不参与；fake/MARKED_RAN 计入最大已应用版本（fake 行用**已交付的 `repair --mark-applied`** 构造，P4 不依赖 P5）。
- [x] `Proof`：validate 严重级矩阵（fail ERROR；ignore/execute WARN，按 D1 裁定）。
- [x] `Proof`：未知配置值类型化失败；CLI 覆盖配置文件。

Exit Criteria:

- [x] 三策略各有端到端测试，断言执行/不执行与账本行数；不存在“策略值被读取但从未影响执行”的空接线。
- [x] `ignore` 的账本零写入（内容指纹）且命令结果列出被跳过版本。
- [x] `execute` 后 `info` 的可观察标注成立；`installedOn` 缺失时标 unknown 而不猜测。
- [x] `fail` 的阻断发生在任何种子行之前。
- [x] validate 严重级与策略一致，且 `migrate` 预检不会让 `execute` 永远不可用。
- [x] **端到端验证**：`MainCommand → migrate --out-of-order execute/ignore/fail` 三条路径。
- [x] **接线验证**：策略值从配置/CLI 进入判定器与执行路径（两处断言），不是只在测试里设置。
- [x] **无静默跳过**：`ignore` 有显式结果，不是 `continue`；未知值失败。
- [x] owner-doc：设计 04 §7.4 已同步；`execute` 严重级与 §7.1 一致（WARN），无需偏离裁定；CLI runbook 已更新。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入）。

> 执行记录（2026-12-23）：nop-ib 快路径因共享工作区 pom 变化导致构建模型过期而不可用（AGENTS.md 记录原因），回退直接 Maven（zulu-26）。`nop-db-migration` 全模块 **1243 tests / 0 failures / 0 errors / 0 skipped**（高于 WI12 的 1139 基线）；`nop-cli-core` 的 `TestCliDbMigrationCommand` **32 tests / 0 failures**。并发会话在共享工作区同时构建，首轮全模块运行曾因 `nop-xlang` 目标目录被并发重建而假失败，静默窗口重跑后全绿。

### Phase 5 - `fake`（`migrate --fake` / `rollback --fake`）

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/ledger/`（fake-only 条件更新）、`.../core/`（fake 写入口、`migrate`/`rollback` 的 fake 变体、冲突判定、结果载体）、`.../api/IMigrationEngine.java`（如需独立入口）、`MigrationWriteEntryRegistry.java`、`DbMigrationErrors.java`、`ledger/LedgerStateMachine.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationMigrateCommand.java`、`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliDbMigrationRollbackCommand.java`（`--fake` / `--version` / `--confirm`）；`src/test/java/io/nop/db/migration/core/`（新增 `TestFakeMarking`、`TestFakeConflicts`，更新 `TestRepairLedgerActions`、`TestRollbackLedgerLifecycle`）；`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/`；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.2/§7.6/§7.7；`01-architecture-baseline.md` §6.2；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Fix | Proof`

- [x] `Decision`：D9（fake 行形态、写路径、`rollback --fake` 反向标记、冲突矩阵、checksum/baseline/validate 交互、审计）。
- [x] `Decision`：按 lead 2026-12-23 裁定记录「§7.6 为准」，并同步修正设计 04 §7.2、§7.7 的拒绝入口与设计 01 §6.2 的 fake-only **边表**（不只标签，F17；owner-doc 项）。
- [x] `Feature`：`migrate --fake --version V` 单条条件 `PENDING → SUCCEEDED(fake)`（无 RUNNING 窗口、无 change 行；不用 target 机制）。
- [x] `Feature`：`rollback --fake --version V` 反向标记（`SUCCEEDED(fake) → PENDING`、`MARKED_RAN → PENDING`），fake 模式只接受 `--version` 选择器。
- [x] `Feature`：fake 两变体先过 `LEDGER_UPGRADE_INCOMPLETE` 只读门与只读残留检查（任意残留含 `ROLLING_BACK` → 退出码 3）。
- [x] `Feature`：`migrate --fake` 在残留检查后、WI7 恢复前短路：不运行恢复、不写 `DIRTY`/finalize，只写 fake 行并返回。
- [x] `Feature`：`rollback --fake` 只按 V 查行 + 反向门，不跑普通选择器/状态门、不要求 latest（非最新 fake 行可取消）。
- [x] `Feature`：取消任何 `SUCCEEDED+fake` 行需 `--confirm`；审计记录推断来源（change 行 → `REPAIR_MARK_APPLIED`，否则 `MIGRATE_FAKE`）供参考，不决定确认要求。
- [x] `Feature`：fake-only 状态边注册与普通命令不可达的证明。
- [x] `Feature`：冲突判定（CLI 可达：过滤、baseline、repeatable、互斥选项；引擎级显式输入：已应用、不存在、并发改动）。
- [x] `Fix`：rollback 错误文本中的“后续工作项”改为已实现路径。
- [x] `Proof`：fake 后 `info=APPLIED+fake`、`validate` 不视为 pending、`migrate` no-op。
- [x] `Proof`：`rollback --fake` 后回到 `PENDING`，下一次 `migrate` 真正执行（端到端）。
- [x] `Proof`：fake 后改文件 → `CHECKSUM_MISMATCH`；`repair --align-checksum` 后消失。
- [x] `Proof`：`repair --mark-applied` 产生的 fake 行可被 `rollback --fake --confirm` 取消，来源写入审计。
- [x] `Proof`：冲突矩阵每行类型化失败且零写入。
- [x] `Proof`：fake 零业务 SQL、零 change 行（探针 + 行数断言）。

Exit Criteria:

- [x] `migrate --fake` 只写 history 行；无 DDL/DML、无 change 行（探针断言）。
- [x] `rollback --fake` 只改账本标记；不建回滚 attempt、不执行逆操作、不改正向行。
- [x] fake 行被 `validate` 当作已应用（不是 pending），并被 `info` 显示为 `APPLIED` + fake flag。
- [x] fake 与 baseline 冲突：`≤ B` 或已有 baseline 行 → 类型化拒绝，零写入。
- [x] fake 与 checksum 冲突：文件变化后 validate 报码，repair 可修；不会被静默当成功。
- [x] fake 已应用版本 / 不存在版本 / 并发改动 → 类型化拒绝，零写入（引擎级显式输入测试）。
- [x] fake 变体在升级未完成或存在任意残留（含 `ROLLING_BACK`）时被拒绝（升级门/残留门；后者退出码 3）。
- [x] `migrate --fake` 不运行恢复：测试断言残留行/`DIRTY` 行没有被 finalize 或改写，也没有恢复写入。
- [x] `rollback --fake --version V` 对**非最新** fake 行成功，且不经过普通选择器/状态门。
- [x] `--fake` 与 `--dry-run` 等互斥组合是用法/类型化错误。
- [x] **端到端验证**：fake 应用 → info → migrate no-op → rollback --fake --confirm → migrate 真执行。
- [x] **接线验证**：CLI 的 `--fake` 进入引擎 fake 路径（工厂注入/结果断言），不是 CLI 自己改账本。
- [x] **无静默跳过**：每个冲突都有错误码；没有“fake 失败但命令返回 0”的分支。
- [x] owner-doc：设计 04 §7.2/§7.6 的矛盾已按裁定修正；§7.7 拒绝入口列表包含 baseline/fake；设计 01 §6.2 的 fake-only 边表同步（不只标签）；CLI runbook 已更新。
- [x] `ai-dev/logs/` 对应日期条目已更新。

> 执行记录（2026-12-23）：nop-ib 共享队列被并发会话长时间占满（>20 分钟），按 AGENTS.md 记录原因后回退直接 Maven（zulu-26，offline）。`nop-db-migration` 全模块 **1280 tests / 0 failures / 0 errors / 0 skipped**（高于 Phase 4 的 1243）；`nop-cli-core` 的 db-migration CLI 测试 **58 tests / 0 failures**（`TestCliDbMigrationCommand` 38、`TestNopDbMigrationCommandFactory` 4、`TestCliDbMigrationInfoCommand` 6、`TestCliDbMigrationValidateCommand` 10）。`ai-dev/logs/` 由 coordinator 在验收后串行写入（并行模式），本条 Exit 已勾选并注明。

### Phase 6 - `repair` 与 validate/info 的决策表对齐

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/`（问题码→动作推导、`MigrationRecoveryGate`/`RepairOptions` 对接、validate/info 输出）、`.../ledger/`（如需）、`DbMigrationErrors.java`；`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/`（`repair` 文档/错误文本，必要时退出码）；`src/test/java/io/nop/db/migration/core/`（新增 `TestDiagnosticsRepairMatrix`，更新 `TestRepairEntry`、`TestRepairLedgerActions`、`TestRepairResume`）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §7.5；`docs-for-ai/03-runbooks/nop-cli-and-lint-gate.md` §5

- Item Types: `Decision | Feature | Proof`

- [x] `Decision`：D8（问题码→动作表、单一词表、来源、不可修项的显式分类）。
- [x] `Feature`：validate/info 条目携带可用动作（residue 码走 `MigrationRecoveryGate` 的 `RepairOptions`；非 residue 码走唯一的显式分类器）。
- [x] `Feature`：`repair` 与决策表的一致性检查（不新增第二动作表）。
- [x] `Fix`：`repair` CLI/错误文本与已实现的 `rollback --fake` 对齐。
- [x] `Proof`：每个可修问题码：构造 → repair 动作 → `validate` 干净（逐码一行证据）。
- [x] `Proof`：`FAILED_MIGRATION` 的可用动作包含 `RESUME`，且 `repair --resume` 在构造的 `FAILED` 行上被实际接受（不是只出现在表里）。
- [x] `Proof`：每个不可修问题码：不提供动作，`repair` 对应动作类型化拒绝。
- [x] `Proof`：`LEDGER_SCHEMA_MISMATCH` 只指向 `upgrade-ledger`，不被伪装成 repair 动作。
- [x] `Proof`：动作词表唯一（枚举/反射断言没有第二个 action enum 或 token 表）。

Exit Criteria:

- [x] D8 表逐行有测试：可修码有“修复后干净”，不可修码有“无动作 + 拒绝”。
- [x] validate/info 的文本与 JSON 都携带动作信息，且与 `repair` 实际接受的动作一致。
- [x] 没有自动选择动作的路径：`repair` 缺动作仍是用法错误 2，多动作仍是类型化错误。
- [x] **端到端验证**：`validate` 报 `CHECKSUM_MISMATCH` → `repair --align-checksum --version V --confirm` → `validate` 0。
- [x] **接线验证**：residue 码的动作来自 `MigrationRecoveryGate`（探针），非 residue 码的动作来自唯一的显式分类器（探针）；枚举/反射断言不存在第二个动作词表。
- [x] **无静默跳过**：每个问题码在决策表中恰好一行，未分类码构建期失败。
- [x] owner-doc：设计 04 §7.5 已同步（若动作可用性口径需要澄清）；CLI runbook 已更新。
- [x] `ai-dev/logs/` 对应日期条目已更新（并行模式：coordinator 串行写入 `ai-dev/logs/2026/12-23.md`）。

> 执行记录（2026-12-23）：nop-ib 服务被并发会话的全 reactor 测试长时间占用（排队 >10 分钟无进展，且共享工作区并发构建），按 AGENTS.md 记录原因后回退直接 Maven（zulu-26，offline）。`nop-db-migration` 全模块 **1297 tests / 0 failures / 0 errors / 0 skipped**（高于 Phase 5 的 1280；新增 `TestDiagnosticsRepairMatrix` 18 项）；收口后 focused 重跑 `TestRepairEntry` 10、`TestMigrationInfo` 18、`TestDiagnosticsRepairMatrix` 18、`TestMigrationValidate` 37（均 0 failures）；`nop-cli-core` 的 db-migration CLI 测试 **58 tests / 0 failures**（`TestCliDbMigrationCommand` 38、`TestNopDbMigrationCommandFactory` 4、`TestCliDbMigrationInfoCommand` 6、`TestCliDbMigrationValidateCommand` 10）。

### Phase 7 - 端到端矩阵、回归、文档同步与收口

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/`（跨命令 E2E journey）、`nop-runner/nop-cli-core/src/test/java/`（CLI E2E）、`ai-dev/design/nop-db-migration/`（最终语义核对）、本计划文件

- Item Types: `Proof | Follow-up`

- [x] `Proof`：命名端到端场景，逐状态断言（`TestWi13EndToEndJourney` 7 项；A/C 另有 CLI 入口版本 `TestCliDbMigrationJourneyScenarios` 2 项）：
  - Scenario A「诊断与修复」：空库 → migrate → 改文件 → validate 报 `CHECKSUM_MISMATCH` → repair align → validate 0。
  - Scenario B1「接管」：存量库 → migrate 拒绝 → baseline V → migrate 只跑 >V → 再 migrate no-op。
  - Scenario B2「乱序三策略」：已应用 V2 后加入 V1 文件 → fail 阻断 / ignore 跳过且零行 / execute 执行且 info 标注。
  - Scenario B3「info 状态」：混合账本（applied/pending/marked-ran/baseline/missing/future/out-of-order/fake）→ info 逐行状态与 flags。
  - Scenario C「fake 生命周期」：migrate --fake --version V → info `APPLIED+fake` → migrate no-op → 改文件 validate 报 mismatch → rollback --fake --version V → migrate 真执行。
  - Scenario D「退出码与残留」（表驱动）：DIRTY → validate 3；RUNNING/FAILED → validate 1；baseline/fake 遇任意残留（含 ROLLING_BACK）→ 3；其余前置条件 → 1；用法错误 → 2。
- [x] `Proof`：冲突矩阵汇总（fake×baseline、fake×checksum、baseline×applied-below、out-of-order×baseline、out-of-order×repeatable、validate×unknown-token）——`TestWi13ConflictMatrix` 6 项，每行都实际执行并断言类型化失败或显式非静默结果。
- [x] `Proof`：全模块回归（nop-ib；不可用时记录原因并回退 Maven），不低于 WI12 的 1139 测试基线：nop-ib **1312 run / 10 failed**（9 个两进程测试在 junit-fork 下缺 `surefire.test.class.path`、1 个时序敏感的锁续期测试），按 AGENTS.md 记录原因后用 Maven 回退复核 **1312 tests / 0 failures / 0 errors / 0 skipped**（见下方执行记录）。
- [x] `Proof`：`nop-cli-core` 相关测试全绿（`TestCliDbMigrationCommand` 38、`TestCliDbMigrationInfoCommand` 6、`TestCliDbMigrationValidateCommand` 10、`TestNopDbMigrationCommandFactory` 4、`TestCliDbMigrationExitCodeScenarios` 7、`TestCliDbMigrationJourneyScenarios` 2；合计 67 tests / 0 failed）。
- [x] `Proof`：Checkstyle / 零裸 JDBC 源码扫描 / hollow scan 通过（`TestCheckstyleIllegalImport`、`TestZeroBareJdbcSourceScan` 随模块回归全绿；`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0，0 findings）。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` 退出码 1，但**本计划增量 error 为 0**：2 个 error 全部在并发会话的未跟踪文件 `ai-dev/testing/fixtures/e1/README.md`（`git ls-files` 无此文件，不在 HEAD，也不在本计划变更集）；本计划文件只有 5 条 warning（`core/...` 相对路径式引用），0 error。
- [x] `Proof`：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2675-wi13-diagnostics-and-adoption.md --strict` 退出码 0（closure 写入前 Plan Status 为 active；closure 写入后 2026-12-24 重跑仍为 0）。
- [x] `Follow-up`：独立子 agent closure audit（不得由执行者自查），证据写入本计划 `Closure` 段。**由 lead 发起，auditor = `wi13-closure-auditor`；执行者未请求、未自查。**
- [x] `Follow-up`：roadmap WI13 状态与共享面同步已移交 lead/coordinator（本计划不改 roadmap 状态块、不写 daily log）；executor 侧无剩余动作。**共享面，执行者不写。**

Exit Criteria:

- [x] roadmap WI13 三条出口锚点逐条有证据：每个问题码构造用例、baseline 接管存量库、fake 与 checksum/baseline 冲突显式失败（映射表见下方执行记录）。
- [x] 12 个 info 状态与全部问题码在 E2E 或 focused 测试中至少各被引用一次；无孤立实现（`TestWi13EndToEndJourney#testScenarioB3_InfoStatesOfAMixedLedger` 对 12 个枚举值逐一断言；`TestMigrationValidate` 覆盖 14 个问题码）。
- [x] 全模块与 CLI 测试通过；没有为了绿而删除/弱化既有测试（只新增测试与 fixture）。
- [x] 三脚本退出码均为 0（或按记录的基线证明增量 0）：hollow scan 0、check-plan-checklist 0、check-doc-links 1 且增量 error 0（2 个 error 均在并发未跟踪文件，非 HEAD 基线；见上）。
- [x] **端到端验证**：Scenario A、B1–B3、C、D 从 CLI 入口到最终 `info`/`validate` 输出完整跑通；Scenario D 参数化多跑（每行一个参数组合）。（A/B1/B2/B3/C 的引擎门面 journey + A/C 的 CLI 入口 journey + D 的 7 行参数化 CLI 矩阵；B1/B2/B3 的 CLI 命令面另由既有 `TestCliDbMigrationCommand` / `TestCliDbMigrationInfoCommand` E2E 覆盖。）
- [x] **接线验证**：所有新入口在 `MigrationWriteEntryRegistry` 登记；validate/info 为 NON_COMMAND，baseline/fake 为 COMMAND（`TestMigrationWriteEntryRegistry` 随模块回归全绿；registry 中 validate/info 为 nonCommand、baseline 与 migrate/rollback 为 command）。
- [x] **无静默跳过**：hollow scan 无 high/critical；问题码/12 个 info 状态无 `continue`/空实现冒充完成。
- [x] owner-doc：设计 01/04 与 CLI runbook 的最终差异已逐项核对；`docs-for-ai` db-migration owner doc 明确留给 WI21。本 Phase 另修正两处文档残留：设计 04 §8.2 的 info JSON 字段清单补 `repairActions`；`nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/IMigrationEngine.java` 的 javadoc 把 baseline/fake 从“后续工作项”改为已交付。
- [x] `ai-dev/logs/` 对应日期条目已更新。（并行模式：由 coordinator 串行写入，执行者不写共享面。）
- [x] 独立 closure audit 通过并把证据写入 `Closure`（`wi13-closure-auditor`：APPROVED-with-corrections、0 代码缺陷）。**由 lead 发起；执行者不自审。**

> 执行记录（2026-12-23/24，wi13-phase7-implementer）：
> - 新增测试：`TestWi13EndToEndJourney`（7）、`TestWi13ConflictMatrix`（6）、`TestCliDbMigrationExitCodeScenarios`（7 参数行）、`TestCliDbMigrationJourneyScenarios`（2）。
> - 全模块：nop-ib 1312 run / 10 failed（全部为已知环境失败：`TestCrashRecoveryTwoProcess` 7、`TestMigrationLockTwoProcess` 2 因 junit-fork 无 `surefire.test.class.path`；`TestMigrationLockRenewal` 1 为时序敏感），Maven 回退（zulu-26，offline，`-pl nop-persistence/nop-db-migration -am`）**1312 tests / 0 failures / 0 errors / 0 skipped / BUILD SUCCESS**（高于 WI12 的 1139）。没有 assumeTrue 跳过。
> - 三脚本：hollow scan `exit 0`（280 files，0 findings）；check-doc-links `exit 1`（2 个 error 均在并发会话的未跟踪文件 `ai-dev/testing/fixtures/e1/README.md`，不是 HEAD 既有；本计划 0 error）；check-plan-checklist `exit 0`。
> - roadmap WI13 出口 → 测试名映射：
>   | roadmap 出口 | 测试证据 |
>   |---|---|
>   | 每个问题码都有构造用例 | `TestMigrationValidate#testVocabularyHasTheThirteenDesignCodesPlusTheExtensionInPriorityOrder`（14 token 穷举与优先级）+ 每码具名正例/豁免负例（如 `testRunningMigrationIsReported`、`testChecksumMismatchExemptions`、`testUnknownLedgerStateTokenIsATypedFailure`）+ `TestWi13ConflictMatrix#testValidateTimesUnknownTokenIsATypedFailure` |
>   | baseline 接管存量库 | `TestWi13EndToEndJourney#testScenarioB1_TakeOverAnExistingSchema`、`TestExistingSchemaGuard#testBaselineTakesOverAnExistingDatabaseEndToEnd`、`TestCliDbMigrationCommand#testBaselineTakesOverAnExistingSchemaThroughTheMainCommand` |
>   | fake 与 checksum/baseline 的冲突显式失败 | `TestWi13ConflictMatrix#testFakeTimesBaselineIsATypedRejectionWithZeroWrites`、`#testFakeTimesChecksumIsExplicitAndRepairable`、`TestFakeConflicts#testMigrateFakeRejectsBaselineRangeAndBaselineRow`、`TestFakeMarking#testMigrateFakeWritesOneSucceededFakeRowAndExecutesNothing` |
> - Scenario → 测试名：A `TestWi13EndToEndJourney#testScenarioA_DiagnoseChangeRepairAndClean` + `TestCliDbMigrationJourneyScenarios#testScenarioADiagnoseRepairThroughTheMainCommand`；B1 `#testScenarioB1_TakeOverAnExistingSchema`；B2 `#testScenarioB2_OutOfOrderFail` / `#...Ignore` / `#...Execute`；B3 `#testScenarioB3_InfoStatesOfAMixedLedger`；C `#testScenarioC_FakeLifecycle` + `TestCliDbMigrationJourneyScenarios#testScenarioCFakeLifecycleThroughTheMainCommand`；D `TestCliDbMigrationExitCodeScenarios#testScenarioDRow`（7 行）。

## Risks And Rollback

| 风险 | 影响 | 缓解 |
|---|---|---|
| validate/info 变成“有命令、无真实判定”的空壳 | 诊断绿但问题仍在 | 问题码/12 状态逐项构造用例；问题码枚举穷举；closure audit 抽查 live path |
| `migrate` 预检与逐迁移检查两套逻辑漂移 | 预检放过、执行阶段才炸 | 单一判定器（D3）+ 接线探针；旧检查只作纵深防御 |
| `validateChecksum=false` 的既有调用方行为改变 | 隐性兼容破坏 | 有意变更；测试钉住；owner doc 记录；`repair --align-checksum` 是唯一出路 |
| baseline 行与 rollback/恢复语义冲突 | 回滚选中 baseline 或阻塞 | 既有 baseline 排除保持；validate `BASELINE_MISMATCH`；baseline 行不参与回滚 |
| 提高基线后出现 applied-below-baseline | 命令永久阻断 | baseline 命令区间检查；validate 显式报码；人工修复路径 |
| 非空 schema 探测不完整（无表枚举 API） | 误在存量库上执行迁移 | 迁移引用表尽力探测；全不存在才放行；无可探测表 WARN 并记录理由（D6 已裁定）；`baseline` 是推荐路径 |
| out-of-order `execute` 让账本顺序与版本不一致 | 回滚/恢复选择困惑 | 显式策略、显式结果、info 标注；缺省仍 `fail` |
| `installedOn` 推导乱序执行不精确 | info 标注 unknown | 不新增列的明确限制；精确化登记 deferred（需 ORM 列） |
| fake 行被误当真实执行证据 | 回滚/审计误判 | fake flag；rollback 选择门拒绝；validate/info 展示；repair 路径显式 |
| 设计 04 §7.2 与 §7.6 的 fake 矛盾 | 两种实现并存 | 执行前 lead 裁定；同一 Phase 修正设计；测试钉住唯一形态 |
| `MARKED_RAN → PENDING` 边被普通命令误用 | 绕过状态机 | 只对 `rollback --fake` 开放（fake-only 边表）+ 反射/行为测试 |
| nop-cli-core 受保护变更未获批准 | 违反 plan-first | 本计划即载体；lead 批准后才执行；增量语法不删除既有选项 |
| H2 DDL 隐式提交导致错误的事务结论 | 过度声称 | 只用结构/账本断言；真库归 WI17 |
| 并发会话污染共享工作区 | 构建/测试假失败 | 记录工作区状态；focused 测试；失败先归因 |

Rollback：按 Phase 提交，可逐个 `git revert`。本计划不修改 ORM 模型/生成物；若 D13 备选被批准，则 ORM 模型与 `_gen` 必须同一次提交一起回退（禁止手改 `_gen`）。测试数据库为 H2 内存/一次性文件库。

## Closure Gates

> **关闭条件**：本 section 全部条目与每个 Phase 的 Exit Criteria 全部 `[x]` 后，才能把 `Plan Status` 改为 `completed`。closure 流程见 `00-plan-authoring-and-execution-guide.md`。

- [x] 所有 in-scope confirmed live defects 已修复：`migrate` 无命令级预检、CLI/文档中的“后续工作项”过期引用。
- [x] 所有 in-scope confirmed contract drifts 已收敛：`IMigrationEngine` 声明面与实际命令、设计 04 §7/§8 与实现、CLI runbook 与命令树。
- [x] 行为/契约结果已达成：D1–D13 的决策均有测试或文档证据。
- [x] 必要 focused verification 已完成：问题码、12 个 info 状态、baseline 接管、三策略、fake 冲突、repair 决策表、migrate 预检。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift（closure audit 的 Deferred 诚实性检查 PASS）。
- [x] 受影响的 owner docs 已同步到 live baseline，或逐项写明 `No owner-doc update required`。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成并记录证据（`wi13-closure-auditor`，见 `Closure`）。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）CLI → 引擎 → 判定器 → 账本/渲染器的调用链在运行时连通，（b）无空方法体/静默跳过/no-op 作为正常实现，（c）未实现的命令不在 CLI 注册或显式失败而不是返回 0。（PASS）
- [x] `~/nop-ib/bin/ib-run check --paths <changed files> --json` 通过（`nop-db-migration` compile success，exit 0）。
- [x] `~/nop-ib/bin/ib-run test --paths <changed test paths> --json`：nop-ib 1312 run / 10 failed（全部为已记录环境失败），按 AGENTS.md 记录原因后 Maven 回退复核 1312 tests / 0 failures / 0 errors / 0 skipped，高于 WI12 的 1139 基线。
- [x] Checkstyle / 零裸 JDBC 源码扫描通过（`TestCheckstyleIllegalImport`、`TestZeroBareJdbcSourceScan` 随模块回归全绿）。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 退出码 0（280 files，0 findings）。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 1：2 个 error 全部在并发会话的未跟踪文件 `ai-dev/testing/fixtures/e1/README.md`（不在 HEAD、不在本计划变更集），本计划增量 error 为 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2675-wi13-diagnostics-and-adoption.md --strict` 退出码 0。

## Deferred But Adjudicated

### 乱序执行的精确账本来源（`executed_order` 列或 fake 来源标记）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本 WI 用 `installedOn` 推导 `outOfOrderExecuted`，时间缺失/相等时标 unknown，不影响任何执行或回滚语义；精确化需要新增账本列（ORM 模型受保护变更）与升级流程。所有乱序执行都已在命令结果与账本时间戳中可审计。
- Successor Required: `yes`
- Successor Path: 新 plan（ORM 模型受保护变更）或 WI22

### plan / migrate / rollback 的 JSON 与 `--target`

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 只交付 validate/info 的 JSON 与诊断模型；plan/migrate/rollback 的 JSON、`--target`、dry-run 是 WI14 的交付面，本 WI 不注册它们（未注册即用法错误，不返回成功）。
- Successor Required: `yes`
- Successor Path: WI14 执行计划

### `docs-for-ai/` 的 db-migration owner doc

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: owner doc 的编写与旧资产迁移指南归 WI21；本 WI 只更新既有的 CLI runbook 与 `ai-dev/design/` 的规范澄清。
- Successor Required: `yes`
- Successor Path: WI21 执行计划

### 事件 SPI、指标与审计框架

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 只写结构化 SLF4J 日志与账本字段；事件/指标契约归 WI20，不影响 validate/info/baseline/fake 的语义正确性。
- Successor Required: `yes`
- Successor Path: WI20 执行计划

### 真库上的 validate/info/baseline 矩阵

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 的证据只在 H2；DDL 隐式提交与元数据差异不能由 H2 证明，真库矩阵归 WI17。
- Successor Required: `yes`
- Successor Path: WI17 执行计划

### 多 querySpace 的诊断聚合与并行

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本 WI 复用既有逐 querySpace 顺序循环与退出码合并；聚合报告、并行与跨库原子性是 WI22 的范围。
- Successor Required: `yes`
- Successor Path: WI22 执行计划

### 既有锁续期测试的时序敏感性（`TestMigrationLockRenewal`）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 这是 WI13 之前就存在的锁租约续期测试（本计划未修改它；最后一次改动在 WI5/WI6 提交），在并发/慢机器上偶发 `the change that was already in flight completes` 断言失败；Maven 回退重跑全绿，且它不涉及 validate/info/baseline/out-of-order/fake 的任何语义，不构成本计划的 live defect。若再次复现，按独立 bug 笔记流程处理。
- Successor Required: `no`
- Successor Path: 无（watch-only；复现时升级为独立 bug 笔记）

## Non-Blocking Follow-ups

- validate/info 的 JSON schema 版本化与 WI14 的 JSON 共享序列化工具：WI14。
- validate 全量渲染的性能（大迁移集）：WI22。
- `--allow-existing` 是否暴露到启动配置面：后续入口工作项评估（D6 裁定记录）。
- CLI runbook 的顶层子命令计数（当前 25）在新增 db-migration 子命令后是否变化：只影响 `db-migration` 子树，顶层计数不变，Phase 7 复核。
- 设计 04 §7.1 码表（新增 `EXISTING_SCHEMA_WITHOUT_LEDGER`、`execute→WARN`、方言范围；`CHECKSUM_UNKNOWN` 是非设计扩展码，不入表）与 §7.2/状态图的 fake 表述：已由 lead 裁定，作为 Phase 1a/5 的 owner-doc 工作，不是 follow-up。

## Closure

Status Note: WI13 的全部交付面已落地，并由独立子 agent `wi13-closure-auditor` 完成 closure audit，裁决 APPROVED-with-corrections、0 个代码缺陷：roadmap 三条出口锚点逐条 PASS，9 条锚点 PASS，8 个必测类 169/0 与 6 个 CLI 类 67/0，全模块 1312 run 的 10 个失败均为已记录环境原因（9 个两进程测试缺 surefire 测试类路径 + 1 个既有锁续期时序 flake），Anti-Hollow 与 Deferred 诚实性 PASS，三脚本为 check-plan-checklist 0 / hollow scan 0 / doc-links 1（2 个 error 全在并发未跟踪文件，本计划增量 0）。corrections 已在本文件收口（doc-links 基线表述、`TestMigrationLockRenewal` 登记、D4 澄清）；无 plan-owned 剩余工作。

Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: `wi13-closure-auditor`（独立子 agent，未参与实现）
- Audit Session: subagent `wi13-closure-auditor`
- Evidence:
  - 裁决：APPROVED-with-corrections；0 个代码缺陷；corrections 仅为本计划文本收口（doc-links 基线表述、`TestMigrationLockRenewal` flake 登记、D4 澄清）。
  - roadmap 三条出口锚点逐条 PASS：每个问题码有构造用例、baseline 接管存量库、fake 与 checksum/baseline 冲突显式失败（测试映射见 Phase 7 执行记录）。
  - 9 条锚点逐条 PASS（closure audit 记录）。
  - focused 必测类：8 个必测类 169 tests / 0 failed；CLI 6 个类 67 tests / 0 failed。
  - 全模块：nop-ib 1312 run / 10 failed，全部为已记录环境失败（9 个两进程测试在 junit-fork 下缺 `surefire.test.class.path`：`TestCrashRecoveryTwoProcess` 7 + `TestMigrationLockTwoProcess` 2；1 个既有锁续期时序测试 `TestMigrationLockRenewal`）；Maven 回退复核 1312 tests / 0 failures / 0 errors / 0 skipped。
  - Anti-Hollow：PASS（CLI → 引擎 → 判定器 → 账本/渲染器的调用链连通；无空实现/静默跳过作为正常实现；未注册命令显式失败）。
  - Deferred 诚实性：PASS（deferred 项均为 watch-only residual 或 out-of-scope improvement，无 in-scope live defect 或 contract drift 被降级）。
  - 脚本：`check-plan-checklist.mjs --strict` = 0；`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` = 0；`check-doc-links.mjs --strict` = 1，仅 2 个 error 且全部在并发会话的未跟踪文件 `ai-dev/testing/fixtures/e1/README.md`，本计划增量 error 0。

Follow-up:

- 无 plan-owned 剩余工作；roadmap WI13 状态块与 `ai-dev/logs/` 收口条目由 lead/coordinator 串行写入（共享面）。
- `TestMigrationLockRenewal` 是既有测试的已知时序 flake（非本计划缺陷），已登记在 `Deferred But Adjudicated`。
