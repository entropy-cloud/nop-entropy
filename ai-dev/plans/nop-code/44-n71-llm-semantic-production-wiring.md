# 44 N7.1 G1-b — LLM 语义边生产装配

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: roadmap N7.1（deferred 登记，plan 28 Deferred But Adjudicated 的 successor）
> Related: plan `28-n7-1-llm-semantic-edge.md`（G1 提取器/G2 缓存/G3 预算已交付）、`42`/`43`

## Purpose

落地 N7.1 缺口 G1-b：`LlmSemanticEdgeExtractor`（已交付）生产不可达——`CodeIndexService.discoverSemanticExtractors` 硬编码 3 个确定性提取器，且 `ProjectAnalyzer.runSemanticExtractors` 跳过 `requiresLlm()==true` 的提取器。本计划使 LLM 语义边在显式配置开启时进入生产语义阶段。

## Current Baseline

- `LlmSemanticEdgeExtractor(IChatService, LlmEdgeBudget, LlmEdgeCache, threshold, maxPairs)` 已交付（nop-code-service/semantic），自带预算/缓存控制；`requiresLlm()==true`。
- `ProjectAnalyzer.runSemanticExtractors` 以 `requiresLlm()` 为否决条件跳过 LLM 提取器（防意外费用）；`CodeIndexService` 生产装配无 LLM 提取器。
- 设计 N7.1 要求"异步 + 成本预算 + 缓存"；预算/缓存已交付。

## Goals

- 配置开关 `nop.code.llm-semantic.enabled`（**默认 false**——不配置 LLM 时生产行为零变化）。
- 开启且容器存在 `IChatService` bean 时：`CodeIndexService.registerSemanticExtractors` 注册 `LlmSemanticEdgeExtractor`（预算/缓存/阈值参数可配）。
- `ProjectAnalyzer` 语义阶段消费 requiresLlm 提取器：仅当"装配方显式允许 LLM"时运行——以 `setLlmSemanticEnabled(boolean)` 注入授权（默认 false，与开关同源），防意外费用；异步执行模式裁定为 deferred（索引本身已是后台批任务，预算上限封顶费用）。
- focused tests：开关关闭不注册；开启 + 有 IChatService bean 注册且 runSemanticExtractors 实际运行（LLM 提取器计数器）；预算封顶断言（复用 LlmEdgeBudget 语义）。

## Non-Goals

- 不改 LlmSemanticEdgeExtractor/预算/缓存语义（plan 28 已交付）。
- 不做异步执行模式（deferred，见 Deferred 节）。
- 不强制任何 LLM 依赖（IChatService 缺失时开关开启也仅跳过注册并 WARN）。

## Scope

### In Scope

- `CodeIndexService`（装配 + 开关）与 `ProjectAnalyzer`（LLM 授权位）最小修改；focused tests；design §3.2/plan 28 联动注记；roadmap N7.1 → done（coordinator）。

### Out Of Scope

- 异步执行模式、prompt 工程优化、其他 LLM 消费点。

## Execution Plan

### Phase 1 - 生产装配 + focused tests

Status: completed
Targets: `CodeIndexService`、`ProjectAnalyzer`、tests

- Item Types: `Fix`

- [x] `ProjectAnalyzer.setLlmSemanticEnabled(boolean)`（默认 false）；`runSemanticExtractors` 在 enabled 时运行 requiresLlm 提取器（预算由提取器内部封顶）。
- [x] `CodeIndexService.registerSemanticExtractors`：开关开启 + BeanContainer 有 IChatService bean → 构造并注册 LlmSemanticEdgeExtractor（threshold/maxPairs 可配，缺省沿 plan 28 值）；IChatService 缺失 → WARN + 跳过；开关关闭 → 完全不注册（生产行为零变化）。
- [x] focused tests：①开关 off → analyzer 无 LLM 提取器运行（计数器）；②on + IChatService 存在 → runSemanticExtractors 实际调用 LLM 提取器（fake IChatService 计数器/预算断言）；③预算耗尽后不再调用。

Exit Criteria:

- [x] 三组 focused tests 全绿（接线验证 + 预算封顶 + 零变化证明）
- [x] 既有测试无回归（core semantics + service 相关包）
- [x] design 联动注记 + `ai-dev/logs/` 条目
- [x] closure audit APPROVED

## Closure Gates

- [x] 开关默认 false（零变化证明测试在档）
- [x] 接线验证：LLM 提取器在 enabled 时被 runSemanticExtractors 真实调用
- [x] 预算封顶断言在档
- [x] 独立子 agent closure-audit APPROVED + evidence（见 Closure 段）
（post-audit 复核项，见下）

## Deferred But Adjudicated

### 异步执行模式

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 索引本身已在后台批任务执行；LLM 调用由预算上限封顶费用，异步仅为吞吐优化
- Successor Required: `no`

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan44（独立 fresh-session 子 agent，未参与实施）
- Audit Session: auditor-plan44
- Evidence:
  - R-audit-1 一轮 APPROVED：授权位（volatile llmSemanticEnabled 默认 false）双提取循环门控（L580/L601 默认跳过保留）；装配 = 开关 + IChatService bean 双条件（缺 bean WARN 跳过；关闭 = 零行为变化）；可配 budget/threshold/maxPairs。
  - 审计独立复跑：TestLlmWiringBudget 2/2（预算 400 首批消费/次批封顶零调用 + requiresLlm 契约）；core semantics 矩阵包 36/36（PlanAnalyzer 无回归）；async deferred 裁定接受。
  - 工具证据：check-plan-checklist --strict 于证据回填后 exit 0；hollow 0（本计划未新增空壳）。
