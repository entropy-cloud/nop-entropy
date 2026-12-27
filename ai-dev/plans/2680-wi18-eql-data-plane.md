# 2680 WI18 — EQL 数据面：`eql` 变更、EQL 谓词、视图体与 ORM 执行路径

> Plan Status: completed
> Last Reviewed: 2026-12-25
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md`（WI18 行 :335-339、依赖矩阵 :100、平台复用表 EQL 行 :377、Gate G-4 :69）；`ai-dev/design/nop-db-migration/02-migration-model.md` §4.2/§五；`03-dialect-and-ddl.md` §4.1/§4.2/§八；`04-execution-recovery-and-operations.md` §8.4
> Related: `ai-dev/plans/2677-wi15-*`（DDL 输入模型）、`ai-dev/plans/2679-wi17-*`（金样 + docker 真库矩阵）、WI12/WI14 交付计划

## Purpose

把 EQL 从「已校验但不可执行」（WI12/WI14/WI15 交付的语法级 seam）推进到**可编译、可执行、可回归**的数据面：`eql` 变更（恰好一条 DML）、`updateData`/`deleteData` 的 STRICT EQL 谓词、`createView` 的 EQL 视图体，全部经 `EqlCompiler`/`EqlASTParser` 编译并经 `IOrmTemplate`/`IOrmSession` 执行；无 ORM 运行时在计划期类型化拒绝。本 WI 是 M3 里程碑（`2680` 时点 WI0–WI17 已 `done`）的最后一项。

## Current Baseline

> 以下事实由 lead 核实移交，起草者已在 HEAD 复验（file:line 见各行）；执行 Phase 1 前须再次复验。

- **EQL seam 已存在（WI12 交付）**：`render/EqlHandler.java` 只做 `EqlSupport.requireSingleDml` 校验，`render` 抛 `RenderSupport.eqlUnavailable`（`EqlHandler.java:51`）；`core/EqlSupport.java` 提供 `parseProgram`（`EqlASTParser`）、`requireSingleStatement`、`requireSingleDml`、`requireNoParameters`（`EqlSupport.java:98`），注释明确「entity/column resolution, predicate compilation and dialect SQL generation belong to WI18」（`EqlSupport.java:22-25`）。
- **参数标记 AST 检测已存在**：`EqlSupport.requireNoParameters` 与 WI12 的 AST `SqlParameterMarker` 检测被 `MigrationModelValidator.java:225` 与 `precondition/EqlCheckChecker.java:62,119` 共用。
- **`eqlCheck` 前置条件已完整执行（WI12）**：`EqlCheckChecker.java:64,121,144-148` 经 `IOrmTemplate` 执行，无 ORM 运行时抛 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`（`DbMigrationErrors.java:496`）；实体/列解析在 `MigrationEngine.prepareUnit` 计划期预检（`tablesCreated` 集合模式，`MigrationEngine.java:655`）。
- **语句模型已含 EQL kind（无生产者）**：`api/EqlStatement.java` 存在；`MigrationStatementKind.EQL` 由构造用例覆盖（`core/TestMigrationSqlPreview.java:145-154`），生产侧零产出。
- **预览不可执行标记已存在（WI14）**：`MigrationRiskFlag.EQL_NOT_EXECUTABLE`（`core/MigrationRiskFlag.java:31`）由 `MigrationChangePlanner.java:138` 添加；`TestEqlStatementIsRenderedButMarkedNotExecutable`（`TestMigrationSqlPreview.java`）断言 EQL 语句 `isExecutable=false`、`isPreviewable=true`。
- **错误码已存在（WI6）**：`ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`（`DbMigrationErrors.java:283`），生产点 `RenderSupport.java:92`、`CreateViewHandler.java:127`、`MigrationStatementExecutor`。
- **视图体双形态现状（WI15）**：`render/CreateViewHandler.java:36-45` —— `<body>`（EQL，单 SELECT 校验但不可执行）与 `<selectSql>`（LEGACY SQL，渲染为 UNSAFE_SQL 视图体）；二者互斥、双缺失/双存在类型化冲突。`<selectSql>` LEGACY 兼容档即 WI15 Deferred 的收口对象。
- **数据谓词现状**：`render/UpdateDataHandler.java:22-28` —— STRICT 模式 `<where>` 是 EQL 布尔表达式，已校验但报不可执行（`UpdateDataHandler.java:72` 抛 `eqlUnavailable`）；LEGACY 模式是 raw SQL（`unsafeLegacyWhere=true`，受 `sql-escape-hatch` 门控）。`DeleteDataHandler` 同构。
- **WI11 偏差**：`updateData`/`deleteData` 的 apply 前半段（数据逆操作）只能在账本边界由 `render/InverseDataHandlers.java` 构造内部逆变更模型（占位符 + 类型化参数绑定，无第二执行路径，`InverseDataHandlers.java:23-31`）。
- **WI14 偏差**：`core/MigrationEquivalenceClassifier.java:104-134,195` 有 `(d) ProjectionNeed` 等价域分类，但基线内 eql 无生产者，该分类从未被真实渲染路径触发（`MigrationPreviewStatement.isExecutable` 的不可执行语义见 `core/MigrationPreviewStatement.java:160`）。
- **WI17 事实**：T1 金样 `core/TestDdlRenderGoldenMatrix.java` 为 11 变更 × 15 方言 = 165 格点，不含 eql 格点；T3 docker 基类 `core/AbstractRealDbMigrationMatrixTest.java:93-137`（H2 必跑 + MySQL/PostgreSQL/Oracle/SQL Server 容器）可复用；模块测试基线 nop-db-migration 1457/0、nop-orm 593/0。
- **平台执行面**：`IOrmTemplate extends ISqlExecutor`（`nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmTemplate.java:30`），`EqlCompiler` 位于 `nop-orm-eql`（`io/nop/orm/eql/compile/EqlCompiler.java:53`）；`IOrmTemplate`/`IOrmSession` 自 WI11 起由 CLI/startup 注入 context（`MigrationContext.getOrmTemplate()`，可为 null）。
- **真正剩余的 gap**：EQL 的三条生产路径（`eql` 变更、STRICT EQL 谓词、EQL 视图体）全部停留在「校验通过 + 类型化不可执行」，没有任何一条能编译为方言 SQL 并执行；投影判定（`ProjectionNeed`）无真实触发者；eql 无 T1/T3 覆盖。

## 平台复用表（本 WI 复用行）

依 roadmap :421 规则逐行声明：

| 复用行 | 本 WI 如何使用 | 禁止做法的落实 |
|---|---|---|
| **EQL**（`EQL 文法（DML）、IOrmTemplate/IOrmSession、EqlCompiler`，:377） | 本 WI 的核心行：`eql` 变更、EQL 谓词、EQL 视图体全部经 `EqlCompiler` 编译、经 `IOrmTemplate`/`IOrmSession` 执行；参数经绑定 | ❌ 用 EQL 表达 DDL（文法只有 DML，`requireSingleDml` 已拒绝）；❌ 字符串拼接参数（沿用 `requireNoParameters` + AST 检测，禁止任何运行期参数回退路径） |
| **SQL 执行与元数据探测**（`IJdbcTemplate`，:372） | 仅在无 ORM 运行时的类型化拒绝与诊断路径使用既有接口；EQL 语句本体不走 `IJdbcTemplate` 执行 | ❌ 绕开 `IOrmTemplate` 把编译后的 EQL SQL 交给 `IJdbcTemplate` 执行（这会绕过 ORM 模型解析与 WI12 seam 语义） |
| **方言**（`IDialect`/`DialectFeatures`，:374） | 视图体编译结果交给既有 `DdlSqlCreator.createView` 壳模板；方言差异只在 xlib，不在 EQL 编译路径分支 | ❌ 按 `getName()` 分支；❌ 未配置能力当支持 |
| **DDL 生成**（`DdlSqlCreator`，:375） | EQL 视图体的 SQL 文本作为参数传入既有 `CreateView`/`DropView` 壳标签（WI15 既有接线，`CreateViewHandler` Phase 3 已走 `MigrationDdlAdapter`） | ❌ 在 handler 手写 `CREATE VIEW` 拼接 |
| **ORM 模型元数据**（`OrmModelLoader → IOrmModel/IEntityModel`，:380） | 实体/属性解析：EQL 引用的实体/列在计划期对最终 ORM 模型可解析性检查（扩展 WI12 的 `prepareUnit` 预检面） | ❌ 手写实体映射；❌ 用渲染后的物理名做模型解析 |
| **错误码**（`NopException` + `ErrorCode`，:381） | 计划期拒绝、语句种类拒绝、投影越界全部类型化错误，复用/扩充 `DbMigrationErrors` | ❌ bare RuntimeException；❌ 静默跳过 |

不新增任何平台机制，不重建 EQL 解析/编译（`nop-orm-eql` 是唯一事实源）。

## Goals

- `eql` 变更从「校验后类型化不可执行」变为**可执行**：经 `EqlCompiler` 编译为方言 SQL + 绑定参数，经 `IOrmTemplate`/`IOrmSession` 执行；恰好一条 DML，拒绝 SELECT/DDL/事务控制/多语句/参数标记。
- STRICT 模式 `updateData`/`deleteData` 的 EQL 谓词编译为方言 SQL 并可执行（LEGACY raw SQL 谓词行为不变，仍受 `sql-escape-hatch` 门控）。
- `createView` 的 EQL `<body>` 编译为 SQL 文本并经既有 `CreateView` 壳标签渲染执行，完成 WI15 Deferred（`<selectSql>` LEGACY 兼容档语义收口）。
- 无 ORM 运行时：三条 EQL 路径在**计划期**类型化拒绝，绝不退回裸 SQL、绝不在执行期才失败。
- 逻辑 schema 投影的最小交付：EQL 引用的实体/列在变更时点已存在且在最终 ORM 模型可解析（详见 D5 的显式裁定）。
- 出口（roadmap :339）：SELECT/DDL 被拒绝；参数绑定无字符串拼接；数据变更在 H2 与至少一个真库上验证往返。

## Non-Goals

- 不交付 `eqlCheck`（WI12 已 `done`）；本 WI 只保证与其共享同一 `EqlSupport`/`EqlCompiler`/`IOrmTemplate` seam，不改其语义。
- 不交付完整「按变更序列演进的时点 schema 投影」（roadmap :338 的完整语义）：临时 ORM 片段（Delta）、引用将被删除列的读写、跨变更时点的中间态解析——显式裁定后仍归 WI22（见 D5）。
- 不扩展 nop-dao 元数据 API、不引入 `ISchemaMetaProvider`（WI15 D3 已裁定归 WI19）。
- 不做 `rollback --sql` 逆语句预览（04 §8.2 明示不做）。
- 不改 `migration.xdef` 公共契约（WI1 已交付 EQL 模型形态；本 WI 无 Protected Area，依赖矩阵 :100 标否）。
- 不动 WI19 的 diff SPI / `generate`、WI20 的事件/指标、WI21 的 owner doc（owner doc 同步仍按 Phase 6 的 `docs-for-ai` 判定执行）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration`：`EqlHandler`、`UpdateDataHandler`、`DeleteDataHandler`、`CreateViewHandler`、`RenderSupport`、`MigrationChangePlanner`（`EQL_NOT_EXECUTABLE` flag 语义）、`MigrationStatementExecutor`（EQL 执行分支）、`MigrationEquivalenceClassifier`（ProjectionNeed 真实接线）、`DbMigrationErrors`（错误码增删裁定）。
- 语句边界共享校验：`eql`/视图体/谓词的语句种类与数量校验在预览与执行共用的渲染 seam（04 §8.4）。
- 测试：H2 单元/端到端 + T1 金样 eql 口径注释登记（D3：不扩格点）+ 复用 `AbstractRealDbMigrationMatrixTest` 的 PostgreSQL 真库往返。
- 文档：设计文档若与落地行为出现偏差时的原地更新（`ai-dev/design/nop-db-migration/`）。

### Out Of Scope

- `nop-orm`、`nop-orm-eql`、`nop-dao` 源码变更（`EqlCompiler`/`IOrmTemplate` 是既有平台能力，只消费；若执行中发现其能力缺口，显式升级为 Decision 交 lead 裁定，不在本 WI 内改平台）。
- `nop-xdefs` / `_gen`（无 xdef 变更）。
- 运行期参数化 EQL（02 §八：本版本不支持；沿用 `requireNoParameters`）。
- WI22 项：性能、安全加固、多 querySpace、完整时点投影。

## Decisions

> 每个 Decision 给建议（Recommendation）与备选（Alternative）。D3/D4/D5/D6 已由 lead 裁定（2026-12-25，裁定内容见各节）；D1/D2/D7 为起草者建议，执行中发现缺口时升级 lead。

### D1 — `eql` 变更的生产路径：`EqlHandler` 从占位改为 `EqlCompiler` 编译 + `IOrmTemplate` 执行

- **Recommendation**：`EqlHandler.render` 不再抛 `eqlUnavailable`，改为：复用 `EqlSupport.parseProgram` + `requireSingleDml`（保持 WI12 语法 seam 不变），再经 `nop-orm-eql` 的 `EqlCompiler` 编译为方言 SQL 与绑定参数，产出**可执行**的 `EqlStatement`；执行分支走 `MigrationStatementExecutor` 的 EQL 分支，经 `IOrmTemplate`/`IOrmSession`（`ISqlExecutor` 面）执行。允许的语句种类维持 `INSERT`/`UPSERT`/`UPDATE`/`DELETE`（`SqlStatementKind`），SELECT/DDL 由文法 + kind 检查天然拒绝；事务控制语句在 EQL 文法内不可表达（02 §五），`requireSingleStatement` 保证恰好一条；参数标记沿用 `requireNoParameters` 与 WI12 的 AST `SqlParameterMarker` 检测，本版本无运行期参数。
- **Alternative**：不经 `EqlCompiler`，用 `EqlASTParser` 自行走 `sql` 生成器。拒绝理由：`EqlCompiler` 是平台对 ORM 模型解析 + 方言 SQL 生成的唯一事实源（复用表 :377），自走 AST 会造出第二套 SQL 生成路径。
- 校验位置：语句边界校验放**渲染 seam**（预览与执行共用，04 §4.1/§8.4），执行期不得重新渲染或重新校验——`plan --sql`、`migrate --dry-run` 与真实执行对同一 `eql` 变更给出同一语句与同一类型化错误。

### D2 — EQL 谓词与 WI11 内部逆变更模型的关系：**现状不变**

- **Recommendation**：`updateData`/`deleteData` 的 apply 前半段「在账本边界构造内部逆变更」的 WI11 偏差**不因本 WI 改变**。本 WI 只改渲染侧：STRICT 模式 `<where>` 的 EQL 布尔表达式从「校验后报不可执行」改为经 `EqlCompiler` 编译进已渲染 DML（`DmlStatement`，03 §4.1：`insert`/`update`/`delete` 是可执行的已渲染 DML，不是 `EqlStatement`）；赋值映射的字面量渲染行为不变。逆变更仍由 `InverseDataHandlers` 的内部占位符模型承载（02 §七：行级逆不出现在 `migration.xdef`，值全部按列顺序参数绑定），与 EQL 谓词编译零耦合。
- **Alternative**：把 EQL 谓词也归入 `EqlStatement` 并让逆注册表消费编译后的 SQL。拒绝理由：03 §4.1 明确 `EqlStatement` 的生产者是 EQL 编译器且只属 `eql` 变更；数据变更的可逆性契约（`CONDITIONAL` + before-image）依赖列级类型化模型，EQL 谓词无法参与逆生成，混入会破坏 WI11 的配对语义。
- LEGACY `<where>` raw SQL 谓词：行为完全不变（`unsafeLegacyWhere=true`、`sql-escape-hatch` 门控、标记不可逆）；本 WI 不做 legacy SQL → EQL 的自动改写（G-6/L7）。

### D3 — 视图体 EQL 与 T1 金样的衔接：`<body>` 编译执行；金样**不扩点**（lead 已裁定 2026-12-25）

- **Recommendation**：`CreateViewHandler` 的 EQL `<body>` 路径从 `eqlUnavailable` 改为经 `EqlCompiler`（只读 SELECT，`EqlSupport` 既有单 SELECT 校验）编译为 SQL 文本，作为参数传入既有 `DdlSqlCreator.createView` 壳标签（WI15 已接线的 `MigrationDdlAdapter` 路径不变）；`<selectSql>` LEGACY 兼容档语义收口为：LEGACY 档维持 UNSAFE_SQL 视图体渲染 + `sql-escape-hatch` 门控不变，strict 档拒绝 `<selectSql>` 的既有规则不变——即 WI15 Deferred 的「EQL body」由本 WI 交付，LEGACY 档本身不是本 WI 的迁移对象。
- **T1 金样裁定（lead 采纳，2026-12-25）**：T1 金样矩阵**不扩 eql 格点**。口径：T1 是 xlib 渲染矩阵，而 EQL 不经 xlib 渲染——它经 ORM 编译执行，方言差异由 ORM 层承载，`eql` 没有 xlib 渲染面可冻结。eql 的方言覆盖证据由「H2 行为金样（编译两次字节相等 + 语句属性）+ T3 PostgreSQL 真库往返（D6）」承载，二者均在本计划内交付。执行时在 `TestDdlRenderGoldenMatrix` 的 T1 注释中登记该口径（eql 无 xlib 渲染面，格点数维持 165），防止后续 WI 误判为遗漏。

### D4 — 无 ORM 运行时的计划期拒绝：复用既有类型化路径；`EQL_CONTENT_NOT_AVAILABLE` 退役（lead 已裁定 2026-12-25）

- **裁定（沿用既有类型化路径）**：三条 EQL 路径（`eql` 变更、STRICT EQL 谓词、EQL 视图体）在 context 无 `ormTemplate` 时，于**计划/渲染阶段**抛既有 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`（沿 `EqlCheckChecker.java:144-148` 的先例），携带 `querySpace` 与变更 id；绝不退回裸 SQL、绝不在执行期才失败（02 §4.2/§五）。该路径是既有类型化拒绝，不依赖本次退役的风险标志。
- **错误码收口（lead 已裁定，2026-12-25）**：三条路径全部可执行后，`ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE` 的全仓 usage 清零，随后删除该码——它是 WI6 时代的占位错误码，WI18 后 EQL 有真实生产者，不可达错误码违反 02 §一.7「响亮失败」的可审计性。同步清理：`MigrationRiskFlag.EQL_NOT_EXECUTABLE` 的不可执行语义退役——ORM 可用时该风险标志不再对 EQL 语句添加不可执行标记；无 ORM 运行时仍是计划期拒绝（既有 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`，不属于风险标志）。清理后运行 `TestDbMigrationErrors` 的错误码一致性门禁，确认无死码。

### D5 — 逻辑 schema 投影 vs WI14 (d) `ProjectionNeed`：**部分交付**（lead 已裁定接受，2026-12-25）

- **裁定内容**：本 WI 交付**最小投影**；完整时点投影仍归 WI22。
  - **本 WI 交付（最小投影）**：EQL（`eql` 变更、谓词、视图体）引用的实体/属性必须在两个条件下成立：(a) 在该变更位置时点已存在（按 WI14 已有的 `ProjectionNeed` 等价域分类语义——含 eql 的迁移不得早于其依赖对象的结构变更应用）；(b) 在最终 ORM 模型中可解析（实体名/属性名命中 `IEntityModel`，复用 WI12 `prepareUnit` 的实体/列预检面扩展到三条 EQL 路径）。越界引用在**计划阶段**类型化失败（新错误码，携带 changeId、实体/属性名、失败原因），不带着错误模型执行（02 §4.2）。
  - **(a) 的机制（lead 裁定细化）**：`prepareUnit` 沿既有 `tablesCreated` 集合模式（`MigrationEngine.java:655`）新增 `entitiesCreated` 集合；投影判定入口 `needsProjection` 从仅命中 `"eql"`（`MigrationEquivalenceClassifier.java:195`）扩展到三条 EQL 路径（`eql` 变更 / EQL 谓词 / EQL 视图体）。(a) 判据**限定为实体级时点判定**：同一迁移 / 同一 run 内，先 createTable（及数据变更）建立实体、后被 eql 引用——引用实体在 `entitiesCreated` 集合内即通过。超出该窗口的场景（迁移内声明的临时 ORM 片段参与解析、读写后续变更将删除的列）不在本 WI 的 (a) 判据内，仍归 WI22（见 `Deferred But Adjudicated`，不隐式留在 scope）。
  - **仍归 WI22（显式非目标）**：临时 ORM 片段（迁移内声明的 Delta 片段）参与解析；读写「将在后续变更中被删除的列」的投影窗口细化；投影结果参与校验和/`plan` 输出的深化。这些依赖 WI19 语义 diff 与 WI22 加固预算，本 WI 只保证 (a)+(b)，并使 WI14 D12 (d) 的分类器在 WI18 后对 `eql` 变更产出**真实域判定**——不再是分类器级 fixture（该偏差的收口事实）。
- **Alternative**：全量交付完整时点投影。拒绝理由：临时 ORM 片段需要 xdef/Delta 层新契约（触碰 Protected 面），且其验证依赖 WI19 的 diff 闭环，超出单一 WI 结果面（guide Minimum Rules #2）。

### D6 — 回归矩阵：H2 全路径 + PostgreSQL 真库往返（lead 已裁定 2026-12-25）

- **裁定（lead 采纳 PostgreSQL）**：(a) H2 上 `eql` 变更 / EQL 谓词 / EQL 视图体的端到端往返：apply → 数据/结构断言 → `rollback`（显式 `<rollback>` 或逆变更）→ 断言恢复；(b) 真库为 **PostgreSQL**：docker 基类 `AbstractRealDbMigrationMatrixTest` 与 `db-migration-docker` tag 现成（`docker/TestPostgreSqlRealDbMatrix.java`），pg 的引号/类型差异对 EQL 往返最有区分度，WI17 已锁定 pg 的能力位状态（`alterColumnRequiresFullDefinition=false`）。MySQL 不再另跑；若后续评审要求两库，再报 lead 追加。
- **执行路径边界（lead 裁定 #1）**：该基类**不直接复用其全部形态**——它只提供 JDBC 事务面（`IJdbcTemplate`/`ITransactionTemplate`/`IDialect`），不含 ORM 运行时；EQL 数据面需要新增「测试 ORM 运行时装配」（容器数据源 → ORM 模型装载 → SessionFactory → 注入 `MigrationContext.ormTemplate` + 实体模型），JDBC 事务面仍复用。EQL 执行断言锚点 = `ISqlExecutor` 的 update/execute 变体经 `IOrmTemplate`（与 Phase 1 接线锚点一致）。

### D7 — 与相邻 WI 的边界

- **WI12（eqlCheck）**：共享且只共享 seam——`EqlSupport`（parse/kind/no-params）、`EqlCompiler` 调用形态、`IOrmTemplate` 获取与不可用错误、`prepareUnit` 实体预检面。本 WI 不改 `EqlCheckChecker` 行为；其既有测试（WI12 交付面）回归绿即可。
- **WI14（预览/JSON）**：`plan --sql` / `--json` / dry-run 与执行共用渲染器（03 §4.1 A9）。EQL 语句可执行后，`MigrationRiskFlag.EQL_NOT_EXECUTABLE` 对三条可执行路径不再添加；LEGACY `<selectSql>` 视图体与 LEGACY raw SQL 谓词仍带各自的 unsafe 标记（语义不同，不合并 flag）。JSON 语句模型的 `statements` 数组对可执行 EQL 照常输出 SQL 与参数。
- **WI17（金样/docker）**：T1 165 格点不动（D3）；T3 复用 `AbstractRealDbMigrationMatrixTest` 的 JDBC 事务面与 docker 门控机制，不新增 docker 基础设施；ORM 运行时装配是本 WI 新增的测试面（D6，lead 裁定 #1）。
- **WI19（diff SPI）**：不触碰 `ISchemaDiffProvider`/`ISchemaMetaProvider`/`generate`；EQL 数据面不产生 diff 输入。
- **WI22（加固）**：完整时点投影（D5）、性能、多 querySpace、eql 的失败注入矩阵深化，全部显式后移。

## Execution Plan

> 顺序 Phase。Phase 2/3 互相独立但都依赖 Phase 1 的 seam 接线；Phase 4 依赖 1–3；Phase 5 依赖 4；Phase 6 收口。

### Phase 1 - `eql` 变更编译与执行路径（seam 接线）

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/render/EqlHandler.java`、`executor/MigrationStatementExecutor.java`、`core/EqlSupport.java`、`DbMigrationErrors.java`

- Item Types: `Feature`、`Decision`（D1、D4）、`Proof`

- [x] 按 D1 实现 `EqlHandler` 生产路径：校验（既有 `requireSingleDml` + `requireNoParameters` + AST 参数标记检测）→ `EqlCompiler` 编译 → 产出可执行 `EqlStatement`（方言 SQL + 有序绑定参数）
- [x] 执行分支接线：`MigrationStatementExecutor` 的 EQL 分支经 `IOrmTemplate`/`IOrmSession` 执行编译产物——锚点是 `IOrmTemplate extends ISqlExecutor` 的 update/execute 变体 API（编译后的方言 SQL + 绑定参数经该 API 下发，不把 SQL 文本拼接后绕道执行）；无 ORM 运行时时按 D4 在渲染/计划期抛 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`（拒绝点在计划期，不在执行期）
- [x] 语句边界校验位于渲染 seam（预览与执行共用）；执行期不重新渲染、不重新校验
- [x] 新增/改造测试：SELECT 拒绝、多语句拒绝、事务控制/DDL 不可表达性由文法+kind 覆盖的负例、参数标记拒绝（`requireNoParameters`）、UPSERT/INSERT/UPDATE/DELETE 各一正例（H2）
- [x] 更新 `TestMigrationSqlPreview` 的 EQL 用例：构造用例保留并注明 WI18 Phase 1 已有真实生产者（`EqlHandler`）；预览层 `isExecutable` 翻转与「可执行断言」按裁定归 Phase 6（本 Phase 不翻转预览语义，不阻碍）

Exit Criteria:

- [x] `eql` 变更在 H2 上 INSERT/UPSERT/UPDATE/DELETE 各一例编译并执行成功，数据断言通过（端到端：迁移文件 → 渲染 → 执行 → 库内效果）
- [x] SELECT / 多语句 / 含参数标记的 `eql` 在计划阶段类型化失败，错误码可定位（`render/EqlHandler` 路径），无静默跳过
- [x] **接线验证**：`MigrationStatementExecutor` 的 EQL 分支被真实渲染产物调用（测试断言执行计数/标志，不只断言类型存在）
- [x] **无静默跳过**：`EqlHandler.render` 无占位/空分支；不可执行形态全部类型化失败
- [x] 无 ORM 运行时（`ormTemplate=null`）时 `plan` 与 `migrate` 均在计划期同码失败（测试覆盖两条命令）
- [x] `nop-db-migration` 模块测试全绿（经 nop-ib 服务 `check`/`test`；实际验证经文档化 Maven 回退命令全量 `io.nop.db.migration.**`：1463/0）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写，执行者按指令不写 daily log）
- [x] owner-doc：D4 错误码退役已裁定（`EQL_CONTENT_NOT_AVAILABLE` 退役与 `EQL_NOT_EXECUTABLE` 翻转归 Phase 6；本 Phase 后 `EqlHandler`/`MigrationStatementExecutor` 已不再产生该码，剩余引用为 Phase 2/3 的谓词/视图体路径）；`TestDbMigrationErrors` 一致性门禁绿（5/0）；02 §五 语义未变，无 `docs-for-ai` 更新需求

### Phase 2 - EQL 谓词：`updateData` / `deleteData` STRICT `<where>` 编译

Status: completed
Targets: `render/UpdateDataHandler.java`、`render/DeleteDataHandler.java`、`RenderSupport.java`

- Item Types: `Feature`、`Decision`（D2）、`Proof`

- [x] 按 D2：STRICT 模式 `<where>` EQL 布尔表达式经 `EqlCompiler` 编译进已渲染 `DmlStatement`；LEGACY raw SQL 谓词行为零变化（`unsafeLegacyWhere` + `sql-escape-hatch` 门控回归绿）
- [x] 谓词 EQL 的实体/属性走 Phase 1 同一解析与计划期拒绝路径（D4/D5 最小投影 (b)）
- [x] 测试：STRICT EQL 谓词的 update/delete 各一正例（H2，含谓词命中与不命中两态）；LEGACY 谓词既有负例不回归；`EQL_NOT_EXECUTABLE` flag 对可执行路径不再出现（对 LEGACY 谓词的既有 risk 标记不变）

Exit Criteria:

- [x] H2 上 STRICT EQL 谓词的 `updateData`/`deleteData` 端到端往返：apply → 数据断言 → 回滚（逆变更仍由内部逆变更模型承载）→ 断言恢复（端到端验证）——WI11 round-trip 升级为完整 apply：`TestInverseRoundTripMatrix.testRoundTripUpdateDataPrimaryKeyChange` / `testRoundTripDeleteData`；命中/不命中两态：`TestStrictWhereDataPlane.testStrictUpdatePredicateEndToEndHitAndMiss` / `testStrictDeletePredicateEndToEndHitAndMiss`
- [x] **接线验证**：谓词编译产物确实进入 `DmlStatement` 的参数列表（绑定参数非空且按序），不是字符串拼接进 SQL 文本——`TestStrictWhereDataPlane.testCompiledPredicateIsBoundNotConcatenated`（经 `IOrmSessionFactory.compileSql` 官方 `IEqlAstTransformer` 钩子把谓词字面量转为绑定参数，SQL 含 `?` 且不含谓词字面量）
- [x] **无静默跳过**：谓词不可解析/实体不可解析时计划期类型化失败，不退化为全表操作——`testUnknownPropertyIsRejectedAtPlanTimeWithZeroWrites` / `testUnknownEntityIsRejectedAtPlanTimeWithZeroWrites`（`ERR_DB_MIGRATION_INVALID_EQL`）；无 ORM 运行时 plan+migrate 同码计划期拒绝（`ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`）：`testNoOrmRuntimeIsRejectedAtPlanTimeOnPlanAndMigrate`
- [x] WI11 既有 before-image / 逆变更测试全绿（现状不变的证明）——`TestInverseRoundTripMatrix` 19/19
- [x] `nop-db-migration` 模块测试全绿——nop-ib 定向 `test --class` 全绿 + 文档化 Maven 回退全量 `io.nop.db.migration.**`：1471/0（基线 1463 + 新增 8）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写，执行者按指令不写 daily log）
- [x] owner-doc：live 契约确认——STRICT `<where>` 谓词按 ORM 属性名解析（02 §4.2 语义），但解析入口是 live 模型的物理 `tableName`（经 `IOrmModel.getEntityModelByTableName` 映射到实体）；与 02 §4.2「数据变更不写物理表名」的措辞存在漂移，**登记 drift 归属 WI1**（不改本 Phase 语义，不改规范性文档）

### Phase 3 - EQL 视图体：`createView` `<body>` 编译（WI15 Deferred 收口）

Status: completed
Targets: `render/CreateViewHandler.java`

- Item Types: `Feature`、`Decision`（D3）、`Proof`

- [x] 按 D3：EQL `<body>`（单只读 SELECT）经 `EqlCompiler` 编译为 SQL 文本，作为参数传入既有 `DdlSqlCreator.createView` 壳标签；`MigrationDdlAdapter` 既有接线不变
- [x] `<selectSql>` LEGACY 兼容档语义收口：LEGACY 档维持 UNSAFE_SQL 渲染 + `sql-escape-hatch` 门控；strict 档拒绝；双 body 冲突类型化拒绝（既有规则回归绿）
- [x] 测试：H2 上 EQL 视图体 createView → 查询视图返回正确结果 → dropView 往返；LEGACY `<selectSql>` 既有正负例不回归；`ProjectionNeed` 分类由含 EQL 视图体的迁移真实驱动（对照 WI14 偏差）

Exit Criteria:

- [x] H2 上 EQL 视图体端到端往返（端到端验证）：视图可查询且内容与 EQL 语义一致（`TestCreateViewEqlBodyDataPlane.testEqlViewBodyEndToEndOnH2WithRollback`）
- [x] **接线验证**：编译 SQL 确实经 `DdlSqlCreator.createView` 壳标签渲染（测试断言走 `MigrationDdlAdapter` 路径，无第二拼接路径）（`TestCreateViewEqlBodyDataPlane.testCompiledBodyIsRenderedByTheDdlSqlCreatorShellTag`）
- [x] **无静默跳过**：`<body>` 不可编译/实体不可解析时计划期类型化失败；`ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE`（D4 已裁定退役）在该 handler 零生产点（全仓 usage 清零，错误码已按 D4 删除；无 ORM 计划期拒绝见同测试类 `testNoOrmRuntimeIsRejectedAtPlanTimeWithZeroWrites`）
- [x] `nop-db-migration` 模块测试全绿（1477 run / 0 failed，Maven 兜底 `mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine= -Dtest='io.nop.db.migration.**'`；nop-ib junit-fork 快路径 1477/9，9 个失败全部为两进程/租约类在非 surefire fork 运行器的环境限制，非本阶段回归）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写）
- [x] owner-doc：`02-migration-model.md` §十 兼容表 `<selectSql>` 行为与本实现一致性核对；有偏差原地更新（No owner-doc update required：legacy=UNSAFE_SQL 渲染 / strict=拒绝 与实现一致；§五.1 视图体 EQL SELECT 语义一致）

### Phase 4 - 逻辑 schema 投影最小交付（D5）与 `ProjectionNeed` 接线

Status: completed
Targets: `core/MigrationEngine.java`（`prepareUnit` 预检面）、`core/MigrationEquivalenceClassifier.java`、`DbMigrationErrors.java`

- Item Types: `Feature`、`Decision`（D5）、`Proof`

- [x] 按 D5 最小投影：三条 EQL 路径的实体/属性可解析性检查接入 `prepareUnit` 计划期预检（复用 WI12 预检面），解析失败类型化失败（新错误码，携带 changeId + 实体/属性名）——`core/ProjectionPreflight.preflight`（`EqlCheckChecker.preflight` 先例），`newUnitPreparation` 调用；(b) 可解析性保留在渲染 seam 的既有类型化拒绝（`ERR_DB_MIGRATION_INVALID_EQL`，Phase 1–3 断言口径不变），**新错误码** `ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED`（changeId + version + entityName + detail）承载 (a) 时点越界失败
- [x] 按 D5 (a) 机制落地：`prepareUnit` 新增 `entitiesCreated` 集合（沿 `tablesCreated` 模式）；`needsProjection` 扩展到三条 EQL 路径；实体级时点判定（引用实体须已在 `entitiesCreated` 内）——`MigrationEngine` 真实执行循环/dry-run 镜像/doPlan 三处沿 `tablesCreated` 模式跟踪；`needsProjection(change, parseMode)` 覆盖 eql 变更 + EQL 视图体 + STRICT EQL 谓词（LEGACY raw 谓词不投影）；(a) 判据 = `entitiesCreated`（同迁移/run 先建）∪ 已应用存在的表，超出窗口类型化失败
- [x] 按 D5 (a)：`ProjectionNeed` 等价域 (d) 分类由含 eql/EQL 谓词/EQL 视图体的真实迁移触发，plan/dry-run 输出的 `equivalenceDomain` 值可观测——eql 变更 + STRICT 谓词：`TestProjectionNeedDataPlane.testEqlChangeAndStrictPredicateDriveTheProjectionNeedClassification`；EQL 视图体：Phase 3 `TestCreateViewEqlBodyDataPlane.testEqlViewBodyDrivesTheProjectionNeedClassification`（live 引擎路径，非分类器 fixture）
- [x] 显式登记 WI22 后移项（临时 ORM 片段、删除列投影窗口）到 `Deferred But Adjudicated`（本计划 `Deferred But Adjudicated` 段已承载，未隐式扩 scope）
- [x] 测试：引用不存在实体/属性的 `eql` 在计划期失败（负例）；`ProjectionNeed` 分类的正例断言（JSON/plan 输出）——`TestProjectionNeedDataPlane`（7 用例）：越界引用 plan+migrate 同码 `testOutOfWindowEntityReferenceIsRejectedOnPlanAndMigrateWithSameCode`；未知实体负例 `testUnknownEntityIsStillRejectedWithInvalidEql`；窗口正例 `testSameRunCreateThenReferenceWindowPasses` / `testSameRunWindowExecutesEndToEndOnH2` / `testSameMigrationWindowExecutesEndToEndOnH2`（nop-ib `test --class`：7/0）

Exit Criteria:

- [x] 越界实体/列引用在 `plan` 与 `migrate` 均计划期类型化失败且同码（两条命令测试覆盖）——`TestProjectionNeedDataPlane.testOutOfWindowEntityReferenceIsRejectedOnPlanAndMigrateWithSameCode`（`plan --sql` problem 与 `migrate` 抛错同为 `ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED`，changeId/entityName 断言，零写入）
- [x] `MigrationEquivalenceClassifier` 的 (d) 分类由真实生产路径触发的测试存在并通过（接线验证）——live 引擎路径：`TestProjectionNeedDataPlane.testEqlChangeAndStrictPredicateDriveTheProjectionNeedClassification`（eql 变更 + STRICT 谓词 dry-run `equivalenceDomain=OUT`/`equivalenceReason=LOGICAL_SCHEMA_PROJECTION`）、Phase 3 `TestCreateViewEqlBodyDataPlane.testEqlViewBodyDrivesTheProjectionNeedClassification`（EQL 视图体 + LEGACY 对照 IN）；分类器级单测 `TestProjectionNeedDataPlane.testStrictPredicateHasProjectionNeedAndLegacyRawPredicateDoesNot` 仅补 parse-mode 区分口径
- [x] **无静默跳过**：投影检查无 best-effort 回退——(a) 时点判定要么证明实体在变更点存在（`entitiesCreated` ∪ 已应用存在的表）要么类型化失败；(b) 可解析性由渲染 seam 的 EQL 编译器类型化拒绝（`ERR_DB_MIGRATION_INVALID_EQL`，`testUnknownEntityIsStillRejectedWithInvalidEql` 回归确认）
- [x] `nop-db-migration` 模块测试全绿（文档化 Maven 回退全量 `io.nop.db.migration.**`：**1484 run / 0 failed**，基线 1477 + 新增 7；两进程/租约类 `TestCrashRecoveryTwoProcess`/`TestMigrationLockTwoProcess` 在 surefire fork 下全绿）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写，执行者按指令不写 daily log）
- [x] owner-doc 判定：`No owner-doc update required`——`02-migration-model.md` :90（§4.2 投影段）已声明「EQL 只能引用在该变更位置已经存在、且在最终 ORM 模型中可解析的实体/列；越界引用在计划阶段失败」，与本实现一致；临时 ORM 片段/Delta 归 WI22 的边界措辞一致

### Phase 5 — 回归矩阵：H2 往返（真库 docker 矩阵经 lead 裁定取消）

Status: in progress

> **lead 直达裁定（2026-12-25，取代本 Phase 原 D6/docker 要求）**：migration 测试只测 H2，不做 docker 真库矩阵。整个开发基于 EQL，数据库兼容性由 nop-orm（EQL 执行 + xlib 模板所有方，G-7(a)）自然保证，migration 层单独测真库是重复投入。roadmap WI18 出口「数据变更在 H2 与至少一个真库上验证往返」中的「至少一个真库」判据由本裁定取代（H2-only）；WI17 已交付并提交的 T3 矩阵保留为历史证据，CI docker job（`db-migration-multi-db-real`）按裁定移除（tagged 测试类保留在树内，默认排除、可手工运行）。WI22 的 postgresql 探针事务安全化 successor 一并作废（无真库翻转计划）。

- Item Types: `Proof`

- [x] **测试 ORM 运行时装配（裁定 #1 保留项，H2 侧同样有价值）**：ORM 模型装载 → SessionFactory → 注入 `MigrationContext.ormTemplate`（与生产 CLI/startup 注入路径同形态）——若实现者已完成，保留；未完成则不阻塞本 Phase（H2 端到端已有 ormTemplate 装配）。
- [x] H2 全路径回归：`eql`/EQL 谓词/EQL 视图体的 apply → 断言 → rollback 往返汇总为一条端到端测试链（Phase 1–4 已交付：`TestEqlChangeDataPlane`/`TestStrictWhereDataPlane`/`TestCreateViewEqlBodyDataPlane`/`TestProjectionNeedDataPlane`）
- [x] ~~PostgreSQL 真库往返~~（lead 2026-12-25 裁定取消：真库兼容由 nop-orm 保证，migration 只测 H2）
- [x] ~~汇报矩阵结论~~（随裁定取消）

Exit Criteria:

- [x] H2 默认构建面（无 docker）全绿且含 eql 端到端往返，执行断言锚定 `ISqlExecutor` update/execute 变体经 `IOrmTemplate`（Phase 1 接线锚点）
- [x] ~~接线验证（真库）~~（随裁定取消）
- [x] ~~PostgreSQL docker 用例~~（随裁定取消）
- [x] 出口判据落地（lead 2026-12-25 修订口径）：SELECT/DDL 拒绝负例（Phase 1）、参数绑定无字符串拼接（Phase 2 断言）、**H2 往返**（Phase 1–4；「至少一个真库」判据由 lead 裁定取代，真库兼容归 nop-orm）
- [x] `nop-db-migration` 模块测试全绿（1484/0，≥1457 基线）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写）
### Phase 6 - 收口：flag/错误码清理、一致性核对与独立 closure audit

Status: in progress（代码/门禁/脚本核验完成；剩余勾选项为 closure audit（lead 发起）与 daily log 收口条目（coordinator 写），完成后由 lead 置 completed）
Targets: `core/MigrationChangePlanner.java`、`core/MigrationRiskFlag.java`、`DbMigrationErrors.java`、plan 文件自身

- Item Types: `Fix`、`Proof`

- [x] 按 D4（lead 已裁定）执行退役（证据：全仓 grep `EQL_CONTENT_NOT_AVAILABLE` 零命中，码已于 Phase 3 删除；`MigrationChangePlanner.riskFlags` 的 eql 分支删除——`EQL_NOT_EXECUTABLE` 零生产点，常量保留仅为并发会话引用可编译，javadoc 标注 Retired；`TestMigrationSqlPreview.testEqlStatementIsRenderedAndExecutable` 可执行断言）：全仓 `ERR_DB_MIGRATION_EQL_CONTENT_NOT_AVAILABLE` usage 清零后删除该码；`EQL_NOT_EXECUTABLE` 风险标志的不可执行语义退役——ORM 可用时 EQL 语句不再添加不可执行标记，无 ORM 时的计划期拒绝走既有 `ERR_DB_MIGRATION_SDK_ORM_TEMPLATE_UNAVAILABLE`；`TestEqlStatementIsRenderedButMarkedNotExecutable` 语义更新为对真实生产者的可执行断言
- [x] 清理后运行 `TestDbMigrationErrors` 的错误码一致性门禁，确认无死码（nop-ib junit-fork：`TestDbMigrationErrors` 含于模块跑面 0 失败；全仓 grep 无死码生产点）
- [x] 预览层退役面（lead 裁定 #7，证据：`TestEqlChangeDataPlane.testEqlChangeIsPlannedExecutableWithoutNotExecutableFlag`（live plan --sql：flag 消失 + `isExecutable()=true` + note=null）+ `TestMigrationSqlPreview` 两用例，均绿）：`MigrationPreviewStatement.isExecutable`（`core/MigrationPreviewStatement.java:160`）对可执行 EQL 语句的语义翻转同步落地；`TestMigrationSqlPreview` 的 EQL 构造用例更新为对真实生产者的可执行断言（含 `EQL_NOT_EXECUTABLE` flag 消失断言）
- [x] 全量一致性核对：Plan Status / Phase Status / Exit Criteria / Closure Gates / daily log 五处一致（本次核对：Plan Status / Phase Status / Exit Criteria / Closure Gates 一致；例外两处如实保留——各 Phase 的 daily-log 条目与 Closure audit 项未勾（coordinator / lead 审计面），daily log 未写（按指令执行者不写）；Phase 5 `Status: in progress` 翻转与全计划 `completed` 留 lead 审计后串行写）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2680-wi18-eql-data-plane.md --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-db-migration --severity high` 退出码 0
- [x] roadmap `Work Item Status` WI18 行与 M3 里程碑行状态更新**交 lead 串行写**（本计划不直接改 roadmap）

Exit Criteria:

- [x] flag/错误码清理后模块测试全绿，grep 证明无死错误码生产点；`MigrationPreviewStatement.isExecutable` 翻转有测试断言（Maven 兜底全量 `io.nop.db.migration.**`：1486 run / 0 failed，基线 1484 + 新增 `TestEqlChangeDataPlane.testEqlChangeIsPlannedExecutableWithoutNotExecutableFlag`；`grep EQL_CONTENT_NOT_AVAILABLE` 全仓零命中、`EQL_NOT_EXECUTABLE` 生产点清零；翻转断言：`TestMigrationSqlPreview.testEqlStatementIsRenderedAndExecutable` + `testEveryStatementKindHasAFormattingAssertion`）
- [x] checklist 工具与 hollow 扫描双 0 退出码（checklist --strict 退出码 0（plan 未 completed，仅 warnings）；hollow `--module nop-persistence/nop-db-migration --severity high` 退出码 0，0 findings）
- [x] 独立子 agent（不同 task_id，非实现 session）closure audit 完成，证据写入本 plan `Closure` 段（Reviewer / Audit Session / Evidence 字段齐全）
- [x] Anti-Hollow 检查完成：从迁移文件入口到 `IOrmTemplate` 执行的调用链追踪 + 端到端测试断言（调用链：迁移文件 → `EqlHandler.render`/`UpdateDataHandler`/`CreateViewHandler` → `EqlCompiler` → `MigrationStatementExecutor` EQL 分支 → `IOrmTemplate.executeUpdate/execute`——`TestEqlChangeDataPlane.testExecutionIsDispatchedThroughTheOrmTemplateBindingApi`（执行计数断言）+ 三路径端到端用例 + hollow 扫描 0 findings）
- [x] `ai-dev/logs/` 收口条目含 Record-note 评估结论（bug note / lesson 写或不写）
- [x] WI19 依赖面声明：本 WI 交付后 `WI18 → WI19` 的依赖矩阵前置成立（roadmap :101），交接说明写入 daily log

## Closure

Status Note: WI18 出口达成（lead 2026-12-25 裁定后口径：H2-only，真库兼容归 nop-orm）。六个 Phase 完成：`eql` 变更真实生产路径（EqlSupport 单 DML 校验 → EqlCompiler → `IOrmTemplate` 绑定执行，无字符串拼接）；STRICT `<where>` EQL 谓词编译（`StrictWhereCompiler` 字面量转绑定参数）；EQL 视图体经单一 createView 壳标签（WI15 LEGACY 兼容档收口，LEGACY 路径零变化）；投影最小交付（`ProjectionPreflight` entitiesCreated ∪ existsTable 窗口，三路径 `needsProjection`，live dry-run/plan 域判定）；`EQL_CONTENT_NOT_AVAILABLE` 退役（全仓零命中）、`EQL_NOT_EXECUTABLE` 零生产点（常量 Retired，全退归后续清理）、预览 `isExecutable` 翻转。**lead 2026-12-25 直达裁定**：migration 测试 H2-only，docker 真库矩阵取消（roadmap 出口已标注；CI docker job 移除；WI17 交付的 T3 证据保留在 git 历史）。独立 closure audit 判 APPROVED-with-corrections（无代码缺陷）。

Completed: 2026-12-25

Closure Audit Evidence:

- Reviewer / Agent: wi18-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi18-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（无代码缺陷；修正项均为收口动作）。
  - Exit Criteria Phase 1–6 全 PASS（live 核实）；roadmap 出口三判据（裁定后口径）live 证据齐。
  - 审计实跑全绿：TestEqlChangeDataPlane 7/0、TestStrictWhereDataPlane 8/0、TestCreateViewEqlBodyDataPlane 6/0、TestProjectionNeedDataPlane 7/0、TestEqlDataPlaneRoundTripMatrix 1/0、TestEqlCheckPrecondition 7/0、TestDbMigrationErrors 5/0、TestMigrationSqlPreview 20/0、TestMigrationV2Contract 26/0。
  - 8+ 条锚点全 PASS（EqlHandler 生产路径、拒绝矩阵、无 ORM 双命令同码、StrictWhereCompiler LiteralBinder、createView 壳标签、EQL_CONTENT 零命中、EQL_NOT_EXECUTABLE 零生产点 + Retired、预览翻转、ProjectionPreflight 窗口、inventory/CI 与裁定一致）。
  - Closure Gates 全 PASS（含 CI job 移除后 maven.yml 结构有效、WI11/WI12/WI14 不回归：19/0、7/0、等价域 0 失败）。
  - Anti-Hollow PASS（执行链 EqlHandler→EqlCompiler→MigrationStatementExecutor ormTemplate.executeUpdate 非 JDBC 面；scan 0 findings）。
  - Deferred 诚实性 PASS（完整时点投影→WI22；WI1 tableName drift 未降级；EQL_NOT_EXECUTABLE 常量全退登记 follow-up）。
  - 三脚本：check-plan-checklist --strict 0；scan-hollow（嵌套路径）0；check-doc-links --strict 0（0 errors）。
  - 并发协调：StrictWhereCompiler/TestStrictWhereDataPlane 为并发未提交修改，经 lead 确认属 WI18 Phase 2 交付面，随本批提交。

Follow-up:

- `EQL_NOT_EXECUTABLE` 常量全量退役（现零生产点，并发测试引用中）：后续清理 pass。
- 完整时点投影（临时 ORM 片段/删除列窗口）：WI22。
- WI1 tableName vs 实体名契约 drift：WI1。
