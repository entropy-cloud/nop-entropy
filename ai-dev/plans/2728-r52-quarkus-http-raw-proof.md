# 2728 — R5.2 真实容器的 HTTP 原始请求捕获证明（Proof）

> Plan Status: completed（独立 closure audit PASS；3 Minor 随收口处理：证据文件名对齐、roadmap 勾选同步确认、dirty 指纹口径注明）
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

## 现状盘点（锚点，审查修订）
- R2.1 已实证 graphql 协议捕获；http-raw 入口 = RecordingHttpServerFilter 对非 graphql
  路径的原始捕获（模式 nop.devtools.recorder.http-raw-body-capture=auto/on/off）。
- **注册面（换宿主裁定依据）**：filter 是 Nop IHttpServerFilter（非 servlet filter），
  经 recorder-defaults.beans.xml:74 注册为 bean，由 nop-quarkus-web HttpServerFilterRegistrar
  （:59-96）经 Quarkus Vert.x Filters **全局**注册（sys 段 order 20），覆盖 /graphql、
  /r/* 全部路径——链在，问题只在归属核验。死代码区分：旧 captureRequestBody
  （RecordingHttpServerFilter.java:267-312）与新 :213-254 并存，引用以新为锚。
- **归属核验（Major-1）**：login 前端点 userId=null → ownerMatched=false 默认拒录
  （:197-202）→ 主证明端点改用**已认证**业务 REST JSON POST（带 Bearer 的 /r/* biz 端点）。
- **不消费业务流机制（Minor-1）**：VertxHttpServerContext.java:62-69 构造期订阅
  request().body() 缓存 bodyTextSnapshot（多订阅安全）——快照订阅在 filter 建立时而非
  读时；验证点=快照存在 + 业务收到完整 body + bundle 含 body 三者同时成立。
- **真实宿主与可复跑启动命令（Major-2，roadmap:208 要求记入 plan）**：
  - 启动模块：nop-app-erp（app-erp-all 打包 quarkus-app），宿主 = Quarkus HTTP
    （nop-quarkus/nop-quarkus-web，Quarkus 4.0.0.Beta1 line，bootstrap-runner workaround
    4.0.2 替换 lib/boot/quarkus-bootstrap-runner-4.0.0.Beta1.jar）。
  - 可复跑启动命令（cwd=/Volumes/data2/app/nop-app-erp/_tmp/r22-erp-run）：
    `java -Dfile.encoding=UTF8 -Dquarkus.profile=dev -Dquarkus.http.port=18119
    -Dquarkus.http.host=127.0.0.1 -Dquarkus.datasource.jdbc.max-size=20
    -Dnop.graphql.schema-introspection.enabled=true -Dnop.devtools.gateway.enabled=true
    -Dnop.devtools.recorder.enabled=true -jar /Volumes/data2/app/nop-app-erp/_tmp/r22-erp-app/quarkus-run.jar`

## 设计
1. **http-raw 捕获**：已认证会话内向非 graphql 业务 REST 端点 POST JSON 原始体 →
   bundle http-raw 条目含请求体；不消费业务流 = 快照机制（VertxHttpServerContext:62-69
   构造期订阅）+ 业务 200 完整处理 + bundle 含 body 三证同时成立。
2. **关闭捕获（Minor-2 口径收窄）**：off 只跳过 body 捕获（:215/:88），bundle 仍写
   http-request-start/end 条目（:84/:136）——断言限定为"业务响应一致 + 无 requestBody
   字段"，非 bundle 与无 recorder 完全相同。
3. **capture gap 种类（Minor-3 定案）**：超限 → `http-raw-body-truncated`（:238-241，
   >64K chars，用 >64KB JSON POST 构造）；`http-raw-body-pending`（:222-228）在 Quarkus
   真宿主**不可达**（VertxHttpServerContext:425-430 快照缺失立即 complete("")）——按
   "如实上报"声明记录该事实，不判失败。

## Phases
### Phase 1：http-raw 捕获黑盒 + off 对照 + gap 实测
Status: completed
Exit Criteria:
- [x] 真实 HTTP POST（/r/ErpAstDepreciationSchedule__findList，已认证）：bundle 条目
      001 body（解析后对象）+ 业务 200 完整处理 ✓；002 大体（70KB）→ body 原文 +
      bodyCaptureGap=http-raw-body-truncated ✓（raw/r52-capture-run.json）。
- [x] capture=off 对照（重启 -D...http-raw-body-capture=off）：业务 200 一致、bundle
      条目仍在（start/end）但无请求体 ✓（raw/r52-off-run.json）。
- [x] capture gap：truncated 实测；pending 分支真宿主不可达（快照缺失即 complete("")）
      按审查结论如实记录。
### Phase 2：证据包 + validator + closure audit + roadmap 勾选 + completed
Status: completed
Exit Criteria:
- [x] 证据包 validator OK；独立 closure audit PASS（3 Minor 随收口：raw/r52-*-run.json
      命名对齐、勾选同步、dirty 指纹口径注明）。

## 风险
- 非 graphql 端点的选择：login 端点是否走同一 filter 链（若 login 在 filter 之前，
  换业务 REST 端点）；请求体捕获的容器能力（auto 模式探测结果如实记录）。
