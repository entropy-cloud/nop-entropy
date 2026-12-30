# 2721 — 单元测试 DB schema 快照复用（RUNSCRIPT 恢复 + 快照产物自动清理）

> Plan Status: COMPLETED（执行独立完成；G1-G3 全达成，G4 正确性达成、wall-time 目标实测未达成——见 Execution D 偏离记录）
> Plan ID: 2721
> Date: 2026-12-30
> Roadmap: 无既有 roadmap 行——平台测试基建优化（需求来源：erp 全量测试实测每方法从零建全 schema，assets 单模块 504 次初始化 × 190 表 = 95,760 条 DDL，maven-full 全仓 >26 分钟；用户需求「每个 test 用独立 db + orm 初始化一次空库存固定位置 + 特殊参数识别 + 复制复用 + 新建 db 自动删除避免资源泄漏」）
> Owner doc: nop-autotest-junit（`NopTestConfigProcessor` / `JunitAutoTestCase`）+ 本计划为新 owner doc 面（落 docs/dev-guide 或 ai-dev/design，执行时按 doc-index 归位）
> Consumer: nop-app-erp（9 service 模块 ~1,901 tests + app-erp-all 集成域）

## Purpose

单元测试 `localDb=true, initDatabaseSchema=true` 时，当前每个测试方法都从零执行全量 DDL 建库（实测 assets：每方法 190 表 + ~211 索引，单方法 ~0.3s，46 类 ×504 次初始化 = 95,760 条 CREATE + 11 万条 CREATE INDEX + 数百 MB DDL 日志）。本计划增加 **opt-in 的 schema 快照复用**：同一签名（orm 模型集 + 平台版本 + dialect + 种子面）只完整建库一次并固化为快照，后续方法用 H2 `RUNSCRIPT` 一次性灌入恢复，语义等价、隔离不变（仍是每方法独立 mem 库），并保证快照产物不泄漏。

## Baseline（已核验事实，2026-12-30）

- 挂点 1（URL 层）：`nop-autotest/nop-autotest-junit/src/main/java/io/nop/autotest/junit/NopTestConfigProcessor.java:39`——`localDb()` 时设 `jdbc:h2:mem:<UUID>;CASE_INSENSITIVE_IDENTIFIERS=TRUE`。mem 库随 JVM 退出消亡（当前即无 db 文件泄漏面）。
- 挂点 2（建表层）：`nop-persistence/nop-orm/src/main/java/io/nop/orm/initialize/DataBaseSchemaInitializer.java:76/92`——建表前 `existsTable(querySpace, tableName)` 短路检查（含分片分支；`JdbcTemplateImpl.java:598-621` 探测实现）。**短路推论成立（H2 2.4.240 实测复核）：RUNSCRIPT 预灌 schema 后 initializer 全部跳过，orm 核心零改动。**附带：`AutoTestCaseDataBaseInitializer.createSingleTable` 子集建表路径预灌后每表抛一次异常被吞（行为正确、噪音日志，可接受）。
- H2 能力（review-2721 实测）：URL 追加 `RUNSCRIPT FROM` **不合法**（90046 格式错）；`INIT=RUNSCRIPT` 在**每次物理连接**重放 → HikariCP 多连接池（`nop-dao/_vfs/nop/dao/beans/dao-defaults.beans.xml:50-56`）第 2 条连接即 `Table already exists`——**URL 级方案不可用**。合法路径 = 对 mem URL 手动 DriverManager 连接**显式执行一次** `RUNSCRIPT FROM '<file>'`（语句级）；`SCRIPT TO` 导出实测正常。
- mem 库生命周期（泄漏面，硬约束）：mem 库随最后连接关闭消亡——若用 `DB_CLOSE_DELAY=-1` 预建驻留，**每方法 UUID 库会驻留到 JVM 末（504 方法 × schema 内存占用 = 内存泄漏）**。处置 = 每方法 teardown 显式 `SHUTDOWN`（或等价释放），纳入 AC 硬验收。
- 失效键素材：orm 模型面（按 ModuleManager 装载约定 `**/orm/app.orm.xml` + main 虚拟路径，见 D2；非 classpath 通配）、nop 平台版本、dialect（H2 固定）、init-data 种子集（若种子在 schema 初始化后、快照导出前装载，会进快照——键必须纳入）。执行时以实际装载时序实测为准回填本节。
- 隔离约束（不可破坏）：每方法独立库（mem UUID 现状保持）；Nop 全局单例（ResourceComponentManager/CoreInitialization/测试可改 CoreMetrics 时钟）决定**禁止跨类共享容器**——本计划不触碰容器层，只消除 DDL 乘法。
- 平台仓库工作区有并行脏面（ai-dev/ 下多处 M）——提交显式 pathspec；ERP 宿主仓验证不动其脏面。

## Goals（Item Types: `Feature`/`Proof`）

- [ ] G1（Feature）：opt-in 参数（sysprop，如 `nop.autotest.db.snapshot.enabled`，默认 false 零迁移）+ 快照存储层：签名键构建、快照生成（`SCRIPT TO` 原子落盘）、命中恢复（**容器初始化前对 mem URL 显式执行一次 `RUNSCRIPT FROM` 语句级恢复**，非 URL INIT）、**产物自动清理**（键失配删除限同 key 前缀空间 + 启动期年龄/容量清扫 + 生成写临时文件原子改名防半文件 + 存活宽限期防误删并行 fork 在用快照）。
- [ ] G2（Feature）：失败自愈——RUNSCRIPT 失败/快照损坏时删除坏快照并回退原生建库路径（宁可重建不可带病恢复）。
- [ ] G3（Proof）：nop-entropy 平台自测——nop-autotest-junit 新增单测（同键二次上下文命中快照、失配键删除、RUNSCRIPT 失败回退、清理行为）+ 既有模块回归绿。
- [ ] G4（Proof）：erp 宿主实测——nop-autotest-junit `mvn install` 本地仓后，erp assets 模块开关对比：关闭/开启各跑一次，开启态 370t/0F0E 且 wall time 下降（记录两个数字）；**内存驻留核验：开启态跑完后 JVM 无残留 mem 库（每方法 SHUTDOWN 落实，单测断言）**；再抽 1 个模块（建议 contract，种子面不同）复验。证据落本计划 Execution。

## Non-Goals

- 不做跨类容器/IoC 共享（Nop 全局单例架构下禁止，见 Baseline 隔离约束）。
- 不做文件库 filecopy 模式（v1 只做 mem + RUNSCRIPT——mem 随 JVM 消亡，**无 db 文件泄漏面**；filecopy 留待后续按需）。
- 不改 `DataBaseSchemaInitializer` / orm 核心（existsTable 短路已覆盖）。
- 不默认启用：不动任何 erp 测试类与 @NopTestConfig 注解（sysprop 开关）。
- 不承诺 maven-full 全量时长目标（容器重载是另一半天花板；本计划只消除 DDL 乘法）。

## Decisions

- **D1 开关与恢复机制（review-2721 M1 修订）**：sysprop `nop.autotest.db.snapshot.enabled`（boolean，缺省 false），在 `NopTestConfigProcessor.process()` 的 `localDb()` 分支读取。命中态流程：① mem URL 附 `DB_CLOSE_DELAY=-1` 使预灌库跨连接存活；② 容器初始化**前**（测试框架 setup 早期，早于 Hikari 首连）用 DriverManager 对该 URL 显式执行一次 `RUNSCRIPT FROM '<snapshot>'`（语句级，非 URL INIT）；③ Hikari 首连即命中已建 schema，initializer existsTable 全短路；④ **每方法 teardown 显式 `SHUTDOWN` 该 UUID 库**（强制释放 mem 驻留——无 SHUTDOWN 即内存泄漏，AC 硬验收）。未命中态：现状路径一字不动（正常建库）。非 localDb 或未启用 → 零变化。
- **D2 签名键（review-2721 M2 修订）**：orm 模型实际装载源 = `ModuleManager.getAllModuleResourcesInModules(modules, "orm/app.orm.xml")` + `/main/orm/app.orm.xml`（`OrmModelLoader.java:44,60`），非 classpath 通配。但键构建时点（`NopTestConfigProcessor`，早于 `CoreInitialization.initialize()`）ModuleManager 未就绪 → 键素材改为按固定资源约定扫描：classpath `**/orm/app.orm.xml`（+ main 虚拟路径对应面）内容 hash + nop 版本 + dialect 标识 + 种子文件集 hash（若实测种子进快照，见 D3）。**残余风险显式登记**：启用模块集差异（不同测试模块 classpath 不同→扫描天然不同，键随之不同，安全方向）；扫描面与 ModuleManager 实际装载面若存在偏差（如非约定路径的 orm 资源），键可能漏素材——执行时抽查 1-2 个模块比对扫描面 vs 初始化器实际建表集合，偏差则升级素材并如实记录。
- **D3 快照生成时序（review-2721 M3 修订）**：未命中 → 本次方法走原生建库；导出窗**钉死在「schema DDL 完成后、`AutoTestCaseDataBaseInitializer.initialize()` 任何数据装载之前」**（DDL 在 `AutoTestCase.java:219` container.restart() 的 @PostConstruct 期执行；数据装载在其后 `initDao()` :159-177 的 executeInitSqls/loadInputData）——**若导出落在数据装载后，快照会含首方法输入数据，跨测试静默污染，一票否决**。导出用 DriverManager 手动连已知 mem URL 执行 `SCRIPT TO <tmp>` 原子改名 `<key>.sql`（不依赖容器 jdbcTemplate 时点）。并发 fork 允许重复导出，原子改名保证无半文件。执行时实测 `enableDataDomain` 等种子是否确实落在装载窗内并如实登记。
- **D4 清理（资源泄漏硬要求；review-2721 补存活宽限）**：①键失配即删——限同 key 前缀空间（目录 `<dir>/<key前8位>/` 分片），防误删其他模块快照；②启动清扫：超过 7 天删除（常量可配）；③容量上限（200MB，LRU）；④**存活宽限期**：清扫跳过最近 N 分钟（如 10min）内 mtime 的文件，防误删并行存活 fork 正在使用的快照（POSIX unlink-while-open 无害但 Windows 锁文件，跨平台稳妥）；⑤v1 mem 模式无随机 db 文件落盘，唯一落盘产物 = 快照 .sql + 其三档清理；`DB_CLOSE_DELAY=-1` 的 mem 驻留由 D1-④ 每方法 SHUTDOWN 强制释放（内存泄漏面关闭）。
- **D5 失败自愈（语句级，review-2721 minor-2 修订）**：恢复在自己 hook 内执行——命中态先做轻量校验（文件存在 + 非空 + 头部形态），RUNSCRIPT 执行失败（文件缺失/坏 SQL，review-2721 实测均 loudly 失败）→ 删除坏快照、回退原生建库路径重试一次。注意 `SHUTDOWN` 必须以 SQL 语句执行（`;SHUTDOWN=TRUE` 作为 URL setting 在 H2 2.4.240 不合法，实测 90113）。语义 = 宁可重建不可带病。
- **D6 erp 验证口径**：assets 模块开/关对比 + contract 抽验；开关经 `mvn test -Dnop.autotest.db.snapshot.enabled=true` 传递（surefire 会转发命令行 sysprop，执行时实测确认；若不转发则用 `-DargLine` 或 surefire systemPropertyVariables 注入并如实记录）；对比指标 = wall time + tests/0F0E + 快照目录产物清单（证明清理生效：跑完后目录内只余当前键快照）。

## Phases

- [x] **P1 快照存储层**：键构建器 + 存储类（生成/命中/失配删除/年龄容量清扫/原子写）+ nop-autotest-junit 单测覆盖清理语义。（实际落位 nop-autotest-core `io.nop.autotest.core.dbsnapshot`，依赖方向 junit→core；单测 `TestAutoTestDbSnapshotStore` 11 用例在 nop-autotest-core，见 Execution A）
- [x] **P2 框架接线**：NopTestConfigProcessor opt-in + 语句级 RUNSCRIPT 预灌（DB_CLOSE_DELAY=-1 + 每方法 SHUTDOWN）+ 导出挂点 + 失败自愈；平台单测（二次上下文命中、失配重建、回退）。（导出缝落在 JunitAutoTestCase.init() 的 initBeans()/initDao() 之间——现成缝，未改平台公共类；见 Execution B/C）
- [x] **P3 平台回归**：nop-autotest-junit / nop-autotest-core 既有测试绿；受影响面 `ib-run test` 记录。（以 mvn -pl 双模块 test 替代 ib-run，全绿：core 47/47、junit 5/5 含 3 skipped-by-assumption；见 Execution E）
- [x] **P4 erp 宿主验证与交付**：mvn install 本地仓 → erp assets 开/关对比 + contract 抽验（G4 数字落档）→ owner doc/dev-guide 归位 → 显式 pathspec 提交（nop-entropy 平台写集；erp 仓无写集，验证证据落本计划）。（归位说明见 Execution F；G4 wall-time 目标实测未达成，见 Execution D）

## Acceptance Criteria

1. 默认关闭态：不设 sysprop 时，行为与现状逐字节一致（URL、建库路径、清理零变化）。
2. 开启态正确性：同签名第二次及以后的上下文以语句级 RUNSCRIPT 恢复建库，测试结果与关闭态一致（erp assets 370t/0F0E 双向验证）；快照不含任何首方法数据（导出窗单测断言：恢复库中 fixture 输入行计数=0）。
3. 失效键安全：orm 模型或种子变更后，旧快照被删除、新快照重建，不出现带病恢复（单测覆盖）。
4. 无泄漏：跑完 erp 两模块验证后，快照目录内**当前键**快照文件存留且过期/失配文件已清（单模块单键场景清单落 Execution；多模块并行时各键并存属预期）；开启态无 mem 库驻留残留（每方法 SHUTDOWN 生效，内存占用在收尾后回落）；无随机 db 文件残留。
5. 平台回归绿：nop-autotest-junit / nop-autotest-core 全部既有测试 0F0E。
6. 全部提交显式 pathspec，写集不含并行脏面；erp 宿主仓零写集。

## Execution（独立执行人 exec-2721，2026-12-30）

> 独立性：本节由计划评审（reject→修订→accept-with-findings）之外的独立执行 agent 冷启动填写。
> 源码库：nop-entropy @ /Users/abc/app/nop-entropy-wt/nop-entropy-master；erp 宿主 @ /Volumes/data2/app/nop-app-erp（只读跑测，写集为零，见 D）。

### A. 落位与实现面（P1/P2）

- 快照存储层落位 **nop-autotest-core**（非 junit 模块）：依赖方向 junit→core 单向，`JunitAutoTestCase`（junit）与未来其他 runner 都要复用 restore/export/destroy 门面，选 core 满足两处调用点。新增 `io.nop.autotest.core.dbsnapshot` 四类：
  - `AutoTestDbSnapshotConfigs`：sysprop `nop.autotest.db.snapshot.enabled`（缺省 false）、dir（缺省 `$TMPDIR/nop-autotest-db-snapshot`）、7d 年龄 / 200MB LRU / 10min 宽限、`DB_CLOSE_DELAY=-1` 常量。
  - `AutoTestDbSnapshotKeyBuilder`（D2）：classpath 全量扫描 `**/orm/app.orm.xml` + `**/_init-data/**`（目录 root 用 `Files.walk`、jar root 用 JarFile 逐条目读内容 sha-256——jar 条目必须按内容 hash，同版本号 SNAPSHOT jar 本地 install 覆盖时仅按路径会漏检键失配）+ nop-orm code-source 版本标记 + dialect=h2。
  - `AutoTestDbSnapshotStore`：导出（`SCRIPT TO <tmp>` + ATOMIC_MOVE 原子改名 + 同前缀分片失配清扫）、恢复（语句级 `RUNSCRIPT FROM`）、`destroyDb`（SHUTDOWN IMMEDIATELY）、年龄/LRU/宽限清扫、`deleteSnapshot`。
  - `AutoTestDbSnapshotSupport`：arm/disarm 门面 + 启动期一次性 cleanup + 事件轨迹（测试断言用）。
- 接线点（junit 模块最小 diff）：`NopTestConfigProcessor.localDb()` 分支（开启态附加 DB_CLOSE_DELAY + arm）；`JunitAutoTestCase.init()` 在 `initBeans()` 与 `initDao()` 之间插入 export 钩子、在 `initBeans()` 之前插入 restore 钩子；`destroy()` 末尾 releaseAfterMethod；`NopJunitExtension.afterAll` disarm。关闭态 arm==null 全部短路（AC-1）。
- **导出缝（Baseline 挂点问题的回答）**：`AutoTestCase.java:219` container.restart() 在 `initBeans()` 内、数据装载在 `initDao()` 内——`JunitAutoTestCase.init()` 里两者之间就是现成缝，**无需改平台公共类**（评审预留的 AutoTestCaseDataBaseInitializer hook 方案未启用）。

### B. 执行期实测推翻假设与修订（评审诚实口径）

1. **teardown 普通 `SHUTDOWN` 不保证销毁 mem 库（D1-④ 修订）**：erp 实测 destroy 时 Hikari 仍持连接，普通 SHUTDOWN 后同名 mem 库残留（schema+数据），下一方法 RUNSCRIPT 报 `Table already exists` → 大量回退。修订：teardown 与恢复前置均改用 `SHUTDOWN IMMEDIATELY`（强制销毁，连接不可达静默忽略），恢复前先 destroy 保证落库为空。
2. **恢复失败删快照在并行 fork 下产生 churn（D5 修订）**：4 fork 并行共享同一快照文件，任一 fork 恢复失败即删文件 → 其他 fork `NoSuchFileException`（实测 17 次 restore-fail、反复重导出）。修订：仅快照内容损坏（坏 SQL）才删除；文件缺失（他 fork 已删）与本地库状态冲突（already exists）不删共享快照。
3. **erp `_init-data` 种子面**：erp 宿主 `DataInitInitializer` 为 disabled-bean（`nop.orm.init-database-data` 未配置），无种子进快照；键素材中 `_init-data` 扫描在平台侧仍有效（autotest-core spike 模块含 `_init-data` 时不一致即换键）。
4. **平台集成测试的 orm 模型发现**：test resources 模块目录必须含 `_module` 标记文件才会被 ModuleManager 发现（`*/*/_module` 约定），否则 initDatabaseSchema 不建表——新增 `_vfs/autotest/snapshot/_module` + 单实体模型。
5. **G4 wall-time 假设被实测推翻（见 D）**：本模块 schema 规模下 RUNSCRIPT 恢复成本 ≈ 或 > 原生 DDL（SCRIPT TO 产物含逐条 CREATE INDEX + SEQUENCE/USER 设置，1250 条语句 vs 原生 DDL 路径建表+内联索引），且每方法新增 destroy+重连开销。

### C. 平台测试证据（P2/P3）

- `TestAutoTestDbSnapshotStore`（nop-autotest-core，11 用例，全部绿）：导出/恢复往返 + 恢复库 fixture 行计数=0（AC-2）、原子导出无临时残留、坏快照删除回退（AC-3/D5）、失配删除限同前缀分片（跨分片不动）、年龄清扫跳过宽限窗、容量 LRU 最旧先删、`SHUTDOWN` 释放 mem 库（同名重建为空库——泄漏释放的直接证据）、DB_CLOSE_DELAY 幂等、键稳定/排除规则。
- `TestDbSnapshotLifecycle`（nop-autotest-junit，3 方法 = 3 个独立容器上下文，开启态 3/3 绿、缺省态 3 skipped-by-assumption 零影响）：方法 1 未命中→导出（导出窗=initBeans 后 initDao 前）→灌 fixture 行；方法 2/3 命中 restore-ok + 行计数=0（fixture 不进快照，AC-2）+ 每方法 shutdown 事件 + 快照目录只余当前键 1 文件（AC-4）。
- 全模块回归（`./mvnw -pl nop-autotest/nop-autotest-core,nop-autotest/nop-autotest-junit test`）：core **Tests run: 47, Failures: 0, Errors: 0, Skipped: 0**；junit **Tests run: 5, Failures: 0, Errors: 0, Skipped: 3**（3 skip 为快照特性未启用的 Assumption 跳过，非失败）。

### D. erp 宿主实测（P4/G4）——正确性达标，wall-time 目标未达成

前置：`mvn -pl nop-autotest/nop-autotest-junit -am install -DskipTests` 装出本地仓版本；erp 经命令行 `mvn test -Dnop.autotest.db.snapshot.enabled=true` 实测确认 sysprop 到达 fork（快照 INFO 日志出现在 fork 输出中，无需 argLine 注入）。

| 模块 | 状态 | wall time | user/sys | tests/F/E | restore-fail |
|---|---|---|---|---|---|
| module-assets/erp-ast-service | OFF | **37.10s** | 278.10/25.52 | 370/0/0 | — |
| module-assets/erp-ast-service | ON（初版，含 B-1/B-2 缺陷） | 65.29s | 276.38/21.64 | 370/0/0 | 17 |
| module-assets/erp-ast-service | ON（修订后） | **45.70s** | 274.13/24.04 | **370/0/0** | **0** |
| module-contract/erp-ct-service | OFF | **93.55s** | 573.37/36.05 | 184/0/0 | — |
| module-contract/erp-ct-service | ON（修订后） | **109.56s** | 559.14/32.12 | **184/0/0** | **0** |

快照事件（assets ON 修订后）：restore-ok 135、export-ok 0（命中上一轮同键快照）、destroy/shutdown 270、restore-fail 0。

快照目录产物清单（`$TMPDIR/nop-autotest-db-snapshot/`，跑完两模块后）：
```
820e4409/820e4409a33...bcf7.sql        208B    （nop-entropy 平台自测键，仅测试实体）
b02102a5/b02102a55a6e7e...5f44.sql     492032B （erp assets 模块键；contract 同键复用）
```
——各分片仅当前键 1 文件，陈旧/失配文件已清（AC-4）。

**G4 结论（诚实口径）**：AC-2/3/4 正确性、隔离、无泄漏全部实测成立（0F0E 双向、恢复库无 fixture 数据、无 mem 残留、无半文件、清理生效）；但 **wall time 未下降**：assets +23%（45.7 vs 37.1），contract +17%（109.6 vs 93.6）。根因：erp 该规模 schema（190 表/492KB 脚本）下 RUNSCRIPT 恢复（≈0.25s/方法，含强制销毁+重连）不低于原生建库路径；评审 Baseline「DDL 0.3s/方法」的量级成立，但「RUNSCRIPT 快于 DDL」不成立（H2 CREATE TABLE 内联索引使原生路径更省）。**本特性保持缺省关闭，对现状零影响；开启态在当前 erp 规模下为小幅负收益**——后续收益方向：更大 schema/更慢介质场景、或平台公共类 hook 门控 DataInit/DDL 组合（超出 v1 最小范围，留待按需立项）。

### E. 验证命令口径

- 平台：`./mvnw -pl nop-autotest/nop-autotest-core,nop-autotest/nop-autotest-junit test`（另跑开启态集成：`mvn test -Dtest=TestDbSnapshotLifecycle -Dnop.autotest.db.snapshot.enabled=true -Dnop.autotest.db.snapshot.dir=<abs>`，快照目录须先清空——方法 1 的「未命中导出」断言依赖干净目录）。
- erp：`cd /Volumes/data2/app/nop-app-erp && ./mvnw test -pl module-assets/erp-ast-service [-Dnop.autotest.db.snapshot.enabled=true]`；contract 同构。

### F. 归位与写集

- owner doc 归位：本计划 Execution 为过程记录；测试基建使用说明随代码 javadoc（dbsnapshot 包类注释承载 sysprop/目录/清理语义），docs-for-ai 测试指南未改动（特性默认关闭、面向平台开发者，避免把实验性开关写入规范性用户文档；如后续转正再补 docs-for-ai/02-core-guides/testing.md）。
- nop-entropy 提交显式 pathspec（新代码 4 类 + junit 接线 3 文件 + 平台单测 2 文件 + orm 测试模型/_module + 本计划文档）；erp 宿主写集为零（`git status --porcelain` 计数前后一致 435→435，仅并行脏面）。

## Closure（独立闭审 audit-2721，2026-12-30）

- **结论：accepted**（G1-G3 全达成 + G4 正确性/无泄漏达成、wall-time 目标为诚实负结果，处置正确）。ownership=whole-files。
- 写集核对：`git show --stat 3294595d3f` = 12 files +1292/-1，12 个路径在工作区零漂移（无提交后改动）；并行脏面（188 处 M，含 ai-dev/）全部未混入提交。opt-in 缺省 false（`AutoTestDbSnapshotConfigs.isEnabled`=`Boolean.getBoolean`，`NopTestConfigProcessor` 仅 enabled 分支附加 DB_CLOSE_DELAY+arm）；导出窗确在 `JunitAutoTestCase.init()` 的 initBeans()/initDao() 之间（未改平台公共类）；restore 前置与 teardown 均走 `SHUTDOWN IMMEDIATELY`（`Store.destroyDb`）；清理三档（同前缀分片失配 purging/7d 年龄/200MB LRU）+ 10min 宽限与 D4 一致。
- 独立复跑：`./mvnw -pl nop-autotest/nop-autotest-core,nop-autotest/nop-autotest-junit test` EXIT=0，surefire 汇总 core **47/0F0E/0skip**、junit **5/0F0E/3 skipped**（3 skip=Assumption 未启用跳过，与 Execution C 一致）。
- 物理证据抽验：`$TMPDIR/nop-autotest-db-snapshot/` 实存 2 分片各 1 文件——820e4409…208B（平台自测键）、b02102a5…492032B（erp 键），与 Execution D 清单逐字节吻合（AC-4）。erp 数字内部自洽：270=2×135（每方法 restore 前置 destroy + teardown shutdown 各 1）；export-ok=0 与快照已存在于上一轮 ON 运行相容；OFF/ON 双向 0F0E。erp 仓零写集声明未复跑全量（记录自洽 + 产物侧证据吻合），按计划口径接受。
- 负结果裁决：G4 wall-time 下降被实测推翻已在 Execution B-5/D 如实落档根因（H2 内联索引使原生 DDL ≈ 快于 RUNSCRIPT 重建 + 每方法 destroy/重连开销），特性保持缺省关闭、对现状零影响——符合计划诚实口径，不构成 reject 事由。**follow-up 建议：SCRIPT 产物瘦身（去冗余 CREATE INDEX/SET 语句）作为候选项落 coordinator 的后续 backlog**，仅在更大 schema/更慢介质场景立项复测，v1 不开启。
