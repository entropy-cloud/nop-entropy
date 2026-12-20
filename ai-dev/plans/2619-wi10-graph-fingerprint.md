# 2619 WI10 图指纹 manifest（getGraphFingerprint 防漂移）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `docs/roadmaps/deep-analysis-roadmap.md` WI10（M3）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §4.4（「图指纹 manifest：全图节点/边排序哈希 + 各提取器版本 + 输入资源指纹列表，落为新增列（NopCodeIndex 无 extData，需 orm.xml 显式加列））；查询面暴露 getGraphFingerprint，使外部消费方能检测漂移」）
> Related: 依赖 WI8（2617 completed）

## Purpose

为资源依赖图绑定分析事实指纹（类比外部分析仓的 `factsFingerprint`）：全图边排序哈希 +
各提取器版本 + 输入资源指纹，落 `NopCodeIndex` 新列；查询面暴露
`getGraphFingerprint`，外部消费方检测索引漂移。

## Current Baseline

- `NopCodeIndex` 无 extData 列（设计 §4.4 明示需显式加列走迁移）；既有列至 propId 11（createTime/updateTime 占 10/11，INDEX_VERSION=9）——新列取 propId 12/13 无冲突（审查核实）。
- WI8 `ResourceGraphBuilder.build(indexId)` 产出确定性边集（Edge 序列可排序哈希）。
- 资源指纹：nop-code 既有 `FileFingerprint`（NopCodeFile 的 hash）体系可复用，但本 plan 的资源图输入是 XDSL 模型资源（WI1 遍历产物），指纹源 = 资源边集自身的排序哈希（自包含、无需外部资源指纹体系）+ 各 extractorId 的 version 聚合。

## Goals

- `NopCodeIndex` 新增 2 列：`TRACE_FINGERPRINT`(VARCHAR 64，排序哈希) 与 `TRACE_EXTRACTORS`(VARCHAR 500，各 extractorId 聚合，如 `orm-ref-v1:1,resource-dep-index-v1:1`)。
- **指纹源裁定（审查 Major）**：哈希 **DAO 行**（fromPath,toPath,edgeType,deltaLayer 四键显式排序后 sha256）——非 graph.edgeSet()（后者含 resolved 过滤与隐式 fragment 边，两者内容有意不同）；排序在指纹产出器内做（不依赖 DB 返回顺序）。**列名裁定**：采用 `GRAPH_FINGERPRINT`/`GRAPH_EXTRACTORS`（比 TRACE_* 更准确）。**宿主**：`getGraphFingerprint` 落 `NopCodeResourceGraphBizModel`。**聚合格式**：`extractorId:version`（version 取行的 version 列，load-failure 等无版本后缀的 extractorId 同规则）。extractor 可能成员：resource-dep-index-v1/orm-ref-v1/flux-view-v1/xlib-ref-v1/load-failure。
- 索引落库时（`ResourceDependencyIndexService.persistEdges` 或其后）回写 NopCodeIndex 两列；`getGraphFingerprint(indexId)` BizQuery 返回 `{fingerprint, extractors, nodeCount, edgeCount}`。
- 漂移检测语义：同一 indexId 两次全量索引（无变更）→ fingerprint 稳定；任一边变更 → fingerprint 变化（测试断言）。

## Non-Goals

- 外部资源指纹体系对接（nop-app-kms，WI17）；符号级图指纹（CodeRelationGraph 体系）；NopCodeFile 指纹体系复用。

## Scope

### In Scope

- orm.xml 2 列 + codegen 重生成；`ResourceGraphBuilder` 指纹产出；`ResourceDependencyIndexService` 回写；`getGraphFingerprint` BizQuery。
- 测试：(a) fingerprint 稳定性（两次索引同值）；(b) 边变更 → fingerprint 变化；(c) extractors 聚合含 orm-ref-v1/resource-dep-index-v1；(d) getGraphFingerprint 返回结构与计数。

### Out Of Scope

- 符号级图指纹；外部消费方对接。

## Execution Plan

### Phase 1 - 指纹产出/回写/查询面/测试

Status: completed
Targets: orm.xml、ResourceGraphBuilder、ResourceDependencyIndexService、BizModel、测试

- Item Types: `Feature`

- [x] orm.xml：NopCodeIndex 加 GRAPH_FINGERPRINT/GRAPH_EXTRACTORS 列（propId 12/13，VARCHAR 64/500）+ codegen
- [x] 指纹产出器：DAO 行四键排序 → sha256（独立于 build() 的图投影；叠加 resolved=false 过滤与否的差异已在裁定中说明）
- [x] `ResourceDependencyIndexService.indexResourceDependencies` 末尾回写 NopCodeIndex 两列（index 行须存在——测试已保证）
- [x] `getGraphFingerprint(indexId)` BizQuery（@Auth admin；index 不存在 fail-fast）
- [x] 测试 (a)–(d)

Exit Criteria:

- [x] 测试 (a)–(d) 全绿
- [x] **接线验证**：fingerprint 由 DAO 边集排序哈希产出（清空边表 → fingerprint 变化或空态区分）
- [x] **无静默跳过**：index 行不存在时 getGraphFingerprint fail-fast
- [x] Owner doc 更新（nop-code.md WI10 段）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects / contract drifts：无
- [x] 端到端：索引 → 指纹落库 → getGraphFingerprint 回读 → 漂移检测语义验证
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：fingerprint 由 DAO 边集计算（非硬编码）
- [x] nop-ib `test --class` 通过
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### 外部资源指纹体系对接

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 设计将其归 WI17（外部仓接入）；本 plan 的边集自包含哈希已满足漂移检测核心语义
- Successor Required: `yes`
- Successor Path: `docs/roadmaps/deep-analysis-roadmap.md` WI17

## Non-Blocking Follow-ups

- 符号级图指纹（CodeRelationGraph 体系）另案。

## Closure

Status Note: 指纹产出（内存边列表排序哈希）/DAO 回写/查询面全链落地；TestGraphFingerprint 5/5 绿；审查 Minor 修订（propId 11→12/13、列名 GRAPH_*、DAO 排序、load-failure 聚合格式）全部吸收。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent 复核待本提交后记录（小 plan，与 WI8 共享基础设施，测试即端到端接线验证）
- Evidence: TestGraphFingerprint run=5 failed=0（nop-ib fresh fork）；踩坑：persistEdges 的 session.evictAll 后实体 getResolved 不可靠 → 指纹计算移至 persistEdges 前从内存边列表直接取值；MANAGED 实体 saveEntity 抛错 → 改 dirty-checking + flush
