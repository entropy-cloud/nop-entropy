# 核心领域维度：增量构建引擎算法与构建正确性（第 1 轮初审）

> 审计模块：`nop-tools/nop-ib`
> 审计日期：2026-12-02
> 覆盖范围：`model/`、`scope/`、`engine/`、`index/`、`compile/`、`javac/`、`tasks/`、`cli/CompileCommand`、`cli/TestCacheStore`、`cli/CleanCommand`

---

### [CORE-01] 依赖模块无索引时测试缓存指纹不置 null，违反设计声明的 fail-safe 契约（假绿通道）

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java:169-186`
- **证据片段**：
  ```java
  for (String depId : reachedModules(model, module.getArtifactId())) {
      ...
      UnitIndex depIndex = engine.index(depId);
      if (depIndex == null)
          continue; // dep without index: its products are external jars already in externalArtifacts
      Map<String, String> digests = new TreeMap<>();
      for (var info : depIndex.getClasses().values()) {
          if (info.getAbiDigest() == null)
              return null;
  ```
- **严重程度**：P1
- **现状**：传递依赖模块没有单元索引时，该依赖对指纹的贡献被直接跳过，指纹照常计算并命中缓存；直接违反设计 05 §八 “任一成分缺失（含依赖模块无索引）→ 指纹 null → 不命中” 的 fail-safe 契约（且与现存红测试 `TestTestCacheStore.missingReactorDependencyIndexPreventsCacheHit` 精确对应）。
- **风险**：上游模块 A 经外部 `mvn compile` 修改字节码且缺失单元索引时，下游 B 在跳过预编译或直跑缓存路径下会返回 `cached:true` 假绿。
- **建议**：对 reactor 内传递依赖，`depIndex == null` 时一律返回 `null`（fail-safe）；同时纳入上游 `contentHash` 与上游资源目录内容哈希（结合 `AR-02`）。
- **信心水平**：确定
- **误报排除**：`test`/`check` 在 `--no-compile` 或 `changed` 为空时可跳过预编译，预编译兜底不闭合；这是代码直接违反设计声明的未声明缺陷。
- **复核状态**：待复核

---

### [CORE-02] 孤儿 class 清扫会删除“未被解析器识别的源根”（build-helper `add-source` 等）产出的类

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/IncrementalCompileExecutor.java:899-964`、`nop-tools/nop-ib/src/main/java/io/nop/ib/model/EffectivePomParser.java:96-114`
- **证据片段**：
  ```java
  String topLevel = binary.contains("$")
          ? binary.substring(0, binary.indexOf('$')) : binary;
  if (sourcePresent(sourceRoots, topLevel))
      continue;
  try {
      if (Files.deleteIfExists(classFile))
          outcome.addDeleted(classFile.toString());
  ```
- **严重程度**：P1
- **现状**：孤儿 class 清扫以“顶层源文件必须存在于已声明源根（`sourceDir`/`testSourceDir`/`target/generated-sources`）”为删除判据，但 `EffectivePomParser` 未采集 `build-helper-maven-plugin` 等追加的额外源根。
- **风险**：带额外源根（如 `src/main/generated`）的模块在任意一次快路径编译中，已由 Maven 编译出的 `.class` 会被误判孤儿删除且不会被 javac 补回，导致下游运行时 `NoClassDefFoundError`。
- **建议**：(1) `EffectivePomParser` 采集 `build-helper-maven-plugin` 的 `add-source`/`add-test-source` 额外源根并入 `IbModule`；(2) 若模块存在无法识别的额外源根声明则保守跳过孤儿删除。
- **信心水平**：很可能
- **误报排除**：`target/generated-sources` 已覆盖，问题精确针对非标准追加源根（`build-helper` 等）。
- **复核状态**：待复核

---

### [CORE-03] 任务声明 `exec` “逐字段合并” 实际不可用，与设计 08 冲突

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskConfigLoader.java:108-128`、`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskConfig.java:67-81`
- **证据片段**：
  ```java
  String type = str(file, raw, "type", true);
  ...
  String mainClass = str(file, raw, "mainClass", true);
  ```
- **严重程度**：P2
- **现状**：设计 08 声明模块级覆盖支持 `exec` 逐字段合并（模块级只写需覆盖字段），`TaskConfig.merge` 也实现了 null-tolerant 合并；但 `TaskConfigLoader.parseExec` 对单文件解析时强制要求 `type` 和 `mainClass` 非空，使部分覆盖直接 exit 3 失败。
- **风险**：合法模块级覆盖（如仅改 `classpathScope`/`arguments`）被误拒，`TaskConfig.merge` 的逐字段合并分支成为死代码。
- **建议**：模块级覆盖解析允许部分 `exec`（`type`/`mainClass` 可空），统一在 merge 后执行完整性校验。
- **信心水平**：确定
- **误报排除**：确属契约与实现直接矛盾。
- **复核状态**：待复核

---

### [CORE-04] 任务指纹不含 `exec` 定义与生成器 classpath 内容——配置或生成器变更被静默跳过

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskFingerprint.java:59-61`、`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java:66-75`
- **证据片段**：
  ```java
  public boolean matches(String nowInputsHash, List<String> nowOutputsPresent) {
      return inputsHash.equals(nowInputsHash) && outputsPresent.equals(nowOutputsPresent);
  }
  ```
- **严重程度**：P2
- **现状**：任务指纹仅覆盖 `inputsHash` 与 `outputsPresent`，未包含 `exec` 定义（`mainClass`/`arguments`/`classpathScope`/`script`）与生成器本身（classpath 依赖目录/jar）的变化。
- **风险**：修改 `nop-ib.tasks.json` 参数或修复生成器代码 bug 后，任务仍因 inputs/outputs 集合未变而永久 `skipped`，产出停留在旧版本。
- **建议**：在 `inputsHash`（或新增字段）中纳入规范化 `exec` 定义哈希及任务 classpath 摘要（reactor 目录索引/产物指纹 + 外部 jar mtime+size）。
- **信心水平**：确定
- **误报排除**：虽设计 08 初版仅写 inputs+outputs，但这是设计上可低成本彻底闭合的失效盲区。
- **复核状态**：待复核

---

### [CORE-05] `SourceSnapshot`：空 `basedir`（repo 根单模块工程）的源文件删除永不上报

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/engine/SourceSnapshot.java:137-150`
- **证据片段**：
  ```java
  for (String moduleId : moduleIds) {
      IbModule module = model.module(moduleId);
      if (module != null && !module.getBasedir().isEmpty()
              && known.startsWith(module.getBasedir() + "/")
              && known.endsWith(".java")) {
          deleted.add(known);
  ```
- **严重程度**：P2
- **现状**：删除检测要求 `!module.getBasedir().isEmpty()`，导致单模块根工程（`basedir=""`）中删除 `.java` 文件永不进入 `deletedFiles()`。
- **风险**：单模块项目删源后 I4 索引清扫信号丢失、`scopeExpanded` 统计失真。
- **建议**：改为 `module != null && (module.getBasedir().isEmpty() || known.startsWith(module.getBasedir() + "/")) && known.endsWith(".java")`。
- **信心水平**：确定
- **误报排除**：单模块工程是文档明文声明的一等支持形态。
- **复核状态**：待复核

---

### [CORE-06] `SourceSnapshot` 只扫 main/test Java 源根：资源变更对裸 `ib check` 与 `-pl` 路径不可见

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/engine/SourceSnapshot.java:113-133`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java:150-213`
- **证据片段**：
  ```java
  List<String> roots = new java.util.ArrayList<>();
  if (module.getSourceDir() != null)
      roots.add(module.getSourceDir());
  if (module.getTestSourceDir() != null)
      roots.add(module.getTestSourceDir());
  ```
- **严重程度**：P2
- **现状**：`SourceSnapshot` 仅扫描 `sourceDir`/`testSourceDir` 下的 `.java` 文件；修改 `src/main/resources/**`、`src/test/resources/**` 等资源文件后执行裸 `ib check` 或 `-pl`，变更不进入 `changed`，导致不触发 `ResourceSync` 与测试加宽。
- **风险**：修改配置/beans.xml/测试资源后裸跑 `ib check` 直接报绿（跑在旧资源上），而 `mvn test` 失败。
- **建议**：在 `SourceSnapshot` 中扩展扫描 `resourceDirs`/`testResourceDirs`（或合并模块资源对账变更集回传给 `ScopePlanner`），并使 `-pl` 分支触发受影响模块的资源同步。
- **信心水平**：确定
- **误报排除**：此为变更检测入口的资源盲区（不依赖缓存命中即触发）。
- **复核状态**：待复核

---

### [CORE-07] `abiDigest` 不含泛型 `Signature` 与 `PermittedSubclasses`

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/index/UnitIndexer.java:131-197,219-222`
- **证据片段**：
  ```java
  public void visit(int version, int access, String name, String signature,
                    String superName, String[] interfaces) {
      ...
      abiLines.add("C:" + Integer.toHexString(access) + ":" + name + ":" + superName
              + ":" + String.join(",", interfaces != null ? interfaces : new String[0]));
  ```
- **严重程度**：P2
- **现状**：`visit`/`visitField`/`visitMethod` 忽略了泛型 `signature` 参数，`visitPermittedSubclass` 也未写入 `abiLines`。
- **风险**：上游方法/类泛型参数变更（如 `List<T>` 改 `List<? extends T>`）或 `sealed` `permits` 列表变更，不会触发下游源码重编，导致下游编译错误延迟到全量 `mvn` 才暴露。
- **建议**：将非空泛型 `signature` 纳入 `C:`/`F:`/`M:` ABI 行，将 `permittedSubclass` 纳入 `P:` ABI 行。
- **信心水平**：确定
- **误报排除**：设计 05 §6.2 未排除泛型签名与 sealed，增加维度只导致一次性重编，方向严格安全。
- **复核状态**：待复核

---

### [CORE-08] `<compilerArguments>`（map 形态）token 永不采集，绕过白名单回退

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/model/EffectivePomParser.java:277-297`
- **证据片段**：
  ```java
  for (String tag : new String[]{"compilerArgs", "compilerArguments"}) {
      XNode args = child(cfg, tag);
      if (args == null) continue;
      for (XNode arg : children(args, "arg")) { ... }
      for (XNode arg : children(args, "compilerArg")) { ... }
  }
  ```
- **严重程度**：P2
- **现状**：Maven `<compilerArguments>` 为 map 形态（子元素标签名即参数名，而非 `<arg>`），循环永远采空，白名单外参数静默走快路径。
- **风险**：违反“白名单外 compilerArgs 强制回退 Maven”的 fail-safe 裁定。
- **建议**：若 `<compilerArguments>` 存在任意子元素，直接将其标签名记入 `compilerArgs`（或标记 `unsupportedCompilerArgs`）触发显式回退。
- **信心水平**：确定
- **误报排除**：`<compilerArgs>` 的 `<arg>` 形态正常，本条专指 `<compilerArguments>` map 形态。
- **复核状态**：待复核

---

### [CORE-09] Surefire per-execution 配置不采集；compiler 多 execution 时 `getCompileRelease` 可能错配

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/model/EffectivePomParser.java:210-217,358-361`、`nop-tools/nop-ib/src/main/java/io/nop/ib/model/IbModule.java:449-456`
- **证据片段**：
  ```java
  private void parseSurefire(XNode plugin, IbModule mod) {
      XNode cfg = child(plugin, "configuration");
      if (cfg == null) return;
      mod.setSurefireArgLine(text(child(cfg, "argLine")));
  ```
- **严重程度**：P2
- **现状**：(1) surefire 的 `<executions><execution><configuration>` 未检查，多 execution 的 includes/excludes/groups 被静默忽略；(2) `getCompileRelease()` 返回第一个非空 execution 的 release，不区分 `default-compile` 与自定义/testCompile execution。
- **风险**：多 execution 模块测试集合与 Maven 不一致，或主源编译用错 `--release`。
- **建议**：(1) 若 surefire 存在非默认或带独立 configuration 的 execution，置 `surefireUnsupportedReason` 显式回退真 surefire；(2) `getCompileRelease()` 优先匹配 `default-compile`/plugin-level 配置。
- **信心水平**：很可能
- **误报排除**：属于配置采集缺失导致的静默偏差，fail-closed 回退成本极低。
- **复核状态**：待复核

---

### [CORE-10] Plan 级 Maven 回退成功后不刷新单元索引

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java:237-288`
- **证据片段**：
  ```java
  if (snapshotRef != null && code == 0)
      snapshotRef.save();          // 快照落盘了；unit index 没有
  ```
- **严重程度**：P2
- **现状**：plan 级 Maven 回退（pom 变更、模型过期、任务失败等）成功后未刷新委托模块的单元索引，而 executor 内部回退会调用 `refreshIndexAfterMaven`。
- **风险**：后续选测、缓存指纹消费回退前的旧单元索引，可能漏派发新增测试类或错误命中旧缓存。
- **建议**：plan 级回退成功后对 `delegateModules`（或受影响模块）刷新单元索引（或在全仓回退时失效受影响模块索引）。
- **信心水平**：很可能
- **误报排除**：与 executor 内部回退行为直接对照确认缺口。
- **复核状态**：待复核

---

### [CORE-11] `ResourceSync` 未识别 Maven `<filtering>true</filtering>` 及 includes/excludes

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/ResourceSync.java:47-73`、`nop-tools/nop-ib/src/main/java/io/nop/ib/model/EffectivePomParser.java:452-456`
- **证据片段**：
  ```java
  if (Files.isRegularFile(source)) {
      Files.createDirectories(target.getParent());
      Files.copy(source, target, StandardCopyOption.REPLACE_EXISTING);
      copied.add(rel);
  ```
- **严重程度**：P2
- **现状**：忽略 resource 的 `<filtering>`/`<includes>`/`<excludes>`/`<targetPath>`，直接原样复制，与“byte 级对拍零差异”声明冲突。
- **风险**：开启 filtering 的资源被原样拷贝带入未替换的 `${...}` 占位符，运行时行为与 Maven 分歧。
- **建议**：在 `EffectivePomParser` 采集 resource 的 filtering 标记，对 `filtering=true` 的模块标记回退 reason（委托 Maven 处理资源过滤）。
- **信心水平**：确定
- **误报排除**：虽 javadoc 写 "raw copy"，但缺少 fail-safe 回退守卫。
- **复核状态**：待复核

---

### [CORE-12] `TaskRunner` classpath 硬编码 `:` 分隔符（与 SEC-05 同源）

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java:87-89`
- **严重程度**：P3（归入 `SEC-05` 统一修复，改用 `File.pathSeparator`）。

### [CORE-13] `GitChanges` 未加 `-c core.quotePath=false -z`，非 ASCII/含引号路径被 C 转义失配

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/engine/GitChanges.java:47-52`
- **证据片段**：`runGit` 仅 `diff --name-only` + `readLine().trim()`，未禁用 `core.quotePath`。
- **严重程度**：P3
- **建议**：加 `-c core.quotePath=false` 与 `-z` 按 `\0` 切分。
- **信心水平**：确定
- **误报排除**：虽 `GitChanges` 已降级为辅助面，但修复成本极低且消除中文路径假阳性回退。
- **复核状态**：待复核

### [CORE-14] `ModelStore.stalenessReason` 拿服务 JVM 版本比对 Maven JDK 版本，双 JDK 环境永久假过期

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelStore.java:79-85`
- **证据片段**：`if (nowJdk != null && !nowJdk.equals(modelJdkVersion)) return "jdk changed since refresh...";`
- **严重程度**：P3
- **现状**：`modelJdk` 来自 `mvn --version`，`nowJdk` 是 nop-ib 服务自身 JVM 版本；两者不一致时 `model refresh` 也无法消除过期告警。
- **建议**：同时记录或比对服务 JVM 版本（或在 `model.json` 单独记录 `ibRuntimeJdk` vs `mavenJdk`），并在文档说明。
- **信心水平**：很可能
- **误报排除**：双 JDK 在本仓因 JDK 21/22 混用真实存在。
- **复核状态**：待复核

### [CORE-15] `UnitIndexer` 以 `"test-classes"` 子串判定测试通道

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/index/UnitIndexer.java:91-104`
- **证据片段**：`String prefix = rel.contains("test-classes") ? "src/test/java/" : "src/main/java/";`
- **严重程度**：P3
- **现状**：非默认 `testOutputDirectory`（不含 `test-classes` 子串）会把测试类归为 `src/main/java/`，导致 `UnitIndex.testClasses()` 漏派发。
- **建议**：显式传入 `boolean isTestDir`（调用方已明确区分 main/test 输出目录），消除子串猜测。
- **信心水平**：确定
- **误报排除**：重构签名极小，彻底消除通道误判。
- **复核状态**：待复核

### [CORE-16] `ClasspathMaterializer.assertNoIntraProjectJars` 子串匹配精度不足

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/ClasspathMaterializer.java:274-286`
- **证据片段**：以 `"/" + artifactId + "-" + version + ".jar"` 子串检测 intra-project jar，且依赖 `entry.contains(model.getLocalRepo())`。
- **严重程度**：P3
- **建议**：按文件名精确匹配并同样覆盖 common repo 路径。
- **信心水平**：确定
- **误报排除**：核心替换逻辑本身正确，仅守护断言精度可提升。
- **复核状态**：待复核
