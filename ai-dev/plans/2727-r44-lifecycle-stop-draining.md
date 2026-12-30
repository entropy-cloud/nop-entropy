# 2727 — R4.4 生命周期、停止与新请求的并发行为（Proof）

> Plan Status: completed（独立 closure audit PASS；2 Minor 已随收口处理：tinybudget 轮承载说明 + Phase 2 状态同步）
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
- Non-Goals：定时器式自动超时（截断由**内存预算自动封存**触发：LiveRecordingSession
  :132/:153/:196 + NopRecorderConfigs:25 budget 80% limitWarning/100% 自动封存
  truncated——列为 Phase 1 溢出黑盒场景，非 Non-Goal）；多用户（R4.1 ✓）。

## 现状盘点（锚点）
- 双面状态机（审查修正）：**WS append 面**仅 ACTIVE 拒其余状态（RecordingGatewaySpi
  appendClientEntries :195 `state()!=ACTIVE` 即拒，DRAINING 亦拒）；**HTTP filter 面**
  ACTIVE/DRAINING 均接受（RecordingHttpServerFilter.doResolveSession :194）。同 WS 单
  ACTIVE（:236）；越界 fail-closed（:275-282）。
- DRAINING：stop 时若有在途请求（请求计数>0）→ DRAINING，在途完成→ EXPORTED/STOPPED。
- 短路契约：无录制时采集器短路（activeSessionCount==0）——R2.x 已有单测锚点（需在
  Phase 1 复跑计数）。
- 断连宽限/resume（审查确认存在，必测）：record.resume WS 方法（DevToolsGatewayHandler
  :126/:220-229）、IRecordingGatewaySpi.resume（:40-43）、RecordingState.GRACE
  （RecordingState.java:27,42-43）、CFG_DETACH_GRACE_MS/detachToGrace
  （RecordingSessionManager:112-140）、单测 TestRecordingSessionManager:170-211。断连
  触发=detach 类 WS close（onGatewaySessionEnded "detached" 分支 :101-104）。

## 设计
1. **DRAINING（审查修正）**：stop 无条件先 transitionTo(DRAINING)（SessionManager:79-93）
   再忙等 activeRequestCount 归零或 drain-timeout-ms 后 SEALED，且 stop 是**阻塞 RPC**——
   用**第二条 WS 连接**发 stop；判定门=可观测面（stop 阻塞时长 + bundle 内 stop 前 start
   的慢请求条目在包、stop 返回后新请求 0 条目），不断言瞬时 state。
2. **abort**：abort → ABORTED 并立即移表（SessionManager:179-184），export 仅 SEALED
   （:138）→ SESSION_NOT_FOUND；判定门=abort 前 record.status 的 entryCount 对比 + 
   abort 后 export SESSION_NOT_FOUND，captureGap 如实上报。
3. **旧会话续写拒绝**：stop 后旧 recId HTTP 请求为静默不入包（HttpServerFilter:162-167/
   :194-195 返回 null）——判定门=stop 后 record.status 的 state=SEALED 且 entryCount
   定格不再增长（区别于 no-header 的 find==null）。
4. **计数上报**：运行前后 activeSessionCount（若有无 auth 的查询面——查 gateway WS
   状态查询；否则以 attach/stop 的 RPC 返回为准）+ 完整 run 计数写入证据。
5. **压力/泄漏**：r43 8×2 复用；追加 5 轮快速 attach/start/stop 循环，泄漏口径=
   record.find/status 返回面回零 + 单测 TestRecordingSessionManager activeSessionCount
   回零（:32-36/:132/:211）引用。
6. **错误隔离/短路**：复跑相关单测（注入采集器异常业务仍成功——查现有测试锚点）+
   黑盒：无录制头请求 200 且 activeSessionCount==0。

## Phases
### Phase 1：生命周期黑盒脚本（DRAINING/abort/续写拒绝/泄漏计数）
Status: completed
Exit Criteria:
- [x] DRAINING（双 WS，r44-run10）：空闲 stop 1ms vs 在途 stop **5031ms**（阻塞排空）✓；
      bundle 52 步含窗口内请求、export ok、stop 后 5 新请求不入包（bundle 已封）。
- [x] resume/宽限：detach 类 close → record.resume 成功 + 续写同 bundle
      （2039-grace-pre/post 同 bundle 双在）✓；detach 状态观测仅属主 WS 可见（status
      作用域限制，captureGap 口径注明）。宽限到期 ABORTED 负例未做（宽限窗口默认时长
      未配置短值——留 Phase 2 评估是否可配短宽限实测；若不可配则如实上报 captureGap）。
- [x] 溢出黑盒（tiny budget 20KB）：truncated=true + 自动 SEALED ✓；droppedCount=0
      （budget 路径封存不丢条目——如实上报 captureGap，drop 属 max-entries 路径）。
- [x] abort：aborted=true + export SESSION_NOT_FOUND ✓。旧会话续写=SEALED 后 entryCount
      定格（12===12）✓；5 轮循环 allStopped ✓；宽限到期负例（grace-ms=3000）resume 拒绝
      session-not-found ✓；单测锚点复跑 190+220 全绿（TestRecordingSessionManager
      activeSessionCount 回零等）✓。
### Phase 2：错误隔离/短路契约复验 + 证据包 + closure audit + roadmap 勾选
Status: completed
Exit Criteria:
- [x] 单测锚点复跑绿（190+220 tests，含 TestRecordingOrmCollector 注入异常防御性隔离 +
      TestRecordingOperationInvoker 短路 + TestRecordingSessionManager 回零）；黑盒短路
      断言由 r44 各块（无录制路径 200 正常）覆盖；证据包 2026-12-31-r44-lifecycle
      validator OK（5 artifacts）；独立 closure audit PASS（2 Minor：tinybudget 轮承载说明已入
      manifest notes；Phase 2 状态随审计结果同步 completed）。

## 风险
- DRAINING 时序窗口的控制精度（HTTP 在途窗口短——用连续快速请求拉长窗口，接受近似
  时序并如实上报计数）。
- resume 语义可能不存在（降级口径待审查确认）；activeSessionCount 查询面可能缺失
  （用 attach/stop RPC 返回与 WS 关闭计数替代）。

## 审查记录
- 2026-12-31 对抗审查 1 轮（r44-plan-review）：无 Blocker；3 Major（WS/HTTP 双面锚点；
  resume/GRACE 升为必测 + 断连触发方式；溢出黑盒补入 + Non-Goal 理由修正）+ 3 Minor
  （双 WS stop 判定门、abort entryCount 判定门、旧会话 entryCount 定格 + 泄漏单测锚点）
  全部吸收。测试锚点落名：TestRecordingOrmCollector:428、TestRecordingOperationInvoker。