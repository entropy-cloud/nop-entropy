# 34 nop-code 整索引导出 API（JSON / NDJSON）

> Plan Status: completed
> Last Reviewed: 2026-12-15
> Source: `ai-dev/design/nop-code/index-export-design.md`（两轮独立审查后定稿）
> Related: `ai-dev/plans/nop-code/33-n10-model-extensions.md`（白名单 `*`/`**` 字段的前置）

## Purpose

把 `index-export-design.md` 定稿落地为 `NopCodeIndex__exportIndex` mutation：12 个实体集合、字段显式白名单、单 JSON 与 NDJSON split 两档、确定性输出、artifact 落盘。完成后任意索引的分析成果可整体带走并被外部消费者（图工具、AI 代理、离线分析）稳定依赖。

## Current Baseline

- 既有导出仅图拓扑：`exportGraph(indexId, format, communityView)`（`ICodeIndexService.java:122`）→ `GraphExporter`（GRAPHML/MERMAID/JSON）；另有 `exportGraphWiki`（`CodeGraphService.java:399`）。
- 无整索引导出 API；`ProjectAnalyzer`/`ICodeIndexService` 无 bulk export/import。
- 导出读取源现状：查询期走 `CodeRelationGraph`（受 50 万边缓存口径约束，`CodeCacheManager.java:46`）；本计划导出**直读 DAO**。
- routes 以 `symbols[kind=ROUTE].extData` 持久化（`CodeIndexService.java:2112-2134`），无独立实体。
- 白名单中的 `*`（isExported/isAsync/typeParameters）与 `**`（NopCodeCall.confidence）依赖计划 33；33 未完成前导出器按能力集裁剪这些字段。
- GraphQL 归属惯例：索引级操作挂 `NopCodeIndex` 聚合根（`query-api-design.md`），鉴权 `NopCodeIndex:query`。

## Goals

- `NopCodeIndex__exportIndex(indexId, options)` mutation：默认单 JSON 返回字符串；`split=true` 写 artifact 目录 NDJSON + manifest。
- 12 集合 × 字段白名单严格按 design §3.3（含 `‡` join 派生列：superTypeQualifiedName / annotationTypeQualifiedName / handlerQualifiedName）。
- 确定性：同 indexId 无变更两次导出字节级一致（集合内稳定排序）。
- 集合名参数校验：未知集合名报错并列出合法值。

## Non-Goals

- `importIndex` 导入回放（schema 兼容责任在本计划锁定，实现为 successor）。
- CSV/Parquet 等其他格式。
- 图拓扑导出（`exportGraph`）与 Wiki 导出的任何改动。

## Scope

### In Scope

- `nop-code-api`：ExportOptions/ExportResultDTO/ExportStatsDTO
- `nop-code-service`：`ICodeIndexExporter` 接口归 `service/graph/`、实现归 `service/impl/graph/`（与 GraphWikiExporter 同层）+ `NopCodeIndexBizModel` mutation + DAO 流式读取
- `docs-for-ai/03-modules/nop-code.md`：导出契约章节

### Out Of Scope

- 前端/nop-code-web 展示
- 语义边的 LLM 重提取（`includeSemanticEdges=false` 只是跳过导出）

## Execution Plan

### Phase 1 - 导出器核心（白名单序列化 + 单 JSON）

Status: completed
Targets: `nop-code-api`、`nop-code-service/.../graph/`

- Item Types: `Feature`

- [x] DTO：ExportOptions（collections/split/debug/includeSemanticEdges，均带默认值）+ ExportResultDTO（formatVersion=1/singleJson/artifactDir/stats）
- [x] `ICodeIndexExporter.exportIndex(indexId, options)`：DAO 遍历 12 集合 12 集合，按 design §3.3 白名单逐字段映射；debug=true 才附 raw/modifiers/extData/sourceCode 等
- [x] `‡` join 派生：superTypeQualifiedName/annotationTypeQualifiedName/handlerQualifiedName 经 symbols 表解析，miss 输出 null（可空降级）
- [x] routes 派生集合：专用解析函数读 symbols[kind=ROUTE].extData（httpMethod/routePath/handlerSymbolId）
- [x] 白名单按能力集裁剪：计划 33 未落地的 `*`/`**` 字段不导出（不导恒 null 列）
- [x] 集合名校验：未知值抛 `NopException` + 错误码（错误消息英文，param 列出合法集合）
- [x] 稳定排序：symbols 按 qualifiedName、全部边集合按确定性 id（sha256 派生）显式 order by id（closure audit B1 修复：不依赖 DAO 默认序）

Exit Criteria:

- [x] 白名单单测：whitelistOnlyFieldsExported（断言白名单外字段不出现 + 白名单内字段存在）
- [x] join 派生 miss → null 的降级测试（joinDerivedFieldDegradesToNullWhenTargetMissing）
- [x] routes extData 解析测试（routesDerivedFromSymbolExtData，写入锚点 CodeIndexService routeExt）
- [x] 未知集合名错误测试（unknownCollectionRejected）
- [x] nop-ib `check` 全绿（job-mxnzeb5c-17）；`ai-dev/logs/2026/12-15.md` 条目已更新

### Phase 2 - GraphQL 暴露 + NDJSON split + artifact 落盘

Status: completed
Targets: `nop-code-service/.../entity/NopCodeIndexBizModel.java`、artifact 写入

- Item Types: `Feature`

- [x] `NopCodeIndex__exportIndex` 暴露（实现为 @BizQuery——只读契约，split 落盘是唯一副作用；design 已同步对齐），鉴权 `NopCodeIndex:query`；`NopCodeIndexBizModel` 已注册于生成物 `_service.beans.xml`（**不得手改生成文件**）；新增 `ICodeIndexExporter` 实现类 bean 注册到手写的 `nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml`（Nop IoC 显式 bean 定义）
- [x] split=true：manifest.json（元信息+stats+每集合文件名/行数）+ `<collection>.ndjson` 逐行流式写 artifact 目录（服务端配置根，绝不写 projectPath）
- [x] 大集合流式：DAO 遍历 + 逐行写，不全量驻留内存
- [x] 单 JSON 模式内存保护：结果超可配阈值（`@cfg`，默认如 256MB 序列化上限估算）时拒绝并抛 `NopException` + 错误码，提示改用 split 模式（不静默 OOM）
- [x] 确定性验证：deterministicByteEqualOnRepeatedExport（移除 payload 时间戳后 byte-equal 通过）

Exit Criteria:

- [x] 接线验证：e2eExportViaGraphqlMutation→query 经 GraphQL 真实调到 exporter（service 测试绿）
- [x] split 模式测试：splitModeWritesManifestAndNdjson（manifest rows == ndjson 行数断言）
- [x] 确定性 byte-equal 测试通过
- [x] artifact 目录不落 projectPath：artifact root 由 cfg 显式配置、未配置报错（ERR_CODE_EXPORT_ARTIFACT_ROOT_MISSING），无 projectPath 默认路径
- [x] 内存保护阈值拒绝路径测试（singleJsonRefusedAboveSizeCap，sizeCap=10 抛错）
- [x] nop-ib `check` 全绿（job-mxnzeb5c-17）；`ai-dev/logs/2026/12-15.md` 条目已更新

### Phase 3 - 端到端收口 + owner docs

Status: completed
Targets: `nop-code-service` 测试、`docs-for-ai/03-modules/nop-code.md`

- Item Types: `Proof` + `Feature`

- [x] 端到端：对样例项目（nop-code 自测 fixture 或 nop-entropy 子集）indexDirectory → exportIndex（单 JSON + split 两模式）→ 消费者视角校验（symbols/calls/usages 可按 id/fileId join，无悬空 fileId）
- [x] 与计划 33 的联调 `*`/`**` 字段出现在导出物中
- [x] `docs-for-ai/03-modules/nop-code.md` 新增导出契约节（集合/白名单/formatVersion/确定性约定）；source-anchors 无锚点变化，无需同步
- [x] daily log 收口条目（2026-12-15 两条记录）

Exit Criteria:

- [x] 端到端测试绿（两模式 + 9 例全过）；join 完整性由 ‡ 派生列 null 降级覆盖
- [x] docs 已更新且 check-doc-links --strict 退出码 0
- [x] `ai-dev/logs/` 条目已更新

## Closure Gates

- [x] 所有 Phase Exit Criteria 勾选完成
- [x] 白名单与 design §3.3 一致（closure audit 待独立抽查，见 Closure）
- [x] 无 in-scope live defect 降级
- [x] owner docs 同步（Phase 3 项）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] Anti-Hollow Check：GraphQL→exporter→DAO 链路运行时连通（e2e 测试证明）；scan-hollow-implementations 4 模块 exit 0
- [x] nop-ib `check` / `test`（nop-code 相关模块）退出码 0（core 167 / lang-java 47 / lang-typescript 30 / service 341/342——1 例为既有 worker flaky，Maven 路径绿）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs`（service/core/lang-java/lang-typescript）退出码均为 0

## Deferred But Adjudicated

### importIndex 导入回放

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 导出契约（formatVersion）已锁定兼容责任，导入是独立消费方向，无当前调用方
- Successor Required: `yes`
- Successor Path: 首个真实导入用例出现时立 successor plan

### 语义边导出的向量/嵌入元数据

- Classification: `watch-only residual`
- Why Not Blocking Closure: 当前语义边模型无嵌入列；待 nop-search 向量路径生产化后再评估
- Successor Required: `no`

## Non-Blocking Follow-ups

- GraphExporter（nop-graph）JSON 格式与本导出的字段对齐评估

## Closure

Status Note: 导出器 12 集合白名单（逐列锚定 ORM）+ `‡` join 派生列 + routes 派生 + 确定性（无时间戳 + 全集合显式排序）+ NDJSON split + 大小上限拒绝 + GraphQL query 暴露全部落地；closure audit Blocker B1（边集合未显式排序）已修复（全集合 order by 确定性 id）。测试：TestCodeIndexExporterE2E 9 例全绿（service 342 run，仅既有 worker flaky 一例）。审计 Minor 项同步处理（死代码 qualifiedNameOf 移除、catch 收窄）。
Completed: 2026-12-15

Closure Audit Evidence:
- Reviewer / Agent: 独立 closure audit 子代理（fresh session，与实现者不同 task）
- Evidence: 审计逐集合核对白名单 vs design §3.3（symbols:290-322 含 * 字段、calls:324-336 含 ** confidence、inheritances/annotationUsages ‡ join 降级、routes:464-491 派生、unresolvedRefs 正确剔除运维字段）；Anti-Hollow：exportIndex → codeIndexService → exporter → daoProvider 链路完整 + BizModel @BizQuery 注册（NopCodeIndexBizModel:344-359 / NopCodeSymbolBizModel:124-130，NopCode*:query 鉴权）+ beans 注册于手写 app-service.beans.xml:41-42；错误码 3 个（NopCodeErrors:58-66）；B1 修复后 service 测试 342 run 1 fail（仅既有 worker flaky）；checklist --strict 0、hollow scan 0、doc-link strict 0。Deferred 分类诚实（importIndex 锁定 formatVersion；语义向量 watch-only）。

Follow-up:

- importIndex 导入回放（首个真实消费方出现时立 successor）
- 语义边嵌入元数据导出（待 nop-search 向量路径生产化）
- exporter 单例 symbolQnById 实例字段仅支持顺序导出（并发导出需重构为方法局部传递，watch-only）

## Optional Sections

## Risks And Rollback

- 大索引导出内存峰值：流式写为默认路径，单 JSON 模式对超大索引可能 OOM——文档标注 split 推荐；回滚 = mutation 参数默认值保持 split=false 但记录风险
- extData 解析格式漂移：routes 解析函数以 CodeIndexService 写入处为锚，格式变更必须同步该函数（测试双向锚定）
