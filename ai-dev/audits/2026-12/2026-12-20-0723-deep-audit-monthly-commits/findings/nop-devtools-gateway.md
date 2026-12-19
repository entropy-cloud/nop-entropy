# nop-devtools-gateway 审查结果

## 范围与覆盖
- 读取的 patch 文件：
  - `html/modules/nop-dev-tools_nop-devtools-gateway.patch`（2886 行，分 3 块完整读完；全部为新增文件）
  - `html/modules/nop-dev-tools_nop-xlang-debug-web.patch`（171 行，完整读完）
- 未覆盖/跳过：无。宿主端点适配器（`nop-quarkus-web` / `nop-spring-web-starter` 的 `DevToolsGatewayWebSocketEndpoint`）与 `nop-devtools-recorder` 的 SPI 实现不属于本批次，仅作为调用方/被调用方上下文核对，其自身问题只做交叉引用。
- 未触及任何 `_` 前缀生成文件或 `_gen/`（`git diff --name-only` 核对为空）。

## Findings

### [Major] F-nop-devtools-gateway-01 sessionId 由客户端指定且可重复 attach，导致跨用户会话劫持
- 位置：`nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/ws/DevToolsGatewayHandler.java:127-137`、`ws/DevToolsSessionManager.java:90-98`、`ws/DevToolsGatewayRuntime.java:155-160`
- 证据：
  ```java
  // DevToolsSessionManager.attach
  DevToolsSession existing = sessions.putIfAbsent(sessionId, created);
  if (existing != null && !existing.isClosed())
      return existing;                       // 直接返回他人现存会话
  // DevToolsGatewayRuntime.createSession
  boundContexts.put(sessionId, userContext);  // 覆盖原会话的用户上下文
  boundConnections.put(sessionId, wsSession); // 覆盖原会话的连接绑定
  ```
- 问题：`session.attach` 的 `sessionId` 完全由客户端提供，不做唯一性校验。已持有 `devtools:debug` 的用户 B 若得知/猜到用户 A 正在使用的 sessionId，attach 后会拿到 A 的 `DevToolsSession` 对象：B 的 handler `boundSession` 指向 A 的会话，可对 A 的拦截帧执行 `intercept.resolve`、`session.detach` 摘除 A 的会话（触发 `onSessionEnded` 中止 A 的录制）；同时 `boundContexts` 被 B 的上下文覆盖，A 后续 `log.emit`/`resolve` 的权限校验改用 B 的身份。`ERR_DEVTOOLS_SESSION_EXISTS` 已定义但全仓无引用。
- 建议：sessionId 不存在且未被占用时才允许创建（`computeIfAbsent` 原子化）；已被其他连接占用时抛 `ERR_DEVTOOLS_SESSION_EXISTS`，或改由服务端生成 sessionId 并在 `DevToolsSession` 上记录持有连接，所有操作校验「调用连接 == 持有连接」。

### [Major] F-nop-devtools-gateway-02 用户身份取自客户端消息体而非握手头，且 attach 参数未做 schema 校验
- 位置：`nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/ws/DevToolsGatewayHandler.java:132`、`ws/DevToolsGatewayRuntime.java:135-143`
- 证据：
  ```java
  IUserContext userContext = runtime.extractUserContext(params); // params = WS 消息体
  ...
  return userContextExtractor.extractFromHeaders(headers);       // 名为 headers，实为客户端 JSON
  ```
- 问题：两个宿主端点适配器的 javadoc 与 `DevToolsGatewayRuntime` 注释均声称「从握手头提取用户上下文」，实际传入的是 `session.attach` 的 `params` 整包（未按 `sessionAttachParams` schema 校验，`attach()` 是 dispatch 中唯一不调用 `RpcCodec.requireValid` 的带参方法）。`IUserContextExtractor` 的契约是「请求头」，默认实现读 `Authorization`，但任何依赖可信反向代理注入头（如用户标识头）的实现在此都会被客户端伪造——攻击者可自造任意键值对。Spring/Quarkus 适配器均未把 `HandshakeRequest` 头传入 handler。
- 建议：在 `onOpen` 从 `HandshakeRequest` 读取真实握手头传给 handler，attach 时只使用该头部集合；若确需在消息体携带 token（浏览器 WS API 不能自定义头的场景），应限制为单一白名单键（如 `token`）并显式转成 `Authorization: Bearer`，参考 `DebugAuthenticator` 的做法；同时对 attach 参数执行 schema 校验。

### [Major] F-nop-devtools-gateway-03 拦截注册表/待决帧为全局共享，未绑定发起会话，任意会话可 resolve 他人帧
- 位置：`intercept/InterceptRegistry.java:17-36`、`intercept/InterceptFrameEngine.java:40,111,160-177`、`ws/DevToolsGatewayHandler.java:183-187`
- 证据：
  ```java
  // InterceptFrameEngine.resolve
  PendingFrame pending = pendingByEventId.get(eventId);
  if (pending == null) throw new NopException(ERR_DEVTOOLS_INTERCEPT_NOT_FOUND)...;
  boolean writeAction = "modify".equals(action) || "shortCircuit".equals(action);
  if (writeAction) permissionGuard.requireWritePermission(session);   // 只校验 resolve 方自己的权限
  ```
- 问题：
  1. `resolve()` 不校验 `session` 是否就是收到该帧的会话；`PendingFrame` 未记录目标 `DevToolsSession`。eventId = `requestId + ":" + phase`，requestId 为入口序字符串，可枚举。任一已 attach 会话（仅需 DEBUG）可对他人的帧下发 `continue`，持 `INTERCEPT_WRITE` 者可 `modify/shortCircuit` 他人业务请求的观测结果。
  2. `InterceptRegistry` 按 service 名全局登记，不区分会话：A 注册 url X 后，B 的录制命中 X 时帧被推给 B（B 从未注册），B 的业务请求线程阻塞至多 `intercept-default-timeout-ms`（默认 3s）才降级——A 可借此拖慢所有正在录制者的对应服务。
  3. 会话结束时不清理其注册（`unregisterAll` 全仓无调用方），注册表只增不减，属无界内存。
- 建议：注册与 pending 帧按 sessionId 归属；`resolve` 校验 `pending.ownerSessionId().equals(session.sessionId())`；触发时只向注册了该 service 的会话发帧；`dropSession` 时移除该会话全部注册与 pending 帧。

### [Major] F-nop-devtools-gateway-04 record.* 方法族不做参数 schema 校验与归属校验，`record.export` 透传 `options.bundleDir` 形成任意目录写入入口
- 位置：`nop-dev-tools/nop-devtools-gateway/src/main/java/io/nop/devtools/gateway/ws/DevToolsGatewayHandler.java:341-391`、`spi/IRecordingGatewaySpi.java:23-41`
- 证据：
  ```java
  private void recordExport(String id, Map<String, Object> params) {
      requireRecordPermission();
      IRecordingGatewaySpi spi = requireRecordingSpi();
      String recordingSessionId = RpcCodec.requireString(params, "recordingSessionId");
      Map<String, Object> options = params.get("options") instanceof Map<?, ?> m ? ... : Map.of();
      sendResult(id, spi.export(recordingSessionId, options));   // 无 requireValid，无调用者身份
  ```
  // 下游 RecordingGatewaySpi.export：new File(bundleDirPath)，bundleDirPath = options.get("bundleDir")
- 问题：`record.start/mark/status/stop/export/abort` 均未按 `methods.schema.json` 中已有的 `recordStartParams`/`recordExportParams` 等定义校验（仅 `record.resume` 做了），`options` 原样透传到 SPI。SPI 的 `mark/status/stop/export/abort` 签名不含调用者身份（owner/gatewaySessionId），实现侧无法做归属判断；任一持 `devtools:record` 的用户可对他人录制会话（UUID id）执行 stop/abort/export。`export` 的 `bundleDir` 直达 `new File(...)`，等于让客户端指定服务器写目录（sink 在 recorder 批次，入口在本模块）。
- 建议：所有 record.* 参数执行 `RpcCodec.requireValid`；SPI 增加 `ownerUserId`/`gatewaySessionId` 参数并在实现侧 fail-closed 校验归属；`bundleDir` 不接受客户端路径，或限制为白名单根目录下的相对子路径并做规范化校验。

### [Minor] F-nop-devtools-gateway-05 `devtools:record:cross-user` 在网关从未校验，`META_ALLOW_CROSS_USER` 从未被置位
- 位置：`auth/DevToolsPermissions.java:35`、`ws/DevToolsGatewayHandler.java:339-349`
- 证据：
  ```java
  public static final String RECORD_CROSS_USER = "devtools:record:cross-user";
  // RecordingConstants: "网关 attach 时已核验 devtools:record:cross-user 才会置位"
  // grep META_ALLOW_CROSS_USER：main 代码只有读取，无 setMetadata
  ```
- 问题：常量仅用于 `isKnownPermission`，全仓无 `requirePermission(..., RECORD_CROSS_USER)`；recorder 侧注释声称网关已核验并置位，事实不符。当前效果是 fail-closed（跨用户恒被拒），但文档与代码矛盾，且 `REPLAY_OTHERS` 同样是只声明不使用。
- 建议：要么在 `record.start` 按 `RECORD_CROSS_USER` 置位 metadata，要么删除未使用的权限位并修正 recorder 注释。

### [Minor] F-nop-devtools-gateway-06 `DevToolsCorsFilter` 未在任何 IoC 容器注册，配置键无实际效果
- 位置：`cors/DevToolsCorsFilter.java:35-73`
- 证据：
  ```java
  /** ... 全仓此前无任何 CORS 设施，本过滤器即唯一来源。双开关 ... */
  public class DevToolsCorsFilter implements IHttpServerFilter {
  ```
  // grep：gateway 模块无 beans.xml；DevToolsCorsFilter 在 quarkus/spring 注册器与任何 xml 中均无引用
- 问题：两个宿主通过 `BeanContainer.getBeansOfType(IHttpServerFilter.class)` 发现过滤器，而本模块未声明 bean，`nop.devtools.cors.enabled=true` 不会生效。若后续注册：`Vary: Origin` 直接覆盖而非追加已有 Vary 值；`OPTIONS` 对任意路径短路（非仅 devtools 路径）；`allowedOrigins()` 每请求重新 split。安全面本身（精确白名单、拒绝 `*`、不发 credentials）核对通过。
- 建议：补 `beans.xml` 声明或删除该类与配置键；注册时 `Vary` 追加合并，并把作用域限制到 devtools 路径前缀。

### [Minor] F-nop-devtools-gateway-07 `ICaptureMediaStoreSpi` 为死接线，javadoc 与实现行为矛盾
- 位置：`spi/ICaptureMediaStoreSpi.java:8-11`、`ws/DevToolsGatewayRuntime.java:83-88`、`ws/DevToolsGatewayConfig.java:63-68`
- 证据：
  ```java
  /** ... {@code kind="session"} 等需要归档到录制侧对象存储的上传委派给本接口 */
  public interface ICaptureMediaStoreSpi { String store(...); byte[] load(String mediaRef); }
  // Handler.captureUpload: kind=session 分支直接走 runtime.recordingSpi()，mediaStoreSpi() 无任何调用方
  ```
- 问题：Config 从 IoC 发现并注入，但 main 代码无消费者；`DevToolsVfsStore.getMedia()` 同样无调用方。
- 建议：删除或接通；至少修正 javadoc。

### [Minor] F-nop-devtools-gateway-08 错误响应把错误码当作 message，`.param()` 细节全部丢失
- 位置：`ws/DevToolsGatewayHandler.java:434-437`、`protocol/RpcCodec.java:81-89`
- 证据：
  ```java
  send(RpcCodec.responseError(responseId, e.getErrorCode(), e.getErrorCode()));
  // NopException 构造：super(errorCode.getErrorCode()) —— getErrorCode() 返回 "nop.err.devtools.*"
  ```
- 问题：客户端收到 `code == message == "nop.err.devtools.permission-denied"`，`permission`、`detail`（schema 违例点列表）、`method` 等诊断参数不出站；Nop 平台约定用 `e.getMessage()`/描述。`responseError` 自身的 schema 校验若失败会在 `catch` 块内二次抛出，逸出 `onMessage`。
- 建议：message 取 `e.getMessage()`（英文默认描述）并附 `params` 子对象（需同步 rpcError schema）；`sendError` 内再包一层 try/catch 兜底。

### [Minor] F-nop-devtools-gateway-09 `ProtocolSchemas` 缺资源时 NPE，并以 `IllegalStateException` 逃逸
- 位置：`protocol/ProtocolSchemas.java:24-27,36`
- 证据：
  ```java
  String text = new String(ProtocolSchemas.class.getResourceAsStream(RESOURCE_ROOT + file)
          .readAllBytes(), StandardCharsets.UTF_8);
  } catch (java.io.IOException e) {
      throw new IllegalStateException("protocol schema snapshot unreadable: " + file, e);
  ```
- 问题：`getResourceAsStream` 返回 null 时抛 NPE 而非 `IOException`，错误消息不含文件名；`IllegalStateException` 不属模块错误码体系。另：schema 快照在 `src/main/resources/protocol/` 与 `src/test/resources/protocol/` 各有一份（README 称测试资源为快照），存在漂移风险；`ProtocolSchemas` javadoc 仍称快照位于 `src/test/resources`。
- 建议：null 检查后抛 `NopException(ERR_DEVTOOLS_PROTOCOL_INVALID).param("file", file)`；测试直接复用 main 资源，删除重复副本并修正注释。

### [Minor] F-nop-devtools-gateway-10 会话管理器 attach/sweep 非原子，`boundSession` 跨容器线程可见性未保证
- 位置：`ws/DevToolsSessionManager.java:90-98,117-127`、`ws/DevToolsGatewayHandler.java:44`、`intercept/InterceptFrameEngine.java:91,111`
- 证据：
  ```java
  DevToolsSession existing = sessions.putIfAbsent(sessionId, created);
  if (existing != null && !existing.isClosed()) return existing;
  sessions.put(sessionId, created);                 // check-then-act
  ...
  if (session.isExpired(now) && !session.isClosed()) { session.markClosed(); sessions.remove(session.sessionId()); ...
  private DevToolsSession boundSession;             // 非 volatile；onClose 与 onMessage 可能不同线程
  ```
- 问题：`sweepExpired` 的 `remove(id)` 可能误删检查后被同 id 新建/替换的会话（应 `remove(id, session)`）；`attach` 两步 put 并发下可互相覆盖；`boundSession` 在 `onClose`（容器线程）与 `onMessage` 间无 happens-before。`pendingByEventId.put(eventId, …)` 对重复 requestId 直接覆盖，前一个等待者只能等超时，且其 `finally` 会移除后者的条目。
- 建议：统一用 `compute` 原子化；`boundSession` 声明 `volatile`；pending 以 `putIfAbsent` 登记并在冲突时改用唯一 eventId（如追加序号）。

### [Minor] F-nop-devtools-gateway-11 拦截帧在业务请求线程同步阻塞等待 resolve
- 位置：`intercept/InterceptFrameEngine.java:113-116`
- 证据：
  ```java
  resolve = future.get(timeoutMs, TimeUnit.MILLISECONDS);   // 默认 3000ms
  ```
- 问题：`RecordingServiceBoundaryCollector.interceptBoundary` 在请求线程调用（其注释自述）。若宿主为 vert.x/reactive 事件循环线程，将阻塞事件循环至多 3s/帧；结合 F-03 的全局注册表，单个低权限会话即可放大为对所有录制者的影响。
- 建议：把裁决改为异步（返回 `CompletionStage<BoundaryVerdict>` 由织入层衔接），或至少把超时上限收紧并可配置到方法级。

### [Minor] F-nop-devtools-gateway-12 `putContent/getContent` 不转义路径段；`applyPatch` 非真实 RFC 6902
- 位置：`store/DevToolsVfsStore.java:172-203`、`intercept/InterceptFrameEngine.java:203-222`
- 证据：
  ```java
  public MediaRef putContent(String dir, String fileName, byte[] bytes) {
      String contentId = sha256(bytes);
      String path = dir + fileName;          // 无 escapeKey / 规范化
  ...
  case "replace", "add" -> targetMap.put(path, op.get("value"));   // "/a/b" 变成扁平键 "a/b"
  ```
- 问题：`putContent`/`getContent` 为 public，当前调用方 ledgerId 为 sha256 hex（安全），但 `DeadSurfaceBizModel.readBlob(ledgerId)` 的 id 若来自外部输入则可 `../` 读任意 `.json`（跨 nop-code 批次）。`applyPatch` 仅支持顶层键，注释称「最小 RFC 6902 子集」但带层级的 path 会被静默当作扁平键。
- 建议：`putContent/getContent` 内部强制 `escapeKey` 或 `normalize + startsWith(dir)` 校验；`applyPatch` 对含 `/` 的 path 显式拒绝或实现指针遍历。

### [Minor] F-nop-devtools-gateway-13 媒体上传无大小上限，`extractUserContext` 吞掉登录异常且无日志
- 位置：`ws/DevToolsGatewayHandler.java:209-255`、`ws/DevToolsGatewayRuntime.java:135-143`
- 证据：
  ```java
  } catch (Exception e) { return null; }   // NopLoginException 等被静默吞掉
  ...
  DevToolsVfsStore.MediaRef ref = store.putMedia(kind, mime, bytes);  // bytes 为整包 base64
  ```
- 问题：base64 整包解码 + SHA-256 + 全量写盘无长度限制，仅依赖容器 WS 帧上限；kind=session 分支的 `Base64.decode` 的 `IllegalArgumentException` 落入通用 `catch (Exception)`，返回「unhandled gateway error」。鉴权失败（token 无效 vs 缺失）不可区分且无审计日志（对比 xlang-debug-web 有 `auth-failed` 日志）。
- 建议：配置 `nop.devtools.gateway.max-upload-bytes` 并在解码前检查；`extractUserContext` 记录 warn（不含 token）；base64 解码失败映射 `ERR_DEVTOOLS_MEDIA_INVALID_BASE64`。

### [Nit] F-nop-devtools-gateway-14 代码风格与死代码
- 位置：`ws/DevToolsGatewayHandler.java:191-209,218-255,307`、`ws/DevToolsSession.java:102-104`
- 证据：
  ```java
  /**
   * capture.upload：媒体字节按 base64 解码后落 VFS ...     ← 孤立 javadoc（后接 recordResume 的 javadoc）
   */
  io.nop.devtools.gateway.spi.IRecordingGatewaySpi spi = runtime.recordingSpi();   // 行内 FQN 而非 import
  public static final int MAX_SPAN_QUERY_LIMIT = 1000;                               // 常量声明在类中部
  ```
- 问题：方法体内大量 `io.nop.*` 全限定名（`DevToolsGatewayRuntime` 亦然），违反导入分组惯例；`capture.upload` 的 javadoc 与方法分离；`DevToolsSession.sendEvent` 把发送失败映射为 `ERR_DEVTOOLS_SESSION_NOT_FOUND`（语义不符）；`DevToolsSession.hasPermission`、`InterceptRegistry.registrationCount` 无调用方；`DevToolsGatewayRuntime` 内 `RpcCodecHelper` 私有类只是对 `RpcCodec.event` 的无意义转发。
- 建议：整理 import 与注释位置，删除转发类与未用成员，发送失败使用专用错误码。

### [Nit] F-nop-devtools-gateway-15 （nop-xlang-debug-web）`ReplSourceValidator` 改 token 层判定核对通过，仅一处注释过期
- 位置：`nop-dev-tools/nop-xlang-debug-web/src/main/java/io/nop/xlang/debug/web/ReplSourceValidator.java:40-47`
- 证据：
  ```java
  if (token.getType() == XLangLexer.Async || token.getType() == XLangLexer.Await) throw ...
  if (token.getType() == XLangLexer.Identifier) { ... BANNED_IDENTIFIERS.contains(text) ... }
  ```
- 问题：已核对 `XLangLexer`（`model/antlr/gen`）中 `Async=94`、`Await=95`、`Identifier=120`，`Promise` 属 Identifier，判定覆盖等价于旧正则且消除了字符串/注释误拒；无绕过回归。仅类 javadoc 首段仍写「Promise/async 禁用」而错误消息把 `await` 也归入「Promise/async」——措辞问题。
- 建议：可选统一措辞。

## 已核对无问题项
- **开关默认值**：`nop.devtools.gateway.enabled`、`nop.devtools.cors.enabled` 均 `varRef(..., false)`；Quarkus 端点恒注册但在 `onOpen` 以 `DevToolsGatewayRuntime.instance()==null` 关闭连接；Spring 端点 `@ConditionalOnProperty(havingValue="true")` 无 `matchIfMissing` → 默认不注册。两处均 fail-closed。
- **鉴权 fail-closed**：`requirePermission` 在 checker 或 userContext 为 null 时抛 `ERR_DEVTOOLS_NO_AUTH`；`DevToolsGatewayConfig` 缺 extractor/checker 时装配 null 并 warn；`DevToolsGatewayConfig.order() = INITIALIZER_PRIORITY_IOC + 1` 保证 IoC 就绪。所有带副作用方法（log.emit/intercept.register/capture.upload/baseline.*/correlate/auditQuery）均先 `requireSession` + `requirePermission(DEBUG)`；record.* 先 `requirePermission(RECORD)`。
- **入站帧限制**：`onMessage` 拒绝入站 event 帧；所有请求经 `rpc-envelope.schema.json` 校验；未知方法显式 `ERR_DEVTOOLS_UNKNOWN_METHOD`。
- **路径穿越（baseline/media）**：`escapeKey` 把除 `[A-Za-z0-9-]` 外全部替换为 `_`（含 `.`），`..` 无法保留；`extensionFor` 只返回白名单扩展名。
- **写根目录**：`requireWriteRoot()` 在未配置 `nop.core.resource.dir-override-vfs` 时显式失败，不落到源码树。
- **资源关闭**：`readAll` 使用 try-with-resources；`DevToolsSessionManager.stopSweepTimer()` 在 `DevToolsGatewayConfig.destroy()` 调用并 `installSingleton(null)`；`DevToolsModelInitializer.destroy()` cancel 注册；sweep 线程为 daemon 且异常被捕获不会终止调度。
- **并发原语**：会话表、`boundContexts`、`boundConnections`、`pendingByEventId`、`InterceptRegistry` 均为 `ConcurrentHashMap`；`SpanCorrelator`/`InterceptAuditLog`/`DevToolsSession` 的可变状态均在监视器内；出站统一 `synchronized (wsSession)`；SPI 字段仅在初始化阶段写入。
- **有界缓冲**：log 环形缓冲、`SpanCorrelator`（256/1024）、`InterceptAuditLog`（1024）均有上限并如实上报 dropped 计数。
- **错误处理约定**：无裸 `RuntimeException`；错误码集中于 `NopDevToolsErrors`，`@Locale("zh-CN")`，异常消息英文；仅 F-09 一处 `IllegalStateException`。
- **Spring/Nop IoC 注解**：gateway 模块为纯 Java + `ICoreInitializer`（ServiceLoader 注册），无 `@Inject private`、`@Value`、`@Component` 扫描依赖；`@Component/@ConditionalOnProperty` 仅出现在 Spring 宿主适配器（该宿主本就是 Spring 应用）。
- **生成文件**：diff 未触及 `_` 前缀文件或 `_gen/`。
- **nop-xlang-debug-web**：`authenticateUser` 保留 `userId == null → null` 语义；`boundUser` 为 volatile，`NopLoginException` 路径下保持 null；`session.open` 仍以 `checker == null` fail-closed。导入顺序符合 `io.nop.* → 第三方 → java.*`。
- **测试配套**：`git diff --stat` 显示 gateway 测试 18 个文件（协议一致性、会话、forceDetach、录制接线、VFS store 等），debug-web 校验器有既有测试。

## 统计
- Blocker: 0, Major: 4, Minor: 9, Nit: 2
