# 2606 FT4 WS 实时通道与会话实时合并（FT4.2–FT4.5 后端面 + 断连宽限）

> Plan Status: active
> Last Reviewed: 2026-12-05（R2 复审通过：原 Blocker/Major 均 FIXED，3 新 Minor 已入 Phase 2 item；可直接执行）
> Source: `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md` FT4.2–FT4.5 · 设计 `ai-dev/design/fullstack-recording-replay-design.md` §前端会话合并 · 网关 owner `ai-dev/design/nop-devtools-gateway/design.md`
> Related: plan 2598（completed）、2603/2604/2605（approved-closure / 收口中）；FT4.1（flux 侧 WS 客户端）不在本计划——本计划提供其全部后端承接面

## Purpose

把"前端录制条目经 WS 上行 → recorder 会话合并"接通：`capture.upload(kind="session")` 委派 recorder SPI 落会话条目（FT4.2/FT4.3 数据面）、detach 宽限窗口（FT4.4 重连恢复）、以及全链路 Proof（FT4.5，含断连重连）。另承接 2604 移入的真实容器 http-raw body 捕获 Proof（宿主面就绪后随本计划验证）。

## Current Baseline（2026-12-05 live repo 实测）

- `capture.upload` 已实现（base64 → VFS 落盘，mediaId=SHA-256），但 `kind="session"` 与 screenshot/video 同路径落媒体存储（`DevToolsGatewayHandler.captureUpload:194-210` 无 kind 路由）——**未与会话条目合并**。
- `IRecordingGatewaySpi` 无"追加前端条目"方法面（start/mark/status/stop/export/abort/onSessionEnded 七方法）——前端条目上行需加性方法（SPI 变更须列全部实现为回归面）。
- 会话终结即丢：`DevToolsGatewayRuntime.dropSession` → `sessionManager.detach` → `onSessionEnded`（recorder 侧孤儿会话自动 abort）——无宽限，WS 断连=录制中止。
- `log.emit` 环形缓冲已有；`record.mark` 已有（可承载前端标记）。
- recorder `LiveRecordingSession.append` 线程安全（synchronized），支持并发追加（FT3.5 已验证跨会话隔离）。
- 权限位：`devtools:record` fail-closed 已有；`devtools:record:cross-user` 未使用（FT4.3 合并他人会话时需校验）。
- flux 仓库本地可达（`/Users/abc/app/nop-chaos-flux`），`packages/nop-debugger` protocol M0 canonical 已含 record.* 17 方法。

## Goals

- `capture.upload kind="session"`：base64 JSON 条目（batch）经 SPI 追加进 recorder 会话（`recordingSessionId` 参数定位），条目带 `source: "frontend"` 标记；SPI 缺失/会话不存在显式失败。
- 断连宽限（FT4.4）：`detach`（或 WS onClose）后录制会话进入宽限（配置化，默认 15s，`nop.devtools.recorder.detach-grace-ms`）；宽限内重连 attach + `record.resume`（加性控制面方法）恢复 DRAINING→ACTIVE；宽限到期 `onSessionEnded(grace-expired)`。协议扩展先回上游 flux schema（红线）。
- FT4.5 Proof：E2E——前端条目（capture.upload session 上行）+ 后端录制条目在同一会话合并导出（bundle `frontendSessionRef` 升级为实时合并）；断连 → 宽限内重连恢复 → export 全链路绿。
- 真实容器 http-raw body 捕获 Proof（2604 移入项）：若本计划交付面含可驱动 HTTP 的宿主集成（或确认仍无宿主面则再次裁定移出）。

## Non-Goals

- flux 侧 WS 客户端与面板（FT4.1/FT5，flux 仓库工作项——本计划只保证后端承接面 + 协议红线）。
- `record.event` 实时推送（FT6.3，协议 v1.1 评估另立）。
- 跨用户合并的 UI 面（仅校验 `devtools:record:cross-user` 权限位）。

## Scope

### In Scope

- `nop-devtools-gateway`：`capture.upload kind="session"` 路由到 recorder SPI（加性 `IRecordingGatewaySpi.appendClientEntries` 或等价最小 SPI 面）；`record.resume` 方法（协议扩展先回上游 schema 两端同步）；detach 宽限（sessionManager + runtime 回调语义）。
- `nop-devtools-recorder`：SPI 实现追加条目（source 标记 + 配额/预算约束与后端条目同构）；宽限定时器（会话级）；`record.resume`。
- 测试：gateway 路由/权限/失败路径；recorder 合并与宽限；E2E 全链路（FT4.5）。

### Out Of Scope

- flux 仓库；`record.event` 推送；多机网关。

## Execution Plan

### Phase 1 — capture.upload(kind=session) 会话合并（FT4.2 + FT4.3 数据面）

Status: planned
Targets: `nop-dev-tools/nop-devtools-gateway/.../ws/DevToolsGatewayHandler.java`、`.../spi/IRecordingGatewaySpi.java`、`nop-dev-tools/nop-devtools-recorder/.../RecordingGatewaySpi.java`

- Item Types: `Feature`

- [ ] SPI 加性方法（`appendClientEntries(recordingSessionId, ownerUserId, entries)`——协议红线：SPI 属公共契约，全部实现（RecordingGatewaySpi + 测试桩）同步补齐并回归）
- [ ] `capture.upload kind="session"` 分支：base64 解码 JSON entries 数组（条目形态校验，非法显式失败）→ SPI 追加；recorder 侧条目统一 `source=frontend` + serverSeq 会话内单调分配；预算/条目上限沿用既有配额（超限丢弃计数如实）
- [ ] 权限：`devtools:record` 校验归属（owner 不匹配需 `devtools:record:cross-user`，fail-closed）；权限位定义处 owner doc（nop-auth 权限面）如需新增位则同步
- [ ] 单元测试：路由分支、权限 fail-closed、SPI 缺失显式失败、非法载荷拒绝、配额边界
- [ ] capture.upload(kind=session) 响应契约：返回 `{acceptedCount, lastServerSeq}`（区别于媒体的 mediaId/url），E2E 据此断言
- [ ] bundle 合并确认：导出 bundle `frontendSessionRef`（静态合并）与实时追加条目共存不冲突（frontend 条目进 causality 但不进 backend/expected 净效果层——前端条目无 ORM 写）

Exit Criteria:

- [ ] capture.upload(kind=session) 上行条目出现在会话 entries（source=frontend）且 serverSeq 单调
- [ ] 无 SPI / 无会话 / 权限不足三类路径显式失败（err code 断言），不静默成功
- [ ] 导出 bundle 同时含 backend steps 与 frontend 条目，结构合法（既有 bundle 校验测试保持绿）
- [ ] owner doc 更新（gateway design capture.upload 语义节 + recorder 模块文档）
- [ ] `ai-dev/logs/` 条目已更新

### Phase 2 — 断连宽限 + record.resume（FT4.4）

Status: planned
Targets: `.../ws/DevToolsGatewayRuntime.java`、`DevToolsSessionManager.java`、`.../RecordingSessionManager.java`、`RecordingGatewaySpi.java`

- Item Types: `Feature`（含协议扩展）

- [ ] **协议红线前置**：`record.resume` 先回上游 flux `packages/nop-debugger/protocol/methods.schema.json` 增补，两端逐字节同步（cmp/md5）后再写实现；同步证据记本 plan
- [ ] **状态机扩展实现细节（R2 Minor 三项，随手断言）**：①转移表补 `GRACE→DRAINING` 边（显式 stop 从 GRACE 出发经 stop() 首行 transitionTo(DRAINING)，缺边会抛 INVALID_STATE）；②`LiveRecordingSession.append` 守卫把 GRACE 加入合法态（在途后端请求采集不中断）；③宽限到期 →ABORTED 走 `abort()` 同步递减 `activeSessionCount`（漏减导致 TOO_MANY_SESSIONS 配额泄漏）——三项各配单元断言
- [ ] **状态机扩展（审查 Blocker 修复）**：新增 `GRACE` 态（不复用 DRAINING——其语义为 stop 专属 drain 瞬态，合法后继仅 SEALED/ABORTED，`DRAINING→ACTIVE` 被状态机禁止且与 reaper 判定冲突）：`ACTIVE→GRACE`（detach 触发）→ `ACTIVE`（resume）/ `ABORTED`（宽限到期）/ `SEALED`（显式 stop 走既有路径）。回归面：`RecordingState` 转移表 + `LiveRecordingSession.transitionTo` + reaper 判定（GRACE 不按孤儿 abort，由宽限定时器接管）+ 状态机文档
- [ ] **宽限到期触发源落点（审查 Major 修复）**：宽限定时器归 recorder 侧（复用既有 reaper ScheduledExecutorService 基础设施）；到期后 gateway 侧通知经**反向回调接口**——`DevToolsGatewayRuntime` 暴露加性注册面（如 `registerGraceExpiryNotifier` 或经 `IRecordingGatewaySpi` 回调方向反转的最小接口），由 recorder 定时器触发 runtime 通知 WS 会话（forceDetach 推送复用）——落点在实现时定并在 owner doc 回写
- [ ] 宽限语义：WS detach/onClose 时录制会话不再立即 abort——转 `GRACE` + 宽限定时器（`nop.devtools.recorder.detach-grace-ms`，默认 15s，0 = 关闭宽限维持现状即立即 abort）；宽限内 `record.resume` → ACTIVE（继续录制，条目连续）；到期 `onSessionEnded(grace-expired)`；显式 `record.stop`/`record.abort` 不受宽限影响
- [ ] 独立窗口：宽限与 lease TTL 解耦（会话租约到期仍按既有 sweep 语义）
- [ ] 单元测试：宽限内 resume 恢复 ACTIVE 且条目连续（serverSeq 不重置）；宽限到期 aborted(grace-expired)；宽限=0 行为回归不变；显式 stop 后 resume 拒绝
- [ ] owner doc 同步（宽限语义 + resume 契约）

Exit Criteria:

- [ ] resume 恢复路径绿（含条目连续性断言）；宽限到期路径绿；宽限关闭路径与既有行为一致（全量回归绿）
- [ ] 协议 schema 两端同步证据在案（md5 一致）
- [ ] owner doc 更新完成
- [ ] `ai-dev/logs/` 条目已更新

### Phase 3 — FT4.5 全链路 Proof + 真实容器裁定

Status: planned
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`

- Item Types: `Proof`

- [ ] E2E（真实 IoC + WS 控制面直驱 handler）：attach → record.start → 后端业务录制 + 前端条目经 capture.upload(kind=session) 上行合并 → detach（触发宽限）→ re-attach + record.resume → 再录制 → record.stop → export → 断言 bundle 同时含后端 steps + 前端 source 条目 + 结构合法 → H2 回放绿
- [ ] 真实容器裁定收口：核对本计划交付后是否出现可驱动 http-raw 的宿主集成面；无则再次显式裁定移出（记录 successor）
- [ ] 零开销回归：现有 recorder/gateway 全部测试保持绿

Exit Criteria:

- [ ] FT4.5 E2E 绿（含断连重连恢复段）
- [ ] 真实容器裁定有结论记录（落地或显式移出）
- [ ] 全量回归绿
- [ ] `ai-dev/logs/` 条目已更新

## Closure Gates

- [ ] 所有 Phase Exit Criteria 全部勾选
- [ ] 无 in-scope live defect / contract drift 被降级
- [ ] owner docs（gateway design + recorder 模块文档 + 上游 schema 同步证据）已同步
- [ ] 独立子代理 closure-audit 完成并记录证据
- [ ] **Anti-Hollow Check**：合并与恢复路径运行时真实可达（E2E 断言），无空方法体/静默跳过
- [ ] 模块级编译 + 测试退出码 0（recorder + gateway）
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` 退出码 0
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

（无——预设不延期；执行中新发现的延期项移入本节并写 Why Not Blocking Closure。）

## Non-Blocking Follow-ups

- 多端并发上行同一会话的条目序（按到达序 serverSeq 分配，不做全局时钟对齐——前端时钟锚已在 bundle clockAnchor 承载）。

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent:
- Evidence:

Follow-up:
