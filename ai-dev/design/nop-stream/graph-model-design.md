# 图模型与执行引擎设计

> Status: active
> Parent: `01-architecture-baseline.md` §4（执行模型）

## 1. 定位

GraphIR 是 canonical 语义模型；图模型与执行引擎负责把 GraphIR 经唯一装配点转换为可调度的 JobGraph、PartitionedPlan、DeploymentPlan 与 Task。所有入口在进入执行引擎前已经归一为 GraphIR，运行时不区分 Java API、XDSL/Delta 或 SQL 来源。

```text
GraphIR
  → StreamJobBuilder（唯一装配点）
  → JobGraph + Provider 连线图
  → PartitionedPlan
  → DeploymentPlan
  → Provider setup
  → Task / SubtaskTask
```

设计目标是将「计算语义」与「执行方式」解耦，同时保证算子链、并行度、分区、状态路由、checkpoint 与部署语义均来自同一份 IR/装配声明。

### 1.1 设计决策

- **保留 JobGraph 层**：负责 Provider 连线、算子链融合与物理交换关系，不重新定义 canonical 语义。
- **不引入 ExecutionGraph**：分布式调度由 `IStreamExecutionDispatcher`、JobCoordinator 与 TaskManager 承担，避免复制 Flink 的 ExecutionVertex/ExecutionAttempt 三层抽象。
- **Provider -only 模板**：JobVertex 不持有可执行算子实例模板，只持有 Provider 连线；实例在 subtask setup 时创建。
- **LOCAL/DISTRIBUTED 同语义**：两种模式共享 GraphIR、Provider、算子链与 PartitionedPlan，只替换调度和 transport 实现。

## 2. 装配与转换管线

| 层 | 输入 | 输出 | 职责 |
|---|---|---|---|
| StreamJobBuilder | GraphIR + 装配上下文 | JobAssembly（Provider 连线图） | 解析引用、装配状态/通道/横切关注点，不改变 IR 拓扑 |
| JobGraph 构建 | JobAssembly | JobVertex + JobEdge | 算子链融合、并行度展开、交换类型确定 |
| PartitionedPlan 构建 | JobGraph + IR/装配声明 | PartitionedPlan | 派生并行度、边分区、状态路由和 checkpoint 路由执行视图；不得反向覆盖 GraphIR/装配声明 |
| DeploymentPlan 构建 | PartitionedPlan + 部署描述 | DeploymentPlan | subtask 到节点映射、transport/state/checkpoint 后端绑定与资源预算 |
| Task 构建 | DeploymentPlan + Provider | Task/SubtaskTask | subtask setup、生命周期与数据循环 |

StreamJobBuilder 不得从 DSL、Transformation 或函数实例重新推导另一套拓扑。IR 中每个语义字段都必须被消费或 typed fail；暂不支持的能力不得静默丢弃。

## 3. JobGraph 与 Provider 连线图

### 3.1 算子链融合

多个相邻算子可在同一 Task 线程中顺序执行，消除线程切换与跨 Task 交换。两个相邻算子可链化，当且仅当同时满足：

| 条件 | 原因 |
|---|---|
| 并行度相同 | 不同并行度需要重分布 |
| 边为 forward | hash/rebalance 等分区需要跨实例交换 |
| 上游不是 sink | sink 是链终止边界 |
| 下游不是 source | source 是链起始边界 |
| 上游只有一条出边 | 分支需要复制到多条路径 |
| 下游只有一条入边 | 合并需要独立输入机制 |

链识别从 source 出发沿单出边递归；分支、合并、sink、非 forward 分区与 source 边界终止当前链。无法形成 source 可达链的节点必须显式处理或失败，不得静默遗漏。

### 3.2 数据结构

| 组件 | 关键属性 | 职责 |
|---|---|---|
| `JobVertex` | id、name、parallelism、chainProvider 或兼容模板链、invokable | 可调度执行单元 |
| `JobEdge` | sourceId、targetId、resultPartitionType、边级元数据 | JobVertex 间数据交换关系 |
| `OperatorChain` | Provider 连线与链配置 | 同一 Task 线程内顺序执行 |
| `Invokable` | invoke() | Task 数据循环与角色执行 |
| `JobGraph` | jobName、vertices、edges | 物理执行图 |

`JobVertex` 的模板 `operatorChains` 与 `chainProvider` 互斥。所有本地计划、远程计划、TM 部署、region 重启、checkpoint/2PC/enumerator 探测必须通过统一 Provider 访问契约取链；兼容层之外禁止直接读取模板首链。

### 3.3 ResultPartitionType

| 类型 | 语义 |
|---|---|
| `PIPELINED` | 流式传输，生产与消费并行；同实例链内可直接调用 |
| `PIPELINED_BOUNDED` | 有界流式缓冲，满时阻塞生产者，提供背压 |
| `BLOCKING` | 批式传输，生产者完成后消费者开始；仅用于显式声明该语义的场景 |

forward 边可使用 PIPELINED；需要跨 Task 或跨 JVM 的边使用有界 pipelined 传输。分区类型不得改变 IR 的 partitioning 语义。

### 3.4 身份与边映射

- IR 节点 `id` 是稳定身份；JobVertex id 由链首节点身份确定性派生。
- 节点到 JobVertex 的映射必须保留，用于边、状态、checkpoint 与指标定位。
- 同一条链内的逻辑边不产生 JobEdge，通过链内 Output 直接传递。
- 跨链逻辑边产生 JobEdge，并完整保留 partitioning、outputTag、flow control、队列容量等边级声明。

### 3.5 union 与平行边

union 的每个输入都是独立逻辑边，必须逐输入保留上游 partitioning：

- 同一上游向 union 声明多条边时，每条边对应独立输入通道，不得按顶点对去重。
- 非 union 的普通链内扇入不得因平行边去重失败而产生重复数据。
- 平行边必须持有独立 partition matrix 与 transport topic 身份。
- 多入边顶点声明 EdgeConfig 时，各声明必须兼容；冲突 fail-fast，未声明边不得覆盖已声明配置。

## 4. Task 与 TaskExecutor

### 4.1 Task

Task 是 JobVertex 的一个并行实例，`taskIndex` 取值 `[0, parallelism)`。

| 状态 | 含义 |
|---|---|
| CREATED | 已创建，未运行 |
| RUNNING | 正在执行 |
| COMPLETED | 成功完成 |
| FAILED | 执行失败 |
| CANCELED | 被取消 |

执行流程：

```text
Provider.setup(SubtaskCtx)
  → open operator chains
  → invokable.invoke()
  → close operator chains（finally）
```

### 4.2 SubtaskTask

DISTRIBUTED 模式使用 `SubtaskTask` 绑定 `Subtask` 与 `JobVertex`。它与 LOCAL 的 Task 共享 Provider setup、算子链生命周期和终态语义，区别仅在调度与 transport。

### 4.3 TaskExecutor

TaskExecutor 管理有界执行线程池，按 parallelism 创建并提交 Task。它不重新解释 DAG 语义；依赖顺序、输入通道与角色由 GraphExecutionPlan/DeploymentPlan 决定。所有 Task 注册、Future 与终态必须线程安全，关闭时阻止新提交并等待或取消在途任务。

## 5. 完整示例

```text
Java API:
  env.addSource(src)
     .map(fn)
     .keyBy(ks)
     .window(wa)
     .aggregate(af)
     .addSink(sink)

GraphIR:
  source → map → window/aggregate → sink
  map 到 window/aggregate 的边带 hash partitioning

JobGraph + Provider:
  [Source Provider → Map Provider]
       │ JobEdge（PIPELINED_BOUNDED）
  [Window Provider → Aggregate Provider → Sink Provider]

PartitionedPlan:
  展开 parallelism，绑定 StateShard、checkpoint route 与 EdgeConfig

DeploymentPlan / Task:
  LOCAL：TaskExecutor 提交 Task
  DISTRIBUTED：DeploymentPlan 映射到多 TaskManager，subtask setup 后运行
```

## 6. 执行路径统一

所有作业只走 GraphIR → StreamJobBuilder → JobGraph/PartitionedPlan/DeploymentPlan → Provider setup → Task 路径。不得保留直接折叠 Transformation 或函数对象的快速执行旁路。

| 维度 | 契约 |
|---|---|
| 执行方式 | LOCAL TaskExecutor 或 DISTRIBUTED dispatcher |
| 算子链 | 由 Provider 连线图自动识别并融合 |
| 分区 | 消费 IR 边 partitioning，逐输入保留 |
| Checkpoint | barrier 注入、传播、快照、ACK、manifest durable、提交与恢复 |
| Watermark | 作为统一数据通道元素传播并驱动 timer |
| 入口来源 | 运行时不可见 |

### 6.1 多链数据交换

`RecordWriter`、`RecordReader`、`InputGate`、`ResultPartition`、`InputChannel` 构成统一数据通道：

- LOCAL 使用有界内存通道。
- DISTRIBUTED 使用 `IMessageService` 与远程 ResultPartition/InputChannel。
- 两种实现保持 record、barrier、watermark 与 side-output 的顺序和背压契约。

`GraphExecutionPlan` 负责拓扑顺序、通道创建和角色装配。`StreamTaskInvokable` 可扮演 SOURCE、MIDDLE、SINK、SELF_CONTAINED 角色，但角色不得改变 IR 语义。

### 6.2 CheckpointPlan

GraphExecutionPlan 构建时生成只读 `CheckpointPlan`：

- source task 集合；
- 全部 task 实例；
- 每个 task 内算子与状态声明的映射；
- checkpoint ACK 集合与路由。

CheckpointPlan 从 IR/装配声明提取，不反向依赖 DSL 或活对象图。详见 `checkpoint-design.md`。

## 7. 任务终态语义

SOURCE/MIDDLE/SINK/SELF_CONTAINED 四条 invoke 路径共享同一终态契约：

| 出口 | 成功终态（finish + MAX_WATERMARK） | 输出 writer（EOS 下游） | 语义 |
|---|---|---|---|
| 有界输入 EOS | 执行 | 关闭（SOURCE/MIDDLE） | 有界完整流，下游可提交 |
| 协作取消 | 跳过 | 保留 | 截断流不得伪装完整 |
| 线程中断 | 跳过 | 保留 | 同上 |
| 异常/Error | 跳过 | 保留 | 失败终态，不发送成功 EOS |

固定顺序：

1. 判定输入出口原因。
2. 仅成功 EOS 执行 `operatorChain.finish()`。
3. 成功 EOS **先**执行 `processWatermark(MAX_WATERMARK)`（触发最终窗口、把尾记录送达链尾），**后** `operatorChain.finish()`（head-to-tail 顺序，AR-7(ii) 修复，2026-12-01 审计——缓冲 sink 最后 finish，捕获全部上游尾记录后刷盘；旧的 finish-先行顺序曾使尾部窗口结果被 close() 静默丢弃）。
4. 按角色关闭输出 writer。
5. finally 中关闭算子链与资源。

取消可以正常返回并进入 CANCELED，但不得进入 COMPLETED，也不得向下游发送表示完整结束的 EOS。

## 8. 与 Flink 的差异

| 维度 | Flink | nop-stream |
|---|---|---|
| 图层数 | StreamGraph → JobGraph → ExecutionGraph | GraphIR/Provider → JobGraph → PartitionedPlan/DeploymentPlan → Task |
| 调度模型 | JobManager + TaskManager | LOCAL TaskExecutor；DISTRIBUTED IStreamExecutionDispatcher + Coordinator/TM |
| 数据交换 | Netty + MemorySegments | LOCAL 有界通道；DISTRIBUTED IMessageService |
| 算子模板 | 可序列化算子工厂/实例 | Provider 延迟实例化 |
| Slot 管理 | SlotSharingGroup/CoLocationGroup | 无 |
| Failover | Region-based failover | 基于 checkpoint 的恢复与 region 重启，具体见 failover 设计 |
| 链控制 | 用户可细粒度控制 | 按声明与固定链条件自动判定 |

## 9. 关联设计

| 主题 | 文档 |
|---|---|
| GraphIR 与 Provider 契约 | `graph-ir-and-builder-design.md` |
| 核心 API、算子与身份 | `core-design.md` |
| Checkpoint 与恢复 | `checkpoint-design.md` |
| 数据面传输与背压 | `dataplane-transport-design.md` |
| Failover 与 region 重启 | `failover-design.md` |
| DSL 与 normalize | `stream-dsl-design.md` |
