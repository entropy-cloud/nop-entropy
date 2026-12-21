# API Workbench 真实容器验收（T2b/T3）— PENDING（环境稳定窗口）

- Date: 2026-12-22 · Status: pending（等共享树稳定窗口执行） · 关联：roadmap `ai-dev/backlog/api-workbench-roadmap.md` T2b/T3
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
