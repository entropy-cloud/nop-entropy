# nop-ib 最近变更深度审查发现（提交 43835ec00b / b8f728932f）

> Status: open（修复计划：`ai-dev/plans/2593-nop-ib-scope-batch-findings-fixes.md`）
> Date: 2026-11-25
> Scope: `nop-tools/nop-ib`——SourceSnapshot（新）、CompileCommand、TestCommand、CleanCommand、NopIbMain 及三个新测试文件
> Method: 两个互不共享上下文的独立子 agent 对抗审查（视角 A：正确性/并发/状态一致性；视角 B：集成面/健壮性/对抗测试），全部发现经锚点验证（file:line 为当前 HEAD）

## 一、结论摘要

无 Blocker。**Major 6、Minor 9**。最重的三条集中在批量委托与快照收敛：① 批量短路可能吞掉非「缺测试产物」类 fallback 义务（假绿）；② `-pl` 分支的批量委托是死代码——b8f728932f 声称修复的 O(N×upstream) 串行缺陷在该路径完整保留；③ 快照删除条目永不清理，去 git 化后变更集失去收敛性。此外确认了两个审查均通过的点（-T 1C 与 MAVEN_GATE 不冲突、-q 下 surefire XML 回退链成立）与 clean 选择器修复成立。

## 二、Major 发现（按修复优先级）

### F1 短路吞掉非「缺产物」类 fallback 义务 → 假绿
- 锚点：`TestCommand.java:533-544`（短路）、`PlanResult.java:34`（fallbackReason 来源）、`:557-559`（fallbackModules）
- 问题：`requiresMavenFallback() && !preBatched.isEmpty()` 直接 return。`preBatched` 只覆盖缺 test 产物的 widened 模块；fallback 义务可能来自**主产物缺失/wideImpact/allowPartial** 等其它原因，目标模块 X 可能不在批量 `-pl :widened -am` 闭包内。
- 后果：X 的编译+测试被整段跳过且返回 EXIT_OK——正是本设计要杀的假绿。
- 修复：短路前校验 `plan.getCompileModules() ⊆ widened ∪ 上游闭包`，不满足则落入原 fallback 分支。

### F2 `-pl` 分支批量委托死代码，契约未兑现
- 锚点：`TestCommand.java:319/417`（-pl 分支提前 return）、`:460-530`（批量块在其后）、`:385`（恒 null 的 `preBatched.get`）
- 问题：批量填充块位于 -pl 分支 return 之后，永不执行；`-pl a,b` 且模块缺产物时 `runMavenModuleTest` 仍逐模块 `-pl :X -am test`，MAVEN_GATE（permit=1）使并行 future 实际串行——O(N×upstream) 缺陷在 `-pl` 路径原样存活。
- 修复：批量收集上移到 -pl 分支之前（收集只需 model facts + 产物存在性，不依赖 plan），或在 -pl 分支内合并；同步修正「Applies to BOTH dispatch branches」注释与设计 05 契约表。

### F3 `--paths` 分支丢弃删除集 → 孤儿 class 存活
- 锚点：`CompileCommand.java:89-94`（只取 `dirtyFiles()`，`deletedFiles()` 被忽略）；对照裸分支 `:174-175` 正确包含
- 问题：`check/test --paths A.java` 时同模块被删源文件的旧 .class 残留 target，测试命中旧类型——ABI 兼容时静默假绿。
- 修复：删除集并入该分支 changed。

### F4 快照删除条目永不清理，变更集不收敛
- 锚点：`SourceSnapshot.java:135-150`（deleted 判定）、`:186-204`（save 无清理）；`:92` `exists()` 无调用方
- 问题：entry 只增不减；文件删除后被永久重复上报 deleted → 所属模块每次裸命令被判 dirty 重编译、「nothing changed」快路径永久失效。去 git 化后无自愈源。
- 修复：编译成功落盘点从 entries 剔除已确认删除的 key。
- 严重度裁定说明：A 视角评 Minor、B 视角评 Major——按 B 裁定取 Major（收敛性丢失是裸命令路径的持续性成本，且无自愈）。

### F5 上游闭包空洞（跨模块假绿残留）
- 锚点：`CompileCommand.java:65-83`（modules 只来自 paths owner）
- 问题：`--paths` 命中下游 A、脏文件在依赖 B 时，B 不被扫描不进编译。设计 §2.1「命中模块内」措辞承认此限制，但与「消除假绿」的正文宣称并读会高估覆盖面。
- 修复：把 owner 模块的依赖闭包模块纳入快照扫描（stat 预滤成本可控）；至少在 feedback 显式输出上游未扫描告警。

### F6 快照落盘非原子、无跨进程锁、异常逃逸
- 锚点：`SourceSnapshot.java:196-197`（原地覆写）、`:202`（UncheckedIOException 未捕获于成功路径 `CompileCommand.java:376`）
- 问题：写一半崩溃→损坏（降级安全但成本高）；`.nop-ib` 目录异常时 save 抛错会把成功的编译变成失败返回；serve 之外进程并发写 last-writer-wins。
- 修复：temp + ATOMIC_MOVE；save 失败降级 warning 不影响成功路径。

## 三、Minor 发现

| # | 发现 | 锚点 | 修复方向 |
|---|------|------|---------|
| m1 | `plan`/`status` 裸命令仍走 GitChanges，与 check/compile 语义分叉；GitChanges 死导入 | `Commands.java:164,184`；`CompileCommand.java:5`、`TestCommand.java:8` | plan/status 切快照或显式标注 diff 语义 |
| m2 | 批量失败归因：全体条目共享 exitCode、整批 summary 复制到每模块、recordLastFailed 污染 | `TestCommand.java:504-523,641-643` | 批量走 per-module XML；失败 warning 注明 batch-wide |
| m3 | 批量 30min 超时硬编码绕过 `nop.ib.maven.timeout`；短路分支 EXIT_LOCK_TIMEOUT(75) 归并为 1 | `TestCommand.java:491,536-541` | 复用治理开关；75 透传 |
| m4 | TestBatchedMavenFallback：stub `echo "$@"` 空格拼接掩盖 argv 边界；死参数；无 @TempDir；未断言返回码 | `TestBatchedMavenFallback.java:59,89-96,100` | `printf '[%s]' "$@"`；清理死代码；补断言 |
| m5 | selectionStaysCallerScoped 名不副实（未碰派发选择面）+ PROBE 调试残留 | `TestCompileScopeExpansion.java:139-163` | 补端到端选择面断言；删 PROBE |
| m6 | `--paths` 逗号即分隔符、`--` 前缀启发式吞参 | `NopIbMain.java:180-188` | 文档化或改逐 positional |
| m7 | Windows 路径分隔符失配（relativize 产物 `\` vs 前缀匹配 `/`） | `SourceSnapshot.java:119,141`；`CompileCommand.java:69` | rel 统一归一 `/` |
| m8 | 裸 `ib test` 双重全仓扫描（TestCommand 与 runCompile 各扫一次） | `TestCommand.java:220-232,258` | 传递扫描结果复用 |
| m9 | touch 漂移 stat 回写在编译跳过时丢失（每次重哈希）；`exists()` 语义与注释不符且无调用方 | `SourceSnapshot.java:157-162,92` | 无变更路径也允许落盘；修语义或删除 |

## 四、审查确认无问题的点（抽核锚点）

- Files.walk 未开 FOLLOW_LINKS，无符号链接死循环（SourceSnapshot.java:122）。
- `moduleForPath` 最长前缀对嵌套模块正确；`clean --paths` 的 `../` 逃逸路径安全拒绝（CleanCommand.java:75-88）。
- 编译失败不落盘语义正确（CompileCommand.java:244-247,373-375）。
- `-T 1C` 拆参正确、与 MAVEN_GATE 无冲突；`-q` 下 per-module XML 摘要回退链成立（TestCommand.java:515-519）。
- plan-scope preBatched 键恒匹配（同一 plan 来源）；TestCleanCommand 断言到位。

## 五、修复计划

见 `ai-dev/plans/2593-nop-ib-scope-batch-findings-fixes.md`：Phase 1 修 F1/F2/F3（假绿三连），Phase 2 修 F4/F5/F6（收敛与健壮性），Phase 3 修 Minor 全量 + 测试强度补强。完成判据以「每条发现对应一个可回归的红绿钉」为准。

## References

- 提交：`43835ec00b`、`b8f728932f`
- 设计：`ai-dev/design/nop-incremental-build/12-compile-scope-consistency-design.md`、`05-nop-ib-engine-design.md` §三委托形态契约
- 计划：`ai-dev/plans/2592-nop-ib-compile-scope-consistency.md`（本轮审查对象）、`2593-...`（修复计划）
