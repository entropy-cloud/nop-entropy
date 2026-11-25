# nop-devtools-gateway 设计（Flux DevTools 网关）

> Owner doc：本文件为该模块的架构决策与使用契约唯一 owner（plan 2594 落地终态）。

## 定位

`nop-dev-tools/nop-devtools-gateway` 承载 nop-chaos-flux 前端调试内核（`window.__NOP_DEBUGGER_API__`）与 Java 平台之间 M0 冻结协议的服务端面。协议 canonical owner = flux 仓库 `packages/nop-debugger/protocol/`（JSON Schema v1 冻结）；本模块的 `src/test/resources/protocol/` 为快照镜像，协议变更必须回上游 M0 schema 并两端符合性用例同步。

## 边界与依赖

- 依赖：`nop-graphql-core`（`IWebSocketHandler`/`IWebSocketSession` 容器无关抽象）、`nop-core`（`JsonTool` 严格 JSON）、`nop-api-core`（auth SPI 消费面：`IUserContextExtractor` + `IActionAuthChecker`）。零 ORM、零 DB。
- 鉴权承载：attach 时经 `IUserContextExtractor` 提取 `IUserContext` 并随会话绑定；权限校验以 null eval-scope 的 `ISecurityContext` 包装（复用 ReplAccessGuard 模式）；extractor/checker 缺失一律 fail-closed 拒绝（"无鉴权不开放"红线）。
- WS 形态：每连接一 handler、runtime 共享静态单例（`DevToolsGatewayRuntime.installSingleton`）；出站统一 session 监视器互斥。端点适配器（宿主 WS 容器注册 `/<path>` 路由到 handler）随宿主集成后续 WI。

## 权限位矩阵（§9.2 语义）

| 权限位 | gate 面 |
|---|---|
| `devtools:debug` | session.attach、log.emit、intercept.register |
| `devtools:intercept-write` | intercept.resolve 的 modify / shortCircuit |
| `devtools:replay-others` | WI1 仅随会话登记（replay/capture 方法族后续 WI 挂接） |

## 拦截帧语义（WI1 裁决）

- `before:handler` 帧只读：resolve 仅接受 continue；modify/shortCircuit 显式拒绝（`nop.err.devtools.intercept-before-readonly`）。before 改参的会话级确认 + 审计随织入 successor WI（flux 设计 §9.3）。
- `timeoutMs` 超时未 resolve → 自动 continue + 出站 `intercept.degraded`（不阻塞业务）。
- 引擎触发面 `onServiceBoundary` 由服务边界织入层（successor WI）调用；WI1 由测试直驱端到端验证。
- JSON Patch 支持 replace/add/remove 最小子集；其余 op 显式 `nop.err.devtools.intercept-patch-invalid`。

## 方法承载现状

M0 九方法：session.attach/detach/heartbeat、log.emit、intercept.register/resolve 已实现；capture.upload / baseline.get/put 返回 `nop.err.devtools.method-not-implemented` 显式失败（后续 WI 归档/基线库落地时承接）。

## 配置

| 键 | 默认 | 语义 |
|---|---|---|
| `nop.devtools.gateway.enabled` | false | 开关门（默认不开放） |
| `nop.devtools.gateway.lease-ttl-ms` | 30000 | 会话租约 TTL；超期清扫 + forceDetach |
| `nop.devtools.gateway.log-capacity` | 1000 | 每会话 log 环形缓冲容量；超限丢弃最早并累计丢弃计数 |
| `nop.devtools.gateway.intercept-default-timeout-ms` | 3000 | 拦截帧默认超时 |
