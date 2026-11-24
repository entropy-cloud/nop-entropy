# nop-stream 高层设计原则

**范围**：`nop-stream` 子系统
**状态**：active

---

## 一、产品定位

nop-stream 是 Nop 平台的流处理引擎，定位为**声明式图模型驱动的可分布式执行引擎**。

核心模型是 **StreamModel**——可序列化的算子图及其组件注册表。它可由三种入口构造：
- **XDSL 声明式定义**：直接描述 StreamGraph 拓扑、算子配置、分区策略，经 `DslModelParser(.stream.xml) → flow.model.StreamModel → StreamModelDslBuilder → DataStream API` 构建可执行管线（见 `nop-stream-flow`）
- **Java DataStream API**（当前 Builder）：编程方式构造 Transformation DAG，编译为 StreamModel
- **Delta 定制**：Nop 平台的可逆计算机制，在模型层叠加差量修改（`x:extends` 显式 base path + `_delta/<layer>/` 目录分层覆盖），合并后的模型经既有 `StreamModelDslBuilder` 构建+执行

三种入口最终生成同一套 canonical StreamModel，经过统一的五层执行管线编译执行。

## 二、成功标准

1. 用户可以仅通过 Java DataStream API 构建包含 source → window/aggregate → sink 的完整流处理管线，并正确执行
2. StreamModel 是唯一 canonical 入口——Java API、XDSL 和 Delta 三种路径生成同一类模型，运行时不区分入口来源
3. Checkpoint 可从任意 durable epoch 恢复，恢复后端到端 exactly-once 语义可独立验证
4. 分布式执行模式可通过 `DeploymentMode.DISTRIBUTED` + 多 TaskManager 实例运行，控制面/数据面/编排面三面分离
5. CEP 引擎（NFA + SharedBuffer）可独立使用，也可作为算子接入统一状态后端

## 三、不可违反的约束

| # | 约束 | 含义 |
|---|------|------|
| 1 | **图模型为核** | StreamModel（可序列化算子图）是系统核心。XDSL、DataStream API 和 Delta 都是它的构造路径，运行时只执行模型 |
| 2 | **模型优先** | 所有语义由可序列化模型决定。执行计划用可序列化、可对比、可 Delta 定制的 plan 表达分布式语义。状态恢复用稳定 ID 和 epoch manifest 路由 |
| 3 | **可替换后端** | 本地线程、远程进程、外部引擎都遵守同一语义契约。backend 通过 `StreamBackendCapability` 声明能力 |
| 4 | **语义不降级** | source 不可重放或 sink 不具备严格提交能力时，不允许声明 `STRICT_EXACTLY_ONCE`。语义等级必须在 runtime metrics 中暴露 |
| 5 | **稳定身份** | 所有持久状态必须有稳定 `operatorId`（用户显式 uid > 模型路径 > 结构 hash）。状态路径不能包含 `deploymentId`、`runId` 或 `attemptId` |
| 6 | **统一数据通道** | Record、Barrier、Watermark 三者通过同一数据管线传输。Barrier 不需要独立 RPC 通道 |
| 7 | **最小控制面** | 使用 Nop 的模型和租约抽象表达分布式控制，不引入 Flink 的 SlotSharingGroup、Netty 网络栈等结构 |
| 8 | **Nop 平台集成** | 使用 IJdbcTemplate、IBatchLoader、IMessageService、JsonTool 等平台基础设施，不绕过平台自建基础设施 |

## 四、显式 Non-Goals

本系统**不做**以下事情：

| Non-Goal | 理由 |
|----------|------|
| 双流 Join（非等值 / 范围 / 广播 join） | 复杂度极高。**收窄裁定（D2）**：双流**等值** join（hash / window merge）与静态维表 lookup join 已纳入规划（见 `sql-landing-decision.md` 与 `join-operator.md`）；非等值 / 范围 / 广播 join 仍排除，可通过 CEP 或外部 lookup 替代 |
| SQL API（Flink SQL / Table 栈复刻、代价优化器、方言全覆盖） | **收窄裁定（D2）**：窄范围流 SQL 已纳入——复用 nop-orm-eql 的 EQL 作载体，覆盖单表查询、窗口聚合与等值 join（见 `sql-compiler-contract.md`）；完整 Flink SQL / Table 栈复刻、代价优化器与方言全覆盖仍排除，GraphQL 继续承担主 API 职能 |
| 大规模并行（PB 级吞吐） | 分布式解决高可用和资源隔离。几十 GB 状态级别由远程 Redis/状态后端承载 |
| 复制 Flink Runtime 结构 | 不引入 SlotSharingGroup、Netty 网络栈、二进制序列化体系。学习 Flink 语义边界，但实现结构自主 |
| 在线/自动 reshard（运行时自动重分片） | `parallelism` 变化在 `maxParallelism` 上界内是 supported rescale（restore 时按 KeyGroupRange 区间路由）；`maxParallelism` 变化需显式离线 reshard migration action。仅运行时自动重分片不在范围内 |
| 异步算子 | 增加算子线程模型复杂度，当前阶段聚焦同步算子链 |

## 五、设计收敛路径

设计按以下顺序收敛，不可逆序：

1. **先定义核心模型**（StreamModel、StreamComponents、Transformation DAG）
2. **再定义编译管线**（StreamGraph → JobGraph → PartitionedPlan → DeploymentPlan）
3. **再定义执行引擎**（算子链、数据交换、分布式控制面）
4. **再补 Checkpoint、状态管理、窗口、时间模型等支撑子系统**
5. **最后实现连接器、CEP、XDSL 编排等上层能力**（XDSL 编排由 `StreamModelDslBuilder` 承载）
6. **在其上扩展窄范围 SQL 编译层与 join 算子**（EQL → 流模型的编译器、双流等值 join / 分析窗口算子，见 `sql-compiler-contract.md`；复用而非改动阶段 1-4 既有语义，收窄裁定 D2）

只要这条顺序不乱，设计就不会滑入"先写 runtime 再补模型"的陷阱。

## 六、必须由人决策的决策点

以下决策不可由 AI 自行发明，必须经过显式确认：

1. `StreamModel` 的核心结构变更（如新增 Transformation 类型、修改 StreamComponents 注册表结构）
2. 定位变更（从"流处理引擎"改为其他定位）
3. 状态后端的变更（Memory → Redis → RocksDB）
4. Checkpoint 协议的变更（如从单 in-flight 扩展为多 in-flight）
5. 分布式模式的通信模型变更（IMessageService → 其他传输）
6. `maxParallelism` 的变更（需显式 reshard migration action）

### 六裁决记录

**#4 — Unaligned checkpoint 是否构成"Checkpoint 协议变更"**

裁定：**不构成需要单独人审批的协议变更。** 理由：决策点 #4 的判据是并发模型变更——示例即"从单 in-flight 扩展为多 in-flight"。Unaligned checkpoint **保持 single-in-flight 约束不变**（一次仍只追踪一个 in-flight epoch，multi-concurrent 是独立扩展职责）。它只变更两件事：(a) barrier 处理模式（aligned 阻塞对齐 → 可选 unaligned 快照在途数据并立即完成），(b) snapshot 内容（`TaskEpochSnapshot` 新增 `ChannelState`）。这两者不改变 checkpoint 并发协议，而是在既有 single-in-flight 协议内的运行时优化与快照扩展。协议不变量（§八 4–6：barrier 由 source 线程注入并随数据 channel 传播；manifest durable 前不 commit；恢复从最新 durable epoch）全部保持。详细行为语义见 `checkpoint-design.md` §2.11。

**#1 — 窄范围 SQL 所需的 StreamModel 结构变更**

裁定：**窄范围 SQL 所需的结构变更已获授权。** 授权范围限定为两类：(a) 新增 Transformation 类型——union 多输入通路与双输入 join 形态所需；(b) `StreamComponents` 注册表新增条目——参数化窗口声明、聚合声明面（aggregators）、join 声明面（joins），编译落点裁定 D14=(a)（参数化算子面）。本裁定**不覆盖**决策点 #2-#6：定位、状态后端、checkpoint 协议、通信模型与 maxParallelism 均不变；§八 15 条设计不变量是被验证对象而非被修改对象。

> 授权边界注记 1：授权 (b) 已落地——`StreamComponents.declarativeRegistries` 以 flow-free 载体 `StreamComponentEntry` 收录 aggregators/joins 条目；**schemas 条目为授权原文之外的实施延伸**（schemas 声明面有其独立授权，其注册条目是该授权的注册实现），在此显式补记。条目为描述性规范化载体，不含可执行语义，未改 §八 15 条不变量的被验证对象地位。

> 授权边界注记 2：**joins 既有条目的字段级扩展授权补记**——`StreamJoinSpecModel` 条目内单一 `timeout` 字段参数化为 `leftTimeout`/`rightTimeout` 双字段声明（非对称窗口 join timeout），属授权原文之外的实施延伸（授权 (b) 列举的三类注册表条目不含既有条目内字段参数化），在此显式补记，比照上条先例格式。**本补记的实质理由（与上条不同，不可平移其理由）**：条目集与条目类型不变（joins 仍是授权 (b) 已覆盖的条目），仅将既有 timeout 字段参数化并扩展构建期校验面，不触碰授权 (a) 的 Transformation 类型；leftTimeout/rightTimeout 为可执行语义参数（非描述性载体），其语义由构建期校验与判别性测试钉死。**边界**：本补记不改变授权 (a)(b) 的既有范围——新增注册表条目类型仍限授权原文所列，范围之外的新条目类型或条目集变更仍属本决策点人审门。

**#XDSL-TOUCHPOINTS — xdsl-full-coverage 五项触点裁定**

按 roadmap 预设默认方向裁定（零解禁、零 Non-Goal 推翻）。五项裁定：

- **(a) 通用异步算子：维持 §四 Non-Goal，不解除。** 五引擎对比裁定已维持 per-record 异步 lookup 排除（异步性收敛在物化刷新层）；通用异步算子属 §六决策点人审面，无新增 owner 诉求不改判。异步 I/O 走同步替代声明形态（process bean 承载外部调用 + 有界容量与超时行为契约 + 显式串行语义标注）。
- **(b) 非等值/区间 join：维持 §四排除项，不解除。** D2 收窄仅纳入等值 join；区间谓词声明面无 demonstrated user need。`BETWEEN` 区间语义走声明式变通形态（`<union>` + 多次两路等值 join + `<process>` 聚合 + 事件时间过滤），变通形态进 owner doc。
- **(c) `<sideInputs broadcast>` 属性语义：go。** 语义钉死为「有限维表注入方式」标记——构建期或低频更新的有限维表只读快照，声明该 sideInput 复制到所有并行实例；不引入流式广播状态、不引入 BroadcastState 类型，守 §七 #G36。
- **(d) DISTINCT SQL 口径：精确口径归 `<sql>` 面**（并显式 supersede 早期不支持清单行的 DISTINCT 聚合条目）；**声明面聚合目录交付 distinct 计数的近似口径**（dedup 集合语义 + 内存上界说明）并文档化两口径边界。
- **(e) transform 级 SQL：`<sql>` 顶层唯一约束的内核不放宽——`<sql>` 顶层生成器是唯一 SQL 编译设施（单一事实源）；「模型内嵌 SQL 片段」若走第二编译路径则与 §三 #1「图模型为核、运行时只执行模型」的收敛路径相悖。** transform 形态经 owner 裁定解除延期后按共用同一 SPI provider/解析器的片段契约交付（见 `sql-subset-and-semantics.md` §8），非第二编译设施。其余触发条件 = 真实多段 SQL 管线声明诉求出现。

影响面：(d) 近似口径落地、(c) sideInput 语义落地、(a)(b) 同步替代/声明式变通分支、tail 源裁定不做（bounded 重放 + DRAIN 变通）、多表目标形态声明面（CatalogTable 前置已具备）。

**deferred-unlock（owner 指令解除）**：#XDSL-TOUCHPOINTS (e) 延期项中的 **transform 形态**经 owner 裁定解除：`<sqlTransform>` 顶点声明面交付（`ISqlStreamCompiler.compileTransform` 片段契约 + `expandSqlTransforms` 拼接，见 `sql-subset-and-semantics.md` §8）。**边界不变式维持**：`<sql>` 顶层唯一约束不放宽（`<sqlTransform>` 与顶层共用同一 SPI provider/解析器，非第二编译设施）；其余四项裁定 (a)(b)(c)(d) 与 §四 Non-Goals 零变更。

## 七、核心取舍

- **保留**：Barrier 快照、算子链化、多 Task 并行执行、窗口/CEP 语义、key-group 重分布（KeyGroup 模型 + `parallelism` rescale + `maxParallelism` 离线 reshard migration）
- **保留（非核心路径）**：DataStream API——作为 StreamModel 的编程构造器，但不是最终用户的主入口
- **去除**：复杂（非等值 / 范围）Join、广播流、异步算子（广播流 / BroadcastState 的永久排除裁定见 `### 七裁决记录` #G36；双流**等值** join 的 hash / window 两种已收窄纳入，收窄裁定 D2，见 `join-operator.md`）
- **聚焦**：单流窗口聚合 + CEP 模式匹配 + Checkpoint 容错

### 七裁决记录

**#G36 — BroadcastState 是否纳入范围**

裁定：**永久排除（no-go），不引入专用 BroadcastState 类型。**

依据：
1. §七/§四 既有的排除理由（复杂度极高、用例有限、可通过 CEP 或外部 lookup 替代）经核对仍然成立。
2. 无 demonstrated production user need——无任何用户/场景要求广播状态。
3. nop-stream 已落地 operator state 重分布（`RedistributionMode.UNION`/`BROADCAST`/`SPLIT_DISTRIBUTE`，见 `RedistributionMode.java` + `MemoryOperatorStateBackend` + `TestE2EOperatorStateRedistribution`）。其中 `BROADCAST` 模式（restore 时每个 subtask 收全量副本）已部分覆盖「配置流/规则流分发到所有并行实例」这一 broadcast state 的典型用例，专用 BroadcastState 类型非必需。
4. 复杂双流 broadcast join 语义属 §四 Non-Goal「双流 Join」，与本裁定一致排除。

替代路径：配置/规则分发 → operator state `BROADCAST` 重分布 + `ICheckpointedFunction`；复杂模式匹配 → CEP 引擎；外部维表 → `IBatchLoader` lookup。

如未来出现 demonstrated production user need（broadcast state 特有能力无法被上述替代覆盖），可重启 vision 决策流程（以本裁定记录为重启评估基线）。

**#MULTI-ENGINE — 五引擎对比缺口裁定**

裁定：**§四 Non-Goals 六行与 #G36 边界维持不变、零解除。** 五引擎对比（Flink/TDengine/Hazelcast/SeaTunnel）核定的缺口经逐条 go/defer/exclude 裁定，承载与状态见 AI 开发记录区对应 roadmap；其中两条涉及本 vision 边界的事项裁定如下：(a) per-record 异步 lookup 算子**维持排除**（§四「异步算子」不变）——维表 lookup 增量以「复用既有同步 lookup join 路径 + 本地物化 + 后台有界并发刷新」形态落地，异步性收敛在物化刷新层，不进入算子线程模型；(b) broadcast state **维持 #G36 永久排除**。cdc-design schema evolution defer 与 K8s defer 均维持。裁定全文见 `multi-engine-gap-adjudication.md`。

## 八、设计不变量

以下不变量不可违反：

1. 所有持久状态必须有稳定 `operatorId`
2. 所有 keyed state 必须有确定性 `KeyGroup` 路由（`key → keyGroupId` 仅依赖 job-global `maxParallelism`）
3. `PartitionedPlan` 是 parallelism、edge partition、state route、checkpoint route 的唯一语义来源
4. Barrier 只能由 source 读取线程注入，并随数据 channel 传播
5. Epoch manifest durable 之前，sink transaction 不得 commit
6. 恢复必须从最新 durable epoch manifest 开始
7. Source 不可重放或 sink 不具备严格提交能力时，不允许声明 `STRICT_EXACTLY_ONCE`
8. 旧 attempt 和旧 coordinator 必须被 fencing
9. Timer state 是窗口和 CEP exactly-once 的必要状态
10. Delta 只能修改模型，不能 patch runtime object 来改变语义
11. 所有 `StreamModel` 必须包含 `StreamComponents` registry
12. 所有 `StreamRequirement` 必须在编译时和运行时校验
13. 所有 transactional operator 必须实现 `CheckpointParticipant`
14. 所有分布式 edge 必须配置 `EdgeConfig`
15. 所有作业终止必须明确 `JobTerminationMode`

## 九、核心隐喻

nop-stream 的运行方式：

1. **入口**：StreamModel 可由 XDSL、DataStream API 或 Delta 合成三种路径构造
2. **编译为 canonical StreamModel**（含 StreamComponents、StreamRequirement、fingerprint）
3. **五层执行管线**：StreamModel → StreamGraph → JobGraph → PartitionedPlan → DeploymentPlan（RuntimeTopology 运行时实例视图概念已退役：运行时实例视图职能由 `ClusterRegistry`/`RuntimeNode`/liveness 承担）
4. **部署模式选择**：`DeploymentMode.LOCAL`（线程池）或 `DeploymentMode.DISTRIBUTED`（多 TaskManager 实例）
5. **数据通道**：StreamRecord、CheckpointBarrier、Watermark 三者通过统一的 `RecordWriter → ResultPartition → InputChannel → RecordReader` 管线传输
6. **分布式 exactly-once**：epoch checkpoint + barrier 对齐 + CheckpointParticipant + fencing

### 分布式执行架构

分布式模式采用三面分离：

| 面 | 职责 | 传输 |
|---|---|---|
| 控制面 | 作业调度、task 分配、cancel | `IStreamTaskRpcService` / `IStreamCoordinatorRpcService` |
| 数据面 | 记录传输、barrier/watermark 传播 | `IMessageService` + RemoteResultPartition / RemoteInputChannel |
| 编排面 | Invokable 安装、算子链配置 | 直接 Java 调用 |

---

## 十、拒绝了什么

| 方案 | 拒绝理由 |
|------|---------|
| 复制 Flink Runtime 三层调度（ExecutionGraph） | nop-stream 用 `IStreamExecutionDispatcher` SPI 替代，LOCAL 模式 JobGraph 直接生成 Task，DISTRIBUTED 模式由 SPI 分发 |
| 直接 `DataSource.getConnection()` 做 checkpoint 存储 | 违反 Nop 平台规范，不支持多数据库方言。必须通过 `IJdbcTemplate` + `IDialect` |
| 独立线程注入 Barrier | 与 source 读取线程竞争，破坏切点语义。Barrier 必须作为数据流元素在 source 读取线程中注入 |
| 自管 HashMap 做窗口状态 | 不参与平台 keyed state 生命周期管理（checkpoint、恢复、分片路由）。必须使用 namespace-based state |
| 为每个部分匹配独立复制 CEP 事件列表 | 内存开销随匹配路径数线性增长。使用 SharedBuffer + 引用计数 |
