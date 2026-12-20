# nop 平台深度分析设计（Java 代码 + 框架知识统一图）

Status: draft
Roadmap: `ai-dev/backlog/deep-analysis-roadmap.md`
Related: `nop-code/design/ai-code-index-graphql-design.md`

## 1. 目标与非目标

目标：把 nop-code 现有的"语言级代码索引"升级为"语言级 + 平台模型级"的统一深度分析图，使以下问题可以用一条 GraphQL 查询回答：

- 这个页面上某个按钮的点击，最终读写哪些数据库表和字段？（全链路血缘）
- 修改这个 ORM 字段会影响哪些 view.xml / xbiz 方法 / flux 页面 / Java 调用方？（跨层影响分析）
- 这个 Base 模型被哪些 Delta 层覆盖？覆盖后行为差异在哪？（Delta 覆盖分析）
- 哪些模型/方法/页面没有被任何入口触达？（死模型）
- 哪些引用无法静态解析？（诚实信封：显式盲区，不宣称完整）

非目标：

- 不引入图数据库、MCP 或新的 RPC 面；一切经 GraphQL BizModel。
- 不重新实现 XDSL 解析——复用 XDef/`ResourceComponentManager` 现有加载管线。
- 不在第一版追求表达式级（XLang expression 内部）的数据流精度；先到"资源/符号引用"粒度，表达式级作为后续增量。

## 2. 分层架构

```
┌────────────────────────────────────────────────────┐
│  L4 图工作台 (nop-code-web, Flux 页面 + 图组件)      │
├────────────────────────────────────────────────────┤
│  L3 查询面 (GraphQL BizModel: NopCodeGraphBizModel  │
│     + 新增资源/跨层/缺口查询)                        │
├────────────────────────────────────────────────────┤
│  L2 分析服务层                                      │
│   ResourceDependencyIndexService  (WI1-3, 新增)     │
│   NopModelLanguageAdapter         (WI4, 新增)       │
│   FluxSemanticEdgeExtractor       (WI6, 新增)       │
│   OrmFieldLineageExtractor        (WI5, 新增)       │
│   GraphFingerprintService         (WI10, 新增)      │
│   (复用: CodeIndexService / CodeGraphService /     │
│    GraphMetricMaterializer / KnowledgeGapAnalyzer) │
├────────────────────────────────────────────────────┤
│  L1 底座 (全部复用，不修改)                          │
│   VirtualFileSystem / ResourceComponentManager /   │
│   ResourceDependencySet / XDef / DslJsonLoader /   │
│   nop-graph IGraph / ModuleManager                 │
└────────────────────────────────────────────────────┘
```

## 3. 数据模型

### 3.1 节点类型扩展

`CodeSymbol` 增加 kind 取值（沿用现有实体，不新建表）：

| kind | 来源 | 说明 |
|---|---|---|
| `resource` | VFS 路径 | 任何 XDSL 资源文件；属性含 deltaLayer、moduleId |
| `xdsl-view` | view.xml | 页面模型 |
| `xdsl-biz` | *.xbiz | 业务模型；方法为子节点 |
| `xdsl-meta` | *.xmeta | 实体元模型 |
| `orm-entity` / `orm-field` | app.orm.xml | 实体/字段，字段级血缘主体 |
| `flux-page` | flux.json / *.flux.yaml | Flux 页面 Schema |
| `xlib-tag` | *.xlib | 标签库标签 |
| `biz-method` | xbiz/Java BizModel | 统一的"业务方法"节点，Java `@BizMethod` 与 xbiz method 归一 |

### 3.2 新实体：NopResourceDependency

`nop-code.orm.xml` 新增（index-scoped：含 mandatory `indexId` + to-one `index`，
对齐全部既有 nop-code 实体的索引生命周期惯例——deleteIndex/exportIndex/增量均按 indexId 驱动；
"全仓图" = 单个 index 承载一次全仓索引运行的资源依赖。不启用租户（对齐 nop-code
模块全部既有实体的惯例；代码索引是租户无关的平台内部分析数据，曾试 `useTenant="true"`
在无租户上下文落库报 missing-tenant-id，2026-12-18 裁定移除））：

```
NopResourceDependency
  id, indexId, fromPath, toPath,
  edgeType, deltaLayer, layerPriority, moduleId, resolved(bool), heuristic(bool),
  extractorId, version, createTime, updateTime
```

- **唯一键** `indexId,fromPath,toPath,edgeType,deltaLayer`；toPath 列 NOT NULL。
- **多 Delta 层建模**：delta-override 语义为"每层一条边"，`layerPriority` 记录层序（优先级链 L001→L002→Base；层名匹配 `L\d+` 取数字，否则层名字典序，Base = 最大层序 + 1）；同一 (from,to) 多层覆盖时不合并、不只记最高层，统计时按层可拆分。
- **层归属推导规则**：加载产物是合并后模型，`ResourceComponentManager` 不暴露参与合并的层；归属由 `_delta/{layer}/` 路径前缀（DeltaResourceStore）+ 资源 `x:extends` 属性推导，见 §4.1。
- **加载失败边**：单模型加载抛异常时记 self-edge（toPath = fromPath 自身，resolved=false，extractorId=load-failure），遍历不中断。
- **资源级未解析归属（WI6 补充裁定）**：资源级边的未解析事实一律以边自身 resolved=false 承载，不写 NopCodeUnresolvedRef（该表仅符号级）——§4.3「ActionSchema action 名无法静态绑定的记 UnresolvedRef」按此口径执行。
- **未解析归属（WI1 范围裁定）**：`resolved=false` 的事实记入本实体行本身，不写 `NopCodeUnresolvedRef`（§3.3 的 UnresolvedRef 规则针对符号级引用，资源级边不适用）。
- **生命周期契约集成**（对齐 `docs-for-ai/03-modules/nop-code.md` 既有契约）：`deleteIndex` 的 12 实体清理清单加入本实体；`exportIndex` 集合白名单加入对应导出；边数上限采用 fail-fast 抛错（有意偏离既有提取器 WARN+截断惯例——静默截断会使"全仓图"失真）；增量失效挂接 `triggerIncrementalIndex`（指纹保存后 `rebuildEdgesForChangedPaths`），变更路径为 toPath 时须重建被删边 fromPath 资源的出边（反向依赖修复）；失败随事务回滚。
- **外部事实元数据**：`extData`（jsonContent，4096）承载外部 analysis store 导入的原始元数据（原始边类型、provenance、端点类型、formatVersion、sourceSystem、sourcePath、gapReason）。外部事实以独立 `external` 层写入（`deltaLayer=external`、`layerPriority=0` 哨兵、`moduleId=external/<sourceSystem>`），不参与平台 Delta 层序。节点身份、桥接、上限与格式契约见 `external-store-import-design.md`。

edgeType 字典（新增 `code/edge-type` 字典，orm.xml 内嵌 `<dict>` 块定义、经 nop-code-meta codegen 产出 yaml；字典 code 用 UPPER_SNAKE，如 `LOADER_REF`）：

| edgeType | 语义 | 提取时机 |
|---|---|---|
| `delta-override` | Delta 层覆盖 Base 模型 | ResourceComponentManager 解析归属 |
| `x-extends` | `x:extends="super"` 差量继承 | XDSL 加载 |
| `include` | XPL `c:include` 引用 | 模板解析 |
| `import` | xlib 等导入引用 | 模板解析 |
| `biz-ref` | view/flux 调用 `@BizQuery/@BizMethod` | NopModel adapter |
| `orm-ref` | xbiz/@BizLoader 触达 orm 实体/字段 | OrmFieldLineageExtractor |
| `loader-ref` | DslModelParser 等加载期显式加载 | 依赖集收集（仅路径，类型由提取器判定） |
| `module-depends` | app.module.yaml dependsOn | ModuleManager |
| `flow` | ActionSchema `action+args+then` 过程流（父→子 action） | Flux/view 边提取（WI6） |
| `x-gen-extends` | ~~开放项~~ 已裁定：并入 `x-extends`（编译期继承链与运行期差量继承统一记 `X_EXTENDS`） | XDSL 解析 |


### 3.3 与现有实体关系

- `CodeUsage` / `CodeMethodCall` 继续承载语言级引用；`biz-method` 节点把 Java 方法与 xbiz method 连接（同 FQN/同名归一，冲突记 unresolved）。
- 逐边 provenance：沿用 `NopCodeSemanticEdge` 的 `extractorId` + `provenance`（字典 `code/provenance`，枚举 AST_EXTRACTION/SYMBOL_SOLVER/HEURISTIC/FRAMEWORK_INFERENCE/MANUAL）字段，保证可追溯、可重放。

## 4. 关键流程

### 4.1 资源依赖索引（WI1–3）

```
遍历器（新增代码）：复用 `IResourceLoader.depthIterator(path, includeRoot, predicate)`
（既有用法见 `CodeIndexService.collectResourcesFromVfs`），suffix 过滤取
`ResourceComponentManager.getAllModelConfigs()` 注册集，
同时覆盖 Base 路径与 `_delta/{layer}/` 下同 suffix 路径：

for each resource:
  1. ResourceComponentManager.loadComponentModel(path) 加载；依赖事实
     已由模型缓存自身记录到条目依赖集（ResourceCacheEntry 以
     collectDependsTo 包裹加载），加载后经 getModelDepends(path) 读取
     （外层再包裹 collectDependsTo 拿不到内层集——不向外传播，实证见
     plan 2610 决策 2）。
  2. 依赖集只产出**路径集合**，不区分 edgeType —— x-extends/include/
     biz-ref 等边类型由各提取器（§4.2/§4.3）自行解析补齐。
  3. Delta 层归属：由 `_delta/{layer}/` 路径前缀 + `x:extends` 属性推导
     （合并产物不含层信息），生成 delta-override 边（每层一条 + layerPriority）。
  4. 写入 ORM；加载失败 → self-edge（resolved=false，诚实信封，不写 UnresolvedRef——见 §3.2 归属裁定）。
增量: FileFingerprint 复用；依赖集版本号驱动失效（现有 IResourceChangeChecker 语义）
```

要点：

- **加载即分析**：不写新解析器，模型加载器本身产出依赖事实；这保证与运行时行为一致（loader 怎么找文件，图就怎么连边）。
- **租户**：不启用租户（nop-code 全模块实体无租户惯例；§4.1 原逐租户落边表述不适用）。

### 4.2 nop-model 适配器（WI4）

现有 `ILanguageAdapter`（getLanguage/getFileAnalyzer/getFileExtensions/getExcludePatterns）与 `ICodeFileAnalyzer.analyze(filePath, sourceCode)` 管线是**源码文本驱动**的，没有"喂入已加载模型对象"的通道。因此新增独立的模型适配 SPI（不复用、不重载 `ILanguageAdapter` 名义）：

- 新接口 `INopModelAdapter`：输入 `IResource` + 已加载模型对象（XNode/OrmModel/Flux Schema），输出 `CodeSymbol` 树；注册方式参照 `LanguageAdapterRegistry` 新建 registry，按 DSL kind 路由。
- view.xml：页面 → 控件树（简化为页面级 + action 级）→ `biz-ref` 边
- xbiz：bizModel → 方法（`biz-method`）→ 参数/返回类型关联 orm 实体
- xmeta/orm：实体、字段；字段带全息属性（type/colName/label/code）
- ORM 字段血缘（WI5）：扫描 `@BizLoader` 属性路径与 xbiz method 的实体字段访问 → `orm-ref` 边（slot 级：entity.field）

### 4.3 Flux 边提取（WI6）

现有 `ISemanticEdgeExtractor.extract(SymbolTable, CallGraph)` 只产出符号表内 `CodeSemanticEdge`（sourceSymbolId/targetSymbolId + 枚举 relation），无法表达资源路径边（delta-override/x-extends/orm-ref 指向 resource/orm-field 节点）。因此新增独立扩展点 **`IResourceEdgeExtractor`**：

```
IResourceEdgeExtractor {
  List<ResourceEdgeFact> extract(IResource resource, XNode loadedModel);
}
```

返回领域 DTO `ResourceEdgeFact`（非 ORM 实体），避免 core 侧扩展点反向依赖 nop-code-dao；落库时转换为 `NopResourceDependency`。

- 输入：view.xml 编译产物 Flux JSON Schema（`flux-web.xlib` 输出）与 `*.flux.yaml` 覆盖。两者经 `DslJsonResourceLoader`/XDef JSON 管线加载。
- 提取规则：
  - `action` 名 → `biz-ref` 边到 `biz-method`；`args` 中实体字段路径 → `orm-ref` slot 边
  - `then` 嵌套 → 过程内控制流以 `flow` 边入图（不复用 `NopCodeFlow` 实体及其入口执行流语义）
  - 页面覆盖（`*.flux.yaml` override）→ `delta-override` 边
- ActionSchema 的 action 名无法静态绑定到方法的，记 UnresolvedRef（运行时动态分发的诚实披露）。

### 4.4 全链路查询与指纹（WI8–10）

- 路径查询：`IGraph` + `PathQueryExecutor`，边权：biz-ref=1、orm-ref=1、call=1、其余=2；k 最短路径，返回边序列与每跳 provenance。
- 影响分析：`ImpactPropagator`，传播方向反转即可（字段 → 读它的方法 → 暴露的 biz → 页面）。
- 指纹 manifest：全图节点/边排序哈希 + 各提取器版本 + 输入资源指纹列表，落为新增列（`NopCodeIndex` 现有列结构无 extData，需在 orm.xml 显式加列，走平台 codegen/迁移流程）。查询面暴露 `getGraphFingerprint`，使外部消费方（如 nop-app-kms 仓的锚点协议，其设计文档 §2.3 定义 absent/matched/stale 三态——外部仓引用，本仓内不可核验）能检测漂移。

### 4.5 缺口与诚实信封（WI11）

- `KnowledgeGapAnalyzer` 扩展三类缺口：unresolved 边（引用无法静态解析）、coverage gap（无入口触达的死模型）、precision gap（动态分发点，标注"此处血缘为近似"）。
- GraphQL 返回结构固定携带 `gaps` 字段；UI 与导出均不得省略。

## 5. 图工作台（WI12–15）

页面全部用 page.yaml/view.xml DSL + Flux 实现，放在 `nop-code-web`：

| 视图 | 数据源 | 对标 |
|---|---|---|
| 资源全景 | getResourceDeps 按模块/Delta 分组（有界分页） | Overview |
| 全链路血缘 | findTracePath(page→table) + 节点点击加载字段卡 | file-lineage / 字段全息卡 |
| Delta 覆盖矩阵 | getDeltaOverrides 二维表 | data coupling 矩阵 |
| 影响分析 | getImpactAnalysis | impact 面板 |
| 缺口看板 | UnresolvedRef + gap analyzer | honest-envelope 看板 |

前端图组件：引入 G6（或 Cytoscape，落地时二选一，封装为单一 Flux 组件避免扩散）；增量加载（展开节点懒查询），不一次性渲染全图。

**查询包络约束**：平台现有 `CodeRelationGraphLoader`/`exportGraph` 有文档化的截断契约（累计 50000 边、metric 10⁴ 行、社区 10000 节点守卫）。全仓资源图会超出该包络，因此本节新查询**不得复用现有 exportGraph 通道**：资源/血缘查询单独走按模块分区 + 有界分页出口（每页节点/边数硬上限 + 游标），WI12 的"复用 GraphQL 面"指复用 BizModel 机制而非复用截断契约。

## 6. 风险与开放问题

1. **加载即分析的完备性**：依赖集只覆盖"加载器实际读取"的资源；XLang 表达式内的字符串引用（如动态 biz 名）会漏。对策：表达式级字符串字面量启发式扫描作为补充提取器，产出的边标记 `heuristic=true`。
2. **规模**：全仓 VFS 加载建索引的耗时与内存。对策：增量管线复用 + 按模块分区索引；首版只索引被模块注册的 DSL 种类。
3. **biz-method 归一冲突**：Java 与 xbiz 同名方法歧义。对策：归一失败即记 unresolved，不猜测。
4. **表达式级数据流**（字段 A 赋给字段 B 的传递闭包）第一版不做， roadmap 中列为后续增量。

## 7. 里程碑映射

| Roadmap WI | 设计章节 |
|---|---|
| WI1–3 | §3.2, §4.1 |
| WI4–5 | §3.1, §4.2 |
| WI6 | §4.3 |
| WI7 | §4.2（xlib 边属 loader-ref/include） |
| WI8–11 | §4.4, §4.5 |
| WI12–15 | §5 |
| WI16–17 | 外部仓导入：`external-store-import-design.md`（analysis-store JSON → 本图节点/边映射；本档 §3.2 外部事实元数据列） |
| WI18 | §6 风险 1（表达式字面量启发式扫描） |


## 与触达账本的静态↔动态对拍（observability-analysis-fusion WI5，Plan 2644）

`DeadSurfaceBizModel`（`@BizModel("DevDeadSurface")`，nop-code-service `reconcile/` 包，admin）：
`reconcile(ledgerId, sessionId?, indexId?)` 将 WI3 全量触达账本 blob（dataSource=full）
⋈ 本图静态清单，输出三态——touched / untouched（零触达且入边 0）/ deadWithInbound
（零触达但入边 >0，死方法/死模型动态实证）+ unresolved 双通道（账本幽灵键、静态不可解析
名，各带 reason）+ 诚实信封（dataSource/captureWindow/ledgerId/joinMismatchRate，分母 0
时为 null）。joinKey 归一规则与入边计数规则（排除 self/LOADER_REF，BIZ_REF 才计 bizAction
入边）见 `DeadSurfaceStaticInventory` javadoc（代码级 SSOT）。采样 trace 不参与对拍
（语义纪律：未见≠没发生）。

 finding 导出契约（observability-analysis-fusion WI6，Plan 2645）：`DeadSurfaceBizModel.exportFinding(ledgerId, sessionId?, indexId?)`（admin）输出结构化 analysis finding——findingId 确定性（`dead-surface-<ledgerId>[#indexId]`，可复算对账）、type=`dead-surface-reconcile`、producer=`nop-entropy/dead-surface`、createdAt，payload 复用 reconcile 组装（states/unresolved/envelope 同源），诚实信封字段（captureWindow/dataSource=full/join 失配率）缺失显式抛 `nop.err.code.finding-envelope-missing`（不产无信封 finding）。序列化形态（JsonTool.stringify 可 round-trip）即「可导入 JSON 形态」的本仓验证口径；KMS 侧 analysis-finding 导入协议归 kms 仓 roadmap M3，本仓不实现。

