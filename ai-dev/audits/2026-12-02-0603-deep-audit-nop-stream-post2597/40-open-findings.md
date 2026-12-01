# 开放式对抗审查（post-2597）：nop-stream

- 审计日期: 2026-12-02
- 审计对象: plan 2597 Phase 1–4 修复落地后的 nop-stream（8 条 P0 + 4 条 P1 已修复提交 675cfa9832 / 7263a2aed3 / 2b2e6ac6a6 / a9baa0c6ef / c423476eb1 / 9650b68844 / 41f63a67aa / 8e4cb37695 / e7fba298f9 / 8d51393b4c / 2cd064f231）
- 审计焦点: **修复本身是否引入新缺陷 / 修复声明是否虚假闭合 / 前轮审计自认盲区**（flow 双路径、CEP SharedBuffer、format-avro、FileTwoPhaseCommitSink 已抽查未见新 P0/P1）
- 与历史审计去重: 前轮（2026-12-01-0436）AR-1~13 的原始缺陷面不再重复报告；本报告全部是**修复后仍存在或由修复新引入**的问题。

---

### [AR-1] AR-7(i) 修复自身引入 ClassCastException：SKIP_GAP 校验路径把 SourceReaderOperator 强转为 StreamSourceOperator

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/execution/GraphModelCheckpointExecutor.java:993-1005`
- **证据片段**:
  ```java
  // AR-7(i): SourceReaderOperator counts as a source head too —
  // SKIP_GAP must be validated against it, not silently skipped ...
  if (!(op instanceof StreamSourceOperator) && !(op instanceof SourceReaderOperator)) {
      continue;
  }
  SourceFunction<?> sourceFunction = ((StreamSourceOperator<?>) op).getSourceFunction();
  ```
- **严重程度**: P1
- **现状**: 2cd064f231 把 SourceReaderOperator 纳入 SKIP_GAP 校验（消除"静默跳过"），但下一行直接 `(StreamSourceOperator<?>) op` 强转。SourceReaderOperator 与 StreamSourceOperator 无继承关系（commit message 自述），凡 FLIP-27 源作业 + `suspendDataPolicy=SKIP_GAP` 触发 suspend/resubmission，此处必然抛裸 ClassCastException——既不是修复者预期的 `SKIP_GAP_UNSUPPORTED_SOURCE` typed 错误，也不是合法的 seek/no-op 路径。编译期不可见（cast 在运行期），现有测试（nop-ib check job-146 全绿）未覆盖 reader + SKIP_GAP 组合，属"组件绿、组合崩"模式的复发。
- **风险**: 任何使用 FLIP-27 源（如 FileSource）且声明 SKIP_GAP 的作业在 suspend 时崩溃，错误类型无 ErrorCode，违背 error-handling 两级契约。
- **建议**: 按 `op instanceof` 分派取源句柄（reader 路径走其自身的 offset/seek 语义或显式抛 `SKIP_GAP_UNSUPPORTED_SOURCE`）；补一个 reader+SKIP_GAP 回归钉。
- **信心水平**: 确定
- **发现来源视角**: 修复回归审查（diff 审读）

### [AR-2] SourceReaderOperator.progressMarker 是只写字段——AR-7(i) 的"liveness 接线"声明为虚假闭合

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/SourceReaderOperator.java:167-177`
- **证据片段**:
  ```java
  @Override
  public void setProgressMarker(Runnable progressMarker) {
      // honored for SourceReaderOperator too: per-record progress now feeds
      // the liveness channel (pre-fix: marker was never wired for this class).
      this.progressMarker = progressMarker;
  }
  private volatile Runnable progressMarker;
  ```
- **严重程度**: P2
- **现状**: `setProgressMarker` 写入的字段在类内**零处读取**（grep 仅 setter 与声明）。StreamTaskInvokable 现在对 reader 调用 `setProgressMarker(taskMetrics...)`，看起来接线成功，但 reader 的逐记录 progress 实际从未被消费——commit 声称的"per-record progress now feeds the liveness channel"不成立。与 AR-7(i) 修复声明（"progress-marker injection"已闭合）矛盾：接线点闭合、消费点缺失，属典型的"虚假关闭"。
- **风险**: FLIP-27 源在批处理.emission 慢/停时 liveness 判定与旧版相同（无改善），后续维护者会误信该通道已生效而不再排查 stall 误杀/漏报。
- **建议**: 在 SourceReaderOperator.run()/pollNext 循环中按批调用 `progressMarker.run()`（对齐 StreamSourceOperator 的消费点），或删掉 setter 与字段并修正注释，避免死代码伪装成契约。
- **信心水平**: 确定
- **发现来源视角**: 死代码清道夫 + 修复声明核对

### [AR-3] AR-11 epoch 精确挂载的兜底分支可把切点挂到**更晚** epoch——违反其自述不变量

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/CheckpointBarrierTracker.java:466-484`
- **证据片段**:
  ```java
  private EpochAckState resolveEpochForAttach(long checkpointId) {
      EpochAckState exact = inFlight.get(checkpointId);
      if (exact != null) return exact;
      EpochAckState best = null;
      for (...) { /* newest entry with id <= checkpointId */ }
      if (best != null) return best;
      return mostRecentInFlight();   // ← 可以是 > checkpointId 的 epoch
  }
  ```
- **严重程度**: P2
- **现状**: 方法 javadoc 声明"an earlier epoch must never inherit a later epoch's cut"，但当目标 epoch 恰好已从 inFlight 移除（notifyCheckpointAborted / snapshot-error remove / completed remove）且有一个**更晚** epoch 在飞时，兜底 `mostRecentInFlight()` 返回 N+1——epoch N 的 channel cursors/state 仍会污染 N+1 快照，这正是 AR-11 要消灭的失效面。主路径（attach 先于 processBarrier/snapshotState，exact 命中）使该窗口窄，但 abort 竞态下可触达。
- **风险**: maxConcurrent>1 + epoch abort 竞态时恢复切点错挂（全量重放/污染快照），且测试只钉了"并发 epoch 隔离 + 回退方向"两条 happy path。
- **建议**: 兜底分支改为 `null`（找不到 ≤ checkpointId 的条目时放弃挂载并 WARN），绝不落到更晚 epoch；补一条"N 已 abort、N+1 在飞"回归钉。
- **信心水平**: 很可能
- **发现来源视角**: 修复回归审查（边界反证）

### [AR-4] AR-5(a1) 反序列化白名单只有单层：JEP 290 过滤串以 `*` 收尾放行全部类，且未覆写 resolveProxyClass——动态代理解析绕过白名单

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/launch/PollingJdbcMessageService.java:635-652, 683-687`
- **证据片段**:
  ```java
  return ObjectInputFilter.Config.createFilter(
      "maxdepth=64;maxrefs=4096;maxbytes=8388608;"
          + "io.nop.**;java.lang.**;java.util.**;java.time.**;java.math.**;"
          + "java.io.**;*");          // ← 尾部 * = 放行其余一切类
  // 只覆写了 resolveClass；resolveProxyClass 未覆写
  ```
- **严重程度**: P2
- **现状**: (1) JEP 290 模式串末尾 `*` 语义是"其余全部 ALLOWED"，使 JEP 290 层的类白名单失效，只剩 depth/refs/bytes 资源上限；类准入完全依赖 resolveClass 覆写这一层。(2) 动态代理类解析走 `resolveProxyClass`（默认实现不经过 resolveClass），代理接口名单不受 `rejectIfNotAllowed` 约束——经典 gadget 入口（如 java.rmi 接口 + 白名单内 InvocationHandler）未被该层拦截。(3) `io.nop.` 前缀整体放行 = 共享表写入者可序列化**全平台任意类**，若平台内存在危险 readObject/构造副作用的类，RCE 面只是收窄而非关闭。另 `DESER_ALLOWED_PREFIXES` 中裸 `"["` 条目在数组 early-return 之后已不可达（死代码）。
- **风险**: 纵深防御单层化；代理 gadget + io.nop 平台类 gadget 两个残余注入面。
- **建议**: 过滤串去掉尾部 `*`（其余类 REJECTED，limits 保留）；同时覆写 `resolveProxyClass` 复用同一 allow-list；评估把 `io.nop.` 收窄到实际 envelope 载荷包；删除死 `"["` 条目。
- **信心水平**: 确定（`*` 语义与 resolveProxyClass 旁路）；io.nop 可利用性为有趣的猜测（取决于平台类是否有恶意 readObject 面）
- **发现来源视角**: model attacker（修复回归审查）

### [AR-5] AR-4(c)/AR-13e 制造求值通道与编译通道的短路语义漂移：evaluator 短路、XPL let 绑定强制双操作数急切求值

- **文件**: `nop-stream/nop-stream-sql/src/main/java/io/nop/stream/sql/compile/SqlScalarXplPrinter.java:106-112, 308-326`；`nop-stream/nop-stream-sql/src/main/java/io/nop/stream/sql/eval/StreamSqlExprCompiler.java:465-494`
- **证据片段**:
  ```java
  // eval 通道（同 commit 加入短路）：
  Object l = left.eval(r);
  if (Boolean.FALSE.equals(l)) return Boolean.FALSE;   // 短路，右操作数不求值
  // compile 通道（同 commit 改 let 绑定）：
  String l = bind(print(expr.getLeft()));
  String r = bind(print(expr.getRight()));             // 右操作数无条件先求值
  sb.append("(((").append(l).append(") == false || (").append(r).append(") == false) ? ...");
  ```
- **严重程度**: P2
- **现状**: 同一个 commit 让两条执行通道朝**相反方向**演化：eval 通道 AND/OR 加了短路（注释明言"right operand that SQL would never evaluate"），而 XPL 编译通道的 let 绑定把左右操作数都绑定求值后才进 3VL 三元式。同一 SQL 语句在 eval 路径（流内过滤直算）正常，在编译路径（生成 XPL）可能因右操作数抛运行时异常（除零/NPE/UDF 异常）或白白执行昂贵右谓词。漂移无任何测试或注释声明两侧差异。
- **风险**: 语义随执行通道漂移（同一 filter 两条路结果/异常不同）；回归钉只测编译合法性（TestSqlWhereCompilationRegression），不测通道等价性。
- **建议**: 长期用同一 3VL 静态辅助（`SqlThreeValuedOps.and(l, r)` + 条件求值）生成两侧；短期至少在 printer 注释与 owner doc 声明"编译通道为急切求值"这一已知差异，并加一条 eval-vs-XPL 结果等价性回归钉。
- **信心水平**: 确定（漂移存在）；异常可触发性取决于用户谓词（很可能）
- **发现来源视角**: 组合爆炸测试者（两机制组合）/ 修复回归审查

### [AR-6] 第 5 处源头边界仍在用 instanceof 对：SourceHeadOperator 接口缺 offerBarrier，AR-7 模式有复发温床

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/CheckpointBarrierTracker.java:152-166`
- **证据片段**:
  ```java
  if (head instanceof StreamSourceOperator) {
      boolean accepted = ((StreamSourceOperator<?>) head).offerBarrier(barrier);
      ...
  } else if (head instanceof io.nop.stream.core.operators.SourceReaderOperator) {
      boolean accepted = ((io.nop.stream.core.operators.SourceReaderOperator<?>) head).offerBarrier(barrier);
  ```
- **严重程度**: P3
- **现状**: AR-7(i) 把 4 处边界统一到 SourceHeadOperator，但 `offerBarrier` 未进接口，tracker 的 triggerBarrier 仍是第三处硬编码 instanceof 对（StreamTaskInvokable 的 triggerBarrier 路径 + 此处）。未来新增第三种 source head（不继承两者）时这里将静默不投递 barrier——与 AR-7 原始失效模式完全同构。
- **风险**: 低概率但模式性回归；接口抽象不完整的持续维护成本。
- **建议**: `offerBarrier` 上移进 SourceHeadOperator；tracker 改按接口分派。
- **信心水平**: 确定
- **发现来源视角**: 未来破坏者

### [AR-7] advanceCounterPast 播种兜底 catch(Exception) 把一切 DB 故障吞成 debug 日志

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/cluster/JdbcLeaderElector.java:428-440`
- **证据片段**:
  ```java
  try {
      jdbcTemplate.executeUpdate(seed);
  } catch (Exception dup) {
      LOG.debug("nop.stream.leader-elector.advance-counter-seed-dup: clusterId={}", ...);
  }
  ```
- **严重程度**: P3
- **现状**: AR-12(2) 播种兜底把唯一键冲突与**真实 DB 故障**（连接失败/权限/表缺失）一律按"良性 dup"吞到 debug 级。commit 注释只论证了 dup-key 良性，异常面却全捕。播种失败意味着 fencing 回退面在静默中保持敞开，且运维无从发现（debug 级 + 日志名暗示 dup）。
- **建议**: 捕获类型收窄到唯一键冲突（按 SQLState/ErrorCode 判定），其余异常保持 WARN 可观测（对齐该方法外层"Observable WARN, not fatal"的既有契约）。
- **信心水平**: 确定
- **发现来源视角**: 异常路径侦探

### [AR-8] 共享 TM 的 jobFencingEpochs 命名空间随作业完成永不回收

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/taskmanager/TaskManager.java:264`
- **证据片段**:
  ```java
  final java.util.concurrent.ConcurrentHashMap<String, AtomicLong> jobFencingEpochs =
          new java.util.concurrent.ConcurrentHashMap<>();
  // computeIfAbsent 创建；无任何 job 完成/清理路径 remove
  ```
- **严重程度**: P3
- **现状**: AR-2 引入的 per-job epoch 命名空间只在 `updateFencingTokenForJob` 用 computeIfAbsent 创建，任务取消/作业终止路径无对应 remove。长生命周期共享 TM（OpsJobManager 生产默认拓扑）反复提交/失败作业时按作业数线性累积（每项极小，非紧迫），同时**无该作业任务残留**的命名空间还会让 cancelStaleTasksInScope 的 legacy 分支判断 `containsKey` 长期为真。
- **建议**: 在作业终态清理（failJob/stop 对应的 TM 侧任务清空点）按 jobId 移除命名空间；或对 namespace 做 idle 淘汰。
- **信心水平**: 确定
- **发现来源视角**: 10x-scale operator

---

## 总评

1. **最值得关注的方向是"修复引入的回归"**（AR-1、AR-3、AR-5）：2597 批次 11 个修复提交在 48 小时内落地，验证手段全部是 `nop-ib check`（模块单测绿），而三条新缺陷全部位于**修复自己新写/新改的路径**上，且都是"组件绿、组合崩"模式（reader+SKIP_GAP、abort+双 epoch 在飞、eval-vs-XPL 双通道）。建议对 2597 批次补一轮"每条 P0 修复的对抗性复核"，特别是 AR-7(i) 与 AR-11 两笔（本报告 AR-1 已确定成立，应立即建工单）。
2. **虚假闭合风险**（AR-2、AR-6）：修复声明的字面接线（setter 调用存在、接口统一 4 处）掩盖了消费点缺失与第 5 处未统一。plan 执行的 exit criteria 若只检查"调用点存在"，这类问题会持续漏检——建议修复类工单的验证标准加入"消费端行为断言"。
3. **安全修复的单层化**（AR-4）：RCE 面从"裸 readObject"收敛到"resolveClass 单层白名单 + io.nop 全放行 + 代理旁路"，是真实改善但离 commit 声明的"严格白名单"有距离，值得在 residual 中显式记账。

## 盲区自评

- 仅静态审读，未运行 2597 后的 fraud-example E2E/multi-JVM 演练；
- flow 层 DslBuilder vs Normalizer+GraphIR 双路径、WindowOperator 合并窗口、NFA AfterMatchSkip/SharedBuffer 引用计数仅抽查未逐行推演（CEP SharedBuffer 近期已多轮硬化，未发现新问题，但非深挖结论）；
- AR-9 failJob 复用 stop() 的幂等性、AR-10 reportCommitFailure 的协调器重试闭环未做全链路推演；
- AR-3 的竞态窗口未构造复现用例，置信"很可能"而非"确定"。

## 严重程度分布

| 严重程度 | 数量 | 条目 |
|---|---|---|
| P0 | 0 | — |
| P1 | 1 | AR-1（修复引入的 CCE） |
| P2 | 4 | AR-2、AR-3、AR-4、AR-5 |
| P3 | 3 | AR-6、AR-7、AR-8 |
