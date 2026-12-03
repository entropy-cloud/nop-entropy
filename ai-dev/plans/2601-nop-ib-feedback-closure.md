# 2601 nop-ib 外部反馈核验缺口收口与架构文档瘦身计划

> Plan Status: completed
> Last Reviewed: 2026-12-03
> Source: `ai-dev/analysis/2026-12/2026-12-03-nop-ib-feedback-independent-review.md`、`ai-dev/plans/2600-nop-ib-deep-audit-remediation-and-hardening.md`、`ai-dev/design/nop-incremental-build/{05-nop-ib-engine-design,06-junit-worker-reuse-and-generalization-design,07-service-mode-design,README}.md`
> Related: `ai-dev/plans/42-nop-ib-impact-analysis-gap-closure.md`（in-flight，共用文件仅以磁盘最新状态做最小增量合入，不回退其改动）
> Draft Review: R1 独立审查识别 3 Blocker / 4 Major / 2 Minor 已修订；R2 终审确认 R1 闭合并补充 1 Blocker + 2 Major（`DEFAULT_COMPILE_FN`/`DEFAULT_MODULE_RUN_FN` 常量判等与测试还原点、外部 5 段 `test-jar` classifier 与 `localRepo==null`/`UnitIndex.fromMap`、全仓回退 `surefireReportsSummary` 与 `-pl`+`--paths` 守卫），已全部修订入档，转 `active` 进入实施。

## Purpose

基于对外部反馈的独立逐条核验结果，将 `nop-tools/nop-ib` 仍成立的 5 组高价值缺口（G1 同模块 IoC/多态选测断链、G2 测试缓存 SNAPSHOT/`test-jar`/模块摘要与编译边界、G3 状态文件统一原子落盘与 `explain` 服务入口、G4 失败路径性能与 AI 调错闭环及 Windows `junit-fork` 快路径修复、G5 规范性文档瘦身与 SSOT 收敛）一次性收口，保持「极薄快路径 + Maven 兜底 + 零假绿」的核心定位，不引入重型防御性工程。

## Current Baseline

- `plan 2600`（DF-01..DF-18）已于 2026-12-03 完成并提交（commit `4f732da1b0`），已落地：上游 `contentHash`+资源入测试缓存指纹、缺上游索引 fail-safe、跨模块保守加宽、resource `<filtering>true</filtering>` 回退、索引惰性加载、HTTP 非阻塞等待池、`SourceSnapshot` 周期校验与资源追踪等 8 项反馈所涉能力。
- 工作区同时存在 `plan 42`（in-flight Phase 2）的已暂存/未暂存改动（涉及 `IncrementalCompileExecutor.java`、`CompileCommand.java`、`TestCommand.java`、`ScopePlanner.java`、`ResourceSync.java`、`05-nop-ib-engine-design.md`、`docs-for-ai/02-core-guides/incremental-build.md`）。本计划编辑任何共用文件前均重读磁盘最新内容并仅做最小增量变更，**严守保留 `plan 42` 已有修复（含 `05` 中的 `pending-compile-impact.json` 与内部回退契约段）及回归测试**。
- 剩余经实证确认的真实缺口：
  1. **同模块 IoC/多态选测断链（P0）**：`ClassInfo.java` 未独立保存 `interfaces`；`UnitIndex.java:55` 缺失 `formatVersion` 时默认填 `FORMAT_VERSION`；`ScopePlanner.java:359-391` 仅做同模块正向 `refs` 闭包，修改接口实现类方法体时仅引用接口的测试类被漏选。
  2. **缓存指纹 SNAPSHOT/`test-jar` 穿透与冗余计算（P0）**：`TestCacheStore.java:247-248` 对 `externalArtifacts` 仅拼接坐标字符串，原地更新外部 `-SNAPSHOT` jar 命中旧 GREEN；对 `test-jar` 依赖未纳入上游 `testResourceDirs` 及已安装 `-tests.jar` 指纹；每次下游指纹均遍历上游全部类构造 `TreeMap`；`ClasspathMaterializer.externalJar` 当前为包私有无法供 `TestCacheStore` 复用。
  3. **编译细节两处边界（P1）**：`IncrementalCompileExecutor.java:219-221` 只要类含非空 `inlineConstants` 即便常量未变也误置 `conservative=true`；资源对账循环未跳过 `resourceFilteringUnsupported=true` 模块，可能以原始模板覆盖 Maven 过滤后产物；`ScopePlanner.java:223-229` 枚举 `Kind` 会漏掉过滤资源目录内的 `TEST_DATA`/`GEN_OR_MODEL`。
  4. **状态文件写盘未统一原子化 + `explain` 缺席服务白名单（P1）**：`ModelStore.java:55`、`TestCacheStore.java:92`、`RunLog.java:120` 均为直接 `Files.writeString`（非原子 rename）；`UnitIndexStore.java:47-48` 未回退处理 `AtomicMoveNotSupportedException`；`ServiceCore.ALLOWED_CMDS` 缺少 `"explain"`。
  5. **失败路径双倍买单、AI 调错载荷膨胀与 Windows `junit-fork` 路径 bug（P1）**：
     - `TestCommand.java:1194` `exit-2` 重试重跑全量 `classes` 而非仅重跑 `missingClasses` 并保留首轮失败合并；
     - `TestCommand.java:1090` `failed-only` 默认关闭导致单类失败即顺序全量重跑，且复现失败时未透传 `subset.summary().get("forkLog")`；
     - 缺少 `--fail-fast`（默认关闭）；
     - `TestReporter.java:60-61` 将未截断 `Map.toString()` + 完整栈塞入 `failedDetail`，缺精简 `failures` 结构与条数/长度上限；`CompileCommand.java:328,400-402` 两处 `diagnostics` 均无内联条数上限；`RerunFailedStore.java:59-66` 依赖正则解析 `run.output`；
     - `TestCommand.java:255-294` 在 `model-stale`（非 `--on-fallback=fail`）下先经预编译调一次 `mvn compile test-compile`，随后又调一次 `mvn test`（实机 `job-81` 已复现双重委托），且 `:532-534` 在多模块/非模块变更时仅取 `changed.get(0)`；
     - `JUnitWorkerPool.java:702,717` 与 `JUnitForkExecutor.java:464,491,530,573` 在 Windows 反斜杠路径下 `detectArtifactVersion`/`findClasspathJar`/`locateArtifactJar` 失败且 `URL.getPath()` 含前导 `/C:/`，导致本机快路径 `junit-fork` 100% 退化为 Surefire。
  6. **规范性文档滞后与自相矛盾（P1）**：`05-nop-ib-engine-design.md` 残留 `.mvn/build.lock`/`mvnq`、两阶段测试过渡叙事、JaCoCo 规划、漏列命令、已决 `IB-G1..G6`、时效性 `wave7` 节与日期标注；`07-service-mode-design.md:7,25,44,54,97,99` 与 `README.md:26,28,58` 仍残留 `.mvn/build.lock`、`IB-G1/IB-G5` 与缺 `explain` 问题。

## Goals

1. 彻底关闭同模块及跨上游接口的 IoC/多态测试选择盲区，以及外部 `-SNAPSHOT` jar 与 `test-jar` 的测试缓存假绿通道，同时以 `UnitIndex.classesDigest()` 降低下游指纹计算开销。
2. 全部 `.nop-ib/` 状态文件统一通过共享原子写盘工具落盘；`ServiceCore` 补齐 `"explain"` 白名单并增加规范常量名 `EXIT_MAVEN_TIMEOUT = 75`（保留 `EXIT_LOCK_TIMEOUT` 兼容别名）。
3. 落地高杠杆失败路径与 AI 调错优化：`exit-2` 仅重跑缺失类并保留首轮失败合并、`failed-only` 默认开启并支持 `TestConfig.moduleRerunMode` 覆盖、轻量 `--fail-fast`（切断差分重跑与缓存写入并显式上报 `unrunModules`）、精简有界 `failures`/`diagnostics` JSON 载荷（同时保证 `RunLog` 留存 100% 全量）、安全消除 `model-stale` 双重 Maven 委托，以及修复 Windows `junit-fork` 路径分隔符缺陷。
4. 将 `05-nop-ib-engine-design.md`、`07-service-mode-design.md`、`README.md`、`docs-for-ai/02-core-guides/incremental-build.md` 与 `nop-tools/nop-ib/bin/README.md` 全部收敛为干净、无矛盾、无时效残留的规范性基线（保留 `plan 42` 新增契约，补齐 5 条「明确不做」防膨胀红线）。
5. 所有新增/修改行为均有聚焦 JUnit 5 回归测试；经 `nop-ib` 服务验证全量测试通过且完成独立 closure audit。

## Non-Goals

- 不实行「多 worktree 按端口分实例」（维持 `07` 单宿主多项目 HTTP 服务 + per-worktree lane 模型）。
- 不为 `status`/`plan` 拆出绕过 `ProjectQueue` 的第二执行通道（观测面已有非阻塞 `/v1/health`、`/v1/queue`、`/v1/jobs`、`/v1/job/{id}`）。
- 不回退到基于 Git 的脏文件探测（遵守 `12` owner 裁定，维持 `SourceSnapshot`）。
- 不引入全仓 `target/` 外部篡改校验、事务化回滚、AST/DI 仿真、JaCoCo 动态覆盖或任何跨进程文件锁。
- 不触碰 `nop-tools/nop-ib` 以外的业务代码或 Protected Areas；不回写已 `completed` 历史计划或 `plan 42` 自身进度。

## Scope

### In Scope

- `nop-tools/nop-ib/src/main/java/io/nop/ib/{index,scope,cli,compile,engine,junit,model,runtime,service,util,NopIbMain.java}` 相关受影响类。
- `nop-tools/nop-ib/src/test/java/io/nop/ib/**` 新增与扩展回归测试。
- `ai-dev/design/nop-incremental-build/{05-nop-ib-engine-design,07-service-mode-design,README}.md`、`docs-for-ai/02-core-guides/incremental-build.md`、`nop-tools/nop-ib/bin/README.md`、`ai-dev/logs/2026/12-03.md`。

### Out Of Scope

- `nop-kernel/nop-javac`（已验证 `JdkJavaCompiler` 每轮新建并在 `finally` 关闭 `StandardJavaFileManager`，无需修改代码）。
- `ai-dev/plans/42-nop-ib-impact-analysis-gap-closure.md` 的计划状态与未完成项。
- 其他历史文档中的既有关联无关断链（仅保证本计划触及的所有文档 0 broken links）。

## Execution Plan

### Phase 1 - P0 正确性闭环：同模块多态选测边、缓存指纹补全与编译边界（G1, G2）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/index/{ClassInfo,UnitIndex,UnitIndexer,UnitIndexStore}.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/engine/IbEngine.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/scope/ScopePlanner.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/{ClasspathMaterializer,IncrementalCompileExecutor}.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java`, 新增/扩展回归测试

- Item Types: `Fix | Proof`

- [x] **G1（Fix）同模块 IoC/接口多态测试选择**：
  - `ClassInfo` 增加 `interfaces` 列表（JSON 键 `"ifaces"`，非空时落盘）；`UnitIndexer.RefCollector.visit` 写入实现的全部接口名；
  - `UnitIndex.FORMAT_VERSION` 从 `"2"` 升级为 `"3"`，并修复 `UnitIndex.fromMap`（缺失 `formatVersion` 时置 `null` 而非默认 `FORMAT_VERSION`，且逐条经 `index.put(info)` 注册以挂接 owner 缓存失效回调）；在 `UnitIndexStore` 新增兼容加载方法 `loadOrNullOnFormatMismatch`（格式版本不匹配时向 stderr 输出明确告警并返回 `null`，原 `load()` 仍显式抛异常），供 `IbEngine.index()` 与 `IncrementalCompileExecutor.loadIndex()` 消费；
  - `ScopePlanner` 新增 `selectTests(String moduleId, UnitIndex index, Set<String> changedClasses)`（保留 2 参 `selectTests(UnitIndex, Set<String>)` 重载委托 `index.getModuleArtifactId()`），**仅用于测试选择、绝不用于编译传播**：基于 `moduleId` 的本模块及传递上游 reactor 模块 `UnitIndex` 池（借助 `IbModel.modulesByGa` BFS 收集），对 `changedClasses` 做带 `visited` 环保护的 `superName`（非 `java.lang.Object`）+ `interfaces` 多跳向上 BFS 扩展（覆盖 `ImplC -> AbstractB(modB) -> IfaceA(modA)`），仅纳入仓内 reactor 类型（自动过滤 `java.io.Serializable`、第三方框架接口）；若任一传递上游缺少 `UnitIndex`，对未在已加载索引中命中的非 `java.*`/`javax.*`/`jakarta.*` 父类/接口保守纳入。
- [x] **G2a（Fix）`UnitIndex` 模块行为类摘要 + `TestCacheStore` SNAPSHOT/`test-jar` 指纹**：
  - `UnitIndex` 提供 `classesDigest()`（对有序 `(className, contentHash, abiDigest)` 计算 16 位 XXH64 并缓存，任一类 `contentHash`/`abiDigest` 为 `null` 时返回 `null`；`UnitIndex.put` 及 `ClassInfo.setContentHash`/`setAbiDigest` 经 owner 回调自动失效该缓存，兼容反序列化后的原地修改单测）；`TestCacheStore.fingerprint` 对传递上游模块使用 `depIndex.classesDigest()` 替代每次遍历全部类分配 `TreeMap`；
  - 在 `ClasspathMaterializer` 暴露 `public Path resolveExternalJar(String group, String artifact, String version, String classifier)` 封装既有 `externalJar` 逻辑（当 `model.getLocalRepo()` 为 null/blank 且 commonRepo 未命中时安全返回 `null`，绝不抛 NPE）；
  - `TestCacheStore.fingerprint` 严格对齐 `ClasspathMaterializer` 5/6 段规则解析 `externalArtifacts`（`parts.length < 4` 跳过，`type=parts[2]`，`version=parts[len-2]`，`scope=parts[len-1]`，`classifier = len==6 ? parts[3] : ("test-jar".equals(type) ? "tests" : null)`，先判定 `intra`）：
    - **仓内非 `test-jar` 依赖**：跳过外部 jar 磁盘查验（其行为已由 `reachedModules` 的 `depIndex.classesDigest()` + `dep.getResourceDirs()` 完整覆盖，绝不因未 `mvn install` 打穿全仓缓存）；
    - **仓内 `test-jar` 依赖**：若 `resolveExternalJar(depGroupId, parts[1], version, "tests")` 非 null 且磁盘存在则哈希该 `-tests.jar`（与 `ClasspathMaterializer` 优先加载已打包 tests jar 语义对齐），并同步纳入上游 `dep.getTestResourceDirs()` 哈希；
    - **外部依赖**：跳过 `scope=system` 与非 `jar`/`test-jar` 类型（如 `pom`）；对 `version.endsWith("-SNAPSHOT")` 或 `"test-jar".equals(type)` 解析磁盘 jar 文件，路径为 `null` 或文件缺失时 fail-safe 返回 `null`，存在时通过进程内 `(Path, size, mtimeMs) -> FastHash` 缓存纳入内容哈希（非 SNAPSHOT 外部 release jar 保持零 IO 仅拼坐标）。
- [x] **G2b（Fix）编译执行器与 `ScopePlanner` 边界加固**（编辑前重读磁盘最新 `IncrementalCompileExecutor.java`，严守不破坏 plan 42 改动）：
  - `IncrementalCompileExecutor` 内联常量保守扩散条件收紧为比较前后常量表是否真实变化（`!prevConsts.equals(nextConsts)`，含类增删带常量），不再因无关方法签名改动发生在含常量的类上而触发全下游全量重编；
  - `IncrementalCompileExecutor` 资源对账跳过 `resourceFilteringUnsupported == true` 的模块（不以原始未过滤资源覆盖 Maven 过滤产物）；`ScopePlanner` 对 `resourceFilteringUnsupported == true` 模块直接按 `inAny(relPath, resourceDirs/testResourceDirs)` 判断资源变更（覆盖 `TEST_DATA`/`GEN_OR_MODEL`），避免枚举 `Kind` 遗漏。
- [x] **Proof（回归测试）**：新增 `TestPolymorphicTestSelection`（覆盖：同模块 `Impl implements LocalInterface`、多跳 `ImplC -> AbstractB(modB) -> IfaceA(modA)`、`Impl implements Serializable` 不误选无关测试、旧 `"2"` 与缺 `formatVersion` 索引告警并按缺失处理触发全测）；扩展 `TestTestCacheStore`（覆盖：外部 `-SNAPSHOT` jar 原地变更失效指纹、缺失外部 `-SNAPSHOT` jar 返 null、仓内 `-SNAPSHOT` 非 `test-jar` 不因未安装返 null、上游 `test-jar` `testResourceDirs` 与 `-tests.jar` 变更失效指纹、`UnitIndex.classesDigest()` 缓存与原地修改失效）；新增/扩展编译测试（含常量类仅改非常量方法不误触发保守重编、`filtering=true` 模块不被 `reconcileModule` 原样覆盖且过滤目录下 `TEST_DATA` 变更触发 Maven 回退）。

Exit Criteria:

- [x] `TestPolymorphicTestSelection`、`TestTestCacheStore` 及编译边界新增用例全部通过。
- [x] **端到端验证**：构造含接口、多跳抽象类、实现类与仅引用接口的测试类的夹具，经 `ScopePlanner.plan` 确认修改实现类后目标测试类被选中，而修改仅实现 `Serializable` 的无关类不误选；外部 `-SNAPSHOT` jar 改动后二次缓存查询未命中。
- [x] **接线验证**：`UnitIndexer` → `ClassInfo.interfaces` → `UnitIndexStore` `"3"` 往返 → `ScopePlanner.selectTests` 连通；`TestCacheStore.fingerprint` 实际调用 `UnitIndex.classesDigest()` 与 `ClasspathMaterializer.resolveExternalJar`。
- [x] **无静默跳过**：旧 `"2"` 或无 `formatVersion` 索引显式输出告警并按缺失处理；缺失外部 `-SNAPSHOT` jar 返回 `null` 禁止命中缓存。
- [x] No owner-doc update required in Phase 1（文档统一于 Phase 4 同步）。
- [x] `ai-dev/logs/2026/12-03.md` 记录 Phase 1 关键事实与验证结果。

---

### Phase 2 - P1 状态文件统一原子落盘、命令白名单补齐与常量命名收敛（G3）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/util/AtomicFiles.java` (new), `nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelStore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/{TestCacheStore,RunLog,RerunFailedStore,ServeHttp,Commands,CompileCommand}.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/index/UnitIndexStore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/engine/SourceSnapshot.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/{IncrementalCompileExecutor,MavenFallback}.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/IbRuntimeConstants.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java`, 对应测试

- Item Types: `Fix | Proof`

- [x] **G3a（Fix）统一原子写盘工具**：新增 `io.nop.ib.util.AtomicFiles.writeString(Path target, String content)`（自动建父目录、在同目录以 `Files.createTempFile` 生成唯一临时文件、UTF-8 写入、`ATOMIC_MOVE` + 不支持时回退 `REPLACE_EXISTING`、失败时清理残留临时文件）。
- [x] **G3b（Fix）全量替换 `.nop-ib/` 状态写入点**：将 `ModelStore.save`、`TestCacheStore.save`、`RunLog.close`（`last-run.json`）、`UnitIndexStore.save`（保留 2 次重试与 `sanitize`）、`SourceSnapshot.save`、`RerunFailedStore.writeMapAtomic`、`IncrementalCompileExecutor.writePendingModules` 全部统一委托 `AtomicFiles.writeString`。
- [x] **G3c（Fix）服务白名单与超时常量规范化**：
  - 将 `"explain"` 加入 `ServiceCore.ALLOWED_CMDS` 并同步 `ServeHttp.handleHelp` 的 `run.body.cmd`；
  - 在 `IbRuntimeConstants` / `Commands` / `MavenFallback` 新增 `EXIT_MAVEN_TIMEOUT = 75`，原 `EXIT_LOCK_TIMEOUT` 保留 `@Deprecated` 指向 `EXIT_MAVEN_TIMEOUT` 兼容既有调用；修正 `CompileCommand.java:275` 人类输出残留的 `"delegated to Maven (mvnq)"` 为 `"delegated to Maven"`。
- [x] **Proof（回归测试）**：新增 `TestAtomicFiles`（验证正常写盘无残留 `.tmp`、覆盖既有文件原子替换、并发写同文件不产生半截 JSON）；扩展 `TestServiceCore` / `TestServeHttp`（验证 `POST /v1/run` 提交 `cmd="explain"` 成功且 `/v1/help` 列出 `explain`）。

Exit Criteria:

- [x] `TestAtomicFiles` 及 `ServiceCore`/`ServeHttp` `explain` 测试全绿；`grep -rn "AtomicFiles.writeString" nop-tools/nop-ib/src/main/` 覆盖全部 7 处状态落盘点。
- [x] **接线验证**：`ServiceCore.submit(..., "explain", ...)` 经 `NopIbMain.run` → `Commands.explain` 端到端返回合法 JSON。
- [x] **无静默跳过**：写盘失败清理临时文件并按原语义向上传播或明确降级，不遗留半截目标文件。
- [x] No owner-doc update required in Phase 2（文档统一于 Phase 4 同步）。
- [x] `ai-dev/logs/2026/12-03.md` 记录 Phase 2 关键事实与验证结果。

---

### Phase 3 - P1 失败路径性能、AI 调错闭环与 Windows `junit-fork` 修复（G4）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbMain.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/{TestCommand,TestConfig,TestReporter,RunLog,RerunFailedStore,CompileCommand,ServeHttp}.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/{JUnitWorkerPool,JUnitForkExecutor}.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/cli/{TestAutoCompileBeforeTest,TestPlanScopeParallelDispatch}.java`, 新增/扩展回归测试

- Item Types: `Fix | Feature | Proof`

- [x] **G4a（Fix）Windows `junit-fork` 路径分隔符与精准 jar 匹配修复**：
  - `JUnitWorkerPool` 与 `JUnitForkExecutor` 的 `detectArtifactVersion` 同时识别 `/` 与 `\`（`Math.max(lastIndexOf('/'), lastIndexOf('\\'))`）；
  - `locateRunnerClasses` 优先使用 `Path.of(url.toURI())`（回退归一化路径），彻底避免 Windows `/C:/...` 触发 `InvalidPathException`；
  - `JUnitForkExecutor.locateArtifactJar`（`:491`）改为精准匹配 `entry.endsWith("/" + jarName) || entry.endsWith("\\" + jarName) || entry.equals(jarName)` 防后缀误配；`findClasspathJar`（`:573`）同样兼容 `/` 与 `\`。
- [x] **G4b（Fix）`exit-2` 重试仅补缺失类（保留首轮失败）+ `failed-only` 默认开启**：
  - `TestCommand` `exit-2` 缺类重试分支提取 `summary.get("missingClasses")`：当其为非空真子集时**仅执行缺失类**，并与首轮计数（`tests+t2`、`failed+f2`、`skipped+sk2`）及失败明细（`failedEntries`/`output`）合并，仅当 `fork.exitCode() == 0 && totalFailed == 0 && totalTests > 0` 时返回 `EXIT_OK`（绝不因次轮全绿掩盖首轮失败）；无缺失清单时回退全量重试；
  - `TestConfig` 新增 `moduleRerunMode`（默认 `"failed-only"`，优先读 `-Dnop.ib.moduleRerunMode`，其次读 `nop-ib.config.json` `test.moduleRerunMode`，合法值 `"failed-only" | "full"`，非法值显式 warning 回退默认）；`TestCommand` 消费 `cfg.moduleRerunMode`，在 `failed-only` 子集调用传入 `"rerun"` logTag，并在子集复现失败时将 `subset.summary().get("forkLog")` 合入 `fork.summary()` 透出至 `TestRun.forkLog`。
- [x] **G4c（Feature）轻量 `--fail-fast`（默认关闭，严格零假绿）**：
  - `NopIbMain` 解析 `--fail-fast`（默认 `false`）并透传至 `TestCommand.test`（保留全部旧重载）；
  - `JUnitWorkerPool.run(classes, failFast)`（保留 1 参 `run(classes)` 委托 `false`）支持首个失败类后置位 `stopEarly`、跳过未开始类，并在 summary 写入 `failFast: true`、`partial: true`、`unrunClasses`；
  - 当 `failFast == true && Boolean.TRUE.equals(fork.summary().get("partial"))` 时：**禁止触发全模块差分重跑**、附显式 warning、保持 `run.partial = true` 与 `run.exitCode = EXIT_FAILED`（1）；`runModuleMaybeCached` 增加 `!run.partial` 硬门，**绝不缓存任何 partial 结果**；
  - 在 `TestCommand` 固化 `static final CompileFn DEFAULT_COMPILE_FN` 与 `static final ModuleRunFn DEFAULT_MODULE_RUN_FN` 常量（`ModuleRunFn` 新增 11 参 `default` 重载供默认实现透传 `failFast`，保留 10 参 SAM 接口完全兼容 lambda 桩；同步将 `TestAutoCompileBeforeTest.java:91` 与 `TestPlanScopeParallelDispatch.java:55` 的 `@AfterEach` 还原改为引用上述常量）；在 `-pl` 与 plan-scope 并行调度中支持 `failFast` 早停未开始模块，对被跳过的未跑模块绝不误报为任务崩溃，而是显式输出 `partial: true`、`failFast: true`、`unrunModules: [...]` 并返回 `EXIT_FAILED`（1）。
- [x] **G4d（Fix）精简结构化 `failures` / `diagnostics` JSON 载荷与长度上限（同时保留完整文件日志）**：
  - `TestCommand.TestRun` 保存结构化 `failedEntries`、`forkLog`、`partial`、`failFast`、`unrunClasses`；`RerunFailedStore` 优先读取 `run.failedEntries` 中的 `class` 字段（保留 `run.output` 正则作为旧路径兼容兜底）；
  - `RunLog` 新增 3 参 `module(Map<String, Object> report, String humanLine, String fullFailedDetail)`（保留既有 2 参重载兼容 `TestRunLog`），确保落盘 `_tmp/nop-ib/<cmd>-<ts>.log` 永远记录未截断的完整 `fullFailedDetail`；
  - `TestReporter.report` 在存在失败条目时输出精简结构化 `failures` 数组：每项 `{module, class, method, type, message(≤500 字符), topStackFrames(≤8 帧，优先过滤 `org.junit.`/`java.lang.reflect.`/`jdk.internal.` 等框架帧，全为框架帧时保留前 8 帧)}`；单模块最多内联 **20 条**（超限时置 `failuresTruncated: true`、`failuresTotal: N`），附带 `forkLog`（若有）与 `logFile`（来自 `RunLog`）；JSON 中的 `failedDetail` 截断至 ≤8KB 并附完整日志路径提示；
  - `CompileCommand` 提取共享 `truncateDiagnostics` 辅助，统一应用于空计划分支（`:328`）与正常编译分支（`:400-402`）：JSON 内联每模块上限 **30 条**，超限时附 `diagnosticsTruncated: true`、`diagnosticsTotal` 与 `logFile` 路径；`emitDiagnostics` 仍将 100% 完整诊断写入 `RunLog` 与 stderr。
- [x] **G4e（Fix）安全消除 `model-stale` 下 `test`/`check` 双重 Maven 委托**：
  - 跳过冗余前置编译的判断严格置于 `TestCommand.java:273` 的 `else` 分支内（空变更仍走 `compiled: "skipped"`，绝不伪报 `compiled: true`），且仅在全部条件满足时生效：`staleReason != null && !"fail".equals(onFallback) && !rerunFailed && explicitClasses.isEmpty() && !pendingRecovery && compileFn == DEFAULT_COMPILE_FN && (plModules == null || paths == null || paths.isEmpty())`，且若为 `-pl` 分支则要求 `plModules` 全部存在且无 `modelSkipped`（无 `skipTests=true` 或缺失 `testSourceDir` 的纯 main 模块）；
  - 修复 plan-scope `model-stale` 回退模块收集（`:532-534`），对齐 `CompileCommand:244-258` 收集全部受影响 `.java` 所属模块（去重）；若无所属模块（如根 `pom.xml`）则直接委托 `"test -q -T 1C"` 并在汇总 `surefireReportsSummary` 时传入全仓 `model.getModules()` ID 列表（防 `run=0` 丢失统计），不抛 `NopIbException`；
  - 裸命令跳过前置编译时保留 `SourceSnapshot` 引用，在单次 `mvn test` 成功（`exit == 0`）后调用 `snapshot.save()` 保证快照收敛。
- [x] **Proof（回归测试）**：新增 `TestFeedbackPerfAndWindowsFixes` 覆盖：(1) Windows 反斜杠 classpath 下 `detectArtifactVersion`/`locateArtifactJar`/`findClasspathJar` 正确解析且无后缀误配；(2) `exit-2` 仅重跑缺失类、合并两轮计数，且首轮有失败时次轮全绿仍保持 `EXIT_FAILED`；(3) `TestConfig.moduleRerunMode` 默认 `failed-only`、配置文件/系统属性切 `full`、非法值告警；(4) `--fail-fast` 首个失败后早停、不触发全量重跑、不写缓存、输出 `partial:true`/`failFast:true`/exit `1`、并行模块早停上报 `unrunModules`；(5) `TestReporter` 精简 `failures`、`topStackFrames` 过滤框架帧、>20 条截断、`failedDetail` ≤8KB 截断而 `RunLog` 保留完整内容；(6) `CompileCommand` 空计划与正常编译双分支 >30 条诊断截断且 `RunLog` 留全量；(7) `model-stale` 单次 Maven 委托不重复跑 `compile test-compile`、多模块/根 pom 变更不崩、`skipTests`/无测模块不跳过预编译、成功后收敛快照。

Exit Criteria:

- [x] Phase 3 全部新增测试以及既有的 `TestAutoCompileBeforeTest`、`TestPlanScopeParallelDispatch`、`TestRunLog`、`TestNopIbEndToEnd`、`TestJUnitWorkerPool`、`TestExcludedTagFilter`、`TestIncludedTagFilter` 全部通过。
- [x] **端到端验证**：在本机 Windows 环境下，`TestJUnitWorkerPool` 与 `TestNopIbEndToEnd` 实际走通 fast-path `junit-fork`（不再报 `junit-platform-launcher jar unavailable`）。
- [x] **接线验证**：`NopIbMain --fail-fast` → `TestCommand` → `JUnitWorkerPool` → `TestReporter` 全链连通；`TestConfig.moduleRerunMode` 被 `TestCommand` 实际消费；`RerunFailedStore` 消费结构化 `failedEntries`。
- [x] **无静默跳过**：非法 `moduleRerunMode` 输出明确 warning；`--fail-fast` 早停必显式输出 `partial:true`、禁缓存且失败必返回 exit `1`；截断载荷必带 `Truncated:true` 与完整日志路径。
- [x] No owner-doc update required in Phase 3（文档统一于 Phase 4 同步）。
- [x] `ai-dev/logs/2026/12-03.md` 记录 Phase 3 关键事实与验证结果。

---

### Phase 4 - 规范性文档瘦身、SSOT 收敛、全量验证与收口（G5）

Status: completed
Targets: `ai-dev/design/nop-incremental-build/{05-nop-ib-engine-design,07-service-mode-design,README}.md`, `docs-for-ai/02-core-guides/incremental-build.md`, `nop-tools/nop-ib/bin/README.md`, `ai-dev/logs/2026/12-03.md`

- Item Types: `Fix | Proof`

- [x] **G5a（Fix）重整 `05-nop-ib-engine-design.md` 为干净规范性契约**（完整保留 `plan 42` 已暂存的 `pending-compile-impact.json` 与内部回退契约段）：
  - 彻底清空 §3、§7.3、§9（`clean`）、§13 全部 `.mvn/build.lock` / `mvnq` 残留，写明单宿主多项目 HTTP 服务 + per-worktree lane 并发模型（链接 `07` 为 SSOT）与退出码 `75`（Maven 委托超时）；
  - 收敛 `IB-D8` 与 `§7.2` 为二元结构（快路径 `junit-fork` worker 池 + 兜底合并 `mvn -pl ... -T 1C test`），移除过期两阶段过渡叙事；
  - 移除 `IB-D11`/`§6.6` 的 JaCoCo 动态覆盖规划，将其连同 5 条「明确不做」防膨胀红线写入 `§12` 拒绝清单；
  - 同步 `§5.2`（resource filtering 白名单两分法）、`§6.3`（跨模块内联常量走 Level-1 模块反向闭包）、`§6.4`（同模块 ASM 父类/接口多态选测边，不用于编译传播）、`§7.3`（`StandardJavaFileManager` 每轮新建并 `finally` 关闭，禁止跨轮复用）、`§8`（上游 `classesDigest` + 资源 + `test-jar` + 外部 SNAPSHOT jar 指纹，全部状态文件原子写盘）、`§9`（补齐 `IB-D12` 命令表、`--fail-fast`、精简 `failures`/`diagnostics` 契约）；
  - 删除已决 `§14`（`IB-G1..G6`）与文末时效性 `wave7` 实验节及正文中的日期/波次演进注释（严格遵守 `truth-and-precedence.md` 规范性文档约束）。
- [x] **G5b（Fix）消除关联文档矛盾并同步用户手册**：
  - 清理 `07-service-mode-design.md:7,25,44,54,97,99`（移除全部 `.mvn/build.lock`/锁纪律残留，`:25` 白名单补 `explain`）与 `ai-dev/design/nop-incremental-build/README.md:26,28,58`（移除 `.mvn/build.lock`/锁纪律与过期 `IB-G1/IB-G5` 标注）；
  - 更新 `docs-for-ai/02-core-guides/incremental-build.md` 与 `nop-tools/nop-ib/bin/README.md`：同步同模块多态选测、SNAPSHOT/`test-jar` 缓存指纹、`--fail-fast`、`failed-only` 默认与 `test.moduleRerunMode` 配置、精简 `failures`/`diagnostics` 载荷、状态文件原子落盘、`explain` HTTP 白名单。
- [x] **Proof（门禁与实机全量验证）**：
  - 对 `ai-dev/design/nop-incremental-build/{05,07,README}.md` 执行一致性 grep（确认零 `.mvn/build.lock` 误留、零「待裁 IB-G」残留、零 `wave7` 时效节）；
  - 运行 `node ai-dev/tools/check-doc-links.mjs --strict` 确认本计划触及的全部文档 0 broken links / 0 warnings；
  - 运行 `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 确认退出码 0；
  - 通过 `nop-ib` HTTP 服务运行 `nop-tools/nop-ib` 22 个测试类联合回归，确认全部通过并记录完整验证命令与结果至 `ai-dev/logs/2026/12-03.md`。

Exit Criteria:

- [x] `05`/`07`/`README` 与 `docs-for-ai/02-core-guides/incremental-build.md`、`nop-tools/nop-ib/bin/README.md` 全部与 live 代码一致，无 `.mvn/build.lock` 契约冲突或时效性演进残留，且保留 `plan 42` 已有契约段。
- [x] `check-doc-links.mjs --strict` 对所有触及文档 0 error / 0 warning；`scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 退出码 0。
- [x] 经 `nop-ib` 服务验证全部受影响测试通过且无回归。
- [x] **No new test required in Phase 4**：本阶段为文档收敛与全量门禁复核，新增行为测试已在 Phase 1–3 完成。
- [x] `ai-dev/logs/2026/12-03.md` 记录完整执行摘要、偏差、验证输出与 doc-sync 裁定。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] Phase 1–4 全部 `completed`，所有 checklist 均已勾选 `[x]`
- [x] 所有 in-scope confirmed live defects（G1–G5）均已修复，不存在被静默降级至 deferred / follow-up 的 live defect 或 contract drift
- [x] 全部新增与既有 focused verification 通过，且本机 Windows `junit-fork` 快路径端到端验证通过
- [x] 受影响的规范性与用户文档已同步至 live baseline，且 `node ai-dev/tools/check-doc-links.mjs --strict` 对本计划触及文档 0 error
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 退出码 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2601-nop-ib-feedback-closure.md --strict` 退出码 0
- [x] 独立子 agent closure audit（fresh session）已完成并将完整证据写入 `## Closure` 段落
- [x] **Anti-Hollow Check**：closure audit 已验证（a）G1–G4 全部组件调用链在运行时真实连通，（b）无空方法体/静默跳过/no-op 作为正常实现
- [x] 代码风格核对通过（imports 分组 `io.nop.*` → `jakarta.*/javax.*` → third-party → `java.*`，无裸 `RuntimeException`，英文错误消息）

## Deferred But Adjudicated

### `status`/`plan` 绕过 `ProjectQueue` 独立读写并发通道

- Classification: `optimization candidate`
- Why Not Blocking Closure: 观测与状态查询已有完全非阻塞的 HTTP 端点（`/v1/health`、`/v1/queue`、`/v1/jobs`、`/v1/job/{id}`，`DF-14` 已与长等待解耦）；`/v1/run` 统一经单项目 lane 保证了与 `compile`/`model refresh` 及引擎驱逐的一致性，并保持既有服务单测契约完整。
- Successor Required: `no`

### `EXIT_LOCK_TIMEOUT` 彻底删除旧常量名

- Classification: `watch-only residual`
- Why Not Blocking Closure: Phase 2 新增规范名 `EXIT_MAVEN_TIMEOUT = 75` 并保留 `@Deprecated EXIT_LOCK_TIMEOUT` 别名，语义与文档已完全对齐，避免无谓破坏外部引用与历史测试。
- Successor Required: `no`

## Non-Blocking Follow-ups

- 如后续在 Windows 真机上需通过 `~/nop-ib` 分发运行，可执行 `nop-tools/nop-ib/bin/package-ib.sh` 重打包并重启本地服务。

## Closure

Status Note: 全部 4 个 Phase（G1–G5）已落地并经独立 fresh-session closure audit 核验通过（APPROVE-CLOSURE）：22 个测试类联合回归 104/104 全绿（含实机 Windows `junit-fork` 端到端），门禁脚本全部 exit 0，触及文档 0 断链，无 in-scope live defect 被降级，可正式关闭。
Completed: 2026-12-03

Closure Audit Evidence:

- Reviewer / Agent: 独立 Closure Auditor（fresh session，逐 Phase 抽查 live 代码证据）
- Evidence:
  - **Phase 1（G1, G2a, G2b）: PASS** — `ClassInfo.getInterfaces`（ifaces 持久化 + owner 失效回调）、`UnitIndex.FORMAT_VERSION="3"` + `fromMap` 缺失版本置 null 且经 `put` 注册、`UnitIndexStore.loadOrNullOnFormatMismatch`（旧格式告警降级）、`ScopePlanner.expandPolymorphicTriggers`（环保护 BFS + `java.*` 过滤 + 上游缺索引保守纳入）；`TestCacheStore.fingerprint` 仓内非 `test-jar` 跳过磁盘查验、外部 `-SNAPSHOT`/`test-jar` 经 `resolveExternalJar` 缓存哈希；`IncrementalCompileExecutor` 常量收紧（`constsChanged` 才置 conservative）+ `isResourceFilteringUnsupported` 跳过对账；测试证据：`TestPolymorphicTestSelection` 5/5、`TestTestCacheStore` 14/14、`TestUnitIndexer` 7/7、`TestCrossModuleTestImpact` 2/2。
  - **Phase 2（G3a–G3c）: PASS** — `AtomicFiles.writeString`（ATOMIC_MOVE + 有界重试 + 仅 `AtomicMoveNotSupportedException` 降级）接线 7/7 写入点（grep 证据）；`ServiceCore.ALLOWED_CMDS` 含 `explain` + `/v1/help` 同步；`EXIT_MAVEN_TIMEOUT = 75`（`IbRuntimeConstants`/`Commands`/`MavenFallback`，`@Deprecated EXIT_LOCK_TIMEOUT` 别名）；`CompileCommand` mvnq 文案清除；测试证据：`TestAtomicFiles` 3/3（含并发写与 `explain` HTTP 端到端）。
  - **Phase 3（G4a–G4e）: PASS** — `JUnitWorkerPool.run(classes, failFast)` 早停 + `unrunClasses`/`partial`/`failFast` summary；`TestCommand.mergeExit2Retry` 保留首轮失败（`totalF == 0` 才 EXIT_OK）；`DEFAULT_COMPILE_FN`/`DEFAULT_MODULE_RUN_FN` 常量判等且 `TestAutoCompileBeforeTest`/`TestPlanScopeParallelDispatch` 还原点已改引用常量；`TestReporter` ≤20 failures/≤8 帧/≤8KB detail + `RunLog.module` 3 参全量保留；`CompileCommand.putBoundedDiagnostics` ≤30 条双分支；G4e 折叠分支含全部守卫且全仓回退传全仓 ID；测试证据：`TestFeedbackPerfAndWindowsFixes` 6/6、`TestJUnitWorkerPool` 4/4、`TestNopIbEndToEnd` 1/1（实机 Windows junit-fork）、`TestAutoCompileBeforeTest` 9/9、`TestPlanScopeParallelDispatch` 4/4、`TestExcludedTagFilter`/`TestIncludedTagFilter` 1/1。
  - **Phase 4（G5a, G5b）: PASS** — `05` 全文重整（grep 零 `.mvn/build.lock`/`mvnq`/`IB-G`/`wave7` 残留，§12 拒绝红线除外；保留 plan 42 `pending-compile-impact.json` 契约段）；`07`/`README`/`docs-for-ai/02-core-guides/incremental-build.md`/`bin/README.md` 同步至 live。
  - **Anti-Hollow Check: PASS** — `NopIbMain --fail-fast → TestCommand → JUnitWorkerPool → TestReporter`、`UnitIndexer.visit → ClassInfo.interfaces → ScopePlanner.selectTests`、`TestCacheStore.fingerprint → UnitIndex.classesDigest / ClasspathMaterializer.resolveExternalJar` 调用链逐跳连通（并由 `TestNopIbEndToEnd` 运行时验证）；`scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 扫描 65 文件 0 Total（exit 0）。
  - **门禁**：22 测试类联合回归 **104/104（0 failures / 0 errors）**；`check-doc-links.mjs --strict` 对触及 8 份文档 0 断链（仓内其余 10 error 均位于未触及的 `nop-deepwiki`/`deepwiki/nop-task`/`source-anchors`/`truth-and-precedence` 既有基线）；`check-plan-checklist.mjs --strict` Passed 1 / Failed 0；`grep "new RuntimeException"` 0 命中。
  - **陈旧 surefire 报告裁定**：`target/surefire-reports/` 下 13 份红色 `.txt`（`TestCompileScopeExpansion`、`TestMavenFallbackSelection` 等）为本轮改动前混合运行的历史残留（本轮 22 类 sweep 覆盖的全部现存测试均为 0 failures / 0 errors，含上述类的最新绿色报告时间戳晚于红色残留）；surefire 报告目录按次累积不清理，红色残留不代表当前基线。
  - **Deferred 项分类检查**：`status/plan` 绕过 lane（观测面已有非阻塞端点，lane 一致性为正确性前提）与 `EXIT_LOCK_TIMEOUT` 全删（别名兼容外部引用）均为 non-blocking 优化/watch-only，无 in-scope live defect 被降级。

Follow-up:

- 如需在 Windows 真机经 `~/nop-ib` 分发验证新行为，执行 `nop-tools/nop-ib/bin/package-ib.sh` 重打包并重启本地服务（Non-Blocking，见上文）。
