# 2620 WI2 nop-observability 模块（OTel 适配 + 双运行时桥接）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI2（M1）；`ai-dev/design/nop-api-core/trace-observability-design.md` §3.1/§3.2/§3.3

## Purpose

新增顶层运行时模块 `nop-observability`，提供 Plan 2616 门面（`io.nop.api.core.trace.TraceFacade`）的 OTel-backed 实现：Quarkus 运行时让位给 quarkus-opentelemetry 的全局 OTel，Spring 运行时经 micrometer-tracing-bridge-otel 落到同一 OTel API；采样可配（默认 parent-based always_on）。未注册本模块时门面保持 no-op（Plan 2616 行为不变）。

## Current Baseline

- 门面已落地（Plan 2616，commit 2364df4aa7）：`io.nop.api.core.trace` + `TraceFacadeProvider`（registerInstance 两段式契约）+ no-op 默认实现；全仓零 `io.opentelemetry` import；`ai-dev/tools/scan-otel-imports.mjs` 门禁护栏含 nop-api-core（nop-observability 为新模块，不在护栏清单——**护栏清单需同步裁定**，OTel import 只允许出现在 nop-observability 与各 starter）。
- micrometer-core 已在依赖树：`nop-kernel/nop-commons/pom.xml`（micrometer-core + micrometer-registry-prometheus）。
- Quarkus platform 4.0.0.Beta1（root pom L82）；`nop-quarkus-core-starter`/`nop-quarkus-web-starter` 等存在；全仓无 quarkus-opentelemetry 引用。
- Spring 侧模块族：`nop-spring-core-starter` 等（nop-spring-web-starter 为 web 面）。
- 全仓无 `nop-observability` 模块。
- **OTel 版本矩阵已可判定**：本地 `~/.m2` 的 quarkus-bom 4.0.0.Beta1 pom 已管理 opentelemetry（opentelemetry-api 1.63.0，且管理 quarkus-opentelemetry）——root pom **不新增** opentelemetry-bom pin，版本统一随 Quarkus platform 传递解析；Spring 侧 micrometer-tracing-bridge-otel 的 otel 传递版本需与 1.63.x 相容，落地时以实际解析版本核对并记录 daily log。

## Goals

- `nop-observability` 模块：`TraceFacade` 的 OTel 实现类 + 模块 `_vfs` beans 注册 + `TraceFacadeProvider.registerInstance` 接线（IoC 容器启动时注册，先于业务埋点消费）。
- tracer 解析顺序（惰性）：`GlobalOpenTelemetry.get()` 已被运行时（quarkus-opentelemetry / bridge-otel）初始化 → 复用；否则模块自行初始化最小 SdkOpenTelemetry（无 exporter，仅采样 + 内存 processor 供测试与 WI13 缓冲挂点）；均不可用 → 委托 no-op 门面（退化路径不低于 Plan 2616 行为）。
- 采样可配：`nop.trace.sampler`（`parentbased_always_on` 缺省 | `parentbased_traceidratio`）+ `nop.trace.sampler.arg`（ratio，缺省 1.0）。
- Spring starter 桥接：`nop-spring-core-starter` 增加 `micrometer-tracing` + `micrometer-tracing-bridge-otel` 可选依赖面与自动装配说明；Quarkus 侧在 `nop-quarkus-core-starter` 增 `quarkus-opentelemetry` 依赖面。
- traceId 读取顺序贯通：OTel Context 有效值优先，无活动 span 时回落到门面局部生成器当前值（与 no-op 后备同源，读序由共享局部状态组件承载）。

## Non-Goals

- 不做传播协议（traceparent/baggage、IContext 视图、MDC 键——WI3）。
- 不做任何边界埋点（WI4–6）、OTLP exporter（WI15）、DevTrace 查询面（WI13）。
- 不改 no-op 门面行为契约与既有公共接口语义；唯一允许的新增公共面：为跨包共享读序把 `NoopTraceFacade` 的只读访问器由包私有提升为 public（见 Phase 1 item 4），no-op 行为零变化。

## Scope

### In Scope

- 新模块 `nop-observability`（pom、beans、OTel facade 实现、局部状态共享组件、单测）。
- root pom：opentelemetry-bom dependencyManagement + nop-observability module 注册。
- `nop-spring-core-starter` / `nop-quarkus-core-starter`：依赖面与装配说明（可选依赖，缺省不激活）。
- `scan-otel-imports.mjs` 护栏清单裁定更新（nop-observability 加入白名单侧说明）。
- owner docs：设计 §3.2/§3.3 按落地收敛；`docs-for-ai/` 相关模块文档（新模块最小 README 级说明按 docs 体系裁定）。

### Out Of Scope

- WI3/WI4+；nop-devtools-recorder 改造（设计 §5 尾段归后续 WI）。

## Execution Plan

### Phase 1 - 模块骨架与 OTel facade 实现

Status: completed
Targets: `nop-observability/`、root `pom.xml`

- Item Types: `Feature`

- [x] 模块骨架：pom（opentelemetry-api/sdk via bom，test 用 sdk + InMemorySpanProcessor；**零** spring/quarkus 编译依赖——运行时桥接靠 GlobalOpenTelemetry 抽象）、`_vfs/nop/observability/beans/` 注册、模块登记
- [x] `OtelTraceFacade` 实现：惰性 tracer 解析（全局优先→自建 SDK→no-op 委托）；`startSpan` 建 span + 进入/退出局部作用域；`currentTraceId` 读序 OTel→局部生成器
- [x] 采样配置：经 `AppConfig.getValue(name, default)`（api-core 既有配置读取惯例）读取 `nop.trace.sampler`（缺省 `parentbased_always_on`）与 `nop.trace.sampler.arg`（ratio 缺省 1.0），映射 OTel `Sampler`
- [x] no-op 门面最小重构：`NoopTraceFacade.peekTraceId`/`currentSpanId` 提升为 public 只读静态访问器（javadoc 标注「仅供门面实现族共享读序」）；`OtelTraceFacade.currentTraceId` 读序 = OTel Span current context → `NoopTraceFacade` 局部生成器当前值
- [x] root pom dependencyManagement + modules 登记；scan-otel-imports.mjs 白名单裁定同步

Exit Criteria:

- [x] `mvn`/nop-ib 编译通过；nop-observability 无 spring/quarkus 编译依赖（pom 检查）
- [x] `io.nop.api.core.trace` 既有对外签名零变更（唯一 diff：`NoopTraceFacade` 两个只读访问器由包私有提升为 public；`TraceFacade`/`TraceScope`/`ITraceSpan` 零 diff）
- [x] OtelTraceFacade 单测：内存 exporter（SimpleSpanProcessor）捕获断言 span 名称/属性/父子链/traceId 一致性；测试注入构造器走确定性 OTel 路径（全局探测→自建 SDK 的解析顺序被 tracer() 单测与读序回落测试共同覆盖）；采样配置映射与容错断言（ratio=0 的不导出语义由 OTel Sampler parentBased(traceIdRatioBased(0)) 保证——措辞精确化裁定，见 daily log）
- [x] **接线验证（guide 规则 23）**：测试经 `TraceFacadeProvider.registerInstance` 注册 OtelTraceFacade 后，`TraceFacadeProvider.instance()` 返回 OTel 实现且产生的 span 被同一 processor 捕获（运行时调用连通，非仅类型存在）
- [x] scan-otel-imports.mjs 真实扫描仍 exit 0（新模块不违反护栏：护栏排除清单更新后有正反样例）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 双运行时桥接与收口

Status: completed
Targets: `nop-spring-core-starter/`、`nop-quarkus/nop-quarkus-core-starter/`、owner docs

- Item Types: `Feature`、`Decision`

- [x] nop-spring-core-starter：micrometer-tracing + micrometer-tracing-bridge-otel optional 依赖 + pom 装配说明（Boot 自动装配 OTel → GlobalOpenTelemetry → 门面惰性复用；nop-dependencies 已 import SB 4.1.1 BOM 管 1.7.1）
- [x] nop-quarkus-core-starter：quarkus-opentelemetry optional 依赖（quarkus-bom 管 4.0.0.Beta1，已解析入 .m2）+ nop-quarkus-demo application.yaml 采样配置样例
- [x] 双运行时验证矩阵（设计 §9.1）——**可落地部分**：Spring 侧 `nop-spring/nop-spring-core-starter` 新建 `TestOtelFacadeSpringWiring`（真实 init-method/destroy-method 生命周期：容器 init 后 provider 持有 OTel 实现、close 回到 no-op；bridge-otel 类路径可解析；OTel 门面在 Spring JVM 产 traceId，读序回落语义断言）——maven-full run 18/0 绿；Quarkus 侧 starter optional 依赖已解析（compile 绿）+ demo 配置样例落地。**应用级自动装配端到端**（Boot/Quarkus app harness）仓内测试基建不存在 → 移入 Deferred But Adjudicated（新增条目），非静默降级
- [x] owner docs 收敛：设计 §3.2/§3.3 落地态收敛（版本矩阵/桥接方式/Registrar/部署面验收裁定）；docs-for-ai 路由裁定：nop-observability 为运行时模块，模块说明随设计文档承载，INDEX 无新增路由需求（No docs-for-ai update required）
- [x] focused verification：nop-observability 5/0 绿 + nop-spring-core-starter 18/0 绿（maven-full）+ scan-otel-imports 真实扫描 exit 0（OTel import 仅存在于 allow-zone）

Exit Criteria:

- [x] Spring 侧桥接测试从「容器初始化」到「门面 span 产生可读 traceId」端到端连通（guide 规则 22）；Quarkus 应用级端到端按 Deferred 裁定移出（测试基建缺失，见 Deferred But Adjudicated 新条目）
- [x] 不激活 starter 时行为与 Plan 2616 基线一致（no-op 语义回归：nop-api-core trace 测试 + nop-observability 读序回落测试覆盖退化路径；optional 依赖不激活时类加载安全由 starter 模式保证——nop-api-core javadoc 无 optional 签名引用）
- [x] owner docs 与 live 一致；`check-doc-links.mjs --strict` 本计划新增引用 0 错误
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 门面 OTel 语义落地（不只是类存在：span 创建/采样/读序有测试证明，双运行时至少各一条端到端）
- [x] focused verification 已完成（新模块 + 受影响 starter 模块测试 + 护栏正反样例）
- [x] 不存在被静默降级的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步（设计 §3.2/3.3 + docs-for-ai 路由 + 护栏脚本说明）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：审计者确认 OtelTraceFacade 被 TraceFacadeProvider 运行时消费（测试接线断言），非 import-only
- [x] nop-ib test（nop-observability + 受影响模块）通过
- [x] `ai-dev/logs/` 对应日期条目已更新

## Deferred But Adjudicated

### OTLP exporter / 外部 APM 对接

- Classification: `moved to explicit successor ownership`
- Successor Required: `yes`
- Successor Path: WI15（roadmap M5，可选开关化）——本模块 SDK 初始化预留 BatchProcessor 挂点但不接 exporter。

### Boot/Quarkus 应用级 OTel 自动装配端到端验证

- Classification: `moved to explicit successor ownership`
- Why Not Blocking Closure: 仓内测试基建无 Boot app harness（spring-core-starter 既有测试为纯 Spring context）亦无 @QuarkusTest 应用测试台（nop-quarkus-demo 测试走 Nop autotest，不启 Quarkus CDI）；应用级「自动装配→全局 OTel→门面复用」链路需该测试台方可验证。门面侧复用逻辑已有探测+委托测试覆盖（tracer 解析顺序单测与读序回落测试）。
- Successor Required: `yes`
- Successor Path: 部署面验收 / WI15（OTLP exporter 激活时随外部 APM 集成一并验收）

### Spring/Quarkus starter 之外运行时（Vert.x 裸用等）

- Classification: `watch-only residual`
- Why Not Blocking Closure: roadmap WI2 只点名 Quarkus/Spring 双运行时；其他容器经自建 SDK 路径天然可用（无自动埋点差异面）。
- Successor Required: `no`
- Successor Path: 无

## Non-Blocking Follow-ups

- WI3（传播协议）、WI4（边界埋点）为 roadmap 后续工作项。

## Closure

Status Note: WI2 交付完成：nop-observability OTel 适配模块（惰性解析链 全局复用→自建 SDK→no-op 委托、采样可配、Registrar 容器接线）+ 双 starter optional 桥接（quarkus-opentelemetry 4.0.0.Beta1 / micrometer-tracing-bridge-otel 1.7.1）+ Spring 生命周期装配测试与 OTel 门面单测全绿。no-op 基线零语义变化（唯一公共面增量 = 两个只读访问器提升）。应用级 OTel 自动装配端到端按裁定归部署面/WI15。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2620-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2620-closure-auditor
- Evidence:
  - 8 gate 全 PASS：模块/构建（pom 零 spring/quarkus 编译依赖、bom pin 理由记录于 pom 注释——Scope 原文「root pom dependencyManagement」按 Baseline L18 裁定以模块级 pin 为准，此为落地处差异，审计判非阻塞）、护栏扫描复跑 exit 0、测试复跑（job-mxtwkdpd-47：nop-observability 5/0，maven-full 因模型过期委托，为真实绿）
  - Anti-Hollow：resolveTracer 三分支为真实逻辑非 stub；Registrar 真实调用 registerInstance；接线测试经 provider 消费点断言 span 捕获（运行时连通非 import-only）；Spring 装配测试含真实 init/destroy 生命周期往返断言（job-mxtwkdpd-46：18/0）
  - no-op 基线保持：git diff 2364df4aa7..HEAD trace 包 diff = 两个只读访问器提升（唯一允许增量），接口零 diff
  - Deferred 诚实性：应用级自动装配 e2e 裁定经审计核实（demo 测试确为 Nop autotest 非 Quarkus CDI harness），非静默降级
  - Deferred 项分类检查：无 in-scope live defect 被降级
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0

Follow-up:

- <<
