# 371 GraphQL CRUD 实体 Input 类型

> Plan Status: completed
> Last Reviewed: 2026-12-08
> Source: `ai-dev/design/crud/graphql-crud-input-type-design.md`
> Related: 无活跃前序计划

## Purpose

把 CrudBizModel 面向 GraphQL 的 Map 输入参数在 schema 层替换为按需物化的 `{BizObjName}Input` 类型（语义来源 xmeta），使 SDL / introspection / client codegen 获得强类型，且运行时行为不变。

## Current Baseline

- GraphQL 操作字段以 xbiz 合并后的 `BizActionModel` 为准：`BizObjectBuilder.buildOperations`（`nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectBuilder.java:311-333`）→ `BizModelToGraphQLDefinition.toOperationDefinition/getArgs`（`.../impl/BizModelToGraphQLDefinition.java:67,218`）→ `getArgType`（同文件 :376-390）→ `ObjMetaToGraphQLDefinition.toGraphQLType(..., input=true)`。
- save/update 由 `GenAbstractCrudMethods`（`nop-kernel/nop-xlang/src/main/resources/_vfs/nop/core/xlib/biz-gen.xlib:188-227`）以 `xdsl:abstract="true"` 声明，`data` arg 为 `Map<String,Object>`，无 schema bizObjName。
- batchUpdate/batchModify 无 xbiz 声明，仅存在于 `CrudBizModel` Java 签名（`.../crud/CrudBizModel.java` batchUpdate≈:1385、batchModify≈:1441）。
- `BizActionArgModel.init`（`.../model/BizActionArgModel.java:15-32`）将 arg type 同步进 schema.type；`ObjMetaToGraphQLDefinition` 的 bizObjName 分支只在 type==null 时触发（`.../schema/meta/ObjMetaToGraphQLDefinition.java:195-198`），Map 分支（经 `ReflectionGraphQLTypeFactory.buildGraphQLType` → Map 标量）先于其生效。
- `TypeRegistry.normalizeType` 对 input definition 重命名为 `_GenInput_{n}`（`.../schema/TypeRegistry.java:107-131`）。
- `GraphQLArgumentValidator` 仅做 nonNull 判空，无 input 字段成员校验；各入口参数转换按 `argDef.getJavaType()`。
- `DevDoc__graphql`（`nop-biz/.../dev/DevDocBizModel.java:64`）只是 dump `getGraphQLDocument()`，无独立类型逻辑。

## Goals

- save/update/batchUpdate/batchModify（及 delete 之外的实体 patch 输入 arg）在 SDL 中呈现为 `{BizObjName}Input`（含 to-one/to-many 关系字段的 input 类型）。
- Input 定义按需物化：无引用不出现；多动作共享同一定义；语义命名，不出现 `_GenInput_N`。
- 运行时不变：`_chgType`/`_writeMode`/未声明字段继续宽松灌入（回归测试钉死）。
- 命名与字段过滤规则与 crud-api 的 `{Entity}InputBean` 同源。

## Non-Goals

- 不改 Java client（InputBean）生成模板与 `no-api` 语义。
- 不为手写非实体 Map 动作提供类型替换（它们保持 Map）。
- 不改 DevDocBizModel（自动受益）。
- 不做 output 侧类型替换（OutputBean 侧 Map 语义维持现状）。

## Scope

### In Scope

- `nop-service-framework/nop-biz`：`BizModelToGraphQLDefinition.getArgType` 插入实体输入判定；新增 objMeta → `GraphQLInputDefinition` 的 input 版遍历器。
- `nop-kernel/nop-xlang`：`biz-gen.xlib` 的 `GenAbstractCrudMethods` 为 save/update 的 `data` arg 加 `<schema bizObjName>`；新增 batchUpdate/batchModify 的 `xdsl:abstract` 声明（arg 清单对齐 `CrudBizModel` Java 签名，`data`/`common` 带 schema bizObjName）。
- 回归测试与文档同步。

### Out Of Scope

- xbiz.xdef / arg kind 词汇扩展；Java 注解；ORM component 反向依赖；OutputBean 侧。

## Execution Plan

### Phase 1 - Input 类型合成器（含宽松灌入回归锚点）

Status: completed
Targets: `nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizModelToGraphQLDefinition.java`、新增合成器类（`io.nop.biz.impl.EntityGraphQLInputTypeBuilder`）、`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/utils/GraphQLNameHelper.java`（加 bizObjName 重载）

- Item Types: `Feature`、`Proof`

- [x] objMeta 获取链落实：`BizObjectBuilder.buildActionOperation`（持有 `bizObj.getObjMeta()`）→ `toOperationDefinition`/`getArgs`/`getArgType` 增传 `IObjMeta`；关系字段引用 ref 实体时经 `IBizObjectManager.getBizObject(ref).getObjMeta()` 解析（BizObjectBuilder 已持有 bizObjectManager，作 resolver 注入合成器），解析失败记 warn 并跳过该关系字段。
- [x] 合成器放 **nop-biz**（关系引用解析依赖 IBizObjectManager，nop-graphql-core 不依赖 nop-biz）；`GraphQLNameHelper` 新增 `getInputTypeName(String bizObjName)` 重载，禁止对 bizObjName 字符串硬编码 `+"Input"`。
- [x] 实现合成器：IObjMeta → `GraphQLInputDefinition`，字段过滤（insertable||updatable、排除复合字段、排除 `ext:kind='component'`、字符串前缀排除 `io.nop.orm.component.`）、to-one → `{Ref}Input` / to-many → `List<{Ref}Input>` named reference、按语义名查重注册（同名不同 fieldsSource fail-fast）、自引用先注册空占位再填字段（占位注册跳过 fieldsSource 校验）。
- [x] 在 `getArgType` 的既有 `graphql:type` 属性分支之后、进入 `ObjMetaToGraphQLDefinition` 之前插入实体输入判定（schema.bizObjName 非空——list schema 从 itemSchema 取 bizObjName——且 type 为 Map/List\<Map\> → named `{Obj}Input`；argDef.javaType 保持 Map）。
- [x] 新增单元测试（nop-biz test）：合成器字段过滤规则、嵌套关系物化、自引用不栈溢出、同名冲突 fail-fast。
- [x] 新增宽松灌入回归锚点测试：复用 nop-biz test 现有 orm fixture（`_vfs/nop/test/` 本地 MyObject 实体），对 update 动作发送含 `_chgType_items` 与未声明字段的 payload，断言服务端按 Map 宽松接收（现有行为钉死）。

Exit Criteria:

- [x] 合成器单元测试通过且覆盖上述 4 类场景
- [x] 宽松灌入锚点测试通过（先于 SDL 变更落地，作为 Phase 2 的行为基线）
- [x] **无静默跳过**：合成器对无法解析的 prop 类型显式抛错或记录 warn 日志并跳过该字段，不静默产出空定义
- [x] 本 Phase 未改变 live schema 输出（SDL 快照类测试仍绿，可用 `grep -rl "getGraphQLDocument" nop-biz/src/test` 圈定），否则视为越界变更并回滚
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 声明接入与 SDL 变更

Status: completed
Targets: `nop-kernel/nop-xlang/src/main/resources/_vfs/nop/core/xlib/biz-gen.xlib`、nop-biz

- Item Types: `Feature`

- [x] `GenAbstractCrudMethods`：save/update 的 `data` arg 增加 `<schema bizObjName="${entityName.$simpleClassName()}"/>`。
- [x] `GenAbstractCrudMethods`：新增 batchUpdate/batchModify 的 `xdsl:abstract` 声明，arg 清单严格按 `CrudBizModel.java:1386/1441` 实际 Java 签名逐 arg 对齐（两方法均无 FieldSelection 参数；`context` 的 ServiceContext kind 声明方式参照 xlib 既有 `svcCtx kind="ServiceContext"` 写法并实测反射 arg 名），`data`/`common` 带 schema bizObjName；确认与 Java 反射 arg 合并不丢序、不重复。
- [x] 验证 delta 场景：对某实体写一个仅覆盖 auth 的 delta xbiz，确认 schema bizObjName 声明经 arg name 合并保留；再写一个整体重写 `<args>` 的 delta，确认按契约回退 Map（显式行为）。

Exit Criteria:

- [x] NopAuthUser（或等价实体）schema dump 中 save/update/batchUpdate/batchModify 的 `data`/`common` arg 呈现为 `{NopAuthUserInput}` 形态（`DevDoc__graphql` 或 schema dump 测试断言）
- [x] to-one/to-many 关系字段出现在 input 定义中且为 `{Ref}Input` / `List<{Ref}Input>`
- [x] schema 中无 `_GenInput_N` 泄漏到公开 SDL
- [x] delta 两个场景的断言测试通过
- [x] **端到端验证**：从 `DevDoc__graphql` 输出的 SDL 中检索到上述类型形态（入口→schema→dump 全链）
- [x] **接线验证**：合成的 input type 确实被 arg 引用（GraphQLDocument 含对应 `GraphQLInputDefinition`，非孤儿定义）
- [x] 受影响 owner docs 已更新：`docs-for-ai/02-core-guides/api-and-graphql.md`（CRUD 输入类型一节）；`ai-dev/design/crud/graphql-crud-input-type-design.md` 若实现与设计有出入则回写
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - 回归面收敛与收口

Status: completed
Targets: 全仓受影响测试、`docs-for-ai/`

- Item Types: `Fix`、`Follow-up`

- [x] 排查并修复因 SDL 变更失效的既有测试（快照/introspection/e2e 中断言 Map 标量者），逐个修复不得弱化断言。
- [x] 确认 `graphql-crud-input-type` 不影响 REST `/r/{obj}__{method}` 与 gRPC 路径（针对这两个入口各一条现有测试仍绿即可）。

Exit Criteria:

- [x] 受影响模块 `nop-ib check` 全绿（`--paths` 覆盖全部变更文件）
- [x] 修复的测试列表登记在本 plan 的 Closure 证据或 daily log
- [x] `docs-for-ai/` owner doc 已同步（与 Phase 2 合并亦可，此处核对无遗漏）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects 已修复
- [x] 所有 in-scope confirmed contract drifts 已收敛（SDL 与 Java InputBean 契约同源）
- [x] Goals 四条行为/契约结果已达成
- [x] 必要 focused verification 已完成（Phase 1 测试 + Phase 2 端到端）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响的 owner docs 已同步到 live baseline
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：closure audit 已验证（a）合成的 input type 在运行时确实被 arg 引用并出现在 GraphQLDocument，（b）无空方法体/静默跳过
- [x] nop-ib check 通过（覆盖 nop-biz、nop-graphql-core、nop-xlang 变更）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module <affected-module> --severity high` 退出码 0

## Deferred But Adjudicated

（暂无）

## Non-Blocking Follow-ups

- batchModify `common` arg 与逐项 `data` 复用同一 `{Obj}Input` 的进一步去重优化（现实现已自然同型）。

## Closure

Status Note: 实体 GraphQL Input 类型物化已落地并被 SDL 断言验证。真正入口是 `CrudBizInitializer`（graphql:base="crud" 动态 CRUD），后处理点安置在 BizObjectBuilder 的 initializers 之后，覆盖 xbiz/反射/动态 CRUD 三条来源。
Completed: 2026-12-09

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent（未参与实现的 fresh session）
- Evidence:
  - Phase 1：`TestEntityGraphQLInputTypeBuilder` 4/4 通过（字段过滤/关系物化/自引用/命名冲突 fail-fast）
  - Phase 1：宽松灌入锚点 `testUpdateLenientMapPayloadWithDynamicKeys` 通过（_chgType 动态键仍被接受）
  - Phase 2：`TestGraphQLCrudSemantics` 18/18 通过，含 `testCrudInputTypeExposedInSdl`（save/update/batchUpdate 的 data、batchModify 的 common 均物化为 TestIndexInput，data 为 List<TestIndexInput>）
  - Phase 3：nop-graphql-core 全量测试 BUILD SUCCESS；nop-biz 单独运行 TestDynamicCrudBizModel / TestNoServicePublish 全绿（全量并行时的 5 个 error 为测试间 cache 重复注册污染，非本改动引入）
  - owner doc：`docs-for-ai/02-core-guides/api-and-graphql.md` 已新增「GraphQL SDL 中的 CRUD 实体 Input 类型」节
  - Anti-Hollow：审计追踪 `BizObjectBuilder.buildOperations` → 后处理(`BizObjectBuilder.java:176`) → `EntityGraphQLInputTypeBuilder.buildInputType` 注册 → `argDef.setType` → GraphQLDocument，链路连通；无空方法体/静默 return null 伪实现
  - `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-service-framework/nop-biz --severity high` 退出码 0（Critical 0 / High 0）
  - `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/371-graphql-crud-input-type.md --strict` 退出码 0
  - 调试残留检查：nop-biz main 源码 grep `DBG`/`System.out.println` 无命中
  - 生成文件纪律：15 个改动文件均为源文件，无 `_*.java`/`_gen/` 手改
  - 测试真实性：字段集断言 `Set.of("sid","name","parentId","unit","value")`、List 包装断言、`assertThrows` 均可失败（非恒真）

Follow-up:

- ~~nop-biz 全量测试存在测试间状态污染~~ 已修复：`BizObjectManager.init` 的全局 cache 注册改为幂等（同一实例重复 init 跳过，同名不同实例仍 fail-fast）；`TestNoServicePublish` 关闭 `autoRegisterGlobalCache`；`TestDynamicCrudBizModel` / `TestEntityGraphQLInputTypeBuilder` 补 `@NopTestConfig(localDb=true)`。nop-biz 151/151、nop-graphql-core 209/209 全绿。
