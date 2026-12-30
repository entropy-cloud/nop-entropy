# 2728 — R5.2 真实容器的 HTTP 原始请求捕获证明（Proof）

> Plan Status: draft
> Date: 2026-12-31
> Last Reviewed: 2026-12-31（draft，待对抗审查）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R5.2（deps R2.1 ✓）
> Owner: lead（goal-driven）

## Goals / Non-Goals
- Goals：固定真实宿主 = Quarkus HTTP 运行时（nop-quarkus/nop-quarkus-web），记录实际
  启动模块/版本/一条可复跑启动命令；证明 `http-raw` POST 请求体由 RecordingHttpServerFilter
  捕获且不消费业务流（业务仍收到完整请求）；关闭捕获后行为与无 recorder 一致；错误/
  超限按声明落入 capture gap。
- Non-Goals：mock FilterChain/stub/类名探测（禁止）；Console UI（R5.1）。

## 现状盘点（锚点）
- R2.1 已实证 graphql 协议捕获（bundle 含 graphql.request/response）；http-raw 入口 =
  RecordingHttpServerFilter 对非 graphql 路径的原始捕获（捕获模式
  nop.devtools.recorder.http-raw-body-capture=auto/on/off，NopRecorderConfigs）。
- 真实宿主即当前 ERP 运行方式（Quarkus run jar，quarkus-run.jar 4.0.x + bootstrap-runner
  workaround），启动命令已在各证据 manifest 记录。

## 设计
1. **http-raw 捕获**：向 ERP 的非 graphql HTTP 端点 POST 原始请求体（如 /r/LoginApi__login
   JSON POST 或任一非 graphql 业务 REST 路径），录制开启 → bundle 中 http-raw 条目含
   请求体（body 与业务收到的一致）；业务响应正常（不消费请求流的证明 = 业务成功 + 请求
   体在 bundle 中同时存在）。
2. **关闭捕获**：http-raw-body-capture=off 重启 → 同请求 200 且 bundle 无请求体条目
   （与无 recorder 行为一致）。
3. **capture gap**：超限/不可缓冲体（如 chunked/stream 大体）按声明落 gap（实测语义
   如实上报）。

## Phases
### Phase 1：http-raw 捕获黑盒 + off 对照 + gap 实测
Status: planned
Exit Criteria:
- [ ] 真实 HTTP POST 请求体在 bundle http-raw 条目中可见且业务 200 完整处理。
- [ ] capture=off 对照：bundle 无请求体条目、业务行为一致。
- [ ] 错误/超限 capture gap 如实上报。
### Phase 2：证据包 + validator + closure audit + roadmap 勾选 + completed
Status: planned
Exit Criteria:
- [ ] 证据包 validator OK；closure audit PASS。

## 风险
- 非 graphql 端点的选择：login 端点是否走同一 filter 链（若 login 在 filter 之前，
  换业务 REST 端点）；请求体捕获的容器能力（auto 模式探测结果如实记录）。
