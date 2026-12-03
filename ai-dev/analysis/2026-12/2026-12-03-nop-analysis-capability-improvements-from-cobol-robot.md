# `nop-entropy` 代码与系统分析能力改进建议报告（对标 `cobol-robot` 技能与工具体系）

> Status: open
> Date: 2026-12-03
> Scope: `nop-code/`、`nop-graph/`、`nop-tools/`（`nop-lint`/`nop-bytecode`/`nop-treesitter`/`nop-refactor`/`nop-ib`）、`nop-metadata/`、`nop-duckdb/`、`nop-format/`（`nop-pdf`/`nop-ooxml`）、`nop-runner/nop-cli`、`nop-ai/`（`nop-ai-code-analyzer`/`nop-ai-toolkit`/`nop-ai-agent`）、`nop-deepwiki` 对标 `c:/workspace/cobol-robot` 全套 22 个技能与工具链
> Conclusion: `nop-entropy` 应在不破坏既有 Maven DAG、安全门禁与核心 ADR 的前提下，按「清零 6 项活体缺陷 + 建立诚实信封与稳定身份 → 打通跨层/过程内/元数据血缘/静动合流 → 沉淀分层标注与百科/控制台闭环」三阶段整合既有孤岛资产。

---

## 1. Context / 背景与目标

本报告旨在回答一个核心架构问题：**对照 `c:/workspace/cobol-robot` 中 22 个 AI 协作技能的真实工业使用场景及其底层工具组合，`nop-entropy` 当前的代码与系统分析能力存在哪些活体缺陷与结构性缺口，应如何在遵守既有架构约束、安全门禁与 Maven 依赖边界的前提下系统演进？**

### 核心判断（3 条）

1. **`nop-entropy` 已有丰富的纯 Java 分析底座，但处于严重"能力孤岛"状态**：`nop-code`、`nop-graph`、`nop-treesitter`、`nop-lint`（含 `JavaTypeResolver` 与 `NodeTscBridge`）、`nop-bytecode`、`nop-ib`、`nop-metadata`、`nop-duckdb`、`nop-format`（`nop-pdf`/`nop-ooxml`）与 `ai-dev/tools/` 机械门各自成型，但 `nop-code` 对 `nop-metadata`/`nop-lint`/`nop-bytecode` 零联动，`nop-ai-toolkit` 对 `nop-code`/`nop-lint`/`nop-bytecode` 零原生执行器，`nop-cli` 缺失 `code`/`bytecode` 子命令。
2. **源码核实暴露 6 项 P0 级活体缺陷/未接线资产与"诚实信封"真空**：`NopCodeUsage` 对 `CALL`/`ANNOTATES`/`EXTENDS`/`IMPLEMENTS` 均写入错位主键；`TESTED_BY` 仅自标注测试符号本身（且被存量测试钉死）；`JavaFileAnalyzer` 仅配 `ReflectionTypeSolver` 导致跨文件调用大面积丢失且漏计 `unresolvedCalls`；`Bfs.traverseFiltered`/`PathQueryExecutor` 存在逻辑缺陷且缺双点最短路/k-最短路；`EntryPointScorer` 跳过 `FUNCTION`；`DbCodeRelationGraph`/`FrameworkPatternDsl`/`LlmSemanticEdgeExtractor` 已实现却零生产接线；`nop-code-api/dto/` 35 个 DTO 类（另含 1 个枚举 `FileTreeNodeType`）中仅 `SurprisingConnectionDTO` 含 `confidence`，35 个均无 `truncated`/`limitations`/`blindSpots`/`precision`。
3. **对标 `cobol-robot` 的核心价值在于"分析工程化闭环"，而非机械照搬 COBOL 特性**：应吸收其经实战验证的 7 条跨语言原则与 4 套 Skill↔Tool 交互协议，同时**严格守住本仓依赖与安全红线**（`nop-bytecode` 零 `nop-*` 运行时依赖、`nop-ib` IB-G1/IB-G5 禁入发布模块 classpath、`nop-code-flow` 单依赖 `nop-code-core`、`nop-cli-core → nop-ai-toolkit` 无环、`check-ai-tool-executor-boundary.mjs` Gate ④、`nop-graphql-core` 零非必要入侵），并将 5 项触碰 `nop-code/00-vision.md` 既有裁定的变更显式提交人类架构师审批。

---

## 2. 证据底账（Evidence Ledger）

> 下表全部事实均经双方仓源码、POM、ORM 与规范文档逐行核实。

### 2.1 `cobol-robot` 侧核心证据

| # | 事实摘要 | 精确锚点 |
|---|---|---|
| R1 | 项目定位为 AI 辅助 COBOL 开发与治理框架，全流程串联「引入源码→测试基线→覆盖率深驱→文档/知识→规则逆向→需求/合规/影响/设计→实现回归」 | `c:/workspace/cobol-robot/AGENTS.md:3-4`、`docs/context/project-context.md:5-28` |
| R2 | 总分析策略确立 5 条不可违反红线：解析单点（仅 `cobol-cli`）、事实可复算（`_gen/`）、标注只写保留层（`analyzed/tables` 等与骨架物理隔离）、结论必须带源码行锚、机械门优先于 AI 自评 | `c:/workspace/cobol-robot/docs/guides/analysis-strategy.md:14-35, 59-94` |
| R3 | 技能体系共 22 个技能，分为 7 层（规划/接入/测试编写/覆盖率与变异/知识与百科/规格逆向/变更与合规 + 产品手册），严格划分「静态可能 / 动态实走 / 业务应然」三层认知边界 | `c:/workspace/cobol-robot/.agents/skills/README.md:9-46, 156-180`、`business-rule-reverse/SKILL.md:148-158` |
| R4 | `cobol-cli analyze` 具备 20+ 拓扑编排静态引擎（`ir-dump`/`cfg-dump`/`call-graph`/`dead-code`/`range-checks`/`control-flow-checks`/`lifecycle-checks`/`file-io-checks`/`alias-view-checks`/`sql-checks`/`eng4-cics`/`taint`/`xref`/`rule-candidate`/`decision-branch`/`entity-catalog`/`type-checks`/`program-summary`/`fusion-report`），引擎级失败隔离写入报告第九节，缺 copybook 降级纳入并在 `analysis.json` 输出 `blindSpots[]` | `c:/workspace/cobol-robot/cli/user-guide/static-analysis.md:59-82, 99-119` |
| R5 | `analyze query` 提供 20+ 专项查询（`--guards`/`--defuse`/`--slice-use`/`--effects`/`--pseudo-fsm`/`--enums`/`--desugar`/`--paragraph-context`/`--health`/`--impact`/`--trace`/`--path`/`--unbound`），统一 JSON Envelope v2（`schemaVersion`/`status: complete\|partial\|degraded`/`limitations[]`/`truncated`/`factsDigest`/`optionsDigest`），读侧校验触发 `STALE_SOURCE` fail-closed 拒载 | `c:/workspace/cobol-robot/cli/user-guide/static-analysis.md:141-302`、`cross-layer-lineage.md:22-43` |
| R6 | `facts-export` 为四族实体与语句发射行号无关规范身份 `specId` + 内容锚 `nodeHash`（源插入行不漂移），并提供 `statement-anchor-map.json` 旧锚↔新 ID 映射 | `c:/workspace/cobol-robot/cli/user-guide/codegraph.md:44-59` |
| R7 | 覆盖率深驱演化出 Rung 0–3 仪器梯：`exec-union-census`（全舰队 `.exec` 并集 + 四桶暗行归因）→ `paragraph-census`（弱/强可达双判据）→ `guard-chain` / `path-slicer --frontier`（后支配树控制依赖链 + 字面量约束剪枝）→ `field-facts` / `k-path-query`（Yen k-最短路）→ `exec-line-diff`（桩/夹具变更时防归属重聚漂移的逐案行集差分）→ `cobol-trace.mjs digest`（流式 GB 级 JSONL v4 决策门剖面）→ `reconcile`/`differential` 静动对账；同时严守不改生产源码、以测试侧影子层/假设层四件套同步门推进 | `c:/workspace/cobol-robot/.agents/skills/coverage-deep-drive/SKILL.md:74-190, 260, 266`、`coverage-deep-drive/references/engine-static-faces.md:56-99, 166-203`、`tools/ssa/README.md:15`、`cli/user-guide/trace-observability.md:62-194` |
| R8 | 字段级血缘（`tools/lineage`）统一双粒度图（粗粒度单元 + 细粒度 FIELD 槽位），支持 `--split-fine` 分片、人工 `field-links` 覆盖层、`field-states` 与 `toStory`；`cobol-business-flow-narrative` 在此基础上定义 8 段单字段生命周期、成对关系文档（`[证]`/`[推]` 分栏 + 抽验推翻留档防回潮）、锚程序子链裁剪防闭包爆炸、读写注册表↔血缘边交叉对账与 stub 证据免责 | `c:/workspace/cobol-robot/tools/lineage/README.md:1-160, 200-277`、`cobol-business-flow-narrative/SKILL.md:41-82, 151-249` |
| R9 | 仓库百科（`cobol-deepwiki`）坚持 Phase 2 零读源码产出有界 `evidence-summary.yaml`（双口径出度排枢纽），Phase 5 机械重写引用 + `recount-coverage` + `check-wiki --strict --verify-claims`；`ui-user-manual` 通过可重放配方 + DOM 标注覆盖层 + UI 构建指纹门维护截图标注式用户手册 | `c:/workspace/cobol-robot/.agents/skills/cobol-deepwiki/SKILL.md:109-236`、`tools/cobol-deepwiki/README.md:1-100`、`ui-user-manual/SKILL.md:49-111` |
| R10 | 业务概念地图用 4 视图机械投票聚类 + 文档-代码三清单对账；业务问题清册定义了 6 类机械业务信号面与角色分栏（注：其 `logic-blocks.yaml` 与 `collect/gen/validate-question-catalog.mjs` **当前为规划未落位态**，现行以带 `discipline.temporary_seed: true` 的可复算命令背书运行） | `business-concept-map/SKILL.md:137-168`、`business-question-catalog/SKILL.md:32, 45-48, 73-74, 162-165`、`signal-to-question-taxonomy.md:16-34` |
| R11 | 测试编写与变异验证明确区分「行覆盖 ≠ 断言深度（D0–D4、`depth_ratio`、独立 oracle、链级/E2E 三段供数门）≠ 回归咬合力（mutant kill proof + 人工 `equivalent` 门）」；并沉淀了 4 套高复用 Skill↔Tool 协作协议（多假设隔离评审包、原始文档双盲共识、负证据与双闭包核验、真相优先级与口径戳） | `test-authoring/SKILL.md:37-84, 109-115, 167-193`、`mutation-testing/SKILL.md:42-103`、`copybook-reverse/SKILL.md:22-35, 58-71, 178-199`、`raw-document-processing/SKILL.md:66-160`、`compliance-analysis/SKILL.md:36-38, 132-139`、`work-planning/SKILL.md:177-180` |

### 2.2 `nop-entropy` 侧核心证据

| # | 事实摘要 | 精确锚点 |
|---|---|---|
| N1 | `nop-code` 含 15 子模块（版本 `1.0.0-SNAPSHOT`，未入 `nop-bom/pom.xml` 托管；根仓为 `2.0.0-SNAPSHOT`）、7 语言、ORM **13 个实体表**、GraphQL API 与集群分片/物化指标/多租户策略；`nop-graph` 独立提供 `IGraph` 与 11 类图算法 | `nop-code/pom.xml:17, 21-37`、`CodeLanguage.java:6-13`、`nop-code/model/nop-code.orm.xml:126-1054`、`docs-for-ai/03-modules/nop-code.md:3-49` |
| N2 | **活体缺陷 1（`NopCodeUsage` 多类关系主键反转）**：`saveFileResultInSession` 落库 `CALL` 写 `callerId`、`ANNOTATES` 写 `annotatedSymbolId`、`EXTENDS`/`IMPLEMENTS` 写 `subTypeId`，均非被引用目标；`CodeQueryService.findReferencedBy` 按 `symbolId IN (目标符号 id)` 查询导致语义反转；且 `NopCodeUsage.SYMBOL_ID` 为 `mandatory="true"` | `CodeIndexService.java:2138-2198`、`CodeQueryService.java:838-866`、`nop-code/model/nop-code.orm.xml:497` |
| N3 | **活体缺陷 2（`TESTED_BY` 空洞 + 存量测试固化 + 测试缺口失真）**：`CodeIndexService` 仅给测试文件内符号自标注 `TESTED_BY(symbolId=testSym.id)`（且被 `TestIndexNopXlangModule` 显式断言）；`FlowDetector.computeTestGap` 检查生产调用链是否含 `/test/` 路径（恒近 1.0）；`ChangeAnalyzer.computeTestCoverageGap` 硬编码返回 `0.30/0.05`（占风险权重 30%） | `CodeIndexService.java:2200-2228`、`TestIndexNopXlangModule.java:243-258`、`FlowDetector.java:380-395`、`ChangeAnalyzer.java:55-60, 394-406` |
| N4 | **活体缺陷 3（Java 跨文件求解盲区 + `unresolvedCalls` 漏计 + `READ`/`WRITE` 零提取）**：`JavaFileAnalyzer` 仅配 `ReflectionTypeSolver(true)`，跨文件业务调用 `expr.resolve()` 失败后 `calleeQualifiedName=null`，在 `ProjectAnalyzer.resolveCalls` 中既不计 `resolvedCalls` 也不计 `unresolvedCalls`（仅计 `totalCalls`）且落库时静默丢弃；`CodeFileAnalysisResult` 尚无 `CodeUsage` 模型与 `usages` 列表，全语言零提取 `READ`/`WRITE`/`TYPE_REFERENCE`/`OVERRIDES` | `JavaFileAnalyzer.java:87-95, 176-204, 407-427, 622-709`、`ProjectAnalyzer.java:417-436`、`ProjectStats.java:75-78`、`CodeFileAnalysisResult.java:18-25`、`CodeIndexService.java:2056-2060` |
| N5 | **活体缺陷 4（`nop-graph` 过滤遍历与路径查询 Bug + 最短路缺失）**：`Bfs.traverseFiltered` 先将 `target` 写入 `visited` 再判 `nodeFilter`；`PathQueryExecutor` 恒对起点 `start` 验边而非当前跳父节点；缺失双点 `shortestPath` 与 `kShortestPaths`（Yen） | `nop-graph/nop-graph-core/src/main/java/io/nop/graph/algorithm/Bfs.java:125-137`、`PathQueryExecutor.java:39-53` |
| N6 | **活体缺陷 5（多语言遗漏 + 单关系影响传播）**：`EntryPointScorer` 仅评 `METHOD`/`CONSTRUCTOR` 跳过 `FUNCTION`；`FlowDetector.SOURCE_EXTENSIONS` 缺 `.go/.rs/.cs`；5 个 Tree-sitter 适配器零 `hasError()` 检测；`CodeGraphService.getImpactAnalysis` 仅跑 CALLS-only `CodeCallGraph`（且 `CodeRelationGraph`/`DbCodeRelationGraph` 仅载 4 表不含 `USAGE`/`DEPENDENCY`，`ImpactPropagator` 缺 `edgeFilter`/路径证据/截断标志） | `EntryPointScorer.java:159-163`、`FlowDetector.java:214`、`GoCodeFileAnalyzer.java:58-77`、`CodeGraphService.java:420-452`、`CodeRelationGraphLoader.java:26, 94-101`、`DbCodeRelationGraph.java:29-31, 71-75`、`ImpactPropagator.java:39-101` |
| N7 | **活体缺陷 6（已实现资产零生产接线）**：`DbCodeRelationGraph`、`FrameworkPatternDsl`、`ConfigDrivenRouteConvention`、`LlmSemanticEdgeExtractor` 均仅止步单测；`JavaLanguageAdapter.getFileAnalyzer()` 直接 `new JavaFileAnalyzer()` 未透传 `IFrameworkRouteConvention` | `DbCodeRelationGraph.java:42`、`FrameworkPatternDsl.java:12`、`JavaLanguageAdapter.java:18-20`、`app-service.beans.xml:1-40`、`_lang-java.beans.xml:1-10` |
| N8 | **诚实信封与框架通道现状**：底层 `SymbolTable`/`CallGraph`/`CodeRelationGraph`/`ProjectAnalysisResult` 均有 `isTruncated()`，`ChangeAnalysisResult`（`NopCodeIndexBizModel.java:312-316`）已对外暴露 `truncated`，`SurprisingConnectionDTO`（`:21`）含 `confidence`；但 `nop-code-api/dto/` 全部 35 个 DTO 类（另含 1 枚举 `FileTreeNodeType`）均零 `truncated`/`limitations`/`blindSpots`/`precision`，且 `ProjectAnalysisResult.isTruncated()`/`ProjectStats.unresolvedCalls` 未被 `CodeIndexService` 读取持久化。此外实查 `GraphQLEngine.java:636-690`：**`GraphQLEngine.buildGraphQLResponse` 正常路径无写入自定义 GraphQL `extensions` 的通路**，而 `IServiceContext.getResponseHeaders()` 在 GraphQL 与 `/r/` REST 双通道均已原生透出 | `ImpactResultDTO.java:8-16`、`SurprisingConnectionDTO.java:12-23`、`ChangeAnalysisResult.java:13, 23`、`ProjectAnalyzer.java:208-221`、`nop-service-framework/nop-graphql/nop-graphql-core/.../GraphQLEngine.java:636-690` |
| N9 | **跨模块强孤岛 + Maven/安全/Schema 硬约束**：① `nop-code` 零引用 `nop-metadata`/`nop-lint`/`nop-bytecode`/`nop-ib`；`nop-ai-toolkit/tools/`（20 执行器）零代码分析执行器；`nop-cli`（`MainCommand.java:17-40`）无 `code`/`bytecode` 子命令，`nop-cli-core/pom.xml` 未引 `nop-bytecode` 且 `nop-pdf` 仅 `<scope>test</scope>`；`NopBytecodeMain.java:80-115` 传入 `--help` 报 exit 2；② **Maven 硬约束**：`nop-ib/pom.xml:24-25, 68-86`（IB-G1/IB-G5 禁入发布 classpath、shaded uber-jar）；`nop-bytecode/pom.xml:19, 38-40`（零 `nop-*` 运行时依赖，已入 `nop-bom:99`）；`nop-code-flow/pom.xml:11-27`（仅依赖 `nop-code-core`）；`nop-cli-core/pom.xml:160-163`（已依赖 `nop-ai-toolkit`）；`nop-ai-code-analyzer/pom.xml:18-44` 当前未依赖 `nop-code-lang-java`；③ **安全与门禁约束**：`GraphqlQueryExecutor.java:70-150` 经 `SsrfAddressGuard` 拦截 `localhost`/RFC1918 私网 IP；`check-ai-tool-executor-boundary.mjs:186-231` 硬编码扫描 `nop-ai/nop-ai-[^/]+/src/main/java/...`；④ **`nop-metadata` 硬约束**：`NopMetaTagLabel.entityId` 仅 `VARCHAR(32)`（`nop-metadata.orm.xml:3258`）、`NopMetaTagLabelBizModel.java:148-168` 审批触发仅认 `Manual/Derived/Propagated/Automated` 且经 `bizObjectManager.invoke("save")`、`NopMetaDataProductBizModel.java:31-34` 及 `propagateTags`/`suggestTags` 硬编码白名单仅限元数据实体、`NopMetaBusinessDomain` 无多态资产关联表 | 同左精确行号 |
| N10 | **本仓既有高价值可复用分析底座**：① `nop-bytecode` 方法内指令级 `MethodCfg` + deadline `ForwardSolver` + Nullflow/ResourceLeak；② `nop-lint-java` 多源根 `JavaTypeResolver`（`discoverSourceRoots` + `MAX_SOURCE_ROOTS=4096`）、`ScopeAnalyzer`、`MetricsEvaluator`、局部 `DefUseChain`/`ConstantPropagation`；③ `nop-lint-js` 常驻 `NodeTscBridge`（当前仅提供 `initProject`/`getTypeAtLocation`/`isTypeAssignableTo` 3 个 RPC，尚无 `getDefinitionAtLocation`）+ `nop-lint-nop` 规则库；④ `nop-ib` `UnitIndexer`/`ClassInfo`/`ScopePlanner`；⑤ `nop-metadata` SQL AST 列血缘 + 词汇表/业务域/审批流标签/契约/对账；⑥ `nop-treesitter` `ProvenSplit` 证明状态范式；⑦ `nop-code-core/incremental/`（`ManifestStore`/`IncrementalDetector`/`DependencyPropagator`）与 `nop-search-api`/`nop-ai-rag` 接线；⑧ `nop-duckdb`、`nop-xlang-debugger`、`nop-format/nop-pdf`（`PageTextExtractor`/`PdfOutlineExtractor`）+ `nop-ooxml-docx`、`nop-cli` 薄透传（`CliLintCommand`/`CliRefactorCommand`）、`nop-entropy-e2e/` Playwright 基建、`ai-dev/tools/` 30+ 机械门（含 `coverage-baseline.mjs`/`check-nop-code-invariants.mjs`） | `MethodCfg.java:15-39`、`ForwardSolver.java:19-98`、`JavaTypeResolver.java:93-160`、`NodeTscBridge.java:88-133`、`ClassInfo.java:11-31`、`docs-for-ai/03-modules/nop-metadata.md:5-60`、`nop-treesitter.md:132-293`、`CliLintCommand.java:10-37`、`CliExtractCommand.java:32-108`、`ai-dev/tools/coverage-baseline.mjs:1-50`、`check-nop-code-invariants.mjs:1-39` |
| N11 | **既有 ADR 边界**：① `nop-code/00-vision.md`：GraphQL-first 不增 MCP Server（§十）；集群式服务非单机本地工具（§六 #4）；新增边型（§六 #2）、不增独立边表（约束 #5）、ID 策略变更（§六 #5）需人决策；拒绝运行时分析（§四 L60, §七 L93）与交互式图可视化（§四 L63）；② `nop-refactor/00-vision.md` + `self-contained-design.md`：纯 Java 自完备，外部桥接须窄且 fail-visible；③ `nop-bytecode/docs/gap-ledger.md`：拒绝自建全程序指针/注解推导（G5），跨过程污点走窄桥接（G3）；④ `nop-deepwiki/00-overview.md` & `01-toolchain-absorption-design.md`：拒绝 embedding/RAG 替代行级引用，P1-1 规划接入 `nop-code` 符号索引 | 同左精确章节锚点 |

---

## 3. 深度拆解：`cobol-robot` 的目的、技能场景与工具交互协议

### 3.1 `cobol-robot` 的核心目的与五段式分析总线

`cobol-robot` 并非普通的"代码浏览器"，而是面向超大规模、文档缺损、高合规/高资金风险遗留系统（单应用可达 500+ 程序、数百 copybook/JCL、数万条件分支）的**证据驱动 AI 工程交付系统**。在此规模下，直接让 LLM 通读源码猜业务必然触发上下文溢出、行号漂移、静默漏读与"把猜测当业务规范"四大灾难。其全仓围绕一条五段式分析总线组织（`docs/guides/analysis-strategy.md:14`）：

```text
单点解析（cobol-cli 真语法/IR/布局/运行引擎）
    ↓
可复算机械事实层（_gen/facts + analysis-store + graph.json + .exec/.jsonl）
    ↓
分层语义标注保留层（AI/人工 twins / tables / field-links，工具物理不写、幂等合并）
    ↓
多读者消费视图（CodeGraph Console / Lineage Panel / Report Site / DeepWiki / 规则卡与需求集）
    ↓
机械校验门 + 独立复核收口（无台账 = 未做；AI 永不自写 approved）
```

### 3.2 22 个技能的 7 层场景与工具编排矩阵

| 场景层 | 覆盖技能（22 个全覆盖） | 解决什么问题 | 技能如何编排工具辅助 AI |
|---|---|---|---|
| **L1 规划与治理** | `engagement-roadmap`、`work-planning` | 多会话/多代理推进长程分析与交付，防失控、防自审、可断点续作 | `plan-status.mjs` 机械校验体例与回执；`capability/validate-*` 与 `chain/validate-chain-suite` 为每个 WI 绑定可复算分母与 1:1 机械门；`agent-service` `/goal` 核对执行证据才判 ACHIEVED |
| **L2 接入、预检与基础事实** | `cobol-analysis`、`data-structure-analysis`、`copybook-reverse`、`raw-document-processing` | 先证明代码可解析、缺什么依赖、数据结构与文档长什么样，建可复算事实底盘 | 批量 `lint --continue-on-error` 预检产 `parse-gaps.yaml`；`collect-cli-facts` 按调用连通分量分块跑 `analyze`（带 OOM 堆升档）+ `file-card`/`layout`/`jcl-scan`；缺依赖时 `copybook-recover` 跑多假设隔离变体预验 + AI 评审闭环；`tools/docs` 管线把 PDF/docx/drawio 转为双盲保真共识后的 normalized markdown |
| **L3 测试、覆盖深驱与变异验证** | `test-discovery`、`test-authoring`、`coverage-deep-drive`、`mutation-testing` | 从 0→1 跑通建基线 → 设计 D3+ 业务断言用例（含链级三段供数门与 `depth_ratio`）→ 将暗行反推为字段级播种钥匙 → 变异测试证防回归咬合力 | 遵循 **Rung 0→3 成本阶梯**：① `exec-union-census` 全舰队 `.exec` 并集 + 四桶暗行归因；② `paragraph-census` 强/弱可达双判据；③ `guard-chain` / `path-slicer --frontier` / `analyze query --guards` 后支配树控制依赖链 + 字面量约束剪枝；④ `field-facts` / `analyze query --enums`/`--defuse`/`--slice-use` 查读写与值域；⑤ `k-path-query`（Yen）查上游供给方；⑥ `exec-line-diff` 在桩/夹具变更时做主源逐案行集差分防归属重聚漂移 + 影子层/假设层四件套同步门；⑦ `run --trace decision,io,call,point-output` + `cobol-trace.mjs digest` 流式恒假门剖面 + `reconcile`/`differential` 静动对账；⑧ `mutation --rerun-survivors` 证 kill proof |
| **L4 知识图谱、血缘与百科** | `knowledge-base`、`business-concept-map`、`cobol-business-flow-narrative`、`cobol-deepwiki` | 将代码坐标系折叠为业务坐标系（术语/域树/字段流程与生命周期故事/可点击百科），服务专家与下游变更 | `tools/lineage` 构建双粒度血缘图（`--split-fine` 分片、人工 `field-links`、`field-states`、`toStory`）；`cobol-business-flow-narrative` 产 8 段单字段生命周期、成对关系文档（`[证]`/`[推]` 分栏 + 推翻留档）、锚程序子链裁剪与注册表↔图边交叉对账；`business-concept-map` 四视图投票聚类 + 文档三清单对账；`cobol-deepwiki` Phase 2 零源码有界 `evidence-summary.yaml`，Phase 5 机械引用重写 + `recount-coverage` + `--verify-claims` |
| **L5 业务规格逆向与问题枚举** | `business-question-catalog`、`business-rule-reverse` | 回答"业务上必须问哪些问题""校验/计算/异常到底怎么算"，产技术无关、可签认规格或迁移重建需求 | `business-question-catalog` 定义 6 类机械信号面与角色分栏（注：其自动采集/校验器当前为规划未落位态，现行以带 `temporary_seed: true` 的可复算命令背书运行）；`business-rule-reverse` 消费 `rule-candidate`/`decision-branch`/`dead-code`/错误消息三面合流，坚持三层认知隔离与 `tested-pass → static-only → unknown+unblock` 降级阶梯 |
| **L6 合规与 AI 变更交付链** | `compliance-analysis`、`requirement-analysis`、`impact-analysis`、`technical-design`、`change-implementation` | 将外部监管条款或工单需求安全落地为代码变更、回归测试与可审计追溯矩阵（RTM） | `compliance-diff` 做版本差；`analyze query --impact/--trace/--path/--unbound` + `file-dependency-matrix` + `k-path-query` 做多路影响分析并与 RTM 双向对拍；`width-shift-audit` 在改宽前审计位移与门读点交集；`tools/chain` 4 门校核跨文件一致性；`change-implementation` 测试先行（D3+）后回写台账/RTM/基线 |
| **L7 可视化与产品文档** | `ui-user-manual`（+ `codegraph-ui` 12 视图控制台） | 让工程师与业务方免命令行浏览分析成果、定位字段血缘与实跑轨迹，并保证手册与 UI 保鲜 | `graph web` 提供 12 专题视图（含 3 层 LOD 图、Lineage 面板、Trace 回放与 AI 标注内嵌）；`ui-user-manual` 用可重放配方 + DOM 标注覆盖层 + UI 构建指纹门防手册过时 |

### 3.3 Skill↔Tool 交互协议深度拆解（最可跨语言迁移的 4 套工程契约）

1. **多假设隔离 + 结构化 AI 评审包协议（源自 `copybook-reverse`）**：
   - 面对静态分析的结构性歧义（类比 Java/Nop 反射、动态代理、条件装配 Bean、动态 SQL），工具既不瞎猜也不静默弃权，而是输出 `hypotheses.json` → 逐假设做隔离变体预验（`variants.json`）→ 唯一幸存自动采纳，多幸存则导出带指纹评审包（`--review-export`）交给独立 AI 评审输出带证据锚的 `select/exclude + rationale`（禁空理由、防陈旧指纹、防循环），再确定性导入重放（`--review-import`）；
   - 配套 **L1 机械清单（零 AI、唯一选点证据）→ L2 AI 导航 overlay（`navigation-only: true` 永不作证据）→ L3 单调收缩工作队列（set-cover 预算优先解共用依赖）**。
2. **原始文档分诊 + 双盲保真度共识管线（源自 `raw-document-processing`）**：
   - AI 不直读二进制/未加工原始文档，走「清点分诊定 gate（`open/conditional/closed`）→ 结构化转 Markdown（`--headingize` 恢复标题树）→ 两轮独立盲审（`--round 2 --blind`）达成保真度共识（`max-delta ≤ 0.03`）→ 按白名单章节抽取 YAML → 乱码与引用门」；这是下游文档-代码对账与合规映射可信的硬前提。
3. **负证据一等公民 + 句级双闭包核验 + 三面分离防膨胀（源自 `cobol-business-flow-narrative` & `business-rule-reverse`）**：
   - **负证据必须落盘留证**（0 命中存 `*-absent.txt` 引用），区分"真不存在"与"忘了查"；
   - **双闭包核验硬步骤**：正文 `[证据 n]` 与附录 100% 双向闭合 + 随机抽检 ≥5 条 `file:line` 回读源码，被推翻的推测 `[推 n]` 改写为实证并留档防回潮；
   - **机器面 / 叙述面 / 派生面三分离**：YAML 承载机检事实（族级默认防膨胀，实测压减 65% 行数）、MD 承载叙述、派生索引由确定性脚本生成配 `--check` 幂等门；同时强调**锚程序子链裁剪**、**读写注册表与血缘边交叉对账**以及 **stub 证据免责声明**。
4. **真相优先级链 + 正交状态矩阵 + 口径戳（源自 `compliance-analysis` & `work-planning`）**：
   - **真相优先级**：`权威规范原文 > 当前源码实查 > 历史派生工件`；派生物永远只作线索，采纳前必须回源验证，冲突登记 `conflicts[]` 不静默定谳；
   - **正交判定**：变更影响（Yes/Qualified/Pending）与现状符合性（supported/partial/not-supported）正交落账；
   - **计数口径戳**：一切计数标注「单位 + 旗标集/通道 + 采样时刻」，收官一律在当前工作树复测并归因漂移。

### 3.4 提炼给 `nop-entropy` 的 7 条跨语言分析架构原则

1. **诚实信封与盲区一等公民**：截断、解析失败、未解析引用、版本漂移必须进入结构化响应信封，绝不让 AI 把"残缺数据"误判为"零引用/可安全删除"。
2. **控制流与数据流双视角 + 跨层统一拓扑**：把「代码符号 ↔ 字段读写 ↔ ORM/SQL 数据模型 ↔ XDSL/工作流/配置/UI ↔ 测试用例」纳入统一可查询图。
3. **按需深钻的成本阶梯（Cheap-First Triage）**：先全量轻量索引/并集清点（秒级），再按靶点触发过程内 CFG/守卫链/到达定义切片/副作用抽取，最后进入动态 trace 与变异验证。
4. **静动合流与三层认知隔离**：允许接入外部覆盖率并集与运行轨迹校准静态分析（消除死代码假阳性、定位前沿未开门、防夹具重聚漂移），但严格区分 `STATIC_POSSIBLE`、`DYNAMIC_OBSERVED` 与 `HUMAN_APPROVED`。
5. **行号无关规范身份（`specId` + `nodeHash`）+ 分层所有权**：机器事实可删可重算，AI/人工标注落物理隔离保留层并基于内容哈希增量判旧。
6. **机械信号先于 LLM 综合**：Wiki、业务地图、测试场景、业务规则的起点都是确定性证据包与可复算分母，LLM 只做综合与转译并受引用闭环门约束。
7. **批量优先、预算有界、低摩擦消费**：批量接口多操作数、响应支持 `--max-chars`/`--fields` 有界裁剪并附缩小范围建议，兼顾集群服务端 GraphQL 与本地 AI 代理低延迟消费。

---

## 4. `nop-entropy` 分析能力全景诊断

### 4.1 现状资产盘点与"孤岛地图"

| 现有模块/资产 | 已实现核心能力（实查锚点） | 既有优势 | 当前孤岛与局限 |
|---|---|---|---|
| `nop-code`（15 子模块） | 7 语言符号/调用/继承/注解/文件依赖索引；ORM **13 表**；Leiden/Hub/Bridge/Impact/Flow/Change/DeadCode/KnowledgeGap/SurprisingConnection/ExplorationQuestion/GraphWiki；增量指纹与依赖传播（`nop-code-core/incremental/`）；`nop-search-api` + `nop-ai-rag` 同步；集群分片与 `IndexAccessPolicy` | 集群多租户架构、物化度量单飞守卫、C5 有界上限惯例、增量传播骨架完备 | 停留在浅层符号+CallGraph；6 项活体缺陷/未接线；35/35 DTO 无信封（仅 1 个含 `confidence`）；零 Nop DSL/SQL/配置感知；未入 `nop-bom`（`1.0.0-SNAPSHOT`）；零引用 `nop-metadata`/`nop-lint`/`nop-bytecode`（N1–N9） |
| `nop-graph`（api + core） | `IGraph` 抽象、Leiden、LabelPropagation、Betweenness、PageRank、TarjanSCC、BFS、ImpactPropagator、TopologicalSort、GraphExporter、GraphDiffer | 零业务耦合、Leiden/Betweenness 超时包络与降级契约完备 | `Bfs.traverseFiltered`/`PathQueryExecutor` 有 Bug；缺 `shortestPath`/`kShortestPaths`；`ImpactPropagator` 缺边型过滤/路径证据/截断标志（N5, N6） |
| `nop-treesitter` | 纯 Java GLR 运行时（10 语法 blob）、增量解析、S-exp Query、**Shell 6 项证明级语义层**（`ProvenSplit` sealed 类型 + `proofStatus`） | 零 JNI、纯 Java、仓内最成熟的「诚实证明状态」工程样板 | `nop-code-lang-*` 未利用 `hasError()` 采集解析孔洞；未承担非代码/跨层语法解析（N6, N8, N10） |
| `nop-lint`（core/java/js/nop/graphql/maven） | Pattern DSL + XScript + Multipass Fix；`nop-lint-java` 含**多源根 `JavaTypeResolver`**（`discoverSourceRoots` + `MAX_SOURCE_ROOTS=4096`）、`ScopeAnalyzer`、`MetricsEvaluator`、局部 `DefUseChain`/`ConstantPropagation`；`nop-lint-js` 含常驻 `NodeTscBridge`（当前仅 3 个类型查询 RPC，尚无定义跳转 RPC）；`nop-lint-nop` 含 Nop XDSL/ORM/XBiz/Bean 与 70+ Java 规则 | 已有跨文件 Java 源根求解器、TS 常驻桥框架与 Nop XDSL 规则底座 | `DataFlowAnalyzer` 仅限方法内局部变量的流不敏感 v1；`NodeTscBridge` 尚无符号定义定位 RPC 且传递耦合 `nop-lint-core`/`nop-xlang`；结果未反哺 `nop-code`（N10） |
| `nop-bytecode` | 编译产物采集 + **方法内指令级 CFG（`MethodCfg`，含 try-handler 边）+ deadline `ForwardSolver`** + 路径敏感 Nullflow / ResourceLeak（已入 `nop-bom:99`） | **零 `nop-*` 运行时依赖**、成熟指令级 CFG 与抽象解释内核 | 仅 report-only 独立 CLI（2 规则），未入 `nop-cli-core/pom.xml`，且 `NopBytecodeMain` 不支持 `--help`（exit 2）；未提供过程内查询或轻量类事实采集；G3/G4 仍 open（N9, N10） |
| `nop-ib` | 增量 javac + **字节码 `UnitIndexer`/`ClassInfo`**（常量池类引用、ABI 摘要、内联常量、`@Test` 标记）+ `ScopePlanner` 测试选择 + HTTP 常驻服务 | 经日常 AI 开发闭环实证（303 单测绿，见 `ai-dev/logs/2026/12-03.md:9`），拥有本仓最准的编译级依赖与测试闭包 | 受 IB-G1/IB-G5 约束（shaded uber-jar，禁入发布模块 classpath），类事实采集尚未下沉至 `nop-bytecode` 共享（N9, N10） |
| `nop-metadata` | 40 实体联邦元数据中心：**SQL AST 表/列/指标级血缘**、`NopMetaGlossaryTerm`、`NopMetaBusinessDomain`、**带审批流的 `NopMetaTagLabel`（`tagLabelConfirmApproval`）**、`NopMetaDataContract`、质量与对账 | 现成的企业级数据血缘、业务术语、业务域与人类签认审批底座 | 与 `nop-code` 零桥接；`NopMetaTagLabel.entityId` 仅 `VARCHAR(32)`，`DataProduct`/`propagateTags`/`suggestTags` 硬编码白名单仅限元数据实体，`BusinessDomain` 无多态资产关联表（N9, N10） |
| `nop-cli` / `nop-duckdb` / `nop-format` / `nop-xlang-debugger` / `nop-entropy-e2e` | `nop-cli` 薄透传模式（`CliLintCommand`/`CliRefactorCommand`/`CliRgCommand`/`CliFindCommand`）；`nop-format/nop-pdf`（`PageTextExtractor`/`PdfOutlineExtractor`/`TabulaTableHelper`）与 `nop-ooxml-docx` 底层解析库；`nop-duckdb` 进程内 Parquet/SQL 分析层；`nop-xlang-debugger` XLang 动态调试；`nop-entropy-e2e` Playwright 测试基建 | 薄转发 CLI、PDF/Docx 底层库、DuckDB 与 Playwright 基建齐备 | `nop-cli` 无 `code`/`bytecode` 入口，`nop-pdf` 在 `nop-cli-core` 仅 `test` scope，`CliExtractCommand`/`CliConvertCommand` 专用于 Nop DSL `.xlsx`/模型转换而非通用原始文档加工（N9, N10） |
| `nop-ai` / `nop-deepwiki` / `ai-dev/tools` | `nop-ai-agent`（ReAct/Plan/Team/Skill/Guardrail）；`nop-ai-toolkit/tools/`（20 执行器，受 Gate ④ 守护，`GraphqlQueryExecutor` 带 SSRF 私网拦截）；`nop-ai-code-analyzer`（Java/Maven/语言统计，当前仅依 `nop-java-parser`）；`nop-deepwiki` 设计基线；`ai-dev/tools/` 30+ 机械门（含 `coverage-baseline.mjs`/`check-nop-code-invariants.mjs`） | 完整的 Agent 运行时、安全门禁与仓库级覆盖/不变式脚本 | `nop-ai-toolkit` 零代码分析原生执行器；`nop-ai-code-analyzer` 与 `nop-code-lang-java` 平行维护；`nop-deepwiki` P1-1 未落地且 `.agents/skills/` 中缺实操技能包（N9, N10, N11） |

### 4.2 已验证的 6 项 P0 级活体缺陷与空洞语义

1. **`NopCodeUsage` 多类关系主键反转，导致 `findReferencedBy` 失真**（`CodeIndexService.java:2138-2198` + `CodeQueryService.java:838-866`）：`CALL` 写 `callerId`（非 `calleeId`）、`ANNOTATES` 写 `annotatedSymbolId`（非 `annotationTypeId`）、`EXTENDS`/`IMPLEMENTS` 写 `subTypeId`（非 `superTypeId`），使反向引用查询返回自身出边；同时 `NopCodeUsage.SYMBOL_ID` 为 `mandatory="true"`，修复时须显式处理库外符号与同行多调用 `usageId` 碰撞。
2. **`TESTED_BY` 空洞自标注 + 存量测试固化 + 风险/关键度测试缺口失效**（`CodeIndexService.java:2200-2228`、`TestIndexNopXlangModule.java:243-258`、`FlowDetector.java:380-395`、`ChangeAnalyzer.java:55-60, 394-406`）：`TESTED_BY` 仅给测试文件内符号自标自己（且被存量 E2E 测试显式断言）；`FlowDetector.computeTestGap` 检查生产链是否含 `/test/`（恒近 1.0）；`ChangeAnalyzer.computeTestCoverageGap` 硬编码返回 `0.30/0.05`（占满 30% 风险权重）。
3. **Java 跨文件调用大面积丢失 + `unresolvedCalls` 双漏计 + `READ`/`WRITE` 零提取**（`JavaFileAnalyzer.java:87-95, 407-427, 622-709`、`ProjectAnalyzer.java:417-436`、`CodeFileAnalysisResult.java:18-25`、`CodeIndexService.java:2056-2060`）：`ReflectionTypeSolver(true)` 看不到同项目其他 `.java`，跨文件调用 `calleeQualifiedName=null` 既不进 `resolvedCalls` 也不进 `unresolvedCalls` 且落库丢弃；`CodeFileAnalysisResult` 尚无 `CodeUsage` 列表，全语言零提取字段 `READ`/`WRITE`/`TYPE_REFERENCE`/`OVERRIDES`。
4. **`nop-graph` 过滤遍历与路径查询 Bug + 缺失双点最短路/k-最短路**（`Bfs.java:125-137`、`PathQueryExecutor.java:39-53`）：`Bfs.traverseFiltered` 先将 `target` 写入 `visited` 再校验 `nodeFilter` 导致泄漏；`PathQueryExecutor` 多跳遍历中恒对起点 `start` 验边而非当前跳父节点；全库无 `shortestPath` 与 `kShortestPaths`。
5. **多语言非一致覆盖与语法孔洞静默吞没**（`EntryPointScorer.java:159-163`、`FlowDetector.java:214`、`GoCodeFileAnalyzer.java:58-77`）：`EntryPointScorer` 跳过 `FUNCTION`；`FlowDetector.SOURCE_EXTENSIONS` 缺 `.go/.rs/.cs`；5 个 Tree-sitter 适配器零 `hasError()` 检测。
6. **已实现能力零生产接线 + 影响分析单关系化**（N6, N7）：`DbCodeRelationGraph`、`FrameworkPatternDsl`、`ConfigDrivenRouteConvention`、`LlmSemanticEdgeExtractor` 停留在单测，`JavaLanguageAdapter.getFileAnalyzer()` 直接 `new JavaFileAnalyzer()` 未透传 `IFrameworkRouteConvention`；`CodeGraphService.getImpactAnalysis` 仅在 CALLS-only `CodeCallGraph` 上传播，且 `CodeRelationGraph`/`DbCodeRelationGraph` 仅载 4 表（不含 `USAGE`/`DEPENDENCY`），`ImpactPropagator` 缺 `edgeFilter`/路径证据/截断标志。

### 4.3 七大结构性能力缺口（逐项对标 `cobol-robot` 场景）

- **Gap 1（诚实信封、盲区账本与防混版）**：`nop-code-api/dto/` 35 个 DTO 类均无 `truncated`/`limitations`/`blindSpots`/`precision`（仅 `ChangeAnalysisResult` 有 `truncated`、`SurprisingConnectionDTO` 有 `confidence`）；50,000 边帽、10,000 行帽、文件跳过、解析失败与未解析调用未透传给 AI 客户端，且 `GraphQLEngine.buildGraphQLResponse` 不支持随意写自定义 `extensions`，必须从 DTO 契约层规范化解决。
- **Gap 2（字段级读写、Nop 跨层 DSL/数据/配置拓扑与端到端血缘）**：全语言无字段 `READ`/`WRITE`；对 Nop 平台核心非代码层（`*.orm.xml`/`*.xmeta`/`*.xbiz`/`*.beans.xml`/`*.xwf`/`*.task.xml`/`*.sql-lib.xml`/`*.view.xml`/`*.page.yaml`/`application.yaml`）完全失明；`nop-metadata` SQL 列血缘与 `nop-code` 零桥接。
- **Gap 3（过程内 CFG、守卫链、到达定义切片与语义分析复用）**：`nop-code` 停留在方法级黑盒；仓内 `nop-bytecode`（`MethodCfg`+`ForwardSolver`）与 `nop-lint-java`（局部 `DefUseChain`/`ConstantPropagation`/`MetricsEvaluator`）未打通为统一过程内查询面，且缺「字节码指令/行号表 ↔ 源码 AST 表达式」可读守卫对齐桥。
- **Gap 4（静态-动态合流、真测试关联、覆盖率深驱与变异验证）**：`nop-code` 纯静态封闭，未接入 JaCoCo 覆盖并集/分支前沿、`before/after` 逐案行集差分（防桩变更重聚漂移）、动态轨迹对账（消除反射/IoC 死代码假阳性）、`nop-autotest`/E2E 三段供数门与独立 oracle 核查，以及增量变异 kill-proof。
- **Gap 5（机械业务信号、多假设歧义评审与多视图聚类）**：`GraphQuestionGenerator` 仅 5 类纯拓扑问题（`ambiguous_edge` 零生产者）；社区发现仅 CALLS-only Leiden（>10,000 节点退化为空集）；缺反射/条件装配多假设评审协议与文档-代码双向对账。
- **Gap 6（稳定规范身份、分层 AI/人工标注与 `nop-metadata` 知识治理桥接）**：`CodeSymbol.id` 为随机 UUID，重索引即失锚；缺物理隔离的语义标注/人工补链保留层与 staleness 门；复用 `nop-metadata` 审批流需显式跨越 `NopMetaTagLabel.entityId(32)` 与 `DataProduct`/`propagateTags`/`BusinessDomain` 四处既有边界。
- **Gap 7（AI 低摩擦消费面、离线事实包、DeepWiki 证据包、交互控制台与 UI 用户手册）**：`nop-code` 强绑 DB 服务、`nop-cli` 缺 `code`/`bytecode` 入口、`nop-ai-toolkit` 缺原生分析执行器、`GraphWikiExporter` 仅简陋列表、`nop-deepwiki` P1-1 未落地、`nop-code-web` 偏 CRUD 且缺配方化 `ui-user-manual` 保鲜机制。

### 4.4 对标总表：`cobol-robot` 7 层场景 × `nop-entropy` 现状与可复用底座

| `cobol-robot` 场景层 | 关键分析能力诉求 | `nop-entropy` 现状 | 差距评级 | 可直接复用的本仓底座（无环） |
|---|---|---|---|---|
| L1 规划与治理 | 健康五维总览、盲区登记、口径戳、负证据、机械门 | 35/35 DTO 无完整信封；解析/未解调用无账本 | **高（P0）** | `nop-treesitter` `proofStatus`、`ai-dev/tools/check-nop-code-invariants.mjs` |
| L2 接入与基础事实 | 批量预检、跨文件精确调用/字段读写、跨层 DSL/数据模型、文档双盲加工 | 7 语言浅层符号；Java 跨文件调用残缺；无字段读写与 XDSL 节点 | **极高（P0/P1）** | `nop-treesitter`、`nop-lint-java` `JavaTypeResolver`、`nop-bytecode`、Nop XNode/ORM、`nop-format/nop-pdf` + `nop-ooxml-docx` |
| L3 测试、覆盖深驱与变异 | CFG 守卫链、到达定义切片、真 `TESTED_BY`、覆盖并集/前沿、`exec-line-diff`、Trace/Reconcile、D0–D4 & E2E 三段门、变异 | 过程内分析在 `nop-code` 为零；`TESTED_BY` 空洞；无运行期摄入与行集差分 | **极高（P0/P1）** | `nop-bytecode` `MethodCfg`/`ForwardSolver`、`nop-lint-java` `DataFlowAnalyzer`、`ai-dev/tools/coverage-baseline.mjs`、`nop-xlang-debugger` |
| L4 知识、血缘与百科 | 双粒度血缘、单字段生命周期/关系文档、子链裁剪、4 视图聚类、DeepWiki 证据包与引用闭环门 | 仅 SQL 血缘与 CallGraph Leiden；`GraphWikiExporter` 简陋 | **高（P1/P2）** | `nop-metadata` `SqlColumnLineageExtractor`、`nop-graph`、`nop-deepwiki` 设计基线 |
| L5 业务规则与问题逆向 | 决策/算式/错误面/副作用机械信号、多假设评审、三层认知签认 | `GraphQuestionGenerator` 仅 5 类拓扑题；无业务信号抽取 | **中高（P1/P2）** | `nop-lint` Pattern+XScript、`nop-bytecode`、`nop-metadata` `NopMetaTagLabel` 审批流 |
| L6 合规与变更交付 | 多关系影响传播、Yen k-最短路、分级回归、Schema 变更审计、RTM 对拍 | 仅 CALLS-only 影响；无最短路；`ChangeAnalyzer` 无传递影响与真测试映射 | **极高（P0/P1）** | `nop-graph`、`nop-code-core/incremental/`、`nop-code-flow` |
| L7 消费面、可视化与用户手册 | 离线/常驻 CLI、原生 Agent 工具、交互式 LOD 控制台、配方化 UI 手册 | 强绑 DB；`nop-cli`/`nop-ai-toolkit` 零接线；Web 偏 CRUD、无 UI 手册门 | **高（P0/P1/P2）** | `nop-cli` 薄转发（`CliLintCommand`）、`nop-duckdb`、`nop-ai-toolkit`、`nop-code-web`、`nop-entropy-e2e`（Playwright） |

---

## 5. 分级改进建议方案（严守 Maven DAG、安全门禁与 ADR 边界）

> **五条不可违反的架构依赖红线**：
> 1. `nop-bytecode` 维持**零 `nop-*` 运行时依赖**（纯 JDK + ASM），与 `nop-lint` 零互依赖；
> 2. `nop-ib` 维持 **IB-G1/IB-G5**（shaded uber-jar，任何发布模块 `pom.xml` 禁依赖 `nop-ib`；共享字节码类事实采集下沉 `nop-bytecode`，由 `nop-ib` 与 `nop-code` 共同单向消费）；
> 3. `nop-code-flow` 维持**仅依赖 `nop-code-core`**（外部覆盖率/过程内/观测事实通过 `nop-code-core` SPI 反转注入）；
> 4. `nop-code-lang-java` 禁依赖 `nop-ai-code-analyzer`；`nop-code-lang-typescript` 与 `nop-code-service` 禁直接编译依赖 `nop-lint-js`/`nop-lint-core`；
> 5. `nop-ai-toolkit` 禁依赖 `nop-cli-core` 或 `nop-code-service`（`nop-cli-core` 已依赖 `nop-ai-toolkit`）；新增直连 `IToolExecutor` 落位 `nop-ai/nop-ai-code-tools` 以原生纳入 Gate ④ `check-ai-tool-executor-boundary.mjs`，绝不绕过 `SsrfAddressGuard` 默认 fail-closed 策略。

### 5.1 P0：清零活体缺陷、建立诚实信封与零 ADR 冲突低摩擦入口（立即实施）

#### P0-1：修复 6 项已验证活体缺陷并激活未接线资产
- **目标模块**：`nop-code-core`、`nop-code-flow`、`nop-code-service`、`nop-code-lang-java`、`nop-graph-api`、`nop-graph-core`
- **具体方案**：
  1. **修复 `NopCodeUsage` 全部错位主键、唯一键与重载截断**（`CodeIndexService.java:2138-2198`、`CodeQueryService.java:844-847`）：
     - `CALL`：`symbolId = call.getCalleeId()`、`enclosingSymbolId = call.getCallerId()`；`ANNOTATES`：`symbolId = resolvedAnnotationTypeId`、`enclosingSymbolId = annot.getAnnotatedSymbolId()`；`EXTENDS`/`IMPLEMENTS`：`symbolId = resolvedSuperTypeId`、`enclosingSymbolId = inh.getSubTypeId()`；
     - 遵守 `NopCodeUsage.SYMBOL_ID mandatory="true"`（`nop-code.orm.xml:497`）与 `uk_usage_unique(indexId,symbolId,fileId,kind,line,column)`（`nop-code.orm.xml:559`）：库外/未解析目标落 `unresolvedReferences`（或外部符号占位）；`usageId` 哈希纳入 `targetSymbolId + enclosingSymbolId + fileId + line + column` 防同行碰撞；为 `CodeInheritance` 补齐声明 `line`/`column`（消除当前 `line=0, column=0` 导致同文件多类实现同接口时撞 `uk_usage_unique` 及丢锚问题）；同步放宽 `CodeQueryService.findReferencedBy` 按 `qualifiedName` 查符号时的 `setLimit(1)` 截断，避免同名重载方法漏查其余重载。
  2. **修复 `TESTED_BY` 为真实「生产符号 ← 测试符号」边并同步修订存量测试**：
     - 对测试文件内测试方法，沿其已解析调用（及后续字节码类引用）为被测生产符号写入 `NopCodeUsage(kind="TESTED_BY", symbolId=prodSymbolId, enclosingSymbolId=testMethodId)`；
     - 同步更新 `TestIndexNopXlangModule.java:243-258` 断言（验证查询生产类返回 `TestDictModelLoader` 的真实测试引用，而非测试类自指）；
     - 修复 `FlowDetector.computeTestGap`（查询流内生产符号的 `TESTED_BY` 入边）与 `ChangeAnalyzer.computeTestCoverageGap`（基于真实 `TESTED_BY` 及可选覆盖率 SPI，废除硬编码 `0.30`）。
  3. **修复 `nop-graph` 遍历缺陷并补齐双点最短路/k-最短路**：
     - 修复 `Bfs.traverseFiltered`（先过 `nodeFilter` 再入结果集）与 `PathQueryExecutor`（在边展开时按当前跳 `edge.getType()` 过滤，而非恒对起点 `start` 查边）；
     - 在 `nop-graph-api`/`nop-graph-core` 新增 `ShortestPath.findShortestPath` 与 `KShortestPaths.findYen`（返回逐跳 `Edge` 及 `file:line`/`provenance`/`confidence`），在 `ICodeIndexService`/`NopCodeIndexBizModel` 暴露 `findPaths`。
  4. **补齐多语言一致覆盖与语法错误捕获**：`EntryPointScorer` 纳入 `CodeSymbolKind.FUNCTION`；`FlowDetector` 文件扩展名从 `LanguageAdapterRegistry` 动态获取；5 个 Tree-sitter 语言分析器检测 `root.hasError()` 并采集 `ERROR`/`MISSING` 诊断节点。
  5. **升级多关系影响传播**：扩展 `CodeRelationGraph`/`CodeRelationGraphLoader`/`DbCodeRelationGraph` 在既有 4 表之上可选加载 `USAGE`（`READ`/`WRITE`/`TESTED_BY` 等）与文件级 `DEPENDENCY`；升级 `ImpactConfig`/`ImpactPropagator` 支持 `edgeKinds` 过滤、返回 `truncated` 标志与每节点首达边类型/置信度/前驱路径；将 `CodeGraphService.getImpactAnalysis` 切换至多关系图与 `DbCodeRelationGraph`。
  6. **生产接线既成资产**：为 `JavaLanguageAdapter` 新增 `IFrameworkRouteConvention` setter 并透传至 `JavaFileAnalyzer`（消除 `JavaLanguageAdapter.java:18-20` 直接 `new JavaFileAnalyzer()` 导致 IoC 注入空转的问题）；在 `app-service.beans.xml` 装配 `FrameworkPatternDsl` 驱动的 `ConfigDrivenEntryPointPatternProvider` 与 `ConfigDrivenRouteConvention`，内置 Nop（`@BizModel`/`@BizQuery`/`@BizMutation`/`@BizLoader`/`@BizAction`）+ Spring 默认规则集。
- **验收判据**：6 项均有 JUnit 回归测试（含 `TestIndexNopXlangModule` 同步更新转绿）；在 `nop-xlang`/`nop-code` 实索引中验证 `findReferencedBy(prodMethod, "CALL")`、`findReferencedBy(prodClass, "TESTED_BY")`、`findPaths`、`@BizModel` 入口识别全部返回真实非空结果。

#### P0-2：建立统一「分析诚实信封」、盲区账本与规范实体身份（拆为 P0-2a / P0-2b）
- **目标模块**：`nop-code-core`、`nop-code-api`、`nop-code-dao`、`nop-code-service`、`nop-code-meta`
- **具体方案**：
  - **P0-2a（零 ADR 依赖，立即可做）**：
    1. **统一信封模型 `AnalysisEnvelopeDTO`**（含 `status: COMPLETE|PARTIAL|DEGRADED`、`truncated: boolean`、`limitations: List<AnalysisLimitationDTO>`（封闭码表：`TRUNCATED_EDGE_CAP`/`TRUNCATED_NODE_CAP`/`PARSE_ERRORS_PRESENT`/`UNRESOLVED_CALLS_PRESENT`/`REFLECTION_ONLY_SOLVER`/`STALE_INDEX_SOURCE`/`COMMUNITY_SKIPPED_OVERSIZE`）、`precision: PROVEN|HEURISTIC|MIXED`、`cardinality: MUST|MAY`、`caliber: {unit, flags, sampledAt}`、`snapshot: {indexId, commitHash, factsDigest, optionsDigest}`）。
    2. **零框架入侵的 GraphQL 兼容承载契约**（严守不侵入 `nop-graphql-core`）：
       - 对所有返回单对象 DTO 的查询（`getImpactAnalysis`/`detectCommunities`/`getCriticalNodes`/`getGraphAnalysis`/`getKnowledgeGaps`/`diffGraph`/`exportGraphWiki`），新增可选字段 `envelope: AnalysisEnvelopeDTO`；
       - 对现有返回裸 `List<T>` 的查询（`findReferencedBy`/`searchCode`/`findByAnnotation`/`findImplementations`/`getSurprisingConnections`/`getExplorationQuestions`/`listFlows`/`getAffectedFlows`/`findCycles`/`findDependentFiles`/`moduleDigest`/`publicSurface`/`batchGetOutlines`；注：`searchSymbols` 已返回 `PageBean<SymbolDTO>`），**不依赖 `nop-graphql-core` 不存在的 `extensions` 写通路**，而是确立双轨方案：① 新增带强类型信封的 `*WithEnvelope` 查询返回 `EnvelopeListDTO<T> { items, envelope }` 作为 AI 消费唯一权威面；② 既有裸 `List<T>` 查询保持零破坏，并经 Nop 双通道原生支持的 `IServiceContext.setResponseHeader("X-Nop-Analysis-Status", ...)`（`GraphQLEngine.java:680-681` 与 `GraphQLWebService` 已打通）透出降级/截断状态头。
    3. **持久化盲区账本与五维健康总览**：在 `CodeFileAnalysisResult`/`ProjectAnalysisResult` 保留 `parseDiagnostics` 与 `unresolvedReferences`；经 `plan-first` 在 `nop-code.orm.xml` 落盘盲区/健康面，暴露 `NopCodeIndex__getIndexHealth(indexId)` 五维健康总览（`parseHoles`/`unresolvedDeps`/`unresolvedCalls`/`metricCoverage`/`freshness`，最弱维直传 `verdict`）；复用 `nop-code-core/incremental/` `FileFingerprint` 为查询增可选 `verifyFreshness` 参数，源哈希漂移发射 `STALE_INDEX_SOURCE`（或 fail-closed 拒载）；空结果显式区分"真零命中（`COMPLETE`）"与"降级空面（`PARTIAL`/`DEGRADED`）"，支持负证据归档。
  - **P0-2b（前置依赖：ADR-3 批准 + `nop-code.orm.xml` `plan-first`）**：
    - 为 `CodeSymbol` 与 `NopCodeSymbol` 增补确定性、行号无关的平行规范键 `specId`（`<KIND>:<moduleOrPkg>/<qualifiedPath>[#overloadSeq]`）与内容锚 `nodeHash`（签名+修饰符+类型+方法体哈希），平滑兼容既有 `id` 主键，作为 P1-3 血缘桥接、P1-4 覆盖归属与 P2-1 分层标注的稳定外键。
- **验收判据**：注入语法错文件、未解析调用、超限边帽、修改磁盘源码 4 类故障场景，单对象与 `*WithEnvelope` 查询均产出准确 `status`/`limitations[]` 且零改动 `nop-graphql-core`；P0-2b 落地后源码插入空行重索引 `specId`/`nodeHash` 零漂移。

#### P0-3：升级跨文件类型解析（Java + 可选 TS 桥）& 补齐 `READ`/`WRITE`/`TYPE_REFERENCE` 真实提取
- **目标模块**：`nop-code-core`、`nop-code-lang-java`、`nop-code-lang-*`、`nop-tools/nop-bytecode`（轻量类事实采集下沉）、可选桥接模块 `nop-code-lint-ts-bridge`（或合并入 P1-2 桥接模块）
- **具体方案**（严格零环）：
  1. **修复 `ProjectAnalyzer.resolveCalls` 双漏计与解析率双口径**：将 `calleeQn == null` 显式计入 `unresolvedCalls`（细分 `missingCalleeQn`）；`ProjectStats` 拆分 `intraProjectResolutionRate`（仅计项目内调用）与 `externalCallCount`（JDK/三方库）。
  2. **Java 跨文件符号求解双通道**：
     - **源码通道**：在 `nop-code-lang-java` 采用纯 JDK 源根发现（复刻 `JavaTypeResolver.discoverSourceRoots:141-169`，含 `MAX_SOURCE_ROOTS=4096` fail-closed 守卫，零反向依赖 `nop-ai-code-analyzer` 或 `nop-ib`），为 `CombinedTypeSolver` 注入项目 `JavaParserTypeSolver[]`；
     - **字节码补强通道**：将 `nop-ib` 中纯字节码类事实采集（常量池类引用、方法描述符、继承、`@Test` 注解）下沉至 `nop-bytecode`（零 `nop-*` 依赖，已入 `nop-bom:99`，`nop-ib` 已依赖它，严守 IB-G1/IB-G5）；当目标项目存在 `target/classes` 时，`nop-code-lang-java` 可选结合字节码类签名表补齐跨模块调用解析，并在 Envelope 标注解析档位（`SOURCE+BYTECODE`/`SOURCE_ONLY`/`REFLECTION_ONLY`）。
  3. **TypeScript 跨文件类型解析（窄桥接、零传递耦合）**：在 `nop-code-core` 定义可选类型解析 SPI；先按 `self-contained-design.md:21` 窄桥接原则扩展 `nop-lint-js` Node helper 增加 `getDefinitionAtLocation` RPC（现仅 3 个类型查询 RPC，见 `NodeTscBridge.java:88-133`），其 SPI 实现放在独立可选桥接模块，**避免 `nop-code-lang-typescript`/`nop-code-service` 编译耦合 `nop-lint-js`/`nop-lint-core`/`nop-xlang`**。
  4. **新增 `CodeUsage` 模型 + 字段/类型引用提取 + 收敛 `nop-ai-code-analyzer`**：
     - 在 `nop-code-core` 新增 `CodeUsage` 模型与 `CodeFileAnalysisResult.usages` 列表（不再把 `TYPE_OF`/`INSTANTIATES` 混入 `calls`）；`JavaFileAnalyzer` 补齐 `FieldAccessExpr`/`AssignExpr`/`UnaryExpr`（精确区分 `READ`/`WRITE`）、`TYPE_REFERENCE`/`TYPE_OF`、跨文件 `INSTANTIATES` 与 `OVERRIDES`；其余 Tree-sitter 语言适配器按统一模型补齐字段读写；
     - 经 OQ-5 裁定收敛 `nop-ai-code-analyzer` 时，**新建**严格单向依赖 `nop-ai-code-analyzer → nop-code-lang-java`（保留 Maven/语言统计，淘汰重复 Java 解析，并同步先将 `nop-code-*` 版本统一纳入 `nop-bom` 避免 `1.0.0-SNAPSHOT` 传递冲突）。
- **验收判据**：在 `nop-code` 自身多模块实索引中 `intraProjectResolutionRate ≥ 85%`（记录修复前后对比基线）；`findReferencedBy(fieldQn, "WRITE")` 精确返回全部字段写入行。

#### P0-4：打通零 ADR 冲突的薄 CLI 入口与安全受控的 `nop-ai` 代码智能执行器
- **目标模块**：`nop-runner/nop-cli-core`、`nop-tools/nop-bytecode`、`nop-ai/nop-ai-toolkit`、新建 `nop-ai/nop-ai-code-tools`（进程内直连桥接）
- **具体方案**（完全合规、零环、过 Gate ④）：
  1. **`nop-cli bytecode` 薄透传子命令**：
     - 为 `nop-runner/nop-cli-core/pom.xml` 添加 `nop-bytecode` 依赖（已入 `nop-bom:99`，核验 ASM `9.7.1` 与 Quarkus 4 兼容）；
     - 先在 `NopBytecodeMain.java:80-115` 补齐 `--help`/`-h` 支持（打印用法并 exit 0，消除当前 `--help` 返回 exit 2 的缺口）；
     - 沿用 `CliLintCommand.java:10-37` 范式新增 `CliBytecodeCommand` 原样透传参数与退出码。
  2. **`nop-cli code` 远端 GraphQL 薄 CLI（防爆窗输出）**：
     - 在 `nop-cli-core` 新增 `CliCodeCommand` 作为既有 `NopCodeIndex`/`NopCodeSymbol` GraphQL 服务的无状态 CLI 客户端，支持 `--endpoint`/`--symbol`/`--refs`/`--impact`/`--paths`/`--health`/`--changes` 与 `--max-chars N`/`--fields N` 预算裁剪（保留 `AnalysisEnvelope`），与集群定位零冲突。
  3. **`nop-ai` 原生代码智能执行器（解决 SSRF 与 Gate ④ 边界）**：
     - **远端通道（落在 `nop-ai-toolkit`）**：保持 `nop-ai-toolkit` 轻量（零 `nop-cli-core`/ORM/JavaParser/ASM 依赖），新增基于配置化受控端点的 `CodeQueryToolExecutor`/`LintCheckToolExecutor`/`MetadataLineageToolExecutor`——针对 `GraphqlQueryExecutor.java:70-150` `SsrfAddressGuard` 默认拦截 `localhost`/RFC1918 私网的硬策略，通过显式配置的 `allowedEndpoints` 白名单或受控 `IDnsResolver` 注入支持可信内网/本地服务，**严禁削弱对任意用户 URL 的默认 fail-closed SSRF 防护**；
     - **进程内直连通道（落在 `nop-ai/nop-ai-code-tools`）**：新建模块置于 `nop-ai/` 下，单向依赖 `nop-ai-toolkit` + `nop-code-service`（`nop-code-service` 仅依赖 `nop-ai-api`/`nop-ai-rag`，严格无环），从而**原生落入 `ai-dev/tools/check-ai-tool-executor-boundary.mjs:189-231` 的 `nop-ai/nop-ai-*` 扫描域**；执行器仅经注入的 `ICodeIndexService` / `IToolFileSystem` 委托，不直接触碰 `java.io.File`/`java.nio.file`（遵守 Gate ④ 裸文件 IO 静态扫描禁令），同步登记白名单（必要时扩展 `SURFACE_MARKERS` 托管受控服务接口）并跑通门禁。
- **验收判据**：`nop-cli bytecode --help` exit 0、`nop-cli code --health --json` 返回合法 Envelope JSON；`node ai-dev/tools/check-ai-tool-executor-boundary.mjs` 及 `--self-test` 全部 exit 0；`nop-ai-agent` 单测可通过原生执行器调通 `nop-code`/`nop-lint` 查询。

---

### 5.2 P1：补齐离线运行面、跨层拓扑、过程内语义、字段血缘与静动合流

#### P1-0：单机离线确定性事实包与本地常驻守护（**前置依赖：ADR-1 与 OQ-1 裁定**）
- **目标模块**：`nop-code-core`、`nop-code-service`（或独立轻量打包 `nop-code-cli`）、`nop-runner/nop-cli-core`
- **核心设计**：经 ADR-1 批准「内核共用、集群服务 + 本地轻量化双形态」后，复用 `nop-code-core/incremental/` `ManifestStore` + `IncrementalDetector` 提供：
  - `nop-cli code index <dir> --out <store-dir>`：无外部 DB 本地增量索引并导出确定性、字节可复现事实包（嵌入式 H2 / `nop-duckdb` Parquet / 确定性 JSON 快照，见 OQ-1）；
  - `nop-cli code serve`：对标 `nop-ib` 常驻 HTTP 服务与 `cobol-cli serve`，按 `projectDir` 维护单进程常驻索引与队列，让本地 AI 代理毫秒级查询，取代根仓外部 `.codegraph/codegraph.db`。

#### P1-1：Nop 跨层统一拓扑图 + 动态歧义多假设评审 + 精准回归定界（**前置依赖：ADR-2 裁定**）
- **目标模块**：`nop-code-core`（受控枚举与 SPI）、新建 `nop-code-lang-nop-dsl`、`nop-code-flow`、`nop-code-service`
- **核心设计**：
  1. **语言无关跨层资产模型**：在 `CodeSymbolKind`/`CodeUsageKind` 增补通用资产类（`DATA_ENTITY`/`DATA_FIELD`/`SCHEMA`/`SQL_QUERY`/`WORKFLOW`/`JOB_STEP`/`CONFIG_KEY`/`UI_VIEW`，全部 ≤ `VARCHAR(20)` 匹配 `nop-code.orm.xml:305, 502`）与边型（`READS_TABLE`/`WRITES_TABLE`/`BINDS_BEAN`/`EXTENDS_DSL`/`TRIGGERS_FLOW`/`CONFIGURES`/`RENDERS_VIEW`），遵守 `00-vision.md` 约束 #5 复用 `nop_code_usage` 与 `extData`，不增独立边表。
  2. **Nop 平台一等公民跨层适配器（`nop-code-lang-nop-dsl`）**：基于原生 `XNode`/XDef/ORM/IoC 模型索引 `*.orm.xml`、`*.beans.xml`（显式 `<bean>`/`<property>` 注入边，以确定性 `EXTRACTED` 边替代纯启发式 `InterfaceImplSynthesizer`）、`*.xmeta`/`*.xbiz`/`*.sql-lib.xml`/`*.xwf`/`*.task.xml`/`*.view.xml`/`*.page.yaml`（Delta `x:extends` 覆盖链、GraphQL 动作、SQL 表引用、工作流调用 Bean）；按需扩展 Spring YAML/Properties、MyBatis XML、OpenAPI/GraphQL SDL、Maven `pom.xml`。
  3. **多假设歧义边裁决协议**（吸收 `copybook-reverse`）：对反射、多实现未绑 Bean、条件装配、动态 SQL 等无法静态唯一确定的边，写入 `AMBIGUOUS` 候选假设集（为 `GraphQuestionGenerator` 的 `ambiguous_edge` 提供真实生产者），支持导出带指纹结构化评审包由 AI/人工裁决回灌。
  4. **升级 `ChangeAnalyzer` 精准回归定界与 Schema 变更审计**：经 `nop-code-core` SPI 接入跨层反向影响传播与 `TESTED_BY`/字节码类引用闭包，输出 `must_test / should_test / consider_test` 三级回归清单与理由；对 `*.orm.xml`/DTO/XMeta 字段删改、缩窄、类型变更增加兼容性冲击审计（对标 `width-shift-audit`）。
- **验收判据**：修改 `nop-metadata.orm.xml` 某列或 `beans.xml` 某 Bean 定义，`getImpactAnalysis`/`analyzeChanges` 端到端追踪 ORM/Entity/XMeta/BizModel/Page 与三级回归测试清单。

#### P1-2：过程内 CFG、守卫链、到达定义切片与机械业务信号抽取
- **目标模块**：`nop-tools/nop-bytecode`（零 `nop-*` 依赖扩展）、`nop-tools/nop-lint-java`（源码快路径扩展）、`nop-code-core`（SPI 契约）、新建 `nop-code-semantic-bridge`（编排双通道，确保 `nop-bytecode` 与 `nop-lint` 零互依赖、`nop-code-flow` 单依赖 `nop-code-core`）
- **核心设计**：
  1. **编译态深精度通道（`nop-bytecode` 自含实现）**：
     - 在 `nop-bytecode` 内基于纯 `int[]` 实现 Cooper-Harvey-Kennedy 后支配树（~150 行，**零 `nop-graph-core` 依赖**），扩展 `MethodCfg` 暴露控制依赖边与基本块行号映射；
     - 复用 `ForwardSolver`（含 deadline 防挂死）新增指令级到达定义数据流分析与有序外部副作用提取（JDBC/DAO/HTTP/File IO/事务/锁，标注 `MUST|MAY`）；
     - **字节码 ↔ 源码 AST 守卫对齐桥**：在 `nop-code-semantic-bridge` 中通过 `LineNumberTable` + 分支指令极性反查 JavaParser/Tree-sitter 对应行条件 AST 还原人类可读守卫表达式；若 `.class` 缺 `-g` 调试信息或行内多分支无法唯一对齐，在 Envelope 显式发射 `BYTECODE_DEBUG_INFO_ABSENT`/`GUARD_AST_UNALIGNED` 并降级为行级摘要，绝不伪造文本。
  2. **源码态快路径通道（扩展 `nop-lint-java` `DataFlowAnalyzer`）**：将 `DefUseChain` 从局部变量扩展至字段/参数读写与条件表达式采集，支撑未编译源码秒级近似查询（Envelope 标注 `precision=HEURISTIC`）。
  3. **有界切片与机械业务信号抽取**：
     - 提供 `queryGuards(symbol, line)`、`sliceUse(symbol, varOrField, line, barriers, maxNodes)`（强杀到达定义 + 屏障截断 + 超限按块 Mod-Ref 折叠 + `unexpandedScopes[]` + `completeness: BLINDSPOT_CARRIED`）、`extractEffects(symbol)`；
     - 抽取 `decisionBranches`、`errorSurface`（`throw new NopException(ERR_CODE)` 错误码/参数/守卫）、`valueDomains`（枚举/Dict 常量）、`arithmeticAndPrecision`（`BigDecimal`/舍入锚点），支撑 AI 测试场景分母与业务规则逆向。
- **验收判据**：在 `nop-metadata-service` 真实业务方法上验证守卫合取链与 `NopException(ERR_*)` 全量抽取；`nop-bytecode/pom.xml` 保持零 `nop-*` 运行时依赖。

#### P1-3：字段级端到端数据血缘、单字段生命周期与 `nop-code` ↔ `nop-metadata` 桥接
- **目标模块**：新建独立桥接模块 `nop-code-metadata-bridge`（编译单向依赖 `nop-code-service` + `nop-metadata-dao` + `nop-metadata-api`，运行时由宿主装配 `nop-metadata-service` 激活审批工作流；两核心模块零互依赖）
- **核心设计**：
  1. **代码内字段级值流、注册表对账与子链裁剪**（吸收 `tools/lineage` WI-L6 与 `cobol-business-flow-narrative`）：
     - 基于 P0-3 字段 `READ`/`WRITE` 与 P1-2 过程内 def-use/getter-setter/DTO-Entity 拷贝识别产出 `FIELD --ASSIGN/TRANSFORM/PASS--> FIELD` 血缘；无法对齐的复杂拷贝记入 `unalignedLines` 禁发笛卡尔积假边；
     - 内置**锚符号子链裁剪**（防 hub 字段闭包爆炸）、**读写注册表与血缘边一致性交叉对账**（不一致双双入盲区）、以及 **Mock/Stub 证据免责标注**（只作接口协议证据，不作业务语义证据）。
  2. **跨模块拼接端到端血缘与单字段生命周期视图**：利用 P0-2b 稳定 `specId` 将代码 `UI/API 字段 ↔ DTO/Entity 字段 ↔ DAO/SQL` 与 `nop-metadata` `NopMetaLineageEdge`（SQL AST 列/指标血缘）拼接为双粒度（单元 + 字段/列）统一血缘，提供 `up/down/both` 有界查询、`field-states`、`toStory` 四段叙事、**单字段生命周期视图**（定义→写入方→消费方→值域校验→盲区→推断清单）与成对关系视图（实证 `[证]` 与推断 `[推]` 分栏）。
  3. **审慎复用 `nop-metadata` 知识治理与审批流（明确 4 项运行时边界）**：
     - **首期合规集成面**：经 `bizObjectManager().getBizObject("NopMetaTagLabel").invoke("save", ...)` 写入 `entityType="NopCodeSymbol"`、`labelType="Automated"`（合规白名单，禁传 `Generated`，见 `NopMetaTagLabelBizModel.java:155-167`），直接复用 `NopMetaGlossaryTerm` 关联与 `tagLabelConfirmApproval` 审批流（`Suggested → Confirmed`）；
     - **`entityId VARCHAR(32)` 硬约束适配**（`nop-metadata.orm.xml:3258`）：待 OQ-2 裁定——方案 A：32-hex SHA-256 截断键入 `entityId` + `metadata` (`json-4000`) 存完整 `specId`/`indexId`/`businessDomainId`（零 ORM 变更）；方案 B：`plan-first` 扩列 `ENTITY_ID` 至 `VARCHAR(200)`；
     - **显式边界声明**：`NopMetaDataProductBizModel`（`LINKABLE_ASSET_TYPES`）与 `LineageTagPropagationProcessor`/`AutoClassificationProcessor`（`propagateTags`/`suggestTags`）当前硬编码仅接受元数据实体，`NopMetaBusinessDomain` 无多态资产关联表——代码社区→业务域映射首期经 `NopMetaTagLabel.metadata` 或 `nop-code` 保留层承载，是否扩宽 `nop-metadata-service` 白名单另行评估，不暗渡陈仓。
- **验收判据**：从任一 ORM 字段出发，一次查询返回上游代码写点与下游 SQL 视图/指标列，未解析跳转入 `unresolved[]`；在装配 `nop-metadata-service` 的集成测试中完成代码符号标签 AI 提审→人工确认闭环。

#### P1-4：静态-动态合流、防漂移覆盖差分与测试深度治理（**前置依赖：ADR-5 裁定**）
- **目标模块**：`nop-code-core`（观测 SPI）、`nop-code-flow`（经 SPI 消费，维持单依赖）、独立观测摄入组件（挂 `nop-code-service` 或 CLI）
- **核心设计**：
  1. **JaCoCo 覆盖率并集摄入 + 前沿四分桶 + 逐案行集差分（对标 `exec-union-census` + `exec-line-diff`）**：
     - 吸收 `ai-dev/tools/coverage-baseline.mjs` 既有 JaCoCo XML 解析口径，提供 `ingestCoverage` 计算全量套件的行/分支并集（`branchHits`）与暗代码四分桶，叠加 P1-2 守卫链输出前沿未开门清单；
     - 提供 `coverageDiff(before, after, targetClass)` **逐用例 + 并集主源行集 SET 差分**（对标 `exec-line-diff`），防止测试桩/夹具调整引发汇总覆盖率归属重聚假增量；遵循不改生产源码提覆盖率的纪律（测试侧用 Nop Delta / mock 隔离覆盖层并核对同步一致性）。
  2. **动态轨迹摘要与静动对账（`reconcile`）**：定义默认脱敏的轻量 JSONL 事件格式（可接入 JUnit/`nop-autotest`/OpenTelemetry Span/`nop-xlang-debugger`），将运行观测与静态声明点对账；为 `DeadCodeDetector` 引入「静态调用 / 跨层 DSL 入口 / 运行观测」分级证据，压低框架反射假阳性，严格隔离 `STATIC_POSSIBLE` 与 `DYNAMIC_OBSERVED`。
  3. **测试深度治理与防空洞门（对标 `test-authoring`）**：结合真 `TESTED_BY`、覆盖率并集与 `nop-lint` 测试断言规则，计算可复算指标 `depth_ratio = D3+/total`；针对 `nop-autotest` 快照与集成/E2E 测试建立**三段供数门**（输入非空有业务构成 / 变更前后路径覆盖增量可复算 / 输出业务断言非平凡）与独立 oracle 先行核查（严禁未审直录当前程序输出充当回归期望）。
- **验收判据**：导入 JaCoCo XML 后秒级输出前沿单臂未走分支与守卫链；`coverageDiff` 精确给出 `gained/lost` 行集；`DeadCodeDetector` 对已观测或 `beans.xml`/`xbiz` 注册入口不再误报高置信死代码。

---

### 5.3 P2：分层标注覆盖层、DeepWiki 证据包、多视图聚类、文档对账与增量变异

#### P2-1：分层 AI/人工语义标注与人工补链覆盖层（staleness 增量门）
- **目标模块**：`nop-code-service` / `nop-code-metadata-bridge`
- **核心设计**：基于 P0-2b 的 `specId`/`nodeHash`，建设与机械索引物理隔离的语义保留层（本地 YAML twin 或 `nop-metadata` 标注表，见 OQ-2），承载业务 `label`/`description`/业务伪代码与人工补链（`MANUAL`，置信度恒为 `ASSERTED`、附 `reviewer`/`rationale`/`evidence`，永不升格为 `EXTRACTED`）；源 `nodeHash` 变更时通过 `staleness` 命令精准列出过期标注清单驱动增量补标。

#### P2-2：`nop-deepwiki` 证据包化升级、交互式控制台与配方化 UI 手册（控制台需 ADR-4）
- **目标模块**：`.agents/skills/nop-deepwiki/`（遵循 `.agents/skills/README.md` ~120 行主文件 + `references/` 下沉规范，并同步更新 `ai-dev/design/nop-deepwiki/00-overview.md:5` 原 `.opencode/skills/` 锚点）、`nop-code-service`、`nop-code-web`、`nop-entropy-e2e`
- **核心设计**：
  - 兑现 `ai-dev/design/nop-deepwiki/01-toolchain-absorption-design.md` P1-1：由 `nop-code` 导出确定性 `evidence.yaml` + 有界 `evidence-summary.yaml`（模块地图、双口径出度枢纽、依赖矩阵、错误码/API 面、解析盲区 `gaps`），替代 `GraphWikiExporter` 简陋列表；
  - 吸收 `cobol-deepwiki` 与 `cobol-business-flow-narrative` 的确定性门禁：`fix-citations` + `recount-coverage` + 句级双向引用闭包校验 + `check-wiki --strict --verify-claims`；
  - 若 ADR-4 解禁交互式可视化，升级 `nop-code-web` 为多视角控制台（Overview 五维健康 / Inspector / 分片 Lineage / 3 层 LOD 图 ≤300 节点 / Quality），并吸收 `ui-user-manual` 范式，复用 `nop-entropy-e2e/` Playwright 基建提供「配方 YAML + DOM 标注覆盖层 + UI 构建指纹保鲜门」的用户手册生成能力（若 ADR-4 维持不解禁，UI 手册能力可独立服务平台既有 `nop-datav`/`nop-metadata-web` 页面，按需延后）。

#### P2-3：多视图业务域聚类 + 复用底层文档库的文档-代码双向对账
- **目标模块**：`nop-code-service`、`nop-graph-core`、`nop-runner/nop-cli-core`（复用 `nop-format/nop-pdf` + `nop-ooxml-docx`）
- **核心设计**：
  - 扩展社区发现支持**四视图投票/加权聚类**（调用图社区 × 共享 ORM/DB 数据实体亲和 × 路由/工作流入口相位 × 模块/包命名层级），缓解超 10,000 节点 Leiden 退化与公共工具类粘连；
  - **准确复用底层文档库（不误用 `CliExtractCommand`）**：将 `nop-format/nop-pdf`（`PageTextExtractor`/`PdfOutlineExtractor`/`TabulaTableHelper`，当前在 `nop-cli-core/pom.xml:290-294` 仅为 `test` scope）升格为生产依赖（或建独立文档归一化子命令），结合 `nop-ooxml-docx`，吸收 `raw-document-processing`「分诊 + 标题树恢复 + 双盲保真共识」契约产出结构化文档骨架，再与代码聚类/符号双向对账，产出「缺口 / 盲区 / 命名冲突」三清单。

#### P2-4：增量变异测试通道（开发期独立工具，严守 IB-G1/IB-G5）
- **目标模块**：独立开发期工具模块 `nop-tools/nop-mutation`（仅经 `nop-ib` HTTP `/v1/run` 消费增量编译与测试选择，不入任何发布模块 classpath）
- **核心设计**：针对 `--changed-lines` 生成高信号业务变异体（边界条件、逻辑翻转、空值/异常分支），跑受影响测试集并输出 `convertedKilled` kill-proof 与 survivor triage 台账（含人工 `human:` 审批的 `equivalent` 区），将 AI 测试验收从"看覆盖率"升格为"证防回归咬合力"。

---

### 5.4 既有 ADR 边界总表：严格遵守 vs 需人类显式裁定修订

#### A. 严格遵守、明确拒绝的候选方向（不修订既有 ADR）

| 候选方向 | 裁定 | 依据 |
|---|---|---|
| 为 `nop-code` 新增独立 MCP Server 替代 GraphQL | **拒绝** | 维持 `ai-dev/design/nop-code/00-vision.md` §十 ADR（服务端统一 GraphQL，本地消费走 `nop-cli` 与受控 `nop-ai` 执行器） |
| 引入外部重型服务（jdt.ls / Neo4j / Elasticsearch） | **拒绝** | 维持 `ai-dev/design/self-contained-design.md`、`nop-refactor/00-vision.md` 与 `nop-code` N6.1 可移植 SQL 裁定 |
| 在 `nop-code-core` 中硬编码 COBOL/JCL/CICS 专有概念 | **拒绝** | 维持 `nop-code/00-vision.md` 约束 #1（语言无关通用模型；遗留语言走独立 SPI 适配器） |
| 自建全程序指针分析 / NullAway 式全程序注解推导引擎 | **拒绝** | 维持 `nop-tools/nop-bytecode/docs/gap-ledger.md` G5 裁定（跨过程污点维持 G3 外部窄桥接） |
| 用 Embedding/RAG 替代确定性行级引用与证据包 | **拒绝** | 维持 `ai-dev/design/nop-deepwiki/00-overview.md` ADR（向量搜索仅作候选召回辅助） |
| 在 `nop-code` 内重复建设术语表、审批流与独立 SQL 血缘引擎 | **拒绝** | 复用 `nop-metadata` 既有合规面与审批流，禁双套真相 |
| 为裸 `List<T>` 强行改造 `nop-graphql-core` 加顶层单键 `extensions` | **拒绝** | `GraphQLEngine.java:636-664` 无写通路且多操作查询会键碰撞；改用强类型 `*WithEnvelope` + 原生 `IServiceContext` 响应头，零框架核心入侵 |

#### B. 突破既有 `nop-code/00-vision.md` 裁定、立项前必须由人类显式批准修订的 5 项（ADR-1 ~ ADR-5）

| 编号 | 关联建议 | 触碰的既有裁定（精确锚点） | 建议修订方向与理由 |
|---|---|---|---|
| **ADR-1** | P1-0（离线事实包 + 本地 `serve` 守护） | `nop-code/00-vision.md:22, 86`（§六 #4：集群式服务，非单机本地工具） | 扩展为「**内核共用、双形态部署**（集群 DB 服务 + 单机本地 CLI/daemon）」，消除本地 AI 代理被迫使用外部 `.codegraph` 的摩擦 |
| **ADR-2** | P1-1（跨层 DSL/数据/配置资产与边） | `nop-code/00-vision.md:46, 84, 137`（§六 #2 新增边型需人决策；约束 #5 不增独立边表） | 批准在 `CodeSymbolKind`/`CodeUsageKind` 增补语言无关跨层资产与边枚举，严守约束 #5（复用 `nop_code_usage` 与 `extData`，不增独立边表） |
| **ADR-3** | P0-2b（前置 `specId` + `nodeHash`） | `nop-code/00-vision.md:87`（§六 #5 ID 生成策略变更需人决策） | 批准增补行号无关 `specId` + `nodeHash` 平行规范键（兼容既有 `id` 主键，作为跨索引血缘/覆盖/标注稳定外键） |
| **ADR-4** | P2-2（`nop-code-web` LOD 交互控制台） | `nop-code/00-vision.md:63`（§四 Non-Goals 拒绝交互式图谱可视化） | 若希望 `nop-code-web` 承担工程与业务理解工作台，需显式解禁该 Non-Goal（限定为有界 LOD 消费前端）；否则维持仅导出 GraphML/Mermaid/JSON |
| **ADR-5** | P1-4（静态-动态合流：覆盖并集 + Trace/Reconcile） | `nop-code/00-vision.md:60, 93`（§四/§七 去除运行时分析，聚焦纯静态结构） | 维持「不做 APM/性能剖析器」底线，但显式允许 `nop-code` 经只读观测 SPI 消费外部 JaCoCo 覆盖与运行轨迹摘要以校准死代码、影响分析与测试前沿 |

---

## 6. 平台协同架构蓝图与分阶段落地路线

### 6.1 严格无环的模块依赖与协同蓝图

```text
  ┌──────────────────────────────────────────────────────────────────────────┐
  │                        AI Agent & 开发者统一消费层                         │
  │  GraphQL API (NopCode/Lint/Refactor/Meta) + *WithEnvelope 包装契约        │
  │  nop-cli (薄转发: lint/refactor/bytecode + code)  ──▶ nop-ai-toolkit     │
  │  nop-ai/nop-ai-code-tools (直连执行器, 原生过 Gate ④) ──▶ nop-ai-toolkit │
  │  nop-deepwiki (证据包消费)  |  nop-code-web (可选 LOD) + Playwright 手册  │
  └──────────────────────────────────┬───────────────────────────────────────┘
                                     │ AnalysisEnvelope (status/limitations/caliber/stale守卫)
  ┌──────────────────────────────────▼───────────────────────────────────────┐
  │                     服务编排与跨模块桥接层（单向汇总）                      │
  │  nop-code-service  |  nop-code-semantic-bridge  |  nop-code-metadata-bridge
  └───┬───────────────┬──────────────────┬────────────────────┬──────────────┘
      │               │                  │                    │
      ▼               ▼                  ▼                    ▼
 ┌─────────┐   ┌──────────────┐   ┌─────────────┐      ┌──────────────┐
 │nop-code-│   │nop-code-lang-│   │nop-bytecode │      │nop-metadata  │
 │core/flow│   │java/py/ts/go/│   │(零nop-*依赖)│      │SQL列血缘     │
 │(flow单依│   │rs/cs/nop-dsl │   │MethodCfg +  │      │术语/TagLabel │
 │赖core)  │   │+ 纯JDK源根   │   │int[]后支配树│      │审批流(save)  │
 └────┬────┘   └──────┬───────┘   │ForwardSolver│      └──────────────┘
      │               │           │+ 轻量类事实 │◄─── nop-ib (单向消费,
      ▼               ▼           └─────────────┘     严守 IB-G1/IB-G5,
 ┌─────────┐   ┌──────────────┐                       禁被发布模块依赖)
 │nop-graph│   │nop-treesitter│   nop-lint-java/js (经 bridge 消费, 与 nop-bytecode 零互依)
 └─────────┘   └──────────────┘
```

### 6.2 分期实施与 Protected Area 清单（供立项参考）

| 阶段 | 包含条目 | Protected Area 与版本/门禁提示 | 核心可验收里程碑 |
|---|---|---|---|
| **Phase A（P0 基线加固，零定位 ADR 冲突）** | P0-1（6 项活体缺陷 + 接线 + 同步修 `TestIndexNopXlangModule`）+ P0-2a（`AnalysisEnvelope` + `*WithEnvelope` + 健康/盲区）+ P0-2b（经 ADR-3 批准后落 `specId`/`nodeHash`）+ P0-3（Java 跨文件解析 + 可选 TS 窄桥 + `CodeUsage` `READ`/`WRITE` + `nop-bytecode` 轻量类事实下沉）+ P0-4（`nop-cli bytecode` + `NopBytecodeMain --help` + 远端 `nop-cli code` + `nop-ai-toolkit`/`nop-ai-code-tools` 执行器） | ① `nop-code/model/nop-code.orm.xml`（ORM，`plan-first`）；② `nop-code-api` / `nop-graph-api`（跨模块公共 API，`plan-first`）；③ **`nop-code-*` 当前版本 `1.0.0-SNAPSHOT` 且未入 `nop-bom/pom.xml` 托管**（根仓 `2.0.0-SNAPSHOT`），跨模块消费前须统一版本入 BOM 或显式声明；④ `nop-cli-core/pom.xml` 新增 `nop-bytecode` 依赖须核 ASM `9.7.1` 兼容；⑤ 新增 `IToolExecutor` 必过 Gate ④ `check-ai-tool-executor-boundary.mjs`；⑥ 零改动 `nop-graphql-core` | 6 项缺陷回归全绿；`nop-code` 多模块实索引 `intraProjectResolutionRate ≥ 85%`；单对象与 `*WithEnvelope` 查询带 `AnalysisEnvelope`；`nop-cli bytecode --help` exit 0；Gate ④ 全绿 |
| **Phase B（P1 深度、跨层与静动合流）** | P1-0（经 ADR-1 + OQ-1 裁定后实施离线包与 `serve`）+ P1-1（经 ADR-2 批准后落 Nop DSL 跨层图 + 多假设评审 + 精准回归）+ P1-2（`nop-bytecode` 守卫链/切片/副作用 + AST 对齐桥 + 机械业务信号）+ P1-3（字段级血缘/生命周期 + `nop-code-metadata-bridge`）+ P1-4（经 ADR-5 批准后落 JaCoCo 并集前沿 + `coverageDiff` + Trace/Reconcile + E2E 三段门） | ① `nop-code-core` 枚举/模型与 `nop-metadata/model/nop-metadata.orm.xml`（若 OQ-2 选扩列 `ENTITY_ID`，`plan-first`）；② `nop-bytecode` 零 `nop-*` 运行时依赖门禁；③ `nop-code-flow` 单依赖 `nop-code-core` 门禁；④ `nop-metadata` 桥接仅走 `NopMetaTagLabel.save` 合规白名单 | 端到端演示：① 修改 `*.orm.xml` 字段 → 跨 ORM/Biz/SQL/Page 影响 + 三级回归清单；② 导入 JaCoCo XML → 前沿单臂未走分支 + 守卫合取链 + 变量写点 + 逐案行集差分；③ ORM 字段上下游代码+SQL 血缘与人工标签审批闭环 |
| **Phase C（P2 知识资产与工程闭环）** | P2-1（分层标注/人工补链 + staleness 门）+ P2-2（`nop-deepwiki` 证据包与引用门 + 经 ADR-4 批准后的 LOD 控制台 + Playwright `ui-user-manual` 配方）+ P2-3（4 视图聚类 + 升格 `nop-pdf`/`nop-ooxml` 文档对账）+ P2-4（独立 `nop-tools/nop-mutation` 增量变异） | `nop-mutation` 仅经 `/v1/run` 消费 `nop-ib`、不入发布 classpath；`nop-deepwiki` 遵循 `.agents/skills/README.md` ~120 行主文件 + `references/` 下沉规范并同步更新设计锚点 | `nop-deepwiki` 零 grep 消费 `nop-code` 证据包并通过 `--strict --verify-claims`；源码重索引后 AI 标注零丢失并精准标出过期项 |

---

## 7. Open Questions（需人类架构师裁决）

- [ ] **OQ-1（ADR-1 定位扩张与离线存储选型）**：是否批准修订 `nop-code/00-vision.md` §六 #4 支持「集群 DB 服务 + 单机本地 CLI/daemon」双形态？若批准，离线存储选：① 嵌入式 H2（零双写复用 `nop-code-dao`）、② `nop-duckdb` + Parquet（列式分析查询强且开放归档）、③ 确定性 JSON/YAML 静态快照，还是「嵌入式工作库 + `export-facts` 导出确定性事实包」双层形态？
- [ ] **OQ-2（`nop-code` ↔ `nop-metadata` 桥接与 `entityId` 长度裁定）**：代码符号术语/审批流标签是否统一走 `NopMetaTagLabel.save`（`entityType="NopCodeSymbol"`、`labelType="Automated"`）？针对 `nop-metadata.orm.xml:3258` `ENTITY_ID VARCHAR(32)` 限制，选「方案 A：32-hex 哈希键 + `metadata` JSON 存完整 `specId`（零 ORM 改动）」还是「方案 B：`plan-first` 扩列 `ENTITY_ID` 至 `VARCHAR(200)`」？是否同时规划扩宽 `nop-metadata-service` 的 `DataProduct`/`propagateTags`/`suggestTags` 白名单？无 `nop-metadata` 轻量单机场景是否允许 YAML twin 文件？
- [ ] **OQ-3（ADR-2 / ADR-3 / ADR-4 / ADR-5 裁定）**：是否批准：① 增补语言无关跨层资产/边枚举（ADR-2，守不增独立边表约束）；② 前置引入 `specId` + `nodeHash` 平行规范身份（ADR-3）；③ 解禁 `nop-code-web` 有界 LOD 交互图控制台（ADR-4）；④ 允许 `nop-code` 经只读观测 SPI 消费外部覆盖率与轨迹摘要做静动合流（ADR-5，不自建 APM）？
- [ ] **OQ-4（过程内分析双轨与非 JVM 语言范围）**：P1-2 是否采纳「已编译 Java 走 `nop-bytecode` 精确 CFG + `LineNumberTable`/AST 对齐桥，未编译降级 `nop-lint-java` 源码近似并在 Envelope 标 `HEURISTIC`」双轨策略？对 Python/TS/Go/Rust 是否规划基于 `nop-treesitter` 的轻量通用 CFG，还是首期聚焦 Java + Nop DSL？
- [ ] **OQ-5（`nop-ai-code-analyzer` 收敛、`nop-code` BOM 托管与遗留语言边界）**：是否同意先将 `nop-code-*` 统一对齐至 `2.0.0-SNAPSHOT` 并纳入 `nop-bom` 托管，再让 `nop-ai-code-analyzer` 新建单向依赖指向 `nop-code-lang-java` 收敛重复 Java 解析？COBOL/JCL 等遗留语言适配器是否明确留给下游领域项目按 SPI 挂载？
- [ ] **OQ-6（变更分析与 `nop-ib` 联动及 `ui-user-manual` 优先级）**：鉴于 IB-G1/IB-G5 禁止发布模块依赖 `nop-ib`，PR/工单的「`nop-code` 跨层影响评估 + `nop-ib check` 精准增量回归」是由上层编排层（`nop-cli`/`nop-ai-agent` 技能）经 CLI/HTTP 串联，还是仅共享 `nop-bytecode` 类事实层？`ui-user-manual` 配方化截图标注能力是随 ADR-4 在 P2-2 启动，还是优先服务平台既有 Web 模块？

---

## 8. Conclusion（待决策推荐路径）

本报告当前为 `open`（待人类架构师裁决 OQ-1~OQ-6 与 ADR-1~ADR-5 后转 `resolved` 并拆分 `ai-dev/design/` 与 `ai-dev/plans/`）。基于源码实证与投入产出比，推荐决策路径如下：

1. **立即启动零 ADR 冲突的 Phase A（P0-1 + P0-2a + P0-3 + P0-4）**：先行修复 6 处活体缺陷与空洞语义、落地零框架入侵的 `AnalysisEnvelope`（单对象字段 + `*WithEnvelope` + `IServiceContext` 响应头）、以零环方式补强 Java 跨文件类型解析与 `CodeUsage` 字段读写、并开放 `nop-cli bytecode` 与过 Gate ④ 的 `nop-ai` 代码智能执行器——此阶段即可将当前 `nop-code` 的分析可信度与 AI 可用性提升一个量级。
2. **同步组织人类评审裁定 ADR-1~ADR-5 与 OQ-1~OQ-3**：优先批准 **ADR-3（`specId`/`nodeHash`）**、**ADR-2（Nop DSL 跨层图）** 与 **ADR-5（静动合流只读观测 SPI）**，这是解锁「跨 ORM/XBiz/SQL 影响分析、过程内守卫链与覆盖率深驱、字段级端到端血缘」的核心前提；再按实际本地开发痛点裁定 **ADR-1（离线事实包与常驻 `serve`）** 与 **ADR-4（交互控制台）**。
3. **坚持"整合孤岛、绝不另起炉灶"的演进纪律**：复用 `nop-bytecode` 承载零依赖 CFG 与共享类事实、复用 `nop-metadata` 合规面承载 SQL 列血缘与审批流标签、复用 `nop-lint-java`/`nop-lint-js` 与 `nop-format/nop-pdf` 底层库、拒绝重复造 MCP Server/重型外部引擎/全程序指针分析，确保复杂度始终受控。

---

## 9. References

### 本仓规范与源码锚点
- `docs-for-ai/01-repo-map/module-groups.md` — 仓库模块分组与工具链职责权威
- `docs-for-ai/03-modules/nop-code.md`、`nop-code/model/nop-code.orm.xml` — `nop-code` API、13 实体 ORM 模型与并发/上界契约
- `docs-for-ai/03-modules/nop-metadata.md`、`nop-metadata/model/nop-metadata.orm.xml` — `nop-metadata` 元数据、SQL 列级血缘、术语/域/审批流与 `NopMetaTagLabel.entityId` 约束
- `docs-for-ai/03-modules/nop-bytecode.md`、`nop-tools/nop-bytecode/pom.xml`、`nop-tools/nop-bytecode/docs/gap-ledger.md` — 字节码 CFG/抽象解释通道、零 `nop-*` 依赖裁定与缺口账本
- `docs-for-ai/03-modules/nop-treesitter.md`、`docs-for-ai/03-modules/nop-duckdb.md` — 纯 Java Tree-sitter 证明级语义层与 DuckDB 分析执行层契约
- `nop-tools/nop-ib/pom.xml`、`nop-tools/nop-lint/nop-lint-java/src/main/java/io/nop/lint/java/semantic/JavaTypeResolver.java`、`nop-tools/nop-lint/nop-lint-js/src/main/java/io/nop/lint/js/tsc/NodeTscBridge.java`
- `nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/GraphQLEngine.java`
- `nop-runner/nop-cli-core/pom.xml`、`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliLintCommand.java`、`CliExtractCommand.java`
- `nop-ai/nop-ai-toolkit/src/main/java/io/nop/ai/toolkit/tools/GraphqlQueryExecutor.java`、`.agents/skills/README.md`
- `ai-dev/tools/check-ai-tool-executor-boundary.mjs`、`ai-dev/tools/coverage-baseline.mjs`、`ai-dev/tools/check-nop-code-invariants.mjs`
- `ai-dev/design/nop-code/00-vision.md`、`ai-dev/design/nop-code/01-architecture-baseline.md`
- `ai-dev/design/nop-lint/00-overview.md`、`ai-dev/design/nop-refactor/00-vision.md`、`ai-dev/design/self-contained-design.md`
- `ai-dev/design/nop-deepwiki/00-overview.md`、`ai-dev/design/nop-deepwiki/01-toolchain-absorption-design.md`
- `ai-dev/analysis/2026-09-23-codegraph-survey-vs-nop-code.md`、`ai-dev/logs/2026/12-03.md`

### 对标项目参考（外部工作区，仅作调研证据，不作仓内相对链接）
- `c:/workspace/cobol-robot/AGENTS.md`
- `c:/workspace/cobol-robot/.agents/skills/README.md` 及全部 22 个 `SKILL.md` 与核心 `references/`
- `c:/workspace/cobol-robot/docs/guides/analysis-strategy.md`、`cobol-robot-guide.md`、`codegraph-ui-manual/README.md`
- `c:/workspace/cobol-robot/cli/user-guide/static-analysis.md`、`cross-layer-lineage.md`、`codegraph.md`、`trace-observability.md`、`ai-assisted.md`、`program-summary.md`
- `c:/workspace/cobol-robot/tools/ssa/README.md`、`tools/lineage/README.md`、`tools/cobol-deepwiki/README.md`
