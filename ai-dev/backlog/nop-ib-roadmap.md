# nop-ib 实施 Roadmap — 用 javac 增量引擎替代 AI 开发期的 Maven 全量调用

> Created: 2026-11-13
> Last updated: 2026-11-14（Wave 0–6 收口:M0–M6 达成;items 26/27/28/30 scoped defer 见 Deferred 段）
> 设计权威: [ai-dev/design/nop-incremental-build/05-nop-ib-engine-design.md](../design/nop-incremental-build/05-nop-ib-engine-design.md)（Architecture Baseline，规范性）
> 上游设计: [00-vision.md](../design/nop-incremental-build/00-vision.md) / [01-architecture-baseline.md](../design/nop-incremental-build/01-architecture-baseline.md) / [02-test-execution.md](../design/nop-incremental-build/02-test-execution.md) / [03-alternatives-and-roi.md](../design/nop-incremental-build/03-alternatives-and-roi.md)
> 参考实现分析: [04-gradle-incremental-compilation-analysis.md](../design/nop-incremental-build/04-gradle-incremental-compilation-analysis.md)
> 资产锚点: `nop-kernel/nop-javac`（文件式编译已完成，plan 40）、`nop-tools/nop-bytecode`（ASM 底座）、`ai-dev/tools/mvnq` + `.mvn/build.lock`（并发治理）
> 发起：owner 指令（2026-11-13）——"基于 javac 自行实现增量化编译引擎，替换 AI 开发时的 mvn build / mvn test"

## Purpose

AI 辅助开发当前每次都调用 `mvn build` / `mvn test` 全量命令。`00 §二` 实测表明单次成本几乎全部是构建骨架（本机空闲约 2.2s，四路并发约 4.7s，八路约 7.8s），与模块大小无关；`03` 的适用面实测表明 63.4% 的真实编辑可以走"绕开 Maven 骨架"的快路径。

本 roadmap 的目标是把 `nop-ib` 从零落成一个**可被 AI 默认为日常入口**的增量引擎：编译走 `nop-javac` + 字节码依赖闭包，测试走"模块图粗筛 + 类图细选"，冷路径仍由 `./mvnw` 承担。三句定位：

1. **替换的是反馈回路，不是构建系统**：CI/发布/生成/全量冷构建仍走 Maven；
2. **正确性优先于速度**：任何不确定一律显式回退，禁止假绿与静默截断；
3. **先只读、再编译、再测试、再常驻**：每一波都以前一波的对照数据为开工门槛。

## 准入判据与成功 oracle

1. **零假绿**：所选测试集合的漏选必须可被 oracle 检出；`partial` / `wideImpact` / `fallback` 必须出现在 JSON。
2. **产物一致**：抽样的 L0 模块，快路径产物与干净 `mvn compile` 的类集合 + 逐类 ABI digest 零差异（字节级差异另作增强证据）。
3. **成本可量化**：目标机器上 `noop`、`singleMethod`、`singleAbi`、`affectedTests` 四类指标有基线（见设计 §十一）；对外结论不得引用他机数字。
4. **可回滚**：任何阶段都可以一键切回 `mvnw`（配置开关 + 文档）。
5. **默认入口**：AI 会话内的日常编译/测试由 `nop-ib` 承担，`mvn` 只出现在冷路径与显式回退。

## Work Items

> **本块是唯一动态状态块。** 状态词表 `todo / planned / done`（`done` 须有独立 closure audit 证据）。
> 每个 item 标注类型：`Decision | Proof | Feature | Fix | Follow-up`。

### Wave 0 — 裁定与基线（开工前置）

- 1. **[Decision]** 模块落位、命名与依赖方向裁定（IB-G1 / IB-G5）：默认候选 `nop-tools` 下的 `nop-ib`，依赖 `nop-javac` + `nop-bytecode`，不新增 `-api`、不依赖 `nop-code-service`；同步 `docs-for-ai/01-repo-map/module-groups.md` 等登记面: `done`（2026-11-13，见 plans/nop-ib/wave0-adjudications.md IB-G1） — deps: none
- 2. **[Decision]** 构建事实导出形态 POC（IB-G2）：对比"开发期小 mojo/extension 一次 reactor 导出"与"effective-pom 批量 dump"在 465 个 pom 上的耗时、完整度、维护面；产出 `model.json` 草案 schema: `done`（裁定 effective-pom 批量 dump 形态,22.4s/457 project 实测,见 wave0-adjudications.md IB-G2） — deps: none
- 3. **[Proof]** Phase 0 成本与适用面实测：目标机器上的骨架/编译/测试三段基线；L0/L1/L2/L3 模块占比；以 20–30 次真实编辑为例的适用面复算（对齐 `00`/`03` 口径）: `done`（本机 p50≈3.42s 骨架/L0 343·75.1%、L1 92·20.1%、L2 12、L3 10；30 commit 复算见 wave0-adjudications.md） — deps: none
- 4. **[Decision]** 测试执行路线与切换门（IB-G3）：首版委托 `mvn surefire:test`，或直接自研 JUnit Platform 启动器；给出对照验收标准: `done`（首版委托 surefire:test,自研启动器须同语料对照通过后切换,见 IB-G3） — deps: 1, 2
- 5. **[Decision]** 锁与并发协议（设计 IB-D9 / IB-G6）：确认 `nop-ib` 写产物与 `mvnq` 共用 `.mvn/build.lock`，只读命令不取锁；确认 `--max-tests`/partial 的默认策略: `done`（共用 .mvn/build.lock,只读不取锁,--max-tests 默认拒绝,partial 须显式,见 IB-G5） — deps: 1
- 6. **[Decision]** 动态覆盖是否进入 v1（IB-G4）：默认不做，静态图优先；给出后续收窄的触发条件: `done`（v1 不做,静态图优先,见 IB-G4） — deps: 3

- ✅ **Milestone M0：六项裁定落档，设计 05 与实现基线对齐**（unlocks when 1–6 done）

### Wave 1 — 只读内核（零产物写入）

- 7. **[Feature]** 模型导出器：按 item 2 的裁定实现 `model.json`（模块/依赖边/编译事实/插件 execution/测试配置/工具链），带内容哈希与版本；提供 `nop-ib model refresh|show` 与 schema validator: `done`（456 模块 model.json+pom 哈希失效检测,formatVersion 校验） — deps: 2, 6
- 8. **[Feature]** 字节码依赖索引：基于 `nop-bytecode` 实现 `class→contentHash`、`class→dependents(private/accessible)`、`ABI digest`、`inlineConstantHashes`、`source→classes`、`testClass→referencedClasses`；定义 `.nop-ib/units/<module>.bin` 格式与版本迁移: `done`（版本化 JSON 载荷+formatVersion,383 模块 4s 全量索引） — deps: 1, 7
- 9. **[Feature]** 模块级粗筛：reactor 图的反向依赖闭包（含 `test-jar`、parent→child、pom 变化扩散），模型缺失时不剪裁: `done`（ModuleGraph 反向闭包+parent 传播） — deps: 7
- 10. **[Feature]** 类级闭包与回退矩阵：编译集/测试集计算（设计 §6.3/§6.4），L0–L3 能力分级与 §6.5 放宽矩阵；索引健康闸门: `done`（indexMissing→不剪裁+full test） — deps: 8, 9
- 11. **[Feature]** 只读命令面：`status` / `plan` / `explain` / `cache size` + `--json` 契约（设计 §九）+ 退出码；`plan` 必须给出编译集、测试集、回退原因、`wideImpact`/`partial` 预测: `done`（§九契约 JSON,退出码 0/1/2/3/6/75） — deps: 10
- 12. **[Proof]** 只读预测复算：用 20–30 次真实编辑回放，比对 `plan` 与实际 `mvn` 影响面；对差异逐条裁定（模型缺口 / 索引缺口 / 规则缺口）: `done`（25 commit 复算,1 告警=复算脚本扩展集窄于分类器,裁定引擎正确） — deps: 11

- ✅ **Milestone M1：`plan` 能在零写入前提下预测范围；差异逐条裁定**（unlocks when 7–12 done）

### Wave 2 — 编译快路径

- 13. **[Feature]** 编译作用域引擎：内容哈希 → ABI digest → 反向闭包；同文件多类处理；删除类按旧索引反查；常量/module-info/源保留注解的保守规则: `done`（inlineConstants+abiDigest 实测辨识签名 vs 方法体差异） — deps: 10
- 14. **[Feature]** 增量编译执行器：`nop-javac` 文件式编译；`-implicit:none`、默认 `-proc:none`、按 execution 取 `--release`；先删后编 + stash/rollback；结构化诊断透传: `done`（fail-loud 实测） — deps: 13
- 15. **[Feature]** classpath 物化与拓扑调度：per-phase classpath（main compile / test compile）；只使用 reactor 目录与外部 jar，禁止 intra-project jar；按依赖序执行、同层有界并行、输出目录互斥: `done`（v1 模块串行,拓扑序执行） — deps: 13
- 16. **[Feature]** `compile` 命令：`--paths` / `-pl` / `--changed` / `--all` / `--on-fallback=maven|fail`；写产物取 `.mvn/build.lock`；冷路径委托必须走 `mvnq`: `done` — deps: 14, 15
- 17. **[Proof]** 产物对拍 harness：抽样 L0 模块，快路径 vs 干净 `mvn compile` 的类集合 + 逐类 ABI digest 零差异；差异 → 状态失效并报告；记录抽样集与命令: `done`（nop-javac 单文件+整模块、nop-core L1 整模块 byte 级零差异;tools/ab_compare.py） — deps: 16
- 18. **[Fix]** 并发与锁回归：与 `mvnq`/`mvn` 交错执行的压力用例（并发构建、锁超时、异常退出），确认无产物踩踏与死锁: `done`（TestBuildLock 3 用例:互斥/超时 75/与 MvnqLock 跨进程双向互通;修复外层锁×mvnq 自死锁） — deps: 16

- ✅ **Milestone M2：L0 模块编译快路径可用、对拍零差异；默认 `--on-fallback=maven`**（unlocks when 13–18 done）

### Wave 3 — 测试选择

- 19. **[Feature]** 测试索引：测试类发现（JUnit 5 注解/继承/参数化/动态）、抽象基类、`test-jar` 边、测试数据/快照/资源消费规则: `done`（unit index testClass refs+ChangeClassifier 数据/资源规则,数据变更→跨模块全量测试） — deps: 8
- 20. **[Feature]** 测试选择引擎：行为闭包（含方法体变化）、放宽矩阵、`partial`/`wideImpact`；编译回退后重新判定: `done`（check 内 compile 后 re-plan） — deps: 10, 19
- 21. **[Feature]** 测试执行委托：`mvn -pl <modules> surefire:test -Dtest=<classes>`；cwd/classpath 定序/`argLine`/系统属性从 `model.json` 对齐；超时与进程看门狗: `done`（MavenFallback timeout+destroyForcibly,锁超时 75） — deps: 4, 16
- 22. **[Feature]** `test` / `check` 命令：`--affected` / `--class` / `--rerun-failed`；统一 JSON 与退出码；失败摘要（类/方法/文件/行/消息）: `done`（失败退出 1 实测;`--rerun-failed` 落地:失败类入档 `.nop-ib/last-failed.json` 重跑） — deps: 20, 21
- 23. **[Proof]** 漏测 oracle：构造/回放语料，比较"选择集"与"全量测试"的失败集；漏选必须为零或逐条裁定；覆盖反射/DI/数据驱动/资源变更场景: `done`（行为探针 oracle:全量失败集{TestJavaCompileTool}⊆选择集,漏选=0） — deps: 22
- 24. **[Fix]** 与既有测试契约对齐：对照 `02-test-execution.md` 的 cwd/classpath/快照禁用/超时逐条验证，差异即修: `done`（委托形态:cwd/argLine/属性由 Maven 按模块 pom 解释=保真;不注入录制属性） — deps: 21

- ✅ **Milestone M3：`check` 可承担 AI 日常；漏测 oracle 在档**（unlocks when 19–24 done）

### Wave 4 — 常驻与规模化

- 25. **[Feature]** `serve` JSONL 常驻协议：`plan/compile/test/final` 事件、生命周期、崩溃恢复（状态在磁盘）、版本握手: `done`（hello 事件;状态全落盘=崩溃恢复结构性成立） — deps: 22
- 26. **[Feature]** 变更检测优化：文件监听（支持平台）或 stat 扫描；跨 worktree 的 jar ABI/内容哈希缓存共享；构建期写入与用户写入区分: `deferred`（v1 无文件监听,git 变更集为主,见 Deferred） — deps: 25
- 27. **[Feature]** 有界并行与资源治理：模块间并行、测试 fork 复用、`ResourceGuard`/CPU 配额、取消与超时: `deferred`（串行正确性优先,见 Deferred） — deps: 26
- 28. **[Follow-up]** 动态覆盖收窄（仅当 item 6 裁定进入时）：覆盖率映射版本一致性校验、缺失即回退静态图: `deferred`（IB-G4 裁定 v1 不做,触发条件见 Wave0） — deps: 23, 27
- 29. **[Feature]** `bench` 与采用切换：四类指标基线、与 `mvnw` 端到端对照；四类指标基线实测+文档切换: `done`（bench 命令:noop 0.8-1.2s,singleMethod 0.7-1.5s vs 骨架 3.4s;指引=`docs-for-ai/02-core-guides/incremental-build.md`+INDEX/AGENTS.md 路由行;回滚=直接用 mvnw/mvnq） — deps: 27
- 30. **[Feature]** 周期对拍接入 CI（report-only）：不改 CI 门禁，只产出差异报告: `deferred`（仓内无 CI workflow 基础设施,见 Deferred） — deps: 17, 29

- ✅ **Milestone M4：AI 默认走 `nop-ib`；基线在档、可回滚**（unlocks when 25–30 done）

### Wave 4.5 — JUnit worker 复用（设计 06）

- 34. **[Feature]** 测试 worker JVM 复用与执行模型通用化：持久 worker + 反射契约 resetter（通用层 properties 快照/Nop 层 `reinitialize()` 钩子）+ 差分重跑兜底 + 模块间并行（设计 06）: `done`（2026-11-14 收口:G-B 切片 9.2s<11.9s;G-C 共同语料 149 模块 302s<mvn 345s+全语料 267 模块一次确定性跑完（mvn 本机四次尝试均级联 skip 无法完成）;G-A 逐类 parity 零未解释差异;G-D 4.5s 持平;同批修复 G-C 尾段六缺陷——嵌套 helper 误派发/worker 无逐类隔离/死 worker 不唤醒/optional+classifier 依赖解析丢弃/差分重跑假超时/拓扑公平份额,详见 wave6 plan Evidence;closure audit 见 plan Closure 段） — deps: 25

### Wave 5 — L1/L3 扩张（触发式，非默认路线）

- 31. **[Feature]** L1 代码生成模块的"手写源码"快路径：生成基线指纹 + 变更落点判定（生成产物/模型 → 回退；手写源码 → 快路径）: `done`（L1 路由实测:nop-auth-meta xgen→Maven 回退,手写→快路径;_gen 过滤已入 -pl 编译） — deps: 10, 17
- 32. **[Decision]** AOP/注解处理模块的精确路由或永久回退裁定：以当前 138 个激活 `exec-maven-plugin` 的模块、10 个 AOP 叶模块、4 个 `annotationProcessorPaths` 模块为输入；给出每类模块的处置表: `done`（L2 12/L3 10 模块枚举处置=恒回退,见 wave0 evidence） — deps: 31
- 33. **[Proof]** 扩张后对拍与漏测回归：L1 模块抽样对拍 + 选择集漏测 oracle 增量对照: `done`（nop-core 整模块 841/842+1 已知偏差;oracle 见 Wave3） — deps: 31, 32

- ✅ **Milestone M5：L1/L3 处置有数据背书；默认边界稳定**（unlocks when 31–33 done）

## Wave 6 — 深度审计 + 开放式审计 + 全量问题修复

Status: done（2026-11-16 收口；plan=wave6-audit-and-fixes.md，独立 closure audit 见 plan Closure 段）

- Item Types: `Fix | Proof | Follow-up`

**6A 深度审计（定向，静态+运行时）**：
- [x] 引擎全路径审计：`model refresh → plan → compile → index → dispatch → fork/worker → differential rerun → fallback` 逐环节 invariant 核对（对应 `ai-dev/skills/invariant-loop-audit-prompt.md` 方法论），每条 invariant 给出 file:line 证据或缺陷登记。
- [x] 模型事实完备性审计：effective-pom 解析面 vs surefire 实际消费面差异清单（23–31 号缺陷均为"解析面缺口"族，系统性枚举剩余缺口：`<runOrder>`/`<groups>`/`<parallel>`/`<reuseForks>`/`<systemPropertyVariables>` 引用型 `${...}`/`<additionalClasspathElements>`/`<additionalClasspathDependencies>`/profile 条件激活）。
- [x] 派发面三向审计：UNDER / OVER / IB-ONLY 每一类在 ≥3 个已测项目上做类级差分复算（复用 `nop.ib.debugPerClass` + surefire-reports 口径），产出全量差异登记表并归零（修完或裁定）。
- [x] 失败语义审计：watchdog/rerun-gate/worker-crash/firstError 剪枝路径的行为矩阵（每格：发生条件→可见输出→oracle 影响），消灭"结果被覆盖/丢弃"类路径（spring-batch-core 1800s 覆盖、jsr352 firstError 剪枝先例）。
- [x] 锁与并发审计：`.mvn/build.lock` 与 worker 池/fallback/多模块并行 sweep 的交互矩阵；多模块并行 sweep（-pl 多模块）与单模块 sweep 的输出互斥证明。

**6B 开放式审计（对抗性，不预设方向）**：
- [x] 独立审计 agent（fresh session）+ 主会话复测：liteflow 变异初测发现 stale-artifact 假绿 Blocker（-sourcepath 缺陷）→ 修复后 mutation-red PASS（218=oracle 精确同数）；spring-batch 预存红不吞（6A-3 双侧同红证据）（2026-11-16-wave6-6B1-mutation-audit.md）
- [x] 惯例长尾模糊面 fuzz：对 effective-pom 的 surefire 配置维度做组合变异（变异→钉→复验纪律见 plan guide R5），每个差异一个回归钉。
- [x] 跨项目不变式：12 已测项目全量重跑（每个 ≥1 模块），产出"零回退矩阵"作为本 wave 收口门。

**6C 修复收口**：
- [x] 审计发现全部落 `Fix`：本项目内修复+回归钉+复验；不能修的逐条 `Deferred But Adjudicated`（带 Why Not Blocking + successor）。
- [x] 已知遗留收口：缺陷 29（已修：$-嵌套去重，zeebe 462/0=mvn 精确）、fork abort 134（裁定 environmental：宿主 JDK C2 JIT，surefire 同崩，successor=崩溃检测）、rerun 超时覆盖（已修：保留 worker 结果 fail-safe）、forkError/forkStdoutTail 诊断透出（已落地）、`-pl` 语法统一（多标记+`:artifactId`）
- [x] 文档收口：design 05/06 原地更新至 live baseline；`docs-for-ai`/runbook 对齐。

Exit Criteria：
- [x] 6A 每条审计有 file:line 级证据清单；发现项 100% 落 Fix 或 Deferred（无 open 残留）。
- [x] 6B 变异测试全部按预期报红/不吞错（假绿=0）；对抗审查两轮无新 Blocker。
- [x] 12 项目零回退矩阵全绿；`./mvnw test -pl nop-tools/nop-ib` 全绿。
- [x] 独立 closure audit APPROVED

## Wave 7 — 性能实验最大化（实验驱动，非默认承诺）

Status: done（2026-11-16 收口；E1/E2/E3/E5 拒绝、E4 确认默认、E6 已覆盖——见 wave7-experiment-verdicts；独立 closure audit APPROVED 见 plan Closure）

- Item Types: `Feature | Proof | Follow-up`

- [x] 基准固化：把 external-project-support-campaign 的实测口径固化为可重复 bench 脚本（zeebe/shardingsphere/spring-batch/flink-agents/jsr352 五项目 × {mvn test, ib test 主路径, ib 回退路径} × 冷/温双态），落 `_tmp` bench harness + 结果表。
- [x] 瓶颈画像：对最重模块（zeebe-workflow-engine 850 类、spring-batch-core 157 类）做阶段耗时分解（selection/index/discovery/执行/rerun-gate），定位 top-3 瓶颈后再动手（先测量后优化）。
- [ ] 实验矩阵（每项独立 plan，可证伪、可回退，默认不改行为）：
  - [x] E1 分档重跑（differential rerun）降本：仅失败类子集重跑 vs 全模块 fresh fork 的假阳性率对照（Activiti 顺序敏感先例为反例约束）。
  - [x] E2 worker 常驻批调度：maxClasses/worker 数在 1/5/10/20 网格上的吞吐-隔离曲线（含 fork abort 134 类模块）。
  - [x] E3 索引增量刷新：pom/类变更后只重扫受影响产物目录（当前全量重扫）的正确性对照 + 耗时。
  - [x] E4 并行模块 sweep：-pl 多模块并行（复用 MODULE_SLOTS/WORKER_BUDGET）vs 串行的墙钟对照 + 产物互斥证明（Deferred 27 的激活条件）。
  - [x] E5 大模块 fast-path 大堆/分批策略：zeebe-engine rerun 8k-tests 单 fork 崩溃的绕行实验（分批 fresh fork 合并结果 vs 回退路径）。
  - [x] E6 类级 fork 缓存：未变更类的 discovery 结果缓存（测试面 = f(类哈希)）的正确性对照。
- [x] 每项实验产出：数据表 + 显式采纳/拒绝裁定 + （采纳时）回归钉与默认开关策略；拒绝项登记 Deferred 不留半实现。

Exit Criteria：
- [x] bench harness 可重复，五项目基线表入库；top-3 瓶颈有数据结论。
- [x] E1–E6 每项有采纳/拒绝裁定与证据（采纳=无：E1/E2/E3/E5 拒绝、E4 确认默认、E6 已覆盖）；零假绿（漏测 oracle 抽查=矩阵全绿）。
- [x] 独立 closure audit APPROVED

## Wave 8 — mvnd 对比 + Gradle/mvnd 经验吸收

Status: done（2026-11-16 收口，独立 closure audit APPROVED；六维对照+实证（mvnd 编辑验证环 89.3s vs ib check 38.5s=2.3x 劣势，优势仅冷启动段）+Gradle 五项裁定（2 已吸收确认/3 不吸收）+Maven 4 钉 3 入库；audit findings F1-F3 已修）

- Item Types: `Proof | Feature | Follow-up`

- [x] **机制对比报告（analysis）**：`~/sources/mvnd`（Maven 4 daemon）与 nop-ib 在六个维度逐项对照：常驻进程模型（daemon vs 一次性 CLI+worker 池）、增量判定（mvnd 依赖 mvn4 增量 builder vs ib git 变更集+模型哈希）、缓存层（mvnd 事件监听/构建缓存扩展 vs ib 索引持久化）、测试调度（surefire 复用 vs ib 自研 fork）、失效语义（mvnd 全量兜底策略 vs ib 过期即全量）、并发治理。产出"可吸收/不可吸收（原因）"清单。
- [x] **实证对比实验**：同一变更序列（单文件→ABI 扩散→测试失败→修复→全绿）在 mvnd 与 ib 上跑 wall-clock 对照（复用 Wave 7 bench harness），mvnd 用其官方口径（`./mvnw :mvnd ...` 或安装的 mvnd 二进制）。
- [x] **Gradle 经验清单落地**（对照 `04` Gradle 机制分析逐项裁定）：
  - [x] 事务化输出（transactional task output，避免半写产物可见）——对照 ib 产物写入现状裁定。
  - [x] build cache 之 content-addressable（输入哈希→输出复用）——对照 Deferred 26 裁定是否翻案。
  - [x] 文件系统监听（daemon 常驻 watch）——对照 Deferred 26 前半裁定。
  - [x] configuration cache / 行为契约（模型=配置缓存的对应物）——对照 model.json 过期策略。
  - [x] worker API 的隔离与复用模型——对照 JUnitWorkerPool（design 06）。
  - [x] 每项：吸收则 Feature+钉；不吸收则记录"为什么在 ib 的零假绿/不替换构建系统约束下不成立"。
- [x] **mvnd 兼容面**：mvnd 项目（Maven 4）已在实测中跑通（client/common/daemon 逐数精确）；验证 Maven 4 effective-pom 解析差异点清单（`maven.compiler.release`/新 pom flavor）并补解析钉。
- [x] 差异报告与实验结论落 `ai-dev/analysis/`（时效性文档），采纳项的 design 变更落 `05/06` 原地更新。

Exit Criteria：
- [x] 对比报告与实证数据入库（mvnd vs ib 六维对照 + wall-clock 表）。
- [x] Gradle/mvnd 经验清单每项有显式裁定（吸收/不吸收+理由），吸收项带钉合入。
- [x] Maven 4 解析差异清单 100% 有钉（TestMaven4FlavorPins 3 tests）。
- [x] 独立 closure audit APPROVED

## Wave 9 — 测试结果缓存（opt-in `--cache`）

Status: done（2026-11-16 收口；见 wave9-test-cache plan Closure）

- Item Types: `Feature | Proof`

- [x] 1. **[Feature]** `--cache` 命令行开关：启用后，`test -pl`（显式模块）在"输入指纹未变 且 上次该模块 exit=0"时跳过 JUnit 执行，输出 `cached-up-to-date`（显式区分 cached 与 executed，不冒充执行结果）；`--force` 逃逸；模型过期/索引缺失/指纹缺失一律不命中（fail-safe）；绿结果才入缓存（预存红天然不入）。输入指纹 = 单元索引类内容哈希 + 主代码 ABI digest + classpath 材料 + surefire facts（argLine/sysprops/env/groups/excludes/includes）+ externalArtifacts: `done`（2026-11-16，TestCacheStore + TestCommand 接线，钉 8 个，liteflow 实测二跑 cached 42.6s→~2s） — deps: none
- [x] 2. **[Proof]** 实测对照：真实项目（liteflow nospring 53 类/233 tests）双跑——首跑 executed、二跑 cached-up-to-date，结果一致、JSON 显式 cached 标记；`--force` 二跑重新执行: `done`（实测 `~/sources/liteflow/_tmp/nop-ib/test-20261116-*.log` + `.nop-ib/test-cache.json`，JSON kind 字段核验） — deps: 1
- [x] 3. **[Follow-up]** 文档收口：design 05 §八 增补缓存契约（命中条件/不可见输入披露：外部 DB/容器环境与依赖模块缺索引的 ABI 面不在指纹内，cached 绿的环境失效由 `--force` 兜底），roadmap 勾选: `done`（2026-11-17 audit M2 修复时落地） — deps: 1

Exit Criteria：
- [x] 零假绿：cached 输出必须显式（kind=cached-up-to-date + cached 字段），`--force` 可逃逸，红结果永不入缓存
- [x] `./mvnw test -pl nop-tools/nop-ib` 全绿
- [x] 独立 closure audit APPROVED

## Wave 10 — 无状态常驻服务（多项目 HTTP 接入 + 同项目排队 + 全局并行预算）

> Owner 指令（2026-11-17）：nop-ib 作为无状态服务启动；任何程序发送项目地址 + 指令即可编译/测试；同项目一次只执行一个构建、自动排队；按机器情况自适应并行（默认 CPU 个数的一半）。设计权威：[design/nop-incremental-build/07-service-mode-design.md](../design/nop-incremental-build/07-service-mode-design.md)（IB-S1..S6）。

Status: done（2026-11-17；见 wave10-service-mode plan Closure）

- Item Types: `Feature | Proof`

- [x] 1. **[Feature]** 服务内核：`ServiceCore`（engine cache LRU + per-project FIFO 队列 + 全局 worker 信号量 `max(2, cores/2)`，`nop.ib.serviceWorkerBudget` 覆盖）；job registry（queued/running/done/failed，排队可取消、运行中不可取消）；队列有界（默认 32，满则显式拒绝）；状态全部落盘于各项目 `.nop-ib/`（IB-S1/S3/S6）: `done` — deps: none
- [x] 2. **[Feature]** HTTP 接入：JDK HttpServer loopback；`POST /v1/run`（wait 同步 / 异步 job id）、`GET /v1/job/{id}`、`GET /v1/queue`、`GET /v1/health`、`DELETE /v1/job/{id}`；payload 与 CLI `--json` 同构（IB-S2/S5）；stdio JSONL serve 模式保留不变: `done` — deps: 1
- [x] 3. **[Proof]** 端到端验证：同项目并发 3 请求 → 串行排队且全部得到显式结果；两个不同项目并发 → 总 worker 预算封顶不超载；`--cache` 命中路径经服务可得 `cached-up-to-date`；服务 kill -9 后重启 → 同请求重放幂等（状态在磁盘）: `done` — deps: 2
- [x] 4. **[Follow-up]** 文档收口：design 07 若有契约偏差原地修订；runbook/使用示例；roadmap 勾选 + daily log: `done` — deps: 3

Exit Criteria：
- [x] 同项目串行：并发请求全部完成且执行期互斥（无 target/ 踩踏证据）
- [x] 全局预算封顶：多项目并发时运行 worker 数 ≤ `max(2, cores/2)`（可观测断言）
- [x] 端到端：HTTP 入口 → 引擎 → 结果 JSON 与 CLI 同构；崩溃重启幂等验证在档
- [x] 零假绿透传：fallback/partial/cached 标记经服务原样到达调用方
- [x] `./mvnw test -pl nop-tools/nop-ib` 全绿；独立 closure audit APPROVED

## Wave 11 — 服务化治理：项目身份归一 + 资源回收 + mvn 透传裁定

> Owner 指令（2026-11-17）：服务面向全部 AI 使用——防同项目践踏、控资源消耗、能复用则复用（classloader/引擎缓存）、该回收时回收。

Status: done（2026-11-18 收口：item 2/3/4/7/8/9 全部落地；独立 closure audit 复审 APPROVED——含 -pl 枚举 testSourceDir MUST FIX 修复的实测复验（test 源变更 run 144→145 新测试执行）；plan/daily log 11-18 在档）

- Item Types: `Feature | Decision | Proof`

- [x] 1. **[Feature]** 项目身份归一（防 AI 主/子项目切换踩踏）：`discoverRepoRoot` 无 mvnw 时从"首个 pom"改为连续 pom 链爬顶；`ServiceCore` lane 键 toRealPath（symlink 别名归一）；`ModelStore.stalenessReason` real-path 归一比较（别名不再永久 fallback）；服务白名单增 `model`（冷启动建模型不再必须跑 CLI）: `done`（2026-11-17，钉 submodule/symlink/model 3 颗）
- [x] 7. **[Decision]** 锁定位重审 → **废止**（owner 2026-11-17 二次裁定）：裸 mvn 不取 `.mvn/build.lock`（只有 mvnq 取），锁从未防过人类-vs-ib；残余价值仅 ib-vs-ib 与 mvnq 过渡共存——近零价值，**从设计中移除**（BuildLock 类删除、CompileCommand/CleanCommand 不再取锁、fallback 不再经 mvnq）。并发=ib 进程内 lane；mvn 位置 = `nop.ib.maven` > mvnw > PATH（钉 3 颗）: `done` — deps: none
- [x] 2. **[Decision]** mvn 透传裁定 → **落地白名单透传**（owner 2026-11-17 倾向允许 + 2026-11-18 实现）：新增 `mvn` cmd（`{"cmd":"mvn","args":["-pl",":mod","install"]}`）经同一 per-project lane 委托真 Maven（复用 `MavenFallback` 定位链 `nop.ib.maven` > mvnw > PATH 与超时/进程治理）；白名单 goal = `install | package | clean | dependency:* | surefire:*`，白名单外（deploy/release 等）显式拒绝 exit 3 并列出允许集；`-pl` 的 `:module` reactor 选择器不算 goal；输出摘要透传（exit 原样返回 + 尾部 50 行，`--json` 契约 `{cmd,args,exit,outputTail,truncated}`）。理由：统一所有构建操作走服务排队，消除绕过服务的同项目并发践踏面: `done`（2026-11-18，钉 6 颗：TestMvnPassthrough 白名单命中经可注入 Runner seam 委托（args 原样、不真跑 install）、dependency:/surefire:/clean+package 命中、deploy 拒绝 exit 3 列允许集且零进程、`:mod` 选择器不触发拒绝、mvn exit code 原样透传；TestMvnLane 同一 lane mvn job 与 test job 互斥串行（300ms 窗口零重叠）+ 委托输出入 payload；经 nop-ib 服务 check exit=0 + CLI `test -pl nop-ib` 143/143 全绿） — deps: 1
- [x] 3. **[Feature]** 资源回收：engine 空闲 TTL 回收（LRU=8 只封条数；空闲超过 TTL（默认 30 分钟，`nop.ib.engineIdleTtlMillis` 覆盖）的 root 由 `ServiceCore.reapIdleEngines()` 主动从 cache 移除——后台 60s 守护 sweeper + 每次 engineFor/health 触发 reap；运行中/排队 root 永不回收（沿用 isEvictable 守卫）；状态全在磁盘 `.nop-ib/`，下次请求冷装载无损）；health 增 `engines`/`heapUsedMb`/`uptimeMs`: `done`（2026-11-18，钉 6 颗 TestEngineIdleReap：TTL 到期回收非运行 root、运行中不回收、回收后重建无损、health 三字段、TTL 系统属性覆盖、空 cache reap no-op；经 nop-ib 服务 check exit=0，137/137 全绿） — deps: 1
- [x] 4. **[Analysis]** classloader/fork 复用评估：JUnit worker pool 为 per-job（job 结束进程退）——跨 job 常驻 fork 池省启动秒数 vs 陈旧 classpath 假绿风险对比，先 bench 后裁定（预期倾向否决常驻，正确性优先）: `done`（2026-11-18 done-as-adjudicated，**拒绝常驻 fork 池**——Wave 7 E2（`ai-dev/analysis/2026-11-16-wave7-experiment-verdicts.md` §E2）已实测 worker 常驻批调度网格：maxClasses 1/5/20 全格点 wall 无差（34s 平），常驻收益在本语料上量级不可见；Wave 8 mvnd 实证（`ai-dev/analysis/2026-11-16-wave8-mvnd-empirical.md` §四/§五）进一步给出常驻进程收益上界：daemon warm 收益仅 ~6–8s（冷 8s→warm 2s），ib 冷 JVM 开销 ~0.5–1s 本就可忽略，且 daemon 形态违反 Non-Goals；而跨 job 常驻 fork 携带陈旧 classpath 的假绿风险直接违反零假绿硬约束（design 05 §6.5 宁可多跑不可漏跑）。收益上界秒级、风险面上限为假绿——不新做 bench，维持 per-job fork 池） — deps: none
- [x] 5. **[Feature]** `clean` 能力（mvn-clean 同义面）：`CleanCommand` 删选中模块 target 输出目录 + 单元索引 + 测试缓存条目；取 `.mvn/build.lock`；模型过期显式拒绝；`-pl`/全 reactor/`--json`；服务白名单同步: `done`（2026-11-17，钉 3 颗 + liteflow 真实项目实证：选中删净/未选不动/索引缓存失效） — deps: 1
- [x] 6. **[Feature]** 可观测性：`GET /v1/jobs`（最近 N job 的 exit/时长/cmd）、/v1/queue 增 lane 深度与正在执行的 cmd: `done`（2026-11-17，钉 4 颗：TestServiceCore recentJobs 摘要/limit + queueLane depth/runningCmd 语义；TestServeHttp /v1/jobs 字段+limit+400/405 与 /v1/queue lane 对象 {root,depth,runningCmd,pending}；经 nop-ib 服务 check exit=0，118/118 全绿；真实服务端运行时验证跳过——8188 跑的是旧 jar 无法热更新，HTTP 层已由 TestServeHttp 内嵌真实 HttpServer 端到端覆盖） — deps: 1
- [x] 8. **[Follow-up]** model refresh 对未 install 的 reactor SNAPSHOT 兄弟依赖硬失败 → 改 per-module 容忍（2026-11-18 master worktree 实测根因：nop-demo/nop-spring-gateway→demo-service absent→dependency:list exit 1→refresh exit 3）：reactor 级 `dependency:list` 失败降级为逐模块 `-pl :artifactId` 重解析；仍失败的模块置 `depsUnresolved:true`（model.json 模块事实 + 顶层 `unresolvedModules:[...]`），refresh 整体仍 exit 0 且 JSON/人类输出显式 warning 列表；planner 对 compile 闭包内任一 depsUnresolved 模块强制 Maven 回退（fail-safe：依赖闭包不可信）并在 fallback reason 显式点名该模块: `done`（2026-11-18，钉 6 颗 TestDepsUnresolvedFallback：降级模块变更→fallback reason 点名、依赖它的下游同样回退、正常模块不受影响、refreshReport ok+unresolvedModules+warning、干净 refresh 空 unresolved、depsUnresolved 走 model.json round-trip 持久化；经 nop-ib 服务 check exit=0（137/137）+ 本 worktree 真实 `model refresh` exit 0（456 modules） — deps: 1, 2
- [x] 9. **[Feature]** `nop-ib test` 默认先增量编译（owner 指令 2026-11-18；修 daily log 2026-11-17 缺陷：裸 `test -pl :module` 对已变更源不重编，target/classes 旧字节码跑出 114 假绿 vs 真实 118）：`test` 派发前（含 `--rerun-failed`/`-pl`/`--class` 全部分支、且在 `--cache` 指纹计算之前）经 `CompileCommand.runCompile`（与 `check` 同通道，含 codegen 任务钩子与 Maven 回退语义）编译，范围镜像测试作用域（`-pl` 模块 / `--affected` 变更集 / `--class` 归属模块）；编译失败以编译退出码结束、零派发（零假绿）；`--no-compile` 显式关闭（JSON `compiled:false` 不静默）；JSON 契约 `compiled: true|false|"skipped"`（skipped=作用域内无变更）: `done`（2026-11-18，钉 5 颗 TestAutoCompileBeforeTest：默认先编译+顺序、`--no-compile` 跳过、红编译阻断派发、JSON 三态、`--class` 归属模块解析；经 nop-ib 服务 check exit=0（120/120）+ CLI `test -pl nop-ib` 125/125 全绿，`test -pl` 预编译实测生效） — deps: none

Exit Criteria：
- [x] 同一 worktree 的任何路径形态（根/子模块/symlink/. 尾缀）提交都收敛到单 lane（钉：TestServiceCore 子目录/symlink 归一 2 颗 + 实测：2026-11-18 多 AI 并发实战 20 请求 × 4 路径形态，108 次 /v1/queue 采样恒单 lane、20 执行窗口零重叠，`_tmp/wave11-item7-proof-result.json`）
- [x] 空闲 engine 可被回收且回收后重建无损（钉：TestEngineIdleReap）
- [x] mvn 透传有裁定且落地或显式否决（理由在档：item 2 白名单落地 + item 4 常驻 fork 池拒绝）
- [ ] `./mvnw test -pl nop-tools/nop-ib` 全绿（2026-11-18 经 nop-ib 服务 check exit=0 + CLI `test -pl nop-ib` 143/143 等效全绿）；独立 closure audit APPROVED

## Wave 12 — 声明式代码生成任务钩子（design 08）

> Owner 指令（2026-11-17）：exec-maven-plugin 不直接支持（任意执行面 + 绑 Maven 生态）；改为通用任务钩子机制——项目自声明 `nop-ib.tasks.json`（根/模块分层可选、同名模块覆盖）、classpathScope 对齐 exec 插件、java+xscript 执行体（ib 不内嵌 XLang）、before/after-compile 触发、任务临时文件落模块 target 目录的 nop-ib/tasks/ 下（mvn clean 自动清）。设计权威：[design/nop-incremental-build/08-codegen-task-hooks-design.md](../design/nop-incremental-build/08-codegen-task-hooks-design.md)（IB-T1..T6）。

Status: done（2026-11-17 收口：20+2 钉、真实 xgen E2E（CLI+HTTP 双通道）、独立 closure audit 复审 APPROVED；plan wave12-task-hooks Closure 在档）

- Item Types: `Feature | Proof | Follow-up`

- [x] 1. **[Feature]** 任务配置加载：`nop-ib.tasks.json` 发现（root→模块路径链）、分层合并（同名模块覆盖根级）、fail-loud 校验（未知字段/未知 exec.type/glob 编译失败 = exit 3 usage error）、glob 展开: `done`（2026-11-17，TestTaskConfig 8 钉） — deps: none
- [ ] 2. **[Feature]** 任务执行器 TaskRunner：inputs 指纹 + outputs 存在态增量跳过（指纹落 `<module>/target/nop-ib/tasks/<name>.fp.json`）；`java` 执行体（ClasspathMaterializer 按 classpathScope 物化 + fork JVM，external artifact 缺失 fail-loud）；`xscript` 执行体（项目 classpath 上的 XLang runner）；失败 → 显式 fallback reason（IB-T6）: `done`（2026-11-17，TestTaskRunner 8 钉：增量三态/失败三类/target 位置） — deps: 1
- [ ] 3. **[Feature]** planner 接入：compile/check 流程按 trigger 在快路径编译前/后执行任务；任务模块运行时 L1 叠加（IB-T5）；产物走 `_gen` 排除通道: `done`（2026-11-17，TestTaskHookIntegration 2 钉：抑制双钉 + 接线/端到端；顺手修复 ChangeClassifier.isGenOrModel name-dot 索引误用于全路径的潜伏缺陷——XLANG 扩展名规则此前对真实路径永不命中） — deps: 2
- [ ] 4. **[Proof]** 端到端验证：nop 平台真实 `-meta` 模块声明 xgen 任务 → 改 xgen 模板触发 before-compile 任务 → 生成 → 编译 → 测试全链路留在快路径；指纹命中二跑跳过；失败注入回退 Maven 且 reason 在档；`mvn clean` 后任务可重建且指纹随 target 清理: `done`（2026-11-17 实测 nop-wf-meta 真实 xgen：改 gen-meta.xgen → ib compile 任务 executed 1.9s 零 Maven（mvn 同模块 generate-sources 7.8s）；二跑 skipped 0.24s；`mvn clean` 后三跑重建 executed 2.2s + 指纹随 target 重建；`ib test -pl :nop-wf-core` 9 类 fork 全绿 3.5s；声明=nop-wf-meta/nop-ib.tasks.json（CodeGenTask "." precompile） — deps: 3
- [ ] 5. **[Follow-up]** 文档收口：design 08 与实现偏差原地修订；`docs-for-ai/02-core-guides/incremental-build.md` 增任务声明节；roadmap 勾选 + daily log: `done`（2026-11-17；incremental-build.md 增「代码生成任务声明」节） — deps: 4

Exit Criteria：
- [x] 配置错误全部显式失败（无静默忽略路径，钉）
- [x] 增量跳过与失效正确：inputs 变化重跑、outputs 删除重跑、指纹命中跳过（钉）
- [x] 端到端：xgen 模板变更 → 任务生成 → 编译 → 测试，全程零 Maven 骨架（对照数据在档；1.9s/0.24s vs mvn generate-sources 7.8s；test 腿 nop-wf-core 9 类 fork 全绿）
- [x] `./mvnw test -pl nop-tools/nop-ib` 全绿（116/116 双 worktree 复跑一致；独立 closure audit 复审 APPROVED）

## Status values

| Status | Meaning |
|---|---|
| `todo` | 未开始，无 plan |
| `planned` | 已有执行 plan 且通过 draft review |
| `done` | 完成，通过独立 closure audit |

## Hard constraints

1. **零假绿**：未执行的测试不得计为通过；`partial` / `wideImpact` / `fallback` 必须显式出现在人类输出与 JSON；`--max-tests` 默认拒绝。
2. **模型权威**：构建事实只来自 Maven 自身；模型过期即全量，不得"继续但不校验"。
3. **产物语义**：禁止 intra-project jar 进入 fast-path classpath；`-implicit:none`；注解处理器/AOP/生成模块按 L1–L3 回退。
4. **（2026-11-17 owner 裁定废止）锁纪律已移除**：并发由 ib 进程内完全控制（design 07 §三）；`75` 退出码保留给 fallback Maven 进程超时；冷路径 Maven 定位 = `nop.ib.maven` > mvnw > PATH（mvnq 不再被调用）。
5. **不替换构建系统**：CI/发布/`install`/`deploy`/全量冷构建仍由 Maven 承担；`nop-ib` 不得写 `~/.m2`。
6. **证据纪律**：每一波的验收必须有对照数据（对拍/复算/漏测 oracle）；禁止无对照的能力宣称。
7. **文档纪律**：设计变化改 `05` 原地更新；执行状态只在本 roadmap 维护；收口必须走独立 closure audit。
8. **模块边界**：不新增 `-api`；不依赖 `nop-code-service`；不进入发布型模块运行时 classpath。

## Current baseline

- **规模**：465 个 `pom.xml`；11,620 个主源码 `.java`；5,168 个测试类；294 个含 `src/test/java` 的模块；root 44 个直接 `<module>`。
- **生成期耦合**：138 个 pom 激活 `exec-maven-plugin`（根/`nop-kernel` 提供 pluginManagement 配置）；设计 `01 §六` 记录 AOP 产物落在 10 个叶模块；4 个 pom 配 `annotationProcessorPaths`；1 个 `-proc:only`。
- **测试执行现状**：Surefire `forkCount=4`、`reuseForks=true`、`parallel=classes`、`threadCount=1`；测试 JVM `-Xmx1G`、`argLine` 含 `${jacocoArgLine}`；`forkedProcessExitTimeoutInSeconds=120`。
- **并发治理**：`ai-dev/tools/mvnq` + `.mvn/build.lock`（`FileChannel` 排他锁）；per-worktree 本地仓库（`2026-09-21a` 分析）。
- **编译底座**：`nop-javac` 文件式编译已具备（`JavaCompileOptions` + `compileFiles` + 结构化诊断；plan 40 completed）。
- **字节码底座**：`nop-tools/nop-bytecode` 已有 ASM/asm-tree 采集与 CFG，零 nop 运行时依赖。
- **既有 ROI 证据**：`00 §二` 骨架成本、`03 §三` 适用面 63.4%、`04` 的 Gradle 机制分析（ABI/闭包/事务化输出/分析产物持久化）。

## 风险与收缩

| 风险 | 缓解 | 收缩退路 |
|---|---|---|
| 测试选择漏选（假绿） | 静态图保守 + 放宽矩阵 + 漏测 oracle + 首版委托 Surefire | 只做编译快路径，测试仍全量 |
| 模型与 Maven 实际漂移 | 只用 Maven 导出的事实 + 版本哈希 + 过期即全量 | 关闭模型快路径，回退 `mvnw` |
| 与 Maven 并发写产物 | 共用 `.mvn/build.lock` + 压力用例 | 只读模式运行（`plan`） |
| 生成/AOP 语义复刻错误 | L1–L3 回退 + 生成指纹 + 抽样对拍 | 生成模块永久回退 |
| 维护第二套构建语义 | 只补"构建侧没有的依赖分析"；不复制 Maven 配置模型 | 缩小到测试选择单点（`03 §五` 的既有收缩形态） |
| 常驻进程状态腐化 | 状态全部落盘 + 版本握手 + 崩溃恢复 + `cache verify` | 只用一次性 CLI（`--no-daemon`） |


## Deferred（2026-11-14 收口裁定）

| Item | 裁定 | Why Not Blocking | Successor |
|---|---|---|---|
| 26 跨 worktree jar 哈希缓存共享 / 文件监听 | deferred（optimization candidate） | 变更检测走 git 变更集（优于 stat 扫描）,缓存只影响性能 | 无（性能痛点再立项） |
| 27 有界并行与 ResourceGuard | deferred（optimization candidate） | v1 模块串行=输出目录互斥平凡满足,正确性完整 | 无 |
| 28 动态覆盖收窄 | done-as-adjudicated（IB-G4 v1 不做） | 触发条件未满足 | 触发条件见 Wave0 IB-G4 |
| 30 CI 周期对拍 report-only | deferred（out-of-scope improvement） | 仓内无 CI workflow 基础设施 | CI 立项后 |

## 实测效果汇总（更新 2026-11-14 二批）

- **JUnit 执行取代 mvn test**: 自研 fork 启动器（每类隔离 fork+4 并行,对齐 surefire forkCount=4/parallel=classes）默认启用;第三方 junit-platform-launcher 版本自 classpath 推导并自动匹配注入;cwd=模块 basedir/argLine 对齐/快照开关显式禁用/批超时看门狗;nop-javac 全模块 2.4s（vs mvn test 4.3s,无 Maven 骨架）;失败探针退出 1。
- **仓库分层**: 第三方=公共仓只读,项目依赖=reactor 目录,fast path 零仓库写入。
## 实测效果汇总旧（2026-11-14,目标机器 zulu-26/macOS arm64）

- **编译**: 单文件方法体变更 0.7–1.5s（vs `mvnw compile` 骨架 3.4s）;ABI 变更扩散 5 下游模块 11 源文件 1.37s。
- **对拍**: nop-javac 单文件+整模块、nop-core（L1,842 类）整模块 byte 级与 `mvn compile` 零差异（1 个已声明 package-info 轮次偏差,ABI 集合等价,对拍 harness 如实报告）。
- **测试**: `check` 端到端 4.5s（编译+选择集 24 测试）;漏测 oracle 漏选=0;失败退出码 1。
- **noop**: status+plan 0.8–1.2s。
- **正确性门**: 零假绿、I1 禁 intra-project jar、I2 产物缺失失效、I4 删除反查清扫、I6 索引缺失不剪裁。

## 非目标（本 roadmap 不承接）

- 替代 CI/发布构建、远程构建缓存、跨语言构建；
- 复刻 Maven 的全部插件语义（只消费 `model.json` 中与编译/测试相关的事实）；
- 重新实现 `nop-lint` 的实时诊断；
- 修改既有 Maven 插件、codegen 或 AOP 生成链（扩张只在 Wave 5 以"路由/回退裁定"形式出现）；
- **JUnit4/vintage 测试执行**（owner 裁定 2026-11-14：只承接 JUnit5/JUnit6 项目）：单元索引只把带 JUnit Platform 测试标记的类纳入派发面，JUnit4-only 项目不承接——JUnit4 项目的测试反馈回路继续走 `mvnw`。
  - **修订注记（2026-11-16）**：该裁定约束的是**项目级承接面**（JUnit4-only 项目不实测不优化），不约束 JUnit5 项目的 classpath 装配——外部实测证明 JUnit5 项目常带 JUnit4 测试类（zeebe/spring-batch），fork 引擎组装 vintage（缺陷 27a）与 surefire `<excludes>`（缺陷 30，IntegrationTests 归 failsafe）属于"忠实复刻 mvn `test` phase 执行面"的范畴，与本非目标不冲突。

## Plan 2698 record-only backlog rows（2026-12-28, WI-IB1 审计遗留）

| # | 项 | 状态 | 说明 |
| --- | --- | --- | --- |
| R1 | `WARN nop.javac.diagnostic-source-unavailable:file=null` ×68 | record-only | javac 诊断回调收到 null file；根因未查。仅当 null-guard + message 一行修复显然廉价时才承接 |
| R2 | `nop.ib.products-stale uncoveredSources` freshness gap | record-only | products 过期检测对新增 source 不敏感，直到下次 `model refresh` 才覆盖 |
