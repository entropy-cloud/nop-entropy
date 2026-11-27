# 平台知识库产品面边界与废弃裁定

**范围**：公司业务文档知识库的产品归属、nop-entropy 保留的通用 SPI 边界、平台侧产品面的废弃对象
**状态**：active

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、边界裁定

公司业务文档知识库是独立产品，归 `nop-app-kms` 所有；nop-entropy 不拥有、不实现、不再产品化业务知识库产品面，只提供通用能力 SPI 与文档解析原语。

归 `nop-app-kms` 的产品契约：

1. **统一索引**：按子领域提供一个统一的知识库索引，而不是平台内按模块各自建库。
2. **canonical RPC 契约**：对外以 `/r/{BizObj}__{method}` 形式的 RPC action 为唯一产品契约，知识库查询面为 `/r/KnowledgeQueryApi__*` 族。
3. **路由 / 可见性 / 遥测**：查询路由、可见性（租户与权限）与调用遥测由 KMS 拥有并承载。
4. **证据与 claims**：回答的证据链、claims 结构与引用回写由 KMS 提供。
5. **图导航**：知识图谱式的关系导航属于 KMS 产品能力。

KMS owner docs（外部仓库，不在本仓）：
`~/app/nop-app-kms/docs/design/kms-improvement-design.md`、
`~/app/nop-app-kms/docs/architecture/knowledge-query.md`。

## 二、废弃对象

以下平台侧对象按声明式废弃处理，不物理删除；物理删除的条件见 §三：

- `ai-dev/backlog/knowledge-rag-roadmap.md` 的 K4–K18 工作项：chunk 持久化、rerank、MMR、多库扇出、citation、OCR、连接器、KB 治理、知识图谱、Wiki、评测。
- `nop-ai-rag` 的产品面摄取-检索-合成管线：`RagIngestService` / `RagSearchService` / `RagSynthesizeService` 与 `NopAiRagBizModel`（`@BizModel("NopAiRag")` 的 `ingestDocument` / `search` / `synthesize` action）。
- `NopAiKnowledge` 裸 CRUD 知识库实体、其手写公共接口 `INopAiKnowledgeBiz` 与 `NopAiKnowledgeBizModel`，以及对应 AMIS 管理页。

废弃信号覆盖面：

- **Java 编译期**：产品面 RAG 四标 `@Deprecated(forRemoval = true)`；手写 `NopAiKnowledge` / `INopAiKnowledgeBiz` / `NopAiKnowledgeBizModel` 标普通 `@Deprecated`（不带 `forRemoval`）。
- **人类可读文档**：design、roadmap、`docs-for-ai/`、README 与 RAG 提示词 YAML 注释；提示词注释是人类可读提示，不作为机器信号。
- **GraphQL / AMIS**：没有原生 `deprecated` 属性，无法在 schema 或页面层给出编译期、运行时废弃信号。这是工具链限制，仅在本设计记录，不为此立 successor。

## 三、保留对象与约束

保留的通用 SPI 与检索原语（不属于知识库产品面）：

- `IEmbeddingModel` / `IVectorStore` / `ITextEmbedding` 等通用 SPI 及其平台实现，如 `EmbeddingServiceImpl`、`PgVectorStore`、`InMemoryVectorStore`、`AiModelTextEmbedding`。
- `nop-search` 的全文 / 向量 / 混合检索与 `nop-code` 的代码域搜索，含 GraphWiki → RAG 桥接的代码域过渡用法（见 §五）。
- `nop-pdf` 等文档解析原语与文本切分原语。

约束：

- 生成文件 Hard Stop：`_NopAiKnowledge.java` / `_NopAiProjectRule.java` 按类型引用 `NopAiKnowledge`；手写类使用普通 `@Deprecated` 而非 `forRemoval=true`，避免在不可手改的生成文件上产生 `[removal]` 编译警告。该警告策略是本边界的确定约束。
- 物理删除条件：仅当 GraphQL action、ORM 实体与表、AMIS 页面、`NopAiProjectRule` to-one 引用全部清理，且生成类不再按类型引用这些类型时，才可在 major 版本 API 清理中物理删除废弃对象。
- 本仓不实现 KMS 的 Java 客户端适配；需要时按 KMS canonical `/r/` 契约另立集成计划。

## 四、拒绝的替代方案

- **现在硬删**：废弃对象仍被 GraphQL action、ORM、AMIS 页面与 `NopAiProjectRule` to-one 引用，生成类按类型引用实体，物理删除触及生成文件 Hard Stop；声明式废弃已消除 contract drift，并保留现有装配与测试可用。
- **继续产品化平台 KB**：与 KMS 已交付的多子领域统一索引知识库重复，形成两个业务知识库产品面；平台应只保留通用能力，业务知识库归 KMS。

## 五、与已有设计的关系

- `./04-rag-module-position.md`：本设计是 KB 产品边界与废弃的权威；04 保留并专注 `IVectorStore` 等通用 SPI 的实现落点事实与 §六 SPI 族登记，两者互不重复。
- `../nop-code/graphrag-integration.md`：GraphWiki → `RagIngestService` 桥接是代码域过渡用法（保留，不是业务 KB 产品面），使用已废弃的 RAG 管线；迁移到 KMS 归独立 successor。
- `../../backlog/knowledge-rag-roadmap.md`：K4–K18 废弃，K1–K3 重定位为保留的通用 SPI 基础设施；工作项状态 token 不改。
- `./embedding.md`、`./vector-store.md`：保留的通用 SPI 实现落点说明。
