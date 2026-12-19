# format-misc 审查结果

## 范围与覆盖
- 读取的 patch 文件（均用 read 分块完整读完）：
  - `html/modules/nop-format_nop-ooxml.patch`（1703 行，2 段读完）
  - `html/modules/nop-format_nop-pdf.patch`（366 行）
  - `html/modules/nop-format_nop-chart-echarts.patch`（310 行）
  - `html/modules/nop-format_nop-chart-export.patch`（66 行）
  - `html/modules/nop-report.patch`（358 行）
  - `html/modules/nop-graph.patch`（214 行）
  - `html/modules/nop-network.patch`（268 行）
  - `html/modules/nop-runner.patch`（194 行）
  - `html/modules/nop-wf.patch`（527 行）
  - `html/modules/nop-spring.patch`（267 行）
  - `html/modules/nop-integration.patch`（161 行）
  - `html/modules/nop-quarkus.patch`（105 行）
- 未覆盖/跳过：无。未运行编译/测试（审查任务只读）；测试缺口用 `git diff --stat <base> HEAD -- <module>/src/test` 核对。
- 说明：patch 不含 pom/beans.xml/docs；各 patch 均未触及 `_` 前缀生成文件或 `_gen/`。

## Findings

### [Major] F-format-misc-01 TraceScope 在另一线程 close：请求线程 ThreadLocal trace 状态永不恢复，并污染完成线程
- 位置：`nop-network/nop-http/nop-http-api/src/main/java/io/nop/http/api/server/ContextHttpServerFilter.java:52`、`:66-69`
- 证据：
  ```java
  TraceScope traceScope = facade.extractFromHeaders(context.getRequestHeaders()); // 请求线程
  ...
  return ret.whenComplete((r, e) -> {
      ctx.close();
      traceScope.close();   // 异步完成线程
  });
  ```
  `NoopTraceFacade.java:18` `private static final ThreadLocal<LocalState> STATE`；`:111-118`
  ```java
  public void close() { ... if (prev == null) STATE.remove(); else STATE.set(prev); }
  ```
  `OtelTraceFacade.java:276` `Scope scope = extracted.with(span).makeCurrent();`
- 问题：`extractFromHeaders` 建立的 scope 是线程绑定的（no-op 实现为 ThreadLocal 链，OTel 实现为 `Scope.makeCurrent()`）。`whenComplete` 在响应完成的线程执行，与发起请求的线程通常不同（Vert.x/虚拟线程/executor 均可能切换）。结果：(1) 请求线程的 trace 状态不出栈——服务线程常驻，每个请求在 `STATE` 上压入一层且永不弹出，traceId 永久停留在首个泄漏请求的值，后续该线程上的日志关联错误；(2) 完成线程被 `STATE.remove()/set(prev)` 改写，会抹掉该线程自己正在进行的 trace 作用域；(3) OTel 路径下 `Scope.close()` 在错误线程调用，按 OTel 语义不能正确恢复，且 `trace-context` span 的结束依赖 close（见 `OtelTraceScope`），可能造成 span 泄漏。本次改动是每个 HTTP 请求必经路径，影响面是全平台 trace 正确性。
- 建议：在 `finally`（请求线程）同步关闭 scope 的做法与异步链冲突，应改为：异步完成回调里只做 `ctx.close()`；trace scope 的关闭通过 `IContext.runOnContext`/`executeWithContext` 已有的"捕获快照→目标线程恢复"机制处理，或在 `finally` 中捕获 `facade.captureScope()` 之外、把 `traceScope` 的关闭放到与开启同线程的收尾点（例如响应写出回调注册到服务线程上下文）。若无法保证同线程，至少在 no-op 实现中让 `LocalTraceScope.close()` 校验持有线程并在不符时仅做标记+告警，并补一个"请求线程 ≠ 完成线程"的单测（现有 `TestW3CTracePropagationFilter` 仅覆盖同线程）。`ContextBinder.close()` 同样需核对调用线程是否恒等于 `init()` 线程。

### [Major] F-format-misc-02 结果缓存去重锁表无界增长，键含用户可控参数摘要
- 位置：`nop-report/nop-report-service/src/main/java/io/nop/report/service/cache/NopReportResultCache.java:63`、`:101`
- 证据：
  ```java
  private final ConcurrentHashMap<String, Object> keyLocks = new ConcurrentHashMap<>();
  ...
  Object lock = keyLocks.computeIfAbsent(rptId + ":" + cacheKey, k -> new Object());
  synchronized (lock) { ... }
  ```
  `cacheKey` = `renderType + ":" + sha256(paramsJson) + ":" + bizDate`（`:75-79`）
- 问题：`keyLocks` 是单例 bean 的字段，`computeIfAbsent` 之后从不移除。键由「报表 × 渲染类型 × 任意参数组合 × 日期」组成，参数来自前端请求；攻击者或正常的多参数报表会持续制造新键，每个键永久驻留（String + Object + Map 节点）。属于清单 B「缓存无界」，是可被外部输入放大的慢性内存泄漏。
- 建议：改用有界/带过期的锁结构：Guava/Caffeine `Cache<String, Object>`（`maximumSize` + `expireAfterAccess`），或用 `striped lock`（固定 N 个锁按 hash 取模）；也可在 `synchronized` 块 `finally` 中 `keyLocks.remove(key, lock)`（需保证只有持锁者移除，配合二次判等）。补一个"大量不同参数后 map size 有上界"的单测。

### [Minor] F-format-misc-03 `EchartsEngine.shutdown()` 关闭所有线程的 Context，但只清理当前线程的 ThreadLocal
- 位置：`nop-format/nop-chart-echarts/src/main/java/io/nop/chart/echarts/engine/EchartsEngine.java:389-401`、`:289-296`
- 证据：
  ```java
  public void shutdown() {
      for (Context context : liveContexts) { context.close(true); }
      liveContexts.clear();
      contextHolder.remove();          // 仅当前线程
      timeoutScheduler.shutdownNow();
  }
  ```
  `:290-292` `Context context = contextHolder.get(); if (context != null) return context;`
- 问题：Javadoc 称"shutdown 可被测试/运维触发而不永久失效"，但其他工作线程的 `contextHolder` 仍持有已关闭 Context，下一次渲染会直接复用死 Context（代码注释自己也指出该风险），只能靠渲染抛异常→`closeCurrentContext` 被动自愈一次；并且在关机/运维触发时关闭正在被其他线程执行的 Engine Context 属于并发关闭。JVM shutdown hook 场景无害，问题在于把 `shutdown()` 作为 public 自愈 API 暴露。
- 建议：给 `Context` 包一层带 `closed` 标志的持有者（或在 `liveContexts` 外维护 `Set<Thread>`/用 `WeakHashMap<Thread, Context>`），`contextForCurrentThread` 检查 `context.getEngine() == null || 已关闭` 则重建；或者把 `shutdown()` 降为 package-private 并注明仅限 JVM 退出路径。

### [Minor] F-format-misc-04 `PathQueryExecutor.execute` 退化为简单路径枚举，无 visited 剪枝，稠密图下指数爆炸
- 位置：`nop-graph/nop-graph-core/src/main/java/io/nop/graph/algorithm/PathQueryExecutor.java:52-78`
- 证据：
  ```java
  for (Edge edge : out) {
      String next = edge.getTargetId();
      if (cur.pathNodes().contains(next)) continue;
      Deque<String> newPath = new ArrayDeque<>(cur.pathNodes());
  ```
- 问题：修复 D1/D2/D3 正确，但为了"硬切断"语义放弃了全局 visited。队列中每个条目携带完整路径（`ArrayDeque` 拷贝，`contains` 为 O(n)），同一节点会经不同简单路径被重复扩展，节点数随跳数呈指数增长；默认 `maxHops=3` 尚可，但 `PathQuery.setMaxHops` 可由调用方设大（无上限校验）。`nop-code-service` 的资源图若边较多会成为 CPU 热点。
- 建议：由于节点过滤是"纯节点谓词"（与路径无关），被过滤节点不可穿越的语义其实可以与全局 visited 共存——只需 visited 记录"已接受并已扩展"的节点，首次以最短跳数到达时即可决定是否入结果/是否扩展，后续更长的路径不会带来新节点（minHops 仅依赖最短跳数，保守起见可记录 `(node, hops)` 且仅当 hops 更小才重新入队）。这样恢复线性 BFS 并去掉路径拷贝；同时对 `maxHops` 设上限（如 ≤ 16）或至少在 Javadoc 标明复杂度。

### [Minor] F-format-misc-05 `setMinHops(0)` 时起点自身进入结果集，与 `Bfs` "不含起点" 约定不一致
- 位置：`nop-graph/nop-graph-core/src/main/java/io/nop/graph/algorithm/PathQueryExecutor.java:55-58`
- 证据：
  ```java
  boolean accepted = effectiveFilter.test(cur.node());
  if (accepted) {
      if (cur.hops() >= minHops)
          result.add(cur.node());
  ```
  `Bfs.java:58` `visited.remove(start);`
- 问题：默认 `minHops=1` 时无影响；调用方显式 `setMinHops(0)`（API 未禁止，参数无校验）会把 `start` 自身加入结果。旧实现 `Bfs.traverseFiltered` 恒移除起点，属于行为变化。
- 建议：构造队列前对起点特判 `if (cur.hops() == 0) 仅扩展不入结果`，或在 `setMinHops` 校验 `minHops >= 1`。

### [Minor] F-format-misc-06 `IWorkflowStore` 两个 default SPI 方法签名被替换（二进制/源码不兼容）
- 位置：`nop-wf/nop-wf-core/src/main/java/io/nop/wf/core/store/IWorkflowStore.java:151-162`
- 证据：
  ```java
  default List<? extends IWorkflowStepRecord> findDueActivatedSteps(int batchSize, Timestamp cursorDueTime,
                                                                  String cursorStepId)
  ```
- 问题：旧的 `(int, Timestamp)` 重载被删除而非保留委托。仓内实现只有 `DaoWorkflowStore` 且已同步（grep 核实），但 `nop-wf-core` 是对外模块，第三方自定义 `IWorkflowStore`/调用旧签名的代码会编译失败。default 方法在接口上被移除同样破坏二进制兼容。
- 建议：保留旧签名 default 方法并委托 `findDueActivatedSteps(batchSize, cursorDueTime, null)`，标记 `@Deprecated`。

### [Minor] F-format-misc-07 `SpringDeltaErrors.ERR_SPRING_DELTA_CORE_NOT_INITIALIZED` 已成死代码，且 Javadoc/消息仍描述已撤销的 fail-fast 行为
- 位置：`nop-spring/nop-spring-delta/src/main/java/io/nop/spring/delta/SpringDeltaErrors.java:17-26`
- 证据：
  ```java
  /** ...variant-A applications that previously started with a silently empty bean discovery now fail fast at startup. */
  public static final ErrorCode ERR_SPRING_DELTA_CORE_NOT_INITIALIZED = ErrorCode.define(
  ```
- 问题：本批次把 `NopBeansAutoConfiguration`/`NopMybatisSessionFactoryCustomizer` 的守卫改为 `SpringDeltaVfsDiscovery.ensureInitialized()`，全仓 grep 该错误码零引用；`nop.err.spring-delta.core-not-initialized` 仍被注册为错误码，文档语义与现行为相反，会误导维护者。同类：`XptWordTableParser.java:69/80`、`ChartPlotAreaBuilder` 等存在仅空行的无关 diff。
- 建议：删除 `SpringDeltaErrors`（或保留类但移除该常量并更新 Javadoc）；清理纯空行 hunk。

### [Minor] F-format-misc-08 DevTools 网关 WS 端点（Spring/Quarkus）无任何测试
- 位置：`nop-spring/nop-spring-web-starter/src/main/java/io/nop/spring/web/ws/DevToolsGatewayWebSocketEndpoint.java:32-48`；`nop-quarkus/nop-quarkus-web/src/main/java/io/nop/quarkus/web/ws/DevToolsGatewayWebSocketEndpoint.java:27-41`
- 证据（Quarkus 版）：
  ```java
  DevToolsGatewayRuntime runtime = DevToolsGatewayRuntime.instance();
  if (runtime == null) { closeQuietly(session, "devtools gateway not initialized"); return; }
  ```
- 问题：这是调试通道入口，默认关闭的安全性完全依赖"runtime 单例为 null 即拒绝"。`git diff --stat` 显示 `nop-spring-web-starter/src/test`、`nop-quarkus-web/src/test` 在区间内零变更。两端点为近似重复实现（约 90 行相同），仅宿主适配不同。
- 建议：至少补两个用例：runtime 未初始化时连接被以 NORMAL_CLOSURE 关闭、未注册 message handler；runtime 存在时 handler 被挂载且 onClose 透传。可考虑把端点主体抽到 `nop-devtools-gateway` 共享，宿主侧仅保留 Session 适配器。

### [Minor] F-format-misc-09 `PdfImageRenderer.renderAll` 用 `IllegalStateException` + `NopException.adapt` 表达参数校验
- 位置：`nop-format/nop-pdf/src/main/java/io/nop/pdf/verify/PdfImageRenderer.java:74-76`
- 证据：
  ```java
  throw NopException.adapt(new IllegalStateException(
          "document has " + n + " pages, exceeding maxPages=" + maxPages));
  ```
- 问题：同方法上一行用 `Guard.checkArgument` 校验参数；页数超限是可预期的输入校验失败，经 `adapt` 后对外是无错误码的包装异常，调用方无法区分"超限"与"渲染失败"，且丢失 ErrorCode（不符合两层错误处理约定）。另 `renderAll(doc, dpi)` 两参重载直接以 `doc.getNumberOfPages()` 作为上限，等于不设防，文档中"OOM guard"对默认路径不生效。
- 建议：在 `PdfErrors` 新增 `ERR_PDF_PAGE_COUNT_EXCEEDED`（ARG_PAGE_COUNT、ARG_MAX_PAGES）并抛 `NopException`；两参重载给一个显式常量上限（如 200 页）或在 Javadoc 标明无上限。

### [Minor] F-format-misc-10 `PdfDoc.selectPage*` 由"共享页对象"改为"整文档深拷贝后逐页删除"，大文档单页选取成本为 O(全文档)
- 位置：`nop-format/nop-pdf/src/main/java/io/nop/pdf/core/PdfDoc.java:322-336`
- 证据：
  ```java
  new PDFMergerUtility().appendDocument(ret, this.doc);
  for (int i = ret.getNumberOfPages() - 1; i >= 0; i--) {
      if (!keep.test(i + 1)) ret.removePage(i);
  ```
- 问题：修正了浅拷贝污染问题（方向正确），但对 1000 页文档 `selectPage(3)` 会先复制 1000 页再删除 999 页；`splitIntoPages` 若循环调用 `selectPage(i)` 则为 O(n²)（待确认其实现，见 `:338` 起）。`appendDocument` 还会把源文档的全部资源（字体/图片 XObject）带入新文档，仅移除页面不会释放未被引用的资源，导出体积可能远大于预期。
- 建议：按需用 `Splitter` 或 `PDFCloneUtility` 仅导入目标页（`importPage` + 显式 deep-copy COS 字典），或在 `splitIntoPages` 中一次性 split；补一个"选取 1 页后文档不含其它页资源"的体积断言。

### [Minor] F-format-misc-11 Markdown 链接输出：URL 的 `%` 被无条件再编码，链接文本未转义
- 位置：`nop-format/nop-ooxml/nop-ooxml-docx/src/main/java/io/nop/ooxml/docx/parse/WordXmlHelper.java:169-172`、`:205-207`
- 证据：
  ```java
  static String escapeLinkUrl(String url) {
      return url.replace("%", "%25").replace(" ", "%20")
              .replace("(", "%28").replace(")", "%29");
  ```
- 问题：docx rels 中的目标本就是已编码 URL（如 `a%20b.pdf`、含 `%E4%B8%AD` 的中文路径），再替换 `%`→`%25` 会得到双重编码的错误链接；反向，包含 `<`、`>`、换行的目标不转义。链接文本 `linkText` 直接拼入 `[...]`，文本含 `]` 时会截断链接。
- 建议：仅对未编码的裸空格/括号转义（先判断是否已是合法百分号编码，或用 `URI` 解析后重新 `toASCIIString`），对 `linkText` 调用 `StringHelper.escapeMarkdown` 或至少转义 `[`/`]`。

### [Nit] F-format-misc-12 公共方法签名变更/全限定名内联
- 位置：
  - `WordXmlHelper.java:24` `public RunStyle fromRun(XNode run, WordStylesPart styles)`（原单参 public 签名被替换，仓内无外部调用，Pptx 为独立同名类；建议保留单参重载）
  - `NopReportFormBizModel.java:90-92,105-107` 与 `NopReportResultCache.java:209-212` 使用 `io.nop.report.service.NopReportErrors.X` / `java.io.File` 全限定名而非 import（同文件其它处均已 import 风格不一致）
  - `XptWordTableParser.java:69,80` 仅新增空行
- 建议：补单参重载；改为 import；去掉空行 hunk。

## 已核对无问题项
- 安全（ooxml/pdf）：本批次未新增 zip 解压/落盘入口、未新增 XML 解析器配置（仍经 `XmlOfficePackagePart.loadXml()`/`OfficeChartNsNormalizer` 处理 XNode，不直接触碰 SAX/DocumentBuilder）；无外部进程、无字体文件路径拼接。`OfficeChartNsNormalizer` 仅做标签重命名，不解析外部内容。
- `ImageCensus.contentHash` 由 `toByteArray()` 改为 `DigestInputStream` 流式摘要，流在 try-with-resources 中关闭，降低大图 OOM；MD5 仅用于去重非安全用途，可接受。
- `PageTextExtractor`：IO 失败由"吞成空串"改为带页码的 `NopException(ERR_PDF_PAGE_EXTRACT_IO)`，错误码英文化、参数名与 `ARG_PAGE` 一致。
- `ChartExporter`：`width*height` 以 `long` 计算并与 `MAX_CANVAS_PIXELS` 比较，避免 int 溢出绕过；`timeoutMs` 改为请求级传参，`configureTimeout` 全仓零调用方（grep 核实，`docs-for-ai/02-core-guides/chart-static-render.md` 已同步）。`source-anchors.md:154` 仍写"仅调超时用 `EchartsEngine.configureTimeout`"——属 docs 批次范围，此处仅提示。
- `EchartsBridge.resize` 原地替换登记表项，消除画布累积；`EchartsEngine` 的 `scheduler()` 双检锁与 `volatile` 字段正确；static 初始化块位于 `instance` 字段之后，不会 NPE。
- `EchartsEngine.escapeJsString` 对 `<0x20` 控制字符补 JSON 级 unicode 转义，收紧字面量注入面。
- 报表鉴权：`IReportAuthChecker.get()` 对应 bean `nopReportAuthChecker` 由 `report-auth.beans.xml` 默认注册，fail-closed 不会在默认装配下误伤；`NopReportCacheBizModel` 入口仍先 `reportPathAuth`。`resolveRecordFile` 仅对本次代码写入的绝对路径生效，记录不入库，不构成任意路径读取。
- `NopReportResultCache.doGenerate`：临时文件 + `ATOMIC_MOVE`（含降级），`finally` 清理 tmp；`XptErrors` 三处错误码键去重（`invalid-col-parent`/`col-parent-contains-loop`/`missing-var-cell`）修复了同键重复定义。
- 工作流：`kill`/`checkEnd` 把 `doEndWorkflow` 移出 wf 条带锁，锁内 `reserveEndWorkflowLocked` 仍二次复检 `isEnded`，双到达只落盘一次；`endSubFlow` 出锁后执行，子→父单向锁序成立。`buildScanQuery` 的 `(time, stepId)` 二元组游标与 `orderBy` 一致，`WfTaskScanner` 两处游标同步推进；`batchSize<=0` 改为 `NopException(ERR_WF_INVALID_SCAN_BATCH_SIZE)`（英文消息）。`isForStatus` 对 reject/withdraw 跳过状态复检属明确裁定，已见 `TestWorkflowJoinReject`。
- `PathQueryExecutor.findKShortestPaths`：参数校验英文、队列 100k 上限、路径局部访问防环、按节点序列去重平行边、结果不可变（`List.copyOf`）；`InMemoryGraph.addEdge(Edge)` 保持 `synchronized`。
- Spring：`SpringDeltaVfsDiscovery.ensureInitialized()` 先查 `CoreInitialization.isInitialized()` 再 `initializeTo(REGISTER_COMPONENT)`，不取得已初始化宿主的所有权；`destroyOwned` 仅在自己推进过初始化时 `destroy()`，与 `CoreInitialization.initializeTo` 的"从已到达层继续"语义一致（`CoreInitialization.java:82-127` 核实）。`@Component`/`@Service` 位于 spring 宿主模块，属 Spring 原生装配而非 NopIoC 误用。
- Feishu `JdkFeishuHttpApi`/`JdkStreamTransport`：`volatile` + 双检 `client()`，`close()` 置 null 后惰性重建；无并发关闭竞态（`close` 内先交换引用再 close）。
- `CliJqCommand`：原子写（tmp + `ATOMIC_MOVE` + 降级）、`--dry-run`、备份；`-o/-w` 互斥校验；无 shell 拼接。
- 网络追踪：`TraceContextHttpClientEnhancer` 已在 `http-api.beans.xml:21` 以 `nopHttpClientEnhancer_traceContext` 注册并经 `collect-beans` 收集；仅覆盖请求未自带的头；录制头透传仍受 `CFG_RPC_PROPAGATE_HEADERS` 白名单约束。`LogRpcServiceInterceptor` 在入口线程捕获 traceId/spanId，避免完成线程读空。
- NopIoC：本批次新增/修改的 `@Inject` 字段均为包级可见（`NopReportResultCache.keyLocks` 非 injected；`NopReportAuthChecker` 用 setter 注入），无 `@Inject private`、无 `@Value/@Aspect`。
- 错误处理：新增异常均为 `NopException + ErrorCode + .param(...)` 或模块异常类（`NopChartEchartsException`、`NopFeishuException`），新增消息英文；未见新增裸 `RuntimeException`。
- 生成文件：12 个 patch 均未触及 `_*.xml/_*.java/_gen/`。
- 测试覆盖（区间内）：nop-ooxml docx/markdown/xlsx、nop-pdf（`TestPdfDocSelectDeepCopy`）、nop-chart-echarts/export、nop-report（ResultCache、DataSec、AuthWiring）、nop-graph、nop-wf（EndScriptLockOrder、JoinReject、ScannerFencing）、nop-http-api（W3C 传播）、nop-spring-delta、feishu C1-011、cli jq 均有配套新增/修改测试；缺口见 F-08。

## 统计
- Blocker: 0, Major: 2, Minor: 9, Nit: 1
