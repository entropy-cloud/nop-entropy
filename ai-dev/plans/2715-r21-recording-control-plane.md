# 2715 R2.1 前端录制控制面与能力协商（flux 消费 recording.v1 + UI 状态机 + 真实网关证明）

> Plan Status: active
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R2.1；P2 起点项
> Related: `ai-dev/plans/2713-r12-request-error-correlation.md`、`ai-dev/plans/2714-r14-error-trace-drill.md`（ERP 宿主复用）

## Purpose

把已存在的 `record.*` 协议接到页面：flux GatewayClient/controller 消费 `recording.v1` 能力并暴露录制动作与状态 UI；无权限/功能关闭/SPI 未装配时显式不可用；最终在真实浏览器 + 真实 WebSocket（ERP `/ws/devtools-gateway`）上完成 start/status/stop 状态机，服务端日志有真实 `recordingSessionId`。

## Current Baseline

- **后端已存在（不重建）**：`DevToolsGatewayHandler`（`nop-dev-tools/nop-devtools-gateway`）分发 `record.start/mark/status/stop/abort/export/resume`（L120 起），权限校验（`devtools:record:cross-user` 等）在 handler 内；SPI 经 `IRecordingGatewaySpi` 注入；实现为 `nop-devtools-recorder` 的 `RecordingGatewaySpi`。
- **真实宿主已就位**：ERP 应用快照（`_tmp/r13-erp-app`）lib 内含 `nop-devtools-gateway` + `nop-quarkus-web`（`@ServerEndpoint("/ws/devtools-gateway")`，`DevToolsGatewayWebSocketEndpoint`）；开关 `nop.devtools.gateway.enabled`（默认 false→endpoint 按 NORMAL_CLOSURE 拒绝）。
- **ERP lib 未含 `nop-devtools-recorder` jar**——当前状态下 record.* 为「SPI 未装配」的显式不可用场景（R2.1 要求验证的拒绝路径之一）；装配 recorder 归 Phase 3（app 侧加依赖重构建，范式同 R1.3 exporter 先例）。
- **flux 侧缺口（R2.1 主体）**：协议方法与类型已在 `packages/nop-debugger/src/protocol/methods.ts`（`record.start/mark/status/stop/export/abort/resume` 全集 + conformance 测试）；`gateway-controller.ts:126-133` attach 只协商 `capture/intercept/baseline`，无 `recording.v1` 消费、无 record 动作、无 UI。grep 证实浏览器运行时 0 调用。
- flux 仓门禁同 plan 2713（verify/typecheck/test；nop-debugger 442 基线 + 本 plan 新增）。
- 真实网关 server-side 会话日志：`DevToolsGatewayHandler` 对 record.start 写 server 日志（含 recordingSessionId）——Phase 3 证据来源；启用配置与 ws 路径在 ERP 侧以 `-Dnop.devtools.gateway.enabled=true` 注入。

## Goals

- flux `gateway-controller`：attach 参数协商 `recording.v1`；暴露 `recordStart/recordStatus/recordMark/recordStop/recordAbort/recordExport` 动作（经 GatewayClient.rpc），动作前查能力——无 `recording.v1` 能力或 SPI 未装配（服务端拒绝）时返回显式不可用（结构化结果，不静默假装在录）。
- UI（`NopDebuggerPanel` 新增 Recording 区块或 debugger-lab 页新增面板，以 panel 现有 tab 结构为准）：连接状态、`recording.v1` 可用性、当前会话状态/捕获数、start/mark/stop/abort/export 按钮与结果展示；开始失败不影响业务请求（动作异步、错误只入诊断流）。
- 真实网关两阶段证明：
  - Proof A（SPI 未装配）：真实浏览器 + 真实 WS 连 ERP 网关，UI start → 服务端显式拒绝（SPI missing 错误码），UI 呈现不可用，无任何本地假状态。
  - Proof B（recorder 装配）：ERP app 加 `nop-devtools-recorder` 依赖重构建（app 仓 provenance 记录），重跑：start/status/mark/stop 全状态机真实完成，服务端日志有真实 `recordingSessionId`。
- 证据归档 + roadmap R2.1 勾选。

## Non-Goals

- 不实现 DevSession 本地录制合并与 `capture.upload(kind=session)` 上行（R2.2）。
- 不做导出 Bundle 的回放（R2.3/R3.2）。
- 不改 `record.*` 协议 schema 与 Java handler（只修经核验后的真实缺口；若核验发现 handler 缺口，按 Fix 在本 plan 内修并记录）。
- 不做脱敏验收（R2.4）。

## Scope

### In Scope

- flux `packages/nop-debugger`：gateway-controller、UI（panel/lab）、单测、真实 WS e2e spec。
- ERP app 仓：Phase 3 加 `nop-devtools-recorder` 依赖（pom）+ 重构建 provenance。
- nop-entropy：核验记录（handler 缺口若有则修）、证据包、roadmap 勾选。

### Out Of Scope

- nop-devtools-gateway/recorder 的架构性改动。

## Execution Plan

### Phase 1 - flux 控制面能力协商与动作（Feature）

Status: completed
Targets: `packages/nop-debugger/src/gateway-controller.ts`、panel/lab UI、单测

- Item Types: `Feature`

- [x] 核验记录（review 已完成字段级对照，见附录表）：`record.*` 七方法字段逐一匹配。flux 侧契约修正已完成：sessionAttachParams schema 补 token/permissions（upstream-first）+ flux 类型同步；session.heartbeat 的 flux 类型 `{ok,ts}` 与两侧 schema 一致（无需改）。
- [ ] `Fix`（Java 侧，随 Proof A 落地并验证）：`DevToolsGatewayHandler` (a) session.attach 结果增发 `heartbeatIntervalMs=leaseTtlMillis/3`（schema 已含该字段）；(b) session.heartbeat 改返回 `{ok:true, ts}`（现返回 `{sessionId}` 违反自身 schema）。两处均属两端同步红线内的契约缺口修复。