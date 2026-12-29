# 2704 WI9 nop-constraint projection/DTO 层

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI9 + M3 Exit Criteria）、`ai-dev/design/nop-constraint/04-runtime-and-integration.md`（§五）、`ai-dev/design/nop-constraint/05-proof-and-traceability.md`（§五 projection 边界）、`ai-dev/design/nop-constraint/01-architecture-baseline.md`（§三 IConstraintProjection）
> Related: `ai-dev/plans/2697-wi2-nop-constraint-dsl-compiler.md`、`ai-dev/plans/2698-wi3-nop-constraint-engine.md`、`ai-dev/plans/2701-wi6-nop-constraint-obligation-registry.md`（均 completed）

## Purpose

落地 roadmap WI9：可选 projection/DTO 层——`ProjectionModel`/`IConstraintProjection`/`ProjectionDslModel`/`projection-model.xdef`/`ProjectionEvaluator`：从源对象树计算 DTO 值树，纯/确定性/只读；`ConstraintModel` 可 target DTO（对投影结果做约束验证）；DTO 字段 provenance；proof 面可见 projection 定义，外部/非确定性计算 → `UNPROVABLE`。不替代 `ForEach`/`CollectionCheck`。

## Current Baseline

- WI1–WI8 completed（M0–M2 达成）：canonical AST、compiler、engine、proof lowerer/adapter 全链路绿（413/0/0）；`OriginRole.PROJECTION` 已在 WI8 枚举中保留（v1 未用——本计划启用）。
- `IConstraintProjection` 类型不存在（WI0 包占位 `io.nop.constraint.projection` 已建）。
- 设计契约（04 §五）：`ProjectionModel{sourceType, targetType, params, fields:[{name, expr, source}]}`；纯、确定性、只读，不调外部服务；`ProjectionEvaluator` 从源对象树计算 DTO；`projection-model.xdef` 独立于 constraint-model；不替代集合语义；proof adapter 必须能看到 projection 定义，外部/非确定性计算 → `UNPROVABLE`；诊断 dataPath 指向 DTO 字段，origin 含 projection field 与源路径。
- xdef registry 模式（WI0/WI2 已实证）：register-model.xml + xdsl-loader；DslModelParser 绑定 bean-package。
- proof 侧：WI7 `ReferenceProofAdapter` 对 Derived obligation 支持（声明纯定义内联）；projection expr 若含不可判定计算 → `UNPROVABLE`（05 §八"projection/DTO 的完整证明"不在 v1 承诺——本计划 proof 面只要求"定义可见 + 外部/非确定性显式 UNPROVABLE"，不做完整证明）。

## Goals

- `projection-model.xdef` + `ProjectionDslModel` 可解析；`ProjectionModel`（canonical，不可变）经 compiler 式验证（字段名唯一、expr 纯性标记）。
- `ProjectionEvaluator` 从源对象树计算 DTO 值树（Map/bean 形态），确定性、只读（不改源对象）。
- `ConstraintModel.targetType` 指向投影 targetType 时可对投影结果运行 engine 验证（全链路：project → validate）。
- proof 面：见上（Derived 内联 + UNSUPPORTED_EXPR 裁定）；`OriginRole.PROJECTION` 启用。

## Non-Goals

- 不做 projection 的完整自动证明（05 §八 v1 不承诺）；不做 UI/报表查询语言。
- 不替代 `ForEach`/`CollectionCheck`（投影只计算值树，不判断合法）。
- 不引入第二套表达式引擎：字段 expr 复用 xpl 源文本（authoring）+ WI6 OpaqueExpr/lower 策略。

## Scope

### In Scope

- `io.nop.constraint.projection`：`ProjectionModel`（sourceType/targetType/params/fields，不可变）、`ProjectionField`（name/expr/source）、`ProjectionEvaluator`（纯函数式：source → DTO 值树 Map；只读源对象）、`IConstraintProjection` 接口（对齐 01 §三）。
- `io.nop.constraint.model.dsl.ProjectionDslModel`/`ProjectionFieldDsl`（xdef 绑定 DTO + toNode()）。
- `projection-model.xdef`（`nop-xdefs/.../constraint/` 目录或独立 `projection/` 目录——按 04 §五"独立于 constraint-model"，放 `nop/schema/projection/projection-model.xdef`）+ `projection.register-model.xml`（fileType `projection.xml`）。
- provenance：投影结果值携带来源（字段名 + 源路径——值树 entry 或 side-map，实现选型记录）；`OriginRole.PROJECTION` 在 origin/trace 中启用（engine 对投影结果验证的诊断 dataPath 指向 DTO 字段）。
- proof 面（机制钉死）：当 `ProjectionModel.targetType` 与 `ConstraintModel.targetType` 匹配时，compiler 侧把 projection 字段定义内联为该 `ConstraintModel` 的 declared derived-property 形式（复用 WI1 `ConstraintDerivedProperty` + WI7 ReferenceProofAdapter 的 Derived 支持）——单语义源，adapter 无需新管道；纯字段 expr（导航/算术/比较，复用 WI6 保守 lower 集合）可证；外部/非确定性形式 → `UNPROVABLE(UNSUPPORTED_EXPR)`（**裁定：复用既有 UNSUPPORTED_EXPR，不新增枚举值**——WI6/设计 05 §五已覆盖"compiler 无法 lower 的 expr"场景）。
- provenance **选型钉死**：side-map（DTO 字段名 → (fieldName, sourcePath)），不污染值树（值树 entry 会被 engine 误读为 DTO 字段）；origin 经 `Origin(PROJECTION, nodeId=<fieldName>)` 承载。
- 测试：xdef 解析正/负例（重复字段名、非法 expr 形状）；evaluator 纯性/确定性（同输入两次相等、源对象未被修改断言）；project→validate 全链路（DTO targetType 模型 + engine）；provenance/origin 断言（PROJECTION role 出现）；proof 面：纯字段 expr 可证、外部形式 UNPROVABLE。

### Out Of Scope

- projection 完整自动证明（显式 UNPROVABLE 即合规）；UI/查询语言；DTO 代码生成；文档收口（WI12）。

## Execution Plan

### Phase 1 - 模型、xdef 与 evaluator

Status: completed
Targets: `io.nop.constraint.projection`、model.dsl、xdef/register-model、测试

- Item Types: `Feature`

- [x] `ProjectionModel`/`ProjectionField`/`IConstraintProjection`（canonical，不可变）
- [x] `ProjectionDslModel`/`ProjectionFieldDsl`（xdef 绑定 + toNode 往返）
- [x] `projection-model.xdef`（放 **nop-kernel/nop-xdefs** `src/main/resources/_vfs/nop/schema/projection/`——constraint 系 xdef 一律在 nop-xdefs）+ `projection.register-model.xml`（放 nop-constraint `src/main/resources/_vfs/nop/core/registry/`，fileType `projection.xml`，WI0/WI2 既有模式）
- [x] `ProjectionEvaluator`（纯/确定性/只读；provenance 选型落地）
- [x] xdef 解析正/负例 + evaluator 纯性/确定性测试

Exit Criteria:

- [x] 合法 projection XML 经 xdsl-loader 解析为 `ProjectionDslModel` 并编译为 `ProjectionModel`；toNode 往返断言
- [x] xdef 负例：重复字段名、缺 name/expr 被拒
- [x] evaluator：同输入两次结果相等（含 params 参与字段的重复计算断言）；源对象未被修改（只读断言覆盖嵌套对象而非仅根）；嵌套导航/算术字段计算正确
- [x] 编译与测试经 nop-ib check 通过
- [x] No owner-doc update required（契约见设计 04 §五）
- [x] 当日 daily log 更新

### Phase 2 - 全链路验证与 proof 面

Status: completed
Targets: engine 集成、proof 面、测试

- Item Types: `Feature`

- [x] project→validate 全链路（ProjectionModel.targetType = ConstraintModel.targetType）
- [x] `OriginRole.PROJECTION` 启用（诊断 origin/provenance 断言）
- [x] proof 面：内联 Derived 后纯字段 expr 可证（经 WI7 ReferenceProofAdapter）；外部/非确定性形式（负例 fixture 用非白名单函数调用形式，如 `Now()`/未知函数调用）→ `UNPROVABLE(UNSUPPORTED_EXPR)` 断言
- [x] 全量测试 + 既有套件回归

Exit Criteria:

- [x] 全链路测试：projection 计算的 DTO 被 engine 按 targetType 模型验证，诊断 dataPath 指向 DTO 字段
- [x] PROJECTION role 在 origin/trace 中出现（断言；经 inliner provenance origins side-map，偏差已记录——engine 诊断无 Origin 链）
- [x] proof 面：纯形式字段可证；外部/非确定性形式 → UNPROVABLE（落点裁定已记录）；不替代 ForEach/CollectionCheck（对照测试）
- [x] 编译与测试经 nop-ib check 通过；`scan-hollow-implementations` 对 nop-constraint + nop-orm-constraint 均 exit 0
- [x] No owner-doc update required
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1/2 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] M3 Exit Criteria 达成（projection 纯/确定性/只读；DTO 路径与 provenance 正确；不替代集合语义；WI10 已裁定不实施且 roadmap 体现）并在 roadmap 宣告 M3
- [x] **接线验证**：projection 结果真实进入 engine 验证链路（全链路测试即证据）
- [x] **无静默跳过**：非确定性/外部形式显式 UNPROVABLE；evaluator 对不支持的 expr 形状显式报错
- [x] **Anti-Hollow Check**：audit 验证投影真实计算 + proof UNPROVABLE 红绿矩阵
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0
- [x] roadmap WI9 状态更新（勾选需独立 closure audit）
- [x] `ai-dev/logs/` 收口条目已写入
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2704-wi9-nop-constraint-projection.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（不与其它计划产物混入）

## Closure

Status Note: WI9 全部交付物落地并经独立 closure audit PASS（auditor 自跑 fresh forced 双 run：nop-constraint 434/0/0、nop-orm-constraint 24/0/0；评估器纯性/只读（含嵌套）、xdef 负例、Derived 内联证明面、全链路 project→validate 逐项实证）。M3 Exit Criteria 达成（WI10 已裁定不实施），roadmap 已宣告 M3。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-9`（fresh session，未参与起草/执行）
- Evidence:
  - 交付物 13 类 + DSL 2 类 + xdef（check-unique id uniqueProjectionFieldName select //fields/field prop=name scope=document + compiler 双保险）+ register-model 全就位；evaluator 227L/inliner 179L 真实逻辑，无空壳
  - 审计者 fresh run：nop-constraint 434/0/0（首轮 4 errors 为 stale ~/.m2 nop-xdefs jar——WI9 xdef 在 jar 刷新前不可见，`mvnw install -pl nop-kernel/nop-xdefs -DskipTests` 后全绿；与 plan 2697 同根因，lesson 已记录）；nop-orm-constraint 24/0/0
  - 语义实证：确定性含 params；只读含嵌套对象；`Now()` → ProjectionEvalException 显式失败；Derived 内联（pure→inline、opaque/null→UNSUPPORTED_EXPR、未声明保留 Derived atom、identity-passthrough 不声明防自阴影 UNKNOWN）；ReferenceProofAdapter 未被改动
  - 全链路：project→validate(dtoMap, inlinedModel)→VIOLATED dataPath=="total"；ForEach/CollectionCheck 非替代对照测试在位；PROJECTION role 经 side-map 断言（engine origin 无链路的 deviation 已注记）
  - commit 卫生：a1ee782e2d 恰 27 文件，无外来
  - 审计 Minor 2 项：log 计数笔误 433→434（已修正）；xdef 变更后需 reinstall nop-xdefs 的 lesson（已记录于本 Closure）
  - Deferred 分类：无 in-scope live defect 降级
Follow-up:

- lesson：nop-xdefs 新增 xdef 资源后，surefire 路径需 `mvnw install -pl nop-xdefs -DskipTests` 刷新本地仓库 jar（CI 全量构建不受影响）——与 plan 2697 stale-artifact 同根因。
- 无 remaining plan-owned work
## Non-Blocking Follow-ups

- projection 完整自动证明：out-of-scope（05 §八 v1 边界），显式 UNPROVABLE 即合规。
- nop-xdefs xdef 变更后本地仓库 jar 刷新 lesson（见 Closure）。

