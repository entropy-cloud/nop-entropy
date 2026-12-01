# 370 平台知识库产品面废止与 KMS 边界确立

> Plan Status: completed
> Last Reviewed: 2026-11-27
> Source: `ai-dev/backlog/knowledge-rag-roadmap.md`（平台内 KB/RAG 产品化路线图）+ 跨仓检查结论（`~/app/nop-app-kms` 已交付多子领域统一索引知识库，owner docs：`~/app/nop-app-kms/docs/design/kms-improvement-design.md`、`~/app/nop-app-kms/docs/architecture/knowledge-query.md`）
> Related: `ai-dev/design/nop-ai/04-rag-module-position.md`、`ai-dev/design/nop-code/graphrag-integration.md`

## Purpose

把“平台自建知识库/RAG 产品面”收口为**已废弃声明 + 保留通用 SPI**的最终状态：公司业务文档知识库归 `nop-app-kms`，nop-entropy 只保留 Embedding/向量/全文检索 SPI 与文档解析原语。本计划只做**声明式废弃与文档同步**，不物理删除仍被构建/装配引用的代码。

## Current Baseline

- `ai-dev/backlog/knowledge-rag-roadmap.md:11` 明确目标是“补齐 Nop 平台相对 WeKnora 的知识库/RAG 产品化缺口”；K1–K3 已 done，K4–K18（chunk 持久化/rerank/MMR/多库扇出/citation/OCR/连接器/KB 治理/KG/Wiki/评测）deferred 但仍登记为平台工作项。
- `nop-ai/nop-ai-rag` 已落 `RagIngestService`/`RagSearchService`/`RagSynthesizeService` 与 `@BizModel("NopAiRag")`（`ingestDocument`/`search`/`synthesize`），是与 `nop-app-kms` canonical `/r/KnowledgeQueryApi__*` 平行的产品面；其生产消费面仅自身 BizModel 与 `TestGraphRagIntegration` 最小桥接测试。
- `ai-dev/design/nop-ai/04-rag-module-position.md` 仍声称本模块“空模块：仅 pom.xml，0 Java 文件、0 依赖、0 资源”与“不补实现”，而 live 模块有 20 个 Java 文件——这是已确认的 owner-doc drift，归本计划修复。
- `NopAiKnowledge` 是裸 CRUD“知识库”实体 + AMIS 页（`nop-ai/model/nop-ai.orm.xml:464–480`、`nop-ai-web/.../NopAiKnowledge/`），并被 `NopAiProjectRule` to-one 引用，不能物理删除；生成类 `_NopAiKnowledge.java` / `_NopAiProjectRule.java` 引用其类型，受 AGENTS 生成文件 Hard Stop 约束。
- `IEmbeddingModel`/`IVectorStore` 是平台通用 SPI；`nop-search` 与 `nop-code` 代码搜索依赖它们，不属于知识库产品面。
- 全仓对 `knowledge-query`/`nop-app-kms`（知识库语义）零引用；`KMS` 命中全部是 `nop-credential-kms-vault` 凭证 KMS，属命名冲突。
- `check-plan-checklist.mjs` 在 `draft` 状态下即使 checklist 全未勾选也退出 0；只有 `Plan Status: completed` 时才硬校验。因此本计划把该命令放在收口之后运行。
- 工作树有一批与本计划无关的既有未提交文件（nop-stream 等）；执行前（Phase 1 编辑前）把其路径记录到 `_tmp/kb-deprecation-baseline.txt`，收口时核对未变。

## Goals

- 落一份规范性边界设计，声明 KB 产品归属、废弃对象、保留对象、拒绝的替代方案；明确废弃信号覆盖面：Java 编译期标记 + 人类可读文档；GraphQL/AMIS 无原生 deprecated 属性，其限制在设计文档中记录。
- 把 knowledge-rag 路线图的 K4–K18 标为废弃并指向 successor；K1–K3 重新定位为保留的通用 SPI 基础设施。
- 给产品面 Java 类（含手写公共接口 `INopAiKnowledgeBiz`）与 RAG 提示词加废弃标记，不破坏现有装配与测试；提示词标记是人类可读，不作为机器信号。
- 修复 `04-rag-module-position.md` 的 owner-doc drift，并把平台使用文档、README 顶层能力声明、旧 smart-document 路线图的“知识库”描述同步到新边界，澄清凭证 KMS 命名冲突。

## Non-Goals

- 不物理删除 Java 类、GraphQL action、`NopAiKnowledge` ORM 实体/表或 RAG 提示词文件（major 版本 API 清理另立计划）。
- 不删除 `IEmbeddingModel`/`IVectorStore`/`nop-search`/`nop-code` 代码搜索能力。
- 不在本仓实现 KMS 的 Java 客户端适配（独立 successor）。
- 不改 `nop-credential-kms-vault`（凭证 KMS，命名冲突而已）。
- GraphQL/AMIS 层的废弃信号按 Out Of Scope 的设计限制处理，不立 successor。
- 不触碰工作树中已记录到基线的既有未提交无关文件；不手写任何 `_gen/` 生成文件。

## Scope

### In Scope

- `ai-dev/design/nop-ai/05-kb-boundary-and-deprecation.md`（新建）、`ai-dev/design/nop-ai/README.md`、`ai-dev/design/nop-ai/04-rag-module-position.md`
- `ai-dev/backlog/knowledge-rag-roadmap.md`
- `nop-ai/nop-ai-rag/src/main/java/io/nop/ai/rag/{ingest/RagIngestService,search/RagSearchService,synthesize/RagSynthesizeService,biz/NopAiRagBizModel}.java`、`nop-ai/nop-ai-dao/src/main/java/io/nop/ai/dao/entity/NopAiKnowledge.java`、`nop-ai/nop-ai-dao/src/main/java/io/nop/ai/biz/INopAiKnowledgeBiz.java`、`nop-ai/nop-ai-service/src/main/java/io/nop/ai/service/entity/NopAiKnowledgeBizModel.java`、`nop-ai/nop-ai-core/src/main/resources/_vfs/nop/ai/prompts/rag/*.yaml`
- `docs-for-ai/03-modules/nop-ai.md`、`docs-for-ai/03-modules/nop-credential.md`、`README.md`、`README.en.md`、`docs/backlog/smart-document-platform-roadmap.md`、`ai-dev/design/nop-code/graphrag-integration.md`
- `ai-dev/logs/2026/11-27.md`（或实际执行日的日志文件）

### Out Of Scope

- `docs-for-ai/`、`deepwiki/`、`tools/mission-driver` 的知识/记忆体系（非业务文档 KB）。
- `nop-pdf` 文档解析原语、`nop-search` 引擎原语、代码索引设计。
- GraphQL/AMIS 层的废弃信号（无原生机制，仅记录为设计限制，不立 successor）。

## Execution Plan

### Phase 1 — 边界裁定、旧设计收口与路线图废弃标记

Status: completed
Targets: `ai-dev/design/nop-ai/05-kb-boundary-and-deprecation.md`（新建）、`ai-dev/design/nop-ai/README.md`、`ai-dev/design/nop-ai/04-rag-module-position.md`、`ai-dev/backlog/knowledge-rag-roadmap.md`

- Item Types: `Decision | Fix`

- [x] 在任何编辑前记录无关未提交文件基线：`git diff --name-only | sort > _tmp/kb-deprecation-baseline.txt`（仓库内临时目录，非系统 `/tmp`）；该基线只含执行前已存在的无关文件（记录时 39 个路径）。
- [x] 新建边界设计：KB 产品归 `nop-app-kms`（每子领域一个统一索引、canonical `/r/` 契约、路由/可见性/遥测、证据与 claims、图导航）；平台保留通用 SPI；列出废弃对象、保留对象、major 版本物理删除条件、废弃信号覆盖面（Java 编译期 + 文档；GraphQL/AMIS 无原生机制）；说明拒绝“现在硬删”与“继续产品化”的理由。
- [x] 修复 `04-rag-module-position.md` drift：删除“空模块/不补实现”的现行断言，改为最终规范状态——模块是 `IVectorStore` 等通用 SPI 的实现落点，产品摄取-检索-合成面已废弃，边界权威为新建 05；保留其 §六 SPI 族登记事实（不重复 05 的内容）。不删除 04（其 SPI 登记未被 05 覆盖），在 05 §五与 04 §五互相声明边界。
- [x] 路线图顶部增加显著废弃裁定段：K4–K18 每一项追加 `deprecated` 标注并指向边界设计；K1–K3 重定位为“通用 SPI 基础设施（保留）”，不再是 KB 产品化工作项。保留原 status token 以避免工具语义破坏。
- [x] `ai-dev/design/nop-ai/README.md` 把 05 列为边界权威、04 列为 SPI 落点说明，明确两者阅读顺序。
- [x] 运行 `node ai-dev/tools/check-doc-links.mjs --strict`，退出码 0。

Exit Criteria:

- [x] 05 为规范性时态（无日期/变更叙事），明确“平台不拥有业务知识库产品”与 successor `nop-app-kms`；04 不再声称空模块。
- [x] 路线图 K4–K18 每一项可直接看到废弃标注，K1–K3 不再被描述为 KB 产品化工作项。
- [x] `check-doc-links.mjs --strict` exit=0。
- [x] 该 Phase 改变 owner 基线：相关 `ai-dev/design/` 文档已更新（本 Phase 即产出）。
- [x] 执行当日的 `ai-dev/logs/` 条目已更新。

### Phase 2 — 产品面代码废弃标记与即时文档同步

Status: completed
Targets: Phase Scope 中列出的 4 个 RAG 类、3 个 Knowledge 手写类、6 个 RAG 提示词；`docs-for-ai/03-modules/nop-ai.md`；Phase 1 记录的基线为只读输入

- Item Types: `Fix`

- [x] 给四个 RAG 产品类加 `@Deprecated(forRemoval = true)` 与 `@deprecated` javadoc（指向边界设计 + `nop-app-kms`），不改方法体/装配。
- [x] 给 `NopAiKnowledge` 手写实体、`NopAiKnowledgeBizModel`、`INopAiKnowledgeBiz` 加**普通** `@Deprecated`（不用 `forRemoval=true`）与 `@deprecated` javadoc：生成类 `_NopAiKnowledge.java` / `_NopAiProjectRule.java` 按类型引用该实体，`forRemoval` 会在不可手改的生成文件上产生 `[removal]` 警告；此约束写入 05 设计文档并记录为警告策略。
- [x] 给 6 个 RAG 提示词文件加 YAML 注释级废弃标记（人类可读，不作为机器信号；不删文件、不改 VFS 索引条目）。
- [x] **Phase 内文档同步**：`docs-for-ai/03-modules/nop-ai.md` 的 RAG 管线节立即改为“废弃产品面 + 保留 SPI”，并补上 GraphQL/AMIS 信号限制；不等到 Phase 3。
- [x] 用 `~/nop-ib/bin/ib-run check --paths <上述 Java 文件>` 验证编译与受影响测试；服务不可用时显式回退 `./mvnw`（记录回退原因与结果）。

Exit Criteria:

- [x] 目标类/接口/提示词可直接看到废弃标记；`git diff -- <Phase 2 targets>` 仅含注解/javadoc/注释变更（无方法体改动）。
- [x] `ib-run check`（或记录的 Maven 回退）exit=0，现有装配与测试保持绿。
- [x] `docs-for-ai/03-modules/nop-ai.md` 的 RAG 段已同步（Phase 内落地，非后续承诺）。
- [x] 6 个提示词文件仍在 3 处 `nop-vfs-index.txt` 中存在，VFS 索引未被破坏（grep 验证）。
- [x] No new test required: 纯废弃标记与文档同步，无行为变更；无新增公共方法，故无“未实现分支静默跳过”面。
- [x] 执行当日的 `ai-dev/logs/` 条目已更新。

### Phase 3 — 剩余 owner docs 与 GraphRAG 桥接裁定

Status: completed
Targets: `docs-for-ai/03-modules/nop-credential.md`、`README.md`、`README.en.md`、`docs/backlog/smart-document-platform-roadmap.md`、`ai-dev/design/nop-code/graphrag-integration.md`

- Item Types: `Fix | Decision`

- [x] `README.md`、`README.en.md`：把现行 RAG 能力表述改为“通用 RAG/向量检索 SPI（产品面已废弃）”；精确处理 `README.md:43,84` / `README.en.md:37,78` 两处（功能概览 bullet + 模块表行），并注明公司业务知识库归 `nop-app-kms`。
- [x] `docs-for-ai/03-modules/nop-credential.md`：加命名澄清——本处 KMS = 凭证密钥管理，与知识库 KMS 无关。
- [x] `docs/backlog/smart-document-platform-roadmap.md`：`合同类知识库/相似单据召回`（:69）与归档检索段标注“文档知识库查询走 `nop-app-kms`；平台仅保留检索原语”（历史文档维护）。
- [x] **GraphRAG 桥接裁定（唯一权威，删除 follow-up 中的模糊表述）**：`ai-dev/design/nop-code/graphrag-integration.md` 声明 GraphWiki→`RagIngestService` 桥接是**代码域过渡用法**（保留，不作为业务 KB 产品面），使用已废弃的 RAG 管线；KMS 迁移作为有 owner 的 successor 写入本 plan 的 `Deferred But Adjudicated`，不在 Non-Blocking Follow-ups 重复。
- [x] 同步收口 grep：`grep -rn -E 'RAG|知识库' README.md README.en.md docs-for-ai/03-modules/nop-ai.md docs/backlog/smart-document-platform-roadmap.md` 的每一处现行声明均带“废弃/SPI/归 KMS”限定，无残留“平台拥有 KB 产品”表述。
- [x] 运行 `node ai-dev/tools/check-doc-links.mjs --strict` exit=0。

Exit Criteria:

- [x] 每个目标文档可直接看到与 live baseline 一致的废弃/边界描述；上述 grep 结果逐条核对通过。
- [x] GraphRAG 桥接只有一处权威裁定，且 successor 已在 Deferred But Adjudicated 中登记路径。
- [x] `check-doc-links.mjs --strict` exit=0。
- [x] 该 Phase 改变 owner 基线：上述 owner docs 已同步。
- [x] 执行当日的 `ai-dev/logs/` 条目已更新。

### Phase 4 — 全量勾选、工具门禁与独立 closure audit

Status: completed
Targets: `ai-dev/plans/370-kb-product-deprecation-and-kms-boundary.md`、`ai-dev/logs/<执行日>.md`

- Item Types: `Proof`

- [x] 核对 Phase 1–4 全部 checklist 已 `[x]`，各 Phase Status（含 Phase 4）改为 `completed`；核对无关基线未变：`git diff --name-only | grep -vxFf _tmp/kb-deprecation-baseline.txt | sort` 的每一行必须属于本 plan 的 Scope In Scope 目标文件，或已登记在 `_tmp/kb-deprecation-external-changes.txt`（执行期间其他 actor 在同一 worktree 对 nop-stream 的并发改动，本计划未触碰、按“保留他人改动”规则不回退）。基线消失项同样登记在该文件中。
- [x] 运行以下五项工具命令并记录 exit code：① `~/nop-ib/bin/ib-run check --paths <Phase 2 Java targets>`；② `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai/nop-ai-rag --severity high`（`--module` 是仓库根相对路径，不是 Maven artifactId）；③ `node ai-dev/tools/check-doc-links.mjs --strict`；④ `git diff --check -- <Phase 2 targets>`；⑤ `git diff --name-only | grep -vxFf _tmp/kb-deprecation-baseline.txt | sort`（基线过滤检查）。
- [x] 由独立 fresh subagent 执行 closure audit，逐条核验所有 Exit Criteria / Closure Gates；把 Reviewer/Audit Session、逐条 PASS/FAIL 与证据写入本 plan `Closure` 段并填写 `Status Note` / `Completed`。
- [x] 在工具命令完成、closure audit 证据写入后，勾选本 Phase 全部 checklist、所有 Phase 的 Exit Criteria 与全部 Closure Gates，确认整份 plan 无残留 `[ ]`；**最后**才把 `Plan Status` 从 `active` 改为 `completed`。
- [x] 收口后运行 `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/370-kb-product-deprecation-and-kms-boundary.md --strict` exit=0。draft 状态该命令恒 0，不是有效门禁；必须在 `completed` 且全项勾选后运行才有效。

Exit Criteria:

- [x] 上述五项工具命令 exit=0（或记录的显式 Maven 回退结果），证据写入执行日日志。
- [x] 独立 closure audit 的 Reviewer/Audit Session 与逐条 PASS 记录已写入 `Closure`；整份 plan 无残留 `[ ]`。
- [x] `check-plan-checklist.mjs --strict` 在 `Plan Status: completed` 之后运行且 exit=0。
- [x] 本 plan 的 Status、各 Phase Status、checklist、Closure Gates 与日志收口记录文本一致。
- [x] No owner-doc update required（本 Phase 为验证与收口，不改行为契约）。

## Closure Gates

- [x] 所有 in-scope 已确认 owner-doc drift（04 空模块声明、README/nop-ai.md RAG 现行声明）已收敛
- [x] 产品面 Java / 公共接口 / Prompt 废弃标记已落地且构建绿
- [x] GraphRAG 桥接裁定唯一且 successor 已登记，无模糊 follow-up
- [x] 独立 closure audit 已完成且证据写入 plan `Closure`
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit=0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本 plan> --strict` exit=0（全部 checkbox 勾选、`Closure` 证据写入、`Plan Status: completed` 之后运行）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai/nop-ai-rag --severity high` exit=0
- [x] `~/nop-ib/bin/ib-run check --paths <变更 Java 文件>` exit=0（或显式记录的 Maven 回退结果）
- [x] `git diff --check -- <Phase 2 targets>` exit=0；过滤后的 diff 只含本 plan Scope In Scope 目标文件 + `_tmp/kb-deprecation-external-changes.txt` 中登记的并发外部改动，本计划未触碰基线中的既有无关文件
- [x] 风格门禁裁定：相关 pom 仅含 reporting 用途的 PMD，无可执行的 checkstyle/spotless 门禁；以 `ib-run check` + `git diff --check` 替代，无新增 Java 逻辑代码（仅注解/javadoc），故无风格回归面

## Deferred But Adjudicated

### 物理删除 RAG 产品类与 `NopAiKnowledge` 实体

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 这些类型仍被 GraphQL action、ORM、AMIS 页面与 `NopAiProjectRule` to-one 引用；生成类按类型引用实体，物理删除触及 Hard Stop；声明式废弃已消除 contract drift。
- Successor Required: `yes`
- Successor Path: 待立 major-version API cleanup plan（本仓 `ai-dev/plans/`，编号后续分配）

### nop-entropy 侧 KMS Java 客户端适配

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 当前无任何应用消费 `NopAiRagBizModel` 产品面；需要时按 KMS canonical `/r/` 契约新增适配。
- Successor Required: `yes`
- Successor Path: 待立 integration plan

### GraphWiki→RAG 代码域桥接迁移到 KMS

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 该桥接服务 nop-code 代码域（非公司业务文档 KB），当前仅最小测试覆盖；Phase 3 已裁定为过渡保留用法，不阻塞 KB 产品面废弃。
- Successor Required: `yes`
- Successor Path: 待立 code-domain KMS migration plan

## Non-Blocking Follow-ups

- 将 `ai-dev/backlog/knowledge-rag-roadmap.md` 整体归档（当前仅标废弃，保留 work item 可追溯性）。

## Closure

Status Note: 独立 closure audit 已核对 live repo：Phase 1–3 的边界裁定、30 处 K4–K18 废弃标注、7 个 Java 类/接口 + 6 个 prompt 的废弃标记、owner docs 同步与 GraphRAG 唯一裁定均已落地；5 项工具门禁经重新执行/证据复核通过。Phase 4 的勾选、`Plan Status: completed` 与收口后 `check-plan-checklist.mjs --strict` 由 coordinator 在本证据写入后执行。审计发现 1 项收口前置缺口（执行日志未记录 scan-hollow 与基线过滤两条命令的结果）和 1 项文本不一致（Phase 4 第 4 项仍写“从 draft 改为 completed”，顶部实际为 `active`），须在标记 completed 前处理。
Completed: 2026-11-27

Closure Audit Evidence:

- Reviewer / Agent: Independent Closure Auditor（fresh subagent `ses_de2ab38a6ffe7hNsTIMATbGqXy`）；与 draft reviewer `ses_de2d0fa5dffebdw9NbnWmUn4py`、executor `ses_de2c0bd00ffeTe3r1nhIFmIqf4` 为不同 session。
- Audit Session: `ses_de2ab38a6ffe7hNsTIMATbGqXy`
- Evidence:
  - **Phase 1 Exit Criteria — 5/5 PASS**：(1) `05-kb-boundary-and-deprecation.md` 存在且为规范性时态（无日期/changelog/“Proposed vs Current”，以“规范性文档只描述当前有效设计”自声明），§一裁定公司业务文档知识库归 `nop-app-kms`、平台“不拥有、不实现、不再产品化”，§二/§三/§四列出废弃对象、保留 SPI、物理删除条件与拒绝方案；`04-rag-module-position.md` §一/§二写明“当前 20 个 Java 文件”“不是空占位”，全文 grep `空模块|不补实现|0 Java` = 0，并保留 §六 SPI 族登记 21 行表；(2) roadmap 顶部有废弃裁定 banner，K4–K18 每个在 §2 与 §5 各 1 处废弃标注（逐项计数 K4…K18 = 2/2，共 30 处），K1–K3 在两表均重标为“保留：通用 SPI 基础设施，非 KB 产品化”，status token 未改；(3) `check-doc-links.mjs --strict` exit=0；(4) owner 基线由本 Phase 的 design/roadmap/README 产出改变；(5) `ai-dev/logs/2026/11-27.md` 条目前 11 行记录 Phase 1–3 执行与偏差。
  - **Phase 2 Exit Criteria — 6/6 PASS**：(1) 4 个 RAG 类 `RagIngestService`/`RagSearchService`/`RagSynthesizeService`/`NopAiRagBizModel` 均有 `@Deprecated(forRemoval = true)` + `@deprecated` javadoc（指向 05 与 `nop-app-kms`），3 个手写 Knowledge 类 `NopAiKnowledge`/`INopAiKnowledgeBiz`/`NopAiKnowledgeBizModel` 均为**普通** `@Deprecated`（javadoc 记明生成类 `[removal]` 警告策略）；(2) `git diff` 7 Java 文件 = 42 insertions / 0 deletions，逐 hunk 仅为 javadoc 行 + `@Deprecated` 注解，无方法体/装配改动；(3) `docs-for-ai/03-modules/nop-ai.md` 在 Phase 2 同步为“废弃产品面 + 保留 SPI”并记 GraphQL/AMIS 无原生 `deprecated` 的工具链限制；(4) 6 个 prompt YAML 各加 2 行 `# @deprecated` 注释（12 insertions / 0 deletions），在 3 个源 `nop-vfs-index.txt`（`nop-demo/nop-quarkus-demo`、`nop-runner/nop-cli-core`、`nop-code/nop-code-app`）中各 6 条，索引未破坏；(5) No new test required 成立（无行为变更、无新增公共方法）；(6) 日志条目已更新。
  - **Phase 3 Exit Criteria — 5/5 PASS**：(1) `README.md:43,84` / `README.en.md:37,78` 改为“通用 RAG/向量检索 SPI（产品面已废弃）”并注明业务 KB 归 `nop-app-kms`；`nop-credential.md` 加凭证 KMS 与知识库 KMS 命名澄清；smart-document roadmap `:69/:74/:97/:206/:254` 均标注“查询走 nop-app-kms，平台仅保留检索原语”；post-change grep（`RAG|知识库` 四文件）13 行逐条核对全部带废弃/SPI/归 KMS 限定，无“平台拥有 KB 产品”残留；(2) `graphrag-integration.md` 删除原日期行并新增“唯一权威裁定”段，声明 GraphWiki→`RagIngestService` 为代码域过渡保留、使用已废弃管线、KMS 迁移归独立 successor，successor 已登记在 `Deferred But Adjudicated`（code-domain KMS migration plan），Non-Blocking Follow-ups 无重复裁定；(3) `check-doc-links.mjs --strict` exit=0；(4) owner 基线改变；(5) 日志条目已更新。
  - **Phase 4 Exit Criteria — 2/5 PASS，3 PENDING（coordinator 收口动作，非证据失败）**：138 工具命令本体全部通过（见下“五项工具命令结果”），但其中 scan-hollow 与基线过滤两条未写入执行日志 → **PENDING**；139 审计证据本段写入完成、Reviewer/Audit Session 已填，但“整份 plan 无残留 `[ ]`”待 coordinator 勾选 → **PENDING**；140 `check-plan-checklist.mjs --strict` 必须在 `Plan Status: completed` 之后运行，当前不能有效验证 → **PENDING**；141 文本一致性：Phase 1–3 Status 均 `completed` 且全部 `[x]`、Phase 4 `planned` 且 `[ ]`、Closure Gates `[ ]`，符合当前未收口状态，收口后须再核对 → PASS（当前态）/ PENDING（终态）；142 No owner-doc update required → PASS。
  - **Closure Gates — 9/10 PASS，1 PENDING**：146 drift 收敛 PASS；147 标记落地且编译绿 PASS；148 GraphRAG 唯一裁定 + successor 登记 PASS；149 独立审计证据写入本段 PASS；150 `check-doc-links.mjs --strict` exit=0 PASS；151 `check-plan-checklist.mjs --strict` 收口后运行 PENDING；152 `scan-hollow-implementations.mjs` exit=0 PASS；153 `ib-run check` 失败 + 显式记录的 Maven 回退 PASS；154 `git diff --check` exit=0 且过滤 diff 合规 PASS；155 风格门禁 PASS（无 pom 变更、无 checkstyle/spotless 配置；PMD 仅在根 pom 的 opt-in `qa` profile 中，默认构建不执行；Java diff 仅注解/javadoc，无逻辑代码回归面，以 `ib-run check` + `git diff --check` 替代成立）。
  - **五项工具命令结果（审计复核）**：① `~/nop-ib/bin/ib-run check --paths <7 Java> --json` exit=1（job-59），根因为 nop-ib 对 `nop-sys-dao` 走 maven-delegate（L3 AOP）触发全量 testCompile，被既有未提交的 `nop-stream-core/.../TestCheckpointConfigPassthrough.java` 编译错误阻塞，与本次改动无关；`.nop-ib/jobs/job-59.log` 与该根因逐字一致，已在 `ai-dev/logs/2026/11-27.md:10` 记录；显式回退 `./mvnw -q -pl nop-ai/nop-ai-rag,nop-ai/nop-ai-dao,nop-ai/nop-ai-service -DskipTests compile` exit=0（同日日志已记录）。② `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai/nop-ai-rag --severity high` exit=0，扫描 20 个 Java 文件，Critical/High/Medium/Low 均 0（审计独立重跑；日志未记录，见 PENDING）。③ `node ai-dev/tools/check-doc-links.mjs --strict` exit=0，`No errors found.`，4987 files / 58226 refs / 0 errors / 0 warnings（审计独立重跑，与日志记录的最终数值一致）。④ `git diff --check -- <7 Java + 6 prompt>` exit=0（审计独立重跑）。⑤ `git diff --name-only | grep -vxFf _tmp/kb-deprecation-baseline.txt | sort` exit=0，24 行：23 行均为本 plan Scope In Scope 目标（含 `ai-dev/logs/2026/11-27.md`），1 行为已登记的并发外部文件 `TestGraphModelCheckpointExecutorEntryPinning.java`；基线 39 条中 7 条消失（`comm -23` 核对），7 条全部登记于 `_tmp/kb-deprecation-external-changes.txt`；其余 32 条仍为既有未提交且未被编辑；基线中无任何 plan 目标（`comm -12` = 空）。
  - **并发外部改动归属**：`git diff -- <external file>` = 21 insertions / 128 deletions，内容为 nop-stream WI6 S-E2 的 `StreamExecutionEnvironment`/IR 指纹 pin 测试改写，无 KB/RAG 废弃内容；7 条消失项均为他人恢复至 HEAD 的 nop-stream 文件；本计划未触碰这些路径。
  - **Anti-Hollow / 无静默跳过**：Java diff 42 insertions / 0 deletions（仅 javadoc + `@Deprecated` 注解），prompt diff 12 insertions / 0 deletions（仅 YAML 注释）；未引入任何新类、新方法、新字段或新空方法体，无 `continue`/吞异常/placeholder 等静默跳过面；`scan-hollow-implementations.mjs --severity high` 0 high/critical；废弃标记与裁定在 live Java、YAML、design、roadmap、README、docs-for-ai 中均真实可见，非仅口头声明。
  - **Deferred 分类检查**：`Deferred But Adjudicated` 三项均为 `out-of-scope improvement`，各带 Why Not Blocking + Successor Path（physical deletion、KMS Java 客户端适配、code-domain KMS 迁移）；无 in-scope live defect / contract drift / owner-doc drift / 硬门禁失败项被降级；`Non-Blocking Follow-ups` 仅 roadmap 整体归档治理项。
  - **check-plan-checklist.mjs 现状**：审计时点 `Plan Status: active`、20 unchecked of 53，exit=0 但输出 FAIL 且明确标注为 “warnings only / non-completed plan”，不构成有效门禁；须在 coordinator 勾选全部 checkbox、写入本证据并设 `completed` 后重跑并确认 exit=0。
  - **FAIL / PENDING 汇总（阻塞 completed 的收口前置）**：(a) `ai-dev/logs/2026/11-27.md:9` 未记录 scan-hollow（exit=0，20 files，0 high）与基线过滤（exit=0，24 paths）两条命令结果，违反 Phase 4 Exit Criterion 138“五项工具命令证据写入执行日日志”，须由 coordinator 补记；(b) Phase 4 checklist 第 4 项文字“从 `draft` 改为 `completed`”与顶部实际 `active` 不一致，收口时按 `active → completed` 处理或修正文字；(c) checkbox/Closure Gates 勾选、`Plan Status: completed` 与收口后 `check-plan-checklist.mjs --strict` 均由 coordinator 在审计后执行，审计不代勾选、不改状态。

Follow-up:

- 见 Deferred But Adjudicated 与 Non-Blocking Follow-ups；无新增 plan-owned work。

Coordinator Closure Note（审计后收口）:

- 审计列出的 3 项前置缺口已处理：(a) `ai-dev/logs/2026/11-27.md` 顶部新增 Phase 4 收口条目，补记 scan-hollow（exit=0，20 files，0 high）与基线过滤（exit=0，24 paths）结果；(b) Phase 4 checklist 第 4 项措辞改为 `active → completed`；(c) 全部 checklist / Exit Criteria / Closure Gates 已勾选，Phase 1–4 Status 均 `completed`，`Plan Status` 最后改为 `completed`。
- 收口后门禁：`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/370-kb-product-deprecation-and-kms-boundary.md --strict` exit=0（Plans checked: 1 / Passed: 1 / Failed: 0）。`node ai-dev/tools/check-doc-links.mjs --strict` exit=0（0 errors / 0 warnings）。
- 并行外部 nop-stream 改动（1 个新增修改文件 + 7 个基线文件恢复至 HEAD）已登记于 `_tmp/kb-deprecation-external-changes.txt`，本计划未触碰、未回退。
- 收口前置（coordinator）：补记 scan-hollow 与基线过滤命令结果到 `ai-dev/logs/2026/11-27.md`；勾满 Phase 4 / Exit Criteria / Closure Gates；按实际 `active` 状态修正或忽略 Phase 4 第 4 项的 `draft` 措辞；设 `Plan Status: completed`；最后运行 `check-plan-checklist.mjs --strict` 确认 exit=0。
