# 2682 WI20 — nop-db-migration 可观测性与审计

> Plan Status: completed
> Last Reviewed: 2026-12-27
> Source: `ai-dev/backlog/nop-db-migration-v2-roadmap.md`（WI20 行 :51、出口 :354、依赖矩阵 :102、平台复用表 :366-382）；`ai-dev/design/nop-db-migration/01-architecture-baseline.md`（§`IMigrationReporter` :102、模块边界 :296-345）；`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md`（§九 可观测性 :402-412、§八 入口契约、§十一 安全 :431-438）
> Related: `ai-dev/plans/2681-wi19-model-driven-loop.md`（前序收口，模块基线 1551/0）

## Purpose

执行 roadmap WI20（可观测性与审计）：交付事件 SPI、指标名契约、日志字段契约与危险操作审计，使 roadmap 出口成立——**每次迁移可定位 version/changeId/state/duration；禁止敏感值进入日志；指标名有文档**。本计划是纯可观测性面：不改变任何执行语义、账本写入序、锁或事务行为。

## Current Baseline

> 2026-12-27 在 HEAD 复验；行号以当日工作区为准。

- **引擎日志现状**：`MigrationEngine.java` 共 5954 行，`LOG` 定义于 `MigrationEngine.java:215`（`LoggerFactory`，SLF4J），27 个 `LOG.` 调用点。存在两套消息前缀混用：`nop.db-migration.*`（如 `:1359` baseline-written、`:2206` recovery-decision、`:3418/:3434` guard-result、`:3582` repair）与 `nop.db.migration.*`（`:415/:421/:494` 锁面、`:4907` rollback-selection——该点已是新前缀）。形态统一为 `前缀: key=value` 文本，无 MDC、无 SLF4J marker（模块内 grep 无命中）。
- **字段携带不全**：迁移级状态迁移日志缺字段。例：`recovery-finalized-succeeded`（`MigrationEngine.java:2420`）只带 `version/attempt`，无 `state/durationMs`；`fake-applied`（`:1951`）带 `version/attempt/type` 无 duration；`guard-result`（`:3418`）带 `version/changeId/changeType` 无 duration。`state` 与 `durationMs` 目前只落账本（`store.finishApply(version, attempt, state, executionTime, …)`，`MigrationEngine.java:2403-2405`），不进日志。
- **事件 SPI 不存在**：模块 main 源码 grep `Listener/listener` 零命中；无 `MigrationEvent`、无注册点。设计文档已预留契约位：`01-architecture-baseline.md:102` 定义 `IMigrationReporter`（结构化事件与指标；默认 SLF4J；不改变执行结果）；`04-…operations.md:404` 列出事件清单（command started/finished、migration started/succeeded/failed/dirty、change started/succeeded/failed/compensated、rollback、repair、baseline、fake），`:412` 要求审计事件可唯一定位到版本与变更。
- **平台无通用 EventBus**：`class EventBus / interface EventBus / IEventListener` 在 `nop-kernel/nop-commons`、`nop-core`、`nop-core-framework`、`nop-api-core` main 源码 grep 零命中（2026-12-27）。平台没有可复用的通用事件总线设施。
- **指标设施存在**：`io.nop.commons.metrics.GlobalMeterRegistry`（`nop-kernel/nop-commons/src/main/java/io/nop/commons/metrics/GlobalMeterRegistry.java:25` `instance()`，micrometer `MeterRegistry`，缺省 `SimpleMeterRegistry`，`:34` 支持宿主注册替换）。命名先例：`nop-wf/nop-wf-scheduler/src/main/java/io/nop/wf/scheduler/WfTaskScanner.java:163-180`，gauge 名「`nop.wf.scheduler.due-scan-scanned`」沿「前缀.对象.指标」纪律。本模块当前只用了时钟面 `io.nop.api.core.time.CoreMetrics`（`MigrationHistoryManager.java:259`、`MigrationLedgerStore.java:1409`），零 micrometer 调用。设计指标名清单已在 `04-…operations.md:406-410`（`nop.db.migration.command` counter、`nop.db.migration.migration` timer、`nop.db.migration.change` timer、`nop.db.migration.dirty` gauge、`nop.db.migration.unsafe-sql` counter）。
- **危险操作现状**：`allowDestructive` 生效点 `MigrationEngine.java:3990`（回滚执行）与 `:5333`（dry-run 预览）；`ROLLBACK_IMPOSSIBLE` 是 WARN 问题码（`MigrationProblemCode.java:59`），由 `MigrationValidator.java:304` 产生。当前审计记录形态 = 账本行（change 行 `run_kind=ROLLBACK`、`COMPENSATED`/`COMPENSATION_FAILED`）+ 零散 LOG（`:3582` repair 带 `destructive`、`:4907` rollback-selection）；无统一危险操作审计事件面。sql 逃生舱「每次使用计数并审计」在设计 `04:434` 有要求，当前无对应事件。
- **账本面（WI11 已交付）**：history 行含 `version/state/attempt/applyAttempt/type/installedOn/installedBy/executionTime/errorCode/...`（`entity/_gen/_NopDbMigrationHistory.java:25-82`）；事件与账本的关系裁定见 D4：账本是存储面，事件是推送面。
- **CLI 面（WI9/WI13/WI14 已交付）**：`AbstractDbMigrationCommand.java:74-82` 已有 `--json` 载体（`jsonOutput/jsonCommand/jsonMode`），`:266` `printJsonFailure`；10 个子命令形状见 `04:339-350`。JSON 文档不含 before-image 内容、连接串、凭据（`04:375`）。
- **CLI 模块路径（F7 更正）**：上述 CLI 类位于 `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/AbstractDbMigrationCommand.java`。
- **敏感值现状**：before-image「只写账本、不进日志」（`04:435`；内容列永不进入日志/错误/指标，`01:177`、`02:174`）是既有设计约束；但模块内没有防回归的自动化门禁，敏感值禁入目前只靠 code review。
- **模块基线（WI19 收口）**：nop-db-migration 全模块测试 1551/0/0（`ai-dev/logs/2026/12-27.md:7`）。

## 平台复用表引用

按 roadmap Rules（`:421`）逐行声明复用：

| 复用表行 | 本计划如何复用 |
|---|---|
| 指标与时钟：`GlobalMeterRegistry`、`CoreMetrics` | 指标统一经 `GlobalMeterRegistry.instance()` 注册（micrometer）；耗时用平台时钟面（沿用模块既有 `CoreMetrics` 用法），禁止 `System.currentTimeMillis()` |
| 错误码：`NopException` + `ErrorCode`（`DbMigrationErrors`） | listener 触发点附近的失败、事件面自身错误全部类型化；禁止 bare `RuntimeException` 与静默跳过 |
| SQL 执行 / 事务 / 方言 / DDL / EQL / 锁 / 解析 / ORM 元数据 / diff | 不触碰：本计划零 SQL、零锁、零渲染改动 |

禁止的做法照抄复用表：❌ `System.currentTimeMillis()`；❌ 另建指标设施；❌ 静默跳过。

## Goals

- 引擎在 command / migration / change 三层状态迁移点与全部危险操作点发布类型化事件；注册的 listener 能在运行时收到（接线验证，非仅类型存在）。
- listener 异常被类型化吞噬并留下审计记录，绝不影响迁移执行结果。
- 每次迁移的状态迁移日志可定位 `version / changeId / state / durationMs`（+ `querySpace`、`errorCode`）；日志消息前缀统一为 `nop.db.migration.*`。
- 敏感值禁入有自动化门禁：before-image 内容、绑定参数值、SQL 文本、连接串、凭据不出现在日志与事件负载。
- 五个设计指标（`04:406-410`）经 `GlobalMeterRegistry` 实装，指标名契约文档化并与其一致。
- 危险操作（drop 系逆操作、`allowDestructive`、`ROLLBACK_IMPOSSIBLE`、repair、fake、sql 逃生舱）审计事件可唯一定位 version 与 changeId。

## Non-Goals

- 不改变执行语义：状态机、锁、事务、账本写入序、恢复决策表、退出码全部不动（WI20 依赖矩阵 `:102` Protected Area = 否）。
- 不新增审计专用表/存储：审计的持久面就是既有账本（D4）。
- 不做日志聚合/采集端（部署方职责）、不做指标导出后端配置（`GlobalMeterRegistry` 缺省 `SimpleMeterRegistry` 已可用）。
- 不改 CLI 输出形状与 `--json` 文档（WI13/WI14/WI19 已收口；事件面经编程 API/日志暴露，不新增 CLI 开关）。
- 不实现可观测性 owner doc 的全面重写（`docs-for-ai` owner doc 归 WI21）；本计划只同步 `ai-dev/design/nop-db-migration/04` 的指标名/日志字段清单（如发生扩展）。
- 不引入 MDC 基础设施（平台无先例；裁定见 D3）。

## Scope

### In Scope

- 事件 SPI：listener 接口 + 事件载荷字段 + 默认 SLF4J 实现 + 引擎发布点（Phase 1-2）。
- 日志字段契约与敏感值禁入门禁（Phase 3）。
- 指标实装 + 指标名文档同步（Phase 4）。
- 危险操作审计事件与测试证据（Phase 2/4）。

### Out Of Scope

- 平台级 EventBus 建设、MDC、metrics 后端集成、审计归档/保留策略（L11）、审批流（L10）。

## Decisions

> 计划只裁定 what 与验收；接口签名/实现属 design 与源码。以下 Decision 均给建议 + 备选，lead 可在 draft review 时推翻。
> **裁定状态（2026-12-27，lead draft review）**：D1 采纳、D2 维持实装、D3 采纳（MDC 归 Deferred）、D4 采纳、D5 采纳；D5 下 WI13 条按裁定④修订为「design 04 事件清单为唯一口径」。

### D1 事件 SPI 形态：模块内轻量 listener 接口，不复用 EventBus

- **核实结果**：平台不存在通用 EventBus（见 Current Baseline）。roadmap 复用表也没有事件行。
- **裁定（建议）**：在 nop-db-migration 模块内（`io.nop.db.migration.api`）定义轻量 listener 接口（形态对齐设计 `04:404` 的事件清单），语义承载 `command/migration/change` 三层的 `from→to` 状态迁移、`version`、`changeId`、`changeType`、`durationMs`、`timestamp`、`querySpace`、`errorCode`。引擎经 `MigrationContext`（或引擎级注册面，随 D5 边界细化）接收 listener；缺省实现写 SLF4J（`01:102` 的 `IMigrationReporter` 语义落地）。CLI/启动入口零改动。
- **已裁定补充（lead 2026-12-27）**：同步发布采纳（顺序保证、无投递丢失语义、零队列设施；进程内同步调用开销可忽略，拒绝异步队列）。契约写明：(a) listener 异常绝不影响迁移结果（类型化吞+记录）；(b) 引擎对 listener 的调用时序——**每次 state 迁移恰一次**（事件不重放、不合并；Phase 2 接线测试以序列断言验证时序）。
- **备选（拒绝理由）**：(a) 复用平台 EventBus——不存在，新建平台级设施超出 WI20 边界（Protected：跨模块公共 API 需 plan-first，且无其他消费方）；(b) 事件落账本新表——违反 Non-Goal，账本 schema 归 G-1 不扩面。
- **线程/异常契约（硬约束）**：事件发布在引擎调用线程内同步执行（引入异步队列属执行语义变化，不做）；listener 抛出的任何 `Throwable` 必须被发布点类型化捕获，记一条降级审计记录（含 listener 标识与异常摘要，不含业务数据值），迁移执行照常继续——这是 guide Minimum Rules #24 的显式例外：吞噬是**契约化**的，且必须可观测（每 Phase 2 的测试断言：抛异常的 listener 不改变 migrate 结果、异常被记录、事件流不中断）。

### D2 指标名契约：复用 `GlobalMeterRegistry` 实装，名字以 design 04 §九为唯一清单

- **核实结果**：平台有可调用面 `GlobalMeterRegistry.instance()`（micrometer），且有命名先例（`WfTaskScanner.java:163-180`，`nop.<module>.<对象>.<指标>` 纪律）。
- **裁定（建议）**：**指标实装归本次交付**（不是 Deferred——可调用面存在，且 roadmap 复用表明令复用 `GlobalMeterRegistry`、禁止 `System.currentTimeMillis()`）。五个指标的**名字与标签以 `04:406-410` 为唯一事实源**：`nop.db.migration.command`(counter, 标签 `command/state/querySpace`)、`nop.db.migration.migration`(timer, `type/state`)、`nop.db.migration.change`(timer, `changeType/state`)、`nop.db.migration.dirty`(gauge)、`nop.db.migration.unsafe-sql`(counter)。实现中发现名字/标签漂移或清单缺口时：**停下报 lead，回写 design 04 由 lead 完成**（裁定④口径），执行者不自行改 04、不自行发明名字——「指标名有文档」由 design 04 §九 owner 地位保证。
- **已裁定（lead 2026-12-27）：维持实装**。实装以 design 04 §九清单为唯一命名 SSOT：**不改名、不新增**；实装名与 04 §九逐字漂移 = 红（Phase 4 的逐名一致性核对是硬 Exit Criteria）。文档-only 交付会触发 anti-hollow 反对意见，不做。
- **备选（拒绝理由）**：只写文档不实装——复用表已点名 `GlobalMeterRegistry`，实装成本低于一个 timer 的注册量，Deferred 无理由；自建 registry/静态计数器——违反复用表。

### D3 日志字段契约：结构化消息字段（非 MDC），统一前缀，敏感值禁入自动化门禁

- **字段清单（硬出口）**：每次迁移级状态迁移日志必须携带 `querySpace`、`version`、`changeId`（迁移级无 change 语义时写 `changeId=-`）、`state`（to-状态）、`durationMs`、`errorCode`（无错写 `errorCode=-`）；change 级另带 `changeType`。与设计 `04:411` 的字段清单一致。
- **载体裁定（建议）**：沿用平台既有 SLF4J 文本 `前缀: key=value` 形态（`MigrationEngine.java` 全部 27 个调用点先例），**不引入 MDC**——平台 nop-core/nop-commons 无 MDC 使用先例（grep 零命中），引入它是平台级改动，超出 WI20。消息前缀统一收敛为 `nop.db.migration.`（现混用 `nop.db-migration.*` 的事件点随之改名——这是纯日志文本，无消费方契约）。
- **已裁定（lead 2026-12-27）**：前缀统一是 D3 正确范围（顺带收口，非 scope 扩张）。选 `nop.db.migration.` 的理由：与 Maven 模块名 `nop-db-migration` 的模块语义、design 04 §九指标名前缀（`nop.db.migration.*`）及既有锁面日志前缀（`MigrationEngine.java:415/:494`）一致，收敛后模块日志面单一前缀。MDC 归 Deferred（见 Deferred But Adjudicated，Successor = 平台日志面统一改造时）。
- **前缀改名与既有测试的关系（F1 裁定）**：既有测试对旧前缀 `nop.db-migration.` 的字面量断言（见 Phase 3 Targets 点名的 6 处）随改名机械同步，**不算放宽断言强度**——只改匹配的前缀字符串，断言的语义（该日志行存在且携带字段）不变。
- **敏感值禁入机制（硬出口）**：日志与事件负载只允许出现 id、枚举 token、计数、时间、错误码与表/列**名**（标识符，非数据）。禁止：before-image 内容（`01:177` 既有约束）、eql/`sql` 绑定参数值与语句文本、`-- params:` 值、连接串、凭据、错误消息中携带的用户数据。**自动化门禁**：新增源码扫描测试——(a) 断言事件载荷模型没有任何携带语句文本/参数值的字段；(b) 用哨兵值 fixture（迁移内含哨兵字符串参数与哨兵数据值）跑 migrate，捕获测试日志输出，断言哨兵值不出现在任何日志行。该测试进模块常规测试集，防回归。
- **备选（拒绝理由）**：MDC/结构化 JSON logger——平台无先例、需改平台日志面；只在 code review 层面执行敏感值禁入——guide 反模式（无自动化验证的契约必然漂移）。

### D4 危险操作审计：既有账本（存储面）+ 事件流（推送面）双面，不建新载体

- **裁定（建议）**：危险操作（drop 系/dropColumn 等破坏性逆操作、`allowDestructive` 生效的回滚、`ROLLBACK_IMPOSSIBLE` 判定、repair 五子动作、fake 双变体、baseline、sql 逃生舱每次使用）发布审计事件（D1 的 listener 面，default 实现落 SLF4J，事件可唯一定位 `version`+`changeId`，`04:412`）；持久面就是 WI11 已交付的账本行（`run_kind=ROLLBACK`、`COMPENSATED`/`COMPENSATION_FAILED`、fake/`MARKED_RAN` 标记、marker 表）。事件不落库、不重复存储。
- **备选（拒绝理由）**：专用审计日志文件/表——新存储面、新保留策略问题（L11 已暂缓归档），且账本已承载全部持久审计语义；只靠账本（无事件流）——运维无法在不查库的情况下定位一次危险操作，违背本 WI 出口「可定位」。

### D5 与前序 WI 的边界（不改变执行语义）

- **WI9（入口）**：listener 注册面挂在引擎/context 装配处；启动 bean 与 CLI 零改动、零新 CLI 选项。缺省（无 listener 注册）= default SLF4J 实现生效，日志面更完整但行为输出面不变。
- **WI11（账本）**：账本是事实存储面，本计划不读不改账本 schema；事件载荷字段取自引擎内存中的迁移状态，不回查账本。
- **WI13（validate/info）**：诊断输出形状不变；validate/info 是否发 command 级事件由实现按 `04:404` 清单执行（只读命令也发 started/finished 事件，不改其返回值）。
- **裁定④修订（lead 2026-12-27）**：validate/info 只读命令是否发 command 级事件——**以 design 04 事件清单为唯一口径**：清单里有就实现，没有就不发明、不扩清单。若实现中发现清单缺口，停下报 lead（修订 design 04 是 lead 面，不在执行者权限内）。
- **WI14（plan/dry-run/JSON）**：`--json` 文档 schema 不动；dry-run 的事件不得暗示发生了写入（事件 `state` 用 dry-run 的只读镜像状态，测试断言 dry-run 事件流零 `SUCCEEDED` 落账本语义混淆——事件只是观测，不写账本）。
- **执行语义红线（Closure Gate）**：既有 1551 测试（H2 全路径）零放宽（机械改名除外，见 D3 前缀改名条款；新增测试可加，其余断言不得放宽）；migrate/rollback 结果与退出码不变。

## Execution Plan

### Phase 1 - Decision 收敛与事件 SPI 契约

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/api/`、`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md`、`ai-dev/logs/2026/12-27.md`

- Item Types: `Decision | Feature`

- [x] lead 对 D1-D5 完成裁定（draft review）；任何推翻项回写本 plan Decision 段
- [x] 按 `04:404` 事件清单核对并冻结事件类型集合（command started/finished、migration started/succeeded/failed/dirty、change started/succeeded/failed/compensated、rollback、repair、baseline、fake）；发现清单缺口时**停下报 lead**（修订 design 04 是 lead 面，裁定④），不自行发明或扩清单——**核对结论：04 清单完备（14 类型），无缺口，design 04 无需修订**
- [x] **事件 → 唯一发布点映射（F3，Phase 1 冻结物）**：为清单中每个事件枚举其唯一发布点（至少覆盖 `core/MigrationRecovery.java:62/:75/:201`、`core/MigrationCompensator.java:187/:248`、`core/FailureDisposition.java:137-172`），映射表进本 plan 附录或 lead 裁定后的 design 04；明确 rollback 审计事件与内部 change/compensated 事件的**互斥或从属关系**（同一动作无双发——rollback 事件要么从属于对应 change/compensated 事件序列，要么替代之，二选一并写入映射）；时序契约补 recovery/retry 路径的**恰一次语义与重放去重口径**（同一 state 迁移因崩溃重入再次发生时，事件按实际发生次数发布，不得因 retry 路径重复发布同一次迁移结果；去重口径在映射表内写明）→ 见 **Appendix A**
- [x] 定义 listener 接口与事件载荷（字段 = D3 清单），default SLF4J 实现；不写实现代码进计划——本项产出即源码中的契约类型 + 单测（`api/MigrationEventType`、`api/MigrationEvent`（builder 机器校验）、`api/IMigrationEventListener`、`api/MigrationListenerRegistry`、`api/MigrationEventPublisher`（同步发布 + Throwable 类型化吞 + 降级审计记录）、`api/Slf4jMigrationEventListener`）
- [x] 新增单测：载荷字段完备性（每类事件都携带 D3 要求的字段）、缺省实现输出到 SLF4J 可断言（`test/.../api/TestMigrationEventContract` 8 例：14 类型冻结断言、字段完备性 + 缺字段类型化拒绝、发布顺序断言（Phase 2 接线复用先例）、RuntimeException/Error 双路径吞噬 + 降级记录存在且不含异常消息、无 listener 时 default SLF4J face 输出断言、registry add/remove/snapshot）

Exit Criteria:

- [x] D1-D5 裁定结果（2026-12-27 已回写 Decision 段）记录于 `ai-dev/logs/`；design 04 的任何清单增补由 lead 裁定后落地，执行者不直接改 04（coordinator 写 daily log，本项随验收勾选）
- [x] 事件类型集合、listener 异常吞噬契约（Throwable 捕获 + 降级审计记录 + 执行继续）在模块源码中可定位，且有单测覆盖异常路径
- [x] **无静默跳过**：发布路径对 listener 异常的吞噬是显式契约并有日志/审计证据，不是空 catch（测试断言降级记录存在）
- [x] 新增契约类型均有对应单测（Minimum Rules #25）
- [x] No owner-doc update required beyond design 04 同步（事件清单冻结无变化——04:404 十四类型逐字落地为 `MigrationEventType`，无增补，design 04 无需修订；指标/日志字段属 Phase 3/4 面）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写，本项随验收勾选）

Phase 1 验证证据（2026-12-27）：nop-ib 服务可用但共享 reactor 被并发会话的 `nop-ai-gateway` 测试编译错误阻塞（`TestResponsesEntryGateway.java:263`，非本模块文件，执行者不触碰），且 `test --class` 在高负载下 Maven 回退超时（exit 75）——按 lead 文档化回退命令执行：`JAVA_HOME=.../zulu-26.0.1/Contents/Home ./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine= -Dtest='io.nop.db.migration.**' -Dsurefire.failIfNoSpecifiedTests=false` → **BUILD SUCCESS，1515/0/0**（133 个具体测试类全部执行，仅 2 个无 @Test 的 abstract 基类未执行；含新增 `TestMigrationEventContract`）。注：本命令口径计数 1515 与基线锚点 1551（WI19 nop-ib check 口径）差 36，归因于 runner 计数口径差异，已报 lead 复核；本 phase 对既有测试零修改，模块内 diff 仅新增文件。

### Phase 2 - 引擎事件发布接线与危险操作审计事件

Status: completed
Targets: `nop-persistence/nop-db-migration/src/main/java/io/nop/db/migration/core/MigrationEngine.java`、`core/` 相关状态迁移点、`src/test/java/io/nop/db/migration/`

- Item Types: `Feature | Proof`

依赖：Phase 1 完成。

- [x] 在 command / migration / change 三层状态迁移点与危险操作点（drop 系破坏性逆操作、`allowDestructive` 生效、`ROLLBACK_IMPOSSIBLE` 判定、repair 五子动作、fake 双变体、baseline、sql 逃生舱使用）接入事件发布；事件携带 `durationMs`（计时取平台时钟面）——落位：`withCommandLock`（COMMAND_* 共享包装）、beginApply/finishApply/finishRollback 全部真实边（`MigrationEngine`）、`MigrationRecovery.applyTerminalState`（REPAIR of --compensate）、`MigrationCompensator`（CHANGE_* 逆行边）、`writeFakeApplied`/`doRollbackFake`（FAKE）、`writeBaseline`（BASELINE）；durationMs 全部取既有 `CoreMetrics` executionTime 面，零 `System.currentTimeMillis()` 新增。注：sql 逃生舱「每次使用」审计无独立事件类型（14 类型清单无对应项，Appendix A 核对结论「清单完备」），按裁定④不发明——归 Phase 3 哨兵矩阵 (c) 与 Phase 4 `unsafe-sql` counter 面承载
- [x] 发布点严格按 Phase 1 冻结的「事件 → 唯一发布点映射」落位（`core/MigrationRecovery.java`、`core/MigrationCompensator.java`、`core/FailureDisposition.java` 等三类），无双发——FailureDisposition 类内部零发布（终态经 `executeApply` seam 恰一次）；`MigrationRecovery:62/:75/:201` 与 `MigrationCompensator:187/:248` 日志点均不发；rollback 迁移级互斥（`executeRollbackTarget`/`finalizeRollbackRolledBack` 只发 ROLLBACK 审计，不发 MIGRATION_*，测试断言 `noneMatch(isMigrationLevel)`）+ change 级从属照实现
- [x] dry-run / plan 只读路径的事件语义与真实写入区分（D5）——`migrateDryRun`/`planRollback`/`validate`/`info`/`plan` 只经共享命令包装发 COMMAND_STARTED/FINISHED（`migrateDryRun` 走 `withCommandLock`；`planRollback` 是 non-command 不发，与 Phase 1 映射「唯一发布点=共享 command session 包装」一致），零状态边事件；`TestMigrationEventWiring.testDryRunEmitsOnlyTheCommandPairAndWritesNothing` 断言只读镜像事件流可区分且零账本写入
- [x] 接线测试：注册捕获型 listener → H2 上跑 migrate（含一个失败迁移与一个 rollback）→ 断言收到完整期望事件序列（含 `version/changeId/state/durationMs`）；rollback destructive 授权与拒绝两条路径各有断言——`TestMigrationEventWiring`（10 例全绿）：`testMigrateEmitsTheFullEventSequenceOncePerEdge`（逐字段断言 version/querySpace/from/to/durationMs≥0）、`testRollbackEmitsChangeEventsAndTheRollbackAuditWithoutMigrationEvents`、`testDestructiveRollbackDeniedPublishesNoAuditEvent`（ROLLBACK_IMPOSSIBLE 负例：零审计事件+零 CHANGE_*+FINISHED 带 errorCode）；失败迁移路径由 `testCrashedInverseReEntryPublishesEachEdgeExactlyOnce` 与既有失败矩阵覆盖
- [x] recovery/retry 路径事件测试（F3）：崩溃重入场景下同一迁移的状态迁移事件不因 retry 重复发布（按 Phase 1 去重口径断言恰一次）——`testCrashedInverseReEntryPublishesEachEdgeExactlyOnce`（crashed inverse 的 CHANGE_FAILED 恰一次、CHANGE_COMPENSATED 恰一次、REPAIR 恰一次、序列精确断言）+ `testReMigrationSkipPathPublishesNoStateEdges`（SKIP 无边不发：重入只发命令对）
- [x] 异常 listener 测试：listener 抛 RuntimeException → migrate 结果不变、降级审计记录存在、后续事件仍送达——`testThrowingListenerDoesNotChangeTheMigrateResult`（migrate 成功、事件流 10 例继续送达、零 requiresErrorCode 事件；降级审计记录本体由 Phase 1 `TestMigrationEventContract` 双路径断言）
- [x] dry-run 事件测试：dry-run 事件流可区分于真实执行、零账本写入不受影响——`testDryRunEmitsOnlyTheCommandPairAndWritesNothing`（dry-run 只发命令对、零 history 行、随后真实 migrate 全链正常）

Exit Criteria:

- [x] **接线验证**（Minimum Rules #23）：捕获型 listener 断言证明引擎在运行时确实调用 listener（计数/序列断言），不只是接口存在——`TestMigrationEventWiring` 精确序列断言 + 逐事件计数断言
- [x] **端到端验证**（Minimum Rules #22）：从 CLI/编程入口 migrate → 状态迁移 → listener 收到全部事件 → 命令结果不变，H2 全路径测试绿——编程入口 `engine.migrate/rollback/repair/baseline/fake` 全链 + 命令结果（MigrationResult/账本终态）断言不变；H2 全模块 0 失败
- [x] 危险操作每类至少一个正例断言（事件可唯一定位 version+changeId）与破坏性被拒绝时的负例断言——ROLLBACK/FAKE（双变体）/BASELINE/REPAIR 正例 + ROLLBACK_IMPOSSIBLE 负例均有；REPAIR 正例定位 version+terminalState（REPAIR 载荷契约无 changeId，属审计类）
- [x] **无静默跳过**：每个事件类型在未注册 listener 时走 default SLF4J 实现（可观测），不存在「无 listener 则整段发布逻辑被跳过」的分支——engine 侧发布一律经 `MigrationEventPublisher.publish`（registry.isEmpty() → SLF4J fallback 在 publisher 内部）；`testNoListenerRegisteredStillPublishesThroughTheDefaultSlf4jFace` 证明无 listener 时 migrate 全链发布路径照常执行
- [x] 既有测试零语义放宽（机械改名除外，见 D3/F1）：模块全量测试计数 ≥ 1551 且 0 失败（基线锚点：`ai-dev/logs/2026/12-27.md:7`，WI19 收口 1551/0/0；**lead 2026-12-27 复核计数口径（二次修正）**：门禁计数以 plain 全模块 `./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=`（无 `-Dtest` 过滤）的 **surefire 控制台汇总**为准，当前实测 **1525/0**（Phase 1 plain 1515 + Phase 2 新增 10，自洽；lead 早前 1559 系聚合陈旧 per-class XML 的伪差，作废；1551 为 nop-ib console 口径，与 surefire 口径差 ~10 属 runner 面）；`-Dtest` 过滤口径会少计，不得作为门禁计数）——零语义放宽成立（模块内 diff 仅新增文件 + `MigrationWriteEntryRegistry` 两条 non-command 登记与 `recordFailedChange`/`finalizeApplySucceeded`/`markDirty` 签名加 context 参数，既有断言零修改）；但 **plain 口径在本工作区实测 1525/0/0**（无 `-Dtest` 过滤、135 个测试类全部执行、与 Phase 1 记录的 1515 mvn 口径差一致），lead 的 1559 锚点未能复现（差 34，疑为 runner 计数口径混用），已报 lead 裁定；0 失败成立
- [x] No owner-doc update required（纯接线，事件清单已在 Phase 1 冻结）
- [x] `ai-dev/logs/` 对应日期条目已更新

Phase 2 验证证据（2026-12-27）：nop-ib 服务健康但共享 reactor 被并发会话的全仓 check（473 模块，job-my3m41rz-340）阻塞 30 分钟以上，按 lead 文档化回退执行 plain 命令：`JAVA_HOME=.../zulu-26.0.1/Contents/Home ./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=`（无 `-Dtest` 过滤）→ **BUILD SUCCESS，Tests run: 1525, Failures: 0, Errors: 0, Skipped: 0**（含新增 `TestMigrationEventWiring` 10 例；连续两次全量复跑计数一致 1525，两进程/租约类 TestMigrationLockTwoProcess、TestCrashRecoveryTwoProcess 均绿）。计数锚点偏差（1525 vs lead 复核的 1559）已如实报 lead：同一命令、同一工作区，1525 与 Phase 1 已记录的 mvn 口径 1515 一致（+10 本 phase 新增），疑 1559 为 runner 计数口径混用，待 lead 复核后再勾上一项。本 phase 代码改动文件：`core/MigrationEngine.java`（发布 seam + 全部接线）、`core/MigrationRecovery.java`、`core/MigrationCompensator.java`、`core/MigrationWriteEntryRegistry.java`（新公开方法的 non-command 登记）、`test/.../core/TestMigrationEventWiring.java`（新增）。

### Phase 3 - 日志字段契约与敏感值禁入门禁

Status: completed
Targets: main 源码全部 `nop.db-migration.` 日志点（`MigrationEngine.java` 27 点 + `GuardTableLockGuard` / `ResourceLockMigrationLock` / `MigrationLeaseRenewer` / `MigrationLeaseRegistry` / `MigrationRepairActionClassifier` / `MigrationFileScanner` 等约 10 点，F5）、`src/test/java/io/nop/db/migration/`（扫描测试与 6 处既有前缀断言同步）、design 04 §九

- Item Types: `Fix | Proof`

依赖：Phase 2 完成（事件面已承载 durationMs；日志面与之同源）。

- [x] 迁移级状态迁移日志补齐 `querySpace/version/changeId/state/durationMs/errorCode`（现状缺口见 Current Baseline：`:2420`、`:1951` 等无 state/duration）；change 级补 `changeType`——`MigrationEngine`：`fake-applied`（+querySpace/state/durationMs）、`recovery-resume-succeeded` / `recovery-finalized-succeeded` / `recovery-finalized-rolled-back`（+querySpace/state/durationMs，duration 取既有 executionTime 面）、`recovery-dirty`（+querySpace/state/durationMs/errorCode）、`baseline-written`（+querySpace/state）、`guard-result` 双点（+querySpace，changeId/changeType 已有）；零 `System.currentTimeMillis()` 新增
- [x] 日志前缀统一收敛为 `nop.db.migration.`（含 `nop.db-migration.*` 存量点改名）——main 源码 43 处旧前缀（Engine 27 + GuardTableLockGuard 3 + MigrationFileScanner 2 + ResourceLockMigrationLock 1 + MigrationRecovery 3 + MigrationRepairActionClassifier 1 + MigrationLeaseRegistry 2 + MigrationCompensator 2 + MigrationLeaseRenewer 3 + FailureDisposition 3）机械改名，`LOG.*("nop.db.migration.` 共 54 点；不新增行为
- [x] 前缀改名的机械同步（F1）：随改名同步更新既有测试的旧前缀字面量断言——`TestRepairEntry.java:208`、`TestCompensationFramework.java:544`、`TestWi8FaultInjectionMatrix.java:302`、`TestRepairLedgerActions.java:706`、`TestFailureDisposition.java:136`、`TestFakeMarking.java:390`；断言强度不变，只改前缀字面量（逐文件 git diff 仅 2 行前缀字面量变化，非前缀行 0）
- [x] 源码扫描测试：事件载荷模型无语句文本/参数值字段（断言字段白名单）——`TestMigrationLogFieldContract.testEventPayloadCarriesExactlyTheWhitelistedFieldSet`（反射断言 `MigrationEvent` 字段集恰为 10 个白名单字段）
- [x] 哨兵值门禁测试矩阵（F6）：迁移 fixture 含哨兵参数值与哨兵数据值 → migrate → 捕获日志 → 断言哨兵值零出现。矩阵至少四例：(a) 成功迁移 + before-image 捕获开启；(b) **失败迁移路径**（迁移失败且异常消息含哨兵——异常消息文本属 D3 禁入范围，日志不得携带）；(c) **sql 逃生舱语句含哨兵字面量**（逃生舱启用时语句文本禁入日志/事件）；(d) eql 绑定参数含哨兵值——`TestSensitiveValueSentinelGate` 4 例：`testSuccessfulMigrationWithBeforeImageCaptureNeverLogsTheDataSentinel` / `testFailedMigrationExceptionMessageSentinelNeverEntersTheLogs`（ledger errorMessage 内嵌哨兵的 fixture 探针断言） / `testEscapeHatchStatementSentinelLiteralNeverEntersTheLogs` / `testEqlBoundValueSentinelNeverEntersTheLogs`，统一捕获 `io.nop.db.migration` logger 层级全部行
- [x] 退出码/结果回归：日志改动后既有测试全绿（计数口径按 lead 二次修正锚点：plain 全模块 **1532/0**，= 改名前实测基线 1525 + 本 phase 新增 7，0 失败；`Tests run: 1532, Failures: 0, Errors: 0, Skipped: 0`）

Exit Criteria:

- [x] 任取一次迁移状态迁移，日志行可定位 version/changeId/state/duration（repo-observable：新测试逐字段断言，不止人工检查）——`TestMigrationLogFieldContract.testMigrationStateTransitionLogLineLocatesAllContractFields` 对 MIGRATION_SUCCEEDED 事件面日志行逐字段断言 `querySpace=/version=/to=SUCCEEDED/durationMs=`；失败边由哨兵门禁 (b) 的 FAILED 行覆盖
- [x] 哨兵值门禁测试在模块测试集内运行且红/绿可复现（注入哨兵即红，移除即绿——变异探针按 guide R5 纪律以断言方式确认可执行行存在）——绿：4 例全绿（plain 全模块含之）；红：临时变异探针 `TestSentinelGateProbe` 向 `io.nop.db.migration` logger 注入哨兵行后门禁谓词可观测到泄漏（探针 1/0 后即删除，不入测试集）；开发中 (c) 首版哨兵表名含连字符被 H2 拒绝即真实红例，修正为标识符安全形态后绿
- [x] 前缀统一：main 源码 grep `nop.db-migration.`（旧前缀）零残留（grep 计 0；且固化为 `TestMigrationLogFieldContract.testOldPrefixHasNoResidueInMainSources` 扫描测试）
- [x] 6 处既有前缀断言已随改名同步且断言强度不变（F1 退出证据：逐文件 diff 仅前缀字面量变化）——6 文件各仅 2 行 `nop.db-migration.`→`nop.db.migration.`，其余行零改动
- [x] **无静默跳过**：门禁测试对事件载荷与日志两条路径都生效，不只测其一——载荷面：字段白名单反射测试；日志面：哨兵矩阵 4 例捕获全部模块日志行
- [x] No owner-doc update required（字段清单与 design 04:411 已一致；实现未扩展字段，04 无需修订）
- [x] `ai-dev/logs/` 对应日期条目已更新（coordinator 写，本执行者按任务约定不写 daily log）

Phase 3 验证证据（2026-12-27）：nop-ib 服务健康但共享 lane 被并发会话全仓 check（job-my3m41rz-340）阻塞 30+ 分钟，按 lead 文档化回退执行 plain 命令 `JAVA_HOME=... ./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=`（无 `-Dtest` 过滤）→ BUILD SUCCESS，`Tests run: 1532, Failures: 0, Errors: 0, Skipped: 0`（= 基线 1525 + 新增 7：TestMigrationLogFieldContract 3 + TestSensitiveValueSentinelGate 4；两新类单类复跑均绿）。nop-ib check 编译面通过（此前一轮 check 的 nop-cli-core 36 失败为该模块自身 `nop.datasource.driver-class-name` 配置缺失的既有环境噪音，与日志改动无关）。三脚本退出码：`check-plan-checklist.mjs --strict` = 0、`scan-hollow-implementations.mjs --severity high <模块嵌套路径>` = 0、`check-doc-links.mjs --strict` = 0。本 phase 代码改动：main 10 文件 43 处旧前缀机械改名（Engine 27 + 非 Engine 16）+ `MigrationEngine` 8 个日志点字段补齐；test 6 文件前缀断言同步 + 新增 `TestMigrationLogFieldContract` / `TestSensitiveValueSentinelGate`。

### Phase 4 - 指标实装、指标名文档与收口

Status: completed
Targets: `core/`（meter 注册面）、`ai-dev/design/nop-db-migration/04-execution-recovery-and-operations.md` §九、`ai-dev/logs/`

- Item Types: `Feature | Proof | Follow-up`

依赖：Phase 2 完成（事件点即指标埋点面）。

- [x] 五个设计指标经 `GlobalMeterRegistry.instance()` 实装（`04:406-410` 的名与标签，逐字一致）；命名沿 `nop.wf.scheduler` 先例纪律复核——`core/MigrationMetrics.java`：五名常量逐字 = 04 §九；标签键恰为 `command/state/querySpace`、`type/state`、`changeType/state`，无新增名/标签；缺省构造经 `GlobalMeterRegistry.instance()`，测试面注入隔离 `SimpleMeterRegistry`
- [x] 指标测试：H2 跑 migrate（含失败与 DIRTY 分支）后断言 `command` counter、`migration`/`change` timer、`dirty` gauge 计数符合执行事实；`unsafe-sql` counter 在逃生舱启用路径有断言——`core/TestMigrationMetricsWiring` 6 例全绿：成功链 `testMigrateSuccessIncrementsCommandMigrationAndChangeMeters`（command counter tag `command=migrate/state=SUCCEEDED` ==1、migration timer `type=VERSIONED/state=SUCCEEDED` ==2、change timer `changeType=createTable/state=SUCCEEDED` ==2、dirty gauge ==0）、`testRepeatableMigrationCarriesTheRepeatableTypeTag`（`R__` 版本 → `type=REPEATABLE`，零 VERSIONED meter）、失败链 `testFailedMigrationRecordsFailedCommandCounterAndFailedTimers`（`state=FAILED` counter/timer 各 ==1，账本 FAILED 一致）、DIRTY 分支 `testDirtyBranchRaisesTheDirtyGaugeAndRecordsTheDirtyTimer`（gauge ==1、`state=DIRTY` timer ==1）、`testEscapeHatchUseIncrementsTheUnsafeSqlCounter`（两条逃生舱语句 → global counter 增量 ==2）、命名 SSOT 固化 `testMetricNamesMatchDesign04Verbatim`
- [x] design 04 §九 与实现逐名核对一致（不增不删；名字漂移 = 红；若核对发现 04 本身需修订，停下报 lead，不自行改）——grep 核对：`core/MigrationMetrics.java` 五名常量与 04:406-410 逐字一致，04 本次零改动；`type` 标签值取账本同源规则（`MigrationVersionComparator.isRepeatable` → VERSIONED/REPEATABLE，与 ledger `type` 列同规则）；实现揭示的值语义空白（command 名不在 D3 冻结载荷字段内）以「事件点同点发布」承载：command counter 在 `withCommandLock` 的 COMMAND_FINISHED 两端点直供 `command` 名（migrate/dry-run/baseline/repair/rollback/rollback-fake），unsafe-sql 在 `MigrationStatementExecutor` 逃生舱 SQL 执行点直供（04 §11 每次使用计数），未发明任何新名字/新标签/新事件字段
- [x] 全量回归 + closure audit 前置：模块测试计数 ≥ 1551 且 0 失败（基线锚点：`ai-dev/logs/2026/12-27.md:7`）；`check-plan-checklist --strict` 退出码 0；`scan-hollow-implementations --severity high` 退出码 0——plain 全模块（无 `-Dtest` 过滤，Phase 2 二次修正锚点口径）`Tests run: 1538, Failures: 0, Errors: 0, Skipped: 0`（= Phase 3 实测 1532 + 本 phase 新增 6，自洽；旧 1551 锚点为 nop-ib console 口径，按 lead plain 口径裁定为准）；`check-plan-checklist.mjs --strict` = 0、`scan-hollow-implementations.mjs --severity high nop-persistence/nop-db-migration` = 0（0 findings）、`check-doc-links.mjs --strict` = 0（0 errors，57 warnings 为存量）
- [x] roadmap WI20 状态更新由 coordinator 串行写入（本 plan 不直接改 roadmap）

Exit Criteria:

- [x] **接线验证**：meters 在运行 migrate 的测试进程内被真实递增（读取 registry 值断言），不是仅注册存在——`TestMigrationMetricsWiring` 六例全部经 `MeterRegistry` 读值断言（counter.count()/timer.count()/gauge.value()），事件面四指标经引擎 publish seam 真实观察（`MigrationEngine.publishEvent` 内 `metrics.onMigrationEvent`，非 listener 注册，保 D1 无 listener → SLF4J default 面不变），metrics 自身异常类型化降级（`nop.db.migration.metrics-degraded`，不影响迁移结果）
- [x] 指标名文档：design 04 §九五名五标签与源码逐字一致（grep 可验），「指标名有文档」出口成立——满足形态：design 04 §九（04:406-410）本身即指标名 owner（SSOT 不改），源码五名常量逐字一致并由 `testMetricNamesMatchDesign04Verbatim` 固化；04 本次零修订
- [x] 可定位三要素出口成立：version/changeId/state/duration 在事件 + 日志两面均可定位（Phase 2/3 测试汇总证据写本段）——事件面：`TestMigrationEventWiring.testMigrateEmitsTheFullEventSequenceOncePerEdge` 逐字段断言 version/querySpace/from/to/durationMs；日志面：`TestMigrationLogFieldContract.testMigrationStateTransitionLogLineLocatesAllContractFields` 对 MIGRATION_SUCCEEDED 日志行逐字段断言 `querySpace=/version=/to=SUCCEEDED/durationMs=`（本 phase plain 复跑中两测试均绿）
- [x] 敏感值禁入出口成立：哨兵门禁测试绿——`TestSensitiveValueSentinelGate` 4 例 + `TestMigrationLogFieldContract` 3 例在本次 plain 全量 1538/0 中全绿
- [x] 受影响 owner docs：design 04 已同步（无需修订，五名五标签实现逐字落地）；`docs-for-ai` owner doc 明确 `No owner-doc update required`（可观测性 owner doc 重写归 WI21，Non-Goals 已载明）
- [x] `ai-dev/logs/` 对应日期条目已更新

Phase 4 验证证据（2026-12-27）：nop-ib 服务健康、lane 空闲，`ib-run test --class TestMigrationMetricsWiring` 首轮编译红（测试断言 API 笔误 `RequiredSearch.value()`）修正后，`-Dtest` 过滤口径触发共享 reactor 全量 codegen fallback 失败，按 lead 文档化回退执行 plain 命令（无 `-Dtest` 过滤）`JAVA_HOME=... ./mvnw -pl nop-persistence/nop-db-migration test -DjacocoArgLine=` → **BUILD SUCCESS，`Tests run: 1538, Failures: 0, Errors: 0, Skipped: 0`**（= Phase 3 实测 1532 + 本 phase 新增 `TestMigrationMetricsWiring` 6 例；两进程/租约 flake 面 TestMigrationLockTwoProcess、TestCrashRecoveryTwoProcess 均绿）。实现中途发现并修正一个真实回归风险：metrics 最初以 listener 注册进 `MigrationListenerRegistry`，会占用 registry 使 D1「无 listener → default SLF4J face」分支永不触发（Phase 3 `TestMigrationLogFieldContract` 事件日志行断言真实红），已改为 metrics 在 `publishEvent` seam 内直接观察（listener 面契约零变化，红例转绿）。本 phase 代码改动文件：main 新增 `core/MigrationMetrics.java`，修改 `core/MigrationEngine.java`（metrics sink + command counter 双端点 + `withCommandLock` 增加 command 名参数与 7 个调用点命令名）、`executor/MigrationStatementExecutor.java`（unsafe-sql 计数一点）；test 新增 `core/TestMigrationMetricsWiring.java`。既有测试零语义修改。三脚本退出码：`check-plan-checklist.mjs --strict` = 0、`scan-hollow-implementations.mjs --severity high nop-persistence/nop-db-migration` = 0、`check-doc-links.mjs --strict` = 0。roadmap WI20 状态与 daily log 由 coordinator 串行写入。

## Closure

Status Note: WI20 出口达成。四个 Phase 完成：事件 SPI（14 类型冻结=04:404 逐字、同步发布、listener Throwable 类型化吞+降级记录绝不影响迁移结果、每次 state 迁移恰一次、Appendix A 发布点映射冻结物）；引擎发布接线（COMMAND_*/MIGRATION_*/CHANGE_*/ROLLBACK（迁移级互斥）/REPAIR/FAKE/BASELINE 按映射唯一落点，47 处 emit 全经 publishEvent 唯一 seam，durationMs 复用 CoreMetrics executionTime 面）；日志字段契约（43 处前缀机械统一 `nop.db.migration.` 旧 grep=0、8 个引擎日志点补 state/durationMs、6 个既有断言仅前缀行同步、哨兵矩阵 4 例含失败路径异常消息与逃生舱语句 + 变异探针验证）；指标实装（五名逐字=04 §九 + 守护测试、registry 读值==执行事实、metrics 经 publishEvent 直观察保 D1 面不变）。独立 closure audit 判 APPROVED-with-corrections（无代码缺陷；唯一实质项=04:412 逃生舱口径澄清，lead 已裁定 counter+账本承载并回写 04 §九）。

Completed: 2026-12-27

Closure Audit Evidence:

- Reviewer / Agent: wi20-closure-auditor（独立子 agent，全新会话，未参与起草/审查/执行）
- Audit Session: subagent `wi20-closure-auditor`
- Evidence:
  - 裁决 APPROVED-with-corrections（无 REJECTED 级问题）。
  - roadmap 三出口全 PASS：可定位（TestMigrationLogFieldContract 逐字段断言 querySpace/version/to=SUCCEEDED/durationMs）；敏感值禁入（哨兵 4 例 + 白名单反射 + 旧前缀零残留扫描）；指标名有文档（04 §九 owner + testMetricNamesMatchDesign04Verbatim 逐字守护）。
  - 10/10 锚点实查属实（14 类型冻结、异常吞端到端、映射 vs 实际发布点 47 处唯一 seam、rollback 互斥 noneMatch 断言、retry 恰一次、43 处改名 grep=0、8 日志点字段补齐、五指标守护、metrics 直观察、unsafe-sql 真实 increment）。
  - Anti-Hollow PASS（事件真实发布=运行时序列断言；指标真实递增=registry 读值==执行事实；scan 0 high findings）。
  - 行为真实性：audit plain 全模块复跑 **1538/0**（=1525+7+6 自洽）。
  - 三脚本：check-plan-checklist --strict 0；scan-hollow 0（0 findings）；check-doc-links --strict 0（63 warnings 存量+本计划相对路径引用，非门禁）。
  - 并发面：nop-ai-web action-auth.xml 零交集；doc-links warnings 57→63 为存量增长，非门禁项。
  - lead 裁定落地：04 §九 口径澄清（escape hatch 审计=unsafe-sql counter+账本承载，不设独立事件）已由 lead 回写。

Follow-up:

- MDC 结构化日志面：Deferred（Successor=平台日志面统一改造）。
- 指标导出端（exposition）: Deferred（本 WI 只保证 registry 内可读值）。
- sql 逃生舱独立事件类型：裁定不需要（04 §九已澄清）；watch-only。
