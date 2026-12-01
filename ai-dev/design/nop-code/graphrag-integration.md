# GraphRAG 集成契约裁定（N7.2）

**裁定**：nop-code 图数据通过 **GraphWikiExporter Markdown 输出 → `RagIngestService.ingest`** 桥接进 RAG 管线。语义边文本也可直接摄取。v1 不做自动同步 / CallGraph 直通。

## 唯一权威裁定

- **保留的代码域过渡用法**：GraphWiki → `RagIngestService` 桥接服务 nop-code 代码域，是保留的过渡用法，**不是业务 KB 产品面**；不承载公司业务文档知识库能力。
- **使用已废弃的 RAG 管线**：该桥接使用的 `RagIngestService` 及其所属摄取-检索-合成管线已按 `../nop-ai/05-kb-boundary-and-deprecation.md` 声明式废弃。过渡保留不等于产品面继续产品化。
- **KMS 迁移归独立 successor**：公司业务文档知识库归 `nop-app-kms`；若需把本桥接迁移到 KMS canonical `/r/` 契约，由独立 code-domain KMS migration successor plan 承接（见 `ai-dev/plans/370-kb-product-deprecation-and-kms-boundary.md` 的 `Deferred But Adjudicated`）。本设计不定义迁移时点，也不在 follow-up 中重复裁定。

## 数据源选取

| 图数据源 | RAG 可摄取 | 桥接方式 |
|---------|-----------|---------|
| GraphWikiExporter 社区文章（Markdown） | ✅ | `exportWiki → 文章列表 → RagIngestService.ingest(indexId, docId, content)` |
| 语义边 rationale 文本 | ✅ | 直接作为 ingest content |
| 符号 signature + documentation | ✅ | 已在 nop-code 索引管线中覆盖（NopCodeSymbol 表 → searchCode） |
| CallGraph 原始边 | ❌ | 结构化数据非文本，不适 RAG ingest |
| ORM 表直通 | ❌ | nop-dao 和 RAG 管线分属不同架构层 |

## 排除项

- 自动化同步管线（v1 手动触发；自动同步需 nop-job + 变更检测 → optimization candidate）
- 子图结构化导出为 Knowledge Graph triple

## Extension points

- pgvector 生产 RAG 后端替换 InMemoryVectorStore（Delta 裁定）
- 子图 triple 导出（semantic edges → RDF/property graph）
