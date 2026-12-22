# nop-actuator 运行时内省模块设计

**范围**：`nop-dev-tools` 下的 `nop-actuator` 库模块、`NopActuator` GraphQL BizModel 面、`nop-core` 虚拟文件系统的差量层只读 getter 契约。
**状态**：草案（目标架构）。描述当前有效设计，不表示已落地。
**灵感来源**：Actuator 式端点组织（能力按端点分片、按部署显式开放）；仅为命名与分层参考，不引入任何外部依赖或实现。

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **模块身份**：`nop-dev-tools` 下的 `nop-actuator`，Maven 坐标 `io.github.entropy-cloud:nop-actuator`，包名 `io.nop.actuator`，模块 id `nop/actuator`。它是库（jar），不是应用；没有 `-app` / `-web` / `-dao` / `-meta` 子模块。
2. **对外表面**：唯一业务表面是 `@BizModel("NopActuator")` 的 GraphQL BizModel。每个端点是一个独立的同名 BizModel bean，由 `GraphQLBizModel.merge` 合并进同一个 `NopActuator` BizObject。REST `/r/NopActuator__*`、GraphQL `/graphql` 与 `@selection` 字段投影由既有基础设施提供；MCP 侧可复用既有的 `IBizObject` 操作适配模式，本模块不内置 MCP server。
3. **三层门控**：`nop-actuator` 在 classpath 上（L1）→ `nop.actuator.enabled=true`（L2）→ `nop.actuator.endpoint.<id>.enabled=true`（L3）。L2、L3 全部默认 false。L3 落在 bean 的 `ioc:condition` 上，因此未开放的端点不会出现在 GraphQL schema 中。
4. **授权**：所有端点 `admin` / `nop-admin` 角色限定，并且在方法体内执行 fail-closed 守卫：用户上下文缺失、`IActionAuthChecker` 缺失、角色不满足，任一条件即拒绝。守卫独立于 `nop.auth.enable-action-auth`，因此全局 action 鉴权关闭时 actuator 仍然自我保护。
5. **只读**：全部端点为 `@BizQuery`，没有 `@BizMutation`；不写 VFS、不清缓存、不刷新文件系统、不改配置、不写数据库。
6. **差量层可见性**：在 `IVirtualFileSystem` / `IDeltaResourceStore` 上增加一个加性只读 getter（默认返回 `null` 表示实现不支持，空列表表示无差量层），由 `DeltaResourceStore` 已有的层列表数据支撑。路径推导只作为逐路径证据，不作为全局层清单的权威来源。
7. **安全姿态**：不新增公开路径白名单条目；默认最小暴露；所有内容输出有字节上限、分页和游标校验；结构化脱敏以名称为主、值形态为辅；不提供任何“显示明文密钥”的开关。
8. **零依赖 `nop.debug`**：actuator 不依赖 `nop.debug`、不依赖 `DevDoc`/`DevTool` bean；它复用这些门面背后的同一批平台 API。`nop.debug` 只作为一个信息字段出现在输出中。
9. **复用而非重建**：模型装载、bean 配置导出、配置变量、GraphQL schema、模块表、统计、VFS、dump 命名空间全部委托给既有平台类；actuator 只做“选择、限界、脱敏、结构化”。

---

## 二、背景与动机

### 2.1 现有内省面

平台已有多个内省入口，但每一个都只覆盖一部分，并且各自有不同的门控和输出形态：

| 入口 | 位置 | 能读到什么 | 限制 |
|---|---|---|---|
| `DevDoc` | [DevDocBizModel.java](nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevDocBizModel.java) | GraphQL SDL、全局函数/变量、bean 配置 XML、全部配置变量、模型依赖集合 | bean 只在 `nop.debug=true` 时装配；输出为 XML/文本，不结构化；配置脱敏只覆盖 `secret`/`password` 后缀 |
| `DevTool` | [DevToolBizModel.java](nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevToolBizModel.java) | 清组件缓存、刷新 VFS | 写操作；只在 `nop.debug=true` 时装配 |
| `DevStat` | [DevStatBizModel.java](nop-service-framework/nop-biz/src/main/java/io/nop/biz/dev/DevStatBizModel.java) | JDBC/RPC 统计、清空统计 | 由 `nop.biz.stat.enabled` 门控，默认开启；无分页与字段裁剪 |
| `_dump` | `dump:` 命名空间，落盘于 `_dump/{appName}` | 合并后的 XDSL、bean 配置、GraphQL schema、i18n、菜单树，带 LOC 来源注释 | 只在 `nop.debug=true` 时产生；覆盖不完整；是磁盘快照，不是按需查询 |
| `ModuleManager` | [ModuleManager.java](nop-kernel/nop-core/src/main/java/io/nop/core/module/ModuleManager.java) | 已启用模块与模块元数据 | 无 GraphQL 表面 |
| `ResourceComponentManager` | [ResourceComponentManager.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/component/ResourceComponentManager.java) | 模型类型注册表、模型装载、依赖集合 | 无 GraphQL 表面 |
| `VirtualFileSystem` | [VirtualFileSystem.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/VirtualFileSystem.java) | 路径解析、差量覆盖、原始资源 | 无 GraphQL 表面；差量层清单不在公开接口中 |
| GraphQL 内省 | [GraphQLEngine.java](nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/GraphQLEngine.java) | `__schema` / `__type` 标准内省查询 | 由 `nop.graphql.schema-introspection.enabled` 门控，默认 false |

### 2.2 缺口

- **没有统一的机器可读契约**：AI 分析系统要在 XML 文本、SDL 文本、日志和 `_dump` 文件之间来回切换，缺少稳定的 JSON 字段名。
- **内省与调试开关耦合**：`DevDoc`/`DevTool` 依赖 `nop.debug`，生产诊断要么打开全局调试（副作用大），要么没有入口。
- **没有端点级最小暴露**：一旦启用 `DevDoc`，GraphQL、bean XML、全部配置变量同时可见，无法只开放“模块列表”这类低敏信息。
- **没有差量层清单**：`DeltaResourceStore` 内部知道层顺序，但 `IVirtualFileSystem` 不暴露；调用方只能从单个路径的原始路径反推，无法回答“本应用到底启用了哪些层、顺序如何”。
- **没有边界与脱敏契约**：现有接口返回全量内容，没有分页、字节上限、字段级脱敏策略。
- **没有自描述**：调用方无法知道当前部署开放了哪些端点、上限是多少、哪些能力在当前实现下不可用。

### 2.3 目标

提供一个**可选、默认关闭、按端点开放、仅管理员可调用、只读、有界、可脱敏、结构化**的内省面，使 AI 分析系统与人类运维能用同一套字段名读取运行中应用的合并模型集、bean 注册表、配置、VFS、差量层、GraphQL 操作与统计信息。

---

## 三、模块身份与放置

### 3.1 Maven 坐标与目录

```
nop-dev-tools/
  nop-actuator/                         # io.github.entropy-cloud:nop-actuator
    pom.xml
    src/main/java/io/nop/actuator/
    src/main/resources/_vfs/nop/actuator/
      _module
      app.module.yaml
      beans/app-actuator.beans.xml
    src/test/java/io/nop/actuator/
```

模块元数据文件（`_vfs/nop/actuator` 下的 `app.module.yaml`）至少声明：

```yaml
version: "2.0"
displayName: Nop Actuator
description: Opt-in runtime introspection endpoints exposed as the NopActuator BizModel.
```

交付面包含：`nop-dev-tools/pom.xml` 的 `<module>` 条目、根 `pom.xml`（`nop-dev-tools` 已在 modules 中，无需新增）、`nop-bom/pom.xml` 的依赖管理条目。

### 3.2 为什么是库不是应用

- actuator 没有自己的业务模型、数据库、页面或登录流程；它是一个被宿主应用依赖的能力 jar。
- 不做 `nop-actuator-app`：可部署应用会复制宿主的认证、数据源和配置，并制造一个没有业务意义的第二进程。
- 不做 `nop-actuator-web`：GraphQL/REST 适配已由宿主的 `nop-graphql-core` + `nop-auth-web` 提供；再建 web 层等于新建一套 HTTP 栈。
- 不做 `nop-actuator-dao/meta/service`：没有实体、没有存储、没有 xbiz/xmeta 模型；单模块足够。

### 3.3 为什么放在 `nop-dev-tools`

`nop-dev-tools` 是运行时开发者工具的家：XLang 调试器、DevTools 网关、录制回放器都在这里。actuator 同样是“运行时诊断工具”，不是构建期/AI 编码工具链（`nop-tools`），也不是始终在线的平台核心（`nop-service-framework/nop-biz`）。它不进入任何业务模块的运行时依赖，只由需要诊断能力的应用显式依赖。

### 3.4 包结构与职责

| 包 | 职责 |
|---|---|
| `io.nop.actuator` | `NopActuatorErrors`、`ActuatorConfigs`、`ActuatorConstants`、`ActuatorEndpointRegistry` |
| `io.nop.actuator.endpoint` | 标记接口 `IActuatorEndpoint`（`getEndpointId()`）；每个端点一个 BizModel bean；共享基类 `AbstractNopActuatorEndpoint` |
| `io.nop.actuator.model` | 全部 `@DataBean` 输出类型；统一 `NopActuator` 前缀 |
| `io.nop.actuator.collect` | 各数据源的收集器（模型、bean、配置、GraphQL、VFS、模块、路由、统计、dump、classpath、差量层、血缘、缺口） |
| `io.nop.actuator.security` | `ActuatorAccessGuard`、`ActuatorRedactor`、`ActuatorRateLimiter` |
| `io.nop.actuator.support` | `ActuatorRuntime`、`OutputBudget`、`TextLimitReader`、`ActuatorPathHelper`、`ActuatorCursor` |

命名契约：所有 GraphQL 类型来自 `io.nop.actuator.model` 中的顶层 `@DataBean` 类，类名以 `NopActuator` 开头。端点契约中以匿名形状展示的嵌套对象，实现时各自对应一个顶层 `NopActuator*` 类型（例如 capabilities 的 endpoints 条目对应 `NopActuatorEndpointInfo`）。不使用 `Map`、`Object`、内部类或平台 AST 类型作为端点返回类型，保证 GraphQL 类型名唯一且 AI 可读。

### 3.5 Maven 依赖

| 依赖 | 用途 | 说明 |
|---|---|---|
| `nop-api-core` | `@BizModel`/`@BizQuery`/`@Auth` 注解、`IActionAuthChecker`、`IUserContext`、`AppConfig` | 不引入 `nop-auth-service` 的常量或登录实现 |
| `nop-core` | VFS、`ResourceComponentManager`、`ModuleManager`、`GlobalStatManager`、`ResourceHelper` | 差量层 getter 的归属模块 |
| `nop-commons` | `StringHelper`、本地缓存、`IRateLimiter` | 复用既有工具与并发原语 |
| `nop-ioc` | `IBeanContainerImplementor` | 读取合并后的 bean 配置 |
| `nop-graphql-core` | `IGraphQLEngine`、`IGraphQLSchemaLoader`、GraphQL AST | 不新建 GraphQL 执行器 |
| `nop-biz` | BizModel 运行时、`@BizModel` 收集、`/r/*` action 管线 | actuator 的唯一业务表面 |
| `nop-http-api` | `IHttpServerFilter` | `routes` 读取过滤器顺序 |
| `nop-biz-auth-core` | `AuthFilterConfig` | `routes` 读取鉴权路径分类；该模块不含 DAO/ORM |
| `nop-autotest-junit`、`junit-jupiter`（test） | 测试基类与断言 | 按 `docs-for-ai/02-core-guides/testing.md` |

不引入：`nop-auth-service`/`nop-auth-dao`（会把 ORM 与数据库拖进来）、HTTP 服务器实现、`nop-spring-*`/`nop-quarkus-*`（actuator 与宿主无关）、`nop-devtools-gateway`（不同协议面）。

### 3.6 拓扑

```mermaid
flowchart LR
    Host[宿主应用<br/>Spring / Quarkus / standalone] --> IoC[Nop IoC 容器]
    IoC --> Beans["app-actuator.beans.xml"]
    Beans --> Runtime["nopActuatorRuntime<br/>(L2 门控)"]
    Runtime --> P0["P0 端点 bean"]
    Runtime --> P1["P1 端点 bean"]
    Runtime --> P2["P2 端点 bean"]
    P0 --> Biz["NopActuator BizObject<br/>(GraphQL schema)"]
    P1 --> Biz
    P2 --> Biz
    Biz --> GQL["/graphql"]
    Biz --> REST["/r/NopActuator__*"]
    Biz -. 消费方适配 .-> MCP["MCP / 其它 IBizObject 适配器"]
    P0 --> Platform[平台 API]
    P1 --> Platform
    P2 --> Platform
    subgraph Platform[平台 API（复用）]
        VFS[VirtualFileSystem]
        RCM[ResourceComponentManager]
        MM[ModuleManager]
        GSM[GlobalStatManager]
        CFG[AppConfig / IConfigProvider]
        GQE[IGraphQLEngine]
        BC[IBeanContainer]
        AUTH[IActionAuthChecker / IUserContext]
    end
```

---

## 四、激活与门控

### 4.1 三层门控模型

| 层 | 条件 | 判定时机 | 失败表现 |
|---|---|---|---|
| L1 依赖存在 | `nop-actuator` jar 在 classpath，且 `_vfs/nop/actuator/_module` 被 VFS 发现 | 启动 | `NopActuator` 类型不存在 |
| L2 模块开关 | `nop.actuator.enabled=true` | IoC 装配 | `nopActuatorRuntime` 不创建，所有端点不存在 |
| L3 端点开关 | `nop.actuator.endpoint.<id>.enabled=true` | IoC 装配 | 该端点 bean 不创建，GraphQL schema 中无该字段 |

L1 不是配置项，而是 classpath 事实。三层都满足后，请求仍然要经过第 5 节的授权与限流。

### 4.2 门控伪代码

```
# 装配期：IoC 条件求值，只发生一次
if nop-actuator jar not on classpath:
    NopActuator absent                                  # L1
else if property("nop.actuator.enabled") != true:
    nopActuatorRuntime not created
    all endpoint beans not created
    NopActuator absent                                  # L2
else:
    nopActuatorRuntime = create()
    for ep in ActuatorEndpointRegistry.all():
        if property("nop.actuator.endpoint." + kebab(ep.id) + ".enabled") == true:
            create endpoint bean(ep)                    # L3
        else:
            endpoint absent

# 请求期：每个调用
requireAdmin(serviceContext)                             # fail-closed，见 5.2
rateLimit(userId, endpointId)
result = collect(endpoint, OutputBudget(limits))
return result
```

### 4.3 bean 装配

`app-actuator.beans.xml` 只定义两类 bean：

```xml
<!-- 形状示意，不是最终文件内容 -->
<bean id="nopActuatorRuntime" class="io.nop.actuator.support.ActuatorRuntime">
    <ioc:condition>
        <if-property name="nop.actuator.enabled"/>
    </ioc:condition>
</bean>

<bean id="nopActuatorModelsEndpoint" class="io.nop.actuator.endpoint.NopActuatorModelsEndpoint">
    <ioc:condition>
        <on-bean>nopActuatorRuntime</on-bean>
        <if-property name="nop.actuator.endpoint.models.enabled"/>
    </ioc:condition>
    <constructor-arg index="0" ref="nopActuatorRuntime"/>
</bean>
```

- `if-property` 的 `enableIfMissing` 缺省为 false，因此“未配置”就是关闭，符合“全部默认 false”。
- `on-bean` 表达 L2；`if-property` 表达 L3。两者可以同时出现在一个 `ioc:condition` 中（条件求值器先判 property，再判 bean 条件）。
- 不写 `enableIfDebug`：actuator 的开关与 `nop.debug` 无关。
- 不使用 `/nop/autoconfig` 聚合文件：单模块、单 beans 文件，`_module` 标记已足够让 `app-*.beans.xml` 自动装载。
- 端点开关是**装配期**条件：运行期修改 `nop.actuator.enabled` 或端点开关不会动态增删端点，必须重启或重建容器。上限、限流参数等 `IConfigReference` 是动态的，运行期修改即时生效。

### 4.4 为什么端点级门控落在 bean 条件上

- **schema 级最小暴露**：关闭的端点根本不会进入 `NopActuator` 的 GraphQL 类型和字段，调用方无法看到端点名，也没有“先看到再被拒绝”的两段式行为。
- **IoC 原生语义**：条件求值、依赖顺序、循环检测都由 Nop IoC 负责，actuator 不自己实现一套开关解析。
- **可组合**：每个端点的开关、依赖和测试互不影响；新增端点只增加一个 bean 和一个条件。
- **可观测**：`_dump` 与启动日志的 `enabled-bean`/`disabled-bean` 已经能显示条件判定结果。

同名 BizModel 的合并由 `GraphQLBizModels.build` 的 `putIfAbsent` + `merge` 完成；操作名在 `NopActuator` 内唯一，不会触发重复 action 错误。

### 4.5 配置键

模块级：

| 配置键 | 默认值 | 说明 |
|---|---|---|
| `nop.actuator.enabled` | `false` | 总开关；关闭时模块不提供任何端点 |
| `nop.actuator.max-response-bytes` | `1048576` | 单次响应的硬上限（UTF-8 字节） |
| `nop.actuator.default-page-size` | `50` | 列表端点默认条数 |
| `nop.actuator.max-page-size` | `200` | 列表端点最大条数 |
| `nop.actuator.max-model-bytes` | `1048576` | `model` 内容上限 |
| `nop.actuator.max-dump-bytes` | `524288` | `dump` 内容上限 |
| `nop.actuator.max-vfs-depth` | `3` | `vfs` 最大深度 |
| `nop.actuator.max-vfs-entries` | `1000` | `vfs` 单页最大条目 |
| `nop.actuator.max-lineage-depth` | `10` | `modelLineage` 最大深度 |
| `nop.actuator.max-lineage-nodes` | `200` | `modelLineage` 最大节点数 |
| `nop.actuator.max-config-value-length` | `4096` | 单个配置值最大字符数 |
| `nop.actuator.max-sql-text-length` | `2048` | 单条 SQL 文本最大字符数 |
| `nop.actuator.rate-limit.permits-per-second` | `5` | 每用户每端点速率 |
| `nop.actuator.rate-limit.max-keys` | `1000` | 限流器缓存条目上限 |
| `nop.actuator.redact.extra-name-tokens` | 空 | 追加到脱敏名称集合的逗号分隔段序列（例如 `licensekey`）；只增不减，没有解除掩码的键 |

端点开关（全部默认 `false`）：

| 端点 id | 配置键 |
|---|---|
| `capabilities` | `nop.actuator.endpoint.capabilities.enabled` |
| `models` | `nop.actuator.endpoint.models.enabled` |
| `model` | `nop.actuator.endpoint.model.enabled` |
| `beans` | `nop.actuator.endpoint.beans.enabled` |
| `config` | `nop.actuator.endpoint.config.enabled` |
| `graphqlSchema` | `nop.actuator.endpoint.graphql-schema.enabled` |
| `graphqlOperations` | `nop.actuator.endpoint.graphql-operations.enabled` |
| `vfs` | `nop.actuator.endpoint.vfs.enabled` |
| `modules` | `nop.actuator.endpoint.modules.enabled` |
| `routes` | `nop.actuator.endpoint.routes.enabled` |
| `stats` | `nop.actuator.endpoint.stats.enabled` |
| `dumpManifest` | `nop.actuator.endpoint.dump-manifest.enabled` |
| `dump` | `nop.actuator.endpoint.dump.enabled` |
| `classpath` | `nop.actuator.endpoint.classpath.enabled` |
| `deltaOverrides` | `nop.actuator.endpoint.delta-overrides.enabled` |
| `modelLineage` | `nop.actuator.endpoint.model-lineage.enabled` |
| `gaps` | `nop.actuator.endpoint.gaps.enabled` |

子能力开关（默认 `false`，只在对应端点已启用时有意义）：

| 配置键 | 说明 |
|---|---|
| `nop.actuator.endpoint.model.content-enabled` | 允许 `model` 返回模型内容 |
| `nop.actuator.endpoint.beans.xml-enabled` | 允许 `beans` 返回合并后的 bean XML |
| `nop.actuator.endpoint.delta-overrides.content-enabled` | 允许 `deltaOverrides` 返回逐层原始内容 |

### 4.6 与 `nop.debug` 解耦

- actuator 的 bean 条件不使用 `enableIfDebug`，代码不读取 `AppConfig.isDebugMode()` 做门控。
- `capabilities` 与 `dumpManifest` 把 `debugMode` 作为**信息字段**返回，帮助调用方理解 `_dump` 是否可能有内容；它不影响任何端点的可用性。
- `DevDoc`/`DevTool` 的 bean 在 `nop.debug=false` 时不存在，actuator 不注入它们；需要的能力直接取自平台 API。
- `dump` 端点读取 `dump:` 命名空间。目录不存在时返回空清单或 `exists=false`，不报“未开启调试”。

### 4.7 不新增公开路径

- 端点只出现在 `/r/NopActuator__*` 与 `/graphql` 下；[auth-service.beans.xml](nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/beans/auth-service.beans.xml) 已把 `/r/*`、`/graphql*` 归入 `authPaths`/`servicePaths`。
- `AuthFilterConfig.publicPaths` 不得增加 `/r/NopActuator_*`、`/graphql` 或任何 actuator 前缀。
- 不得通过 `nop.actuator.enabled=true` 隐式设置 `nop.auth.service-public=true`。
- 不使用 `@Auth(publicAccess=true)`；所有端点显式声明角色。
- 不注册新的 servlet/filter/WS/JSON-RPC 路径，因此不存在第二套路径分类。

### 4.8 错误语义

| 情形 | 结果 |
|---|---|
| L1 不满足 | 容器里没有 `NopActuator`，调用方得到平台标准的“未知操作”错误 |
| L2 不满足 | 同上（端点 bean 全部不存在） |
| L3 不满足 | 同上（该端点 bean 不存在） |
| 未认证 / 无用户上下文 | `nop.err.actuator.no-auth` |
| 无 `IActionAuthChecker` | `nop.err.actuator.no-auth-checker` |
| 非管理员 | `nop.err.actuator.permission-denied` |
| 超过限流 | `nop.err.actuator.rate-limited` |
| 非法路径 / 内部路径 | `nop.err.actuator.invalid-path` / `nop.err.actuator.internal-path-not-allowed` |
| 非法游标 | `nop.err.actuator.invalid-cursor` |
| 非法参数组合 | `nop.err.actuator.invalid-argument` |
| 子能力未开放 | `nop.err.actuator.feature-disabled` |
| 当前实现不支持该能力 | `nop.err.actuator.not-supported` |
| 强制字段已超过硬上限 | `nop.err.actuator.response-too-large` |
| 底层读取失败 | `nop.err.actuator.read-failed`（保留 `path` 参数，不拼接底层堆栈） |

错误信息统一英文；错误码定义在 `NopActuatorErrors`。

当 `nop.auth.enable-action-auth=true` 且 checker 在位时，平台的 `@Auth` 错误可能先于本表错误返回；优先级见 5.2 的表。

---

## 五、认证、授权与安全模型

### 5.1 威胁模型

**参与者**

| 参与者 | 假设 | 结果 |
|---|---|---|
| 未认证调用方 | 可能能到达 `/graphql` 或 `/r/*`（例如宿主漏配认证） | 必须拒绝；actuator 不依赖宿主一定正确 |
| 已认证非管理员 | 有合法会话，但无 admin/nop-admin 角色 | 必须拒绝 |
| 管理员 | 有合法会话与管理员角色，但令牌可能被窃取 | 允许，但输出最小化、脱敏、有界 |
| 无鉴权模型的部署 | 没有 `IActionAuthChecker` bean | 必须拒绝（fail-closed），而不是“无 checker 则不检查” |
| AI 分析系统 | 会把响应写入上下文、日志或第三方模型 | 输出即数据外流面；默认不返回明文密钥，不返回全量环境 |
| 恶意/被污染的模型内容 | VFS 中的模型、dump、bean XML 可能包含密钥或注入片段 | 结构化脱敏、限长、不执行任何内容 |

**资产**

- 配置密钥：数据库口令、JWT/加密密钥、第三方 `client-secret`、`access-key`。
- bean 配置：类名、依赖关系、内部组件拓扑。
- 模型内容：合并后的 XDSL，可能含数据源、SQL、权限规则、业务规则。
- 租户与文件系统路径：租户 id、项目绝对路径、jar 路径。
- GraphQL 权限元数据：角色与权限集合。
- SQL 文本与统计：表名、列名、语句模板。

**信任边界**

- 宿主 HTTP 层负责登录与会话；actuator 假设用户上下文已建立，但**独立复核**授权模型是否存在。
- `IActionAuthChecker` 与 `IUserContext` 由 `nop-auth` 或宿主提供；actuator 不实现认证。
- 输出一旦离开进程即不可控；因此所有内容在进程内完成脱敏和限界。

**actuator 不读取的数据**

- 不查询业务数据库、不访问 ORM 实体、不读业务文件。
- 不返回原始环境变量表；只返回被配置系统引用的配置变量。
- 不返回 SQL 绑定参数（`lastSlowParameters` 一律省略）。
- 不跨租户读取资源；租户层只报告是否存在当前租户层。

### 5.2 授权决策

每个端点方法都必须：

1. 声明 `@Auth(roles = "admin,nop-admin")`。
2. 在方法体第一行调用 `ActuatorAccessGuard.requireAdmin(IServiceContext)`。

```
requireAdmin(context):
    user = context?.getUserContext() ?? IUserContext.get()
    if user == null:
        throw ERR_ACTUATOR_NO_AUTH

    checker = context?.getActionAuthChecker()
    if checker == null and BeanContainer.isInitialized():
        checker = BeanContainer.instance().tryGetBeanByType(IActionAuthChecker.class)
    if checker == null:
        throw ERR_ACTUATOR_NO_AUTH_CHECKER

    if not (user.isUserInRole("admin") or user.isUserInRole("nop-admin")):
        throw ERR_ACTUATOR_PERMISSION_DENIED
```

**理由**

- `@Auth` 注解在 `IActionAuthChecker` 缺失且 `nop.auth.require-auth-checker=false`（默认）时是 fail-open（[GraphQLActionAuthChecker.java](nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/engine/GraphQLActionAuthChecker.java) 的 `isAllowAccess`）。仅靠注解不满足 fail-closed。
- `nop.auth.enable-action-auth` 默认 false 时，GraphQL 引擎不会把 checker 放进执行上下文，`@Auth` 根本不生效。守卫从容器解析 checker，因此不受该全局开关影响。
- 检查 checker 是否存在，是在检查“本部署是否安装了授权模型”；缺失时角色信息不可信，宁可全部拒绝。
- `admin` / `nop-admin` 与平台既有管理员判定一致（`DefaultActionAuthChecker`、`SiteMapProviderImpl`）。actuator 在自己的策略中声明这两个角色名，不依赖 `nop-auth-service` 的常量类，避免把 DAO/ORM 拖进内省模块。
- MCP 或其它 `IBizObject` 适配器不构成旁路：没有用户上下文或 checker 时，守卫同样拒绝。

**拒绝的替代方案**

- 只依赖 `@Auth`：在上述两种默认配置下会 fail-open。
- 依赖 `nop.auth.require-auth-checker=true`：这是全局部署开关，actuator 不能要求整个应用为它改配置；守卫自带同样的严格性。
- 用权限码 `nop/actuator/read` 代替角色：需要新增 auth 资源与授权数据，扩大部署面；角色判定已足够，且与 DevDoc 的先例一致。
- 允许匿名或 `publicAccess`：与“admin-only”直接冲突。

**与平台 `@Auth` 错误的优先级**

平台检查先于方法执行，守卫只在方法被调用后生效；因此调用方看到的错误取决于部署配置：

| 配置 | 检查者 | 结果 |
|---|---|---|
| `nop.auth.enable-action-auth=true` | checker 存在 | 非管理员在进入方法前得到平台错误（`nop.err.auth.no-permission` 等），不是 `nop.err.actuator.permission-denied` |
| `nop.auth.enable-action-auth=true`、`nop.auth.require-auth-checker=true` | checker 缺失 | 平台错误 `nop.err.graphql.no-action-auth-checker`，方法不执行 |
| `nop.auth.enable-action-auth=true`、`nop.auth.require-auth-checker=false` | checker 缺失 | 平台放行（fail-open），方法执行，守卫抛 `nop.err.actuator.no-auth-checker` |
| `nop.auth.enable-action-auth=false` | 任意 | 平台不检查，方法执行，守卫给出 `no-auth` / `no-auth-checker` / `permission-denied` |

两种错误都表示拒绝；文档保留平台错误而不是改写它，是为了不破坏既有错误映射。

### 5.3 脱敏

统一由 `ActuatorRedactor` 执行。脱敏是“宁可过度”的确定性规则，不是语义判断；没有解除掩码的配置。

**名称归一化与匹配**

```
normalizeName(name):
    insert '-' at lower→upper、letter→digit、digit→letter boundaries
    lowercase
    split on [^a-z0-9]+
    return segments

matchesSecretName(name):
    segments = removeNumericSegments(normalizeName(name))
    for i in 0..segments.length-1:
        for j in i..segments.length-1:
            if concat(segments[i..j]) in SECRET_TOKENS:
                return true
    return false
```

`SECRET_TOKENS` 是**归一化段序列**的集合，不是子串集合：

```
password passwd pwd secret token credential
apikey accesskey secretkey privatekey enckey
encryptkey encryptionkey aeskey signkey masterkey hmackey jwtkey
salt jwt cookie authorization sessionid connectionstring dsn
keystore keypassword
```

匹配结果：

| 名称 | 段 | 结果 |
|---|---|---|
| `nop.datasource.password` | `[nop,datasource,password]` | 命中 `password` |
| `nop.integration.feishu.encryptKey` | `[nop,integration,feishu,encrypt,key]` | 命中 `encryptkey` |
| `nop.config.encrypt-key` | `[nop,config,encrypt,key]` | 命中 `encryptkey` |
| `encoding-aes-key` | `[encoding,aes,key]` | 命中 `aeskey` |
| `client_secret` | `[client,secret]` | 命中 `secret` |
| `apiKey` | `[api,key]` | 命中 `apikey` |
| `keyboard` | `[keyboard]` | 不命中 |
| `monkey` | `[monkey]` | 不命中 |
| `tokenizer` | `[tokenizer]` | 不命中 |
| `api-key-1` | `[api,key]`（去掉纯数字段） | 命中 `apikey` |
| `password2` | `[password]` | 命中 `password` |
| `aes256Key` | `[aes,key]` | 命中 `aeskey` |

**过度掩码是有意取舍**：任意连续段窗口匹配会误伤同名的非密钥字段（例如 `page.token`、`authorization-header`），但误伤只损失可读性，漏掩码会泄露密钥；被掩码字段的名称仍然返回。单独的 `key` 不是 token，因此 `cache.key`、`sort.key` 不被掩码——只有已知的复合密钥名（`encryptKey`、`aesKey`、`masterKey` 等）命中。

真实名称锚点：[FeishuCredentials.java](nop-integration/nop-integration-feishu/src/main/java/io/nop/integration/feishu/client/FeishuCredentials.java) 的 `encryptKey`、[ConfigConstants.java](nop-core-framework/nop-config/src/main/java/io/nop/config/ConfigConstants.java) 的 `nop.config.encrypt-key`、以及 `encoding-aes-key` 都归一化为以 `encryptkey`/`aeskey` 结尾的段序列。

`StringHelper.maskSecretVar`（[StringHelper.java](nop-kernel/nop-commons/src/main/java/io/nop/commons/util/StringHelper.java)）的 `secret`/`password` 后缀规则是本算法的子集：actuator 保留该基线，再用段匹配覆盖 `encryptKey`、`accessKey`、`apiKey`、`token`、`credential`、`salt`、`cookie` 等名称。不能只依赖它。

**值形态规则（辅）**

无论名称如何，命中以下形态即处理：

- PEM 私钥块 → 整体 `***`。
- JWT 三段式（首段 `eyJ`）→ 整体 `***`。
- 带 userinfo 的 URL（`scheme://user:pass@host`）→ 只替换 userinfo。
- `@sec:` 前缀，或 `v1:` 开头且后续为 base64 字符、长度不小于 16 的密文 → 整体 `***`。
- 连接串内嵌凭据：字符串中的 `password=...`、`secret=...`、`token=...`、`accessKey=...` 等键值对 → 只替换值部分，保留键名与分隔符。

**按内容类型应用**

| 内容 | 规则 |
|---|---|
| `config` 条目 | 对配置名跑 `matchesSecretName`；对 `value`/`defaultValue` 跑值形态；对 `location` 跑 URL userinfo |
| JSON/YAML | 递归遍历；键名命中则整值替换为 `***`，否则对字符串标量跑值形态 |
| XML `<property name="x">` | 整个子树以 `x` 为名称上下文，任一后代标量命中即替换 |
| XML `<constructor-arg>`、无上下文的 `<value>` | 没有可靠的参数名，**一律掩码字面量 `value`**；`<ref>`、嵌套 bean 结构与 `index` 保留 |
| XML 元素属性 | 以“元素名 + 属性名”为上下文；例如 `bean/@class` 不掩码，`property/@value` 继承 property 名 |
| 非结构化文本 | 只跑值形态规则，标注 `redactionMode="best-effort-text"` |
| 截断后的 XML | 可能不完整而无法解析，退化为文本规则并标注 `best-effort-text` |

名称规则与值形态规则是逻辑或：名称未命中时，标量值仍然要跑值形态规则（例如 `<property name="url" value="jdbc:mysql://user:pass@host/db">` 的 userinfo、`...?password=abc` 的内嵌凭据）。

`<constructor-arg>` 的默认掩码是有意的过度掩码：构造参数常常就是数据源口令或客户端密钥，而 Java 参数名在运行期不可靠。代价是 `constructor-arg` 中的普通字面量也会变成 `***`；需要结构化细节时使用 bean summary 视图，而不是 XML 视图。

**边界与残余风险**

- 不返回明文，也不返回“是否等于某个猜测值”的提示；不返回密钥长度。
- `config` 端点即使 `includeValues=true`，被掩码项也只返回 `value=null`、`defaultValue=null`、`masked=true`、`maskReason`。
- `stats` 的 `lastSlowParameters` 恒省略；`executeErrorLast` 只保留错误码与脱敏后的短消息。
- 自由文本中不构成已知形态的密钥仍可能漏过；这是显式接受的残余风险，高敏内容视图默认关闭。
- 脱敏计数汇总到 `meta.redactedCount`；部分替换按一次计数。

### 5.4 输出边界与限流

- **字节预算**：每次请求创建一个 `OutputBudget`，上限为 `min(请求 maxBytes, nop.actuator.max-response-bytes)`。所有列表和文本共享同一个预算，不是每字段各自一份。
- **文本限读**：从 `IResource.getInputStream()` 按上限读取，禁止“先 `readText()` 再 `substring`”。平台 API 只提供完整字符串时（如 `XNode.xml()`），在返回前二次截断，并在设计上接受这一次内存峰值。
- **分页单一契约**：每个扁平列表都用 `limit` + `cursor`，续页信息只放在 `meta.truncated` / `meta.nextCursor`。唯一的例外是 `stats`：一次请求可返回三个互相独立的列表，每个分区自带 `truncated`/`nextCursor`（见 8.3），顶层 `meta.nextCursor` 恒为 null。
- **limit 夹取**：`limit` 夹到 `[1, min(max-page-size, 端点绝对上限)]`。`vfs` 的绝对上限是 `max-vfs-entries`，因此默认有效上限是 `min(200, 1000)=200`；`max-vfs-entries` 同时是整个请求（含 depth 展开）的收集上限。发生夹取时 `meta.warnings` 增加 `limit-clamped`。
- **total 语义**：数据源是已物化集合时返回分页前的精确总数；需要额外全量遍历的树返回 null（见 6.1）。
- **truncated 汇总**：`meta.truncated` 是所有截断来源（列表条数、字节预算、深度/节点上限、文本上限）的逻辑或；`meta.nextCursor` 只在唯一的扁平列表仍有稳定续点时为非空。嵌套内容载体（`NopActuatorContent`）内部的 `truncated` 是字段级细节，不是第二套分页契约。
- **游标**：`base64url(JSON.stringify({v:1, endpoint, scope, after}))`。`scope` 是归一化请求参数（模式、路径、过滤器等）的短摘要，`after` 是稳定排序键。服务端校验 `v`、端点 id、`scope` 和 `after` 非空；任一不匹配则 `nop.err.actuator.invalid-cursor`。游标不携带偏移量，避免并发变化导致漏项/重项。
- **确定性排序**：每个列表声明唯一的稳定排序键（路径、名称、bean id、操作名等），并在文档中逐端点写明。
- **深度/节点上限**：VFS 深度、血缘深度、血缘节点数都有硬上限；请求参数只能降低不能提高。
- **限流**：按 `userId + ':' + endpointId` 使用有界本地缓存中的 `IRateLimiter`（`DefaultRateLimiter`）。超限立即失败，不排队、不阻塞请求线程。缓存条目上限 `nop.actuator.rate-limit.max-keys`，过期条目自动淘汰。
- **无长操作**：不做全仓 VFS 扫描、不扫 jar 内容、不遍历全部类路径资源；所有遍历都必须有前缀和上限。

### 5.5 只读姿态

- 全部方法为 `@BizQuery`；模块不定义任何 `@BizMutation`。
- 不调用 `IResourceStore.saveResource`、`IResource.getOutputStream`、`ResourceHelper.writeText`、`VirtualFileSystem.refresh`、`ResourceComponentManager.clearAllCache`、`GraphQLEngine.clearCache`。
- 唯一允许的副作用是 `model` 端点通过 `ResourceComponentManager.loadComponentModel` 正常读入并填充平台缓存；这与任何请求期模型装载相同，不使缓存失效。
- `model` 触发的 XDSL 装载与平台普通模型装载走同一条路径（包括 `x:gen-extends` 的既有求值）；actuator 不改变执行上下文，也不额外暴露可写 scope。
- `nop.debug=true` 时平台装载器可能顺带写 `_dump`；这是平台既有行为，不是 actuator 的写操作。actuator 本身不写。
- 不暴露 `DevTool` 的两个破坏性操作，也不代理它们。

### 5.6 审计与日志

- actuator 不新增请求日志，不记录参数或返回值。GraphQL 操作已经经过平台的 `GraphQLAuditOperationInvoker` 链路，审计归属不变。
- 失败只通过 `NopException` 错误码表达；底层异常作为 cause 保留给服务端日志，不进入响应。
- 限流拒绝不记录用户输入，只记录端点 id 与用户 id 的短日志（可选 DEBUG）。

### 5.7 残余风险

| 风险 | 处置 |
|---|---|
| 管理员令牌被窃取 | 端点级开关 + 限流 + 脱敏；不提供明文密钥，降低一次性全量泄露 |
| 配置键名本身泄露拓扑 | 显式端点开关；不需要时只开 `capabilities`/`modules`/`gaps` |
| GraphQL schema 在标准内省关闭时仍可见 | 这是 actuator 的有意能力：仅管理员、仅显式开启 `graphqlSchema` 端点；不改变 `nop.graphql.schema-introspection.enabled` 对其它调用方的效果 |
| SQL 文本包含敏感字面量 | `lastSlowParameters` 恒省略；SQL 文本限长；可用 `includeSqlText=false` 只取统计 |
| 模型内容含未知格式的密钥 | 结构化脱敏 + 值形态规则 + 最佳努力标注；高敏端点默认关闭内容视图 |
| 差量层 id 泄露定制结构 | 仅管理员；`deltaOverrides` 端点默认关闭 |
| 宿主认证配置错误 | actuator 自身 fail-closed 守卫，不依赖宿主 |

---

## 六、端点契约总览

### 6.1 公共信封

所有端点返回一个 `@DataBean`，第一个字段是 `meta`（类型 `NopActuatorResultMeta`，字段见 6.4）。

通用规则：

- 列表字段在语义适用时永不为 `null`；无数据时为空列表。整个视图/分区不适用时字段可为 `null`（例如 `beans.view=xml` 时 `beans.beans=null`，`routes.includeOperations=false` 时 `routes.operationRoutes=null`），每个端点契约逐字段说明。禁止用 `null` 表示“空列表”。
- 可选标量用装箱类型，缺省为 `null`。
- `total`：数据源是已物化集合（bean、配置引用、模型类型、GraphQL 操作、模块、统计、classpath 条目等）时为分页前的精确总数；对需要额外全量遍历的树（VFS、模型资源清单、dump 清单）为 `null`，不得为了填 `total` 做无界遍历。
- 所有 `long` 时间戳为 epoch millis；所有耗时字段明确单位（统计端点保留源数据的 nanos，并在页面对象上标注 `timeUnit`）。
- 所有文本字段有上限；文本被截断时由承载它的 `NopActuatorContent.truncated` 标记，并汇总到 `meta.truncated`。
- 所有响应字段名使用 lowerCamelCase；类型名使用 `NopActuator` 前缀的 PascalCase。

### 6.2 操作命名

| 形态 | 示例 |
|---|---|
| GraphQL 字段 | `NopActuator__models` |
| REST | `POST /r/NopActuator__models` |
| 端点 id / 配置键片段 | `models` / `nop.actuator.endpoint.models.enabled` |
| 结果类型 | `NopActuatorModelListResult` |

### 6.3 端点清单

| 层 | id | 方法 | 敏感度 | 数据来源 |
|---|---|---|---|---|
| P0 | `capabilities` | query | low | 端点注册表 + 容器 bean + 配置 |
| P0 | `models` | query | medium | `ResourceComponentManager` + VFS |
| P0 | `model` | query | medium | `ResourceComponentManager` + VFS |
| P0 | `beans` | query | high | `IBeanContainerImplementor` |
| P0 | `config` | query | high | `IConfigProvider` |
| P0 | `graphqlSchema` | query | medium | `IGraphQLSchemaLoader` |
| P0 | `graphqlOperations` | query | medium | `IGraphQLSchemaLoader` |
| P0 | `vfs` | query | medium | `IVirtualFileSystem` |
| P1 | `modules` | query | low | `ModuleManager` |
| P1 | `routes` | query | medium | `AuthFilterConfig` + `IHttpServerFilter` + schema |
| P1 | `stats` | query | high | `GlobalStatManager` |
| P1 | `dumpManifest` | query | low | `dump:` 命名空间 |
| P1 | `dump` | query | high | `dump:` 命名空间 |
| P1 | `classpath` | query | medium | `getClassPathResources` + `java.class.path` |
| P2 | `deltaOverrides` | query | medium | VFS 差量层 getter + 原始资源 |
| P2 | `modelLineage` | query | medium | `ResourceComponentManager.getModelDepends` |
| P2 | `gaps` | query | low | 静态缺口表 + 廉价动态探测 |

敏感度表示端点**默认参数**下能返回的最高级别数据。开启内容子能力后，`model` 与 `deltaOverrides` 的实际敏感度升为 high；`dump`、`config`、`beans`、`stats` 默认为 high。

**交付分层**：P0 是首个可独立交付面，只依赖 `nop-core`/`nop-biz`/`nop-graphql-core` 的既有能力，回答“这个应用里有什么模型、bean、配置、schema、文件”。P1/P2 是加性端点，各自独立门控，可以任意子集交付；任何一级缺失都不改变其它端点的契约。分层表达暴露风险与实现依赖的顺序，不是版本承诺。

### 6.4 共享类型

```json5
NopActuatorLayerRef {
  kind: "base" | "delta" | "tenant" | "in-memory" | "unknown",
  id: null | "app" | "product" | "platform" | "<tenant-id>"
}

NopActuatorResultMeta {
  endpoint: "models",          // 端点 id，与 GraphQL 方法名一致
  generatedAt: 1760000000000,  // CoreMetrics.currentTimeMillis()
  truncated: false,            // 所有截断来源的逻辑或
  nextCursor: null,            // 仅当唯一扁平列表有稳定续点时非空；stats 恒为 null
  warnings: [],                // 英文短码，不含敏感值
  redactedCount: 0             // 本响应中被脱敏的字段数（部分替换按一次计）
}

NopActuatorErrorInfo {
  code: "nop.err.actuator.read-failed",
  message: "short English message"   // 不含堆栈、不含文件内容
}

NopActuatorContent {
  view: "json" | "xml" | "text",
  format: null | "application/json" | "text/xml" | "text/yaml" | "text/plain" | "application/graphql",
  text: null | "...",
  bytes: 0,                          // 返回文本的 UTF-8 字节数
  truncated: false,
  redactedCount: 0,
  redactionMode: "structured" | "best-effort-text" | "none",
  omittedReason: null | "content-disabled" | "not-json-serializable" | "binary" | "budget-exhausted" | "format-unsupported"
}
```

### 6.5 逐端点脱敏摘要

| 端点 | 脱敏规则 |
|---|---|
| `capabilities` | 无自由文本；只输出上限、能力布尔值与授权是否可用，且只对已授权管理员可见 |
| `models` | 只输出路径、类型与层元数据，不读内容，无内容脱敏 |
| `model` | 内容经 `ActuatorRedactor`；XML/JSON 结构化，截断或未知格式退化为最佳努力文本规则 |
| `beans` | summary 不含属性值；xml 视图按属性名/属性子树结构化脱敏 |
| `config` | 名称规则 + 值形态规则；默认值同样掩码；不返回密钥长度 |
| `graphqlSchema` | 清除参数默认值；类型、字段、参数名与描述本身不脱敏 |
| `graphqlOperations` | 不返回参数默认值；角色/权限集合是授权元数据，不是密钥 |
| `vfs` | 只输出路径、层与元数据；不读内容 |
| `modules` | 模块元数据；不含配置值或请求内容 |
| `routes` | 路径模式与过滤器顺序；不含请求内容或过滤器内部配置 |
| `stats` | SQL 文本限长；`lastSlowParameters` 恒省略；错误只保留错误码与脱敏短消息 |
| `dumpManifest` | 只列路径、大小与时间 |
| `dump` | 文本按结构化或最佳努力规则脱敏 |
| `classpath` | 只列 classpath 条目路径、类型与大小 |
| `deltaOverrides` | 路径/层 id 等元数据不脱敏；层内容逐层脱敏并共享字节预算 |
| `modelLineage` | 只输出依赖路径、层与版本元数据 |
| `gaps` | 静态描述，不含运行时值 |

### 6.6 路径与层分类契约

所有端点共用 `ActuatorPathHelper.classify(rawPath)`，不得各自写一套判定：

```
classify(rawPath):
    if rawPath == null:
        return null
    if ResourceHelper.isTenantPath(rawPath):
        return tenant(id = segment after "/_tenant/")
    if ResourceHelper.isDeltaPath(rawPath):
        return delta(id = ResourceHelper.getDeltaLayerId(rawPath))
    if rawPath startsWith "/_":
        return unknown

    inMem = VirtualFileSystem.instance().getInMemoryLayer()
    if inMem != null:
        memResource = inMem.getResource(rawPath, true)
        effective = VirtualFileSystem.instance().getResource(rawPath, true)
        if memResource != null and effective != null and memResource.equals(effective):
            return in-memory

    return base
```

判定依据：

- 租户层与差量层的路径前缀是公开常量（`/_tenant/`、`/_delta/`），层 id 由 `ResourceHelper` 解析。
- 内存覆盖层没有独立路径前缀；因此用“内存 store 对该路径返回的资源与有效资源相等”来判定。`IResource.equals` 的语义是类型 + 路径，内存资源与基础/差量资源类型不同，不会误判；若两个实现恰好相等，则判定为内存层，因为它在查找顺序中最高。
- 其它以 `/_` 开头的内部路径标 `unknown`，不猜测。
- 分类结果只描述**资源所在层**，不描述租户是否启用；后者由 `ResourceTenantManager` 单独报告。

---

## 七、P0 端点契约

### 7.1 `capabilities`

**目的**：自描述。回答“这个部署开放了哪些端点、上限多少、授权与差量层能力是否可用”。

**参数**：无。

调用方发现协议：先调用 `capabilities`；若该操作不存在（L1/L2/L3 任一未满足），按平台的未知操作错误处理，不把“没有 actuator”误判为“端点为空”。

**输出**

```json5
NopActuatorCapabilitiesResult {
  meta,
  module: {
    moduleId: "nop/actuator",
    moduleName: "nop-actuator",
    version: "2.0",                  // ModuleModel.version；app.module.yaml 缺失时 ModuleManager 填 "1.0"，文件存在但未声明时为 null
    classpathPresent: true
  },
  endpoints: [                       // 按 id 升序；包含全部已注册端点，enabled 反映 bean 是否存在
    {
      id: "models",
      layer: "P0",
      configKey: "nop.actuator.endpoint.models.enabled",
      enabled: true,
      readOnly: true,
      adminOnly: true,
      sensitivity: "medium",
      description: "List registered model types or model resources under a path"
    }
  ],
  limits: {
    maxResponseBytes, defaultPageSize, maxPageSize, maxModelBytes, maxDumpBytes,
    maxVfsDepth, maxVfsEntries, maxLineageDepth, maxLineageNodes,
    maxConfigValueLength, maxSqlTextLength,
    rateLimitPermitsPerSecond, rateLimitMaxKeys
  },
  features: {
    modelContentEnabled: false,           // nop.actuator.endpoint.model.content-enabled
    beansXmlEnabled: false,               // nop.actuator.endpoint.beans.xml-enabled
    deltaOverridesContentEnabled: false   // nop.actuator.endpoint.delta-overrides.content-enabled
  },
  auth: {
    userContextPresent: true,
    actionAuthCheckerPresent: true,
    adminRoles: ["admin", "nop-admin"]
  },
  vfs: {
    deltaLayerIdsSupported: true,
    deltaLayerCount: 0,               // null 表示不支持
    inMemoryLayerPresent: false,
    tenantLayerEnabled: false
  },
  debugMode: false                    // 仅信息字段，不影响任何端点
}
```

**边界**：端点数量等于注册表条目数，响应整体受 `max-response-bytes` 约束；`endpoints` 不返回端点内部实现类名。`auth` 字段只对已经通过守卫的管理员可见。

**复用**：`ModuleManager`、`IBeanContainer.getBeansOfType`、`VirtualFileSystem`、`AppConfig`。

### 7.2 `models`

**目的**：两种模式。无 `path` 时返回**模型类型注册表**（平台注册了哪些模型类型、各支持哪些文件类型）。有 `path` 时返回该 VFS 子树下的**模型资源清单**（只列资源，不装载）。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `path` | String | 否 | null | 普通虚拟路径；给出即进入 inventory 模式 |
| `depth` | Integer | 否 | 1 | 1..`nop.actuator.max-vfs-depth` |
| `limit` | Integer | 否 | 50 | 夹到 `[1, max-page-size]` |
| `cursor` | String | 否 | null | 上一页 `meta.nextCursor` |

**输出**

```json5
NopActuatorModelListResult {
  meta,
  mode: "registry" | "inventory",
  registry: null | {
    total: 0,
    modelTypes: [{
      modelType: "xmeta",
      xdefPath: "/nop/schema/xmeta.xdef",
      xdslFileType: "xmeta",
      fileTypes: ["xmeta"],
      primaryLoaderFileType: "xmeta",
      primarySaverFileType: null,
      supportVersion: false,
      resolveInDir: null,
      transformerNames: []
    }]
  },
  inventory: null | {
    path: "/nop/auth/model",
    depth: 1,
    total: null,
    entries: [{
      path: "/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
      resolvedPath: "/_delta/app/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
      layer: { kind: "delta", id: "app" },
      modelType: "xmeta",
      fileType: "xmeta",
      size: 1234,
      lastModified: 1760000000000
    }]
  }
}
```

**边界**

- `path` 必须是普通虚拟路径（`/` 开头、无 `:`、无 `..`），且不得以 `/_` 开头；内部路径由 `dump`/`deltaOverrides` 等类型化端点负责。
- inventory 遍历按字典序 BFS，深度受限，条目数受限，游标是最后一个 `path`。
- registry 模式按 `modelType` 升序，游标是最后一个 `modelType`。
- 不装载模型，不读文件内容，只做存在性与元数据查询。

**复用**：`ResourceComponentManager.getAllModelConfigs()`、`VirtualFileSystem.getChildren()`、`ActuatorPathHelper.classify()`、`IResource.length()/lastModified()`。

### 7.3 `model`

**目的**：读取单个模型的合并结果与来源元数据。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `path` | String | 是 | — | 普通虚拟路径 |
| `view` | String | 否 | `meta` | `meta` / `json` / `xml` / `text` |
| `maxBytes` | Integer | 否 | null | 只能降低上限 |

**输出**

```json5
NopActuatorModelDetailResult {
  meta,
  path: "/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
  exists: true,
  resolvedPath: "/_delta/app/nop/auth/model/...",
  layer: { kind: "delta", id: "app" },
  modelType: "xmeta",
  fileType: "xmeta",
  xdefPath: "/nop/schema/xmeta.xdef",
  size: 1234,
  lastModified: 1760000000000,
  tracked: true,                      // ResourceComponentManager 是否已有依赖记录
  dependencyVersion: 42,              // 无记录时为 null
  loadError: null,                    // 装载失败时 NopActuatorErrorInfo
  content: null                       // view=meta 时为 null
}
```

`content` 形如 `NopActuatorContent`：

| view | 内容 | 失败语义 |
|---|---|---|
| `meta` | `null` | — |
| `json` | `loadComponentModel(path)` 后用 `IJsonSerializable` 序列化 | 模型不可 JSON 序列化时 `omittedReason="not-json-serializable"`；装载失败时 `loadError` 非空且 `content=null` |
| `xml` | 有效 VFS 资源的原始文本 | 资源不存在时 `content=null` |
| `text` | 同 `xml`，不做格式假设 | 同上 |

**边界**

- 内容视图要求 `nop.actuator.endpoint.model.content-enabled=true`；否则 `content.omittedReason="content-disabled"`，不视为错误。
- `json` 使用限长 JSON 写入器，不先构造完整字符串。
- 内容经过 `ActuatorRedactor`；XML 完整时结构化脱敏，截断时退化为文本规则。
- 不存在的路径返回 `exists=false` 与空内容，不抛错；非法路径或内部路径抛错。
- 装载在请求线程执行，不持有额外锁；平台的模型装载等待已有上界配置。

**复用**：`ResourceComponentManager.loadComponentModel/getModelDepends`、`IJsonSerializable`、`VirtualFileSystem.getResource`、`ActuatorPathHelper.classify`。

### 7.4 `beans`

**目的**：IoC 容器中最终启用的 bean 清单；可选返回合并后的 bean 配置 XML。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `view` | String | 否 | `summary` | `summary` / `xml` |
| `limit` | Integer | 否 | 50 | 仅 summary |
| `cursor` | String | 否 | null | 仅 summary |
| `maxBytes` | Integer | 否 | null | 仅 xml |

**输出**

```json5
NopActuatorBeanListResult {
  meta,
  view: "summary",
  total: 0,
  beans: [{                          // view=xml 时为 null（该视图不适用）
    id: "nopActuatorModelsEndpoint",
    names: [],                      // 别名
    scope: "singleton",
    beanTypes: ["io.nop.actuator.endpoint.NopActuatorModelsEndpoint"],
    location: "/nop/actuator/beans/app-actuator.beans.xml",
    resolved: true                  // false 表示容器只给出了 id，没有对应 IBeanDefinition
  }],
  xml: null                          // view=summary 时为 null；view=xml 时为 NopActuatorContent
}
```

**边界**

- summary 是两步枚举：先由 `toConfigNode()` 取已启用 bean 的 id 集合（与 XML 视图同源），再对每个 id 调 `getBeanDefinition(id)` 取 `names`/`scope`/`beanTypes`/`location`。不在 XNode 上解析属性，避免默认值和缺省属性丢失。
- `getBeanDefinition(id)` 返回 null 时保留 `{id, resolved:false}`，其余字段为默认值（空列表、`scope=null`、`location=null`），不中断整个响应。
- summary 按 bean id 升序分页；`total` 是已启用 bean 的数量。
- `view=xml` 要求 `nop.actuator.endpoint.beans.xml-enabled=true`，否则 `nop.err.actuator.feature-disabled`。
- XML 视图经过 XML 结构化脱敏（见 5.3：`property` 子树继承名称上下文，`constructor-arg` 字面量默认掩码，`@cfg:` 占位符不展开）；有字节上限。
- 只反映**已启用**的 bean（`toConfigNode()` 的既有语义）；disabled bean 不出现。
- 容器不是 `IBeanContainerImplementor` 时抛 `nop.err.actuator.not-supported`，不做反射兜底。

**复用**：`BeanContainer.instance()` 转 `IBeanContainerImplementor`，`toConfigNode()`（与 `DevDocBizModel.beans` 同一操作）与 `getBeanDefinition(id)`。

### 7.5 `config`

**目的**：读取运行期配置变量的键、来源、类型和（脱敏后的）值。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `name` | String | 否 | null | 精确键名；与 `prefix` 互斥 |
| `prefix` | String | 否 | null | 键名前缀，纯字符串匹配，不支持通配 |
| `includeValues` | Boolean | 否 | true | false 时只返回键与元数据 |
| `includeStatic` | Boolean | 否 | false | 是否包含静态配置值 |
| `limit` | Integer | 否 | 50 | |
| `cursor` | String | 否 | null | |

**输出**

```json5
NopActuatorConfigListResult {
  meta,
  total: 0,
  entries: [{
    name: "nop.datasource.password",
    type: "java.lang.String",
    location: "file:/.../application.yaml",
    dynamic: false,
    staticValue: false,
    value: null,
    defaultValue: null,
    valueOmitted: true,
    masked: true,
    maskReason: "secret-name",
    valueTruncated: false
  }]
}
```

**边界**

- 按名称升序分页；游标是最后一个名称。
- `name` 与 `prefix` 同时给出时 `nop.err.actuator.invalid-argument`。
- 单值最多 `nop.actuator.max-config-value-length` 字符，超出置 `valueTruncated=true`。
- `maskReason` 取值：`secret-name` / `secret-shape` / `url-userinfo` / `embedded-credential` / `null`。
- `includeValues=false` 时 `value=null`、`valueOmitted=true`、`masked=false`。
- 不返回原始环境变量 Map；环境变量只可能通过被引用的配置项间接出现。
- `defaultValue` 与 `value` 使用同一套名称/值形态脱敏；被掩码时同样为 null。

**复用**：`AppConfig.getConfigProvider().getConfigReferences()` / `getStaticConfigValues()`、`StringHelper.maskSecretVar`（作为基线规则）、`ActuatorRedactor`。

### 7.6 `graphqlSchema`

**目的**：返回当前 GraphQL schema loader 持有的合并后 SDL（业务类型与操作）。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `maxBytes` | Integer | 否 | null | 只能降低上限 |

**输出**

```json5
NopActuatorSchemaTextResult {
  meta,
  defaultsOmitted: true,
  operationCounts: { query: 0, mutation: 0, subscription: 0 },
  typeCount: 0,
  content: {
    view: "text",
    format: "application/graphql",
    text: "type Query { ... }",     // 有界
    bytes: 12345,
    truncated: false,
    redactedCount: 0,
    redactionMode: "none",
    omittedReason: null
  }
}
```

**边界**

- 先复制 schema 文档并清除参数的 default value，再调用 `toSource()`；禁止修改共享的 schema 对象。默认值属于代码常量，对分析无用，且可能包含环境相关字面量。
- 文本按行边界截断。
- 不改变 `nop.graphql.schema-introspection.enabled` 的值，也不注册 `__schema`/`__type` 解析器。
- SDL 内容以 schema loader 的 document 为准；内省内置类型（`__Schema`、`__Type` 等）由 `BuiltinSchemaLoader` 另行提供，本端点不保证包含它们。
- 无内容脱敏；schema 只含类型、字段、参数名和描述。若描述文本可能含密钥，应在源头修正描述，而不是在 SDL 上做不可靠的正则。

**复用**：`IGraphQLEngine.getSchemaLoader().getGraphQLDocument()` + `GraphQLDocument.toSource()`（与 `DevDocBizModel.graphql` 同一底层操作）、`IGraphQLSchemaLoader.getTypeDefinitions()`。

### 7.7 `graphqlOperations`

**目的**：以结构化形式列出 GraphQL 操作（query/mutation/subscription）及其参数、返回类型、授权元数据。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `opType` | String | 否 | null | `query` / `mutation` / `subscription`；空表示全部 |
| `bizObjName` | String | 否 | null | 只返回该 BizObject 的操作 |
| `limit` | Integer | 否 | 50 | |
| `cursor` | String | 否 | null | |

**输出**

```json5
NopActuatorOperationListResult {
  meta,
  total: 0,
  operations: [{
    operationType: "query",
    name: "NopActuator__models",
    bizObjName: "NopActuator",
    actionName: "models",
    description: null,
    returnType: "NopActuatorModelListResult",
    args: [{
      name: "path",
      type: "String",
      mandatory: false,
      description: null
    }],
    auth: {
      publicAccess: false,
      roles: ["admin", "nop-admin"],
      permissionSets: [],
      skipWhenNoAuth: false
    }
  }]
}
```

**边界**

- 按 `operationType` 的固定顺序（query → mutation → subscription）再按 `name` 升序。
- 参数不返回 default value。
- `permissionSets` 保留 `MultiCsvSet` 的分组语义：`[[...], [...]]`，不是拍平后的集合。
- `bizObjName` 从操作名的 `__` 前缀解析；不完整或没有 `__` 的操作被跳过并计入 `meta.warnings`（`malformed-operation-name`）。
- `opType` 非法值抛 `nop.err.actuator.invalid-argument`。
- 单个操作的参数数量上限为 64；超出时截断并在 `meta.warnings` 增加 `args-truncated`。

**复用**：`IGraphQLSchemaLoader.getOperationDefinitions/getBizObjNames/getBizOperationDefinitions`、`GraphQLFieldDefinition.getAuth/getType/getArguments`、`ActionAuthMeta`。

### 7.8 `vfs`

**目的**：以只读方式浏览虚拟文件系统，返回子项名称、解析后的实际路径与所属层，不返回文件内容。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `path` | String | 否 | `/` | 普通虚拟路径 |
| `depth` | Integer | 否 | 1 | 1..`nop.actuator.max-vfs-depth` |
| `stat` | Boolean | 否 | false | 是否返回 size/lastModified |
| `limit` | Integer | 否 | 100 | 夹到 `[1, min(max-page-size, max-vfs-entries)]` |
| `cursor` | String | 否 | null | |

**输出**

```json5
NopActuatorVfsEntryResult {
  meta,
  path: "/nop",
  exists: true,
  directory: true,
  resolvedPath: "/nop",
  layer: { kind: "base", id: null },
  total: null,
  children: [{
    name: "auth",
    path: "/nop/auth",
    directory: true,
    exists: true,
    resolvedPath: "/nop/auth",
    layer: { kind: "base", id: null },
    size: null,
    lastModified: null
  }]
}
```

**边界**

- 只接受普通虚拟路径，且拒绝 `/_` 前缀；`dump:`、`classpath:`、`temp:` 等命名空间路径一律拒绝，由对应类型化端点负责。
- BFS 展开到 `depth`；按 `path` 升序；游标是最后一个 path。
- `stat=false` 时不读取 `length()`/`lastModified()`，避免不必要的 I/O。
- `resolvedPath` 来自实际 `IResource.getPath()`；层一律由 `ActuatorPathHelper.classify` 判定（见 6.6），端点内不单独判断。
- 不读取文件内容；目录和文件都只返回元数据。
- 不存在路径返回 `exists=false`、`children=[]`，不抛错；路径是文件时 `directory=false`、`children=[]`。

**复用**：`IVirtualFileSystem.getResource/getChildren`、`IResource.exists/isDirectory/length/lastModified`、`ActuatorPathHelper.classify`。

---

## 八、P1 端点契约

### 8.1 `modules`

**目的**：列出已启用的 Nop 模块及其元数据。

**参数**：`includeTenant`（Boolean，默认 false）、`limit`、`cursor`。

**输出**

```json5
NopActuatorModuleListResult {
  meta,
  total: 0,
  modules: [{
    moduleName: "nop-auth",
    moduleId: "nop/auth",
    version: "2.0",
    displayName: "Nop Auth",
    description: null,
    author: null,
    dependsOn: [],
    dynamic: false,
    tenant: false
  }]
}
```

**边界**

- 按 `moduleName` 升序分页；`includeTenant=true` 时只读当前租户可见的模块，不跨租户。
- `version` 来自 `ModuleModel.getVersion()`：`app.module.yaml` 缺失时 `ModuleManager` 填入缺省值 `"1.0"`；文件存在但未声明 version 时为 null。
- `tenant` 是派生字段，不是 `ModuleModel` 属性：分别取 `getEnabledModuleMap(false)` 与 `getEnabledModuleMap(true)`，只出现在后者中的模块标 `tenant=true`，两者都出现的以全局条目为准标 false；`includeTenant=false` 时全部为 false。
- `dynamic` 来自 `ModuleModel.isDynamic()`（动态注册的模块）。

**复用**：`ModuleManager.getEnabledModuleMap(includeTenant)`、`ModuleModel`。

### 8.2 `routes`

**目的**：报告 HTTP 入口的鉴权分类、过滤器顺序与操作路由，不实现路由匹配。

**参数**：`includeOperations`（Boolean，默认 false）、`limit`、`cursor`。

**输出**

```json5
NopActuatorRouteInfoResult {
  meta,
  authFilter: null | {
    beanId: "nopAuthFilterConfig",   // 从容器按类型解析出的实际 bean id；多个时取排序首个并告警
    defaultPublic: true,
    servicePublic: false,
    publicPaths: ["/r/LoginApi_*", "/q/health*"],
    authPaths: ["/graphql*", "/r/*"],
    servicePaths: ["/graphql*", "/r/*", "/p/*", "/f/*", "/jsonrpc", "/px/*"],
    loginUrl: "/index.html#/login",
    logoutUrl: "/r/LoginApi__logout",
    oauthCallbackPath: null
  },
  httpFilters: [{                   // 总是列表；无实现时为空
    beanId: "nopAuthHttpServerFilter",
    className: "io.nop.auth.core.filter.AuthHttpServerFilter",
    order: 4900
  }],
  operationRoutes: null | {
    total: 0,
    routes: [{
      bizObjName: "NopActuator",
      action: "models",
      operationType: "query",
      graphqlField: "NopActuator__models",
      restPath: "/r/NopActuator__models"
    }]
  }
}
```

**边界**

- `authFilter` 在容器中没有 `AuthFilterConfig` bean 时为 null（例如未引入 `nop-auth`）；这不是错误。`beanId` 用 `getBeansOfType(AuthFilterConfig.class)` 的键解析，不硬编码；多个 bean 时取字典序首个并在 `meta.warnings` 增加 `multiple-auth-filter-configs`。
- `httpFilters` 总是列表；按 `order()` 升序、同序按 bean id。`IHttpServerFilter` 的实现 bean 由容器收集，`beanId` 来自 `getBeansOfType` 的键。
- `includeOperations=false` 时 `operationRoutes=null`；为 true 时按 `graphqlField` 升序分页。
- 游标只作用于 `operationRoutes`；`httpFilters` 是容器 bean 全集，按 order 排序后一次返回，不分页。
- 不返回 filter 的内部配置或请求处理逻辑；不计算某条 URL 最终命中哪个 filter。
- 不返回宿主（Spring/Quarkus）自己的 servlet 路由表：那不是 Nop 可移植面。

**复用**：`AuthFilterConfig`、`IBeanContainer.getBeansOfType(IHttpServerFilter.class)`、`IGraphQLSchemaLoader`。

### 8.3 `stats`

**目的**：读取 JVM 内的 JDBC/RPC 统计，提供有界、脱敏的投影。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `type` | String | 否 | `all` | `all` / `jdbc` / `rpc-server` / `rpc-client` |
| `orderBy` | String | 否 | `avg-time` | `avg-time` / `name` |
| `includeSqlText` | Boolean | 否 | true | false 时 `sql=null` |
| `limit` | Integer | 否 | 50 | |
| `cursor` | String | 否 | null | |

**输出**

```json5
NopActuatorStatSummaryResult {
  meta,
  timeUnit: "NANOS",
  jdbc: null | {
    total: 0,
    truncated: false,
    nextCursor: null,
    entries: [{
      sql: "select * from NopAuthUser where id = ?",
      sqlTruncated: false,
      dataSource: null,
      dbType: null,
      name: null,
      file: null,
      executeCount: 0,
      executeSuccessCount: 0,
      executeErrorCount: 0,
      executeAvgTime: 0,          // 源数据单位：nanos
      executeSpanNanoMax: 0,
      concurrentMax: 0,
      runningCount: 0,
      fetchRowCount: 0,
      updateCount: 0,
      lastSlowParametersOmitted: true,
      executeErrorLast: null
    }]
  },
  rpcServer: null | {
    total: 0,
    truncated: false,
    nextCursor: null,
    entries: [{
      operationName: "NopActuator__models",
      executeCount: 0, executeSuccessCount: 0, executeErrorCount: 0,
      executeAvgTime: 0, executeSpanNanoMax: 0, concurrentMax: 0, runningCount: 0,
      executeErrorLast: null
    }]
  },
  rpcClient: null | {
    total: 0,
    truncated: false,
    nextCursor: null,
    entries: [{
      serviceName: "nop-auth",
      serviceAction: "getUser",
      fullServiceName: "nop-auth:getUser",
      executeCount: 0, executeSuccessCount: 0, executeErrorCount: 0,
      executeAvgTime: 0, executeSpanNanoMax: 0, concurrentMax: 0, runningCount: 0,
      executeErrorLast: null
    }]
  }
}
```

**边界**

- `type=all` 只返回三类各自的第一页，此时 `cursor` 必须为 null（否则 `nop.err.actuator.invalid-argument`）；每类自带 `truncated` 与 `nextCursor`，后续翻页必须指定具体 `type`。
- `type=jdbc|rpc-server|rpc-client` 只返回该节，请求的 `cursor` 只作用于该节；未请求的节为 null。
- 游标编码 `{type, after}`，`scope` 绑定 `type` 与 `orderBy`。
- `lastSlowParameters` 永不返回；没有“打开参数”的开关。
- `executeErrorLast` 只映射为 `NopActuatorErrorInfo`：错误码 + 截断脱敏后的消息；不带堆栈。
- SQL 文本最多 `nop.actuator.max-sql-text-length` 字符。
- `orderBy=avg-time` 对应管理器的 `orderByAvgTime=true`；`name` 对应 false。两种排序键都必须稳定：平均耗时相同的条目按 `id` 或 SQL 字典序二次排序。
- 本端点读取 `GlobalStatManager`，与 `DevStat` BizModel 的数据源相同；`nop.biz.stat.enabled` 只控制 `DevStat` bean，不控制统计是否被采集，也不控制本端点。
- 统计是 JVM 本地的，进程重启即丢失；多实例部署只反映当前实例。

**复用**：`GlobalStatManager.getAllJdbcSqlStat/getAllRpcServerStats/getAllRpcClientStats`、`JdbcSqlStatValue`、`RpcServerStat`、`RpcClientStat`、`AbstractExecuteStat`。

### 8.4 `dumpManifest`

**目的**：列出 `dump:` 命名空间（即 `_dump/{appName}`）下的文件清单。

**参数**：`path`（默认 `/`）、`depth`（默认 2，最大 5）、`suffix`（可选，按文件名后缀过滤）、`limit`、`cursor`。

**输出**

```json5
NopActuatorDumpManifestResult {
  meta,
  root: "dump:/",
  available: true,
  debugMode: false,
  total: null,
  entries: [{
    path: "/nop/main/graphql/schema.graphql",
    rawPath: "dump:/nop/main/graphql/schema.graphql",
    name: "schema.graphql",
    directory: false,
    size: 12345,
    lastModified: 1760000000000
  }]
}
```

**边界**

- `path` 是 dump 根相对路径：必须是规范相对路径（允许前导 `/`），拒绝 `..`、反斜杠、盘符和 URL。
- 目录不存在时 `available=false`、`entries=[]`，不报错。
- 按 `path` 升序；游标是最后一个 path。
- 只列元数据，不读内容。
- `debugMode` 仅是 `AppConfig.isDebugMode()` 的信息字段。

**复用**：`dump:` 命名空间（`DumpNamespaceHandler`）、`IFile.getChildren()`、`IResource.exists/length/lastModified`。

### 8.5 `dump`

**目的**：读取单个 dump 文件的文本内容。

**参数**：`path`（必填，dump 根相对路径）、`maxBytes`。

**输出**

```json5
NopActuatorDumpContentResult {
  meta,
  path: "/nop/main/graphql/schema.graphql",
  rawPath: "dump:/nop/main/graphql/schema.graphql",
  exists: true,
  size: 12345,
  lastModified: 1760000000000,
  content: {
    view: "text",
    format: "text/plain",
    text: "...",
    bytes: 12345,
    truncated: false,
    redactedCount: 0,
    redactionMode: "best-effort-text",
    omittedReason: null
  }
}
```

**边界**

- 路径校验同 `dumpManifest`；解析后的真实路径必须仍位于 dump 根之下（拒绝前缀逃逸）。
- 只读文本；按扩展名与 NUL 字节探测判定二进制，二进制返回 `text=null`、`omittedReason="binary"`。
- 字节上限 `nop.actuator.max-dump-bytes`；按行截断。
- XML 完整时结构化脱敏；其它格式走文本规则并标注 `best-effort-text`。
- 不存在时 `exists=false`、`text=null`，不报错。
- 不写、不删、不修改 dump 文件。

**复用**：`dump:` 命名空间、`IResource.readText()`/`getInputStream()`、`TextLimitReader`、`ActuatorRedactor`。

### 8.6 `classpath`

**目的**：报告 JVM classpath 条目与 VFS classpath 索引状态，用于解释“为什么某个资源可见/不可见”。

**参数**：`limit`、`cursor`。

**输出**

```json5
NopActuatorClasspathInfoResult {
  meta,
  vfsIndex: {
    path: "classpath:nop-vfs-index.txt",
    exists: false,
    size: null
  },
  vfsClassPathResources: {
    count: 0,
    sample: [],
    sampleTruncated: false
  },
  total: 0,
  entries: [{
    path: "/path/to/nop-core-2.0.0-SNAPSHOT.jar",
    kind: "jar",
    exists: true,
    size: 1234567
  }]
}
```

**边界**

- 条目来自 `java.class.path`，按原始顺序（顺序即资源优先级），游标是条目下标。
- `java.class.path` 缺失或为空时 `entries=[]`，`meta.warnings` 增加 `classpath-property-empty`；该端点不读取 Maven 依赖树。
- `kind`：`.jar`/`.war`/`.ear` 为 `jar`，目录为 `dir`，其余 `other`。
- 不打开 jar、不枚举 jar 内容、不加载类。
- `vfsClassPathResources.count` 来自 `IVirtualFileSystem.getClassPathResources()`；在非 native-image 且未启用 VFS 索引记录的运行形态下该集合为空，这是已知缺口，在 `gaps` 中登记。
- 路径字符串限长。

**复用**：`IVirtualFileSystem.getClassPathResources()`、`System.getProperty("java.class.path")`、`File` 元数据。

---

## 九、P2 端点契约

### 9.1 `deltaOverrides`

**目的**：回答“某个路径在哪些差量层中存在、优先级顺序如何、最终生效的是哪一层”。这是差量层 getter 的直接消费者。

**参数**

| 参数 | 类型 | 必填 | 默认 | 说明 |
|---|---|---|---|---|
| `path` | String | 是 | — | 普通虚拟路径，拒绝 `/_` 前缀 |
| `includeContent` | Boolean | 否 | false | 逐层返回原始文本 |
| `maxBytes` | Integer | 否 | null | 所有层共享的内容预算 |

**输出**

```json5
NopActuatorDeltaOverridesResult {
  meta,
  path: "/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
  exists: true,                        // 有效资源是否存在
  layerInfoSupported: true,
  layers: [                            // 总是列表；不支持全局层清单时为空
    {
      layerId: "app",
      layerIndex: 0,                   // 在 getDeltaLayerIds() 中的位置，0 = 最高优先级
      exists: true,
      rawPath: "/_delta/app/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
      size: 1234,
      lastModified: 1760000000000,
      content: null                    // includeContent=false 时为 null；否则为 NopActuatorContent
    }
  ],
  chain: [{                            // 从有效资源向下的实际覆盖链（不依赖 getter）；总是列表
    chainIndex: 0,                     // 0 = 当前有效资源
    layer: { kind: "delta", id: "app" },
    rawPath: "/_delta/app/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
    exists: true
  }],
  chainTruncated: false,
  effective: { kind: "delta", id: "app" },   // 路径不存在时为 null
  base: {
    exists: true,
    rawPath: "/nop/auth/model/NopAuthUser/NopAuthUser.xmeta"
  },
  inMemoryLayerPresent: false,
  tenantLayer: {
    enabled: false,
    tenantId: null
  }
}
```

**边界**

- `layers` 与 `chain` 都是列表，永不为 null。`layerInfoSupported=false`（getter 返回 null）时 `layers=[]`，`meta.warnings` 增加 `delta-layer-info-unsupported`；`chain` 仍通过 `super:` 命名空间得到。
- `layers[].layerIndex` 与 `chain[].chainIndex` 含义不同：前者是**配置层顺序**中的下标，后者是**实际覆盖链**中的下标；两者不可互相比较。
- `layers` 的顺序就是 `getDeltaLayerIds()` 的顺序；`layerIndex=0` 为最高优先级，与查找顺序一致。
- `chain` 从 `getResource(path,true)` 的实际路径开始，反复取 `super:`，直到资源不存在或回到同一路径；最多 64 跳。若期间 VFS refresh 使层 id 失效并触发平台错误，链以 `chainTruncated=true` 结束并告警，不向调用方返回底层异常文本。
- `includeContent=true` 要求 `nop.actuator.endpoint.delta-overrides.content-enabled=true`，否则 `nop.err.actuator.feature-disabled`。
- `content` 的类型是 `NopActuatorContent`；内容预算在所有层之间共享，预算耗尽后剩余层的 `content.omittedReason="budget-exhausted"`、`text=null`，不允许每层各拿一份上限。
- 每层内容经过脱敏；只有 `exists=true` 的层才读取，不存在时 `content=null`（由 `exists=false` 表达，不构造空内容）。
- `tenantLayer` 只报告是否启用与当前租户 id，不读取租户资源内容。
- `base.exists` 通过 `getRawResource(path)` 判定；`effective` 通过 `getResource(path,true).getPath()` 分类。
- 路径不存在时：`exists=false`、`effective=null`、`chain=[]`、`base.exists=false`；`layers` 仍按配置逐层列出并标 `exists=false`。这是正常结果，不是错误。

**复用**：`IVirtualFileSystem.getDeltaLayerIds`（本设计新增的加性 getter）、`getResource/getRawResource`、`super:` 命名空间、`ResourceHelper.buildDeltaPath/getDeltaLayerId/isTenantPath`、`ResourceTenantManager`、`ContextProvider.currentTenantId`。

### 9.2 `modelLineage`

**目的**：以图的形式返回某个已装载模型的依赖血缘（谁被谁依赖），用于回答“这个合并结果来自哪些文件”。

**参数**：`path`（必填）、`maxDepth`（默认 10，上限 `nop.actuator.max-lineage-depth`）、`maxNodes`（默认 200，上限 `nop.actuator.max-lineage-nodes`）。

**输出**

```json5
NopActuatorModelLineageResult {
  meta,
  path: "/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
  tracked: true,
  dependencyVersion: 42,
  nodes: [{
    path: "/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
    layer: { kind: "delta", id: "app" },
    depth: 0,
    version: 42,
    lastModified: 1760000000000,
    childCount: 3
  }],
  edges: [{
    fromPath: "/nop/auth/model/NopAuthUser/NopAuthUser.xmeta",
    toPath: "/nop/auth/orm/_app.orm.xml"
  }],
  maxDepth: 10,
  maxNodes: 200,
  cycleDetected: false
}
```

**边界**

- `tracked=false`（`getModelDepends` 返回 null）时 `nodes=[]`、`edges=[]`，不报错；这表示该模型尚未在本进程装载过。
- 节点按 BFS 深度、再按 path 升序；边按 `(fromPath, toPath)` 升序。
- 用 `path` 去重；再次遇到已访问路径时记一条边，并在成环时置 `cycleDetected=true`，不无限展开。
- 达到深度或节点上限时 `meta.truncated=true`，不返回部分节点以外的内容。
- 节点的 `layer` 由 `ActuatorPathHelper.classify` 判定；依赖路径可能是 `super:`、租户或差量路径，分类规则统一。
- 只返回路径与版本元数据，不返回文件内容。

**复用**：`ResourceComponentManager.getModelDepends(path)`、`ResourceDependencySet.getDependsMap/getVersion/getLastModified`、`ActuatorPathHelper` 的层分类。

### 9.3 `gaps`

**目的**：自报当前实现或平台能力下的已知盲区，让 AI 分析系统知道“没有返回”不等于“不存在”。

**参数**：无。

**输出**

```json5
NopActuatorGapReportResult {
  meta,
  total: 10,
  gaps: [{
    id: "model-cache-not-enumerable",
    area: "models",
    severity: "info",
    detected: true,
    summary: "There is no public API that enumerates all loaded model cache entries.",
    workaround: "Use vfs to find model resources and model(path) to load a specific one."
  }]
}
```

**缺口清单（设计基线）**

| id | detected 判定 | 说明 |
|---|---|---|
| `model-cache-not-enumerable` | 恒 true | 没有公开 API 枚举已装载模型；`models(path)` 是资源清单，不是缓存清单 |
| `dump-debug-gated` | dump 根不存在 | `_dump` 只在 `nop.debug=true` 时产生，且不覆盖全部模型 |
| `graphql-native-introspection-gated` | `nop.graphql.schema-introspection.enabled=false` | 标准 `__schema`/`__type` 仍被全局门控；actuator 提供的是进程内 schema 读取 |
| `delta-tenant-and-in-memory-not-listed` | 租户层启用或内存层存在 | `getDeltaLayerIds()` 只报告 `_delta` 层 |
| `classpath-vfs-index-empty` | `getClassPathResources().isEmpty()` | 非 native-image/VFS 索引记录模式下该集合为空 |
| `route-table-host-owned` | 恒 true | 宿主 servlet/Quarkus 路由表不在 Nop 可移植面内 |
| `bean-instance-state-not-exposed` | 恒 true | `beans` 只读配置定义，不读运行时实例状态 |
| `stats-jvm-local` | 恒 true | 统计是 JVM 本地、重启丢失、不聚合多实例 |
| `config-source-chain-not-exposed` | 恒 true | `config` 只给单个变量的 location，不给完整 source 链 |
| `model-content-best-effort-redaction` | 恒 true | 非结构化或截断内容只能做最佳努力脱敏 |

**边界**：`gaps` 是代码内静态描述 + 廉价动态探测，不扫描文件系统、不装载模型。按 id 升序。新增缺口必须同步本表和测试。

---

## 十、差量层可见性决策

### 10.1 当前事实

- [DeltaResourceStore.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java) 持有 `deltaLayerIds` 并提供 `public List<String> getDeltaLayerIds()`。
- [IDeltaResourceStore.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/IDeltaResourceStore.java) 没有这个方法；[IVirtualFileSystem.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/IVirtualFileSystem.java) 也没有。
- [DefaultVirtualFileSystem.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DefaultVirtualFileSystem.java) 的 `deltaResourceStore` 是 private volatile 字段，只在类内部使用。
- 层 id 的来源是 `VfsConfig.deltaLayerIds`：`nop.core.vfs.delta-layer-ids` 配置、VFS 配置文件、或 `VfsConfigLoader.registerDefault` 的程序化设置；当为空且存在 `/_delta/default` 时，`DeltaResourceStoreBuilder` 自动启用 `default` 层。
- `ResourceHelper.getDeltaLayerId(path)` 只能从**单个路径**解析层 id；`super:` 命名空间只能沿**单个路径**向下走。二者都无法枚举全局层集合与顺序。

### 10.2 决策

在 `nop-core` 增加一个**加性只读 getter**，不改变任何既有方法的语义：

- `IVirtualFileSystem`：`default List<String> getDeltaLayerIds()`
- `IDeltaResourceStore`：`default List<String> getDeltaLayerIds()`
- `DefaultVirtualFileSystem`：委托给 `deltaResourceStore`
- `DeltaResourceStore`：把已有的字段规范化为不可变快照（`null` → 空列表）

选择它的理由：

1. **唯一权威来源**：层列表已经在 `DeltaResourceStore` 中，getter 只是把它暴露到公开接口，不引入新的状态或解析逻辑。
2. **反映运行时真实状态**：包括 `default` 层自动探测、VFS refresh 后的新配置、程序化 `registerDefault`；配置文件推导做不到这些。
3. **顺序正确**：返回的就是查找顺序（index 0 最高），而不是目录名的字典序。
4. **加性兼容**：default 方法对既有实现二进制兼容；不改变 `getResource`、`getSuperResource`、`getRawResource` 的行为。
5. **最小暴露**：只暴露层 id 列表，不暴露 `DeltaResourceStore` 实例、不暴露底层 `IResourceStore`、不暴露写能力。

### 10.3 getter 契约

```
List<String> IVirtualFileSystem.getDeltaLayerIds()

语义：
  返回当前生效的差量层 id 快照，按查找优先级从高到低排列（index 0 最高）。
  不包含：tenant 层、内存覆盖层、基础层。
  null  = 该实现不支持报告层信息。
  []    = 支持报告，但当前没有差量层。

实现要求：
  - 返回不可变列表，调用方不得修改。
  - 快照语义：每次调用返回当前 VFS 代际的视图；VFS refresh 后必须重新调用，
    不得跨 refresh 缓存。
  - 线程安全：实现必须允许并发调用。
  - DeltaResourceStore 在内部列表为 null 时返回空列表，不返回 null。
  - DefaultVirtualFileSystem 直接委托；其它 IVirtualFileSystem 实现若不覆盖，
    默认方法返回 null（明确表示“不支持”，而不是伪装成“没有层”）。
```

### 10.4 `deltaOverrides` 如何使用 getter

- 有 getter（非 null）：逐层构造 `/_delta/{layer}{path}`，用 `getRawResource` 判定存在性并读取元数据；`layerIndex` 即列表下标。
- getter 返回 null：`layers=[]`，`layerInfoSupported=false`，只用 `super:` 链给出实际覆盖路径。
- getter 返回空列表：`layers=[]`，`layerInfoSupported=true`，说明没有配置差量层；`super:` 链仍可用于确认。
- `chain` 永远独立计算：它回答“这个路径实际从哪里来”，`layers` 回答“这个部署配置了哪些层”。两者不能互相替代。

### 10.5 路径推导的可行边界

技术上可以 `VirtualFileSystem.instance().getChildren("/_delta")` 列出物理层目录（`DeltaResourceStore.getChildren` 会合并基础 store 的 `/_delta` 子目录）。但这只是：

- **无序**：返回 TreeMap 的字典序，不是优先级顺序。
- **不完整**：只在配置中声明、尚无任何物理文件的层不可见；内存覆盖层与租户层根本不在 `/_delta` 下。
- **语义越界**：`/_delta` 是内部路径；`getRawResource` 对内部路径是拒绝的，只有 delta 路径例外。依赖 `getChildren` 的内部行为不是稳定契约。
- **不可区分**：无法区分“层存在但没有该文件”和“层根本没启用”。

因此路径推导只用于**逐路径证据**（`resolvedPath`、`chain`），不作为全局层清单的权威来源。

### 10.6 拒绝的替代方案

| 替代方案 | 拒绝理由 |
|---|---|
| 反射读取 `DefaultVirtualFileSystem.deltaResourceStore` | 破坏封装；字段改名即失效；在安全敏感路径上引入不可控依赖 |
| 只读 `nop.core.vfs.delta-layer-ids` 配置 | 漏掉自动 `default` 层、`VfsConfig` 文件、程序化注册和运行时 refresh |
| 解析 `bootstrap.yaml`/`application.yaml` | 同上，且要自己实现配置合并与 profile 优先级，等于重造配置系统 |
| `getChildren("/_delta")` 推导 | 无序、不完整、依赖内部路径语义 |
| 暴露 `DeltaResourceStore` 本身 | 暴露可变 store 和写能力，远超需要 |
| 暴露 `getRawResource` 的内部实现或层目录 | 让调用方依赖存储布局 |
| 依赖 `_dump` 的 LOC 注释 | 需要 `nop.debug=true`，且只覆盖被 dump 的模型 |
| 不提供全局层清单，只做 `super:` 链 | 无法回答“哪些层配置了但没有覆盖此路径”，也无法给运维一个完整的层顺序 |

### 10.7 对 `nop-core` 的影响

- 变更面：`IVirtualFileSystem` 增加 default 方法；`IDeltaResourceStore` 增加 default 方法；`DefaultVirtualFileSystem` 增加一个委托覆写；`DeltaResourceStore` 的既有方法加 `@Override` 并规范化返回值。
- 兼容性：default 方法保证源码与二进制兼容；不改变任何现有多层解析行为。
- 测试归属：getter 契约测试放在 `nop-kernel/nop-core` 的测试树（层顺序、空列表、null 语义、refresh 后可见性、不可变性）；`deltaOverrides` 端点测试放在 `nop-dev-tools` 的 `nop-actuator` 测试树。
- 仓库已有其它 `IVirtualFileSystem` 实现（IDE 插件的 `ProjectVirtualFileSystem`）。每个实现必须显式覆盖该方法或接受“不支持”的 null 语义；默认方法不会伪造层信息。

---

## 十一、复用映射

| 端点 | 复用的平台操作 | 不做什么 |
|---|---|---|
| `capabilities` | `ModuleManager.getEnabledModuleMap`、`IBeanContainer.getBeansOfType`、`IVirtualFileSystem` | 不自己维护“已启用端点”的第二份状态；以容器 bean 为准 |
| `models` | `ResourceComponentManager.getAllModelConfigs`、`VirtualFileSystem.getChildren` | 不自己解析模型文件类型 |
| `model` | `ResourceComponentManager.loadComponentModel`、`IJsonSerializable`、`VirtualFileSystem.getResource` | 不自己实现 XDSL 合并或解析 |
| `beans` | `IBeanContainerImplementor.toConfigNode` | 不反射容器内部字段，不自己合并 beans 文件 |
| `config` | `IConfigProvider.getConfigReferences/getStaticConfigValues`、`StringHelper.maskSecretVar` | 不自己读 yaml/properties/env，不改变配置合并顺序 |
| `graphqlSchema` | `IGraphQLEngine.getSchemaLoader().getGraphQLDocument().toSource()` | 不注册 `__schema` 解析器，不修改全局内省开关 |
| `graphqlOperations` | `IGraphQLSchemaLoader.getOperationDefinitions/getBizObjNames/getBizOperationDefinitions`、`ActionAuthMeta` | 不自己解析 GraphQL 文本 |
| `vfs` | `IVirtualFileSystem.getResource/getChildren`、`ActuatorPathHelper.classify` | 不直接访问 `DeltaResourceStore` |
| `modules` | `ModuleManager.getEnabledModuleMap` | 不扫描 `_module` 文件 |
| `routes` | `AuthFilterConfig`、`IBeanContainer.getBeansOfType(IHttpServerFilter.class)`、`IGraphQLSchemaLoader` | 不实现路由匹配器 |
| `stats` | `GlobalStatManager.getAllJdbcSqlStat/getAllRpcServerStats/getAllRpcClientStats` | 不自己采集统计，不读 JMX |
| `dumpManifest` | `dump:` 命名空间、`IFile.getChildren` | 不写 `_dump`，不扫描项目根目录 |
| `dump` | `dump:` 命名空间、`IResource.readText/getInputStream` | 不修改 dump 文件 |
| `classpath` | `IVirtualFileSystem.getClassPathResources`、`java.class.path` | 不扫 jar 内容，不加载类 |
| `deltaOverrides` | `IVirtualFileSystem.getDeltaLayerIds`（新增 getter）、`getRawResource`、`super:` 命名空间、`ActuatorPathHelper.classify` | 不反射 VFS 内部字段 |
| `modelLineage` | `ResourceComponentManager.getModelDepends`、`ResourceDependencySet` | 不自己追踪文件依赖 |
| `gaps` | 静态缺口表 + 既有配置引用 | 不猜测未知能力 |

DevDoc/DevTool/DevStat 是 BizModel 门面，不是可复用服务。actuator 复用它们调用的同一底层 API，而不调用它们的 bean；因此 actuator 的存在不依赖 `nop.debug`，也不会复制它们的门控。

---

## 十二、测试契约

### 12.1 必须存在的测试

| 测试 | 验证内容 |
|---|---|
| `TestActuatorGating` | 默认配置下 `NopActuator` 不存在；只开 L2 时不存在；L2+L3 时对应操作存在；关闭某端点只移除该操作 |
| `TestActuatorEndpointRegistry` | 注册表 id 唯一；每个 id 恰好对应一个 bean 定义；bean 类实现 `IActuatorEndpoint`；配置键等于 `nop.actuator.endpoint.` + kebab(id) + `.enabled`；层级归属与端点清单一致 |
| `TestActuatorAccessGuard` | 无用户上下文拒绝；无 checker 拒绝（即使有 admin 角色）；非 admin 拒绝；admin 且 checker 存在通过；`nop-admin` 通过；`nop.auth.enable-action-auth=false` 时守卫仍生效 |
| `TestActuatorRedactor` | `password`/`secret`/`token`/`access-key`/`enc-key`/`client_secret`/`apiKey` 掩码；真实名 `nop.integration.feishu.encryptKey`、`nop.config.encrypt-key`、`encoding-aes-key` 掩码；反例 `keyboard`/`monkey`/`tokenizer` 不掩码；PEM/JWT/URL userinfo/连接串内嵌凭据值形态；嵌套 JSON/XML；`constructor-arg` 字面量默认掩码；秘密 property 下的 list/map 后代掩码；不泄露长度；`maskSecretVar` 基线行为保留 |
| `TestActuatorBoundsAndPaging` | `limit` 夹取；字节预算；文本按行截断；非法/跨端点游标拒绝；列表排序稳定 |
| `TestActuatorPathValidation` | `..`、反斜杠、命名空间路径、`/_` 内部路径被拒绝；dump 路径前缀逃逸被拒绝 |
| `TestActuatorEndpointsP0` | `capabilities`/`models`/`model`/`beans`/`config`/`graphqlSchema`/`graphqlOperations`/`vfs` 的字段存在性、空数据、正常数据、错误数据 |
| `TestActuatorEndpointsP1` | `modules`/`routes`/`stats`/`dumpManifest`/`dump`/`classpath` 同上 |
| `TestActuatorEndpointsP2` | `deltaOverrides`（含 getter 缺失时的降级）、`modelLineage`（含环与截断）、`gaps`（id 唯一、字段非空） |
| `TestActuatorNoDebugDependency` | `nop.debug=false` 时全部启用端点仍可调用；输出中 `debugMode=false` 只作信息 |
| `TestActuatorReadOnlySurface` | `NopActuator` 没有 mutation 操作；调用全部端点后 VFS 与统计不被修改 |
| `TestActuatorNoPublicPath` | 从 classpath 的 [auth-service.beans.xml](nop-auth/nop-auth-service/src/main/resources/_vfs/nop/auth/beans/auth-service.beans.xml)（VFS 路径 nop/auth/beans/auth-service.beans.xml，test scope 资源，不启动容器）读取实际 `publicPaths`/`authPaths`/`servicePaths`；断言 actuator 路径不被任何 public 条目匹配、`/r/*` 与 `/graphql*` 同时在 auth/service 列表、并用以该列表构造的 `AuthFilterConfig` 验证 `isPublicPath("/r/NopActuator__models")==false` 与 `isPublicPath("/graphql")==false` |
| `TestDeltaLayerIds`（nop-core） | 顺序、空列表、null 语义、不可变性、refresh 后可见性 |

### 12.2 测试基类与配置

- IoC/GraphQL 集成测试用 `JunitBaseTestCase` + `@NopTestConfig`；需要内存库时按测试指南加 `localDb=true`，actuator 本身不需要数据库。
- 启动期开关必须用 `@NopTestProperty(name="nop.actuator.enabled", value="true")` 等注解设置；bean 条件在容器启动时求值，不能用运行期 `setTestConfig` 代替。
- 授权矩阵用 `@NopTestConfig(enableActionAuth = OptionalBoolean.FALSE/TRUE, testBeansFile = "...")`：分别在全局 action 鉴权关闭与开启、checker bean 存在与缺失的组合下断言守卫结果。checker 与用户上下文由测试 beans 提供，不启动真实登录。
- 端点必须经 `IGraphQLEngine.newRpcContext` + `executeRpc` 调用，不能直接调用 BizModel 方法（见 `docs-for-ai/02-core-guides/testing.md`）。
- 管理员身份用 `ContextProvider.getOrCreateContext().setUserId(...)` 与测试用 `IUserContext`/`IActionAuthChecker` bean 构造；不依赖真实登录。
- 快照测试可选：对 `capabilities`、`gaps` 这类稳定结构用 `JunitAutoTestCase` 输出快照；对包含路径/时间的响应用显式断言和字段归一化，避免快照脆弱。
- 不启动真实租户库或 `nop-auth-service` 容器：授权契约用 fake checker 和 fake user context 验证。路径分类测试只需要 `nop-auth-service` 的 beans XML 资源，允许 test scope 依赖该资源，但不得初始化其容器或数据源。

### 12.3 命令

Java 21 基线，仓库根目录执行：

```bash
# nop-core getter 契约
./mvnw -pl nop-kernel/nop-core -am test -Dtest=TestDeltaLayerIds -Dsurefire.failIfNoSpecifiedTests=false

# actuator 模块（含依赖模块）
./mvnw -pl nop-dev-tools/nop-actuator -am test

# 模块完整校验（编译 + 测试 + 静态检查）
./mvnw -pl nop-dev-tools/nop-actuator -am verify
```

交互式开发按 `docs-for-ai/02-core-guides/incremental-build.md` 使用 nop-ib 快路径；上述 Maven 命令是 CI 与独立验证的形态。不得在未运行的情况下报告通过。

### 12.4 验收判据

- 所有端点开关默认关闭的测试通过。
- 差量层 getter 契约测试通过，且 `deltaOverrides` 在 getter 返回 null 时仍能给出 `chain`。
- 无 checker、无用户上下文、非管理员三种拒绝路径各有独立测试。
- 脱敏测试覆盖名称、值形态、嵌套结构三类输入，并断言原始密钥字符串不出现在序列化结果中。
- 每个端点至少一个正向、一个空数据、一个越界/非法参数测试。
- `NopActuator` 无 mutation 操作。
- 不在 `publicPaths` 中。
- 文档链接检查通过：`node ai-dev/tools/check-doc-links.mjs --strict`。

---

## 十三、拒绝了什么

### 13.1 拒绝：新建 HTTP 端点栈

- 需要自己处理路由、序列化、错误映射、认证、CORS、内容协商，并且要为 Spring/Quarkus 双宿主各写一套适配。
- 无法自动获得 `@selection` 字段投影、GraphQL 类型系统，以及 MCP 适配所需的 `IBizObject` 操作契约。
- 与平台的 `/r/*` 鉴权分类脱节，容易出现公开路径遗漏。

### 13.2 拒绝：扩展现有 `DevDoc`

- `DevDoc` 只在 `nop.debug=true` 时装配，与“不依赖 nop.debug”冲突。
- 它位于 `nop-biz`，扩展它会把 actuator 的能力强加给所有应用。
- 无法做端点级开关：一个 bean 暴露全部方法。
- 它的输出面向人类调试（XML/文本），不是稳定的 JSON 契约。

### 13.3 拒绝：默认开启或随 `nop.debug` 开启

- 内省面暴露配置、bean、模型内容，默认开启违背最小暴露。
- 绑定 `nop.debug` 会把“调试模式”与“内省授权”混为一谈；调试模式常用于开发，不应自动获得管理员级数据面。
- 端点级开关允许部署在不打开全局调试的情况下，只开放低敏端点。

### 13.4 拒绝：JMX / 独立管理端口 / 独立 WS 协议

- JMX 不是 Nop 的 Web 模型，无法复用 GraphQL/MCP/`@selection`。
- 独立管理端口需要新的服务器、过滤器链和认证，等于第二个应用。
- WS 协议属于 `nop-devtools-gateway` 的协议面，actuator 是请求-响应式只读查询，不需要长连接。

### 13.5 拒绝：仅提供 GraphQL 原生内省

- `__schema` 由 `nop.graphql.schema-introspection.enabled` 全局门控，默认关闭。
- 只能回答 schema，不能回答 bean、配置、VFS、差量层、统计。
- 不能提供端点级开关和脱敏。

### 13.6 拒绝：在 actuator 中做写操作

- 清缓存、刷新 VFS、改配置是 `DevTool`/配置系统的职责；actuator 只读。
- 只读姿态让 AI 分析系统可以安全地反复调用，不需要事务和回滚设计。
- 若未来需要维护操作，必须委托既有 `DevTool` 操作，不在 actuator 中重写。

### 13.7 拒绝：把 `nop-actuator` 做成 app

- 没有业务实体和页面，app 形态只会复制宿主的认证与数据源。
- 库形态可以被任意宿主（Spring/Quarkus/standalone、测试）依赖，app 形态不能。

### 13.8 拒绝：默认给全部端点加子开关

- 子开关只保留在“内容视图”这种高风险面上（`model.content-enabled`、`beans.xml-enabled`、`deltaOverrides.content-enabled`）；其余端点由端点级开关控制，避免配置爆炸。
- 任何子开关都不允许解除脱敏。

---

## 十四、非目标

- 不替代 Micrometer 指标、健康检查、日志、Tracing 或告警系统。
- 不提供任何写操作；不代理 `DevTool` 的破坏性操作。
- 不新增解析器、存储、认证、HTTP 服务器、WS 协议或 MCP server。
- 不提供“始终开启”模式；没有 `nop.debug` 自动开启。
- 不做跨租户内省；不读取业务数据。
- 不做模型编辑、校验、修复或 Delta 写回。
- 不改变 `nop.graphql.schema-introspection.enabled` 的全局语义。
- 不解除任何脱敏；不提供明文密钥视图。
- 不把 `_dump` 变成常规质量修复目标，也不要求 `nop.debug=true`。

---

## 十五、与已有设计的关系

- 调试与诊断的既有使用面见 `docs-for-ai/02-core-guides/debugging-and-diagnostics.md`；actuator 是它的结构化、可门控补充，不替代 `_dump` 与 DevDoc。
- IoC 与配置的装配规则见 `docs-for-ai/02-core-guides/ioc-and-config.md`；actuator 的 bean 条件、`_module` 标记、`app-*.beans.xml` 自动装载都遵循该页。
- 模块分组见 `docs-for-ai/01-repo-map/module-groups.md`；actuator 归入 `nop-dev-tools` 的运行时工具面。
- 测试规范见 `docs-for-ai/02-core-guides/testing.md`；actuator 的 BizModel 测试必须经 `IGraphQLEngine`。
- DevTools 权限位的 fail-closed 先例见 [DevToolsPermissions.java](nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/auth/DevToolsPermissions.java)；actuator 采用同样的“checker 缺失即拒绝”原则，但授权对象是管理员角色而不是权限位。
- 差量定制与 VFS 解析规则见 [DeltaResourceStore.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/store/DeltaResourceStore.java) 与 [ResourceHelper.java](nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java)。

---

## 十六、长期演化与消费契约

### 16.1 增量演进，不做版本化 API

- 端点 id、字段名、错误码一经发布不得改义；新增能力只做加性字段或新端点。
- 消费者必须忽略未知字段，不得按固定字段顺序或完整对象相等做判定。
- 不引入全局 API 版本号。模型层面的不兼容由 `x:schema` 表达，资源层面的覆盖由 Delta 路径表达；actuator 只做投影，不做版本协商。
- `capabilities` 是唯一的自描述入口：端点是否存在、上限、可用特性都从它读取，消费者不得硬编码端点清单。

### 16.2 可用性是可选的

- 端点可能因 L1/L2/L3 门控、角色或部署形态而不存在。消费者必须按「端点缺失」降级，不得把缺失当成空数据。
- 权限拒绝与端点不存在必须是可区分的错误码。
- 输出有界：消费者必须处理分页、游标与截断警告，不得假设一次调用拿到全量。

### 16.3 `_dump` 的定位

- `dumpManifest` 与 `dump` 端点读取 `dump:` 命名空间；`_dump` 是 `nop.debug=true` 时的磁盘快照，不是 actuator 的必需依赖。
- 没有 `_dump` 时，`models`/`model`/`vfs`/`config`/`beans`/`graphqlSchema` 仍然工作；有 `_dump` 时，dump 端点提供带清单、限长、脱敏的文本访问。
- actuator 不要求 `nop.debug=true`，也不把 `_dump` 变成常规质量修复目标。

### 16.4 消费方分工

- **nop-code**：代码图与符号身份的提供方；CLI 与服务共享同一导出契约。
- **KMS**：只读消费者；负责采集后的密钥扫描规则集、脱敏判定、证据回链与跨工件知识图。
- **actuator**：只读运行时投影；负责源侧结构化脱敏、限长与端点级最小暴露。
- 任何消费方都不得把 actuator 的输出当作授权证明或完整清单；它是运行时视图，不是审计账本。

### 16.5 原始材料 → 确定性预处理 → AI 分析

- 先把端点响应按原样落盘并记录来源、上限、截断与哈希。
- 再由确定性工具做归一化、去重、交叉引用与结构校验；AI 只消费预处理结果，不直接猜原始字节。
- 预处理结果必须可重放：同一输入与同一工具版本得到字节级一致输出（时间戳字段除外）。
- 无法确定的部分显式标记 `unknown`/`unprovable`，不得用默认值填充。
