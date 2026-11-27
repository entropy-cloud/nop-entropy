# nop-stream 图 IR 与装配层设计

**范围**：`nop-stream/nop-stream-core`（model/graph/datastream/operators）、`nop-stream/nop-stream-flow`（builder）、`nop-stream/nop-stream-runtime`（执行路径与恢复门）、`nop-kernel/nop-xdefs/.../stream/stream.xdef`
**状态**：active（GraphIR 取代 StreamModel canonical 属 vision §六决策点 #1 的新变更请求；owner 已将本变更的裁定授予双独立子 agent 共识机制，共识已达成——两轮对抗审查终态 0 Blocker、0 未修复 Major，证据见 AI 开发记录区当日 log。vision §六的正式措辞随动修订归 roadmap 收口项）

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **管线固定为 DSL → 图 IR → Builder → Runtime 四段**，每段产物均为纯数据或由纯数据派生；DSL 是唯一核心入口，DataStream API 只是构造 IR 的简便外围手段。
2. **图 IR（GraphIR）是系统语义的唯一事实源**：纯数据、与 DSL 语法无关、可 JSON 序列化、可规范哈希。运行时编译、部署一致性判定、checkpoint 兼容门、状态迁移对照全部以 IR 为对象。
3. **`StreamJobBuilder` 是唯一装配点**：消费 IR，产出「算子 Provider 的连线图」。算子实例化推迟到任务线程的 `setup` 上下文中进行；不存在基于 Java 序列化的算子复制。
4. **身份 = 节点 `id`（DSL 必填），或 Java API 路径的确定性派生**；指纹（fingerprint）覆盖拓扑、边、算子种类、keying 与状态 schema。
5. **用户逻辑只有三种形态**：bean 引用（代码原生各执行器都有，经 bean 容器解析）、表达式源码（各执行器自行编译，不做函数二进制下发）、声明式算子。IR 中不出现任何可执行对象。

## 二、背景与动机

当前实现存在四类与「DSL 为核」原则相悖的结构性事实（锚点为现状代码）：

- 编译管线输入是 sink `Transformation` 列表，`StreamModel` 在图建成后由 `populateStreamModel` 逆推产生并挂到图上——模型是被绕过的旁路产物（`core/graph/StreamGraphGenerator.java:112-141`）。
- 算子在生成 `JobGraph` 时即被实例化塞入顶点，per-subtask 复制依赖 Java 序列化往返（`core/jobgraph/JobGraphGenerator.java:461-471`；`core/operators/AbstractStreamOperator.java:103-115`）；不可序列化的 xpl 编译产物靠 JVM 内静态池打桩（`core/util/SerializationRoundTripCopy.java:142-165`）。
- 拓扑指纹只哈希节点键集合、不含边（`core/model/StreamModel.java:80-82`），恢复门据此放行（`runtime/checkpoint/core/RestoreGates.java:54-57`）；算子无 `uid` API，身份为「显示名 + 出现序号」（`core/environment/StreamExecutionEnvironment.java:868-880`）。
- `keyBy` 虚拟顶点与边分区策略双轨表达同一语义；窗口配置散布于注册表与节点子元素两处；默认值语义隐式（`xdef/stream/stream.xdef`）。

同平台的 nop-batch 已用「纯数据模型 → DSL factory → 唯一 builder → 全 Provider 运行时」验证了该形态（`nop-batch/nop-batch-core/src/main/java/io/nop/batch/core/BatchTaskBuilder.java`），本设计将其推广到 DAG 场景，并补上 batch 不需要的 IR 层（batch 单 JVM 无恢复兼容需求；stream 的指纹与恢复判据必须落在可哈希的纯数据层上）。

## 三、核心设计

### 3.1 管线与各段职责

```mermaid
flowchart TD
    A["DSL 模型<br/>(stream.xdef 生成, 可 Delta, 可存 DB/VFS)"] -->|"规范化编译 normalize()"| B["GraphIR<br/>(纯数据, canonical JSON)"]
    C["Java DataStream API<br/>(外围简便手段)"] -->|"方法体内直接构造 IR"| B
    S["SQL 编译器"] -->|"直接降到 IR"| B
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
- `sources[] / sinks[]`：连接器 spec（bean 引用 / split source spec / sink 提交协议声明）。
- `states[]`：状态声明 `{name, kind, keySchema, valueSchema, ttl}`——状态是 IR 的一等公民，不是算子运行时的私有约定。CEP、窗口、用户 keyed state 同一表达。
- `patterns[]`：CEP 模式 spec（归一化后的 NFA 描述）；一个 CEP 节点可携带多个 pattern 并各自输出命名流。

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
| sink 的 2PC/提交协议能力（现状由运行时探测 function 实例得出，`core/graph/StreamGraphGenerator.java:159-161`） | IR sink spec 携带**显式声明的** participant/commit-protocol 标志；setup 期校验实际 function 能力与声明一致，不一致 fail-fast。参与者在 IR 层是声明而非推导 |
| xdef 默认值 | 显式写全；IR 无隐式缺省语义 |
| bean 名 / xpl 源码 | 原样保留为引用字符串，不解引 |
| 一个 DSL 语义的多种写法 | 归一为唯一形态（canonical form） |

**不变量**：

1. IR 不 import 任何 `io.nop.stream.**.operators`、函数接口或 bean 类型（编译期门禁，core → operators 零依赖方向反转为本设计的可验证判据）。
2. 相同语义的 DSL 无论怎么写，normalize 结果逐字节相同（canonical form 是指纹的前提）。
3. IR 的 JSON 形态本身即持久化形态；金样文件入库作回归钉。
4. **声明字段消费或显式失败**：normalize 写入 IR 的每个语义字段都必须由 assembly/runtime 消费；暂不支持的字段不得静默丢弃或降级。

### 3.3 指纹与兼容门

- `GraphIRFingerprint = SHA-256(canonicalJson(IR))`，参与哈希的字段：拓扑（节点 id + kind + 边集 + partitioning）、keying、`states[]` 的 schema、sink/source 的声明式 participant/commit-protocol 标志。**bean 引用与表达式源码不参与结构哈希**（逻辑变更不等于结构变更，单独立项的显式迁移才允许状态变更）。摘要算法取 SHA-256 而非更快的非加密 hash（xxHash/Murmur）：指纹只在构建/恢复时对 canonical JSON 计算一次（序列化本身才是成本大头，速度不敏感）；它是恢复兼容门的判据，碰撞后果是静默状态损坏，需要全宽抗意外碰撞；且须跨 JVM/版本/年份逐字节稳定（`MessageDigest` 规范保证，与既有 `StreamModelFingerprint`/`SerializerFingerprint` 的算法约定一致）。指纹为不可变数据，构建时算一次、热路径只传摘要。
- 恢复门（`RestoreGates`）切换为比对 IR 指纹；不兼容即 fail-fast，给出结构差异摘要（新增/删除/变更的节点与状态）。
- **恢复门单入口**：coordinator、本地 checkpoint 与 TM 恢复必须经同一门禁入口消费当前作业 IR 指纹与 manifest 指纹。legacy manifest 仅携带 v1 指纹时按显式 legacy 规则处理；manifest 携带 IR 指纹而当前作业缺失 IR 指纹时 fail-closed，禁止以「无指纹可比的静默放行」恢复。
- 指纹带版本号；跨版本按显式迁移流程处理，不做静默兼容。

### 3.4 身份

- DSL 节点 `id` 是稳定身份（由现有 xdef 必填契约保证）；checkpoint 状态路径、ledger 命名、指标标签统一使用 `id`。
- Java API 构建的节点按「构建调用路径」确定性派生 id（等价于 DSL 路径），派生规则对外文档化。
- 删除「显示名 + 出现序号」的隐式身份（现状 `core/environment/StreamExecutionEnvironment.java:868-880` 的机制废止）。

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
- 由此废止：`copyForSubtask` 三态重载、`SerializationRoundTripCopy` 与 `SHAREABLE_LEAF_POOL`、`OperatorChain.deepCopy` 的序列化路径、`SimpleStreamOperatorFactory` 的序列化复制分支。
- 横切关注点（checkpoint 回调、状态绑定、watermark 传播、指标）在 builder 中按显式顺序装配为节点级接线步骤，替代埋在 `AbstractStreamOperator`/任务主循环中的隐式接线。**`setup(SubtaskCtx)` 内固定装配顺序**：① 函数解引 / 每子任务函数实例化（bean/xpl 解引，有状态函数经 `PerSubtaskFactory` 声明每 subtask 独立实例；RichFunction 未声明语义 fail-closed）；② 部署身份绑定（指标 scope、2PC ledger namespace，取自 SubtaskCtx.location）；③ 状态声明作为配置携带——keyed/operator 状态后端在任务线程 `open()` 中按子任务配置（同现状）。timer/watermark 服务由任务 invokable 在 setup 后注入；checkpoint 回调注册顺序为任务级接线契约，不变。
- **构建期算子实例依赖的安置**：现状 `GraphExecutionPlan` 在 plan build 期对算子链实例做能力检查与按 subtask 复制（`core/execution/GraphExecutionPlan.java:576-608` 的 `ParallelismCheckable` 检查覆盖三分支——`StreamSourceOperator`、`SourceReaderOperator`、`AbstractUdfStreamOperator` 的 UDF 兜底分支；`:488-490` 的 `deepCopy`）。Provider 化后的落位：**全部三个分支映射为 IR spec 的声明属性**——source/sink 节点带 shardable 声明；普通 transform 节点的 UDF 分片能力由 builder 在装配期对 bean 类做类型探测（`ParallelismCheckable` 实现检查，类在 classpath 上、无需实例化），探测结果写入 IR spec 并可被 DSL 显式声明覆盖。并行度合法性在 builder/plan 构建期按声明校验；setup 期声明与实际能力不一致 fail-closed。per-subtask 链实例化整体移出 plan build——计划持有 Provider，实例在任务线程 setup 时创建。

### 3.6 DSL 层调整

- `stream.xdef`：沿用节点 `id` 必填契约（现状已满足，不新增结构收紧）；`<source>` 连接器元素与算子函数体元素改名分离（连接器体统一 `<script>`，消除一词两义）；`<keyBy>` 保留为语法糖（normalize 摊平）；窗口注册表允许内联展开；`broadcast` 属性改为可选（缺省即非法语义删除默认值伪装）。
- 一个 `<cep>` 节点允许多 pattern、各自输出命名流，消除「多模式复制整条链」的形态（现状 fraud-s1 示例即此形态）。
- SQL 编译器（`nop-stream-sql`）输出目标从「流模型 XML 文本回读」改为直接产出 GraphIR；XML 回读路径废止。迁移范围同时覆盖 `<sql>` 入口与 `<transforms>` 内的 `<sqlTransform>`，两者都必须有 normalize → IR launch → sink 输出的端到端证据。

### 3.7 DataStream API 定位

DataStream API 保留为 **IR 的简便构造器**：每个 API 方法在方法体内直接产出 IR 节点与边。union 为多输入运算，必须逐输入保留上游 partitioning 与边级元数据，不得统一改写为 FORWARD。编译目标是 sink 可达子图；若仍存在无法处理的断连节点，必须显式失败而非整图盲编译。**`Transformation` 活对象图不作为 normalize 的输入**——窗口 assigner/trigger、CEP Pattern 等语义在 Transformation 层已烧进算子工厂实例，不可逆地丢失声明形态（`core/datastream/WindowedStreamImpl.java:55-57,340-347`；`flow/builder/AdvancedTransforms.java:34-38`）；Transformation 图在迁移完成后废止（既不进执行路径，也不进 normalize）。程序化用户也可以直接构建 IR。运行时不存在 DataStream API 形态。

### 3.8 范围边界（本设计不覆盖）

- checkpoint 协议本体（barrier 对齐 / 静默式快照的取舍）不在本设计内，见 `checkpoint-design.md` 与 `checkpoint-engine-convergence.md`。
- **`PartitionedPlan` 保留**，其「parallelism、edge partition、state route、checkpoint route 唯一语义来源」的地位（vision 不变量 3）不变；变化仅在生成输入——由 JobGraph/`StreamModel` 改为 IR + 装配结果，身份字段取 IR 节点 id。执行路径收敛（LOCAL/DISTRIBUTED 三处组装分叉的消除）与本设计正交，归其既有裁决线，见对应 roadmap。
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

- `00-vision.md`：本设计落实其约束 #1（图模型为核）/ #2（可序列化 plan）/ #5（稳定身份）/ #10（Delta 只改模型）的可检验形态。GraphIR 取代 StreamModel canonical 是对 §六决策点 #1 的新变更请求（既有 #1 裁定授权范围限于窄范围 SQL 的 Transformation 类型与注册表条目，不含本变更）；owner 已将该变更的裁定权授予双独立子 agent 共识机制，共识已达成，实施门开启（roadmap E3）。变更请求的随动面同时覆盖：不变量 11（StreamComponents registry 随 StreamModel 角色移交后的改写）与 §九五层管线措辞（`StreamModel → StreamGraph → JobGraph → …` 改为 IR 驱动表述），随 roadmap 收口项落档。
- `core-design.md`、`graph-model-design.md`：`StreamModel`/`Transformation` 的职责被本设计的 GraphIR 与 `StreamJobBuilder` 接管；两档在迁移完成后更新为指向本文档。
- `stream-dsl-design.md`：三入口合一的目标不变，入口产物从「Java API 调用」改为「GraphIR」。
- `checkpoint-engine-convergence.md`：恢复门切换为 IR 指纹是双驱动面收敛的一致性增强，协议本体不变。
- `nop-batch`（`BatchTaskBuilder`）：Provider 延迟实例化与唯一装配点形态的平台内参照实现；差异（IR 层的必要性）见 §二。
