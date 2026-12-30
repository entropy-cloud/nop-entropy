# 2727 — R4.4 生命周期、停止与新请求的并发行为（Proof）

> Plan Status: draft
> Date: 2026-12-31
> Last Reviewed: 2026-12-31（draft，待对抗审查）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R4.4（deps R4.1 ✓）
> Owner: lead（goal-driven）

## Goals / Non-Goals
- Goals：黑盒证明生命周期行为——①在途请求期间 record.stop → DRAINING 语义（在途请求
  仍入包、停止后新请求不混入）；②record.abort（不等待在途，立即终态）；③停止后旧会话
  不能继续写入（WS append 被拒/忽略）；④断连宽限 + resume（重连后续写同 bundle）；
  ⑤压力/重复运行的计数与结果上报（无泄漏的可观察口径：activeSessionCount 回零、
  WS 连接数回零）；⑥业务错误隔离与短路契约（无录制时 activeSessionCount==0 且无采集
  条目；注入采集器异常时业务仍成功且事务结果不变）。
- Non-Goals：超时 truncated 的自动触发（服务端无自动超时配置面——用显式 stop/abort
  覆盖终态矩阵，truncated 语义由单测/代码锚点引用）；多用户（R4.1 ✓）。

## 现状盘点（锚点）
- RecordingGatewaySpi：WS append 对非 ACTIVE/DRAINING 状态拒收（:199-207 区域）；同 WS
  单 ACTIVE（:229）；越界 fail-closed（:275-282）。
- DRAINING：stop 时若有在途请求（请求计数>0）→ DRAINING，在途完成→ EXPORTED/STOPPED。
- 短路契约：无录制时采集器短路（activeSessionCount==0）——R2.x 已有单测锚点（需在
  Phase 1 复跑计数）。
- 断连宽限/resume：需要查 gateway WS 断连处理——若平台无 resume 语义，此条降级为
  "断连后会话终态 + 新 WS attach 新会话"的替代口径（审查定案）。

## 设计
1. **DRAINING**：worker 发慢请求（连续 10 次 save）期间另通道 record.stop → 后续请求
   不入包（对照：stop 前请求入包计数 = stop 时点界）；bundle 计数与请求时序对应上报。
2. **abort**：同上用 record.abort → bundle 立即终态，在途请求不入包（或如实上报
   captureGap——以实测语义为准）。
3. **旧会话续写拒绝**：stop 后用旧 recId 发 HTTP 请求 + WS append → 拒收/不入包。
4. **计数上报**：运行前后 activeSessionCount（若有无 auth 的查询面——查 gateway WS
   状态查询；否则以 attach/stop 的 RPC 返回为准）+ 完整 run 计数写入证据。
5. **压力**：r43 driver 8×2 已绿（复用计数）；追加 5 轮快速循环 attach/start/stop
   泄漏口径（activeSessionCount 回零 + 连接关闭）。
6. **错误隔离/短路**：复跑相关单测（注入采集器异常业务仍成功——查现有测试锚点）+
   黑盒：无录制头请求 200 且 activeSessionCount==0。

## Phases
### Phase 1：生命周期黑盒脚本（DRAINING/abort/续写拒绝/泄漏计数）
Status: planned
Exit Criteria:
- [ ] DRAINING：stop 前请求入包、stop 后新请求不入包，计数与时序对应。
- [ ] abort 语义实测记录；旧会话续写拒绝；5 轮循环 activeSessionCount 回零。
### Phase 2：错误隔离/短路契约复验 + 证据包 + closure audit + roadmap 勾选
Status: planned
Exit Criteria:
- [ ] 单测锚点复跑绿 + 黑盒短路断言；证据包 validator OK；closure audit PASS。

## 风险
- DRAINING 时序窗口的控制精度（HTTP 在途窗口短——用连续快速请求拉长窗口，接受近似
  时序并如实上报计数）。
- resume 语义可能不存在（降级口径待审查确认）；activeSessionCount 查询面可能缺失
  （用 attach/stop RPC 返回与 WS 关闭计数替代）。
