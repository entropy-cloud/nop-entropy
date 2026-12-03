# 分区报告 02：service / runtime 面（并发·资源）

> 独立子代理审计（方法论：`ai-dev/skills/concurrency-resource-audit-prompt.md`），范围：`io.nop.ib.service.*`、`io.nop.ib.runtime.*`，9 文件 1518 行全文精读。

## Major

- **IB-A-011** 中断状态沿 lane 线程泄漏，毒化同项目后续任务：`ServiceCore.java:463-465` cancel 对 lane 线程 `t.interrupt()` + `ProjectQueue.java:35-39` 线程跨任务复用 → 下一个 job 在 `JobBudget.java:32` `sem.acquire()` 立即抛 InterruptedException 被 FAILED。修复：`execute()` 开头 `Thread.interrupted()` 清状态。
- **IB-A-012** lanes 线程/executor 永不回收：`ProjectQueue.java:20`（CHM 无 remove）、`:78-83`（注释自认 "lanes are never removed"）——多项目共享服务线程数单调增长。修复：空闲 TTL shutdown+移除，或 `allowsCoreThreadTimeOut(true)`。
- **IB-A-013** job 日志无大小上限 + 重启后孤儿日志永不清理：`ServiceCore.java:300-363`（磁盘落盘无上限，单 job 可数百 MB）；`JobRegistry.prune:191-218` 只删 registry 内被逐出 job 的日志，重启后 `.nop-ib/jobs/` 旧日志永久孤儿。
- **IB-A-016** cancel 竞态：`ServiceCore.cancel:457-465` 先 killAll 扫描快照再 markCancelled/interrupt，执行线程在 cli.run 内持续 register——快照后 spawn 的子进程逃逸 kill。修复：二次 killAll 或执行线程响应中断后自行收尾 killAll。

## Minor

- **IB-A-021** logTail 每次 poll 全量读日志文件只留尾部 20 行（`BuildJob.java:106-123`），waitForChange 最长 1s 醒一次 → 长构建时每秒全量读盘。
- **IB-A-026** ProgressRegistry PROGRESS/WATCHERS 生产路径永不驱逐（`ProgressRegistry.java:21-24`，`clear():64-69` 仅测试用）；unwatch 后空 list 与最后快照永久驻留。
- **IB-A-027** `ServiceCore.cli` public 非 final 非 volatile 可变字段（`ServiceCore.java:64`），跨线程无 happens-before。
- **IB-A-028** queue-full 拒绝与 QUEUED-cancel 记入 terminalHistory 挤占 RETAINED=100 窗口（`ServiceCore.java:196-200`、`JobRegistry.cancel:107`）。
- **IB-A-029** 引擎 TTL 用墙钟 currentTimeMillis（`ServiceCore.java:99,629-630`；NTP 回拨影响 reap 时机；对照 `waitForChange:387` 已正确用 nanoTime）。
- **IB-A-030** budget.acquire 阻塞期间 job 已标 RUNNING，状态观测失真（`ServiceCore.java:217,247`）。
- **IB-A-031** submitLocks 每 root 一把永不驱逐（`ServiceCore.java:81,177`；量级极小）。

## Watch

- `JobRegistry.findActive:84` `j.args.equals(args)` 潜在 NPE（应 `Objects.equals`）。
- 8MB mirror 按字节截断可拆断 UTF-8 码点（`ServiceCore.java:331-337,278`）。
- `ProcessTracker.java:36` 空 Set 残留；`:72` 先 remove 后 kill，失败时 liveInfo 低报。
- `markCancelled` 持 job monitor 做文件 I/O（`JobRegistry.java:126`）。
- 服务无生命周期关闭路径（daemon 化已声明式设计，仅注记）。

## 设计建议

health() 增加 rejectedTotal 背压指标；API 文档显式声明幂等键生命周期绑定 RETAINED 窗口的 TTL 语义；waitForChange（nanoTime 截止 + 分段 wait + 多点 notifyAll）为亮点，保持不动。
