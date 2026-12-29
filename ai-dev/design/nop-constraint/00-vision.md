# Vision — 通用对象树约束模型

**范围**：面向任意对象树的约束模型，覆盖单对象、对象集合、嵌套对象、集合元素与跨对象事实。

**状态**：WI1-WI3 已落地（对象树约束模型 v1 实现并有测试覆盖，nop-constraint 2.0.0-SNAPSHOT）；真实求解器为 SPI（`ReferenceProofAdapter` 枚举式实现已存在但 `ConstraintEngine` 未接线），接线为后续工作项。

## 一、问题

Nop 已有 `IValidator<T>` / `IValidationErrorCollector` / `ErrorBean` 作为验证接口，也有 `validator.xdef` / `ValidatorModel` / `ModelBasedValidator` 作为扁平 checks 模型。它们适合简单字段检查，但不能表达：

- 任意对象树上的嵌套约束；
- 单对象约束与对象集合约束的统一；
- 集合整体检查（size、unique、sorted）与元素级检查（forEach）的区分；
- 可复用、可组合的约束片段（ref、allOf、anyOf、exactlyOne、when、cases）；
- 运行时验证与静态证明共享同一语义；
- 编程中直接构造、加载、执行约束模型；
- 动态条件、presence 策略、severity、waiver 等治理语义。

XMeta 是对象形状/类型的唯一描述，ORM 是存储映射/alias/计算属性；把完整约束语义塞进 XMeta 会让它同时承担类型系统、规则引擎、证明元数据和治理记录。因此需要独立的 `ConstraintModel`。

## 二、愿景

一个 **typed、composable、object-tree-first** 的约束模型：

- 约束作用于一个 subject value（单对象、标量、集合、map、union 等）；
- 对象树通过表达式导航，不把 schema 声明混进规则；
- 集合是一等 subject：集合整体检查、`ForEach` 元素检查、布尔量词分开；
- 约束片段可命名、可引用、可组合，组合语义有明确的 outcome 代数；
- 同一份编译后的 core plan 同时服务运行时 `ConstraintEngine` 与 `ConstraintProofAdapter`；
- 编程 API、XML authoring surface、Nop `IValidator` 适配层共享同一模型；
- 运行时与证明都保留可追溯的 source 位置、数据路径和 obligation 身份。

## 三、原则

1. **一个语义核心，多种表面**：XML、Java builder、Nop adapter 都编译到同一个 typed core plan；不维护第二套规则语义。
2. **subject-first**：规则绑定一个 focus value；字段/索引/key 导航是表达式的一部分，不是 schema 声明。
3. **类型化值模型**：`Missing`、`Null`、scalar、object、seq、set、map、union 区分；optional 与 nullable 区分。
4. **集合一等**：集合整体检查、元素级 `ForEach`、布尔量词是三种不同能力。
5. **组合有代数**：`AllOf`/`AnyOf`/`ExactlyOne`/`Not`/`When`/`Cases` 有明确语义；内部使用四值 `RuleResult`，公开为 outcome/applicability 投影，disposition 是独立的 post-evaluation 轴；不把 implication 当 branch value，不把 skipped/waived 当 truth value。
6. **运行时与证明共享 plan**：proof lowering 对每个 plan node 是 total function；每个封闭 node kind 有唯一 `LoweringRule`；父组合使用与运行时相同的四值代数，sound short-circuit 允许，composite violation 需要 common witness，不静默近似。
7. **效果显式**：模型是纯的；外部事实通过 `FactCall`/`IFactResolver` 进入；缺失/错误/超时事实是 `UNKNOWN`/`unprovable`，不是 fail-open。
8. **可追溯**：sourcePath/line/attr、运行时 data path、obligationId、origin chain 分开记录。
9. **Nop 适配而非替换**：`IValidator`/`IValidationErrorCollector`/`ErrorBean` 作为边界；不复用扁平的 `ValidatorModel` 作为核心。
10. **XMeta/ORM 边界**：XMeta 描述“对象是什么”，ORM 描述“如何存储”，ConstraintModel 描述“在什么条件下必须满足什么”。
11. **复用 Nop 表达面**：沿用 record 的 `<when>` 子节点风格；表达式以 `<when>`/`<expr>` 子节点 CDATA 源文本承载，复用 Nop `filter-bean`、`QueryBean.aggregates` 字段形状，不使用属性简写；canonical typed AST 是 compiler 的输出，不是作者要手写的第二套 DSL。

## 四、非目标

- 不定义对象类型系统；类型由 XMeta/schema adapter 提供。
- 不定义存储映射；不直接引用数据库列。
- 不实现 proof engine；只定义 proof adapter 契约与 obligation 语义。
- 不把 DTO projection 作为集合验证的必需步骤。
- 不照搬 GraphQL 语法；只借用 typed fragment、selection、composition 的思想。
- 不提供 UI 规则编辑器。
- 不在 v1 支持任意递归、任意跨对象 lookup、任意外部服务调用。

## 五、成功标准

- 一个单对象 fragment 可以原样通过 `ForEach` 复用到集合元素。
- 集合整体约束（size/unique/sorted）与元素级诊断路径（`items[2].sku`）同时成立。
- 空集合、`Missing`、`Null`、blank/empty、optional 的语义有明确测试。
- `AllOf`/`AnyOf`/`ExactlyOne`/`Not`/`When`/`Cases` 的 outcome 与诊断有明确规则。
- 运行时与 proof adapter 消费同一个编译后的 plan；witness 可由同一参考 evaluator 重放。
- proof lowering 对每个 plan node 有定义；缺失 `LoweringRule` 是编译/加载错误，不是运行时静默跳过。
- Java builder 的 draft 与 XML loader 经过同一个 compiler；Nop `IValidator` adapter 使用同一 canonical plan。
- 作者可以用 `<when>` 子节点、`<check><expr>` 或 `<check><filter>` 子节点、`filter-bean` 的 `<filter>` 和 `QueryBean.aggregates` 形状表达规则，不需要学习封闭的 XML 表达式树。
- XMeta/ORM 通过 SPI 接入；核心模块不依赖 ORM。
- xdef 能对 XML 作者面做结构验证；semantic validator 负责类型、引用、表达式和证明边界。

## 六、边界

v1 支持：

- 单对象、嵌套对象、`Seq`/`Set`/`Map`、union 的基本导航；
- `Check`、`AllOf`、`AnyOf`、`ExactlyOne`、`Not`、`When`、`Cases`、`Let`、`Ref`、`Focus`、`ForEach`；
- `Size`、`Unique`、`Sorted`、`Distinct`；
- presence/null/type/比较/算术/量词/聚合表达式、`Select` binder、`FactCall`、derived property；
- `<when>` 子节点、`<check><expr>`/`<check><filter>` 子节点、`filter-bean` 集合过滤、`QueryBean.aggregates` 形状的聚合；
- acyclic fragment ref；
- 运行时同步/异步入口与 Nop adapter；
- proof adapter 的受支持子集与 `unprovable` 边界。

v1 不承诺：

- 递归 fragment 的通用不动点；
- 任意跨对象 lookup 的自动证明；
- 外部服务/远程事实的证明；
- projection/DTO 的完整证明；
- 任意动态 schema 的完备证明。

这些边界在 `02-model-semantics.md` 与 `05-proof-and-traceability.md` 中展开。
