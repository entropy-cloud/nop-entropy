# nop-ontology 数据模型设计（数据库设计）

**日期**：2026-09-13
**范围**：`nop-ontology` 模块（新建）自身持久化模型 + 本体原语到存储的映射契约 + 与 nop-metadata 的数据边界
**状态**：active（M0/WI1 交付物）
**灵感来源**：Palantir Foundry Ontology 原语语义（object/link/action/interface + 受控动作通道 + 对象集查询）；TerminusDB schema-as-code 版本工程；nop-dyn 的运行时实体机制复用评估

---

## 一、设计结论

1. **定义面不入库**：ObjectType/Property/LinkType/ActionType/Function/Interface 的定义只存在于 `ontology.xdef` 模型文件（git + Delta 版本化），运行时类型注册表在内存（与 ORM 模型注册表、GraphQL 注册表同模式）。**本模块数据库不建任何"定义表"**（无 NopOntObjectType/NopOntProperty/NopOntLinkType/NopOntActionType 表）。
2. **本体数据库只存三类运行时事实**：动作留痕（`NopOntActionLog` + `NopOntActionObjectRef`）与跨源链接边（`NopOntLinkEdge`）。共 3 张表。
3. **对象实例存储不在本体库**：对象实例按三条绑定路径落地——generate（本体生成物理表）、bind（绑定已有 ORM 实体/表）、federate（绑定外部数据源）；不建统一对象大表。
4. **链接两态物化**：同源（两端可同一 ORM 查询空间）链接在 codegen 期物化为 ORM 关系（外键/连接表，获得 FK 约束与 GraphQL 遍历）；跨源链接在运行期落 `NopOntLinkEdge` 边表。
5. **动作是唯一受控写入通道**：所有对本体对象的状态变更产生动作留痕（含提交校验快照、对象级变更明细、审批状态、撤销链），AI 与人共用同一通道。

## 二、背景与动机

| 痛点 | 表现 |
|---|---|
| 定义以 DB 行存储导致双事实源 | nop-metadata 中 MetaTable/Measure 等定义实体与模型文件并存，模型即代码路线下定义面成为第二事实源，且 Entity/Table 双资产树造成跨切面属性重复挂载（businessDomainId 需加 5 处）|
| 行为无一等模型 | 业务动作散落在 xbiz/Java 中，无统一的参数 schema、提交校验、审批、留痕、撤销 |
| 跨源关联不可表达 | 外键无法跨库，联邦场景下对象间关系只能停留在应用层约定 |
| AI 写入无治理边界 | LLM 直接改数据无统一受控入口、无变更留痕、无建议-确认状态机 |

本体层的正确定位是：**定义即模型，实例落于绑定存储，行为经受控动作通道，DB 只记运行时事实**。

## 三、核心设计

### 3.1 分层存储模型

```mermaid
flowchart TB
    subgraph 定义面 - 模型文件（git + Delta，不入库）
        XDEF[ontology.xdef<br/>ObjectType/Property/LinkType<br/>ActionType/Function/Interface]
    end

    subgraph 实例面 - 绑定存储（三路径）
        GEN[generate：本体生成物理表]
        BIND[bind：绑定已有 ORM 实体/表]
        FED[federate：绑定外部数据源]
    end

    subgraph 动能与跨源面 - 本体数据库（本设计）
        ALOG[NopOntActionLog 动作留痕]
        AREF[NopOntActionObjectRef 对象变更明细]
        EDGE[NopOntLinkEdge 跨源链接边]
    end

    subgraph 治理面 - nop-metadata（收窄后）
        GOV[TagLabel/质量/血缘/对账<br/>资产身份 = objectType+objectId]
    end

    XDEF -->|codegen 展开| GEN
    XDEF -->|映射声明| BIND
    XDEF -->|绑定声明| FED
    ALOG --> AREF
    XDEF -->|声明 LinkType| EDGE
    GOV -.->|引用 objectType+objectId| GEN
    GOV -.-> BIND
    GOV -.-> FED
```

### 3.2 本体原语 → 落地形态映射契约（使用契约，codegen 与运行时共同遵守）

| 本体原语 | 声明位置 | 存储落地 | 是否涉及本体库 |
|---|---|---|---|
| ObjectType | ontology.xdef | 三绑定路径之一（生成表/已有表/外部源） | 否（实例在绑定存储） |
| Property | ontology.xdef | 生成列 / 绑定字段映射 / 外部列映射 | 否 |
| LinkType（同源 1-1、1-N） | ontology.xdef | ORM to-one/to-many（外键） | 否 |
| LinkType（同源 M-N） | ontology.xdef | ORM 连接表（codegen 生成） | 否 |
| LinkType（跨源） | ontology.xdef | 运行时边表 | **是：NopOntLinkEdge** |
| ActionType | ontology.xdef | xbiz 动作骨架 + 参数校验 + 提交校验 | **是：NopOntActionLog/ObjectRef** |
| Function | ontology.xdef | service 方法（@BizQuery/@BizLoader） | 否 |
| Interface | ontology.xdef | codegen 期实现类型投影 | 否 |
| Submission criteria | ontology.xdef（动作声明内） | 运行时评估，快照存动作留痕 | 是（快照列） |
| ObjectSet 查询 | 运行时 API | EQL/QueryBean + 联邦聚合执行器 | 否 |
| Maturity（EXPERIMENTAL/ACTIVE/DEPRECATED） | ontology.xdef 属性 | 内存注册表 | 否 |
| 分支/版本 | git + Delta | — | 否 |

### 3.3 动作状态机（NopOntActionLog.status）

```mermaid
stateDiagram-v2
    [*] --> PENDING_APPROVAL: 需审批的动作
    [*] --> EXECUTING: 免审批动作（校验通过即执行）
    [*] --> VALIDATION_FAILED: 参数/提交校验失败（终态，留痕）
    PENDING_APPROVAL --> EXECUTING: 审批通过
    PENDING_APPROVAL --> CANCELLED: 拒绝/撤回（终态）
    EXECUTING --> EXECUTED: 成功（终态）
    EXECUTING --> EXECUTE_FAILED: 失败（终态，含 errorText）
    EXECUTED --> UNDONE: 被撤销动作执行成功（终态）
```

撤销通过新建一条动作记录实现：新记录的 `undoOfActionLogId` 指向被撤销记录，`actionName` 为原动作的 undo 语义（由 ActionType 声明携带），原记录本身不改状态。这一约束继承自"变更记录不可变"的审计原则。

### 3.4 实体规格

通用约定（与 nop-metadata 现行约定一致）：

- PK 统一 `string(32)` + `tagSet="seq"`；
- 每实体自动追加审计字段 `version / createdBy / createTime / updatedBy / updateTime / remark`；
- 扩展配置统一 `extConfig`（`domain="json-4000"`）；
- 所有实体经 CrudBizModel 自动暴露 GraphQL CRUD；
- 实体名前缀 `NopOnt*`，表名前缀 `nop_ont_*`，Java 包 `io.nop.ontology`。

#### 3.4.1 NopOntActionLog（动作执行日志，表 `nop_ont_action_log`）

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| actionLogId | string(32) | PK, tagSet=seq | 主键 |
| actionName | string(200) | mandatory, IX | ActionType 的 apiName，如 `transferOwnership` |
| objectTypeApiName | string(200) | mandatory, IX | 主对象类型 apiName |
| paramsJson | string | domain=json-4000 | 动作参数（按 ActionType 参数 schema 校验后原样存档） |
| criteriaResultJson | string | domain=json-4000 | 提交校验（submission criteria）评估快照 `[{criterion, passed, message}]` |
| status | string(30) | mandatory, ext:dict=`ont/action-status` | 见 §3.3 状态机 |
| isUndoable | byte(TINYINT) | domain=boolFlag | 该动作是否声明支持撤销 |
| undoOfActionLogId | string(32) | FK → NopOntActionLog（自引用） | 撤销动作指向被撤销动作；IX |
| errorText | string(1000) | | EXECUTE_FAILED / VALIDATION_FAILED 时的错误说明 |
| executedBy | string(50) | | 实际执行人（或 `system`/AI 标识；AI 场景必须带模型标识，见 3.4.3 reason 约定） |
| executedAt | timestamp | | 执行完成时间 |
| approveStatus | string(20) | nullable, ext:dict=`meta/approve-status` | 审批状态（复用既有字典与 use-approval 工作流） |
| approvedBy | string(50) | nullable | 审批人 |
| approvedAt | timestamp | nullable | 审批时间 |
| extConfig | string | domain=json-4000 | 扩展配置（副作用执行结果等） |

索引：`(objectTypeApiName, actionName)`、`(status)`、`(executedBy, executedAt)`、`(undoOfActionLogId)`。

#### 3.4.2 NopOntActionObjectRef（动作对象变更明细，表 `nop_ont_action_object_ref`）

一次动作可触及多个对象（Palantir 语义：动作 = 对 objects/properties/links 的一组修改），拆子表使"这个对象被哪些动作改过"成为可索引查询。

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| refId | string(32) | PK, tagSet=seq | 主键 |
| actionLogId | string(32) | FK → NopOntActionLog, mandatory | 所属动作 |
| objectTypeApiName | string(200) | mandatory, IX | 被触及的对象类型 |
| objectId | string(64) | mandatory, IX | 对象主键值（字符串化；与绑定路径的物理 PK 对应） |
| changeType | string(20) | mandatory, ext:dict=`ont/action-change-type` | `OBJECT_CREATE` / `OBJECT_DELETE` / `PROPERTY_SET` / `LINK_ADD` / `LINK_REMOVE` / `INVOKE` |
| changesJson | string | domain=json-4000 | `PROPERTY_SET`: `[{property, oldValue, newValue}]`；`LINK_*`: 对端 `{objectType, objectId}` |

索引：`(actionLogId)`、`(objectTypeApiName, objectId)`。

#### 3.4.3 NopOntLinkEdge（跨源链接边，表 `nop_ont_link_edge`）

仅承载**无法物化为 ORM 关系**的链接（两端在不同查询空间/数据源）。同源链接一律走 codegen 物化，避免边表与外键双写同一事实。

| 属性 | 类型 | 约束 | 说明 |
|---|---|---|---|
| edgeId | string(32) | PK, tagSet=seq | 主键 |
| linkTypeApiName | string(200) | mandatory, UK 部分 | 链接类型 apiName |
| sourceObjectType | string(200) | mandatory, UK 部分, IX | 源端对象类型 |
| sourceObjectId | string(64) | mandatory, UK 部分, IX | 源端对象主键值 |
| targetObjectType | string(200) | mandatory, UK 部分, IX | 目标端对象类型 |
| targetObjectId | string(64) | mandatory, UK 部分, IX | 目标端对象主键值 |
| provenance | string(20) | mandatory, ext:dict=`ont/link-provenance` | `DECLARED`（人工/映射维护）/ `IMPORTED`（同步导入）/ `DERIVED`（规则或 AI 推导，需人工确认） |
| status | string(20) | mandatory, ext:dict=`ont/link-edge-status` | `ACTIVE` / `INACTIVE` |
| reason | string(1000) | | 来源说明；DERIVED 边必须记录推导依据（规则 id 或 AI 模型/prompt 版本） |
| approveStatus | string(20) | nullable, ext:dict=`meta/approve-status` | 审批状态；`DERIVED` 边默认 UNSUBMITTED（待确认），确认后 APPROVED 才转为可信 |
| approvedBy / approvedAt | string(50) / timestamp | nullable | 审批人/时间 |
| extConfig | string | domain=json-4000 | 扩展配置（权重、有效期等） |

唯一键：`UK (linkTypeApiName, sourceObjectType, sourceObjectId, targetObjectType, targetObjectId)`。
索引：`(sourceObjectType, sourceObjectId)`、`(targetObjectType, targetObjectId)`（双向 searchAround 遍历）。

**AI 治理约定**：AI 推导的边以 `provenance=DERIVED` + `approveStatus=UNSUBMITTED` 写入，走 use-approval 人工确认；`reason` 必须携带模型与 prompt 版本。AI 没有直接写 `ACTIVE/DECLARED` 边的通道。

#### 3.4.4 字典定义（orm `<dicts>` 段）

| dict name | 取值 |
|---|---|
| `ont/action-status` | `VALIDATION_FAILED` / `PENDING_APPROVAL` / `EXECUTING` / `EXECUTED` / `EXECUTE_FAILED` / `CANCELLED` / `UNDONE` |
| `ont/action-change-type` | `OBJECT_CREATE` / `OBJECT_DELETE` / `PROPERTY_SET` / `LINK_ADD` / `LINK_REMOVE` / `INVOKE` |
| `ont/link-provenance` | `DECLARED` / `IMPORTED` / `DERIVED` |
| `ont/link-edge-status` | `ACTIVE` / `INACTIVE` |

（`ont/action-status` 中"执行中/成功/失败"仅终态与瞬时态的区分，不做步骤级流水；执行过程日志走应用日志。）

### 3.5 三条绑定路径的数据含义

| 路径 | 对象实例存于 | 主键约定 | 链接落地 | 适用场景 |
|---|---|---|---|---|
| generate | codegen 生成的物理表（orm 片段进管线建表） | 本体声明的 primaryKey property → 生成列 | 同源：ORM 关系；跨源：边表 | 绿地新业务对象 |
| bind | 已有 ORM 实体/已有表 | 绑定声明的 primaryKey property → 已有列 | 同字段映射；跨源：边表 | 存量系统本体化 |
| federate | 外部数据源（MetaDataSource + querySpace 路由） | 外部表主键（字符串化引用） | 全部走边表（跨查询空间） | 数仓/外部系统接入，聚合复用联邦执行器 |

对象引用的统一形态：`(objectTypeApiName, objectId)`——治理面（nop-metadata 的 TagLabel/质量/血缘）与 AI 上下文包均使用该二元组，不感知底层绑定路径。

### 3.6 模块结构（Maven 布局，镜像 nop-metadata 惯例）

```
nop-ontology/
├── model/nop-ontology.orm.xml        # 本模块自身 3 实体 + 字典（本设计）
├── nop-ontology-api/                  # 对外 API（注册表/ObjectSet/动作 SPI）
├── nop-ontology-core/                 # 领域模型与工具（apiName 解析、对象引用）
├── nop-ontology-codegen/              # ontology.xdef → orm/xmeta/xbiz 展开模板（x:post-extends）
├── nop-ontology-dao/                  # codegen 生成 DAO 实体
├── nop-ontology-meta/                 # codegen 生成元数据（_templates）
├── nop-ontology-service/              # BizModel：动作执行器、注册表查询、边表管理
└── nop-ontology-web/                  # 页面
```

依赖方向：`nop-ontology` 不依赖 `nop-metadata` 的 Java 类型（federate 绑定仅引用数据源注册的 id/名称字符串）；`nop-metadata` 后续依赖 `nop-ontology-api`（资产身份解析）。

### 3.7 审批、审计与事件约定

- **审批**：动作与 DERIVED 边复用 `use-approval` + 审批工作流（`meta/approve-status` 字典），不自建审批状态机；
- **审计**：绑定存储中的生成实体按需 `tagSet="audit"` 记录字段级 old→new（`OrmEntityChangeLogInterceptor`），并与 `NopOntActionObjectRef.changesJson` 形成双重留痕（前者是物理事实，后者是业务语义）；
- **事件**：动作 EXECUTED、边状态变更经 `NopSysEvent` 发布（outbox 模式），供血缘传播、搜索索引、AI 上下文刷新订阅。

## 四、拒绝了什么

### 4.1 定义表（NopOntObjectType / NopOntProperty / NopOntLinkType / NopOntActionType）

**拒绝理由**：与"模型即代码"哲学冲突——定义会有 xdef 与 DB 两个事实源；重演 nop-metadata Entity/Table 双资产树的结构债（跨切面属性重复挂载、消费者必须判别归属）。定义的版本化由 git + Delta 承担（分支、审查、回滚全部免费获得）。Palantir 的运行时 Ontology Manager 编辑流，未来如需要，走"DB 草稿 → 生成 xdef Delta"管线，同样不建定义表。

### 4.2 统一对象 EAV 大表（NopOntObject）

**拒绝理由**：破坏类型化查询与 FK 约束；nop-dyn 的 VIRTUAL 模式已提供"共享表存储运行时实体"的现成机制，若需原型态存储应复用而非重造。三条绑定路径已覆盖全部生产场景。

### 4.3 动作留痕单表 JSON（不拆 ObjectRef 子表）

**拒绝理由**："这个对象被哪些动作改过、改了什么"是审计与 AI 上下文的高频查询，JSON 列无法建索引。拆子表后按 `(objectTypeApiName, objectId)` 索引直达。

### 4.4 链接全部物化为运行时边表

**拒绝理由**：同源链接物化为 ORM 关系可获得 FK 约束、级联语义、codegen 一致性与 GraphQL 关系遍历；边表只兜跨源场景，避免同一事实双写（外键 + 边）导致的一致性维护负担。

### 4.5 本体库内置成熟度/版本表

**拒绝理由**：maturity 是声明属性（xdef），版本与分支是 git + Delta 的能力，DB 表是冗余。治理面的"变更审查"需求由 codegen 产物 diff + 审批流承担。

## 五、与已有设计的关系

| 文档/模块 | 关系 |
|---|---|
| `00-vision.md` | 本文档是其"不可违反约束 1/2/3"在持久化面的展开 |
| `ai-dev/backlog/nop-ontology-roadmap.md` | 本文档为 WI1 交付物；WI2（DSL 语法）与 WI3（codegen 管线）以本文 3.2 映射契约为验收基准 |
| `ai-dev/design/nop-metadata/00-vision.md` | M5 瘦身对象：其定义面实体废弃后，治理运行时以 `(objectTypeApiName, objectId)` 引用本体对象 |
| `nop-metadata/nop-metadata-dao/.../NopMetaDataSource` | federate 绑定的数据源注册来源（字符串引用，无 Java 依赖） |
| `nop-dao`（`IOrmInterceptor`/`tagSet=audit`）、`nop-sys`（`NopSysEvent`、审批工作流） | 复用的平台机制，不自建 |
