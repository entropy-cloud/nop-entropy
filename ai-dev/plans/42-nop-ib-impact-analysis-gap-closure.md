# 42 nop-ib 影响分析缺口收口（以 live 实现为准）

> Plan Status: active
> Last Reviewed: 2026-12-01
> Source: 本会话对 `nop-tools/nop-ib/src/main/java` 的逐行核对（不采信文档结论）；独立子 agent 对抗审查 `ses_dd0680144ffeXVRaFlB6WUkxLa`；`ai-dev/design/nop-incremental-build/05-nop-ib-engine-design.md` §6.2/§6.3/§6.5；`ai-dev/backlog/nop-ib-roadmap.md`（仅作历史证据）
> Related: Wave 0–12 历史 roadmap（已完成）；本计划不回写历史计划的 checklist，但显式承认其文本矛盾（见 Deferred）
> Draft review: `ses_dcf53a617ffeST8Bnax5erdsx6` 对阻塞修订复核通过，可以执行。

## Purpose

把 nop-ib 的编译影响分析与测试影响分析，从"设计已写、代码部分落地"收敛到"设计契约与 live 行为一致"。所有缺口以**当前源码**为基线重新确认，逐条落为可回归的修复；随后把规范性文档原地更新到修复后的 live 状态。

## Current Baseline

以下是 live code 证据，不以文档推断代替源码核对。

编译影响：
- `ScopePlanner.java:222-231`：变更模块的 `compileFiles` 只有 `MAIN_JAVA`/`TEST_JAVA` 变更文件；同模块 ABI 反向闭包未实现（`05` §6.3 第 164 行契约未兑现；该契约的 ABI 判定发生在编译后，操作面为 `IncrementalCompileExecutor.java:89-140,381-393`）。
- `ScopePlanner.java:249`（不是 `IncrementalCompileExecutor.java:249`）：`if (changedModuleIds.contains(moduleId)) continue;` 把变更模块排除在下游候选之外。
- `IncrementalCompileExecutor.java:107-140`：下游扩散单趟、一跳；`upstreamAbiChanged` 在循环前一次性取快照（`:109-112`），本趟新产生的 ABI 变化不再传播。
- `IncrementalCompileExecutor.java:381-389`：ABI diff 只遍历 `newIndex.getClasses().values()`；被删除的类进不了 ABI 变化集合。同模块删除清扫在 `:293-316` 已存在，跨模块扩散缺失。
- `IncrementalCompileExecutor.java:386` + `:152-163`：`inlineConstants` 变化把声明类标成 ABI 变化，但消费者只按 `refs` 找；常量内联调用点不携带类引用，会被漏掉。
- `IncrementalCompileExecutor.java:205-209` + `:390`：一次变更同时触及主源与测试源时，`compileModule` 被调两次且共用同一个 `abiChangedByModule`，第二次 `put` **覆盖**第一次的 ABI 集合，主类 ABI 变化丢失。
- `IncrementalCompileExecutor.java:606-623`，尤其 `:620`：`buildWholeModule` 用 `new HashMap<>()` 丢弃 ABI 集合；干净 worktree 上 `buildMissingProducts`（`:65`）整模块重建后 `builtThisRun` 使 pass 1 跳过，pass 2 看到空集合 → 零扩散。
- `IncrementalCompileExecutor.java:382`：`if (oldIndex != null)` 导致无索引模块的 ABI 集合为空且无 warning（与 planner 侧 indexMissing→不剪裁的语义不对称）。
- `PlanResult.java:25/51/123-129`：`abiPredictionPrecise` 从未被置 `true`（`setAbiPredictionPrecise` 零调用方）；不存在编译后对外重规划的精确预测路径。

测试影响：
- `ScopePlanner.java:325-358`：测试选择是类级字节码正向闭包，本身成立；`:305-321` 覆盖配置/资源/数据/测试源码放宽。
- `05` §6.5 表第 197 行的"DI/反射/ServiceLoader/序列化/映射类 → 该模块或消费方全量测试"缺少**类级注解/类型信号**。`ChangeClassifier.isConfigResource`（`ChangeClassifier.java:85`）已识别 `META-INF/services/` 等配置文件，配置型 ServiceLoader 已被覆盖；真正缺口是"变更类本身带动态装配/序列化/映射标记"的情形。
- `TestCacheStore.java:141-222` + `TestCommand.java:658/678`：`fingerprint(engine, module)` 不含本次选中测试类列表；不同选择集可能命中同一 per-module 缓存并上报上次记录的类数。
- `ScopePlanner.java:337-355` 只沿当前模块索引遍历，跨模块间接引用可能漏测；`TestCacheStore.java:166-185` 对上游只纳入 ABI，方法体变化及缺失依赖索引可能使缓存错误命中。均须以可执行回归验证影响。

变更检测：
- `SourceSnapshot.java:156-181`：stat 预过滤（length+mtime 相同即视为干净）；注释 `:40-42` 自认"length 与 mtime 都不变的内容变更逃过一个检测窗口"，窗口无上界。
- `12-compile-scope-consistency-design.md:49` 称该情形为 watch-only residual，但 `:100` 又把它写成"仍被 hash 检出为脏"的验收钉——两处直接矛盾。

其他：
- `BenchCommand.java:3`：`GitChanges` 未使用 import；`GitChanges` 类已无调用方。
- 文档漂移：`00-vision.md`、`03-alternatives-and-roi.md`、`01-architecture-baseline.md`、`02-test-execution.md`、`ai-dev/design/nop-incremental-build/README.md` 仍带"草案/实现未启动/尚不具备开工条件"标记；`docs-for-ai/02-core-guides/incremental-build.md:3` 写 Wave 0–11（实际已 0–12）。
- `ai-dev/backlog/nop-ib-roadmap.md:239-253`：`Status: done` 但 Wave 12 items 2–5 仍为 `- [ ]`（历史文本矛盾，按 guide 规则 20 不回写，显式登记）。
- 验证环境：`~/nop-ib` 不存在、`:8188` 不可达；`nop-tools/nop-ib/bin/ib` 从模块构建目录运行且 classpath 文件缺失，首次运行会触发 `dependency:build-classpath`。任何"经服务验证"必须先重建并重启服务，否则验证的是旧字节码。
- 约束：`docs-for-ai/00-start-here/project-context.md:18` autonomy=`implement`；本计划不触碰 Protected Area。
- 工作区有 2 个无关未提交文件（`nop-kernel/nop-xlang-java-e2e/src/main/resources/META-INF/nop-xlang/xlang-java-generated-classes.txt`、`xlang-java-static-scan.txt`），本计划不得修改或暂存它们。
- 独立审查发现 `check-doc-links --strict` 当前已红（9 处，位于 `ai-dev/design/nop-deepwiki/01-toolchain-absorption-design.md` 与 `deepwiki/nop-task/overview.md`），属 pre-existing gate 失败，本计划纳入 Phase 5 修复。

## Goals

1. `compileSet` 满足 `05` §6.3：同模块 ABI 反向闭包、删除类跨模块扩散、常量变化保守扩散、下游不动点传播，且不丢主/测试双通道与整模块重建的 ABI 集合。
2. 测试选择满足 `05` §6.5 的 DI/反射/序列化/映射类放宽；缓存命中对"本次选择集"敏感，杜绝跨选择集假绿。
3. 变更检测的 stat 盲区变为"有界窗口（可配置）+ 显式强制入口"。
4. 计划反馈字段语义诚实（`abiPredictionPrecise` 不再误导调用方）。
5. 规范性 design 与 `docs-for-ai` 使用文档更新到修复后的 live 行为；`check-doc-links --strict` 通过。
6. 每个新增行为有 focused 回归测试；`nop-ib` 全模块测试通过；独立 closure audit 通过。

## Non-Goals

- 不替换 Maven/CI 构建系统；不写 `~/.m2`。
- 不实现通用反射/字符串类名精确依赖解析；无法证明安全时采用全量测试或显式失败。
- 不把外部 DB/容器/宿主状态纳入缓存指纹（无通用可哈希口径），保留 `--force` 逃逸与文档披露。
- 不修改保护区域；不新增 `-api` 模块；不改变命令面退出码契约。
- 不删除 `GitChanges` 类；不重新生成 `deepwiki/` 页面（Phase 5 只做链接订正）。

## Scope

### In Scope

- `nop-tools/nop-ib/src/main/java/io/nop/ib/{compile,scope,index,cli,engine}` 中与上述缺口相关的文件。
- `nop-tools/nop-ib/src/test/java/io/nop/ib/...` 对应回归测试。
- `ai-dev/design/nop-incremental-build/{00,01,02,03,05,12,README}.md`、`ai-dev/design/nop-deepwiki/01-toolchain-absorption-design.md`、`deepwiki/nop-task/overview.md`（仅 broken link 订正）。
- `docs-for-ai/02-core-guides/incremental-build.md`、`ai-dev/logs/2026/12-01.md`。

### Out Of Scope

- `GitChanges` 类删除（仅清理未使用 import；类保留为显式 diff 辅助面）。
- 历史 plan / roadmap 文本回写（按 guide 规则 20；波浪 12 矛盾显式登记，不修改）。
- 文件监听（Deferred 26）、常驻 fork 池（Wave 11 item 4 已否决）、Gradle/mvnd 路线。
- 上述两个无关未提交文件。

## Execution Plan

> 文件集依赖：Phase 2 与 Phase 3 都触碰 `ScopePlanner.java`，必须**严格顺序**执行：Phase 2 完整落地并验证后，Phase 3 才能启动；Phase 3 的索引格式升级后的 `model index` 重建在 Phase 2 验证之后进行。禁止并行这两阶段（违反 guide 并行前置门）。

### Phase 1 - 证据固化与验证通路

Status: completed
Targets: `nop-tools/nop-ib/src/test/java/io/nop/ib/**`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/CompileCommand.java`、`nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelRefresher.java`、本地验证入口

- Item Types: `Proof | Decision | Fix`

- [x] 为七项编译缺口（同模块闭包、删除类扩散、常量扩散、多跳传播、主/测试 ABI 覆盖、整模块重建 ABI 丢弃、无索引静默）建立 **JUnit 测试**：`TestSameModuleAbiImpact`（job-21：2 项红）与 `TestCrossModuleAbiImpact`（job-4：4 项红，整模块重建与无索引同测）。
- [x] 为动态依赖、跨模块传递选测、缓存选择集和上游方法体/资源变更、缺失索引、快照盲区建立永久 JUnit 回归测试；job-21、job-6、job-7、job-9 记录红测与失败重试的实测结果。
- [x] 建立服务验证通路：8188 共享服务通过 HTTP 接收 `check/test`；`check --on-fallback=fail` job-10 在旧模型依赖未解析时显式返回 exit 2，定向测试实际执行并披露 Surefire 回退。8190 新制品仅用于独立 reactor，未与共享服务并发操作同一项目。
- [x] 修复验证通路发现的 Windows 路径缺陷：服务 job-5 因 `CompileCommand.java:172` 枚举结果使用反斜杠而被误判为 reactor 外源码，随后 Maven 回退超时；`TestPlScopeIncludesTestSources` job-3 实际执行 2 项全绿，覆盖归一化与测试源编译。
- [x] 修复模型刷新批次污染：job-16 单独离线解析 nop-ib 成功，job-18 与依赖缺失的 nop-code-service 同批解析失败并跳过 nop-ib；`TestModelRefresherChunkIsolation` 2/2 通过，8190 隔离 reactor job-1 成功并仅将故意缺依赖的 `bad` 标记未解析。
- [x] 建立验证二进制生命周期纪律：8190 新进程及隔离 reactor 行为已验证、制品路径与观察到的 SHA-256/version 已写日志；Phase 2/3/4 仍必须分别重建并验证新进程与行为，不得复用本基线冒充验证。
- [x] Decision：`abiPredictionPrecise` 语义——确认 `setAbiPredictionPrecise` 零调用方、无编译后重规划路径；保留 `false`，使用文档明确其含义为编译前预测精度，不伪造精确。

Exit Criteria:

- [x] 各项缺口均有对应永久 JUnit 回归；job-21、job-4、job-6、job-7、job-9 记录修复前测试结果与具体断言，未以探针替代永久测试。
- [x] 验证通路可用：HTTP `check --paths` 获得 exit 2（旧模型需回退，非绿），服务定向测试已实际执行；二进制路径、SHA-256、version 和行为证据的记录方式已确定。
- [x] `abiPredictionPrecise` 裁定记录在日志和使用文档中，未将预测声称为实际编译或测试完成。
- [x] Windows 路径修复的用户可见行为已同步至 `docs-for-ai/02-core-guides/incremental-build.md`，并记录测试与 daily log。

### Phase 2 - 编译影响正确性修复

Status: in progress
Targets: `IncrementalCompileExecutor.java`、`ScopePlanner.java`、对应用例

- Item Types: `Fix`

- [x] 同模块 ABI 反向闭包：编译完变更模块后，把该模块内"未变更但引用了本模块 ABI 变化类"的源文件纳入编译；job-16 的同模块测试转绿。
- [x] 删除类跨模块扩散：旧索引存在、新索引消失的类名纳入 ABI 变化集合；job-16 的删除类消费者测试转绿。
- [x] 删除是唯一源变更时跳过空 javac 调用并继续传播；`deletingOnlySourceStillChecksDownstream` 在 job-25 实测报无源文件，job-26 对应类 8/8 通过。
- [x] `module-info.java` 变更触发保守重编；`TestModuleDescriptorImpact` 经 job-26 红、job-27 绿。
- [x] 常量变化保守扩散：内联消费者按受影响模块范围保守重编并在 outcome 记录原因；job-24 的跨模块常量行为回归通过。
- [x] 下游不动点传播：以完整反向模块闭包为候选，旧、新类图求有限反向闭包；job-23 的多跳和菱形回归及间接候选预测测试通过。
- [x] 主/测试双通道 ABI 合并：`compileModule` 对同一模块多次调用时合并 ABI 集合；job-16 的主/测试双通道传播测试转绿。
- [x] Maven `-am` 重建后重扫其 reactor 上游并传播；job-53 红、job-54 绿。传播中再次出现新增上游 ABI 变化时显式失败，job-55 红、job-58 绿。
- [x] 编译失败或中断后保留待恢复影响范围；普通同模块及传播期 Maven `-am` 失败重试在 job-57 红、job-58 绿，job-59 验证失败保留与成功清除状态。
- [x] 测试入口不得因源码变更集为空而跳过待恢复编译；恢复后默认测试保守扩大范围并禁用缓存，待恢复状态不可用 `--no-compile` 绕过。`TestAutoCompileBeforeTest` job-60 红、job-61 9/9 通过。
- [x] 内部回退显式报告并遵守 `--on-fallback=fail`；8190 新制品 job-1 返回 exit 2 且 `delegated:false`，job-2 仅一次委托并继续编译消费者；job-45/51 覆盖重复委托及上游变化后的必要重建。
- [x] 任务钩子失败时只执行一次回退并保留任务记录；`TestTaskHookIntegration` 经 job-38 红、job-42 4/4 通过，覆盖成功终止、拒绝及超时退出码。
- [x] Maven 重建后索引刷新失败须失效旧索引并显式失败；`TestPostMavenIndexFailure` 在 job-19 实测红、job-20 转绿并验证旧索引删除与失败传播。
- [x] 主输出缺失时的完整性重建不得跳过同模块变更的测试源；`mainProductRebuildDoesNotSkipChangedTestSource` 在 job-13 实测红，job-14 实测转绿并验证产物行为。
- [x] 完整性扫描中的失败重建不得被 `builtThisRun` 掩盖；`failedBootstrapCannotReportChangedModuleAsSuccessful` 在 job-34 红、job-35 转绿。
- [x] 定向编译的完整性扫描不得让无关模块的回退要求阻断请求；`TestUnrelatedBootstrapFallback` 经 job-46 红、job-48 2/2 通过，覆盖无关模块与缺失上游重建。
- [x] 受影响模块或其上游的资源对齐失败显式失败；无关模块失败在人类输出和 JSON 中均可见且不阻断定向构建。`TestResourceReconcileFailure` 经 job-64 红、job-66 3/3 通过；`TestHumanCompileLine` job-67 红、job-68 5/5 通过。
- [x] 自定义 Maven 源目录暂时显式回退或失败，不再写错输出目录；job-69 红、job-71/72 的分区与派发守卫通过。完整索引、发现和实际派发仍由 Phase 3 承担。
- [x] 无索引模块 fail-safe：缺少旧索引时保守重建受影响范围或显式失败；job-16 的旧索引缺失回归转绿。
- [x] 去重与幂等：Maven 重建仅在依赖未再次变化时复用；`TestDuplicateInternalFallback` job-45 3/3 覆盖不重复和上游变化后的必要重建，隔离服务验证重复委托降为一次。
- [x] 修复失败反馈不一致：隔离 reactor 的 8190 job-5 返回 exit 1、`compile.success=false`，但 JSON 顶层 `ok=true`；`TestCompileFailureFeedback` 经 job-18 红、job-20 绿。
- [x] 验证并修复计划级 Maven 回退失败时的顶层 JSON `ok`：`CompileCommand` 现按回退进程退出码写 `ok`（`code == 0`）；`TestCompileFailureFeedback` 的 exit 1 与 75 两个回归均通过（job-82 3/3）。
- [x] 现有 Java 源码未被编译或委托时不得仅警告后返回成功；`TestCompilePlanEmptyDiagnostic` 的强化断言在 job-43 红、job-44 2/2 通过。
- [x] 新增 focused 测试覆盖上述七项并断言实际产物/错误；job-16 的编译影响测试 7/7 通过。
- [ ] 代码落地后重建模块、重启服务，记录二进制证据到日志。

Exit Criteria:

- [x] Phase 1 编译影响红测转绿：`TestSameModuleAbiImpact` 2/2、`TestCrossModuleAbiImpact` 5/5（job-16）。
- [x] 经服务入口执行编译修复相关测试：job-16 实际执行 11 项通过；Phase 3/4 预期红测已记录，完整 `test -pl nop-ib --no-cache` 留在收口门。
- [x] 隔离双模块夹具对同一兼容 ABI 变更分别执行 Maven 构建和增量编译，四个主/测试 `.class` 哈希逐一一致；8190 job-14 实际执行消费者测试 1/1 通过（Surefire 回退）。
- [x] **接线验证**：8190 job-5 从 `check --paths` 实际重编下游消费者并报告已删除方法的编译错误；job-10 对兼容 ABI 变更实际编译两个模块。
- [ ] **无静默跳过**：迭代上限、索引缺失等无法判定的分支保守重建、回退或非零退出，不以 warning 冒充完整结果。
- [ ] design `05` §6.2/§6.3 已按修复后语义原地更新；daily log 已更新。

### Phase 3 - 测试选择与缓存正确性修复

Status: planned（依赖：Phase 2 已 completed 并验证）
Targets: `UnitIndexer.java`、`ClassInfo.java`、`UnitIndex.java`、`UnitIndexStore.java`、`ScopePlanner.java`、`TestCacheStore.java`、`TestCommand.java`、`BenchCommand.java`、对应用例

- Item Types: `Fix`

- [ ] DI/反射放宽：在单元索引中记录类级注解名；索引格式从 `"2"` 升到 `"3"`，`UnitIndexStore.load` 遇格式不匹配时**不读取旧格式**、按缺失处理（planner 据此不剪裁、后续编译重建），并在代码落地后经服务执行 `model index` 重建一次。`ScopePlanner` 对命中"动态装配/序列化/映射"标记集合的变更类，按 `05` §6.5 对变更模块及消费方执行全量测试；标记集合与判定语义写入 design。
- [ ] 缓存选择敏感性：缓存指纹纳入"本次选择集"（选中测试类的有序列表或其稳定摘要；整模块用显式哨兵），记录与命中使用同一口径，旧条目因指纹不匹配自然失效。
- [ ] 修复跨模块静态引用闭包或保守放宽，覆盖上游 A → 中间模块 B → 测试、方法体变化及 test-jar，并断言测试真实执行。
- [ ] 覆盖自定义 Maven 测试源目录的索引、发现与真实派发；不支持的布局须明确回退，不能因路径猜测漏测。
- [ ] 缓存纳入传递运行时依赖的行为内容与资源；依赖索引或必要事实缺失时禁止命中。覆盖上游方法体、资源变化和缺失索引的两跑回归。
- [ ] 动态依赖安全边界：主源码变更（包括新增、删除、移除标记和方法体变化）时，对变更模块及 reactor 反向依赖闭包执行全量测试；模型或依赖闭包不可用时委托 Maven 或非零退出。旧、新索引均用于已删除或移除标记的判定，未经用户确认不得弱化此保守策略；增加无标记反射、字段/方法注解及跨模块消费者真实执行的回归。
- [ ] 清理 `BenchCommand.java:3` 未使用 import；`GitChanges` 类保留。
- [ ] 新增 focused 测试：动态注解变更触发全量测试；相同选择集命中缓存、不同选择集不命中；缓存条目记录的测试计数与本次选择集一致；旧格式索引不会被读取。
- [ ] 代码落地后重建模块、重启服务，记录二进制证据到日志。

Exit Criteria:

- [ ] 对应红测及新增测试经服务入口转绿；记录 Phase 4 预期红测并在下一阶段修复，完整测试在收口门执行。
- [ ] **端到端验证**：分别验证显式 `check --paths` 的派发及无 `--paths` 的快照检测→编译→派发，断言变更被检测且测试实际执行；缓存两跑（同选择集/异选择集）分别得到 `cached:true` 与真实执行。
- [ ] **无静默跳过**：索引格式版本不匹配时按缺失处理并触发重建，绝不降级读取旧格式。
- [ ] design `05` §6.5 与 `docs-for-ai/02-core-guides/incremental-build.md` 已更新缓存/放宽语义；daily log 已更新。

### Phase 4 - 变更检测盲区收口

Status: planned
Targets: `SourceSnapshot.java`、调用方、对应用例、`12-compile-scope-consistency-design.md`

- Item Types: `Fix | Decision`

- [ ] 快照格式升级；按模块或实际覆盖集合持久化成功校验时间，或到期执行全仓扫描。旧格式不得被当作干净状态读取。
- [ ] 周期全量校验：配置键 `nop.ib.snapshot.verifyIntervalMs`，默认 `21600000`（6 小时），`0` 表示每次扫描均校验；局部扫描不能推迟其他模块校验，失败不能推进成功时间或消费强制标记，重启后保持状态。
- [ ] 裸 `test/check` 的变更检测须覆盖主/测试资源、配置和测试数据的新增、修改、删除，而不仅是 Java；变更后触发资源同步及保守选测，失败或中断不得提前提交快照。以服务入口回归断言真实派发与资源内容。
- [ ] 显式强制入口：`model refresh`（或等价维护命令）设置强制标记，使下一次扫描执行全量校验，不依赖定时器到期。
- [ ] 订正 `12-compile-scope-consistency-design.md:49` 与 `:100` 的矛盾：修复后 `:100` 的钉在"强制/到期"条件下成立，文案改为有界窗口契约。
- [ ] 新增 focused 测试：构造 length+mtime 均不变但内容变化的场景，断言"未到期且未强制 → 仍按 stat 判净；到期或强制 → 检出为脏"。
- [ ] 代码落地后重建模块、重启服务，记录二进制证据到日志。

Exit Criteria:

- [ ] 在模块再次被扫描的前提下，盲区收敛为默认 6h、可配置的校验窗口加显式强制入口；交替局部请求、重启和失败重试测试通过。
- [ ] 延迟未显著退化：经服务入口执行 `ib-run check --paths <单文件>` 三次取中位数，与修复前相同环境和场景的基线比较；若超过 2 倍则优化并重测，仍不达标时阻塞收口，不得仅以延长默认校验间隔绕过。
- [ ] **无静默跳过**：快照格式不匹配、强制校验失败等分支显式处理，旧格式绝不按"干净"读取。
- [ ] design 12 与 `docs-for-ai` 指南中的"残余风险"描述已原地更新；daily log 已更新。

### Phase 5 - 文档同步、预存断链修复与收口

Status: planned
Targets: `ai-dev/design/nop-incremental-build/{00,01,02,03,05,12,README}.md`、`ai-dev/design/nop-deepwiki/01-toolchain-absorption-design.md`、`deepwiki/nop-task/overview.md`、`docs-for-ai/02-core-guides/incremental-build.md`、`ai-dev/logs/2026/12-01.md`

- Item Types: `Follow-up | Proof | Fix`

- [ ] **SSOT 前置**：完整读取 `ai-dev/lessons/19-doc-ssot-and-evidence-first.md` 与 `docs-for-ai/00-start-here/truth-and-precedence.md`，建立 10–15 条载荷事实的证据底账（每条带 `file:line`），底账闭合前不写完整文档修订。
- [ ] 修复 `check-doc-links --strict` 当前 9 处 pre-existing 断链（位置见 Current Baseline）；`deepwiki/` 是生成产物，禁止手工编辑，须从生成源/工作流修正并再生成；不改写其他用户进行中的文档。
- [ ] 按 design-writing guide 清理规范性文档：移除 `00`/`01`/`02`/`03`/README 的"草案/实现未启动/尚不具备开工条件"时态标记，改为当前有效结论；不写日期/变更史/审计轮次。
- [ ] `docs-for-ai/02-core-guides/incremental-build.md` 更新 Wave 状态和新增行为语义（同模块闭包、删除类/常量扩散、主测试 ABI 合并、整模块重建传播、动态注解放宽、缓存选择敏感、快照周期校验）。
- [ ] 核对跨文档事实一致性：同一事实只写一个 owner；对 Phase 2–4 触及的每个结论跑 grep 一致性检查。
- [ ] 运行 `node ai-dev/tools/check-doc-links.mjs --strict`，退出码 0。
- [ ] `ai-dev/logs/2026/12-01.md` 追加本次执行条目（含关联 plan、关键事实、验证命令与结果、doc-sync 裁定）。

Exit Criteria:

- [ ] 所有规范性文档无"草案/尚不具备开工条件/实现未启动"等时态残留；design 契约与 Phase 2–4 的 live 行为逐条一致。
- [ ] `check-doc-links --strict` 退出码 0；grep 一致性检查无冲突；证据底账在档。
- [ ] daily log 条目在档，含具体命令与结果。
- [ ] **No new test required**：本 Phase 为纯文档与链接订正，不新增产品行为，故不新增测试；由 `check-doc-links --strict` 与 grep 一致性检查替代验证。

## Closure Gates

- [ ] Phase 1–5 全部 `completed`，checklist 全勾选。
- [ ] 所有 in-scope 已确认缺陷已修复，无被静默降级到 deferred/follow-up 的 live defect 或 contract drift。
- [ ] 受影响的 owner docs 已同步到 live baseline。
- [ ] `node ai-dev/tools/check-plan-checklist.mjs 42-nop-ib-impact-analysis-gap-closure.md --strict` 退出码 0。
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 退出码 0。
- [ ] 经**重建后**的服务入口 `check --paths <覆盖各修复的文件>` 与 `test -pl nop-ib --no-cache` 全绿且测试数量非零；日志含二进制来源及运行时行为证据。
- [ ] 独立子 agent closure audit 完成，证据写入本文件 `Closure` 段。
- [ ] **Anti-Hollow Check**：从 `check`/`compile`/`test` 入口到扩散循环、ABI 合并、放宽判定、缓存命中、快照校验的调用链均已验证连通；无空方法体/静默跳过/no-op 作为正常实现。

## Deferred But Adjudicated

### 外部测试环境进入缓存指纹

- Classification: `watch-only residual`
- Why Not Blocking Closure: DB/容器/宿主状态没有通用可哈希口径；文档已披露且 `--force` 提供逃逸；缓存命中显式标记不冒充执行。
- Successor Required: `no`

### 历史 roadmap / plan checklist 漂移

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: `ai-dev/backlog/nop-ib-roadmap.md:239-253` 在 `Status: done` 下仍有 Wave 12 items 2–5 未勾选，属已关闭历史文本的事实性矛盾；按 plan guide 规则 20，历史计划默认不因后续规范演进回写，本计划以新 evidence 记录矛盾而不改旧文本。
- Successor Required: `no`

## Non-Blocking Follow-ups

- 文件监听与跨 worktree jar 哈希缓存共享（原 Deferred 26）：优化项，性能痛点出现再立项。
- 缓存外部环境的显式声明式输入（如用户自定义 `nop.ib.cache.envKeys`）：后续优化。

## Closure

Status Note: 待所有 Phase 完成并由独立 agent 审计后填写。
Completed: —
Closure Audit Evidence: 待填写（Reviewer / session ID / 每条 Exit Criterion 与 Closure Gate 的 PASS/FAIL 证据 / check-plan-checklist 退出码 / Anti-Hollow 结果 / deferred 分类检查）。
Follow-up: 仅记录上述 non-blocking 项。
