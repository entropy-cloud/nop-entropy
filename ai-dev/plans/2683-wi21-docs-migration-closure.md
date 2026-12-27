# 2683 WI21 — 文档、迁移与收口（nop-db-migration v2）

> Plan Status: completed
> Last Reviewed: 2026-12-27
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI21（:52 状态 `todo`；:103 依赖矩阵；:356-359 WI 详情与出口；:396 文档同步行）
> Related: `ai-dev/plans/2682-wi20-observability-audit.md`（模块基线来源）、`ai-dev/plans/2660-wi1-migration-model-v2-contract.md`（fixture 处置前置事实）、`ai-dev/plans/2657-wi0-*.md`（门证据底账）

## Purpose

执行 v2 路线图 **WI21**：为 nop-db-migration v2 建立 `docs-for-ai/` owner doc（使用文档读者面），提供 legacy（旧 `docs/db-migration/*` 读者）迁移指南，处置 14 个测试 fixture，标注旧文档非权威，收口 v1 旧路线图，并交付 gen 包 dbtool 依赖搬移评估。出口对标 roadmap WI21 三判据（roadmap:359）：`check-doc-links --strict` 0 error；owner doc 与实现一致；旧图不再有"当前"状态。

本计划是**纯文档 + 评估**计划：不改任何产品代码；唯一允许触到的测试面是 D4 裁定为"删除/改写 fixture"时对应消费测试的最小改写（见 D4，默认不触发）。

## Current Baseline

> 全部为 2026-12-27 HEAD 复验事实（file:line 可追）。

1. **docs-for-ai 无 db-migration owner doc**：`docs-for-ai/03-modules/` 共 39 个模块页，无 `nop-db-migration.md`；全 `docs-for-ai/` grep `db-migration|DbMigration|MigrationEngine` 仅命中 `INDEX.md:267`（nop-cli 子命令清单一句）、`04-reference/source-anchors.md`（ORM-ORCH-001/ORM-PERI-001 锚点行内的类引用）、`03-runbooks/nop-cli-and-lint-gate.md`、`02-core-guides/orm-model-design.md`、`02-core-guides/model-first-development.md`（均为旁及提及，无专页）。
2. **design 五篇（00-04）是开发面事实源**：`ai-dev/design/nop-db-migration/`（00-vision / 01-architecture-baseline / 02-migration-model / 03-dialect-and-ddl / 04-execution-recovery-and-operations + README）。`ai-dev/design/nop-db-migration/README.md:25` 已明确 `docs/db-migration/*` 是历史设计稿非权威来源。**WI21 owner doc 是使用文档（读者=使用平台者），与 design（读者=改造平台者）是两套读者面，不是复制关系。**
3. **旧文档现状**：`docs/db-migration/` 共 6 文件 1982 行（`design.md` 729、`design-summary.md` 393、`quick-reference.md` 446、`README.md` 160、`xdef-corrections.md` 174、`xdef-usage-clarification.md` 80）。`README.md:111` 有「## 当前状态」节，罗列"已完成"项（元模型、项目结构等 v0 期事实），与 v2 现状显著漂移；六文件**均无 mermaid 图**（grep `stateDiagram|flowchart|graph` 零命中）；均无任何非权威标注。
4. **v1 旧路线图现状**：`ai-dev/backlog/nop-db-migration-roadmap.md` 头部（:3）已有「后继路线」banner 声明为过程记录，但其 `## Work Item Status`（:56-80）仍持有 20+ 行活状态 token `: todo`（含 WI13b fixture 清理行 :80），且带 mermaid 依赖图与完整排期视图——即"旧图仍有当前状态"，正是 WI21 出口要消灭的形态。
5. **14 个 fixture 已不再是"零引用"（新事实，WI21 前提需重锚）**：`nop-persistence/nop-db-migration/src/test/resources/_vfs/nop/db-migration/migrations/V1.0.0~V1.0.13__*.migration.xml` 共 14 个文件，在 WI1（plan 2660 :201 `[x]` 补 `id`）后已被两个测试消费：`TestMigrationV2Contract.java:60`（`MIGRATIONS_DIR`；:142 strict 档扫描类型化拒绝、:145 legacy 档可解析）、`TestRollbackByVersion.java:107-109`（跨 location 版本歧义负例，`migrations` 目录以 `MigrationParseMode.LEGACY` 参与）。它们现在是 **legacy 兼容档的行为 fixture**，不是死资源。
6. **gen 包 dbtool 依赖现状**：`nop-persistence/nop-db-migration/pom.xml:51` 以缺省（compile）scope 依赖 `nop-dbtool-core`；`gen/MigrationChangeGenerator.java:27-29` import `io.nop.dbtool.core.diff.*`（`ColumnPairingResult`/`ColumnRenamePairing`/`RenamePair`），另 import `io.nop.orm.model.*`。消费方：`nop-runner/nop-cli-core/pom.xml:98`（`CliGenMigrationCommand`）。`ai-dev/design/nop-db-migration/01-architecture-baseline.md` §九（:295-320）已如实记载该依赖（「DBM -. gen 作者辅助 .-> DBT」边 + 「该依赖的最终拆分归 CLI/工具层」说明）。
7. **WI19 Deferred 的图表述**：design 01 §九 mermaid 中 diff 装配为 `CLI -. 装配 .-> DIFFSPI` / `DBM -. SPI .-> DIFFSPI`（:306-310）；WI19 实装后语义 diff 经消费侧结构化模型级 diff 组合（roadmap:346，plan 2681 D1(c)），§九图与文字是否已同步该表述需在本 WI 一并核验（WI19 Deferred 项）。
8. **模块基线**：WI20 收口实测 plain 全模块 `Tests run: 1538, Failures: 0, Errors: 0, Skipped: 0`（`ai-dev/plans/2682-wi20-observability-audit.md:209,217,238`）。WI21 结束时模块测试必须维持全绿。
9. **工具面**：`ai-dev/tools/check-doc-links.mjs` 存在，`--strict` 为出口门禁；`ai-dev/archived/` 现有 `plans/`、`audits/`、`missions-2026-11-22/`，**无 backlog 归档先例**——v1 roadmap 收口形态因此是显式 Decision（D3）。
10. **SSOT 硬规则**（AGENTS.md Document Authority + `ai-dev/lessons/19`）：link-don't-copy、状态只住状态块、派生文档可辨、规范性/时效性分离（时效性评估属 `ai-dev/analysis/`，规范性结论原地更新）。

## Goals

- `docs-for-ai/` 出现 db-migration owner doc（使用文档读者面），进 `INDEX.md` 路由，与 design 五篇（00-04）link-not-copy（跨域指针一律 prose 表述，见 D1 裁定）。
- 旧读者有明确迁移路径：`docs/db-migration/*` 六文件全部带非权威标注 + 指针；v1 roadmap 旧图不再携带任何"当前"状态 token。
- 14 个 fixture 的处置有逐文件清单、复核结论与裁定（删除/保留不再含糊）。
- gen 包 `nop-dbtool-core` 依赖搬移评估交付（结论 + 建议；lead 已裁定 2026-12-27：仅评估，不实装）。
- design 01 §九图与 WI19 后实况的同步说明落档（WI19 Deferred 项）。
- roadmap WI21 出口三判据全部可观测达成。

## Non-Goals

- 不实现 gen 包依赖搬移（除非 lead 在评估交付后明示实装；届时另开 successor plan 或经 lead 批准在本 plan 追加 Phase）。
- 不改写/重写 `docs/db-migration/*` 的正文内容（只加非权威标注与指针；正文漂移由指针解决，不做 1982 行内容对账）。
- 不修改 `migration.xdef`、任何 main/test Java 产品代码、任何 `_gen`/`_*.xml` 生成物。
- 不做 v2 引擎行为或 CLI 契约变更（那是 WI22 及既有 WI 的面）。
- 不清理 v1 roadmap 正文中的历史修订摘要（过程记录由 git 与时效性文档承担，只消灭"当前状态"）。

## Scope

### In Scope

- 新建 `docs-for-ai/03-modules/nop-db-migration.md`（落点见 D1）+ `INDEX.md` 路由行 + 必要的 `source-anchors.md` 锚点补记。
- `docs/db-migration/` 六文件顶部非权威 banner + 指针（含 `README.md` 「当前状态」节的处置，见 D6）。
- v1 roadmap（`ai-dev/backlog/nop-db-migration-roadmap.md`）收口（形态见 D3）。
- fixture 处置清单与执行（口径见 D4）。
- gen 依赖搬移评估报告（落点见 D5）。
- design 01 §九图同步说明（WI19 Deferred 项，见 D7）。
- 全量 doc-links 门禁、owner doc 一致性抽查、模块测试回归。

### Out Of Scope

- `nop-dbtool-core`、`nop-cli-core`、`nop-orm` 的任何代码/pom 变更。
- `ai-dev/design/nop-db-migration/` 五篇（00-04）正文重写（仅 §九按 D7 做图同步这一处规范性原地更新）。
- `docs-for-ai-old/`、`docs/` 下其他历史目录。

## 平台复用表（roadmap:366-382）引用

本计划为纯文档/评估计划，复用面在**工具与文档机制**层，逐行说明：

| 复用表行 | 本计划如何使用 |
|---|---|
| 错误码 `NopException`+`ErrorCode`（`DbMigrationErrors`） | owner doc「错误码」节只链接该类锚点，不复制错误码表（link-don't-copy） |
| EQL / `IOrmTemplate` / `IDialect` / `DdlSqlCreator` / `IResourceLockManager` / `IJdbcTemplate` / `ITransactionTemplate` / `OrmDbDiffer` 各行 | owner doc 的能力描述均以锚点指向这些 anchor 并以 prose 指针指向 design 五篇（00-04）对应节（不带可解析路径，见 D1 裁定），不复制能力/限制表；`OrmDbDiffer` 行同时是 D5/D7 评估的事实边界（diff 经 SPI 由 CLI 组合，引擎不反向依赖 dbtool） |
| 迁移文件解析 `DslModelParser`+VFS+Delta | legacy 迁移指南中 v1 读者迁移路径的事实依据（strict 缺省 + legacy 档显式启用，G-6(a)） |
| （跨切面）文档同步行（roadmap:396） | 本计划的直接任务行；SSOT 状态只在 v2 roadmap Work Item Status 块流转 |

禁止做法核对：本计划不新建平行文档（新建 owner doc 前已 grep 确认无既有 owner，见 Baseline #1）、不在 `docs/` 下新建任何 AI 开发文档、不复制完整能力/配置/指标表。

## Decisions

> 每条含建议 + 备选。**lead 已于 2026-12-27 对 D1-D6 全部裁定**（裁定结论已并入各条目正文）。

### D1 owner doc 落点与结构

- **建议**：新建 `docs-for-ai/03-modules/nop-db-migration.md`，跟随 `03-modules/` 既有模块页模式（39 页先例）。命名 `nop-db-migration.md`（与模块目录名一致）。结构：定位一句话（引擎是什么、三入口）→ 快速开始（migrate/rollback/validate/info/plan/generate 命令面）→ `migration.xdef` 迁移模型要点（链接 `ai-dev/design/nop-db-migration/02`）→ 方言与能力位（链接 03，未实测方言标 `[未实测]`，roadmap:392 纪律）→ 账本/锁/事务/恢复（链接 04）→ CLI 子命令与 `nop.orm.schema-owner` 配置 → 错误码锚点 → **「从旧文档迁移」节**（= D2 的 legacy 指南落点）。
- **INDEX.md 路由**：在 By Task 表新增一行（"使用/配置数据库迁移引擎"→ owner doc），并在模块描述区补 db-migration 条目。
- **与 design 关系**：link-not-copy——owner doc 每个规范性主题只写 ≤3 行摘要 + 「以 `ai-dev/design/nop-db-migration/0N` 为准」；不复制能力表、恢复决策表、错误码全表。
- **裁定（lead 2026-12-27，draft review B1 修订）：确认落点 + 跨域指针形态收紧**。owner doc 落 `docs-for-ai/03-modules/nop-db-migration.md` + INDEX 路由；**owner doc 不含任何可解析的 `ai-dev/` inline 路径**（check-doc-links 对 docs-for-ai 引用 ai-dev 路径判 severity error，`ai-dev/tools/check-doc-links.mjs:322-324`，必红）；「设计决策以 design 五篇（00-04）为准」类指针一律 prose 表述（不带反引号可解析路径）；跨域路由由 docs-for-ai 自身承担（INDEX.md 既有开发者路由行 + `docs-for-ai/00-start-here/truth-and-precedence.md`，若需补路由行属 docs-for-ai 内部互链，合法）。不改 check-doc-links 工具（方案 b 拒绝——超出纯文档范围）。
- **备选（拒绝）**：放 `docs-for-ai/02-core-guides/`——core-guides 是横切模式（service layer、delta 等），单模块产品面属 `03-modules/` 惯例；独立 `03-modules/nop-db-migration-*.md` 多页——初始单页够用，长再拆。

### D2 legacy 迁移指南内容口径

- **建议**：指南**不是独立文件**，而是 owner doc 内「从旧文档迁移」一节（`docs/db-migration/*` 读者 → 新体系的映射表：旧概念→v2 概念→owner doc 锚点）。内容口径：
  1. 旧文档非权威声明 + 逐文件指针表（旧文件 → 现在看哪里：design 0N / owner doc 节）；
  2. v1→v2 语义变化最小集（strict 缺省 + legacy 档显式启用（G-6(a)）、账本两表 + `upgrade-ledger`（WI2）、`executeMark` 已删、`<custom>`→`customChange`）——每条链接 design/plan，不展开叙述；
  3. 既有 `migration.xdef` 资产处置：缺省 strict 解析失败时按 location 显式 legacy 档。
- **裁定（lead 2026-12-27）：确认建议方案**（legacy 指南为 owner doc 内节）。
- **备选（拒绝）**：独立 `docs-for-ai/03-modules/nop-db-migration-legacy-guide.md`——迁移是一次性时效性动作，规范化后即沉淀为 owner doc 的普通章节；独立页会变成第二个需要维护的面。v1→v2 的完整变更清单如超 3 行摘要限额，落 `ai-dev/analysis/`（时效性）并从 owner doc 链接。

### D3 旧路线图收口形态

- **建议**：**就地收口**。`ai-dev/backlog/nop-db-migration-roadmap.md` 保持原路径（v2 roadmap:5 与多个 plan 引用它，移动需回改引用面且 `ai-dev/archived/` 无 backlog 归档先例，Baseline #9）。收口动作：
  1. 头部 banner 从"保留为过程记录"升级为明确 `Superseded by nop-db-migration-v2-roadmap.md`（规范化表述，含残留项已由 v2 WI0-WI20 对齐吸收的说明）；
  2. `## Work Item Status` 块（:56-80）整体替换为单行「已由 `nop-db-migration-v2-roadmap.md` 接替（superseded 2026-12-27）；历史状态以 git 历史为准」——**不留任何 token**。这是出口"旧图不再有当前状态"的直接落点；
  3. mermaid 依赖图与阶段详情**保留**为过程记录（图本身不是状态，删除破坏历史可读性；图注补一行"过程记录，非当前路线"满足派生文档可辨）。
- **备选**：整文件移入 `ai-dev/archived/`（如 `archived/backlog/`）——需回改 v2 roadmap:5 及 2657/2660/2666/2667 等 plan 的引用，且违反"文件名归档后不变"先例适用面（plans），收益仅是目录整洁；拒绝。
- **裁定（lead 2026-12-27）**：采用上述形态。执行期实测 `roadmap-check.mjs`：若工具对"无 token 状态区"形态报错，**停下报 lead（附工具报错原文），不得自行发明 token 状态绕过**。
- **执行形态（draft review M2/Mi4 修订）**：`roadmap-check.mjs` 无 CLI main，实测以 `node -e 'import(...).then(...)'` 动态 import 驱动；实测结论（BULLET_RE 对单行无 token 状态区的放行形态 + `parseRoadmapMarkdown` 对 0 items 的语义）记录进 D5 同款 analysis 报告。

### D4 14 个零引用 fixture 清理清单与风险面

- **清单**（`_vfs/nop/db-migration/migrations/`）：`V1.0.0__init_schema` / `V1.0.1__add_email_column` / `V1.0.2__create_index` / `V1.0.3__insert_data` / `V1.0.4__update_data` / `V1.0.5__drop_table` / `V1.0.6__create_view` / `V1.0.7__drop_view` / `V1.0.8__custom_change` / `V1.0.9__rename_table` / `V1.0.10__alter_column` / `V1.0.11__drop_column` / `V1.0.12__drop_index` / `V1.0.13__sql_migration`（各 `.migration.xml`）。
- **复核结论（2026-12-27 实测）**：roadmap "零引用" 前提**已失效**。14 个文件全部被 `TestMigrationV2Contract`（strict 拒绝 :142 / legacy 可解析 :145）与 `TestRollbackByVersion`（:107-109 歧义负例）作为 **legacy 档行为 fixture** 消费；WI1 已补齐 `id`（plan 2660:201 `[x]`）。它们是活契约资产，不是死代码。
- **裁定（lead 2026-12-27）：保留转性，不删除**。处置：(a) 本 plan Current Baseline 记录新事实（本文件即载体）；(b) owner doc 的 legacy 档说明引用该 fixture 目录作为示例路径并登记其活档用途；(c) **v2 roadmap WI21 行文本不改**；澄清唯一载体 = closure audit 证据 + analysis 报告（「14 fixtures 复核为活引用，清理意图以引用证明满足」结论落在报告，roadmap 行的措辞漂移由此两处闭合）。
- **备选（已裁定拒绝）**：删除路径（删 14 个文件 + 改写两个消费测试）不做——fixtures 是活 legacy 档资产，删除属无驱动重构。

### D5 gen 包 dbtool 依赖搬移评估——交付形态与落点

- **评估内容**：`MigrationChangeGenerator`（`gen/MigrationChangeGenerator.java:27-29`）依赖 `io.nop.dbtool.core.diff.*` 的三个 diff 配对类型 + `nop-orm` 模型类型；`pom.xml:51` 为 compile scope。评估迁至 nop-orm 或独立模块的可行性与成本（依赖方向：dbtool-core 自身依赖面、diff 配对类型与 `OrmDbDiffer` 的耦合度、对 G-7(a)「核心不反向依赖 dbtool」边界的实质影响——注意 §九已声明引擎运行时不依赖 dbtool，仅 gen 作者辅助包依赖，故现状是否已满足 G-7 意图是评估核心问题）。
- **建议交付形态**：**`ai-dev/analysis/`**（如 `ai-dev/analysis/2026-12/2026-12-XX-db-migration-gen-dbtool-dep-eval.md`，带日期 + `Status: open`）。理由：SSOT 规范性/时效性分离——这是一次性评估结论，会随代码演化过时，不属规范性 design；plan 附录会被归档连带失效；design 01 §九已是规范性记载依赖现状的 owner，评估若改结论应回写 §九而非在 §九堆时效性评估。评估产出 = 结论 + 裁定建议。**裁定（lead 2026-12-27）：仅评估，不实装**——实装（迁 nop-orm/独立模块）不进本 WI：依赖是既有且 design 01 §九已承认的漂移，功能无驱动，搬移属重构风险；若 WI22 加固阶段浮现真实驱动再立 plan。
- **备选（拒绝）**：design 01 §九补记评估全文——违反"design 不写时效性/演进叙事"；plan 附录——plan 是执行文档且随归档失效。

### D6 「旧图不再有当前状态」的具体处置

"旧图"经核实落在两处（`docs/db-migration/*` 无 mermaid 图，Baseline #3；带状态的"图"是 v1 roadmap）：

1. **v1 roadmap 状态区**：按 D3 处置（Work Item Status token 全部移除 + banner superseded + 图注"过程记录"）。这是出口判据的主落点。
2. **`docs/db-migration/README.md:111` 「## 当前状态」节**：**建议整节替换**为三行非权威指针（"本目录为历史设计稿，非权威；当前能力与状态见 `docs-for-ai/03-modules/nop-db-migration.md` 与 `ai-dev/design/nop-db-migration/`"）——"当前状态"标题本身就是出口判据点名的形态，只加 banner 不删节标题不算达标。
3. **其余五文件**：顶部各加 2-3 行非权威 banner + 指针；正文不动。
4. **派生可辨规则的应用**：不采用"删除旧文档"（lesson 19 教训 D 的"被取代设计直接删除"适用于 `ai-dev/design/` 内部取代，`docs/` 是面向外部读者的历史遗留目录（AGENTS.md：不再接收新内容但不删除历史），标注 + 指针是符合"派生文档可辨"的最小处置）。
- **备选**：删除 `docs/db-migration/` 整目录——外部链接/书签断裂且 `docs/` 定位是历史遗留，删除超 WI21 口径；拒绝。
- **裁定（lead 2026-12-27）：确认建议方案**（「当前状态」节替换为接替指针；v1 roadmap 就地收口）。

### D7 design 01 §九图同步（WI19 Deferred 项）

- **建议**：核验 §九 mermaid（`01-architecture-baseline.md:295-320`）与 WI19 实装后的实况：`CLI -. 装配 .-> DIFFSPI` 的表述是否准确反映"语义 diff 经消费侧结构化模型级 diff 组合"（roadmap:346）；`DBM -. gen 作者辅助 .-> DBT` 边与 D5 评估结论一致。偏差处以规范性"原地更新为最新"修订该图与紧邻文字（一处 hunks 级改动，不重写 §九）。同步说明（改了什么、为何）记入 daily log 与 D5 analysis 报告，不写进 design 正文演进叙事。
- **备选**：不动 §九——若核验确认 WI19 实装未引入偏差，则 D7 的交付是"核验记录"而非改图，同样闭环（在 analysis 报告中记录核验证据）。

### D8 owner doc「与实现一致」的核验方式

- **建议**：独立 closure audit 子 agent（不同 task_id）做**锚点抽查对照 live 代码**：从 owner doc 抽取 ≥8 个可观测断言（如 `MigrationEngine` 公开命令面、CLI `db-migration` 子命令清单 vs `CliGenMigrationCommand` 注册面、`nop.orm.schema-owner` 配置键、错误码锚点类、账本表名、legacy 档开关），逐条 grep/live code 对照；任一断言不符即 FAIL。加 `check-doc-links.mjs --strict` 0 error 全量门禁。此核验方式写入 Phase 4 Exit Criteria，不依赖 executor 自查。

## Execution Plan

### Phase 1 - 事实复核与评估交付（无文档产出面变更）

Status: completed
Targets: `ai-dev/analysis/2026-12/`（新评估报告）、`_tmp/`（复核脚本输出）

- Item Types: `Proof | Decision`

- [x] 复核 14 个 fixture 逐文件引用面（grep 消费点落 file:line 清单，写入 D4 清单的核验附注或 analysis 报告），确认与 Baseline #5 一致或更新结论（14/14 consumed：`TestMigrationV2Contract.java:60,142,145-148` 目录级扫描 + `assertEquals(14,...)`；`TestRollbackByVersion.java:107-109`；用途登记落 analysis 报告 D4 节）
- [x] D5 评估：读 `MigrationChangeGenerator` 全文 + `io.nop.dbtool.core.diff` 三类型依赖面 + dbtool-core 自身依赖，产出可行性与成本结论 + 建议，写 `ai-dev/analysis/2026-12/2026-12-27-db-migration-gen-dbtool-dep-eval.md`（`Status: open`；报告记录 lead 裁定：仅评估不实装；新事实：依赖面含 `DefaultSchemaDiffProvider.java:30-33`，不止 gen 包）
- [x] D7 核验：design 01 §九图 vs WI19 实况，结论（改图 / 无偏差）写入同一 analysis 报告（SPI 结构/装配面一致；1 处表述偏差——gen-only 依赖归因低估，建议 hunk 已列报告，design 未改待 lead 裁定时机）
- [x] D3 前置实测：以 `node -e 'import(...)'` 动态 import 驱动 `roadmap-check.mjs` 对 v1 roadmap 单行无 token 状态区实测，记录 BULLET_RE 放行形态与 `parseRoadmapMarkdown` 0 items 语义；报错即停并报 lead（附原文）（实测通过无报错：单行无 token 不识别 → `{phases:[],overallProgress:0}` 不抛错、allDone=false；D3 收口形态安全）
- [x] owner doc 素材锚点清单落 `_tmp/`（后续 Phase 的消费输入：命令面、配置键、错误码、表名的 file:line）（`_tmp/wi21-phase1/owner-doc-anchors.md`）

Exit Criteria:

- [x] analysis 报告存在且含 D5 结论+建议、D7 核验证据、D4 fixture 复核清单
- [x] `roadmap-check.mjs` 动态 import 实测结论（BULLET_RE 放行形态 + `parseRoadmapMarkdown` 0 items 语义）已记录进 analysis 报告（D3 执行口径确定；工具报错即停并报 lead）（实测通过，见报告 D3 节）
- [x] fixture 复核清单 14/14 逐文件有引用结论（consumed-by file:line 或确认零引用）（目录级消费 + 数量断言 14 证明，见报告 D4 节）
- [x] 本 Phase 不改任何规范性文档（`No owner-doc update required`：Phase 1 只产时效性 analysis）（design 01 §九 hunk 建议仅记录在报告，待 lead 裁定）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写：本 executor 按 lead 指令不写 daily log，此项由 coordinator 收口时补写）（coordinator 写：本 executor 按 lead 指令不写 daily log，此项由 coordinator 收口时补写）

### Phase 2 - owner doc 与路由（依赖 Phase 1 锚点清单）

Status: completed
Targets: `docs-for-ai/03-modules/nop-db-migration.md`、`docs-for-ai/INDEX.md`、`docs-for-ai/04-reference/source-anchors.md`

- Item Types: `Feature | Decision`

- [x] 按 D1 结构写 owner doc：能力描述全部锚点化；未实测方言标 `[未实测]`；「从旧文档迁移」节按 D2 口径落成（owner doc 84 行；锚点全部来自 `_tmp/wi21-phase1/owner-doc-anchors.md` 实测 file:line；本 Phase 未实测任何方言能力，owner doc 不含方言能力位声明，无 `[未实测]` 标注需求——方言细节全部 prose 指向 design 03）
- [x] `INDEX.md` 新增 By Task 路由行 + 模块条目（coordinator 串行写共享面的约束不适用于本单计划执行，但 INDEX 属共享派生面，改动保持最小 hunks）（单行路由行落 INDEX.md:237，含模块条目语义；零其他行改动）
- [x] `source-anchors.md` 仅在 owner doc 引用了尚未登记的实现锚点时补记（不重排既有行）（补 `DBMIG-001` 单行于 ORM-MIG-001 行前，既有行未动）
- [x] 全文 link-not-copy 自检：对 owner doc 跑 grep，确认无复制的完整表（能力表/错误码全表/配置默认值表）（命令面表为锚点自建非复制；指标仅 ≤3 行摘要 + prose 指向 design 04；错误码只给锚点不复制全表；设计五篇指针全部 prose 表述，全文 grep `ai-dev/` 0 命中）

Exit Criteria:

- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（本 Phase 起每 Phase 收口重跑）（2026-12-27 实测 exit=0，0 error，owner doc/INDEX/source-anchors 变更后复跑）
- [x] owner doc 覆盖 roadmap M4 出口要求的"与实现一致"面：命令面/配置键/错误码/账本/legacy 档五主题齐备且各带锚点（五节齐备，锚点见各节）
- [x] owner doc 跨域指针核验：指向 design 五篇（00-04）的 prose 指针 ≥4 处 + INDEX/桥接路由存在断言（INDEX.md 含 db-migration owner doc 路由行）；grep 证明 owner doc 中零个可解析的 `ai-dev/` inline 路径（BOUNDARY error 面排除）；无整段复制（link-not-copy 抽查）（design 五篇 prose 指针 6 处（定位节 00-04 总指针、指标节 design 04、fixture 节 design 00、迁移节 design 00/02×3、旧文档迁移节 00-04 与 02）；grep `ai-dev/` owner doc 全文 0 命中；INDEX.md:237 路由行存在且 doc-links 通过）
- [x] 「从旧文档迁移」节含 `docs/db-migration/` 六文件的逐文件指针表（6/6：README/design/design-summary/quick-reference/xdef-corrections/xdef-usage-clarification）
- [x] owner doc 一致性预核（executor 自查轮，非 closure audit）：D8 断言清单 ≥8 条逐条过（9 条实测：①MigrationEngine 方法面（audit 修正：facade 实为 11 方法，owner doc 已订正——9 为漏 baseline 与 rollback 重载） ②CliDbMigrationCommand :25 子命令 8+generate 包装 ③OrmConfigs :60 schema-owner ④app.orm.xml :44/:165 账本双表 ⑤MigrationParseMode :10 ⑥DbMigrationErrors :90/:95 ⑦MigrationMetrics 五 meter 名 ⑧MigrationEventType 枚举面 ⑨legacy fixture 目录 14 文件存在——均对照 live 代码 grep 命中）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写：本 executor 按 lead 指令不写 daily log，此项由 coordinator 收口时补写）（coordinator 写：本 executor 按 lead 指令不写 daily log，此项由 coordinator 收口时补写）

### Phase 3 - legacy 标注、旧图收口与 fixture 裁定落地（依赖 Phase 2 指针表）

Status: completed
Targets: `docs/db-migration/*.md`（6 文件）、`ai-dev/backlog/nop-db-migration-roadmap.md`

- Item Types: `Fix | Decision`

- [x] `docs/db-migration/README.md`：「## 当前状态」节按 D6-2 整节替换为非权威指针；顶部加 banner（节标题与罗列内容整体移除，替换为单段接替指针；exit criterion 的「标题不存在」口径为准）
- [x] 其余五文件（design.md、design-summary.md、quick-reference.md、xdef-corrections.md、xdef-usage-clarification.md）顶部加非权威 banner + owner doc 指针（6/6 banner 落地，逐文件人工核验指向目标存在：`docs-for-ai/03-modules/nop-db-migration.md` + `ai-dev/design/nop-db-migration/` 00–04 均实测存在）
- [x] v1 roadmap 按 D3 收口：banner superseded（含日期口径 2026-12-27）、Work Item Status 区块替换为单行接替指针（三行元信息引语一并替换，Mi3）、mermaid 图注"过程记录，非当前路线"（状态区 grep `: todo`/`: planned` 均 0 命中）
- [x] fixture 处置按 D4 已裁定口径执行：保留转性（零文件变更）——14/14 引用证明 + 活档用途登记，结论落 analysis 报告与 closure audit 证据（v2 roadmap WI21 行文本不改）（本 Phase 实测零 fixture 文件变更；Phase 1 analysis 报告已承载引用证明，无追加动作）
- [x] v2 roadmap 若有因 D3/D5 结论需要修正的表述（如 :5 旧图关系描述），按 Reconcile-on-touch 同变更内修正（实测 `nop-db-migration-v2-roadmap.md:5` 既有表述「旧图是过程记录，本图是目标架构的当前路线；旧图在 WI21 收口」与 D3 收口后实况一致，无需修正，零改动）

Exit Criteria:

- [x] grep `docs/db-migration/*.md` 顶部：6/6 文件含非权威标注 + 指针；**6 个 banner 指针逐文件人工核验其指向目标存在**（docs/ 不在 check-doc-links 扫描面，指针目标不靠工具兜底，Mi2）（实测：6/6 顶部含 banner；`docs-for-ai/03-modules/nop-db-migration.md` 与 `ai-dev/design/nop-db-migration/` 00–04 五篇逐一 ls 存在）
- [x] grep `ai-dev/backlog/nop-db-migration-roadmap.md`：`## Work Item Status` 区块内 0 个 `: todo` / `: planned` 状态 token；"## 当前状态"标题在 `docs/db-migration/README.md` 中不存在（两 grep 均 0 命中实测）
- [x] v1 roadmap 的 v2 指向链接（`nop-db-migration-v2-roadmap.md`）仍可解析（doc-links 门禁覆盖）（banner 链接保留原相对链接形态，check-doc-links 全量复跑未报该文件）
- [x] `N/A: 保留转性，零文件变更`（D4 删除路径已裁定拒绝，无测试回归面）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（Phase 3 收口复跑实测 exit=0，0 error / 54 warning，warning 均为既有他 plan 项，与本 Phase 无关）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写：本 executor 按 lead 指令不写 daily log，此项由 coordinator 收口时补写）

### Phase 4 - 门禁、一致性与 closure audit（依赖 Phase 2+3）

Status: in progress
Targets: 全部交付文件 + 本 plan + roadmap 状态（coordinator 写）

- Item Types: `Proof`

- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 最终轮：退出码 0，0 error
- [x] `node ai-dev/tools/scan-doc-redundancy.mjs` 核对：本计划新增内容若命中 SSOT 棘轮（如状态 token 误引），同变更内 `--update` 收缩基线（AGENTS.md Mandatory Updates #5）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0
- [x] 独立 closure audit（独立子 agent，不同 task_id）按 D8 执行：owner doc ≥8 断言对照 live 代码 + 逐条 Exit Criteria/Closure Gate 验证 + "旧图不再有当前状态"复核（v1 roadmap 状态区 + README 当前状态节双落点）
- [x] closure audit 证据写入本 plan `## Closure Gates

- [x] G1 出口判据 1：`check-doc-links --strict` 0 error（lead 与 auditor 双跑实测 exit 0）
- [x] G2 出口判据 2：owner doc 与实现一致（D8 12 条锚点：auditor 实测 11 PASS + 1 修正项「9→11 方法」已由 lead 订正 owner doc/source-anchors/plan 三处，门禁复跑仍 0）
- [x] G3 出口判据 3：旧图不再有"当前"状态（v1 roadmap 状态区零 token 单行接替指针 + 图注「过程记录」；`docs/db-migration/README.md`「当前状态」节替换为接替指针；双落点复核 PASS）
- [x] G4 fixture 裁定落地：14/14 活引用证明（TestMigrationV2Contract :60/:142/:145-148 + TestRollbackByVersion :107-109 live 实测命中）+ 活档用途登记进 analysis 报告；v2 roadmap WI21 行文本不改（M1 口径）
- [x] G5 gen 依赖评估报告：`ai-dev/analysis/2026-12/2026-12-27-db-migration-gen-dbtool-dep-eval.md`（open 时效性文档；三方案对比 + Option A 结论 + 新事实依赖面含 diff SPI 默认实现）
- [x] G6 design 01 §九核验与订正：结构/实现位置/CLI 装配与 live 一致；依赖面低估偏差已由 lead 按报告建议 hunk 订正（:313 mermaid 边 + :319 句）
- [x] G7 无降级 defect：纯文档面；模块测试面 N/A（guide 纯文档豁免；D4 删除路径已裁定拒绝）
- [x] G8 `check-plan-checklist --strict` 0（本文件）
- [x] G9 独立 closure audit：APPROVED-with-corrections（无 REJECTED 级问题；唯一修正项已落地复核）
- [x] G10 anti-hollow/SSOT：owner doc 零整段复制（link-not-copy 抽查 PASS）、指标 ≤3 行摘要+指针、错误码只给锚点；无第二事实源

## Deferred But Adjudicated

- **gen 包 dbtool 依赖实装搬移**：已裁定仅评估不实装（lead 2026-12-27）——评估报告保持 open 时效性文档；若 WI22 加固阶段浮现真实驱动（如模块拆分需求）再立 plan。Classification: deferred-with-report；Why Not Blocking Closure: 依赖无环单向、引擎四包零 dbtool 依赖实测成立、design 01 §九已如实记载。
- **D7 §九图/句订正**：已由 lead 当轮应用（非 Deferred）；登记于此仅作审计溯源。

## Follow-ups

- `roadmap-check.mjs` 动态 import 实测结论（单行无 token 状态区安全兼容、0 items 语义）已记录于 analysis 报告——后续其他旧 roadmap 收口可直接复用该形态。
- analysis 报告若结论演化（依赖面变动），应回写 design 01 §九而非新建平行文档（SSOT reconcile-on-touch）。

## Closure

Status Note: WI21 出口达成。四个 Phase 完成：事实复核与评估交付（14/14 fixtures 活引用证明——「零引用 fixture」前提失效，保留转性；gen 包 dbtool 依赖评估报告落 analysis（open 状态时效性文档，结论 Option A 维持现状；新事实=依赖面含 WI19 diff SPI 默认实现，G-7(a) 实质仍满足）；roadmap-check 动态 import 实测（单行无 token 状态区安全兼容））；owner doc（`docs-for-ai/03-modules/nop-db-migration.md` 84 行、零可解析 ai-dev/ inline 路径、prose design 指针、INDEX 路由行 + source-anchors DBMIG-001）；legacy 标注（docs/db-migration/ 6 文件非权威 banner + 指针逐文件核验、README「当前状态」节替换、v1 roadmap Status 区单行接替指针零 token + 图注「过程记录」）；门禁三脚本全 0。独立 closure audit 判 APPROVED-with-corrections（12 条 D8 锚点 11 PASS，1 条修正=owner doc 命令面计数失实「9 方法」→ facade 实为 11 方法（漏 baseline 与 rollback 重载），lead 已订正 owner doc/source-anchors/plan 三处并复跑门禁仍 0）。

Completed: 2026-12-27

Closure Audit Evidence:

- Reviewer / Agent: wi21-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi21-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（唯一必须修正项已落地：owner doc :15 「9 个方法」→「11 个方法（10 命令面）」+ 命令面表补 baseline:137 与 rollback:154 重载两行 + source-anchors DBMIG-001 同步 + plan 自查注记订正；修后 doc-links --strict 仍 0）。
  - roadmap 三出口全 PASS：doc-links 0 error（auditor 实跑）；owner doc 与实现一致（D8 12 条锚点 11 实测命中 + 修正后第 12 条闭合）；旧图不再有"当前"状态（v1 roadmap 零 token 单行指针 + 图注过程记录；README「当前状态」节替换）。
  - SSOT 抽查 PASS（指标 ≤3 行摘要+指针、错误码只给锚点、无能力/配置表复制、无第二事实源）；link-not-copy PASS。
  - 三脚本：check-doc-links --strict 0；scan-doc-redundancy 0（棘轮只收缩）；check-plan-checklist --strict 0。
  - 并发面：交付面 14 文件 + 2 处 lead/coordinator 动作；nop-ai 2 文件 + vfs-index 为并发会话面，零交集。

Follow-up:

- gen 包 dbtool 依赖评估报告保持 open 状态（时效性文档）（结论 Option A 维持现状；若 WI22 浮现驱动再立 plan）。
- analysis 报告含 D3 工具兼容实测结论（单行无 token 状态区安全），供后续旧 roadmap 收口复用。
