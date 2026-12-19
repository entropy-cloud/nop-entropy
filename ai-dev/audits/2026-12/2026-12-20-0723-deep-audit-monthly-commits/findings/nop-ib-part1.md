# nop-ib-part1 审查结果

## 范围与覆盖
- 读取的 patch 文件：`_tmp/review-2026-12-20/parts/nop-tools_nop-ib.part1.patch`（3844 行，分 3 块完整读完，覆盖 NopIbMain / NopIbUsageException / ClasspathCommand / CleanCommand / Commands / CompileCommand / ExecImpact / MvnCommand / RerunFailedStore / RunLog / RunTelemetryBridge / ServeCommand / ServeHttp / SurefireBridge / SurefireReportParser / TestCacheStore）
- 未覆盖/跳过：无

## Findings

### [Major] F-nop-ib-part1-01 mvn 透传把标准 Maven 标志 `-fae` / `-ff` / `-fn` 误判为禁用的 pom 覆盖
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/MvnCommand.java:132`
- 证据：
  ```java
  // short attached forms: -f/tmp/pom.xml, -s/tmp/settings.xml, -t/tmp/tc.xml
  return (arg.startsWith("-f") && arg.length() > 2 && !arg.startsWith("-fail"))
          || (arg.startsWith("-s") && arg.length() > 2)
          || (arg.startsWith("-gs") && arg.length() > 3)
          || (arg.startsWith("-t") && arg.length() > 2)
          || (arg.startsWith("-gt") && arg.length() > 3);
  ```
- 问题：`-fae`(fail-at-end)、`-ff`(fail-fast)、`-fn`(fail-never) 都是 Maven 内建短标志，均满足 `startsWith("-f") && length()>2`，被当作 `-f <pom>` 附着形式拒绝（exit 3，错误文案"pom/settings override not allowed"具有误导性）。`AGENTS.md` 把 `ib mvn` 定位为透传原始 Maven 标志的唯一入口（NopIbMain 对 `-D` 的提示也把用户导向它），因此 `ib-run mvn -ff ...` 这类合法调用直接不可用。src/test 中没有针对 `-fae/-ff/-fn` 的用例（grep 无命中）。
- 建议：附着形式用显式白名单判定：`arg.equals("-f") || arg.startsWith("-f/") || arg.startsWith("-f.")`（`-s`/`-t` 同理，`-s`/`-t` 还应排除 `--` 长选项），或改为"属于 FORBIDDEN 短标志前缀且下一个字符不是字母"的规则；补单测覆盖 `-fae`、`-ff`、`-fn`、`-f/tmp/pom.xml`。

### [Major] F-nop-ib-part1-02 fake-green 守卫 `moduleHasTestSources` 用进程 CWD 解析相对 basedir，在 HTTP 服务下恒为 false
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/SurefireBridge.java:50`
- 证据：
  ```java
  static boolean moduleHasTestSources(IbModule module) {
      if (module == null || module.getBasedir() == null)
          return false;
      Path dir = Path.of(module.getBasedir()).resolve("src/test/java");
      if (!Files.isDirectory(dir))
          return false;
  ```
- 问题：模型中的 `basedir` 是相对仓库根的路径（`ModelRefresher.java:351` 用 `repoRoot.resolve(basedir)`，`TestCommand.java:1095` 用 `engine.getRepoRoot().resolve(module.getBasedir())`，`SurefireReportParser` 用 `Path.of(model.getRepoRoot()).resolve(...)`）。此处未拼 repoRoot，等于相对 `user.dir`。HTTP 服务（`~/nop-ib/bin/start.sh`，推荐入口）的 CWD 不是项目根，于是 `isDirectory` 为 false → 守卫关闭：Maven 委派"成功但无 surefire 摘要"又回到 2026-12-05 之前的静默 exit 0 / `run=0`（注释自述的 rpg-engine 假绿场景）。单测 `TestMavenDelegationFakeGreenGuard` 用绝对 `basedir` 构造模块，未覆盖相对路径。
- 建议：`Path dir = Path.of(model.getRepoRoot()).resolve(module.getBasedir()).resolve("src/test/java")`（方法需接收 `IbModel` 或 repoRoot），并优先使用 `module.getTestSourceDir()`；补相对 basedir 用例。

### [Major] F-nop-ib-part1-03 任务失败触发的 Maven 委派成功后未清 pending-impact / 未存快照 / 未刷新索引（与计划级委派路径不一致）
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java:785`（`delegateToMaven`），调用点 `:720-722`
- 证据：
  ```java
  private static int delegateToMaven(IbEngine engine, IbModel model, List<String> moduleIds, ...) {
      MavenFallback fallback = new MavenFallback(engine.getRepoRoot());
      io.nop.ib.util.BoundedTailBuffer mout = ...;
      int code = fallback.compileModules(moduleIds, mout, merr);
      logTaskFallback(feedback, reason);
      feedback.put("ok", code == 0);
      feedback.put("timings", Map.of("totalMs", 0));
  ```
- 问题：计划级 fallback 分支（`CompileCommand.java:354-362`）在 `code == 0` 时执行 `clearPendingCompileImpact` + `refreshDelegatedIndexes`，`snapshotRef.save()` 也在其前；而 codegen 任务失败后的同构委派路径三项都没有。后果：(1) 若 `.nop-ib/pending-compile-impact.json` 存在，compile 返回 OK，随后 `TestCommand.java:325-330` 检测到标记仍在 → 每次 test 都 "pending compile recovery remains incomplete" exit 1，直到 24h TTL 或手工 `model index`——正是 12-05 缺陷①在另一条路径上的残留；(2) `snapshotRef` 未保存，脏状态保留导致下次 bare compile 重复编译；(3) 委派模块的 unit index 仍指向旧字节码。
- 建议：把计划级分支的 `code == 0` 后处理抽成一个方法（清 pending-impact、refreshDelegatedIndexes、snapshot 保存需把 `snapshotRef` 传入），两条委派路径共用；补"pending 标记 + 任务失败委派成功"的回归测试。

### [Minor] F-nop-ib-part1-04 `runWait` 等待池无界排队，超量 `wait=true` 请求静默挂起而非 429
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:375`
- 证据：
  ```java
  runWait.submit(() -> {
      try {
          core.await(job);
          writeRunResponse(core, ex, job);
  ```
- 问题：`Executors.newFixedThreadPool(RUN_WAIT_THREADS=32)` 使用无界 `LinkedBlockingQueue`。第 33 个及以后的 `wait=true` 请求被提交到队列但没有任何响应，连接挂到前面的 waiter 释放（一次 build 可能数分钟），客户端只看到超时；与 `/v1/job` 长轮询"池满即回快照"（`longPollPermits.tryAcquire()`）的处理不一致，且提交后 job 已入队，客户端超时重试会再入队。
- 建议：加 `Semaphore(RUN_WAIT_THREADS)` 并在 `tryAcquire` 失败时立即返回 200 + pending 快照（或 429），与长轮询一致。

### [Minor] F-nop-ib-part1-05 `handleRun` 已成为死代码（`start()` 只注册 `handleRunAsync`）
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:252`
- 证据：
  ```java
  server.createContext("/v1/run", ex -> { ... handleRunAsync(core, ex, runWait, err); ...});
  ...
  static void handleRun(ServiceCore core, HttpExchange ex) throws IOException {
  ```
- 问题：`handleRun` 在本次变更中仍被同步修改（限长读 body、clientRequestId、429 分支），但 main/test 均无调用点（grep 仅定义处与其注释）。两份几乎相同的请求解析逻辑并存，后续极易只改一份而漂移。
- 建议：删除 `handleRun`，或让 `handleRunAsync` 的同步部分复用它。

### [Minor] F-nop-ib-part1-06 `/v1/jobs`、`/v1/telemetry` 的 `projectDir` 解码未捕获 `IllegalArgumentException`
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:641`、`:683`
- 证据：
  ```java
  } else if (pair.startsWith("projectDir=")) {
      projectDir = URLDecoder.decode(pair.substring("projectDir=".length()), StandardCharsets.UTF_8);
  ```
- 问题：`%zz` 之类的畸形编码抛 `IllegalArgumentException`，被 `safe()` 包装成 HTTP 500 + 堆栈，而同方法内其它参数错误均为 400。
- 建议：try/catch 后 `reply(ex, 400, Map.of("error", "projectDir is not valid URL encoding"))`。

### [Minor] F-nop-ib-part1-07 surefire XML 解析未显式关闭外部实体
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/SurefireReportParser.java:207`（`parseXmlRoot`）
- 证据：
  ```java
  dbf.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
  try {
      dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
  } catch (Exception ignored) {
  ```
- 问题：XXE 防护依赖 `disallow-doctype-decl` 这一个可选特性，失败时被静默吞掉且没有日志；`setExpandEntityReferences(false)` 不会阻止解析器读取外部实体。输入文件来自 `target/surefire-reports`（测试可写），风险有限但类注释宣称"XXE disabled"。
- 建议：追加 `dbf.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")`、`ACCESS_EXTERNAL_SCHEMA` 为空，以及 `setFeature("http://xml.org/sax/features/external-general-entities", false)`；特性不可用时至少 `warn`。

### [Minor] F-nop-ib-part1-08 `surefireReportsSummary` 部分累加后抛出导致计数偏小
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/SurefireReportParser.java`（`tests += Integer.parseInt(tAttr); ... catch (NumberFormatException e)`）
- 证据：
  ```java
  tests += Integer.parseInt(tAttr);
  failed += parseIntAttr(root, "failures");
  errors += parseIntAttr(root, "errors");
  skipped += parseIntAttr(root, "skipped");
  any = true;
  } catch (NumberFormatException e) {
  ```
- 问题：`tests` 已累加而 `failures`/`errors` 解析失败时只告警，`tests` 多计、`failed` 少计，可能把有失败的模块算成全绿；且该分支不置 `any`，语义模糊。
- 建议：先解析到局部变量，全部成功后再统一累加；任一属性畸形则跳过该 XML 并告警。

### [Minor] F-nop-ib-part1-09 CompileCommand 多处 Javadoc 被合并/粘贴破坏
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java:670`，以及 `runCompile` 前的两段连续 Javadoc（"shared body…" 与 "group:artifactId…"）
- 证据：
  ```java
  * Runs the declared tasks of {@code trigger} for the modules in scope (design     * 08 §三). First failure delegates the whole build to Maven with the task
  ```
- 问题：`runTriggerTasks` 的 Javadoc 被截断重排；`runCompile` 的"shared body"注释与其声明被隔开（中间插入了 `artifactIdOf`），IDE/Javadoc 关联错误。
- 建议：修复文本，把孤儿 Javadoc 移回对应方法。

### [Minor] F-nop-ib-part1-10 `model refresh` 索引失败时写 `System.err` 而非调用方 `err` 流
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/Commands.java:77`
- 证据：
  ```java
  indexError.printStackTrace(new java.io.PrintWriter(sw));
  System.err.println("[nop-ib] warning: model saved but unit indexing failed"
  ```
- 问题：服务模式下 CLI 输出被重定向到 job 缓冲区，`System.err` 绕过 job 日志，调用方在 `/v1/job` 的 stderr 中看不到该告警。
- 建议：为 `Commands.model` 增加 `PrintStream err` 参数并写入。

### [Minor] F-nop-ib-part1-11 `JAR_HASH_CACHE` 为进程级无界静态缓存
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java:73`
- 证据：
  ```java
  private static final Map<Path, CachedJarHash> JAR_HASH_CACHE = new ConcurrentHashMap<>();
  ```
- 问题：多项目共享服务进程生命周期内只增不减（每个 SNAPSHOT/test-jar 版本一条，重新 install 后旧 mtime 条件失效但旧条目不淘汰）；长期运行的 daemon 中随访问过的仓库线性增长。条目很小，实际风险低。
- 建议：换成有上限的 LRU（如 `LinkedHashMap` + `synchronized`，上限 4096）或在 `put` 时清理同路径旧条目。

### [Minor] F-nop-ib-part1-12 `--module/--scope/--format/--out` 对所有命令静默接受
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbMain.java`（参数解析循环新增的四个分支）
- 证据：
  ```java
  } else if ("--module".equals(arg) && i + 1 < args.length) {
      cpModule = args[++i];
  ```
- 问题：`ib compile --module foo` 这类误用不会报错，只是在 compile 中被忽略，与本次变更"未知/误用标志必须显式失败"（`--jsno`、`-Dtest` 均改为 exit 3）的目标相悖。
- 建议：解析后在非 `classpath` 命令下检测到这些变量非默认值即报 usage error。

### [Nit] F-nop-ib-part1-13 `writeArgFile` 使用平台默认字符集
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ClasspathCommand.java:125`
- 证据：
  ```java
  Files.writeString(target, sb.toString(), Charset.defaultCharset());
  ```
- 问题：JEP-293 argfile 由 JVM 以平台默认编码读取，注释已说明；但在 `file.encoding=UTF-8` 的 JDK18+ 与本机默认字符集不一致的环境（Windows 中文路径）下仍可能不同步。显式 `UTF-8` 更稳妥，同时类注释"Never mutates build state"与 argfile 写入 `target/nop-ib` 不符。
- 建议：写 `StandardCharsets.UTF_8`，并修正类注释。

### [Nit] F-nop-ib-part1-14 `sha256Hex` 名称与实现不符
- 位置：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java`（`sha256Hex`）
- 证据：
  ```java
  static String sha256Hex(String text) {
      return FastHash.hexOfString(text);
  ```
- 问题：方法名声称 SHA-256，实际为非加密快速哈希；若日后被当作完整性/安全哈希复用会出错。
- 建议：改名为 `fingerprintHash` 或在 Javadoc 标注非加密。

## 已核对无问题项
- HTTP 服务仅绑定 `127.0.0.1`（`ServeHttp.start`），请求体有 `MAX_PAYLOAD_BYTES` 上限（`readBodyLimited`），JSON 参数逐项类型校验（stdio 路径），队列满返回 429 带深度。
- `MvnCommand` 禁止 `-f/-s/-gs/-t/-gt` 覆盖 pom/settings，goal 白名单仍生效，值标志的值不再被误当作 goal 校验。
- `CleanCommand`：`-pl` 与 `--paths` 互斥、无法映射的路径报 usage error 而非全量清库；`deleteTreeChecked` 拒绝仓库根/模块根/仓库外目录；`Files.walk` 不跟随符号链接。
- `ClasspathCommand`：`--out` 相对路径以仓库根解析并拒绝逃逸；argfile 转义 `\`、`"` 并拒绝 CR/LF。
- 子进程输出：Maven 委派缓冲统一为 `BoundedTailBuffer`（有界），`EXIT_LOCK_TIMEOUT` 在各委派路径映射为 75；surefire includes 临时文件在 `finally` 删除。
- 并发：`TestCacheStore` 的 `hit/record/save/dropModules` 均已 `synchronized`；`RunLog` 写方法 `synchronized`、`close` 幂等；`RunTelemetryBridge` ThreadLocal 在 `exitServiceJob/take` 清理；`/v1/job` 长轮询用信号量限流且 `finally` 释放。
- `logTail` 反向分块读取，扫描窗口 2MB，`RandomAccessFile` try-with-resources。
- 错误处理约定：新增异常类型为 `NopIbUsageException extends NopIbException`（模块级异常），无裸 `new RuntimeException`，消息为英文；`NopIbException` 在 CLI 映射 exit 3。
- 未触及任何 `_` 前缀生成文件或 `_gen/`；导入分组（`io.nop.*` → 第三方 → `java.*`，静态导入最后）符合约定；无 NopIoC `@Inject private` / Spring 专有模式。
- `RerunFailedStore` 读改写在同一把锁内，写入走 `AtomicFiles`；`fingerprint` 所有不可读输入均 fail-safe 返回 null。
- 配套测试：区间内 `nop-ib/src/test` 变更 92 个文件（+11213 行），含 `TestPhase2SecurityAndLifecycle`、`TestPhase4Hardening`、`TestMavenDelegationFakeGreenGuard` 等。

## 统计
- Blocker: 0, Major: 3, Minor: 9, Nit: 2
