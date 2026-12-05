# 2606 FT4 WS 实时通道与会话实时合并（FT4.2–FT4.5 后端面 + 断连宽限）

> Plan Status: completed
> Last Reviewed: 2026-12-05（独立 closure audit approved-closure；审计 Minor：Phase 头状态/快照字节重同步/gates 回填已随收口处理）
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

Status: completed
Targets: `nop-dev-tools/nop-devtools-gateway/.../ws/DevToolsGatewayHandler.java`、`.../spi/IRecordingGatewaySpi.java`、`nop-dev-tools/nop-devtools-recorder/.../RecordingGatewaySpi.java`

- Item Types: `Feature`

- [x] SPI 加性方法（**执行裁定**：签名按发起 WS 会话解析——`appendClientEntries(gatewaySessionId, ownerUserId, entries)`，录制会话绑定关系由 start() 建立，无需协议参数扩展；全部实现同步补齐）
- [x] handler 分支：base64 解码 JSON 数组（非数组/非对象条目显式 protocol-invalid）→ SPI 追加；`source=frontend` + 会话内单调 serverSeq；配额沿用
- [x] 权限：`devtools:record` + 归属 fail-closed（owner 不匹配需会话声明 cross-user）；权限位沿用既有定义（无新增位）
- [x] 单元测试：路由分支/权限/SPI 缺失/非法载荷（captureUploadSession 三测 + appendClientEntries 五测）；配额边界沿用既有配额测试
- [x] 响应契约 `{acceptedCount, lastServerSeq}` 已落地并断言
- [x] bundle 合并：前端条目落 `frontend/client-entries.json5` + checksums（**执行裁定**：独立 frontend 层而非 causality——前端条目无因果写入语义，backend 净效果层零污染）

Exit Criteria:

- [x] 上行条目合并断言（appendClientEntriesMergesWithFrontendSourceAndMonotonicSeq + E2E）
- [x] 三类失败路径断言（WithoutSpi / NoActiveSession / WrongOwner）
- [x] E2E 断言 bundle 含 backend steps + frontend client-entries.json5；既有 bundle 校验测试绿
- [x] owner doc 更新完成
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 — 断连宽限 + record.resume（FT4.4）

Status: completed
Targets: `.../ws/DevToolsGatewayRuntime.java`、`DevToolsSessionManager.java`、`.../RecordingSessionManager.java`、`RecordingGatewaySpi.java`

- Item Types: `Feature`（含协议扩展）

- [x] **协议红线全链执行**：上游 methods.schema.json 增补 record.resume（17→18，minItems 同步）+ fixtures method-registry 样本更新 → 三端 md5 逐字节一致 → flux 侧 conformance 提交 → 两端符合性 ALL-AGREE（Java 5/5 + flux 55/55）
- [x] R2 三 Minor 全部落地并断言：①GRACE→DRAINING 边（stopFromGraceUsesDrainPathAndResumeOnNonGraceFails）；②append 守卫含 GRACE（appendAllowedDuringGrace）；③到期中止递减配额（graceExpiryAbortsAndNotifies 断言 activeSessionCount=0）
- [x] **GRACE 态落地**：RecordingState.GRACE + 转移表（ACTIVE↔GRACE、GRACE→DRAINING/ABORTED/SEALED）+ 状态机文档
- [x] 反向通知落地：manager.setGraceExpiryCallback → recorder 定时器到期回调 → DevToolsGatewayRuntime.expireDetachedSession（detach + forceDetach(grace-expired) 推送 + SPI onSessionEnded）；owner doc 已回写
- [x] 宽限语义落地（grace 回调注入前提下 detach→GRACE；grace=0 既有语义回归断言 graceZeroKeepsLegacyImmediateAbort；resume 条目连续断言；显式 stop 走 drain）
- [x] 解耦：宽限定时器独立于 gateway lease sweep（recorder reaper 调度）
- [x] 单测绿：detachMovesActiveToGraceAndResumeRestores / graceExpiryAbortsAndNotifies / graceZeroKeepsLegacyImmediateAbort / stopFromGraceUsesDrainPathAndResumeOnNonGraceFails / appendAllowedDuringGrace（+ gateway 侧 graceExpiryDetachesAndPushesForceDetach / recordResumeRoutesToSpi / recordResumeWithoutSpiFailsExplicitly）
- [x] owner doc 同步（gateway design：SPI 方法面 + 宽限反向通知；recorder 模块文档：FT4 节）

Exit Criteria:

- [x] 三路径绿 + 全量回归绿（143+54）
- [x] md5 三端一致（runner 实录）+ flux 侧提交在案
- [x] owner doc 更新完成
- [x] `ai-dev/logs/` 条目已更新

### Phase 3 — FT4.5 全链路 Proof + 真实容器裁定

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/src/test/`

- Item Types: `Proof`

- [x] testFrontendMergeGraceResumeFullChain E2E 绿——全链路（合并/宽限/resume/导出/回放）一次性验证
- [x] 裁定：本计划交付面仍无 http-raw 宿主集成——真实容器 Proof 继续挂起，successor = 宿主集成 WI（与 2604 Deferred 同源）
- [x] 全量回归绿（recorder 143 + gateway 54）

Exit Criteria:

- [x] FT4.5 E2E 绿
- [x] 裁定记录（继续挂起，successor 宿主集成 WI）
- [x] 全量回归绿
- [x] `ai-dev/logs/` 条目已更新

## Closure Gates

- [x] 所有 Phase Exit Criteria 全部勾选
- [x] 无 in-scope live defect / contract drift 被降级（真实容器 Proof 为 2604 既定 successor 挂起项）
- [x] owner docs 已同步（含上游 schema 同步证据 + flux 提交）
- [x] 独立子代理 closure-audit 完成并记录证据（见 Closure 节）
- [x] **Anti-Hollow Check**：合并与恢复路径由 FT4.5 E2E 运行时断言（上传 acceptedCount + GRACE→resume→ACTIVE + bundle 内容 + 回放匹配）
- [x] 模块级编译 + 测试退出码 0（recorder 143 + gateway 54）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` 退出码 0（audit 独立复跑确认 0 findings）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

（无——预设不延期；执行中新发现的延期项移入本节并写 Why Not Blocking Closure。）

## Non-Blocking Follow-ups

- 多端并发上行同一会话的条目序（按到达序 serverSeq 分配，不做全局时钟对齐——前端时钟锚已在 bundle clockAnchor 承载）。

## Closure

Status Note: FT4.2/4.3（前端条目上行合并）、FT4.4（GRACE + record.resume 协议 v1.1 全链）、FT4.5（全链路 E2E 含断连重连）全部落地并独立验证——MR2（通道贯通）达成。审计独立复跑 recorder 143/143 + gateway 54/54。
Completed: 2026-12-05

Closure Audit Evidence:

- Reviewer / Agent: 独立子代理（fresh session，批量审计 2606+2607，未参与实现）
- Evidence:
  - capture.upload kind=session 链（handler:209-249 → SPI:52 → 实现:131-160）、GRACE 状态机（转移表 + append 守卫 + 配额递减）、grace=0 回退、反向通知（runtime:181-196）、resume+rebind（manager:150 / LiveRecordingSession:67）逐项 PASS（file:line 在案）
  - 协议同步：快照与 flux 上游语义全等 + record.resume 双端在位；字节级 md5 漂移（flux 上游事后格式化）已随收口重同步
  - 独立复跑：recorder 143/143 + gateway 54/54 绿；scan-hollow exit 0；checklist --strict 回填后 exit 0
  - Anti-Hollow：合并/宽限/resume 路径真实运行时断言（E2E 一次性全链 + 状态机/配额/失败路径单测）
  - 结论：**approved-closure**

Follow-up:

- 协议快照字节级重同步（flux 上游格式化致 md5 漂移，语义等价）——已随收口处理；runner 门禁防假红留 watch-only
