# nop-code 性能优化设计（Performance Optimization）

**范围**：`nop-code/` 全模块组（nop-code-core / nop-code-lang-* / nop-code-flow / nop-code-service / nop-code-api / nop-code-meta / nop-code-dao，复用 `nop-graph`、`nop-search`、`nop-treesitter`、`nop-orm`、`nop-code` 生成管线）；不改 `nop-graph`、`nop-search`、`nop-treesitter` 的能力边界，只调用。
**状态**：active（规范性；只描述当前有效设计，不写日期/历史/进度；进度见 `ai-dev/backlog/nop-code-performance-optimization-roadmap.md` `## Work Item Status`）。

> 本档为规范性文档：只描述当前最终设计；变更历史见 git 与 `ai-dev/` 时效性文档。**性能改进不得以牺牲既有正确性/并发/不变式契约为代价；任何顺序或并行改动必须先过“字节级一致 + 既有测试 + 不变式门禁”。**

---

## 一、设计结论（核心决策）

1. **正确性契约先于性能。** 不得破坏：`SymbolTable` 并发契约（`ConcurrentHashMap`、`putIfAbsent`、`getAll` 同步防御快照、frozen）、`CallGraph` 同步 + 全快照/`getForwardMap` 深拷贝、`CodeCacheManager` 失效点提交、`withIndexLock` per-index `ReentrantLock`、`CodeIndexAfterCommit`、图物化单飞 + 失败退避 + 规模守卫 + 截断 WARN、搜索 afterCommit + best-effort + `removeStaleSymbolDocsForFile`、shard 原子发布、增量失败文件语义、`precheckIndexInputScale`、**C5 上限惯例**、**禁止静默跳过**、**无空壳**。（§三）
2. **先测量，再优化。** 没有可复现的性能基线 + 字节级一致性回归，就不宣称“提速”。性能优化项默认为 `optimization candidate`，须以测量数据晋升。（§四 M0）
3. **确定性是并行的前置。** 输出顺序、去重键、id 必须与现状可复现等价；并行只改变“怎么算”，不改变“算出什么”。采用 **ordered merge**：保留当前遍历顺序 + `SymbolTable.add` last-wins 语义（或显式改 `putIfAbsent` 并以字节级测试证明等价）；不引入“哪个线程先到谁赢”。（§4.1）
4. **并行单文件分析（激活已预留但未使用的 `ProjectAnalyzer.executor`）。** `executor` 当前 “Reserved for future parallel analysis. Currently unused.”；`CodeIndexService` `new ProjectAnalyzer(registry)`. 有界线程池；`ILanguageAdapter.getFileAnalyzer()` **每任务返回新实例** + 重放每实例配置；**不假设 `ILanguageAdapter` 返回新实例**；**not sharing `compat.TSParser`**；**先逐语言证明 `analyze` 纯净 + 线程安全**（`JavaFileAnalyzer` 每实例可变字段/setter + `CombinedTypeSolver`/`JavaSymbolSolver` + `JavaParserFacade.get` synchronized + 每次 `new JavaParser` + same-file `symbolMap`; tree-sitter `nop-treesitter` **main 纯 Java + blob**，**`io.github.bonede` test-scope**，`TreeSitterNativeAvailableCondition` vestigial，**`compat.TSParser` NOT thread-safe→per-call `new`**，shared `TreeSitterLanguage`/`Language` **safe-after-setup NOT `final`-immutable**（`setExternalScannerFactory` before publish + `validSymbolCache` + `scannerProgramValidated` + `observedNodesPerByte` + 暴露内部数组；identity；same `Language`），per-call `TSTree` immutable read-only + `ScannerVM` `ThreadLocal` + scanner per-parse + per-GLR-version + `DefaultTreeSitterLanguageProvider` CHM；**not pure-no-native anywhere**；不安全语言保持串行）；保留输入包络守卫 + 单文件失败隔离。（§4.1）
5. **并行调用解析。** `ProjectAnalyzer.resolveCalls` 在已建成的 `SymbolTable`（CHM）上并行；每文件产出，ordered apply；不改变 `CallReferenceResolver` 语义（精确 QN → 剥参 → `INFERRED`；calleeId 为空不落边）。（§4.2）
6. **更便宜的 Java 符号解析。** `JavaFileAnalyzer` 当前每 `MethodCallExpr` `expr.resolve()` + `catch(Exception)` 降级 + 仅 `ReflectionTypeSolver`（无源码/Jar 解析器）+ 每次 `new JavaParser`；失败对 project 类型常态。决策：使 JavaParser 符号解析可选/更省，**优先复用 nop-code 自有 `CallReferenceResolver` + 同文件兜底**，不要求跨文件 JavaParser 求解；不为“更精确”引入 native 解析。（§4.2，对照 codegraph 的“resolution/synthesis not native ~1.4× not worth correctness moat”）
7. **持久化：减少每行往返，保留批处理与重试安全。** `saveReplacingExisting` 的 per-entity `session.get` **不得**仅因“已 delete 就一定缺席”而移除（还要看同 session 已暂存 insert + 同文件重复 id + flush 时机 + 重试）；新增“DB 缺席 **且** session 无暂存 insert”+ 重复 id 处理 + flush-safe 批；**`BatchQueue` 纯内存分块不提交**；`session.flush()`=`CascadeFlusher`+`SessionBatchActionQueue`→`JdbcEntityPersistDriver`→**`JdbcBatcher` `addBatch/executeBatch`**；**nop-orm 无 `saveAll`/`merge`/public JDBC batch**；`batchSaveOrUpdate`/`batchDelete`=loop+flush；`updateManyDirectly`→`flushActionQueue`；**`JdbcBatcher` `max-batch-update-size=200` `supportBatchUpdate` `SUCCESS_NO_INFO→1` `EXECUTE_FAILED→0` `supportBatchUpdateCount=false` `forceTxn`；`rewriteBatchedStatements` not framework-set; `flush()` not commit; `evictAll` not clear batch queue; H2 vs MySQL dialect**；**not inventing second form**;`BatchQueue(500)`/`EDGE_SAVE_BATCH=500`/`BATCH_SIZE=1000`/`MergedTableContext`/`resolveQualifiedNamesToIds` 保留；query-first upsert 对增量重试保留；`persistInSession` 顺序（`deleteByIndex`→persist→…）、`session.clear()`、`sourceCode` 释放**在最后一次读之后**、**不**producer 侧释放（指纹链）保留；`withIndexLock`、`precheckIndexInputScale` 顺序保留；scalar `selectFieldsByQuery`.（§4.3）
8. **稳定 id + 稳定排序 + ordered matching（独立的确定性工作）。** 为并行 + 增量 + 幂等，符号/边 id 从 `UUID.randomUUID` 改为**内容派生的 36 字符稳定 id**（`DigestHelper.sha256Hex`，`codeId precision=36`），并明确哪些 id 变（symbol/call/inheritance/annotation/semantic + `InterfaceImplSynthesizer`/`SpringEventSynthesizer`/`AnnotationPatternExtractor`/`DocKeywordExtractor`/`NameSimilarityExtractor`/`LlmSemanticEdgeExtractor`…；**no `generateSymbolId` today**；`nop-code-lang-*` 全 UUID）、重算下游（`callerId`/`calleeId`、usage、dependency、flow、membership）、与 `putIfAbsent`/`add`、C5、`TestNopCodeIndexIdempotencyInvariant`、invariant-loop T1/T2、`KNOWN_NON_IDEMPOTENT` 不恢复、`getByQualifiedName` 单值；**ordered matching `qualified_name + kind + signature + position`**（external codegraph #2276 + stable-id tools + SCIP readable string；nop-code 已 `snapshotSymbolQualifiedNames`+`restoreDependentCalls` on qn）；**对抗 overload/重名 uniqueness**；**byte-identical 以“post-M1”为基线**（不能对比 M1 前随机 id 基线）。**保留已稳定的 `generateFileId` sha256-36 / `NopCodeFile.fileHash` sha256 full / `NopCodeUsage.id` sha256-36 / route sha256-36 / `NopCodeDependency` sha256+collision retry + `dependencyKeyHash` / `DigestHelper`.** 此项**先 Decision 后 Fix，plan-first**。（§4.1，对照 codegraph stable ids）
9. **缓存：per-index 锁 + 有序重建 + 增量 + 只读；保留冻结契约。** `CodeCacheManager` 单一全局 `ReentrantLock` → per-index；**不**移除 `getAll` 同步防御快照 + `getForwardMap` 深拷贝 + `CallGraph` 同步 + “frozen”；`findAllByQualifiedNamePrefix` 全扫 → 前缀索引/有序结构；增量更新缓存而非总是重建；**不**破坏失效点提交 + LRU/TTL + caps + truncated。**CodeRelationGraph** per-query 全量重载 → 缓存 + 失效（不是静默截断）。**不**把“可安全去 copy”写成目标。（§4.4）
10. **DB 图后端：在既有裁定内推进，不新建图库。** 既定 **N6.1 = 可移植 SQL CTE**（否决 PG-ltree/AGE/Neo4j）+ **N6.2 `DbCodeRelationGraph`**；本设计**不**新增 `ICallGraph`/`ISymbolTable`（复用 `IGraph`，A2）；推进 = 把 `DbCodeRelationGraph` **接线到 hot path** + 评估 additive 复合索引 + 仍保留 in-memory `CodeCacheManager`/`CodeRelationGraphLoader` 作为等价实现 + 有界 `traverseBounded` + caps；**not wired today** 是现状，不是目标放弃。**与 docs-for-ai line 76 / `nop-code` architecture README “查询路径无状态”的目标与 live 的 `CodeCacheManager` rebuild-from-DB + in-memory `CodeRelationGraphLoader` 的现状需协调；不回写 completed N1.3 历史。**（§4.4，A3 live caveat）
11. **图指标物化：保留无条件重算 + invalidate-all + 单飞 + 原子发布；缩小触发/合并，不改语义。** `GraphMetricMaterializer.materialize` 无条件重算 + `deleteByIndex`→replaceRows 一事务 + `session.clear()` 顺序 + per-index `tryLock` + `reason=in-progress`/`cooldown-active` + rethrow + 规模守卫（`MAX_NODES_FOR_COMMUNITY_DETECTION=10000`、`BETWEENNESS_MAX_NODES=10000`、`DEFAULT_MAX_ROWS_PER_METRIC_FAMILY=10000`）+ `algorithmUsed="LEIDEN"` + `PAGE_RANK_ITERATIONS=20` + `LeidenConfig.timeoutMs=60000` + `nop.graph.leiden-timeout` + row5/row6 **必须保留**；推进 = **scoped/dirty + debounce**（已有 `nop.code.rebuild.debounce-millis@cfg|30000` + materializer cooldown 30000ms + N2.4 trigger debounce，注意同值非同源）但**不得**变成有条件重算/半发布/破坏 row5-6；已否决 `re-check` + `deleteByIndex`-then-materialize 之间 insert + publish-check 弱化。（§4.5，A6）
12. **ORM：additive 复合索引 + scalar 投影；不手改生成物；plan-first。** `nop_code_call` 等按 `(index_id, caller_id)`/`(index_id, callee_id)` 复合；`nop_code_symbol` 前缀/全文走 `nop-search` 或独立 token，**LIKE '%x%' fallback 不当主路径**；保留 unique key + nullable column 应用层 dedup + sha id；**`nop-code.orm.xml` 是源，生成 `_gen`/`_*.xml` 不手改，重新生成；ORM 变更 plan-first。** 标量投影 `selectFieldsByQuery`。（§4.6）
13. **配置：C5，不发明第二形态。** caps/pool sizes 调整遵循 **C5**：**常量单源 + 实例字段 + 包内 setter + 缺省=编译期常量（生产零 diff）+ 截断 WARN + 可观测 flag；cap 是编译期常量非配置键**；**不**用 `@InjectValue` 把 cap 变成配置键；唯一已裁定 `@InjectValue` 是 `nop.code.rebuild.debounce-millis@cfg|30000`；`NopCodeConfigs` 当前为空；`GraphMetricMaterializer`/`CodeCacheManager`/`CodeIndexService` 的 setter 为包内 unannotated（非 IoC bean）。（§4.7）
14. **内存。** 单文件分析不污染全局；结果分块；`sourceCode` residence 在最后一次读后释放；已 `dormant` 增量链指纹语义不破坏；**no whole-graph snapshots**；已 adjudicated residual（`Residual`）登记在 `docs-for-ai/03-modules/nop-code.md`，不静默降级。**内存安全与 invariant-loop OOM 族交叉，不重复立项。**
15. **拒绝 native reimplementation。** **不**把 resolution/synthesis 重写为 native（codegraph 自己也判 ~1.4× not worth correctness moat；`nop-treesitter` 已纯 Java + blob；**自完备设计** `ai-dev/design/self-contained-design.md`；不引入新外部大型 native/引擎）。`nop-treesitter` main 纯 Java；`io.github.bonede` JNI **仅 test-scope 迁移验证**；`nop-code-lang-typescript` 不再引入 JNI。**no new external native runtime dependency**。
16. **不引入 MCP；不新建图库；不破坏冻结契约；不丢 caps；不删 `getAll`/`getForwardMap` copy。**（对齐既定裁定 + SSOT。）

## 二、背景与动机

nop-code 是 Nop 的**集群式代码索引服务**，但若干热路径仍是单线程 + per-row + 重建 + 无测量。codegraph（同类工具）在 1.5.0 做了 native Rust kernel + 并行 + SQLite bulk + adaptive + near-instant sync，1.6.x 以不回归续优化。nop-code **不应照搬 native**，但应吸收其**可移植机制**：**并行 + 确定性 + memoization + de-quadratic + SQLite-bulk 等价物 + bounded + 测量门禁**。本设计把“哪些能优化、哪些不能、边界在哪”钉死，避免性能改动吞掉已 hard-won 的正确性契约。

## 三、不可违反的约束（性能不得破坏）

- **A1 no MCP**；**A2 reuse `io.nop.graph.api.IGraph`，不发明 `ICallGraph`/`ISymbolTable`**。
- **SymbolTable 并发契约**：CHM、`truncated` volatile、`add` last-wins + **`putIfAbsent` 去重**、null 守卫、`getAll` synchronized 防御快照 **frozen**、点读无需外部同步；`addToSymbolTableCache` `putIfAbsent`。
- **CallGraph**：synchronized add/read；getCallees/getCallers 返回 copy；`getForwardMap` 深拷贝 unmodifiable **frozen**。
- **CodeCacheManager**：DB source of truth；只读投影；失效**只**经 index write 在 `CodeIndexAfterCommit` commit point；`getAll`/`addToSymbolTableCache`；LRU+TTL memory guard 非新鲜度；caps + truncated。
- **`withIndexLock`** per-index ReentrantLock；锁内 precheck→分析/快照→delete→persist→invalidate 顺序；`CodeIndexAfterCommit` 首行注册 + no-txn `ERR_TXN_NOT_IN_TRANSACTION` + callback 不触 session；W-12/W-08。
- **GraphMetricMaterializer**：unconditional recompute；single `materialize` choke；per-index tryLock；cooldown 30000 + rethrow + success clears; `deleteByIndex` before persist; `session.clear()`; replaceRows one txn; atomic publish; `deleteByIndex` 12-entity list; row5/row6; `MAX_*`; `deleteByIndex` `NopCodeShardLedger`。
- **增量**：failed-file keep records+fingerprint + retry; analyze-all-before-delete; snapshot/restore dependent calls; scoped re-analysis; `triggerIncrementalIndex` `deleteByIndex`; N3.1/N3.1-s; `no-op keeps cache`.
- **搜索**：DB 派生 best-effort projection；`removeStaleSymbolDocsForFile`；afterCommit；WARN-only；`nop-code-` + indexId topic；`setAutoGenerateEmbedding(true)` **no-op without `ITextEmbedding`**（不报错；embed null/empty→no vector；exception→WARN；`KnnFloatVectorField`；query-side hash mock vs index-side；**`AutoGenerateEmbedding` 行为以 `ITextEmbedding` 为准；性能上 no-op when absent + batch**）；`ISearchEngine.addDoc→addDocs` batch + `removeDocs` list（nop-code `addDoc` per symbol→`addDocs` batch opportunity；not breaking W-08）；**HYBRID RRF `k=60 1/(k+i+1)`; TEXT/VECTOR/HYBRID; needs embeddings**；engine-first + `catch→searchCombined` DB `contains→like %v%`.
- **C5 上限惯例**；**禁止静默跳过**；**No Silent No-Op**；**Anti-Hollow**；**no generated `_gen`/`_*.xml`/`_*.java` hand-edit**；**ORM plan-first**；**Protected Areas（AGENTS.md）**：ORM `nop-code.orm.xml` plan-first；跨模块公共 API `nop-code-api` plan-first + migration；生成管线 `_gen`/`_*.xml`/`_*.java`/`_*.xmeta`/`nop-code-codegen` 模板 plan-first；`nop-*-api`/`nop-api-core` plan-first；（`nop-code-core` 非 AGENTS 显式 protected，但改动须满足既有并发契约 + 测试 + owner doc）。
- **自完备设计** `ai-dev/design/self-contained-design.md`。
- **已完成 roadmap 不回写**（rule 20）；**SSOT 一事实一出处；design 不引用 analysis；状态只在 Work Item Status**。

## 四、核心设计

### 4.1 并行单文件分析 + 确定性 ordered merge

- 现状：`ProjectAnalyzer` 串行 `depthIterator` + `analyze`；`executor` reserved unused；`CodeIndexService` `new ProjectAnalyzer(registry)`；per-file 失败隔离 + 输入包络（`DEFAULT_MAX_FILE_SIZE_BYTES=1MB`、`DEFAULT_MAX_FILE_COUNT=50000`、truncated WARN）；`BatchQueue` 仅 pacing；结果全量累积。
- **目标**：有界 pool 并行 `analyze`；**保留每文件独立**；`getAnalyzer` **每任务新实例** + per-instance 配置重放（不假设 `ILanguageAdapter` 返回新实例）；**registry read-only after setup**（HashMap 读安全；extension-collision 顺序确定）；**ordered merge**：结果带原始序号，merge 时按**当前遍历顺序**调用 `SymbolTable.add`（last-wins）；或显式改 `putIfAbsent` 并字节级证明；**symbol registration 与 `resolveCalls` 之间的 happens-before 由 ordered merge + 阶段屏障保证**；**byte-identical regression**。**当前文档“零索引并行化 / 零 analyzer 缓存 / 零跨文件复用”（`docs-for-ai/03-modules/nop-code.md`；`CODEINDEX-CC-002`；已完成 plan 不改）描述的是现状；本设计**显式提出 retire 其中的“零索引并行化”**并据此更新 owner doc + anchor + invariant gate（**不**改“零 analyzer 缓存 + 零跨文件复用”）；在 retire 落地前，该 guard 仍有效。
- **逐语言线程安全门禁**：JavaFileAnalyzer per-instance mutable + setter + `CombinedTypeSolver`/`JavaSymbolSolver`；tree-sitter `TSParser` per-call + `TreeSitterLanguage`/`Language` static shared；验证后再开；不并行化无法证明纯净的语言。
- **Python/Java/tree-sitter 的 `analyze` 不读取已写入 nop-code 的 DB；不依赖跨文件共享 analyzer 状态。** 

### 4.2 并行调用解析 + 更省的 Java 符号解析

- `resolveCalls` after `SymbolTable` complete + `batchQueue.flush()`；read-only on CHM；per-file edges；**ordered apply**; `CallReferenceResolver` 语义不变；**only resolved calleeId persisted**（`saveFileResultInSession` skip null）；`HEURISTIC` synthesis after；`synthesizeAndPersistHeuristicEdges` 不并行化安全性未证明前保持串行。
- Java：`expr.resolve()` → catch-all fallback 是异常驱动；仅 `ReflectionTypeSolver`；不要求跨文件 JavaParser；**优先 nop-code 自有 QN 构造 + `CallReferenceResolver` + `resolveImplicitSameClassCalls`**；可降级 `enableSymbolResolution=false`；**不**改为 native。保持 `JAVA_21`、`MethodCallFilter`、`SpringFrameworkRouteConvention`（Spring `[legacy]` 外置已由 N5.2/N5.3 处理，本设计不重做）。

### 4.3 持久化减少每行往返 + 保留批处理/重试安全

- `indexDirectory` analyze-then-single-txn 现状；**不**因为 analyze 并行就拆事务语义，除非单独裁定（shard atomic publish 等不破坏）；单事务内 `BatchQueue` flush+evict；`persistInSession` 顺序；`deleteFileRecords` per-file + `deleteFileRecords` batch paging；`saveReplacingExisting` 安全条件；`fitColumn`；`UUID`→stable（§1.8）后**才**考虑去重复 INSERT/UPDATE 选择；**nop-orm batch** 仅在不破坏 upsert + flush + evict + no-silent + retry 时；search docs materialized POJO + afterCommit；`setAutoGenerateEmbedding` no-op + batch；`MergedTableContext` per batch。
- `triggerIncrementalIndex` `BATCH_SIZE=1000` + `MergedTableContext` per batch；`BatchQueue`；`restoreDependentCalls` 顺序；`failedFiles` 语义。

### 4.4 缓存 + DB 图后端

- per-index lock; ordered rebuild; `rebuildSymbolTable`/`rebuildCallGraph` paging 5000 + caps 不破坏；**not** remove copies; **not** change invalidation; `addToSymbolTableCache` `putIfAbsent`; `flowDetector.invalidateCache`.
- `SymbolTable.findAllByQualifiedNamePrefix` 前缀索引；但 `getAll` 仍 snapshot。
- `CodeRelationGraphLoader` cache + invalidate-at-commit；`DbCodeRelationGraph` **wiring**；**not** new graph DB; portable CTE; bounded; `CodeRelationGraphLoader` in-memory 等价保留；`DEFAULT_MAX_TOTAL_EDGES=50000` + `truncated` + WARN；`CodeCacheManager` in-memory 保留。
- **与 N1.3/N1.4 live caveat 协调；M 中 not claim N1.3 fully removed rebuild。** `docs-for-ai` line 76 与实现协调为 docs bug reconcile（不改 completed historical roadmap）。

### 4.5 图指标物化

见 §1.11。**现状 + 目标**：single-flight + cooldown + 守卫 + atomic publish + invalidate-all + unconditional recompute **保留**；新增 scoped/dirty + debounce **不得**弱化；不破坏 `nop-code` 读路径降级链 `assemble→null→内存兜底` + `GraphMetricStore` caps + `warnIfCapped` + `hasMaterialized/setLimit(1)` + `LeidenDetector` daemon timeout semantics。**nop-graph 现状**：`BetweennessCentrality` `nop.graph.betweenness-timeout-ms`/`ERR_GRAPH_COMPUTE_TIMEOUT`.bizFatal + timeout **not cancel** + `InterruptedException→restore+task.cancel(false)+ERR_GRAPH_COMPUTE_INTERRUPTED` + `timeoutMs<=0` disable vs `Leiden timeoutMs<=0` sync + `GRAPH-CC-001`；`Leiden` **`new Random()` unseeded + `randomness=0.01`;`algorithmUsed="LEIDEN"`;`modularity`=CPM not real modularity;`LabelPropagation` fallback;`maxIterations=10`;`resolution=0.1` nop-code;`timeoutMs=60000` nop-code;`nop.graph.leiden-timeout` log key not config;`LEIDEN-CC-001`;not re-opening**；`PAGE_RANK` **`CONVERGENCE_THRESHOLD=1e-6` UNUSED; no early stop; no PAGE_RANK cap; outDegree precomputed; weight**；`MAX_NODES_FOR_COMMUNITY_DETECTION=10000` + `BETWEENNESS_MAX_NODES=10000`。**nop-graph-core not modified by this track（§roadmap §9 routing）**。

### 4.6 ORM additive + scalar

见 §1.12。**只 additive index/复合/covering；不改 unique key 语义；nullable column + sha app dedup；`nop-code.orm.xml` source；regenerate；plan-first；owner doc `docs-for-ai/03-modules/nop-code.md` + `nop-code-feature-completion-roadmap` N1.2/N3.2/N6.2 plan-first precedent。** `selectFieldsByQuery`; `BatchQueue(500)`; `DELETE_BATCH_SIZE`; `MAX_QUERY_RESULTS`。

### 4.7 配置 C5

见 §1.13。

### 4.8 语义边 / heuristic / nop-code-flow / nop-graph 协调（保留 caps + 契约）

**语义边**：3 个确定性 `ISemanticEdgeExtractor`(`NameSimilarity`/`DocKeyword`/`AnnotationPattern`); `ProjectAnalyzer` only `!requiresLlm()`. 性能改进**不改 caps**：`MAX_EDGES=50000`(name-sim/doc-keyword WARN + `lastRunTruncated`; **`AnnotationPattern` silent→WARN+flag**; not silent)、`MAX_SYMBOLS=5000`,`MAX_SYMBOLS_PER_ANNOTATION=100`,`SIMILARITY_THRESHOLD=0.7`,`OVERLAP_THRESHOLD=0.5`,`MIN_KEYWORDS=2`,`SKIP_ANNOTATIONS`. 去 quadratic：memoize `normalizeName`/keywords、hoist、`InterfaceImplSynthesizer` `findAllByQualifiedNamePrefix`(P5.2)、`SpringEventSynthesizer` re-scan;`getForwardMap` copy 不破坏. **O(n²)/O(m²)/O(E·I·S)/O(c²).** 语义边 **`nop_code_semantic_edge` vs `nop_code_call` 分表; no cross-family dedup not silently; `CodeRelationGraphLoader` 50000 + `truncated`; `relationType` enum name vs dict numeric drift reconcile; `provenance`; `directed`; not rewriting `semantic-edge-design` adjudications.** **incremental NOT recalc + deletes + `persistSingleFileInSession` no semantic + `CodeFileAnalysisResult.semanticEdges` not set per-file; 增量语义 policy 显式 Decision，not silently.** **`LlmSemanticEdgeExtractor` `requiresLlm=true` NOT wired; no bean; `ProjectAnalyzer` skip `requiresLlm`; no LLM switch; no persist; `nop-ai-api` present `nop-ai-core` `IChatService` bean not classpath; **N7.1 deferred G1-b; not perf; not silently re-opening**; `directed=true`(!=false)+`LlmEdgeCache` unbounded+no timeout+`tryConsume` before cache 不变.** heuristic `InterfaceImplSynthesizer`+`SpringEventSynthesizer` output `nop_code_call` provenance `HEURISTIC` not semantic; `existingEdgeKeys`; `UNBOUNDED`...; not re-opening.

**nop-code-flow**(nop-code 内):not parallel + non-atomic; cached `CallGraph`;`getCallees` copy + 2× + `totalCalls`;**not changing `maxDepth=15`/`EntryPointScorer`; `SymbolTable` contract; `invalidateCache` semantics not silently; `nop_code_flow` separate; `GitProcessRunner`.** `namePatterns` **not consumed**; `CAP_FLOW_PARTICIPATION=0.25` unreachable; `testCoverageGap` not real; `CAP_*`/`HIGH/MEDIUM` 已 adjudicated;**no `CAP_TOTAL`.** N5.2/N5.3 SPI/DSL + hardcoded Spring default **not silently removed.** `CallGraph.truncated` not volatile + `unmodifiableList` shallow + `ExecutionFlow.pathNodeIds` mutable + `depthScore NaN` + `evictOverflow` not LRU... not silently. 

**nop-graph**(独立顶层模块; **not modified by this track**; roadmap §9 routing; `IGraph` reuse; `GRAPH-CC-001`/`LEIDEN-CC-001`/`CODEGRAPH-CC-001`/`CODEINDEX-RT-003`): `TarjanSCC` escapes `nodes`; `Leiden` nondeterministic + `LEIDEN` + `modularity`=CPM; `PageRank` `CONVERGENCE_THRESHOLD` unused; `Betweenness` timeout-not-cancel; `Bfs` `maxDepth` nuance + `visited` filtered; `DirectedGraphAdapter` drops weight + no callers; `InMemoryGraph` sync-copy + no multi-edge dedup; **not silently dropped; not owned here; not breaking contracts.**

## 五、拒绝了什么

- **Reject native reimplementation of resolution/synthesis**（codegraph 自己 Non-goal + ~1.4× + correctness moat + self-contained）。
- **Reject new external native runtime / new graph DB / Neo4j / AGE / PG-ltree production switch now**（N6.1 adjudicated portable CTE; N6.2 separate; A2/A3）。
- **Reject `@InjectValue` caps / inventing second cap form / making caps config keys**（C5）。
- **Reject removing `saveReplacingExisting session.get`, `getAll` snapshot, `getForwardMap` copy, `CallGraph` synchronized, `SymbolTable` contract, afterCommit, atomic publish, single-flight, unconditional recompute, invalidate-all, `session.clear()`, `withIndexLock`, `C5`, `precheck`, failed-file semantics, `sourceCode` release order, `frozen`**。
- **Reject ordered-output loss / nondeterministic merge / random ids retained when parallelizing**。
- **Reject MCP**。
- **Reject hand-editing generated `_gen`/`_*.xml`/`_*.java`/`_*.xmeta`; ORM plan-first**。
- **Reject re-opening completed `nop-code-feature-completion-roadmap` / rewriting completed plan 2532 checklist; reject scope creep into `nop-code-invariant-loop-roadmap` (orthogonal; invariant T1-T3 re-trigger)**。
- **Reject `consider/maybe/if time permits` instead of WI classification + `Why Not Blocking Closure`**。
- **Reject claiming `NopCodeConfigs` populated / `nop-treesitter` no native anywhere / `nop-code` already has JMH / `DbCodeRelationGraph` already hot-path / `nop.code.*` caps configurable**。
- **Reject performance claims without measurement + byte-identical + existing tests + invariant gates**。

## 六、与已有设计的关系

- 规范：`docs-for-ai/03-modules/nop-code.md`（能力/契约 owner；**本设计不复制其完整表**；与 line 76 / line 185 / line 206 / line 198-208 的协调在 roadmap 执行时同步，reconcile-on-touch）、`docs-for-ai/03-modules/nop-treesitter.md`、`docs-for-ai/01-repo-map/module-groups.md`、`docs-for-ai/00-start-here/truth-and-precedence.md`、`AGENTS.md`。
- 既有 nop-code 设计：`00-vision.md`、`01-architecture-baseline.md`、`query-api-design.md`、`graph-analysis-design.md`、`graph-discovery-and-export-design.md`、`flow-analysis-design.md`、`semantic-edge-design.md`、`search-integration-design.md`、`graph-db-backend-decision.md`、`cluster-index-consistency.md`、`ai-e2e-acceptance-design.md`、`nop-code/design/ai-code-index-graphql-design.md`。**本设计只增“性能”轴，不改它们的架构决策；冲突时以其 owner + SSOT 协调。**
- 已完成 roadmap（不回写）：`ai-dev/backlog/nop-code-feature-completion-roadmap.md`（N1.x/N3.x/N6.x/N8.x/N9.x；**N1.3 live caveat**；N8.1 JMH 边界；N9.1 规模/性能记录 + corrected no-timing；N6.1=portable CTE；N6.2=DbCodeRelationGraph not production-wired）、`ai-dev/backlog/nop-code-invariant-loop-roadmap.md`（OOM/去同步/删除/幂等；T1-T3；hard gates；C5）。
- **本 roadmap**：`ai-dev/backlog/nop-code-performance-optimization-roadmap.md`（进度/WI；本档不含状态）。
- 自完备：`ai-dev/design/self-contained-design.md`。
- 并发合同细节见 `docs-for-ai/04-reference/source-anchors.md`（`CODEINDEX-CC-001/002`,`CODEINDEX-RT-001/2/3`,`CODEGRAPH-CC-001`,`LEIDEN-CC-001`,`GRAPH-CC-001`,`CODEINDEX-*`），**按指针链接不复制**。
