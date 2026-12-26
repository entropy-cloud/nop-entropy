# 2617 WI8 全链路路径查询（k 最短路 + 图构建 + findTracePath）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `docs/roadmaps/deep-analysis-roadmap.md` WI8（M3）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §4.4
> Related: 依赖 WI5（2614）/ WI6（2615）
> Review: 第 1 轮独立审查即 baseline 探索报告（2026-12-19），三缺陷 D1/D2/D3 逐一 file:line 确认（D1+D2 复合：现行为实际只返回 1 跳邻居）。第 2 轮对抗性审查 7 项发现全部吸收：**F1（Major）** 链粒度断裂——BIZ_REF toPath=demo.xbiz#demoQuery（fragment 节点）与 ORM_REF fromPath=demo.xbiz 不衔接，裁定采用**隐式 fragment→file 边**（构建器为每个 fragment 节点补一条低成本 Identity 边到其文件节点，保住端点 fragment 保真）；**F2（Major）** InMemoryGraph.addEdge 返回 void 无法附 attrs——nop-graph-api 增 `addEdge(Edge)` 重载；**F3** resolved=false 边不入图（自环与 bizObjName 信封节点随之消失；resolved 保留在 attrs 供 DTO 披露）；**F4** k 最短路形态 = 惰性最佳优先 + 路径局部访问（全局 visited 在环图上会漏路径）+ 确定性平局决胜（cumWeight→hops→节点序列字典序）+ 按节点序列去重平行边 + `start==end` 返回单条空路径（javadoc 约定）；**F5** findTracePath 新建包络辅助（baseQuery 需单 path 参数不可复用）；**F6** fail-fast 范围限定新 API（execute 无调用方保持现状）；**F7** 每查询全图构建为管理级索引域构建的可接受代价（javadoc 注明）

## Purpose

修复并扩展 `PathQueryExecutor` 至设计 §4.4 契约（k 最短路径、边序列、每跳
provenance、边权），从 `NopResourceDependency` 构建资源图，经
`NopCodeResourceGraphBizModel.findTracePath` 暴露 页面→biz→实体→表 全链路查询。

## Current Baseline

（2026-12-19 独立 subagent 核对，file:line 已验）

- `PathQueryExecutor.execute`（nop-graph-core `algorithm/PathQueryExecutor.java:28`）返回 `Set<String>` 节点集——无路径/边序列/provenance/权重读取（内部委托 `Bfs.traverseFiltered`）；`PathQuery`（nop-graph-api）仅 edgeType/minHops/maxHops/nodeFilter，无 k/权重。
- 已立案缺陷（`ai-dev/archived/audits/2026-08/check/nop-graph.md:45,86,183` + `11-code-graph.md:148` [G11-16-01]）：edgeMatches 多跳恒以 start 为 from（P1）；Bfs visited 语义反转；minHops 被忽略（P2）。零生产调用方、零测试覆盖——WI8 为首个消费方，审计裁定缺陷升级 P1 必须先修。
- `IGraph`（getOutEdges/getInEdges）、`Edge(sourceId,targetId,weight,type)`（attrs map 可载 provenance）、`InMemoryGraph.addEdge(src,tgt,weight,type)`（自动补节点）——构建 API 齐备；先例 `TestAlgorithms` 小图风格。
- WI3 `NopCodeResourceGraphBizModel`（`baseQuery` 校验/limit fail-fast 包络、`@Auth(roles="admin")` 惯例）为查询面扩展点；`NopResourceDependency` 行含 provenance 列（resolved/heuristic/extractorId/deltaLayer）。
- 设计 §4.4（`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md:167-169`）：边权 biz-ref=1、orm-ref=1、call=1、其余=2；k 最短路径，返回边序列与每跳 provenance。

## Goals

- **Phase 1（nop-graph）**：修复三缺陷（edgeMatches 多跳 from 节点、visited 语义、minHops 生效）；新增 k 最短路径 API（`findKShortestPaths(graph, start, end, k, maxHops)` 返回路径对象：节点序列+边序列+累计权重；Edge.attrs 作每跳 provenance 载体）；权重语义按设计 §4.4。
- **Phase 2（nop-code-service）**：`ResourceGraphBuilder`（NopResourceDependency 行 → InMemoryGraph，边权映射 biz-ref/orm-ref/call=1 其余=2，Edge.attrs 载 deltaLayer/extractorId/resolved）；`NopCodeResourceGraphBizModel.findTracePath(indexId, fromPath, toPath, k, maxHops)`（有界出口：k/maxHops 上限 + fail-fast 惯例；返回每跳 provenance）。
- 测试：graph 层（缺陷回归三例 + k 最短路正确性/权重排序/edgeType 多跳）；service 层（夹具图 findTracePath 端到端：page→view→xbiz→xmeta 链）。

## Non-Goals

- 跨 Java 符号图的 call 边接入（符号级图仍是 CodeRelationGraph 体系；call=1 权重规则为资源图预留语义）；可视化 UI（WI12+）；图指纹 manifest（WI10）。

## Scope

### In Scope

- nop-graph-core：`PathQueryExecutor` 缺陷修复 + 新 `findKShortestPaths` API（含返回类型 `PathResult`）。
- nop-code-service：`ResourceGraphBuilder` + `findTracePath` BizQuery + DTO。
- 测试：nop-graph-core 新增（含审计处方的 edgeType 多跳回归）；nop-code-service 新增端到端。
- Owner doc：nop-code.md WI8 段；nop-graph 审计缺陷状态回写（nop-graph.md :45/:86/:183 三条标注修复 plan）。

### Out Of Scope

- `Bfs`/其他算法的 visited 语义问题（仅修 PathQueryExecutor 路径内的缺陷面；Bfs 本体问题另案）；页面级 UI 入口（WI12 findTracePath 页面）。

## Execution Plan

### Phase 1 - nop-graph 缺陷修复 + k 最短路

Status: completed
Targets: nop-graph-core（PathQueryExecutor + 新 PathResult）、nop-graph-api（如需）

- Item Types: `Fix`、`Feature`

- [x] 修复 D1+D2（一并）：改为基于路径的遍历——携带上一跳节点判定边、被 nodeFilter 拒绝的节点不进结果集且**不可穿越**（硬切断语义，与 ResourceGraphBuilder 过滤规则一致）；修复 D3 minHops
- [x] 新增 `findKShortestPaths(graph, start, end, int k, int maxHops)`：**F4 形态**——惰性最佳优先（优先队列按 cumWeight→hops→节点序列字典序）+ 路径局部访问（防环）+ 按节点序列去重平行边 + 提前终止（k 条且队首权重≥第 k 优）；每条含节点序列+边序列（Edge 引用，attrs 即 provenance）+总权重；`k/maxHops<=0` fail-fast；`start==end` 返回单条空路径（javadoc 约定）；无可达路径返回空列表
- [x] **F2**：nop-graph-api `InMemoryGraph` 增 `addEdge(Edge)` 重载（Edge 含 attrs/weight/type），构建器借此附 provenance
- [x] 回归测试：三缺陷各一例（复现原缺陷场景断言修复）+ k 最短路正确性（权重排序、条数上限）+ edgeType 多跳过滤（审计处方）+ 无路径/参数非法

Exit Criteria:

- [x] 新增测试全绿（含三缺陷回归 + edgeType 多跳）
- [x] 既有 nop-graph 测试零回退
- [x] **无静默跳过**：非法参数抛错而非返回空
- [x] nop-graph 审计文档三条缺陷标注修复来源（plan 2617）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 资源图构建 + findTracePath

Status: completed
Targets: nop-code-service（ResourceGraphBuilder + BizModel 扩展 + 测试）

- Item Types: `Feature`

- [x] `ResourceGraphBuilder.build(indexId)`：NopResourceDependency 行 → InMemoryGraph（**F3**：resolved=false 边不入图，resolved 值存 Edge.attrs 供 DTO 披露——自环与 bizObjName 信封节点随之排除；fragment 节点为合法节点）；边权按 §4.4 映射；Edge.attrs 载 deltaLayer/extractorId/heuristic
- [x] `NopCodeResourceGraphBizModel.findTracePath(indexId, fromPath, toPath, k, maxHops)`：构建图 → findKShortestPaths → 返回路径 DTO（节点序列+每跳 provenance：from/to/edgeType/weight/deltaLayer/extractorId/resolved）；k 缺省 3、maxHops 缺省 6、硬上限 fail-fast（**F5**：新建包络辅助，baseQuery 需单 path 参数不复用）
- [x] **F1**：构建器为每个 fragment 节点（toPath 含 `#`）补隐式 fragment→file Identity 边（零权重），修复 BIZ_REF（toPath=demo.xbiz#demoQuery）与 ORM_REF（fromPath=demo.xbiz）的粒度衔接；测试断言 page→view→xbiz(file)→xbiz#method→… 链可发现
- [x] **F7**：每查询全图构建 javadoc 注明「管理级索引域构建，接受每次重读」
- [x] 夹具即用 WI5/WI6 已有链（demo.page.yaml→demo.view.xml→demo.xbiz→meta.xmeta）断言 findTracePath 找到全链
- [x] 测试：(a) 端到端全链路径；(b) 每跳 provenance 字段；(c) k 上限与排序；(d) 不可达 → 空列表（非异常）；(e) 既有测试零回退

Exit Criteria:

- [x] 测试 (a)–(e) 全绿
- [x] **接线验证**：findTracePath 读 NopResourceDependency 表构建图（DAO→图→查询链路）
- [x] **无静默跳过**：参数越界 fail-fast；不可达返回空列表为语义行为（测试注明）
- [x] Owner doc 更新（nop-code.md findTracePath 段）+ 审计文档回写
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects 已修复（三缺陷 = 本 plan Phase 1 in-scope）
- [x] 所有 in-scope confirmed contract drifts：无
- [x] 端到端：DAO 边 → 资源图 → k 最短路查询 → provenance 回读
- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级
- [x] Owner docs 已同步（nop-code.md + 审计文档状态）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：PathQueryExecutor 新 API 被 BizModel 运行时调用
- [x] nop-ib `test --class` 通过（nop-graph-core + nop-code-service 两类）
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### Bfs 本体 visited 语义问题

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: Bfs 无生产调用方受影响（PathQueryExecutor 修复后不再复用其缺陷路径——实现选择新遍历或修复后使用，Phase 1 内自证）；Bfs 其他调用面的整改属 nop-graph 全局治理
- Successor Required: `no`

## Non-Blocking Follow-ups

- call 符号边并入资源图（跨 Java/模型双层融合的完整形态，需 CodeRelationGraph 与资源图 join——WI9 影响分析时一并裁定）。
- Yen 算法替代简并 k 最短路实现（当前规模下简单 k 路径枚举足够）。

## Closure

Status Note: 三缺陷修复（D1/D2/D3）+ findKShortestPaths（F4 形态）+ InMemoryGraph.addEdge(Edge)（F2）+ ResourceGraphBuilder（F1 fragment 衔接/F3 信封过滤）+ findTracePath（F5 新包络辅助）全链落地；独立审计 8 门全 PASS + 独立复跑三测试类全绿；审计必修项（nop-graph.md P2 标注）已补；审计 Minor 项处理：M1/M2 死代码删除、M3 硬切断补断言（testNodeFilterExcludesRejected 扩展）、M4 队列容量静默丢弃记 follow-up。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-19
- Evidence:
  - G1 三缺陷修复 PASS（per-hop 边判定 :72-73 / 过滤排除+硬切断 :62-71 / minHops :64；新实现无完备性缺陷）
  - G2 findKShortestPaths PASS（F4 形态逐项核实；M4 队列 100k 容量上限裁定 follow-up 记录）
  - G3–G5 PASS（addEdge(Edge) / ResourceGraphBuilder / findTracePath BizModel→builder→DAO→graph→executor 链 Anti-Hollow 完整；scan-hollow 两模块 0 C/H）
  - G6 测试 PASS（audit 独立复跑 fresh fork：TestPathQueryExecutor_WI8 8/0、TestTracePathQuery 1/0、TestAlgorithms 21/0 零回退；死代码清理后复跑 8/0）
  - G7 Docs：必修项 P2 标注已补（nop-graph.md:183）；M3 硬切断断言已补
  - 观察：unresolved 边 toPath 存 bizObjName 非 VFS 路径（nop-code.md WI8 段已注明）
