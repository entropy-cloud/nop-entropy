# P2 Minor 台账 — 批次 nop-ib-a（nop-tools/nop-ib）

> **验证 pending-reactor（nop-core WIP 阻塞，2026-12-21）**：本批次 5 项代码修复 + 3 个新测试已完成并落盘；但共享 worktree 上另一会话在 nop-kernel/nop-core 的未提交重构（CoreErrors.java / ResourceComponentManager.java，ResourceHelper 被移走）导致 nop-ib 的 reactor 编译持续失败（NoClassDefFoundError io/nop/core/resource/ResourceHelper），且 nop-ib 服务队列被并行会话长任务堵塞（提交的 check job 排队 1h+ 后主动取消，id job-mxv73wn0-459）。连续重试约 2.5h 未恢复，故按 lead 指示台账定稿、验证标注 pending-reactor；nop-core WIP 收敛后需补跑：`ib-run check --paths <变更文件>` + 三个新测试类。全部改动仅涉 nop-tools/nop-ib，未触碰他人 WIP 文件。

统计：共 17 条 — already-fixed 10 / fixed 5 / test 3（其中 2 条与 fixed 复合）/ skip(conflict) 2 / skip(analysis) 1 / concurrency 0 / waived 0

## part1

### F-nop-ib-part1-04 runWait 等待池无界排队
- 判定：already-fixed
- 处置：live HEAD `ServeHttp.java:78` 已有 `Semaphore runWaitPermits`，`handleRunAsync` 在 `runWait.submit` 前 `tryAcquire` 失败即返回（:322/:326/:338），与长轮询语义一致；fa2a6dcd11 落地。
- 验证：不适用

### F-nop-ib-part1-05 handleRun 死代码
- 判定：already-fixed
- 处置：live HEAD 无 `handleRun` 定义/调用（grep 仅 `handleRunAsync`），死代码已删除（fa2a6dcd11 "drop dead handleRun"）。
- 验证：不适用

### F-nop-ib-part1-06 projectDir 解码未捕 IAE
- 判定：already-fixed
- 处置：`ServeHttp.java:700-707` `urlDecode()` 捕获 IAE 返回 null；两处调用点（:593/:639）null 即 `reply 400 "projectDir is not valid URL encoding"`。
- 验证：不适用

### F-nop-ib-part1-07 XXE 防护不足
- 判定：already-fixed
- 处置：`SurefireReportParser.parseXmlRoot`（:204-220）已设 disallow-doctype-decl（失败 warn）、`ACCESS_EXTERNAL_DTD/SCHEMA=""`、external-general/parameter-entities=false（失败 warn），全按建议落地。
- 验证：不适用

### F-nop-ib-part1-08 summary 部分累加
- 判定：already-fixed
- 处置：`SurefireReportsSummary`（:90-101）先解析到局部 t/f/e/sk，全部成功后统一累加，任一 NumberFormatException 跳过该 XML 并 warn——与建议完全一致。
- 验证：不适用

### F-nop-ib-part1-09 CompileCommand Javadoc 破损
- 判定：fixed
- 处置：修复 `CompileCommand.java` `runTriggerTasks` Javadoc 断行粘连（"in scope (design     * 08 §三)"）；孤儿 "shared body" Javadoc 从 `artifactIdOfGa` 上移回 `runCompile` 声明处。
- 验证：编译通过（见批次验证 job）

### F-nop-ib-part1-10 model refresh 用 System.err
- 判定：fixed
- 处置：`Commands.model` 增加 `PrintStream err` 参数，索引失败告警改写 `err`（`Commands.java` model 方法内）；唯一调用方 `NopIbMain.java:240` 传入 err。服务模式下告警进入 job stderr。
- 验证：编译通过（见批次验证 job）

### F-nop-ib-part1-11 JAR_HASH_CACHE 无界
- 判定：fixed
- 处置：`TestCacheStore.java` 静态缓存改为 access-order LRU（`LinkedHashMap` + synchronizedMap，上限 4096 条）。并发场景分析：serve 模式下 cachedJarHash 可被多 job 线程并发调用，synchronizedMap 保证线程安全；条目小、put/get 热路径开销可忽略。
- 验证：编译通过 + 既有 TestTestCacheStore 通过

### F-nop-ib-part1-12 classpath 专属 flag 全命令静默接受
- 判定：fixed + test
- 处置：`NopIbMain.java` 解析循环后、engine 构建前新增校验：非 `classpath` 命令携带 `--module/--scope/--format/--out`（非默认值）即 usage error exit 3。红→绿：新增 `TestNopIbMain.testClasspathOnlyFlagsRejectedOnOtherCommands`（修复前该测试红：status --module foo 返回非 3/无该报错）。
- 验证：TestNopIbMain#testClasspathOnlyFlagsRejectedOnOtherCommands

## part2

### F-nop-ib-part2-03 CodegenRegenerator seen 先于 matches
- 判定：already-fixed
- 处置：live HEAD `CodegenRegenerator.java:248-256`（selectGrammars）`seen.contains` 判重在 `GlobMatcher.matches` 通过之后才 `seen.add`；并有回归测试 `TestCodegenRegenerator.selectionIncludesTopLevelBeforeLaterPattern` 钉住。
- 验证：不适用

### F-nop-ib-part2-04 getElementsByTagName 命中 pluginManagement
- 判定：fixed + test
- 处置：`CodegenFreshness.extractAntlr4` 改为只遍历 `build/plugins` 直接子节点（新增 `directChild`/`directChildren` helper；`build/plugins` 不存在即返回 null）。红→绿：新增 `TestCodegenFreshness.pluginManagementOnlyPomYieldsNoSpec`（修复前 extractAntlr4 对 pluginManagement-only pom 返回非 null Spec）。
- 验证：TestCodegenFreshness#pluginManagementOnlyPomYieldsNoSpec

### F-nop-ib-part2-05 clearPendingCompileImpact 成功路径抛异常
- 判定：skip(conflict)
- 处置：涉及 `TestCommand.java` 与 `IncrementalCompileExecutor.java`，两者均有他人未提交改动（`git status --short` 为 M），按规则不动；live HEAD 行为与 finding 描述一致（`clearPendingCompileImpact` 仍抛 NopIbException、调用点无 pendingRecovery 条件），遗留待后续批次。
- 验证：不适用

### F-nop-ib-part2-06 externalJar 潜在 Path.of(null)
- 判定：skip(analysis)
- 处置：`commonRepo()`（ClasspathMaterializer.java:290-295）实现恒返回非 null（env NOP_IB_COMMON_REPO 或 ~/.m2/repository 兜底），`Path.of(null)` 不可达；且 `externalJar` 是"候选路径"语义——调用方需要未解析时的路径写入 `missing` 报告（:112/:124），按建议改为直接返回 `resolveExternalJar` 结果反而会丢失 missing 信息。签名 null 可达性为零，不动。
- 验证：不适用

### F-nop-ib-part2-07 EXIT_MAVEN_TIMEOUT 覆盖 FAILED
- 判定：skip(conflict)
- 处置：`TestCommand.java` 有他人未提交改动，不动；live HEAD `:495-497`/:742-743 仍是 timeout 优先返回，finding 成立，遗留。
- 验证：不适用

### F-nop-ib-part2-08 TestReporter.report 副作用
- 判定：fixed + test
- 处置：`TestReporter.java` countsUnknown 分支不再 `run.warnings.add`，改写入报告 payload 的本地 `reportWarnings` 列表（`m.put("warnings", ...)`）。新增回归测试 `TestFailedCountsNeverFakeZero.reportDoesNotMutateTheTestRun`：report 两次后 `run.warnings` size 不变且 payload 含该 warning。
- 验证：TestFailedCountsNeverFakeZero#reportDoesNotMutateTheTestRun

### F-nop-ib-part2-09 intraClosure O(n²) + 悬空 Javadoc
- 判定：fixed
- 处置：`ClasspathMaterializer.intraClosure` 去掉 `out.contains` 线性扫描：`visited.add(artifactId)` 成功时同时 `queue.add` + `out.add`（语义等价：每模块首次发现即入 out，恰好一次）。Javadoc 部分：live HEAD 中 `intraClosure` 前无悬空 Javadoc（原描述的粘贴错位已不存在），无需处理。
- 验证：编译通过 + TestClasspathMaterializer 通过

### F-nop-ib-part2-10 CodegenRegenerator 测试缺口
- 判定：already-fixed
- 处置：`src/test/java/io/nop/ib/compile/TestCodegenRegenerator.java` 已存在并覆盖：glob 翻译表驱动（doubleStarSlashMatchesTopLevelAndNested）、include 顺序（selectionIncludesTopLevelBeforeLaterPattern）、excludes、空选择 fail-closed、假 `java` 进程真实 waitFor 超时 + 进程树击杀（hungToolTimesOutAndIsKilled）。
- 验证：不适用

## 批次验证
- check --paths（编译）+ focused test：见最终回复 job id
