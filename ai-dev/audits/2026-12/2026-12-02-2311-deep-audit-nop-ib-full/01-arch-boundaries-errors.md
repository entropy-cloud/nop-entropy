# 维度 01/02/09/15/17：架构、模块边界、错误处理与代码质量（第 1 轮初审）

> 审计模块：`nop-tools/nop-ib`
> 审计日期：2026-12-02
> 覆盖维度：依赖图与模块边界（01）、模块职责与文件边界（02）、错误处理（09）、类型安全（15）、代码风格与规范（17）

---

### [ARCH-01] junit-platform-* 以 compile scope 进入产物与 shaded uber-jar

- **文件**: `nop-tools/nop-ib/pom.xml:46-63,65-101`
- **证据片段**:
  ```xml
  <!-- compile scope: the fork-side runner (io.nop.ib.junit.IbJUnitRunner) is
       compiled against the Launcher API; ... -->
  <dependency>
      <groupId>org.junit.platform</groupId>
      <artifactId>junit-platform-launcher</artifactId>
  </dependency>
  <dependency>
      <groupId>org.junit.platform</groupId>
      <artifactId>junit-platform-engine</artifactId>
  </dependency>
  ```
- **严重程度**: P2
- **现状**: `junit-platform-launcher` / `junit-platform-engine` 未声明 scope（默认 compile），而同文件中 `junit-jupiter` 显式 `test`。maven-shade-plugin 以 `shadedArtifactAttached=false` 直接替换主产物（`finalName=nop-ib`），且未显式配置 `createDependencyReducedPom`。
- **风险**: (1) 两个 junit-platform 构件成为 nop-ib 的传递 compile 依赖；(2) shade 重打包 nop-bytecode/nop-core/junit-platform 等后，若依赖管理不清晰，容易在消费方或 fork classpath 引发版本隐式冲突。
- **建议**: 保持 `junit-platform-launcher` 为 fork runner 编译契约并在 pom 中显式注明，配置 `createDependencyReducedPom=true` 或评估独立 fork-runner artifact。
- **信心水平**: 确定
- **误报排除**: pom 注释行 52–54 表明 compile scope 是有意为之（fork 需要 launcher），故定级 P2 而非 P1，关注传递依赖与 reduced-pom 卫生。
- **复核状态**: 待复核

---

### [ARCH-02] 包级循环依赖：ProgressRegistry/ProcessTracker 放错层，service 成为被底层反向依赖的上帝包

- **文件**:
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelRefresher.java:54-60`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java:96,107,141`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:335,441`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java:249,331`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:3-4`
- **证据片段**:
  ```java
  // model/ModelRefresher.java:54-60 —— model 层反向调用 service 层
  private void phase(String phase) {
      try {
          io.nop.ib.service.ProgressRegistry.update(repoRoot, java.util.Map.of(
                  "phase", phase, ...
  // service/ServiceCore.java:3-4 —— service 层又依赖 CLI 入口
  import io.nop.ib.NopIbMain;
  import io.nop.ib.cli.Commands;
  ```
- **严重程度**: P1
- **现状**: 实测 import 图存在至少三个包环：`cli ↔ service`、`model → service → engine → model`、`compile → service → cli → compile`。`service/ProgressRegistry` 与 `service/ProcessTracker` 实为底层全局运行时设施，却被 model/compile/junit/cli 四个底层包反向依赖。
- **风险**: 包边界名存实亡，底层模块无法脱离 service 独立演进与测试，且 `ServiceCore` 反向依赖 `NopIbMain` / `Commands` 形成双向耦合。
- **建议**: 将 `ProgressRegistry`、`ProcessTracker` 下沉到无内部依赖的基础包（如 `io.nop.ib.runtime` 或 `io.nop.ib.util`），并把 `ServiceCore` 的默认 `CliRunner` 绑定上移至组装点（`NopIbMain`/`ServeCommand`）。
- **信心水平**: 确定
- **误报排除**: `engine → scope`、`compile → index/javac/scope`、`junit → compile` 均为单向分层，未误报为环。
- **复核状态**: 待复核

---

### [ARCH-03] TestCommand.java 1827 行上帝类：至少 6 种职责混杂

- **文件**: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:1-1827`
- **证据片段**:
  ```java
  static int runTest(...)                 // 行 202: 总编排
  static int workerBudget(int)            // 行 75: 预算策略
  private static int batchSize(IbEngine)  // 行 1177: 配置解析
  static List<int[]> extractSummaries(String output)   // 行 1669: surefire 文本正则解析
  static void recordLastFailed(...)       // 行 1569: .nop-ib/last-failed.json 状态持久化
  static Map<String,List<String>> readLastFailed(...)  // 行 1638
  private static final ExecutorService moduleTestPool  // 行 115: 全局线程池
  ```
- **严重程度**: P1
- **现状**: 单个类同时承担：(1) test/check 命令入口与输出契约；(2) `nop-ib.config.json` 的 `test.*` 配置解析（6 份重复模板）；(3) surefire 报告解析；(4) `--rerun-failed` 状态文件持久层；(5) 多模块并行调度与 fair-share 预算算法（`-pl` 与 plan-scope 两套近似重复实现）；(6) 缺类恢复与 Maven 批回退编排。
- **风险**: 6 条独立变更轴耦合在 1827 行单文件中，两套并行调度路径（`-pl` vs plan-scope）容易持续漂移，回归面难以隔离。
- **建议**: 拆分为 `TestConfig`（集中配置解析）、`SurefireOutputParser`、`RerunFailedStore`、`TestDispatcher`（统一 `-pl` 与 plan-scope 调度和公平预算分配），`TestCommand` 回归命令编排与输出契约。
- **信心水平**: 确定
- **误报排除**: 判定依据是 6 个互不相关的变更轴混杂且已产生两套重复调度实现，而非单纯因为文件长。
- **复核状态**: 待复核

---

### [ARCH-04] 配置解析 6 处复制粘贴 + 对坏配置静默 fail-open

- **文件**: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:144-166,1177-1257`
- **证据片段**:
  ```java
  private static int batchSize(IbEngine engine) {
      Path cfg = engine.getRepoRoot().resolve("nop-ib.config.json");
      if (Files.isRegularFile(cfg)) {
          try {
              Map<String, Object> root = JsonIn.asMapOrEmpty(
                      JsonIn.silentParse(Files.readString(cfg, StandardCharsets.UTF_8)));
              Object test = root.get("test");
              if (test instanceof Map<?, ?> tm && tm.get("batchSize") instanceof Number n)
                  return Math.max(1, n.intValue());
          } catch (Exception ignored) {
              // fall through
          }
      }
      return Integer.getInteger("nop.ib.rerunBatchSize", 0);
  }
  ```
- **严重程度**: P2
- **现状**: 同一“读 `nop-ib.config.json` → `silentParse` → 取 `test` 字段 → 吞异常回退默认”模板复制粘贴 6 次，且配置文件存在但损坏或类型写错时无任何告警。
- **风险**: 用户配置拼写错误、JSON 语法错误或类型错误（如字符串 `"4"`）全部静默退回默认值，违反 fail-closed 原则；重复 6 次放大维护成本。
- **建议**: 抽出统一的 `TestConfig.load(IbEngine, PrintWriter err)` 一次性解析为不可变配置对象，并对“文件存在但解析/类型无效”输出明确 warning。
- **信心水平**: 确定
- **误报排除**: 文件不存在返回默认值是合理的，本条针对“文件存在但损坏/类型错误静默忽略”和 6 处重复读取。
- **复核状态**: 待复核

---

### [ARCH-05] CompileCommand 捕获异常后丢弃根因，且用 EXIT_USAGE 回报 IO 错误

- **文件**: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java:184-188`
- **证据片段**:
  ```java
  } catch (Exception e) {
      err.println("failed to enumerate sources of " + artifactId);
      return Commands.EXIT_USAGE;
  }
  ```
- **严重程度**: P2
- **现状**: 捕获 `Exception` 后丢弃 `e`（异常类型、消息、路径），并返回 `EXIT_USAGE`（exit 3）。
- **风险**: 丢失错误上下文且把 IO/权限故障误报为调用方参数错误，误导 AI 与脚本诊断。
- **建议**: 输出 `e.getMessage()` 并返回 `Commands.EXIT_FAILED`（非参数错误）。
- **信心水平**: 确定
- **误报排除**: 确认该处为遍历磁盘源码树失败，非 CLI 参数解析失败。
- **复核状态**: 待复核

---

### [ARCH-06] 异常类型双轨制：JRE 异常被用作协议控制流

- **文件**:
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:155-167,197`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/engine/IbEngine.java:54`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/model/IbModel.java:128`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/json/JsonIn.java:81-85`
- **证据片段**:
  ```java
  // ServiceCore.java:155-167
  throw new IllegalArgumentException("unsupported service cmd: " + cmd ...);
  ...
  } catch (IllegalArgumentException e) {
      ...
  } catch (Exception e) {
      throw new IllegalArgumentException("not a Maven project: " + projectDir, e);
  }
  // JsonIn.java:81-83
  public static class NopIbJsonException extends RuntimeException {
  ```
- **严重程度**: P2
- **现状**: 模块内同时使用 `NopIbException`、`IllegalArgumentException`/`IllegalStateException` 和 `NopIbJsonException` 三套异常体系，且 `ServiceCore` 依赖捕获 `IllegalArgumentException` 区分 usage 错误。
- **风险**: 底层 JDK/nop-core 抛出的意外 `IllegalArgumentException` 会被误判为调用方 usage 错误（exit 3）；`JsonIn.parse` 还会丢弃原始 cause。
- **建议**: 引入 `NopIbUsageException extends NopIbException` 明确承载 exit 3 语义，`NopIbJsonException` 继承 `NopIbException` 且保留 cause。
- **信心水平**: 很可能
- **误报排除**: 排除了不可达的 `NoSuchAlgorithmException` 包装作为主因，聚焦控制流误分类与异常链完整性。
- **复核状态**: 待复核

---

### [ARCH-07] ModelStore.sha256 名实不符：方法名为 SHA-256，实际返回 XXH64

- **文件**: `nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelStore.java:110-130`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java:273`
- **证据片段**:
  ```java
  /**
   * Change-detection hash of a file. ... the XXH64 fast path ... replaces the
   * legacy SHA-256; a 16-char hex is distinguishable from the old 64-char entries ...
   */
  public static String sha256(Path file) {
  ```
- **严重程度**: P2
- **现状**: 公共方法命名为 `sha256(Path)`，实际返回 16 字符 hex 的 XXH64；`TestCacheStore:273` 的异常文案也仍提及 `SHA-256 unavailable`（虽其内部可能仍用 MessageDigest SHA-256 组合总指纹）。
- **风险**: 误导后续调用者以为获取的是加密抗碰撞哈希；方法名与实现语义背离。
- **建议**: 新增语义准确的方法名 `contentHash(Path)` 并将 `sha256` 标记 `@Deprecated`（或统一在全模块内安全重命名）。
- **信心水平**: 确定
- **误报排除**: 确认 `ModelStore.sha256` 确实调用 `FastHash`（XXH64），非误读。
- **复核状态**: 待复核

---

### [ARCH-08] IncrementalCompileExecutor 职责混杂 + 源码包名/pom 文本启发式嗅探

- **文件**: `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/IncrementalCompileExecutor.java:553-590`（全文 1146 行）
- **证据片段**:
  ```java
  try {
      String text = Files.readString(pom, StandardCharsets.UTF_8).toLowerCase();
      return text.contains("generated-sources")
              || text.contains("antlr4-maven-plugin")
              || text.contains("jaxb2-maven-plugin")
              ...
  } catch (IOException e) {
      return false;
  }
  ```
- **严重程度**: P2
- **现状**: 1146 行内混杂编译编排、孤儿类清扫、生成源检测、源码包名逐行猜解（失败时静默按默认包处理）、pom 文本 substring 嗅探 codegen 插件。
- **风险**: 包名猜解失败会静默导致产物漏判；pom 注释中含关键字则误回退 Maven；代码生成模块判定逻辑与 `EffectivePomParser` 割裂。
- **建议**: 将 `packageOf` 失败分支改为显式告警/安全回退；将 codegen 模块检测沉淀到 `EffectivePomParser` / `IbModule` 模型事实中，拆分 `IncrementalCompileExecutor` 职责。
- **信心水平**: 确定
- **误报排除**: 属 nop-ib 自身编译编排逻辑，不涉及 Nop 平台 XLang 生成模板。
- **复核状态**: 待复核

---

### [ARCH-09] ServeCommand 请求 args 强转未校验元素类型且位于 try 外

- **文件**: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeCommand.java:80-81`
- **证据片段**:
  ```java
  Object id = req.get("id");
  String cmd = String.valueOf(req.get("cmd"));
  @SuppressWarnings("unchecked")
  List<String> args = (List<String>) (req.get("args") != null ? req.get("args") : List.of());
  ```
- **严重程度**: P2
- **现状**: `req.get("args")` 若非 List 或包含非 String 元素，强转发生在 `try` 外或延迟到下游抛 `ClassCastException`。
- **风险**: 畸形 JSONL 请求可能导致 `serve` 读循环异常或返回误导性的内部错误而非结构化 error 响应。
- **建议**: 在入口显式校验 `args` 是字符串列表（否则返回 error 响应），并在 `JsonIn`/`JsonOut` 提供 `asStringList` 辅助方法。
- **信心水平**: 确定
- **误报排除**: `ServeHttp` 有外层 `catch(Exception)` 兜底不崩服，但 `ServeCommand` JSONL 路径强转在 `try` 外风险真实存在。
- **复核状态**: 待复核

---

### [ARCH-10] 公共可变 static 测试 seam 与模块级全局线程池

- **文件**:
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/MvnCommand.java:70`
  - `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:115-122,141,705`
- **证据片段**:
  ```java
  // MvnCommand.java:70
  public static PreCompileFn preCompileFn = MvnCommand::defaultPreCompile;
  // TestCommand.java:141
  static CompileFn compileFn = CompileCommand::runCompile;
  ```
- **严重程度**: P3
- **现状**: `MvnCommand.preCompileFn`、`TestCommand.compileFn`、`TestCommand.moduleRunFn` 为全局可变 static 字段；`TestCommand.moduleTestPool` 为进程级静态固定池无关闭生命周期。
- **风险**: 并发测试或服务多 job 场景下静态可变 hook 存在互相覆盖风险。
- **建议**: 收窄可见性并明确 test-only 语义，后续演进为通过上下文/参数传递。
- **信心水平**: 确定
- **误报排除**: `WORKER_BUDGET`/`MODULE_SLOTS` 为 `static final` 常量，未计入。
- **复核状态**: 待复核

---

### [ARCH-11] Surefire 失败类名重建依赖文件名 `-`→`.` 替换与 txt 子串匹配

- **文件**: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:1596-1614`
- **证据片段**:
  ```java
  String name = p.getFileName().toString();
  if (!name.startsWith("TEST-") || !name.endsWith(".txt") && !name.endsWith(".xml"))
      continue;
  String text = Files.readString(p);
  if (text.contains("Failures: 0") && text.contains("Errors: 0"))
      continue;
  String cls = name.replaceAll("^TEST-|\\.(txt|xml)$", "").replace('-', '.');
  failedClasses.add(cls);
  ```
- **严重程度**: P2
- **现状**: `--rerun-failed` 从 surefire 报告文件名重建类名，并对 `.xml` 与 `.txt` 都用 `text.contains("Failures: 0")` 判断（注意 XML 格式是 `failures="0"` 而非 `Failures: 0`！）。
- **风险**: 若目录下存在 `TEST-*.xml`（XML 报告中不含 `"Failures: 0"` 字符串！），该分支会把**所有通过的测试类的 XML 报告**都误判为失败类写入 `last-failed.json`！且文件名替换对特殊类名脆弱。
- **建议**: 优先结构化解析 `TEST-*.xml` 的 `failures`/`errors` 属性与 `classname` 属性，`.txt` 仅作兜底且区分格式判断。
- **信心水平**: 确定（XML 不含 `"Failures: 0"` 是立即可验证的真实逻辑 bug，复核阶段评估是否升级 P1！）
- **误报排除**: Surefire XML 根元素属性为小写 `failures="0" errors="0"`，必然不匹配 `text.contains("Failures: 0")`。
- **复核状态**: 待复核

---

### [ARCH-12] 超大类清单与可拆分边界（维度 02 汇总）

- 11 个 >500 行文件：`TestCommand` (1827)、`IncrementalCompileExecutor` (1146)、`JUnitWorkerPool` (688)、`IbModule` (662)、`ServiceCore` (632)、`CompileCommand` (592)、`JUnitForkExecutor` (584)、`ServeHttp` (543)、`IbJUnitRunner` (512)、`ModelRefresher` (506)、`EffectivePomParser` (504)。
- 优先拆分：`TestCommand` > `IncrementalCompileExecutor` > 考虑独立 `IbJUnitRunner` 边界。

---

## 检查范围与包依赖图

- 覆盖 `nop-tools/nop-ib/pom.xml` 及 12 个包全部 56 个 main Java 源文件。
- 实测包依赖环：`cli ↔ service`、`model → service → engine → model`、`compile → service → cli → compile`；干净底层包：`javac`、`json`、`util`、`index`。
