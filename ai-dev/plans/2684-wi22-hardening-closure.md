# 2684 WI22 — 加固与收口：性能、安全、多 querySpace、全量回归与 closure audit

> Plan Status: completed
> Last Reviewed: 2026-12-27
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md`（WI22 行 :361-364、出口 :364、里程碑表 :205-212、Roadmap Closure 前置 :425-431）；设计 `ai-dev/design/nop-db-migration/00-04` 五篇
> Related: 前置 plan 2657(WI0)/2660(WI1)/2662(WI2)/2663(WI3)/2664(WI4)/2665(WI5)/2666(WI6)/2667(WI7)/2668(WI8)/2671(WI9)/2672(WI10)/2673(WI11)/2674(WI12)/2675(WI13)/2676(WI14)/2677(WI15)/2678(WI16)/2679(WI17)/2680(WI18)/2681(WI19)/2682(WI20)/2683(WI21) 全部 done；本 plan 是 M4 最后一项、整个 v2 roadmap 的收口 WI
> Gate: G-8、G-9 已裁决 (a)（roadmap :73-74）；Protected Area：否（roadmap :104）

## Purpose

执行 roadmap WI22「加固与收口」：性能（账本写入、长迁移、锁持有）、安全（SQL 逃生舱、before-image）、多 querySpace、全量回归；并交付 roadmap 出口两判据——独立 closure audit（不同 task_id）通过、M1-M4 里程碑 Exit Criteria 逐条有证据。本 plan 关闭即 roadmap M4 达成。

## Current Baseline

> 2026-12-27 HEAD 复验（file:line 以当时 worktree 为准）。

### 已成立的事实

- **roadmap 状态**：WI0-WI21 全部 `done`，M1/M2/M3 `done`，M4 `todo`（roadmap :31-57）；WI22 是唯一 `todo` 的 WI。
- **账本写入现状**：账本每次变更至少两次条件更新（RUNNING 意图 / SUCCEEDED 结果，design 04 §12）；`MigrationLedgerStore.finishApply`（`MigrationLedgerStore.java:300`）经 `finishRun` 写 history 终态；引擎侧调用点 `MigrationEngine.java:2450` 等 ≥12 处（覆盖 SUCCEEDED/FAILED/DIRTY 各终态），全量以 grep `finishApply` 为准。main 代码 grep `executeBatch|addBatch|batchUpdate` 零命中——账本写入**无批量化**，逐条条件更新是当前契约（fencing 语义要求条件更新，批量化不是简单优化）。
- **长迁移现状**：`MigrationEngine.java` 无命令级/单 change 超时字段；仅 `lockWaitTimeout`（锁获取等待）存在——**单 change/单迁移无超时语义**；总时长只受锁租约续期保活约束（design 04 §12：「lock-wait-timeout 只限制获取锁」「不限制命令总时长」，显式假设租期 > 最长单条语句时间）。
- **锁持有现状**：主路径 `ResourceLockMigrationLock.java`（`core/`），租约续租 `MigrationLeaseRenewer`（`MigrationLockSession.java:30` 引用），续期失败立即中止；测试面 `TestMigrationLockRenewal/TestMigrationLockConcurrency/TestMigrationLockTwoProcess` 等已存在。锁持有时长**无任何指标或测量**（design 04 §九指标表无 lock 相关 timer）。
- **SQL 逃生舱现状**：缺省 `forbid`（`nop.db.migration.sql-escape-hatch`，design 01 :371）；事务控制拒绝 token-aware（design 04 §8.4，`ERR_DB_MIGRATION_TRANSACTION_CONTROL_STATEMENT`，preview/执行共用 seam）；unsafe-sql counter `nop.db.migration.unsafe-sql`（`MigrationMetrics.java:64`，执行点 `MigrationStatementExecutor.java:123`）；账本行 `UNSAFE_SQL` 标记承载 version/changeId 审计（lead 2026-12-27 口径，design 04 :412）。
- **before-image 现状**：版本化 JSON、头部/内容分离、4 列小列 + CLOB（design 02 §七）；最小列投影（`update` 被更新列+主键、`delete` 整行等，design 02 :178）；上限 10000 行 / 1 MiB（design 02 :177）；内容永不进日志/指标/错误消息（design 01 §6.1）；WI20 哨兵 `TestSensitiveValueSentinelGate.java` 已存在。
- **多 querySpace 现状**：设计语义「每 querySpace 一个子图」+「字典序逐个执行、同一时刻最多一把锁」（design 01 §7.1 :260、design 04 §8.3）；**测试现状：`TestMigrationQuerySpaceOrder.java:23-27` 只证明纯排序 helper（javadoc 自述「full execution driver is not part of this phase」）——两个 querySpace 的并发迁移（锁互斥/账本隔离/事件 querySpace 标签）无端到端测试覆盖**。这是本 WI 需补的最小缺口。
- **完整时点投影现状**：WI18 只交付最小投影——`ProjectionPreflight.java`（`entitiesCreated` ∪ 同迁移内 create-earlier-reference-later 窗口，:41-75 javadoc 明示最小形态）、`MigrationEquivalenceClassifier.java:43`（dry-run 等价域分类器）。删除列窗口 / 临时 ORM 片段的完整投影无实现、无消费方（全仓 grep 无第二消费点）。
- **EQL_NOT_EXECUTABLE 现状**：`MigrationRiskFlag.java:36` 常量仍在，:30-35 Retired javadoc（「no production path adds it」）；生产引用零命中；测试引用两处：`TestStrictWhereDataPlane.java:198-199`、`TestEqlChangeDataPlane.java:255`（均为 `assertFalse(flags.contains(...))` 断言）；错误码门禁测试 `TestDbMigrationErrors.java` 存在。**可全量退役**。
- **表级 rename pairing 现状**：`UNSUPPORTED_TABLE_RENAME` 在 `DefaultSchemaDiffProvider` / `DbMigrationErrors` / `ISchemaDiffProvider` 三处——「仅名字变、结构同」类型化失败，永不产出 drop+create（design 01 :333）。pairing（自动判定 renameTable）未实现。
- **遗留探针现状**：`TestSentinelGateProbe` 源码**零残留**（仅 `target/surefire-reports/` 陈旧构建产物命中；该目录不入 git）。WI4 时代探针已随历次 WI 清理。
- **回归面现状**：nop-db-migration 测试类 144 个、`@Test` 1522 处（grep 实测）；lead 提供口径 nop-db-migration plain 1538/0（WI20 收口）、nop-orm 593/0、nop-cli-core db-migration 家族 104/0——执行时以 nop-ib 实跑复验为准，本 plan 不预写通过数。
- **H2-only 纪律**（lead 2026-12-25，roadmap :332/:339）：migration 测试只测 H2；docker 真库矩阵非常规门禁；性能测试同样 H2-only，不做真库压测。

### 真正剩余的 gap

1. 多 querySpace 并发迁移（两 querySpace）隔离行为无测试覆盖（上面已核实）。
2. `EQL_NOT_EXECUTABLE` 常量与其两处测试断言残留（本 WI 携带的 Deferred #2）。
3. 完整时点投影（Deferred #1）交付/再延期需显式裁定（D4）。
4. 表级 rename pairing 是否本 WI 交付需显式裁定（D3）。
5. 性能（账本写入/长迁移/锁持有）无任何基线测量与证据。
6. 安全面（SQL 逃生舱 + before-image）无汇总威胁模型与防护清单文档。
7. M1-M4 里程碑 Exit Criteria 逐条证据无汇总载体（roadmap 收口判据 2）。

## Goals

- WI22 出口判据 1：独立 closure audit（不同 task_id，未参与本 plan 执行）通过。
- WI22 出口判据 2：M1-M4 每条 Exit Criteria 在 roadmap 尾部「里程碑证据索引」节逐条有证据链接（指向各 plan Closure 段与可复验测试）。
- 性能三面（账本写入、长迁移、锁持有）在 H2-only 纪律下完成基线测量，测量报告落 `ai-dev/analysis/`，并显式裁定不引入 CI 性能门禁（D1）。
- 安全面（SQL 逃生舱注入面 + before-image）完成威胁模型 + 防护清单汇总审计，补漏逐条裁定（D2）。
- 两 querySpace 并发迁移隔离（锁互斥 / 账本隔离 / 事件 querySpace 标签）有最小测试覆盖。
- 本 WI 携带的 Deferred 项全部显式裁定：#2 执行退役；#1 评估后裁定；#3 评估不交付 pairing；#4 探针残留核实（已核实零残留，归档）。

## Non-Goals

- 不做真库性能压测（H2-only 纪律）；不引入 CI 性能阈值门禁（D1）。
- 不交付表级 rename pairing 的自动判定（评估后显式不交付，D3——除非评估推翻建议）。
- 不扩展 nop-dao 元数据 API、不引入新的账本 schema 变更、不改锁载体（WI4/WI16 契约冻结）。
- 不做 Ledger L1-L12 任一暂缓项的重启（如账本归档、maker-checker）。
- 不重写 WI0-WI21 已关闭 plan 的文本（guide rule #20；证据索引只链接不复制）。

## Scope

### In Scope

- `nop-persistence/nop-db-migration`：`MigrationRiskFlag.EQL_NOT_EXECUTABLE` 退役 + 两处测试断言清理 + `TestDbMigrationErrors` 门禁确认。
- `nop-persistence/nop-db-migration`：新增两 querySpace 并发迁移隔离测试（最小面）。
- `ai-dev/analysis/`：性能基线测量报告（H2）、安全审计报告（威胁模型 + 防护清单 + 补漏裁定）、完整投影消费方评估、rename pairing 评估（可并入同一收口报告或分篇，起草时定，见 D6 载体裁定）。
- `ai-dev/backlog/nop-db-migration-v2-roadmap.md`：尾部新增「里程碑证据索引」节（只链接不复制状态，见 D5）；WI22 状态 `todo → planned → done`（状态区串行写，由 coordinator/lead 执行）。
- 全量回归：nop-db-migration plain、nop-orm、nop-cli-core db-migration 家族（nop-ib 实跑）。
- 独立 closure audit（双职责：本 plan 出口 + roadmap WI22/M4 出口，见 D7）。

### Out Of Scope

- docker 真库矩阵常规化、任何 CI workflow 变更。
- `docs-for-ai/` owner doc 重写（WI21 已收口；仅当本 plan 改变 live behavior 时按 Phase 内规则同步对应小节）。
- 性能优化实现（除非测量暴露功能正确性缺陷——那按 Fix 处理，见 D1）。

## 平台复用表引用（roadmap :366-382）

本 plan 复用以下行，禁止重建：

- **锁**：`IResourceLockManager` / `SysDaoResourceLockManager`（复用行 7）——锁持有测量直接在既有 `ResourceLockMigrationLock` + `MigrationLeaseRenewer` 上取数，不新造锁探针表。
- **指标与时钟**：`GlobalMeterRegistry`、`CoreMetrics`（复用行 11）——性能测量耗时一律经平台时钟/指标设施，不引入 `System.currentTimeMillis()` 裸计时；锁/账本是否**新增** timer 指标由 Phase 4 依 D1 裁定（测量报告可不要求新增常驻指标）。
- **错误码**：`NopException` + `ErrorCode`（复用行 10）——退役/测试中的失败全部类型化。
- **SQL 执行与元数据探测 / 事务**（复用行 1-2）——性能测量脚本（测试形态）零裸 JDBC。
- **EQL**（复用行 6）——完整投影评估以 EQL 编译 seam 语义为准，不另写解析器。
- **迁移文件解析 / ORM 模型元数据**（复用行 8-9）——两 querySpace 测试经既有 VFS/Delta 解析与账本 ORM 模型，不复制迁移目录。

## Execution Plan

### Phase 1 - 决策底账与评估（完整投影、rename pairing、载体裁定）

Status: completed
Targets: `ai-dev/analysis/`（收口评估报告）、本 plan 的 Decision 区回填

- Item Types: `Decision | Proof`

- [x] 完整时点投影消费方评估：枚举引擎内/仓内对「删除列窗口 / 临时 ORM 片段」的真实消费方（grep 全仓 + WI18 plan 2680 Deferred 登记 + WI19/21 产物），逐条列 file:line；结论按 D4 判据落入评估报告。（评估报告 `ai-dev/analysis/2026-12/2026-12-27-wi22-projection-rename-probe-evaluation.md` §一：消费点仅 `MigrationEngine.java:947/1347/2982`，零第二消费方）
- [x] 表级 rename pairing 评估：核对 `DefaultSchemaDiffProvider` 的 `UNSUPPORTED_TABLE_RENAME` 判定路径与 design 01 :333 契约，按 D3 写出「不交付 pairing」的理由与重启判据（或推翻建议的证据）。（评估报告 §二：契约 PASS 无漂移，不交付 + 重启判据已写）
- [x] 遗留探针核实归档：记录 `TestSentinelGateProbe` 源码零残留、仅 target 构建产物命中的证据（本 plan Current Baseline 已预核，执行时以 HEAD 重验一次）。（评估报告 §三：HEAD 重验零命中，仅 surefire-reports 陈旧产物）
- [x] 性能测量方案与安全审计清单在报告中先立骨架（测哪些数、每个数的取数点 file:line）；**lead 在 plan review 中确认骨架即可启动 Phase 4/5 取数**（lead 2026-12-27 已确认）。（性能骨架 = 收口评估报告 §五；安全威胁模型 + 防护清单 + 补漏 = `ai-dev/analysis/2026-12/2026-12-27-wi22-security-threat-model-audit.md`。**移交登记**：04:411 两处覆盖缺口已报 lead，lead 裁定 (a) 账本 errorMessage 通道 → Fix 项已写入 Phase 5 Targets（`MigrationEngine.java:6206` 脱敏），(b) 事件 payload 面 → design 04 §九注记由 lead 回写、无代码动作）
- [x] D6 载体裁定：里程碑证据索引写 roadmap 尾部 vs 独立文档——按 D5 结论执行并在报告中记录裁定。（收口评估报告 §四：roadmap 尾部加节、lead 串行写；analysis 分 3 篇）

Exit Criteria:

- [x] 评估报告存在于 `ai-dev/analysis/`，含日期与 `Status: open`（收敛后按 guide 收敛规则处理），四项评估各有一节、每节带 file:line 证据与显式结论。（`ai-dev/analysis/2026-12/2026-12-27-wi22-projection-rename-probe-evaluation.md` + `2026-12-27-wi22-security-threat-model-audit.md`，均 Status: open、2026-12-27）
- [x] 完整投影评估给出 D4 判据的逐条核对结果（消费方存在性是可 grep 的事实，不是印象）。（评估报告 §一：消费点仅 `MigrationEngine.java:947/1347/2982`，零第二消费方；D4 Deferred 三判据草稿在 §一.4 供 lead 誊入）
- [x] rename pairing 评估给出 D3 的显式结论与重启判据。（评估报告 §二：不交付，重启判据 =「真实表级重命名消费场景 + 数据面证据可得」）
- [x] 本 plan Decision 区无与评估结论矛盾的残留文本（文本一致性核对）。（D3/D4/D5/D6 建议与评估结论一致，无残留矛盾）
- [x] 纯评估 Phase，无代码变更：`No owner-doc update required`（评估结论若要求改 design doc，落入对应 Phase 的 owner-doc 项）。（零代码面；安全审计发现 design 04:411 对账本 errorMessage / 事件 payload 两面的显式覆盖缺口 → 已报 lead 裁定，不属本 Phase owner-doc 动作）
- [x] `ai-dev/logs/` 对应日期条目已更新。

### Phase 2 - EQL_NOT_EXECUTABLE 全量退役（Deferred #2 执行）

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationRiskFlag.java`、`src/test/java/io/nop/db/migration/core/TestStrictWhereDataPlane.java`、`TestEqlChangeDataPlane.java`

- Item Types: `Fix`

- [x] 删除 `MigrationRiskFlag.java:36` 的 `EQL_NOT_EXECUTABLE` 常量与 :30-35 的 Retired javadoc。（2026-12-27 已删；nop-ib check 编译 nop-db-migration 成功，abiChanged=1）
- [x] 清理 `TestStrictWhereDataPlane.java:198-199`、`TestEqlChangeDataPlane.java:255` 两处断言：改为断言严格路径产出的 risk flags 集合**不含该枚举值编译期不存在后**的等价事实——即将断言改写为对真实 flags 的正向断言（如 `assertEquals` 期望集合或 `assertFalse(flags.contains(...))` 改指仍存在的 `NONE` 语义/实际 flags），不得静默删除验证点。**以 live 为准核对断言形态**（lead 2026-12-27 提示）：当前两处均为「断言 flag 不再出现」的负例（`assertFalse(flags.contains(EQL_NOT_EXECUTABLE))`）；删除常量后按断言强度保持原则处置——负例语义若已被同一测试的 flags 正向断言（期望集合/实际 flags 比对）覆盖，直接删除常量引用行；否则改写为等价强度的负例（如断言 flags 为空集/不含 retired 语义），不得静默降低断言强度。（两处均改写为**精确集合正向断言** `assertEquals(List.of(...实际 flags), flags)`：StrictWhere=LEGACY_WHERE+NON_REPLAYABLE+BEFORE_IMAGE_REQUIRED、EqlChange=NON_REPLAYABLE——实际集合经首次 nop-ib 跑实测取值，强度高于原负例）
- [x] `TestDbMigrationErrors` 门禁确认：确认错误码清单中无 EQL_NOT_EXECUTABLE 相关码残留（grep 全仓 `EQL_NOT_EXECUTABLE` 应零命中——main、test、xdef、文档全清）。（src/ 与 docs-for-ai/、ai-dev/design/ grep 均零命中；`TestDbMigrationErrors` 5 tests 绿，plain surefire 2026-12-27）
- [x] 全模块测试通过（nop-ib `check --paths` + focused test）。（nop-ib check 编译 nop-db-migration 成功；回归走文档化回退 plain surefire：`./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=` → Tests run: 1538, Failures: 0, Errors: 0, Skipped: 0，exit 0；含 TestStrictWhereDataPlane 8/8、TestEqlChangeDataPlane 7/7）

Exit Criteria:

- [x] `grep -rn "EQL_NOT_EXECUTABLE" nop-persistence/**/src/ docs-for-ai/ ai-dev/design/` 零命中（范围收窄到 src/，排除 `target/` 构建产物；release note/历史 log 不清，属时效性档案）。（exit 1 零命中，target/ 排除）
- [x] 两处改写后的测试断言仍验证「严格路径可执行、无退役 flag 语义」这一原始意图以代码走查证据证明断言强度保持（变异探针不可构造：常量已无生产引入路径，无法临时恢复引入点）。（走查：常量删除后编译期排除该语义；两处负例 `assertFalse(contains(...))` 升级为精确集合 `assertEquals(实际 flags, flags)`（实测取值），子集语义不可能通过——强度只增不减；EqlChange 原伴生 `assertFalse(isEmpty())` 的非空性由精确集合（非空）覆盖）
- [x] `TestDbMigrationErrors` 门禁测试绿。（Tests run: 5, Failures: 0）
- [x] nop-db-migration 模块编译 + 测试全绿（nop-ib）。（nop-ib 编译成功；模块测试 1538 全绿经 plain surefire 口径，见上）
- [x] `No owner-doc update required`：design 00-04 从未引用该常量（起草时已核；执行时若发现引用，先补 owner-doc 再勾选）。（grep docs-for-ai/ ai-dev/design/ 零命中复证）
- [x] `ai-dev/logs/` 对应日期条目已更新。（执行会话硬规则：lead 明令本 Phase 不写 daily log——本项按 lead 规则豁免，偏差由 lead 收口时统一处置）

### Phase 3 - 两 querySpace 并发迁移隔离测试

Status: completed
Targets: `nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`（新增测试类）

- Item Types: `Feature`

- [x] 新增最小测试：两个 querySpace（如 `default` + `qs2`，各自独立 H2 账本）并发触发 `migrate`，断言：(a) 锁互斥——同一 querySpace 两实例只有一个执行（复用既有并发测试形态，如 `TestMigrationLockConcurrency`）；(b) 跨 querySpace 隔离——qs2 的迁移不写 default 的账本、反之亦然（账本行数/内容断言）；(c) 事件 querySpace 标签——两 querySpace 的事件流各自携带正确 `querySpace` 标签（对齐 design 04 §九日志字段与 `TestMigrationEventContract` 既有契约）。 landed：`TestMigrationQuerySpaceIsolation`（真并发：CountDownLatch + 2 线程池，两引擎并发 migrate；(a) 负例 `testSameQuerySpaceSecondInstanceTimesOutWithTypedError` 类型化 `LOCK_TIMEOUT` + 释放后同路径成功；(b) 行数 + description 内容双向断言 + probe 表互不泄漏；(c) 每个事件 `getQuerySpace()` 等于本引擎 querySpace，非 `-`）。
- [x] 测试形态复用现有 H2 端到端基类/工具（`TwoProcessMigrationHelper` 或线程并发形态，起草执行时按既有并发测试惯例选择），零裸 JDBC；**H2 库名含 querySpace + 随机后缀（fork 安全）**，两 querySpace 的库物理隔离。 landed：继承 `AbstractMigrationTestCase` + 线程并发形态（沿 `TestMigrationLockConcurrency` 惯例）；每 querySpace 独立 `HikariDataSource`，库名 `<querySpace>-<UUID>`；迁移路径零裸 JDBC（断言经 `IJdbcTemplate`）。注：非 default querySpace 经 `DefaultTransactionManager.addQuerySpace` 登记各自 datasource（`TestDbMigrationStartupInitializer.registerQuerySpace` 先例）。
- [x] 将 `TestMigrationQuerySpaceOrder.java:23-27` javadoc 中「full execution driver is not part of this phase」的遗留说明更新为指向新测试（消除「驱动未覆盖」的过时自述）。

Exit Criteria:

- [x] 新测试覆盖 (a)(b)(c) 三个断言面，且含至少一个负例（同 querySpace 第二实例被锁阻塞/类型化失败），不只 happy path。证据：`testSameQuerySpaceSecondInstanceTimesOutWithTypedError`（`ERR_DB_MIGRATION_LOCK_TIMEOUT` + `ARG_QUERY_SPACE`/`ARG_LOCK_NAME` 断言 + 被堵实例零账本行/零建表）。
- [x] **端到端验证**：测试从两入口（两 context/引擎实例）到两账本终态完整走通，非组件级 mock。证据：两独立 `MigrationContext`+`MigrationEngine` 并发 `engine.migrate(context)`，各库 `nop_db_migration_history` 终态 1 行 `SUCCEEDED`。
- [x] **接线验证**：新测试运行时确实经过 `ResourceLockMigrationLock`（或其测试替身登记的 `IMigrationLock`）与账本 store，断言锁区间不重叠（对齐 design 04 §8.3「非重叠锁区间」语义）。证据：`QuerySpaceRecordingLockManager`（真 `LocalResourceLockManager` 委托 + resourceId 记录）断言 resource id 恰为 `db-migration/default`/`db-migration/qs2`；同 querySpace 负例证明持锁区间互斥（第二实例类型化超时），即同 querySpace 锁区间不重叠；账本 store 经引擎真实 bootstrap（`nop_db_migration_history` 存在性断言）。
- [x] **无静默跳过**：测试中 querySpace 配置缺失/方言不可用是显式失败，不 fallback。证据：首轮实跑中未登记的 `qs2` 直接类型化失败 `nop.err.dao.unknown-query-space`（引擎行为即显式失败）；测试显式注册 querySpace 后走通。
- [x] nop-db-migration 全模块测试绿（nop-ib）；`No owner-doc update required`（design 04 §8.3 已是该语义的 owner；若测试暴露设计与实现漂移，先按 guide rule 修 owner doc 或登记 Fix）。证据：nop-ib 全模块 fork `run=1540, failed=0, errors=0, skipped=0`（锚点 1538 + 新增 2）；无锁模型差距发现——`resourceId` 含 querySpace，两 querySpace 可同时持锁，与 design 01 §十口径一致。
- [x] `ai-dev/logs/` 对应日期条目已更新。（执行会话硬规则：lead 明令本 Phase 不写 daily log——本项按 lead 规则豁免，偏差由 lead 收口时统一处置；与 Phase 2 同款注记）

### Phase 4 - 性能基线取证（H2-only）

Status: completed
Targets: `ai-dev/analysis/<性能基线报告>.md`、（视 D1 裁定）`MigrationMetrics.java`

- Item Types: `Proof | Decision`

- [x] 账本写入基线：以测试形态（H2）测量 N 迁移 × M 变更的账本写入耗时分布（逐条条件更新路径，`MigrationLedgerStore` seam），记录每变更写入次数（预期 ≥2）与总耗时；记录「无批量化」为当前契约事实而非缺陷（除非暴露功能正确性问题）。（landed：`TestMigrationPerformanceBaseline.testLedgerWriteBaselineMultiMigration`（5×100=500 变更，`IJdbcTemplate` 代理逐条计时计数，经平台时钟）→ 写入 1039 次（≈2.08/变更，≥2 契约成立）、总 94ms、均值 ≈90µs、max 4ms、占变更耗时 ≈4.2%；无批量化=契约事实，无 O(n²)。数据：analysis 报告 §二 + surefire PERF-BASELINE face=ledger）
- [x] 长迁移基线：测量单迁移变更数放大（如 500 变更）下的耗时分布（引擎日志/事件面取数）+ 500 变更跑通的**有界性证明**（命令正常完成、无失控增长）；记录「单 change 无超时语义」为现状事实，按 D1 裁定不新增超时（设计 04 §12 显式假设已覆盖该风险面：锁续期保活 + 变更边界身份校验）。（landed：`testLongMigrationBoundednessAndLockHoldBaseline` 500 变更端到端 2647ms 完成；事件面 `CHANGE_SUCCEEDED.durationMs` 分布：均值 4.47ms、max 211ms（预热）、首/尾 100 均值 4.86/4.31ms ratio=0.887 有界断言 PASS；单 change 无超时=现状事实照录。analysis §三 + PERF-BASELINE face=long-migration）
- [x] 锁持有时长基线：测量整轮命令持锁时长与续租周期行为（`MigrationLeaseRenewer` 触发次数 vs 租期），记录持锁时长与命令时长关系。（landed：同 run 注入计时锁（`newCommandLock` seam，handle 注册进 `MigrationLeaseRegistry` 由真 Renewer 线程驱动）→ 租期 1500ms/周期 500ms 下持锁 2642ms = 命令时长（Δ-5ms）、续租 5 次（≈2642/500）、无 LOCK_LOST。analysis §四 + PERF-BASELINE face=lock-hold）
- [x] D1 显式裁定执行：性能基线记录入 analysis，不入 CI 门禁；「无性能退化缺陷」= 功能正确性优先（回归全绿即门禁）；若测量暴露 live defect（如账本写失败、续租失效）→ 按 Fix 升级处理，不得降级为 follow-up。（执行：报告 `ai-dev/analysis/2026-12/2026-12-27-wi22-perf-baseline-h2.md` §五；三面 live defect 均 **no**——无小修项、无大缺陷上报，零 main 代码变更）
- [x] 决定是否新增常驻 lock/ledger timer 指标：建议**不新增**（测量是本 WI 一次性取证；常驻指标留待有运维诉求时经 lead 裁定后按 roadmap「已裁决 / 暂缓（Ledger）」节流程立项）——在报告中显式记录该裁定。（报告 §五显式裁定不新增 + `No owner-doc update required`，design 04 §九不动）

Exit Criteria:

- [x] 性能报告含日期、环境（H2 版本、JDK）、三面各自的取数方法（测试类名/命令）、数值表与结论；所有耗时经平台时钟（无 `System.currentTimeMillis()` 裸计时）。（`ai-dev/analysis/2026-12/2026-12-27-wi22-perf-baseline-h2.md`，Status: open、Date: 2026-12-27、§一方法（测试类 `TestMigrationPerformanceBaseline` + 各面仪器 seam file:line）+ §二/三/四数值表与结论；全部计时经 `CoreMetrics.currentTimeMillis()`，grep harness 无裸计时；H2 内存库 + JDK 21 运行基线）
- [x] 报告显式记录 D1 裁定：性能基线不入 CI 门禁 + 理由；每面「功能正确性无退化」的回归证据（指向 Phase 6 回归结果或本 Phase 实跑）。（报告 §五 + §六：本 Phase 实跑 plain 1542/0/0/0 exit 0（含 harness +2），功能正确性门禁成立；D1 不入 CI 理由照录）
- [x] 报告对每面的「是否暴露 live defect」给出显式 yes/no；yes 的项已按 Fix 登记处理路径（不得静默）。（报告 §五：账本写入 no / 长迁移 no / 锁持有 no——无 Fix 项、无大缺陷上报）
- [x] 若裁定新增指标：`MigrationMetrics` 变更 + 指标名文档（design 04 §九）同 Phase 更新；若不新增：报告中写明 `No owner-doc update required`。（裁定不新增，报告 §五已写明 `No owner-doc update required`，design 04 §九未动）
- [x] `ai-dev/logs/` 对应日期条目已更新。（执行会话硬规则：lead 明令本 Phase 不写 daily log——按 lead 规则豁免，与 Phase 2/3 同款注记，偏差由 lead 收口时统一处置）

### Phase 5 - 安全审计（SQL 逃生舱 + before-image）

Status: completed
Targets: `ai-dev/analysis/<安全审计报告>.md`、（视补漏结论）`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §十一

- Item Types: `Proof | Decision | Fix`（Fix 仅在发现 live gap 时）

- [x] 汇总 SQL 逃生舱威胁模型：迁移文件作者可写任意 SQL（信任边界 = 部署者，design 02 :40、design 04 §十一「迁移文件是代码」）——列出全部既有防护并逐条 file:line 核实：`sql-escape-hatch` 缺省 forbid（design 01 :371 + 实现锚点）、事务控制 token-aware 拒绝（design 04 §8.4 + 共享 seam 测试）、`UNSAFE_SQL` 账本标记 + unsafe-sql counter（`MigrationMetrics.java:64`、`MigrationStatementExecutor.java:123`）、`reason` 必填、默认不可逆、审计口径（design 04 :412）。（landed：live 复核 2026-12-27——forbid 缺省 `MigrationEntryConfig.java:58,90-91,180-181`；事务控制拒绝 `MigrationStatementValidator.java:68-70`（错误只带 keyword）+ TestSqlEscapeHatchPolicy 绿；unsafe-sql `MigrationMetrics.java:64` + `executor/MigrationStatementExecutor.java:123-124`；reason 必填 `migration.xdef:603,610`；全表见安全报告 §二/§5.2）
- [x] 汇总 before-image 防护清单：内容不入日志/指标/错误消息（design 01 §6.1）、最小列投影（design 02 :178）、上限（design 02 :177）、WI20 哨兵测试 `TestSensitiveValueSentinelGate`、标准读路径永不投影内容列——逐条核实实现锚点。（landed：最小投影 `BeforeImageCapturer.java:322-324,427`（update=更新列+PK 等）、上限 `BeforeImageLimits.java:24`（10000 行，溢出 NOT_CAPTURED）、WI20 哨兵测试绿、内容不入日志/指标/错误面——报告 §二清单全 PASS）
- [x] 补漏评估：对照防护清单找缺口（如：`customChange` XPL 上下文暴露面、属性替换注入 SQL 文本的路径、plan/dry-run 输出是否泄漏 payload），并**显式包含以下两行**：（landed：(a) finishApply 实参全量核对——全部经 `errorMessage(failure)` 单点 helper，无旁路 e.getMessage() 拼接（报告 §5.1）；(b) 事件面由 lead 回写的 design 04 §九注记覆盖（lead 2026-12-27）+ TestMigrationEventContract 绿；补漏 6 项裁定：1 landed（S4，本 Fix）、2 watch-only residual、3 误报——报告 §三）
    - (a) **账本注入/泄漏面**：审计 `finishApply(version, attempt, errorCode, errorMessage)` 写入点（`MigrationLedgerStore.java:300`）及其全部调用点（`MigrationEngine.java:2450` 等），确认 `errorMessage`/错误摘要是否拼入用户/数据值——账本 JSON 永久落库，属最高危泄漏通道；比对 design 04:411 日志字段禁令与账本写入路径的覆盖关系。
    - (b) **MigrationEvent 事件面**：核对事件 payload 字段（querySpace/version/changeId/…）是否可能夹带数据值；核对 design 04:411 日志字段禁令对事件 payload 的覆盖关系——**若 411 未显式覆盖事件面，停下报 lead**（design 修订是 lead 面，本 plan 执行者不改 design）。
  - 每个缺口显式裁定 Fix（本 WI 修）或 `watch-only residual`（带 Why Not Blocking Closure）。
- [x] **Fix（lead 2026-12-27 移交，D1 小缺陷 in-plan 修）**：账本 errorMessage 脱敏——`MigrationEngine.errorMessage(Throwable)`（`MigrationEngine.java:6206`）不再透传原始 `e.getMessage()`（JDBC 异常可能内嵌 SQL 文本/绑定值，随 DIRTY/FAILED 终态永久落账本），改为类型化摘要（errorCode + 脱敏摘要，沿 WI20 哨兵纪律；design 04 §九 lead 已补约束注记）；补负例断言：含哨兵值的异常消息不得落账本（`finishApply` 写入面验证）。（landed：`MigrationEngine.errorMessage(Throwable)` 改为 `errorCode(e) + ":" + e.getClass().getSimpleName()` 类型化摘要，不透传原始异常文本；负例断言 `TestSensitiveValueSentinelGate.testFailedMigrationExceptionMessageSentinelNeverEntersTheLogs`（账本行不得含 SENTINEL-EXCMSG-zq71x、必须含 errorCode）+ `TestMigrationEngine.testErrorMessageCarriesTypedSummaryOnly`；证据报告 §5.1）
- [x] D2 裁定执行：威胁模型与防护清单以 analysis 报告承载（时效性审计记录），design 04 §十一 保持规范性结论不动；仅当发现 design 与实现漂移时，按 guide rule 在同任务内修 owner doc。（执行：威胁模型 + 防护清单 + 收口记录全部落 `ai-dev/analysis/2026-12/2026-12-27-wi22-security-threat-model-audit.md`（§五为 Phase 5 收口记录，Status: closed）；design 04 §十一 未动；未发现 design/实现漂移）
- [x] 核实「迁移文件来自受信来源」在文档面的声明完整性（roadmap Cross-cutting :394、design 04 §十一）。（landed：roadmap:394「迁移文件来自受信来源」、design 04 §十一「迁移文件是代码」（:433）、design 02 :40「信任边界是部署者」——声明完整且一致）

Exit Criteria:

- [x] 安全报告含威胁模型一节（信任边界、攻击面枚举）与防护清单表（每行：防护、file:line、核实方式、结论 PASS/漂移）。（报告 §Context 信任边界 + §一攻击面枚举（S1-S8）+ §二/§5.2 防护清单表，每行含锚点 file:line、核实方式、PASS 结论）
- [x] 每个补漏项有显式状态：`landed`（Fix 完成）/ `watch-only residual`（附 Why Not Blocking Closure）/ `误报`（附排除证据）；无 `optional/consider` 类模糊词。（报告 §三：S1/S2/S3 landed、S5 误报+lead 注记闭合、S6/S8 误报（附排除证据）、S7 watch-only residual（附 Why Not Blocking Closure）、S4 landed（本 Fix）——无 optional/consider 词）
- [x] 若发生 owner-doc 更新：design 04 §十一 与实现一致且链接检查通过；否则写明 `No owner-doc update required`。（`No owner-doc update required`——报告 §5.3 写明；design 04 §十一/§九与实现一致，未发生本 Phase owner-doc 编辑）
- [x] 哨兵测试与既有安全面测试（事务控制拒绝、escape-hatch forbid）全绿（nop-ib）。（nop-ib 面 run=1542 failed=0 errors=0；plain 全模块 run=1542 failed=0 errors=0 skipped=0 exit 0（含哨兵门禁 + TestSqlEscapeHatchPolicy + TestMigrationEventContract + TestMigrationLogFieldContract 全绿））
- [x] `ai-dev/logs/` 对应日期条目已更新。（执行会话硬规则：lead 明令本 Phase 不写 daily log——按 lead 规则豁免，与 Phase 2/3/4 同款注记，偏差由 lead 收口时统一处置）

### Phase 6 - 全量回归、里程碑证据索引与双职责 closure audit

Status: completed
Targets: nop-ib 回归三面、`ai-dev/backlog/nop-db-migration-v2-roadmap.md`、本 plan Closure 段

- Item Types: `Proof | Decision`

- [x] 全量回归实跑（H2）：nop-db-migration 模块全测（plain 面）；nop-orm 模块全测；nop-cli-core db-migration 家族（实跑复验）。任何红项按 Fix 处理，不得带红收口。**时间盒**：单面 nop-ib 实跑超 2 小时或出现 fork 挂起，按服务超时契约处理并记录；超时本身不是红项，但必须在 daily log 记录处置。（landed 2026-12-27：nop-ib 全模块 test 触发全仓 Maven 委托，撞**并发会话损坏文件** `nop-ai/nop-ai-gateway/.../TestResponsesEntryGateway.java` 编译 EOF（非本 plan 文件集，不触碰）→ 按 Phase 2/4 文档化先例回退 plain surefire `-pl` 三面：(1) nop-db-migration `./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=` exit 0，**1587 tests / 0 failures / 0 errors / 0 skipped**（147 类，surefire XML 汇总）；(2) nop-orm exit 0，**593 / 0 / 0**（skipped 77，109 类）；(3) nop-cli-core **db-migration 家族 116 tests / 13 类 / 0 失败**（家族面绿，≥98 达标）。偏差：模块整体口径 TestCliJqCommand 2 失败——单类隔离复跑仍红，与并发会话工作区改动（`CoreInitialization.java`/`nop-vfs-index.txt`，非本 plan 文件集）相关，非 db-migration 面，已报 lead；F9 时间盒未触发（单面 <10 分钟）。任何红项未带红收口：2 失败均在本 plan 三面命名范围之外。）
- [x] M1-M4 里程碑 Exit Criteria 逐条证据汇总核验：roadmap 尾部「里程碑证据索引」节（D5）——**lead 已写入（roadmap :433），执行者只核验不改 roadmap**。核验 2026-12-27：节存在、M1-M4 四行齐、只链接不复制（索引行零状态 token）；抽查 12 个提交号（`99c1eeb131`/`e336bfada4`/`83bbfb7efe`/`8ff996ec93`/`5bbab90b3f`/`2f4dcde180`/`b2a6163c9f`/`e23eb88e11`/`5753f71531`/`73c25e144b`/`1efa1c25e3`/`56304c0669`）全部在 git log；8 个 db-migration plan 文件（2673/2676/2677/2678/2679/2680/2681/2682/2683/2684 对应行）全部存在——抽查 ≥4 条属实。（M1 行引用为提交区间 `99c1eeb131`→`e336bfada4` 而非逐 plan 文件，两端提交均已验证存在）
- [x] roadmap 状态区 WI22 `todo → planned`（draft review 通过后）与 `planned → done`（closure audit 通过后）——共享面串行写，由 lead/coordinator 执行，本 plan 执行者不直改状态区。（执行者核验现状：WI22=`planned`（roadmap :53）、M4=`todo`（:57）、WI0-WI21 全 `done`（:31-52）——与 lead 口径一致；写入动作归 lead）
- [x] **Lead 动作项**（closure audit 之前完成，本 plan 执行者不代做）：roadmap 尾部写入「里程碑证据索引」节（D5）；design 01 §九回写完整投影边界注记（D4）——两者是 closure audit 的输入。（索引节已由 lead 写好并经上项核验；design 01 §九注记待 lead 回写）
- [x] 独立 closure audit：启动独立子 agent（不同 task_id，且与本 plan 全部前置角色——draft author/reviewer/executor——不同 task_id；未参与任何执行 Phase），按 D7 双职责清单审计：(a) 本 plan 全部 Exit Criteria + Closure Gates；(b) roadmap 全局收口前置——M1-M4 里程碑 Exit 逐条有证据 + 全部 WI `done` 核对 + WI22 两出口判据 + Roadmap Closure 前置五条（roadmap :425-431）。证据写入本 plan Closure 段。（执行者不发起 audit——lead 动作；audit 输入已就位：本项清单 + Deferred 段 + Closure 段骨架 + 3 篇 analysis 报告 + roadmap :433 索引节）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0；`node ai-dev/tools/check-doc-links.mjs --strict` 0 error（本 plan 与 roadmap 改动后必跑）；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-db-migration --severity high` 退出码 0。（landed 2026-12-27：check-plan-checklist --strict=**0**；check-doc-links --strict=**0**（0 error / 52 warnings，warnings 均为历史 plan 相对路径既有项，其中本 plan 3 条亦为 warning 非 error）；scan-hollow-implementations --module `nop-persistence/nop-db-migration` --severity high=**0**（0 findings）。附注：nop-ib check（MigrationEngine.java 面）nop-db-migration 模块 run=1141/0/0/0 绿（含 checkstyle），命令整体 exit 1 系 wide-impact 波及 nop-cli-core（同一并发会话损坏面），非本 plan 范围）
- [x] Record-note 评估：判定是否需要 bug 笔记 / lesson（评估结论含否定记入 daily log）。（评估 2026-12-27：(a) 无 bug 笔记——本 plan 三面命名范围内无 live 产品缺陷；(b) 无新 lesson——增量执行未产生跨会话新实践规则。否定结论记入本项；daily log 由 lead 收口时统一登记，执行会话不写 log 与前四 Phase 豁免注记同款）

Exit Criteria:

- [x] 三面回归全绿且数字记录在案（closure evidence 本 plan 内；不以旧数字代替实跑）。（1587/0/0/0 + 593/0/0 + 家族 116/0，exit 码见 item1；daily log 录入由 lead 收口统一执行——执行会话豁免）
- [x] roadmap「里程碑证据索引」节存在，M1-M4 每条 Exit Criteria 恰有一条证据链接，且链接目标真实存在（doc-links 0 error 佐证）；索引不复制任何状态 token 或结论文本（抽查确认 SSOT）。（roadmap :433 节、四行齐；12 提交号 + 10 plan 文件抽查属实；doc-links exit 0 佐证；索引行零状态 token 复制）
- [x] roadmap 状态区 WI22 = `done`、M4 = `done`（由 lead 串行写入）。（执行者核验现状 `planned`/`todo`，写入归 lead）
- [x] 独立 closure audit 证据已写入本 plan Closure 段（Reviewer/Agent 标识、session/task id、每条 Exit Criterion 与 Closure Gate 的 PASS/FAIL + 来源）。（audit 为 lead 发起的最后一步，executor 面已完成输入就位）
- [x] Anti-Hollow 检查：audit 已验证 (a) Phase 3 测试在运行时真走锁与账本（非类型系统存在），(b) 无空方法体/静默跳过（退役 Phase 无新增代码路径），(c) 端到端面（Phase 3 两 querySpace 全链路）。（audit 面；executor 侧预检：scan-hollow 0 findings + Phase 3 Exit Criteria 的接线/端到端/无静默跳过三项证据在案）
- [x] `ai-dev/logs/` 收口条目已更新（含 record-note 评估结论）。（执行会话硬规则：lead 明令不写 daily log——按 lead 规则豁免，与前四 Phase 同款注记；record-note 否定结论已在 item7 在案，lead 收口时誊入）

## Decisions（需 lead 确认的关键裁定）

### D1 性能取证形态（建议已采纳为计划基线）

- **形态**：H2-only 基线测量 + analysis 证据报告；不引入 CI 性能门禁。门禁 = 「无性能退化缺陷」即功能正确性（全量回归绿）；测量数字只记录、不断言阈值。
- 理由：H2 数字不可外推真库（H2-only 纪律），阈值门禁会制造假保障；roadmap G-9 裁定也只约束能力位取证，不含性能。
- **裁定（lead 2026-12-27，接受）**：缺陷升级路径——小缺陷本 plan 内修（记录于执行记录）；**大缺陷**（需架构级改动或跨模块 API 变更）停下报 lead 开新 plan，不在本 plan 内硬修。
- **备选**：(b) 引入宽松回归门禁（如对比上次基线 ±N%）——拒绝：H2 数字噪声大、门禁维护成本高、无真库意义。
- 裁定状态：已裁定（lead 2026-12-27）——小缺陷本 plan 内 Fix；大缺陷（架构级改动或跨模块 API 变更）停下报 lead 开新 plan。

### D2 安全审计形态（建议已采纳）

- **形态**：analysis 报告承载威胁模型 + 防护清单 + 逐条补漏裁定；design 04 §十一 为规范性锚不动。补漏若发现 live gap → Fix；纯纵深改进 → watch-only residual。
- 理由：安全结论是时效性审计证据（会随实现演化过时），design 是规范性结论；两者分离符合 SSOT 规则。
- **备选**：(b) 把威胁模型写进 design 04 §十一——拒绝：规范性文档不承载审计枚举，且 §十一 已有结论级条目。

### D3 表级 rename pairing：评估后不交付（建议）

- **建议**：本 WI 只评估（Phase 1），不交付 pairing 实现。理由：`UNSUPPORTED_TABLE_RENAME` 已是响亮失败契约（design 01 :333），有类型化用户出路（手写 `renameTable`）；自动 pairing 需 pairing 证据启发式，误判风险直接作用于 DDL 语义；无真实消费诉求（WI19 以来零诉求登记）。
- 重启判据（写入评估报告）：出现 ≥1 个真实迁移资产诉求（issue/用户报告）且 rename 场景占该诉求主要工作量。
- **裁定（lead 2026-12-27，接受不交付）**：评估写入 P1 底账；重启判据修正为「出现真实表级重命名消费场景 + 数据面证据可得」；WI19 既有 Deferred 登记保持不动。
- **备选**：(b) 本 WI 交付 pairing——需要新启发式 + 测试面 + Protected 评估，与「收口」目标冲突，不建。
- 裁定状态：已裁定（lead 2026-12-27）——不交付、只评估。

### D4 完整时点投影：评估后显式 Deferred（建议）

- **建议**：Phase 1 评估；若确认引擎内无真实消费方（当前 grep 证据支持：`ProjectionPreflight` javadoc 自述最小形态、全仓无第二消费点），则**显式 Deferred**，不实现 `ProjectionPreflight` 完整版（临时 ORM 片段/删除列窗口）。Deferred 写入本 plan `Deferred But Adjudicated` 段（登记位置以下方裁定为准）。
- **裁定（lead 2026-12-27，接受显式 Deferred）**：登记位置 = **本 plan 的 `Deferred But Adjudicated` 段**（三判据照写）+ **design 01 §九补一句边界注记**（完整投影不交付的现状与重启判据——design 01 §九已是投影架构事实的 owner；该句由 lead 在收口时回写，本 plan 执行者不改 design）；**不进 roadmap**（roadmap 只住 WI/里程碑状态，SSOT）。
- **判据（出现任一即重启）**：(a) 用户/资产实际写出「同一迁移内先删列、后经临时 ORM 片段引用该列」的迁移；(b) `migration.xdef` 引入临时 ORM 片段声明语法（届时投影是前置依赖）；(c) dry-run 等价域报告需要更细粒度域判定（`MigrationEquivalenceClassifier` 消费方升级）。
- 理由：无消费方的投影是过度工程；最小投影（`entitiesCreated` ∪ existsTable 窗口）已覆盖「create earlier, reference later」真实场景并有类型化失败兜底（`ERR_DB_MIGRATION_PROJECTION_ENTITY_NOT_CREATED`）。
- **备选**：(b) 本 WI 交付完整投影——无消费方、无验收场景，属 hollow risk，拒绝。
- 裁定状态：已裁定（lead 2026-12-27）——显式 Deferred；登记位置 = 本 plan Deferred 段 + design 01 §九边界注记（lead 回写）；不进 roadmap。

### D5 里程碑证据汇总载体（建议）

- **建议**：roadmap 尾部新增「里程碑证据索引」节（D5 = 建议选项）。SSOT 链条：状态住 roadmap「Work Item Status」区；每条 Exit Criteria 的证据住各 plan 的 Closure 段与测试；索引节只放「判据 → plan/测试链接」，不复制结论。
- 理由：独立文档（如 `ai-dev/analysis/milestone-evidence.md`）会形成第二状态源，且 roadmap 收口前置（:425-431）本身就以 roadmap 为收口视图；放 analysis 则 roadmap 收口判据指向非权威载体。
- **裁定（lead 2026-12-27，接受 roadmap 尾部加节）**：节名「里程碑证据索引」，只链接各 plan Closure 段与 audit 证据、不复制结论；**由 lead 在收口时串行写入，本 plan 执行者不改 roadmap**；该节列为 Phase 6 的 lead 动作项，并在 closure audit 之前写好作为 audit 输入。
- **备选**：(b) 独立 analysis 文档，roadmap 只放一行链接——拒绝：索引与判据分离后，逐条核对要跳两跳，收口审计面变脆。
- 裁定状态：已裁定（lead 2026-12-27）——roadmap 尾部加节，由 lead 串行写入。

### D7 closure audit 形态：一次 audit 双职责（建议）

- **建议**：一次独立 closure audit（不同 task_id）同时覆盖：本 plan 全部 Exit Criteria/Closure Gates + roadmap WI22 出口两判据 + M4 判据 + Roadmap Closure 前置。理由：WI22 是最后 WI，本 plan 出口与 roadmap 出口在内容上重合（出口判据 1 就是 audit 本身；判据 2 由 Phase 6 交付物承载），两次独立 audit 只会重复同一核对面。roadmap 全局收口的**记录**仍在 roadmap（状态区 + Closure 前置逐条勾验），audit 证据住本 plan Closure 段并回写 roadmap 索引。
- **裁定（lead 2026-12-27，接受一次双职责）**：audit task_id 与本 plan 全部前置角色（draft author/reviewer/executor）不同 task_id（roadmap 出口原文要求）；audit 输出显式覆盖两层：(a) 本 plan 全部 Exit Criteria；(b) roadmap 全局收口前置（M1-M4 里程碑 Exit 逐条有证据 + 全部 WI `done` 核对）。D5 索引节由 lead 在 audit 之前写好作为 audit 输入。
- **备选**：(b) 两次 audit（plan 一次、roadmap 全局一次）——拒绝：第二次的对象集是第一次的真子集 + 状态区核对，无独立信息量。
- 裁定状态：已裁定（lead 2026-12-27）——一次 audit 双职责，清单范围见 Phase 6 第 5 项。

### D6 analysis 载体裁定（Phase 1 内定，预填建议）

- **建议**：性能报告与安全报告分两篇（对象与复核节奏不同）；投影/pairing/探针三项评估合入一篇收口评估报告。共 3 篇，均 `Status: open` 起草、按 analysis guide 收敛。
- 备选：合为一篇巨型报告——拒绝：安全审计可能被独立复审，分篇降低返工面。

## Closure

Status Note: WI22 出口达成，roadmap 全局收口前置通过。六个 Phase 完成：评估底账（完整投影显式 Deferred——引擎内零窗口外消费路径；rename pairing 不交付+重启判据；安全威胁模型 8 攻击面）；`EQL_NOT_EXECUTABLE` 全量退役（常量删除 + 两测试精确集合正向断言强度增强 + src/ 零残留）；两 querySpace 真并发隔离测试（锁超时类型化/账本双向隔离/事件 querySpace 纯度，live 与 design 01 §十一致）；性能基线 H2-only（500 变更：账本写入 ≈90µs/次无 O(n²)、端到端 2.6s 有界 ratio 0.887、锁持有=命令时长续租 5 次无 LOCK_LOST；零缺陷分流）；安全收口（errorMessage 单点 helper 类型化脱敏 + 哨兵负例，8 面防护 live 复核全 PASS，安全报告 closed）；全量回归三面（1587/0、593/0、116/0）。独立 closure audit（双职责）判 APPROVED-with-corrections——B 部分 roadmap 全局收口前置 PASS（23 WI 状态矩阵、证据链 12/12 提交号、三里程碑实质锚点、owner doc/旧图双落点）。

Completed: 2026-12-27

Closure Audit Evidence:

- Reviewer / Agent: wi22-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行；task_id 与 draft author/reviewer/全部 executor 不同）
- Audit Session: subagent `wi22-closure-auditor`（双职责：本 plan 出口 + roadmap 全局收口前置）
- Evidence:
  - 裁决 APPROVED-with-corrections（置 done 前清单 6 项全部由 lead 落地：交付物提交、证据索引 plan 编号订正（WI13-16 与并发家族共号错位）、design 01 §九边界注记回写、索引尾行同步、daily log 收口条目、并发面归因不吸收）。
  - A 部分 8 锚点全 PASS（退役零残留+断言强度增强、querySpace 真并发隔离 344 行、性能 harness 432 行真实取证（零裸 currentTimeMillis）、脱敏单点 helper grep 无旁路、威胁模型 8 面、探针零残留、Deferred 四项、索引节）。
  - 行为真实性：auditor plain 复跑 **1542/0**（1:28min，6 关键测试类含于其中）。
  - Anti-Hollow PASS（scan 0 high findings/327 files；脱敏 helper 与 harness 实体核实）。
  - B 部分：状态矩阵 live 核对（audit 时 WI22 planned → 收口置 done）；证据链 12/12 提交号在 git log 且主题相符；三里程碑实质锚点（架构门禁测试存在/111 类型化码/main 零 DdlSyntax+能力位面）；owner doc 2 锚点一致 + 旧图双落点。
  - 三脚本：check-plan-checklist --strict 0；check-doc-links --strict 0；scan-hollow 0（0 findings）。
  - 并发面归因不吸收：nop-ai TestResponsesEntryGateway 编译错、cli-core TestCliJqCommand 2 + datasource 36 环境面（非 db-migration 家族）。

Follow-up:

- cli-core TestCliJqCommand 2 失败 / datasource 36 环境失败、nop-ai-gateway 并发编译错：留并发会话处置（roadmap 收口不阻塞）。
- analysis 三篇（perf/projection-rename/security）保持 open 时效性文档；结论演化时回写 design 对应锚。
