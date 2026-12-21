# API 调试工作台前端交付形态调研（仓内 Web UI 资产与伺服机制底账）

> Status: resolved
> Date: 2026-12-21
> Scope: `nop-frontend-support/`、`nop-quarkus/nop-quarkus-web`、`nop-dev-tools/nop-xlang-debug-web`、`nop-datav/nop-datav-web`、CI 构建链
> Conclusion: 工作台前端以「手写 vanilla JS/ES module + 静态资源入库 `META-INF/resources`」交付，复用既有 `/graphql`、`/px/{service}/{method}` 端点；跨应用调试走纯前端直连各实例 URL；后续如需 React 风格再走 flux→next→web-site 三仓链升级。
> Owner roadmap: `ai-dev/backlog/api-workbench-roadmap.md`（R2 项）

## Context / Background

为 API 调试工作台（GraphQL + REST，多后端 URL）确定仓内前端交付形态。约束：仓内 Maven 构建无 node 工具链；需美观集成；需与既有 Nop 端点衔接。

## 1. 仓库内现有自带 Web UI 资产

**形态结论**：本仓 Java 构建内无任何 `.vue`/`.tsx` 源码（仅 `tools/mission-driver/web/` 一个已归档的 Vue 工程，属 `ai-dev/archived/missions` 配套工具，非产品交付链）。`nop-frontend-support/` 下模块全部是「**外部前端仓构建产物入库 + Java 伺服支撑**」：

- `nop-frontend-support/` 模块清单：`nop-css`、`nop-flux-debugger`、`nop-flux-test-support`、`nop-js`、`nop-ui`、`nop-web`、`nop-web-amis-editor`、`nop-web-page`、`nop-web-site`、`nop-web-site-legacy`（目录列表，`ls nop-frontend-support/`）。
- `nop-ui`：**纯 Java XUI 模型层**（`io.nop.xui.model._gen._UiFormModel` 等，见 `nop-frontend-support/nop-ui/src/main/java/io/nop/xui/model/_gen/`），是 `.view.xml`（XUI XML）的 Java 解析模型，不含任何 HTML/CSS 产物。
- `nop-web-page`：XUI/vue 页面模型 Java 侧（`io.nop.web.page.PageModel` 等，含 vue 模板解析 `TestVueTemplateParser.java`），同样无前端产物。
- `nop-web-site`：**nop-chaos-next 构建产物的入库镜像**——`src/main/resources/META-INF/resources/index.html`（importmap 引 `./nop-shared/react.mjs`、`./nop-shared/flux.mjs` 等，:4-24），共 123 个文件、约 4.3MB 的 js/css 产物（`assets/`、`nop-shared/`、`extensions/example-extension-demo/`），无源码。
- `nop-web-site-legacy`：旧版站点产物（`assets/app-theme-style.e3b0c442.css` 等）。
- `nop-web-amis-editor`：amis-editor 产物入库（`src/main/resources/META-INF/resources/amis-editor/js/amis-*.js.gz`、monaco、echarts 等 .gz 预压缩产物）。
- `nop-flux-debugger`：**单文件预构建 React mjs + 协议 schema**（`src/main/resources/META-INF/resources/debugger/nop-flux-debugger.mjs`，32616 行，esbuild 风格 bundle，importmap 依赖宿主共享包），是「产物入库、宿主 importmap 供依赖」的最小样例。
- `nop-css` / `nop-js`：Java 侧 CSS/JS 模型 loader，无前端产物。
- `nop-flux-test-support`：E2E 测试驱动产物（`META-INF/resources/test-support/flux-test-server/dist/report-viewer.css` 等）。

**`nop-datav/nop-datav-web`**：**不是前端源码仓**——Java Web 模块（xgen 预编译 `gen-page.xgen`、`_vfs/nop/datav/pages/*.view.xml` XUI 页面模型），前端渲染依赖外部 nop-chaos-flux。

## 2. nop-xlang-debug-web：纯 WS，无 HTML

- 模块内无任何 HTML/静态资源：全量文件仅 `pom.xml` + Java + services 初始化器 + test 资源。
- `DebugWebSocketHandler` 实现 `io.nop.graphql.core.ws.IWebSocketHandler`（`nop-dev-tools/nop-xlang-debug-web/src/main/java/io/nop/xlang/debug/web/DebugWebSocketHandler.java:23-24`），纯 JSON-RPC over WS，端点 `/ws/xlang-debugger`（`ai-dev/design/xlang-web-debugger/01-ws-protocol.md:85`）。
- UI 归属外部仓：`ai-dev/design/xlang-web-debugger/00-overview.md:18`——前端基座是 `nop-chaos-flux` 的 `flux-code-editor` 扩展，不引 Monaco；`05-frontend-architecture.md:49` 依赖红线「都不得依赖后端仓」。

## 3. 前端交付链路文档（三仓同步）

- `ai-dev/backlog/eql-online-editor-roadmap.md:26`：「前端能力经 `nop-chaos-flux → nop-chaos-next → nop-entropy/nop-frontend-support/nop-web-site` 三仓同步链路交付」；`:48` 一行链路表；`:95-99` 三仓交付基线（flux 打 tgz → next `import-flux-to-libs.sh`/`rebuild-flux-and-build.sh` → `sync-site.sh` 拷 `apps/main/dist` 到 `nop-web-site/src/main/resources/META-INF/resources/`，大文件 gzip + 校验 importmap）；`:114` 「D7 交付链路：三仓同步是唯一交付路径」。
- 规范性 owner：`ai-dev/design/eql-online-editor/04-workbench-page-and-delivery.md:3,73-74`（同一交付链，页面是「后端下发 flux schema」的工作台，非 next 内置路由，:7）。

## 4. 静态资源伺服机制

- 运行时 HTTP 服务器：**Quarkus/Vert.x**（`nop-quarkus/nop-quarkus-web`，基于 `io.vertx.ext.web.RoutingContext`；`nop-bom/pom.xml:1570` 另有 `nop-netty` 用于 standalone 场景）。Spring 侧对应 `nop-spring/nop-spring-web-starter`。
- 静态路径映射：走 Quarkus 标准的 **classpath `META-INF/resources`**。既有过滤器 `ZipContentEncodingFilterRegistrar`（`nop-quarkus/nop-quarkus-web/src/main/java/io/nop/quarkus/web/filter/ZipContentEncodingFilterRegistrar.java:44-63`）：`/` 与 `/index.html` 请求优先取 `IndexHtmlProvider` bean 的 HTML 直出（:44-52），否则 reroute 到 `classpath:META-INF/resources/index.html(.gz)`；`.js/.html/.css/.json` 有 `.gz` 同名文件则 reroute gzip 版（:56-62）。
- `IndexHtmlProvider`（`nop-frontend-support/nop-web/src/main/java/io/nop/web/page/IndexHtmlProvider.java:40-41,66-75`）：读 `classpath:META-INF/resources/index.html`，替换 `<title>`，在 `<!--NOP_EXTENSIONS_INJECT-->` 占位符（:40）注入各模块 `extension.json`（:44, :92）声明的 entry/styleAssets——`nop-flux-debugger`/`example-extension-demo` 即经此机制挂进站点。
- demo 静态页示例：`nop-demo/nop-spring-demo/src/main/resources/META-INF/resources/test.html`（内容仅 `aaa`，证明直放 `META-INF/resources` 即可被伺服）。

## 5. 新增 HTML/JS 伺服锚点（两条既有通路）

- **通路 A（静态文件）**：HTML/JS 放模块 `src/main/resources/META-INF/resources/<path>/`，零代码伺服（`test.html`、`nop-flux-debugger`、`amis-editor` 三个先例）；需注入站点则写 `extension.json`（`IndexHtmlProvider.java:92`）。
- **通路 B（动态 HTML）**：BizModel 返回 `WebContentBean`——`CONTENT_TYPE_HTML = "text/html"` 与 `WebContentBean.html()`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/beans/WebContentBean.java:20,69`）；既有用例 `SystemJsProviderBizModel.getJs` 返回 `WebContentBean.js(...)`（`nop-frontend-support/nop-web/src/main/java/io/nop/web/biz/SystemJsProviderBizModel.java:38-51`）；Quarkus 侧经 `QuarkusFileHelper.buildFileResponse` 转 JAX-RS `Response`（`nop-quarkus/nop-quarkus-file/.../QuarkusFileHelper.java:21-45`）。JAX-RS 端点先例：`QuarkusGraphQLWebService` 的 `@Path("/graphql")`/`@Path("/px/{serviceName}/{serviceMethod}")`（`nop-quarkus/nop-quarkus-web/src/main/java/io/nop/quarkus/web/service/QuarkusGraphQLWebService.java:46-67`）。

## 6. 外部构建工具链可用性

- **Maven 构建内无 node/npm/pnpm 前端构建**：根 `pom.xml` 无 node 插件；CI 中 node/pnpm 仅用于 `ai-dev/tools` 文档/门禁脚本（`.github/workflows/maven.yml:62-70`、`compliance.yml:29-55`），**没有任何 job 构建前端**。
- 结论：手写 vanilla JS 单文件（或 ES module + 复用既有 importmap 共享包）完全可行，与 `nop-flux-debugger.mjs` 单文件 bundle 入库同构。

## 7. UI 美观度基线

- 无独立 CSS 设计系统/主题变量源码：主题 CSS 全是入库产物（`nop-web-site-legacy/.../assets/app-theme-style.e3b0c442.css` 等）。
- 组件体系：主流 UI 用 **nop-chaos-flux（React + zustand + tanstack-query + lucide + sonner）**，由 `nop-web-site/index.html` importmap（:4-24）统一供包；另有 **amis** 体系产物。nop-datav 前端渲染走 flux（`ai-dev/design/nop-datav/screen-design.md:376`），主题模型 `{palette, background}` 服务端下发（:372, :374）。

## 证据底账（Evidence Ledger）

| # | 事实 | 证据 |
|---|------|------|
| E1 | 三仓交付链是唯一前端交付路径 | ai-dev/backlog/eql-online-editor-roadmap.md:26,48,114 |
| E2 | sync-site 目标路径 = `nop-web-site/src/main/resources/META-INF/resources/` | ai-dev/backlog/eql-online-editor-roadmap.md:99 |
| E3 | nop-web-site 为构建产物镜像（importmap + 123 文件） | nop-frontend-support/nop-web-site/src/main/resources/META-INF/resources/index.html:4-24 |
| E4 | 静态资源伺服走 classpath META-INF/resources + .gz reroute | nop-quarkus/nop-quarkus-web/.../ZipContentEncodingFilterRegistrar.java:44-63 |
| E5 | index.html 支持 title 替换 + extension.json 注入 | nop-frontend-support/nop-web/.../IndexHtmlProvider.java:40-41,92 |
| E6 | 静态页直放 META-INF/resources 即伺服（demo 先例） | nop-demo/nop-spring-demo/src/main/resources/META-INF/resources/test.html |
| E7 | WebContentBean 提供 text/html 动态返回通路 | nop-kernel/nop-api-core/.../WebContentBean.java:20,69；nop-web/.../SystemJsProviderBizModel.java:38-51 |
| E8 | QuarkusFileHelper 将 WebContentBean 转 JAX-RS Response | nop-quarkus/nop-quarkus-file/.../QuarkusFileHelper.java:21-45 |
| E9 | JAX-RS 端点先例：`/graphql`、`/px/{service}/{method}` | nop-quarkus/nop-quarkus-web/.../QuarkusGraphQLWebService.java:46-67 |
| E10 | nop-xlang-debug-web 纯 WS 无 HTML（IWebSocketHandler） | nop-dev-tools/nop-xlang-debug-web/.../DebugWebSocketHandler.java:23-24 |
| E11 | xlang 调试 UI 归外部 flux 仓，前端不得依赖后端仓 | ai-dev/design/xlang-web-debugger/00-overview.md:18；05-frontend-architecture.md:49 |
| E12 | 单文件预构建 mjs 入库 + importmap 供依赖先例 | nop-frontend-support/nop-flux-debugger/.../nop-flux-debugger.mjs:1-8（32616 行） |
| E13 | extension.json 挂载先例 | nop-web-site/.../extensions/example-extension-demo/extension.json:1-16 |
| E14 | CI 无前端构建，node 仅用于 ai-dev/tools 门禁 | .github/workflows/maven.yml:62-70；compliance.yml:29-55 |
| E15 | nop-ui/nop-web-page 是 XUI Java 模型层，无前端产物 | nop-frontend-support/nop-ui/src/main/java/io/nop/xui/model/_gen/ |
| E16 | nop-datav-web 是 Java 模块（XUI 页面模型），前端走 flux | nop-datav/nop-datav-web/_vfs/nop/datav/pages/*.view.xml；ai-dev/design/nop-datav/screen-design.md:376 |
| E17 | UI 组件体系 = flux（react/zustand/lucide）与 amis 两套 | nop-web-site/index.html:4-24；nop-web-amis-editor/.../amis-editor/js/ |
| E18 | amis-editor 产物带 .gz 预压缩入库 | nop-frontend-support/nop-web-amis-editor/src/main/resources/META-INF/resources/amis-editor/js/ |
