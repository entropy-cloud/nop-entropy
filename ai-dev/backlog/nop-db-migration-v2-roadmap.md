# nop-db-migration v2 路线图

> **设计来源（规范性）**：[ai-dev/design/nop-db-migration](../design/nop-db-migration/README.md)
> **本图目标**：把“方言中立、可逆、可恢复、模型驱动”的迁移引擎从设计推进到可生产使用的完整能力面，并在结构上超过 Flyway / Liquibase 的恢复与可逆语义。
> **本图不替代**旧版 `nop-db-migration-roadmap.md` 中仍有效的审计遗留项：旧图是过程记录，本图是目标架构的当前路线；两者的残留项在 WI0 对齐，旧图在 WI21 收口。

## Status values

合法 token 为 `todo` / `ready` / `planned` / `done`。流转：draft review 通过 → `todo` 改 `planned`；独立 closure audit 通过 → `planned` 改 `done`（不得提前）。

## Current Baseline

> **HEAD 快照，时效性内容**。WI0 负责在下笔任何计划前重新锚定；本表不是规范性设计。

| 项 | HEAD 实测 |
|---|---|
| 模块与测试 | `nop-persistence/nop-db-migration`：113 个 main Java 文件（11,689 行）、13 个测试类 + 1 个基类（113 个 `@Test`）；测试全部 H2；无 CI 引用 |
| 公共 API | `MigrationEngine` 只有 `migrate` / `rollback` / `register*` |
| 入口与调用方 | 另有 `nop-runner/nop-cli-core/pom.xml:102` 依赖该模块（`CliGenMigrationCommand`）；`DbMigrationInitializer.initialize()` 为空并经 `META-INF/services` 注册；无生产调用方（CLI 依赖只用于 `gen-migration` 生成器）；`nop-cli` 无执行/诊断子命令（`gen-migration` 的 CLI 注册为工作区未提交改动） |
| 事务与锁 | main 代码零事务；整轮迁移无互斥锁；`MigrationHistoryManager` 只对历史表 DDL 与按版本写记录加守卫锁 |
| 账本 | 手写 8 列历史表（`version` 主键、无 `error_message`）与 `app.orm.xml` 的另一份定义并存 |
| 回滚 | 只执行显式 `<rollback>` 块；`generateRollbackSql` 在 main 代码零调用 |
| 迁移模型 | `migration.xdef` 543 行；16 个 executor；5 个 precondition checker；`sql` / `where` / `selectSql` 为字符串；`executeMark` 有声明无执行器 |
| 方言 | `DdlSyntax` 按 `dialect.getName()` 硬编码族；executor 只消费少数 `IDialect` 方法 |

## Work Item Status

> **全文件唯一的动态状态区。更新状态只改这里。**
> 格式约束：状态必须是该行最后一个反引号 token。

- **WI0** HEAD 基线复核 + 兼容资产清单 + 门裁决输入底账: `done`
- **WI1** 迁移模型 v2 契约（语义变更、类型化缺省值、EQL 视图/谓词、`eql` 变更、删除 `executeMark`、校验和策略、回滚契约）: `done`
- **WI2** 账本 ORM 模型 + 自愈引导 + 语义校验和算法族 + 状态机/fencing: `done`
- **WI3** 迁移 SDK 门面 + 零裸 JDBC 强制（Checkstyle + 源码扫描测试）: `done`
- **WI4** 整轮互斥锁接入（`IResourceLockManager` + 回退 + 超时/租约）: `done`
- **WI5** 事务协调器（nop-dao）+ `supportDdlTransaction` 能力位 + 非事务降级协议: `done`
- **WI6** 渲染器 + 变更处理器 SPI + 守卫派生 + 重放分类: `done`
- **WI7** 检查点账本协议 + 崩溃恢复 + DIRTY 判定 + 恢复决策表: `done`
- **WI8** 失败处置 + 补偿框架 + repair 决策入口: `done`
- **WI9** 入口接线（启动 bean / 编程 API / 配置）+ schema owner 共存开关: `done`
- **WI10** 并发/崩溃测试套件 + H2 端到端 + 架构约束测试: `done`
- **WI11** 逆变更注册表 + before-image 捕获 + `rollback` 命令与回滚账本: `done`
- **WI12** 前置条件 v2（嵌套、`onFail` 四值、`MARK_RAN`、`eqlCheck`、未知类型响亮失败）: `done`
- **WI13** `validate` / `info` / `baseline` / out-of-order / `repair` / fake: `done`
- **WI14** `plan` / dry-run / SQL 预览 / JSON 输出（与执行共用渲染器）: `done`
- **WI15** nop-orm DDL 输入模型 + 迁移模型适配 + 缺失 xlib 标签（视图/改名/序列/外键/唯一键）: `done`
- **WI16** 方言能力面清理：消灭名字分支、补齐能力位、不支持能力响亮失败: `done`
- **WI17** 多库验证：渲染金样 + 能力一致性 + docker 真库矩阵 + CI: `done`
- **WI18** EQL 数据面：`eql` 变更、EQL 谓词、视图体、ORM 执行路径（`eqlCheck` 由 WI12 交付，本 WI 共享同一 EQL seam）: `done`
- **WI19** 模型驱动闭环：diff SPI + CLI `generate` + 漂移检查器 + “生成→执行→再 diff 为空”端到端: `done`
- **WI20** 可观测性与审计：事件 SPI、指标、日志字段、危险操作审计: `done`
- **WI21** 文档与迁移：`docs-for-ai` owner doc、旧资产迁移指南、fixture 清理、旧路线图收口: `done`
- **WI22** 加固与收口：性能、安全审查、多 querySpace、全量回归、独立 closure audit: `done`
- ★ **里程碑：M1 可信执行**（WI0 + WI1 + WI2 + WI3 + WI4 + WI5 + WI6 + WI7 + WI8 + WI9 + WI10 全部 done）: `done`
- ★ **里程碑：M2 可逆可诊断**（M1 + WI11 + WI12 + WI13 + WI14 全部 done）: `done`
- ★ **里程碑：M3 方言中立与 EQL**（M2 + WI15 + WI16 + WI17 + WI18 全部 done）: `done`
- ★ **里程碑：M4 闭环产品化**（M3 + WI19 + WI20 + WI21 + WI22 全部 done）: `done`

## 决策门（Gate）

> **Gate 是硬阻塞**：门未裁决，对应 WI 不得进入 `planned`。AI 不得自行假定。
> 每个门的“建议”是设计文档给出的推荐，不是裁决。

| Gate | 待裁决问题 | 选项与建议 | 阻塞 WI | 裁决人 | 裁决 |
|---|---|---|---|---|---|
| **G-1 账本归属与形态** | 账本 schema 由 ORM 模型拥有还是手写 DDL？一张表还是 history + change 两张？ | (a) ORM 模型 + 两张表（建议）：单一事实、可自愈、变更级检查点；(b) 单表 + progress JSON：引导更简单但不可查询；(c) 手写 DDL：拒绝，双定义必然漂移 | WI2、WI7、WI13 | 平台负责人 | (a) 已裁决 2026-12-21 |
| **G-2 锁载体** | 整轮迁移锁用 `IResourceLockManager` 还是自建守卫表/咨询锁？ | (a) `IResourceLockManager` 主路径 + 方言模板化、带租约的守卫表回退（建议）：引擎负责续期；(b) 只用守卫表：无 nop-sys 依赖但需自管续期与过期；(c) 只进程内：多副本无效 | WI4、WI9 | 平台负责人 | (a) 已裁决 2026-12-21 |
| **G-3 非事务 DDL 降级** | 方言不支持 DDL 事务时，失败迁移如何处置？ | (a) 检查点 + 成功前缀补偿 + 否则 DIRTY（建议）；(b) 只检查点，不补偿；(c) 假装事务并提示恢复备份（拒绝） | WI5、WI7、WI8、WI11 | 平台负责人 | (a) 已裁决 2026-12-21 |
| **G-4 EQL 边界** | EQL 用在哪些位置？数据变更是否只允许 EQL？ | (a) DML/视图体/谓词/只读检查四处（建议）；(b) 仅查询类；(c) 允许把 DDL 文本塞进 EQL（拒绝，文法不支持） | WI1、WI6、WI12、WI18 | 产品负责人 | (a) 已裁决 2026-12-21 |
| **G-5 schema owner 共存** | 迁移、dbtool auto-upgrade、ORM schema init 如何共存？ | (a) 每 querySpace 单一 owner，新配置 `nop.orm.schema-owner`（建议）；(b) 允许有序组合，需显式 `ioc:after` 并承担重复 ALTER；(c) 维持当前无序共存（拒绝） | WI9、WI19 | 产品负责人 / 平台负责人 | (a) 已裁决 2026-12-21 |
| **G-6 兼容策略** | 既有 `migration.xdef` 资产如何对待？ | (a) strict 缺省 + 按 location 显式 legacy 档（建议）；(b) 自动改写旧文件（语义无法无损转换，不建议）；(c) 直接破坏式 v2（会静默失效，拒绝） | WI1、WI13、WI21 | 产品负责人 | (a) 已裁决 2026-12-21 |
| **G-7 DDL 模板与 diff 的归属** | DDL 模板放 nop-orm 还是 db-migration？`generate` 放哪层？ | (a) 模板归 nop-orm 共享 xlib，`generate` 由 CLI 层组合 `OrmDbDiffer`（建议）：单一 DDL 事实、核心不反向依赖 dbtool；(b) 模板复制进 db-migration：会产生两套方言事实；(c) db-migration 直接依赖 dbtool：模块方向固化错误 | WI15、WI16、WI19 | 平台负责人 | (a) 已裁决 2026-12-21 |
| **G-8 破坏性回滚与 before-image** | 何时允许自动执行丢数据的逆操作？before-image 缺省捕获范围？ | (a) 缺省捕获破坏性变更、回滚需 `allow-destructive-rollback`（建议）；(b) 永不捕获：回滚只能恢复结构；(c) 全部捕获：容量与敏感数据风险 | WI8、WI11、WI22 | 产品负责人 / 安全负责人 | (a) 已裁决 2026-12-21 |
| **G-9 多库矩阵与零 JDBC 证明** | 真库矩阵覆盖哪些方言？零 JDBC 用什么门禁？ | (a) H2 必跑 + MySQL/PostgreSQL/Oracle/SQL Server docker 门控；Checkstyle + 源码扫描测试双门禁（建议）；(b) 只 H2：多库结论不可写；(c) 只靠人工审查：不可持续。**能力位取值纪律**：`supportDdlTransaction` 等只有在对应真库 T3 通过后才可置 true，缺省 false；T3 必须用测试覆盖分别验证 true/false 两条路径（能力位可测试覆盖），并给出翻转判据。 | WI3、WI10、WI17、WI22 | 平台负责人 | (a) 已裁决 2026-12-21 |

> **裁决状态（2026-12-21）**：G-1..G-9 已由用户在本会话中全部裁决为选项 (a)（见各行「裁决」列；裁决人角色见「裁决人」列）。门裁决输入底账见 `ai-dev/plans/2657-wi0-db-migration-v2-baseline-compat-gate-evidence.md`。升级 marker 控制表 `nop_db_migration_ledger_upgrade` 是升级机制表，不属于 G-1 的 history + change 两张账本数据表。裁决后各门不再阻塞对应 WI 进入 `planned`。

## 依赖与门控矩阵

| WI | 交付（摘要） | 依赖 | 门 | Protected Area |
|---|---|---|---|---|
| WI0 | HEAD 复核、兼容资产清单、证据底账 | — | 全部门输入 | 否 |
| WI1 | `migration.xdef` v2 契约 | WI0 | G-4、G-6 | **是**：nop-xdefs 公共契约 + `_gen`，plan-first |
| WI2 | 账本 ORM 模型、引导/自愈、校验和、状态机 | WI0、WI1 | G-1 | **是**：`model/*.orm.xml`，plan-first |
| WI3 | SDK 门面、零裸 JDBC 门禁 | WI2 | G-9 | 否（模块内） |
| WI4 | 整轮锁接入 | WI2 | G-2 | 否（经接口注入） |
| WI5 | 事务协调、DDL 事务能力位、降级协议 | WI2、WI4 | G-3 | **是**：`dialect.xdef` + `_gen`，plan-first |
| WI6 | 渲染器、变更处理器、守卫、重放分类 | WI1、WI3 | G-4 | 否（模块内） |
| WI7 | 检查点协议、崩溃恢复、DIRTY | WI2、WI5、WI6 | G-1、G-3 | 否 |
| WI8 | 失败处置、补偿框架、repair 决策 | WI7 | G-3、G-8 | 否 |
| WI9 | 启动/API/CLI 入口、共存开关 | WI4、WI5、WI7 | G-2、G-5 | **是**：`nop-cli-core` 公共 CLI 契约，plan-first |
| WI10 | 并发/崩溃测试、H2 端到端、架构测试 | WI4、WI5、WI6、WI7、WI8 | G-9 | 否 |
| WI11 | 逆注册表、before-image、rollback | WI6、WI8 | G-3、G-8 | 是（账本 ORM，plan-first） |
| WI12 | 前置条件 v2 | WI1、WI6 | G-4 | 是（nop-xdefs 公共契约 + `_gen`，plan-first） |
| WI13 | validate/info/baseline/out-of-order/repair/fake | WI2、WI9 | G-1、G-6 | 是（`nop-cli-core` 公共 CLI 契约，plan-first） |
| WI14 | plan/dry-run/SQL 预览/JSON | WI6、WI9 | — | 否 |
| WI15 | nop-orm DDL 输入模型、适配、缺失标签 | WI6 | G-7 | **是**：nop-orm DDL API/xlib，plan-first |
| WI16 | 方言能力清理、能力位、响亮失败 | WI15 | G-7 | **是**：`dialect.xdef` + `_gen`，plan-first |
| WI17 | 多库验证与 CI | WI15、WI16 | G-9 | 否 |
| WI18 | EQL 数据面与 ORM 执行路径 | WI3、WI6 | G-4 | 否 |
| WI19 | diff SPI、`generate`、漂移检查、闭环端到端 | WI15、WI18 | G-5、G-7 | 条件式：若改 `nop-dbtool` 公共 API 则 plan-first |
| WI20 | 事件、指标、审计 | WI9、WI13 | — | 否 |
| WI21 | owner doc、迁移指南、fixture 清理、旧图收口 | WI13、WI14、WI17、WI19 | G-6 | 否 |
| WI22 | 性能、安全、多 querySpace、回归、closure audit | 全部 | G-8、G-9 | 否 |

## 依赖图（Mermaid）

```mermaid
flowchart TD
    G1{{G-1 账本}} --> WI2
    G1 --> WI7
    G1 --> WI13
    G2{{G-2 锁载体}} --> WI4
    G2 --> WI9
    G3{{G-3 非事务降级}} --> WI5
    G3 --> WI11
    G3 --> WI7
    G3 --> WI8
    G4{{G-4 EQL 边界}} --> WI1
    G4 --> WI6
    G4 --> WI12
    G4 --> WI18
    G5{{G-5 schema owner}} --> WI9
    G5 --> WI19
    G6{{G-6 兼容}} --> WI1
    G6 --> WI13
    G6 --> WI21
    G7{{G-7 DDL 模板与 diff 归属}} --> WI15
    G7 --> WI16
    G7 --> WI19
    G8{{G-8 破坏性回滚}} --> WI8
    G8 --> WI11
    G8 --> WI22
    G9{{G-9 多库与零 JDBC}} --> WI3
    G9 --> WI10
    G9 --> WI17
    G9 --> WI22

    WI0 --> WI1
    WI0 --> WI2
    WI1 --> WI2
    WI1 --> WI6
    WI1 --> WI12
    WI2 --> WI3
    WI2 --> WI4
    WI2 --> WI5
    WI2 --> WI7
    WI2 --> WI13
    WI3 --> WI6
    WI3 --> WI18
    WI4 --> WI5
    WI4 --> WI9
    WI4 --> WI10
    WI5 --> WI7
    WI5 --> WI9
    WI5 --> WI10
    WI6 --> WI7
    WI6 --> WI8
    WI6 --> WI10
    WI6 --> WI11
    WI6 --> WI14
    WI6 --> WI15
    WI6 --> WI12
    WI6 --> WI18
    WI7 --> WI8
    WI7 --> WI9
    WI7 --> WI10
    WI8 --> WI10
    WI8 --> WI11
    WI9 --> WI13
    WI9 --> WI14
    WI9 --> WI20
    WI10 --> M1
    WI11 --> M2
    WI12 --> M2
    WI13 --> M2
    WI14 --> M2
    WI15 --> WI16
    WI15 --> WI17
    WI15 --> WI19
    WI16 --> WI17
    WI17 --> M3
    WI18 --> M3
    WI19 --> M4
    WI20 --> M4
    WI21 --> M4
    WI22 --> M4

    WI0 --> M1
    WI1 --> M1
    WI2 --> M1
    WI3 --> M1
    WI4 --> M1
    WI5 --> M1
    WI6 --> M1
    WI7 --> M1
    WI8 --> M1
    WI9 --> M1

    M1 --> M2
    M2 --> M3
    M3 --> M4
```

## 里程碑

| 里程碑 | 含义 | 出口判据 |
|---|---|---|
| **M1 可信执行** | 引擎可以被生产入口调用，失败与并发有确定语义 | 并发实例不重复执行；杀进程后可恢复或进入显式 DIRTY；H2 全路径绿 |
| **M2 可逆可诊断** | 失败与回滚都可预览、可执行、可审计 | 每个失败状态都有 repair 选项；rollback 可 dry-run 且结果落账本；validate 覆盖全部漂移状态 |
| **M3 方言中立与 EQL** | 迁移模型不写 SQL 也能覆盖主流结构变更 | 五方言渲染金样 + 真库矩阵；EQL 数据面通过 ORM 执行；方言不支持时类型化失败 |
| **M4 闭环产品化** | 模型驱动的完整产品面 | “ORM 模型 → diff → 迁移文件 → 执行 → 再 diff 为空”可端到端复现；owner doc 与 CI 完整 |

## 阶段详情

### M1 可信执行

#### WI0 — 基线、兼容资产与门裁决输入

- HEAD 复验模块规模、测试、方言与调用方；列出全仓既有迁移文件、`MigrationEngine` 消费点、旧路线图残留项。
- 对每个 Gate 收集 file:line 证据，形成 10–15 条载荷事实底账；不得用旧分析文档当现状。
- 出口：G-1..G-9 每个门都有证据与建议；兼容资产清单可逐条追踪。

#### WI1 — 迁移模型 v2 契约

- 扩展 `migration.xdef`：类型化缺省值、`createView` 的 EQL 体、`update/delete` 的 EQL 谓词、`eql` 变更、contexts/labels 表达式；删除 `executeMark`；明确 `runOn` 三值语义。
- 回滚契约与逆变更声明；重放/可逆分类由处理器派生，不写入用户模型。
- 旧模型兼容档的解析规则（strict / legacy）。
- 出口：xdef 契约测试覆盖全部元素；旧 fixture 在 legacy 档可解析、strict 档给出类型化拒绝；`_gen` 用官方生成器重生成。
- ⚠️ Protected：公共 xdef 契约，plan-first。

#### WI2 — 账本、校验和与状态机

- 账本 ORM 模型定义 history + change 两实体；`DdlSqlCreator` 渲染建表；`existsColumn` + `addColumn` 自愈；不自动删改。
- 旧账本结构指纹检查 + 显式 `upgrade-ledger`（引擎级操作；CLI 子命令接线归 WI9；marker 分阶段：源表改名为 `<table>_v1`、建新表、逐行幂等导入、计数校验、DONE，显式 `--cleanup` 删除源表；未完成时 `migrate` 拒绝），两种 v1 形态（手写 version 主键表、ORM id 主键表 + success/error_message）各有映射，不静默并存。
- 语义校验和：规范化序列化、算法版本注册表、按已存版本重算。
- 状态机与 fencing：条件更新、期望状态、正向 `apply_attempt`；回滚以 `compensated_by_attempt` 记录，不覆盖正向行。
- 出口：账本可从空库引导；旧表结构缺列可自愈、不兼容结构显式拒绝；同一状态迁移并发只有一个成功；校验和跨格式稳定、语义变化必变。

#### WI3 — SDK 门面与零裸 JDBC

- `IMigrationSdk` 只暴露 `IJdbcTemplate` / `IOrmTemplate` / `ITransactionTemplate` / `IDialect` / `MigrationContext`。
- Checkstyle `IllegalImport` + 源码扫描测试：`java.sql`、`javax.sql`、`runWithConnection`、`jdbcGet/jdbcSet` 全禁。
- 替换清单：`MigrationHistoryManager` 的 `DatabaseMetaData`/`ResultSet` → `IJdbcTemplate.exists*` 与 `IDataRow`；守卫锁的 `Connection`/`PreparedStatement`/`ResultSet` → 锁管理器或方言模板化守卫表。
- 出口：门禁在模块构建中失败即红；`customChange` 的 XPL 上下文无 `Connection`/`DataSource`。

#### WI4 — 整轮锁

- `IMigrationLock` 主实现包 `IResourceLockManager`；无 bean 时回退方言模板化、带租约的守卫表（不在引擎内按数据库名分支）；超时携带持有者信息。
- 迁移锁自行续期（租期三分之一周期），续期失败立即中止命令。
- 锁覆盖 migrate / rollback / repair / baseline。
- 出口：两线程/两进程并发启动，只有一个执行迁移；持锁进程被杀后租约可恢复；续期失败会中止；锁超时类型化失败。

#### WI5 — 事务与降级协议

- `ITransactionTemplate.runInTransaction(querySpace, REQUIRES_NEW, ...)` 只包住支持 DDL 事务的迁移单元；不支持时用 `runWithoutTransaction` 做账本写入。
- `DialectFeatures.supportDdlTransaction` 能力位；方言 XML 显式取值；不支持时按检查点协议执行。
- 出口：支持方言上失败零残留；不支持方言上失败留下可检测的 DIRTY/检查点；MySQL/Oracle 隐式提交场景不被声称可回滚；不出现半提交却记成功。

#### WI6 — 渲染器与变更处理器

- `IMigrationChangeHandler` 注册表：校验、渲染、守卫、逆变更、重放分类、原子性。
- DDL 渲染走 `DdlSqlCreator`；数据/视图走 EQL；未知类型响亮失败。
- 出口：每种变更至少一个正例、一个方言不支持负例、一个守卫冲突负例；渲染结果与执行共用。

#### WI7 — 检查点与崩溃恢复

- 先写意图、执行、写结果；fencing；启动扫描 `RUNNING` 残留并执行恢复决策表。
- 出口：在每条变更前后杀进程，重启后要么安全继续、要么显式 DIRTY；无一次 blind replay。

#### WI8 — 失败处置与补偿框架

- 事务失败回滚；非事务失败按可补偿性进入补偿或 DIRTY；`failOnError` 只控制后续迁移。
- `repair` 决策入口；不自动猜。
- 出口：故障注入矩阵覆盖“可补偿 / 不可补偿 / 补偿失败 / 后续迁移继续与否”。

#### WI9 — 入口与共存

- 启动 bean（`if-property` + `ioc:after`，`@PostConstruct`，非 `ICoreInitializer`）、编程 API、CLI 命令壳。
- 删除旧的空 `DbMigrationInitializer` 及其 `META-INF/services` 注册，启动入口唯一。
- `nop.orm.schema-owner` 单一 owner；冲突开关启动失败。
- 出口：三入口同源；默认关闭零行为变化；冲突配置有明确错误。

#### WI10 — 证据套件

- H2 端到端；并发、崩溃、故障注入；架构约束；全部测试可重复。
- 出口：`./mvnw test -pl nop-db-migration -am` 全绿；测试包含上述负例，不只是 happy path。

### M2 可逆可诊断

#### WI11 — 逆变更与回滚

- 逆注册表与 before-image 捕获（数据行经 ORM；列类型经 `IDataSetMeta`（nullable/default 等不在其中）；索引/视图/外键需元数据 SPI，否则声明 `IMPOSSIBLE`）；显式 `<rollback>` 优先；`rollback --to/--count/--last/--dry-run`。
- 回滚结果落账本（`ROLLED_BACK`；正向变更行记 `compensated_by_attempt`，不覆盖）；破坏性逆操作需显式允许；回滚可重入。
- 出口：每类可逆变更有往返测试（apply → rollback → 结构等价）；不可逆变更被明确拒绝；回滚失败进入 DIRTY。

#### WI12 — 前置条件 v2

- and/or/not 嵌套、onFail 四值、MARK_RAN 落账本、eqlCheck、dbms、changeSetApplied；未知类型永远失败。
- 出口：每种 onFail 有行为测试；MARK_RAN 之后不执行且 `validate` 视为已运行；未知类型有错误码。

#### WI13 — 诊断与接管

- validate 全问题码；info 全状态；baseline；out-of-order 三策略；repair 五子动作；fake。
- 出口：每个问题码都有构造用例；baseline 接管存量库；fake 与 checksum/baseline 的冲突显式失败。

#### WI14 — 计划与预览

- `plan`（离线快照）、`migrate --dry-run`（锁内精确）、`--sql`、`--json`；与执行共用渲染器。
- 出口：dry-run 输出与真实执行的语句逐条一致（由测试比对）；dry-run 零账本写入、零数据库写入。

### M3 方言中立与 EQL

#### WI15 — DDL 输入模型与模板补全

- nop-orm 最小 DDL 输入模型；`DdlSqlCreator` 新入口；迁移模型适配器。
- 元数据契约：明确 `IJdbcTemplate.getTableMeta` 能提供什么；nullable/default/precision/scale/comment/PK 或扩展 nop-dao 元数据 API，或由 `ISchemaMetaProvider` SPI 承担（受保护 API 审查）。
- 补 `CreateView` / `DropView` / 序列 / 外键 / 唯一键标签（`RenameTable` 标签由 WI2 最小实现（H2 实测）；WI15 复用并补全方言，不重复实现）。
- 出口：迁移的每种结构变更都经 xlib 渲染；无手写 SQL；既有 DDL 调用方回归绿。
- ⚠️ Protected：nop-orm DDL API/xlib，plan-first。

#### WI16 — 方言能力清理

- 删除 `DdlSyntax` 名字族分支；能力位在 `DialectFeatures` 显式声明；不支持能力抛类型化错误。
- `dialect.xdef` 变更后用官方生成器重生成 `_gen`；各 `dialect.xml` 显式取值。
- 出口：main 代码无 `getName().toLowerCase()` 渲染分支；能力一致性测试通过。
- ⚠️ Protected：`dialect.xdef`，plan-first。

#### WI17 — 多库验证

- T1 渲染金样（全变更 × 全可加载方言）；T2 能力一致性；T3 docker 真库矩阵；CI job。
- `supportDdlTransaction` 以测试覆盖分别跑事务/检查点两条路径；只有两者都绿且失败注入零残留才翻转该方言的取值。**（lead 2026-12-25 后记：T3 已按本条完成一轮取证并翻转 mssql；此后 migration 测试收敛为 H2-only，docker 真库矩阵不再作为常规门禁——兼容性由 nop-orm 保证。）**
- 出口：矩阵全绿；未实测方言在文档中明确标注；不支持的组合是类型化错误而不是空语句。

#### WI18 — EQL 数据面

- `eql` 变更（仅 DML）、EQL 谓词、视图体；经 `IOrmTemplate` / `IOrmSession` 执行；无 ORM 运行时则计划期拒绝。`eqlCheck` 前置条件由 WI12 交付，本 WI 复用同一 EQL seam。
- 语句校验：恰好一条 DML/只读 SELECT，拒绝事务控制与多语句。计划器维护逻辑 schema 投影，拒绝引用该时点不存在或最终模型不可解析的实体/列。
- 出口：SELECT/DDL 被拒绝；参数绑定无字符串拼接；数据变更在 H2 上验证往返。**（lead 2026-12-25 裁定：真库往返取消——migration 测试只测 H2，数据库兼容性由 nop-orm 保证；原「至少一个真库」判据取代。）**

### M4 闭环产品化

#### WI19 — 模型驱动闭环

- `ISchemaDiffProvider`（语义 diff，用于 `generate`）/ `ISchemaMetaProvider`（元数据，用于诊断、显式回滚与修复）两个 SPI；CLI 层组合 `OrmDbDiffer`；`generate` 子命令。
- **前置（lead 2026-12-25 修订，裁定 (b)）**：语义差异输出可由 nop-dbtool 提供，或在消费侧（CLI 组合）基于结构化模型级 diff（`OrmModelDiffer`/`IDiffValue` 非渲染中间层）实现语义变更投影（G-7(a) 意图等价）。`DiffDdl` 渲染字符串不可无损映射（plan 2681 D1(c) 拒绝证据），`generate` 不得以「SQL 逃生舱迁移」冒充模型驱动生成。
- 端到端：ORM 模型变更 → diff → 迁移文件 → migrate → 再 diff 为空。
- 出口：端到端脚本可复现；生成文件符合 `migration.xdef`；拒绝 drop 的约束保持。
- 条件式 Protected：若改 `nop-dbtool` 公共 API 则 plan-first。

#### WI20 — 可观测性与审计

- 事件 SPI、指标名契约、日志字段、危险操作审计。
- 出口：每次迁移可定位 version/changeId/state/duration；禁止敏感值进入日志；指标名有文档。

#### WI21 — 文档、迁移与收口

- `docs-for-ai/` owner doc；legacy 迁移指南；14 个零引用 fixture 清理；`docs/db-migration/*` 标注非权威；旧路线图收口。
- 出口：`check-doc-links --strict` 0 error；owner doc 与实现一致；旧图不再有“当前”状态。

#### WI22 — 加固与收口

- 性能（账本写入、长迁移、锁持有）、安全（SQL 逃生舱、before-image）、多 querySpace、全量回归。
- 出口：独立 closure audit（不同 task_id）通过；所有里程碑 Exit Criteria 逐条有证据。

## 平台复用表

> 本表是路线图的核心约束：每个 WI 起草计划时必须先查此表，禁止重建已有能力。

| 平台机制 | 提供者（anchor） | 本图如何使用 | 禁止的做法 |
|---|---|---|---|
| SQL 执行与元数据探测 | `IJdbcTemplate`（`IJdbcTemplate.java:25,31,47-69`） | 全部 DDL/DML、exists*、querySpace 方言 | ❌ 直接使用 `Connection`/`Statement`/`ResultSet`/`DatabaseMetaData` |
| 事务 | `ITransactionTemplate.runInTransaction`（`ITransactionTemplate.java:53`） | 迁移单元、变更单元、回滚/补偿单元 | ❌ 自己开连接、commit/rollback |
| 方言 | `IDialect` / `DialectFeatures`（`IDialect.java:314-367`；`dialect.xdef:84-103`） | 类型、转义、字面量、能力位 | ❌ `getName().toLowerCase()` 分支；❌ 未配置能力当支持 |
| DDL 生成 | `DdlSqlCreator` + `ddl_*.xlib`（`DdlSqlCreator.java:55,82`） | 所有结构变更 | ❌ 在 executor 手写 `StringBuilder` SQL |
| Schema diff | `OrmDbDiffer`（`OrmDbDiffer.java:98,126`） | `generate` 与漂移检查（经 SPI，CLI 层组合） | ❌ 核心引擎反向依赖 dbtool；❌ 另写 diff |
| EQL | EQL 文法（DML）、`IOrmTemplate`/`IOrmSession`、`EqlCompiler` | 视图、谓词、`eql`、`eqlCheck` | ❌ 用 EQL 表达 DDL；❌ 字符串拼接参数 |
| 锁 | `IResourceLockManager` / `SysDaoResourceLockManager`（`IResourceLockManager.java:25,51`；`SysDaoResourceLockManager.java:40,114,230,271`） | 整轮迁移锁 | ❌ 自建三层锁/无租约锁 |
| 迁移文件解析 | `DslModelParser` + VFS + Delta | 多格式、递归发现、环境覆盖 | ❌ 另写 parser；❌ 复制迁移目录 |
| ORM 模型元数据 | `OrmModelLoader` → `IOrmModel`/`IEntityModel`（`OrmModelLoader.java:33`） | 账本 schema、实体/属性解析、diff | ❌ 手写实体映射 |
| 错误码 | `NopException` + `ErrorCode`（`DbMigrationErrors`） | 全部类型化失败 | ❌ bare `RuntimeException`；❌ 静默跳过 |
| 指标与时钟 | `GlobalMeterRegistry`、`CoreMetrics` | 指标与耗时 | ❌ `System.currentTimeMillis()` |

## Cross-cutting concerns

| 关注点 | 要求 |
|---|---|
| 零裸 JDBC | 禁止导入/调用清单由 Checkstyle 与源码扫描测试双门禁（WI3） |
| 方言判断 | 渲染路径禁止数据库名分支；能力位必须显式声明（WI16） |
| SSOT | 账本 schema 只有 ORM 模型一份；迁移模型只有 xdef 一份；状态只在状态区更新 |
| 生成物红线 | `_gen/`、`_*.java`、`_*.xml` 禁止手改；xdef 变更必须官方生成器重生成 |
| 多库结论纪律 | 未进 T3 矩阵的方言一律标 `[未实测]`，不得写入 `docs-for-ai/` |
| 兼容 | strict 缺省；legacy 档显式启用；旧资产逐条可追踪 |
| 安全 | SQL 逃生舱默认禁止；before-image 不入日志；迁移文件来自受信来源 |
| 证据 | 每个 WI 的 plan 必须给出可运行验证命令与负例，不接受只有 happy path |
| 文档同步 | `docs-for-ai/` owner doc 在 WI21 更新；`docs/db-migration/*` 标非权威 |

## 已裁决 / 暂缓（Ledger）

| ID | 暂缓内容 | 原因 | 何时重启 |
|---|---|---|---|
| L1 | 裸 `.sql` 目录作为主迁移路径 | 违背方言中立与可守卫性；`sql` 逃生舱已能表达 | 有真实调用方且接受不可逆 |
| L2 | `include` / `includeAll` | 多 location + Delta 已能表达；路径安全与顺序歧义 | 多 location 仍不足时 |
| L3 | Maven 插件 | CLI/启动已覆盖；无构建期诉求 | 有 CI 集成诉求 |
| L4 | GUI / Web 控制台 | 交互面不是引擎职责 | 有产品化诉求 |
| L5 | 大批量数据搬迁 | 属 `nop-orm-migration` | 永不并入 |
| L6 | 跨 querySpace 分布式事务 | 平台无 XA 目标；每库独立账本 | 平台级 2PC 出现时 |
| L7 | 自动改写 legacy 迁移文件 | 语义无法无损转换 | 兼容档运行一段时间后评估 |
| L8 | 开源/商业双轨 | Nop 不分层 | 永不 |
| L9 | 账本的多租户隔离 | 平台 tenant 语义未定 | tenant 方案定稿后 |
| L10 | 迁移审批工作流（maker-checker） | 与 `nop-wf` 职责重叠 | 有审批诉求时 |
| L11 | 账本归档与自动清理 | 先有保留策略的真实诉求 | 账本容量成为问题时 |
| L12 | 迁移间显式依赖（`requires`） | 版本顺序已覆盖大多数场景 | 有真实依赖语义时 |

## Rules

- 本路线图不含实现细节。每个 WI 的 `planned` 阶段由其执行计划（`ai-dev/plans/`）拥有。
- **Gate 是硬阻塞**：门未裁决，对应 WI 不得进入 `planned`。
- **图与表同步**：依赖矩阵与 Mermaid 任一改动需两处同步；Gate 表的“阻塞 WI”列与矩阵一致。
- 状态只在「Work Item Status」区块内更新；格式为行末 `` : `todo` `` / `` : `planned` `` / `` : `done` ``。
- 每个 WI 的 plan 必须引用「平台复用表」并说明复用了哪几行。
- `planned` → `done` 需独立 closure audit（不同 subagent / task_id），对照本图出口条件与 plan exit criteria；不得自我审计。
- 设计文档是规范性来源；本图是排期与门禁视图。两者冲突时以设计文档为准并修正本图。

## Roadmap Closure 前置

- 全部 Work Item 状态为 `done`，或未完成项已显式移入 Ledger 并记录原因。
- 全部 Gate 已裁决且结论回写 Gate 表。
- M1、M2、M3、M4 里程碑达成。
- `docs-for-ai/` 已有 db-migration owner doc 且与实现一致。
- `node ai-dev/tools/check-doc-links.mjs --strict` 对本图与设计目录 0 broken links。

## 里程碑证据索引（lead 2026-12-27 收口写入；只链接不复制，各结论以对应 plan Closure 段与 audit 为准）

| 里程碑 | 构成 | Exit Criteria 证据载体 |
|--------|------|------------------------|
| **M1 可重跑基座**（WI0-WI10） | 架构门禁（A-DIALECT/A-PACKAGE/A-GENERATED/A-ERRORCODE/A-HYGIENE/A-GATE-INVENTORY，红证明）、迁移/回滚/账本双表、validate/info/baseline、CLI 8 子命令、门禁 inventory | 各 WI plan（`ai-dev/plans/26xx-*`）Closure 段；跨度收口见 `2670-2675` 系列与日志 `ai-dev/logs/2026/12-*`（WI0-WI10 提交 `99c1eeb131`→`e336bfada4`） |
| **M2 可逆与可诊断**（WI11-WI14） | 逆注册表+before-image+多版本回滚、preconditions v2、validate 14 码+baseline 门禁+fake、plan/--sql 预览+equivalence 域 | `2673`(WI11+WI12, 提交 `83bbfb7efe`)、`2675-wi13`(`8ff996ec93`)、`2676-wi14`(`5bbab90b3f`) 各 Closure 段 |
| **M3 方言中立与 EQL**（WI15-WI18） | nop-orm DDL 输入模型+单 form 渲染、DdlSyntax 删除+能力位、多库验证矩阵（T1 165 格点+T2 一致性+T3 docker 32/32[WI17，后按 lead 2026-12-25 裁定测试收敛 H2-only]）、EQL 数据面 | `2677-wi15`(`2f4dcde180`)、`2678-wi16`(`b2a6163c9f`)、`2679`(`e23eb88e11`)、`2680`(`5753f71531`) 各 Closure 段 |
| **M4 闭环产品化**（WI19-WI22） | 语义 diff SPI+CLI generate+漂移闭环、事件/指标/日志/审计可观测面、文档与 legacy 收口、加固与全量收口 | `2681`(`73c25e144b`)、`2682`(`1efa1c25e3`)、`2683`(`56304c0669`)、`2684`（本 WI Closure 段）各段 |

全局收口前置核验（2026-12-27 audit 通过后收口）：全部 23 WI `done`（:31-55 状态块）+ M1-M4 全 `done` + 本节 + `check-doc-links --strict` 0（auditor 复跑）。
