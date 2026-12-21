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
| D-01 | 模块落位 `nop-dev-tools/nop-api-workbench`，parent=`nop-entropy` | 与 nop-actuator/nop-devtools-gateway 同组（F14） | 挂 nop-frontend-support（该组是产物镜像组，非功能模块组） |
| D-02 | 可选装配：`_vfs/nop/api-workbench/beans/app-api-workbench.beans.xml` + `_module` 标记 + 总开关 `nop.api-workbench.enabled`（**默认 false**） | actuator 三层门控先例（F13）；调试面默认关闭符合安全基线 | 默认开启（调试面暴露内省与代理，不应默认可用） |
| D-03 | 前端为手写 vanilla JS ES modules + CSS，静态资源放模块 `META-INF/resources/api-workbench/`，零代码伺服；入口 `GET /api-workbench/` | META-INF/resources 零代码伺服先例（E4/E6）；CI 无 node 构建（E14）；与 `nop-flux-debugger.mjs` 入库形态同构但避免外部三仓链 | 走 flux→next→web-site 三仓链（重、跨仓、外部依赖）；引 amis（体积与控制力不匹配调试工作台） |
| D-04 | GraphQL 调试对**本机**直接打既有 `POST /graphql`（F1）；对**远程**实例一律经本模块代理 | 本机调用零新增面；远端直连被 CORS 拦截（F11：远端默认无 CORS 头） | 全部走代理（本机路径多一跳，无收益）；远端要求开 DevToolsCorsFilter（要求改远端配置，体验差） |
| D-05 | 代理端点：`POST /api-workbench/proxy`（connectionId 或 target URL + 透传的 method/path/headers/body），服务端转发并原样回传 | 唯一能绕开 CORS 且不要求远端配置的通路（F11/F10） | 复用 `/px/{service}/{method}`（只覆盖 GraphQL proxy 语义，不带任意 header/路径，不适合通用调试转发） |
| D-06 | 内省：schema SDL 取自 `DevDoc.graphql()`（admin，F8）；Biz 方法列表/参数元数据取自 DevDoc `methods` loader 与 BizObjectManager 元数据；运行时经代理调远端 `DevDoc_*` | 内省查询默认关闭（F9），DevDoc 是既有 admin 能力，无需改引擎 | 打开 `nop.graphql.schema-introspection.enabled`（改全局行为，超出可选模块边界） |
| D-07 | 安全边界：代理与内省聚合端点全部 `@Auth(roles="admin")`；代理 SSRF 防护 = 目标 URL 白名单（`nop.api-workbench.proxy.allowed-hosts`，缺省仅本机）+ 仅 http/https + 禁内网地址段可配裁定 | 调试面等价 DevDoc 的 admin 级敏感度；SSRF 是新增代理面的首要风险 | 无鉴权（不可接受）；无白名单（内网探测风险） |
| D-08 | 连接凭据（token）仅存浏览器 localStorage，随请求经代理内存转发，服务端不持久化 | 最小数据原则；避免服务端凭据库与加密需求 | 服务端持久化连接库（P2 successor 再议） |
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
| R-2 | DevDoc.* 在目标应用未启用或非 admin 登录 → 内省失败降级 | 工作台按能力探测降级为手输 query 的纯执行模式 |
| R-3 | 手写 UI 工作量与美观标准 | 先落组件化 CSS 设计变量层（自建轻量 design tokens）；对标清单驱动验收 |
| R-4 | 远端响应体过大拖垮代理 | 代理限制响应体上限与超时，可配 |
| R-5 | GraphQL 补全需要 SDL→completion 规则映射 | v1 基于 SDL 解析的轻量补全（type/field/arg），不做完整 GraphQL language service |

## Open Questions

- OQ-1：REST Workbench 方法元数据在远端实例上取 `DevDoc.methods`（BizLoader）是否足够覆盖所有 BizModel 的参数 schema？（待 D3 细化时实测）
- OQ-2：代理是否需要支持 WebSocket（GraphQL subscription 调试）？v1 裁定为不支持，P2。
