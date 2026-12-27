# AI 网关分时段计价与预算感知选路路线图（Cost-Aware Pricing & Routing）

> **设计权威**：`ai-dev/design/nop-ai-gateway/04-cost-aware-pricing-and-selection-design.md`（D1-D10 决策）
> **前置资产**：`ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md`（token 鉴权/凭据 SPI/配额执行已落地部分）、`ai-dev/backlog/nop-ai-gateway-failover-roadmap.md`（模型类路由/选择策略/流式 failover，本图不重复其范围）
> **竞品证据**：`ai-dev/analysis/2026-12/2026-12-25-ai-gateway-competitor-compare.md`（litellm/new-api/one-api/helicone + 新调研项目）
> **Last updated**：2026-12-25（v1 初版）

## Purpose

让 nop-ai-gateway 在多用户接入（token → userId → per-user 授权后端）之上支持：
（1）per-(provider,model) 分时段定价配置面；（2）per-user 订阅钱包（周期额度，credit 计量）；
（3）预算感知的后端选择策略——在每个用户可用的后端集合内，按时段成本选一个且预算可覆盖。
零回归：不配置价格表/钱包时网关行为与现状一致。

复用边界（不重建）：

- 候选集与游走：`ModelClassRouter` + `ISelectionStrategy`（接口零改动，新增策略实现）
- per-user 授权：`IUserModelCredentialResolver` / `IUserModelEntitlement`（03-design WI5，不动）
- 配额执行骨架：`UsageQuotaManager`（token 闸保留，扩展 credit 折算与钱包闸）
- 配置面机制：xdef + VFS pricing 配置文件（文件名以 ai-pricing.xdef 注释为准）+ 模型缓存热更新（model-class 同机制）
- 记账出口：failover `recordSuccess` 同位出口 + 审计拦截器（加字段，不改挂载链）

## Status values

合法 token：`todo` / `planned` / `done`。流转：draft review 通过 → `todo` 改 `planned`；独立 closure audit 通过 → `planned` 改 `done`。

## Work Item Status

> **全文件唯一的动态状态区。更新状态只改这里。**
> 格式约束：状态必须是该行**最后一个反引号 token**。

- **C1** 定价配置面：`ai-pricing.xdef`（provider/model → 输入/输出单价 + slot 倍率表 + days/时区）+ VFS 解析 helper（落 nop-ai-core，model-class 先例）+ 热更新（模型缓存 check-changed）+ 缺表候选零回归直通（设计 D1/D3）：`done`
- **C2** credit 折算与记账：`UsageQuotaManager.recordUsage` 扩展（响应时点 slot 折算 credit）+ `nop_ai_usage_aggregate` 加列 `costCredit`（ORM 加性变更，plan-first）+ 审计日志 `costCredit` 字段（设计 D8）：`done`
- **C3** 订阅钱包：`NopAiQuotaWallet` 实体（`(userId, periodType, periodStart)` 唯一键，creditLimit/creditUsed；ORM 模型 plan-first）+ day/month/fixed 周期折算 + 进程内近似计数（惰性初始化，§3.7 同口径）（设计 D4）：`done`
- **C4** 预算闸与错误 wire：预检快路径双闸（token 闸 → 钱包闸）+ 预估成本粗判（chars-per-token / output-tokens 配置）+ `nop.err.ai.gateway.credit-exceeded` 错误码 + insufficient_quota wire 复用 + 指标 `nop.ai.gateway.cost.*`（设计 D5/D9）：`done`
- **C5** CostAwareSelectionStrategy：`ISelectionStrategy` 新实现（授权×健康×预算×成本排序，健康永不次位于成本）+ `IModelClassHealth` cost 视图扩展（可选标量，null = 无价格透明）+ `quotaUnit=credit` 配置键面 + 总开关 `nop.ai.gateway.cost.enabled`（设计 D2/D6/D10）：`done`
- **C6** 规则策略成本视图：RuleBasedSelectionStrategy 输入视图扩展（slot 倍率/钱包余量对规则 DSL 可见），支持「闲时优先走 X」类规则（设计 D6）：`done`
- **C7** 管理面：钱包 CRUD + 余额查询页（AMIS）+ 虚拟 key `quotaUnit` 字段 + 价格表校验页（重叠 slot / 负倍率 fail-fast）（设计 D4/D10）：`done`
- **C8** 全链回归 + docs-for-ai 同步：cost 开/关两形态矩阵（无价格表 / 有价格表无钱包 / 全配三态 × 流式/非流式）、`check-doc-links --strict`、owner doc `nop-ai-gateway.md` 成本节 + INDEX/source-anchors 回填：`done`
- ★ **Milestone: 分时段计价 + 预算感知选路落地**（C1-C8 全部 done）：`done`
- **C9** `/v1/responses` OpenAI Responses API 外部入口 R1 最小可用（设计权威 `ai-dev/design/nop-ai-gateway/05-responses-entry-design.md`）：gateway.xml route 声明 `backendMessageConverter="RESPONSES_ENTRY"`（bean-name 约定扩展点，零平台代码）+ 拦截器链复用 `/v1/**`（auth/双闸/error-wire 零改动继承）+ backend=responses 近透传（非 responses fail-loud）+ 错误 wire 复用 OpenAiErrorWire/unwrap seam + 流式/非流式 + usage 记账归一（design 05 D5 形态差异核实项为验收断言）+ 成本语义继承 e2e；R2 转译/R3 多模态 parts 不进本 WI：`done`
- **C10** 图片（vision）多模态输入支持：ResponsesDialect `input_image` 双向修复（请求侧静默丢弃 Fix + 输出侧编码）+ 双入口（chat completions / responses）图片透传 stub e2e + **真实 llama-server（mmproj vision）双入口 live 验证**（design 05 R3 激活，design 05 为权威）：`planned`

## 演进项（不进本图 Work Items，设计 §六 owner）

预算预留两阶段（严格不超卖）、价格表推送面、用户组折扣倍率、成本感知路由组自动构建。
Responses 入口 R2：backend=openai 转译（多事件枚举绕过 merge 压缩）+ buildStreamChunk 事件集补齐（in_progress/failed/incomplete、sequence_number/item.id）；R3：多模态 parts（input_image/input_audio/file）。

## Framework / platform reuse

| Capability | Provider | Notes |
| --- | --- | --- |
| 候选游走/饱和语义 | `ModelClassRouter` + `ISelectionStrategy` | 接口零改动，只新增策略实现 |
| per-user 授权 | `IUserModelCredentialResolver`（`nop_ai_user_account`） | 不动；授权口径与预算口径分离（设计 D7） |
| 配额闸骨架 | `UsageQuotaManager.checkQuota` 快路径 | token 闸保留，钱包闸后置串联 |
| 时段窗口折算 | `windowStartOf` 固定栅格先例 | slot 判定复用同一「对齐 + 区间命中」思路（HH:mm 而非 epoch 栅格） |
| 配置热更新 | 模型缓存 check-changed（`ResourceCacheEntry` 直连门） | pricing 配置面同 model-class 机制 |
| ORM 加列/加表 | nop-ai/model `nop-ai.orm.xml`（codegen） | 加性变更，plan-first 保护域 |
| 错误 wire 出口 | `OpenAiGatewayErrorResponseMapper` insufficient_quota 专用分支 | 复用，新增 error code 同 wire 形态 |
| 指标装配 | micrometer + `ioc:default` bean 纪律（`nopAiFailoverMetrics` 先例） | `nop.ai.gateway.cost.*` 族 |

## 竞品机制参照（摘要，证据见 analysis 报告）

| 机制 | 参照项目 | 采纳裁定 |
| --- | --- | --- |
| 模型倍率 × 分组倍率计费 | new-api / one-api（model ratio, group ratio, completed ratio） | 采纳其「单价表 + 倍率」口径（D1/D2）；分组倍率进演进项 |
| 闲时折扣定价 | DeepSeek 官方闲时半价（new-api 已支持按时段倍率） | 采纳为 price slot 一等公民（D3） |
| 钱包/额度周期重置 | new-api 令牌额度 + 用户余额、litellm budget per key/team | 采纳 per-user wallet 周期语义（D4）；多实例近似性沿用 §3.7 |
| cost-aware routing（latency/cost budget） | litellm Router（cost-based routing / budget）、portkey gateway | 采纳「成本为选择因子之一，健康优先」排序（D6） |
| per-key/user 预算预检 + 响应后结算 | litellm budget、helicone 事后归集 | 采纳预检粗判 + 响应后结算（D5/D8）；预留两阶段 deferred |

## Notes

- 本文件是状态索引与粗粒度分解，不是执行计划；每个 `todo` 由执行 plan 拥有。
- ORM 结构变更（C2 加列 / C3 加表）属 Protected Area plan-first：plan 阶段须给 owner doc + 迁移说明。
- 成本维度不参与熔断/错误分类（设计 §五 边界）；失败切换语义完全沿用 failover roadmap。
