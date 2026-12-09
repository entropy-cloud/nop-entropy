# 2609 ib-run 客户端去 python 化 + 超时单源化 + 队列背压可观测

> Plan Status: completed
> Last Reviewed: 2026-12-08
> Source: `ai-dev/analysis/2026-12/2026-12-08-nop-ib-100x-improvement-analysis.md`（V4/W4、W2、W5，经两轮独立审查达成共识）
> Related: `docs-for-ai/02-core-guides/incremental-build.md`（owner doc）

## Purpose

把 nop-ib 的"客户端↔服务协议面"收口到：客户端只依赖 sh + JDK 21（无 python3/curl），超时常量单源化并经 `/v1/health` 下发，队列满时显式 429 + 队列深度可观测，行为等价性有自动化 pin 证明。

## Current Baseline

- `bin/ib-run` 由 `nop-tools/nop-ib/bin/package-ib.sh` 打包生成，现实现为 bash + python3 + curl 三重依赖：2s 轮询（非长轮询）、python heredoc 组装 JSON、mktemp 文件中转大响应（E2BIG 规避）、显式 UTF-8 decode（修复 cp1252，commit `79216ab853`）。
- 服务端已有长轮询：`ServeHttp.java:50 DEFAULT_WAIT_MS`（60s）、`ServiceCore.java:557 await(60_000L)`、`:573 waitForChange`。
- 超时双端硬编码：服务端 stall 30min（`ServiceCore.java:57`，`nop.ib.jobStallTimeoutMillis`）vs 客户端 `IB_RUN_TIMEOUT` 默认 1800s。其余超时分散各处且多数为静态/构造期读取：maven 委托 `MavenFallback.java:65`（`nop.ib.maven.timeout`）、gate `MavenFallback.java:103-104`（`nop.ib.mavenGateTimeoutMillis`，默认值动态 = 委托超时 + 60s）、fork `JUnitForkExecutor.java:37`（可被项目 `nop-ib.config.json` `test.forkTimeoutSeconds` 覆盖）、task `TaskRunner.java:34`、refresh `ModelRefresher.java:83`、maven batch `SurefireBridge.java:148`（`nop.ib.maven.batchTimeout`）。
- pin 测试现状约束：`TestBinScripts.java:59-60` 以 `Assumptions.assumeFalse(win)` 在 Windows 整组跳过；`:65-72` 仅抽取 heredoc 无 nop-ib.jar，且 pom shade 在 `package` 阶段晚于 `test`——即"测试阶段直接跑打包产物"不可行，新 pin 必须走 classpath 注入/纯 Java 子进程路径。
- 429 捕获有两处：`ServeHttp.java:289`（同步）与 `:344`（异步），均捕获 `IllegalStateException`（`ServiceCore.java:300` 抛出）。
- 队列满路径已半成品：`ProjectQueue.java:25` MAX_QUEUE=32、`:52-55` 满即 false；`ServiceCore.java:296-302` 映射 IllegalStateException；`ServeHttp.java:289-291/:344-346` 已映射 HTTP 429——缺 queueDepth 字段与客户端区分展示；现 ib-run 对 429/500/网络失败同走 exit 3，无区分（package-ib.sh 打包源 `bin/ib-run` 中 `%{http_code}` 分支）。
- 分发已含 shaded `target/nop-ib.jar`（package-ib.sh:24-32，pom.xml:84 已有 Main-Class manifest）。
- 行为 pin 已存在：`nop-tools/nop-ib/src/test/.../TestBinScripts.java` 用 heredoc 提取 bin 脚本对真服务跑断言（`--json` stdout 契约、args 保真、exit 透传）。
- `ib-run-dev` 的 python 摘要段（package-ib.sh 内）不在本计划范围。

## Goals

- `bin/ib-run` 重写为 sh 薄包装 + jar 内置 Java 客户端（`io.nop.ib.ibrun.Main`），分发面零 python3/curl 依赖；现有使用面功能全部保留（--dir/--quiet/--json、git-root 推断、health 预检 + start hint exit 75、`wait` reconnect 子命令、长轮询进度、E2BIG 中转、IB_PORT/IB_RUN_TIMEOUT、退出码透传）。
- 超时常量收敛到单一 Timeouts 类，`GET /v1/health` 返回 `timeouts` 对象；Java 客户端从 health 读取，旧服务（无该字段）回退内置默认。
- 队列满时 429 body 携带 `queueDepth`（及 limit），Java 客户端对 429 单独分支展示并给出 clientRequestId/退避提示。
- 新客户端与旧 ib-run 的行为等价性由改造后的 pin 测试证明（--json stdout 契约、空格/引号 args 保真、exit 透传、75、429、Windows UTF-8 中文日志）。

## Non-Goals

- 不改服务端队列/lane/并发模型（W1 持久化、W6 lint、W7 故障床均为后续 plan）。
- 不做 `ib-run-dev` 的 python 段迁移（单独 follow-up）。
- 不做变更检测加速（V1）、pom stat 预过滤（V2）、并行编译（V3）。
- 不改 `/v1/run`/`/v1/job` 既有 JSON 契约的已有字段语义（只新增字段）。

## Scope

### In Scope

- 新增 `io.nop.ib.ibrun` 包（Java HTTP 客户端 Main + JSON 组装/解析）。
- 新增 Timeouts 单源类并把各超时消费点改读它；`ServiceCore.health()` 序列化 timeouts。
- `ServiceCore.submit` 429 路径携带 queueDepth；`ServeHttp` body 与 `/v1/help` 登记。
- `package-ib.sh`：重写打包生成的 `bin/ib-run`（sh 薄包装 `exec java -cp "$DIST/nop-ib.jar" io.nop.ib.ibrun.Main "$@"` + java 缺失报错）。
- `TestBinScripts.java` 改造/新增 pin；owner doc 同步（`docs-for-ai/02-core-guides/incremental-build.md`、README 生成模板）。

### Out Of Scope

- `ib-run-dev`；服务端并发模型；`nop-ib` 之外的模块。

## Execution Plan

### Phase 1 - W2 超时单源化（服务端）

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/`（新增 `runtime/IbTimeouts.java` 或等价位置；改 `ServiceCore`/`MavenFallback`/`JUnitForkExecutor`/`TestConfig`/`TaskRunner`/`ModelRefresher`/`SurefireBridge` 的常量读取点）

- Item Types: `Feature`（超时行为不变，仅收敛单源 + 新增 health 字段）

- [x] 新建单一 Timeouts 类：聚合 stall、maven 委托、gate、fork、task、refresh、maven.batch 七个超时的 sysprop 读取（保持现有 sysprop 名与默认值逐字不变），各消费点改读该类。**读取语义为动态方法调用（如 `fromSystem()` 风格，每次读 sysprop，不做 static final 缓存）**，以支持同 JVM 内 sysprop 覆盖测试；gate 默认值保留相对计算 `mavenGateTimeoutMillis(Duration delegationTimeout) = delegation + 60s`，不固化为常量
- [x] `ServiceCore.health()` 响应新增 `timeouts` 对象序列化该类；fork 下发的是全局默认值，字段旁注明"项目 nop-ib.config.json 可覆盖"
- [x] 单元测试：Timeouts 各字段默认值与 sysprop 覆盖（含非法值回退）逐字段断言；health JSON 含 timeouts 对象（`TestIbTimeouts` 5/5 绿）

Exit Criteria:

- [x] 八个超时消费点（7 类 + JUnitWorkerPool 第 8 处 fork 读取）的 sysprop 名与默认值与改动前逐字一致（grep 验证：`nop.ib.jobStallTimeoutMillis`/`maven.timeout`/`mavenGateTimeoutMillis`/`forkTimeoutSeconds`/`taskTimeoutMillis`/`refreshMavenTimeoutMinutes`/`maven.batchTimeout` 仅存于 `IbTimeouts.java`）
- [x] `GET /v1/health` 返回含 `timeouts` 对象（7 字段），旧字段无变化（`healthPublishesTimeoutsObject` 断言）
- [x] **无静默跳过**：Timeouts 类无空方法体/placeholder；sysprop 非法值显式回退默认
- [x] Phase 1 新增测试全部通过（验证走 Maven 回滚通道 + 本地 mvn 3.9.4：nop-ib 模块测试经 ib 快路径触发既有归属缺陷恒回退且超时，见 Non-Blocking Follow-ups；`TestIbTimeouts` 5/5 绿）
- [x] No owner-doc update required（超时行为不变；文档同步统一在 Phase 4）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - W5 队列满显式背压（服务端）

Status: completed
Targets: `ServiceCore.java`（submit 路径）、`ServeHttp.java`（429 body + /v1/help）

- Item Types: `Feature`

- [x] `ServiceCore.submit` 队列满分支携带 `queueDepth` 与 `queueLimit`（取自 `ProjectQueue.pending()` 现成计数）；以类型化异常 `QueueFullException extends IllegalStateException` 承载字段，不靠字符串消息
- [x] `ServeHttp` 两处 429 分支（同步/异步）同步序列化 `queueDepth`/`queueLimit` 入 body；`/v1/help` capacity 段登记该字段与推荐客户端行为（退避后携带同一 clientRequestId 重试）
- [x] 单元测试：模拟 MAX_QUEUE 满提交 → 429 + 字段断言（扩展 `deleteQueuedJobReturns200AndQueueOverflowReturns429`，顺带修复该测试文件的 Windows 路径裸拼 JSON 缺陷）

Exit Criteria:

- [x] 队列满时 429 body 含 `queueDepth`/`queueLimit`（两处捕获分支均覆盖）；非满路径行为无变化
- [x] `/v1/help` 已登记新字段
- [x] Phase 2 新增测试全部通过（`TestServeHttp` 9/9 绿；验证通道同 Phase 1）
- [x] No owner-doc update required（文档同步统一在 Phase 4）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - V4/W4 Java 客户端 + ib-run 重写

Status: completed
Targets: 新增 `nop-tools/nop-ib/src/main/java/io/nop/ib/ibrun/`；`nop-tools/nop-ib/bin/package-ib.sh`（ib-run 段重写）

- Item Types: `Feature`

- [x] 新增 `io.nop.ib.ibrun.Main`：迁移现 ib-run 全部客户端逻辑——--dir 解析与 git-root 推断、health 预检（不可达提示 start.sh + exit 75）、异步提交 + 长轮询（`waitMs=10000` 链式等待替代 2s 轮询）、排队/运行 10s 进度节流 stderr 输出、`--json` stdout 恒为终态快照正文（库日志经 `System.setOut(stderr)` + `FileDescriptor.out` 隔离）、`wait` reconnect 子命令、超时 hint、退出码透传（0/1/2/3/6/75）。**偏差（已裁定）**：E2BIG mktemp 中转不再需要——Java 进程内无 env/argv 响应交接边界，响应常驻内存，原缺陷面随 shell 管道一起消失
- [x] 429 单独分支：打印 error + queueDepth/queueLimit + 退避/clientRequestId 提示（exit 3）；与用法错误区分展示
- [x] 从 Phase 1 health `timeouts` 读客户端 deadline（缺字段回退 30min 内置默认）；`IB_RUN_TIMEOUT` 仍可覆盖
- [x] package-ib.sh：`bin/ib-run` 改为 sh 薄包装（`IB_PORT`/`IB_RUN_TIMEOUT` 透传 + `CP="${IB_CP:-$DIST/nop-ib.jar}"` 注入 + `command -v java` 预检报"需要 JDK 21+"exit 3 + `exec java -cp "$CP" io.nop.ib.ibrun.Main "$@"`）；另加 `NOP_IB_SKIP_BUILD=1` 打包跳过 mvnw 构建步（wrapper 下载不可用场景，jar 可先用本地 Maven 构建）
- [x] 单元测试见 Phase 4 pin 集（`TestIbRunClient` 6/6 绿）

Exit Criteria:

- [x] 打包产物 `bin/ib-run` 中无 python3/curl 调用（grep 验证：仅注释行含字样）；`bin/ib-run-dev` 不在本 Phase 验证范围
- [x] **端到端验证**：重新打包的分发 `_tmp/nop-ib-dist-2609/bin/ib-run` 对真实服务（8188）跑 `status --json`：stdout 终态快照 + exit 0 + stderr 进度/摘要完整路径跑通（2026-12-09 实测）
- [x] **接线验证**：Java 客户端确实经 HTTP 调用 `/v1/run`→`/v1/job`（`TestIbRunClient` 对真 `ServeHttp` fixture 断言 + stub 服务覆盖 429/timeouts 回退分支，非 mock-only）
- [x] **无静默跳过**：客户端所有迁移功能点无 no-op stub（逐条对照 Goals 功能清单；E2BIG 中转按上述偏差裁定，非静默）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 4 - 等价性 pin + 文档同步

Status: completed
Targets: `nop-tools/nop-ib/src/test/.../TestIbRunClient.java`（新增，替代 TestBinScripts Windows 跳过模式）、`docs-for-ai/02-core-guides/incremental-build.md`、`ai-dev/analysis/2026-12/2026-12-08-nop-ib-100x-improvement-analysis.md`（状态收敛）

- Item Types: `Proof` + `Fix`（owner doc 与 live baseline 对齐；Fix 含发现的既有 Windows 测试缺陷）

- [x] pin 测试解决现状的 Windows 跳过问题：`TestIbRunClient` 纯 Java 子进程直跑 `io.nop.ib.ibrun.Main`（Windows/Unix 均执行，无 `assumeFalse`）；bash 薄包装经 `IB_CP` 注入在 bash 可用时跑真 sh（本机 Git Bash 实跑）
- [x] 断言集：--json stdout 契约（含 stdout 纯净性——库日志不得污染）、args 保真（空格/中文）、exit 透传、服务不可达 75 + start hint、`wait` reconnect 超时 hint（子进程以 `IB_RUN_TIMEOUT` 限界防挂死）
- [x] 新增 pin：429 场景字段展示（stub 服务）；health timeouts 读取（旧服务无字段回退 30min）；UTF-8 显式解码覆盖全部响应读取点（`ofString` 默认 UTF-8 + bytes 显式 UTF-8，对应 cp1252 历史缺陷 `79216ab853`；中文 arg 全链路 pin 于 argsSurviveClientToServerRoundTrip）
- [x] owner doc 同步：`docs-for-ai/02-core-guides/incremental-build.md` ib-run 描述改为"sh 薄包装 + shaded jar 内置 Java 客户端，长轮询，无 python3/curl 依赖，429 背压可观测"；README 模板 Phase 3 已同步（AGENTS.md Commands 节未描述实现依赖，无漂移，不改）
- [x] analysis 文档 Conclusion 更新：V4/W4、W2、W5 标记 landed，Status 改 resolved
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出 0（见收口记录）

Exit Criteria:

- [x] 全部 pin 测试通过（`TestIbRunClient` 6/6、`TestIbTimeouts` 5/5、`TestServeHttp` 9/9、`TestServeHttpAsync` 3/3；验证通道：Maven 回滚 + 本地 Maven 3.9.4，见 Follow-ups 的 ib 模块归属缺陷），失败项不存在被跳过/禁用的情况
- [x] 两处使用面文档（incremental-build.md、README 模板）描述与实现一致
- [x] `check-doc-links.mjs --strict` 退出 0
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects 已修复（本计划内无已知 live defect，W5 的 429 不可区分属体验缺口非缺陷，已按 Feature 落地）
- [x] 行为/契约结果已达成：客户端零 python3/curl、health timeouts 下发、429 可观测
- [x] 必要 focused verification 已完成：Phase 1/2/4 测试集全绿（TestIbRunClient 6/6、TestIbTimeouts 5/5、TestServeHttp 9/9、TestServeHttpAsync 3/3，surefire skipped=0）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift（模块归属 live defect 诚实登记 successor，未修复未偷渡）
- [x] 受影响 owner docs 已同步（incremental-build.md + README 模板）
- [x] 独立子 agent closure-audit 已完成并记录证据（见 Closure 段）
- [x] **Anti-Hollow Check**：closure audit 已验证 (a) Java 客户端在运行时被 bin/ib-run 真实调用（`exec java -cp "$CP" io.nop.ib.ibrun.Main` + pin 实跑），(b) 无空方法体/静默跳过
- [x] 构建验证：因 nop-ib 模块归属 live defect（Follow-up 已登记），ib 快路径对本模块不可用——以 **Maven 回滚通道 + 重新打包分发 `_tmp/nop-ib-dist-2609/bin/ib-run` 对真实服务（8188）E2E 实跑绿** 作为替代证据（2026-12-09 `status --json` stdout 终态快照 + exit 0）；服务重启待归属缺陷修复后由 successor plan 补做
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2609-ib-client-java-timeouts-backpressure.md --strict` 退出 0（收口勾选后复跑确认）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --path nop-tools/nop-ib --severity high` 退出 0（69 文件，0 high/critical；收口审计修正了原 gate 中 `--module nop-ib` 的错误命令字面）

## Deferred But Adjudicated

### ib-run-dev python 摘要段迁移

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: `ib-run-dev` 是调试启动器，不在日常 `check`/`test` 主使用面上；其 python 段功能独立，不影响本计划"客户端协议面"收口
- Successor Required: `no`

### V1 变更加速 / V2 pom stat 预过滤 / W1 状态持久化 / W6 spawn lint / W7 故障床

- Classification: `optimization candidate`
- Why Not Blocking Closure: 均为 analysis 文档中已裁定的后续独立项，与"客户端协议面"无文件集交集
- Successor Required: `no`（successor 由 analysis 文档路线图承载，届时另行编号立项）

## Non-Blocking Follow-ups

- `/v1/help` 与 README 中 429 退避策略的进一步文档化（字段契约本身 in-scope 已落地）
- **[既有 live defect，2609 验证期发现，已修复测试面]** nop-ib 模块归属缺陷：`test --class nop-ib:...` 对 `nop-tools/nop-ib/src/test/java/io/nop/ib/util/TestFastHashXxh64Vectors.java` 误报 "source change outside reactor modules"（model.json 中 `basedir: nop-tools/nop-ib` 事实齐全），导致该模块任何测试经 ib 快路径恒回退 Maven 并超时（jobs 3/5/12/13/17/18）。疑与 Windows 路径分隔符匹配有关（owner doc "Windows 下统一使用 / 分隔符"裁定未覆盖该查找点）。**需独立 successor plan 定位修复**（Scope: `CompileCommand`/`ScopePlanner` 的 moduleFor 查找）。
- **[既有 live defect，已随 Phase 2 修复]** Windows 路径裸拼进 JSON body（`\` 为非法转义）使 `TestServeHttp` 5 例/`TestServeHttpAsync` 3 例在 Windows 自 JsonIn→JsonTool 迁移（`e6dea613c9`）后恒红；修复为测试 fixture 路径统一 `/` 转义（`jsonDirOf`/`jrepo`）。

## Closure

Status Note: 四 Phase 全部落地，独立 closure audit（fresh session）2026-12-09 通过，Plan Status → completed。
Completed: 2026-12-09

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit subagent（fresh session，2026-12-09）
- 逐条 Exit Criteria PASS（Phase 1–4 全部，含 live 抽查 file:line）：IbTimeouts 7 方法动态读取 + toMap、8 消费点收敛（ServiceCore:58,179 / MavenFallback:65,103 / TestConfig:57 / JUnitWorkerPool:683 / JUnitForkExecutor:36 / ModelRefresher:82 / TaskRunner:33 / SurefireBridge:148），sysprop 名 grep 仅存 IbTimeouts；QueueFullException + ServiceCore:300-302 + ServeHttp:291-294/:351-354 两处 429 body + /v1/help:214-216；ibrun/Main.java（waitMs=10000 长轮询、429 分支、health timeouts 回退、setOut/FileDescriptor.out 隔离、wait 子命令、exit 透传）；bin/ib-run = exec java …ibrun.Main，无 python3/curl
- 测试证据（surefire，skipped=0）：TestIbRunClient 6/6（2026-12-09 13:44）、TestIbTimeouts 5/5、TestServeHttp 9/9、TestServeHttpAsync 3/3
- Anti-Hollow：bin/ib-run→ibrun.Main 接线经脚本 + pin 双证；`scan-hollow-implementations.mjs --path nop-tools/nop-ib --severity high` 退出 0（69 文件 0 high）
- `check-doc-links.mjs --strict` 退出 0；`check-plan-checklist.mjs --strict` 勾选后退出 0
- Deferred 诚实性：TestFastHashXxh64Vectors 模块归属缺陷已登记 successor，未偷渡；其余 deferred 与本文件集无交集
- audit Minor 三项已顺手修正：12-09 log "废除"措辞、gate hollow 命令字面（--module→--path）、analysis V4 行 mktemp 残句

Follow-up:

- nop-ib 模块归属缺陷（TestFastHashXxh64Vectors 误报 outside reactor，ScopePlanner/CompileCommand moduleFor 查找）→ 独立 successor plan；修复后补服务重启 + ib 快路径对 nop-ib 模块的回归验证
- `/v1/help` 与 README 的 429 退避策略进一步文档化
