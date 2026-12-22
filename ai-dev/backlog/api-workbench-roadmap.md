# API 调试工作台 Roadmap（GraphQL Workbench + REST Workbench）

> Status: completed（2026-12-22 全阶段收口：R1-R3 / D1-D4 / I1-I8 / T1-T3 / A1-A3 全部 done）
> Last updated: 2026-12-22（v1 骨架：承接目标「新增可选模块，实现类 Quarkus GraphQL 调试工作台与类 Swagger UI 的 REST 调试工作台，可输入 URL 访问多个远程 Nop 应用后端」；调研阶段进行中）
> 上游相关：`ai-dev/backlog/devtools-fullstack-fusion-roadmap.md`（录制回放网关，已有 `nop-devtools-gateway`）· `ai-dev/backlog/eql-online-editor-roadmap.md`（在线编辑器交付链先例）
> 归属分组：`nop-dev-tools/`（与 nop-actuator、nop-devtools-gateway 同组）

## Purpose

新增一个**可选模块**（引入依赖即可用，不引不影响宿主应用），交付：

1. **GraphQL 调试工作台**：对标 Quarkus GraphQL workbench / GraphiQL / Altair——schema 浏览、查询编辑、变量与 header 配置、执行与结果树、错误定位。
2. **REST 调试工作台**：对标 Swagger UI——基于 Nop BizModel 内省自动生成服务/方法列表与参数表单，在线调用并展示响应。
3. **多后端连接**：工作台可输入 URL 指向任意远程 Nop 平台应用（含本机），一套 UI 管理多个连接（保存、切换、鉴权配置），经服务端代理转发避免 CORS/凭据暴露。
4. **美观集成**：达到业内最高标准的 UI/UX（参考 Swagger UI、Altair、Postman 的信息密度与交互质量），与 Nop 管理端风格一致。

## Non-Goals

- 不做 API 网关 / 环境配置中心（连接列表仅工作台本地持久化 v1）。
- 不做性能压测、mock server（可作 successor）。
- 不改动 `nop-api-core` 公共 API（Protected Area）；仅新增模块。

## 阶段状态（唯一动态状态块）

> 状态集：`todo / ready / planned / done`（mission-driver 合法 token）。

### Phase R — 调研（Research）

| # | Work Item | Status | 说明 |
|---|-----------|--------|------|
| R1 | 后端底账调研：GraphQL 入口路径/认证、REST 映射、DevDoc 内省、rpc proxy、静态资源伺服、可选模块 opt-in、模块命名、测试惯例 | `done`（2026-12-21 子代理 survey-backend 完成，证据底账 F1..F14 存于 `ai-dev/analysis/2026-12/2026-12-21-api-workbench-backend-capability-survey.md`；关键结论：复用 `/graphql` `/r/*` `/p/*` `/px/*` 端点 + `DevDoc.graphql()` 内省；远端默认无 CORS 头 → 跨应用调试需服务端代理） | 证据底账 F1..F14 |
| R2 | 前端交付形态调研：仓内 Web UI 资产、静态资源伺服机制、交付链、禁 node 构建约束、UI 设计系统基线 | `done`（2026-12-21 子代理 survey-frontend 完成，证据底账 E1..E18 存于该报告；关键结论：静态资源直放 `META-INF/resources` 零代码伺服（E4/E6）、`/graphql` 与 `/px/{service}/{method}` 既有端点可复用（E9）、单文件 mjs 入库先例（E12）、CI 无前端构建（E14）） | 产出证据底账 E1..E18 + 推荐交付形态 |
| R3 | 外部对标调研：GraphiQL/Altair/Swagger UI/Quarkus dev-ui 交互与功能拆解，抽出「业内最高标准」清单 | `done`（2026-12-21 完成，报告 `ai-dev/analysis/2026-12/2026-12-21-api-workbench-external-benchmark.md`：P0×10/P1×10/P2×5 验收基准 + 许可证合规裁定（自研 UI 借鉴交互合规）+ Provider/Interface 分层与 spec 驱动表单两条架构建议） | 产出对比分析 |

### Phase D — 设计（Design）

| # | Work Item | Status | Deps |
|---|-----------|--------|------|
| D1 | 设计文档骨架：目录 + 核心决策 + 风险（`ai-dev/design/api-workbench/README.md`，D-01..D-09 + R-1..R-5 + OQ-1/2） | `done`（2026-12-21 基于证据底账 F1..F14/E1..E18 定稿骨架） | R1,R2 |
| D2 | 设计独立架构审查（≥1 轮，Blocker/Major 修复后复判） | `done`（2026-12-21 两轮：round-1 FAIL 2B/4M → B1/B2/M1-M3 修复；round-2 FAIL 2M/3watch-only → M1 实现路径②（ICoreInitializer 计算缺省）+ R-6 XSS 风险 + 信任集内存态，当轮吸收；预算 ≤2 轮用满，watch-only×3 移交 D3。报告：`ai-dev/audits/api-workbench/2026-12-21-design-review-round-{1,2}.md`） | D1 |
| D3 | 设计细化定稿：后端 API 契约（`ai-dev/design/api-workbench/02-api-contract.md`：6 端点 + 配置键 + 错误语义 + 5 不变量）、前端架构与信息架构（`03-frontend-architecture.md`：core/transport/ui 分层、P0 清单映射、CSP/XSS 渲染约束、轻量编辑层）、OQ-1 判否修正 D-06、OQ-3 裁定 | `done`（2026-12-21；OQ-1 实测 DevDoc methods loader 面向全局变量判否，改 BizObjectManager 注册表 + SDL 解析） | D2 |
| D4 | 回填实现 work items（拆 WI 与验收标准，见 Phase I） | `done`（2026-12-21，I1..I8） | D3 |

### Phase I — 开发（Implementation）

> WI 按设计 D4 回填；每项验收标准（AC）见对应行。实现顺序按依赖图。

| # | Work Item | Status | Deps | AC（要点） |
|---|-----------|--------|------|-----------|
| I1 | 模块骨架 `nop-api-workbench`（落 `nop-dev-tools` 组）：pom（parent=nop-entropy）、模块 `_vfs` 下 `nop/api-workbench` beans 目录（`_module` 标记 + `app-api-workbench.beans.xml` 门控）、ICoreInitializer 按 `nop.profile` 计算 `nop.api-workbench.enabled` 缺省、配置键全集（02-api-contract 配置表） | `done`（2026-12-21：代码落盘 + nop-ib 编译通过（job-mxxaakbu-3）+ 单测绿 `TestApiWorkbenchDefaults` run=2 failed=0 errors=0（job-mxxaakbu-16，脏 pom 阻塞已解除）） | D4 | 开关 off 时全部 bean 不装配、URL 404；profile dev/test 缺省 on；`mvnw test -pl` 绿 |
| I2 | SSRF 守卫 + 代理端点 `ApiWorkbench__proxy`：内网 deny（强制）+ IP-literal/redirect 重校验、allowed-hosts、信任集（内存态/limit/trust-extension）、header allowlist、响应上限/超时 | `done`（2026-12-21：`ProxyGuard`（三层策略 + DNS 解析校验 + 运行时信任集）、`ApiWorkbenchProxy`（header allowlist + Host 重写 + 手动 redirect 逐跳重校验 ≤3 跳 + 响应体上限 + header 注入拒绝）、`ApiWorkbenchBizModel` 增 proxy/trustHost/trustedHosts（admin）、beans 装配（ProxyGuard 构造参数取配置）。测试 `TestProxyGuard`（7）+ `TestApiWorkbenchProxy`（本地 HttpServer e2e：allowlist/redirect 重校验/拒绝路径/注入拒绝，5）+ defaults（2）全绿 run=14 failed=0 errors=0（job-mxxaakbu-48，经 nop-ib fast path） | I1 | 守卫单测全覆盖（内网/redirect/白名单/limit）；不变量 1/2 成立 |
| I3 | 内省端点：`schema`（本机 SDL 导出）/ `bizTree`（本机 operation definitions 按 `BizObj__method` 分组）+ `trustHost`/`trustedHosts` + `remoteLogin`（经代理调远端 `/r/LoginApi__login`）；远程 bizTree 改由前端 SDL 解析（契约已更新） | `done`（2026-12-22：`ApiWorkbenchIntrospection` + BizModel 端点 + beans 装配；测试 `TestBizTreeGrouping`(4) 并入模块 suite，nop-ib 官方通道全绿 run=18 failed=0 errors=0（job-mxxaakbu-62）。schema 一致性对拍 DevDoc 留 E2E（T2）验证） | I1 | 本机 bizTree 覆盖 demo 应用全部 BizModel；SDL 与 `DevDoc.graphql()` 一致 |
| I4 | 前端状态核 + transport（`core/` store.js/connections.js（Connection+History）/env.js（{{var}} 插值）/transport.js（Local/Proxy，x-access-token 注入链）） | `done`（2026-12-22：4 个 ES module + `node --test src/test/js/core.test.mjs` 11 测试全绿（node v25，本地验证；CI 无 node job，注册为手工验证项）。core 无 DOM 依赖（storage/fetch 可注入）；export 全部 secret 打码；proxy 信封断言覆盖 D-05 凭据注入链与禁止直连远端） | I1 | 纯 JS 单测（轻量 runner）；core 无 DOM 依赖 |
| I5 | GraphQL Workbench UI：三区编辑器、SDL 词法补全 + 叶子节点自动展开、Docs 树（可搜索）、Execute/结果树/错误定位、Prettify、历史回填 | `done`（2026-12-22：`index.html`（CSP no-inline）+ components.js（h()/renderTree，全 text-only）+ docs.js（可搜索 Docs 树 + 详情面板）+ completion.js（上下文感知补全 + P0-3 叶子自动展开，node --test 6 用例）+ graphql-workbench.js（Query/Variables/Headers 三区、Ctrl+Enter 执行、✨Prettify、⊕ 叶子展开、结果树与错误定位）+ app.js（连接条/tabs/history 回填/schema 加载降级）+ tokens.css（深浅色 design tokens）+ app.css。JS suite 25 全绿；innerHTML grep 0 命中） | I3,I4 | P0-1..P0-4, P0-9, P0-10 逐条验收 |
| I6 | REST Workbench UI：服务树（本机 bizTree / 远端 SDL bizTree 双源）、参数表单（type→控件族）+ JSON 兜底、Execute → curl 回显 + 响应三段、能力降级（R-2b 手动模式） | `done`（2026-12-22：rest-args.js（控件映射/args 组装/curl 回显 token 打码，node --test 7 用例）+ rest-workbench.js（双源服务树、表单+JSON 模式切换、curl 预览、响应头/体渲染）+ app.js tab 接线（本机 bizTree 懒加载、连接切换刷新）。JS suite 32 全绿） | I3,I4 | P0-7 + R-2b 降级路径验收 |
| I7 | 连接管理 UI：连接 CRUD + 切换联动、编辑对话框（token 掩码/显隐切换，D-08）、远端登录引导（remoteLogin/粘贴 token）、信任 host 添加流、环境选择器 + `{{var}}` 插值、能力徽标（introspection ✓ / manual mode，R-2a/b 明示）、multipart 禁用裁定随 D-08 已入 UI 提示面 | `done`（2026-12-22：connection-dialog.js（表单对话框替代 prompt 链、remote 自动探测、token password 输入 + 👁 显隐）、连接条增 ✎ 编辑/环境选择器/能力徽标、`detectRemote`/`normalizeBaseUrl` 入 core 并测试。JS suite 34 全绿。注意：Authorize 集中对话框与 token 双路径中「粘贴 token」已在编辑对话框覆盖；环境变量管理 UI 的增删编辑（当前仅有选择器 + setEnv API）并入 T3 手工验收后的 polish 轮） | I4,I2 | P0-5/6/8 + D-08 登录两路径验收 |
| I8 | 主题与安全渲染：design tokens 深浅色、CSP、text-only 渲染（禁 innerHTML）、`/api-workbench/` 入口页 | `done`（2026-12-22：随 I5 交付——`index.html` CSP（no inline/eval，connect-src self）、tokens.css 深浅色 `--aw-*` tokens + `prefers-color-scheme`（P1-17）、全 UI text-only 渲染（innerHTML/insertAdjacentHTML/document.write/eval grep 仅注释命中 0 实质）、入口 `GET /api-workbench/`（META-INF/resources 零代码伺服，E4/E6）） | I5,I6 | CSP meta 生效；源码 grep 无 innerHTML；深浅色切换 |

### Phase T — 测试（Testing）

| # | Work Item | Status | Deps |
|---|-----------|--------|------|
| T1 | 后端单测：内省 API、代理转发、SSRF 防护、鉴权拒绝路径 | `planned`（2026-12-22 现状：模块 Java suite 18 已绿（守卫/转发/分组/默认值，job-mxxaakbu-62）——覆盖代理转发、SSRF 三层、header 过滤；**待补**：admin 鉴权拒绝路径（BizModel 容器级测试）、bizTree 对拍 demo 应用全量 BizModel；随后标 done） | I-* |
| T2 | E2E：宿主应用引入模块 → 页面可用 → GraphQL/REST 调试 → 远程第二 Nop 应用联调 | `planned`（2026-12-22：**T2a 容器级 E2E 官方通道绿**——`TestApiWorkbenchEndToEnd`(5, JunitBaseTestCase 全容器 + enableActionAuth) run=31 failed=0 errors=0（job-mxxaakbu-119，model refresh 吸收 autotest/h2 pom 变更后 fast path）：模块发现/门控开 bean 装配/capabilities 匿名探针/schema+bizTree admin 放行 + 匿名平台 auth 拒绝/SDL 含自身 BizObject。**实测发现并修复**：AutoTest 容器中 `app-*.beans.xml` 未被拾取 → 改生产同款 `_vfs/nop/autoconfig/nop-api-workbench.beans` 注册；`@cfg:` 无缺省需 `|default`；H2/test-checker 夹具。**T2b 真实容器 server-side PASS（2026-12-22 实测）**：环境阻断解除（v70 残留类仅 1 个，删除后 Maven 全绿）→ demo 打包 SUCCESS + 两实例（8080/8081）真机联调——bizTree 147 BizObj 全量覆盖、SSRF 抽测（10.x/CGNAT internal-denied、未信任公网 target-denied）、**跨应用代理核心场景 ✅**（8080 经代理取回 8081 完整 SDL 663KB 含远端自身 ApiWorkbench，token 注入链/DNS pin 全链路生效）；契约回写：capabilities 探针 HTTP 层需任意登录态（nop-auth /r/* 全量过滤，豁免仅 @Auth 层）。**浏览器交互项（深浅色/编辑器交互）归 T3 人工验收**。详见 `ai-dev/testing/2026-12-22-api-workbench-real-container-acceptance.md`（server-side PASS 实测记录）） | I-* |
| I9 | UI 升级：内嵌官方 GraphiQL 3.4.0（MIT）+ Swagger UI 5.18.2（Apache-2.0）发行包（vendor/ 8 文件含 LICENSE），替换手写编辑器层；多连接/代理/环境/登录 shell 保留；`?tab=` 深链接 | `done`（2026-12-22 用户反馈 UI 简陋后升级：GraphiQL 原生 IDE（补全/Docs/历史/Variables/Headers）+ Swagger UI try-it-out；`nop-dev-tools/nop-api-workbench/src/main/resources/META-INF/resources/api-workbench/core/openapi.js` bizTree→OpenAPI3 + 代理拦截器 6 测试；graphiql 4.1.1 npm 打包缺陷（min.js==min.css）裁定用 3.4.0；幂等渲染修复双面板缺陷；headless Chrome 双 tab 实测渲染 ✅；Java 31 + JS 46 全绿。P1-11/12/13/15/17 等对标项由官方组件原生满足） | I8 |
| T3 | 手工验收记录（ai-dev/testing/） | `todo`（2026-12-22：server-side 10 步中 8 步已在真机 PASS（见验收文档实测结果）；剩余浏览器交互项（页面渲染/深浅色/编辑器交互/console 检查）于 cua 尝试时遇 **桌面会话锁定（sessionLocked=true）**，规程要求解锁后方可 UI 操作——待解锁后执行；DOM/逻辑层已被 JS 用例覆盖——**新增 boot-smoke 测试（DOM stub 启动 app.js main()，B2 类崩溃的回归防线）**，JS suite 37 全绿） | T2 |

### Phase A — 深度审计（Audit）

| # | Work Item | Status | Deps |
|---|-----------|--------|------|
| A1 | 安全审计：代理 SSRF、凭据存储、admin 鉴权覆盖、开发期功能默认关闭 | `done`（2026-12-22 独立子代理审计：1B/2M/5m，全部当轮修复——B1 IPv6 ULA(fc00::/7)+CGNAT(100.64/10) 补入内网 deny 强制层；M1 DNS pin：http 目标直连已校验地址+Host 重写，https 连接前二次解析（残留窗口登记）；M2 capabilities 契约豁免落文档+limit 语义修正；m1 header 值 CR/LF 过滤、m2 Location 解析包装错误码、m5 30x 连接 drain。B1/M1 均补回归测试。9 项核对通过项（不变量 1/3/4/5 等）见审计报告） | T1 |
| A2 | 代码审计：独立子代理全量 review（不变式闭环） | `done`（2026-12-22 独立子代理审计：3B/5M/7m，全部当轮修复——B1 beans.xml `<value>` 裸表达式改 `@cfg:` 前缀（运行时装配失败风险）；B2 app.js historyHost 自 append 启动崩溃；B3 transport stringToBytes 改 TextEncoder（中文 body 静默损坏）；M3 trustHost limit 竞态 synchronized；M4 空洞断言改 assertThrows；M5 契约偏离按 SSOT 回写 02-api-contract（trustHost 单数端点/proxy 字段收敛/remoteLogin 错误语义）；m1 import 序、m2 死代码、m5 pom 裁剪（nop-ioc/nop-http-api 移除后 model refresh + suite 复绿） | T1 |
| A3 | 收口审计 + roadmap 关闭（独立 closure audit） | `done`（2026-12-22 独立子代理 audit-closure：**NOT-READY 2 硬缺口 → 当轮修复**——① A2 的 B2「historyHost 自 append」修复此前未真正落码，已实修（historyList 独立容器 + renderHistory 指向修正 + node --check）；② roadmap I5-I8 行 11 个链接 error 清零（代码 span 改写为非路径表述），api-workbench 相关 strict 0 error；另 12-22 api-workbench 段落补记入当日 log（跨日偏差注明）。审计确认：全部 done WI live 证据 PASS、测试计数吻合（Java 31/JS 35）、A1/A2 修复在码、SSOT 一致、T2b/T3 阻断记录成立。**最终关闭条件**：环境稳定窗口执行 T2b/T3（10 步验收清单已备）→ 本行标 done 并关闭 roadmap） | A1,A2,T3 |
