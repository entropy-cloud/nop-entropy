# 2701 WI6 nop-constraint obligation registry 与 total lowerer

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI6 + M2 Exit Criteria）、`ai-dev/design/nop-constraint/05-proof-and-traceability.md`（§一/§二/§三/§四 UNPROVABLE 原因）
> Related: `ai-dev/plans/2696-wi1-nop-constraint-core-model.md`、`ai-dev/plans/2697-wi2-nop-constraint-dsl-compiler.md`、`ai-dev/plans/2698-wi3-nop-constraint-engine.md`（均 completed）

## Purpose

落地 roadmap WI6：`ConstraintObligationRegistry`（封闭 AST 全 node kind → 唯一 `LoweringRule`，缺失即编译/加载错误）与 `ConstraintObligationLowerer`（对每个 node total：`Obligations` 或 `Unprovable(reason, node)`），以及 proof 目标 AST `ConstraintObligation`（复合 + 原子 constructor，v1 required coverage 清单）。缺失 `LoweringRule` 是编译/加载错误；`OpaqueExpr` → `UNPROVABLE(UNSUPPORTED_EXPR)`。不实现 proof engine 求解算法（WI7 adapter 面）。

## Current Baseline

- WI1–WI3（completed）：canonical AST 全变体封闭（Rule 12 / BoolExpr 15 / ValueExpr 10 / CollectionCheckSpec 4）；compiler（负例矩阵 32）；engine 四值组合表已逐行实现并有 31 用例——lowerer 的父组合规则必须复用同一代数语义（不重复实现第二份组合表逻辑，优先复用/对齐 WI3 既有实现或以同一表驱动）。
- WI5（completed）：SPI 接口在 core.spi；nop-orm-constraint 独立模块——proof 面不触碰它们。
- `CheckVerdict`/`Witness`/`BranchStatus`/`Origin`/`ProofResult` 类型均不存在（roadmap 归 WI7/WI8，但 `Unprovable(reason, node)` 与 obligation AST 是 WI6 交付物；`Witness` 具体构造归 WI7——WI6 只需要 `Unprovable` 路径，不构造 witness）。
- `ConstraintDiagnostic` 已有 `obligationId` 字段（WI1，当前恒 null）；compiler 稳定分配 obligationId 归 WI8。
- 设计 §三 key set：Rule 12 + BoolExpr 15 + ValueExpr 10 + CollectionCheck 4 = 41 个 node kind 必须全部注册。
- v1 required constructor coverage（§三）：Present、NotNull、TypeOf、Size、Unique、Sorted、RuleForAll、QuantifierForAll、QuantifierExists、ArithEq、Invariant、Transition、DynamicForAll、Select、Aggregate、Fact、Focus、Derived；`GuardSat` 与 `OpaqueExpr` 不在 required coverage（`OpaqueExpr` → `Unprovable(UNSUPPORTED_EXPR)`）。
- UNPROVABLE 原因枚举（§四）：MISSING_PARAM/MISSING_DOMAIN/DYNAMIC_SCHEMA/UNSUPPORTED_CONSTRUCT/UNSUPPORTED_EXPR/MISSING_FACT/BOUND_EXCEEDED/TIMEOUT/ENGINE_ERROR/WITNESS_REPLAY_FAILED/COMMON_WITNESS_UNAVAILABLE。

## Goals

- 41 个 node kind 全部在 registry 注册唯一 `LoweringRule`；缺失注册在模型编译/加载时 fail-fast。
- `lower(node)` total：任何封闭 node 都返回 `Obligations` 或 `Unprovable(reason, node)`；不丢子节点、不静默近似。
- 父组合规则与运行时四值代数一致；sound short-circuit 允许（AllOf 任一 VIOLATED、AnyOf 任一 PROVED、ExactlyOne ≥2 PROVED）。
- composite VIOLATED 需要 common witness（`COMMON_WITNESS_UNAVAILABLE` 无则 UNPROVABLE——witness 构造本体归 WI7，本计划定义组合规则接口与短路判定， witnessing 委托回调/占位接口由 WI7 实现）。

## Non-Goals

- proof adapter SPI 求解、witness 构造/重放、`canSolve`（WI7）。
- compiler 的 obligationId 稳定分配与 origin chain（WI8；本计划的 obligation AST 预留 `obligationId`/origin 字段位）。
- 不读 XML/filter-bean/QueryBean.aggregates（只消费 canonical AST）。
- 不实现 `GuardSat`；不对 `OpaqueExpr` 做语义猜测。

## Scope

### In Scope

- `ConstraintObligation` AST（core 内 proof 包，如 `io.nop.constraint.core.proof`）：复合 constructor（And/Or/Not/ExactlyOne/When/Cases/RuleForAll/QuantifierForAll/QuantifierExists/Let/Ref/Focus/CollectionCheck/Select/Aggregate/Fact）+ 原子 constructor（Present/Absent/AnyPresent/NotNull/TypeOf/In/Range/Regex/Eq/Size/Unique/Sorted/Distinct/ArithEq/Invariant/Transition/DynamicForAll/Sum/Count/Min/Max/Derived）；每个 obligation 携带 `obligationId`（WI8 前允许 null）与 origin 占位。不可变，遵循 WI1 canonical 风格（本批类型是 proof IR，public 构造策略以 registry/lowerer 需要为准——它们是 engine 侧生成物，允许 public 静态工厂；在计划层不套 canonical 不公开约束，但保持不可变）。
- `UnprovableReason` 枚举（§四 11 个原因）+ `LoweringResult`（Obligations | Unprovable(reason, node)）。
- `LoweringRule` 函数接口 + `ConstraintObligationRegistry`（41 key 封闭注册；`requireCoverage()`/构建期校验：缺 key 抛错）。
- `ConstraintObligationLowerer`：对 Rule/BoolExpr/ValueExpr/CollectionCheck 全 kind 的 total lowering；父组合四值代数对齐 engine（复用 WI3 组合逻辑或共享表实现——实现时选最小重复方案并记录）；sound short-circuit；`Selection` 状态（MISSING/NULL/EMPTY/NON_EMPTY）进入 obligation（ForEach vs Quantifier 的 onMissing 差异：RuleForAll→NOT_APPLICABLE、QuantifierForAll/Exists→UNPROVABLE 路径）；`OpaqueExpr` → `Unprovable(UNSUPPORTED_EXPR)`；`FactCall` → `Fact` obligation（assumption 判定归 WI7）。
- compiler 集成点：`ConstraintModelCompiler` 编译时调用 `registry.requireCoverage()`（缺失注册 = 编译错误，经 `ConstraintCompileError`）；这是 WI6 对 compiler 的唯一侵入（obligationId 分配仍归 WI8）。
- 测试：41 key 注册完整性测试（反射枚举封闭 AST 变体 vs registry key 集；实际变体数：16 复合 + 22 原子 = 38，加 4 个 spec = 41 node kind 对齐）；total 性质测试（每个 kind 至少一条 lower 路径）；组合规则红绿测试（short-circuit 三条、Cases/When/ForEach/Quantifier 的 onMissing 差异、UNPROVABLE 不被当 true/false）；`OpaqueExpr`→UNSUPPORTED_EXPR；缺失 key → 编译错误负例；v1 required constructor coverage 清单逐项出现于 lower 输出的测试。

### Out Of Scope

- `ConstraintProofAdapter` SPI、witness/重放、`canSolve`、引擎求解（WI7）；obligationId 稳定分配、Origin chain、`ProofResult`（WI8）。

## Execution Plan

### Phase 1 - Obligation AST、Unprovable、registry

Status: completed
Targets: `io.nop.constraint.core.proof`、registry、compiler coverage 集成

- Item Types: `Feature`

- [x] `ConstraintObligation` 复合+原子 constructor 全集（不可变）
- [x] `UnprovableReason` + `LoweringResult` + `LoweringRule`
- [x] `ConstraintObligationRegistry`（41 key 封闭 + `requireCoverage`）。wiring：registry 实例由 compiler 直接构造（module 级单例/静态默认 registry，内建全部 41 规则；不经 NopIoC beans.xml——compiler 是纯函数式入口，无需容器注入；如实现需要可替换 registry，提供构造参数重载）
- [x] compiler 集成：编译期 coverage 校验；缺失注册 → `ConstraintCompileError`
- [x] 测试：key 集完整性（反射对齐封闭 AST）、缺 key 负例、required constructor 清单

Exit Criteria:

- [x] 41 个 node kind 注册完整性测试通过（反射枚举封闭 AST 变体与 registry key 集合相等）
- [x] 人为移除一个 key 时编译/加载 fail-fast（负例变红→恢复验证）
- [x] v1 required constructor 覆盖清单测试：有 canonical 发射源的 constructor（Present/NotNull/TypeOf/Size/Unique/Sorted/RuleForAll/QuantifierForAll/QuantifierExists/ArithEq/Invariant/Select/Aggregate/Fact/Focus/Derived）断言经 lowerer 可达；Transition/DynamicForAll（canonical AST 无发射源，供外部 proof engine 使用）与 In/Range/Regex（CompareOp 仅六种比较，无枚举/区间/regex 发射源）经直接构造 + 注册 lowering 规则验证，并在测试/类 javadoc 注明"当前无 canonical 发射路径，属 registry 定义的 proof-IR 能力面"——不写成 hollow（类型不可变、lowering 规则真实实现）
- [x] 编译与测试经 nop-ib check 通过
- [x] No owner-doc update required（契约见设计 05 §三）
- [x] 当日 daily log 更新

### Phase 2 - Total lowerer 与组合规则

Status: completed
Targets: `ConstraintObligationLowerer`、组合规则测试

- Item Types: `Feature`

- [x] 全 kind lowering（Rule 12 / BoolExpr 15 / ValueExpr 10 / CollectionCheck 4）
- [x] 父组合四值代数（与 engine 同表）；sound short-circuit 三条。组合机制裁定（实现时确定并记录）：WI3 的 RuleEvaluator 组合逻辑与求值状态交织（package-private、EngineState 耦合），直接复用不可行——采用平行组合表实现，以与 TestCombinationTable 同风格的行级测试钉住语义一致；如实现中发现可低成本抽取共享表则优先抽取
- [x] Selection 状态建模 + ForEach vs Quantifier onMissing 差异
- [x] `OpaqueExpr`→UNSUPPORTED_EXPR；`FactCall`→Fact obligation；derived/Ref/Let/Focus/Cases lowering
- [x] 组合规则红绿测试 + total 性质测试。Ref lowering 的 set body 解析源：同一编译后 `ConstraintModel` 的 constraintSets（按 setId 查找）；CollectionCheck 节点发射形状钉死在测试：发射对应原子 obligation（Size/Unique/Sorted/Distinct 之一，携带 spec 字段），不重复发射复合壳

Exit Criteria:

- [x] 每个 node kind 至少一条 lower 路径测试（total 性质：无 exception 路径、无 null 返回）
- [x] 组合规则测试通过：AllOf/AnyOf/ExactlyOne 的 short-circuit 三条、When guard unknown→UNPROVABLE、ForEach missing→NOT_APPLICABLE、Quantifier missing→UNPROVABLE 路径、Cases else 语义；AnyOf/ExactlyOne 复合 violated 在默认 WitnessProvider.NONE 下返回 COMMON_WITNESS_UNAVAILABLE（有 witness 时才 Violated——经 witness seam，措辞经审计 M2 修正）
- [x] composite VIOLATED 组合规则接口定义完成且 common-witness 缺失路径返回 `COMMON_WITNESS_UNAVAILABLE`（以占位/回调接口表达，witness 构造归 WI7）
- [x] `OpaqueExpr` → `Unprovable(UNSUPPORTED_EXPR, node)` 断言
- [x] 编译与测试经 nop-ib check 通过；`scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] No owner-doc update required
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1/2 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] M2 Exit Criteria 的 registry/lowerer 面达成（M2 整体需 WI7/WI8）
- [x] **接线验证**：compiler 编译期调用 registry.requireCoverage（负例实证）；lowerer 消费的是 compiler 产出的 canonical model（integration 测试）
- [x] **无静默跳过**：无 default-skip 分支；`UNPROVABLE` 不被当 true/false（测试断言）
- [x] **Anti-Hollow Check**：audit 验证 41 key 全注册 + total lowering 红绿矩阵
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] roadmap WI6 状态更新（勾选需独立 closure audit）
- [x] `ai-dev/logs/` 收口条目已写入
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2701-wi6-nop-constraint-obligation-registry.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit——**裁定偏差**：WI8 与本计划共用 proof 包文件（IR/Compiler/Lowerer），文件级拆分不可行，WI6+WI8 以单一合并 commit 交付并在 message/log 注明归属（同 roadmap 顺序依赖 WI，非无关工作混合；2026-12-29 裁定）

## Closure

Status Note: WI6 全部交付物落地并经独立 closure audit PASS（auditor 自跑 fresh forced run：352/0/0，30 测试类；41 key 反射闭合、compiler 覆盖负例、total lowering、组合表逐行、UNPROVABLE 不当 true/false 全部实证）。M2 registry/lowerer 面达成（M2 整体待 WI7）。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-6`（fresh session，未参与起草/执行）
- Evidence:
  - 交付物 14 文件实证（ConstraintObligation 1288L/Combinator 241L/Registry 115L/Lowerer 569L，防御拷贝+Guard，无空壳）；In/Range/Regex/Transition/DynamicForAll 为真实不可变类型 + 字段精确测试 + javadoc 注明无 canonical 发射路径（计划裁定面）
  - 审计者独立 fresh run：exit 0，352/0/0（TestTotalLowering 45 / ObligationCombination 38 / LoweringShapes 16 / RegistryCoverage 7 = 106 新增，246 基线无回归）
  - 41 key：permits 反射 set 相等 + size 41 + findMissingKeys 空；篡改负例（移除 Check/Quantifier/FactCall）→ CONSTRAINT_OBLIGATION_COVERAGE 编译失败
  - 组合语义：行级镜像 TestCombinationTable；short-circuit 三条；WitnessProvider NONE→COMMON_WITNESS_UNAVAILABLE；UNPROVABLE 不当 true/false 断言在位
  - OpaqueExpr→Unprovable(UNSUPPORTED_EXPR, node)（Lowerer L334-335/L420/554）
  - 审计 Minor 3 项：M1 变体计数措辞（16+22=38，plan 已更正）、M2 "empty AnyOf" 措辞（已改为 witness seam 表述）、M3 registry javadoc（仅记录）
  - Deferred 分类：无 in-scope live defect 降级；commit 与 WI8 合并的裁定见 Closure Gates
Follow-up:

- 无 remaining plan-owned work
## Non-Blocking Follow-ups

- 组合代数与 engine 的实现级复用程度：已裁定平行组合表 + 行级测试钉语义（2026-12-28 计划内裁定，audit 复核）。

