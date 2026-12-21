# 外部 analysis-store 导入设计（CodeGraph v2 JSON → 统一图）

**范围**：`nop-code-service` 的外部 store 导入器、`NopCodeIndex` 聚合根上的导入 mutation、`NopResourceDependency.extData` 与 `code/edge-type`/`code/symbol_kind` 字典项、外部节点符号与桥接报告、导入后的图指纹回写。
**状态**：active
**相关**：`deep-nop-analysis-design.md` §3.2/§7；`docs-for-ai/03-modules/nop-code.md`

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **输入契约是 fixture 派生契约**：真实 CodeGraph v2 producer 不可得，契约以仓内可执行样例钉死，并显式声明未对真实 producer 验证；producer 提供真实样例或规格时按 reopening trigger 一次性对齐。
2. **不静默丢弃**：节点、边、provenance、gap 全部映射；畸形、冲突、超限一律 fail-fast（`nop.err.code.import-format` 或既有上限错误码），零写入、旧状态不变。
3. **节点是一等事实**：全部 `nodes[]`（含孤立节点与桥接节点）以 `EXTERNAL_NODE` 符号写入合成 store 文件；桥接是显式检测并回报的跨系统身份重合，不是隐式碰撞。
4. **单一事实源**：单一 `extractorId`（`external-import-v1`）、单一幂等谓词、单一指纹公式（复用 `ResourceGraphBuilder`）。
5. **导入是原子有界事务**：删除、写入、节点替换、指纹回写同事务；超上限在写入前判定并回滚。

## 二、格式来源裁定

- **事实**：外部分析仓在本机仅暴露 `.idea`，没有可读的 CodeGraph v2 JSON 样例、producer 源码或格式规格；nop-code 的文档与夹具中也没有该格式的规格。唯一可执行的 v2 样例是 `nop-code/nop-code-service/src/test/resources/external-sample/external-graph.json`。
- **裁定**：输入契约按 **fixture 派生 v2 契约**钉死，owner 为本设计文档；样例中的 `nodes/edges/gaps` 形状是可执行契约。任何文档或测试名不得声称「已对真实 CodeGraph v2 验证」。
- **验证边界**：字段结构、必填、类型、长度、冲突与上限由导入器显式校验；真实 producer 兼容性未验证。
- **Reopening trigger**：当外部分析仓 owner 提供真实 CodeGraph v2 JSON 样例或格式规格时，重开本契约并一次性对齐：字段表、夹具、导入器校验与映射测试。
- **不交付 JSON Schema**：仓内 JSON 输入统一走 `JsonTool`，未见 JSON Schema 校验器；且真实格式未验证，先写 schema 会把猜测固化成契约。替代物 = 本档字段表 + 导入器显式结构校验 + 校验矩阵测试。producer 日后提供官方 JSON Schema 时作为 reopening trigger 的对齐输入，不替代仓内校验。

## 三、输入契约（CodeGraph v2，fixture-derived）

根必须是 JSON object。除下表字段外，各层未知字段被忽略（前向兼容），但必须通过已知字段的结构校验。

| 层级 | 字段 | 必填 | 类型 | 约束 |
|---|---|---|---|---|
| 顶层 | `sourceSystem` | 是 | string | 非空；归一后 ≤ 100（见 §4.5） |
| 顶层 | `formatVersion` | 否 | string | 存在时 major 必须为 2（`2` 或 `2.x`）；缺省 = implicit v2 + WARN |
| 顶层 | `generatedAt` | 否 | string | 接受但不持久化（非图事实） |
| 顶层 | `nodes` | 是 | array | 条目必须是 object |
| 顶层 | `edges` | 是 | array | 条目必须是 object |
| 顶层 | `gaps` | 否 | array | 存在时必须是 array，条目必须是 object |
| node | `id` | 是 | string | 非空；≤ 500（`fromPath`/`toPath` 列宽）；同 id 重复声明见 §5 |
| node | `type` | 是 | string | 非空；≤ 200；写入符号 `fieldType` |
| edge | `source` / `target` | 是 | string | 非空；≤ 500；必须是 `nodes[]` 已声明的 id |
| edge | `type` | 是 | string | 非空；规范化后 ≤ 30（见 §4.4） |
| edge | `provenance` | 否 | string | ≤ 100；缺省时 `extData.provenance` 为 null、`heuristic=false` |
| gap | `source` / `target` | 是 | string | 非空；≤ 500；**可以**未在 `nodes[]` 声明 |
| gap | `type` | 是 | string | 同 edge.type |
| gap | `reason` | 否 | string | ≤ 200；写入 `extData.gapReason` |

## 四、映射到统一图

### 4.1 节点 → `NopCodeSymbol`

- 每个 index 一个合成 `NopCodeFile`：`filePath = external://analysis`，`language = null`。
- 全部 `nodes[]`（含孤立节点与桥接节点）写为 `NopCodeSymbol`：`kind = EXTERNAL_NODE`（字典值 110）、`qualifiedName = node.id`、`fieldType = node.type`、`filePath = external://analysis`、`language = null`。载荷不携带真实语言时不填 language；来源由 `deltaLayer = external`、`extractorId` 与 `extData` 表达，language 不是来源标记。
- `name` = node id 最后一个非空路径段（按 `/` 切分）；空或 > 200（`symbolName` 列宽）→ fail-fast。
- id 确定性规则与 `NopCodeModelSymbolStore` 同一实现：`fileId = sha256(indexId:filePath)` 前 36 位；`symbolId = sha256(indexId:filePath:qualifiedName)` 前 36 位。重导入先按 `fileId` 删除旧符号再写，保证幂等。
- 节点详情查询按 `filePath = path OR qualifiedName = path` 精确匹配（不依赖 scheme 前缀），有界、按符号 id 去重；符号 map 含 `fieldType`，使外部节点类型可观测。路径图节点仍由边端点承载（`ResourceGraphBuilder` 语义不变），孤立节点不进路径图但进符号图，因此不被丢弃。

### 4.2 边 / gap → `NopResourceDependency`

| 列 | edge | gap |
|---|---|---|
| `indexId` | 入参 index | 同 |
| `fromPath` / `toPath` | `source` / `target` | 同 |
| `edgeType` | 规范化 type（见 §4.4，无前缀） | 同 |
| `deltaLayer` | `external` | 同 |
| `moduleId` | `external/<normalized sourceSystem>` | 同 |
| `layerPriority` | `0`（外部层哨兵；平台层序从 1 起，不参与平台 Delta 层序） | 同 |
| `resolved` | `true` | `false` |
| `heuristic` | provenance ∈ {HEURISTIC, INFERRED, APPROXIMATE}（大小写不敏感） | `false` |
| `extractorId` | `external-import-v1` | 同 |
| `version` | `1` | 同 |
| `extData` | §4.3 | §4.3 + `gapReason` |

不存在第二个 extractorId：gap 与 resolved 边同属一个导入事实族，只以 `resolved` 区分。

### 4.3 `extData` 载荷

JSON object，键固定：

| 键 | edge | gap |
|---|---|---|
| `edgeTypeRaw` | 原始 `type` | 原始 `type` |
| `provenance` | 原值或 null | null |
| `sourceType` | `nodes[source].type`（已声明） | 已声明则 type，否则 null |
| `targetType` | `nodes[target].type`（已声明） | 已声明则 type，否则 null |
| `formatVersion` | 生效值（原值或 `2-implicit`） | 同 |
| `sourceSystem` | 归一后的 sourceSystem | 同 |
| `sourcePath` | 实际读取的 VFS 路径（`resource.getPath()`） | 同 |
| `gapReason` | — | 原值或 null |

序列化长度（字符）> 4096（`jsonContent` domain precision）→ fail-fast。`extData` 是实体字段，随 model-first codegen 出现在标准 CRUD 面（生成的 `NopResourceDependencyInputBean/OutputBean` 与 `NopResourceDependency` BizModel）；专用图查询 DTO（`getGraphGaps`/`findTracePath`/`getResourceNodeDetail`）与 export 白名单不新增 `extData`。

### 4.4 edgeType 规范化

1. `toUpperCase(Locale.ROOT)`。
2. 非 `[A-Z0-9]` 字符归一为 `_`，折叠连续 `_`，去掉首尾 `_`。
3. 规范化后为空 → fail-fast；总长 > 30（列 precision）→ fail-fast，**绝不截断**。
4. 规范化结果命中平台原生 `code/edge-type` 码（`DELTA_OVERRIDE`、`X_EXTENDS`、`INCLUDE`、`IMPORT`、`BIZ_REF`、`ORM_REF`、`LOADER_REF`、`MODULE_DEPENDS`、`FLOW`）→ fail-fast（reason=`native-edge-type-collision`），**不静默并入平台类型**。外部来源由 `extractorId=external-import-v1` 与 `deltaLayer=external` 表达，不由 edgeType 前缀表达。
5. 原始 type 必须保存在 `extData.edgeTypeRaw`；同一次导入内一个规范化码对应 > 1 个不同原始 type → fail-fast（禁止静默合并）。
6. 不为具体外部 type 增补字典项（如 `PERFORM`/`CALL`）：未知 type 允许且必须 ≤ 30（前向兼容）；字典只列平台已知码与可展示标签，不承担校验。

### 4.5 moduleId / layerPriority

`sourceSystem` 归一：`/` 与非 `[A-Za-z0-9._-]` 字符 → `_`，归一后 ≤ 100。`moduleId = external/<normalized sourceSystem>`。**不调用 `resolveModuleId`**：其对非 `/` 起始路径（如 `external://...`）返回 null 是既有平台行为，不在本设计内修改；若复用会把外部事实全部塌缩进 `(root)` 分区。

### 4.6 formatVersion

- 缺省：implicit v2。`ExternalStoreImportResult.formatVersion = null`，`extData.formatVersion = 2-implicit`，WARN `nop.warn.code.external-import-format-version-absent`。
- 存在：必须是 string，且以 `.` 切分后的首段等于 `2`（`2`、`2.0`、`2.1` 合法；`1`、`3`、`02`、`2abc` 非法）→ 否则 fail-fast。
- 生效值写入每行 `extData` 与结果 DTO。

### 4.7 导入入口与结果 DTO

- 入口挂在 `NopCodeIndex` 聚合根上：`NopCodeIndex__importExternalStore(indexId, jsonPath)` 为 `@BizMutation @Auth(roles="admin")`，并在 `INopCodeIndexBiz` 接口上以 `@BizMutation` + `@Name` 声明（`I*Biz` 是服务实现层契约，BizModel 的 public 方法必须同步到接口）。
- 结果用 `@DataBean` DTO `ExternalStoreImportResult`（字段：`imported`、`gapEdges`、`isolatedNodes`、`dedupedEdges`、`bridgedNodes`、`bridgedNodeCount`、`formatVersion`、`sourceSystem`），放在 `nop-code-dao` 的 `dto` 包（与 `INopCodeIndexBiz` 同模块，对齐 `nop-ai-dao` 的 `ModelUsageSummary` 先例）。不使用 `Map<String,Object>`。
- 删除无 ORM 实体、无 xmeta 的伪 BizModel `NopCodeExternalStore` 及其 bean：每个 `@BizModel` 必须对应有 xmeta 的实体（聚合根），否则前端 GraphQL 页面报「未定义的对象」。

## 五、身份、桥接与孤立节点

- **身份**：node identity = `nodes[].id` 原样字符串（任意字符串，不要求 scheme），在单个 index 内是唯一全局命名空间，不重写。
- **`nodes[]` 的角色**：对 **edge** 端点是权威集（未声明 → fail-fast）；**gap 端点可以未声明**（gap 本身就是未解析事实）。同 id 重复声明且 type 不一致 → fail-fast；同 id 同 type 去重。
- **桥接检测**（写前、删旧外部符号之前执行）：同一 index 内的平台 id 来源 = 非 external `NopResourceDependency` 行的 `fromPath ∪ toPath`，加上 `NopCodeSymbol` 的 `filePath ∪ qualifiedName`，并排除本导入器自己的外部符号（`filePath = external://analysis`）。该过滤使结果与执行顺序无关（第二次导入不会把全部节点误判为桥接）。
- **桥接语义**：外部 node id 命中平台 id 集合即为桥接。平台行不被覆盖；桥接节点同样写外部符号（独立 fileId，不覆盖平台符号），外部 type 保留在符号 `fieldType`。结果在 `bridgedNodes[{nodeId, externalType, platformKinds}]`（有界 100 条，按 nodeId 排序）与 `bridgedNodeCount`（全量计数）中回报。`platformKinds` = 满足 `filePath = id OR qualifiedName = id` 且 `filePath ≠ external://analysis` 的符号 distinct `kind`（排序；无平台符号时为空列表）。相关边的 `extData.sourceType/targetType` 同样保留。
- **跨系统 type 词表不同**：不要求 type 相等，也不因 type 不同而失败；平台符号是该节点的平台表示，外部符号是同一路径的第二表示（kind 不同、file 不同）。失败只发生在：外部 `nodes[]` 同 id 不同 type、或同一次导入内 edgeType 规范化冲突。
- **孤立节点**：不被任何 edge 或 gap 引用的已声明节点计入 `isolatedNodes`；它仍写入符号图。

## 六、幂等、事务与上限

- **唯一幂等谓词**：`indexId = :indexId AND extractorId = 'external-import-v1'`（`NopResourceDependency`）；节点符号按合成 `fileId` 替换。删除、写入、节点替换、指纹回写在同一事务；失败全回滚，无部分行。
- **v1 作用域**：每个 index 只承载一个外部 store；第二次导入原子替换第一次（同谓词）。多 store 并存是显式 residual。
- **上限**：复用 `nop.code.resource-index.max-edges`（缺省 1000000）与 `nop.err.code.resource-edge-count-exceeded`。计数 = 去重后的 resolved 边 + gap 行；**写入前**判定（`total > limit` 失败）。字段非 private 可注入；测试经 `FieldAccessor` 设置上限，不新增生产 setter。

## 七、图指纹

只有一个实现：`ResourceGraphBuilder` 的指纹计算（全部 resolved 行按 `fromPath/toPath/edgeType/deltaLayer` 排序 sha256 + `extractorId:version` 聚合）。`ResourceDependencyIndexService` 与导入器都复用它，不保留第二份公式。

导入在同一事务内 flush 后按 index 全量 resolved 边重算，并回写 `NopCodeIndex.graphFingerprint/graphExtractors`；超上限或校验失败时旧指纹不变。节点符号不在边指纹载荷内：节点-only 导入不改变边指纹（显式 residual，不宣称指纹覆盖节点变化）。

## 八、校验矩阵

每条用例都断言：错误码 + 参数 + 零写入 + 旧行/旧指纹不变。除上限外错误码均为 `nop.err.code.import-format`（参数 `filePath`、`field`、`reason`）；`indexId` 缺失/不存在为 `nop.err.code.index-not-found`；超上限为 `nop.err.code.resource-edge-count-exceeded`。

| # | 用例 | 判定 |
|---|---|---|
| 1 | 文件不存在/不可读 | import-format（reason=file-not-found） |
| 2 | JSON 解析失败 | import-format（保留 cause） |
| 3 | 根非 object | import-format |
| 4 | `sourceSystem` 缺失/非 string/空/归一后 > 100 | import-format |
| 5 | `formatVersion` 非 string 或 major ≠ 2 | import-format |
| 6 | `nodes` 缺失/非 array/条目非 object | import-format |
| 7 | node 缺 `id` 或 `type` / 非 string / 空 | import-format |
| 8 | node id > 500 | import-format |
| 9 | node name 段空或 > 200 | import-format |
| 10 | 重复 node id 且 type 冲突（同 type 去重） | import-format |
| 11 | `edges` 缺失/非 array/条目非 object | import-format |
| 12 | edge 缺 `source`/`target`/`type` / 非 string / 空 | import-format |
| 13 | edge 端点未在 `nodes[]` 声明 | import-format |
| 14 | `provenance` 非 string 或 > 100 | import-format |
| 15 | edgeType 规范化后为空或 > 30 | import-format |
| 16 | 同一规范化 edgeType 对应多个原始 type | import-format |
| 17 | `gaps` 存在但非 array / 条目非 object | import-format |
| 18 | gap 缺 `source`/`target`/`type` / 非 string / 空 | import-format |
| 19 | `gapReason` 非 string 或 > 200 | import-format |
| 20 | gap 与 resolved 边同 5 列键 | import-format |
| 21 | 5 列键重复但载荷不同（同载荷去重） | import-format |
| 22 | `extData` 序列化 > 4096 | import-format |
| 23 | 边/gap 端点 id > 500 | import-format |
| 24 | `indexId` 缺失或 index 不存在 | index-not-found |
| 25 | 去重后 resolved + gap > maxEdges | resource-edge-count-exceeded |
| 26 | 规范化 edgeType 命中平台原生 `code/edge-type` 码 | import-format（reason=native-edge-type-collision） |

gap 端点未声明是合法情形，不得报错。

## 九、已知限制与 residual

- **未对真实 producer 验证**：契约来自 fixture；真实 CodeGraph v2 样例/规格出现时按 reopening trigger 对齐。
- **单 store**：一个 index 只承载一个外部 store；多 store 需要按 `sourceSystem` 命名空间化节点身份与删除谓词，属独立增量。
- **无增量导入**：每次全量原子替换。
- **节点-only 导入不改变边指纹**：边指纹载荷不含节点符号。
- **extData 消费面**：只随标准 CRUD 实体面可见；专用图查询 DTO 与 export 白名单不暴露。
- **type 直映射**：首版是外部 type → 边类型/符号类型的直映射，不做真实源语言语义（段落/字段级）映射。
- **外部分区粒度**：当前唯一外部分区是 `external/<sourceSystem>`，不按 program 细分。

## 十、拒绝了什么

| 拒绝的方案 | 理由 |
|---|---|
| 交付 JSON Schema | 仓内无运行时校验器；真实格式未验证会把猜测固化 |
| 畸形条目跳过、gaps 非数组忽略 | 违反 honest-envelope 与 no-silent-no-op；缺失事实必须显式失败 |
| gap 使用第二个 extractorId | 同一外部事实族被拆成两个聚合口径；`resolved` 已足够区分 |
| 复用 `resolveModuleId` | 对非 VFS 路径返回 null，外部事实全塌进 `(root)` |
| 规范化冲突时合并 edgeType | 静默合并丢失原始 type；改为保留 raw + fail-fast |
| 只以边端点物化节点 | 孤立节点被丢弃；节点必须是独立事实 |
| 桥接按隐式碰撞处理 | 平台符号可能被覆盖且不可观测；改为显式检测、平台行不改、结果回报 |
| 截断超长 edgeType / 超上限 | 静默截断使图失真；一律 fail-fast |

## 十一、与已有设计的关系

- `deep-nop-analysis-design.md` §3.2：`NopResourceDependency` 承载资源级依赖事实；本设计在其上增加 `extData` 外部元数据与 `external` 层用途，不改变平台映射语义。
- `deep-nop-analysis-design.md` §7：外部仓导入的详细设计由本档拥有。
- `docs-for-ai/03-modules/nop-code.md`：平台使用面摘要，与本档冲突时以本档为设计权威、以 owner doc 为使用规范。
