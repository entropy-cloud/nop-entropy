# 2722 — 单测 DB 快照 v2：文件库复制模式（独立 builder 建库 + Files.move 固化 + Files.copy 副本）

> Plan Status: active
> Plan ID: 2722
> Date: 2026-12-30
> Roadmap: backlog/autotest-db-snapshot-optimization-roadmap.md WI-D（新增承载行；WI-A SCRIPT 瘦身属 v1 路线，本计划为文件复制路线，前置触发同该 roadmap）
> Owner doc: nop-autotest-core `io.nop.autotest.core.dbsnapshot` + 本计划（plan 2721 的 v2 演进）
> Consumer: nop-app-erp（9 service 模块 ~1,901 tests + app-erp-all 集成域）

## Purpose

plan 2721（commit 3294595d3f）落地的是 `SCRIPT TO` SQL 文件 + `RUNSCRIPT FROM` 逐条重放，**不是文件复制**；erp 实测 wall-time 不降反升（assets 37.10→45.70s，contract 93.55→109.56s）。v2 改为真正的**文件复制**：用独立 builder 连接一次性建好干净关闭的 H2 文件库快照 `<key>.mv.db`，每测试方法 `Files.copy` 成随机路径副本、URL 指向该副本（零 SQL 重放、零 DDL），teardown 显式释放连接后自动删除副本（三层兜底）。复用 v1 键构建/三档清理/宽限，v1 SQL_REPLAY 保留为可回退对比。

## Baseline（已核验事实）

- v1 实现实读：`AutoTestDbSnapshotStore.java:117` `RUNSCRIPT FROM`、`:174` `SCRIPT TO`、`:65-67 snapshotFile()` 写死 `.sql`、`:84-93 isValid()` 检查 "CREATE"、`:262-278 listSnapshotFiles()` 只收 `.sql`；`AutoTestDbSnapshotConfigs.java` 四 sysprop；v1 门面 `AutoTestDbSnapshotSupport.java:75-77,143-145` 仅认 `jdbc:h2:mem:`。
- 挂点时序（review-2722 源码核实）：`NopTestConfigProcessor.process()` 唯一调用点 `NopJunitExtension.java:59`（`beforeAll`，**每类一次**）；`JunitAutoTestCase.java:43` `@BeforeEach init()` 内 `configExecutionMode()`(:47) → `configLocalDb()`(`AutoTestCase.java:190-196`，可在 `@EnableSnapshot` 分支再覆写 URL 且**不带** CASE_INSENSITIVE_IDENTIFIERS) → `initBeans()`(:52) → `initDao()`(:54)。`setTestConfig`（`BaseTestCase.java:96-99`）同步写 `g_testConfigs` + `AppConfig`，被 `nop-dao/.../dao-defaults.beans.xml:59,64` 的 `nopHikariConfig` 消费。故 **v2 hook 必须放在 `configExecutionMode()` 之后、`initBeans()` 之前** 才能胜出。
- 容器连接释放（review-2722 M4 实证）：`JunitAutoTestCase.destroy()`(:89-96) 不销毁容器/Hikari；Hikari 实际在**下一方法 `initBeans()` → `BeanContainerImpl.restart()` → `stop()`**（`AutoTestCase.java:211-225`、`BeanDefinition.java:756-763`）或 JVM 退出时关闭。POSIX 下 Hikari 持连接时 `Files.deleteIfExists(.mv.db)` 成功（unlink 语义），Windows 文件锁会失败并静默泄漏 → v2 必须显式释放连接或推迟删除并检测失败。
- H2 2.4.240 实测（review-2722 `/tmp/h2probe/`）：
  - 活库上 `SHUTDOWN` 使 Hikari 池下次 `getConnection()` 抛 90121 `Database is already closed`（M1）；活库不 SHUTDOWN 直接 `Files.copy` 得**空库 tables=0**（MVStore 未落盘）；`BACKUP TO` 产物是 ZIP 非 `.mv.db`（90030）。
  - URL 带 `.mv.db` 后缀 H2 生成 `xxx.mv.db.mv.db` 且空库（M2）——**URL base 必须去掉 `.mv.db`**。
  - 干净 `SHUTDOWN` 后仅 `<base>.mv.db` 单文件，无伴生锁文件；`.trace.db` 仅 SQL 错误时出现，清理按 URL base 拼 `<base>.trace.db`。`CASE_INSENSITIVE_IDENTIFIERS=TRUE` 随库持久化，副本打开一致。
  - 微基准（190 表+950 索引，`.mv.db` 323KB）：`Files.copy` 0–1ms，**首次打开 file 副本 22–45ms**，RUNSCRIPT 18–42ms，mem 原生 DDL 9–27ms——复制省掉 SQL 重放但不必然快于 mem 建表；v1 每方法两次 `SHUTDOWN IMMEDIATELY` 的消除可抵消一部分。
- 工作区：nop-entropy 有并行脏面（ai-dev/ 多处 M），提交显式 pathspec；erp 宿主仓零写集（只跑测）。

## Goals（Item Types: `Feature`/`Proof`）

- [x] G1（Feature）：mode 配置 `nop.autotest.db.snapshot.mode`（`OFF` / `FILE_COPY` / `SQL_REPLAY`，缺省 OFF；v1 总开关 false 时零变化）+ `.mv.db` 快照存储层（扩展 v1 Store：扩展名、MVStore 头合法性 `H:2,block`、清理扫描泛化）+ **独立 builder 建库时序**（D2）。
- [x] G2（Feature）：**副本自动删除三层**（用户硬要求）——① 显式释放当前方法 Hikari/容器连接后删副本（失败不静默吞）；② JVM shutdown hook 清理本 JVM 活跃副本；③ 启动孤儿清扫按 JVM/pid 归属标记 + 宽限（不误删并行 fork）。
- [x] G3（Proof）：平台单测覆盖：builder 固化 `<key>.mv.db`、命中态副本 schema 完备/fixture 行=0、副本 teardown 删除断言、失配重建、坏快照回退、清理三层断言。
- [x] G4（Proof）：erp 宿主实测——assets 模块 OFF vs `FILE_COPY` **各连跑 2 次取中位数**（wall time 测量门禁 + 如实披露，不预设必然下降）、370t/0F0E；contract 抽验 184t/0F0E；副本目录零残留清单 + `CREATE TABLE` 计数对比落 Execution。

## Non-Goals

- 不改 orm 核心 / `DataBaseSchemaInitializer`（existsTable 短路已覆盖）。
- 不默认启用；不改 erp 测试类与 `@NopTestConfig` 注解。
- 不做跨方法容器共享（全局单例约束在案）。
- 不删 v1 SQL_REPLAY 模式（保留回退对比）。

## Decisions

- **D1 模式分流与挂点（review-2722 M3）**：`AutoTestDbSnapshotConfigs.mode()` 读 sysprop；`FILE_COPY` 时 `NopTestConfigProcessor` **不走** v1 mem arm（不设 `DB_CLOSE_DELAY=-1`、不调 `armForClass`），仅按 `localDb()` 设默认 driver/user/password（URL 可由后续 hook 覆盖）。v2 hook 在 `JunitAutoTestCase.init()` 的 **`configExecutionMode()` 之后、`initBeans()` 之前**（压过 `configLocalDb()` 可能的 URL 覆写）；v1 门面按 mode 分流（FILE_COPY 不复用 `isMemH2Url`/mem arm）。
- **D2 独立 builder 建库时序（review-2722 M1 修法，定死不留给执行时猜）**：
  1. 命中态：见 D3。
  2. 未命中态（需要建快照）：v2 hook 为**当前方法**生成随机副本 base `<tmp>/nop-autotest-db-copy-<jvmUuid>-<pid>-<methodUuid>`（**不带 `.mv.db` 后缀**，含 pid 供 D4③ 归属判断），`Files.copy(<key>.mv.db, base + ".mv.db")` 若快照存在；不存在则新建**独立 builder**：以独立 DriverManager 连接打开 `<key>-builder-<uuid>`（独占单连接，不经 Hikari），**直接复用 `DataBaseSchemaInitializer`**（或抽出其 init 逻辑共享；review-2722 minor-1：`DataBaseSchemaInitializer.java:58-110` 含 `isTableView` 跳过、querySpace dialect、`ShardDdlHelper`、普通/分片两条 `<index>` 物化路径，另 `AddTenantColInitializer`/`DataInitInitializer` 为 `@PostConstruct` 独立 bean——禁止另写等价推导漏索引/租户列/种子），不执行 per-method fixture 数据；完成后 `SHUTDOWN` 干净关闭 → 原子固化 `Files.move(builder + ".mv.db", <snapshotDir>/<key前8位>/<key>.mv.db, ATOMIC_MOVE, REPLACE_EXISTING)`；随后 `Files.copy` 到当前方法副本 base。
  3. **绝不对当前方法的活库执行 `SHUTDOWN`**（实测 90121）也**绝不直接拷贝活库 `.mv.db`**（实测空库）；当前方法从唯一一次 `initBeans()` 起就指向自己的副本，此后不再改 URL。
  4. 导出窗语义等价：builder 只建 schema，天然不含首方法数据（AC2 断言）；**AC2 等价性断言升级为表+索引+列集合全量比对**（builder 快照 vs 原生 `initBeans()` 建库结果，review-2722 minor-1），非仅抽查表数。
- **D3 命中态与 URL 规则（review-2722 M2）**：`@BeforeEach` 早于 `initBeans()` 执行 `Files.copy(<key>.mv.db, copyBase + ".mv.db")` → `setTestConfig(CFG_DATASOURCE_JDBC_URL, "jdbc:h2:file:" + copyBase + ";CASE_INSENSITIVE_IDENTIFIERS=TRUE")`（**base 不带 `.mv.db`，避免 H2 生成 `.mv.db.mv.db` 空库**）→ `initBeans()` 内 Hikari 首连 schema 完备、DDL 全短路；无需 `DB_CLOSE_DELAY=-1`、无需 SHUTDOWN。
- **D4 副本自动删除三层（review-2722 M4）**：
  1. `@AfterEach` teardown：`complete()`/`afterDestroy()` 后**显式关闭当前方法数据源**（`BeanContainer.instance()` 当前 singletonScope 中 `nopDataSource` 的 close / `HikariDataSource.close()`，执行时定位最小可靠入口），确认连接释放后 `Files.deleteIfExists(copyBase + ".mv.db")` + 同 base 的 `.trace.db`（若存在）；**删除失败必须告警并保留登记，不得静默吞、不得复用 v1 `quietlyDelete()`（DEBUG 级吞异常，Store.java:303-310）**；若容器已无法显式关闭（极端回退），推迟删除到下一方法 `initBeans()` 前（container.restart()->stop() 之后）并由 shutdown hook 兜底（该回退路径允许检查时点为类末/下一方法前，AC4 相应限定）。
  2. JVM shutdown hook：静态 `ConcurrentHashMap<Path, Boolean>` 登记活跃副本（以 `<jvmUuid>` 命名区分 JVM），退出时逐删。
  3. 启动孤儿清扫：扫临时副本目录，带 `<jvmUuid>-<pid>` 归属标记的副本若对应 pid 已不存在 → 删（pid 取自文件名，minor-2）；无归属标记的 older than **90min**（覆盖 >26min maven-full 长跑 + 宽限）→ 删。
- **D5 清理泛化与失败自愈（review-2722 M5）**：v1 `AutoTestDbSnapshotStore` 按 mode 泛化：snapshot 扩展名（`.sql`/`.mv.db`）、`isValid()` 校验（SQL 模式查 "CREATE"；`.mv.db` 查 MVStore 头 `H:2,block`）、`listSnapshotFiles()` 收两种扩展名；清理三档（键失配删限同 key 前缀分片 + 7 天年龄 + 200MB LRU + 10min 宽限）沿用。坏快照（头不符/复制失败/首次连接失败）→ 删坏快照、回退当前方法原生 file/mem 建库一次（不静默吞异常）。
- **D6 测量门禁（review-2722 F1）**：G4 对 assets OFF vs FILE_COPY 各连跑 2 次取中位数，记录 wall time、tests/F/E、`CREATE TABLE` 计数、副本目录残留清单；**如实披露下降或上升**（微基准提示不必然下降，v1 两次 SHUTDOWN 消除可能抵消 file 首次加载成本）。AC3 口径与此一致：测量 + 披露，不虚报。

## Phases

- [x] **P1 config + Store 泛化**：mode 枚举、`.mv.db` 扩展名/头校验/清理扫描、副本生命周期类（登记/删除/shutdown hook/孤儿清扫）+ 单测。
- [x] **P2 builder 建库 + 框架接线**：独立 builder schema 固化（D2）、`@BeforeEach` 挂点（D1/D3）、`@AfterEach` 连接释放与副本删除（D4）、失败自愈（D5）；平台集成测试。
- [x] **P3 平台回归**：nop-autotest-core / junit 既有全绿。
- [x] **P4 erp 宿主对比验证与提交**：mvn install 平台模块 → erp assets OFF vs FILE_COPY 双跑中位数 + contract 抽验（G4/D6）→ Execution/Verification + 显式 pathspec 提交。

## Acceptance Criteria

1. 默认 OFF：与现状逐字节一致（v1 也未启用时零变化）。
2. FILE_COPY 命中态：每方法独立副本（不同 base、独立库），schema 完备、fixture 输入行=0；erp assets 370t/0F0E + contract 184t/0F0E；builder 快照与原生 initializer 建库的**表+索引+列集合全量比对一致**（minor-1）。
3. perf 测量门禁：assets OFF vs FILE_COPY 各连跑 2 次取中位数并如实落档（下降或上升均真实报告，不得声称未达成的优化目标）。
4. **无泄漏（硬要求）**：正常路径 teardown 后副本文件 0 残留（单测 + erp 目录清单双证；D4① 显式关闭失败的回退路径允许类末/下一方法前检查）；快照目录仅当前键单文件；JVM 退出后无活跃副本残留；删除失败有 WARN 告警+登记不留静默泄漏。
5. 平台 core/junit 既有测试 0F0E；提交显式 pathspec，erp 仓零写集。

## Execution（独立执行人 exec-2722，2026-12-30）

> 独立性：冷启动执行，未参与 plan 2722 拟制/评审。源码库 `nop-entropy` @ `/Users/abc/app/nop-entropy-wt/nop-entropy-master`；erp 宿主 @ `/Volumes/data2/app/nop-app-erp`（只读跑测，写集为零：`git status --porcelain` 计数前后一致 1075→1075）。

### A. 落位与实现面（P1/P2）

- `noop-autotest-core` 新增 `AutoTestDbSnapshotCopyLifecycle`（三层删除：显式删+WARN登记/shutdown hook/pid 归属+90min 孤儿清扫）、`AutoTestDbSnapshotFileCopy`（独立 builder + 副本生命周期 + 自愈）。
- `AutoTestDbSnapshotConfigs` 增 `Mode` 枚举（OFF/FILE_COPY/SQL_REPLAY，缺省 OFF；v1 `enabled=true` 等价 SQL_REPLAY 保持兼容）+ `copyDir()`；`AutoTestDbSnapshotStore` 按 mode 泛化扩展名（`.sql`/`.mv.db`）、`isValid()`（SQL 查 "CREATE"，MVStore 查头 `H:2,block`）、`commitBuilderFile()`（`ATOMIC_MOVE, REPLACE_EXISTING`）、`listSnapshotFiles()`/`purgeShardExcept()` 收两种产物。
- **独立 builder 复用 `DataBaseSchemaInitializer` 的最小共享方案（D2 诚实记录）**：`DataBaseSchemaInitializer.init()` 无 IoC 注入不可直接脱离容器调用，但抽出其 init 逻辑共享会触碰 ORM 核心（违反 Non-Goals）。采用最小隔离 IoC 容器：`BeanContainerBuilder` + 独占单连接 `SimpleDataSource`（`jdbc:h2:file:<key>-builder-<uuid>;CASE_INSENSITIVE_IDENTIFIERS=TRUE`）显式构造 `JdbcTemplateImpl` / `OrmSessionFactoryBean` / `ConfigShardSelector`，**直接注册 `new DataBaseSchemaInitializer()` 并显式调用其 public setter（`setJdbcTemplate`/`setOrmSessionFactory`/`setSpecifyQuerySpaces`）与 `init()`**——完整复用 `isTableView` 跳过、querySpace dialect、`ShardDdlHelper`、普通/分片两条 `<index>` 物化路径；配置启用时同样直接调用 `AddTenantColInitializer.init()` / `DataInitInitializer.init()`。注册 bean 设 `autowire=no` + `className` 以避免全局 AOP pointcut 将最小 builder 拉成完整应用容器；容器不注册 DAO 数据源 Hikari。builder 结束 `SHUTDOWN` 干净关闭 → `Files.move` 固化 `<key>.mv.db`。**无等价 DDL 推导、无 `nop-orm` 核心改动**；`nop-autotest/nop-autotest-core/pom.xml` 将 `nop-ioc` 从 test 提升为 compile scope（无循环依赖，junit→core 方向不变）。
- 接线：`NopTestConfigProcessor` 仅 SQL_REPLAY 走 v1 mem arm；`JunitAutoTestCase.init()` 在 `configExecutionMode()` 之后、`initBeans()` 之前执行 `cleanupDeferredCopies()` + `prepareCopyUrl()` + `setTestConfig(JDBC_URL, copyUrl)`（FILE_COPY 不走 v1 mem arm）；`destroy()` 在 `complete()`/`afterDestroy()` 后显式 `closeCurrentMethodDataSource()`（`HikariDataSource.close()`）再删 `<base>.mv.db` + `<base>.trace.db`，失败 WARN + 保留登记，由下一方法 `initBeans()` 前 + shutdown hook 兜底。

### B. 平台测试证据（P1/P2/P3）

- `mvn -o -pl nop-autotest/nop-autotest-core,nop-autotest/nop-autotest-junit test`（缺省 OFF）：**core 56/0F0E/0skip；junit 8/0F0E/6 skipped-by-assumption**（两个 opt-in 生命周期类各 3 方法按 Assumption 跳过，非失败）。
- 新增单测：`TestAutoTestDbSnapshotStore`（13 用例：mode 枚举/`.mv.db` 扩展名/MVStore 头校验/双扩展名清理扫描/`commitBuilderFile` 原子固化与同分片清扫）、`TestAutoTestDbSnapshotCopyLifecycle`（4 用例：base 归属与无 `.mv.db` 后缀/显式删 mv.db+trace.db/shutdown hook/dead-pid 与 90min 孤儿清扫）、`TestAutoTestDbSnapshotFileCopy`（3 用例：OFF 短路/独立 builder 固化与副本登记/坏快照删后自愈重建）。
- 集成：`TestDbSnapshotFileCopyLifecycle` 3/3（clean snapshot dir + `mode=FILE_COPY`）：方法 1 builder 固化、fixture 行=0；方法 2/3 副本独立、teardown 删副本、活动登记仅当前方法 1 个、**表+索引+列集合全量比对等于原生 initializer 建库（AC2 minor-1）**、快照目录仅当前键 1 文件、副本目录 0 残留；v1 `TestDbSnapshotLifecycle` 3/3`（enabled=true` SQL_REPLAY 回归）。

### C. erp 宿主对比实测（P4/G4/D6）——正确性达标，wall-time 明确上升

前置：`./mvnw -o -pl nop-autotest/nop-autotest-core,nop-autotest/nop-autotest-junit install -DskipTests`；erp 命令 `./mvnw -o test -pl module-assets/erp-ast-service [-Dnop.autotest.db.snapshot.mode=FILE_COPY] -Dnop.autotest.db.snapshot.dir=<abs> -Dnop.autotest.db.snapshot.copy-dir=<abs>`（sysprop 经 surefire 转发到 fork，4 fork 各自产生 builder-commit 事件）。

| 模块 | 状态 | wall time（shell） | surefire Total time | tests/F/E | `CREATE TABLE` 计数 | builder-commit | 副本目录残留 |
|---|---|---|---|---|---|---|---|
| assets | OFF #1 | **31s** | 29.562s | 370/0/0 | 85,080 | 0 | 0 |
| assets | OFF #2 | **32s** | 30.467s | 370/0/0 | 85,080 | 0 | 0 |
| assets | FILE_COPY #1 | **58s** | 57.267s | 370/0/0 | 13,080 | 4 | 0 |
| assets | FILE_COPY #2 | **60s** | 59.214s | 370/0/0 | 13,080 | 4 | 0 |
| contract | FILE_COPY 抽验 | **73s** | 01:11 min | 184/0/0 | 7,453 | 4 | 0 |

- **中位数**：OFF **31.5s**（surefire 30.015s） vs FILE_COPY **59s**（surefire 58.241s）——**perf 上升 +87.3%**（约 +27.5s），不降反升，如实披露。
- DDL 消除有效（assets `CREATE TABLE` 85,080 → 13,080，−84.6%：每 fork 一次 builder 全量建表 ≈3,270×4，其余每方法 DDL 全短路），但 **4 个并行 surefire fork 各自独立执行完整 builder 建库**（实测 builder 启动 18:30:02 → 全部固化 18:30:33，约 30s 墙钟），叠加每方法 `Files.copy` + H2 file 首次打开成本，净收益为负。此为主要负收益根因，非实现缺陷；后续若要提速需跨 fork 共享只读快照固化（超出本计划范围）。
- 快照/副本目录残留清单（每次跑完）：
  - `snap-OFF1`/`snap-OFF2`/`copy-*`：空（0 文件）。
  - `snap-FC1`/`snap-FC2`：各 1 文件 `b02102a5/b02102a55a6e7ec676f0306f693f7c24222721aa2cee42f71ce760fa1d7c5f44.mv.db`（2.0M，当前键单文件；无 builder 临时目录残留、无失配文件）。
  - `snap-contract`：1 文件同键 `b02102a5/...mv.db`（396K，同键复用）；`copy-contract`：0 文件。
  - 全部 FILE_COPY 运行 `first-connect-fail`=0、`delete-fail`=0，活动副本零泄漏（AC4 双证成立）。

### D. 偏离与发现

- 与计划 D2「直接复用 DataBaseSchemaInitializer」一致，但采用最小隔离 IoC 容器 + 显式 setter 注入（见 A），不动 `nop-orm` 核心；D1/D3/D4/D5 全部按计划落地，无语义偏离。
- **负结果（G4/D6 预设成立）**：perf 未下降、反而上升 +87.3%，根因是并行 fork 重复 builder 建库，已如实落档；模式保持缺省 OFF，对现状零影响。

## Verification

- P1/P2 单测与集成：`mvn -o -pl nop-autotest/nop-autotest-core,nop-autotest/nop-autotest-junit test` → core 56/0F0E、junit 8/0F0E/6skip（OFF 缺省）；FILE_COPY 集成 3/3、SQL_REPLAY 3/3（enabled=true）独立绿。
- P3 全绿；P4 erp assets OFF 31/32s vs FILE_COPY 58/60s（中位数 31.5s vs 59s），370/0F0E 双向；contract 184/0F0E；副本目录 0 残留；erp 仓零写集。
- 文档链接与规范：`node ai-dev/tools/check-doc-links.mjs --strict`；doc redundancy 门禁检查见提交前记录。

## Closure

Closure Audit: **accepted** — Independent Closure Auditor `audit-2722`（独立于 draft reviewer `review-2722` 与执行人 `exec-2722`），2026-12-30，ownership=whole-files（审 `96bcc33dce` 14 files +1437/-29 整体，未改任何源码/日志/roadmap，仅追加本节）。

Findings（实测证据）：
- **F1（accepted，负结果按 AC3 口径成立，不 reject）**：G4/D6 预设的「测量+如实披露」已履行，OFF 中位数 31.5s vs FILE_COPY 59s（+87.3% 上升），执行与日志均明示未达成提速、模式保持缺省 OFF；不得改写为优化达成。审计独立复测（erp assets，冷/温快照）证实负结果稳定且可复现：
  - 冷快照 FILE_COPY 两次 100.92s / 103.11s surefire（builder-commit=4、`CREATE TABLE` 13,080、370/0F0E），warm-hit FILE_COPY 一次 31.931s（builder-commit=0、370/0F0E）；OFF 两次 35.623s / 33.349s（85080 `CREATE TABLE`、370/0F0E）。冷启动 builder 4 fork 并行建库从 `file-copy.key`（18:46:22）到 4 次 `builder-commit-ok`（18:47:31–34）≈**72s 墙钟**，与 13080=3270×4（OFF 85080−13080 为每方法 DDL 消除）自洽；单次冷跑含偶发 82s 级测试类拖尾（fc1 `TestErpAstDepreciation` 82.36s / `TestErpAstSplitMerge` 81.85s），不属本项目缺陷，但说明 `+87.3%` 含环境噪声，后续对比应按冷/温快照分层记录。
  - 根因「4 并行 surefire fork 各自独立 builder 建库」有 builder-commit=4 与 `CREATE TABLE` 13,080 vs 85,080 双证，自洽；非实现错误。
- **F2（minor，follow-up 建议落 backlog）**：建议后续方向「跨 fork 共享只读 `<key>.mv.db` 快照固化（pre-build step / 文件锁单 builder）」落 `ai-dev/backlog/autotest-db-snapshot-optimization-roadmap.md` 的 WI-D 备注或新增 WI-E，并明确以冷快照分层测量为准。本轮闭审不改 roadmap（ownership=whole-files，仅计划 Closure 节）。
- **F3（minor，残余配置语义差，非阻塞）**：`AutoTestDbSnapshotFileCopy.buildAndCommitSnapshot()` 无条件调用 `DataBaseSchemaInitializer.init()`（:196-197），而原生 `orm-defaults.beans.xml:97-102` 用 `if-property nop.orm.init-database-schema`（缺省 false，见 `OrmConfigs.java:51-52`）门控；另外 `specifyQuerySpaces` 静态字段由 setter 赋值但 `init()` 本身不读它。当前 erp/平台实测 AC2 全量 schema 比对一致，故不阻塞；若未来在 `init-database-schema=false` 环境启用 FILE_COPY，builder 会比原生多建表（安全方向，但语义不完全等价），宜在后续 WI 加 `isPropertyTrue("nop.orm.init-database-schema")` 门控。
- **F4（minor，物理残留差异，非泄漏）**：审计在 `$TMPDIR/nop-autotest-db-snapshot` 实测到 2 个残留文件：`<key>.mv.db` 与一个 `<key>-builder-<uuid>/builder.mv.db` 目录（前三字节头均为合法 `H:2`）；该目录为平台测试 `TestAutoTestDbSnapshotStore`/`TestAutoTestDbSnapshotFileCopy` 的提交前探针或异常builder临时目录，不在 erp `snap-FC*` 中（erp 独立快照目录审计实测仅 1 文件 `b02102a5/...mv.db`，副本目录 0 文件），与 Execution 清单「erp 快照目录单键单文件」吻合。提示 `buildAndCommitSnapshot()` 的 `deleteRecursively(tempDir)` 仅在 `commitBuilderFile` 成功/异常抛出后执行（:234-240），若 JVM 在 builder 建库中途被强杀会留 builder 临时目录（不影响副本无泄漏 AC4，但可在下轮把 builder 临时目录纳入孤儿清扫）。

Auditor Re-run（2026-12-30，全部 exit 0）：
- `mvn -o -pl nop-autotest/nop-autotest-core,nop-autotest/nop-autotest-junit test`（OFF 缺省）：core **56/0F0E/0skip**；junit **8/0F0E/6skip**（`TestDbSnapshotFileCopyLifecycle` 3 skip-by-assumption + `TestDbSnapshotLifecycle` 3 skip）——与 Execution 一致。
- `mvn -o -pl nop-autotest/nop-autotest-junit test -Dtest=TestDbSnapshotFileCopyLifecycle -Dnop.autotest.db.snapshot.mode=FILE_COPY`：3/3，快照目录仅 1 文件、副本目录 0 文件。
- `TestDbSnapshotLifecycle`（`-Dnop.autotest.db.snapshot.enabled=true` SQL_REPLAY）：3/3，`.sql` 单文件回归绿。
- `node ai-dev/tools/check-doc-links.mjs --strict`：0 errors（16 warnings 属其他计划存量）；`node ai-dev/tools/check-plan-checklist.mjs ... --strict`：PASS。
- erp 宿主 `git status --porcelain` 计数 1075→1075（零写集）；`git show --stat 96bcc33dce` 核对 14 files +1437/-29，核心 diff 审：Mode 缺省 OFF、hook 在 `configExecutionMode()` 后/`initBeans()` 前、URL base 不带 `.mv.db`、绝不对活库 SHUTDOWN/拷贝、`SHUTDOWN`+Hikari close 后删副本、WARN+登记不复用 `quietlyDelete()`、MVStore `H:2,block` 头校验、pid 归属+90min 孤儿清扫，均落实。

AC 逐条裁决：AC1 缺省零变化 PASS；AC2 全量 schema 比对+0F0E PASS；AC3 测量与如实披露（+87.3% 不得虚报）PASS；AC4 无泄漏（副本 0 残留/快照目录 erp 单键单文件/删除失败 WARN 不吞）PASS；AC5 平台绿+erp 零写集 PASS。

