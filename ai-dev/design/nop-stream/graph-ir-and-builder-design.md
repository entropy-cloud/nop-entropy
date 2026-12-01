# nop-stream 图 IR 与装配层设计

**范围**：`nop-stream/nop-stream-core`（model/graph/datastream/operators）、`nop-stream/nop-stream-flow`（builder）、`nop-stream/nop-stream-runtime`（执行路径与恢复门）、`nop-kernel/nop-xdefs/.../stream/stream.xdef`
**状态**：active（GraphIR 是唯一 canonical 模型；vision、架构基线与执行模型均以本文档为模型层契约）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **管线固定为构造入口 → GraphIR → StreamJobBuilder → Runtime 四段**，每段产物均为纯数据或由纯数据派生。XDSL/Delta、Java DataStream API 与 SQL 是三种平等构造入口，运行时只消费 IR 派生的装配结果，不保留入口来源。
2. **图 IR（GraphIR）是系统语义的唯一事实源**：纯数据、与 DSL 语法无关、可 JSON 序列化、可规范哈希。运行时编译、部署一致性判定、checkpoint 兼容门、状态迁移对照全部以 IR 为对象。
3. **`StreamJobBuilder` 是唯一装配点**：消费 IR，产出「算子 Provider 的连线图」。算子实例化推迟到任务线程的 `setup` 上下文中进行；通用算子的 Java 序列化复制体系已废止。CEP Provider 的专用 helper 不属于通用复制路径，但必须满足逐 subtask 图隔离与共享叶子不可变性证明，其最终收敛由产品 CEP 正确性验收负责。
4. **身份 = 节点 `id`（DSL 必填），或 Java API 路径的确定性派生**；指纹（fingerprint）覆盖拓扑、边、算子种类、keying 与状态 schema。
5. **用户逻辑只有三种形态**：bean 引用（代码原生各执行器都有，经 bean 容器解析）、表达式源码（各执行器自行编译，不做函数二进制下发）、声明式算子。IR 中不出现任何可执行对象。

## 二、背景与动机

GraphIR 与唯一装配点的选择由以下约束共同决定：

- canonical 模型不能从活对象图逆向推导：Transformation、算子工厂与函数实例不可 canonical 序列化，也无法作为跨 JVM 部署与恢复判定对象。
- 算子实例必须按 subtask 延迟创建：函数解引、表达式编译与状态绑定依赖任务上下文，实例及其 Java 序列化副本不能承担部署模板职责。
- 身份与恢复兼容必须覆盖完整结构语义：仅哈希节点名或节点集合无法识别边、分区、窗口、状态 schema 与提交协议变化。
- DSL 语法必须与执行语义分离：keyBy、注册表引用、默认值和虚拟节点在 normalize 阶段收敛，避免同一语义产生多种 canonical 形态。
- 纯数据模型与声明式 Provider 必须保持同一事实源：装配只能消费 IR，不得重新从可执行对象推导另一套拓扑或身份。

同平台的 nop-batch 已用「纯数据模型 → DSL factory → 唯一 builder → 全 Provider 运行时」验证了该形态（`nop-batch/nop-batch-core/src/main/java/io/nop/batch/core/BatchTaskBuilder.java`），本设计将其推广到 DAG 场景，并补上 batch 不需要的 IR 层（batch 单 JVM 无恢复兼容需求；stream 的指纹与恢复判据必须落在可哈希的纯数据层上）。

## 三、核心设计

### 3.1 管线与各段职责

```mermaid
flowchart TD
    A["DSL 模型<br/>(stream.xdef 生成, 可 Delta, 可存 DB/VFS)"] -->|"规范化编译 normalize()"| B["GraphIR<br/>(纯数据, canonical JSON)"]
    C["Java DataStream API<br/>(直接构造入口)"] -->|"方法体内直接构造 IR"| B
    S["SQL 编译器<br/>(声明编译入口)"] -->|"声明 XNode → normalize"| B
    B -->|"兼容判定/指纹/下发一致性"| B
    B -->|"StreamJobBuilder.assemble()"| D["Provider 连线图<br/>(算子 Provider + 通道 + 状态绑定)"]
    D -->|"任务线程 setup(ctx) 实例化"| E["Runtime<br/>(mailbox 任务循环)"]
```

| 段 | 产物 | 职责 | 禁止出现 |
|---|---|---|---|
| DSL 模型 | `_StreamModel`（xdef 生成） | 持久化、Delta 合并、用户表达 | — |
| 规范化编译 | **GraphIR** | 摊平语法糖与引用、显式化默认值、产出唯一语义形态 | Java 对象、函数实例、已解引的 bean |
| Builder | Provider 连线图 | 解析 bean、装配通道/状态/横切关注点 | 改变图拓扑 |
| Runtime | 运行任务 | 按 Provider 构造算子并执行 | 从 DSL/IR 之外获取语义 |

### 3.2 GraphIR 形态契约

IR 是一组 `@DataBean` 纯数据类型（建议落 `io.nop.stream.core.model.graph`），可整体经 `JsonTool` 序列化为 canonical JSON：

- `operators[]`：每个节点 `{id, kind, params, keying?, window?, state[], parallelism, outputs[]}`。
- `streams[]`：命名边 `{id, fromOperator, as/to, partitioning{type,keyExpr?}, schema?}`。**分区是边的属性，不存在 keyBy 虚拟节点**；节点通过 `as` 产出命名流、通过 `input` 绑定消费命名流——插入节点只需改写一个绑定，不需要知道边编号（Delta 友好）。
- `sources[] / sinks[]`：连接器 spec（bean 引用 / split source spec / sink 提交协议声明）。source `params.tableId` 是源级记录变更元数据声明，不是连接器私有参数；空值与缺省均归一为未声明。Provider 必须将其传入 `StreamSourceOperator`，保持值级变更元数据优先；FLIP-27 split-source 路径不应用该静态盖章。
- `states[]`：状态声明 `{name, kind, keySchema, valueSchema, ttl}`——状态是 IR 的一等公民，不是算子运行时的私有约定。CEP、窗口、join、用户 keyed/operator state、source enumerator/reader 位点与 sink participant 持久状态统一由此表达；TTL 是声明中的运行时行为，不属于结构哈希。每个 durable state 必须有唯一名称，并由所属 `GraphNode.states[]` 引用；未声明而实际创建 durable state 的算子必须 typed fail。
- `patterns[]`：CEP 模式 spec（归一化后的 NFA 描述）；一个 CEP 节点可携带多个 pattern 并各自输出命名流。
- `requirements[]`：纯枚举 `StreamRequirement[]`，是运行需求的唯一 canonical 集合；当前完整枚举为 `STATEFUL_PROCESSING`、`KEYED_STATE_PROCESSING`、`SPLITTABLE_SOURCE`、`BUNDLE_FINALIZATION`、`STABLE_INPUT`、`TIME_SORTED_INPUT`、`STRICT_EXACTLY_ONCE`、`EFFECTIVELY_ONCE`、`AT_LEAST_ONCE`、`DURABLE_CHECKPOINT`、`INCREMENTAL_CHECKPOINT`、`UNALIGNED_CHECKPOINT`、`TWO_PHASE_COMMIT_SINK`、`STAGED_ATOMIC_COMMIT_SINK`、`OUTBOX_EPOCH_LOG_SINK`、`DISTRIBUTED_EXECUTION`、`REMOTE_STATE_SERVICE`、`RESCALABLE_STATE`、`PROTOCOL_LEVEL_METRICS`、`SAMPLED_DATA_TRACING`。集合去重后按枚举声明顺序规范化；未知枚举、未知参数化需求或无法满足的需求组合 typed fail。部署偏好可被声明为要求，但不得从环境探测结果反向生成第二份需求语义。

**归一化规则**（`normalize()` 是纯函数，DSL → IR 一次变换）：

| DSL 形态 | IR 归一化结果 |
|---|---|
| `<keyBy>` 顶点 + 边 `partition` 属性 | 合并为边 `partitioning`；keyBy 不再是节点 |
| keyBy 扇出 | 按 downstream 节点 id 排序后展开；首边保留原 id，派生 id 冲突 fail-fast；重排声明不改变 canonical JSON |
| 边级元数据（outputTag/flowControlPolicy/queueCapacity/receiveWindow/packetSize） | 摊平/派生边必须完整保留；不得只复制分区字段 |
| union 多输入 | 逐输入保留原 partitioning；不得统一强制 FORWARD |
| 窗口/触发器/驱逐器/早结果/迟数据/累积模式 | 全量内联；assembly 必须消费，暂不支持则 typed fail-fast |
| `<window strategyRef>` + 子元素覆盖 | WindowSpec 全量内联，无引用、无缺省 |
| `<aggregators>/<joins>/<windowingStrategies>` 注册表 | 就地展开；展开后 IR 不含注册表 |
| sink 的 2PC/提交协议能力 | IR sink spec 携带**显式声明的** participant/commit-protocol 标志；setup 期校验实际 function 能力与声明一致，不一致 fail-fast。参与者在 IR 层是声明而非推导 |
| source/sink 一致性与端到端保证 | producer 从实际 function 能力生成 IR 声明，并投影全局 processing guarantee 与 requirements。Java API 不得写死 `AT_LEAST_ONCE`/`none`；IR 声明与 setup 时实际能力双向校验，严格语义不满足时拒绝而非静默降级 |
| 运行需求 | XDSL/Delta 的显式需求、Java API 的配置与功能语义、SQL 展开后的处理语义均生产同一 `GraphIR.requirements[]`；builder/runtime 只消费 IR，`StreamModel`/`StreamComponents` 的需求列表只能由 IR 投影或用于输入转换，不得独立校验后覆盖 IR |
| `<source tableId>` | 空/缺省归一为未声明；非空声明保留在 `GraphSourceSpec.params.tableId`，Provider 原样传入 source operator，不得在装配边界丢弃 |
| 有状态算子与连接器 | 为每个 durable state 生成 `GraphStateDecl` 和所属节点 `states[]` 引用；内部 stateName 只允许由稳定节点 id + 声明名确定性派生，不得由算子私有常量隐式决定 |
| xdef 默认值 | 显式写全；IR 无隐式缺省语义 |
| bean 名 / xpl 源码 | 原样保留为引用字符串，不解引 |
| 一个 DSL 语义的多种写法 | 归一为唯一形态（canonical form） |

**不变量**：

1. IR 不 import 任何 `io.nop.stream.**.operators`、函数接口或 bean 类型（编译期门禁，core → operators 零依赖方向反转为本设计的可验证判据）。
2. 同一入口内等价语法或显式共享 id/bean/source 身份的 fixture，normalize 结果逐字节相同；不同合法身份命名的等价作业只要求同类型 GraphIR、规范化结构与业务结果一致。
3. IR 的 JSON 形态本身即持久化形态；金样文件入库作回归钉。
4. **声明字段消费或显式失败**：normalize 写入 IR 的每个语义字段都必须由 assembly/runtime 消费；暂不支持的字段不得静默丢弃或降级。
5. **状态声明闭环**：XDSL/Delta、Java API 与 SQL 三个入口都必须产出完整 durable state 声明及节点引用；Provider setup 以声明集合校验实际创建/恢复的 state 集合，缺声明、悬空引用、重名或 schema 不一致均 typed fail。空 `states[]` 只允许用于可证明无 durable state 的节点，不能作为有状态算子的默认占位。
6. **需求与能力闭环**：requirements 必须由三入口完整生产、稳定排序、全枚举校验并被 builder/runtime 消费；source 的 `consistencyCapability` 与 sink 的 `consistencyCapability`/`commitProtocol` 是实际能力的纯数据声明。声明强于实际能力时 fail-closed，实际能力变化而未同步声明时也 fail-closed。runtime metrics 暴露请求语义与实际语义，运行语义只能低于请求语义，不得以低能力端点冒充严格保证。

### 3.3 指纹与兼容门

- `GraphIRFingerprint = SHA-256(canonicalJson(hashFace))`。`hashFace` 是 GraphIR 的结构投影，参与哈希的字段固定为：`hashFaceVersion`/IR version；节点 `id`、`kind`、`parallelism`、`parallelismLocked`、输入/输出绑定、`participant`、可选 `shardable`、keying、window、稳定排序的状态名引用；边 `id`、from/to、partitioning 与可选 `outputTag`；source 的 `id`/`parallelism`/`shardable`、`consistencyCapability` 与按 kind 版本化白名单投影的恢复语义参数；sink 的 `id`/`parallelism`/`participant`/`commitProtocol`、`consistencyCapability` 与按 kind 版本化白名单投影的提交语义参数；顶层状态声明的 `name`/`kind`/`keySchema`/`valueSchema`；规范排序的 requirements；CEP patterns 的 `id`、所属 `operatorId`、`output` 与规范化 NFA 结构投影，包含 quantifier、within 及会改变 NFA/状态布局的声明字段。集合按稳定 id/name/枚举顺序排序。
- **结构参数投影规则**：`GraphNode.params` 不得整体原样哈希，也不得整体忽略。按 kind 建立版本化的参数分类：逻辑引用/显示名/xpl 源码与流控调优参数排除；会改变持久状态布局、key group、窗口解释、join 匹配/超时、source/sink 恢复位点或提交边界的参数必须投影。此类参数优先提升为 typed spec；暂留 params 时只能按该 kind 的显式结构参数白名单投影。未知参数或无法分类的状态参数 typed fail，禁止以“当前未投影”放行恢复。join window/timeout 必须有正反指纹例，NFA/pattern 与状态参数变化必须产生不同摘要。
- **连接器参数分类**：连接器参数不是同一语义类别，禁止“一律排除”或“一律投影”。恢复/提交语义参数（例如 topic 与分区集合、起始 offset、split 边界、ledger namespace/table、epoch/transaction 边界及 commit ordering）必须进入按 connector kind 版本化的 typed spec 或显式白名单；连接地址、凭据/密钥、证书路径、网络重试/池大小等连接与部署参数不得进入指纹。变更恢复位点或提交边界必须拒绝既有 checkpoint，凭据或连接目标变更不改变结构指纹；参数无法分类、缺恢复边界或冲突边界 typed fail。正反例至少覆盖 topic/分区变化、起始 offset 变化、ledger namespace 变化、连接地址变化与凭据轮换。
- 以下字段不参与结构哈希：bean 名、xpl 源码、连接地址/凭据/网络调优等连接与部署参数、边流控/容量等部署调优参数、lifecycle 回调与状态 TTL。CEP condition 的表达式源码作为引用不直接哈希，但其规范化后的 NFA 拓扑与 quantifier/within 必须进入投影。逻辑实现变更不等于结构变更；影响状态布局或部署合法性的新字段进入 hashFace 时必须升位 `hashFaceVersion`，不得静默改变既有恢复结论。新增 patterns 与 requirements 结构投影将使当前 `ir-fp-2` 升位，旧指纹按显式不兼容处理。
- 摘要算法取 SHA-256 而非更快的非加密 hash：指纹只在构建/恢复时对 canonical JSON 计算一次，碰撞后果是静默状态损坏，需要全宽抗意外碰撞，并须跨 JVM/版本逐字节稳定。指纹为不可变数据，构建时算一次、热路径只传摘要。
- 恢复门（`RestoreGates`）切换为比对 IR 指纹；不兼容即 fail-fast，给出结构差异摘要（新增/删除/变更的节点与状态）。
- **恢复门单入口**：coordinator、本地 checkpoint 与 TM 恢复必须经同一门禁入口消费当前作业 IR 指纹与 manifest 指纹。legacy manifest 仅携带 v1 指纹时按显式 legacy 规则处理；manifest 携带 IR 指纹而当前作业缺失 IR 指纹时 fail-closed，禁止以「无指纹可比的静默放行」恢复。
- 指纹带版本号；跨版本按显式迁移流程处理，不做静默兼容。

### 3.4 身份

- DSL 节点 `id` 是稳定身份（由现有 xdef 必填契约保证）；checkpoint 状态路径、ledger 命名、指标标签统一使用 `id`。
- Java API 节点使用显式 uid，或按稳定调用路径确定性派生 id；派生规则必须对外文档化，插入无关节点不得改变既有节点 id。仅按算子名与可变出现序号派生不足以满足稳定身份，必须提供插入节点后 id 不变的正反例。
- 所有节点身份只能来自 DSL 必填 `id`、Java API 显式 uid 或稳定调用路径派生；显示名、运行期 attempt 身份不得进入持久状态路径。

### 3.5 `StreamJobBuilder` 与 Provider 契约

- `StreamJobBuilder`（`io.nop.stream.core`）：唯一装配点。输入 IR 与装配上下文（bean 容器、类型注册表），输出 `JobAssembly`（Provider 连线图 + 通道绑定 + 状态绑定）。
- `JobVertex` 的模板 `operatorChains` 与 `chainProvider` 互斥。所有运行时消费者（本地计划、远程计划、TM 部署、region 重启、checkpoint/2PC/enumerator 探测）必须经统一 Provider 访问契约取链；兼容层之外禁止直接依赖 `getOperatorChains().get(0)`。探测优先消费 IR/装配声明，需要 live 链时必须在任务线程 setup 后执行。
- 算子契约从「实例 + `copyForSubtask`」改为 **Provider**：

```mermaid
flowchart LR
    S1["OperatorProvider<br/>(IR 节点 spec)"] -->|"setup(SubtaskCtx)"| O1["算子实例<br/>(单 subtask 私有)"]
    S1 -->|"setup(SubtaskCtx)"| O2["算子实例<br/>(另一 subtask 私有)"]
    SubtaskCtx["SubtaskCtx: subtaskIndex / stateBackend / beanContainer / 编译缓存"]
```

- `setup` 内完成 bean 解引、xpl 编译（按源码哈希缓存）、状态绑定；跨 JVM 不传输任何函数字节——各执行器独立加载 DSL → IR → setup，一致性由 IR 指纹判定（部署模型与 owner 原则一致：代码原生各执行器都有）。
- 由此废止通用 `copyForSubtask` 三态重载、通用 `SerializationRoundTripCopy`、`OperatorChain.deepCopy` 的序列化路径与 `SimpleStreamOperatorFactory` 的序列化复制分支。CEP Provider 内同名专用 `SHAREABLE_LEAF_POOL` 是唯一显式例外：只允许共享不可变、无 RichFunction 生命周期且不携带 subtask 状态的编译函数叶子，周围条件图必须逐 subtask 私有；不满足条件时 setup fail-closed。该例外不得被描述为通用复制体系仍然保留，也不得在缺少隔离与不可变性证据时关闭 CEP 正确性验收。
- 横切关注点（checkpoint 回调、状态绑定、watermark 传播、指标）在 builder 中按显式顺序装配为节点级接线步骤，替代埋在 `AbstractStreamOperator`/任务主循环中的隐式接线。**`setup(SubtaskCtx)` 内固定装配顺序**：① 函数解引 / 每子任务函数实例化（bean/xpl 解引，有状态函数经 `PerSubtaskFactory` 声明每 subtask 独立实例；RichFunction 未声明语义 fail-closed）；② 部署身份绑定（指标 scope、2PC ledger namespace，取自 SubtaskCtx.location）；③ 状态声明作为配置携带——keyed/operator 状态后端在任务线程 `open()` 中按子任务配置（同现状）。timer/watermark 服务由任务 invokable 在 setup 后注入；checkpoint 回调注册顺序为任务级接线契约，不变。
- **构建期算子实例依赖的安置**：`GraphExecutionPlan` 在 plan build 期只消费声明属性，不实例化或复制算子链。source/sink 节点带 shardable 声明；普通 transform 节点的 UDF 分片能力由 builder 在装配期对 bean 类做类型探测（`ParallelismCheckable` 实现检查，类在 classpath 上、无需实例化），探测结果写入 IR spec 并可被 DSL 显式声明覆盖。并行度合法性在 builder/plan 构建期按声明校验；setup 期声明与实际能力不一致 fail-closed。计划持有 Provider，实例仅在任务线程 setup 时创建。
- **连接器能力投影**：Java producer 必须从 `SourceFunction.getSourceConsistency()` 生成 `GraphSourceSpec.params.consistencyCapability`，从 `SinkFunction.getSinkConsistency()` 生成 sink 能力，并按能力精确映射提交协议：`TWO_PHASE_COMMIT → two-phase-commit`、`STAGED_ATOMIC_COMMIT → staged-atomic-commit`、`OUTBOX_EPOCH_LOG → outbox-epoch-log`，其余能力为 `none`；2PC/participant 标志与对应 requirement 不得仅靠 `instanceof TwoPhaseCommitSinkFunction` 旁路声明。DSL 使用既有 commit-protocol 名称，但其规范化后的能力集合必须与 Java 路径一致。声明与 setup 实际能力做双向包含校验，不允许实际能力提高后隐式扩大恢复承诺。全局 `STRICT_EXACTLY_ONCE` 仅在 source 可重放/事务读取且 sink 具备原子提交能力时成立；不满足时 normalize/assembly/runtime 任一入口均 typed fail，实际语义通过 metrics 暴露。

### 3.6 DSL 层调整

- `stream.xdef`：节点 `id` 必填；`<source>` 连接器元素与算子函数体元素分离（连接器体统一 `<script>`，消除一词两义）；`<keyBy>` 保留为语法糖（normalize 摊平）；窗口注册表允许内联展开；`broadcast` 属性改为可选（缺省即非法语义删除默认值伪装）。
- 一个 `<cep>` 节点允许多 pattern、各自输出命名流，多模式无需复制整条链。
- SQL 编译器（`nop-stream-sql`）的主 SPI 直接产出声明节点树 XNode；`SqlIrExpander` 必须在 normalize 前发现并展开顶层 `<sql>` 与 `<transforms>` 内的 `<sqlTransform>`，随后由同一 normalizer 产出 GraphIR。禁止把 XML 文本回读或 Transformation 活对象图当作中间 canonical 模型；两类 SQL 入口都必须有 normalize → IR launch → sink 输出的端到端证据。

### 3.7 DataStream API 定位

DataStream API 保留为 **IR 的简便构造器**：每个 API 方法在方法体内直接产出 IR 节点与边。union 为多输入运算，必须逐输入保留上游 partitioning 与边级元数据，不得统一改写为 FORWARD。编译目标是 sink 可达子图；若仍存在无法处理的断连节点，必须显式失败而非整图盲编译。**`Transformation` 活对象图不作为 normalize 的输入**——窗口 assigner/trigger、CEP Pattern 等语义一旦进入算子工厂实例便不可逆地丢失声明形态；Transformation 图不是 canonical 模型，也不进入执行路径。程序化用户也可以直接构建 IR。运行时不存在 DataStream API 形态。

### 3.8 范围边界（本设计不覆盖）

- checkpoint 协议本体（barrier 对齐 / 静默式快照的取舍）不在本设计内，见 `checkpoint-design.md` 与 `checkpoint-engine-convergence.md`。
- **`PartitionedPlan` 保留**，它是 GraphIR 与 Provider 装配结果派生的并行度、边分区、状态路由和 checkpoint 路由执行视图；语义声明仍只来自 GraphIR，计划不得反向引入第二事实源。其生成输入固定为 GraphIR 与 StreamJobBuilder 的装配结果，身份字段取 IR 节点 id。执行路径收敛（LOCAL/DISTRIBUTED 三处组装分叉的消除）与本设计正交，归其既有裁决线，见对应 roadmap。
- 分布式形态（JobCoordinator/TaskManager vs 分区归属 worker）为独立人审决策点，未定前本设计兼容两种形态（IR 与 Provider 层对形态无假设）。

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| 以 builder 闭包状态充当编译产物（batch 同款，不建 IR） | batch 单 JVM、每次执行重建，一致性天然成立；stream 的指纹/Delta/恢复兼容判据必须落在可哈希纯数据上，闭包无法承担 |
| 保持 `Transformation` 图为 canonical、仅修补指纹 | 活对象图不可序列化下发、不可 canonical 化，指纹永远只能哈希名字；修补不改变「模型被绕过」的结构 |
| Flink 式函数二进制序列化下发 | 违反部署模型（代码原生 + bean 容器 + DSL 加载）；且 xpl 编译产物不可序列化是平台级事实 |
| 整体重写 runtime 后再换模型 | 「先 runtime 后模型」正是被 vision 收敛路径禁止的顺序；IR 层可绞杀式接入，旧路径以差分钉并行验证后摘除 |
| IR 直接复用 DSL 模型（`_StreamModel` 即 IR） | DSL 模型含语法糖、注册表引用、隐式默认值、虚拟节点——同一语义多种写法导致指纹不稳定，Delta 语义判定困难；规范化正是两者的分界 |

## 五、与已有设计的关系

- `00-vision.md`：定义产品目标与不可违反约束；本文档落实其 GraphIR canonical、稳定身份、Delta 归一化与 Provider 运行时契约。两者冲突时，产品目标以 vision 为准，模型与装配形态以本文档为准。
- `core-design.md`、`graph-model-design.md`：定义运行时任务、算子链、计划与恢复执行语义；其模型输入统一为本文档的 GraphIR/StreamJobBuilder/Provider，不再定义第二套 canonical 模型。
- `stream-dsl-design.md`：定义 DSL 词汇、 normalize 映射与 Java API/XDSL/Delta 的 GraphIR 构造契约；三入口的 canonical 产物均为 GraphIR。
- `01-architecture-baseline.md`、`README.md`：架构导航与模块边界视图，以 vision 和本文档为模型层权威，不得复制或改写 GraphIR 契约。
- `checkpoint-engine-convergence.md`：恢复门切换为 IR 指纹是双驱动面收敛的一致性增强，协议本体不变。
- `nop-stream-design-goal-closure-roadmap.md`：以 vision 五条成功标准收口产品目标；本设计对应 `nop-stream-graph-ir-roadmap.md`，其 M1—M4 是产品目标收口的硬前置而非替代。
- `nop-batch`（`BatchTaskBuilder`）：Provider 延迟实例化与唯一装配点形态的平台内参照实现；差异（IR 层的必要性）见 §二。
