# nop-stream

Nop 平台的流处理引擎，定位为**声明式图模型驱动的可分布式执行引擎**。

核心模型是 StreamModel（可序列化的算子图及其组件注册表），可由 XDSL 声明式定义、Java DataStream API 编程构造、或 Delta 定制合成。三种入口最终生成同一套 canonical StreamModel，经统一的执行管线（StreamGraph → JobGraph → PartitionedPlan → DeploymentPlan）编译执行。

> 本 README 是**派生视图**：子模块清单与职责以 `docs-for-ai/01-repo-map/module-groups.md`「流处理引擎」行为准；已实现能力与运维契约以 `docs-for-ai/03-modules/nop-stream.md`（owner doc）为准；能力边界与限制（如 CEP×RocksDB 组合当前不可用）以 owner doc「能力边界与限制」节为准。

**入口类**：`JobCoordinatorMain` / `TaskManagerMain` 位于 `nop-stream-runtime` main sources（`io.nop.stream.runtime.launch` 包），发布 runtime jar 直接包含。classpath 装配推荐用启动脚本 `nop-stream/nop-stream-runtime/src/main/scripts/nop-stream-cluster.sh`（`coordinator|taskmanager|classpath` 子命令）。运维细节见 owner doc「运维手册」节。

## 模块

13 个子模块，与 `nop-stream/pom.xml` 的 `<modules>` 一一对应（core / runtime / cep / flow / sql / rocksdb / format-avro / connector 及 connector-batch/jdbc/debezium/kafka / fraud-example）。逐连接器能力矩阵见 `docs-for-ai/03-modules/nop-stream-connectors.md`。

## 设计文档

- `ai-dev/design/nop-stream/` — 完整设计文档目录（架构、核心子系统、关键设计决策）

## 快速开始（Java DataStream API 方式）

```java
StreamExecutionEnvironment env = StreamExecutionEnvironment.getExecutionEnvironment();
// 语义组合规则：默认 processingGuarantee 为 STRICT_EXACTLY_ONCE（要求 REPLAYABLE source + 2PC sink）。
// fromElements/print 只满足 at-least-once，违配会在 build 期 fail-fast（nop.err.stream.invalid-state），
// 故入门示例显式声明降档（与 quickstart Topology1 的教学口径一致）。
env.getCheckpointConfig().setProcessingGuarantee(io.nop.stream.core.checkpoint.ProcessingGuarantee.AT_LEAST_ONCE);
env.fromElements(1, 2, 3, 4, 5)
   .map(x -> x * 2)
   .filter(x -> x > 4)
   .print();
env.execute("simple-pipeline");  // 统一走图模型路径：StreamGraph → JobGraph → TaskExecutor
```

> DataStream API 是 StreamModel 的编程构造器，不是最终用户的主入口。主入口是 XDSL 声明式图模型定义（见 `nop-stream-flow` 模块与 `nop-stream/quickstart/` 脚手架）。

## 构建

```bash
./mvnw clean install -pl nop-stream -am -DskipTests -T 1C
```
