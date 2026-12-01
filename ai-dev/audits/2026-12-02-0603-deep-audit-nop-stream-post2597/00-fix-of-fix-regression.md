# 维度 00：修复批次回归审计（fix-of-fix）— plan 2597 Phase 1~4 落地批

- **审计日期**: 2026-12-02
- **审计对象**: `nop-stream/` 2026-11-30 以来全部提交，重点为 2597 修复批次 `675cfa9832`..`2cd064f231`（14 个提交：9 行为性修复 + 2 测试 + 1 治理重构 + 2 治理/测试基建）
- **方法**: 全部结论基于 live code `git show` / grep 证据；行为性 hunk 全量审查；修复覆盖面按配置面/部署形态/恢复路径/对称方法枚举；变异式推演逐修复回答"回退修复配套测试是否必红"。本维度唯一例外读取了 `ai-dev/plans/2597-*.md` 与 `audits/2026-12-01-0436-*/summary.md`（仅用于提交清单），其余历史审计/bug 记录未读。
- **全部条目复核状态: 未复核**

## 提交分类

| 提交 | 类别 |
|---|---|
| 675cfa9832 (AR-1+AR-8b), 2da9b7b520 (AR-7ii), 2b2e6ac6a6 (AR-2), 7263a2aed3 (AR-3), c423476eb1 (AR-4+13e), a9baa0c6ef (AR-5a), 8d51393b4c (AR-11), 41f63a67aa (AR-12), 8e4cb37695 (AR-9), e7fba298f9 (AR-10), 2cd064f231 (AR-7i) | 行为性修复（全量 hunk 审查） |
| 1a6b8b5907 (16-01), d0b6f2df20 (duckdb 测试基建) | 测试 |
| 9650b68844 (MAINT-CLI) | 治理重构（行为保持声明已抽查） |

治理行为保持抽查（9650b68844）：(1) 3 个 CLI 类迁至 `io.nop.stream.flow.maintain`，全仓 grep 旧包名 0 引用；(2) runtime main 对 flow 的引用仅剩注释与 fail-fast 指引字符串，无 `import io.nop.stream.flow`；(3) runtime pom flow 依赖 scope=test 落地。0 引用与语义不变成立。

---

## 发现

### [REG-1] AR-4(c) let 绑定改造漏改 GROUP BY key 表达式装配点——计算型 GROUP BY 键从可编译变为编译失败（修复引入的回归）

**文件**: `nop-stream/nop-stream-sql/src/main/java/io/nop/stream/sql/compile/StreamSqlCompiler.java:1069`、`SqlScalarXplPrinter.java:106`

**证据**（keyXplExprs 装配点，无 drainBindings / 无 import 提升）：
```java
// StreamSqlCompiler.java:1068-1071
grouped.keySqlTexts.add(text);
grouped.keyXplExprs.add(new SqlScalarXplPrinter(singleInputResolver(), null)
        .print(item.getExpr()));
```
```java
// StreamSqlCompiler.java:1309-1314 — keyBy 直接吃裸 print 输出
private static String keyExprText(List<String> keyExprs) {
    if (keyExprs.size() == 1) {
        return keyExprs.get(0);
    }
    return "[" + String.join(", ", keyExprs) + "]";
}
```
```java
// IrStreamLauncher.java:268-269 — keyExpr 以“简单表达式”编译
IEvalAction action = XLang.newCompileTool().allowUnregisteredScopeVar(true)
        .compileSimpleExpr(null, keyExpr);
```
而 AR-4(c) 之后所有 3VL/算术/CASE/BETWEEN/IN 发射器（`SqlScalarXplPrinter` 行 172/246-258/292-320/351-365）都改为先 `bind()` 产出 `let __eN = ...;` 语句再引用局部名。

**严重程度**: P1
**现状**: WHERE/HAVING/JOIN WHERE/projection 四个装配点都加了 `assembleScalarBody`/`drainBindings`（行 778-781、1156-1158、1185-1187、1245），唯独 GROUP BY key 路径（行 1069）保持裸 `print(...)`。
**风险**: 修复前 `GROUP BY amount % 10`、`GROUP BY CASE ...`、`GROUP BY -x` 等计算键生成纯表达式文本可编译；修复后同一 SQL 的 keyExpr 变成含 `let` 语句的文本，经 `compileSimpleExpr` 编译必然失败——AR-4 修复"让更多 SQL 能编译"的同时让另一族 SQL 从能编译变成不能编译（修复引入的功能回归，fail-loud 不丢数）。附带（非本回归、修复前已存在）：该路径也从不提升 `requiredImports`，`GROUP BY CAST(x AS BIGINT)` 的 import 同样丢失。
**建议**: key 路径复用 `assembleScalarBody`（或在 keyBy 消费端支持语句体 + import 前置），并为 `GROUP BY` 计算键补回归钉。
**信心水平**: 高（静态链路完整闭合：print→keyExprText→keyBy keyExpr→compileSimpleExpr；未运行动态编译验证）
**误报排除**: 确认 `SqlColumnName`/字面量分支不走 `bind()`（纯列名 GROUP BY 不受影响），故缺陷面限于计算键；已排除 keyExprText 之外存在其他装配层的可能（grep `keyXplExprs` 全部消费点仅行 621/1309）。
**复核状态**: 未复核

### [REG-2] AR-10 reportCommitFailure 每次失败报告都永久注册一个合成 participant——无去重、无移除，重复失败线性放大每个后续 checkpoint 的全作业通知扇出

**文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/coordinator/JobCoordinator.java:1572`、`checkpoint/CheckpointCoordinator.java:325,482`

**证据**：
```java
// JobCoordinator.java:1572-1575 (AR-10 新增)
checkpointCoordinator.addParticipant(new io.nop.stream.core.checkpoint.participant.CheckpointParticipant() {
    ...
    public void finishCommit(long epochId, boolean success) {
        ...
        rpc.notifyCheckpointCompleteForJob(jobId, epochId, epoch); // 对 job 全部 assigned node 扇出
```
```java
// CheckpointCoordinator.java:325,482-484
private final List<CheckpointParticipant> participants = new CopyOnWriteArrayList<>();
public void addParticipant(CheckpointParticipant participant) {
    participants.add(participant);   // 无 key、无去重、无按 epoch 失效
}
```
`RunningTask.forwardCommitFailure`（RunningTask.java:356-370）对每次 `finishCommit` 失败都调用一次 `reportCommitFailure`；对照 JobCoordinator.java:1482 的既有 distributed commit forwarder 是**每作业注册一次**。

**严重程度**: P1
**现状**: 重试成功后 `failedCommitParticipants` 条目会被清掉（CheckpointCoordinator.java:1995-2012），但 AR-10 合成 participant 本体永留在 `participants`——每个后续 epoch 的 `notifyParticipantsFinishCommit`/abort 循环（行 1915、1524）都会对它再走一遍全作业 `notifyCheckpointCompleteForJob` 扇出。
**风险**: 外部写持续故障的场景（恰是 AR-10 针对的场景）下，每次失败追加一个 participant；N 次失败后每个 checkpoint 完成要做 N+1 次冗余全作业通知扇出（RPC 放大），participant 列表无界增长（长生命周期作业内存泄漏）。扇出本身靠 sink 幂等保安全，不损坏正确性，但放大面与泄漏面真实存在。
**建议**: reportCommitFailure 按 (jobId, checkpointId) 幂等——复用单一常驻 participant + failedCommitParticipants 去重，或重试成功后 `removeParticipant`。
**信心水平**: 高（数据结构与应用路径均为静态可见；未动态验证扇出次数）
**误报排除**: 已确认 1482 的 forwarder 是一次性注册（对照面），排除了"每个 epoch 本来就该注册一个"的可能；已确认 `retryFailedCommits` 清理不触及 `participants` 列表。
**复核状态**: 未复核

### [REG-3] AR-5(a1) 消息队列反序列化过滤的 ObjectInputFilter 以 `*` 收尾（allow-all），类级白名单仅由 resolveClass 单层承载；动态代理描述符绕过 resolveClass，注释宣称的"显式拒绝动态代理"路径对真实 proxy 不生效

**文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/PollingJdbcMessageService.java:660-667,634-657`

**证据**：
```java
private static ObjectInputFilter queueDeserLimits() {
    return ObjectInputFilter.Config.createFilter(
            "maxdepth=64;maxrefs=4096;maxbytes=8388608;"
                    + "io.nop.**;java.lang.**;java.util.**;java.time.**;java.math.**;"
                    + "java.io.**;*");   // 末尾 * = 其余类一律 ALLOWED
}
```
```java
// 注释宣称的防线：rejectIfNotAllowed 中
if (className.startsWith("java.lang.reflect.")) {
    throw new java.io.InvalidClassException(className,
            "java.lang.reflect.* is never allowed on the message queue (AR-5a1)");
}
```
但动态代理的类描述符走 `ObjectInputStream.resolveProxyClass`（未被覆写），`resolveClass` 的反射包拒绝分支对 proxy 描述符本身不会触发。

**严重程度**: P2
**现状**: 常规 gadget 链所需的非白名单类仍会被 `rejectIfNotAllowed` 拒绝，RCE 主面（AR-5a1 P0 裁定面）确实闭合；但 filter 自身退化为纯资源上限，类门禁单层化、且 proxy 入口的防御与 javadoc 宣称不符。
**风险**: 纵深防御弱于提交信息与 javadoc 的声明；未来若有人"简化"掉 resolveClass 覆写，filter 不会兜底。JDK 新增的可序列化 proxy 相关面不受控。
**建议**: `queueDeserLimits` 去掉尾部 `*`（改为白名单本体），并覆写 `resolveProxyClass` 拒绝或限接口集。
**信心水平**: 中高（JEP 290 语义与 resolveProxyClass 绕过为标准行为；未动态注入 proxy 载荷验证）
**误报排除**: 已确认 `StreamDeserializationFilter`（core，CEP 状态面）是另一套 filter，其数组/反射处理独立且不含尾部 `*`；本条不涉及该实现。
**复核状态**: 未复核

### [REG-4] AR-2 三个 scoped 方法对 jobId=null 的处理不对称——updateFencingTokenForJob 会对 ConcurrentHashMap null key 抛 NPE，而非回退 legacy 行为

**文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/taskmanager/TaskManager.java:1441-1446,1184-1187,1281-1284`

**证据**：
```java
// TaskManager.java:1441-1446 — 无 null 守卫
public void updateFencingTokenForJob(String jobId, long fencingEpoch) {
    // ...
    AtomicLong scope = jobFencingEpochs.computeIfAbsent(jobId, k -> new AtomicLong(0L));
```
```java
// 同类 scoped 方法均有守卫：
public void triggerCheckpointForJob(String jobId, ...) {
    if (jobId == null) { triggerCheckpoint(barrier, fencingEpoch); return; }
```
`jobFencingEpochs` 声明为 `ConcurrentHashMap`（行 266），`computeIfAbsent(null, ...)` 按 Map 契约抛 NPE。

**严重程度**: P2
**现状**: 当前仓内 5 处协调器调用点（JobCoordinator.java:693/1046/1519/1597/2252、Embedded/RpcDistributedExecutor:212/287）的 jobId 均非 null，现行路径不触发。
**风险**: 接口 default 方法是公开契约（javadoc 明确"default 委托 legacy 保证 test doubles 兼容"）；任何 jobId 为 null 的调用方（legacy 单作业嵌入、测试替身走 default 之外的直接 TM 调用）会在推进 fencing token 这一控制面关键操作上得到 NPE 而非 legacy 语义——恰是 fence 旋转失败要避免的"半途异常"形态。
**建议**: `updateFencingTokenForJob` 开头补 `if (jobId == null) { updateFencingToken(fencingEpoch); return; }`，与兄弟方法对齐。
**信心水平**: 高（NPE 为 JDK 契约行为）
**误报排除**: 已 grep 全部调用点确认当前无 null jobId 实参，故为契约/健壮性缺陷而非现行故障。
**复核状态**: 未复核

### [REG-5] AR-11 resolveEpochForAttach 的兜底分支可落到更晚 epoch——与修复目标相反的挂载形态在"attach 时目标 epoch 已不在 inFlight"交错下残留

**文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/CheckpointBarrierTracker.java:470-478`

**证据**：
```java
private EpochAckState resolveEpochForAttach(long checkpointId) {
    EpochAckState exact = inFlight.get(checkpointId);
    if (exact != null) {
        return exact;
    }
    ...
    if (best != null) {          // ≤ checkpointId 的最新条目
        return best;
    }
    return mostRecentInFlight(); // 无更早条目时 → 可能是 LATER epoch
}
```
javadoc 声称兜底仅服务"single-epoch legacy flows"，但 `mostRecentInFlight()` 在 maxConcurrent>1 且仅存在更晚 epoch（如 N 尚未 triggerCheckpoint 而 N+1 已登记、或 N 已完成出队）时返回 N+1。

**严重程度**: P2
**现状**: 主路径（barrier 读取时 attach，tracker 已注册同 id epoch）为 exact 命中，正常序列不受影响；当前生产调用序列下较难触达兜底第三分支。
**风险**: 与被修缺陷同形（N 的切点挂到 N+1）：恢复时 N 退化全量重放 / N+1 被过期切点污染。修复自身在注释里断言"绝不落到更晚 epoch"，但代码末行与之矛盾。
**建议**: 第三分支删除或改为 fail-fast/WARN（无 ≤ checkpointId 条目时说明 tracker 状态与 attach 序列已经错位，静默挂到更晚 epoch 是错的）。
**信心水平**: 中高（交错序列未动态复现；语义矛盾为静态事实）
**误报排除**: 已确认 `StreamTaskInvokable` 的 attach 在 `processBarrier` 之前且同 id triggerCheckpoint 先于 barrier 读取到达（CheckpointBarrierTracker trigger/offerBarrier 路径），故 exact 命中是常态——本条限定为兜底分支残留。
**复核状态**: 未复核

### [REG-6] AR-10/AR-9 修复零配套测试、AR-7(i) 零配套测试、AR-5 回归钉缺位（plan 项未勾）——保护力缺口

**文件（修复本体）**: `JobCoordinator.java:1551-1610`（reportCommitFailure）、`RunningTask.java:356-370`、`SourceHeadOperator.java`（新接口）+ `StreamTaskInvokable.java:481/883/911/1075`

**证据**：
- `git show e7fba298f9 --stat`：4 文件全部为 main 源码，无测试；全 test 目录 grep `reportCommitFailure|forwardCommitFailure` 0 命中。
- `git show 2cd064f231 --stat`：6 文件全部 main 源码；test 目录 grep `SourceHeadOperator` 0 命中——FLIP-27 reader EOS 发 MAX_WATERMARK 这一裁定 P1 行为无任何钉。
- `ai-dev/plans/2597-*.md` Phase 3/4 checklist：`AR-5 回归钉：恶意序列化载荷被拒…` 未勾；`各项回归测试：…restore 异常冷启动拒绝` 未勾；Phase 3 Exit Criteria（端到端执行面、安全钉回退必红、owner doc 同步）全部未勾，Phase 3 Status 仍为 `in progress`。

**严重程度**: P2（AR-10/AR-7i 属 P1 修复无钉；AR-5 属安全修复无钉；合并非当前错误行为故不评 P1）
**现状**: 行为修复已落地但保护缺位；与本审计任务前提"Phase 1~4 修复已落地"存在出入（Phase 3 未完成、Phase 4 回归测试项未勾）。
**风险**: 后续重构回退 AR-10/AR-7(i)/AR-5 任何一处，CI 全绿；AR-5 安全面（RCE 修复）无防回归屏障尤为突出。
**建议**: 按变异标准补三组钉：恶意序列化载荷被拒断言；reader 源 EOS 断言收到 MAX_WATERMARK；RunningTask 注入 commit 失败断言 coordinator 注册重试。
**信心水平**: 高（文件清单与 grep 为直接证据）
**误报排除**: 已确认这些测试不在本提交内也未被其他后续提交补齐（`--since=2026-11-30 -- nop-stream` 全列表核对）。
**复核状态**: 未复核

### [REG-7] AR-2 遗留：TaskManager "not running" 拒绝路径仍向协调器上报进程全局 epoch，scoped 作业的 assignment 失败报告会携带错误 token

**文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/taskmanager/TaskManager.java:684`

**证据**：
```java
public void receiveAssignment(TaskAssignment assignment) {
    if (!running) {
        LOG.warn("TaskManager {} not running, rejecting assignment", nodeId);
        reportAssignmentFailure(assignment, currentFencingEpoch.get(),   // 全局 epoch
                new StreamException(ERR_STREAM_INVALID_STATE)...);
        return;
    }
    ...
    long activeEpoch = epochScopeFor(assignment.getJobId()).get();       // 下方已按 job 域解析
```
**严重程度**: P3
**现状**: scoped 作业在该分支上报的 fencingEpoch 是全局值；协调器侧若按 job 域校验会视为 mismatch。TM 已 not running，报告仅诊断用途，影响有限。
**风险**: scoped 作业的 assignment 失败可观测性失真（可能被协调器当 stale 丢弃）。
**建议**: 改为 `epochScopeFor(assignment.getJobId()).get()`，与同方法下方门禁对齐。
**信心水平**: 高
**误报排除**: 已核对其余 reportAssignmentFailure 调用点（703/713/769/806）传 `assignment.getFencingEpoch()`，仅 684 一处用全局值。
**复核状态**: 未复核

### [REG-8] AR-7(i) invokeSource 对 reader 新增 `getOutput() != null` 前置门——旧 reader 路径无条件 run()，null-output reader 现在被静默跳过（含 finish/MAX_WATERMARK 一并跳过）

**文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/task/StreamTaskInvokable.java:883-890`

**证据**：
```java
if (head instanceof SourceHeadOperator) {
    SourceHeadOperator<?> sourceOp = (SourceHeadOperator<?>) head;
    if (sourceOp instanceof AbstractStreamOperator
            && ((AbstractStreamOperator<?>) sourceOp).getOutput() != null) {
        try {
            sourceOp.runSource();
        ...
```
改造前 reader 分支为 `readerOp.run()` 无 output 条件（旧代码见提交 2cd064f231 diff 删除段）。

**严重程度**: P3
**现状**: 链式拓扑中 head operator 均有 output，现网难触发；`SourceReaderOperator extends AbstractStreamOperator`，instanceof 门恒真。
**风险**: 任何无 output 的独立 reader 用法（嵌入测试、未来 headless reader）将静默不运行且不 finish——EOS 语义被跳过且无告警。
**建议**: reader 分支去掉 output 门或加 else WARN。
**信心水平**: 中高（行为差异为 diff 直接对比；未构造 null-output 场景动态验证）
**误报排除**: 已确认 output 门来自旧 StreamSourceOperator 分支的语义（run 需要输出通道），合并进统一分支时对 reader 是新增约束。
**复核状态**: 未复核

### [REG-9] AR-3(a) 目录隔离锚定在"工厂实例"上——slot 0 复用裸 dbPath，崩溃残留 LOCK 仍会在同路径二次 open 时撞锁；stale inst-N 目录无清理

**文件**: `nop-stream/nop-stream-rocksdb/src/main/java/io/nop/stream/rocksdb/RocksDBStateBackend.java:118-130`

**证据**：
```java
int slot = backendCounter.getAndIncrement();
String instancePath = slot == 0 ? dbPath : dbPath + "/inst-" + slot;
```
隔离仅在同一 factory 实例内成立（`backendCounter` 为实例字段）。LOCAL 形态下各 subtask 共享同一 `CheckpointConfig.getStateBackend()` 实例（TaskCheckpointWiring.java:172 单点取用），进程内成立；REMOTE 形态本就走 MemoryStateBackend（RemoteTaskDeploySupport.java:386-394 javadoc 自认，AR-3(b) 已 Deferred）。

**严重程度**: P3
**现状**: 修复在其实际适用面（LOCAL 进程内）成立；但 (1) slot 0 恒用裸 dbPath——同一 JVM 内前一个作业异常退出未 close 后端时，LOCK 文件仍被持有，新作业第一个 keyed 后端在同一 dbPath open 失败（原 AR-3 场景在 crash-after-crash 序列下残留）；(2) 反复部署累积 `inst-N` 目录无回收。
**风险**: 故障恢复链（kill -9 后快速重启作业）下原 P0 症状低概率复发；磁盘缓慢累积。
**建议**: 所有 slot 一律派生子目录（含 slot 0）；open 失败 typed 错误中提示残留 LOCK 处置；作业停止时清理派生目录。
**信心水平**: 中高（LOCAL 共享实例为静态接线证据；crash 残留 LOCK 行为是 RocksDB 标准行为，未动态复现）
**误报排除**: 已确认无其他 `new RocksDBStateBackend` 生产调用点绕过共享实例（grep 全仓仅 rocksdb 模块内构造）；REMOTE 走 Memory 与本修复无关。
**复核状态**: 未复核

### [REG-10] AR-12 counter 播种回退将所有 INSERT 异常一律当作良性唯一键冲突吞掉（debug 级）

**文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/cluster/JdbcLeaderElector.java:418-437`

**证据**：
```java
try {
    jdbcTemplate.executeUpdate(seed);
} catch (Exception dup) {
    LOG.debug("nop.stream.leader-elector.advance-counter-seed-dup: clusterId={}",
            getClusterId());   // 表缺失/权限/方言错误同样被吞
}
```
**严重程度**: P3
**现状**: 播种失败的真实 DB 故障（表未建、权限、SQL 方言）与并发唯一键冲突不可区分，前者仅留 debug 日志。
**风险**: 存量升级路径上播种持续静默失败时，fencing 回退面（AR-12 原缺陷）未被消除且不可观测。
**建议**: 判别唯一键冲突 SQLState（如 `23xxx`）再降级 debug，其余 WARN。
**信心水平**: 高
**误报排除**: 外层 catch 亦为 WARN 非致命（行 439-445），本条仅针对可观测性降级，不改变判定结构。
**复核状态**: 未复核

---

## 修复配套测试保护力矩阵（变异式推演）

判定口径：**强** = 回退修复该测试必红（断言行为差异本身）；**弱** = 必红但断言镜像新实现常量（重实现即失效）；**无** = 无配套测试。

| 修复 | 配套测试 | 变异结论 | 备注 |
|---|---|---|---|
| AR-1 unaligned 只读快照 | TestUnalignedSwitchDataLossRegression（新）+ 4 个旧钉改写 | **强**（新钉）/ 旧钉 = 弱（镜像新语义，作契约钉） | 提交含 job-55 变异证据；对齐通道捕获空→恢复重放语义有行为断言 |
| AR-8(b) Kafka fence 栅栏 | saveStateFencesStaleBarrierAfterRestore | **强** | 断言 stale barrier 不提交/不推高水位 |
| AR-7(ii) EOS 顺序 | late-tail flush 回归钉 + 2 旧钉重写 | **强**（新钉）/ 旧钉弱 | job-61 变异证据 |
| AR-2 per-job fencing | TestPerJobFencingIsolation ×5 | **强** | 覆盖共存/隔离/CAS 单调/stale 拒收；未覆盖 REG-4 的 null jobId 变异 |
| AR-3 目录隔离 + 增量默认翻转 | TestBackendDirectoryIsolation ×2 | **强**（同工厂双开后端同时 open）/ 第二钉弱-中 | 未覆盖"跨工厂实例/崩溃残留 LOCK"变异（REG-9 面） |
| AR-4 + AR-13e | TestSqlWhereCompilationRegression ×3 | **强**（WHERE/HAVING/JOIN/线性规模）| 断言生成物形态（`let __e`）+ 编译合法性，非镜像常量；**GROUP BY 键路径零覆盖 → REG-1 无屏障**；执行面 E2E 未补（plan 未勾） |
| AR-5(a) 反序列化白名单 | **无** | **无** | plan"AR-5 回归钉"未勾；安全修复裸奔（REG-6） |
| AR-11 epoch 精确挂载 | TestBarrierTrackerEpochScopedAttach ×2 | **强** | 反射读内部态但断言的是 AR-11 不变量本身；未覆盖 REG-5 第三分支变异 |
| AR-12 lease epoch CAS + 播种 | TestJdbcLeaderElectorLeaseEpochCas ×2 | **强** | 真 H2、断言行数/值，非镜像；未覆盖播种吞异常变异（REG-10 面） |
| AR-9 终态状态机 | TestJobCoordinatorTerminationMatrix 更新 | **中强** | FINISHED/isTerminal/failJob 清理有行为断言；InterruptedException→failJob 分支未见专门钉 |
| AR-10 fail-loud + commit 失败回传 | **无** | **无** | REG-6 |
| AR-7(i) SourceHeadOperator | **无** | **无** | reader EOS MAX_WATERMARK 无钉（REG-6） |
| MAINT-CLI（治理） | 3 个随迁测试 | 行为保持 | git mv + import 改动，测试随迁即验证 |

---

## 检查范围与零发现说明

- 逐提交覆盖：`675cfa9832`、`2da9b7b520`、`2b2e6ac6a6`、`7263a2aed3`、`c423476eb1`、`a9baa0c6ef`、`8d51393b4c`、`41f63a67aa`、`8e4cb37695`、`e7fba298f9`、`2cd064f231` 行为 hunk 全量审查；`9650b68844` 治理抽查 3 项通过；`1a6b8b5907`、`d0b6f2df20` 测试类浏览。
- 覆盖面枚举结论：AR-1 恢复路径（ChannelState 注入 + 2PC ledger 幂等）与两通道形态（local/remote）均覆盖；AR-2 部署形态（Embedded/Rpc/JobCoordinator 5 处调用点）全覆盖，CheckpointAckSender 单路径无漏改；AR-11 legacy 方法无生产调用方残留；AR-7(i) 全仓 `instanceof` 枚举后 CheckpointBarrierTracker/CheckpointPlanBuilder/GraphModelCheckpointExecutor 已双覆盖。
- 未覆盖声明：纯静态审查，未运行变异测试（各"强"判定基于断言语义推演 + 提交内变异证据引用）；AR-9 stop()/failJob 并发交错、AR-10 重试收敛时间线未动态推演。
