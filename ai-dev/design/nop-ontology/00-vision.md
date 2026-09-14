# nop-ontology Vision

> Status: active
> Date: 2026-09-13
> Scope: nop-ontology 模块（新建）+ nop-metadata 收窄 + nop-ai 消费面衔接
> 定位一句话：**以本体为一等公民的业务运营层——把业务世界的名词（对象）、关系（链接）、动词（动作）放进同一个可查询、可计算、可执行、可治理的声明层，定义即模型（ontology.xdef），实例落于绑定存储，行为经受控动作通道。**

## 定位

`nop-ontology` 是业务运营层（operational layer），分两个半区：

- **语义半区（semantic）**：ObjectType / Property / LinkType / Interface——描述业务世界有什么、如何关联；
- **动能半区（kinetic）**：ActionType / Function——描述能对世界做什么，且**动作是对对象写入的唯一受控通道**。

与两个既有模块的分工：

| | nop-ontology | nop-metadata（收窄后） | nop-dyn |
|---|---|---|---|
| 职责 | 本体定义（模型）+ 动作/跨源链接运行时 | 治理运行时（标签/质量/血缘/契约）+ 数据源注册 + 联邦执行 | 运行时动态实体（VIRTUAL/REAL） |
| 定义来源 | ontology.xdef（git/Delta） | 无定义面（废弃） | 运行时注册 |
| 对象身份 | objectType + objectId（唯一权威） | 引用本体身份 | 自成体系 |

## 解决的问题

| 痛点 | 解决方式 |
|---|---|
| nop-metadata 中 Entity/Table 双资产树：跨切面属性重复挂载、消费者必须判别树归属 | ObjectType 作为唯一资产身份；Entity/物理表成为本体的绑定形态 |
| 业务语义（对象/链接/动作）散落在 orm/xbiz/Java 中，无一等声明 | ontology.xdef 一等声明 + codegen 展开进既有管线 |
| 对象写入无统一受控通道（校验/审批/留痕/撤销散落各处） | ActionType 一等化：提交校验 + 审批 + 动作留痕 + 可撤销 |
| 跨数据源的对象间关联无法表达（外键跨不了库） | 同源链接物化为 ORM 关系；跨源链接走运行时边表 |
| AI 对业务数据的访问无本体约束、无治理边界 | 注册表暴露为 LLM 工具 + OAG 上下文包 + AI 产物走审批（无特权路径） |

## 成功标准

1. 一个业务对象类型从定义到 GraphQL 可查询、可建表，不需要手写 Java/XML；
2. **实体定义设计器可用**：实施/业务人员在 UI 上完成对象/属性/链接/动作/接口定义，走草稿→审查→发布流程，发布后热生效，可版本对比、可回滚（Palantir Ontology Manager 等价）；
3. 同一对象类型可分别以 generate（建表）/ bind（挂已有表）/ federate（挂外部源）三种方式落地，查询语义一致；
4. 一次带提交校验和审批的动作，从调用到留痕到撤销全链路可审计；
5. 跨源链接可声明、可遍历（searchAround 合并两类链接）；
6. LLM 可通过 MCP/工具发现并调用对象查询与动作，AI 建议产物必须经人工审批才能生效。

## Non-goals

- 不是 BI 语义层替代品（指标/维度定义上移到本体声明后，执行仍复用 nop-metadata 聚合执行器）；
- 不是 RDF/OWL/SPARQL 运行时栈，不做 OWL 推理；
- 设计器前端排期在 M5（先交付定义存储与发布管线的 API 面，UI 后置）；
- 不做对象物化索引/独立对象库（规模面后置）；
- 不替代 nop-dyn（运行时动态实体仍归其管）；
- 不做 TS/Python SDK 生成（后置）。

## 不可违反的约束

1. **定义以数据库为唯一权威**（`NopOnt*` 定义表草稿态 + `NopOntDefinitionVersion` 不可变快照）；ontology.xdef 只是发布物化格式与代码优先导入通道，**不得成为第二事实源**；`_vfs` 中的物化工件从版本快照可再生、禁止手改；
2. 动作是唯一受控写入通道（AI 与人共用，AI 无特权）；
3. 三条绑定路径是对象实例存储的唯一方式，且统一归一到"对象类型 ↔ ORM 实体"绑定（不建统一对象大表）；
4. **不设独立的"逻辑表"概念**：NopORM 实体 = 物理表设计 + 关联语义标注，任一表都有 ORM 模型；外部表以 querySpace 路由实体形态纳入，运行时只面向 ORM 实体；
5. 生成物不可手改（改动上溯到定义、版本快照或模板）。

## 设计收敛路径

M0 数据模型定稿 → M1 本体 DSL 与生成管线 → M2 三条绑定路径 → M3 动能面 → M4 消费面与 AI → M5 nop-metadata 迁移收口。详见 `ai-dev/backlog/nop-ontology-roadmap.md`。
