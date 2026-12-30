# 2723 — R3.4 证据回写 RUN/TC 与失败看板（trace/bundle 关联条目）

> Plan Status: draft
> Date: 2026-12-31
> Roadmap: fullstack-trace-recorder-completion-roadmap.md R3.4（deps: R1.3 ✓, R3.1 ✓）
> Owner: lead（goal-driven）

## 1. 目标（roadmap 原文口径）

RUN/TC 测试记录不只存顶层 traceId：每个测试记录携带按请求/步骤的关联条目
`[{requestId, traceId, interactionId, recordingSessionId, bundleRef}]`；失败 run 必带失败
请求那一条，并能从测试记录直达该条 trace（DevTrace__getTrace，R1.3 契约）与录制时间轴
（recording session → bundle）。无 trace/录制时明确显示"不可用"而非空引用。

完成判定：至少一个真实失败 run 的失败请求具备可点击（可命令直达）的 trace/录制证据；
多请求 run 能定位到具体失败请求而不是第一个 trace。

## 2. 现状盘点（已完成）

- flux runner run 记录：`_tmp/flux-runs/<runId>/results.json`——已有 runId/startedAt/
  durationMs/results[].diagnostics.sessionId（recording session id！）/tests[]/assertions。
- 请求侧 traceId：R1.3 已交付响应 `traceparent` 回传真实 traceId（页内 XHR 需读取响应头）。
- DevTrace__getTrace(traceId)：R1.3 契约（found/unavailable 原因），10 span 还原已实证。
- recorder：recording session（sessionId）→ bundle 导出目录（ReplayDriver/recorder 状态）。

## 3. 设计

### 3.1 关联条目采集（runner 侧，node）

- flux runner 在每个 spec 的页内 XHR 拦截层（或 runner 收集钩子）读取每个请求的
  响应头 `traceparent` + 请求序号，生成条目 `{requestId, traceId, interactionId}`。
- `recordingSessionId`：取 diagnostics.sessionId；`bundleRef`：录制窗口内导出的 bundle
  目录相对引用（有录制时）。
- 写入 `results.json` 的 tests[] 顶层字段 `traceEvidence: [...]`（无 trace/录制的请求
  记 `{traceId: null, unavailableReason}`——显式"不可用"，非空引用）。

### 3.2 失败请求定位

- 失败 test：条目按 interactionId/时序对齐断言失败点，`failureRequest` 字段指向失败
  请求的条目（多请求 run 定位到具体失败请求）。
- 直达命令（测试记录 → 证据）：
  - trace：`DevTrace__getTrace(traceId)`（HTTP 调用示例写入 run 记录 evidenceHints）。
  - 录制时间轴：bundle 路径 + `backend/steps/` 步骤列表（已有）。

### 3.3 失败看板（最小可验收形态）

- `nop-entropy-e2e/scripts/r34-failure-board.mjs`：读 flux-runs/*/results.json，输出
  失败 run 列表 + 每个失败 test 的 failureRequest 条目 + trace/bundle 直达命令；
  无证据的显示 unavailable 原因。

## 4. Phases

### Phase 1：条目采集与写回（runner）
Status: pending
Exit Criteria:
- [ ] runner 在真实 ERP E2E（r33 spec 或专设 spec）写出 traceEvidence 条目（含 traceparent
      读取）；录制窗口内 bundleRef 正确。
- [ ] 无 trace 场景（非录制、无 traceparent）显式 unavailableReason。

### Phase 2：真实失败 run 演证
Status: pending
Exit Criteria:
- [ ] 构造一个真实失败 run（ reverted 构建复用 R3.3 Bundle A 场景或注入断言失败），run
      记录含 failureRequest 指向失败请求条目（多请求 spec，非第一个 trace）。
- [ ] failure-board 脚本对该 run 输出可直达的 trace/bundle 命令并验证可达（getTrace
      found=true 或录制步骤存在）。

### Phase 3：证据与收口
Status: pending
Exit Criteria:
- [ ] 证据包（run 记录 + board 输出 + getTrace 响应）validator OK。
- [ ] 独立 closure audit + roadmap R3.4 勾选 + plan completed。

## 5. 风险

- 页内 XHR 读响应头：traceparent 需要服务端回传（R1.3 已有）——若 XHR 层拿不到头，退路
  为 DevTrace findTraces(errorCode) 按时窗对齐（口径降级为时序对齐条目）。
- runner 是 node 侧（nop-entropy-e2e + nop-app-erp scripts），改动跨仓（nop-entropy-e2e
  runner 与 nop-app-erp spec）——提交策略沿用 git add 具体文件。
