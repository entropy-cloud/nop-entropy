# 2686 Cost-Aware C5 — CostAwareSelectionStrategy（预算感知选择策略 + cost 视图 + quotaUnit 键面）

> Plan Status: completed
> Last Reviewed: 2026-12-26
> Source: `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D2 quotaUnit、D6 排序伪代码、D9 skipped-budget 指标、D10 配置键）
> Related: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C5）；前置 plan 2682/2683/2684/2685（C1-C4）

## Purpose

落地 roadmap C5：`ISelectionStrategy` 新实现 `CostAwareSelectionStrategy`（授权×健康×预算×成本排序，健康永不次位于成本）+ `IModelClassHealth` cost 视图扩展（可选标量，null = 无价格透明）+ `quotaUnit=credit` 配置键面 + 指标 `selection.skipped-budget`（C4 留给 C5）+ 总开关接线核实。零回归：无价格表/无钱包时策略退化为声明序，行为与现状逐位一致。

## Current Baseline

（本 plan 起草前以 live repo file:line 核实，2026-12-26）

- 策略扩展点：`ISelectionStrategy.select(request, candidates, health, attempted)`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/ISelectionStrategy.java:30-40`，接口签名设计 D6 明令不改）；`DefaultSelectionStrategy` 为声明序 + 健康回退（`routing/DefaultSelectionStrategy.java:23-59`）；`RuleBasedSelectionStrategy` 为 opt-in 非 default（`routing/RuleBasedSelectionStrategy.java:82`，bean `nopAiRuleBasedSelectionStrategy` 在 `src/main/resources/_vfs/nop/ai/gateway/beans/ai-gateway-defaults.beans.xml:157-170`）。
- Router 游走与饱和：`ModelClassRouter.doSelect`（`routing/ModelClassRouter.java:138-157`）策略返回 null → 抛 `NopAiRoutingErrors.ERR_AI_MODEL_CLASS_SATURATED`（`routing/NopAiRoutingErrors.java:37`；router L150-153，含 ARG_MODEL_CLASS）——饱和 fail-loud 语义已存在，C5 零改动复用。
- 健康视图：`IModelClassHealth.healthOf` 契约非 null（`routing/IModelClassHealth.java:11-17`）+ default `allowCall`（L25-28）；`CandidateHealth` 提供 isAvailable/isAllowCall/isConcurrencySaturated（`routing/CandidateHealth.java:47-69`）。**现无 cost 标量视图**——C5 新增。
- 健康优先锚点：`DefaultSelectionStrategy` L40-54 先并发/熔断跳过后返回；C5 排序必须在候选剔除（健康+预算过滤）之后才做成本比较。
- per-attempt 授权已有机制：`AiGatewayFailoverInterceptor.selectCoveredCandidate`（`failover/AiGatewayFailoverInterceptor.java:818-841`）——策略选中后经 `resolveCredential`（L848-857，`IUserModelCredentialResolver.resolve`）验覆盖，未覆盖候选 `router.getAttempted().add`（L836）标记后重选；全未覆盖 → `ERR_AI_MODEL_CLASS_SATURATED`（L839-841）。**授权 filter 已由编排层 per-attempt 承载，C5 策略内不得重复实现授权过滤**（裁定见 Goals R1）。
- 预检快路径已有授权/预算闸：`precheckMultiUserAccess`（`AiGatewayFailoverInterceptor.java:736-800`）——token 闸 `checkQuota`（L746）→ `checkAccess`（L751）→ `entitlement.filter`（L755，空则 403 `ERR_AI_GATEWAY_ENTITLEMENT_EMPTY`）→ 钱包闸（L767-770：`CostMetricsImpl.costEnabled()` 守卫 + `CostCalculator.estimateMaxCredit`（`cost/CostCalculator.java:169`）+ `QuotaWalletManager.checkCredit`（`wallet/QuotaWalletManager.java:228`））。
- C1-C4 已落地件：`PricingConfigHelper.resolvePricing/resolveSlotMultiplier/matchedSlot`（`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/service/PricingConfigHelper.java:137/171-225`）；`CostCalculator.computeCostCredit/slotMultiplierOf/slotTagOf/estimateMaxCredit`（`gateway/cost/CostCalculator.java:64/126/136/169`）；`CostConfigs` 五键含 `CFG_AI_GATEWAY_COST_ENABLED`（`gateway/cost/CostConfigs.java:38-41`，缺省 false）；`QuotaWalletManager.creditUsedOf/creditLimitOf/periodStartOf/checkCredit`（`wallet/QuotaWalletManager.java:143/206/91/228`，checkCredit 双周期 day+month 任一超限即拒）；`ICostMetrics`/`CostMetricsImpl`（`gateway/cost/ICostMetrics.java:8-20`、`CostMetricsImpl.java:26-80`——现仅 request.credit + rejected.total(reason=quota|credit)，**无 skipped-budget**，类 javadoc L12-13 显式留 C5）。
- 总开关已实现（D10 核实✅）：`CostMetricsImpl.costEnabled()` 静态读 `nop.ai.gateway.cost.enabled`（`CostMetricsImpl.java:41-47`），拦截器钱包闸与 rejected 打点均守卫（`AiGatewayFailoverInterceptor.java:767/776`）；enabled=false 时 request.credit 不打、registry 无 cost meter。**C5 只需核实策略侧接线同样受守卫/退化为声明序，不新开键**。
- quotaUnit 现状：`UsageQuotaManager.checkQuota` 纯 token 闸（`usage/UsageQuotaManager.java:134-160`，`GatewayTokenIdentity.getQuotaLimit` 语义 = token 窗口计数，identity null/quotaLimit null/tokenHash null 各自直通）；`NopAiGatewayTokenInputBean.quotaLimit`（`nop-ai/nop-ai-api/src/main/java/io/nop/ai/api/beans/NopAiGatewayTokenInputBean.java:85-96`）。**仓内无 `nop.ai.gateway.cost.quota-unit` 键、无 quotaUnit 字段**——C5 补键面（语义裁定见 Goals R2；per-key `quotaUnit` 字段属 C7）。
- 指标/beans 装配先例：`nopAiCostMetrics`（beans `ai-gateway-defaults.beans.xml:317-324`，ioc:type/ioc:default）、`nopAiQuotaWalletManager`（L326+，拦截器 L297-301 经 `ioc:optional` ref 注入）；策略 bean 非 default 先例 `nopAiRuleBasedSelectionStrategy`（L157-170）。
- 路由策略注入点：`ChatServiceFailoverAdapter`（beans L236-237 注释：strategy omitted = DefaultSelectionStrategy，部署可 wire `nopAiRuleBasedSelectionStrategy`）与 `AiGatewayFailoverInterceptor.setStrategy`（L143，`routerFor` L720 传入 `ModelClassRouter.forRequest`）。

## Goals

- **R1 裁定（授权过滤不双重实现）**：D6 伪代码的 `entitlement.resolve != null` filter 在 live repo 中已由编排层承载——预检快路径 `entitlement.filter`（`AiGatewayFailoverInterceptor.java:755`）+ 游走期 per-attempt `selectCoveredCandidate`/`resolveCredential`（L818-841）。本 plan 裁定：**CostAwareSelectionStrategy 内不实现授权过滤**，只做「健康过滤 + 预算过滤 + 成本排序」，attempted 跳过沿用接口既有契约——未覆盖候选由编排层标记 attempted 后重选，策略自然不再返回，授权×预算×健康三层组合语义成立，无双实现、无双打点。
- **R2 裁定（quotaUnit=credit 最小语义）**：C5 只落配置键 `nop.ai.gateway.cost.quota-unit`（`CostConfigs` 新 `IConfigReference<String>`，缺省 `token`，值域 token/credit，非法值 WARN 回退 token；**合法值 `credit` 在 C5 阶段亦 WARN（review Major 修复：credit 窗口执行属 C7，当前仍按 token 闸——不静默死配置）**并注释声明）。credit 模式下 **`checkQuota` token 闸不重定义**（`quotaLimit` 继续按 token 计量，避免同一 key 语义随全局配置漂移、破坏既有 token 行为零回归）；credit 额度由钱包闸（`checkCredit`，双周期）承载——与 D2「虚拟 key 或钱包均可承载额度」的最小子集一致：v1 部署方用 `quotaLimit=null`（不限 token）+ 钱包行表达纯 credit 配额。虚拟 key per-key `quotaUnit` 字段与 credit 计量窗口留 C7 管理面（该键面在 C5 为读取点 + 语义注释 + 单测钉子，无执行分支 = 不引入空壳）。
- **R3 裁定（cost 视图形状）**：`IModelClassHealth` 增 **default 方法** 返回可选 cost 视图对象 `{costCreditEstimate, walletRemainingCredit}`（`null` = 该候选无价格透明/无钱包 → `costOf` 恒 0、`budgetCovers` 恒 true）；default 实现 = 返回 null（`DefaultSelectionStrategy`/`RuleBasedSelectionStrategy`/既有测试 stub 零改动零回归，D6「成本视图经 health 扩展传入、接口签名不改」落地形态）。视图值由 gateway 侧装配点填充。**装配三要素（review Blocker 修复，钉死）**：① 构造点 = `AiGatewayFailoverInterceptor.routerFor`（L720）组装 per-request cost-aware 装饰器 `CostAwareHealthView`（delegate = CandidateHealthProvider，装饰器持有 userId + PricingConfigHelper + CostCalculator + QuotaWalletManager 可空引用）；② userId 来源 = `userIdOf(svcCtx)`（既有 attr 读取，L879-889）；**装配面覆盖两个生产构造点（review r2 Major-2，裁定 (a)）**：`AiGatewayFailoverInterceptor.routerFor`（userId 可得）与 `ChatServiceFailoverAdapter.routerFor`（L428-431，无 IGatewayContext → userId=null：价格排序仍生效、预算过滤退化为直通——语义可接受并注释；不装配则 wire 新策略于该路径为静默 no-op，禁止）；`forRequest` 加参为编译破坏性变更，4 处调用方（adapter L430、interceptor L720、测试 2 处）同步传缺省 null（机械改动，列入 Phase 2 targets）；③ 注入面 = interceptor 已注入的依赖扩展（wallet/pricing 经 `<ref ioc:optional>`，无循环依赖——wallet/pricing bean 不依赖 interceptor）；`ModelClassRouter.forRequest` 增加 health 入参（缺省路径传 null → router 内部照旧 new CandidateHealthProvider，缺省装配逐位不变）。enabled=false 或未装配钱包 → 装饰器视图恒 null（退化声明序）。
- **R4 裁定（预算过滤口径与钱包闸一致）**：`budgetCovers(c, est)` = 双周期（day+month）口径镜像 `QuotaWalletManager.checkCredit`（任一周期 `creditUsed + est > creditLimit` → 不覆盖）；`QuotaWalletManager` 新增非抛判定方法（如 `isCovered(userId, estCredit)`，与 checkCredit 同源口径，判定注释互指防漂移）。fixed 周期沿 2685 裁定：不参与闸（limit 直通）。
- **R5 排序语义（D6 伪代码钉死）**：pool = candidates.filter(非 attempted).filter(健康可用——并发饱和/熔断 OPEN 且 allowCall false 跳过，跳过不记失败).filter(budgetCovers)；pool 空 → 返回 null（调用方 `ModelClassRouter` 既有 `ERR_AI_MODEL_CLASS_SATURATED` fail-loud，不排队不静默）；selected = pool 内 `costOf` 最小者，tie-break = 声明序（稳定序；**review Major 修复：D6 伪代码的 `userAccountPriority` tie-break 在 live repo 无对应字段（grep 0 命中）——显式裁定 tie-break 降为声明序，per-user 优先级留 C7，此为对 D6 的已记录偏离**）；**成本比较只在剔除后的 pool 上进行——健康永不次位于成本**；无 cost 视图候选 costOf=0 参与排序（与 D1「缺价不 fail、透明度缺席」一致，退化场景全 0 → 声明序）。被预算剔除的候选打 `selection.skipped-budget`（provider/model tags，reason 维度不加——设计 D9 表）。
- **R6 总开关接线核实**：enabled=false → cost 视图恒 null → 策略退化为声明序、registry 无 cost meter（复用 2685 既有守卫与测试形态）；部署 opt-in 形态照 rule-based 先例（新 bean 非 default，`ChatServiceFailoverAdapter`/interceptor strategy 注入点 wire），网关缺省仍 `DefaultSelectionStrategy`。

## Non-Goals

- C6：RuleBasedSelectionStrategy 输入视图扩展（规则 DSL 可见 slot 倍率/钱包余量）。
- C7：管理面（钱包 CRUD、虚拟 key `quotaUnit` 字段、价格表校验页、credit 计量的虚拟 key 配额窗口执行）。
- C8：全链开关矩阵回归与 docs-for-ai/INDEX 回填（本 plan 只做 C5 聚焦回归）。
- 预算预留两阶段（设计 §六演进项）；成本参与熔断判定（设计 §五边界）；`ISelectionStrategy` 签名变更；`IModelClassHealth` 非 default 方法变更（破坏既有实现）。

## Scope

### In Scope

- nop-ai-gateway `routing/`：`IModelClassHealth` cost 视图 default 方法；`CostAwareSelectionStrategy` 新类。
- nop-ai-gateway `cost/`：`ICostMetrics`/`CostMetricsImpl` 增 `selection.skipped-budget`（provider/model tags）；`CostConfigs` 增 `nop.ai.gateway.cost.quota-unit` 键。
- nop-ai-gateway `wallet/`：`QuotaWalletManager` 非抛覆盖判定方法（checkCredit 同口径）。
- cost 视图装配点：health 视图填充实现（`PricingConfigHelper` + `CostCalculator` + `QuotaWalletManager` 组装；enabled 守卫）。
- beans：`nopAiCostAwareSelectionStrategy` bean（照 `nopAiRuleBasedSelectionStrategy` L157-170 非 default 先例）。
- 测试：排序语义/健康优先/预算剔除/缺表退化声明序/饱和 fail-loud/skipped-budget 指标/quota-unit 键面/接线验证。

### Out Of Scope

- C6/C7/C8 全部内容；`ISelectionStrategy` 签名、`DefaultSelectionStrategy`/`RuleBasedSelectionStrategy` 行为修改；`UsageQuotaManager.checkQuota` 语义变更。**`ModelClassRouter` 允许最小改动（review Blocker 修复裁定 (a)）**：构造器增加可选 health 参数（现硬编码 `new CandidateHealthProvider(breaker, registry)` L74），缺省行为逐位不变。

## Execution Plan

### Phase 1 — 策略实现 + health cost 视图

Status: completed（2026-12-26：TestCostAwareSelectionStrategy 7/7 PASS（清单 ①-⑥ 全覆盖 + null health fail-fast 钉，⑤用真实 ModelClassRouter 游走断言 ERR_AI_MODEL_CLASS_SATURATED）；零回归：TestRuleBasedSelectionStrategy 13/13 PASS（同 run 共 fork，含被 budgetFilter 改写前的路由 fixture 家族）。测试基建裁定：router 真实游走 fixture 用 routing-test/_default.model-class.xml（TestRuleBased 先例；gateway 默认 model-class 成员是 gw-model-*，无 deepseek-v4）。）
Targets: `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/`、`gateway/wallet/QuotaWalletManager`

- Item Types: `Feature`

- [x] `IModelClassHealth` 增 default cost 视图方法（R3 形状：`null` = 无成本透明；javadoc 写明 costOf=0/budgetCovers=true 退化语义）
- [x] `QuotaWalletManager` 增非抛 `isCovered(userId, estCredit)`（R4：双周期任一超限 → false；limit null/无行/fixed → true 直通；与 checkCredit 口径互指注释）
- [x] `CostAwareSelectionStrategy` 实现 `ISelectionStrategy`（R5 语义：attempted 跳过 → 健康过滤 → budgetCovers 过滤 → minBy costOf tie-break 声明序；pool 空 → null；跳过不记失败——策略不触 `ThresholdBreaker.recordFailure`，接口契约 L20-24）；health null → fail-fast `ERR_AI_AGENT_INVALID_ARG`（`DefaultSelectionStrategy` L32-35 先例）
- [x] 单元测试（rule #25 清单，内存 stub 形态；SimpleMeterRegistry 指标断言在 Phase 2 skipped-budget 面）：①排序语义（三候选价差 → 选最低价；同价 → 声明序首位）；②健康优先（最低价候选熔断 OPEN/并发饱和 → 仍选健康候选，不因成本回选不可用者）；③预算剔除（钱包余量 < est 的候选被剔除；双周期任一超限剔除；limit null/无钱包行直通）；④缺表退化（cost 视图全 null → 选中声明序首个，与 DefaultSelectionStrategy 逐位一致）；⑤pool 空 → select 返回 null（配合 `ModelClassRouter` 断言抛 `ERR_AI_MODEL_CLASS_SATURATED`——饱和 fail-loud 复用既有 router 语义零改动）；⑥attempted 跳过（已尝试候选不重复返回）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 全部新测试绿（nop-ib 聚焦路径）
- [x] 既有路由策略测试零回归（`DefaultSelectionStrategy`/`RuleBasedSelectionStrategy`/router 既有测试不改语义全绿——接口 default 方法不破坏任何既有实现）
- [x] **无静默跳过**：cost 视图 null 是声明的退化语义（非 placeholder）；pool 空 → null → 调用方 fail-loud（有测试钉死）；quota-unit 非法值 WARN 回退有注释与测试；无空方法体/吞异常
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 — skipped-budget 指标 + quotaUnit 键面 + beans 装配与接线

Status: completed（2026-12-26：聚焦面 ib-run test exit=0——TestCostAwareHealthViewPlan2686 4/4（装饰器视图填充手算钉 24_480_000 + enabled off/wallet null 视图恒 null 钉 + allowCall 迁移转发钉 ManualClock 虚拟时钟）、TestQuotaUnitAndSkippedBudgetPlan2686 5/5（键面缺省/非法回退/credit WARN 识别 + skipped-budget tag/计数/enabled off）、TestCostAwareSelectionStrategyIoC 2/2（bean 解析 + router 真实游走预算剔除区分度断言）；零回归：TestRuleBasedSelectionStrategy 13/13、TestSelectionAllowCallRecheck_C7_005 5/5、TestModelClassRouter 12/12。R5 预算过滤口径细化裁定：策略经 cost 视图 walletRemainingCredit 判（est>remaining 剔除，remaining=limit-used 与 checkCredit/isCovered 数学等价）——userId 生命期在装饰器（R3 装配要素②），策略保持无状态单例 bean 可装配。）
Targets: `gateway/cost/`、`gateway/beans/ai-gateway-defaults.beans.xml`（非 `_` 前缀源文件）、cost 视图装配点

- Item Types: `Feature`

- [x] `ICostMetrics`/`CostMetricsImpl` 增 `onSkippedBudget(provider, model)` → Counter `nop.ai.gateway.cost.selection.skipped-budget`（tags provider/model；enabled=false 不打——`CostMetricsImpl` 既有守卫同构；record try-catch WARN 不外泄纪律）
- [x] `CostAwareSelectionStrategy` 剔除预算不足候选时打点（metrics 依赖 optional 注入；打点异常不外泄，照拦截器 L776-794 WARN 形态）
- [x] `CostConfigs` 增 `CFG_AI_GATEWAY_COST_QUOTA_UNIT`（R2：键 `nop.ai.gateway.cost.quota-unit`，缺省 `token`，token/credit 值域，非法 WARN 回退；读取点 + javadoc 写明 R2 裁定：C5 阶段 token 闸不重定义、credit 额度由钱包闸承载，per-key credit 窗口留 C7）+ 键面单测（缺省/非法回退）
- [x] cost 视图装配点（targets 增：`ChatServiceFailoverAdapter.routerFor` L428-431、`ModelClassRouter.forRequest` 4 调用方、测试 2 处）：新 `CostAwareHealthView` 装饰器（delegate CandidateHealthProvider；构造三要素见 R3）填充 cost 视图（`PricingConfigHelper.resolvePricing` + `CostCalculator` 当前 slot 估价 + `QuotaWalletManager.isCovered`/余量；`costEnabled()` false 或钱包未装配 → 视图恒 null）+ `ModelClassRouter.forRequest`/构造器 health 可选入参（缺省 null 行为不变）。**allowCall 转发钉死（review r2 Major-1）**：装饰器必须覆写/转发 `healthOf` 与 `allowCall` 两个方法到 delegate（`allowCall` 承载 OPEN→HALF_OPEN 惰性迁移 + probe 槽占用，plan 2509 裁定⑦(b)——只覆写 healthOf 会静默丢状态迁移）；测试补一条：经装饰器 allowCall 对 OPEN 且冷却已过候选返回 true 并完成迁移（对照 CandidateHealthProvider 行为）
- [x] beans：`nopAiCostAwareSelectionStrategy`（非 default，`ioc:type=ISelectionStrategy`，照 rule-based 先例；可选 ref 注入 metrics/wallet）+ `ChatServiceFailoverAdapter`/interceptor strategy 注入点注释更新（部署 wire 说明）
- [x] 测试：skipped-budget 指标（SimpleMeterRegistry：tag 断言、enabled off 无 meter、剔除计数与候选一一对应）；**接线验证**（IoC 装配测试照 `test-rule-based-selection-strategy-ioc.beans.xml` 形态、独立 test beans 文件命名照该先例：新 bean 从容器解析为 `ISelectionStrategy`，并经 `ModelClassRouter.forRequest(null, options, strategy, ...)` 断言 `select` 真实被 router 游走调用（策略被调证据 = router 返回的候选来自成本排序而非声明序）；e2e 端到端：请求 → routerFor → 策略 → 选中最低价候选）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 全部新测试绿（nop-ib 聚焦路径）
- [x] **接线验证**：策略真实被 router 在运行时调用（rule #23——IoC 装配测试 + 排序结果区分度断言，非仅 bean 存在性）
- [x] **无静默跳过**：skipped-budget 打点失败 WARN 不外泄（观测面纪律）且有测试；quota-unit 非法值显式回退有钉子
- [x] No owner-doc update required（C8 统一回填；beans 注释内的部署说明不算 owner doc）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 — 回归收口与 roadmap 推进

Status: planned
Targets: 受影响模块、roadmap 状态块、daily log

- Item Types: `Proof`

- [x] nop-ib check 受影响面收口（nop-ai-gateway + 关联面）（聚焦面口径 exit=0；全模块面按 ISS-0001 同源竞争以聚焦口径收口，见 Phase 3 Status）
- [x] 零回归钉：enabled=false（缺省）+ 未 wire 新策略 → 全部既有 gateway 聚焦测试行为逐位同 C4 状态（registry 无 cost meter 断言沿用 2685 形态）
- [x] roadmap C5 状态推进（draft review 通过 → `planned`；独立 closure audit APPROVED → `done`——`planned` 已就位且与 plan 一致，done 待 audit）
- [x] `ai-dev/logs/` 收口条目更新

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 验证证据记录在 daily log
- [x] roadmap 状态块与 plan 文本一致

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] C5 全部 in-scope 项落地且语义有 focused tests 证明（Phase 1 测试清单 ①-⑥ 全绿）
- [x] 零回归钉子存在且绿（缺表/无钱包/enabled off → 声明序逐位一致；既有策略与路由测试全绿）
- [x] 无被静默降级的 in-scope live defect / contract drift
- [x] 独立子 agent closure audit 完成并记录证据（audit-c5-closure，APPROVED 含条件，1 Major（allowCall 时序）+1 Minor，条件已满足）
- [x] **Anti-Hollow Check**：请求 → router 游走 → 策略（健康+预算过滤+成本排序）→ 选中候选运行时全链连通（Phase 2 接线/e2e 断言）；无空方法体/静默跳过/no-op（cost 视图 null 是声明退化语义，非 placeholder）
- [x] nop-ib check（受影响模块）退出码 0（聚焦面口径，同上声明）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2686-cost-aware-c5-selection-strategy.md --strict` 退出码 0（audit 运行 + 收口后复跑见 daily log）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai/nop-ai-gateway --severity high` 退出码 0（audit 运行；Minor-1 路径修正）

## Deferred But Adjudicated

- 虚拟 key per-key `quotaUnit` 字段与 credit 计量窗口执行：moved to C7（管理面写入语义承接；C5 键面已含 R2 裁定注释与测试钉子，无 in-scope 缺口遗留）。
- **audit Major-1：allowCall 调用时序 probe 槽占用偏差**——CostAwareSelectionStrategy 在逐候选扫描期调用权威 `health.allowCall`（CandidateHealthProvider 契约为「选中后、返回前唯一调用点」），OPEN-冷却期满候选即使竞选失败也会迁移 HALF_OPEN 并占 probe 槽（plan 2509 消除的幻影 probe 槽在 cost-aware 路径部分回潮；选择正确性不受影响、无双调漏调——audit 复核）。Why Not Blocking Closure：仅 probe 槽占用语义偏差、结果正确；Successor Required: yes（C7 或独立 plan：预算过滤后再竞选 minBy、仅对 winner 调 allowCall）。注释 L82 已同步修正（本收口）。**承接记录（2026-12-27）：已由 plan 2688 Phase 5 Fix 落地**（commit 7805859198）——select 重排为扫描期零权威调用 → pool costOf 稳定排序 → 成本序逐个权威 allowCall（首个通过 = winner、false 取次优、全拒 null）；竞选失败者零 allowCall 调用（零迁移零槽占用），CountingHealth 调用序断言钉死。
- 规则 DSL 成本视图（slot 倍率/钱包余量对 rule.xdef 可见）：moved to C6（roadmap 原文范围归属）。

## Non-Blocking Follow-ups

- plan 2685 Phase 2 阻断项（共享树聚焦测试执行）：非本 plan 范围，2685 自身收口。
- TestOpenAiDialect 2 / elector flaky / ISS-0001：watch-only（前 plan 已登记）。

## Closure

Status Note: C5（CostAwareSelectionStrategy + IModelClassHealth cost 视图 + quota-unit 键面 + skipped-budget 指标 + 总开关接线）全部落地并有 focused tests 证明；实现 commits（f3940b30b0 / 9d6845ff33 / f14a6aa076）；独立 closure audit APPROVED（含条件，条件已满足）。roadmap C5 → done。
Completed: 2026-12-26

Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c5-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-26，本仓库
- Evidence:
  - Phase 1/2 全部 Exit Criteria：PASS（逐条 file:line：costViewOf default null IModelClassHealth L41-43、R5 语义 CostAwareSelectionStrategy L58-111、装饰器双转发 L46-58、装配三要素 interceptor L726/L811-819 + adapter L443-452 + ModelClassRouter L77-106 可选入参、onSkippedBudget enabled off、quota-unit 键面 CostCalculator L239-255）
  - R3' 预算口径数学等价 PASS（严格不等号三方一致）
  - 测试证据（audit fresh 重跑）：job-my3m41rz-191 聚焦 8 类 exit=0（53 用例）
  - Anti-Hollow：IoC 真容器 + 真实游走区分度断言；scan-hollow exit=0
  - audit Major-1（allowCall 扫描期调用 probe 槽占用偏差）已登记 Deferred But Adjudicated（Successor: C7/独立 plan）+ 代码注释同步修正（comment-only，check job-192）
  - `check-plan-checklist.mjs --strict` 退出码 0；Minor-1 命令路径已修正
