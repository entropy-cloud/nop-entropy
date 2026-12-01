# nop-stream 设计与实现深度分析：现状诊断、从零设计与演进路径

> Status: open
> Date: 2026-11-24
> Scope: `nop-stream/` 全部 13 个子模块（主代码 851 文件 / 约 14.1 万行，测试 1016 文件 / 约 20.2 万行）、`nop-kernel/nop-xdefs` 下的 `stream.xdef` 与 `pattern.xdef`、`nop-benchmark/nop-benchmark-stream`，以及对应的 `ai-dev/design/nop-stream/` 设计集
> Conclusion: （初步，待 owner 裁定）现状是「Flink 运行时结构 + Beam 命名 + XDSL 前端」的叠加体：真正被执行的模型是持有闭包的 Java 对象图，声明式模型反而是逆推出来的副产物，这与 vision「图模型为核」的约束相反；执行内核存在一处实测的吞吐断崖。建议以「纯数据 IR 为唯一事实源 + 嵌入式与分布式共用同一执行内核 + 可重放偏移通道上的静默式检查点」为目标架构，用绞杀者方式演进而不是原地修补。

## 一、结论摘要

**五个核心判断**（每条的证据见 §三底账）：

1. **「DSL → graph → runtime」在 DSL → graph 这一步跑偏了。** 设计原则（owner 2026-11-25 澄清）是 DSL 经加载机制解析为纯数据模型、由模型编译 graph、runtime 只执行 graph；但实现里 builder 调用 Java API、编译管线的输入是 sink `Transformation` 列表，「模型」是在 `StreamGraph` 建好之后由 `populateStreamModel` 逆推出来、挂在图上的旁路对象（E1）。XDSL 成了 Java API 的前端，Java API 才是真正的模型（E2）。
2. **中间的「graph」不是纯数据。** 算子在编译期就被实例化并塞进 `JobVertex`，每个 subtask 靠 `copyForSubtask`（Java 序列化往返）复制（E2）。按 owner 澄清的部署模型（代码原生各执行器都有、bean 走容器、不搞函数二进制下发），各 JVM 重建模型本来就是意图——但前提是模型本身是可加载、可序列化、可比对的纯数据；现状的模型持有算子实例，恰恰不满足这个前提，于是部署一致性只能靠弱指纹（E5）兜底。
3. **多输入通道存在实测的吞吐断崖。** `InputGate` 对每个输入通道串行做 50ms 阻塞轮询且每次只取一条记录。实测：8 通道全忙约 187 万 rec/s；7 个饱和 + 1 个空闲降到约 148 rec/s；「6×200 + 2×2 rec/s」的到达约 1204/s，实际只消费 72 rec/s（E8）。此问题曾被登记但以「吞吐零收益」关闭，原因是基准只覆盖了单通道饱和流。
4. **「能力/身份/指纹」三套元数据都是名义上的。** 20 个 `StreamRequirement` 只自动推导出 2 个、能力位只有 3 个布尔且永远按本地能力校验（E6）；算子身份来自显示名 + 出现序号（E4）；「拓扑指纹」不含任何边（E5）。
5. **问题的根源是路线而非工作量。** 约 9 个月、693 次提交、约 20 万行测试，迭代强度很高；但方向是「把 Flink 的结构搬过来再加 XDSL」，于是愿景文档 §五自己警告过的「先写 runtime 再补模型」陷阱成为事实。继续在这条路线上打补丁，收益递减。

**最该先做的三件事**（详见 §八）：

- 修复 `InputGate` 的逐通道阻塞轮询，并把多通道偏斜场景补进 JMH 基准与回归测试。
- 把 IR 做实：纯数据的 `StreamModel` 成为唯一事实源，算子由任务线程按 spec 构造，删除 `copyForSubtask` 体系。
- 收敛执行路径：本地与远程共用一套 plan 组装与一个任务主循环，消除代码注释里自认的三处「DELIBERATE DIVERGENCE」。

**需要 owner 裁定的五个问题**（见 §十）：分布式形态是否从「自建 TaskManager/JobCoordinator 集群」改为「分区归属 worker」；检查点协议是否接受「短暂停顿换简单正确」；Java DataStream API 的地位；SQL 是否必须复用 EQL 解析器落 IR；以及量化验收目标。

## 二、背景与方法

- **要回答的问题**：nop-stream 的设计与实现离它的设计目的差多远、差在哪；如果从零开始应该怎么设计；现有代码应该怎么改。
- **为什么需要**：owner 判断「目前的设计并不是非常合理，有很多需要重构梳理的地方」。既有 50 余篇分析、数十轮审计和 14 份 roadmap 绝大多数是在**现有架构内**做条目级缺陷修复与功能补齐；本分析聚焦它们默认接受、未加重新审视的基础假设。
- **证据来源**：
  - 本人一手精读：core 的模型、Environment、图编译、执行引擎、算子与数据通道（§三中标「代码」）。
  - 两个只读微基准探针，直接驱动已编译的 `InputGate`/`ResultPartition`（标「实测」，源码与原始输出见附录）。
  - 七路只读子审计（runtime、状态与检查点、CEP、连接器、SQL 与 XDSL builder、测试与过程成本、既有文献摘要），其关键论断均经本人回到代码复核后才采用。
- **证据标记**：`[代码]` 读代码确认；`[实测]` 本机运行探针得到；`[推断]` 由前两者演绎，未经直接验证。
- **路径缩写**（仅用于本文件的行号锚点）：`core/` = `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/`；`runtime/` = `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/`；`flow/` = `nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/`；`xdef/` = `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/stream/`。

## 三、证据底账

每条带锚点。子审计回收后补充的条目以「（待回收）」标注。

| # | 事实 | 锚点 | 标记 |
|---|------|------|------|
| E1 | 编译管线输入是 `List<Transformation<?>>`；`StreamModel` 在图建成后才逆推并挂到图上 | `core/environment/StreamExecutionEnvironment.java:427,435,532-543`；`core/graph/StreamGraphGenerator.java:112,123,140-141` | 代码 |
| E2 | 模型持有算子实例；算子在生成 `JobGraph` 时即被创建；每个 subtask 用 `deepCopy` 复制；默认复制方式是 Java 序列化往返 | `core/transformation/OneInputTransformation.java:30-31`；`core/jobgraph/JobGraphGenerator.java:461-471`；`core/execution/GraphExecutionPlan.java:488-490`；`core/operators/AbstractStreamOperator.java:103-115`；`core/operators/SimpleStreamOperatorFactory.java:57-67` | 代码 |
| E3 | xpl 编译产物（`IEvalFunction`）不可序列化，靠 JVM 内静态池 `SHAREABLE_LEAF_POOL` 打桩；跨 JVM 部署依赖各 JVM 独立重建后比指纹。**owner 澄清（2026-11-25）：这是设计意图而非权宜**——部署模型是「代码原生各执行器都有 + bean 容器可访问系统 bean + DSL（可来自数据库或本地）经加载机制解析为模型」，不采用 Flink 式函数二进制序列化下发。E3 的问题因此收窄为：既然部署物是 DSL/模型，模型就必须是纯数据——但现状的模型持有算子实例（E2），不是可下发的纯数据 | `core/util/SerializationRoundTripCopy.java:129-134,142-165`；`core/environment/StreamExecutionEnvironment.java:933-937` | 代码 + owner 口径 |
| E4 | 身份 = 变换名 + 出现序号；无 `uid` API；`operatorId` 取自顶点显示名（链上各节点名用 ` -> ` 拼接） | `core/environment/StreamExecutionEnvironment.java:868-880`；`core/datastream/DataStreamImpl.java:189-196,217-223`；`core/graph/PartitionedPlanGenerator.java:51`；`core/jobgraph/JobGraphGenerator.java:447-457` | 代码 |
| E5 | `dagTopologyHash` 只对节点键排序后哈希；兼容判定只比 version/拓扑哈希/需求哈希；恢复门以它放行 | `core/model/StreamModel.java:80-82`；`core/model/StreamModelFingerprint.java:71-77`；`runtime/checkpoint/core/RestoreGates.java:54-57` | 代码 |
| E6 | 需求只推导出 2 个；能力位 3 个布尔；`execute()` 固定用 `localRuntime()` 校验 | `core/graph/StreamGraphGenerator.java:192-202`；`core/model/StreamBackendCapability.java:23-25,63`；`core/environment/StreamExecutionEnvironment.java:428` | 代码 |
| E7 | 本地与远程两套 plan 组装，三处注释自认语义分叉（并行度锁、分区策略回退 HASH、环检测静默） | `core/execution/GraphExecutionPlan.java:743-748,791-796,847-853`；`runtime/transport/RemoteGraphExecutionPlanBuilder.java:604-622` | 代码 |
| E8 | 多通道门控逐通道 50ms 阻塞轮询、每次一条；空通道/已结束通道都触发；断崖见 §五 D4 | `core/execution/InputGate.java:106,731-815`；`core/execution/ResultPartition.java:402-419`；`runtime/transport/RemoteInputChannel.java:310-326` | 代码+实测 |
| E9 | 既有裁定曾关闭此问题，依据是单通道饱和基准 | `nop-benchmark/nop-benchmark-stream/src/main/java/io/nop/benchmark/stream/InputGateReadLoopBench.java:35-38,66-71`；`ai-dev/audits/evidence/nop-stream-perf-360/convergence.md:38`；`ai-dev/audits/evidence/nop-stream-perf-2279/convergence-r2.md:53` | 代码 |
| E10 | 一 subtask 一线程（外加每任务一个定时器线程）；本地线程池大小固定为 CPU 核数，subtask 总数超限直接拒绝；四个按角色区分的主循环 | `core/execution/task/TaskExecutor.java:77,122`；`core/environment/StreamExecutionEnvironment.java:612-621`；`core/execution/ProcessingTimeServiceDriver.java:114`；`core/execution/task/StreamTaskInvokable.java:871,961,1019,1062` | 代码 |
| E11 | 类型系统共 204 行；`flatMap`/`process` 输出类型一律 `UnknownTypeInformation` | `core/common/typeinfo/`（5 文件 204 行）；`core/datastream/DataStreamImpl.java:233-239,254-260` | 代码 |
| E12 | `keyBy` 是一个算子为 `null` 的顶点，分区器挂在入边；生成 `JobGraph` 时需要把虚拟节点映射回上游并透传分区器 | `core/graph/StreamGraphGenerator.java:410-422,661-669`；`core/jobgraph/JobGraphGenerator.java:154-161,689-708` | 代码 |
| E13 | 两个 `StreamModel`：xdef 生成的 `io.nop.stream.flow.model._StreamModel` 与运行时 `io.nop.stream.core.model.StreamModel`；运行时模型每次执行建两份且键空间不同（名#序号 vs id） | `xdef/stream.xdef:22`；`core/environment/StreamExecutionEnvironment.java:868-873`；`core/graph/StreamGraphGenerator.java:144-152` | 代码 |
| E14 | `StreamComponents` 同时是组件注册表、窗口算子工厂持有者、状态迁移注册表；`streams` 实际存的是 `StreamEdge` | `core/model/StreamComponents.java:41,45-50,63,72,164,223-249` | 代码 |
| E15 | XDSL 以顶点+边列表表达；`<source>` 既是源连接器顶点又是 xpl 函数体；`broadcast` 默认值即非法值；`<sql>` 编译成 XML 文本再回读 | `xdef/stream.xdef:107-109,117,169,176-261,310`；`nop-stream/nop-stream-fraud-example/src/main/resources/_vfs/nop/stream/demo/fraud-s1-cdc.stream.xml:12-17` | 代码 |
| E16 | 检查点路径把 barrier 注入到所有 task 而非仅 source | `runtime/execution/TaskCheckpointWiring.java:323-346`；`runtime/execution/GraphModelCheckpointExecutor.java:445,544,786` | 代码 |
| E17 | 审计编号出现在用户可见的异常消息与 schema 注释中 | `core/environment/StreamExecutionEnvironment.java:305,516-525`；`core/datastream/DataStreamImpl.java:311-312`；`xdef/stream.xdef`（18 行） | 代码 |

已有裁定（本分析不推翻，仅标注与新证据的关系）：

- **owner 设计原则（2026-11-25 澄清，本分析的对照基准）**：**DSL 优先，管线为 DSL → graph → runtime**。不存在「下发函数」问题：所有代码原生假定各执行器都有，系统 bean 经 bean 容器访问；业务代码 DSL 化，DSL 从数据库或本地读取，经统一加载机制（类似 `ResourceComponentManager`）得到**已解析的模型**；不使用 Flink 的二进制序列化机制。本分析的全部发现都应以「离这条原则有多远」来度量——核心偏离不在分布式机制（各 JVM 重建模型正是意图），而在 **DSL → graph 这一步的实现跑偏**（E1/E2：graph 从活的 `Transformation` 对象建出，加载好的模型反而被绕过）。
- 「InputGate 非阻塞轮询 — 裁定不实施」（`nop-stream-perf-360/convergence.md:38`）与「50ms 轮询 — 量化关闭（吞吐零收益）」（`nop-stream-perf-2279/convergence-r2.md:53`）：E8 的实测针对的是这两个裁定未覆盖的多通道偏斜场景，建议据此重开。
- 结构重构 roadmap 已完成模块边界收敛、窗口算子归位、双检查点驱动面统一三项（`ai-dev/backlog/nop-stream-structure-refactor-roadmap.md`），并明确把巨型类职责抽离列为非目标。本分析 §八的阶段 3 接续这一项。
- vision §四 Non-Goals、§七 #G36（BroadcastState 永久排除）、#MULTI-ENGINE 裁定：本分析不提议解除。

## 四、现状：它实际上是什么

### 4.1 血统

| 来源 | 留下的痕迹 |
|------|-----------|
| Apache Flink DataStream | Java API 逐接口镜像：`MapFunction`/`ProcessFunction`/`WindowAssigner`/`Trigger`/`Evictor`/`ValueState`/`KeyedStream`/`OutputTag`；`Transformation`→`StreamGraph`→`JobGraph`→`StreamTask`、barrier 对齐、key-group、2PC sink |
| Apache Beam Runner API | `StreamComponents`（transforms/streams/windowingStrategies/coders/schemas/requirements）与 `PTransform`/`PCollection` 命名；但只借了名字，没有「可移植的执行计划」这一实质 |
| Flink CEP | NFA + SharedBuffer + Dewey 编号 + `Pattern` 式 API 整体移植 |
| NiFi / SeaTunnel 式配置 | XDSL 采用 `<transforms>` + `<edges partition="...">` 顶点边列表 |

四种血统叠加的结果是：同一个概念有多套词汇（`StreamModel`/`_StreamModel`、`StreamEdge` 在 `core.graph` 与 `StreamComponents.streams` 中含义不同、side output 有链内回调与跨任务 tag 边两套机制）。

### 4.2 真实数据流（对照 owner 原则「DSL → graph → runtime」）

```
XDSL(.stream.xml) ─parse→ _StreamModel ─StreamModelDslBuilder(2654 行)→ Java API 调用 ─┐
Java DataStream API ───────────────────────────────────────────────────────────────────┤
                                                                                       ▼
                                                             Transformation 对象图（持有算子实例/闭包）
                                                                                  ← 偏离点：graph 应由加载好的
                                                                                    模型编译，而不是由 Java API
                                                                                    的活对象组成
                                                                                       │  ← 真正被编译的东西
                        StreamGraph ─→ JobGraph(算子已实例化) ─→ PartitionedPlan ─→ DeploymentPlan
                              │                                                             │
                              └─→ populateStreamModel 逆推出 StreamModel（旁路，仅用于指纹/需求）   │
                                                                                            ▼
            ┌─────────────────────────────┬────────────────────────────────┬──────────────────────┐
       executeWithCheckpointEngine   executeDistributed                    runLocal
       (ICheckpointExecutorFactory   (IStreamExecutionDispatcher)          (GraphExecutionPlan +
        → GraphModelCheckpointExecutor → Embedded / Rpc 分布式执行器)       TaskExecutor 线程池)
```

`execute()` 里按「是否声明了 checkpoint」在三条路径间分派（`core/environment/StreamExecutionEnvironment.java:457-472`）；最朴素的本地路径不创建 barrier tracker（`StreamTaskInvokable.java:727-729` 注释自述）。

### 4.3 体量分布

| 模块 | 主代码（文件/行） | 测试（文件/行） | 备注 |
|------|------------------|-----------------|------|
| nop-stream-core | 440 / 58,599 | 343 / 63,891 | 含模型、API、图编译、本地执行引擎、内存状态后端、算子与窗口 |
| nop-stream-runtime | 134 / 32,174 | 341 / 73,797 | 分布式控制面、数据面、检查点协调、运维面 |
| nop-stream-flow | 95 / 13,325 | 69 / 11,399 | XDSL builder 与生成模型 |
| nop-stream-cep | 74 / 11,983 | 68 / 12,698 | NFA/SharedBuffer/Pattern |
| nop-stream-rocksdb | 20 / 5,434 | 33 / 6,828 | |
| nop-stream-connector | 19 / 4,036 | 24 / 4,564 | file/message |
| nop-stream-sql | 17 / 4,404 | 39 / 5,365 | |
| connector-debezium | 9 / 2,370 | 22 / 5,450 | |
| connector-jdbc | 6 / 2,085 | 11 / 2,883 | |
| connector-batch | 9 / 1,294 | 12 / 1,882 | |
| connector-kafka | 4 / 1,193 | 4 / 954 | |
| nop-stream-fraud-example | 21 / 3,444 | 47 / 11,252 | |
| nop-stream-format-avro | 3 / 485 | 3 / 894 | |

最大的 10 个主类合计约 2.1 万行：`JobCoordinator` 3120、`WindowOperator` 2813、`StreamModelDslBuilder` 2654、`CheckpointCoordinator` 2403、`GraphModelCheckpointExecutor` 1849、`CepOperator` 1725、`StreamTaskInvokable` 1531、`TaskManager` 1473、`RocksDBKeyedStateBackend` 1464、`StreamSqlCompiler` 1461。

### 4.4 设计目的达成情况

对照 `ai-dev/design/nop-stream/00-vision.md` 的成功标准与约束。「达成情况」是本分析的判断，依据为 §三底账与 §五各维度。

| 设计目的（vision 出处） | 达成情况 | 主要差距 |
|------------------------|----------|----------|
| 成功标准 1：仅用 Java API 构建 source→window/aggregate→sink 并正确执行 | 基本达成 | 并行度 1 下充分验证；并行度 >1 受 E8 制约 |
| 成功标准 2：`StreamModel` 是唯一 canonical 入口，运行时不区分来源 | 未达成 | E1、E13：运行时编译的是 `Transformation` 图 |
| 成功标准 3：可从任意 durable epoch 恢复，exactly-once 可独立验证 | 部分达成 | 兼容性门只比节点名集合（E5）；（检查点协议细节待回收） |
| 成功标准 4：`DeploymentMode.DISTRIBUTED` + 多 TaskManager | 形式达成 | 数据面为逐记录 JSON 同步发送、每对 subtask 一个 topic；三处分叉（E7）；（待回收） |
| 成功标准 5：CEP 可独立使用，也可接入统一状态后端 | 部分达成 | 官方口径为 CEP 生产仅限 Memory 后端（`docs-for-ai/01-repo-map/module-groups.md:25`）；（待回收） |
| 约束 1：图模型为核，运行时只执行模型 | 违反 | E1 |
| 约束 2：可序列化、可对比、可 Delta 定制的 plan | 违反（实质） | E2、E3 |
| 约束 3：可替换后端，`StreamBackendCapability` 声明能力 | 名义 | E6；不存在外部引擎后端 |
| 约束 4：语义不降级 | 达成 | 连接器一致性校验 `StreamExecutionEnvironment.java:429-433` |
| 约束 5：稳定身份（显式 uid > 模型路径 > 结构 hash） | 部分 | E4：只有「名 + 序号」一档 |
| 约束 6：Record/Barrier/Watermark 同一通道 | 达成 | — |
| 约束 7：最小控制面 | 部分 | 复用了 `nop-cluster-core` 的选举与发现；但自有 RPC 协议、TaskManager、JDBC 轮询消息服务 |
| 约束 8：使用平台基础设施 | 部分 | （连接器侧待回收）；运维面自建 JDK HttpServer |
| 不变量 1：所有持久状态有稳定 `operatorId` | 弱 | E4 |
| 不变量 3：`PartitionedPlan` 是唯一语义来源 | 部分 | E7 |
| 不变量 4：Barrier 只能由 source 线程注入 | 与实现不一致 | E16 |
| 不变量 10：Delta 只能修改模型 | 仅对 XDSL 成立 | Java API 构建的作业无法 Delta |

## 五、从零设计：我认为应该怎么做

本节回答「如果完全从零开始」。它不是对现有代码的修补清单（那是 §七），而是一个可以独立成立的设计；§7.6 给出它与现有资产的对应关系。

### 5.1 先重新定位

现有 vision 把产品定位为「声明式图模型驱动的可分布式执行引擎」，对标 Flink 语义。从零设计时我会把定位收窄到 Nop 平台真正 uniquely 能做好的位置：

| 维度 | 取值 |
|------|------|
| 目标用户 | 基于 Nop 构建业务应用的团队与 AI（与 `docs-for-ai/INDEX.md` 的受众一致） |
| 目标负载 | 业务事件流（CDC 变更、交易与日志事件）：单 worker 数百到数万 events/s，状态 MB 到低 GB 级，百毫秒到秒级延迟 |
| 核心价值（按优先级） | ① 声明式 + Delta 定制 + 构建期校验；② 与 ORM / IoC / GraphQL / 消息 / 批处理同进程同模型；③ 可验证的正确性；④ 嵌入式优先、按需分布式；⑤ 性能与规模够用即可 |
| 明确不做 | 通用 Flink 替代、PB 级吞吐、亚毫秒延迟、完整 SQL 方言与代价优化 |

理由：在前四项上，通用引擎做不到（Flink 作业无法 `x:extends`），而 nop-stream 因为同平台可以做到；在第五项上，通用引擎已经做到而自研追不上。把资源从第五项挪到前四项，是这份分析最重要的战略建议。

### 5.2 设计原则

- **P1 模型即程序（= owner 的 DSL 优先原则）。** 管线严格为 **DSL → graph → runtime**：DSL（数据库或本地）经统一加载机制（类似 `ResourceComponentManager`）解析为**纯数据模型**，graph 由模型编译，runtime 只执行 graph。IR 中不出现 Java 闭包：用户逻辑只有三种形态——bean 方法引用（代码原生各执行器都有，经 bean 容器访问）、表达式源码（xpl/xscript，各执行器按源码自行编译，不做函数二进制下发）、声明式算子。XDSL 文件、SQL、Java 构建器、未来的可视化设计器都是 IR 的**生产者**。
- **P2 Schema 先行。** 每条边携带行类型（来自 `<schema>`、ORM 模型、xdef 模型或 SQL 声明）。列引用、类型匹配、是否 keyed 在构建期校验；序列化、状态演进、指纹都基于 schema，不再依赖 Java 序列化。
- **P3 一条执行路径。** 嵌入式与分布式跑同一个内核；「分布式」只是多了一些 worker 进程各自认领一部分分区。
- **P4 单线程任务。** 一个任务 = （流水线, 分区）= 一个 mailbox 循环；数据、定时器、控制消息进同一个队列；状态访问只发生在任务线程上，因此没有锁。
- **P5 通道即日志。** 所有跨任务通道都是带偏移量的可重放日志（进程内嵌入式实现 / 消息 topic 实现）。检查点只记录偏移量，在途数据留在通道里，不需要对齐。
- **P6 状态入模型。** 状态在 IR 中声明（名称、种类、key schema、value schema、TTL）。由此获得：静态校验、声明式迁移、管理端可查可改。
- **P7 保证分级，机制分开。** at-least-once + 幂等 sink 与 exactly-once 用两套明确不同的机制，而不是一套机制加开关。
- **P8 确定性优先的测试。** 虚拟时钟 + 手动喂入 + 期望输出；算子是 `(state, input) → (state', output)` 的纯函数。
- **P9 运维走平台。** 作业、实例、检查点是 ORM 实体，操作走 BizModel 与 GraphQL，指标走平台既有的 Micrometer 约定。

### 5.3 目标架构

```
前端      *.stream.xml (XDSL + Delta)   <sql>   Java PlanBuilder   (未来) 可视化设计器
                │ parse (DslModelParser)          │ EQL 解析 → AST → 降到 IR
                ▼
IR        StreamModel（纯数据）：sources / operators / streams(带 schema 的命名边) / states / windows / patterns / sinks / guarantee
                │
编译器    load → merge(Delta) → resolve(bean/schema/table 引用) → normalize(SQL、pattern、注册表引用下沉为核心算子)
          → typecheck(schema 流动) → validate(图、保证等级、状态) → plan(切流水线、并行度、链化) → fingerprint
                │
物理计划  ExecutionPlan：pipelines[] { id, parallelism, inputs[ChannelBinding], chain[OperatorSpec], outputs[], states[] }
                │
执行内核  TaskRunner（每 流水线-分区 一个）：mailbox 循环；任务启动时由 OperatorFactory 按 OperatorSpec 构造算子
通道      ReplayableChannel { append → offset ; read(from) ; truncate(from) ; committed frontier }
            实现：EmbeddedChannel（有界内存/文件日志） | TopicChannel（IMessageService 分区）
状态      StateStore SPI：Heap+快照 / RocksDB / JDBC 表
检查点    协调器：暂停 source → 排空 → 各任务快照{偏移, 状态} → manifest 落盘 → 恢复 → 提交 sink
控制面    JobStore（JDBC 表，经 ORM）+ LeaderElector（nop-cluster-core）+ 分区归属租约 + BizModel/GraphQL
```

**与现状的关键差别**：管线从五段（`StreamModel→StreamGraph→JobGraph→PartitionedPlan→DeploymentPlan`）收为三段（IR → 物理计划 → 任务），每一段都是可序列化、可打印、可对比的数据。

### 5.4 检查点协议（正确性要点）

这是整个设计里最需要说清楚的部分，因为它替换掉了现状中最复杂的子系统（barrier 在数据流中传播 + 逐通道对齐 + 对齐缓冲 + unaligned 回退 + channel state）。

**Tier 1：at-least-once + 幂等 sink（默认，零停顿）**

每个任务在自己的静默点（处理完当前批次、链上无在途记录时）快照 `{各输入通道的消费偏移, 状态}`。在途记录不进入快照，留在通道里。恢复时从偏移量继续读。

- 嵌入式通道可截断，因此任意时刻的偏移切分都是一致的：恢复时把每个通道截断到生产者在快照时的产出偏移；生产者重放时会以相同偏移重写出相同记录（算子确定性），下游按自己的消费偏移跳过已处理的部分。代价是恢复单元必须是整个作业（嵌入式作业状态小，整体重启是毫秒到秒级）。
- topic 通道不可截断，所以 Tier 1 下分布式部署只承诺 at-least-once；重复由 sink 幂等吸收（按键 upsert、按事件 id 去重）。

**Tier 2：exactly-once（静默式协调快照，短暂停顿）**

协调器按拓扑序下发 `BeginCheckpoint(e)`。source 收到后停止拉取新输入（推模式 source 在适配器内有界缓冲）；每个任务在「所有上游已发 mark(e) 且自己的输入已排空」时快照并发出 mark(e)；全部 ACK 后 manifest 落盘，协调器下发 `Resume`，sink 执行提交。

- **为什么不需要对齐缓冲**：生产者在 mark 之后处于暂停状态，直到协调器放行。所以 mark 之后、快照窗口之内不会有新记录进入通道，消费者只需排空到 mark 为止。现状的对齐缓冲、unaligned 回退、channel state 都是在「生产者不停」的前提下才需要的。
- **为什么 topic 不需要截断**：快照时每个下游的消费偏移恰好等于上游 mark 处的产出偏移，只剩「下游消费不多于上游产出」这一种情形。恢复后上游重放的记录是新偏移，下游从 mark 处接着读，不会重复。
- **代价**：每次 checkpoint 全局停顿 = 排空时间（受通道容量上界约束）+ 快照时间。对业务事件量级，按 30 秒以上的间隔，开销在个位数百分点。排空超时则放弃本次 checkpoint、保留上一个并重试，不降级语义。
- **边界**：处理时间定时器在快照窗口内顺延；非确定性外部读（lookup）与现状一样不受 exactly-once 保护。

这个协议不比 Flink 的对齐式快照更「先进」，它是有意用一点停顿换掉一整个复杂度类别，前提是目标规模是业务事件而非 PB 级。如果将来确实需要大状态下的不停顿快照，再在 Tier 2 之上加异步快照（不可变快照或 RocksDB checkpoint）即可，协议本身不变。

### 5.5 其余子系统的取舍

| 子系统 | 从零设计 | 相对现状删掉的东西 |
|--------|----------|--------------------|
| 时间与窗口 | 事件时间 + watermark 作为数据流动；处理时间走 mailbox 定时器。窗口声明式：TUMBLE / HOP / SESSION / CUMULATE，发射模式 CLOSE / UPDATE，allowedLateness。通用 `Trigger`/`Evictor` 降为 bean 引用的扩展点 | 194 个方法、65 个字段的单一 `WindowOperator`；窗口配置在 `<window>` 子元素与 `<strategy>` 属性两处重复 |
| 状态 | 按 P6 声明；默认 Heap + 快照，大状态接 RocksDB；小维度状态可直接映射为表（可查、可改、可用 SQL 回填） | `StateSchemaResolver`/三层状态分类等「事后给 Object 状态补 schema」的机制 |
| CEP | `pattern.xdef` 编译为 NFA，运行在同一套状态与定时器原语上。NFA/SharedBuffer 算法核心是资产，保留 | 与 Java `Pattern` fluent API 的双份语义定义 |
| SQL | 用平台已有的 EQL 解析器得到 AST，降到 IR 的关系算子；与 XDSL 共用 IR 和优化/校验 | 手写解析与求值；SQL → XML 文本 → 再解析的往返 |
| 连接器 | `Source`（split 式，现有 FLIP-27 形态可保留）与 `Sink`（带 `CommitProtocol`）两个 SPI；每个连接器的选项用 xdef 定义，校验与配置界面由平台生成 | `SourceFunction` 遗留模型与新 API 并存的三代抽象 |
| 分布式 | worker 认领（流水线, 分区）租约；跨流水线用 topic；协调器只做检查点编排与归属分配 | `JobCoordinator`/`TaskManager` 的任务图调度、自有 RPC 协议、`RemoteResultPartition`/`RemoteInputChannel`、JDBC 轮询消息服务 |
| 运维 | 实体 + BizModel + GraphQL + 页面；指标走平台约定 | 自建 JDK HttpServer 与一组 main 类 |

### 5.6 XDSL 的可逆计算友好性

Delta 定制是 nop-stream 相对通用引擎的独特价值，但现有 DSL 的边是 `from/to` 指向内部 id，示例里的 delta 只能靠改写 `e2` 这类位置性 id 来插入节点。从零设计时：

- 边表达为**命名流的绑定**：节点声明 `input="wm"`、`as="wm"`，下游消费命名流。插入节点只需新增一个节点并把某个命名流重新绑定，不需要知道边的编号。
- 节点 `id` 必填且就是稳定身份；并行度等是节点属性，由 Delta 自然合并。
- 算子体用独立的元素名（例如 `<script>`），不与连接器元素重名。
- 一个 CEP 节点可以声明多个 pattern 并各自输出到不同命名流，不需要为了多模式而复制整条链（现有 S1 示例的注释自己记录了这个限制，见 E15）。

### 5.7 与现有 vision 的差异

| vision 条目 | 本分析的提议 | 理由 |
|-------------|--------------|------|
| 定位：可分布式执行引擎，对标 Flink 语义 | 收窄为 Nop 原生的声明式业务事件引擎 | §5.1 |
| 成功标准 4：JobCoordinator + TaskManager 三面分离 | 改为分区归属 worker | 自建调度与 RPC 是成本最高、独特价值最低的一项 |
| 约束 1/2/10（模型为核、可序列化 plan、Delta 只改模型） | 原样保留，并补上「IR 不含闭包」「schema 先行」「状态入模型」三条使其可检验 | 这些约束是对的，现状只是没有做到 |
| 约束 6（统一数据通道） | 保留，并推广为「通道即日志」 | 统一通道是对的；缺的是可重放与偏移寻址 |
| 检查点：barrier 对齐 + 单 in-flight | 改为静默式协调快照 | §5.4 |
| 「DataStream API 作为非核心路径保留」 | **已裁定（owner 2026-11-25）**：DSL 最核心，DataStream API 是构建 graph 的简便外围手段——降为 IR 构建器，不再有运行时形态 | E1、E2 |
| 新增 | 量化验收目标 | 现有 vision 没有任何数字化的成功判据 |

### 5.8 被否决的替代方案

| 方案 | 否决理由 |
|------|----------|
| A. 在现有 Flink 式架构上继续原地修补 | 可以修掉 E8 这类局部缺陷，但修不掉 E1–E4：只要 Java API 仍是真正的模型，XDSL 与 Delta 就永远是二等公民。结构重构 roadmap 已经做了三轮边界收敛，并未触及这一点 |
| B. 不自研引擎，把 Flink 作为运行时后端 | 依赖体量与启动模型和 Nop「同进程、可裁剪」的取向冲突；xpl 函数与 Delta 定制仍需要一个 IR 层才能映射过去。更合理的位置是：IR 做实之后，Flink 适配器成为「可选后端」之一，而不是地基 |
| C. 不做通用引擎，只做规则/SQL | CDC 管道、带状态窗口聚合、多 sink 分支这些场景已经出现在示例与测试里，纯 SQL 或纯规则覆盖不了 |

### 5.9 对照 nop-batch：同平台已走通的 DSL-first 装配形态

nop-batch 用很少的代码实现了「DSL 最核心、程序化 API 只是外围」，它的结构与 §5.2 的原则逐条对应，值得作为 stream 重构的形态模板。

**batch 的实际链路**：

```
batch.xdef（214 行）→ 生成的纯数据 BatchTaskModel（nop-batch-dsl）
  → ModelBasedBatchTaskBuilderFactory（794 行）遍历纯数据模型，配置 BatchTaskBuilder
      —— bean 解析经显式传入的 IBeanProvider（ModelBasedBatchTaskBuilderFactory.java:130,168,221,475）
      —— 校验 fail-fast 且带 .source(model) 定位（:230-245）
  → BatchTaskBuilder（518 行）：唯一装配点，横切关注点是小型装饰器按显式顺序组合
      —— buildChunkProcessor :430-517（retry/skip/rateLimit/事务/history/singleSession 的固定接线序）
      —— buildLoader :346-409
  → IBatchTask 运行：全部以 Provider 形态持有（IBatchLoaderProvider/IBatchConsumerProvider.setup(context)），
    实例化推迟到任务启动、按 context 进行；全程无函数 Java 序列化
```

**对 stream 的四条可迁移结论**：

1. **builder 才是 stream 缺的那个角色。** batch 的 DSL factory 不经过任何「Java API 前端」，而是直接把纯数据模型编译到 `BatchTaskBuilder` 上；程序化用户也直接用同一个 builder。stream 的对应物应该是一个 `StreamJobBuilder`：消费纯数据图模型、装配出「算子 spec 的连线图」。现状的 `StreamModelDslBuilder` 调 Java API（E1），正是因为缺了这个中间角色——Java API 被迫承担了它不该承担的「唯一装配点」职责。
2. **Provider 而非实例。** batch 的 `setup(context)` 把实例化推迟到运行时上下文可用之后；stream 的对应形态是「算子 Provider，任务线程按 (subtask, stateBackend) 上下文构造」——`copyForSubtask` 序列化复制体系（E2）随之自然消失，`SerializationRoundTripCopy` 的 ShareRef 池也不再需要。
3. **横切关注点做显式装饰器、接线顺序写在一个方法里。** batch 用 ~10 个百行以内的装饰器（`RetryBatchLoader`/`WithHistoryBatchConsumer`/`RateLimitConsumer`…）替代了 stream 里长进算子基类和任务主循环的隐式接线（对比 `AbstractStreamOperator` 458 行 + `StreamTaskInvokable` 四个主循环）。stream 的 keyed/state/watermark/checkpoint 回调同样可以拆成节点级的显式装配步骤。
4. **stream 比 batch 多 needs 一个阶段：纯数据图 IR。** batch 是单 JVM、无恢复兼容问题，builder 的闭包状态（`this::buildLoader`，`BatchTaskBuilder.java:341-343`）直接当编译产物即可；stream 需要 fingerprint、Delta、checkpoint 兼容性判定，所以「graph」必须是可序列化、可比对的纯数据（§5.2 P1）。即 batch 的「模型 → builder」两段，在 stream 必须是「模型 → 归一化图 IR → builder」三段——DSL 模型负责持久化与 Delta，IR 负责 fingerprint/比对/下发一致性的判据，builder 负责 wiring。

**同时确认了一个反面边界**：batch 模式不能整体照搬为「builder 闭包即产物」。batch 的 DSL 每次执行都重新加载重新构建，一致性天然成立；stream 的分布式一致性判据必须落在 IR 指纹上（现状 E5 的弱指纹正是因为没有一个认真设计的 IR 层可哈希）。

### 5.10 风险

- **静默式检查点的停顿**在状态很大或 sink 很慢时可能明显。缓解：通道容量取小、快照异步化、把 checkpoint 安排在低峰。
- **「状态入模型」要求用户显式声明状态**，比直接 `getRuntimeContext().getState()` 啰嗦。可以用 xpl 中的隐式声明 + 构建期推断来降低负担，但这会让 schema 推断成为编译器的硬任务。
- **恢复单元是整个作业（嵌入式）**，局部失败会牵连全局。对目标规模可接受，需要在文档中写明。

## 六、分维度问题分析

维度之间不独立：类型缺失（D3）放大了序列化成本（D2），身份缺失（D1）放大了 checkpoint 兼容性风险（D5），多套执行路径（D6）放大了语义分叉。修复顺序应按依赖方向而非严重度排序。

### D1 身份与元数据

- 问题：身份只有「名 + 出现序号」一档（E4）。两个不同作业同名算子共享状态命名空间的风险由存储 jobId 隔离兜底，但同一作业内的重构（改显示名）即断状态连续性；vision 约束 5 的「模型路径 / 结构 hash」两档后备不存在。
- 连带：`PartitionedPlan` 的 `operatorId` 取链拼接名（E4），`dagTopologyHash` 不含边（E5），checkpoint 兼容性门的判别力弱于文件名。
- 评注：这是纯数据 IR（P1/P6）落地后自动消失的一类问题——IR 里 `id` 是一等公民，schema 进指纹。

### D2 序列化与记录模型

- 问题：记录默认 `Object` 载体；跨通道元素编码走 JSON（`StreamElementCodec`，perf-360 实测 decodeOnly 2.5µs/条）或 Java 序列化（`PollingJdbcMessageService.java:514-527`）；算子复制靠序列化往返（E2）。
- 量化：按 perf-360 收敛数据，一条记录穿过一次 JSON 边约 4–5µs 编解码成本；对每秒数千条的作业这不是瓶颈，但它是「每对 subtask 一个 topic + 逐条同步 send」（`runtime/transport/StreamTopicNaming.java:20,70`；`RemoteResultPartition.java:241-269`）的数据面形态下叠加的主要项之一。
- 评注：业务负载下可接受，但 schema 化记录（P2）能同时消除编码成本的不确定性和状态演进的脆弱性。

### D3 类型与 schema

- 问题：`TypeInformation` 体系共 204 行（E11），`flatMap`/`process` 输出为 `UnknownTypeInformation`；DSL `<schema>` 声明只被 SQL 面消费，普通管道边无类型。
- 后果：边类型不匹配只能在运行时以 `ClassCastException` / 求值失败暴露；fingerprint 无法覆盖状态 schema（状态 schema 在恢复时靠 `SerializerFingerprint` + migration 单独处理，与作业指纹脱节）。
- 评注：不需要做到 Flink 级类型推断；「边上有行 schema + 构建期校验」这一个动作就能拿到大部分收益。

### D4 执行引擎与数据通道

- **吞吐断崖（实测，本分析新证据）**：E8。多通道门控轮询使含慢/空通道的顶点吞吐掉 3–4 个数量级；均衡速率下能跟上（8×200 rec/s 实测 1600 rec/s 到达=消费）。触发条件：并行度 >1（hash/rebalance/broadcast 边）+ 通道间速率不均。当前 DSL 文件 88% 声明 `parallelism="1"`，测试中 23 个文件用并行度 >1，无任何多通道吞吐断言——缺陷因此长期不可见。
- **既有裁定的失效面**：perf-360/2279 两次以「吞吐零收益」关闭该问题（E9），其基准是单通道饱和流（`InputGateReadLoopBench.java:66-71` 只建一个 `ResultPartition`）。裁定在其测量范围内成立，但不覆盖本场景；应重开并补参数化基准。
- **EOS 语义耦合**：已结束通道仍参与 50ms 轮询（实测「7 饱和 + 1 已结束」= 136 rec/s），有界作业中源先后结束时必然踩中。
- **单线程模型的伸缩上限**：一 subtask 一线程（E10），本地线程池固定为 CPU 核数、超限直接拒绝提交（`StreamExecutionEnvironment.java:612-621`）。嵌入式形态下作业拓扑受核数硬约束——这是「嵌入式优先」定位下可以接受的边界，但应写进产品文档而不是只存在于异常消息里。

### D5 容错与一致性

- 快照同步性：`AbstractStreamOperator.processBarrier` 在任务线程内联完成快照后才向下游发 barrier（`AbstractStreamOperator.java:407-435`）——快照期间任务停处理，无异步快照。大状态下 checkpoint 间隔即停顿间隔。
- ACK 即全量：`TaskEpochSnapshot` 直接携带 `shards` + `timerStates` + `channelState`（`core/checkpoint/TaskEpochSnapshot.java:31-32,70`），状态字节进 ACK 消息而非「先落存储、ACK 传句柄」——单 in-flight + JSON 编码下成立，是规模上限的又一处。
- barrier 双注入：数据面 barrier 随流传播（对齐用），协调器又向所有 task 直注 barrier（E16）——两套触发并存，任务收到的是哪一路取决于角色与执行路径；与不变量 4 表述不一致。这个设计在 LOCAL 无对齐路径（无 tracker）下自洽，但协议文档应如实描述。
- 恢复兼容门：E5。改边不改名可静默通过兼容检查；改名不改边则被拒。
- 正面：2PC sink 的 per-subtask ledger、epoch 提交幂等、restore 门/差分钉（结构 roadmap WI10 的「先钉后拆」）是认真做过的，容错协议的**测试纪律**明显好于数据通道。

### D6 分布式形态

- 三处自认分叉（E7）：本地/远程 plan 组装在并行度锁（远程忽略 `parallelismLocked`）、分区策略（远程对任意非空分区器回退 HASH，本地 fail-fast）、环检测（远程静默部分排序）上行为不同。注释标明「DELIBERATE DIVERGENCE…adjudicated separately (plan 2278 Deferred)」——已登记未收敛。
- 数据面：每对 subtask 一个 topic（`StreamTopicNaming.java:20`）+ 逐条 JSON 同步 send。Kafka/Pulsar 上会创建大量短生命周期 topic（作业每改一次拓扑就换一批）；JDBC 轮询消息服务（`PollingJdbcMessageService` 822 行）本质是拿数据库当消息总线。
- 控制面：复用 `nop-cluster-core` 的 `ILeaderElector`/`IDiscoveryClient` 是优点；但 `IPartitionAssigner` 未用，分配逻辑在 `JobCoordinator`（83 个方法）内部。
- 评注：这一层是全系统「实现成本 / 独特价值」比最差的部分——它复刻的是 Flink 最难做对的部分（调度、网络栈、RPC），而 Nop 用户拿到的额外价值主要是「不用装 Flink」。§5.3 的分区归属 worker 直接删掉这一层的大部分。

### D7 DSL 与前端

- `<source>` 一词两义（连接器顶点 vs xpl 函数体，`xdef/stream.xdef:169,176`）；`<sql>` 编译成 XML 文本再由 builder 解析回读（`xdef/stream.xdef:107-109`）——编译器输出是一种字符串形式的 DSL，属「自举绕行」。
- `keyBy` 顶点 + 边分区策略双轨（E12）：`<edge partition="HASH" keyExpr=...>` 与 `<keyBy keyExpr=...>` 都能表达 key 路由，builder 需要处理 FORWARD 边进 keyBy、keyBy 后接非 FORWARD 边等组合。
- 多模式 CEP 需要复制整条链（S1 示例注释自述，E15）——声明面缺少「一个节点多输出」的一等表达，逼出 25 条边的手工展开。
- `broadcast="!boolean=false"` 默认值是非法值（声明 false 会 typed 拒绝，`xdef/stream.xdef:310`）——schema 用默认值表达「禁止」，应改为可选属性。
- 正面：bean/xpl 双形态、`<aggregators>`/`<joins>` 注册表、构建期 pairing 校验这些方向是对的；问题在词汇表形状而非声明式路线本身。

### D8 状态与 CEP

- 状态：JSON 编码（`MemoryStateSerDe` 基于 `JsonTool`，`MemoryStateSerDe.java:16`）、快照同步、状态 schema 与作业指纹脱节（D5）；RocksDB evictor 路径 O(n²) 已量化（perf-2279：128µs/op，33×）并 Deferred。
- CEP：与引擎状态/定时器原语的关系、生产限 Memory 后端（module-groups `:25`）——按 owner doc 口径如实记录；NFA 算法核心是可保留资产（perf-360 已把 NFA 本体调到 d20 ≈ 15.5µs/事件）。
- 官方口径「CEP 生产使用限 Memory 后端」本身说明：状态抽象没有真正统一——这正是 §5.3「CEP 编译为同一 IR 的算子」要解决的。

### D9 测试与验证面

- 规模：4,718 个 `@Test`；测试：主代码 ≈ 1.43:1（20.2 万 / 14.1 万行）——投入非常足。
- 形态风险：96 处 `Thread.sleep`（runtime 测试 40 处最多）；Testcontainers 依赖 0 个文件显式使用 `@Testcontainers`（Kafka/Debezium E2E 走属性门控）；`@Disabled` 仅 1。并行度 >1 的拓扑覆盖薄（D4 的不可见性根源）。
- 评注：问题不是数量而是**负载分布**——断言集中在「协议正确性」（checkpoint、restore、wire），而「数据面吞吐/偏斜」这类性能不变量完全没有测试载体。从零设计 P8 的确定性测试 + 基准回归门正是补这一块。

### D10 过程与文档

- 9 个月 693 次提交（2026-10 单月 230 次）；50+ 篇分析、数十轮审计（含 adversarial r1–r16）、14 份 roadmap、34 份设计文档（仅 `design/nop-stream/` 即约 100 万字符）。
- 审计编号渗入用户可见面（E17）：异常消息里出现「R5 KR-3/REG-7」「F-06」「C4-001」；`stream.xdef` 有 18 行 WI/plan/日期注释。违反规范性文档不载过程痕迹的 SSOT 规则（AGENTS.md「Document Authority」），也让用户无法理解错误消息。
- 评注：过程纪律（先钉后拆、差分门、独立审计）是这套代码里质量最高的部分；但它服务的是「在既定路线上把每个条目做对」，无法纠正路线本身。教训 19（证据底账、审查预算）在本分析中已遵循。

### D11 平台契合

- 正面：IoC beans 装配连接器工厂（`connector-jdbc.beans.xml`）、`nop-cluster-core` 复用、`IJdbcTemplate` 约束、XDSL/xdef 体系复用。
- 待改进：运维面自建 JDK HttpServer 而非平台 GraphQL/BizModel；`IPartitionAssigner`、`nop-graph`（模块地图明言可供 nop-stream 复用）未接入；连接器选项是字符串 map 而非 xdef 化的配置模型（构建期校验/文档/页面生成皆因此缺失）。

## 七、现有设计的修改路径

不推倒重来。按依赖顺序分五个阶段，每阶段独立可验证、可停在任意阶段收尾。

### 阶段 0：止血（1–2 周量级，无模型变更）

1. **修 E8**：`InputGate.readMultiChannel` 改为非阻塞轮转 + 统一 park（或单条 `LinkedBlockingDeque` 聚合通道）；EOS 通道退出轮转集。门：重跑本分析两个探针场景（`_tmp/nop-stream-analysis/`），空闲/偏斜场景恢复到与饱和流同量级；`InputGateReadLoopBench` 增加多通道偏斜参数档；新增回归测试「7 饱和 + 1 已结束」吞吐下界断言。
2. **修 EOS 参与轮询**：`isFinished()` 通道移出 `readMultiChannel` 的轮转（对齐等待除外，对齐时按 `markFinishedChannel` 既有逻辑处理）。
3. **异常消息去审计编号**（E17）：把「R5 KR-3」「F-06」等替换为可执行的错误说明；错误码登记到 `NopStreamErrors`。
4. **文档如实化**：不变量 4（barrier 注入）按 E16 实况改写；「CEP 限 Memory 后端」等边界已在 owner doc 的保持不动。

此阶段不触碰模型，全部是行为修复 + 基准补盲。

### 阶段 1：身份与指纹做实（与阶段 0 并行）

1. `DataStream`/DSL 增加 `uid(String)`；未显式声明时按「模型路径」推导并在构建期日志警告。
2. `dagTopologyHash` 改为对 (节点 id, 算子类型, 入边列表, keyed 标志) 的规范序列化哈希；`StreamModelFingerprint` 纳入各状态描述符的 `SerializerFingerprint`。
3. 门：新指纹对旧 checkpoint 显式不兼容（版本号升位），给出迁移指引（复用既有 migration-guide 文档面）。

### 阶段 2：IR 做实（核心阶段，对应 §5.2 P1/P2 与 §5.9 batch 形态）

1. 定义纯数据 `StreamModel v2`：`operators[] / streams[]（命名边 + schema）/ states[] / patterns[]`。放 `nop-stream-core` 新包 `model.v2`，与现有 `Transformation` 并存。
2. 写一个「规范化编译器」：`Transformation 图 → v2 IR`（单向）。所有执行路径改从 v2 IR 出发生成物理计划；`Transformation` 图降级为 Java 构建器的内部形态。`populateStreamModel` 与双 `StreamModel` 键空间问题（E13）随之消失。
3. 新增 `StreamJobBuilder` 作为唯一装配点（§5.9 结论 1 的 batch 形态）：消费 v2 IR、装配算子 **Provider** 连线图。任务线程按 `setup(subtask, stateBackend, ...)` 上下文构造算子实例（对照 `IBatchLoaderProvider.setup(context)`），删除 `copyForSubtask` 序列化复制体系与 `SerializationRoundTripCopy` 的 ShareRef 池；xpl 函数按源码 + 编译哈希寻址，跨 JVM 用「重新编译」替代「序列化传输」（现有分布式路径本来就在每个 JVM 重建，只是没有把这件事变成显式契约）。
4. 边携带 schema：`<schema>` 声明接入普通管道；构建期校验相邻边 schema 兼容（先只做「有 schema 才校验」的渐进模式，不强制全图类型化）。校验形态对照 batch 的 `.source(model)` 定位 + fail-fast。
5. 门：差分钉——同一批既有测试在 v2 路径与旧路径下结果逐位一致（沿用结构 roadmap WI10 的差分方法论）；v2 IR 可 JSON 序列化 + 金样文件入库。

### 阶段 3：执行路径收敛（对应 P3）

1. `GraphExecutionPlan` 与 `RemoteGraphExecutionPlanBuilder` 的三处分叉按本地语义收敛（分区策略 fail-fast、环检测 fail-fast、并行度锁生效）——这正是代码注释里预告的 plan 2278 Deferred 项。
2. `StreamTaskInvokable` 四个角色主循环合一为单 mailbox 循环（角色只决定通道装配，不决定循环形状）。
3. 数据面：topic 粒度从 (edge, s, t) 降到 (edge, targetSubtask) 或按流水线分桶，减少 topic 数量；批量/异步 send。
4. 运维面收敛到 BizModel/GraphQL（`runtime/ops` 的 HTTP 端点改为平台网关挂载）。
5. 门：gated 多 JVM S1/S2 场景全绿；`MiniStreamCluster` 矩阵不缩水。

### 阶段 4：可选重构（视 owner 对分布式形态的裁定）

- 若裁定采用分区归属 worker（§5.3）：`JobCoordinator`/`TaskManager`/自有 RPC 退役，其 6,600+ 行换成「租约认领 + 检查点编排」约 1/5 的代码；`PollingJdbcMessageService` 退役。
- 若裁定保留现形态：至少完成阶段 3，并把 `JobCoordinator` 按 8 类职责拆分（结构 roadmap 已登记为非目标，此处不重复立项，仅指出它与本阶段的先后关系）。
- SQL：把 `StreamSqlCompiler` 的输出从 XML 文本改为直接产出 v2 IR（E15/D7 的「自举绕行」消除）；是否换 EQL 解析器见 §十决策点。

### 与既有 roadmap 的关系

| 既有 roadmap | 本分析的处置 |
|---|---|
| structure-refactor（已收口） | 阶段 3 接续其「非目标」清单（巨型类拆分），方法论沿用 |
| r5-successors（RD-05 JobCoordinator 拆分、CC 系列等） | 阶段 3/4 吸收；若采用分区归属形态则 RD-05 随之注销 |
| production / productization / xdsl-full-coverage | 功能面声明与本分析的 IR 重构正交，可继续；`<sql>` 直出 IR 一条归阶段 4 |
| invariant-loop | 阶段 0/1 的修复按其模板销号 |
| deferred-unlock / sql-enhancement | 维持；其中涉及 DSL 形状的项建议等阶段 2 的 v2 词汇表定稿再执行，避免二次返工 |

## 八、优先行动与验收标准

**优先级排序**（收益/成本比从高到低）：

1. 阶段 0 全部——特别是 E8 修复：一个被基准盲区掩盖的 3–4 个数量级缺陷。
2. 阶段 1 全部：checkpoint 兼容门的判别力是数据安全的最后防线。
3. 阶段 2.1–2.3（IR + spec 驱动算子）：消除 D1/D2 的结构性根因。
4. 阶段 3.1（分叉收敛）：消除「分布式恢复对、本地恢复错」的形状风险。
5. 阶段 2.4 之后：按 owner 对定位与分布式形态的裁定推进。

**量化验收目标**（建议补进 vision；现状没有任何量化判据）：

| 目标 | 度量 | 门 |
|---|---|---|
| 多通道吞吐健壮性 | 探针场景「7 饱和 + 1 已结束」 | ≥ 饱和流吞吐的 50%（修复前实测 0.007%） |
| 均衡多通道吞吐 | 8×200 rec/s | 到达=消费（已达标，钉住防回退） |
| 端到端延迟 | 100 rec/s 单跳管道 p99 | ≤ 50ms（嵌入式） |
| checkpoint 停顿 | 状态 ≤ 100MB 作业 | ≤ 2s（静默式协议下） |
| 声明式覆盖率 | fraud S1 类场景的 DSL 行数 vs Java API 行数 | DSL ≤ Java 的 1/3 |
| Delta 可用性 | 在 S2 上以 delta 插入一个节点并改接一条边 | 不触碰任何位置性边 id |
| IR 纯度 | `core.model.v2` 包对 `io.nop.stream.*.operators`、函数接口的编译依赖 | 0（IR 不含可执行对象） |

## 九、Open Questions

- [ ] 静默式检查点（Tier 2）的停顿上限在 owner 的目标负载下是否可接受（需要一次 1GB 状态的实测）？
- [ ] v2 IR 的 schema 推断能做到什么程度——「必须显式声明」还是「xpl 可推断时自动」？
- [ ] 分区归属 worker 形态下，region failover 的既有投入（`SupervisionLoop`、materialization point）有多少可以平移？
- [ ] Kafka 连接器在「通道即日志」形态下是否直接映射为 Tier 1 通道（offset 对齐），替代现有 2PC-marker 形态？
- [ ] CEP 的 `Lockable`/SharedBuffer 状态布局在 v2 IR 的 `states[]` 声明面下如何表达（ perf-2279 登记的「CEP+RocksDB 三层缺陷链」是否随之消除）？
- [ ] 既有约 20 万行测试中，协议钉子类（checkpoint/wire/restore）在 v2 迁移中按差分钉复用的比例有多大？

## 十、需要 owner 裁定的决策点

按 vision §六的先例（框架核心决策必须人审），以下五项超出 AI 自行裁定范围：

1. **分布式形态**：保留 JobCoordinator/TaskManager（继续投入 RD-05 拆分）还是改为分区归属 worker（阶段 4，删掉自有调度/RPC/轮询消息服务）。本分析推荐后者。
2. **检查点协议**：接受「静默式协调快照（短暂停顿、无对齐缓冲）」替换「barrier 对齐 + channel state」作为目标协议。本分析推荐接受，理由见 §5.4。
3. ~~Java DataStream API 地位~~ **已裁定（owner 2026-11-25）**：DSL 最核心，DataStream API 只是构建 graph 的一个简便手段、围绕核心的外围——即采纳「降为 IR/graph 构建器」方向。落地形态归阶段 2（API 产 spec/IR，不再有独立的运行时形态）；执行顺序仍待 owner 排期。
4. **SQL 解析器**：继续手写子集解析（现状）还是复用 EQL 解析器落 IR（推荐，与 §5.5 一致）。涉及 `nop-orm-eql` 的 Protected Area 邻接面。
5. **量化验收目标**（§八表）是否采纳为 vision 成功标准——这是把「设计目的」从叙述变成可判定命题的前提。

## 附录：本分析新增的实测证据

- 探针源码与输出：`_tmp/nop-stream-analysis/InputGateProbe.java` / `input-gate-probe.txt`、`InputGateProbe2.java` / `input-gate-probe2.txt`（`_tmp/` 不入库；报告已摘录全部数字）。驱动对象为 2026-11-23 编译的 `nop-stream-core/target/classes`（源码其后无变更），JDK 26.0.1，macOS arm64。探针只使用公开 API（`ResultPartition(int)`/`write`/`close`、`InputChannel`、`InputGate(List, EdgeConfig)`、`read()`），未修改任何仓库文件。
- 结论复现要点：`readMultiChannel` 对每个非阻塞通道调 `channel.read(50ms)`（`InputGate.java:769`），空通道返回 null 后 `continue` 到下一通道——热通道每获得一次消费机会都要等所有空通道各超时一次；`isFinished()` 通道同样参与轮转（`:771-778` 先 `markFinishedChannel` 再 `continue`）。单通道走 `readSingleChannel`（`:429-433`）无此问题。

## References

- `ai-dev/design/nop-stream/00-vision.md`、`README.md`、`checkpoint-engine-convergence.md`
- `ai-dev/backlog/nop-stream-structure-refactor-roadmap.md`（v1.3 收口）、`nop-stream-r5-successors.md`
- `ai-dev/audits/evidence/nop-stream-perf-360/convergence.md`、`nop-stream-perf-2279/convergence-r2.md`
- `ai-dev/lessons/19-doc-ssot-and-evidence-first.md`
- `docs-for-ai/03-modules/nop-stream.md`、`docs-for-ai/01-repo-map/module-groups.md`（流处理引擎行）
- `nop-benchmark/nop-benchmark-stream/README.md`
- §三底账各条目的 `file:line` 锚点（本文件内）
