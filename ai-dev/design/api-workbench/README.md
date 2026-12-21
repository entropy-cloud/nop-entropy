# API 调试工作台设计（API Workbench）

> Status: active（规范性设计索引；当前为骨架，核心决策已定，细节按 WI 渐进补齐）
> Owner roadmap: `ai-dev/backlog/api-workbench-roadmap.md`
> 证据底账：`ai-dev/analysis/2026-12/2026-12-21-api-workbench-backend-capability-survey.md`（F1..F14）· `ai-dev/analysis/2026-12/2026-12-21-api-workbench-frontend-delivery-survey.md`（E1..E18）

## Vision

一个可选模块（引入 jar 即用，不引零影响），提供两个在线调试工作台：

1. **GraphQL Workbench**：schema 浏览树、查询编辑器（补全/格式化）、variables/headers 分栏、执行与结果树、错误定位、本地历史。
2. **REST Workbench**：基于 Nop BizModel 内省自动生成的服务/方法树、参数表单、请求构建、响应查看器。
3. **连接管理**：多连接（任意 Nop 应用 URL）保存与切换、鉴权 token 配置、连通性探测；所有对远端的调用经本模块服务端代理转发。
4. UI 达到业内最高标准：验收基准为 P0×10 / P1×10 / P2×5 清单（证据：`ai-dev/analysis/2026-12/2026-12-21-api-workbench-external-benchmark.md`；P0 含 schema 补全、文档浏览器、叶子节点自动补全、三区编辑器、多连接管理、环境变量插值、Try-it-out 闭环、Authorize 对话框、状态持久化、历史回放）。

## 核心决策（Decision）

| # | 决策 | 理由 | 拒绝的替代方案 |
|---|------|------|----------------|
| D-01 | 模块 `nop-api-workbench` 落 `nop-dev-tools` 组，parent=`nop-entropy` | 与 nop-actuator/nop-devtools-gateway 同组（F14） | 挂 nop-frontend-support（该组是产物镜像组，非功能模块组） |
| D-02 | 可选装配：模块 `_vfs` 下 beans 目录（`app-api-workbench.beans.xml`）+ `_module` 标记 + 总开关 `nop.api-workbench.enabled`。**缺省值跟随运行模式：`nop.profile` ∈ {dev,test} 时缺省启用，其余（含生产）缺省关闭**；显式配置始终覆盖缺省。实现路径：beans 仅保留 `<if-property name="nop.api-workbench.enabled" value="true"/>` 单值门控；缺省值由模块内早加载的 config 初始化器（ICoreInitializer）在 Java 侧按 profile 集合计算后写入配置缺省（`if-property` 为单值精确比较，无集合语义，无法在 beans 层表达 profile 集合判定） | 兼顾对标基线「dev 默认启用 + 生产可见性开关」（P0-20）与「引 jar 即用」的开发体验；actuator 门控先例（F13）；生产面默认关闭保留安全基线；initializer 计算缺省避免 bean 变体重复与多 profile 边界问题 | 恒为 false（开箱即不可用，违背 Vision）；恒为 true（生产暴露内省与代理）；beans 拆 profile 变体（重复且无法覆盖 nop.profile.parent 场景） |
| D-03 | 前端为手写 vanilla JS ES modules + CSS，静态资源放模块 `META-INF/resources/api-workbench/`，零代码伺服；入口 `GET /api-workbench/` | META-INF/resources 零代码伺服先例（E4/E6）；CI 无 node 构建（E14）；与 `nop-flux-debugger.mjs` 入库形态同构但避免外部三仓链 | 走 flux→next→web-site 三仓链（重、跨仓、外部依赖）；引 amis（体积与控制力不匹配调试工作台） |
| D-04 | GraphQL 调试对**本机**直接打既有 `POST /graphql`（F1，同源 XHR 自动携带 auth cookie——默认 `nop-token`，Secure 部署下为 `__Host-nop-token`）；对**远程**实例一律经本模块代理 | 本机调用零新增面；远端直连被 CORS 拦截（F11：远端默认无 CORS 头） | 全部走代理（本机路径多一跳，无收益）；远端要求开 DevToolsCorsFilter（要求改远端配置，体验差） |
| D-05 | 代理端点：`POST /api-workbench/proxy`（connectionId 或 target URL + method/path/headers/body），服务端转发并原样回传。**Header 策略 = allowlist**：仅放行 `Content-Type`/`Accept`/`x-access-token`/`Authorization`/自定义业务头（`X-` 前缀白名单可配）；强制重写 `Host`；禁透传 `Cookie` 与 hop-by-hop 头（Connection/Transfer-Encoding/Keep-Alive 等）及 `Content-Length`（由 client 重算）。**凭据注入链**：浏览器 localStorage token → 代理请求 `x-access-token` 头 → 服务端按 allowlist 原样转发远端；服务端不存储凭据 | 远端 auth filter 接受 Authorization/x-access-token header（F5）；盲目透传会带 hop-by-hop/Cookie/Host 冲突；allowlist 是最小面 | 复用 `/px/{service}/{method}`（只覆盖 GraphQL proxy 语义，不适合通用调试转发）；盲透传全部 headers |
| D-06 | 内省：schema SDL——本机走 `IGraphQLEngine.getSchemaLoader()` 导出（F8 先例），远程经代理调 `DevDoc_graphql`（admin）；REST 服务树/参数元数据——本机走 `IBizObjectManager.getBizObjNames()`+`getBizOperationDefinitions()`（BizObjectManager.java:314,354），远程解析远端 SDL root fields（**DevDoc `methods` loader 是全局变量方法集，不适用 Biz 服务内省——OQ-1 实测判否**）；args 类型为字符串泛型，只驱动 input 控件族选择，不承诺 required/枚举级表单校验；连接级能力探测失败时按 R-2a/R-2b 降级。契约见 `02-api-contract.md` | 内省查询默认关闭（F9），无需改引擎；BizObjectManager 注册表与 SDL 是 Biz 操作的权威元数据源 | 打开 `nop.graphql.schema-introspection.enabled`（改全局行为，超出可选模块边界）；DevDoc methods loader（语义不符） |
| D-07 | 安全边界：代理与内省聚合端点全部 `@Auth(roles="admin")`。**SSRF 防护三层**：① 内网段 deny（RFC1918/link-local/loopback）+ IP-literal 校验 + redirect 重校验，默认强制开、不可配置关闭；② `nop.api-workbench.proxy.allowed-hosts` 缺省仅本机；③ 运行时 UI「信任并添加 host」：admin 经代理端点显式添加 host 进运行时允许集，服务端提供 `nop.api-workbench.proxy.trusted-host-limit` 上限与 `nop.api-workbench.proxy.trust-extension` 开关（缺省允许，可禁用）。信任集为**内存态、不持久化，重启失效**，UI 在重连时提示重新信任。DNS rebinding（解析后 IP 复核）列为深度审计 A1 专项 | 调试面等价 DevDoc 的 admin 级敏感度；白名单缺省仅本机时核心远程场景开箱不可用，故由显式信任动作补足；内网 deny 是不可妥协底线；信任集不持久化更安全 | 无鉴权（不可接受）；无白名单直接放行任意 URL（内网探测风险）；内网 deny 可关（防线不可绕）；信任集持久化（扩大攻击面） |
| D-08 | 连接凭据（token）仅存浏览器 localStorage（secret 值 UI 掩码显示、不入导出文件），随请求经代理内存转发，服务端不持久化。**远端登录引导（v1）**：连接配置页提供两条路径——经代理调远端 `LoginApi__login` 换 token 自动保存；或手动粘贴 token。**文件上传（v1 裁定）**：代理不支持 multipart，UI 明示禁用并提示改用本机直连路径 | 最小数据原则；避免服务端凭据库与加密需求；远端连接首个动作 401 必须有引导闭环 | 服务端持久化连接库（P2 successor 再议）；代理透传 multipart（v1 复杂度不成比例） |
| D-09 | 前端状态持久化（连接列表、查询历史、标签页）用 localStorage，不做服务端存储 | 对标工具基线（GraphiQL/Altair 本地历史即够用） | 服务端集合同步（Non-Goal） |

## 架构（Architecture，骨架）

```
浏览器（vanilla JS SPA, /api-workbench/）
  ├─ 本机调试：/graphql、/r/*、/p/*（同源，带 cookie nop-token）
  └─ 远程调试：POST /api-workbench/proxy → workbench 模块（admin）→ HttpRpcService/HttpClient → 远端 Nop 应用 /graphql、/r/*、DevDoc_*
```

- 模块内 Java 面：静态资源（零代码）+ `ApiWorkbenchBizModel`（内省聚合：schema SDL、服务树、方法元数据、连通性探测）+ 代理端点（SSRF 防护 + admin 鉴权）。
- 不改动：`nop-api-core`、GraphQL 引擎、auth 白名单（本机路径已被 `/graphql*` `/r/*` `/p/*` 覆盖，F4）。

## 风险（Risks）

| # | 风险 | 缓解 |
|---|------|------|
| R-1 | 代理被用作 SSRF 跳板 | D-07 白名单 + 协议限制 + admin 鉴权；深度审计专项 A1 |
| R-2a | DevDoc.* 在目标应用未启用或非 admin 登录 → GraphQL 内省失败 | 降级为手输 query 的纯执行模式（能力探测在 UI 明示） |
| R-2b | 同上场景下 REST Workbench 内省失效（其全部价值在内省） | 降级为手动模式：手输 `/r/` path + JSON body 执行；连接级探测后 UI 标注「REST 表单需远端 admin」 |
| R-3 | 手写 UI 工作量与美观标准 | 先落组件化 CSS 设计变量层（自建轻量 design tokens）；对标清单驱动验收 |
| R-4 | 远端响应体过大拖垮代理 | 代理限制响应体上限与超时，可配 |
| R-5 | GraphQL 补全需要 SDL→completion 规则映射 | v1 基于 SDL 解析的轻量补全（type/field/arg），不做完整 GraphQL language service |
| R-6 | 前端 XSS → localStorage 中全部连接 token 被窃取（工作台渲染远端 SDL/响应体，XSS 面真实存在） | 严格 CSP（no inline/eval，限制 connect-src）；远端响应与 SDL 一律 text 渲染、禁 innerHTML/危险插值；token 掩码显示；文档化 residual risk；深度审计专项复核 | — |

## Open Questions

- OQ-1：~~REST 方法元数据取 DevDoc.methods~~ **判否**（methods loader 面向全局变量，DevDocBizModel.java:124）；改走 BizObjectManager 注册表（本机）+ SDL 解析（远程），见 D-06 与 `02-api-contract.md`。
- OQ-2：代理是否需要支持 WebSocket（GraphQL subscription 调试）？v1 裁定为不支持，P2。
- OQ-3：~~LoginApi 经代理的验证码/租户适配~~ **已裁定**：`LoginApi__login` 为 `@Auth(publicAccess=true)`（LoginApiBizModel.java:119-121），支持 `verifyCode` 可选参数（:161）；MFA 登录流 v1 不支持，UI 明示。契约见 `02-api-contract.md` remoteLogin 端点。
