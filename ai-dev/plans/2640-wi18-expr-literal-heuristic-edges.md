# 2640 WI18 表达式字面量启发式扫描（heuristic 边提取器）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI18（M5）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §6 风险 1（依赖集覆盖不到的 XLang 表达式内字符串引用 → 补充提取器，边标 `heuristic=true`）
> Related: 依赖 WI1（2610 completed）；与 WI6/WI7 提取器同 SPI 管线
> Review: 第 1 轮独立对抗性审查完成（2026-12-19，verdict APPROVE to execute）：管线缺口 :575 属实；addEdge 5 个调用点逐一核（extractor facts :370 须传播，load-failure :394/orm-ref :416-417/LOADER_REF :438/DELTA_OVERRIDE :449 保持 false）；SPI 签名/family 先例（XlibRef :103-104 解析式、forEachAttr 树扫）与 bean 注册先例全部核实；夹具注意——demo.view.xml 既有内容已被 FluxView/XlibRef 消费，须用 `@:` 表达式形态（如 `label="@:demo.xbiz"`）保证不与 BIZ_REF/INCLUDE 键重叠（EXPR_REF 独立 edgeType 亦无键冲突）；裸 `${arg0}` 插值不产候选（宁漏勿噪）。夹具定为新增独立文件 expr-demo.view.xml（不扰动既有测试断言）。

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

## In-Plan Fixes（执行期确认的 live defect，2026-12-19/20）

1. **Fix：反向依赖重收集重复行（live defect）**——`rebuildEdgesForChangedPaths` 对反向依赖
   资源整文件重发边，但预删只覆盖 touching 过滤命中行，未命中的旧行（如该资源自身的
   FLOW 边）保留 → 同唯一键重复行。diag 实证 31→32。修复：重收集前按 reverse fromPath
   集合整删（整文件替换语义）。TestGraphFingerprint (b) 回归锚定。
2. **Fix：addOrderField desc 语义误用**——WI12–14 新增查询把 boolean desc 当 asc 用，
   已全量改正（详见 plan 2638 同名 Fix，属同批次发现）。

## Execution Plan

### Phase 1 - heuristic 传播 + ExprLiteralEdgeExtractor

Status: completed
Targets: `ResourceDependencyIndexService`、`ExprLiteralEdgeExtractor`（新）、beans.xml、JUnit

- Item Types: `Fix`、`Feature`

- [x] **Fix（管线缺口）**：`collectAndPersist` 的 addEdge 调用传播 `fact.isHeuristic()`（addEdge 增参或 fact 透传），落库 `NopResourceDependency.heuristic` 如实记录；回归：既有提取器 fact heuristic=false 落库不变
- [x] `ExprLiteralEdgeExtractor`（beans.xml 注册）：扫描属性/文本字面量 → 候选引用（`Xxx__method` 斜杠/双下划线形态、`biz:` 前缀、`@:`/`${}` 表达式内引号字符串）；目标经 collectedPaths+VFS 定位（后缀匹配规则对齐 XlibRef 先例）→ `EXPR_REF` 边 heuristic=true resolved 按存在性；**无候选引用的文件零产出**（宁漏勿噪）
- [x] 夹具：resdep-models 增含动态引用的模型文件（如 view.xml 内 `@:` 表达式引用 demo.xbiz）
- [x] JUnit：(a) heuristic=true 落库（direct DAO 断言 heuristic 列）；(b) EXPR_REF 边目标存在性语义；(c) 无引用文件零边；(d) getGraphGaps heuristicCount 联动；(e) 既有测试零回退（heuristic=false 不变）

Exit Criteria:

- [x] 测试 (a)–(e) 全绿
- [x] **接线验证**：extractor 经 BeanContainer 收集被 collectAndPersist 运行时调用（新 bean 非死代码）
- [x] **无静默跳过**：不吞提取异常（对齐既有 WARN+隔离惯例——提取器级故障隔离属既有裁定，非静默）
- [x] Owner doc：nop-code.md WI18 段
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级；heuristic 语义（近似边显式标记）成立
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：ExprLiteralEdgeExtractor bean 被运行时收集并调用（计数/边断言）
- [x] nop-ib `check`/`test` 通过（nop-code-service）
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Non-Blocking Follow-ups

- 表达式级数据流（设计 §6 风险 4）；规则召回率随误报反馈迭代。

## Optional Sections

（暂无）

## Closure

Status Note: WI18 落地——ExprLiteralEdgeExtractor（三类字面量 → EXPR_REF heuristic=true，宁漏勿噪）+ heuristic 管线透传（仅提取器 fact）+ 两个执行期 live defect 修复（反向依赖重收集重复行、@: 正则空段）。独立 closure audit 全门 PASS（CLOSURE_APPROVED）。bug 笔记见 ai-dev/bugs/2026-12-20-resdep-rebuild-duplicate-rows.md。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-20
- Evidence:
  - 代码门 PASS：三类规则/类型集/解析/heuristic 标记逐行核（:39-54/:104-133）；bean 注册（beans.xml:36-37）+ BeanContainer 收集路径；管线传播面核（提取器 :366-367 vs 其余 4 点 :390/:412-413/:434/:445 默认 false，注释 :517-520）；反向依赖整删修复（:181-189，含 diag 引注）
  - 测试门 PASS：TestExprLiteralEdges 六类断言锚定；9 测试类回归 exit 0（日志 :5-11）
  - 工具门 PASS：checklist --strict exit 0；doc-links --strict exit 0；hollow-scan 0 findings
  - Docs/一致性 PASS：nop-code.md:234 与 live 吻合；daily log 吻合；bug 笔记已落
  - CLOSURE_APPROVED
