# 2703 WI7 nop-constraint proof adapter SPI、witness 与参考求解

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI7 + M2 Exit Criteria）、`ai-dev/design/nop-constraint/05-proof-and-traceability.md`（§一/§二/§四/§五/§六/§八）
> Related: `ai-dev/plans/2701-wi6-nop-constraint-obligation-registry.md`（completed）、`ai-dev/plans/2702-wi8-nop-constraint-traceability.md`（completed）

## Purpose

落地 roadmap WI7：`ConstraintProofAdapter` SPI（`canSolve` 按 obligation AST 与 assumptions）、最终 `CheckVerdict`、pointwise `RuleResult`、`Witness`/`ProofResult`、参考/test adapter；证明目标 `∀p,x` 语义（PROVED 需 completeness；有界搜索只能 VIOLATED/UNPROVABLE）；witness 由参考 evaluator 重放验证；common witness 在完整 assignment 上比较。完成后 M2 达成。

## Current Baseline

- WI6/WI8（completed）：`ConstraintObligation` IR + total lowerer + `ObligationCombinator`（四值组合 + WitnessProvider seam）；`Origin`/`ProofResult`/`BranchStatus`/`CheckVerdict`/`Witness`（marker interface）/`TraceIndex` 已就位——本计划填充 Witness 具体类型与 adapter。
- engine（WI3）是参考 evaluator：`ConstraintEngine.validate` 在具体值上产生 `RuleResult`/诊断——witness 重放的"参考 evaluator"复用它。
- UNPROVABLE 原因枚举已含 WITNESS_REPLAY_FAILED/COMMON_WITNESS_UNAVAILABLE/BOUND_EXCEEDED/TIMEOUT 等（WI6）。
- ` WitnessProvider` seam（WI6）默认 NONE → COMMON_WITNESS_UNAVAILABLE——本计划实现真实 provider。

## Goals

- `ConstraintProofAdapter` SPI：`canSolve(obligation, assumptions)` 按 AST/assumptions 判定；不读 XML、不维护第二张 kind→guard 表。
- 参考 adapter：对 v1 支持子集（§八）求解 obligation，产出 `ProofResult`（PROVED 带 completeness、VIOLATED 带 witness、UNPROVABLE 带原因）。
- witness 重放：`VIOLATED` 的 witness 必须经参考 evaluator 重放验证；失败 → `UNPROVABLE(WITNESS_REPLAY_FAILED)`。
- common witness：`AnyOf`/`ExactlyOne` composite violation 的 witness 在同一完整 assignment（含 params、量词变量）上成立。

## Non-Goals

- 不实现通用 SMT/约束求解；有界搜索（采样/枚举参数域）不承诺 PROVED（§八）。
- 递归 fragment 不动点、跨对象 lookup、远程事实、动态 schema 完备证明、自定义 comparator 的 proof 均在 v1 边界外。
- 不做 obligationId 分配（WI8 已交付）。

## Scope

### In Scope

- `ConstraintProofAdapter` SPI 接口：`canSolve(obligation, assumptions)`、`solve(obligation, assumptions, bounds)` → `ProofResult`；能力登记（支持的 constructor 集）只回答"能否解"，不改语义。
- `Witness` 具体类型（groundValue、assignment Map 含 params/量词变量、obligationId、dataPath、source、branchStatuses、causes）+ `BranchStatus` 完整构造（WI8 已有 record 骨架）。
- 参考 adapter（test/reference 实现，core 内）：对 `And`（顶层 conjunction 可拆分）逐项求解；原子 obligation（Present/NotNull/Eq/ArithEq/Size/Unique/Sorted/Distinct/In/TypeOf 等）在具体 ground value 上按 schema/值语义求值；复合（AnyOf/ExactlyOne/Not/When/Cases/ForEach/Quantifier）整体求解或 `UNPROVABLE(UNSUPPORTED_CONSTRUCT)`——`When`/`ForEach` 等 missing 语义按 WI6 组合表；量词域为有限 Seq 时可逐点枚举（有界：bounds 限制枚举规模，超界 → `BOUND_EXCEEDED`）。
- witness 重放：以 witness.assignment 代入参考 evaluator（engine）重放对应 rule，断言 VIOLATED 复现；失败 → `UNPROVABLE(WITNESS_REPLAY_FAILED)`。
- common witness：`AnyOf`/`ExactlyOne` composite violation 求解时在同一 assignment 上构造 witness，经 WI6 `WitnessProvider` seam 注入；独立 branch witness 不得拼接。
- `PROVED` completeness：对有限枚举域全部点 SATISFIED/NOT_APPLICABLE 才 PROVED；枚举不完备 → `UNPROVABLE`。
- 测试：canSolve 按 AST 判定（不支持 constructor → canSolve=false → UNSUPPORTED_CONSTRUCT）；顶层 And 拆分多 engine 模拟；原子 obligation 求解正/负例；witness 重放成功/篡改失败两路；common witness 同 assignment 断言；composite violation 经 seam 得真实 witness（替换 NONE）；PROVED completeness 边界（完备枚举→PROVED，不完备→UNPROVABLE）；有界搜索只产 VIOLATED/UNPROVABLE。

### Out Of Scope

- 通用求解器/采样搜索引擎（外部 engine 按 SPI 另行实现）；WI9 projection proof 面；文档收口（WI12）。

## Execution Plan

### Phase 1 - Witness 具体化 + SPI + 参考原子求解

Status: completed
Targets: proof 包（Witness 类型、adapter SPI、参考 adapter 原子面）

- Item Types: `Feature`

- [x] `Witness` 具体类型（groundValue/assignment/obligationId/dataPath/source/branchStatuses/causes）
- [x] `ConstraintProofAdapter` SPI + 能力登记
- [x] 参考 adapter：原子 obligation 求解（ground value + schema 语义）+ `And` 顶层拆分
- [x] 原子求解正/负例测试 + canSolve 判定测试
- [x] `ProofResult.assumptions/bounds/engine/engineVersion` 填充（参考 adapter 每次求解记录；assumption 范围限制入 assumptions）+ 对应测试断言

Exit Criteria:

- [x] 原子 obligation（Present/NotNull/Eq/ArithEq/Size/Unique/Sorted/Distinct/In/TypeOf）在具体值上求解正负例通过（PROVED/VIOLATED(witness) 断言）
- [x] canSolve 对不支持 constructor 返回 false；adapter solve 返回 `UNPROVABLE(UNSUPPORTED_CONSTRUCT)`
- [x] `And` 顶层拆分：不同子 obligation 可由不同 adapter 实例求解的模拟测试
- [x] 编译与测试经 nop-ib check 通过
- [x] No owner-doc update required（契约见设计 05 §五）
- [x] 当日 daily log 更新

### Phase 2 - composite 求解、common witness、重放与 PROVED completeness

Status: completed
Targets: 参考 adapter composite 面、WitnessProvider 真实实现、重放

- Item Types: `Feature`

- [x] composite 整体求解（AnyOf/ExactlyOne/Not/When/Cases 按 WI6 组合语义；不支持则 UNSUPPORTED_CONSTRUCT）
- [x] 有限域量词/ForEach 逐点枚举（bounds 规模限制 → BOUND_EXCEEDED）
- [x] common witness 构造（同一完整 assignment）+ `WitnessProvider` 真实实现注入 WI6 seam。**seam 上下文说明**：WI6 的 `PointwiseResult.Violated(witness)` 载荷不含 groundValue/assignment 上下文——参考 adapter 在自身求值闭包中捕获当前评估点（ground value + 当前 assignment），provider 从闭包取上下文构造完整 common witness（含 params + 量词变量）；ExactlyOne 多满足情形的 witness 携带 ≥2 SATISFIED BranchStatus。若闭包捕获被证不可行，预授权对 WI6 seam 签名做最小扩展（记录 deviation）
- [x] witness 重放：`ConstraintEngine.validate(witness.groundValue, model, context 携带 witness 参数赋值)`——params 经 context 注入，量词/ForEach 元素变量由 engine 自行派生（二者分离注明）；断言存在匹配 witness.obligationId 的 VIOLATED 诊断，且重放覆盖 witness.causes 全部条目（设计 §六"重放所有 causes"）；失败 → WITNESS_REPLAY_FAILED
- [x] PROVED completeness（完备枚举/不完备边界）测试 + 全量红绿矩阵。**params 域语义钉死**：live `ConstraintModel.params` 是具体值 Map（无类型/边界声明，已核实）——参考 adapter 对 ∀p 维度只有两种合法路径：(i) assumptions 显式把参数限制到有限可枚举集合（枚举全部参数×值点后全 SATISFIED/NA 才 PROVED）；(ii) 否则 ∀p 维度不可判定 → `UNPROVABLE(MISSING_PARAM)`（不得以单一提供参数值冒充 ∀p 证明）。x 维度 domain 缺失 → `UNPROVABLE(MISSING_DOMAIN)`。assumptions 的参数范围限制必须写入 `ProofResult.assumptions`；bounds（枚举规模上限）写入 `ProofResult.bounds`。completeness 测试显式覆盖 params 维度

Exit Criteria:

- [x] composite violation 得到 common witness（assignment 含 params/量词变量，同一 assignment 断言）；独立 branch witness 拼接被拒（→ COMMON_WITNESS_UNAVAILABLE）测试
- [x] witness 重放双路测试：合法 witness 重放 VIOLATED 复现（含多 cause 全部重放断言）；篡改 assignment 重放失败 → `UNPROVABLE(WITNESS_REPLAY_FAILED)`；assumptions/bounds/engine/engineVersion 记录断言
- [x] PROVED 仅在完备枚举域出现（completeness=true 断言）；不完备域 → UNPROVABLE；有界搜索路径只产 VIOLATED/UNPROVABLE 断言
- [x] WI6 组合表/lowering 既有测试不回归
- [x] 编译与测试经 nop-ib check 通过；`scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] No owner-doc update required
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1/2 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] M2 Exit Criteria 全部达成并在 roadmap 宣告 M2
- [x] **接线验证**：adapter 消费 WI6 lowerer 产出的 obligations + WI8 的 obligationId/Origin（integration：compile→lower→solve→ProofResult 全链路）
- [x] **无静默跳过**：不支持形状显式 UNSUPPORTED_CONSTRUCT；重放失败显式 WITNESS_REPLAY_FAILED
- [x] **Anti-Hollow Check**：audit 验证求解真实发生（witness 篡改→失败矩阵）
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] roadmap WI7 状态更新（勾选需独立 closure audit）
- [x] `ai-dev/logs/` 收口条目已写入
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2703-wi7-nop-constraint-proof-adapter.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（不与其它计划产物混入）

## Closure

Status Note: WI7 全部交付物落地并经独立 closure audit PASS（auditor 自跑 job-my7dlqa8-98 fresh：413/0/0；∀p 完备性语义、common witness 单一 assignment、重放双路、UNSUPPORTED_CONSTRUCT、ProofResult 记录逐项实证）。M2 全部 Exit Criteria 达成，roadmap 已宣告 M2。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-7`（fresh session，未参与起草/执行）
- Evidence:
  - ∀p 语义：完备枚举全点 SATISFIED/NA 才 PROVED；单参数值→MISSING_PARAM（TestProofCompleteness:43）；无 x-domain→MISSING_DOMAIN(:55)；超界→BOUND_EXCEEDED(:63)；有界部分枚举永不 PROVED(:78)
  - common witness：跨 branch 单一完整 assignment（params+元素变量键断言）；ExactlyOne ≥2 SATISFIED(:66)；provider NONE→COMMON_WITNESS_UNAVAILABLE；WI6 seam 签名未改（git status 仅 ProofResult+其测试被改）
  - 重放：合法 witness 复现 VIOLATED 匹配 obligationId；篡改 assignment→WITNESS_REPLAY_FAILED；多 cause 全重放
  - UNSUPPORTED_CONSTRUCT 经 canSolve=false（6/6）；And 跨 adapter 实例拆分
  - ProofResult assumptions/bounds/engine/engineVersion 每次 solve 填充（三种 verdict 均断言）
  - Integration：compile→lower→ProofTracer(TraceIndex/Origin)→solve→replay 全链路，obligationId "ob-root" + RULE origin
  - 审计 Minor 1 项（watch-only）：MISSING_PARAM 语义读法（"未解析"涵盖未枚举 ∀p 维度）已在 plan+log 记录
  - Deferred 分类：无 in-scope live defect 降级
Follow-up:

- MISSING_PARAM 语义读法 watch-only（已在 log 记录）
- 无 remaining plan-owned work
## Non-Blocking Follow-ups

- 参考 adapter 求解覆盖扩大：optimization candidate；不支持面始终显式 UNSUPPORTED_CONSTRUCT。
- MISSING_PARAM 语义读法：watch-only（log 已记录）。

