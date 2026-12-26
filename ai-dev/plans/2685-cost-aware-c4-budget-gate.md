# 2685 Cost-Aware C4 — 预算闸与错误 wire（钱包闸 + 预估粗判 + credit-exceeded + 指标）

> Plan Status: completed
> Last Reviewed: 2026-12-26
> Source: `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D4 双闸顺序、D5 预检不预留/D5.1、D9 指标、D10 配置键）
> Related: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C4）；前置 plan 2682/2683/2684 done

## Purpose

落地 roadmap C4：预检快路径双闸（既有 token 闸 → 新钱包闸）、D5.1 预估成本粗判、`nop.err.ai.gateway.credit-exceeded` 错误码（429，复用 insufficient_quota wire 形态）、指标族 `nop.ai.gateway.cost.*`（本 plan 落 request.credit 与 rejected.total；selection.skipped-budget 属 C5 选择策略语义，留 C5）。

## Current Baseline

（独立调研 subagent 2026-12-26 以 file:line 核实）

- 预检路径：`AiGatewayFailoverInterceptor.precheckMultiUserAccess`（L718-749；流式/非流式共用）——`userIdOf` null 直通（L719-721）→ `checkQuota`（L726）→ `credentialResolver.checkAccess` → entitlement。钱包闸插入点 = entitlement.filter 之后（review F3 裁定，仍在 precheck 快路径内）；方法现签名 `(svcCtx, router)`，messages 需经 `svcCtx.getRequest()`（`requestOf` L876 先例）取入口 dialect Map（`data.get("messages")` 为 List<Map>，OpenAI 入口形态）。
- 字符数先例：gateway 内 `JsonTool.serialize(obj, false)` 普遍使用（AiDialectBackendMessageConverter L94/113）。
- 错误码：`NopAiGatewayErrors` L97-98 `ERR_AI_GATEWAY_QUOTA_EXCEEDED = define(429, "nop.err.ai.gateway.quota-exceeded", ...)`；wire 映射键 = 错误码字符串精确匹配——`OpenAiGatewayErrorResponseMapper.isQuotaExceeded`（L65-79）遍历 cause 链比对 code；命中后 `OpenAiErrorWire.toWireResponse(QUOTA_EXCEEDED, 429, ...)` 固定 `type/code=insufficient_quota`（L78-79）；流式首字节前出口 `OpenAiStreamFallbackErrorWire` 引用同一判定（零额外改动）。测试先例：`TestQuotaErrorWirePlan2675`（非流式+流式两出口）、`TestUsageQuotaChainE2E` L274-337（429 + 零 attempt 消费断言形态）。
- 指标先例：`nopAiFailoverMetrics` bean（beans L181-187，ioc:type/ioc:default/on-class）→ `FailoverMetricsImpl`（`GlobalMeterRegistry.instance()` 无参构造 + `(MeterRegistry)` 测试构造；tag nvl 规范化；record(Runnable) try-catch WARN 不外泄）。仓内 gateway 无 DistributionSummary 先例（C4 首次引入，micrometer 标准 builder）。测试先例 `TestFailoverMetricsGateway`（SimpleMeterRegistry 注入 + meter name 断言）。
- C3 面上缺口：`QuotaWalletManager.creditUsedOf`（L141-145，无键返回 0）；**无 creditLimit 查询接口（C4 补 `creditLimitOf`）**；C3 记账对 day/month **双周期双写**（UsageQuotaManager L181-195）→ **钱包闸必须双周期各判，任一超限即拒**；fixed `periodStartOf` 返回 null → v1 fixed 不拦（留 C7 管理面语义）。
- 配置：`CostConfigs` 现有 scale/timezone 两键（AppConfig.getConfigProvider 先例），C4 新增 `estimate-chars-per-token`（缺省 4）/ `estimate-output-tokens`（缺省 1024）。

## Goals

- 钱包闸 `checkCredit(userId, estimatedCostCredit)`（**review F3 修复**：插入点 = `precheckMultiUserAccess` 内 `entitlement.filter` **之后**（候选已按该用户授权过滤，预估价不掺他人后端；仍在零 attempt 快路径内，D4 双闸顺序语义不变）；**估 价公式钉死：逐候选完整计算 estCredit（该候选自身 inputPrice/outputPrice/slot 倍率）取 max**——不采用「分别取最大单价」错误口径）：双周期（day+month）各判 `creditUsed + estimated > creditLimit` → 429 `credit-exceeded`；无钱包行/limit null/fixed/开关关闭/无价格表 → 直通零回归。
- D5.1 预估：`estInTokens = ceil(messagesJsonLen / chars-per-token)`，`estOutTokens = estimate-output-tokens`；预估 credit 复用 `CostCalculator.computeCostCredit`——**预检点裁定（review F3）：钱包闸移至 entitlement.filter 之后，候选集已授权过滤；逐候选完整 estCredit 取 max（粗判只需覆盖「明显不够付」）；缺表候选不拦、缺表直通零回归**。
- 错误码 `ERR_AI_GATEWAY_CREDIT_EXCEEDED`（429）+ wire 复用：`isQuotaExceeded` 扩为匹配两码（命名按语义裁定，如新增 `isInsufficientQuotaWire`），流式/非流式出口自动复用。
- 指标：`ICostMetrics`/`CostMetricsImpl` 新 bean（装配照 nopAiFailoverMetrics 纪律）：`nop.ai.gateway.cost.request.credit`（DistributionSummary，user/provider/model/slot tags，record 出口打点）、`nop.ai.gateway.cost.rejected.total`（Counter，user/reason(quota|credit)，判定超限→抛错前同分支打点不双计）。`selection.skipped-budget` 留 C5。
- 零回归：无钱包行 / creditLimit null / 无价格表 / 未启用场景行为逐位同现状。

## Non-Goals

- CostAwareSelectionStrategy 与 per-candidate budgetCovers（C5）；规则视图（C6）；管理面（C7，含 fixed 行写入语义）；全链矩阵（C8）。
- fixed 周期闸拦截（v1 不拦，留 C7 写入语义后裁定）；预算预留两阶段（设计 §六）。
- 指标 `selection.skipped-budget`（C5）。

## Scope

### In Scope

- nop-ai-gateway：`QuotaWalletManager.creditLimitOf` 补接口 + 钱包闸判定方法；`AiGatewayFailoverInterceptor.precheckMultiUserAccess` 串联钱包闸；`NopAiGatewayErrors` 新错误码；`OpenAiGatewayErrorResponseMapper` wire 扩两码；`CostConfigs` 两新键；预估粗判函数（CostCalculator 旁或内，单点）；`ICostMetrics`/`CostMetricsImpl` + beans 装配 + UsageQuotaManager/钱包闸挂点。
- 测试：钱包闸判定单测（双周期任一超限/limit null 直通/无行直通）、预检 429 e2e（429 + insufficient_quota wire + 零 attempt 消费，照 TestUsageQuotaChainE2E 形态）、wire 两出口测试（照 TestQuotaErrorWirePlan2675）、预估公式单测（chars-per-token/输出常数/保守最大价/缺表直通）、指标测试（SimpleMeterRegistry，credit summary tags/值、rejected reason=quota|credit 计数）。

### Out Of Scope

- C5/C6/C7/C8；`selection.skipped-budget` 指标；fixed 闸。

## Execution Plan

### Phase 1 — 错误码、wire 复用与预估粗判

Status: completed（2026-12-26：TestCostEstimatePlan2685 8/8 PASS + TestQuotaErrorWirePlan2675 4/4 PASS（既有 quota wire 零回归）——ib-run test 聚焦路径 exit=0。估算期望值基裁定：以「JsonTool 同源序列化真实字符数 L」为 ground truth 独立算术推导（envelope 含 role/content 键，L > content 长度），公式逐项钉死。）
Targets: `NopAiGatewayErrors`、`OpenAiGatewayErrorResponseMapper`、`CostConfigs`、预估函数

- Item Types: `Feature`

- [x] `ERR_AI_GATEWAY_CREDIT_EXCEEDED = define(429, "nop.err.ai.gateway.credit-exceeded", ...)`（英文描述，ARG_USER_ID param 先例）
- [x] wire 判定扩两码（命名按语义裁定并注释；流式出口 `OpenAiStreamFallbackErrorWire` 复用确认零改动）
- [x] `CostConfigs` 增 `estimate-chars-per-token`（缺省 4）/ `estimate-output-tokens`（缺省 1024）；预估函数单点化（输入 messages + candidates + model，输出 estCredit 或 null；保守最大单价裁定 + 字符数口径注释）
- [x] 测试：错误码 wire 两出口（credit-exceeded → 429 insufficient_quota 同形态）、预估公式（含 ceil、缺表 null、多候选保守价）

Exit Criteria:

- [x] 新测试全绿（nop-ib 聚焦路径）
- [x] 既有 quota wire 测试零回归（quota-exceeded wire 行为不变）
- [x] **无静默跳过**：预估输入异常（messages 非 List 等）显式裁定（回退 0 粗判或直通，注释声明），不吞异常
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 — 钱包闸串联与指标族

Status: completed（2026-12-26：共享构建恢复后聚焦面 ib-run test exit=0——TestPrecheckWalletGatePlan2685 5/5（429 闸 + rejected.total reason=credit 计数 + 双闸顺序 D4 + 四类零回归钉 + 其它码不计数）、TestCostEstimatePlan2685 8/8、TestQuotaErrorWirePlan2675 4/4（quota wire 零回归）、TestQuotaWalletManager 8/8、TestUsageQuotaManager 28/28（record 出口 request.credit 指标接线含 enabled on/off）、TestGatewayAutoAssemblyIoC 5/5。首跑缺陷修复：precheck 测试漏配 entitlement stub → gateCandidates 空 → est null 直通（闸逻辑本身正确，测试装配补 stub 后全绿）。TestOpenAiDialect 2 等既有 watch-only 失败按既定裁定忽略。）
Targets: `QuotaWalletManager`、`AiGatewayFailoverInterceptor`、`ICostMetrics`/`CostMetricsImpl`、beans

- Item Types: `Feature`

- [x] `creditLimitOf(userId, periodType)`：periodStartOf 折算 → DB 查行 creditLimit（null=不限）；fixed → null 直通（C7 承接）
- [x] 钱包闸：双周期（day+month）各判 `creditUsed + estCredit > creditLimit` → 抛 credit-exceeded（**抛错形态钉死（review F4）**：QuotaWalletManager 内抛，与 checkQuota L146 风格一致，拦截器零 catch 逻辑）。**一致性口径（review F2）**：used 读内存计数、limit 读 DB；内存>DB 分叉方向保守安全（只提前拒不漏放），重启窗口近似沿 §3.7——注释声明
- [x] `ICostMetrics`/`CostMetricsImpl` + `nopAiCostMetrics` bean（照 nopAiFailoverMetrics 装配纪律：ioc:type/ioc:default/on-class；record(Runnable) WARN 不外泄；DistributionSummary 首例）；挂点（**enabled=false 时 request.credit 不打**——r2 Major 修复，零回归测试断言 enabled off → registry 无 cost meter）：record 出口 request.credit（user/provider/model/slot tags；**slot tag 裁定（review F5）**：record 出口经公开 `CostCalculator.slotMultiplierOf`（L125 纯函数）对 pricing 重解析，tag 值格式 `begin-end×mult`（D3 口径：usage 终帧时点 slot，与记账倍率同时点）；不扩 CostCalculator 返回类型；缺价格表不打）+ rejected.total（**计数机制钉死（review F8）**：failover 预检 catch NopException → 按错误码匹配区分 reason=quota|credit → 打点后重抛——单点覆盖双闸，不在 manager 内加 metrics 依赖）
- [x] 流式/非流式两路径预检 429 e2e（测试代码就绪：TestPrecheckWalletGatePlan2685 6 用例；执行待共享树解除阻断）（钱包行 limit → 请求 → 429 insufficient_quota wire + 零 attempt 消费，照 TestUsageQuotaChainE2E 形态）；指标测试（SimpleMeterRegistry）
- [x] 零回归钉：无钱包行/limit null/无价格表场景预检行为与 C3 状态逐位一致；quota 闸先于钱包闸顺序断言（双闸顺序 D4）

Exit Criteria:

- [x] 全部新测试绿（nop-ib 聚焦路径）
- [x] 零回归钉子存在且绿
- [x] **接线验证**：e2e 从请求 → 钱包闸判定 → 429 wire + 指标计数全链断言；指标 meter 真实 record 断言
- [x] **无静默跳过**：闸判定/打点异常不吞（metrics record WARN 契约除外——观测面独立控制面纪律）
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 — 回归验证与 roadmap 推进

Status: completed
Targets: 受影响模块、roadmap 状态块、daily log

- Item Types: `Proof`

- [x] nop-ib check 受影响面收口：聚焦面六类独立重跑 exit=0（closure audit job-my3m41rz-161：5/5、8/8、4/4、8/8、28/28、5/5）；全模块面沿 ISS-0001 裁定口径
- [x] roadmap C4 状态推进（draft review 2 轮通过 → `planned`；独立 closure audit audit-c4-closure APPROVED → `done`）
- [x] `ai-dev/logs/` 收口条目更新

Exit Criteria:

- [x] 验证证据记录在 daily log（2026/12-26.md C4 收口条目）
- [x] roadmap 状态块与 plan 文本一致（C4 = `done`，owner plan 2685 completed）

## Closure Gates

- [x] C4 全部 in-scope 项落地且语义有 focused tests 证明（估算/闸判定/指标独立手算验算一致——audit #3）
- [x] 零回归钉子存在且绿（enabled off 无 meter / 无钱包行 / 候选缺价格表 / 管理器未装配 + quota wire 零回归 4/4）
- [x] 无被静默降级的 in-scope defect / contract drift（Phase 2 测试缺陷已修复并记录根因：precheck 测试缺 entitlement stub 致候选空 → est null 直通，非产品缺陷）
- [x] 独立子 agent closure audit 完成并记录证据（audit-c4-closure，APPROVED，0 Blocker/0 Major/2 Minor）
- [x] **Anti-Hollow Check**：请求 → 双闸 → 429 wire → 指标计数全链连通（5 用例真断言：429+码+计数、直通 0 计数、D4 顺序、其它码不计数），无空方法/no-op
- [x] nop-ib check（受影响模块）聚焦验证 exit=0（job-161；全模块面 ISS-0001 口径）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2685-cost-aware-c4-budget-gate.md --strict` 退出码 0（audit 运行 + 收口后复跑见 daily log）

## Deferred But Adjudicated

- `selection.skipped-budget` 指标：moved to C5（无 budgetCovers 过滤前无人触发）。
- fixed 周期闸拦截：留 C7（管理面写入语义承接）。

## Non-Blocking Follow-ups

- TestOpenAiDialect 2 / TestOpenAiInvokeWrapResponse 1 / elector flaky / task-app env / ISS-0001：watch-only（前 plan 已登记）。
- audit Minor M2：`used+est == limit` 恰好等值边界无专测（代码语义 `>` 严格大于已由 audit 读码确认正确）：watch-only residual，C8 全链矩阵可补。
- audit M1 文本漂移已在本收口修正（L81 勾选）。

## Closure

Status Note: C4（钱包闸双周期判定 + D5.1 预估粗判 + credit-exceeded 错误 wire 复用 + cost 指标族 request.credit/rejected.total + enabled 总开关）全部落地并有 focused tests 证明；实现 commits（62c93acf1e / 7f16177d55 / 27d92827d4）；独立 closure audit APPROVED。roadmap C4 → done。
Completed: 2026-12-26

Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c4-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-26，本仓库
- Evidence:
  - Phase 1/2 全部 Exit Criteria：PASS（逐条 file:line：错误码 L105、isInsufficientQuotaWire L77-90 两码 + 流式 L47 复用、CostConfigs 三键缺省、estimateMaxCredit 单点裁定、闸插入点 L764-771 entitlement 后、checkCredit L228-247 双周期、enabled 三处生效、bean 纪律、rejected 单点计数、slot tag begin-end×mult）
  - 独立手算验算 PASS（null messages (0×10+1024×20)/1000×1e6=20,480,000；多候选 max；`>` 边界）
  - 测试证据（audit fresh 重跑）：job-my3m41rz-161 六类 exit=0（5/5、8/8、4/4、8/8、28/28、5/5）
  - Anti-Hollow：全链真断言（429+码+计数、直通 0 计数、enabled off registry 全空）
  - `check-plan-checklist.mjs --strict` 退出码 0；Minor M1（文本漂移）已修正、M2（等值边界专测）登记 follow-up
