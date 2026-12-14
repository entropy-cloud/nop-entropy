---
audit-rounds: 0
---

# nop-ontology 模块建设 Roadmap — Palantir 等价本体层与实体定义设计器

> Last updated: 2026-09-13（v2：定义面改为入库——用户裁定实体定义设计器（Palantir Ontology Manager 等价）是本模块核心目标，定义以 DB 为唯一权威、ontology.xdef 降级为发布物化格式与导入通道；里程碑从 6 个调整为 7 个，WI 重编号）
> 背景：GitHub 本体项目全景调研（15 个仓库源码级分析，本地 `~/sources/ontology/`）+ nop-metadata 双树问题裁定（Entity/Table 资产身份分裂）后，用户裁定新建独立 `nop-ontology` 模块：从本体角度重建实体与行为关系，向下映射到 ORM 模型，再映射到物理数据模型；nop-metadata 收窄为治理运行时。
> 位置：本 roadmap 按仓库惯例存放于 `ai-dev/backlog/`；设计交付物产出至 ai-dev/design/nop-ontology/（已存在目录，路径可加反引号）。格式遵循 AGE 模板（frontmatter + checkbox 通道 + `### M<n> —` 里程碑块，WI 编号全文件递增）。
> 书写约定：Deliverable 是尚未产出的未来文档时，其路径用普通文本书写、**不加反引号**（check-doc-links 会把反引号路径当作必须已存在的仓库内链接校验）；已存在的 owner/参考文档路径保持反引号。

## Purpose

建设 `nop-ontology` 模块：**以本体为一等公民的业务运营层 + 实体定义设计器**，对齐 Palantir Foundry Ontology 的原语语义与定义治理（对象/属性/链接/动作/函数/接口 + 对象集 + 提交校验 + 成熟度 + save→review→publish→restore），落地遵循 Nop 模型即代码哲学：

```
设计器/导入 → NopOnt* 定义表（DB 唯一权威，草稿态）
    → 发布：NopOntDefinitionVersion 不可变全量快照
        → 物化 ontology.xdef / orm 片段 / xmeta / xbiz 落 _vfs（可再生工件）
            → 既有管线与热更新 → 运行时注册表 → GraphQL/MCP/AI 消费面
对象实例：generate（建表）/ bind（绑定已有表）/ federate（外部源）三路径
行为：ActionType 受控写入通道（校验→审批→留痕→撤销）
```

终态判定：以下全部成立——
1. 定义面以 DB 为唯一权威：设计器可对六类原语（ObjectType/Property/LinkType/ActionType/Function/Interface）做草稿 CRUD，发布产生不可变版本快照，支持回滚；
2. 三条绑定路径端到端可用：generate（本体→建表）、bind（本体→已有 ORM 实体/表）、federate（本体→MetaDataSource 外部源，复用联邦查询）；
3. 动能面持久化就绪：动作留痕（NopOntActionLog/NopOntActionObjectRef）+ 审批（use-approval）+ 撤销 + 跨源链接边（NopOntLinkEdge）；
4. 消费面：对象注册表 GraphQL、ObjectSet 查询原语（filter/orderBy/searchAround/aggregate）、MCP/LLM 工具暴露、OAG 上下文包；
5. 实体定义设计器 UI 可用（对象/属性/链接/动作/接口/函数 + 绑定配置 + 版本对比/回滚）；
6. nop-metadata 完成瘦身：定义面实体废弃，资产身份统一为 objectType+objectId，治理运行时（标签/质量/血缘/契约）保留并指向本体对象。

### Palantir 等价性对照清单（验收基准）

| Palantir 机制 | 等价要求 | 落地 WI |
|---|---|---|
| Object type / property | 定义表 + 三绑定路径 + 主键属性约定 | WI2/WI6/WI7/WI8 |
| Link type（双向/1-1/1-N/M-N） | 同源物化为 ORM 关系；跨源运行时边表；双侧遍历名 | WI6/WI9 |
| Object set（filter/orderBy/take/search-around/aggregate） | 一等查询原语，跨源聚合复用聚合执行器 | WI13 |
| Action type（受控写入唯一通道 + submission criteria + 副作用 + 审计 + undo） | 动作定义 + 校验器 + 留痕表 + 审批 + 撤销 | WI10/WI11/WI12 |
| Function（服务端逻辑，可被动作/应用/AI 消费） | 函数注册表 + AI 白名单暴露 | WI2/WI14 |
| Interface（对象类型多态） | 接口定义/实现关联 + 实现类型投影，接口级查询/链接/动作 | WI20 |
| **Ontology Manager**（save→review→publish→restore、export/import、maturity） | 定义表 DB 权威 + 不可变版本快照 + 发布审批 + 回滚 + xdef 导入导出 + **设计器 UI** | WI2/WI3/WI4/WI5/M5 |
| Maturity status / 分支 | 定义表 maturity 列 + 版本快照；git 承载工件分支 | WI2/WI3 |
| AI 面（OAG / 动作工具 / MCP / 建议走审批） | 注册表暴露为 LLM 工具 + 上下文包 + AI 产物走审批 | WI14/WI15/WI16 |

### 范围边界（Non-Goals）

- **不重写 nop-metadata 的治理执行引擎**：质量/对账/画像执行器、联邦聚合执行器、数据源注册是工作代码，收编复用而非重做。
- **不引入 RDF/OWL/SPARQL 运行时栈与 OWL 推理**（既有裁定，多轮调研复核：推理全场皆弱；保留 SKOS/RDF 导出为后续可选项）。
- **设计器前端排在 M5**（API/存储先行，UI 后置）；不做设计器多人实时协同编辑（先到先得 + 乐观锁即可）。
- **不做对象物化索引/独立对象库**（Palantir OSv2 类比）：规模面后置，先由绑定存储 + 联邦直读扛。
- **不做 TS/Python SDK 生成**（后续独立工作项）。
- **不重复 nop-dyn**：运行时动态实体仍归 nop-dyn；如需"本体类型 + 共享 EAV 原型存储"，以复用 nop-dyn VIRTUAL 模式实现，不另建大表。

### 与 nop-metadata 的边界（本 roadmap 的结构前提）

| | nop-ontology | nop-metadata（瘦身目标态） |
|---|---|---|
| 定位 | 本体定义（DB 权威）+ 发布管线 + 动能运行时 + 设计器 | 治理运行时 + 数据面执行 |
| 定义 | NopOnt* 定义表（8 张）+ 版本快照 | 无（定义面废弃） |
| 数据 | NopOntActionLog / NopOntActionObjectRef / NopOntLinkEdge | TagLabel/Glossary/Classification、质量/血缘/对账实测、MetaDataSource 注册、联邦执行器 |
| 依赖方向 | 独立（可引用 MetaDataSource id 做 federate 绑定） | **依赖 nop-ontology**（资产身份 = objectType+objectId） |

## Work Item Status

> 唯一动态状态块。勾选 = 独立 closure audit 通过（见 Cross-Cutting）。WI 编号全文件递增；顺序即执行顺序，AI 不重排。

### M0 — 数据模型与数据库设计基线

- [x] WI1 nop-ontology 数据模型（数据库设计）定稿 v2：定义面 8 实体（DB 唯一权威，支撑设计器）+ 动能面 3 实体 + 发布/版本/回滚语义 + xdef 双向通道契约 + 本体原语→落地形态映射 + 拒绝记录（Deliverable: `ai-dev/design/nop-ontology/01-data-model.md`; deps: 无; Owner: `ai-dev/design/nop-ontology/00-vision.md`）

### M1 — 定义存储与发布管线

- [ ] WI2 定义面持久化与 BizModel：8 张定义表落地（orm model + codegen），apiName/UK 校验、草稿 CRUD、maturity 列（Deliverable: nop-ontology 模块骨架（api/core/codegen/dao/meta/service/web）+ 集成测试; deps: WI1）
- [ ] WI3 发布与版本管线：发布校验清单（主键属性存在、链接物化配置完备、apiName 冲突、undo 声明自洽、DEPRECATED 引用检查）、NopOntDefinitionVersion 不可变全量快照、回滚（历史快照回写草稿→新版本）（Deliverable: 实现 + 测试; deps: WI2）
- [ ] WI4 发布物化与生成管线：发布时物化 ontology.xdef / orm 片段 / xmeta / xbiz 骨架落 `_vfs`（可再生工件，Hard Stop），接既有热更新；codegen 模板（x:post-extends）（Deliverable: ai-dev/design/nop-ontology/03-codegen-pipeline.md + 实现; deps: WI3）
- [ ] WI5 ontology.xdef 格式与导入通道：xdef schema 语法（六原语 + binding 三模式 + maturity）；导入 = 校验后写草稿（代码优先团队的 git 流，不绕过发布校验）；跨环境提升（版本快照导出/导入）（Deliverable: ai-dev/design/nop-ontology/02-dsl-design.md + 实现; deps: WI3）

### M2 — 对象实例三绑定路径

- [ ] WI6 generate 路径端到端：示例本体（2 对象类型 + 1 链接类型 + 1 动作类型）→ 设计器/导入定义 → 发布 → 建表 → CRUD GraphQL → Delta 定制演示（Deliverable: 示例与测试; deps: WI4, WI5）
- [ ] WI7 bind 路径：本体对象类型绑定已有 orm 实体/表；字段映射、缺失属性（extConfig 扩展 vs 放弃声明）、主键约定（Deliverable: 实现 + 测试; deps: WI6）
- [ ] WI8 federate 路径：外部源表同步为 querySpace 路由的 ORM 实体（沿用 `syncExternalTables` 模式），对象类型绑定该实体；ObjectSet 查询与聚合复用 `MetaAggregationExecutor`（Deliverable: 实现 + 测试; deps: WI7）

### M3 — 链接与动能面

- [ ] WI9 链接物化与跨源边：同源 FK/连接表物化；`NopOntLinkEdge` 写入/查询；searchAround 合并"生成关系 + 边表"两类链接（Deliverable: 实现 + 测试; deps: WI8）
- [ ] WI10 ActionType 运行时：参数 schema 校验 + submission criteria 评估器 + 结构化校验报告（criteria 快照入日志）（Deliverable: 实现 + 测试; deps: WI6）
- [ ] WI11 动作持久化与审批：`NopOntActionLog`/`NopOntActionObjectRef` 写入、use-approval 审批流、undo（undoOfActionLogId + 语义撤销动作）（Deliverable: 实现 + 测试; deps: WI10）
- [ ] WI12 动作贯通：副作用钩子（notification/webhook/event 契约）+ NopSysEvent 发布 + 绑定实体 tagSet=audit 与 ActionObjectRef 双重留痕可经 actionLogId 关联（Deliverable: 实现 + 测试; deps: WI11）

### M4 — 消费面与 AI

- [ ] WI13 对象注册表与 ObjectSet：运行时注册表 GraphQL 查询（类型/属性/链接/动作/接口/函数/成熟度）+ ObjectSet 原语（filter/orderBy/take/searchAround/aggregate）一等 API（Deliverable: 实现 + 测试; deps: WI9）
- [ ] WI14 MCP/LLM 工具暴露：复用 `GraphQLToolCallbackProvider` + nop-spring-mcp-server，把本体资源（对象查询/动作/白名单函数）暴露为 LLM 工具（Deliverable: 实现 + 测试; deps: WI13; Owner: `nop-ai/nop-spring-mcp-server/src/main/java/io/nop/spring/mcp/server/GraphQLToolCallbackProvider.java`）
- [ ] WI15 OAG 上下文包：问题 → 相关对象类型 + 链接邻域 + 术语/标签 + 血缘/质量摘要的受控上下文组装器（Deliverable: 设计 + 实现; deps: WI13）
- [ ] WI16 AI 建议通道：AI 推导链接边（provenance=DERIVED）与建议标注统一走审批流确认，provenance 记录模型/prompt 版本；AI 无特权写入路径（Deliverable: 实现 + 测试; deps: WI11, WI15）

### M5 — 实体定义设计器（Palantir Ontology Manager 等价）

- [ ] WI17 设计器后端契约：草稿 vs 已发布版本的 diff（语义级变更清单：新增/删除/改名/约束收紧）、变更影响提示（哪些对象实例/下游受影响）、发布审批单（Deliverable: 设计 + 实现; deps: WI3, WI5）
- [ ] WI18 设计器前端：对象/属性/链接/动作/接口/函数 CRUD + 三绑定配置表单 + 成熟度管理 + 版本列表/对比/回滚 UI（xmeta 驱动 AMIS 页面 + 定制视图）（Deliverable: nop-ontology-web 页面 + 测试; deps: WI17, WI13）

### M6 — 迁移与收口

- [ ] WI19 nop-metadata 瘦身：定义面实体（MetaTable/Measure/Dimension/Filter/Join/OrmModel/Entity/EntityField/Relation/UniqueKey/Index/SemanticType）废弃计划（理论依据：NopORM 实体 = 物理表设计 + 关联语义标注，任一表都有 ORM 模型，NopMetaTable"逻辑表"分支冗余——裁定 2026-09-14）、TagLabel/BusinessDomain 等资产引用切换为 objectType+objectId、模块定位文档更新（Deliverable: 迁移 plan + 实施; deps: WI13）
- [ ] WI20 Interface 多态 + 派生属性：接口级查询/链接/动作的实现投影；派生属性（computedExpr → orm computes/DQL）声明化（Deliverable: 设计 + 实现 + 测试; deps: WI5, WI13）
- [ ] WI21 文档收口与 closure audit：关键结论同步 `docs-for-ai/`（新模块使用规范）、全 WI 交叉审计、roadmap 收口（Deliverable: docs-for-ai 增补 + 审计记录; deps: WI18, WI19, WI20）

## Cross-Cutting

### 完成判定（closure audit 标准）

1. Deliverable 文件存在且内容覆盖该 WI 描述的全部要点；
2. `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0；
3. 涉及代码的 WI：`./mvnw test -pl nop-ontology -am`（或指定模块）通过，测试覆盖验收标准；
4. 勾选前由独立审计（非执行者）核对以上三条。

### 全局设计约束（所有 WI 必须遵守）

1. **定义以 DB 为唯一权威**：定义存在于 `NopOnt*` 定义表（草稿）+ `NopOntDefinitionVersion`（不可变快照）；ontology.xdef 仅是发布物化格式与导入通道，不得成为第二事实源；`_vfs` 物化工件从快照可再生、禁止手改。
2. **动作是唯一受控写入通道**：对本体对象的状态变更必须经 ActionType（校验、审批、留痕、可撤销）；AI 与人共用此通道，AI 无特权路径。
3. **三条绑定路径是对象实例存储的唯一方式，统一归一到 ORM 实体**：不建统一对象大表；外部表同步为 querySpace 路由的 ORM 实体（沿用 syncExternalTables 模式）；**不设独立"逻辑表"概念**（NopORM 实体 = 物理表设计 + 关联语义标注，任一表都有 ORM 模型——裁定 2026-09-14）。VIRTUAL 原型存储如需，复用 nop-dyn。
4. **注册表只服务已发布版本**：草稿对运行时不可见。
5. **nop-metadata 瘦身落地前不删其任何实体**：切换在 M6 按 plan 执行，此前双轨并存。

### 立项依据（背景，不随执行更新）

- 本体技术栈六路线调研（RDF/OWL 全家桶、本体工程工具链、schema 建模语言、类型化 KG、虚拟化/桥接、AI+KG）结论：治理深度 nop 已具备，缺本体声明层、行为一等化、AI 双向集成；推理全场皆弱，不引入 RDF 运行时栈。
- nop-metadata 双树裁定：Entity/Table 资产身份分裂是结构债；本体对象应作为单一资产身份，Entity/物理表成为绑定形态。
- Palantir Ontology 作为对标基准：semantic 半区（对象/属性/链接）+ kinetic 半区（动作/函数）+ 定义治理（Ontology Manager 的 save→review→publish→restore + maturity）；照搬其五服务架构被否决，取其原语语义、定义治理与设计器形态。
