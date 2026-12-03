# 分区报告 03：engine / compile / scope 面

> 独立子代理审计（方法论：`ai-dev/skills/deep-audit-prompts.md`），范围：`io.nop.ib.engine.*`、`io.nop.ib.compile.*`、`io.nop.ib.scope.*`。未发现静默错编级 Blocker；核心增量正确性设计（I4 删除扫描取旧索引、pending-impact 先持久化、Maven 后置 ABI 复核、fail-safe 全量回退）方向扎实。

## Major

- **IB-A-005** `isWidenedModule` 顺序敏感：`ScopePlanner.java:341-352` 单循环两条 return 规则按字母序先到先判——先命中的 MAIN_JAVA 模块短路后续 GEN_OR_MODEL/TEST_DATA 扩大，与注释声明的"model/test-data change anywhere widens EVERY candidate"矛盾 → 测试少选（fake-green 形态）。修复：先全局扫描判定 widen 布尔，再叠加 per-module 规则；补"顺序翻转结果不变"回归测试。
- **IB-A-017** `productsFresh` 每次 `Files.walk` 全源码树（:784-825）、`moduleDeclaresCodegen` 每次重读 pom 全文（:699-719）、`generatedJavaFiles` 每次 walk 所有 genRoots（:815-820），无任何缓存；`ensureReactorDeps` 对每个上游 owner 调用 → 传播轮 IO 放大显著（JFR 执行采样前 5 热点佐证）。
- **IB-A-018** `deleteOrphanClassProducts` 每次增量编译对 `target/classes` 全树 walk + 逐 class 回源 stat（:1172-1239、:1252-1259）；注释只论证正确性未论证频率。
- **IB-A-019** `capabilityLevel` 每次调用 walk outputDir(depth 8) 与 basedir(depth 5, 含 target/ 子树)（`ScopePlanner.java:488-524`）；传播轮每 affected module 还 new ScopePlanner+ModuleGraph（`IncrementalCompileExecutor.java:300-302`）。

## Minor

- **IB-A-032** `GitChanges.runGitNul:39-47` 不消费 stderr，stderr 管道写满可死锁。
- **IB-A-033** `getDiagnostics()` 被 `#sweep-failed` 伪模块键与空 ArrayList 污染（`IncrementalCompileExecutor.java:174-175,579`）。
- **IB-A-034** `IbEngine.model():83-87` 非同步懒加载，`reloadModel():144-148` 与读线程竞态（有 lane 串行兜底则降级为防御性）；建议 volatile 或锁内统一。
- **IB-A-035** fallback 矩阵多条原因互相覆盖只留最后一条，违反 `PlanResult.java:15-16` javadoc 自述契约（`ScopePlanner.java:146-171`）。
- **IB-A-036** `PackageInfoEmitter.emitMissing` 固定 main 输出目录，test package-info 永不发射（`IncrementalCompileExecutor.java:590-592`、`PackageInfoEmitter.java:37-49`）。
- **IB-A-037** 图遍历 O(V²)：`hasRecompiledDependency`/`mavenReactorClosure`/`addUpstreamClosure` 每边线性扫全模块表（:325-345,937-955,1079-1092）。
- **IB-A-038** `SourceSnapshot` 用 `UncheckedIOException`（:148-149,168-170,248-250）偏离 NopIbException 两档约定。
- **IB-A-039** `contains("/_gen/")`、`contains("/src/test/")` 对 repo 根模块漏判（`ChangeClassifier.java:29-32,48`；executor `:368` 已修 test 未修同型 `_gen`）。
- **IB-A-040** `JavaCompilerFacade` 类 javadoc 声称 "default -proc:none" 与实现（:82-86 缺省全轮次）矛盾。

## Watch

- `readPendingModules:1120-1127` `catch (RuntimeException)` 吞一切含 NopIbException 且无日志（fail-safe 方向正确，但排障不可见）。
- `PackageInfoEmitter.emitIfNeeded:67-70` 吞所有 RuntimeException 无记录。
- `generatedSourceRoots` `Files.walk(gen, 6)` 深度截断静默（:636）。
- `SourceSnapshot` length+mtime 同时不变的内容变更窗口 × verifyIntervalMs 默认 Long.MAX_VALUE 永不收敛（:41-43,188-197；javadoc 自认 watch-only）。
