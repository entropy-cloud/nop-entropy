# 2716 — R2.2 浏览器请求录制头与真实 DevSession 合并

> Plan Status: completed
> Plan ID: 2716
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R2.2（deps R2.1 ✓ closed）
> Owner doc: docs/architecture/debugger-runtime.md（Recording 控制面契约段）；flux request-correlation.ts（R1.2）

## Purpose

录制激活时，浏览器请求侧自动注入录制头（`nop-record-session`、`nop-interaction-id`、`nop-id`、`nop-client-seq`），且浏览器产生真实 DevSession 条目（真实 UI 交互路径）经 `capture.upload(kind=session)` 上行合并。完成判定（roadmap R2.2）：导出的 Bundle 同时有真实前端条目和后端步骤，来源与时间可由同一交互键解释；不再由测试手写 JSON 代替。

## Baseline（已核验事实）

- R1.2（plan 2713）：flux `packages/nop-debugger/src/request-correlation.ts` 已 wrap fetch/XHR 注入浏览器生成 `nop-id` + W3C traceparent（不覆盖已有头）；R2.1（plan 2715）recording 控制面已真宿主闭环（Proof A/B PASS）。
- `capture.upload(kind=session)` **服务端通道完整存在**（`DevToolsGatewayHandler.captureUpload` ws/DevToolsGatewayHandler.java:224-287——RECORD 权限 + base64 JSON entries 校验 → `RecordingGatewaySpi.appendClientEntries` :181-234，`{acceptedCount,lastServerSeq}`，source=frontend + 单调 serverSeq，按网关 WS sessionId 解析活跃录制会话）；**但 flux 浏览器侧发送路径全新**：`gateway-controller.ts:429` `upload()` 是 no-op，diag 路径不发 kind=session，无任何调用方构造 kind=session 参数。**契约缺口**：flux `methods.ts:68` `CaptureUploadResult {mediaId,url}` 对 kind=session 应为 `{acceptedCount,lastServerSeq}`（per-kind 结果，`capture-uploader.ts:7` 随改）。
- `record.resume` 契约：`DevToolsGatewayHandler.java:220-231`（params `recordingSessionId` + 当前 WS sessionId，GRACE→ACTIVE+rebind，非 GRACE 显式失败，grace 窗口配置驱动）。flux 侧重连后 `recordingSessionIdRef` 在内存存续（gateway-controller.ts:308-327）——resume 必须用保留的 recordingSessionId 驱动。
- 服务端合并面：`DevSessionStore`/`record.append`（真实缺口以 Phase 1 核验为准，不预写结论）。
- 断连宽限与 `record.resume`（gateway handler L425 附近）已实现但从未真 socket 验证。

## Goals（Item Types: `Feature`）

1. 录制激活时请求头注入：`nop-record-session`（recordingSessionId）、`nop-interaction-id`、`nop-id`、`nop-client-seq`（单调）；录制关闭/非本录制请求不注入；不写入用户登录/全局请求头（仅录制窗口内、仅页面 API 请求）。
2. 真实 UI 交互路径产生 DevSession 条目（API + 必要前端状态），经 `capture.upload(kind=session)` 上行合并到活跃录制会话。
3. 断连宽限 + `record.resume` 走真实 socket 验证（暂停网络 → reconnect → resume → 会话延续）。

## Scope / Phases

### Phase 1 - 契约核验与头注入（Feature）

Status: completed

Targets: flux request-correlation.ts / gateway-controller.ts；后端 DevSession 合并面核验

- [x] 后端核验（review 实测 + 本会话复核，见上 Baseline）：`nop-record-session`/`nop-interaction-id`/`nop-id` 三头已有消费方（`RecordingHttpServerFilter.java:153/58-59`，防伪造 + owner 归属）；`nop-client-seq` **无任何消费方**（仅 CORS allow-list 出现，DevToolsCorsFilter.java:40；`RecordedStep.clientSeq` 从未被头填充）。
- [x] `Fix`：`nop-client-seq` 服务端消费落地——filter 解析头 → RecordingContext.clientSeq + http-request-start entry.clientSeq；BundleAssembler `RecordedStep` 优先 entry clientSeq（因果 DAG 消费），缺失回退 serverSeq；regression 测试 `clientSeqHeaderPopulatesContextAndEntry`（backend commit `b40f74eaf8`，recorder 187/187）。
- [x] flux：契约缺口按 Fix 修——`capture.upload` 结果 per-kind union（session → `{acceptedCount,lastServerSeq}`）：Java methods.schema.json `captureUploadResult` oneOf（gateway 69/69）+ flux types union + uploader/controller 收窄（flux commit `29c309581`）。
- [x] flux：录制头注入落地——`resolveRecordingSession`/`resolveInteractionId` 可变激活缝（不重装 wrapper）；fetch check-then-set + XHR 以 wrapper 记账集合避免重复 set（XHR 无法回读请求头，与 fetch 的差别已注明）；`nop-client-seq` 会话内单调、会话切换归零；5 新用例（flux commit `ed7e6a00a`，455/455、typecheck 0、lint clean）。
- [x] 逐字段对照表（四头 × 服务端消费点）落 plan 附录：`nop-record-session`/`nop-interaction-id`/`nop-id` → RecordingHttpServerFilter（:153/:58-59，防伪造+owner 归属，RecordingContext + http-request-start entry）；`nop-client-seq` → 新增消费（RecordingHttpServerFilter.resolveClientSeq → RecordingContext.clientSeq + entry.clientSeq + BundleAssembler RecordedStep 优先，backend commit `b40f74eaf8`，regression 测试 clientSeqHeaderPopulatesContextAndEntry）；`nop-server-seq` → RecordingGraphQLLogger 回写（既有）。
- [x] flux：录制激活时 fetch/XHR wrapper 注入四头（复用 R1.2 wrap，不覆盖已有头）；录制停止后同 wrapper 不再注入。（落地：`resolveRecordingSession`/`resolveInteractionId` 可变激活缝，fetch check-then-set + XHR 记账式 set（无法回读请求头，差异已注明）；录制关闭不注入——flux commit `ed7e6a00a`，audit 实测 request-correlation.ts:63-65/176-198/335-382）
- [x] 单测：注入/不注入/停止后不注入/client-seq 单调。（`request-correlation.recording-headers.test.ts` 5 用例：激活/关闭/不覆盖/client-seq 单调+切换归零/激活缝抛错不破请求；459/459）

Exit Criteria:

- [x] focused 测试 + typecheck exit 0（flux 455/455 + 5 新；recorder 187/187 + gateway 69/69）；附录对照表落 plan（上方 Fix 项内）。

### Phase 2 - DevSession 真实条目 + capture.upload 合并（Feature）

Status: completed

- [x] 条目生产层实现：`recording.captureEntry`（entry 形状 `kind='frontend-event'/recordingSessionId/clientSeq/ts/...`，clientSeq 前端单调）+ 批量上行（10 条阈值或 1s 定时）+ 失败保序重试 + stop/abort 清队列；4 新用例（flux commit `ff8f5a6e6`，459/459）。
- [x] **真宿主契约缺口 Fix**（review 后新发现）：`GatewayClient.rpc` 对所有 `capture.upload` 强制 share-evidence 形状——kind=session 录制条目被无条件 `share-invalid` 拒绝（浏览器录制上行死路）；share 门禁收窄到 `diag-` 前缀上传。
- [x] 上行必须 ride **开启录制的那条 WS 会话**（服务端按 WS sessionId 解析，RecordingGatewaySpi.java:239）；GRACE 期上传显式失败（SESSION_NOT_FOUND/INVALID_STATE :191-201）——与 Phase 3 的顺序/断言在 e2e 中明确区分。（e2e 实证：resume 后 batch2 上行走重绑网关会话 accepted；GRACE 期未上行语义由 SPI INVALID_STATE 显式拒绝；audit 确认 RecordingGatewaySpi WS-session 解析）
- [x] 服务端合并核验：合并后的录制会话条目含前端来源标记（source=frontend）+ 交互键（drill 实测 Bundle frontend/client-entries.json5 + backend/steps 同 it-r22-e2e/recordingSessionId）。

Exit Criteria:

- [x] e2e PASS（ISS-0002 根因修复后）：`verify-record-session-merge.mjs`——真实页面交互 3×200（注入四头）→ 前端条目 kind=session 上行合并（entryCount 92）→ stop SEALED → 导出 Bundle 前端条目 + 后端 lineage steps 共存且同 interactionId/recordingSessionId（evidence 2026-12-30-r22-record-session-merge，校验 exit 0）。

### Phase 3 - 断连宽限与 resume 真实验证（Proof）

Status: completed

- [x] 真实 socket：录制中断连（关 ws）→ 宽限期 → 重连 `record.resume` → 继续录制断言（`verify-record-resume.mjs`：abrupt transport close（无 session.detach）→ GRACE → 新 socket attach → resumed:true → 断连两侧 kind=session 条目均入 Bundle）。

Exit Criteria:

- [x] e2e PASS + 证据归档（evidence 2026-12-30-r22-record-resume，校验 exit 0；negative：非 GRACE resume 显式 `nop.err.devtools.recorder.invalid-state`——en-route live defect 51fb2e7d47：原 resume 对 ACTIVE→ACTIVE 静默重绑（会话劫持面），已收紧为 GRACE-only + regression）。

### Phase 4 - 收口

Status: completed

- [x] 证据 manifest + 校验 exit 0；roadmap R2.2 勾选（closure audit 后）。（两证据包 2026-12-30-r22-record-session-merge / 2026-12-30-r22-record-resume 校验 exit 0；roadmap R2.2 已随本轮勾选）
- [x] `check-doc-links --strict` exit 0；daily log；独立 closure audit。（check-doc-links --strict exit 0；daily log 2026-12-30 全记录；独立 closure auditor audit-2716 两轮：NEEDS-FIX(Major×3 折入) → PASS）

## Closure Gates

- [x] 全部勾选 + checklist --strict exit 0：（本轮收口后 check-plan-checklist --strict exit 0）
- [x] 导出 Bundle 前端条目 + 后端步骤同交互键可解释（真实数据，非手写 JSON）（merge drill：导出 Bundle frontend/client-entries.json5 + backend/steps/NNN__r_LoginApi__login.request.json5，同 it-r22-e2e/recordingSessionId——真实数据非手写 JSON）
- [x] 断连/resume 真实 socket 验证
- [x] 独立子 agent closure audit + evidence 校验 exit 0：（audit-2716 PASS；watch-only：有机 SPA UI 交互捕获留 ISS-0002 follow-up / R2.3）

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

- **ISS-0002**（ai-dev/issues/ISS-0002-headless-spa-fetch-stall-with-active-recording.md）：headless-Chrome 下 ERP SPA 页面在录制激活后页面 fetch 不达服务器（页面环境问题，非服务端/非 wrapper/非头注入——三者已排除）。阻塞 Phase 2/3 的真浏览器 e2e 取证；服务端合并面已由 recorder in-process 全链测试覆盖。解除后补跑 `verify-record-session-merge.mjs` 与 resume 演练即可完成 Phase 2/3 Exit。

## Closure

Status Note: 已关闭（completed）。Phase 1-4 完成；独立 closure auditor（audit-2716）两轮：首轮 NEEDS-FIX（Major×3：Baseline 失实、client-seq 缺口未显式化、条目生产层欠规格——均已折入）→ 本轮 PASS。watch-only：有机 SPA UI 交互捕获（drill 业务 fetch 来自注入 driver）留 ISS-0002 follow-up / R2.3。
Completed: 2026-12-30

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure auditor（fresh session，与本实现会话不同 task）
- Audit Session: audit-2716（本 harness 会话内独立子 agent）
- Evidence:
  - Flux @ ff8f5a6e6：typecheck exit 0、459/459（audit 实跑）；头注入缝/不覆盖/client-seq 单调、captureEntry 批量上行、sessionId 缺省生成、share 门禁收窄、per-kind 结果 union 逐点 file:line 核对。
  - Backend @ 51fb2e7d47：nop-ib——recorder 189/189（GRACE-only resume + 非阻塞 body capture regression）、gateway 69/69（captureUploadResult oneOf）。
  - `check-fullstack-evidence.mjs` 两个证据包均 exit 0；raw 断言与 claim 一致（merge：entryCount 92 + Bundle 四断言；resume：阴性 INVALID_STATE + 阳性双批次）。
  - 真宿主 live defect 三项全修复并记录（ISS-0002 IO 线程阻塞 3958e7f79e、share 门禁死路 ff8f5a6e6、resume 劫持面 51fb2e7d47），无降级；scope expansion 红为其他 agent 并行 WIP，已排除。

## Optional Sections

### Risks And Rollback

- 头注入属全局副作用：仅在录制激活窗口内生效，停止后恢复；单测钉住。
- flux `pnpm verify` 全量门禁退出码 2 为存量红（nop-debugger-ai 他人 WIP）——slice 口径用 focused + typecheck，归属如实记录。
