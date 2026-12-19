# connectors-utils 审查结果

## 范围与覆盖
- 读取的 patch 文件（全部完整读完）：
  - `html/modules/nop-utils.patch`（936 行，✓ 读完；主体为 nop-utils/nop-git 整模块删除 + JavaParseTool JAVA_17 修复）
  - `html/modules/nop-stream_nop-stream-connector-kafka.patch`（283 行，✓）
  - `html/modules/nop-stream_nop-stream-connector-debezium.patch`（48 行，✓，纯 javadoc/文案）
  - `html/modules/nop-stream_nop-stream-connector-jdbc.patch`（112 行，✓）
  - `html/modules/nop-stream_nop-stream-connector-batch.patch`（13 行，✓，纯文案）
  - `html/modules/nop-stream_nop-stream-fraud-example.patch`（1373 行，✓，示例代码从 main 源码树删除）
- 未覆盖/跳过：无

## Findings

### [Minor] F-connectors-utils-01 JavaParseTool JAVA_17 语言级修复无配套回归测试
- 位置：`nop-utils/nop-java-parser/src/main/java/io/nop/javaparser/JavaParseTool.java:49-50`（HEAD）
- 证据：
  ```java
  // 与 JavaParserCodeFormatter 对齐（JAVA_17）——修前缺省语言级低于 14，
  // pattern-matching instanceof 等现代语法解析即失败（cobol-simulator WI26 rename 实测）
  parser.getParserConfiguration()
          .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17);
  ```
- 问题：这是行为可见的解析能力修复（缺省语言级导致现代语法解析失败），但 `git diff 5af098b..HEAD -- nop-utils/nop-java-parser/src/test` 为空——没有钉定「现代语法可解析」的回归测试，未来升级 JavaParser 或重构 getJavaParser 时可能无声回退。
- 建议：在 `TestJavaParseTool` 增加一个使用 pattern-matching instanceof / record 语法的解析用例。

### [Minor] F-connectors-utils-02 docs-for-ai 以 fraud-example 中已降级为 test-only 的类作生产示例
- 位置：`docs-for-ai/03-modules/nop-stream-user-guide.md:131`（HEAD）
- 证据：
  ```
  | 非 REPLAYABLE source（如 fraud demo 的 `DirectoryFileSourceFunction`） | typed 拒绝 | 构造期 `ERR_STREAM_INVALID_ARG`，...
  ```
- 问题：本区间内 `DirectoryFileSourceFunction` 已从 fraud-example 的 `src/main` 删除（patch 中整文件删除），现仅存在于 `nop-stream-fraud-example/src/test/java/io/nop/stream/fraud/scenario/DirectoryFileSourceFunction.java`。文档将其表述为 "fraud demo" 的行为示例，读者按文档定位示例类时在模块主源码中找不到，属文档与代码位置的轻度矛盾（类仍存在，故非 Major）。
- 建议：改述为「如 fraud-example 测试场景包的 `DirectoryFileSourceFunction`」或改用仍存在于 main 源码树的示例。

### [Nit] F-connectors-utils-03 JavaParseTool 内联全限定类名而非 import
- 位置：`nop-utils/nop-java-parser/src/main/java/io/nop/javaparser/JavaParseTool.java:50`
- 证据：`com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17`（文件头未 import `ParserConfiguration`）
- 问题：与同模块 `JavaParserCodeFormatter.java:36` 的写法（import 后短名）不一致，风格偏差。
- 建议：统一为 import + 短名。

### [Nit] F-connectors-utils-04 UserHistoryEnricher implements 子句内联全限定名
- 位置：`nop-stream/nop-stream-fraud-example/src/main/java/io/nop/stream/fraud/scenario/UserHistoryEnricher.java:40-42`（HEAD）
- 证据：
  ```java
  implements io.nop.stream.core.common.functions.PerSubtaskFactory<UserHistoryEnricher> {
  ...
  public UserHistoryEnricher forSubtask(io.nop.stream.core.assembly.SubtaskCtx ctx) {
  ```
- 问题：接口与参数类型用内联全限定名，未 import，偏离本仓导入惯例。
- 建议：补 import 后使用短名。

## 已核对无问题项

1. **nop-git 删除零残留（核心检查点，通过）**：`git grep` 全仓 HEAD（排除 `ai-dev/` 历史审计记录与 `nop-tools/nop-git` 新模块）对 `IGitRepository\b`、`io.nop.git.api`、`GitRepositoryImpl`、`GitErrors` 零命中；`nop-utils/pom.xml` `<modules>` 已无 nop-git；无 beans.xml/xpl 残留引用；`docs-for-ai/03-modules/nop-git.md:72-74` §八明确记录了 legacy 模块删除裁定，`04-reference/source-anchors.md` 锚点指向新 `nop-tools/nop-git`，无失效锚点。被删代码自身无未修复缺陷遗留问题（删除即终局）。
2. **fraud-example 删除 1315 行零外部引用**：`FraudDetectionDemo`、`DemoKeyedStateStore`、`MockTransactionGenerator`、`ReplayableCdcSourceFunction`、`CdcEventFixtures`、`DirectoryFileSourceFunction` 在全仓非测试 main 源码、XML、docs-for-ai 中零引用（唯一例外见 F-connectors-utils-02）；被删类在 fraud-example `src/test` 树有对应存活副本（`DemoKeyedStateStore.java`、`MockTransactionGenerator.java`、`ReplayableCdcSourceFunction.java`、`DirectoryFileSourceFunction.java` 等），属 main→test 降级而非能力丢失；模块仍在 `nop-stream/pom.xml:29`，`fraud-s2-file*.stream.xml` 资源与 docs 引用的测试锚点（`TestConfValidatePreSubmitE2E`、`TestS2FileAggregationE2E` 等）均存在。
3. **`copyForSubtask`→`forSubtaskIndex`/`forTaskLocation` 改名彻底**：`grep` 全 nop-stream main 源码零 `copyForSubtask` 残留；接口 `SubtaskShardedSourceFunction`/`TwoPhaseCommitSinkFunction` 与 core 调用方（`StreamJobBuilder`、`OperatorProvider`、`OperatorChain`、operators）同步更新；kafka/jdbc/debezium 三个连接器实现 + 测试（`TestKafkaSourceFunctionSharding` 等 diff 有配套更新）一致。
4. **Kafka `truncateForDrain` 不再 `running=true`（修复正确）**：run 循环（`KafkaSourceFunction.java:312-337`）以 `while(running)` 驱动、`drainRequested` 在循环内独立触发收尾，drain 无需重置 running；原写法会把已 cancel 的源复活，现注释明确 running 归 run()/cancel() 所有。语义正确。
5. **Kafka offsets 并发面**：`restoredOffsets` 改 `ConcurrentSkipListMap`（run 线程写 / checkpoint 线程遍历），`snapshotState` 先读 volatile 到局部变量再遍历，`Collections.emptyNavigableMap()` 不可变兜底；null-check-then-assign 仅 run 单线程执行，无丢并发写风险。
6. **`readPositiveOrZero` INT 化**：`StreamConnectorConfig.getInt`（`StreamConnectorConfig.java:122`）存在；负数仍 typed 拒绝（`ERR_STREAM_INVALID_ARG`），空缺省回 0，语义不变，解析错误前移到声明面。
7. **2PC saveState fenced-epoch fence（kafka AR-8b / jdbc WI6）**：基类 `TwoPhaseCommitSinkFunction.isFencedEpoch`（:57）与 `super.saveState`（:187，空 pendingCommits 快照 + monitor 保护）存在；kafka:350 / jdbc:797 的 `isFencedEpoch→super.saveState` 早退与 Jdbc/File 家族对齐，防止 stale barrier 把 post-restore 缓冲写进 `pendingCommits[staleEpoch]`。逻辑正确。
8. **Kafka checkConnection probe 隔离（修复正确）**：probe producer 改用专用 `transactionalId + "-probe"`；复用 sink 自身 id 的 `initTransactions()` 会 fence 活跃 producer，修复消除了该自 fence 隐患；`buildProducerProps(id)` 的 transactional.id 覆写守卫同步参数化，行为保持。
9. **Debezium/JDBC/batch patch**：均为 javadoc 文案与错误消息去内部编号化（去 "CRA 8.43 R4-03 W-xx"、"R6 CON-02"、"C8-001" 等内部审计编号），无逻辑变化；错误消息仍为英文、typed StreamException，合规。
10. **硬性约定**：无 `_` 前缀生成文件被触及；无 `@Inject private`/Spring 专有注解；无裸 `RuntimeException` 新增；`UserHistoryEnricher` 实现 `PerSubtaskFactory.forSubtask`（接口存在于 `nop-stream-core/.../PerSubtaskFactory.java:41`），keyed-state 不跨 subtask 共享的 WI5 契约成立。
11. **公共 API 兼容性**：`copyForSubtask` 是 nop-stream 平台内接口方法（非 `io.nop.api.core`），全部实现与调用方同区间同步改名，仓内无第三方实现面残留；属受控的内部 API 演进。

## 统计
- Blocker: 0, Major: 0, Minor: 2, Nit: 2
