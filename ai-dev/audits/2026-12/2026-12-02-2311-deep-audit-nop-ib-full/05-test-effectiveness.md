# 维度 16 & 21：测试覆盖质量与单元测试有效性（第 1 轮初审）

> 审计模块：`nop-tools/nop-ib`
> 审计日期：2026-12-02
> 覆盖范围：全部 68 个 `Test*.java` + 2 个 `ForkLog*Probe.java`（273 个真实 `@Test`），对照 56 个生产 Java 类与 `bin/` 脚本

---

### [TEST-01] `TestCacheDefaultOn` 弱断言掩盖真实生产缺陷：`--no-cache` 在 `NopIbMain` 中为空分支（完全失效）

- **文件**：`nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestCacheDefaultOn.java:69-96`、`nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbMain.java:126,159-165`
- **证据片段**：
  ```java
  // TestCacheDefaultOn.java:70-81
  @Test
  void noCacheFlagAccepted() throws Exception {
      int code = run(repo(), "--no-cache");
      assertNotEquals(3, code, "--no-cache must be recognized (not fall to positional)");
  }
  // NopIbMain.java:161-163
  } else if ("--no-cache".equals(arg)) {
      // run-always: skip the green-result cache entirely (see TestCacheStore)
  }
  ```
- **严重程度**：P0
- **现状**：命中 P-3 / 假保护。4 个用例全部只断言 `assertNotEquals(3, code)`，掩盖了 `NopIbMain.java:162` 遗漏 `useCache = false;` 的真实缺陷。
- **风险**：`--no-cache` 完全失效却测试全绿；任何导致 `exit=1` 的回归也不会报警。
- **建议**：补齐 `useCache = false;` 并重写 `TestCacheDefaultOn`，预埋绿色缓存并验证默认命中 `cached-up-to-date`、`--no-cache` 真正跳过缓存、`--force` 绕过缓存。
- **信心水平**：确定
- **误报排除**：核对 `NopIbMain.java:115-215` 确认 `useCache` 从未被赋 `false`。
- **复核状态**：待复核

---

### [TEST-02] `TestServiceCore.engineLruEvictsOldestRoot` 断言为永真式（Tautology），LRU 驱逐零保护

- **文件**：`nop-tools/nop-ib/src/test/java/io/nop/ib/service/TestServiceCore.java:179-194`
- **证据片段**：
  ```java
  for (int i = 0; i < 9; i++)
      core.engineFor(roots.get(i));
  IbEngine evicted = core.engineFor(roots.get(0));
  assertSame(core.engineFor(roots.get(8)), core.engineFor(roots.get(8)),
          "recent roots stay cached");
  assertNotSame(core.engineFor(roots.get(0)), evicted == core.engineFor(roots.get(0)) ? null : evicted,
          "evicted root must be rebuilt as a fresh instance");
  ```
- **严重程度**：P0
- **现状**：命中假保护/永真式断言。未在插入 `1..8` 前保存 `roots[0]` 初始实例，`assertNotSame(x, evicted == x ? null : evicted)` 对任意非 null 对象恒为真。
- **风险**：删光 LRU 驱逐逻辑测试依然绿灯。
- **建议**：插入 `roots[0]` 时捕获 `first0`，插入 `1..8` 后再取 `rebuilt0`，直接断言 `assertNotSame(first0, rebuilt0)` 并验证访问刷新 LRU 顺序。
- **信心水平**：确定
- **误报排除**：三元表达式对任何非 null 返回值恒真。
- **复核状态**：待复核

---

### [TEST-03] `TestFacadeAddModulesOracle` 全部 3 个用例因运行时守卫永假静默早退，报假绿零执行

- **文件**：`nop-tools/nop-ib/src/test/java/io/nop/ib/javac/TestFacadeAddModulesOracle.java:45-97`、`nop-tools/nop-ib/pom.xml:1-103`
- **证据片段**：
  ```java
  private boolean incubatorAvailable() {
      try {
          Class.forName("jdk.incubator.vector.ByteVector");
          return true;
      } catch (ClassNotFoundException e) { return false; }
  }
  @Test void addModulesMirroredCompilesIncubatorImport() throws Exception {
      if (!incubatorAvailable()) return;
  ```
- **严重程度**：P1
- **现状**：标准 JDK boot layer 默认不解析 `jdk.incubator.vector`，`Class.forName` 恒抛 CNFE，全部 3 个用例静默 `return` 报 PASSED，使 `io.nop.ib.javac` 实际执行覆盖率为 0%。且第 3 个用例 `Plain.java` 不使用任何 preview 特性。
- **风险**：`JavaCompilerFacade` 核心参数镜像（`--add-modules`/`--enable-preview`/`--release`/`-parameters`/`-proc:none`）无任何自动化保护。
- **建议**：改用 `ModuleFinder.ofSystem().find("jdk.incubator.vector").isPresent()` + `Assumptions.assumeTrue`，并补充 `JavaCompilerFacade` 核心选项与诊断的必跑测试。
- **信心水平**：确定
- **误报排除**：pom 与父 pom 均无 `--add-modules jdk.incubator.vector`。
- **复核状态**：待复核

---

### [TEST-04] `TestExcludedTagFilter` 与 `TestIncludedTagFilter` 命中 P-9（名义测试）：零调用 SUT

- **文件**：`nop-tools/nop-ib/src/test/java/io/nop/ib/junit/TestExcludedTagFilter.java:23-54`、`nop-tools/nop-ib/src/test/java/io/nop/ib/junit/TestIncludedTagFilter.java:24-55`
- **证据片段**：
  ```java
  Launcher launcher = LauncherFactory.create();
  LauncherDiscoveryRequestBuilder filteredReq = LauncherDiscoveryRequestBuilder.request()
          .selectors(DiscoverySelectors.selectClass(Probe.class))
          .filters(TagFilter.excludeTags(List.of("slow")));
  ```
- **严重程度**：P1
- **现状**：两个测试类从未 import 或调用 `io.nop.ib.*` 中任何类，仅在测试 JUnit Platform 自身 `TagFilter`。
- **风险**：删除 `IbJUnitRunner` 的 tag filter 接线测试仍全绿。
- **建议**：改为经 `JUnitForkExecutor`（传入带 `surefireExcludedGroups`/`surefireGroups` 的 `IbModule`）真实驱动 `IbJUnitRunner` 验证过滤行为。
- **信心水平**：确定
- **误报排除**：全文仅 55 行，逐行核实零 SUT 调用。
- **复核状态**：待复核

---

### [TEST-05] `JUnitWorkerPool`（688 LOC）与 `IbJUnitRunner` worker 模式完全测试真空

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:29-483`、`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/IbJUnitRunner.java:92-512`
- **证据片段**：`JUnitWorkerPool` 承担常驻 worker JVM 池、协议握手、watchdog 超时、崩溃重试、resetFailed 差量重跑、退役回收，但测试代码中引用次数为 0。
- **严重程度**：P1
- **风险**：高危子进程复用与协议路径无回归网。
- **建议**：补充真实子进程集成测试，覆盖多类复用、退役、崩溃重试、watchdog 超时与 resetFailed 差量重跑。
- **信心水平**：确定
- **误报排除**：全量 grep `src/test/java` 确认引用为 0。
- **复核状态**：待复核

---

### [TEST-06] `ResourceSync`（192 LOC）零测试覆盖

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/ResourceSync.java:47-120`
- **证据片段**：`src/test/java` 中对 `ResourceSync` 直接引用为 0，所有编译测试 fixture 均配空资源列表。
- **严重程度**：P1
- **风险**：增量资源拷贝、源删目标清、新 worktree 对账全无回归保护。
- **建议**：新增 `TestResourceSync` 覆盖 main/test 资源拷贝、删除同步、`reconcileModule` 补拷与跳过最新文件。
- **信心水平**：确定
- **误报排除**：检查全部 `compile/` 测试确认资源列表为空。
- **复核状态**：待复核

---

### [TEST-07] `TaskRunner` 缺失超时与增删输入/`xscript` 测试，掩盖真实看门狗死锁缺陷

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java:87-104`、`nop-tools/nop-ib/src/test/java/io/nop/ib/tasks/TestTaskRunner.java:90-182`
- **证据片段**：`TestTaskRunner` 未覆盖超时、`xscript`、输入增删、跨平台分隔符，直接放过了 `errStream.readAllBytes()` 先于 `waitFor(TIMEOUT)` 的实 bug（同 `SEC-05`/`CONC-03`）。
- **严重程度**：P1
- **建议**：补齐超时强杀（可注入短 timeout）、`xscript`、输入文件增删触发失效等测试。
- **信心水平**：确定
- **误报排除**：逐行阅读 `TestTaskRunner.java` 确认。
- **复核状态**：待复核

---

### [TEST-08] `TestServeHttp` 存在 P-7 跨用例隐式顺序依赖，且 HTTP 测试类未关闭服务器与未保护 `holdLane`

- **文件**：`nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestServeHttp.java:64-70,225-250`、`nop-tools/nop-ib/src/test/java/io/nop/ib/service/TestServeHttpAsync.java:96-102,123-156,201-239`
- **证据片段**：`queueEndpointExposesLaneDepthAndRunningCmd` 依赖前序用例留下的 lane，单跑必红；`@AfterAll stop()` 空实现泄漏 server 与 20 线程；`holdLane(true)` 无 `try/finally`。
- **严重程度**：P1
- **建议**：用例自包含提交任务；为 `ServeHttp` 增加 `AutoCloseable` 句柄在 `@AfterAll` 关闭；所有 `holdLane(true)` 放 `try/finally`。
- **信心水平**：确定
- **误报排除**：核对 `TestServeHttp.start()` 确认初始无预热 job。
- **复核状态**：待复核

---

### [TEST-09] `TestCompileScopeExpansion.selectionStaysCallerScoped` 为空心测试（模块无任何测试类）

- **文件**：`nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestCompileScopeExpansion.java:29-63,160-183`
- **证据片段**：`setup()` 仅放 `A.java` 和 `B.java`，无任何 `src/test/java` 测试类，故 `assertFalse(output.contains("\"selectedTest"))` 在破坏性回归下也恒过。
- **严重程度**：P1
- **建议**：在 `modA/src/test/java` 放置引用 `A`/`B` 的 `ATest`/`BTest`，验证改 `B.java` 但传 `--paths A.java` 时编译覆盖 `B` 且只选 `ATest` 不选 `BTest`。
- **信心水平**：确定
- **误报排除**：核对全文件确认无任何测试源与测试索引。
- **复核状态**：待复核

---

### [TEST-10] 并发与异步测试缺 `@Timeout` 且依赖固定 `Thread.sleep`/墙钟阈值断言

- **文件**：`TestServeHttpAsync.java`、`TestPlanScopeParallelDispatch.java`、`TestAsyncJobApi.java`、`TestServiceCore.java`
- **严重程度**：P2
- **现状**：6 个并发/HTTP 测试类缺类级 `@Timeout`；`TestPlanScopeParallelDispatch` 用 `elapsed < 420` 测并行而非 `CountDownLatch` 屏障；多处 `gate.notifyAll()` 未放 `finally`。
- **建议**：统一加 `@Timeout`，用 `CountDownLatch`/屏障替代敏感墙钟断言，所有锁释放入 `finally`。
- **信心水平**：确定
- **误报排除**：对照 `docs-for-ai/02-core-guides/testing.md` 规范核实。
- **复核状态**：待复核

---

### [TEST-11] 全局静态状态与宿主环境耦合

- **文件**：`TestAsyncJobApi.java`、`TestServiceCore.java`、`TestServeCommand.java`、`TestClasspathMaterializer.java`、`TestBatchedMavenFallback.java`
- **严重程度**：P2
- **现状**：`ProgressRegistry` 缺 `clear(Path)` 致测试脏留；4 处设置已废弃的 `nop.ib.rootsLedger` 未清理；`TestServeCommand` 依赖真实宿主仓库根目录；`TestBatchedMavenFallback:128` 断言 `"-am -am"` 永假（实际输出格式为 `[-am][-am]`）。
- **建议**：补 `ProgressRegistry.clear(Path)`、`TestServeCommand` 改 `@TempDir`、清理废弃属性设置、修复 `TestBatchedMavenFallback` 断言。
- **信心水平**：确定
- **误报排除**：已核实其余 static seam 均已在 `finally`/`@AfterEach` 恢复。
- **复核状态**：待复核

---

### [TEST-12] `cli/` 多个命令与 HTTP 错误分支测试真空

- **文件**：`ClasspathCommand.java`（0 测）、`BenchCommand.java`（0 测）、`Commands.java`（explain/cache/plan）、`ServeHttp.java`（429 / DELETE-200 / longPoll 降级 / 405 / `projectDir=`）、`ServeCommand.java`（JSONL 主循环）
- **严重程度**：P2
- **建议**：补齐 `TestClasspathCommand`、`ServeHttp` 边界/取消/过滤测试与 `TestServeCommand` 管道循环测试。
- **信心水平**：确定
- **误报排除**：全量 grep 确认引用为 0。
- **复核状态**：待复核

---

### [TEST-13] `service/` 关键边界测试真空：8MB 截断、`>100` 历史淘汰删日志、并发取消竞态

- **文件**：`ServiceCore.java:254-273`、`JobRegistry.java:1-217`、`TestAsyncJobApi.java:287-295`
- **严重程度**：P2
- **建议**：补充超大输出截断、`cli` 抛异常释放 `budget`、`>100` 终态任务淘汰删日志、取消竞态测试。
- **信心水平**：确定
- **误报排除**：`TestServeHttp.oversizedBodyRejectedWith413` 仅测请求体而非响应 payload。
- **复核状态**：待复核

---

### [TEST-14] `bin/` 全部 Shell 脚本（496 LOC）零自动化测试

- **文件**：`nop-tools/nop-ib/bin/package-ib.sh`、`nop-tools/nop-ib/bin/ib`
- **严重程度**：P2
- **建议**：增加 Unix/bash 环境下对 `ib-run` 参数传递、`--json` 输出、退出码透传、`ib-run-dev` 路径校验的自动化冒烟测试。
- **信心水平**：确定
- **误报排除**：核对全目录确认无脚本测试。
- **复核状态**：待复核

---

### [TEST-15] 端到端闭环验证缺口（Anti-Hollow）

- **文件**：`TestServeHttp` / `TestServeHttpAsync` / `TestAutoCompileBeforeTest` / `TestPlanScopeParallelDispatch`
- **严重程度**：P2
- **现状**：各层单测普遍用 lambda 替身切开，缺乏“HTTP `/v1/run` → 真实 javac → 真实 `IbJUnitRunner` → 缓存命中 → `--no-cache` 强制重跑 → 源码改坏必红”的端到端闭环回归测试。
- **建议**：新增自包含端到端闭环测试。
- **信心水平**：确定
- **误报排除**：核对全部 68 测试类确认无完整端到端链路。
- **复核状态**：待复核

---

### [TEST-16] 次要反模式与边界缺口汇总

- **文件**：`TestUnitIndexer.java:177,291-318`、`TestDepsUnresolvedFallback.java:99-116`、`TestWave7ExperimentKnobs.java:40`、`TestServiceCore.java:262-267`、`TestTaskConfig.java:160-170`、`JsonIn.java`、`GitChanges.java`
- **严重程度**：P3
- **现状**：`TestUnitIndexer` 漏 JUnit3 `suite()` 且硬编码 `:`；`TestDepsUnresolvedFallback` 用 `pom.xml` 未验证真正的 fast path；`TestWave7ExperimentKnobs:40` 镜像公式；`TestServiceCore.modelCommandIsServiceable` 未 `await`；`JsonIn`/`GitChanges` 缺单测。
- **建议**：逐项补齐有效断言与缺失单测。
- **信心水平**：确定
- **误报排除**：逐行核实。
- **复核状态**：待复核

---

## 有效测试比例估算

- 273 个真实 `@Test` 中：高价值有效测试 **239（87.5%）**；有效但脆弱/顺序依赖/时间敏感 **20（7.3%）**；无效/假保护/永真/零执行/名义测试 **14（5.1%）**。
