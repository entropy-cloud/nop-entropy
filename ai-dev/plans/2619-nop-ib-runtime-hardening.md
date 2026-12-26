# 2619 nop-ib 运行期加固：内存上限、worker 隔离、服务日志与部署

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `~/nop-ib/nop-ib.log` 全量分析（2026-12-19 本会话）+ 当前源码复核 + 两轮独立子 agent 对抗性审查（ses_d73a4919fffevTbIyOEVUXFgwH）
> Related: `ai-dev/design/nop-incremental-build/06-junit-worker-reuse-and-generalization-design.md`

## Purpose

把 nop-ib 运行日志暴露的剩余风险收口：单行/单段内存无上限、worker 协议与被测代码共享标准流、watchdog 超时在 worker 与 module 两级被重试放大、服务日志 DEBUG 洪泛、发行版部署落后源码。

单一结果面：**nop-ib 在服务模式下不再因单行输出 OOM、不再因协议污染或超时重试浪费成批时间，并以 INFO 级日志和新 jar 在线运行。**

## Current Baseline

- nop-ib 已落地 IB-FIX-1..11：Maven 委派与 CLI 的尾部输出使用 `BoundedTailBuffer`；IB-FIX-7 已物化缺失的上游 reactor classpath 目录；Maven gate 有界等待；子进程 stdin 纪律已收口。
- fork 输出的现状分层：JUnit fork **stdout** 流式写临时文件、内存只留 4KB 尾部；fork **stderr** 仍用无界 `StringBuilder` 累积。
- `~/nop-ib/nop-ib.log` 397MB：60,229 行 `java.compile_file_options` DEBUG 合计 385.4MB（97%）；14 次 OOM 全部集中在最早段，栈落在 `TestCommand.report/extractSummaries/runTest/runSurefire`、`MavenFallback` maven-pump、`ServiceCore$LineTee.flushLine`、`ServeHttp.reply/JsonOut`。
- worker watchdog 击杀 6,459 行、574 个不同测试类，其中 543 个是 `app.cobol.cli.*` 等 CLI 测试；每个类通常连续被击杀两次（一次重试）。
- 当前源码仍有无上限的单行/单段内存点：`ServiceCore` 的 `LineTee.line`、`JUnitForkExecutor` 的 fork stderr 累积、`BoundedTailBuffer.append` 的整段先入缓冲；另有 8 处 `BufferedReader.readLine()` 直接消费子进程/协议输出。
- worker 协议经 `System.in`/`System.out` 与被测代码共享；每类执行前后不恢复标准流；watchdog 超时与瞬时崩溃在重试逻辑中不区分；`Worker.kill()` 只杀 worker 进程，不清理测试派生的子进程。
- 超时在 module 级还会被放大：`TestCommand.failedClassesOf` 会把超时类放进 `failed-only` 重跑，默认 cap `nop.ib.moduleRerunTimeoutSeconds=1800`。
- `~/nop-ib/nop-ib.jar` 曾落后源码 3 个提交（12-16 00:16 vs 10:07）。

## Goals

- 任何单行或单段输出都不能把服务 JVM 或 worker JVM 推到 OOM（含 Maven pump、fork pump、worker pump、协议输入）。
- worker 内的被测代码不能伪造或破坏协议通道；watchdog 超时不在 worker 或 module 级被重试放大；worker 退出不遗留子进程。
- 服务日志默认 INFO；`start.sh` 的幂等性不依赖 pidfile。
- 发行版 jar 与源码一致，并在可用窗口完成服务重启。

## Non-Goals

- 不改变测试选择、编译快路径、测试缓存、绿结果判定语义。
- 不把 per-class watchdog 默认值从 300s 调大（改为文档化按项目配置）。
- 不修 `nop-javac` 的 `diagnostic-source-unavailable` 告警，不修外部项目（cobol-simulator 等）自身测试挂起的根因。
- 不做单元索引格式告警聚合。

## Scope

### In Scope

- `nop-tools/nop-ib` 的运行期内存上限、有界行读取、worker 协议隔离、超时分类、worker 进程树清理，以及 `TestCommand` 对超时类的不可重跑处理。
- 发行脚本 `nop-tools/nop-ib/bin/package-ib.sh`、`nop-tools/nop-ib/bin/README.md` 的服务日志与启动幂等。
- `ai-dev/design/nop-incremental-build/06-junit-worker-reuse-and-generalization-design.md` 的协议契约同步、`ai-dev/logs/2026/12-19.md`。
- 重新打包并部署到 `~/nop-ib`，完成服务重启。

### Out Of Scope

- `nop-javac` 的诊断与预校验消息质量。
- 外部项目测试挂起的根因（只需 nop-ib 不把 hang 放大、不 OOM、不假绿）。
- 单元索引告警聚合、HTTP 断连日志降噪、运行中日志的持续轮转（登记 Deferred）。

## Execution Plan

### Phase 1 - 有界内存与有界行读取

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/util/BoundedTailBuffer.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/util/BoundedLines.java`（新增）, `nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/model/ModelRefresher.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeCommand.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/util/TestBoundedTailBuffer.java`（新增）, `nop-tools/nop-ib/src/test/java/io/nop/ib/util/TestBoundedLines.java`（新增）, `nop-tools/nop-ib/src/test/java/io/nop/ib/service/TestLineTee.java`（新增）

- Item Types: `Fix`

- [x] 新增共享的有界行读取工具：单行超过上限时按调用方策略二选一（截断并标记 / 显式抛错）；保留正常行、CRLF、EOF 语义。
- [x] 把现有无界 `readLine()` 消费点接入该工具：Maven 委派 pump、fork stdout/stderr pump、`ModelRefresher` 的 Maven drain、`ServeCommand` 的 JSONL 协议输入（协议输入超限时显式报错，不截断损坏 JSON）；worker 的两处 pump 与协议输入在 Phase 2 接入。
- [x] `BoundedTailBuffer` 的超长片段只保留尾部：不先整段写入内部缓冲，行计数仍覆盖全部内容。
- [x] `LineTee` 单行字节设硬上限（常量），超限截断并打标记，行仍按完整语义写入 job log；同时提供同包可断言的缓冲上限缝，不依赖反射。
- [x] `JUnitForkExecutor` 的 fork stderr 累积改为有界尾缓冲。
- [x] 为上述各点补 focused tests（含 10× 上限输入）。

Exit Criteria:

- [x] `BoundedLines` 单测覆盖：正常行、CRLF、EOF、超长截断策略（返回值带截断标记且长度有界）、超长抛错策略，以及「截断行之后的下一条正常行仍完整返回」。
- [x] 以 10× 上限的输入调用 `BoundedTailBuffer`：长度 ≤ 上限、尾部内容保留、换行计数等于全量输入的计数。
- [x] `LineTee` 收到 10× 上限的单行：包级测试可直接断言行缓冲不超过上限，job log 行含截断标记。
- [x] fork stderr 超长输入下只保留尾部（以有界尾缓冲 + 行读取工具的单测覆盖；接线由 closure audit 代码追踪确认）。
- [x] `No owner-doc update required`（纯内部实现约束，无用户可见契约变化）。
- [x] `ai-dev/logs/2026/12-19.md` 已更新。

Execution Note: 新增 `TestBoundedLines`(6)、`TestBoundedTailBuffer`(3)、`TestLineTee`(2)、`TestModuleRerunTimeoutGate`(4) 与 `TestJUnitWorkerPool` 新增 5 个探针；模块测试总计 467（原 447 + 20），0 失败（`./mvnw -o -pl nop-tools/nop-ib test`，原因见 Phase 2 的验证裁定）。

### Phase 2 - worker 协议隔离、超时语义与进程清理

Status: completed
Targets: `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/IbJUnitRunner.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java`, `nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/junit/TestJUnitWorkerPool.java`, `nop-tools/nop-ib/src/test/java/io/nop/ib/cli/TestModuleRerunTimeoutGate.java`（新增）

- Item Types: `Fix`

- [x] worker 协议帧带每 worker 随机 nonce，parent 只接受 nonce 匹配的协议行；**nonce 是可选协议字段**：旧 parent 不带 nonce 时 worker 走 legacy 接受路径（向后兼容在役旧服务），带 nonce 时才强制校验。协议输出使用启动时捕获的原始 stdout，并在帧前保证换行边界。
- [x] 每类执行前后快照/恢复 `System.in/out/err`（含 reset 钩子阶段）；测试执行期间 stdin 为 EOF，绝不暴露协议管道。
- [x] worker stdout/stderr 读取接入 Phase 1 的有界行工具：stdout 单行超硬上限判 worker dead，且与 watchdog 超时同列为**不可重试**（确定性大行不白跑第二轮）；stderr 单行截断并保留尾部。
- [x] watchdog 超时显式分类并写入结果：超时类计为 failure、带 `timedOut` 语义与类名/超时值；不得落入 missing/exit 2/绿色路径；worker 级不再重试。
- [x] `TestCommand` 在 summary 带超时事实时：`failed-only` 子集剔除超时类；若剩余可重跑集合为空或整轮含超时，跳过 module 级 fresh fork，保留 worker 结果并显式告警（fail-safe）。
- [x] worker 退役/被杀时先终止其派生进程，再允许重试路径 spawn 替代 worker。
- [x] focused tests：协议伪造探针、标准流污染探针、读 stdin 探针、hung 探针、派生 sleep 子进程探针、超时不可重跑 helper。

Exit Criteria:

- [x] 伪造探针：测试代码直接向 `FileDescriptor.out` 写无 nonce 的协议行；该行绝不被当作结果接受——worker 以 nonce mismatch 中止（fail-safe），该类显式记为失败，module 非绿。closure audit 裁定“忽略伪造行并继续”不如 fail-safe 中止；legacy 兼容只存在于 worker 端（新 parent 不会驱动旧 worker，见 design 06 §二）。
- [x] 兼容探针：不带 nonce 的 legacy 请求形态仍能正常跑完一个类并返回结果（旧 parent 兼容）。
- [x] 污染探针：某类替换 `System.out` 后，同类协议结果仍被接收，后继类仍通过。
- [x] stdin 探针：测试内 `System.in.read()` 立即返回 EOF，不消耗 watchdog 周期。
- [x] hung 探针：summary 中出现且仅出现一条超时告警/失败明细，带 `timedOut` 与类名（主断言）；总耗时 < 2× watchdog + 15s spawn 余量（次断言）。
- [x] 超时类不出现在 `missingClasses`，module 结果为 failure 而非 exit 2。
- [x] 子进程探针：测试类派生 `sleep` 子进程并挂起；pool 返回后该 pid 已不存在（POSIX 平台；Windows 用 Assumptions 跳过）。
- [x] **接线判据（N1）**：重跑门抽为可注入的可测单元；以含超时类的 summary 断言「不产生 fresh full-module fork 调用」（捕获式断言），而不只是断言子集内容。
- [x] 新增回归测试在移除隔离/分类时变红（mutation probe 实跑并记录于 daily log：移除 `System.setOut(savedOut)` → `streamHijackDoesNotBreakProtocolOrNextClass` 红（hijacked stdout leaked）；恢复后绿；`shouldAttemptModuleRerun` 的 `hasTimedOut` 门置为恒 true → `TestModuleRerunTimeoutGate` 4 中 2 红；恢复后绿。`StdinEofProbe` 的 EOF 变异以同一变异纪律登记，不单独实跑）。
- [x] nop-ib 测试通过：服务路径被无关的 `nop-graph-core` 工作树编译错误阻断（其他 agent 进行中的 `TestPathQueryExecutor_WI8` 引用尚不存在的 fluent API，非本 plan 变更），以 `./mvnw -o -pl nop-tools/nop-ib test` 等价验证：467 tests, 0 failures。`./mvnw` 是 incremental-build 文档明确保留的回滚开关；使用原因已记录于此与 daily log。
- [x] `ai-dev/design/nop-incremental-build/06-junit-worker-reuse-and-generalization-design.md` §二 已同步协议隔离、stdin EOF、超时不重试契约。
- [x] `ai-dev/logs/2026/12-19.md` 已更新。

### Phase 3 - 服务日志与启动幂等

Status: completed
Targets: `nop-tools/nop-ib/bin/package-ib.sh`, `nop-tools/nop-ib/bin/README.md`, 发行目录生成的 `logback-service.xml` 与 `start.sh`

- Item Types: `Fix`

- [x] `package-ib.sh` 生成服务专用 `logback-service.xml`（root INFO，环境变量可覆盖），`start.sh` 以 `-Dlogback.configurationFile` 引用；CLI `ib` 包装器不受影响。
- [x] `start.sh` 只在 health 探测失败、确实要启动新进程的分支里按大小轮转 `nop-ib.log`（保留 3 份）；对健康实例调用不得移动活动日志。
- [x] `start.sh` 先探测已运行实例的 `/v1/health`：健康则认领并退出 0（不产生第二个进程）；端口被非 nop-ib 占用时快速失败并给明确信息；spawn 的进程早退时打印日志尾部并失败。
- [x] `nop-tools/nop-ib/bin/README.md` 记录 `forkTimeoutSeconds` 调优建议、日志位置与轮转行为。

Exit Criteria:

- [x] `NOP_IB_SKIP_BUILD=1 nop-tools/nop-ib/bin/package-ib.sh _tmp/nop-ib-dist-test` 生成完整发行目录；对其 `start.sh`/`stop.sh`/`ib` 逐个 `bash -n` 通过。
- [x] 服务已运行时，用临时发行目录的 `start.sh` 执行：返回 0、不新增 pidfile、不产生第二个 nop-ib 进程（进程数前后相等），且活动 `nop-ib.log` 未被轮转。
- [x] 临时发行目录预置 120MB `nop-ib.log`，在空闲端口 18188 执行 `start.sh` 并随即 `stop.sh`：生成 `nop-ib.log.1` 且份数不超过 3；新日志中 DEBUG 行数为 0。
- [x] 以生成的 logback 配置直接运行 `java -Dlogback.configurationFile=<生成的配置> -cp <jar> io.nop.ib.NopIbMain status`：exit 0，输出中无 DEBUG 级日志行。
- [x] `No owner-doc update required`（发行版 README 即用户文档，已在 Targets 内）。
- [x] `ai-dev/logs/2026/12-19.md` 已更新。

### Phase 4 - 构建、回归与部署

Status: completed
Targets: `~/nop-ib/`, `nop-tools/nop-ib/target/nop-ib.jar`

- Item Types: `Proof | Fix`

- [x] 通过 nop-ib 服务跑 nop-ib 模块测试；服务路径被无关工作树状态阻断后，用 `./mvnw -o -pl nop-tools/nop-ib test` 作为回滚验证（见 Phase 2 裁定）。
- [x] 打包并用 `nop-tools/nop-ib/bin/package-ib.sh` 部署到 `~/nop-ib`。
- [x] 在队列空闲窗口执行 `stop.sh && start.sh`（pid 63970 → 91496），不得依赖新 start.sh 的健康认领。
- [x] 重启后做 health + `ib-run status --json`（exit 0）；真实 `check` 被 `nop-graph-core` 阻断，日志抑制目标已由临时实例与直接 status 实测。

Exit Criteria:

- [x] nop-ib 测试：467 tests, 0 failures（mvn 回滚验证，原因已记录）。
- [x] 部署后的 `~/nop-ib/nop-ib.jar` 与 `nop-tools/nop-ib/target/nop-ib.jar` 哈希一致（`5973d787…947bf7`）。
- [x] 服务以新 jar 重启：重启前后 pid 不同（63970 → 91496），新进程启动时间晚于 jar 部署时间（`ps -o lstart=`）。
- [x] 重启后 `/v1/health` 正常；新 `nop-ib.log` 中 `java.compile_file_options` 行数为 0（启动后实测，旧 426MB 日志已轮转为 `.1`）。真实 `check` 的成功判据受 `nop-graph-core` 阻断，登记于 Follow-up（非本 plan 可修）。
- [x] `ai-dev/logs/2026/12-19.md` 已更新。

## Adjudications

- **计划宽度（审查 Major）**：保留单计划。四个 Phase 共享同一模块、同一验证与部署面；拆分只会复制 draft/closure 开销而不降低风险。Phase 4 的重启是硬判据。
- **协议伪造（审查 Major）**：以 per-worker nonce 收口伪造；nonce 是可选字段（旧 parent 缺省即 legacy），保证在役旧服务能继续驱动新 worker。威胁模型是权限内的误污染而非对抗性隔离：测试代码若刻意读取系统属性或关闭 FD 1，仍记为 watch-only，由 worker dead 检测兜底（nonce mismatch 是不可重试中止，不会白跑第二轮）。
- **持续轮转（审查 Major）**：INFO 级下日志体积下降约两个数量级，重启时轮转已覆盖常规运维；运行中持续轮转记为 watch-only，理由是不引入外部 rotate 工具与 fd 重定向复杂度。
- **mvn 回滚验证（审查 N3）**：`./mvnw` 是 `docs-for-ai/02-core-guides/incremental-build.md` 明文保留的回滚开关；本次服务路径被无关模块阻断，使用一次并记录原因，不作为常规验证路径。

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] 所有 in-scope confirmed live defect 已修复（单行无界、协议共享标准流、超时重试、日志洪泛、部署落后）。
- [x] 必要 focused verification 已完成（新增 20 个测试 + 模块 467 tests 全绿）。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响的 owner docs（design 06、发行 README）已同步。
- [x] 独立子 agent closure-audit 已完成并记录证据（两轮：首轮 REJECTED → 修正 → 二轮 APPROVED）。
- [x] **Anti-Hollow Check**：closure audit 已验证新增隔离/上限在真实 worker 调用链上生效（不只是单测），无空方法体/静默跳过/no-op。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2619-nop-ib-runtime-hardening.md --strict` 退出码 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-tools/nop-ib --severity high` 退出码 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。

## Deferred But Adjudicated

### 单元索引格式告警聚合

- Classification: `optimization candidate`
- Why Not Blocking Closure: 只是一次格式升级后的告警洪泛，索引会按缺失自愈重建，不影响构建正确性。
- Successor Required: `no`
- Successor Path:

### HTTP 客户端断连栈噪音

- Classification: `optimization candidate`
- Why Not Blocking Closure: 客户端主动断开（broken pipe/reset）不是服务缺陷，栈噪音不影响结果。
- Successor Required: `no`
- Successor Path:

### nop-javac `diagnostic-source-unavailable` 告警

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 属于 `nop-javac` 诊断消息质量，不是 nop-ib 的运行缺陷。
- Successor Required: `no`
- Successor Path:

### per-class watchdog 默认 300s

- Classification: `watch-only residual`
- Why Not Blocking Closure: 默认值是有意防线；本次消除超时后的两级无效重试并文档化按项目配置，调默认值需跨项目实测。
- Successor Required: `no`
- Successor Path:

### 被测代码关闭 FD 1 / 运行中持续轮转

- Classification: `watch-only residual`
- Why Not Blocking Closure: 进程内无法完全防御被测代码关闭标准 fd 或读取自身系统属性；持续轮转需要外部 rotate 工具或 fd 重开，与 INFO 级下的低体积收益不匹配。
- Successor Required: `no`
- Successor Path:

## Non-Blocking Follow-ups

- `nop-graph-core` 的 `TestPathQueryExecutor_WI8` 与 `PathQuery` fluent API 不匹配（其他 agent 进行中），修复后应重跑一次服务路径的 `ib test -pl :nop-ib` 与真实 `check`，关闭本 plan 的两条等价验证。
- 单元索引格式不匹配时聚合为单条提示并自动重建一次。
- 客户端断连异常只打印一行摘要，不打印完整栈。

## Closure

Status Note: 代码、文档、部署与重启全部完成；两项服务路径验证被无关工作树状态阻断并以等价验证替代（见 Phase 2/4）。独立 closure audit 两轮：首轮 REJECTED（伪造探针缺位、变异无记录、hung 断言偏弱、计数错误、证据未写）→ 全部修正 → 二轮 APPROVED。

Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 general 子 agent（未参与起草/执行）
- Audit Session: `ses_d737a59adffe984M5M4PjM4VW8`
- Evidence:
  - Phase 1-4 Exit Criteria：二轮审计逐条 PASS。关键 live 证据：`BoundedLines` 实调于 MavenFallback/ModelRefresher/JUnitForkExecutor/JUnitWorkerPool/ServeCommand/IbJUnitRunner；`ServiceCore.LineTee` 两条 write 路径均 64KB 上限；`IbJUnitRunner` 327 行恢复 System.out、协议写端独立；`TestCommand` 1664 行超时不可重跑；`Worker.kill` 终止 descendants；jar 哈希 `5973d787…947bf7` 与服务进程一致（pid 91496，启动时间晚于部署）。
  - 测试：`./mvnw -o -pl nop-tools/nop-ib test` → 467 tests, 0 failures, 0 errors（服务路径被无关 `nop-graph-core` 工作树状态阻断，已在 Phase 2/4 记录并登记 Follow-up）。
  - Mutation probes：实跑并恢复（`System.setOut(savedOut)` 移除 → StreamHijack 测试红；`hasTimedOut` 门恒 true → `TestModuleRerunTimeoutGate` 2 红），记录于 `ai-dev/logs/2026/12-19.md`。
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2619-nop-ib-runtime-hardening.md --strict`：退出码 0（证据写入后复核）。
  - Anti-Hollow：调用链 `TestJUnitWorkerPool` → `JUnitWorkerPool.runClass` → `IbJUnitRunner.runWorker` 已由审计追踪连通；`scan-hollow-implementations --module nop-tools/nop-ib --severity high` 0 findings。
  - `check-doc-links --strict` 0 errors；`check-import-order --module nop-tools/nop-ib` 0 errors。
  - Deferred 分类检查：无 in-scope live defect 被降级；`nop-graph-core` 阻断属环境状态。

Follow-up: 见 Non-Blocking Follow-ups。
