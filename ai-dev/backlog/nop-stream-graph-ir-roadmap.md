# nop-stream 图 IR 与装配层落地 roadmap

> Last updated: 2026-11-27（按深度审计补齐 S-E2 与 WI9/WI10 完成门）
> 位置：ai-dev/backlog/。书写约定与 mission-driver 兼容形态同 `nop-stream-structure-refactor-roadmap.md`：`## Work Item Status` + `- WI<n> 名称: \`status\``，状态集 `todo`/`ready`/`planned`/`done`；状态行尾部括注单层非嵌套全角括号；里程碑行 `★ **里程碑：<名> …**（解锁条件 …）：\`status\``。
> 设计权威：`ai-dev/design/nop-stream/graph-ir-and-builder-design.md`（规范性，本文档不复制其契约，只做执行拆分）。
> 证据与分析底账：`ai-dev/analysis/2026-11/2026-11-24-nop-stream-design-deep-analysis.md`（E1–E17 + D1–D11，锚点齐备；本文档 WI 描述中引用其编号）。
> 与既有 roadmap 的边界：本 roadmap 承接 design 的实现；模块边界类遗留归 `nop-stream-r5-successors.md`（RD-05 等维持）；功能声明面归 `nop-stream-productization-roadmap.md` / `nop-stream-xdsl-full-coverage-roadmap.md`（其中涉及 DSL 形状的新增项建议等 WI5 定稿再执行，避免二次返工）；checkpoint 协议本体与分布式形态不在本 roadmap 范围（design §3.8）。

## Purpose

把 nop-stream 从「Transformation 活对象图驱动」迁移到「纯数据图 IR 驱动 + 唯一装配点 + Provider 运行时」，实现 design 的四段管线（DSL → IR → Builder → Runtime）。完成后的可判定状态：

1. `io.nop.stream.core.model.graph`（GraphIR）对 operators/函数接口/bean 类型零编译依赖（CI 门禁）。
2. 执行、指纹、恢复兼容判定全部以 IR 为对象；`dagTopologyHash` 旧机制废止。
3. `copyForSubtask` 序列化复制体系、`SerializationRoundTripCopy` ShareRef 池删除。
4. 既有全部测试在 v2 路径下差分钉绿；DSL 文件（50 个）与 fraud S1/S2 场景行为不变（证据底账见 `ai-dev/analysis/2026-11/2026-11-24-nop-stream-design-deep-analysis.md`，含探针附录）。

## Work Item Status

- WI1 前置止血：InputGate 多通道轮询修复 + 基准补盲 + 错误消息去审计编号: `done`（独立于 IR 主线，可先行；对象：E8/E9/E17。修复 `InputGate.readMultiChannel` 逐通道 50ms 阻塞轮询与已结束通道参与轮转；`InputGateReadLoopBench` 增加多通道偏斜/已结束参数档并作回归门；`NopStreamErrors` 登记并替换用户可见消息中的 R5/F-06/C4-001 类审计编号。门：报告附录两探针场景吞吐恢复至饱和同量级；「7 饱和 + 1 已结束」吞吐下界断言测试入库）
- WI2 GraphIR 数据模型与 canonical JSON: `done`（`io.nop.stream.core.model.graph`：operators/streams/sources/sinks/states/patterns 纯数据类型 + `JsonTool` canonical 序列化 + 金样文件。不变量门禁入 CI：IR 包对 `io.nop.stream.**.operators`、函数接口、bean 类型零依赖（design §3.2 不变量 1）。门：金样入库；门禁脚本 + self-test 红绿实证）
- WI3 规范化编译器 normalize()：DSL 模型 → IR: `done`（纯函数变换，归一化规则表按 design §3.2：keyBy 摊平进边 partitioning、窗口/注册表内联展开、默认值显式化、sink 提交协议改显式声明标志、bean 与 xpl 保留为引用。**normalize 输入是 flow 纯数据模型——Transformation 活对象图不可作输入**：窗口 assigner/trigger 与 CEP Pattern 在该层已烧进算子工厂实例、声明形态不可逆丢失（E-B1）；DataStream API 各方法改为方法体内直接产出 IR，Transformation 图不进 normalize 也不进执行路径。门：canonical form 钉——同一语义的等价 DSL 写法，如 keyBy 顶点 vs 边 partition，normalize 结果逐字节相同并入库金样；50 个既有 .stream.xml 全部可 normalize 并快照）
- WI4 uid 身份与 IR 指纹 v2、恢复门切换: `done`（2026-11-27：指纹核心、门原语、正反例与迁移清单已落地；本 WI 的完成范围限于指纹模型与门原语。dagTopologyHash 消费面清零、身份消费面 #5–#10 销号及 owner doc 随动明确移交 WI6 S-E2 验收，不再挂在本 WI 未勾选项上；本地/TM 恢复必须接入同一 IR 门禁，见 WI6）（DSL 节点 id 必填契约已由现有 xdef 提供，Java API 路径确定性派生 id；`GraphIRFingerprint = SHA-256(canonicalJson)`，哈希面按 design §3.3：结构 + keying + states schema + 声明式 participant 标志，bean 与 xpl 源码不参与；`RestoreGates` 切换为 IR 指纹比对 + 结构差异摘要；旧 `dagTopologyHash` 随 WI6 生产链摘除后废止、指纹版本升位显式不兼容。**身份消费面迁移清单为交付物**：TaskLocation vertexId 语义、`PartitionedPlanGenerator` 的 operatorId 来源、状态路径与 ledger 命名、既有 checkpoint fixture 的重生成或双读兼容——逐项列明处置；存量 checkpoint 迁移工具裁定 go 或显式 defer 并登记 Open Questions。门：改边不改名则指纹变且恢复 fail-fast 带差异摘要；同名改显示名则指纹不变恢复通过——与现状 E5 行为相反的正反例测试入库）
- WI5 StreamJobBuilder 唯一装配点 + 算子 Provider 化: `done`（2026-11-27 落地：assembly 包 Provider 契约 + StreamJobBuilder；copyForSubtask 体系/序列化复制删除（grep=0）；shardable 声明属性（E3 两轮共识）；PerSubtaskFactory SPI + ProcessOperator fail-closed。遗留→WI6：IR→JobVertex FALSE 传播、window/join/cep kinds 的 flow 层 resolver、CEP 私有 round-trip 收敛）（`StreamJobBuilder` 消费 IR + 装配上下文产出 Provider 连线图；算子契约 `setup(SubtaskCtx)` 延迟实例化，形态对照 nop-batch `IBatchLoaderProvider.setup(context)`；SubtaskCtx = subtaskIndex/stateBackend/beanContainer/xpl 编译缓存。**执行计划构建面同步改造**：`GraphExecutionPlan` plan build 期的算子链实例依赖随之迁移——`ParallelismCheckable` 三分支检查全部改为声明属性：source/sink 节点带 shardable 声明，普通 transform 的 UDF 兜底分支由 builder 装配期对 bean 类做 `ParallelismCheckable` 类型探测写入 spec，DSL 显式声明可覆盖，setup 期声明与实际能力不一致 fail-closed；per-subtask `deepCopy` 链实例化移出 plan build，计划持有 Provider。**xdef/IR 声明属性的新增归本 WI**，纳入 E3 人审范围。删除 `copyForSubtask` 三态重载、`SerializationRoundTripCopy` 与 `SHAREABLE_LEAF_POOL`、`OperatorChain.deepCopy` 序列化路径、`SimpleStreamOperatorFactory` 序列化分支。横切装配——checkpoint 回调、状态绑定、watermark、指标——显式化并固定顺序。门：全仓 grep `copyForSubtask` 主代码命中=0；既有并行度>1 测试全绿，含 UDF 实现 `ParallelismCheckable` 的部署门正反例）
- WI6 执行路径切换至 IR 驱动、差分钉后摘除旧路径: `planned`（S-A~S-D 与 S-E1 已落地，S-E2 进行中；深度审计发现 4 个摘除阻断项：Provider 顶点远程部署/region 重启未迁移、本地/TM 恢复绕过 IR 门、`<sqlTransform>` IR 展开失效、runtime 测试编译引用已删除类。完成门新增：全部消费者经统一 Provider 访问契约；coordinator/本地/TM 恢复共用 IR 门；legacy builder 的声明校验与 IR normalize/assembly 全量对齐（一致性能力、分片能力、SQL/聚合/custom/window 配置等消费或 typed fail）；union 保留逐输入分区；keyBy 扇出按 downstream id canonical 排序、派生 id 冲突 fail-fast 且边级元数据完整保留；编译 sink 可达子图；identity/enumerator/2PC 消费 IR 声明；runtime test-compile 与远程/region 回归绿。gated multi-jvm 4 场景仅可登记 watch-only，不能替代可本地执行的 Provider 消费者单测）
- WI7 边 schema 构建期校验（渐进）: `done`（2026-11-27：edge schema 属性（E3 双子 agent 共识 R1 2M 全修复/R2 0B 0M、3m 处置）+ StreamEdgeSchemaValidator（原始声明面 in×out 配对、outputTag/自环排除）双入口挂载（builder build() + IR launch compiled-model）；incompat/dangling/one-sided/compatible 测试钉；无 schema 管道零行为变化（flow 347 全绿））
- WI8 DSL v2 词汇表（命名流绑定 + 多输出 CEP + 元素改名）: `todo`（`as`/`input` 命名流绑定替代位置性边 id；`<cep>` 多 pattern 各自输出命名流；`<source>` 连接器体改 `<script>` 消除一词两义；`broadcast` 属性改可选。**依赖 WI5 落地后启动**；迁移 Guide 归 `nop-stream-migration-guide.md`。门：fraud-s1 以多输出 CEP 重写后链数 4→1 且行为差分一致；delta 插入节点不触碰位置性边 id（报告 §八 Delta 验收项））
- WI9 SQL 编译器直出 IR: `planned`（2026-11-27 深度审计重开完成口径：`<sql>` 入口与节点形态 SPI 已落地，但 `<sqlTransform>` 因只扫描 `<stream>` 直接子节点而未命中实际所在的 `<transforms>`，IR launch 仍 fail-fast。修复发现路径并补 `sqlTransform → normalize → IR launch → sink` E2E 后才可转 `done`；既有 sql 模块 187 测试绿仅覆盖 legacy 路径，不能作为本声明面完成证据）
- WI10 全量收口与门禁固化: `todo`（`./mvnw clean install -T 1C` 全绿；CI 门禁新增 Provider 消费者访问约束：`JobVertex` 两种链形态互斥，兼容层之外禁止直接 `getOperatorChains().get(0)`，远程构建/TM 部署/region 重启/checkpoint/2PC/enumerator 探测均有覆盖；legacy builder 与 IR 的声明校验矩阵逐项对齐，禁止跳过 `ParallelismCheckable.validateParallelism`；真实 schema 语料覆盖不兼容/悬空/合法投影三类并明确投影裁定；文档与独立 closure audit 按原范围收口）

★ **里程碑：M1 IR 成为事实源**（WI2 + WI3 + WI4 done，IR 存在、可 canonical 化、指纹模型与恢复门原语就绪；coordinator/本地/TM 全入口切换归 M3）：`done`
★ **里程碑：M2 活对象复制废止**（WI5 done，Provider 化完成、序列化复制体系删除）：`done`
★ **里程碑：M3 旧路径摘除**（WI6 done，执行/指纹/身份全部 IR 驱动，差分归零留档）：`todo`
★ **里程碑：M4 收口**（WI7 + WI8 + WI9 + WI10 done 或显式 defer，门禁固化 + 文档收口 + closure audit）：`todo`

## 执行约束

- **E1 先钉后拆**（承接结构 roadmap 裁定）：WI3/WI5/WI6 全部行为保持型，重构前先以既有测试基线 + 金样 + 差分 harness 钉住现状，不接受「重构后测试也绿」作为完成证据。
- **E2 差分门是 WI6 的唯一完成标准**：单侧回归通过不构成摘除旧路径的依据；两路径在同一输入下 manifest 与恢复结果逐位一致方可摘除。
- **E3 Protected Area 人审替代机制（owner 常设指令）**：`stream.xdef` 结构变更（WI4 id 必填、WI5 shardable 声明属性、WI8 词汇表）与 `core.model` 结构变更（WI2）属框架核心引擎人审面；但 owner 已将**本 roadmap 范围内**的全部人审点（含 vision §六决策点变更请求与 E3 各 WI 门）裁定为「两个独立子 agent 对抗审查达成共识即可，不需人工确认」。执行协议：每个受审项由两个**互不共享上下文**的独立子 agent 先后审查（第 1 轮全量 + 修复；第 2 轮修复核验 + 新视角扫描），共识判据 = 终态 0 Blocker、0 未修复 Major、Minor 全处置或登记 watch-only；每轮 `[Blocker|Major]` + 证据 + 修复 ≤100 行，最多 2 轮（超轮次即升级人工）。共识证据（两轮结论 + 修复清单 + 锚点复核）记录于当日 `ai-dev/logs/`，作为对应 WI 状态行括注的依据。GraphIR 主设计的共识已于本 roadmap 起草阶段达成（R1：2 Blocker + 7 Major 全修复；R2：0 Blocker、2 Major 修复并经锚点复核），WI2 门视为已过。
- **E4 与失效裁定的重开联动**：WI1 重开 perf-360/2279 的 InputGate 裁定时，按 lessons 11 的审计计数校准要求在两份裁定文档中双向补记重开原因与新证据锚点。
- **E5 文档债随 WI 结清**：每个 WI 落地时同步其涉及的 owner doc/design 锚点，不积压到 WI10。

## Open Questions

- [ ] WI5 的 SubtaskCtx 是否需要携带 checkpoint 上下文（barrier tracker 注入点在 Provider 化后的落位）？
- [ ] WI4 指纹版本升位后，存量 checkpoint 的迁移工具是否本期交付（对照 `nop-stream-migration-guide.md`）？
- [ ] WI8 命名流绑定与现有 `<edges>` 的兼容期长度（一次性切换 vs 双读一版）？
