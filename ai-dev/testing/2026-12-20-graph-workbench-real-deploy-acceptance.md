# 图工作台真实容器 serve 验收（WI12 遗留 #2）— BLOCKED（环境）

- Date: 2026-12-20 · Status: blocked（并发会话在途编译缺陷阻断） · 关联：plan 2635 follow-up、双裁定共识（adjudicator A implement-now / B defer，折中=一次性真实容器验收）
- 预期：nop-quarkus-demo（H2 自包含，quarkus-web-orm-starter）加入 nop-code-web 依赖后启动，`GET /graph/index.html` 与 `/graph/workbench.mjs` 返回 200，画布资源真实容器 serve。

## 已执行

1. `nop-demo/nop-quarkus-demo/pom.xml` 增 `nop-code-web`（${project.version}，注释注明验收用途）——依赖方向正确，保留。
2. `./mvnw -pl nop-demo/nop-quarkus-demo -am package -DskipTests` → 失败于 **nop-code-service 编译**（非本变更引入）。

## 阻断签名（交由 fusion WI6 dead-surface 面的 owner 处理）

`nop-code/nop-code-service/src/main/java/io/nop/code/service/reconcile/DeadSurfaceBizModel.java:16-17`
在 **main 源码集** import `io.nop.devtools.recorder(.ledger)`，而 nop-code-service pom 中
`nop-devtools-recorder` 是 **test scope**（pom 注释明言 test scope 避免依赖环）——main→test
依赖必不编译。两条修复路线（owner 裁定）：(a) recorder 升 compile scope（需确认无环）；
(b) DeadSurface 面迁 test 源码集。修复后重跑本验收第 2 步即可（pom 依赖已就位）。

## 追加阻断 #2（2026-12-20，模型模板缺陷，交由当日实体模板变更 owner 处理）

scope 修复后（recorder 升 compile scope，install/打包全绿），demo 重新打包成功：
`quarkus-app/lib/main/io.github.entropy-cloud.nop-code-web-1.0.0-SNAPSHOT.jar` 内已确认
`META-INF/resources/graph/**` 资源在包。但应用启动仍失败——**全新 H2**（空工作目录）建表期报
`Duplicate column name "NOP_TENANT_ID"`（111 处 Caused by）。精确签名：失败语句为
`alter table NOP_AI_PROJECT add NOP_TENANT_ID VARCHAR(32) DEFAULT '0' NOT NULL`——建表 DDL
已含该列、租户迁移 alter 重复添加（nop-ai 模块租户列变更，当日并发会话在途面，与
deep-analysis 验收变更无关）。另注：demo 须在**非项目目录**启动（nop.resource.use-current-project-resources
会把 src/_vfs 注入 VFS 造成 duplicate-vfs-resource）。

## 复核口径（阻断解除后）

- `GET /graph/index.html` 200；`GET /graph/vendor/cytoscape.esm.min.mjs` 200。
- 结果写入本文件并改 Status: passed/blocked 解除。

## 复验结果（2026-12-26，passed）

- 前述两个阻断均已解除（并发会话修复 dead-surface scope 与 NOP_AI_PROJECT 租户迁移）。
- `./mvnw -pl nop-demo/nop-quarkus-demo -am package -DskipTests` exit 0（含 graph 静态资源入包确认）。
- 全新 H2 工作目录启动 `quarkus-run.jar`：`nop-quarkus-demo 2.0.0-SNAPSHOT ... started in 5.958s. Listening on: http://0.0.0.0:8080`（启动期日志残留 116 处 Duplicate column 为非致命的重复初始化告警，不影响服务）。
- 真实容器 curl 验收：`/graph/index.html` 200、`/graph/workbench.mjs` 200、`/graph/lib/data.js` 200、`/graph/vendor/cytoscape.esm.min.mjs` 200；index.html 内容与源文件一致。
- 结论：WI12/plan 2635 遗留"真实部署静态路径未验证"follow-up **闭环**。注意运行约束：须在非项目目录启动（否则 use-current-project-resources 注入 src/_vfs 造成 duplicate-vfs-resource）。
