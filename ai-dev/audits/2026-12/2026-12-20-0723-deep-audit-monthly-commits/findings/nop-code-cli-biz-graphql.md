# nop-code-cli-biz-graphql 审查结果

## 范围与覆盖
- 读取的 patch 文件：
  - `html/modules/nop-code_nop-code-cli.patch`（1323 行，12 个文件，全部新增）——完整读完
  - `html/modules/nop-service-framework_nop-biz.patch`（1168 行，13 个文件）——完整读完
  - `html/modules/nop-service-framework_nop-graphql.patch`（476 行，10 个文件）——完整读完
  - `html/modules/nop-service-framework_nop-gateway.patch`（15 行，仅注释变更）——完整读完
- 未覆盖/跳过：无。nop-gateway 批次仅 4 行注释，无可审逻辑。
- 复核了批次外关联实现以确认影响面：`nop-observability` 的 `TraceBizActionDecorator` / `OtelTraceFacade` / `OtelTraceScope`，`nop-api-core` 的 `NoopTraceFacade` / `TraceScope`，以及本机 `opentelemetry-context-1.63.0.jar` 中 `ThreadLocalContextStorage$ScopeImpl.close()` 的字节码。

## Findings

### [Major] F-nop-code-cli-biz-graphql-01 `@InjectValue` 标在 private 字段上，`nop.trace.biz-span.enabled` 开关完全不生效
- 位置：`nop-service-framework/nop-biz/src/main/java/io/nop/biz/decorator/TraceBizActionDecoratorCollector.java:31-32`（HEAD）
- 证据：
  ```java
  @InjectValue("@cfg:nop.trace.biz-span.enabled|true")
  private boolean enabled = true;
  ```
  `nop-kernel/nop-core/src/main/java/io/nop/core/reflect/impl/ClassModelBuilder.java:413-414`：
  ```java
  if (Modifier.isPrivate(fld.getModifiers()))
      continue;
  ```
  测试只在构造后直接调用 setter：`TestBizTouchSpanRuntime.java:158`、`TestTraceBizActionDecoratorCollector.java:70` 均为 `collector.setEnabled(false);`。
- 问题：复核已知事实成立。字段被 `ClassModelBuilder` 跳过，容器装配 `nopTraceBizActionDecoratorCollector`（`biz-defaults.beans.xml:55-56`）时不会注入，`enabled` 恒为 `true`。影响：(1) 设计文档 `trace-observability-design.md:111` 与 Plan 2634 第 107 行「开关端到端」声明与代码不符，运维无法关闭 biz action span；(2) 该开关是下条热路径开销与 F-09 分配的唯一卸压阀，现不可用；(3) `setEnabled` 没有对应 `@InjectValue`/setter 注解，是只对测试有效的后门。同类写法全仓仅再检出 1 处（不在本批次）：`nop-dev-tools/nop-devtools-recorder/.../TouchLedgerActionDecoratorCollector.java:39-40` 的 `@InjectValue("@cfg:nop.devtools.recorder.touch-ledger.max-entries|10000") private int maxEntries`，同一缺陷。
- 建议：字段改为 package-private 或 `protected`，或把 `@InjectValue` 移到 `setEnabled(boolean)` 上；补一条从容器取 bean 并以配置值断言 `isEnabled()==false` 的回归测试；同步修复 `TouchLedgerActionDecoratorCollector`。

### [Major] F-nop-code-cli-biz-graphql-02 ThreadLocal trace scope 在「完成线程」关闭，请求线程的 trace 状态永不恢复
- 位置：`nop-service-framework/nop-graphql/nop-graphql-core/src/main/java/io/nop/graphql/core/web/GraphQLWebService.java:128,144-151`（HEAD）
- 证据：
  ```java
  spanHolder[0] = TraceFacadeProvider.instance().startSpan("graphql.operation", spanAttrs); // 请求线程 makeCurrent
  return engine.executeGraphQLAsync(context).thenApply(...)
          .exceptionally(...)
          .whenComplete((v, e) -> {
              if (spanHolder[0] != null) { ... spanHolder[0].close(); }   // 完成线程
  ```
  `OtelTraceFacade.java:210-212`：`Span span = builder.startSpan(); Scope scope = span.makeCurrent();`
  `opentelemetry-context-1.63.0` `ThreadLocalContextStorage$ScopeImpl.close()` 字节码：`storage.current()` 与 `toAttach` 做 `if_acmpne` → 不等则 `ldc "Trying to close scope which does not represent current context. Ignoring the call."` 并直接 return。
  `NoopTraceFacade.java:28-33,111-119`：`STATE.set(next)` / `close(){ STATE.set(prev) }`，`LocalState(traceId, spanId, prev)` 为链表。
- 问题：只要 `executeGraphQLAsync` 返回的 stage 不是在调用线程上完成（异步 biz action 的常态），scope 的 close 就落在另一线程：
  - OTel 路径：请求线程的 ThreadLocal<Context> 永久停留在已结束的 `graphql.operation` span 上。该线程后续所有 `startSpan` / `currentTraceId()` 都挂到上一个请求的 trace —— 结构化日志的 traceId 与父子关系跨请求串号。
  - Noop 路径（未注册 nop-observability 或 OTel 不可用）：请求线程 `STATE` 停在 `next`，每次未关闭的 span 让 `prev` 链多一节且不释放（长生命周期线程上无界增长）；同时完成线程的 `STATE` 被改写为请求线程的 `prev`，反向污染。
  同族缺陷：`nop-observability/.../TraceBizActionDecorator.java:44-55`（由本批次 collector 挂到**每个** biz action 上）在 `ret instanceof CompletionStage` 时于 `whenComplete` 中 `scope.close()`，触发频率更高（每个异步 action 一次）。该文件属 nop-observability 批次，请 lead 与对应审查员合并。
- 建议：scope 的 open/close 必须同线程。同步段用 try/finally 立即关闭「入口」scope；异步阶段需要延续 trace 时，在回调线程用 `captureScope()` 快照 + 在回调线程内 `attach` 一个新 scope（或改用 OTel `ContextWrappers`/`wrapStage` 做 context 传播），不要把入口 scope 传给另一线程关闭。补一条「完成线程 ≠ 调用线程」的回归测试，断言调用线程 `currentSpanId()` 回到进入前的值。

### [Minor] F-nop-code-cli-biz-graphql-03 边界 span 在主失败路径上不会 `recordError`
- 位置：`GraphQLWebService.java:139-151`（HEAD）
- 证据：
  ```java
  }).exceptionally(e -> {
      logGraphQLResult(beginTime, null, e, ctx);
      return responseBuilder.apply(engine.buildGraphQLResponse(null, e, ctx), ctx);
  }).whenComplete((v, e) -> {
      if (spanHolder[0] != null) { if (e != null) spanHolder[0].getSpan().recordError(e);
  ```
- 问题：`exceptionally` 已把异常恢复为正常返回值，`whenComplete` 收到的 `e` 为 null；只有 `responseBuilder` 自身再抛错才会标注。行 121 注释「recordError 标注异常/错误码路径」与实际不符；执行失败与业务错误（`res` 含 errors）的 span 全部呈现为成功。
- 建议：在 `thenApply` 中按 `res.getErrorCode()`/errors 判定并 `recordError`，在 `exceptionally` 中先 `recordError(e)` 再构造响应；`whenComplete` 只负责 close。

### [Minor] F-nop-code-cli-biz-graphql-04 `logGraphQLResult`/`logRpcResult` 对 `context == null` 提前返回，解析期失败不再进审计日志
- 位置：`GraphQLWebService.java:206-209,193-196`（HEAD）
- 证据：
  ```java
  protected void logGraphQLResult(long beginTime, GraphQLResponseBean result, Throwable exception, IGraphQLExecutionContext context) {
      if (context == null)
          return;
  ```
  调用点 `:156` `logGraphQLResult(beginTime, null, e, context);` 位于同步 catch，`context` 可能为 null（body 非法 JSON 时 `:104` 抛出早于 `:109`）。
- 问题：改造前是 `graphQLLogger.runIfPresent(logger -> logger.onGraphQLExecute(context,...))`，null context 也会下发给 `IGraphQLLogger`（如 `GraphQLAuditLogger`）。现在畸形请求/解析失败这类最需要审计的事件被静默丢弃，属行为回退。
- 建议：去掉 null 守卫，或仅在 logger 明确不支持 null context 时跳过；确认 `GraphQLAuditLogger.onGraphQLExecute` 对 null context 的处理。

### [Minor] F-nop-code-cli-biz-graphql-05 MDC `nop-module` 只覆盖 `action` 类型，且嵌套调用是「移除」而非「恢复」
- 位置：`nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizObjectBuilder.java:332-336,391-401`（HEAD）
- 证据：
  ```java
  if (opType == GraphQLOperationType.action) {
      actions.put(actionModel.getName(), buildServiceAction(bizObj, actionModel));   // 仅此分支 wrapModuleScope
  } else {
      GraphQLFieldDefinition op = buildActionOperation(bizObj, actionModel);          // query/mutation 未包裹
  ...
  org.slf4j.MDC.put(ApiConstants.MDC_MODULE, moduleId);
  try { return action.invoke(req, sel, ctx); }
  finally { org.slf4j.MDC.remove(ApiConstants.MDC_MODULE); }
  ```
- 问题：(1) GraphQL query/mutation（远程主路径）的 serviceAction 不经 `wrapModuleScope`，logback/log4j2 pattern 中的 `module=%X{nop-module}` 对这些请求恒空，与 Plan 2627「biz 动作执行期间 MDC」口径不一致；(2) A 模块 action 内部调用 B 模块 bizObj 时，内层 finally 直接 remove，外层剩余执行期的 module 值丢失；(3) 异步 action 返回 stage 后立即 remove，异步段日志无 module。
- 建议：把 `wrapModuleScope` 下沉到 `BizObjectBuildHelper.decorateAction`（与 trace decorator 同层，覆盖全部 operation）；finally 改为保存旧值后 `MDC.put(prev)`/`remove`；异步路径用 `captureScope`/context 传播。

### [Minor] F-nop-code-cli-biz-graphql-06 CLI 引导期 `InvalidPathException` 未被捕获，破坏「单行诊断 + 退出码契约」
- 位置：`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeCliMain.java:74-80`、`BootstrapOptions.java:182-184`（HEAD）
- 证据：
  ```java
  try { options.validate(); } catch (NopException e) { ...; return EXIT_USAGE; }   // 仅捕 NopException
  ...
  private static Path toAbsolutePath(String raw) { return Path.of(raw).toAbsolutePath().normalize(); }
  ```
- 问题：`Path.of` 抛 `InvalidPathException`（Windows 上 `<>:"|?*` 等非法字符即可触发，Linux 上为 NUL）。该异常从 `run()` 逸出，`main` 未捕获 → JVM 默认处理器向 stderr 打印完整堆栈、退出码 1，与类注释声明的「`--db` 语法错误 = 2、诊断单行、无 `--stacktrace` 不打堆栈」相悖。`src/main` 下无任何 `InvalidPathException` 处理。
- 建议：`toAbsolutePath` 捕获 `InvalidPathException` 转为对应 `ErrorCode` 的 `NopException`（`.param("path", raw)`）；`IndexCommand.resolveProjectPath` 与 `ExportCommand` 的 `Path.of` 同样处理。

### [Minor] F-nop-code-cli-biz-graphql-07 `--out` 非覆盖写入的 TOCTOU 与 `ATOMIC_MOVE` 替换语义
- 位置：`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/ExportCommand.java:192-195,218`（HEAD）
- 证据：
  ```java
  if (Files.exists(target) && !force) { throw new NopException(ERR_CLI_OUTPUT_EXISTS)... }
  writeAtomically(target, bytes);
  ...
  Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);   // 无 REPLACE_EXISTING
  ```
- 问题：存在性检查与 move 之间有竞态；且 JDK `Files.move` 文档明确：指定 `ATOMIC_MOVE` 时「其余选项被忽略，若目标已存在是替换还是失败由实现决定」。在 Linux rename 语义下并发/同名的既有文件会被静默覆盖，`--force` 的保护承诺可被绕过。
- 建议：非 force 路径改用 `Files.createLink`/`Files.move(temp, target)`（不带 ATOMIC_MOVE，目标存在即 `FileAlreadyExistsException`），或先 `Files.newByteChannel(target, CREATE_NEW)` 占位后再原子替换。

### [Minor] F-nop-code-cli-biz-graphql-08 实体 Input 类型按参数名 `data`/`common` 推演，`batchModify` 的主键与变更标记可能不在 Input 字段内（待确认）
- 位置：`nop-service-framework/nop-biz/src/main/java/io/nop/biz/impl/BizModelToGraphQLDefinition.java:453-458,486-489`（HEAD）
- 证据：
  ```java
  static final Set<String> ENTITY_PATCH_ARG_NAMES = Set.of("data", "common");
  private boolean isEntityPatchArg(BizActionArgModel argModel, ISchema schema) {
      if (!StringHelper.isEmpty(getArgBizObjName(schema))) return true;
      return ENTITY_PATCH_ARG_NAMES.contains(argModel.getName());
  ```
  `CrudBizModel.java:1454,1464-1465`：`Object id = getId(item, dao()); ... String chgType = DaoHelper.getChangeType(item);`
  `EntityGraphQLInputTypeBuilder.isInputProp`：仅收 `insertable||updatable` 属性。
- 问题：`batchModify(data: [{Obj}Input])` 的每个元素运行时需要携带实体主键（判定新增/更新）与 change-type 标记键，而 Input 类型字段集是否含主键、是否含该标记键未保证。若缺失，GraphQL 校验会拒绝带 `id` 的 `data` 元素，或把标记键丢弃导致全部走 update 分支。另外 `BizObjectBuildHelper.java:72` 以 `typeRegistry=null` 调用，`BizModelToGraphQLDefinition.java:488` 会 `new TypeRegistry()` 把定义注册进一次性实例（靠 `BizObjectBuilder` 的后处理二次物化才落到真实 registry，属隐式依赖）。
- 待确认：打开 `nop.graphql.dump-schema-enabled` 导出 schema，检查 `{Entity}Input` 是否含主键与 `DaoHelper.getChangeType` 读取的键；用 GraphQL 文档（而非 Java 直调）对 `batchModify` 传含主键的 `data` 跑一遍 `TestGraphQLCrudSemantics`。
- 建议：Input 字段集显式并入主键属性与 change-type 键；`applyEntityInputTypes` 的 `typeRegistry==null` 分支直接 return 而不是造临时 registry。

### [Minor] F-nop-code-cli-biz-graphql-09 biz action 热路径：追踪关闭时仍分配属性 Map，且 `startSpan` 在 try 之外
- 位置：`nop-observability/.../TraceBizActionDecorator.java:39-45`（由本批次 `TraceBizActionDecoratorCollector.java:57,68` 对每个 biz action 安装）；`CacheActionDecorator.java:53,76-84`
- 证据：
  ```java
  Map<String, Object> attributes = new HashMap<>();
  put(attributes, TraceAttributes.ATTR_BIZ_METHOD, bizMethod); ... ATTR_TENANT_ID ...
  var scope = TraceFacadeProvider.instance().startSpan(bizMethod, attributes);
  try { Object ret = action.invoke(request, selection, context); ...
  ```
- 问题：collector 恒为 enabled（见 F-01），因此每个 biz action 调用都分配一个 `HashMap` + 3 次 `put` + `TraceAttributes.currentTenantId()` 的 ThreadLocal 读取，即便门面是 `NoopTraceFacade`（不读 attributes）。`startSpan` 在 try 之外：门面自身若抛异常（如 OTel 构造失败未被 `OtelTraceFacade` 吞掉），业务 action 不会执行——追踪故障影响业务。`CacheActionDecorator` 每次命中/未命中都执行 `ctx.getContext().getAttribute(...)`，开销为 Map 查找，可接受。
- 建议：门面增加 `isNoop()`/`isRecording()` 判定，no-op 时直接返回原 action；`startSpan` 移入 try，catch 后 rethrow 业务异常、追踪异常仅记日志；修复 F-01 使开关真正可用。

### [Nit] F-nop-code-cli-biz-graphql-10 import 分组/内联 FQCN
- 位置与证据：
  - `CacheActionDecorator.java:79` `io.nop.api.core.context.IContext context = ctx.getContext();`（应 import）
  - `BizObjectBuildHelper.java:22-24` `import java.util.function.Function;` 夹在 `io.nop.*` 与 `java.util.*` 之间且未按组空行
  - `BizObjectBuilder.java:25` `import io.nop.api.core.ApiConstants;` 插在 `io.nop.core.*` 之后
  - `DevTraceBizModel.java:10-11` `Name` 排在 `Optional` 之后；`:40` `new java.util.HashMap<>()`
  - `GraphQLWebService.java:122,125,130` `java.util.HashMap` / `io.nop.api.core.context.IContext` / `io.nop.api.core.trace.TraceFacade` 内联 FQCN，而同文件已 import `TraceFacadeProvider`/`TraceScope`
- 建议：按 AGENTS.md 分组整理，或改为同文件一致的 import。

### [Nit] F-nop-code-cli-biz-graphql-11 文档仍写旧执行器名 `defaultWorkExecutor`
- 位置：`docs-for-ai/02-core-guides/service-layer.md:390`
- 证据：`缺省执行器 bean `defaultWorkExecutor` 必须存在`；代码 `BizConstants.java:40` = `"nopDefaultWorkExecutor"`，`biz-defaults.beans.xml:178` `<bean id="nopDefaultWorkExecutor"`。
- 问题：bean 已改名，文档与代码矛盾（AGENTS.md「NopIoC」节之外的 service-layer 约定）。
- 建议：更新为 `nopDefaultWorkExecutor`。

### [Nit] F-nop-code-cli-biz-graphql-12 CLI 发布的系统属性 `nop.code.cli.data-dir` 无消费者
- 位置：`BootstrapOptions.java:30,111`（HEAD）
- 证据：`System.setProperty(SYS_DATA_DIR, dataDir.toString());`；全仓 `nop.code.cli.data-dir` 仅此一处出现。
- 建议：删除该属性，或补上文档说明其用途。

### [Nit] F-nop-code-cli-biz-graphql-13 span 属性 `operationName` 用 `String.valueOf` 会写入字符串 `"null"`
- 位置：`GraphQLWebService.java:123`（HEAD）
- 证据：`spanAttrs.put("operationName", String.valueOf(request.getOperationName()));`
- 建议：null 时跳过 put。

## 已核对无问题项
- 生成文件：4 个 patch 未触及任何 `_` 前缀文件或 `_gen/`；`biz-defaults.beans.xml` 为手工维护的 beans 定义。
- 错误处理：CLI 全部走 `NopException` + `ErrorCode`（`NopCodeCliErrors`，英文消息）或 picocli `ParameterException`；仅 `IllegalStateException` 用于「bean 不可用」类编程错误，消息英文；无裸 `RuntimeException`（`ResourceDepsCommand` 的 `catch (RuntimeException e)` 仅告警后原样 rethrow）。biz/graphql 新增错误码均为 `ErrorCode.define`。
- `System.out`/`printStackTrace`：nop-code 非 CLI 模块 `src/main` 零命中；CLI 的 payload 统一经 `spec.commandLine().getOut()`（默认 stdout），诊断走 `getErr()`，符合「stdout 仅一份 JSON」契约；`--stacktrace` 才打堆栈。
- CLI 路径安全：`indexId` 正则 `^[A-Za-z0-9][A-Za-z0-9_-]{0,35}$` + Windows 保留名，作为 artifact 目录首段无穿越面；`--project` 经 `toRealPath`；`--out` 为操作者本机路径；`--db` 凭据扫描覆盖 `//user:pwd@host`、`;`/`?`/`&` 分隔的 `user|username|password|passwd|pwd` 键（大小写无关）。
- CLI 子进程/资源：无子进程；`writeAtomically` 失败清理临时文件并把清理异常 `addSuppressed`；目录可写性在容器启动前校验；`--help/--version` 短路不启动容器。
- 装饰器链：`IActionDecoratorCollector` 新重载均为 `default` 委托旧重载，二进制兼容；`buildFetcher` 同步 `field.setServiceAction(action)` 修复本地调用绕过装饰器；`decorators.sort(OrderedComparator)` 保持顺序；span 不会吞业务异常（sync 路径 `catch Throwable` → rethrow）。
- `BizObjectManager` 全局缓存注册幂等化无并发回归（`getCache(name) != bizObjCache` 判断后注册）。
- `GraphQLWebService` 多播 logger：每个 logger 独立 try/catch，单个 logger 异常不影响响应；按 `IOrdered.order()` 排序；`requestBuilder.get()` 移入受保护路径保证 `binder.close()`。
- `TypeRegistry.registerType` 的 `isDebugEnabled()` 守卫、`GraphQLSourcePrinter` 变量定义补括号、`JsonRpcWebSocketHandler` `lastInboundAt` 改名（volatile 保留、三处写入一致、`>0` 判定保留）、`BufferedStreamingPublisher` off-by-one 注释与代码自洽：均无问题。
- 错误码重命名（`entity-with-same-key-already-exists`、`unknown-cancel-method`）已核对 `nop-cli-core` en/zh-CN i18n 均有对应键，且修复了原先重复的 code id。
- `IGraphQLEngine.newGraphQLContextForParsedRequest` 新增 `context.setRequest(request)` 为接口 default 方法内调用 `IServiceContext.setRequest(Object)`，无需列实现回归面。
- 测试：nop-code-cli 有 20 个测试类覆盖退出码/引导/db 规格/indexId/export/resource-deps；nop-biz 有 `TestBizTouchSpanRuntime`、`TestBizActionModuleMdc`、`TestDevTraceQuery`。缺口已并入 F-01（配置注入路径）与 F-02（跨线程 scope）。

## 统计
- Blocker: 0, Major: 2, Minor: 7, Nit: 4
