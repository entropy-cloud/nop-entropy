# API 调试工作台 — 后端 API 契约

> Status: active（规范性设计；契约层，实现以源码为准）
> 父文档：`ai-dev/design/api-workbench/README.md`

## 端点契约（本模块新增，均挂 `nop.api-workbench.enabled` 门控）

所有端点除 login 流转外要求 `@Auth(roles = "admin")`（D-07）。**豁免：`ApiWorkbench__capabilities` 为公开探针**（仅暴露布尔能力与配置化 trust limit，不暴露信任集内容）。**HTTP 层实测（T2b）**：nop-auth path filter 对 `/r/*` 全量要求登录，探针豁免仅在 @Auth 层生效——未登录调用得 401；前端顺序为 login → capabilities 探测。remoteLogin 远端非 200 时以模块错误码显式失败（不带出远端 body——调试错误原貌由代理端点覆盖）。

| 端点 | 方法 | 请求 | 响应 | 说明 |
|------|------|------|------|------|
| `/r/ApiWorkbench__capabilities` | GET | — | `{ graphqlEnabled, restEnabled, introspectionEnabled, proxyEnabled, trustedHostLimit }` | 连接能力探测；远端实例经代理调用同端点 |
| `/r/ApiWorkbench__schema` | GET | — | `{ sdl: string }` | 本机：`IGraphQLEngine.getSchemaLoader()` 导出合并 SDL（对齐 `DevDoc.graphql()` 先例，F8）；远程走代理调远端 `DevDoc_graphql` |
| `/r/ApiWorkbench__bizTree` | GET | — | `[{ bizObj, methods: [{ name, operationId, opType, args: [{name,type,description}], returnType, description }] }]` | REST Workbench 服务树。**本机**实现 = schema loader 的 operation definitions 按 `BizObj__method` 前缀分组（`IGraphQLSchemaLoader.getOperationDefinitions(opType)`）；**远程**不做独立端点——前端用其 SDL 解析器（Docs 浏览器共用）从 `/r/ApiWorkbench__schema` 经代理取到的远端 SDL 构建树（实现裁定：与前端 Docs/补全共用一份 SDL 解析，避免后端重复实现 SDL parser）。DevDoc `methods` loader 是全局变量方法，不适用 Biz 服务内省——OQ-1 判否记录 |
| `/r/ApiWorkbench__proxy` | POST | `{ target: url, method, headers, body }`（实现裁定：`path` 并入 `target`、`responseType` 固定文本；body 为 UTF-8 字节数组） | 原样回传远端 `{ status, headers(全量减 hop-by-hop；经 JSON body 回传不落浏览器 cookie jar，泄漏面=admin 自身调试), body }` | 通用转发。Header 策略/SSRF 三层防护见 D-05/D-07；http 目标 DNS pin 到已校验地址，https 目标连接前二次解析校验（残留窗口登记） |
| `/r/ApiWorkbench__trustHost` / `/r/ApiWorkbench__trustedHosts` | POST/GET | host | 运行时允许集（单数动词端点；实现裁定以此为准） | 内存态，重启失效；受 `trusted-host-limit` / `trust-extension` 开关约束 |
| `/r/ApiWorkbench__remoteLogin` | POST | `{ target, username, password, verifyCode? }` | `{ accessToken }` | 经代理调远端 `/r/LoginApi__login`（`@Auth(publicAccess=true)`，`LoginApiBizModel.java:73,119-121`）；MFA 流 v1 不支持，UI 明示（OQ-3 裁定） |

## 配置键（模块自有，缺省即安全）

| 键 | 缺省 | 说明 |
|----|------|------|
| `nop.api-workbench.enabled` | dev/test profile → true，否则 false | 总开关；显式配置覆盖；缺省由模块 ICoreInitializer 按 profile 计算（D-02，round-2 M1 裁定） |
| `nop.api-workbench.proxy.allowed-hosts` | 仅本机 | 静态允许集（D-07 ②） |
| `nop.api-workbench.proxy.trusted-host-limit` | 20 | 运行时信任集上限 |
| `nop.api-workbench.proxy.trust-extension` | true | 运行时「信任并添加」机制开关（false 时仅静态允许集生效） |
| `nop.api-workbench.proxy.timeout-ms` | 30000 | 代理超时 |
| `nop.api-workbench.proxy.max-response-bytes` | 10MB | 响应体上限（R-4） |
| `nop.api-workbench.proxy.extra-allowed-headers` | 空 | header allowlist 追加项（watch-only：如现非 X- 前缀需求，全量可配） |

## 错误语义

- 代理目标被拒：`nop.err.api-workbench.proxy-target-denied`（区分白名单未含 / 内网 deny / limit 满）。
- 远端非 2xx：代理回传原 status + body（调试工具必须透传错误原貌），仅代理自身故障才用模块错误码。
- 鉴权不足（非 admin）：Nop 标准 auth 错误，不做二次包装。

## 不变量（实现与审计共用）

1. 代理出口请求的 header 集合 ⊆ allowlist ∪ {Host, Content-Length（重算）}。
2. 代理出口目标解析后 IP 必须通过内网 deny 校验（含 redirect 后重校验）。
3. 服务端任何路径不持久化连接凭据（仅请求内存态）。
4. 全部新增端点默认不可达（开关关闭时 beans 不装配，URL 404）。
5. REST 内省数据面只读：`bizTree`/`schema` 不触发远端写操作。
