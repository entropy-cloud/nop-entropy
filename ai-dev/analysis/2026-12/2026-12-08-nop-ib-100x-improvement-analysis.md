# nop-ib 提升百倍速度与稳定性：结构性改进点分析

> Status: resolved
> Date: 2026-12-08
> Scope: `nop-tools/nop-ib`（服务架构 / 编译管线 / 测试执行 / 缓存 / Maven 回退）
> Conclusion: 已裁定并部分落地。近期共识项 W2（超时单源化）/ V4+W4（ib-run sh+Java 客户端）/ W5（队列 429 背压可观测）已由 plan 2609 落地（`ai-dev/plans/2609-ib-client-java-timeouts-backpressure.md`）；V1/V2/V3/V5/V6/W1/W3/W6/W7 按推荐路线另立 successor。瓶颈判断不变：**每轮重扫/重算的 O(全仓) 固定成本、串行 lane、进程 spawn 风暴、客户端固定延迟**；稳定方向：状态持久化、事件驱动变更检测、单源超时常量、可移植客户端。

## Context

- 用户要求评估 nop-ib 还有哪些可改进之处，目标是"比现在快一百倍且稳定一百倍"。
- 涉及模块：`nop-tools/nop-ib`（约 19k 行 main + 14k 行 test，60 个类），服务化形态部署于 `~/nop-ib`。
- 约束：快路径与 Maven 字节级对拍零差异的正确性红线（见 `docs-for-ai/02-core-guides/incremental-build.md` 正确性语义节）；IB-FIX-1..11 已封堵一批稳定性事故。
- 证据来源：本轮代码走读（全部 file:line 证据）+ `docs-for-ai/02-core-guides/incremental-build.md` 实测基线 + git log（IB-FIX 系列）。

## 现状基线（实测，勿外推）

- noop（status+plan）0.8–1.2s；单文件方法体编译 0.7–1.5s；ABI 扩散 5 下游 11 文件 1.37s；`check` 端到端 4.5s。
- `model refresh` 52s（457 reactor project），历史最差 41.6 分钟（commit `481d478cce` 引述的全量索引事故）。
- `test` vs `mvn test`：4 模块切片中位数 9.2s vs 11.9s；全语料 267 模块 nop-ib 一次跑完而 mvn 四次尝试均失败级联。
- 能力分级：L0 快路径 343 模块 / L1 xgen 92 / L2 注解处理器 12（恒回退）/ L3 AOP 10（恒回退）——约 6.3% 模块永不享受快路径。

## 问题分析

### 现有架构的固定成本（每轮都要付，与变更大小无关）

| # | 固定成本 | 证据 | 量级 |
|---|---|---|---|
| F1 | 每轮 re-hash 全部 recorded pom 判定 model staleness（无 stat 预过滤） | `ModelStore.java:96-103`（XXH64 at :126-128） | 457 pom 全读全 hash，数十 ms–秒级 |
| F2 | bare 命令全 reactor `SourceSnapshot` 扫描（stat+hash 全部源/资源文件） | `SourceSnapshot.java:25-56`；`CompileCommand.java:250-268` | 全仓文件数线性 |
| F3 | model refresh = 全 reactor `mvn package -DskipTests` + 每 16 模块一个 Maven JVM 的分块 `dependency:list` | `ModelRefresher.java:20-30, 46-53`（`RESOLVE_CHUNK` :46） | 52s 典型，分钟级常见 |
| F4 | 单文件变更 scope 展开到全工作树未提交 `.java` + 直接依赖 | `CompileCommand.java:64-150`（`expandScopeToWorkingTree`） | 变更集被放大 |
| F5 | 测试结果缓存指纹要聚合全部传递上游 `classesDigest` + 外部 jar 哈希 | `TestCacheStore.java:59-79` | 深依赖树聚合成本 |
| F6 | ib-run 客户端 2s 间隔轮询 + python3 组装 | `nop-tools/nop-ib/bin/package-ib.sh` 打包生成的 `bin/ib-run`（poll loop，2s 间隔） | 每次调用最少 +2s 感知延迟 |
| F7 | 每任务/每委托 fork 一个 JVM（codegen task、mvn 委托、refresh 分块） | `TaskRunner.java:16-26`；`MavenFallback.java:12-19` | JVM 启动 1–3s/次 |

### 速度层面的结构性瓶颈

- **P0-S1 编译串行**：lane 是每仓根单线程执行器（`ProjectQueue.java:20-30`），模块间编译完全串行；并行度只存在于测试派发（`TestCommand.java:57-66`，`4×cores` worker 预算）。多模块扩散场景（如 ABI 变更 5 下游）本可 DAG 并行。
- **P0-S2 O(全仓) 固定成本 F1/F2/F5**：变更 1 个文件也要付全仓 stat+hash。这是 noop 路径 0.8–1.2s 的主体。
- **P1-S3 测试 JVM 冷启动**：JUnitForkExecutor 每 fork 冷 JVM；常驻 worker 池已存在（`JUnitWorkerPool.java:15-22`）但 worker 数量、复用上限、类加载器 warm-up 未做优化；无 CDS/AppCDS/AOT 缓存。
- **P1-S4 refresh 无增量失效**：任一 pom 变化 → 全 reactor Maven 重跑（F3）。实际上 pom 变更通常只影响 1–2 个模块的依赖闭包。
- **P2-S5 无跨 run 编译产物缓存**：target/ 目录之外没有任何内容寻址编译缓存（对比 Bazel/TurboCache 模式）；clean 之后只能全量重编。
- **P2-S6 Maven 委托串行 gate**：JVM 级 `Semaphore` 默认 1 permit（`MavenFallback.java:29-36`），多 worktree 场景下所有委托全局串行。

### 稳定性层面

- **P0-T1 重启状态全丢**：job registry 纯内存（`BuildJob.java:14-18` by design），服务重启后排队/运行中作业蒸发，客户端只能靠 ib-run reconnect（IB-FIX-9）事后探测。
- **P0-T2 变更检测盲窗**：同长度+同 mtime 的内容变更逃过 `SourceSnapshot`（`SourceSnapshot.java:43-44` 自述），周期性复核默认关闭（:51-56）——这是假绿通道，虽然概率低。
- **P1-T3 魔法常量耦合**：stall watchdog = ib-run 超时 = 30min（`ServiceCore.java:57-59` 与 ib-run 客户端 deadline 双端硬编码）；fork 300s、task 300s、gate=委托超时+60s——任何一处单独调整都可能制造新的竞态（IB-FIX-6/8 正是这类事故的修复）。
- **P1-T4 外部环境不在缓存指纹内**（`TestCacheStore.java:50-53` 自述）：数据库/容器状态变化会命中陈旧绿缓存——文档已披露但无缓解机制。
- **P1-T5 ib-run 可移植性**：bash + python3 + curl 三重依赖，Windows cp1252 已修过一次（`79216ab853`），E2BIG 靠 mktemp 文件规避——客户端本身就是最脆的一层。
- **P2-T6 lane 队列背压**：`MAX_QUEUE=32`（`ProjectQueue.java:25`）满即拒绝（`ProjectQueue.java:52` 返回 false）而非显式 429/排队告知；僵尸作业判定只依赖日志写活性（IB-FIX-6），CPU 活跃但静默的作业仍可能误判。
- **P2-T7 stdin 纪律靠约定**：IB-FIX-11（4.5h 挂死测试 JVM）说明子进程 spawn 面大且约束靠 `ChildProc` 单点；任何绕过 `ChildProc` 的新 spawn 都会重开事故面。

## 改进建议

### 速度（按 ROI 排序）

| # | 建议 | 对应瓶颈 | 预期收益 | 关键点 |
|---|---|---|---|---|
| V1 | **变更检测加速（三层候选，按平台/环境择优）**：① git index 对账——升级现有 `GitChanges`（现状是 `diff --name-only HEAD` + `ls-files --others`，非 `git status`）；**实测 `git status --porcelain -uall` 在本仓 warm ≈1.8s，与现 snapshot 扫描同量级，不收敛 T2 盲窗**（git 同样依赖 (mtime,size)，racy-git 只保护索引写入同一秒内的修改），且有 index.lock 与并行 git 操作互斥风险——**降级为实验分支 + bench 对比后再定**；② Windows NTFS **USN Change Journal**——OS 级持久变更日志，按 NextUsn 增量读，FFM 估 500–1500 行 + Windows-only 测试矩阵；立项前需补三项设计输入：NextUsn 断点持久化格式、USN_REASON_* → dirty/deleted 映射、与 `.nop-ib/source-snapshot.json` 合并语义；**journal 不可用（被删/非 NTFS/跨卷 junction）→ 显式降级 stat+hash 全扫**，列为验收标准；③ WatchService 兜底（macOS 上是 ~10s 纯轮询）。**加速层只当加速器，事实源仍是 stat+hash 对账**（`nop.ib.snapshot.verifyIntervalMs` 即对账层雏形）。**前置条件：先用 `ib bench` 对 noop 0.8–1.2s 做 phase 级拆解**——若大头在客户端进程链（V4）则本项降级。注：与 V2 的 pom stat 预过滤同属"stat 对账"一条线，避免两套检测并存 | F2 | 若扫描占比 ≥50%：noop → <300ms | git checkout/clone 会把触碰文件 mtime 重写为检出时刻 → stat 预过滤一次性失效，需付一次全量 content confirm（现有三段式已保证不误报，可接受）；网络盘/SMB/NFS 事件机制全部不可靠，只能靠对账；T2 盲窗的收窄不来自本项，来自周期复核（`nop.ib.snapshot.verifyIntervalMs`） |
| V2 | **pom stat 预过滤 + 增量 refresh**：`ModelStore.java:96-103` 现状是每轮对全部 recorded pom 无预过滤全量读+XXH64——在 contentHash 前加 (size+mtime) 对账，稳态成本从"457 次读+hash"降为"457 次 stat"；模型失效时 refresh 只跑受影响闭包的 `dependency:list`，全 reactor `package -DskipTests` 改按需 | F3 | pom 稳态检测毫秒级；单 pom 变更 refresh 52s → 秒级 | **语义 hash 已从本项剥离（审查裁定）**：`EffectivePomParser` 解析的是 Maven 已产出的 effective-pom dump（插值/parent 合并由 Maven 完成，`EffectivePomParser.java:24-29` 自述），在 Java 内复刻 Maven ModelBuilder 插值链极易语义漂移、每脏 pom fork `mvn help:effective-pom` 又违背 F7——语义 hash 归入远期（见 Deferred）。需保留"格式不匹配 fail-safe 未命中"语义；批量 pom 变更（rebase）仍走全量路径 |
| V3 | **模块级 DAG 并行编译**：拓扑分层内并行调用 in-process javac（`JdkJavaCompiler` 已支持实例复用 `reuseCompiler`），每层并发 = cores | S1 | ABI 扩散场景 1.37s → 与层数成反比；全量冷编译近似线性加速 | 需扩展 javac 选项预校验为线程安全；产物目录互不相交，风险低 |
| V4 | **ib-run 换 sh + java 客户端（用户约束：只用 sh 和 java，不用 python）+ 长 Poll 链**：sh 保留薄包装，客户端逻辑做成 **nop-ib shaded jar 内置子命令**（`java -cp nop-ib.jar io.nop.ib.ibrun.Main ...`，分发已含 nop-ib.jar，`package-ib.sh:24-32`）——不做 JDK 单文件源码启动（每次调用内存编译、与 shaded jar 双分发冗余）；JSON 组装与长轮询循环全在 Java 内；用服务已有长轮询（`/v1/job/{id}` 缺省 waitMs=60s，`ServiceCore.java:557,573`）替代 2s 轮询；现 ib-run 功能清单（--dir/--quiet/--json/排位 stderr 进度/E2BIG mktemp/IB_PORT/健康检查 start hint/退出码透传）全保留 | F6, T5 | 每次调用感知延迟 -2s；消灭 python3/curl/E2BIG/cp1252 三类历史 bug 面 | java 启动 ~200ms，不慢于现 python3+curl 链；（落地裁定）E2BIG mktemp 中转不再需要——Java 进程内无 env/argv 交接边界，见 plan 2609 |
| V5 | **常驻 worker 预热 + CDS**：worker 池 pre-spawn 扩大到预算满额（DF-15 已有基础），加 AppCDS 类存档缩短 fork 冷启动 | S3 | 单 fork 冷启动 1–2s → 0.3s 级 | CDS 对 Spring 测试类加载收益显著；需按 JDK 版本入缓存指纹（已有 JDK 版本维度） |
| V6 | **内容寻址编译缓存**（远期）：以 (源 hash, 编译器版本, 选项) 为键复用 class 输出，clean 后免全量重编 | S5 | 冷路径数量级收益 | 复杂度高，建议仅在与 Bazel/RECC 类方案对比评估后再立项 |

> 百倍口径：noop 与缓存命中路径（V1+指纹查询）可达 >10x–100x；单文件 check（V1+V3+V4+V5 叠加）从 4.5s → 0.5s 级约 10x；端到端"全场景 100x"不现实也不必要，建议以"热路径亚秒、冷路径确定性完成"为目标。

### 稳定性

| # | 建议 | 对应瓶颈 | 关键点 |
|---|---|---|---|
| W1 | **job/queue 状态持久化**：`JobRegistry` 落盘 WAL，重启后 RUNNING→INTERRUPTED、QUEUED→重新入队，客户端 reconnect 直接拿到终态 | T1 | 复用 `.nop-ib/jobs/` 目录；需定义恢复语义（恢复执行 vs 标记失败）——建议恢复执行并复用 pending-impact 机制 |
| W2 | **超时常量单源化**：30min stall / ib-run deadline / fork 300s / task 300s / gate+60s 收敛为一个服务端下发的能力协商（`/v1/health` 返回 timeouts 对象，ib-run 读取），消灭双端硬编码 | T3 | 已有 `/v1/help` 自描述先例 |
| W3 | **外部环境探针入指纹**：可选的 `nop.ib.envProbe` 配置，把容器/DB 连通性探针 hash 并入测试缓存指纹（默认关，CI 开） | T4 | 探针失败 → fail-safe 未命中，延续现有 FALSE-only 原则 |
| W4 | **ib-run 去 python 化（与 V4 同一事，sh + java 实现）**：消灭 bash/python/curl 三重依赖 | T5 | Windows 是一等公民，不该靠 UTF-8 补丁维持 |
| W5 | **队列满显式背压**：`/v1/run` 返回 429 + 当前队列深度与预计等待，ib-run 显示排队位次 | T6 | MAX_QUEUE 从静默拒绝变可观测 |
| W6 | **spawn 单点强化**：新增 `ChildProc.startWithEofStdin` lint（grep CI 门禁：子进程创建必须经 ChildProc），把 IB-FIX-11 的教训制度化为静态检查 | T7 | 防止新代码绕过 stdin 纪律重开事故面 |
| W7 | **故障注入回归床**：kill -9 服务、kill 子进程、磁盘满、时钟跳变四类混沌场景固化为 AutoTest 用例，防止 IB-FIX 1–11 同族缺陷复发（可结合 `ai-dev/skills/invariant-loop-audit-prompt.md` 方法论） | 全部 | 每个 FIX 对应一个回归用例是最低标准 |

## Conclusion

（open，待裁定后收敛进 `ai-dev/design/nop-incremental-build/`）

- 核心判断：nop-ib 的速度瓶颈不在编译器，而在**每轮 O(全仓) 的固定成本、单线程 lane、进程 spawn 风暴、2s 轮询客户端**；稳定性短板在**重启状态丢失、检测盲窗、双端硬编码超时、客户端三重语言依赖**。
- 推荐路线（2026-12-08 第一轮独立审查后修正）：**近期共识可行**——W2（超时单源化，提前）+ V4/W4（客户端 jar 子命令化，一事两得）→ W5/W6/W7 → V2（剥离语义 hash，仅 stat 预过滤 + 增量 refresh）→ W1（补 QUEUED 恢复幂等设计后）；**需先行实验/补设计**——V1（bench 拆解前置，git 对账降级为实验分支，USN 需补三项设计输入后单独立项）；**远期另评**——V3（并行编译，需 javac 校验线程安全化）→ V5（CDS）→ V6（编译缓存）、pom 语义 hash。
- 被否决方向：**进程内运行测试**（surefire 语义与隔离性要求 fork，已有零假绿对拍证据，不推翻）；**替换 com.sun.net.httpserver**（现有三个固定线程池隔离已解决饿死问题，无证据支持重写收益）。

## Open Questions

- [ ] V1：noop 0.8–1.2s 尚无 phase 级拆解——先用 `ib bench` 确认 snapshot 扫描/客户端链/pom re-hash 各自占比，再决定 V1 与 V4 的优先级
- [ ] V1② USN：NextUsn 断点持久化格式、USN_REASON_* 映射、与 source-snapshot.json 合并语义三项设计输入待补（审查要求立项前补齐）
- [ ] V2 增量 refresh 的"受影响闭包"判定与 model-stale 的保守语义（任一 pom 变化即全部失效）是否冲突，需要 owner doc 裁定？
- [ ] W1 重启后 QUEUED 作业恢复执行的幂等性（check/test 是否天然可重入）？
- [ ] V6 编译缓存是否值得立项，还是依赖 `mvn install` 冷路径兜底已足够？

## Deferred（第一轮审查裁定移出近期）

### pom 语义 hash（V2 剥离子项）

- Classification: `optimization candidate`
- Why Not Blocking Closure: `EffectivePomParser` 只解析 Maven 产出的 effective-pom dump，Java 内复刻 Maven 插值链易语义漂移；注释/格式类 pom 变更罕见，收益不抵实现与漂移风险
- Successor Required: `no`

### V1① git index 对账

- Classification: `optimization candidate`
- Why Not Blocking Closure: 实测 warm ≈1.8s 与现 snapshot 扫描同量级，且不收敛 T2 盲窗、有 index.lock 互斥风险；仅在 bench 拆解证明扫描占比高且实验分支胜出后才值得立项
- Successor Required: `no`

## References

- `docs-for-ai/02-core-guides/incremental-build.md`（owner doc：命令面、正确性语义、实测基线）
- 代码证据：`nop-tools/nop-ib/src/main/java/io/nop/ib/` 下 `ModelStore.java`、`SourceSnapshot.java`、`ProjectQueue.java`、`ModelRefresher.java`、`CompileCommand.java`、`TestCommand.java`、`TestCacheStore.java`、`JUnitWorkerPool.java`、`MavenFallback.java`、`ServiceCore.java`、`BuildJob.java`（行号见正文）
- git：IB-FIX-1..11（`205e5b42bc`、`3e8c1855e0`、`7094547b90`、`5f1d5549f3` 等）
- 方法论：`ai-dev/skills/invariant-loop-audit-prompt.md`
