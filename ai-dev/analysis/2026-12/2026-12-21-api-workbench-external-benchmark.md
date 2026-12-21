# 外部 GraphQL/REST 在线调试工具对标分析

> Status: resolved
> Date: 2026-12-21
> Scope: GraphiQL、Altair、Quarkus/SmallRye GraphQL UI、Swagger UI/Editor、Postman/Insomnia/Bruno（理念层）
> Conclusion: 「自研 UI 但借鉴交互」合规（全 MIT/Apache-2.0，红线是不复制源码/资源、不用商标）；提炼 P0×10 / P1×10 / P2×5 共 25 条业内标准清单，作为 API 工作台验收基准；两条架构建议——Provider/Interface 分层 + transport 抽象、REST 侧 spec 驱动表单生成。
> Owner roadmap: `ai-dev/backlog/api-workbench-roadmap.md`（R3 项）

## 1. GraphiQL（graphql/graphiql，MIT）

来源：https://github.com/graphql/graphiql/blob/main/packages/graphiql/README.md

功能：完整 GraphQL 规范语言支持（语法高亮、字段/参数/类型智能补全、查询与变量实时错误标注）；非标量字段自动补全叶子节点（automatic leaf node insertion）；文档浏览器（可搜索 + Markdown 渲染）；查询/变量/Header 分栏；localStorage 会话持久化（storage namespace 隔离）；内置 History/Query Builder/Collections 插件与极简插件 API（title/icon/content）；prettify/merge/copy/save 工具栏；OKLCH design tokens + 深浅色 editorTheme；subscriptions 与 multipart 响应（AsyncIterable）。

架构：`GraphiQLProvider`（状态 context）+ `GraphiQLInterface`（纯 UI）+ `GraphiQL`（组合）；`transport`/`fetcher` 抽象与 UI 解耦；编辑器统一 Monaco；单 HTML + CDN 可运行；多端点管理由社区 graphiql-workspace（Apache-2.0）补足（tab 导航、每 tab 独立 endpoint + headers）。

## 2. Altair GraphQL Client（MIT）

来源：https://altairgraphql.dev/docs/

功能：多环境变量管理（多种变量来源类型、导入/导出）；内置 api-key/basic/bearer/OAuth2 四类 Authorization Provider（统一 `AuthorizationProvider` 接口）；订阅、文件上传（FileVariable）、@defer/@stream；一键查询生成、光标处自动填充字段；集合（树形、排序、远程同步）、历史、导入/导出；pre/post request 脚本（沙箱 worker）；请求监控；schema 自动刷新；多平台；工作区；dark/light/dracula + 自定义主题；插件清单 + 插件市场。

交互亮点：环境切换器 + 授权提供者下拉 + 每窗口独立 URL/headers——「多后端 URL 连接管理」的最佳参照。

## 3. Quarkus GraphQL / SmallRye GraphQL UI（Apache-2.0）

来源：https://quarkus.io/guides/smallrye-graphql

不做自研 UI：直接内嵌 GraphiQL，dev/test 默认启用、生产默认关闭；路径约定 `/q/graphql-ui/`（`quarkus.smallrye-graphql.ui.root-path` 可改，`ui.enabled`/`ui.always-include` 控制）。结论：Java 生态「开箱工作台」事实标准 = 嵌入工作台 + 约定路径 + 构建期开关；Nop 自研 UI 应保留同等产品形态（约定路径 + dev 默认开/prod 可关）。

## 4. Swagger UI / Swagger Editor（Apache-2.0）

来源：https://github.com/swagger-api/swagger-ui、https://petstore3.swagger.io

Spec 驱动：路由列表、参数表单（类型/枚举/默认值/必填校验来自 spec）、响应 schema 树、示例值一键填入。Try it out 闭环：解锁表单 → Execute → curl 回显 + 请求 URL + 响应码/头/体 + 耗时。Authorize 按钮：全局授权对话框（api_key/Bearer/OAuth2），授权状态锁形图标标注。Server 下拉切换联动 baseURL。其他：内联响应、spec 校验徽标、persistAuthorization。Editor：左编辑右实时预览、spec 错误即时标注。

## 5. Postman / Insomnia / Bruno（理念提取，MIT）

集合/文件夹 + 请求编排；Bruno：集合即纯文本、git 管理、offline-first。环境三层变量（environment/global/collection）+ `{{var}}` 插值 + secret 掩码；Bruno 每 env 明文文件、敏感值不入 git。pre-request/post-response/test/assert 脚本模型，链式调用（响应取 token 注入下一请求）是最高价值可移植理念。`{{baseUrl}}` + 环境下拉一键切换 = 多后端连接管理直接对应。Insomnia：folder 级 header/auth 继承、GraphQL 自动 introspect + schema 面板。

## 6. 许可证与合规

| 工具 | 许可证 | 来源 |
|---|---|---|
| GraphiQL | MIT | github.com/graphql/graphiql |
| Altair | MIT | github.com/altair-graphql/altair |
| Bruno | MIT | github.com/usebruno/bruno |
| Swagger UI | Apache-2.0 | npmjs swagger-ui |
| Quarkus / SmallRye GraphQL | Apache-2.0 | quarkus.io |

合规路线：自研 UI 借鉴交互合规——理念/交互/布局范式不受版权保护；红线：不复制源码或资源文件，不用 "GraphiQL"/"Swagger" 商标命名产品。

## 7. 业内最高标准清单

**P0（必做）**
1. Schema 驱动自动补全与实时错误标注（GraphiQL）
2. 文档浏览器：可搜索 introspection 树 + 类型详情 + Markdown 描述（GraphiQL）
3. 自动补全叶子节点 / 一键生成查询（GraphiQL/Altair）
4. 查询/变量/Header 三区分栏编辑器 + 一键 Prettify（GraphiQL）
5. 多端点（连接）管理：命名连接列表 + 快速切换 + 每 URL 独立 headers（graphiql-workspace/Altair）
6. 环境机制：环境变量 + `{{var}}` 插值 + 一键切环境联动 baseURL（Postman/Bruno）
7. REST Try-it-out 闭环：spec 驱动参数表单 → Execute → curl 回显 + 响应码/头/体/耗时（Swagger UI）
8. 全局 Authorize 对话框：集中管理凭据，授权状态可视（Swagger UI）
9. 会话状态持久化 + 存储 namespace 隔离（GraphiQL）
10. 历史记录：按连接/环境的请求历史，一键回填重放（GraphiQL/Altair）

**P1（应做）**
11. 订阅支持：AsyncIterable 响应流 + 实时消息面板（GraphiQL/Altair）
12. 文件上传变量（Altair）
13. 集合/工作区：请求树 + tab 多会话 + 导入/导出（Altair/graphiql-workspace）
14. 凭据分层与掩码：secret 不回显、不入导出（Postman/Bruno）
15. 多 tab 连接会话，每 tab 独立 endpoint/headers/查询（graphiql-workspace/Altair）
16. Pre/post 脚本沙箱 + 断言，至少支持「响应提取 token 注入后续请求」链式编排（Postman/Bruno/Altair）
17. 深浅色主题 + CSS token 化定制（GraphiQL OKLCH / Altair dracula）
18. 插件 API：极简注册挂 sidebar 与工具栏（GraphiQL/Altair）
19. Server/连接切换联动所有面板（Swagger UI servers 下拉）
20. dev 默认启用 + 约定路径 + 生产可见性开关（Quarkus 形态）

**P2（可选）**
21. @defer/@stream 增量投递渲染（Altair）
22. Schema 自动刷新/手动刷新按钮（Altair）
23. 响应保存为示例 + 请求监控日志（Postman/Altair）
24. spec/编辑器双栏实时预览（Swagger Editor，适配 `.api.xml` 模型预览）
25. 多语言 UI + 自定义品牌（Altair / GraphiQL v6）

## 架构建议（给 Nop）

1. 仿 GraphiQL Provider/Interface 分层：状态层与 UI 层解耦、请求执行抽象为 transport，REST 与 GraphQL 双工作台共享同一套连接/环境/凭据状态核。
2. REST 侧以模型驱动表单生成（Swagger UI 已验证的最高标准），避免手填 JSON 参数。
