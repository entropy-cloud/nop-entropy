# nop-ib 增量编译与测试（AI 日常入口）

> 状态: 规范性文档（Wave 0–11 已落地；Wave 10 服务化 / Wave 11 治理）。
> 设计权威与执行状态见 AI 开发记录区的设计文档 05/06/07 与单文件 roadmap（按边界规则此页不直接链接 ai-dev 路径）。

## 何时用

**平台开发期的日常编译与测试一律走 nop-ib；`mvn` 只用于最终打包**（`install`/`deploy`/发布镜像/CI/全量冷构建）。

**唯一使用入口是服务形态**：`~/nop-ib/bin/start.sh` 启动后，任何程序向 `http://127.0.0.1:8188/v1/run` 发送 `{projectDir, cmd, args, wait}` 即可；同项目自动串行排队、跨项目按机器预算并行。安装/使用说明见 `~/nop-ib/README.md`（由 `nop-tools/nop-ib/bin/package-ib.sh` 打包生成）。

**推荐调用方式是 `ib-run` 薄壳**（`~/nop-ib/bin/ib-run`，仍走 HTTP 服务，不绕过队列）：

```bash
~/nop-ib/bin/ib-run check --paths <变更文件> --json     # projectDir 自动取 cwd 的 git root
~/nop-ib/bin/ib-run --dir <仓库根> status              # 显式指定项目目录
~/nop-ib/bin/ib-run model refresh
```

它内部完成：health 预检（不可达时提示 `start.sh`）→ JSON 组装（参数直传，保留含空格/引号/反斜杠路径）→ 异步 `POST /v1/run wait=false` + **长轮询链** `GET /v1/job/{id}?waitMs=10000` 并在 stderr 实时输出排队/运行进度（10s 节流）→ 摘要输出 `exit=`/`fallback=`/`log:` 并透传构建退出码（`--json` 时 stdout 输出终态 JSON 快照正文）；失败时附带 stderr 尾部；队列满 429 时显式展示 `queueDepth`/`queueLimit` 与重试提示。客户端 deadline 默认取 `/v1/health` 下发的 `timeouts.jobStallTimeoutMillis`（旧服务回退内置 30min），`IB_RUN_TIMEOUT` 秒数可覆盖。实现为 **sh 薄包装 + shaded jar 内置 Java 客户端**（`io.nop.ib.ibrun.Main`）——无 python3/curl 依赖，需 PATH 上有 JDK 21+ 的 `java`。端口可用 `IB_PORT` 覆盖。脚本不随仓库分发（由 `package-ib.sh` 打包到 `~/nop-ib/bin/`），故优先使用它而非手拼 curl；等价的原始 HTTP 契约见下文命令面。

`nop-tools/nop-ib/bin/ib` 不是调用方入口：CLI 子命令与服务共享同一套 Command 实现，`bin/ib serve` 仅用于启动服务本身；调用方（AI/脚本）一律走上面的 HTTP 接口，不要再直接执行 `ib check/test/compile/model refresh` 等——CLI 路径绕过服务队列与并发治理（无跨进程锁，`model refresh` 与服务并发时会出现长时间静默阻塞），已从使用面收敛移除。

**回滚开关**: 任何时候直接用 `./mvnw` 即可（mvnq 已于 Wave 11 移除出依赖链，裸 mvn 可直接使用），`nop-ib` 不占用任何排他资源（无文件锁，并发由进程内 lane 控制）。

## 前置（每个 worktree 一次性）

```bash
curl -s -X POST http://127.0.0.1:8188/v1/run -d '{"projectDir":"<仓库根>","cmd":"model","args":["refresh"],"wait":true}'  # 导出 Maven 构建事实（~50s）
curl -s -X POST http://127.0.0.1:8188/v1/run -d '{"projectDir":"<仓库根>","cmd":"model","args":["index"],"wait":true}'    # 扫描产物建单元索引（~4s）
```

模型过期（任一 pom 变化）会让所有快路径结论失效——此时先 `model refresh`，或直接回退 Maven。Maven 委托默认 10 分钟超时（`nop.ib.maven.timeout` 分钟数可覆盖），超时显式报 `maven delegation timed out`。测试执行实时向 job 日志输出每测试类 `RUN`/`PASS|FAIL|TIMEOUT` 行，失败时立即输出 `ERROR` 与堆栈明细；单类 watchdog 超时也输出明确 `TIMEOUT` 行。

`model refresh` 的依赖解析批次失败时会拆分重试，以隔离实际失败的模块；缺少解析结果的模块仍标记为未解析并走回退，不把空结果当作有效 classpath。聚合模块按 `packaging=pom` 判定并跳过依赖解析（effective-pom 合成的默认 `sourceDirectory` 不影响判定），其名称不进入未解析列表。Windows 下按模块枚举源码时统一使用 `/` 作为仓库相对路径分隔符。

**上游依赖与产物缺失是自动处理的（与 mvn 心智一致）**：clean 状态（无任何 target 目录产物）下在仓根发起 `compile` / `test` / `check` 一条命令即可，无需按依赖序手工 bootstrap。ib 编译任何模块前校验其上游 classpath 产物目录存在且指纹新鲜，缺失/陈旧上游按依赖拓扑序自动先编译（单模块全源集；已有 target 目录下 generated-sources 生成源的主代码注解处理器模块直接复用生成源走快路径，仅生成源缺失时委派真 Maven；JMH 基准测试与 picocli 元数据等非主代码处理器不触发 Maven 回退）；外部删除 target/classes 产物目录后重跑会判定 stale 并自动重建，测试缓存（cached-up-to-date）同样要求产物在磁盘上真实存在。

**作业诊断契约**：
- `GET /v1/job/{id}` **缺省 `waitMs=60s` 是长轮询**：作业未终态时请求阻塞至状态变化或 60s；**只想要即时快照必须带 `?waitMs=0`**。非终态快照含 `phase`/`elapsedMs`（当前执行阶段，来自 ProgressRegistry）与 `logTail`（持久日志 `.nop-ib/jobs/{id}.log` 尾部 20 行）——长时间 Maven 子进程（refresh 的分块 dependency:list、maven-delegate 回退）不再是无信息的"假死"。
- Maven 4 特性注记：`help:evaluate -DforceStdout` 与其他 goal 同命令连跑时吞输出——`model refresh` 的 localRepository 解析必须独立成次调用（实测裁定）。
- 变更检测 hash 统一为 XXH64（`io.nop.ib.util.FastHash`，16 位 hex；旧 SHA-256 记录 64 位 hex，混存只触发一次性 staleness → refresh 重写）。指纹类 hash 不承载完整性语义，1/10 性能预算机器上 SHA-256 常数开销不可接受。
- Maven 回退的 test 汇总以各模块 target 目录下的 surefire XML 报告为权威源：`-q` 会吞掉 console 的 `Tests run:` 行，console 解析为兜底（修复"回退跑完却报 run=0"）。

## 命令面

> 下表用 `ib <cmd>` 记法描述命令语义；实际调用一律映射为 HTTP：`ib check --paths f` ≡ `POST /v1/run {"projectDir":"<仓库根>","cmd":"check","args":["--paths","f"],"wait":true}`。服务 `cmd` 白名单：`status|plan|explain|compile|test|check|model|clean|mvn|classpath`。

| 命令 | 用途 |
|---|---|
| `ib status [--json]` | 模型/索引健康、当前变更集 |
| `ib plan --paths <files...> [--json]` | 只算不做: 编译集/测试集/回退原因/下游候选。`abiPredictionPrecise:false` 表示编译前不能精确预测 ABI 变化，不表示实际编译或测试已完成 |
| `ib compile --paths <file...>` / `ib compile -pl <module>` | 选择性编译（`--json` 内联 `diagnostics` 每模块上限 30 条，超限附 `diagnosticsTruncated`/`logFile`，完整诊断恒落运行日志与 stderr） |
| `ib test --affected` / `ib test -pl <module>` / `ib test --class [mod:]Class` / `--rerun-failed` | **默认先增量编译**（与 `check` 同通道，编译范围镜像测试作用域；`model-stale` 且确定全量委派 `mvn test` 时折叠为单次 Maven 调用），再经 `junit-fork` 常驻 worker 池执行（差分重跑默认 `failed-only`，`nop-ib.config.json` `test.moduleRerunMode="full"` 或 `-Dnop.ib.moduleRerunMode=full` 可切回全量；`exit-2` 缺类重试前对 main/test `.class` 做字节码指纹对拍，仅缺失类文件 `Name.class`/`Name$*.class` 变更时只补缺失类并合并两轮结果与首轮失败，其余任何变更/删除/无快照一律回退全列表重跑；快照录制显式禁用；批超时看门狗）。**模块间并行**：`--affected` 与 `-pl` 的模块列表均由模块槽位并行处理（总 worker 预算 `4×cores` 以公平令牌池下发，LPT 派发，报告按 plan 顺序；`nop.ib.workerBudget` / `nop.ib.moduleSlots` 可覆盖）。**`--fail-fast`**（默认关闭）：首个失败后停止派发未开始的类/模块，显式输出 `partial:true`/`failFast:true`/`unrunClasses`/`unrunModules`，不写缓存且返回退出码 `1`。`--no-compile` 显式关闭预编译（JSON `compiled:false`）; 编译失败以编译退出码结束、不派发测试（零假绿）; `--runner surefire` 可显式退出到 Surefire |
| **绿结果缓存（test/check 默认开启）** | 指纹命中时输出 `cached:true` 并跳过重执行。指纹按选择集独立分桶，纳入运行时维度（ib 版本 + 完整 JDK 版本）、本模块与全部传递上游的 `UnitIndex.classesDigest()`（`contentHash`+`abiDigest`）与资源目录哈希、仓内 `test-jar` 的 `testResourceDirs` 与已安装 `-tests.jar`、外部 `-SNAPSHOT`/外部 `test-jar` 文件哈希（按 `(size, mtime)` 缓存，缺失返回未命中）、surefire 配置（含 `additionalClasspathElements`）与本项目 `nop-ib.config.json` 的 `test` 子对象内容哈希；任一上游缺索引或格式不匹配（v3）时 fail-safe 返回未命中。`--fail-fast` 早停（`partial:true`）、`--class`/`--rerun-failed`/Maven 回退路径永不缓存；`--no-cache` 禁用、`--force` 单次绕过。 |
| **compilerArgs 与资源过滤两分法** | pom `compilerArgs` 白名单参数（`-parameters`/`-g`/`--add-modules <值>`/`--enable-preview`）由快路径逐字回放；白名单外参数自动 Maven 回退并点名。`<resource><filtering>true</filtering>` 模块跳过原样资源对账，其资源目录内文件变更自动回退 Maven。 |
| `ib check --paths <file...>` | **AI 日常主入口**: 编译 + 受影响测试（支持 `--fail-fast`；`--no-compile` 对 `check` 无效，编译恒开） |
| `ib classpath --module <app> [--scope main\|test\|runtime] [--format raw\|argfile] [--out <path>] [--json]` | 只读导出有序 classpath（模块 classes 输出目录优先，外部依赖只读解析；相对目录转绝对路径）。`runtime` = main + 运行期依赖，供应用启动。`--format argfile` 生成 Java argfile（JEP 293）规避 Windows 命令行长度限制；不修改构建状态 |
| `ib explain <file\|module>` | 解释归属/能力分级/依赖者 |
| `ib model refresh\|show\|index` | 模型与索引维护 |
| `ib bench <module> [--json]` | 四类成本基线实测 |
| `ib serve` | JSONL 常驻协议；`serve --http [--port N]` = 多项目 HTTP 服务（见 `~/nop-ib/README.md`） |
| `ib clean [-pl <module>] [--json]` | mvn-clean 同义面：删选中模块 target 输出 + 单元索引 + 测试缓存条目（模型过期显式拒绝） |
| `ib mvn <args...> [--json]` / 服务 `{"cmd":"mvn","args":[...]}` | 白名单真 Maven 透传（Wave 11）：goal 仅 `install \| package \| clean \| dependency:* \| surefire:*`，经同一 per-project lane 委托真 mvn（`nop.ib.maven` > mvnw > PATH）；白名单外 goal（deploy/release 等）拒绝 exit 3；mvn 退出码原样透传，`--json` 输出 `{cmd,args,exit,outputTail}` |

退出码: `0` 成功; `1` 编译/测试失败; `2` 回退被 `--on-fallback=fail` 拒绝; `3` 用法错误; `6` partial; `75` fallback Maven 进程超时。

## 免打包调试启动（`~/nop-ib/bin/ib-run-dev`）

调试态不生成应用 jar，与 IDEA "以 classpath 运行 main" 同形态：Spring 用模块 classes 输出 + `ib classpath --format argfile` 生成的 Java argfile；Quarkus 复用既有 fast-jar（augmentation 是唯一允许的预打包，启动前只读预检）。

```bash
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo io.nop.demo.spring.SpringDemoMain \
    --debug-port 5005 --port 8080
~/nop-ib/bin/ib-run-dev nop-demo/nop-quarkus-demo io.nop.demo.quarkus.QuarkusDemoMain \
    --framework quarkus --port 8080
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo --status   # 也支持 --restart / --stop
```

PID、日志、argfile、端口记录落 `<仓库根>/_tmp/nop-ib/dev/<module>/`。Spring 必须带 `runtime` 作用域依赖；两个框架都必须从干净 cwd 启动（否则 `src/main/resources/_vfs` 被二次扫入触发 `nop.err.core.resource.duplicate-vfs-resource`）。详细裁定见 `./debugging-and-diagnostics.md` 的启动小节。

## 代码生成任务声明（nop-ib.tasks.json）

模块可在自己目录（或仓库根）放一个 `nop-ib.tasks.json`，声明**代码生成任务**——ib 在快路径编译前/后增量执行它，模板变更不再整体回退 Maven（设计权威见 AI 开发记录区的 nop-incremental-build 设计目录 08 号文档；按边界规则此页不直接链接 ai-dev 路径）：

```json
[
  {
    "name": "nop-precompile",
    "trigger": "before-compile",
    "inputs": ["precompile/*.xgen"],
    "outputs": ["src/main/java/**/_gen/**"],
    "exec": { "type": "java", "mainClass": "io.nop.codegen.task.CodeGenTask",
              "arguments": [".", "precompile"], "classpathScope": "test" }
  }
]
```

- **分层可选**：根级文件对全 reactor 生效；模块级同名任务覆盖根级（非 exec 字段整体替换、exec 逐字段合并）。
- **classpathScope**：`compile|runtime|test`（默认 `test`），语义对齐 exec-maven-plugin——由 ib 用模块依赖闭包自建 classpath。
- **执行体**：`java`（项目 classpath 上的 mainClass）或 `xscript`（runner mainClass + `.xscript` 脚本，ib 不内嵌 XLang）。
- **增量**：inputs 内容指纹 + outputs 存在态未变 → 跳过（`compile/check` JSON 的 `tasks` 数组显式区分 `skipped/executed/failed`）；指纹与任务中间产物落各模块 target 目录的 nop-ib/tasks/ 下（`mvn clean` 自动清）。
- **失败显式回退**：任务失败/无产物/classpath 不完整 → 该轮构建自动委托 Maven 并给出来自任务的 reason；配置错误是 exit 3 用法错误。
- 参考声明：`nop-wf/nop-wf-meta/nop-ib.tasks.json`。

## 运行记录（mvn 输出等价物）

每次 `ib compile/test/check` 自动生成三个持久记录（进程退出后仍可读，AI 会话与事后审计的证据面）:

- **`_tmp/nop-ib/<cmd>-<时间戳>.log`** — 人类可读运行日志（仓库统一临时目录 `_tmp/`）: 每模块结果行 + 缩进的失败明细（类/方法/异常类型/消息，等价 surefire 报告内容）+ javac 编译诊断块 + Maven 回退输出。
- **`.nop-ib/last-run.json`** — 机器可读状态（与 `last-failed.json` 同类的 `.nop-ib/` 状态文件，非临时产物）: cmd/exitCode/modules[]（ok/kind/run/failed/failedDetail/durationMs/warnings/diagnostics）。
- **`.nop-ib/telemetry/jobs-NNNN.jsonl`** — 持久执行遥测账本（跨重启、覆盖 direct-CLI 与服务提交）：每次运行追加一行，记录 **哪个项目/哪条命令/耗时（durationMs/queueWaitMs）/是否失败（exitCode/ok）/是否走 Maven（outcome: fast-path\|maven-delegation\|fallback + fallbackReason）/模块分类计数/服务 job 上下文**。判定规则：整轮 plan 级回退或 `mvn` 直通 → `fallback`；否则有任一模块走 Maven（compile 的 `mavenRebuilt`、test 的 `maven-*` kind）→ `maven-delegation`；否则 `fast-path`。分段滚动（默认 2MB/段），窗口保留最多 8 段或 30 天，磁盘有界。`GET /v1/telemetry?projectDir=P&limit=N` 读最近 N 条 + 效率汇总（byOutcome/byCmd/failures/fallbacks/avgDurationMs）。**这是判断 ib 是否有效的权威账本**。

编译报错与测试报错的完整信息（含 javac file:line:col 诊断、断言消息、worker stderr 尾部、污染事件）都在这些文件里; console 只保留汇总行。历史日志按时间戳累积在 `_tmp/nop-ib/`（临时目录，可随 `_tmp` 一起清理）。

## 正确性语义（调用方须知）

- **结果边界**：回退、`partial`、`failFast`、`wideImpact` 与缓存命中均显式报告；同模块测试选择沿 ASM 父类/接口多态边（单元索引 v3）覆盖仓内 IoC/多态调用，跨模块上游主源码/资源变更对下游执行保守全测加宽；测试缓存指纹覆盖选择集分桶、上游 `classesDigest`/资源/`test-jar`、外部 `-SNAPSHOT` jar 哈希与缺索引 fail-safe；`SourceSnapshot` 覆盖主/测试源与资源目录及可配置内容复核（`nop.ib.snapshot.verifyIntervalMs`）；全部 `.nop-ib/` 状态文件统一采用临时文件原子落盘。测试 JSON 失败载荷内联精简 `failures`（≤20 条、`topStackFrames` ≤8 帧）与有界 `failedDetail`（≤8KB），完整输出恒存 `_tmp/nop-ib/<cmd>-<ts>.log` 与 `forkLog`。外部运行环境差异（数据库/容器/宿主状态）不在缓存指纹内，CI 和发布仍须执行完整构建与测试。
- **中断恢复**：未完成编译传播的记录位于 `.nop-ib/pending-compile-impact.json`；下一次构建会保守恢复，存在该记录时不能使用 `--no-compile` 跳过恢复。不要手工删除此记录来获得绿结果。
- **资源对齐**：受影响模块及其上游的资源复制失败会使构建失败；无关模块的失败会报告，不会阻断定向构建。
- **回退是显式状态**: pom 变更 / XLang 模型或模板变更 / 缺少生成源的主代码注解处理器模块 / L3 AOP 模块 / 模型过期 / 非标准主或测试源目录 → 自动委托 Maven（`nop.ib.maven` > mvnw > PATH mvn；不再经 mvnq），并给出原因；`--on-fallback=fail` 拒绝编译回退。JMH annprocess、picocli codegen 等仅测试/元数据处理器不升级为回退模块；Truffle DSL 等已有生成源时同样走快路径。
- **产物一致性**: 快路径与 Maven 的字节级对拍零差异（-g/--release/-proc 通道对齐，harness 在 `nop-tools/nop-ib/tools/ab_compare.py`）；对拍只证明被测样本，不代表所有模块或变更均已覆盖。
- **能力分级**（产物证据法）: L0 快路径（默认）/ L1 xgen 模板（模板变更回退,手写源码快路径）/ L2 主代码注解处理器（已有生成源快路径,缺失生成源才回退；测试/元数据处理器不属 L2）/ L3 AOP 产物（恒回退）。
- **模块串行 + 拓扑序**执行；产物目录与 Maven 共用，禁止 intra-project jar 进 fast-path classpath。
- **并发模型（Wave 11）**: 无文件锁——服务 per-project lane（同项目 FIFO 串行，上限 32，空闲超 TTL 自动回收线程、下次提交重建）+ 跨项目全局预算 `max(2, cores/2)` + 单 job worker 压制；项目身份以 reactor 根 real-path 归一（子模块目录/symlink 别名提交收敛到同一 lane）。job 磁盘日志封顶 16MB（保留头部，与内存 mirror 语义一致），`.nop-ib/jobs/` 孤儿日志由 reaper 按 24h TTL 清理。
- **仓库分层**: 本项目模块间依赖=reactor 输出目录（永远最新，永不 install）；第三方依赖=公共仓（`~/.m2/repository`，可用 `NOP_IB_COMMON_REPO` 覆盖）**只读解析**；worktree 私有仓（`.m2-repo`）仅作冷路径回退时的 fallback，且 nop-ib 从不写任何仓库。本项目编译产物只存在于各 worktree 的 `target/`，天然无跨 worktree 竞争。

## 实测基线（本机,勿外推）

- `noop`（status+plan）0.8–1.2s;单文件方法体编译 0.7–1.5s（Maven 骨架 3.4s）;ABI 变更扩散 5 下游 11 文件 1.37s;`check` 端到端 4.5s。
- 刷新模型 52s（457 reactor project）;全量索引 4s（383 模块）。
- **`test` 对 `mvn test`**: 4 模块切片中位数 **9.2s vs `mvn test -T 1C` 11.9s**;单模块对照（orm-geo/spring-core-starter/stream-connector-jdbc 14/15/71 tests）与 surefire 逐类 parity 零差异、4.2s vs 13.2s;**共同语料 sweep（149 模块交集）302s/14001 tests vs mvn 345s**;全语料（267 派发模块）nop-ib 一次确定性跑完——mvn 在本机四次尝试全部因时序敏感类失败级联 skip 147-220 模块且存在无看门狗挂死（单跑无法完成全语料）。失败集逐类 parity 零未解释差异。
- 测试执行拓扑: 总 worker 预算 `4×cores`（`nop.ib.workerBudget` 覆盖）+ 模块槽位 `budget/4`,模块公平份额 = min(类数, budget/并发模块数)——全仓每模块 ≈4 worker（对齐 surefire `forkCount=4`）。派发面 = 索引判定的可执行测试类（自有 JUnit 测试注解/@Nested/索引内超类链;嵌套 helper 与 codegen 入口类不派发）。
