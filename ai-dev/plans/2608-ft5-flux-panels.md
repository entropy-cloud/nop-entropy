# 2608 FT1.2/FT5 观测面板与时间旅行整合（flux 侧，MR3）

> Plan Status: completed
> Last Reviewed: 2026-12-05（独立 closure audit approved-closure——flux HEAD cc2b14be9 独立复跑 55/391 绿 + tsc 干净；R2 复审通过：Phase 2 字段口径修订（attempt+时间戳，Major）+ FT5.2 interactionId 派生补注；R1：1 Blocker 修订——FT5.2 异步承载改为面板侧 GatewayFailureAttribution 组件（explainNodeFailure 同步 API 零变更）+ 注入/渲染落点更正；M1/M2 落点更正（node-tab 为挂载点、Console v2 实际在 flux-test-server/console））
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
- [x] flux 侧 commit（仅 panel 文件）；`ai-dev/logs/` 随收口写入

### Phase 2 — 并行分支折叠（FT5.1）

Status: completed
Targets: `packages/nop-debugger/src/panel/timeline-tab.tsx`、`event-groups.ts`

- Item Types: `Feature`

- [x] aggregateParallelRequests（event-groups.ts：requestKey 二次聚合 + attempt 区间 + 时间戳区间，count≥2）+ NetworkTab 折叠行（parallel ×N）+ 展开实例明细
- [x] network-tab-parallel.test.tsx 2 测绿（聚合行 + 展开明细）

Exit Criteria:

- [x] 全量 vitest 55 文件/391 测试零回归
- [x] flux 侧 commit；`ai-dev/logs/` 随收口写入

### Phase 3 — Console v2 入口整合（FT5.3）

Status: completed（裁定移出，见 Deferred 节）
Targets: `packages/flux-test-server/src/console/*`（R1 M2 更正）

- Item Types: `Feature`

- [x] **勘察与裁定（已执行）**：history.tsx 已承载 DevSession 诊断入口（sessionId + 回放预留位 :272-274）；Bundle 列表需两条前置——①Java→test-server 传输通道（无，新增需 Java 面 = Non-Goal）②上游 M5 replayer URL scheme（flux 显式 Deferred）→ **裁定移出**（successor：M5 replayer 定稿 + test-server 通道 WI）
- [x] vitest——不适用（裁定移出路径）

Exit Criteria:

- [x] 裁定移出记录完备（见 Deferred 节）
- [x] flux 侧 commit；`ai-dev/logs/` 随收口写入

## Closure Gates

- [x] 所有 Phase Exit Criteria 全部勾选
- [x] 无 in-scope live defect / contract drift 被降级（FT5.3 为预设出口裁定）
- [x] roadmap FT1.2/FT5.1/FT5.2 状态由 coordinator 收口（FT5.3 标注裁定）
- [x] 独立子代理 closure-audit 完成并记录证据（见 Closure 节）
- [x] **Anti-Hollow Check**：归因/互跳/折叠均为 vitest render 运行时行为断言（真实 DOM 交互/渲染文本）
- [x] flux nop-debugger 包 vitest 全绿（55 文件/391 测试）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

### FT5.3 Console v2 录制 Bundle 历史入口

- Classification: `out-of-scope improvement`（successor 承接面）
- Why Not Blocking Closure: Console history 已承载 DevSession 诊断入口（history.tsx:272-274 sessionId + 回放预留位）；Bundle 列表需要 Java→test-server 传输通道（本计划 Non-Goal：Java 面）+ 上游 M5 replayer URL scheme（flux 显式 Deferred）两条前置，均不在本计划可交付范围。
- Successor Required: `yes`
- Successor Path: flux 轨道 M5 replayer 定稿 + test-server 通道 WI（roadmap FT5.3 标注）

## Non-Blocking Follow-ups

- 面板视觉打磨（间距/配色与既有设计系统对齐细节）。

## Closure

Status Note: FT5.2（服务端归因组件）、FT1.2（span 点击互跳）、FT5.1（并行分支折叠）全部落地并经 vitest 运行时断言验证；FT5.3 按预设出口裁定移出（successor 在案）——MR3（面板呈现）达成。
Completed: 2026-12-05

Closure Audit Evidence:

- Reviewer / Agent: 独立子代理（fresh session，未参与实现），audit 于 2026-12-05 完成
- Evidence:
  - Phase 1/2/3 逐项 PASS：interactionId 派生（node-tab:409-413 + panel:450/475）、归因组件三路径降级（gateway-failure-attribution.tsx:20-36）、互跳作用域核实（timeline-tab state:130 与 article:192 同组件作用域，非跨组件空壳）、折叠聚合（event-groups:137-171 + network-tab:33-57）、FT5.3 Deferred 与 history.tsx:36,272-274 逐字吻合
  - 独立复跑（flux HEAD cc2b14be9）：vitest 55 文件/391 测试全绿 + tsc --noEmit 干净
  - 提交核查：两笔 flux commit 均未触碰 apps/playground（其他会话工作面 diff 命中 0）
  - Anti-Hollow：testing-library 真实 DOM 运行时断言，无类型存在性空壳
  - 结论：**approved-closure**

Follow-up:

- FT5.3 Console v2 Bundle 历史入口（successor：M5 replayer 定稿 + test-server 通道 WI，见 Deferred 节）
- watch-only（整体收口审计）：flux GatewaySpan.spanId TS 必填 vs Java span map 不产出（类型严于运行时载荷，无运行时影响）——后续收紧 TS 类型或 Java 补 spanId
