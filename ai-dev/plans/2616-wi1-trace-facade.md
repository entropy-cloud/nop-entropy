# 2616 WI1 内部 Trace 门面（ITraceSpan / TraceScope / TraceFacade + no-op 默认实现）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/observability-trace-roadmap.md` WI1（M1）；`ai-dev/design/nop-api-core/trace-observability-design.md` §3.2/§3.3/§9.5

## Purpose

在 `nop-api-core` 落地内部 trace 薄门面（`ITraceSpan`/`TraceScope`/`TraceFacade`）及其 no-op 默认实现，使核心模块（nop-core/nop-xlang/nop-orm/nop-biz）后续埋点只依赖门面而不出现 OTel import；门面侧本地 traceId 生成与读取 API 有单测证明。本计划只交付门面与 no-op 路径，不做 OTel 适配（WI2）、不改传播协议与 `IContext` 视图（WI3）。

## Current Baseline

- `nop-kernel/nop-api-core` 无任何 trace 门面 API；`io.nop.api.core.context` 下有 `IContext`/`BaseContext`，`IContext.setTraceId(String)` 存在（L29），`BaseContext.traceId` 为普通字段（L34/L339-344）。
- `ApiConstants.java` L58 `HEADER_TRACE = "nop-trace"`、L304 `MDC_NOP_TRACE = "nop-trace"`；`ApiHeaders.setTrace/getTrace` 存在。这些的删除属 WI3，本计划不动。
- `nop-kernel/nop-api-core/pom.xml` 与 `nop-kernel/nop-core/pom.xml` 均无 `opentelemetry-*` 依赖（grep 实证）；全仓当前无 `io.opentelemetry` import。
- 无 `nop-observability` 模块（WI2 交付）。
- 现有本地 traceId 生成路径：`ContextHttpServerFilter`（HTTP 入口 UUID）等，属 WI3 改造面，本计划不改其行为。

## Goals

- `nop-api-core` 新增包 `io.nop.api.core.trace`：`ITraceSpan`、`TraceScope`、`TraceFacade` 接口与 no-op 默认实现，供后续 WI 埋点使用。
- 门面侧本地 traceId 生成器与只读读取 API 存在且被测试覆盖：`TraceFacade` 内部实现「OTel Context 有效值 → 门面本地生成器当前值」的读取顺序逻辑（WI1 阶段无 OTel，no-op 返回生成器值；WI2 的 OTel 适配实现注入 OTel 分支）。**不修改 `IContext`/`BaseContext`**——`IContext.traceId` 只读视图接线属 WI3。
- 核心模块零 OTel 依赖约束可被 CI/脚本验证（import 扫描）。

> **Protected Area 裁定（plan-first）**：本计划即在 `nop-api-core`（`io.nop.api.core.*` 平台公共 API）新增公共接口。回归面 = 新接口的全部实现者，本计划内仅 no-op 实现自身；无既有实现者受影响（grep 实证仓库当前无同名接口/实现）。

## Non-Goals

- 不新增 `nop-observability` 模块、不引入任何 OTel 依赖（WI2）。
- 不修改 `nop-trace` 头、MDC 键、`ContextHttpServerFilter`、`ContextBinder`、`ApiHeaders`、`IContext.setTraceId` 及其调用方（WI3）。
- 不做 biz/SQL/GraphQL/XDSL 埋点（WI4–6）。
- 不在门面接口定义采样语义（归 WI2 适配层，交由 OTel Sampler）。

## Scope

### In Scope

- `nop-kernel/nop-api-core`：新增 trace 门面接口、no-op 实现、本地 traceId 生成器、对应单元测试。
- CI/脚本层：核心模块 OTel import 扫描检查（可复用现有门禁工具形态）。
- owner 文档同步：设计文档门面契约章节收敛、`docs-for-ai/04-reference/source-anchors.md` 锚点。

### Out Of Scope

- 一切运行时适配、传播协议、埋点、日志模板改动。

## Execution Plan

### Phase 1 - 门面 API 与 no-op 实现

Status: completed
Targets: `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/trace/`

- Item Types: `Feature`

- [x] 新增 `ITraceSpan`（name/spanId/traceId/attributes 只读视图 + end/error 标注语义）与 `TraceScope`（AutoCloseable 作用域）接口
- [x] 新增 `TraceFacade` 接口（`startSpan(name, attributes)`、当前 traceId 读取）与 no-op 默认实现 `NoopTraceFacade`
- [x] 门面内部实现本地 traceId 生成器（线程安全唯一 ID）与读取顺序逻辑「OTel Context 值 → 生成器当前值」；`IContext`/`BaseContext` 保持不动
- [x] `nop-api-core` pom 不新增任何第三方依赖（纯 JDK 实现）

Exit Criteria:

- [x] `io.nop.api.core.trace` 包含上述接口与 no-op 实现，JDK-only，`nop-api-core` 无新增依赖
- [x] no-op `startSpan` 返回共享无状态单例 span（测试断言 `isSameAs`），no-op 路径无 `synchronized`/锁（grep 可验证）
- [x] 本地 traceId 生成器在并发下生成唯一 ID（JUnit 并发测试：16 线程 × 200 ID 零重复）
- [x] **无静默跳过**：no-op 实现的每个公共方法均为有意 no-op 语义（facade 契约的一部分），非未实现占位；接口上以 javadoc 明示 no-op 语义
- [x] 新增功能测试覆盖：接口默认方法、no-op span 生命周期、traceId 读取顺序（无 OTel 时返回生成器值的测试消费者证明读取 API 可用）
- [x] No owner-doc update required（Phase 1 纯新增，Phase 2 统一收口文档）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 门禁验证与文档收口

Status: completed
Targets: `ai-dev/tools/`、`ai-dev/design/nop-api-core/trace-observability-design.md`、`docs-for-ai/04-reference/source-anchors.md`

- Item Types: `Proof`、`Decision`

- [x] OTel import 扫描检查落地（脚本或现有门禁扩展）：nop-core/nop-xlang/nop-orm/nop-biz/nop-graphql/nop-api-core 源码不得出现 `io.opentelemetry` import（`ai-dev/tools/scan-otel-imports.mjs`）
- [x] 设计文档 `trace-observability-design.md` 门面契约章节内容按落地结果收敛；文档整体 `Status: draft` 保持不变（roadmap 全部 WI 闭合时才整体脱 draft，裁定记录在 daily log）
- [x] `docs-for-ai/04-reference/source-anchors.md` 补充门面类锚点（TRACE-001）
- [x] focused verification：`~/nop-ib/bin/ib-run test --paths <新增测试> --json` 退出码 0（禁止直用 mvn）

Exit Criteria:

- [x] import 扫描退出码 0，且对违规样例可红（负样例验证：`_tmp/otel-violation-fixture.java` 被 flag，fixture 在 `_tmp/` 不进 src）
- [x] nop-ib 服务 check/test（nop-api-core 新增文件）通过：208/208 绿（含 12 个新 trace 测试），零新增编译告警
- [x] owner 文档与 live 代码一致；`node ai-dev/tools/check-doc-links.mjs --strict` 本计划新增引用 0 错误（全仓 strict 尚余 1 处 `source-anchors.md:136` deep-analysis 边界违规，属并行会话未提交工作，非本计划范围，已在 daily log 记录）
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] 所有 in-scope confirmed live defects 已修复（本计划无）
- [x] 门面契约语义已落地（不只是接口存在：no-op 行为与 traceId 回退路径有测试证明）
- [x] focused verification 已完成（nop-api-core 208/208 测试 + import 扫描正反样例 + hollow 扫描 0 发现）
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift
- [x] 受影响 owner docs 已同步（设计文档门面契约章节 + source-anchors TRACE-001）
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] **Anti-Hollow Check**：closure audit 验证（a）traceId 读取顺序 API 有测试消费者证明行为可用；（b）门面接口与生成器在 WI2/WI3 前无生产消费点这一事实已作为 scope 裁定记录在 `Deferred But Adjudicated`（非静默空壳）：生产接线由 WI2（OTel 适配）与 WI3（IContext 视图/传播）承接
- [x] nop-ib check（编译+测试，nop-api-core 及受影响模块）通过
- [x] checkstyle / 代码规范检查通过（commit hook nop-cli lint 0 告警）

## Deferred But Adjudicated

### 运行时 parity 验收（no-op 路径不低于现状）

- Classification: `moved to explicit successor ownership`
- Successor Required: `yes`
- Successor Path: WI3（roadmap M1）——`IContext.traceId` 只读视图、MDC 标准键、HTTP 入口路径接线后，才能在运行时验证「no-op 路径行为不低于现状」；WI1 只交付门面侧生成器与读取 API 的单元级证明。设计 §9.5 所述「WI1 验收标准含此条」按本裁定收敛为：WI1 验收含生成器与读取顺序的单测证明，运行时 parity 归 WI3 验收。

### 门面/生成器生产消费点

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本计划为纯 API 交付（roadmap WI1 明确范围），生产消费点由 WI2/WI4 埋点接线；测试消费者已证明读取 API 行为可用。
- Successor Required: `yes`
- Successor Path: WI2（`nop-observability` 适配）+ WI4（边界埋点）

## Non-Blocking Follow-ups

- WI2（`nop-observability` OTel 适配）为 roadmap 下一工作项，不属本计划范围。

## Closure

Status Note: WI1 内部 trace 门面交付完成：`io.nop.api.core.trace` 门面 + no-op 实现 + 本地 traceId 生成/读取 API + OTel import 门禁，nop-api-core 208/208 测试绿，核心模块零 OTel 依赖可验证。运行时 parity 与生产接线分别由 WI3/WI2 承接（见 Deferred But Adjudicated）。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent `plan-2616-closure-auditor`（fresh session，未参与实现/评审）
- Audit Session: plan-2616-closure-auditor
- Evidence:
  - Phase 1/2 Exit Criteria 全部 PASS（审计者对 live repo 复核：7 个门面类 JDK-only、pom 零新依赖、无锁、单例 span、scope 恢复语义、并发唯一性测试断言 16×200 零重复）
  - 审计者复跑 `scan-otel-imports.mjs` 正反样例（exit 0 / fixture flag PASS）与 `scan-hollow-implementations.mjs --module nop-kernel/nop-api-core --severity high`（exit 0，0 发现）
  - 审计者复跑 nop-ib `test`（job-mxtpv4p1-5，nop-api-core run=208 failed=0，fingerprint cache 自上次绿基线）；commit `2364df4aa7` 未触碰 IContext/BaseContext/ApiHeaders/ApiConstants/ContextHttpServerFilter
  - Deferred 分类诚实性核对 PASS（runtime-parity→WI3；生产接线→WI2/WI4）
  - 文本一致性 PASS（Plan Status / phase / checklist / daily log）
  - `check-plan-checklist.mjs --strict` 关闭前最终运行退出码 0
  - 遗留 watch-only：doc-links strict 全仓余 1 处 `source-anchors.md:136` 边界违规（并行会话未提交工作，非本计划范围）

Follow-up:

- WI2（nop-observability OTel 适配）、WI3（传播协议 + IContext 视图 + runtime-parity 验收）—— roadmap 后续工作项，非本 plan 遗留 debt。
