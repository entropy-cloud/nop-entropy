# nop-ib-part4 审查结果

## 范围与覆盖
- 读取的 patch 文件：`_tmp/review-2026-12-20/parts/nop-tools_nop-ib.part4.patch`（4762 行，分 4 块完整读完）
- 涉及文件：JUnitForkExecutor、JUnitWorkerPool、SurefireClassFilter、EffectivePomParser、IbModel、IbModule、ModelRefresher、ModelStore、ChildProc、IbRuntimeConstants、IbTimeouts、ProcessTracker、ProgressRegistry、ChangeClassifier、PlanResult、ScopePlanner、BuildJob、JobBudget、JobLog、JobRegistry、ProjectQueue、QueueFullException、RunTelemetry
- 未覆盖/跳过：无。`XNodeParser` 对外部实体的加固情况未能定位到实现（见「已核对」末条，待确认）

## Findings

### [Major] F-nop-ib-part4-01 `ChildProc.redirectEmptyInput` 先删文件再重定向到该路径，调用即失败
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/ChildProc.java:41-46`
- 证据：
  ```java
  Path empty = Files.createTempFile("nop-ib-empty-stdin", ".tmp");
  Files.delete(empty); // 只想借路径形态；/dev/null 语义由空文件承载
  pb.redirectInput(empty.toFile());
  ```
- 问题：`ProcessBuilder.Redirect.from(File)` 在 `start()` 时由父进程打开该文件；文件已被删除，Unix 上 `pb.start()` 抛 `IOException: No such file or directory`（Windows 上也不会自动创建，FROM 模式要求文件存在）。「借路径形态」的注释是错误假设。目前全仓无调用方（grep 仅见定义），是带缺陷的死代码，一旦有人采用即直接破坏子进程启动。
- 建议：删除该方法；或改为 `pb.redirectInput(File.createTempFile(...).toFile())` 不删文件，或直接用 `Redirect.from(new File("/dev/null"))`/`pb.redirectInput(InputStream.nullInputStream())`。

### [Major] F-nop-ib-part4-02 ModelRefresher 新增 `mvn package` 步骤，但类契约仍声明「只读、无需构建锁」
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelRefresher.java:22-28`（javadoc）与 `:121-129`（package 步骤）
- 证据：
  ```java
   * {@code nop.ib.maven} > project mvnw > PATH mvn (no mvnq). Read-only
   * with respect to build products — no build lock required.
  ...
  runMaven("package", "-DskipTests", "-Dmaven.test.skip=true",
          "-Denforcer.skip=true", "-Dmaven.javadoc.skip=true", "-DfailAtEnd=true");
  ```
- 问题：refresh 现在会执行全 reactor `package`（写 `target/classes`、jar、codegen 产物），与同注释「Read-only / no build lock required」直接矛盾。经服务 `/v1/run cmd=model` 时走项目 lane 串行尚可，但 `Commands.model()` 的 CLI 直调路径（`Commands.java:56`）没有任何锁；若有人依据这条注释认为 refresh 可与编译并发，会出现编译读取 `target/` 时被 package 重写的竞态。该注释是并发安全契约，属于文档与代码矛盾。
- 建议：更新 javadoc（删除「Read-only / no build lock required」，改为「refresh 会执行 package，必须经项目 lane 串行」），并确认 CLI 直调路径在 AGENTS.md「禁止 CLI 直用」之外没有其它入口。

### [Minor] F-nop-ib-part4-03 `DEFAULT_BATCH_TIMEOUT` 静态缓存与 `IbTimeouts` 的「每次调用重读」契约矛盾
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java:38,41`
- 证据：
  ```java
  public static final Duration DEFAULT_BATCH_TIMEOUT = io.nop.ib.runtime.IbTimeouts.forkTimeout();
  private Duration timeout = DEFAULT_BATCH_TIMEOUT;
  ```
- 问题：`IbTimeouts` javadoc 明确「no static final caching so tests can override properties within one JVM」，但这里在类加载时固化一次，之后修改 `nop.ib.forkTimeoutSeconds` 对 `timeout` 字段无效（`timeout(batchTimeout)` 未被调用时）。
- 建议：字段初始化改为 `IbTimeouts.forkTimeout()`（去掉 static final 常量或标注已弃用）。

### [Minor] F-nop-ib-part4-04 argfile 反斜杠转义规则与 JDK 启动器解析是否一致待确认（影响 Windows classpath）
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java:226-238`、`quoteArgFileToken`
- 证据：
  ```java
  return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  ...
  new ProcessBuilder(List.of(cmd.get(0), "@" + argFile.toAbsolutePath()));
  ```
- 问题：Windows 下 `-cp` 条目含 `\` 且被引号包裹；若 JDK 启动器的 argfile 解析在引号内不把 `\\` 还原为 `\`，classpath 将全部失效。本机为 macOS 无法实测。另 `-D` 值若含换行会破坏 argfile 行结构（surefire systemPropertyVariables 来自 pom，风险低）。
- 建议：在 Windows 上补一个含空格与反斜杠路径的单测；或对含 `\` 的平台直接回退为不用 argfile。

### [Minor] F-nop-ib-part4-05 fork stdout 临时文件与 fork-logs 无大小上限
- 位置：`JUnitForkExecutor.java:279-280`（outFile）、`dumpForkLog`（HEAD ~:430-460）
- 证据：
  ```java
  outFile = Files.createTempFile("nop-ib-forkout-", ".log");
  ...
  Files.copy(stdoutFile, os);   // dumpForkLog 全量复制到 _tmp/nop-ib/fork-logs
  ```
- 问题：改为落盘解决了 OOM，但注释自述「可达上百 MB」，且失败即整份复制到 `<repo>/_tmp/nop-ib/fork-logs/`，javadoc 自认「no automatic retention/cleanup」；多次失败会持续占用磁盘。
- 建议：dump 时限制复制大小（如头 N MB + 尾 N MB），并为 fork-logs 增加按数量/时间的清理。

### [Minor] F-nop-ib-part4-06 `ProcessTracker.LIVE` 的每个 root 的 Set 永不回收
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/ProcessTracker.java:23-43`
- 证据：
  ```java
  private static final Map<Path, Set<Process>> LIVE = new ConcurrentHashMap<>();
  ...
  public static void unregister(Path root, Process process) { set.remove(process); }
  ```
- 问题：`unregister` 只移除进程，空 Set 留在 static map 中；多项目共享的常驻服务按 root 累积（每个 entry 很小，但无界且无清理入口）。
- 建议：`unregister` 后若 set 为空则 `LIVE.remove(root, set)`。

### [Minor] F-nop-ib-part4-07 `IbTimeouts` 对非正数值无校验（仅 jobStall 有）
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/IbTimeouts.java`
- 证据：
  ```java
  public static Duration mavenDelegationTimeout() {
      return Duration.ofMinutes(Long.getLong("nop.ib.maven.timeout", 10));
  }
  ```
- 问题：`forkTimeout/mavenDelegationTimeout/taskTimeout/refreshMavenTimeout/mavenBatchTimeout` 传 0 或负数时得到非正 Duration，`process.waitFor(<=0)` 立即超时，用户会看到「maven invocation timed out」而非配置错误。
- 建议：统一 `v > 0 ? v : default`，或对非法值抛 `NopIbException`。

### [Minor] F-nop-ib-part4-08 `RunTelemetry` 的线程/进程安全假设不成立，`summary()` 全量加载
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/RunTelemetry.java:86`（`synchronized append`）、`:130`、`:157`；调用方 `ServiceCore.java:530,898`、`RunTelemetryBridge.java:70`
- 证据：
  ```java
  public synchronized Path append(Map<String, Object> record) { ... needsLeadingNewline = raf.read() != '\n'; ...
  public synchronized Map<String, Object> summary() { List<...> records = tail(Integer.MAX_VALUE);
  ```
- 问题：每次调用都 `new RunTelemetry(repoRoot)`（见 ServiceCore 两处），实例锁无法在并发 job 与 CLI 进程间互斥；「检查末字节是否换行再追加」是跨进程非原子的读-写，torn-write 防护可能失效（影响仅遥测）。`summary()` 一次读入最多 8×2MB 文件。
- 建议：按 repoRoot 缓存实例（或在 ServiceCore 持有单例）；跨进程用文件锁或接受 best-effort 并注明。

### [Minor] F-nop-ib-part4-09 `QueueFullException` 继承 `IllegalStateException`，未复用模块异常类
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/QueueFullException.java:16`
- 证据：
  ```java
  public class QueueFullException extends IllegalStateException {
  ```
- 问题：AGENTS.md 要求模块内部使用模块级异常类（nop-ib 已有 `NopIbException`）；独立继承 `IllegalStateException` 使 `catch (NopIbException)` 的通用处理路径漏掉它（HTTP 层须特判）。
- 建议：改为 `extends NopIbException`（保留 depth/limit 字段）。

### [Minor] F-nop-ib-part4-10 `ScopePlanner.taskOwnersCovering` 多层嵌套扫描且每次新建 TaskRunner
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/scope/ScopePlanner.java:64-109`
- 证据：
  ```java
  io.nop.ib.tasks.TaskRunner runnerHelper = new io.nop.ib.tasks.TaskRunner(model, repoRoot());
  for (IbModule owner : model.getModules()) { ... for (String changed : modelPaths) { for (String glob : t.inputs) {
  ```
- 问题：每个触发 fallback 判断的模块都会全量遍历所有模块 × 任务 × 变更路径 × glob（461 模块 reactor 下 O(M·P·G)），且对每个 owner 重复调用 `taskLoader.apply`。
- 建议：先按 before-compile 任务持有者过滤模块，并缓存 `walkBase` 结果。

### [Nit] F-nop-ib-part4-11 `PlanResult.setFallbackReason(null)` 在已有原因时 NPE
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/scope/PlanResult.java:97`
- 证据：
  ```java
  } else if (!this.fallbackReason.contains(fallbackReason)) {
  ```
- 问题：`contains(null)` 抛 NPE。当前 13 处调用均传非 null 常量/拼接串，无实际触发。
- 建议：入参为 null/blank 时直接 return。

### [Nit] F-nop-ib-part4-12 注释/命名/格式问题
- `ModelStore.java:48-54`：`catch (RuntimeException e)` 会把 `IbModel.fromMap` 抛出的 `NopIbException`（formatVersion 不匹配）再次包装，消息变成「model.json is corrupt or unreadable (NopIbException: …)」，丢失原异常类型语义。
- `BuildJob.java` `summary()`：`m.put("queueWaitMs", finishedAt - queuedAt)` 实为 submit→terminal 总时长，键名误导（`terminalSummary` 同样）。
- `JobRegistry.java`：`prune()` 上方残留两段重叠 javadoc（「Forget terminal jobs…」已失效）。
- `RunTelemetry.java` javadoc 写「Package-private」但类是 `public final`。
- `JUnitForkExecutor.java:578-605`：`tokenizeArgLine` 的 javadoc 顶格、`resolveArgLineToken` 缩进 8 空格；`IbTimeouts` 等已引入类却大量内联全限定名（`java.nio.file.Files`、`java.util.List`）。
- `EffectivePomParser.java` 导入 `java.util.Map` 排在 `java.util.Set` 之前（字母序颠倒）。
- JFR 参数 `"filename=" + jfrDir` 未引号/未过滤逗号，路径含逗号会破坏 `-XX:StartFlightRecording` 解析（`JUnitForkExecutor.java:146`、`JUnitWorkerPool.java:634`）。

## 已核对无问题项
- 子进程：JUnit fork / worker / Maven 均双流持续排空（stdout 落盘或流式解析、stderr 有界 BoundedTailBuffer），超时与中断路径走 `killProcessTree`，finally 中 `unregister` 并清理 resultFile/outFile/argFile；通道型 fork 的 stdin 在 finally 兜底关闭。
- 命令行：所有 ProcessBuilder 均为参数数组，无 shell 拼接；`nop.ib.maven`/PATH 查找结果直接作为 argv[0]；测试类名经 argfile 引号处理。
- 并发：`JUnitWorkerPool.results` 写入全部在 `synchronized (lock)` 内（已核对 HEAD:192-205,241）；`warnings/unrunClasses/created` 为同步容器；`cmdPrefix`/`rerunExecutor` 已加 volatile+synchronized；`ProjectQueue` lane 回收与提交同在 `lanes.compute` 内，竞态分析无 RejectedExecution 路径；`JobLog.line` 同步且有磁盘上限。
- 资源：`hasXgenTemplates` 改为 walkFileTree + SKIP_SUBTREE；`logTail` 反向分块读；`dependency:list` 流式解析不再整体缓冲。
- 错误处理：新增异常均为 `NopIbException` 或带英文消息的模块类，无裸 `RuntimeException`；无中文错误消息（中文仅出现在注释）。
- 硬性约定：diff 未触及任何 `_` 前缀文件或 `_gen/`（`git diff --stat` 过滤为空）；nop-ib 无 NopIoC 注入代码，无 `@Inject private`/Spring 专有模式；无 `_` 前缀生成文件手改。
- 路径归一：`moduleForPath`/`classifyAll`/`rel()`/`slashPath` 统一 `\`→`/`，空 basedir（单模块仓库）仅在没有 `<projects>` 包裹时保留。
- 测试：区间内 `nop-tools/nop-ib/src/test` 有 92 个文件变更；但 `redirectEmptyInput`、`quoteArgFileToken`、`reapIdleLanes`、`tokenizeArgLine` 无直接单测（grep 为空）。
- 待确认：`EffectivePomParser` 改用 `XNodeParser.parseFromResource(FileResource)`，其底层 XML 解析器是否禁用外部实体未能定位到实现（`nop-kernel/nop-core/.../XNodeParser.java` 中未 grep 到相关设置）；输入是 Maven 本地生成的 effective-pom，风险低。

## 统计
- Blocker: 0, Major: 2, Minor: 8, Nit: 2
