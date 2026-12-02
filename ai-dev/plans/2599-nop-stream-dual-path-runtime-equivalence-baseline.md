# 2599 nop-stream 双路径运行时等价性验证基线

> Plan Status: active
> Last Reviewed: 2026-12-02
> Source: `ai-dev/audits/2026-12-02-0603-deep-audit-nop-stream-post2597/31-flow-dual-path-drift.md`（FDP 系列）+ `ai-dev/plans/2026-12-02-nop-stream-audit-post2597-remediation.md` 的 Deferred But Adjudicated 条目
> Related: `ai-dev/plans/2026-12-02-nop-stream-audit-post2597-remediation.md`（completed，本计划为其 Deferred 项的 successor）
> Draft Review: 2026-12-02 独立子 agent 对抗审查（4 Blocker + 4 Major 已全部修复后置 active）

## Purpose

为 nop-stream-flow 的双构建路径建立**运行时等价性 diff 测试基线**：同一 stream model 走路径 A（`StreamModelDslBuilder`/`AdvancedTransforms` → DataStream API）与路径 B（`SqlIrExpander` → `StreamModelNormalizer` → GraphIR → `IrStreamLauncher`）应产出等价的执行结果。声明面（declaration consumption / typed reject）已在 2026-12-02 plan Phase 3/5 收敛（FDP-1~14 收敛、FDP-15 驳回）；本计划补齐**运行时结果面**。

## Current Baseline

- 声明面已收敛：FDP-1~10/14 在前序 plan Phase 3 落地（consumed / typed-reject 三态核对表）；FDP-11/12/13 在其 Phase 5 收敛；FDP-15 经 Phase 0 复核驳回。
- **既有 3 个「等价性」测试的真实覆盖（draft review 实读源码修正）**：`TestDualPathIREquivalence` 仅比对 normalize 输出 IR 的 canonical JSON（未执行作业）；`TestIrPathJoinEquivalence`、`TestIrPathCepEquivalence` 均为手工 DataStream vs 手工 GraphIRBuilder+TaskExecutor（未走 DslBuilder/IrStreamLauncher 完整 DSL 面）。**对「同一 XNode 走双完整路径运行时 diff」的真实覆盖为 0**。
- IR 路径无生产调用方；`StreamConfValidator` 只跑路径 A。
- **既有基线红**：`nop-stream-flow` 存在 `TestStreamLintCommand#usageDocumentsLint`（2597 MAINT-CLI 遗留，归 plan 2597 收口，非本计划引入）。本计划门禁按「无新增失败（相对该基线）」口径执行，不要求消除该红。
- 双路径已知的 4 处实时断层（draft review 实读 live code 识别，进入 Phase 2 后第一批撞上，处置边界见 Phase 2）：
  1. `StreamJobBuilder` `case "reduce"` 忽略 `node.getWindow()`（`<window>→<reduce>` 在 IR 路径退化为无窗 reduce）；
  2. `IrStreamLauncher.compile` 未绑定 `XplSourceFunction`/`XplSinkFunction`（xpl 形态 source/sink 走 IR 面 fail）；
  3. `StreamJobBuilder` `case "process"` 不支持 `KeyedProcessFunction`（keyed process DSL 面 vs IR 面能力差）；
  4. `IrStreamLauncher.launch` 在 `compile()` 之后才调 `applyModelEnvironment`（根级 `parallelism` 无法回写已固化节点）。
- 构建/测试验证走 nop-ib 服务（AGENTS.md Commands 规则）。

## Goals

- 建立双路径**共同支持算子全集清单**：路径 A 导出面 = `StreamModelDslBuilder.buildTransform`（source/map/filter/flatMap/keyBy/sink）+ `AdvancedTransforms.build`（window/aggregate/join/reduce/process/union/custom/cep/sideOutput/timestampsAndWatermarks）+ SQL 展开（`expandSqlModel`/`expandSqlTransforms`：sql/sqlTransform）；路径 B 导出面 = `StreamModelNormalizer`（buildOperators/collapseVirtualWindow）+ `StreamJobBuilder.resolveProvider`/`sourceProvider`/`sinkProvider` + `FlowKindResolvers`（sideOutput/joinSideTag/join/cep）。清单从两面交叉导出。
- 每算子一个双路径运行时等价性测试：同一 XNode model，两路径各自独立 env 执行，sink 输出按口径断言一致。
- 建立「等价口径表」契约 owner 文档（`ai-dev/design/nop-stream/dual-path-equivalence-design.md`）：结果等价定义、允许的已声明路径差异及架构理由；链接 `graph-ir-and-builder-design.md` §3.2（归一化规则与不变量），不复制其表格。
- 缺口处置硬边界（见 Phase 2）：4 处已知断层 + 新发现 diff 的本计划内修复 vs 显式划出。

## Non-Goals

- 声明面校验对齐（已完成）。
- 路径切换本身（IR 路径转生产面）。
- 性能等价性（吞吐/延迟）——只做结果等价。
- 多 JVM/分布式形态、真实外部 connector——进程内内存 SourceFunction/SinkFunction。

## Scope

### In Scope

- 算子全集清单（含现有测试覆盖映射——映射留本 plan 与测试清单，**不写入 design**）。
- 双路径执行 harness + 逐算子等价性测试。
- 等价口径表契约文档（design，纯契约）。
- 4 处已知断层的修复或 typed-reject 收敛（Phase 2 内，Fix）；新发现 diff 同口径处置。

### Out Of Scope

- 见 Non-Goals。

## Execution Plan

### Phase 1 - 算子清单与等价口径（Decision + 文档）

Status: completed
Targets: `ai-dev/design/nop-stream/dual-path-equivalence-design.md`（新增契约 owner；`ai-dev/design/nop-stream/README.md` 已存在，在其中登记链接）

- Item Types: `Decision | Proof`

- [x] 从两面交叉导出算子全集清单（映射表见下方「算子清单与覆盖映射」节）
- [x] Decision：等价口径——单输入串行算子逐记录有序一致（outputA.equals(outputB)）；union/join/parallelism>1 多输入合流 multiset 一致；允许差异 = 算子链形态/GraphIR 拓扑归一化/内部包装与节点 ID 派生（链接 §3.2），未声明语义退化一律缺陷
- [x] 契约文档落档：`ai-dev/design/nop-stream/dual-path-equivalence-design.md` + README 登记；触碰文件 0 断链

Exit Criteria:

- [x] 清单与口径表落档，`ai-dev/design/nop-stream/README.md` 登记链接
- [x] 每个算子标注现有测试覆盖与计划测试名——结论：既有测试对「同一 XNode 双完整路径运行 diff」覆盖为 0（18 算子全空白，无 A-only 算子；joinSideTag 为 B-only 内部合成随 join 覆盖）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 对本 Phase 触碰文件 0 断链
- [x] `ai-dev/logs/` 对应日期条目已更新

#### 算子清单与覆盖映射（Phase 1 产出，coordinator 代录）

共同算子 18 个（全部 0 双路径运行覆盖）：source/sink（断层#2 xpl 形态）、map/filter/flatMap/keyBy/window+aggregate（断层#1 window→reduce）/reduce/process（断层#3 keyed process）/union/custom/join/cep/sideOutput/timestampsAndWatermarks/sql/sqlTransform——计划测试名 `test{Op}DualPathEquivalence`（window/reduce 拆 testWindowAggregate/testWindowReduce/testReduce）；joinSideTag 为 B-only 内部合成随 join 覆盖；无 A-only 算子。物化点预检：launch 5 参重载（IrStreamLauncher.java:260）与 createTestEnvironment()（StreamExecutionEnvironment.java:204）均 public 可测试调用；路径 B 三 provider + flowResolvers(4) + SqlIrExpander.expand（由 launcher.compile 自动调）确认。

### Phase 2 - harness 与逐算子等价性测试（含已知断层收口）

Status: completed
Targets: `nop-stream/nop-stream-flow/src/test/java/io/nop/stream/flow/`（等价性测试族）、已知断层的修复面（StreamJobBuilder / IrStreamLauncher）

- Item Types: `Fix | Feature`

- [x] **Harness 契约（先落地）**：双路径各建独立 `StreamExecutionEnvironment.createTestEnvironment()`（env single-use，不可共用——共用抛 ERR_STREAM_INVALID_STATE）；路径 B 用 5 参 compiled-model `IrStreamLauncher.launch` 重载（否则 xpl/sideInputs/checkpoint 面失败）；bean 解析两路径各自适配（路径 A BeanFunctionResolver / 路径 B AssemblyContext.FunctionResolver），内存 source/sink **按路径独立构造实例**（防游标耗尽与输出互污）；watermark 确定性：fixture 统一 `watermarkInterval="0"` 或源内显式 `emitWatermark`（禁默认 200ms 墙钟漂移）；断言口径按 Phase 1 Decision（单输入有序一致 / union·join multiset）
- [x] **4 处已知断层收口（Fix，本计划内）**：①reduce+window IR 面退化——补 window 消费或 typed reject；②IR 面 xpl source/sink 绑定缺失——补绑定或 typed reject；③keyed process 能力差——typed reject 或补齐（按改动面最小裁定，裁定写执行记录）；④applyModelEnvironment 时序——最小修复使根级 parallelism 生效，或 typed reject 早失败。每项配 focused 测试 + 变异探针（回退必红→恢复必绿→grep 断言）。**本计划内修复**，不降级 follow-up（Minimum Rule #15/16：confirmed live defect 不得 deferred）
- [x] 逐算子等价性测试（Feature）：按 Phase 1 清单补齐；既有 3 个测试可并入/扩展但须升级为「同一 XNode 双完整路径」口径
- [x] 新发现 diff 逐条处置：修复（同上 Fix 口径）或经裁定声明为口径表允许差异（写入口径表）；无第三种状态

Exit Criteria:

- [x] 清单全覆盖：18 算子 18 测（TestDualPathRuntimeEquivalence，job-409 18/0）+ 断层钉 11 测（TestDualPathKnownGapsClosure）+ harness 自测 3 测（job-371）
- [x] 全部测试在 flow 模块常规 test 面跑绿：core 2066/0（job-410）、flow 442/1 仅既有基线（job-411）、sql 202/0（job-412）——相对基线 0 新增失败
- [x] **端到端验证**：TestDualPathRuntimeE2E 3 场景（job-408 3/0）——单链 timestamps→keyBy→window→aggregate（ordered 一致）、双 source→window join→sink（multiset 一致，跨窗不误配）、sideOutput 多分支（主路 union multiset + 侧路 keyed process ordered）
- [x] 4 断层 + 3 新发现 diff（ApiIrGraph.setNodeParallelism 漏 source / launcher SQL XNode 未重解析且原地改参 / windowOperatorProvider 忽略 accumulationMode+maxDelay）全部本计划内 Fix，0 静默搁置、0 新增允许差异；裁定与探针记录见 phase0-adjudication.md「Plan 2599 Phase 2 执行记录」
- [x] 每条 Fix 有 focused 测试 + 变异探针记录（断层①job-384红/386绿、②388/389、③392/395、④397/399、新发现①373·379红/382绿、②407红/409绿、③404红/406绿，精准命中失败，PROBE 残留=0）
- [x] No owner-doc update required：全部 diff 均已修复，`dual-path-equivalence-design.md` 无需新增允许差异（契约维持 Phase 1 落档版本）
- [x] `ai-dev/logs/` 对应日期条目已更新（executor 已写入 12-02.md）

## Closure Gates

- [ ] 算子清单 100% 覆盖且有测试映射（映射在本 plan，design 只留契约）
- [ ] 等价口径表契约 owner 文档落档并被测试引用
- [ ] 全部测试绿（相对既有基线 0 新增失败）+ 无未决 diff（全部修复或进口径表）
- [ ] 独立子 agent closure-audit 完成并记录证据（fresh session）
- [ ] **Anti-Hollow Check**：closure audit 验证 harness 双路径运行时真实执行（非 IR JSON 形态比对）、无空方法体/静默跳过
- [ ] `nop-stream-flow` 及断层修复所涉模块经 nop-ib `check` 全绿（相对基线）
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-stream --severity high` 退出码 0

## Deferred But Adjudicated

（无——本计划即 Deferred 项的 successor，不再向下延期；Phase 2 内不新增 deferred 出口）

## Non-Blocking Follow-ups

- 分布式形态（multi-JVM）等价性——如 IR 路径进入生产前再评估
- 性能对比基线——独立工单

## Closure

Status Note: <<完成时填写>>
Completed: <<YYYY-MM-DD>>

Closure Audit Evidence:

- Reviewer / Agent: <<独立子 agent>>
- Evidence: <<逐条 Exit Criterion / Closure Gate 验证结果>>

Follow-up:

- <<只记录 non-blocking follow-up>>
