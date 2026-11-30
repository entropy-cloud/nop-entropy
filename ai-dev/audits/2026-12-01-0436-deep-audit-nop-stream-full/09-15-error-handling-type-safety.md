# 维度 09+15：错误处理与错误码 / 类型安全与泛型

- 审计日期: 2026-12-01（盲审，仅 live code）
- 审计方式: 独立子代理初审 1 轮；复核状态见 summary.md

## 定量分类表（可复现 grep 模式，范围 `nop-stream*/src/main`，不含 test）

| 模式 | 命中 | 说明 |
|---|---|---|
| `grep -rn "throw new"` | 1368 行 | 总 throw 点 |
| `throw new (StreamException\|StreamRuntimeException\|CheckpointStorageException\|MalformedPatternException)(ERR_*` | **1082 (79%)** | NopException 子类 + ErrorCode |
| 字符串构造器 | **31 (2%)** | 模块异常 + 英文消息 |
| 裸 `RuntimeException/IllegalArgumentException/IllegalStateException/UnsupportedOperationException` | **124 (9%)** | cep 4 / connector 5 / batch 3 / debezium 2 / core 24 / flow 47 / runtime 16 / sql 3 / example 20；**bare RuntimeException = 0** |
| 其它 | IOException 25、MalformedPatternException 22（EP 公有 API）、StreamAvroException 7 等 | |
| `.param(` | 1700 | 错误码上下文参数使用充分 |
| 字符串字面量含中文 | 5 处（其中异常消息 2 处） | 见 09-01 |
| `@SuppressWarnings("unchecked")` | **268**：core 159 / rocksdb 58 / cep 16 / runtime 19 / 其余 ≤4 | |
| 错误码定义 | NopStreamErrors 112 个 + NopCepErrors 10 个；命名 100% `nop.err.stream.*` / `nop.err.cep.*`，0 越界前缀 | |

模块级异常类齐备：`StreamRuntimeException` / `StreamException`（四构造器齐全）、`CheckpointStorageException`、`MalformedPatternException`（ErrorCode 构造器齐备）；唯一例外 `StreamAvroException extends RuntimeException`（见 09-06）。

## 第 1 轮（初审）

### [维度09-01] StreamModelNormalizer 异常消息含中文（违反英文消息规约）

- **文件**: `nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/normalize/StreamModelNormalizer.java:120-122, 399-412`
- **证据片段**:
  ```java
  throw new IllegalArgumentException("normalize: duplicate pattern spec id "
          + p.getId() + " — single-pattern patternRef 与多 pattern 展开共享"
          + "一个 id 空间，必须全局唯一");
  ```
- **严重程度**: P2
- **现状**: 规范化层 IllegalArgumentException 消息混入 4 处大段中文句子。
- **风险**: 违反"错误消息必须为英文"规约；日志聚合/告警匹配/错误码检索不可稳定 grep。
- **建议**: 翻译为英文，长解释迁到 ErrorCode 模板。
- **信心水平**: 高（字面命中）
- **误报排除**: `EpochLedgerConfigs.java` 的中文在 `@Description` 元数据中，非异常消息。
- **复核状态**: 未复核

### [维度09-02] keyed state 快照失败重抛时丢失原始异常（lost cause）

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/task/StreamTaskInvokable.java:669-674`
- **证据片段**:
  ```java
  } catch (Exception e) {
      throw new io.nop.stream.core.exceptions.StreamException(
              io.nop.stream.core.exceptions.NopStreamErrors.ERR_STREAM_INVALID_STATE)
              .param(io.nop.stream.core.exceptions.NopStreamErrors.ARG_DETAIL,
                      "keyed state snapshot failed: " + e.getMessage());
  }
  ```
- **严重程度**: P2
- **现状**: checkpoint 快照路径异常只保留 `e.getMessage()`，未传 cause；同文件 582-585、Task.java:266 等均正确保留 cause，此为孤例漂移。
- **风险**: checkpoint 失败时堆栈丢失（序列化器 vs RocksDB 写失败无法区分）；e.getMessage() 为 null 时消息退化为 "...: null"。
- **建议**: 改为 `new StreamException(ERR_STREAM_INVALID_STATE, e).param(...)`。
- **信心水平**: 高
- **误报排除**: 上下文确认是 checkpoint 快照路径；Task.java:236 的 closeEx 为条件性保留，不属丢失。
- **复核状态**: 未复核

### [维度09-03] checkpoint 提交 fan-out 失败仅 LOG.error（有补偿机制，降级 P3）

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/checkpoint/CheckpointCoordinator.java:1231-1239`（配合 1913-1930）
- **证据片段**:
  ```java
  } catch (Exception e) {
      LOG.error("Commit fan-out for checkpoint {} failed", fanoutCheckpointId, e);
  }
  ```
- **严重程度**: P3
- **现状**: 内层 `notifyParticipantsFinishCommit` 逐 participant try/catch，失败者入 `failedCommitParticipants` 由 `retryFailedCommits()` 周期重试，连续失败升级 `failJob`——sink 2PC finishCommit 失败不会静默丢失。
- **风险**: 仅当 `retryFailedCommits()` 自身抛出（escalation handler 内部异常）时落到外层 catch，该轮重试停摆，依赖下一 epoch fan-out 再调 retry。
- **建议**: 外层 catch 中把该 epoch 重新登记回 `failedCommitParticipants`。
- **信心水平**: 中高
- **误报排除**: notifyParticipantsFinishCommit 本身不向外抛，非常规吞异常。
- **复核状态**: 未复核

### [维度09-04] TaskExecutor.awaitCompletion 将任务异常降为 DEBUG 日志

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/execution/task/TaskExecutor.java:316-321, 360-362`
- **证据片段**:
  ```java
  try {
      entry.getValue().get();
  } catch (Exception e) {
      LOG.debug("Task {} completed with exception", entry.getKey(), e);
  }
  ```
- **严重程度**: P3
- **现状**: Javadoc 契约明确"调用方应遍历 task.getError()"；Task.java 已把 Throwable 写入 error 并 CAS 到 FAILED，状态未丢。
- **风险**: 新调用方忘记检查 `task.getError()` 时，失败任务在 INFO 级日志下不可见。
- **建议**: 至少升 LOG.warn 一行（无堆栈），DEBUG 保留完整堆栈。
- **信心水平**: 高（现状）/ 中（风险）
- **误报排除**: 本地嵌入执行器收尾路径，非集群故障检测路径。
- **复核状态**: 未复核

### [维度09-05] 约 124 处裸 JDK 异常用于模块内参数/装配校验，绕过错误码体系

- **文件**: 代表：`flow/.../normalize/StreamModelNormalizer.java`（47 处）、`core/.../assembly/StreamJobBuilder.java:68`、`runtime/.../launch/`（16 处）、`sql/.../eval/StreamScalarFunctionResolver.java:136`
- **证据片段**:
  ```java
  throw new IllegalArgumentException("StreamJobBuilder: ir is null");
  throw new IllegalStateException("unknown UDF function: " + fnName);
  ```
- **严重程度**: P3
- **现状**: 全部英文消息、无裸 RuntimeException；集中于 null 前置校验与 XDSL 规范化文法错误，与 79% 的 ErrorCode 主流派不一致。
- **风险**: 调用方无法按 ErrorCode 编程化处理；错误码覆盖率被稀释。
- **建议**: 至少 XDSL 规范化层统一改用 `ERR_STREAM_INVALID_ARG.param(...)`（sql 的 CompileErrors 已示范）。
- **信心水平**: 高
- **误报排除**: fraud-example 的 20 处属示例工程，不计入。
- **复核状态**: 未复核

### [维度09-06] StreamAvroException 脱离 NopException 体系且仅字符串构造器

- **文件**: `nop-stream/nop-stream-format-avro/src/main/java/io/nop/stream/format/avro/StreamAvroException.java:10-18`（使用点 `AvroWireFormat.java:98,125`）
- **证据片段**:
  ```java
  public class StreamAvroException extends RuntimeException {
      public StreamAvroException(String message) {...}
  ```
- **严重程度**: P3
- **现状**: 其它 3 个模块异常类均 extends NopException 并提供 ErrorCode 构造器；唯独 avro 自造 RuntimeException 根，7 处 throw 全为字符串。
- **风险**: 与平台错误码/异常拦截体系断链。
- **建议**: 改 extends StreamException，新增 `nop.err.stream.avro.*` 两个码。
- **信心水平**: 高
- **误报排除**: 重抛处保留 cause，无 lost-cause。
- **复核状态**: 未复核

### [维度09-07] 正面结论（非缺陷，基准对照）

- 错误码命名 100% 合规（112+10 个唯一码）；ARG_* 集中定义 27+ 个；`.param()` 1700 处上下文完整。checkpoint 关键路径均为 fail-fast + cause 保留，**未发现"operator/checkpoint 异常被 log 后既不 fail task 也不触发 restart"的 P0 模式**——Task.java:219 Throwable 统一落 FAILED。InterruptedException 35 处 catch 中 31 处恢复中断标志。System.out/err 全部位于 Main 类/维护 CLI/PrintSinkFunction（Flink 语义），非库代码污染。

## 维度 15 发现

### [维度15-01] RocksDB 状态后端序列化往返类型安全：整体合格，getOrCreateState 缓存命中路径有擦除盲区

- **文件**: `nop-stream/nop-stream-rocksdb/src/main/java/io/nop/stream/rocksdb/RocksDBKeyedStateBackend.java:788-845`（getOrCreateState）、`RocksDBValueSerDe.java:35-42`
- **证据片段**:
  ```java
  @SuppressWarnings("unchecked")
  private <S> S getOrCreateState(StateDescriptor<?> descriptor, ...) {
      if (!restored.stateType().equals(schemaStateType)) {
          throw new StreamException(ERR_STREAM_TYPE_MISMATCH)...
      return (S) existing;   // 同名状态跨泛型取回时无编译期保证
  ```
- **严重程度**: P3
- **现状**: 列族按状态名隔离、恢复时校验 stateType + SerializerFingerprint，不匹配抛 ERR_STREAM_TYPE_MISMATCH/STATE_SCHEMA_MISMATCH，迁移走 StateMigrationRegistry——类型安全整体做得好。但"同名字段第二次 getState 用不同泛型描述符"的返回是裸 unchecked 转型，正确性完全依赖 fingerprint 比较（List\<String\> vs List\<Integer\> 擦除后同形可漏过）。
- **风险**: 运行期才在元素访问处炸 ClassCastException。
- **建议**: getOrCreateState 缓存命中路径同时比较 descriptor 的 valueClass，不一致即抛 ERR_STREAM_TYPE_MISMATCH。
- **信心水平**: 中高
- **误报排除**: JSON-only 序列化是明确设计决策（类注释引用 state-management-design.md §6.1）。
- **复核状态**: 未复核

### [维度15-02] OverWindowOperator 用 `toString()` 拼 RocksDB 缓冲键，非注入编码

- **文件**: `nop-stream/nop-stream-core/src/main/java/io/nop/stream/core/operators/windowing/OverWindowOperator.java:241-246, 276-282`
- **证据片段**:
  ```java
  bufferState.put(key + "\u0000" + ts + "\u0000" + tsKey[1], value);
  bufferState.remove(key + "\u0000" + tsKey[0] + "\u0000" + tsKey[1]);
  ```
- **严重程度**: P2
- **现状**: 与 RocksDBKeyEncoder（JSON 注入编码 + 版本化布局 + 注释明言 injective）不同，OVER 窗口缓冲直接 `key.toString()` + `\u0000` 拼接。`Long 1` 与 `Integer 1`（任意 toString 相同的不同对象）映射到同一缓冲条目。
- **风险**: keyBy 后 key 类型漂移（AVRO/JSON 反序列化数值宽度不同）时，旧 checkpoint 缓冲条目被新键误读/误删——数据正确性问题；`\u0000` 出现在 key 字符串中制造歧义。
- **建议**: 改用 RocksDBKeyEncoder 同款 JSON 编码，统一注入性保证。
- **信心水平**: 中高（拼接确凿；触发依赖 key 类型漂移场景）
- **误报排除**: Memory 后端同路径同规则，非两后端不一致 bug。
- **复核状态**: 未复核

### [维度15-03] `@SuppressWarnings("unchecked")` 268 处库存：绝大多数落在合法动态边界

- **文件**: 全模块；core 159 / rocksdb 58 / cep 16 / runtime 19
- **证据片段**: rocksdb 58 处几乎全是 get*State 泛型桥接（配合 15-01 运行期校验）；cep 16 处为 NFACompiler/SharedBuffer 移植边界；`_gen` 注解为生成器产物。
- **严重程度**: P3
- **现状/建议**: 未发现用 unchecked 掩盖真实业务转型的可疑站点；可在 getOrCreateState 类桥接点加运行期 Class 比较（15-01）。
- **信心水平**: 高（抽查约 30 处）
- **复核状态**: 未复核

### [维度15-04] 公有接口泛型精度：良好（正面记录）

- 算子接口 `OneInputStreamOperator<IN, OUT>`、`AbstractUdfStreamOperator<OUT, F>`、状态描述符、状态后端 `<K>` 全参数化；Object 仅出现在后端内部 namespace 与 XDSL 动态边界（合法）。

### [维度15-05] 12 处 `.param("detail", ...)` 字面量绕过 ARG_DETAIL 常量

- **文件**: 代表 `OverWindowOperator.java:245`（`grep -rn '\.param("detail"' | wc -l` = 12）
- **严重程度**: P3
- **现状**: 值相同行为无差异；常量重命名时字面量站点不被编译器捕获。
- **建议**: 机械替换为常量引用。
- **复核状态**: 未复核

## 最终保留项

| 编号 | 严重程度 | 文件 | 摘要 |
|---|---|---|---|
| 维度09-01 | P2 | StreamModelNormalizer.java:120,399 | 异常消息含中文 |
| 维度09-02 | P2 | StreamTaskInvokable.java:669 | 快照重抛丢 cause |
| 维度15-02 | P2 | OverWindowOperator.java:241 | toString 拼键非注入编码 |
| 维度09-03 | P3 | CheckpointCoordinator.java:1231 | fan-out 外层 catch 无重登记 |
| 维度09-04 | P3 | TaskExecutor.java:316 | 任务异常 DEBUG 级 |
| 维度09-05 | P3 | 多处（124 处） | 裸 JDK 异常绕过错误码体系 |
| 维度09-06 | P3 | StreamAvroException.java | 脱离 NopException 体系 |
| 维度15-01 | P3 | RocksDBKeyedStateBackend.java:788 | getOrCreateState 擦除盲区 |
| 维度15-05 | P3 | 12 处 | .param("detail") 字面量 |

**无 P0/P1**。错误处理是该模块强项（79% ErrorCode、1700 处 param、补偿与 fail-fast 完备）。
