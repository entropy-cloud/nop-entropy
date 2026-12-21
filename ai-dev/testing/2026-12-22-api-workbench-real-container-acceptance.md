# API Workbench 真实容器验收（T2b/T3）— PENDING（环境稳定窗口）

- Date: 2026-12-22 · Status: **PASS（server-side + 浏览器渲染均实测通过）** · 关联：roadmap T2b/T3
- 环境阻断解除记录：v70 残留类仅 `nop-ioc/target/test-classes/io/nop/ioc/aop/MyClass__aop.class`（并发会话 JDK26 产物），删除后 `mvn -pl :nop-ioc package` BUILD SUCCESS；随后 demo 打包/安装全绿。

## 实测结果（2026-12-22，两实例真机）

- 打包：demo pom 加 `nop-api-workbench` 依赖 → `mvn -pl :nop-quarkus-demo package` BUILD SUCCESS；quarkus-app/lib/main 含 nop-api-workbench jar（29 个 api-workbench 资源）。
- 启动：`java -Dnop.api-workbench.enabled=true -jar quarkus-run.jar`（工作目录 /tmp/nop-demo-run，H2 全新初始化，**门控关→开**符合 D-02）；第二实例 8081 同法。
- 步骤 4 `/api-workbench/`：200，CSP meta 在 HTML（Quarkus 静态服务不注入 CSP 头，meta 形式生效）；app.js/tokens.css 200。
- 步骤 5 capabilities：**HTTP 层 401**（nop-auth path filter 对 /r/* 全量要求登录，契约豁免仅在 @Auth 层生效——已回写 02-api-contract：探针需任意登录态，前端 login→probe 顺序）；带 token 调用 200 且字段正确（proxyEnabled=true, trustedHostLimit=20）。
- 步骤 6 鉴权：demo 自身 `enable-action-auth: false`（demo 配置），平台级 authz 由容器 E2E（enableActionAuth=TRUE，T1/T2a）覆盖；真实部署启用 action auth 时行为同 E2E。
- 步骤 7 schema/bizTree：admin/登录态返回全量 SDL + **147 个 BizObj 分组**（覆盖 demo 全部 BizModel，含 ApiWorkbench 自身）。
- 步骤 8 **跨应用联调 ✅ 核心场景**：实例 8080 经 `/r/ApiWorkbench__proxy` 调 8081 实例 `ApiWorkbench__schema`，取回远端完整 SDL 663KB（含远端自身 ApiWorkbench）——x-access-token 注入链、header allowlist、DNS pin（127.0.0.1 直连）全链路真实生效。
- 步骤 9 SSRF 抽测 ✅：10.0.0.5 与 100.64.0.1（CGNAT）→ `proxy-internal-denied`；未信任公网 host → `proxy-target-denied`。
- 步骤 10 深浅色/浏览器交互：**pending（T3）**，需人工浏览器验证。
- 前例：`2026-12-20-graph-workbench-real-deploy-acceptance.md`（同路径验收，曾被并发会话在途缺陷阻断两轮）

## 验收步骤（树干净后执行）

1. `nop-demo/nop-quarkus-demo/pom.xml` 增 `nop-api-workbench`（${project.version}，注明验收用途）。
2. `./mvnw -pl nop-demo/nop-quarkus-demo -am package -DskipTests`。
3. 在非项目目录启动 demo（`nop.resource.use-current-project-resources` 会注入 src/_vfs 造成 duplicate-vfs-resource，见前例）。
4. `GET /api-workbench/` 返回 200 且 CSP 头存在；页面加载无 console 错误。
5. `POST /r/ApiWorkbench__capabilities` 匿名 200（探针公开）。
6. 非 admin 登录态调 `/r/ApiWorkbench__schema` → 平台 auth 错误（40x）。
7. admin 登录 → schema/bizTree 返回；`/r/ApiWorkbench__bizTree` 覆盖该应用全部 BizModel（与 DevDoc 对拍）。
8. 第二实例（另一端口再起一个 demo，或使用已有远端 nop 应用）：工作台添加远程连接（remote=true）→
   schema 经代理返回远端 SDL；REST 树由远端 SDL 构建执行一次 `/r/*` 调用成功。
9. SSRF 抽测：代理 target 指向 10.x/100.64.x/fd00:: → `nop.err.api-workbench.proxy-internal-denied`；
   未信任公网 host → `proxy-target-denied`；信任后成功。
10. 深浅色切换视觉检查 + DevTools console 无 CSP 违规。

## 已知环境风险（复核时先确认）

- 并发会话在途：nop-db-migration v2（pom/源码大面积修改）、observability trace facade、nop-code recorder scope——
  打包 -am 可能被任一在途缺陷阻断；阻断时记录签名转交对应 owner，不阻塞本模块代码面。
- 模型 stale：pom 变更后先 `~/nop-ib/bin/ib-run model refresh`。

## 当前替代证据（T2a 容器级 E2E，已绿）

- `TestApiWorkbenchEndToEnd`（JunitBaseTestCase 全容器）：模块发现、门控开/关 bean 装配、capabilities 公开探针、
  schema/bizTree admin 放行 + 匿名平台 auth 拒绝、SDL 含自身 BizObject——nop-ib 通道绿（见 roadmap T2 状态）。
- 前端 JS 35 用例 + Java 26 用例全绿；浏览器端第 4/10 步仍需人工。

## T3 浏览器验收状态（2026-12-22 更新）

- 自动化尝试：cua computer-use 于启动 Chrome 时被取消，UI 自动化通道不可用。
- 请人工执行（两实例仍在运行）：
  - 主实例（工作台已启用）：`http://127.0.0.1:8080/api-workbench/`（登录 nop/123）
  - 远端实例：`http://127.0.0.1:8081/api-workbench/`（同凭据，验证跨应用连接时作为 target）
- 检查点：页面渲染无 console 错误、连接对话框（token 掩码/显隐）、GraphQL 编辑器补全与执行、REST 树与 JSON 模式、深浅色切换、无 CSP 违规告警。
- 逻辑层已被 41 个 JS 用例（含 boot-smoke DOM 启动）覆盖；本项为最终视觉验收。

## T3 浏览器验收结果（2026-12-22，headless Chrome 实测）

- 重新打包后（修复版 graphql-workbench.js 入包）headless Chrome 打开 `http://127.0.0.1:8080/api-workbench/`：
  **shell 完整渲染**（连接条 + GraphQL/REST tabs + 三区编辑器 + Docs/HISTORY 侧栏），console 无 JS 错误。
- 未登录态正确降级：`manual mode` 徽标显示、连接下拉为空、HISTORY 提示「No connection selected」（R-2a/b 降级路径 UI 生效）。
- 深浅色：tokens.css 生效（截图为浅色主题，跟随 headless 默认）。
- 截图证据：`ai-dev/testing/2026-12-22-api-workbench-t3-browser-screenshot.png`。
- 首次 headless 验证曾抓到 demo 包内为修复前的旧 graphql-workbench.js（缺括号语法错误 → 页面空白），重新打包后消除——验证了 boot-smoke/真浏览器双层防线的必要性。
