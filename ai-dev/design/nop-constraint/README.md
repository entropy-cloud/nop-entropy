# nop-constraint 设计

**范围**：`nop-kernel` 下的 `nop-constraint` 模块、`nop-persistence` 下的 `nop-orm-constraint` 模块、`nop-xdefs` 中的 constraint xdef、Nop `IValidator` 适配层，以及可选的 projection/DTO 层。

**状态**：WI1-WI3 已落地（模型/DSL/编译/求值/IValidator 适配全套实现并有测试覆盖，v1，nop-constraint 2.0.0-SNAPSHOT）；真实求解器为 SPI（`ReferenceProofAdapter` 枚举式实现已存在但 `ConstraintEngine` 未接线）、Transition/DynamicForAll 发射路径、ORM/xbiz 自动挂接为后续工作项。

> 本目录按 AGE（Attractor-Guided Engineering）owner-doc 模式组织。设计文档是规范性文档，只描述当前有效设计；变更历史见 git 与 AI 开发记录区。

## 阅读顺序

1. [00-vision.md](00-vision.md) — 愿景、原则、非目标、成功标准。
2. [01-architecture-baseline.md](01-architecture-baseline.md) — 分层、核心对象、模块边界、依赖方向、单语义源。
3. [02-model-semantics.md](02-model-semantics.md) — 值模型、schema 适配、规则 AST、表达式、量词、outcome、集合、引用、效果边界。
4. [03-dsl-and-xdef.md](03-dsl-and-xdef.md) — XML authoring surface、xdef 文件、命名、结构验证、源码定位。
5. [04-runtime-and-integration.md](04-runtime-and-integration.md) — 编程 API、Nop 适配、XMeta/ORM、projection/DTO、异步与事实面。
6. [05-proof-and-traceability.md](05-proof-and-traceability.md) — proof lowering、verdict/disposition、witness、可追溯性、引擎能力边界。

## 文档职责

| 文档 | 职责 |
|------|------|
| `00-vision.md` | 为什么做、做什么、不做什么、成功标准 |
| `01-architecture-baseline.md` | 系统怎么分层、核心对象职责、模块与依赖方向 |
| `02-model-semantics.md` | 约束模型的值/规则/结果语义，运行时与证明共享的语义核心 |
| `03-dsl-and-xdef.md` | XML 作者面与 xdef 结构契约；不是 canonical model |
| `04-runtime-and-integration.md` | 编程入口、Nop 适配、XMeta/ORM 与 projection 的边界 |
| `05-proof-and-traceability.md` | 从 core plan 到 proof obligation 的 lowering 与证据链 |

## 与已有设计的关系

- `docs-for-ai/02-core-guides/xdef-and-xdsl.md`：xdef/xdsl 的既有使用规范。
- `docs-for-ai/02-core-guides/model-first-development.md`：XMeta/ORM 模型优先开发方式。
- `nop-kernel/nop-xdefs/.../query/filter.xdef`、`FilterBeanEvaluator`/`FilterBeanExpressionCompiler`、`QueryBean.aggregates`：authoring surface 复用 `filter-bean` 与 `QueryBean.aggregates` 字段形状，不另造过滤/聚合 DSL。
- `nop-kernel/nop-xdefs/.../record/record-mapping.xdef`：`<when>` 子节点 + `xpl-fn` 的既有 xdef 风格；约束 authoring surface 沿用该结构，when/check 只使用子节点，不提供属性简写。
- `ai-dev/design/nop-core/`：Nop 核心对象与模型边界。
- `ai-dev/design/nop-ai-agent/`：AGE owner-doc 组织方式的参考。

## 非目标

本目录不定义：

- XMeta 的类型/字段/关系描述；
- ORM 的存储映射、alias、计算属性实现；
- proof engine 的具体算法；
- 通用查询语言或报表查询语言；
- UI 规则编辑器。

这些能力分别由 XMeta、ORM、proof engine、projection/query 层和 UI 层承担。
