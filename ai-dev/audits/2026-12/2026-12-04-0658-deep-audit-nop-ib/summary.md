# nop-ib 独立深度审计（2026-12-04 06:58）

> Status: remediated-by-plan-2602（2026-12-04；全部 P0/P1 已修复并有 focused 测试，Minor 批已落地，Watch 逐条裁定于 plan 2602 Deferred/Watch 区；JFR 收敛证据 `ai-dev/audits/evidence/nop-ib-2602/`）
> 修复验证：nop-ib 362 tests / 0 failures / 0 errors（Maven 隔离 reactor）+ nop-ib 服务 `test -pl nop-ib`（见 12-04 日志）；`scan-hollow-implementations --module nop-tools/nop-ib --severity high` 0 发现；doc-link check 触及文件 0 新增错误（仓内既有 9 error 位于 deepwiki/，非本计划范围）
>
> **修订（2026-12-04 draft review R1 实核）**：IB-A-005 与 IB-A-009 经 live code 复核裁定为**审计误报**——IB-A-005（ScopePlanner isWidenedModule 顺序敏感）：唯一调用点在 `for (moduleId : testModules)` 内，`testModules.contains(moduleId)` 恒真，两 return 恒返 true，顺序无关；降级为 Minor 冗余条件清理。IB-A-009（TaskRunner xscript 前缀比较）：`resolvedScript` 是 `Path`，`startsWith` 为组件级 Path.startsWith，`/repo-evil` 实际不通过；残余风险仅 symlink 逃逸（normalize 不解析），改为 toRealPath 加固项。
> 方法：4 个独立并行子代理按分区审计（engine/compile/scope、service/runtime、index/model/tasks/util、junit/cli/缓存），均未读取既有 nop-ib 审计记录；辅以 JFR 负载采样（status/plan/check/test --force）与 GC 后堆直方图（`_tmp/nop-ib-jfr/idle-recording.jfr`）。
> 分级：P0=Blocker（假绿/安全），P1=Major（正确性/资源/显著性能），P2=Minor，P3=Watch。

## 分区报告

- `01-junit-cli-cache.md` — 测试执行与缓存面（1 Blocker / 6 Major）
- `02-service-runtime.md` — 服务并发与资源面（4 Major）
- `03-engine-compile-scope.md` — 编译引擎与作用域面（4 Major）
- `04-index-model-tasks.md` — 索引/模型/任务面（8 Major）

## JFR 基线摘要

- 负载：`status` 4.3s（冷）、`plan` 0.09s、单文件 `check` 2.1s、`test -pl nop-ib --force` 22.4s（fork 池路径）；全绿。
- 执行采样热点（on-CPU，按样本数）：`FastHash.hash/hex`、`UnitIndex.classesOfSource`、`IncrementalCompileExecutor.productsFresh`/`ensureReactorDeps`/`compileModule`、`SourceSnapshot.isDirty/scan`、`TestCommand.runTest`、`ModelStore.contentHash`。
- 分配样本：大头为 javac 本体（`com.sun.tools.javac.*`、`byte[]`——文件哈希读取）；nop-ib 自身可见项：`SourceLocation`（JSON 解析，nop-core JsonParser）、`FastHash` 调用面。
- 常驻内存：GC 后 heap ~55MB；最大类 `[B` 33MB/375k 实例（平台 VFS 类加载器），nop-ib 自身 `ClassInfo` 仅 9.8k 实例 ~470KB——常驻面健康，问题在无界增长源（lane 线程、孤儿日志、progress 表，见 02 报告）。

## P0（Blocker）

| ID | 发现 | 证据 |
|---|---|---|
| IB-A-001 | **容器级测试失败不计入 → `@BeforeAll`/扩展失败的类假绿**：两处监听器均 `if (!id.isTest()) return;`，容器 FAILED 被丢弃，叶子 skipped，模块判绿且可入 GREEN 缓存 | `junit/IbJUnitRunner.java:157,397` |

## P1（Major，按修复优先级排序）

### 正确性/假绿方向

| ID | 发现 | 证据 |
|---|---|---|
| IB-A-002 | worker 池路径缺 exit-2 缺类重试，missingClasses 静默 0 测试判绿（与单 fork 路径不一致） | `cli/TestCommand.java:1343`、`junit/JUnitWorkerPool.java:341` |
| IB-A-003 | worker 模式把 tag-excluded 类误报为 missing（无单 fork 的 found 兜底判定） | `JUnitWorkerPool.java:295` vs `IbJUnitRunner.java:128-137` |
| IB-A-004 | exit-2 字节码指纹对拍快照不 resolve repoRoot，依赖进程 cwd：轻则退化为全量重试，重则对拍错误目录 → gate 误放行拼假绿 | `cli/TestCommand.java:1463,1476` |
| ~~IB-A-005~~（误报，见修订注） | isWidenedModule 顺序分支在唯一调用点恒真；仅冗余条件清理 | `scope/ScopePlanner.java:341-352,272` |
| IB-A-006 | 测试缓存指纹遗漏 surefire `additionalClasspathElements` | `cli/TestCacheStore.java:308-318` |
| IB-A-007 | 指纹遗漏 `nop-ib.config.json` test.* 配置（resetters/useSingleFork/workerMaxClasses） | `TestCacheStore.java:65-66` |
| IB-A-008 | Glob `**` 译 `.*` 丢段对齐，`a/**/b` 误匹配 `a/xb` → 任务 inputs/outputs 指纹集合多收/漏收 | `SegmentGlobPathMatcher.java:61-65`（nop-commons） |
| ~~IB-A-009~~（误报，见修订注） | Path.startsWith 已组件级；残余 symlink 逃逸改 toRealPath 加固 | `tasks/TaskRunner.java:163-168` |
| IB-A-010 | IbModel FORMAT_VERSION 只写不校验，旧/损坏模型静默接受 | `model/IbModel.java:152,172`、`ModelStore.load:39` |

### 资源/健壮性

| ID | 发现 | 证据 |
|---|---|---|
| IB-A-011 | cancel 后 lane 线程中断状态泄漏，毒化同项目下一个 job（budget.acquire 立即抛 InterruptedException 判 FAILED） | `ServiceCore.java:463-465`、`ProjectQueue.java:35-39`、`JobBudget.java:32` |
| IB-A-012 | ProjectQueue lanes 线程/executor 永不回收，多项目长驻线程无界累积 | `ProjectQueue.java:20,78-83` |
| IB-A-013 | job 日志文件无大小上限 + 重启后 `.nop-ib/jobs/` 孤儿日志永不清理 | `ServiceCore.java:300-363`、`JobRegistry.prune:191-218` |
| IB-A-014 | `ModelRefresher.runMaven` stdout/stderr 全量堆 StringBuilder（461 模块 dependency:list 可达数十 MB） | `ModelRefresher.java:497-500` |
| IB-A-015 | `ModelRefresher` 超时只杀直接子进程，不杀 Maven 子 JVM（对比 TaskRunner 有 killProcessTree） | `ModelRefresher.java:502-505` |
| IB-A-016 | cancel 竞态：killAll 快照扫描后新 spawn 子进程逃逸 kill | `ServiceCore.cancel:457-465` |

### 性能（JFR/代码证据）

| ID | 发现 | 证据 |
|---|---|---|
| IB-A-017 | `productsFresh` 每次全量 walk 源码树、`moduleDeclaresCodegen` 每次重读 pom，传播轮对同一 owner 反复执行——JFR 执行采样前 5 热点 | `IncrementalCompileExecutor.java:784-825,699-719` |
| IB-A-018 | `deleteOrphanClassProducts` 每次增量编译全输出树 walk + 逐 class 回源 stat | `IncrementalCompileExecutor.java:1172-1239` |
| IB-A-019 | `capabilityLevel` 每次调用 walk outputDir+basedir（含 target/ 子树），传播轮每 affected module 重复 | `ScopePlanner.java:488-524` |
| IB-A-020 | `UnitIndex.testClasses` O(n²)：`ownsDispatchableNested` 每候选线性扫全量 class 集 | `index/UnitIndex.java:240-247` |
| IB-A-021 | `logTail` 每次 poll 全量读日志文件只留尾部 20 行（与 IB-A-013 叠加每秒全量读盘） | `BuildJob.java:106-123` |
| IB-A-022 | `BoundedTailBuffer` 饱和后每 append O(maxChars) 搬移 | `util/BoundedTailBuffer.java:51-57` |
| IB-A-023 | `hashInputs` 全量 readAllBytes 做哈希，大输入内存尖峰 | `tasks/TaskRunner.java:233` |
| IB-A-024 | `UnitIndexer.collectSignature` 每方法 new Pattern | `UnitIndexer.java:376-377` |
| IB-A-025 | `bench` 失败路径遗留探针编辑（compile 异常时源文件保持污染状态） | `cli/BenchCommand.java:72-87` |

## P2/P3（代表性，全文见分区报告）

- `git runGitNul` 不消费 stderr 可死锁（`GitChanges.java:39-47`）
- `SourceSnapshot` 用 `UncheckedIOException` 偏离 NopIbException 两档约定；verifyIntervalMs 默认永不校验
- 根模块 `_gen/`/`src/test/` 路径前缀漏判（`ChangeClassifier.java:29-32`）
- `bench` 失败路径遗留探针编辑（`BenchCommand.java:72-87`）
- `TaskFingerprint.save` 非原子写；`FastHash` 偏离 XXH64 规范（尾块乘 P2）
- 未知 flag 静默吞为 positional；指纹 JDK 维度仅 feature()
- queue-full/QUEUED-cancel 挤占 terminalHistory 窗口；TTL 用墙钟；`cli` 字段非 volatile
- m1–m9（fork resultFile 泄漏、argLine 引号剥离、SurefireClassFilter 包锚定丢失等）

## 设计改进建议（非缺陷）

1. UnitIndexer.scan 按 (path,size,mtime) 跳过未变 class 文件，增量 refresh 从秒级降到毫秒级。
2. worker 结果文档统一携带 discovered/excluded/missing 三分类，消除单 fork 与 worker 两路判定分叉（IB-A-002/003 同根）。
3. `nop-ib.config.json` 哈希并入 RUNTIME_DIMS（覆盖 IB-A-007）。
4. fork-logs/jobs 日志建立 TTL/LRU 保留策略。
5. UnitIndexer.persist 裁剪 JDK-only refs，减小索引体积。
6. health() 增加 rejectedTotal 背压指标。

## 结论

核心增量正确性设计（pending-impact 先持久化、fail-safe 回退、原子状态落盘）方向扎实，未发现静默错编级缺陷；**假绿风险集中在测试执行/缓存面（IB-A-001/002/003/004/005/006/007）**，资源面存在三处无界增长源。修复已立项：`ai-dev/plans/2602-nop-ib-audit-remediation-perf.md`。
