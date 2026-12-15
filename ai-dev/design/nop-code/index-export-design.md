# nop-code 索引导出设计（整体 JSON / NDJSON 导出）

**范围**：`nop-code-service`（`ICodeIndexService` + `CodeIndexService` + GraphQL BizModel）、`nop-code-api`（导出 DTO/参数）
**状态**：目标架构（尚未实现）
**灵感来源**：codegraph 的 per-query `--json` 惯例；本设计在其上补"整索引一键导出/再导入"能力

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **按实体集合（collection）导出，不按代码模块切分**：分析对象是跨文件引用图，按模块切会把边切成悬空引用。顶层结构 = 元信息 + stats + 12 个集合。
2. **两档物理形态**：默认单 JSON 文件；`split=true` 时每集合一个 NDJSON 文件（流式写、逐行消费），大索引用。
3. **导出字段走显式白名单**，不直接序列化 ORM 实体——天然保证"无无用字段"；`rawReturnType/rawFieldType/sourceCode` 等解析中间产物默认剔除，`debug=true` 才带。
4. **导出即导入契约**：`formatVersion` 起 1；导出物必须可被 `importIndex` 重建等价索引（导入为后续能力，本设计锁定 schema 兼容责任）。
5. **产物不写被索引仓库**：单文件结果经 GraphQL 返回字符串；NDJSON 大产物写 artifact 目录（服务端配置），绝不写入 projectPath（与"产物不触发重建"既有裁定一致）。

---

## 二、背景与动机

现有导出仅覆盖关系图：`exportGraph(indexId, format, communityView)`（`ICodeIndexService.java:122`）经 `GraphExporter`（GRAPHML/MERMAID/JSON，`GraphExporter.java:24`）输出**图拓扑**，且受查询期 50 万边缓存口径约束。没有任何 API 能把一次索引分析的**全部成果**（符号、调用、继承、注解、引用、依赖、语义边、路由、流、数据流、未解析引用、度量）带走——对接外部工具（codegraph 类消费者、离线分析、备份）都缺一个整体快照。

---

## 三、核心设计

### 3.1 API 契约

```
query NopCodeIndex__exportIndex(indexId, options: ExportOptions) : ExportResultDTO（只读契约；split 模式的 artifact 落盘是唯一副作用）
ExportOptions {
  collections: [String]      # 缺省 = 全集合
  split: Boolean = false     # true → NDJSON 多文件 artifact
  debug: Boolean = false     # true → 附带解析中间字段（rawXxx/extData）
  includeSemanticEdges: Boolean = true   # false → 跳过语义边（含 LLM 成本重放顾虑时）
}
ExportResultDTO {
  formatVersion: Int         # 恒 1 起步
  indexId: String
  singleJson: String         # split=false 时填充
  artifactDir: String        # split=true 时填充（相对 artifact 根）
  stats: ExportStatsDTO      # 每集合行数 + 导出耗时
}
```

- 鉴权：`NopCodeIndex:query`（读操作）。
- 语义边含 LLM 提取结果，属可再生产物，故给 `includeSemanticEdges` 开关而非集合级开关（避免开关爆炸）。
- **确定性**：同一 indexId 的两次导出（无增量变更）字节级可比对——集合内按稳定键排序（符号按 qualifiedName，边按 source,target,line）。

### 3.2 顶层结构（单 JSON）

```json
{
  "format": "nop-code-export", "formatVersion": 1,
  "indexId": "...", "projectRoot": "...", "exportedAt": "ISO-8601",
  "stats": { ...ProjectStats 字段... },
  "files":       [ ... ], "symbols": [ ... ], "calls": [ ... ],
  "inheritances":[ ... ], "annotationUsages": [ ... ], "usages": [ ... ],
  "dependencies":[ ... ], "semanticEdges": [ ... ], "routes": [ ... ],
  "flows":       [ ... ], "dataFlows": [ ... ], "unresolvedRefs": [ ... ]
}
```

split 模式：`manifest.json`（元信息 + stats + 每集合文件名/行数）+ `<collection>.ndjson`。

### 3.3 字段白名单（核心契约）

> 原则：**下游消费者可稳定依赖的字段才导出**。每集合列出导出字段；未列出即不导出。
> 白名单逐列锚定 `nop-code/model/nop-code.orm.xml` 的真实实体列（该 ORM 是导出读取的唯一事实源）。

| 集合（实体） | 导出字段 | 默认剔除（debug 才带） |
|------|---------|----------------------|
| `files`（NopCodeFile） | id, filePath, language, lineCount, fileHash, packageName | sourceCode, imports, lastModified, fileSize |
| `symbols`（NopCodeSymbol） | id, kind, name, qualifiedName, accessModifier, deprecated, documentation, line, column, endLine, endColumn, parentId, declaringSymbolId, superClassName, signature, returnType, fieldType, filePath, language, usageCount, isExported*, isAsync*, typeParameters* | modifiers(int 位标志，消费方不可解), rawReturnType, rawFieldType, extData |
| `calls`（NopCodeCall） | id, callerId, calleeId, fileId, line, column, callType, provenance, confidence** | context, metadata |
| `inheritances`（NopCodeInheritance） | id, subTypeId, superTypeId, superTypeQualifiedName‡, relationType, provenance | — |
| `annotationUsages`（NopCodeAnnotationUsage） | id, annotationTypeId, annotationTypeQualifiedName‡, annotatedSymbolId, attributes, line, column, provenance | — |
| `usages`（NopCodeUsage） | id, kind, symbolId, fileId, enclosingSymbolId, line, column, provenance | context, metadata |
| `dependencies`（NopCodeDependency） | id, sourceFilePath, targetFilePath, importStatement, resolved | — |
| `semanticEdges`（NopCodeSemanticEdge） | id, sourceSymbolId, targetSymbolId, directed, relationType, confidence, confidenceScore, rationale, extractorId, provenance | extData |
| `routes`（派生） | httpMethod, routePath, handlerSymbolId, handlerQualifiedName | — |
| `flows`（NopCodeFlow） | id, name, entryPointId, depth, symbolCount, fileSpread, externalScore, securityScore, testGap, depthScore, overallScore | — |
| `dataFlows`（NopCodeDataFlow，依赖模型扩展） | id, enclosingSymbolId, varName, defSiteKind, defSymbolId, defLine, defColumn, useSymbolId, useLine, useColumn, flowKind, provenance | — |
| `unresolvedRefs`（NopCodeUnresolvedRef，依赖模型扩展） | id, fromSymbolId, referenceName, referenceKind, line, column, candidates, status, resolvedTargetId | attemptCount, lastAttemptAt（运维字段） |

- `*` 标记字段依赖 `model-extensions-design.md` §3.2 落地；未落地前导出器跳过（白名单按能力集裁剪，不导出恒 null 列）。
- `**` `NopCodeCall.confidence` 依赖 `model-extensions-design.md` §3.2b 落地；落地前该字段不出现在导出物中。
- `‡` ORM 持久化的是 `superTypeId`/`annotationTypeId`（qualified name 在落库时已解析为符号 ID，`CodeIndexService.java:2084-2100`）；`superTypeQualifiedName`/`annotationTypeQualifiedName` 由导出器经 symbols 集合 join 派生（与 `routes.handlerQualifiedName` 同一模式），并保证 join 可空降级（目标符号被删除时输出 null）。
- `collections` 参数校验：未知集合名**报错**（列出合法集合名），不做静默忽略；集合名即契约，新增集合 = 新增枚举值。
- **`routes` 是派生集合**：无独立 ORM 实体，路由以 `symbols[kind=ROUTE].extData` JSON 持久化（`CodeIndexService.java:2112-2134` 的写入路径）。导出器解析该 extData 产出 httpMethod/routePath/handlerSymbolId，handlerQualifiedName 由符号表 join 补齐。extData 结构变化 = 导出器适配点，在实现时以专用解析函数隔离。
- `flows` 的路径成员（`NopCodeFlowMembership`）默认不导出；`pathNodeIds` 可由 memberships 按 flowId 重算。

### 3.4 实现归属

- 导出器 `ICodeIndexExporter` 归 `nop-code-service/.../graph/`（与 `GraphWikiExporter` 同层），输入为 DAO 查询流而非查询期内存图——**导出读 DB，不读 `CodeRelationGraph`**，从而不受 50 万边缓存口径约束，也与集群无状态定位一致。
- GraphQL 暴露在 `NopCodeIndexBizModel`；集合行读取用流式 DAO 遍历 + NDJSON 逐行写，避免全量驻留内存。
- `GraphExporter`（nop-graph）保持不变——它服务图拓扑导出场景，本设计不叠加。

### 3.5 版本与兼容

- `formatVersion` 单调整递增；加字段 = 向后兼容（不升版本）；删/改字段语义 = 升版本并在 `manifest`/文档登记迁移说明。
- 集合名与字段名即公开契约，改名视为破坏性变更（升版本）。

---

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|------|---------|
| 按代码模块/目录导出 | 跨模块边被切断，导出物不自含；模块视图可由 consumers 自行按 filePath 过滤 |
| 直接序列化 ORM 实体（Jackson 全字段） | 导出实体内部 ID、位标志 modifiers、raw 中间串——无用字段泄漏成公开契约，日后想删即破坏性变更 |
| 复用 `GraphExporter` 加格式 | 其输入是 `IGraph` 查询期投影，天然丢符号属性/未解析引用/数据流，且受边缓存上限约束 |
| 单一巨型 JSON 永远单文件 | 大索引（数十万符号）单文件不可流式消费；NDJSON split 档解决 |
| 导出写 projectPath 下 | 与既有裁定冲突（产物触发重建循环风险）；写 artifact 目录 |
| CSV/Parquet 等格式 | 第一契约消费者是图工具与 AI 代理，JSON/NDJSON 足够；新格式待真实用例 |

---

## 五、与已有设计的关系

| 主题 | 文档 | 关系 |
|------|------|------|
| 新增实体/字段来源 | `model-extensions-design.md` | usages 新 kind、dataFlows、unresolvedRefs 集合依赖其落地 |
| 图拓扑导出 | `graph-analysis-design.md` | 互补：它导图拓扑，本设计导全量分析快照 |
| Wiki 导出 | `graph-discovery-and-export-design.md` §3.3 | 并行能力，互不替代 |
| 查询归属 | `query-api-design.md` | `exportIndex` 挂 `NopCodeIndex` 聚合根 |
| 重建触发 | `graph-discovery-and-export-design.md` §3.4 | 产物不写 projectPath 的裁定沿用 |
