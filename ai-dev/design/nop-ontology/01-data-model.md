# nop-ontology 数据模型设计（数据库设计）

**日期**：2026-09-13（v2，更新于 2026-09-13：定义面改为入库，支撑实体定义设计器）
**范围**：`nop-ontology` 模块（新建）自身持久化模型——定义面 + 动能面 + 本体原语到存储的映射契约 + 与 nop-metadata 的数据边界
**状态**：active（M0/WI1 交付物）
**灵感来源**：Palantir Foundry Ontology（object/link/action/interface 原语 + Ontology Manager 的 save→review→publish→restore 定义治理 + OMS 单一事实源）；nop-dyn 的运行时定义先例；nop-metadata MetaModule 不可变版本快照先例

---

## 一、设计结论

1. **定义面入库，且数据库是唯一权威**：ObjectType/Property/LinkType/ActionType/Function/Interface 的定义存于 `NopOnt*` 定义表（设计器草稿态），发布时生成**不可变版本快照**（`NopOntDefinitionVersion`）。运行时注册表服务的永远是"最后发布的版本"。
2. **ontology.xdef 是通道，不是事实源**：两个方向——①发布时**物化** xdef/orm 片段/xmeta/xbiz 工件落 `_vfs`（可再生的生成物，接既有热更新管线，Hard Stop 规则适用）；②**导入**：代码优先团队以 xdef 文件 + git 维护定义，批量导入写回定义表草稿。文件与 DB 不双活，方向单一。
3. **对象实例存储不在本体库，且统一经 ORM 实体访问**：NopORM 的模型不变式是"实体 = 物理表设计 + 关联语义标注"——任一物理表都有对应的 ORM 模型，任一 ORM 模型本质上都对应一个物理表设计（外部表以 querySpace 路由的 ORM 实体形态存在，SQL 视图以 sqlText 列的实体形态存在，聚合口径以计算属性/关联形态存在）。因此**不设独立的"逻辑表"概念**：对象实例的三条绑定路径（generate/bind/federate）全部归一到"对象类型 ↔ 一个 ORM 实体"，运行时（ObjectSet/searchAround/动作）只面向 ORM 实体，不建统一对象大表。
4. **链接两态物化**：同源链接在发布物化期变为 ORM 关系（外键/连接表）；跨源链接在运行期落 `NopOntLinkEdge` 边表。
5. **动作是唯一受控写入通道**：所有对本体对象的状态变更产生动作留痕（提交校验快照、对象级变更明细、审批状态、撤销链），AI 与人共用同一通道。
6. **实体定义设计器（Palantir Ontology Manager 等价）构建在定义表之上**：定义表 CRUD（CrudBizModel 自动暴露）+ 草稿 vs 已发布版本的 diff + 发布审批 + 回滚，前端由 xmeta 驱动页面 + 定制视图（roadmap M5）。

## 二、背景与动机

| 痛点 | 表现 |
|---|---|
| 业务本体无一等模型 | 对象/链接/动作散落在 orm/xbiz/Java 中，实施与业务人员无法参与定义 |
| 定义无运行时治理 | 修改定义 = 改文件 + 部署；无草稿、审查、发布、回滚的产品化流程（Palantir 的 save→review→restore 全部缺位） |
| 行为不受控 | 动作无统一参数 schema、提交校验、审批、留痕、撤销 |
| 跨源关联不可表达 | 外键无法跨库 |
| AI 写入无治理边界 | LLM 无受控入口、无变更留痕、无建议-确认状态机 |

v1 曾裁定"定义面不入库（纯 xdef 文件）"，被产品需求否决：**实体定义设计器（Palantir Ontology Manager 等价）是本模块的核心目标**，纯文件定义无法支撑多用户运行时编辑、草稿-审查-发布流程与回滚。v2 修正为"DB 唯一权威 + xdef 双向通道"。

与 nop-metadata 双源错误的本质区别：nop-metadata 中模型文件与 DB 定义行**同时是活的事实源**且互不同步（双树税的根源）；本设计中定义只有一个权威（DB 已发布版本），文件要么是导入源（进 DB 前需审查），要么是发布产物（从 DB 可再生），**方向永不逆反**。

## 三、核心设计

### 3.1 权威模型与数据流

```mermaid
flowchart TB
    DESIGNER[实体定义设计器 UI] -->|草稿 CRUD| DEFTB[定义表 NopOnt*（草稿态）]
    XDEFIMP[ontology.xdef 导入<br/>代码优先团队 git 流] -->|校验后写草稿| DEFTB
    DEFTB -->|发布：校验 + 快照| VER[NopOntDefinitionVersion<br/>不可变全量快照]
    VER -->|物化| ART[xdef / orm 片段 / xmeta / xbiz<br/>落 _vfs（可再生工件）]
    ART -->|热更新| REG[运行时注册表（内存）<br/>最后发布版本]
    VER -.->|回滚：历史快照回写草稿| DEFTB
    REG --> CONS[消费面：GraphQL / MCP / OAG / AI]
    ACT[动作调用] --> KIN[动能面：ActionLog / ObjectRef / LinkEdge]
```

关键规则：

- 注册表只服务已发布版本；草稿对运行时不可见；
- 工件（`_vfs` 中的 xdef/orm/xmeta/xbiz）从版本快照可再生，禁止手改；
- 回滚 = 取历史版本快照回写定义表草稿 → 走一次新发布（版本号递增，不覆盖历史）。

### 3.2 实体总览（11 张表）

| 面 | 实体 | 表名 | 职责 |
|---|---|---|---|
| 定义面 | NopOntObjectType | nop_ont_object_type | 对象类型（apiName、主键属性、绑定、成熟度） |
| 定义面 | NopOntProperty | nop_ont_property | 属性（类型/约束/派生表达式/物理列映射） |
| 定义面 | NopOntLinkType | nop_ont_link_type | 链接类型（基数、双向 apiName、物化方式） |
| 定义面 | NopOntActionType | nop_ont_action_type | 动作类型（参数 schema、提交校验、审批、副作用、实现绑定） |
| 定义面 | NopOntInterfaceDef | nop_ont_interface_def | 接口（属性投影契约） |
| 定义面 | NopOntInterfaceImpl | nop_ont_interface_impl | 接口实现关联（对象类型 ↔ 接口） |
| 定义面 | NopOntFunctionDef | nop_ont_function_def | 函数注册（实现引用、签名、是否暴露 AI） |
| 定义面 | NopOntDefinitionVersion | nop_ont_definition_version | 发布版本（不可变全量快照、回滚锚点） |
| 动能面 | NopOntActionLog | nop_ont_action_log | 动作执行留痕 |
| 动能面 | NopOntActionObjectRef | nop_ont_action_object_ref | 动作对象变更明细 |
| 动能面 | NopOntLinkEdge | nop_ont_link_edge | 跨源链接边 |

### 3.3 本体原语 → 落地形态映射契约

| 本体原语 | 设计器定义于 | 发布物化 | 实例存储 | 本体库涉及 |
|---|---|---|---|---|
| ObjectType | NopOntObjectType | xdef + orm 实体（generate）/绑定引用（bind/federate） | 绑定存储 | 定义表 |
| Property | NopOntProperty | 列生成 / 字段映射 | 绑定存储 | 定义表 |
| LinkType（同源 1-1、1-N） | NopOntLinkType | ORM to-one/to-many（外键） | 绑定存储 | 定义表 |
| LinkType（同源 M-N） | NopOntLinkType | ORM 连接表 | 绑定存储 | 定义表 |
| LinkType（跨源） | NopOntLinkType（materialization=EDGE） | 无工件 | — | 定义表 + **NopOntLinkEdge** |
| ActionType | NopOntActionType | xbiz 动作骨架 + 校验器 | — | 定义表 + **NopOntActionLog/ObjectRef** |
| Function | NopOntFunctionDef | service 方法注册 | — | 定义表 |
| Interface | NopOntInterfaceDef + Impl | 实现类型投影（codegen 期） | — | 定义表 |
| Submission criteria | NopOntActionType.criteriaConfig | 校验器 | 快照入动作留痕 | 定义表 + ActionLog |
| ObjectSet 查询 | 运行时 API | — | EQL/QueryBean + 联邦聚合执行器 | 否 |
| Maturity | 各定义表 maturity 列 | xdef 属性 | 内存注册表 | 定义表 |
| 版本/回滚 | NopOntDefinitionVersion | xdef 工件随版本再生 | — | 版本表 |

#### 3.3.1 三条绑定路径：统一归一到 ORM 实体

三条路径的差别仅在**定义如何变成 ORM 实体**（生成 / 引用已有 / 从外部 schema 同步）；一旦绑定完成，运行时（ObjectSet/searchAround/动作）面向的都是 ORM 实体，不再感知路径差异。

| 路径 | 对象实例存于 | ORM 实体形态 | 主键约定 | 链接落地 | 适用场景 |
|---|---|---|---|---|---|
| generate | codegen 生成的物理表 | 发布物化生成 ORM 实体（orm 片段进管线建表） | 本体声明的 primaryKey property → 生成列 | 同源：ORM 关系；跨源：边表 | 绿地新业务对象 |
| bind | 已有物理表 | 引用已有 ORM 实体（字段缺失走实体级 Delta 扩展或放弃声明） | 绑定声明的 primaryKey property → 已有列 | 同字段映射；跨源：边表 | 存量系统本体化 |
| federate | 外部数据源 | 外部表同步为 querySpace 路由的 ORM 实体（沿用 `syncExternalTables` 模式），本体绑定该实体 | 外部表主键（字符串化引用） | 全部走边表（跨查询空间） | 数仓/外部系统接入，聚合复用联邦执行器 |

**统一性推论（"逻辑表"概念冗余的裁定依据，2026-09-14）**：NopORM 的不变式是"实体 = 物理表设计 + 关联语义标注"——任一物理表都有对应的 ORM 模型，任一 ORM 模型本质上都对应一个物理表设计（外部表 = querySpace 路由实体、SQL 视图 = sqlText 列实体、聚合口径 = 计算属性/关联）。因此独立的"逻辑表"概念（nop-metadata 的 NopMetaTable 分支）没有存在必要：它重复了 ORM 已统一的能力，并制造了双资产树。本体层只认"对象类型 ↔ ORM 实体"一种绑定。

对象引用的统一形态：`(objectTypeApiName, objectId)`——治理面（nop-metadata 的 TagLabel/质量/血缘）与 AI 上下文包均使用该二元组，不感知底层绑定路径。

### 3.4 定义面实体规格

通用约定（与 nop-metadata 现行约定一致）：PK 统一 `string(32)` + `tagSet="seq"`；每实体自动追加审计字段 `version / createdBy / createTime / updatedBy / updateTime / remark`；扩展配置统一 `extConfig`（`domain="json-4000"`）；所有实体经 CrudBizModel 自动暴露 GraphQL CRUD；实体前缀 `NopOnt*`、表前缀 `nop_ont_*`、Java 包 `io.nop.ontology`。

#### 3.4.1 NopOntObjectType（对象类型，表 `nop_ont_object_type`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| objectTypeId | string(32) | PK, tagSet=seq | 主键 |
| apiName | string(200) | UK, mandatory | 本体内唯一，如 `PurchaseOrder` |
| displayName | string(200) | tagSet=disp | 显示名 |
| description | string(1000) | | |
| primaryKeyPropertyId | string(32) | FK → NopOntProperty | 主键属性；发布校验必填（草稿中可空） |
| bindingKind | string(20) | mandatory, ext:dict=`ont/binding-kind` | `GENERATE` / `BIND` / `FEDERATE` |
| bindingConfig | string | domain=json-4000 | GENERATE: `{moduleName, tableName?}`；BIND: `{ormEntityName}`；FEDERATE: `{dataSourceId, schemaName, tableName}` |
| maturity | string(20) | mandatory, ext:dict=`ont/maturity` | `EXPERIMENTAL` / `ACTIVE` / `DEPRECATED` |
| publishedVersionId | string(32) | FK → NopOntDefinitionVersion, nullable | 最近发布版本；null = 从未发布（运行时不可见） |
| extConfig | string | domain=json-4000 | |

#### 3.4.2 NopOntProperty（属性，表 `nop_ont_property`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| propertyId | string(32) | PK, tagSet=seq | |
| objectTypeId | string(32) | FK → NopOntObjectType, mandatory, IX | 所属对象类型 |
| apiName | string(200) | mandatory, UK(objectTypeId, apiName) | |
| displayName | string(200) | tagSet=disp | |
| description | string(1000) | | |
| stdDataType | string(30) | mandatory | ORM 标准数据类型名（STRING/INT/DATE…，字符串引用不建 Java 依赖） |
| requiredFlag | byte(TINYINT) | domain=boolFlag | 必填 |
| arrayFlag | byte(TINYINT) | domain=boolFlag | 多值（数组）属性 |
| constraintsJson | string | domain=json-4000 | 约束：`{pattern, minValue, maxValue, enumValues}`（受控词表） |
| computedExpr | string(1000) | nullable | 派生属性表达式（DQL/orm computes 语义）；非空则非物理列 |
| columnMapping | string(200) | nullable | bind/federate 物理列名；generate 留空按 apiName 生成 |
| publishedVersionId | string(32) | FK, nullable | 最近发布版本 |
| extConfig | string | domain=json-4000 | |

#### 3.4.3 NopOntLinkType（链接类型，表 `nop_ont_link_type`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| linkTypeId | string(32) | PK, tagSet=seq | |
| apiName | string(200) | UK, mandatory | |
| displayName | string(200) | tagSet=disp | |
| sourceObjectTypeId | string(32) | FK → NopOntObjectType, mandatory | 源端类型 |
| targetObjectTypeId | string(32) | FK → NopOntObjectType, mandatory | 目标端类型 |
| sourceApiName | string(200) | mandatory | 源端遍历名（正向），如 `orders` |
| targetApiName | string(200) | mandatory | 目标端遍历名（反向），如 `customer`——Palantir 双向链接语义 |
| cardinality | string(20) | mandatory, ext:dict=`ont/link-cardinality` | `ONE_TO_ONE` / `ONE_TO_MANY` / `MANY_TO_MANY` |
| materialization | string(20) | mandatory, ext:dict=`ont/link-materialization` | `FK` / `JOIN_TABLE` / `EDGE`；跨查询空间强制 `EDGE`（发布校验） |
| joinConfig | string | domain=json-4000 | FK: `{sourcePropertyId, targetPropertyId}`；JOIN_TABLE: `{joinTableName, sourceColumnName, targetColumnName}`；EDGE: `{}` |
| description | string(1000) | | |
| maturity | string(20) | ext:dict=`ont/maturity` | |
| publishedVersionId | string(32) | FK, nullable | |
| extConfig | string | domain=json-4000 | |

#### 3.4.4 NopOntActionType（动作类型，表 `nop_ont_action_type`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| actionTypeId | string(32) | PK, tagSet=seq | |
| apiName | string(200) | UK, mandatory | 如 `transferOwnership` |
| displayName | string(200) | tagSet=disp | |
| description | string(1000) | | |
| primaryObjectTypeId | string(32) | FK → NopOntObjectType, mandatory | 主对象类型 |
| paramsSchema | string | domain=json-4000 | 参数 JSON Schema |
| criteriaConfig | string | domain=json-4000 | 提交校验（submission criteria）规则集：`[{criterion, expr, message}]` |
| approvalRequired | byte(TINYINT) | domain=boolFlag | 是否需审批（走 use-approval 工作流） |
| isUndoable | byte(TINYINT) | domain=boolFlag | 是否声明支持撤销 |
| undoActionApiName | string(200) | nullable | 撤销语义动作；isUndoable=1 时发布校验必填 |
| sideEffectsJson | string | domain=json-4000 | 副作用声明 `[{type: NOTIFICATION/WEBHOOK/EVENT, config}]` |
| implRef | string(300) | nullable | 实现绑定 `bizObjName/actionName`；generate 路径由物化生成骨架，也可挂已有实现 |
| maturity | string(20) | ext:dict=`ont/maturity` | |
| publishedVersionId | string(32) | FK, nullable | |
| extConfig | string | domain=json-4000 | |

#### 3.4.5 NopOntInterfaceDef / NopOntInterfaceImpl（接口，表 `nop_ont_interface_def` / `nop_ont_interface_impl`）

NopOntInterfaceDef：`interfaceId`(PK seq)、`apiName`(UK)、`displayName`(disp)、`description`、`propertiesJson`(json-4000，接口期望的属性契约 `[{apiName, stdDataType, requiredFlag}]`)、`maturity`、`publishedVersionId`、`extConfig`。

NopOntInterfaceImpl：`implId`(PK seq)、`interfaceId`(FK, mandatory)、`objectTypeId`(FK, mandatory)、`UK(interfaceId, objectTypeId)`、`publishedVersionId`、`extConfig`。接口级查询/动作按实现投影展开（codegen 期，WI20）。

#### 3.4.6 NopOntFunctionDef（函数，表 `nop_ont_function_def`）

`functionId`(PK seq)、`apiName`(UK)、`displayName`(disp)、`description`、`implRef`(string(300)，`bizObjName/actionName`)、`paramsSchema`(json-4000)、`returnType`(string(100))、`exposedToAi`(boolFlag，是否进入 LLM 工具白名单)、`maturity`、`publishedVersionId`、`extConfig`。

#### 3.4.7 NopOntDefinitionVersion（发布版本，表 `nop_ont_definition_version`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| versionId | string(32) | PK, tagSet=seq | |
| versionNo | long | mandatory, UK | 单调递增；发布后整行不可变 |
| manifestJson | string | domain=longtext | **全量定义快照**（对象/属性/链接/动作/接口/实现/函数 + 绑定配置），发布时一次性写入 |
| changeSummary | string(1000) | | 发布说明 |
| rollbackOfVersionId | string(32) | FK self, nullable | 由哪个历史版本回滚再发布 |
| publishedBy | string(50) | | 发布人 |
| publishedAt | timestamp | | 发布时间 |
| approveStatus / approvedBy / approvedAt | | nullable | 发布审批（可配置启用 use-approval） |
| extConfig | string | domain=json-4000 | |

发布校验清单（校验不过不产生版本）：apiName 全局无冲突；每个对象类型主键属性已声明；链接物化配置完备（FK/JOIN_TABLE 的属性存在、跨查询空间强制 EDGE）；动作 undo 声明自洽；DEPRECATED 类型不被 ACTIVE 类型新引用。

### 3.5 动能面实体规格

#### 3.5.1 NopOntActionLog（动作执行日志，表 `nop_ont_action_log`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| actionLogId | string(32) | PK, tagSet=seq | |
| actionApiName | string(200) | mandatory, IX | 引用 NopOntActionType.apiName（字符串引用，动作运行时不 FK 定义表） |
| objectTypeApiName | string(200) | mandatory, IX | 主对象类型 apiName |
| paramsJson | string | domain=json-4000 | 动作参数（按 paramsSchema 校验后存档） |
| criteriaResultJson | string | domain=json-4000 | 提交校验快照 `[{criterion, passed, message}]` |
| status | string(30) | mandatory, ext:dict=`ont/action-status` | 状态机见下 |
| isUndoable | byte(TINYINT) | domain=boolFlag | |
| undoOfActionLogId | string(32) | FK self, IX | 撤销动作指向被撤销动作；被撤销记录不改状态（变更记录不可变） |
| errorText | string(1000) | | 失败说明 |
| executedBy | string(50) | | 执行者（AI 场景必须带模型标识） |
| executedAt | timestamp | | |
| approveStatus / approvedBy / approvedAt | | nullable | use-approval（approvalRequired=1 时） |
| extConfig | string | domain=json-4000 | 副作用执行结果等 |

状态机：`VALIDATION_FAILED`（终态）/ `PENDING_APPROVAL` →（批准）`EXECUTING` /（拒绝）`CANCELLED`（终态）；免审批动作校验通过直接 `EXECUTING`；`EXECUTING` → `EXECUTED`（终态）或 `EXECUTE_FAILED`（终态）；`EXECUTED` →（撤销动作成功）`UNDONE`（终态）。

#### 3.5.2 NopOntActionObjectRef（动作对象变更明细，表 `nop_ont_action_object_ref`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| refId | string(32) | PK, tagSet=seq | |
| actionLogId | string(32) | FK → NopOntActionLog, mandatory, IX | |
| objectTypeApiName | string(200) | mandatory | 被触及对象类型（动作可触及多对象） |
| objectId | string(64) | mandatory, IX(objectTypeApiName, objectId) | 对象主键值（字符串化） |
| changeType | string(20) | mandatory, ext:dict=`ont/action-change-type` | `OBJECT_CREATE` / `OBJECT_DELETE` / `PROPERTY_SET` / `LINK_ADD` / `LINK_REMOVE` / `INVOKE` |
| changesJson | string | domain=json-4000 | `PROPERTY_SET`: `[{property, oldValue, newValue}]`；`LINK_*`: 对端 `{objectType, objectId}` |

#### 3.5.3 NopOntLinkEdge（跨源链接边，表 `nop_ont_link_edge`）

仅承载 materialization=EDGE 的链接（两端不同查询空间）。同源链接由物化产物承载，避免同一事实双写。

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| edgeId | string(32) | PK, tagSet=seq | |
| linkTypeApiName | string(200) | mandatory, UK 部分 | 引用 NopOntLinkType.apiName |
| sourceObjectType / sourceObjectId | string(200)/string(64) | mandatory, UK 部分, IX | 源端 |
| targetObjectType / targetObjectId | string(200)/string(64) | mandatory, UK 部分, IX | 目标端 |
| provenance | string(20) | mandatory, ext:dict=`ont/link-provenance` | `DECLARED` / `IMPORTED` / `DERIVED` |
| status | string(20) | mandatory, ext:dict=`ont/link-edge-status` | `ACTIVE` / `INACTIVE` |
| reason | string(1000) | | DERIVED 边必须记录推导依据（规则 id 或 AI 模型/prompt 版本） |
| approveStatus / approvedBy / approvedAt | | nullable | DERIVED 边默认 UNSUBMITTED，确认 APPROVED 才视为可信 |
| extConfig | string | domain=json-4000 | |

UK：`(linkTypeApiName, sourceObjectType, sourceObjectId, targetObjectType, targetObjectId)`；IX：`(sourceObjectType, sourceObjectId)`、`(targetObjectType, targetObjectId)`。

**AI 治理约定**：AI 推导边以 `provenance=DERIVED` + `approveStatus=UNSUBMITTED` 进入，人工确认后才可信；AI 无直接写 `ACTIVE/DECLARED` 边的通道。

### 3.6 xdef 双向通道契约

- **发布物化（DB → 文件）**：发布成功后按版本快照生成 `ontology.xdef`（本体声明）与 generate 路径的 orm 片段/xmeta/xbiz 骨架，写入 `_vfs` 对应模块/delta 目录；工件从快照可再生，**禁止手改**（Hard Stop）；热更新由既有模型加载管线承接。
- **导入（文件 → DB）**：代码优先团队以 xdef + git 为作者端；导入动作 = 解析校验 → 覆盖写定义表**草稿** → 人工审查 → 发布产生新版本。导入不绕过发布校验。
- **跨环境提升**：导出版本快照（JSON manifest）→ 目标环境导入 → 审查发布（Palantir export/import 语义）。

### 3.7 字典定义（orm `<dicts>` 段）

| dict name | 取值 |
|---|---|
| `ont/binding-kind` | `GENERATE` / `BIND` / `FEDERATE` |
| `ont/maturity` | `EXPERIMENTAL` / `ACTIVE` / `DEPRECATED` |
| `ont/link-cardinality` | `ONE_TO_ONE` / `ONE_TO_MANY` / `MANY_TO_MANY` |
| `ont/link-materialization` | `FK` / `JOIN_TABLE` / `EDGE` |
| `ont/action-status` | `VALIDATION_FAILED` / `PENDING_APPROVAL` / `EXECUTING` / `EXECUTED` / `EXECUTE_FAILED` / `CANCELLED` / `UNDONE` |
| `ont/action-change-type` | `OBJECT_CREATE` / `OBJECT_DELETE` / `PROPERTY_SET` / `LINK_ADD` / `LINK_REMOVE` / `INVOKE` |
| `ont/link-provenance` | `DECLARED` / `IMPORTED` / `DERIVED` |
| `ont/link-edge-status` | `ACTIVE` / `INACTIVE` |

### 3.8 模块结构（Maven 布局，镜像 nop-metadata 惯例）

```
nop-ontology/
├── model/nop-ontology.orm.xml        # 本模块 11 实体 + 字典（本设计）
├── nop-ontology-api/                  # 对外 API（注册表/ObjectSet/动作 SPI）
├── nop-ontology-core/                 # 领域模型（apiName 解析、对象引用、发布校验器）
├── nop-ontology-codegen/              # 发布物化模板（xdef/orm/xmeta/xbiz 生成）
├── nop-ontology-dao/                  # codegen 生成 DAO 实体
├── nop-ontology-meta/                 # codegen 生成元数据（_templates）
├── nop-ontology-service/              # BizModel：定义 CRUD、发布/回滚、动作执行器、注册表、边表
└── nop-ontology-web/                  # 实体定义设计器页面（M5）
```

依赖方向：`nop-ontology` 不依赖 `nop-metadata` 的 Java 类型（federate 绑定以数据源注册 id/名称字符串引用）；`nop-metadata` 后续依赖 `nop-ontology-api`（资产身份解析）。

### 3.9 审批、审计与事件约定

- **发布审批**：`NopOntDefinitionVersion` 可配置启用 use-approval（草稿→审查→发布对应 Palantir save→review→publish）；
- **动作审批**：`NopOntActionLog` 按 ActionType.approvalRequired 走 use-approval；
- **审计**：定义表变更靠审计列 + NopSysEvent（定义变更事件，供注册表刷新订阅）；对象数据按绑定实体 `tagSet="audit"` 字段级 old→new，与 `NopOntActionObjectRef.changesJson` 双重留痕（物理事实 + 业务语义），可经 actionLogId 关联；
- **事件**：发布、动作 EXECUTED、边状态变更经 `NopSysEvent` 发布（outbox），供血缘传播、搜索索引、AI 上下文刷新订阅。

## 四、拒绝了什么

### 4.1 定义仅存文件、不入库（v1 方案）

**拒绝理由**：无法支撑实体定义设计器——多用户运行时编辑、草稿-审查-发布、回滚、跨环境提升都需要 DB 权威存储。被产品目标（Palantir Ontology Manager 等价）否决。文件保留为导入通道与发布产物，不再是事实源。

### 4.2 定义文件与 DB 双活（nop-metadata 模式）

**拒绝理由**：两个活事实源互不同步是双树税的根源。本设计方向单一：DB（草稿/版本）→ 物化工件，或 文件 → 导入 → DB。

### 4.3 发布不落文件、纯内存注册（nop-dyn 模式）

**拒绝理由**：nop-dyn 证明运行时生成注册可行，但工件不可 diff、不可审计、不可跨环境提升。本体定义是业务治理对象，必须落可再生的版本化工件。代价是发布多一步物化，接受。

### 4.4 统一对象 EAV 大表（NopOntObject）

**拒绝理由**：破坏类型化查询与 FK 约束；nop-dyn VIRTUAL 模式已提供原型态存储先例，需要时复用而非重造。三绑定路径覆盖全部生产场景。

### 4.5 动作留痕单表 JSON（不拆 ObjectRef 子表）

**拒绝理由**："这个对象被哪些动作改过"是审计与 AI 上下文高频查询，JSON 列不可索引。

### 4.6 链接全部物化为运行时边表

**拒绝理由**：同源链接物化为 ORM 关系获得 FK 约束、级联语义与 GraphQL 遍历；边表只兜跨源，避免同一事实双写。

### 4.7 独立的"逻辑表"概念（NopMetaTable 式）

**拒绝理由**：NopORM 的不变式是"实体 = 物理表设计 + 关联语义标注"，任一表都有 ORM 模型、任一 ORM 模型都对应表设计——逻辑表分支所能表达的一切（SQL 视图、外部表、聚合口径、关联）在 ORM 中本有实体形态对应物。独立逻辑表只制造双资产树（nop-metadata 中 businessDomainId 需挂 5 处、TagLabel 需区分约 10 种 entityType 的直接根源）。BI 语义（指标/维度/聚合）由本体层承接：ObjectType 属性的派生表达式与聚合原语声明，执行复用联邦聚合执行器。

## 五、与已有设计的关系

| 文档/模块 | 关系 |
|---|---|
| `00-vision.md` | 本文档是其不可违反约束（DB 定义权威、动作唯一受控通道、三绑定路径）在持久化面的展开 |
| `ai-dev/backlog/nop-ontology-roadmap.md` | 本文档为 WI1 交付物；M1（定义存储与发布管线）、M5（设计器）以本文为验收基准 |
| `ai-dev/design/nop-metadata/00-vision.md` | M6 瘦身对象：定义面废弃后，治理运行时以 `(objectTypeApiName, objectId)` 引用本体对象 |
| `nop-metadata/.../NopMetaDataSource` | federate 绑定的数据源注册来源（字符串引用，无 Java 依赖） |
| `nop-dao`（`IOrmInterceptor`/`tagSet=audit`）、`nop-sys`（`NopSysEvent`、use-approval）、`nop-dyn`（运行时定义先例） | 复用的平台机制，不自建 |
