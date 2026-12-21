# nop-code 索引导出设计（整体 JSON / NDJSON 导出）

**范围**：`nop-code-service`（`ICodeIndexService` + `CodeIndexService` + GraphQL BizModel）、`nop-code-api`（导出 DTO/参数）
**状态**：已实现（导出侧：`CodeIndexExporter` + `NopCodeIndex__exportIndex`；导入为后续能力）
**灵感来源**：codegraph 的 per-query `--json` 惯例；本设计在其上补"整索引一键导出/再导入"能力

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **按实体集合（collection）导出，不按代码模块切分**：分析对象是跨文件引用图，按模块切会把边切成悬空引用。顶层结构 = 元信息 + 13 个集合（`stats` 不属于导出体，只在 `ExportResultDTO`，见 3.1）。
2. **两档物理形态**：默认单 JSON 文件；`split=true` 时每集合一个 NDJSON 文件（逐行写、逐行消费），大索引用。
3. **导出字段走显式白名单**，不直接序列化 ORM 实体——天然保证"无无用字段"；`rawReturnType/rawFieldType/sourceCode` 等解析中间产物默认剔除，`debug=true` 才带（只有 `files`/`symbols` 两集合有 debug 字段，见 3.3）。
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
  debug: Boolean = false     # true → 附带解析中间字段（仅 files/symbols）
  includeSemanticEdges: Boolean = true   # false → 跳过语义边（含 LLM 成本重放顾虑时）
}
ExportResultDTO {
  formatVersion: Int         # 由 ICodeIndexExporter.FORMAT_VERSION 填充（唯一权威，见 3.5）
  indexId: String
  singleJson: String         # split=false 时填充
  artifactDir: String        # split=true 时填充：<artifactRoot>/<indexId>-<epochMillis>
  stats: ExportStatsDTO      # totalMs 恒填；rowCount/files 仅 split 模式
}
```

- 鉴权：`NopCodeIndex:query`（读操作）。
- 语义边含 LLM 提取结果，属可再生产物，故给 `includeSemanticEdges` 开关而非集合级开关（避免开关爆炸）。该开关为 false 时，即使请求了 `semanticEdges`，单 JSON 根与 manifest 中都不出现 `semanticEdges` 键（不是空数组）。
- `artifactDir` 是实际 artifact 目录的字符串路径：`<artifactRoot>/<indexId>-<epochMillis>`（`artifactRoot` 取配置 `nop.code.export.artifact-root`；配置为相对路径时返回相对路径）。时间戳只允许出现在目录名，绝不进入 payload 或 manifest。
- `ExportStatsDTO`：`totalMs` 恒填（导出耗时）；`rowCount`（集合名 → 行数）与 `files`（集合名 → 文件名）只在 `split=true` 时由写 manifest 的过程填充，单 JSON 模式为空 map。
- **确定性**：同一 indexId 的两次导出（无增量变更）内容字节级可比对。集合内排序键（升序）：
  - `files`：`filePath`，次序键 `id`
  - `symbols`：`qualifiedName`，次序键 `id`
  - `dependencies`：`sourceFilePath`，次序键 `id`
  - `resourceDependencies`：`fromPath`，次序键 `id`
  - `routes`：`qualifiedName`（派生集合，无次序键）
  - `calls`/`inheritances`/`annotationUsages`/`usages`/`semanticEdges`/`flows`/`dataFlows`/`unresolvedRefs`：`id`

  单 JSON 的 payload 与 split 的 `manifest.json`/NDJSON 内容均可逐字节比较；artifact 目录名含时间戳，不参与内容比较。

### 3.2 顶层结构（单 JSON）与 split artifact

单 JSON 根（`split=false`，`ExportResultDTO.singleJson`）：

```json
{
  "format": "nop-code-export", "formatVersion": 1,
  "indexId": "...",
  "files":       [ ... ], "symbols": [ ... ], "calls": [ ... ],
  "inheritances":[ ... ], "annotationUsages": [ ... ], "usages": [ ... ],
  "dependencies":[ ... ], "semanticEdges": [ ... ], "routes": [ ... ],
  "flows":       [ ... ], "dataFlows": [ ... ], "unresolvedRefs": [ ... ],
  "resourceDependencies": [ ... ]
}
```

- 根键集恰为 `{format, formatVersion, indexId}` ∪ 请求的集合名；`format` 恒为 `"nop-code-export"`，`formatVersion` 取自 `ICodeIndexExporter.FORMAT_VERSION`，`indexId` 原样回显。
- 集合按规范顺序输出（`files, symbols, calls, inheritances, annotationUsages, usages, dependencies, semanticEdges, routes, flows, dataFlows, unresolvedRefs, resourceDependencies`），与请求顺序无关；被请求的空集合输出 `[]`。
- 根中不输出 `projectRoot`、`exportedAt`、`stats`（`stats` 只属于 `ExportResultDTO`，见 3.1）：同一 indexId 的两次导出必须字节级一致，payload 不含任何时间戳。

split（`split=true`）：artifact 目录下 `manifest.json` + 每集合 `<collection>.ndjson`。

```json
{
  "format": "nop-code-export", "formatVersion": 1,
  "indexId": "...",
  "collections": {
    "files":   {"file": "files.ndjson",   "rows": 6},
    "symbols": {"file": "symbols.ndjson", "rows": 42}
  }
}
```

- `manifest.json` 顶层键集恰为 `{format, formatVersion, indexId, collections}`；`collections` 键集 = 导出的集合集，每个值恰为 `{file, rows}`。
- 每集合一个 UTF-8 NDJSON 文件：每个非空行是一个 JSON 对象，每行以 LF（`\n`）结尾，无 header/footer、无空行；文件行数 = manifest 的 `rows`。零行集合仍写出空文件（`rows: 0`）。
- manifest 不含 `stats`、`totalMs` 或任何时间戳；`stats` 只出现在 `ExportResultDTO`。

### 3.3 字段白名单（核心契约）

> 原则：**下游消费者可稳定依赖的字段才导出**。每集合列出导出字段；未列出即不导出。
> 白名单逐列锚定 `nop-code/model/nop-code.orm.xml` 的真实实体列（该 ORM 是导出读取的唯一事实源）。
> 每行是 `LinkedHashMap`：列出的键恒存在，值可为 null（join 派生列在目标缺失时为 null）。

| 集合（实体） | 导出字段 | `debug=true` 追加 |
|------|---------|----------------------|
| `files`（NopCodeFile） | id, filePath, language, lineCount, fileHash, packageName | sourceCode, imports, lastModified, fileSize |
| `symbols`（NopCodeSymbol） | id, symbolId, indexId, symbolKey, keyVersion, kind, name, qualifiedName, accessModifier, deprecated, documentation, line, column, endLine, endColumn, parentId, declaringSymbolId, superClassName, signature, returnType, fieldType, filePath, language, isExported*, isAsync*, typeParameters*, usageCount* | modifiers, rawReturnType, rawFieldType, extData |
| `calls`（NopCodeCall） | id, callerId, calleeId, fileId, line, column, callType, provenance, confidence** | — |
| `inheritances`（NopCodeInheritance） | id, subTypeId, superTypeId, superTypeQualifiedName‡, relationType, provenance | — |
| `annotationUsages`（NopCodeAnnotationUsage） | id, annotationTypeId, annotationTypeQualifiedName‡, annotatedSymbolId, attributes, line, column, provenance | — |
| `usages`（NopCodeUsage） | id, kind, symbolId, fileId, enclosingSymbolId, line, column, provenance | — |
| `dependencies`（NopCodeDependency） | id, sourceFilePath, targetFilePath, importStatement, resolved | — |
| `resourceDependencies`（NopResourceDependency） | id, fromPath, toPath, edgeType, deltaLayer, layerPriority, moduleId, resolved, heuristic, extractorId | — |
| `semanticEdges`（NopCodeSemanticEdge） | id, sourceSymbolId, targetSymbolId, directed, relationType, confidence, confidenceScore, rationale, extractorId, provenance | — |
| `routes`（派生） | httpMethod, routePath, handlerSymbolId, handlerQualifiedName | — |
| `flows`（NopCodeFlow） | id, name, entryPointId, depth, symbolCount, fileSpread, externalScore, securityScore, testGap, depthScore, overallScore | — |
| `dataFlows`（NopCodeDataFlow） | id, enclosingSymbolId, varName, defSiteKind, defSymbolId, defLine, defColumn, useSymbolId, useLine, useColumn, flowKind, provenance | — |
| `unresolvedRefs`（NopCodeUnresolvedRef） | id, fromSymbolId, referenceName, referenceKind, line, column, candidates, status, resolvedTargetId | — |

- `*` 能力裁剪字段：仅当实体生成该列/getter 时才导出；未生成时导出器跳过该键（不导出恒 null 列）。当前 `symbols.usageCount` 被裁剪：`_NopCodeSymbol` 未生成 `getUsageCount()`（`nop-code/model/nop-code.orm.xml` 中 `USAGE_COUNT` 声明 `notGenCode="true"`）。其余 `*` 字段（`isExported`/`isAsync`/`typeParameters`）已落地并导出。实体未来生成被裁剪列属加性变化，不升版本。
- `**` `NopCodeCall.confidence` 同按能力集裁剪：实体存在 getter 时导出。
- `‡` ORM 持久化的是 `superTypeId`/`annotationTypeId`（qualified name 在落库时已解析为符号 ID，`CodeIndexService.java:2084-2100`）；`superTypeQualifiedName`/`annotationTypeQualifiedName` 由导出器经 symbols 集合 join 派生（与 `routes.handlerQualifiedName` 同一模式），并保证 join 可空降级（目标符号被删除时输出 null）。
- `collections` 参数校验：未知集合名**报错**（`NopException`，错误码 `nop.err.code.export-unknown-collection`，消息携带 `collection=<未知名>`），不做静默忽略；集合名即契约，新增集合 = 新增枚举值。
- **`routes` 是派生集合**：无独立 ORM 实体，路由以 `symbols[kind=ROUTE].extData` JSON 持久化（`CodeIndexService.java:2112-2134` 的写入路径）。导出器解析该 extData 产出 httpMethod/routePath/handlerSymbolId，handlerQualifiedName 由符号表 join 补齐。extData 结构变化 = 导出器适配点，在实现时以专用解析函数隔离。
- `flows` 的路径成员（`NopCodeFlowMembership`）默认不导出；`pathNodeIds` 可由 memberships 按 flowId 重算。
- `debug=true` 只影响 `files` 与 `symbols`；其余集合在 debug 前后行键集相同。

### 3.4 实现归属

- 导出器 `ICodeIndexExporter` 归 `nop-code-service/.../graph/`（与 `GraphWikiExporter` 同层），实现为 `CodeIndexExporter`；输入为 DAO 查询而非查询期内存图——**导出读 DB，不读 `CodeRelationGraph`**，从而不受 50 万边缓存口径约束，也与集群无状态定位一致。
- GraphQL 暴露在 `NopCodeIndexBizModel`（`NopCodeIndex__exportIndex`）。
- **内存行为（如实声明）**：当前按集合加载，`loadEntities` 经 `findAllByQuery` 物化为 `List`，且在写任何输出之前把全部选中集合装入内存 map；峰值内存与选中集合的总行数成正比，不是流式读取。NDJSON 的**写出**是逐行的；流式读取/写出改造属 optimization candidate，不改变本文契约。
- `GraphExporter`（nop-graph）保持不变——它服务图拓扑导出场景，本设计不叠加。

### 3.5 版本与兼容

- **版本唯一权威**：`ICodeIndexExporter.FORMAT_VERSION`（当前为 1）。单 JSON 根的 `formatVersion`、split `manifest.json` 的 `formatVersion` 与 `ExportResultDTO.formatVersion` 三个面必须相等；exporter 总是用该常量覆盖 DTO 的字段默认字面量 1，DTO 默认值只是序列化兜底，不是第二权威。
- **兼容（不升版本）**：新增集合、新增字段、`*` 能力裁剪字段未来实际导出（例如实体生成 `usageCount`）。
- **破坏性变更（必须升版本）**：删除/改名/改类型/改语义的字段或集合、NDJSON 行格式变化、根或 manifest 形状变化。升版本时必须在本档登记迁移说明，并说明消费者如何识别旧版本。
- **消费者责任**：必须拒绝 `formatVersion` 高于自身支持版本的导出物；**producer 责任**：版本只升不降，同一版本号的语义不得改变。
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
