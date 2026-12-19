# 2625 WI7 默认日志模板（logback/log4j2 含 traceId/spanId MDC 键）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI7（M3）；`ai-dev/design/nop-api-core/trace-observability-design.md` §6
> Related: Plan 2621（MDC 标准键 traceId/spanId 已落地）

## Purpose

`nop-log-logback` / `nop-log-log4j2` 各提供一份默认日志配置模板：pattern 显式含 `%X{traceId}`/`%X{spanId}`（micrometer-tracing 标准 MDC 键）及 `%X{nop-tenant}`/`%X{nop-user}`；应用未自定义时自动生效（经日志框架原生 classpath 探测约定），应用自带配置时不覆盖。

## Current Baseline（实证 2026-12-19）

- 两个绑定模块（`nop-log-logback`、`nop-log-log4j2`）均只有 `ILoggerConfigurator`（日志级别调整）实现，**无任何默认配置模板**（main resources 仅 META-INF services）。平台内 `logback.xml` 均由应用/demo/benchmark 自带（nop-demo/nop-benchmark/nop-code-cli/nop-find-cli 各自有）。
- 日志框架原生探测约定：logback 自动加载 classpath 根的 `logback-test.xml`（测试类路径优先）→ `logback.xml`；log4j2 自动加载 `log4j2.xml`。**测试类路径文件遮蔽主模板**——单测 JVM 内主模板不可直接生效（验证面见 Goals）。
- MDC 标准键已落地（Plan 2621）：`ApiConstants.MDC_TRACE_ID="traceId"`、`MDC_SPAN_ID="spanId"`；业务键 `nop-tenant`/`nop-user`（AuthMDCHelper 写入）。
- 设计 §6 所述 log4j2 绑定模块存在（`nop-log-log4j2`），非新模块。

## Goals

- `nop-log-logback/src/main/resources/logback.xml`：console appender + root INFO；pattern 含 `%X{traceId}`、`%X{spanId}`、`%X{nop-tenant}`、`%X{nop-user}`；模板注释说明「应用自带 logback.xml 时本文件不生效」。
- `nop-log-log4j2/src/main/resources/log4j2.xml`：等价模板（log4j2 XML 语法，pattern 含同四 MDC 键）。
- 静态验证测试：模板资源存在、XML 可解析、含四个 MDC 键、root/appender 结构完整（logback 用 logback 解析器解析；log4j2 用 `XmlConfiguration` 构造校验）。

## Non-Goals

- 不改 `ILoggerConfigurator` 行为；不为 jul（`nop-log-java`）提供模板（jul 无等价 classpath 自动装载约定）。
- 不做滚动文件 appender / 复杂策略（首版 console 即可，应用按需覆盖）。
- 不改既有应用自带日志配置。

## Scope

### In Scope

- 两个模板资源 + 两个模块的静态验证测试 + `CHANGELOG.md` 行为变更条目（无自带配置的应用默认日志格式变化）。

### Out Of Scope

- WI8（`nop.jdbc.run` 等结构化日志字段）；WI9（moduleId 入 MDC）。

## Execution Plan

### Phase 1 - 模板与静态验证

Status: completed
Targets: `nop-core-framework/nop-log/nop-log-logback/`、`nop-core-framework/nop-log/nop-log-log4j2/`

- Item Types: `Feature`

- [x] logback 模板资源（含四 MDC 键 + 注释）+ `TestDefaultLogbackTemplate`：**主模板经模块文件系统路径加载**（`src/main/resources/logback.xml`，因 test resources 的 logback.xml 在类路径上会遮蔽主模板——classpath lookup 不可用）→ 文件读入后以 `XmlConfigurator`/logback 解析器解析 + 四键断言
- [x] log4j2 模板资源 + `TestDefaultLog4j2Template`：同上——经模块文件系统路径加载（同遮蔽规避）→ `XmlConfiguration` 构造成功 + 四键断言
- [x] `CHANGELOG.md` 行为变更条目

Exit Criteria:

- [x] 两个静态验证测试全绿（XML 可解析 + 四 MDC 键 + root/appender 结构）
- [x] **Quarkus 类路径非污染检查**（closure gate 同步）：nop-quarkus-*-starter 依赖树不含 nop-log-logback/nop-log-log4j2（既有 exclusions 断言进 Closure evidence；依赖变更时须重估）
- [x] **共享测试 harness 日志格式影响声明**：仅 console 输出格式变化（root INFO 不变），无行为语义变化；nop-graphql 等依赖两绑定 jar 的模块测试输出格式变化属可接受（CHANGELOG 已声明）
- [x] 模块既有测试零回归（logback 模块测试经 test resources 遮蔽不受影响）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 模板语义落地（四 MDC 键 + 可解析结构有测试证明；自动生效机制经原生探测约定与 CHANGELOG 声明）
- [x] focused verification 已完成（静态验证测试 + 既有测试零回归）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] owner docs 已同步（设计 §6 + CHANGELOG）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认模板资源在两模块 main resources 实际存在且解析断言真实执行（经文件系统路径，非被遮蔽的 classpath）
- [x] nop-ib test（两模块）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### log4j2 模板的运行时自动生效验证

- Classification: `watch-only residual`
- Why Not Blocking Closure: log4j2 与 logback 同样经框架原生 classpath 根探测（`log4j2.xml`），机制一致；运行时端到端验证需要无自带配置的 log4j2 应用测试台（仓内测试应用均为 logback 面）。XML 构造校验已证模板可被 log4j2 接受。
- Successor Required: `no`
- Successor Path: 部署面验收（外部 APM/日志采集接入时随验）

## Non-Blocking Follow-ups

- WI8（结构化日志字段补 traceId/spanId）、WI9（moduleId 入 MDC）。

## Closure

Status Note: WI7 交付完成：两默认模板（四 MDC 键）+ 跨版本安全的静态验证测试（文件系统路径加载主模板规避 test-resources 遮蔽；独立 LoggerContext Joran 解析零 ERROR；log4j2 XmlConfiguration start 后 CONSOLE appender + root INFO 断言）+ CHANGELOG 行为变更条目 + Quarkus 类路径非污染声明。log4j2 运行时端到端按裁定 watch-only。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2625-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2625-closure-auditor（首轮：G2 编译失败 must-fix；二轮复验 CLOSURE APPROVED）
- Evidence:
  - 审计者复跑 `ib-run test`（job-mxu3f2sd-46 exit 0，ok:true failed=0 errors=0；surefire 实证 TestDefaultLogbackTemplate 2/2、TestDefaultLog4j2Template 1/1）
  - Anti-Hollow：测试经模块文件系统路径加载主模板（遮蔽规避）；Joran 解析入独立 LoggerContext 断言零 ERROR 状态；结构断言跨版本安全（root via getLogger(ROOT_LOGGER_NAME)、appender 存在性——不声称 instanceof，与代码一致）
  - Quarkus 非污染：core-starter pom 中 nop-log-logback 仅为 nop-codegen 的 exclusion（L81-87）、log4j2 无引用、web-starter 零 nop-log 引用
  - 模板文本四 MDC 键 + 遮蔽语义声明断言（前缀形式匹配 `:-` 缺省后缀）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0

Follow-up:

- <<
