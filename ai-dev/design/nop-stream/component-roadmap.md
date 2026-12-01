# nop-stream 组件边界与开发路线

> Status: active
> Parent: `README.md`
> 范围：组件职责与依赖边界。实现状态以 `docs-for-ai/03-modules/nop-stream.md` 为准；工作项状态以 `ai-dev/backlog/nop-stream-graph-ir-roadmap.md` 与 `ai-dev/backlog/nop-stream-design-goal-closure-roadmap.md` 为准，本文不复制状态块。

## 1. 定位

nop-stream 是 Nop 平台中**声明式图模型驱动的可分布式执行引擎**。核心 canonical 模型是 GraphIR；XDSL/Delta、Java DataStream API 与 SQL 是三种受支持的构造入口，最终统一经过 `StreamJobBuilder` 装配为 Provider 连线图。

核心取舍是保留 DataStream 概念、窗口聚合、CEP、checkpoint、key-group 重分布和双流等值 join；不引入非等值/范围 join、广播状态、通用异步算子或 Flink Slot/Netty 运行时结构。详细边界以 `00-vision.md` 为准。

## 2. 组件边界

| 组件 | 模块/包 | 职责 | 上游契约 |
|---|---|---|---|
| C1 构造入口 | core `datastream`；flow；sql | Java API 直接构造 GraphIR；XDSL/Delta normalize；SQL 编译为声明 XNode 后 normalize | GraphIR |
| C2 规范化与装配 | core `model/graph`、`assembly` | canonical JSON、IR 指纹、normalize、Provider 解析、算子链融合 | GraphIR → JobGraph + Provider |
| C3 计划与执行 | core `execution`；runtime | PartitionedPlan、DeploymentPlan、LOCAL/DISTRIBUTED 分发、Task/SubtaskTask | Provider 连线图 |
| C4 算子运行时 | core `operators` | 算子生命周期、窗口、timer、watermark、source/sink、union/join/CEP 接入 | `setup(SubtaskCtx)` |
| C5 状态管理 | core `state` | keyed/operator state、namespace、KeyGroup 路由、状态 codec、重分布 | StateDescriptor / 状态声明 |
| C6 Checkpoint | core/runtime `checkpoint` | barrier、协调器、epoch manifest、participant、fencing、持久化 | IR 声明的 participant/commit protocol |
| C7 CEP | nop-stream-cep | NFA、SharedBuffer、Pattern API、声明式模型、统一状态后端接入 | CEP IR 形态与 StateDescriptor |
| C8 连接器 | nop-stream-connector | nop-batch Loader/Consumer、IMessageService、CDC 等 Source/Sink 适配 | GraphIR source/sink 声明 |
| C9 分布式运行时 | nop-stream-runtime | TaskManager、Coordinator、RPC、registry、远程数据通道 | DeploymentPlan 与统一 Provider 访问面 |

### 2.1 不可破坏的依赖方向

- C1 不依赖 C3/C6，只产出 GraphIR 或 DSL 模型。
- C2 是 GraphIR 到运行时的唯一装配点；C3 不再从 Transformation 或 StreamComponents 推导 canonical 语义。
- C4 在 subtask setup 时由 Provider 实例化；计划构建期不复制或实例化 live operator chain。
- C5/C7 使用平台状态与 timer 生命周期，不自管绕过 checkpoint 的窗口状态。
- C6 的 participant 与 commit protocol 来自 IR 声明；运行时注册表不得反向成为第二语义源。
- C8 通过 `IBatchLoader`/`IBatchConsumer` 与 `IMessageService` 接入平台，不绕过平台自建连接设施。
- C9 的控制面、数据面、编排面保持分离；跨 JVM 下发 canonical 装配描述与计划，不下发 live operator 对象。

## 3. Provider 与算子工厂

`JobVertex` 的模板 `operatorChains` 与 `chainProvider` 互斥。兼容层之外的生产消费者必须通过统一 Provider 访问契约取得链，不得直接读取首链。

窗口、join、CEP 等不同 IR kind 由 builder 解析到对应 Provider；默认 factory、注册表或反射只用于 Provider 解析，不得在运行时重建另一套图语义。工厂缺失、能力声明不一致或声明能力不足时 fail-fast，不静默回退到 Memory 后端、非分片算子或简化 checkpoint 路径。

## 4. 平台不变量

- Checkpoint 持久化必须通过 `IJdbcTemplate` + `IDialect`，禁止直接使用 `java.sql.Connection`。
- Barrier 只能由 source 读取线程注入，并随统一数据通道传播。
- epoch manifest durable 之前，sink transaction 不得 commit。
- 所有 keyed state 使用 job-global `maxParallelism` 的确定性 KeyGroup 路由。
- 所有持久状态使用稳定 `operatorId`，状态路径不得包含 deployment/run/attempt id。
- Timer 状态是窗口和 CEP exactly-once 的必要状态。
- 所有 GraphIR 可序列化为 canonical JSON，且不含可执行对象。

## 5. 开发与验收路线

实施顺序固定为：GraphIR/normalize → `StreamJobBuilder`/Provider → 执行计划与运行时切换 → checkpoint/state/window/CEP 支撑 → 连接器与 SQL/XDSL 上层能力。

执行时遵循以下闭环：

1. 以当前源码和测试建立行为基线，不以历史文档中的“已完成”代替证据。
2. 每次只规划一个可独立验收的交付单元，并写入对应 roadmap/plan。
3. 先添加正确结果的正反例回归，再修改实现。
4. 经 nop-ib 完成编译与模块测试；最终发布打包才使用 Maven wrapper。
5. 同步 owner doc 与当日日志，运行文档链接检查。
6. 只有五条产品成功标准逐条具备实际执行的 `e2e-proved` 证据后，才能关闭产品目标 roadmap。

具体切片与关闭门禁：

- GraphIR/Provider 迁移：`ai-dev/backlog/nop-stream-graph-ir-roadmap.md`
- 产品目标验收：`ai-dev/backlog/nop-stream-design-goal-closure-roadmap.md`
- 当前能力与硬限制：`docs-for-ai/03-modules/nop-stream.md`

## 6. 拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| Transformation DAG 作为 canonical 执行模型 | 活对象图不可 canonical 序列化，且无法让 API/XDSL/SQL 共享同一语义源 |
| 计划构建期深拷贝算子链 | 依赖 Java 序列化、ShareRef 池与运行对象，破坏纯数据 IR 与跨 JVM 部署边界 |
| 消费者直接读取 `operatorChains.get(0)` | 绕过 Provider 互斥约束，使远程/region 重启路径重新依赖模板链 |
| 运行时注册表反推 checkpoint participant | 与 IR 声明分叉，破坏编译期校验和稳定恢复身份 |
| 直接 DataSource/自管状态容器 | 绕过 Nop 平台基础设施及 checkpoint/分片生命周期 |
