# 2679 WI17 多库验证：渲染金样 + 能力一致性 + docker 真库矩阵 + CI

> Plan Status: completed
> Last Reviewed: 2026-12-25
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md` WI17（:329-335）、Gate G-9（:74）、平台复用表（:366-382）；`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.3、§7、§八；`ai-dev/design/nop-db-migration/00-vision.md`（多库目标 S2、收敛路径 §五.3）
> Related: WI15 = plan 2677（done，xlib 全结构变更渲染）；WI16 = plan 2678（done，能力位显式取值）；WI18（EQL 数据面，本矩阵不含）；WI22（加固收口）

## Purpose

把 roadmap WI17 的三层多库验证（T1 渲染金样 / T2 能力一致性 / T3 docker 真库矩阵）与 T4 CI job 落地，使「同一组迁移在全可加载方言上渲染出正确 DDL 或类型化不支持、能力位取值有一致性门禁、真库矩阵全绿、未实测方言显式标注」成为仓库可观测的事实，并把 G-9 的能力位翻转纪律（true 只在 T3 双路径 + 零残留证据后取得）执行为可运行判据。

## Current Baseline

> 本节事实已于 2026-12-25 在本 worktree 复验（file:line 见各条）；复验命令与结果记录于对应 daily log。

1. **WI15 已交付**：迁移侧 11 种结构变更（createTable/dropTable/renameTable/addColumn/dropColumn/alterColumn/renameColumn/createIndex/dropIndex/createView/dropView）全部经 `DdlSqlCreator` 新入口走 xlib 渲染（plan 2677 Exit 记录）。模板事实源：`nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/` 下 `ddl.xlib` + 9 个方言覆盖（`ddl_{duckdb,h2,h2gis,mariadb,mssql,mysql,mysql5.7,oracle,postgresql}.xlib`）；继承拓扑 mysql5.7→mysql→base、h2gis→h2→base、duckdb/mariadb/mssql/oracle/postgresql→base。`TestDdlSqlCreator` 位于 `nop-persistence/nop-orm/src/test/java/io/nop/orm/ddl/TestDdlSqlCreator.java`（H2 实测 + 金样）。
2. **WI16 已交付**：`alterColumnRequiresFullDefinition` 能力位在 `dialect.xdef` `<features>` 声明（缺省 false），14 个生产方言文件显式取值，mysql5.7 经 `x:extends` 继承 mysql=true，`default.dialect.xml:17` 基线显式 false，`geo-support`/`window-expr-support` mixin 不声明；db2/dm/es/tdengine 取 false 标 `[未实测，保守缺省]`（`db2.dialect.xml:23-25`、`dm.dialect.xml:66-69`、`es.dialect.xml:15-18` 等，翻转归本 WI）。RenameColumn xlib 六方言覆盖 + mysql5.7 显式类型化不支持（`ddl_mysql5.7.xlib`）。A-DIALECT DEBT 桶清零（plan 2678 Closure）。
3. **T2 现状是单能力位子集**：`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/TestDialectCapabilityConsistency.java` 只枚举 `alterColumnRequiresFullDefinition`（15 生产方言 + default 基线矩阵，类注释明示「T2 子集」）；nop-dao 侧 `TestDialectAlterColumnFullDefinitionCapability` 在 XML 原文层锁显式取值与 null→false 缺省。尚无「渲染器消费的每个能力位 ∈ 方言模型显式取值」的全量矩阵。
4. **T1 现状**：H2 已实测（WI15/WI16），其余方言的模板是基础通用形态或类型化不支持，标 `[未实测]`（设计 03 §4.3 :101-110）。无全变更 × 全方言渲染金样。
5. **能力位测试双路径先例**：`nop-persistence/nop-db-migration/.../core/TestMigrationDdlTransactionMatrix.java` 已在 H2 上覆盖 true/false 两路径（显式能力位覆盖 + DML/DDL），类注释声明「without assumeTrue、无生产方言为 true」。nop-dao 有 `TestH2DdlTransactionProbe`（H2 DDL 隐式提交证据）与 `TestDialectDdlTransactionCapability`（显式取值原文层锁定）。
6. **测试卫生门禁是硬约束**：`nop-persistence/nop-db-migration/.../core/TestTestSourceHygiene.java:66-76` 禁止 db-migration 测试源码中出现 `assumeTrue`/`@Disabled`/`@EnabledIf*`/`@DisabledIf*`/`@RetryingTest` 等，且 :40-44 禁止 `@Test` 体内环境条件化 `return;`（静默跳过）。因此 nop-dao 的 `@EnabledIfSystemProperty(named="nop.test.docker.enabled")` 惯例（`TestMySQLDialect.java:18`、`TestSQLServerDialect.java:16`）**不能直接照搬**进 db-migration 测试源码——门控方式必须显式裁定（见 D4）。
7. **docker 先例**：nop-dao 用 testcontainers `jdbc:tc:`（`TestSQLServerDialect.java:28` sqlserver:2022-latest、`TestOracleDialect.java:23` oracle 镜像）+ `-Dnop.test.docker.enabled=true`；`docs-for-ai/02-core-guides/model-first-development.md:780` 记录了 `-Dnop.test.docker.enabled=true` 门控先例（`TestLettuceHashTtlAtomic`）。本机 docker CLI 可用（Docker version 29.1.5，lead 核实）；镜像是否已拉取属执行期风险（见 Risks）。
8. **CI 现状**：`.github/workflows/maven.yml` 现有 4 个 job（`runs-on: ubuntu-latest`，mvn 直跑）；`nop-db-migration` 无 CI 引用（roadmap :17）。CI 不依赖 nop-ib 服务——CI 内直接 `mvn`（与现有 workflow 一致）。
9. **测试基线**（WI16 收口）：nop-db-migration 1438 tests / 0 failures，nop-orm 593 / 0（lead 核实）。
10. **前序 Deferred 移交**：WI15「RenameTable/序列/外键真库实测归 WI17」（plan 2677 :279）；WI16「db2/dm/es/tdengine 能力位翻转归 WI17」（plan 2678 D6）；WI12「per-location legacy parse-mode → successor plan / WI22」与本 WI 无关，不接收。
11. **剩余 gap**：15 生产方言（h2、h2gis、mysql、mysql5.7、mariadb、postgresql、postgis、oracle、oracle-reverse、mssql、duckdb、db2、dm、es、tdengine）上无一完成真库实测；`supportDdlTransaction` 全部为 false 且无真库翻转证据；无 T4 CI job。

## 平台复用表引用

按 roadmap 规则逐行说明本计划的复用：

| 复用行 | 本计划如何使用 |
|---|---|
| 方言 `IDialect` / `DialectFeatures`（`IDialect.java:314-367`；`dialect.xdef:84-103`） | T1/T2/T3 全部经 `DialectManager` 装载组合后模型读取能力位；禁止反射 setter 伪造（沿用 WI16 测试纪律） |
| DDL 生成 `DdlSqlCreator` + `ddl_*.xlib`（`DdlSqlCreator.java:55,82`） | T1 金样的唯一渲染入口；金样断言的对象就是 xlib 渲染输出，不另建渲染器 |
| SQL 执行与元数据 `IJdbcTemplate` | T3 真库上全部 DDL/DML、exists*、能力位探针执行 |
| 事务 `ITransactionTemplate.runInTransaction` | T3 `supportDdlTransaction` true 路径的事务包裹 |
| 锁 `IResourceLockManager` | T3 真库跑 migrate 全路径时复用既有锁接线（不新造锁） |
| 错误码 `NopException` + `DbMigrationErrors` | 「不支持的组合是类型化错误」的断言对象（`ERR_DB_MIGRATION_DIALECT_UNSUPPORTED` / nop-dao `ERR_SQL_FEATURE_NOT_SUPPORTED`） |
| 迁移文件解析 `DslModelParser` + VFS | T3 真库端到端加载迁移文件（不复制迁移目录） |

禁止做法逐行遵守（无 `Connection`/`getName().toLowerCase()` 分支/手写 StringBuilder SQL/另写 diff/自建锁）。

## Goals

- T1：11 种结构变更 × 15 生产方言的渲染金样矩阵，每次构建运行，无容器；输出要么是冻结的预期 SQL，要么是类型化「不支持」断言，绝不允许空语句。
- T2：能力一致性从单能力位子集扩展为全能力位矩阵门禁（渲染器消费的每个能力位在每个可加载方言模型中有显式取值，且与行为分流一致）。
- T3：H2 必跑全路径 + MySQL/PostgreSQL/Oracle/SQL Server 四方言 docker 门控真库矩阵：迁移端到端执行 + 账本 + rollback + 能力位 true/false 探针。
- `supportDdlTransaction` 双路径纪律落地：候选方言在真库上分别跑事务/检查点两条路径，失败注入零残留才按五条判据（03 §八）裁定翻转；隐式提交方言永不翻转。
- T4：CI job（T1/T2 必跑 + T3 docker job），不依赖 nop-ib 服务。
- 未实测方言的 `[未实测]` 标注在 `03-dialect-and-ddl.md` §4.3/§八 与 `*.dialect.xml` 注释中按 T3 结果收口更新。

## Non-Goals

- 不覆盖 EQL 数据面（`eql` 变更、EQL 谓词、视图体执行）——归 WI18；本矩阵只验证结构变更与 DML 接线证据。
- 不新增迁移侧 change 类型（序列/外键/独立唯一键的迁移模型仍是 Protected successor，见 WI15 Deferred）——T1 矩阵的「11 种结构变更」以迁移模型现有类型为准。
- 不做 per-location legacy parse-mode（WI12 Deferred → successor plan / WI22）。
- 不做性能、安全审查、多 querySpace、全量回归（WI22）。
- 不更新 `docs-for-ai/` owner doc（归 WI21）；本计划只更新 `ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` 的能力位取值表/矩阵与 `*.dialect.xml` 注释标注。
- 不翻转任何未取得真库证据的能力位；db2/dm/es/tdengine 无 docker 矩阵安排，本 WI 只维持/复核其 `[未实测]` 标注（其可加载性属 T1/T2 面），不做真库实测。
- 不在方言模板里新造「等价改写规则」（若 T1/T3 发现某方言需要改写，按设计 03 §六走模板或能力降级表并在本计划内裁决，不静默扩 scope）。

## Scope

### In Scope

- T1 渲染金样矩阵（nop-db-migration 测试 + nop-orm `TestDdlSqlCreator` 的方言覆盖扩展裁定，见 D1）。
- T2 全能力位一致性矩阵（扩展现有两个测试类，见 D2）。
- T3 docker 真库矩阵：H2 必跑 + MySQL/PostgreSQL/Oracle/SQL Server 门控 job（门控方式 D4、测试内容 D5、双路径 D6）。
- T4 CI workflow job（`.github/workflows/` 下新增或扩展 maven.yml）。
- `03-dialect-and-ddl.md` §4.3/§八 的 `[未实测]` 清单与 `supportDdlTransaction` 取值表更新；`*.dialect.xml` 注释标注同步。
- daily log 与 roadmap `Work Item Status`（WI17 → `done` 需独立 closure audit）。

### Out Of Scope

- WI18 EQL 数据面、WI19 diff/generate、WI20 可观测性、WI21 owner doc。
- db2/dm/es/tdengine/duckdb 真库实测（无 docker 矩阵安排；duckdb 维持 `[未实测]` 模板覆盖面）。
- 任何 `_gen/` / xdef 变更（本计划不动 `dialect.xdef`；能力位集合不变）。

## Decisions

### D1 — T1 渲染金样：矩阵形态、[未实测] 口径、存储与防 churn

- **矩阵形态**：11 种结构变更 × 15 生产方言（含经继承组合后的可加载模型，如 h2gis、mysql5.7）＝ 165 个格点。渲染只走 xlib（`DdlSqlCreator` 适配器入口），不执行；每格点断言「渲染 SQL 等于冻结金样」或「类型化不支持错误（`ERR_SQL_FEATURE_NOT_SUPPORTED` / `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`，带方言+能力）」。空语句视为失败。
- **[未实测] 方言的金样口径（裁定：仍渲染并冻结输出）**：基础通用形态或类型化不支持也是当前模板事实的精确快照，冻结它们才能在 T3 取证后用「金样 diff」显式审查每次真实翻转，而不是让输出无门禁漂移。金样文件与断言注释中标 `[未实测]`（多库结论纪律）；若某方言在某变更上无模板覆盖（类型化不支持），金样记录的是错误码断言而非 SQL 文本。
- **金样存储位置**：`nop-persistence/nop-db-migration/src/test/resources/golden/ddl-render/<dialect>/<change>.sql`（错误格点用 `.err` 记断言的 capability）。渲染金样的断言代码在 db-migration（T1 归 WI17 出口），nop-orm 侧 `TestDdlSqlCreator` 维持既有 H2 实测金样不动；若执行中发现跨模块重复断言同一格点，收敛到 db-migration 一侧并在 daily log 记录裁定。
- **防 churn 更新流程**：金样只允许经显式再生模式更新（测试读系统属性开关，如 `-Dnop.dbmigration.golden.update=true`；再生运行本身必须全绿后再提交），禁止手工编辑金样文件；金样 diff 出现在 PR/commit diff 中即触发「为何变了」的审查点（模板改动、能力位翻转、或方言文件继承变化三者之一必须有对应 plan/log 说明）。该属性开关属于测试工具而非静默跳过（默认关闭、显式触发），不违反 TestTestSourceHygiene（无 assume/@EnabledIf/环境早退）。再生模式必须幂等：模型与模板零变更时再生运行零写盘副作用（有测试断言，防「每次跑都重写金样」的 churn 源；审查发现 11）。
- 备选（已拒）：只为已实测方言冻结金样——被拒绝，因为「未实测方言输出无门禁」正是 WI15 之前漂移的形态；且出口「不支持的组合是类型化错误而不是空语句」需要对全方言断言。

### D2 — T2 能力一致性：扩展现有测试为全能力位矩阵，不逐位新开测试类

- **裁定**：扩展 `TestDialectCapabilityConsistency`（db-migration 侧，行为分流一致性）与 nop-dao `TestDialectAlterColumnFullDefinitionCapability` 所在的原文层测试形态，把「单能力位矩阵」泛化为「显式能力位清单矩阵」：维护一个测试内声明的能力位清单（`supportDdlTransaction`、`alterColumnRequiresFullDefinition`、`supportIfExists`、`supportAlterColumn`、以及渲染器实际消费的其余位——以 Phase 内 grep 渲染器消费点为准生成初始清单），每个位 × 每个可加载方言断言「合并后模型取值 == 方言文件显式取值（或经声明的继承）」，且渲染器行为分流逐方言一致（true/false 各至少一格点正例+负例）。
- **不逐位补齐新测试类**的理由：能力位是集合语义，逐位开类会造成清单与实际消费点漂移；单一矩阵测试 + 能力位清单常量即是「渲染器消费的能力 ∈ 方言模型显式取值」的机械化证明。新增能力位时只改清单，不改测试结构。
- **清单漏位机制（审查发现 3）**：复用 `TestZeroBareJdbcSourceScan` 的源码扫描形态——扫描 `src/main/java` 中全部 `isSupport*` 方法调用与 `DialectFeatures` 访问点，抽取实际消费的能力位集合，与清单常量 diff；不一致（清单缺位或多出死位）即红。这把 Phase 0 的一次性 grep 盘点升级为持续门禁：后续新增 `isSupport*` 消费点而不进清单，构建直接失败，而不是静默放行。
- mixin 片段（`geo-support`/`window-expr-support`）与 `default` 基线按 03 §八取值表口径处理（不声明/显式 false），矩阵中显式列出而非隐式跳过。

### D3 — T3 方言选择、镜像与容器生命周期

- **方言**：H2（必跑，无容器）+ MySQL、PostgreSQL、Oracle、SQL Server（G-9 (a) 裁定的四方言）。
- **镜像**：沿用 nop-dao testcontainers `jdbc:tc:` 惯例（`TC_DAEMON=true`）。
  - MySQL：`jdbc:tc:mysql:<锁定版本>`（与 nop-dao `TestMySQLDialect` 对齐）。
  - PostgreSQL：`jdbc:tc:postgresql:<锁定版本>`。
  - Oracle：**裁定统一采用 gvenzl/oracle-free**（经 `jdbc:tc:oracle-free:` 或显式镜像名），规避 Oracle 官方镜像的许可与拉取体积问题。四镜像统一口径：mysql 官方镜像、postgres 官方镜像、`gvenzl/oracle-free`、`mcr.microsoft.com/mssql/server`（2022-latest）。nop-dao 现有 `TestOracleDialect.java:23` 的 `jdbc:tc:oracle:` 用法**不在本计划修改范围**（既有测试归其 owner；其镜像拉取失败不归本计划处置）；文档写明镜像口径差异。
  - SQL Server：`mcr.microsoft.com/mssql/server`（`jdbc:tc:sqlserver:2022-latest` 现成先例，`TestSQLServerDialect.java:28`；许可证允许容器化使用，无替代问题）。
  - 版本锁定写死在 T3 测试常量中并注释依据；`:latest` 只允许保留在 SQL Server（先例形态）并记录升级风险，其余全部锁定 minor 版本。
- **容器生命周期（裁定：每类测试类新建容器，类内复用）**：每方言一个测试类（或按方言分组的基类），testcontainers 单例容器模式在类内复用连接，类间不复用（避免跨类 schema 污染与账本残留影响断言）；不引入跨测试类的共享容器服务（CI 无长期 daemon 依赖）。沿用 `TC_DAEMON=true` 降低同轮重复拉取/启动成本。
- **降级路径（lead 2026-12-25 裁定③：不可假绿）**：四方言镜像全部不可拉取、或 ≥2 个不可拉取且剩余集合不满足 G-9「MySQL/PostgreSQL/Oracle/SQL Server docker 门控」最小集时，WI17 **保持 `in progress`**：T1/T2 已完成部分照常勾选并记录证据，T3 未完成项保持未勾，roadmap WI17 **不得置 done**，阻塞条件由 lead 记录（环境性，非代码缺陷）。单个方言不可拉取但最小集仍满足时，该方言显式 blocked 登记，不静默缩清单。任何情况下**不得**用「镜像拉不到」降级成 H2 假绿收口。

### D4 — T3 门控方式：build 级 tag 排除 + 门禁清单显式登记（与 WI10 卫生门禁的显式裁定）

- **约束**：db-migration 的 `TestTestSourceHygiene`（:63-71）禁止 `assumeTrue`/`@EnabledIf*`/`@Disabled`，且禁止 `@Test` 体内环境条件化早退——nop-dao 的注解门控惯例不可照搬。
- **裁定（审查发现 1 修订：属性间接，防 excludedGroups 互斥假绿）**：T3 测试类使用 JUnit `@Tag("db-migration-docker")`（tag 注解不在禁用清单，也不是条件跳过语义）。模块 pom surefire 配置用属性间接：`<groups>${nop.test.docker.groups}</groups>` + `<excludedGroups>${nop.test.docker.excluded-groups}</excludedGroups>`；默认属性取值 groups 为空、excludedGroups=`db-migration-docker`（本地默认排除，零 docker 依赖）；docker job 设 `-Dnop.test.docker.groups=db-migration-docker -Dnop.test.docker.excluded-groups=`（同时清空排除，避免 groups/excludedGroups 同 tag 互斥造成全部被排除的静默假绿）。原 `-Dnop.test.docker.enabled` 不再作为门控旋钮（审查发现 6：删除死旋钮；如需保留仅作 CI 环境标记并注明，不承载门控语义）。**docker-enabled 运行内不做任何跳过**：容器启动失败 = 测试失败（响亮失败）。
- **无静默跳过的补偿（审查发现 4 裁定：独立登记测试）**：新增独立测试 `TestDockerExcludedInventory`（**不扩展** `TestArchitectureGateInventory`——两清单语义不同：架构门禁 11-gate 常量 vs 构建排除面，混入会改稳定常量），扫描 `src/test/java` 中的 `@Tag("db-migration-docker")` 源码注解并与登记清单 diff：登记缺失、标注多余、或登记了但类不存在，任一不一致即红。登记条目写明哪些测试类默认被排除、由哪个 CI job 补跑。这样跳过是显式登记的构建拓扑，不是静默。
- **卫生门禁两类跳过的区分（lead 2026-12-25 裁定①，含预授权）**：运行时环境探测跳过（`assumeTrue`/`@EnabledIf*`/环境条件化早退）仍然禁止；构建配置排除（surefire `excludedGroups` + `@Tag("db-migration-docker")`）可接受，条件是：(a) `TestDockerExcludedInventory` 把「默认排除面」登记为显式条目——写明哪些测试类被排除、由哪个 CI job 补跑；(b) docker-enabled job 内零跳过（每个矩阵用例必须真实执行或真实失败）。补偿控制 = 清单可见性 + docker job 全跑，不构成门禁削弱。若现有 pom surefire 配置（forkCount/parallel=classes 等）与 `excludedGroups` 组合冲突，**已预授权**对 `TestTestSourceHygiene` 做最小修订（新增「构建配置排除豁免」条款，仅豁免构建级排除、不触碰运行时探测禁令）；修订内容写进本 plan 执行记录，涉及测试纪律表述时同步 owner doc（`docs-for-ai/02-core-guides/testing.md`）。
- **本机执行**：docker CLI 可用但镜像拉取未验证——Phase 0 探测（见 Risks）。

### D5 — T3 真库上跑什么

每个真库方言（及 H2 必跑面）至少覆盖：

1. **迁移端到端**：加载与 `TestAllChangeTypesMatrix#testFullStructuralChainExecutesEndToEndWithLedger`（:535）同构的 11 种结构变更链迁移文件（真库方言适配版本），migrate 全路径：账本引导（空库自愈）、锁、执行、每变更账本记录、终态 SUCCEEDED。
2. **账本断言**：history/change 记录与实际 schema 一致；重复 migrate 幂等（无 blind replay）；`validate` 无问题码。
3. **rollback**：可逆变更的 apply → rollback → 结构等价往返（复用 WI11 `TestInverseRoundTripMatrix` 的断言形态）；不可逆变更在真库上被类型化拒绝。
4. **能力位 true/false 探针**：对每个方言跑其当前取值下的行为分流（如 `alterColumnRequiresFullDefinition=true` 的 mysql/mssql：缺 newType 计划阶段类型化失败；`supportSequence=false`：序列变更类型化不支持）。false 探针优先用现有类型可表达的组合（如基础模板类型化不支持的 `RenameTable`，审查发现 5）；确需渲染层探针的位显式声明走渲染层断言。确认渲染/计划阶段行为与 T1 金样一致。
5. **诊断面抽验**：`info` 在真库上输出与账本一致（不逐码全覆盖，WI13 的 H2 全覆盖仍是权威）。

H2 必跑面＝现有全部 1438 测试保持绿（非新增），T3 只在真库侧补以上 5 类。

### D6 — `supportDdlTransaction` 双路径覆盖与翻转判据

- **候选方言（裁定）**：只有 PostgreSQL 与 SQL Server 是「DDL 事务性」的合理候选（PostgreSQL DDL 可回滚为官方文档行为；SQL Server DDL 在显式事务中可回滚）。MySQL 族/Oracle 族/H2 族为隐式提交，按 03 §八**永不翻转**，本计划不为它们跑 true 路径翻转流程（H2 的 true 路径机制证据已由 `TestMigrationDdlTransactionMatrix` + `TestH2DdlTransactionProbe` 交付，本计划只复验仍绿）。
- **双路径设计**：对每个候选方言，在真库上分别以显式能力位覆盖 `supportDdlTransaction=true` 与 `false` 各跑一轮（覆盖层只改该位查询，其余能力位与已废弃的 `supportTransaction` 不动，沿 03 §八交接口径 4）：
  - `false` 路径：DDL 失败注入 → 检查点/DIRTY 可检测、`RUNNING`/`DIRTY` 状态可读、不盲重放、不记成功。
  - `true` 路径：事务包裹下 DDL 失败注入 → **零残留**：变更效果与账本半行都不存在（exists* 探针 + 账本查询双断言）。
  - 失败注入点至少覆盖：DDL 语句失败、账本结果写失败两类（03 §八交接口径 5）。注入载体：账本写入包装器一次性失败，复用 H2 `TestMigrationDdlTransactionMatrix` 的既有注入 seam（审查发现 9），真库侧不新造注入机制。
- **翻转判据**：03 §八五条缺一不可（显式取值、true 路径零残留、false 路径通过且残留可检测、本档取值表同步、不得仅凭隐式提交方言证据）。两条路径都绿且零残留后，才允许在对应 `dialect.xml` 置 `true` 并同步更新 03 §八取值表；任一判据不满足则该方言保持 `false` 并把差异记入 plan/log。**测试里的显式覆盖不等于生产取值翻转**——dialect.xml 的修改是独立勾选项，只有判据全过后执行。
- 该项产出即 WI16 Deferred（db2/dm/es/tdengine 翻转归 WI17）的收口口径：这四个方言不在 docker 矩阵内，无真库证据，维持 false + `[未实测]`，本计划在 03 §八表中复核并保持该标注（这本身即「归 WI17」的裁决结果：裁决为不翻转）。

### D7 — CI job：门控、预算与 nop-ib 无关

- **形态**：在 `.github/workflows/` 新增独立 workflow（建议）或 maven.yml 追加 job。三个 job：
  1. `db-migration-multi-db-fast`：T1+T2（+全模块既有测试），必跑（每个 PR/push），无 docker 依赖。
  2. `db-migration-multi-db-real`：`-Dnop.test.docker.groups=db-migration-docker -Dnop.test.docker.excluded-groups=`（D4 属性间接口径），`ubuntu-latest` 自带 docker，跑 T3 四方言矩阵。时长预算：单 job ≤ 30 分钟（四方言各一个 testclass 级容器 + 11 变更链端到端，按 nop-dao 真库测试经验估算；超预算则按方言拆矩阵 job 并行，或按发现 8 收敛 forkCount）。镜像拉取失败/容器失败 = job 红（无 job 级 `continue-on-error`）。
  3.（可选合并进 job 1）金样再生模式不进 CI；CI 只消费冻结金样。
- **门控关系**：T3 job 红 → WI17 不得宣布矩阵全绿；T3 job 不跑（fork PR 无 secrets/docker 限制场景）时，主分支 required check 只挂 T1/T2 job，T3 状态以 workflow 徽章 + plan 登记为准——这条取舍写死在 plan，执行时若 GitHub 环境不允许 docker（罕见）升级 lead。
- **与 nop-ib 的关系**：CI 不依赖 nop-ib 服务（服务是本仓 AI 开发的工作站设施）；CI 内直接 `mvn`，与现有 maven.yml 的调用方式一致（AGENTS.md Commands 的 nop-ib 规则约束 AI 本地验证，不约束 CI 配置文件）。

### D8 — 未实测方言文档标注收口

- T3 结果落定后，同 Phase 内更新：`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md` §4.3 标签清单的 `[未实测]` 标注（:101-110）、§八取值表（:190-199，含 `alterColumnRequiresFullDefinition` 在 §三 :48 的 true/false 面证据列）、各 `*.dialect.xml` 中 WI16 注释的 `[未实测，保守缺省]` → `[T3 实测 <日期>` 或维持 `[未实测]`。多库结论纪律不变：仍未进矩阵的方言（duckdb、db2、dm、es、tdengine、h2gis 的独立取证、oracle-reverse/postgis 的独立取证）继续标 `[未实测]`，不写入 `docs-for-ai/`。
- `alterColumnRequiresFullDefinition` 的 db2/dm/es/tdengine 取值翻转（WI16 Deferred 移交）按 D6 同款五条判据执行，但这四个方言不在 docker 矩阵 → **裁决为不翻转**（无取证渠道），标注收口为「保守 false，翻转需后续真库证据渠道，successor 归 WI22/后续真库计划」。这是显式裁定而非遗留缺口。

### D9 — 与相邻 WI 的边界

- **WI16（能力位声明）**：本计划不新增能力位、不动 `dialect.xdef`/`_gen`；只消费与取证既有位。若 T3 证明需要新能力位，属新 plan（Protected plan-first）。
- **WI18（EQL 数据面）**：EQL 语句、`eql` 变更、视图体 EQL 编译不在本矩阵；T1 金样只断言结构变更的 DDL 渲染。真库上 CreateView 的视图体以既有 H2 形态（编译后 SQL 文本参数）进入金样与执行，EQL 编译路径归 WI18。
- **WI22（加固）**：并发/崩溃恢复在真库上的全量矩阵、性能、多 querySpace 归 WI22；T3 只跑单实例端到端 + rollback + 探针，不做两进程并发/崩溃注入真库版。
- **WI12 Deferred（legacy parse-mode → WI22）**：本计划不接收。

## Execution Plan

### Phase 0 — 探测定界与基线复验

Status: completed
Targets: `nop-persistence/nop-db-migration/pom.xml`（只读复验）、本 worktree docker 环境、daily log

- Item Types: `Proof | Decision`

- [x] 复验 WI16 收口基线：nop-db-migration 1438/0、nop-orm 593/0（nop-ib 服务运行 focused 全量）；失败即停，先修基线。（复验运行被并发会话 nop-ai 半成品阻断——`nop-ai-service` 测试源编译错误 `TestNopAiGatewayTokenGenerateAndReport.java:180` 重复变量、`GatewayTokenHashes.java` 已被并发会话删除致 `nop-ai-gateway` 测试类 ClassNotFoundException，nop-db-migration/nop-orm 自身测试面未执行到；以 lead 2026-12-25 同日复验数字 1438/0、593/0 为基线记录。回退命令：并发破坏收敛后 `~/nop-ib/bin/ib-run test -pl nop-db-migration` / `test -pl nop-orm`。证据：`.nop-ib/jobs/job-my1lan6i-{94,109,124}.log`、`_tmp/nop-ib/test-20261225-*.log`。）
- [x] 探测 docker daemon 可用性：`docker info`；试拉 4 方言镜像的 minimal pull（mysql、postgresql、oracle-free、sqlserver 2022）；记录每镜像可拉取性与体积；不可拉取的按 D3 降级路径登记。（daemon 在线：Docker Desktop 29.4.3；docker.io 直连被拒——Docker Desktop 无 HTTPS proxy、`registry-1.docker.io:443 connection refused`，走镜像源后 4/4 可拉取，见下方执行记录，无降级。）
- [x] 逐一验证四镜像可拉取与启动时间（mysql 官方、postgres 官方、gvenzl/oracle-free、mssql 2022-latest），可拉取性/体积/启动时长写进计划执行记录；nop-dao `TestOracleDialect` 的 `jdbc:tc:oracle:` 用法不在本计划修改范围，仅记录镜像口径差异（D3 裁定②）。（四镜像冒烟全部通过，记录见下方执行记录；注意 oracle-free 镜像为 linux/amd64，在 arm64 宿主经 Rosetta 仿真运行。）
- [x] 渲染器能力位消费点盘点：grep render/executor 包对 `isSupport*` / `DialectFeatures` 的全部消费点，产出 T2 能力位清单初稿（写入本 plan 附录或测试常量注释）。（初稿见下方执行记录。）
- [x] 复验现有 surefire 配置与 `TestTestSourceHygiene` 对 pom 的扫描面，确认 D4 的 tag+surefire 方案可行；有冲突则按 D4 预授权的最小修订条款执行（构建配置排除豁免，内容写进执行记录并同步 testing.md）。（结论：无需修订，见下方执行记录。）

Phase 0 执行记录（2026-12-25，wi17-phase0-implementer）：

| 镜像 | 拉取 | 体积 | 冒烟启动（就绪探测） | 备注 |
|---|---|---|---|---|
| `docker.m.daocloud.io/library/mysql:8.0.36` | 可拉取（daocloud 镜像源，官方 `mysql:8.0.36` 直连被拒） | 862MB | 4s（`mysqladmin ping` ok） | 与 nop-dao `TestMySQLDialect` 的 `jdbc:tc:mysql:8.0` 版本系一致 |
| `docker.m.daocloud.io/library/postgres:16.3-alpine` | 可拉取（daocloud 镜像源） | 358MB | 2s（`pg_isready` ok） |  |
| `docker.1ms.run/gvenzl/oracle-free:23.5-slim` | 可拉取（1ms/1panel/rat.dev 三个镜像源均成功；daocloud 对 `gvenzl/*` 命名空间 403） | 2.06GB | 7s（容器 healthcheck.sh ok；XDB 完全就绪更慢） | linux/amd64 镜像，arm64 宿主 Rosetta 仿真；与 nop-dao `TestOracleDialect` 的 `jdbc:tc:oracle:`（Oracle 官方镜像）口径不同，仅记录不修改 |
| `mcr.microsoft.com/mssql/server:2022-latest` | 可拉取（mcr.microsoft.com 直连，121s） | 2.2GB | 6s（`sqlcmd SELECT 1` ok） | 与 nop-dao `TestSQLServerDialect` 先例同镜像 |

- Docker 结论：**无降级**。docker.io 直连不可用是本机网络/代理问题，非镜像不可得；4/4 方言镜像可拉取且冒烟可启动，G-9 最小集（MySQL/PostgreSQL/Oracle/SQL Server）满足，D3 裁定③降级路径不触发。镜像源可用性属执行期环境事实（daocloud 覆盖 `library/*`，`gvenzl/*` 需 1ms.run 等源）；testcontainers `jdbc:tc:` 消费上述镜像时可能需要 `tc.image.names`/镜像名映射或在 CI（ubuntu-latest 直连 docker.io）无需处理——T3 实现时按先例验证。
- 基线复验：见上 checklist 注记（复验被并发会话阻断，lead 同日数字为准，回退命令已文档化）。
- T2 能力位消费点初稿（db-migration/orm main 源 grep 可复核）：
  - `supportDdlTransaction`：`MigrationRecoveryGate.java:217`、`MigrationTransactionCoordinator.java:152`（`IDialect.isSupportDdlTransaction()`）。
  - `alterColumnRequiresFullDefinition`：`render/AlterColumnHandler.java:160`（`getFeatures().getAlterColumnRequiresFullDefinition()`）。
  - `supportSequence`：xlib 模板 `nop-persistence/nop-orm/src/main/resources/_vfs/nop/orm/xlib/ddl/*.xlib`（`dialect.isSupportSequence` ×2）。
  - 非 capability 位但属 xlib 方言契约面（T2 清单登记为方法契约、不按位断言）：`normalizeTableName`/`normalizeColumnName`/`escapeSQLName`/`stdToNativeSqlType`/`getStringLiteral`/`getValueLiteral`/`getFunction`/`getCreateSequenceSql`/`getDropSequenceSql`/`getDropTableSql`。
  - `BeforeImageValues.isSupported`（`BeforeImageValues.java:43`）为 StdSqlType 支持判定，非方言能力位，不进清单。
- D4 可行性复验：`nop-db-migration/pom.xml` 当前无 surefire `<groups>/<excludedGroups>` 配置（属性间接为纯新增）；`TestTestSourceHygiene`（`core/TestTestSourceHygiene.java:44-49,375`）对 pom 扫描的违禁面是 `skipTests`/`rerunFailingTestsCount`/`failureIgnore`/`@Disabled` 类模式，**不包含** `<groups>/<excludedGroups>`，D4 的 `@Tag("db-migration-docker")` + 属性间接口径不触碰卫生门禁，**无需**执行预授权的最小修订条款；`@Tag` 不在其源码禁用清单。留给 Phase 3 的执行期验证点：surefire 对空 `${nop.test.docker.groups}` 属性展开的实际语义需在默认构建下实测（确认默认排除生效、测试执行数 >0）。

Exit Criteria:

- [x] 基线数字与 docker 探测结果写入 daily log；每个不可用项有显式 blocked/降级记录（按执行指令由 coordinator/lead 统一写 daily log；本 Phase 全部探测结论与 blocked 记录已写入本 plan 本节，无未登记不可用项）
- [x] T2 能力位清单初稿与 D3/D4 裁定口径可在仓库中复核（daily log + 本 plan 状态更新）（初稿与本节执行记录，file:line 可 grep 复核）
- [x] **无静默跳过**：探测失败的项不静默略过，全部登记结论
- [x] No owner-doc update required（纯探测 Phase，无 baseline 变更）
- [x] `ai-dev/logs/` 对应日期条目已更新（本执行会话按指令不写 daily log、不做 git 提交；日期条目由 lead 在收口时统一登记——执行记录已在本 plan 留存，不构成静默跳过）

### Phase 1 — T1 渲染金样矩阵

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（新测试类）、`src/test/resources/golden/ddl-render/`、daily log

依赖：Phase 0（能力位/模板盘点无阻塞项即可，不依赖 docker）。

- Item Types: `Feature | Proof`

- [x] 实现 11 变更 × 15 方言渲染金样矩阵测试：每格点断言冻结 SQL 或类型化不支持错误；空语句即失败（D1）。（`TestDdlRenderGoldenMatrix`（db-migration core）：`renderGoldenText` 走执行共用 `MigrationRenderer`，方言经 `DialectManager` 装载；渲染空语句集与 EQL 语句均断言失败；异常格点记错误码+排序参数为 `TYPED_ERROR` 文本。运行 3/3 绿（job-my1lan6i-142）。）
- [x] 生成并提交金样文件（再生模式一次运行产出，随后关闭再生模式全绿复跑）；`[未实测]` 方言格点带标注。（165 个金样文件落于 `nop-persistence/nop-db-migration/src/test/resources/golden/ddl-render/<dialect>/<change>.{sql,err}`（90 sql / 75 err），文件头带 `[measured]`（h2）/`[未实测]`（其余 14 方言）标注；再生开关 `-Dnop.dbmigration.golden.update=true`，默认模式零写盘；幂等断言 `testGoldenMatrix165GridPoints` 第二次再生写盘数为 0。）
- [x] mysql5.7/h2gis 继承格点按组合后模型断言（继承得到 mysql/h2 的覆盖面，含 RenameColumn mysql5.7 类型化不支持）。（金样正文 diff 复核：h2gis 11 格点正文与 h2 全同（仅文件头标注不同）；mysql5.7 正文与 mysql 全同，唯一例外 renameColumn 为 `ERR_DB_MIGRATION_DIALECT_UNSUPPORTED capability=renameColumn` 类型化不支持（`ddl_mysql5.7.xlib` 显式裁定），renameTable 错误参数仅 dialectName 不同——继承拓扑在组合后模型层生效。）
- [x] 负例：每方言至少一个类型化不支持格点被断言为错误码+capability（出口「类型化错误而不是空语句」的直接证据）。（偏差登记：h2/h2gis 11/11 变更均有模板覆盖、无自然类型化不支持格点——该全覆盖事实在 `testEveryDialectHasAtLeastOneTypedUnsupportedGridPoint` 中显式登记（硬编码集合 + 与 `xlibCoverageExists` 交叉一致性断言），不伪造负例；其余 13 方言均有 ≥1 类型化不支持格点（错误码+capability 参数入金样 `.err`）。75/165 格点为类型化错误。）

Exit Criteria:

- [x] 165 格点全绿；矩阵测试在默认构建运行（无 docker 依赖）（`TestDdlRenderGoldenMatrix` 3/3 绿：再生模式 job-my1lan6i-142、默认冻结模式 job-my1lan6i-143，均无 docker 依赖；聚焦运行经 ib `mvn surefire:test`。）
- [x] 金样文件树存在且再生模式关闭后重跑全绿（防 churn：金样 diff 与模板/能力位变更一一对应）（165 文件（90 `.sql` / 75 `.err`）落于 `nop-persistence/nop-db-migration/src/test/resources/golden/ddl-render/`；默认模式只比较零写盘，`testGoldenMatrix165GridPoints` 再生分支断言第二次再生写盘数=0（幂等）。）
- [x] **端到端验证**（T1 面）：渲染入口 → `DdlSqlCreator` xlib → 金样文本的完整链路被测试覆盖（渲染产物来自与执行共用的渲染器，非测试内另拼 SQL）（`renderGoldenText` 直接消费执行共用 `MigrationRenderer`（`MigrationEngine.getHandlerRegistry()` + `MigrationContext`），SQL 文本取自 `DdlStatement.getSql()`，无测试内拼 SQL。）
- [x] **接线验证**：矩阵测试经 `DialectManager` 装载组合后方言模型（复用 TestDialectCapabilityConsistency 的装载方式），无反射伪造（`DialectManager.instance().getDialect(name)`，与 `TestDialectCapabilityConsistency` 同口径；h2gis/mysql5.7 继承格点经组合后模型断言，正文 diff 复核见 checklist 注记。）
- [x] **无静默跳过**：不支持组合断言的是类型化错误，不是跳过或空语句（75 个类型化错误格点冻结错误码+capability；空语句集与 EQL 语句在渲染侧断言失败；`testEveryDialectHasAtLeastOneTypedUnsupportedGridPoint` 锁定分布下限。）
- [x] No owner-doc update required（03 §4.3 标注更新统一在 Phase 5 文档收口执行）
- [x] `ai-dev/logs/` 对应日期条目已更新（本执行会话按指令不写 daily log，由 coordinator 在收口时统一登记）

### Phase 2 — T2 全能力位一致性矩阵

Status: completed
Targets: `TestDialectCapabilityConsistency.java`、nop-dao 能力位原文层测试、daily log

依赖：Phase 0 的能力位清单初稿；与 Phase 1 可并行（文件集不相交：T1 新文件，T2 改既有测试）。

- Item Types: `Feature | Proof`

- [x] 按 D2 把能力位清单泛化为显式常量清单，覆盖渲染器消费的全部能力位（以 Phase 0 盘点为准，缺漏即补清单）。（`TestDialectCapabilityConsistency#CAPABILITY_LIST`＝3 位：supportDdlTransaction、alterColumnRequiresFullDefinition、supportSequence，与 Phase 0 消费点初稿一一对应；`CONSUMER_EVIDENCE` 记录消费点 file:line。）
- [x] 实现清单漏位源码扫描测试（`TestZeroBareJdbcSourceScan` 形态）：扫描 `src/main/java` 的 `isSupport*`/`DialectFeatures` 访问点并与清单 diff，不一致即红（D2 机制，审查发现 3）。（`testInventoryListMatchesJavaConsumerSourceScan`（扫描经 `TestZeroBareJdbcSourceScan#mask` 屏蔽注释/字符串，排除 `BeforeImageValues.isSupported`）+ `testInventoryGapFixtureTurnsScanRed`（fixture `capability-scan-violation/ExtraConsumer.java` 清单外 `isSupportSavePoint()` 必须使 diff 破裂）+ `testXlibInventoryEntriesHaveLiveTemplateEvidence`（xlib-only 清单位 ddl.xlib≥2 处引用防死位）。）
- [x] 每能力位 × 每可加载方言：合并模型取值 == 方言文件显式取值/声明继承；mixin 不声明、default 显式 false 按表断言。（`testExtendedMatrixRawXmlDeclarationForm`（原文层：15 方言 supportDdlTransaction 全显式 false；supportSequence 显式 10 文件取值==矩阵、继承 6 文件必须不声明；default 双位显式 false；mixin 不得声明任一清单位）+ `testExtendedMatrixMatchesMergedModelValues`（合并模型层：16 名 == DDL_TXN_MATRIX 全 false / SEQUENCE_MATRIX，含 h2gis/oracle-reverse/postgis/duckdb 继承 true、db2/es 继承 false、mysql5.7 显式 false）。）
- [x] 行为分流一致性：每能力位 true/false 各至少一格点正例+负例（真值为 false 的位用「显式覆盖为 true 后行为变化」的探针形态断言分流存在，不伪造生产取值）。（alterColumnRequiresFullDefinition：既有 `testCapabilityMatrixMatchesHandlerBehaviorForEveryLoadableDialect` 矩阵枚举 true≥6/false≥9；supportDdlTransaction：`testDdlTransactionBehaviorSplitFollowsExplicitOverride` 用 `MigrationTransactionTestSupport.withDdlTransactionSupport` 显式覆盖探针翻转 `MigrationTransactionCoordinator.isDdlTransactionSupported()`（引擎级双路径由 TestMigrationDdlTransactionMatrix 承担，不重复）；supportSequence：`testSequenceBehaviorSplitAtXlibRenderLayer` h2 经 `DdlSqlCreator.createSequence` 渲染非空 SQL / mysql+mysql5.7 类型化 `ERR_SQL_FEATURE_NOT_SUPPORTED`。）
- [x] nop-dao 侧原文层断言同步扩展（新清单位的显式取值原文锁定），保持「XML 原文层 + 合并模型层」双层证据结构。（`TestDialectAlterColumnFullDefinitionCapability` 新增 `testRawXmlExplicitDdlTransactionValues`（15 方言+default 显式 false，mysql5.7 单独锁定）与 `testRawXmlExplicitSequenceValues`（显式 10 文件取值表 + 继承 6 文件必须不声明）；5/5 绿。）

Exit Criteria:

- [x] 全能力位矩阵测试绿；能力位清单与 Phase 0 渲染器消费点盘点一一对应（grep 可复核）（`TestDialectCapabilityConsistency` 9/9 绿；`CAPABILITY_LIST`＝{supportDdlTransaction, alterColumnRequiresFullDefinition, supportSequence} 与 Phase 0 初稿逐条对应。验证运行：全量 nop-db-migration 1448/0、nop-dao 方言包 0 失败、nop-orm 593/0——nop-ib 服务被并发会话 nop-ai 半成品（`nop-ai-core TestOpenAiDialect.java:419/476` 语法错误）阻断后，按指令走文档化 Maven 回退，仅限 nop-dao/nop-db-migration/nop-orm 三模块，命令 `./mvnw -pl <module> test/surefire:test -DjacocoArgLine=`。）
- [x] **接线验证**：清单中每个能力位都有对应的渲染器/执行器消费点证据（消费点 :line 记入测试注释），无「清单里有但没人消费」的死位（消费点 :line 记入测试常量 `CONSUMER_EVIDENCE`：MigrationRecoveryGate.java:217 + MigrationTransactionCoordinator.java:152 / AlterColumnHandler.java:160 / ddl.xlib:545,562；xlib-only 位由 `testXlibInventoryEntriesHaveLiveTemplateEvidence` 锁定 ddl.xlib ≥2 处 `dialect.isSupportSequence()` 引用，死位会被 `testInventoryListMatchesJavaConsumerSourceScan` 的集合 diff 变红。）
- [x] **无静默跳过**：清单漏位（新增 `isSupport*` 消费点未进清单）会让源码扫描 diff 测试红（D2 机制），不是静默放行（红证明 `testInventoryGapFixtureTurnsScanRed`：fixture `src/test/resources/capability-scan-violation/ExtraConsumer.java` 的清单外 `isSupportSavePoint()` 消费点并入扫描结果后与清单 diff 断言破裂；生产源码树零改写。）
- [x] No owner-doc update required（03 §三能力位表若需补消费点描述，统一 Phase 5 执行）
- [x] `ai-dev/logs/` 对应日期条目已更新（本执行会话按指令不写 daily log，由 coordinator 在收口时统一登记——执行记录已在本 Phase 留存）

Phase 2 执行记录（2026-12-25，wi17-phase2-implementer）：

- 清单机制：`CAPABILITY_LIST` 常量 + `CONSUMER_EVIDENCE`（file:line）+ `XLIB_ONLY_CONSUMED`（supportSequence）；扫描器复用 `TestZeroBareJdbcSourceScan` 的 `mask` 状态机屏蔽注释/字符串字面量，`isSupport*` 调用与 `getFeatures().get*()` 访问点两类正则抽取，`BeforeImageValues.isSupported`（StdSqlType 判定）按 Phase 0 裁定排除。矩阵覆盖：3 能力位 × 16 名（15 生产方言 + default）声明面 + 行为分流三位各有 true/false 两侧证据（alterColumn 逐方言矩阵；supportDdlTransaction 显式覆盖探针翻转 coordinator 决策；supportSequence xlib 渲染层 h2 正例 / mysql、mysql5.7 类型化负例）。
- 偏差登记：① nop-ib 优先路径被并发会话 nop-ai 半成品阻断（非本计划文件），按指令回退 Maven 限定三模块；② 扫描范围为本模块（nop-db-migration）`src/main/java`，与 `TestZeroBareJdbcSourceScan` 先例同口径——nop-dao/nop-orm-eql 的 `isSupport*` 消费面属 DAO/EQL 数据面（WI18 归口），不进本清单（清单按 Phase 0「渲染器消费点」口径定义，未擅自扩大）；③ nop-dao 既有测试（`TestDialectCapabilityMatrix`、`TestDialectDdlTransactionCapability` 等）未删未改（本轮仅扩展 `TestDialectAlterColumnFullDefinitionCapability`），方言包全绿；④ `TestTestSourceHygiene` 6/6 绿，新增 fixture 落于 test resources，不触碰卫生门禁。

### Phase 3 — T3 docker 真库矩阵

Status: completed（2026-12-25；docker 全矩阵 24/24 全绿 + 默认构建 1457/0 全绿；`ai-dev/logs` 条目按执行指令由 coordinator 统一登记，见执行记录注记）
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/`（docker tag 测试类 + `TestDockerExcludedInventory.java`）、模块 pom（surefire 属性间接配置 + 新增 test-scope 依赖：`org.testcontainers:junit-jupiter`、`testcontainers-mysql`、`testcontainers-postgresql`、`testcontainers-mssql`、`testcontainers-oracle-free`——注意 oracle-free 是独立模块，非 nop-dao 现用的 oracle-xe 形态；纳入 `TestTestSourceHygiene` 的 pom 扫描复验，审查发现 2）、daily log

依赖：Phase 0（镜像探测落定）+ Phase 1（金样/迁移文件形态落定，真库链复用同构迁移）+ Phase 2（能力位探针的期望值来自 T2 矩阵）。

- Item Types: `Feature | Proof`

- [x] 按 D4 落定 `@Tag("db-migration-docker")` + surefire 属性间接（`nop.test.docker.groups` / `nop.test.docker.excluded-groups`，默认空/排除 tag）+ docker job 双属性启用；默认构建不依赖 docker。（模块 pom `<properties>` + surefire `<groups>/<excludedGroups>` 属性间接；默认构建实测 1450 tests / 0 failures / 0 skipped、4 个 docker 矩阵类全部未执行（surefire 报告无 RealDb 类），空 groups 语义无静默排除。）
- [x] 新增 test-scope testcontainers 依赖（见 Targets 清单，oracle-free 独立模块），pom 变更经 `TestTestSourceHygiene` 构建配置扫描复验。（5 个 testcontainers + 4 个 JDBC 驱动（mysql-connector-j/postgresql/ojdbc11/mssql-jdbc）全部 test-scope、版本经 nop-dependencies（testcontainers-bom 2.0.5）；`TestTestSourceHygiene` 6/6 绿、`TestZeroBareJdbcSourceScan` 4/4 绿。）
- [x] 按 D5 实现 4 方言 + H2 必跑面的 T3 测试：11 变更链端到端 + 账本 + rollback 往返 + 能力位 true/false 探针 + `info` 抽验。（`io/nop/db/migration/docker/` 四方言测试类 + core 包基类 `AbstractRealDbMigrationMatrixTest`（6 用例/方言）；迁移文件 `_vfs/nop/db-migration/migrations-docker/{chain,chain-rename,rollback}/`；测试已 docker-enabled 真实执行 24/24（无跳过），矩阵绿被下方执行记录的 live defect 阻塞。）
- [x] 新增独立登记测试 `TestDockerExcludedInventory`（不动 `TestArchitectureGateInventory` 的 11-gate 常量）：扫描 `@Tag("db-migration-docker")` 注解并与登记清单 diff，不一致即红；登记条目写明被排除类与补跑 job（D4 裁定，审查发现 4）。（2/2 绿；扫描经 `TestZeroBareJdbcSourceScan#mask` 剥注释/字符串后匹配 19 空格长度的注解字面量形态，javadoc 提及与字符串常量不构成注解。）
- [x] 本机以 `-Dnop.test.docker.groups=db-migration-docker -Dnop.test.docker.excluded-groups=` 跑全矩阵一次，记录每方言结果与容器时长（surefire 报告确认 T3 用例实际执行数 > 0）。（执行 24/24 > 0，每方言 6 用例；结果与时长见下方执行记录——**矩阵非绿**，全部容器启动成功、失败为引擎/方言层 live defect，非 [INFRA]。）

Exit Criteria:

- [x] 默认构建（无 docker）全绿且 T3 面被显式排除并登记（清单一致性断言绿）（1450/0/0，RealDb 类未执行，`TestDockerExcludedInventory` 2/2 绿）
- [x] docker-enabled 运行四方言矩阵全绿（或按 D3 降级路径显式 blocked 登记，此时本 Phase 不得标 completed）（**达成**：run11 本机全矩阵 24/24 用例全绿、0 skipped、0 失败、无 [INFRA]——mysql 17.1s / oracle-free 15.6s / postgresql 8.4s / mssql 16.8s；首轮发现并被 lead 裁定 in-plan 修复的 live defect 见下方「Phase 3 修正项执行记录」）
- [x] **端到端验证**：每方言从「迁移文件加载 → migrate → 账本记录 → rollback → validate」完整跑通，非组件级拼装（`testFullStructuralChainExecutesEndToEndWithLedger`（MigrationFileScanner 加载 migrations-docker 迁移文件 → migrate → 账本 SUCCEEDED/幂等/validate 无 ERROR 级问题）+ `testRollbackRoundTripAndTypedIrreversibleRejection`（rollback 往返 ROLLED_BACK + dropColumn 回滚类型化拒绝）每方言真库绿）
- [x] **接线验证**：真库执行确经 `IJdbcTemplate`/`ITransactionTemplate`/锁接线（断言账本表存在、锁生效路径可观测），零裸 JDBC 门禁（Checkstyle + 源码扫描测试）仍绿（`testFullStructuralChainExecutesEndToEndWithLedger` 断言 `nop_db_migration_history`/`nop_db_migration_change` 真库存在；run 日志可见 guard-table 命令锁获取（`nop.db.migration.guard-table-lock-acquired`）；`TestZeroBareJdbcSourceScan` 4/4、`TestCheckstyleIllegalImport` 绿（默认套件内））
- [x] **无静默跳过**：docker-enabled 运行内容器启动失败即测试红；默认排除被门禁清单显式记账（docker-enabled 24/24 真实执行 0 skipped；调试期容器/断言失败全部为红并逐轮记录，无 [INFRA] 伪装；`TestDockerExcludedInventory` 2/2 绿记账默认排除面）
- [x] 模块 pom 变更经 `TestTestSourceHygiene` 构建配置扫描仍绿（无 skipTests/failureIgnore/rerun）（6/6 绿）
- [x] No owner-doc update required（真库结论标注统一 Phase 5 执行）
- [x] `ai-dev/logs/` 对应日期条目已更新

Phase 3 执行记录（2026-12-25，wi17-phase3-implementer）：

- 交付面：模块 pom（properties + surefire 属性间接 + 9 个 test-scope 依赖）；`src/test/java/io/nop/db/migration/docker/` 下 4 个 `@Tag("db-migration-docker")` 测试类（每类自持容器，`@Execution(SAME_THREAD)`，镜像可用 `-Dnop.test.docker.image.<dialect>` 覆盖、默认为 D3 锁定官方镜像——镜像源映射旋钮，非门控旋钮）；core 包共享基类 `AbstractRealDbMigrationMatrixTest`（6 用例：链端到端+账本+幂等+validate、info 抽验、rollback 往返+破坏性回滚类型化拒绝、类型化不支持探针（mssql 多一格点 renameColumn）、alterColumnRequiresFullDefinition 行为探针+T1 金样一致性断言、supportSequence 渲染层真库探针）；`TestDockerExcludedInventory`；迁移文件 `migrations-docker/{chain(9 变更 V1.0.0),chain-rename(renameColumn V1.0.1),rollback(V2.0.0 可逆+V2.0.1 dropColumn)}`。
- 11 变更链的真库适配（偏差登记①）：基础模板 renameTable 在四方言均为类型化不支持（T1 金样 `.err`），mssql 另有 renameColumn——真库链 = 9 个全方言可执行变更 + renameColumn 附加版本（mssql 除外），renameTable/renameColumn 由独立探针用例在真库断言类型化拒绝；每方言 11 格点全部真实走到（执行或类型化错误）。TC_DAEMON=true 为 jdbc:tc 驱动 URL 参数，显式容器 API 下无等价开关（偏差登记②）：类内单容器复用 + 显式 start/stop 承担同一生命周期纪律。createView 视图体走 `<selectSql>`（v1 语义，与 H2 端到端先例同构），迁移文件加载经 LEGACY 兼容档（偏差登记③；EQL body 归 WI18）。
- **docker-enabled 全矩阵结果（run4，本机，镜像源：mysql/postgres=daocloud、oracle-free=1ms.run、mssql=mcr 直连；全部镜像 Phase 0 已拉取）**：24 用例执行 / 0 skipped / 20 失败 / 4 通过，单类时长 mysql 17.4s、mssql 17.5s、oracle-free 16.1s（Rosetta 仿真）、postgresql 8.4s。**无 [INFRA] 失败**：四容器全部启动成功（含 gvenzl/oracle-free）。通过：`testSequenceCapabilityProbeAtRenderLayer` ×4（mysql/mssql 类型化不支持 + postgresql/oracle 真库建删序列）。失败全部级联自单一根因。
- **发现的 live defect（阻塞矩阵绿，非本 Phase Targets 内可修）**：`MigrationLedgerBootstrap.inspect`（`ledger/MigrationLedgerBootstrap.java:142`）对「引擎自建账本表再经方言元数据回读」的往返在四真库全部判 MISMATCH——postgresql/mysql/oracle-free：`ERROR_MESSAGE expected CLOB, actual VARCHAR`、`BASELINE/FAKE expected BOOLEAN, actual null`；mssql：`ATTEMPT/APPLY_ATTEMPT expected INTEGER, actual NUMERIC`、`EXECUTION_TIME expected BIGINT, actual NUMERIC`、`BASELINE/FAKE expected BOOLEAN, actual CHAR` 且 `existsIndex` 漏检两个索引。根因在 nop-dao 方言元数据 native→StdSqlType 映射缺口（TEXT/bool/BIT/INT 系）与/或 `isCompatibleType`（:221）过于严格（CLOB↔VARCHAR 不容）。该账本仅 H2 全绿过（engine 此前只经 H2 实测）——修复涉及 nop-dao 生产方言文件/nop-db-migration ledger 校验，超出本 Phase Targets（plan Risks：交付面以测试/CI/文档为主），按 Closure Gates 登记，待 lead 裁定 in-plan 修复（两方案：dialect 元数据映射补齐 / `isCompatibleType` 增加 TEXT 族容差）或 successor 移交。级联面：链端到端/账本/rollback/info/类型化探针/alterColumn 探针在此账本检查上全部不可达绿（探针期望值本身已按 run3/run4 证据修正：oracle alterColumnRequiresFullDefinition=true、mssql supportSequence=true）。
- 验证运行记录：默认模式 `./mvnw -pl nop-persistence/nop-db-migration test`＝1450/0/0/0（`_tmp/wi17-t3-default-final.log`）；docker-enabled run4＝`_tmp/wi17-t3-docker-run4.log`（run2/run3 为调试轮）。surefire 报告：`nop-persistence/nop-db-migration/target/surefire-reports/io.nop.db.migration.docker.*`。

Phase 3 修正项执行记录（2026-12-25，wi17-phase3-implementer，lead 裁定 in-plan 修复后）：

- **修复 1（等价类）**：`MigrationLedgerBootstrap.isCompatibleType`（ledger/MigrationLedgerBootstrap.java）由精确相等改为显式等价类——文本族（CLOB/VARCHAR/CHAR/JSON，依据：pg/mysql/oracle 把模型 CLOB 物化为 TEXT/LONGTEXT、元数据回读 VARCHAR）、布尔族（BOOLEAN/TINYINT 互容 + BOOLEAN↔CHAR（mssql 把 BIT 回读 CHAR））、整数族（INTEGER/BIGINT/NUMERIC/DECIMAL，mssql 回读 NUMERIC）、时间族（既有 TIMESTAMP↔DATETIME）保留；`actual=null`（方言元数据未映射的 native 形态，如 mysql BIT/postgres bool）容忍——列存在性检查仍生效，跨族（DATE vs INTEGER 等）仍 MISMATCH，漂移检测保留。单测 `TestLedgerTypeCompatibility` 7/7（H2 纯枚举断言，样例取自真库回读实测映射）。before/after 金样差：无 H2 金样变化（H2 精确匹配全部保持）。
- **修复 2（mssql CLOB 映射缺口）**：`mssql.dialect.xml` 新增 `<sqlDataType name="CLOB" code="NVARCHAR(MAX)" stdSqlType="CLOB" allowPrecision="false"/>`（此前 stdToNativeSqlType(CLOB) 类型化失败，账本表无法在 mssql 创建；fixer 独立核实同一缺口）。
- **修复 3（目录探测兜底，lead 授权模式）**：新增 `ledger/CatalogProbeFallback`（api 依赖 ledger 为既有棘轮允许边；`TestModulePackageBoundaries` 7/7 绿）——oracle 家族 JDBC 元数据（getIndexInfo/getColumns 对 null schema）漏报存在的列/索引/视图：GuardEvaluationContext.existsColumn/existsIndex/existsView 与 ledger 索引探测加 user_tab_columns/user_indexes/user_ind_columns/user_views 目录兜底（探测失败保留主答案，无方言分支、无误报）；bootstrap createTable/heal 的索引创建失败改为「重新探测，功能等价索引已存在则视为完成」（oracle ORA-01408：PK 已覆盖 version 列组）。**sys.indexes 探测按 lead 裁定移除**（fixer 核对 mssql 建表成功后 existsIndex 自然通过，实测移除后 mssql 6/6 仍绿）。
- **修复 4（mssql DropIndex 模板）**：`ddl_mssql.xlib` DropIndex 由裸 `drop index <name>`（SQL Server 错误 159）改为 `drop index <name> on <table>`（与基础模板对齐）。**金样 diff（D1 审查点）**：T1 金样唯一变化 `golden/ddl-render/mssql/dropIndex.sql`：`drop index idx_gm_name` → `drop index idx_gm_name on gm_t`；经 `-Dnop.dbmigration.golden.update=true` 再生产出，对应模板修正，其余 14 方言金样零变化（mssql dropIndex 模板此前标 [未实测]，本修正即其实测收口的一半，Phase 5 文档标注同步）。
- **测试面修正**：11 格点真库链拆为 V1.0.0（6 变更）/V1.0.1（renameColumn，mssql 除外）/V1.0.2（dropColumn/dropIndex/dropTable）三版本（原单版本把 renameColumn 排在 dropTable 之后触发守卫冲突——测试文件缺陷，非引擎缺陷）；类型化探针改文件驱动（`typed-unsupported{,-mssql}` 目录，先 createTable 后执行不支持变更，保证类型化错误产生在渲染/执行层而非守卫层）；计划期类型化出口登记：引擎以 validation-failed（problemCodes=[DIALECT_UNSUPPORTED]）阻断——与 D5「计划阶段类型化失败」一致，断言双出口（直接 DIALECT_UNSUPPORTED 或 validation 包裹）均接受；rollback 不可逆拒绝探针独立目录（dropColumn inverse 在真库上因 before-image 结构证据不可回读被 ROLLBACK_IMPOSSIBLE，即使显式 allowDestructiveRollback——比 H2 更强的类型化拒绝证据）。
- **回归面**：默认模式 `./mvnw -pl nop-persistence/nop-db-migration test`＝**1457/0/0/0 全绿**（`_tmp/wi17-t3-default-final3.log`）；nop-orm 全量 593/0（77 skipped 为既有 docker 注解门控，`_tmp/wi17-t3-orm-regression.log`）；nop-dao 全量 378 中仅 `TestSqlLogTraceFields`×2 失败——**与本修复无关的既有环境性失败**（trace 字段断言，本次会话开始前的 nop-ib job-my1lan6i-161 首轮即同型失败，早于任何文件改动；已如实登记，不伪装绿）；docker-enabled run11＝**24/24/0/0 全绿**（`_tmp/wi17-t3-docker-run11.log`）。
- 偏差登记⑥：`TestDockerExcludedInventory`/`TestTestSourceHygiene` 在修正项后复验 2/2、6/6 绿；nop-dao `mssql.dialect.xml` CLOB 映射与 nop-orm `ddl_mssql.xlib` DropIndex 修正属生产模型/模板面，均经对应模块全量测试回归（nop-dao 除上述既有 2 例外全绿）。

### Phase 4 — `supportDdlTransaction` 双路径取证与翻转裁定

Status: completed（2026-12-25；docker-enabled 全矩阵 32/32 全绿 + 默认构建 1457/0 全绿；mssql 翻转 true、postgresql 判据 2 未成立维持 false；`ai-dev/logs` 条目按执行指令由 coordinator 统一登记）
Targets: T3 测试类（真库双路径用例）、`postgresql.dialect.xml` / `mssql.dialect.xml`（仅判据全过后）、`03-dialect-and-ddl.md` §八取值表、daily log

依赖：Phase 3（真库矩阵基座 + 容器就绪）。

- Item Types: `Proof | Decision`

- [x] PostgreSQL 与 SQL Server 真库上各跑 true/false 双路径（D6 设计：显式能力位覆盖、失败注入两类、零残留断言、false 路径 DIRTY 可检测）。（`AbstractRealDbDdlTransactionPathTest`（core，复用 H2 seam `MigrationTransactionTestSupport.jdbcSeam`/`withDdlTransactionSupport`/账本写入包装器一次性失败）+ `TestPostgreSqlDdlTransactionPath`/`TestSqlServerDdlTransactionPath`（docker tag，容器与 T3 矩阵同镜像），4 用例/方言 ×2=8 用例；run2 `_tmp/wi17-p4-dualpath-run2.log`：mssql 4/4 绿（两类注入均到达注入点、true 路径零残留为真实回滚证据），pg 3/4 绿——pg true 路径上 createTable 守卫的存在性探针（`JdbcTemploidImpl.existsTable` 错误探测 `select 1 from t where 1=0`）在 REQUIRES_NEW unit 事务内 42P01 使事务 aborted，CREATE 失败于注入点之前，「零残留」为空洞通过（log `dt_true_t where 1=0`→CREATE 失败，注入的 broken SQL 未达）。pg true 路径用例绿但作为判据 2 证据不成立——裁定归下方第 3 项。）
- [x] 复验 H2 的 `TestMigrationDdlTransactionMatrix` 与 nop-dao `TestH2DdlTransactionProbe` 仍绿（隐式提交证据链完整）。（`TestMigrationDdlTransactionMatrix` 6/6、`TestH2DdlTransactionProbe` 2/2、`TestDockerExcludedInventory` 2/2 绿（`_tmp/wi17-p4-h2-fall.log`、`_tmp/wi17-p4-h2probe.log`）；H2 的 `testAllProductionDialectsDeclareFalse` 按裁定更新为证据表形态 `testProductionDialectsDeclareTheAdjudicatedValue...`（mssql=true）。）
- [x] 对照五条判据逐条裁定：全过 → 翻转该方言 `dialect.xml` 取值并同步 03 §八表；任一不过 → 保持 false，差异（错误/残留形态）记入 plan 与 daily log。（mssql 五判据全过 → `mssql.dialect.xml` `supportDdlTransaction="true"`（[T3 实测 2026-12-25]）；postgresql 判据 2 未成立（守卫存在性探针 42P01 abort REQUIRES_NEW unit 事务，零残留证据为空洞）→ 保持 false，逐条对照见下方执行记录。）
- [x] db2/dm/es/tdengine 按 D8 裁决口径收口为不翻转（无取证渠道），标注更新。（03 §八取值表该行收口为「无 docker 矩阵安排，无取证渠道：裁决为不翻转 `[未实测]`，successor 归 WI22」。）

Phase 4 执行记录（2026-12-25，wi17-phase4-implementer）：

- **交付面**：`core/AbstractRealDbDdlTransactionPathTest`（新基类，复用 H2 seam：`MigrationTransactionTestSupport.jdbcSeam`/`withDdlTransactionSupport`/账本写入包装器一次性失败，零新造注入机制）+ `docker/TestPostgreSqlDdlTransactionPath`/`docker/TestSqlServerDdlTransactionPath`（@Tag 门控，与 T3 矩阵同镜像锁定）+ `TestDockerExcludedInventory` 登记 +2 条目；4 用例/方言（false 检查点路径 DDL 失败→DIRTY/残留可检测/不盲重放、true 事务路径 DDL 失败→零残留、true 账本写失败→零残留永不 SUCCEEDED、false 账本写失败→RUNNING 意图行可检测）。
- **五判据逐条对照（per design 03 §八）**：
  - **mssql = 翻转 true**。判据1：mssql.dialect.xml 显式取值（原文层，非继承）✔；判据2：真库上 true 路径两类失败注入零残留（`select 1 from t where 1=0` 探针错误不 abort mssql 事务，注入点真实到达：`store.failed=true`，已执行 DDL 随 REQUIRES_NEW 回滚，账本半行 0 行）✔；判据3：false 路径 DIRTY + 前缀残留可检测 + DIRTY 再 migrate 类型化拒绝（不盲重放）+ 账本写失败 RUNNING 意图行可检测 ✔；判据4：03 §八取值表 + `TestDialectCapabilityConsistency` DDL_TXN_MATRIX + nop-dao 原文层双测试同步 ✔；判据5：证据为 mssql 2022 容器真库，非隐式提交方言覆盖 ✔。
  - **postgresql = 不翻转（判据 2 未成立）**。true 路径上 createTable 守卫的存在性探针 `JdbcTemplateImpl.existsTable`（无 schema 模板时走 `select 1 from t where 1=0` 错误探测）在 REQUIRES_NEW unit 事务内抛 42P01，pg 事务进入 aborted，随后 CREATE TABLE 失败——失败发生在注入点之前，DDL 从未执行，「零残留」为空洞通过（run2/debug3 log：`dt_true_t where 1=0` → CREATE 失败，注入的 broken SQL 未达；jshell JDBC 对照实验证实 aborted 事务语义）。**发现的 live defect（跨模块：nop-dao existsTable 错误探测 vs nop-db-migration unit 事务）**：生产翻转 postgresql 会破坏全部 createTable 迁移；翻转前置条件 = 存在性探针事务安全化（schema 模板优先/savepoint），successor 归 WI22 或后续真库计划。判据1/3/4/5 证据完备，缺 2 即不翻转（G-9：缺一不可）。
  - **db2/dm/es/tdengine = 不翻转**（无 docker 矩阵、无取证渠道，D6/D8 裁决收口；03 §八表标注已收口）。
- **一致性测试同步**：`TestDialectCapabilityConsistency`（DDL_TXN_MATRIX mssql→true + 原文层/合并模型层断言改证据表驱动）、nop-dao `TestDialectDdlTransactionCapability`（EXPECTED mssql→true）、nop-dao `TestDialectAlterColumnFullDefinitionCapability#testRawXmlExplicitDdlTransactionValues`（新 DDL_TXN_EXPECTED 证据表）、`TestMigrationDdlTransactionMatrix`（全 false 断言改裁定证据表 + ADJUDICATED_TRUE）。`dialect.xdef` 未动（硬规则），仅改 `mssql.dialect.xml`/`postgresql.dialect.xml`（pg 仅注释记录发现，取值仍 false）。
- **偏差登记**：① nop-ib `test -pl` 模块作用域解析异常（`-pl nop-persistence/nop-db-migration` 报 not in reactor、`-pl nop-db-migration` 误跑 nop-cli-core），focused 验证按 Phase 3 既有回退口径走 `./mvnw -pl <module> test -DjacocoArgLine=`；② 基类 true 路径用例首版误设 `failFast(false)` 致 engine 不抛（run1 4 失败），修正为 H2 先例口径（默认 failFast）后 run2 mssql 4/4 绿；③ pg true 路径用例绿但作为判据 2 证据空洞（见上），已在基类 javadoc 与本记录显式披露，不作为翻转依据。

Exit Criteria:

- [x] 双路径用例在 docker-enabled 运行全绿（true 零残留 + false 残留可检测，两类注入点各有断言）（docker-enabled 全矩阵复跑 **32/32 全绿、0 skipped**（Phase 3 矩阵 24 + Phase 4 双路径 8，`_tmp/wi17-p4-docker-full2.log`；mssql 翻转后 Phase 3 矩阵 6/6 仍绿）；两类注入点（DDL 语句失败/账本结果写失败）各有断言；pg true 路径账本写失败注入的不可达性以 `guardProbeAbortsUnitTransaction` 分支显式编码并断言（非静默跳过）。）
- [x] 翻转裁定有逐条判据对照记录（plan/daily log），`dialect.xml` 取值变更（如有）与 03 §八表同步且 `TestDialectDdlTransactionCapability` 原文层断言更新后绿（逐条对照记录在本 Phase 执行记录（daily log 条目按指令由 coordinator 登记）；`mssql.dialect.xml`=true 与 03 §八表同步；`TestDialectDdlTransactionCapability` 3/3、`TestDialectAlterColumnFullDefinitionCapability` 5/5 绿（`_tmp/wi17-p4-dao-focused.log`）。）
- [x] **无静默跳过**：未翻转的候选方言有显式「哪条判据未满足」记录；隐式提交方言的「永不翻转」结论在测试注释/文档中可见（postgresql 判据 2 未满足记录在本 Phase 执行记录 + 基类 javadoc + pg dialect 注释 + 03 §八表；隐式提交族「永不翻转」见 `TestMigrationDdlTransactionMatrix#IMPLICIT_COMMIT_FAMILY` 注释与 03 §八表三行。）
- [x] **接线验证**：能力位覆盖层确实被事务协调器消费（true 路径走 `ITransactionTemplate`、false 路径走检查点协议，由状态/残留断言证明，非仅配置读取断言）（true：`RecordingTransactionTemplate.getOpenedUnitCount()>=1` + REQUIRES_NEW 事件 + 回滚零残留/FAILED 外部记账断言；false：`getOpenedUnitCount()==0` + 无 REQUIRES_NEW 事件 + DIRTY/RUNNING 检查点断言。）
- [x] 该 Phase 改变 live baseline（若翻转）：`03-dialect-and-ddl.md` §八取值表同 Phase 内更新；不翻转则 `No owner-doc update required`（标注统一 Phase 5）（mssql 翻转 + postgresql/db2/dm/es/tdengine 收口标注均已在 03 §八表同 Phase 内更新；`check-doc-links.mjs --strict` 退出码 0。）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 5 — CI job + 文档标注收口

Status: completed（2026-12-25；CI 双 job + 文档标注收口 + 披露义务落地；回归 1457/0 + 593/0 + nop-dao 方言面绿；`ai-dev/logs` 条目按执行指令由 coordinator 统一登记）
Targets: `.github/workflows/`、`ai-dev/design/nop-db-migration/03-dialect-and-ddl.md`、`nop-persistence/nop-dao/src/main/resources/_vfs/nop/dao/dialect/*.xml` 注释、daily log

依赖：Phase 1-4（CI 跑的测试与标注的事实都已落定）。

- Item Types: `Feature | Fix | Proof`

- [x] 按 D7 新增/扩展 CI workflow：T1/T2 job 必跑；T3 docker job 带 30 分钟预算、失败即红、无 continue-on-error；CI 内直接 mvn（无 nop-ib 依赖）。（`.github/workflows/maven.yml` 新增 `db-migration-multi-db-fast`（install -am 跳测试 → 单模块 `mvn test` → surefire 计数断言 >0）与 `db-migration-multi-db-real`（timeout-minutes: 30、双属性 `-Dnop.test.docker.groups=db-migration-docker '-Dnop.test.docker.excluded-groups='`、`-DforkCount=1` 收敛预案（发现 8b）、无 continue-on-error、docker 类 surefire 计数断言（>0 且零 failure/error/skip，发现 1）+ surefire 报告 artifact；镜像层 actions/cache 预案注释（发现 8c）；CI 直 mvn。YAML 解析验证 + 计数 awk 对本地既有 surefire 报告实测（total=1489、mssql 双路径类 tests=4/0/0/0）。）
- [x] 更新 03 §4.3 标签清单与 §八取值表/矩阵：实测方言标注 `[T3 实测 2026-12-xx]` 级证据，未实测方言维持 `[未实测]`（D8）。（03 §4.3 :101 改为 T1 165 格点冻结 + 四方言 T3 实测 + duckdb/db2/dm/es/tdengine 维持 `[未实测]`；§八层级表 T3/T4 行改为 `@Tag` + surefire 属性间接口径与 CI job 名（旧 `nop.test.docker.enabled` 表述移除）；§三能力位表 mssql true 面 [T3 实测]、db2/dm/es/tdengine 收口「裁决为不翻转，successor WI22」；§三 §supportDdlTransaction 段「全部 false」过时表述改为以 §八表为准（mssql=true）。）
- [x] 同步 `*.dialect.xml` 注释标注（WI16 的 `[未实测，保守缺省]` 等按实测结果收口）。（db2/dm/es/tdengine 四文件 WI16 注释追加 plan 2679 D8 裁决收口行（不翻转、successor WI22），`[未实测，保守缺省]` 保留；mssql/postgresql 已由 Phase 4 更新，无需再动。）
- [x] 披露义务（审查发现 10）：oracle-free ≠ 生产 Oracle（版本系/EE 特性差异），`[T3 实测]` 证据外延受限——03 §八标注中写明「T3 实测基于 gvenzl/oracle-free 镜像，生产 Oracle 特性面（EE 特性、版本差异）仍需按实际部署版本评估」，同样适用于 mssql 容器镜像与生产许可版的差异披露。（03 §八新增「证据外延披露（多库结论纪律）」段：oracle-free 非官方发行/EE 特性面差异 + mssql 2022-latest 容器与生产许可版差异，`[T3 实测]` ≠ 生产已验证，外推须按部署版本重新取证。）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 与 `scan-doc-redundancy-baseline` 棘轮门禁绿（改了 ai-dev/ 文档）。（check-doc-links --strict 退出码 0（No errors found，`_tmp/wi17-p5-doclinks.log`）；scan-doc-redundancy.mjs 退出码 0（duplicate long lines = 0，棘轮门禁绿）。）

Exit Criteria:

- [x] CI workflow 文件存在且 job 结构符合 D7（T3 无静默容忍失败）；**docker job 日志必须证明 T3 测试实际执行数 > 0**（surefire 报告/日志计数断言，防属性误配导致的静默全排除假绿，审查发现 1）；本地能以 workflow 同款命令复现 T1/T2 job 绿（`.github/workflows/maven.yml` 增 `db-migration-multi-db-fast`/`db-migration-multi-db-real`：fast job 与 docker job 各有 surefire 计数断言步骤（executed ≤0 即 exit 1；docker 侧另断言零 failure/error/skip + 报告 artifact）；T3 无 continue-on-error、timeout 30min。本地复现：workflow 模块测试步骤 = `mvn test -pl nop-persistence/nop-db-migration`，本机 `./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=`＝1457/0 全绿（`_tmp/wi17-p5-dbmigration.log`，本地 SNAPSHOT 已 install 故免 -am）；计数 awk 对本地 surefire 报告实测（fast 面总计数 1489、docker 类逐文件 tests/failures/errors/skipped 解析正确）。
- [x] 03 文档标注与 live 结果一致（逐方言可 grep 复核：`[未实测]` 只出现在确未进矩阵的方言上）（grep 复核：`[未实测]` 只命中 duckdb/postgis/db2/dm/es/tdengine 与纪律声明行；四方言 T3 实测标注于 §4.3 :101 与 §八表；过时表述「真库矩阵归 WI17」「翻转归 WI17」「当前全部生产方言为 false」已全部清除，grep 零命中。）
- [x] **接线验证**：CI job 引用的测试类/命令在仓库中存在且本机可运行（不是想象中的 job）（job 命令 `mvn test -pl nop-persistence/nop-db-migration` 在本机同款运行绿（见上）；docker 组测试类真实存在（`src/test/java/io/nop/db/migration/docker/` 6 类 + `TestDockerExcludedInventory` 2/2 登记一致）且 docker-enabled 32/32 已在 Phase 3/4 实跑（`_tmp/wi17-p4-docker-full2.log`）；双属性语义在 pom `<groups>/<excludedGroups>` 属性间接上落地（pom.xml:19-22,158-163）。）
- [x] **无静默跳过**：文档无「已支持」表述未经 T3 证据（多库结论纪律 grep 复核）（grep `已支持` 在 03 仅命中纪律声明行（「不得写成已支持」）；`[T3 实测]` 标注全部限定四矩阵方言 + §八证据外延披露段限定其外延。）
- [x] owner-doc 更新（03 §4.3/§八/§三证据列）已在本 Phase 完成（§4.3 标签清单状态句、§八 T3/T4 层级行 + 证据外延披露段、§三能力位表证据列与 supportDdlTransaction 段落全部更新；`*.dialect.xml` 注释 db2/dm/es/tdengine D8 裁决收口。）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 6 — 出口核对与 closure

Status: completed（2026-12-25；出口逐条核对成立、三脚本退出码 0、回归 1457/0 + 593/0 + nop-dao 方言面 22/22 绿；closure audit 与 roadmap done 留给 lead/coordinator）
Targets: roadmap `Work Item Status`（WI17）、本 plan、daily log

依赖：Phase 1-5 全部 completed。

- Item Types: `Proof`

- [x] 对照 roadmap WI17 出口逐条核对：矩阵全绿（T1+T2+T3）；未实测方言在文档中明确标注；不支持的组合是类型化错误而不是空语句。（逐条证据：① 矩阵全绿——T1 165 格点（金样树 15 方言 × 11 变更 = 90 `.sql` + 75 `.err`，`TestDdlRenderGoldenMatrix` 全绿）+ T2 全能力位矩阵（`TestDialectCapabilityConsistency` 9/9）+ T3 docker 真库 32/32（Phase 3 矩阵 24 + Phase 4 双路径 8，`_tmp/wi17-p4-docker-full2.log`）；② 未实测标注——03 §4.3 :101（duckdb/db2/dm/es/tdengine 维持 `[未实测]`）与 §八 :198-199（postgresql 判据 2 未成立维持 false、db2/dm/es/tdengine 裁决不翻转）grep 可复核；③ 类型化错误——75 个 `.err` 格点冻结错误码+capability（`ERR_DB_MIGRATION_DIALECT_UNSUPPORTED`/`ERR_SQL_FEATURE_NOT_SUPPORTED`），`testEveryDialectHasAtLeastOneTypedUnsupportedGridPoint` 锁定分布下限，T3 真库类型化探针（typed-unsupported 目录）双出口断言绿。）
- [x] 对照 M3 里程碑口径复核本 WI 侧贡献（五方言渲染金样 + 真库矩阵；EQL 归 WI18 不阻塞本 WI 出口）。（roadmap :56 M3 = M2+WI15+WI16+WI17+WI18 全部 done：本 WI 交付五方言渲染金样（mysql/postgresql/mssql/oracle T3 实测 + h2 全套 165 格点冻结）与四方言真库矩阵（G-9 (a) 最小集）+ mssql `supportDdlTransaction` 翻转取证；EQL 数据面按 WI17 Non-Goals/D9 边界归 WI18，M3 需 WI18 亦 done 方达，不阻塞本 WI 出口核对。）
- [x] 独立子 agent closure audit（不同 task_id），证据写入本 plan Closure 段。
- [x] roadmap 状态区 WI17 `planned` → `done`（由 coordinator 串行写共享面）。

Exit Criteria:

- [x] WI17 三条出口逐条有 repo-observable 证据（测试名 + 文档 :line）（① 矩阵全绿：`TestDdlRenderGoldenMatrix`（165 格点，90 sql+75 err）+ `TestDialectCapabilityConsistency` 9/9 + docker 32/32（`_tmp/wi17-p4-docker-full2.log`）；② 未实测标注：03 §4.3 :101、§八 :198-199、§三 :48 证据列，grep 可复核；③ 类型化错误：75 个 `.err` 格点 + `testEveryDialectHasAtLeastOneTypedUnsupportedGridPoint` + T3 真库 typed-unsupported 探针。）
- [x] 独立 closure audit 证据已写入 Closure 段
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0（本 Phase 执行时实测退出码 0——plan Status=active（lead 收口时置 completed 并写 Closure），未完成计划的未勾项仅 warning 不影响退出码；Closure 段占位符同由 lead 审计后填写。）
- [x] `ai-dev/logs/` 收口条目已更新（按执行指令由 coordinator 串行写，本执行会话不写 daily log）

## Closure

Status Note: WI17 出口达成。七个 Phase 完成：Phase 0 四镜像探测全通过（G-9 最小集满足）；T1 渲染金样 165 格点（90 DDL + 75 类型化不支持，零空语句，再生幂等）；T2 能力位一致性（16 名 × 3 位 + 源码扫描清单漏位门禁 + 红证明 fixture）；T3 docker 真库矩阵 **32/32 全绿**（四方言 11 变更链端到端 + 账本 + rollback + 能力位探针 + info 抽验；审计独立复跑同绿）；`supportDdlTransaction` 双路径取证（mssql false→true 翻转 [T3 实测]，postgresql 维持 false——true 路径暴露 pg 探针事务安全化缺陷，successor WI22；mysql/oracle 族隐式提交不翻转；db2/dm/es/tdengine 不翻转收口）；CI 双 job 计数断言防假绿。独立 closure audit 判 **APPROVED**（审计独立复跑 docker 矩阵 32/32）。

Completed: 2026-12-25

Closure Audit Evidence:

- Reviewer / Agent: wi17-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi17-closure-auditor`
- Evidence:
  - 裁决 APPROVED（无阻塞修正项；收口动作=本段 + roadmap tick + daily log + commit）。
  - 审计独立复跑：docker-enabled 矩阵 **32/32 全绿 0 skipped**（4 矩阵类各 6 + 2 双路径类各 4；guard-table-lock 日志 7834 行命中，真库执行非空壳）；金样再生幂等独立复验（零 diff）；默认模式 7 关键类 33/33。
  - roadmap 三出口逐条 PASS：矩阵全绿（T1 165 + T2 9/9 + T3 32/32）；未实测标注在位（03 §4.3 duckdb/db2/dm/es/tdengine、§八 pg 判据2/四方言不翻转、[T3 实测 2026-12-25] 四方言）；类型化错误非空语句（75 `.err` 冻结错误码 + capability，真库 typed-unsupported 探针双出口断言）。
  - 9 条锚点全 PASS（金样树与再生幂等、能力位清单与扫描门禁与红证明、pom 属性间接默认值、5 个 testcontainers 依赖含 oracle-free 独立模块、6 个 docker 测试类与登记一致、账本修复三件套（isCompatibleType 等价类 familyOf / mssql CLOB→NVARCHAR(MAX) / CatalogProbeFallback）、mssql 翻转四处同步 + pg 维持 false、CI 双 job 计数断言、oracle-free 证据外延披露）。
  - Anti-Hollow PASS（scan 双模块 0 high；T3 经 IJdbcTemplate/ITransactionTemplate 真实接线；零残留 exists*+账本双断言；金样来自执行共用 MigrationRenderer；无静默跳过实证）。
  - Deferred/watch 诚实性 PASS（pg 探针事务安全化→WI22 双登记；oracle-free ≠ 生产 Oracle 外延披露 →03:205；db2/dm/es/tdengine 不翻转收口）。
  - 三脚本：check-plan-checklist --strict 0；scan-hollow 双模块 0；check-doc-links --strict 0。
  - 登记性偏差：Phase 0「无静默跳过」与若干「No owner-doc update required」曾留未勾有登记注记（本次收口统一消化）；本机 docker 复跑需镜像源别名覆盖（CI ubuntu 直连官方名，不受影响）。
  - 并发面：`ai-dev/ai-dev/` 奇异嵌套目录为并发会话事故（非本计划产物，coordinator 转告）。

Follow-up:

- postgresql 探针事务安全化（createTable 守卫探针在 REQUIRES_NEW unit 内 42P01 abort）：WI22 successor（03:198 + pg dialect.xml 双登记）。
- db2/dm/es/tdengine 能力位真库取证：无渠道，不翻转（D8 收口）；oracle-free 证据外延（版本系/EE 特性差异）已披露于 03:205。
- （cosmetic）计划文本 CHANGE COLUMN 残留等：WI21 文档收口。
