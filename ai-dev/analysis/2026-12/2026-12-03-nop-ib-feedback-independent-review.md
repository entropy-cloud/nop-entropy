# nop-ib 外部反馈独立核验：假绿漏洞、架构瘦身与性能杠杆逐条裁定

> Status: resolved
> Date: 2026-12-03
> Scope: `nop-tools/nop-ib` 全量源码与测试 + `nop-kernel/nop-javac` 编译句柄契约 + `ai-dev/design/nop-incremental-build/` 与 `docs-for-ai/02-core-guides/incremental-build.md`
> Conclusion: 外部反馈的总体工程标尺（「极薄快路径 + 亚秒级反馈 + 复杂低频交 Maven 兜底 + 拒绝防御性膨胀」）完全正确；但反馈明显仅审阅了严重滞后的 `05-nop-ib-engine-design.md` 正文，未核对已落地的 `plan 2600`（DF-01..DF-18）及进行中的 `plan 42` live 代码——其中 8 项在代码层已解决、3 项建议因与实际架构/owner 裁定冲突须拒绝或修正，另有 5 组真实高价值缺口（含读源码新定位的 Windows `junit-fork` 路径分隔符 bug 与 stale 双重 Maven 委托）须立即收口，已转入 `ai-dev/plans/2601-nop-ib-feedback-closure.md`。

## Context

- 触发：针对一份外部架构审视反馈（围绕 `05-nop-ib-engine-design.md` §3–§14 提出 3 项假绿修复、3 项文档/架构减法、3 项性能杠杆与 5 条不做红线），要求独立核验、形成分析报告，并拟制与实施修改计划。
- 核验基线：逐行审计 `nop-tools/nop-ib/src/main/java`（64 个 Java 文件）、`nop-tools/nop-ib/bin/package-ib.sh`、`nop-kernel/nop-javac/.../JdkJavaCompiler.java`、`ai-dev/design/nop-incremental-build/{README,01,05,06,07,09,10,12}.md`、`docs-for-ai/02-core-guides/incremental-build.md`，以及 `plan 2600`（completed，2026-12-03）与 `plan 42`（in-flight，Phase 2）。
- 实机观察：在本机 Windows 11 (`win32`) 经 `127.0.0.1:8188` 跑基线验证时，顺带在实机上观测到两处真实现象：① `model-stale` 下 `test` 先后启动两次 Maven 进程（先 `compile test-compile`，再 `test`）；② `JUnitWorkerPool`/`JUnitForkExecutor` 的 `detectArtifactVersion` 仅按 `'/'` 切文件名，在 Windows 反斜杠路径下永远找不到 `junit-platform-commons`，导致 fast-path `junit-fork` 全部降级 Surefire。

---

## 一、反馈已被 live 代码落地（无需重复建设，仅需同步文档）

| # | 反馈条目 | live 代码证据（`file:line`） | 裁定 |
|---|---|---|---|
| A1 | §8 测试缓存指纹未含上游方法体 `contentHash` 与资源哈希 | `TestCacheStore.java:225-254`：已纳入传递上游全部类 `contentHash+abiDigest`、`dep.getResourceDirs()` 与本模块 main/test 资源哈希；任一上游缺失 `UnitIndex` 或 `outputDir` 时返回 `null`（fail-safe） | **已修（DF-01）**；但 `05` §8 文档滞后，且仍有 SNAPSHOT/`test-jar`/性能摘要优化空间（见 §三 G2） |
| A2 | §5.2/§7.1 Resource `filtering=true` 白名单两分法回退 Maven | `EffectivePomParser.java:514-516`（`<filtering>true</filtering>` 置 `resourceFilteringUnsupported=true`）+ `ScopePlanner.java:223-229`（资源变更即回退 Maven 并点名） | **已修（DF-16）**；仅缺 `05` 文档同步及 `reconcileModule` 守卫（见 §三 G2） |
| A3 | §6.3 跨模块内联常量保守重编走 Level-1 模块图 | `IncrementalCompileExecutor.java:195-224,258-272`：内联常量变化置 `conservative=true`，遍历 `ModuleGraph.reverseClosure(seeds)` 全部模块重编 `allSources` | **已修（plan 42 Phase 2）**；仅缺 `05` §6.3 明文写死及精简触发条件（见 §三 G2） |
| A4 | 465 模块按需懒加载 `units/<module>.bin` | `IbEngine.java:116-119`（`indexCache.computeIfAbsent`）+ `IncrementalCompileExecutor.java:97-109,1322-1325`（`lazyBefore` 惰性加载）+ `ScopePlanner.java:245-290`（仅加载候选模块） | **已修（DF-11）** |
| A5 | 常驻进程 `javac` `StandardJavaFileManager` 句柄释放 | `JavaCompilerFacade.java:60,98`（每次新建 `JdkJavaCompiler`、`reuseCompiler=false`）+ `JdkJavaCompiler.java:193-195,272,325-341`（即使复用编译器，`fileManager` 亦每轮新建并在 `finally` 关闭） | **已安全**；仅需修正 `05` §7.3 易误导的「file manager 池化」旧措辞（见 §三 G5） |
| A6 | 代码层清理 `.mvn/build.lock` / `mvnq` 锁耦合 | `MavenFallback.java:67-87`、`TestCommand.java:39-40`、`CleanCommand.java:32-35` 均已无任何文件锁，直调 `nop.ib.maven > mvnw > mvn` | **代码已干净**；文档 `05`/`07`/`README` 大量残留（见 §三 G5） |
| A7 | HTTP 读端点不被长构建阻塞 | `ServeHttp.java:38-40,71-76,355-370,485-509`（DF-14）：`wait=true` 卸载至 `RUN_WAIT_THREADS=32`，长轮询独立 `LONG_POLL_THREADS=4`，`/v1/health`、`/v1/queue`、`/v1/jobs`、`/v1/job/{id}` 在主池永不饿死 | **已修（DF-14）** |
| A8 | 源/资源删除与周期校验闭环 | `SourceSnapshot.java:117-185,217-250`（DF-05）：资源目录纳管、按文件 `verifiedAtMs` 复核、删除收敛与原子写盘 | **已修（DF-05）** |

---

## 二、反馈中与本仓架构不符或需修正的建议（独立裁定）

### 1. 拒绝「多 worktree 按端口隔离」
- **反馈原话**：「端口按 worktree 区分（或明确约束每 worktree 独立端口），避免同时开两个 worktree 互相拦截」。
- **独立判断与拒绝理由**：反馈误将 `nop-ib` 当作「每 worktree 一个常驻守护进程」。实际上 `nop-ib` 已在 Wave 10–11 收敛为**单宿主多项目无状态 HTTP 服务**（`07-service-mode-design.md` IB-S1/S3/S4）：
  - 本机单一 `127.0.0.1:8188` 实例同时服务多个 worktree/仓库（如同时挂载 `nop-entropy` 与 `cobol-simulator`）；
  - 不同 worktree 以 `discoverRepoRoot().toRealPath()` 归一为独立 `ProjectQueue` 串行 lane，**绝不互相拦截**，同时共享跨项目全局 `JobBudget`（`max(2, cores/2)`）；
  - `07` §四已明确否决「每项目独立常驻进程」（N 个 4GB JVM 堆浪费 + 失去全局核预算统筹）。
- **处置**：维持单宿主多项目服务模型（`NOP_IB_PORT` 仅保留作隔离测试/手动覆盖钮），并将真实架构写入 `05` §3/§7.3（链接 `07` 为 SSOT），消除误解根源。

### 2. 修正「只读命令（`status`/`plan`/`explain`）绕过构建队列」
- **独立判断**：
  - 观测与排障面（`GET /v1/health`、`/v1/queue`、`/v1/jobs`、`/v1/job/{id}`、`/v1/help`）已完全非阻塞，不受构建 lane 排队影响；
  - `POST /v1/run` 下的 `status`/`plan` 统一经 `ProjectQueue` 串行执行，保证了与同项目 `compile`/`model refresh` 及 `ServiceCore.isEvictable` 引擎驱逐的强一致性，且 `TestServiceCore` / `TestAsyncJobApi` / `TestTerminalHistory` 的既有单测契约明确验证了 `status` 的排队、幂等与合并语义；强行拆双通道会引入引擎并发驱逐与读半新状态复杂度，违背极简原则。
  - **真正需补齐的契约缺口**：`ServiceCore.ALLOWED_CMDS`（`ServiceCore.java:42-49`）漏掉了 `"explain"`，导致文档承诺的 `ib explain` 无法经 HTTP 服务调用——应补入白名单并同步 `/v1/help`。

### 3. 拒绝「`noop`/`--changed` 回退到 Git 脏文件探测」
- **独立判断**：`12-compile-scope-consistency-design.md` §1/§3 已记录 owner 明确裁定「变更检测不得依赖 git」（非 git 目录/测试夹具失效、子进程开销、HEAD 对比混淆提交纪律与产物新鲜度）。并且 `--paths` 路径（`CompileCommand.expandScopeToWorkingTree:76-134`）本就只扫命中模块及其直接依赖，**不扫描 465 模块全仓**。维持 `SourceSnapshot` 架构不变。

### 4. 审慎调整「`failed-only` 差分重跑」
- **独立判断**：`TestCommand.java:1088-1144` 已存在 Wave 7 E1 `failed-only` 逻辑（仅通过 `-Dnop.ib.moduleRerunMode=failed-only` 隐藏开启）：
  - **零假绿证明**：若失败子类在 fresh fork 复现失败 → 模块判红（不可能假绿）；若失败子类在 fresh fork 通过 → 立即升级全模块 fresh single-fork 权威重跑（保持零假绿）；
  - **唯一边界**：跨类累积静态状态的遗留套件（如 Activiti 部署注册表，见 `TestCommand.java:1075-1079`）在单跑失败子类时可能产生**假红**（fail-safe 但体验受损）。
- **处置**：将 `failed-only` 设为默认策略，同时在 `TestConfig`（`nop-ib.config.json` `test.moduleRerunMode`）与系统属性 `-Dnop.ib.moduleRerunMode=full` 提供显式切回全量重跑的逃生舱。

---

## 三、经核实成立、必须收口的真实缺口（共 5 组，转入 Plan 2601）

### G1（P0 假绿）：同模块 IoC / 接口多态选测断链
- **现状证据**：`ScopePlanner.java:348-354`（DF-02）仅对**跨模块**上游 `MAIN_JAVA` 变更做了下游全测加宽；对于**同模块**变更，`ScopePlanner.java:359-391` 仅沿 `ClassInfo.getRefs()` 做正向闭包。当模块 `M` 内 `MyServiceImpl implements MyService`（或继承 `BaseService`），而 `MyServiceTest` 仅通过 Nop IoC / Spring 引用接口 `MyService` 时，修改 `MyServiceImpl` 方法体导致 `selectTests` 返回空集（**高频确定性假绿**）。
- **方案**：
  - `ClassInfo` 增加 `interfaces`（JSON 键 `"ifaces"`），`UnitIndexer.RefCollector.visit()` 免费写入（零新解析器、零额外 IO）；
  - `UnitIndex.FORMAT_VERSION` 从 `"2"` 升为 `"3"`（`UnitIndexStore.load` 遇旧格式抛出 mismatch，由上层按索引缺失保守全测并触发重建，符合零静默降级约束）；
  - `ScopePlanner.selectTests`（**仅用于测试选择，绝不用于编译传播**）将 `changedClasses` 沿父类与接口链向上闭包扩展：优先匹配本模块及上游 reactor 模块 `UnitIndex` 中存在的仓内类型；若某上游模块索引缺失，对非 JDK/标准标记包（`java.*`/`javax.*`/`jakarta.*`）保守纳入。覆盖「同模块接口」与「`*-api` 上游接口 + `*-service` 同模块实现与测试」两类核心 Nop 形态。

### G2（P0 假绿 + 性能）：§8 缓存指纹补全（SNAPSHOT/`test-jar`/模块摘要）与编译细节加固
- **现状证据**：
  1. `TestCacheStore.java:246-248` 对 `externalArtifacts` 仅拼接坐标字符串，外部 `-SNAPSHOT` jar 原地更新后坐标不变 → **真实假绿**；
  2. `TestCacheStore.java:241-244` 对上游 reactor 依赖仅哈希 `dep.getResourceDirs()`，当本模块通过 `test-jar` 依赖上游测试工具/资源时，未纳入上游 `dep.getTestResourceDirs()` 及 `ClasspathMaterializer.java:90-95` 优先加载的已安装 `-tests.jar` 文件指纹；
  3. `TestCacheStore.java:233-240` 每次为下游算指纹都要遍历每个传递上游的全部 `ClassInfo` 并分配 `TreeMap` 拼大字符串；在 `UnitIndex` 上缓存 `classesDigest`（16 位 XXH64 汇总全部有序 `(className, contentHash, abiDigest)`），下游每上游模块只需 O(1) 拼 1 个摘要；
  4. `IncrementalCompileExecutor.java:219-221` 只要变更类恰好声明了任意 `static final` 常量，即使常量未变仅改了其他方法签名也误置 `conservative=true` 触发全下游全量重编（应改为比较 `prevConsts` vs `nextConsts` 是否真实变化）；`IncrementalCompileExecutor.java:140-155` 的 `reconcileModule` 未跳过 `resourceFilteringUnsupported=true` 模块，存在原样拷贝覆盖 Maven 过滤产物的隐患。

### G3（P1 崩溃安全 + 命令面完整）：状态文件统一原子落盘 + `explain` 纳入服务白名单
- **现状证据**：
  - `.nop-ib/` 下 7 类状态文件中，`ModelStore.save`（`model.json`，`ModelStore.java:51-59`）、`TestCacheStore.save`（`test-cache.json`，`TestCacheStore.java:89-98`）、`RunLog.close`（`last-run.json`，`RunLog.java:118-123`）仍直接 `Files.writeString`；其余 4 处各自重复 temp+move 样板且 `UnitIndexStore` 未捕获 `AtomicMoveNotSupportedException`（Windows/跨盘易失败）。
  - `ServiceCore.ALLOWED_CMDS`（`ServiceCore.java:42-49`）缺少 `"explain"`。
- **方案**：新增 `io.nop.ib.util.AtomicFiles.writeString(Path, String)`（同目录唯一临时文件 + `ATOMIC_MOVE` + 不支持时回退 `REPLACE_EXISTING` + 异常清理临时文件），全量收口全部 7 处状态落盘；并将 `"explain"` 加入 `ServiceCore.ALLOWED_CMDS` 及 `ServeHttp.handleHelp`。

### G4（P1 性能与 AI 闭环 + Windows 实机快路径修复）
- **现状证据**：
  1. `TestCommand.java:1186-1230`：`exit-2` 缺类编译重试后，重新执行了 `classes` 全集而非仅执行 `missingClasses` 并合并结果；
  2. `TestCommand.java:1088-1144`：`failed-only` 差分重跑仍默认关闭，大模块单类失败即触发全模块单进程顺序重跑（Wave 7 `spring-batch` 0.39x 主因）；
  3. 缺少 `--fail-fast`（默认关闭），AI 调错循环被迫等待大模块全部失败类跑完；
  4. `TestReporter.java:60-63` 将未截断的 `Map.toString()` + 完整数百帧 `stackTrace` 整体塞入 `failedDetail`，无结构化精简 `failures` 与长度上限；`CompileCommand.java:399-401` 的 `diagnostics` 无内联条数上限；`RerunFailedStore.java:59-66` 依赖正则解析 `run.output` 字符串；
  5. `TestCommand.java:255-294` + `409-415` / `517-544`：`model-stale` 时（非 `--on-fallback=fail`），`test`/`check` 先经 `CompileCommand` 跑一次 `mvn compile test-compile`，紧接着再跑一次 `mvn test`（实机 `job-81` 实证双重 Maven 委托）；
  6. `JUnitWorkerPool.java:702,717` 与 `JUnitForkExecutor.java:464,530`：Windows 下 `lastIndexOf('/')` 识别不了 `\` 路径导致 `junit-platform-commons` 永远检测为 null，且 `URL.getPath()` 含前导 `/C:/` 在 `Path.of` 失败，导致本机 Windows 快路径全部退化 Surefire。
- **方案**：逐项以最小增量修复（`exit-2` 仅补缺类合并、`failed-only` 默认化 + `TestConfig.moduleRerunMode`、`--fail-fast` 透传与 `partial:true`/exit `1` 契约、精简 `failures` + `topStackFrames(≤8 过滤框架帧)` + 内联上限 + `logFile`/`forkLog` 路径、`RerunFailedStore` 消费结构化失败类名、stale 路径去重双 Maven 委托、Windows `detectArtifactVersion`/`locateRunnerClasses` 修复）。

### G5（P1 规范性文档瘦身与 SSOT 收敛）
- **现状证据**：
  - `05-nop-ib-engine-design.md` 多处自相矛盾与过时：§3/§7.3/§9(`clean`)/§13 残留 `.mvn/build.lock` 与 `mvnq`；§9 退出码 `75` 写「锁等待超时」；`IB-D8`/`§7.2` 仍写两阶段过渡；`IB-D11`/`§6.6`/`IB-G4` 保留 JaCoCo 动态覆盖；`IB-D12` 漏 `clean`/`mvn`/`classpath`；§14 `IB-G1..G6` 全为已决项；文末附带 `wave7` 历史实验节且全文散布 `2026-11-xx` 演进叙事（违反 `truth-and-precedence.md` 规范性文档硬规则）。
  - `07-service-mode-design.md:7,44,54,99` 仍残留 `.mvn/build.lock` 措辞，与同文 `:79`「无文件锁」直接冲突。
  - `ai-dev/design/nop-incremental-build/README.md:26,28` 仍含 `.mvn/build.lock` 与锁纪律描述。
- **方案**：按 `00-design-writing-guide.md` 与 `truth-and-precedence.md` 原地清理 `05`、`07`、`README.md`，补齐 5 条「明确不做」防膨胀红线；同步更新 `docs-for-ai/02-core-guides/incremental-build.md` 与 `nop-tools/nop-ib/bin/README.md` 反映新增行为（多态选测、SNAPSHOT 指纹、`--fail-fast`、`failed-only` 默认、`failures`/`diagnostics` 精简载荷、`explain` HTTP 命令）。

---

## 四、明确「不做」的防御性红线与 Watch-Only 项

- **维持不做（同步写入 `05` §12）**：每轮全仓校验 `target/` 外部篡改、编译失败事务化回滚（stash/restore）、自研 pom/资源过滤/全量 `compilerArgs` 镜像、源码 AST 解析 / DI 静态仿真 / JaCoCo 动态覆盖、跨进程文件锁与分布式状态机。
- **Watch-Only**：`EXIT_LOCK_TIMEOUT` 常量新增规范名 `EXIT_MAVEN_TIMEOUT = 75` 并保留旧常量作 `@Deprecated` 兼容别名（避免破坏既有调用与单测）；`status`/`plan` 维持同 lane 串行（不引入读写双通道并发复杂度）。
- **与 in-flight Plan 42 的协调**：当前工作区存在 `plan 42` 进行中的修改（`IncrementalCompileExecutor.java`、`CompileCommand.java` 等）；实施 `plan 2601` 时对共用文件均以磁盘最新状态为基线做最小增量修改，不回退或破坏 `plan 42` 已有改动与回归测试。

## Conclusion

- 外部反馈在核心架构方向与 5 组剩余缺口上击中要害，但因未核对近期 `plan 2600` 代码基线导致 8 项重复、3 项需修正/拒绝。
- 后续执行由 `ai-dev/plans/2601-nop-ib-feedback-closure.md` 承接（覆盖 G1–G5 全部代码修复、回归测试、文档收敛与独立 closure audit）。

## References

- `ai-dev/plans/2600-nop-ib-deep-audit-remediation-and-hardening.md`
- `ai-dev/plans/42-nop-ib-impact-analysis-gap-closure.md`
- `ai-dev/design/nop-incremental-build/{README,05-nop-ib-engine-design,06-junit-worker-reuse-and-generalization-design,07-service-mode-design,12-compile-scope-consistency-design}.md`
- `docs-for-ai/02-core-guides/incremental-build.md`
- `docs-for-ai/00-start-here/truth-and-precedence.md`
