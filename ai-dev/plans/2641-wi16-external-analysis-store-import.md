# 2641 WI16 外部 analysis-store 适配器（CodeGraph v2 JSON → 统一图导入）

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI16（M5）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §7（WI16–17 外部仓导入，另行设计文档）
> Related: 依赖 WI8（`ai-dev/plans/2617-wi8-trace-path-query.md`）；下游 WI17（`ai-dev/plans/2642-wi17-evidence-blob-anchor.md`）；输入契约 owner = 本 plan 新建的 external store import design（external-store-import-design.md，位于 `ai-dev/design/nop-deep-analysis/`）
> Review: 经 R1–R6 六轮独立对抗性审查。R6 确认 R5 两项已解决，另提 1 项（Test Baseline 的 Phase 3/4 类断言矛盾），已在「R6 Review 裁定」中裁定并处理 2 项 non-blocking。本版不使用悬空审查键；所有条目类型为 `Fix | Decision | Proof | Feature | Follow-up`。

## Purpose

把外部分析仓（cobol-simulator CodeGraph v2 JSON 事实仓）映射导入统一图，使遗产系统事实与平台模型事实在同一查询面（findTracePath / getTraceImpact / getGraphGaps）可用。导入必须保留节点、边、provenance 与 gaps；不允许静默丢弃、截断或降级。输入格式以 fixture 派生契约钉死并显式声明未对真实 producer 验证（见「Format Source Adjudication」）。

## Current Baseline

（2026-12-20 live 核对；master 分支，共享 worktree 含大量与本 plan 无关的未提交改动）

### 继承实现（起点，不是 baseline 缺口）

- **已存在且已编译（未提交/未跟踪）**：`ExternalAnalysisStoreImporter`（191 行）、`NopCodeExternalStoreBizModel`（28 行）、`TestExternalStoreImport`（121 行）、`nop-code/nop-code-service/src/test/resources/cobol-sample/cobol-graph.json` 与同目录的 `bad-format.json`；`app-service.beans.xml:38-41` 已注册 importer 与 BizModel；`NopCodeErrors.java:82-84` 已定义 `ERR_CODE_IMPORT_FORMAT`；构建输出目录（`target/` 下）对应 class 产物存在（2026-12-20 03:27）。本 plan 以该在飞实现为起点，先修后扩，不重复造轮子。
- **Outdated Note**：本 plan 旧版称「无既有外部仓导入器」已作废（R1 审查 #1）；以本节为准。
- **仓库级 import-order 基线（不是本 plan 的缺陷，但目标文件内的 3 条要在本 plan 修）**：`node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-service` 当前退出码 1，199 files / 44 errors / 32 files（2026-12-20 实测）。其中 3 条落在本 plan 的 Phase 3 目标文件：`NopCodeResourceGraphBizModel.java:20`（`io.nop.graph.api.Edge`），`NopCodeIndexBizModel.java:8`（`jakarta.inject.Inject`）与 `:13`（`io.nop.api.core.annotations.biz.BizModel`）——已排入 Phase 3 修复。其余文件不在 Allowed Write Set 内，门禁按 baseline-relative 比较（不要求全模块退出码 0）。
- **测试基线必须执行时重采样**：共享 worktree 有大量在飞改动，继承的 `TestExternalStoreImport` 当前状态未在本 plan 内声明为绿或红；Phase 1 先采样 before，Phase 3 之后以 after 对照。

### 已确证缺陷（继承实现）

- **IoC 不注入（运行时必为 null）**：importer 的 4 个 `@Inject/@InjectValue` 字段为 private（`ExternalAnalysisStoreImporter.java:47-58`），BizModel 的 importer 字段亦为 private（`NopCodeExternalStoreBizModel.java:18-19`）。NopIoC 的 `ClassModelBuilder` 跳过 private 字段（`docs-for-ai/02-core-guides/ioc-and-config.md:7,138-140`），故按现状不可运行。
- **注解面不一致**：现实现为 `@BizMutation`（`NopCodeExternalStoreBizModel.java:21`），plan 旧文本写 `@BizAction`；`@BizAction` 仅后端内部可调用、不暴露为 GraphQL 操作（`docs-for-ai/02-core-guides/service-layer.md:165,187`）。且 `NopCodeExternalStore` 是既无 ORM 实体也无 xmeta 的伪 BizModel（`service-layer.md:121-128,285-301`）。
- **provenance 被丢弃**：`newRow(..., slotNote)` 从不使用 `slotNote`（`ExternalAnalysisStoreImporter.java:165-181`）。
- **nodes 被忽略**：只统计数量（`ExternalAnalysisStoreImporter.java:93,161`），从不读取 node id/type，也不校验边端点。
- **畸形输入被静默跳过**：缺 source/target/type 的 edge/gap 直接 `continue`（`ExternalAnalysisStoreImporter.java:99-100,111-112`）；`gaps` 非数组时静默忽略（`:105-106`）；JSON 解析异常未包装为格式错误（`:78`）。
- **冲突 gap 被静默丢弃**：与 resolved 边同 5 列键时只 `skippedGaps++`（`ExternalAnalysisStoreImporter.java:117-118`）。
- **第二个 extractorId**：gap 行用 `cobol-import-gap`（`ExternalAnalysisStoreImporter.java:43,116,138`），与 plan/旧注释的固定 `cobol-import-v1` 及 WI17 的 extractor 分组矛盾。
- **幂等谓词表述不一致**：类注释写「先按 extractorId 删除」（`:37`），代码删除 `extractorId in {cobol-import-v1, cobol-import-gap}`（`:135-139`），plan 旧文本又写 `extractorId eq "cobol-import-v1"`。
- **上限与列宽**：`maxEdges` 为 private `@InjectValue`（`:57-58`）；`edgeType` 列 precision=30（`nop-code/model/nop-code.orm.xml:899-900`）且挂 `code/edge-type` 字典（同文件 `:129-140`），但 `COBOL_<TYPE>` 未做长度校验、未进字典。
- **moduleId/layerPriority 未定义**：`resolveModuleId("cobol://...")` 对非 VFS 路径返回 null（`ResourceDependencyIndexService.java:611-622`），继承实现直接写入该 null；`layerPriority` 固定 0 但未说明语义（`ExternalAnalysisStoreImporter.java:174`）。
- **图指纹不回写**：导入不更新 `NopCodeIndex.graphFingerprint/graphExtractors`（列见 `nop-code/model/nop-code.orm.xml:192-194`；唯一回写点在 `ResourceDependencyIndexService.java:293-306,474`），导入后 `getGraphFingerprint` 读到陈旧值。
- **指纹公式双实现**：`ResourceDependencyIndexService.java:483-507` 与 `ResourceGraphBuilder.java:53-79` 各算一遍同一事实（排序 4 键 sha256 + extractor 聚合）。
- **证明集不匹配**：`TestExternalStoreImport` 是单个大测试（`:73-120`）；标注的 (e) 实际测 indexId 缺失（`:112-119`）而非超上限；无跨系统 E2E、无 BizModel 接线、无 auth 证明。

### 平台事实（本 plan 的消费面）

- `NopResourceDependency` 列与唯一键：`indexId,fromPath,toPath,edgeType,deltaLayer,moduleId,layerPriority,resolved,heuristic,extractorId,version`；唯一键 `(indexId,fromPath,toPath,edgeType,deltaLayer)`（`nop-code/model/nop-code.orm.xml:887-947`）；`filePath` 域 precision=500（`:9`）。
- 资源图消费面：`ResourceGraphBuilder` 只把 `resolved=true` 的行放入图（`ResourceGraphBuilder.java:84`）；`findTracePath`（`NopCodeResourceGraphBizModel.java:104`）、`getGraphGaps`（`:225`）、`getGraphFingerprint`（`:205`）、分区/分页（`:288,312`）、节点详情（`:391`）均已存在。
- 既有 mutation 先例：`NopCodeIndexBizModel.triggerIncrementalIndex`（`nop-code/nop-code-service/src/main/java/io/nop/code/service/entity/NopCodeIndexBizModel.java:81-113`，`@BizMutation @Auth(roles="admin")`），注入字段为 protected（`:41-42`）；`INopCodeIndexBiz`（`nop-code/nop-code-dao/src/main/java/io/nop/code/biz/INopCodeIndexBiz.java`）是无下划线前缀的接口文件，仓内先例 `nop-ai/nop-ai-dao/src/main/java/io/nop/ai/biz/INopAiChatResponseBiz.java` 已在其上添加自定义方法。
- `deleteIndex` 的清理清单已含 `NopResourceDependency`（`docs-for-ai/03-modules/nop-code.md:238`）；整索引导出白名单含 `resourceDependencies`（`docs-for-ai/03-modules/nop-code.md:246`）。
- 测试先例：`TestResourceGraphQueries` 经 `IGraphQLEngine.newRpcContext` 调用 BizModel（`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestResourceGraphQueries.java:73-81`）；auth 开启的测试先例在 `nop-datav/nop-datav-service/src/test/java/io/nop/datav/service/entity/TestNopDatavRbacAuth.java:42-44`；测试内反射访问上限字段的先例在 `nop-code/nop-code-service/src/test/java/io/nop/code/service/graph/TestExtractorEdgeCap.java:81-87`。

### 外部格式来源

- **不可得（事实）**：`/Users/abc/app/cobol-simulator` 本机只有 `.idea`（2026-12-20 核对），没有 CodeGraph v2 JSON 样例、producer 源码或格式规格；nop-code 的 fixtures/docs 中也没有 CodeGraph v2 规格（唯一含 `nodes/edges/gaps` 的 JSON 是本 plan 在飞实现的 `nop-code/nop-code-service/src/test/resources/cobol-sample/cobol-graph.json`）。
- **结论**：本 plan 不能声称已对真实格式验证；按「fixture 派生契约 + reopening trigger」裁定（见下节）。

## Goals

- 以 pinned v2 fixture 契约为输入，把 CodeGraph v2 JSON 的 nodes/edges/provenance/gaps 完整映射进统一图；任何不可映射、超限、冲突或畸形输入都 fail-fast，绝不静默丢弃/截断。
- 导入事实可被既有查询面消费：resolved 边进 findTracePath/getTraceImpact；gap 边经 getGraphGaps 披露；图指纹在导入后按全量 resolved 边重算并回写。
- 导入幂等、事务原子、有界：重复导入不增行、不换指纹；超上限时旧数据和旧指纹保持不变。
- 导入入口是 NopCodeIndex 聚合根上的 GraphQL mutation，带 admin 鉴权；返回类型化 DTO。
- 节点身份与属性（含孤立节点）在统一图中保留，不只保留边端点；与平台节点同 id 时是显式桥接而非隐式碰撞。
- 契约、映射与验证边界写入 owner design doc 与 nop-code owner doc；格式未验证的限制显式声明。

## Non-Goals

- 连接真实 cobol-simulator 仓或对其格式做真实性验证（外部仓不可得；reopening trigger 见下）。
- 反向导出（本图 → CodeGraph v2）；增量外部导入；外部 store 的 UI。
- WI17 的内容寻址 blob / 证据锚实现（2642 拥有）。
- 一个 index 承载多个外部 store（v1 单 store；见 Deferred）。
- 修改公开 export 契约或在**专用图查询 DTO** 中暴露 `extData`（标准 CRUD 实体面除外；见 Deferred）。
- 运行时 JSON Schema 校验（平台无该设施；见格式裁定）。
- 修改 `resolveModuleId` 的平台语义（外部 moduleId 由导入器映射）。
- 真实 COBOL 语义（段落/字段 COPY 深度映射）；首版是类型到边类型的直映射。

## Scope

### In Scope

- `nop-code-service`：外部 store 导入器（映射、校验、幂等、上限、节点符号、桥接策略、指纹回写）、`NopCodeIndexBizModel` mutation、`NopCodeErrors`、`NopCodeResourceGraphBizModel` 的节点详情衔接、`ResourceGraphBuilder` 的指纹单源化、beans.xml。
- `nop-code-model`/`nop-code-dao`：`NopResourceDependency.extData` 列、`code/edge-type`、`code/symbol_kind`、`code/language` 字典项、生成物。
- `nop-code-core`：`CodeSymbolKind.EXTERNAL_NODE` 枚举值。
- 测试：契约/校验矩阵/上限/幂等/节点/桥接/指纹/跨系统 E2E/接线/auth/provenance-heuristic 变体。
- 文档：新建 external store import design；更新 `deep-nop-analysis-design.md` §3.2/§7；更新 `docs-for-ai/03-modules/nop-code.md` WI16 段；daily log。

### Out Of Scope

- 真实外部仓对接、多 store、增量导入、UI、WI17 证据存储、export/专用图查询 DTO 的 extData 暴露（标准 CRUD 生成物除外）、JSON Schema 运行时。

## Format Source Adjudication

- **事实**：cobol-simulator 仓在本机仅有 `.idea`（2026-12-20）；没有可读的 CodeGraph v2 JSON 样例、producer 源码或规格；nop-code 内也没有该格式的文档化规格。
- **裁定**：输入契约按 **fixture-derived v2 contract** 钉死，owner = 新建 design 文档；`nop-code/nop-code-service/src/test/resources/cobol-sample/cobol-graph.json` 是契约的可执行样例。不得在任何文档或测试名中声称「已对真实 CodeGraph v2 验证」。
- **验证边界**：字段结构、必填/类型/长度、冲突与上限在导入器内显式校验；真实 producer 兼容性未验证。
- **Reopening trigger**：当 cobol-simulator owner 提供真实 CodeGraph v2 JSON 样例或格式规格时，重开本契约并一次性对齐：design 字段表、夹具、导入器校验与映射测试。在该输入出现前，此限制是已裁定的 residual，不是可静默忽略项。
- **Schema 载体裁定**：不交付 JSON Schema。仓内检索未见 JSON Schema 校验器（nop-code 的 JSON 输入统一走 `JsonTool`），且真实格式未验证，先写 schema 会把猜测固化成契约。代替物是 design 文档字段表 + 导入器显式结构校验 + 校验矩阵测试；producer 日后提供官方 JSON Schema 时作为 reopening trigger 的对齐输入，不替代仓内校验。

## Mapping Decisions（plan 级承诺；详细字段表 owner = design 文档）

- **节点身份与碰撞策略**：node identity = `nodes[].id` 原样字符串（任意字符串，不要求 `cobol://` 或任何 scheme），在单个 index 内是唯一全局命名空间（不重写）。`nodes[]` 是 **edges** 端点的权威集：edge 端点必须已声明，未声明 → fail-fast。**gap 端点可以未声明**（gap 本身就是未解析事实）；若已声明则记录其 type，未声明则 extData.sourceType/targetType 记 null。同 id 重复声明且 type 不一致 → fail-fast；同 id 同 type 去重。node id >500（fromPath/toPath 列宽）→ fail-fast。
- **桥接策略（显式，不是后验报告）**：已有节点 id 来源（同一 index）= 非 external `NopResourceDependency` 行的 fromPath ∪ toPath，加上 `NopCodeSymbol` 的 `filePath` ∪ `qualifiedName`，但**排除本导入器自己的外部符号**（`filePath = external-store://analysis`）。检测在删除旧外部符号之前执行，且该过滤使结果与执行顺序无关（第二次导入不会把所有节点误判为桥接）。外部 node id 命中该集合即判定为桥接：平台行不被覆盖；全部 nodes（含桥接）都写外部符号（独立 fileId，不覆盖平台符号），外部 type 保留在符号 `fieldType` 中，并在 `bridgedNodes[{nodeId, externalType, platformKinds}]`（有界 100 条）与 `bridgedNodeCount` 中报告；`platformKinds` = 满足 `filePath = id OR qualifiedName = id` 且 `filePath ≠ external-store://analysis` 的符号 distinct `kind`，无平台符号时为空列表。相关边的 extData.sourceType/targetType 同样保留。跨系统 type 词表不同：不要求 type 相等，也不因 type 不同而失败；平台符号仍是该节点的平台表示，外部符号是同一路径的第二表示（kind 不同、file 不同）。失败只发生在：外部 nodes[] 同 id 不同 type、或同一次导入内 edgeType 规范化冲突。
- **节点属性保留**：每次导入把全部 nodes（含零入/出边的孤立节点与桥接节点）以确定性 id 写入 `NopCodeSymbol`（kind=`EXTERNAL_NODE`，qualifiedName=node id，fieldType=node type），隶属每个 index 一个合成 `NopCodeFile`（固定 filePath `external-store://analysis`，language=`COBOL`）；重导入先删该 fileId 的旧符号再写。`name` 为必填：取 node id 最后一个非空路径段，空或 >200（symbolName 列宽）→ fail-fast。节点详情查询以 `filePath = path OR qualifiedName = path` 精确匹配（不依赖 `cobol://` 前缀；有界、按符号 id 去重）。路径图节点仍由边端点承载（`ResourceGraphBuilder` 语义不改），孤立节点不进路径图但进符号图，因此不被丢弃。
- **边行**：fromPath/toPath=节点 id；edgeType=`COBOL_`+规范化 type；deltaLayer=`external`；moduleId=`external/<sourceSystem>`；layerPriority=0（外部层哨兵，不参与平台 Delta 层序；平台层序从 1 开始）；resolved=true；heuristic=provenance ∈ {HEURISTIC, INFERRED, APPROXIMATE}；extractorId=`cobol-import-v1`；version=1；extData={edgeTypeRaw, provenance, sourceType, targetType, formatVersion, sourceSystem, sourcePath}。
- **gap 行**：from/to/type 同映射；resolved=false、heuristic=false、同一 extractorId；extData 含 gapReason。与 resolved 边同 5 列键 → fail-fast（矛盾 store），不静默丢弃。不存在第二个 extractorId。
- **edgeType**：大写（ROOT locale）、非 `[A-Z0-9]` 归一为 `_`、折叠重复、去首尾 `_`；已带 `COBOL_` 前缀先剥离再统一加一次。空 → fail-fast；总长 >30（列 precision=30）→ fail-fast，绝不截断。原始 type 必须保存在 extData.edgeTypeRaw；同一次导入内一个规范化码对应 >1 个不同原始 type → fail-fast（禁止静默合并）。`code/edge-type` 字典增补 pin 契约中的 `COBOL_*` 码；未知 `COBOL_*` 允许但必须 ≤30（前向兼容）。
- **moduleId/layerPriority**：sourceSystem 必填非空（string，归一后 ≤100）；moduleId=`external/<normalized sourceSystem>`（`/` 与非 `[A-Za-z0-9._-]` 归一为 `_`）。不调用 `resolveModuleId`（其对 `cobol://` 返回 null 是既有平台行为，不修改）。
- **formatVersion**：顶层可选。缺省 = implicit v2（result 记 null、extData 记 `2-implicit`、WARN `nop.warn.code.external-import-format-version-absent`）；存在时必须为字符串且 major=2（`2` 或 `2.x`），否则 fail-fast。生效值写入每行 extData 与 result。
- **幂等谓词（唯一表述；design 文档为 owner）**：`indexId = :indexId AND extractorId = 'cobol-import-v1'`。删除、写入、节点替换、指纹回写在同一事务；失败全回滚，无部分行。
- **v1 作用域**：每个 index 只承载一个外部 store；第二次导入原子替换第一次（同谓词）。多 store 并存见 Deferred。
- **上限**：复用 `nop.code.resource-index.max-edges`（缺省 1000000）与 `ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED`；计数 = 去重后的 resolved 边 + gap 行；写入前判定（total > limit 失败）；字段非 private 可注入；测试经反射 `FieldAccessor` 设置上限（先例见 Current Baseline），**不新增生产 setter**。
- **指纹**：只有一个实现。删除 `ResourceDependencyIndexService` 的私有公式副本，统一复用 `ResourceGraphBuilder` 的指纹计算（全 resolved 行按 fromPath/toPath/edgeType/deltaLayer 排序 sha256 + extractorId:version 聚合）；index 与 import 经同一入口回写 `NopCodeIndex.graphFingerprint/graphExtractors`。导入在同一事务内 flush 后重算回写。
- **extData 消费面（R4 对账）**：extData 是 `NopResourceDependency` 的实体字段，会随 model-first codegen 出现在**标准 CRUD 面**（生成的 `NopResourceDependencyInputBean/OutputBean` 与 `NopResourceDependency` BizModel）——这是模型优先生成的既定行为，显式接受，`nop-code-api/` 生成物纳入 Allowed Write Set。本 plan **不在专用图查询 DTO**（getGraphGaps / findTracePath / getResourceNodeDetail）新增 extData，也不加入 export 白名单；CRUD 面的 extData 只是通用元数据读取，不改变专用查询契约。

## Execution Plan

### Phase 1 - Baseline 采样与契约钉死

Status: completed
Targets: `_tmp/`（baseline 证据）、`ai-dev/design/nop-deep-analysis/`（新建 design）、`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`、`docs-for-ai/03-modules/nop-code.md`

- Item Types: `Decision`、`Proof`

- [x] **Proof（先于任何改动）**：采样 shared-worktree 快照、import-order 基线、nop-code-service 测试基线，命令见 Closure Gates；证据存 `_tmp/2641-*`。
- [x] **Decision**：写入 Format Source Adjudication（真实格式不可得、fixture 契约、reopening trigger、不交付 JSON Schema 的理由）。
- [x] **Decision**：钉死输入字段表（顶层 sourceSystem/formatVersion/generatedAt/nodes/edges/gaps；node {id,type}；edge {source,target,type,provenance}；gap {source,target,type,reason}），逐字段标 required/optional/type/长度/未知字段策略。
- [x] **Decision**：formatVersion 策略（缺省 implicit v2 + WARN；major≠2 fail-fast；生效值入 result/extData）。
- [x] **Decision**：节点身份、桥接策略、节点属性保留（含孤立节点、符号 name 规则、EXTERNAL_NODE 字典值 110、节点详情命中规则）、gap 端点豁免。
- [x] **Decision**：边/gap 映射（edgeType 规范化 + 原始 type 保留 + 冲突 fail-fast + 30 宽度 + 字典、moduleId、layerPriority、resolved/heuristic/extractorId/version、extData 载荷与 4096 上限）。
- [x] **Decision**：gap 冲突策略（fail-fast）与单 extractorId 原则。
- [x] **Decision**：幂等谓词（唯一表述）、v1 单 store 作用域、maxEdges 包络与错误码。
- [x] **Decision**：指纹单一实现与导入后回写时机（同事务）。
- [x] **Decision**：导入入口落 `NopCodeIndexBizModel`（`@BizMutation @Auth(roles="admin")` + `INopCodeIndexBiz` 声明），删除无 xmeta 的伪 BizModel；结果用 `@DataBean` DTO（路径见 Allowed Write Set）。
- [x] **Decision**：校验矩阵清单（畸形/冲突/超限的每条期望错误码与零写入断言）由 design 文档拥有。
- [x] 更新 `docs-for-ai/03-modules/nop-code.md`：新增 WI16 段（映射摘要、external 层/分区、配置键、错误码、单 store 限制、桥接语义、格式未验证声明）。
- [x] 更新 `deep-nop-analysis-design.md`：§3.2 记录 `NopResourceDependency.extData` 的外部事实元数据用途与 external 层（不改变平台映射语义），§7 的 WI16–17 行指向新 design 文档。

Exit Criteria:

- [x] `_tmp/2641-before.sha256`、`_tmp/2641-import-order-before.txt`、`_tmp/2641-test-before.json` 已生成并记录退出码。
- [x] design 文档包含：格式来源裁定、字段表、映射表、幂等/上限/指纹/校验矩阵、已知限制（含「未对真实 producer 验证」）。
- [x] 每个 Decision 有唯一结论，无 TBD/待定/占位。
- [x] `docs-for-ai/03-modules/nop-code.md` 与 `deep-nop-analysis-design.md` 已同步。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。
- [x] 本 Phase 只有文档与 `_tmp/` 证据改动：shared-worktree 快照规则通过（集合外条目按 Closure Gates 归因；本 Phase 预期 diff 仅命中 Allowed Write Set 的文档路径）。
- [x] `ai-dev/logs/2026/12-20.md` 对应条目已更新。

### Phase 2 - 模型与生成事实

Status: completed
Targets: `nop-code/model/nop-code.orm.xml`、`nop-code/nop-code-dao/`、`nop-code/nop-code-api/`、`nop-code/nop-code-meta/`、`nop-code/nop-code-core/src/main/java/io/nop/code/core/model/CodeSymbolKind.java`

- Item Types: `Fix`

- [x] **Fix**：`NopResourceDependency` 源模型新增 `extData` 列（jsonContent domain，4096）；经 codegen 链再生成，禁止手改生成物。
- [x] **Fix**：`code/edge-type` 字典增补 pin 契约的 `COBOL_*` 码；`code/symbol_kind` 增补 `EXTERNAL_NODE`（value=110，label=外部节点）；`code/language` 增补 `COBOL`；`CodeSymbolKind` 增加 `EXTERNAL_NODE(110, "外部节点")`（沿用 101 起的模型 kind 段）。
- [x] **Fix**：确认生成物包含 `extData` 访问器、字典 yaml、`_NopResourceDependency` 无破坏性 diff。

Exit Criteria:

- [x] 代码生成链已运行（codegen/meta 模块的 nop-ib 任务），生成物为再生成而非手改：`~/nop-ib/bin/ib-run compile -pl nop-code-codegen --json`、`~/nop-ib/bin/ib-run compile -pl nop-code-meta --json`、`~/nop-ib/bin/ib-run compile -pl nop-code-dao --json` 均退出码 0（compile 而非 check：check 是 compile+test，会引入第二个测试口径）。
- [x] `NopResourceDependency` 生成实体含 extData 访问器；生成的 `NopResourceDependencyInputBean/OutputBean` 含 extData（标准 CRUD 面，显式接受）；`nop-code/nop-code-meta/src/main/resources/_vfs/dict/code/` 下对应 dict yaml 含新选项（edge-type、symbol_kind、language）。
- [x] `CodeSymbolKind.EXTERNAL_NODE` 的 value=110 与 `code/symbol_kind` 字典一致。
- [x] import-order baseline-relative gate 通过（见 Closure Gates）。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。
- [x] shared-worktree 快照通过（见 Closure Gates）。
- [x] `ai-dev/logs/2026/12-20.md` 对应条目已更新。

### Phase 3 - 导入器、查询面与指纹

Status: completed
Targets: `ExternalAnalysisStoreImporter`、`ResourceDependencyIndexService`、`ResourceGraphBuilder`、`NopCodeModelSymbolStore`、`NopCodeResourceGraphBizModel`、`NopCodeIndexBizModel`、`nop-code/nop-code-dao/src/main/java/io/nop/code/biz/INopCodeIndexBiz.java`、`nop-code/nop-code-dao/src/main/java/io/nop/code/dao/`（新增 dto/ExternalStoreImportResult.java）、`NopCodeErrors`、`app-service.beans.xml`、测试与夹具

- Item Types: `Fix`、`Feature`

- [x] **Fix**：importer 与 BizModel 的 `@Inject/@InjectValue` 字段改为非 private（protected 或 setter 注入）；容器注入后非 null。
- [x] **Fix**：`importExternalStore(indexId, jsonPath, IServiceContext)` 落到 `NopCodeIndexBizModel`，`@BizMutation @Auth(roles="admin")`，并在 `INopCodeIndexBiz` 以 `@BizMutation` + `@Name` 声明；删除 `NopCodeExternalStoreBizModel` 及其 bean。
- [x] **Fix**：所有 DAO/ORM 访问在显式 session/transaction 内；ORM 实体只在 session 内创建/保存；删除+写入+节点替换+指纹回写同事务，失败全回滚。
- [x] **Fix**：单一 extractorId `cobol-import-v1`；单一删除谓词（见 Mapping Decisions）；无第二个 extractorId。
- [x] **Fix**：edgeType 规范化 + extData.edgeTypeRaw + 规范化冲突 fail-fast + 30 宽度 fail-fast（不截断）。
- [x] **Fix**：外部行 moduleId=`external/<sourceSystem>`、layerPriority=0；不改 `resolveModuleId`。
- [x] **Feature**：外部节点（含孤立节点与桥接节点）以确定性 id 写入合成 store 文件下的 `NopCodeSymbol`（name 规则、EXTERNAL_NODE=110）；重导入按 fileId 幂等替换；桥接节点在写入前检测，结果含 `bridgedNodes[{nodeId, externalType, platformKinds}]` 与 `bridgedNodeCount`。
- [x] **Fix**：`getResourceNodeDetail` 以 `filePath = path OR qualifiedName = path` 精确匹配（不依赖 `cobol://` 前缀；有界、按符号 id 去重；平台路径行为不变）；symbol map 增加 `fieldType`（node type），使节点类型可观测（`NopCodeResourceGraphBizModel.java:426-430` 现无该字段）。
- [x] **Fix**：指纹计算收敛为单一实现（`ResourceGraphBuilder` 与 `ResourceDependencyIndexService` 共用），导入 flush 后在同一事务回写 `NopCodeIndex`。
- [x] **Fix**：maxEdges 写入前判定（同配置键、同错误码、同参数），超限时旧边/旧指纹不变；测试经反射 `FieldAccessor` 设上限。
- [x] **Fix**：返回 `@DataBean` DTO（imported、gapEdges、isolatedNodes、dedupedEdges、bridgedNodes、bridgedNodeCount、formatVersion、sourceSystem），DTO 落 `nop-code-dao`（`INopCodeIndexBiz` 所在模块，对齐 `nop-ai-dao` 的 DTO 先例），不用 `Map<String,Object>`。
- [x] **Fix**：严格校验矩阵——根非对象；edges 缺失/非数组；edge/gap 条目非对象；edge 缺 source/target/type；edge 端点未声明；字段非字符串/空；sourceSystem 缺失/非字符串/空/超长；nodes 缺失/非数组/条目非对象/缺 id 或 type/字段非字符串/空/id>500/name 段空或>200/重复 id 且 type 冲突；path>500；edgeType 规范化后>30 或冲突；formatVersion 非字符串或 major≠2；gaps 非数组；gap 与 resolved 冲突；provenance 非字符串或>100；gapReason 非字符串或>200；extData 序列化>4096；5 列键重复但载荷不同；JSON 解析失败。gap 端点未声明是合法情形，不得报错。逐条 fail-fast，零写入。
- [x] **Fix**：`ERR_CODE_IMPORT_FORMAT` 消息与声明参数一致（`filePath={filePath}, field={field}, reason={reason}`），新增 `ARG_FIELD`/`ARG_REASON`/`ARG_FORMAT_VERSION`；JSON 解析异常包装为该错误码并保留 cause；不得残留字面 `{...}`。
- [x] **Fix**：更新 `cobol-sample` 夹具与测试数据——补 formatVersion 变体、超长 edgeType、规范化冲突、重复键、孤立节点、桥接节点、heuristic provenance 等用例（坏样例可在 `_tmp/` 内联生成，不新增一堆 checked-in 坏文件）。
- [x] **Fix**：拆分测试为按行为独立的测试方法/类（夹具/校验/上限/幂等/节点/指纹），不保留单体大测试；新测试类一律以 `TestExternalStoreImport` 前缀命名（与 Allowed Write Set 一致）。
- [x] **Fix**：import 分组符合仓库约定，无未使用 import；同时修复 Phase 3 目标文件内既存的 3 条 import-order 违规（`NopCodeResourceGraphBizModel.java:20`；`NopCodeIndexBizModel.java:8,13`）。

Exit Criteria:

- [x] RPC mutation `NopCodeIndex__importExternalStore` 已注册并真实到达 importer（接线证明）。
- [x] 校验矩阵每条用例断言：错误码 + 参数 + 零写入 + 旧行/旧指纹不变；无 `continue` 式静默跳过。
- [x] 幂等：重复导入后 extractorId=`cobol-import-v1` 的行数、节点符号数、图指纹均稳定；混合 index 中平台行不被删除。
- [x] 超上限：fail-fast 抛 `ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED`，事务回滚后旧状态不变。
- [x] 注入证明：真实导入调用不因 null 依赖失败。
- [x] 导入后 `getGraphFingerprint(indexId).fingerprint` 等于按全量 resolved 边重算的值，且 extractors 含 `cobol-import-v1:1`。
- [x] 外部行 moduleId/layerPriority 断言通过；`getResourceGraphModules` 出现 external 分区而非 `(root)`。
- [x] 节点：全部节点（含孤立与桥接）在符号图可见且 `name` 非空；重复导入后符号数不翻倍；桥接节点出现在 `bridgedNodes`/`bridgedNodeCount`，且第二次导入的桥接集合不因自身外部符号而扩大。
- [x] edgeType 全部 ≤30、原始 type 在 extData 可读、pin 夹具的类型均在 `code/edge-type` 字典中；规范化冲突用例 fail-fast。
- [x] Test Baseline 规则通过（见 Closure Gates「Test Baseline」，唯一规则、无 exit-0 变体）：after 的 `TestExternalStoreImport*` 失败数为 0，且 plan-owned scope 无新增失败。
- [x] import-order baseline-relative gate 通过（见 Closure Gates）。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。
- [x] Owner docs：`docs-for-ai/03-modules/nop-code.md` 的 WI13 节点详情段与 WI16 模型/映射段已同步。
- [x] shared-worktree 快照通过（见 Closure Gates）。
- [x] `ai-dev/logs/2026/12-20.md` 对应条目已更新。

### Phase 4 - 端到端证明与收口准备

Status: completed
Targets: `nop-code/nop-code-service/src/test/java/io/nop/code/service/`（拆分后的测试类）、`docs-for-ai/03-modules/nop-code.md`、design 文档、日志

- Item Types: `Proof`

- [x] **Proof**：跨系统 E2E——先索引平台夹具（`resdep-models`），再导入含桥接节点的外部 store（桥接节点 id = 平台路径，运行期以模板生成夹具，不把机器绝对路径写进 checked-in JSON），断言 findTracePath 的一条路径同时含 `file:` 与 `cobol://` 节点，且结果 `bridgedNodes` 非空。
- [x] **Proof**：混合图 gaps——`getGraphGaps` 同时含平台未解析边与导入 gap 边，`provenComplete=false`。
- [x] **Proof**：`getTraceImpact` 对导入的外部边双向传播（down/up 各断言命中对方节点）。
- [x] **Proof**：`getResourceNodeDetail` 对 `cobol://` 节点、无 scheme 节点 id（如 `PROG1/MAIN`）与桥接路径都返回 `EXTERNAL_NODE` 符号（桥接路径同时保留平台符号）、`fieldType`=node type、`name` 非空（证明查询不依赖前缀）。
- [x] **Proof**：provenance/heuristic 变体：static → `heuristic=false`、extData.provenance=`static`；heuristic provenance → `heuristic=true` 且出现在 `getGraphGaps.heuristicEdges`；gap reason 在 extData 可读。
- [x] **Proof**：auth 证明（`enableActionAuth=TRUE`）：admin 用户成功；非 admin 用户被拒 `ERR_AUTH_NO_PERMISSION`。
- [x] **Proof**：deltaLayer=`external` 与平台 base/Delta 层不混叠（行断言 + findTracePath hop attrs）。
- [x] **Proof**：anti-hollow 证据：importer 由 mutation 运行时调用；导入边被 `ResourceGraphBuilder` 消费。
- [x] 同步 owner docs 与 design 终稿；记录 known limitations（节点-only 导入不改变边指纹、格式未验证、extData 仅随标准 CRUD 实体面可见而专用图查询 DTO/export 不暴露）。
- [x] `ai-dev/logs/2026/12-20.md` 收口条目已更新。

Exit Criteria:

- [x] 下列测试全绿且 Test Baseline 规则通过（见 Closure Gates）：`TestExternalStoreImport`、`TestExternalStoreImportGraphE2E`、`TestExternalStoreImportAuth`。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high` 退出码 0。
- [x] import-order baseline-relative gate 通过（见 Closure Gates）。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。
- [x] 本 plan 的所有 in-scope checkbox 已勾选；未勾选项只允许存在于 Deferred But Adjudicated（带裁定理由）。
- [x] shared-worktree 快照规则通过：HEAD-pinned diff 中的集合外条目按 Closure Gates 的归因规则处理（可归因即记录并报告，不要求为零；不可归因才失败）。
- [x] `ai-dev/logs/2026/12-20.md` 对应条目已更新。

## Closure Gates

> 关闭条件：本 section 与所有 Phase 的 Exit Criteria 全部勾选后，才能把 `Plan Status` 改为 `completed`；关闭前须由独立子 agent 做 closure audit 并把证据写入 `## Closure` 段（届时新增）。

- [x] 所有 in-scope 已确证缺陷（Current Baseline「已确证缺陷」全部条目）已修复。
- [x] 契约结果达成：nodes/edges/provenance/gaps 无静默丢失；畸形/冲突/超限全部 fail-fast；gap 端点豁免语义成立。
- [x] 幂等与原子性：重复导入稳定；失败无部分行；旧状态保持。
- [x] 图指纹在导入后按全量 resolved 边重算并可从查询面读到。
- [x] BizModel 接线与 admin 鉴权均有运行时证明。
- [x] 无 in-scope live defect / contract drift 被降级到 deferred/follow-up。
- [x] 受影响 owner docs 已同步（nop-code.md + design），或明确 No owner-doc update required。
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成并记录证据。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）mutation → importer → 边落库 → `ResourceGraphBuilder` 的运行时调用链连通；（b）无空方法体/静默跳过/no-op 作为正常实现。
- [x] `~/nop-ib/bin/ib-run compile -pl nop-code-service --json` 退出码 0（编译门；测试口径唯一由 Test Baseline 承载）。
- [x] Test Baseline 规则通过（`--runner surefire` before/after 对照；见 Closure Gates「Test Baseline」）。
- [x] import-order baseline-relative gate 通过。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high` 退出码 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2641-wi16-external-analysis-store-import.md --strict` 退出码 0。
- [x] shared-worktree 快照规则通过（HEAD-pinned；集合外条目按本节归因规则处理，见下）。

### Import-Order Baseline Gate

`check-import-order.mjs` 当前对 nop-code-service 有 44 条既存违规（其中 3 条在 Phase 3 目标文件，已排入修复），因此门禁是 baseline-relative，而不是脚本退出码；比较前去掉行号（否则任何编辑造成的行号移动都会被误判为新违规）：

```bash
mkdir -p _tmp
node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-service > _tmp/2641-import-order-before.txt 2>&1 || true
# after changes:
node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-service > _tmp/2641-import-order-after.txt 2>&1 || true
norm() { grep '^ERROR' "$1" | sed -E 's#^ERROR: (.*\.java):[0-9]+ - (.*)$#\1|\2#' | sort; }
comm -13 <(norm _tmp/2641-import-order-before.txt) <(norm _tmp/2641-import-order-after.txt) > _tmp/2641-import-order-new.txt
cat _tmp/2641-import-order-new.txt
grep '^ERROR' _tmp/2641-import-order-after.txt | grep -E 'ExternalAnalysisStoreImporter|ResourceGraphBuilder|NopCodeResourceGraphBizModel|NopCodeIndexBizModel|NopCodeErrors|ExternalStoreImportResult|CodeSymbolKind|TestExternalStoreImport'
```

判定：第二条 `grep` 必须无输出（本 plan 目标 Java 文件零违规，含 3 条既存项修复后）。`_tmp/2641-import-order-new.txt` 中的新增违规：路径在 Allowed Write Set 内 → 必须为空；路径在 Allowed Set 外 → 按 shared-worktree 归因规则记录并报告 lead（与快照同一归因：`git log`/并发改动说明），无法归因即失败。脚本本身的退出码不作为门禁。

### Test Baseline

唯一规则（Phase 1/3/4 Exit Criteria 与 Closure Gates 都引用本节；不存在 exit-0 变体）。before 只在 Phase 1 采样一次；after 在 Phase 3 与 Phase 4 收口各采样一次。`--runner surefire` 使 `target/surefire-reports/TEST-*.xml` 成为完整权威来源（`ib-run --json` 的 failures 载荷有界：≤20 条、failedDetail ≤8KB，见 `docs-for-ai/02-core-guides/incremental-build.md:118`，不能用于集合比较）。删除前确认目录就是构建产物目录 `nop-code/nop-code-service/target/surefire-reports`（不得是源码或 `_cases`）。

采样脚本先落盘一次（Phase 1）：

```bash
mkdir -p _tmp
cat > _tmp/2641-sample.sh <<'EOF'
sample() {
  tag=$1
  rm -rf nop-code/nop-code-service/target/surefire-reports
  ~/nop-ib/bin/ib-run test -pl nop-code-service --runner surefire --json > "_tmp/2641-test-$tag.json" 2>&1
  echo $? > "_tmp/2641-test-$tag.exit"
  python3 - > "_tmp/2641-test-$tag.failures" <<'PY' || { echo "FAIL: surefire XML extraction"; exit 1; }
import glob, sys, xml.etree.ElementTree as ET
files = sorted(glob.glob('nop-code/nop-code-service/target/surefire-reports/TEST-*.xml'))
if not files:
    sys.exit('no surefire XML reports')
for f in files:
    for tc in ET.parse(f).getroot().iter('testcase'):
        if tc.find('failure') is not None or tc.find('error') is not None:
            print(f"{tc.get('classname')}#{tc.get('name')}")
PY
  sort -u -o "_tmp/2641-test-$tag.failures" "_tmp/2641-test-$tag.failures"
  ls nop-code/nop-code-service/target/surefire-reports/TEST-*.xml \
    | sed -E 's#.*/TEST-##; s#\.xml$##' | sort -u > "_tmp/2641-test-$tag.classes"
}
EOF
. _tmp/2641-sample.sh
sample before
```

Phase 3/4 收口（after changes，每个收口各跑一次；`expected_wi16` 是唯一的 Phase 差异）：

```bash
. _tmp/2641-sample.sh
sample after
# 非 WI16 测试类不得消失；WI16 namespace 允许拆分/替换，由 expected_wi16 单独约束
comm -23 <(grep -v 'TestExternalStoreImport' _tmp/2641-test-before.classes) \
         <(grep -v 'TestExternalStoreImport' _tmp/2641-test-after.classes)
# Phase 3：expected_wi16 = 至少一个 TestExternalStoreImport* 类
grep -E '^io\.nop\.code\.service\.TestExternalStoreImport' _tmp/2641-test-after.classes
# Phase 4：expected_wi16 = 三个固定类（允许额外 TestExternalStoreImport*）
for c in TestExternalStoreImport TestExternalStoreImportGraphE2E TestExternalStoreImportAuth; do
  grep -qx "io.nop.code.service.$c" _tmp/2641-test-after.classes || { echo "FAIL: missing $c"; exit 1; }
done
comm -13 _tmp/2641-test-before.failures _tmp/2641-test-after.failures > _tmp/2641-test-new.failures
grep -E 'TestExternalStoreImport|TestGraphFingerprint|TestResourceGraphQueries|TestTracePathQuery|TestTraceImpact|TestGraphGaps|TestResourceNodeDetail|TestResourceGraphPage|TestDeltaMatrix|TestResourceDependencyIndex|TestFluxViewEdges|TestXlibRefEdges|TestOrmRefLineage|TestModelAdapterSymbols' _tmp/2641-test-new.failures
```

判定：

0. **运行完整性**：非 WI16 的 `comm -23`（before 有、after 无的测试类）必须为空；WI16 namespace 不要求类级超集（拆分/替换合法），但 Phase 3 至少要有一个 `TestExternalStoreImport*` 类，Phase 4 必须含三个固定类。XML 缺失或提取失败即失败，不得把空集合当假绿。
1. **WI16 硬条件**：`grep -E '^io\.nop\.code\.service\.TestExternalStoreImport' _tmp/2641-test-after.failures` 必须无输出（本 plan 交付的测试必须全绿）。
2. **影响面 baseline-relative**：上面最后一条 `grep` 必须无输出——13 个受影响测试类只要求「无新增失败」，不要求「完全无失败」（before 已存在的失败不阻塞，避免被无关基线死锁）。
3. **外部归因**：`_tmp/2641-test-new.failures` 中其余条目记入 plan Evidence 并报告给 lead（附测试类与疑似并发改动文件），不算本 plan 失败，也不得静默忽略。共享 worktree 的无关在飞失败不得被本 plan 掩盖，也不得迫使本 plan 回滚他人改动。

### Shared-Worktree Before/After Snapshot

在仓根 `/Users/abc/app/nop-entropy` 执行。NUL-safe 且 **HEAD-pinned**：所有比较都相对 `_tmp/2641-base-head.txt` 里的起始 commit，因此其它 session 的 commit 不会把 before 条目变成 after 的「removal」；rename 以 `--no-renames` 拆成 delete+add；staged/unstaged 由单条 `git diff <base>` 一次覆盖（无重复）；路径以 `read -d ''` 读取，输出前转义反斜杠与换行，`-` 开头的路径给 shasum 加 `./`：

```bash
mkdir -p _tmp
git rev-parse HEAD > _tmp/2641-base-head.txt
cat > _tmp/2641-snapshot.sh <<'EOF'
#!/usr/bin/env bash
base=$(cat _tmp/2641-base-head.txt)
{ git diff --no-renames --name-only -z "$base"
  git ls-files -z -o --exclude-standard
} | while IFS= read -r -d '' p; do
    esc=${p//\\/\\\\}; esc=${esc//$'\n'/\\n}
    if [ -f "$p" ]; then
      hp=$p; case "$p" in -*) hp="./$p";; esac
      printf '%s  %s\n' "$(shasum -a 256 "$hp" | awk '{print $1}')" "$esc"
    else
      printf 'DELETED  %s\n' "$esc"
    fi
  done | LC_ALL=C sort
EOF
bash _tmp/2641-snapshot.sh > _tmp/2641-before.sha256
```

执行后：

```bash
bash _tmp/2641-snapshot.sh > _tmp/2641-after.sha256
diff -u _tmp/2641-before.sha256 _tmp/2641-after.sha256 || true
git rev-parse HEAD > _tmp/2641-head-final.txt
```

判定：

- diff 中每个 `+`/`-` 行的路径必须落在 Allowed Write Set 内，或能被归因为其它 session 的改动（见下）。
- **归因**：若 `_tmp/2641-head-final.txt` 与 `_tmp/2641-base-head.txt` 不同，说明其它 session 提交过；对每个集合外路径（记为 P）执行 `git log --oneline "$(cat _tmp/2641-base-head.txt)"..HEAD -- "$P"`，有提交即记为外部归因。无法归因（含未提交的他人改动）时，停下报告 lead，不得回滚他人改动，也不得假绿通过。

### Allowed Write Set

- `ai-dev/plans/2641-wi16-external-analysis-store-import.md`
- `ai-dev/design/nop-deep-analysis/`
- `ai-dev/logs/2026/12-20.md`
- `docs-for-ai/03-modules/nop-code.md`
- `nop-code/model/nop-code.orm.xml`
- `nop-code/nop-code-core/src/main/java/io/nop/code/core/model/CodeSymbolKind.java`
- `nop-code/nop-code-dao/`（生成的 entity/biz/orm 产物）
- `nop-code/nop-code-meta/`（生成的 dict/model/i18n 产物）
- `nop-code/nop-code-api/`（生成的 CRUD Input/OutputBean）
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/**/_gen/`（生成的 service 产物）
- `nop-code/nop-code-web/src/main/resources/_vfs/`（meta-crud-api 生成的 web 资源；仅生成物）
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/ExternalAnalysisStoreImporter.java`
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/ResourceDependencyIndexService.java`
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/NopCodeResourceGraphBizModel.java`
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/ResourceGraphBuilder.java`
- `nop-code/nop-code-dao/src/main/java/io/nop/code/dao/`（dto 包新增 `ExternalStoreImportResult.java` DTO，与 `INopCodeIndexBiz` 同模块）
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/NopCodeExternalStoreBizModel.java`（删除）
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/entity/NopCodeIndexBizModel.java`
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/adapter/NopCodeModelSymbolStore.java`
- `nop-code/nop-code-service/src/main/java/io/nop/code/service/NopCodeErrors.java`
- `nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml`
- `nop-code/nop-code-service/src/test/java/io/nop/code/service/TestExternalStoreImport*.java`
- `nop-code/nop-code-service/src/test/resources/cobol-sample/`
- `nop-code/nop-code-service/_cases/`（测试自动生成的 golden 产物；不得手改）
- `_tmp/`、`target/`、`.nop-ib/`（构建/临时产物）

## Deferred But Adjudicated

### 真实 CodeGraph v2 producer 对齐

- Classification: `watch-only residual`
- Why Not Blocking Closure: cobol-simulator 仓本机不可得（仅 `.idea`），真实样例/规格不存在；本 plan 以 fixture 派生契约交付并以显式限制声明，reopening trigger 已写入 design 文档。对接验证属外部仓侧迭代，不影响当前 supported baseline 成立。
- Successor Required: `yes`
- Successor Path: cobol-simulator 仓 owner（提供真实样例/规格后按 reopening trigger 重开契约）

### 一个 index 承载多个外部 store

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: WI16 roadmap 只要求单个外部 analysis store；v1 以单 store 原子替换并显式记录该作用域。多 store 需要按 sourceSystem 命名空间化节点身份与删除谓词，属独立增量。
- Successor Required: `no`
- Successor Path: 无（design 文档登记为 residual；未排期）

### extData 进入专用图查询 DTO / export 契约

- Classification: `optimization candidate`
- Why Not Blocking Closure: extData 已随实体进入标准 CRUD 面（R4 对账），此处只针对专用图查询 DTO 与 export 白名单；二者是版本化外契约，v1 不改变既有 export 白名单（`docs-for-ai/03-modules/nop-code.md:246`），provenance/节点类型可经 CRUD/DAO 读取并被本 plan 测试覆盖。专用 DTO 暴露需要契约版本决策与测试更新，非本 WI 结果面。
- Successor Required: `no`
- Successor Path: 无（由 export/查询 DTO owner 在下次契约版本评估）

### 按 program 细分外部 module 分区

- Classification: `optimization candidate`
- Why Not Blocking Closure: 当前以 `external/<sourceSystem>` 作为唯一外部分区，分区/分页查询已可用；按 program 细分只影响工作台体验，不影响正确性。
- Successor Required: `no`
- Successor Path: 无

### 节点-only 导入不改变边指纹

- Classification: `watch-only residual`
- Why Not Blocking Closure: WI10 指纹契约是 resolved 边集指纹（fromPath/toPath/edgeType/deltaLayer 排序哈希），节点符号不在其载荷内；本 plan 不扩展该平台契约，只在 design 文档显式记录「节点变化不由边指纹检测」，不宣称指纹覆盖节点变化。
- Successor Required: `yes`
- Successor Path: WI10 图指纹 owner（若需要节点指纹，另行契约变更）

## Non-Blocking Follow-ups

- 外部节点在 GraphQL 工作台的 UI 呈现（分区、kind 图标、isolated/bridge 标记）——工作台已完成的 WI12–15 是前端落点，UI 增量另案即可。
- 外部导入的增量更新——需先有 producer 的稳定变更信号；当前全量替换已覆盖正确性。

## R1 Review 裁定

| # | R1 Blocker | 后续裁定 |
|---|---|---|
| 1 | Current Baseline 否定了既有 importer | Current Baseline「继承实现」重写 + Outdated Note（R2 确认已解决） |
| 2 | private @Inject/@InjectValue 不可注入 | Phase 3 Fix 项 + 注入证明 Exit Criterion |
| 3 | @BizAction vs @BizMutation | @BizMutation 落 NopCodeIndexBizModel（R2 确认已解决） |
| 4 | provenance 被丢弃 | extData.provenance 映射 + 4096 校验 |
| 5 | nodes 被忽略、身份未定义 | 节点身份/符号保留/孤立节点/桥接策略 Decision；`nodes[]` 只对 edge 端点权威，gap 端点豁免 |
| 6 | 无 formatVersion、无 pin 契约、无 schema | formatVersion 策略 + Format Source Adjudication（R2 确认已解决） |
| 7 | 冲突 gap 静默丢弃 + 第二 extractorId | 冲突 fail-fast；单 extractorId `cobol-import-v1`（R2 确认已解决） |
| 8 | 畸形 edge 静默跳过 | 校验矩阵逐条 fail-fast |
| 9 | 幂等谓词三种表述 | 唯一谓词（只保留 Mapping Decisions 一处表述；R2 确认已解决） |
| 10 | COBOL_<TYPE>、precision 30、字典 | 规范化 + 原始 type 保留 + 冲突 fail-fast + 字典增补 + 测试 |
| 11 | layerPriority/moduleId 未定义 | layerPriority=0 哨兵；moduleId=`external/<sourceSystem>`（R2 确认已解决） |
| 12 | 导入后不更新图指纹 | 指纹单一实现 + 同事务回写 + 查询面断言 |
| 13 | 证明集不匹配 exit criteria | 拆分测试、超上限、跨系统 E2E、接线、auth、getTraceImpact、节点详情、变体 |
| 14 | 悬空审查键、exit criteria 位置、占位命令、未裁定 follow-up | 每 Phase 独立 Exit Criteria、真实命令、Deferred 逐项裁定 |

## R2 Review 裁定

| # | R2 Blocker | R3 裁定落点 |
|---|---|---|
| 1 | import-order 全模块 exit 0 不可达且 Allowed Set 不含违规文件 | Closure Gates「Import-Order Baseline Gate」：baseline-relative（无新增违规 + 目标文件零违规），脚本退出码不作门禁 |
| 2 | Phase 2 exit criteria 依赖 Phase 3 修复 | Phase 2 缩小为模型/生成事实（只要求 codegen + 编译）；指纹、节点、幂等、导入口径全部移入 Phase 3 |
| 3 | gap 端点必须声明与 gap 语义矛盾 | `nodes[]` 只对 edge 端点权威；gap 端点可未声明（extData type 记 null）；夹具不再为此造声明 |
| 4 | 快照非 NUL-safe、无测试基线 | Closure Gates 改为 NUL-safe `git diff/ls-files -z` + sha256 快照；Phase 1 采样测试基线，after 以 baseline-relative 规则裁定 |
| 5 | edgeType 规范化可能静默合并 | extData.edgeTypeRaw 保留原始 type；规范化码对应多个原始 type → fail-fast |
| 6 | provenance 可经 getGraphGaps/节点详情消费的说法不实 | 显式收窄：v1 只在 extData 落库（DAO/标准 CRUD 可读），专用图查询 DTO 不新增字段；专用 DTO/export 暴露移入 Deferred（R4 对账） |
| 7 | 桥接是隐式碰撞、无策略 | 节点身份 = 精确字符串；桥接节点显式检测并回报 `bridgedNodes`，平台行不被覆盖；重复 type 冲突 fail-fast |
| 8 | Allowed Set/Targets 不一致 | `ResourceGraphBuilder` 与新 DTO 路径（现为 `nop-code-dao`）加入 Allowed Set；拆分测试统一 `TestExternalStoreImport*`；maxEdges 测试改反射 `FieldAccessor`（无生产 setter） |
| 9 | 符号 name/字典值/校验矩阵缺项 | name=末段且非空 ≤200；EXTERNAL_NODE value=110；矩阵补 sourceSystem/nodes 形状/provenance/gapReason/extData 超限 |
| 10 | 证明集缺 getTraceImpact、节点详情、provenance/heuristic 变体 | Phase 4 增加三项 Proof 及对应断言 |

## R3 Review 裁定

| # | R3 Blocker | R4 裁定落点 |
|---|---|---|
| 1 | DTO 在 nop-code-service 却是 nop-code-dao 的 `INopCodeIndexBiz` 返回类型（模块边界破坏） | `ExternalStoreImportResult` 移到 `nop-code/nop-code-dao/src/main/java/io/nop/code/dao/` 下的 dto 包（对齐 `nop-ai-dao` 的 `ModelUsageSummary` 先例）；Allowed Set 与 Phase 3 Targets 同步 |
| 2 | Test Baseline 自相矛盾、有界 JSON 不可提取、全模块范围会被无关失败阻塞 | Closure Gates「Test Baseline」改为唯一规则：`--runner surefire` + surefire XML 提取失败用例；plan-owned scope 硬条件（WI16 测试零失败 + 影响面测试类无新增失败）+ baseline-relative（`comm -13` 为空）+ 外部归因（非 plan-owned scope 的新失败记录并报告，不阻塞且不静默）；Phase 3/4/Closure 均只引用该规则，删除 exit-0 变体 |
| 3 | 桥接策略不显式：已有 id 来源未定义、仅后验报告、平台符号 type 冲突未覆盖、外部 type 未保留 | Mapping Decisions 写明来源（非 external 边的 from/to ∪ `NopCodeSymbol.qualifiedName`）、写前检测、冲突规则（跨系统 type 差异不算错；仅外部 nodes[] 同 id 异 type 或 edgeType 规范化冲突失败）、全部节点物化（桥接另报）使外部 type 保留在符号 `fieldType` + `bridgedNodes[{nodeId, externalType, platformKinds}]`/`bridgedNodeCount` + extData |
| 4 | `getResourceNodeDetail` 按 `cobol://` 前缀分支，而节点 id 是任意字符串 | 改为 `filePath = path OR qualifiedName = path` 精确匹配（无前缀判断，有界去重）；Phase 4 增加无 scheme 节点 id 与桥接路径的查询证明 |
| 5 | 快照未 pin HEAD、staged/unstaged 重复、换行/前导 `-` 路径未处理 | Closure Gates 快照改为 HEAD-pinned（`_tmp/2641-base-head.txt`）、单条 `git diff <base>` + untracked、`read -d ''`、反斜杠/换行转义、`-` 路径加 `./`；集合外 diff 以 `git log base..HEAD -- <path>` 归因，不可归因即报告 lead 而非回滚或假绿 |
| 6 | import-order 门要求目标文件零错误，但基线在目标文件已有 3 条且未排期；全行比较含行号 | Phase 3 排入 3 条修复（`NopCodeResourceGraphBizModel.java:20`；`NopCodeIndexBizModel.java:8,13`）；门禁比较归一化为 `path\|import\|message`（去行号），目标文件 grep 仍须为空 |

## R4 Review 裁定

| # | R4 Blocker | R5 裁定落点 |
|---|---|---|
| 1 | extData 使 nop-code-api CRUD bean 再生成（超出 Allowed Set），且经 CRUD 面公开暴露，与 storage-only 矛盾 | `nop-code-api/` 纳入 Phase 2 Targets；service `_gen`/web 生成物一并纳入 Allowed Write Set；消费面裁定改为「标准 CRUD 面显式接受、专用图查询 DTO/export 不暴露」（Mapping Decisions + Deferred + known limitations 同步） |
| 2 | surefire 比较未排序、提取无守卫、完整性只查 WI16 XML、13 类硬性"零失败"与 baseline-relative 矛盾且可能死锁 | Test Baseline 重写：`sample()` 统一采样；提取失败/无 XML 即失败；failures 与 classes 均 `sort -u`；完整性 = after.classes ⊇ before.classes 且含 WI16 类；WI16 测试硬性零失败；13 个影响面类只要求「新增失败为零」（pre-existing 不阻塞）；其余新失败外部归因并报告 |
| 3 | 桥接来源含导入器自身 EXTERNAL_NODE 符号（二次导入全量误判）；platformKinds 无来源 | 已有 id 来源显式排除 `filePath = external-store://analysis` 的自有符号，检测先于旧符号删除且与顺序无关；`platformKinds` = 满足 `filePath = id OR qualifiedName = id` 的平台符号（排除外部 store 文件）distinct kind；Phase 3 节点 Exit Criteria 增加二次导入桥接集合不扩大 |
| 4 | Phase 4 断言节点详情返回 fieldType，但 `NopCodeResourceGraphBizModel.java:426-430` 无该字段 | Phase 3 计划项增加「symbol map 增加 fieldType（node type）」，使 Phase 4 断言与实际 DTO 对齐 |
| 5 | Phase 4 快照 Exit Criteria 与 Closure 归因规则不一致 | Phase 4（及 Phase 1）改为引用 Closure Gates 同一快照规则：集合外条目按归因处理，不要求为零；只有不可归因才失败 |

## R5 Review 裁定

| # | R5 Blocker | 本轮裁定落点 |
|---|---|---|
| 1 | Closure Gate 的 `ib-run check -pl nop-code-service` 是 compile+test，与「Test Baseline 是唯一测试口径」矛盾，且默认 junit oracle 与 surefire 基线不同 | 全部编译门改为 `ib-run compile`：Closure 用 `~/nop-ib/bin/ib-run compile -pl nop-code-service --json`，Phase 2 用 `... compile -pl nop-code-codegen --json` / `-pl nop-code-meta` / `-pl nop-code-dao`；测试口径只由 Test Baseline 承载 |
| 2 | Non-Goals:68 与 Out Of Scope:85 仍写「公开查询 DTO」，包含已接受的 NopResourceDependency CRUD OutputBean | 两处均收窄为「专用图查询 DTO」，并注明标准 CRUD 实体面除外，与 Mapping Decisions/Deferred/known limitations 一致 |

非阻塞项处理：`platformKinds` 来源统一为 `filePath = id OR qualifiedName = id`（排除外部 store 文件）；Test Baseline 的类集合检查显式要求 Phase 4 点名的三个测试类；import-order 新增违规定义归因规则；所有命令块先 `mkdir -p _tmp`。

## R6 Review 裁定

| # | R6 Blocker | 本轮裁定落点 |
|---|---|---|
| 1 | Test Baseline 在 Phase 3 与 Phase 4 都要求三个类，但 GraphE2E/Auth 是 Phase 4 交付物；`comm -23` 又要求单体 `TestExternalStoreImport` 类在拆分后存活（未 pin） | WI16 namespace 从「类超集」比较中排除（拆分/替换合法）：Phase 3 只要求至少一个 `TestExternalStoreImport*` 类，Phase 4 才要求三个固定类；非 WI16 测试类仍要求超集。采样脚本落 `_tmp/2641-sample.sh`，Phase 1 只跑 `sample before`，Phase 3/4 收口再跑 `sample after` 与判定命令 |

非阻塞项处理：R5 表关于生成物落点的表述改为「`nop-code-api/` 进 Phase 2 Targets，service `_gen`/web 生成物进 Allowed Write Set」（与 Phase 2 Targets 实际内容一致）；before/after shell 块已按上表拆分。

## Closure

Status Note: All four phases and every Closure Gate were independently re-verified against live code, tests and docs in a cold-start closure audit; no in-scope live defect or contract drift remains, no owner-doc drift was found, and plan-owned work is fully closed. Two procedure deviations are accepted with rationale (a single final after-sample instead of two, and intermediate direct Maven debugging during nop-ib contention) because the final verification evidence is a full-module nop-ib sample that this auditor reproduced independently.

Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-external-store-import (independent cold-start closure auditor; did not draft, review or execute this plan)
- Audit Session: a565d5c9-3c1b-4220-a183-4cf2408042b1
- Independence: distinct from revise-wi16-plan, review-wi16-plan, executor-external-store-import and executor-external-store-import-b
- Evidence:
  - Phase 1 exit criteria: PASS. Baseline artifacts exist with recorded outcomes: `_tmp/2641-before.sha256` (sha256 e7578067...), `_tmp/2641-import-order-before.txt` (44 ERROR lines across 32 files), `_tmp/2641-test-before.json` with exit 1 in `_tmp/2641-test-before.exit` (81 failures).
  - Phase 1 exit criteria: PASS. `external-store-import-design.md` contains the format-source adjudication (§2), field table (§3), mapping tables (§4), idempotency/transaction/cap (§6), fingerprint (§7), validation matrix (§8) and known limitations (§9); no TBD or placeholder remains (grep).
  - Phase 1 exit criteria: PASS. `nop-code.md` WI16 section at line 232 and `deep-nop-analysis-design.md` §3.2 (line 87) / §7 (line 212) are synced; `check-doc-links --strict` exits 0.
  - Phase 1 exit criteria: PASS. The Phase 1 diff was docs plus `_tmp` only; the shared-worktree snapshot is handled by the Closure Gate rule below; the WI16 daily log entry is `ai-dev/logs/2026/12-20.md` lines 10-20.
  - Phase 2 exit criteria: PASS. Recorded codegen compile jobs all exit 0 (`_tmp/2641-p2-codegen.json`, `-meta.json`, `-dao.json`: state done, exit 0) and the final service compile is exit 0.
  - Phase 2 exit criteria: PASS. Generated `NopResourceDependency` entity has `extData` (propId 15); `NopResourceDependencyInputBean/OutputBean` expose `extData`; dict yaml has `COBOL_PERFORM`/`COBOL_CALL`, `EXTERNAL_NODE`=110 and `COBOL`=80; `CodeSymbolKind.EXTERNAL_NODE(110)` matches the dict.
  - Phase 2 exit criteria: PASS. Import-order baseline-relative gate, doc links, snapshot rule and daily log are covered by the Closure Gate evidence below.
  - Phase 3 exit criteria: PASS. `NopCodeIndex__importExternalStore` is registered and reaches the importer: `TestExternalStoreImportGraphE2E.testMutationWiringReachesImporter` is green and asserts 3 external rows after an RPC mutation; code at `NopCodeIndexBizModel:121-128` and `INopCodeIndexBiz:11-17`.
  - Phase 3 exit criteria: PASS. Validation matrix: `TestExternalStoreImportValidation` (6 test methods) asserts error code + field/reason params + zero row writes + unchanged symbol count + unchanged old fingerprint for every case; the importer has no continue-based skip (the only `continue` at line 331 is a bridge-report filter), no empty catch and no TODO.
  - Phase 3 exit criteria: PASS. Idempotency: `TestExternalStoreImport.testReimportIsIdempotent` (row count, symbol count, fingerprint stable) and `TestExternalStoreImportGraphE2E.testGraphFingerprintCoversBothSystems`; platform rows are not deleted by the extractorId-scoped predicate, asserted in `testBridgedNodesAndPlatformRowsPreserved`.
  - Phase 3 exit criteria: PASS. Edge cap: `TestExternalStoreImport.testMaxEdgesFailFastKeepsOldState` asserts `ERR_CODE_RESOURCE_EDGE_COUNT_EXCEEDED` with edgeCount=3, limit=1, indexId, and unchanged old rows/fingerprint. `maxEdges` is protected and injected; tests set it by reflection without a production setter.
  - Phase 3 exit criteria: PASS. Injection proof: every import test runs with container-provided `IDaoProvider`/`IOrmTemplate`/`ITransactionTemplate`/`maxEdges` and would fail on null; no test stubs them.
  - Phase 3 exit criteria: PASS. Fingerprint: `TestExternalStoreImport.testGraphFingerprintWrittenBackAndQueryable` asserts `getGraphFingerprint(indexId)` equals `ResourceGraphBuilder.computeFingerprint(rows)` and extractors contains `cobol-import-v1:1`.
  - Phase 3 exit criteria: PASS. Mapping columns: `testImportMapsEdgesGapsAndProvenance` asserts deltaLayer=external, moduleId=external/cobol-simulator, layerPriority=0; `testModulePartitionIsExternal` asserts the external partition is listed and `(root)` is absent.
  - Phase 3 exit criteria: PASS. Nodes: `testNodeSymbolsIncludingIsolatedNodes` (4 symbols, isolated node kind EXTERNAL_NODE, fieldType, non-empty name), `testReimportIsIdempotent` (no doubling), `testBridgedNodesAndPlatformRowsPreserved` (bridgedNodes/bridgedNodeCount and second import bridge set not expanded), and the GraphE2E node-detail proof.
  - Phase 3 exit criteria: PASS. edgeType: `testEdgeTypeNormalizationKeepsRawAndDedupes` asserts COBOL_PERFORM_GO length <= 30, raw type readable from extData, no double COBOL_ prefix; validation asserts normalized-type-conflict and edge-type-too-long fail fast; pinned types are in `code/edge-type`.
  - Phase 3 exit criteria: PASS. Test Baseline rule: this auditor ran a fresh full-module nop-ib surefire sample (exit 0, 115 test classes, 0 failures, no before-only non-WI16 class, all four `TestExternalStoreImport*` classes present, no new failure versus before).
  - Phase 3 exit criteria: PASS. Import-order baseline-relative gate, doc links, owner docs, snapshot and daily log are covered by the Closure Gate evidence below.
  - Phase 4 exit criteria: PASS. All three required classes are green plus the validation class: `TestExternalStoreImport` 10/10, `TestExternalStoreImportGraphE2E` 6/6, `TestExternalStoreImportAuth` 2/2, `TestExternalStoreImportValidation` 6/6 (24 tests, 0 failures) in the fresh full-module run.
  - Phase 4 exit criteria: PASS. `scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high` exits 0 with 0 findings.
  - Phase 4 exit criteria: PASS. Import-order gate, doc links, in-scope checkbox state (only the three closure-owned items were unchecked and are now ticked), snapshot rule and daily log are covered below.
  - Closure Gate: in-scope confirmed defects fixed. PASS by live code: protected injection fields; mutation on `NopCodeIndexBizModel` with the pseudo BizModel and bean deleted; `extData.provenance`; nodes materialized; strict fail-fast; conflicting gap rejected; single extractorId; single idempotency predicate; 30-char edgeType validation plus dict entries; explicit moduleId/layerPriority; fingerprint write-back; single fingerprint implementation; split proof set.
  - Closure Gate: contract result. PASS. No silent loss of nodes/edges/provenance/gaps; malformed, conflicting and over-limit inputs fail fast before writes; undeclared gap endpoints are legal (`testGapEndpointUndeclaredIsLegal`).
  - Closure Gate: idempotency and atomicity. PASS. Reimport is stable; delete + write + node replace + fingerprint share one transaction (`ExternalAnalysisStoreImporter.importStore:139-141` and `writeAll`); failure paths leave old rows and fingerprint unchanged (validation and cap tests).
  - Closure Gate: fingerprint. PASS. Recalculated from all resolved rows through the single implementation and readable from `getGraphFingerprint` (`testGraphFingerprintWrittenBackAndQueryable`, `testGraphFingerprintCoversBothSystems`).
  - Closure Gate: BizModel wiring and admin auth. PASS. RPC wiring test plus `TestExternalStoreImportAuth` under enableActionAuth=TRUE: admin succeeds, non-admin gets `ERR_AUTH_NO_PERMISSION` and writes nothing.
  - Closure Gate: no in-scope live defect or contract drift deferred. PASS. The five `Deferred But Adjudicated` entries are 2 watch-only residual, 2 optimization candidate and 1 out-of-scope improvement, each with Why Not Blocking Closure and Successor fields.
  - Closure Gate: owner docs synced. PASS. `nop-code.md` WI16/WI13 sections, `external-store-import-design.md` and `deep-nop-analysis-design.md` §3.2/§7 are updated.
  - Closure Gate: independent closure audit recorded. PASS. This section is the record.
  - Closure Gate: Anti-Hollow Check. PASS. Runtime chain mutation -> importer -> persisted rows -> `ResourceGraphBuilder` is exercised by the RPC wiring and findTracePath tests; no empty method body, silent skip or no-op is used as a normal implementation in the new importer; the hollow scan is 0.
  - Closure Gate: compile. PASS. `~/nop-ib/bin/ib-run compile -pl nop-code-service --json` exits 0 (job-mxv73wn0-24, success=true, 198 files).
  - Closure Gate: Test Baseline. PASS. Fresh after-sample exit 0 with 115 classes and 0 failures; before sample exit 1 with 81 failures; new failures empty; the four WI16 classes are present and green.
  - Closure Gate: import-order. PASS. `check-import-order.mjs` exits 1 as baseline, but normalized comparison shows 0 new violations (44 before, 41 now; the 3 removed are exactly the target-file violations) and the target-file grep is empty.
  - Closure Gate: doc links. PASS. `node ai-dev/tools/check-doc-links.mjs --strict` exits 0 (1 warning about the deleted-file path entry in the Allowed Write Set, 0 errors).
  - Closure Gate: hollow scan. PASS. Exit 0, 0 findings.
  - Closure Gate: checklist. PASS. `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2641-wi16-external-analysis-store-import.md --strict` exits 0 after this section was written.
  - Closure Gate: shared-worktree snapshot. PASS with attribution. HEAD moved from 4e7d0fcd to 127bdabf during execution (now 8ad722f3); 62 outside-set entries: 59 attributable to commits in base..HEAD and 3 unattributable uncommitted paths from a concurrent session (2 under nop-observability, 1 under nop-graphql-core), reported to lead and not reverted. This auditor re-ran `git log base..HEAD -- path` over all 62 and reproduced exactly 59 attributable plus those 3.
  - Deferred classification check: PASS. No confirmed live defect, contract drift, owner-doc drift or hard gate failure was downgraded to deferred or follow-up.
  - Recorded deviations judged: a single final after-sample instead of two is accepted because it postdates all changes and was independently reproduced; the intermediate direct Maven runs during nop-ib contention are accepted as debugging only because final evidence came from nop-ib; the lost Phase 1/2 log entries are disclosed and merged into one record; the mixed commit cb051a4cbc is an attribution fact only; import-order 44 to 41 is reproduced.

Follow-up:

- Residual risk: the fixture-derived v2 contract is not validated against the real CodeGraph v2 producer. A producer checkout exists at `/Volumes/data/workspace/cobol-simulator` but was intentionally not used; the reopening trigger remains owned by the cobol-simulator side.
- Residual risk: node-only imports do not change the edge fingerprint; a single external store per index; extData is visible only through the standard CRUD entity surface, not the dedicated graph query DTOs or export whitelist.
- Residual risk: the worktree still carries 3 uncommitted outside paths owned by another session; this plan did not touch or revert them.
- No remaining plan-owned work.

## Optional Sections

### Risks And Rollback

- ORM 列新增会触发 codegen 面扩大：以「只改源模型、再生成」控制，快照检查确保不触碰无关脏文件。
- 跨系统 E2E 依赖平台夹具的具体边：桥接节点必须与平台实际 toPath 完全一致；执行时以夹具实测路径为准。
- 共享 worktree 的测试基线可能带无关失败：按 Test Baseline 的 baseline-relative 规则裁定，不得掩盖也不得回滚他人改动。
- 回滚：删除新建 design/测试/夹具，`git checkout` 本 plan 外的目标文件（仅限 Allowed Write Set），重新生成；不得回滚他人的脏改动。
