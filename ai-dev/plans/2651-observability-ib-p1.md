# 2651 observability 健壮性与 nop-ib P1 残留

> Plan Status: active
> Last Reviewed: 2026-12-20
> Source: `ai-dev/audits/2026-12/2026-12-20-0723-deep-audit-monthly-commits/summary.md` §4 T-7 及 findings/kernel-observability.md（F-1~F-5）、nop-ib-part1.md（F-02 SurefireBridge / F-03 delegateToMaven）
> Related: `ai-dev/plans/2646-monthly-audit-p0-remediation.md`（P0，已完成）

## Purpose

收口 observability 5 个 Major 与 nop-ib 2 个 P1 Major（假绿残留），全部测试先行。

## Current Baseline

- `OtelTraceFacade.java:316-341`：baggage 白名单三条兜底分支（空白名单/过滤后空/超 4KiB）均 `return current` 全量注入，契约失效；现测试未覆盖。
- `OtelTraceFacade.java:136-145` + `OtelTraceFacadeRegistrar.java:30-34`：OTLP 用 SimpleSpanProcessor 业务线程同步导出（gRPC 默认 10s 超时无失败隔离）；自建 SdkTracerProvider/exporter destroy 时不 shutdown。
- `SpanSummaryBuffer.java:90-94`：`String.valueOf(AttributeValue)` 产出 `ValueString{...}` 包装前缀，moduleId/bizMethod/errorCode 全部失真；无单测。
- `TraceIdIndexProvider.java:38-47`：公共 API 抛裸 IllegalStateException；`registerInstance` 非原子 check-then-set（三个 Provider 同族）。
- nop-ib `SurefireBridge.java:50` 与 `CompileCommand` delegateToMaven 两条为审查转述，**draft 审查发现与 live 代码矛盾**（repoRoot 已 normalize、basedir 解析或与 CWD 无关；delegateToMaven 成功路径已调 afterDelegationSuccess）——按 Phase 3 Step 0 live 复现裁定，不可复现即裁误报并移出 scope。

## Goals

- 6 个 Major 全部红→绿修复；导出路径失败不影响业务线程有测试证明。

## Non-Goals

- no-op 热路径分配优化（Minor）。
- 全部 Provider 家族的重构（只修 TraceIdIndexProvider + 同族原子化）。

## Execution Plan

### Phase 1 - baggage 契约与导出隔离

Status: planned
Targets: `nop-observability`（OtelTraceFacade、OtelTraceFacadeRegistrar）

- Item Types: `Fix | Proof`

- [ ] **契约裁定先落死**（空白名单/过滤后空/超限三分支各自语义：拒绝注入或仅注入合规键）再写绿侧断言；红测试经公开入口构造（AppConfig 设置 + `Baggage.builder()...storeInContext(Context.root())`；`filterBaggage` 为 private 不直测）——修复前全量注入断言失败
- [ ] 修复三兜底分支；baggage 契约测试钉死
- [ ] SimpleSpanProcessor → BatchSpanProcessor（或等效异步化，exporter 当前 facade 内硬编码、需补测试注入接缝）+ destroy 时 provider/exporter shutdown；失败隔离测试：fake exporter 用 latch 阻塞 + 业务 span end 在宽上限（~2s，非毫秒级，避免 flaky）内返回

Exit Criteria:

- [ ] 红→绿证据；baggage/导出 focused tests 绿
- [ ] 业务线程不受导出阻塞有测试证明
- [ ] owner doc（observability 文档 baggage/OTLP 描述）核对同步
- [ ] daily log 条目已更新

### Phase 2 - SpanSummaryBuffer 与 Provider 家族

Status: planned
Targets: `nop-observability`（SpanSummaryBuffer）、`nop-api-core`（TraceIdIndexProvider 及同族 Provider）

- Item Types: `Fix | Proof`

- [ ] 红测试：摘要属性当前带 `ValueString{}` 前缀——修复后取裸值；补该类首个单测
- [ ] 修复属性取值（首选 `get(AttributeKey.stringKey(...))` 直接取 String，无需手动解包；测试用 TestSpanData + Attributes.builder）
- [ ] 红测试：TraceIdIndexProvider 当前裸 IllegalStateException + 并发 register 丢失——修复后 NopException+ErrorCode、原子注册
- [ ] 修复并核对三个 Provider 同族统一；原子化保留 `registerInstance(null)` 重置语义
- [ ] `nop-api-core` 契约变更回归面 = 全部实现（Noop/Otel/StubFacade + Provider 实现）逐一确认
- [ ] owner-doc 裁定：grep `docs-for-ai` observability 文档 Provider/baggage/OTLP 描述并同步，结论记录（不做一刀切 No owner-doc）

Exit Criteria:

- [ ] 红→绿证据；focused tests 绿
- [ ] Provider 家族原子性测试通过
- [ ] daily log 条目已更新

### Phase 3 - nop-ib 假绿残留复核（SurefireBridge / delegateToMaven）

Status: planned
Targets: `nop-tools/nop-ib`（SurefireBridge、CompileCommand）

- Item Types: `Proof | Fix | Decision`

- [ ] **Step 0 live 复现（硬前置）**：分别构造两条审查场景（①HTTP 服务 CWD≠仓库根下 moduleHasTestSources 判定；②codegen 失败→Maven 委派成功→后续 test 报 pending incomplete exit 1），复现成功才进入修复；**不可复现即裁误报、该项移出 scope 并在 plan 备注**（审查发现：repoRoot 来自 engine.getRepoRoot() 已 toAbsolutePath().normalize()（IbEngine.java:44-45），basedir 解析或与 CWD 无关；delegateToMaven 成功路径 :807 已调 afterDelegationSuccess 含 clearPendingCompileImpact+snapshotRef.save+refreshDelegatedIndexes）
- [ ] 复现成功者：红测试 → 修复 → 绿测试（修复方向依复现结果裁定，禁用与 live 矛盾的方案）
- [ ] 裁定结果（误报/修复）写入本 plan 备注与 daily log

Exit Criteria:

- [ ] 红→绿证据；两路径 focused tests 绿
- [ ] nop-ib check/test 全绿（注意生产生效需 package-ib.sh 重打包——本计划不执行，登记 Follow-up）
- [ ] No owner-doc update required
- [ ] daily log 条目已更新

## Closure Gates

- [ ] 全部 Phase completed，Exit Criteria 全勾
- [ ] 6 个 Major 全部红→绿闭环
- [ ] 无 in-scope live defect 被降级
- [ ] owner docs 已核对同步
- [ ] 独立 closure audit 完成，Evidence 写入 Closure 段
- [ ] Anti-Hollow Check：守卫/批量导出/解包真实接线
- [ ] 受影响模块 nop-ib check/test 全绿
- [ ] check-plan-checklist --strict 退出码 0
- [ ] scan-hollow-implementations --severity high 退出码 0

## Non-Blocking Follow-ups

- nop-ib 生产生效需 `package-ib.sh` 重打包 + 服务重启（共享服务，需协调窗口）

## Closure

Status Note: （待关闭时填写）
Completed: （待填写）

Closure Audit Evidence:

- Reviewer / Agent: （待填写）
- Evidence: （待填写）
