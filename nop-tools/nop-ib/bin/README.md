# nop-ib — 无状态增量编译与测试服务

面向 AI（与开发者）的日常编译/测试反馈服务。**平台开发期的编译与测试一律走 nop-ib；`mvn` 只用于最终打包**（`install`/`deploy`/发布镜像/CI/全量冷构建——或经 `ib mvn` 白名单透传排队）。

## 目录结构

```
~/nop-ib/
├── nop-ib.jar      # CLI + 服务 jar（shade 单 jar，自包含，无外部依赖目录）
├── bin/
│   ├── ib          # CLI 客户端（任意 cwd、任意 Maven 项目；调试用）
│   ├── ib-run      # 服务 HTTP 薄壳（AI/脚本主入口，CLI 形态 + 队列治理）
│   ├── ib-run-dev  # IDEA 式免打包启动（classpath argfile / PID / stop/restart）
│   ├── start.sh    # 启动 HTTP 服务（默认端口 8188，env NOP_IB_PORT 可换）
│   ├── stop.sh     # 停止服务
│   ├── ib.cmd / ib-run.cmd / start.cmd / stop.cmd
│   │               # Windows cmd 对应入口（ib-run-dev 无 cmd 版：其进程管理依赖 POSIX 工具）
│   └── logback-service.xml  # 服务专用日志配置（root INFO，NOP_IB_LOG_LEVEL 可覆盖）
├── nop-ib.log      # 服务日志（启动前按大小轮转，保留 .1/.2/.3）
├── nop-ib.pid      # pid 文件
└── README.md       # 本文档
```

## 启动 / 停止

```bash
~/nop-ib/bin/start.sh     # 幂等：已在跑则报告健康状态；默认端口 8188
~/nop-ib/bin/stop.sh      # 停止（SIGTERM，10 秒不退升级 SIGKILL；kill 前校验进程身份）
NOP_IB_PORT=9000 ~/nop-ib/bin/start.sh   # 换端口
```

健康检查：`curl http://127.0.0.1:8188/v1/health` → `{"version","cores","workerBudget","activeJobs","pendingTotal","engines","heapUsedMb","uptimeMs"}`。

- `start.sh` 以**健康探测**判定幂等：端口上已有健康实例时直接认领退出，即使 pidfile 缺失/陈旧；端口被非 nop-ib 进程占用时快速失败并打印日志尾部。
- 服务日志默认 **INFO**（`logback-service.xml`；`NOP_IB_LOG_LEVEL=DEBUG` 可恢复 javac 详细诊断），并在每次真正启动新进程前按 100MB 轮转，保留 3 份。
- 单类测试超过 `nop.ib.forkTimeoutSeconds`（默认 300s，项目可在 `nop-ib.config.json` 的 `test.forkTimeoutSeconds` 覆盖）会被看门狗终止并记为失败（不重试）。重测试项目应显式调大该值。

服务自描述（AI 零先验接入入口）：`curl http://127.0.0.1:8188/v1/help` —— 返回命令白名单、端点、退出码、配置项与任务声明契约的机器可读摘要。

> 只 loopback 监听（127.0.0.1），无鉴权——本机开发工具边界。

## 服务调用（AI 主入口）

任何程序向服务发送 **项目地址 + 指令**：

```bash
# 同步等待结果（多数场景）
curl -s -X POST http://127.0.0.1:8188/v1/run -d '{
  "projectDir": "/path/to/project",
  "cmd": "check",
  "args": ["--paths", "src/main/java/Foo.java", "--json"],
  "wait": true
}'

# 异步：wait=false 返回 job id，轮询 GET /v1/job/{id}
curl -s -X POST http://127.0.0.1:8188/v1/run -d '{"projectDir":"...","cmd":"test","args":["-pl",":module"],"wait":false}'
curl -s http://127.0.0.1:8188/v1/job/job-42
curl -s "http://127.0.0.1:8188/v1/jobs?limit=20"     # 最近 job 摘要（exit/时长）
curl -s http://127.0.0.1:8188/v1/queue               # 各项目 lane：depth/runningCmd/pending
```

### 异步 Job API（长轮询 / 进度 / 运行中取消 / 任务日志，design 09）

- **幂等 submit**：请求体可选 `clientRequestId`——AI 侧超时重试带同一 key（绑 projectDir）不会重复排队；命中时返回既有 job 并标 `replayed:true`。
- **长轮询**：`GET /v1/job/{id}?waitMs=N&logTail=N`。`waitMs` 缺省 60000ms、clamp `[0,300000]`，未终态等满后返回 HTTP 200 中间态 `{id,state,phase:queued|running,queueAhead,elapsedMs,progress?,logPath,waitedMs}`（**不是错误**，AI 侧循环调用直到终态）；`waitMs=0` 纯快照。`logTail=N` 附带任务日志尾部 N 行（clamp 500，尾部按块读取）。
- **进度**：job 进行中快照/中间态带 `progress`（test 报 `modulesDone/modulesTotal`，compile 报编译选择集规模）。2026-11-21 起 `phase`/`elapsedMs` 覆盖长 Maven 子进程阶段：`model refresh` 的每个 maven 子步骤（--version / localRepository / effective-pom dump / dependency:list 及分块重解析）、`maven-delegate` 回退（附 cmd 摘要）——长刷新不再是无信息的"假死"。
- **运行中快照自带诊断**：非终态 `/v1/job/{id}` 快照含 `elapsedMs` 与 `logTail`（任务日志尾部 20 行），job id 重启回收时旧日志会被清掉，不会混入上一轮内容。
- **任务日志**：每个 job 落盘 `{repoRoot}/.nop-ib/jobs/{id}.log`（stdout `[out]` / stderr `[err]` 双流带标记），路径在 `logPath`；job prune（终态 10 分钟）时同步删除文件。
- **运行中取消**：`DELETE /v1/job/{id}` 对 QUEUED 与 RUNNING 均有效——RUNNING 走协作式取消：树终止该 job 登记的全部子进程（含 surefire 孙进程）+ 中断 job 线程，置 `cancelled`（exit=-1），日志尾写取消记录；终态 job 返回 409 `already-terminal`。
- 长轮询走独立 4 线程小池：占满时 `/v1/job` 立即返回纯快照（`waitedMs=0`），读端点（health/jobs/queue）永不被饿死。
- **历史与合并**：终态任务最近 100 条内存保留（重启清空），`GET /v1/jobs` 查询；与排队中（未启动）job 完全同参的提交自动合并（`coalesced:true`），详见下方「多 agent 排队协调」与 `/v1/help` 的 `queueing`/`coalescing` 节。

- `cmd` 白名单：`status | plan | explain | compile | test | check | model | clean | mvn | classpath`
- `projectDir` 可以是仓库根、**子模块目录**或 **symlink 别名**——服务统一归一到 reactor 根（同项目只有一条构建队列，杜绝并发踩踏）
- payload 与 CLI `--json` 同构（NDJSON 序列）；`exit` 字段即构建结果：`0` 成功 / `1` 失败（含 `--fail-fast` 早停失败） / `3` 用法或配置错误 / `6` partial / `75` 回退 Maven 进程超时
- `fallback.reason` 非 null 表示该轮走了 Maven 回退及其原因；JSON `cached:true` 表示测试缓存命中（未执行）、`compiled` 表示 test 前的预编译状态、`failures`/`diagnostics` 内联精简并附完整 `logFile`/`forkLog` 路径
- 差分重跑默认 `failed-only`（`nop-ib.config.json` `test.moduleRerunMode: "full"` 或 `-Dnop.ib.moduleRerunMode=full` 可切回全量）；`--fail-fast` 首败即停且不写缓存；全部 `.nop-ib/` 状态文件统一原子落盘
- **同项目串行 + 自动排队**：同一项目一次只跑一个构建，其余 FIFO 排队（上限 32，满则 429）
- **跨项目自适应并行**：全局预算 = CPU 核数一半（本机 16 核 → 8）

## 新项目接入（一次性）

```bash
~/nop-ib/bin/ib model refresh    # 导出 Maven 构建事实；耗时按规模分级：小项目 ~10s、
                                 # 中型 ~1-2min、大型 reactor 数分钟～20min+（与机器负载强相关）
~/nop-ib/bin/ib model index      # 扫描产物建单元索引（~4s；失败可单独重跑，不影响已保存模型）
```

之后模型随 pom 变化自动检测过期；过期时服务自动回退真 Maven 并给出原因，重新 `model refresh` 即恢复快路径。

**产物缺失/上游未构建是自动处理的（mvn 心智）**：在仓根 `ib compile` / `ib test` / `ib check` 一条命令即可——clean 状态（无任何 target/）下直接可用，无需任何按依赖序的手工 bootstrap。ib 会在编译任何模块前校验其声明的上游 classpath 产物目录存在且指纹新鲜；缺失/陈旧的上游按依赖拓扑序自动先编译（单模块全源集；生成源/注解处理器模块自动委派真 Maven），不需要用户手工按模块顺序逐个引导。外部删除某模块 `target/classes` 后重跑，该模块被判定 stale 并自动重建。**代码生成模块（antlr4 等）**：`target/generated-sources/**` 与 src/main/java 同权参与快路径编译（mvn add-source-root 语义）——增量编译手写源时生成源缺失产物会被一并编译；生成源本身不存在（生成器未跑过）时该模块自动委派真 Maven 重建。

### 项目根识别契约（重要）

- 服务把 `projectDir` 归一到 **Maven reactor 根**：优先识别 `mvnw` + `.mvn/` 标记；否则沿连续 pom 链向上取顶。同 reactor 只有一条构建队列。
- **嵌套项目告警**：一个带自己 `pom.xml` 的独立项目若嵌套在一个含 `mvnw` 的父仓目录内，会被归一到父仓——提交相对路径时构建的是父仓而非嵌套项目。嵌套/无仓独立项目一律用 `ib-run --dir <绝对路径>` 或绝对 `projectDir` 显式指定。
- **单模块项目一等支持**：非聚合器项目（repo 根即唯一模块）的 refresh/compile/test 与多模块完全同权。

## ib-run 薄壳（推荐的命令行形态）

```bash
~/nop-ib/bin/ib-run check --paths src/main/java/Foo.java --json   # projectDir 从 cwd 的 git 根推断
~/nop-ib/bin/ib-run test -pl :module-name
~/nop-ib/bin/ib-run model refresh
~/nop-ib/bin/ib-run --dir /path/to/project status                  # 显式项目（嵌套/多仓场景必用）
~/nop-ib/bin/ib-run test -pl :module --quiet                       # 关闭 stderr 进度通道
```

- 自动从所在 git 仓推断 `projectDir`（`git rev-parse --show-toplevel`），异步提交后轮询服务，**排队时在 stderr 显式提示**：`queued: N job(s) ahead (running: job-K) — waiting, Ns so far | log: <路径> (poll GET …)`（每 10s 刷新），运行期输出 `running: <phase> (Ns) | log: <路径>`；结束在 stderr 打印 `exit=… state=… fallback=…` 与日志路径，并透传构建退出码（0/1/3/6/75）。
- **stdout 契约**：参数含 `--json` 时，stdout 输出终态 job 快照 JSON（含 payload），stderr 只承载进度/汇总——stdout 恒为机器可解析形态；无 `--json` 时 stdout 为空。
- 服务不可达时报错并提示 `bin/start.sh`（exit 75）。`IB_PORT` 可换端口。
- **零参安全**：`ib-run` 不带任何构建参数（如 `ib-run status`、`ib-run model refresh`）
  不会因 bash 3.2 空数组展开崩溃；参数列表只经内部 `ARGS_TEXT` 字符串化一次。
- **`--json` stdout**：输出终态 job 快照 JSON 原文（2026-11-30 修复——旧实现打印的是临时
  快照文件路径）；`scopeExpanded` 为契约字段，`0` 也输出。

### 多 agent 排队协调（要点，详见 /v1/help 的 queueing/coalescing 节与 design 10）

- 同一项目一次只跑一个构建（FIFO lane，排队上限 32、满则 429）；不同项目按全局预算并行。
- 排队中的 job 快照含 `queueAhead`/`queueAheadIds`/`runningJobId`/`queueWaitMs`；**绝不携带** `progress`/`logTail`（那是正在运行的 job 的 lane 级事实，泄漏会被误读为自己的执行进度）。
- **历史保留**：终态任务（done/failed/cancelled）在**内存中**始终可查——最近 100 条跨项目共享（不受时间淘汰、重启即清空），`GET /v1/jobs` 返回。提交前先查历史可评估 lane 拥挤度与典型耗时。
- **超限拒绝**：lane 排队上限 32，满则对新提交 429；**排队中的记录绝不自动丢弃**（等待方不能看到自己的 job 消失）。自治 agent 收到 429 应带 clientRequestId 指数退避重试。
- **历史过滤**：服务是多项目共享的——`GET /v1/jobs?projectDir=<绝对路径>` 只看自己项目的任务，避免混入其他 agent 的 job。
- **同参合并**：与**排队中**（未开始执行）job 完全相同（projectDir+cmd+args）的提交会合并到它（响应 `coalesced:true`），不重复排队；**运行中**的 job 不吸收提交——相同命令重新排队，源码没变时重跑会命中测试缓存，变了则正确重建。
- **缓存阶梯**：模型新鲜 + 指纹未变 → 测试缓存命中（秒级返回）；有变更 → 快路径增量；模型 stale → 每个排队 job 各付一次全量 Maven 回退（最贵）。**pom 变更后先 `model refresh` 一次再发起批量构建**，把整个 lane 拉回快路径。

## 编译范围契约（`--paths` 扩张，2026-11-30 起）

`--paths` 只收窄**测试派发选择面**；**编译覆盖面**永远是并集，且**必须含被引用到的、
尚未提交的新源文件**。同一工作树上 `ib`（一次性 CLI）与 `ib-run`/HTTP 服务走同一条
`CompileCommand.runCompile` 与同一份 `.nop-ib/source-snapshot.json`，必须得出同一范围
（观测口径 `scopeExpanded` = 编译范围 − `--paths`）。

```
编译范围 = --paths
         ∪ 快照脏集（命中模块 + 一层依赖模块、main/test 源根内）
         ∪ 快照删除集（孤儿 .class 清扫）
         ∪ 引用闭包（命中文件的 import 可达、同模块内；不动点扩展）
```

- **为什么需要引用闭包**：javac 以 `-implicit:none` + `-sourcepath` 编译，**不会**隐式
  拾取未列出的源文件。`Storage.java`（已修改）调用拆分出的 `StorageAssembler.java`
  （尚未 `git add`）时，若后者不在范围内，会报假错"找不到符号"。
- **快照语义**：一条快照记录 = 该文件"上次被判为干净"时的内容。删除集按分级处理——
  记录哈希与当前字节一致（曾编译过）才移出变更集；不一致（改动尚未编译）继续上报一次，
  下一次成功落盘后分级，保证每棵树在一次成功编译后收敛为空变更集。
- **不要**用 `git status` 的数量去核对 `scopeExpanded`：两者度量不同的面（前者对所有
  未提交文件计数，后者只计本模块源根内 + 引用闭包的 `.java`）。同脏态下的严格比对方式：
  对同一个改动文件依次跑 `ib-run compile --paths <相对路径>` 与 `ib compile --paths <同一路径>`
  （以及绝对路径形式），三者 `scopeExpanded` 与 `compile.stats` 必须一致。
- **路径形式**：`--paths` 接受相对路径（相对 reactor 根）与绝对路径（位于 reactor 内），
  两者归一后同范围。
- 契约细节与回归钉：`ai-dev/design/nop-incremental-build/12-compile-scope-consistency-design.md`
  §2.2.1；测试 `TestCompileScopeExpansion#uncommittedNewSiblingIsInScope` 等。

## CLI 直用（不经服务；仅限本地一次性调试，AI 调用方一律走 ib-run/HTTP——CLI 绕过服务队列与并发治理）

```bash
~/nop-ib/bin/ib check --paths src/main/java/Foo.java   # 项目根目录下执行（编译 + 受影响测试）
~/nop-ib/bin/ib test -pl :module-name                  # 单模块测试（默认先自动增量编译；--no-compile 关闭）
~/nop-ib/bin/ib compile --paths <file...>              # 仅编译
~/nop-ib/bin/ib clean -pl :module-name                 # mvn-clean 同义面 + 索引/缓存失效
~/nop-ib/bin/ib clean --paths <changed-file>...        # 只清这些路径所属模块；无法映射=用法错误
#   注意：--paths 以英文逗号分隔，路径本身含逗号不受支持
#   -pl 与 --paths 二选一；都不给 = 全仓清理（显式意图才允许）
~/nop-ib/bin/ib mvn -pl :module-name install           # 白名单透传：install/package/clean/dependency:*/surefire:*
                                                       # 注意 `test` 不在白名单；直接 surefire:test 若 pom 用
                                                       # jacoco argLine，需附 -DjacocoArgLine= 占位
```

`test` 默认派发前先做增量编译（编译失败不派发测试，零假绿）；`--no-compile` 恢复 v1 不编译行为并在 JSON 显式 `compiled:false`。

**编译失败输出形态**（人读模式；AI 调用方按此自纠，无需另跑 mvn 取诊断）：

```text
compile FAILED (failing module: rpg-lang) — javac diagnostics follow; exit will be 1
--- rpg-lang ---
ERROR javac file:///…/Foo.java:12:1: <错误信息>
[nop-ib] log: <run 日志路径>
```

- 摘要行 `compile FAILED (failing module: …)` 只在**红编译**时出现；`compiled: [modules…]` / `compiled: []` 只在**绿编译**时出现（`[]` = 绿且本轮无源码级编译产物，非失败）。
- javac 诊断固定在 `--- <module> ---` 段（stderr）与 run 日志（两种模式都落盘）双通道可读；`--json` 模式诊断在 payload `diagnostics` 字段。
- `ib mvn` surefire 透传被红预编译阻断时同样先打印预编译诊断行，再出 `pre-compile failed (exit …)` 拦截行——不应出现零诊断 exit 1（若出现即 nop-ib 缺陷，修 ~/app/nop-entropy）。
- 真实回退 Maven 时（`fallback.reason` 非 null / 人读 `delegated to Maven`），诊断来自 Maven 输出尾（JSON `fallback.mvnOutputTail`），stderr 优先。

**依赖解析前置条件**：快路径的外部依赖事实来自本机 Maven 仓库（refresh 时解析）。一个从未 install 过 reactor 内 sibling 的多模块仓，`test -pl :module` 会按 `depsUnresolved` fail-safe 回退 Maven（首次全量 `ib mvn install -DskipTests` 一次后恢复快路径）。注：这条只涉及 Maven 外部仓库坐标解析——reactor 内部的上游产物目录缺失/陈旧不需要任何手工步骤，ib 会自动按拓扑序重建（见上文"产物缺失/上游未构建是自动处理的"）。

## 代码生成任务声明（nop-ib.tasks.json）

模块目录（或仓库根）可放 `nop-ib.tasks.json` 声明代码生成任务，ib 在快路径编译前/后增量执行——模板变更不再整体回退 Maven：

```json
[
  {
    "name": "nop-precompile",
    "trigger": "before-compile",
    "inputs": ["precompile/*.xgen"],
    "outputs": ["src/main/resources/_vfs/**"],
    "exec": { "type": "java", "mainClass": "io.nop.codegen.task.CodeGenTask",
              "arguments": [".", "precompile"], "classpathScope": "test" }
  }
]
```

- 分层可选：根级文件对全 reactor 生效，模块级同名任务覆盖（非 exec 字段整体替换、exec 逐字段合并）
- `classpathScope`：`compile|runtime|test`（默认 test），语义对齐 exec-maven-plugin，由 ib 自建 classpath
- 执行体：`java`（项目 classpath 上的 mainClass）或 `xscript`（runner mainClass + 脚本）
- 增量：inputs/outputs 指纹未变 → 跳过（`tasks:[{name,kind:skipped|executed|failed}]` 显式区分）；指纹落 `target/nop-ib/tasks/`（`mvn clean` 自动清）
- 失败显式回退 Maven；配置错误 exit 3
- 平台参考声明：`nop-wf/nop-wf-meta/nop-ib.tasks.json`

## 缓存与状态（全在项目内，服务无状态）

全部落在各项目自己的 `.nop-ib/` 目录：`model.json`（构建事实）、`units/`（类图/ABI 索引）、`test-cache.json`（默认开启的模块/选择集级绿结果缓存，`--no-cache`/`--force` 可绕过）。服务进程崩溃/重启零影响——重建连接重发请求即可（幂等）。engine 缓存空闲 30 分钟（`nop.ib.engineIdleTtlMillis`）自动回收，重建冷装载无损。

## 配置

| 属性 | 作用 | 默认 |
|---|---|---|
| `NOP_IB_PORT`（env） | 服务端口 | 8188 |
| `nop.ib.maven`（-D） | 回退/透传用 Maven 可执行文件路径 | mvnw > PATH 全局 mvn |
| `nop.ib.serviceWorkerBudget` | 全局 job 并发上限 | max(2, cores/2) |
| `nop.ib.workerBudget` | 单 job 测试 worker 上限 | 4×cores |
| `nop.ib.engineIdleTtlMillis` | engine 空闲回收阈值 | 1800000（30 分钟） |
| `nop.ib.taskTimeoutMillis` | codegen 任务看门狗 | 300000（5 分钟） |

## 何时仍然用 mvn

**只在这些场景**：`deploy` / 发布镜像 / CI 流水线（`install`/`package`/`clean`/`dependency:*` 可经 `ib mvn` 白名单走服务排队）；代码生成链中无法声明为任务的部分（ib 显式回退并给原因）。日常开发（改代码→编译→跑测试）**不碰 mvn**。

## 免打包调试启动（ib-run-dev）

不生成应用 jar：Spring 直接用模块 classes 输出 + 依赖 classpath（由 `ib classpath` 生成 Java argfile 规避 Windows 命令行长度限制），Quarkus 复用既有 fast-jar（augmentation 是唯一允许的预打包，启动前做只读基线预检）。

```bash
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo io.nop.demo.spring.SpringDemoMain \
    --debug-port 5005 --port 8080        # Spring；runtime classpath + JDWP 调试端口
~/nop-ib/bin/ib-run-dev nop-demo/nop-quarkus-demo io.nop.demo.quarkus.QuarkusDemoMain \
    --framework quarkus --port 8080      # Quarkus 基线预检后 java -jar
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo --status
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo --restart
~/nop-ib/bin/ib-run-dev nop-demo/nop-spring-demo --stop
```

PID、日志、argfile、端口记录落在 `<repo>/_tmp/nop-ib/dev/<module>/`。`ib classpath --module <app> --scope runtime --format argfile --out <path>` 也可单独调用（只读，不占构建作业）。Windows 下由 argfile 规避命令行长度限制；launcher 始终用干净 cwd，避免 VFS 重复资源。

## 重建分发

```bash
cd <nop-entropy 源码>/nop-tools/nop-ib && ./bin/package-ib.sh   # 重新打包到 ~/nop-ib
```

改了 nop-ib 本身之后必须重打包并重启服务（服务进程加载的是打包时的 jar）。
