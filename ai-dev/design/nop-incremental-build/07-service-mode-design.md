# nop-ib 服务化模式（无状态常驻构建服务）设计

**范围**：`nop-tools/nop-ib`
**状态**：active（规范性文档，只描述当前有效设计；变更历史见 git 与时效性文档）
**上游**：[05-nop-ib-engine-design.md](05-nop-ib-engine-design.md)（引擎形态与正确性门）、[06-junit-worker-reuse-and-generalization-design.md](06-junit-worker-reuse-and-generalization-design.md)（worker 复用与执行模型）

> 本档细化 05 的 `serve` 形态：从"单项目 stdio JSONL"扩展为"多项目无状态常驻服务"——任何程序发送项目地址 + 指令即可获得编译/测试结果。不改变 05 的正确性门与回退矩阵。

## 一、设计结论

| 编号 | 决策 | 理由 |
|---|---|---|
| IB-S1 | 服务进程是**无状态调度器**：全部构建状态（model.json / 单元索引 / 测试缓存 / last-check）留在各项目 `.nop-ib/` 目录；进程内存只持有 job registry、engine cache 与队列锁 | 崩溃重启零恢复成本——状态在磁盘，重启后同一请求重放即得相同结论（幂等）；"无状态"指服务不持有跨请求必须持久化的构建事实 |
| IB-S2 | 传输 = JDK 内置 HTTP server（loopback only）+ 既有 stdio JSONL 模式保留；协议复用 CLI 的 JSON 契约（同一 `NopIbMain.run` 入口） | 零新增依赖（nop-ib 不引入 web 框架）；任何语言的调用方（AI agent、编辑器插件、CI 脚本）用 curl 即可；stdio 模式覆盖嵌入场景 |
| IB-S3 | **同项目串行**：以 repo root 规范路径为键，每个项目同一时刻至多一个构建任务在执行，其余请求排队（FIFO、有界） | 同一 worktree 并发写 `target/` 必然互相踩踏（05 IB-D9 的进程内对应面）；调用方无需自行加锁 |
| IB-S4 | **双层并行预算**：① 全局 job 并发闸 = 信号量 permits `max(2, cores/2)`，跨项目共享；② 服务执行每个 job 时把该 job 的 worker 预算压为 `max(1, permits / 活跃 job 数)`（通过 `ServiceCore.execute → CliRunner → TestCommand.test` 显式参数传递，CLI 路径传 0，行为不受影响） | 只有 job 数封顶封不住机器负载——单 job 内部还叠着测试 worker / 编译线程；两层合起来才保证"机器上同时活跃的 worker 总数 ≤ cores/2"；单项目运行时（活跃=1）仍可用满其原预算 |
| IB-S5 | 异步 job 模型：`run` 请求默认同步等待（简单调用方）；`wait=false` 时立即返回 job id，`GET /v1/job/{id}` 轮询结果；job 记录只存内存（结果本体可由客户端持 job id 取一次） | 多数调用方要的是阻塞语义（等价于跑 mvn）；长任务不占连接；job registry 丢失 = 调用方重发请求，磁盘状态保证幂等 |
| IB-S6 | 多项目 engine cache：`canonicalPath → IbEngine`，模型/索引已落盘故 cache 仅省重复装载；cache 有界（LRU，默认 8），**驱逐只作用于非 running root**（运行中 job 持强引用）；驱逐后重建无损 | engine 本身无独占资源；驱逐即冷装载，正确性不受影响；禁止驱逐运行中 root 避免同项目双 engine 实例的不一致写路径 |

## 二、核心契约

### 2.1 HTTP API（loopback）

```
POST /v1/run          {"projectDir": "...", "cmd": "status|plan|explain|compile|test|check|model|clean|mvn|classpath", "args": [...], "wait": true|false}
GET  /v1/job/{id}     → {"id", "state": queued|running|done|failed|cancelled, "exit", "payload", "queuedAt", "startedAt", "finishedAt"}
GET  /v1/jobs         → 最近终态/活跃 job 摘要（支持 limit/state/projectDir 过滤）
GET  /v1/telemetry    → {projectDir=P, limit=N} 该项目持久执行遥测：最近 N 条运行记录 + 效率汇总（见 §2.1.2）
GET  /v1/queue        → 每项目运行中/排队中的 job 计数（可观测）
GET  /v1/health       → {"version", "cores", "workerBudget", "activeJobs", "pendingTotal", "engines", "resources", "lanes"}
DELETE /v1/job/{id}   → 取消排队中或运行中的 job（RUNNING 走协作式树终止，见 §2.1.1）
```

### 2.1.1 异步 Job API 扩展（2026-11-21, plan 2588）

§2.1 为基线契约。**异步 Job API——长轮询 / 幂等 submit / 进度 / 任务日志 / 运行中取消——的完整契约与并发语义以 `09-async-job-api-design.md` §二/§三 为准**，此处仅摘要：

- `POST /v1/run` 可选 `clientRequestId`（幂等键绑 repoRoot）：超时重试命中既有 job 时返回 `replayed:true`，不重复排队；
- `GET /v1/job/{id}?waitMs=N&logTail=N`：`waitMs` 缺省 60000ms、clamp `[0,300000]`；未终态等满后返回 HTTP 200 中间态 `{id,state,phase,queueAhead,elapsedMs,progress?,logPath,waitedMs}`（非错误）；`waitMs=0` 纯快照；`logTail` 附任务日志尾部（≤500 行，尾部按块读取）；
- 任务日志：`{repoRoot}/.nop-ib/jobs/{id}.log`（stdout/stderr 双流带标记 tee），job prune（终态 10 分钟）同步删文件；
- 运行中取消：DELETE 对 RUNNING job 树终止其登记的全部子进程（含 surefire 孙进程）+ 中断 job 线程，置 `cancelled`（exit=-1）；终态 job 返回 409 `already-terminal`（`cannot-cancel-running` 返回码废止）；
- 长轮询独立 4 线程小池 + 有界拒绝：超界立即返回纯快照（waitedMs=0），读端点不被饿死。

- 回复 payload 与 CLI `--json` 输出同构（同一 RunLog 契约）：CLI stdout 是 NDJSON 序列且字符串可含换行——服务端按 JSON 序列解析（单文档 → 对象，多文档 → 数组），`[nop-ib]` 进度行过滤，stderr 诊断单独放 `stderr` 字段（不混入 payload）；解析失败回退原始字符串并如实标注；payload 超 8MB 截断并附 `truncated:true`（2026-11-21：8MB 上限同时前移到 `/v1/run` 读取侧——`readNBytes(limit+1)` 限读，超限直接 413，防无界 `readAllBytes` OOM）；
- HTTP 状态码只表达传输层结果（队列满 = 429）；构建成败看 `exit` 字段（退出码全集以 `docs-for-ai/02-core-guides/incremental-build.md` 退出码行为准）。

### 2.1.2 执行遥测（effectiveness telemetry）

**问题**：`/v1/jobs` 是内存态、重启即丢，且只覆盖服务提交；直接 `java -jar nop-ib.jar` 的 CLI 运行完全没有记录。要回答「ib 是否真的有效」需要跨重启、跨 direct-CLI/service 的**持久**执行账本。

**落盘**：`{repoRoot}/.nop-ib/telemetry/jobs-NNNN.jsonl`，每次运行追加一行 JSON（JSONL）。分段滚动 `NNNN`（最低号=当前）：单段达 `nop.ib.telemetry.segmentBytes`（默认 2MB）即切下一段；窗口保留最多 `nop.ib.telemetry.maxSegments`（默认 8）段或 `maxAgeMillis`（默认 30 天），超出按最旧优先删除。磁盘占用有界，读取只读新段。

**一条记录字段**（一次运行一行；service 记录在 CLI 记录基础上叠加 job 上下文）：

| 字段 | 含义 | 诊断用途 |
|---|---|---|
| `projectDir` / `cmd` / `args` | 哪个项目、哪条命令 | 定位是哪个项目、哪种任务 |
| `startedAt` / `durationMs` / `queueWaitMs` / `totalMs` | 何时开始、执行多久、排队多久、总耗时 | 判断耗时与排队是否浪费 |
| `exitCode` / `ok` / `state` / `cancelled` | 是否失败、是否取消 | 失败率 / 取消率 |
| `outcome` | `fast-path` \| `maven-delegation` \| `fallback` | **核心**：ib 是否自己完成；`fallback`=整轮丢快路径 |
| `fallbackReason` | 回退原因（model-stale / L2/L3 / codegen 等） | 回退归因 |
| `modulesFast` / `modulesDelegated` / `modulesNoWork` / `modulesTotal` / `failedModules` | 模块级分类计数 | 快路径覆盖率 |
| `jobId` / `coalesced` / `workers` | 服务侧：job 身份、是否合并、worker 预算 | 盘点并行/合并利用 |
| `logPath` | 人类可读运行日志 | 深入诊断 |

**outcome 判定**（`ExecImpact`）：`fallback` ⟸ 整轮 plan 级回退或 `mvn` 直通；否则有任一模块走 Maven（compile 的 `mavenRebuilt`、test 的 `maven-*` kind）→ `maven-delegation`；否则 → `fast-path`。

**读取**：`GET /v1/telemetry?projectDir=P&limit=N` 返回 `{records:[最新 N 条], summary:{total, byOutcome, byCmd, failures, fallbacks, avgDurationMs, maxDurationMs, segments, currentSegment}}`。CLI 直接运行同样写入该账本（`source=cli`），服务运行写 `source=service`（单条，含 job 上下文；服务线程内 CLI 侧写入被抑制）。

### 2.2 项目身份与排队语义

**lane 键 = canonical repo root**，推导规则（缺一不可，任何别名不得产生第二条 lane）：

1. 优先 `mvnw + .mvn` 标记目录（nop-entropy worktree 形态）；
2. 无标记时沿**连续 pom 链**爬到 reactor 聚合顶（父目录还有 pom.xml 即同 reactor）——从 `<root>/moduleA` 提交与从 `<root>` 提交是同一项目；
3. 服务入口对该结果做 `toRealPath()`——symlink 别名（`~/sources/x` vs 真实挂载路径）解析为同一 lane；引擎内部的 model 过期判定同样做 real-path 归一比较（别名不再制造永久 Maven fallback）。

违反即后果：同 worktree 双 lane = 并发写同一 `target/` 互相踩踏——这正是服务 per-project lane 要消灭的践踏面。

排队语义原文：

```
on run(projectDir, cmd, args):
  root := discoverRepoRoot(projectDir)          // 失败 → 400
  slot := queueFor(root)                        // 每 root 一个 FIFO 队列 + 单执行闸门
  if slot.depth >= MAX_QUEUE(32) → 429（排队满，显式拒绝，不静默丢弃）
  job := slot.enqueue(job)
  执行时：acquire 全局 worker 信号量 → NopIbMain.run(cmd, args on root) → 释放
```

- 排队中的 job 可取消（QUEUED wake）；运行中取消见 §2.1.1（plan 2588 起协作式树终止，原 `cannot-cancel-running` 返回码废止）；
- 排队中（未启动）的同项目同参请求合并到既有 QUEUED job（响应标 `coalesced:true`），详见 `10-multi-agent-coordination-design.md`；运行中（RUNNING）的 job **绝不合并**（输入已快照，新提交独立排队，源码未变时命中测试缓存）。

### 2.3 并行预算

- 全局信号量 permits = `max(2, cores/2)`，系统属性 `nop.ib.serviceWorkerBudget` 覆盖；
- 服务执行 job 时把单 job 的 worker 预算压为 `max(1, permits / 活跃 job 数)`（**入场时压缩**：已运行 job 保持其入场份额直到结束，瞬态超出以一个 job 的初始份额为界），经 `ServiceCore.execute → CliRunner → TestCommand.test` 显式参数传递，CLI（非服务）路径传 0；
- 编译执行沿用引擎内既有的"模块间有界并行"；服务层不重复实现模块级调度；
- `wait=true` 请求与异步 job 走同一提交路径，阻塞等待卸载至独立等待池（`RUN_WAIT_THREADS=32`），读端点（`/v1/health`、`/v1/queue`、`/v1/jobs`）与取消端点永不被长任务饿死。

## 三、约束与边界

1. **无文件锁**：并发完全由 ib 进程内控制——service per-project lane 是唯一闸门；跨进程（人类裸 mvn、双实例换端口）不设防，与人类并发 mvn 的现状风险同级。冷路径 Maven 定位：`nop.ib.maven` > mvnw > PATH。
2. **正确性门不变**：fallback / partial / wideImpact / cached 标记全部原样透传给调用方；服务不吞并、不改写任何结果语义。
3. **不做**：远程（非 loopback）服务、多机分布式构建、跨项目共享的全局内容寻址缓存（每项目 `.nop-ib/test-cache.json` 默认开启，`--no-cache`/`--force` 可绕过）、鉴权体系（loopback 即边界）。
4. **资源**：HTTP 线程池固定小尺寸（IO 等待为主）；服务进程 `-Xmx` 由启动方决定，引擎不自行设堆。

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| gRPC / Netty / Spring 等框架 | nop-ib 依赖面必须保持极小；JDK HttpServer 覆盖 loopback JSON 场景且零依赖 |
| 每请求 fork 一个 nop-ib CLI 进程 | 失去常驻意义：模型/索引装载与 JVM 预热反复付费；stdio serve 已覆盖该形态 |
| 每项目独立常驻进程 | N 个项目 = N 份 JVM 骨架 + 无法做全局机器预算；单进程多引擎才是"按机器情况并行"的持有方 |
| 全局并发执行（不按项目串行） | 同项目并发写 target/ 互相破坏；排队成本远低于踩踏修复成本 |
| RUNNING 任务结果去重 | 运行中任务输入已快照，合并会让新提交拿到过时结果；仅允许 QUEUED 未启动任务同参合并（见 10 号设计） |
| job 结果持久化到磁盘 | 无状态原则的反面；客户端持 id 取一次即可，崩溃后重发请求幂等 |

## 五、与已有设计的关系

- **05 引擎设计**：本档不触碰其命令面、JSON 契约、退出码与正确性门；`serve` 的 stdio 模式继续由 05 §九 定义，无跨进程文件锁约束与 05 IB-D9 一致。
- **06 worker 复用**：worker pool 的预算键仍按项目隔离；服务层信号量在 pool 之外做跨项目总封顶。
