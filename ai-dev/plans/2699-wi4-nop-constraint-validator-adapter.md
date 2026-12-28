# 2699 WI4 nop-constraint Nop IValidator 适配

> Plan Status: completed
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI4 + M1 Exit Criteria adapter 面）、`ai-dev/design/nop-constraint/01-architecture-baseline.md`（§十）、`ai-dev/design/nop-constraint/04-runtime-and-integration.md`（§二/§三）
> Related: `ai-dev/plans/2698-wi3-nop-constraint-engine.md`（依赖，须先完成）

## Purpose

落地 roadmap WI4：`ConstraintIValidatorAdapter<T> implements IValidator<T>`（构造时绑定 context）、`ErrorBean` 映射、`ConstraintSeverity` 映射、`ConstraintErrors` 错误码 + i18n 解析/fallback/`setResolved(true)` 语义，完成 M1 Exit Criteria 的 adapter 面。

## Current Baseline

- WI1–WI2（completed）：canonical 类型、compiler、`ConstraintModels` bridge、`ConstraintResult`/`ConstraintDiagnostic`/`ConstraintSeverity`/`DataPath`/`SourceRef`。
- WI3（in progress）：`ConstraintEngine.validate/validateAsync`、`ConstraintValidationContext`、`IFactResolver`/`FactResult`——本计划依赖其 API 形状（以设计 02 §八/04 §一.3 为准，落地后如偏差以 live code 为准并在本计划 Current Baseline 更新）。
- Nop 既有面（已核实，roadmap Evidence Ledger #1/#2）：`IValidator<T>` 只有 `(T, IValidationErrorCollector)`；`ErrorBean` 有 `sourceLocation`/`errorCode`/`params`/`severity`/`details`/`loc(SourceLocation)`/`setResolved`；severity int 越高越严重；`DefaultValidationErrorCollector(fatalSeverity)` 对 >=fatal 抛错；`ErrorMessageManager` 解析 i18n。
- 包 `io.nop.constraint.nop` 已由 WI0 占位（package-info）。
- WI3（completed，落地核实）：`ConstraintEngine.validate/validateAsync` live API 与设计一致；`validateAsync` 返回 `CompletionStage<ConstraintResult>`。live 偏差：`ConstraintResult` 无 public `effectiveDiagnostics()`（设计 04 §二 所述排除逻辑由 nop 包 mapper 本地实现）；engine 自身会对 UNKNOWN 事实发出 `nop.constraint.fact.unknown` 诊断，与 adapter 的 FAIL_CLOSED 合成 `ERR_CONSTRAINT_UNKNOWN` 诊断并存。

## Goals

- `ConstraintIValidatorAdapter<T>` 构造时绑定 `(ConstraintModel, ConstraintValidationContext)`；`validate` 全链路（engine → diagnostics → ErrorBean → collector）可用。
- 映射语义与设计 04 §3.2/§3.3 逐条一致（含 i18n 三条硬性测试语义）。
- M1 Exit Criteria 的 adapter 面达成。

## Non-Goals

- engine 内部语义（WI3）；XMeta/ORM SPI 实现（WI5）；proof；projection。
- 不修改 `IValidator`/`IValidationErrorCollector`/`ErrorBean`/`DefaultValidationErrorCollector` 既有行为。
- `IServiceContext` 注入等 app 层接线不在本计划（调用方职责）。

## Scope

### In Scope

- `io.nop.constraint.nop.ConstraintIValidatorAdapter<T> implements IValidator<T>`：构造绑定 model+context；`validate` 用 engine 求值并写 collector；`validateAsync` 无条件 override 并委托 `ConstraintEngine.validateAsync(value, model, context)`（engine 内部经 `IFactResolver.resolveAsync` 默认方法处理 PENDING 等待；同步 `validate` 走 `ConstraintEngine.validate`，PENDING→UNKNOWN）——满足 04 §3.1「只在真正异步时 override」的意图（存在异步事实时行为真实异步）；不提供 per-call context 重载；不读 ThreadLocal；不吞 collector 异常。
- `ConstraintSeverity` → int 映射（ERROR=100/WARN=50/INFO=10，默认 fatalSeverity=100）+ `unknownPolicy=FAIL_CLOSED` 时把 `UNKNOWN` 映射为 `nop.err.constraint.unknown` violation（默认 ERROR）、`INDETERMINATE` 保留 UNKNOWN 不伪造 violation。
- `ErrorBean` 映射表（04 §3.2 全行）：code→errorCode、messageKey→description（经 `ErrorMessageManager.instance().getErrorDescription(locale, messageKey, params)` 显式解析，不走 `resolveErrorBean` 的 errorCode 查表）、params+dataPath+constraintId+obligationId+sourcePath+line+attr→params、severity→severity(int)、source→`loc(SourceLocation)`、causes→details 递归；`errorStatus`/`bizFatal`/`forPublic` 不设置；disposition 不进 ErrorBean；adapter 只发 effective diagnostics（排除 WAIVED/NOT_REGISTERED）。
- `toErrorBeans()`/`toCollector(collector)`：解析/fallback 后对 bean 及递归 details 调 `setResolved(true)`（防 `DefaultValidationErrorCollector` 按 errorCode 重译）；`messageKey` 无消息时按模板 fallback（params 插值），不改用 code 的翻译。
- `ConstraintErrors`：稳定错误码常量（`ERR_CONSTRAINT_UNKNOWN` 等，04 §3.4 清单）+ `nop.err.constraint.*` i18n key 约定；i18n 资源文件按仓库惯例放 `_vfs/i18n/en/nop-constraint-errors.i18n.yaml`（en 目录，非 en-US；zh-CN 可选 follow-up）。注意 `DefaultValidationErrorCollector` 与 `ErrorMessageManager` 都在 nop-core（`io.nop.core.model.validator` / `io.nop.core.exceptions`），nop-constraint 已依赖 nop-core。
- 测试：severity/fatal 边界（ERROR 抛/WARN+INFO 收集）、`THROW_ERROR` 行为、collector 抛异常传播、i18n 三语义（`code != messageKey` 解析、未解析 key 模板 fallback、`setResolved(true)` 后经 DefaultValidationErrorCollector 不被 errorCode 重译）、`ErrorBean.loc`/`details` 映射、UNKNOWN 的 FAIL_CLOSED/INDETERMINATE 两分支、async override 仅在真正异步时。

### Out Of Scope

- `IServiceContext`/app 装配；WI5+；文档收口（WI12 统一 owner doc，本计划只更新 daily log）。

## Execution Plan

### Phase 1 - Adapter 与映射

Status: completed
Targets: `io.nop.constraint.nop`、`ConstraintErrors`、i18n 资源

- Item Types: `Feature`

- [x] `ConstraintIValidatorAdapter<T>`（构造绑定；validate 全链路；async 语义）
- [x] `ConstraintSeverity` int 映射 + unknownPolicy 两分支
- [x] `toErrorBeans()`/`toCollector()`（映射表全行 + setResolved 递归）
- [x] `ConstraintErrors` 常量 + i18n 资源
- [x] 全部测试（In Scope 测试清单）+ 补充：`ListValidationErrorCollector` 不解析（未解析 bean 不得作最终结果）断言；`enforce` 派生的 `NOT_REGISTERED` 诊断被 effectiveDiagnostics 排除的显式测试；FAIL_CLOSED 合成 unknown 诊断带 dataPath/obligationId（供排序/去重）断言

Exit Criteria:

- [x] i18n 三语义测试逐条通过（`code != messageKey` 解析、fallback、重译防护）
- [x] severity/fatal 边界与 collector 异常传播测试通过；UNKNOWN 两分支测试通过
- [x] 映射表逐字段断言（含 `sourceLocation`、details 递归、dataPath 入 params）
- [x] 编译与测试经 nop-ib check 通过（W3 落地后以其 live API 为准）
- [x] No owner-doc update required（契约见设计 04 §三，实现不引入新语义）
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] **接线验证**：compile→engine→adapter→collector 集成测试断言 errorCode/severity/resolved/description/dataPath（audit 复核测试方法）
- [x] **无静默跳过**：真异步事实测试（CompletableFuture + sleep 50ms，engine 未 mock）
- [x] **Anti-Hollow Check**：audit 逐条核读 mapper/adapter 与测试断言；collector 真实收到内容正确的 ErrorBean
- [x] `scan-hollow-implementations --module nop-kernel/nop-constraint --severity high` exit 0（0 findings）
- [x] M1 Exit Criteria adapter 面逐条对应测试通过（产出 ErrorBean 并保留 source/dataPath 等）；M1 整体在 WI5 完成后宣告
- [x] roadmap WI4 状态更新（独立 closure audit PASS，见 Closure）
- [x] `ai-dev/logs/` 收口条目已写入（2026-12-28 顶部条目）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2699-wi4-nop-constraint-validator-adapter.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（8288e390fb，8 文件无外来产物，audit 核对 git show --stat）

## Closure

Status Note: WI4 全部交付物落地并经独立 closure audit PASS（auditor 自跑 fresh forced surefire exit 0，226/0/0；设计 04 §3.2/§3.3 逐行核对通过；commit 8288e390fb 卫生核对无外来文件）。
Completed: 2026-12-28

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-4`（fresh session，未参与起草/执行）
- Evidence:
  - 设计保真 9 项逐条 file:line 核对（显式 getErrorDescription、模板 fallback、setResolved 递归先于 addError、loc 映射、details 递归、effectiveDiagnostics 排除、100/50/10、FAIL_CLOSED 合成 vs INDETERMINATE）
  - i18n 三语义测试（code!=messageKey、fallback、重译防护）与 collector 异常传播、真异步事实测试均实证
  - 审计者独立 fresh run：exit 0，Tests run 226/0/0（log _tmp/nop-ib/test-20261228-232402.log）
  - Deferred 分类：zh-CN i18n = plan Non-Blocking Follow-up；无 in-scope live defect 被降级
  - Watch（非阻塞）：FAIL_CLOSED 场景双 bean（engine fact.unknown + adapter 合成）机器可区分，建议 WI11 conformance 时裁定是否抑制其一；nop-ib -pl 需 artifactId 而非路径（可入 incremental-build.md 备忘）
Follow-up:

- zh-CN i18n 文案（watch-only residual）
- FAIL_CLOSED 双 bean 抑制裁定：归 WI11 conformance 面考虑
## Non-Blocking Follow-ups

- zh-CN i18n 文案（watch-only residual，不阻塞契约）。
- FAIL_CLOSED 双 bean 抑制裁定：归 WI11 conformance 面考虑。
- nop-ib `-pl` 参数需用 artifactId（增量构建备忘，可选）。
