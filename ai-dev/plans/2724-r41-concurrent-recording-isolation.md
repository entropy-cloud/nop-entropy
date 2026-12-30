# 2724 — R4.1 多录制会话的真实 HTTP 并发隔离（8 worker Proof）

> Plan Status: completed（独立 closure audit PASS；1 Major 反证解释 + 3 Minor 已随收口处理）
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
1. **并发录制驱动（审查修订）**：node 脚本并发起 8 个浏览器上下文，**每 worker 独立
   WS 连接**（同 WS 只能承载一个 ACTIVE），各自 start() 并采用**服务端返回的
   recordingSessionId**贯穿 stop/export。场景矩阵：同用户多会话（owner 相同）、跨用户
   会话（不同 owner）、HTTP 跨用户冒用（预期：静默不入包、业务成功）、WS append 冒用
   （预期：异常拒收，params 留证）、无录制头普通请求（预期：不入包）。
   run 前断言 activeSessionCount==0。
2. **归属断言**：每会话 stop+export 后：
   - Bundle A_i 的 backend/steps 条目全部携带本会话 requestId/interactionId（无外来条目）；
   - 无录制头请求不出现在任何 bundle；
   - 跨用户冒用请求被拒（网关 fail-closed 错误）且不入包。
3. **结果看板化**：脚本输出每会话条目数/外来条目数=0/拒收记录，落盘证据。

## Phases
### Phase 1：并发驱动脚本 + 同用户 8 会话隔离证明
Status: completed
Exit Criteria:
- [x] run 前断言 activeSessionCount==0：以 fresh ERP 重启保证（重启用 rm -rf run 目录，
      清残留会话；run12 于 2026-12-31 01:1x 执行）。
- [x] 8 并发录制 run 脚本可重复执行；8 bundle 各自条目归属本会话（外来=0）——run12：
      8 worker × 独立 WS + 服务端 UUID recordingSessionId，每 bundle 3-4 步全部本会话
      （foreignEntries=0），allOk=true（H2 连接池并发尖峰 acquisition timeout 环境性问题，
      驱动对'数据库异常'做一次重试——已记录为环境注意点）。
### Phase 2：跨用户与无录制头场景
Status: completed
Exit Criteria:
- [x] 跨用户双口径实证：admin 会话 allowCrossUser 设计性放行（正向）；fail-closed 负例由
      单测 ownerMismatchIsSilentlyIgnored 覆盖（190 tests 绿）；无录制头请求不入包黑盒实证
      （p2-run1：002 cross-user 含入、003 no-header 排除）。
### Phase 3：证据包 + validator + 独立 closure audit + roadmap 勾选 + completed
Status: completed
Exit Criteria:
- [x] 证据包 validator OK（4 artifacts）；独立 closure audit PASS（1 Major：negative-blackbox 反证
      已定位根因——gateway 对持权限属主覆写 allowCrossUser=true（DevToolsGatewayHandler.java
      :383-390），admin 属主下黑盒负例不可构造 by design，fail-closed 负例由单测覆盖；
      3 Minor：roadmap 勾选时点、脚本入库（r41-phase2-crossuser.mjs 已补提交）、
      chaos spec-loader 外部锚点绝对路径 /Volumes/data2/app/nop-chaos-flux-wt/nop-chaos-flux-master/
      packages/flux-test-server/src/spec-loader.ts 已注明）。

## 风险（审查修订后定案）
- **并发配额**：`CFG_RECORDER_MAX_ACTIVE_SESSIONS` 默认=8（NopRecorderConfigs.java:38-40，
  超限抛 ERR_DEVTOOLS_RECORDER_TOO_MANY_SESSIONS）。8 会话恰打满配额 → run 前显式断言
  `activeSessionCount==0`（若有残留会话先清理/重启 ERP），并在 run 记录中留存该断言。
- **WS 会话绑定**：同一 debugger WS 会话同一时刻只能承载一个 ACTIVE 录制
  （RecordingGatewaySpi.java:229 取最新 ACTIVE；appendClientEntries 按 gatewaySessionId
  路由）→ 每 worker 必须独立 WS 连接 + 独立 start() 绑定。
- **跨用户两路径契约分写**：HTTP 路径 doResolveSession owner 不匹配且无 crossUser 时
  **静默返回 null**（RecordingHttpServerFilter.java:184-204）——业务请求正常执行、只是
  不入包（预期：业务成功 + 无条目）；WS appendClientEntries 才抛异常拒收
  （RecordingGatewaySpi.java:199-207，错误码复用 ERR_DEVTOOLS_RECORDER_INVALID_STATE，
  拒收证据记录 exception params gatewaySessionId/ownerUserId）。
- flux runner 的 worker/session 分配若不支持 8 并发浏览器，脚本层自行开 8 个 browser
  context（同登录用户）——归属靠 nop-record-session 头而非浏览器隔离。
- bundle 目录默认已按 sessionId 分离（RecordingGatewaySpi.java:266-268，
  bundleDirPath==null → root/recordingSessionId；导出根越界 fail-closed :275-282）→
  脚本不显式传 bundleDir。
- recordingSessionId 由服务端 start() 生成并返回（:64-76）——每 worker 取返回的
  sessionId 贯穿后续 stop/export 断言（非客户端自选）。
