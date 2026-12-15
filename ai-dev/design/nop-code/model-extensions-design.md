# nop-code 代码模型扩展设计（边种类 / 符号属性 / 数据流 / 未解析引用）

**范围**：`nop-code-core`（模型与枚举）、`nop-code-meta`（ORM 模型）、各 `nop-code-lang-*` 适配器、`nop-code-service`（解析/查询）、`nop-code-flow`（数据流分析）
**状态**：目标架构（尚未实现）
**灵感来源**：`~/ai/codegraph` 的边模型（13 种边）、`isExported/isAsync/typeParameters` 符号属性、`unresolved_refs` 表、参数流查询

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **结构型引用边统一走 `CodeUsage`**：不新建实体。`code/reference_kind` 字典与 `CodeUsageKind` 枚举（`CodeUsageKind.java:6-20`）**已包含** OVERRIDES / TYPE_OF / INSTANTIATES / REFERENCES / TESTED_BY（`nop-code.orm.xml:53-70`）——但多数 kind 当前**无生产者**；本设计补齐其语言适配器生产路径，并新增 **RETURNS / NAVIGATES** 两个字典项。理由：这些边共享同一形态（源位置 + 目标符号 + 行列 + provenance），`NopCodeUsage`（`nop-code.orm.xml:489`）已具备 file/enclosingSymbol/line/column/provenance/metadata 全套字段与索引。
2. **符号属性补齐 3 个布尔/串列**：`nop_code_symbol` 新增 `isExported`（bool）、`isAsync`（bool）、`typeParameters`（string）。对应 codegraph 能力且为多数语言适配器可低成本提取。
3. **未解析引用升级为一等实体**：新增 `NopCodeUnresolvedRef`（PENDING/RESOLVED/DROPPED + 候选列表），索引解析失败不留计数黑洞，支持后续增量重解析。
4. **数据流分析分两阶段**：先做**过程内**定义-使用链（索引期提取、持久化、可导出），**过程间**参数流作为查询期推导（沿调用边传递，不持久化）。理由：过程间流是过程内流的纯函数，持久化会造成双重事实源。
5. **所有新边继承置信度/来源双轨**：复用 `EdgeConfidence`（EXTRACTED/INFERRED/AMBIGUOUS，`EdgeConfidence.java:6`）与 `EdgeProvenance`（`EdgeProvenance.java:3`），与既有调用边/语义边口径一致。

---

## 二、背景与动机

对照 codegraph 边模型，nop-code 通用代码模型存在四类缺口（证据见 §五）：

| 缺口 | 影响 |
|------|------|
| OVERRIDES / INSTANTIATES / TYPE_OF 已入字典但**无生产者**；RETURNS / NAVIGATES 连字典项都没有 | 多态 dispatch 追踪、类型流分析、路由跳转图无法进行 |
| 符号缺 isExported / isAsync / typeParameters | 公共 API 面提取（PublicAPIDTO）、异步流识别、泛型层级分析受限 |
| 未解析引用只有 `unresolvedCalls` 计数（`ProjectStats.java:15`） | 解析失败不可审计、不可重试，调用图缺口无法定位 |
| 无数据流 | 影响分析止于"符号被谁调用"，回答不了"这个值从哪来" |

---

## 三、核心设计

### 3.1 边种类扩展（CodeUsage kind 字典）

`code/reference_kind` 字典 / `CodeUsageKind` 枚举现状与行动：

| kind | 现状 | 行动 | 源→目标 | 提取阶段 |
|------|------|------|--------|---------|
| `OVERRIDES` | 字典已有（值 90），无生产者 | **补生产者** | method → method | 符号解析后（需类型信息） |
| `TYPE_OF` | 字典已有（值 100），无生产者 | **补生产者** | symbol → type | AST 提取 |
| `INSTANTIATES` | 字典已有（值 110），无生产者 | **补生产者** | method/function → type | AST 提取 |
| `REFERENCES` | 字典已有（值 130） | 维持 | symbol → symbol | 已有生产路径 |
| `TESTED_BY` | 字典已有（值 120） | 维持（测试映射用例另行评估） | symbol → symbol | 框架/测试 SPI |
| `RETURNS` | **无** | **新增字典项 RETURNS=140 + 枚举项 + 生产者** | method → type | AST 提取 |
| `NAVIGATES` | **无** | **新增字典项 NAVIGATES=150 + 枚举项 + 生产者** | route/symbol → route | 框架 SPI（`IEntryPointPatternProvider` 同族扩展，归属待框架适配器） |

> 字典中 `TYPE_OF` 与 `TYPE_REFERENCE`（值 60 附近）当前共用 label「类型引用」（`nop-code.orm.xml:58,63`）——新增 kind 项时同步消歧 label。
> 字典/枚举缺口登记：ORM 字典 `code/relation_type`（`nop-code/model/nop-code.orm.xml:83-88`）只有 EXTENDS/IMPLEMENTS，而 `CodeRelationType` 枚举还有 MIXIN（`CodeRelationType.java:6-10`）——字典补 MIXIN 选项或显式裁定 MIXIN 无生产者，二选一在实现时落地，避免导出值落在字典外。

约束：
- **OVERRIDES 与 `CodeInheritance` 的分工**：EXTENDS/IMPLEMENTS 是类型级边（`CodeInheritance`），OVERRIDES 是成员级边（`CodeUsage`），不互相替代。
- **NAVIGATES 不在语言适配器硬编码**：与"框架适配不入核心"约束（`00-vision.md` 约束 9）一致，由框架模式 SPI 提供；无 SPI 注册时该 kind 无生产者，导出为空集合。
- **TYPE_OF/RETURNS 指向的 type 目标**：优先解析为符号 ID；解析不到外部类型时允许 `symbolId` 为空并登记 `NopCodeUnresolvedRef`（§3.3）。

### 3.2 符号属性扩展

`nop_code_symbol` 新增列（model-first：改 `nop-code/model/nop-code.orm.xml` 后 codegen）：

| 列 | 类型 | 语义 |
|----|------|------|
| `isExported` | BOOLEAN | 模块对外可见（export/public API 面） |
| `isAsync` | BOOLEAN | async/协程/Future 返回 |
| `typeParameters` | VARCHAR | 泛型参数原始串，如 `<T extends Comparable<T>>` |

- `CodeSymbol`（core 模型）与 `NopCodeSymbol` 实体同步增加字段。
- **SSOT 收敛**：现有 ORM 注释以 `extData.typeParameters`（及 `extData.overrides`）为存储契约（`nop-code.orm.xml:380-391` 附近）。`typeParameters` 升为一等列后，extData 中同名键降级为迁移期派生副本，full index 重建后移除——不保留双事实源。
- 各语言适配器按能力提取：Java = public + 模块导出判断；TS/JS = export 语句；Python/Go/Rust/C# 按各自导出规则。**适配器无法判定时留 null，不猜**（无信息的 null 优于错误信息）。

### 3.2b 调用边置信度持久化（前置补齐）

核心模型 `CodeMethodCall` 带 `confidence`（EdgeConfidence 枚举，`CodeMethodCall.java:7-19`），但 ORM 实体 `NopCodeCall`（`nop-code.orm.xml:564-576`）**未持久化** confidence——索引落库即丢失。本设计补 `nop_code_call.confidence` 列（VARCHAR(20)，可空），使调用边置信度可导出、可审计。

### 3.3 未解析引用（NopCodeUnresolvedRef）

新实体字段：

```
indexId, id, fromSymbolId(可空——文件级引用), referenceName, referenceKind,
line, column, candidates(JSON 数组：qualifiedName 候选列表),
status(PENDING | RESOLVED | DROPPED), resolvedTargetId(可空), attemptCount, lastAttemptAt
```

生命周期（伪代码）：

```
索引解析阶段：
  对每个解析失败的引用 → INSERT status=PENDING, candidates=[近邻同名词候选]
重解析阶段（增量索引末尾或显式查询触发）：
  for ref in PENDING (attemptCount < MAX_RETRY):
      候选集中若恰好 1 个同名词存在 → RESOLVED + resolvedTargetId（并补建对应 Usage 边）
      候选 >1 或 0 → attemptCount++；超限 → DROPPED
```

- `resolvedTargetId` 回填后**同步补建**对应 `NopCodeUsage`/`NopCodeCall` 边，保证图完整。**写入路径归属 `CodeIndexService`**（它是索引写路径的唯一所有者），重解析在其增量索引尾部触发，`nop-code-flow` 等消费方只读。
- DROPPED 不删除，保留审计轨迹；`unresolvedCalls` 计数改为由本表派生（PENDING+DROPPED 中 referenceKind=CALL 的数量）。已存在的旧索引在**下一次增量索引时回填**本表（首次迁移由 full index 重建覆盖），回填前查询侧按缺省 0 处理并在结果中标注 `refTablePopulated=false`。
- MAX_RETRY 默认 3（配置化）。

### 3.4 数据流分析（两阶段）

**阶段 1：过程内定义-使用链（索引期，持久化）**

新实体 `NopCodeDataFlow`：

```
indexId, id, enclosingSymbolId, varName,
defSiteKind(LITERAL | PARAMETER | FIELD | LOCAL),
defSymbolId(仅当定义点是已索引符号——字段/参数——时非空),
defLine, defColumn,
useSymbolId(仅当消费点解析到已索引符号时非空),
useLine, useColumn,
flowKind(ASSIGN | PARAMETER | RETURN | FIELD_ACCESS), provenance
```

- **局部变量不是符号**：过程内定义-使用链的节点锚点是 `varName + line/column`，不强求符号 ID；`defSymbolId/useSymbolId` 只在 AST 节点能解析到已索引符号（字段、参数、全局函数等）时填充。消费者不得假设两个端点都有符号 ID。

- 只在**单方法体**内提取（tree-sitter/JavaParser 均可低成本做到），按 `enclosingSymbolId` 建索引。
- 上限保护：单方法流记录数超阈值（默认 1000）截断并置 truncated 标记（与 `CodeRelationGraph` 的 truncation 惯例一致）。

**阶段 2：过程间参数流（查询期推导，不持久化）**

```
traceDataFlow(indexId, symbolId, direction, maxDepth):
  阶段1结果中 target=symbolId 的流 → 沿 enclosingSymbol 的 CALLS 出边
  → 对被调用方 PARAMETER 入口流递归展开（depth ≤ maxDepth）
```

- 结果为推导视图（`DataFlowTraceDTO`），**不落库**——它可由阶段 1 数据 + 调用边随时重算，持久化即成双重事实源。
- 归属 `nop-code-flow`（与 `FlowDetector` 同层），查询暴露按 `query-api-design.md` 归属策略挂 `NopCodeSymbol`。

### 3.5 与图投影的关系

新增边进入 `CodeRelationGraph` typed 边视图时沿用现有四族映射惯例（calls/inheritance/annotation/semantic → 新增 usage 族），`Edge.attrs.relationType` 填 usage kind；50 万边缓存上限（`CodeCacheManager.java:46`）不变。

---

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|------|---------|
| 为每种新边建独立实体/表 | 六种边同构（源/目标/位置/provenance），独立表×6 造成 ORM、DAO、BizModel、导出管线×6 的重复维护成本 |
| 新边扩入 `SemanticRelationType` | 语义边是启发式/LLM 产物；OVERRIDES 等是确定性 AST 事实，混入会污染置信度语义（semantic 边族已有独立置信度语义约定） |
| OVERRIDES 放 `CodeInheritance` | `CodeInheritance` 的 subTypeId/superTypeQualifiedName 是类型级建模（relationType 含 EXTENDS/IMPLEMENTS/MIXIN，`CodeRelationType.java:6-10`），成员级重写塞入需改语义，且 superTypeQualifiedName 无法表达"重写的是哪个方法" |
| 过程间参数流持久化 | 可由阶段 1 + 调用边重算，持久化违反单一事实源；且组合爆炸不可控 |
| 符号属性猜默认值（如 Java 非 public 一律 isExported=false） | 适配器无法可靠判定模块导出语义时，错误信息比无信息更有害 |
| 未解析引用仅作内存列表 | 集群无状态定位下查询期内存不可靠；且重解析需要跨索引会话的状态 |

---

## 五、证据锚点

| 事实 | 位置 |
|------|------|
| `code/reference_kind` 字典已含 OVERRIDES(90)/TYPE_OF(100)/INSTANTIATES(110)/TESTED_BY(120)/REFERENCES(130) | `nop-code/model/nop-code.orm.xml:53-70` |
| `CodeUsageKind` 枚举同步已含上述 kind | `nop-code-core/.../model/CodeUsageKind.java:6-20` |
| `NopCodeUsage` 已有 kind/provenance/metadata/enclosingSymbol 全套字段 | `nop-code/model/nop-code.orm.xml:489-563` |
| `NopCodeCall` 无 confidence 列（核心模型有、落库丢失） | `nop-code/model/nop-code.orm.xml:564-576` vs `nop-code-core/.../model/CodeMethodCall.java:7-19` |
| `ProjectStats` 仅 `unresolvedCalls` int 计数 | `nop-code-core/.../analyzer/ProjectStats.java:15` |
| `EdgeConfidence` EXTRACTED/INFERRED/AMBIGUOUS | `nop-code-core/.../semantic/EdgeConfidence.java:6-9` |
| `EdgeProvenance` AST_EXTRACTION/SYMBOL_SOLVER/HEURISTIC/FRAMEWORK_INFERENCE/MANUAL | `nop-code-core/.../model/EdgeProvenance.java:3-9` |
| `CodeRelationType` 含 EXTENDS/IMPLEMENTS/MIXIN | `nop-code-core/.../model/CodeRelationType.java:6-10` |
| ORM 实体全集 13 个（无 unresolved/dataflow 实体） | `nop-code/model/nop-code.orm.xml:126-1054` |
| 图缓存边上限 50 万 | `nop-code-service/.../impl/CodeCacheManager.java:46` |
| 框架适配不入核心约束 | `ai-dev/design/nop-code/00-vision.md` 约束 9 |

---

## 六、与已有设计的关系

| 主题 | 文档 | 关系 |
|------|------|------|
| 通用代码模型 | `01-architecture-baseline.md` | 本文档扩展其模型章节；实现后由其收编字段定义 |
| 边置信度模型 | `semantic-edge-design.md` | 新边复用 `EdgeConfidence/EdgeProvenance`，不进 semantic 族 |
| 流级分析 | `flow-analysis-design.md` | 数据流分析归 `nop-code-flow` 同层；`traceDataFlow` 是新查询不与其重叠 |
| 导出契约 | `index-export-design.md` | 本文档新增的实体/字段全部纳入导出 schema |
| 查询归属 | `query-api-design.md` | `traceDataFlow`、未解析引用查询的归属遵循其聚合根策略 |
