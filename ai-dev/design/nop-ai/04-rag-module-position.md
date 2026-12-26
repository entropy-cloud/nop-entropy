# nop-ai-rag 模块定位（通用 SPI 实现落点）

**范围**：`nop-ai/nop-ai-rag`（通用 SPI 实现落点模块；产品面 RAG 管线已废弃，边界权威见 `./05-kb-boundary-and-deprecation.md`）
**相关裁定**：P3-MA3-003（MA3.1 审计，第九批承接）、P1-MA5-003（SPI 扩展点契约，MV 裁定）、`ai-dev/archived/plans/2026-08/2026-08-01-0206-2-arm-p2-tools-structure-residual.md` Phase 3

---

## 一、设计结论

**裁定 = 保留本模块作为通用 SPI 的实现落点；产品面 RAG 摄取-检索-合成管线已声明式废弃（边界权威见 `./05-kb-boundary-and-deprecation.md`）**。

1. `nop-ai-rag` 是 `IVectorStore` / `IEmbeddingModel` 等通用 SPI 的平台实现落点（当前 20 个 Java 文件，含 `PgVectorStore` + `InMemoryVectorStore`）；SPI 契约归 nop-ai-core。
2. 产品面 RAG 管线（`RagIngestService` / `RagSearchService` / `RagSynthesizeService` / `NopAiRagBizModel`）已按 05 标 `@Deprecated(forRemoval=true)`；公司业务文档知识库归 `nop-app-kms`。
3. 不从父 pom 移除：模块承载通用 SPI 实现与装配面，移除会破坏现有依赖与装配（见 §三）。

## 二、模块现状（live 引用面）

| 事实 | 证据 |
|------|------|
| 父 pom modules 引用 | `nop-ai/pom.xml` `<module>nop-ai-rag</module>` |
| 通用 SPI 实现落点 | `PgVectorStore` / `InMemoryVectorStore` 实现 `IVectorStore`；`AiModelTextEmbedding` 桥接 nop-search 的 `ITextEmbedding` |
| 产品面管线已废弃 | `RagIngestService` / `RagSearchService` / `RagSynthesizeService` / `NopAiRagBizModel` 按 05 标 `@Deprecated(forRemoval=true)` |
| SPI 契约来源 | `IEmbeddingModel` / `IVectorStore` 等契约在 nop-ai-core；本模块只承载实现与装配 |

## 三、为什么拒绝从父 pom 移除

1. 移除 = 丢失"通用 RAG 实现放这里"的结构声明，且现有实现与装配（`PgVectorStore` / `InMemoryVectorStore`、`AiModelTextEmbedding`）随模块一并移除。
2. 模块已承载 K1 / K2 落地的通用 SPI 实现，不是空占位（见 §七 / §八）。
3. 代码域 GraphWiki → RAG 桥接仍使用该管线的过渡用法（见 `../nop-code/graphrag-integration.md`），移除会切断该过渡路径。

## 四、使用契约

- **模块职责**：`IVectorStore` / `IEmbeddingModel` 等通用 SPI 的实现落点；集成方按 SPI 契约提供实现或替换本模块默认实现。
- **通用能力消费**：需要向量检索的应用经 `IVectorStore` SPI 使用 `PgVectorStore` / `InMemoryVectorStore`；SPI 契约见 nop-ai-core 对应接口 javadoc。本模块的通用实现不属于知识库产品面。
- **产品面边界**：摄取-检索-合成产品管线已废弃，业务知识库归 `nop-app-kms`（见 `./05-kb-boundary-and-deprecation.md`）；本模块不再承接新的产品化需求。

## 五、与已有设计的关系

- **边界权威**：`./05-kb-boundary-and-deprecation.md` 是 KB 产品归属与废弃的唯一权威；本档只陈述通用 SPI 落点与登记事实，不定义产品边界。
- 上游：P3-MA3-003 审计记录（`ai-dev/archived/audits/2026-07/2026-07-31-0753-arm-MA3.1-nop-ai-cross-module-deps.md`）。
- 相关：P1-MA5-003 SPI 裁定（`ai-dev/archived/audits/2026-08/arm-index.md` §P1 可追溯性矩阵）。
- 追踪：`ai-dev/archived/audits/2026-08/arm-index.md` §P3 追踪（第九批）P3-MA3-003 行。

## 六、nop-ai-core `api/` 零消费者死面裁定（P2 round-4）

**裁定 = 全族 reserved 保留 + 登记**（不删除任何公共 API 类；删除需单独评估 + 迁移方案）。
依据：① P1-MA5-003 已裁定 `IVectorStore`/`IEmbeddingModel`/`ITokenCountEstimator` 为 SPI 扩展点
（"平台无生产实现属设计意图"）；② 其余零消费者类为同一 SPI 契约族的 value/utility/参考实现，
与本 § 的 RAG 落点语义一致；③ 各文件 javadoc 已标 `RESERVED`（或既有 `@Deprecated` 声明）。

| 类（`io.nop.ai.core` 包路径） | 消费状态（live grep） | javadoc 声明 | 裁定 |
|---|---|---|---|
| `api.classifier.ITextClassifier` | main/test 零 import | RESERVED | reserved |
| `api.classifier.IDocumentClassifier` | main/test 零 import | RESERVED | reserved |
| `api.classifier.ClassificationResult` | main/test 零 import | RESERVED | reserved |
| `api.classifier.ScoredLabel` | main/test 零 import | RESERVED | reserved |
| `api.classifier.EmbeddingExampleConfig` | main/test 零 import | RESERVED | reserved |
| `api.classifier.EmbeddingModelBasedClassifier` | main/test 零 import | RESERVED | reserved |
| `api.embedding.IEmbeddingModel` | main/test 零 import | SPI 扩展点（P1-MA5-003，既有） | reserved（既有） |
| `api.embedding.EmbeddingOptions` | main/test 零 import | RESERVED | reserved |
| `api.embedding.CosineSimilarity` | 仅 reserved 族内引用 + 测试 | RESERVED | reserved |
| `api.embedding.RelevanceScore` | 仅 reserved 族内引用 + 测试 | RESERVED | reserved |
| `api.vectorstore.IVectorStore` | main/test 零 import | SPI 扩展点（P1-MA5-003，既有） | reserved（既有） |
| `api.vectorstore.VectorStoreOptions` | main/test 零 import | RESERVED | reserved |
| `api.vectorstore.VectorQueryBean` | main/test 零 import | RESERVED | reserved |
| `api.vectorstore.VectorStoreResult` | main/test 零 import | RESERVED | reserved |
| `api.document.AiDocument` | main/test 零 import | RESERVED | reserved |
| `api.support.VectorData` | 仅 reserved 族内引用 + 测试 | RESERVED | reserved |
| `api.messages.AiSystemMessage` | main/test 零 import | `@Deprecated`（指向 `ChatSystemMessage`，既有） | reserved（既有 deprecated） |
| `api.messages.AiToolMessage` | main/test 零 import | `@Deprecated`（指向 `ChatToolResponseMessage`，既有） | reserved（既有 deprecated） |
| `api.tokenizer.ITokenCountEstimator` | main/test 零 import | SPI 扩展点（P1-MA5-003，既有） | reserved（既有） |
| `api.chat.IAiChatProgressListener` | main/test 零 import | `@Deprecated(forRemoval=true)`（指向 `IChatService#callStream`，既有） | reserved（既有 deprecated） |
| `commons.aggregator.IAiTextAggregator` | main/test 零 import | RESERVED | reserved |
| `commons.processor.IAiChatResponseChecker` | main/test 零 import | RESERVED | reserved |

- **拒绝删除的理由**：删除 = 丢失 SPI 契约族的公共面（通用 RAG / 分类器接线的结构声明），且本模块（本 §）已声明为该族实现落点；与 P1-MA5-003 "SPI 无生产实现属设计意图"一致。
- **登记证据**：全仓 `rg` import 扫描——表中各类均无 main/test 消费点（CosineSimilarity/RelevanceScore/VectorData 的引用全部落在 reserved 族内或测试）；K1 / K2 已触发的部分解除见 §七 / §八。
- **后续动作**：出现新的真实 RAG / 分类 / 向量检索消费方时，在 `nop-ai-rag` 落实现并解除对应类的 reserved 登记；产品面需求除外（见 05）。

## 七、K1 触发登记（已落地实现）

`IEmbeddingModel` 的首个平台生产实现 `EmbeddingServiceImpl` 已落在 **nop-ai-core**（与
`ChatServiceImpl` 同构；契约见 `./embedding.md`，`IEmbeddingModel` javadoc 已同步修订）。

- `IVectorStore`（K2）与 RAG 摄取-检索管线的实现落点仍为本模块。
- §六表中 `api.embedding.IEmbeddingModel` / `api.embedding.EmbeddingOptions` / `api.document.AiDocument` /
  `api.support.VectorData` 四类的 reserved 登记已解除（生产实现 + `EmbeddingServiceImpl` 真实消费）；其余类不受影响。

## 八、K2 触发登记（已落地实现）

本模块已落 `IVectorStore` 双实现（`PgVectorStore` + `InMemoryVectorStore`，契约见 `./vector-store.md`），由 RAG 管线作为第一个真实消费方接通。

- §六表中 `api.vectorstore.IVectorStore` / `VectorStoreOptions` / `VectorQueryBean` / `VectorStoreResult` / `api.embedding.CosineSimilarity` 的 reserved 登记已解除（生产实现 + 消费点已存在）；其余类不受影响。
- 两实现均不注册 IoC default bean，SPI 边界语义保持，装配归消费方。
- RAG 产品管线已按 `./05-kb-boundary-and-deprecation.md` 废弃，但 `IVectorStore` 实现保留为通用检索能力（含 nop-code 代码域过渡桥接）。
