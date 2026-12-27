# 2686 — `generate --from-db`：存量库反向基线接管（nop-db-migration 后继计划）

> Plan Status: completed
> 载体：`nop-runner/nop-cli-core`（CLI）+ `nop-persistence/nop-db-migration` + 消费 `nop-persistence/nop-dbtool/nop-dbtool-core` 既有 `JdbcMetaDiscovery`。独立后继计划（v2 路线图已全局收口）。

## Purpose

为 `generate` 增加 `--from-db` 源：经平台既有 `JdbcMetaDiscovery` 反向发现把**存量库**直接发现为 ORM 模型作为旧模型，实现"存量库接管"——无需手写基线，模型演进后 generate 出接管迁移。同时以 WI19 漂移闭环验证接管正确性。

## Current Baseline（lead 2026-12-27 实测）

1. `CliDbMigrationGenerateCommand`：`--from-orm/--to-orm` 均 required（:69-75），`loadOrmModel(fromOrm, "--from-orm")`（:123）。
2. **`JdbcMetaDiscovery`（nop-dbtool-core `discovery/jdbc/`，既有机制，非本计划新建）**：`forDataSource`/`forConnection` + 流式开关（`ignoreUnknownType/includeRelations/includeIndexes/includeUniqueKeys/basePackageName/commentAsDisplayName`）；`discover(catalog, schemaPattern, tablePattern)` → **`DataBaseMeta`（内含 `OrmModel`）**；内置 ORM XML 序列化（:182 `dslModelToXNode`）。`basePackageName` 即衍生命名规则、`commentAsDisplayName` 即 comment→显示名——WI11"逻辑名不可恢复"边界的平台内建处理。
3. `OrmDbDiffer.genDiffDdl(DataBaseMeta oldDbMeta, OrmModel newOrmModel)`（:98）——发现输出与 diff 直接兼容。
4. WI19 漂移闭环可复用：`TestWi19DriftClosedLoop` + `H2SchemaProjector`（information_schema 独立回读）+ aspect-filter 限域比较 + 独立性口径；`H2InformationSchemaMetaProvider` 两处（cli-core 测试面 + db-migration drift 测试面）。
5. 计数口径（**audit 修正后的 like-for-like**）：plain surefire per-class XML 聚合，本地 like-for-like 基线=**1564/0/142 类**（2685 audit 清空 reports 实测；1609 序列曾含 docker 门控类陈旧 XML 残留 45 tests，不得作为本地门禁）；本计划新增计数另列。
6. 已知归因（不吸收）：cli-core TestCliJqCommand 2 + datasource 环境失败；doc-redundancy ratchet repo-wide 红（并发文档面）。

## Goals

1. `generate --from-db`：以 JDBC 连接配置为旧模型源（内部 `JdbcMetaDiscovery.discover` → `DataBaseMeta.getOrmModel()`），与 `--from-orm` 互斥（二者取一），`--to-orm` 照旧 required。
2. 接管往返验证：存量 H2 库 → `--from-db` 反向基线 → 模型演进 generate → migrate → 漂移闭环限域零差异（复用 WI19 机制）。
3. 可恢复方面声明：discovered 模型的方面覆盖清单（表/列/类型/nullable/索引/唯一键按 `include*` 开关）显式登记；衍生命名规则（basePackageName/commentAsDisplayName）文档化。

## Non-Goals

- 不做行级数据 diff（Liquibase Pro 面）；不做 DB→DB 双活库 diff（只做 库→模型 基线）。
- 不改 `JdbcMetaDiscovery` 本体（nop-dbtool 既有机制，零改动消费——条件式 Protected 不触发）。
- 不动 `--baseline-version` Deferred（反向基线为其提供了更优解，Deferred 条目改指本计划——收口时 lead 更新 2681 Deferred 指向）。

## Scope

Targets：`CliDbMigrationGenerateCommand`（新选项+互斥校验+发现接线，**DataBaseMeta→OrmModel 消费优先落 CLI 侧**——`TestZeroBareJdbcSourceScan` 门禁 FORBIDDEN_TYPE_NAME 含 `DataSource`，helper 若落 db-migration 不得出现 java.sql/DataSource 标识符）、测试（CLI 面接管往返 + drift 闭环复用，**往返用例避开视图**（2681 已知偏差：OrmModel 不携带视图清单）或登记超界）、owner doc/design 04 §8.2 generate 语法补记、analysis（方面覆盖清单）。

## 平台复用表引用

| 复用行 | 本计划用法 |
|--------|-----------|
| `JdbcMetaDiscovery`（dbtool 既有） | 反向发现唯一通道，零改动消费 |
| WI19 generate 管线 + D1-D9 裁定 | `--from-db` 只替换"旧模型来源"，其余管线零变化 |
| WI19 漂移闭环（H2SchemaProjector + aspect-filter + 独立性口径） | 接管往返的验证器直接复用 |
| WI22 `CatalogProbeFallback`/`H2InformationSchemaMetaProvider` | 方面覆盖清单的事实参照 |

## Decisions

- **D1（评审修订）**：连接配置走 **config 变量形态**而非 argv——migrate 家族先例=CLI 不长第二套连接配置解析（`DbMigrationOptions.java:22-23`："the factory builds the context"）；`--from-db` 指向 config 引用（复用既有 datasource 配置键），argv 仅允许无敏感值的 H2 URL；**密码不得作为 CLI option**（shell history/`ps` 泄漏面，哨兵项补此条）。真库连接不做（H2-only 纪律）；真库接管由使用方以同参数执行，文档注明。
- **D2（评审修订）**：初版开关 `includeRelations(false)/includeIndexes(true)/**includeUniqueKeys(false)**/ignoreUnknownType(false)`——**includeUniqueKeys 缺省 false**：发现侧 uniqueKeys 来自 H2 唯一索引派生名（`uniqueConstraintByIndexName` 剥 `_INDEX_$` 后缀，JdbcMetaDiscovery:653-663），与目标模型作者命名不可对齐 → uniqueKey 集合必判 unsupported（DefaultSchemaDiffProvider:470-495 + generate 缺省 fail ⇒ 往返必红）；且同一唯一索引同时进 indexes/uniqueKeys 两集造成 createIndex churn。漂移环 aspects 本就排除 uniqueKeys（TestWi19DriftClosedLoop:266），口径一致。方面覆盖清单登记 uniqueKey=not-available；**P1 实测若证明名字可对齐再开并记录**。同批修：**VIEW 排除**（discovery `getTables` 收 TABLE+VIEW，:265-287——视图混入会使 createView 走 EQL 体不可自动判定，2681 已知偏差；tablePattern/类型过滤排除 VIEW 或登记超界）；**PK 缺失强制首列为主键**（:412-414 静默改语义）登记方面清单。
- **D3（理由按评审证据改写）**：衍生命名对 diff **无害**（`OrmModelDiffer.java:50-53` entitySelection 以 tableName 为 keyProp，basePackageName/className 只影响展示）——故 basePackageName/commentAsDisplayName 的作用是**纯文档性/可读性**（发现模型的可读命名），仍写明"反向基线是物理投影，逻辑命名需作者后续精修"。另登记：PK 缺失时 discovery 强制首列为主键（:412-414）——接管语义静默点，方面清单与文档显式披露。
- **D4**：接管往返验证复用 WI19 漂移闭环：发现的基线模型 + 演进目标模型 → generate → migrate（H2）→ `H2SchemaProjector` 回读 → aspect-filter 限域零差异（独立性口径不变）。
- **D5**：`--from-orm` 与 `--from-db` 互斥类型化校验（usage/exit 2 口径）；`--to-orm` 仍 required。

## Execution Plan

### Phase 1 - 事实复核与方面覆盖清单

Status: completed

- Item Types: `Fact-check`

- [x] 发现保真度实测：构造含表/列/类型/nullable/索引/注释的 H2 库 → `JdbcMetaDiscovery.discover` → 检查产出 OrmModel 方面覆盖（对照 D2 开关），方面覆盖清单（含恢复不到的方面）；**钉死 H2 catalog/schemaPattern 取值**（预期 `discover(null, "PUBLIC", null)`——JDBC 语义下 schemaPattern=null 会把 INFORMATION_SCHEMA 系统表卷进来，:265-266；实测确认并写入 D2/owner doc）；**空库判定按 PUBLIC schema 表数为 0**；**索引名大小写往返**（大写 DDL 建表 + 小写 orm 模型，投影侧 toLowerCase 先例 H2SchemaProjector:149）显式入实测

  证据（2026-12-28）：`nop-persistence/nop-dbtool/nop-dbtool-core/src/test/java/io/nop/dbtool/core/discovery/jdbc/TestW2686DiscoveryAspectCoverage.java`（run=2 failed=0；复跑 `~/nop-ib/bin/ib-run test --class nop-dbtool-core:io.nop.dbtool.core.discovery.jdbc.TestW2686DiscoveryAspectCoverage --json`）；完整实测记录 `_tmp/w2686-aspect-coverage.txt`；清单见 analysis §1-§2。要点：schemaPattern null→39 表（系统表污染实测成立）/PUBLIC→4/其他→0（空库口径=PUBLIC 表数 0）；VIEW 混入实测成立（tableView=true，PUBLIC 钉死不可排除）；PK 缺失静默首列 PK 实测成立；`ID`→属性名 `id_`（保留字映射）；`dbPkName` 恒 null；`DECIMAL` 触发 data-type-not-supported（H2 dialect 只收 NUMERIC）；引号小写 DDL 的索引不可恢复（LOW_TAB 有列无索引）；unique 索引在 includeUniqueKeys=false 下仍进 indexes（unique=true）。
- [x] CLI 配置习惯复核（D1 入口形态定案）；`generate` 管线接旧模型来源的改动点清单（file:line）

  CLI 改动点清单（定案于 `ai-dev/analysis/2026-12/2026-12-27-2686-from-db-discovery-aspect-coverage.md` §5-§6）：
  1. `CliDbMigrationGenerateCommand.java:69-71` — `--from-orm` 去 required；新增 `--from-db`（config/IoC 引用形态，复用既有 datasource 配置键）与 `--from-db-url`（仅无敏感值 H2 URL；密码禁止入 argv）
  2. `CliDbMigrationGenerateCommand.java:123` — `generate()` 旧模型来源分支：discovery 接线（D2 开关 + `discover(null,"PUBLIC",null)` + 空库类型化报错）
  3. `CliDbMigrationGenerateCommand.java:91-94` + `DbMigrationErrors.java:1108` — `--from-orm`+`--from-db` 互斥类型化校验（usage/exit 2，D5）
  4. `CliDbMigrationGenerateCommand.java:36-38,49` — javadoc "never connects" 契约修订（Phase 3，lead 确认后）
  5. `nop-runner/nop-cli-core/pom.xml:98` — dbtool-core 依赖已存在，零新依赖
  6. 测试面：CLI 接管往返 + 互斥/空库负例（Phase 2 item）
- [x] analysis 报告建篇（方面覆盖清单 + 决策记录）→ `ai-dev/analysis/2026-12/2026-12-27-2686-from-db-discovery-aspect-coverage.md`

Exit Criteria:

- [x] 方面覆盖清单在 analysis（逐方面 available/not-available）→ `ai-dev/analysis/2026-12/2026-12-27-2686-from-db-discovery-aspect-coverage.md` §2
- [x] CLI 改动点清单在 plan（Phase 1 item 2 内嵌 6 条 file:line 清单）
- [x] 三脚本退出码（check-doc-links --strict/check-plan-checklist --strict/scan-hollow 嵌套路径）
  - `node ai-dev/tools/check-doc-links.mjs --strict` → 首跑 exit 0（Phase 1 初版面）；终跑 **exit 1（15 errors）——全部位于并发会话文件**（`ai-dev/backlog/eql-cross-db-compat-roadmap.md`×10、`nop-rg-roadmap.md`、`docs-for-ai/02-core-guides/testing.md` 等），本计划两文件（analysis 新篇 + plan）贡献 0 error。已知偏差口径：doc-redundancy/doc-links repo-wide 红属并发文档面（见 Current Baseline 6）
  - `node ai-dev/tools/check-plan-checklist.mjs --strict ai-dev/plans/2686-generate-from-db-reverse-baseline.md` → exit 0（Failed: 0）
  - `node ai-dev/tools/scan-hollow-implementations.mjs nop-persistence/nop-dbtool nop-runner/nop-cli-core` → exit 0（Critical 0 / High 0；Medium 32 为需人工判断的 informational 项，含 JdbcMetaDiscovery:583/635 既有 continue 跳过——非本计划引入）

### Phase 2 - `--from-db` 集成与接管往返

Status: completed

- Item Types: `Code` + `Proof`

- [x] CLI：`--from-db-url`（等 D1 定案形态）+ `--from-orm` 互斥校验（D5）+ discovery 接线（`DataBaseMeta.getOrmModel()` → 旧模型）

  证据（2026-12-28）：`CliDbMigrationGenerateCommand`——`--from-orm` 去 required、新增 `--from-db-url`（picocli `@Spec` + `ParameterException` → usage exit 2，D5 互斥 + 单源必给）、`discoverFromDb()`（H2-only URL 校验 → `JdbcMetaDiscovery.forConnection` D2 开关 `includeRelations(false)/includeIndexes(true)/includeUniqueKeys(false)` + `discover(null,"PUBLIC",null)` → post-discovery VIEW 过滤（`tableView=true` 剔除，dbtool 零改动）→ 空库类型化报错 `schema-diff-input-invalid`；错误与输出面不带 URL）。dbtool/db-migration main 零改动。
- [x] 接管往返测试：存量 H2 库（seed）→ 反向基线 → 目标模型演进 generate（产物 strict xdef 回读）→ migrate → WI19 漂移闭环限域零差异

  证据：`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliDbMigrationFromDbTakeover#testTakeoverRoundTripGenerateMigrateDriftIsZeroWithinScope`（6/6 绿，`~/nop-ib/bin/ib-run test --class nop-cli-core:io.nop.cli.commands.TestCliDbMigrationFromDbTakeover --json` → PASS tests=6 failures=0）。链路：seed DDL（大写未引号/无 ID/AMOUNT NUMERIC(18,2)+IDX 索引+VIEW 混入）→ `--from-db-url` 反向基线 → 目标模型演进（addColumn EMAIL + createTable T_NEW）→ generate（strict xdef 回读断言于命令内 + 测试复解析）→ 引擎 migrate（`--allow-existing` 接管语义，in-memory WI19 journey 形态）→ `TakeoverSchemaProjector`（information_schema 独立投影，含 ledger/系统索引排除与 NUMERIC→DECIMAL 词表归一）→ aspect-filter（tables/columns/nullability/indexes）re-diff 零差异 + stdSqlType 显式断言。登记：发现面 H2 NUMERIC→DECIMAL（`DataBaseMeta` std 映射）与 write 面 allowedTypes=DECIMAL 一致；read 面（H2InformationSchemaMetaProvider cli 副本）补 CHARACTER VARYING→VARCHAR 归一（与 db-migration drift 面副本对齐）。
- [x] 负例：`--from-orm` + `--from-db` 同给 → 类型化拒绝；发现库为空库 → 类型化报错（无表可接管）

  证据：`#testFromOrmAndFromDbUrlAreMutuallyExclusiveWithUsageExit`（exit=USAGE 2，SPI 零触达，无产物）；`#testEmptyDatabaseFailsTypedWithoutArtifact`（空 PUBLIC schema → "no baseline to take over" 类型化 exit 1）；`#testViewOnlyDatabaseIsFilteredToAnEmptyBaseline`（仅 VIEW 的库被过滤为空基线 → 同类型化报错——VIEW 排除负证）；`#testNonH2UrlIsTypedRejected`（D1 H2-only URL 纪律）。
- [x] 哨兵：接管路径敏感值面核验（连接串不入日志/JSON——WI20 纪律）

  证据：`#testConnectionUrlNeverLeaksIntoOutputOrJson`（--json 成功路径：stdout/stderr/结果 JSON 文档均不含 `jdbc:h2` 连接串）；互斥负例同断言 usage 错误面无 URL；`discoverFromDb` 错误 detail 与选项 description 均不含 URL。

Exit Criteria:

- [x] 接管往返全链绿（独立闭环复用证据=测试名）→ `TestCliDbMigrationFromDbTakeover#testTakeoverRoundTripGenerateMigrateDriftIsZeroWithinScope`（`TestCliDbMigrationFromDbTakeover` 6/6 绿；information_schema 独立投影 + WI19 aspect-filter tables/columns/nullability/indexes 限域零差异 + stdSqlType 显式断言；migrate 走 `--allow-existing` 接管语义）
- [x] 互斥/空库负例绿 → `#testFromOrmAndFromDbUrlAreMutuallyExclusiveWithUsageExit`（exit 2 + SPI 零触达）、`#testEmptyDatabaseFailsTypedWithoutArtifact`、`#testViewOnlyDatabaseIsFilteredToAnEmptyBaseline`、`#testNonH2UrlIsTypedRejected`、哨兵 `#testConnectionUrlNeverLeaksIntoOutputOrJson`
- [x] plain 全模块 XML 聚合 **≥1564/142 类口径**且 0 失败（新增 harness 计数另列；不含 docker 门控类——本地不可跑）→ 实测 `~/nop-ib/bin/ib-run test -pl :nop-db-migration --json` exit=0，surefire `TEST-*.xml` 聚合 **1569/0 fail/0 err/143 类**（≥1564/142 like-for-like 达标；143 类含并发面新增类）。nop-cli-core：`ib-run test -pl :nop-cli-core` 216 run / 36 fail——**db-migration 家族 12 类全绿**（含新增 FromDbTakeover 6 测试）；36 fail 全部为 `nop.datasource.driver-class-name` 空 config 的 datasource 环境失败（TestCliCallTools/Find/Jq/Lint/Refactor/Rg/ExitCodeExceptionMapper），属 Current Baseline 6 已知归因不吸收；nop-ib junit-fork 不写 surefire `TEST-*.xml`，cli-core 计数取 fork 汇总（`_tmp/w2686-reg-cli.log` / job-my5rq51i-54）。新增 harness 计数：6 tests/1 类（TestCliDbMigrationFromDbTakeover）

### Phase 3 - 文档与收口

Status: completed

- Item Types: `Doc` + `Proof`

- [x] owner doc：generate 语法补 `--from-db` + 存量库接管节（含衍生命名与方面覆盖说明）；**`CliDbMigrationGenerateCommand.java:36-38` javadoc "never connects to a database" 契约同任务修订**（design 04 §8.2「不连库」表述一并列 lead 确认后修订——G5 锚点会命中旧表述）

  证据（2026-12-28）：`docs-for-ai/03-modules/nop-db-migration.md`——「命令面速查」补 generate 语法行（指向 design 04 §8.2 为权威）+ 新增「存量库接管（generate --from-db-url）」节（H2-only/PUBLIC 钉死/VIEW 过滤/uniqueKeys 不采集/衍生命名纯展示性/NUMERIC→DECIMAL 与无 PK 首列置 PK 静默点/`--allow-existing` 注意事项；ai-dev analysis 按仓库惯例纯文本指引不建链——首版路径内联码触发 doc-links BOUNDARY 1 error，已改为不建链指引）。javadoc 契约修订：`CliDbMigrationGenerateCommand.java:50-66`——「never connects to a database」改为「baseline 来自 `--from-orm` 或 `--from-db-url`（接管反现，仅此一处连接）」，`@Command` description 同步去「no database access」；ib-run check exit 0。
- [x] design 04 §8.2 generate 语法补记（lead 或 executor 按既往分工——design 修订项报 lead 确认后执行）

  lead 已完成（`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` :348 语法行 + :354 反向基线语义段，2026-12-28 修订标记）；本任务核对与实现一致。
- [x] 2681 Deferred `--baseline-version`/基线快照条目指向更新（lead 动作）

  lead 已完成（`ai-dev/plans/2681-wi19-model-driven-loop.md` :273 Deferred 条目改指本计划）；核对一致。
- [x] 全量回归（nop-db-migration plain + nop-cli-core db-migration 家族）+ 三脚本

  证据（2026-12-28）：nop-db-migration plain：`~/nop-ib/bin/ib-run test -pl :nop-db-migration --json` exit 0（cache GREEN，run=1564 failed=0 errors=0，fingerprint 与上次 GREEN 全量一致）；surefire `TEST-*.xml` 聚合 **1569/0 fail/0 err/143 类**（≥1564/142 like-for-like；143 类含并发面新增类；本计划改动仅 javadoc/doc 面不新增测试）。nop-cli-core db-migration 家族：ib-run check 触发 junit-fork 14 类 **120 run / 0 failed / 0 errors 全绿**（含 TestCliDbMigrationFromDbTakeover 6 用例；log job-my5rq51i-55）。nop-xdefs：Phase 3 仅动 owner doc + CLI javadoc，零 xdefs 触点，不适用。三脚本见 Exit Criteria。
- [x] Closure 段骨架就位（独立 closure audit 由 lead 发起，不同 task_id）

Exit Criteria:

- [x] owner doc/design 补记与实现一致（锚点抽查）
- [x] 三面回归数字记录；三脚本退出码 0
- [x] 独立 closure audit APPROVED 后 Closure 段回填

## Closure

Status Note: 2686 出口达成。三个 Phase 完成：方面覆盖清单（analysis 新篇，逐方面 available/not-available + 排除项与理由，与 `TestW2686DiscoveryAspectCoverage` 断言逐项对上）；`generate --from-db-url` 集成（discovery 接线 + PUBLIC 钉死 + post-discovery VIEW 过滤 + 空库类型化报错 + `--from-orm` 互斥 usage 2 + dbtool 零改动）；接管往返全链绿（seed → 反向基线 → 模型演进 generate（strict xdef 回读）→ `--allow-existing` migrate → 独立投影 → aspect-filter 限域零差异）。独立 closure audit 判 **APPROVED（无条件）**——12 锚点全 PASS、接管全链 auditor 实跑绿、Anti-Hollow PASS、契约面（design 04 §8.2 修订/2681 指向/owner doc 锚点）全 PASS。

Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: w2686-closure-auditor（独立子 agent，全新会话，未参与设计对话/评审/执行）
- Audit Session: subagent `w2686-closure-auditor`
- Evidence:
  - 裁决 APPROVED（无条件；2 条非阻塞收口笔记已随本段登记）。
  - Exit Criteria P1-P3 与 G1-G7 全 PASS；接管往返全链 auditor surefire 实跑 6/0/0（含互斥 exit 2、空库、VIEW-only 库、非 H2 URL 四负例 + 哨兵）。
  - 9 条锚点全 PASS（互斥+单源、PUBLIC 钉死、D2 开关、VIEW 过滤 dbtool 零改动、空库类型化、全链、哨兵、`TestZeroBareJdbcSourceScan` 零触碰、dbtool git 面空）。
  - 契约面 PASS（design 04 :348/:354 与实现/picocli 一致；2681 :273 指向更新；owner doc 4 锚点全中；javadoc "never connects" 契约已修订）。
  - 方面覆盖清单 vs live：PASS（analysis 与 TestW2686DiscoveryAspectCoverage 2/0/0 逐项对上——null→39/PUBLIC→4/other→0、VIEW 混入、PK 静默首列、unique 索引仍进 indexes、DECIMAL 硬错、id_ 保留字映射）。
  - Anti-Hollow PASS（discoverFromDb 真逻辑；VIEW 过滤非 no-op=VIEW-only 库→空基线负例实证）。
  - 并发面归因不吸收：doc-links --strict exit 1 的 15 errors 全在并发会话文件（本计划文件 0 error，audit JSON 逐条核实）；TestMigrationLockRenewal 重写已由并发会话落库（1f627ef2ed）；nop-ai/flux-test/vfs-index 等并发面与本计划零交集。

Follow-up:

- `--from-db` 现为单形态 `--from-db-url`（H2 URL，无敏感值）；config 引用键形态未实现（D1 实质约束——密码不入 argv/H2-only——已满足），如需真库接管入口再立 plan。
- analysis 方面覆盖清单保持 open 时效性文档；discovery 能力演化时回写（reconcile-on-touch）。
