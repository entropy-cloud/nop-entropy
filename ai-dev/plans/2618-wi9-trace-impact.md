# 2618 WI9 影响分析融合（资源图跨层传播）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `docs/roadmaps/deep-analysis-roadmap.md` WI9（M3）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §4.4（「影响分析：ImpactPropagator，传播方向反转即可——字段→读它的方法→暴露的 biz→页面」）
> Related: 依赖 WI8（2617 completed——ResourceGraphBuilder/findKShortestPaths 基础设施直接复用）
> Review: 第 1 轮独立对抗性审查完成（2026-12-19）：Major 裁定——资源图边方向为 consumer→dependency（page→view→xbiz→meta），故 plan-`down`（字段→页面找被影响者）对应 propagate 结果的 **upstream 列表**（in-边遍历）；`direction` 实现为 propagate 双向结果之上的**列表选择器**（ImpactConfig 无方向字段）。Minor 吸收：maxNodes 显式设大值（100 缺省会静默截断，违反无静默降级）；maxHops<=0 fail-fast；DTO 披露 riskLevel 为双向计算

## Purpose

`getImpactAnalysis` 支持跨 Java/模型/资源三层传播：字段变更 → 读它的方法 →
暴露的 biz → 页面（方向反转传播），复用 WI8 的 `ResourceGraphBuilder` +
nop-graph `ImpactPropagator`。

## Current Baseline

（2026-12-19 live 核对）

- 既有 `getImpactAnalysis`（`CodeIndexService.java:1148` → `graphService.getImpactAnalysis`）为**符号级**（CodeRelationGraph 四表）。
- nop-graph `ImpactPropagator.propagate(IGraph, start, ImpactConfig)`（:39）→ `ImpactResult(start, upstream, downstream, riskLevel...)` — API 齐备，WI8 的 `ResourceGraphBuilder` 可直接产出其所需 IGraph。
- WI8 已落地：`ResourceGraphBuilder.build(indexId)`（resolved=false 过滤 + fragment→file 隐式边 + provenance attrs）、`findTracePath` BizQuery。

## Goals

- `NopCodeResourceGraphBizModel.getTraceImpact(indexId, path, direction, maxHops)`：ResourceGraphBuilder 构建图 → `ImpactPropagator.propagate` → ImpactResult DTO（upstream/downstream 节点集 + riskLevel + provenance）。
- 方向语义：`down`（字段→页面，即沿依赖方向找被影响者）与 `up`（页面→字段反向找依赖源）；复用 WI8 包络纪律（maxHops 硬上限 fail-fast）。

## Non-Goals

- 符号级 getImpactAnalysis 的行为变更（现有查询面不动）；riskLevel 算法调优；UI。

## Scope

### In Scope

- `getTraceImpact` BizQuery + DTO（可复用 WI8 TracePathDto 结构或新增 ImpactResultDto）。
- 测试：(a) 变更 meta.xmeta#data（down 方向）→ 传播到 demo.xbiz→demo.view.xml→demo.page.yaml；(b) up 方向从 page 找依赖源；(c) 包络 fail-fast；(d) 既有测试零回退。
- Owner doc：nop-code.md WI8 段补一句。

### Out Of Scope

- 风险等级算法定制；符号级融合（call 边并入资源图属 WI8 follow-up 已记录）。

## Execution Plan

### Phase 1 - getTraceImpact + 测试

Status: completed
Targets: `NopCodeResourceGraphBizModel`、测试

- Item Types: `Feature`

- [x] `getTraceImpact(indexId, path, direction(up|down), maxHops)`：ResourceGraphBuilder.build → `ImpactPropagator.propagate`（ImpactConfig.maxDepth=maxHops、maxNodes 显式设 10_000）→ DTO；**方向映射（审查 Major）**：`down`=propagate 结果 **upstream 列表**（字段→页面=沿 in-边找被影响者），`up`=downstream 列表；direction 非法值 fail-fast；DTO 附注 riskLevel 为双向计算
- [x] 测试 (a)–(d)

Exit Criteria:

- [x] 测试 (a)–(d) 全绿
- [x] **接线验证**：propagate 的 IGraph 来自 ResourceGraphBuilder（DAO→图→传播链路）
- [x] **无静默跳过**：direction 非法值 fail-fast
- [x] Owner doc 更新
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：DAO 边 → 图 → 传播 → 结果回读
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：ImpactPropagator 被 BizModel 运行时调用
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- riskLevel 分级调优；符号级 call 边融合。

## Closure

Status Note: getTraceImpact 全链落地（双向传播+方向选择+包络 fail-fast）；TestTraceImpact 1/1 绿。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - 门 1–5 全 PASS：direction fail-fast/maxDepth+maxNodes 显式/方向映射（down=upstream）按裁定实现并有测试锚定/Anti-Hollow DAO→graph→propagate 链完整/audit 独立复跑 fresh fork exit 0（run=1 failed=0）
  - 工具：check-plan-checklist --strict exit 0；scan-hollow 0 findings；check-doc-links --strict exit 0
  - 诚实性：Closure note 循环引用已由本审计实质内容验证补足
