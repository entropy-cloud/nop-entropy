# 2651 observability 健壮性与 nop-ib P1 残留

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §4 T-7 及 findings/kernel-observability.md（F-1~F-5）、nop-ib-part1.md（F-02 SurefireBridge / F-03 delegateToMaven）
> Related: `ai-dev/plans/2646-monthly-audit-p0-remediation.md`（P0，已完成）

## Purpose

收口 observability 5 个 Major 与 nop-ib 2 个 P1 Major（假绿残留），全部测试先行。

## Current Baseline

- `OtelTraceFacade.java`（修复前 :316-341，修复后三分支位于 :359-393）：baggage 白名单三条兜底分支（空白名单/过滤后空/超 4KiB）均 `return current` 全量注入，契约失效；现测试未覆盖。
- `OtelTraceFacade.java:136-145` + `OtelTraceFacadeRegistrar.java:30-34`：OTLP 用 SimpleSpanProcessor 业务线程同步导出（gRPC 默认 10s 超时无失败隔离）；自建 SdkTracerProvider/exporter destroy 时不 shutdown。
- `SpanSummaryBuffer.java`（修复前 :90-94）：`String.valueOf(AttributeValue)` 产出 `ValueString{...}` 包装前缀，moduleId/bizMethod/errorCode 全部失真；无单测。
- `TraceIdIndexProvider.java:38-47`：公共 API 抛裸 IllegalStateException；`registerInstance` 非原子 check-then-set（三个 Provider 同族）。
- nop-ib `SurefireBridge.java:50` 与 `CompileCommand` delegateToMaven 两条为审查转述，**draft 审查发现与 live 代码矛盾**（repoRoot 已 normalize、basedir 解析或与 CWD 无关；delegateToMaven 成功路径已调 afterDelegationSuccess）——按 Phase 3 Step 0 live 复现裁定，不可复现即裁误报并移出 scope。

## Goals

- 6 个 Major 全部红→绿修复；导出路径失败不影响业务线程有测试证明。

## Non-Goals

- no-op 热路径分配优化（Minor）。
- 全部 Provider 家族的重构（只修 TraceIdIndexProvider + 同族原子化）。

## Execution Plan

### Phase 1 - baggage 契约与导出隔离

Status: completed
Targets: `nop-observability`（OtelTraceFacade、OtelTraceFacadeRegistrar）

- Item Types: `Fix | Proof`

- [x] **契约裁定先落死**（空白名单/过滤后空/超限三分支各自语义：拒绝注入或仅注入合规键）再写绿侧断言；红测试经公开入口构造（AppConfig 设置 + `Baggage.builder()...storeInContext(Context.root())`；`filterBaggage` 为 private 不直测）——修复前全量注入断言失败
  - **裁定（2026-12-20，三分支统一为「仅注入合规键」）**：①空白名单（`nop.trace.baggage.allowed-keys` 为空）= 不允许任何键出站 → 不注入 baggage 头（保留 traceparent）；②过滤后为空（baggage 不含白名单键）= 合规集为空 → 不注入 baggage 头；③合计超 4KiB = 整段丢弃 baggage、保留 traceparent。三者均实现为 `Baggage.empty().storeInContext(current)`，即「拒绝注入非合规 baggage」，与 javadoc/`TraceFacade.injectToHeaders` 契约（超限保留 traceparent 丢弃 baggage）一致
- [x] 修复三兜底分支；baggage 契约测试钉死
- [x] SimpleSpanProcessor → BatchSpanProcessor（或等效异步化，exporter 当前 facade 内硬编码、需补测试注入接缝）+ destroy 时 provider/exporter shutdown；失败隔离测试：fake exporter 用 latch 阻塞 + 业务 span end 在宽上限（~2s，非毫秒级，避免 flaky）内返回
  - 实现注记：OTLP 经 `BatchSpanProcessor`（exporter timeout `nop.trace.otlp.export-timeout` 缺省 2000ms，`OtlpGrpcSpanExporter.setTimeout` 同步收紧）；`SpanSummaryBuffer` 保留 SimpleSpanProcessor（本地内存缓冲非阻塞，避免 dev-trace 摘要被批处理延迟拖慢）；测试接缝 = 包私有 `OtelTraceFacade.buildSdkForTesting(exporter)`（自建 provider 记入 `ownedProvider`，`close()` shutdown）；`OtelTraceFacadeRegistrar.destroy()` 追加 `facade.close()`

Exit Criteria:

- [x] 红→绿证据；baggage/导出 focused tests 绿（红 job-mxv73wn0-349/351 → 绿 357/361）
- [x] 业务线程不受导出阻塞有测试证明（`TestOtelTraceFacade#testBlockingExporterDoesNotBlockBusinessSpanEnd`，latch 阻塞 exporter 下 span end < 2s）
- [x] owner doc（observability 文档 baggage/OTLP 描述）核对同步（裁定：`docs-for-ai/02-core-guides/observability-defaults.md` 只描述 quarkus-opentelemetry 默认值，不含 facade baggage/OTLP/Provider 描述，无需同步；`ai-dev/design/nop-api-core/trace-observability-design.md` §99 白名单语义、§139 BatchProcessor 导出与修复后行为一致——实现原本落后于设计，文档无需改动）
- [x] daily log 条目已更新

### Phase 2 - SpanSummaryBuffer 与 Provider 家族

Status: completed
Targets: `nop-observability`（SpanSummaryBuffer）、`nop-api-core`（TraceIdIndexProvider 及同族 Provider）

- Item Types: `Fix | Proof`

- [x] 红测试：摘要属性当前带 `ValueString{}` 前缀——修复后取裸值；补该类首个单测
- [x] 修复属性取值（首选 `get(AttributeKey.stringKey(...))` 直接取 String，无需手动解包；测试用 TestSpanData + Attributes.builder）
  - **裁定（F-04 不可复现，防御性加固）**：OTel 1.58.0/1.63.0 实测 `Attributes.forEach` 的 value 实现即 `java.lang.String`（toString 无 `ValueString{}` 包装），审查前提在当前版本矩阵不成立——红不可复现。仍按审查修订改为 `get(AttributeKey.stringKey(...))`（跨版本鲁棒：若未来版本 value 包装为 Value 则裸取不再失真），`TestSpanSummaryBuffer` 首个单测钉死裸值契约
- [x] 红测试：TraceIdIndexProvider 当前裸 IllegalStateException + 并发 register 丢失——修复后 NopException+ErrorCode、原子注册
  - 红注记：`ERR_TRACE_ID_INDEX_ALREADY_INITIALIZED` 常量属修复面（先落常量使测试可编译），红证据 = assertThrows(NopException) 收到裸 IllegalStateException（job-mxv73wn0-352）
- [x] 修复并核对三个 Provider 同族统一；原子化保留 `registerInstance(null)` 重置语义
  - TraceIdIndexProvider/ErrorStatsRegistryProvider/TraceFacadeProvider 三者 `registerInstance` 统一 `synchronized`（check-then-set 原子）；null 重置语义与既有两段式用法不变
- [x] `nop-api-core` 契约变更回归面 = 全部实现（Noop/Otel/StubFacade + Provider 实现）逐一确认
  - 逐一确认结论：`TraceFacade` 实现全集 = {NoopTraceFacade（api-core，未触碰）、OtelTraceFacade（observability，本次修改，模块回归 32/0 绿）}；**StubFacade 不存在**（grep 全仓无该类，plan 表述与 live 不符，以 live 为准）；`TraceFacadeProvider`/`ErrorStatsRegistryProvider`/`TraceIdIndexProvider` 仅签名级 synchronized（无行为变化），api-core 模块回归 228/0 绿
- [x] owner-doc 裁定：grep `docs-for-ai` observability 文档 Provider/baggage/OTLP 描述并同步，结论记录（不做一刀切 No owner-doc）

Exit Criteria:

- [x] 红→绿证据；focused tests 绿（Provider 面：红 job-mxv73wn0-352 → 绿 job-mxv73wn0-360；SummaryBuffer 面：红不可复现（job-mxv73wn0-350 run=2 failed=0，F-04 裁定见上），guard 测试 job-mxv73wn0-358 绿）
- [x] Provider 家族原子性测试通过（`TestTraceIdIndexProvider#testConcurrentRegisterExactlyOneWinner`，4 线程 × 200 轮）
- [x] daily log 条目已更新

### Phase 3 - nop-ib 假绿残留复核（SurefireBridge / delegateToMaven）

Status: completed
Targets: `nop-tools/nop-ib`（SurefireBridge、CompileCommand）

- Item Types: `Proof | Fix | Decision`

- [x] **Step 0 live 复现（硬前置）**：两项均**裁误报（不可复现）**。①SurefireBridge：live 签名已是 `moduleHasTestSources(Path repoRoot, IbModule module)`（SurefireBridge.java:47），基于 `repoRoot.resolve(basedir)` 解析与进程 CWD 无关，唯一调用点传 `engine.getRepoRoot()`（SurefireBridge.java:201）；审查引用的旧代码（`Path.of(basedir)` 相对 CWD）在 live 不存在。②delegateToMaven：live `CompileCommand.java:806-807` 成功路径（code==0）已调 `afterDelegationSuccess`（:779-788，含 snapshotRef.save + clearPendingCompileImpact + refreshDelegatedIndexes），与计划级路径共用同一后处理；审查引用 :354-362 实为旧位置。focused 回归绿：`TestMavenDelegationFakeGreenGuard`（含 `relativeBasedirResolvesAgainstRepoRootNotProcessCwd` CWD≠root 场景）+ `TestCompileDelegationSuccessCleanup`（pending 标记清除 + snapshot 持久化）→ job-mxv73wn0-367（run=504 failed=0 全绿）。无产品改动（修复在先前 wave 已落地）。
- [x] 复现成功者：红测试 → 修复 → 绿测试——两项均裁误报，本项不适用（无产品改动，见上）
- [x] 裁定结果（误报/修复）写入本 plan 备注与 daily log（2026-12-20 顶部条目）

Exit Criteria:

- [x] 红→绿证据；两路径 focused tests 绿——裁误报，无红测试（live 已含回归钉，全绿 job-mxv73wn0-367）
- [x] nop-ib check/test 全绿（run=504 failed=0；生产生效需 package-ib.sh 重打包——本计划不执行，已登记 Follow-up）
- [x] No owner-doc update required
- [x] daily log 条目已更新

## Closure Gates

- [x] 全部 Phase completed，Exit Criteria 全勾
- [x] 6 个 Major 全部红→绿闭环
- [x] 无 in-scope live defect 被降级
- [x] owner docs 已核对同步
- [x] 独立 closure audit 完成，Evidence 写入 Closure 段
- [x] Anti-Hollow Check：守卫/批量导出/解包真实接线
- [x] 受影响模块 nop-ib check/test 全绿
- [x] check-plan-checklist --strict 退出码 0
- [x] scan-hollow-implementations --severity high 退出码 0

## Non-Blocking Follow-ups

- nop-ib 生产生效需 `package-ib.sh` 重打包 + 服务重启（共享服务，需协调窗口）

## Closure

Status Note: 4 个 T-7 Major 修复收口 + Phase 3 两条 nop-ib baseline 经 Step 0 live 复现裁误报（修复已在先前 wave 落地）；独立 closure audit 全 PASS（Anti-Hollow 调用链连通、scan-hollow 0 findings）。
Completed: 2026-12-21

Closure Audit Evidence:

- Reviewer / Agent: audit-2651（独立 fresh-session closure auditor，未参与实现；2026-12-21）
- Evidence: 审计全文 `_tmp/plan-2651/closure-audit.md`。P1 PASS：baggage 三分支仅注入合规键（OtelTraceFacade.java:359-393；TestOtelTracePropagation 3 条契约断言）；OTLP BatchSpanProcessor + ownedProvider/close（:82-175,182-190）+ Registrar.destroy→facade.close()；失败隔离 testBlockingExporterDoesNotBlockBusinessSpanEnd（<2s）。红 job-mxv73wn0-349/351 → 绿 357/361。P2 PASS：SpanSummaryBuffer.java:92-96 stringKey 裸值 + TestSpanSummaryBuffer；三 Provider synchronized registerInstance + NopException + null 两段式保留；TestTraceIdIndexProvider#testConcurrentRegisterExactlyOneWinner（4×200）。红 352 → 绿 360；回归 362（32/0）/363（228/0）。P3 PASS（误报裁定经 live 复核诚实成立）：SurefireBridge.java:47 签名含 repoRoot（:201 调用点）；CompileCommand.java:806-807 成功路径已调 afterDelegationSuccess（:779-788）；回归钉 TestMavenDelegationFakeGreenGuard / TestCompileDelegationSuccessCleanup 存在且断言匹配；job-mxv73wn0-367 run=504 failed=0，无产品改动。门禁：check-plan-checklist --strict exit 0；scan-hollow nop-observability high exit 0；Anti-Hollow 调用链连通，无空壳。Deferred 分类诚实（package-ib.sh 为部署动作非 live defect）。Minor（已修）：Phase 2/3 Status、Closure Gates、daily log Phase 3 条目位置、baseline 行号标注。

Follow-up:

- nop-ib 生产生效需 package-ib.sh 重打包 + 服务重启（协调窗口）
