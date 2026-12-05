# 2608 FT1.2/FT5 观测面板与时间旅行整合（flux 侧，MR3）

> Plan Status: draft
> Last Reviewed: 2026-12-05
> Source: `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md` FT1.2/FT5.1/FT5.2/FT5.3 · flux 设计 `docs/research/2026-11-17-flux-devtools-design.md` §5/§7/§10.3（nop-chaos-flux 仓库）· 后端承接面 plan 2603（spansQuery 数据面）/2606（会话合并）已 approved-closure
> Related: plan 2606（协议 v1.1 + span 归集后端面已就绪）

## Purpose

MR3（面板呈现）：flux 面板把后端 span/归因接入时间旅行——Timeline 双泳道完善（前端段 + 后端 span 段 + 点击互跳）、Why 面板归因链延伸到服务端异常摘要、Console v2 挂 DevSession/Bundle 入口。工作区 = nop-chaos-flux 仓库 `packages/nop-debugger`（该包无其他会话未提交改动；`apps/playground` 有其他会话工作面，本计划不触碰）。

## Current Baseline（2026-12-05 flux 仓库 live 实测）

- `panel/gateway-lanes.tsx` 已有 `GatewaySpanLanes`（消费 `correlate.spansQuery`：span 列表 + duration 条 + droppedSpanCount 提示），已挂入 `timeline-tab.tsx` 事件行（`event.interactionId` 存在时）——**半双泳道**（span 内联在事件下，非独立泳道），点击互跳未做。
- `gateway-controller.ts` 已实现 `spansQuery(interactionId)` RPC 面。
- Why 面板 seam：`automation.ts` `explainNodeFailure` + `types-explanations.ts` `NopNodeFailureExplanationData {failureType, eventId, summary, hints, relatedEventIds}`——**无 gateway span 归因注入**。
- Console v2（flux-bundle 应用，E4 已落地历史 run/诊断页/视觉画廊）未挂 DevSession/Bundle 入口（FT5.3）。
- flux 测试基建：vitest + panel.test.tsx 组件测试先例（无浏览器依赖即可验证面板行为）。

## Goals

- FT5.2：`explainNodeFailure` 归因链延伸——失败节点关联 interactionId 时，经 spansQuery 拉取服务端 span，`errorSummary` 注入 hints（`gateway-span:<service>:<errorSummary>` 形态），面板渲染。
- FT1.2 收尾：Timeline 事件行与 span 泳道点击互跳（点击 span 高亮对应事件/反向）。
- FT5.1：并行分支折叠展示（同操作多请求聚合，clientSeq/serverSeq 对齐显示）。
- FT5.3：Console v2 挂录制 Bundle/DevSession 历史入口（范围以现有 Console v2 页面结构能承接为限；不能承接则裁定移出并记录）。

## Non-Goals

- Java 侧任何改动（后端承接面已就绪）。
- `record.event` 实时推送（FT6.3 已裁定暂不扩展）。
- 面板视觉重设计。

## Scope

### In Scope

- nop-chaos-flux `packages/nop-debugger/src/panel/*`（timeline-tab / gateway-lanes / node-tab / types-explanations / automation seam）+ vitest 测试。
- nop-chaos-flux flux-bundle Console v2 页面（FT5.3，若裁定可承接）。

### Out Of Scope

- nop-entropy 仓库 Java 面；`apps/playground`（其他会话工作面）；协议变更。

## Execution Plan

### Phase 1 — Why 面板 span 归因（FT5.2）+ 点击互跳（FT1.2 收尾）

Status: planned
Targets: `packages/nop-debugger/src/panel/gateway-lanes.tsx`、`node-tab.tsx`、`automation.ts`（seam 只读扩展）

- Item Types: `Feature`

- [ ] FT5.2：失败节点带 interactionId 时，Why 面板经 spansQuery 注入服务端归因 hint（`gateway-span:<service>:<errorSummary>`；无 errorSummary 的 span 注入 `gateway-span:<service>:ok`；查询失败静默降级为无 hint——不影响既有归因）
- [ ] FT1.2：点击 span 行高亮/滚动到对应 timeline 事件；点击事件展开/收起其 span 泳道（互跳）
- [ ] vitest：hint 注入（有/无 errorSummary/查询失败三路径）、互跳行为（组件测试）

Exit Criteria:

- [ ] 归因 hint 三路径测试绿；既有 automation/panel 测试零回归
- [ ] 互跳组件测试绿
- [ ] flux 仓库 `pnpm vitest run`（nop-debugger 包）全绿
- [ ] flux 侧 commit（不触碰 apps/playground）+ `ai-dev/logs/` 条目

### Phase 2 — 并行分支折叠（FT5.1）

Status: planned
Targets: `packages/nop-debugger/src/panel/timeline-tab.tsx`、`event-groups.ts`

- Item Types: `Feature`

- [ ] 同操作多请求聚合行（折叠展示 count + clientSeq/serverSeq 范围对齐显示；展开见明细）
- [ ] vitest：聚合分组/展开明细

Exit Criteria:

- [ ] 折叠展示测试绿；既有 timeline 测试零回归
- [ ] flux 侧 commit + `ai-dev/logs/` 条目

### Phase 3 — Console v2 入口整合（FT5.3）

Status: planned
Targets: flux-bundle Console v2 页面

- Item Types: `Feature`

- [ ] 勘察 Console v2 页面结构能否承接 DevSession/Bundle 历史入口；可承接 → 挂线（历史录制 bundle 列表 + 打开详情）；不可承接 → 裁定移出（记录 successor，roadmap FT5.3 标注）
- [ ] vitest（可承接路径）

Exit Criteria:

- [ ] 承接落地测试绿 或 裁定移出记录完备
- [ ] flux 侧 commit + `ai-dev/logs/` 条目

## Closure Gates

- [ ] 所有 Phase Exit Criteria 全部勾选
- [ ] 无 in-scope live defect / contract drift 被降级
- [ ] owner docs：flux 侧面板文档（如 flux 仓库有对应 owner doc）同步；本仓 roadmap FT1.2/FT5 由 coordinator 收口
- [ ] 独立子代理 closure-audit 完成并记录证据
- [ ] **Anti-Hollow Check**：归因 hint/互跳/折叠为组件运行时行为断言（vitest render），非仅类型存在
- [ ] flux nop-debugger 包 vitest 全绿
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

（无——预设不延期；FT5.3 若勘察后不可承接则按 Phase 3 裁定移出并记录 successor。）

## Non-Blocking Follow-ups

- 面板视觉打磨（间距/配色与既有设计系统对齐细节）。

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent:
- Evidence:

Follow-up:
