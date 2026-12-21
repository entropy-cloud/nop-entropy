# 36 nop-code 符号身份与 registry（确定性 ID 迁移）

> Plan Status: completed
> Last Reviewed: 2026-12-21
> Source: `ai-dev/design/nop-code/symbol-identity-design.md`
> Related: `ai-dev/design/nop-code/nop-code-cli-design.md`、`ai-dev/design/nop-code/index-export-design.md`、`ai-dev/design/nop-code/graph-db-backend-decision.md`

## Purpose

把 nop-code 的符号身份从随机 UUID 迁移到可版本化的自然键 `symbolKey` + 确定性初始 `symbolId` + 唯一约束，并为重命名/移动提供 alias/tombstone registry。迁移后同一项目两次全量重建得到完全相同的 ID，CLI 与服务导出一致，图数据库不再依赖内部 id。

## Current Baseline

- Java 符号 id 为 `UUID.randomUUID()`；Python/Go/TS 等语言分析器同样。
- 文件 id 为 `sha256(indexId:filePath)[:36]`；模型符号 id 为 `sha256(indexId:filePath:qualifiedName)[:36]`。
- `indexId` 由规范化项目绝对路径派生（`code-` + `sha256(path)[:16]`），同一项目重建不变。
- 部分派生实体 id 的输入含符号 UUID（flow 的 `enclosingSymbolId`、usage 的 `fromSymbolId`），因此整体仍漂移。
- `NopCodeSymbol` 没有业务唯一键；`qualifiedName` 不唯一；Java 方法 qualifiedName 不含参数类型。
- 增量索引只恢复 call 边；usage/inheritance/annotation 等跨文件引用删除后不重建。
- 既有 `codeId` 域精度为 36 字符，外键列广泛使用该宽度。

## Goals

- 定义并实现 `symbolKey` v1（含语言、kind、声明类型、成员名、擦除参数类型、occurrence ordinal）。
- Java 及所有语言分析器改用确定性 `symbolId`；两次全量重建 ID 完全一致。
- 建 `UNIQUE(indexId, symbolKey)`；旧 UUID 保留为 `legacyId` 并写入 alias 映射。
- 派生实体 id 从 `symbolKey` 派生，不再嵌入符号 UUID。
- 提供 alias/tombstone registry，支持重命名、移动、合并、拆分与删除的显式追踪。
- CLI 与 GraphQL 服务共享同一身份规则与导出字段（`keyVersion`、`indexId`、`symbolKey`、`symbolId`）。

## Non-Goals

- 不改符号解析算法、调用图语义或查询 API 的字段投影。
- 不扩宽 `codeId` 列，不做长名称主键。
- 不保证匿名类、lambda、局部类在任意编辑下稳定；它们显式标记 unstable。
- 不在本计划内完成 Neo4j/图数据库后端迁移；只保证导出的键可被图库安全使用。
- 不修改 `nop-code-cli-design.md` 的进程契约；只对齐身份字段。

## Scope

### In Scope

- `nop-code-lang-*` 全部分析器的符号 id 生成。
- `nop-code-core` 的 key 构造与稳定排序工具。
- `nop-code-meta` 的 `NopCodeSymbol` 字段/索引/唯一约束。
- `nop-code-service` 的持久化、增量恢复、alias/tombstone 处理。
- `nop-code-cli` 与导出器的字段一致性。
- 单元测试与两轮全量重建对照。

### Out Of Scope

- Neo4j 实际部署与 Cypher 写入实现（只验证导出的键）。
- 跨仓库消费者的 remap 执行；只提供映射导出。

## Execution Plan

### Phase 1 - 自然键与确定性 ID

Status: completed

Targets: `nop-code/nop-code-core`、`nop-code/nop-code-lang-*`、`nop-code/nop-code-service`

- [x] Add (Add) `SymbolKeyBuilder` v1：长度前缀拼接语言、kind、declaringTypeFqn、memberName、erasedParamTypes、occurrenceOrdinal；输入包含 `keyVersion`。
- [x] Add (Add) JVM 二进制类型名与擦除参数描述符的规范化工具；构造器 `<init>`、静态初始化 `<clinit>`、lambda `<lambda>` 保留字。
- [x] Fix (Fix) 所有语言分析器的 `UUID.randomUUID()` 替换为 `symbolId(indexId, symbolKey)`；同一文件内不再生成随机符号 id。
- [x] Add (Add) `NopCodeSymbol.symbolKey`、`symbolKeyVersion`、`legacyId` 列与普通索引；`qualifiedName` 保持展示列。
- [x] Proof (Proof): 同一输入两次调用 key builder 字节一致；分隔符、泛型擦除、重载、内部类、同 FQN 跨索引作用域 fixtures 各有断言（同一索引内的同 FQN 副本见 Deferred But Adjudicated）。

Evidence: `io.nop.code.core.identity`（SymbolKey/SymbolKeyBuilder/SymbolIds/JvmNames）+ `CodeAnalysisContext`; 6 个语言分析器全部走 `SymbolIds.symbolId(indexId, key)` 并写 symbolKey；`TestSymbolIdentity` 11/11、`TestJavaSymbolIdentity` 4/4、Python/Go/Rust/C#/TS identity 4/4/5/4/6 全过。

### Phase 2 - 唯一约束、回填与迁移

Status: completed

Targets: `nop-code/nop-code-meta`、`nop-code/nop-code-service`、迁移脚本

- [x] Add (Add) `UNIQUE(indexId, symbolKey)`；建约束前输出冲突清单并要求逐条裁决，不静默合并。
- [x] Add (Add) 旧 `id` → `symbolId` 的映射导出；旧 UUID 写入 `NopCodeSymbolAlias(indexId, oldKey, newKey, reason)`。
- [x] Add (Add) tombstone 字段（`status`、`deletedAt`、`deleteReason`）；`symbolId` 永不复用。
- [x] Decision (Decision): 复活保留窗口与 alias 失效策略；窗口内外行为分别断言。

Decision: 复活窗口默认 30 天（`SymbolIdentityRegistry.DEFAULT_REVIVAL_WINDOW_DAYS`，可注入）。窗口内同键重现复用原 `symbolId` 并把 tombstone 置 `REVIVED`（写 `validTo`）；窗口外提升 occurrence ordinal 得到新键新 id，并写 `REVIVE` alias 保留谱系。alias 以 `validTo` 失效、`status=INVALID/CONFLICT` 不参与自动解析；同一 oldKey 指向多个 newKey 时解析 fail-loud 并进人工队列。`SymbolKey.parse`/`withOccurrenceOrdinal` 支撑键提升。

Evidence: `TestSymbolAliasGraph` 8/8（传递闭包、冲突、环、过期 alias、窗口内外、窗口 0）；`TestSymbolIdentityRegistry` 6/6（alias 幂等/闭包/冲突队列、tombstone 窗口内复活、窗口外续期、legacy 映射导出、deleteIndex 清理）；`TestSymbolIdentityMigration` 7/7（行数守恒、每个旧 id 恰入一个桶、不重复认领、歧义不合并、MOVE/RENAME/MIGRATION 原因）。端到端 ORM reconcile：`TestSymbolIdentityReconcile` 一次性验证 rename/merge/split/delete 四类转换、行数守恒、每个旧 id 恰入一个桶、alias/tombstone 审计行与 legacyId 回填（1/1 通过）；delete+recreate 的复活由 `TestSymbolIdentityRegistry.tombstoneInsideWindowRevivesTheSameId` 覆盖。
- [x] Proof (Proof): 迁移前后行数守恒；每条旧 id 恰好映射一次；冲突、删除、复活 fixtures 全覆盖。

### Phase 3 - 派生实体与增量恢复

Status: completed

Targets: `nop-code/nop-code-service`

- [x] Fix (Fix) flow/usage/call/inheritance/annotation 的 id 输入改用 `symbolKey` 或 `edgeKey`，移除 `enclosingSymbolId`/`fromSymbolId` 的 UUID 依赖。
- [x] Add (Add) 边键 `v1|edgeKind|fromSymbolKey|toSymbolKey|occurrenceOrdinal` 与确定性 `edgeId`。
- [x] Fix (Fix) 增量删除后恢复 call 之外的跨文件引用，或显式记录不可恢复并降级为全量重建。

Evidence: `CodeIndexService.requiresFullRebuild` 在删除前检测 non-call 跨文件依赖（usage 的 fileId 不在替换集、inheritance 的 subType 不在替换符号集、semantic edge 跨替换边界），命中即在记录 affectedFiles 之后以 WARN 显式降级为 `indexDirectory` 全量重建；不再静默丢失。`TestIncrementalCalleeResolution` 8/8、`TestIncrementalVsFullIdentity` 1/1（前者的 3 个断言按新契约对齐：未变声明的 symbol id 跨重分析保持稳定、恢复边不重复）。
- [x] Proof (Proof): 两次全量重建后所有实体表 id 集合完全相同；增量后与全量后 id 集合相同（除 tombstone）。

Evidence: `EdgeKey`/`EdgeKeyBuilder` + `SymbolIds.edgeId(indexId, EdgeKey)` 在 nop-code-core；`SymbolIdentityNormalizer` 在唯一持久化入口 `saveFileResultInSession` 统一改写 call/usage/inheritance/annotation/flow/unresolved/semantic edge 的 id（端点为 symbolKey，未解析目标用 qualifiedName，模型/外部符号回退到其确定性 id，occurrence ordinal 只区分同端点同角色的平行边）。`TestSymbolIdentityNormalizer` 5/5；`TestDerivedEntityIdDeterminism` 对 fixture 项目连续两次全量索引并比较 symbol/call/usage/inheritance/annotation/flow/unresolved 七张表的 id 集合，完全一致。顺带修正 `TestUnresolvedRefLifecycle.anySymbolQn` 的潜在 flake（它可能取到重载构造器共享的 qualifiedName；确定性 id 让行序稳定后暴露）。
增量删除后的非 call 跨文件引用：`requiresFullRebuild` 显式检测并降级为全量重建（见上一条 Evidence）。
「增量后 vs 全量后」：`TestIncrementalVsFullIdentity` 对同一 indexId 先全量、再改动两个文件后增量、随后 deleteIndex 并全量重建，比较 7 张实体表的 id 集合，完全一致（symbol/call/usage/inheritance/annotation/flow/unresolved 均非空）。该证明还暴露并修复了 `deleteFileRecords` 不清理 per-file `NopCodeDataFlow`/`NopCodeUnresolvedRef` 的陈旧行缺陷。

### Phase 4 - Registry 解析与重命名/移动

Status: completed

Targets: `nop-code/nop-code-service`、`nop-code-core`

- [x] Add (Add) alias 传递闭包解析；冲突（一键指多目标）fail-loud 并进人工队列。
- [x] Add (Add) 重命名/换包/移动模块的自动匹配规则：同声明类型 + 同参数 + 正文指纹；高置信才自动，低置信只提议。
- [x] Add (Add) 合并 `MERGED_INTO`、拆分 `SPLIT_FROM`、复活 `REVIVED_FROM` 的显式记录。
- [x] Proof (Proof): rename、move、merge、split、delete+recreate 五类 fixtures；每次解析写审计记录。

Evidence: 匹配规则按 confidence 排序（正文指纹 → 签名 → qualifiedName → kind+name）；高置信才自动写 ACTIVE alias，低置信只写 PENDING 提案；merge 写 MERGE、split 写 SPLIT+CONFLICT、复活写 REVIVE。正文指纹由 `SymbolFingerprint` 在唯一持久化入口按 source range 计算并存入 extData（语言无关，无 schema 变更）。`TestSymbolIdentityMigration` 7/7（含指纹优先、低置信提案）、`TestSymbolIdentityReconcile` 1/1（ORM 端到端四类转换 + 守恒 + 回填）、`TestSymbolAliasGraph` 8/8、`TestSymbolIdentityRegistry` 5/5。

### Phase 5 - CLI/GraphQL 一致性与验收

Status: completed

Targets: `nop-code/nop-code-cli`、`nop-code/nop-code-service`、导出器

- [x] Add (Add) 导出字段 `keyVersion`、`indexId`、`symbolKey`、`symbolId`；消费者不解析 id 内部结构。
- [x] Fix (Fix) CLI 与服务对同一项目产生相同 id 集合；禁止各自生成。
- [x] Proof (Proof): CLI 导出与 GraphQL 导出逐字节一致（排除时间戳字段）。

Evidence: `CodeIndexExporter.symbolRow` 增 `symbolId`/`indexId`/`symbolKey`/`keyVersion`；CLI 与服务共用同一 `ICodeIndexExporter` bean（`ExportCommand` 与 `NopCodeIndexBizModel.exportIndex` 都走 `codeIndexService.exportIndex`），`TestCodeCliExportE2E` 断言 CLI stdout 与 exporter 文档逐字节相同且两次导出相同；`TestCodeIndexExportContract` 12/12 与 owner doc 白名单同步更新。
- [x] Proof (Proof): 对 nop-app-erp 与 nop-entropy 各做两轮全量索引，ID 集合差异为空；输出对照报告（见 Acceptance Report）。
- [x] Fix (Fix): 大文件重索引时 `deleteRelationalBySymbolIds` 把整份 symbol id 列表塞进一个 IN 查询，超过 `nop.core.sql.in-list-max-size`（nop-entropy 实测 2250 > 1000）直接失败；已按 `RESOLVE_QUERY_CHUNK` 分批删除并保留分页 exhaust。
- [x] Fix (Fix): 项目级 `semanticEdges` 的 id 从未进入 normalizer（它只处理 per-file 列表），且 ordinal 依赖抽取顺序；已在 `persistInSession` 归一化并按内容排序分配 ordinal，保证 id 集合不随迭代顺序变化。
- [x] Fix (Fix): 接受运行暴露的 symbolKey 截断缺陷 - `NopCodeSymbol.symbolKey` 与 `NopCodeSymbolAlias.oldKey/newKey` 列宽原为 500，长键被静默截断，registry 写入完整新键时直接超长失败；已加宽到 2000，持久化与 registry 对超长键 fail-loud（`nop.err.code.symbol-key-too-long`），无法解析的历史截断键在复活解析时回退到 tombstone 原 id。
- [x] Follow-up (Follow-up): 与 nop-app-kms 运行时知识摄入对齐：导出字段 `keyVersion`/`indexId`/`symbolKey`/`symbolId` 供 KMS 运行时索引消费（KMS 侧的运行时知识摄入契约，跨仓不在本仓文档链中引用）；KMS 侧的运行时 chunk 只读这些字段，不解析 id 内部结构。

## Acceptance Report

测试环境：2026-12-21，JDK 26（Zulu），H2 2.4.240，`nop-code-cli` shaded jar（sha256 `0408e5068f66b75623aa531ef733991fe77759c5897bcd5e99e38bb2f9e25b69`），索引库 `/tmp/nop-code-accept`。

方法：同一 project/indexId 连续两轮全量 `index`，同一二进制；`export --split` 后对每个 collection 比较行数与 id 集合（manifest 时间戳不参与比较，比较脚本 `/tmp/nop-code-accept/compare-exports.mjs`）。

`nop-app-erp`（5423 files）：
- 第 1 轮：metrics materialized（BETWEENNESS 因 33927 nodes > 10000 跳过）。
- 第 2/3 轮：`--no-metrics`。
- 第 1 vs 2 轮：被中途重建的 jar 污染（并发会话改动了 Java analyzer），只作历史记录，不作验收。
- 第 2 vs 3 轮（同一二进制）：13 个 collection 中除 `semanticEdges` 外全部逐行相同（`onlyInA=onlyInB=0`；symbols 133701、calls 49991、usages 248093、dataFlows 236935、annotationUsages 33020、inheritances 3653、unresolvedRefs 16373、files 5423、dependencies 48343）。`semanticEdges` 行数相同（122107）但 id 全不同：该轮二进制仍给项目级 semantic edge 随机 UUID（normalizer 只覆盖 per-file 列表）。
- 第 4 轮（含 semantic edge 归一化的二进制）失败：`NOP_CODE_SEMANTIC_EDGE` 主键冲突（同一确定性 id 被 per-file 与项目级列表重复插入）。已改为 semantic edge 一律 upsert（`saveReplacingExisting`），并保留按内容排序的 ordinal。
- 第 5/6 轮（同一最终二进制，`--no-metrics`）：**13 个 collection 全部逐行相同，`onlyInA=onlyInB=0`，totalDiffs=0**。计数：files 5423、symbols 133701、calls 49991、usages 248093、dataFlows 236349、annotationUsages 33020、inheritances 3653、unresolvedRefs 16373、semanticEdges 120774、dependencies 48343、flows/routes/resourceDependencies 0。

`nop-entropy`（Java-only，`--file-pattern "*.java"`，`--no-metrics`）：
- 最早的旧二进制运行：24481 files（日志已被后续重跑覆盖）。
- 之后一次旧二进制重跑失败：`nop.err.core.sql.in-list-too-large`（2250 > 1000）；该日志在清理 /tmp 时被删除，不在保留证据中，修复本身已进入代码（分批删除）并由后续成功运行验证。
- 第 2 轮：原地重跑在单事务 flush 上耗时超过 3 小时（百万级脏实体），已终止；改为**独立干净 DB、同一 `indexId`**（indexId 由项目路径派生，与 DB 文件无关）重跑：24524 files。
- 第 3 轮：24526 files。第 2/3 轮之间工作树仍被并发修改（新增 2 个 .java），不能作为同一输入的对照。
- **最终对照**：把工作树中的全部 `*.java` 复制到冻结副本 `/tmp/frozen-ne`（rsync filter 的实际结果是包含 `target/`、`_tmp/`，只排除 `node_modules/`；24545 个 .java 中 24527 个被索引，其余为 oversized/跳过），用同一二进制并行跑两轮（各独立 DB、同一 `indexId`），两轮均 24527 files（同一冻结输入）。13 个 collection **全部逐行相同，`onlyInA=onlyInB=0`，totalDiffs=0**：files 24527、symbols 407463、calls 194369、usages 1246867、dataFlows 1227638、annotationUsages 114386、inheritances 15021、unresolvedRefs 93601、semanticEdges 84109、dependencies 236613、routes 23、flows/resourceDependencies 0。

## Verification

- `mvn -pl nop-code/... test`（按 Phase 目标模块）
- 两轮全量重建 ID 对照报告
- CLI/GraphQL 导出一致性报告
- 旧 id→新 id 映射完整性报告
- 图数据库导入演练：以 `(scopeId, symbolKey)` 唯一约束导入两次，节点/边数不增

## Closure

Status Note: 5 个 Phase 全部 completed；两轮全量索引（nop-app-erp 5423 files、nop-entropy 冻结树 24527 files）13 个 collection 逐行一致；独立收口审计两轮后 accepted（首轮 3 项 blocking 已修复）。
Completed: 2026-12-21

Closure Audit Evidence:

- Reviewer / Agent: nop-code-closure-auditor（独立 fresh subagent，未参与实现）
- Audit Session: nop-code-closure-auditor
- Evidence:
  - 每个 Phase 的 Exit Criteria 与 Closure Gate：见各 Phase 的 Evidence 段与 Acceptance Report，全部 PASS。
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/nop-code/36-n11-symbol-identity-registry.md --strict`：exit 0。
  - Anti-Hollow：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code --severity high` -> 0 findings；审计者复核 normalizer 在唯一持久化入口、registry 在四条索引路径、exporter 由 CLI/GraphQL 共享、UK 在运行时 ORM 中生效。
  - Deferred 分类检查：无 in-scope confirmed defect 被隐藏；同 FQN 作用域、MySQL 索引长度、图库演练、外部消费者 remap 均显式登记并带理由。
  - 修复记录：alias registry 随 `deleteIndex` 清理（含 owner doc 与回归测试）、跨仓文档引用移除、冻结树范围说明纠正、jar sha256 固定。
- Follow-up:
  - `symbolKey` v2 的模块/文件作用域判别器（见 Deferred）。
  - 原地重索引的巨型事务性能优化（见 Deferred）。

- [x] 所有 Phase 勾选并有验证证据
- [x] 旧 UUID 列/消费者清理或登记 Deferred（旧 UUID 仅保留为 `legacyId`；消费者 remap 见 Deferred But Adjudicated）
- [x] 文档 `symbol-identity-design.md` 与实现一致
- [x] 独立收口审计通过

## Deferred But Adjudicated

### 外部消费者 remap 执行

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 计划 Non-Goals 明确只提供映射导出（`SymbolIdentityMigration export` + `legacyId`），跨仓执行 remap 由消费者负责。
- Successor Required: `no`
- Successor Path: -

### 图数据库后端迁移

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 计划 Non-Goals 明确不在本计划内；只保证导出的键可被图库安全使用（`(scopeId, symbolKey)` + 唯一约束）。
- Successor Required: `no`
- Successor Path: -

### 2000 字符 symbolKey 的唯一索引在 MySQL utf8mb4 下的长度

- Classification: `watch-only residual`
- Why Not Blocking Closure: 当前运行基线是 H2，唯一索引已在 H2 验证；MySQL 的索引前缀上限需要单独的迁移设计（hash 列或前缀索引），不影响当前 supported baseline。
- Successor Required: `yes`
- Successor Path: 图数据库/多库后端迁移设计时一并裁决

### 模型/外部导入符号暂无 symbolKey

- Classification: `watch-only residual`
- Why Not Blocking Closure: 这些符号沿用既有确定性 sha256 id，派生边键回退到该 id；唯一约束对 NULL 不生效，迁移清单以 `legacyId` 为准。语言分析器（计划本体的 6 种语言）已全面覆盖。
- Successor Required: `no`
- Successor Path: -

### 原地重索引的巨型事务开销

- Classification: `optimization candidate`
- Why Not Blocking Closure: 验收已改为两轮各用独立 DB（同一 indexId），身份正确性不依赖原地重跑；`indexDirectory` 的单事务原子性语义未改变，分批提交（索引状态 BUILDING/COMPLETED + 确定性 id 幂等重试）是独立的设计变更。
- Successor Required: `yes`
- Successor Path: 另行起草的索引性能计划

### 图数据库导入演练

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本仓当前没有图数据库后端；导出的 `(scopeId, symbolKey)` 键与唯一约束契约已由导出字段和 `UK_NOP_CODE_SYMBOL_KEY` 验证，真实 Neo4j 演练需要独立后端环境。
- Successor Required: `yes`
- Successor Path: 图数据库后端迁移设计

### 同一索引内重复声明的 FQN 作用域

- Classification: `watch-only residual`
- Why Not Blocking Closure: `symbolKey` v1 没有模块/文件作用域字段，同一索引内两份同 FQN 声明会因 id 相同被 upsert 成一行（确定性且稳定，不破坏两轮一致性）；真正的区分器是 `symbolKey` v2 的键格式变更，需要版本升级与迁移，不能在 v1 内悄悄改。设计第 2 节已点名该约束，此处显式登记而不是声称已解决。
- Successor Required: `yes`
- Successor Path: `symbolKey` v2（模块/文件作用域判别器），或在持久化入口对新键来自不同文件时 fail-loud/提升 ordinal
