# nop-stream 声明式 DSL 设计

> Status: active
> Parent: `01-architecture-baseline.md`

## 1. 定位与目标

nop-stream DSL 是基于 XLang 元模型（xdef）的声明式流处理定义语言，用 XML 描述拓扑、算子、窗口、状态、能力与容错配置。

核心目标：

1. **三入口合一**：XDSL、Delta 与 Java DataStream API 最终生成同一类 canonical GraphIR，运行时不区分入口来源。
2. **可逆计算**：支持 `x:extends`、`x:override` 与 Delta 分层，在 DSL 模型层复用和差量定制。
3. **可移植性**：GraphIR 与执行后端解耦，同一 IR 可装配为 LOCAL、DISTRIBUTED 或其他满足能力声明的后端。
4. **声明完整性**：默认值、分区、窗口、状态与提交协议在 normalize 后显式化；IR 不含可执行对象。
5. **稳定身份**：DSL 节点 `id` 必填，是状态、checkpoint、指标与恢复兼容的稳定身份。

## 2. 元模型结构

```text
stream.xdef (根)
├── checkpoint                  → CheckpointConfigModel
├── environment                 → StreamEnvironmentModel
├── windowingStrategies         → WindowingStrategyModel[]
├── coders                      → CoderModel[]
├── schemas                     → StreamSchemaModel[]
├── requirements                → StreamRequirement[]
├── checkpointParticipants       → String[]
├── transforms                  → TransformModel[]
│   ├── source / map / flatMap / filter
│   ├── keyBy / window / aggregate / reduce / process
│   ├── cep / sink / union / sideOutput / custom
│   └── sql / sqlTransform
├── edges                       → StreamEdgeModel[]
├── patterns                    → CepPatternGroupModel[]
├── onStart / onEnd / onError   → xpl 回调
```

`transforms` 与 `edges` 是按 `id` 标识的 keyed list。节点通过 `as` 声明输出命名流，通过 `input` 绑定输入命名流；边 id 是稳定的数据通道身份，不是位置编号。

## 3. 核心设计决策

### 3.1 显式 DAG

流处理天然是多 source、多 sink、union、side output 与 CEP 多输出的 DAG。XDSL 使用 `transforms + edges` 表达拓扑，Java API 的链式调用只是 GraphIR 的构造便利，不形成第二套模型。

分区策略是边的属性：FORWARD、HASH、REBALANCE、BROADCAST、UNION 等由边声明；keyBy 在 normalize 后摊平为边 partitioning，不成为执行节点。

### 3.2 DSL 注册表与 IR 展开

DSL 可以定义 windowingStrategies、coders、schemas 等注册表以便复用，但注册表不是第二语义源。normalize 必须：

- 将 `strategyRef`、聚合器、join、窗口注册表引用就地展开；
- 将默认值显式写入 IR；
- 保留 bean 名与 xpl 源码为引用字符串；
- 保证展开后的 GraphIR 不含注册表引用或可执行对象。

### 3.3 CEP 模式

CEP 支持内联 pattern 与外部 `.cep.xml` 引用。normalize 后将模式展开为 IR `patterns[]` 与状态声明；一个 `<cep>` 节点可携带多个 pattern，每个 pattern 输出独立命名流，无需复制整条算子链。

### 3.4 Checkpoint 与提交协议

Checkpoint 是管线级配置。source/sink 的可重放性、分片能力、participant 与 commit protocol 必须在 IR 中显式声明；setup 期校验实际函数能力与声明一致，不一致 fail-closed。不得通过运行时探测活对象静默覆盖声明。

### 3.5 SQL 入口

`<sql>` 与 `<transforms>` 内的 `<sqlTransform>` 共用同一 SQL 编译 SPI，先产出声明节点树，再由同一 normalizer 生成 GraphIR 节点、边与声明 spec。展开器必须发现两种声明位置；两种入口都必须具备 normalize → IR launch → sink 的端到端证据，不得回读为另一套流模型。

## 4. normalize 映射

`StreamModelDslBuilder`/IR normalizer 直接消费 DSL 模型并生成 GraphIR，不把声明翻译为 DataStream API 活对象图。

| XDSL | GraphIR 形态 | 函数/引用解析 |
|---|---|---|
| `<source>` | source spec + source 节点 | bean 名或 xpl 源码；连接器参数显式化 |
| `<map>` / `<flatMap>` / `<filter>` | transform 节点 + 输入/输出绑定 | bean 名或 xpl 源码 |
| `<keyBy>` 或 HASH 边 | 边 `partitioning{type,keyExpr}` | keyExpr 保留为声明 |
| `<window>` | window spec + 状态声明 | assigner/trigger/evictor/函数引用全量内联 |
| `<aggregate>` / `<reduce>` | transform + window/state spec | bean 或 xpl 引用，按上游声明解析 |
| `<process>` | transform 节点 | bean 引用；keyed 与非 keyed 形态显式区分 |
| `<cep>` | CEP 节点 + `patterns[]` + states + 多输出流 | pattern 引用展开，函数 bean 保留引用 |
| `<union>` | 多输入节点 + 逐输入边 | 每输入保留 partitioning 与边级元数据 |
| `<sideOutput>` | 带 `outputTag` 的命名输出流 | tag 稳定标识，消费端注册路由 |
| `<timestampsAndWatermarks>` | watermark/timestamp 声明 | 策略 bean 或 xpl 引用 |
| `<custom>` | `kind=custom` 节点 + params | Provider 类型与参数 spec |
| `<sink>` | sink spec + sink 节点 | bean/xpl 引用 + participant/commitProtocol |
| `<sql>` / `<sqlTransform>` | SQL 编译器生成的子图 | 共用 SQL SPI，不产生第二模型 |

### 4.1 关键约束

- window/aggregate/reduce 的输入类型、keying 与窗口声明必须匹配；不匹配时构建期 typed fail。
- 每个有状态节点（window/aggregate/reduce/join/CEP/用户 stateful UDF）与有状态 source/sink 必须产出完整 `GraphStateDecl` 及 `GraphNode.states[]` 引用；Provider setup 对声明和实际状态集合做双向校验。内部私有 stateName、空 states 占位或仅快照测试不能替代声明闭环。
- 函数只能以 bean 名或 xpl 源码引用进入 IR；不得把函数实例、算子工厂或 Transformation 写入 IR。
- union 的每个输入都是独立通道，禁止统一强制 FORWARD。
- keyBy 扇出按 downstream id canonical 排序；首边保留原 id，派生 id 冲突 fail-fast，派生边完整保留 outputTag 与流控元数据。
- 编译目标是 sink 可达子图；断连且不可处理的节点必须显式失败。
- 未知 kind、未实现字段或不支持的能力必须 typed fail，不得静默忽略或降级。

## 5. 内联 xpl 与取消语义

内联 xpl source 是长循环体，取消必须可被函数体观察：

- source body 通过 `SourceContext.isCancelled()` 轮询取消状态；生产上下文读取 mailbox cancelled 标志。
- 推荐形态为 `while (!ctx.isCancelled()) { ...; ctx.collect(x); }`。
- 循环条件观察到取消后正常返回属于优雅退出；取消后的 `collect()` 可以抛协作中止异常以快速解栈。
- 包装器自身的 cancel 标志不是 source body 的可靠观察面；不得伪造默认返回 false 的上下文为“已取消”。
- LOCAL、DISTRIBUTED 与 region 重启路径最终汇合到 mailbox cancelled 标志。

其他内联函数在 setup 期按源码哈希编译并缓存；编译产物不进入 IR，不跨 JVM 序列化。

## 6. 并行度与锁定

并行度解析顺序固定为：

```text
transform 级声明 > stream 级声明 > 引擎默认值 1
```

- `parallelism` 必须为正整数；非法值 typed reject。
- `parallelismLocked=true` 的节点强制为 1，任何非 1 声明均 fail-closed。
- HASH 目标并行度必须传递到对应分区边；不得因隐式分区默认值把数据集中到 subtask 0。
- parallelism 影响 JobVertex 展开与链边界，但是否进入 hashFace 由 GraphIR 指纹契约决定；部署合法性与恢复兼容必须分别校验。
- 2PC sink 与其他节点使用同一并行度声明规则；恢复时的并行度兼容由 checkpoint/rescale 契约校验。

## 7. 构建错误与位置

所有 DSL 构建错误必须尽可能携带声明位置 `file:line`：

- 解析器将 `SourceLocation` 回填到模型对象；
- transform 错误锚定 transform，edge 错误锚定 edge，模型级错误锚定根节点；
- bean 解析错误锚定声明该 bean 的元素；
- 编程式合成模型没有位置时不伪造 `file:line`；
- `conf-validate` 与 dry-run 必须保留并渲染位置信息。

错误消息使用稳定错误码与英文详情，不得把审计编号或内部计划编号暴露给用户。

## 8. Delta 定制

`.stream.xml` 使用标准 `DslModelParser` 与 `xdef:support-extends="true"`。Delta 在 DSL 模型层合并，合并结果重新 normalize 为 GraphIR；不得 patch runtime object。

### 8.1 入口

| 入口 | 用法 | 场景 |
|---|---|---|
| `x:extends` | `x:extends="/path/base.stream.xml"` | 显式继承任意基础管线 |
| `_delta/<layer>/` | 同路径 delta + `x:extends="super"` | 分层覆盖产品管线 |

`default` 层自动激活；其他层通过 `nop.core.vfs.delta-layer-ids=<layer>` 显式启用。

### 8.2 合并语义

- 同 id transform/edge：delta 属性覆盖 base，未指定属性继承。
- 新 id：追加。
- `x:override="remove"`：删除。
- `x:override="replace"`：整体替换。
- 顶层非 keyed 配置按元素/属性覆盖。

### 8.3 Fingerprint 与 Delta

Delta 不维护独立指纹。合并后的 DSL 必须 normalize 为 GraphIR，并计算统一的 `GraphIRFingerprint`：

- 节点、边、分区、keying、窗口、状态 schema、CEP pattern 结构、participant/commit protocol 等 hashFace 字段变化会改变指纹。
- bean 名、xpl 源码、checkpoint interval、TTL 与流控调优参数是否参与哈希，严格按 `graph-ir-and-builder-design.md` §3.3，不得另行解释。
- 同一入口内的等价语法，或显式共享 id/bean/source 引用的跨入口 fixture，必须生成逐字节相等的 canonical JSON。不同合法身份命名的等价作业只要求 GraphIR 类型、规范化结构语义与业务结果一致，不要求完整 JSON 逐字节相同。Java API 使用显式 uid 或稳定调用路径派生 id，显示名不参与身份。
- fingerprint 相等不代表业务实现相同；逻辑变更的显式迁移与恢复兼容由独立迁移策略处理。

## 9. 多后端适配

同一 GraphIR 可由不同 DeploymentPlanProvider 装配：

- LOCAL：GraphExecutionPlan + TaskExecutor；
- DISTRIBUTED：IStreamExecutionDispatcher + JobCoordinator/TaskManager；
- 其他后端：必须实现相同 Provider、能力声明、状态与 checkpoint 契约。

后端选择不得改变 GraphIR 语义；不支持的能力 typed fail。

## 10. 文件组织

```text
_nop/schema/stream/
├── stream.xdef
├── pattern.xdef
└── resource-spec.xdef

application/
├── pipeline.stream.xml
├── patterns/
│   ├── rapid-transaction.cep.xml
│   └── account-takeover.cep.xml
└── _delta/
    └── prod/
        └── pipeline.stream.xml
```

## 11. 关联设计

| 主题 | 文档 |
|---|---|
| GraphIR、normalize、指纹、Provider | `graph-ir-and-builder-design.md` |
| DataStream API 与核心算子 | `core-design.md` |
| 图模型与执行引擎 | `graph-model-design.md` |
| Checkpoint 与恢复 | `checkpoint-design.md` |
| CEP | `cep-design.md` |
| 提交前校验 | `pre-submit-validation-design.md` |
