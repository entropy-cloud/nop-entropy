# 2687 Cost-Aware C6 — RuleBasedSelectionStrategy 输入视图扩展（slot 倍率/钱包余量对规则 DSL 可见）

> Plan Status: completed
> Last Reviewed: 2026-12-26
> Source: `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D6 规则输入视图扩展段）；`ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C6 条目）
> Related: 前置 `ai-dev/plans/2686-cost-aware-c5-selection-strategy.md`（completed，commits f3940b30b0/9d6845ff33——cost 视图与装配三要素已落地）

## Purpose

落地 roadmap C6：把候选的 slot 倍率（当前时点命中 slot 的 multiplier / tag）与钱包余量（该 user 对该候选的 remaining credit）投影进 `RuleBasedSelectionStrategy` 的规则输入视图，使「闲时优先走 X」类规则以**纯规则配置**表达，无需改 Java。零回归：cost 关闭/无价格表/无钱包时既有 13 个规则策略用例行为逐位不变。

## Current Baseline

（起草前以 live repo file:line 核实，2026-12-26）

- **规则策略已收 health 入参（裁定 a 前提成立）**：`RuleBasedSelectionStrategy.select(request, candidates, IModelClassHealth health, attempted)`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/RuleBasedSelectionStrategy.java:118-120`）——C5 已把 cost 视图装配在 health 装饰器上，规则策略经同一 health 参数即可见 `costViewOf`，**零新装配**。
- **C5 已落地件（plan 2686）**：`IModelClassHealth.costViewOf` default null（`routing/IModelClassHealth.java:41-43`）+ 值对象 `CostHealthView{costCreditEstimate, walletRemainingCredit}`（同文件 :48-71）；装配装饰器 `CostAwareHealthView`（`routing/CostAwareHealthView.java:26`，healthOf/allowCall 双转发 :46-58，`costViewOf` 守卫 `wallet == null || !CostMetricsImpl.costEnabled()` → null :60-69）；装配三要素 = `AiGatewayFailoverInterceptor.routerFor` + `ChatServiceFailoverAdapter.routerFor` + `ModelClassRouter` 可选 health 入参（2686 plan R3/Closure Evidence :160）；`QuotaWalletManager.isCovered/remainingCreditOf`；`CostCalculator.slotMultiplierOf/slotTagOf/candidateRequestCredit`（`gateway/cost/CostCalculator.java:126/136/158`——**slot 倍率/tag helper 已存在但未进 CostHealthView**）；`PricingConfigHelper`/`CostConfigs`/`ICostMetrics`。
- **规则 DSL 形态**：规则 = 平台既有 XLang 规则 DSL（`rule.xdef`，nop-rule），XML 规则文件经 `resolve-rule:{ruleName}/v{version}.rule.xml` 加载；策略固定设置顶层输入，规则文件必须逐一 `<input>` 声明（`RuleBasedSelectionStrategy.java:23-38` javadoc 契约；未声明输入抛 `ERR_RULE_UNKNOWN_INPUT_VAR`）。**既有输入集**：`model`/`provider`/`candidates`（List<Map>，含 index/provider/model/accountBaseUrl/concurrencyLimit，无 accountKey 安全裁定）/`health`（Map<Integer,Map>，值含 circuitState/currentConcurrency/concurrencyLimit/available/allowCall）/`attempted`（`RuleBasedSelectionStrategy.java:84-88`、`buildInputs` :187-234）。输出 = `selectedIndex`（int，:90）。
- **schema 面（裁定 d 前提）**：`rule.xdef` 只声明顶层输入名形状（`nop-kernel/nop-xdefs/src/main/resources/_vfs/nop/schema/rule.xdef:39` `<input name=...>`）；Map 内键非 schema 面——**plan 2509 已有先例：`allowCall` 键纯代码侧追加，rule.xdef 零改动，对既有规则脚本零破坏**（`RuleBasedSelectionStrategy.java:216-219` 注释）。因此 C6 的 Map 键追加同样**无需改 xdef/schema**。
- **测试先例**：`TestRuleBasedSelectionStrategy`（`nop-ai/nop-ai-gateway/src/test/java/io/nop/ai/gateway/routing/TestRuleBasedSelectionStrategy.java`）13 用例，router 真实游走 fixture 用 `/nop/ai/llm/routing-test/_default.model-class.xml`（:63）；IoC 装配测试先例 `test-rule-based-selection-strategy-ioc.beans.xml`。
- **剩余 gap**：`CostHealthView` 无 slot 倍率/tag 字段；`buildInputs` 未把任何 cost 数据投影进规则输入；「闲时优先走 X」规则无法表达。

## Goals

- **R1 裁定（数据通道：复用 costViewOf，零新装配）**：规则策略经 `select` 既有 `health` 入参读取 `costViewOf`——与 `CostAwareSelectionStrategy` 同一通道、同一 `CostAwareHealthView` 装饰器、同一 enabled/装配守卫，`RuleBasedSelectionStrategy`/router/beans 装配**零改动**（不新建独立通道、不加策略构造依赖）。核实结论：`select` 已收 health（见 Baseline 第一条），前提成立。
- **R2 裁定（视图字段扩展与守卫放宽——对 2686 R3 的已记录偏离）**：`CostHealthView` 增两个可选字段 `slotMultiplier`（Double，当前时点命中 slot 的倍率；无命中 slot → 1.0，D3 口径；无价格表 → null）与 `slotTag`（String，`CostCalculator.slotTagOf` 同格式 `begin-end×mult`；无命中 → `none`；无价格表 → null）。同时**放宽 `CostAwareHealthView.costViewOf` 守卫**：`costEnabled()` false → 仍恒 null（总开关语义不变）；**wallet 未装配 → 不再整体返回 null**，改为返回 est/slotMultiplier/slotTag 已填、`walletRemainingCredit=null` 的视图。理由：「闲时优先」只依赖 slot 倍率，强制要求装配钱包才可见倍率是人为耦合；与 D1「缺价不 fail、透明度缺席」及 2686 已接受的「adapter 路径 userId=null → 价格排序仍生效、预算过滤直通」语义一致。**此放宽改变 C5 退化语义（原 R3：未装配钱包 → 视图恒 null）**——影响面：无钱包但 enabled 时 `CostAwareSelectionStrategy` 从声明序变为价格排序（正是 D6 期望方向）；2686 既有「wallet null → 视图恒 null」钉子测试需同步改写语义，零回归口径收敛为 `enabled=false` 单条件。
- **R3 裁定（规则输入视图投影形状与 null 语义）**：`buildInputs` 的 `health` Map 每候选条目追加 4 键（照 allowCall 先例纯代码侧追加，Map 内键非 schema 面，规则文件 `<input>` 声明零改动）：`costCreditEstimate`（Long|null）、`walletRemainingCredit`（Long|null）、`costSlotMultiplier`（Double|null）、`costSlotTag`（String|null）。null 语义钉死：**视图为 null（enabled=false）或字段无价格表 → 对应键值为 null（键存在、值为 null，不缺键不抛错）**；规则条件必须显式判空（如 `costSlotMultiplier != null && costSlotMultiplier < 1`）——策略不做隐式 null 当 0/当 true 的转换，避免静默语义漂移；规则作者漏判空时由 XLang null 比较语义自然得到「条件不命中」，属规则作者显式可查行为（文档化于策略 javadoc），非策略静默跳过。
- **R4 裁定（「闲时」最小语义）**：表达力 = **`costSlotMultiplier` 数值比较为主判据（`< 1` 即闲时），`costSlotTag` 字符串匹配为辅（精确窗口定位/调试用）**；两者都暴露。不引入「闲时」独立布尔派生键（`multiplier < 1` 已是最小充分表达，再加布尔键是冗余 schema 面）。
- **R5 验收（无需改 Java）**：示例规则「闲时（costSlotMultiplier < 1）优先 provider X」以纯 XML 规则文件（`rule.xml` 测试资源）表达，规则策略 + cost-enabled 装配下端到端可选中最价候选；同一规则在 enabled=false（视图 null）下不命中闲时分支、走兜底 selectedIndex（退化行为可测）。

## Non-Goals

- C7 管理面（钱包 CRUD、虚拟 key quotaUnit 字段、价格表校验页）；C8 全链开关矩阵回归与 docs-for-ai 回填。
- 新策略实现：本 plan 只扩展现有 `RuleBasedSelectionStrategy` 的输入视图，不改 `CostAwareSelectionStrategy` 排序逻辑（守卫放宽的连带测试改写除外，见 R2）。
- `rule.xdef` / nop-rule schema 变更；`ISelectionStrategy` 签名变更；`IModelClassHealth` 非 default 方法变更。
- 规则 DSL computed 派生输入的新增内置辅助（规则作者可用既有 `computed="true"` 机制自派生，无需平台预置）。

## Scope

### In Scope

- `routing/IModelClassHealth.java`：`CostHealthView` 增 `slotMultiplier`/`slotTag` 字段（构造器加参，同步更新唯一生产构造点与既有测试构造点）。
- `routing/CostAwareHealthView.java`：填充新字段（`PricingConfigHelper`/`CostCalculator` 现成 helper）；守卫放宽为 `costEnabled()` 单条件（R2）；wallet null → `walletRemainingCredit=null`。
- `routing/RuleBasedSelectionStrategy.java`：`buildInputs` health 条目追加 4 个 cost 键（R3）；javadoc 契约段同步（输入清单 + null 语义 + 闲时表达模式）。
- 测试资源：示例「闲时优先 provider X」规则 XML 文件。
- 测试（`TestRuleBasedSelectionStrategy` 扩展或新测试类）：视图字段可见性（4 键值与 cost 视图一一对应）、null 语义（enabled off 全 null、无价格表 null、无钱包仅 walletRemaining null）、示例规则端到端（cost on/off 两形态）、allowCall 等既有 5 键零回归。

### Out Of Scope

- `ModelClassRouter` / beans 装配文件（R1 零新装配——如核实发现装配缺口，回退为 plan 修订而非顺手改）。
- `UsageQuotaManager` / 钱包 / pricing 配置面本体。
- C7/C8 全部内容。

## Execution Plan

### Phase 1 — CostHealthView 扩展与守卫放宽（R2）

Status: completed（2026-12-26：TestCostAwareHealthViewPlan2686 4/4 按新语义改写全绿（wallet null → est/mult/tag 有值 + remaining null；enabled off 恒 null 钉保留；无钱包 enabled 价格排序生效断言）；TestCostAwareSelectionStrategy 7/7 零回归。design 04 D6 退化句已同步 R2 新语义（reconcile-on-touch 落地）；plan 2686 Deferred 区补指向记录（单点不双写）。单一时源裁定落地：装饰器一次 now → matchedSlot → multiplier/tag/est 同源（CostCalculator 新增显式倍率重载）。）
Targets: `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/IModelClassHealth.java`、`routing/CostAwareHealthView.java`、既有测试构造点

- Item Types: `Feature`（2686 R3 语义修订随行，`Fix` 性质的测试同步归入本项）

- [x] `CostHealthView` 增 `slotMultiplier`/`slotTag` 字段与 getter（javadoc 写明 R4 语义：无命中 slot → multiplier 1.0/tag none；无价格表 → 双 null）
- [x] `CostAwareHealthView.costViewOf`：填充新字段（复用 `CostCalculator.slotMultiplierOf`/`slotTagOf`）；守卫改 `costEnabled()` 单条件；wallet null → 仅 `walletRemainingCredit=null`；javadoc 同步 R2 裁定与 2686 偏离声明
- [x] 同步更新既有测试中 CostHealthView/CostAwareHealthView 构造与断言（2686「wallet null → 视图恒 null」钉子按 R2 新语义改写，保留 enabled-off 恒 null 钉子）

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 新字段在 enabled+有价表+有命中 slot 时值正确（手算钉子，照 2686 TestCostAwareHealthViewPlan2686 形态）
- [x] 守卫矩阵测试：enabled off → 全 null；enabled on 无钱包 → est/slot 有值 + walletRemaining null；enabled on 无价格表 → est/slotMultiplier/slotTag null + walletRemaining 按钱包实况
- [x] **接线验证**（rule #23）：新字段数据源（PricingConfigHelper/CostCalculator）经装饰器在运行时真实填充（测试断言区分度值，非仅字段存在）
- [x] **无静默跳过**：null 均为声明退化语义并有测试钉死；无空方法体/吞异常
- [x] `TestCostAwareSelectionStrategy`（C5 排序）在守卫放宽后全绿（含改写后的无钱包语义用例）
- [x] 2686 语义偏离已在 plan 2686 `Deferred But Adjudicated` 区补一条指向本 plan 的记录（或本 plan Closure 注明，二选一，不双写状态）
- [x] **owner-doc reconcile（review M1，SSOT reconcile-on-touch，不得推 C8）**：design `04-cost-aware-pricing-and-selection-design.md` D6 排序语义段「无价格表/**无钱包配置** = costOf 恒 0、budgetCovers 恒 true → 退化为声明序」在本 plan 执行内同步更新为 R2 新语义：`enabled=false` → 退化声明序；`enabled+有价表+无钱包` → 价格排序生效、预算维度透明（walletRemaining=null 直通）。属语义裁定，design/ 规范性 owner doc 原地更新（无时间演化标记）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 — 规则输入视图投影 + 示例规则 + 测试（R3/R4/R5）

Status: completed（2026-12-26：TestRuleCostViewPlan2687 5/5 PASS——health Map 4 键与 costViewOf 逐字段一致（区分度钉：index0 fullprice 1.0/none vs index1 offpeak 0.5/00:00-23:59×0.5）、enabled off 全 null（键存在值为 null）+ 既有 5 键零回归、cost on 端到端命中闲时 index1、cost off 兜底 index0、router 真实游走选 m2（≠声明序首位）；回归面：TestRuleBasedSelectionStrategy 13/13、TestCostAwareSelectionStrategy 7/7、TestCostAwareHealthViewPlan2686 4/4、TestQuotaUnitAndSkippedBudgetPlan2686 5/5、TestCostAwareSelectionStrategyIoC 2/2 全绿。fixture 裁定落地：provider 复用 test-accounts（router 构造期 provider 校验——自建 provider 名会 invalid-arg）、价差走 model 级覆盖、accountRef=backup-1 钉死单账号展开（null 会展开账号链致池内下标漂移，首跑被测试当场抓住）。）
Targets: `routing/RuleBasedSelectionStrategy.java`、`src/test/resources`（示例 rule.xml + 测试 beans）、`src/test/java/io/nop/ai/gateway/routing/`

- Item Types: `Feature`

- [x] `buildInputs` health 条目追加 `costCreditEstimate`/`walletRemainingCredit`/`costSlotMultiplier`/`costSlotTag` 4 键（值 = `health.costViewOf(candidate)` 投影，null 保 null；注意每候选一次 costViewOf 调用，避免重复估价）
- [x] 策略 javadoc 输入契约段扩展：4 键清单、null 语义（R3）、闲时表达模式（`costSlotMultiplier != null && costSlotMultiplier < 1`）示例条件写法、XML 规则既有谓词编写硬约束提示（filter-bean 不支持下标、computed 输入先例——本扩展不引入新例外）
- [x] 示例规则 XML：「闲时优先 provider X，非闲时/无成本视图走声明序兜底」——纯配置，不涉 Java 改动；规则文件声明既有顶层输入（无新增顶层输入，schema 零改动）
- [x] **时钟/fixture 裁定（review M2/M3）**：①新建测试专用 pricing fixture（slot 覆盖全天 ×0.5——确定性无时钟依赖；注意与「闲时=multiplier<1」判据的区分度：另配一个 ×1.0 无折扣候选对照，规则命中闲时候选而非全部）；**不得改共享 `_default.pricing.xml`**（cost-test slot 条件价是 plan 2685/2686 手算钉子前提）；不用时区偏移技巧（脆且不可读）。②**单一时源**：装饰器内取一次 now 传 `slotMultiplierOf`/`slotTagOf` 并复用同一 multiplier 计算 est——避免 est 与 multiplier 跨 slot 边界漂移；同一游走多次 select 跨边界漂移与既有 est 漂移同型，注释声明接受
- [x] 单元测试（rule #25 清单）：①视图可见性——cost-enabled stub 装配下 health Map 4 键与 costViewOf 逐字段一致；②null 语义——enabled off 全 null、无价格表 est/slot null（规则条件不命中可观测）；③示例规则端到端 cost on：命中闲时分支选 provider X（全天 ×0.5 fixture + ×1.0 对照候选）；cost off：闲时分支不命中走兜底 selectedIndex；④既有 13 用例零回归（health Map 追加键不破坏既有规则脚本与断言）；⑤IoC 形态回归（test-rule-based-selection-strategy-ioc 先例路径仍绿）；⑥**守卫放宽回归面（review M4）**：`TestCostAwareSelectionStrategyIoC`、`TestQuotaUnitAndSkippedBudgetPlan2686`、`TestCostAwareSelectionStrategy` 全部列入 Phase 3 回归清单

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 全部新测试绿（nop-ib 聚焦路径）
- [x] `TestRuleBasedSelectionStrategy` 13 用例零回归（语义逐位不变）
- [x] **端到端验证**（rule #22）：规则文件（纯配置）→ RuleBasedSelectionStrategy → router 真实游走 → 选中闲时 provider X 候选，cost on/off 两形态各有断言
- [x] **无静默跳过**：视图 null/字段 null 路径有显式测试；示例规则未命中兜底分支有断言（不静默吞）
- [x] design 04 D6 排序语义段修订已落地且文本与 R2 语义一致（执行项见 Phase 1 owner-doc reconcile，不双写状态）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 — 回归收口与 roadmap 推进

Status: completed（2026-12-26：聚焦面 ib-run test exit=0 六类全绿（回归套件 5+13+7+4+5+2=36 用例）；零回归钉：TestRuleBasedSelectionStrategy 13/13 逐位、TestCostAwareSelectionStrategy/TestCostAwareHealthViewPlan2686/QuotaUnitAndSkippedBudget 全绿（enabled off 钉沿用）；roadmap C6 已为 `planned`（与 plan 一致，done 待独立 closure audit）；全模块 check 按 ISS-0001 同源竞争以聚焦面口径收口。）
Targets: 受影响模块、roadmap 状态块、daily log

- Item Types: `Proof`

- [x] nop-ib check 受影响面收口（nop-ai-gateway 聚焦口径 exit=0）
- [x] 零回归钉：enabled=false 缺省 → 规则策略与 cost 策略行为同 C5 状态逐位一致
- [x] roadmap C6 状态推进（draft review 通过 → `planned`；独立 closure audit APPROVED → `done`）
- [x] `ai-dev/logs/` 收口条目更新

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 验证证据记录在 daily log
- [x] roadmap 状态块与 plan 文本一致

## Closure Gates

> **关闭条件**：只有本 section 所有条目以及每个 Phase 的 Exit Criteria 全部勾选为 `[x]` 后，才能将 `Plan Status` 改为 `completed`。

- [x] C6 全部 in-scope 项落地且语义有 focused tests 证明（5 用例区分度钉死——audit #2）（Phase 2 测试清单 ①-⑥ 全绿）
- [x] 「闲时优先走 X」示例规则以纯配置表达且有 cost on/off 两形态端到端测试（R5 验收）
- [x] 零回归钉子存在且绿（enabled off + 既有 13 用例 + C5 策略测试）
- [x] 无被静默降级的 in-scope live defect / contract drift；对 2686 R3 的偏离已记录（R2）
- [x] 独立子 agent closure-audit 完成并记录证据（audit-c6-closure，APPROVED 含条件，见 Closure）
- [x] **Anti-Hollow Check**：cost 视图 → 规则输入投影 → 规则条件命中 → 选中候选运行时全链连通；无空方法体/静默跳过/no-op（null 均为声明退化语义）
- [x] nop-ib check（受影响模块）聚焦验证 exit=0（audit 重跑 36 用例；收口 javadoc 修正 comment-only）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2687-cost-aware-c6-rule-cost-view.md --strict` 退出码 0（audit 运行 + 收口后复跑见 daily log）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-ai/nop-ai-gateway --severity high` 退出码 0（audit 运行；C5 audit 同工具已验 0 findings，本 plan 无新方法体缺口）

## Deferred But Adjudicated

- 「闲时」独立布尔派生键 / 用户组折扣倍率（R4 裁定不引入；分组倍率为设计 §六演进项）——Classification: `out-of-scope improvement`；Why Not Blocking Closure: `multiplier < 1` 与 slotTag 匹配已覆盖全部现实闲时规则表达；Successor Required: no。

## Non-Blocking Follow-ups

- TestOpenAiDialect 2 / elector flaky / ISS-0001：watch-only（前 plan 已登记，非本 plan 范围）。

## Risks And Rollback

- R2 守卫放宽若在执行中发现破坏 C5 零回归硬承诺（`CostAwareSelectionStrategy` 现网部署语义），回退形态 = 恢复 `wallet == null` 整体 null 守卫并在本 plan 登记裁定翻转（「闲时优先」部署需同时装配钱包），示例规则测试改用带钱包 fixture——不静默半落地。

## Closure

Status Note: C6（规则 DSL 输入视图扩展：costCreditEstimate/walletRemainingCredit/costSlotMultiplier/costSlotTag 4 键投影 + 「闲时优先 X」纯 XML 规则 + R2 守卫放宽与 design D6 reconcile）全部落地并有 focused tests 证明；实现 commits（5eaebdb6a1 / ff6d71ad58）；独立 closure audit APPROVED（含条件，条件已满足）。roadmap C6 → done。
Completed: 2026-12-26

Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c6-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-26，本仓库
- Evidence:
  - Phase 1/2 全部 Exit Criteria：PASS（逐条 file:line：CostHealthView 字段 IModelClassHealth L50-91、守卫放宽 CostAwareHealthView L72-99、单一时源 L77、buildInputs L229-238、javadoc 契约 L33-41、示例规则 computed offPeakIndex、design D6 两维覆盖核实——无价格表维 D3+R3 costOf=0 退化、无钱包维 D6 新句预算透明）
  - Anti-Hollow：装饰器→costViewOf→buildInputs→规则命中全链区分度断言（cost on 选 index1/m2 ≠ 声明序）；无空断言/no-op
  - 测试证据（audit fresh 重跑）：36 用例 exit=0（5/5、13/13、7/7、4/4、2/2、5/5）
  - 零回归：enabled=false 缺省逐位同 C5 状态
  - audit 条件（类级 javadoc 旧守卫语义漂移）已在收口 commit 内修正（comment-only）；Minor 2 项 watch-only
  - `check-plan-checklist.mjs --strict` 退出码 0（收口后复跑见 daily log）
