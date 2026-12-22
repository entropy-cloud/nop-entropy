# 2657 WI0 nop-db-migration v2 基线复核、兼容资产清单与门裁决输入底账

> Plan Status: completed
> Last Reviewed: 2026-12-21
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI0；`ai-dev/design/nop-db-migration/00-vision.md`–`04-execution-recovery-and-operations.md`
> Related: `ai-dev/backlog/nop-db-migration-roadmap.md`（v1 过程记录，v2 的 WI21 收口）

## Purpose

为 v2 路线图的九个决策门（G-1..G-9）提供 HEAD 实测的 `file:line` 证据与推荐输入，并建立全仓迁移兼容资产的逐条清单，使后续每个 WI 的计划可以在不重查现状的前提下起草。

WI0 只产出证据与建议，**不裁决任何门**：门的选项、裁决人与状态只住 v2 roadmap 的 Gate 表，裁决人是平台/产品/安全负责人。

## Current Baseline

> 口径：HEAD **`fce278aefc`**（2026-12-21）。`nop-db-migration` 模块在工作区无未提交改动，以下规模数据取自该提交的干净树。工作区存在并发会话的未提交改动（如 `nop-cli-core` 的 `MainCommand.java` 与 i18n yaml），与本模块计数无关。 `nop-cli-core` 仍在被并发会话修改，本计划引用的 `pom.xml:98,102` 与 `CliGenMigrationCommand.java` 以 `fce278aefc` 的提交内容为准；`MainCommand` 的注册行是工作区未提交改动，不属 HEAD。

- 模块 `nop-persistence/nop-db-migration`：main **113** 个 Java 文件 / **11,689** 行；test **14** 个 Java 文件（**13** 个测试类 + `AbstractMigrationTestCase` 基类）/ **113** 个 `@Test`。
- 公共 API：`MigrationEngine` 只有 `migrate`（`core/MigrationEngine.java:130`）、`rollback`（`:343`）与 `registerPreconditionChecker`（`:111`）/`registerExecutor`（`:120`）。
- 入口与调用方：`nop-persistence/pom.xml` 声明模块；`nop-runner/nop-cli-core/pom.xml:102` 依赖本模块，唯一使用点是 `CliGenMigrationCommand`（模型→迁移文件生成器，`CliGenMigrationCommand.java:32`；其 `MainCommand` 注册是工作区未提交改动，HEAD 无该行）；没有 `db-migration` 执行/诊断子命令。`DbMigrationInitializer` 仍经 `META-INF/services/io.nop.core.initialize.ICoreInitializer` 注册，`initialize()` 为空方法，`order()` 返回 `INITIALIZER_PRIORITY_REGISTER_REFLECTION`。
- 事务与锁：main 代码零 `ITransactionTemplate` / `runInTransaction` / JDBC `commit`/`rollback` 调用；`MigrationEngine` 无整轮互斥锁，只有 `MigrationHistoryManager` 对历史表 DDL（`:106`）与按版本写记录（`:126-129`）加守卫锁。
- 账本：手写 8 列建表 SQL（`MigrationHistoryManager.java:293-302`，`version` 主键、无 `error_message`）与 `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml:20`（13 列 ORM 实体，`:53-54` 为 `uk_version`）并存；后者没有生成实体类（全模块无 `NopDbMigrationHistory` 引用）。
- 回滚：只执行显式 `<rollback>` 块，成功后删除历史行（`MigrationEngine.java:383` → `MigrationHistoryManager.java:305`）；`IChangeExecutor.generateRollbackSql`（`executor/IChangeExecutor.java:11` 及各 executor 覆写）在 main 执行路径零调用；无 before-image 代码。
- 迁移模型：`migration.xdef` **543** 行；`executeMark` 声明于 `:453`；`selectSql`/`where` 仍是字符串（`:351`、`:422`、`:435`）。`default.beans.xml` 的引擎分发表共 **33** 个 `<entry>`（引擎 17 = 16 个变更执行器 + `dbTypeFilter`；`dbTypeFilter` 内嵌 16，无自身）。
- 方言：nop-dao 主资源 **18** 个 `*.dialect.xml`；`DdlSyntax.family()`（`:49-71`）按 `dialect.getName()` 分族（`:50-66`）；`dialect.xdef:84-103` 的 34 个 features 属性中**没有** `supportDdlTransaction`（全仓零命中）。
- DDL/EQL：模块内零 `DdlSqlCreator` 引用、零 EQL（`EqlCompiler` / `IOrmTemplate` / `IOrmSession`）引用；模块 pom（`:19-38`）仅 nop-core / nop-xlang / nop-dao / nop-orm / nop-dbtool-core + test 的 junit / h2，无 nop-sys-dao、无 nop-orm-eql、无 testcontainers。
- 迁移资产：全仓 **23** 个 `.migration.xml`（`nop-xdefs` 契约示例 5 + 本模块测试 18）；`.migration.json/.yaml/.yml` **0** 个；无生产迁移目录。

### v2 roadmap 快照差异（已按 WI0 职责回写 roadmap）

| roadmap 快照行 | 快照值 | HEAD `fce278aefc` 实测 | 结论 |
|---|---|---|---|
| 模块与测试 | 108 个 main Java 文件、11 个测试类 | 113 main / 11,689 行；13 测试类 + 1 基类；113 个 `@Test` | **已过期**，roadmap 已更新 |
| 入口与调用方 | 只有 `nop-persistence/pom.xml` 声明该模块 | 另有 `nop-cli-core/pom.xml:102` 依赖；`CliGenMigrationCommand` 在 HEAD 存在但其 `MainCommand` 注册是工作区改动 | **已过期**，roadmap 已更新 |
| 迁移模型 | 16 个 executor | 引擎分发表 17 项（16 变更执行器 + `dbTypeFilter` 分派器）；内嵌表 16 项 | 口径不同，非能力变化 |
| 公共 API / 事务 / 锁 / 账本 / 回滚 / 方言 | 见 roadmap | 与 HEAD 一致 | 仍成立 |

### 设计推荐与 HEAD 实测的冲突点

| # | 设计文档的假设 | HEAD 实测 | 关系门 |
|---|---|---|---|
| C1 | `01-architecture-baseline.md:205` 不在引擎内实现 advisory lock；锁差异由方言模板表达 | 存在 `MySqlAdvisoryLockGuard` / `PostgresAdvisoryLockGuard` / `AbstractAdvisoryLockGuard`（名字分支 `:127-128`）与裸 JDBC 的 `GuardTableLockGuard`（`:17,81`） | G-2 |
| C2 | `04-...operations.md:238` 两种 v1 账本形态（手写 `version` 主键 / ORM `id` 主键 + `error_message`）各有映射 | 两种定义在**同一模块内并存**，运行期只用手写表；ORM 实体无生成类 | G-1 |
| C3 | `01-architecture-baseline.md` 架构图 `DBM --> EQL[nop-orm-eql]` | 模块 pom 无直接 `nop-orm-eql`（经 nop-orm 传递可用），main 零 EQL 使用 | G-4 |
| C4 | `01-architecture-baseline.md:255` 核心引擎不依赖 nop-dbtool | `nop-db-migration/pom.xml:36-39` 依赖 `nop-dbtool-core`，被 `gen/MigrationChangeGenerator.java:27-29` 使用 | G-7 |
| C5 | `04-...operations.md:170` 回滚成功后历史行置 `ROLLED_BACK` 并保留审计 | 回滚成功后 `MigrationEngine.java:383` 删除历史行 | G-8 |

## Goals

- HEAD 基线逐项复核并记录可复验的命令与结果（模块规模、测试、方言、调用方、账本、锁、事务）。
- 全仓既有迁移文件、`MigrationEngine`/迁移模型消费点、v1 路线图残留项形成可逐条追踪的清单。
- G-1..G-9 每门都有 HEAD `file:line` 证据、设计推荐的选项摘要、阻塞 WI 与裁决人。
- 把门裁决请求交给人类裁决者（不在本计划内自行假定）。

## Non-Goals

- 不裁决任何 Gate，不把推荐当成授权，不据此把任何 WI 置为 `planned`。
- 不实现 WI1..WI22 的任何代码或契约变更。
- 不修 v1 路线图的状态，也不清理零引用 fixture（属 v2 WI21）。
- 不重写 `docs/db-migration/*` 历史设计稿（WI21 标非权威）。

## Scope

### In Scope

- `ai-dev/backlog/nop-db-migration-v2-roadmap.md` 的 WI0 出口条件。
- `nop-persistence/nop-db-migration`、`nop-kernel/nop-xdefs/.../db-migration/migration.xdef`、`nop-persistence/nop-dao` 方言资源、`nop-persistence/nop-orm` 与 `nop-persistence/nop-dbtool` 的相关锚点。
- 本计划文件与 `ai-dev/logs/2026/12-21.md` 的记录。

### Out Of Scope

- 任何生产代码与 xdef 修改。
- Gate 裁决本身（由裁决人拥有；裁决结论住 roadmap Gate 表）。
- v1 路线图 WI 的收口（WI21）。

## 平台复用（引用 v2 roadmap「平台复用表」）

WI0 是证据收集，不新建能力；只读取以下行所指向的既有机制作为事实来源：

| 复用表行 | WI0 用途 |
|---|---|
| SQL 执行与元数据探测 | 判定当前是否已走 `IJdbcTemplate`、哪些点仍用裸 JDBC |
| 事务 | 判定 main 代码是否有事务边界 |
| 方言 | 判定能力位与名字分支现状 |
| DDL 生成 | 判定 `DdlSqlCreator` 是否被迁移模块使用、缺哪些标签 |
| Schema diff | 判定 `OrmDbDiffer` 输出形态与模块依赖方向 |
| EQL | 判定迁移模块是否有 EQL 依赖与使用 |
| 锁 | 判定平台锁 API 可用性与现有自建锁 |
| 迁移文件解析 | 盘点全仓迁移资产 |
| ORM 模型元数据 | 账本双定义证据 |
| 错误码 | 现状计数（`DbMigrationErrors` 15 个 `define(`） |
| 指标与时钟 | 现状锚点（`CoreMetrics` 已在引擎使用） |

## Execution Plan

### Phase 1 - HEAD 基线复核

Status: completed
Targets: `nop-persistence/nop-db-migration`、`nop-persistence/nop-orm`、`nop-persistence/nop-dao`、`nop-persistence/nop-dbtool`、`nop-kernel/nop-xdefs`、`nop-runner/nop-cli-core`

- Item Types: `Proof`

- [x] 固定基线提交并记录工作区状态（HEAD `fce278aefc`；模块干净）
- [x] 模块规模、测试类与 `@Test` 数实测（113 main / 11,689 行 / 14 test java / 113 `@Test`）
- [x] `MigrationEngine` 公共方法面实测（`migrate`/`rollback`/两个 `register*`）
- [x] 调用方与入口实测（`nop-persistence/pom.xml`、`nop-cli-core/pom.xml:102`、`CliGenMigrationCommand`、空 `DbMigrationInitializer` + services、`default.beans.xml`）
- [x] 方言资产实测（nop-dao 18 个 `*.dialect.xml`、`dialect.xdef:84-103`、无 `supportDdlTransaction`）
- [x] 事务、锁、账本、回滚现状实测（见 Current Baseline）
- [x] 与 v2 roadmap Current Baseline 逐行比对，差异表见上；roadmap 的过期行已按 WI0 职责订正

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] Current Baseline 的每条事实都有可复验命令或 `file:line` 锚点
- [x] v2 roadmap 快照与本计划实测的差异逐条列出并已回写 roadmap
- [x] 无任何结论来自旧分析文档或旧路线图的二手叙述
- [x] **端到端验证**：不适用（本 Phase 不改变运行路径）
- [x] **接线验证**：不适用
- [x] **无静默跳过**：不适用（无新增代码）
- [x] **No new test required**：纯文档/证据 Phase
- [x] No owner-doc update required：设计文档未变；roadmap 的时效性基线已订正
- [x] `ai-dev/logs/2026/12-21.md` 对应条目已更新

### Phase 2 - 兼容资产清单

Status: completed
Targets: 全仓 `*.migration.xml`、`ai-dev/backlog/nop-db-migration-roadmap.md`、`docs/db-migration/*`

- Item Types: `Proof`

- [x] 全仓迁移文件盘点（`.migration.xml` 23 个；`.migration.json/.yaml/.yml` 0 个）
- [x] `MigrationEngine` / 迁移模型 / `migration.xdef` 消费点盘点
- [x] v1 路线图 19 个工作项（WI0–WI14，含 a/b 拆分）与 Ledger L1–L14 的承接映射（逐条）
- [x] v1 六道决策门 → v2 G-1..G-9 的映射
- [x] `docs/db-migration/*`（6 个文件）登记为历史设计稿（非权威标注由 WI21 执行）

Exit Criteria:

- [x] 每个资产都有路径、类型（生产/测试/契约示例/历史文档）与承接者（v2 WI 或“待 WI21 收口”）
- [x] v1 WI 一条不漏；无法映射的条目显式写“待 WI21 收口”
- [x] 清单不含“旧分析文档说 X”类结论，只有 HEAD 可核对的路径事实
- [x] **端到端验证**：不适用
- [x] **接线验证**：不适用
- [x] **无静默跳过**：不适用
- [x] **No new test required**：纯文档/证据 Phase
- [x] No owner-doc update required：清单是本计划交付物；`docs/db-migration/*` 的“非权威”标注属 WI21
- [x] `ai-dev/logs/2026/12-21.md` 对应条目已更新

### Phase 3 - Gate 证据底账（G-1..G-9）

Status: completed
Targets: 本计划「Gate Evidence Ledger」节、v2 roadmap Gate 表（只读）

- Item Types: `Decision`（输入）、`Proof`

- [x] 14 条载荷事实底账（每条 `file:line`，见下）
- [x] 每门：证据事实编号、推荐选项摘要、阻塞 WI、裁决人、当前状态五项齐全
- [x] 每门推荐只引用设计文档结论，不添加新的设计判断
- [x] 设计与 HEAD 冲突显式标注（C1–C5）
- [x] Gate 表 ↔ 依赖矩阵 ↔ Mermaid 的 9 处不一致已登记并同步（9 门全量枚举一致）

Exit Criteria:

- [x] G-1..G-9 九门全部有底账条目，无空门
- [x] 10–15 条载荷事实；每条都可在 HEAD 用命令或读文件复核
- [x] 门未裁决的状态在文档中显式，不出现任何“按 (a) 实施”的授权语句（裁决结果只住 roadmap）
- [x] **端到端验证**：不适用
- [x] **接线验证**：不适用
- [x] **无静默跳过**：无裁决即无实施；推荐不写成结论
- [x] **No new test required**：纯文档/证据 Phase
- [x] No owner-doc update required：设计文档已是 owner；本计划只输送证据
- [x] `ai-dev/logs/2026/12-21.md` 对应条目已更新

### Phase 4 - 交接与收口

Status: completed
Targets: v2 roadmap `Work Item Status` 的 WI0 行、`ai-dev/logs/2026/12-21.md`

- Item Types: `Follow-up`

- [x] 向人类裁决者批量提出 G-1..G-9 的裁决请求（每门给出推荐选项和证据摘要）
- [x] 裁决结果只回写 v2 roadmap Gate 表（新增「裁决」列），未回写本计划
- [x] 独立 closure audit 通过后，WI0 行改 `done`

Exit Criteria:

- [x] 裁决请求已提出且记录在 daily log（“已提出”不等于“已裁决”）
- [x] WI0 状态更新有独立 closure audit 证据（不同 subagent / task_id）
- [x] 所有 in-scope checklist 已勾选或已移入 `Deferred But Adjudicated`
- [x] **端到端验证**：不适用
- [x] **接线验证**：不适用
- [x] **无静默跳过**：未裁决门不被写成已裁决
- [x] No owner-doc update required：本 Phase 只更新 roadmap 的状态区与 daily log，不改设计文档
- [x] **No new test required**：纯文档/证据 Phase
- [x] `ai-dev/logs/2026/12-21.md` 对应条目已更新

## Gate Evidence Ledger

> 14 条载荷事实，全部 HEAD `fce278aefc` 实测。表格只陈述现状；推荐列引用设计文档，不代表裁决。
> 门的状态快照：起草时全部 `pending`；2026-12-21 用户已完成裁决，结论只住 v2 roadmap Gate 表。

| # | 载荷事实（HEAD 实测） | 证据锚点 | 喂给 |
|---|---|---|---|
| F1 | 账本双定义且无自愈：手写 8 列 `version` 主键建表 SQL 与 13 列 ORM 实体（`id` 主键 + `uk_version`）并存；ORM 实体无生成类、无消费点；运行期只建表，不探测/补列 | `MigrationHistoryManager.java:293-302`（DDL）、`:106`（`ensureHistoryTableExists`，无 `existsColumn`/`addColumn`）; `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml:20`（13 列实体跨 20-59 行）、`:53-54` | G-1 |
| F2 | 整轮命令无互斥锁，现有锁守卫是自建的、按数据库名分支的多套锁：引擎无锁引用；只有历史表 DDL 守卫与版本键域互斥；advisory guard 用 `dialect.getName().toLowerCase()`；另有 MySQL/PostgreSQL 专用实现与裸 `java.sql.Timestamp` 的守卫表实现 | `MigrationHistoryManager.java:106-109`、`:126-129`; `MigrationEngine.java:130-180`; `AbstractAdvisoryLockGuard.java:127-128`; `GuardTableLockGuard.java:17,81`; `DdlSyntax.java:49-71` | G-2, G-9 |
| F3 | 平台锁已可用且带租约：`IResourceLockManager` 默认实现为 `SysDaoResourceLockManager`，锁接口提供 `tryLockWithLease` / `tryResetLease` | `IResourceLockManager.java:20,51`; `IResourceLock.java:46,54`; `SysDaoResourceLockManager.java:40,114,230,271`; `nop-sys/nop-sys-dao/src/main/resources/_vfs/nop/sys/beans/app-dao.beans.xml:24` | G-2 |
| F4 | 无 DDL 事务能力位、无事务代码：`dialect.xdef` features 的 34 个属性无 `supportDdlTransaction`（全仓零命中）；main 零事务引用 | `dialect.xdef:84-103`; 模块 main 全目录 grep 无 `ITransactionTemplate`/`runInTransaction`/`commit(`/`rollback(` | G-3 |
| F5 | EQL 未进入迁移模块：模块零 EQL 引用、pom 无直接 `nop-orm-eql`；`selectSql`/`where` 仍是字符串 | 模块 `pom.xml:19-38`; `migration.xdef:351,422,435`; `EqlCompiler` 位于 `nop-orm-eql` | G-4 |
| F6 | xdef 契约含无执行器的 `executeMark`：xdef 声明但引擎分发表无对应 executor | `migration.xdef:453`; `default.beans.xml`（33 个 `<entry key=`，17+16） | G-6 |
| F7 | 三条 schema 演进路径各自独立开关、无 owner；迁移启动入口未接线；`nop.db.migration.enabled` 在代码与 beans 零命中（检索 `grep -rn "nop\.db\.migration\.enabled" --include="*.java" --include="*.xml" nop-* docs-for-ai`，仅设计文档与历史分析提及） | `orm-defaults.beans.xml:90-96`（`nop.orm.init-database-schema`）; `dbtool-defaults.beans.xml:11-16`（`nop.orm.db-differ.auto-upgrade-database`）; `DbMigrationInitializer.java`（空 `initialize()`）+ `META-INF/services`; 配置键只在设计文档/历史分析中出现 | G-5 |
| F8 | 兼容资产规模小且全为测试/契约示例：23 个 `.migration.xml`，0 个 JSON/YAML 迁移文件，无生产迁移目录 | `nop-xdefs/src/test/resources/_vfs/nop/schema/db-migration/examples/`（5）; `nop-db-migration/src/test/resources/_vfs/nop/db-migration/`（18） | G-6 |
| F9 | DDL 模板在 nop-orm，diff 在 nop-dbtool，CLI 同时依赖两侧；`ddl.xlib` 缺视图/改名/序列/外键标签 | `DdlSqlCreator.java:50,82`; `nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/`（`ddl.xlib` 459 行 + 8 个 `ddl_*.xlib`）; `OrmDbDiffer.java:98,109,126`; `nop-cli-core/pom.xml:98,102` | G-7 |
| F10 | 核心模块反向依赖 nop-dbtool：pom 声明 `nop-dbtool-core`，生成器直接 import 其 diff 类，与设计“核心不依赖 nop-dbtool”冲突 | `nop-persistence/nop-db-migration/pom.xml:36-39`; `gen/MigrationChangeGenerator.java:27-29`; `01-architecture-baseline.md:255` | G-7 |
| F11 | `OrmDbDiffer` 输出已渲染的 `DiffDdl` 字符串，不是语义变更模型；`DataBaseUpgrader` 直接执行并过滤 drop | `OrmDbDiffer.java:98,109,126`; `DataBaseUpgrader.java:129,132` | G-7（WI19 前置） |
| F12 | 零裸 JDBC 未达标：main 4 个文件 13 处 `java.sql` import，2 处 `runWithConnection` | `MigrationHistoryManager.java:18-21,249`; `AbstractAdvisoryLockGuard.java:16-19`; `GuardTableLockGuard.java:17`; `IndexExistsChecker.java:11-14,52` | G-9 |
| F13 | 多库验证缺失：测试全部 H2，pom 无 testcontainers/docker 门控 | 5 处 `jdbc:h2:`（`AbstractMigrationTestCase.java:75` 等）; 模块 pom 无 testcontainers | G-9 |
| F14 | 回滚与 before-image 缺失：无 before-image 代码；`generateRollbackSql` 仅在 executor 定义、main 零调用；`rollback` 只跑显式 `<rollback>`，成功后删除历史行（设计要求保留 `ROLLED_BACK`） | `MigrationEngine.java:343,383`; `MigrationHistoryManager.java:305`; `IChangeExecutor.java:11`; `04-...operations.md:170`; 全模块 grep `beforeImage` 零命中 | G-8 |

### Gate 输入表

| Gate | 证据 | 设计推荐（摘要，非裁决） | 阻塞 WI | 裁决人 | 起草时状态 |
|---|---|---|---|---|---|
| G-1 账本归属与形态 | F1 | (a) ORM 模型 + history/change 两表 | WI2, WI7, WI13 | 平台负责人 | `pending` |
| G-2 锁载体 | F2, F3 | (a) `IResourceLockManager` 主路径 + 方言模板化带租约守卫表回退 | WI4, WI9 | 平台负责人 | `pending` |
| G-3 非事务 DDL 降级 | F4 | (a) 检查点 + 成功前缀补偿 + 否则 DIRTY | WI5, WI7, WI8, WI11 | 平台负责人 | `pending` |
| G-4 EQL 边界 | F5 | (a) DML/视图体/谓词/只读检查四处 | WI1, WI18 | 产品负责人 | `pending` |
| G-5 schema owner 共存 | F7 | (a) 每 querySpace 单一 owner，新配置 `nop.orm.schema-owner` | WI9, WI19 | 产品负责人 / 平台负责人 | `pending` |
| G-6 兼容策略 | F6, F8 | (a) strict 缺省 + 按 location 显式 legacy 档 | WI1, WI13, WI21 | 产品负责人 | `pending` |
| G-7 DDL 模板与 diff 归属 | F9, F10, F11 | (a) 模板归 nop-orm 共享 xlib，`generate` 由 CLI 层组合 `OrmDbDiffer` | WI15, WI16, WI19 | 平台负责人 | `pending` |
| G-8 破坏性回滚与 before-image | F14 | (a) 缺省捕获破坏性变更、回滚需 `allow-destructive-rollback` | WI11, WI22 | 产品负责人 / 安全负责人 | `pending` |
| G-9 多库矩阵与零 JDBC 证明 | F12, F13, F2 | (a) H2 必跑 + MySQL/PostgreSQL/Oracle/SQL Server docker 门控；Checkstyle + 源码扫描双门禁；**能力位取值纪律**：`supportDdlTransaction` 等只有真库 T3 通过后才可置 true，缺省 false，T3 必须分别覆盖 true/false 两条路径并给出翻转判据 | WI3, WI10, WI17 | 平台负责人 | `pending` |

> **裁决快照说明**：上表是 WI0 起草时的状态快照（全部 `pending`）。2026-12-21 用户已在本会话中完成 G-1..G-9 的裁决；结论只住 v2 roadmap 的 Gate 表（见其「裁决」列），本计划不复制裁决内容。

### Gate 表 ↔ 依赖矩阵 ↔ Mermaid 差异（已全量同步）

WI0 用脚本对 **9 个门 × 三个视图**做集合枚举，发现 7 个门存在 9 处不一致（roadmap Rules 要求三者严格一致）。对齐判据：取三视图并集，并逐门核对语义（每个被补的 WI 确实需要该门的能力）。G-5、G-7 三视图本来就一致。

| Gate | 修正前（Gate 表 / 矩阵 / Mermaid） | 处置 |
|---|---|---|
| G-1 | {WI2,WI7,WI13} / 缺 WI7 / {WI2} | 矩阵 WI7 补 G-1；Mermaid 补 `G1 --> WI7`、`G1 --> WI13` |
| G-2 | {WI4,WI9} / {WI4,WI9} / {WI4} | Mermaid 补 `G2 --> WI9` |
| G-3 | {WI5,WI7,WI8,WI11} / 缺 WI11 / 缺 WI11 | 矩阵 WI11 补 G-3；Mermaid 补 `G3 --> WI11` |
| G-4 | {WI1,WI18} / {WI1,WI6,WI12,WI18} / {WI1,WI18} | Gate 表补 WI6、WI12；Mermaid 补 `G4 --> WI6`、`G4 --> WI12` |
| G-6 | 缺 WI13 / {WI1,WI13,WI21} / {WI1,WI13,WI21} | Gate 表补 WI13 |
| G-8 | {WI11,WI22} / {WI8,WI11,WI22} / {WI8,WI11} | Gate 表补 WI8；Mermaid 补 `G8 --> WI22` |
| G-9 | {WI3,WI17} / {WI3,WI10,WI17,WI22} / {WI3,WI10,WI17} | Gate 表补 WI10、WI22；Mermaid 补 `G9 --> WI10`、`G9 --> WI22` |

同步后脚本复核：**9/9 门三视图集合相等**。

## Compatibility Asset Inventory

### 迁移文件（23 个 `.migration.xml`；JSON/YAML 迁移文件 0）

| 位置 | 数量 | 性质 | 承接 |
|---|---|---|---|
| `nop-kernel/nop-xdefs/src/test/resources/_vfs/nop/schema/db-migration/examples/` | 5 | `migration.xdef` 契约示例 | WI1（契约测试） |
| `nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/migrations/` | 14 | 模块既有测试资产（V1.0.0–V1.0.13） | WI1（legacy 档）、WI21（fixture 清理） |
| `.../it-migrations/` | 1 | XML 路径端到端 | WI10 |
| `.../nine-types/` | 1 | 类型覆盖 | WI1 |
| `.../type-coverage/` | 1 | 全变更类型 | WI1/WI6 |
| `.../wi9b/` | 1 | 时区类型接线 | WI6 |

### 消费点

| 资产 | 位置 | 承接 |
|---|---|---|
| 模块声明 | `nop-persistence/pom.xml` | 不退场 |
| CLI 依赖 + 迁移生成命令 | `nop-runner/nop-cli-core/pom.xml:98,102`、`CliGenMigrationCommand.java:32`（`MainCommand` 注册为工作区改动） | WI19（`generate` 子命令）、G-7（生成器移出核心） |
| IoC bean 装配 | `nop-db-migration/.../beans/default.beans.xml` | WI6（处理器 SPI 收敛） |
| 启动服务注册 | `META-INF/services/io.nop.core.initialize.ICoreInitializer` | WI9（删除，改 IoC bean） |
| 账本 ORM 模型 | `nop-persistence/nop-db-migration/src/main/resources/_vfs/nop/db-migration/orm/app.orm.xml` | WI2（G-1） |
| 历史设计稿 | `docs/db-migration/`（6 个文件） | WI21（标非权威） |
| v1 路线图 | `ai-dev/backlog/nop-db-migration-roadmap.md` | WI21（收口） |

### v1 路线图残留项 → v2 承接

> v1 的 19 个工作项（WI0–WI14，含 a/b 拆分）与 Ledger L1–L14 在 HEAD 全部为 `todo`。映射是 WI0 的建议归属，最终以 v2 WI21 收口为准。

| v1 项 | 内容 | v2 承接 |
|---|---|---|
| WI0 | 六道门 + HEAD 基线 + DDL 形状棘轮快照 + 可加载方言清单 | WI0（门集合换为 G-1..G-9）；棘轮快照与方言清单 → WI17 |
| WI1a | executor/checker 装配收敛 | WI6 |
| WI1b | 错误码 i18n holder 注册 | 待 WI21 收口（v2 无直接承接 WI） |
| WI2 | 接入点 + 并发互斥 | WI4、WI9 |
| WI3 | 事务边界 + `error_message` + 历史表双定义 | WI2、WI5 |
| WI4 | checksum repair API | WI13 |
| WI5a | precondition 走 `IJdbcTemplate.exists*` + 未知类型 fail-loud | WI12 |
| WI5b | `runOn`/contexts/labels/`executeMark`/`type=null` | WI1、WI12 |
| WI6 | DDL 复用 `DdlSqlCreator` | WI15、WI16 |
| WI7 | 方言能力位 | WI16 |
| WI8 | dry-run/SQL 预览 + CLI 壳 | WI9、WI14 |
| WI9 | baseline/out-of-order/info | WI13 |
| WI10 | rollback 语义 | WI11 |
| WI11 | 扫描/发现/Delta/`R__` | 待 WI21 收口（发现语义在 02 §2 已规范，v2 无独立 WI） |
| WI12a/b | 模型驱动生成器 + CLI | WI19 |
| WI13a | 多库矩阵 + CI | WI17 |
| WI13b | fixture 清理 + owner doc | WI21 |
| WI14 | fake 迁移标记 | WI13 |
| L1–L14 | v1 暂缓清单 | v2 Ledger L1–L12 是独立重写的暂缓清单（与 v1 仅部分重叠，不是重新编号）；无 v2 对应者保留在 v1 文件，WI21 逐条裁定“重启/继续暂缓/关闭” |

### v1 决策门 → v2 决策门

| v1 Gate | 主题 | v2 Gate |
|---|---|---|
| G-1 | 并发互斥方案 | G-2 |
| G-2 | 历史表结构收敛 | G-1 |
| G-3 | 接入入口、开关与失败策略 | G-5（入口/配置在 `01-architecture-baseline.md` §10 已规范，无独立门） |
| G-4 | 多库测试矩阵 | G-9 |
| G-5 | 三条 schema 演进路径共存 | G-5 |
| G-6 | `R__` 语义、checksum 格式与未完成契约 | G-6 |

## Risks And Rollback

- **风险**：把快照当现状。缓解：每条事实带命令或 `file:line`，并显式列出与 roadmap 快照的差异。
- **风险**：把设计推荐写成裁决。缓解：Gate 输入表固定为起草时快照，推荐列标注“非裁决”。
- **风险**：并发会话改动工作区。缓解：基线固定为 `fce278aefc`，模块测量要求干净树。
- **回滚**：本计划只改 `ai-dev/` 文档，删除新增文档/条目即可回滚。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] 本计划无 in-scope live defect（无代码变更）；已登记的 contract drift 全部有 v2 承接 WI
- [x] WI0 出口：G-1..G-9 每门有证据与建议；兼容资产清单可逐条追踪
- [x] 14 条载荷事实的锚点经独立审阅者抽查复核
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope 项
- [x] No owner-doc update required：设计文档已是 owner；roadmap 的时效性基线与门表已按 WI0 职责订正
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：closure audit 验证每条事实可复验，且未把未裁决门写成已裁决
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] **No new test required**：本计划为 docs-only（零代码/零 xdef 修改），不运行 mvn

## Deferred But Adjudicated

无待裁决延期项：门裁决由裁决人拥有且已在 roadmap 记录；没有 in-scope 项被延期。

## Non-Blocking Follow-ups

- `docs/db-migration/*` 的历史设计稿仍可能被误引为权威；非权威标注属 v2 WI21。
- v1 路线图（`ai-dev/backlog/nop-db-migration-roadmap.md`）的状态与 Ledger 收口属 v2 WI21。

## Closure

Status Note: WI0 出口达成——HEAD `fce278aefc` 基线复核、23 个兼容资产逐条清单、G-1..G-9 门证据底账（14 条载荷事实）与三视图一致性均已有 live 证据；独立 closure audit 判 APPROVED-with-corrections，其 MUST/MINOR 修正（`MainCommand` 注册属工作区改动、`SysDaoResourceLockManager` 行号）已在审计后落定。
Completed: 2026-12-21

Closure Audit Evidence:

- Reviewer / Agent: wi0-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi0-closure-auditor`
- Evidence:
  - Exit Criteria：Phase 1 EC1 在 `MainCommand` 锚点修正后 PASS，其余基线事实 PASS；Phase 2 PASS（23 = 5+14+1+1+1+1，0 个 JSON/YAML，v1 19 个工作项 + L1–L14 全部映射）；Phase 3 PASS（9 门齐全，14 条载荷事实在 10–15 内）；Phase 4 由本次审计证据收口。
  - Closure Gates：C1–C5 均映射到 G-1..G-8；14 条锚点复检 14/14 实质成立（F3 行号修正后精确）；无 in-scope 项被降级；No owner-doc update required；Anti-Hollow PASS（无伪造完成，未把未裁决门写成已裁决）。
  - 三视图：脚本枚举 9 门在 Gate 表/矩阵/Mermaid 集合相等（G-1 {WI2,WI7,WI13}、G-2 {WI4,WI9}、G-3 {WI5,WI7,WI8,WI11}、G-4 {WI1,WI6,WI12,WI18}、G-5 {WI9,WI19}、G-6 {WI1,WI13,WI21}、G-7 {WI15,WI16,WI19}、G-8 {WI8,WI11,WI22}、G-9 {WI3,WI10,WI17,WI22}）；Gate 表 9/9 行记录 2026-12-21 裁决；WI0 状态 `planned` → `done`。
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md --strict` 退出码 0。
  - `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。
  - Deferred 分类检查：Deferred 为空；Non-Blocking Follow-ups 均为 WI21 范围；无 in-scope live defect 或 contract drift 被降级。

Follow-up:

- v2 WI21：`docs/db-migration/*` 非权威标注、v1 路线图收口。
