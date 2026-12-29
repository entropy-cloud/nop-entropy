# 全栈语义级录制与分层回放测试包设计

**范围**：新增桥接模块 `nop-devtools-recorder`（落位 `nop-dev-tools` 子目录）、`nop-dev-tools/nop-devtools-gateway`、`nop-autotest/nop-autotest-core`、`nop-network/nop-http/nop-http-api`、`nop-network/nop-rpc/nop-rpc-api`、`nop-service-framework/nop-graphql/nop-graphql-core`、`nop-service-framework/nop-biz`、`nop-persistence/nop-orm`、`nop-persistence/nop-dao`；以及跨仓协同面 `nop-chaos-flux`（`packages/nop-debugger`、`packages/flux-test-server`）
**状态**：active。当前实现与验证状态见 `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md`；本文件只描述目标架构与契约，不声明端到端闭环已完成。

> 本档为规范性文档：只描述当前有效目标架构与使用契约；变更历史见 git 与 AI 开发记录区的时效性文档。既有子系统契约以各自 canonical owner 为准，本档只链接不复制。

---

## 一、设计结论与愿景

### 1.1 产品定位

全栈语义级录制与分层回放（Full-Stack Semantic Recording & Replay）面向开发、测试与 AI 排障场景：人工在浏览器界面中开启录制、正常执行业务操作，系统通过贯穿前后端的因果标识同步采集**前端语义动作与状态检查点**、**结构化 API 请求/响应**、**事务提交级 ORM 读集/写集与旁路 SQL 轨迹**，最终导出一个自包含、已脱敏、可版本化的 **Recording Bundle（全栈录制测试包）**。

本能力依托 Nop 平台与 `nop-chaos-flux` 共同具备的**全栈白盒元数据优势**（前端 Action/Scope 树 + 统一 `ApiRequest`/`ApiResponse` 契约 + 后端 `IEntityModel` 主外键模型），在**语义层**而非**字节流/DOM 坐标层**完成录制与回放。

### 1.2 核心架构裁决

1. **交互录制入口在页面内 `nop-debugger`，不在 `flux-test` CLI**：浏览器内的 `@nop-chaos/nop-debugger` 负责白盒录制与控制面发起，通过 `nop-devtools-gateway` WebSocket 协调后端录制生命周期；`flux-test` CLI 作为回放消费者与可视化报告载体，不承担交互录制职责。
2. **一次录制，产出三层解耦、同一因果图关联的测试包**：测试包内层直接复用 `DevSession`（前端）、`FixtureBundle` + `AutoTest` 匹配规范（后端）与统一 `causality.json`（因果图），支持纯前端回放、纯后端 H2 确定性回放、全栈 E2E 联调与 AI 诊断四模消费，拒绝“只能黑盒全栈重放”的紧耦合包。
3. **保持 `nop-devtools-gateway` 零 ORM / 零 DB 红线**：录制引擎不合入 `nop-devtools-gateway`，而是落位独立模块 `nop-devtools-recorder`（归属 `nop-dev-tools` 模块组），经可选 SPI 向网关注册 `record.*` 能力；未装配录制模块时网关仍保持轻量纯协议形态。
4. **严格按 `IContext` 隔离多会话录制**：后端录制以请求携带的 `nop-record-session` 路由至独立 `LiveRecordingSession` 实例，放弃 JVM 全局单会话锁与静态 `AutoTestVars`，确保同进程内正常业务、定时任务与其他录制会话互不串扰且零额外开销。
5. **以「四级因果键 + 双单调逻辑序 + 血缘 DAG」建模因果，不依赖物理时间戳排序**：通过 `recordingSessionId` → `interactionId` → `requestId`（`nop-id`） → `traceId`（W3C `traceparent`）/`spanId` 与前后端单调序号（`clientSeq`/`serverSeq`）精确对齐异步、并发与跨服务调用。
6. **事务提交感知录制 + 诚实盲区声明**：ORM 写集按有效 `querySpace` 绑定具体 `ITransaction` 监听器（含 `onAfterCompletion` 与 `onClose` 兜底清理），仅在提交后晋升为期望落库变更，回滚或提交前置失败不污染期望表；绕过 ORM 的裸 JDBC/`sql-lib` 与外部 IO 通过 `IDaoMetrics` 等旁路记录并显式写入 `captureGaps`，绝不静默产出假绿测试包。
7. **录制期全保真原始值，导出期离线血缘变量化，回放期私有作用域动态提取**：放弃运行时按值反查全局 `HashMap` 的替换机制；导出阶段基于列元数据与因果先后关系做有向血缘替换，回放阶段经会话私有提取器与 `IEvalScope` 动态回填，覆盖字符串与数字主键并防泛值误替。

### 1.3 成功判据

- 人工在界面完成一条含多步骤读写（如新增→修改→查询→提交）的业务流程后，一键导出的测试包**无需手改夹具与请求文件**，即可在独立 H2 环境下通过后端确定性回放，并在无后端环境下通过前端 `replaySession` 回放。
- 同进程并发运行定时任务或其他用户请求时，录制包内**零串入**非本录制会话的 API 帧或数据库行。
- 业务请求触发事务回滚或 `beforeCommit` 失败时，未提交写入**不进入** `expected/tables/`，但对应的 API 失败帧与回滚标记保留在因果图中用于排障。
- 所有未覆盖盲区（裸 SQL 写、查询/业务缓存命中、外部 HTTP/MQ、无主键实体、不完整前置快照）均在 `manifest.json5` 的 `captureGaps` 中结构化显式报告。

### 1.4 显式 Non-Goals

- **不做生产流量全量盲录或旁路流量回放平台**（如 Keploy/AREX 的生产影子流量定位）；本功能默认关闭，仅面向受权开发、测试与受控排障环境。
- **不做黑盒 DOM/CSS 坐标录制或 rrweb 级像素录像**；前端回放以 Flux Action Schema 与 Scope Checkpoint 为准。
- **不做跨数据库方言的 JDBC 协议桩 Mock**；后端回放依托 `FixtureBundle` + ORM 模型在 H2（或同方言测试库）重建真实表状态，沿用 `docs-for-ai/03-runbooks/fixture-bundle.md` 的同方言边界。
- **不自动重建外部系统副作用**（第三方 HTTP、MQ 消费、分布式定时任务、对象存储）；外部 IO 在核心契约中先做可观测边界登记，stub 化作为独立扩展点预留。
- **不取代模块级单元测试**：录制包定位为业务流程回归夹具与可复现工单，不是低层算法的唯一测试形式。

---

## 二、系统分层与模块边界

### 2.1 全栈拓扑架构

```mermaid
flowchart TB
    subgraph Browser["浏览器 (nop-chaos-flux)"]
        UI["Flux 业务界面 / 设计器"]
        DBG["@nop-chaos/nop-debugger\n(Recorder / DevSession / Redaction)"]
        ENV["decorateDebuggerEnv\n(注入因果 Header)"]
        GWC["GatewayClient (WS)"]
        UI --> DBG
        UI --> ENV
        DBG <--> GWC
    end

    subgraph GatewayHost["Nop 宿主 Web 层 (Spring / Quarkus)"]
        WS["/ws/devtools-gateway\n(Host WS 适配器)"]
        HTTPF["IHttpServerFilter 链\nContextHttpServerFilter -> AuthHttpServerFilter -> RecordingHttpServerFilter"]
    end

    subgraph DevTools["nop-dev-tools"]
        GW["nop-devtools-gateway\n(纯协议 + 鉴权 + 零 ORM/DB)"]
        SPI["IRecordingGatewaySpi / ICaptureMediaStoreSpi\n(可选 SPI)"]
        REC["nop-devtools-recorder\n(会话管理 / 事务缓冲 / 血缘引擎 / 打包与回放器)"]
        GW --> SPI
        SPI -.-> REC
    end

    subgraph Runtime["Nop 执行与持久化内核"]
        GQL["GraphQLWebService (多 IGraphQLLogger 扇出)\n+ nopGraphQLOperationInvoker\n(RecordingOperationInvoker + InterceptFrameEngine)"]
        ORM["IOrmSessionFactory\n(ContextScopedOrmRecordingHook)"]
        TXN["ITransactionTemplate / ITransactionListener"]
        DAO["IDaoMetrics 包装器\n(SQL/批处理/盲区旁路)"]
        AT["nop-autotest-core\n(FixtureBundle / nop-match)"]
    end

    GWC <== "WS 控制面: record.* + capture.upload" ==> WS
    WS --> GW
    ENV == "HTTP 业务面: /graphql, /r/*, /p/*, /px/*" ==> HTTPF
    HTTPF --> GQL
    GQL --> ORM
    ORM --> TXN
    ORM --> DAO
    GQL -. "语义操作帧 + 响应信封" .-> REC
    ORM -. "Read-Set / Pending Write-Set" .-> REC
    TXN -. "COMMIT / ROLLBACK / CLOSE 信号" .-> REC
    DAO -. "SQL 轨迹 / captureGaps" .-> REC
    REC --> AT
```

### 2.2 模块边界与依赖方向

| 模块 | 职责边界 | 允许依赖 | 明确禁止 |
|---|---|---|---|
| `nop-chaos-flux/packages/nop-debugger` | 页面内录制开关 UI、有序 `envFrames` 与 `DevSession` 采集、请求因果 Header 注入、WS 控制面 `record.*` 调用、前端脱敏与三层包前端装配 | `flux-core`、`flux-runtime`、冻结协议定义 | 直接访问后端 DB/ORM 语义；直接引入浏览器原生未封装 `fetch`（遵守 `renderer-env` 约束） |
| `nop-chaos-flux/packages/flux-test-server` | 离线消费测试包：运行生成的语义脚本、在报告视图中渲染因果图与前后端关联轨迹 | `flux-test-driver`、CDP | 充当人工交互式录制入口 |
| `nop-dev-tools/nop-devtools-gateway` | 承载冻结 WS 协议分发、鉴权、会话租约、拦截帧、媒体上传接口；通过可选 SPI 转发 `record.*` 与 `capture.upload` | `nop-graphql-core`、`nop-core`、`nop-api-core` | **禁止依赖 `nop-orm`、`nop-dao`、`nop-autotest-core`**（坚守零 ORM/DB 红线，见 `ai-dev/design/nop-devtools-gateway/design.md`） |
| `nop-devtools-recorder`（新增，落位 `nop-dev-tools` 子目录） | 实现 `IRecordingGatewaySpi`、`ICaptureMediaStoreSpi`、`IRecordingSessionManager`、`RecordingHttpServerFilter`、`RecordingOperationInvoker`、`RecordingGraphQLLogger`、`ContextScopedOrmRecordingHook`、`RecordingDaoMetricsWrapper`、`RecordingVarCollector`、离线血缘变量化引擎与 Recording Bundle 导出/回放器 | `nop-devtools-gateway`、`nop-graphql-core`、`nop-biz`、`nop-orm`、`nop-dao`、`nop-autotest-core`、`nop-match` | 不修改 `nop-autotest-core` 既有 CHECKING 模式路径；不引入外部代理进程或字节码 Agent（遵守 `ai-dev/design/self-contained-design.md`） |
| `nop-autotest/nop-autotest-core` | 提供 `FixtureBundleExporter/Importer/Validator/SensitiveRules`、`AutoTestMatchChecker` 等可复用基础能力 | 既有依赖不变 | 不反向依赖 `nop-devtools-*` 或 Web/HTTP 层 |

### 2.3 核心接口命名契约

所有新增核心接口按操作对象显式限定，避免泛化命名冲突：

- `IRecordingGatewaySpi`（归属 `nop-devtools-gateway`）：网关向录制引擎委派 `record.*` RPC 以及下发 WS 会话断开/超时清理通知的窄 SPI。
- `ICaptureMediaStoreSpi`（归属 `nop-devtools-gateway`）：网关承接 `capture.upload`（含 `kind="session"` 前端录制包上传）的存储 SPI，默认可由录制模块或本地临时存储实现。
- `IRecordingSessionManager`（归属 `nop-devtools-recorder`）：管理并发活跃的 `LiveRecordingSession` 生命周期（`openSession` / `markCheckpoint` / `stopSession` / `abortSession` / `getSessionStatus` / `exportBundle`）。
- `IRecordingOrmCollector`（归属 `nop-devtools-recorder`）：挂载于 `IOrmSessionFactory` 的上下文隔离 + 事务感知实体收集器。
- `IRecordingLineageResolver`（归属 `nop-devtools-recorder`）：导出期离线血缘变量化求解器。
- `IRecordingBundleExporter` / `IRecordingBundlePlayer`（归属 `nop-devtools-recorder`）：测试包序列化、校验与后端确定性回放驱动。

---

## 三、因果链条与上下文传播模型

### 3.1 四级因果标识体系

| 层级 | 标识名 | 生成方 | 生命周期 | 语义作用 |
|---|---|---|---|---|
| L1 会话级 | `recordingSessionId` | 后端 `record.start` 签发（如 `rec_<uuid>`） | 一次人工“开始录制→停止录制”窗口 | 后端所有监听点唯一路由与隔离键；未携带或未命中活跃会话的流量零录制 |
| L2 交互级 | `interactionId` | 前端 `nop-debugger` | 单次用户交互（一次点击/回车/表单提交触发的 Action 树） | 将一次交互引发的多个并发 API 请求聚合成因果子树 |
| L3 请求级 | `requestId` | 前端 `decorateDebuggerEnv`（映射至 `requestInstanceId`） | 单次 `env.fetcher` HTTP 调用 | 1:1 绑定前端 `SessionEnvFrame`、后端 GraphQL/REST 操作帧与该请求内的 DB 事务/读写 |
| L4 链路/跨度级 | `traceId` + `spanId` + `parentSpanId` | 前端生成或后端 `ContextHttpServerFilter` 兜底生成 `traceId`；每次服务入口/RPC/异步派生生成新 `spanId` | 跨进程 RPC（`/px/*`）与异步任务扇出 | 串联 GraphQL 批处理多操作、微服务下游调用与异步回调 |

> **关系约束**：单个 `recordingSessionId` 包含多个 `interactionId`；单个 `interactionId` 可并行或串行触发多个 `requestId`；一个 `POST /graphql`（含批量/多 root field）共享同一 HTTP `requestId`，内部每个顶层 GraphQL operation 分配子 `spanId`（`parentSpanId = requestId`）。

### 3.2 HTTP Header 命名与写回时机契约

遵循 `ApiConstants`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConstants.java`）小写 `nop-*` 约定，不引入 `x-nop-*` 异构前缀：

| Header 名 | 方向 | 归属 | 写回时机与语义 |
|---|---|---|---|
| `traceparent` | 请求 & 响应 | `ApiConstants.HEADER_TRACEPARENT`（W3C Trace Context） | 分布式链路 `traceId`/`spanId`；请求缺失时由 trace 门面生成，`ContextHttpServerFilter` **必须在调用 `next.get()` 之前**把当前 `traceparent` 写入响应头 |
| `nop-id` | 仅请求 | 既有 `ApiConstants.HEADER_ID` | 浏览器为每次请求生成的 `requestInstanceId`（请求级 `requestId`）；后端读取并记入 span/日志。它是请求标识的唯一权威来源，不靠响应回传；不得用 `nop-server-seq`/入口序号代替 requestId |
| `nop-record-session` | 仅录制态请求 | 新增 | 当前活跃 `recordingSessionId`；仅当浏览器处于录制激活态且网关会话已验证后由前端注入 |
| `nop-interaction-id` | 仅录制态请求 | 新增 | 当前前端 `interactionId` |
| `nop-client-seq` | 仅录制态请求 | 新增 | 前端单调递增逻辑序号（正整数，随 `recordingSessionId` 从 1 递增） |
| `nop-server-seq` | 仅录制态响应 | 新增 | 后端单调序号：**严禁在 `IHttpServerFilter` 异步完成回调中写入**（Servlet `filterChain.doFilter` 返回与 Vert.x `addEndHandler` 触发时响应已提交，写入将被丢弃或报错）。对 `/graphql` 在 `RecordingGraphQLLogger.onGraphQLExecute` 中经 `context.getServiceContext().setResponseHeader("nop-server-seq", ...)` 写入；对 `/r/*`、`/p/*`、`/px/*` 在 `RecordingGraphQLLogger.onRpcExecute` 中于 `result != null` 时写入 `result.setHeader("nop-server-seq", ...)`，于异常分支（`result == null`）在 `engine.buildRpcResponse` 拷贝上下文响应头前写入 `context.getServiceContext().setResponseHeader("nop-server-seq", ...)`；对 `http-raw` 端点在 `RecordingHttpServerFilter` 调用 `next.get()` 之前写入入口序 `enterServerSeq` |

**跨域（CORS）契约**：在浏览器与 Nop 后端跨域部署（如前端开发服务器对接独立后端端口）时，后端 CORS 配置必须同时满足：
- `Access-Control-Allow-Headers` 允许请求头：`traceparent`、`nop-id`、`nop-record-session`、`nop-interaction-id`、`nop-client-seq`；
- `Access-Control-Expose-Headers` 暴露响应头：`traceparent`、`nop-server-seq`（否则浏览器 JS 无法读取后端生成的 trace 上下文与 `nop-server-seq` 完成因果对齐）。`nop-id` 由浏览器生成并已知，不以响应头回传。

**已知实现偏差**：`DevToolsCorsFilter` 的 `Access-Control-Expose-Headers` 当前仍包含 `nop-id`，`RecordingHttpServerFilter` 也仍把入口序写成响应 `nop-id`；二者都不符合上述契约，不能作为客户端依赖，修复与验收见 [R1.1](../backlog/fullstack-trace-recorder-completion-roadmap.md)。

### 3.3 双时钟与因果保序规则

禁止仅依据前后端 `System.currentTimeMillis()` / `Date.now()` 合并排序。合并排序规则如下：

1. **后端执行总序**：每个 `LiveRecordingSession` 持有单调递增 `AtomicLong serverSeq`，对「请求进入、操作开始、事务提交/回滚、操作完成」分配严格全序序号。
2. **前端动作总序**：前端录制器为每个 `SessionInputEvent` 与每次 `fetcher` 发起分配严格递增 `clientSeq`，并记录发起时刻前端已知的最新 `lastCompletedServerSeq`（Lamport 逻辑前置屏障）。
3. **重放因果 DAG 推导（导出期）**：
   - **显式数据依赖边（强约束）**：若请求 B 的入参或头引用了请求 A 产出的血缘变量（见第六章），建立强制有向边 `A -> B`。
   - **显式写-读/写-写表锁边（强约束）**：若请求 B 读取或修改了请求 A 已提交写入的同一实体主键行，且 `A.commitServerSeq < B.enterServerSeq`，建立有向边 `A -> B`。
   - **逻辑屏障边（弱约束）**：若 `B.lastCompletedServerSeq >= A.completeServerSeq`，建立先后偏好边 `A ~> B`。
   - **无边并发组**：彼此无强/弱依赖边的只读查询（例如页面初始化并行加载字典与列表），在因果图中标记为同组并行节点，后端回放时按 `clientSeq` 确定性串行化，不因原始网络抖动导致回放顺序敏感。

### 3.4 必须闭合的平台链路传播前提

实现全栈录制前，必须修补以下已识别的既有上下文传播断层（以代码实际行为为准）：

1. **`ContextHttpServerFilter`（`nop-network/nop-http/nop-http-api/.../ContextHttpServerFilter.java`）**：
   - 将解析或生成的 trace 上下文在调用 `next.get()` **之前**通过响应头 `traceparent` 写回；
   - 修复异步请求下 MDC 在同步 `finally` 过早清除的问题，改为在异步上下文边界恢复/清理，避免异步日志与录制轨迹丢失 `traceId`。
2. **`ContextBinder`（`nop-network/nop-rpc/nop-rpc-api/.../ContextBinder.java`）**：
   - `initContext` 补齐 `ApiHeaders.getTrace(request)` → `context.setTraceId(...)` 复制（与 `ClientContextRpcServiceInterceptor` 出站行为对称），并修正 `ApiHeaders.getTrace(ApiMessage, String)` 冗余参数问题。
3. **`nop-http` 客户端与 RPC 传播白名单**：
   - 启用录制模块时，将 `nop-record-session`、`nop-interaction-id` 纳入 `IContext.propagateRpcHeaders` 传播集合（当且仅当请求来自有效活跃会话），并在 `nop-http` 客户端出站拦截点透传 W3C `traceparent` 与上述录制头。
4. **线程与异步延续传播**：
   - `ContextProvider.propagateContext(target, source, copyRpcHeaders)` 必须显式传递录制属性槽（`recordingSessionId`、`interactionId`、`requestId`、`parentSpanId`）；任何在后端新开线程执行业务的代码须经 `ContextProvider.thenOnContext` / `IContext.executeWithContext` 延续上下文；未继承上下文的孤立后台线程天然不落入录制范围。
5. **CORS 头放行与暴露**：
   - 当 `nop.devtools.recorder.enabled=true` 时，开发态 CORS 过滤器须按 §3.2 放行请求头并暴露响应头（含 W3C `traceparent`），避免预检失败或前端读不到 trace 上下文与 `nop-server-seq`。

---

## 四、控制面协议扩展与会话生命周期

### 4.1 协议演进原则与网关前置增强

`nop-chaos-flux/packages/nop-debugger/protocol/` 是 DevTools WS 协议的 canonical owner，`nop-devtools-gateway/src/test/resources/protocol/` 为同步镜像。两者及 `nop-devtools-gateway` 实现上存在以下前置工作，必须与录制控制面一并闭合：

1. **上游协议快照对齐**：先将 `nop-devtools-gateway` 的协议镜像同步至上游最新全量方法集（含 `intercept.auditQuery`、`correlate.spansQuery` 等已定义方法），再在上游 `packages/nop-debugger/protocol/` 中以加性扩展方式注册 `record.*` 方法族并同步镜像与符合性用例。
2. **`session.attach` 能力协商补齐**：改造 `DevToolsGatewayHandler.attach()` 以读取请求 `params.capabilities`，并在响应中返回 `capabilities` 与 `heartbeatIntervalMs`（对齐 `methods.schema.json` 的 `sessionAttachResult` 契约）。客户端声明 `"recording.v1"`，服务端仅在已装配 `IRecordingGatewaySpi` 且当前会话具备 `devtools:record` 权限时回显 `"recording.v1"`。
3. **权限注册表扩展**：在 `DevToolsPermissions` 已知权限集合中注册 `devtools:record` 与 `devtools:record:cross-user`，使 fail-closed 权限校验正确识别录制权限位。
4. **`capture.upload` 落地**：在 `nop-devtools-gateway` 中引入可选 `ICaptureMediaStoreSpi`，实现 `capture.upload`（至少承接 `kind="session"` 的前端 `DevSession` 与差量 JSON 上传），消除 `ERR_DEVTOOLS_METHOD_NOT_IMPLEMENTED`。
5. **宿主 WS 端点与断连生命周期回调**：在 Spring/Quarkus 宿主注册 `/ws/devtools-gateway` 端点，并在 `DevToolsGatewayRuntime` / `DevToolsGatewayHandler` 上增加可配置的断连重连宽限窗口与 `onSessionEnded(wsSessionId, reason)` 回调通知 `IRecordingGatewaySpi`。

### 4.2 `record.*` 控制面方法契约

| 方法 / 事件 | 方向 | 权限位 | 核心请求载荷 | 核心响应 / 载荷 |
|---|---|---|---|---|
| `record.start` | Client → Server | `devtools:record` | `{ label?, captureMode: "semantic"\|"semantic+sql", maxDurationMs?, maxApiCalls?, maxEntityRows?, redactProfile? }` | `{ recordingSessionId, serverEpochMs, activeCaps, effectiveLimits }` |
| `record.mark` | Client → Server | `devtools:record` | `{ recordingSessionId, tag, interactionId?, clientSeq, note? }` | `{ serverSeq, ok: true }` |
| `record.status` | Client → Server | `devtools:record` | `{ recordingSessionId }` | `{ state, elapsedMs, apiCallCount, committedEntityCount, captureGapCount, memoryBytes, degradedReasons[] }` |
| `record.stop` | Client → Server | `devtools:record` | `{ recordingSessionId, clientEndSeq, frontendSummary? }` | `{ recordingSessionId, state: "SEALED", summary, captureGaps[], redactionSummary }` |
| `record.export` | Client → Server | `devtools:record` | `{ recordingSessionId, format: "bundle-zip-base64"\|"bundle-dir-ref", includeFrontendSession?, frontendSessionRef?, baseTableHints? }` | `{ bundleId, sha256, encoding, payloadOrDownloadUrl, manifest }` |
| `record.abort` | Client → Server | `devtools:record` | `{ recordingSessionId, reason? }` | `{ ok: true }` |
| `record.event` | Server → Client | — | — | `{ recordingSessionId, kind: "limit-warning"\|"gap-detected"\|"auto-stopped"\|"export-progress", detail }` |

> **前端大载荷上传协同**：当客户端希望由服务端统一合成并归档完整三层包时，先通过 `capture.upload`（`kind: "session"`，`encoding: "base64"`，经 `ICaptureMediaStoreSpi` 落地）上传脱敏后的 `DevSession` 与可选 `schema-deltas`，获得 `mediaId` 后作为 `frontendSessionRef` 传给 `record.export`；也可以由客户端仅从 `record.export` 拉取后端子包后在浏览器端合成并触发本地下载。两种装配模式产出**完全同构**的测试包目录结构。

### 4.3 录制时序与状态机

```mermaid
sequenceDiagram
    participant U as 人工操作者
    participant DBG as nop-debugger (浏览器)
    participant GW as nop-devtools-gateway (WS)
    participant REC as nop-devtools-recorder
    participant API as GraphQL/REST + ORM

    U->>DBG: 点击「开始录制」
    DBG->>GW: record.start {captureMode, limits}
    GW->>REC: openSession(userCtx, options)
    REC-->>GW: {recordingSessionId}
    GW-->>DBG: {recordingSessionId}
    DBG->>DBG: startRecording() + 启用因果 Header 注入

    loop 业务操作
        U->>DBG: 表单输入 / 点击提交 (interactionId, clientSeq)
        DBG->>API: POST /r/Order__save [nop-record-session, nop-id, traceparent, nop-interaction-id, nop-client-seq]
        API->>REC: 记录 API 帧 + Read-Set + 事务缓冲 Write-Set
        API-->>DBG: ApiResponse [traceparent, nop-server-seq]
        DBG->>DBG: 记录有序 envFrame + Checkpoint
    end

    U->>DBG: 点击「停止并导出」
    DBG->>DBG: stopRecording() -> DevSession (已脱敏)
    DBG->>GW: record.stop {recordingSessionId, clientEndSeq}
    REC->>REC: 封存会话、等待在途请求收敛、运行离线血缘分析
    GW-->>DBG: {state: "SEALED", summary, captureGaps}
    DBG->>GW: capture.upload(kind="session", DevSession)
    DBG->>GW: record.export {recordingSessionId, frontendSessionRef}
    REC-->>GW: 统一 RecordingBundle (manifest + causality + frontend + backend)
    GW-->>DBG: 返回下载句柄 / base64 包
```

```mermaid
stateDiagram-v2
    [*] --> ACTIVE : record.start
    ACTIVE --> DRAINING : record.stop / 超时上限 / 配额触发
    DRAINING --> SEALED : 在途请求完成或 drainTimeout 到期
    SEALED --> EXPORTED : record.export 完成
    ACTIVE --> ABORTED : record.abort / WS 断连超宽限期 / 租约超期
    DRAINING --> ABORTED : record.abort
    SEALED --> EXPIRED : 归档保留 TTL 到期自动回收
    EXPORTED --> EXPIRED : 归档保留 TTL 到期自动回收
    ABORTED --> [*]
    EXPIRED --> [*]
```

### 4.4 租约与孤儿会话回收契约

- 每个 `LiveRecordingSession` 绑定发起它的 `DevToolsSession`（WS 会话）及 `userId`。
- 依托 `nop-devtools-gateway` 扩展的断连宽限窗口（默认 15s，允许前端页面短暂网络抖动重连绑定同 `sessionId`）与租约超时清扫：当 WS 断连超过宽限期或触发 `session.forceDetach` 时，网关通过 `IRecordingGatewaySpi.onSessionEnded(...)` 通知录制管理器，将该 WS 会话下仍处于 `ACTIVE` 的录制会话自动转入 `ABORTED` 并释放内存缓冲，防止浏览器异常关闭导致后端长期泄漏录制状态。
- 在 `DRAINING` 状态下，新到达的携带该 `recordingSessionId` 的 HTTP 请求不再被录制（避免停止后残余轮询污染尾部），但允许已经进入的在途请求在 `drainTimeoutMs`（默认 5000ms）内完成提交并落盘；超时未结束的在途请求在 `causality.json` 中标记 `status: "incomplete-on-stop"` 并记入 `captureGaps`。

---

## 五、上下文隔离的后端录制引擎

### 5.1 多会话并发隔离与零开销快速路径

- `IRecordingSessionManager` 内部以 `ConcurrentHashMap<String, LiveRecordingSession>` 持有活跃会话，并通过 `AtomicInteger activeSessionCount` 维护快速短路开关。
- **零开销热路径**：当 `activeSessionCount == 0` 时，HTTP Filter、Operation Invoker、GraphQL Logger、ORM Collector 与 DAO Metrics 包装器仅做一次无锁整型读即直接透传；即使存在活跃录制会话，普通未带有效 `nop-record-session` 头的业务请求也只在 `IContext` 属性查找时即刻返回，不分配任何录制缓冲对象。
- **身份归属校验（防越权劫持录制）**：`RecordingHttpServerFilter` 收到 `nop-record-session` 时，必须校验目标 `LiveRecordingSession` 处于 `ACTIVE` 状态，且当前 HTTP 请求的认证用户 `userId` 与该录制会话的创建者 `ownerUserId` 一致（除非会话显式持有 `devtools:record:cross-user` 权限位，默认不允许）。校验不通过时静默忽略录制头（不阻断正常业务，也不暴露其他用户会话存在性）。

### 5.2 API 边界织入与拦截帧协同

后端 API 录制按三层真实扩展点分工协同，覆盖 `/graphql`、`/r/{op}`、`/p/{query}`、`/px/{svc}/{method}` 及非 GraphQL HTTP 端点，且容器无关（Spring 与 Quarkus 共用）：

1. **HTTP 边界层（`RecordingHttpServerFilter`，实现 `IHttpServerFilter`）**：
   - 执行序位于 `ContextHttpServerFilter` 之后、`AuthHttpServerFilter` 之后（确保已解析真实 `userId`/`tenantId`）。
   - 解析 `nop-record-session`、`nop-interaction-id`、`nop-id`、`nop-client-seq`，完成会话活跃性与归属校验后写入 `IContext` 录制槽位（`RecordingContextSlot`）。
   - 在调用 `next.get()` **之前**将 `http-raw` 场景的入口 `nop-server-seq` 写入响应头，避免响应提交后无法设置响应头；`nop-id` 只从请求读取为 requestId，不把入口序号写成 `nop-id` 响应头。
   - 记录请求入口 `enterServerSeq`、HTTP Method/Path/Query、经脱敏的请求头、认证用户身份摘要（`userId`/`tenantId`/`locale`/`timezone`）；对非 GraphQL 端点留存基础 HTTP 帧并在 `causality.json` 标记 `protocol: "http-raw"`。
2. **GraphQL / REST 语义操作层（`RecordingOperationInvoker`，织入 `nopGraphQLOperationInvoker`）**：
   - 挂载于 `biz-defaults.beans.xml` 的 `nopGraphQLOperationInvoker`（`ChainedAsyncFunctionInvoker`）链中，**位于 `nopGraphQLAuditOperationInvoker` 之后、`nopGraphQLTransactionOperationInvoker` 之前**。
   - **契约对齐**：`nopGraphQLOperationInvoker` 接收 `IDataFetchingEnvironment`，返回业务层原始结果对象 `T`（非外层 `ApiResponse`），且仅覆盖 `/graphql`、`/r/*`、`/p/*` 的 GraphQL 引擎操作。因此本层专注采集操作级语义：`operationName`、`operationType`（`query`/`mutation`）、`selection`（`FieldSelectionBean` 规范化字符串）、解析后入参 `args`、原始返回 `T` 或业务异常、操作级子 `spanId`、起止 `serverSeq` 与耗时。
   - **与 `InterceptFrameEngine` 的协作顺序**：当拦截帧同时开启时，录制器与拦截器在 `nopGraphQLOperationInvoker` 中顺序协同并在操作帧中记录 `intercepted: true/false`；若某次请求被开发者手动 `shortCircuit` 或 `modify`，必须在 `manifest.json5` 的 `captureGaps` 中标记 `manual-intercept-applied`，提示该测试包含人工调试干预而非纯真实后端行为。
3. **响应信封与代理调用观测层（`RecordingGraphQLLogger`，实现 `IGraphQLLogger`）**：
   - **前置多播改造（避免与 `GraphQLAuditLogger` 单 Bean 冲突）**：`GraphQLWebService` 须从 `tryGetBeanByType(IGraphQLLogger.class)` 升级为按序扇出全部 `getBeansOfType(IGraphQLLogger.class)`，确保 `RecordingGraphQLLogger` 与 `nop-auth-service` 中的 `GraphQLAuditLogger` 和平共存；同时将同步异常分支中的 `logGraphQLResult`/`logRpcResult` 移至 `binder.close()` **之前**执行，并在 `runProxy` 中将 `requestHeaders` 与 `serviceName`/`serviceMethod` 写入 `IGraphQLExecutionContext`。
   - **上下文读取纪律**：因为 `GraphQLWebService` 的异步 `.thenApply`/`.exceptionally` 回调不保证保持原线程 `ThreadLocal`，`RecordingGraphQLLogger` 必须从入参 `context.getServiceContext().getContext()` 读取 `RecordingContextSlot`，禁止依赖 `ContextProvider.currentContext()`。
   - **响应头写回与归档**：`GraphQLWebService` 在 `responseBuilder.apply` 序列化响应之前执行 `logGraphQLResult`/`logRpcResult`。`RecordingGraphQLLogger` 于此分配 `completeServerSeq` 并按入口协议写回响应头——`/graphql` 经 `context.getServiceContext().setResponseHeader("nop-server-seq", ...)` 写入；`/r/*`、`/p/*`、`/px/*` 因为 `buildRestResponse`/`buildJaxrsRestResponse`/`buildJaxrsPageResponse` 只读取 `ApiResponse.getHeaders()`，故在 `result != null` 时写入 `result.setHeader("nop-server-seq", ...)`，在异常分支（`result == null`）写入 `context.getServiceContext().setResponseHeader("nop-server-seq", ...)` 供紧随其后的 `GraphQLEngine.buildRpcResponse` 拷贝至错误 `ApiResponse`。同时捕获最终外层 **`ApiResponse` / `GraphQLResponseBean` 协议信封**（`status`/`code`/`msg`/`errors`/序列化结果）及 **`/px/*` 远程代理调用结果**，按 `requestId` 与第 2 层操作帧合并归档。

### 5.3 事务感知的 ORM 录制（`IRecordingOrmCollector`）

直接复用 `AutoTestOrmHook` + `EntityRow` 会引发三个致命缺陷：① `AutoTestOrmHook` 无上下文过滤；② `EntityRow` 直接写入全局静态 `AutoTestVars`；③ `postSave`/`postUpdate`/`postDelete` 在 Flush 时触发而非事务提交时触发，事务回滚或 `beforeCommit` 失败会产生“幻写”或缓冲泄漏。

因此 `IRecordingOrmCollector`（实现 `IOrmDaoListener` + `IOrmInterceptor` 并注册到 `nopOrmSessionFactory`）采用**两级存储 + 精确事务绑定 + 双回调（`onAfterCompletion` / `onClose`）清理**模型：

```text
LiveRecordingSession
  ├── readSet: Map<EntityKey, BeforeImage>               // 首次触及即按列锁定原始值（不受后续回滚影响）
  ├── committedWriteSet: Map<EntityKey, NetChange>       // 仅接收已 COMMIT 事务晋升的变更
  ├── stepDbOps: Map<requestId, List<StepDbOp>>          // 按请求归属的明细操作（含事务终态标记）
  └── pendingTxnBuffers: Map<ITransaction, TxnWriteBuffer> // 进行中事务的暂存写集
```

核心语义伪代码：

```text
onPostLoad(entity):
    slot = currentRecordingSlot(); if slot == null: return
    model = entity.orm_entityModel()
    if model.isNoPrimaryKey():
        recordGap(slot, "no-pk-entity", model.name); return
    key = EntityKey(model, entity.orm_idString())
    // 若该行是当前事务或本会话早先刚 INSERT 出来的，则不属于初始读集
    if !isCreatedInSessionOrPendingTxn(slot, key):
        beforeImg = session.readSet.computeIfAbsent(key, k -> new BeforeImage(model))
        // 严禁调用未初始化列的 orm_propValue（会触发懒加载 N+1 SQL 与递归 postLoad）
        // 仅读取已初始化列，并在后续延迟列加载时按列 putIfAbsent 补齐原始值
        entity.orm_forEachInitedProp((val, propId) -> {
            if !entity.orm_propDirty(propId):
                beforeImg.putColumnIfAbsent(model.getColumnByPropId(propId, false).getCode(), val)
        })
    recordStepRead(slot, key)

onPostSave / onPostUpdate / onPostDelete(entity, changeType):
    slot = currentRecordingSlot(); if slot == null: return
    model = entity.orm_entityModel()
    if model.isNoPrimaryKey():
        recordGap(slot, "no-pk-entity", model.name); return
    key = EntityKey(model, entity.orm_idString())
    // 按实体有效 querySpace（含动态 QuerySpaceEnv 与 ShardSelection）直接通过 ITransactionTemplate
    // 查找当前注册事务，对齐 EntityPersisterImpl 语义；禁止通过 mainTxnGroup 间接查找
    effectiveQuerySpace = resolveEffectiveQuerySpace(entity, model)
    txn = txnTemplate.getRegisteredTransaction(effectiveQuerySpace)
    change = captureInitedOrDirtyChange(entity, model, changeType, slot.requestId, effectiveQuerySpace)
    if txn != null && txn.isTransactionOpened():
        buffer = ensureTxnBufferAndBindListener(session, txn)
        buffer.recordWrite(key, change)
    else:
        // 自动提交（无显式事务包裹）直接视作已提交
        promoteWriteToCommitted(session, key, change, slot.requestId)

onTransactionAfterCompletion(txn, status, ex):
    buffer = session.pendingTxnBuffers.remove(txn)
    if buffer == null: return
    if status == COMMIT:
        for (key, change) in buffer.writes:
            promoteWriteToCommitted(session, key, change, buffer.requestId)
        markStepTxnStatus(buffer, "COMMIT")
    else: // ROLLBACK or UNKNOWN
        markStepTxnStatus(buffer, status.name())
        if status == UNKNOWN:
            recordGap(session, "txn-status-unknown", txn.getTxnGroup())

onTransactionClose(txn):
    // 防御 AbstractTransaction 在 beforeCommit() 抛异常后 state 滞留 COMMITTING、
    // rollback() CAS 失败导致 onAfterCompletion 未触发的边界，彻底杜绝残留泄漏
    buffer = session.pendingTxnBuffers.remove(txn)
    if buffer != null:
        markStepTxnStatus(buffer, "ABORTED_ON_CLOSE")
        recordGap(session, "txn-before-commit-failed", txn.getTxnGroup())
```

关键边界处理规则：
1. **同一行先 `A`（新增）后 `D`（删除）**：
   - 若在同会话内先提交新增、后提交删除，净效果抵消，该行不进入最终 `expected/tables/`，但在 `causality.json` 的 `stepDbOps` 中保留每步事实，供多步回放校验与排障。
   - 若在同会话内修改/删除了本来就存在于库中的行，`readSet` 保留首次 `postLoad` 的 `Before-Image`（放入 `<bundle>/backend/fixture/snapshots/init/`），`committedWriteSet` 保留最终变更 `U`/`D`（放入 `<bundle>/backend/expected/tables/`）。
2. **`REQUIRES_NEW` 嵌套事务与多 `querySpace` 事务**：
   - `pendingTxnBuffers` 以具体 `ITransaction` 实例为键，通过 `txnTemplate.getRegisteredTransaction(effectiveQuerySpace)` 精准定位到独立事务或事务组下的对应子事务。内层 `REQUIRES_NEW` 提交而外层回滚时，内层写入准确进入 `committedWriteSet`，外层写入准确丢弃。
   - 涉及非默认 `querySpace` 时，保留实体级 `querySpace` 元数据写入表清单，供多库回放按 `querySpace` 分组起事务装载。
3. **保存后 DB 默认值/触发器列补齐与未加载列补全**：
   - `onPostSave` 仅含内存已初始化列，对已提交且最终未被删除的新增/更新行，在 `record.stop` 进入 `SEALED` 阶段后，复用 `FixtureBundleRecordingSession.reloadFullRow` 语义在独立只读 ORM Session 中按 ID 补全真实落库列（含数据库默认值），仅用于丰富快照视图，不覆盖录制期捕获的 `Before-Image`。
   - 对 `readSet` 中因延迟列加载导致部分非空外键/必填列未在会话内初始化的行，可在封存期（仅针对会话内**未被修改或删除**的行）以只读会话补全缺失列，避免 H2 插入初始夹具时触发 `NOT NULL` 约束失败；若该行在会话内已被修改/删除且存在未加载必填列，记入 `captureGap: "partial-before-image"`。
4. **缓存读集可见性契约（精确区分三层缓存行为）**：
   - **ORM 实体二级缓存**：`EntityPersisterImpl` 命中全局实体缓存后，`OrmSessionImpl` 仍会调用 `postLoad(entity)`，因此 ORM 实体二级缓存命中天然被 `IRecordingOrmCollector` 观测，无需侵入修改实体缓存路径。
   - **`JdbcTemplateImpl` 查询缓存**：`JdbcTemplateImpl.executeQuery` 命中查询缓存后仍调用 `callback.apply(DataSetCacheHelper.toDataSet(...))`，因此 ORM 实体查询命中查询缓存时依然会经 `internalAssemble` 触发 `postLoad(entity)`；仅 `daoMetrics` 旁路观测与非 ORM 裸 SQL 查询缓存命中被跳过。为此在 `JdbcTemplateImpl.executeQuery` 查询缓存命中分支预留轻量观测点（仅当 `currentRecordingSlot() != null` 时通知录制器记录 `raw-jdbc-cache-hit`）。
   - **业务方法级缓存（`@Cache` 注解 / xbiz `<cache>`，`CacheActionDecorator`）**：`CacheActionDecorator` 命中缓存时会直接返回缓存 DTO、完全绕过 ORM 层导致读集缺失。在 `CacheActionDecorator` 中增加上下文录制守卫：当 `nop.devtools.recorder.skip-action-cache=true` 且存在活跃 `RecordingContextSlot` 时跳过缓存读直接回源；当配置为 `false` 且发生命中时，向当前录制会话登记 `captureGap: "action-cache-hit-unobserved"`。
5. **系统表与序列表过滤策略（按装载模式区分）**：
   - 序列表（如 `nop_sys_sequence`）读操作在所有模式下均不纳入业务初始夹具（回放时由目标环境序列自然推进），仅在 `causality.json` 保留计数。
   - 其他 `io.nop.sys.*` / `nop_sys_*` 系统配置表（如字典、编码规则）：在 `preserve-pk` 干净 H2 回放模式下允许随 `readSet` 装载以还原真实业务依赖；在跨环境 `remap-pk` 模式下仍严格遵守 `FixtureBundleImporter.isSysTable()` 拒绝规则（以 `docs-for-ai/03-runbooks/fixture-bundle.md` 为准）。

### 5.4 旁路 SQL 轨迹与盲区探测（`IDaoMetrics` 包装器）

仅靠 `IOrmInterceptor` 存在天然盲区：通过 `IJdbcTemplate` / `sql-lib` 直接执行的原生 SQL、不加载实体直接执行的 EQL `UPDATE/DELETE`、以及存储过程/触发器。

录制模块经 Nop IoC 装配层引入轻量旁路监听：`dao-defaults.beans.xml` 引入间接链 `nopDaoMetricsChain`（`ioc:default="true"`，缺省直接委托既有 `nopDaoMetrics`，行为零变化；`IDaoMetrics` 被 `JdbcTemplateImpl`、`JdbcBatcher` 与 `DefaultTransactionManager` 统一调用），录制模块以 `ioc:allow-override="true"` 覆盖 `nopDaoMetricsChain` 注入 SQL 轨迹旁路装饰实现（不占用 `nopDaoMetrics` id，保护存量业务同名覆盖契约）：

- **仅在 `currentRecordingSlot() != null` 时生效**，记录每条执行 SQL 的脱敏模板、命令类型（`QUERY`/`UPDATE`/`BATCH`）、`querySpace`、影响/读取行数、所属 `requestId`、`serverSeq`、耗时与异常，写入 `<bundle>/backend/expected/sql-trace.jsonl`。
- **自动盲区对账（ORM vs JDBC Cross-Check）**：
  - 若在某次请求内检测到 `UPDATE`/`DELETE` SQL 影响了 `N > 0` 行，但同期 `IRecordingOrmCollector` 在对应表上没有任何实体级 `U`/`D` 事件，自动向 `manifest.json5` 追加 `captureGap: { kind: "raw-jdbc-write", requestId, tableHint, affectedRows }`。
  - 若检测到非 ORM 实体加载发起的 `SELECT` 返回了 `N > 0` 行（如 `sql-lib` 报表/聚合查询返回 `Map`），追加 `captureGap: { kind: "raw-jdbc-read", requestId, sqlName, readCount }`，提醒回放前需确认基础数据表已包含在 `base/` 夹具中。
- **不做脆 SQL 断言**：`sql-trace.jsonl` 仅用于因果图可视化、性能观测与盲区提示，不作为回放失败的刚性比对条件。

---

## 六、离线血缘变量化与回放期提取引擎

### 6.1 为什么拒绝运行时按值反查

既有 `AutoTestVars.replaceValueByVarName` 在运行期维护全局静态 `HashMap` 并按值反向查找，在多步骤全栈录制场景存在不可接受的准确性风险：
1. 跳过 `Number`/`Boolean` 值，导致所有数字型自增/雪花主键在 JSON 请求与响应中退化为硬编码字面量，回放即失败；
2. 无因果先后约束的纯值反查会把偶然相同的泛值（如时间戳、状态码、空串）错误绑定到无关实体变量上；
3. 全局静态状态无法并发隔离。

因此本设计将变量化拆分为**导出期会话私有离线血缘求解（`IRecordingLineageResolver`）**与**回放期会话私有动态提取**两段闭环。

### 6.2 上下文路由式 `VarCollector` 桥接与离线血缘图算法

**`VarCollector` 并发隔离桥接**：`nop-core` 的 `VarCollector`（`io.nop.core.unittest.VarCollector`）是 JVM 级单例（`static volatile _instance`）。录制模块激活时通过 `VarCollector.registerInstance(new RecordingVarCollector(prior))` 安装委托包装器：
- 当 `currentRecordingSlot() != null` 时，`collectVar(name, value)` 仅路由至当前 `LiveRecordingSession.explicitVars`（绑定 `slot.requestId`），不污染全局单例；
- 当 `currentRecordingSlot() == null` 时，原样透传给 `prior`（确保 `JunitAutoTestCase` 与既有测试行为零变化）。

**离线血缘图变量化算法**：

```text
Input:
  steps[]            // 按因果拓扑排好序的 API 步骤（含原始 request/response 与关联 committedWriteSet）
  ormModel           // 平台 ORM 元数据（IEntityModel / IColumnModel / IEntityRelationModel）
  explicitVars[]     // 经 RecordingVarCollector 按 requestId 采集的会话内动态值（如 token / captcha）

Step 1: 收集可信变量源（Producer Registry）
  producers = []
  for step in steps (in causal order):
    // 1.1 ORM 新增实体产出的动态列（PK 且带生成器，或带 seq/var 标签的列）
    for write in step.committedWrites where write.changeType == A:
      for col in write.entityModel.columns:
        if isDynamicProducerColumn(col): // seq / var / generated PK (排除 clock)
          val = write.afterData[col.code]
          if isEligibleForLineage(val, col):
            // 变量名使用下划线分隔（如 Order_orderId），同时兼容 @var: 与 @expr: XLang 标识符语法
            varName = allocateUniqueVarName(step, write.entityModel.shortName, col.propName)
            producers.add(Producer(varName, val, step.index, col.stdDataType,
                                   sourceKind="orm-insert",
                                   originEntity=write.entityModel.name,
                                   originCol=col.code,
                                   insertOrdinalInStep=write.ordinalForEntity,
                                   responseJsonPaths=locateMatchingPathsInResponse(step.response, val, col)))
    // 1.2 显式 VarCollector 登记的会话内动态值（绑定到当前 requestId）
    for ev in explicitVars where ev.requestId == step.requestId:
      producers.add(Producer(allocateUniqueVarName(step, ev.name), ev.value, step.index,
                             sourceKind="explicit-var", explicitVarName=ev.name, ...))

Step 2: 因果正向传播与安全替换（Consumer Resolution）
  for step in steps:
    // 2.1 步骤入参替换：仅允许匹配 producer.stepIndex < step.index（严格先产后用）
    replaceJsonFields(step.request,
        eligibleProducers = producers.filter(p -> p.stepIndex < step.index),
        matchPolicy = STRUCTURAL_AND_TYPE_SAFE)

    // 2.2 步骤响应替换：允许匹配 producer.stepIndex <= step.index（含本步骤新生成返回的 ID）
    replaceJsonFields(step.response,
        eligibleProducers = producers.filter(p -> p.stepIndex <= step.index),
        matchPolicy = STRUCTURAL_AND_TYPE_SAFE)

    // 2.3 期望落库表 expected/tables/*.csv 替换：
    //     - 实体自身 PK/var 列：直接按 originEntity + originCol 精确映射（不走模糊值匹配）
    //     - 外键列：沿 IEntityRelationModel 指向目标实体 PK 的 producer 精确映射
    //     - 审计时间列（createTime/updateTime）与非零 delVersion：统一输出通配符 "*"
    replaceEntityTableRows(step.committedWrites, producers, ormModel)

Step 3: 歧义与泛值安全护栏（Anti-Misbinding Guard）
  isEligibleForLineage(val, col):
    - 拒绝 null、boolean、空字符串
    - 拒绝无外键/PK 语义的短整型小数字（例如 0, 1, -1, 100 以内状态枚举值）
    - 对于数字型自增主键（即使值为 1..N），仅在字段名/ORM 关系明确匹配（如 id / xxxId / FK 列）时允许替换，禁止替换分页参数（pageNo/pageSize/limit/offset）或数量/金额字段
  onMultipleProducerMatch(field, candidates):
    - 优先级 1：ORM 外键 / 实体名+属性名精确匹配
    - 优先级 2：最近因果前置步骤（最大 stepIndex）产出
    - 仍无法区分时：不强行替换，保留字面量并在 vars-lineage.json5 记录 ambiguityWarning
```

### 6.3 回放期私有作用域动态提取与类型双向契约

既有 `nop-match` 的 `VarMatchPattern` 已通过 `BigDecimal` 兼容 `Number` 与 `String` 的数值等价校验，但它**只负责断言**而不负责从执行结果中提取新变量，且既有 `AutoTestCaseResultChecker` 硬编码读取全局静态 `AutoTestVars`。因此 `IRecordingBundlePlayer` 在 Mode 2 回放中建立**完全会话私有的变量闭环**：

1. **私有 `IEvalScope`**：每次回放创建独立的 `IEvalScope replayScope`，禁止读写全局静态 `AutoTestVars`。
2. **回放期变量提取器（`ReplayVarExtractor`）**：执行第 `i` 步前挂载回放上下文槽，步骤执行中自动收集：
   - 经回放作用域 `IOrmInterceptor.postSave` 捕获的新增行，按 `vars-lineage.json5` 中记录的 `(stepIndex, originEntity, originCol, insertOrdinalInStep)` 精准提取新生成主键值写入 `replayScope`；
   - 经 `RecordingVarCollector` 捕获的同步骤 `explicitVarName` 动态值写入 `replayScope`；
   - 若某变量无 ORM 写入源（或按路径兜底），按 `vars-lineage.json5` 记录的 `responseJsonPaths` 从当前步骤实际响应中提取并写入 `replayScope`。
3. **请求入参类型还原**：执行第 `j` 步（`j > i`）前，解析 `steps/<j>.request.json5` 中的 `"@var:<varName>"` 时，依据 `vars-lineage.json5` 中登记的 `stdDataType` 将变量值还原为原生 `Long`/`Integer`/`String` 注入请求体，避免 JSON 反序列化类型失配。
4. **模板与落库校验**：使用 `replayScope` 驱动 `nop-match`（`PatternMatchPatternCompiler` + `IMatchPattern.matchValue`）校验响应模板，并使用同一 `replayScope` 解析 `expected/tables/*.csv` 中的主键值与外键期望列进行落库断言。

---

## 七、测试包契约与四模回放

### 7.1 Recording Bundle 目录契约

```text
<bundle-name>/
  manifest.json5                    # 总清单：formatVersion、环境指纹、脱敏证明、captureGaps、装载模式
  causality.json                    # 完整因果 DAG：interactions[]、apiCalls[]、dbOps[]、causalEdges[]
  vars-lineage.json5                # 离线血缘变量表：producers[]（含提取定位器）、bindings[]、ambiguityWarnings[]

  frontend/                         # 可选（仅当 layers.frontend=true 时存在）
    session.json                    # 复用 nop-debugger DevSession（有序 envFrames + 因果扩展字段）
    schema-deltas/                  # 可选：NopSchemaPatch 审计记录或 flux-core diffToDelta 差量
    keyframes/                      # 可选：关键锚点脱敏截图（排障视觉辅证，不作断言）

  backend/                          # 后端确定性回放包
    fixture/                        # 可选（仅当 layers.backendFixture=true 即 readSet 非空时存在）
      manifest.json5                # 复用 FixtureBundle v1 清单规范（含 querySpace/拓扑序/列指纹/脱敏列）
      base/<table>.csv              # 基础主数据/字典表
      snapshots/init/<table>.csv    # 录制期间 readSet 的 Before-Image 初始行
    steps/
      001_<opName>.request.json5    # 血缘变量化后的 GraphQL/REST 请求（含 operationName / selection / headers / body）
      001_<opName>.response.json5   # 血缘变量化 + nop-match 模板化的期望响应
      ...
    expected/
      tables/<TABLE>.csv            # 兼容 AutoTest CSV 规范（_chgType=A/U/D + @var: + *）
      sql-trace.jsonl               # 旁路 SQL 与事务轨迹（诊断与盲区审计，不作刚性断言）

  e2e/                              # 可选投影产物（layers.e2eSpec=true 时存在）
    generated.flux-spec.ts          # 投影生成的可读 flux-test 语义脚本骨架
```

### 7.2 `manifest.json5` 核心契约

| 字段 | 必需 | 语义 |
|---|---|---|
| `formatVersion` | 是 | 恒为 `1`（前向演进遵循加性字段策略） |
| `bundleId` / `label` | 是 | 录制包唯一标识与可读场景标签 |
| `recordingSessionId` | 是 | 来源录制会话 ID |
| `envFingerprint` | 是 | `{ appVersion, schemaFingerprint, dbDialect, ormModelHash, timezone, locale }` |
| `authProfile` | 是 | 脱敏后的录制主体上下文 `{ userId, tenantId, roles[] }`（不含凭证/token），供回放期重建 `IUserContext` |
| `clockAnchor` | 是 | `{ originEpochMs, stepOffsetsMs[] }`，供回放期对齐 `TestClock` / `FakeClock` |
| `layers` | 是 | `{ frontend: boolean, backendFixture: boolean, backendSteps: boolean, e2eSpec: boolean }` |
| `backendFixtureLoadMode` | 条件必需 | 当 `layers.backendFixture=true` 时必需，枚举 `"preserve-pk"` \| `"remap-pk"`（默认 `"preserve-pk"`） |
| `redactionProof` | 是 | `{ frontendApplied, backendApplied, ruleSetVersion, maskedFieldCount, maskedTableColumns }` |
| `captureGaps[]` | 是 | 盲区清单：每条含 `{ kind, severity: "warn"\|"blocking-for-h2", requestId?, detail }`；`blocking-for-h2` 存在时明确标注后端 H2 全自动回放需人工补齐前置夹具 |
| `checksums` | 是 | 关键子文件（`causality.json`、`vars-lineage.json5` 及存在时的前端会话与夹具清单）的 SHA-256 摘要，检测手工截断或损坏 |

### 7.3 与既有格式的关系（SSOT 复用、前端协议增补与双模式夹具装载）

- **前端会话（`<bundle>/frontend/session.json`）与 `nop-chaos-flux` 必要增补**：
  - 上游 `nop-chaos-flux/packages/nop-debugger/protocol/dev-session.schema.json` 对 `envFrames.items` 启用了 `additionalProperties: false`，且当前 `recorder.ts` 以 `req-${requestKey}` 为键覆盖同名重复请求、`replayer.ts`（`envFrameStub`）仅按 `requestId` 精确查找。
  - 为同时保障因果对齐与 Mode 1 离线回放不回归，在上游 `nop-debugger` 落地三项向后兼容增补：
    1. `dev-session.schema.json` 的 `envFrames.items` 加性扩展可选字段 `interactionId`、`requestKey`、`clientSeq`；
    2. `recorder.ts` 将 `envFrames` 改为**有序数组追加**（不再按 `requestKey` 覆盖同一接口的多次调用），并由 `adapters.ts` 透传每次请求的 `requestInstanceId`（`nop-id`）与 `interactionId`；
    3. `replayer.ts`（`envFrameStub`）采用**双键查找**：优先按 `requestId` 精确匹配，离线重放无对应 `requestId` 时按 `requestKey` 顺序 FIFO 消费同端点录制帧，确保多次调用同一接口的顺序响应精确重演。
- **后端夹具（`<bundle>/backend/fixture/`）与双模式装载契约**：
  - 当录制会话 `readSet` 为空（如纯新增流程）时，置 `layers.backendFixture = false`，不生成空夹具目录，回放期跳过 `FixtureBundleValidator`（避免触发其“base 与 snapshots 同为空即失败”的校验规则）。
  - 当 `layers.backendFixture = true` 时，目录布局、拓扑加载序 `loadOrder`、SHA-256 校验、`columnFingerprint` 漂移检查与敏感列脱敏规范复用 `docs-for-ai/03-runbooks/fixture-bundle.md` 的 `FixtureBundle` v1 契约。
  - **双模式装载边界**：
    1. **`preserve-pk`（Mode 2 / Mode 3 干净测试库确定性回放默认通道）**：`FixtureBundleImporter` 面向跨环境造数，会剥离 PK 并强制重置 `VERSION`/`DEL_VERSION` 为初始值，直接用于 Mode 2 会导致已有行更新/删除因主键或乐观锁失配失败。因此 `preserve-pk` 模式由 `IRecordingBundlePlayer` 依据 `manifest.json5` 的拓扑序与列指纹校验后直接装载，并强制满足四项工程契约：
       - **原样保留原始 PK 与 `VERSION`/`DEL_VERSION`**（天然兼容复合主键表，且 `FixtureBundleValidator` 本身不拒绝复合主键）；
       - **严格按列 `stdDataType` 转换 CSV 字符串值**后再入库（避免全局实体缓存下字符串类型污染）；
       - **按表所属 `querySpace` 分组开启事务**，并对同表自引用外键行（如树形 `parentId`）按父先行后子行的拓扑序排序插入；
       - **推进数值主键序列游标**：装载完成后、执行 `steps/*` 前，对含数值自增/序列主键的表推进对应自增列或序列表游标至 `max(initPk) + 1`，防止录制期新建行在回放时与预置行主键冲突。
    2. **`remap-pk`（跨环境复用夹具通道）**：当使用者仅复用 `<bundle>/backend/fixture/` 向已有数据的共享环境导数时，直接交由既有 `FixtureBundleImporter` 按业务键对账 + 剥 PK 重映射导入（遵循 `fixture-bundle.md` 既有复合主键与 `isSysTable` 红线）。
- **后端期望断言（`<bundle>/backend/expected/tables/*.csv` 与 `steps/*.response.json5`）**：由 `nop-match` 驱动并绑定 §6.3 的回放私有 `IEvalScope`。

### 7.4 四种回放模式契约

| 回放模式 | 消费内容 | 运行环境 | 验证目标与执行契约 |
|---|---|---|---|
| **Mode 1：纯前端离线回放** | `<bundle>/frontend/session.json` | 浏览器 / `flux-test`（无 Java 后端） | `nop-debugger` 的 `replaySession` 通过双键 FIFO `envFrameStub` 桩掉所有 API，按 `clock` 重放 `inputs` 并逐 Checkpoint 比对 `pathHashes`，毫秒级定位前端状态机/渲染回归 |
| **Mode 2：纯后端 H2 确定性回放** | `<bundle>/backend/` + `causality.json` + `vars-lineage.json5` | JUnit 5 + H2 内存库（无浏览器） | `IRecordingBundlePlayer` 校验清单完整性与列指纹 → 若 `layers.backendFixture=true` 则以 `preserve-pk` 模式装载初始夹具并推进数值主键序列游标 → 绑定 `TestClock`、`authProfile` 与私有 `replayScope` → 按因果 DAG 依次经 `IGraphQLEngine` 重放 `steps/*.request.json5` → 由 `ReplayVarExtractor` 实时提取新生成动态变量回填后续步骤 `@var:` → 校验每步响应模板与最终落库 `expected/tables/*.csv` |
| **Mode 3：全栈 E2E 联调回放** | `<bundle>/backend/fixture/` + `<bundle>/e2e/generated.flux-spec.ts` + `causality.json` | 真实后端（测试库/H2） + `flux-test` 浏览器 | 后端以 `preserve-pk` 模式导入初始夹具恢复干净基线并推进序列 → `flux-test` 驱动真实浏览器执行生成的语义脚本 → 同步断言前端语义结果（`ft.expect`）与后端最终落库变更 |
| **Mode 4：AI 根因诊断包** | 全目录（含 `causality.json` + `sql-trace.jsonl` + `keyframes/`） | `nop-debugger-ai` / 外部 Coding Agent | 将录制基线与失败回放的 Diff（首个分歧 Checkpoint、对应 `requestId`、后端响应 Diff、DB 变更 Diff、SQL 轨迹）装配为结构化诊断上下文，直接定界前后端根因 |

### 7.5 语义 E2E 脚本投影规则

自动生成的 `<bundle>/e2e/generated.flux-spec.ts` 严格遵守 `nop-chaos-flux` 零 DOM 脆断言纪律：
- **动作投影**：从 `DevSession.inputs` 与 `selector-suggest.ts` 投影为语义驱动调用（优先 `byCid` / `dispatch` / `getByTestId` / `getByRole`，禁止生成深层 CSS/XPath 路径）。
- **同步屏障**：利用 `causality.json` 中交互关联的 `requestId` 自动插入 `ft.waitFor` / 稳定性等待，禁止生成固定 `sleep(1000)`。
- **断言投影**：以最终语义状态（`ft.expect` 对 Scope 关键路径断言）与关键变更接口返回码（`status === 0`）为主，不把瞬态渲染中间帧编成脆断言。

---

## 八、安全、脱敏、配额与故障隔离

### 8.1 安全门禁（Fail-Closed）

- **默认关闭**：依赖 `nop.devtools.gateway.enabled=false` 与独立开关 `nop.devtools.recorder.enabled=false` 双重门控；生产环境构建可完全不引入 `nop-devtools-recorder` 依赖。
- **权限矩阵扩展**（叠加于 `ai-dev/design/nop-devtools-gateway/design.md` 既有权限位，并同步注册进 `DevToolsPermissions`）：

| 权限位 | 门控范围 | 默认策略 |
|---|---|---|
| `devtools:record` | `record.start` / `record.mark` / `record.status` / `record.stop` / `record.abort` / `record.export`（已脱敏包） | 仅限开发/测试角色显式授予；缺少鉴权器一律 fail-closed 拒绝 |
| `devtools:record:cross-user` | 允许在录制会话中关联非本 `userId` 的显式标记请求（如审批流多角色切换录制） | 默认关闭；开启时必须在导出清单记录审批审计轨迹 |

- **防录制头伪造**：`RecordingHttpServerFilter` 只认由当前服务端内存 `IRecordingSessionManager` 签发且仍处于 `ACTIVE` 的高熵随机 `recordingSessionId`，叠加 `userId` 归属核验，杜绝客户端伪造任意会话 ID 探测或干扰他人录制。

### 8.2 双端协同脱敏与强制门禁

任何录制数据落盘或导出前必须通过两道不可绕过的脱敏管线：
1. **前端脱敏**：复用 `nop-chaos-flux/packages/nop-debugger/src/redaction.ts`（遮蔽认证头 `authorization`/`cookie`/`set-cookie`/`x-access-token` 及配置敏感字段），输出 `redactionProof`。
2. **后端脱敏**：
   - 请求头与 JSON 载荷：复用统一敏感键规则集（password、secret、token、credential、salt、privateKey、idCard、bankCard 等可配置模式），替换占位符同时保留字段存在性；
   - 数据库表行：强制经过 `FixtureBundleSensitiveRules` 扫描与校验，未声明脱敏的敏感列**阻断导出**（fail-closed，返回 `nop.err.devtools.recorder.unmasked-sensitive-column`）。
   - **类型与列宽安全的脱敏占位符**：在 `preserve-pk` 导出脱敏列时，必须依据 `IColumnModel` 的 `stdDataType` 与 `precision` 生成合法占位值（短字符列按 `precision` 截断或使用短标记，数值/日期/布尔敏感列使用对应合法零值或基准值），避免回放插入 H2 时因固定长字符串超出列宽或类型不匹配而报错。

### 8.3 资源配额、配置项与降级策略

新增配置项（前缀 `nop.devtools.recorder.*`）：

| 配置键 | 默认值 | 语义 |
|---|---|---|
| `nop.devtools.recorder.enabled` | `false` | 录制引擎总开关（需与网关开关同时为 `true` 才激活 WS 控制面） |
| `nop.devtools.recorder.max-active-sessions` | `4` | 同 JVM 允许同时存在的活跃录制会话上限，超限拒绝新会话 |
| `nop.devtools.recorder.default-max-duration-ms` | `300000`（5 分钟） | 单次录制最大时长，到期自动转入 `DRAINING` 并推送 `record.event(auto-stopped)` |
| `nop.devtools.recorder.max-api-calls-per-session` | `500` | 单会话最大 API 帧数 |
| `nop.devtools.recorder.max-entity-rows-per-session` | `5000` | 单会话最大捕获实体行数（`readSet + writeSet`） |
| `nop.devtools.recorder.max-memory-bytes-per-session` | `33554432`（32 MB） | 单会话内存预算；达 80% 推送 `limit-warning`，达 100% 自动封存并标注 `truncated: true` |
| `nop.devtools.recorder.drain-timeout-ms` | `5000` | `record.stop` 后等待在途请求完成的最长时间 |
| `nop.devtools.recorder.disconnect-grace-ms` | `15000` | WS 异常断连后保留活跃录制会话等待重连的宽限时长 |
| `nop.devtools.recorder.sealed-retention-ms` | `600000`（10 分钟） | 封存后待导出会话的驻留时间，超时自动回收内存 |
| `nop.devtools.recorder.skip-action-cache` | `true` | 录制请求作用域内在 `CacheActionDecorator` 默认跳过方法级 `@Cache`/xbiz `<cache>` 读缓存以确保读集可观测 |
| `nop.devtools.recorder.touch-ledger.max-entries` | `10000` | 单会话触达账本条目上限，超限拒绝新键并累计 droppedCount |

### 8.4 故障隔离红线

- **录制绝不影响业务**：`RecordingHttpServerFilter`、`RecordingOperationInvoker`、`RecordingGraphQLLogger`、`IRecordingOrmCollector`、`RecordingDaoMetricsWrapper` 中的一切录制逻辑均包裹防御性 `try/catch`；任何内部序列化、内存超限或收集异常只记录日志并向当前会话登记 `degradedReasons`，**绝不抛出异常中断正常业务请求或导致业务事务回滚**。
- **反过来，业务异常照常透传并如实录制**：业务自身抛出的 `NopException` 必须原样抛给调用方，同时录制为该步骤的期望异常或失败因果节点。

---

### 8.5 触达账本（observability-analysis-fusion）

录制会话内**绕过采样器**全量记录 biz action / 模型资源触达的 union 账本（不含方法内粒度）：

- **采集机制**：第二个 `IActionDecoratorCollector`（`TouchLedgerActionDecoratorCollector`）复用 biz-defaults by-type collect 面进入 biz action 装饰链；在 invoke 启动时刻、调用方线程记账（同步与 async action 均确定性落账，触达 ≠ 成功——异常路径同样计入）。模型资源触达经 nop-core `IResourceModelLoadListener` SPI（touch 语义：缓存命中与首次加载同视——模型加载后永久缓存，load-only 会使账本预热后近乎恒空），recorder 侧 `RecordingModelLoadListener` 随首个会话账本创建注册、会话全清后反注册。
- **门控语义**：生产常态（无录制上下文）一次属性槽查找短路，零分配零记账；数据来源声明为 `full`，区别于经采样器的 trace——「从未触达」类结论只出自本账本（roadmap 语义纪律）。
- **存储**：内存 `TouchLedgerStore` 按会话路由（有界 `nop.devtools.recorder.touch-ledger.max-entries`，超限如实 droppedCount）；`record.stop`（SEALED）时序列化为 JSON blob（含 kind/touchKey/count/firstSeen/lastSeen/sourceSessions/captureWindow/droppedCount 诚实信封字段），`sha256(content)` 为 ledgerId，经 gateway `DevToolsVfsStore.putContent` 落 `/nop/devtools/touch-ledger/<ledgerId>.json`（同内容去重复用）；`stop` payload 增 `touchLedgerId`。`TouchLedgerBlobWriter.merge(ledgerIds...)` union 合并产出新 blob（保留 per-key 来源会话集，供查询面按会话过滤）。
- **查询面落地态**：`TouchLedgerQueryBizModel`（`@BizModel("DevTouchLedger")`，recorder `ledger/` 包，`nop.devtools.recorder.enabled` 门控装配）三动作均 `@Auth(roles="admin")`：`getLedger(ledgerId)`（信封 dataSource=full/captureWindow/droppedCount/sourceSessions + entries[] 全量）、`aggregate(ledgerId, kind?, sessionId?)`（bizAction/modelResource 维度汇总 + sourceSessions 包含过滤）、`merge(ledgerIds)`（委托 `TouchLedgerBlobWriter.merge` 产出新内容寻址 blob）。blob 读经 `DevToolsVfsStore.getContent`（与写同一目录，单一访问点；store 注入优先、缺省 runtime → override 目录惰性解析）；ledgerId 缺失/解析失败/merge 空参均显式错误码。查询面不做方法级粒度，不处理 join 失配（边界）。
- **边界**：不经 `RecordingHttpServerFilter` 的调用（纯后台任务）不进账本——如实盲区，随 captureWindow 声明，不做全局 thread-local 追踪。

## 九、拒绝了什么

| 被拒绝的替代方案 | 拒绝理由 |
|---|---|
| **用 `flux-test` CLI 启动浏览器做交互录制** | `flux-test` 设计目标是 headless 自动化批跑器，引入人工交互录制会强制开发者脱离日常浏览器并绑定 CDP 进程；页面内 `nop-debugger` 已拥有完整的白盒 `Recorder`/`DevSession`/`GatewayClient`，直接复用成本更低、体验更自然。 |
| **用外部反向代理（mitmproxy / eBPF / JDBC 代理驱动）做全栈黑盒抓包** | 违反平台自完备原则（`ai-dev/design/self-contained-design.md`），且代理层完全丢失前端 `interactionId`/Action 语义与后端 `IEntityModel` 主外键/事务边界，只能生成一改表就废的死板 SQL Mock。 |
| **直接把录制引擎写进 `nop-devtools-gateway`** | 会迫使 `nop-devtools-gateway` 引入 `nop-orm`、`nop-dao`、`nop-autotest-core` 依赖，破坏其既定“零 ORM、零 DB”的轻量协议边界（`ai-dev/design/nop-devtools-gateway/design.md`）。 |
| **复用 `FixtureBundleRecordingSession` 的全局独占锁与 `AutoTestVars` 静态表** | 无法支持多开发者并行录制，会捕获同进程所有定时任务与其他用户流量，且同步阻塞闭包无法跨越多次异步 HTTP 请求；在线按值反查还会误绑数字主键与泛值。 |
| **在 Mode 2 确定性回放中直接用 `FixtureBundleImporter` 剥 PK 导入初始读集** | 剥 PK 生成新 ID 并重置 `VERSION` 会直接破坏请求步骤中对录制前已有行的字面主键引用与乐观锁校验；干净 H2 回放必须走 `preserve-pk` + 序列推进通道，`remap-pk` 专用于跨环境造数。 |
| **直接沿用 `AutoTestOrmHook` 的 `postSave` 即时写入而不挂接事务监听器（含 `onClose` 兜底）** | 业务异常引发事务回滚或 `beforeCommit` 失败时，已 Flush 的记录会残留在期望变更表中，造成测试包与真实数据库状态矛盾。 |
| **仅用客户端/服务端物理时间戳合并排序** | 浏览器与服务器存在时钟偏差，且前端并发请求与后端异步回调交错，物理时间戳无法可靠重建因果顺序，必须以因果键 + 单调逻辑序 + 血缘 DAG 为准。 |
| **把录制产物做成单一黑盒全栈 E2E 包（不可拆层回放）** | 任一端微小改动都会导致整条链路测试不可用且难以定界；三层解耦包使后端回归可在无浏览器 H2 下秒级稳定运行，前端回归可在无后端下毫秒级运行。 |

---

## 十、与已有设计及规范的关系

- **DevTools 网关契约**：[`ai-dev/design/nop-devtools-gateway/design.md`](nop-devtools-gateway/design.md) — 拥有 WS 协议承载、基础权限位与零 ORM/DB 边界；本设计以可选 SPI、能力协商与前置增强方式在其上扩展 `record.*` 与 `capture.upload`。
- **Fixture Bundle 契约**：[`docs-for-ai/03-runbooks/fixture-bundle.md`](../../docs-for-ai/03-runbooks/fixture-bundle.md) — 拥有 `FixtureBundle` 目录布局、拓扑序、脱敏、列指纹与跨环境 `remap-pk` 导入语义；本设计后端夹具直接复用该规范并在干净 H2 回放场景补充 `preserve-pk` 通道。
- **AutoTest 规范**：[`docs-for-ai/02-core-guides/testing.md`](../../docs-for-ai/02-core-guides/testing.md) — 拥有 `@var:`、`nop-match` 匹配规则与 `_cases` 约定；本设计在其上补充离线血缘变量化、会话私有回放提取与多步骤请求录制。
- **自完备设计原则**：[`ai-dev/design/self-contained-design.md`](self-contained-design.md) — 约束本能力基于平台自有扩展点自建，不引入外部抓包/代理支柱。
- **关键源码锚点**：
  - 上下文与请求头：`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/ApiConstants.java`、`nop-network/nop-http/nop-http-api/src/main/java/io/nop/http/api/server/ContextHttpServerFilter.java`、`nop-network/nop-rpc/nop-rpc-api/src/main/java/io/nop/rpc/api/ContextBinder.java`
  - 服务操作、缓存与日志拦截链：`nop-service-framework/nop-biz/src/main/resources/_vfs/nop/biz/beans/biz-defaults.beans.xml`、`nop-service-framework/nop-biz/src/main/java/io/nop/biz/decorator/CacheActionDecorator.java`、`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/IGraphQLLogger.java`、`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/web/GraphQLWebService.java`
  - 网关协议与权限：`nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/ws/DevToolsGatewayHandler.java`、`nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/auth/DevToolsPermissions.java`
  - 事务与持久化观测点：`nop-persistence/nop-dao/src/main/java/io/nop/dao/txn/ITransactionTemplate.java`、`nop-persistence/nop-dao/src/main/java/io/nop/dao/txn/ITransactionListener.java`、`nop-persistence/nop-dao/src/main/java/io/nop/dao/metrics/IDaoMetrics.java`、`nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmDaoListener.java`、`nop-persistence/nop-orm/src/main/java/io/nop/orm/IOrmInterceptor.java`
  - 既有录制、变量收集与打包基础：`nop-kernel/nop-core/src/main/java/io/nop/core/unittest/VarCollector.java`、`nop-autotest/nop-autotest-core/src/main/java/io/nop/autotest/core/execute/AutoTestOrmHook.java`、`nop-autotest/nop-autotest-core/src/main/java/io/nop/autotest/bundle/FixtureBundleRecordingSession.java`、`nop-autotest/nop-autotest-core/src/main/java/io/nop/autotest/bundle/FixtureBundleImporter.java`
  - 前端协议与录制内核（跨仓）：`nop-chaos-flux/packages/nop-debugger/protocol/`、`nop-chaos-flux/packages/nop-debugger/src/recorder.ts`、`nop-chaos-flux/packages/nop-debugger/src/replayer.ts`、`nop-chaos-flux/packages/nop-debugger/src/adapters.ts`
