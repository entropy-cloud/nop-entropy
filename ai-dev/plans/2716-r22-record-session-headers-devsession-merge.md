# 2716 — R2.2 浏览器请求录制头与真实 DevSession 合并

> Plan Status: draft
> Plan ID: 2716
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R2.2（deps R2.1 ✓ closed）
> Owner doc: docs/architecture/debugger-runtime.md（Recording 控制面契约段）；flux request-correlation.ts（R1.2）

## Purpose

录制激活时，浏览器请求侧自动注入录制头（`nop-record-session`、`nop-interaction-id`、`nop-id`、`nop-client-seq`），且浏览器产生真实 DevSession 条目（真实 UI 交互路径）经 `capture.upload(kind=session)` 上行合并。完成判定（roadmap R2.2）：导出的 Bundle 同时有真实前端条目和后端步骤，来源与时间可由同一交互键解释；不再由测试手写 JSON 代替。

## Baseline（已核验事实）

- R1.2（plan 2713）：flux `packages/nop-debugger/src/request-correlation.ts` 已 wrap fetch/XHR 注入浏览器生成 `nop-id` + W3C traceparent（不覆盖已有头）；R2.1（plan 2715）recording 控制面已真宿主闭环（Proof A/B PASS）。
- `capture.upload(kind=session)` 通道已存在（gateway-controller `upload`/`uploadDiagnosticBundle`，SPI missing 时同码 `nop.err.devtools.method-not-implemented` 不同 method 参数——按 code+method 识别）。
- 服务端合并面：`DevSessionStore`/`record.append`（真实缺口以 Phase 1 核验为准，不预写结论）。
- 断连宽限与 `record.resume`（gateway handler L425 附近）已实现但从未真 socket 验证。

## Goals（Item Types: `Feature`）

1. 录制激活时请求头注入：`nop-record-session`（recordingSessionId）、`nop-interaction-id`、`nop-id`、`nop-client-seq`（单调）；录制关闭/非本录制请求不注入；不写入用户登录/全局请求头（仅录制窗口内、仅页面 API 请求）。
2. 真实 UI 交互路径产生 DevSession 条目（API + 必要前端状态），经 `capture.upload(kind=session)` 上行合并到活跃录制会话。
3. 断连宽限 + `record.resume` 走真实 socket 验证（暂停网络 → reconnect → resume → 会话延续）。

## Scope / Phases

### Phase 1 - 契约核验与头注入（Feature）

Status: planned

Targets: flux request-correlation.ts / gateway-controller.ts；后端 DevSession 合并面核验

- [ ] 后端核验：`nop-record-session` 等头在服务端被谁消费（DevSession 合并面/网关），逐字段对照写附录表；真实缺口按 Fix 修（upstream-first）。
- [ ] flux：录制激活时 fetch/XHR wrapper 注入四头（复用 R1.2 wrap，不覆盖已有头）；录制停止后同 wrapper 不再注入。
- [ ] 单测：注入/不注入/停止后不注入/client-seq 单调。

Exit Criteria:

- [ ] focused 测试 + typecheck exit 0；附录对照表落 plan。

### Phase 2 - DevSession 真实条目 + capture.upload 合并（Feature）

Status: planned

- [ ] 真实 UI 交互（点击/API 调用）产生 DevSession 条目并上行合并（`capture.upload(kind=session)`）。
- [ ] 服务端合并核验：合并后的录制会话条目含前端来源标记 + 交互键。

Exit Criteria:

- [ ] e2e：真实页面交互 → 导出（或 status/entryCount 增长）可见前端条目与后端步骤共存，交互键一致。

### Phase 3 - 断连宽限与 resume 真实验证（Proof）

Status: planned

- [ ] 真实 socket：录制中断连（关 ws）→ 宽限期 → 重连 `record.resume` → 继续录制断言。

Exit Criteria:

- [ ] e2e PASS + 证据归档。

### Phase 4 - 收口

Status: planned

- [ ] 证据 manifest + 校验 exit 0；roadmap R2.2 勾选（closure audit 后）。
- [ ] `check-doc-links --strict` exit 0；daily log；独立 closure audit。

## Closure Gates

- [ ] 全部勾选 + checklist --strict exit 0
- [ ] 导出 Bundle 前端条目 + 后端步骤同交互键可解释（真实数据，非手写 JSON）
- [ ] 断连/resume 真实 socket 验证
- [ ] 独立子 agent closure audit + evidence 校验 exit 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

（待 Phase 1 核验后补。）

## Closure

Status Note: 未关闭。

## Optional Sections

### Risks And Rollback

- 头注入属全局副作用：仅在录制激活窗口内生效，停止后恢复；单测钉住。
- flux `pnpm verify` 全量门禁退出码 2 为存量红（nop-debugger-ai 他人 WIP）——slice 口径用 focused + typecheck，归属如实记录。
