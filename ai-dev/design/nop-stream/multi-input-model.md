# multi-input-model——union 多输入模型设计

> Status: active
> 本文覆盖：union 顶点模型、多入边拓扑的 GraphIR 表达与执行语义、平行边与边去重的边界、多输入内核约束的处置。
> 读者：nop-stream 内核维护者、join 算子与多输入回归测试的实现者。
> 实现锚点：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/`（`model/graph`、`assembly`、`execution`、`operators/StreamUnionOperator`）。
> 相关裁定：`sql-landing-decision.md`（D14）、`graph-ir-and-builder-design.md`。

## 1. 定位与决策

union 多输入通路是 SQL 双流 join 与多源合流的地基。Java DataStream API、XDSL/Delta 与 SQL 均把 union 表达为同一类 GraphIR：一个多输入 union 算子及每条声明输入对应的一条边。运行时只消费 GraphIR 经 `StreamJobBuilder` 装配出的 Provider 连线图。

### 1.1 关键决策

| 决策 | 选择 | 理由 | 拒绝的替代 |
|---|---|---|---|
| union 顶点形态 | **真实执行顶点**（pass-through `StreamUnionOperator`） | 下游单输入契约无法承载多入边；真实顶点复用既有多 channel InputGate，合流发生在顶点的 gate 层 | 逻辑塌缩——需改下游契约，破坏面大 |
| 数据元素溯源 | **不保留 channelIndex** | union 语义是合流，元素无输入身份；需要区分两条输入的 join 使用 join 算子及显式左右输入绑定 | 给普通 union 数据强加输入身份 |
| 平行边合法性 | **union 目标保留每声明边一条物理边**；非 union 目标维持顶点对去重 | union 按声明边数消费输入通道；self-union 必须双份交付，非 union 重复边可能造成双写 | 全局按边建 JobEdge——链内扇入回归 |
| 平行边 matrix 键控 | **IdentityHashMap** | 平行边的普通 equals 相等但必须各自持独立 matrix；identity 键控不改边的公共契约 | 给边增加公共序号字段，波及恢复面 |
| operator 级水位合并 | **维持二输入上界并显式落档** | 运行时主路径经 InputGate 按 channel min 合并；`AbstractStreamOperator.forInputsCount(2)` 只影响直接调用 wire 级回调的使用者 | 参数化 forInputsCount——无消费场景 |

## 2. 组件与协作

```mermaid
flowchart LR
    A[DataStream.union API] --> IR[GraphIR union + N 条输入边]
    X[XDSL / SQL] --> IR
    IR --> B[StreamJobBuilder]
    B --> J[JobGraph + Provider]
    J --> P[PartitionedPlan / DeploymentPlan]
    P --> I[InputGate 多 channel]
    I --> O[StreamUnionOperator 转发]
```

- `DataStream.union(DataStream<T>...)`：校验非空数组与 null 元素，直接向 GraphIR 增加 union 节点和逐输入边。
- `StreamJobBuilder`：为 union 节点解析 Provider，保留逐输入分区与边级元数据；union 是多入边链边界，不折入单输入下游。
- `StreamUnionOperator`：record/watermark/watermarkStatus 全转发，`processBarrier` 继承基类快照协议；无状态。
- `GraphExecutionPlan`：以 identity 方式为平行边配置独立交换 matrix，避免相等边共享错误资源。

## 3. 语义契约

- **合流顺序不定义**：输入间元素交错顺序无保证；每元素按声明边数到达输出。
- **重复声明边=重复合流**：DSL 对同一上游声明两条边入同一 union，等价于流合入两次；normalize 与 builder 均不去重（no-silent-drop）。
- **HASH 边禁入 union**：构建期 fail-fast（`ERR_STREAM_EDGE_HASH_REDUNDANT`，指引 union 后 keyBy）——union 合流原始记录，无法承载 per-input keyBy。
- **多入边 gate 配置一致性**：declared-vs-declared 四字段值不一致 fail-fast（`ERR_STREAM_INVALID_ARG`）；undeclared 边让位于 declared，declared 间冲突不得静默继承首边。
- **remote topic 消歧**：平行边 topic 加 `#序号`（仅重复对出现；既有 topic 名不变）。
- **IR 身份稳定**：keyBy 摊平为边 partitioning，不作为 union 后的额外执行节点；union 的确定性 id 与输入边顺序进入 canonical 身份面。

## 4. 边界与义务归属

| 项 | 归属 |
|---|---|
| barrier 对齐/水位 min 合并/exactly-once 多输入回归三件套 | `TestMultiInputBarrierAlignment` / `TestMultiInputWatermarkMinMerge` / `TestMultiInputExactlyOnceCheckpoint` |
| join 的输入区分 | join 算子使用显式双输入绑定，不依赖普通 union 的 channelIndex（见 `join-operator.md`） |
| operator 级二输入水位合并参数化 | 已裁定不参数化；如需改动须先修订 §1 决策表 |
| 平行边命名规范 | 见 §3 remote topic 消歧；残余扩展项状态见对应 roadmap |
| 本地 runner 同 JVM 首次 execute 后不交付 | E2E 每 execute 使用独立 init/destroy 周期 |
