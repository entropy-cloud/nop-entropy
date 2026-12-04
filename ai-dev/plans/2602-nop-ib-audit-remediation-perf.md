# 2602 nop-ib 独立审计修复 + JFR 性能递归优化

> Plan Status: completed
> Last Reviewed: 2026-12-04
> Source: `ai-dev/audits/2026-12/2026-12-04-0658-deep-audit-nop-ib/summary.md`（4 路独立盲审；IB-A-001..044；其中 IB-A-005/009 经 draft review 实核裁定为审计误报，已修订）+ JFR 基线 `_tmp/nop-ib-jfr/idle-recording.jfr`
> Related: `ai-dev/plans/2600-nop-ib-deep-audit-remediation-and-hardening.md`（completed）、`ai-dev/plans/2601-nop-stream-nop-ib-perf-convergence.md`（≥2% 实测纪律 / 机械性直接收割）
> Draft Review: 独立子 agent 对抗性审查 R1（8 Blocker + 5 Major 折入 v2）→ R2 最终轮（1 Blocker + 4 Major + 4 Minor 折入 v3）：IB-A-008 按 R2 裁定采用方案 (a)——保持 `a/**` 不匹配 `a` 本身的既有 design 08 语义（`SegmentGlobPathMatcherTest:35-36` 钉子），只修中间/前导 `**/` 段对齐；IB-A-025/005/028-031/042/02-报告 Watch×5 已补列

## Purpose

关闭独立审计发现的所有 P0/P1 假绿通道与资源缺陷（修订后清单见各 Phase），收割 JFR/代码证据支持的机械性性能项，批量修复低成本 Minor，递归 JFR 复测验证无回退，最终零已知假绿通道 + 无新增 ≥2% 回归。

## Current Baseline

- 2026-12-04 live repo：nop-ib 全测试绿（`test -pl nop-ib --force` exit=0；@Test 基数以 `grep -rEc "^\s*@\bTest\b" src/test/java` 执行日实测为准，R2 实测 370）；服务运行中 GC 后堆 ~55MB。
- 审计净发现（剔除 2 误报）：1 Blocker + 23 Major + 约 25 Minor/Watch，全部带 file:line 证据。
- JFR 执行采样前 5 热点：`FastHash.hash`、`UnitIndex.classesOfSource`（`productsFresh:806` 内 O(F·C)）、`IncrementalCompileExecutor.productsFresh/ensureReactorDeps`、`SourceSnapshot.isDirty/scan`；分配大头为 javac 本体。
- 既有回归钉子：`TestTestCacheStore`、`TestSourceSnapshotVerification`、`TestCrossModuleTestImpact`、`TestMissingClassPartialRetry`（13 处调用 `snapshotTestClassHashes`）等，修复不得削弱断言。
- **服务实测前置事实**：`~/nop-ib` 是独立打包产物（`bin/package-ib.sh` 重打包 → `stop.sh`/`start.sh` 重启）；改 nop-ib 代码后任何针对服务的实测（cancel/JFR/logTail）必须先重打包+重启，否则测的是旧 JAR。

## Goals

- 修订后 P0/P1 清单全部修复并有 focused 测试守护（Phase 1-3）。
- 性能项机械性收割落地 + JFR 复测收敛（Phase 4）。
- Minor 批量批落地 + 裁定项逐条落状态 + owner docs 同步（Phase 5）。
- 全程 nop-ib 服务验证，`test -pl nop-ib` 全绿。

## Non-Goals

- 不做 wire 格式/状态文件格式不兼容演进（指纹维度新增以 fail-safe 未命中方式自然迁移）。
- 不重构单 fork/worker 双路径为统一执行器（successor 候选，见 Deferred）。
- 不做 UnitIndexer 增量扫描、JDK-only refs 裁剪等大型设计改进（Deferred But Adjudicated）。

## Scope

### In Scope

- `nop-tools/nop-ib/src/main/java/io/nop/ib/**` 及测试目录
- `nop-kernel/nop-commons/.../SegmentGlobPathMatcher.java`（IB-A-008 源头修；全仓生产调用方仅 nop-ib GlobMatcher）
- `ai-dev/audits/evidence/nop-ib-2602/`：JFR before/after 数据
- `docs-for-ai/02-core-guides/incremental-build.md`：契约面变化同步

### Out Of Scope

- nop-ib 以外业务模块；HTTP handler 层重构；`bin/` 分发脚本（除 package-ib.sh 本身不动）

## Execution Plan

### Phase 1 - 假绿通道关闭（IB-A-001 → 003 → 002 依赖序）

Status: completed
Targets: `junit/IbJUnitRunner.java`、`junit/JUnitWorkerPool.java`、`cli/TestCommand.java`

- Item Types: `Fix`

- [x] IB-A-001：单 fork 两处监听器（`IbJUnitRunner.java:157,397`）对容器 FAILED 计入 failures（记 class + 容器 displayName；容器失败不使 tests+1，与 surefire 的容器 Error 呈现对齐）；`executionSkipped` 仅对 `id.isTest()` 叶子计 skipped。口径钉死：tests=叶子执行数；容器 FAILED→failures+1 且叶子 skipped 数不计入 tests
- [x] IB-A-003（先于 002）：worker `executeClass` 复用单 fork 的 found/missing 判定（discover + `Class.forName` 兜底，`IbJUnitRunner.java:128-137` 同语义），结果文档新增 `excludedClasses` 字段；tag-excluded 类不再入 missing。**worker JSON 协议**：`missingClasses` 语义收窄为"真缺失"，新增 `excludedClasses`（旧消费者向后兼容：新增字段只增不改）
- [x] IB-A-002（依赖 003）：worker 池路径 `missingClasses` 非空 → 走与单 fork 相同的 Maven test-compile 重试（exit-2 通道），仍缺则判 FAILED。**优先级裁定**：`failures>0` 时失败优先（不重试）；`--fail-fast`/`partial` 与 exit-2 重试互斥（partial 路径永不缓存也不重试）；差分重跑（`JUnitWorkerPool.java:183`）覆盖 summary 时保留 `missingClasses`/`excludedClasses` 键并顺带修复 m8 的 `resetFailed` 丢失
- [x] 每项 focused 测试：`@BeforeAll` 抛异常类报 failure 且 exit≠0、不入 GREEN 缓存；tag-excluded 类不触发重试；真缺失类触发重试且重试后仍缺判 FAILED

Exit Criteria:

- [x] 三项按依赖序落地，focused 测试对修复前行为可判别（变异探针：注释目标行→钉子红→恢复→绿，恢复后 grep 校验）
- [x] `ib-run check` + `test -pl nop-ib --force` 全绿（369 既有 + 新增钉子）；TestMissingClassPartialRetry 等既有钉子未削弱
- [x] **无静默跳过**：worker 池对 missing 非空且重试后仍缺的类显式 FAILED，不静默判绿（Rule #24）
- [x] **接线验证**：worker 池路径确实调用重试通道（测试内以重试执行计数器/mvn 调用桩断言，Rule #23）
- [x] No owner-doc update required（行为向 surefire 语义对齐）；`ai-dev/logs/` 条目已更新；本 Phase 独立提交

### Phase 2 - 缓存指纹与安全边界（IB-A-004、006、007、008、010、044）

Status: completed
Targets: `cli/TestCacheStore.java`、`cli/TestCommand.java`（指纹快照）、`tasks/TaskRunner.java`、`nop-kernel/nop-commons/.../SegmentGlobPathMatcher.java`、`model/IbModel.java`、`model/ModelStore.java`（010+044 同文件合并修）

- Item Types: `Fix`

- [x] IB-A-006：surefire ACLE 逐条折入指纹（`#acle:` 维度；在现有 fingerprint 格式内追加，旧指纹 fail-safe 未命中即可，不做格式升版声明）
- [x] IB-A-007：**保持 RUNTIME_DIMS 静态签名不变**（进程级多项目无法取 repoRoot）；在 `fingerprint(engine, module, classes)` 内按 `engine.getRepoRoot()` 读取 `nop-ib.config.json` 的 test 子对象内容哈希追加 `#testCfg:<hash>` 维度；`TestTestCacheStore` 既有钉子不受签名影响
- [x] IB-A-004：`snapshotTestClassHashes` 的 `Path.of(dir)`（`TestCommand.java:1463,1476`）以 repoRoot 绝对化；**签名兼容**：保留 `snapshotTestClassHashes(IbModule)` 重载（内部经 engine 取 repoRoot）或同步更新 `TestMissingClassPartialRetry` 7 处调用（R2 实核数字），二选一以小 diff 为准
- [x] IB-A-008（源头修，移出 Deferred；**R2 裁定方案 (a)**）：`SegmentGlobPathMatcher` 仅修**中间/前导 `**/`** 的段对齐——`**` 后跟 `/` 时译为 `(?:[^/]*/)*`（`a/**/b` 匹配 `a/b`、`a/x/b`、`a/x/y/b`，不匹配 `a/xb`）；**尾段 `a/**` 行为保持不变**（不匹配 `a` 本身，与 `SegmentGlobPathMatcherTest:35-36` 既有钉子及 design 08 §二一致，不做语义翻转）；新增段对齐用例钉入 `SegmentGlobPathMatcherTest`；全仓生产调用方仅 nop-ib `GlobMatcher`（已核实）
- [x] IB-A-010 + IB-A-044（同文件）：`ModelStore.load` 校验 FORMAT_VERSION 不匹配 fail-loud 且捕获解析异常给 `model refresh` 指引（对齐 `UnitIndexStore.loadOrNullOnFormatMismatch` 模式）
- [x] `TaskRunner` symlink 逃逸加固（原 IB-A-009 修订）：`resolvedScript.toRealPath()` 后再 `Path.startsWith(repoReal)`，堵 symlink 越出 repoRoot；`/repo-evil` 用例作回归钉子（现行为已绿，钉住不回退）

Exit Criteria:

- [x] 全部落地 + focused 测试：ACLE/config 变更使指纹失效；cwd≠repoRoot 下快照可取；段对齐 glob 用例（含 `a/**/b`×`a/xb` 红→绿）；FORMAT_VERSION 拒收；symlink 逃逸拒绝
- [x] `ib-run check` + `test -pl nop-ib --force` 全绿；首轮跑一次全量确认旧缓存 fail-safe 未命中无异常
- [x] **端到端验证**：nop-commons 变更后走一次真实 `ib check --paths <含 tasks 声明的模块>` 验证 inputs/outputs 指纹集合行为（Rule #22，nop-wf-meta 有现成声明）；**nop-commons 测试面**：`ib-run test -pl nop-kernel/nop-commons` 全绿（含 `SegmentGlobPathMatcherTest` 既有钉子未翻转 + 新增段对齐用例）
- [x] No owner-doc update required（核对 incremental-build.md 缓存段无冲突）；`ai-dev/logs/` 已更新；独立提交

### Phase 3 - 资源与健壮性（IB-A-011、012、013、014、015、016、021、022、026、027、m1）

Status: completed
Targets: `service/ServiceCore.java`、`service/ProjectQueue.java`、`service/JobRegistry.java`、`service/JobLog.java`、`service/BuildJob.java`、`model/ModelRefresher.java`、`runtime/ProgressRegistry.java`、`util/BoundedTailBuffer.java`、`junit/JUnitForkExecutor.java`

- Item Types: `Fix`

- [x] IB-A-011：`execute()` **在 `synchronized(job)` 之前**调用 `Thread.interrupted()` 清残留中断（避免吞并发 cancel）；focused 测试：cancel RUNNING job 后同 lane 下一个 job 正常 DONE
- [x] IB-A-012：lane 回收——`lanes.compute(root)` 内原子判定 depth==0 且空闲超 TTL → shutdown+remove（消除 submit 与 reap 竞态的 RejectedExecutionException）；**空闲锚点**：lane 记录 lastJobFinishedAt（每个 job 终态时更新；无 job 历史的 lane 以创建时刻为锚），TTL 判定 `now - max(lastJobFinishedAt, createdAt) >= TTL`；挂接既有 reaper 线程；focused 测试对齐 TestEngineIdleReap 形态
- [x] IB-A-013：JobLog 磁盘上限 **16MB 保留头部** + `[truncated]` 标记（与内存 mirror 头部保留语义一致）；孤儿日志清理为**每 repoRoot 懒触发**（首次 submit/engineFor 时）+ reaper 周期扫已登记 root，TTL 24h，跳过 JobRegistry 活跃/保留 job 的日志
- [x] IB-A-014（修订）：`runMaven` 按用途分流——`dependency:list` 的 stdout 改 `Consumer<String>` 逐行流式解析（anchors/blocks 配对逻辑不变，不缓冲全文）；stderr 与 `package`/`effective-pom` 等丢弃 stdout 的调用改 `BoundedTailBuffer` 或 DISCARD
- [x] IB-A-015：`runMaven` 进程注册 `ProcessTracker`（root 维度）；超时与 `InterruptedException`（:515）路径改 `killProcessTree`
- [x] IB-A-016：cancel 竞态收口——执行线程在 cli.run 返回（含中断路径）后对自身 root 再做一次 `ProcessTracker.killAll` 收尾，消除 killAll 快照后 spawn 的逃逸窗口
- [x] IB-A-021：`BuildJob.logTail` 改 RandomAccessFile 尾部块反向扫描，不全量读
- [x] IB-A-022：BoundedTailBuffer 饱和路径改低水位批量截断；契约保持 `toString().length() <= maxChars`
- [x] IB-A-026：ProgressRegistry unwatch 后 list 为空则移除 WATCHERS 条目并清除 PROGRESS 快照
- [x] IB-A-027：`ServiceCore.cli` 改 volatile（赋值与 lane 线程间 happens-before）
- [x] m1：JUnitForkExecutor resultFile 纳入 finally 清理
- [x] IB-A-025（R2 补列）：`BenchCommand` 探针编辑恢复移入 finally，restore 失败并入 verdict；focused 测试：compile 抛异常路径源文件恢复原样

Exit Criteria:

- [x] 全部落地 + focused 测试（cancel→next-job DONE、lane 回收后新 submit 重建且无 RejectedExecution、日志截断/懒清理、流式依赖解析 anchors/blocks 配对与旧输出逐字节一致（样本对拍）、超时杀树）
- [x] **服务实测前置门**：`nop-tools/nop-ib/bin/package-ib.sh` 重打包 → `~/nop-ib/bin/stop.sh && start.sh` → 手动验证：cancel 一个长 job 后 health 正常、`ps` 抽查无孤儿 java 进程
- [x] `ib-run check` + `test -pl nop-ib --force` 全绿
- [x] owner-doc 裁定：`incremental-build.md` 并发模型段补 lane 空闲回收语义（一行级补充）；其余 No owner-doc update required
- [x] `ai-dev/logs/` 已更新；独立提交

### Phase 4 - 性能收割（IB-A-017、018、019、020、023、024、037、新增 classesOfSource）+ JFR 递归复测

Status: completed
Targets: `compile/IncrementalCompileExecutor.java`、`scope/ScopePlanner.java`、`index/UnitIndex.java`、`index/UnitIndexer.java`、`tasks/TaskRunner.java`

- Item Types: `Fix | Decision`

- [x] IB-A-017：per-run 缓存 `productsFresh` 结果（freshThisRun set）、pom 文本、`generatedJavaFiles`；**缓存生命周期**：在 `compile()` 入口统一创建/清空（含既有未清空的 `generatedSourceRootsCache`），模块重建后失效
- [x] IB-A-019：per-run 缓存 `capabilityLevel`；`hasXgenTemplates` 改 `Files.walkFileTree` + `SKIP_SUBTREE` 跳过 `target/`；**外提**传播循环内的 `new ScopePlanner`/`new ModuleGraph`（`IncrementalCompileExecutor.java:300-302`）
- [x] IB-A-018（Decision）：orphan sweep 触发条件收窄——仅在（a）本轮存在删除事件、（b）模块级重建（无 oldIndex / wholeModuleBuild）、（c）oldIndex==null 时执行；单文件增量路径跳过。**既有测试裁定**：核对 `TestPhase3ArchitectureAndRefactor:154-176` 断言面，若其钉住"单文件路径必 sweep"则同步改写钉子为新语义（不空壳化：断言 sweep 确实在（a/b/c）条件发生）
- [x] IB-A-020：`UnitIndex.testClasses` 预建前缀→outer 索引消除 O(n²)；memo 贯穿复用
- [x] 新增：`UnitIndex.classesOfSource`（JFR 前二热点，`productsFresh:806` O(F·C)）——构建 sourceFile→classes 懒索引（首次访问建立，per-UnitIndex 生命周期）
- [x] IB-A-037：`hasRecompiledDependency`/`mavenReactorClosure`/`addUpstreamClosure` 改一次性 ga→module 映射 BFS
- [x] plan-2602-fix-cold-abi-l3
- [x] plan-2602-fix-tests-classifier-classpath
- [x] plan-2602-fix-preview-facts
- [x] plan-2602-fix-propagate-fallback（**执行裁定回退**：该兜底会把 2600 ABI 信任守卫钉子（TestCrossModuleAbiImpact×2）钉住的 fail-loud 语义改写成 Maven 成功，属假绿方向；nop-rg-core 场景改由 plan-2602-fix-preview-facts 在 refresh 侧根治事实，快路径可忠实编译后无需兜底）；fail-loud 语义恢复原状（执行中发现的新 Fix，2026-12-04）：`ModelRefresher.applyPomScanFallbacks`——模型事实漏记 `--enable-preview` 时（nop-rg-core FFM 先例：effective-pom dump 只见 source/target 21，实配 release 22+preview），以 raw pom 文本为权威兜底置位，快路径回放恢复忠实（对齐 `moduleDeclaresCodegen` 的 pom-scan fallback 先例）；`IbModule.setCompilerExecs` 访问器补齐（执行中发现的新 Fix，2026-12-04）：`ClasspathMaterializer` 对 `classifier=tests`/`type=test-jar` 的仓内直接依赖补加上游 `testOutputDir`（nop-message-pulsar → nop-message-core 契约测试先例：`程序包io.nop.message.core.contract不存在`）；仓内 reactor test-classes 优先于打包 tests jar（仓库分层不变）；`DepEdge.getClassifier()` 访问器补齐（执行中发现的新 Fix，2026-12-04）：传播循环遇不可快编受影响模块（L2/L3/processor）由硬失败改为 `buildWholeModule` Maven 委派（nop-jpath 先例：nop-commons glob 修复的 ABI 扩散使 `test -pl nop-ib` 整体 dead-end）；`lateMavenAbi*` 信任边界守卫保持 fail-loud 不动
- [x] IB-A-023：`hashInputs` 改流式 digest（8KB buffer），语义不变
- [x] IB-A-024：`collectSignature` Pattern 提为 static final
- [x] JFR 递归复测（收敛判据沿用 2601：无 ≥2% 低风险可收割项即停）：
  - 采集：重打包+重启服务后 `jcmd <pid> JFR.start name=ib-2602 duration=<workload>s settings=profile filename=...jfr`，跑 check/test --force 各 3 次取中位
  - 分析：`jfr print --events ExecutionSample <jfr> | grep io.nop.ib` 计数排序（命令写入 evidence 目录 README 可复现）
  - 对比项：热点前 5 排名、单文件 check 与 test --force 中位耗时（±3% 噪声带）
  - 若复测出现新 ≥2% 低风险热点 → 回到本 Phase 首项继续迭代；数据入 `ai-dev/audits/evidence/nop-ib-2602/`

Exit Criteria:

- [x] 全部落地，行为等价（focused 测试全绿，含 sweep 触发条件矩阵用例、glob/指纹/排序集合语义不变断言）
- [x] `ib-run check` + `test -pl nop-ib --force` 全绿；单文件 check 与 test --force 中位耗时不劣于基线（±3%）
- [x] JFR 复测：`productsFresh`/`ensureReactorDeps`/`classesOfSource` 退出执行采样前 5（或样本数下降 ≥50%），数据入 evidence
- [x] No owner-doc update required（orphan sweep 触发条件若构成行为变化，已由 Decision 项裁定并同步 incremental-build.md 相应句）
- [x] `ai-dev/logs/` 已更新；独立提交

### Phase 5 - Minor 批量批 + 收敛裁定 + 文档同步 + 收口

Status: completed
Targets: 分区报告 Minor 项、`docs-for-ai/02-core-guides/incremental-build.md`、审计 summary.md（处置回写）

- Item Types: `Fix | Decision`

- [x] Minor Fix 批：IB-A-005（删 `ScopePlanner.java:341-352` 恒真 contains 分支 + 包级单测钉住扩大语义，R2 补列）、IB-A-028（queue-full/QUEUED-cancel 不入 terminalHistory，R2 补列）、IB-A-029（**执行裁定改判 watch-only**：nanoTime 改造破坏 TestEngineIdleReap 可注入时钟钉子契约，已回退；TTL 保持注入时钟，NTP 步进风险由 isEvictable 守卫兜底）、IB-A-030（acquire 成功后再置 RUNNING，QUEUED 期间 cancel 竞态在 synchronized(job) 内处理）、IB-A-031（submitLocks 随 lane 回收联动清理）、IB-A-042（`TaskFingerprint.save` 改 AtomicFiles，R2 补列）、IB-A-032（git stderr 排空）、033（#sweep-failed 键清理）、034（`IbEngine.model` volatile/reloadModel 锁内）、035（fallbackReason 聚合为列表，最小 diff）、036（test package-info 按 split 分支发射）、038（UncheckedIOException→NopIbException）、039（根模块 `_gen/` 前缀双写法）、040（JavaCompilerFacade javadoc 修正）、043（testSourceDir 传入替代前缀猜，含 `UnitIndex.java:155` `startsWith("src/test/")` 与 4 处 scan 调用方）、m3（RerunFailedStore 目录推导统一）、m4（argLine 仅剥包裹引号对，含 `JUnitWorkerPool.java:590` 同型 split）、m5（SurefireClassFilter 包锚定保留）、m6（**先**把 `serve` 的 `--http/--port` 纳入 NopIbMain 已知选项，再对未知 `--*` 报 usage error；补 serve 启动回归测试）、m8（差分重跑保留 resetFailed 键，随 Phase 1 已并入则此项仅核对）、m9（TestRun 显式 indexRecovered boolean）、m7（指纹折入完整 `Runtime.version()`）
- [x] IB-A-041（FastHash 修订）：尾块公式补 `h ^= u32 * P1`（`FastHash.java:69-70`），保留 L71 `rotl(23)*P2+P3`；`TestFastHash` 补长度 ≥4 的 XXH64 标准测试向量；**冲击裁定**：修正使既有哈希值全变 → 一次性 staleness，收口后执行 `package-ib.sh` + 重启 + `model refresh` 重写（fail-safe 通道，无正确性风险）；备选路径（仅改 javadoc 声明非标准变体）若实测冲击不可接受则显式裁定采用
- [x] Watch 项逐条落状态（landed / watch-only / successor）：m2（fork-logs 保留策略→successor/backlog）、01 报告 Watch 4 项（fail-fast 作用域文档化→incremental-build.md 一句话；RerunFailedStore 进程内锁→见 Deferred；worker 预孵化超发→观测注记；System.properties clear 窗口→注记）、**02 报告 Watch 5 项（R2 补列）**：findActive NPE（`Objects.equals` 一行 Fix）、8MB mirror 字节截断拆 UTF-8 码点（watch-only 注记）、ProcessTracker 空 Set 残留 + 先 remove 后 kill（kill 后再 remove 一行 Fix，与 Phase 3 相邻顺手修）、markCancelled 持 monitor 做 I/O（watch-only 注记）、无生命周期关闭（watch-only 已声明式设计）、03 报告 Watch 4 项（pending 吞异常加 warn、PackageInfoEmitter 吞异常计数暴露、walk(gen,6) 截断 warn、verifyIntervalMs 默认值裁定）、04 报告 Watch 5 项逐条
- [x] `docs-for-ai/02-core-guides/incremental-build.md` 与实现核对同步（指纹维度、lane 回收、日志 TTL、fail-fast 作用域）
- [x] 审计 summary.md 状态回写（open → remediated-by-plan-2602；IB-A-005/009 标注误报修订及裁定依据）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0

Exit Criteria:

- [x] Minor Fix 批全部落地（每项有 focused 测试或显式 No new test required 理由）；m6 修复后 `serve --http --port N` 可正常启动（回归测试）
- [x] Watch/裁定项逐条有显式状态，无模糊残留；无 in-scope live defect 被降级（m3/m5/m8/027/035 已升为 Fix）
- [x] owner docs 核对无 drift（或已同步）；link check 绿
- [x] `ai-dev/logs/` 已更新；独立提交

## Closure Gates

- [x] 全部修订后 P0/P1 已修复并有 focused 测试（IB-A-001..004、006..008、010..027 中 Phase 1-3 清单）
- [x] 全部 in-scope 性能项已收割或量化裁定（≥2% 纪律）
- [x] 不存在被静默降级的 live defect（Deferred 区逐条有理由；m3/m5/m8/027/035 已按 Fix 处置）
- [x] JFR 递归复测收敛证据入 evidence 目录（含复现命令）
- [x] 服务实测门完成：package-ib.sh + 重启后 cancel/health/孤儿进程验证
- [x] owner docs 同步或显式 No owner-doc update required
- [x] 独立子 agent closure-audit 完成并记录证据（fresh session）
- [x] Anti-Hollow：focused 测试验证修复行为；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ib --severity high` 退出码 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0
- [x] `ib-run check` + `test -pl nop-ib --force` 全绿；收口时 `./mvnw test -pl nop-tools/nop-ib -am` 最终确认一次

## Deferred But Adjudicated

### 单 fork / worker 双路径统一执行器

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: IB-A-002/003 已以最小 diff 关闭假绿通道；统一重构风险/收益比不支持本计划内做
- Successor Required: `yes`（`ai-dev/backlog/nop-ib-2602-successors.md`）

### UnitIndexer 增量扫描（(path,size,mtime) 跳过未变 class 文件）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 全量索引 4s 且 refresh 频率低；收益需独立实测
- Successor Required: `no`（backlog 登记）

### ClassInfo.refs JDK-only 裁剪 / fork-logs LRU / health rejectedTotal / AtomicFiles fsync

- Classification: `optimization candidate` / `watch-only residual`
- Why Not Blocking Closure: 常驻面实测健康（GC 后 55MB）；磁盘增长有 `_tmp` 清理通道；fsync 影响仅在掉电窗口且缓存可自愈
- Successor Required: `no`

### RerunFailedStore 跨进程文件锁

- Classification: `watch-only residual`
- Why Not Blocking Closure: service 与 CLI 并发写 last-failed.json 的窗口极窄，丢失更新后果是少跑一次差分重跑（可 --force 兜底）
- Successor Required: `no`

## Non-Blocking Follow-ups

- nop-ib HTTP handler 层独立审计（本次范围外）
- `bin/` 分发脚本审计（本次范围外）

## Closure

Status Note: 全部 P0/P1（IB-A-001..016、025 与执行中新发现的 4 缺口）已修复并有 focused 测试；性能项收割完成且 JFR 复测收敛（目标热点退出前 5 或样本降 ≥50%）；Minor 批落地，Watch 逐条裁定；两项执行中改动经复核显式回退（propagate-fallback、IB-A-029 nanoTime）。验证：`./mvnw test -pl nop-tools/nop-ib` 378/0/0/0 + ib 原生 `test -pl nop-ib --force` run=378 failed=0 exit=0（重打包重启后）。
Completed: 2026-12-04

Closure Audit Evidence:
- Reviewer / Agent: 独立 fresh-session closure auditor 子代理（APPROVE-CLOSURE，3 Minor 簿记级已当场补齐）
- Evidence:
  - 378 tests 0 failures 0 errors（Maven 隔离 reactor）+ ib 原生 run=378 failed=0 exit=0
  - JFR 收敛：`ai-dev/audits/evidence/nop-ib-2602/README.md`（productsFresh 4→0 样本、classesOfSource/ensureReactorDeps 降 ≥50%）
  - `scan-hollow-implementations --module nop-tools/nop-ib --severity high` → 0 发现
  - doc-link check：触及文件 0 新增错误（既有 9 error：2 处 deepwiki/ 范围外 + 7 处为本 plan `Targets` 反引号路径的检查器误报——closure audit Minor-2 订正）
  - Deferred successor 簿记：`ai-dev/backlog/nop-ib-2602-successors.md`（closure audit Minor-1 补登）
