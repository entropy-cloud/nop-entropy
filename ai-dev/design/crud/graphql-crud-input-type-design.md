# GraphQL CRUD 实体 Input 类型设计

**范围**：`nop-graphql-core`、`nop-biz`、`nop-xlang`（biz-gen.xlib）、`nop-codegen`（仅规则对齐，不改模板）
**状态**：active

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. GraphQL schema 中，实体 CRUD 动作（save/update/batchUpdate/batchModify 等）的 `Map<String,Object>` 输入参数，在**被引用时**物化为从实体 xmeta 推演的 input object type，缺省命名 `{BizObjName}Input`。
2. **不新增任何注解、不新增任何 arg kind**。声明手段是 xbiz arg 上既有的 `<schema bizObjName="..."/>` 元素；推演规则是"arg 的 Java/type 为 Map 且声明了 bizObjName → 该 Map 是实体 patch 输入"。
3. Input 类型以 xmeta 为唯一语义来源，字段过滤规则与 CRUD typed API 的 `{Entity}InputBean` 完全同源（见 `ai-dev/design/crud/crud-api-codegen-design.md`）。
4. Input 类型**按需物化**：无人引用时不进入 schema 定义；多个动作引用同一实体 Input 时共享同一份 `GraphQLInputDefinition`。
5. 运行时行为不变：服务端参数仍以 `Map<String,Object>` 宽松灌入（`_chgType`、`_writeMode` 等动态 patch 键继续被吸收），类型替换只发生在 schema/introspection/codegen 视角。
6. DevDoc 等文档输出不做任何特殊处理——`DevDoc__graphql` 只是 dump 同一份 GraphQLDocument，schema 层修正后自动受益。

## 二、背景与动机

`CrudBizModel` 对外暴露的 save/update 等动作以 `Map<String,Object>` 接收实体 patch 输入。这是受 xmeta 约束的动态结构，但 GraphQL SDL 中只体现为无信息量的 `Map` 标量，导致：

- introspection / `DevDoc__graphql` 无法向客户端说明可提交哪些字段；
- GraphQL client codegen 无法为这些动作生成强类型；
- 与 crud-api 代码生成已交付的 `{Entity}InputBean` Java 契约不一致（同一语义，两种表达）。

## 三、核心设计

### 3.1 谁决定 arg 的 GraphQL 类型：BizActionModel（已验证的裁决链）

GraphQL 操作字段的参数由 xbiz 合并后的 `BizActionModel` 决定，而非反射构建结果：

`BizObjectBuilder.buildOperations` → `BizModelToGraphQLDefinition.toOperationDefinition/getArgs` → `getArgType` → `ObjMetaToGraphQLDefinition.toGraphQLType(..., input=true)`。

`getArgType` 的既有优先级：arg 的 `graphql:type` 属性 > arg 的 `<schema>`（type/bizObjName）> 缺省。反射构建的 `GraphQLBizModel` 仅作 default action 补充。因此改动集中在这条链上；纯 Java 手写动作（如接收任意 Map 的非实体方法）不走 xbiz 声明，**保持 Map 不变**。

### 3.2 声明手段：复用 `<schema bizObjName>`，载体分两处

patch 类输入 arg 分两个来源，声明分别落在对应载体上：

1. **xbiz 生成层**：`GenAbstractCrudMethods`（`nop-kernel/nop-xlang/src/main/resources/_vfs/nop/core/xlib/biz-gen.xlib`）声明的 save/update，给 `data` arg 增加既有词汇的声明：

    ```xml
    <arg name="data" type="Map<String,Object>">
        <schema bizObjName="${entityName.$simpleClassName()}"/>
    </arg>
    ```

2. **Java 反射层**：batchUpdate/batchModify 等不由 GenAbstractCrudMethods 声明、只存在于 `CrudBizModel` Java 签名（`nop-service-framework/nop-biz/src/main/java/io/nop/biz/crud/CrudBizModel.java` 的 `@Name("ids")/@Name("data")` 方法）的动作，同步提升进 `GenAbstractCrudMethods`（与 save/update 的 `xdsl:abstract="true"` 声明方式一致），并对 `data`/`common` 声明 `<schema bizObjName>`。arg 清单必须逐 arg 对齐 Java 反射语义：`svcCtx` 显式 `kind="ServiceContext"`（xbiz 路径 kind 缺省为 null，遗漏会按普通请求参数转换 IServiceContext，运行时断裂）；`ids`/`delIds` 的 mandatory 与 `ignoreUnknown` 的 @Optional 同样显式声明，避免 nonNull 校验语义静默变化。

不引入 `kind="EntityInput"` 之类的新 kind：bizObjName 由模板上下文直接给出，kind 只会重复 schema 已经表达的信息。

### 3.3 推演规则与合成器（钉死在 `BizModelToGraphQLDefinition.getArgType`）

改动词钉在 `io.nop.biz.impl.BizModelToGraphQLDefinition.getArgType`（biz 模块内、arg 声明语义所在处）。既有优先级链不变：arg 的 `graphql:type` 属性最先；在此之后、进入通用的 `ObjMetaToGraphQLDefinition.toGraphQLType` 之前插入实体输入判定：

> **arg 声明了 bizObjName（schema.bizObjName 非空，含 `this` 归一；list schema 从 itemSchema 取 bizObjName，覆盖 `List<Map>` 形态）且其 Java/type 为 Map（或 List\<Map\>）→ 返回按需物化的 `{BizObjName}Input` named type，替代标量 Map；arg 的 javaType 保持 `Map<String,Object>`。**

不把规则放进 `ObjMetaToGraphQLDefinition`：`BizActionArgModel.init` 会把 arg 的 Map type 同步进 schema.type，通用函数里 Map 分支先于 bizObjName 分支生效，在那里挂接要么永不触发、要么污染所有带 bizObjName 的 Map schema（误伤手写 xbiz）。

合成器是一个**新增的 input 版遍历器**（与 `ObjMetaToGraphQLDefinition.buildObjType` 平行；`buildObjType` 在 `input=true` 下仍产出 `GraphQLObjectDefinition`，不能直接复用）：

- 输入：bizObjName + IObjMeta + TypeRegistry；
- 输出：`GraphQLInputDefinition`，字段集 = objMeta props 中 `insertable || updatable`、排除复合字段（`a.b.c`）、排除 `ext:kind='component'` 的字段、排除 Java 类型字符串以 `io.nop.orm.component.` 开头的字段（字符串前缀判定，不引入对 nop-dao 的依赖）；to-one 关系 → `{Ref}Input` named reference、to-many → `List<{Ref}Input>`；
- 命名：缺省 `{BizObjName}Input`，命名函数以 `GraphQLNameHelper` 的 Input 后缀惯例为唯一 SSOT；
- 去重：**按语义名注册，不走 `TypeRegistry.normalizeType` 的 `_GenInput_{n}` 重命名路径**。合成前先按名字查 registry：命中即复用现有定义；同名但 fieldsSource 不同 → fail-fast 报错（两个实体争用同一 Input 名是模型缺陷，应显式暴露）；
- 递归环：自引用关系（如 parentId/children）先以空字段定义注册 `{BizObjName}Input` 占位，再填充字段；自引用字段以 named reference（nullable）指向已注册名，构建不递归展开，杜绝 StackOverflow；占位注册跳过 fieldsSource 校验，回填完成后以最终 fieldsSource 参与后续同名判定。

### 3.4 按需物化与 delta 边界

- 无 arg 引用 `{BizObjName}Input` 时，schema 中不存在该 input type；
- 引用发生后，定义随 `GraphQLDocument` 一并输出，`DevDoc__graphql`、introspection、client codegen 读到的都是同一份；
- 显式指定替代类型仍走既有最高优先级通道（arg 的 `graphql:type` 属性）；
- delta xbiz 按 arg name 合并（x:extends 语义）：delta 只覆盖 auth 等属性时，生成层的 `<schema bizObjName>` 声明保留；delta 整体重写 `<args>` 时契约要求自行携带 schema bizObjName，否则该动作回退为 Map 标量——这是显式契约，不做隐式补救。

### 3.5 运行时不变性（已核查结论 + 硬约束）

已核查：`GraphQLArgumentValidator` 只按 `argDef.getType().isNonNullType()` 判空，不按 input 字段集拒绝未知键；jsonrpc/rpc/web 各入口未发现按 GraphQL 类型名反序列化的路径，参数转换统一按 `argDef.getJavaType()`（ArgBuilders）进行。因此类型替换不影响运行时。落地后仍须以回归测试钉死该行为：

- arg 的 `javaType` 保持 `Map<String,Object>`（`BizActionArgModel` 的 type 不变），运行期参数转换仍按 javaType 宽松灌入 Map；
- 含 `_chgType`、`_writeMode`、未声明字段的 update payload 必须继续通过（回归测试断言）；
- `CrudInputBase` 的 `_chgType` / `_extAttrs` 展开语义不受影响。

## 四、拒绝了什么

1. **Java 参数注解（如 `@GraphQLEntityInput`）**：nop-api-core 是 plan-first 保护区；注解指向具体 InputBean 类则方向依赖错误（`no-api` 实体无生成类）；而意图信息在 xbiz 声明中已经完备，注解是冗余元数据。
2. **新 arg kind（`kind="EntityInput"`）**：schema bizObjName 已表达同一事实；新增 kind 需要扩展 xbiz.xdef 与 arg 处理分支，为重复信息引入新词汇。
3. **对裸 Map 做全局隐式识别**（不要求声明 bizObjName，凡 Map + 有 xmeta 即替换）：手写非实体方法（如接收任意参数 Map 的动作）会被误伤；且声明 `<schema bizObjName>` 成本极低，显式优于隐式。
4. **只改 DevDoc 输出**：SDL 会与实际执行 schema 脱节（introspection、校验、codegen 读同一份文档），属于文档造假。
5. **经 IBizObject 实例取 objMeta**：schema 构建期实例化 IBizObject 会拉重初始化链、引入顺序环风险；直接经 BizModelManager/资源加载 IObjMeta。

## 五、与已有设计的关系

- `ai-dev/design/crud/crud-api-codegen-design.md`：InputBean 的字段过滤规则与命名是本设计的同源对照面；两者都以 xmeta 为唯一语义来源。SDL `{Obj}Input` 与 Java `{Entity}InputBean` 是同一契约的两种投影。
- `docs-for-ai/02-core-guides/api-and-graphql.md` 与 `docs-for-ai/02-core-guides/api-model-and-codegen.md`：实现落地后同步使用规范。
- `ObjMetaToGraphQLDefinition` / `TypeRegistry`：合成器挂接的既有基础设施（`getType`/`registerType` 语义名注册、wrapper type 物化惯例）。
