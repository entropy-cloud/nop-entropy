# Observability Defaults（Micrometer Prometheus v1 / OTel）

> Status: active

本 doc 记录平台在 JDK25 + Spring Boot 4.1 + Quarkus 4.0.Beta1 基线（roadmap ★ 里程碑）上**有意识采纳**的可观测默认，以及"不回钉"政策。任何改动这些默认的提议都必须先修订本 doc。

## Micrometer Prometheus：v1 registry（已就位）

平台全部 Prometheus 暴露面都在 Micrometer **v1**（`io.micrometer.prometheusmetrics`，基于 Prometheus client 1.x）上，版本由 BOM 管理（实测 1.17.1）：

| 暴露面 | 模块 | 说明 |
|---|---|---|
| `/q/metrics` | `nop-quarkus/nop-quarkus-web-starter` | `quarkus-micrometer-registry-prometheus`（无版本，Q4 BOM 管理） |
| ops server scrape | `nop-stream/nop-stream-runtime`（`StreamOpsHttpServer`） | 直接 import `io.micrometer.prometheusmetrics.PrometheusMeterRegistry`；wire 名规范（`.`→`_`、counter `_total`、TextFormat 0.0.4/OpenMetrics 协商）见 `03-modules/nop-stream.md` |
| `/actuator/prometheus` | `nop-demo/nop-spring-simple-demo` | `micrometer-registry-prometheus`（无版本，SB4 BOM 管理）+ `spring-boot-starter-actuator` |

- 平台库 `nop-kernel/nop-commons` 也声明 micrometer-registry-prometheus + micrometer-core（BOM 管理 v1），`GlobalMeterRegistry` 静态默认 SimpleMeterRegistry；Quarkus 集成路径（`nop-quarkus-core-starter` 的 `QuarkusIntegration`）在启动时注入容器 MeterRegistry——含 prometheus 扩展的应用运行期即为 Prometheus-backed（`GlobalMeterRegistry` 自身无 scrape 端点）。
- 旧 simpleclient 线（`micrometer-registry-prometheus-simpleclient` / `io.micrometer.prometheus.<legacy>` 包）**全仓零引用**——不得重新引入。
- 指标命名规则与 stream 面实测 wire 名见 `03-modules/nop-stream.md`。

## OpenTelemetry：Q4 默认 + 不回钉政策

- **平台适配层**：`nop-observability` 消费 OpenTelemetry API/SDK 并提供 `OtelTraceFacade`；`nop-api-core` 仍只依赖门面接口和 no-op 实现，无适配层时零 OTel 依赖。`nop-quarkus-core-starter` 的 `quarkus-opentelemetry` 是可选依赖；引入并启用扩展时门面复用容器的全局 OTel，不自建第二套 trace 后端。
- **自建 SDK 默认**：无宿主全局 OTel 时，适配层自建 SDK；采样 `nop.trace.sampler` 默认 `parentbased_always_on`（可设 `parentbased_traceidratio` 与 `nop.trace.sampler.arg`），OTLP 导出默认关闭（`nop.trace.otlp.enabled=false`）；显式启用时默认 endpoint 为 `http://localhost:4317`，可用 `nop.trace.otlp.endpoint` / `nop.trace.otlp.export-timeout` 覆盖。默认日志模板与 SQL/GraphQL 结构化日志关联 `traceId`/`spanId`/`requestId`。
- **Quarkus 运行时接入政策**：按 Q4 决策，接入 `quarkus-opentelemetry` 的部署采用 OTLP `http/protobuf` / port **4318** 与 **10%** trace sampling 作为目标默认，不得为“还原旧行为”配置回 grpc/4317 或关闭采样。若环境确需覆盖 endpoint，只允许覆盖 `quarkus.otel.exporter.otlp.*` 的 endpoint 值本身，协议与端口默认不动；这些 `quarkus.otel.*` 默认不适用于上面的 Nop 自建 SDK。

## ORM/DAO 观测现状与缺口

- **指标**：`IOrmMetrics`（`nop.orm.sessions.*` / `nop.orm.entities.*`）、`IDaoMetrics`（连接/查询/更新/批处理）、`ITransactionMetrics`（事务 open/success/failure）、`GlobalStatManager` 的 `JdbcSqlStat`（JVM 级 per-SQL 统计：耗时/并发/直方图/行数）。
- **日志**：SQL logger `io.nop.dao.sql`（`nop.jdbc.run:usedTime=...`）。
- **其他统计面（各自 owner，不并入 ORM 指标）**：`IWithStats<T>`（`nop-commons` 通用 stats 接口）、`CacheStats`、`ThreadPoolStats`、`PoolStats`、`TaskQueueStats`（`nop-core`）、task-flow 的 `resetGlobalStats`（限流器/信号量统计重置，`nop-task`）。
- **缺口（未实现、无默认）**：N+1 检测、慢查询捕获（`JdbcSqlStat.lastSlowParameters` 无生产 setter）、SQL 审计；trace 采集由 `nop-observability` 门面提供，不是统计缺口。
- **补全约束**：不得新建第二套统计——优先扩展 `GlobalStatManager` / `IOrmMetrics` / `IDaoMetrics`，并复用 `GlobalMeterRegistry`；新增 Quarkus OTel 接入仍遵守上文运行时政策（http/protobuf 4318、10% sampling）。

## 变更纪律

1. 改动本 doc 记录的任何默认 = 改变运行时行为，须走 roadmap/plan 流程并在本 doc 留痕。
2. 新增暴露面（新 starter/模块引 metrics）时更新上表。
