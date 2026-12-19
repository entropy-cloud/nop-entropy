# nop-stream-core-part3 审查结果

## 范围与覆盖
- 读取的 patch 文件（均用 read 分块完整读完）：
  - `parts/nop-stream_nop-stream-core.part3.patch`（1338 行，18 个文件，2 段读完）
  - `html/modules/nop-stream_nop-stream-sql.patch`（498 行，4 个文件）
  - `html/modules/nop-stream_nop-stream-cep.patch`（386 行，6 个文件）
  - `html/modules/nop-stream_nop-stream-connector.patch`（250 行，4 个文件）
  - `html/modules/nop-stream_nop-stream-format-avro.patch`（236 行，3 个文件）
  - `html/modules/nop-stream_nop-stream-rocksdb.patch`（301 行，3 个文件）
- 未覆盖/跳过：无

## Findings

### [Major] F-nop-stream-core-part3-01 Avro subject URL 编码对非 ASCII 字符产生乱码
- 位置：`nop-stream/nop-stream-format-avro/src/main/java/io/nop/stream/format/avro/AvroSchemaRegistryClient.java:213-225`
- 证据：
  ```java
  for (byte b : subject.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
      char c = (char) (b & 0xFF);
      if (Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' || c == '~') {
          sb.append(c);
      } else {
          sb.append('%').append(String.format("%02X", b));
      }
  }
  ```
- 问题：UTF-8 多字节序列的首字节落在 0xC2–0xF4，`(char)(b & 0xFF)` 得到 `Â/Ã/Ä…` 等 Latin-1 字母，`Character.isLetterOrDigit` 为 true，于是被原样追加为字符；随后 `URI.create` 再按 UTF-8 编码该字符，得到与原始字节不同的序列（如 `é` = `C3 A9` → `Ã` + `%A9` → `C3 83 C2 A9`）。javadoc 声称修复「non-ASCII subject」，实际对非 ASCII subject 仍然构造出错误 URL（404 或注册到错误 subject）。同文件 `registerSchema`（:193）与 `getLatestSchema`（:266）均依赖它。
- 建议：按码点判断：仅当 `b < 0x80` 且为 unreserved 字符时直通，否则一律 `%XX`（即把条件改为 `(b & 0x80) == 0 && (Character.isLetterOrDigit(c) || …)`），或直接用 `URLEncoder.encode(subject, UTF_8).replace("+", "%20")`；补一条非 ASCII subject 的单测（现有 `TestAvroWireFormatBs6` 未覆盖）。

### [Minor] F-nop-stream-core-part3-02 RocksDB 目录布局变更缺少迁移说明，遗留根目录文件永不回收
- 位置：`nop-stream/nop-stream-rocksdb/src/main/java/io/nop/stream/rocksdb/RocksDBStateBackend.java:157-170, 213-242`
- 证据：
  ```java
  if (startupCleaned().compareAndSet(false, true)) {
      cleanupOrphanedInstanceDirs();
  }
  Path instancePath = claimInstanceDir();
  ...
  Pattern.compile("^inst-\\d+$")   // 仅匹配 inst-N
  ```
- 问题：slot 0 从 `<dbPath>` 根目录改为 `<dbPath>/inst-0`。升级前写在根目录下的 SST/MANIFEST/LOCK 以及 `<dbPath>-checkpoints` / `<dbPath>-restore`（`RocksDBKeyedStateBackend.java:1119,1305` 由 dbPath 派生）既不被读取也不被清理，静默残留占盘；未开启 checkpoint 而依赖本地 RocksDB 重启的嵌入式用法会在升级后静默丢失本地状态，patch 内无兼容说明。
- 建议：在 owner doc / 变更说明中登记布局变更与恢复前提（必须从 checkpoint 恢复）；启动清理对根目录下遗留的 RocksDB 文件（`CURRENT`/`MANIFEST-*`/`*.sst`）给出一次性 WARN 或迁移。

### [Minor] F-nop-stream-core-part3-03 RocksDB 孤儿目录清理与其它进程新建 backend 之间存在竞态
- 位置：`nop-stream/nop-stream-rocksdb/src/main/java/io/nop/stream/rocksdb/RocksDBStateBackend.java:232-244`
- 证据：
  ```java
  Path lockFile = instDir.resolve("LOCK");
  if (!Files.exists(lockFile)) {
      return true;          // 无 LOCK 即视为可回收
  }
  ```
- 问题：另一 JVM 刚 `claimInstanceDir` 命名了 `inst-N` 但尚未 `RocksDB.open` 创建 LOCK（或 `ACTIVE_INSTANCE_DIRS` 只在本 JVM 可见）时，本 JVM 的启动清理会删除其目录；`deleteRecursively` 只 WARN，双方都无明确错误。另外 `RocksDBKeyedStateBackend.java` close 回调仅 `catch (RuntimeException)`，`Error` 会跳过后续错误聚合（影响很小）。
- 建议：回收前在目标目录写一个 tombstone/重命名后再删除（rename 失败即视为占用），或把回收限制为「mtime 早于本进程启动时间」的目录。

### [Minor] F-nop-stream-core-part3-04 SqlScalarXplPrinter 绑定名与输出名脱钩，printer 复用即生成未定义局部变量
- 位置：`nop-stream/nop-stream-sql/src/main/java/io/nop/stream/sql/compile/SqlScalarXplPrinter.java:102-129, 172-175`
- 证据：
  ```java
  private String bind(String code) {
      String name = "__e" + (tempCounter++);
      bindings.add(code);
      return name;
  }
  ...
  sb.append("let __e").append(i).append(" = ")   // i = list index，不是 tempCounter
  ```
- 问题：`drainBindings()`/`drainBindingsInline()` 用列表下标命名，而 `bind()` 用独立计数器。当前每个调用点都新建 printer（`StreamSqlCompiler.java:778,1074,1162,1192,1230`），所以暂时正确；一旦同一 printer 二次 `print + drain`，第二次生成的引用 `__e5…` 与输出 `let __e0…` 不匹配，产出引用未定义局部变量的 XPL。另外 `drainBindingsInline` 为 O(n²) 且每层 `replaceAll` 编译正则，深层 key 表达式仍会指数膨胀（注释已承认）。
- 建议：`drain*` 中 `tempCounter = 0`，或让绑定保存 `(name, code)` 对并按 name 输出；`replaceTemp` 预编译 `Pattern`。

### [Minor] F-nop-stream-core-part3-05 StreamSourceOperator 关闭共享的 AutoCloseable source function，无幂等保护
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/StreamSourceOperator.java:417-422`
- 证据：
  ```java
  if (sourceFunction instanceof AutoCloseable) {
      try {
          ((AutoCloseable) sourceFunction).close();
      } catch (Exception e) {
          LOG.warn("Error closing AutoCloseable source function during close", e);
      }
  }
  ```
- 问题：非 `SubtaskShardedSourceFunction` 的 source function 在所有 subtask 间共享（`provider()` 直接复用 `sourceFunction`），parallelism>1 时同一实例被 close N 次，且 connector 自己的注入面若已 close 则是二次 close。函数若非幂等 close 会在后续 subtask 仍运行时提前释放 HttpClient/wire-format。
- 建议：close 只在非共享（sharded）函数上执行，或用 `sharedClosed` 标志/引用计数保证只关闭一次；并在 `SubtaskShardedSourceFunction`/connector 文档中写明 close 所有权。

### [Minor] F-nop-stream-core-part3-06 公共 API 兼容性：三处无迁移说明的破坏性变更
- 位置：
  - `nop-stream/nop-stream-rocksdb/src/main/java/io/nop/stream/rocksdb/RocksDBStateBackend.java`（删除 `@Deprecated public int getShardCount()`）
  - `nop-stream/nop-stream-format-avro/src/main/java/io/nop/stream/format/avro/AvroSchemaRegistryClient.java:96`（public record `CachedSchema(int id, Schema schema)` → 三元组）
  - `nop-stream/nop-stream-cep/.../cep/time/TimerService.java`（删除 public `@Internal` 接口）
- 证据：
  ```java
  record CachedSchema(int id, Schema schema, long fetchedAtMillis) {}
  ```
- 问题：仓内无调用方（已 grep `getShardCount` / `CachedSchema(` / `TimerService`），`TimerService` 标注 `@Internal` 可接受；但 `RocksDBStateBackend.getShardCount()` 原注释明确写「retained for source compatibility」，本区间直接删除且无替代；`CachedSchema` 构造器 arity 变化会让外部自定义反序列化/测试编译失败。
- 建议：保留 deprecated 桥接一个版本，或在变更说明中登记为 breaking change 并列回归面。

### [Minor] F-nop-stream-core-part3-07 WindowOperator paneKey 备忘字段未声明 transient
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/windowing/WindowOperator.java:1552-1554`
- 证据：
  ```java
  private K lastPaneKeyKey;
  private W lastPaneKeyWindow;
  private String lastPaneKeyValue;
  ```
- 问题：`WindowOperator` 为 `Serializable`，这三个每 record 缓存会进入 Java 序列化图（当前 `provider()` 走构造拷贝不经过序列化，影响有限），与同类 `triggerAccumulatorIndex` 的 `transient` 声明不一致；`close()` 置 null 只是兜底。
- 建议：三者加 `transient`。

### [Minor] F-nop-stream-core-part3-08 MergingWindowSet.persist 对非 TimeWindow 的 W 抛 ClassCastException
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/windowing/MergingWindowSet.java:112-115`
- 证据：
  ```java
  newState.add(new MergingWindowEntry((TimeWindow) entry.getKey(),
          (TimeWindow) entry.getValue()));
  ```
- 问题：构造器与 persist 的 `@SuppressWarnings("unchecked")` 掩盖了运行期 `ClassCastException`；类签名仍是 `W extends Window`，任何非 `TimeWindow` 的自定义 `MergingWindowAssigner` 会在 checkpoint 时以无上下文的 CCE 失败，而不是带说明的 `StreamException`。
- 建议：在构造时校验 `windowAssigner` 产出类型或对非 TimeWindow 抛 `StreamException(ERR_STREAM_UNSUPPORTED)` 并说明 checkpoint 兼容性断裂。

### [Minor] F-nop-stream-core-part3-09 CepOperator 生产代码中的诊断开关与中文注释、INFO 级打印 key 值
- 位置：`nop-stream/nop-stream-cep/src/main/java/io/nop/stream/cep/operator/CepOperator.java:152-158, 1036-1039`
- 证据：
  ```java
  // WI6 恢复收敛专项诊断开关（系统属性 + 默认关）：开启后每 50 条输入打印一次
  private static final boolean CEP_INPUT_TRACE = Boolean.getBoolean("nop.stream.cep.input-trace");
  LOG.info("CEP input trace [{}]: {} records consumed, currentKey={}", ..., getCurrentKey());
  ```
- 问题：`currentKey` 是业务数据，INFO 级输出可能把用户键值写入日志（C 类日志泄漏）；系统属性未在 `NopCepConfigs`/文档登记；中文注释与周边英文注释混杂。
- 建议：改 `LOG.debug` 且不打印 key 值（或仅打印 key 类型/哈希），把开关登记到配置文档；注释统一英文。

### [Minor] F-nop-stream-core-part3-10 2PC sink 的 provider 组装逻辑重复两份
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/StreamSinkOperator.java:277-291` 与 `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/assembly/StreamJobBuilder.java:439-446`
- 证据：
  ```java
  // StreamJobBuilder
  tpc.forTaskLocation(fnCtx.getLocation()));
  return fnCtx -> new io.nop.stream.core.operators.StreamSinkOperator<>(fn);
  ```
- 问题：`TwoPhaseCommitSinkFunction#forTaskLocation` 的分派在 operator 与 builder 各写一份，后续修改（例如新增 fenced/幂等分支）容易只改一处。
- 建议：builder 委托 `operator.provider()` 或抽成单一静态工厂。

### [Nit] F-nop-stream-core-part3-11 MessageSource 构造器使用裸 IllegalArgumentException
- 位置：`nop-stream/nop-stream-connector/src/main/java/io/nop/stream/connector/MessageSource.java:56-66`
- 证据：
  ```java
  throw new IllegalArgumentException("messageService is required");
  ```
- 问题：模块内其它错误走 `StreamException + ErrorCode`；消息为英文，且为既有代码搬移，非新增缺陷。
- 建议：统一为 `StreamException(ERR_STREAM_NULL_ARG)`。

### [Nit] F-nop-stream-core-part3-12 内联全限定类名代替 import
- 位置：`nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/StreamFilter.java:42`、`StreamFlatMap.java:38`、`StreamMap.java:62`、`StreamReduceOperator.java:63`、`StreamSinkOperator.java:277`、`WindowOperator.java:563`、`CepOperator.java:352` 等
- 证据：
  ```java
  public io.nop.stream.core.assembly.OperatorProvider provider() {
  ```
- 问题：`OperatorProvider` 在每个覆盖点重复内联全限定名，`EquiJoinOperator`/`OverWindowOperator` 内又对 `TaskLocation`、`java.util.Objects` 内联；偏离导入分组约定。
- 建议：统一 import `io.nop.stream.core.assembly.OperatorProvider`。

## 已核对无问题项
- `StreamOperator.provider()` 默认实现：shareable → 返回 this，否则 fail-fast typed `StreamException(ERR_STREAM_UNSUPPORTED)`，英文消息；`copyForSubtask*` 三个变体删除后仓内无残留调用（StreamJobBuilder / OperatorChain 已切换到 provider）。
- `SubtaskCtx.getLocation()` 构造时强制非 null（`SubtaskCtx.java:38-41`，匿名上下文给占位 TaskLocation），`WindowOperator`/`CepOperator`/`StreamSinkOperator`/`StreamSourceOperator` 中 `location.getJobId()`/`forTaskLocation(location)` 无 NPE 风险；`subtaskIndex` 为 -1 时 `StreamSinkOperator` 之前有 `Math.max(…,0)`，现改由 `forTaskLocation` 承担（需 connector 侧保证，属既有契约）。
- `WindowedStreamImpl.java:199-207` 在声明期拒绝 `canMerge()==false` 的 trigger 与 merging assigner 组合，`CountTrigger.onMerge` 的新 fail-fast 仅为运行期兜底，使用 `StreamException + ErrorCode`。
- `EquiJoinOperator` 改用 `sortedEntries`：注释确认 entry 顺序 = comparator 顺序、value 引用与 `valueAt` 一致，matched 标志写入路径未变。
- `MergingWindowEntry` 为新增 `@DataBean`，修复 checkpoint JSON 门禁；checkpoint 格式不兼容已在 javadoc 明示。
- SQL：`compileNode`/`compileTransformNode` 为 `ISqlStreamCompiler` 新 SPI，仓内唯一实现 `StreamSqlCompilerProvider` 与 `SqlIrExpander` 已同步；`assembleScalarBody` 把 `import` + `let` + `return` 组装为合法 XPL；AND/OR 的短路绑定顺序（右操作数子绑定先于其引用者入列）在 `drainBindings` 下依赖顺序正确；未发现 SQL 文本直接拼接进可执行语句的新注入面（生成的 XPL 仍经既有编译器）。
- CEP：`TimerService` → `TimeContext` 收敛，`ContextFunctionImpl` 实现 `TimeContext`；`drainDueBuckets(nfaState, time, true, …)` 的 `dueOnly` 语义为 `ledger.headSet(limit, true)`，与「只排已到期桶」的修复意图一致。
- Connector：`FileTwoPhaseCommitSink.probeAtomicRenameSupport` 的 finally 清理两个探针文件；`isFencedEpoch` 为基类 protected 且 `saveState` fenced 分支委托 super；`epochPattern` 懒编译为 benign race；`TreeMap.Entry` → `Map.Entry` 修正。
- Avro：TTL 构造注入并 fail-fast，`withStatusCode` 结构化状态码替代字符串匹配；`HttpClient` 关闭路径未变。
- RocksDB：`incrementalCheckpointEnabled` 默认改 false 与 coordinator 侧校验一致；`ACTIVE_INSTANCE_DIRS` 为 `ConcurrentHashMap.newKeySet()`，`claimInstanceDir` 构造失败时回滚登记；close 回调在 DB 关闭后触发并置 null 防重复。
- 错误处理：本批次未新增裸 `RuntimeException`，所有新增异常消息为英文。
- 生成文件：diff 未触及任何 `_` 前缀文件或 `_gen/`。
- IoC：无 `@Inject private`、`@Value`、`@Component` 新增。
- 测试：`git diff --stat <base> HEAD` 显示相关模块 src/test 有 22 个文件、+1437 行配套变更（含 `TestBackendDirectoryIsolation`、`TestAvroRegistryCacheInvalidationBS5`、`TestAvroWireFormatBs6`）；缺非 ASCII subject 单测（见 F-01）。

## 统计
- Blocker: 0, Major: 1, Minor: 9, Nit: 2
