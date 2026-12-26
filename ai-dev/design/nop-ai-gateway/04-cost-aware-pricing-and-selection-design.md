# 04 — 分时段计价与预算感知多后端选择设计（Cost-Aware Pricing & Selection）

> 定位：本文是 nop-ai-gateway「成本」维度的需求规格与架构决策，与
> 03-multi-user-access-design.md（per-user 授权）和 02-account-failover-requirement.md（failover 行为契约）并列。
> 代码层事实以源码为准；竞品证据（litellm/new-api/one-api/helicone 等）见
> `ai-dev/analysis/2026-12/2026-12-25-ai-gateway-competitor-compare.md`。

## 一、问题与目标

订阅制后端（如 DeepSeek 闲时半价、各云厂商按时段计费）普遍存在两个事实：

1. **同一模型在不同时段单价不同**（peak/off-peak 倍率）；
2. **订阅额度有限**——用户的可用预算是稀缺资源，网关应在多个可用后端中为用户选择
   「当前时刻综合成本最低且预算可覆盖」的一个。

「可用后端」的既有定义（03-design，已落地）：token 验证解析出 userId 后，候选集 =
模型类候选集 ∩ 该用户授权后端（`IUserModelCredentialResolver.resolve` 非 null ∧
`IUserModelEntitlement` 通过）。本设计在「授权可用 ∧ 健康可用」之上增加第三个维度：
**预算可用（budget-available）**——用户订阅钱包余额可覆盖该候选的预估成本。

目标：请求级 per-(user, model) 选择一个可用后端，选择因子 = 授权 × 健康 × 预算 ×
时段价格；请求前后完成 credit 记账与钱包结算。**零回归**：不配置价格表/钱包时，
网关行为与现状逐位一致。

## 二、术语

| 术语 | 定义 |
|------|------|
| price slot（计价时段） | 一天内的连续时间区间，附倍率 multiplier（含星期维度）；请求命中区间决定该后端当时的成本倍率 |
| credit（计费单位） | 规范化货币微单位（默认 1 credit = 1e-6 元级；单位名可配），由 prompt/completion tokens × 单价 × 时段倍率折算 |
| wallet（订阅钱包） | per-user 周期性额度载体：周期类型（day/month/fixed）+ 周期起点 + 额度上限 + 已用 |
| 预估成本 | 选择时点用预估输入 tokens × 输出价 × 当前 slot 倍率计算的 credit 数（选择因子，非记账值） |

## 三、决策

### D1 定价模型：静态配置面，不动态拉价

定价表 = 新 xdef 配置面 `ai-pricing.xdef`，部署方在 VFS 目录 nop/ai/pricing/ 下
声明（默认文件名以 ai-pricing.xdef 注释为准）：(provider, model) → 输入单价 / 输出单价 / priceUnit / 时段倍率表；model 省略 =
provider 级缺省（与 llm.xdef 的账号层级语义同构）。热更新沿用平台模型缓存 check-changed
机制（`ResourceCacheEntry` 直连门，与 model-class.xml 同机制），无独立刷新通道。

**拒绝**：v1 不做从上游 API 动态拉价（各厂商无统一价目接口，解析面不稳定）；
价格表缺失的 (provider, model) = 该候选无成本视图，预算维度对其透明（不参与成本排序，
行为等同现状），不 fail——计价缺失不构成不可用。

### D2 计费单位：credit 折算，token 配额保留为兼容模式

配额执行从「单一 totalTokens 计量」演进为**双计量并存**：

- `quotaUnit=token`（缺省）：既有行为，`NopAiGatewayToken.quotaLimit` 语义不变，零回归；
- `quotaUnit=credit`：按 D8 折算的 credit 计量，虚拟 key 或钱包均可承载额度。

**拒绝**：把 totalTokens 直接乘倍率当成本（completion 与 prompt 价差大、跨模型不可比）；
credit 是唯一可比口径。

### D3 时段语义：请求时点选路、响应时点记账

- 选择（选路）用**请求进入时刻**命中的 slot 计算预估成本；
- 记账用**usage 终帧到达时刻**命中的 slot 折算实际 credit（usage 只在响应期可得）；
- 流式请求跨时段不重估、不切换（跨 slot 的倍率漂移接受为近似性，显式声明不做流中重估）。

slot 表结构 = 有序 `<slot begin="HH:mm" end="HH:mm" [days="Mon,Tue,..."] multiplier="0.5"/>`；
无命中 = multiplier 1.0。时区 = 配置键 `nop.ai.gateway.cost.timezone`（缺省系统时区）。
**拒绝**：Cron 表达式（过度表达力，HH:mm+days 覆盖全部现实计费场景）。

### D4 配额载体：新增钱包实体，token 配额不变

新 ORM 实体 `NopAiQuotaWallet`（表 `nop_ai_quota_wallet`）：唯一键
`(userId, periodType, periodStart)`；列 `creditLimit`（null = 不限）、`creditUsed`；
周期起点折算 = `periodType=day` 按本地日（日界时区复用 `nop.ai.gateway.cost.timezone`，与 slot 判定同旋钮）、`month` 按自然月、`fixed` 固定窗口（起点由
管理面写入，用完即止，适配「一次性订阅包」）。多实例近似性与 §3.7 同口径：
进程内计数惰性初始化自 DB，重启窗口内未落库增量会丢，不做集中化共享存储。

**双闸执行顺序**：token 闸（既有 `UsageQuotaManager.checkQuota`）→ 钱包闸（新），
任一超限 → 429 `insufficient_quota` wire（既有 mapper 分支复用；钱包超限 error code
`nop.err.ai.gateway.credit-exceeded`，同 wire 形态）。**拒绝**：把订阅额度塞进
`NopAiGatewayToken.quotaLimit`（token 是凭证载体不是订阅周期载体，周期重置语义无法表达）。

### D5 预算可用判定：预检不预留（v1）

钱包闸 = 预检快路径：`creditUsed + 预估成本(D5.1) > creditLimit` → 拒绝。v1 不做请求级
预留（reserve/settle 两阶段），并发超卖接受为进程内近似（与 §3.7 一致、与 token 闸一致）。
预留模式（`creditLimit` 严格不超卖）列为演进项（见 §六）。

D5.1 预估输入 tokens：请求 messages 序列化后字符数 / 配置字符比
（`nop.ai.gateway.cost.estimate-chars-per-token`，缺省 4）+ 输出按配置常数
`estimate-output-tokens`（缺省 1024）——只需覆盖「明显不够付」的粗判，不追求精确。

### D6 选择策略：CostAwareSelectionStrategy，接口零改动

新增 `ISelectionStrategy` 实现 `CostAwareSelectionStrategy`（pluggable，与默认策略/
规则策略同接口）。`IModelClassHealth.healthOf` 视图扩展可选 cost 标量
（当前 slot 倍率下的单价视图 + 该候选对该用户的钱包余量）；规则 DSL 的输入视图同步扩展，
规则策略即可表达「闲时优先走 X」类规则而无需改 Java。

排序语义（伪代码，需求规格）：

```
pool = candidates.filter(health.isAvailable)            # 既有健康/并发可用
     .filter(entitlement.resolve(user, c) != null)      # 既有 per-user 授权（per-attempt）
     .filter(budgetCovers(c, estimateCost(c)))          # 新：钱包余量覆盖预估成本
if pool.empty:
    if retryBudget.exhausted: fail-loud (ERR_AI_MODEL_CLASS_SATURATED)
    else: 按 D4 直通语义走既有饱和 fail-loud            # 无任何预算可用候选 = 饱和，不排队
selected = pool.minBy(costOf(c), tieBreak = userAccountPriority, 声明序)
```

- `nop.ai.gateway.cost.enabled=false`（总开关缺省）= `costOf` 恒 0、`budgetCovers`
  恒 true → 策略退化为声明序，零回归；enabled 且有价格表但未装配钱包 = 价格排序
  生效、预算维度透明（`walletRemainingCredit` null 直通，plan 2687 C6 守卫放宽
  裁定——「闲时优先」只依赖 slot 倍率，不强制钱包装配）；
- 熔断 OPEN / 并发饱和候选在成本比较之前已被剔除——**成本永不覆盖健康**；
- 主动路径（无失败事件）不跨 provider 链扩展（沿用 ModelClassRouter §3.3 裁决）；
- 已尝试候选不重复返回（既有 ISelectionStrategy 契约不变）。

**拒绝**：把成本因子写进 `DefaultSelectionStrategy`（默认策略保持「无配置零依赖」的
可理解性；成本是 opt-in 策略）。**拒绝**：修改 `ISelectionStrategy` 签名（规则策略与
第三方实现零改动；成本视图经 health 扩展传入）。
**拒绝**：复用 nop-cluster `ILoadBalance<T,R>.choose` 承载成本感知选择。理由：(a) 契约
形状不同——cluster chooser 是同质服务实例的单发选择，无 `attempted` 游走语义与饱和
fail-loud 语义（ModelClassRouter 依赖「策略返回 null = 无可用」驱动 `ERR_AI_MODEL_CLASS_SATURATED`），
也无健康一等参数（成本选择要求「健康永不次位于成本」，剔除先于比较）；(b) 状态源不同——
cluster LB 权重来自实例级注册表指标，成本选择需要 per-(user, 时段) 单价与 per-user 钱包
余量的请求时点即时计算，不适配 cluster 权重刷新模型；(c) 依赖面——AI 网关不依赖
nop-cluster，为单一策略引入框架级集群依赖扩大模块面，且与同接口 Default/RuleBased
策略的装配纪律不一致。若未来「成本感知路由组自动构建」（§六）演进到实例级调度域，
再评估与 cluster chooser 的适配层。

### D7 可用后端集合与 /v1/models

`/v1/models` 用户收缩（WI5 既有）保持「授权」口径不变，不掺入预算维度——模型列表
回答「你能用什么」，选路回答「这次用哪个」；预算耗尽在请求期以 429 表达。

### D8 记账与结算

`UsageQuotaManager.recordUsage` 扩展：usage 终帧 tokens → 按响应时点 slot 折算 credit →
（a）`nop_ai_usage_aggregate` 加列 `costCredit`（加性变更，旧行 null = 未折算）；
（b）钱包 `creditUsed` UPSERT（键见 D4）。DB 写失败 log-and-continue（与既有 D1 一致）。
usage 缺失（上游不回 usage 帧）= 按 0 记、请求计数 +1（与既有口径一致）。

审计日志（`nop.ai.gateway.audit`）增加 `costCredit` 字段（非机密）。

### D9 指标

指标族 `nop.ai.gateway.cost.*`（micrometer，与 failover 指标同装配纪律）：

| 指标 | 维度 | 语义 |
|------|------|------|
| `nop.ai.gateway.cost.request.credit` | user/provider/model/slot | 每请求实际 credit（DistributionSummary） |
| `nop.ai.gateway.cost.rejected.total` | user/reason(quota\|credit) | 配额/钱包拒绝计数 |
| `nop.ai.gateway.cost.selection.skipped-budget` | provider/model | 因预算不足被剔除的候选计数 |

### D10 配置键命名契约

| 键 | 缺省 | 语义 |
|----|------|------|
| `nop.ai.gateway.cost.enabled` | `false` | 成本维度总开关（false = 全链直通零回归） |
| `nop.ai.gateway.cost.timezone` | 系统时区 | slot 判定时区 |
| `nop.ai.gateway.cost.currency-credit-scale` | `1_000_000` | 1 元 = 多少 credit |
| `nop.ai.gateway.cost.estimate-chars-per-token` | `4` | 预估输入 token 折算比 |
| `nop.ai.gateway.cost.estimate-output-tokens` | `1024` | 预估输出 token |
| `nop.ai.gateway.cost.quota-unit` | `token` | 虚拟 key 配额计量（token/credit） |

## 四、组件与数据流

```mermaid
flowchart LR
    REQ[请求] --> AUTH[auth 拦截器\n虚拟key/JWT → userId]
    AUTH --> PRE[预检快路径\ntoken闸 → 钱包闸(credit)]
    PRE --> SEL[CostAwareSelectionStrategy\n授权×健康×预算×时段价]
    SEL --> FO[failover attempt 循环\n既有异常切换路径]
    FO --> UP[上游后端]
    UP --> REC[recordUsage\ntokens → credit 折算]
    REC --> AGG[(nop_ai_usage_aggregate\n+costCredit 列)]
    REC --> WAL[(nop_ai_quota_wallet)]
    PRICE[(pricing 配置面\nai-pricing.xdef)] --> SEL
    PRICE --> REC
```

模块归属：pricing 解析与 cost 视图落 nop-ai-core（配置模型与 helper，同 model-class
先例）；策略与钱包闸落 nop-ai-gateway；钱包实体落 nop-ai/model（nop-ai-dao 生成）。

## 五、边界与非目标

- 多实例精确配额 / 集中化共享存储（沿用 §3.7 拒绝裁定）；
- 请求级预算预留与严格不超卖（演进项，见 §六）；
- 动态拉价、跨时段流中重估、按请求限价（price cap）；
- 成本维度参与熔断判定（成本只影响选择，不改变可靠性语义）。

## 六、演进项（显式 deferred）

1. 预算预留两阶段（reserve → settle）消除并发超卖；
2. 价格表热更新推送面（配置中心 diff 推送）；
3. 按用户组/分组的折扣倍率（one-api group-ratio 同型能力）；
4. 成本感知的路由组自动构建（同模型类内按时段自动扩缩候选）。

## 相关文档

- `03-multi-user-access-design.md`（per-user 授权与 token 解析，本设计的前置）
- `02-account-failover-requirement.md`（failover 行为契约与指标装配纪律）
- `docs-for-ai/03-modules/nop-ai-gateway.md`（使用文档 owner；落地后增补成本节）
- `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（落地路线图）
