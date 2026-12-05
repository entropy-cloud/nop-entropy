# nop-code 性能优化 Roadmap（Performance Optimization）

> 最后更新：2026-12-05
> 状态：**draft**（拟制中；尚未进入执行；每个 WI 起草 plan → 独立草案审查 → 执行 → 独立 closure audit → 标 `done`，per `ai-dev/plans/00-plan-authoring-and-execution-guide.md`）
> 来源：`ai-dev/analysis/2026-12/2026-12-05-codegraph-1.6.7-performance-research.md`（codegraph v0.9.9→v1.6.7 性能机制调研）× `nop-code` live 源码核验 × 既有裁定（见 §与已有 roadmap 的关系 / §不做）
> 设计权威：`ai-dev/design/nop-code/performance-optimization-design.md`；nop-code 能力/契约 owner：`docs-for-ai/03-modules/nop-code.md`
> 位置：按仓库 roadmap 惯例 `ai-dev/backlog/`。
> **使命**：在**不破坏任何既有正确性/并发/不变式契约**前提下，提升 nop-code 的**索引构建吞吐、查询延迟、内存占用、增量代价**；本 roadmap 是性能优化的唯一工作队列；**任何改动必须先有测量基线 + 字节级一致 + 既有测试 + invariant gate，否则不宣称提速**。性能 WI 与功能补全/质量闭环正交。

## 1. 目的

把 `nop-code` 的性能从“单线程 + per-row + 重建 + 无测量”推进到“**可测量 + 并行(确定性) + 减少往返 + 稳定 id + bounded + 复用已物化**”，同时**严守** `nop-code` 已 hard-won 的契约。不做功能扩展、不做正确性重写、不引入 native / 新图库 / MCP。

**前提（不可协商）**：保留 `SymbolTable`/`CallGraph` 冻结契约、`CodeCacheManager` 失效点、`withIndexLock`、`CodeIndexAfterCommit`、图物化单飞/退避/守卫/原子发布/row5-6、增量失败文件、搜索 afterCommit、C5、no-silent、anti-hollow、`nop-code.orm.xml` source + 生成管线 + **ORM/跨模块 API plan-first**。（详见 design §三。）

## 范围外（明确不做）

| 范围外 | 理由 |
|--------|------|
| **native reimplementation（native Rust kernel 等价物）** | codegraph 自己判 resolution/synthesis ~1.4× not worth correctness moat；`nop-treesitter` 已纯 Java + blob；**自完备设计**；不引入新外部 native runtime；不改 `nop-treesitter` |
| **新图库 / Neo4j / AGE / PG-ltree production switch** | N6.1 adjudicated portable SQL CTE；N6.2 `DbCodeRelationGraph`；A2 reuse `IGraph`；新裁定须显式记录 |
| **新增 `ICallGraph`/`ISymbolTable`** | A2 |
| **MCP** | A1 no MCP |
| **功能补全 / 正确性修复** | `nop-code-feature-completion-roadmap.md` |
| **OOM/去同步/删除契约/幂等不变式门禁** | `nop-code-invariant-loop-roadmap.md`（orthogonal；本 roadmap 不重复；invariant T1-T3 re-trigger） |
| **破坏冻结契约 / 删 caps / silent / 移除 `saveReplacingExisting` `session.get` / 删 `getAll`/`getForwardMap` copy / 弱化单飞+原子发布+`session.clear()`+unconditional recompute+invalidate-all+`withIndexLock`+`CodeIndexAfterCommit`+failed-file+`sourceCode` 释放顺序** | hard constraints |
| **`@InjectValue` caps / 发明第二 cap 形态 / cap 配置化** | C5；唯一 `nop.code.rebuild.debounce-millis@cfg|30000` |
| **手改生成物 `_gen`/`_*.xml`/`_*.java`/`_*.xmeta`** | hard stop；改 source + regenerate；ORM/codegen plan-first |
| **回写 completed 历史 roadmap / plan 2532** | rule 20 |
| **`consider`/`maybe`/`if time permits`** | every WI classified + `Why Not Blocking Closure` |
| **无测量却宣称提速** | M0 first |

## 2. Work Item Status

> **唯一动态状态区。** Milestone 仅分组（无状态）。AI 取第一个 `todo`（**WI deps 是唯一正确性屏障**；M0→…→MG 默认调度序；无 deps 允许并行，但任何 perf WI 仍以 M0 baseline + byte-identical + 现有测试为前置门），起草 plan → 独立草案审查 → 执行 → 独立 closure audit → `done`。WI 编号全文件递增，不复用。所有 WI 默认 `todo`。
> **Protected-area 标记**：`[ORM plan-first]` / `[API plan-first]` / `[codegen plan-first]` / `[ask-first]` / `[C5]`。

**汇总**：done 0 · todo 见下

### M0 — 基线与测量（所有 perf WI 的硬前置）

| Work Item | Status | Depends |
|-----------|--------|---------|
| P0.1 性能基线 harness<br>（在 **nop-entropy 自身**为索引对象（M9 已提供规模数；本项补**耗时/内存/吞吐**）+ 受控中小仓；记录 full-index wall/分阶段(parse/resolve/persist/materialize)、incremental sync 成本、query latency、峰值内存、输出规模；**新增 JMH**（nop-code 现无 JMH；nop-treesitter 有但不覆盖 nop-code；N8.1 已 done 但只测 MRR/F1 正确性、**JMH 不在 N8.1 落地面**；不重开 N8.1）+ e2e 计时；产出基线报告<br>（Deliverable: harness + 基线报告；deps: 无；Item Type: Proof） | todo | — |
| P0.2 byte-identical / 回归门禁基线<br>（捕获当前输出（节点/边/符号/usage/metric/search）作为基线；定义“byte-identical **post-change**”比对；接 `./mvnw test -pl nop-code -am` + `nop-code-invariant-loop` hard gates + `TestConcurrentIndexing`/`TestProjectAnalyzerConcurrency`/`TestSymbolTableConcurrency`/`TestDbCodeRelationGraphEquivalence`/`TestNopCodeIndexIdempotencyInvariant` + doc-link checker；**任何 perf WI 不得降级 in-scope live defect / hard gate**（rule 13/16）<br>（Deliverable: 回归脚手架 + 基线；deps: P0.1；Item Type: Proof） | todo | P0.1 |
| P0.3 live-drift 协调（docs-for-ai reconcile-on-touch）<br>（核验并最小修正 `docs-for-ai/03-modules/nop-code.md` line 76“当前 CodeCacheManager + 全量 rebuild”与 **N1.3 live caveat**、`ai-dev/design/nop-code/README.md` line 128、`source-anchors`；**不**回写 completed `nop-code-feature-completion-roadmap` N1.3；SSOT reconcile-on-touch；**No owner-doc update required** if none<br>（Deliverable: docs 修订 + link check;deps: P0.1;Item Type: Fix） | todo | P0.1 |

### M1 — 确定性前置（并行/增量/幂等的基础）

| Work Item | Status | Depends |
|-----------|--------|---------|
| P1.1 (Decision) 顺序 + 去重语义裁定<br>（核验当前遍历顺序 + `SymbolTable.add` last-wins + `BatchQueue` pacing + `putIfAbsent` contract；裁定 **ordered merge 复现现状** 还是 **切 `putIfAbsent`**；registry read-only-after-setup + extension-collision 顺序；symbol registration happens-before `resolveCalls`；明确 **byte-identical 以 post-M1 为基线**<br>（Deliverable: 裁定 + 测试计划；deps: P0.2；Item Type: Decision） | todo | P0.2 |
| P1.2 (Decision→Fix) **稳定 id + 稳定排序**<br>（`UUID.randomUUID`→**content-derived 36-char stable id**（`DigestHelper.sha256Hex`，`codeId precision=36`）；明确哪些 id 变（symbol/call/inheritance/annotation/semantic + `InterfaceImplSynthesizer`/`SpringEventSynthesizer`/`AnnotationPatternExtractor`/`DocKeywordExtractor`/`NameSimilarityExtractor`/`LlmSemanticEdgeExtractor`…）、重算下游（callerId/calleeId/usage/dependency/flow/membership）、与 `putIfAbsent`/`add`/C5/`TestNopCodeIndexIdempotencyInvariant`/invariant T1/T2、`generateFileId`/usage sha/route sha 保留、**对抗 overload/重名 uniqueness**、**`KNOWN_NON_IDEMPOTENT` 不恢复**；**先 Decision 后 Fix**；与 **P1.1 同门**；对照 codegraph stable ids<br>（Deliverable: 裁定 + 实现 + 幂等/字节级测试；deps: P1.1；Item Type: Decision + Fix；**plan-first**;not API break） | todo | P1.1 |
| P1.3 retire **零索引并行化** guard（仅此项）<br>（显式 retire `docs-for-ai/03-modules/nop-code.md` “零索引并行化” + `CODEINDEX-CC-002` 对应 + invariant gate 对应词；**保留**“零 analyzer 缓存 + 零跨文件复用”；**not** rewriting completed plan 2532；reconcile-on-touch；在 retire 落地前 guard 仍有效<br>（Deliverable: docs-for-ai + source-anchors + invariant 词更新；deps: P1.1,P2.1-readiness;Item Type: Decision + Fix;link checker) | todo | P1.1 |

### M2 — 并行单文件分析（激活已预留 `executor`）

| Work Item | Status | Depends |
|-----------|--------|---------|
| P2.1 **并行 per-file analyze**<br>（`ProjectAnalyzer.executor` 真正使用；有界 pool；`getAnalyzer` **每任务新实例** + per-instance 配置重放；**not assume `ILanguageAdapter` returns new**；**ordered merge**；保留输入包络 `DEFAULT_MAX_FILE_SIZE_BYTES`/`DEFAULT_MAX_FILE_COUNT` + 单文件失败隔离 + `truncated` + WARN；no-op when 1 thread；**byte-identical**；`CodeIndexService` 接线；`TestProjectAnalyzerConcurrency`；`CODEINDEX-CC-002` 两层不破坏<br>（Deliverable: 代码 + 并发测试 + e2e byte-identical + owner-doc sync `nop-code.md` line185 + anchor;deps: P1.1,P1.2,P1.3,P0.2;Item Type: Fix;**plan-first**(contract retire); no `nop-code-api` change) | todo | P1.1, P1.2, P1.3, P0.2 |
| P2.2 **逐语言线程安全门禁 + 顺序证明**<br>（Java: `JavaFileAnalyzer` per-instance mutable + setter + `CombinedTypeSolver`/`JavaSymbolSolver` + 每次 `new JavaParser` + same-file map; tree-sitter: `TSParser` per-call + `TreeSitterLanguage`/`Language` static shared + `TSTree`; Python/Go/Rust/C#; 验证 `analyze` 纯净 + 无共享可变；**不安全语言保持串行**;**Anti-Hollow/Wiring**: 并行真被调用 + 计数/屏障证明<br>（Deliverable: 逐语言门禁 + byte-identical proof;deps: P2.1;Item Type: Proof + Fix) | todo | P2.1 |

### M3 — 并行调用解析 + 更省的 Java 符号解析

| Work Item | Status | Depends |
|-----------|--------|---------|
| P3.1 **并行 `resolveCalls`**<br>（已建成 CHM `SymbolTable` read-only；per-file edges；**ordered apply**；`CallReferenceResolver` 不变（精确 QN→剥参→`INFERRED`；**only resolved calleeId persisted**）；`resolveImplicitSameClassCalls`；heuristic synthesis 串行除非另证；byte-identical;`Test...`;**not native**<br>（Deliverable: 代码 + 测试 + e2e;deps: P1.1,P2.1,P0.2;Item Type: Fix) | todo | P1.1, P2.1, P0.2 |
| P3.2 **更省 Java 符号解析**<br>（`expr.resolve()` catch-all → 更省路径；**不要求跨文件 JavaParser**；优先 nop-code QN + `CallReferenceResolver` + 同文件兜底；`enableSymbolResolution`；保持 `JAVA_21`/`MethodCallFilter`/Spring convention（Spring 外置已由 N5.2/3，不重做）；**measure**;不改 native;**not removing own resolution**<br>（Deliverable: 代码 + 测试 + 计时对比;deps: P0.1,P3.1;Item Type: Fix + Proof) | todo | P0.1, P3.1 |

### M4 — 持久化减少每行往返 + 保留批处理/重试安全

| Work Item | Status | Depends |
|-----------|--------|---------|
| P4.1 **`saveReplacingExisting` 安全短路 + flush-safe 批**<br>（**不得**仅因 delete 就移除 `session.get`；新增“DB 缺席 **且** session 无暂存 insert”+ 重复 id + flush 时机；query-first upsert 对增量保留；`persistInSession` 顺序 + `session.clear()` + `sourceCode` 释放顺序 + `withIndexLock` + `precheckIndexInputScale` 不变；`BatchQueue(500)`/`EDGE_SAVE_BATCH`/`BATCH_SIZE=1000`/`MergedTableContext`;`Test...`;**no silent**;**not breaking retry**<br>（Deliverable: 代码 + 测试;deps: P1.2,P0.2;Item Type: Fix) | todo | P1.2, P0.2 |
| P4.2 **nop-orm batch / scalar**<br>（`session.save`→batch；`selectFieldsByQuery`;`DELETE_BATCH_SIZE`;**not breaking upsert+flush+evict+no-silent+retry+C5**;measure;**not silent**;**hand-off to nop-orm owner if needed**<br>（Deliverable: 评估 + 代码 + 测试;deps: P4.1;Item Type: Decision + Fix;**plan-first if ORM/API**) | todo | P4.1 |
| P4.3 **搜索写入优化**<br>（`setAutoGenerateEmbedding` no-op when no `ITextEmbedding` + batch addDoc;`removeStaleSymbolDocsForFile`;afterCommit WARN-only best-effort **不得改语义**;**not breaking W-08**;`AutoGenerateEmbedding` 行为确认<br>（Deliverable: 代码 + 测试;deps: P0.1;Item Type: Fix + Proof;not silent) | todo | P0.1 |

### M5 — 缓存 + DB 图后端（additive；不破坏冻结契约）

| Work Item | Status | Depends |
|-----------|--------|---------|
| P5.1 **CodeCacheManager per-index locks + 有序重建**<br>（全局 `ReentrantLock`→per-index；ordered rebuild;**not remove `getAll` snapshot/`getForwardMap` copy/CallGraph sync/SymbolTable contract**;失效点不变;`addToSymbolTableCache putIfAbsent`;`flowDetector.invalidateCache`;paging 5000 + caps + truncated 不变;**not breaking**;**[C5]**<br>（Deliverable: 代码 + 并发测试;deps: P0.2;Item Type: Fix) | todo | P0.2 |
| P5.2 **`findAllByQualifiedNamePrefix` 前缀索引**<br>（全扫→有序/前缀结构；**`getAll` 仍 snapshot**;not contract break;**[C5]**;`CODEINDEX-RT-003`<br>（Deliverable: 代码 + 测试;deps: P5.1;Item Type: Fix) | todo | P5.1 |
| P5.3 **`CodeRelationGraph` 缓存 + 失效**<br>（per-query 全量→缓存 + commit-point invalidate;**not silent truncated**;`DEFAULT_MAX_TOTAL_EDGES=50000` + `truncated` + WARN 保留;`CODEINDEX-CC-001`;not breaking;**not new graph DB**<br>（Deliverable: 代码 + 测试;deps: P0.2;Item Type: Fix) | todo | P0.2 |
| P5.4 **`DbCodeRelationGraph` hot-path wiring + additive 复合索引评估**<br>（在 **N6.1=portable CTE + N6.2** 内；`getOutEdges/getInEdges` + `traverseBounded`;in-memory 等价保留;**not new graph DB**;`TestDbCodeRelationGraphEquivalence`;**ORM plan-first** for indexes → 交给 **P8.1**;not claiming already wired<br>（Deliverable: 接线 + 等价测试;deps: P0.2,P8.1-if-index;Item Type: Fix;**[ORM plan-first]**) | todo | P0.2 |

### M6 — 图指标物化（保留无条件重算/单飞/原子发布；缩小触发+合并）

| Work Item | Status | Depends |
|-----------|--------|---------|
| P6.1 **scoped/dirty invalidation + debounce（不弱化 row5/row6）**<br>（现状 invalidate-all `deleteByIndex` + read self-heal + unconditional recompute + single-flight + cooldown + atomic publish;新增 scoped/dirty + debounce **不得**变有条件重算/半发布/破坏 `nop-code.md` 图分析并发 + `CODEGRAPH-CC-001` + `nop-code-invariant-loop`;**已有** `nop.code.rebuild.debounce-millis@cfg|30000` + materializer cooldown 30000 + N2.4（同值非同源）;**已否决** re-check + `deleteByIndex`-then-insert + publish-check;`session.clear()` 顺序;`deleteByIndex` before persist;`session.clear`;**not `@InjectValue` cap**;**[C5]**;**not silent**<br>（Deliverable: 代码 + 并发测试 + row5/row6 验证;deps: P0.2;Item Type: Fix) | todo | P0.2 |

### M7 — 增量索引

| Work Item | Status | Depends |
|-----------|--------|---------|
| P7.1 **增量分块 + 减少全量 VFS rescan + 保留语义**<br>（`triggerIncrementalIndex` 现 `collectResourcesFromVfs` full scan + fingerprint;新增分块/增量 scan **不得**破坏 analyze-all-before-delete + failed-file keep+retry + snapshot/restore dependent + scoped re-analysis + `deleteByIndex` + `BatchQueue(1000)` + `MergedTableContext` + no-op keeps cache + `OrmFingerprintStore` + `dormant` 指纹;**not breaking N3.1/N3.1-s**;`triggerRebuildFromCommit`/N2.4 不重做<br>（Deliverable: 代码 + 测试;deps: P0.1,P4.1;Item Type: Fix) | todo | P0.1, P4.1 |

### M8 — ORM additive（plan-first；不手改生成物）

| Work Item | Status | Depends |
|-----------|--------|---------|
| P8.1 **additive 复合/covering 索引 + scalar**<br>（`nop_code_call (index_id,caller_id)`/`(index_id,callee_id)` 等;`nop_code_symbol` 前缀/全文→`nop-search` 或 token（**LIKE fallback 不当主路径**）;**保留 unique key + nullable column + sha app dedup + usage `(index_id,symbol_id,file_id,kind,line,column)`**;**不改语义**;`nop-code.orm.xml` **source** + **regenerate `_gen`/`_*.xml`**（不手改）;**PG-ltree/AGE/Neo4j 不在此**;`NopCode*`;**owner doc + test**<br>（Deliverable: model 改 + regen + test;deps: P0.1,P0.2;Item Type: Fix;**[ORM plan-first]**;**no `_gen`/`_*.xml` hand-edit**;**not breaking**) | todo | P0.1, P0.2 |

### M9 — 内存

| Work Item | Status | Depends |
|-----------|--------|---------|
| P9.1 **memory hygiene + no whole-graph snapshots + sourceCode residence + adjudicated residual reconcile**<br>（chunk;`sourceCode` release after last read;**not producer-side**;`dormant` 指纹;**not remove frozen snapshots/copies**;**no whole-graph**;`persistInSession`/`persistSingleFileInSession` residual（**CODEINDEX-CC-002** + `nop-code.md`）;**not duplicating `nop-code-invariant-loop` OOM**;`LlmEdgeCache`/`LlmEdgeBudget` 不改;**[C5]**<br>（Deliverable: 代码 + 测试 + 记忆基线;deps: P0.1,P4.1;Item Type: Fix) | todo | P0.1, P4.1 |

### M10 — 配置（C5，不发明第二形态）

| Work Item | Status | Depends |
|-----------|--------|---------|
| P10.1 **C5 tuning knobs（pool size / chunk / batch）**<br>（**C5**: 常量单源 + instance field + package setter + default=compile-time + truncated WARN + flag;**not `@InjectValue` cap**;**not second form**;**not cap→config key**;`@InjectValue` only `nop.code.rebuild.debounce-millis@cfg|30000`;`NopCodeConfigs` 当前空 + 非 IoC bean setters;`nop.code.rebuild.debounce-millis` 同值非同源;**not silent**<br>（Deliverable: 代码 + 测试;deps: P1-P9;Item Type: Fix;**[C5]**;not ORM/API) | todo | P1, P2, P3, P4, P5, P6, P7, P8, P9 |

### MG — 验证与收口

| Work Item | Status | Depends |
|-----------|--------|---------|
| PG.1 **全量验证 + 独立 closure audit + Anti-Hollow + docs + perf regression proof**<br>（`./mvnw test -pl nop-code -am`（或 nop-ib）；byte-identical vs P0.2 baseline;P0.1 perf re-measure（**只有数据可报**）；invariant hard gates + `Test…`;**Anti-Hollow**（并行/缓存/批真被调用 + 端到端从 `indexDirectory`/`triggerIncrementalIndex`/query 入口到输出连通 + no empty/no-op/silent + wiring）；`node ai-dev/tools/check-plan-checklist.mjs <plan> --strict`;`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code --severity high`;**independent fresh-session closure audit** + evidence（rule 12/26/27）;**no in-scope live defect/owner-doc drift silently deferred**;`docs-for-ai` + `ai-dev/design` + `source-anchors` sync + **No owner-doc update required** where true;daily log;`node ai-dev/tools/check-doc-links.mjs --strict`;commit;**completed historical not rewritten**<br>（Deliverable: closure + 证据;deps: P0–P10 全部;Item Type: Proof) | todo | P0.*,P1.*,P2.*,P3.*,P4.*,P5.*,P6.*,P7.*,P8.*,P9.*,P10.* |

## 3. 既有基线与不重做（不复制状态；以 owner 为准）

- **N1.x/N3.x/N5.x/N6.x/N8.1/N9.1 已完成**（`nop-code-feature-completion-roadmap.md` `## Work Item Status`）。本 roadmap **不**重开；**not claiming** N1.3 完全移除 rebuild（live caveat P0.3/P5）；**not re-opening N8.1**（P0.1 additive JMH；N8.1 只正确性 MRR/F1；JMH not in N8.1）；**not re-opening N9.1**（规模 + **corrected no-timing**；P0.1 additive perf baseline）；**not re-opening N6.1/N6.2**（portable CTE + DbCodeRelationGraph; P5.4 wiring 在裁定内）；**not rewriting** completed plan 2532 / N*.1 historical.
- **C5 / no-silent / anti-hollow / concurrency contracts** 已是 **non-degradable hard constraints**（`nop-code.md`;`nop-code-invariant-loop-roadmap.md`;plan guide rule 13）；**not downgrading**.
- 已 adjudicated **not wired / residual / rejected** 项见 `nop-code.md` + `CODEINDEX-*` + concurrency design;**not silently re-opening**.

## 4. 框架/平台复用（不重建；不复制完整表）

复用 `nop-graph` `IGraph` + `nop-graph-core`、`nop-search` `ISearchEngine` + `ITextEmbedding` + Lucene、`nop-orm` `IOrmSession` + `BatchQueue` + `ITransactionTemplate` + `IDaoProvider`、`nop-code` 生成管线 + `nop-code.orm.xml` source、`nop-treesitter` pure-Java + blob、`GitProcessRunner`、`DigestHelper`、`CodeIndexAfterCommit`、`CodeCacheManager`、`OrmFingerprintStore`、`GraphMetricStore`。详见 `docs-for-ai/01-repo-map/module-groups.md` + `nop-code-feature-completion-roadmap.md` §3 + design §六。**not inventing**。

## 5. Closure Gates（roadmap 级；每 WI 另有 plan 级 closure）

- [ ] **M0 baseline + byte-identical + invariant gates 就绪**；任何 perf WI 不在无基线下宣称提速。
- [ ] **正确性零回归**：`./mvnw test -pl nop-code -am`（或 nop-ib）+ `Test…` + invariant T1-T3 + hard gates + `TestDbCodeRelationGraphEquivalence` + `TestNopCodeIndexIdempotencyInvariant` + `TestConcurrentIndexing`…;**no in-scope live defect silently deferred**。
- [ ] **byte-identical post-change**（post-M1 基线；不对比 M1 前随机 id）。
- [ ] **并行真被使用 + ordered + 线程安全**；**no native**；**no silent**；**no hollow**。
- [ ] **保留所有 frozen/contract**（§1 + design §三）。
- [ ] **ORM plan-first + 不手改生成物 + regen**。
- [ ] **C5**；**not `@InjectValue` cap**。
- [ ] **perf regression proof**（P0.1 re-measure；**only report measured**）。
- [ ] **owner-doc reconcile-on-touch + `No owner-doc update required`**;`docs-for-ai` + `ai-dev/design` + `source-anchors` + **not rewriting completed historical**;link checker exit 0。
- [ ] **independent closure audit + Anti-Hollow + check-plan-checklist + scan-hollow exit 0**。
- [ ] **daily log** + commit + **no remaining plan-owned work / explicit successor**。

## 6. Deferred But Adjudicated（非本 roadmap；不静默）

- `DbCodeRelationGraph` **production cutover beyond P5.4 wiring** — Classification: `optimization candidate`;Why Not Blocking: in-memory equivalent retained + N6.1/N6.2 + portable CTE;Successor: P5.4 + separate adjudication.
- **native reimplementation** — `out-of-scope improvement`;Successor: none (rejected).
- **`nop-code-api` type changes / `nop-code-core` interface redesign** — `out-of-scope`;not needed for perf;Successor: separate `[API plan-first]` if ever.
- **invariant-loop OOM/去同步/删除/幂等** — owned by `nop-code-invariant-loop-roadmap.md`;not duplicated;Successor there.
- **`nop-treesitter` changes / JMH inside nop-treesitter** — `out-of-scope`;not needed.
- **`LlmSemanticEdgeExtractor` production wiring (N7.1 G1-b)** — owned elsewhere;not perf;Successor existing deferred.
- **codegraph 自测数字独立复现** — `watch-only residual`;not blocking nop-code;Open Question in research report.

## 7. 与已有 roadmap 的关系

| Roadmap | 关系 |
|---------|------|
| `nop-code-feature-completion-roadmap.md` | 功能补全;本=**性能轨道正交**;不重开;**not rewriting**;与 N8.1/N9.1 不重复;A1-A4/A6-A8 honored |
| `nop-code-invariant-loop-roadmap.md` | 质量闭环（OOM/去同步/删除/幂等;T1-T3;hard gates;C5）;**orthogonal;not duplicating**;本不降级其门禁;被其 invalidate 提示反向引用 |
| `knowledge-rag-roadmap.md` | embedding/RAG 上游;搜索/向量性能不重建;M4.3 仅 no-op+batch |
| `nop-treesitter-roadmap.md` | tree-sitter runtime;not modifying |
| `doc-system-ssot-roadmap.md` | SSOT;reconcile-on-touch;link checker |
| **`ai-dev/design/nop-code/performance-optimization-design.md`** | **本 roadmap 的设计权威** |
| `docs-for-ai/03-modules/nop-code.md` | nop-code 能力/契约 owner;**本不复制**;P0.3/P1.3/PG.1 sync |

## 8. 保护区域 & 自检

- **Protected Areas（AGENTS.md）**：**ORM `nop-code.orm.xml` plan-first**（P8.1）；**`nop-code-api` plan-first + migration**（不改）；**`nop-api-core` plan-first**；**codegen `_gen`/`_*.xml`/`_*.java`/`_*.xmeta`/`nop-code-codegen` 模板 plan-first + no hand-edit + regen**；**`nop-code-api`/cross-module public API not changed**；nop-auth n/a。`nop-code-core` not AGENTS-named-protected but **no contract break + tests + owner doc**。
- **状态**：only `## Work Item Status`;no copied status elsewhere;**no `consider/maybe/if time permits`**;every WI `Item Type` + `deps` + `Deliverable` + owner-doc disposition + daily log;**not silent**;**anti-hollow**;**independent closure audit**;**check-plan-checklist + scan-hollow + doc-link strict**;**nop-ib/mvn verification**;**no ORM without plan-first**;**no generated hand-edit**;**no MCP**;**no native**;**no new graph DB**;**no C5 second form**;**no frozen-contract break**;**no rewriting history**;**SSOT reconcile-on-touch**;**doc-link checker exit 0**;**not claiming measured perf without data**。
