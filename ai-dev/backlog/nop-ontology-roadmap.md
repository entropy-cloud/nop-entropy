---
audit-rounds: 0
---

# nop-ontology 模块建设 Roadmap — Palantir 等价本体层

> Last updated: 2026-09-13
> 背景：GitHub 本体项目全景调研（15 个仓库源码级分析，本地 `~/sources/ontology/`）+ nop-metadata 双树问题裁定（Entity/Table 资产身份分裂、定义面应回归模型即代码）后，用户裁定新建独立 `nop-ontology` 模块：从本体角度重建实体与行为关系，向下映射到 ORM 模型，再映射到物理数据模型；nop-metadata 收窄为治理运行时。
> 位置：本 roadmap 按仓库惯例存放于 `ai-dev/backlog/`；设计交付物产出至 ai-dev/design/nop-ontology/（已存在目录，路径可加反引号）。格式遵循 AGE 模板（frontmatter + checkbox 通道 + `### M<n> —` 里程碑块，WI 编号全文件递增）。
> 书写约定：Deliverable 是尚未产出的未来文档时，其路径用普通文本书写、**不加反引号**（check-doc-links 会把反引号路径当作必须已存在的仓库内链接校验）；已存在的 owner/参考文档路径保持反引号。

## Purpose

建设 `nop-ontology` 模块：**以本体为一等公民的业务运营层**，对齐 Palantir Foundry Ontology 的原语语义（对象/属性/链接/动作/函数/接口 + 对象集 + 提交校验 + 成熟度），落地形态遵循 Nop 模型即代码哲学：

```
ontology.xdef（本体声明，git/Delta 版本化）
    → codegen（x:post-ends 展开）
        → orm.xml 片段 + xmeta + xbiz 骨架（映射层）
            → 物理数据模型（generate 建表 / bind 绑定已有表 / federate 外部源）
```

终态判定：以下全部成立——
1. 本体原语六件套（ObjectType/Property/LinkType/ActionType/Function/Interface）在 ontology.xdef 中可声明，codegen 展开进既有管线；
2. 三条绑定路径端到端可用：generate（本体→建表）、bind（本体→已有 ORM 实体/表）、federate（本体→MetaDataSource 外部源，复用联邦查询）；
3. 动能面持久化就绪：动作留痕（NopOntActionLog/NopOntActionObjectRef）+ 审批（use-approval）+ 撤销 + 跨源链接边（NopOntLinkEdge）；
4. 消费面：对象注册表 GraphQL、ObjectSet 查询原语（filter/orderBy/searchAround/aggregate）、MCP/LLM 工具暴露、OAG 上下文包；
5. nop-metadata 完成瘦身：定义面实体废弃，资产身份统一为 objectType+objectId，治理运行时（标签/质量/血缘/契约）保留并指向本体对象。

### Palantir 等价性对照清单（验收基准）

| Palantir 原语 | 等价要求 | 落地 WI |
|---|---|---|
| Object type / property | xdef 声明 + 三绑定路径 + 主键属性约定 | WI2/WI4/WI5/WI6 |
| Link type（双向/1-1/1-N/M-N） | 同源物化为 ORM 关系；跨源运行时边表；双侧可遍历 | WI4/WI7 |
| Object set（filter/orderBy/take/search-around/aggregate） | 一等查询原语，跨源聚合复用聚合执行器 | WI11 |
| Action type（受控写入唯一通道 + submission criteria + 副作用 + 审计 + undo） | 动作 DSL → xbiz 骨架 + 校验器 + 留痕表 + 审批 + 撤销 | WI8/WI9/WI10 |
| Function（服务端逻辑，可被动作/应用/AI 消费） | @BizQuery/service 方法 + 注册表暴露 | WI2/WI11 |
| Interface（对象类型多态） | xdef interface + 实现类型 projection，接口级查询/链接/动作 | WI16 |
| Maturity status / ontology 版本治理 | xdef maturity 属性 + git/Delta 分支（不用 DB 版本表） | WI2/WI15 |
| AI 面（OAG / 动作工具 / MCP / 建议走审批） | 注册表暴露为 LLM 工具 + 上下文包 + AI 产物走 Suggested→审批 | WI12/WI13/WI14 |

### 范围边界（Non-Goals）

- **不重写 nop-metadata 的治理执行引擎**：质量/对账/画像执行器、联邦聚合执行器、数据源注册是工作代码，收编复用而非重做。
- **不引入 RDF/OWL/SPARQL 运行时栈与 OWL 推理**（既有裁定，多轮调研复核：推理全场皆弱；保留 SKOS/RDF 导出为后续可选项）。
- **v1 不做运行时可视化本体编辑器**（Palantir Ontology Manager 类 UI）：v1 定义面 = xdef 文件 + git 流；后续如需运行时编辑，走"DB 草稿 → 生成 xdef Delta"管线，**不建定义表**。
- **不做对象物化索引/独立对象库**（Palantir OSv2 类比）：规模面后置，先由绑定存储 + 联邦直读扛。
- **不做 TS/Python SDK 生成**（后续独立工作项）。
- **不重复 nop-dyn**：运行时动态实体仍归 nop-dyn；如需"本体类型 + 共享 EAV 原型存储"，以复用 nop-dyn VIRTUAL 模式实现，不另建大表。

### 与 nop-metadata 的边界（本 roadmap 的结构前提）

| | nop-ontology | nop-metadata（瘦身目标态） |
|---|---|---|
| 定位 | 本体定义面（模型）+ 动能运行时（动作/跨源链接） | 治理运行时 + 数据面执行 |
| 定义 | ObjectType/LinkType/ActionType/Function/Interface（xdef） | 无（定义面废弃） |
| 数据 | NopOntActionLog / NopOntActionObjectRef / NopOntLinkEdge | TagLabel/Glossary/Classification、质量/血缘/对账实测、MetaDataSource 注册、联邦执行器 |
| 依赖方向 | 独立（可引用 MetaDataSource id 做 federate 绑定） | **依赖 nop-ontology**（资产身份 = objectType+objectId） |

## Work Item Status

> 唯一动态状态块。勾选 = 独立 closure audit 通过（见 Cross-Cutting）。WI 编号全文件递增；顺序即执行顺序，AI 不重排。

### M0 — 数据模型与数据库设计基线

- [x] WI1 nop-ontology 数据模型（数据库设计）定稿：定义面不入库裁定、本体原语→落地形态映射契约、动能面三实体（NopOntActionLog/NopOntActionObjectRef/NopOntLinkEdge）全列设计、dict 与索引、三条绑定路径的数据含义、拒绝记录（Deliverable: `ai-dev/design/nop-ontology/01-data-model.md`; deps: 无; Owner: `ai-dev/design/nop-ontology/00-vision.md`）

### M1 — 本体 DSL 与生成管线

- [ ] WI2 ontology.xdef 原语设计：ObjectType/Property/LinkType（1-1、1-N、M-N、双向 API name）/ActionType/Function/Interface 声明语法 + binding 三模式（generate/bind/federate）+ maturity（EXPERIMENTAL/ACTIVE/DEPRECATED）+ apiName/primaryKey 约定；对照 Palantir 等价性清单逐条给验收标准（Deliverable: ai-dev/design/nop-ontology/02-dsl-design.md; deps: WI1）
- [ ] WI3 codegen 管线：x:post-extends 展开本体声明 → orm 片段/xmeta/xbiz 骨架，挂接既有 gen 管线；生成物命名、重复生成与 Delta 覆盖策略（Deliverable: ai-dev/design/nop-ontology/03-codegen-pipeline.md + nop-ontology 模块骨架（api/core/dao/service/meta/web 子模块）; deps: WI2）
- [ ] WI4 generate 路径端到端：示例本体（2 个对象类型 + 1 个链接类型 + 1 个动作类型）→ 建表 → CRUD + GraphQL 自动暴露 → Delta 定制演示；含集成测试（Deliverable: 示例与测试在 nop-ontology 模块内 + 验证记录; deps: WI3）

### M2 — 绑定路径

- [ ] WI5 bind 路径：本体对象类型绑定已有 orm 实体/已有表；字段映射、缺失属性（extConfig 扩展列 vs 放弃声明）、主键约定（Deliverable: 设计补篇 + 实现 + 测试; deps: WI4）
- [ ] WI6 federate 路径：对象类型绑定 MetaDataSource 外部源（querySpace 路由），ObjectSet 查询与聚合复用 `MetaAggregationExecutor`（Deliverable: 设计补篇 + 实现 + 测试; deps: WI5）
- [ ] WI7 跨源链接：`NopOntLinkEdge` 写入/查询路径；searchAround 遍历合并"生成关系（ORM）+ 跨源边表"两类链接；边的一致性约束（Deliverable: 设计补篇 + 实现 + 测试; deps: WI6）

### M3 — 动能面（动作）

- [ ] WI8 ActionType 运行时：参数 schema 校验 + submission criteria 评估器 + 结构化校验报告（criteria 快照入日志）（Deliverable: 实现 + 测试; deps: WI4）
- [ ] WI9 动作持久化与审批：`NopOntActionLog`/`NopOntActionObjectRef` 写入、use-approval 审批流（PENDING_APPROVAL→EXECUTED）、undo（undoOfActionLogId 自引用 + 逆向动作）（Deliverable: 实现 + 测试; deps: WI8）
- [ ] WI10 动作贯通：副作用钩子（notification/webhook 契约）+ NopSysEvent 事件发布 + 生成实体 tagSet=audit 审计贯通（对象级 old→new 可追溯到 actionLogId）（Deliverable: 实现 + 测试; deps: WI9）

### M4 — 消费面与 AI

- [ ] WI11 对象注册表与 ObjectSet：运行时注册表 GraphQL 查询（类型/属性/链接/动作/成熟度）+ ObjectSet 原语（filter/orderBy/take/searchAround/aggregate）一等 API（Deliverable: 实现 + 测试; deps: WI7）
- [ ] WI12 MCP/LLM 工具暴露：复用 `GraphQLToolSetFactoryBean` + nop-ai-mcp-server，把本体资源（对象查询/动作）按白名单暴露为 LLM 工具（Deliverable: 实现 + 测试; deps: WI11; Owner: `nop-ai/nop-ai-tools/src/main/java/io/nop/ai/tools/graphql/GraphQLToolSetFactoryBean.java`）
- [ ] WI13 OAG 上下文包：问题 → 相关对象类型 + 链接邻域 + 术语/标签 + 血缘/质量摘要的受控上下文组装器（Deliverable: 设计 + 实现; deps: WI11）
- [ ] WI14 AI 建议通道：AI 推导的链接边（provenance=DERIVED）与建议标注统一走审批流确认，provenance 记录模型/prompt 版本；AI 无特权写入路径（Deliverable: 实现 + 测试; deps: WI9, WI13）

### M5 — 迁移与收口

- [ ] WI15 nop-metadata 瘦身：定义面实体（MetaTable/Measure/Dimension/Filter/Join/OrmModel/Entity/EntityField/Relation/UniqueKey/Index/SemanticType）废弃计划、TagLabel/BusinessDomain 等资产引用切换为 objectType+objectId、模块定位文档更新（Deliverable: 迁移 plan + 实施; deps: WI11）
- [ ] WI16 Interface 多态 + 派生属性：xdef interface + 实现类型投影、接口级查询/链接/动作；派生属性（orm computes / DQL）声明化（Deliverable: 设计 + 实现 + 测试; deps: WI2, WI11）
- [ ] WI17 文档收口与 closure audit：关键结论同步 `docs-for-ai/`（新模块使用规范）、全 WI 交叉审计、roadmap 收口（Deliverable: docs-for-ai 增补 + 审计记录; deps: WI15, WI16）

## Cross-Cutting

### 完成判定（closure audit 标准）

1. Deliverable 文件存在且内容覆盖该 WI 描述的全部要点；
2. `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0；
3. 涉及代码的 WI：`./mvnw test -pl nop-ontology -am`（或指定模块）通过，测试覆盖验收标准；
4. 勾选前由独立审计（非执行者）核对以上三条。

### 全局设计约束（所有 WI 必须遵守）

1. **定义面不入库**：本体类型/属性/链接/动作/函数/接口的定义只存在于 ontology.xdef（git + Delta 版本化），运行时注册表在内存；DB 只存运行时事实（动作留痕、跨源边）。禁止新建 NopOntObjectType/NopOntProperty 类定义表。
2. **动作是唯一受控写入通道**：对本体对象的状态变更必须经 ActionType（含校验、审批、留痕、可撤销）；AI 与人共用此通道，AI 无特权路径。
3. **三条绑定路径是对象实例存储的唯一方式**：不建统一对象大表；VIRTUAL 原型存储如需，复用 nop-dyn。
4. **生成物遵守 Hard Stop 规则**：`_gen/`、`_*.xml` 等生成物不可手改，改动必须上溯到本体声明或模板。
5. **nop-metadata 瘦身前不删其任何实体**：切换在 M5 按 plan 执行，此前双轨并存。

### 立项依据（背景，不随执行更新）

- 本体技术栈六路线调研（RDF/OWL 全家桶、本体工程工具链、schema 建模语言、类型化 KG、虚拟化/桥接、AI+KG）结论：治理深度 nop 已具备，缺本体声明层、行为一等化、AI 双向集成；推理全场皆弱，不引入 RDF 运行时栈。
- nop-metadata 双树裁定：Entity/Table 资产身份分裂是结构债；本体声明层（ObjectType）应作为单一资产身份，Entity/Table 成为绑定形态。
- Palantir Ontology 作为对标基准：semantic 半区（对象/属性/链接）+ kinetic 半区（动作/函数）+ 治理（成熟度/审计/动态安全）；照搬其五服务架构被否决，取其原语语义与治理要求。
