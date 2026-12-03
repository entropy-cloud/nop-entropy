# 2602 nop-ib 独立审计修复 + JFR 性能递归优化

> Plan Status: draft
> Last Reviewed: 2026-12-04
> Source: `ai-dev/audits/2026-12/2026-12-04-0658-deep-audit-nop-ib/summary.md`（4 路独立盲审，未读既有审计记录；IB-A-001..044）+ JFR 基线 `_tmp/nop-ib-jfr/idle-recording.jfr`
> Related: `ai-dev/plans/2600-nop-ib-deep-audit-remediation-and-hardening.md`（completed，上一轮 18 缺陷族）、`ai-dev/plans/2601-nop-stream-nop-ib-perf-convergence.md`（方法论：≥2% 实测纪律 / 机械性直接收割）

## Purpose

关闭独立审计发现的所有 P0/P1 假绿通道与资源缺陷（IB-A-001..016、025），收割 JFR/代码证据支持的机械性性能项（IB-A-017..024、037），批量修复低成本 Minor，递归 JFR 复测验证无回退，最终零已知假绿通道 + 无新增 ≥2% 回归。

## Current Baseline

- 2026-12-04 live repo：nop-ib 全测试绿（`test -pl nop-ib --force` 22.4s exit=0）；服务运行中 GC 后堆 ~55MB。
- 审计发现 1 Blocker + 25 Major（编号 IB-A-001..025）+ 约 25 Minor/Watch（IB-A-026..044 + 分区报告 m1-m9/watch 项），全部带 file:line 证据。
- JFR 热点：`FastHash.hash`、`IncrementalCompileExecutor.productsFresh/ensureReactorDeps`、`SourceSnapshot.isDirty/scan`、`UnitIndex.classesOfSource`；分配大头为 javac 本体（nop-ib 自身常驻健康）。
- 既有回归钉子：`TestSourceSnapshotVerification`、`TestTestCacheStore`、`TestCrossModuleTestImpact` 等（2600 落地），修复不得削弱其断言。

## Goals

- IB-A-001..016、025（P0/P1 正确性 + 资源）全部修复并有 focused 测试守护。
- IB-A-017..024、037（性能）机械性收割落地，行为等价 + focused 测试；JFR 复测确认热点消除或下降。
- 低成本 Minor 批量批（IB-A-032..044、m1-m9 选择项）落地；其余明确裁定。
- 全程 nop-ib 服务验证，`test -pl nop-ib` 全绿。

## Non-Goals

- 不做 wire 格式/状态文件格式不兼容演进（指纹格式演进仅以 fail-safe 未命中方式落盘迁移）。
- 不重构单 fork/worker 双路径为统一执行器（IB-A-002/003 修复以最小 diff 落地；统一执行器为 successor 候选）。
- 不动 nop-commons `SegmentGlobPathMatcher` 的共享语义（IB-A-008 在 nop-ib 的 GlobMatcher 侧做局部修正 + 用例钉住，另登记 nop-commons successor）。
- 不做 UnitIndexer 增量扫描、JDK-only refs 裁剪等大型设计改进（Deferred But Adjudicated）。

## Scope

### In Scope

- `nop-tools/nop-ib/src/main/java/io/nop/ib/**` 及其测试目录
- `nop-kernel/nop-commons`：仅当 IB-A-008 决定在源头修时才触碰（默认不触碰，见 Non-Goals）
- `ai-dev/audits/evidence/nop-ib-2602/`：JFR before/after 数据
- `docs-for-ai/02-core-guides/incremental-build.md`：契约面变化同步

### Out Of Scope

- nop-ib 以外业务模块；HTTP handler 层重构；`bin/` 分发脚本（除必要同步）

## Execution Plan

### Phase 1 - 假绿通道关闭（IB-A-001..005、025）

Status: planned
Targets: `junit/IbJUnitRunner.java`、`junit/JUnitWorkerPool.java`、`cli/TestCommand.java`、`scope/ScopePlanner.java`、`cli/BenchCommand.java`

- Item Types: `Fix`

- [ ] IB-A-001：两处监听器对容器 FAILED 计入 failures（记 class + 容器 displayName），`executionSkipped` 计入 skipped；focused 测试：`@BeforeAll` 抛异常的类必须报 failure 且 exit≠0、不入 GREEN 缓存
- [ ] IB-A-002：worker 池路径 `missingClasses` 非空（排除 excluded 误报）→ 触发与单 fork 相同的 Maven test-compile 重试，仍缺则判 FAILED；focused 测试钉住
- [ ] IB-A-003：worker `executeClass` 复用单 fork 的 found/missing 判定（discover 兜底），结果文档携带 excluded 分类；tag-excluded 类不再入 missing
- [ ] IB-A-004：exit-2 字节码指纹对拍快照路径以 `engine.getRepoRoot().resolve(...)` 绝对化；focused 测试在 cwd≠repoRoot 下验证快照可取、gate 生效
- [ ] IB-A-005：`isWidenedModule` 改为先全局扫描 changedModuleIds 判定 GEN_OR_MODEL/TEST_DATA 存在性，再叠加 per-module MAIN 规则；回归测试断言"变更集字母序翻转后扩大结果不变"
- [ ] IB-A-025：`BenchCommand` 探针编辑恢复改 try/finally，restore 失败并入 verdict

Exit Criteria:

- [ ] 六项修复落地，focused 测试对修复前行为可判别（变异探针纪律：注释目标行 → 钉子红 → 恢复 → 绿，恢复后 grep 校验）
- [ ] `ib-run check` + `test -pl nop-ib --force` 全绿（既有 273 测试 + 新增钉子）
- [ ] 既有缓存/快照/跨模块钉子（TestTestCacheStore/TestSourceSnapshotVerification/TestCrossModuleTestImpact）未削弱
- [ ] No owner-doc update required（行为向 surefire 语义对齐，无新契约）
- [ ] `ai-dev/logs/` 条目已更新；本 Phase 独立提交

### Phase 2 - 缓存指纹与安全边界（IB-A-006..010、009/008 局部）

Status: planned
Targets: `cli/TestCacheStore.java`、`tasks/TaskRunner.java`、`tasks/GlobMatcher.java`、`model/IbModel.java`、`model/ModelStore.java`

- Item Types: `Fix`

- [ ] IB-A-006：surefire ACLE 逐条折入指纹（`#acle:` 维度，v3 格式内新增字段，旧指纹 fail-safe 未命中即可）
- [ ] IB-A-007：`nop-ib.config.json` 的 test 子对象内容哈希折入 RUNTIME_DIMS
- [ ] IB-A-009：xscript 路径检查改组件级（`Path.startsWith` 或 relativize 无 `..` 前缀）；focused 测试 `/repo-evil` 用例红→绿
- [ ] IB-A-008（局部）：nop-ib `GlobMatcher` 对 `**/` 段对齐语义加修正/测试钉子（`a/**/b` 不匹配 `a/xb`）；若 nop-ib 侧无法局部修正则登记 nop-commons successor 并写明影响面
- [ ] IB-A-010：`IbModel.fromMap` 校验 FORMAT_VERSION，不匹配 fail-loud 给 `model refresh` 指引（对齐 UnitIndexStore 模式）
- [ ] IB-A-042：`TaskFingerprint.save` 改 AtomicFiles 原子写
- [ ] 指纹兼容性验证：改动后旧缓存全部 fail-safe 未命中（首轮跑一次全量确认，不影响正确性）

Exit Criteria:

- [ ] 全部落地 + focused 测试（含 `/repo-evil` 逃逸用例、FORMAT_VERSION 拒收用例、ACLE/config 变更使指纹失效用例）
- [ ] `ib-run check` + `test -pl nop-ib --force` 全绿
- [ ] No owner-doc update required（指纹维度变更属正确性修复；incremental-build.md 缓存描述段落核对无冲突）
- [ ] `ai-dev/logs/` 条目已更新；本 Phase 独立提交

### Phase 3 - 资源与健壮性（IB-A-011..016、013/014/015 为主）

Status: planned
Targets: `service/ServiceCore.java`、`service/ProjectQueue.java`、`service/JobRegistry.java`、`model/ModelRefresher.java`、`util/BoundedTailBuffer.java`、`cli/JUnitForkExecutor.java`

- Item Types: `Fix`

- [ ] IB-A-011：job `execute()` 开头 `Thread.interrupted()` 清中断状态；focused 测试：cancel 后同 lane 下一个 job 正常完成
- [ ] IB-A-012：lane 空闲回收（depth==0 且空闲超 TTL → shutdown + lanes remove；进行中 lane 不受影响）；复用既有 engineIdleReap 线程；focused 测试对齐 TestEngineIdleReap 形态
- [ ] IB-A-013：JobLog 落盘加字节上限（超限截断 + 尾部保留，与内存 mirror 语义一致）；启动时清理 `.nop-ib/jobs/` mtime 超过 TTL 的孤儿日志
- [ ] IB-A-014：`ModelRefresher.runMaven` 输出改 BoundedTailBuffer（超限标记，依赖解析失败走既有 depsUnresolved fail-safe 通道）
- [ ] IB-A-015：超时/失败杀进程树（复用 ProcessTracker.killProcessTree）
- [ ] IB-A-016：cancel 后由执行线程响应中断时对自身 root 再做一次 killAll 收尾（消除快照后 spawn 逃逸窗口）
- [ ] IB-A-021：logTail 改尾部块反向扫描（RandomAccessFile），不全量读
- [ ] IB-A-022：BoundedTailBuffer 饱和路径改批量截断（低水位），消除 O(n·maxChars) 搬移
- [ ] m1：JUnitForkExecutor resultFile 纳入 finally 清理

Exit Criteria:

- [ ] 全部落地 + focused 测试（cancel→next-job 用例、lane 回收用例、日志截断/孤儿清理用例、超时杀树用例）
- [ ] `ib-run check` + `test -pl nop-ib --force` 全绿；手动验证：服务 cancel 一个长 job 后 health 正常、无孤儿 java 进程（ps 抽查）
- [ ] No owner-doc update required（`docs-for-ai/02-core-guides/incremental-build.md` 并发模型段核对：lane 回收不改变"per-project FIFO 串行"契约，若表述需补充回收语义则一并更新）
- [ ] `ai-dev/logs/` 条目已更新；本 Phase 独立提交

### Phase 4 - 性能收割（IB-A-017..020、023、024、037）+ JFR 递归复测

Status: planned
Targets: `compile/IncrementalCompileExecutor.java`、`scope/ScopePlanner.java`、`index/UnitIndex.java`、`index/UnitIndexer.java`、`tasks/TaskRunner.java`

- Item Types: `Fix`

- [ ] IB-A-017：per-run 缓存 `productsFresh` 结果（freshThisRun set）、pom 文本、`generatedJavaFiles` 结果
- [ ] IB-A-019：per-run 缓存 `capabilityLevel`；`hasXgenTemplates` 的 basedir walk 排除 `target/`
- [ ] IB-A-018：orphan sweep 仅在删除事件或模块级重建时执行（增量单文件路径跳过全树 walk）
- [ ] IB-A-020：`UnitIndex` 预建前缀→outer 索引消除 O(n²)；memo 贯穿复用
- [ ] IB-A-037：`hasRecompiledDependency` 等改用一次性构建的 ga→module 映射 BFS
- [ ] IB-A-023：`hashInputs` 改流式 digest（8KB buffer）
- [ ] IB-A-024：`collectSignature` Pattern 提为 static final
- [ ] IB-A-016 对应行为等价 focused 测试；每项以 focused 测试守护（含排序/集合语义不变断言）
- [ ] JFR 递归复测：修复后重跑同负载（check/test --force）采样，对比热点样本数与耗时；若出现新的 ≥2% 可收割热点则回到本 Phase 首项迭代，直至无 ≥2% 低风险项（收敛判据沿用 2601 纪律；数据入 `ai-dev/audits/evidence/nop-ib-2602/`）

Exit Criteria:

- [ ] 全部落地，行为等价（focused 测试全绿）；单文件 `check` 与 `test -pl nop-ib --force` 耗时不劣于基线（±3% 噪声带）
- [ ] JFR 复测：`productsFresh`/`ensureReactorDeps` 不再位于执行采样前 5 热点（或样本数下降 ≥50%），数据入 evidence
- [ ] 无 owner-doc update required（纯性能等价；若 orphan sweep 跳过条件构成行为变化则升级裁定并同步 incremental-build.md）
- [ ] `ai-dev/logs/` 条目已更新；本 Phase 独立提交

### Phase 5 - Minor 批量批 + 收敛裁定 + 文档同步

Status: planned
Targets: 分区报告 Minor 项、`docs-for-ai/02-core-guides/incremental-build.md`、`ai-dev/audits/2026-12/2026-12-04-0658-deep-audit-nop-ib/summary.md`（状态回写）

- Item Types: `Fix | Decision`

- [ ] Minor 低成本批：IB-A-032（git stderr 排空）、033（#sweep-failed 键清理）、036（test package-info 发射）、038（UncheckedIOException→NopIbException）、039（根模块 `_gen/` 前缀双写法）、040（javadoc 修正）、041（FastHash 尾块改 P1 + 注释）、043（testSourceDir 传入替代前缀猜）、044（ModelStore.load 捕获+指引）、m4（argLine 仅剥包裹引号对）、m6（未知 flag 报 usage error）、m7（指纹折入完整 version）、m9（TestRun 显式 indexRecovered boolean）
- [ ] 裁定项逐条落状态（landed / watch-only / successor）：IB-A-026..031、035、m2/m3/m5/m8、W1-W5 及分区报告 Watch 项
- [ ] IB-A-035：fallbackReason 聚合——若最小 diff 可行则实施，否则裁定为 successor（写明理由）
- [ ] `docs-for-ai/02-core-guides/incremental-build.md` 与实现核对同步（缓存指纹维度、lane 回收语义、日志 TTL）
- [ ] 审计 summary.md 状态回写（Status: open → remediated-by-plan-2602，逐项标注处置）
- [ ] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0

Exit Criteria:

- [ ] Minor 批全部落地或显式裁定；`test -pl nop-ib --force` 全绿
- [ ] owner docs 核对无 drift（或已同步）；link check 绿
- [ ] `ai-dev/logs/` 条目已更新；本 Phase 独立提交

## Closure Gates

- [ ] 全部 in-scope P0/P1（IB-A-001..016、025）已修复并有 focused 测试
- [ ] 全部 in-scope 性能项已收割或量化裁定（≥2% 纪律）
- [ ] 不存在被静默降级的 live defect（Deferred But Adjudicated 区逐条有理由）
- [ ] JFR 递归复测收敛证据入 evidence 目录
- [ ] owner docs 同步或显式 No owner-doc update required
- [ ] 独立子 agent closure-audit 完成并记录证据（fresh session）
- [ ] Anti-Hollow：focused 测试验证修复行为（非仅编译通过）；`scan-hollow-implementations.mjs --severity high` 退出码 0
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0
- [ ] `ib-run check` + `test -pl nop-ib --force` 全绿（构建验证走 nop-ib 服务；`./mvnw` 打包级验证仅 Closure 时跑一次 `./mvnw test -pl nop-tools/nop-ib -am` 作最终确认）

## Deferred But Adjudicated

### IB-A-008 源头修正（nop-commons SegmentGlobPathMatcher）

- Classification: `out-of-scope improvement`（共享类语义变更需独立评估全部调用方）
- Why Not Blocking Closure: nop-ib 侧以局部修正+测试钉子消除自身风险面（Phase 2）
- Successor Required: `yes` — 登记至 `ai-dev/backlog/`（nop-commons glob 语义审计）

### UnitIndexer 增量扫描（(path,size,mtime) 跳过未变 class 文件）

- Classification: `optimization candidate`
- Why Not Blocking Closure: 全量索引 4s 且 refresh 频率低；收益模型需独立实测
- Successor Required: `no`（backlog 登记）

### ClassInfo.refs JDK-only 裁剪 / fork-logs LRU / health rejectedTotal

- Classification: `optimization candidate` / `watch-only residual`
- Why Not Blocking Closure: 常驻面实测健康（GC 后 55MB）；磁盘增长有 `_tmp` 清理通道
- Successor Required: `no`

### 单 fork / worker 双路径统一执行器

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: IB-A-002/003 以最小 diff 关闭假绿通道；统一重构风险/收益比不支持本计划内做
- Successor Required: `yes`（backlog 登记）

## Non-Blocking Follow-ups

- 分区报告 Watch 项逐条处置记录（Phase 5 裁定表）
- nop-ib HTTP handler 层独立审计（本次范围外）

## Closure

Status Note:（关闭时填写）
Completed:

Closure Audit Evidence:
- Reviewer / Agent:
- Evidence:
