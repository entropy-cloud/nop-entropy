# nop-code — Code Indexing & Analysis Module

## 子模块职责

| Submodule | Responsibility |
|-----------|---------------|
| `nop-code-core` | Core models: `CodeSymbol`, `CodeFileAnalysisResult`, `SymbolTable`, `CallGraph`, `EdgeProvenance`. Interfaces: `ICodeFileAnalyzer`, `ILanguageAdapter`, `ISemanticEdgeExtractor`. |
| `nop-code-lang-java` | Java source analyzer using JavaParser + Symbol Solver. Contains hardcoded Spring route extraction (`[legacy]` — to be migrated out of core; the target is pluggable SPI-loaded framework patterns). |
| `nop-code-lang-python` | Python source analyzer. Import resolution via `PythonImportResolver`. |
| `nop-code-lang-typescript` | TypeScript/JavaScript source analyzer. Import resolution via `TypeScriptImportResolver`. |
| `nop-code-lang-go` | Go 语言解析（tree-sitter go blob + GoLanguageAdapter/GoCodeFileAnalyzer：函数/方法/struct/interface/别名/常量符号、嵌入继承、calls、imports） |
| `nop-code-lang-rust` | Rust 语言解析（tree-sitter rust blob + RustScanner + RustLanguageAdapter/RustCodeFileAnalyzer：函数/方法/struct/enum/trait/别名/常量符号、impl IMPLEMENTS 边、trait supertrait EXTENDS 边、calls、use 导入） |
| `nop-code-lang-csharp` | C# 语言解析（tree-sitter c-sharp blob + CSharpScanner + CSharpLanguageAdapter/CSharpCodeFileAnalyzer：类/接口/结构体/record/枚举/方法/属性/字段/常量符号、base_list 按容器分派继承边、calls、using 导入） |
| `nop-code-flow` | Flow detection: execution flows, dead-code detection, change analysis. Interfaces: `IFlowDetector`, `IChangeAnalyzer`, `IDeadCodeDetector`. Contains hardcoded Spring entry-point patterns (`[legacy]` — to be migrated out of core). |
| `nop-code-codegen` | 代码生成层。 |
| `nop-code-dao` | Generated ORM entities and DAO layer (from `nop-code.orm.xml`). |
| `nop-code-service` | Business logic. `CodeIndexService` (implements `ICodeIndexService`): full/incremental indexing, persistence, flow/graph orchestration. |
| `nop-code-cli` | Headless process entry: `NopApplication` bootstrap, global options and datasource resolution, stdout/stderr routing, exit-code mapping. |
| `nop-code-web` | Web/API layer. |
| `nop-code-app` | 应用打包层。 |
| `nop-code-api` | API DTOs: `IndexStatsDTO`, `CodeSearchResultDTO`, `DepGraphDTO`, etc. |
| `nop-code-meta` | Metadata: xmeta definitions, ORM model (`nop-code.orm.xml`), i18n resources, dict files. |

> 图分析能力（community detection/Leiden、critical-node scoring、impact analysis、graph diff、dependency cycles）不在本模块，而在**独立的顶层模块 `nop-graph/`**（`nop-graph-api` + `nop-graph-core`），见 `../01-repo-map/module-groups.md`。`nop-code` 的子模块清单中**没有** `nop-code-graph`。`nop-code` 通过 `io.nop.graph.api.IGraph` 抽象消费该库（`CodeCallGraph` 是适配器）。

## nop-code CLI（headless 进程入口）

`nop-code-cli` 是 headless 一次性进程入口与薄适配器：只拥有参数解析、路径与 indexId 校验、stdout/stderr 路由和退出码映射；能力来自 `ICodeIndexService`、`ICodeIndexExporter`、`GraphExporter` 与 `IResourceDependencyIndexService`，不解析源码、不建图、不改写导出结果。

命令族：

- `index`：建索引 / `--list` / `--stats` / `--delete`，四种模式恰好一种。
- `export`：整索引导出（`--split`、`--out` 等），原样复用 `ICodeIndexExporter`。
- `graph`：导出调用图（JSON / GraphML / Mermaid）。
- `symbol`：符号查询族，子命令 `find`、`get`、`outline`、`source`、`refs`、`type-hierarchy`、`call-hierarchy`。
- `resource-deps`：对已有索引构建并持久化资源依赖边（**写触发**，不是 `index` 的第五种模式；`index` 的四模式规则不因它改变）。

取得与运行：

```bash
./mvnw -pl nop-code/nop-code-cli -am package
java -jar nop-code/nop-code-cli/target/nop-code.jar [global options] <command>
```

全局选项：`--db`、`--data-dir`、`--artifact-root`、`--stacktrace`。缺省是 H2 文件库（`~/.nop-code/db`）；`mem` 只用于一次性流水或测试。完整取值域与数据源规则以 AI 开发记录区的 nop-code CLI 设计 §3.2 为准（纯文本引用，不直链）。

输出与退出码：成功命令的 stdout 恰好一个载荷文档 + 换行；`--help` / `--version` 向 stdout 输出文本；stderr 只放诊断。退出码 `0` 成功 / `1` 执行失败 / `2` 用法或输入错误（`130` 是 JVM 对 SIGINT 的缺省行为，不由 CLI 定义）。

最小示例：

```bash
java -jar nop-code/nop-code-cli/target/nop-code.jar index --project /path/to/project --index-id demo
java -jar nop-code/nop-code-cli/target/nop-code.jar export --index-id demo --collections symbols,calls
java -jar nop-code/nop-code-cli/target/nop-code.jar symbol find --index-id demo --query User
```

完整命令、选项与载荷表以 AI 开发记录区的 nop-code CLI 设计 §3.3 / §3.4 为准（纯文本引用，不直链）；导出格式契约见本页「整索引导出契约」节，其 owner design 是 AI 开发记录区的 index-export 设计（docs-for-ai 边界规则不直链）。

## 核心 API 清单

### ICodeIndexService (main service interface)

Located in `nop-code-service`. Key methods:

| Method | Type | Description |
|--------|------|-------------|
| `indexDirectory` | Mutation | Full index of a VFS directory |
| `indexFile` | Mutation | Index a single file |
| `triggerIncrementalIndex` | Mutation | Detect changes and re-index modified files |
| `deleteIndex` | Mutation | Delete an index and all associated entities (including the `NopCodeSymbolAlias` identity registry, which has no relation cascade) |
| `getFiles`, `getFile`, `getFileSourceCode` | Query | File-level queries |
| `getFileSymbols`, `getFileTypes`, `getFileOutline` | Query | Symbol-level queries |
| `findSymbols`, `findSymbolsPage`, `getSymbolById` | Query | Symbol search |
| `findReferencedBy`, `getSymbolSourceCode` | Query | Reference & source queries |
| `getTypeHierarchy`, `getCallHierarchy` | Query | Hierarchy traversal |
| `detectCommunities`, `getCriticalNodes` | Query | Graph analysis |
| `getImpactAnalysis`, `exportGraph`, `diffGraph` | Query | Impact & diff |
| `exportIndex` | Query | Whole-index export (13 collections, whitelist fields, single JSON or NDJSON split; determinism byte-equal per indexId, no timestamps in payload, `debug=true` for raw/modifiers/extData/sourceCode, split artifact root `nop.code.export.artifact-root`, single-JSON size cap `nop.code.export.single-json-max-bytes`) |
| `getUnresolvedRefs` | Query | Unresolved references (PENDING/RESOLVED/DROPPED + `refTablePopulated` flag; retry `nop.code.unresolved.max-retry|3`, backfilled on next incremental) |
| `getDataFlows` (NopCodeSymbol) | Query | Intra-procedural def-use chains (endpoints anchored at varName+line/column; symbol ids only when resolvable) |
| `getDeps`, `getReverseDeps`, `findCycles` | Query | Dependency analysis |
| `detectFlows`, `listFlows`, `getFlow` | Query/Mutation | Execution flow |
| `analyzeChanges`, `detectDeadCode` | Query | Change & dead code |
| `searchCode` | Query | Full-text/vector/hybrid search (`searchType`: `TEXT`/`VECTOR`/`HYBRID` via `ISearchEngine` — engine path with Lucene when deployed, default in `nop-code-app`; DB-LIKE fallback otherwise; legacy values normalize to engine TEXT; `VECTOR`/`HYBRID` need an `ITextEmbedding` implementation on the classpath for the vector leg) |

> **访问控制（N6.5）**：`ICodeIndexService` 全部公共入口经 `IndexAccessPolicy` SPI 检查（读/写两类检查点，默认 Permissive 零行为变化）；per-index 本地路径白名单（`getAllowedLocalRoot`）与私有仓库凭据解析（`GitCredentialResolver`，env 通道零泄漏）由部署方注入策略对接租户系统。action-auth 资源树不受影响。

### Key BizModels

- **NopCodeIndexBizModel** (`@BizModel("NopCodeIndex")`) — exposes `ICodeIndexService` as GraphQL/REST via `@BizQuery`/`@BizMutation`. Mutations require the `admin` role (`@Auth(roles = "admin")`); reads are authorized through action-auth resource permissions (`NopCodeIndex:query` etc., see `nop-code/nop-code-web/src/main/resources/_vfs/nop/code/auth/nop-code.action-auth.xml`).
- **NopCodeSymbolBizModel** — symbol-specific CRUD and queries.

## API 暴露策略

**nop-code 通过 GraphQL（BizModel）统一暴露 API，不引入 MCP 协议。**

原因：
1. Nop 平台的 BizModel + `IGraphQLEngine` 已是通用 API 暴露层，天然支持所有 AI 客户端（Claude Code、Cursor、Codex、OpenCode 等）通过 GraphQL 查询消费数据。
2. GraphQL 支持嵌套查询（`@BizLoader`），单次请求可获取符号+源码+引用+层级的完整上下文，对 AI 代理的 token 效率优于 MCP 的扁平工具调用。
3. GraphQL 内置权限控制（`@Auth` 注解），MCP 无认证机制。
4. 新增 MCP Server 会引入不必要的协议适配层和运维复杂度。

AI 客户端通过标准 GraphQL 客户端库或 HTTP POST 直接调用 nop-code 的 GraphQL endpoint 即可。所有 38+ BizModel 方法均可通过 GraphQL 查询访问。参见 `02-core-guides/api-and-graphql.md`。

## 架构原则

nop-code 的目标定位是**集群式代码索引服务**（非单机本地工具）。下表中"现状"列说明哪些已落地、哪些是目标：

| 原则 | 含义 | 现状 |
|------|------|------|
| **存储形式由接口屏蔽** | `io.nop.graph.api.IGraph` 是存储抽象边界；`CallGraph`/`SymbolTable` 是内存结构，`CodeCallGraph` 是适配器。切换后端只需换 `IGraph` 实现 | ✅ 已落地（`IGraph` 在 `nop-graph-api`） |
| **通用图算法下沉** | 社区检测、中心性、BFS、导出等通用算法在顶层 `nop-graph/`；nop-code 通过 `IGraph` 消费 | ✅ 已落地 |
| **查询路径无状态** | 目标：查询不在 JVM 内存中全量重建图；全局算法结果索引期物化、查询期只读 | ⏳ 目标（当前用 `CodeCacheManager` 堆内缓存 + 全量 rebuild） |
| **利用数据库图能力** | 目标：评估 PostgreSQL 图索引（`ltree`/递归 CTE）或 Apache AGE；需先定生产 DB 与可移植性（参考应用当前 MySQL/H2）。全局算法无法由递归 CTE 求得 | ⏳ 待决策 |
| **框架适配不入核心** | 目标：框架模式经 SPI（`IEntryPointPatternProvider`）可插拔加载，DSL 为远期选项 | ⏳ 目标（当前 `JavaFileAnalyzer`/`FlowDetector` 含硬编码 Spring） |
| **索引构建可分布式** | 目标：索引构建作为批处理可并行/分片；每个 indexId 是独立隔离单元 | ⏳ 目标（当前单节点） |

## 实体关系

```
NopCodeIndex
 ├──< NopCodeFile (indexId)          [cascade delete]
 │     ├──< NopCodeSymbol (fileId)
 │     ├──< NopCodeUsage (fileId)
 │     └──< NopCodeCall (fileId)
 ├──< NopCodeSymbol (indexId)        [cascade delete]
 │     ├──< NopCodeUsage (symbolId)
 │     ├──< NopCodeAnnotationUsage (annotatedSymbolId)
 │     ├──< NopCodeFlow (entryPointId)
 │     ├──< NopCodeFlowMembership (symbolId)
 │     ├──< NopCodeCall (callerId / calleeId)
 │     └──< NopCodeInheritance (subTypeId / superTypeId)
 ├──< NopCodeDependency (indexId)    [cascade delete]
 ├──< NopCodeFlow (indexId)          [cascade delete]
 │     └──< NopCodeFlowMembership (flowId)
 ├──< NopCodeUsage (indexId)         [cascade delete]
 ├──< NopCodeCall (indexId)          [cascade delete]
 ├──< NopCodeInheritance (indexId)   [cascade delete]
 ├──< NopCodeAnnotationUsage (indexId) [cascade delete]
 ├──< NopCodeSemanticEdge (indexId)  [cascade delete]
 ├──< NopCodeUnresolvedRef (indexId) [cascade delete]
 ├──< NopCodeDataFlow (indexId)      [cascade delete]
 └──< NopCodeSymbolAlias (indexId)   [explicit delete in deleteIndex]
```

`NopCodeSymbolAlias` carries no ORM relation to `NopCodeIndex`, so it is not covered by relation cascades: `deleteIndex` names it explicitly in its delete chain, like the shard ledger.

Key relationship entities:
- **NopCodeCall** — method call edges (caller → callee)
- **NopCodeDependency** — file-level import dependencies (source → target file path)
- **NopCodeInheritance** — type hierarchy (extends/implements)
- **NopCodeSemanticEdge** — semantic relationships (similar, related, pattern-based)
- **NopCodeFlow / NopCodeFlowMembership** — execution flow tracking with criticality scores
- **NopCodeUsage** — unified reference tracking (CALL, ANNOTATES, EXTENDS, IMPLEMENTS, IMPORTS, READ, WRITE, TYPE_REFERENCE, TYPE_OF, INSTANTIATES, OVERRIDES, TESTED_BY, REFERENCES). Note: 持久化派生面（2026-12 起）：CALL / ANNOTATES / EXTENDS / IMPLEMENTS / TESTED_BY / **TYPE_OF / INSTANTIATES**（经调用边 metadata.referenceKind 覆盖）/ **RETURNS / OVERRIDES**（Java/TS 适配器 `CodeUsage` 直产，Java @Override 为确定性信号、TS 无类型信息时不产 OVERRIDES）+ 重解析回填的 REFERENCES 等；TYPE_REFERENCE/READ/WRITE/IMPORTS 尚无直接生产者（IMPORTS 落在文件级 `NopCodeDependency`）。RETURNS/NAVIGATES 已入 `code/reference_kind` 字典（140/150）；NAVIGATES 无生产者（待框架 SPI）。
- **NopCodeAnnotationUsage** — annotation usage on symbols

## 配置项说明

| Config | Description |
|--------|-------------|
| `allowedLocalRoot` | Restricts local filesystem paths that can be indexed. Set via `setAllowedLocalRoot()`. Must be configured to prevent path traversal. |
| `ISearchEngine` | Injectable search backend. When present, symbols are synced for full-text search. Optional. |
| `IFlowDetector` | Injectable execution flow detection strategy. Required for `detectFlows()`. |
| `IChangeAnalyzer` | Injectable change analysis strategy. Requires `IFlowDetector`. Used for git-based change impact. |
| `IDeadCodeDetector` | Injectable dead code detection strategy. Required for `detectDeadCode()`. |
| `IFingerprintStore` | Pluggable fingerprint storage for incremental indexing. Defaults to `OrmFingerprintStore`. |

## Dict Definitions

Dictionaries come from two sources (11 total under `nop-code-meta/src/main/resources/_vfs/dict/code/`):

**8 dicts defined in `nop-code/model/nop-code.orm.xml`** (materialized to `_vfs/dict/code/*.dict.yaml` by codegen):

- `code/symbol_kind` — CLASS, INTERFACE, ENUM, ANNOTATION_TYPE, METHOD, FUNCTION, FIELD, ROUTE, etc.
- `code/access_modifier` — PUBLIC, PROTECTED, PRIVATE, PACKAGE_PRIVATE, INTERNAL
- `code/reference_kind` — READ, WRITE, CALL, TYPE_REFERENCE, EXTENDS, IMPLEMENTS, ANNOTATES, IMPORTS, OVERRIDES, TYPE_OF, INSTANTIATES, TESTED_BY, REFERENCES, RETURNS, NAVIGATES（TYPE_OF 与 TYPE_REFERENCE label 已消歧：变量类型 / 类型引用）
- `code/index_status` — CREATED, INDEXING, READY, ERROR, COMPLETED, DETECTED
- `code/language` — JAVA, PYTHON, TYPESCRIPT, JAVASCRIPT, GO, RUST, CSHARP
- `code/call_type` — CONSTRUCTOR (+ free-text return types)
- `code/relation_type` — EXTENDS, IMPLEMENTS, MIXIN
- `code/semantic_relation_type` — SEMANTICALLY_SIMILAR_TO, CONCEPTUALLY_RELATED_TO, SOLVES_SAME_PROBLEM, etc.

**3 dicts defined only as standalone yaml** in `_vfs/dict/code/` (no `<dict>` definition in orm.xml and no `dict=` column reference; present as dictionary resources only):

- `code/call_direction`
- `code/hierarchy_direction`
- `code/provenance` — AST_EXTRACTION, SYMBOL_SOLVER, HEURISTIC, FRAMEWORK_INFERENCE, MANUAL

## 符号身份（symbolKey / symbolId / registry）

符号的身份是**带版本的自然键**，不是存储 id；随机 UUID、图数据库 `elementId()` 都不承担身份。

- 键格式：`v1|language|kind|declaringTypeFqn|memberName|erasedParamTypes|occurrenceOrdinal`，字段长度前缀拼接，可无歧义解析（`io.nop.code.core.identity.SymbolKey`/`SymbolKeyBuilder`）。
- 初始 id：`symbolId = sha256(indexId + ":" + symbolKey)[:36]`（`SymbolIds`），落在既有 `codeId` 36 字符域内。`indexId` 由规范化项目路径确定性派生，同一项目重建不变。
- 唯一性由 `UK_NOP_CODE_SYMBOL_KEY(indexId, symbolKey)` 保证，不由 hash 保证；`qualifiedName` 只是展示/查询列，且明确不唯一（重载构造器会共享 `Type.Type`）。
- `NopCodeSymbol.symbolKey`/`symbolKeyVersion`/`legacyId`：旧 UUID 行在迁移时写入 `legacyId`，并通过 `NopCodeSymbolAlias` 转发到新键。
- registry：`NopCodeSymbolAlias(indexId, oldKey, newKey, reason, status, validFrom, validTo, deletedAt, deleteReason)`；`reason ∈ RENAME/MOVE/MERGE/SPLIT/DELETE/REVIVE/MIGRATION`，`status ∈ ACTIVE/PENDING/CONFLICT/REVIVED/INVALID`。同一 `oldKey` 指向多个 `newKey` 是冲突，解析 fail-loud 并进人工队列（`SymbolIdentityRegistry`/`SymbolAliasGraph`）。
- 复活窗口默认 30 天：窗口内同键重现复用原 `symbolId`；窗口外提升 `occurrenceOrdinal` 得到新身份并保留谱系。
- 派生实体（call/usage/inheritance/annotation/flow/unresolved/semantic edge）的 id 由 `EdgeKey`（`v1|edgeKind|fromSymbolKey|toSymbolKey|occurrenceOrdinal`）确定性派生，在持久化唯一入口 `saveFileResultInSession` 由 `SymbolIdentityNormalizer` 统一改写。
- 导出契约：`symbols` 行包含 `symbolId`、`indexId`、`symbolKey`、`keyVersion`；消费者只读字段，不解析 id 内部结构。CLI 与 GraphQL 服务共用同一 `ICodeIndexExporter`，不各自生成 id。
- 设计权威：符号身份设计档（开发记录区；按 docs-for-ai 边界规则不在本页链接）。

## Field Name Mapping (CodeIndexService)

The `ExecutionFlow` domain model and `NopCodeFlow` ORM entity use different field names:

| ExecutionFlow (domain) | NopCodeFlow (entity) | Notes |
|------------------------|---------------------|-------|
| `criticality` | `overallScore` | Criticality score stored as overall score |
| `entryPointSymbolId` | `entryPointId` | Entry point FK uses shorter name |

See `entityToExecutionFlow()` and `persistFlows()` in `CodeIndexService` for the bidirectional mapping.

## NopCodeUsage Unique Key Evaluation

Unique key: `uk_usage_unique(indexId, symbolId, fileId, kind, line, column)`.

The `column` column is nullable (`mandatory` not set, defaults to nullable). In standard SQL, NULL ≠ NULL, so two rows with identical values but both having `column = NULL` would **not** violate the unique constraint. In practice, the Java analyzer always sets `column` from `expr.getRange()`, which may be absent for some AST nodes. To guarantee deduplication, application-level dedup is applied via deterministic ID generation (SHA-256 hash of indexId + kind + callerId + fileId + line).

## 变更分析 / 增量索引契约（/010/011）

- **`analyzeChanges` 的工作目录**：`NopCodeIndex.rootPath` 以 vfs 形态（`file:/abs/path`）持久化；`analyzeChanges` 在交给 `ChangeAnalyzer` 之前剥去 `file:` 前缀（Windows 下并还原 `C:/...`），使 git 进程以本地绝对路径为工作目录。git 失败不再静默折叠为「无变更」——工作目录不存在/非目录、非零退出、IOException 均使 `ChangeAnalysisResult.isTruncated()==true`。
- **增量索引失败文件语义**：`triggerIncrementalIndex` 先对全部 changed 文件做分析、再删除并写回；无法分析的文件（无 analyzer / 资源缺失 / 分析抛异常 / 分析返回 null）不删除旧记录、不写新指纹（旧 `NopCodeFile` 指纹行保留），因此下一次增量会重新检出并重试。返回值为**成功持久化**的文件数；失败以 WARN 可观测。
- **文件记录删除的索引作用域**：`deleteFileRecords` 删除 `NopCodeDependency` 时同时按 `indexId` 过滤——同一仓库/文件路径被多个索引覆盖时，删除某一索引不会波及另一索引的依赖边（call/symbol/usage 经 `generateFileId(indexId, path)` 生成 ID，天然具备索引作用域）。
- **失败文件与本轮重分析文件的关系**：N3.1-s 依赖边快照/重绑作用域限于「成功重分析文件 ∪ 已删除文件」；失败文件的符号与边保留原状，不纳入重建集合。

## 图分析并发与资源契约

本节是 nop-code 图指标物化与自愈、社区检测守卫、Leiden 超时消费面、图查询有界物化与索引输入面包络的规范声明（图分析算法本体在独立顶层模块 `nop-graph/`，见节首说明）。裁定权威 = AI 开发记录区 concurrency 设计集 leiden-timeout-envelope-and-code-graph-self-heal-singleflight-guard-contract.md 与 graph-query-bounded-materialization-and-analyzer-input-envelope-contract.md（按文档边界规则此处不直接链接）；实现锚点见 `../04-reference/source-anchors.md` 的 `CODEGRAPH-CC-001`、`LEIDEN-CC-001`、`CODEINDEX-CC-001` 与 `CODEINDEX-CC-002`（LeidenDetector 本体在 nop-graph，无独立 owner doc——缺口声明随 R-G 治理，形态同 `nop-duckdb.md` Betweenness 段）。

**社区检测节点规模守卫（skip-and-degrade）**：`CodeGraphService.runCommunityDetection` 本体内守卫，常量 `MAX_NODES_FOR_COMMUNITY_DETECTION = 10000`（包内可见**单源**——`GraphMetricMaterializer` 引用同一常量，禁第二常量漂移源；编译期常量非配置键，配置化为候选未实施）。节点数超限时 WARN 并返回**空 CommunityResult**——与 <2 节点短路分支同形（空社区集、totalCommunities=0、"LEIDEN" 字面量），detectCommunities 兜底、getKnowledgeGaps、exportGraph 社区视图、diffGraph target 侧 4 个调用面一处封死。`GraphMetricMaterializer.detectCommunities` 同守卫：超限返回 null → COMMUNITY/COMMUNITY_INFO 行缺失、GRAPH_SUMMARY 无算法字段，读路径经既有 assemble→null→内存兜底链降级；守卫只降级社区族，BETWEENNESS/PAGE_RANK/HUB/ENTRY_POINT 族不受影响（BETWEENNESS 另有同族 10⁴ 守卫）。`diffGraph` 双侧对称早退：baseline 或 target 任一侧符号表超限 → WARN + 空 `GraphDiffDTO`（空 diff 形态：DTO 集合字段为未初始化 null，语义即「无 diff 上报」）。**生产行为声明**：超限图不再计算 Leiden（此前照常计算、60s 超时仅兜挂死不兜内存峰值），现行为空结果 + WARN 可观测；消费方补救路径 = 缩减节点集。

**Leiden 超时包络（消费面契约）**：Leiden 超时由 `LeidenConfig.timeoutMs` 承载（nop-graph-api 既有字段，缺省 30000ms，无新增配置键）；本模块生产调用显式 `setTimeoutMs(60000)`（内存兜底计算与 materializer 同值）。`timeoutMs <= 0` = 同步直跑（调用方显式传参面）。**语义边界**：底层 CWTS Leiden 计算不可中断，超时仅为放弃等待 + 既有 LabelPropagation 降级——放弃后计算在后台一次性 daemon 工作线程（`nop-graph-leiden-` 前缀命名，与 Betweenness 设施同纪律、独立实例不共享）继续至自然结束（不阻塞 JVM 退出、无线程池驻留、按名可辨识），放弃后计算自身的失败不再上报。超时路径 WARN（`nop.graph.leiden-timeout` 结构化标签，含放弃等待时长与节点规模）。**降级结果的可观测标签维持既有行为**：`algorithmUsed` 恒为 "LEIDEN" 字面量（detect 出口无条件以该字面量重建结果）——「超时降级后仍报 LEIDEN」为登记在案的既有行为，标签透传如需变更属可观测行为面，须先评估 GraphQL DTO 与 GRAPH_SUMMARY 持久值消费方。两处显式修正点（相对旧实现的语义收窄）：任务体 Error（如 OOM）不再被吞入降级路径而是原样逃逸；等待线程被中断时恢复中断标志 + 取消任务 + 上抛（终点仍为既有降级）。包络范围仅 `findClustering`（图转换与 cohesion 计算在调用线程）。

**图指标物化单飞 + 失败退避（materialize 收口门）**：`GraphMetricMaterializer.materialize` 是全部自愈/触发面的**唯一收口**——6 个触发点全部经该入口，门在此一处封死、各触发点调用面零改动。单飞形态 = per-index `tryLock` 非阻塞试探 + skip-and-degrade：同索引物化进行中时，后到触发**立即返回**（结构化 WARN `nop.code.graph-metrics-skip:indexId=...,reason=in-progress`，非静默跳过）——赢家正在计算的正是输家想要的结果，输家读路径经既有内存兜底/陈旧返回降级；非阻塞试探结构上无等待环，`ShardBuildCoordinator` 事务内调用兼容（其直接 new 装配形态不受影响），`triggerFullIndex` 物化成功语义零变化。失败退避：门内计算体异常出体时记录 per-index 冷却截止时刻并原样重抛（调用方 catch 链不变，首因可观测不变）；冷却窗缺省 **30000ms**（实例字段 + 包内可见 setter——materializer 为 direct-new 装配非 IoC bean；与 `nop.code.rebuild.debounce-millis` 家族同值非同源），窗内后续触发跳过（WARN `reason=cooldown-active`）不重试计算体；**冷却只作用于失败路径**——计算体成功即清除该索引失败记录，正常重建永不被历史失败窗口压制。

**6 触发点与逐点降级语义**：detectCommunities、getGraphAnalysis、ensureMaterializedForGraphMetrics（getSurprisingConnections / getExplorationQuestions / exportGraphWiki 三入口共用）、getCriticalNodes、`materializeGraphMetrics`（biz 面 `triggerFullIndex` 直通）、ShardBuildCoordinator 发布路径——全经 materialize 收口。门竞争失败（skip）后的消费面降级：detectCommunities / getGraphAnalysis / getCriticalNodes → 物化行缺失 → assemble null → 内存计算兜底（受上述规模守卫约束）；ensureMaterializedForGraphMetrics → 读空/陈旧行走三个分析器既有降级流（与物化失败同链）。

**图查询有界物化契约（公开图查询三动作 + metric family 读路径）**：`CodeRelationGraphLoader` 四表（calls→inheritance→annotation→semantic）分批加载，累计边数达总量上界 `DEFAULT_MAX_TOTAL_EDGES = 50000` 即停止拉取后续批次（BATCH_SIZE 仅分页粒度非上界）；截断按固定表序先到先得——超限时 SEMANTIC/ANNOTATION family 系统性最先丢弃（缺失型降级非错值：SIMILAR_RELATION 惊喜加分候选随之减少，同族 ANNOTATION 面同理）；截断置被动截断标志 `CodeRelationGraph.isTruncated()` + 结构化 WARN `nop.code.relation-graph-truncated:indexId/cap/edges`（非静默丢边）。上界为实例字段 + 包内可见 setter 注入缝（loader 为 direct-new 装配非 IoC bean，生产缺省 = 编译期常量）；公开静态 3 参 `load` 门面保留原签名委托同一实例加载路径——三个公开查询动作（getSurprisingConnections/getExplorationQuestions/exportGraphWiki）调用点零 diff，且单飞门 skip 路径 loader.load 无条件执行故上界同样生效（不经 loader 的缓存/内存兜底链由守卫 sink + 缓存上界承载——三防线分工：编排面 = materialize 单飞门、兜底面 = 守卫 sink + 缓存上界、内容面 = 本契约的 loader 上界 + finder 行上限）。`GraphMetricStore.findByMetric` 为全部 7 个 family 读 finder（loadCommunities/loadScores/loadHubs/loadCommunityInfo/loadSummary/loadEntryPoints/loadBetweenness）的共享根，显式行数上限 `DEFAULT_MAX_ROWS_PER_METRIC_FAMILY = 10000`（同族分立常量对齐 BETWEENNESS_MAX_NODES 惯例，下游禁发明第二常量）；`hasMaterialized`/`hasRequiredFamilies` 为 setLimit(1) 存在性检查独立通路不受影响——**截断 = 部分行返回，不触发自愈重算**（与 COMMUNITY 零行缺失 → assemble null → 内存兜底是两条不同降级链）。rank 序 family（ENTRY_POINT/BETWEENNESS）与 HUB 把排序下推到查询（rankNo 升序 / score 降序——HUB 行 score 即 totalDegree），截断保留 top-rank/top-degree 行（materializer 恒写 rankNo，null 哨兵仅为防御性兜底）；PAGE_RANK 主链无读消费方，其截断仅 WARN 可观测兜底；截断发生即 `warnIfCapped` 结构化 WARN（family/indexId，对齐 CodeQueryService 既有范式）。COMMUNITY/COMMUNITY_INFO/BETWEENNESS/GRAPH_SUMMARY 四 family 行数被物化侧守卫自然约束在上界内，查询侧上限为纵深防御。**生产行为声明**：超大索引（累计边数 > 50000 或 family 行数 > 10⁴）的公开图查询从每请求全量物化/全量返回变为上界截断——返回基于部分数据的有界结果，WARN + 标志可观测；合法大索引消费方补救路径 = 缩小索引范围/分域索引；上界为编译期常量非配置键（配置化为候选未实施）。

**索引输入包络契约（目录批量索引面）**：`ProjectAnalyzer` 输入守卫已激活——单文件超 `DEFAULT_MAX_FILE_SIZE_BYTES = 1MB` 在读取前跳过（WARN `nop.code.input-file-skipped-oversized:path/size/max`，与无 analyzer 注册的静默 continue 分支显式区分）；已分析文件数达 `DEFAULT_MAX_FILE_COUNT = 50000` 停止遍历（WARN `nop.code.input-file-count-capped:analyzed/max/context`）；两者置被动标志 `ProjectAnalysisResult.isTruncated()`——结果集为部分数据（缺失型降级）。大小检查收敛于统一读取检查点，覆盖全部五个源码读取站点（两全量变体/增量重分析/显式文件清单/批处理 helper）；`DEFAULT_BATCH_SIZE` 符号注册分批通路无关零改动。**与单文件面分立**：`indexFile` 显式单文件输入维持既有 fail-fast（`ERR_CODE_SOURCE_CODE_TOO_LARGE`）——「显式单一输入 = fail-fast，目录批量扫描 = skip + WARN + 标志」为分立面契约；analyzer 守卫与触发面预检为两层纵深防御，语义分立互不替代。**触发面规模预检（admin 触发单点执法）**：`CodeIndexService.indexDirectory` 在 per-index 锁内、路径校验之后、分析与大事务之前做元数据级枚举（无内容读取，过滤口径与扫描一致），文件数超 `DEFAULT_MAX_INDEX_FILE_COUNT = 50000` 或累计字节超 `DEFAULT_MAX_INDEX_TOTAL_BYTES = 1GiB` 即 NopException fail-fast（`nop.err.code.index-file-count-exceeded` / `nop.err.code.index-total-bytes-exceeded`，param 含 indexId/path/实测值/上限）；biz 双入口（triggerFullIndex / indexDirectory）均委托 service 该入口，一处预检零双触发；阈值实例字段 + 包内 setter 注入缝，生产缺省 = 编译期常量；`allowedLocalRoot` 路径白名单为路径域守卫 ≠ 规模配额，两者并存不互替（部署包络若确认存在仓库白名单/配额前置层可复议判级，判级维持不变）。**sourceCode 驻留释放**：`persistInSession` 逐文件持久化（saveFileResultInSession——内容哈希/文件大小/CLOB 落库为生产链最后读取点）返回后即置 null，驻留窗口从「大事务全程」收缩为「单文件持久化间隔」，后续读路径经 DB、不依赖 GC；释放固定在消费侧持久化后——producer 侧释放会破坏 dormant 增量链指纹构建的内容哈希语义。Residual：单文件/增量/shard 持久化路径（persistSingleFileInSession 调用面）文件集天然有界，不在逐文件释放范围（显式登记）；流式分析变体保留但生产链不再使用（BatchQueue 仅缓冲符号注册节奏、分析结果全量累积——表述与实现一致）。**守门声明**：索引与分析链零 analyzer 实例缓存、零跨文件复用、零索引并行化。

**Residual（显式声明，非静默降级）**：

- **row5 有界陈旧性（triggerFullIndex 面）**：`triggerFullIndex` → `materializeGraphMetrics` 在门竞争下 skip 时，本次触发的重算不执行——陈旧指标保留至下一次索引变更（invalidate 删行后下一次读自愈重算）；与既有失败吞没语义同 blast radius。
- **row6 最终一致收敛界（shard 发布面）**：`ShardBuildCoordinator` 发布路径（completeShard → finalizeIfAllCompleted → materialize）在门被占用时 skip：发布事务原子性不变（status 翻转照常提交），「published ⇒ fully scored」在该竞争窗口退化为**最终一致**——收敛上界 = 在途物化的剩余时长；在途物化失败时 = 失败冷却窗 + 下一次读触发。发布侧 skip 可观测（`reason=in-progress` WARN）。ShardBuildCoordinator 内既有代码注释（published 即 fully scored）零改动，本条为准。

## 读路径/删除链/外部进程并发契约

裁定权威 = AI 开发记录区 concurrency 设计集 code-index-readpath-batch.md（按文档边界规则此处不直接链接）；实现锚点见 `../04-reference/source-anchors.md` 的 `CODEINDEX-RT-001`/`CODEINDEX-RT-002`/`CODEINDEX-RT-003`。

**git 调用统一经 GitProcessRunner 超时桥（F1）**：全部 git 外部进程调用（CodeIndexService.gitOutput / ClusterWorkspaceManager.gitWithCredential+gitOutput / ChangeAnalyzer.parseGitDiff）统一委托 `nop-code-core` `io.nop.code.core.util.GitProcessRunner`——watchdog（daemon ScheduledExecutorService，`destroyForcibly` after timeout）**先于管道读取布防**（读阶段阻塞不再绕过超时），异常路径 finally 收尸；run/runLines 返回 Result（output+exitCode+timedOut），异常翻译留在站点（#1 timedOut→`ERR_CODE_REBUILD_NOT_GIT_REPO`、#2/#3 既有 IllegalStateException 文案、#4 timedOut→truncated 不抛）；凭据仅经 extraEnv 环境通道（NOP_GIT_*，零命令行零日志零异常消息）。**新增 git 调用必须经本桥**，禁止在站点内联 ProcessBuilder+waitFor（读后 waitFor = F5 形态缺陷）。

**SymbolTable 并发契约（F3，CODEINDEX-RT-003）**：两索引 map 为 ConcurrentHashMap、`truncated` volatile——点读（getByQualifiedName/getById/size/isTruncated）与 findAllByQualifiedNamePrefix 无需外部同步（CHM 弱一致）；**判重必须用 `putIfAbsent(CodeSymbol)`**（get-then-add check-then-act 非原子，禁回退）；null qualifiedName/id 有守卫（CHM putIfAbsent(null,…) NPE）；**`getAll()` 保留 synchronized 防御快照为冻结契约**（WP-5 AR-155/158 强隔离，CHM 弱一致迭代不满足）。

**模型符号适配（WI4）**：SPI `INopModelAdapter`（nop-code-core adapter 包）+ `ModelAdapterRegistry`（按文件后缀路由，遍历集 = 组件模型注册集 ∪ 适配器声明集）。`CodeSymbolKind` 扩展 9 个模型 kind（RESOURCE/XDSL_VIEW/XDSL_BIZ/XDSL_META/ORM_ENTITY/ORM_FIELD/FLUX_PAGE/XLIB_TAG/BIZ_METHOD，值 101–109，kind 以 name() 持久化）。已落地适配器：xmeta（XDSL_META+FIELD）、xbiz（XDSL_BIZ+BIZ_METHOD；xbiz 未注册为组件模型，适配器经 DslModelParser 自加载——禁止为其添加全局组件注册）、orm.xml（ORM_ENTITY+ORM_FIELD，per-file 模型无合并重复）。适配器产出的符号 id 置空、parentId 填父 qualifiedName，落库方（`NopCodeModelSymbolStore`）按 sha256(indexId:filePath[:qualifiedName]) 前 36 位赋确定性 id（二次索引幂等）；合成 NopCodeFile 行 language="MODEL"，随 deleteIndex 既有清理自动 swept。view/page 适配与 biz-ref/orm-ref 类型化边分别属 WI6/WI5。

**资源依赖图查询面（WI3）**：`NopCodeResourceGraph__getResourceDeps/getReverseResourceDeps/getDeltaOverrides(indexId, path, limit)`——正向依赖（fromPath 命中，按 toPath 排序）/反向被依赖（toPath 命中，按 fromPath 排序）/Delta 覆盖（edgeType=DELTA_OVERRIDE 且 path 命中，按 layerPriority 排序）；limit 缺省 100、`limit<=0` fail-fast 抛 `nop.err.code.invalid-limit`（DAO 分页仅在 limit>0 时追加 LIMIT，0/负值会退化为无界全量返回）、硬上限 `nop.code.resource-index.query-limit`（缺省 1000）超限 fail-fast 抛 `nop.err.code.query-limit-exceeded` 不截断；`@Auth(roles="admin")`；不复用 exportGraph 截断通道。本包络为全部资源图查询出口（getResourceGraphPage/getResourceNodeDetail/getDeltaMatrix/findTracePath 的 k·maxHops/getTraceImpact 的 maxHops）的统一契约。

**知识缺口看板数据面（WI11）**：`NopCodeResourceGraph__getGraphGaps(indexId)` 返回结构化诚实信封：`unresolvedEdges`（resolved=false 边含 load-failure self-edge / unresolvable bizObjName / THIS_OBJ）/ `heuristicEdges`（heuristic=true 近似边）/ `summary`（各计数 + `provenComplete=false` 固定字段）。index 不存在 fail-fast `ERR_CODE_INDEX_NOT_FOUND`。两类列表与其他有界出口同包络：任一计数超 `nop.code.resource-index.query-limit` 即 fail-fast（summary 计数可全量，列表不无界返回）。外部消费方（UI/导出）不得省略 gaps 字段。coverage/precision gap 自动检测属 WI8 follow-up。

**图指纹 manifest（WI10）**：`NopCodeIndex` 新增 `graphFingerprint`（VARCHAR 64，resolved 边按 fromPath/toPath/edgeType/deltaLayer 四键排序后 sha256）与 `graphExtractors`（VARCHAR 500，`extractorId:version` 去重排序聚合）列；`ResourceDependencyIndexService` 索引末尾回写；`NopCodeResourceGraph__getGraphFingerprint(indexId)` 查询返回 `{fingerprint, extractors}`（index 不存在 fail-fast `ERR_CODE_INDEX_NOT_FOUND`）。漂移检测语义：同内容二次索引 fingerprint 稳定；边集变更 fingerprint 变化；删除边不重建 → fingerprint 变化。

**跨层影响分析（WI9）**：`NopCodeResourceGraph__getTraceImpact(indexId, path, direction, maxHops)`——`ImpactPropagator` 双向传播（ImpactConfig.maxDepth=maxHops、maxNodes=`nop.code.resource-index.max-impact-nodes` 缺省 10000）后按方向选择：边方向为 consumer→dependency，`down`（字段→页面找被影响者）= upstream 列表，`up` = downstream 列表；direction 非法值 fail-fast；riskLevel 为双向计算（DTO 附注）；maxHops≤0 或超硬上限 fail-fast；命中节点上限时响应带 `truncated=true` 标志（非静默截断）。

**全链路路径查询（WI8）**：`NopCodeResourceGraph__findTracePath(indexId, fromPath, toPath, k, maxHops)`——`ResourceGraphBuilder` 将 NopResourceDependency 行构建为 InMemoryGraph（resolved=false 信封边不入图；fragment 节点 `path#prop` 为合法节点并自动补 fragment→file 零权重隐式边衔接粒度）→ nop-graph `PathQueryExecutor.findKShortestPaths`（惰性最佳优先+路径局部访问+确定性平局决胜；Edge.attrs 载每跳 provenance deltaLayer/extractorId/resolved）；边权 biz-ref/orm-ref=1 其余=2（设计 §4.4）。k 缺省 3/maxHops 缺省 6，硬上限 `nop.code.resource-index.max-trace-k|10`/`max-trace-hops|12` 超限 fail-fast；不可达返回空列表。附注：unresolved 信封边的 toPath 存原始 bizObjName 非 VFS 路径（WI8 消费面预期）。

**xlib 引用边（WI7）**：`XlibRefEdgeExtractor`——`xpl:lib="...xlib"` 属性（XNode 属性扫描，view.xml）与 `c:include src="..."` 文本扫描（page.yaml/flux.yaml/.xlib；真实目标全部是 .xpl，不限定扩展名）→ `INCLUDE` 边；相对路径基于所在目录；目标存在性（collectedPaths + VFS）→ resolved，否则 resolved=false。XLIB_TAG 符号生成 deferred（无消费方，kind/字典已就绪）。

**view/page 语义边（WI6）**：SPI `IResourceEdgeExtractor`（core resdep 包，ResourceEdgeFact DTO）+ `FluxViewEdgeExtractor`：view.xml 全树属性扫描 biz-ref（`@query|@mutation:BizObj__method` 与斜杠形式经根 bizObjName 补全；bizObj→xbiz 解析规则 = 父目录约定优先 → 后缀匹配排序第一 → 无候选 resolved=false+toPath=bizObjName）、flow 边（`then` 父子链，toPath=`id#then#子节点id`）、include 边（page.yaml `x:gen-extends` 的 view 引用）。view/page 符号适配（XDSL_VIEW/FLUX_PAGE 页面级）：view 经 `DslNodeLoader` raw phase XNode（免 xdef 校验/post-parse 脚本与 bean 绑定）、page 经 schema-less JsonTool（无 page.xdef，禁 xdsl merge 防运行时 nop-web 依赖）。不可解析引用 resolved=false 显式落库。

**ORM 字段级血缘（WI5）**：`OrmRefEdgeExtractor` 从 xbiz action/loader 的 return/arg schema 提取实体字段引用 → `ORM_REF` 边（slot 级：toPath=`目标xmeta路径#propName`，fragment 参与唯一键）。解析规则：schema/prop 的 `bizObjName` 解析到已索引 xmeta（路径后缀 `/{bizObjName}.xmeta` + VFS 存在性）→ resolved=true slot 边（prop 自带 bizObjName 跨对象引用优先）；THIS_OBJ/未索引 → schema 级 resolved=false（诚实信封）；纯 `<source>`/`graphql:type` 无静态事实不产边；递归深度 1 层。增量失效：toPath 带 fragment 的边随目标 xmeta 变更删除重建（`rebuildEdgesForChangedPaths` like 前缀匹配）。

**图工作台与分区有界查询出口（WI12）**：后端 `NopCodeResourceGraph__getResourceGraphModules(indexId)`（distinct moduleId，null 计为合成分区 `(root)`，index 不存在 fail-fast）与 `getResourceGraphPage(indexId, moduleId, cursor, limit)`（单分区一页：节点出边/入边聚合 + `nextCursor` 按 fromPath 序推进；游标按节点推进——先取一页 distinct fromPath 再取这些节点全部出边，页尾节点的剩余出边不因页界被静默丢弃，本页节点出边总数超硬上限 fail-fast；limit 包络与 getResourceDeps 一致；moduleId 缺失 fail-fast 新错误码 `nop.err.code.module-required`——分区是本出口存在的理由，不提供无分区全量拉取；跨分区入边显式 or(isNull, notEq) 规避 SQL 三值逻辑漏 null 行）。前端静态工作台 `nop-code-web/src/main/resources/META-INF/resources/graph/`（vendored cytoscape 3.35.1 ESM + MIT license，见 vendor/README.md）：模块分区加载、节点懒展开（增量并入）、findTracePath 路径高亮、getGraphGaps 角标（诚实信封字段不可省略）；`?stub=1` 为无后端冒烟模式。数据层 data.js 纯函数与响应 DTO 一一对应，node 测试 `node --test graph/test/`。**与 exportGraph 50000 边截断通道完全隔离**（设计 §5 包络约束）；DevTrace 瀑布图/三态看板归属 observability-analysis-fusion-roadmap WI7（同一工作流的 successor）。

**全景/血缘/全息卡视图（WI13）**：`NopCodeResourceGraph__getResourceNodeDetail(indexId, path, limit)`——相邻边（正/反向，各自 limit 包络 fail-fast）+ 该路径的模型符号树（直查 NopCodeSymbol 实体，按 `filePath = path OR qualifiedName = path` 精确匹配、不依赖 scheme 前缀、有界并按符号 id 去重；符号项含 `fieldType`；xmeta→XDSL_META+FIELD、page.yaml→FLUX_PAGE 页面级、orm.xml→ORM_ENTITY+ORM_FIELD，`kind` 以 name() 持久化）。工作台三视图：模块调色板 class 着色（init 预定义 + addClass，`(root)` 品红）+ legend；findTracePath 首条路径聚焦子图（可返回全景）；节点点击全息卡（字段表 = FIELD/ORM_FIELD 符号；无 FIELD 符号显式空态；hops 的 deltaLayer/extractorId 为可选键）。

**Delta 覆盖矩阵与影响分析面板（WI14）**：`NopCodeResourceGraph__getDeltaMatrix(indexId, limit)`——DELTA_OVERRIDE 边（service 层字面量；禁用生成的 `_NopCodeDaoConstants.EDGE_TYPE_DELTA_OVERRIDE="10"` 陈旧发散值）按 toPath（basePath）聚合行，distinct toPath 有界（order by toPath asc）+ `total`=覆盖边总数（countByQuery）；行内 overrides 按 layerPriority 升序（layer/fromPath/resolved）。工作台底部抽屉两面板：覆盖矩阵（列=Delta 层并集，resolved=false 显 unresolved 标记，行点击高亮图上节点）；影响分析（getTraceImpact，down=被影响者/up=依赖源固定文案，结果行点击开全息卡；前端镜像 maxHops≤12 fail-fast，depth 可选键）。

**知识缺口看板页面（WI15）**：工作台抽屉「知识缺口看板」区——`toGapBoard` 渲染 getGraphGaps 响应：信封头（unresolved/heuristic 计数 + `provenComplete=false` 固定徽标与「静态分析盲区，不宣称完整」文案；toGapBoard 对 provenComplete=true 显式抛错——诚实信封契约硬校验）；未解析引用表 5 列（from/to/edgeType/extractorId/deltaLayer）与 heuristic 近似边表 3 列（from/to/extractorId，响应无 edgeType/deltaLayer）。行点击：fromPath 在图上则 traced 高亮 + 开全息卡；toPath 为 bizObjName（非 VFS 路径）时显式说明不可高亮（不静默）。gaps fetch 复用：角标与看板共享 `state.gapsRaw` 一次请求。

**外部 analysis-store 导入（WI16）**：`NopCodeIndex__importExternalStore(indexId, jsonPath)`（`@BizMutation @Auth(roles="admin")`，`INopCodeIndexBiz` 声明，返回 `ExternalStoreImportResult` DTO）把 CodeGraph v2 JSON 事实仓映射进统一图。输入契约是 fixture 派生 v2 契约（nop-code-service 测试夹具中的 v2 样例为可执行契约），**未对真实 producer 验证**（reopening trigger 见设计文档）；字段表、映射、幂等/上限/指纹/校验矩阵的权威设计 = AI 开发记录区 nop-deep-analysis 设计集的外部 store 导入设计文档（AI 开发记录区即本仓的 ai-dev 文档树，按边界规则此处不直接链接），本段只是使用面摘要。映射摘要：`nodes[]` 全部（含孤立与桥接节点）写为合成文件 `external://analysis`（language=EXTERNAL）下的 `EXTERNAL_NODE`（字典值 110）符号（qualifiedName=node id、fieldType=node type、name=末段且 ≤200）；edge/gap 写 `NopResourceDependency`（edgeType=`EXT_`+规范化 type 且 ≤30、deltaLayer=`external`、layerPriority=0 哨兵、moduleId=`external/<sourceSystem>`、resolved=边 true/gap false、heuristic 按 provenance、extractorId=`external-import-v1`、version=1；extData 保留 raw type/provenance/端点类型/formatVersion/sourceSystem/sourcePath/gapReason，序列化 ≤4096）。external 层是独立分区，不与平台 Base/Delta 层混叠（`getResourceGraphModules` 显示 `external/<sourceSystem>`）。上限复用 `nop.code.resource-index.max-edges`（缺省 1000000）→ `nop.err.code.resource-edge-count-exceeded`；格式错误统一 `nop.err.code.import-format`（参数 filePath/field/reason），index 缺失 `nop.err.code.index-not-found`。**单 store**：同一 index 二次导入按谓词 `indexId + extractorId='external-import-v1'` 原子替换。**桥接**：外部 node id 命中平台 id 集（非 external 边端点 ∪ 平台符号 filePath/qualifiedName，排除外部 store 文件）即桥接；平台行不被覆盖，结果回报 `bridgedNodes`（≤100）与 `bridgedNodeCount`。导入在同一事务内 flush 后按全量 resolved 边重算并回写图指纹（`graphFingerprint/graphExtractors`）。

**表达式字面量启发式边（WI18）**：`ExprLiteralEdgeExtractor`（heuristic=true 诚实信封近似边）——扫描 view.xml/page.yaml 中 `@:`/`${...}` 表达式内引号字符串、`biz:` 前缀、`Name__method` 双下划线（bizObj 取前段）三类字面量；目标经 collectedPaths+VFS 存在性定位（family 先例）→ `EXPR_REF` 边 `heuristic=true` resolved；不可定位不产边（宁漏勿噪）；裸 `${arg0}` 插值无内层引用不产候选。管线：addEdge 增 heuristic 参数，仅提取器 fact 透传（其余 4 调用点恒 false）。反向依赖重收集为**整文件替换**语义（重收集前删除该 fromPath 全部旧行，防未命中 touching 过滤的边产生同键重复行）。

**证据锚清单（WI17）**：`NopCodeResourceGraph__getEvidenceManifest(indexId)`——内容寻址证据清单（graphFingerprint/extractors/sources[{extractorId,edgeCount,subHash}]/manifestSha256）；subHash 载荷 = fromPath/toPath/edgeType/deltaLayer/moduleId/resolved（仅 resolved=true 边）；规范化序列化（排序键+UTF-8+无空白）sha256；现算幂等不落列；空图 null-payload 常量锚。三态判定（absent/matched/stale）与 nop-app-kms 对接协议由 AI 开发记录区 evidence-blob-alignment-design.md 承载（按文档边界规则此处不直接链接；对接本体为 successor ownership）。

**资源依赖边增量重建（WI1）**：`triggerIncrementalIndex` 增量分支在指纹保存后调用 `ResourceDependencyIndexService.rebuildEdgesForChangedPaths`——变更资源重收集，以变更路径为 toPath 的旧边所在 fromPath 资源同步重建（反向依赖修复）；失败随事务回滚。

**失效点提交点语义（W-12）**：indexDirectory / indexFileSet / deleteIndex / batchDeleteFileRecords 四站点的分析缓存失效经 `CodeIndexAfterCommit.run` 在 **runInTransaction 事务体首行**注册、提交点执行——回滚不误杀、并发回填窗被提交点失效闭合；`CodeIndexAfterCommit` 无打开事务直调抛 `ERR_TXN_NOT_IN_TRANSACTION`（注册须在已开事务上，静默 no-op 即缺陷形态）；indexFile / triggerIncrementalIndex 两站点锁内事务后直调为正确对照，**冻结不改**。

**搜索双写 afterCommit 边界声明（W-08，CODEINDEX-RT-002）**：搜索引擎是 DB 派生 **best-effort 投影**——addDoc / removeDocs / removeStaleSymbolDocsForFile 三站点的引擎写在提交点执行（回调携提交前物化 POJO，禁触 entity/session），回滚不再污染引擎；提交后写失败仅结构化 WARN（`nop.code.search-sync-failed-after-commit:topic=…`），发散自愈归下次重索引 / removeStaleSymbolDocsForFile，无对账路径；deleteIndex removeTopic（锁内事务外站点）不在本契约内。

**删除链完备性（W-06/W-07/W-09）**：`deleteIndex` 事务体内 13 实体清理清单 = Usage/FlowMembership/Flow/AnnotationUsage/Inheritance/Call/Symbol/File/Dependency/**NopResourceDependency**（WI1 资源依赖边，roadmap deep-analysis）/SemanticEdge/GraphMetric/**NopCodeShardLedger**（残留 ledger 行会被重建 indexId 的 completeShard 击穿：旧行命中→finalize→旧 index not found 或早发布）；`findSymbolIdsByFileId` 分页穷尽（缝 `symbolIdPageSize`，缺省=MAX_QUERY_RESULTS）；`deleteFileRecords` 对 Dependency 双侧清理（sourceFilePath + **targetFilePath**，均 indexId scoping—— 契约扩展至双侧）。

**C5 上限缝惯例（F2，W-13~W-19）**：本模块「上限=常量单源 + 实例字段 + 包内 setter（缺省=编译期常量，生产零 diff）+ 截断 WARN + 可观测标志」为统一惯例，新增上限不得发明第二形态；巨事务内逐条 `session.save` 一律 BatchQueue(500) 或 chunk+flush+evict/clear（同方法既有范式为 oracle）；标量投影查询走 `selectFieldsByQuery`。落地成员：提取器输出 MAX_EDGES=50000×2、装配实体面 MAX_ASSEMBLY_SYMBOLS=10000（单源交叉引用 GraphMetricStore finder 行帽声明，不复制其值）、deps 缓存 MAX_CACHE_DEPENDENCIES=2×10⁵、publicSurfaceCap=MAX_QUERY_RESULTS、replaceRows 插入侧切片=DELETE_BATCH_SIZE、fileTree 投影变体 `getFilesProjected`（getFiles 实体本体冻结保留）。

**组件边界条目（LlmEdgeCache，登记级）**：LlmEdgeCache 存在无界进程生命周期边界（merge-adjudication §五.4 预登记，W-23 归后续批次）——本批仅落边界声明，不做实现变更。

## 整索引导出契约

`NopCodeIndex__exportIndex(indexId, options)`：13 集合（files/symbols/calls/inheritances/annotationUsages/usages/dependencies/**resourceDependencies**（WI1 资源依赖边）/semanticEdges/routes/flows/dataFlows/unresolvedRefs）字段显式白名单，逐列锚定 ORM 实体列；`routes` 为派生集合（`symbols[kind=ROUTE].extData` 解析 + 符号表 join）；`superTypeQualifiedName`/`annotationTypeQualifiedName`/`handlerQualifiedName` 为 join 派生列（目标缺失输出 null）。确定性：同 indexId 两次导出字节级一致（集合内稳定排序，payload 无时间戳）；`split=true` 写 artifact 目录（cfg `nop.code.export.artifact-root`，未配置报错）+ manifest.json + 每集合 NDJSON；单 JSON 超 cfg `nop.code.export.single-json-max-bytes`（默认 256MB）拒绝并提示 split。完整契约与白名单以 nop-code 设计文档区（ai-dev/design/nop-code/index-export-design.md）为准。

## 模型扩展契约

- `nop_code_symbol` 一等列：`isExported`/`isAsync`（落库由位标志 `MODIFIER_EXPORTED`/`MODIFIER_ASYNC` 映射）、`typeParameters`（extData 同名键降级为迁移副本，禁双事实源）。
- `nop_code_call.confidence`：核心模型 `CodeMethodCall.confidence` 落库（此前落库丢失）。
- `NopCodeUnresolvedRef`：索引期解析失败登记（PENDING + 候选列表），增量索引尾部重解析——唯一候选命中 → RESOLVED + 补建 usage 边；超 `nop.code.unresolved.max-retry`（默认 3）→ DROPPED 保留审计；旧索引在下次增量回填（回填前 `refTablePopulated=false`）。
- `NopCodeDataFlow`：过程内（单方法体）def-use 链，端点锚点 varName+line/column，符号 ID 仅在解析到已索引符号时填充；单方法 1000 条截断（对齐 C5 上限缝惯例）。过程间流查询期推导，不落库。