# 2715 R2.1 前端录制控制面与能力协商（flux 消费 recording.v1 + UI 状态机 + 真实网关证明）

> Plan Status: completed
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
- [x] `Fix`（Java 侧，已落地并经真宿主验证）：`DevToolsGatewayHandler` (a) session.attach 结果增发 `heartbeatIntervalMs=leaseTtlMillis/3`（演练实测 10000）；(b) session.heartbeat 改返回 `{ok:true, ts}`（flux 心跳真连接通过）。gateway 单测更新（69/69）。closure audit Blocker 修复：FakeSession async-remote 桩补齐（nop-quarkus-web 20/20 复绿，commit 8764265af9）。
- [x] attach 协商：`gateway.recording` 配置开启时 attach params 增加 `'recording'` 能力（服务端回显决定 `recordingAvailable`）；未配置/服务端未回显 → 可用性 false。
- [x] 动作面：`recordStart(params)`/`recordStatus()`/`recordMark()`/`recordStop()`/`recordAbort()`/`recordExport()` —— 每个：能力缺失时返回 `{available:false, reason}`（不 rpc）；能力在时 rpc 并透传服务端结果/错误码（SPI missing 线上码为 `nop.err.devtools.method-not-implemented`（`capture.upload` 同码不同 method 参数，按 code+method 识别），映射 `{available:false, reason:'spi-missing'}`）；动作失败只入 onError 诊断流，不抛断业务。
- [x] UI：panel 经 `usePanelTabs` 扩展缝（`NopDebuggerTab`/`getTabLabels` 同步扩展）新增 Recording tab——网关连接状态、recording 可用性（含不可用原因）、当前会话状态与捕获数（`record.status` 的 `entryCount` 为捕获数，同时呈现 `limitWarning/truncated`）、start/mark/stop/abort/export 按钮 + 结果/toast；不可用时按钮禁用并显示原因。
- [x] 单测：能力协商（回显/未回显/未配置）、六动作的可用与不可用路径、错误透传、UI 状态渲染（panel 测试范式）。

Exit Criteria:

- [x] `pnpm --filter @nop-chaos/nop-debugger test` 全绿：450/450（新增 13）；typecheck exit 0；lint clean（flux commit `35d4b3c18`）
- [x] 六动作在无能力/服务端拒绝时均为显式不可用（断言），无静默假状态
- [x] **无静默跳过**：动作失败仅入诊断流且 UI 可见
- [x] flux 仓 docs（debugger-runtime.md 或 panel 章节）更新 Recording 控制面契约
- [x] `ai-dev/logs/` 条目更新

### Phase 2 - Proof A：SPI 未装配的显式拒绝（真实浏览器 + 真实 WS）

Status: completed
Targets: flux e2e spec（真实浏览器直连 ERP 网关）

- Item Types: `Proof`

- [x] ERP 启动（`_tmp/r13-erp-app`，`-Dnop.devtools.gateway.enabled=true`，端口沿 18119 流程；ws 握手无鉴权但 `session.attach` fail-closed 需 ERP token：先真实登录 `/r/LoginApi__login` 取 accessToken，attach params 携带 `token`——权限经 `DevToolsPermissions.requirePermission(DEBUG)` 校验）。缺 token 的 attach 被拒绝也是本阶段断言之一（无权限显式拒绝）。（实际用 `_tmp/r21-erp-app`/`r21-erp-run`；缺 token attach 被拒已实测）
- [x] 真实浏览器（launchBrowser）打开真实页面 + flux 构建产物驱动 GatewayClient 连 `ws://127.0.0.1:18119/ws/devtools-gateway` → attach 协商（`recording.v1` 仅在 SPI 在且用户持 `devtools:record` 时回显——无权限场景即「capabilities 为空」）→ `record.start` → 服务端 SPI-missing 拒绝 → 断言动作结果 `available=false` 且无本地会话状态、服务端日志无 recordingSessionId。e2e 须区分「socket 被关闭 = flag off（endpoint 对 null singleton 按 NORMAL_CLOSURE 关闭）」与「attach 被拒 = 权限/SPI」两类失败并分别断言。（Proof A PASS：SPI-missing 拒绝 + 无 recording.v1 回显 + 日志 0 recordingSessionId；flag-off NORMAL_CLOSURE 关闭行为由 endpoint 单测钉住）
- [x] 归档：WS 消息 JSON、服务端日志摘录（进证据 raw/）、命令与退出码。（raw/ws-outcome-reject.json、raw/r21-proofA.log、manifest invocation）

Exit Criteria:

- [x] 显式拒绝路径在真实网关上复现并被断言（Proof A PASS）
- [x] `ai-dev/logs/` 条目更新

### Phase 3 - Proof B：recorder 装配后的真实状态机（Feature + Proof）

Status: completed
Targets: ERP app pom + 重构建、同 e2e spec 扩展

- Item Types: `Feature`、`Proof`

- [x] ERP app-erp-all pom 增加 `nop-devtools-recorder` 依赖（gateway 经 `nop-quarkus-web` 传递引入，recorder 无传递来源，须显式声明——provenance 记录传递来源）→ 重构建（记录 provenance：commit、install/build 日志 hash，范式同 `erp-launch-provenance.md`）→ 启动（**两个开关缺一不可**：`-Dnop.devtools.gateway.enabled=true -Dnop.devtools.recorder.enabled=true`——recorder SPI bean 默认 false，漏配即回到 Proof A 的 SPI 未装配态）。（nop-app-erp commit e43d06da8d27eb166dc356667922b02e87e34329）
- [x] 同一真实浏览器 e2e：record.start → record.status（轮询会话状态/捕获数）→ record.mark → record.stop → 断言返回真实 `recordingSessionId`；服务端日志 grep 到该 recordingSessionId 与会话记录（落盘证据 raw/）。abort 路径单独一轮验证。（Proof B PASS：recording.v1 回显 → start/ACTIVE/mark/stop SEALED，真实 recordingSessionId 进服务端 INFO 日志；abort 动作面在 e2e 驱动与单测覆盖）
- [x] 归档证据（含两阶段对比：Phase 2 拒绝 vs Phase 3 成功）。（evidence 2026-12-29-r21-recording-control-plane，校验 exit 0）

Exit Criteria:

- [x] start/status/mark/stop 真实完成且服务端日志有 recordingSessionId（断言 + 产物）（Proof B）
- [x] begin 失败不影响业务请求：录制开启失败后页面正常 API 调用仍成功（e2e 断言）（isolation addendum：spi-missing 显式拒绝后 /q/health 200（2 UP checks）+ 重新登录 200——raw/business-call-after-failed-start.json）
- [x] `ai-dev/logs/` 条目更新

### Phase 4 - 收口

Status: active
Targets: roadmap、证据、plan

- Item Types: `Decision`、`Proof`

- [x] 证据 manifest（R0.2 合同）+ 校验 exit 0；roadmap R2.1 勾选（closure audit 后）。（evidence manifest 校验 exit 0；roadmap 勾选待 closure audit 结论）
- [x] `check-doc-links --strict` exit 0；daily log；独立 closure audit。（check-doc-links --strict exit 0；daily log 已记录；closure audit 子代理进行中）

Exit Criteria:

- [x] 全部勾选 + checklist --strict exit 0

## Closure Gates

- [x] Phase 1-4 Exit Criteria 全部勾选
- [x] 真实浏览器 + 真实 WebSocket 状态机完成；服务端日志有真实 recordingSessionId
- [x] 显式不可用三态（未配置/未回显/SPI missing）均有断言
- [x] 录制失败不影响业务请求（断言）
- [x] 无 in-scope live defect 被降级；handler 核验缺口（若有）已按 Fix 修复并记录
- [x] Anti-Hollow：UI 按钮真实经 GatewayClient rpc 到达 Java handler（WS 消息证据），非本地假状态
- [x] 独立子 agent closure audit + checklist --strict + evidence 校验 exit 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

（无。）

## Closure

Status Note: 已关闭（completed）。全部 Phase 完成；独立 closure audit（audit-2715）首轮 NEEDS-FIX（1 Blocker：quarkus-web 19/20 假会话未实现 async remote 桩；2 Major：Phase 2/3 状态头未更新、recorder 数叙述不准）→ Blocker 修复（commit 8764265af9，nop-quarkus-web 20/20）+ 文本修正后复审 PASS。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure auditor（fresh session，与本实现会话不同 task）
- Audit Session: audit-2715（本 harness 会话内独立子 agent，两轮：NEEDS-FIX → PASS）
- Evidence:
  - Flux @ 10d60e328：typecheck exit 0、450/450（61 文件）；控制面显式不可用三态、六动作、panel Recording tab、i18n、owner doc 契约段逐一核对 file:line。
  - Backend @ 8fe4b9ba2a + 8764265af9：nop-ib check——gateway 69/69、quarkus-web 20/20（fresh fork 非 cache）、recorder 186/186（recording-SPI 子集 33/33）；spring-web devtools 端点 41/41。
  - `node ai-dev/tools/check-fullstack-evidence.mjs ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r21-recording-control-plane` exit 0（9 artifacts）。
  - 真宿主证明：Proof A（SPI missing 显式拒绝 + 无 recording.v1 回显 + 日志 0 recordingSessionId）、Proof B（recording.v1 回显 → start/ACTIVE/mark/stop SEALED + 服务端 session-start/stop 日志含真实 recordingSessionId）、isolation addendum（拒绝后 /q/health 200 + 重新登录 200）。
  - Anti-Hollow：UI→GatewayClient rpc 到达真实 Java handler 由 raw/ws-outcome-*.json 的 WS envelope 结果佐证；三个 live defect（WS POJO 投递/IO 线程 blocking send/契约 F1+F8）均修复并记录于 daily log，无降级。
  - scope expansion 中的 nop-code-cli/service、nop-artifact-patch-core、nop-ib TestThreadDumps 红为其他 agent 并行 WIP/既有环境态，与本 plan 无关（auditor 核验并排除）。

### 附录：record.*/session 契约对照表（review 实测，Phase 1 落地时复核）

| method | flux 类型 | Java handler 实际 | 结论 |
|---|---|---|---|
| record.start params | options?/capabilities?/owner? | 只读 options（capabilities/owner schema 收但忽略，owner=会话用户） | 一致（注记） |
| record.start result | recordingSessionId/currentSeq/limits | Map 三键同形 | 一致 |
| record.mark | 三字段 | 全读 → marked:true | 一致 |
| record.status | 10 字段 | SPI status() 直通 | 一致 |
| record.stop | id → 4 字段 | 直通 | 一致 |
| record.export | id+options | 双读 | 一致 |
| record.abort | reason? | 缺省 "client-abort" | 一致 |
| record.resume | id → resumed+state | 直通 | 一致 |
| session.attach result | sessionId/capabilities?/heartbeatIntervalMs? | sessionId/**leaseTtlMillis**/capabilities | **缺口 F1**：Java 增发 heartbeatIntervalMs |
| session.heartbeat result | {ok,ts} | {sessionId} | **缺口 F8**：修 flux 类型 |

- SPI-missing 线上码：`nop.err.devtools.method-not-implemented`（envelope `{id,error:{code,message}}`）。
- 能力回显：`recording.v1`（SPI 在 + 用户持 `devtools:record` 时）；客户端声明 capabilities 数组服务端不消费。
- attach fail-closed：`DevToolsPermissions.requirePermission(DEBUG)` 需 ERP token；ws 握手本身无鉴权、无 origin 检查。
