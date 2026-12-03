# nop-ib 增量编译与测试引擎 — Architecture Baseline

> 本档为规范性文档：只描述当前有效设计，不承载日期与变更演进历史；阶段进度见 `ai-dev/backlog/nop-ib-roadmap.md`。
> 本文是 [`01-architecture-baseline.md`](01-architecture-baseline.md) 的落地细化；与之冲突处以 `01` 的核心正确性不变量为准。

## 一、设计结论

| 编号 | 决策 | 理由（摘要） |
|---|---|---|
| IB-D1 | `nop-ib` 是**独立轻量可执行体**（单宿主多项目 HTTP 服务 + stdio JSONL + 调试 CLI），不是 Maven 扩展、不塞进 `nop-cli`（Quarkus） | Maven 扩展仍为每次调用付骨架成本；Quarkus 启动与依赖面违背亚秒级反馈目标 |
| IB-D2 | 依赖分析**两级**：Level-1 Maven reactor 图做模块粗筛，Level-2 字节码类图做模块内与测试细选 | 模块图砍不掉模块内改动；类图砍不掉跨模块。二者缺一必漏或必慢 |
| IB-D3 | 构建事实**只从 Maven 自身导出**（`model.json`），不手写 `pom.xml` 解析器 | effective POM 的 profile / 继承 / `dependencyManagement` / 属性插值只能由 Maven 权威解释；手写解析必然漂移成假绿 |
| IB-D4 | 编译与测试传播**方向相同、判据不同**：编译只在 ABI/签名/常量变化时扩散；测试在**任何行为变化（含方法体与资源）**时扩散 | 二进制兼容可跳过重编，但不能跳过行为回归 |
| IB-D5 | 编译底座复用 `nop-kernel/nop-javac` 文件式编译；固定 `-implicit:none`、按 execution 取 `--release`；产物直接写模块 `<module>/target/classes` 与 `<module>/target/test-classes` | 复用统一诊断模型；防止隐式编译覆盖生成产物 |
| IB-D6 | 字节码底座复用 `nop-tools/nop-bytecode`（ASM） | 零 Nop 运行时依赖的 ASM 栈，不引入第二套字节码技术栈 |
| IB-D7 | classpath 只用 **reactor 输出目录**与外部 jar；**禁止**任何 intra-project 主 jar 条目 | intra-project jar 是冻结快照，会把增量结论锁死在旧产物（I1） |
| IB-D8 | 测试执行收敛为**二元通道**：快路径为常驻 `junit-fork` worker JVM 池（详见 [`06-junit-worker-reuse-and-generalization-design.md`](06-junit-worker-reuse-and-generalization-design.md)）；兜底为权威合并 Maven 委托（`-pl ... -am test -q -T 1C` 或 Surefire） | 快路径去骨架成本并对齐隔离语义；不支持的配置维度与模型过期统一交给 Maven 兜底 |
| IB-D9 | **无跨进程文件锁**：并发完全由进程内治理——单宿主多项目 HTTP 服务按 `canonicalRepoRoot` 归一为 per-worktree 串行 `ProjectQueue` lane 与跨项目全局 `JobBudget`（详见 [`07-service-mode-design.md`](07-service-mode-design.md)） | 裸 `mvn` 本不参与任何自定义文件锁；去掉外部锁彻底消除死锁面，单服务 lane 即可隔离同 worktree 写竞争 |
| IB-D10 | 回退是**显式状态**而不是异常：模块按能力分级 L0–L3，回退原因写入状态与 JSON；`partial` / `wideImpact` / `cached` 必须显式披露 | 静默回退或静默截断均会产生假绿；调用方必须可编程决策 |
| IB-D11 | 命令面固定为 `status / plan / explain / compile / test / check / model / serve / cache / clean / mvn / classpath / bench`，统一 `--json` 与固定退出码 | AI 需要「先看 plan、再执行、可解释、可透传」的稳定协议 |

## 二、范围与非目标

**替换范围**：AI 辅助开发过程中反复调用的日常编译与测试反馈回路。

**不替换**：

- CI、发布、`mvn install`/`deploy`、镜像与集成打包；
- 未声明为任务钩子的代码生成、AOP 生成与全量冷构建（由 `./mvnw` 承担）；
- IDE 实时编辑诊断（归 `nop-lint` / IDE）；
- 任何「快路径产物直接进入发布链」的用法。

**非目标**：跨语言构建（Node/pnpm）、远程构建缓存服务、Java 以外的增量编译、替代 `nop-code` 的符号索引。

## 三、系统形态与分层

```
调用方（AI agent / ib-run / 开发者）
  ├─ 主入口：单宿主多项目 HTTP 服务（nop-ib serve --http，127.0.0.1:8188）
  │          per-worktree 串行 lane + 跨项目全局 worker 预算（见 07）
  ├─ 嵌入态：stdio JSONL（nop-ib serve）
  └─ 调试态：一次性 CLI（nop-ib <command>，不经服务队列）
        │
   ┌────▼────────────────────────────────────────────────┐
   │ 接入层：参数校验 / 幂等与排队合并 / 异步作业与日志    │
   ├─────────────────────────────────────────────────────┤
   │ 范围层：Level-1 模块图粗筛 → Level-2 类图与多态细选  │
   │         → 回退判定（ScopePlanner）                   │
   ├─────────────────────────────────────────────────────┤
   │ 执行层：编译调度（nop-javac + TaskRunner）            │
   │         测试调度（junit-fork 池 / 合并 Maven 回退）  │
   ├─────────────────────────────────────────────────────┤
   │ 状态层：.nop-ib/*（原子落盘：model / units /         │
   │         source-snapshot / test-cache / pending）    │
   └─────────────────────────────────────────────────────┘
        │ 冷路径回退（按需显式委托，无文件锁）
   Maven（nop.ib.maven > mvnw > PATH mvn，进程内 MAVEN_GATE 串行）
```

### 委托形态契约（fallback delegation shape）

每次 Maven 委托都是一次完整 reactor 构建，因此**单次命令的委托次数**是决定总成本的第一因素：

| 规则 | 契约 |
|---|---|
| 合并选择器 | 多个待回退模块合并为**一条** `-pl :a,:b,:c -am test -q -T 1C` 委托，避免逐模块 O(N × 上游) 重复构建 |
| 并行构建 | 回退委托携带 `-T 1C` |
| 批量结果复用 | 批量委托结果按模块回填派发循环，循环不得二次委托 |
| 状态快照复用 | 批量判定复用同一次 `planner().plan()` 结果，避免刷新索引后键不匹配 |
| 过期单次折叠 | `model-stale` 且非 `--on-fallback=fail`、非 `--no-compile`、无 `pendingRecovery`、且后续将确定执行完整 `mvn test`（`-pl` 不含 `skipTests`/无测试源模块、不与 `--paths` 同传）时，将前置编译折入单次 `mvn test`，避免连续启动两次 Maven |

`clean` 选择器必须**显式**：`-pl` 与 `--paths` 二选一，都不给才是全仓清理；路径无法映射到模块时按 exit `3` 拒绝，绝不静默退化为全仓清理。

## 四、模块归属与依赖方向

引擎落位 `nop-tools/nop-ib`（单模块 uber-jar，与 `nop-bytecode` 同属开发期工具组：零 DB、零 IoC）。

依赖方向（严格单向，包内无环，叶包 `io.nop.ib.runtime` 零内部依赖）：

```
nop-ib → nop-javac（磁盘文件式编译）
nop-ib → nop-bytecode（ASM 字节码底座）
nop-ib → nop-core（仅 XNode effective-pom 解析）
nop-ib → JDK（HttpServer / JUnit Platform launcher）
```

不变式：

- **不新增 `-api` 模块**，对外契约保持 CLI / HTTP JSON；
- **不得依赖 `nop-code-service`**（零 IoC 容器、零 ORM）；
- 永不进入任何发布型模块的运行时 classpath；
- `IbJUnitRunner` 运行在被测模块 fork classpath 上，对 `nop-core` 零依赖。

## 五、构建事实模型（`model.json`）

### 5.1 来源

由 Maven 自身导出（`help:effective-pom` 批量 dump + 分块 `dependency:list` + `help:evaluate` 独立求值 `localRepository`）。**禁止** `nop-ib` 直接解析原始 `pom.xml`。

### 5.2 必需事实与白名单两分法

| 类别 | 内容 |
|---|---|
| 模块 | 坐标、basedir、packaging、parent、激活 profile |
| 依赖边 | 目标坐标、scope、type（含 `test-jar`）、classifier、optional |
| 编译 | `sourceDirectory`/`testSourceDirectory`、`additionalSourceDirectories`（`build-helper`）、resources、`outputDirectory`/`testOutputDirectory`、每个 compiler execution 的 `release`/`source`/`target`/`proc`/`compilerArgs`/`annotationProcessorPaths` |
| 插件 | `exec-maven-plugin` execution id、codegen 插件声明（`antlr4`/`jaxb2`/`protobuf`/`javacc`/`maven-plugin`） |
| 测试 | Surefire 配置（`argLine`、`skipTests`、`includes`/`excludes`、`groups`/`excludedGroups`、`systemPropertyVariables`、`environmentVariables`、`additionalClasspathElements`）；非默认 `workingDirectory`、仓内 `additionalClasspathElements`、`additionalClasspathDependencies`、多 execution 配置 → 标记 `surefireUnsupportedReason` 并显式回退 Surefire |
| 工具链 | Maven 版本、JDK 版本、`ibRuntimeJdk`、编码 |

两项**白名单两分法**（高频镜像，其余显式回退 Maven，不复刻 Maven 内部引擎）：

1. **`compilerArgs` 两分法**：白名单仅镜像 `-parameters`、`-g`、`--add-modules <值>`、`--enable-preview`；白名单外任何 token（含旧式 `<compilerArguments>` map 元素）标记 `unsupportedCompilerArgs`，强制 Maven 回退并点名。
2. **Resource Filtering 两分法**：`model.json` 采集 `<resource><filtering>true</filtering>` 标记为 `resourceFilteringUnsupported`：`filtering=false` 的资源走快路径轻量拷贝/删同步与对账；`filtering=true` 模块跳过原样对账（避免覆盖 Maven 过滤产物），且其声明资源目录下任何文件变更（含测试数据/模型）直接回退 Maven。

### 5.3 刷新与失效

- 依赖解析批次失败时递归拆分以隔离实际失败模块；解析结果缺失的模块标记 `depsUnresolved` 并强制回退 Maven，绝不推断空依赖；
- `model.json` 记录各 reactor `pom.xml` 的 XXH64 哈希与 `ibRuntimeJdk`；每次检查比对 repo 规范实路径、JDK 版本与已记录 pom 哈希（不属于 reactor 的 profile-gated/aggregator pom 不算过期；reactor 外新增 `.java` 变更在 plan 时强制回退 Maven）；
- 模型过期时**任何**快路径结论均无效，必须先 `model refresh` 或走 Maven 回退；
- 模型状态不得与构建侧时间戳增量状态混写。

## 六、两级依赖分析

### 6.1 第一级：Maven reactor 图（粗筛）

- 候选编译模块 = 变更模块 ∪ 反向依赖闭包；
- 候选测试模块 = 同上 ∪ 变更模块自身；
- `pom.xml` 变更沿 `parent→child` 与依赖边扩散；
- 边覆盖 `compile/provided/runtime/test/system` 与 `test-jar`；
- 模型缺失或过期 → 不剪裁，全量回退。

### 6.2 第二级：字节码类图（细选）

每个模块维护增量单元索引（`.nop-ib/units/<module>.bin`，格式版本 `"3"`，按需惰性加载）：

| 数据 | 语义 |
|---|---|
| `class → contentHash` | 字节码内容哈希（XXH64） |
| `class → abiDigest` | 可访问面（非 private 成员 + 类头 + 泛型签名 + sealed permits + 注解）指纹 |
| `class → refs` | 常量池与字节码指令提取的引用类上界 |
| `class → superName / interfaces` | 直接父类与实现接口（供测试选择多态边扩展与测试类发现） |
| `class → inlineConstants` | `static final` 基础类型/String 常量名值表 |
| `sourcePath → classes` | 源文件到声明类的映射 |
| `classesDigest()` | 惰性缓存的模块级行为类摘要（有序汇总全部 `contentHash + abiDigest`，变更自动失效） |

索引健康约束：读取或解析失败、或磁盘格式版本不匹配（含缺失 `formatVersion`）时显式告警并按**缺失索引**处理（不降级读取旧格式），触发保守全测与重建。

### 6.3 编译作用域（语义契约）

先编译变更源文件，再比对编译前后索引的 ABI、类集合（含删除类）与内联常量表。对变化类在旧、新类引用图中求传递反向闭包，按 reactor 拓扑序重编闭包内的同模块与跨模块源文件（中间类自身 ABI 不变也继续传播，覆盖继承链间接消费者）。

- **跨模块内联常量与模块描述符**：`module-info.java` 变更、必要索引缺失、或某类前后 `inlineConstants` 真实变化（含带常量类增删）时，无法从字节码引用图证明内联消费者范围（`javac` 内联后下游字节码无常量类引用），故必须按 **Level-1 Maven 模块反向依赖闭包**保守重编所有受影响模块的主、测试源（绝不取 Level-2 字节码引用图）；若类恰好声明常量但本次常量值未变，仍走精确 ABI 闭包。
- **删除与多类文件**：一源多类联动重编/删除；删除类按旧索引反查并清扫孤儿 `.class`（保护 `build-helper` 额外源根与未知 codegen 源根不被误删）；
- **不可信回退**：规划阶段给出模块级保守候选（`abiPredictionPrecise: false`），精确扩散发生在编译后；非标准源根、L2/L3、缺失事实均显式回退或失败。

### 6.4 测试选择（语义契约）

```
effectiveChanged(M) := changedClasses ∪ reactorSupertypeAndInterfaceClosure(M, changedClasses)
affectedTests(M)    := { t ∈ dispatchableTests(M) | forwardClosure(M, t) ∩ effectiveChanged(M) ≠ ∅ }
                       ∪ widenedFullTests(M)
```

- **同模块 IoC / 接口多态边**（仅用于测试选择，**绝不用于编译传播**）：沿 `ClassInfo.superName`（排除 `java.lang.Object`）与 `interfaces` 在本模块及传递上游 reactor 模块的 `UnitIndex` 中做带环保护的多跳 BFS 扩展，将变更实现类的仓内接口与父类一并作为测试触发节点，自动过滤 `java.io.Serializable` 及第三方框架接口；若任一上游模块缺失索引，对非 `java.*`/`javax.*`/`jakarta.*`/`jdk.*`/`sun.*` 类型保守纳入。
- **跨模块行为保守加宽**：当上游模块存在 `MAIN_JAVA`、`MAIN_RESOURCE` 或 `CONFIG_RESOURCE` 变更时，受影响的下游模块直接纳入 `fullTestModules`（同时覆盖跨模块传递链与不可观测的反射/SPI/IoC 动态依赖）。
- **方法体变化计入 `changed`**；抽象基类、`@Nested`、参数化/动态测试按整类派发；编译回退到 Maven 后重新判定测试选择集。

### 6.5 放宽与回退矩阵（宁可多跑，不可漏跑）

| 信号 | 处置 |
|---|---|
| 配置资源 / 普通资源 / 测试资源 / 测试数据 / 测试源变更 | 该模块全量测试；跨模块测试数据或模型变更 → 全部候选模块全量测试 |
| 上游 `MAIN_JAVA` / `MAIN_RESOURCE` / `CONFIG_RESOURCE` 变更 | 受影响下游模块全量测试 |
| XLang 模型 / codegen 模板 / `_gen/`（未声明 `before-compile` 任务） | 回退 Maven；受影响模块全量测试 |
| L2 非只检注解处理器 / L3 AOP / `depsUnresolved` / 不支持 `compilerArgs` / `filtering=true` 资源变更 / 非标准源根 | 强制 Maven 回退并显式给出原因 |
| 索引/模型缺失或损坏、格式版本不匹配 | 不剪裁，全量测试或回退 |
| 波及面过大（>2000 测试类） | 如实报告 `wideImpact: true`；截断须 `--allow-partial` 且 `partial: true` |

## 七、执行模型

### 7.1 编译执行

- 引擎：`nop-javac` 文件式编译（`-implicit:none`、`-g`、按模型回放 `--release` / `-parameters` / `--add-modules` / `--enable-preview`）；
- 输出：主源写 `<module>/target/classes`、测试源写 `<module>/target/test-classes`（混合变更按主→测两通道分离编译，杜绝影子类）；
- 任务钩子：模块声明 `nop-ib.tasks.json` 时按 `before-compile` / `after-compile` 增量执行（契约见 [`08-codegen-task-hooks-design.md`](08-codegen-task-hooks-design.md)）；
- 内部 Maven 重建与任务失败回退都须报告回退原因；`--on-fallback=fail` 在启动 Maven 前拒绝（exit `2`）。完整重建可在依赖状态未再次变化时复用；任务回退完成后不继续同轮快路径；
- 失败策略：先清扫待重写/淘汰产物再编译；编译失败为 **fail-loud**（结构化诊断 + 非零退出，无事务化回滚），由待恢复状态与后续重编/冷路径 Maven 恢复。

### 7.2 测试执行（二元通道）

1. **快路径（`junit-fork`）**：常驻 worker JVM 池 + 模块槽位并行与公平工人令牌调度（完整契约见 [`06-junit-worker-reuse-and-generalization-design.md`](06-junit-worker-reuse-and-generalization-design.md)）：
   - **差分重跑默认 `failed-only`**：worker 池出现失败类时，优先仅将失败类送入单个 fresh fork 复现——复现失败即确认真红并透出 `forkLog`（省去重跑其余已通过类）；若子集在 fresh fork 意外通过，立即升级全模块 fresh single-fork 权威重跑（零假绿）。对跨类累积静态状态的遗留套件，可通过 `nop-ib.config.json` 的 `test.moduleRerunMode: "full"` 或 `-Dnop.ib.moduleRerunMode=full` 显式切回全量重跑；
   - **`exit-2` 缺类重试仅补缺失类**：Maven `test-compile` 补编后仅重跑 `missingClasses` 子集，并与首轮计数及失败列表合并；首轮已有失败时绝不因次轮全绿掩盖失败；
   - **轻量 `--fail-fast`（默认关闭）**：首个失败类/模块产生后停止派发未开始的类与模块，跳过全模块差分重跑并禁止写入绿结果缓存，保持退出码 `1` 且在 JSON 显式输出 `partial: true`、`failFast: true` 与 `unrunClasses` / `unrunModules`。
2. **权威兜底（Maven / Surefire）**：模型过期、不支持的 Surefire 配置维度、无 JUnit Platform 引擎（如纯 JUnit4）、或显式 `--runner surefire` 时委托真 Maven（多模块合并为单条 `-pl ... -am test -q -T 1C`），Surefire XML 报告为计数权威源。

### 7.3 并发、句柄与超时

- **无跨进程文件锁**：所有并发控制均在进程内完成——HTTP 服务为每项目（按 `canonicalRepoRoot.toRealPath()` 归一）维护 FIFO 串行 lane，跨项目按全局预算 `max(2, cores/2)` 并行（详见 [`07-service-mode-design.md`](07-service-mode-design.md)）；外部裸 `mvn` 与服务并发写同一 worktree 属未定义行为；
- **进程内 Maven 门控**：全部 Maven 委托共享进程内 `MAVEN_GATE` 信号量（默认串行，`nop.ib.mavenConcurrency` 可调）；
- **Maven 委托超时**：默认 600s（`nop.ib.maven.timeout` 分钟数覆盖），由带超时 `waitFor` 主导（输出由独立 daemon 线程排空），超时树终止子进程并返回退出码 **`75`（`EXIT_MAVEN_TIMEOUT`）**；
- **`javac` 句柄契约**：`JavaCompiler` 实例可按需复用，但 **`StandardJavaFileManager` 必须每轮新建并在 `finally` 关闭，禁止跨轮缓存**，防止 Windows 下锁定依赖 JAR 或读取到陈旧的可变 SNAPSHOT zip 目录。

## 八、状态、缓存与失效

状态目录（每 worktree 独立，**全部通过共享 `AtomicFiles.writeString` 原子落盘**：唯一同目录临时文件 + `ATOMIC_MOVE` + 不支持时回退 `REPLACE_EXISTING` + 失败清理临时文件）：

| 路径 | 内容 | 失效条件 |
|---|---|---|
| `.nop-ib/model.json` | 构建事实（§5） | Maven/JDK/pom/profile 变化 |
| `.nop-ib/units/<module>.bin` | 类图、ABI、接口、常量、测试标记（格式 v3，按需懒加载） | 模块重编 / 产物缺失 / 版本不匹配 |
| `.nop-ib/source-snapshot.json` | 源与资源文件 stat+XXH64 快照及按文件 `verifiedAtMs`（见 [`12-compile-scope-consistency-design.md`](12-compile-scope-consistency-design.md)） | 成功编译后更新；损坏按缺失全量重扫 |
| `.nop-ib/pending-compile-impact.json` | 未完成的编译传播范围 | 完整传播成功后清除；中断或失败时保留 |
| `.nop-ib/test-cache.json` | 默认开启的模块/选择集级绿结果缓存 | 指纹不命中或红结果作废 |
| `.nop-ib/last-failed.json` | 上次失败测试类清单（供 `--rerun-failed`） | 模块转绿后移除 |
| `.nop-ib/last-run.json` | 最近一次运行的机器可读摘要（对应 `_tmp/nop-ib/<cmd>-<ts>.log`） | 每次执行原子覆盖 |

编译写入产物前记录待完成范围；失败或中断后的下一次编译必须保守恢复，Maven `-am` 在传播期运行前将其可能重建的上游并入该范围。待恢复状态存在时，测试入口不得跳过恢复；默认影响测试扩大范围并绕过测试缓存。

### 测试结果缓存契约（默认开启）

- **只缓存绿且完整的结果**：`junit-fork` 执行、非 `partial`（非 `--fail-fast` 早停）且 `exit=0` 才写入；红结果写入即清除该模块全量与全部选择集分桶。
- **命中条件（模块行为指纹逐字节一致）**：
  - 缓存键按选择集分桶（全模块用 `artifactId`，子集用 `artifactId#sel:<hash>`），不同选择集互不冒充或投毒；
  - 纳入：运行时维度（`nop-ib` 版本 + JDK 主版本）+ 选择集本身 + 本模块磁盘输出目录存在性 + 本模块 `UnitIndex.classesDigest()` + 全部传递上游 reactor 模块的磁盘输出目录存在性、`UnitIndex.classesDigest()` 与 `resourceDirs` 哈希 + 本模块 main/test 资源哈希 + 仓内 `test-jar` 依赖的上游 `testResourceDirs` 与已安装 `-tests.jar` 文件哈希 + 外部非 `system` 依赖坐标（对外部 `-SNAPSHOT` 与外部 `test-jar` 额外纳入按 `(path, size, mtimeMs)` 缓存的 jar 内容哈希；文件缺失时 fail-safe 返回 `null`）+ 全部 Surefire 事实；
  - 任一必需成分缺失（索引缺失/旧版本、模型过期、输出目录不存在、外部 `-SNAPSHOT` jar 缺失）→ 指纹 `null` → **绝不命中**（fail-safe）。
- **显式性与逃逸**：命中输出 `kind="cached-up-to-date"`、`cached: true` 与提示告警；外部运行环境（DB/容器/宿主状态）不在指纹内，`--no-cache` 禁用缓存、`--force` 单次绕过命中；`--class`、`--rerun-failed` 与 Maven 回退路径永不缓存。

## 九、命令面与反馈契约

| 命令 | 语义 | 关键参数 |
|---|---|---|
| `nop-ib status` | 模型/索引健康、工作区变更集 | `--json` |
| `nop-ib plan` | 只算不做：编译集、测试集、回退原因 | `--paths`、`--allow-partial`、`--json` |
| `nop-ib explain` | 解释文件/模块归属、能力分级与模块内依赖者 | `<file\|module>`、`--json` |
| `nop-ib compile` | 选择性编译与资源同步 | `--paths`、`-pl`、`--on-fallback=maven\|fail`、`--json` |
| `nop-ib test` | 默认预编译 + 选择并执行测试 | `--affected`、`--class`、`-pl`、`--rerun-failed`、`--runner`、`--no-compile`、`--no-cache`、`--force`、`--fail-fast`、`--json` |
| `nop-ib check` | 编译 + 受影响测试（AI 主入口，编译恒开） | `--paths`、`--on-fallback`、`--fail-fast`、`--no-cache`、`--force`、`--json` |
| `nop-ib model refresh\|show\|index` | 重建/查看 `model.json` 与单元索引 | `--json` |
| `nop-ib serve` | `serve --http [--port N]` 多项目 HTTP 服务；无参为 stdio JSONL | `--http`、`--port` |
| `nop-ib cache size` | 查看单元索引缓存占用 | `--json` |
| `nop-ib clean` | 显式选择器清产物 + 单元索引 + 测试缓存（模型过期拒绝） | `-pl` / `--paths`、`--json` |
| `nop-ib mvn` | 白名单真 Maven 透传（`install\|package\|clean\|dependency:*\|surefire:*`） | `<args...>`、`--json` |
| `nop-ib classpath` | 只读导出有序 classpath / JEP 293 argfile | `--module`、`--scope`、`--format`、`--out`、`--json` |
| `nop-ib bench` | 成本基线实测 | `<module>`、`--json` |

### 精简结构化诊断与失败载荷契约（`--json`）

- **测试失败（`failures`）**：内联输出精简结构化数组，每项 `{module, class, method, type, message(≤500), topStackFrames(≤8，剥离模块前缀后优先过滤 JUnit/JDK 反射帧保留用户帧)}`；单模块最多内联 **20 条**（超限附 `failuresTruncated: true`、`failuresTotal`）；`failedDetail` 内联上限 **8KB**（超限附 `failedDetailTruncated: true`），同时附 `logFile`（`_tmp/nop-ib/<cmd>-<ts>.log`，恒保留 100% 完整输出）与 `forkLog`（若有）。
- **编译诊断（`diagnostics`）**：按模块内联上限 **30 条**（超限附 `diagnosticsTruncated: true`、`diagnosticsTotal` 与 `logFile`）；`RunLog` 与 stderr 恒保留完整诊断。
- **退出码**：`0` 成功；`1` 编译或测试失败（含 `--fail-fast` 触发失败早停）；`2` 回退被 `--on-fallback=fail` 拒绝；`3` 用法/配置错误；`6` 结果不完整（`--allow-partial`）；`75` Maven 委托超时（`EXIT_MAVEN_TIMEOUT`）。

## 十、正确性门

与 `01 §十` 的映射：

| 不变量 | 本引擎的强制点 |
|---|---|
| I1 跨模块污染 | ABI/常量 digest 判定 + 反向闭包；禁止 intra-project 主 jar |
| I2 `clean` 失效 | 产物目录存在性校验 + 单元索引与缓存同步失效 |
| I3 AOP 产物 | L3 模块恒回退 Maven |
| I4 删除残留 | 旧索引反查 + 孤儿 `.class` 清扫（保护额外源根） |
| I5 数据/模型驱动测试 | 放宽矩阵与资源过滤回退优先于选择集 |
| I6 索引召回无上界 | 索引缺失/版本不匹配 → 保守全测或全量重编，绝不静默降级 |

额外硬门：

1. 未执行的测试不得计为通过；`partial` / `failFast` / `wideImpact` / `cached` 必须同时在人类输出与 JSON 中显式可见；
2. 任何回退/部分/宽影响都必须携带原因；
3. `--fail-fast` 早停结果绝不写入测试缓存，有失败时必返回退出码 `1`；
4. 模型过期、索引异常、外部 `-SNAPSHOT` jar 缺失、待恢复编译未清除 → 一律不得给出快路径缓存命中或假绿结论。

## 十一、性能原则与测量

优化顺序：**不启动 Maven** > **不重复委托** > **不重跑已绿模块（缓存）** > **少重跑失败路径（`failed-only` / `exit-2` 仅补缺类 / `--fail-fast`）** > **少编译**。465 模块规模下坚持：

- `units/<module>.bin` 按需懒加载，禁止单次调用全量反序列化全仓索引；
- `--paths` 仅扫描命中模块及其直接依赖；
- 上游缓存指纹通过 `UnitIndex.classesDigest()` O(1) 聚合；
- 任何优化不得以放宽 §6.5 / §十 为代价。

## 十二、拒绝了什么（含防御性红线）

| 方案 / 诱人的防御性设计 | 拒绝理由 | 现行极简替代 |
|---|---|---|
| 写 Maven 扩展 / 生命周期钩子 | 每次调用仍付 Maven 骨架成本，无法提供 plan/JSON/选测协议 | 独立轻量服务 + 一次性 `model.json` 导出 |
| 每轮全仓校验 `target/` 外部篡改 | 465 模块全量 stat 吃掉亚秒级优势 | 仅核查输出目录存在性与单模块索引健康；并发裸 `mvn` 写同一 worktree 属未定义行为 |
| 编译失败事务化回滚（stash/restore） | 备份/恢复 `.class` 复杂度高且拖慢正常路径 | `pending-compile-impact.json` 持久待恢复范围 + fail-loud + 冷路径 Maven 恢复 |
| 自研 `pom.xml` / 资源过滤 / 全量 `compilerArgs` 镜像 | 维护黑洞，语义漂移即假绿 | `model.json` 导出 + 高频白名单镜像 + 白名单外直接回退 Maven |
| 源码 AST 解析 / DI 容器静态仿真 / **JaCoCo 动态覆盖** | 引入重型分析栈，插桩拖慢每次测试且覆盖映射易漂移漏测（反射/数据驱动） | ASM 字节码图 + 仓内父类/接口多态选测边 + 模块级绿缓存 + 跨模块保守加宽 |
| 跨进程文件锁（`.mvn/build.lock`）/ 分布式状态机 | 裸 `mvn` 不遵守自定义锁，叠锁只增死锁与维护成本 | 单宿主 HTTP 服务进程内 per-project `ProjectQueue` lane + 状态文件原子写盘 |
| 把 `nop-ib` 并入 `nop-cli`（Quarkus） | 启动与依赖面过大，违背亚秒级反馈目标 | 独立零 IoC/零 DB 单 uber-jar |
| 每次重算全量外部 release jar 哈希 | 465 模块下 IO 成本不可接受 | release jar 按坐标不可变性零 IO；仅可变 `-SNAPSHOT` 与 `test-jar` 走 `(size, mtime)` 缓存哈希 |
| 用 intra-project 主 jar 作编译 classpath | 冻结快照导致假绿 | 强制 reactor 输出目录物化 |

## 十三、与既有子系统的关系

- **`nop-javac`**：唯一磁盘编译底座；本引擎只做选项装配、作用域与调度。
- **`nop-bytecode`**：ASM 字节码底座；不引入第二套字节码栈。
- **`nop-lint`**：互补；本引擎不承担实时编辑诊断。
- **同目录专题设计**：worker 复用与调度见 [`06-junit-worker-reuse-and-generalization-design.md`](06-junit-worker-reuse-and-generalization-design.md)；服务化并发模型见 [`07-service-mode-design.md`](07-service-mode-design.md)；代码生成任务钩子见 [`08-codegen-task-hooks-design.md`](08-codegen-task-hooks-design.md)；异步 Job API 见 [`09-async-job-api-design.md`](09-async-job-api-design.md)；多 agent 协调见 [`10-multi-agent-coordination-design.md`](10-multi-agent-coordination-design.md)；免打包调试启动见 [`11-dev-launcher-design.md`](11-dev-launcher-design.md)；编译范围一致性见 [`12-compile-scope-consistency-design.md`](12-compile-scope-consistency-design.md)。
