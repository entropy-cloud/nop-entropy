# 2684 Cost-Aware C3 — 订阅钱包实体与周期折算（NopAiQuotaWallet）

> Plan Status: completed
> Last Reviewed: 2026-12-26
> Source: `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D4/D5、§3.7 同口径）
> Related: `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C3）；前置 plan 2682（C1）/ 2683（C2）done

## Purpose

落地 roadmap C3：新 ORM 实体 `NopAiQuotaWallet`（表 `nop_ai_quota_wallet`，唯一键 `(userId, periodType, periodStart)`，列 `creditLimit` nullable / `creditUsed`）+ day/month/fixed 周期折算 + 进程内近似计数（惰性初始化自 DB，§3.7 同口径）。C4（钱包闸/预估/错误 wire/指标）不在本 plan。

## Current Baseline

（独立调研 subagent 2026-12-26 以 file:line 核实）

- ORM 加表先例：`NopAiUserAccount`（orm.xml L1540-1604，用户维度 + 复合唯一索引 `uk_*` unique="true" 写法 L1596-1602）；entity 属性套路（registerShortName/versionProp 等 L1479-1482）；业务列 comment 写设计裁定（L1500-1502 quotaLimit "null=不限" 同款）；propId 每实体独立从 1 起。钱包键三列须全部 `mandatory="true"`（H2/标准 SQL 唯一索引对 NULL 不去重，L1536-1538 注释）。
- 生成面清单（C2 commit 8340666af4 为参照）：dao entity `_gen/`（gen-orm.xgen）+ 手写薄壳；xmeta（nop-ai-meta precompile/gen-meta.xgen）；api beans + crud api（postcompile/gen-crud-api.xgen）；i18n（gen-i18n）；web `_gen/` view（gen-page.xgen）；`_templates/_.json` 手写样例；手写保留层（`NopAiQuotaWallet.xmeta` 非 _gen、view.xml 空覆盖）照先例落。BizModel 属 C7 不做。
- 进程内近似计数先例：`UsageQuotaManager.windowUsage`（ConcurrentHashMap<String,AtomicLong>，键 tokenHash@windowStart，L77-81）；`computeIfAbsent` 惰性 init 自 DB（L131-132，init 失败按 0 起步 log-and-continue L210-226）；`windowStartOf` L105-107。
- C2 record 链：`record(svcCtx, provider, accountKey, model, prompt, completion, total)`（L146-147），`costCredit = CostCalculator.computeCostCredit(...)`（L159）目前只写聚合列——**credit 未入任何钱包账**，C3 在此接 `recordCredit`。
- UPSERT DAO 模式：`upsertAggregate` → `ormTemplate.runInSession`（null-session 双分支 L228-242）→ `findFirstByQuery`（QueryBean + FilterBeans.and L327-344）；无行 newEntity + UUID id + 审计列初始化，有行 MANAGED 增量。
- 测试基建：`TestUsageQuotaManager` L78-127（内存 H2 + JdbcFactory/OrmSessionFactoryBean + `DdlSqlCreator` 从 live ORM model 自动建表——新表注册 orm.xml 即零额外 DDL）。
- 双闸挂点（C4 用，本 plan 只留接口）：failover `AiGatewayFailoverInterceptor` L726 checkQuota 之后。

## Goals

- `nop_ai_quota_wallet` 表 + 全生成面产物（entity/xmeta/api/i18n/web view）齐备。
- `QuotaWalletManager`（gateway 侧）：`periodStartOf(userId, periodType, now)`——day=本地日（yyyy-MM-dd 字符串）、month=自然月首、fixed=**不折算**，仅按行内 periodStart 精确等值匹配（行缺失/过期 = 无钱包 = 直通；fixed 写起点责任移交 C7 管理面）；`recordCredit(userId, periodType, periodStart, credit)`——UPSERT 钱包行（creditUsed 累加）+ 内存 AtomicLong 计数（键 `userId@periodType@periodStart`，computeIfAbsent 惰性 init 自 DB creditUsed，init 失败按 0 log-and-continue）；`creditUsedOf(...)` 查询接口（读内存计数，供 C4 闸用）。
- record 链接线：costCredit 非 null 时按当前周期折算入钱包账（缺表直通时不入钱包账，D5 口径一致）。
- 内存计数器过期清理：简单策略（裁定：按 periodStart 变更自然失效——查询/写入时键不匹配即不命中，无淘汰需求则显式注释「接受为已知近似」；若实现惰性清理按最简裁定并注释）。
- 零回归：无钱包行 / 无 costCredit 场景行为与现状逐位一致。

## Non-Goals

- 钱包闸预检（checkCredit gate）、预估成本（chars-per-token）、`credit-exceeded` 错误码、insufficient_quota wire、指标族（全部 C4）。
- 管理面 CRUD/AMIS 页（C7）；fixed 行由 SQL 手工插入（运维路径，迁移说明入 daily log）。
- 多实例精确配额、集中化共享存储（§3.7 拒绝项）；预算预留两阶段（设计 §六）。
- quotaUnit=credit 的虚拟 key 配额计量（C5 配置键面）。

## Scope

### In Scope

- `nop-ai/model/nop-ai.orm.xml`：新 entity `NopAiQuotaWallet`（plan-first 保护域，本 plan + daily log 迁移说明为 owner 依据）。
- 全生成面重生成（gen-orm/gen-meta/gen-crud-api/gen-i18n/gen-page，Maven postcompile 链——AGENTS 例外同 plan 2683 裁定）+ 手写保留层 + `_templates` 样例 + 三方言 `upgrade`/`_create` DDL。
- nop-ai-gateway：`QuotaWalletManager` 新类 + `UsageQuotaManager.record` 钱包接线（costCredit 非 null → recordCredit）。
- 测试：周期折算单测（day/month 边界、fixed 等值匹配）、钱包 UPSERT 累加（真实 ORM 栈）、惰性 init 自 DB、缺钱包/缺 credit 零回归钉、record 接线后钱包行/计数断言。

### Out Of Scope

- C4/C7/C5/C8 全部内容；存量数据回填（新表无存量）。

## Execution Plan

### Phase 1 — ORM 加表与全生成面

Status: planned
Targets: `nop-ai/model/nop-ai.orm.xml`、nop-ai-dao/api/meta/web 各生成面、`nop-ai/deploy/sql/*/`

- Item Types: `Feature`

- [x] orm.xml 新增 `NopAiQuotaWallet` entity（列：id UUID PK、userId、periodType（day/month/fixed，mandatory）、periodStart（mandatory VARCHAR precision=10，**裁定（review M1）**：`yyyy-MM-dd` 字符串口径——day=`LocalDate` 当日、month=月首 `yyyy-MM-01`、fixed=行内起点同格式；三态统一、手工 SQL 与 `FilterBeans.eq(String)` 天然闭环、无时区歧义；与 windowStart TIMESTAMP 先例差异理由：钱包键是日历日本非时刻，字符串等值匹配即唯一键命中）、creditLimit（nullable BIGINT，comment「null=不限」）、creditUsed（BIGINT 缺省 0）、审计列；唯一索引 `uk_nop_ai_quota_wallet(userId, periodType, periodStart)` 照 `uk_nop_ai_user_account` 写法；照 NopAiUserAccount 属性套路）
- [x] Maven postcompile 重生成全部面（gen-orm/gen-meta/gen-crud-api/gen-i18n/gen-page；AGENTS mvn 例外同 plan 2683 裁定，理由入 daily log）；手写保留层（非 _gen xmeta、view.xml 空覆盖、`_templates/_NopAiQuotaWallet.json`、dao 手写薄壳）手维护 zh-CN `_nop-ai.i18n.yaml` 条目（先例 L26）随保留层补齐；`_create_nop-ai.sql` 重生成后 diff 防无关漂移；三方言 `upgrade-nop-ai-quota-wallet.sql` 增量脚本（部署侧人工执行，说明入 daily log）
- [x] 生成面完整性核对清单执行（对照 C2 8340666af4 的 7 文件参照，逐面确认产物存在）

Exit Criteria:

- [x] 实体 + `_gen` + api beans + xmeta + i18n + web view 全部存在且 propId/唯一索引与 orm.xml 一致
- [x] nop-ai-dao 既有测试零回归（nop-ib check 绿；dao 6/6）
- [x] 三方言增量脚本语法正确
- [x] No owner-doc update required（C8 统一回填；迁移说明在 daily log）
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 — QuotaWalletManager 与 record 接线

Status: completed（2026-12-26：聚焦面 ib-run test exit=0——TestQuotaWalletManager 8/8、TestUsageQuotaManager 28/28（含 record→recordCredit 接线 + 零回归钉 + null-safe 钉）、TestGatewayAutoAssemblyIoC 5/5（bean 条件注册 + 注入边 assertSame）。接线裁定细化：costCredit 非 null 入 day+month 两个周期账（fixed 不折算不入账，C4/C7 范围）；recordCredit 内存计数先于 DB 写（惰性 init 读写前值防本笔双计）；wallet 测试沿用 TestUsageQuotaManager 的 clearStaleOrmCache 反映射先例清 GlobalCacheRegistry 残留。）
Targets: nop-ai-gateway（新 `wallet/QuotaWalletManager` 或按包结构裁定）、`UsageQuotaManager`

- Item Types: `Feature`

- [x] `periodStartOf`：day=本地日、month=自然月首（java.time 口径）。**时区裁定（review M2）**：复用 `nop.ai.gateway.cost.timezone`（缺省系统时区，CostConfigs 既有读取）——钱包日界与计价 slot 日界同旋钮，避免 cost.timezone 配置后 JVM 缺省导致记账日界与 slot 日界错位；设计 D4 已同步补该句
- [x] `recordCredit`：UPSERT（findFirstByQuery 三列唯一键，无行 newEntity+UUID，有行 creditUsed 累加）+ 内存 AtomicLong（computeIfAbsent 惰性 init 自 DB creditUsed，失败按 0 log-and-continue）；DB 写失败 log-and-continue（与聚合表同口径）
- [x] `creditUsedOf(userId, periodType, periodStart)`：读内存计数（无行/无键 → null 或 0，接口语义显式裁定并注释，供 C4 闸消费）
- [x] `UsageQuotaManager.record` 接线（**同步双写裁定（review minor）**：recordCredit 在响应完成回调内同步执行，请求路径 DB 写 1→2 次，沿聚合表同口径 log-and-continue；不加异步线程池——与 §3.7 进程内近似口径一致，注释声明）：costCredit 非 null → `periodStartOf(userId, fixed 除外折算)` → recordCredit（装配方式：QuotaWalletManager 独立 bean（ai-gateway-defaults.beans.xml，ioc:default 纪律）由 UsageQuotaManager @Inject（setter，可为 null 直通——测试兼容）；bean 定义照 nopAiUsageQuotaManager L304 先例并带同类 `ioc:condition`（on-class NopAiQuotaWallet，dao 实体缺失部署不炸）；QuotaWalletManager 自身 @Inject daoProvider/ormTemplate（L71-100 同套路）；无反向依赖，无循环）
- [x] 内存计数过期：裁定并注释（推荐：键含 periodStart 天然隔离，不做主动淘汰，类注释声明「接受为已知近似」；若做惰性清理写明触发点）
- [x] 测试（照 TestUsageQuotaManager 骨架，H2 自动建表）：day/month periodStartOf 边界（当日/月首/跨日跨月）、fixed 等值匹配（命中/不命中/行缺失直通）、recordCredit UPSERT 累加（同周期两笔、跨周期新行）、惰性 init（先 DB 有值再内存增量）、record 接线（costCredit 非 null 入钱包、null 不入）、零回归钉（无钱包场景 record 行为与 C2 状态逐位一致）
- [x] beans 装配钉：IoC 装配测试断言 QuotaWalletManager bean 存在且被 UsageQuotaManager 注入（接线验证）

Exit Criteria:

- [x] 全部新测试绿（nop-ib check 聚焦路径）
- [x] 零回归钉子存在且绿（无钱包/无 costCredit 场景逐位同 C2 现状）
- [x] **接线验证**：测试证明 record → recordCredit → 钱包 DB 行 + 内存计数全链（值断言非恒真）
- [x] **无静默跳过**：DB 写失败 log-and-continue 有 WARN 记录断言；periodType 非法值显式抛错/回退裁定并注释（不静默）
- [x] No owner-doc update required（C8 统一回填）
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 — 回归验证与 roadmap 推进

Status: in progress（2026-12-26：聚焦面收口证据齐备——dao 6/6、gateway wallet 8/8 + usage 28/28 + IoC 5/5、roadmap C3 已为 `planned`（与 plan 文本一致）；全模块 check 受共享 fork 系统性问题阻断：orm-interceptor-cache / data-auth-cache duplicate-registration 连锁波及 actuator/cli/auth-service/task-app 等本 plan 未触碰模块（job-117，compile 全绿 success=true），叠加同工作树其他 agent 并行未提交改动（nop-code/*、vfs-index 等），无法归因亦无法在本 plan 内修复——升级 coordinator 处理；roadmap C3 → `done` 待独立 closure audit。）

Targets: 受影响模块、roadmap 状态块、daily log

- Item Types: `Proof`

- [x] nop-ib check 受影响面收口（nop-ai-dao/api/meta/web + gateway）（聚焦面绿、全模块面被共享 fork 系统性问题阻断——见 Phase 3 Status 与 ISS-0001 裁定）
- [x] roadmap C3 状态推进（draft review 通过 → `planned`；独立 closure audit APPROVED → `done`）
- [x] `ai-dev/logs/` 收口条目更新

Exit Criteria:

- [x] 验证证据记录在 daily log（2026/12-26.md C3 收口条目）
- [x] roadmap 状态块与 plan 文本一致（C3 = `done`，owner plan 2684 completed）

## Closure Gates

- [x] C3 全部 in-scope 项落地且语义有 focused tests 证明（周期折算/UPSERT 累加/惰性 init 时序无双计窗口——audit 独立验算）
- [x] 零回归钉子存在且绿
- [x] 无被静默降级的 in-scope defect / contract drift（全模块阻断面 = ISS-0001，裁定独立复核成立）
- [x] ORM plan-first 证据齐备（owner 依据 = 本 plan + daily log 迁移说明 + dao/gateway 测试）
- [x] 独立子 agent closure audit 完成并记录证据（audit-c3-closure，APPROVED 含条件，条件已满足）
- [x] **Anti-Hollow Check**：record → recordCredit → 钱包行/内存计数运行时连通（接线值断言 + IoC assertSame 注入边），无空方法/no-op
- [x] nop-ib check（受影响模块）聚焦验证 exit=0（job-128/129；阻断面 ISS-0001 已裁定）
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2684-cost-aware-c3-quota-wallet.md --strict` 退出码 0（收口后复跑见 daily log）

## Deferred But Adjudicated

- fixed 周期写起点 UI（管理面 CRUD）：moved to C7（roadmap 既有归属，非本 plan deferred）。

## Non-Blocking Follow-ups

- TestOpenAiDialect 2 / TestOpenAiInvokeWrapResponse 1 / elector flaky / task-app env：watch-only（plan 2682/2683 已登记）。
- 内存计数器无淘汰的长期驻留（per-user×period 键空间增长）：watch-only residual，C4/C7 接入真实流量后如有需要再治理。
- ISS-0001（orm-interceptor-cache duplicate-registration，fork 环境系统性问题）：已登记 `ai-dev/issues/ISS-0001-orm-interceptor-cache-duplicate-registration.md`，carrier = 独立 fixing plan（nop-ib/nop-orm 域，框架核心 plan-first）。Why Not Blocking Closure：时间线实证先于本 plan commits、错误域与本 plan diff 零共享路径（audit 独立复核）。
- audit Minor M1：fixed 语义实现为「返回 null + record 跳过 fixed 入账」，fixed 消费入账归 C4/C7 承接（plan/类注释双处声明）。
- audit Minor M2：内存/DB 短暂分叉（DB 写失败时）——§3.7 已声明进程内近似口径。

## Closure

Status Note: C3（nop_ai_quota_wallet 实体 + 全生成面 + QuotaWalletManager 周期折算/UPSERT 累加/惰性 init + record 接线）全部落地并有 focused tests 证明；三个实现 commit（d225245c6c / a118f12bb5 / eb8d65df35）；独立 closure audit APPROVED（含条件，条件已全部满足）。roadmap C3 → done。
Completed: 2026-12-26

Closure Audit Evidence:

- Reviewer / Agent: subagent audit-c3-closure（独立 fresh session，未参与实现）
- Audit Session: 2026-12-26，本仓库
- Evidence:
  - Phase 1/2 全部 Exit Criteria：PASS（逐条 file:line：orm.xml 唯一键/propId 1-11、_gen 逐列一致、三方言 upgrade 脚本、生成面清单、QuotaWalletManager periodStartOf/recordCredit/时区、record 接线、bean ioc:condition + optional 注入）
  - 语义独立验算 PASS（累加正确性 + 惰性 init「计数先于 DB 写」时序无双计窗口）
  - 测试证据（audit fresh 重跑）：job-my3m41rz-128 dao 6/6、job-129 wallet 8/8 + usage 28/28 + IoC 5/5，exit=0
  - ISS-0001 裁定独立复核成立（时间线 fork log nop-ai-gateway-rerun-TestVirtualKeyTokenResolver-20261226-121114.log + 错误域零共享路径）
  - `check-plan-checklist.mjs --strict` 退出码 0（收口后复跑见 daily log）；Minor M1/M2 已登记 Non-Blocking Follow-ups
