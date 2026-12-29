# nop-constraint — 通用对象树约束模型

## 功能概览

nop-constraint 是一个 **typed、composable、object-tree-first** 的约束模型：约束作用于任意对象树的 subject value（单对象、标量、集合、Map、union），一份编译后的 canonical plan（`ConstraintModel`）同时服务运行时求值与静态证明。与既有 `validator.xdef` 扁平 checks 模型互补；XMeta 描述"对象是什么"，ORM 描述"如何存储"，ConstraintModel 描述"在什么条件下必须满足什么"。

- 单对象/嵌套对象/集合（`Size`/`Unique`/`Sorted`/`Distinct`）与元素级 `forEach` 诊断
- 组合语义有明确四值代数：`AllOf`/`AnyOf`/`ExactlyOne`/`Not`/`when`/`cases`（内部 `RuleResult` 四值，公开为 outcome/applicability，waiver/disposition 独立成轴）
- 表达式 authoring 复用 Nop 表达面：`<when>`/`<expr>` 子节点 CDATA 源文本、`filter-bean`、`QueryBean.aggregates` 字段形状；compiler 保守 lower 到封闭 typed AST，不能 lower 的形式为 runtime-only `OpaqueExpr`（proof 返回 `UNPROVABLE`）
- 静态证明：plan → obligation 的 total lowering + 参考 proof adapter（`PROVED`/`VIOLATED(witness)`/`UNPROVABLE(reason)`），witness 可重放
- 可选 DTO projection 层与 XMeta/ORM SPI 集成

模块位置：`nop-kernel/nop-constraint`、`nop-persistence/nop-orm-constraint`（ORM adapter）、`nop-xdefs` 的 `nop/schema/constraint/` xdef。

## 核心入口

| 入口 | 职责 |
|------|------|
| `ConstraintModelCompiler` | 编译/语义验证入口：接受 `ConstraintDslModel`（XML 路径）或 `ConstraintModelDraft`（Java builder 路径），产出不可变 `ConstraintModel` |
| `ConstraintModelManager` | 按资源路径 + mtime 缓存编译后的 `ConstraintModel`，资源变化即失效 |
| `ConstraintEngine` | 纯求值器：`validate(value, model, context)` / `validateAsync(...)`，返回 `ConstraintResult`；不写 collector、不应用 waiver |
| `ConstraintIValidatorAdapter<T>` | Nop `IValidator<T>` 适配器：构造时绑定 `ConstraintValidationContext`，写 `IValidationErrorCollector`、映射 `ErrorBean`、应用 disposition/unknownPolicy |
| `ConstraintModelBuilder` | 编程构造 `ConstraintModelDraft`；draft 必须经 compiler 验证才能得到 canonical plan |
| `ConstraintObligationLowerer` / `ConstraintObligationRegistry` | plan → proof obligation 的 total lowering；每个封闭 node kind 必须注册 `LoweringRule` |
| `ReferenceProofAdapter` | v1 参考 proof adapter SPI 实现：有限枚举 ground domain/参数域的完备枚举求解，`Invariant` 用自带封闭解释器求值 |
| `ProjectionEvaluator` / `ProjectionConstraintInliner` | 可选 DTO projection：从源对象树计算 DTO；projection 字段以 declared derived property 形式内联进约束模型副本后走同一 compiler |
| `XMetaConstraintSchema` / `XMetaPropertyResolver` | XMeta SPI 适配（`IConstraintSchema`/`IPropertyResolver`） |
| `OrmConstraintSchema` / `OrmPropertyResolver` | ORM SPI 适配（`nop-persistence/nop-orm-constraint`） |

## Authoring surface

XML 模型文件类型为 `constraint.xml`，schema 为 `/nop/schema/constraint/constraint-model.xdef`；注册文件 `nop-kernel/nop-constraint/src/main/resources/_vfs/nop/core/registry/constraint.register-model.xml`（`RegisterModelDiscovery` 在启动期自动扫描，经 `ResourceComponentManager` 加载，XDSL registry 缓存 `ConstraintDslModel`）。

- 根元素 `<constraintModel>`：`targetType`（XMeta 类型）、`schema`、params、facts、derivedProperties、fragments（`<constraintSet>`）、root rule。
- 规则节点：`<constraint>`（id/code/message/severity）+ `<when>` guard 子节点、`<check>`（恰好一个 `<expr>` 或 `<filter>` 谓词子节点）、`<allOf>`/`<anyOf>`/`<exactlyOne>`/`<not>`/`<cases>`/`<let>`/`<ref>`/`<focus>`/`<forEach>`/`<collectionCheck>`。
- `<when>`/`<expr>` 只接受子节点 CDATA 表达式源文本，不使用属性简写；表达式可访问 `$this`、`$root`、params、let/forEach 变量。
- `<filter>` 复用 `filter-bean`（`xdef:ref="filter.xdef"`）；`<aggregate>` 复用 `QueryBean.aggregates` 字段形状（`count`/`sum`/`min`/`max`）。

完整语义（值模型、组合表、proof lowering、verdict/witness）以 AI 开发记录区的 nop-constraint 设计目录为准（Vision / Architecture Baseline / Model Semantics / DSL & XDef / Runtime & Integration / Proof & Traceability；按 docs-for-ai 边界规则此处不直接链接 ai-dev 路径）。

## Java API 速览

```java
// XML 路径：XDSL registry 加载 ConstraintDslModel 后编译
ConstraintModel model = ConstraintModelManager.defaultInstance().compile("/app/order.constraint.xml");

// 编程路径：builder -> draft -> 同一 compiler
ConstraintModel model2 = ConstraintModelCompiler.compile(draft);

// 纯求值
ConstraintResult result = ConstraintEngine.validate(value, model, context);

// Nop IValidator 适配
new ConstraintIValidatorAdapter<>(model, context).validate(value, collector);
```

## 验证方式

模块测试集中在 `nop-kernel/nop-constraint/src/test/java`（model/core/engine/proof/conformance 包，`io.nop.constraint.conformance` 为 XML 全链路 conformance 套件）与 `nop-persistence/nop-orm-constraint/src/test/java`。编译/测试统一走 nop-ib 服务（见 `../02-core-guides/incremental-build.md`），例如 `~/nop-ib/bin/ib-run test -pl nop-kernel/nop-constraint --json`。

## 源码锚点

| 组件 | 路径 |
|------|------|
| 编译器 | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/core/ConstraintModelCompiler.java` |
| DSL lowerer / expr lowerer | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/core/ConstraintDslLowerer.java` + `ConstraintExprLowerer.java` |
| 编译结果缓存 | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/core/ConstraintModelManager.java` |
| 求值引擎 | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/core/engine/ConstraintEngine.java` |
| IValidator 适配 | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/nop/ConstraintIValidatorAdapter.java` |
| proof lowering / 参考 adapter | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/core/proof/ConstraintObligationLowerer.java` + `ReferenceProofAdapter.java` |
| projection | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/projection/ProjectionEvaluator.java` + `ProjectionConstraintInliner.java` |
| XMeta / ORM SPI | `nop-kernel/nop-constraint/src/main/java/io/nop/constraint/xmeta/` + `nop-persistence/nop-orm-constraint/src/main/java/io/nop/orm/constraint/` |
| xdef | `nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/constraint/` |
| 注册文件 | `nop-kernel/nop-constraint/src/main/resources/_vfs/nop/core/registry/constraint.register-model.xml` + `nop-kernel/nop-constraint/src/main/resources/_vfs/nop/core/registry/projection.register-model.xml` |

## 相关文档

- nop-constraint 设计目录（AI 开发记录区，含 Vision / Architecture Baseline / Model Semantics / DSL & XDef / Runtime & Integration / Proof & Traceability 与 README 阅读顺序；按 docs-for-ai 边界规则此处不直接链接） — 规范性设计以该目录为准
- `../02-core-guides/xdef-and-xdsl.md` — xdef/xdsl 使用规范
- `../02-core-guides/model-first-development.md` — XMeta/ORM 模型优先开发
