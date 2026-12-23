Q14: 定时任务（quartz/job 模块）如何定义与调度？
Answer:
1. nop-job 提供两种调度模式：本地模式（LocalJobScheduler，纯内存，无需数据库，单机嵌入式）与分布式模式（Coordinator/Worker，数据库驱动集群调度，支持高可用、分片、阻塞策略、超时控制）（docs-for-ai/03-modules/nop-job.md:3-8）。
2. 触发器能力：6/7 段 Quartz 兼容 CRON（支持 L/W/#）、fixed-rate、fixed-delay、一次性触发、Misfire 补偿、暂停日历等（docs-for-ai/03-modules/nop-job.md:14-24）。
3. 本地模式：编程式仅引入 nop-job-core，手动构造 `LocalJobScheduler` + 实现 `IJobInvoker`（invokeAsync 返回 JobFireResult）（docs-for-ai/03-modules/nop-job.md:34-48）；YAML 配置式引入 nop-job-local，通过 YAML 定义作业并自动注册、调用 IoC bean 方法（docs-for-ai/03-modules/nop-job.md:28-32）。
4. 分布式模式：引入 nop-job-service（自动包含 coordinator + worker），退化为单实例也能工作（docs-for-ai/03-modules/nop-job.md:7-9）。
5. 与 nop-batch 集成：在 scheduler.yaml 中配置 nop-job task，task 内部用 `<batch:Execute>` 调用批处理（docs-for-ai/03-modules/nop-batch.md:191-202）。
ToolCalls: 5
