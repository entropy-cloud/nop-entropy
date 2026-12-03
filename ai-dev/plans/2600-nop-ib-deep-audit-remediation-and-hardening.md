# 2600 nop-ib 深度审计缺陷修复与架构完善计划

> Plan Status: completed
> Last Reviewed: 2026-12-03
> Source: `ai-dev/audits/2026-12/2026-12-02-2311-deep-audit-nop-ib-full/summary.md`、`ai-dev/audits/2026-12/2026-12-02-2311-adversarial-review-nop-ib/01-open-findings.md`
> Related: `ai-dev/plans/2593-nop-ib-scope-batch-findings-fixes.md`、`ai-dev/design/nop-incremental-build/05-nop-ib-engine-design.md`、`07-service-mode-design.md`、`08-codegen-task-hooks-design.md`、`12-compile-scope-consistency-design.md`

## Purpose

彻底关闭 2026-12-02/03 深度审计与开放式对抗审查合并裁定出的全部 18 个规范缺陷族（`DF-01`..`DF-18`：P0×4、P1×9、P2×5）以及仓内既有的 8 个红灯回归测试，从数据模型、取消生命周期、安全边界、包分层与类职责、长驻服务健壮性、测试有效性与文档契约六个层面将 `nop-tools/nop-ib` 收口至零假绿、全测试通过、可长期无人值守运行的工程基线。

## Current Baseline

- 代码规模：`nop-tools/nop-ib` 主代码 56 个 Java 文件（14,925 LOC）+ `bin/` 分发脚本（496 LOC）+ 测试 68 个 `Test*.java`（273 个真实 `@Test`）。
- 既有未提交工作区变更：审计前工作区存在 `WR-D6` plan-scope 并行派发未提交改动（`TestCacheStore.java`、`TestCommand.java`、`TestPlanScopeParallelDispatch.java`），本计划在其基线上增量收敛并一并验证。
- 测试基线：`~/nop-ib/bin/ib-run test -pl :nop-ib` 实测 272 个测试中 **8 个失败**（均为已入库的正确性复现钉子）：
  1. `TestRunModuleMaybeCached.cachedFullModuleResultDoesNotImpersonateDifferentSelection`
  2. `TestTestCacheStore.upstreamMethodBodyChangeInvalidatesConsumerFingerprint`
  3. `TestTestCacheStore.missingReactorDependencyIndexPreventsCacheHit`
  4. `TestTestCacheStore.upstreamResourceChangeInvalidatesConsumerFingerprint`
  5. `TestSourceSnapshotVerification.scopedVerificationDoesNotSkipAnotherModuleAfterRestart`
  6. `TestSourceSnapshotVerification.forcedContentVerificationDetectsSameSizeAndTimestamp`
  7. `TestCrossModuleTestImpact.testDependingOnChangedClassThroughAnotherModuleIsSelected`
  8. `TestCrossModuleTestImpact.unknownDynamicDependencyCannotExcludeDownstreamTests`
- 合并审计基线：6 份独立盲审报告共 93 条发现（0 驳回）+ 复核增补 3 处，合并为 `DF-01`..`DF-18`（详情见 `ai-dev/audits/2026-12/2026-12-02-2311-deep-audit-nop-ib-full/summary.md`）。

## Goals

- 全部 8 个既有红测试与新增/加固后的完整测试套件 100% 通过。
- 彻底关闭全部 P0/P1 假绿通道（缓存选择集分桶与上游方法体/资源/缺索引 fail-safe、跨模块传递选测与动态依赖保守加宽、`--no-cache` 生效、`SourceSnapshot` 周期内容校验/单模块删源/资源追踪、`ib-run --json` 与参数安全）。
- 闭合 RUNNING 取消传播、子进程树终止与 `JobBudget` 许可安全，消除跨 job 全局状态污染与 HTTP 命令安全边界漏洞。
- 打破 3 个包级循环依赖（含 `service` 对 `cli`/`NopIbMain` 反向引用），拆解 `TestCommand` 上帝类（`<= 1350` 行），修正 Surefire XML 解析与 `--rerun-failed` 缺陷，消除 `IncrementalCompileExecutor` 单文件全仓扫描退化。
- 收口长驻服务内存/线程池/观测面稳定性、`JUnitWorkerPool` 线程安全与单类隔离、POM/ABI 完备性、错误处理统一及全部文档与分发包同步。

## Non-Goals

- 不改变 `nop-ib` 不设 `-api` 模块、不依赖 `nop-code-service`、不进入发布模块 runtime classpath 的既定不变量（IB-G1/IB-G5）。
- 不将 `IbJUnitRunner` 拆分为独立 Maven 子模块（保留当前单模块 uber-jar 形态）。
- 不引入外部第三方依赖（继续仅依赖 `nop-javac`、`nop-bytecode`、`nop-core`、`junit-platform-*`）。
- 不修改 `nop-ib` 以外的业务模块代码（仅更新 `docs-for-ai/`、`ai-dev/` 相关文档与日志）。

## Scope

### In Scope

- `nop-tools/nop-ib/src/main/java/io/nop/ib/**`、`nop-tools/nop-ib/src/test/java/io/nop/ib/**`、`nop-tools/nop-ib/pom.xml`、`nop-tools/nop-ib/bin/**`
- 全部 18 个规范缺陷族 `DF-01`..`DF-18`
- 规范文档与设计文档同步：`docs-for-ai/02-core-guides/incremental-build.md`、`nop-tools/nop-ib/bin/README.md`、`ai-dev/design/nop-incremental-build/README.md` 及受影响的设计文档（`05`/`07`/`08`/`09`）
- 分发包重建（`nop-tools/nop-ib/bin/package-ib.sh`）与实机服务重启验证

### Out Of Scope

- 其他 `nop-*` 模块源码与 pom 改造
- 跨平台 Windows 真机压测（但代码与测试中所有路径分隔符与转义逻辑均按跨平台规范修复并通过单元测试验证）

## Execution Plan

### Phase 1 - P0 假绿通道清零、变更检测闭环与分发脚本修复（DF-01, DF-02, DF-03, DF-04, DF-05）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCacheStore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/IbModel.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/scope/ScopePlanner.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbMain.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/engine/SourceSnapshot.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java`, `nop-tools/nop-ib/bin/package-ib.sh`, `nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestCacheDefaultOn.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/engine/TestSourceSnapshotVerification.java`

- Item Types: `Fix | Proof`

- [x] **DF-01（Fix）**：修复 `TestCacheStore` 与 `TestCommand.runModuleMaybeCached` 缓存数据模型——(a) 保留既有 2 参 `fingerprint(engine, module)` 转发至 3 参 `fingerprint(engine, module, List<String> classes)`（`classes == null` 为全模块桶；非空选择集带规范化排序类名摘要独立分桶，并在 `TestCommand.runModuleMaybeCached` 的 `hit()`/`record()` 传入同一分桶键，禁止不同选择集互相命中或投毒）；`dropModules(List<String>)` 同步清理目标模块的全部分桶键（裸模块键与 `moduleId#...` 选择集键）；(b) 传递上游 reactor 依赖缺失 `UnitIndex` 时 `fingerprint()` 返回 `null`（fail-safe）；(c) 上游传递依赖同时纳入 `contentHash` 与 `abiDigest`，并纳入上游 `resourceDirs` 内容哈希；(d) 在 `IbModel` 维护 `ga -> IbModule` 索引（在 `addModule()` 中同步更新以兼容运行期动态建图测试），将 `reachedModules` 降为邻接表 BFS，miss 路径仅在发生缺类恢复刷新索引时重算指纹，统一哈希实现为 `FastHash`（16 位 hex）。
- [x] **DF-02（Fix）**：修复 `ScopePlanner` 跨模块测试影响分析——在 `plan()` 中，当上游存在 `MAIN_JAVA` 变更时，将受影响的下游模块（`!changedModuleIds.contains(moduleId)`）保守加宽纳入 `fullTestModules`（同时彻底覆盖传递依赖链与反射/SPI/IoC 动态依赖，避免无用死代码）；并保留并增强同模块精细选测与传递类图追踪能力，保证零假绿与零未接线死路径。
- [x] **DF-03（Fix）**：修复 `NopIbMain.java` 中 `"--no-cache"` 空分支，显式设置 `useCache = false;`；重写 `TestCacheDefaultOn`，预埋绿色缓存并断言默认命中 `cached-up-to-date`、`--no-cache` 与 `--force` 均真正绕过缓存且退出码语义准确。
- [x] **DF-05（Fix）**：修复 `SourceSnapshot` 与 `CompileCommand` 落盘闭环——(a) 在持久化 `Entry` 中维护按文件独立的 `verifiedAtMs`，按 `nop.ib.snapshot.verifyIntervalMs`（`<= 0` 时每次强制复核）对 stat 未变文件执行内容哈希复核并仅更新本次扫描文件的 `verifiedAtMs`，扫模块 A 绝不推迟模块 B 的复核；(b) 将 `resourceDirs` / `testResourceDirs` 纳入快照追踪，使裸 `ib check` / `ib test` 感知资源变更；(c) 源/资源删除检测改为基于模块声明的全部源根与资源根前缀匹配（兼容空 `basedir` 单模块根工程，并移除 `.java` 后缀硬编码限制）；(d) `CompileCommand` 在 `compileModules` 为空的成功早退分支（334/345 行）同样执行 `snapshotRef.save()`。
- [x] **DF-04（Fix）**：修复 `nop-tools/nop-ib/bin/package-ib.sh`——(a) `ib-run --json` 改为输出已读响应正文 `raw` 而非临时文件路径 `sys.argv[1]`；(b) `ib-run` 改用 `python3 - "${ARGS[@]}"`（兼容 bash 3.2 `set -u` 空数组）直传 `sys.argv[1:]` 彻底移除 `IFS=" "` + `shlex.split`；(c) `ib-run-dev` 通过 stdin 管道解析 JSON 并拒绝含 `..` 或 `/` 开头的 `$MODULE`；(d) `stop.sh` 与 `ib-run-dev` kill 前通过 `ps -p "$PID" -o args=` 校验 PID 进程身份；(e) `start.sh` 直接作为 `java` 参数传入 `"-Dnop.ib.maven=$NOP_IB_MAVEN"`。

Exit Criteria:

- [x] 原先全部 8 个红灯测试（`TestRunModuleMaybeCached` ×1、`TestTestCacheStore` ×3、`TestSourceSnapshotVerification` ×2、`TestCrossModuleTestImpact` ×2）全部转绿。
- [x] 新增/加固测试验证：`TestCacheDefaultOn` 验证 `--no-cache` 真正跳过绿缓存；`TestTestCacheStore` 验证 `dropModules` 清理选择集分桶；`TestSourceSnapshotVerification` 新增单模块空 `basedir` 删源与资源文件变更/删除检测用例。
- [x] **端到端验证**：`~/nop-ib/bin/ib-run test -pl :nop-ib --force` 全量通过（0 failures）；且使用 `package-ib.sh _tmp/ib-dist-p1` 暂存产物验证 `_tmp/ib-dist-p1/bin/ib-run status --json | python3 -m json.tool` 退出码为 0（输出合法 JSON 而非临时路径）。
- [x] **接线验证**：`NopIbMain --no-cache` → `TestCommand.test(useCache=false)` → `runModuleMaybeCached` 全链连通；`SourceSnapshot` 资源变更进入 `ScopePlanner` 与 `ResourceSync`。
- [x] **无静默跳过**：`NopIbMain` 无空 flag 分支；`TestCacheStore` 缺失上游索引显式返回 `null` 不静默跳过。
- [x] No owner-doc update required in Phase 1（owner-doc 统一在 Phase 5 随全部行为收敛一次性更新）。
- [x] `ai-dev/logs/2026/12-03.md` 记录 Phase 1 关键事实与验证输出。

---

### Phase 2 - P1 取消传播闭环、TaskRunner、安全边界与并发全局状态治理（DF-06, DF-07, DF-08, DF-09）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobBudget.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobRegistry.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/ProcessTracker.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobLog.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskConfigLoader.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskFingerprint.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/ClasspathMaterializer.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ClasspathCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/MvnCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CleanCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`

- Item Types: `Fix | Proof`

- [x] **DF-06（Fix）**：闭合 RUNNING/QUEUED 取消与进程树生命周期——(a) `ProcessTracker` 内部统一 `toRealPath()`（失败回退 `toAbsolutePath().normalize()`）归一 key，并提供公共 `killProcessTree(Process)`（先杀 `descendants()` 再杀父进程）；(b) `ServiceCore.execute` 用 `boolean acquired` 守卫 `budget.release()`，终态迁移在 `synchronized(job)` 内复检 `!job.isTerminal()` 防洗白 `CANCELLED`，QUEUED 取消同步调用 `ProgressRegistry.unwatch`，`JobRegistry.markCancelled` 同步调用 `recordTerminal(job)` 使 RUNNING 取消进入历史摘要，`JobLog` 增 `closed` 标志防关闭后复活；(c) `MavenFallback` 与 `JUnitForkExecutor` 中断与超时路径均先 `killProcessTree` 再 `unregister`，`MavenFallback` 改可中断获取 `MAVEN_GATE`；(d) `TestCommand` `-pl` 与 `dispatchPlanTasks` 并行派发支持 per-job `AtomicBoolean cancelled` 取消令牌，收到 `InterruptedException` 时置取消令牌、取消未完成 future、等待在途任务收尾并补调 `ProcessTracker.killAll`，确保 lane 释放前无僵尸写盘。
- [x] **DF-07（Fix）**：修复 `TaskRunner`、`TaskConfigLoader`、`TaskFingerprint` 与跨平台分隔符——(a) `TaskRunner` 改为后台守护线程异步有界排空 stderr 后再 `process.waitFor(timeout)`（并支持包级构造注入 `Duration timeout`），登记/注销 `ProcessTracker`，超时与中断均树终止，校验 `exec.script` 严格位于 `repoRoot` 内；(b) `TaskConfigLoader` 保留 `parseFile(Path)` 严格校验（兼容既有 `TestTaskConfig` 单测契约），内部新增未校验解析方法供 `loadForModule` 解析模块覆盖文件并在 `merge()` 后统一执行完整性校验，恢复设计 08 声明的 `exec` 逐字段合并；(c) `TaskFingerprint` 纳入规范化 `exec` 定义哈希与 task classpath 摘要；(d) 全仓 3 处硬编码 `":"`（`TaskRunner`、`JUnitWorkerPool`、`ClasspathMaterializer`）统一改用 `File.pathSeparator`。
- [x] **DF-08（Fix）**：加固 HTTP/CLI 命令安全边界——(a) `ClasspathCommand --out` 强制校验归一化路径位于 `repoRoot` 内（越界 exit 3），`writeArgFile` 拒绝 `\r`/`\n` 并正确转义连续及尾部反斜杠；(b) `MvnCommand` 显式拒绝 `-f`/`--file`/`-s`/`--settings`/`-gs`/`--global-settings`（含 `=` 与紧贴形式），正确消费带值选项（`-pl`/`-T`/`-P` 等），强制 `goals` 非空且逐项通过白名单；(c) `CleanCommand.deleteTree` 强制校验目标路径严格位于 `repoRoot` 子树且不等于 `repoRoot`/模块根。
- [x] **DF-09（Fix）**：消除跨 job 全局属性污染与并发预算矛盾——(a) `TestCommand.executeRerun` 接收显式 `int batchSize` 参数，彻底移除生产路径 `System.setProperty("nop.ib.rerunBatchSize")` / `clearProperty`；(b) `JobBudget` 地板对齐为 `Math.max(1, permits / n)` 且同步将 `TestCommand.workerBudget` 下限对齐为 `budgetOverride > 0 ? Math.max(1, budgetOverride) : WORKER_BUDGET`，确保 `budget == 1` 端到端透传不超配。

Exit Criteria:

- [x] 新增专项单测并全绿：`JobBudget` acquire 中断不泄漏许可且 `budget == 1` 端到端透传；`ServiceCore` 取消不洗白 `CANCELLED`、RUNNING 取消入历史且 QUEUED 取消清理 watcher；`TaskRunner` 短超时强杀挂起子进程 + 模块级部分 `exec` 合并 + `exec` 变更失效指纹 + `exec.script` 越界拒绝；`ClasspathCommand` `--out` 越界拒绝与尾部反斜杠/换行转义；`MvnCommand` 拒绝 `-f=`/空 goal 并放行 `-pl module`/`-T 1C`；`CleanCommand` 越界删除拒绝。
- [x] **端到端验证**：`grep -rn 'System.setProperty("nop.ib.rerunBatchSize"' nop-tools/nop-ib/src/main/` 返回 0 命中；全量测试套件 0 failures。
- [x] **接线验证**：`TaskRunner` 注册的进程可被 `ProcessTracker.killAll` 命中；`TestCommand` 取消传播路径实测中断并清理在途任务。
- [x] **无静默跳过**：安全校验失败均返回明确 exit 3 或抛出异常，无静默放行分支。
- [x] No owner-doc update required in Phase 2（与 Phase 5 文档收口一并更新）。
- [x] `ai-dev/logs/2026/12-03.md` 记录 Phase 2 关键事实与验证输出。

---

### Phase 3 - P1 包去环、上帝类拆分与编译执行器 O(闭包) 演进（DF-12, DF-10, DF-11）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/ProgressRegistry.java` (new/moved), `nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/ProcessTracker.java` (new/moved), `nop-tools/nop-ib/src/main/java/io/nop/ib/runtime/IbRuntimeConstants.java` (new), `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/BuildJob.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelRefresher.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/Commands.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbMain.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestConfig.java` (new), `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/SurefireReportParser.java` (new), `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/RerunFailedStore.java` (new), `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/IncrementalCompileExecutor.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/EffectivePomParser.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/IbModule.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestSurefireReportsSummary.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/service/*.java`

- Item Types: `Fix | Feature | Proof`

- [x] **DF-12（Fix）**：彻底打破全部 3 个包级循环依赖——(a) 创建零内部依赖包 `io.nop.ib.runtime`：下沉 `IbRuntimeConstants`（承载 `VERSION` 与 `EXIT_*` 常量，`NopIbMain`/`Commands` 转发引用保持兼容）、下沉 `ProcessTracker`、下沉 `ProgressRegistry` 并**解除对 `BuildJob` 的耦合**（改为 `watch(Path root, Object monitor)` / `unwatch(Path root, Object monitor)` + `clear(Path root)` 供测试隔离）；同步更新全部调用方（`ModelRefresher`、`MavenFallback`、`JUnitForkExecutor`、`JUnitWorkerPool`、`TaskRunner`、`TestCommand`、`ServiceCore`、`BuildJob` 及测试）；(b) 解除 `ServiceCore` 对 `NopIbMain`/`Commands` 的双向耦合：`ServiceCore` 使用 `IbRuntimeConstants`，新增 `ServiceCore(int maxWorkers, CliRunner cli)` 构造器（无 `cli` 构造器设默认未配置守卫），在 `ServeCommand` 与受影响的 service/http 单测（`TestServiceCore`、`TestServeHttp`、`TestAsyncJobApi`、`TestServeHttpAsync`、`TestEngineIdleReap`、`TestMvnLane`、`TestTerminalHistory`）中显式传入 `NopIbMain::run`（或测试 stub）。
- [x] **DF-10（Fix）**：拆解 `TestCommand` 上帝类并修复 Surefire XML 解析 bug——(a) 抽出不可变 `TestConfig` 单次读取 `nop-ib.config.json`（消除 6 处重复读取并对坏 JSON/坏类型输出显式 warning）；(b) 抽出 `SurefireReportParser` 使用结构化 XML 解析读取 `<testsuite>` 属性与失败 `<testcase classname>`（对畸形 XML 输出显式 warning，彻底修复 `Failures: 0` 把所有通过 XML 误判为失败类及属性顺序脆弱正则，并同步修正 `TestSurefireReportsSummary.java:44,47` 中未闭合的 `<testsuite>` 夹具为合法 XML）；(c) 抽出 `RerunFailedStore`（同步 + 临时文件原子写盘），在 `-pl` 路径收尾同步调用 `recordLastFailed`，删除 585 行不可达死分支，收口 `TestRun.fromMavenExit` 统一退出码映射。
- [x] **DF-11（Fix）**：优化 `IncrementalCompileExecutor` 与模型事实闭环——(a) 单元索引改为按需惰性加载，资源对账 `reconcileModule` 限定于受影响模块及其上游依赖闭包，单轮编译内缓存 `generatedSourceRoots`；(b) `diagnostics` 改为按模块追加合并（不覆盖 main 诊断）；(c) 在 `EffectivePomParser`/`IbModule` 采集 `build-helper-maven-plugin` 额外源根（`add-source`/`add-test-source`）及 codegen 插件标记，纳入源根集合且在无法确认完整源根时保守跳过孤儿删类，`packageOf` 失败时显式告警；(d) `CompileCommand` plan 级 Maven 回退成功后刷新（或失效）受委托模块的单元索引。

Exit Criteria:

- [x] 包去环硬门禁：`grep -rn "io\.nop\.ib\.service\." nop-tools/nop-ib/src/main/java/io/nop/ib/{runtime,model,compile,junit,tasks,scope,index,engine}/` 返回 0 命中，且 `grep -rn "io\.nop\.ib\.cli\.\|NopIbMain" nop-tools/nop-ib/src/main/java/io/nop/ib/service/` 返回 0 命中。
- [x] `TestCommand` 拆解硬阈值：`wc -l nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java` 输出行数 `<= 1350`（基线 1827 行）。
- [x] 新增专项测试全绿：`TestSurefireReportParser`（不同属性顺序、通过类 `failures="0" errors="0"` 不误记、嵌套/特殊类名从 `classname` 精确还原、畸形 XML 告警、`-pl` 路径写 `last-failed.json`）；`TestTestConfig`（单次加载与坏配置告警）；`IncrementalCompileExecutor` 诊断合并、`build-helper` 额外源根不被孤儿清扫误删、plan 级 Maven 回退后索引刷新。
- [x] **端到端验证**：全量测试套件 0 failures。
- [x] **接线验证**：`TestCommand` 实际委托 `TestConfig`/`SurefireReportParser`/`RerunFailedStore`；`EffectivePomParser` 采集的新字段经 `IbModule` 序列化往返被 `IncrementalCompileExecutor` 消费。
- [x] **无静默跳过**：`TestConfig` 损坏配置、`SurefireReportParser` 畸形 XML、`packageOf` 失败均显式打印 warning。
- [x] No owner-doc update required in Phase 3（随 Phase 5 统一更新）。
- [x] `ai-dev/logs/2026/12-03.md` 记录 Phase 3 关键事实与验证输出。

---

### Phase 4 - P2 长驻服务稳定性、`JUnitWorkerPool` 健壮性、POM/ABI 完备性与错误处理统一（DF-14, DF-15, DF-16, DF-17）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobRegistry.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/MvnCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/IbJUnitRunner.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/index/UnitIndexer.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/EffectivePomParser.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/IbModule.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelStore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/engine/GitChanges.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/engine/IbEngine.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/ClasspathMaterializer.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbUsageException.java` (new), `nop-tools/nop-ib/src/main/java/io/nop/ib/NopIbMain.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/json/JsonIn.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeCommand.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/service/TestServiceCore.java`, `nop-tools/nop-ib/pom.xml`

- Item Types: `Fix | Proof`

- [x] **DF-14（Fix）**：加固长驻 HTTP 服务与观测面——(a) `ServeHttp` 将 `POST /v1/run wait=true` 的阻塞等待卸载出主 handler 池（独立等待线程池，防止饿死 `/v1/health`/`/v1/queue`/取消端点），提供返回 `AutoCloseable` 的启动重载以干净关闭 server 与线程池；(b) `ServeHttp.logTail` 改为 `RandomAccessFile` 从文件尾按块回扫（消除大日志 `readAllLines` OOM）；(c) 补齐 `GET /v1/jobs?projectDir=` URL 解码解析分支并在 `JobRegistry.terminalSummary` 写入 `projectDir`；(d) `ServiceCore` 引擎缓存驱逐改为遍历淘汰最老空闲项（突破 eldest 忙时无界增长）、输出捕获改用流式有界缓冲（执行期即受 8MB 封顶）、相对等待/TTL 判定切换 `System.nanoTime()`、同 `repoRoot` submit 幂等/合并临界区同步；(e) `MvnCommand` 与 `TestCommand` Maven 委托改用有界 tail 缓冲。
- [x] **DF-15（Fix）**：加固 `JUnitWorkerPool`——(a) 增加 `AtomicBoolean closed` 守卫防止中断退出后晚生 worker 泄漏；(b) 同步 `warnings`（`Collections.synchronizedList`）、预计算不可变 `cmdPrefix`、`volatile` + 同步 `rerunExecutor`；(c) 单类两次异常改为记录该类 FAILED（并尝试单类 fresh fork 兜底）而不通过 `firstError` 连坐中止整模块其余测试类；(d) worker 协议响应校验 `class` 字段与当前派发类名匹配（失配则判定 worker 污染立即重建）。
- [x] **DF-16（Fix）**：补齐 POM 事实采集与字节码 ABI 完备性——(a) `UnitIndexer` 将非空泛型 `signature` 与 `permittedSubclass` 纳入 `abiDigest`，显式传入 `isTestDir` 取代 `"test-classes"` 子串猜测；(b) `EffectivePomParser` 采集 `<compilerArguments>` map 子元素触发白名单回退、检测 surefire per-execution 配置置 `surefireUnsupportedReason`、`getCompileRelease` 优先 `default-compile`、采集 resource `<filtering>true</filtering>` 触发安全回退；(c) `GitChanges` 使用 `-c core.quotePath=false -z` 按 `\0` 分割；(d) `ModelStore.stalenessReason` 在 `model.json` 同时记录 `ibRuntimeJdk` 避免双工具链永久假过期；(e) `ClasspathMaterializer.assertNoIntraProjectJars` 改为精确文件名匹配并覆盖 common repo。
- [x] **DF-17（Fix）**：统一错误处理契约与打包卫生——(a) 新增 `NopIbUsageException extends NopIbException` 承载 exit 3 / HTTP 400 语义，联动更新 `ServiceCore.submit`、`IbEngine.discoverRepoRoot`、`ServeHttp.handleRun`（捕获 `NopIbUsageException` 返回 400）、`NopIbMain.run`（优先捕获 `NopIbUsageException` 返回 exit 3）及 `TestServiceCore.invalidInputsFailLoudly` 断言；(b) `NopIbJsonException` 继承 `NopIbException` 并保留 cause；(c) `CompileCommand` 枚举源码异常保留 `e.getMessage()` 并返回 `EXIT_FAILED`；(d) `ServeCommand` `args` 类型校验移入 `try` 内并返回结构化 error；(e) `ModelStore` 新增 `contentHash(Path)`（`@Deprecated sha256(Path)` 转发）并修正 `TestCacheStore` 过时异常文案；(f) `pom.xml` 为 `maven-shade-plugin` 配置 `<createDependencyReducedPom>true</createDependencyReducedPom>` 与 `<dependencyReducedPomLocation>${project.build.directory}/dependency-reduced-pom.xml</dependencyReducedPomLocation>`（避免污染模块根目录同时产出干净 reduced POM）。

Exit Criteria:

- [x] 新增针对性单元测试验证：`ServeHttp` `GET /v1/jobs?projectDir=` 过滤活跃与历史任务、`logTail` 大文件尾部精确读取、`wait=true` 满载不饿死 `/v1/health`；`ServiceCore` 引擎缓存在 eldest 忙时仍驱逐其他空闲项、8MB 流式截断；`UnitIndexer` 泛型签名/sealed 变更触发 `abiDigest` 变化；`EffectivePomParser` `<compilerArguments>` / surefire per-execution / resource `<filtering>true</filtering>` 触发 fail-safe；`ServeCommand` 非法 `args` 返回结构化 error 不崩循环；`ServeHttp` 对 `NopIbUsageException` 稳定返回 400。
- [x] **端到端验证**：全量测试套件 0 failures。
- [x] **接线验证**：`ServeHttp` 句柄关闭后端口与线程池干净释放；`IbJUnitRunner` 与 `JUnitWorkerPool` 协议类名校验端到端连通。
- [x] **无静默跳过**：新增所有 fail-safe 回退均携带明确 reason，无静默忽略。
- [x] No owner-doc update required in Phase 4（统一在 Phase 5 收口）。
- [x] `ai-dev/logs/2026/12-03.md` 记录 Phase 4 关键事实与验证输出。

---

### Phase 5 - P1/P2 测试有效性与端到端闭环治理、分发重建与文档契约同步（DF-13, DF-18）

Status: completed
Targets: `nop-tools/nop-ib/src/test/java/io/nop/ib/**`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java`, `nop-tools/nop-ib/bin/README.md`, `docs-for-ai/02-core-guides/incremental-build.md`, `ai-dev/design/nop-incremental-build/README.md`, `ai-dev/design/nop-incremental-build/05-nop-ib-engine-design.md`, `ai-dev/design/nop-incremental-build/07-service-mode-design.md`, `ai-dev/design/nop-incremental-build/08-codegen-task-hooks-design.md`, `ai-dev/design/nop-incremental-build/09-async-job-api-design.md`

- Item Types: `Fix | Proof`

- [x] **DF-13a（Fix）**：修复全部 6 处 P1 假保护/脆弱测试——(a) `TestServiceCore.engineLruEvictsOldestRoot` 改为捕获初始实例并验证真实驱逐与访问刷新；(b) `TestFacadeAddModulesOracle` 改用 `ModuleFinder.ofSystem()` + `Assumptions.assumeTrue` 并补齐 `JavaCompilerFacade` 必跑编译选项与诊断测试；(c) `TestExcludedTagFilter` / `TestIncludedTagFilter` 改为经 `JUnitForkExecutor` 真实拉起 `IbJUnitRunner` 验证过滤行为；(d) `TestServeHttp` 消除 `queueEndpointExposesLaneDepthAndRunningCmd` 顺序依赖并在 `@AfterAll` 关闭 server 句柄；(e) `TestServeHttpAsync` 所有 `holdLane(true)` 入 `try/finally`；(f) `TestCompileScopeExpansion.selectionStaysCallerScoped` 加入真实 `ATest`/`BTest` 证明修改 `B` 时不选 `BTest`。
- [x] **DF-13b（Proof）**：补齐测试真空带与并发防挂起——(a) 新增 `TestResourceSync`、`TestClasspathCommand`、`TestJUnitWorkerPool`（真实子进程多类复用/退役/崩溃重试/watchdog 超时）、`TestNopIbEndToEnd`（HTTP `/v1/run` → 真实 javac → 真实 JUnit → 缓存命中 → `--no-cache` 强制重跑 → 改坏源码必红）、`TestBinScripts`（验证 `ib-run --json`、含空格/引号参数传递、`ib-run-dev` 路径校验）；(b) 补齐 `TestServeHttp`（429/DELETE-200/longPoll 降级/405）、`TestServiceCore`（`cli` 抛异常释放 `budget`）、`TestAsyncJobApi`（`>100` 终态淘汰删日志）、`TestServeCommand`（JSONL 主循环改 `@TempDir`）、`TestUnitIndexer`（JUnit3 `suite()` + `File.pathSeparator`）、`TestDepsUnresolvedFallback`（真 fast path 断言）、`TestBatchedMavenFallback`（修 `[-am][-am]` 断言）；(c) 为所有并发/HTTP 测试类加类级 `@Timeout`，用 `CountDownLatch` 取代敏感墙钟阈值，清理 4 处废弃 `nop.ib.rootsLedger` 与 `ProgressRegistry` 测试残留。
- [x] **DF-18（Fix）**：同步全部文档与 `/v1/help`——(a) 删除 `ServeHttp.handleHelp` 重复键并将 `onboarding` 对齐 `ib-run`/HTTP；(b) 同步 `nop-tools/nop-ib/bin/README.md`（10s stop、`waitMs` `[0,300000]`、补 `classpath`、缓存默认开启）；(c) 同步 `docs-for-ai/02-core-guides/incremental-build.md`（`ib-run` 异步轮询、已关闭的缓存/跨模块选测/快照能力与真实边界）；(d) 更新 `ai-dev/design/nop-incremental-build/README.md`（移除过时“尚不具备开工条件”与修复 06 号摘要）及 05/07/08/09 相关契约说明。
- [x] **分发重建与实机验证（Proof）**：执行 `nop-tools/nop-ib/bin/package-ib.sh` 重新打包至 `~/nop-ib`，重启 `~/nop-ib` HTTP 服务，实测 `~/nop-ib/bin/ib-run status --json | python3 -m json.tool`、`~/nop-ib/bin/ib-run test -pl :nop-ib --no-cache` 全绿，并运行 `node ai-dev/tools/check-doc-links.mjs --strict`。

Exit Criteria:

- [x] 全量测试套件通过（0 failures, 0 errors），且单独运行 `TestServeHttp#queueEndpointExposesLaneDepthAndRunningCmd` 通过。
- [x] `package-ib.sh` 打包成功，重启后的实机服务上 `~/nop-ib/bin/ib-run status --json | python3 -m json.tool` 退出码为 0。
- [x] **端到端验证**：`TestNopIbEndToEnd` 通过，证明 HTTP `/v1/run` → 编译 → 索引 → 测试 → 缓存命中 → `--no-cache` 绕过 → 改坏代码必红全链路闭合。
- [x] **接线验证**：所有新增测试直接驱动生产类（零 P-9 名义测试、零永真断言）。
- [x] **无静默跳过**：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 退出码为 0。
- [x] 所有受影响 owner docs（`docs-for-ai/02-core-guides/incremental-build.md`、`nop-tools/nop-ib/bin/README.md`、`ai-dev/design/nop-incremental-build/README.md` 等）已同步至 live baseline，且 `node ai-dev/tools/check-doc-links.mjs --strict` 退出码为 0。
- [x] `ai-dev/logs/2026/12-03.md` 收口记录已更新。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] 全部 18 个 in-scope confirmed defect families（`DF-01`..`DF-18`）与 8 个既有红测试已修复并验证通过
- [x] 所有 in-scope confirmed contract drifts（`/v1/help`、`nop-tools/nop-ib/bin/README.md`、`docs-for-ai/02-core-guides/incremental-build.md`、`ai-dev/design/nop-incremental-build/README.md`、`ai-dev/design/nop-incremental-build/07-service-mode-design.md`）已收敛
- [x] 行为与零假绿契约结果已达成（含 `package-ib.sh` 重打包重启后实机 `ib-run --json` 验证）
- [x] 全部 focused verification 与端到端闭环验证已完成
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响的 owner docs 已同步到 live baseline，且 `node ai-dev/tools/check-doc-links.mjs --strict` 对本计划触及文档 0 error / 0 warning（仓内其余 10 条无关历史 error 已在 Closure Evidence 明示）
- [x] 独立子 agent closure-audit 已完成并将证据写入 `## Closure` 段落
- [x] **Anti-Hollow Check**：closure audit 已验证（a）组件间调用链在运行时确实连通，（b）无空方法体/静默跳过/no-op 作为正常实现，且 `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 退出码为 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2600-nop-ib-deep-audit-remediation-and-hardening.md --strict` 退出码为 0
- [x] 构建与测试全通过（`~/nop-ib/bin/ib-run test -pl :nop-ib --no-cache` 与 `package-ib.sh` 验证全绿）
- [x] 代码风格检查通过（imports 分组 `io.nop.*` → `jakarta.*/javax.*` → third-party → `java.*`，无裸 `RuntimeException`）

## Deferred But Adjudicated

无（全部 18 个已确认缺陷族均纳入本计划直接收口，不延期任何已确认缺陷）。

## Non-Blocking Follow-ups

- 若未来需要将 `IbJUnitRunner` 分发到外部轻量运行环境，可单独评估将其拆为独立小 jar artifact（`ARCH-12` 架构建议，不影响当前单 uber-jar 正确性基线；且本计划已消除 `IbJUnitRunner` 对 `nop-core` 的运行时依赖）。
- 可选在 Windows 真机 CI 上补充一轮实机冒烟，验证 `File.pathSeparator` 与 argfile 在 Windows 下的端到端表现。

## Closure

Status Note: 全部 18 个规范缺陷族（`DF-01`..`DF-18`）与 8 个既有红灯测试已彻底修复并通过全量 303/303 自动化测试（含端到端闭环与分发脚本冒烟）、实机重打包重启验证及两轮独立 Closure Audit（R2 PASS），无遗留 plan-owned work，可正式关闭。
Completed: 2026-12-03

Closure Audit Evidence:

- Reviewer / Agent: 独立 Closure Auditor（R1 fresh session 核验 Phase 1–5 全部实现与 Anti-Hollow 连通性并拦截 3 组轻量收尾缺口；R2 fresh session 逐项复核 3 组修补全部 PASS）
- Audit Session: R1 Closure Audit + R2 Closure Audit（详见 `ai-dev/logs/2026/12-03.md` 收口记录）
- Evidence:
  - **Phase 1–5 Exit Criteria**:
    - Phase 1（`DF-01`..`DF-05`）: PASS — 8 个既有红测全绿；`TestCacheStore` 选择集分桶/上游 `contentHash`+资源/缺索引 fail-safe/`IbModel.modulesByGa`；`ScopePlanner` 跨模块保守加宽；`NopIbMain` `--no-cache` 置 `useCache=false` + `TestCacheDefaultOn` 真行为钉；`SourceSnapshot` 按文件 `verifiedAtMs`/资源纳管/空 `basedir` 删除；`package-ib.sh` `ib-run --json` 输出正文与 `sys.argv[1:]`。
    - Phase 2（`DF-06`..`DF-09`）: PASS — `ProcessTracker` 路径归一与树终止、`ServiceCore` `budgetAcquired` + `synchronized(job)` + `markCancelled` 先于 `interrupt()`、`TaskRunner` 异步 stderr + `ProcessTracker` + `File.pathSeparator` + 部分 `exec` 合并校验、`ClasspathCommand`/`MvnCommand`/`CleanCommand` 边界守卫、`JobBudget`/`TestCommand.workerBudget` 下限 1、`grep -rn 'System.setProperty("nop.ib.rerunBatchSize"' nop-tools/nop-ib/src/main/` 0 命中。
    - Phase 3（`DF-12`, `DF-10`, `DF-11`）: PASS — 新建零内部依赖 `io.nop.ib.runtime` 包，双向去环 grep 均 0 命中；`TestCommand.java` 1,323 行（`<= 1350`），实际委托 `TestConfig`/`SurefireReportParser`/`RerunFailedStore`/`SurefireBridge`/`TestReporter`；`IncrementalCompileExecutor` 惰性索引/闭包对账/诊断合并/`build-helper` 额外源根保护；`CompileCommand.refreshDelegatedIndexes`。
    - Phase 4（`DF-14`..`DF-17`）: PASS — `ServeHttp` `start()->AutoCloseable` / `RUN_WAIT_THREADS=32` / `logTail` 尾部按块回扫 / `GET /v1/jobs?projectDir=` 联动 `JobRegistry.terminalSummary`；`ServiceCore` 流式 8MB 截断与 LRU 遍历驱逐；`JUnitWorkerPool` `closed` 守卫 + 单类隔离 + 协议类名校验 + `IbJUnitRunner` 零 `nop-core` 依赖；`UnitIndexer` 泛型/sealed ABI；`EffectivePomParser` 完备采集；`NopIbUsageException` 联动 400/exit 3；`pom.xml` reduced-pom 落 `target/`。
    - Phase 5（`DF-13`, `DF-18`）: PASS（R2 复核闭合）— 全部 6 处 P1 假保护测试修复；新增 `TestResourceSync`/`TestJUnitWorkerPool`/`TestNopIbEndToEnd`/`TestBinScripts` 与 HTTP 429/DELETE 200 测试；`TestServeHttp#queueEndpointExposesLaneDepthAndRunningCmd` 独立单跑 PASS；`ServeHttp /v1/help`、`nop-tools/nop-ib/bin/README.md`、`docs-for-ai/02-core-guides/incremental-build.md`、`ai-dev/design/nop-incremental-build/README.md` 与 `07-service-mode-design.md` 全部同步。
  - **全量构建与测试验证**: `nop-tools/nop-ib/bin/package-ib.sh && ~/nop-ib/bin/stop.sh && ~/nop-ib/bin/start.sh && ~/nop-ib/bin/ib-run test -pl :nop-ib --no-cache` → `exit=0 state=done, run=303, failed=0, errors=0, skipped=0`；`~/nop-ib/bin/ib-run status --json | python3 -m json.tool` → `exit=0`。
  - **Anti-Hollow Check**: R1 独立审计逐跳验证 HTTP→`ServiceCore`→`NopIbMain`→`TestCommand`→`CompileCommand`→`IncrementalCompileExecutor`→`UnitIndexer`→`JUnitWorkerPool`→`IbJUnitRunner`→`TestCacheStore` 全链路实证连通（并由 `TestNopIbEndToEnd` 运行时验证）；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 扫描 64 个文件，0 Critical / 0 High（exit=0）。
  - **文档与 Checklist 门禁**: `node ai-dev/tools/check-doc-links.mjs --strict` 确认本计划触及的全部文档 0 broken links / 0 warnings（全仓 10 条 error 均位于无关历史文件 `docs-for-ai/04-reference/source-anchors.md:471`、`ai-dev/design/nop-deepwiki/01-toolchain-absorption-design.md`、`deepwiki/nop-task/overview.md`）；`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2600-nop-ib-deep-audit-remediation-and-hardening.md --strict` 退出码为 0。
  - **代码风格与 Deferred 核查**: R2 独立核验 `ServeCommand.java`/`ServeHttp.java`/`SurefireReportParser.java` imports 分组无违例、无裸 `RuntimeException`；无任何 in-scope live defect 被降级至 Deferred。

Follow-up:

- no remaining plan-owned work（仅保留 2 项 Non-Blocking Follow-ups：`IbJUnitRunner` 未来按需独立 jar 化、可选 Windows 真机 CI 冒烟）。
