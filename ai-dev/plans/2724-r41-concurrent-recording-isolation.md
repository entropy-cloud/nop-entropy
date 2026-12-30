# 2724 — R4.1 多录制会话的真实 HTTP 并发隔离（8 worker Proof）

> Plan Status: draft
> Date: 2026-12-31
> Last Reviewed: 2026-12-31（draft，待对抗审查）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R4.1（deps R2 ✓）
> Owner: lead（goal-driven）

## Goals / Non-Goals
- Goals：≥8 并发 worker/浏览器会话同时录制（真实 HTTP→GraphQL→ORM），验证条目归属；
  不同 recordingSessionId、同用户与跨用户、无录制头普通请求三类场景；每会话 Bundle
  无其他会话条目；无录制头请求不入包；recordingSessionId 不可跨用户冒用。
- Non-Goals：不做并行 worker 的业务数据隔离（R4.3）；不做同会话并发请求/事务边界（R4.2）；
  不做测试控制台 UI（R5.1）。

## 现状盘点
- 会话归属：`nop-record-session` 头（RecordingConstants.HEADER_RECORDING_SESSION）+
  `nop-interaction-id`/`nop-id`/`nop-server-seq`（:20-31）。
- 网关侧：RecordingGatewaySpi.start(sessionId, ownerUserId)（:64）+ FT4.3 归属 fail-closed
  （非 owner 需会话声明 cross-user，:189-199）→ 跨用户冒用已有服务端防线，Proof 需实测。
- 录制入口：R3.1 已交付 ERP 页面录制（FluxDebuggerPanelMount）。
- runner：flux-test（--workers 并行能力待盘点——多 worker 时浏览器会话/端口/会话 id 分配）。

## 设计
1. **并发录制驱动**：node 脚本（或 flux spec 多 worker）并发起 8 个浏览器上下文，
   各自通过 debugger API start（不同 recordingSessionId：S1..S8）→ 同用户一半（owner
   相同）、跨用户两个（不同 owner + 一例故意用他人 session id + 无 cross-user 声明 →
   预期 fail-closed 拒绝）+ 若干无录制头的普通业务请求。
2. **归属断言**：每会话 stop+export 后：
   - Bundle A_i 的 backend/steps 条目全部携带本会话 requestId/interactionId（无外来条目）；
   - 无录制头请求不出现在任何 bundle；
   - 跨用户冒用请求被拒（网关 fail-closed 错误）且不入包。
3. **结果看板化**：脚本输出每会话条目数/外来条目数=0/拒收记录，落盘证据。

## Phases
### Phase 1：并发驱动脚本 + 同用户 8 会话隔离证明
Status: pending
Exit Criteria:
- [ ] 8 并发录制 run 脚本可重复执行；8 bundle 各自条目归属本会话（外来=0）。
### Phase 2：跨用户与无录制头场景
Status: pending
Exit Criteria:
- [ ] 跨用户冒用 fail-closed 实测（拒绝证据 + 不入包）；无录制头请求不入包断言。
### Phase 3：证据包 + validator + 独立 closure audit + roadmap 勾选 + completed
Status: pending
Exit Criteria:
- [ ] 证据包 validator OK；closure audit PASS。

## 风险
- flux runner 的 worker/session 分配若不支持 8 并发浏览器，需在脚本层自行开 8 个
  browser context（同登录用户）——录制归属靠 nop-record-session 头而非浏览器隔离。
- 服务端 recorder 并发会话上限/端口冲突（gateway ws）——盘点 NopRecorderConfigs。
