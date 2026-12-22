# 2669 WI1 - 多用户接入设计文档完善

> Plan Status: completed
> Last Reviewed: 2026-12-22
> Source: ai-dev/backlog/ai-gateway-multi-user-routing-roadmap.md（WI1）
> Related: ai-dev/design/nop-ai-gateway/01-architecture.md, ai-dev/design/nop-ai-gateway/02-account-failover-requirement.md, ai-dev/backlog/nop-ai-gateway-failover-roadmap.md

## Purpose

完成路线图 WI1：新增多用户接入设计文档（三 SPI 契约、拦截器挂载链、wire 编解码边界、Responses 语义子集声明、部署约束、安全要点），并同步 `docs-for-ai/03-modules/nop-ai-gateway.md` owner doc。

## Current Baseline

- `AiAuthGatewayInterceptor`（`nop-service-framework/nop-gateway/src/main/java/io/nop/gateway/core/interceptor/AiAuthGatewayInterceptor.java`）是静态 Bearer key 白名单（fail-closed，空集合拒绝全部），是 WI4 要替换的鉴权点。
- 凭证解析无 user 维度：`nop-ai/nop-ai-service/src/main/java/io/nop/ai/service/infra/AiModelCredentialResolverImpl.java` 按 provider+model 二元解析。
- nop-ai-gateway 已有 failover/routing/channel 能力与 `NopAiGatewayErrors` 错误码形态（`nop-ai/nop-ai-gateway/src/main/java/io/nop/ai/gateway/login/NopAiGatewayErrors.java`）；无任何 HTTP 入口端点。
- `ai-dev/design/nop-ai-gateway/` 目前只有 01-architecture 与 02-account-failover-requirement；03 号多用户设计文档不存在。
- `docs-for-ai/03-modules/nop-ai-gateway.md`（329 行）为 owner doc，尚无多用户接入节。

## Goals

- `ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md` 落地并通过 1 轮独立设计评审（Blocker/Major 清零）。
- owner doc 增补多用户接入节（链接 design，≤3 行摘要，SSOT 不复制状态）。
- 设计与 `02-account-failover-requirement.md` 缺口清单对账无新增矛盾。

## Non-Goals

- 不实现任何代码（WI2–WI7 的实现不在本计划）。
- 不重做 failover/模型类路由本体（owner：failover roadmap）。
- 不做 Keycloak 侧改造；多实例共享状态集中化只在设计中作部署约束声明。

## Execution Plan

### Phase 1 - 设计文档落地

Status: completed
Targets: `ai-dev/design/nop-ai-gateway/03-multi-user-access-design.md`, `ai-dev/design/nop-ai-gateway/README.md`

- Item Types: `Feature | Decision`

- [x] 撰写 03-multi-user-access-design.md：三个 SPI（`IGatewayTokenResolver` / `IUserModelCredentialResolver` / `IUserModelEntitlement`）契约与 fail-closed 失败语义、错误码走 `NopAiGatewayErrors` 规范形态
- [x] 拦截器挂载链与 gateway.xml 装配示例（沿用 MOUNT CONTRACT：bean 注册≠生效）
- [x] wire 编解码边界 + Responses 前端语义子集声明（server state / previous_response_id / encrypted reasoning 跨方言不保留，同方言透传保留）
- [x] 缓存与失效（token→user、user+model→credential TTL 键）、多实例部署约束声明
- [x] 安全要点：虚拟 key 只存 hash、token 不落日志、401/403 统一出口
- [x] README.md 阅读顺序表增补 03 号文档行

Exit Criteria:

- [x] 设计文档包含上述全部六类内容，遵循 `ai-dev/design/00-design-writing-guide.md`（规范性形态：无时间演化、有决策+理由+拒绝了什么）
- [x] 三个 SPI 接口名、职责、失败语义可从文档直接推导为实现契约（接口名+职责为 design 层表达，无实现代码）
- [x] 独立子 agent 设计评审 1 轮完成，`[Blocker|Major]` 清零，发现项已修复
- [x] 与 `02-account-failover-requirement.md` 对账无新增矛盾
- [x] No code change：本 Phase 无构建验证要求（纯文档）
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - owner doc 同步

Status: completed
Targets: `docs-for-ai/03-modules/nop-ai-gateway.md`

- Item Types: `Feature`

- [x] 增补多用户接入节：链接 03 号设计文档，≤3 行摘要，注明「以 design 为准」

Exit Criteria:

- [x] owner doc 增补节存在且不复制设计细节（SSOT：细节只住 design）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] Phase 1 / Phase 2 Exit Criteria 全部勾选
- [x] 设计评审与独立 closure audit 证据已写入本文件 Closure 段
- [x] 纯文档计划：无构建验证要求；doc link checker 0 error
- [x] roadmap `Work Item Status` 中 WI1 状态按流转规则更新（todo→planned 由 draft review 通过触发；本计划关闭不等于 WI1 done）
- [x] 独立子 agent closure-audit 已完成并记录证据

## Non-Blocking Follow-ups

- （预留）WI2–WI7 执行计划另行起草，不属本计划。

## Closure

Status Note: WI1 设计交付物（03-multi-user-access-design.md + README 索引行 + owner doc 摘要节）全部落地；2 轮独立设计评审通过（Blocker/Major 清零，R2 pass 可转 active）；APPROVED-with-corrections 的 2 项修正（roadmap L54 过期"尚待创建"表述、R2 结果落账）已完成后关闭。roadmap WI1 保持 `planned`，待 WI1 实施路径独立 closure audit 后转 `done`。
Completed: 2026-12-22

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2669（独立子 agent，fresh session）
- Audit Session: closure-audit-2669
- Evidence:
  - Phase 1 全部 6 条 Exit Criteria PASS（设计文档六类内容齐全、SPI 契约可推导、R1 评审 Blocker/Major 清零、与 02 文档对账无矛盾、No code change、daily log 已更新）
  - Phase 2 全部 3 条 Exit Criteria PASS（owner doc ≤3 行摘要不复制细节、check-doc-links --strict 退出码 0、daily log 已更新）
  - Closure Gates 全部 PASS；`node ai-dev/tools/check-plan-checklist.mjs` 退出码 0
  - Live repo 锚点抽查一致：gateway.xdef:99-105（interceptors 顶层 + id/bean + match path）、AiAuthGatewayInterceptor（fail-closed + maskKey）、ConcurrencyRegistry 键 (provider, accountKey)、NopAiGatewayErrors 错误码形态
  - SSOT 检查：状态只住 roadmap status block；owner doc 不复制细节；设计规范性形态无日期
  - APPROVED-with-corrections 两项修正（roadmap L54、R2 落账）已在本关闭变更内完成
  - Deferred 项分类检查：无 in-scope live defect 被降级；Non-Blocking Follow-ups 仅 WI2-WI7 successor plans
