---
id: ISS-0002
title: Headless-Chrome e2e 环境下 ERP SPA 页面的 fetch 在录制激活后不达服务器（页面环境问题，非服务端）
status: open
severity: major
source:
  kind: auto-discovered
  via: test
reported: 2026-12-30
reporter: lead（fullstack-trace-recorder roadmap R2.2 执行，plan 2716 Phase 2 e2e）
---

## 现象

真实 ERP 页面（http://127.0.0.1:18119/，headless Chrome via flux-test-server launcher）中：
request-correlation 安装（录制激活缝 `resolveRecordingSession` 返回活跃 recordingSessionId）且网关
`record.start` 成功后，页面对 `/r/LoginApi__login`（和 `/r/ErpMdPartner__query/findPage.json`）的
`fetch` 永不完成——请求**未到达服务器**（ERP OTEL/console 无对应 span；curl 携带完全相同的注入头
`nop-record-session`（真实活跃会话）/`nop-interaction-id`/`nop-id`/`nop-client-seq`/`traceparent`
→ 200/404 均即时返回）。页面主线程存活（driver 轮询 `1+1` 正常返回），但 async IIFE 停在首个 biz
fetch，且后续 CDP evaluate（读 steps 镜像）也会挂起。

## 已排除

- 服务端：curl 同头同 URL 即时响应（录制过滤/契约均不阻塞）。
- flux wrapper 本身：独立 bisect（同页面、wrapper 激活 + 真实 WebSocket 连接打开 + `/q/health`）
  fetch 正常完成 200。
- 头注入：check-then-set 不覆盖已有头；无无限循环。

## 未解触发条件

biz URL（`/r/...` 业务面）× 录制激活（服务端 ACTIVE 会话存在）× SPA 运行时环境三者交集。
/r21 演练（同页面、同 wrapper、WS attach，仅不做「录制激活后的页面 fetch」）与
r14（录制未激活时页面 fetch → api-failure → 服务器已录）均正常。页面加载偶发
`page-load-timeout`（服务器 200/2ms，浏览器侧加载挂起）也间歇出现，疑同源环境问题。

## 影响

plan 2716 Phase 2/3 的真浏览器 e2e（页面交互 → kind=session 上行 → 导出 Bundle 前后端条目关联；
断连 resume）无法在当前 headless 环境取证。服务端合并面已由
`nop-devtools-recorder` 的 in-process 全链测试（TestRecordingFullChainE2E，kind=session 上行 →
合并 → 导出）覆盖；flux 生产者由 459/459 单测覆盖——缺口仅在「真实浏览器 + 真实 SPA 页」这一层。

## 复现

`nop-entropy-e2e/scripts/verify-record-session-merge.mjs`（对 recorder-on 的 ERP 实例运行；
ws-outcome/steps 轮询停在 `pre-biz`，bizCalls 空）。
