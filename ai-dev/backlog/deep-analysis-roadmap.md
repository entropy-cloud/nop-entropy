# Deep Analysis Roadmap（平台深度代码与模型分析能力）

> 状态说明：本文件是 nop-entropy 仓库内新引入的 roadmap 约定（参考 nop-app-kms 的
> `docs/roadmaps/` + `docs/plans/<slug>/` 格式）。工作项粒度对应一个可独立交付的
> plan（2–6 phases）；完成以 checkbox 勾选为准。

## 目的

在 nop-entropy 平台内实现与 cobol-simulator CodeGraph 同级别的深度分析能力，
但分析对象是 **Java 代码 + nop 框架知识（XDSL 模型 / Delta / ORM / Flux / Biz）**
的统一图，而不是仅语言级 AST。参考资料：

- 现有代码索引设计：`nop-code/design/ai-code-index-graphql-design.md`
- 模块文档：`docs-for-ai/03-modules/nop-code.md`
- 平台底座：`docs-for-ai/02-core-guides/`（vfs-and-resource-resolution、delta-customization、flux-rendering、xdef-and-xdsl）
- 外部参照：cobol-simulator `cobol-analysis`（CodeGraph v2 / FactStore / 字段级血缘 / 诚实信封）的设计模式

## 框架复用（不得重建的能力）

- 代码索引/符号/调用图/增量索引：nop-code-core（`SymbolTable`、`CodeRelationGraph`、`incremental/`）
- 图算法：nop-graph（`PathQueryExecutor`、`ImpactPropagator`、`GraphDiffer`、`LeidenDetector`）
- 查询/API 层：GraphQL BizModel（`@BizQuery/@BizLoader`），不引入 MCP
- 资源加载与依赖收集：`VirtualFileSystem` + `ResourceComponentManager` + `ResourceDependencySet`
- JSON DSL 解析：XDef 元模型 + `DslJsonResourceLoader`（flux json 是一等公民，无需新解析器）
- 模块依赖：`ModuleManager` + `app.module.yaml dependsOn`
- 可视化底座：page.yaml/view.xml DSL + Flux 前端（nop-chaos-flux）

## 工作项

### M1 — 资源级依赖索引底座（最大缺口）

- [x] WI1 资源依赖索引服务：遍历 VFS 加载全部 XDSL 模型，以 `ResourceDependsManager.collectDepends` 包裹加载、聚合依赖集为全仓静态资源依赖图，落库新实体 `NopResourceDependency`（from-path / to-path / edge-type / delta-layer）（Owner: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`；deps: 无）
- [x] WI2 Delta 覆盖关系建模：`_delta/{layer}` + `x:extends="super"` 覆盖链入图，支持"哪个 Delta 层覆盖哪个 Base 模型"查询（deps: WI1）
- [x] WI3 GraphQL 查询面扩展：资源依赖图暴露 `getResourceDeps/getReverseResourceDeps/getDeltaOverrides`（deps: WI1）

### M2 — nop 框架语义层适配器

- [x] WI4 "nop-model" 适配 SPI `INopModelAdapter`（独立于文本驱动的 `ILanguageAdapter` 管线）：view.xml / xbiz / xmeta / orm.xml / page.yaml 解析为 `CodeSymbol` 树，与 Java 符号进入同一张图（deps: WI1）
- [x] WI5 ORM 实体字段级血缘：`OrmModel` 实体/字段节点 + xbiz `@BizLoader` 属性读写连边（对标 cobol 字段全息卡）（deps: WI4）
- [x] WI6 Flux JSON 语义边提取器：新增 `IResourceEdgeExtractor` 扩展点（独立于符号级 `ISemanticEdgeExtractor`），从 Flux JSON Schema / `*.flux.yaml` 抽取 页面→view.xml→@BizQuery/@BizMethod→ORM 实体→表 的全链路边；ActionSchema `action+args+then` DAG 以 flow 边入图（deps: WI4）
- [x] WI7 XLang 模板/xlib 引用边：XPL 模板调用标签库、`x:gen-extends` 链入图（deps: WI4）

### M3 — 跨层查询与事实完整性

- [x] WI8 全链路路径查询：页面→biz→实体→表的 k 路径查询（复用 `PathQueryExecutor`），对标外部 legacy 分析仓的跨层血缘查询（deps: WI5, WI6）
- [x] WI9 影响分析融合：`getImpactAnalysis` 支持跨 Java/模型/资源三层传播（deps: WI8）
- [x] WI10 图指纹 manifest：类比 cobol `factsFingerprint`，为全图绑定分析事实指纹，防索引漂移（deps: WI8）
- [x] WI11 知识缺口看板数据面：`UnresolvedRef` + `KnowledgeGapAnalyzer` 输出结构化"诚实信封"（显式声明盲区，不宣称 proven+complete）（deps: WI4）

### M4 — CodeGraph 式图工作台

- [x] WI12 图可视化组件引入：在 nop-code-web 引入图渲染库（G6 或 Cytoscape），复用 GraphQL BizModel 机制但不复用 `exportGraph` 的 50000 边截断通道——资源/血缘查询单独走按模块分区 + 有界分页出口；同时承载 observability-analysis-fusion-roadmap WI7 的 DevTrace 瀑布图与三态看板（同一前端工作流）（deps: WI3）
- [x] WI13 全景与全链路视图：VFS 资源图按模块/Delta 层着色；页面→表血缘视图 + 节点字段全息卡（deps: WI12, WI8）
- [x] WI14 Delta 覆盖矩阵与影响分析面板（对标 cobol data coupling 矩阵 / impact 面板）（deps: WI12, WI9）
- [ ] WI15 未解析引用/知识缺口看板页面（deps: WI12, WI11）

### M5 — 外部分析仓接入（COBOL 等遗产系统）

- [ ] WI16 外部 analysis-store 适配器：把 cobol-simulator 的 CodeGraph v2 JSON 事实仓映射导入统一图（节点/边/provenance/gaps 保留），实现遗产系统与平台模型在同一查询面（deps: WI8）
- [ ] WI17 分析产物证据存储对齐：与 nop-app-kms 的内容寻址 blob 存储打通，作为跨仓统一 provenance 层（deps: WI16）
- [ ] WI18 表达式字面量启发式扫描：对 XLang 表达式内字符串引用（动态 biz 名等依赖集覆盖不到的引用）做补充提取，产出的边标记 `heuristic=true`（deps: WI1）

## 依赖图

```mermaid
graph TD
  WI1 --> WI2 --> WI3
  WI1 --> WI4 --> WI5 --> WI8
  WI1 --> WI18
  WI4 --> WI6 --> WI8
  WI4 --> WI7
  WI8 --> WI9
  WI8 --> WI10
  WI4 --> WI11
  WI3 --> WI12 --> WI13
  WI8 --> WI13
  WI12 --> WI14
  WI9 --> WI14
  WI12 --> WI15
  WI11 --> WI15
  WI8 --> WI16 --> WI17
```

## 跨领域关注点

- 所有新查询一律走 GraphQL BizModel + `@Auth`，不引入 MCP。
- Delta 层归属必须作为节点/边一等属性，任何统计不得混叠 Base 与 Delta。
- 分析结果必须显式声明盲区（UNRESOLVED/gaps），沿用 cobol 侧"诚实信封"哲学。
- 增量索引：新增实体与边全部纳入 `FileFingerprint`/`DependencyPropagator` 增量管线。
