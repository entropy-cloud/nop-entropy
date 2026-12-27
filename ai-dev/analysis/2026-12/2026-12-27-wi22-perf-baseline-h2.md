# WI22 Phase 4 性能基线取证（H2-only）——账本写入 / 长迁移 / 锁持有

> Status: open
> Date: 2026-12-27
> Scope: `nop-persistence/nop-db-migration`（H2-only，plan 2684 WI22 Phase 4，D1 裁定执行）
> Conclusion: 无 live 性能缺陷（三面功能正确性均成立）：账本写入 ~90µs/次、占变更耗时 ~4%；500 变更端到端 2.6s 且首尾分布有界（ratio 0.887）；锁持有 = 命令时长（Δ-5ms），续租按租期 1/3 周期真实发生（1500ms 租期 / 500ms 周期 / 5 次）。D1 执行：基线落本报告、不入 CI 门禁；不新增常驻 timer 指标。

## 一、背景与测量方法

Plan `ai-dev/plans/2684-wi22-hardening-closure.md` Phase 4 要求在 H2-only 纪律下对三面做基线取证：账本写入、长迁移（500 变更量级）、锁持有。D1 已裁定：基线只记录、不入 CI 门禁；门禁 = 功能正确性（回归全绿）。

**测量载体**：`TestMigrationPerformanceBaseline`（test scope，`nop-persistence/nop-db-migration/src/test/java/io/nop/db/migration/core/`），零裸 JDBC，全部计时经平台时钟 `io.nop.api.core.time.CoreMetrics.currentTimeMillis()`（引擎同源，`MigrationEngine.java:588/:2326/:2495`），无 `System.currentTimeMillis()` 裸计时。

取数点（三个测量面各自由同一 harness 的不同仪器面取数）：

| 面 | 仪器 | 依据 seam |
|---|---|---|
| 账本写入 | `LedgerWriteRecording`（`IJdbcTemplate` 动态代理包装）：凡 SQL 文本含 `nop_db_migration_history` 的执行语句逐条计时/计数 | `MigrationLedgerStore` 逐条条件更新（`finishApply`，`MigrationLedgerStore.java:300`） |
| 长迁移 | 事件面 `CHANGE_SUCCEEDED.durationMs`（WI20 `durationMs` 契约）+ `COMMAND_FINISHED.durationMs` | `MigrationEngine.java:2511`（per-change 计时）、`:606`（命令级） |
| 锁持有 | `TimedMigrationLock`（`newCommandLock` 测试 seam，`MigrationEngine.java:570`）：acquire→release 计时 + handle `renew()` 计数（renewer 线程按租期 1/3 周期触发，`MigrationLeaseRenewer`） | `ResourceLockMigrationLock` + `MigrationLeaseRenewer` 契约 |

环境：H2 内存库（`com.h2database:h2:2.4.240`，`jdbc:h2:mem:<name>-<uuid>` fork 安全）、运行 JDK zulu-26.0.1（全仓 `maven.compiler.release=21` 基线）、负载极高共享构建服务（nop-ib 队列拥塞，数字含排队噪声，仅作基线不作阈值）。

## 二、账本写入基线（Face 1）

方法：5 migrations × 100 changes = 500 变更，单次 `engine.migrate`（`testLedgerWriteBaselineMultiMigration`）；逐条账本写入经 `IJdbcTemplate` 代理计时/计数（凡 SQL 文本含 `nop_db_migration_history` / `nop_db_migration_change` 的执行语句）。

| 指标 | 数值 |
|---|---|
| 总变更数 | 500（5 × 100） |
| 命令墙钟 | 2407 ms |
| 账本写入次数 | 1039（≈2.08 次/变更，≥2 契约成立：change 行 intent+终态 + history 行 intent+终态） |
| 账本写入总耗时 | 94 ms |
| 单次写入均值 | ≈90 µs |
| 单次写入最大 | 4 ms |
| 变更均值耗时 | 4.46 ms（变更耗时合计 2232 ms） |
| 账本写入占变更耗时比 | ≈4.2% |

结论：**无批量化是当前契约事实而非缺陷**（fencing 语义要求条件更新，plan Current Baseline 已裁定）；写入成本占变更耗时 ~4%，逐条条件更新在 H2 基线下不构成瓶颈路径，无 O(n²) 迹象（写入次数线性：1039 ≈ 2×500 + history 行级 5×~8）。无 live defect。

## 三、长迁移基线（Face 2）

方法：单 migration × 500 changes 端到端跑通（`testLongMigrationBoundednessAndLockHoldBaseline`）；耗时经事件面 `CHANGE_SUCCEEDED.durationMs`（WI20 契约）与 `COMMAND_FINISHED.durationMs` 取数；有界性 = 命令正常完成 + 首尾 100 变更均值比有界（断言 <10x，实测远低于）。

| 指标 | 数值 |
|---|---|
| 变更数 | 500（其中每 50 个含 1 个 pacing pause 变更，作锁续租负载，非计时口径） |
| 命令墙钟（端到端） | 2647 ms |
| 单变更均值 | 4.47 ms |
| 单变更最大 | 211 ms（首事务/DDL 预热，非尾部） |
| 首 100 均值 / 尾 100 均值 | 4.86 ms / 4.31 ms，ratio = 0.887 |
| 有界性断言 | PASS（命令正常完成、无失控增长） |

结论：**有界性证明成立**——500 变更线性完成，分布平稳（尾/首比 <1）。「单 change 无超时语义」为现状事实（`MigrationEngine.java` 仅 `lockWaitTimeout`），按 D1 不新增超时；design 04 §12 的显式假设（锁续期保活 + 变更边界身份校验）在 Face 3 实测中得到行为佐证。无 live defect。

## 四、锁持有基线（Face 3）

方法：同一次 500 变更命令（Face 2 同 run），经 `newCommandLock` 测试 seam（`MigrationEngine.java:570`）注入计时锁：acquire→release 经平台时钟计时；handle 注册进 `MigrationLeaseRegistry`，续租由真 `MigrationLeaseRenewer` 线程按租期 1/3 周期驱动并计数。

| 指标 | 数值 |
|---|---|
| 租期 / 续租周期 | 1500 ms / 500 ms（周期 = 租期 1/3，`IMigrationLock.getRenewalPeriodMillis` 契约） |
| 命令时长（墙钟） | 2647 ms |
| 锁持有时长 | 2642 ms（= 命令时长，Δ = -5 ms，锁包络覆盖全命令） |
| 续租次数 | 5（≈ 命令时长 / 周期 = 2642/500 ≈ 5.3，吻合） |
| 续租失效 / LOCK_LOST | 无（命令 SUCCEEDED） |

结论：持锁时长 = 命令时长（锁包络 D10 全程覆盖）；续租行为与租期 1/3 周期契约吻合、无失效。锁面无 timer 指标属现状（design 04 §九无 lock timer），本 Phase 裁定不新增（见 §五）。无 live defect。

## 五、D1 裁定执行与缺陷分流

- **D1**：性能基线落本报告（analysis，时效性证据），不入 CI 门禁；理由：H2 数字不可外推真库（H2-only 纪律），阈值门禁制造假保障；门禁 = 功能正确性（回归全绿，见 Phase 6 回归面）。
- **是否新增常驻 lock/ledger timer 指标**：**不新增**。测量是本 WI 一次性取证；常驻指标留待有运维诉求时经 lead 裁定按 roadmap「已裁决 / 暂缓（Ledger）」节流程立项。故 `No owner-doc update required`（design 04 §九指标表不动）。
- **live defect 分流**（每面显式裁定）：
  - 账本写入：**no**（写入次数/耗时线性、fencing 条件更新语义完整；「无批量化」= 契约事实）。
  - 长迁移：**no**（有界性成立、无 O(n²)/阻塞放大）。
  - 锁持有：**no**（续租按契约周期发生、持锁 = 命令时长、无 LOCK_LOST）。
  - 综合：无小修项、无大缺陷上报——本 Phase 零 Fix、零 main 代码变更（唯一代码面新增是 test scope 测量 harness）。

## 六、回归证据

- nop-db-migration plain 全模块实跑（文档化回退口径，无 `-Dtest` 过滤）：`JAVA_HOME=…/zulu-26.0.1/Contents/Home ./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=` → **Tests run: 1542, Failures: 0, Errors: 0, Skipped: 0，BUILD SUCCESS，exit 0**（2026-12-27 实跑；锚点 1540 + 本 Phase 新增 2 个测量测试）；含 `TestMigrationPerformanceBaseline` 2/2 绿——三面「功能正确性无退化」回归证据成立（D1 门禁口径）。
- 三脚本（Phase 4 口径）：`check-plan-checklist.mjs --strict`、`check-doc-links.mjs --strict`、`scan-hollow-implementations.mjs --module nop-persistence/nop-db-migration --severity high` 三脚本退出码均 **0**（2026-12-27 实跑，含本报告与本 plan 改动后）。

## 七、偏差登记

- 测量 harness 首版两处仪器缺口在实跑中修正（非产品缺陷）：(a) 账本 SQL 匹配需大小写不敏感且覆盖 change 行表（`nop_db_migration_change`），否则只计到 history 面；(b) 500 变更在 H2 内存库 <1.5s 完成，短租期续租验证需每 50 变更注入 200ms pacing 变更使命令真实越过租期。
- nop-ib 队列被并发会话大任务占满（pending 4+），本轮编译与回归走文档化 plain Maven 回退（无 `-Dtest` 过滤口径用于最终回归；聚焦迭代用 `-Dtest` 只跑新测试，最终回归数字以全模块实跑为准）。
- 共享环境负载极高：绝对数值含噪声，仅作 H2 基线记录（D1 本就不设阈值）。
