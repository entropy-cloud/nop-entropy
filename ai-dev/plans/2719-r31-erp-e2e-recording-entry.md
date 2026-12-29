# 2719 — R3.1 ERP 真实 E2E 录制入口

> Plan Status: draft
> Plan ID: 2719
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R3.1（deps R2 ✓ 全部 closed）
> Owner doc: flux nop-debugger panel（recording-tab）；nop-app-erp flux E2E 面

## Purpose

在真实 ERP flux E2E 套件中增加至少一个显式开启录制的业务场景：开始/停止录制必须由真实页面上的
debugger 控件触发（测试代码不得绕过浏览器直接发 `record.*`），并按真实用户交互走业务页面。
产物保存 `recordingSessionId`、Bundle 路径与 manifest、该场景**按请求/多条 trace 的索引**
（不能只留一个顶层 traceId）；测试结束后可从产物清单追溯。

## Baseline（已核验事实）

- flux `nop-debugger` 有真实面板 UI：`src/panel/recording-tab.tsx`（录制控件）+
  `gateway-panel`——真实页面控件触发 record.start/stop 的载体存在。
- 后端链路（R2.1-R2.4）真宿主全通：四头注入、kind=session 上行、export、回放、脱敏。
- **核心风险：ISS-0002（SPA 页面录制激活后页面 fetch 不达服务器）仍未解**——真实 SPA 业务页面
  + 有机交互正是该缺陷的命中面；此前所有 drill 均用同源非 SPA 文档 + 注入 bundle 绕开。
  R3.1 的「真实用户交互走业务页面」要求使其不可再绕开：**ISS-0002 修复很可能成为本 plan 的
  Phase 1 主项**（排查 flux request-correlation wrap 在 SPA 页面与页面自身 fetch 的相互作用）。
- ERP SPA 业务页面形态待核验（nop-app-erp 是否加载 flux debugger panel 的页面；登录后主页面路由）。

## Goals（Item Types: `Feature`）

1. flux E2E 场景：真实 ERP 页面 → 真实控件开启录制 → 真实用户交互（表单/查询类业务操作）→
   真实控件停止 → 测试产物含 recordingSessionId + Bundle 路径 + manifest + per-request traceId 索引。
2. 产物清单可追溯（测试结果文件落盘，非聊天/手写说明）。

## Scope / Phases

### Phase 1 - ISS-0002 修复或显式裁定 + ERP SPA 页面核验（Fix + Verification）

Status: active

Targets: flux request-correlation、ERP SPA 页面

- [ ] 复现并定位 ISS-0002 根因（SPA 页面激活录制后页面 fetch 不达服务器的机制——wrap 与页面
      fetch 的相互作用/头注入副作用/连接复用等），修复或给出可辩护的显式裁定（不得再以 drill
      旋钮绕过 R3.1 本体要求）。
- [ ] 核验 ERP SPA 页面可承载 debugger panel 控件（页面如何挂 panel、登录后业务操作路由）。

Exit Criteria:

- [ ] ISS-0002 有修复 commit + 回归（SPA 页面激活录制后业务 fetch 到达服务器并有条目）；
      页面载体核验落 plan；无臆测接口。

### Phase 2 - flux E2E 录制场景（Feature）

Status: planned

Targets: flux E2E 套件（真实 ERP 页面 + debugger 控件交互）

- [ ] E2E：控件开启录制 → 真实交互业务操作 → 控件停止 → 断言产物四件套
      （recordingSessionId/Bundle 路径/manifest/per-request traceId 索引）。

Exit Criteria:

- [ ] E2E PASS + 产物清单落盘可追溯 + 证据归档（evidence pack，校验 exit 0）。

### Phase 3 - 收口

Status: planned

- [ ] roadmap R3.1 勾选（closure audit 后）；`check-doc-links --strict` exit 0；daily log；
      独立 closure audit。

## Closure Gates

- [ ] 全部勾选 + checklist --strict exit 0
- [ ] record.* 仅由真实页面控件触发（测试代码零直接 RPC）
- [ ] 产物四件套可追溯
- [ ] 独立子 agent closure audit + evidence 校验 exit 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

（无新增；ISS-0002 若在 Phase 1 完整修复则该项关闭。）

## Closure

Status Note: 未关闭。

Closure Audit Evidence:

- Reviewer / Agent:（closure 后填写）
- Evidence:

## Optional Sections

### Risks And Rollback

- ISS-0002 根因若落在 flux 包深处且修复面大：拆分为独立修复 plan，本 plan 等其完成后继续
  （登记依赖，不降级验收）。
- ERP SPA 面板挂载形态若不支持控件触发：以最小 panel 接入为 Phase 1.5 显式立项，不绕过。
