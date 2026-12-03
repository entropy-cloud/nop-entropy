# nop-ib 开放式对抗审查与架构设计批判

> 审计模块：`nop-tools/nop-ib`
> 审计日期：2026-12-02
> 方法论：`ai-dev/skills/open-ended-adversarial-review-prompt.md`

---

### [AR-01] 测试绿结果缓存可被“子集选择”投毒 —— 文档所谓“盲区”实为可修复的数据模型缺陷

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:784-813`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java:96-135`
- **证据片段**：
  ```java
  static TestRun runModuleMaybeCached(IbEngine engine, ..., List<String> classes, ...) {
      ...
      Map<String, Object> hit = cache.hit(module.getArtifactId(), fp);   // 不检查 classes 是否为子集
      ...
      if ("junit-fork".equals(run.kind) && run.exitCode == Commands.EXIT_OK) {
          cache.record(module.getArtifactId(), cache.fingerprint(engine, module), 0, t, f, e, sk);
  ```
- **严重程度**：P0
- **现状**：指纹是模块级的，不含选择集。plan scope 中 `dispatchPlanTasks` 对“选中类子集”（`PlanTask(module, classes, ...)`）同样走 `runModuleMaybeCached`。两个方向的假绿：(1) 只跑 1 个类绿了 → 以模块级指纹记录 GREEN → 之后全模块请求被 `cached:true` 免执行；(2) 全模块绿缓存被用来回答不同选择集请求。
- **风险**：违反零假绿核心契约。文档将其归类为“不同测试选择集存在已复现的失效盲区”，但本质是可彻底修复的指纹键/门禁设计遗漏。
- **建议**：指纹键或缓存键纳入规范化选择集摘要，或将缓存读写严格限定在 `classes == null`（或带 selectionKey 独立分桶），彻底关闭选择集冒充与投毒。
- **信心水平**：确定
- **发现来源视角**：缓存正确性 / 两路径行为分叉

---

### [AR-02] 缓存指纹漏掉上游方法体变化 —— 直接违反设计 05 的 IB-D4 不变量

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java:214-232`
- **证据片段**：
  ```java
  for (String depId : reachedModules(model, module.getArtifactId())) {
      ...
      for (var info : depIndex.getClasses().values()) {
          digests.put(info.getClassName(), info.getAbiDigest());   // 只有 ABI digest，无 contentHash
  ```
- **严重程度**：P1
- **现状**：设计 05 IB-D4 明文规定“编译只在 ABI 变化时跨模块扩散；测试在任何行为变化（含方法体）时扩散”。但下游模块的缓存指纹对上游只取 `abiDigest`，且未包含上游 `contentHash` 与上游资源哈希，对缺失索引的上游依赖也未拒绝命中。
- **风险**：上游方法体或上游资源变化不触发下游缓存失效，导致下游测试返回 `cached:true` 假绿。
- **建议**：在指纹计算中对传递上游依赖强制要求索引存在（缺失返回 `null`），并同时纳入上游 `contentHash`（与 `abiDigest`）以及上游资源目录内容哈希。
- **信心水平**：确定
- **发现来源视角**：增量正确性第一性原理 / 设计-实现一致性

---

### [AR-03] 指纹计算是 O(E×M) 全模扫描 + miss 双重计算 + SHA-256 与文档 XXH64 裁定矛盾

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java:243-268`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:790,810`、`docs-for-ai/02-core-guides/incremental-build.md:42`
- **证据片段**：
  ```java
  for (IbModule.DepEdge d : root.getDependencies()) {
      String ga = d.getGa();
      for (IbModule m : model.getModules())          // 每条依赖边 × 全部模块
          if (m.getGa().equals(ga) && seen.add(...)) ...
  ...
  cache.record(module.getArtifactId(), cache.fingerprint(engine, module), ...);  // miss 路径第二次全算
  ```
- **严重程度**：P1
- **现状**：(1) `reachedModules` 对每条依赖边线性扫描全部 reactor 模块；(2) `runModuleMaybeCached` 在 cache miss 路径调用 `cache.fingerprint` 两次（含整棵资源树遍历）；(3) 最终使用 `sha256Hex` 拼接大字符串，与 `incremental-build.md:42`“变更检测 hash 统一为 XXH64”矛盾。
- **风险**：全仓 sweep 时放大无效 CPU 与磁盘 IO，且文档与代码自相矛盾。
- **建议**：在 `IbModel` 预建 `ga -> module` 索引并用邻接表 BFS 求闭包；miss 路径若未重编则复用（或仅按需重算）；统一哈希口径（代码换 `FastHash` 或在文档明确记录指纹哈希算法）。
- **信心水平**：确定
- **发现来源视角**：性能负优化 / 文档-代码一致性

---

### [AR-04] `TestCommand` 1827 行上帝类 + `nop-ib.config.json` 每模块重复读盘解析 5 次

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:1177-1257`
- **证据片段**：
  ```java
  private static int batchSize(IbEngine engine)         { ...读 nop-ib.config.json... }
  private static boolean useSingleFork(IbEngine engine) { ...读 nop-ib.config.json... }
  private static int workerBudgetFromConfig(IbEngine)   { ...读 nop-ib.config.json... }
  private static long forkTimeoutMs(IbEngine engine)    { ...读 nop-ib.config.json... }
  private static int workerMaxClasses(IbEngine engine)  { ...读 nop-ib.config.json... }
  ```
- **严重程度**：P1
- **现状**：5 个（连同 `configuredResetters` 共 6 个）配置读取方法在每次模块执行时各自重新读盘解析 `nop-ib.config.json`（267 模块 sweep 重复读盘解析 1300+ 次），且 1827 行单类混杂入口、调度、缓存、surefire 桥接、持久化与报告渲染。
- **风险**：I/O 浪费、重复代码漂移、后续新增执行维度难以下手。
- **建议**：抽出不可变 `TestExecutionConfig`（单次加载、校验并告警坏配置），拆分 `TestDispatcher`、`SurefireBridge`、`RerunFailedStore`、`TestReporter`。
- **信心水平**：确定
- **发现来源视角**：上帝类与耦合爆炸

---

### [AR-05] 并发模型三处真相源互相矛盾：静态 `moduleTestPool`、每 job 公平信号量、`JobBudget` 地板值

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:107-122,351-352`、`nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobBudget.java:31-35`
- **证据片段**：
  ```java
  static final int MODULE_SLOTS = moduleSlots();
  private static final ExecutorService moduleTestPool =
          Executors.newFixedThreadPool(MODULE_SLOTS, ...);
  ...
  return Math.max(2, permits / n);  // JobBudget 地板 2
  ```
- **严重程度**：P1
- **现状**：(1) `JobBudget` 地板 `max(2, permits/n)` 在小机器（如 `permits=2, n=2`）突破全局并发上限 `cores/2`；(2) 全 JVM 唯一静态 `moduleTestPool` 跨 job 无隔离，一个大 sweep job 可占满所有槽位饿死其他项目短 job；(3) 公平信号量只在单 job 内生效，但在底层的共享固定线程池边界失效。
- **风险**：多项目并发时小机器超配、跨项目相互饿死、并发约束文档与实现不一致。
- **建议**：将 `JobBudget` 地板改为 `Math.max(1, permits / n)`（或在文档与实现统一口径），评估每 job 独立有界执行器或共享资源管理器治理跨项目公平性。
- **信心水平**：确定
- **发现来源视角**：并发/调度架构矛盾

---

### [AR-06] 跨 job 全局 `System.setProperty("nop.ib.rerunBatchSize")` 导致服务模式并发互踩

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:979-985,1289`
- **证据片段**：
  ```java
  System.setProperty("nop.ib.rerunBatchSize", String.valueOf(batchSize(engine)));
  try { fork = executeRerun(...); } finally { System.clearProperty("nop.ib.rerunBatchSize"); }
  ...
  int batch = Integer.getInteger("nop.ib.rerunBatchSize", 0);
  ```
- **严重程度**：P1
- **现状**：服务模式下并发运行的多个项目 job 共享同一 JVM `System` 属性，job A 写入/清除 `nop.ib.rerunBatchSize` 会直接覆盖或清空正在执行 `executeRerun` 的 job B 的配置。
- **风险**：并发环境下测试重跑批次配置被跨项目污染（同族于此前已修复的静态 workerBudget 缺陷）。
- **建议**：将 `batchSize` 作为显式参数传入 `executeRerun`，彻底移除生产路径中的 `System.setProperty`/`clearProperty`。
- **信心水平**：确定
- **发现来源视角**：同族缺陷复发 / 全局状态

---

### [AR-07] `-pl` 路径与 plan 路径行为分叉：`--rerun-failed` 在 `-pl` sweep 下静默失效 + 死代码

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:384-441,585-586,646-657`
- **证据片段**：
  ```java
  // -pl 分支收尾无 recordLastFailed 调用
  for (String moduleId : moduleIds) {
      TestRun run = runByModule.get(moduleId);
      if (run == null || run.exitCode != Commands.EXIT_OK) failures++;
  }
  ...
  if (!explicitClasses.isEmpty())
      return Commands.EXIT_OK; // 死分支：上方已提前 return
  ```
- **严重程度**：P2
- **现状**：`-pl` 路径失败后未调用 `recordLastFailed`，导致随后执行 `ib test --rerun-failed` 找不到 `-pl` 路径的失败测试；且 585 行残留不可达死分支。
- **风险**：用户跑完 `ib test -pl :mod` 见红后执行 `--rerun-failed` 静默无事发生或重跑旧失败集。
- **建议**：在 `-pl` 路径收尾统一调用 `recordLastFailed`（抽出共享收尾方法），删除不可达死分支。
- **信心水平**：确定
- **发现来源视角**：多路径分叉

---

### [AR-08] `IncrementalCompileExecutor` 单文件变更仍付 O(全 reactor) IO，且用 pom 字符串包含破坏 IB-D3

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/IncrementalCompileExecutor.java:67-72,88-100,504-522,575-593,899-944`
- **证据片段**：
  ```java
  for (IbModule module : model.getModules()) {            // 每次编译加载全仓 343 模块索引
      UnitIndex index = loadIndex(module.getArtifactId()); ...
  for (io.nop.ib.model.IbModule m : model.getModules()) { // 每次编译全仓资源 reconcile
      int[] rc = reconciler.reconcileModule(m); ...
  ```
- **严重程度**：P1
- **现状**：单文件增量编译时，(1) 全量加载全部 reactor 模块的单元索引；(2) 对全仓所有模块执行资源对账；(3) `compileModule` 多轮重复全树 walk 清理孤儿 class 与探测 `generated-sources`；(4) `moduleDeclaresCodegen` 靠 `pom.xml` 小写 substring 匹配，注释中含 `"generated-sources"` 即误判回退 Maven。
- **风险**：单文件快路径延迟随仓库模块数线性退化，且注释触发假阳性 Maven 回退。
- **建议**：索引改为按需惰性加载（仅加载 seeds + 受影响闭包）；资源对账限定为受影响模块及其上游依赖闭包；同轮编译内缓存 `generatedSourceRoots`；codegen 插件判定沉淀进 `EffectivePomParser` / `IbModule`。
- **信心水平**：确定
- **发现来源视角**：全量扫描/重复读盘 / 设计-实现漂移

---

### [AR-09] 编译诊断被覆盖 + 首个失败模块即中断

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/IncrementalCompileExecutor.java:289-297,458`
- **证据片段**：
  ```java
  diagnostics.put(module.getArtifactId(), result.diagnostics());
  ```
- **严重程度**：P2
- **现状**：同一模块先编 main 源再编 test 源（以及后续 ABI 扩散轮）时，`diagnostics.put` 无条件覆盖前一次诊断（含 warnings 与 diagnostics）。
- **风险**：同轮编译 main 的告警或诊断被 test 阶段覆盖丢失。
- **建议**：改为按模块追加合并（`computeIfAbsent(...).addAll(...)`）。
- **信心水平**：确定
- **发现来源视角**：可诊断性 / 协议契约

---

### [AR-10] `ServiceCore` 引擎缓存可能无界增长、执行期输出无流式截断、RUNNING 取消后线程可能继续写 `target/`

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:74-81,228-238,426-443`
- **证据片段**：
  ```java
  protected boolean removeEldestEntry(Map.Entry<Path, IbEngine> eldest) {
      if (size() <= 8) return false;
      return isEvictable(eldest.getKey());   // eldest 不可驱逐 → 返回 false，不尝试其他条目
  }
  ...
  ByteArrayOutputStream buf = new ByteArrayOutputStream();   // 执行期无上限，结束时才截断
  ```
- **严重程度**：P2
- **现状**：(1) `removeEldestEntry` 仅检查 eldest，若 eldest 正忙则跳过驱逐且不淘汰其他空闲条目；(2) stdout/stderr 内存缓冲仅在结束时截断，长 Maven 回退期间无界占堆；(3) `cancel` 后调用 `killAll` + `interrupt`，但构建线程多处使用不可中断等待，可能在 lane 释放后继续写入 `target/`。
- **风险**：长驻多项目服务堆内存持续膨胀，取消后并发写 `target/` 造成产物损坏。
- **建议**：引擎缓存显式遍历淘汰最老空闲条目；使用有界环形/封顶缓冲实现流式截断；取消后等待子进程退出与执行线程收尾再释放 lane。
- **信心水平**：确定
- **发现来源视角**：服务运维/资源治理

---

### [AR-11] `/v1/run wait=true` 占主 handler 池：16 个并发同步请求即可饿死 `/v1/health`

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:47-70`
- **证据片段**：
  ```java
  ExecutorService pool = Executors.newFixedThreadPool(HANDLER_THREADS, ...);
  server.createContext("/v1/run", ex -> safe(ex, err, () -> handleRun(core, ex)));
  ```
- **严重程度**：P2
- **现状**：只有 `/v1/job` 长轮询切到了独立 `longPollPool`，`POST /v1/run`（`wait=true`）仍在 16 线程主池里阻塞等待整个构建完成。
- **风险**：16 个并发 `wait=true` 请求会完全占满主池，导致 `/v1/health`、`/v1/queue`、`/v1/jobs` 与 `DELETE /v1/job/{id}` 取消接口全部无响应。
- **建议**：将 `handleRun` 的阻塞等待（`wait=true`）卸载到独立等待池或使用更大/分流线程池，确保读与取消端点永远不被构建阻塞饿死。
- **信心水平**：确定
- **发现来源视角**：协议与运维体验

---

### [AR-12] Surefire 回退依赖脆弱文本正则（XML 属性顺序 + `-`→`.` 类名反推）

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:1586-1615,1669-1734`
- **证据片段**：
  ```java
  Pattern header = Pattern.compile(
      "tests=\"(\\d+)\" errors=\"(\\d+)\" skipped=\"(\\d+)\" failures=\"(\\d+)\"");
  String cls = name.replaceAll("^TEST-|\\.(txt|xml)$", "").replace('-', '.');
  ```
- **严重程度**：P2
- **现状**：XML 解析依赖固定属性顺序正则；失败类名提取通过文件名替换而非读取 XML 属性。`nop-core` 已在依赖中可直接结构化解析 XML。
- **风险**：Surefire 版本变更属性顺序导致静默 `run=0`，特殊类名或 XML 报告误判破坏 `--rerun-failed`。
- **建议**：使用结构化 XML 解析（JDK StAX/DOM 或 `nop-core` `XNodeParser`）读取 `<testsuite>` 属性与 `<testcase classname=...>`。
- **信心水平**：确定
- **发现来源视角**：平台复用 / 脆弱假设

---

### [AR-13] `JUnitWorkerPool` 单类两次异常即中止整模块 + 共享协议队列行错配风险

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:188-196,474-576`
- **证据片段**：
  ```java
  if (attempt == 1) {
      warnings.add("class " + cls + " failed twice (worker path): " + t);
      firstError.compareAndSet(null, t);     // 一个类两次异常 → 整池 abort、模块 FAILED
  }
  ```
- **严重程度**：P2
- **现状**：单个测试类在 worker 池中连续两次瞬时异常就会触发 `firstError` 中止整个模块的其余测试类；且 worker 协议行无请求序号绑定，异常多输出一行协议将错配到下一测试类；jar/launcher 探测在每次模块运行时重复扫盘。
- **风险**：单类故障连坐整模块测试漏跑；协议错位造成张冠李戴的测试结果。
- **建议**：单类失败仅记录该类失败（或转单类 fresh fork 兜底）而不中止同模块其他类；协议消息带 `seq`/`className` 校验；缓存 launcher jar 探测结果。
- **信心水平**：很可能
- **发现来源视角**：JVM 复用策略 / 性能与鲁棒性

---

### [AR-14] `MAVEN_GATE` 全局串行使 stale 模型并行调度沦为幻觉 + exit 75 三处重复映射

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java:31-32`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:541-542,1421-1422,1469-1470`
- **证据片段**：
  ```java
  private static final Semaphore MAVEN_GATE = new Semaphore(...);
  run.exitCode = code == MavenFallback.EXIT_LOCK_TIMEOUT ? Commands.EXIT_LOCK_TIMEOUT
          : (code == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED);
  ```
- **严重程度**：P3
- **现状**：`MAVEN_GATE` 默认许可为 1，stale 模型多模块回退被拆成 N 次独立 Maven 串行跑而非优先合并批跑；退出码映射在 3 处手工复制且常量名 `EXIT_LOCK_TIMEOUT` 语义已过时。
- **建议**：统一 `TestRun.fromMavenExit(code)` 工厂并在 stale 多模块路径优先复用批量委托；统一超时退出码命名。
- **信心水平**：确定
- **发现来源视角**：负优化 / 协议一致性

---

## 最值得关注的架构与设计完善方向

1. **重造测试缓存指纹数据模型（P0/P1，AR-01/02/03）**：纳入选择集摘要、上游 `contentHash` + 资源哈希 + 缺失索引拒绝，彻底关闭全部三个缓存盲区，同时用 `ga -> module` 索引消除 O(E×M) 与重复计算。
2. **并发与全局状态治理合一（P1，AR-05/06）**：移除全局 `System.setProperty("nop.ib.rerunBatchSize")`，对齐 `JobBudget` 地板与文档不变量，收敛静态全局池/闸。
3. **`TestCommand` 模块化拆分 + 不可变 `TestExecutionConfig`（P1，AR-04/07/12）**：一次读盘加载配置、结构化 XML 解析、收敛 `-pl`/plan 路径记账分叉。
4. **编译执行器 O(reactor) → O(闭包)（P1，AR-08/09）**：惰性索引加载、闭包级资源对账、诊断合并而非覆盖、pom codegen 标记上移模型。
5. **长驻服务稳定性硬化（P2，AR-10/11/13）**：`wait=true` 移出主 handler 池、有界输出缓冲、引擎 LRU 真正驱逐空闲项、取消同步收尾、`JUnitWorkerPool` 协议配对与单类隔离。

## 严重程度分布

| 严重程度 | 数量 | 编号 |
|---|---|---|
| P0 | 1 | AR-01 |
| P1 | 6 | AR-02, AR-03, AR-04, AR-05, AR-06, AR-08 |
| P2 | 6 | AR-07, AR-09, AR-10, AR-11, AR-12, AR-13 |
| P3 | 1 | AR-14 |
