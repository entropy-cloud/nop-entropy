# kernel-observability 审查结果

## 范围与覆盖
- 读取的 patch 文件（均用 read 工具完整读完）：
  - `html/modules/nop-kernel_nop-api-core.patch`（1320 行，分 2 块读完）
  - `html/modules/nop-kernel_nop-core.patch`（444 行）
  - `html/modules/nop-kernel_nop-commons.patch`（173 行）
  - `html/modules/nop-kernel_nop-xlang.patch`（355 行）
  - `html/modules/nop-kernel_nop-markdown.patch`（37 行）
  - `html/modules/nop-kernel_nop-record-mapping.patch`（22 行）
  - `html/modules/nop-observability.patch`（909 行）
- HEAD 源码核实：`OtelTraceFacade`、`TraceBizActionDecorator`、`TraceRpcServiceOnGraphQLInterceptor`、`SpanSummaryBuffer`、`app-observability.beans.xml`、`pom.xml`、`XplLibTagCompiler`、`ResourceComponentManager`、`BaseContext`、`DefaultExecutableExprCompiler`、`CoreInitialization`；OTel 1.58.0 jar 字节码（`ThreadLocalContextStorage$ScopeImpl.close`、`ValueString.toString`）。
- 未覆盖/跳过：nop-biz（`TraceBizActionDecoratorCollector`、`DevTraceBizModel`）、nop-http/nop-rpc 边界过滤器不在本批次，仅在相关处做交叉提示；未实际运行测试。

## Findings

### [Major] F-kernel-observability-01 出站 baggage「白名单/上限」三条兜底分支均原样放行全部 baggage
- 位置：`nop-observability/src/main/java/io/nop/observability/trace/OtelTraceFacade.java:316-341`
- 证据：
  ```java
  String allowed = AppConfig.var(CFG_BAGGAGE_ALLOWED_KEYS, DEFAULT_BAGGAGE_KEYS);
  ...
  if (whitelist.isEmpty())
      return current;          // L325: 白名单为空 → 不做任何过滤
  ...
  if (filtered.isEmpty())
      return current;          // L333: 白名单内无键 → 把白名单外的 baggage 全量注入
  ...
  if (total > MAX_PROPAGATION_HEADERS_BYTES)
      return current;          // L340: 超限 → 注释称「丢弃 baggage」，实际原样保留
  ```
- 问题：`filterBaggage` 在「白名单为空」「过滤后为空」「超 4KiB」三种情况下都返回未过滤的 `current`，随后 `propagator().inject` 会把**全部** baggage（含非白名单键，如会话/内部标识）写入出站头。契约（javadoc、`TraceFacade.injectToHeaders`、「超限保留 traceparent 丢弃 baggage」）与实现相反；安全上等价于白名单只对「至少含一个白名单键且未超限」的 baggage 生效。现有测试 `TestOtelTracePropagation#testInjectTraceparentAndBaggageWhitelist` 只覆盖「tenantId + foreignSecret」混合场景，未覆盖纯外来键与超限断言，故未暴露。
- 建议：三个分支统一改为 `Baggage.empty().storeInContext(current)`（去掉 baggage、保留 span context）；超限分支同样丢弃 baggage；补三条单测（纯外来键、空 allowed-keys、超限后 `headers.get("baggage")==null`）。

### [Major] F-kernel-observability-02 OTLP 导出用 SimpleSpanProcessor，在业务线程同步阻塞导出；exporter/provider 从不关闭
- 位置：`OtelTraceFacade.java:136-145`、`OtelTraceFacadeRegistrar.java:30-34`
- 证据：
  ```java
  .addSpanProcessor(SimpleSpanProcessor.create(SpanSummaryBuffer.instance()));
  if (AppConfig.varRef(s_loc, CFG_OTLP_ENABLED, Boolean.class, false).get()) {
      String endpoint = AppConfig.var(CFG_OTLP_ENDPOINT, DEFAULT_OTLP_ENDPOINT);
      providerBuilder.addSpanProcessor(SimpleSpanProcessor.create(
              OtlpGrpcSpanExporter.builder().setEndpoint(endpoint).build()));
  }
  // Registrar
  public void destroy() { TraceFacadeProvider.registerInstance(null); }
  ```
- 问题：`SimpleSpanProcessor` 在 `span.end()` 的调用线程上同步执行 `export`；`OtlpGrpcSpanExporter` 默认超时 10s，collector 不可达/慢时每个 span 结束都阻塞业务线程最多 10s（且经 `TraceBizActionDecorator` 每个 biz action 一个 span）。无超时配置、无失败隔离，违反「远程导出不得影响业务线程」。另外 facade 内建的 `SdkTracerProvider`/gRPC channel 在 `destroy()` 时不 `shutdown()`（facade 为私有字段，Registrar 也拿不到），容器重启/测试间泄漏 gRPC 线程。
- 建议：OTLP 路径改用 `BatchSpanProcessor`（配置 queue/timeout/exporter timeout），或至少显式 `OtlpGrpcSpanExporter.builder().setTimeout(...)`；`OtelTraceFacade` 暴露 `close()`（`SdkTracerProvider.shutdown()`，仅对自建实例），`destroy()` 调用；补「导出失败不影响业务线程」的回归测试。

### [Major] F-kernel-observability-03 async 路径在完成线程 close scope：OTel 侧 close 被忽略、no-op 侧污染工作线程 ThreadLocal
- 位置：`TraceBizActionDecorator.java:47-53`、`TraceRpcServiceOnGraphQLInterceptor.java:44-48`、`OtelTraceScope.java:35-43`、`nop-api-core/.../trace/NoopTraceFacade.java:110-119`
- 证据：
  ```java
  return stage.whenComplete((r, e) -> {        // 回调线程 ≠ startSpan 线程
      if (e != null) scope.getSpan().recordError(e);
      scope.close();                            // otelScope.close() / STATE.set(prev)
  });
  // OTel 1.58 ThreadLocalContextStorage$ScopeImpl.close():
  //   if (storage.current() != toAttach) { log FINE "Trying to close scope which does not
  //   represent current context. Ignoring the call." return; }
  ```
- 问题：`startSpan` 在调用线程 `makeCurrent()`，而 `close()` 在完成 `whenComplete` 的线程执行（异步 action 常在别的线程完成）。OTel 实现：close 被忽略 → 调用线程此后一直保持 biz span 为 current（后续 span 父链错误、span 状态归属错误，直到线程上其它 scope 恰好覆盖）。no-op 实现：`STATE.set(prev)` 写到**工作线程**的 ThreadLocal（把调用线程的前驱状态装到工作线程，线程池线程被污染），调用线程仍停留在已结束 span 的 traceId。`scope.getSpan()` 对 no-op 返回单例、`getTraceId()` 读当前线程而非 scope 自身，无法在回调线程正确标注。现有测试用 `completedFuture/failedFuture`（同线程完成）因此通过。
- 建议：async 路径在调用线程同步 `close()` scope（恢复上下文），span 的 `end()/recordError` 在回调中执行（即拆开「scope 关闭」与「span 结束」：`OtelTraceScope` 增加 `detach()`）；no-op 侧 `LocalTraceScope` 记录所属线程，跨线程 close 时仅 `end` 不改 ThreadLocal。补「future 在另一线程完成」的测试，断言调用线程 `currentTraceId()` 恢复、工作线程无残留状态。

### [Major] F-kernel-observability-04 SpanSummaryBuffer 用 `String.valueOf(AttributeValue)` 取属性，得到 `ValueString{...}` 形态
- 位置：`SpanSummaryBuffer.java:90-94`
- 证据：
  ```java
  span.getAttributes().forEach((key, value) -> {
      String k = key.getKey();
      if ("errorCode".equals(k)) errorCode[0] = String.valueOf(value);
      else if ("moduleId".equals(k)) moduleId[0] = String.valueOf(value);
  // OTel 1.58 io.opentelemetry.api.common.ValueString.toString():
  //   return "ValueString{" + "value=" + value + "}"   (javap 实测)
  ```
- 问题：OTel 1.5x 的 `AttributeValue<T>`/`Value<T>.toString()` 是 AutoValue 风格 `ValueString{value=Demo}`，因此摘要里的 `moduleId/bizMethod/errorCode` 全部带包装前缀，`DevTraceBizModel.spanSummaries` 按模块聚合/过滤会失配。该类无任何单元测试（nop-observability 测试目录仅 4 个 trace 测试）。
- 建议：改用 `value.getValue()`（OTel 1.58 `AttributeValue#getValue()`）并 `String.valueOf(result)`；补 `SpanSummaryBufferTest`（经 `SdkTracerProvider` + `SpanSummaryBuffer` 导出一条带属性的 span，断言字段值）。

### [Major] F-kernel-observability-05 公共 API/SPI：`TraceIdIndexProvider.registerInstance` 抛裸 `IllegalStateException`，与同族 Provider 约定不一致
- 位置：`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/errorstats/TraceIdIndexProvider.java:38-47`
- 证据：
  ```java
  public static void registerInstance(TraceIdIndex index) {
      if (replaced && index != null)
          throw new IllegalStateException("TraceIdIndexProvider already initialized");
      replaced = index != null;
      instance = index != null ? index : newTraceIdIndex();
  }
  private static boolean registryReplaced() { return replaced; }   // 死代码
  ```
- 问题：`nop-api-core` 公共 API 硬约定为 `NopException + ErrorCode`（同批 `TraceFacadeProvider`/`ErrorStatsRegistryProvider` 均如此并各配 `ERR_*_ALREADY_INITIALIZED`），此处退化成裸 `IllegalStateException`（框架核心禁止裸 RuntimeException 一族）；`registryReplaced()` 私有且无调用。三个 Provider 的 `registerInstance` 均为非原子的 check-then-set（`instance`/`replaced` volatile 但复合判断无锁），并发注册可双写。
- 建议：新增 `ERR_TRACE_ID_INDEX_ALREADY_INITIALIZED` 并抛 `NopException`；删除死方法；三处注册统一用 `synchronized`/`AtomicReference.compareAndSet`。

### [Minor] F-kernel-observability-06 `NoopTraceFacade.captureScope()` 返回的 scope 没有对应「open」语义，close 会弹掉当前线程状态
- 位置：`NoopTraceFacade.java:43-48`、`TraceFacade.java:79-91`
- 证据：
  ```java
  public TraceScope captureScope() {
      LocalState cur = STATE.get();
      if (cur == null) return EMPTY_SCOPE;
      return new LocalTraceScope(cur);     // close() → STATE.set(cur.prev)/remove
  ```
- 问题：`TraceFacade.captureScope()` javadoc 称「返回的 scope 在**任意线程 open 后**恢复」，但 `TraceScope` 只有 `close()`；对返回值调用 `close()` 的效果是「在调用线程移除所捕获的 trace」，不是恢复。公开 API 语义陷阱（当前无调用方，grep 仅定义处）。
- 建议：从 `TraceFacade`/`NoopTraceFacade` 移除 `captureScope`，或改为返回「可 open 的句柄」类型并修正 javadoc。

### [Minor] F-kernel-observability-07 `InMemoryErrorStatsRegistry`：`computeIfAbsent` 映射函数内改写同一 CHM；javadoc「无锁热路径」与 `synchronized record` 矛盾
- 位置：`InMemoryErrorStatsRegistry.java:82-91,118-127`
- 证据：
  ```java
  public synchronized boolean record(String errorCode, long seq, Map<String, Object> params) {
      Entry entry = entries.computeIfAbsent(errorCode, k -> { evictIfOverflow(); return new Entry(); });
  ...
  sorted.sort(Comparator.comparingLong(e -> e.getValue().lastAt));   // O(n log n), n=4096
  ```
- 问题：`ConcurrentHashMap.computeIfAbsent` 契约禁止映射函数内修改本 map（`evictIfOverflow` 执行 `entries.remove`），同 bin 时 JDK9+ 抛 `IllegalStateException: Recursive update`；现有 `testEvictionKeepsBound`（maxCodes=4）未撞同 bin 故通过。`record` 是全局单锁（错误风暴下所有日志线程串行化），且类注释写「无锁热路径」不实。`TraceIdIndexEntry` 有 3 个未使用 import（`ArrayList/Collections/List`）。
- 建议：淘汰移到 `computeIfAbsent` 之外（先 `if (entries.size() >= maxCodes) evict()`），或改为 per-entry `LongAdder` 无锁更新；修正注释；删除未使用 import。

### [Minor] F-kernel-observability-08 no-op 热路径开销：每个 biz action 两次 `SecureRandom` + 多次分配 + 每次 inject 重解析配置
- 位置：`NoopTraceFacade.java:26-34`、`TraceIds.java:20-30`、`TraceBizActionDecorator.java:39`、`OtelTraceFacade.java:116-119,319-328`
- 证据：
  ```java
  String traceId = cur != null ? cur.traceId() : TraceIds.newTraceId();   // SecureRandom 16B
  String spanId = TraceIds.newSpanId();                                   // SecureRandom 8B
  LocalState next = new LocalState(traceId, spanId, cur); STATE.set(next);
  return new LocalTraceScope(cur);
  // OtelTraceFacade.tracer(): otel.getTracer(INSTRUMENTATION_NAME)  每次 startSpan 新建 tracer
  // filterBaggage(): AppConfig.var(...) + split + new HashMap 每次出站调用
  ```
- 问题：未装 nop-observability 时每个 action span 仍做 2 次 SecureRandom、4 次对象分配 + 装饰器的 `HashMap` 与 3 次 `ContextProvider.currentContext()`；OTel 路径每次 `getTracer()` 新建 `SdkTracer`、每次注入重建白名单 Map。`TraceIds` 注释「SecureRandom 无锁共享」不保证（取决于 provider）。非功能缺陷，但与「no-op 零开销」声明不符。
- 建议：`TraceIds` 改用 `ThreadLocalRandom`/计数器 XOR 方案或延迟到首次读取时生成 spanId；缓存 `Tracer` 与解析后的 baggage 白名单（配置引用变更时刷新）。

### [Minor] F-kernel-observability-09 `OtelTraceFacade` 自建 SDK 静默吞 `Throwable`；探测 span 不 end；`attachTraceId(null)`/`extractFromHeaders(null)` 无空值防护
- 位置：`OtelTraceFacade.java:155-164,215-216,150-152,263-272`
- 证据：
  ```java
  return otel.getTracer(INSTRUMENTATION_NAME).spanBuilder("nop-trace-facade-probe")
          .startSpan().isRecording();               // 未 end()
  } catch (Throwable t) { return null; }             // 自建失败无任何日志
  SpanContext.createFromRemoteParent(traceId, ...)   // traceId==null → NPE
  propagator().extract(Context.root(), headers, HeadersGetter.INSTANCE); // headers==null → keys() NPE
  ```
- 问题：退化到 no-op 的原因完全不可诊断；复用全局 OTel 时泄漏一个未结束的 sampled span；`BaseContext` 调用前判空所以当前不触发，但 `TraceFacade.attachTraceId` 契约未声明 null 行为，no-op 实现接受 null、OTel 实现抛 NPE（行为不一致）。
- 建议：catch 中 `LOG.warn` 一次（限流）；探测后 `span.end()` 或用 `TracerProvider` 判定；对 null traceId/headers 与 no-op 实现对齐并在接口 javadoc 固化。

### [Minor] F-kernel-observability-10 `SpanSummaryBuffer` 仅挂接到自建 SDK；运行时全局 OTel（Quarkus）下 span 摘要恒空
- 位置：`OtelTraceFacade.java:124-145`
- 证据：
  ```java
  OpenTelemetry global = GlobalOpenTelemetry.get();
  if (isRecording(global)) { return global; }      // 未附加 SpanSummaryBuffer
  ```
- 问题：设计声称优先复用运行时 OTel，但该分支下 `DevTraceBizModel.spanSummaries` 永远取不到数据，功能在 Quarkus 部署形态静默失效。
- 建议：文档明示限制，或在该分支下通过 `GlobalOpenTelemetry.get()` SDK 实例（`OpenTelemetrySdk` 时 `getSdkTracerProvider().addSpanProcessor`）附加缓冲；补对应测试。

### [Minor] F-kernel-observability-11 默认把 `userId` 放入跨进程 baggage、`tenantId` 写入导出 span 属性，未见脱敏/开关说明
- 位置：`OtelTraceFacade.java:66`、`TraceBizActionDecorator.java:39-42`
- 证据：
  ```java
  static final String DEFAULT_BAGGAGE_KEYS = "tenantId,userId";
  put(attributes, TraceAttributes.ATTR_TENANT_ID, TraceAttributes.currentTenantId());
  ```
- 问题：`userId` 默认随每个出站 HTTP/RPC 请求以明文 `baggage` 头传播到下游（含第三方端点），`tenantId` 进入 OTLP 导出；pom/javadoc 未给出合规说明或独立开关（只有整体 allowed-keys）。待确认设计（`ai-dev/design/nop-api-core/trace-observability-design.md` §4）是否已裁定。
- 建议：默认白名单收敛为 `tenantId`，`userId` 需显式开启；设计文档补充数据分级说明。

### [Minor] F-kernel-observability-12 `ResourceComponentManager.loadComponentModel`：transform 失败路径重复记录耗时并重复通知监听器；`instanceAsManager` 抛裸异常
- 位置：`nop-core/src/main/java/io/nop/core/resource/component/ResourceComponentManager.java:86-88,410,414`
- 证据：
  ```java
  } finally { logLoadUsedTime(resourcePath, beginTime); }   // L410 内层 finally
  } catch (RuntimeException e) { logLoadUsedTime(...); throw e; } // L414 再次记录+通知
  throw new UnsupportedOperationException("model load listener requires ...");
  ```
- 问题：transform 抛错时 `logLoadUsedTime` 执行两次 → touch 监听器计数翻倍、slow warn 打印两次。`UnsupportedOperationException` 违反框架核心「NopException + CoreErrors」约定。
- 建议：内层 finally 去掉（统一由外层 finally 记录）；新增 `CoreErrors.ERR_COMPONENT_MANAGER_NOT_RESOURCE_MANAGER`。

### [Minor] F-kernel-observability-13 XLang 类型推导缺省开启 + default-params arity 校验跳过参数类型检查；`functionArity` 无作用域
- 位置：`nop-xlang/.../XLangConfigs.java:43-44`、`TypeInferenceProcessor.java:128,1490-1496,2058-2072`
- 证据：
  ```java
  IConfigReference<Boolean> CFG_XLANG_TYPE_INFERENCE_ENABLED = varRef(s_loc,"nop.xlang.type-inference.enabled", Boolean.class, true);
  if (arity != null && argTypes.size() >= arity[0] && argTypes.size() <= arity[1]) { return; }
  functionArity.put(nameId.getName(), new int[] { required, params.size() });
  ```
- 问题：核心引擎默认行为翻转（false→true）：每次编译多跑一遍 `TypeInferenceProcessor`（含 `functionArity` HashMap），仅 WARN 不中断；对海量 XDSL 启动耗时影响未给数据。实参数在 `[required,total]` 区间时直接 `return`，已传实参的类型不再校验。函数名登记为全局 map，内层同名函数/变量遮蔽后取到的是最后一个登记的 arity。
- 建议：缺省开启前补启动基准与回归测试；arity 命中后继续对前 `argTypes.size()` 个参数做类型校验；`functionArity` 随作用域栈保存/恢复。

### [Minor] F-kernel-observability-14 `BaseContext.executeWithContext` 的 `catch (Exception e) { throw e; }` 无效；`IContext.getTraceId()` 无 span 时返回 null 属行为变更
- 位置：`BaseContext.java:277-280`、`IContext.java:28-32`
- 证据：
  ```java
  try (TraceScope ts = ...) { ... return task.call(); } catch (Exception e) { throw e; } finally { ... }
  default String getTraceId() { return TraceFacadeProvider.instance().currentTraceId(); }
  ```
- 问题：catch 仅重抛，纯噪音（为保证 try-with-resources 编译而加，可改为在 try 内 `catch (Exception e) { throw NopException.adapt(e); }` 或直接删除并把 try 资源放 try 块内）。`getTraceId()` 由「请求头 `nop-trace` 显式设置值」变为「当前 span 视图」，请求边界未开 span 的路径（后台任务、定时作业）返回 null，`ContextHttpServerFilter` 会 `MDC.put("traceId", null)`。公共 API 破坏性变更（删除 `setTraceId`、`HEADER_TRACE`、`MDC_NOP_TRACE`、`ApiHeaders.setTrace/getTrace`）注释写「无兼容期」——需确认 owner doc（migration plan）已登记；grep 全仓未发现残留引用（已核对）。
- 建议：清理无效 catch；在 CHANGELOG/owner doc 显式列出被删 API 与替代方式。

### [Minor] F-kernel-observability-15 `MarkdownHelper.escapeCell` 先把 `\|` 还原再转义，破坏幂等与字面反斜杠
- 位置：`nop-markdown/src/main/java/io/nop/markdown/utils/MarkdownHelper.java:43-44`
- 证据：
  ```java
  return content
          .replace("\\|", "|")
          .replace("|", "\\|")
  ```
- 问题：原文合法包含「反斜杠 + 竖线」字面（如正则 `\|`、Windows 路径后接竖线）时被改写；上游若已把 `\n` 替换成空格，则该信息无法还原，所谓「幂等」只覆盖 `|`。更稳妥是让上游不转义或改为「仅当前面反斜杠数为偶数时才转义」。
- 建议：按字符扫描，仅转义未被反斜杠保护的 `|`；补测试覆盖 `\\|`、`\|` 字面。

### [Nit] F-kernel-observability-16 导入分组/顺序、时效性标记、未使用 import
- 位置与证据：
  - `OtelTraceFacade.java:6-32`：`NoopTraceFacade` 插在 `TraceIds` 与 `SourceLocation` 之间、`W3CBaggagePropagator` 排在 `context.propagation` 之后，非字母序。
  - `ResourceComponentManager.java:24-25`：`io.nop.api.core.time.CoreMetrics` 混入 `io.nop.core.*` 组。
  - `TypeInferenceProcessor.java:108`：`java.util.HashMap` 插在 `java.util.ArrayList` 与 `io.nop.core.reflect.*` 之间。
  - `SpanSummaryBuffer.java:12-15`：`java.util.Collection` 与其余 `java.util.*` 之间多一空行。
  - 源码 javadoc 大量 `WI2/WI3/Plan 2620…` 时效性标记（`OtelTraceFacade`、`ApiConstants`、`IRecordingCacheGuard` 等）；`SegmentGlobPathMatcher.java:2` 版权年份仍为 2017-2024；`IRecordingCacheGuard.java:1` 为 2026 单年且无项目惯用头格式。
  - `TraceScope.getTraceId()` javadoc 写「不为 null」，但 `EMPTY_SCOPE` 与 `attachTraceId` 返回 null。
- 建议：按 AGENTS.md 导入分组整理；源码注释只保留设计文档链接，去掉 plan/WI 编号。

## 已核对无问题项
- 7 个 patch 均未触及 `_` 前缀生成文件或 `_gen/`（`app-observability.beans.xml` 为手写 bean 定义，非生成物）。
- 无 `@Inject private`、无 Spring 专有注解；`OtelTraceFacadeRegistrar` 经 beans.xml `init-method/destroy-method` 装配，重复 init 走两段式注册，幂等。
- 被删公共 API（`HEADER_TRACE`、`MDC_NOP_TRACE`、`ApiHeaders.setTrace/getTrace`、`IContext.setTraceId`）全仓 grep 无残留引用（仅注释提及）；`BaseContext`/`DelegateContext`/`ContextProvider.copyContext` 实现已同步。
- `TraceFacadeProvider.registerInstance` 的两段式契约与 `OtelTraceFacadeRegistrar.init()`、测试用法一致。
- `TraceIdIndex`/`SpanSummaryBuffer` 环形缓冲：定长数组、满时覆盖最旧、`synchronized` 读写一致、`capacity<1` 快速失败、索引公式含 `ring.length*1000` 防负数；无界风险仅在 `InMemoryErrorStatsRegistry`（已有 maxCodes 上限，见 F-07）。
- `NopException.logIfNotTraced` 的统计/索引 hook 均包在 `catch (RuntimeException)` 内，不阻断打印；alreadyTraced 去重先于计数，避免双计。
- `BaseContext.runOnContext/executeWithContext` 的 trace 视图恢复对 `traceId==null` 判空，try-with-resources 对 null 资源安全。
- OTel Context：入站 `extractFromHeaders` 以 `extracted.with(span).makeCurrent()` 建 scope、`OtelTraceScope.close()` 幂等且 finally 关闭 OTel scope；同步路径无 ThreadLocal 泄漏（问题仅在 async 路径，见 F-03）。
- `HeadersGetter`：null 载体/键防护、大小写不敏感兜底、List 多值按 W3C 判非法。
- `XplLibTagCompiler` `compiled` 语义修正：成功/失败均在监视器内置位并 `notifyAll`，等待者在 `awaitCompiledByOther` 返回后复查 `compileException`，无永久 poisoned 状态。
- `ChainedAsyncFunctionInvoker.chain` >2 元素递归收缩修复正确，配套 `TestChainedAsyncFunctionInvoker`。
- 错误码去重（CoreErrors/XLangErrors/RecordMappingErrors）修正的是 copy-paste 重复码；新码多数已有 i18n 条目，仅 `nop.err.record.mapping.*`、`nop.err.api.trace.facade-already-initialized` 等缺 en 文案（随 F-05 一并处理即可）。
- 设计/测试：`ai-dev/design/nop-api-core/trace-observability-design.md` 存在；区间内 api-core/observability/core/xlang/commons 新增 18 个测试文件（见 git diff --stat）；nop-core `IResourceModelLoadListener`、`getDeltaLayerIds` 的设计文档归属未在本批次核实（待确认）。
- `ModuleManager.discover`/`VfsConfigLoader` 自登记 cleanup：`CoreInitialization.destroy()` 结束后清空 cleanups，不会跨初始化周期累积。
- `DslXNodeToJsonTransformer.keepXAttrs` 默认关闭，不影响既有 XDSL 链路；`SegmentGlobPathMatcher` 对正则元字符 fail-loud，无 ReDoS 风险（`*`/`?` 均限定段内，尾部 `**` 为 `.*`）。

## 统计
- Blocker: 0, Major: 5, Minor: 10, Nit: 1
