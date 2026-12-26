# AI 网关竞品对比分析：nop-ai-gateway 现状 vs ~/ai 参考项目（2026-12 更新）

> Status: resolved
> Date: 2026-12-25
> Scope: nop-ai/nop-ai-gateway（含 nop-gateway 载体层）vs `~/ai/gateway/` 下 16 个开源网关项目
> Conclusion: nop-ai-gateway 在 failover/熔断/流式透明切换/多用户授权/配额执行上已达到或超过多数竞品；主要缺口是 **计费定价面（倍率/分时段/订阅钱包）、成本感知选路、账号池（multi-key）轮询、被动配额观测**。前两者已立项（design 04 + cost-aware roadmap）；账号池与被动观测建议作为后续 roadmap 补充。分时段定价在全部竞品中均无原生实现（new-api 计费表达式可间接模拟），是差异化能力。

## 1. Context / Background

回答三个问题：
1. nop-ai-gateway 当前实现到什么程度？
2. 对比 `~/ai` 下的 AI 网关参考项目还缺什么，哪些能靠配置扩展补齐？
3. 「订阅额度有限 + 分时段不同价格 → 按 (user, model) 从多个可用后端选一个」如何落地？

本轮已完成：参考项目全量 `git pull` 更新 + 6 个新项目克隆（详见 §2）；分析结论已收敛进
`ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D1-D10）
与 `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C1-C8）。

## 2. 参考项目清单与更新状态（2026-12-25）

**存量项目（本轮已 `git pull --ff-only` 更新成功）**：`~/ai/gateway/` 下 apisix、freellmapi、go-openai-router、higress、kong、new-api、one-api、ai-router；以及 `~/ai/` 下 helicone、geekai、cc-switch、TokenHub。
**更新失败（网络/认证原因，本地版本保持 2026-07~2026-08 快照）**：litellm（两份 clone，github 连接超时）、octafuse-gateway、mcp-gateway；token-hub2（远端要求认证，疑似仓库转私有/迁移）。
**本轮新克隆（`~/ai/gateway/` 下，均为 2026-12 活跃项目）**：

| 项目 | Stars | 最新 commit | 语言 | 定位 |
|---|---|---|---|---|
| tbphp/gpt-load | 7,277 | 2026-12-21 | Go | 多渠道多凭据调度 + 订阅账号渠道 + 倍率计费（与本需求最匹配） |
| agentgateway/agentgateway | 7,047 | 2026-12-24 | Rust | CNCF 沙箱，xDS/K8s + LLM/MCP/A2A 代理，策略模型分层 |
| Portkey-AI/gateway → `portkey-gateway` | 13,565 | 2026-05-25 | TS | config-as-request 路由 DSL（fallback/loadbalance/on_status_codes），开源版无计费 |
| theagentrouter/agent-router（原 envoyproxy/ai-gateway） | 2,562 | 2026-12-25 | Go | Envoy Gateway 扩展，CRD 声明式 AI 路由 |
| yym68686/uni-api | 1,279 | 2026-12-25 | Rust（Python 重写） | YAML 配置驱动，per-key 调度算法 + quota 冷却切换 |
| MartialBE/one-hub | 2,895 | 2026-02-20 | Go | one-api 增强版，三级倍率体系（⚠️ 已停更 10 个月，仅作计费模型参考） |

## 3. nop-ai-gateway 现状（代码锚点）

owner doc：`docs-for-ai/03-modules/nop-ai-gateway.md`。核心资产：

| 能力 | 状态 | 锚点 |
|---|---|---|
| 双形态部署（网关拦截器 + 本地 IChatService 适配器） | ✅ | `AiGatewayFailoverInterceptor` / `ChatServiceFailoverAdapter` |
| 流式透明 failover（首段缓冲窗口 + 重订阅） | ✅ | `FailoverStreamFlow` + `BufferedStreamingPublisher`（共享 `BoundedWindowBuffer`） |
| 错误分类→切换（429/402/401/5xx/超时），双源归一化 | ✅ | `LlmErrorClassifier` + `errorMappings` |
| 熔断（provider:model 粒度）+ 冷却探活 + 并发限流（跳过语义） | ✅ | `ThresholdBreaker` / `ConcurrencyRegistry` |
| 模型类路由组 + 可插拔选择策略（默认/规则 DSL） | ✅ | `ModelClassRouter` / `ISelectionStrategy`（`ISelectionStrategy.java:35` 接口契约） |
| 五 dialect 双向 wire 转换（openai/anthropic/gemini/ollama/responses） | ✅ | `AiDialectBackendMessageConverter` + `ILlmDialect` |
| 虚拟 key / JWT 鉴权链 + (user, model) 凭据解析 + 候选授权过滤 | ✅ | `IGatewayTokenResolver` 链 / `IUserModelCredentialResolver`（`nop_ai_user_account`） |
| per-user 用量记账 + 虚拟 key 配额预检（totalTokens、固定栅格窗） | ✅ | `UsageQuotaManager`（D1/D2/D3；进程内近似，§3.7） |
| 审计日志 + 管理面（key 自助生成/用量报表） | ✅ | `AiAuditGatewayInterceptor` / `NopAiGatewayToken__generateToken` |
| micrometer 指标族 `nop.ai.gateway.failover.*` | ✅ | `FailoverMetricsImpl` |
| Channel 消息网关（Feishu）+ 扫码登录编排 | ✅ | `IChannelConnector` / `ChannelLoginScanProcessor` |
| **计费/定价面（单价、倍率、分时段）** | ❌ | 无 |
| **订阅钱包/周期额度（credit 计量）** | ❌ | 仅 token 级 `quotaLimit`（totalTokens，无周期重置） |
| **成本/预算感知选路** | ❌ | 策略接口就绪（`ISelectionStrategy`），无成本视图 |
| **账号池 multi-key 轮询/冷却** | ⚠️ 部分 | `<accounts>` 声明序账号链 + 熔断/并发跳过，无加权轮询与 per-key 状态机 |
| **被动配额观测（上游额度采样）** | ❌ | 仅依赖上游 429/402 被动触发 |

## 4. 竞品功能矩阵（证据为本地代码 file:line，详见 §6 来源）

| 机制 | nop-ai-gateway | litellm | new-api | one-api | helicone | gpt-load | uni-api | portkey | one-hub |
|---|---|---|---|---|---|---|---|---|---|
| 权重路由 | ✗（声明序） | ✓ | ✓（weight+10） | ✗ | ✗ | ✓（weighted_mix） | ✓（WRR/lottery） | ✓ | ✓ |
| 优先级分层 + 重试降级 | ✓（模型类候选 + provider 链） | ✓ | ✓（跨组 fallback） | ✓ | ✗ | ✓（priority 推进） | ✓（fixed_priority） | ✓（fallback 链） | ✓ |
| 成本/延迟感知选路 | ✗（接口就绪） | ✓（cost/latency/least-busy/usage） | ✗ | ✗ | ✗ | ✗（倍率计费） | ✗ | ✗ | ✗ |
| cooldown（失败计数+定时恢复） | ✓（ThresholdBreaker 三态+探活，超多数竞品） | ✓（allowed_fails+冷却） | ✗（转禁用/启用） | ✗ | ✗ | ✓（含按模型冷却） | ✓（quota 冷却 6h） | — | — |
| 会话亲和（affinity） | ✗ | ✗ | ✓（fork 特色） | ✗ | ✗ | ✓ | ✗ | ✗ | ✗ |
| 计费：单价/倍率 | ✗（仅 tokens 计数） | ✓ USD 单价表 | ✓ model×completion×group×cache 倍率 | ✓ model×group | 仅核算不扣费 | ✓ 冻结倍率+nanoUSD 整数 | ✓ | ✗（闭源企业版） | ✓ 三级倍率 |
| **分时段定价** | **✗（已立项 design 04）** | ✗ | ✗（计费表达式可间接模拟） | ✗ | ✗ | ✗（倍率+定时任务可实现） | ✗ | ✗ | ✗ |
| 订阅额度（周期重置） | ✗（token 配额无周期） | 部分（budget 周期） | ✓ 订阅项 OR 钱包 | ✗ | ✓ org 钱包（无订阅） | ✓ 订阅账号渠道+被动配额 | ✓ quota 周期冷却 | — | ✓（兑换/支付） |
| 配额执行点 | 预检（token 闸）+ 响应后记账 | 前预检 + 后回写 | 前预扣 + 后结算 | 前预扣 + 后结算 | 前限流 + 后日志 | 前估算限额 + 后结算 | 前预检 + 冷却切换 | — | 前预扣 + 后结算 |
| 账号池 multi-key 轮询 | ✗（声明序账号链） | ✗（多 deployment） | ✓（random/polling + per-key 状态） | ✗ | ✗ | ✓（订阅凭据池） | ✓（api_key 轮换） | ✗ | ✓ |
| 虚拟 key→用户→模型范围 | ✓（scope/user_account/entitlement，优于多数竞品的声明完整性） | ✓（key+team+per-model RPM/TPM） | ✓（ModelLimits+group） | ✓ | ✓ | ✓（AccessKey→分组→渠道） | ✓（per-key model 白名单） | — | ✓ |
| 流式透明 failover（窗口内重订阅） | ✓（唯一做到「窗口内零感知重订阅」者，litellm/new-api 均为整请求重试） | ✗（请求级重试） | ✗ | ✗ | ✗ | ✗ | ✗ | 部分 | ✗ |
| 可观测性 | ✓ 指标族+审计日志 | ✓（丰富） | ✓ | 基本 | ✓（最强，ClickHouse） | ✓ 内嵌 UI | ✓ | — | ✓ |

## 5. 缺口结论：缺什么、怎么补

### 5.1 可通过**配置扩展**补齐的（本仓机制已就绪）

| 缺口 | 补法 | 依据 |
|---|---|---|
| 成本排序之外的个性化选路（如闲时优先指定后端） | `RuleBasedSelectionStrategy` 规则 DSL 已可读 health 视图——补 cost 视图入参即可用规则表达，无需新 Java 策略 | `RuleBasedSelectionStrategy`（输入视图扩展，roadmap C6） |
| 每 key 级限流（RPM/TPM 分桶） | 既有 `AiRateLimitGatewayInterceptor` token bucket，per-route/per-key 配置即可 | nop-gateway 拦截器链 |
| 新 provider/协议接入 | `ILlmDialect` 新实现 + `{provider}.llm.xml` 账号配置，纯配置+一个类 | llm.xdef `<accounts>` |
| 权重/优先级粗粒度 | 模型类候选声明顺序即优先级；`NopAiUserAccount.priority` 已有字段 | `nop_ai_user_account.priority` |

### 5.2 需要新开发面（已立项，roadmap C1-C8）

1. **计费定价面 + 分时段倍率**（D1/D3）：全矩阵 16 项目无原生实现，new-api 计费表达式/gpt-load 冻结倍率是最近的间接参照；本仓以 `ai-pricing.xdef` 静态配置面落地，热更新走模型缓存。
2. **订阅钱包（credit 计量 + 周期重置）**（D2/D4）：new-api「订阅项 OR 钱包」+ `NormalizeResetPeriod` 为蓝本；token 闸保留，钱包闸后置串联。
3. **预算感知选路**（D5/D6）：`CostAwareSelectionStrategy` 实现 `ISelectionStrategy`（接口零改动），健康永不次位于成本；litellm cost-based-routing 是行为参照。
4. **被动配额观测**（gpt-load `passive_quota.go` 模式）：从上游响应/WS 采样订阅余额，驱动候选剔除与冷却——**建议补入 roadmap 作为 C9 候选项**，它是「订阅额度有限」的最佳运行时感知机制，比等 429 更早。
5. **账号池 multi-key 轮询**（new-api `MultiKeyPollingIndex` / uni-api 轮换）：现有声明序账号链在账号数多时退化；加权轮询 + per-key 状态机建议随 C 系列后续 plan 评估。
6. **会话亲和**（gpt-load affinity / new-api channel affinity）：按会话计额度的订阅型上游（Codex/Claude OAuth 类）是刚需，进演进项。

### 5.3 不可借鉴/不采纳

- K8s/Envoy 系（agentgateway、agent-router）：架构形态与本仓单体 Java 网关不匹配，仅借鉴其策略模型分层（policy-core 与执行面分离）思路。
- portkey 开源版：无多用户/计费（闭源企业版承载），半活跃，仅借鉴声明式 fallback DSL 语义。
- one-hub：已停更，仅作三级倍率数据模型参考。
- Cloudflare AI Gateway：核心闭源，不可参照。

## 6. 主要证据来源（file:line）

**竞品**（子代理本地取证，本轮更新后快照）：
- litellm `types/router.py:748-760`（策略枚举）、`router_utils/cooldown_cache.py:64`、`proxy/auth/user_api_key_auth.py:188-226`（budget 预检）
- new-api `model/ability.go:64-137`（优先级+加权随机）、`model/subscription.go:309-344`（周期重置）、`service/quota.go:413`（订阅 OR 钱包）、`model/channel.go:242-280`（multi-key 轮询）、`setting/ratio_setting/*`（倍率）
- one-api `model/ability.go:22-48`、`relay/billing/billing.go:23`
- helicone `worker/src/lib/ai-gateway/AttemptBuilder.ts:35-65`
- gpt-load `internal/subscription/passive_quota.go:11-48`、`internal/pricing/price_multiplier.go:12-44`、`internal/scheduler/scheduler.go:105-220`
- uni-api `src/routing/planner.rs:28`、README.md:402-425（quota 冷却切换）
- one-hub `model/pricing.go:548`、`model/user_group.go:103`

**本仓**：`docs-for-ai/03-modules/nop-ai-gateway.md`、`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/{routing,credential,usage}/*.java`、`nop-ai/model/nop-ai.orm.xml`（`NopAiGatewayToken`/`NopAiUserAccount`/`NopAiUsageAggregate` 实体定义）、`ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md`。

## 7. Conclusion / Decision

现状结论与补齐路径已收敛：设计决策见 `ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`，落地顺序见 `ai-dev/backlog/ai-gateway-cost-aware-routing-roadmap.md`（C1 定价面 → C2 记账 → C3 钱包 → C4 预算闸 → C5 成本策略 → C6 规则视图 → C7 管理面 → C8 回归收口）。后续工作由上述 design + roadmap 接手，本报告 Status 置 resolved。
