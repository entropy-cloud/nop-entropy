# 2689 Cost-Aware C8：全链回归矩阵 + docs-for-ai 同步

> Plan Status: completed
> Last Reviewed: 2026-12-27
> Source: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C8 收官项）+ `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D1-D10 权威）
> Related: plans 2682（C1 定价配置面）/ 2683（C2 credit 记账）/ 2684（C3 钱包实体）/ 2685（C4 预算闸）/ 2686（C5 选择策略）/ 2687（C6 规则成本视图）/ 2688（C7 管理面）——全部已 completed，其 Closure 段验证结论直接引用、不重跑

## Purpose

收官 roadmap `ai-gateway-cost-aware-routing-roadmap.md` 的 C8：以聚焦 ib-run 测试组合表达 cost 开/关两形态回归矩阵（逐格可执行、逐格勾选），同步 docs-for-ai（owner doc 成本节 + INDEX/source-anchors 回填 + `check-doc-links --strict` 退出 0），核对里程碑达成条件，使「分时段计价 + 预算感知选路落地」里程碑具备关闭条件。

## Current Baseline

- C1-C7 代码已全部落地并各自 completed（plan 2682-2688 Closure 均含独立 audit 证据）：定价配置面/热更新（nop-ai-core `PricingConfigHelper`）、`costCredit` 记账列、`NopAiQuotaWallet` + `QuotaWalletManager`、预检钱包闸 + `nop.err.ai.gateway.credit-exceeded` + `nop.ai.gateway.cost.*` 指标 + `nop.ai.gateway.cost.enabled` 总开关、`CostAwareSelectionStrategy` + `CostAwareHealthView` + `quota-unit` 键、规则 DSL 4 键成本视图、管理面（钱包 CRUD/价格校验页/虚拟 key `quotaUnit` 列）。
- 部署迁移面：三方言增量 SQL 已就位——`nop-ai/deploy/sql/{mysql,oracle,postgresql}/upgrade-nop-ai-usage-cost-credit.sql`（C2）、`upgrade-nop-ai-quota-wallet.sql`（C3）、`upgrade-nop-ai-gateway-token-quota-unit.sql`（C7），均为部署侧人工执行。
- owner doc `docs-for-ai/03-modules/nop-ai-gateway.md` 现无成本节（多用户接入/配额/审计/管理面止于 plan 2675 WI7 面）；`docs-for-ai/INDEX.md` 与 `04-reference/source-anchors.md` 无 cost-aware 锚点（现有锚点族 `AIGW-0xx`，INDEX 以 `| 描述 | 链接 |` 两列表格路由）。
- `node ai-dev/tools/check-doc-links.mjs --strict` 当前退出 0（0 errors, 50 warnings；2026-12-27 实测）。warning 全部为历史 plan 文件断链（2662/2663/2676-2681 等旧 plan 内相对引用），非本 roadmap 引入，属既有基线。
- 既有测试矩阵覆盖（live repo 核实）：`TestUsageQuotaChainE2E`（usage/ 目录、package `failover`）、`TestPrecheckWalletGatePlan2685`（钱包闸 429/双闸序/关态直通）、`TestCostAwareSelectionStrategyIoC`（根包 `io.nop.ai.gateway`，IoC 装配 + 预算剔除改选）、`TestCostAwareSelectionStrategy` / `TestCostAwareHealthViewPlan2686`（排序/视图三态）、`TestRuleCostViewPlan2687`（规则 4 键视图）、`TestCreditQuotaUnitPlan2688`（quotaUnit 三态/credit 闸/记账）、`TestQuotaWalletManager`、`TestCostEstimatePlan2685`、`TestQuotaUnitAndSkippedBudgetPlan2686`、`TestUsageQuotaManager`、`TestAiGatewayFailoverInterceptor{Streaming,NonStreaming}`、`TestFailoverFullChainE2E_Phase2`。

## Goals

- 12 格矩阵（cost on/off × 无价格表/有价格表无钱包/全配 × 流式/非流式）逐格落到「测试/命令 + 预期」，全部执行并勾选；确有缺口时只补一个聚焦测试，不造重复大 e2e。
- `docs-for-ai/03-modules/nop-ai-gateway.md` 新增成本节（SSOT link 规则：配置键表以 design 04 D10 为准 + 最小使用要点）；INDEX.md 与 source-anchors.md 路由回填。
- `check-doc-links --strict` 退出 0 维持；历史断链按 baseline 棘轮如实登记、不修。
- roadmap C8 → `done`，里程碑「C1-C8 全部 done」达成条件核对通过（roadmap 状态块由 coordinator 串行写，本 plan 只产出核对结论）。

## Non-Goals

- 新功能；设计 §六演进项（预算预留两阶段/价格推送面/用户组折扣/路由组自动构建）不实施。
- 不重跑 C1-C7 各 plan Closure 已记录的验证（引用即证据，重复大 e2e 不建）。
- ISS-0001（fork 环境）不进本 plan（独立 plan 承载）。
- 历史断链 plan 文件（2662/2676-2681 等）的链接修复不进本 plan（baseline 棘轮，只登记）。

## Scope

### In Scope

- 矩阵回归执行（Phase 1，含唯一缺口补测）。
- docs-for-ai 三文件回填 + 链接门禁（Phase 2）。
- roadmap 收官核对 + 已知顺手项裁定（Phase 3）。

### Out Of Scope

- ~~任何产品行为变更~~（**review B1 修订**：`record` 链路 enabled 守卫属 **Fix**——design D10 L158「false = 全链直通零回归」与 C2/C3 落地的 record 路径现状冲突（enabled=false + 有价格表时 costCredit 仍写聚合列、装配钱包时钱包仍扣账——`UsageQuotaManager.record` L203 无条件调 `computeCostCredit`，该方法只判价格表存在性不读 enabled；enabled 守卫仅覆盖 metrics/precheck/health view/策略面）。本 plan Phase 1 修复：`record` 内 costCredit 计算/写入与钱包入账以 `enabled` 为前置守卫——**这是把实现收敛到 design 既有承诺，非新语义**；quotaUnit 注释明示为另一处唯一代码 touch）
- 测试文件迁移（裁定见 Deferred But Adjudicated）。

## 矩阵表（执行面，逐格勾选）

形态定义：`off` = `nop.ai.gateway.cost.enabled=false`（或未配置，缺省即 false）；`on` = true。
配置态定义：`A` 无价格表（VFS nop/ai/pricing/ 无配置）；`B` 有价格表、未装配钱包；`C` 全配 = 价格表 + 钱包（`NopAiQuotaWallet` 行 + wallet manager 装配）。

> 等价性说明（**review B1 修订，等价域 = 修复后的全链**）：`off` 形态下价格表/钱包不被任何链路消费（含 record 持久面——Phase 1 Fix 后 `costCredit` 不写列、钱包不入账；D6 策略面 + D10 全链直通），A/B/C 三态行为逐位一致——`off` 行三态合并验证（同一测试以不同配置底座各跑一次断言相同，含聚合列 costCredit=null 与钱包行不存在断言）。
> 执行方式：一律 `~/nop-ib/bin/ib-run test --paths <测试文件> --json`（nop-ib 服务，禁止裸 mvn）。

### off（零回归形态）

- [x] M1 off × (A/B/C) × 非流式 — 测试 `nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/usage/TestUsageQuotaChainE2E.java`（`nullQuotaLimit_zeroRegression_existingChainGreen` + `successRequest_recordsAggregateRow_thenQuotaRejects429InsufficientQuotaWire`）；预期 = 与 C1 前行为一致（聚合 UPSERT / 429 insufficient_quota wire / quotaLimit=null 直通），成本维度零注入零指标增量；**B/C 底座额外断言（B1 Fix 后）：聚合行 costCredit=null、钱包行不存在（零回归逐位）**。
- [x] M2 off × (A/B/C) × 流式 — 测试 `TestFailoverFullChainE2E_Phase2`（`fullChainFailoverResubscribeWindowDemandTerminalexactlyOnce`）+ `TestAiGatewayFailoverInterceptorStreaming`（`streamingWithoutBufferStillCountsAndRetries`）；预期 = 流式链零回归（缓冲/重订阅/计数语义不变）。
- [x] M3 off 关态直通钉 — 测试 `TestPrecheckWalletGatePlan2685`（`zeroRegressionNails_disabledOrUnpriced_directPass`，seeded wallet + 无价格表底座仍直通）；预期 = enabled=false 时已 seed 钱包也不触发钱包闸。

### on × A（无价格表）

- [x] M4 on × A × 非流式 — 测试 `TestCostAwareSelectionStrategy`（无 pricing 配置：无成本视图候选直通、不 fail）+ `TestCostAwareHealthViewPlan2686`（`decorator_disabled_viewNull_enabledOnNoWallet_priceOrderingPerR2` 中 no-pricing 断言）；预期 = 计价缺失不构成不可用（D1），行为等同现状。
- [x] M5 on × A × 流式 — 测试 `TestCostAwareStreamingChainE2E`（本 plan Phase 1 新增，无 pricing 配置变体）；预期 = 流式请求成功、记账/选路行为与 M4 同构、无 credit 记账（**B1 Fix 后 off 无关——on+无价格表：`computeCostCredit` 返 null → 不写 costCredit 列、无 cost 指标**（token 模式无差异；credit 模式才 null→0+WARN——预期表述按 live 语义修正）。

### on × B（有价格表无钱包）

- [x] M6 on × B × 非流式 — 测试 `TestCostAwareSelectionStrategyIoC`（`routerReallyInvokesStrategy_budgetSkipChangesSelection`，wallet 未装配变体）+ `TestCostAwareHealthViewPlan2686`（`walletRemainingCredit=null` 直通钉）+ `TestRuleCostViewPlan2687`（规则 4 键视图，slot 倍率可见）；预期 = 价格排序生效、预算维度透明（2687 守卫放宽裁定）。
- [x] M7 on × B × 流式 — 测试 `TestCostAwareStreamingChainE2E`（有价格表、无钱包变体）；预期 = 流式成功、响应时点 slot 折算只入聚合 `costCredit`，无钱包 UPSERT。

### on × C（全配）

- [x] M8 on × C × 非流式 — 测试 `TestPrecheckWalletGatePlan2685`（`walletGate_overLimit_throws429CreditExceeded_withRejectedMetric` + `gateOrder_quotaGateBeforeWalletGate_d4`）+ `TestCreditQuotaUnitPlan2688`（credit 闸/记账三态）+ `TestQuotaWalletManager` + `TestCostEstimatePlan2685`；预期 = 双闸序（token→wallet）、429 credit-exceeded 同 wire 形态、`costCredit` 聚合 + 钱包 UPSERT、`nop.ai.gateway.cost.*` 指标在位。
- [x] M9 on × C × 流式 — 测试 `TestCostAwareStreamingChainE2E`（全配变体：流式 usage 终帧 `stream_options.include_usage` 捕获 → credit 折算 → 钱包结算）；预期 = 流式终帧记账闭环 + 超限流式 429 wire（mapper 流式 fallback 分支）；**precheck 钱包闸在流式请求入口生效断言（review M1）：流式请求超 limit 时于首字节前被 precheck checkCredit 拒 429 credit-exceeded（零上游触达），与 record 后路径分列两个用例**。
- [x] M10 quotaUnit=credit 计量面（全配纵切） — 测试 `TestCreditQuotaUnitPlan2688`（`resolveQuotaUnit_threeStates` / `creditGate_overLimit` / `creditInit_lazyFromCostCreditColumn` / `creditRecord_accumulatesOnlyCostCredit`）+ `TestUsageQuotaManager` 全绿；预期 = 虚拟 key credit 计量与 token 模式互不污染。

## Execution Plan

### Phase 1 — 矩阵执行与缺口补测

Status: completed（2026-12-27：B1 Fix 落地（record 内 computeCostCredit 调用点 enabled 守卫，局部 null——注释钉死三落点理由）；7 个依赖 record 入账用例显式 on 底座（plan 列 4 + 执行发现补 3：record_withPricing_writesCostCredit_handComputed / record_upsertIncrement_accumulatesCostCredit / record_mixedPricedAndUnpriced_keepsPriorCredit——首跑红被当场抓住）+ 各配 off 变体钉（record_costDisabled_pricingPresent_writesNullCostCredit_noWalletRows / creditRecord_costDisabled_writesNullCostCredit_noWalletRows）；TestUsageQuotaManager tearDown/TestClassCreditQuotaUnitPlan2688 tearDown 复位 enabled 缺省 off 防泄漏。缺口补测 TestCostAwareStreamingChainE2E 4/4（M5 on×A 无价格表 costCredit=null 无钱包 / M7 on×B 手算 2_000_000 只入聚合 / M9 leg1 全配钱包 day+month 结算 + leg2 precheck 钱包闸首字节前 429 insufficient_quota 零上游触达零记账）；坑：流式记账在 onStreamComplete（需先订阅消费流）+ 钱包入账挂在 UsageQuotaManager 而非 interceptor（两个消费面分列注入）。矩阵 M1-M10 全部 exit=0（job-262/267/268/269，测试名与日期记 daily log）。
Targets: `nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/failover/TestCostAwareStreamingChainE2E.java`（新增，若有更贴切既有流式 E2E 底座可复用其支撑设施 FailoverTestSupport/UsageQuotaChainE2E 的装配先例）

- Item Types: `Proof`（矩阵执行）+ `Feature`（唯一缺口补测，满足 rule #25 前提：on×流式三格无现成覆盖）

- [x] **Fix（review B1 + r2 Major 收敛）**：`record` 链路 enabled 守卫——**守卫落点钉死 = `UsageQuotaManager.record` 内 `computeCostCredit` 调用点（L203）**（off → 局部 null，后续 upsert 写 null、钱包入账自然跳过；不放 `CostCalculator` 内部——其另有审计拦截器调用方与 6 处直调单测在 off 底座断言非 null，放内部会同时打破两面；不放钱包入账点——否则 M1 costCredit=null 断言不成立）。**既有测试改写策略钉死**：全仓测试现无任何 `enabled=true` 设置（grep src/test 零命中），4 个依赖 record 入账的用例改为显式 on 底座（`assignConfigValue` 设 `nop.ai.gateway.cost.enabled=true`）保留原断言——`record_pricingHit_recordsWalletDayAndMonth`（C3 钱包接线唯一验证）、`record_walletNotWired_directPass`（C2 写列验证）、`TestCreditQuotaUnitPlan2688.creditGate_overLimit_throwsQuotaExceeded` 与 `creditRecord_accumulatesOnlyCostCredit`（C7 credit 闸/累加）——并各补 off 变体零回归钉（off + 有价格表 → costCredit=null + 钱包行不存在）；M8 on×C 证据力不受损
- [x] 裁定 M5-M7 缺口收敛为单一补测 `TestCostAwareStreamingChainE2E`（参数化三配置变体 A/B/C），复用 `FailoverTestSupport` 与 `TestUsageQuotaChainE2E` 的 H2 + IoC 装配先例，不新建大 e2e 框架
- [x] 编写补测（流式 usage 终帧 → credit 折算 → 钱包结算 → 超限 wire），三变体各含零回归/行为断言
- [x] 执行 M1-M10 全部矩阵格（ib-run test 聚焦运行），逐格勾选并记录 exit code；任何格红 = 停下排查，不静默跳过
- [x] 若执行中发现矩阵表预期与 live 行为不符：属 live defect 的进 Fix 处理或升级 coordinator，不降级 follow-up

Exit Criteria:

- [x] 矩阵 10 项（M1-M10）全部勾选，每格有 ib-run exit=0 证据（测试名 + 日期记入 daily log）
- [x] **端到端验证**（rule #22）：on×C×流式格（M9）从流式请求入口 → 双闸 → 选择 → 上游流 → usage 终帧 → credit 记账 → 钱包结算完整跑通
- [x] **接线验证**（rule #23）：`CostAwareSelectionStrategy`/钱包闸在流式链路运行时确实被调用（补测含改选/超限断言，非仅类型装配）
- [x] **无静默跳过**（rule #24）：补测对「无价格表」「无钱包」显式断言直通行为（assert 行为），非吞路径
- [x] `check --paths`（受影响测试文件）ib-run exit=0（ib-run test 聚焦编译/执行全绿）
- [x] owner-doc update required（record enabled 守卫为产品行为收敛到 design D10 既有承诺——owner doc 成本节 Phase 2 落「false = 全链直通」含 record 持久面）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 — docs-for-ai 回填与链接门禁

Status: completed（2026-12-27：owner doc「成本维度」节落地——SSOT 句式按既有先例（platform-dev design 不带路径链接，BOUNDARY 门禁合规）、总开关/三态/quotaUnit 双计量/429 wire/指标指引/管理页入口（含 NopAiQuotaWalletBizModel 校验语义 + nopAiPricingAdminBizModel bean 名）/三个 upgrade SQL 人工执行清单；源码锚点表补 3 行（PricingConfigHelper/CostCalculator、QuotaWalletManager、CostAwareSelectionStrategy/CostAwareHealthView）；source-anchors.md AIGW-013 顺延落位（组件路径 + 契约句 + 回归测试族全列）；INDEX.md AI 网关行扩写成本维度；check-doc-links --strict 退出 0（0 errors 维持）；grep 抽查 10 键名/SQL/类名全命中。onboarding 文档裁定 = no-change（agent 接入面 baseURL+token 对成本维度无感知，不硬加）。
Targets: `docs-for-ai/03-modules/nop-ai-gateway.md`、`docs-for-ai/INDEX.md`、`docs-for-ai/04-reference/source-anchors.md`

- Item Types: `Fix`（owner-doc drift：C1-C7 落地后 owner doc 无成本节）

- [x] owner doc 新增「成本维度（分时段计价 + 预算感知选路）」节：定位 = design 04 为权威（SSOT：写「配置键表/决策以 `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md` 为准」，不复制 D10 表）；最小使用要点 = 总开关 `nop.ai.gateway.cost.enabled` 缺省 false（false = 全链直通零回归）、三配置态语义（无价格表=透明直通 / 有价格表无钱包=价格排序生效 / 全配=双闸+钱包结算）、`quotaUnit=token|credit` 双计量、credit-exceeded 429 wire、指标族 `nop.ai.gateway.cost.*`（名称表链接 design D9，不复制）、管理页入口（钱包 CRUD/价格校验页，AMIS 路径以 plan 2688 落地面为准）
- [x] owner doc 成本节含部署迁移说明：三个 upgrade SQL（`upgrade-nop-ai-usage-cost-credit.sql` / `upgrade-nop-ai-quota-wallet.sql` / `upgrade-nop-ai-gateway-token-quota-unit.sql`）三方言路径 + 人工执行清单（升级部署必须执行，否则 credit 记账列/钱包表/quotaUnit 列缺失）
- [x] owner doc「源码锚点」表追加 cost 组件行（PricingConfigHelper / CostCalculator / QuotaWalletManager / CostAwareSelectionStrategy / CostAwareHealthView 实际路径）
- [x] `docs-for-ai/04-reference/source-anchors.md` 回填 `AIGW-013`（cost-aware 全链：路径 + 一行契约 + 回归测试族 + 契约见 owner doc 成本节），沿用现有行格式
- [x] `docs-for-ai/INDEX.md` 回填成本节路由行（现有 `| 描述 | 链接 |` 两列格式，AI 网关行下追加或扩写描述）
- [x] 核对 `docs-for-ai/03-modules/nop-ai-gateway-agent-onboarding.md` 是否需一句成本感知接入说明（如 agent 侧无感知则记录 no-change 裁定，不硬加）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出 0；历史断链（plan 2662/2676-2681 等 50 warnings，0 errors 现状）如实登记不修（baseline 棘轮：非本 roadmap 引入）

Exit Criteria:

- [x] owner doc 成本节存在且含 SSOT 链接、最小要点、错误 wire、指标指引、管理入口、三个 upgrade SQL 人工执行清单
- [x] INDEX.md 与 source-anchors.md 各含 cost-aware 回填行，格式与既有行一致
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出 0（输出 0 errors 记入 daily log）
- [x] 文档内容与 live repo 抽查一致（至少：配置键名、SQL 文件名、测试类名逐一 grep 命中）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 — 收官核对与顺手项裁定

Status: completed（2026-12-27：顺手项②注释落位 + TestCreditQuotaUnitPlan2688 重跑 5/5 exit=0；顺手项① ISS-0001 裁定落档（Deferred/Follow-up，不移动文件）；里程碑核对清单 C1-C8 evidence 写入 daily log（roadmap 状态块留 coordinator）；Record-note 评估 = 否定（无新 bug 根因、无 lesson 级新坑——坑记录已在 daily log，均非 invariant 级））。
Targets: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（核对结论产出；状态块写入由 coordinator 串行执行）

- Item Types: `Proof` + `Follow-up`（顺手项②）+ `Decision`（顺手项①裁定）

- [x] 顺手项②（Fix，一行）：`CostCalculator.quotaUnit` bogus 字段值回退 token 处的语义注释明示（非法值 → WARN + 回退 token 缺省，出处 plan 2688 Closure 已记录该行为）——注释级改动，不改行为；改后跑 `TestCreditQuotaUnitPlan2688` 确认零影响
- [x] 顺手项①裁定落档：`TestUsageQuotaChainE2E`（usage/ 目录 vs package failover）与 `TestCostAwareSelectionStrategyIoC`（根包 io.nop.ai.gateway）位置归位——裁定 = 只登记不改（文件移动破坏 git blame/history 引用，收益仅目录整洁；登记至 Non-Blocking Follow-ups）
- [x] ISS-0001 确认不在本 plan scope（fork 环境，独立 plan），在本 plan Follow-up 注明 successor 归属待 coordinator 派发
- [x] 里程碑核对：对照 roadmap「Work Item Status」逐条确认 C1-C7 `done` + 本 plan 关闭后 C8 具备 `done` 条件，产出核对清单（C1-C8 各自 closure evidence 路径）写入 daily log，供 coordinator 勾 C8 与里程碑
- [x] Record-note 评估（guide 收口步骤 10）：判定是否需要 bug 笔记 / lesson，结论（含否定）记入 daily log

Exit Criteria:

- [x] 顺手项②注释已落 + `TestCreditQuotaUnitPlan2688` 重跑 exit=0
- [x] 顺手项① ISS-0001 裁定分别落入 Deferred But Adjudicated / Follow-up / successor 注记，无 in-scope 项被静默降级
- [x] 里程碑核对清单完整（C1-C8 逐条 + evidence 指针）已写入 daily log
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

> 本 plan 关闭前逐条勾选。Phase 1 为测试面、Phase 2/3 为文档面，构建验证按受影响模块聚焦执行。

- [x] 矩阵 M1-M10 全部执行且 exit=0，逐格勾选无遗漏
- [x] 唯一缺口补测 `TestCostAwareStreamingChainE2E` 落地且三变体全绿
- [x] docs-for-ai 三文件回填完成且 `check-doc-links --strict` 退出 0
- [x] 历史断链登记为 baseline（0 errors 现状维持），未新引入断链
- [x] 里程碑达成条件核对完成并记录（C1-C8 全 done 条件）
- [x] 顺手项①② ISS-0001 均已裁定并落档，无静默降级
- [x] 独立子 agent closure audit 完成并写入 Closure Evidence（audit-c8-closure，APPROVED WITH CONDITIONS，条件已满足；矩阵格证据抽查 + 文档与 live repo 一致性抽查均 PASS）
- [x] **Anti-Hollow Check**：closure audit 验证 on×C×流式端到端链路真实连通（M9 leg1/leg2 断言为 DB 行值级与 requests 差值 0，非装配存在性——audit #2/#8）
- [x] ib-run check（受影响文件）exit=0（ib-run test 聚焦编译 exit=0，job-262/267-270）
- [x] ib-run test（受影响测试聚焦面）exit=0
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2689-cost-aware-c8-matrix-docs.md --strict` 退出 0（收口后复跑见 daily log）

## Deferred But Adjudicated

### 测试文件位置归位（TestUsageQuotaChainE2E / TestCostAwareSelectionStrategyIoC）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 文件移动破坏 git blame/history 引用（含各 plan Closure 段的测试名引用），收益仅目录整洁；测试语义与执行均不受影响
- Successor Required: `no`
- Successor Path: —（登记即裁定，不派生 plan）

## Non-Blocking Follow-ups

- ISS-0001（fork 环境）：独立 plan 承载，successor 归属由 coordinator 派发；不影响本 roadmap 任何契约
- 历史断链 plan 文件（2662/2676-2681 等 50 warnings）：baseline 棘轮登记，非本 roadmap 引入，修复不属本 plan
- 测试文件位置归位（见 Deferred But Adjudicated）

## Closure

Status Note: C8（矩阵回归 M1-M10 + B1 record 链 enabled 守卫 Fix + 流式缺口补测 + docs-for-ai 成本节/INDEX/source-anchors 回填 + quotaUnit 注释）全部落地并有 focused tests 证明；实现 commits（e78e1f62e8 / c9d8105f52）；独立 closure audit APPROVED WITH CONDITIONS（条件①②已满足）。roadmap C8 → done；里程碑「分时段计价 + 预算感知选路落地」达成。
Completed: 2026-12-27

Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c8-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-27，本仓库
- Evidence:
  - B1 Fix：PASS（L203-210 costEnabled 守卫 + 7 on 底座用例 setCostEnabled(true) + off 钉 L450/L192 断言 costCredit=null+钱包零行 + tearDown 复位——audit #1）
  - 补测：PASS（M5/M7/M9 断言具体值级：assertNull(costCredit)、EXPECTED_CREDIT=2_000_000、leg1 day+month 各 2M、leg2 429+零上游触达+usage 零行——audit #2）
  - 矩阵 M1-M10：格引用全存在 + 独立重跑核证（job-271 gateway 面 448 用例，矩阵核心类全不在 ISS-0001 族失败清单 = 绿）——audit #3
  - docs 回填：PASS（owner doc 成本节 SSOT 合规 diff 核读、AIGW-013、INDEX、check-doc-links --strict 0 errors）——audit #4
  - 全链 spot check：PASS（入口拦截器→双闸→策略→上游流→记账→钱包→指标链上 C1-C7 组件真实连通，E2E 为 DB 行值级断言）——audit #8
  - audit 条件①（daily log 回填）②（roadmap C8 planned 缺口修正）已满足；watch-only 2 项（AIGW-013 小乱序、ISS-0001 族重跑失败）
  - `check-plan-checklist.mjs --strict` 退出码 0（收口后复跑见 daily log）

Follow-up:

- <<见 Non-Blocking Follow-ups>>
