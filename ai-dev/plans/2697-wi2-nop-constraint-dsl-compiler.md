# 2697 WI2 nop-constraint authoring DTO 与 compiler

> Plan Status: completed
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI2 + M0 Exit Criteria）、`ai-dev/design/nop-constraint/01-architecture-baseline.md`（第二节/第九节）、`ai-dev/design/nop-constraint/02-model-semantics.md`（§3.1/§4）、`ai-dev/design/nop-constraint/03-dsl-and-xdef.md`（全文）
> Related: `ai-dev/plans/2695-wi0-nop-constraint-scaffold.md`（completed）、`ai-dev/plans/2696-wi1-nop-constraint-core-model.md`（completed）

## Purpose

落地 roadmap WI2：把 WI0 的 xdef 骨架与 `ConstraintDslModel` 骨架深化为完整 authoring surface（DSL DTO + xdef 完整结构 + 子节点-only 约束），实现 `ConstraintModelCompiler`（`ConstraintDslModel` 与 `ConstraintModelDraft` 共用同一验证 pass）与 `ConstraintModelManager` 缓存，产出结构化 `ConstraintCompileError`。完成即达成 roadmap Milestone M0 Exit Criteria（`ConstraintObligationRegistry` 覆盖检查按 roadmap 归 M2）。

## Current Baseline

- WI0（plan 2695，completed）：`nop-constraint` 模块、10 个 xdef 骨架、`constraint.register-model.xml`、`ConstraintDslModel` 骨架（子节点为 `List<XNode>` 占位）、xdsl-loader 解析链路测试全绿。
- WI1（plan 2696，completed）：39 个 canonical 类型在 `io.nop.constraint.model`（sealed AST、outcome 轴、draft/builder），package-private 构造/工厂。
- 空隙：DSL DTO 字段级实现（`io.nop.constraint.model.dsl` 目前只有骨架 `ConstraintDslModel`）；xdef 从骨架到完整结构；compiler/manager/compile-error 不存在。
- 设计约束（03 §一/§六）：`<when>`/`<expr>` 只用子节点（`xpl-fn` 域），`when=`/`expr=` 属性不属于 authoring surface，出现即拒绝；`<filter>` 复用 filter-bean；`<aggregate>` 复用 `QueryBean.aggregates` 字段形状（aggFunc 白名单 count/sum/min/max）；xdef 只做局部语法，语义验证在 compiler。
- 既有复用面：`FilterBeanEvaluator`/`FilterBeanExpressionCompiler`（执行归 WI3，本计划只做结构解析与 lower 准备）；`DslBeanModelParser` 给 bean 设置 node location（03 §五：v1 node-level source）。
- Compiler 契约（01 §二/03 §4.3）：接受 `ConstraintDslModel` 或 `ConstraintModelDraft`，完成默认值、类型绑定、ref 解析（存在性/参数/无环）、subject type 可赋值、表达式类型化、`Focus`/`Select`/`FactCall`/derived 检查、`Not` 只接受 pure predicate；错误为结构化 `ConstraintCompileError`（带 `SourceRef` 与错误码），不是运行时 violation。
- `ConstraintModelManager`：按资源路径/版本缓存编译结果，资源变化时失效；不是第二套 loader（01 §二.4）。
- 测试引导模式与构建验证命令同 WI0/WI1（BaseTestCase + `~/nop-ib/bin/ib-run`）。

## Goals

- XML（经 xdsl-loader）与程序化（builder draft）两条路径经同一 compiler pass 产出同一 canonical `ConstraintModel`。
- compiler 对 M0 Exit Criteria 列出的全部非法模型给出结构化拒绝：ref 环、subject type 不匹配、`Not` 非 pure、表达式类型错误、fact/derived 声明不匹配。
- 属性简写（`when=`/`expr=`）在 DSL 解析/compiler 层被显式拒绝。
- `ConstraintModelManager` 缓存 + 失效可用。

## Non-Goals

- 不做运行时求值（engine/`OpaqueExpr` 求值载体归 WI3）。
- 不做 proof lowering（WI6）；不做 adapter（WI4）/SPI（WI5）。
- 不修改 `validator.xdef`/`ValidatorModel`；不引入第二套表达式/过滤/聚合引擎。
- `expr` 的 lower 覆盖边界（roadmap Open Question 1）：本计划以"保守可识别集合 + 其余归 `OpaqueExpr`"实现，具体形式清单在 Phase 2 由测试钉住；stable 可测试即可，不追求全覆盖。

## Scope

### In Scope

- DSL DTO（`io.nop.constraint.model.dsl`，全部 `AbstractComponentModel` 子类 + `toNode()` 往返）：`ConstraintDslModel`（字段级完成：targetType/schema/phase/params/facts/derivedProperties/fragments/rules）、`ConstraintSetDsl`、`ConstraintRuleDsl`（含组合子容器与 `RefArgsDsl`）、`ConstraintExprDsl`、`ConstraintSelectDsl`、`ConstraintAggregateDsl`、`ConstraintFactDsl`、`ConstraintDerivedPropertyDsl`、`ConstraintParamDsl`、`ConstraintDefinitionsDsl`；`ConstraintDslModels`（解析辅助/工厂，如有需要）。
- xdef 完整结构（在 WI0 骨架上深化，`xdef:name` 不变）：`constraint-model`（params/facts/derivedProperties/fragments/rules 容器 + `xdef:check-unique` fragment id 文档级唯一）、`constraint-rule`（`when` 单子节点；`check` 恰好一个 `expr`/`filter` 子节点由 compiler 强制；组合子 allOf/anyOf/exactlyOne/not/cases/let/ref/focus/forEach/collectionCheck 以递归 `xdef:define`/`xdef:ref` 或 per-node ref 表达）、`constraint-expr`/`constraint-select`/`constraint-aggregate`/`constraint-fact`/`constraint-derived`/`constraint-param`/`constraint-set`/`constraint-definitions`。
- 属性简写拒绝：xdef 层不声明 `when`/`expr` 属性；compiler 对 canonical 侧同样拒绝（builder 无此 API；XML 路径由 xdef 结构拒绝 + compiler 防御性检查）。
- `ConstraintModelCompiler`（`io.nop.constraint.core`，按设计 01 §七 不移入 model 包）：`compile(ConstraintDslModel)` 与 `compile(ConstraintModelDraft)` → 同一内部验证 pass → 不可变 `ConstraintModel`。AST/组合子构造经 `ConstraintModelBuilder` 既有 public 静态工厂（WI1 已暴露全树工厂）；`ConstraintModel` 与 `ConstraintSet` 的组装经 `io.nop.constraint.model` 内新增的 same-package bridge（如 `ConstraintModels.asCanonical(ConstraintModelDraft)` / `ConstraintModels.setOf(...)`，javadoc 标注 compiler-only seam，仅从已验证 draft 组装）——不新增 public 原始构造器，"canonical 构造器不公开"约束保持。验证面：默认值填充、subject/ref 类型可赋值（含 `DYNAMIC`）、`Ref` 存在性/参数匹配/无环、`Not` purity、表达式类型化（BoolExpr 须 boolean、ValueExpr 与声明类型匹配）、`Focus` 目标类型、`Select` binder、`FactCall` 与 factDeclarations 匹配、derived 依赖无环 + 类型匹配 + `opaque` 合法、aggFunc 白名单、collectionCheck kind/参数合法性、`<when>` 至多一个、`check` 恰好一个谓词子节点。
- expr lower：`<when>`/`<expr>` 的 `xpl-fn` 源码按保守可识别集合 lower：字面量/比较（CompareOp 六种）/布尔组合（and/or/not）/导航（属性链）→ canonical typed AST；其余（方法调用、算术之外的复杂形式等）→ `OpaqueExpr(source, resultType)`。lower 集合与 opaque 集合都在 Phase 2 测试中显式枚举。结构化 filter-bean → canonical `BoolExpr`、`<aggregate>` → `Aggregate`/`Select` 的 lower 在本计划实现。
- `ConstraintCompileError`（code、message、SourceRef、可选 path）+ `ConstraintCompileException`：`compile()` 对外抛首条错误（fail-fast，与 Nop xdef 校验语义一致）；多条 error 收集仅经 compiler 内部 API 供测试断言。
- `ConstraintModelManager`（缓存 + 失效；编译入口直通 compiler）。缓存键与失效钉在 Nop 资源版本机制：以 `ResourceComponentManager` 的 component model 版本/加载时间戳（或 ResourceComponentManager 资源变更回调）为失效钩子；具体以实现时可用的最小机制为准并在测试中钉住"修改后失效重编译"。
- 测试：builder/XML parity（同一模型两种构造 → 相等 canonical plan）、xdef 负例矩阵（结构级）、compiler 语义负例矩阵（M0 Exit Criteria 全覆盖）、属性简写拒绝、manager 缓存/失效、编译正例（设计 03 §三样例形状）。

### Out Of Scope

- engine 求值与 `OpaqueExpr` 运行时载体（WI3）；proof（WI6+）；adapter/SPI（WI4/WI5）；projection（WI9）。
- `expr` 源码到细粒度 typed AST 的完整 lower 展开（保守集合钉住边界，剩余 opaque——roadmap Open Question 1 的裁定落在测试清单中，如需扩大范围走 roadmap 范围硬边界变更）。

## Execution Plan

### Phase 1 - DSL DTO 字段级 + xdef 完整结构

Status: completed
Targets: `io.nop.constraint.model.dsl`、`nop-xdefs/.../nop/schema/constraint/`

- Item Types: `Feature`

- [x] 10 个 DSL DTO 类字段级实现（getter/setter + freeze + `toNode()` 往返 + cloneInstance；另含 plan Scope 提到的 `RefArgsDsl` 与内部接口 `ConstraintDslNode`）
- [x] `ConstraintDslModel` 从 `List<XNode>` 占位升级为类型化子节点
- [x] xdef 深化：容器/递归（`xdef:define`+`xdef:ref`+`xdef:bean-tag-prop="type"`）/`xdef:check-unique`（scope=document）/属性类型；`xdef:name` 与 bean-package 不变
- [x] 更新/新增 XML 正例与 xdef 结构负例资源 + 解析测试

Exit Criteria:

- [x] 设计 03 §三概念样例形状的 XML 可经 xdsl-loader 解析为完整 `ConstraintDslModel`（字段值断言）
- [x] `toNode()` 往返断言：parse → toNode → re-parse 得到等价模型
- [x] xdef 负例：错误根元素、缺必填属性、重复 fragment id（`xdef:check-unique`）、`when`/`expr` 属性出现即被拒绝
- [x] WI0 既有测试（TestConstraintModelParse 等）不回归
- [x] 编译与测试经 nop-ib check 通过（fresh：`test --class nop-constraint:io.nop.constraint.xdef.TestConstraintModelParse --force` exit 0，11/11；`test -pl nop-constraint --runner surefire --force` job-my5rq51i-276 exit 0 107/0/0）
- [x] No owner-doc update required（authoring 契约在 `03-dsl-and-xdef.md` 已定稿，本计划是其实现；closure audit 后按 plain-string authoring 决策做了最小 SSOT 同步）
- [x] 当日 daily log 更新

### Phase 2 - Compiler、manager 与 parity

Status: completed
Targets: `io.nop.constraint.core`（compiler/manager/compile-error）、测试

- Item Types: `Feature`

- [x] `ConstraintCompileError` + `ConstraintCompileException`
- [x] `ConstraintModelCompiler`：dsl/draft 双入口共用验证 pass；语义验证清单按 Scope 全项实现
- [x] filter-bean → canonical `BoolExpr` lower；`<aggregate>` → `Aggregate`/`Select` lower；`<when>`/`<expr>` 保守集合（可识别比较/布尔/导航形式 lower，其余 `OpaqueExpr`——清单钉在测试里）
- [x] `ConstraintModelManager` 缓存与失效
- [x] builder/XML parity 测试；compiler 语义负例矩阵测试；manager 缓存/失效测试

Exit Criteria:

- [x] parity：同一模型的 XML 路径与 builder draft 路径产出相等的 `ConstraintModel`（字段级断言）
- [x] compiler 负例矩阵全部拒绝且 `ConstraintCompileError` 带 code+SourceRef：ref 环、ref 缺失、ref 参数不匹配、subject type 不匹配、`Not(When(...))` 非 pure、表达式类型错误（bool 位置给非 bool）、`Focus` 目标类型错、`FactCall` 未声明/参数不匹配、derived 依赖环/类型不匹配、aggFunc 非法、`check` 多谓词（实现为 parse-then-compiler-reject：xdef 层对两个不同 tag 的谓词子节点不做结构性拒绝，DSL 两个谓词字段同时存在时由 compiler 以 `CONSTRAINT_CHECK_PREDICATE_COUNT` 防御拒绝，测试 `testCheckWithTwoPredicatesIsRejected` 钉住）。另一处偏差：`when` 多子节点与属性简写在 canonical 类型上无承载位，由 xdef 结构拒绝（TestConstraintModelParse 钉住），compiler 无防御点
- [x] M0 Exit Criteria（roadmap 138 行）逐条对应测试通过；`ConstraintObligationRegistry` 覆盖检查确认不在本计划（M2）
- [x] manager：同一资源二次编译命中缓存（同实例断言），修改后（lastModified 变更）失效重编译
- [x] 编译与测试经 nop-ib check 通过；`scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0（fresh：`test -pl nop-constraint --runner surefire --force` job-my5rq51i-276 exit 0，107/0/0，fresh surefire reports 2026-12-28T22:18；hollow scan 0 findings）
- [x] No owner-doc update required
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1/2 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] M0 Milestone Exit Criteria（roadmap）达成（Registry 覆盖检查除外，M2 承接）；roadmap WI2 已勾选，Last updated 注明 M0 达成
- [x] **接线验证**：XML loader 链路与 compiler 输入实际连通（TestConstraintModelParity 2/2 字段相等，fresh job-276/278）
- [x] **无静默跳过**：compiler 验证面无 TODO/no-op；不支持形式显式归 `OpaqueExpr` 并由 TestConstraintExprLowering/FilterLowering 枚举钉住
- [x] **Anti-Hollow Check**：audit 验证 compiler 真实执行语义验证（CompilerNegative 32/32 红绿矩阵），无空方法体（hollow scan 0 findings）
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0（executor + auditor 双跑 0 findings）
- [x] roadmap WI2 状态更新（独立 closure audit PASS，见 Closure）
- [x] `ai-dev/logs/` 收口条目已写入（2026-12-28 条目，含 B1 根因更正）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2697-wi2-nop-constraint-dsl-compiler.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（不与其它计划产物混入）

## Closure

Status Note: WI2 全部交付物落地并经独立 closure audit 两轮通过（首轮 FAIL 抓出 stale ~/.m2 nop-xdefs jar 导致 surefire 路径 10 errors——非源码缺陷；refresh 后复审 PASS，审计者以自跑 job-my5rq51i-278 独立复现 107/0/0）。M0 Exit Criteria 达成（Registry 覆盖检查按 roadmap 归 M2）。
Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-2`（fresh session，未参与起草/执行；两轮：首轮 AUDIT FAIL → 修复 → 复审 AUDIT PASS）
- Evidence:
  - B1 修复验证：`~/.m2` jar 内 constraint-rule.xdef 含 5 个 xdef:define（refresh 22:18）；fresh forced surefire job-my5rq51i-276（executor）与 job-my5rq51i-278（auditor 独立）均 exit 0，107/0/0，12 测试类
  - 原 10 errors 对应测试全部按预期行为通过：Parity 2/2（XML 与 draft 经同一 compiler pass 字段相等）、Manager 5/5（assertSame 命中/invalidate 重编译）、Parse 11/11、CompilerNegative 32/32（含 check 双谓词 parse-then-compiler-reject，CHECK_PREDICATE_COUNT + SourceRef）
  - SSOT 同步：design 03-dsl-and-xdef.md plain-string authoring 措辞 10 处一致；check-doc-links --strict exit 0
  - Surface integrity：canonical 三类型无新增 public 原始构造器；compiler 在 io.nop.constraint.core；唯一新 public seam = ConstraintModels bridge
  - 单语义源：main 源码无 FilterBeanEvaluator/SQL/QueryBean 执行；filter-bean 仅单向 lower
  - Deferred 分类：check 双谓词的 xdef 结构性不可表达（last-wins）→ compiler 防御（plan 已注明）；无 in-scope live defect 被降级
Follow-up:

- `expr` lower 覆盖集合扩大：out-of-scope improvement（须先改 roadmap 范围硬边界）
- `xpl-fn` 运行时编译（when/expr 源文本 → IEvalAction）：WI3 交割面
## Non-Blocking Follow-ups

- `expr` lower 覆盖集合的扩大：out-of-scope improvement；如需扩大须先改 roadmap 范围硬边界（Cross-Cutting Rules）。
