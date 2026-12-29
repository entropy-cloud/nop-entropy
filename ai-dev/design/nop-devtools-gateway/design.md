# nop-devtools-gateway 设计（Flux DevTools 网关）

> Owner doc：本文件为该模块的架构决策与使用契约唯一 owner（落地终态）。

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
| `devtools:replay-others` | 仅随会话登记（replay/capture 方法族后续 WI 挂接） |

## 拦截帧语义（裁决 + FT1.1 织入终态）

- `before:handler` 帧只读：resolve 仅接受 continue；modify/shortCircuit 显式拒绝（`nop.err.devtools.intercept-before-readonly`）。before 改参的会话级确认 + 审计随织入 successor WI（flux 设计 §9.3）。
- `timeoutMs` 超时未 resolve → 自动 continue + 出站 `intercept.degraded`（不阻塞业务）。
- **引擎触发面已织入（终态）**：`onServiceBoundary` 由 recorder 织入层在真实流量下调用——`before:handler` 帧由 `RecordingOperationInvoker`（graphql 操作起点，payload = 请求 variables）触发；`after:handler` 帧由 `RecordingGraphQLLogger` 两条完成路径（rpc/graphql）触发（payload = status/code/data 快照 Map，modify patch 落录制观测面）。裁决落录制条目 `intercepted` 标记；`MODIFIED`/`SHORT_CIRCUIT` 追加 `manual-intercept-applied` 条目。rpc 边界的 before:handler（带真实 args 的起点 hook）需 nop-graphql-core 加性起点 hook，不在 2603 范围内。
- **并发语义**：`pendingByEventId` 为 `ConcurrentHashMap`（并发服务边界触发/resolve 不串帧不丢失，Fix）；加性 `onServiceBoundaryDetailed` 返回 `BoundaryVerdict(outcome, degraded)`——超时/中断自动 continue 时 `degraded=true`，织入层据此不写 `intercepted`（如实语义）。
- JSON Patch 支持 replace/add/remove 最小子集；其余 op 显式 `nop.err.devtools.intercept-patch-invalid`。

## 方法承载现状（2026-12-04 更新：11/11 全部实现）

| 方法 | 状态 | 说明 |
|---|---|---|
| session.attach / detach / heartbeat | 已实现 | |
| log.emit | 已实现 | （环形缓冲 + 丢弃计数） |
| intercept.register / resolve | 已实现 | （拦截帧引擎） |
| capture.upload | **已实现** | base64 解码后落 VFS，mediaId = 内容 SHA-256（天然去重） |
| baseline.get / put | **已实现** | 经 VFS 读写，写入落 `nop.core.resource.dir-override-vfs` |
| correlate.spansQuery | **已实现** | 后端 span 关联表（按 interactionId 有界保留 + droppedSpanCount） |
| intercept.auditQuery | **已实现** | 拦截判定审计日志（有界环形 + droppedAuditCount） |
| record.resume | **已实现** | FT4.4（协议 v1.1，上游 schema 已扩展 17→18 方法）：断连宽限内录制恢复（GRACE→ACTIVE，条目连续，重绑发起 WS 会话） |

### VFS 承载纪律

所有模型与媒体文件一律经 VFS 解析，不落 classpath 源码树：

- **读**：`VirtualFileSystem.instance().getResource(path)` 解析（自动获得 delta 覆盖与外部覆盖目录优先）。
- **写**：落 VFS Base 层最高优先级覆盖目录 `nop.core.resource.dir-override-vfs`；未配置时
  `nop.err.devtools.store-disabled` 显式失败（不静默写源码树）。
- **强类型模型**：`devtools-baseline` 模型类型由 `DevToolsModelInitializer` 注册到
  `ResourceComponentManager`（xdef = `_vfs/nop/schema/devtools/baseline.xdef`），需要 xdef 校验与
  缓存/delta 定制的调用方走 `loadComponentModel(path)`；`baseline.get/put` 的默认路径直接读写
  契约 JSON，保持与原样写入同构。
- **目录**：`/nop/devtools/baseline/{escaped-key}.devtools-baseline.json`、
  `/nop/devtools/media/{sha256}.{ext}`。key 与文件名段经 `escapeKey` 转义（仅放行字母数字与
  `-`），杜绝 `..` 路径穿越。

### 窄 SPI 与能力协商（Phase 2 补齐）

- `IRecordingGatewaySpi`：`start`/`mark`/`status`/`stop`/`resume`（FT4.4）/`export`/`abort`/`appendClientEntries`（FT4.2/4.3：capture.upload kind=session 前端条目上行合并，bytes=base64(JSON entries)，按发起 WS 会话解析活跃录制会话，条目 `source=frontend` + 会话内单调 serverSeq，归属 fail-closed）/`onSessionEnded`。
- **断连宽限（FT4.4，落地）**：detach 后录制会话经 recorder 侧宽限（`nop.devtools.recorder.detach-grace-ms`，默认 15s，0=关闭保持既有立即中止）转 GRACE；宽限内 `record.resume` 恢复（条目连续 + 重绑 WS 会话）；到期 recorder 定时器经 `DevToolsGatewayRuntime.expireDetachedSession` 反向通知——摘除 WS 会话并推送 `session.forceDetach(grace-expired)`。
  未装配时 `record.*` 一律 `nop.err.devtools.method-not-implemented`——禁止静默成功。
- `ICaptureMediaStoreSpi`：录制侧媒体归档（`kind="session"` 等），未装配时显式失败。
- **能力协商**：`session.attach` 响应含 `capabilities`；仅在装配录制 SPI **且**会话实际持有
  `devtools:record` 时回显 `recording.v1`，否则空列表（不声称支持）。
- **权限位**：新增 `devtools:record`（录制控制面）与 `devtools:record:cross-user`（跨用户查看/导出）。
- **连接终结回调**：`detach` 与租约超期两条路径都回调 `onSessionEnded(sessionId, reason)`，
  实现侧据此中止孤儿录制会话；SPI 抛错不影响会话清理（录制故障绝不中断业务）。

### 开发态 CORS（Phase 2 补齐）

`DevToolsCorsFilter`（容器无关 `IHttpServerFilter`），全仓此前无任何 CORS 设施，本过滤器即唯一来源：

- 双开关：`nop.devtools.cors.enabled`（默认 false）+ `nop.devtools.cors.allowed-origins`（逗号分隔白名单）。
- `order()` = `NORMAL_PRIORITY - 50`，紧跟 `AuthHttpServerFilter`（`NORMAL_PRIORITY - 100`）。
- Origin 精确命中白名单才回显，**不支持 `*`**，永不与 credentials 组合放开；`OPTIONS` 预检直接 204。
- `Access-Control-Allow-Headers` 放行 `traceparent,nop-id,nop-record-session,nop-interaction-id,nop-client-seq`；
  `Access-Control-Expose-Headers` 设为 `traceparent,nop-server-seq`；`nop-id` 由浏览器生成并已知，不以响应头回传。

当前 `DevToolsCorsFilter` 的 expose 列表仍含 `nop-id`，属已知实现偏差，不得作为客户端依赖；修复与验收见 [R1.1](../../backlog/fullstack-trace-recorder-completion-roadmap.md)。

### 宿主端点

`/ws/devtools-gateway` 由宿主模块提供薄壳，复用各自既有 jakarta WS 机制：

- Spring：`nop-spring-web-starter` `DevToolsGatewayWebSocketEndpoint`，
  `@ConditionalOnProperty("nop.devtools.gateway.enabled"=true)`。
- Quarkus：`nop-quarkus-web` 同名端点，容器扫描态恒注册，`onOpen` 内 runtime 为 null 即关闭。

网关核心（`nop-devtools-gateway`）保持**零容器依赖**：端点只做 `IWebSocketSession` 适配与
生命周期转发，业务全在 `DevToolsGatewayHandler`。

## 配置

| 键 | 默认 | 语义 |
|---|---|---|
| `nop.devtools.gateway.enabled` | false | 开关门（默认不开放） |
| `nop.devtools.gateway.lease-ttl-ms` | 30000 | 会话租约 TTL；超期清扫 + forceDetach |
| `nop.devtools.gateway.log-capacity` | 1000 | 每会话 log 环形缓冲容量；超限丢弃最早并累计丢弃计数 |
| `nop.devtools.gateway.intercept-default-timeout-ms` | 3000 | 拦截帧默认超时 |

## 装配与生命周期（2026-12-04 修复项）

- **初始化顺序**：`DevToolsGatewayConfig.order()` = `INITIALIZER_PRIORITY_IOC + 1`。此前为 `0`，
  早于 IoC 容器初始化，导致 `BeanContainer.isInitialized()` 恒 false、鉴权器恒 null、
  `session.attach` 永远 `ERR_DEVTOOLS_NO_AUTH`。
- **租约清扫**：`DevToolsSessionManager` 持有守护线程定时器（周期 = TTL/4，下限 100ms）；
  **所有摘除路径**（惰性 attach/require 与定时器）统一经 `sweepExpiredAndNotify()`，把本次
  实际摘除的会话列表交给 runtime 推送 `session.forceDetach`。此前惰性清扫只摘除不通知，
  宽限到期的回调会丢失。
- **协议快照**：`src/main/resources/protocol/*.schema.json` 为运行期加载源（此前仅存在于
  `src/test/resources`，宿主运行期必抛 NPE）；`src/test/resources` 保留同一份快照供符合性测试，
  两者与 nop-chaos-flux 上游 canonical 逐文件一致。
