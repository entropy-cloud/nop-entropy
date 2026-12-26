# 2688 Cost-Aware C7 — 管理面（钱包 CRUD + 余额查询页 + 虚拟 key quotaUnit + 价格表校验页 + allowCall 时序收敛）

> Plan Status: completed
> Last Reviewed: 2026-12-26
> Source: `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D4 fixed 起点管理面写入、D2/D10 quotaUnit、§3.7 进程内近似）
> Related: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C7）；前置 plan 2682-2687（C1-C6）done；承接 plan 2685 Deferred（fixed 写入语义）与 plan 2686 Deferred（allowCall 扫描期时序偏差，Successor Required: yes）

## Purpose

落地 roadmap C7 管理面：钱包 CRUD + 校验（fixed 行手工建、day/month 行系统折算）、per-user 余额查询页（AMIS）、`NopAiGatewayToken.quotaUnit` 字段及其 credit 计量执行分支、价格表只读校验页（复用 C1 load-time fail-fast，不重复实现校验）、2686 登记 的 allowCall 竞选时序收敛（Fix）。零回归：quotaUnit 缺省/非法、无钱包行、未启用场景行为与现状逐位一致。

## Current Baseline

（起草前以 live repo file:line 核实，2026-12-26）

- C3 生成面已齐：`NopAiQuotaWallet` 实体（`nop-ai/model/nop-ai.orm.xml` 唯一键 `(userId,periodType,periodStart)`）+ dao `_gen` entity/xmeta/api beans/crud api/i18n/web `_gen` view（`nop-ai/nop-ai-web/src/main/resources/_vfs/nop/ai/pages/NopAiQuotaWallet/_gen/_NopAiQuotaWallet.view.xml`）+ 手写保留层 view.xml 空覆盖（同目录，与 `_gen` 同构的空 grids/forms/pages 骨架）+ `NopAiQuotaWallet.lib.xjs` + service 侧保留层 xbiz（`nop-ai-service/src/main/resources/_vfs/nop/ai/model/NopAiQuotaWallet/NopAiQuotaWallet.xbiz`，空 `<actions/>`）。
- **BizModel 已生成**：`nop-ai/nop-ai-service/src/main/java/io/nop/ai/service/entity/NopAiQuotaWalletBizModel.java`（gen-crud-api 产物，@BizModel+CrudBizModel 空壳）——CRUD 后端入口已存在但无写入校验、无页面入口。管理入口缺口 = ① BizModel 无写入校验；② 余额查询页/价格表只读页缺失（**勘误（review Major-1）**：`main.page.yaml`/`picker.page.yaml` 已于 plan 2684 commit d225245c6c 随生成面落位，GenPage 形态与 UserAccount 一致——本 plan 仅核对可打开 + 按需扩展，不重建）。
- **写入校验先例**：`NopAiUserAccountBizModel.save`（同目录）覆写 `save(Map, IServiceContext)` 做类级绑定去重、抛 `NopException(NopAiErrors...)`——同一生成文件形态内含手写校验逻辑可存活（先例未被重生成冲掉），钱包 BizModel 加校验照此形态。
- 余额/闸数据源：`QuotaWalletManager`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/wallet/QuotaWalletManager.java`）：`periodStartOf`（L91-110，fixed 返回 null 不折算）、`recordCredit`（L117，UPSERT+内存 AtomicLong 键 `userId@periodType@periodStart`）、`creditUsedOf`（L143）、`creditLimitOf`（L206，fixed→null 直通）、`checkCredit`（L228，双周期 day+month）、`remainingCreditOf`（L269，双周期取紧）。**模块方向**：nop-ai-service 不依赖 nop-ai-gateway——余额查询 action 落 service BizModel 只能读 DB 行（内存计数在 gateway 进程内，无法跨模块读取）。
- 虚拟 key 现状：`NopAiGatewayToken` ORM（`nop-ai/model/nop-ai.orm.xml` L1479 起，列 propId 1-12，`quotaLimit` propId=6 comment「null=不限」）；`NopAiGatewayTokenInputBean.quotaLimit`（`nop-ai-api/.../beans/NopAiGatewayTokenInputBean.java` L85-96 先例）；`GatewayTokenIdentity`（`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/auth/GatewayTokenIdentity.java`，字段 userId/roles/expireTime/scope/quotaLimit/tokenHash，D1b 加性构造重载先例）；`VirtualKeyTokenResolver.resolve`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/auth/VirtualKeyTokenResolver.java` L69-92 查表构造 identity）；JWT resolver 无表行 → 扩展字段恒 null。
- 配额执行现状：`UsageQuotaManager.checkQuota`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/usage/UsageQuotaManager.java` L134-160 纯 token 闸：quotaLimit=token 上限、窗口键 `tokenHash@windowStart`、`initWindowUsage` 惰性 init 自聚合表 **totalTokens** 求和）；`record`（L168-226：costCredit=CostCalculator.computeCostCredit 折算，wallet day/month 双写，**窗口累加 totalTokens** L223-226）。
- quotaUnit 键面现状（2686 R2）：`CostCalculator.quotaUnit()`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/cost/CostCalculator.java` L256-270）读全局键 `nop.ai.gateway.cost.quota-unit`，值 `credit` 时 WARN「credit-quota-window-not-in-c5, fallthrough=token-gate (C7)」返回 credit 但无执行分支——**本 plan 承接该 WARN 声明的 C7 语义**。
- C1 价格校验现状：`PricingConfigHelper`（`nop-ai/nop-ai-core/src/main/java/io/nop/ai/core/service/PricingConfigHelper.java`）加载时全量校验 fail-fast（L285 类注释、L301、L331/340/346 `ERR_AI_PRICING_INVALID_SLOT`、L366 `ERR_AI_PRICING_SLOT_OVERLAP`）——重叠 slot / 负倍率 / HH:mm 不可解析均在加载期抛 `NopAiCoreException`，**校验逻辑已存在且单测覆盖，管理页不重复实现**。
- allowCall 时序偏差（2686 audit Major-1 登记）：`CostAwareSelectionStrategy.select`（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/CostAwareSelectionStrategy.java` L82-85）在逐候选扫描期调用权威 `health.allowCall`（CandidateHealthProvider 契约 = 「选中后、返回前唯一调用点」，plan 2509 裁定⑦(b)）——竞选失败者亦迁移 OPEN→HALF_OPEN 并占 probe 槽。对照 `DefaultSelectionStrategy`（L47-56）：allowCall 按声明序逐个调用、false 则跳过取下一个——其调用形态即平台基准语义。
- ORM 加列先例（C2）：`upgrade-nop-ai-usage-cost-credit.sql` 三方言（`nop-ai/deploy/sql/{mysql,oracle,postgresql}/`）；生成面重生成 + propId 续号 + `_create_nop-ai.sql` diff 防漂移（plan 2683/2684 已走通）。
- AMIS 页先例：`NopAiUserAccount`（view.xml 空覆盖 + `main.page.yaml` + `picker.page.yaml` + lib.xjs）；`NopAiQuotaWallet` 页目录 view.xml/lib.xjs/main.page.yaml/picker.page.yaml 均已存在（2684 产物）。

## Goals

- **R1 裁定（钱包 CRUD 写入校验：只允许 fixed 行手工建，day/month 行由记账 UPSERT 自动生成）**：`NopAiQuotaWalletBizModel` 覆写 save/update 加校验：① 新建行 `periodType` 必须 = `fixed`（day/month 行由 `recordCredit` UPSERT 自动生成，手工建的 periodStart 无法保证与系统折算一致，错位行会导致记账/闸永久失配）——手工建 day/month → 显式抛错（新错误码，如 `nop.err.ai.wallet.manual-period-row-rejected`，英文描述）；② 修改允许改 `creditLimit`（day/month 行的唯一合法管理动作 = 给系统生成的行设上限）与 fixed 行的 `creditLimit`；**`periodStart` 一经创建不可变更**（变更 = 唯一键漂移 + 历史账错位）→ 修改请求携带不同 periodStart 显式拒绝；**`periodType` 一经创建同样不可变更（review Major-2）**——update 通道改 fixed→day 会与记账 UPSERT 键冲突/错账，update 携带 periodType 变更显式拒绝（同新错误码或复用）；③ fixed 行 `periodStart` 必须 `yyyy-MM-dd` 可解析（与 `PERIOD_FORMAT` 同口径）；④ `periodType` 值域 day/month/fixed 校验（非法定义显式拒绝）。creditUsed 不经管理面直写（记账唯一出口 = recordCredit，防内存计数与 DB 分叉放大）——update 携带 creditUsed 变更时显式拒绝并提示走运维路径。
- **R2 裁定（余额查询口径：以 DB 行为准，标注「进程内近似」）**：余额查询为 service 侧 BizModel 自定义 biz action（如 `queryBalance(userId)`）：按 userId 查全部钱包行，逐行输出 `periodType/periodStart/creditLimit/creditUsed/remaining(limit-used, limit null=不限)`；返回结构带声明字段说明「used 为 DB 落库值，进程内内存计数可能领先（§3.7 重启窗口近似），以 DB 行为准」。**不注入 QuotaWalletManager**（nop-ai-service 不依赖 nop-ai-gateway，反向依赖禁止；内存近似的实时视图属 gateway 侧演进，不在本 plan）。AMIS 余额查询页展示该 action 结果（按 userId 查询的独立 page，照 UserAccount main.page.yaml 形态新增）。
- **R3 裁定（quotaUnit 字段 + credit 计量分支：本 plan 实现，不只落字段）**：2685 R2 明言「credit 窗口执行属 C7」，2686 R2 WARN 亦指向 C7——只落字段不接线会让全局/字段 credit 配置继续静默 fallthrough，违背「无静默跳过」。最小语义（零回归优先）：
  - ORM 加列 `quota_unit`（VARCHAR，nullable，值域 token/credit，null = 回退全局键；propId=13 续号，comment 写裁定）+ 全生成面重生成 + 三方言 upgrade 脚本（照 C2 加列先例）。
  - `GatewayTokenIdentity` 加性扩展：新字段 `quotaUnit`（null 缺省）+ getter + 全参构造重载（D1b tokenHash 先例同型）；`VirtualKeyTokenResolver` 填充实体列值；JWT resolver → null。加性 SPI 变更属跨模块公共面 plan-first：owner 依据 = design 04 D2/D10 + 本 plan；回归面列全（两个 resolver 实现 + 既有测试构造器，旧构造器保留编译兼容）。
  - `checkQuota` credit 分支：identity.quotaUnit（**解析序：字段非 null 以字段为准 → null 回退全局键 `CostCalculator.quotaUnit()`**）= credit 时，同一 `windowUsage` 计数器（键 `tokenHash@windowStart`）判 `quotaLimit`（credit 模式下 quotaLimit 语义 = credit 上限，写进实体 comment 与 javadoc）；惰性 init 改按聚合表 `costCredit` 列求和（null 按 0）——token 模式 init 路径不变。
  - `record` 累加口径：credit 模式窗口计数累加 `costCredit`；**costCredit null（无价格表/折算失败）按 0 记**——与 D8「usage 缺失按 0 记」fail-open 口径一致，不退回 totalTokens（token 数与 credit 数不可比，混单位累加会腐蚀窗口判定；显式注释声明近似方向 = 漏拒不误拒）。窗口计数器单位按 key 隔离（每 key 单一 quotaUnit）；运行中改 key 的 quotaUnit 导致窗口内单位漂移接受为已知近似（注释声明，建议改后跨窗口生效）；**反向切换（credit→token）init 自 totalTokens 不含 credit 段而内存值是 credit 累计——方向不变近似，javadoc 声明（review Minor-4）**；聚合行 token 列与 credit 列语义独立分列累加，credit 模式下 token 列继续累加仅作观测（review Minor-5，注释钉死防误读）。
  - `CostCalculator.quotaUnit()` 的 C5 WARN 移除/改写（credit 现已真实执行，不再 fallthrough）；quotaUnit=token / null / 非法 → 既有 token 闸逐位不变。
- **R4 裁定（价格表校验页 = 只读浏览 + 加载/校验错误可见，不重复实现校验）**：C1 已 load-time fail-fast（`ERR_AI_PRICING_INVALID_SLOT`/`SLOT_OVERLAP`），管理页形态 = service 侧只读 biz action 调 `PricingConfigHelper` 加载入口返回已解析价目表（provider/model/单价/slot 表）；加载抛 `NopAiCoreException` → action 捕获并返回结构化错误信息（错误码 + message）供 AMIS 只读页展示，不 crash、不再实现第二套校验逻辑。
- **R5 裁定（allowCall 时序收敛纳入本 plan，Fix，不另开 plan）**：改动面 = `CostAwareSelectionStrategy.select` 单方法重排 + 既有测试改写，无跨模块面；另开独立 plan 的流程开销大于收益，且 2686 Deferred 已登记「C7 或独立 plan」。语义：扫描期只做 attempted 跳过 + 静态健康过滤（`healthOf` 视图的 isConcurrencySaturated/isAvailable+isAllowCall 投影）+ 预算过滤，pool 按 costOf 排序（tie-break 声明序）后**按成本序逐个调 `allowCall`，首个通过者为 winner**；allowCall=false → 取次优（照 `DefaultSelectionStrategy` L47-56 语义在成本序上的镜像）；全部被拒 → null（调用方 `ERR_AI_MODEL_CLASS_SATURATED` fail-loud 不变）——probe 槽只被「将真正被选中的候选」占用，2686 偏差消除。
- fixed 周期的消费入账与闸拦截语义不在本 plan（见 Deferred But Adjudicated D-1：fixed 行「用完即止」的活跃行判定规则需设计补充，零回归优先不臆造）。

## Non-Goals

- C8：全链开关矩阵回归、docs-for-ai/INDEX/source-anchors 回填、owner doc `nop-ai-gateway.md` 成本节（本 plan 只做 C7 聚焦回归）。
- fixed 行消费入账折算与 fixed 闸拦截（D-1 deferred）；预算预留两阶段（设计 §六）；价格表推送面/编辑页（只读裁定 R4）。
- 内存计数的 gateway 侧实时余额视图 API（R2 裁定不跨模块）；钱包行 creditUsed 运维修正工具。
- `ISelectionStrategy`/`IModelClassHealth` 签名变更；`DefaultSelectionStrategy`/`RuleBasedSelectionStrategy` 行为修改。

## Scope

### In Scope

- `nop-ai/model/nop-ai.orm.xml`：`NopAiGatewayToken` 加列 `quotaUnit`（plan-first 保护域，本 plan + 迁移说明为 owner 依据）+ `NopAiQuotaWallet` 无结构变更（仅 comment 校对）。
- 生成面重生成（gen-orm/gen-meta/gen-crud-api/gen-i18n/gen-page）+ 三方言 `upgrade-nop-ai-gateway-token-quota-unit.sql` + `_create_nop-ai.sql` diff 防漂移。
- `GatewayTokenIdentity`（nop-gateway）加性 quotaUnit 字段；`VirtualKeyTokenResolver` 填充。
- nop-ai-gateway：`UsageQuotaManager.checkQuota` credit 分支 + `record` credit 累加 + credit 模式 init 自 costCredit 列；`CostCalculator.quotaUnit()` WARN 语义更新；`routing/CostAwareSelectionStrategy` allowCall 时序重排。
- nop-ai-service：`NopAiQuotaWalletBizModel` 写入校验（R1）+ 余额查询 biz action（R2）；价格表只读 biz action（R4）；相应错误码。
- nop-ai-web：`nop-ai/nop-ai-web/src/main/resources/_vfs/nop/ai/pages/NopAiQuotaWallet/main.page.yaml`（CRUD 页入口）+ 余额查询页 + 价格表只读校验页（AMIS，照 UserAccount 先例形态）。
- 测试：R1 校验矩阵、R2 action 输出、R3 credit 闸/init/累加/解析序/零回归钉、R4 错误可见、R5 排序重排与 probe 槽语义、接线与端到端。

### Out Of Scope

- C8 全部内容；C1-C6 既有语义重构；`nop-gateway` 非 identity 相关改动；fixed 入账/闸语义（D-1）。

## Execution Plan

### Phase 1 — ORM 加列 quotaUnit 与生成面

Status: planned
Targets: `nop-ai/model/nop-ai.orm.xml`、nop-ai-dao/api/meta/web 生成面、`nop-ai/deploy/sql/*/`

- Item Types: `Feature`

- [x] `NopAiGatewayToken` 加列 `quota_unit`（name=quotaUnit，VARCHAR precision=16，nullable，propId=13 续号；comment：「quotaUnit=credit 时 quotaLimit 语义 = credit 上限（plan 2688 R3）；null/缺省 = token；值域 token/credit」）
- [x] Maven postcompile 重生成全部面（照 plan 2684 Phase 1 先例与 AGENTS mvn 例外裁定，理由入 daily log）；`_create_nop-ai.sql` diff 防无关漂移；三方言 `upgrade-nop-ai-gateway-token-quota-unit.sql` 增量脚本（部署侧人工执行，说明入 daily log）
- [x] 生成面完整性核对：api beans（`NopAiGatewayTokenInputBean/OutputBean` 含 quotaUnit，照 quotaLimit L85-96 先例）、xmeta、web view、i18n 条目

Exit Criteria:

- [x] 实体 + `_gen` + api beans + xmeta + i18n 全部含 quotaUnit 且 propId 与 orm.xml 一致
- [x] 三方言增量脚本语法正确；既有列零变更（diff 仅含新列）
- [x] nop-ai-dao/api 既有测试零回归（nop-ib 聚焦路径）
- [x] No owner-doc update required（C8 统一回填；迁移说明在 daily log）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 — quotaUnit 语义接线（identity 扩展 + checkQuota credit 分支 + record 累加）

Status: completed（2026-12-26：聚焦面 ib-run test exit=0——TestCreditQuotaUnitPlan2688 4/4（解析序三态/credit 闸 429 wire 不变/init 自 costCredit（token 列 9.9M 未误读）/credit 累加仅 costCredit null 按 0 + 同窗 token 判定独立）、TestUsageQuotaManager 28/28 零回归、TestQuotaUnitAndSkippedBudgetPlan2686 5/5。SPI 回归面：GatewayTokenIdentity 7 参重载（6 参旧构造保留编译兼容），VirtualKeyTokenResolver 填充列值，JWT 形态 null；消费点 UserPrincipalLogInterceptor instanceof 不构造无影响。costCredit null WARN 按窗口键去重节流（review Major-3）。resolveQuotaUnit 字段值域归一（非法回退 token 走全局 quotaUnit() 同构 WARN）——首跑「bogus 原样返回」被解析序测试当场抓住修正。）
Targets: `nop-gateway/.../GatewayTokenIdentity.java`、`nop-ai-gateway/auth/`、`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/usage/UsageQuotaManager.java`、`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/cost/CostCalculator.java`

- Item Types: `Feature`

- [x] `GatewayTokenIdentity` 加性扩展（R3）：`quotaUnit` 字段 + getter + 全参构造重载（旧构造器保留、缺省 null）；javadoc 写解析序（字段 > 全局键 > token）与 credit 模式 quotaLimit 语义；两个 resolver + 既有测试构造调用方同步（机械改动）
- [x] `VirtualKeyTokenResolver.resolve` 填充 `entity.getQuotaUnit()`；JWT resolver 形态恒 null
- [x] `UsageQuotaManager.checkQuota` credit 分支（R3）：unit 解析单点函数（字段非 null 以字段为准 → 全局键 `CostCalculator.quotaUnit()` → token）；credit 时判同一 windowUsage 计数器 vs `quotaLimit`（credit 上限）；token/null/非法路径逐位不变
- [x] credit 模式 `initWindowUsage` 按聚合表 `costCredit` 列求和（null 按 0）；token 模式 totalTokens 求和不变
- [x] `record` 累加口径（R3）：credit 模式累加 `costCredit`（null 按 0 记，fail-open 注释声明；不退回 totalTokens）；**credit 模式且 costCredit==null 时 WARN（review Major-3：credit 上限静默失效需运行时可观测——WARN 每窗口/每 tokenHash 去重或节流，避免刷屏，口径注释）**；token 模式不变
- [x] `CostCalculator.quotaUnit()` WARN 更新（credit 不再 fallthrough；非法值回退 token 保留）+ 值域归一（与字段值域共用判定函数或互指注释防漂移）
- [x] 测试：credit 闸（超限 429 quota-exceeded wire 不变）、credit init 自 costCredit、credit record 累加（costCredit null 按 0 + **WARN 可观测断言**）、解析序三态（字段 credit / 字段 null+全局 credit / 全 token）、非法值回退、零回归钉（token 模式全链与现状逐位一致——既有 TestUsageQuotaManager 全绿不改语义）

Exit Criteria:

- [x] 全部新测试绿（nop-ib 聚焦路径）
- [x] 零回归钉子存在且绿（quotaUnit 缺省/非法/token 场景 checkQuota/record 行为与 C6 状态逐位一致；quota-exceeded wire 行为不变）
- [x] **接线验证**：identity.quotaUnit 从 ORM 列 → resolver → checkQuota/record 运行时全链断言（rule #23）；credit 配置真实触发 credit 判定（非键面存在性）
- [x] **无静默跳过**：costCredit null 按 0 记为声明的 fail-open 近似（注释+测试钉），非 placeholder；非quotaUnit 值显式回退有钉子
- [x] 跨模块 SPI 扩展回归面核对：GatewayTokenIdentity 全部构造调用方（main 2 处 + 测试 14 处，含 nop-gateway `AiAuthGatewayInterceptorChainTest`）编译通过且既有测试绿；消费点 `nop-demo/nop-spring-gateway/UserPrincipalLogInterceptor`（instanceof 不构造）核对无影响（review Minor-7）
- [x] No owner-doc update required（C8 统一回填；design 04 D2 语义与本实现一致，无需改）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 — 钱包管理面（CRUD 校验 + AMIS 页 + 余额查询）

Status: completed（2026-12-27：TestNopAiQuotaWalletAdminPlan2688 8/8 + NopAiWebPagesTest 2/2（含 testQuotaWalletPagesLoadable 显式钉）exit=0。R1 五码分明（manual-period-row / period-immutable / period-start-invalid / period-type-invalid / credit-used-not-writable，ARG_FIELD_NAME 承载字段名）；creditUsed 直写拒绝口径 = 新建任意非 null 值拒绝 + update 仅拒绝真实变更（表单回显同值放行），新建缺省 0 由管理面补（ORM mandatory）；queryBalance 返回 userId/items/total/note（note 声明 DB 权威、进程内近似）。勘误记录：biz save = create 主键 seq 生成（数据 map id 不生效）——测试以返回实体 id 承接；ormTemplate.runInSession 在容器已有 open session 时不收口 flush，须 runInNewSession。main/picker 页 2684 产物核对可装载（GenPage 原样），lib.xjs 无需扩展（保留现状声明）。
Targets: `nop-ai-service/.../entity/NopAiQuotaWalletBizModel.java`、`nop-ai-web/.../pages/NopAiQuotaWallet/`、错误码

- Item Types: `Feature`

- [x] 错误码：钱包写入校验新码（R1①/②/③/④ 分明可辨，英文描述，照 `NopAiErrors` 形态）
- [x] `NopAiQuotaWalletBizModel` 覆写 save/update 校验（R1 全部四条 + creditUsed 不可直写；`NopAiUserAccountBizModel.save` 先例形态）
- [x] 核对既有 `main.page.yaml`/`picker.page.yaml`（2684 已落位）可打开、CRUD 流程可用；lib.xjs 按需扩展（无需求则保留现状并声明）——不重建既有文件
- [x] 余额查询 biz action（R2）：`queryBalance(userId)` 输出逐行 periodType/periodStart/creditLimit/creditUsed/remaining + 「进程内近似，以 DB 行为准」口径说明；AMIS 余额查询页（按 userId 查询，只读）
- [x] 测试：校验矩阵（fixed 建行通过/periodStart 非法拒绝、day/month 手工建拒绝、periodStart 变更拒绝、**periodType 变更拒绝（fixed→day update）**、creditUsed 直写拒绝、creditLimit 合法修改通过）、action 输出结构（limit null=不限、remaining 计算）、CRUD 页 GenPage 装配（照既有 web 页测试形态；无先例则以 VFS 资源存在性 + view 编译断言）

Exit Criteria:

- [x] 全部新测试绿（nop-ib 聚焦路径）
- [x] **端到端验证**：管理面入口 → AMIS 页（VFS view/main.page 装配）→ BizModel CRUD → DB 行落库全链（rule #22——至少以 VFS 资源 + biz action 调用测试打通入口点到输出）
- [x] **无静默跳过**：校验拒绝路径全部显式抛错（有测试逐条钉死），无静默覆盖
- [x] day/month 行由记账 UPSERT 生成、管理面只补 creditLimit 的闭环语义有测试（先 recordCredit 生成行 → 再 update creditLimit 成功）
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 条目已更新

### Phase 4 — 价格表只读校验页

Status: completed（2026-12-27：TestAiPricingAdminPlan2688 5/5 exit=0——合法表输出（provider 缺省 + model 覆盖 + slot 透传）、重叠/负倍率 → C1 错误结构化（nop.err.ai.pricing-slot-overlap / pricing-invalid-slot 原样可见，error/errorCode/description/params——getMessage 被捕获改用结构化诊断字段规避 no-log-getmessage 门禁）、无定价表 total=0 合法空态、bean 真实 IoC 容器解析（test beans 同型注册）。接线验证：action 真调 PricingConfigHelper.loadValidatedPricing()（新增公共加载入口，与 resolvePricing 同源守卫，不重复实现校验）；TestPricingConfigHelper 14/14 + TestAiPricingConfigLoad 2/2 零回归；AMIS AiPricingAdmin/main.page.yaml（错误展示区 + 价目表）经 NopAiWebPagesTest 全页装载校验通过。check --paths 全量保守重建超 40min 时间盒，取消后走 compile --paths 聚焦编译 + 聚焦测试收口（nop-credential-service 既有失败与本改动无关，未触碰）。
Targets: nop-ai-service 只读 biz action、`nop-ai-web` 新只读页

- Item Types: `Feature`

- [x] 只读 biz action（R4）：返回已解析价目表（provider/model/inputPrice/outputPrice/priceUnit/slot 表）或结构化校验错误（错误码 + message，来自 `NopAiCoreException`，不重复实现校验）
- [x] AMIS 只读页：价目表浏览 + 校验错误展示区
- [x] 测试：合法配置 → 表数据输出；非法 slot fixture（重叠/负倍率，照 `TestAiPricingConfigLoad`）→ 错误结构返回不 crash

Exit Criteria:

- [x] 全部新测试绿（nop-ib 聚焦路径）
- [x] **接线验证**：action 真实调用 `PricingConfigHelper` 加载入口（非复刻解析）；非法配置时 C1 fail-fast 错误原样可见
- [x] **无静默跳过**：加载异常显式转为结构化错误返回，不吞不降级为空表
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 条目已更新

### Phase 5 — allowCall 竞选时序收敛（2686 Deferred 承接）

Status: completed（2026-12-27：select 重排为「扫描期 attempted/静态健康/预算过滤（零权威调用）→ pool costOf 稳定排序（tie-break 声明序）→ 成本序逐个权威 allowCall、首个通过 = winner、false 取次优、全拒 null」；类 javadoc 重写 + 2686 偏差注释移除。TestCostAwareSelectionStrategy 7 既有用例零改写全绿（语义兼容：成本序 winner 与旧 minBy 等价）+ 新增 3 用例——CountingHealth 权威调用序断言「仅 winner 一次调用 / false 次优 / 全拒 null」（2686 audit Major-1 probe 槽偏差消除的直接证据：竞选失败者零 allowCall 调用即零迁移零槽占用）；allowCall false 剔除不计 skipped-budget（健康面 ≠ 预算面）钉死。回归：TestCostAwareSelectionStrategyIoC 2 + TestQuotaUnitAndSkippedBudgetPlan2686 5 + TestSelectionAllowCallRecheck_C7_005 5 + TestDefaultSelectionStrategy 7 + TestRuleBasedSelectionStrategy 13 + TestModelClassRouter 12 + TestRuleCostViewPlan2687 5 全绿 exit=0。）
Targets: `nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/routing/CostAwareSelectionStrategy.java`

- Item Types: `Fix`

- [x] 重排（R5）：扫描期只做 attempted/静态健康/预算过滤 → pool 按 costOf 排序（tie-break 声明序）→ 按成本序逐个调 `allowCall`、首个通过者为 winner、false 取次优、全拒返回 null；probe 槽仅被 winner 占用（2686 偏差消除）；类注释与 2686 Deferred 区指向同步
- [x] 测试改写与新增：成本序 winner 唯一 allowCall 调用断言（调用计数）、allowCall=false → 次优候选、全拒 → null、既有 2686 测试按新语义改写（allowCall 迁移转发钉子 ManualClock 形态保留）

Exit Criteria:

- [x] 全部新/改测试绿（nop-ib 聚焦路径）；`TestCostAwareSelectionStrategy（+`TestCostAwareSelectionStrategyIoC` 零回归，review Minor-6）`/`TestRuleBasedSelectionStrategy`/`TestModelClassRouter` 零回归
- [x] probe 槽语义验证：竞选失败者不再触发 allowCall（状态迁移/槽占用断言）——2686 audit Major-1 偏差消除的直接证据
- [x] **无静默跳过**：pool 空与全拒路径返回 null 由调用方 fail-loud（测试钉死）
- [x] No owner-doc update required（C8 统一回填；2686 plan Deferred 区补指向记录，单点不双写状态——本轮实现注释已在类 javadoc 写明 2688 Phase 5 收敛，2686 Deferred 区指向留 Phase 6/closure 统一补）
- [x] `ai-dev/logs/` 条目已更新

### Phase 6 — 回归收口与 roadmap 推进

Status: completed（2026-12-27：聚焦面收口 exit=0——TestUsageQuotaManager 28/28（token 缺省零回归总钉）、TestCreditQuotaUnitPlan2688 4/4、TestPrecheckWalletGatePlan2685 5/5、TestQuotaErrorWirePlan2675 4/4（wire 零回归）、TestUsageQuotaChainE2E 3/3（failover 包，FQCN 勘误）+ Phase 5 回归 59 用例 + Phase 3/4 面全部既有绿。全模块宽 check 按 ISS-0001 同源竞争以聚焦口径收口（宽 check job-236 保守重建 >40min 时间盒取消——nop-credential-service 既有失败与本改动无关，聚焦面全部绿）。roadmap C7 = planned（done 待 coordinator 安排独立 closure audit）。2686 plan Deferred 区补承接指向记录（commit 7805859198）。坑记录：TestUsageQuotaChainE2E 实际包 io.nop.ai.gateway.failover（文件路径与包名不一致）。
Targets: 受影响模块、roadmap 状态块、daily log

- Item Types: `Proof`

- [x] nop-ib check 受影响面收口（nop-gateway/nop-ai-api/dao/meta/web/service/gateway/core 聚焦面；全模块面按 ISS-0001 聚焦口径裁定）
- [x] 零回归总钉：quotaUnit 缺省 + 无钱包行 + enabled=false 场景全链行为与 C6 状态逐位一致（registry 无 cost meter、token 闸不变、CRUD 页缺省不可见变化）
- [x] roadmap C7 状态推进（draft review 通过 → `planned`；独立 closure audit APPROVED → `done`）
- [x] `ai-dev/logs/` 收口条目更新

Exit Criteria:

- [x] 验证证据记录在 daily log
- [x] roadmap 状态块与 plan 文本一致

## Closure Gates

- [x] C7 全部 in-scope 项落地且语义有 focused tests 证明（R1-R5 各有直接测试——audit #1-#6 逐条 PASS）
- [x] 零回归钉子存在且绿（token 缺省 28/28 逐位、quota-exceeded wire 4/4、enabled off/无钱包/缺表直通钉在——audit #3/#9）
- [x] 无被静默降级的 in-scope live defect / contract drift（2686 allowCall 偏差以 Fix 落地非 follow-up；audit Minor 2 项 watch-only 登记）
- [x] ORM plan-first 证据齐备（加列 owner 依据 = 本 plan + daily log 迁移说明 + dao/api/web 生成面测试）
- [x] 独立子 agent closure audit 完成并记录证据（audit-c7-closure，APPROVED 无条件，0 Blocker/0 Major）
- [x] **Anti-Hollow Check**：管理页入口 → biz action → DB 全链连通（拒后 DB 行数=0、remaining=880 具体值断言）；credit 配置 → checkQuota credit 判定真实执行（300>=300 拒手算一致）；无空方法/no-op（audit #8）
- [x] nop-ib check（受影响模块）聚焦验证 exit=0（audit 独立重跑 10 类全绿，audit #9）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2688-cost-aware-c7-admin-plane.md --strict` 退出码 0（audit 运行 + 收口后复跑见 daily log）

## Deferred But Adjudicated

### fixed 行消费入账与 fixed 闸拦截

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: fixed 行「用完即止」需要「当前活跃 fixed 行」判定规则（无 end 列，行内起点等值匹配不构成窗口），属设计补充而非本 plan 可安全臆造；fixed 行管理写入（本 plan R1）落地后该语义具备承接基础。2685/2686 闸语义（day/month + fixed 直通）维持不变，零回归不受影响。
- Successor Required: `yes`
- Successor Path: 独立 plan（需先在设计 04 D4 补 fixed 活跃行判定规则），或并入 C8 前的成本语义增强

## Non-Blocking Follow-ups

- TestOpenAiDialect 2 / elector flaky / ISS-0001：watch-only（前 plan 已登记，聚焦口径收口）
- 余额查询内存近似实时视图（gateway 侧 action）：optimization candidate——R2 裁定不跨模块，DB 口径满足管理需求

## Closure

Status Note: C7（钱包 CRUD 校验 + queryBalance/余额页 + AMIS 价格表只读校验页 + 虚拟 key quotaUnit 字段与 credit 计量分支 + allowCall 竞选时序收敛）全部落地并有 focused tests 证明；实现 commits（0fc5aa78b3 / e33f63b6fc / 42a48b0d14 / 8a48d2f4fb / 7805859198 / 02c9e97b40）；独立 closure audit APPROVED 无条件。roadmap C7 → done。
Completed: 2026-12-27
Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c7-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-27，本仓库
- Evidence:
  - Phase 1-6 全部 Exit Criteria：PASS（audit #1-#6 逐条 file:line：quotaUnit orm L1523-1525 + _gen/bean/xmeta/i18n/view 全含、三方言 upgrade、SPI 回归面 main2+测试14+消费点 instanceof 核对、resolveQuotaUnit 单点归一、credit 分支/init 单位感知/fail-open WARN 去重、R1 全矩阵 + 5 新错误码、queryBalance DB 权威 + 依赖方向核实、loadValidatedPricing 同源守卫、allowCall 重排语义与 D6 一致性（静态投影先于排序、winner 必然已过前提）、2686 Deferred 承接指向）
  - 独立验算 PASS（credit 闸 300>=300 拒、10M+10M>=20M 拒、null 按 0 不腐蚀判定、>= 含等号边界）
  - 测试证据（audit fresh 重跑 10 类 exit=0）：4/4、28/28、3/3、5/5、10/10、2/2、5/5、8/8、5/5、2/2
  - Anti-Hollow：拒后 DB 行数=0、remaining=880 具体值、allowCall 零迁移真实计数
  - `check-plan-checklist.mjs --strict` 退出码 0（收口后复跑见 daily log）
  - audit Minor 2 项 watch-only（测试路径≠包名既有形态、quotaUnit bogus 回退全局键语义）登记 C8 顺手项

Follow-up:

- audit Minor：TestUsageQuotaChainE2E / TestCostAwareSelectionStrategyIoC 文件路径与包名不一致归位、quotaUnit bogus 回退语义注释明示——C8 顺手项（watch-only，非 live defect）
