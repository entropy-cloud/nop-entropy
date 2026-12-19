# nop-devtools-recorder 审查结果

## 范围与覆盖
- 读取的 patch 文件：
  - `parts/nop-dev-tools_nop-devtools-recorder.part1.patch`（5532 行，新增 42 个 Java 文件）——已分段完整读完（1-1135 / 1136-1500 / 1500-2621 / 2622-2999 / 3000-4122 / 4123-4299 / 4300-5509 / 5510-5532）。
  - `parts/nop-dev-tools_nop-devtools-recorder.part2.patch`（992 行，replay 包 8 个 Java 文件）——已完整读完。
- 交叉核对 HEAD：`recorder-defaults.beans.xml`、`DevToolsGatewayHandler.recordExport`、`DevToolsVfsStore.putContent/getContent/toFile`、nop-ioc `BeanDefinitionBuilder.initProps`、nop-core `ClassModelBuilder.discoverDeclaredFields`。
- 未覆盖/跳过：无。beans.xml / gateway 模块的 diff 不在本批次 patch 内，仅作为上下文读取。

## Findings

### [Major] F-nop-devtools-recorder-01 `@InjectValue` 打在 private 字段上，NopIoC 不会注入；配置键 `touch-ledger.max-entries` 实际不生效
- 位置：`nop-dev-tools/nop-devtools-recorder/src/main/java/io/nop/devtools/recorder/ledger/TouchLedgerActionDecoratorCollector.java:39-40`；`nop-dev-tools/nop-devtools-recorder/src/main/resources/_vfs/nop/devtools/recorder/beans/recorder-defaults.beans.xml:123`
- 证据：
  ```
  // TouchLedgerActionDecoratorCollector
  @InjectValue("@cfg:nop.devtools.recorder.touch-ledger.max-entries|10000")
  private int maxEntries = 10_000;
  // recorder-defaults.beans.xml
  <bean id="nopTouchLedgerStore" class="...TouchLedgerStore">
      <constructor-arg index="0" value="10000"/>
  ```
  nop-core `ClassModelBuilder.discoverDeclaredFields`：
  ```
  if (Modifier.isPrivate(fld.getModifiers()))
      continue;
  ```
  nop-ioc `BeanDefinitionBuilder.initProps`：字段注入只遍历 `classModel.getFields()`，且 `if (field.getSetter() == null) continue;`。
- 问题：**核实结论：NopIoC 不会注入 private 字段**——`ClassModelBuilder` 在构建 `IClassModel` 时直接跳过 private 字段，`@InjectValue`/`@Inject` 对 private 字段完全无效（与 AGENTS.md 一致）。因此 `maxEntries` 恒为字段初始值。另外即使注入成功，该字段在本类中也是死代码：`collectDecorator` 三个重载都不使用 `maxEntries`，上限实际由 `TouchLedgerStore` 构造参数决定，而 beans.xml 把它硬编码为 `10000`。结果：`NopRecorderConfigs.CFG_TOUCH_LEDGER_MAX_ENTRIES`（`nop.devtools.recorder.touch-ledger.max-entries`）被声明并在 Javadoc 中宣传，但修改它对运行时零效果；`getMaxEntries/setMaxEntries` 亦无调用方。
- 建议：删除 collector 上的 `@InjectValue` 字段及 getter/setter；在 beans.xml 中给 `nopTouchLedgerStore` 的 constructor-arg 使用配置引用（如 `@cfg:nop.devtools.recorder.touch-ledger.max-entries|10000`），或改为 `TouchLedgerStore` 上非 private 的 `@InjectValue` + setter；补一个断言配置生效的单测。

### [Major] F-nop-devtools-recorder-02 会话配额与内存泄漏：`activeSessionCount` 在 stop→SEALED/EXPORTED/EXPIRED 路径永不递减，`sessions` 表中 ABORTED/EXPORTED 会话永不移除
- 位置：`.../recorder/RecordingSessionManager.java:40-49`（create 递增）、`:76-90`（stop）、`:169-182`（reapExpired）、`.../recorder/RecordingGatewaySpi.java:141`（export→EXPORTED）
- 证据：
  ```
  // create
  sessions.put(recordingSessionId, session);
  activeSessionCount.incrementAndGet();
  // stop: 只 transitionTo(SEALED) 并 return，无递减
  session.transitionTo(RecordingState.SEALED);
  return session;
  // reapExpired: 只移除 SEALED→EXPIRED，且无递减
  session.transitionTo(RecordingState.EXPIRED);
  removed.add(session.recordingSessionId());
  ...
  sessions.remove(id);
  ```
  仅 `onGatewaySessionEnded`/`detachToGrace`/`abort`/`shutdown` 递减。
- 问题：每次正常 `record.stop` 都让 `activeSessionCount` 永久 +1。默认上限 8，正常使用 8 次（stop→export）后 `create` 永远抛 `ERR_DEVTOOLS_RECORDER_TOO_MANY_SESSIONS`，只能重启。同时 `activeSessionCount > 0` 恒成立，使 filter/invoker/logger 的「零开销短路」永久失效——**未在录制中的所有请求也会走 `resolveSession`/`resolve` 路径**。`sessions` map 中 ABORTED、EXPORTED 状态的会话（含全部 entries，最大 64MB 预算）不会被 reaper 回收（只回收 SEALED），无界增长。`TouchLedgerStore` 同理：`removeSession` 只在 stop 路径调用，abort/会话断连路径的账本泄漏，且 `RecordingModelLoadListener` 因 `ledgers` 非空永不 uninstall。
- 建议：stop/abort 时按「活跃」语义递减（或在 SEALED 时递减、reaper 回收 SEALED 时再处理）；reaper 回收所有终态（SEALED 超期、EXPORTED、ABORTED）；在 `abort`/`onGatewaySessionEnded` 中调用 `touchLedgerStore.removeSession`。补「stop N+1 次后仍可 create」与「activeSessionCount 回到 0」的单测。

### [Major] F-nop-devtools-recorder-03 导出目录 `bundleDir` 由 WS 客户端任意指定，无路径约束（任意目录写文件）
- 位置：`.../recorder/RecordingGatewaySpi.java:137-140`
- 证据：
  ```
  String bundleDirPath = options == null || options.get("bundleDir") == null
          ? "target/recording-bundles/" + recordingSessionId
          : String.valueOf(options.get("bundleDir"));
  Map<String, Object> result = exporter.export(bundleData, new File(bundleDirPath), format);
  ```
  gateway `DevToolsGatewayHandler.recordExport`：`options` 原样来自 `params.get("options")`，仅校验 `devtools:record` 权限。
- 问题：持有 `devtools:record` 的客户端可传 `../../任意路径` 或绝对路径，导出器会在该目录 `mkdirs()` 并写入 `manifest.json5`、`backend/steps/*.json5`、CSV 等固定文件名——可覆盖工作目录/其它目录中的同名文件。默认目录 `target/recording-bundles/` 还相对进程 cwd，不可配置。
- 建议：只允许相对子目录（规范化后必须位于配置的 `nop.devtools.recorder.export-dir` 根之下，拒绝 `..`/绝对路径），或忽略客户端 `bundleDir`、完全由服务端配置决定；导出失败时不要 `transitionTo(EXPORTED)`（见 F-09）。

### [Major] F-nop-devtools-recorder-04 敏感信息泄漏：GraphQL variables / RPC body / 响应体以**未脱敏**形式录制并导出到 bundle
- 位置：`.../recorder/RecordingGraphQLLogger.java:228`（`requestVariables`）、`:234,238`（`responseBody`）；`.../export/RecordingBundleExporter.java:233-236`（原样写 `*.request.json5`）；`:208-215`（脱敏门禁只覆盖 fixture/expected 表）
- 证据：
  ```
  if (request.getVariables() != null && !request.getVariables().isEmpty())
      entry.put("requestVariables", request.getVariables());
  ...
  String body = JSON.stringify(gqlResponse);
  entry.put("responseBody", body);
  // exporter
  request.put("request", step.request());
  writeText(new File(stepsDir, prefix + ".request.json5"), JsonTool.serialize(request, true));
  ```
- 问题：`RecordingPayloadMask` 只被用于 rpc `requestBody`（`appendRpcRequestBody`）和 http-raw body；graphql `requestVariables`、`requestQuery`（mutation 字面量可含密码）、以及整个 `responseBody`（登录响应中的 token/JWT）都明文进入内存会话，并在 export 时原样写入 `backend/steps/*.request.json5` / `*.response.json5`。导出器的 fail-closed 仅调用 `sensitiveRules.findViolation(entity, headers, …)` 针对表数据，对 steps 载荷无任何扫描；而 `redactionProof.backendApplied=true` 仍在 manifest 中声明「后端已脱敏」，属误导性声明。http-raw 路径同理：`maskBody` 对非 JSON 体（如 `application/x-www-form-urlencoded` 的 `password=...`）原样保留（`RecordingHttpServerFilter.java:238-247`）。
- 建议：对 `requestVariables`、`requestQuery`、`responseBody`（解析后）统一过 `RecordingPayloadMask.mask`；非 JSON 文本体要么按键值粗筛要么登记 `requestBodyCaptureGap` 而不落原文；导出器对 steps 载荷递归扫描敏感键并 fail-closed；`redactionProof.backendApplied` 按真实覆盖面计算。

### [Major] F-nop-devtools-recorder-05 `LiveRecordingSession.metadata` 为非线程安全 `LinkedHashMap`，被 WS 线程写、请求线程并发读
- 位置：`.../recorder/LiveRecordingSession.java:49,103-108`；读取方 `RecordingHttpServerFilter.java:172`（`session.metadata()`，每个入站请求）、`RecordingGatewaySpi.java:173`
- 证据：
  ```
  private final Map<String, Object> metadata = new LinkedHashMap<>();
  public void setMetadata(String key, Object value) { metadata.put(key, value); }
  public Map<String, Object> metadata() { return new LinkedHashMap<>(metadata); }
  ```
- 问题：`setMetadata`（record.start 的 options 循环，WS 线程）与 `metadata()`（HTTP 请求线程做归属核验）无同步；与 `entries` 使用 `synchronized` 的做法不一致。并发时 `new LinkedHashMap<>(metadata)` 可能抛 CCE/看不到 `allowCrossUser`。后者是**安全相关读取**（cross-user 判定），读取异常会被 `resolveSession` 的 catch 吞掉变成「拒绝」，读不到半写状态则取决于时序。
- 建议：改为 `ConcurrentHashMap`（或与 `entries` 一样对 setMetadata/metadata 加 `synchronized`）。

### [Minor] F-nop-devtools-recorder-06 内存预算按「累计写入量」计而非「当前占用」，与 `max-entries` 上限语义冲突
- 位置：`.../recorder/LiveRecordingSession.java:130-149`
- 证据：
  ```
  if (entries.size() >= maxEntries) {
      entries.remove(0);
      droppedCount.incrementAndGet();
  }
  entries.add(new LinkedHashMap<>(entry));
  long total = estimatedBytes.addAndGet(Math.max(0L, estimatedSize));
  ```
- 问题：丢弃最早条目时 `estimatedBytes` 不回减，预算是累计值：一个长会话即使内存被 `maxEntries` 有界限制住，也会在累计写入达到 64MB 时被自动 SEALED 并标记 `truncated`——与文档「内存预算达到 100% 自动封存」的直觉不符，也使 `max-entries` 的「丢弃最早」策略几乎总先于/伴随预算触发。另外 `entries.remove(0)` 对 `ArrayList` 是 O(n)，`maxEntries=10000` 时每次 append 搬移 1 万元素（ORM `postLoad` 每行一条，易触发）；`estimateSize` 对嵌套 Map 只算 `toString().length()`，而 `beforeImage`/`headers` 都是嵌套 Map，估算既可能高估（toString 开销）也可能低估。
- 建议：维护条目级 size 列表（ArrayDeque<Entry{map,size}>），丢弃时同步减去；或把预算定义为当前占用。`entries` 改 `ArrayDeque`。

### [Minor] F-nop-devtools-recorder-07 `TouchLedger.Entry.sourceSessions` 为非线程安全 `LinkedHashSet`，被并发请求线程写入
- 位置：`.../recorder/ledger/TouchLedger.java:30,67-73`
- 证据：
  ```
  private final Set<String> sourceSessions = new LinkedHashSet<>();
  void accumulate(String sessionId, long now) {
      count.incrementAndGet();
      lastSeen = now;
      if (sessionId != null) sourceSessions.add(sessionId);
  }
  ```
- 问题：`record()` 的快路径（`entries.get(key)` 命中）无锁直接调用 `accumulate`；同一录制会话内并发请求（同 sessionId）并发 `add` 可破坏 HashSet 结构；`toBlob` 时 `new ArrayList<>(e.sourceSessions())` 与写并发也会 CCE。另 `TouchLedgerStore.removeSession` 的 `ledgers.isEmpty()` 与并发 `ledgerFor` 存在 check-then-act 竞态（listener 被 uninstall 后不再 reinstall，直到下次 `ledgerFor`——可接受但不对称）。
- 建议：`ConcurrentHashMap.newKeySet()`。

### [Minor] F-nop-devtools-recorder-08 `mergeInto` / `BlobWriter.merge` 按 count 逐次循环 `record`，O(总触达次数)
- 位置：`.../ledger/TouchLedger.java:122-129`；`.../ledger/TouchLedgerBlobWriter.java:96-100`
- 证据：
  ```
  for (long i = 0; i < count; i++) {
      String sid = ...;
      merged.record(kind, touchKey, sid);
  }
  ```
- 问题：热 biz action 的 count 可达 10^5~10^6，merge 在 `@BizQuery merge`（admin）中同步执行，每次 `record` 走 ConcurrentHashMap get + AtomicLong；多账本合并可能耗时数秒并阻塞 biz 线程。且 merge 时只保留 `sourceSessions[0]`，其它来源会话丢失（与 Javadoc「来源会话并集」不符）。
- 建议：提供 `Entry.accumulate(sessionIds, count)` 批量累加接口；merge 传完整会话集。

### [Minor] F-nop-devtools-recorder-09 `export()` 先写文件再 `transitionTo(EXPORTED)`，且 EXPORTED 后会话不可再导出、不可 abort 之外任何操作；导出失败时状态与磁盘不一致
- 位置：`.../recorder/RecordingGatewaySpi.java:118-142`
- 证据：
  ```
  Map<String, Object> result = exporter.export(bundleData, new File(bundleDirPath), format);
  session.transitionTo(RecordingState.EXPORTED);
  ```
- 问题：导出器中途抛 `UNMASKED_SENSITIVE_COLUMN` 时已写出部分文件（目录残留，无清理），会话仍 SEALED 可重试（这点尚可）；但 `EXPORTED` 是终态，reaper 不回收（见 F-02）。`exportZipBase64` 先在内存中构建完整 zip（`ByteArrayOutputStream`）再检查 4MB 预算，预算检查无法防止内存峰值；且 zip 形态仍在磁盘留下整个 dir 产物不清理。
- 建议：先校验预算再 base64（流式统计）；失败时清理残留目录；EXPORTED 纳入 reaper 回收。

### [Minor] F-nop-devtools-recorder-10 `TouchLedgerQueryBizModel` 的 `ledgerId` 直接拼接文件路径，未做 key 转义
- 位置：`.../recorder/ledger/TouchLedgerQueryBizModel.java:110-111`；`TouchLedgerBlobWriter.java:95`；gateway `DevToolsVfsStore.toFile`：`new File(writeRoot, vfsPath.substring(1))`
- 证据：
  ```
  byte[] bytes = requireStore().getContent(TouchLedgerBlobWriter.VFS_TOUCH_LEDGER_DIR, ledgerId + ".json");
  ```
  `DevToolsVfsStore` 已有 `escapeKey`（含 `..` 防护）但 `getContent/putContent` 路径未使用。
- 问题：`getLedger/aggregate/merge` 虽有 `@Auth(roles="admin")`，admin 仍可传 `../../x` 读 `writeRoot` 下任意 `.json` 文件（store 的 `toFile` 不做规范化校验）。同类 store 的 `getMedia` 已用 `escapeKey`，此处不一致。
- 建议：对 `ledgerId` 使用 `DevToolsVfsStore.escapeKey` 或校验 `^[a-f0-9]{64}$`。

### [Minor] F-nop-devtools-recorder-11 回放器修改全局静态 `TestClock` 锚点且不恢复；`actualRows` 为 null 时 NPE
- 位置：`.../recorder/replay/RecordingBundlePlayer.java:144`（`TestClock.installAnchor`）、`:403-406`
- 证据：
  ```
  TestClock.installAnchor(number.longValue());
  ...
  List<Map<String, Object>> actualRows = expectedTableReader.readRows(entity);
  for (Map<String, Object> expected : expectedRows) { verifyExpectedRow(entity, expected, actualRows, replayScope); }
  ```
- 问题：`installAnchor` 是进程级静态状态，回放结束后无 finally 复位，污染同 JVM 内后续 AutoTest；`readRows` 返回 null 时 NPE 而非 `REPLAY_ENV_MISSING`。`resolveVarMarkers` 遇到未解析的 `@var:` 标记静默保留字面量发给引擎，应显式报 `MATCH_FAIL`/缺变量错误。
- 建议：replay 用 try/finally 保存并恢复 clock anchor；对 null 行集与未解析变量显式抛 `NopException`。

### [Minor] F-nop-devtools-recorder-12 用 `IllegalStateException` 而非 `NopException`/模块异常类
- 位置：`.../replay/H2ReplaySequenceManager.java:35,60`；`.../export/RecordingBundleExporter.java:185`；`.../ledger/TouchLedgerBlobWriter.java:149`
- 证据：
  ```
  throw new IllegalStateException("advance identity failed: " + table + "." + column, e);
  ```
- 问题：违反错误处理两层约定（非裸 RuntimeException，但既非 `NopException+ErrorCode` 也非模块级异常类）；回放器 `loadFixture` 会 `NopException.adapt` 包装，但 `H2ReplaySequenceManager` 也可能被宿主直接调用。`advanceIdentityTo` 以字符串拼接表名/列名进 DDL，来源为实体元数据，非用户输入，风险低但宜校验标识符。
- 建议：增加 `ERR_DEVTOOLS_RECORDER_REPLAY_SEQ_ADVANCE_FAIL` 并抛 `NopException`。

### [Nit] F-nop-devtools-recorder-13 错误码消息中英混用
- 位置：`.../recorder/NopRecorderErrors.java:59-74`
- 证据：
  ```
  ErrorCode ..._TOUCH_LEDGER_WRITE_FAIL = define("...", "touch ledger blob write failed");
  ```
  同文件其余 12 条为中文（`@Locale("zh-CN")`）。
- 问题：AGENTS.md 要求消息英文，而本仓库 ErrorCode 主流为中文；本文件自身不一致。待项目裁定统一。
- 建议：同文件统一语言。

### [Nit] F-nop-devtools-recorder-14 导入分组/未使用导入
- 位置：`.../replay/RecordingBundlePlayer.java:3-19`；`.../replay/ReplayEngineAdapter.java`；`.../replay/PreservePkFixtureLoader.java`
- 证据：
  ```
  import io.nop.core.lang.json.JsonTool;
  import io.nop.autotest.bundle.FixtureBundleExporter;   // io.nop.autotest 应在 io.nop.core 之前
  ```
  `RecordingBundlePlayer` 未使用：`ApiRequest`、`ContextProvider`、`IRpcServiceInvoker`、`TreeMap`、`IEvalScope`(使用)；`PreservePkFixtureLoader` 未使用 `HashMap`。大量全限定名内联（`io.nop.devtools.recorder.ledger.TouchLedger`、`java.util.zip.*`）降低可读性。
- 建议：整理导入，补 `import`。

## 已核对无问题项
- 生成文件：本批次全部为新增普通 Java 源文件与 `beans.xml`（非 `_` 前缀、非 `_gen/`），无手改生成文件。
- 装饰器/拦截链对业务路径的影响：`RecordingOperationInvoker`/`RecordingGraphQLLogger`/`RecordingDaoMetricsWrapper`/`RecordingOrmCollector`/`TouchLedgerActionDecorator` 均先 `activeSessionCount()==0` 或 `RecordingContext==null` 短路；所有采集逻辑包 `catch (Throwable)`；`task.apply` 异常原样 rethrow；`delegate.*` 指标调用先于采集且不被采集异常影响。
- 并发：`LiveRecordingSession.entries` 所有读写 `synchronized`；`RecordingContext` 内部集合为 ConcurrentHashMap/newKeySet；`TxnBuffer` 对 `rows` 的 record/completion 均 `synchronized(this)`；`TouchLedger.record` 新键路径双检锁；`RecordingSessionManager.ensureReaper` 幂等、daemon 线程、`shutdown` 释放。
- 内存有界：`maxEntries`、`max-active-sessions`（create 时校验）、`touch-ledger.max-entries`（store 构造，生效但不可配，见 F-01）、`http-raw-body-max-chars`、`export-frame-budget-bytes` 均有上限；预算语义问题见 F-06。
- 敏感头：`authorization/cookie/x-access-token/set-cookie` 已掩码；rpc body 过 `RecordingPayloadMask`；导出 fixture/expected 表 fail-closed 扫描敏感列。
- GraphQL/biz 端点：`DevTouchLedger` 三个 `@BizQuery` 均 `@Auth(roles="admin")`；录制控制面 `record.*` 经 `requireRecordPermission()`；`appendClientEntries`/`resolveSession` 归属校验 fail-closed。
- 资源关闭：`H2ReplaySequenceManager` try-with-resources 关闭 Connection/Statement/ResultSet；`zipDirectory` 关闭 ZipOutputStream；`RecordingVarCollector` 有 `destroy-method` 恢复全局实例。
- 未使用 Spring 专有模式（`@Value/@Component/@Aspect`）；命名/缩进 4 空格符合。
- 测试：`src/test` 区间内 39 文件 +6518 行（含 e2e），覆盖面充分；F-01/F-02 的缺口（配置生效、配额回收）未见对应断言。

## 统计
- Blocker: 0, Major: 5, Minor: 7, Nit: 2
