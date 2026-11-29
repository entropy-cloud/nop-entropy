# nop-stream 高层设计原则

**范围**：`nop-stream` 子系统
**状态**：active

---

## 一、产品定位

nop-stream 是 Nop 平台的流处理引擎，定位为**声明式图模型驱动的可分布式执行引擎**。

核心模型是 **GraphIR**——与 DSL 语法无关、可 JSON 序列化、可规范哈希的纯数据算子图。它由三种入口构造：
- **XDSL 声明式定义**：描述算子、边、窗口、状态与容错配置；Delta 在 DSL 模型层合并后，由规范化编译一次生成 GraphIR
- **Java DataStream API**：在方法体内直接构造 GraphIR，是编程式简便入口，不生成另一套 canonical 模型
- **SQL 编译器**：把窄范围流 SQL 编译为声明 XNode，再由同一 normalizer 生成 GraphIR；`<sql>` 与 `<sqlTransform>` 共用同一编译器，不产生第二套执行模型

三种入口最终生成同一类 canonical GraphIR；`StreamJobBuilder` 是唯一装配点，运行时只消费 IR 派生的 Provider 连线图。GraphIR 的完整契约见 `graph-ir-and-builder-design.md`。

## 二、成功标准

1. 用户可以仅通过 Java DataStream API 构建包含 source → window/aggregate → sink 的完整流处理管线，并正确执行
2. GraphIR 是唯一 canonical 入口——Java API、XDSL/Delta 与 SQL 声明编译路径最终生成同一类模型，运行时不区分入口来源
3. Checkpoint 可从最新 durable epoch 自动恢复，也可从任一 retained durable epoch 经显式 savepoint 入口恢复；端到端 exactly-once 语义可独立验证
4. 分布式执行模式可通过 `DeploymentMode.DISTRIBUTED` + 多 TaskManager 实例运行，控制面/数据面/编排面三面分离
5. CEP 引擎（NFA + SharedBuffer）可独立使用，也可作为算子接入统一状态后端

## 三、不可违反的约束

| # | 约束 | 含义 |
|---|------|------|
| 1 | **图模型为核** | GraphIR（纯数据、可序列化算子图）是系统核心。XDSL、DataStream API、SQL 与 Delta 都是它的构造路径，运行时只执行 IR 派生的装配结果 |
| 2 | **模型优先** | 所有语义由 GraphIR 决定。执行计划用可序列化、可对比、可 Delta 定制的 plan 表达分布式语义。状态恢复用稳定 ID 和 epoch manifest 路由 |
| 3 | **可替换后端** | 本地线程、远程进程、外部引擎都遵守同一语义契约。backend 通过 `StreamBackendCapability` 声明能力 |
| 4 | **语义不降级** | source 不可重放或 sink 不具备严格提交能力时，不允许声明 `STRICT_EXACTLY_ONCE`。语义等级必须在 runtime metrics 中暴露 |
| 5 | **稳定身份** | 所有持久状态必须有稳定 `operatorId`（DSL 节点 id，或 Java API 的确定性派生 id）。状态路径不能包含 `deploymentId`、`runId` 或 `attemptId` |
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

1. **先定义核心模型**（GraphIR：节点、边、分区、状态、requirements、source/sink 能力声明）
2. **再定义唯一装配与编译管线**（GraphIR → `StreamJobBuilder` → JobGraph/`PartitionedPlan` → `DeploymentPlan`）
3. **再定义执行引擎**（Provider 延迟实例化、算子链、数据交换、分布式控制面）
4. **再补 Checkpoint、状态管理、窗口、时间模型等支撑子系统**
5. **最后实现连接器、CEP、XDSL 编排等上层能力**（XDSL 与 Delta 在模型层规范化到 GraphIR）
6. **在其上扩展窄范围 SQL 编译层与 join 算子**（EQL → 声明 XNode → 同一 normalize → GraphIR 的编译器、双流等值 join / 分析窗口算子，见 `sql-compiler-contract.md`；复用而非改动阶段 1-4 既有语义，收窄裁定 D2）

只要这条顺序不乱，设计就不会滑入"先写 runtime 再补模型"的陷阱。

## 六、必须由人决策的决策点

以下决策不可由 AI 自行发明，必须经过显式确认：

1. `GraphIR` 的核心结构或指纹语义变更（如新增算子种类、状态 schema、source/sink 能力声明）
2. 定位变更（从"流处理引擎"改为其他定位）
3. 状态后端的变更（Memory → Redis → RocksDB）
4. Checkpoint 协议的变更（如从单 in-flight 扩展为多 in-flight）
5. 分布式模式的通信模型变更（IMessageService → 其他传输）
6. `maxParallelism` 的变更（需显式 reshard migration action）

### 六裁决记录

**#4 — Unaligned checkpoint 是否构成"Checkpoint 协议变更"**

裁定：**不构成需要单独人审批的协议变更。** 理由：决策点 #4 的判据是并发模型变更——示例即"从单 in-flight 扩展为多 in-flight"。Unaligned checkpoint **保持 single-in-flight 约束不变**（一次仍只追踪一个 in-flight epoch，multi-concurrent 是独立扩展职责）。它只变更两件事：(a) barrier 处理模式（aligned 阻塞对齐 → 可选 unaligned 快照在途数据并立即完成），(b) snapshot 内容（`TaskEpochSnapshot` 新增 `ChannelState`）。这两者不改变 checkpoint 并发协议，而是在既有 single-in-flight 协议内的运行时优化与快照扩展。协议不变量（§八 4–6：barrier 由 source 线程注入并随数据 channel 传播；manifest durable 前不 commit；恢复从最新 durable epoch）全部保持。详细行为语义见 `checkpoint-design.md` §2.11。

**#1 — GraphIR 与窄范围 SQL 的结构边界**

裁定：**GraphIR 作为唯一 canonical 模型，且窄范围 SQL 所需的 union、双输入 join、参数化窗口与聚合声明已获授权。** DSL 注册表在 normalize 阶段展开为 IR 节点、边与声明 spec，不把注册表保留为第二语义源。授权不覆盖决策点 #2-#6；§八 15 条设计不变量是被验证对象而非被修改对象。GraphIR 的详细形态与 canonical 指纹规则以 `graph-ir-and-builder-design.md` 为准。

**#XDSL-TOUCHPOINTS — xdsl-full-coverage 五项触点裁定**

按 roadmap 预设默认方向裁定（零解禁、零 Non-Goal 推翻）。五项裁定：

- **(a) 通用异步算子：维持 §四 Non-Goal，不解除。** 五引擎对比裁定已维持 per-record 异步 lookup 排除（异步性收敛在物化刷新层）；通用异步算子属 §六决策点人审面，无新增 owner 诉求不改判。异步 I/O 走同步替代声明形态（process bean 承载外部调用 + 有界容量与超时行为契约 + 显式串行语义标注）。
- **(b) 非等值/区间 join：维持 §四排除项，不解除。** D2 收窄仅纳入等值 join；区间谓词声明面无 demonstrated user need。`BETWEEN` 区间语义走声明式变通形态（`<union>` + 多次两路等值 join + `<process>` 聚合 + 事件时间过滤），变通形态进 owner doc。
- **(c) `<sideInputs broadcast>` 属性语义：go。** 语义钉死为「有限维表注入方式」标记——构建期或低频更新的有限维表只读快照，声明该 sideInput 复制到所有并行实例；不引入流式广播状态、不引入 BroadcastState 类型，守 §七 #G36。
- **(d) DISTINCT SQL 口径：精确口径归 `<sql>` 面**（并显式 supersede 早期不支持清单行的 DISTINCT 聚合条目）；**声明面聚合目录交付 distinct 计数的近似口径**（dedup 集合语义 + 内存上界说明）并文档化两口径边界。
- **(e) transform 级 SQL：`<sql>` 顶层生成器是唯一 SQL 编译设施（单一事实源）。** transform 形态按共用同一 SPI provider/解析器的片段契约交付（见 `sql-subset-and-semantics.md` §8），最终仍归一为 GraphIR，非第二编译设施。其余触发条件 = 真实多段 SQL 管线声明诉求出现。

影响面：(d) 近似口径落地、(c) sideInput 语义落地、(a)(b) 同步替代/声明式变通分支、tail 源裁定不做（bounded 重放 + DRAIN 变通）、多表目标形态声明面（CatalogTable 前置已具备）。

**transform 级 SQL 授权**：`<sqlTransform>` 顶点声明面使用 `ISqlStreamCompiler.compileTransform` 片段契约，与顶层 `<sql>` 共用同一 SPI provider/解析器；两者都必须有 normalize → GraphIR launch → sink 输出证据。其余四项裁定与 §四 Non-Goals 不变。

## 七、核心取舍

- **保留**：Barrier 快照、算子链化、多 Task 并行执行、窗口/CEP 语义、key-group 重分布（KeyGroup 模型 + `parallelism` rescale + `maxParallelism` 离线 reshard migration）
- **保留（非核心路径）**：DataStream API——作为 GraphIR 的编程构造器，但不是最终用户的主入口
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
3. GraphIR 是 parallelism、edge partition、state route、checkpoint route 与 participant/commit protocol 的唯一语义来源；`PartitionedPlan`/`DeploymentPlan` 是由 GraphIR 与 Provider 装配结果派生的执行视图，不得反向覆盖声明
4. Barrier 只能由 source 读取线程注入，并随数据 channel 传播
5. Epoch manifest durable 之前，sink transaction 不得 commit
6. 自动恢复必须从最新 durable epoch manifest 开始；任一 retained durable epoch 只能经显式 savepoint 入口恢复
7. Source 不可重放或 sink 不具备严格提交能力时，不允许声明 `STRICT_EXACTLY_ONCE`
8. 旧 attempt 和旧 coordinator 必须被 fencing
9. Timer state 是窗口和 CEP exactly-once 的必要状态
10. Delta 只能修改 DSL 模型并重新 normalize 为 GraphIR，不能 patch runtime object 来改变语义
11. 所有 GraphIR 必须可序列化为 canonical JSON，且不包含任何可执行对象
12. 所有 `StreamRequirement` 必须在编译时和运行时校验
13. 所有 transactional operator 必须在 GraphIR 中声明 participant/commit protocol，并实现 `CheckpointParticipant`
14. 所有分布式 edge 必须配置 `EdgeConfig`
15. 所有作业终止必须明确 `JobTerminationMode`

## 九、核心隐喻

nop-stream 的运行方式：

1. **入口**：XDSL、Java DataStream API 与 Delta 均归一为 GraphIR；SQL 编译器先把声明编译为 XNode，再由同一 normalizer 产出 GraphIR
2. **canonical 模型**：GraphIR 显式描述节点、边、分区、状态、requirements、source/sink 能力与结构指纹
3. **装配与执行管线**：GraphIR → `StreamJobBuilder` → JobGraph → `PartitionedPlan` → `DeploymentPlan` → Provider setup → Task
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
