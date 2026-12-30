# 2723 — 隔离 ClassLoader 测试执行可行性探针与平台隔离开关

> Plan Status: active
> Last Reviewed: 2026-12-30
> Plan ID: 2723
> Date: 2026-12-30
> Roadmap: 无既有 roadmap 行——测试执行引擎并行化可行性调查（用户发起：parent=bootstrap/platform 的 classLoader 隔离 + classpath hash 复用/不一致清除 + 平台配置隔离开关；前置探针已实证）
> Owner doc: 本计划（探针结论档）+ nop-config 隔离开关设计面 + nop-ib 执行引擎评估档

## Purpose

验证并交付「**parent=PlatformClassLoader 的隔离 ClassLoader 作为测试执行单元**」的可行性结论与最小平台支撑：每个隔离 loader 独立加载 `io.nop.*` / JUnit / 应用类，天然隔离 `CoreMetrics`、`GlobalCacheRegistry`、`ResourceComponentManager`、`CoreInitialization`、`ConfigStarter.g_instance` 静态单例；按精确 classpath+资源 hash 缓存/复用，hash 不匹配即丢弃 loader；平台提供 opt-in 开关，使配置读取面统一走 per-loader 属性视图而非 JVM 级 `System.getProperties/getenv`。

**不承诺直接替换 nop-ib 执行引擎**——本计划交付可行性探针 + 隔离开关 + 明确 go/no-go 裁定；引擎接入另立后续计划。

## Baseline（已实测事实，2026-12-30）

- **隔离探针（/tmp/clprobe/Probe.java，JDK 26.0.1 实测）**：两个 `URLClassLoader("probe-isolated", urls, ClassLoader.getPlatformClassLoader())` 各自加载 `CoreMetrics` → `same class? false`，parent 均为 `PlatformClassLoader`；`s_clock` 静态字段隔离：向 l1 注册 clock 后 `l1=true, l2=false`。
- **卸载根因（review-2723 /tmp/clprobe/Probe2-5.java 实测更正）**：原探针 `unloaded? false` 的根因是 **main/JIT 栈槽仍持有局部变量**（`before1`=`CoreMetrics$1` 实例、`c1` Proxy、`f1` Field、`cm1`、`l1`），**不是 URLClassLoader JAR 缓存、也不是 `CoreMetrics.DEFAULT_CLOCK`**（`CoreMetrics.java:21,42` 静态内部类无外部引用）。分方法调用 + 清空所有 loader/class/field/proxy/TCCL 引用后 **1 轮 GC 即 `loaderUnloaded=true, classUnloaded=true`**（`-Xint` 同样成立，连 `close()` 都不是必需）。故卸载可达，destroy 契约必须显式清空所有引用。
- **DriverManager PIN 实证（review-2723 ProbeDriver2/3.java）**：由隔离 loader 加载 `org.h2.Driver` 后，外层 `DriverManager.getConnection` 报 `No suitable driver found`——**每个 loader 各自通过 SPI 注册一份驱动**；不 deregister 则 `unloaded=false`（DriverManager 钉住 loader），**同 loader 内 `DriverManager.deregisterDriver` 后 1 轮 GC `unloaded=true`**；跨 loader 调用 deregisterDriver 在 JDK 26 抛 `SecurityException`（`DriverManager.java:362`）。
- **JVM 全局配置读取面实测（nop-core-framework main 230 文件全扫）**：`System.getProperty/setProperty` 仅 2 类——`SysPropertyConfigSourceLoader.java:25,31`、`StartupInfoLogger.java:111,112,118,184`（日志用）；`EnvConfigSourceLoader.java:26` 读 `System.getenv()`。**但还有 4 处关键绕过点（review-2723 must-fix）**：
  1. `AbstractConfigProvider.java:50,71,103`（`getStaticConfigReference`/`reset`/`getConfigValue` ref==null 时直读 `System.getProperty`），`DefaultConfigProvider.java:45` 继承且无覆写；`ConfigStarter.java:444-451` 还把旧 provider 静态引用带入；
  2. `NopJunitExtension.java:32,84` 每类 beforeAll/afterAll 调 `AppConfig.getConfigProvider().reset()` → 触发上条把 per-loader 配置覆盖回 JVM sysprop；
  3. `SimpleConfigProvider.java:30`（ConfigStarter 前默认 provider，`ApiConfigs.java:19-60` 在类加载期采样 sysprop）；
  4. `CoreInitialization.java:303,326-332`（启动期 `loadBootstrapConfig`/`getBootstrapLocation` 直读 sysprop/getenv，早于 ConfigStarter）；`:273` `CFG_MODULE_DISABLED_MODULE_NAMES.get()` 走 AbstractConfigProvider。
- `BaseTestCase.setTestConfig` → `AppConfig.getConfigProvider().assignConfigValue`（`BaseTestCase.java:96-99`）。
- **其他 JVM 级共享面**：`TimeZone.setDefault`/`Locale.setDefault`（`TestJsDate.java:37,43`、`TestConvertHelper.java:216,229`）、`System.setOut/setErr`（`IbJUnitRunner.java:391,392`）、`Security.addProvider`（`BcHelper.java:14`）、`java.util.logging.LogManager`（简单场景实测可卸载，仍列 destroy 清理清单）、`ClassPathResource.java:140-143` 在 TCCL 为空时回退 `IResource.class.getClassLoader()`（app loader）→ 执行全程 TCCL 必须非空。
- **nop-ib 现状**：`JUnitWorkerPool.java:20-27` 进程级 worker 池，固定 `Materialized classpath`，`IbJUnitRunner.runOne:446-480` 每类快照恢复 System.properties + `NopIbTestEnvResetter`。文件型 H2 固定路径 `jdbc:h2:./db/erp` 致 `app-erp-all/pom.xml:270-274` 串行化，已有 `TestErpSeedDataIntegrity.java:157-162` 随机 H2 路径先例。
- **已证伪方向（归档勿重做）**：plan 2721 SQL 重放（+23%）、plan 2722 文件复制（冷 +87.3% / 温持平），DB 建库非瓶颈。

## Goals（Item Types: `Proof`/`Feature`）

- [x] G1（Proof）：**destroy 契约与卸载探针**——产出可复现 destroy 契约（清空所有 loader/class/field/proxy/ThreadLocal/TCCL 引用 + **同 loader 内 `DriverManager.deregisterDriver` 全部本 loader 驱动 + 关闭全部连接** + 清 JUL/Locale/TimeZone/System.out 覆盖），断言丢弃后 `WeakReference<Class<?>>` / `WeakReference<ClassLoader>` ≤3 轮显式 `System.gc()` 回收且 `DriverManager.getDrivers()` 无本 loader 残留。
- [x] G2（Feature）：**平台隔离开关**——`nop.test.classloader-isolation.enabled` opt-in（缺省 false 零变化）；开启时**统一接管全部配置读取面**（M1 四处：`SimpleConfigProvider`、`AbstractConfigProvider` 的 staticRef/reset/getConfigValue、`ConfigStarter` 的 propsSource 与旧 provider 静态引用继承、`CoreInitialization.loadBootstrapConfig/getBootstrapLocation`）走 per-loader/per-thread 属性视图；提供 `IsolatedConfigContext.run(hash, supplier)`；单测覆盖真实 `NopJunitExtension` 管理类并行两上下文配置互不影响。
- [x] G3（Proof）：**并行契约探针**——两个隔离 loader 并行各跑至少一个真实 `NopJunitExtension` Nop 测试类（各自 `CoreInitialization.initialize()` + `CoreMetrics.registerClock(TestClock)` + H2 mem UUID 库），断言时钟/配置/IoC/DB/测试结果互不污染；hash 命中复用、失配丢弃后 G1 卸载与 DriverManager 零残留断言。
- [x] G4（Proof）：裁定档落盘——基于 G1-G3 数据给出「接入 nop-ib 执行引擎 go/no-go」裁定 + 若 go 的接入设计要点（hash 规范、destroy 契约、sysprop 视图注入、loader 池上限、与 worker pool 并存策略）；no-go 明确阻塞点与替代方向。

## Non-Goals

- 不改 nop-ib 执行引擎默认行为、不改 surefire 配置、不改 app-erp-all 文件 H2 路径（另立 WI）。
- 不默认启用隔离开关（`SysPropertyConfigSourceLoader`/`EnvConfigSourceLoader`/`AbstractConfigProvider`/`SimpleConfigProvider`/`CoreInitialization` 缺省关闭态行为逐字节不变，diff 仅含 opt-in 分支）。
- 不重做 DB 快照路线（2721/2722 已证伪并 revert）。
- 不在本计划实现完整 loader 池调度器（G3 为受控双 loader 探针，调度器按 G4 裁定另立）。

## Decisions

- **D1 隔离根与 TCCL**：`ClassLoader(name, urls, ClassLoader.getPlatformClassLoader())`——JDK 平台类委派父 loader，应用/`io.nop.*`/JUnit 类由本 loader child-first 自加载；执行全程 `Thread.currentThread().setContextClassLoader(loader)`（非空，避免 `ClassPathResource.java:140-143` 回退 app loader），结束时恢复原 TCCL。**不委派 app classloader**（探针已证 `CoreMetrics` 独立）。
- **D2 hash 键**：`hash = sha256(有序 classpath 条目列表[路径+jar 内容/目录文件树 hash] + _vfs 资源树 hash + META-INF/services 树 hash + 测试配置资源 hash + 影响配置的 JVM sysprop/env 子集快照[如 nop.profile/user.dir/java.io.tmpdir] + 隔离模式版本)`。**有序性必须纳入**（影响 ServiceLoader/`ClassPathResource` 优先级）；配置输入键变化即失配重建。复用 = 同 hash 复用 loader；失配 = 丢弃旧 loader、执行 G1 destroy 契约并等 GC 确认。
- **D3 卸载与 destroy 契约（review-2723 M3 修订）**：G1 先于 G2/G3。根因已定位为 JIT/栈槽局部变量 + DriverManager 注册钉住，**不需要自定义 SecureClassLoader/无缓存读 jar**。destroy 契约 = ① 同 loader 内 `DriverManager.deregisterDriver` 全部本 loader 驱动（跨 loader 调用 JDK26 抛 SecurityException，必须经 loader 内反射/辅助类执行）+ 关闭全部连接；② 清空所有 loader/class/field/proxy/ThreadLocal/TCCL 引用（分方法隔离栈槽）；③ 恢复任何 TimeZone/Locale/System.out/err/Security provider/JUL handler 覆盖；④ 关闭本 loader 持有的守护线程与文件句柄；⑤ ≤3 轮显式 `System.gc()` + WeakReference 轮询超时上限断言回收。
- **D4 平台隔离开关统一接管（review-2723 M1 修订）**：opt-in `nop.test.classloader-isolation.enabled`，开启时由 `IsolatedConfigContext` 提供 per-loader/per-thread `Properties` 视图，并**同时接管 4 处读取面**：① `SysPropertyConfigSourceLoader` 读上下文视图；② `AbstractConfigProvider` 的 `getStaticConfigReference`/`reset`/`getConfigValue`（`reset()` 在隔离上下文内重采样视图而非 JVM sysprop，覆盖 `NopJunitExtension.beforeAll/afterAll` 链路）；③ `SimpleConfigProvider` 与 `ConfigStarter.initConfigProvider` 继承静态引用时以当前上下文视图为先；④ `CoreInitialization.loadBootstrapConfig`/`getBootstrapLocation` 读上下文视图。缺省关闭态四处代码路径逐字节不变。**不修改应用代码**——开关由执行器在隔离 loader 内启动时设定。
- **D5 并行安全边界（review-2723 M2/M4 修订）**：
  - `DriverManager` **每 loader 独立注册 SPI 驱动**，destroy 契约必须同 loader deregister + 断言零残留（否则钉住 loader）；
  - `TimeZone.setDefault`/`Locale.setDefault`、`System.setOut/setErr`、`Security.addProvider`、`java.util.logging.LogManager` 列入 destroy 清理/按上下文恢复清单（并行测试不得改全局默认，若必须改则纳入隔离视图模拟或禁止并发）；
  - 进程级资源（文件锁、端口、`java.io.tmpdir`、相对 H2 路径）按 loader hash 前缀化并登记清理；
  - TCCL 全程非空且指向当前 loader；`DriverManager` 之外无 JNDI 使用面。
- **D6 验证与裁定口径**：全部数字来自真实命令（mvn test / java 探针）；G1 卸载断言失败或 DriverManager 残留则不得宣称 go；G4 裁定只依据实测，不预设结论。

## Phases

- [x] **P1 G1 destroy 契约与卸载探针**：同 loader deregister DriverManager + 分方法清引用 + 全局面恢复；WeakReference ≤3 轮 GC 回收 + DriverManager 零残留断言（可复现测试落档）。
- [x] **P2 G2 平台隔离开关**：`IsolatedConfigContext` + D4 四处接管 + 单测（含真实 `NopJunitExtension` 类并行两上下文配置互不影响、缺省零变化）。
- [x] **P3 G3 并行契约探针**：双隔离 loader 并行跑真实 Nop 测试类 + 时钟/配置/IoC/DB 隔离断言 + hash 命中/失配卸载与 DriverManager 零残留。
- [x] **P4 G4 裁定档与显式 pathspec 提交**：裁定 go/no-go + 接入设计要点/阻塞点落 Execution；平台代码与探针测试显式 pathspec 提交，并行脏面不混入。

## Verification

环境：JDK 26.0.1（Zulu26.30+11-CRaC-CA），Maven wrapper 4.0.0-rc-5，执行日期 2026-12-30。
可复现探针入口（仓内）：`nop-autotest/nop-autotest-junit/src/test/java/io/nop/autotest/junit/isolation/`
（`DestroyProbe.java`、`DestroyProbeHelper.java`、`G3Runner.java`、`G3LaunchHelper.java`、`G3TargetTest.java`）。
一键运行脚本（scratch，不提交）：`_tmp/2723-probe/run-probes.sh`。

### P1 / G1 实测

- 命令：`./mvnw -o -pl nop-autotest/nop-autotest-junit -am install -DskipTests`（exit 0）
- 命令：`./mvnw -o -pl nop-autotest/nop-autotest-junit dependency:build-classpath -Dmdep.outputFile=_tmp/2723-probe/probe.cp`（exit 0）
- 命令：`javac -cp "$CP" -d _tmp/2723-probe/classes nop-autotest/nop-autotest-junit/src/test/java/io/nop/autotest/junit/isolation/*.java`（exit 0）
- 命令：`java -cp "_tmp/2723-probe/classes:$CP" -Dprobe.cp="$CP" DestroyProbe`（exit 0，日志 `_tmp/2723-probe/repo-g1.log`；连续 3 轮 + 仓内脚本再跑均 PASS）
  - loader-A：`clockIsolated=true clockMillis=1700000000000 h2DriverIsolated=true ownDriversBeforeDestroy=1 deregistered=1 clockWeakRefCleared=true ok=true`
  - loader-B：`clockIsolated=true clockMillis=1800000000000 h2DriverIsolated=true ownDriversBeforeDestroy=1 deregistered=1 clockWeakRefCleared=true ok=true`
  - `DriverManager residual own-loader drivers=0`；`DriverManager residual while loaders reachable=0`；`DriverManager residual after GC=0`；`connectionsTracked=0`
  - `gc rounds=1 (max=3, timeoutMs=3000) unloaded=6/6`（6 = 2×[loader, CoreMetrics.class, DestroyProbeHelper.class]）
  - 钉住链验证（二分探针 `IsolationProbe` 四场景均 1 轮卸载）：旧探针假阴性来自 `main` 栈槽局部变量 + `Class.forName("org.h2.Driver")` 在外部 loader 调用触发的 JDK caller-class 检查；修复 = 分方法清栈 + in-loader deregister + 连接跟踪关闭。

### P2 / G2 实测

- 基线：`./mvnw -o -pl nop-core-framework/nop-config test` → `Tests run: 59, Failures: 0, Errors: 0, Skipped: 0`（exit 0，修改前）
- 新增单测：`./mvnw -o -pl nop-core-framework/nop-config test -Dtest=TestIsolatedConfigContext` → `Tests run: 3, Failures: 0, Errors: 0, Skipped: 0`（exit 0）
  - `testDefaultOffBehaviorUnchanged`：缺省 sysprop 读、SimpleConfigProvider、SysPropertyConfigSourceLoader、`assignConfigValue` 越界 fail-fast
  - `testAllConfigSurfacesReadContextViewWhenEnabled`：4 处读取面 + `AbstractConfigProvider.reset()` 按视图重采样 + `CoreInitialization.getBootstrapLocation()`
  - `testTwoParallelContextsDoNotLeak`：双线程并行两上下文 `context-A|context-A|profile-A|context-A` 与 `context-B|context-B|profile-B|context-B`，退出后 ThreadLocal 视图为空
- 全量：`./mvnw -o -pl nop-core-framework/nop-config test` → `Tests run: 62, Failures: 0, Errors: 0, Skipped: 0`（exit 0）
- `./mvnw -o -pl nop-core-framework/nop-config -am test` → 11 模块全 SUCCESS，nop-config 62/0/0（exit 0）
- 注：`./mvnw -o -pl nop-core-framework/nop-config test` 裸名可用（与计划提示一致），`-pl nop-config` 不可用。

### P3 / G3 实测

- 命令：`java -cp "_tmp/2723-probe/classes:$CP" -Dprobe.cp="$CP" G3Runner`（exit 0，日志 `_tmp/2723-probe/repo-g3.log`；连续 3 轮 + 仓内脚本再跑均 PASS）
- 具体 `NopJunitExtension` 管理类：`G3TargetTest extends JunitBaseTestCase`（`@ExtendWith({NopJunitExtension.class, NopJunitParameterResolver.class})`），由两个隔离 loader 内的 JUnit Platform Launcher（6.1.3，与 junit-jupiter 6.1.3 版本对齐）并行执行。
- 实测数字：`G3_PARALLEL totalMs=2532 ownDriverResidual=0`
  - loader=A：`testsFound=1 succeeded=1 failed=0 clock=1700000000000 db=g3-fdfd9852-55aa-49e2-be53-8dfcf50ed80a tcclOk=true driversBefore=1 deregistered=1 driversAfter=0 elapsedMs=2505`
  - loader=B：`testsFound=1 succeeded=1 failed=0 clock=1800000000000 db=g3-2fa42083-c036-4533-937c-3fe38e514831 tcclOk=true driversBefore=1 deregistered=1 driversAfter=0 elapsedMs=2506`
  - `G3_HASH reuseHit=true driversBefore=1 deregistered=1 driversAfter=0 gcRounds=1 unloaded=true elapsedMs=6`
  - 连续 3 轮复跑：`totalMs=3740/1934/1570`，两 loader 均 1F0E0S→`succeeded=1 failed=0`，hash 失配 `gcRounds=1 unloaded=true`，`ownDriverResidual=0`。

### P4 平台回归实测

- `./mvnw -o -pl nop-kernel/nop-api-core test` → `Tests run: 229, Failures: 0, Errors: 0, Skipped: 0`（exit 0）
- `./mvnw -o -pl nop-kernel/nop-core test` → `Tests run: 643, Failures: 0, Errors: 0, Skipped: 2`（exit 0）
- `./mvnw -o -pl nop-autotest/nop-autotest-junit test` → `Tests run: 2, Failures: 0, Errors: 0, Skipped: 0`（exit 0）
- `node ai-dev/tools/check-doc-links.mjs --strict` → 1 pre-existing error（`docs-for-ai/02-core-guides/e2e-testing.md:76` 指向不存在的 flux-guide 路径，与本次改动无关；本次改动未引入新链接错误）

## Closure

Closure Audit: **accepted** — Independent Closure Auditor `audit-2723`（独立于 draft reviewer `review-2723` 与执行人 `exec-2723`），2026-12-30，ownership=whole-files（审 `bea260e403` 17 files +1783/-13 整体；除本节外不改任何文件）。

Auditor Re-run（2026-12-30，全部 exit 0）：
- 写集：`git show --stat bea260e403` = 17 files +1783/-13；`git diff-tree --name-status` 逐路径核对全部属 plan 2723（G1/G3 探针 5、G2 平台 config 8、pom/log/plan 3 + 新增 plan 1）；工作区并行脏面（大量 M/??，含 ai-dev/、db-migration、web-site 等）零混入提交。
- G1/G3：`bash _tmp/2723-probe/run-probes.sh` 1 轮 + 独立连跑 4 轮，共 5 轮均 `G1_RESULT=PASS`、`G3_RESULT=PASS`：G1 每轮 `gc rounds=1 (max=3, timeoutMs=3000) unloaded=6/6`、`DriverManager residual own-loader=0/while reachable=0/after GC=0`、`connectionsTracked=0`；G3 每轮两 loader 均 `testsFound=1 succeeded=1 failed=0`、`clock=1700000000000 vs 1800000000000`、H2 mem UUID 各异、`tcclOk=true`、`driversBefore=1 deregistered=1 driversAfter=0`，`G3_HASH reuseHit=true ... gcRounds=1 unloaded=true`，`ownDriverResidual=0`（4 轮 totalMs=2251/1269/2024/1986，脚本轮 1692）。
- G2：`./mvnw -o -pl nop-core-framework/nop-config test` → **62/0/0**（含 `TestIsolatedConfigContext` **3/0/0**）；额外回归 `./mvnw -o -pl nop-kernel/nop-api-core,nop-kernel/nop-core,nop-autotest/nop-autotest-junit test` → **229/0/0**、**643/0/0(2 skipped)**、**2/0/0**。
- `node ai-dev/tools/check-doc-links.mjs --strict` → 1 error：`docs-for-ai/02-core-guides/e2e-testing.md:76` 指向不存在的 nop-chaos-flux 仓文档 flux-guide/13-testing.md，在父提交 `356de8c9c8` 同位置已存在且本提交未触碰该文件/`check-doc-links.mjs`，属 pre-existing。

Findings：
- **F1（accepted，AC1-AC5 全达成）**：四处配置读取面按 `ConfigPropertyAccess` 统一门控（`AbstractConfigProvider.java:50,70,102`、`SimpleConfigProvider.java:30`、`SysPropertyConfigSourceLoader.java:26,32`、`ConfigStarter.java:454-464`、`CoreInitialization.java:304,327`、`EnvConfigSourceLoader.java:26-29`），无激活视图且开关缺省时逐条回落原 `System.getProperty/getProperties/getenv` 路径；diff 无无关注释/重构（仅两处 EOF 换行补齐）。`TestIsolatedConfigContext.java:27-47` 断言缺省 sysprop 读/SimpleConfigProvider/SysProperty loader/`assignConfigValue` fail-fast；`:50-91` 断言 4 处 + `reset()` 重采样 + `getBootstrapLocation()` 均读视图且 JVM sysprop 不被改写；`:94-186` 双线程 `CountDownLatch` 同步并行断言 `context-A|context-A|profile-A|context-A` 与 B 互不影响，退出后 `currentView()==null`——非恒真。destroy 契约核实为同 loader 反射 deregister + 连接跟踪关闭（`DestroyProbeHelper.java:428-442`、`DestroyProbe.java:127-138`）、分方法清栈（`DestroyProbe.java:85-144,186-188`）、TCCL 恢复与 `IsolatedConfigContext.clear()`（`DestroyProbe.java:98`、`G3Runner.java:171-174`）；TCCL 全程非空并指向当前 loader（`G3Runner.java:93,117`、`G3TargetTest.java:52-53`）。
- **F2（minor，non-blocking，接入 WI 需补 hash 规范）**：D2 hash 规范（`plan:148`）列举 classpath/_vfs/META-INF/services/测试配置资源/sysprop-env 子集，**未含 `@NopTestProperty`/`@NopTestConfig` 静态注解值**，而 G4 条件 2（`plan:154`）明确要求注解差异纳入 hash 或保证注解相同的类同 hash；G3 实测 `G3TargetTest.java:25-26,45` 的 `expected=UNSET-A` 已被注解覆写，证据充分且诚实披露。建议后续 WI 把静态注解值纳入 hash 键并在 G4 接入设计中统一 D2 与条件 2。
- **F3（minor，non-blocking，D4 残余 env 泄漏口）**：`EnvConfigSourceLoader.java:26-29` 在隔离态返回空 env 防宿主泄漏，但 `CoreInitialization.java:329,332` 的 `getBootstrapLocation()` 在视图无 `nop.config.bootstrap-location` 时仍回落 `System.getenv(ENV_CONFIG_BOOTSTRAP__LOCATION / ENV_CONFIG_BOOTSTRAP_LOCATION)`；宿主若设这两个 env 变量，隔离 loader 仍会读到宿主值。本轮 G3 视图显式注入 `nop.config.bootstrap-location`（`G3Runner.java:106`）未触发；后续 WI 应在隔离态一并对 env 回退门控。
- **F4（minor，non-blocking，容量口径精度）**：G4 loader 池上限（`plan:151`）建议按「`2g / 单 loader 实测占用`」核定，但 G3 日志/探针未采集单 loader Metaspace 占用，仅记 `-Xmx8G -XX:MaxMetaspaceSize=2g` 下双 loader 稳定；该数字应标注为待后续 WI 实测，不得在接入评审中当作已测容量。另 `ConfigPropertyAccess.java:48-52` 的 `makeConfigReference` 无调用方（未用工具方法），不影响行为。
- **偏离核验**：`IsolatedConfigContext` 实际 API 为 `run(view,...)/newView(hash)/runWithHash`（`IsolatedConfigContext.java:78-110`）而非计划 `run(hash, supplier)`，且 G3 用 `IClock` 代理 + `@NopTestConfig(useTestClock=false)`（`G3Runner.java:124-141`、`G3TargetTest.java:24`）替代 `TestClock`，均已在 Execution 偏离记录（`plan:130-134`）如实登记且理由成立（每 loader 独立可写拷贝视图、`TestClock` 全局单调时间无法固定按 loader 时间点）。

AC 逐条裁决：AC1（≤3 轮 GC 6/6 回收 + DriverManager 零残留，可复现落档）PASS；AC2（缺省等价 + 仅 opt-in 分支 + 真实 `NopJunitExtension` 类并行两上下文隔离单测）PASS；AC3（双隔离 loader 并行真实 `G3TargetTest` 1F0E0S/侧、四向隔离 + hash 失配卸载零残留）PASS；AC4（G4 GO 受条件约束、证据实测、无预设）PASS；AC5（显式 pathspec 17 files、无并行脏面、不触碰 nop-ib 默认链与 erp 仓）PASS。

Follow-up 承载建议：G4 接入属后续 WI（本计划 Non-Goals 明确）；建议将 F2（hash 纳入静态注解并对齐 D2）、F3（隔离态 env 回退门控）、F4（单 loader Metaspace 实测与池上限/LRU 核定）连同 G4 四条前置条件（全局默认并行互斥、Launcher 6.1.3 版本对齐、H2 连接 loader 内发起、进程级资源 hash 前缀化）落入新 roadmap 行/backlog WI，**本闭审不改 roadmap**。

## Execution

### 实施摘要（exec-2723，2026-12-30）

- **G1 可复现探针**：`nop-autotest/nop-autotest-junit/src/test/java/io/nop/autotest/junit/isolation/{DestroyProbe,DestroyProbeHelper}.java`。destroy 契约 = ① 同 loader 内反射调用 `DestroyProbeHelper.deregisterOwnDriversAndCloseConnections()`（`DriverManager.deregisterDriver` 全部本 loader 驱动，JDK26 跨 loader 调用抛 SecurityException）+ 关闭所有跟踪连接；② 分方法隔离栈帧（所有 loader/class/field/proxy/clock/TCCL 局部在返回时失效）；③ 恢复 TCCL 与 `IsolatedConfigContext.clear()`；④ `URLClassLoader.close()`；⑤ ≤3 轮 `System.gc()` + 3000ms 超时上限 + `WeakReference` 6/6 回收 & `DriverManager` 零残留断言。JUL/Locale/TimeZone/System.out 覆盖清零纳入 destroy 契约清单（本探针未触发这些全局覆盖，故无额外恢复动作）。
- **G2 隔离开关**：新增 `io.nop.api.core.config.IsolatedConfigContext` 与 `ConfigPropertyAccess`（`nop-api-core`），统一转发四处读取面：
  1. `AbstractConfigProvider.java:50,71,103` → `ConfigPropertyAccess.staticValueOf/getProperty`（含 `reset()` 按当前视图重采样，覆盖 `NopJunitExtension.beforeAll/afterAll` 链路）
  2. `SimpleConfigProvider.java:30` → `ConfigPropertyAccess.getProperty`
  3. `SysPropertyConfigSourceLoader.java:25,31` + `EnvConfigSourceLoader.java:26`（隔离态返回空 env，防止宿主 env 跨 loader 泄漏）+ `ConfigStarter.initConfigProvider`（隔离态不继承前任 provider 的静态引用/快照，改由当前上下文视图采样）
  4. `CoreInitialization.java:303,326`（`loadBootstrapConfig` / `getBootstrapLocation`）
  - 开关语义：`ConfigPropertyAccess.isIsolationEnabled()` 在激活的上下文视图内先读 `nop.test.classloader-isolation.enabled`；无上下文或无开关时逐字节回落 JVM sysprop 原路径，缺省零变化。
  - 单测：`nop-core-framework/nop-config/src/test/java/io/nop/config/source/TestIsolatedConfigContext.java`（3 测试覆盖缺省等价、四处接管、双上下文并行隔离）。
- **G3 并行探针**：`.../isolation/{G3Runner,G3LaunchHelper,G3TargetTest}.java`。两个 `URLClassLoader(name, urls, ClassLoader.getPlatformClassLoader())` 线程并行，TCCL 全程指向本 loader；`IsolatedConfigContext.newView(hash)` 注入不同 `g3.tag` / `g3.clock.base` / H2 mem UUID；JUnit Platform Launcher 在 loader 内经 `G3LaunchHelper` 执行真实 `G3TargetTest`（`JunitBaseTestCase` + `NopJunitExtension`），断言 `CoreMetrics.currentTimeMillis()`、`g3.tag` 视图、IoC 容器、H2 mem UUID 全隔离且 1F0E0S；随后 hash 复用命中 + 失配丢弃 → G1 卸载 + DriverManager 零残留。
- **pom 变更**：`nop-autotest/nop-autotest-junit/pom.xml` 增加 test-scope `junit-platform-launcher`，并在模块 surefire 配置 `includes=**/Test*.java` + exclude `G3TargetTest.java`（后者是 G3Runner 在隔离 loader 内驱动的探针目标类，非 standalone surefire 类；不改动根 pom 共享 surefire 配置）。
- **偏离记录**：
  - G2 计划在 `IsolatedConfigContext` 上提供 `run(hash, supplier)`；实际实现为 `run(Map<String,String> view, Supplier)` + `newView(hash)` + `runWithHash(hash, supplier)`，使每个 loader 可持有独立可写视图（拷贝语义），避免共享可变 `Properties`；语义等价且更严格。
  - G3 计划写 `CoreMetrics.registerClock(TestClock)`；实际在隔离 loader 内注册 `IClock` 代理返回固定 `clockBase`（1700000000000 / 1800000000000）以精确断言时钟隔离。`@NopTestConfig(useTestClock=false)` 避免 `NopJunitExtension` 覆盖探针时钟；`TestClock` 本身为全局单调时钟实现，其 `currentTimeMillis()` 不提供按 loader 固定时间点，故采用 `IClock` 代理（等价契约）。
  - G2 单测并行两上下文使用 `AppConfig.var("nop.profile")` 而非 `AppConfig.activeProfile()`（`ApiConfigs.CFG_PROFILE` 静态引用在类加载期已固定，与本次开关改动无关）。
  - `EnvConfigSourceLoader` 在隔离态返回空 env（计划未明列，属 D4/D5 防止宿主 env 跨 loader 泄漏的必要补齐；缺省态逐字节不变）。

### G4 裁定：GO（受条件约束，接入另立后续计划）

**裁定：GO** —— 「parent=PlatformClassLoader 的隔离 ClassLoader 作为 nop-ib 测试执行单元」在平台代码与 JDK 26 上实证可行；本计划不直接替换 nop-ib 执行引擎，建议另立 WI 做受控接入。

实证依据：

1. **卸载与 DriverManager 契约成立（G1）**：双 loader 各加载 `CoreMetrics` + `org.h2.Driver`，在 1 轮 `System.gc()` 内 6/6 WeakReference 回收（限 ≤3 轮 / 3000ms），`DriverManager.getDrivers()` 本 loader 残留 0，连接跟踪关闭 0 泄漏。已证伪的旧钉住根因是栈槽/跨 loader 调用，而非 ClassLoader JAR 缓存。
2. **平台配置隔离成立（G2）**：`nop.test.classloader-isolation.enabled` 缺省 false 时 `nop-config` 59→62（新增 3 个 opt-in 测试）零回归；开启态四处读取面与双并行上下文互不污染；`nop-api-core` 229/229、`nop-core` 643/643（2 skipped）、`nop-autotest-junit` 2/2 全绿。
3. **真实 NopJunitExtension 并行执行成立（G3）**：两隔离 loader 并行各跑 `G3TargetTest extends JunitBaseTestCase`，均 `testsFound=1 succeeded=1 failed=0`（2F/0E），时钟（1700000000000 vs 1800000000000）、配置视图（A vs B）、IoC 容器、H2 mem UUID（不同 UUID）全隔离；TCCL 非空且等于当前 loader（`ClassPathResource.java:140-143` 回退风险消除）；hash 命中 `reuseHit=true`，失配丢弃 `gcRounds=1 unloaded=true`，DriverManager 残留 0。

接入设计要点（后续 WI）：

- **hash 规范（D2 落地）**：`sha256(有序 classpath 条目列表[路径+jar 内容/directory tree hash] + _vfs 资源树 hash + META-INF/services 树 hash + 测试配置资源 hash + 影响配置的 sysprop/env 子集[nop.profile/user.dir/java.io.tmpdir] + 隔离模式版本)`；有序性必须纳入；配置输入键变化即失配重建，复用同 hash 的 loader，失配先走 G1 destroy 契约再等 GC 确认。
- **destroy 契约（D3 落地）**：同 loader 内 `DriverManager.deregisterDriver` 全部本 loader 驱动 + 关闭所有连接；清空所有 loader/class/field/proxy/ThreadLocal/TCCL 引用（分方法隔离栈槽）；恢复 TimeZone/Locale/System.out/err/Security provider/JUL handler 覆盖；关闭守护线程与文件句柄；≤3 轮 `System.gc()` + 超时上限 + WeakReference/DriverManager 零残留断言。
- **sysprop 视图注入**：执行器开启 `nop.test.classloader-isolation.enabled`，为每 loader 建 `IsolatedConfigContext.newView(hash)`，执行全程 TCCL=当前 loader，结束 `clear()`；`BaseTestCase.setTestConfig` 经 `AppConfig.getConfigProvider().assignConfigValue` 只写 per-loader provider，不写 JVM 系统属性。
- **loader 池上限与 worker pool 并存**：保留 `JUnitWorkerPool` 处理非隔离/存量用例；隔离 loader 池以 Metaspace 预算设上限（建议按 `2g / 单 loader 实测占用` 核定，G3 双 loader 峰值未触发压力，`-Xmx8G -XX:MaxMetaspaceSize=2g` 下稳定），池满时按 LRU 触发 G1 destroy；进程级资源（文件锁、端口、`java.io.tmpdir`、relative H2 路径）按 hash 前缀化。
- **必须前置消解的条件（go 的边界）**：
  1. 并行测试不得写 JVM 全局默认（`TimeZone.setDefault`/`Locale.setDefault`、`System.setOut/setErr`、`Security.addProvider`）——现有 `TestJsDate.java:37,43`、`TestConvertHelper.java:216,229`、`IbJUnitRunner.java:391,392`、`BcHelper.java:14` 需纳入隔离视图模拟或标记 non-parallel；
  2. `@NopTestProperty`/`@NopTestConfig` 是类静态注解，同 hash loader 复用不同测试类时，`NopJunitExtension.beforeAll` 的 `assignConfigValue` 会覆写静态注解值（G3 实测 `g3.tag` 从视图 `A` 被覆写为 `UNSET-A`）——执行器须保证「注解配置相同的类」共享同一 hash，或对注解差异纳入 hash 键；
  3. JUnit Platform Launcher 必须与 junit-jupiter 版本严格对齐（本仓 6.1.3；混用 1.14.4 launcher 触发 `JUnitException` 版本冲突检测）；
  4. `DriverManager.getConnection` 的 JDK caller-class 检查要求 H2 连接由隔离 loader 内代码发起，外层直接调用会 `No suitable driver found`。

## Acceptance Criteria

1. G1：destroy 契约执行后 `WeakReference<Class<?>>` 与 `WeakReference<ClassLoader>` 在 ≤3 轮显式 `System.gc()`（附轮询超时上限）内均回收，`DriverManager.getDrivers()` 无本 loader 残留（可复现探针/测试落档）；若 no-go 如实给出钉住链与证据，不虚报。
2. G2：缺省关闭态行为等价（`./mvnw -o -pl nop-core-framework/nop-config test` 既有单测 0F0E；`git diff` 仅含 opt-in 分支、无无关注释/重构）；开启态两个隔离上下文（含真实 `NopJunitExtension` 管理类）并行设置不同 `nop.*` 配置互不污染（单测断言）。
3. G3：两个隔离 loader 并行执行真实 Nop 测试类（Execution 填实具体 `NopJunitExtension` 管理类名与 mvn/java 命令、tests/F/E 数字），时钟/配置/IoC/DB 全隔离且全绿；hash 失配丢弃后 G1 卸载与 DriverManager 零残留成立。
4. G4：裁定档含明确 go/no-go 与证据引用；所有数字为实测，不预设。
5. 提交显式 pathspec，无并行脏面混入；不触碰 nop-ib 默认执行链与 erp 仓。
