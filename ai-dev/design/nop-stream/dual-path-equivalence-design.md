# nop-stream 双路径运行时等价性契约设计

**范围**：`nop-stream/nop-stream-flow`（DSL 构建路径与 GraphIR 启动路径）、`nop-stream/nop-stream-core`（GraphIR 装配与执行运行时）
**状态**：active

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **双路径结果等价（非图同构）**：同一 XDSL 流模型经路径 A（`StreamModelDslBuilder` / `AdvancedTransforms` → DataStream API）与路径 B（`SqlIrExpander` → `StreamModelNormalizer` → GraphIR → `StreamJobBuilder` → `IrStreamLauncher`）执行后，必须产出等价的 sink 输出结果；不要求两条路径生成的 `JobGraph`、`OperatorChain` 或内部节点拓扑同构。
2. **两级输出等价口径**：
   - **单输入串行算子**（`parallelism=1` 且无多输入合流）：sink 输出必须满足**逐记录有序一致**（列表全等：元素值、数量与顺序均一致）。
   - **多输入合流或并行算子**（`union`、`join`、任意 `parallelism > 1` 的算子或含多源汇合的拓扑）：sink 输出必须满足**多重集（multiset）一致**（忽略非确定性的跨通道/跨 subtask 到达顺序，但元素值与频次必须完全一致）。
3. **允许差异必须显式声明且有架构理由**：两条路径在算子链形态（chaining）与 GraphIR 拓扑归一化形态上的结构差异属于已声明允许差异；任何未声明的语义偏差（丢数据、窗口退化、参数忽略、静默降级）一律视为缺陷而非允许差异。
4. **声明面与归一化契约不重复定义**：GraphIR 归一化规则、虚拟节点折叠与不变量以 [`graph-ir-and-builder-design.md`](./graph-ir-and-builder-design.md) §3.2 为唯一权威，本契约仅定义运行时结果等价口径与允许差异边界。

---

## 二、背景与动机

`nop-stream-flow` 当前并存两条从同一 XDSL 模型到任务执行的构建路径：

- **路径 A（DataStream 构造路径）**：由 `StreamModelDslBuilder` 与 `AdvancedTransforms` 将模型翻译为 DataStream API 调用链，再由 `StreamExecutionEnvironment` 生成执行图。
- **路径 B（GraphIR 装配路径）**：由 `SqlIrExpander` 与 `StreamModelNormalizer` 将模型归一化为纯数据 GraphIR，再经 `StreamJobBuilder` 与 `IrStreamLauncher` 装配 Provider 连线图并执行。

在路径 B 替代路径 A 成为唯一生产路径之前，仅校验声明面（参数消费与 typed reject）或仅比对 IR canonical JSON 不足以证明运行时行为一致：装配层与运行时的算子实例化、状态绑定、窗口触发和分区路由仍可能引入语义漂移。因此需要一份明确的运行时等价性契约，界定"什么叫等价"以及"哪些结构差异是被架构允许的"。

---

## 三、核心设计

### 3.1 运行时输出等价口径

给定同一合法 XDSL 流模型、相同的有限确定性输入序列与相同的函数语义，两条路径各自在独立执行环境中跑完至作业结束，其 sink 收集的输出序列按下表判定等价：

| 算子/拓扑类别 | 等价口径 | 判定语义 | 适用范围 |
|---|---|---|---|
| **单输入串行算子** | 逐记录有序一致（Ordered List Equality） | `outputA.equals(outputB)`；元素内容、总数与顺序完全相同 | 单源且 `parallelism=1` 的 `source`、`map`、`filter`、`flatMap`、`keyBy`、`window`+`aggregate`/`reduce`、`process`、`timestampsAndWatermarks`、`sideOutput`、`cep`、`custom`、`sink`，以及展开后仍为单输入串行的 `sql` / `sqlTransform` |
| **多输入合流 / 并行算子** | 多重集一致（Multiset Equality） | 按元素值（或规范键）统计频次，两组频次映射完全相等，不约束跨通道到达顺序 | `union`、`join`（含 `joinSideTag` 辅助展开）、任何 `parallelism > 1` 的算子或含多源并发注入的复合拓扑 |

> **多 sink / 侧输出拓扑**：每个 sink（含主输出 sink 与 `sideOutput` 侧输出 sink）各自按上述口径独立比对；主输出与侧输出通道不得串扰。

### 3.2 已声明允许的路径差异

两条路径在内部执行结构上允许存在以下差异，前提是最终 sink 输出严格满足 §3.1 等价口径：

| 差异类别 | 路径 A 形态 | 路径 B 形态 | 架构理由 |
|---|---|---|---|
| **算子链形态（Operator Chaining）** | DataStream API 按 `Transformation` 链化规则合并相邻算子 | `IrJobGraphCompiler` 基于 GraphIR 边与 `StreamJobBuilder` Provider 链化 | 链化是执行期优化策略而非业务语义；是否链化不改变记录内容与状态转移语义 |
| **GraphIR 拓扑归一化差异** | 保留 DSL 侧的中间构造对象（如 `KeyedStream`、`WindowedStream`、join 的 `union` + `keyBy` 组合） | 经 `StreamModelNormalizer` 与 launch 期重写折叠/展开为 canonical 节点与边（如 `<keyBy>` 摊平为边 `partitioning`、`<window>` 内联到下游算子、`join` 展开为 `joinSideTag` 节点） | GraphIR 以纯数据与规范拓扑为唯一事实源（详见 [`graph-ir-and-builder-design.md`](./graph-ir-and-builder-design.md) §3.2）；拓扑形态归一化是 IR 架构的核心目标，等价性只约束语义结果而非 DAG 同构 |
| **内部算子包装与节点 ID 派生** | DataStream 构造器生成的内部 vertex/operator 命名与包装类 | Provider 连线图按 IR 节点 `id` 与 `FlowKindResolvers` 生成的算子包装 | 内部实现载体不同，只要对外可观测的业务输出、侧输出路由与错误语义一致即可 |

**红线边界**：以下情况**不属于**允许差异，必须视为缺陷修复或按双路径一致的 typed reject 收敛：
- 任一路径静默丢弃或忽略声明属性（如窗口配置、触发器、速率限制、并行度、超时）；
- 同一合法模型在一条路径产出业务结果而在另一条路径退化为无窗/无键/空输出；
- 同一非法模型在一条路径 typed reject 而在另一条路径静默放行。

### 3.3 等价判定的确定性前置条件

为消除非业务噪声，双路径等价判定必须满足以下隔离与确定性约束：

1. **执行环境隔离**：路径 A 与路径 B 必须各自使用独立的 `StreamExecutionEnvironment` 实例（`StreamExecutionEnvironment` 为单次使用，共用会触发非法状态错误）。
2. **端点实例隔离**：内存 `SourceFunction` 与 `SinkFunction` 必须按路径分别构造独立实例，避免源游标被先跑路径耗尽或输出缓冲区互相污染。
3. **时间与 Watermark 确定性**：涉及事件时间与窗口的等价判定必须禁用墙钟周期漂移（显式设置 `watermarkInterval="0"` 或在源内确定性发射 watermark），确保两条路径在同一逻辑时间点触发窗口与定时器。
4. **函数解析一致**：两条路径通过各自的解析入口（路径 A 经 `BeanFunctionResolver`，路径 B 经 `AssemblyContext.FunctionResolver`）绑定语义相同的函数实现。

---

## 四、拒绝了什么

| 替代方案 | 拒绝理由 |
|---|---|
| 要求双路径生成的 `JobGraph` / DAG 同构 | 路径 B 的核心设计目标之一是通过归一化消除虚拟节点与语法糖（见 `graph-ir-and-builder-design.md` §3.2）；要求 DAG 同构会与 IR 归一化直接冲突 |
| 对所有算子一律使用 multiset 断言 | 单输入串行算子（`map`/`filter`/`flatMap`/`process` 等）天然保序；放宽为 multiset 会掩盖乱序、缓冲冲刷异常或重复发射顺序错误 |
| 对 `union`/`join`/并行算子强求有序一致 | 多源并发读取与多线程 subtask 调度具有固有非确定性到达顺序；强求有序会导致测试脆弱且不反映真实流语义 |
| 在等价验证中依赖默认 200ms 周期 watermark | 墙钟定时器在不同路径的启动耗时差异下会产生非确定性窗口触发，无法可靠判定语义等价 |
| 将未对齐的语义退化登记为"允许差异" | 允许差异只涵盖不改变业务结果的结构形态差异；能力缺失必须修复或 typed reject，不得以"允许差异"掩盖静默降级 |

---

## 五、与已有设计的关系

- [`graph-ir-and-builder-design.md`](./graph-ir-and-builder-design.md)（§3.2 GraphIR 形态契约与归一化规则、§3.5 `StreamJobBuilder` 与 Provider 契约）：定义路径 B 的规范化与装配事实源；本文档直接引用其归一化规则而不复制。
- [`stream-dsl-design.md`](./stream-dsl-design.md)：定义 XDSL 词汇与三入口合一契约；本文档约束同一 XDSL 在新旧两条执行路径上的运行时输出等价性。
- [`graph-model-design.md`](./graph-model-design.md)：定义 `JobGraph`、算子链化与 `TaskExecutor` 执行模型；本文档将链化形态差异界定为允许差异。
