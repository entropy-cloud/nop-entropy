# 2640 WI18 表达式字面量启发式扫描（heuristic 边提取器）

> Plan Status: draft
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI18（M5）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §6 风险 1（依赖集覆盖不到的 XLang 表达式内字符串引用 → 补充提取器，边标 `heuristic=true`）
> Related: 依赖 WI1（2610 completed）；与 WI6/WI7 提取器同 SPI 管线

## Purpose

对 XLang 表达式内的字符串字面量（动态 biz 名等 `ResourceDependsManager` 依赖集覆盖不到的
引用）做启发式提取，产出 `heuristic=true` 的补充边，完善统一图的覆盖面（诚实信封：近似边
显式标记）。

## Current Baseline

（2026-12-19 live 核对，file:line 已验）

- SPI：`IResourceEdgeExtractor`（nop-code-core resdep 包：`extract(IResource, XNode, Set<String>)` → `ResourceEdgeFact`，fact 含 `heuristic` 字段 :18/:57）；bean 注册先例 `app-service.beans.xml:32-34`（FluxView/XlibRef）；收集走 `BeanContainer.getBeansOfType`（ResourceDependencyIndexService:106-116）。
- **管线缺口（本 plan 须修）**：`collectAndPersist` 落库时 `edge.setHeuristic(false)` 硬编码（ResourceDependencyIndexService:575）——`fact.isHeuristic()` 未传播，当前任何提取器产出的 heuristic 标记都会被丢弃。
- XLang 表达式载体：XDSL 模型的 XML 属性值可含 `@:expr`/`${...}`/纯字符串 biz 名；先例 XlibRefEdgeExtractor 即属性/文本扫描（:110 setHeuristic(false)）。`x:gen-extends` 等既有扫描无表达式求值需求。
- 测试先例：TestResourceDependencyIndex 对各提取器边的断言；夹具 resdep-models。

## Goals

- 管线：`collectAndPersist` 传播 `fact.isHeuristic()` → `NopResourceDependency.heuristic`（既有 addEdge 签名扩展）。
- 新提取器 `ExprLiteralEdgeExtractor`：扫描 XML 属性/文本中的候选引用字面量（`biz:`/`BizObj__` 形态与 `@:`/`${}` 表达式内的字符串字面量），对 `collectedPaths`+VFS 可定位的目标产 heuristic=true 的 `EXPR_REF` 边；不可定位 → 不产边（不产生噪声 unresolved；未解析仍由 loader-ref 信封承载）。限制：仅字面量精确匹配，不做表达式求值（设计 §6 裁定：先到"引用"粒度）。
- 测试：夹具新增含动态 biz 名引用的模型文件；断言 heuristic=true 落库、getGraphGaps 的 heuristicEdges 计数联动。

## Non-Goals

- 表达式求值/数据流（设计 §6 风险 4 明确后续增量）；其他分析仓（WI16/17 另案）；误报召回率调优（保守字面量规则，宁漏勿噪）。

## Scope

### In Scope

- nop-code-core：`ResourceEdgeFact` 已有 heuristic 字段（无改动预期）；`ExprLiteralEdgeExtractor` 落 service adapter 包（与同族提取器一致）+ beans.xml 注册。
- nop-code-service：addEdge 管线传播 heuristic + JUnit。
- Owner doc：nop-code.md WI18 段（启发式规则、heuristic=true 语义、宁漏勿噪边界）。

### Out Of Scope

- getGraphGaps 结构改动（heuristicEdges 已存在）；UI 呈现（WI12 角标/矩阵已含 heuristic 维度）。

## Execution Plan

### Phase 1 - heuristic 传播 + ExprLiteralEdgeExtractor

Status: planned
Targets: `ResourceDependencyIndexService`、`ExprLiteralEdgeExtractor`（新）、beans.xml、JUnit

- Item Types: `Fix`、`Feature`

- [ ] **Fix（管线缺口）**：`collectAndPersist` 的 addEdge 调用传播 `fact.isHeuristic()`（addEdge 增参或 fact 透传），落库 `NopResourceDependency.heuristic` 如实记录；回归：既有提取器 fact heuristic=false 落库不变
- [ ] `ExprLiteralEdgeExtractor`（beans.xml 注册）：扫描属性/文本字面量 → 候选引用（`Xxx__method` 斜杠/双下划线形态、`biz:` 前缀、`@:`/`${}` 表达式内引号字符串）；目标经 collectedPaths+VFS 定位（后缀匹配规则对齐 XlibRef 先例）→ `EXPR_REF` 边 heuristic=true resolved 按存在性；**无候选引用的文件零产出**（宁漏勿噪）
- [ ] 夹具：resdep-models 增含动态引用的模型文件（如 view.xml 内 `@:` 表达式引用 demo.xbiz）
- [ ] JUnit：(a) heuristic=true 落库（direct DAO 断言 heuristic 列）；(b) EXPR_REF 边目标存在性语义；(c) 无引用文件零边；(d) getGraphGaps heuristicCount 联动；(e) 既有测试零回退（heuristic=false 不变）

Exit Criteria:

- [ ] 测试 (a)–(e) 全绿
- [ ] **接线验证**：extractor 经 BeanContainer 收集被 collectAndPersist 运行时调用（新 bean 非死代码）
- [ ] **无静默跳过**：不吞提取异常（对齐既有 WARN+隔离惯例——提取器级故障隔离属既有裁定，非静默）
- [ ] Owner doc：nop-code.md WI18 段
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [ ] focused verification：新增测试全绿 + 既有测试零回退
- [ ] 无静默降级；heuristic 语义（近似边显式标记）成立
- [ ] Owner docs 已同步
- [ ] 独立子 agent closure-audit 已完成并记录证据
- [ ] Anti-Hollow Check：ExprLiteralEdgeExtractor bean 被运行时收集并调用（计数/边断言）
- [ ] nop-ib `check`/`test` 通过（nop-code-service）
- [ ] `check-doc-links --strict` exit 0
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Non-Blocking Follow-ups

- 表达式级数据流（设计 §6 风险 4）；规则召回率随误报反馈迭代。

## Optional Sections

（暂无）
