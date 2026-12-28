# 2700 WI5 nop-constraint XMeta/ORM SPI 适配

> Plan Status: completed
> Last Reviewed: 2026-12-28
> Source: `ai-dev/backlog/nop-constraint-roadmap.md`（WI5 + M1 Exit Criteria）、`ai-dev/design/nop-constraint/01-architecture-baseline.md`（§六/§七/§八）、`ai-dev/design/nop-constraint/02-model-semantics.md`（§二.1）、`ai-dev/design/nop-constraint/04-runtime-and-integration.md`（§四）
> Related: `ai-dev/plans/2698-wi3-nop-constraint-engine.md`（completed，SPI 接口已落地）、`ai-dev/plans/2699-wi4-nop-constraint-validator-adapter.md`（completed）

## Purpose

落地 roadmap WI5：`XMetaConstraintSchema implements IConstraintSchema`（nop-constraint 内，依赖 nop-xlang）、`IPropertyResolver` 的 XMeta 适配、`nop-persistence/nop-orm-constraint` 模块（`OrmConstraintSchema`/`OrmPropertyResolver`，依赖 nop-orm 与 nop-constraint），完成 M1 Exit Criteria（XMeta alias/计算属性可用；core 不依赖 ORM）后宣告 M1。

## Current Baseline

- WI3（completed）：`IConstraintSchema`/`IPropertyResolver` 接口在 `io.nop.constraint.core.spi`（engine 导航消费），`PlainObjectConstraintSchema`/`PlainObjectPropertyResolver` 默认实现在 `core.spi.plain`；roadmap WI5 条目已注明"接口归 WI3，本 WI 交付 XMeta/ORM 适配"。
- WI4（completed）：adapter/mapper/i18n 全链路绿（226/0/0）；adapter 经 context 使用 engine。
- `nop-persistence/pom.xml` 现有模块（`nop-orm` 等，roadmap Evidence #9）；`nop-orm-constraint` 不存在。
- XMeta 是对象形状/类型唯一 owner（01 §六）：`IConstraintSchema` 只是只读 facade，不能声明类型；`IPropertyResolver` 解析逻辑属性名/alias/计算属性，不定义类型。
- nop-constraint 依赖集（WI0 守卫）：nop-api-core/nop-commons/nop-core/nop-xlang——`XMetaConstraintSchema` 放 nop-constraint 不需要新依赖；`nop-orm-constraint` 是新 Maven 模块，依赖 nop-orm + nop-constraint，守卫测试只管 nop-constraint 自身 pom。
- XMeta 模型 API（已核实 live code）：`io.nop.xlang.xmeta` 的 `ISchema`（extends ISimpleSchema/IListSchema/IMapSchema/IObjSchema/IUnionSchema）+ `SchemaKind`（SIMPLE/LIST/MAP/OBJ/UNION）；`IObjSchema.getProps()` → `IObjPropMeta`（`getSchema()`/`isMandatory()`）；union 有 `getSubTypeProp()`/`getOneOf()`/`getSubSchema(type)`；计算属性经 `<getter>xpl-fn:(entity,args,propMeta)=>any`（schema/obj-schema.xdef:168-171）；optional 只有 `mandatory` 一个标志。ORM：`IEntityPropModel.getAliasPropPath()` + `OrmEntityModel.getAliasPropPath(alias)`、`OrmComputePropModel.getValue/isMandatory`；测试先例 `TestOrmComputePropModel`（纯模型级，无 DB）与 `TestXMetaRef`（XDefinitionParser+XDefToObjMeta 加载）。适配器一律面向 `ISchema`/`IEntityPropModel` 接口编程，不绑生成类。

## Goals

- `XMetaConstraintSchema` 从 XMeta 模型提供只读 kind/member/optional/null/union-tag/element-type 查询；alias/计算属性经 XMeta `IPropertyResolver` 适配可用。
- `nop-orm-constraint` 模块建立（模块边界按 roadmap WI0 注：本 WI 建立），`OrmConstraintSchema`/`OrmPropertyResolver` 落地；`nop-orm` 不依赖 nop-constraint。
- `ConstraintModel.derivedProperties` 的 resolver 契约可用（声明优先、resolver 兜底——WI3 已实现，本计划以 XMeta/ORM resolver 实证）。
- `targetType`/`schema` 引用解析：调用方可经 `ConstraintValidationContext.schemaResolver` 接入 XMeta/ORM schema（WI3 已留钩子），本计划提供 XMeta 侧的 resolver 构造（如 `XMetaConstraintSchemas.forMeta(...)`/按 schema id 解析的最小注册）。

## Non-Goals

- 不在 `IConstraintSchema`/`IPropertyResolver` 中引入类型定义；不把约束塞进 XMeta。
- 不修改 nop-orm 自身；`nop-orm-constraint` 只做只读适配。
- proof 面（WI6+）不涉及；derived property 的 proof opaque 语义归 WI6。

## Scope

### In Scope

- `io.nop.constraint.xmeta`（nop-constraint 内）：`XMetaConstraintSchema`、`XMetaPropertyResolver`、schema resolver 构造辅助（XMeta 模型 → SPI 的只读映射：kind 判定 scalar/object/seq/set/map/union、member 列表与 optional/null、union tag/branches、collection element type、alias/计算属性经 XMeta 既有机制解析）。
- 新模块 `nop-persistence/nop-orm-constraint`：parent=nop-persistence，依赖 nop-orm + nop-constraint；`io.nop.orm.constraint.OrmConstraintSchema`（ORM 实体模型 → SPI）、`OrmPropertyResolver`（alias/计算列/存储映射属性名解析）；模块注册进 `nop-persistence/pom.xml`。
- 测试：XMeta 适配（kind/member/optional/null/union tag/alias/计算属性）；ORM 适配（entity model 属性、alias、optional/null；H2 或纯模型级测试，按 WI1-WI4 惯例优先模型级）；derived property resolver 契约实证（声明定义优先于 resolver 的已有引擎行为 + XMeta resolver 兜底）；core 不依赖 ORM 的守卫断言（依赖守卫测试已覆盖，本计划补 ORM 侧反向断言：nop-orm-constraint 依赖 nop-orm+nop-constraint）。

### Out Of Scope

- proof（WI6+）；`nop-orm` 自身改动；动态 schema 的完备证明；文档收口（WI12）。

## Execution Plan

### Phase 1 - XMeta 适配（nop-constraint 内）

Status: completed
Targets: `io.nop.constraint.xmeta`、测试

- Item Types: `Feature`

- [x] `XMetaConstraintSchema` + `XMetaPropertyResolver`（XMeta → SPI 只读映射）。映射规则钉死：kind 按 SchemaKind 1:1（XMeta 无独立 SEQ/SET kind，LIST 两者共用，SET 判定由运行时值分类或 elementType 补充，测试不得断言 XMeta 来源的 SET kind）；`mandatory=false → isOptional=true 且 isNullable=true`（XMeta 无独立 nullable 标志，单一映射规则记录在类 javadoc）；union tag 经 `subTypeProp` + oneOf 子 schema 的 typeValue
- [x] schema resolver 构造辅助（经 `ConstraintValidationContext.schemaResolver` 接入）
- [x] XMeta 适配测试（kind/member/optional/null/union+subTypeProp fixture/alias/计算属性）；`<getter>` 带参调用显式策略（v1 拒绝带参计算属性并报错，不静默跳过）；`elementType/keyType/propertyType` 未知时返回 `TypeRef.DYNAMIC` 的 fallback 断言

Exit Criteria:

- [x] XMeta alias 与计算属性经 `IPropertyResolver` 解析可用（引擎导航断言：alias 名可 Nav、计算属性可求值）
- [x] kind/member/optional/null/union tag 映射测试通过（与 XMeta live 模型一致）
- [x] 编译与测试经 nop-ib check 通过（pom 新增后如 model 过期，`~/nop-ib/bin/ib-run model refresh` 恢复快路径）
- [x] No owner-doc update required（SPI 契约见设计 04 §四）
- [x] 当日 daily log 更新

### Phase 2 - nop-orm-constraint 模块与 ORM 适配

Status: completed
Targets: `nop-persistence/nop-orm-constraint`、`nop-persistence/pom.xml`、测试

- Item Types: `Feature`

- [x] 新模块 pom + 注册（依赖 nop-orm + nop-constraint + junit test）
- [x] `OrmConstraintSchema`/`OrmPropertyResolver`
- [x] ORM 适配测试（纯模型级：IEntityModel/IEntityPropModel 属性/alias/optional/null）+ derived resolver 契约实证 + 依赖方向断言 + DYNAMIC fallback 断言

Exit Criteria:

- [x] `nop-orm-constraint` 在 nop-persistence reactor 中编译，ORM 属性/alias 解析测试通过
- [x] `nop-orm` 不依赖 nop-constraint（依赖方向断言）；nop-constraint 守卫测试不回归
- [x] derived property resolver 契约实证（声明优先 + ORM resolver 兜底）测试通过
- [x] 编译与测试经 nop-ib check 通过；`scan-hollow-implementations --module nop-orm-constraint --severity high` exit 0
- [x] No owner-doc update required
- [x] 当日 daily log 更新

## Closure Gates

> 本计划关闭前所有条目必须 `[x]`。

- [x] Phase 1/2 Exit Criteria 全部 `[x]` 且 Phase Status `completed`
- [x] **接线验证**：XMeta/ORM resolver 被 engine 真实消费（经 context.schemaResolver 的集成测试，非仅类存在）
- [x] **无静默跳过**：不支持的 XMeta/ORM 形状显式报错或明确映射，不留空方法体
- [x] **Anti-Hollow Check**：audit 验证 alias/计算属性经真实 XMeta/ORM 模型解析（红绿矩阵）
- [x] `scan-hollow-implementations --module nop-orm-constraint --severity high` exit 0（nop-constraint 侧不回归）
- [x] M1 Exit Criteria（roadmap 139-140 行）逐条达成并在 roadmap 宣告 M1
- [x] roadmap WI5 状态更新（勾选需独立 closure audit）
- [x] `ai-dev/logs/` 收口条目已写入
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2700-wi5-nop-constraint-xmeta-orm-spi.md --strict` 退出码 0
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 交付 commit（不与其它计划产物混入）

## Closure

Status Note: WI5 全部交付物落地并经独立 closure audit PASS（auditor 自跑 fresh forced 双 run：nop-constraint 246/0/0、nop-orm-constraint 24/0/0；映射规则/纯度/接线/守卫逐项实证）。M1 Exit Criteria 全部达成并在 roadmap 宣告。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `closure-auditor-5`（fresh session，未参与起草/执行）
- Evidence:
  - 映射规则钉死项全部实证：SchemaKind 1:1（SET 断言仅经运行时值分类）；mandatory→optional+nullable javadoc+双极性测试；union subTypeProp+typeValue fixture；arg-getter 显式拒绝；两模块 DYNAMIC fallback 断言
  - SPI 纯度：适配器只读、无私有约定破坏、nop-constraint main 无 orm import、nop-orm pom 无 constraint 引用（+守卫测试）
  - 接线验证：TestXMetaEngineIntegration/TestOrmConstraintEngineIntegration 经 context.schemaResolver 真实走 engine；derived 声明优先/resolver 兜底双侧实证
  - 审计者独立 fresh run：246/0/0 与 24/0/0（job-my7dlqa8-54/-53）；commit 640305046a 卫生核对 20 文件无外来
  - Coordinator 补充收口：nop-constraint 已正式纳入 nop-bom dependencyManagement（此前审计者误判已存在——git show HEAD 证实无该条目）；nop-orm-constraint pom 移除冗余 version pin 改由 BOM 管理，scoped test 重跑 exit 0（job-my7dlqa8-57）；full-reactor check 中 nop-dao 3 个失败（dialect 快照/trace 字段）为其它工作线既有红，与本改动面无关
  - Watch（非阻塞）：XMetaConstraintSchema.keyType 恒为 DYNAMIC（XMeta 仅记录 mapKeyAttr），已在代码 javadoc 记录
Follow-up:

- BOM 管理下 pin 已移除；无 remaining plan-owned work
## Non-Blocking Follow-ups

- union/复杂类型在具体业务 XMeta 上的覆盖面：watch-only residual（以测试覆盖的形状为契约边界）。
- keyType 恒 DYNAMIC（XMeta 无 map key 类型声明）：watch-only，代码 javadoc 已记录。

