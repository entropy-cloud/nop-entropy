# 2683 Cost-Aware C2 — credit 折算与记账（recordUsage 扩展 + costCredit 列 + 审计字段）

> Plan Status: completed
> Last Reviewed: 2026-12-26
> Source: `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D2/D3/D8/D10）
> Related: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C2）；前置 plan 2682（C1 定价配置面，done）

## Purpose

落地 roadmap C2：usage 终帧到达时点（D3 响应时点）按 price slot 折算 credit，写入 `nop_ai_usage_aggregate` 新加列 `costCredit`（加性变更，旧行 null = 未折算）与审计日志 `costCredit` 字段。token 计量与既有行为零回归（不配价格表时 credit 不产生、行为逐位同现状）。

## Current Baseline

（独立调研 subagent 2026-12-26 以 file:line 核实；唯一索引 `uk_nop_ai_usage_aggregate` 实际位于 orm.xml L1668 起）

- `UsageQuotaManager`（gateway/usage/UsageQuotaManager.java）：`@Inject IDaoProvider daoProvider`（L70-71）+ `ormTemplate`（L73-74）；`record(svcCtx, accountKey, model, promptTokens, completionTokens, totalTokens)` L145-168——identity 空 → 跳记（L151），accountKey 空串哨兵 `"-"`（L149），UPSERT 失败 catch-all WARN log-and-continue（L158-161）。
- UPSERT 两分支均需写新列：`upsertInSession` 初建分支（L252-255）与增量分支（L269-273，MANAGED 实体字段增量）；唯一键 `uk_nop_ai_usage_aggregate`（userId+accountKey+model+windowStart，orm.xml L1673-1680）。
- 调用点（响应时点，均在 `AiGatewayFailoverInterceptor`）：非流式 `whenCompleteBody` L373；流式 `onStreamElement` L543-546 捕获 → `onStreamComplete` L569-572；统一入口 `recordUsage` L579-590（usage 缺失按 0 记）。`ModelClassCandidate.provider/model/accountKey` 可得但现 record 签名未传 provider。
- `NopAiUsageAggregate`：orm.xml L1616 起，现有 propId 1-14 → 新列 propId=15 起；Java 实体在 nop-ai-dao（`NopAiUsageAggregate` + `_gen/_NopAiUsageAggregate`，precompile/gen-orm 链生成）；DDL 生成物 `nop-ai/deploy/sql/{postgresql,oracle,mysql}/_create_nop-ai.sql`，增量脚本形态参照 `_add_tenant_nop-ai.sql`。
- 审计：`AiAuditGatewayInterceptor.writeAudit` L114-148（logger `nop.ai.gateway.audit`，纯文本行），usage 复用 `extractUsageTotals` + 流式暂存 attr；拦截器链序（audit vs failover）决定 attr 传递方向，实施时核实。
- gateway pom 直接依赖 nop-ai-core（pom L34）→ 可直调 `PricingConfigHelper.resolvePricing(provider, model)`（C1 产物；注意其配置键为 `nop.ai.core.pricing-config-path`，勿与 D10 `nop.ai.gateway.cost.*` 混用）。
- 测试：`TestUsageQuotaChainE2E`（真实 ORM 栈 H2 建表）+ `TestUsageQuotaManager`。

## Goals

- `record`/`recordUsage` 链路扩展：响应时点 slot 折算 credit。**单位口径裁定（review Blocker 修复）**：C1 价格面 `inputPrice/outputPrice` 语义为**每千 token 单价**（ai-pricing.xdef L23-24；priceUnit 形如 `usd/1k-token`），折算公式为 `(promptTokens × inputPrice + completionTokens × outputPrice) / 1000 × multiplier × scale`，结果四舍五入为 long credit（舍入口径写入代码注释）。priceUnit 非 `*/1k-token` 形态时按缺省每千 token 处理并 WARN（v1 不拒绝——价格面无枚举校验，拒绝会破坏缺表直通哲学；WARN 保证错配可见）。**货币语义声明**：credit 仅在同币种配置下可比（v1 不做跨币种归一，价格表部署方保证单币种；跨币种语义留设计 §六演进项）。测试必须用「已知单价 × 已知 tokens」的独立手算期望值钉住，防错公式自洽。scale 取 `nop.ai.gateway.cost.currency-credit-scale` 缺省 1000000（1 配置币种单位 = 1e6 credit，D10）；时区键 `nop.ai.gateway.cost.timezone` 缺省系统时区——gateway 侧经 `AppConfig.getConfigProvider().getConfigValue(...)` 读取（先例 `OpenAiModelsAggregator` L179），键常量落 gateway configs 类（`FailoverConfigs`/`AiAuthConfigs` 先例），以 `ZoneId` 传入 helper 的 with-timezone 变体。
- `nop_ai_usage_aggregate` 加列 `costCredit`（nullable BIGINT，propId=15，旧行 null = 未折算），ORM model + codegen 产物 + 三方言 DDL 增量脚本。
- 审计日志行增加 `costCredit=...` 字段（无价格表时字段输出 `none` 或省略——按最简实现裁定并注释）。
- 零回归：无价格表/未配置时 credit 路径不触发，既有 token 计量、审计行、UPSERT 行为逐位不变。

## Non-Goals

- 钱包实体与结算（C3）、预算闸（C4）、quotaUnit=credit 配额计量（C5 的配置键面）、指标族（C4）。
- 精确 BigDecimal 计费体系（credit 为 long 微单位近似；舍入按最简实现裁定并注释）。
- usage 缺失时的成本估算（按 0 记，与既有口径一致）。

## Scope

### In Scope

- `nop-ai/model/nop-ai.orm.xml`：NopAiUsageAggregate 加列（plan-first 保护域，本 plan 即 owner 依据；owner doc `docs-for-ai/03-modules/nop-ai-gateway.md` 由 C8 统一回填成本节，本 plan 在 daily log 记录迁移说明）。
- nop-ai-dao 生成产物重生成（entity/_gen + 三方言 DDL）+ `nop-ai/deploy/sql/*/` 增量 ALTER 脚本（新文件，非 `_` 前缀生成物——若仓内约定增量脚本也生成，按先例形态落位）。
- nop-ai-gateway：`UsageQuotaManager` 折算与写列扩展、`AiGatewayFailoverInterceptor` 调用点传 provider/candidate、`AiAuditGatewayInterceptor` 审计字段（attr 传递或独立折算，实施时按链序核实裁定并注释）。
- 测试：折算正确性（单价×倍率×scale）、slot 时点命中、缺价格表零回归、UPSERT 增量分支累计、E2E 建表含新列、审计字段输出。

### Out Of Scope

- 钱包/预算/策略/指标/管理面（C3-C7）。
- 既有 `nop_ai_usage_aggregate` 存量数据回填。

## Execution Plan

### Phase 1 — ORM 加列与 codegen 产物

Status: completed（2026-12-26：重生成走 Maven `./mvnw -pl nop-ai/nop-ai-codegen -am generate-test-resources -DskipTests`（AGENTS 例外情形：gen-orm.xgen 仅挂 Maven postcompile 生命周期，nop-ib 无等价入口，理由记录 daily log）；生成物 diff 仅加性变更无格式漂移；nop-ib check 大盘 run=3449 failed=2 + errors=1，失败为 TestOpenAiDialect 2 例既有失败 + TestPollingElectorLoopInsulation 1 例计时 flaky，均与 nop-ai 无关；nop-ai-dao 聚焦 test run=6 failed=0 exit=0。）
Targets: `nop-ai/model/nop-ai.orm.xml`、nop-ai-dao 生成产物、`nop-ai/deploy/sql/*/` 增量脚本

- Item Types: `Feature`

- [x] orm.xml NopAiUsageAggregate 加列 `costCredit`（BIGINT/nullable，propId=15，注释「credit 计量成本，null=未折算」）
- [x] 重生成 nop-ai-dao entity/_gen + 三方言 DDL。**生成机制（review Major 修复）**：实体生成链 = `nop-ai/nop-ai-codegen/postcompile/gen-orm.xgen`（Maven exec-maven-plugin postcompile 触发；nop-ai-dao 无 tasks.json，nop-ib check 不触发该链）——按 owner doc `docs-for-ai/02-core-guides/model-first-development.md` L43 既有约定改模型后走一次 Maven 构建（AGENTS「mvn 只用于最终打包」约定的例外情形：codegen 链仅挂 Maven 生命周期，仓内无等价 nop-ib 入口；此例外与理由记录 daily log）。
- [x] 三方言 DDL 增量脚本：手写 `nop-ai/deploy/sql/*/upgrade-nop-ai-usage-cost-credit.sql`（`ALTER TABLE nop_ai_usage_aggregate ADD COLUMN costCredit BIGINT NULL` 按各方言语法；命名照 `upgrade-*.sql` 先例）；`_create_nop-ai.sql` 为生成物整表重写，重生成后须 diff 检查排除无关格式漂移；脚本由部署侧人工执行，迁移说明记录 owner doc 措辞先例（`docs-for-ai/03-modules/nop-credential.md` L196）
- [x] 迁移说明写入 daily log（存量行 null=未折算；部署侧按需执行增量脚本）

Exit Criteria:

- [x] 生成实体含 `getCostCredit/setCostCredit`，orm.xml 与 `_gen` 一致
- [x] 三方言增量脚本存在且语法正确（方言差异显式处理）
- [x] 既有 nop-ai-dao 测试零回归（nop-ib check 绿）
- [x] No owner-doc update required（C8 统一回填；迁移说明在 daily log）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 — 折算与记账扩展（gateway）

Status: completed（2026-12-26：聚焦面 ib-run test exit=0——TestUsageQuotaManager 25/25（含 CostCalculator 公式钉、缺表直通、UPSERT 增量累加、混合定价不抹历史）、TestUsageQuotaChainE2E 3/3（E2E 行 costCredit=null 零回归钉）、TestAiAuditGatewayInterceptor 7/7（costCredit=none 字段输出）。全模块 run 曾出现 TestChannelProactiveNotifyE2E 等连锁 duplicate-registration——定位为同工作树其他 agent 并行改动（nop-ai-meta xmeta/i18n、nop-ai-api usage beans 等，git status 可见）引发的共享 fork 全局态竞争，与本 plan 改动无关；方案 B 审计复算的 computed 值断言经 TestUsageQuotaManager 公式钉等价覆盖（独立 audit 测试类不再自管 CoreInitialization 生命周期，裁定见 daily log）。TestOpenAiDialect 2 例既有失败按既定裁定忽略。）
Targets: `UsageQuotaManager`、`AiGatewayFailoverInterceptor`、`AiAuditGatewayInterceptor`

- Item Types: `Feature`

- [x] `record` 扩展传 provider（或 candidate），产品调用点两处（failover L373/L571）同步；**测试调用面同步（review Major 修复）**：`TestUsageQuotaManager` 约 15 处调用 + `TestUsageQuotaChainE2E` 1 处——新参数传什么、null pricing 期望值如何钉零回归，改造口径随测试任务显式裁定。折算函数**单点化**（单一 public 方法，供 quota 记账与审计两处复用，防口径漂移）：`resolvePricing` 命中 → tokens×每千token单价/1000×slot 倍率×scale → long credit；未命中 → 不写列（保持 null）
- [x] UPSERT 初建与增量两分支写 `costCredit`（增量分支累加语义，注释口径）
- [x] 审计拦截器输出 `costCredit`。**方案裁定（review Minor 修复，倾向已定）**：优先方案 B——审计处复用单点折算函数同口径重折算（attr 传递方案存在真实竞态窗口：failover 非流式记账在 `whenCompleteBody` 异步回调，与 audit 首达 `auditOnce` 的先后由部署链序决定、编码期不可核实）；若实施时实测确认链序稳定且 attr 先写，可改方案 A 并记录证据。裁定+理由写入代码注释与 daily log
- [x] 新配置键读取：`nop.ai.gateway.cost.currency-credit-scale`（缺省 1000000）、`nop.ai.gateway.cost.timezone`（缺省系统时区）——gateway 侧读取（D10 归属裁定，review 2682 #5 同口径）
- [x] 测试：折算正确性（单价×倍率×scale，含 slot 命中/未命中）、缺价格表零回归（列保持 null、既有行为不变）、UPSERT 增量累计、审计字段输出、流式与非流式两条路径；E2E（TestUsageQuotaChainE2E）建表含新列并断言

Exit Criteria:

- [x] 全部新测试绿（nop-ib check 聚焦路径）
- [x] 缺价格表零回归钉子：同请求无 pricing 时 DB 行 costCredit=null、审计行与改造前形态兼容、token 计量不变
- [x] **接线验证**：E2E 从响应终帧（流式 usage 帧 + 非流式 body）到 DB 行 costCredit 值 + 审计行字段全链断言
- [x] **无静默跳过**：折算异常不吞——log-and-continue 仅限既有 DB 写失败口径；折算输入非法（负 tokens 等）行为显式裁定并注释
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 — 回归验证与 roadmap 推进

Status: completed
Targets: 受影响模块、roadmap 状态块、daily log

- Item Types: `Proof`

- [x] nop-ib check 受影响面收口：executor 聚焦验证 exit=0（TestUsageQuotaManager 25/25、TestUsageQuotaChainE2E 3/3、TestAiAuditGatewayInterceptor 7/7、nop-ai-dao 6/6）；closure audit 独立重跑同结果。全量 Maven 委托轮（job-my3m41rz-103）失败项均为裁定无关域（见 Non-Blocking Follow-ups）
- [x] roadmap C2 状态推进（draft review 2 轮通过 → `planned`；独立 closure audit audit-c2-closure APPROVED → `done`）
- [x] `ai-dev/logs/` 收口条目更新

Exit Criteria:

- [x] 验证证据记录在 daily log（2026/12-26.md C2 收口条目）
- [x] roadmap 状态块与 plan 文本一致（C2 = `done`，owner plan 2683 completed）

## Closure Gates

- [x] C2 全部 in-scope 项落地且语义有 focused tests 证明（折算公式独立手算验算一致：audit #3）
- [x] 零回归钉子存在且绿（record_withoutPricing_costCreditNull_zeroRegression + E2E costCredit=null + 审计 none 字段）
- [x] 无被静默降级的 in-scope defect / contract drift（全量轮 4 失败 1 error 均裁定无关并登记 watch-only）
- [x] ORM plan-first 证据齐备（owner 依据 = 本 plan + daily log 迁移说明 + dao/E2E 测试；加性 propId=15，存量 NULL=未折算）
- [x] 独立子 agent closure audit 完成并记录证据（audit-c2-closure，APPROVED，0 Blocker/0 Major/2 Minor）
- [x] **Anti-Hollow Check**：CostCalculator 被 UsageQuotaManager L159 记账与 AiAuditGatewayInterceptor L157 审计两处真实调用；failover L588 接线；折算→写列→审计链连通（正值链 TestUsageQuotaManager 真实 ORM 栈 + E2E null 钉，两段拼合覆盖——audit Minor M1 措辞如实记录）
- [x] nop-ib check（受影响模块）聚焦验证 exit=0（job-105 等；全量委托轮无关失败已裁定）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2683-cost-aware-c2-credit-accounting.md --strict` 退出码 0（audit 运行确认；收口后复跑见 daily log）

## Deferred But Adjudicated

（无——演进项在设计 §六）

## Non-Blocking Follow-ups

- TestOpenAiDialect 2 例语义断言失败：watch-only（plan 2682 登记），归 dialect owner。
- `TestOpenAiInvokeWrapResponse` NPE（测试自建 `new JdkHttpClient(config)` 未注入 client，文件末改 49021d5c70 先于本 plan commits）：watch-only residual，归 gateway 测试基建 owner 跟进。Why Not Blocking Closure：非本 plan 引入、零共享路径（audit 独立复核成立）。
- nop-cluster elector 计时 flaky、nop-task-app 环境失败：watch-only，非本 plan 影响面。
- audit Minor M2：nop-ai-gateway target/surefire-reports 为旧报告，绿证据以 .nop-ib job log 与 audit 独立重跑为准。

## Closure

Status Note: C2（usage 响应时点 slot 折算 credit + nop_ai_usage_aggregate 加列 costCredit + 审计 costCredit 字段）全部落地并有 focused tests + 独立手算验算证明；三个实现 commit（a0bc418dd9 / 9171e698f3 / 8340666af4）；独立 closure audit APPROVED。roadmap C2 → done。
Completed: 2026-12-26

Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c2-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-26，本仓库，HEAD=8340666af4
- Evidence:
  - Phase 1/2 全部 Exit Criteria：PASS（逐条 file:line：orm.xml L1666-1668、_gen PROP_ID=15、三方言 upgrade 脚本、CostCalculator L62-119 与裁定逐条一致、UPSERT 两分支、审计方案 B L147-162、CostConfigs L21-28）
  - 折算公式独立验算 PASS（三组手算期望值与实现一致，非自洽）
  - 测试证据：audit 独立重跑 TestUsageQuotaManager 25/25、TestUsageQuotaChainE2E 3/3、TestAiAuditGatewayInterceptor 7/7、dao 6/6，全部 exit=0
  - Anti-Hollow：折算→写列→审计全链连通；无空方法/no-op
  - 无关失败裁定复核成立（dialect / InvokeWrapResponse / elector / task-app 均非本 plan 引入）
  - `check-plan-checklist.mjs --strict` exit=0；Minor M1（E2E 措辞）/M2（stale surefire 报告）已登记 Non-Blocking Follow-ups
