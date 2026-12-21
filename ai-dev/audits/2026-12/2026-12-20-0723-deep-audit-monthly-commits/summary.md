# 深度审查：最近一个月提交（Java 非测试 + docs-for-ai）

- **日期**：2026-12-20
- **Status**: remediation-in-progress（P0 全部修复 + P1 大部修复，见下方 Remediation；P2 与剩余项待 successor）
- **Remediation (2026-12-20/21)**：
  - P0 全部 9 项修复完成：plan 2646（completed，独立 closure audit PASS）——B-1、T-1、T-2、T-3a/b、T-4a-d。
  - P1 修复完成：plan 2648（T-5 全部 9 项）、2649（T-6 全部 15 项）、2650（T-8 全部 7 项 + actuator 白名单）、2651（T-7 全部 4 项修复；nop-ib SurefireBridge/delegateToMaven 两条经 Step 0 live 复现裁误报——修复已在 fa2a6dcd11 等先前提交落地）。四份 plan 均经独立 draft review 与独立 closure audit PASS。
  - 误报更正：审查 findings 中 nop-ib-part1 F-02/F-03（SurefireBridge CWD、delegateToMaven pending）经 live 复现裁定为误报（代码已在先前提交修复/签名本就参数化）；nop-stream-core-part3 F-01 SpanSummaryBuffer 包装前缀在 1.58/1.63 实测不可复现，已做防御性加固。
  - P2 批量收口（2026-12-21）：169 条 Minor 全量核查处置——fixed 115 / already-fixed 18 / waived(exception-exempt，用户裁定 ISE/IAE 英文消息可用) 4 / skip 29（并发场景分析、误报、他人 WIP 冲突、design-tradeoff 等有据裁定）/ test 补齐 2。台账：`p2-triage/`（17 个单元）；提交链见 daily log 2026-12-20 P2 收口条目。剩余 watch-only ~10 项与 8 条他人 WIP 冲突项待复审（各台账登记）。
  - SSOT 清理（T-9）已落地：提交 48b8418b6f（规范文档去时间演化/去工单编号、锚点 ID 与 ir-fp 版本修正、JDK 口径统一、AGENTS 白名单对齐）。
- **审查区间**：`5af098bf7644d5c37604750950083556cd905dc9..HEAD`（2026-11-20 → 2026-12-20），全仓 513 个提交，其中触及审查范围 280 个
- **范围过滤**（用户指定）：仅 `*.java`（排除 `src/test`、`*Test.java`/`*Tests.java`/`*TestCase.java`）与 `docs-for-ai/**`：净差异 808 文件，+70,074 / −10,150 行
- **产物**：diff HTML 导出 `_tmp/review-2026-12-20/html/`（index + 280 逐提交页 + 82 模块净差异页 + raw patch）；分项报告见本目录 `findings/`（23 份，284 条原始 findings）

## 1. 结论摘要

| 级别 | 数量（去重前） | 说明 |
|---|---|---|
| Blocker | 1 | nop-git 策略守卫可被绕过（已由 lead 独立复核代码路径确认） |
| Major | 68 | 含多个跨批次同根因主题，归并后见 §3 |
| Minor | 169 | 资源/边界/约定/测试缺口等 |
| Nit | 46 | 风格、注释、导入分组 |

**总体评价**：本月交付节奏快（nop-ib、nop-stream IR 化、nop-code/devtools/observability 多条新线），大部分批次通过子进程治理、错误码、生成文件纪律等常规检查；但存在四类系统性风险：①追踪 scope 跨线程 close（影响全部 HTTP/biz/GraphQL 请求）；②NopIoC private 字段静默跳过导致配置键死配置（且是易复犯陷阱）；③devtools 新模块的会话归属/路径/脱敏安全面薄弱；④nop-ib 多处「静默假绿」路径。docs-for-ai 的 SSOT 清理方向正确但有明显残留。

## 2. 覆盖与方法

- 18 个并行审查代理 × 23 个批次，逐 patch 全量阅读（`REVIEW-GUIDE.md` 统一检查清单：正确性/并发/安全/项目约定/设计/性能/测试缺口/docs SSOT）。
- lead 独立复核：nop-git 策略加载路径（`JGitRepositoryService.java:93-96, :822-828` + `GitPolicyLoader.java:55-61`）、`ClassModelBuilder.discoverDeclaredFields` private 跳过（`nop-kernel/nop-core/.../ClassModelBuilder.java:413`）、全 diff 机械扫描（生成文件/`@Inject private`/裸 RuntimeException/Spring 注解/System.out/空 catch）。
- 门禁实跑：`check-doc-links.mjs --strict` = 0 错误；`scan-doc-redundancy.mjs` 正常（命中均为存量）。
- 交叉核实示例：`_gen/` 生成文件改动均与源模型同提交（nop-code-dao、nop-stream-flow 抽查 git log 确认）；legacy nop-git 删除与 fraud-example 删码全仓零残留引用（grep 核实）。

## 3. Blocker（1 条，立即修复）

### B-1 nop-git 策略守卫可被「在子目录执行」完全绕过
- 位置：`nop-tools/nop-git/nop-git-core/src/main/java/io/nop/git/core/JGitRepositoryService.java:93-96`（`open()` 用 `canonicalRoot(workDir)` 作策略根）+ `:822-828`（`canonicalRoot` 仅 `toRealPath()`，不向上查找仓库根）+ `policy/GitPolicyLoader.java:55-61`（项目层只查 `<root>/.nop-git/policy.yaml`）。
- 影响：`.nop-git/policy.yaml` 在仓库根时，从任意子目录打开服务（CLI 与 API/IoC 路径同源）→ 项目策略层为空 → `worktree add` 等敏感操作不拦截、不审计。审查员已实测复现（根目录 deny、子目录 exit 0 无审计）。
- 建议：`canonicalRoot` 改为从 workDir 向上走查 `.git`/`.nop-git`（或复用 JGit 已解析的 `repository.getWorkTree()`）后再加载策略；补「子目录打开」回归测试。

## 4. Major 主题归并（跨批次去重）

### T-1 追踪 scope 跨线程 close —— 请求线程状态泄漏/串号（3 处同根因，全平台必经路径）
- `ContextHttpServerFilter.java:52,66-69`（format-misc F-01）：请求线程 makeCurrent、完成线程 close；Noop 状态链表在请求线程无界增长，OTel Scope 跨线程 close 被忽略（1.58/1.63 字节码均已核实）。
- `GraphQLWebService.java:128,144-151`（cli-biz F-02）：同模式，GraphQL 入口。
- `TraceBizActionDecorator.java:44-55` / `TraceRpcServiceOnGraphQLInterceptor.java:44-48`（kernel F-3）：async biz action / RPC-over-GraphQL。
- 建议：提供统一的「scope 必须在开启线程 close」封装（或在 facade 内检测线程不一致并告警/修复），三处一并用例钉死。

### T-2 NopIoC private 字段注入静默失效 → 死配置（2 处现存 + 框架陷阱）
- `TraceBizActionDecoratorCollector.java:31-32`：`nop.trace.biz-span.enabled` 恒不生效（beans 装饰器开关失效）。
- `TouchLedgerActionDecoratorCollector.java:39-40`：`touch-ledger.max-entries` 恒 10000（beans.xml 硬编码覆盖意图失效）。
- 根因：`ClassModelBuilder.java:413` 对 private 字段 `continue`（AGENTS 已有规则，但无编译/启动期检测）。
- 建议：①两处字段改 protected/包私有（保留默认值语义需核对 beans.xml）；②框架增强：discoverDeclaredFields 遇 `@Inject`/`@InjectValue` private 直接抛配置错误（fail-fast），并在 CI 加 grep 门。

### T-3 nop-ib「静默假绿」群（6 条 Major）
- `CodegenRegenerator.java:259-292`：`**/*.g4` glob 译法匹配不到顶层语法文件 → selected 空、返回 ok(0) 且保存指纹，之后永不重生成（ib2-F01，已实测 regex）。
- `SurefireBridge.java:50`：basedir 相对进程 CWD 解析，HTTP 服务下守卫恒 false → Maven 委派无摘要时静默 run=0 假绿（ib1-F02）。
- `JsonIn.silentParseSequence`（ib3-F01）：多文档序列恒 null 且无日志，`/v1/run` payload 退化为字符串（已用发布 jar 实测）。
- `CompileCommand.delegateToMaven`（ib1-F03）：委派成功后不清 pending/不存快照 → 后续 test 永久 exit 1。
- `ServiceCore` 看门狗（ib5-F01）：活性信号只在单字节 write 刷新，PrintStream 走批量 write → 持续输出超 30min 的健康 job 被误杀进程树。
- `ModelRefresher`（ib4-F02）：javadoc「只读无锁」与实际 `mvn package` 相悖，CLI 直调路径与编译并发写 `target/`。
- 建议：nop-ib 对「0 生成/0 测试/0 文件」类结果引入显式告警或 fail-fast；看门狗活性与 ModelRefresher 文档立即修正。

### T-4 devtools 安全面（gateway+recorder+actuator，10 条 Major）
- 会话劫持：`DevToolsSessionManager.java:94-95` 客户端指定 sessionId 重复 attach 直接返回他人会话（gw-F01）。
- 身份可伪造：attach 消息体 params 被当作「握手头」传给 `IUserContextExtractor`（gw-F02），javadoc 与实现不符。
- 拦截面全局共享：任意 DEBUG 会话可 continue 他人帧、注册 URL 阻塞他人请求线程、注册表无界（gw-F03）。
- `record.*` SPI 不含调用者身份，export `bundleDir` 透传 → 任意目录写（gw-F04 + rec-F03）。
- `RecordingSessionManager`：stop/abort 路径永不回收计数与会话表 → 8 次 stop 后永久 TOO_MANY_SESSIONS、内存无界（rec-F02）。
- 录制数据未脱敏：GraphQL query/variables/response 原样落盘，manifest 却声明 `backendApplied=true`（rec-F04）；`LiveRecordingSession.metadata` 跨线程读写（rec-F05）。
- actuator `model` 端点黑名单可读 `application.yaml`/`*-datasource.beans.xml`，`redactText` 对独立值行/PEM/.env 无效（act-F01）；VFS/beans 返回物理路径未脱敏（act-F02）。
- 建议：会话归属校验进 SPI 签名；路径白名单（导出目录 + 模型读取白名单替代黑名单）；脱敏契约与 manifest 一致化；会话表生命周期测试。

### T-5 nop-stream 正确性（9 条 Major）
- IR 装配未调 `forSubtaskIndex`（`StreamJobBuilder.java:322,376`）→ Kafka/Debezium source 并行 >1 时各 subtask 消费全部分区（重复数据）（sc1-F01）。
- `JdbcClusterRegistry.java:441-453`：存量库升级 `ADD COLUMN IF NOT EXISTS` 永不执行（MySQL 亦不支持，异常被 DEBUG 吞）→ 升级即坏（rt-F01）。
- `RemoteInputChannel.java`：整文件被反编译产物覆盖（rt-F02，流程问题）；checkpoint 消费游标偏小 → 恢复重复回放（rt-F03）。
- `SupervisionLoop.java:846-847`：IR provider-held 顶点区域重启 `get(0)` 抛 IOOBE（rt-F04）。
- flow：join left/right 按 stream id 排序与声明序不一致 → LEFT join/超时语义静默互换（flow-F01）；`<sqlTransform>` 遍历 detached 节点恒抛错（flow-F02）；javadoc「不改输入」但原地改写共享 IR（flow-F03）；`StreamModelNormalizer` ~50 处 JDK 异常 + 中英混排（flow-F04）；ISqlStreamCompiler SPI 删抽象方法（flow-F05）。
- STRICT_EXACTLY_ONCE 判定双份 SSOT 漂移（rt-F05）。
- 建议：source provider 统一走 `operator.provider()`；升级迁移脚本 + 方言测试；禁止反编译产物入库（审查门）；IR join 语义用声明序测试钉死。

### T-6 nop-code 查询面（12 条 Major，集中于 nop-code-service）
- `limit<=0` 绕过硬上限全量返回、`getGraphGaps` 无 limit、`getTraceImpact` 静默截断 1 万节点；游标按边取按节点推进丢边；`resolveUnresolvedRefs` N+1 且每次增量空跑；`deleteIndex` 不清新表残留跨代；`CodeIndexExporter` 单例可变实例字段并发错乱；导出全量入内存且按字符数判大小；索引「先清后建」失败不回滚变空图；增量 layerPriority 漂移；`getUnresolvedRefs`/`getDataFlows` 缺 `checkReadAccess`（越权）；两个 EdgeExtractor 伪边/指纹漂移。
- 分析器（nop-code-dao-api-core 3 条 Major）：并行扫描 fileCount 恒 0 绕过上限；`resetFlowState` 清类级 fieldNames → FIELD 类边缘永不产生；JDK 类型一律登记 PENDING 污染 unresolved 表。
- 建议：统一查询上限/分页契约；导出与索引重建走事务；权限检查补齐；分析器状态机回归测试。

### T-7 kernel/observability（5 条 Major）
- baggage 兜底分支全放行（白名单/上限契约失效，`OtelTraceFacade.java:316-341`）；OTLP 用 SimpleSpanProcessor 业务线程同步导出 + provider/exporter 从不 shutdown；SpanSummaryBuffer 属性取值带包装前缀（moduleId 等全部失真，无单测）；`TraceIdIndexProvider` 裸 IllegalStateException + 非原子注册；no-op/装饰热路径分配与 SecureRandom 开销。
- 建议：baggage 分支行为测试；BatchSpanProcessor + 生命周期 shutdown；SpanSummaryBuffer 加序列化快照测试。

### T-8 数据/报表/git 工具（5 条 Major）
- `DBMessageService.deadLetter`：PG 上幂等分支不可达 + 事务 aborted → 毒消息永久 PENDING（正是该提交声称修复的缺陷；H2 回归掩盖）（ai-F01）。
- `NopReportResultCache.keyLocks` 无界增长（用户可控键，慢性泄漏）（fm-F01）。
- nop-git：`add '<glob>'` 静默不暂存；`mv` 可把文件移出仓库且非原子；`worktree add` 无 `-b` 挂到主 worktree 当前分支（非法状态）（git-F02/03/04）；CLI 兜底 catch 缺失打堆栈（git-F05）。
- 建议：DLQ 按方言写幂等 + PG 回归；keyLocks 上限/过期；nop-git pathspec/边界语义与原生对齐并逐条实测。

### T-9 docs-for-ai SSOT 残留（3 条 Major）
- 时间演化残留：`incremental-build.md`（2026-11-21×3）、e2e 两文档（2026-12-18×3）、`model-first-development.md:612,661`、`project-context.md:12`。
- 审计工单编号残留：R4-16/17/18/32、2.x-Cx-xxx、P1-2.6/3.1/4.2 等散布 6 个 core-guide。
- 事实矛盾：`source-anchors.md` 重复锚点 ID `CODEINDEX-RT-003`、STRM-002 指纹版本 `ir-fp-2` vs 代码 `ir-fp-4`；`nop-stream-user-guide.md` 声称 sqlTransform 只能走 legacy（代码已收口，E2E 在案）；JDK 口径 25 vs 21 矛盾（invariant-guards/bootstrap-new-application）；EchartsEngine.configureTimeout 锚点已删仍被引用。
- 建议：集中跑一次 H2 清理 + `scan-doc-redundancy.mjs --update` 收缩基线；给 scan 增加「docs-for-ai 新增行日期/plan-ID 模式」检测门。

## 5. 其他值得注意的 Minor（抽样）

- API 兼容性：本月至少 5 处 SPI/公共签名删除或变更（ISqlStreamCompiler、IWorkflowStore default 方法、RocksDBStateBackend.getShardCount、cep TimerService、CachedSchema record 元数）——仓内已同步，但外部实现/二进制依赖会破坏；建议「删公共 API」在 CHANGELOG/升级注意中显式登记。
- `StreamTopicNaming.TOPIC_PREFIX` 改为 `nop-stream.data` 属线上不兼容，无迁移说明。
- `_gen/_NopCodeFile.java:756` 生成模板泄漏 `{rel.keyProp}` 字面量（模板缺陷）。
- 空 catch 35 处新增（多为有意 ignore，但建议统一 `LOG.debug` 或注释）。
- 多个新模块错误处理仍用 `IllegalStateException`/`IllegalArgumentException` 表达业务失败（recorder、gateway、stream 装配层、actuator cursor 等）。
- 完整清单见 `findings/*.md`（每条含 file:line 证据与修复建议）。

## 6. 修复优先级建议

| 优先级 | 内容 |
|---|---|
| P0（立即） | B-1 git 守卫绕过；T-1 scope 跨线程（3 处）；T-2 两处死配置；T-4 会话劫持/身份伪造/任意目录写；T-3 中看门狗误杀与 JsonIn 多文档 |
| P1（本周） | T-3 其余假绿路径；T-5 流引擎正确性（forSubtaskIndex、JdbcClusterRegistry 升级、SupervisionLoop）；T-8 DLQ PG；T-7 baggage/OTLP；T-6 权限检查与 limit 契约 |
| P2（批量） | Minor 169 条按模块分派；docs SSOT 清理（含基线收缩）；SPI 兼容性登记 |

## 7. 遗留与不确定性

- 少数标注「待确认」的项（约 8 条，如 argfile `\\` 转义、跨 JVM JobGraph 序列化、`db.statement` 脱敏、并行 tree-sitter 线程安全）已在各 findings 文件给出确认方法，未计入 Major。
- diff HTML 导出（`_tmp/review-2026-12-20/html/index.html`）为临时产物，未入库；如需长期保存请移入 `ai-dev/audits/evidence/` 并缩减体积。

## 8. 审查执行记录

- 23 个批次 findings 原文：本目录 `findings/`（批次级统计与「已核对无问题项」均在各文件内）。
- 严重级别口径：Blocker=编译失败/数据损坏/可直接利用的安全漏洞/核心功能破坏；Major=明确缺陷、硬性约定违反、安全隐患、文档与代码矛盾；Minor/Nit 见指南。
