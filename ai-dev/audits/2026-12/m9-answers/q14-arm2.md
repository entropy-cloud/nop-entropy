Q14: 定时任务（quartz/job 模块）如何定义与调度？
Answer:
nop-job 不用 quartz，采用自研调度器：实现 `IJobInvoker.invokeAsync(IJobExecutionContext)` 定义作业逻辑，构造 `LocalJobScheduler(executor, name->invoker)` 并 `activate()`（docs-for-ai/03-modules/nop-job.md:55-80）。
用 `JobSpec` 定义作业：setJobName、setJobInvoker（名字经 resolver 解析）、setJobParams；用 `TriggerSpec` 定义触发：`setCronExpr("0 */5 * * * ?")` 或 `setRepeatInterval`/`setRepeatFixedDelay`、`setMaxExecutionCount(0)`（nop-job.md:82-96）。
运行期管理：`addJob(spec,false)`（已存在抛 already-exists）、suspendJob/resumeJob/fireNow/removeJob/deactivate（nop-job.md:98-108）。持久化模型为 NopJobTask 等实体，保存 trigger 定义与下次触发游标（nop-job/model/nop-job.orm.xml:85-120）。
ToolCalls: 2
