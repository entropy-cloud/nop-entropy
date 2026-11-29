# nop-stream 核心引擎设计

> Status: active

本文档定义 GraphIR 之上的 DataStream API、算子、身份、函数与状态契约。GraphIR 的字段、归一化、指纹和 Provider 装配契约以 `graph-ir-and-builder-design.md` 为准；产品目标与不变量以 `00-vision.md` 为准。

## 1. GraphIR 构造与能力声明

### 1.1 canonical 模型边界

所有入口最终生成同一类 GraphIR：

- Java DataStream API 在方法调用中直接添加 IR 节点与边。
- XDSL 与 Delta 先合并为 DSL 模型，再由 normalize 一次生成 GraphIR。
- SQL 编译器先产出声明节点树 XNode，再由同一 normalizer 生成 GraphIR，不生成第二套执行模型。

Transformation、算子工厂和函数实例不是 canonical 模型，不得进入 normalize 输入、部署模板或恢复指纹。StreamJobBuilder 是唯一装配点，运行时只消费 IR 派生的 Provider 连线图。

### 1.2 StreamRequirement：能力声明

```java
enum StreamRequirement {
    STATEFUL_PROCESSING,
    KEYED_STATE_PROCESSING,

    SPLITTABLE_SOURCE,
    BUNDLE_FINALIZATION,
    STABLE_INPUT,
    TIME_SORTED_INPUT,

    STRICT_EXACTLY_ONCE,
    EFFECTIVELY_ONCE,
    AT_LEAST_ONCE,

    DURABLE_CHECKPOINT,
    INCREMENTAL_CHECKPOINT,
    UNALIGNED_CHECKPOINT,

    TWO_PHASE_COMMIT_SINK,
    STAGED_ATOMIC_COMMIT_SINK,
    OUTBOX_EPOCH_LOG_SINK,

    DISTRIBUTED_EXECUTION,
    REMOTE_STATE_SERVICE,
    RESCALABLE_STATE,

    PROTOCOL_LEVEL_METRICS,
    SAMPLED_DATA_TRACING,
}
```

requirement 是 GraphIR/部署描述中的纯数据声明，编译期与运行期均须校验：

| 阶段 | 规则 |
|---|---|
| normalize/compile | 检查 requirement 与 source/sink 能力是否匹配；未知 requirement 不得静默忽略 |
| assembly | 检查 Provider、状态后端、checkpoint storage、flow-control 与 transport 是否满足声明 |
| setup/runtime | 核对实际能力与声明；不一致时 fail-closed，不得自动降级语义等级 |

`STRICT_EXACTLY_ONCE` 只有在 source 可重放、sink 具备严格提交能力且 checkpoint 协议满足约束时才允许声明。

### 1.3 StreamBackendCapability：后端能力声明

```java
class StreamBackendCapability {
    Set<StreamRequirement> supportedRequirements;
    Set<StateBackendType> supportedStateBackends;
    Set<CheckpointStorageType> supportedCheckpointStorages;
    Set<FlowControlPolicy> supportedFlowControlPolicies;
    boolean supportsDistributedExecution;
    boolean supportsRemoteStateService;
    boolean supportsRescale;
}
```

后端通过能力声明表达支持边界。本地与分布式后端可以共享同一套 IR、Provider 和算子语义；不支持的能力必须显式拒绝，不得以静默回退改变作业语义。

### 1.4 指纹

`GraphIRFingerprint` 是唯一结构指纹，计算规则、hashFace 字段、版本升位与恢复门语义见 `graph-ir-and-builder-design.md` §3.3。`PartitionedPlan` 与 `EpochManifest` 消费该指纹，不再维护 StreamModelFingerprint 或 dagTopologyHash 语义。

## 2. DataStream API

### 2.1 定位

DataStream API 是 GraphIR 的编程构造器，保留与 Flink 相近的命名以降低迁移成本。它不是第二套 canonical 模型，也不生成 Transformation DAG 执行路径。

### 2.2 流类型层次

```text
DataStream<T>                     基础数据流
  ├── map() → SingleOutputStreamOperator<R>
  ├── filter() → SingleOutputStreamOperator<T>
  ├── flatMap() → SingleOutputStreamOperator<R>
  ├── keyBy(key) → KeyedStream<T, K>
  └── addSink() / print()

KeyedStream<T, KEY>               按键分区流
  ├── timeWindow(size) → WindowedStream<T, K, TimeWindow>
  ├── timeWindow(size, slide) → WindowedStream<T, K, TimeWindow>
  ├── countWindow(size) → WindowedStream<T, K, GlobalWindow>
  └── 继承 DataStream 的操作

WindowedStream<T, K, W>           窗口化流
  ├── apply(WindowFunction)
  ├── aggregate(AggregateFunction)
  ├── reduce(ReduceFunction)
  └── transform(name, typeInfo, operator)
```

窗口 API 将 assigner、trigger、evictor、函数引用与允许迟数据等语义写入 IR 的 window/state 声明。具体 `WindowOperator` Provider 由 StreamJobBuilder 在装配期解析，subtask setup 时实例化。缺少满足声明的 Provider 时必须 typed fail，不得回退到不参与 checkpoint 的简化实现。

### 2.3 图构造规则

- 每个 API 操作直接生成 IR 节点或边；keyBy 归一化为边 partitioning，不产生虚拟执行节点。
- union 必须逐输入保留上游 partitioning 与边级元数据，不得统一改写为 FORWARD。
- 多输出 CEP 使用命名流绑定；每个 pattern 的输出是独立 IR 流。
- 编译目标是 sink 可达子图；无法处理的断连节点必须显式失败。
- Delta 只修改 DSL 模型并重新 normalize，不得在 API 活对象或 runtime object 上 patch 语义。

### 2.4 执行入口

`StreamExecutionEnvironment` 负责构造入口、设置部署模式并触发编译装配：

```text
execute(jobName)
  ├── 生成 GraphIR（API 直接构造，或 DSL/SQL normalize）
  ├── StreamJobBuilder.assemble(ir, context)
  ├── JobGraph + Provider 连线图
  ├── PartitionedPlan → DeploymentPlan
  ├── 按 deploymentMode 分发（LOCAL / DISTRIBUTED）
  └── Provider setup → Task 执行 → StreamExecutionResult
```

| 部署模式 | 语义 |
|---|---|
| `LOCAL` | 单进程线程池执行，由 TaskExecutor 管理 |
| `DISTRIBUTED` | 多 TaskManager 实例，由 IStreamExecutionDispatcher 分发 |

```java
interface IStreamExecutionDispatcher {
    boolean supportsDeploymentMode(DeploymentMode mode);
    StreamExecutionResult execute(JobGraph, PartitionedPlan, DeploymentPlan) throws Exception;
}
```

执行计划持有 Provider，不在 plan build 期实例化或复制算子链。source/sink 分片能力、transform UDF 分片能力和并行度锁定均以声明属性进入构建期校验；setup 期发现声明与实际能力不一致时 fail-closed。

## 3. 算子模型

### 3.1 核心接口

```text
StreamOperator<OUT>                生命周期、checkpoint、key context
  └── OneInputStreamOperator<IN, OUT>
        ├── StreamSourceOperator<T>
        ├── StreamSinkOperator<T>
        ├── StreamMap<IN, OUT>
        ├── StreamFilter<IN>
        ├── StreamFlatMap<IN, OUT>
        └── WindowOperator<K, IN, ACC, OUT, W>

OperatorProvider                    消费 IR 节点 spec，在 setup(SubtaskCtx) 创建算子
ChainingStrategy                    ALWAYS / NEVER / HEAD / HEAD_WITH_SOURCES
```

Provider 是部署与运行时的唯一算子实例入口。同一 Provider 可为不同 subtask 创建私有实例；跨 JVM 不传函数字节，各执行器独立加载代码、解析 bean 并编译表达式。

### 3.2 生命周期

```text
Provider.setup(SubtaskCtx)
  → open()                初始化状态后端、timer service 等
  → processElement()      处理数据
  → processWatermark()    推进事件时间
  → finish()              有界输入结束
  → close()               释放资源
```

### 3.3 Output

算子通过 `Output<StreamRecord<T>>` 向下游推数据：

| 实现 | 用途 |
|---|---|
| `ChainingOutput<T>` | 链内直接调用下游算子 |
| `KeyExtractingOutput<T>` | 链内 key 提取 |
| `TimestampedCollector<T>` | 携带时间戳的窗口输出 |
| `RecordWriterOutput<T>` | 跨 Task 写入 ResultPartition |

### 3.4 算子链

链化由 Provider 连线图表达，同一链内算子共享 Task 线程并按顺序执行。链化必须保持分区、并行度、输出与 checkpoint 语义；不得为了链化改写 IR 边分区或合并不同并行度。JobVertex 的模板链与 Provider 互斥，所有消费者通过统一 Provider 访问契约取链。

## 4. 稳定身份体系

所有持久状态必须有稳定身份，状态路径不得包含 `deploymentId`、`runId` 或 `attemptId`。

| 身份 | 作用域 | 生成规则 |
|---|---|---|
| `operatorId` | 算子级 | DSL 节点 `id`，或 Java API 的确定性路径派生 |
| `taskId` | Task 实例级 | `TaskLocation(jobId, pipelineId, vertexId, taskIndex)` |
| `pipelineId` | 管线级 | 作业内管线路由 |
| `checkpointNamespace` | checkpoint 级 | savepoint 隔离命名空间 |
| `StateShard` | 状态路由级 | keyed state 的确定性分片 |

`TaskLocation.vertexId` 使用 IR 节点稳定身份。状态恢复按 `operatorId + subtaskIndex + keyGroupId + stateName` 路由；`key → keyGroupId` 只依赖 job-global `maxParallelism`。

## 5. 函数接口

| 接口 | 用途 | 语义 |
|---|---|---|
| `MapFunction<IN, OUT>` | 映射 | 1 → 1 |
| `FlatMapFunction<IN, OUT>` | 扁平映射 | 1 → 0..N |
| `FilterFunction<IN>` | 过滤 | 1 → 0..1 |
| `KeySelector<IN, KEY>` | 键提取 | 1 → KEY |
| `ReduceFunction<T>` | 归约 | 2 → 1 |
| `AggregateFunction<IN, ACC, OUT>` | 聚合 | IN → ACC → OUT |
| `WindowFunction<IN, OUT, KEY, W>` | 窗口计算 | Iterable<IN> → OUT |
| `SourceFunction<T>` | 数据源 | → N |
| `SinkFunction<T>` | 输出 | IN → void |

IR 只保存 bean 名或表达式源码引用，不保存函数实例。接口可以保留 `Serializable` 以兼容既有 API，但部署与恢复不得依赖跨 JVM 函数序列化。每个 subtask 的函数实例由 Provider setup 创建；有状态函数必须声明每 subtask 独立实例语义，否则 fail-closed。

## 6. Side Output

Side output 是带稳定 `OutputTag` 的额外输出流，IR 边通过 `outputTag` 表达。其契约为：

1. 链内 `Output.collect(OutputTag, record)` 必须转发到注册消费者，无消费者时 fail-fast。
2. 跨 Task 时构造 side-output 元素，经统一 RecordWriter/数据通道广播到下游；消费端按 tag 路由到注册消费者，无消费者时 fail-fast。
3. side-output 元素不得被误判为主记录，也不得改变主输出的 partitioner 语义。
4. side-output 的 checkpoint/materialization 能力必须显式声明；未声明强一致能力时，不得把主数据流的 exactly-once 结论自动延伸到 side output。

## 7. Operator State

Operator State 是非键控状态，作用于单个 subtask，典型用途包括 source split offset、partition 分配、合并窗口元数据与 CDC 快照进度。

| 维度 | Keyed State | Operator State |
|---|---|---|
| 范围 | 每个 key 独立 | 每个 subtask 全局 |
| 分片 | 按 StateShard 确定性分片 | 按 subtask 实例 |
| 恢复 | key → shard 确定性路由 | SPLIT_DISTRIBUTE / UNION / BROADCAST |

| 重分布模式 | 语义 |
|---|---|
| `NONE` | 保持原 subtask 对应关系 |
| `SPLIT_DISTRIBUTE` | 按 subtask index 分配 |
| `UNION` | 每个新 subtask 获取全集并自行过滤 |
| `BROADCAST` | 每个新 subtask 获取相同副本 |

Operator State 参与 `TaskEpochSnapshot`，恢复时由执行图注入 `RedistributionMode`。source offset 必须使用 Operator State，不能用 keyed state 的 fake key 替代。participant/commit-protocol 以 IR 声明为准，不再由 StreamComponents 注册表推导。

## 8. 关联设计

| 主题 | 文档 |
|---|---|
| GraphIR、归一化、指纹、Provider | `graph-ir-and-builder-design.md` |
| 图模型、JobGraph、Task 执行 | `graph-model-design.md` |
| Checkpoint 与 Exactly-Once | `checkpoint-design.md` |
| 状态管理、StateShard、序列化 | `state-management-design.md` |
| 状态编码与恢复 | `state-encoding-and-restore-design.md` |
| 时间与 Watermark | `time-model-design.md` |
| 窗口机制 | `window-design.md` |
| XDSL、Java API、Delta 映射 | `stream-dsl-design.md` |
