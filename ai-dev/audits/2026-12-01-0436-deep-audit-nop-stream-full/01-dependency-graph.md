# 维度 01+02：依赖图与模块边界 / 模块职责与文件边界

- 审计日期: 2026-12-01（盲审，仅 live code + pom）
- 审计方式: 独立子代理初审 1 轮；复核状态见 summary.md
- 基线: 13 个子模块，1942 java 文件 / ~35.6 万行；15 个 POM 全量读取

## 一、完整模块依赖图

```text
Reactor: nop-stream/pom.xml
  modules (13): core, cep, connector, connector-batch, connector-jdbc,
                connector-debezium, connector-kafka, format-avro,
                runtime, rocksdb, sql, flow, fraud-example
  (quickstart/template/pom.xml 不在 reactor 中，为占位符模板)

[Platform Base]
  nop-api-core, nop-commons, nop-core, nop-credential-api
        ^
  nop-stream-core
   ^  ^  ^  ^  ^  ^  ^  ^
   |  |  |  |  |  |  |  +---> format-avro (+ avro)
   |  |  |  |  |  |  +------> rocksdb (+ rocksdbjni)
   |  |  |  |  |  +---------> connector (无额外 compile 依赖)
   |  |  |  |  +------------> connector-batch (+ nop-batch-core)
   |  |  |  +---------------> connector-kafka (+ kafka-clients)
   |  |  +------------------> connector-jdbc (+ nop-dao; provided+optional: nop-message-debezium)
   |  +---------------------> connector-debezium (+ nop-message-debezium)
   |                              ^
   +------------------------> cep (+ guava)  <--- fraud-example (main: cep + connector-debezium)
   +------------------------> flow (+ nop-xdefs, nop-xlang)  <--- sql (+ nop-orm-eql)
  runtime --> core, flow(见 01-01), nop-cluster-core, nop-rpc-core, nop-message-core,
              nop-dao, HikariCP, awssdk:s3(+apache-client runtime)
```

测试期关键边: runtime(test)->core:test-jar + 全部 connector + rocksdb + h2/testcontainers；sql(test)->runtime；fraud-example(test)->flow+runtime+rocksdb+connector-jdbc 等。

## 第 1 轮（初审）

### [维度01-01] `nop-stream-runtime` 编译期反向依赖 `nop-stream-flow`，导致执行引擎层强绑定 XDSL 与 CEP

- **文件**: `nop-stream/nop-stream-runtime/pom.xml:53-57`（及 `nop-stream-runtime/src/main/java/io/nop/stream/runtime/maintain/StreamConfValidateCommand.java:22-24`）
- **证据片段**:
  ```xml
  <dependency>
      <groupId>io.github.entropy-cloud</groupId>
      <artifactId>nop-stream-flow</artifactId>
      <version>${project.version}</version>
  </dependency>
  ```
  ```java
  import io.nop.stream.flow.builder.BeanFunctionResolver;
  import io.nop.stream.flow.validate.StreamConfValidationReport;
  import io.nop.stream.flow.validate.StreamConfValidator;
  ```
- **严重程度**: P1
- **现状**: `nop-stream-runtime/src/main/java` 中仅 `maintain/` 下 3 个维护 CLI 类（`StreamConfValidateCommand`、`StreamLintCommand`、`StreamSampleCommand`）引用 `io.nop.stream.flow.*`，但因此给 runtime 加上了对 flow 的 compile 依赖；由于 flow 依赖 cep/nop-xdefs/nop-xlang/guava，所有纯编程式使用 runtime 的部署都无条件传递引入这些依赖。
- **风险**: 破坏"底层执行引擎（core/runtime）不依赖高层声明式 DSL（flow/sql/cep）"分层边界；flow 若未来引用 runtime 执行期类型将立即形成循环依赖（sql 已在 test scope 依赖 runtime）。
- **建议**: 将 3 个维护 CLI 类拆到独立 `nop-stream-cli`（或迁回 flow），恢复 runtime compile 依赖仅 core。
- **信心水平**: 确定
- **误报排除**: 全局 grep 确认 runtime main 下除 maintain/ 3 类外无任何 flow 引用。
- **复核状态**: 未复核

### [维度01-02] `nop-stream-runtime` 将 AWS S3 SDK v2 与 JDBC/HikariCP 硬编码为 compile 依赖

- **文件**: `nop-stream/nop-stream-runtime/pom.xml:29-37, 154-165`
- **证据片段**:
  ```xml
  <artifactId>s3</artifactId>            <!-- compile -->
  <artifactId>apache-client</artifactId> <!-- runtime -->
  <artifactId>HikariCP</artifactId>      <!-- compile -->
  ```
- **严重程度**: P2
- **现状**: runtime 直接 compile 依赖 awssdk:s3、apache-client、nop-dao、HikariCP；而同类可选后端 RocksDB 被良好隔离在独立模块 nop-stream-rocksdb。
- **风险**: 仅本地文件 checkpoint / 嵌入式单机的消费方被迫携带 AWS SDK + JDBC 栈；依赖冲突面、镜像体积、漏洞扫描面扩大。
- **建议**: 参照 rocksdb SPI 模式拆 `nop-stream-storage-s3`；JDBC 集群注册拆 `nop-stream-runtime-jdbc` 或标记 optional + 启动器装配。
- **信心水平**: 确定
- **误报排除**: 已核对上述依赖均无 optional/test scope，会向下游传递。
- **复核状态**: 未复核

### [维度02-01] `JobCoordinator`（3168 行 / 83 方法）聚合至少 6 项正交职责，God Class

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/coordinator/JobCoordinator.java:99-3168`
- **证据片段**:
  ```java
  public class JobCoordinator implements IStreamCoordinatorRpcService {
      private final DeploymentPlan deploymentPlan;
      private final ClusterRegistry clusterRegistry;
      private final CheckpointCoordinator checkpointCoordinator;
      private final AtomicLong fencingEpoch;
      private final ConcurrentHashMap<String, ExecutorService> barrierFanoutExecutors = ...;
      private ILeaderElector leaderElector;
  ```
- **严重程度**: P2
- **现状**: 同类承担 HA 选主/fencing epoch 旋转、任务分配与部署 RPC、周期 checkpoint 触发与 barrier fan-out 队列、分布式 2PC 提交/中止转发、心跳/故障检测/全局恢复状态机、多种终止模式与 terminal savepoint 编排共 6 项正交职责。
- **风险**: 锁边界与生命周期钩子高度交织，任一子功能改动都可能影响 HA 切换/故障恢复并发不变量；评审与测试成本高。
- **建议**: 拆出 `BarrierFanoutDispatcher`、`JobFailureRecoveryManager`、`JobTerminationOrchestrator`。
- **信心水平**: 确定
- **误报排除**: 已通读 83 个方法清单，非 DTO/模板代码，是多个独立状态机与线程池管理逻辑堆积。
- **复核状态**: 未复核

### [维度02-02] `StreamModelDslBuilder`（2917 行 / 55 方法）混杂深拷贝、SQL 展开、静态校验、算子构建四层职责

- **文件**: `nop-stream/nop-stream-flow/src/main/java/io/nop/stream/flow/builder/StreamModelDslBuilder.java:151-2917`
- **证据片段**:
  ```java
  // L301 defensiveCopy / deepCopyComponent
  // L658-1055 expandSqlModel / stripAndRenameFragment / renameIds（~400 行 XML AST 操作）
  // L1222-2335 validateDag / validateSideOutputDeclarations / validateJoinDeclarations ...（~1100 行静态校验）
  // L2340-2760 buildTransform / buildSource / buildSink
  ```
- **严重程度**: P2
- **现状**: 4 个完整编译阶段内联单类，无内部类拆分。
- **风险**: DAG 校验器无法独立复用（linter/conf-validate 规则漂移），可读性差。
- **建议**: 拆 `StreamSqlModelExpander` / `StreamModelDagValidator` / `StreamModelCopier`。
- **信心水平**: 确定
- **误报排除**: 各阶段职责边界清晰、耦合低，具备直接拆分条件。
- **复核状态**: 未复核

### [维度02-03] `WindowOperator`（2806 行 / 108 方法）与 `CheckpointCoordinator`（2425 行 / 85 方法）内联过多快照模型与并发细节

- **文件**: `nop-stream-core/.../operators/windowing/WindowOperator.java:131-2806`；`nop-stream-runtime/.../checkpoint/CheckpointCoordinator.java:62-2425`
- **证据片段**:
  ```java
  // WindowOperator:
  L1518 PaneTrackingInfo; L1531 PaneTrackingSnapshot; L1630 ActiveWindow; L1673 ActiveWindowSnapshot
  // CheckpointCoordinator:
  L996 buildAndMaterializeSegments; L1452 OverflowDrainingExecutorService extends AbstractExecutorService
  ```
- **严重程度**: P2
- **现状**: WindowOperator 内联 9 个内部类型（pane/active-window 快照模型）；CheckpointCoordinator 同时含触发/ACK 汇总、增量 SST segment 物化与引用计数回收、自定义 commit fan-out 线程池实现。
- **风险**: 增量 segment 管理与自定义线程池混在同步锁域，易引入死锁或清理遗漏。
- **建议**: 抽 `IncrementalCheckpointSegmentManager`、独立并发工具类、窗口快照模型独立类。
- **信心水平**: 确定
- **误报排除**: 内部类型均有独立状态边界。
- **复核状态**: 未复核

### [维度02-04] 维护命令 `StreamConfValidateCommand` / `StreamLintCommand` / `StreamSampleCommand` 归属层错位

- **文件**: `nop-stream/nop-stream-runtime/src/main/java/io/nop/stream/runtime/maintain/StreamConfValidateCommand.java:8-24`（及同目录另两个）
- **证据片段**:
  ```java
  package io.nop.stream.runtime.maintain;
  import io.nop.stream.flow.validate.StreamConfValidator;
  ```
- **严重程度**: P2
- **现状**: 校验对象完全属于 flow，却放在 runtime 的 maintain 包下；是 01-01 反向依赖的直接诱因。
- **风险**: runtime 承担不属于执行引擎的 DSL 静态分析职责。
- **建议**: 迁至 flow 或新建 nop-stream-cli。
- **信心水平**: 确定
- **误报排除**: 已核对其逻辑不依赖运行时协调状态。
- **复核状态**: 未复核

## 已检查且无异常的区域（零发现验证）

1. 无循环依赖、core->runtime 无违规；core 仅依赖平台基座。依赖图为严格 DAG。
2. runtime 对 connector*/rocksdb/pulsar/kafka 的依赖全部 test scope，未泄漏 main。
3. 测试夹具（junit/mockito/testcontainers/h2/test-jar）全部 test scope，src/main 无引用。
4. 无生产模块依赖 fraud-example；quickstart template 不在 reactor。
5. core 中 JobCoordinator/CheckpointCoordinator/TaskManager 命中仅为 Javadoc。
6. cep/flow 下 40 个 `_*.java` 均有标准生成头，无手改污染。

## 最终保留项

| 编号 | 严重程度 | 文件 | 摘要 |
|---|---|---|---|
| 维度01-01 | P1 | nop-stream-runtime/pom.xml:53 | runtime compile 反向依赖 flow（仅 3 个维护 CLI 类诱发） |
| 维度01-02 | P2 | nop-stream-runtime/pom.xml:29-37 | AWS S3 SDK/HikariCP/nop-dao 硬编码 compile 依赖 |
| 维度02-01 | P2 | JobCoordinator.java | 3168 行 God Class，6 项正交职责 |
| 维度02-02 | P2 | StreamModelDslBuilder.java | 2917 行四层编译阶段内联 |
| 维度02-03 | P2 | WindowOperator.java / CheckpointCoordinator.java | 快照模型与并发细节内联 |
| 维度02-04 | P2 | runtime/maintain/* 3 类 | 维护 CLI 归属层错位（与 01-01 同根因） |
