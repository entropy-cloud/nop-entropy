# nop-ib-part2 审查结果

## 范围与覆盖
- 读取的 patch 文件：`parts/nop-tools_nop-ib.part2.patch`（3097 行，分 3 块完整读完）
  - 涉及文件（HEAD）：
    - `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`
    - `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestConfig.java`（新增）
    - `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestReporter.java`（新增）
    - `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/ClasspathMaterializer.java`
    - `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/CodegenFreshness.java`（新增）
    - `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/CodegenRegenerator.java`（新增）
- 未覆盖/跳过：无。配套核对过的调用方：`IncrementalCompileExecutor.java`（codegen 门禁调用点、`clearPendingCompileImpact`）、`Commands.java`（退出码常量）。

## Findings

### [Major] F-nop-ib-part2-01 ANTLR 再生成：顶层语法文件永远匹配不上默认 include，且返回成功并保存指纹（静默假绿）
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/CodegenRegenerator.java:259-292`（`matches`/`globToRegex`/语法选择），调用方 `IncrementalCompileExecutor.java:639-684`
- 证据：
  ```
  // CodegenRegenerator.java
  static boolean matches(String pattern, String rel) {
      var m = java.util.regex.Pattern.compile(globToRegex(pattern)).matcher(rel);
      return m.matches();
  }
  ...
  if (selected.isEmpty())
      continue;
  ...
  return new Result(0, "ok", false);
  // 实测（用 patch 中 globToRegex 逻辑对默认 pattern "**/*.g4" 求值）
  regex = .*\Q/\E[^/]*\Q.\E\Qg\E\Q4\E
  Cobol.g4 -> false ; lexer/CobolLexer.g4 -> true ; a/b/C.g4 -> true
  ```
- 问题：`**/` 被译成 `.*` + 字面 `/`，因此**目录分隔符是必需的**。`src/main/antlr4/Cobol.g4`（mojo 默认 include `**/*.g4` 按 Maven DirectoryScanner 语义是匹配顶层文件的）在这里被跳过 → `selected.isEmpty()` → `continue` → `Result(0,"ok")`。调用方看到 `code == 0` 后调用 `saveFingerprint(...)`，把"输入新鲜"写入指纹，之后不再触发再生成，快路径继续编译**旧的**生成代码——正是该门禁要防的缺陷，且被指纹固化。影响所有把语法放在 antlr4 源根顶层的模块（最常见布局）。仓库内已有 `io.nop.ib.tasks.GlobMatcher`，属重复实现。
- 建议：修复 `globToRegex`（`**/` 应可匹配零层目录，例如 `(?:(?:.*/)?...)`），或直接复用 `tasks.GlobMatcher`；为 `matches` 增加 `**/*.g4` 对顶层文件的回归测试；`selected.isEmpty()` 而 `spec.inputFiles()` 非空时不应返回 0 并保存指纹（应 refuse/fail-closed）。

### [Major] F-nop-ib-part2-02 ANTLR Tool 子进程：超时在排空循环之后才生效，挂起时永不超时，且未登记到 ProcessTracker
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/CodegenRegenerator.java:209-231`
- 证据：
  ```
  Process proc = new ProcessBuilder(args)...redirectErrorStream(true).start();
  try (var is = proc.getInputStream()) {
      int n;
      while ((n = is.read(buf)) != -1) { ... }   // 阻塞直到 EOF
  }
  boolean done;
  try {
      done = proc.waitFor(timeoutMillis, TimeUnit.MILLISECONDS);  // 此时进程通常已退出
  }
  ```
- 问题：`nop.ib.codegen.timeout` 只在 stdout/stderr 被读到 EOF 之后才检查；若 Tool 挂死且不关闭输出，`read` 永久阻塞，`waitFor` 的超时是死代码，整条构建队列被卡住。另外该进程未 `ProcessTracker.register(repoRoot, proc)`，`TestCommand.awaitFuturesCancellable` 的 `ProcessTracker.killAll(repoRoot)` 取消不了它（`MavenFallback` 是登记的）。成功路径也没有 `destroyForcibly()`/等待残留进程退出。
- 建议：参照 `MavenFallback`：排空放到独立泵线程 + `waitFor(timeout)` 先行；`ProcessTracker.register/unregister`；超时用 `killProcessTree`。

### [Minor] F-nop-ib-part2-03 ANTLR 再生成 include 选择：`seen` 在匹配之前加入，多个 include 时后序 pattern 丢失文件
- 位置：`CodegenRegenerator.java:145-153`
- 证据：
  ```
  for (String pattern : exec.includes()) {
      for (Path input : spec.inputFiles()) {
          String relToSource = ...;
          if (!seen.add(relToSource) || !matches(pattern, relToSource))
              continue;
  ```
- 问题：文件对第一个 pattern 不匹配时也被加入 `seen`，对后续 include 永远跳过。`includes=[**/lexer/*.g4, **/*.g4]`（mojo 语义下是并集，且顺序有意义）时 parser 语法不会被选中。
- 建议：`matches` 通过后再 `seen.add`。

### [Minor] F-nop-ib-part2-04 `getElementsByTagName("plugin")` 会命中 pluginManagement，与 Javadoc「pluginManagement alone does not run」矛盾
- 位置：`CodegenFreshness.java:122-129`
- 证据：
  ```
  * {@code null} when the plugin is absent/undeclared in
  * {@code build/plugins} (pluginManagement alone does not run).
  ...
  var plugins = doc.getElementsByTagName("plugin");
  ```
- 问题：模块 pom 仅在 `<pluginManagement>` 声明 antlr4（实际不执行生成）时也会得到非 null Spec，`staleReason` 返回 "no stored codegen fingerprint" 触发再生成/改走 Maven `generate-sources`，行为与文档相反，并可能对不应生成代码的模块写指纹。
- 建议：仅遍历 `build/plugins/plugin`（直接子节点），补充对应测试。

### [Minor] F-nop-ib-part2-05 `clearPendingCompileImpact` 在测试命令成功路径抛 `NopIbException`
- 位置：`TestCommand.java`（patch 行 504-506，`if (run.exitCode == EXIT_OK) clearPendingCompileImpact(...)`），实现 `IncrementalCompileExecutor.java:1544-1550`
- 证据：
  ```
  public static void clearPendingCompileImpact(Path repoRoot) {
      try { Files.deleteIfExists(...); }
      catch (IOException e) { throw new NopIbException("cannot clear pending compile impact ...", e); }
  ```
- 问题：Maven 全量测试已成功，仅因删除标记文件失败（权限/占用）就让 `test()` 以异常收场，调用方拿不到 `EXIT_OK`；且无论是否 `pendingRecovery`（`wholeReactorFallback` 由空模块触发时）都执行清除。
- 建议：改为 best-effort 记 warning，并以 `pendingRecovery` 为条件。

### [Minor] F-nop-ib-part2-06 外部 jar 兜底路径在 `commonRepo()==null` 时 `Path.of(null)` NPE
- 位置：`ClasspathMaterializer.java:248-257`
- 证据：
  ```
  return localRepo == null || localRepo.isBlank()
          ? Path.of(commonRepo(), rel)
          : Path.of(localRepo, rel);
  ```
- 问题：`resolveExternalJar` 已改为返回 null 表示未解析，`externalJar` 却把"两个仓库都没有"的解析结果变成基于不存在的文件的路径（甚至不存在的 jar），后续进入 `missing` 的信息失真；`commonRepo()` 当前实现非 null，但签名允许 null，易退化。
- 建议：`externalJar` 直接返回 `resolveExternalJar` 的结果。

### [Minor] F-nop-ib-part2-07 退出码聚合：存在失败时 `EXIT_MAVEN_TIMEOUT` 覆盖 FAILED
- 位置：`TestCommand.java`（patch 行 377-378、619-620）
- 证据：
  ```
  if (runByModule.values().stream().anyMatch(r -> r.exitCode == Commands.EXIT_MAVEN_TIMEOUT))
      return Commands.EXIT_MAVEN_TIMEOUT;
  return failures == 0 ? Commands.EXIT_OK : Commands.EXIT_FAILED;
  ```
- 问题：同一次 sweep 里既有真实测试失败又有超时，整体只返回超时码，调用方可能按"超时可重试"处理而忽略真实失败（输出里仍有失败行，但机器判定以 `exit` 为准）。
- 建议：有非超时失败时优先 `EXIT_FAILED`，或增加 `timeout=true` 字段而非替换退出码。

### [Minor] F-nop-ib-part2-08 `TestReporter.report` 修改传入的 `TestRun`（向 `run.warnings` 追加）
- 位置：`TestReporter.java:72-78`
- 证据：
  ```
  if (countsUnknown) {
      failed = -1;
      run.warnings.add("test counts unknown: ...");
  ```
- 问题：报告函数有副作用；同一 `TestRun` 若被 `report` 两次（`preBatched` 结果在 `-pl` 与 plan 两处流转，后续复用风险高），warning 重复累积，并随 `run` 进入 run log。
- 建议：把该 warning 放入本地副本的 `m.put("warnings", ...)`，不改 `run`。

### [Minor] F-nop-ib-part2-09 `intraClosure` 用 `List.contains` 去重，O(n²)；Javadoc 悬空
- 位置：`ClasspathMaterializer.java`（patch 行 2231-2293）
- 证据：
  ```
  if (visited.add(dep.getArtifactId()))
      queue.add(dep);
  if (!out.contains(dep))
      out.add(dep);
  ```
- 问题：`out.contains` 线性扫描（模块数大时为平方）；且 `intraClosure` 的 Javadoc 后面紧跟另一段 `/** ... */`，实际附着在 `declaresTestsArtifact` 上，`intraClosure` 无文档。
- 建议：直接 `out.add(dep)`（visited 已去重）；修正注释位置。

### [Minor] F-nop-ib-part2-10 测试缺口
- 位置：`nop-tools/nop-ib/src/test/java/io/nop/ib/compile/`（仅 `TestCodegenFreshness.java`）
- 证据：`grep -rn "matches(\|regenerate(" src/test` 无 `CodegenRegenerator` 命中。
- 问题：新增子进程执行器（超时、glob、include 顺序、类路径组装）没有单测，F-01/F-03 这类纯函数缺陷本可被测试捕获。
- 建议：补 `globToRegex`/`matches`/选择逻辑的表驱动测试，以及用假 `java` 进程验证超时。

### [Nit] F-nop-ib-part2-11 文档与实现/常量不一致
- `TestCommand.java`（patch 行 14-29）：注释写 `max(2, permits/activeJobs)`，代码为 `Math.max(1, budgetOverride)`。
- `TestReporter.java:131`：`EXIT_MAVEN_TIMEOUT` 时输出键仍为 `lockTimeout`（旧名，已 deprecated）。
- `CodegenRegenerator` 类注释称"one Tool invocation per plugin execution（lexer 与 parser 同一 run 内解析 tokenVocab）"，实现按包分组、每包一次调用。
- `CodegenFreshness.appendConfig` 的 `default -> {}` 分支不可达。

### [Nit] F-nop-ib-part2-12 风格
- `CodegenFreshness.java:3-5`：`org.w3c.dom.*` 排在 `javax.xml.*` 之前，不符合 io.nop → jakarta/javax → 第三方 → java 分组。
- `TestCommand.java` 大量内联全限定名（`java.util.concurrent.Semaphore`、`io.nop.ib.runtime.ProgressRegistry` 等）而非 import；`} else try {` 写法。
- 注释含中文片段（"找不到符号"、"程序包不存在"、"loop实录见"）。

## 已核对无问题项
- 无 `_` 前缀生成文件被触及；无 `@Inject private`、Spring 专有注解或 IoC 配置变更。
- 无裸 `RuntimeException`；异常均为 `NopIbException`/`IOException`，用户可见消息为英文。
- `workerBudgetOverride` 全局静态已改为按 job 传参，消除了服务并发 job 互相覆盖的问题；`compileFn`/`moduleRunFn` 为测试缝，默认值 `final`。
- 并发：`Semaphore(fair)`、`ConcurrentHashMap` 结果表、`synchronizedList` 收集未运行模块、`AtomicBoolean` 取消/早停；`awaitFuturesCancellable` 在中断时 `cancel(true)`、`killAll`、有界 drain 并恢复中断标志；`want` 许可在 `finally` 释放（早退路径不获取也不释放，一致）。
- `runMavenModuleTest`/`runSurefire`/整反应堆回退均已改用 `BoundedTailBuffer`（IB-FIX-2/8），无界 `StringBuilder` 已消除；Maven 回退超时码经 `SurefireBridge.exitCodeFromMaven` 透传，超时时抑制部分计数。
- `pendingRecovery` 门禁：`--no-compile` 不可绕过、预编译后标记仍在即失败、恢复期禁用缓存（`pendingRecovery ? null : cache`）并清空窄选择；`fillPreBatched` 在 `pendingRecovery && requiresMavenFallback` 时不填充，避免短路上报 OK 而不清除标记。
- fail-fast：未运行模块显式列入 `unrunModules`/`partial:true` 汇总，未被当作成功或崩溃；partial 结果退出码为 FAILED，且不写入绿色缓存。
- 缓存键改为 `cacheKey(module, classes)`，选类运行与全量运行不再共享条目；索引恢复后重算指纹。
- XML 解析：`disallow-doctype-decl` + 禁用外部 DTD/Schema（无 XXE）；配置类型错误给出显式 warning 而非静默回退。
- 命令行：antlr Tool 以 `List<String>` 传给 `ProcessBuilder`，无 shell 解释；类路径分隔符改为 `File.pathSeparator`；`snapshotTestClassHashes` 按 repo root 解析（服务 cwd 非项目根的问题已修）。
- 假绿防护：`TestReporter` 在失败且无可解析计数时输出 `failed=-1/countsUnknown`；`mergeExit2Retry` 要求 `exit==0 && failures==0 && tests>0`。

## 统计
- Blocker: 0, Major: 2, Minor: 8, Nit: 2
