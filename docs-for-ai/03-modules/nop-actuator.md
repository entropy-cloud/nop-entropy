# nop-actuator 运行时内省

> **受众**：需要读取运行时模型、bean、配置、GraphQL schema 与 VFS 的后端开发与运维 AI/开发者。
> **阅读时机**：启用或调用 actuator 端点、排查门控 / 授权 / 脱敏边界时。日常调试与 `_dump` 使用面先看 `../02-core-guides/debugging-and-diagnostics.md`。

## 模块定位与边界

nop-actuator 是 `nop-dev-tools` 下的库模块（jar），模块 id `nop/actuator`，包名 `io.nop.actuator`。它唯一的业务表面是 `@BizModel("NopActuator")`：每个端点是一个同名 BizModel bean，由 `GraphQLBizModel.merge` 合并进同一个 `NopActuator` BizObject。REST `/r/NopActuator__*`、GraphQL `/graphql` 与 `@selection` 字段投影由既有基础设施提供。

模块只读：全部端点为 `@BizQuery`，不写 VFS、不清缓存、不改配置、不写数据库；不新增公开路径，也不替代 `_dump` 或 DevDoc/DevTool。

## 启用与门控

三层门控，缺一不可：

| 层 | 条件 | 判定时机 |
|---|---|---|
| L1 | `nop-actuator` jar 在 classpath 上 | 启动（classpath 事实，不是开关） |
| L2 | `nop.actuator.enabled=true` | IoC 装配 |
| L3 | `nop.actuator.endpoint.<id>.enabled=true` | IoC 装配 |

L2、L3 默认关闭（未配置即关闭）。端点开关是**装配期**条件：未开放的端点不会进入 GraphQL schema；修改开关必须重启或重建容器。上限、分页、限流等配置引用是动态的，运行期修改即时生效。完整键表与默认值以 AI 开发记录区的 nop-actuator 设计 §4.5 为准（docs-for-ai 边界规则不直链）。

## 授权与安全

每个端点声明 `@Auth(roles = "admin,nop-admin")`，并在共享执行管线（`AbstractNopActuatorEndpoint.execute`）中调用 fail-closed 守卫 `ActuatorAccessGuard.requireAdmin`：无用户上下文、无 `IActionAuthChecker`、角色不满足，任一条件即拒绝。守卫独立于 `nop.auth.enable-action-auth`，全局 action 鉴权关闭时 actuator 仍然自我保护。

输出面同样有约束：结构化脱敏（名称规则 + 值形态规则）、共享字节预算、分页与游标校验、按用户与端点的限流；不提供明文密钥视图，也没有解除掩码的开关。

## 端点

调用方先调 `capabilities` 发现当前部署开放了哪些端点、上限多少、授权与差量层能力是否可用。已交付端点的 id 使用注册表 lowerCamelCase 名：

| 端点 id | 用途 | 只读 / 管理限定 |
|---|---|---|
| `capabilities` | 自描述：已开放端点、配置上限、授权与差量层能力 | 只读，管理员 |
| `models` | 模型类型注册表；给定路径时列出该 VFS 子树的模型资源（不装载） | 只读，管理员 |
| `model` | 读取单个模型的合并结果与来源元数据 | 只读，管理员 |
| `beans` | IoC 已启用 bean 清单；可选合并后的 bean XML 视图 | 只读，管理员 |
| `config` | 配置变量的键、来源、类型与脱敏后的值 / 默认值 | 只读，管理员 |
| `graphqlSchema` | 当前合并后的 GraphQL SDL | 只读，管理员 |
| `graphqlOperations` | GraphQL 操作及参数、返回类型、授权元数据 | 只读，管理员 |
| `vfs` | 只读浏览虚拟文件系统：路径、层归属与元数据（不读内容） | 只读，管理员 |

端点的参数、返回字段与边界语义以 nop-actuator 设计为准；本页只保留使用面。

### model 内容白名单与 resolvedPath 占位（脱敏契约）

- `model` 端点的内容返回是**白名单**而非黑名单（`/_` 黑名单只挡内部路径，不构成放行依据）：仅**已注册模型类型**的路径与纯文本文档（`.txt`/`.md`/`.log`/`.adoc`）返回内容；配置/密钥形态一律拒绝（`omittedReason=path-not-allowed`）——文件名以 `application.`/`bootstrap.`/`nop-config.` 开头，或后缀为 `.yaml`/`.yml`/`.properties`/`*.beans.xml`/`.env`/`.pem`/`.key`/`.p12`/`.pfx`/`.jks`/`.keystore`/`.crt`/`.cer`。
- `redactText`（best-effort 模式）除 value-shape 规则外还覆盖：独立缩进值行（YAML 块 `password:` 下一行的值）、冒号形态键（`accessKey: AKIA...`）、`.env` 赋值（`DB_PASSWORD=...`）与任意 `-----BEGIN ...-----` PEM 块体（over-masking 取向）。
- `vfs`/`models`/`beans` 返回的物理位置（`file:`/`jar:` 形态）默认替换为 `<classpath>`/`<jar>` 占位（`location` 保留 `:行号` 后缀）；设 `nop.actuator.expose-resolved-path=true`（默认关）才返回物理路径，仅用于调试。

## 调用方式

GraphQL 字段为 `NopActuator__<id>`，REST 为 `POST /r/NopActuator__<id>`（例如 `NopActuator__capabilities` / `POST /r/NopActuator__capabilities`）。错误以 `nop.err.actuator.*` 表达，例如 `nop.err.actuator.no-auth`（无用户上下文）、`nop.err.actuator.permission-denied`（非管理员）、`nop.err.actuator.feature-disabled`（子能力未开放）；完整错误表见设计 §4.8。

## 与其它内省面的关系

- **`_dump`**：磁盘快照，由 `nop.debug` 等开关产生；actuator 的 `dumpManifest` / `dump` 端点只列举 / 读取该树，不写、不触发。
- **DevDoc / DevTool**：只在 `nop.debug=true` 时装配的 BizModel 门面；actuator 复用它们背后的平台 API，不注入它们的 bean。
- **GraphQL 标准内省**：`__schema` / `__type` 由 `nop.graphql.schema-introspection.enabled` 门控（默认关闭）；actuator 的 `graphqlSchema` 从进程内 schema loader 读取，不改变该全局开关。
- **`nop.debug`**：在 actuator 中只作为信息字段出现（如 `capabilities`、`dumpManifest` 的 `debugMode`），不参与任何端点的门控。

## 参考

- [debugging-and-diagnostics.md](../02-core-guides/debugging-and-diagnostics.md)（调试与 `_dump` 使用面）
- [ioc-and-config.md](../02-core-guides/ioc-and-config.md)（bean 条件与配置装配）
- [source-anchors.md](../04-reference/source-anchors.md)（实现锚点）
- AI 开发记录区的 nop-actuator 设计（完整契约；docs-for-ai 边界规则不直链）
