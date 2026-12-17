# GraphQL 与 API 默认模式

当前仓库中，GraphQL / API 层默认建立在 BizModel 之上。

## 默认结论

1. 普通 API 能力优先通过 BizModel 暴露。
2. 查询使用 `@BizQuery`，修改使用 `@BizMutation`。
3. 不要把旧式直接 `dao()` 示例当作当前 GraphQL 默认模板。
4. 返回复杂结构时优先 `@DataBean` DTO，而不是 `Map<String, Object>`。
5. 扩展返回字段时优先 `@BizLoader`；字段不存在时优先 Delta + `@BizLoader(autoCreateField = true)` + `@LazyLoad`。
6. **Nop 平台内置 BizModel 对象名以 `Nop` 为前缀**（如 `NopAuthUser`、`NopCodeIndex`），用于与用户业务对象区分，避免 GraphQL 类型名冲突。用户自定义 BizModel 不需要 `Nop` 前缀。
7. **GraphQL 已是通用 API 暴露协议，无需额外引入 MCP。** Nop 平台的 BizModel + GraphQL 体系天然支持所有 AI 客户端（Claude Code、Cursor、Codex 等）通过 GraphQL 查询消费数据。MCP 协议仅在与外部非 Nop 系统集成时才需要考虑，平台内部模块一律不新增 MCP Server。

## 统一请求分发模型

**核心原理：Nop 平台的所有 HTTP 入口都是同一个 `IGraphQLEngine` 的薄适配层。** 无论前端通过哪种路径调用，最终都由 GraphQL 引擎按 operationName 路由到同一个 BizModel 方法。BizModel 方法不需要关心调用来源。

```text
          POST /graphql          ┌──────────────────┐
       (GraphQL query string)    │                  │     ┌───────────┐
  ┌─────────────────────────────▶│                  │     │ BizModel  │
  │                              │                  │────▶│ 方法       │
  │   GET|POST /r/{opName}       │                  │     │ @BizQuery │
  ├─────────────────────────────▶│  IGraphQLEngine  │     │ @BizMutation
  │   (REST, 返回 JSON)           │                  │     └───────────┘
  │                              │  (统一分发引擎)    │
  │   GET|POST /p/{opName}/path  │                  │
  ├─────────────────────────────▶│  按 operationName │
  │   (内容感知, 支持二进制响应)    │  路由到 BizAction │
  │                              │                  │
  │   POST /px/{svc}/{method}    │                  │
  ├─────────────────────────────▶│  (代理 RPC)       │
  │   (分布式服务代理)             │                  │
  │                              │                  │
  │   POST /jsonrpc              │                  │
  └─────────────────────────────▶│  (JSON-RPC 2.0)  │
                                 └──────────────────┘
```

### operationName 命名约定

所有入口共用同一个 operationName 命名规则（由 `GraphQLNameHelper.getOperationName()` 定义）：

```
{bizObj}__{method}
```

其中 `__` 是常量 `GraphQLConstants.OBJ_ACTION_SEPARATOR`。例如 `NopAuthUser__findPage` 表示调用 `NopAuthUser` BizModel 的 `findPage` 方法。

### 废弃 AI Chat API

`IAiChatService` (nop-ai-core) 及相关类（`IAiChatSession`、`IAiChatFunctionTool`、`IAiChatToolSet`、`AiChatOptions` 等）已标记 `@Deprecated(forRemoval=true)`。
迁移目标：`IChatService` (nop-ai-api) 及 `nop-ai-toolkit` 中的对应类型（`IToolDefinition`/`IToolExecutor`/`IToolManager`）。

**Deprecation 语义（P2-MA3-04 裁定，2026-07-31）**：这些接口仍是 core 内部 legacy chat 管线（`DefaultAiChatService`/`AbstractAiChatSession`/`AiCommand`、task 引擎 `ai:toolSet`）的活动主干——`@Deprecated(forRemoval=true)` 表示"将被新 AI API 替代"，**不是"可删除"**；全量迁移属未来 major 版本工作，在新代码中使用 `IChatService`/`ChatOptions` 与新 tool 接口。

### 各 HTTP 入口对比

| 入口 | HTTP 方法 | operationName 格式 | 响应类型 | 适用场景 |
|------|----------|-------------------|---------|---------|
| `/graphql` | POST | GraphQL query string 内的 field name | JSON（GraphQL response envelope） | 前端页面默认入口；支持 selection（字段选择）、多操作批量、relation 嵌套查询 |
| `/r/{opName}` | GET / POST | `{bizObj}__{method}` | JSON（`ApiResponse`） | REST 风格单操作调用；E2E 测试、外部系统集成、curl 调试 |
| `/p/{opName}[/path]` | GET / POST | `{bizObj}__{method}` + 可选 `/{path}` 后缀 | 内容感知（支持二进制/文件/流/自定义 contentType） | 文件下载、Excel 导出、PDF 生成、图片返回等需要非 JSON 响应的场景 |
| `/px/{serviceName}/{opName}` | POST | `{serviceName}` = RPC 注册服务名，`{opName}` = `{bizObj}__{method}` | JSON（`ApiResponse`） | 分布式 RPC 服务代理，转发到远程服务 |
| `/jsonrpc` | POST | JSON-RPC 2.0 `method` 字段 | JSON-RPC 2.0 response | JSON-RPC 协议客户端 |

**关键认知：**

1. **`/r/` 和 `/p/` 调用同一个 BizModel 方法，区别仅在响应处理。** `/r/` 永远返回 JSON `ApiResponse`；`/p/` 通过 `buildWebContent()` 检测响应数据类型，支持返回 `WebContentBean`（二进制内容、文件流、自定义 contentType）。
2. **`/p/` 不是"页面专用"端点。** 它可以调用任何 BizModel operation。名称中的 "page" 源自其内部实现 `doPageQuery()`，但其能力远超页面获取——它是对 `/r/` 的内容感知扩展。
3. **`/p/{query}` 的 `query` 支持路径后缀。** 格式为 `{operationName}/{optionalPath}`，路径部分通过 `PARAM_PATH` 传入 BizModel 方法，常用于下载场景中指定文件路径。
4. **`/graphql` 是前端页面的默认 GraphQL 入口。** view.xml 中 `@query:` / `@mutation:` 前缀的 URL 由前端组装成 GraphQL query，POST 到 `/graphql`。
5. **前端 `@query:` URL 和后端 `/r/` URL 使用同一个 operationName。** 例如 `@query:NopAuthUser__findPage` 在前端组装成 GraphQL query 发到 `/graphql`，直接用 `/r/NopAuthUser__findPage` 也能调用同一个方法，只是响应封装不同。

### 三种调用的内在关系

上表中的五个 HTTP 入口对应三种不同的调用模型：

- **基本 HTTP（进程内）**：`/graphql`、`/r/`、`/p/` 直接调用同 JVM 内的 BizModel 方法，不涉及远程调用。
- **分布式 RPC 代理**：`/px/{svc}/{method}` 将请求转发到远程服务（通过 `IRpcServiceInvoker`），适合非 Java 客户端或网关场景。
- **JSON-RPC 协议**：`/jsonrpc` 适配 JSON-RPC 2.0 协议客户端。

此外，Java 服务间还有**类型化 RPC**（由 `*.api.xml` codegen 生成），通过 AOP 代理透明地将本地方法调用转为远程 HTTP 调用，不经 `/px/` 网关。

详见 `./rpc-and-distributed-rpc.md`。

### 实现锚点

所有 HTTP 入口的统一分发由 `GraphQLWebService` 基类实现（见 `04-reference/source-anchors.md` 的 `GQL-002`）。Spring 适配器为 `SpringGraphQLWebService`，Quarkus 适配器为 `QuarkusGraphQLWebService`。

## GraphQL 查询文档能力边界

自定义 GraphQL 查询（`/graphql` 入口的 query 文档）对 named fragment 与变量的支持语义：

1. **fragment 内变量引用**：named fragment body 的字段参数、body 内字段指令参数、fragment spread 指令参数，均可引用 operation 声明的变量（`GraphQLSelectionResolver` 按文档级并集校验变量存在性；全文档未声明的变量仍报 `nop.err.graphql.unknown-var`）。变量存在性校验发生在 fragment 预解析阶段；平台请求为单 operation 文档，并集与该 operation 的变量集重合。未提供的变量在执行期取 null（与 GraphQL 规范"省略 variables 键等同空变量集"一致）。
2. **inline fragment 不支持**：`... on Type` 语法在解析期被显式拒绝（错误码 `nop.err.graphql.parse-unsupported-inline-fragment`），属既定工程取舍；named fragment 不受影响。
3. **平台自有 `@Exclude` 指令**：用于 fragment spread 排除字段（`...F @Exclude(fields: ["name"])`），执行面由 `SelectionBeanBuilder` 求值；`@skip`/`@include` 标准 GraphQL 指令亦可用于字段与 fragment spread。

实现锚点：`nop-graphql-core` 的 `GraphQLSelectionResolver`（校验）与 `SelectionBeanBuilder`（执行求值）；回归测试 `TestGraphQLFragmentVariables`。

## REST 调用（`/r/`）详细规则

1. `@BizQuery` 可通过 `GET /r/{operationName}` 或 `POST /r/{operationName}` 调用。
2. `@BizMutation` 走 `POST /r/{operationName}`。
3. `POST` 默认使用 JSON body。
4. **RPC JSON body 格式：参数直接平铺，不包裹 `data` 字段。**
   ```bash
   # 正确
   curl -X POST /r/NopAuthUser__findPage -d '{"query":{"userName_like":"admin"},"offset":0,"limit":10}'
   # 错误（不要包裹 data）
   curl -X POST /r/NopAuthUser__findPage -d '{"data":{"query":{...}}}'
   ```
5. `GET` 场景会通过 `@args` 和普通 query 参数做特殊处理。
6. 可通过 `?selection=field1,field2{subField}` 指定字段选择。

### 字典字段的自动 _label 字段

当字段在 XMeta（或 ORM column 的 `ext:dict`）中配置了 dict，`DefaultMetaPostExtends` 的 `GenDictLabelFields` 会在编译期自动：

1. 在原字段上标记 `graphql:labelProp="{name}_label"`
2. 生成对应的 `{name}_label` 内部字段，设置 `graphql:dictName="{dict}"` 和 `graphql:dictValueProp="{name}"`

**结果**：每个 dict 字段在 GraphQL/REST 响应中自动附带一个 `_label` 显示文本字段。

**selection 写法**：使用扁平的 `_label` 字段名，**不是** `{value,label}` 子对象语法：

```text
# ✅ 正确——dict 字段是扁平标量
/r/NopAuthUser__findPage?@selection=status,status_label

# ❌ 错误——dict 字段不是关联对象，不支持子 selection
/r/NopAuthUser__findPage?@selection=status{value,label}
```

**响应示例**：
```json
{
  "status": "APPROVED",
  "status_label": "已审核"
}
```

**机制**：label 值由 `DictLabelFetcher` 在查询时调用 `DictBean.getLabelByValue()` 实时解析。默认 `nop.core.dict.return-normalized-label=true` 时 label 格式为 `"{value}-{label}"`（如 `"APPROVED-已审核"`），设为 `false` 则只返回显示文本。

**多对多关联的 label**：`graphql:labelProp` 同样适用，如 `relatedRoleList_ids` 自动生成 `relatedRoleList_label`（逗号拼接的角色名称列表）。

补充说明：仓库里的生成型 typed API 目前是明显偏 `POST` 风格的，即使是 `@BizQuery` 生成接口也常见 `POST`，不要把通用 adapter 行为和 typed API 代码生成结果混为一谈。

## 内容感知调用（`/p/`）详细规则

`/p/{operationName}` 的处理流程：`doPageQuery()` 解析 `query` 为 `{operationName}/{path}`，然后调用 `runRest()`（与 `/r/` 同一路径），差异仅在响应构建阶段使用 `buildWebContent()` 处理 `WebContentBean`。

典型用法：

```bash
# 获取页面框架 JSON（PageProvider 是一个 BizModel，getPage 是它的方法）
GET /p/PageProvider__getPage?path=/nop/auth/pages/NopAuthUser/main.page.yaml

# Excel 导出（NopAuthUser 是 BizModel，exportExcel 是自定义方法）
GET /p/NopAuthUser__exportExcel?filter=userName_like=admin

# 文件下载（带路径后缀）
GET /p/NopFile__download/abc/report.pdf
```

BizModel 方法通过返回 `WebContentBean` 或包含 `contentType` + `content` 的 `Map` 来触发非 JSON 响应。

## 普通 API 方法的默认写法

### 查询

- `@BizQuery`
- `QueryBean`
- `FieldSelectionBean`
- `IServiceContext`

### 修改

- `@BizMutation`
- `requireEntity()` / `save()` / `updateEntity()`
- 必要时 `txn().afterCommit(...)`

注意：`txn().afterCommit(...)` 依赖当前已有事务。普通 `@BizMutation` 默认有事务（R1.10 起 action 级装饰器默认化，后台直调写动作亦生效）；query 场景不要把它当作无条件可用模板。

## 返回值建议

BizModel 方法的返回值是 `ApiResponse.data`，即**成功场景下的业务数据**。失败通过抛 `NopException` 由框架统一转为 `{status, code, msg}` 标准错误响应，不在返回 bean 中表达。

| 场景 | 推荐 |
|------|------|
| 返回实体本身 | 直接返回实体 |
| 返回多个业务字段 | `@DataBean` DTO |
| 返回集合或分页 | `List<T>` / `PageBean<T>`（`io.nop.api.core.beans.PageBean`）/ 框架默认分页结果 |

**不要**在返回 bean 中内嵌 `success`/`errorCode`/`errorMsg` 等字段来表达失败——这绕过了框架统一的 ApiResponse 错误机制。详见 `./error-handling.md`。

## 扩展返回字段的默认做法

1. 给已有字段补加载逻辑：`@BizLoader`。
2. 给已有 API 增加新字段但不改基础代码：Delta + `@BizLoader(autoCreateField = true)`。
3. 昂贵字段默认配合 `@LazyLoad`，只在 selection 请求时计算。

**批量 loader 的 dispatch 时机**：DataLoader 的调度完全由 GraphQLExecutor 统一驱动，fetcher 只负责「注册 + `load()`」（P1-2.6-004）。调度点有三处：①operation 发起时点名（同步路径的游走内联发生在该点之前，等效回合出口）；②每个游走回合出口（operation 结果回调与嵌套异步字段的续行回合，游走完毕、上游等待之前）；③上一批完成后的递归兜底。因此无论 operation body 是同步还是异步、批量字段在第几层，注册都会被最近的回合出口承接；回合内同 loader 的多次 load 聚合为一批。手写调用方无需（也不应）自行调用 `dispatchAll` 来驱动批量字段；在引擎游走之外直接向 context 注册 loader 并 await 其结果的用法不受支持。

## XMeta 中可配置的 `graphql:*` 属性完整参考

> **注意**：命名空间是 `graphql:` 不是 `graph:`。所有属性在 `obj-schema.xdef` 和 `schema.xdef` 中定义。

属性分两类：**XML 属性**（在 `<prop>` 标签上）和 **子元素**（在 `<prop>` 内部）。

### XML 属性

| 属性 | 类型 | 说明 |
|------|------|------|
| `graphql:queryMethod` | 枚举: `findCount`/`findFirst`/`findList`/`findPage`/`findConnection` | 指定关联属性的查询方式。不为空时，GraphQL 类型自动变为 `GraphQLConnectionInput`，支持对子表进行条件查询、分页、排序 |
| `graphql:connectionProp` | prop-name | 指定 ORM 关联属性名。`graphql:queryMethod` 不为空时，框架自动从 ORM 模型读取关联配置（JOIN 条件、目标实体），无需手写 filter |
| `graphql:authObjName` | string | 覆盖数据权限使用的 BizObjName。默认使用被查询的 BizObjName 确定数据权限。明确指定后使用对应的权限配置 |
| `graphql:maxFetchSize` | int | GraphQL 查询最大返回行数限制 |
| `graphql:type` | string | 显式指定 GraphQL 类型，覆盖默认类型推导。如 `String`、`[Map]` |
| `graphql:inputType` | class-name | 自定义 GraphQL 查询的输入类型 |
| `graphql:dictName` | string | 字典名称。与 `dictValueProp` 配合，实现字典编码到显示标签的自动转换 |
| `graphql:dictValueProp` | prop-path | 字典值属性。与 `dictName` 配合 |
| `graphql:datePattern` | string | 日期格式。支持标准日期格式，特殊值 `ms` 返回毫秒数 |
| `graphql:labelProp` | prop-path | 指定 label 字段名。用于关联字段的显示文本（如 `relatedRoleList_label`） |
| `graphql:jsonComponentProp` | string | JSON 组件属性名。UI 视图分析器据此将组件数据包含在 GraphQL 查询 selection 中 |
| `graphql:mapper` | string | GraphQL 映射器，用于自定义 GraphQL 类型转换 |
| `graphql:joinLeftProps` | word-set | GraphQL 左连接属性集合 |
| `graphql:joinRightProps` | word-set | GraphQL 右连接属性集合 |
| `graphql:disableLogicalDelete` | boolean | 是否禁用逻辑删除过滤（查询时包含已删除数据） |
| `graphql:selection` | field-selection | 默认字段选择（子元素形式见下方） |
| `graphql:prop` | string | 通用属性引用 |

### XML 子元素（在 `<prop>` 内）

| 元素 | 内容类型 | 说明 |
|------|---------|------|
| `<graphql:filter>` | `filter-bean` | 额外的过滤条件。与运行时 query 合并，用于给 relation/connection 查询补默认过滤 |
| `<graphql:orderBy>` | `/nop/schema/query/order-by.xdef` | 默认排序规则 |
| `<graphql:selection>` | `field-selection` | 默认字段选择 |
| `<graphql:inputType>` | `class-name` | 自定义输入类型 |
| `<graphql:transFilter>` | `xpl-fn:(filter,query,forEntity)=>any` | 过滤条件转换函数。可用 XPL 编写自定义过滤逻辑 |

### 常见用途详解

#### 1. 关联子表查询（`queryMethod` + `connectionProp` / `filter`）

对一对多关联字段，配置 `graphql:queryMethod` 后，该字段在 GraphQL 中变为带分页/排序/条件的可查询关联：

```xml
<prop name="resourcesList" displayName="资源列表"
      graphql:queryMethod="findList" lazy="true">
    <schema bizObjName="NopAuthResource"/>
    <graphql:filter>
        <eq name="siteId" value="@prop-ref:siteId"/>
    </graphql:filter>
    <graphql:orderBy>
        <field name="orderNo" desc="false"/>
    </graphql:orderBy>
</prop>
```

```xml
<!-- 使用 connectionProp 自动读取 ORM 关联配置，不需手写 filter -->
<prop name="resourcesConnection" displayName="资源列表"
      graphql:queryMethod="findPage"
      graphql:connectionProp="resources">
    <schema bizObjName="NopAuthResource"/>
</prop>
```

`queryMethod` 各值含义：

| 值 | GraphQL 返回类型 | 分页 | 场景 |
|----|-----------------|------|------|
| `findCount` | `Int` | - | 仅计数 |
| `findFirst` | 单对象 | - | 取首条 |
| `findList` | `[对象]` | - | 列表 |
| `findPage` | `PageBean<对象>` | 支持 | 分页查询 |
| `findConnection` | `Connection<对象>` | 支持（cursor） | 游标分页 |

#### 2. 自定义过滤转换（`transFilter`）

将前端传入的 filter 转为自定义 SQL 片段：

```xml
<prop name="myCustomFilter" queryable="true">
    <graphql:transFilter>
        <and xpl:outputMode="node">
            <alwaysTrue/>
            <filter:sql xpl:lib="/nop/core/xlib/filter.xlib">
                exists(select o2 from NopAuthResource o2
                       where o2.siteId = o.id
                       and o2.status >= ${filter.getAttr('value')})
            </filter:sql>
        </and>
    </graphql:transFilter>
</prop>
```

**说明**：
- `graphql:transFilter` 在 xdef 中定义为 `xpl-fn:(filter,query,forEntity)=>any`，其 XPL 默认 `outputMode` 为 `none`。设置 `xpl:outputMode="node"` 使其输出 XML 节点树，节点名直接映射为 filter 树节点名（`and`、`eq`、`sql` 等）
- 没有现成的 `<filter:and>` 标签库函数，因为 filter 树的节点名就是 XPL 标签名，直接用 `<and>`、`<eq>` 等原始标签即可
- `<filter:sql xpl:lib="/nop/core/xlib/filter.xlib">` 显式导入 `/nop/core/xlib/filter.xlib`，将 SQL 片段包装为 `<sql>` 节点（避免与 XPL 内建 `<sql>` 标签冲突）。**注意**：`xmlns:filter` 声明对 XPL 编译无作用，必须用 `xpl:lib` 显式导入
- `filter.getAttr('value')` 获取前端传入的 filter 参数值

#### 3. 字典字段 label（`dictName` + `dictValueProp`）

见前文"字典字段的自动 _label 字段"章节。编译期自动生成。

#### 4. JSON 组件属性（`jsonComponentProp`）

当字段内容为 JSON 且前端需要按组件结构渲染时：

```xml
<prop name="jobParams" graphql:jsonComponentProp="jobParamsComponent"/>
```

这会确保 UI 视图分析器将此字段包含在 GraphQL selection 中。

#### 5. 时间戳序列化精度（秒级 vs 毫秒级）

GraphQL 返回的 `Timestamp`/`LocalDateTime` 默认**只到秒级精度**——`nop.graphql.ignore-millis-in-timestamp` 默认 `true`（忽略毫秒）。需要毫秒时显式设置：

```yaml
nop:
  graphql:
    ignore-millis-in-timestamp: false
```

**测试陷阱**：同一秒内连续两次调用返回的时间戳值相同（毫秒被吞掉）。E2E/集成测试若断言「后值 > 前值」，可能因两次调用落在同一秒而 flaky（后值 == 前值）——需要跨秒边界的确定性等待（sleep ≥1100ms，如 `_shared.ts` 的 `settle(1100)`），或在响应中额外断言业务可区分字段。

### 实现架构

```
xmeta <prop graphql:*>
  → GraphQLObjMetaHelper (读取 queryMethod/type/authObjName)
  → OrmFetcherBuilder (构建 connection fetcher, 合并 filter/orderBy)
  → OrmEntityPropConnectionFetcher (运行时: filter合并 + orderBy + 分页)
  → DictLabelFetcherProvider (dictName → DictLabelFetcher)
  → XuiViewAnalyzer (jsonComponentProp/labelProp → selection)
```

实现锚点见 `04-reference/source-anchors.md` 的 `GQL-001` 和 `DQL-006`。

## 当前仓库里应避免的旧模板

1. `dao().getEntityById()` 作为 GraphQL 查询默认样例。
2. `@BizMutation @Transactional`。
3. `@Inject private`。
4. 把底层 DAO / infra 的实现方式直接提升为 API 层模板。

## `@query:` API URL 机制

view.xml 中 `<api url="@query:BizObjName__actionName?param=$param"/>` 的处理流程：

> **注意**：`$param` 是旧的 legacy amis 模板语法（amis 渲染已 deprecated），正逐步被 `${param}` 替代。新代码统一使用 `${expr}` 格式。

1. **后端**（`WebPageHelper.fixPage`）：仅转义空格/换行，`@query:` 原样输出到前端框架 JSON
2. **前端**（`nop-chaos/packages/nop-core/src/core/graphql.ts`）：
   - 解析 URL，取最后一个 `_` 后的方法名后缀作为 `stdAction`
   - `stdAction` 匹配 `operationRegistry` → 使用预定义参数签名和参数构建器
   - `stdAction` 不匹配 → 调用 `guessDefinition(data)` 从表单数据自动推断参数类型
3. **生成 GraphQL 查询**：POST 到 `/graphql`，参数从表单数据映射

### 前端 `operationRegistry` 标准动作签名

`stdAction` 匹配到以下动作名时，前端**强制使用预定义参数**，URL 中的自定义参数被忽略：

| stdAction | 预定义参数 | 参数构建器语义 | 对应 BizModel 方法 |
|-----------|-----------|--------------|-------------------|
| `get` | `id: String`, `ignoreUnknown: Boolean` | 按字段名从 data 取值，转 String/Boolean | `get(id)` — 按 ID 获取单条 |
| `findPage` | `query: QueryBeanInput` | 从 data 中收集 `filter_` 前缀字段构造查询条件 + `pageSize`/`offset`/`orderBy` | `findPage(query)` — 分页查询 |
| `findList` | `query: QueryBeanInput` | 同 findPage 但不分页 | `findList(query)` — 列表查询 |
| `findFirst` | `query: QueryBeanInput` | 同 findPage，取第一条 | `findFirst(query)` — 取首条 |
| `save` | `data: Map` | 从 data 中提取所有非 `__`/`@`/`_` 前缀字段 | `save(data)` — 新增 |
| `update` | `data: Map` | 同 save | `update(data)` — 修改 |
| `saveOrUpdate` | `data: Map` | 同 save | `saveOrUpdate(data)` — 新增或修改 |
| `upsert` | `data: Map` | 同 save | `upsert(data)` — 存在则更新 |
| `copyForNew` | `data: Map` | 同 save | `copyForNew(data)` — 复制新增 |
| `delete` | `id: String` | 按字段名取值转 String | `delete(id)` — 按 ID 删除 |
| `batchGet` | `ids: [String]` | 按字段名取值，字符串按逗号分割 | `batchGet(ids)` — 批量获取 |
| `batchDelete` | `ids: [String]` | 同 batchGet | `batchDelete(ids)` — 批量删除 |
| `batchModify` | `data: [Map]`, `delIds: [String]` | 批量数据 + 删除 ID 列表 | `batchModify(data, delIds)` — 批量修改 |

说明：这里描述的是前端 `operationRegistry` 对 BizModel 标准动作的运行时参数形状，因此仍以 `Map`/`[Map]` 表示通用 adapter 载荷；它不等同于 `*-api` 中 `ICrudApi<I, O>` 的客户端强类型契约。生成的 CRUD typed API 可将 `save/update/saveOrUpdate/copyForNew/batchModify` 等实体输入统一表达为 `I` 或 `List<I>`。

### GraphQL SDL 中的 CRUD 实体 Input 类型

实体 bizObj（有 xmeta 的 CRUD 对象）的 patch 类输入参数在 **GraphQL schema** 中不是 `Map` 标量，而是按需物化的实体 input object type：

| 动作 | arg | SDL 类型 |
|------|-----|---------|
| `save` / `update` | `data` | `{BizObjName}Input` |
| `batchUpdate` | `data` | `{BizObjName}Input` |
| `batchModify` | `data` | `[{BizObjName}Input]` |
| `batchModify` | `common` | `{BizObjName}Input` |

- 类型命名：`{BizObjName}Input`（`GraphQLNameHelper.getInputTypeName(String)` 是唯一 SSOT）
- 字段集：与 CRUD typed API 的 `{Entity}InputBean` 同源——xmeta props 中 `insertable || updatable`、排除复合字段（`a.b.c`）与 ORM component 类型；to-one 关系 → `{Ref}Input`、to-many → `List<{Ref}Input>`
- 按需物化：无 arg 引用时不进入 schema；多次引用共享同一份定义
- 运行时不变：arg 的 `javaType` 仍是 `Map<String,Object>`，`_chgType`/`_writeMode` 等动态键继续宽松灌入；SDL 类型只影响 introspection 与客户端 codegen
- 未声明/非实体 bizObj（无 xmeta）的 `Map` 参数保持标量

判定入口集中在 `BizObjectBuilder` 的 operations 后处理（在 `CrudBizInitializer` 之后统一应用），因此 xbiz 声明、Java 反射、`graphql:base="crud"` 三条来源的 CRUD 动作都被覆盖。

### 非标准动作的参数推断

当 `stdAction` 不在 `operationRegistry` 中时，前端 `guessDefinition(data)` 逐字段推断：
- `String` 值 → `String` 类型
- 整数 → `Int` 类型
- 浮点数 → `Float` 类型
- 布尔 → `Boolean` 类型
- 对象 → `Map` 类型
- 数组 → `[String]` 类型

额外以 `v_` 为前缀的字段（`guessExtArgDefinitions`）会追加到标准动作的参数列表中，实现向标准动作传递自定义参数。

### 命名规则

**自定义 BizModel 的 `@BizQuery`/`@BizMutation` 方法名不得与上表中的标准动作名重名。** `GraphQLBizModel` 在注册时会检查同名方法，同优先级下直接抛 `ERR_GRAPHQL_DUPLICATE_ACTION`。不同优先级时高优先级覆盖低优先级（delta 机制依赖此行为）。自定义方法用不同的名字，如 `getById`、`saveOrder`。

## Crud 查询参数的常见坑

### 查询字段 filter 运算符白名单（`allowFilterOp`）

GraphQL/QueryBean 查询字段的 filter 运算符受 `ObjMetaBasedFilterValidator` 白名单校验，**缺省只允许 `[eq, in, dateBetween, dateTimeBetween]`**；`le`/`ge`/`lt`/`gt`/`like`/`contains` 等不在缺省白名单，直接用报 `nop.err.biz.not-support-filter-op`（"查询字段只允许以下查询运算符:…, 不支持…"）。

- **日期范围查询用 `dateBetween`（日期）/ `dateTimeBetween`（时间戳）**，value 传 `[min, max]`。
- 需要其它运算符时，在 xmeta prop 上显式声明 `allowFilterOp` 扩白名单：

```xml
<prop name="amount" queryable="true" allowFilterOp="eq,gt,gte,lt,lte,dateBetween"/>
```

实现锚点：`nop-service-framework/nop-biz/src/main/java/io/nop/biz/crud/ObjMetaBasedFilterValidator.java:38`（`DEFAULT_ALLOW_FILTER_OP`）。

### `findPage`/`findList` 的 GraphQL 签名：只有 `query`，分页/过滤都在 QueryBean 内

`__findPage` 的 GraphQL 参数只有 `query`（QueryBeanInput）+ selection + context，**没有顶层 `limit`/`offset`/`orderBy`/`filter`**——顶层传这些参数报 `nop.err.graphql.undefined-field-arg`。分页/过滤/排序全部放 `query` 内：

```graphql
# ✅ 正确
query { NopAuthUser__findPage(query: { filter: {...}, orderBy: ["userId desc"], limit: 20, offset: 0 }) { items { userId } total } }
# ❌ 错误：顶层 limit 报 undefined-field-arg
query { NopAuthUser__findPage(limit: 20) { items { userId } } }
```

### 手写 GraphQL 查询串用 `@query:` 机制，禁裸 `$var`

页面 api 里手写 GraphQL 查询字符串中的裸 `$var` 会被前端模板 tokenize 当模板变量替换为空（`dataType:raw` 场景实测）。正确做法是用 `@query:` 标准动作机制（见上节），由前端按 `operationRegistry` 组装查询，结构免疫模板解析。

## 相关文档

- `./service-layer.md`
- `./error-handling.md`
- `../03-runbooks/add-bizloader-field.md`
- `../03-runbooks/extend-api-with-delta-bizloader.md`
- `../04-reference/safe-api-reference.md`
