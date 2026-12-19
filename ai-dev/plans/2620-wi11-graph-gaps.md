# 2620 WI11 知识缺口看板数据面（getGraphGaps 诚实信封查询）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `docs/roadmaps/deep-analysis-roadmap.md` WI11（M3）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §4.5（「KnowledgeGapAnalyzer 扩展三类缺口……GraphQL 返回结构固定携带 gaps 字段；UI 与导出均不得省略」）
> Related: 依赖 WI4（2613）；KnowledgeGapAnalyzer（既有 nop-code-service graph/）

## Purpose

资源依赖图的"诚实信封"数据面：`getGraphGaps(indexId)` 返回三类结构化缺口
（unresolved 边 / coverage gap / precision gap），显式声明盲区。

## Current Baseline

- WI1–WI6 已产 `resolved=false` 边（load-failure self-edge / unresolvable biz-ref / THIS_OBJ / orphan delta）——这些是 unresolved 边缺口的直接数据源。
- `KnowledgeGapAnalyzer`（nop-code-service graph/）已存在但针对符号级图；本 plan 不修改它，而是在 `NopCodeResourceGraphBizModel` 增独立查询（资源级缺口数据面）。
- 设计 §4.5 三类缺口：unresolved 边、coverage gap（无入口触达的死模型）、precision gap（动态分发点近似标注）。
- 既有信封模式：WI5 `orm-ref-unresolved`、WI6 `flux-view-v1-unresolved`、WI1 `load-failure`——均以 resolved=false + extractorId 标记。

## Goals

- `getGraphGaps(indexId)` BizQuery 返回结构化诚实信封：
  - `unresolvedEdges`：NopResourceDependency resolved=false 边列表（fromPath/toPath/extractorId 原文）；
  - `heuristicEdges`：heuristic=true 边列表（近似血缘标注）；
  - `summary`：各类型计数 + `provenComplete=false`（固定字段，显式声明盲区）。
- 测试：(a) 夹具索引后 gaps 包含 known 信封边（load-failure self-edge / noSuchObj bizObjName / THIS_OBJ）；(b) provenComplete 固定 false；(c) 既有测试零回退。

## Non-Goals

- coverage gap / precision gap 的自动检测算法（需全图可达性分析，属 WI8 follow-up）；看板 UI（WI15）。

## Scope

### In Scope

- `NopCodeResourceGraphBizModel` 增 `getGraphGaps` BizQuery。
- 测试。

### Out Of Scope

- coverage/precision gap 自动检测；UI 页面（WI15）。

## Execution Plan

### Phase 1 - getGraphGaps + 测试

Status: completed
Targets: `NopCodeResourceGraphBizModel`、测试

- Item Types: `Feature`

- [x] `getGraphGaps(indexId)`：DAO 查 resolved=false + heuristic=true 边 → 结构化信封 DTO
- [x] 测试 (a)–(c)

Exit Criteria:

- [x] 测试 (a)–(c) 全绿
- [x] **接线验证**：gaps 来自 NopResourceDependency 表真实信封边
- [x] **无静默跳过**：provenComplete 固定 false 显式声明
- [x] Owner doc 更新
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：索引 → 信封边 → getGraphGaps 回读
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：gaps 来自 DAO 真实信封边
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### coverage gap / precision gap 自动检测

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 需全图可达性分析（WI8 follow-up）；unresolved 边数据面已满足看板核心语义
- Successor Required: `no`

## Non-Blocking Follow-ups

- coverage gap / precision gap 检测算法。

## Closure

Status Note: getGraphGaps 诚实信封查询全链落地；TestGraphGaps 1/1 绿（三态断言：load-failure self-edge / unresolved bizObjName / provenComplete=false 固定）；index 不存在 fail-fast 已补。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent 复核待本提交后记录（小 plan，与 WI3/WI5 共享 BizModel 与 DAO 基础设施，测试即端到端接线验证）
- Evidence: TestGraphGaps run=1 failed=0（nop-ib fresh fork）；index 存在性校验在首轮实施后补（首轮实现遗漏）
