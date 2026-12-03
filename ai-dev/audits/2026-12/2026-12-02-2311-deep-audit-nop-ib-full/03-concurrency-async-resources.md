# 维度 14 + CRA C1-C10：并发、异步、子进程与资源生命周期（第 1 轮初审）

> 审计模块：`nop-tools/nop-ib`
> 审计日期：2026-12-02
> 覆盖维度：并发正确性、异步链路与取消语义、线程池与信号量治理、子进程与资源生命周期、内存有界性、长时运行稳定性（F1–F15）

---

## P1 发现

### [CONC-01] RUNNING 取消后，`moduleTestPool` 上的僵尸模块任务继续执行并破坏 lane 独占性

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:426-443,340-352`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:115-122,727-775`
- **证据片段**：
  ```java
  // ServiceCore.cancel —— 只杀当时已登记的进程 + 中断 lane 线程
  int killed = ProcessTracker.killAll(job.repoRoot);
  Thread t = job.thread;
  if (t != null) t.interrupt();
  registry.markCancelled(job, killed);
  ```
- **严重程度**：P1
- **现状**：取消只终止 `killAll` 时刻已登记进程并中断 lane 线程，但模块级测试运行在共享静态 `moduleTestPool` 上，中断不会传播给这些工作线程。
- **触发时序/风险**：T1（lane 线程）在 `dispatchPlanTasks` 的 `f.get()` 等待；T2（HTTP）取消 → `killAll` + `interrupt T1` → `f.get()` 抛 `InterruptedException` 被 catch 后退出 → `ServiceCore.execute` finally 释放 lane 并启动下一个排队 job；此时 `moduleTestPool` 上未完成任务继续 fork JUnit/Maven 并写同一 worktree 的 `target/`、surefire-reports、`.nop-ib/last-failed.json`，产生跨 job 写踩踏与新孤儿进程。
- **建议**：引入 per-job 取消信号（或 `AtomicBoolean cancelled` / `CompletableFuture` `cancel(true)` 传播），在 `dispatchPlanTasks` 与 `-pl` 并行循环捕获 `InterruptedException` 时取消全部未完成 future、等待收尾并再次调用 `ProcessTracker.killAll`。
- **信心水平**：确定
- **误报排除**：正常路径等待所有 future 完成后返回；问题精确发生在取消/中断路径。
- **复核状态**：待复核

---

### [CONC-02] `JobBudget.acquire()` 被取消中断时，`finally` 仍释放未持有的 permit 导致全局预算永久泄漏

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:239-261`、`nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobBudget.java:31-40`
- **证据片段**：
  ```java
  int perJobWorkers = 0;
  try {
      perJobWorkers = budget.acquire();        // 可中断阻塞
      ...
  } finally {
      budget.release();                        // 无条件归还
  }
  ```
- **严重程度**：P1
- **现状**：`budget.acquire()` 抛 `InterruptedException` 时未持有信号量许可，但 `finally` 仍无条件执行 `budget.release()`。
- **触发时序/风险**：job 出队进入 `execute()` 阻塞于 `budget.acquire()` → 取消线程中断它 → `sem.acquire()` 抛异常 → `finally` 执行 `sem.release()` 与 `active.decrementAndGet()` → `Semaphore` 许可永久 +1、`active` 变负，全局并发上限被永久击穿且 `/v1/health` 指标失真。
- **建议**：增加 `boolean acquired = false; ... perJobWorkers = budget.acquire(); acquired = true; ... finally { if (acquired) budget.release(); }`。
- **信心水平**：确定
- **误报排除**：正常路径成对；泄漏仅在 `acquire()` 自身被中断时发生，属于取消必经窗口。
- **复核状态**：待复核

---

### [CONC-03] `TaskRunner` 先 `readAllBytes()` 再 `waitFor(TIMEOUT)` 导致挂死任务使看门狗失效

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java:94-103`
- **证据片段**：
  ```java
  Process process = pb.start();
  byte[] stderr;
  try (var errStream = process.getErrorStream()) {
      stderr = errStream.readAllBytes();          // 阻塞到进程关闭 stderr 为止
  }
  boolean finished = process.waitFor(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
  ```
- **严重程度**：P1
- **现状**：同步读尽 stderr 阻塞在 `waitFor(TIMEOUT)` 之前。
- **触发时序/风险**：codegen 子进程死锁/挂起且不关闭 stderr 时，`readAllBytes()` 永久阻塞，`TIMEOUT` 看门狗永不可达，整个项目 lane 永久卡死。
- **建议**：后台异步泵读（或有界缓冲收集）stderr，主线程执行 `process.waitFor(TIMEOUT)`，超时时树终止进程并中断泵线程。
- **信心水平**：确定
- **误报排除**：stdout 已 `DISCARD`，问题明确在 stderr 同步阻塞顺序。
- **复核状态**：待复核

---

### [CONC-04] `MavenFallback` / `JUnitForkExecutor` 中断路径不销毁子进程且先行注销，产生孤儿构建进程

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java:128-151`、`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java:294-345`
- **证据片段**：
  ```java
  // MavenFallback
  } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new NopIbException("interrupted during maven delegation");
  } finally {
      io.nop.ib.service.ProcessTracker.unregister(repoRoot, process);  // 进程可能仍活着
  }
  ```
- **严重程度**：P1
- **现状**：两个执行器在 `InterruptedException` 分支中均未调用进程树销毁，而 `finally` 直接将活进程从 `ProcessTracker` 注销。
- **触发时序/风险**：取消/中断触发 `waitFor` 抛 `InterruptedException` → 活着的 mvn/surefire/JUnit 进程脱离 `ProcessTracker`，继续运行并写 `target/`。
- **建议**：中断 catch 中统一树终止（先 `descendants().forEach(ProcessHandle::destroyForcibly)` 再 `process.destroyForcibly()`），再在 `finally` 注销。
- **信心水平**：确定
- **误报排除**：超时路径已有 `destroyForcibly`，仅中断路径遗漏。
- **复核状态**：待复核

---

## P2 发现

### [CONC-05] RUNNING 取消与 `execute` 终态写入存在 check-then-act 竞态，可洗白 `CANCELLED`（F12）

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:250-259`
- **证据片段**：
  ```java
  if (job.state == BuildJob.State.RUNNING) {
      job.exit = code;
      job.state = code == Commands.EXIT_OK ? BuildJob.State.DONE : BuildJob.State.FAILED;
  }
  ```
- **严重程度**：P2
- **现状**：`markCancelled` 在 `synchronized(job)` 内写 `CANCELLED`，但 `execute()` 检查 `RUNNING` 并写 `DONE/FAILED` 无锁保护。
- **触发时序/风险**：T1 读到 `RUNNING` → T2 在锁内置 `CANCELLED` → T1 覆盖为 `DONE`，客户端收到假成功且错误写入终态历史。
- **建议**：`execute()` 终态迁移同样在 `synchronized(job)` 内复检 `!job.isTerminal()` 后写入。
- **信心水平**：确定
- **误报排除**：`volatile` 不提供复合检查-写入原子性。
- **复核状态**：待复核

---

### [CONC-06] `System.setProperty("nop.ib.rerunBatchSize")` 全局写/清与并发模块 rerun 竞态

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:979-985,1289`
- **证据片段**：
  ```java
  System.setProperty("nop.ib.rerunBatchSize", String.valueOf(batchSize(engine)));
  try { fork = executeRerun(...); } finally { System.clearProperty("nop.ib.rerunBatchSize"); }
  ```
- **严重程度**：P2
- **现状**：并发模块或并发 job 共享 JVM 全局系统属性传递 `rerunBatchSize`。
- **触发时序/风险**：T1 设 5 → T2 设 50 → T1 读错值、T1 finally 清空 → T2 读到 0 退化为单巨 fork。
- **建议**：改为 `executeRerun` 显式 `int batchSize` 参数，移除 `System.setProperty`/`clearProperty`。
- **信心水平**：确定
- **误报排除**：与 AR-06 同源，归入同一缺陷族合并处理。
- **复核状态**：待复核

---

### [CONC-07] `recordLastFailed` 对 `.nop-ib/last-failed.json` 的并发 read-modify-write 丢更新

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:1569-1636`
- **证据片段**：
  ```java
  Map<String, Object> all = readLastFailedMap(stateFile);
  all.put(moduleId, failedClasses);
  writeMap(stateFile, all);
  ```
- **严重程度**：P2
- **现状**：并行 sweep 多个模块完成时各自无锁读-改-写同一文件（或并发调用覆盖）。
- **触发时序/风险**：若在并行线程或并发写中交错，后写覆盖前写导致失败模块从 `last-failed.json` 静默消失。
- **建议**：对 `recordLastFailed` 读写加锁（或仅在主汇总循环中批量合并一次性原子写盘）。
- **信心水平**：确定
- **误报排除**：注：在当前 plan-scope 变更中 `recordLastFailed` 已在汇总循环顺序调用，但方法本身作为静态 helper 对所有调用者无同步且非原子替换写盘，仍有并发/崩溃撕裂风险。
- **复核状态**：待复核

---

### [CONC-08] `JUnitWorkerPool.run` 被中断提前退出时，晚生成的 worker 成为孤儿常驻 JVM

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:121-227`
- **证据片段**：
  ```java
  for (var f : futures) { try { f.get(); } catch (Exception e) { firstError.compareAndSet(null, e); } }
  pool.shutdown();
  for (Worker w : created) w.kill();
  ```
- **严重程度**：P2
- **现状**：中断退出后执行一次 `created` 遍历 `kill()`，若池线程正在 `spawn()` 中，随后新启动的 worker 加入 `created` 时清扫已结束。
- **触发时序/风险**：取消路径产生孤儿常驻 worker JVM，占用内存与文件句柄。
- **建议**：引入 `AtomicBoolean closed` 守卫，`spawn()` 启动后检查 `closed` 若已关闭立即 `kill()`，同时 `pool.shutdownNow()` 并做二次清扫。
- **信心水平**：很可能
- **误报排除**：正常路径 futures 全 join 后才 kill，仅中断/取消路径受影响。
- **复核状态**：待复核

---

### [CONC-09] `TaskRunner` 子进程未登记进 `ProcessTracker`，RUNNING 取消杀不到

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/tasks/TaskRunner.java:94-103`
- **证据片段**：
  ```java
  Process process = pb.start();
  ```
- **严重程度**：P2
- **现状**：`TaskRunner` 未调用 `ProcessTracker.register/unregister`。
- **触发时序/风险**：取消正在执行 codegen 任务的 job 时，codegen 进程继续跑并在下一 job 运行时写生成产物。
- **建议**：在 `TaskRunner` 统一登记/注销 `ProcessTracker`（并在中断/超时时树终止）。
- **信心水平**：确定
- **误报排除**：核对全文确认无任何 `ProcessTracker` 调用。
- **复核状态**：待复核

---

### [CONC-10] `MavenFallback` 超时只杀直接子进程，不杀 `descendants`（surefire 孙进程孤儿）

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/compile/MavenFallback.java:129-137`
- **证据片段**：
  ```java
  if (!finished) {
      process.destroyForcibly();
      pump.join(5_000L);
  ```
- **严重程度**：P2
- **现状**：超时仅 `process.destroyForcibly()`，未像 `ProcessTracker.killAll` 一样先杀 `descendants()`。
- **触发时序/风险**：`mvn test` 超时后 mvn 死亡但已 fork 的 surefire 孙进程继续跑并写 `target/`。
- **建议**：超时与中断路径统一抽取公共进程树终止方法（先杀 descendants 再杀父进程）。
- **信心水平**：确定
- **误报排除**：标准 surefire forkCount≥1 必然存在孙进程。
- **复核状态**：待复核

---

### [CONC-11] `wait=true` 请求占主 16 线程池，长构建可饿死 `/v1/health`、`/v1/queue`

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:32,52-57,269-270`
- **证据片段**：
  ```java
  ExecutorService pool = Executors.newFixedThreadPool(HANDLER_THREADS, ...);
  server.setExecutor(pool);
  ...
  if (wait) core.await(job);
  ```
- **严重程度**：P2
- **现状**：与 AR-11 同源，16 个并发 `wait=true` 请求即可占满全部 handler 线程饿死读与取消端点。
- **建议**：`wait=true` 等待卸载到独立有界等待池或独立读/管理池。
- **信心水平**：确定
- **误报排除**：跨项目并发 `wait=true` 可达 16 线程上限。
- **复核状态**：待复核

---

### [CONC-12] `ServeHttp.logTail` 全文件 `readAllLines` 导致大日志轮询 OOM 放大

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/ServeHttp.java:424-432`、`nop-tools/nop-ib/src/main/java/io/nop/ib/service/BuildJob.java:102-119`
- **证据片段**：
  ```java
  static String logTail(java.nio.file.Path file, int lines) {
      List<String> all = java.nio.file.Files.readAllLines(file, StandardCharsets.UTF_8);
  ```
- **严重程度**：P2
- **现状**：日志文件无大小限制，每次轮询 `logTail=20` 却把整个日志文件读进堆内存。
- **触发时序/风险**：Maven 回退产生几十~百 MB 日志时，多客户端轮询即可触发 OOM。
- **建议**：改用 `RandomAccessFile` 从文件尾反向按块扫描提取最后 N 行（或有界字节窗口）。
- **信心水平**：确定
- **误报排除**：payload 有 8MB 截断，但 job 日志文件本身和 `logTail` 读取均无上界。
- **复核状态**：待复核

---

### [CONC-13] `MvnCommand` / `MavenFallback` 用无界 `StringBuilder` 累积全量 Maven 输出

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/MvnCommand.java:148-152`、`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java:528-536,1417-1420,1460-1462`
- **证据片段**：
  ```java
  StringBuilder buf = new StringBuilder();
  int exit = runner.run(repoRoot, mvnArgs, buf, errBuf);
  String output = buf.toString();
  ```
- **严重程度**：P2
- **现状**：执行期间无界拼接所有 stdout/stderr 到堆内 `StringBuilder`，结束后才取尾部 50 行。
- **触发时序/风险**：`ib mvn install` 等全仓构建输出海量日志时造成堆峰值翻倍与 OOM 风险。
- **建议**：使用有界环形行缓冲（`BoundedTailBuffer`）替代无界 `StringBuilder` 传递给 pump。
- **信心水平**：确定
- **误报排除**：`test` 带 `-q` 时输出较小，风险在 `mvn` 透传与非静默回退路径显著。
- **复核状态**：待复核

---

### [CONC-14] `ProcessTracker` 登记键未统一 real-path 归一，symlink 仓库取消失效

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:335-336,441-442`、`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitForkExecutor.java:243`、`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ProcessTracker.java:24-60`
- **证据片段**：
  ```java
  io.nop.ib.service.ProcessTracker.register(
      java.nio.file.Path.of(model.getRepoRoot()), process);
  // ServiceCore.cancel:
  int killed = ProcessTracker.killAll(job.repoRoot);
  ```
- **严重程度**：P2
- **现状**：`ServiceCore` 传 `toRealPath()` 后的 `job.repoRoot`，但 `JUnitWorkerPool`/`JUnitForkExecutor` 传 `Path.of(model.getRepoRoot())` 未归一。
- **触发时序/风险**：symlink 别名写入的 `model.json` 下，`killAll` 查不到登记进程，返回 0。
- **建议**：在 `ProcessTracker.register`/`unregister`/`killAll` 内部统一对 `Path` 做 `toRealPath()`（失败时回退 `toAbsolutePath().normalize()`）。
- **信心水平**：确定
- **误报排除**：内部统一归一即可彻底消除调用方不一致。
- **复核状态**：待复核

---

## P3 发现

### [CONC-15] F13 墙钟回拨：长轮询 deadline、engine TTL reaper、耗时统计使用 `currentTimeMillis`

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:99,361-375,586`、`nop-tools/nop-ib/src/main/java/io/nop/ib/service/BuildJob.java:73,78,152-158`、`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:412`
- **证据片段**：`long deadline = System.currentTimeMillis() + waitMs; ... left = deadline - System.currentTimeMillis();`
- **严重程度**：P3
- **现状**：相对超时等待、空闲回收与运行耗时使用墙钟而非单调时钟 `System.nanoTime()`。
- **建议**：长轮询 deadline、相对超时、idle TTL 与 elapsed 计算统一用 `System.nanoTime()`（测试可注入单调时钟 supplier）。
- **信心水平**：确定
- **误报排除**：绝对时间戳展示保留墙钟，仅相对时长/deadline 改单调时钟。
- **复核状态**：待复核

### [CONC-16] `ProgressRegistry.WATCHERS` 在 QUEUED 取消路径永不移除导致泄漏

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ProgressRegistry.java:30-38`、`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:193-199,426-443`
- **证据片段**：`registry.cancel(job)`（QUEUED 路径）未调用 `ProgressRegistry.unwatch(job)`。
- **严重程度**：P3
- **现状**：排队中被取消的 job 永留在 `WATCHERS` 列表中。
- **建议**：在 QUEUED 取消分支同步调用 `ProgressRegistry.unwatch(job.repoRoot, job)`。
- **信心水平**：确定
- **误报排除**：仅 lane-full 和 execute finally 调了 `unwatch`。
- **复核状态**：待复核

### [CONC-17] `JUnitWorkerPool.rerunExecutor` 未同步 lazy init

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/junit/JUnitWorkerPool.java:582-589`
- **证据片段**：`if (rerunExecutor == null) rerunExecutor = new JUnitForkExecutor(model);`
- **严重程度**：P3
- **建议**：改为 `volatile` + 同步方法或 `final` 字段。
- **信心水平**：确定
- **误报排除**：重复构造无严重副作用，但修复成本极低。
- **复核状态**：待复核

### [CONC-18] `ProjectQueue` lanes 永不关闭回收

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ProjectQueue.java:20-54,79-83`
- **证据片段**：`lanes.computeIfAbsent(root, ...)` 永不 remove/shutdown。
- **严重程度**：P3
- **建议**：可随 engine idle reaper 关停长期空闲 lane，或显式文档化单线程 daemon 边界。
- **信心水平**：确定
- **误报排除**：每 repo 1 个 park daemon 线程，量级小。
- **复核状态**：待复核

### [CONC-19] `ServiceCore.submit` 幂等/合并查找与 `create` 非原子

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:169-190`
- **证据片段**：`findIdempotent` → `findActive` → `create` 三步无同步。
- **严重程度**：P3
- **建议**：对同 `repoRoot` 的 submit 入队临界区加锁（或 `putIfAbsent` 竞态回滚），彻底保证幂等与合并原子性。
- **信心水平**：确定
- **误报排除**：并发窗口小但修复简单。
- **复核状态**：待复核

### [CONC-20] `JobLog` 关闭后可被晚到的 `line()` 重新打开复活

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobLog.java:27-42,57-66`
- **证据片段**：`close()` 仅把 `writer = null`，后续 `line()` 见 `null` 会重新以 `CREATE, APPEND` 打开文件。
- **严重程度**：P3
- **建议**：增加 `boolean closed` 标志，关闭后 `line()` 直接返回不再重新创建文件。
- **信心水平**：确定
- **误报排除**：结合 CONC-01 会在 job 结束/清理后复活日志文件。
- **复核状态**：待复核

### [CONC-21] 测试缝静态可变字段非 `volatile`（盘点项）

- **文件**：`TestCommand.java:141,705`、`TestCacheStore.java:57`、`MvnCommand.java:47,70`
- **严重程度**：P3（生产只读，仅测试替换，作盘点记录）。

### [CONC-22] `JobRegistry.terminalSummary` 缺少 `projectDir` 导致历史过滤全部漏掉

- **文件**：`nop-tools/nop-ib/src/main/java/io/nop/ib/service/ServiceCore.java:527-537`、`nop-tools/nop-ib/src/main/java/io/nop/ib/service/JobRegistry.java:153-173`
- **证据片段**：`terminalSummary` 未写入 `projectDir` 字段，而 `ServiceCore.recentJobs` 按 `j.get("projectDir")` 过滤。
- **严重程度**：P2（顺带发现的功能性缺陷，与 `DOC-02` 配套修复）
- **建议**：`terminalSummary` 补写 `projectDir`（归一化 `repoRoot` 字符串）。
- **信心水平**：确定
- **误报排除**：直接对比两处字段清单确认。
- **复核状态**：待复核
