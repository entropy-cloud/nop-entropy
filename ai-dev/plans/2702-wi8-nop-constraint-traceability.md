# 2702 WI8 nop-constraint traceability：obligationId、origin 与 proof 证据链

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI8 + M2 Exit Criteria 可追溯性面）、`ai-dev/design/nop-constraint/05-proof-and-traceability.md`（§四/§六）、`ai-dev/design/nop-constraint/02-model-semantics.md`（§5.3 diagnostic）
> Related: `ai-dev/plans/2701-wi6-nop-constraint-obligation-registry.md`（依赖，须先完成——obligation IR 与 origin 占位）；WI7 可并行（本计划不依赖 adapter）

## Purpose

落地 roadmap WI8：compiler 对 obligation 的稳定 `obligationId` 分配、`Origin` chain（RULE/GUARD/QUANTIFIER/REF_DEFINITION/REF_USE/COLLECTION_CHECK/GENERATED/PARAM/FACT/DERIVED/PROJECTION）、`ConstraintDiagnostic` 带 `obligationId`/`source`/`dataPath`/`causes`、`ProofResult` 带 origin/witness/branchStatuses、source 与 dataPath 分离。使诊断与 proof 证据可追溯到语义身份。

## Current Baseline

- WI1–WI5 completed；WI6 in progress（plan 2701）：obligation IR 的 `obligationId`/origin 占位**尚未落地**，是 WI6 的预期交付——本计划在其合入后填充；若 WI6 合入的 IR 未含占位字段，由本计划添加（编辑权归 WI8，须在 WI6 收口后核对其 IR 形状再动手）。
- `Origin`/`BranchStatus`/`ProofResult`/`Witness` 类型不存在（`Witness`/`BranchStatus` 构造主体归 WI7 adapter；本计划交付 `Origin` 类型与 `ProofResult` 骨架字段位，witness 字段允许 null）。
- 语义身份规则（05 §六）：`sourcePath/line/attr` 是模型来源、`dataPath` 是运行时路径、`obligationId` 是语义身份——三者不可互替；`Ref` 同时记录 definition 与 use；生成的 guard/quantifier 记录 `GENERATED`。
-WI4 已实证：adapter 映射已把 constraintId/obligationId 带入 ErrorBean params（null 容忍）——本计划填充后自动生效。

## Goals

- 同一模型/同一 rule 在多次编译中 `obligationId` 稳定（确定性分配，不依赖 hash 迭代顺序）。
- 每个 leaf obligation 有 origin chain；Ref 记录 definition+use；generated guard/quantifier 记录 GENERATED。
- 诊断与 proof 结果可经 `obligationId` 关联到模型节点。

## Non-Goals

- witness 构造/重放、`canSolve`、引擎求解（WI7）；obligation lowering 语义（WI6）。
- 不改变 `ConstraintDiagnostic`/`ErrorBean` 既有字段语义，只填充既有 null 字段。

## Scope

### In Scope

- `Origin` 值类型（proof 包）：**chain 结构**——`Origin{role: OriginRole(11 值), source: SourceRef?, nodeId: String, parent: Origin?}`；`Ref` 的 use-site origin 以 `parent` 链接到 definition origin（REF_USE → parent=REF_DEFINITION）；`CheckVerdict` 枚举（PROVED/VIOLATED/UNPROVABLE）骨架由本计划交付，WI7 消费/复用不重定义；`PROJECTION` role 在 v1 保留未用（WI9 才可能产生），测试标注 reserved。
- compiler `obligationId` 稳定分配：编译期遍历 canonical model，为每个可诊断/可证明节点分配确定性 id（策略：模型内稳定序号或路径式 id——实现选一种并在测试钉住稳定性：两次编译同一资源 id 集合相等；不同 rule id 不同）。
- origin chain 填充：compiler 在分配时记录 role/source/nodeId（RULE/GUARD 来自 rule/guard 节点、QUANTIFIER 来自量词、REF_DEFINITION/REF_USE 来自 set 定义与 ref 调用点、COLLECTION_CHECK、GENERATED 用于 compiler 生成节点、PARAM/FACT/DERIVED 按声明）；WI6 lowerer 的 origin 占位经模型查询填充（lowerer 按节点查 id/origin——接口由本计划与 WI6 协调：优先在 obligation 构造时由 lowerer 从 model 查询）。
- engine 诊断回填：engine 产生诊断时携带所在节点的 `obligationId`（engine 已有 per-node 上下文——最小侵入填充）。
- `ProofResult` 值类型（verdict/witness(null 直至 WI7)/obligationId/origin/branchStatuses/assumptions/bounds/engine/engineVersion 字段位；verdict 枚举 `CheckVerdict`：PROVED/VIOLATED(witness)/UNPROVABLE(reason) 骨架）。
- 测试：obligationId 稳定性（同资源两次编译 id 集相等、不同 rule id 不相交）；origin 角色断言（Ref definition/use 成对、GENERATED、COLLECTION_CHECK）；engine 诊断 obligationId 非空且可回查模型节点；source 与 dataPath 分离断言（同一诊断两者独立变化）；ProofResult 字段位与 CheckVerdict 枚举。

### Out Of Scope

- witness/branchStatuses 的实际构造与重放（WI7）；`ConstraintCatalog`/projection（WI9/WI10）；文档收口（WI12）。

## Execution Plan

### Phase 1 - Origin/ProofResult 类型与 compiler 稳定分配

Status: completed
Targets: proof 包（Origin/ProofResult/CheckVerdict）、compiler、engine 诊断回填

- Item Types: `Feature`

- [x] `Origin`/`OriginRole`（11 role）+ `ProofResult` + `CheckVerdict` 骨架
- [x] compiler obligationId 稳定分配 + origin 记录
- [x] WI6 lowerer obligation 填充 id/origin（经 model 查询；实现为 ProofTracer 装饰器，偏差已记录）
- [x] engine 诊断 obligationId 回填（最小侵入）
- [x] 稳定性/角色/分离断言测试

Exit Criteria:

- [x] 同一模型资源两次编译 obligationId 集合相等；不同 rule 的 id 不相交（稳定性测试）
- [x] Ref 的 definition/use origin 成对出现（use.parent 链到 definition）；compiler 生成节点标 GENERATED（v1 生产方在 proof-IR 层 lowerer 合成包装，偏差已记录）；collectionCheck 节点标 COLLECTION_CHECK；PROJECTION 标注 reserved-unused（角色断言测试）
- [x] engine 诊断 obligationId 非空且能回查到模型节点（回查测试）；source 与 dataPath 独立断言；同 dataPath 上两个不同 rule 的诊断 obligationId 互不相同（去重键 `(obligationId,dataPath,code)` 不塌缩的边界测试）
- [x] WI3/WI4 既有测试不回归（engine/adapter 全绿）
- [x] 编译与测试经 nop-ib check 通过
- [x] No owner-doc update required（契约见设计 05 §六）
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] **接线验证**：obligationId 从 compiler → obligation IR → engine 诊断 → adapter ErrorBean params 全链路非空（integration 断言）
- [x] **无静默跳过**：无法分配 id 的节点显式策略（保留 null + 注明场景）而非静默
- [x] **Anti-Hollow Check**：audit 验证 origin 角色与稳定性红绿矩阵
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] M2 可追溯性面达成（M2 整体需 WI7）
- [x] roadmap WI8 状态更新（独立 closure audit PASS，见 Closure）
- [x] `ai-dev/logs/` 收口条目已写入（执行条目 2026-12-28.md；收口条目 2026-12-29.md，按审计 M2 修正日期归属）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2702-wi8-nop-constraint-traceability.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit——**裁定偏差**：与 WI6 共用 proof 包文件，采用 WI6+WI8 单一合并 commit（裁定与理由见 plan 2701 Closure Gates；audit M3 修正：本 gate 引用该裁定）

## Closure

Status Note: WI8 全部交付物落地并经独立 closure audit PASS（auditor 自跑 job-my7dlqa8-79 fresh：370/0/0；稳定性结构路径 id、Origin 链 REF_USE→REF_DEFINITION、三身份规则、ERRORBean 全链路非空逐项实证）。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-8`（fresh session，未参与起草/执行）
- Evidence:
  - 稳定性：TraceIndexBuilder 236 行确定性 DFS（仅列表索引，未知 AST kind 抛错；definitions-before-uses 供 REF_USE parent 链）；双编译 id 集相等/no-op 重编译稳定/不同 rule id 不相交
  - Origin 链：REF_USE.parent=REF_DEFINITION；GENERATED 于 IR 层（IsNull→Not(NotNull) wrapper 测试钉住）；COLLECTION_CHECK；PROJECTION reserved-unused 断言
  - 三身份：诊断 id 可经 TraceIndex 回查模型节点；同 dataPath 双 rule id 不塌缩；source/dataPath 独立变化；无节点上下文诊断 null 策略已文档化（EngineState:61-63/:288-291，非静默）
  - 接线：ConstraintErrorBeanMapper:145-146 ErrorBean params 携带非空 obligationId + integration 断言；TraceIndex 经 ConstraintModel.traceIndex() 单句柄可达
  - 审计 Minor 3 项：M1 Traced.equals 非对称（单生产者纪律约束，记录 follow-up）；M2 收口条目日期归属（已按 12-29.md 修正）；M3 commit gate 已引用 2701 合并裁定
  - Deferred 分类：无 in-scope live defect 降级
Follow-up:

- Traced.equals 非对称性：watch-only（单生产者纪律下无消费者影响；WI7 可评估双向相等）
- 无 remaining plan-owned work
## Non-Blocking Follow-ups

- obligationId 格式（序号 vs 路径式）：optimization candidate——稳定性契约不变。
- ProofResult 字段名由本计划冻结，WI11 conformance 按其检查。
- Traced.equals 非对称性：watch-only（单生产者纪律约束）。

