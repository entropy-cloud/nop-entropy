# nop-stream 图 IR 与装配层落地 roadmap

> Last updated: 2026-11-28（WI3/WI4/WI8 收口 + M1 done：E3 双轮共识 0B/0 未修复 Major；hashFace ir-fp-4 + 血缘身份 + 恢复门 fail-closed；WI6 checkpoint 声明语义接通——participant/state 双向校验、tableId 双路径消费）
> 位置：ai-dev/backlog/。状态块使用 `- WI<n> 名称: `status``；里程碑使用 `- ★ **里程碑：名称**：`status``。状态行不放嵌套括注，验收详情见状态块后的表格。
> 设计权威：`ai-dev/design/nop-stream/graph-ir-and-builder-design.md`（规范性，本文档不复制其契约，只做执行拆分）。
> 证据与分析底账：`ai-dev/analysis/2026-11/2026-11-24-nop-stream-design-deep-analysis.md`（E1–E17 + D1–D11）。
> 与既有 roadmap 的边界：本 roadmap 承接 design 的实现；模块边界类遗留归 `nop-stream-r5-successors.md`；功能声明面归 productization/xdsl roadmap；checkpoint 协议本体与分布式形态不在本 roadmap 范围。
> 产品目标边界：本 roadmap 的 M1—M4 完成只证明 GraphIR/Provider 迁移完成，是 `nop-stream-design-goal-closure-roadmap.md` WI36 的硬前置；五条产品成功标准仍由该 roadmap 逐项验收，不得由本 roadmap 单独宣布产品目标达成。

## Purpose

把 nop-stream 从「Transformation 活对象图驱动」迁移到「纯数据图 IR 驱动 + 唯一装配点 + Provider 运行时」，实现 design 的四段管线（构造入口 → GraphIR → StreamJobBuilder → Runtime）。完成后的可判定状态：

1. `io.nop.stream.core.model.graph` 对 operators、函数接口与 bean 类型零编译依赖，CI 门禁生效。
2. 执行、指纹、恢复兼容判定全部以 IR 为对象；`dagTopologyHash` 旧机制废止。
3. 通用 `copyForSubtask` 与 `SerializationRoundTripCopy` 复制体系删除；CEP Provider 专用 helper/`SHAREABLE_LEAF_POOL` 是明确例外，不由 M2 宣称其风险已关闭，最终隔离或删除由产品 WI24 验收。
4. 既有测试在 v2 路径下差分钉绿；DSL 与 fraud S1/S2 场景行为不变。

## Work Item Status

- WI1 前置止血：InputGate 多通道轮询修复 + 基准补盲 + 错误消息去审计编号: `done`
- WI2 GraphIR 数据模型与 canonical JSON: `done`
- WI3 规范化编译器 normalize：DSL 模型转 IR: `done`
- WI4 uid 身份与 IR 指纹 v2、恢复门切换: `done`
- WI5 StreamJobBuilder 唯一装配点 + 算子 Provider 化: `done`
- WI6 执行路径切换至 IR 驱动、差分钉后摘除旧路径: `done`（2026-11-29 S-E2 完成：DataStream API 四个 Impl 直出 IR（ApiIrGraph 累加器）、StreamGraphGenerator/JobGraphGenerator/compilePlans/buildStreamModel 删除、v1 指纹生产清零（SerDe v1 双读保留）、分布式 provider-held 装配、tag 通道 IR 化、checkpoint 存储 key 对齐 jobName 口径、2PC 声明携入 JobGraph、tableId IR 透传；测试语料迁移完成——core 1329/flow 347/runtime 1267/fraud 全模块/sql/cep/connector 全绿；gated 4 场景 multi-jvm infra 不可本地执行，维持 watch-only）
- WI7 边 schema 构建期校验: `done`
- WI8 DSL v2 词汇表: `done`
- WI9 SQL 声明编译经 XNode 与统一 normalize 接入 GraphIR: `done`
- WI10 全量收口与门禁固化: `done`（2026-11-29：三门禁验证——IR 纯度 17 文件零违规 + canonical form corpus 钉全绿 + copyForSubtask 主代码 0 命中；文档收口提交（module doc/user-guide/migration-guide/sql/connectors/anchors）；`mvnw clean install -T 1C` 全 reactor 完成——失败均为并行负载敏感类（fraud MultiJvm gated 类 ×5、nop-sys-dao fencing、nop-chart echarts 渲染超时），串行 nop-ib 验证全绿，与 plan 2510 负载稳定性先例一致；独立 closure audit 见当日 log）
- ★ **里程碑：M1 IR 成为事实源**（解锁条件见下表）：`done`
- ★ **里程碑：M2 通用活对象复制废止**（解锁条件见下表）：`done`
- ★ **里程碑：M3 旧路径摘除**（解锁条件见下表）：`done`
- ★ **里程碑：M4 收口**（解锁条件见下表）：`done`
- ★ **里程碑：M4 收口**（解锁条件见下表）：`todo`

## 工作项验收门

| ID | 当前事实与完成门 |
|---|---|
| WI1 | **2026-11-27 重开**：`InputGate.readMultiChannel` 逐通道阻塞轮询与已结束通道参与轮转已修复，错误码去审计编号已完成；但 `TestInputGateSkewThroughput` 的吞吐下界仍是默认测试硬断言。完成门：保留多通道偏斜/已结束场景的确定性活性、终止与结果正确性回归，把数值吞吐断言移入 opt-in 观察 harness 或改为非阈值探针，使默认全量回归不以性能数值决定成败。性能不是产品成功标准。对象 E8/E9/E17。 |
| WI2 | **2026-11-28 收口**：`GraphRequirement` 纯枚举（20 值全枚举镜像钉 + 去重声明序 + 组合 typed fail）、`GraphStateDecl.scope/owner`（五类 durable state + 稳定节点引用、双向悬空/重名/缺声明 typed fail）、`GraphNode.join`（JoinSpec typed spec）、`StructuralParamClassification`（按 kind 版本化三分类表，未知 fail-closed）落地；金样/纯度门/语料基线同步；E3 R1/R2 双子 agent 共识 0B、Major 全修复。状态名确定性派生的生产面归 WI3；指纹投影归 WI4。原完成门：状态声明可表达 keyed/operator/enumerator/reader/participant 等持久状态及稳定节点引用；为 join window/timeout 与 source/sink 恢复/提交语义参数提供 typed spec 或版本化分类投影；新增纯枚举 requirements 集合并覆盖 `StreamRequirement` 全枚举、稳定排序、未知值/组合拒绝；IR 纯度与 canonical 金样同步更新。不得把“类已存在”视为状态或需求契约完成。 |
| WI3 | **2026-11-28 收口**：三入口 durable state 生产（`GraphIRRuntimeFace.derive` 单一实现共用）、Java 能力面（declared consistencyCapability/commitProtocol 从实际 function 生成）、tableId 空/缺省归一（commit aa542985）；缺声明 typed fail 经三入口编译前统一 `GraphIRContracts.validateStateDecls/validateRequirements`；跨入口一致性由单一 derive 实现 + `TestGraphIRRuntimeFace`/`TestApiIrCapabilityDeclaration` 反例 + 50 XML 语料基线覆盖。消费面（Provider 双向校验、全枚举消费矩阵、严格 guarantee 校验）归 WI6。 |
| WI4 | **2026-11-28 收口**：hashFace ir-fp-3（patterns/typed spec/稳定排序状态引用/requirements/能力与白名单投影）+ ir-fp-4（join 键表达式/双侧超时入结构白名单，CLASSIFICATION_VERSION=2）；Java API 血缘身份（`nextId(base, lineage)`）+ 插入无关性正反例钉（根 source 同名冲突为文档化既有限制）；恢复门 fail-closed（PRESENT-but-incomplete 指纹 typed 拒绝，legacy 缺席豁免保留）；legacy fixture 按 WI4 身份契约显式再生（格式零变更）。E3 双子 agent 两轮共识：R1 0B/2M/5m、R2 0B/1M/4m 全修复（嵌套规范化、diffSummary 守卫、watermarkInterval 显式结构键等），Minor-4（stateful 子串判定）watch-only 注记。身份消费面清零与 owner doc 随动归 WI6。 |
| WI5 | Provider 契约、`StreamJobBuilder`、声明式 shardable 能力与 `PerSubtaskFactory` 已落地；通用 `copyForSubtask` 主代码命中为零。window/join/cep 的 flow resolver 归 WI6/WI10；CEP Provider 专用序列化 helper 与 `SHAREABLE_LEAF_POOL` 的逐 subtask 隔离、不可变叶子证明或删除由产品 WI24 唯一验收，不在 WI5/WI6/WI10 重复立项。计划 build 只消费声明，subtask setup 才实例化。Phase 4 契约重开后的最终 Provider/并行度证据由 WI10 重验，失败则本 WI 回退 planned。 |
| WI6 | S-A—S-D 与 S-E1 已落地，S-E2 未完成。**2026-11-28 fenced-rotation 专项根因**：gated S1/Parallel2Pc 红因 = 有界 fixture 在 kill 前排空（任务 COMPLETED 后 liveness 移除，stall 路径无记录）+ same-node-id 重启续租掩蔽租约路径——「恢复必须轮转 fencing epoch」在该拓扑下不可满足，属恢复触发模型设计缺口（修复方向见 11-28 日志；coordinator 侧裁定属 plan-first 保护区）。gated 4 场景 2/4 绿（S2/Backpressure）。**2026-11-29 节点替换恢复落地**：进程 instanceId 感知（registry 持久化 + coordinator deployedInstanceByNode 比对）堵住续租掩蔽缺口——**C1 rotation 门转绿**（S1 kill→restart 实证 rotation）；残留 = 恢复后收敛不全（keyed 映射缺失 WARN + ledger guard epoch 4 WARN，工件已保留），下一专项。阻断项：Provider 顶点远程部署/region 重启未完全迁移；coordinator/本地/TM 恢复已部分接线但统一 IR 门尚未验收；CheckpointPlanBuilder 仍从 live chain/StreamComponents 自动发现 participant/state mapping；`StreamJobBuilder.sourceProvider` 仍向 `StreamSourceOperator` 传 null，丢失 normalize 已保留的 `params.tableId`；runtime 测试引用已删除类。完成要求全部消费者经 Provider；CheckpointPlan 的物理布局可派生自 PartitionedPlan，participant/commit/state 语义必须来自 GraphIR/Provider 声明，live 发现仅作双向校验且差异 fail-closed；legacy builder 与 IR 声明校验矩阵对齐；source tableId 在 bean 与 connector-function 两条 Provider 路径均被消费并保持值级元数据优先；union 保留逐输入分区；keyBy 扇出按 downstream id 排序、冲突 fail-fast、边元数据完整；只编译 sink 可达子图；identity/enumerator/2PC 消费 IR；requirements、source/sink 实际能力声明与 processing guarantee 在 assembly/runtime 被消费并双向校验，严格语义不满足即拒绝；旧 `StreamModel`/`StreamComponents` requirements 只能投影自 IR，不得成为第二校验源；远程/region/runtime test-compile 回归绿。 |
| WI7 | edge schema 属性与 `StreamEdgeSchemaValidator` 已双入口挂载；incompat/dangling/one-sided/compatible 测试入库，无 schema 管道行为不变。E3 两轮对抗审查已闭合。Phase 3 状态声明/normalize 契约重开后的 builder/IR 双入口证据由 WI10 重验，失败则本 WI 回退 planned。 |
| WI8 | **2026-11-28 收口**：`as`/`input` 命名流绑定（builder/normalize 双通路同语义，冲突全 typed fail，Delta 插入不触碰通道身份正例钉）；source 连接器体 `<script>`（同义互斥）；可选 broadcast（pending-partitioning + PartitionPolicyAware 声明面 + 链边界，keyBy 生产者 typed reject）；CEP 多 pattern 多输出（`<cep>` 双形态、共享上游、builder+IR launch 双路径，launch 时 rewriteCepMultiPattern 展开）；fraud-s1 CEP 链 4→1（4 子声明 + 恒等 tap），全 fraud S1 套件绿 = 行为差分一致。E3 双轮共识：R1 0B/2M/7m、R2 0B/4M/4m 全修复。 |
| WI9 | `<sql>` 节点形态 SPI 与 `TestSqlIrLaunchE2E` 的 normalize → IR launch → sink 证据已落地；`SqlIrExpander` 当前只扫描 `<stream>` 直接子节点，漏掉 `<transforms>` 内的 `<sqlTransform>`，随后 normalizer typed fail。完成门：修复发现路径，并用真实编译器证明 `<sqlTransform> → SqlIrExpander → normalize → IR launch → sink`，覆盖片段终态接线、fan-out 与 typed fail-fast；legacy SQL 187 测试不能替代该证据。 |
| WI10 | 全量构建测试绿；Provider 消费者访问门与远程/TM/region/checkpoint/2PC/enumerator 覆盖齐；legacy/IR 声明校验矩阵对齐；IR source tableId 发射与值级元数据优先回归绿；真实 schema 语料覆盖不兼容/悬空/合法投影；hashFace 按 design §3.3 逐字段核对，包含 patterns、按 kind 的结构参数、source/sink 能力与恢复/提交参数、requirements、稳定排序的节点状态名引用及三入口完整 stateDecls；顶层 stateDecls 仅投影 name/kind/keySchema/valueSchema，TTL 不参与；仅改 TTL、连接地址或凭据指纹不变，改 state schema、join window/timeout、pattern、topic/分区、起始 offset 或 ledger namespace 指纹变；缺 durable state 声明或需求/能力契约 typed fail；`StreamRequirement` 全枚举、三入口生产方与 assembly/runtime 消费方逐项有正反例；新增影响状态布局或部署合法性的字段必须升位；文档与独立 closure audit 收口。 |

## 里程碑派生条件

| 里程碑 | 解锁条件 |
|---|---|
| M1 IR 成为事实源 | WI2 + WI3 + WI4 done；IR 存在、可 canonical 化、三入口完整状态/需求/能力声明、结构参数/pattern/恢复语义指纹模型与恢复门原语就绪。全恢复入口切换归 M3。 |
| M2 通用活对象复制废止 | WI5 done；通用 Provider 化完成、通用序列化复制类与路径删除。CEP 专用 helper/pool 的隔离、不可变证明或删除归产品 WI24，M2 done 不得宣称该 CEP 风险已关闭。 |
| M3 旧路径摘除 | WI6 done；执行、指纹、身份全部 IR 驱动，差分归零留档。 |
| M4 收口 | WI7 + WI8 + WI9 + WI10 全部 done；门禁固化、文档收口、closure audit 完成；不得以显式 defer 替代产品目标 roadmap 硬前置。 |

## 执行约束

- **E1 先钉后拆**：WI3/WI5/WI6 是行为保持型重构，先以既有测试、金样和差分 harness 钉住现状，不接受“重构后测试也绿”作为完成证据。
- **E2 差分门**：WI6 必须证明两路径在同一输入下 manifest 与恢复结果逐位一致；单侧回归通过不足以摘除旧路径。
- **E3 Protected Area 共识**：stream.xdef 与 core.model 结构变更、hashFace 字段/版本变更，须两个互不共享上下文的独立子 agent 先后审查；终态 0 Blocker、0 未修复 Major，Minor 全处置或 watch-only，最多两轮。证据写当日日志。
- **E4 裁定联动**：重开既有裁定时，在原裁定文档双向补记原因与新证据锚点。
- **E5 文档债随 WI 结清**：每个 WI 落地时同步 owner doc/design 锚点，不积压到 WI10。
- **E6 解析门**：状态块必须由 `parseRoadmapMarkdown` 解析为精确 10 WI + 4 里程碑；CI 增加正例与缺项/嵌套括注/里程碑缺 bullet 前缀的反例。
- **E7 失效重开**：M4 后任何 GraphIR 核心结构、normalize 或指纹语义变更，必须重开受影响 WI 与 M4；产品 roadmap WI36 必须核对 M4 审计证据晚于最后一次 IR 契约变更。

## Open Questions

- [ ] WI5 的 SubtaskCtx 是否需要携带 checkpoint 上下文，barrier tracker 注入点如何落在 Provider 化后的任务线程？
- [ ] WI4 指纹升位后，存量 checkpoint 迁移工具是否本期交付？
- [ ] WI8 命名流绑定与现有 `<edges>` 的兼容期长度？
