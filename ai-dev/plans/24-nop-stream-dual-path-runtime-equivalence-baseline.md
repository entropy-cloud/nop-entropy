# 24 nop-stream 双路径运行时等价性验证基线

> Plan Status: draft
> Last Reviewed: 2026-12-02
> Source: `ai-dev/audits/2026-12-02-0603-deep-audit-nop-stream-post2597/31-flow-dual-path-drift.md`（FDP 系列）+ `ai-dev/plans/2026-12-02-nop-stream-audit-post2597-remediation.md` 的 Deferred But Adjudicated 条目
> Related: `ai-dev/plans/2026-12-02-nop-stream-audit-post2597-remediation.md`（completed，本计划为其 Deferred 项的 successor）

## Purpose

为 nop-stream-flow 的双构建路径建立**运行时等价性 diff 测试基线**：同一 stream model 走路径 A（`StreamModelDslBuilder` → DataStream API）与路径 B（`SqlIrExpander` → Normalizer → GraphIR → `IrStreamLauncher`）应产出等价的执行结果。声明面（declaration consumption / typed reject）已在 2026-12-02 plan Phase 3 收敛并有行为钉；本计划补齐**运行时结果面**——当前只有 `TestFdpPhase3IrMinimalJobE2E`（单作业冒烟）与零散等价性测试（TestDualPathIREquivalence/TestIrPathJoinEquivalence/TestIrPathCepEquivalence），没有覆盖算子全集的系统性 diff 基线。IR 路径当前无生产流量，风险被掩盖；本基线是未来路径切换的前置门。

## Current Baseline

- 声明面已收敛：FDP-1~10/14 在 2026-12-02 plan Phase 3 落地（consumed / typed-reject 三态核对表见该 plan Phase 3）。
- 既有等价性测试：`TestDualPathIREquivalence`、`TestIrPathJoinEquivalence`、`TestIrPathCepEquivalence`（flow 模块）——覆盖面未与算子全集对齐过，无清单化口径。
- IR 路径无生产调用方（Phase 0 复核实证）；`StreamConfValidator` 只跑路径 A。
- 审计盲区自评明确声明：本轮未做「同一 model 双路径执行结果 diff」。

## Goals

- 建立算子全集清单（source/map/filter/flatMap/keyBy/window/aggregate/join/union/sink/cep 等路径 A、B 共同支持的算子），每算子一个双路径等价性测试：同一 model、同一输入序列、断言两路径 sink 输出逐记录一致（含顺序与 fire 时机语义等价口径——声明内允许的差异须显式记录在等价口径表中）。
- 建立「等价口径表」owner 文档：哪些面要求逐记录一致、哪些面允许已声明的路径差异（如 GraphIR 拓扑归一化带来的 chain 形态差异——只要求结果等价不要求 DAG 同构）。
- CI 可跑：全部测试纳入 flow 模块常规 test 面（不依赖容器/多 JVM）。

## Non-Goals

- 声明面校验对齐（已完成，见 Phase 3 核对表）。
- 路径切换本身（IR 路径转生产面）——另行立项。
- 性能等价性（吞吐/延迟对比）——只做结果等价。

## Scope

### In Scope

- 算子全集清单文档（含每算子的双路径测试覆盖映射）。
- 每算子双路径等价性测试（同一 fixture、双执行、输出 diff 断言）。
- 等价口径表（`ai-dev/design/nop-stream/` 下 owner 文档，声明哪些差异是允许的路径差异）。
- 缺口处理：diff 发现不一致时逐条立案修复或显式声明为允许差异（进口径表）。

### Out Of Scope

- 多 JVM/分布式形态的等价性（本计划只做进程内）。
- connector 真实外部系统（用内存 SourceFunction/SinkFunction）。

## Execution Plan

### Phase 1 - 算子清单与等价口径（Decision + 文档）

Status: planned
Targets: `ai-dev/design/nop-stream/dual-path-equivalence-contract.md`（新增 owner）

- Item Types: `Decision | Proof`

- [ ] 枚举双路径共同支持算子全集（从 DslBuilder 分支集与 FlowKindResolvers/resolver 集合交叉导出），产出清单
- [ ] 裁定等价口径：逐记录一致 vs 集合一致 vs 已声明允许差异（chain 形态、watermark 传播形态等），写入口径表 owner 文档

Exit Criteria:

- [ ] 清单与口径表落档，owner 路径登记 `ai-dev/design/nop-stream/README.md`（如无则建）
- [ ] 每个算子标注现有测试覆盖（既有 3 个等价性测试的映射）

### Phase 2 - 等价性测试基线（Feature）

Status: planned
Targets: `nop-stream/nop-stream-flow/src/test/java/io/nop/stream/flow/`（等价性测试族）

- Item Types: `Feature`

- [ ] 搭建双路径执行 harness：同一 XNode model → 路径 A build+execute、路径 B normalize+launch+execute，同一内存 source/sink，输出收集器可 diff
- [ ] 按清单逐算子补齐等价性测试（既有测试可并入/扩展）
- [ ] 每个不一致 diff 逐条立案：修复（归各算子 owner 面）或声明允许差异进口径表

Exit Criteria:

- [ ] 清单全覆盖：每算子有测试名与断言口径（新功能必有测试规则）
- [ ] 全部测试在 flow 模块常规 test 面跑绿（`nop-ib test`，不依赖容器）
- [ ] **端到端验证**：至少一个组合算子作业（source→keyBy→window→join→sink）双路径输出逐记录一致
- [ ] 发现的不一致项全部落「修复工单」或「口径表允许差异」，无静默搁置
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [ ] 算子清单 100% 覆盖且有测试映射
- [ ] 等价口径表为 owner 文档且被测试引用
- [ ] 全部测试绿 + 无未决 diff 立案
- [ ] 独立子 agent closure-audit 完成并记录证据
- [ ] `nop-stream-flow` 经 nop-ib `check` 全绿
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

（无——本计划即 Deferred 项的 successor，不再向下延期）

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
