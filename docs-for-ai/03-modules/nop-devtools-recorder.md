# nop-devtools-recorder — 全栈语义级录制与分层回放

> owner doc · canonical for `nop-dev-tools/nop-devtools-recorder`
> 关联设计：全栈录制回放设计基线与控制面协议 owner 见 ai-dev 设计区（fullstack-recording-replay-design、nop-devtools-gateway design）

## 功能概览

（限定：filter 链全局注册为既有事实，见下）全栈语义级录制与 Mode 2 确定性回放：从 DevTools WS 控制面 `record.start` 起，经 HTTP filter / GraphQL 操作帧 / 事务感知 ORM 收集 / SQL 轨迹三层采集，封存会话后导出三层 Recording Bundle（manifest + vars-lineage + backend steps/expected/fixture），并由独立回放器在干净 H2 上零手改确定性重放。

- **会话状态机**：`RecordingState`（ACTIVE/DRAINING/SEALED/EXPORTED/ABORTED/EXPIRED）+ `LiveRecordingSession`（会话内单调 `serverSeq`、内存/条目配额 80% 告警 / 100% 自动封存、drain 收敛、定时回收）
- **三层采集**（全部防御性隔离，录制故障静默降级不影响业务结果；`nop.devtools.recorder.enabled` 默认 false；关闭时短路契约：无录制会话时无采集条目/采集器调用、activeSessionCount==0（R4.4 实证口径）：
  - `RecordingHttpServerFilter`（`order()=NORMAL_PRIORITY-50`）：防伪造会话头（必须存在 + owner 归属核验，默认 fail-closed；admin 会话按设计放行 cross-user——R4.1 口径，与 design owner 一致）、`RecordingContext` 属性槽附着/清理、请求头脱敏；`nop-id` 只从请求读取，作为请求关联键进入录制上下文，从不回写响应
  - `RecordingOperationInvoker`：经 `biz-defaults.beans.xml` `nopGraphQLOperationInvoker` 可选槽位织入的 GraphQL 语义操作帧
  - `RecordingGraphQLLogger`：经 `GraphQLWebService` 多播 `IGraphQLLogger` 扇出自动调用；捕获 `requestQuery`（document.toSource()）/`requestVariables`/`responseBody`，完成序 `nop-server-seq` 回写
- **事务感知 ORM 收集**（`RecordingOrmCollector`，经 orm-defaults 既有 `ioc:collect-beans by-type=IOrmInterceptor` 自动注册）：Before-Image（非脏列 putIfAbsent，懒加载二次装载不被污染）+ After-Image 快照、COMMIT 晋升 / ROLLBACK 丢弃（条目携带 serverSeq + txnId） / `txn-before-commit-failed` 清理 / pending 无事务 `txn-missing` 丢弃、update→delete 净抵消、只读行 `orm-read` 条目（readSet 来源，按行去重）
- **事务边界分组回放（FT3.1）**：graphql/rpc 完成语条目携带写时绑定的 `txnId`；装配器对 txnId 命中 orm-change-discarded 的步骤标记 `txnRolledBack`，回放端跳过该类步骤并登记 `rollback-step-skipped` gap（回滚写入不属于确定性净效果路径）
- **封存期告警（FT3.4）**：装配器对会话内已修改行的 Before-Image 相对 After-Image 缺列（懒加载列未随首触装载）登记 `partial-before-image` gap（warn，含 entity/rowKey/missingColumn）
- **SQL 轨迹**（`RecordingDaoMetricsWrapper`，`ioc:allow-override` 覆盖 dao-defaults `nopDaoMetricsChain`）+ ORM vs JDBC 旁路盲区对账（`raw-jdbc-write/read` captureGap，gap 携带 `requestId`/`tableHint` 归属字段）+ `RecordingVarCollector`（委托全局 VarCollector 按上下文隔离）
- **服务边界织入（FT1.1，`RecordingServiceBoundaryCollector`）**：录制态请求携带 `nop-interaction-id`（交互级因果键）与 `nop-id`（请求级，前端 requestInstanceId）头时——①每个服务边界完成点（rpc/graphql）自动归集一条 span 进网关 `SpanCorrelator`（key = interactionId；service/serviceMethod/requestId（仅取请求 `nop-id`，缺失为 null，不以 serverSeq/entrySeq/spanId 兜底）/durationMs/errorSummary/serverSeq），供 `correlate.spansQuery` 消费；②拦截注册命中时经 `InterceptFrameEngine` 下发拦截帧——before:handler（graphql 操作起点，只读裁决，payload = request variables）由 `RecordingOperationInvoker` 触发，after:handler（payload = status/code/data 快照）由 logger 完成路径触发；裁决完成落条目 `intercepted` 标记，`MODIFIED`/`SHORT_CIRCUIT` 追加 `manual-intercept-applied` 条目（patch 落录制观测面载荷），超时/中断降级（`BoundaryVerdict.degraded`）不标 `intercepted`。短路纪律（无会话一次短路；无注册一次匹配即返回）与故障隔离（织入异常静默降级）同全局；拦截注册命中时 span 带服务端 spanId（recordingSessionId-childSeq，R5.1）
- **前端会话实时合并与断连宽限（FT4）**：`capture.upload(kind=session)` 上行条目（base64 JSON 数组）按发起 WS 会话合并进录制会话（`source=frontend` + 会话内单调 serverSeq，归属 fail-closed）；WS detach 后会话转 GRACE（`nop.devtools.recorder.detach-grace-ms` 默认 15s，0=关闭），宽限内 `record.resume` 恢复（条目连续 + 重绑 WS 会话），到期中止并反向通知 gateway 推送 forceDetach；导出时前端条目落 bundle `frontend/client-entries.json5`（不进 backend 净效果层）
- **离线血缘变量化**（`RecordingLineageResolver` 三步算法 + `LineageValueGuard` 泛值/歧义护栏）与因果 DAG（`CausalityDagBuilder`）
- **导出器**（`RecordingBundleExporter`，dir 形态 + bundle-zip-base64 形态（FT6.1：dir 产物原样 zip + 整体 SHA-256 + base64；超 WSS 帧预算 `nop.devtools.recorder.export-frame-budget-bytes` 显式 `export-frame-budget-exceeded` 失败，分块通道需上游协议支持，禁止静默截断））：manifest.json5（checksums/captureGaps/redactionProof）+ vars-lineage.json5 + causality.json + backend/steps + backend/expected/tables CSV + FixtureBundle 兼容夹具（`FixtureBundleSensitiveRules` fail-closed 脱敏）
- **回放器**（`RecordingBundlePlayer`，Mode 2）：checksums 校验 → preserve-pk 装载（`PreservePkFixtureLoader` + 宿主 RowSink；在会话内新建的行不进夹具）→ 序列游标推进（H2 IDENTITY RESTART / nop_sys_sequence + `SysSequenceGenerator::clearCache` 失效回调）→ TestClock + 会话私有 EvalScope → 四协议分派（graphql/rest→IGraphQLEngine、rpc-proxy→IRpcServiceInvoker、http-raw 显式拒绝）→ `ReplayVarExtractor` 变量再生 + nop-match 响应模板与 expected CSV 校验（期望行按"同行最后一次写"的净效果合并）

## 装配与配置

- 自动装配入口：VFS autoconfig 目录下的 nop-devtools-recorder.beans（指向 recorder-defaults beans XML）；全部 bean 由 `nop.devtools.recorder.enabled` 门控。
- 控制面：`nop.devtools.gateway.enabled=true` 时 `DevToolsGatewayConfig` 初始化从 IoC 按类型发现 `IRecordingGatewaySpi`/`ICaptureMediaStoreSpi`（Phase 5 补缺接线）并挂接 `record.*` 六方法。
- 装配环注意：`nopRecordingOrmCollector` 对 `nopTransactionTemplate` 使用 `ioc:lazy-property`（orm-defaults collect-beans 在 session factory 装配期收集拦截器，构造期 ref 会形成自等待环，与 `nopDefaultTransactionListener` 同款处理）。
- 配置项见 `NopRecorderConfigs`（`nop.devtools.recorder.*`：内存预算、条目上限、会话数上限、drain/sealed 超时、http-raw body 捕获模式与截断上限等）。
- 导出目录白名单（T-4c）：`record.export` 的 `bundleDir` 归一化后必须位于 `nop.devtools.recorder.export-root-dir`（默认 target 下的 recording-bundles 目录，相对进程 cwd）之下，`..`/绝对路径/符号链接逃逸一律 `nop.err.devtools.recorder.export-dir-outside-root` fail-closed 拒绝。会话配额（T-4d）：所有终态（SEALED/ABORTED/EXPORTED/EXPIRED）路径回收 `activeSessionCount` 并按需移除会话表条目；EXPORTED/ABORTED 立即回收，SEALED 由 reaper 按 `sealed-retention-ms` 回收。

## 后端 E2E 测试（回归锚点）

以下测试在真实 IoC/H2 内通过 `DevToolsGatewayHandler` 直驱网关控制面并执行录制/导出/回放；不经过浏览器、真实 WS 网络或前端 DevSession，不能作为这些链路的验证证据。

`src/test/java/io/nop/devtools/recorder/TestRecordingFullChainE2E`（`@NopTestConfig` 真实 IoC + H2）：IoC 装配面断言 → WS `session.attach(capabilities)`/`record.start` → 经真实 `RecordingHttpServerFilter` + `GraphQLWebService` 管道（多播 logger）执行预置行读取 + 主表序列 PK 插入 + 子表外键插入 + 查询 + 更新五步 → 条目断言（载荷/前后镜像/SQL 轨迹/serverSeq 单调）→ `record.stop`/`record.export`（bundle 结构 + checksums + 血缘变量化）→ 清空业务表 + 序列游标回拨后 `IRecordingBundlePlayer.replay` 零手改通过（预置行 preserve-pk、回放再生主键与子表外键动态对齐、序列游标越过预置 PK）。

## 已知边界（诚实登记）

- WS 网络传输、真实浏览器与前端 DevSession 整链：控制面协议由 `nop-devtools-gateway` 测试覆盖，e2e 经 `DevToolsGatewayHandler` 直驱同一 handler 代码路径；`record.export` zip-base64 形态与 `capture.upload(kind=session)` 载荷合并已有本模块测试，但不证明真实浏览器/WS 端到端；真实往返已由全栈 trace recorder 路线图实证（R2-R5，2026-12-31 收口）：真实 Quarkus HTTP 宿主 + 浏览器 WS + ERP E2E 面板闭环均有证据包（ai-dev/audits/evidence/fullstack-trace-recorder/）。
- **`nop-id` 请求关联契约**：值是浏览器或调用方生成的请求标识，只从请求头 `nop-id` 读取并保存到请求上下文；缺头时上下文、录制 span 与日志关联字段均为 null，不以入口 `serverSeq`、entrySeq 或新生成值兜底。录制捕获器不向响应写 `nop-id`；`DevToolsCorsFilter` 的响应暴露头严格为 `traceparent,nop-server-seq`，`nop-id` 仅在入站请求允许头中列出。录制载荷、序号与导出格式继续保留。
- `http-raw` 协议步骤无法离线确定性回放（`kind=http-raw-step` + `severity=blocking-for-h2` captureGap，gap 含 `bodyCaptured` 标记）；非 JSON/二进制 body 不做结构化捕获（截断登记）。
- `/px/*` 代理请求体已捕获：runProxy 把原始 ApiRequest 写入 ctx 属性（`nop.rpc.request`），logger 脱敏（`RecordingPayloadMask` 敏感字段掩码）后入条目 `requestBody`，装配器合并为 rpc-proxy 步骤的 `request.data` 并从 `/px/{svc}/{op}` 路径解析 `serviceName/serviceMethod`，回放经 `IRpcServiceInvoker` 分派（本地分派 invoker 由应用装配——平台不预定义 `nopProxyRpcServiceInvoker`）。
- http-raw 请求体捕获：三态配置 `nop.devtools.recorder.http-raw-body-capture`=auto/on/off（默认 auto——按实现类名探测 Vert.x 等缓冲体容器；探测不命中**绝不读取**一次性流）+ 截断上限 `nop.devtools.recorder.http-raw-body-max-chars`（默认 64K，截断登记 `http-raw-body-truncated`）。捕获结果随入口条目落账：`requestBody`（JSON 体按字段脱敏）或 `requestBodyCaptureGap` 说明字段。
- 平台序列游标实体（`NopSysSequence`）的取号推进为再生性状态，装配器排除出期望/夹具层，由回放序列管理器推进。

## 相关文档

- 承载计划与设计基线：见 ai-dev 计划/设计区（fullstack-recording-replay-design，docs-for-ai 边界规则不直链）
- 控制面协议与网关装配：见 ai-dev 设计区 nop-devtools-gateway design 与 `02-core-guides/debugging-and-diagnostics.md`

## 运行说明（最小闭环，命令可直接复制）

1. 启动宿主（真实 Quarkus HTTP，例子为 ERP app——外部仓 nop-app-erp 提供 ReplayDriver biz；需 `-Dnop.devtools.gateway.enabled=true -Dnop.devtools.recorder.enabled=true`，启动命令全文（ai-dev 计划区 plan 2728 现状盘点同款）：`java -Dfile.encoding=UTF8 -Dquarkus.profile=dev -Dquarkus.http.port=18119 -Dquarkus.http.host=127.0.0.1 -Dquarkus.datasource.jdbc.max-size=20 -Dnop.graphql.schema-introspection.enabled=true -Dnop.devtools.gateway.enabled=true -Dnop.devtools.recorder.enabled=true -jar <app>/quarkus-run.jar`）。
2. 开录制（WS 控制面）：`ws://<host>/ws/devtools-gateway` 上 `session.attach`（token + `devtools:debug`/`devtools:record` 权限）→ `record.start {recordingSessionId}` → 服务端返回 UUID `recordingSessionId`。
3. 业务请求带录制归属头：`nop-record-session: <uuid>` + `nop-id: <调用方请求标识>`（缺 nop-id 时 requestId 为 null，不兜底）。
4. 停止与导出：`record.stop` → `record.export {format:"bundle-dir-ref"}` → 返回 `bundleDirRef`（注意键名，面板已做 bundleDir/bundleDirRef 容错）。
5. 回放：`mutation{ ReplayDriver__replay(bundleDir:"<dir>") }`（ERP ReplayDriver biz；返回含 allMatched/stepCount/captureGaps 摘要）。
6. 脱敏：前端请求/导出数据在页面内经 redactData 先行脱敏（flux-test-driver kernel，in-page）。7. 读 captureGaps：`record.status` 返回 truncated/droppedCount/limitWarning；bundle manifest `captureGaps` 明细（常见：`http-raw-body-truncated`、`rollback-step-skipped`、`partial-before-image`、`raw-jdbc-write`、`http-raw-step blocking-for-h2`）。
8. 无 trace 的前端错误解释：未开录制（或无匹配会话）时请求正常处理但无条目——短路契约 activeSessionCount==0；前端错误→trace 需 `nop-id` 关联 + 面板归因（R5.1 面板）。

边界声明：多 worker 业务表数据隔离是测试 fixture 约定（前缀 + 生命周期清理），recorder 只负责采集归属隔离——操作细节见 nop-entropy-e2e/README.md（worker 数据隔离）。