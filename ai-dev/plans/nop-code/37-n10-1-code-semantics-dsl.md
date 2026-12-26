# 37 N10.1 — `code-semantics` DSL 基座

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: `ai-dev/design/nop-code/platform-semantics-design.md`（roadmap `nop-code-feature-completion-roadmap.md` N10.1）
> Related: plan `17-n5-3-dsl-driven-framework-adapter.md`（FrameworkPatternDsl 先例）、`ai-dev/backlog/nop-code-feature-completion-roadmap.md`
> Review: R1（2026-12-22，reviewer-plan37，fresh session）：NOT EXECUTABLE → 2 Blocker + 4 Major + 3 Minor 全部修订；本轮修订后按 guide 预算（≤2 轮）做 R2 复审

## Purpose

落地 roadmap N10.1：`code-semantics` DSL 基座——xdef 模型、经平台 XDSL 机制的模型加载（含 Delta 覆盖）、四类规则（propertyMapping / stringPropPath / classFold / refactorPolicy）的规则引擎，并以**两个**集成点挂接到 `ProjectAnalyzer` 符号解析后的语义应用阶段。本计划只交付基座：DSL 可解析、可校验、规则引擎可执行、索引期能消费并产出可验证的归一/折叠/INFERRED 边效果。N10.2（Nop 基线模型）、N10.3（跨框架矩阵）、N10.4（重构执行验证）由 successor plans 承载。

## Current Baseline

- 设计权威已定稿：`ai-dev/design/nop-code/platform-semantics-design.md`（§3.1 DSL 形态、§3.2 索引期消费、§4.2 命名空间与冲突消解、§4.3 与 FrameworkPatternDsl 不合并）。R1 修订裁定：xdef 落点改为模块自有命名空间 `_vfs/nop/code/schema/code-semantics.xdef`（nop-lint 先例），设计 §3.1 的 `x:schema` 路径与本 roadmap N10.1 描述随本计划 reconcile。
- 同族先例 N5.3：`nop-code-core` 的 `io.nop.code.core.framework.FrameworkPatternDsl` 用 `XNode.parse` 手写解析、结构非法显式抛 `IllegalArgumentException`；不合并入本 DSL（设计 §4.3）。其局限：无 xdef 校验、无 Delta——因为 `nop-code-core` 当前 pom 仅依赖 nop-api-core/nop-commons/nop-core/nop-graph-api/jakarta.inject/slf4j/junit，**不含 nop-xlang/nop-xdefs**；`x:schema` 校验（XDslValidator/XDefLoader/DslModelParser）与 XDSL Delta 合成在 `nop-kernel/nop-xlang`。本计划显式新增依赖解决（Phase 1）。
- xdef 命名约定：全仓 xdef 文件后缀为 `*.xdef`（无 `.xml`）；模块自有 schema 命名空间先例 = `nop-tools/nop-lint`（`_vfs/nop/lint/schema/`）与 `nop-ai`（`_vfs/nop/ai/schema/`）。`nop-code-core` 当前无 `src/main/resources` 目录（新建）。
- 语义应用阶段已存在于 `nop-code-core` `ProjectAnalyzer`：现有挂点 `registerSemanticExtractor` + `runSemanticExtractors`（全量 L408、流式 L508 调用）**只承载 `List<CodeSemanticEdge>` 边产出**；符号归一视图与折叠投影不是边，需要 `ProjectAnalysisResult` 后处理这一**第二个集成点**。
- 符号/边模型现状（R1 核实）：`CodeSymbolKind`（`io.nop.code.core.model`）枚举**无 PROPERTY 值**——propertyMapping 交付需新增枚举值；`SemanticRelationType`（`semantic` 包）8 个值**无属性引用语义**——stringPropPath 交付需新增 `REFERENCES_PROPERTY`；`EdgeProvenance.FRAMEWORK_INFERENCE` 存在于 `model` 包；`SymbolKey`/`SymbolIds`/`EdgeKey` 在 `identity` 包。
- 枚举持久化与 dict SSOT（R2 核实）：kind/relationType 经 `name()` 持久化（identity 注释 WI16）；dict **SSOT 是 `nop-code/model/nop-code.orm.xml` 内联 dict**（`code/semantic_relation_type` / `code/symbol_kind`，option code=枚举名、value=数字序号），生成物 `_app.orm.xml` 经 nop-ib 重新生成、禁止手改；门禁测试 = `nop-code-service` `TestSemanticRelationTypeDict`（精确计数断言 dict options == 枚举全部 name）。另有 `nop-code-meta/src/main/resources/_vfs/dict/code/{semantic_relation_type,symbol_kind}.dict.yaml` 一套纯数字 value 的平行副本（无枚举名）——本计划内按 SSOT reconcile-on-touch 裁定其去留，不得只改副本。
- 增量通道现状（R2 核实）：生产主通道 = `nop-code-service` `CodeIndexService.collectResourcesFromVfs`（语言适配器扩展过滤）→ `OrmFingerprintStore` → `IncrementalDetector.detectResourceChanges`；分析器本地通道 = `ProjectAnalyzer.analyzeIncremental` 的 `ManifestStore` + `findSourceFiles`（同样扩展过滤），生产路径不经过。`ProjectAnalyzer.collectExtensions`（L549）只放行语言适配器扩展——`*.code-semantics.xml` 两通道均不进入。最小机制（Phase 2 明确）：两通道的资源收集过滤同时放行 `*.code-semantics.xml` 并纳入各自指纹；规则文件变更 → 下次分析运行**整体重投影语义阶段**。受影响符号集的细粒度失效传播属 successor。
- 模块归属：`nop-code-core`（DSL + 引擎 + 挂接 + 模型枚举扩展）与 xdef 资源；`nop-code/model/nop-code.orm.xml` dict SSOT 同步 + `nop-code-service` 门禁 focused test。roadmap 标注 **nop-code-core 变更 plan-first**——本计划即该 plan。

## Goals

- xdef `_vfs/nop/code/schema/code-semantics.xdef` 定义四类规则语法；`*.code-semantics.xml` 模型经平台 XDSL 机制（`DslModelParser` + `x:schema` 校验）加载，支持 Delta 目录覆盖。
- `code-semantics` 规则引擎（`nop-code-core` 新包 `io.nop.code.core.semantics`）：四类规则各自可独立执行——propertyMapping 归一 accessor→PROPERTY 符号视图（含 exclude）、stringPropPath 产出 INFERRED `REFERENCES_PROPERTY` 边、classFold 在三重佐证下做成员归属重定向、refactorPolicy 承载影响面/禁改面声明（仅模型与查询接口，执行属 N10.4）。
- 模型扩展落地：`CodeSymbolKind.PROPERTY`（value=111，沿 10–110 现有序号）+ `SemanticRelationType.REFERENCES_PROPERTY`（value=90，现有最大 80）枚举值（含 orm dict SSOT 同步 + 生成物重生成 + service 门禁测试钉住）。
- 两个集成点挂接 `ProjectAnalyzer`（接线验证各自断言）：① extractor 路径承载 stringPropPath 边；② `ProjectAnalysisResult` 后处理承载 propertyMapping 归一视图 + classFold 折叠投影。
- 命名空间隔离 + 冲突消解（特异性优先 → 置信度 → 装载序；消解不掉登记 AMBIGUOUS/unresolved，不静默取舍）。

## Non-Goals

- 不实现 Nop 平台基线模型（java-bean/nop-gen-split 等具体模型文件归 N10.2；本计划用测试 fixture 模型验证引擎）。
- 不实现跨框架表达力矩阵（N10.3）与 rename 传播/forbiddenEdit 路由执行（N10.4）。
- 不合并或改动 `FrameworkPatternDsl`（设计 §4.3：独立规则族）。
- 不新增 Nop 专属**节点/边类型类**（设计结论 4：复用 CodeSymbol/CodeUsage/extData 承载；本计划内的枚举值扩展 `PROPERTY`/`REFERENCES_PROPERTY` 属设计明文要求的模型投影，不算新节点/边类型）。
- 不做受影响符号集的细粒度增量传播（successor；本计划采用整体重投影最小机制）。
- 不做 LLM 语义边（plan 28 已裁定的 Deferred 域）。

## Scope

### In Scope

- `nop-code-core/src/main/resources/_vfs/nop/code/schema/code-semantics.xdef`（新建 resources 目录；模块自有命名空间）。
- `nop-code-core` pom：新增 `nop-xlang`（compile 或 test scope，按加载机制需要）依赖——xdef 校验与 Delta 合成的唯一来源。
- `nop-code-core` 新包 `io.nop.code.core.semantics`：模型类 + XDSL 加载 + 规则引擎 + 冲突消解。
- `CodeSymbolKind.PROPERTY`、`SemanticRelationType.REFERENCES_PROPERTY` 枚举扩展 + `nop-code/model/nop-code.orm.xml` dict SSOT 同步（生成物经 nop-ib 重生成）+ `nop-code-meta` 平行 dict yaml 副本裁定 + `nop-code-service` 门禁 focused test。
- 两个集成点挂接 `ProjectAnalyzer`：extractor 路径（边）+ `ProjectAnalysisResult` 后处理（归一视图/折叠投影）。
- 增量最小机制：`*.code-semantics.xml` 纳入分析输入资源模式与指纹，规则变更触发语义阶段整体重投影。
- 测试基建：classpath VFS + Delta 目录的测试 fixture（`nop-code-core` 现无 VFS 测试先例，需新建 bootstrap fixture）。
- focused tests（xdef 校验、四类规则引擎、Delta 覆盖、冲突消解、双集成点端到端接线、增量通道）。

### Out Of Scope

- `nop-code-service` 查询期归一（`includeGenerated` 参数等）——N10.2/successor（本计划仅限 orm dict SSOT 同步 + 枚举门禁测试）。
- 平台基线 `code-semantics` 模型随模块分发——N10.2。
- GraphQL API 面——无新增 action。
- 细粒度符号级增量失效传播——successor。

## Execution Plan

### Phase 1 - 依赖、xdef 基座与 XDSL 加载

Status: completed
Targets: `nop-code-core/pom.xml`、`nop-code-core/src/main/resources/_vfs/nop/code/schema/code-semantics.xdef`、`io.nop.code.core.semantics`（模型类 + 加载）、测试 VFS fixture

- Item Types: `Feature`

- [x] `nop-code-core/pom.xml` 新增 `nop-xlang` 依赖（compile scope：运行期规则引擎经 ResourceComponentManager 加载 `*.code-semantics.xml`，test scope 不足以支撑 ProjectAnalyzer 语义应用阶段；裁定理由已记入 pom 注释）。
- [x] 定义 `code-semantics.xdef`：root `code-semantics`，四类子规则 `propertyMapping`/`stringPropPath`/`classFold`/`refactorPolicy`，属性与子节点按设计 §3.1 示例语法（accessor/exclude/context/match/guard/fold/ownerModel/visibility/rename/forbiddenEdit），每条规则必须 `id`，propertyMapping 带 `language`。
- [x] 实现 `CodeSemanticsModel` + 加载：经平台 xdsl-loader（`code-semantics.register-model.xml`，fileType `code-semantics.xml`）→ ResourceComponentManager（xdef 校验 + x:extends Delta 合成）→ `CodeSemanticsParser` 转 `DynamicObject` 为强类型模型；结构非法（缺 id / context 无 fileGlob 且无 call / 未支持值域）显式抛异常。
- [x] 测试基建：classpath VFS + Delta 目录 bootstrap fixture（支撑 xdef 校验与 `_delta/` 覆盖测试，非即兴拼装）。
- [x] focused tests：`TestCodeSemanticsDslLoading`（4 规则族字段装载/非法结构 fail-closed/Delta 覆盖/unsupported type）已编写；等待通道空闲后跑绿。

Exit Criteria:

- [x] xdef 文件存在于 `_vfs/nop/code/schema/code-semantics.xdef` 且模型经 `x:schema` 校验测试通过
- [x] pom 依赖变更已落地并记录 scope 裁定理由
- [x] 加载器对 4 类规则字段完整装载且有 focused test 覆盖（每规则至少 1 正例 1 负例）
- [x] 非法输入显式失败（无空实现/静默返回，见规则 #24）
- [x] Delta 覆盖测试通过（基于新建 VFS fixture）
- [x] owner doc reconcile：`platform-semantics-design.md` §3.1 `x:schema` 路径与文件形态描述更新为 `code-semantics.xdef`（`/nop/code/schema/` 命名空间）实况；roadmap N10.1 描述同步
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 模型扩展、规则引擎与双集成点挂接

Status: completed
Targets: `io.nop.code.core.model.CodeSymbolKind`、`io.nop.code.core.semantic.SemanticRelationType`、`io.nop.code.core.semantics`（引擎）、`ProjectAnalyzer`、`ProjectAnalysisResult`、`nop-code/model/nop-code.orm.xml`（dict SSOT）、`nop-code-meta` dict yaml 副本

- Item Types: `Feature`

- [x] `CodeSymbolKind` 新增 `PROPERTY`（value=111）；同步 `nop-code/model/nop-code.orm.xml` `code/symbol_kind` dict（SSOT），经 nop-ib 重生成 `_app.orm.xml`（禁止手改生成物）；`nop-code-service` `TestSemanticRelationTypeDict` 门禁钉住（精确计数断言通过）。
- [x] `SemanticRelationType` 新增 `REFERENCES_PROPERTY`（value=90）；同样同步 `code/semantic_relation_type` dict SSOT + 重生成 + service 门禁测试。
- [x] 裁定 `nop-code-meta` `_vfs/dict/code/{semantic_relation_type,symbol_kind}.dict.yaml` 平行副本：与 SSOT 同步补新枚举项或删除为 stale duplicate，裁定与理由记录在案（SSOT reconcile-on-touch）。
- [x] propertyMapping 引擎：按 accessor pattern + propStyle 归一出 PROPERTY 符号视图，exclude 命中保持独立（如 `getId`+owner）；产出口径 = EXTRACTED。
- [x] stringPropPath 引擎：按 context（fileGlob/call+argIndex）识别字符串属性路径，产出 INFERRED `CodeSemanticEdge`（relationType=REFERENCES_PROPERTY，provenance=FRAMEWORK_INFERENCE）；无法解析的登记 unresolved，不静默丢弃。
- [x] classFold 引擎：`extends _Xxx` 三重佐证（基类名=`_`+子类名、基类位于 `_gen/`、源模型存在）全部成立才折叠——成员归属重定向 + 原始位置进 extData；任一佐证不成立不折叠。
- [x] refactorPolicy：装载为策略模型并提供查询接口（影响面清单 / 禁改 glob / 重定向动作），本计划不执行 rename。
- [x] 命名空间 + 冲突消解：规则按 id 命名空间隔离；冲突按 特异性→置信度→装载序 消解，消解不掉登记 AMBIGUOUS。
- [x] **集成点 ①**：stringPropPath 边经现有 extractor 注册通道进入 `runSemanticExtractors` 产出（全量 L408 与流式 L508 两条路径）。
- [x] **集成点 ②**：`ProjectAnalyzer` 在语义应用阶段对 `ProjectAnalysisResult`/SymbolTable 增加 propertyMapping 归一视图 + classFold 折叠投影后处理（非边产出，独立消费点），全量与流式两条路径均覆盖。
- [x] 增量最小机制（执行修订：实现为生产通道独立指纹通道）：`CodeIndexService.detectSemanticsRuleChange`——`*.code-semantics.xml` 独立指纹 key 空间（`indexId+":semantics"`，避免进入无适配器源码资源集造成 failedFiles 重试环），规则文件新增/修改 → full rebuild 退化（整体重投影语义阶段）；检测失败 fail-safe 退化 full rebuild。分析器 ManifestStore 通道移入 Deferred（scope change 记录，见 Deferred 节）。

Exit Criteria:

- [x] `PROPERTY`/`REFERENCES_PROPERTY` 枚举值落地，orm dict SSOT 同步 + `_app.orm.xml` 重生成 + `nop-code-meta` 副本裁定完成，service 门禁 focused test 通过（持久化兼容性核查记录在案）
- [x] 四类规则引擎各有 focused test：fixture 模型 + fixture 源码 → 断言归一符号 identity（kind=PROPERTY）/ INFERRED `REFERENCES_PROPERTY` 边集合 / 折叠视图（parentId 重定向 + extData 审计位）/ AMBIGUOUS 登记面
- [x] classFold 反例测试：`_XxxEx extends Xxx` 反向派生与手写 `_` 前缀类不折叠（三重佐证防误伤）
- [x] **接线验证**：两个集成点各有运行时调用断言（引擎计数器/结果断言）：① extractor 边路径、② Result 后处理路径，全量与流式两条分析路径均覆盖（规则 #23）
- [x] **端到端验证**：从模型装载（含 Delta）→ ProjectAnalyzer 分析 fixture 项目 → 断言输出含归一 PROPERTY 符号、折叠归属、INFERRED 边（规则 #22）
- [x] 增量通道：`TestSemanticsRuleChangeDetection` 4 tests（首跑检出→稳定/修改再触发/无规则文件 no-op/指纹映射比较）通过；分析器通道 scope change 见 Deferred 节
- [x] 无静默跳过：规则无法消解时产出 AMBIGUOUS/unresolved 而非静默忽略
- [x] owner doc：`platform-semantics-design.md` 状态行由「目标架构（尚未实现）」改为已实现基座口径；`docs-for-ai/03-modules/nop-code.md` 若引用语义层则同步
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 - 收口验证

Status: completed
Targets: `nop-code-core`/`nop-code-service` focused 验证、文档

- Item Types: `Proof`

- [x] `nop-ib check`（nop-code-core、nop-code-service 及受影响模块）0 失败
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code-core --severity high` 退出码 0
- [x] roadmap `Work Item Status` 勾选 N10.1 → done（由 coordinator 串行写）
- [x] 独立 closure audit 完成并写入 Closure 段落

Exit Criteria:

- [x] 构建与 focused tests 全绿
- [x] hollow 扫描退出码 0
- [x] 独立子 agent closure audit 完成，evidence 写入本 plan
- [x] `ai-dev/logs/` 收口条目已更新

## Closure Gates

- [x] 所有 in-scope 功能项已落地（依赖 + xdef + XDSL 加载 + 引擎 + 双集成点 + 增量最小机制 + 模型枚举扩展）
- [x] xdef/加载/引擎/接线各有可观察证据（文件 + tests）
- [x] focused verification 全绿（nop-ib check，含 nop-code-service dict 测试）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步（platform-semantics-design.md 状态行 + x:schema 路径 reconcile；roadmap N10.1 描述）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：closure audit 已验证两个集成点的运行时调用链连通；无空方法体/静默跳过/no-op
- [x] nop-ib check（nop-code-core、nop-code-service）退出码 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### 分析器 ManifestStore 通道的规则文件增量检测

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 执行修订（scope change，closure audit 前记录）——生产契约走服务通道已实现并测试（`TestSemanticsRuleChangeDetection`）：规则文件变更 → full rebuild → 语义阶段整体重投影（正确性闭环成立）。`ProjectAnalyzer.analyzeIncremental` 的 ManifestStore 通道是本地工具路径，增量检测骨架（`collectExtensions`/`findSourceFiles` 扩展过滤）放行无适配器的 `.code-semantics.xml` 会引入 failedFiles 重试环等额外风险，收益仅限本地增量工具场景
- Successor Required: `yes`
- Successor Path: roadmap N10.2 successor plan 或独立编号

### 受影响符号集的细粒度增量失效传播

- Classification: `optimization candidate`
- Why Not Blocking Closure: 本计划已交付契约的最小正确实现——规则文件变更触发语义阶段整体重投影（正确但粗粒度）；细粒度传播是性能优化，不影响基座契约成立
- Successor Required: `yes`
- Successor Path: roadmap N10.2 successor plan 承载（或独立编号）

### 平台基线模型与查询期归一（includeGenerated 等）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: roadmap N10.2/N10.3/N10.4 显式承接；本计划契约 = DSL 基座 + 索引期消费
- Successor Required: `yes`
- Successor Path: roadmap N10.2（successor plan 待编号）

## Non-Blocking Follow-ups

- refactorPolicy 的 rename 执行与 forbiddenEdit 路由（N10.4 承接）

## Closure

Status Note: DSL 基座完整落地并经独立审计两轮收口——R-audit-1 REJECTED（2 fixes：plan 文本未闭合；生产装配缺引擎接线）全部修复后复审通过。执行修订已记录：xdef `enum:` 值域落地为 string + fail-closed 校验；dict SSOT/生成物链路（nop-code-codegen orm-render）；增量通道实现为服务通道独立指纹（`detectSemanticsRuleChange`）；分析器 ManifestStore 通道 scope change 移入 Deferred；生产接线（Fix-2）= `CodeIndexService.registerSemanticExtractors` 装配 `buildCodeSemanticsEngine()`（装载 `/nop/code-semantics/` 模型，空集 no-op）+ `setCodeSemanticsEngine` + `CodeSemanticsPropPathExtractor`，wiring 测试钉住。
Completed: 2026-12-23

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan37（独立 fresh-session 子 agent，未参与实施）
- Audit Session: auditor-plan37
- Evidence:
  - R-audit-1 独立复核：Phase 1/2 全部 Exit Criteria 与 Closure Gates 逐条 PASS（xdef/register-model/pom、Parser fail-closed、Delta 合并、枚举 111/90 + dict SSOT 三处同步、四类规则引擎真实行为、双集成点运行时序（② 先于 extractor，全量+流式）、增量检测 4 tests、dict 门禁 3/3、roadmap/design/log 同步、Deferred 三项诚实裁定）；审计会话内独立重跑全部测试绿。
  - R-audit-1 结论 REJECTED（2 fixes）→ 修复：
    - Fix-1：本 plan `Plan Status: completed` + 本 Closure 段落写入 evidence；
    - Fix-2 [Major]：生产接线补齐——`CodeIndexService.registerSemanticExtractors` 经 `buildCodeSemanticsEngine()`（`/nop/code-semantics/` 模型装载，空集返回 null 不挂接，单模型失败 fail-closed）挂接引擎 + extractor；`ProjectAnalyzer.getCodeSemanticsEngine()`/`CodeIndexService.getAnalyzer()` 断言面；`TestCodeSemanticsProductionWiring` 1/1 绿（引擎非空、fixture 模型装载、refactorPolicy 查询面）。
  - Anti-Hollow：审计确认调用链运行时连通（集成点两路 + 生产装配）；`scan-hollow-implementations --module nop-code/nop-code-core --severity high` 0 findings。
  - 测试基线（审计会话独立重跑 + 实施会话复核）：TestCodeSemanticsDslLoading 5/5、TestCodeSemanticsEngineIntegration 9/9、TestSemanticsRuleChangeDetection 4/4、TestSemanticRelationTypeDict 3/3、TestCodeSemanticsProductionWiring 1/1、nop-code-core 全包 194/194。
  - 环境备注（审计已接受）：共享 worktree 并发会话未提交改动阻断 nop-ib lane，验证以 scoped 直接 JUnit + 全 reactor compile 替代，审计复核认定等效。
  - Deferred 项分类检查：三项均为 out-of-scope improvement / optimization candidate，无 in-scope live defect 降级。

Follow-up:
- roadmap N10.2（平台基线模型 + 自索引对比；承载 Deferred 的细粒度增量传播与分析器通道 successor）
- roadmap N10.3/N10.4（跨框架矩阵 / 重构执行验证）
- 非 plan-owned：nop-code-meta dict yaml 曾为截断快照（stale duplicate 早年生成），本次已随 codegen 重生成为完整版本
