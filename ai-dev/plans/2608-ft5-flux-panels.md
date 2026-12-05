# 2608 FT1.2/FT5 观测面板与时间旅行整合（flux 侧，MR3）

> Plan Status: active
> Last Reviewed: 2026-12-05（R2 复审通过：Phase 2 字段口径修订（attempt+时间戳，Major）+ FT5.2 interactionId 派生补注；R1：1 Blocker 修订——FT5.2 异步承载改为面板侧 GatewayFailureAttribution 组件（explainNodeFailure 同步 API 零变更）+ 注入/渲染落点更正；M1/M2 落点更正（node-tab 为挂载点、Console v2 实际在 flux-test-server/console））
> Source: `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md` FT1.2/FT5.1/FT5.2/FT5.3 · flux 设计 `docs/research/2026-11-17-flux-devtools-design.md` §5/§7/§10.3（nop-chaos-flux 仓库）· 后端承接面 plan 2603（spansQuery 数据面）/2606（会话合并）已 approved-closure
> Related: plan 2606（协议 v1.1 + span 归集后端面已就绪）

## Purpose

MR3（面板呈现）：flux 面板把后端 span/归因接入时间旅行——Timeline 双泳道完善（前端段 + 后端 span 段 + 点击互跳）、Why 面板归因链延伸到服务端异常摘要、Console v2 挂 DevSession/Bundle 入口。工作区 = nop-chaos-flux 仓库 `packages/nop-debugger`（该包无其他会话未提交改动；`apps/playground` 有其他会话工作面，本计划不触碰）。

## Current Baseline（2026-12-05 flux 仓库 live 实测）

- `panel/gateway-lanes.tsx` 已有 `GatewaySpanLanes`（消费 `correlate.spansQuery`：span 列表 + duration 条 + droppedSpanCount 提示），已挂入 `timeline-tab.tsx` 事件行（`event.interactionId` 存在时）——**半双泳道**（span 内联在事件下，非独立泳道），点击互跳未做。
- `gateway-controller.ts` 已实现 `spansQuery(interactionId)` RPC 面。
- Why 面板 seam：`explanations-failure-async.ts:39` `explainNodeFailure` 为**同步**实现（hints :146-150 同步拼出；`automation.ts` 仅委派装配，`controller.ts:284-285` 接线）——**无 gateway span 归因**；且现状无任何 panel .tsx 渲染 hints（hints 仅被 nop-debugger-ai 工具消费）。
- `spansQuery` 为异步 WSS RPC（gateway-lanes.tsx:16 useEffect+Promise 消费先例）——异步归因不能注入同步 hints 数组，需面板侧异步区块承载（R1 Blocker B1 裁定方案）。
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
- nop-chaos-flux `packages/flux-test-server/src/console/*`（Console v2 实际所在包）。

### Out Of Scope

- nop-entropy 仓库 Java 面；`apps/playground`（其他会话工作面）；协议变更。

## Execution Plan

### Phase 1 — Why 面板 span 归因（FT5.2）+ 点击互跳（FT1.2 收尾）

Status: completed
Targets: `packages/nop-debugger/src/panel/gateway-failure-attribution.tsx`（新增）、`gateway-lanes.tsx`（查询模式复用）、`node-tab.tsx`（挂载点，R1 M1 更正——非 Why 渲染处）、`timeline-tab.tsx`

- Item Types: `Feature`

- [x] FT5.2 interactionId 派生落地（recentEvents 首个非空 + panel.tsx gateway prop）：node-tab 无 interactionId prop——从 `nodeDiagnostics.recentEvents`（NopDebugEvent.interactionId?）取节点最近失败 api/abort 事件的 interactionId；gateway 实例经 panel.tsx 新增 prop 传入（TimelineTab 已有 `gateway={props.controller.gateway}` 先例）
- [x] FT5.2 GatewayFailureAttribution 组件落地（异步承载 + 三路径降级；explainNodeFailure 同步 API 零变更）：新增 `GatewayFailureAttribution` 面板组件——异步承载（仿 gateway-lanes 的 useEffect + spansQuery 模式），节点详情（node-tab 挂载点，interactionId 存在时）渲染服务端归因（service / errorSummary / durationMs；查询失败静默降级为不渲染）。**不改 `explainNodeFailure` 同步 API**（hints 同步语义与自动化契约零变更—— hints 消费面 nop-debugger-ai 工具不受影响）
- [x] FT1.2 互跳：span 行可点击（含键盘可达性）→ 高亮宿主事件；事件展开/收起泳道为既有语义
- [x] gateway-failure-attribution.test.tsx 4 测绿（+ mock snapshot 稳定引用）

Exit Criteria:

- [x] 三路径绿 + 全量 54 文件/389 测试零回归
- [x] 互跳测试绿
- [x] nop-debugger vitest 全量绿
- [ ] flux 侧 commit（不触碰 apps/playground）+ `ai-dev/logs/` 条目

### Phase 2 — 并行分支折叠（FT5.1）

Status: planned
Targets: `packages/nop-debugger/src/panel/timeline-tab.tsx`、`event-groups.ts`

- Item Types: `Feature`

- [ ] 同操作多请求聚合行（折叠展示 count + attempt 序号范围与时间戳区间对齐显示；展开见明细。**R2 Major 修订**：面板事件模型无 clientSeq/serverSeq 字段——全仓仅 attempt/executionId/requestInstanceId/timestamp，serverSeq 属 2606 后端 span 域，不改协议/事件模型）
- [ ] vitest：聚合分组/展开明细

Exit Criteria:

- [ ] 折叠展示测试绿；既有 timeline 测试零回归
- [ ] flux 侧 commit + `ai-dev/logs/` 条目

### Phase 3 — Console v2 入口整合（FT5.3）

Status: planned
Targets: `packages/flux-test-server/src/console/*`（R1 M2 更正）

- Item Types: `Feature`

- [ ] 勘察 `flux-test-server/src/console`（history.tsx 已含 diagnostics sessionId/replayUrl 字段，有承接基础）能否承接 DevSession/Bundle 历史入口；可承接 → 挂线；不可承接 → 裁定移出（记录 successor，roadmap FT5.3 标注）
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
