# 全栈 DevTools 融合路线图：录制-回放-时间轴闭环（plan 2598 后继）

> 最后更新：2026-12-05（v2 — 终态：FT1–FT6 全部 done/显式裁定，MR1/MR2/MR3 达成、MR4 的 FT6 部分达成（B1 留 flux 轨道自管）；六份执行 plan（2603–2608）全部 approved-closure + 整体收口审计 approved（2026-12-05，watch-only ×2 见文末）。v1：2026-12-04 承接 plan 2598 completed 后的全部显式 deferred）
>
> **2026-12-29 复核：下文 `done` 与“整体收口”是 2026-12-05 的历史记录，不再作为当前可用性证据。** 当日重跑 recorder 为 183 测试 / 9 失败（`TestRecordingFullChainE2E` 8/8 在 IoC 装配阶段失败）；flux 控制面尚无 `record.*` 调用；没有真实 ERP E2E 录到 Bundle 的证据。剩余工作、当前基线与完成门由 `fullstack-trace-recorder-completion-roadmap.md` 接管；本文件保留历史记录，不删除原文。
> 上游：plan `ai-dev/plans/2598-fullstack-semantic-recording-replay.md`（completed，独立 closure audit approved-closure）· 设计 `ai-dev/design/fullstack-recording-replay-design.md` · 网关 owner doc `ai-dev/design/nop-devtools-gateway/design.md`
> 前端对应物：nop-chaos-flux 仓库 `nop-chaos-flux/packages/nop-debugger`（M0 协议 canonical，已含 record.* 17 方法）· flux debugger roadmap `nop-chaos-flux/docs/research/2026-11-17-flux-debugger-roadmap.md`（M4–M7 与 B1 未竟）
> 协议红线：`record.*`/`intercept.*` 协议变更必须先改上游 `nop-chaos-flux/packages/nop-debugger/protocol/methods.schema.json` 并两端逐字节同步（cmp 验证），再动实现。

## 目的

plan 2598 交付了"单请求贯穿、多请求因果排序、并行隔离"的录制-回放骨架（端到端绿测 TestRecordingFullChainE2E），但有六组能力显式 deferred。本路线图把它们组织为可独立交付、可独立验证的工作项，最终达成设计目标的完整形态：**前后端实时合并时间轴 + 全栈确定性回放**。

## 现状基线（2026-12-04 实测）

- 录制：三层采集器（HTTP filter / OperationInvoker / GraphQLLogger）+ 事务感知 ORM 收集 + SQL 轨迹 + VarCollector，graphql 入口载荷捕获已通；`runProxy` 请求体与 `http-raw` body 未捕获。
- 回放：H2 preserve-pk + 序列游标推进 + 血缘变量化 + nop-match 校验，E2E 绿。
- 关联：`SpanCorrelator`（interactionId → 后端 span）数据面就绪，`onServiceBoundary` 引擎就绪，**织入点未接**；`nop-trace` 链路透传已通。
- 合并：Bundle 导出时经 `frontendSessionRef` 静态合并已实现；**WS 实时通道未通**。
- 面板：前端时间轴双泳道、并行分支折叠展示未做（flux 侧 M4 语义 Why 面板同样未做）。

## Work Item Status

### FT1 — 服务边界织入：span 自动归集（合并时间轴的后端半边）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| FT1.1 | `InterceptFrameEngine.onServiceBoundary` 织入点：在 nop-rpc 服务调用边界（`ContextBinder` 同层）挂接 span 采集（service/耗时/异常摘要 → SpanCorrelator.record(interactionId, span)）；`intercepted`/`manual-intercept-applied` 上下文标记位写入 | done（plan 2603，独立 closure audit approved-closure）| `ai-dev/design/nop-devtools-gateway/design.md` | — |
| FT1.2 | 前端 `correlate.spansQuery` 消费：flux 面板 Timeline 双泳道渲染（前端 action/api 段 + 后端 span 段），点击互跳 | done（plan 2608，approved-closure：span 泳道 + 点击互跳 + 归因组件）| flux `nop-chaos-flux/docs/research/2026-11-17-flux-devtools-design.md` §10.3 | FT1.1 |
| FT1.3 | Proof：多步并行请求的 span 归集测试（同 interactionId 并发 3 请求 → spans 按提交序返回、droppedSpanCount 如实） | done（plan 2603）| — | FT1.1 |

### FT2 — 录制载荷补全：runProxy 与 http-raw

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| FT2.1 | `GraphQLWebService.runProxy` 请求体捕获（requestHeaders/serviceName/serviceMethod 已入 ctx 属性键，补 body 捕获入条目；`/px/*` 代理调用结果归档） | done（plan 2604，approved-closure）| plan 2598 Phase 1 deferred ② | — |
| FT2.2 | `http-raw` 入口 body 捕获（RecordingHttpServerFilter 读请求流需缓冲转发——注意不可消费流，用 tee 或容器 BufferingFilter 先例）；回放器 `http-raw` 拒绝逻辑保留但登记更精确的 captureGap（含已捕获体） | done（plan 2604；真实容器 Proof 移 FT4/宿主 WI）| — | FT2.1 |
| FT2.3 | Proof：proxy 步骤录制→回放分派（rpc-proxy 经 IRpcServiceInvoker）绿测 | done（plan 2604 `testRpcProxyRecordReplay`）| — | FT2.1 |

### FT3 — 并发与事务专项（Phase 5 deferred 验证矩阵）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| FT3.1 | `REQUIRES_NEW` 独立事务录制：内外事务分别晋升/丢弃，回放按事务边界分组重放 | done（plan 2605，approved-closure；暴露并修复回放分组缺失）| plan 2598 Phase 3 deferred | — |
| FT3.2 | 事务回滚路径 E2E：回滚后 Before-Image 不入库、expected CSV 反映净效果 | done（plan 2605）| — | — |
| FT3.3 | 懒加载专项：`onPostLoad` 触发的懒加载 SQL 不重复计数、不污染 readSet | done（plan 2605）| — | — |
| FT3.4 | `partial-before-image` 与序列表过滤：封存期读集缺列补全告警、`nop_sys_sequence` 等序列表从录制集排除 | done（plan 2605；告警面为新实现）| — | — |
| FT3.5 | 并发干扰矩阵：同会话并发 10 请求 + 跨会话并发录制，断言 serverSeq 全局单调、无串线 | done（plan 2605；完成序分配语义钉死）| — | — |
| FT3.6 | 裸 JDBC 联动：DaoMetricsWrapper 接线后的 raw-jdbc-write/read captureGap 在含 JDBC 混用的业务流中实测 | done（plan 2605；gap 扩归属字段）| plan 2598 Phase 1 | — |

### FT4 — WS 实时通道与前端会话合并

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| FT4.1 | 前端 WS 客户端接入 `/ws/devtools-gateway`（flux 侧 DevToolsHost 面板挂线，session.attach + capabilities 协商 + record.* 调用面） | done（flux gateway-controller 已实现，2608 勘测确认）| flux `nop-chaos-flux/nop-debugger-ai.md` 面板 seam | — |
| FT4.2 | `capture.upload` `kind="session"` 委派 `ICaptureMediaStoreSpi` 接线（网关侧已有路由，SPI 默认实现归 recorder） | done（plan 2606，approved-closure；执行裁定按 WS 会话解析，SPI appendClientEntries）| plan 2598 Phase 2 `[~]` 项 | FT4.1 |
| FT4.3 | DevSession 实时合并：前端录制条目经 WS 上行 → recorder 会话合并（`frontendSessionRef` 从静态 Bundle 合并升级为实时追加） | done（plan 2606；bundle frontend/client-entries.json5）| fullstack-recording-replay-design §前端 | FT4.1 |
| FT4.4 | 断连宽限独立窗口（当前 detach 即终结）：15s 配置化宽限 + `onSessionEnded(grace-expired)`，重连恢复会话 | done（plan 2606；GRACE 新态 + record.resume 协议 v1.1 上游先行）| plan 2598 Phase 2 `[~]` 项 | FT4.1 |
| FT4.5 | Proof：前端录制 → WS 上行 → export → H2 回放全链路绿测（含断连重连恢复） | done（plan 2606 testFrontendMergeGraceResumeFullChain）| — | FT4.3 |

### FT5 — 观测面板与时间旅行整合（flux 侧）

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| FT5.1 | Timeline 双泳道 + 并行分支折叠（同操作多请求聚合展示，clientSeq/serverSeq 对齐） | done（plan 2608；执行裁定：面板事件模型无 clientSeq/serverSeq，以 attempt+时间戳对齐）| flux devtools design §5/§10.3 | FT1.2 |
| FT5.2 | Why 面板接入后端 span：`explainNodeFailure` 归因链延伸到服务端异常摘要（经 interactionId 关联） | done（plan 2608；执行裁定：面板侧 GatewayFailureAttribution 异步承载，同步 API 零变更）| flux devtools design §7 | FT1.2 |
| FT5.3 | 录制回放入口整合进 Test Console（flux 侧 Console v2 的历史 run/诊断页挂 DevSession/Bundle） | 裁定移出（plan 2608；前置=M5 replayer 定稿 + Java→test-server 通道，successor 在案）| flux E4 Console v2 | FT4.5 |

### FT6 — 导出形态与协议完备

| # | Work Item | Status | Owner Doc | Deps |
|---|-----------|--------|-----------|------|
| FT6.1 | `bundle-zip-base64` 导出形态（SHA-256 复用 FixtureBundleExporter.sha256；大 zip 分块上行协议若超出 WSS 帧预算则走 capture.upload session 通道） | done（plan 2607，approved-closure；超预算显式失败，分块通道经 FT6.3 裁定暂不扩展）| plan 2598 Phase 4 | — |
| FT6.2 | 跨仓协议符合性独立成测：上游 flux `protocol-conformance.test.ts` 语料 ↔ 下游 Java `ProtocolSchemaValidator` 双向对账（同一 fixtures.json 两端跑） | done（plan 2607；runner ALL-AGREE）| — | — |
| FT6.3 | 协议 v1.1 评估：`record.event`（录制事件实时推送）与 `intercept.auditQuery` 过滤参数——先回上游 schema 再两端实现 | done（plan 2607；评估入档裁定暂不扩展；record.resume 已随 FT4.4 走全链扩展）| — | FT6.2 |

## 里程碑

| 里程碑 | 内容 | 达成判据 |
|--------|------|----------|
| MR1（后端自洽） | FT1.1 + FT2 + FT3 | **达成（2026-12-05）**：三 plan 全部 approved-closure，recorder 131 ≥120 |
| MR2（通道贯通） | FT4 | **达成（2026-12-05）**：plan 2606 approved-closure，FT4.5 全链路 E2E 绿（recorder 143 + gateway 54）|
| MR3（面板呈现） | FT1.2/FT5 | **达成（2026-12-05）**：plan 2608 approved-closure（FT5.3 裁定移出，successor 在案）|
| MR4（终态） | FT6 + B1 | **FT6 部分达成（2026-12-05）**：plan 2607 approved-closure（zip 形态 + 双向对账 + v1.1 评估）；B1 Cypress 实测对比不在本路线图范围（flux 轨道自管）|

## 依赖图

```
FT1.1 ──▶ FT1.2 ──▶ FT5.1/FT5.2
  │                    ▲
  │                    │ FT4.5 ──▶ FT5.3
FT2 ──▶ FT3.6          │
FT3（独立，可并行）      │
FT4.1 ──▶ FT4.2/4.3/4.4 ──▶ FT4.5
FT6.2 ──▶ FT6.3（FT6.1 独立）
```

## 横切关注点

- **零开销纪律**：所有新采集点保持 `activeSessionCount()==0` 短路；织入层异常隔离（录制故障绝不中断业务）——每项 Proof 必须含"模拟采集器抛异常业务仍成功"。
- **协议红线**：FT6.3 任何协议扩展先回上游 flux `methods.schema.json`，两端 cmp 逐字节同步后才能写实现（plan 2598 既定纪律）。
- **权限位**：FT4 前端接入必须走 `devtools:record` fail-closed；`devtools:record:cross-user` 仅 FT4.3 合并他人会话时校验。
- **VFS 纪律**：模型/媒体一律经 VFS 解析；写入仅落 `nop.core.resource.dir-override-vfs`。
- **测试策略**：Must automate（录制/回放/权限均为行为门禁）；每工作项先红后绿；跨模块改动（FT1.1 织入）每改一个核心模块立即跑该模块测试。

## 规则

1. 每个工作项落地时按 `ai-dev/skills/` 对应 prompt 立正式执行计划（本文件不替代）。
2. Work Item Status 唯一权威 = 本文表格；plan 文件状态随工作项同步。
3. Closure：每里程碑独立 fresh 子代理 closure audit；全部完成后整体收口审计。

## 整体收口审计（2026-12-05，approved）

- 独立子代理整体审计：六 plan checklist --strict 全绿（6/6 passed）；Work Item Status 与 live 仓库逐项一致、无虚标。
- 里程碑判据实测：MR1 recorder 143 ≥ 120；MR2 FT4.5 E2E（TestRecordingFullChainE2E:760）+ 143/54 绿；MR3 flux 归因/泳道/折叠组件在位（55/391 绿，HEAD cc2b14be9）；MR4 FT6 三项在位（zip + 对账 runner ALL-AGREE + v1.1 评估入档）。
- 跨 plan 集成抽查：Java span 产出字段与 flux GatewaySpan 组件读取字段完全对齐；协议 18 方法三端 md5 一致（runner --skip-tests 通过）。
- 横切关注点保持：零开销短路四个采集点首行在位；故障隔离（防御性 catch + flux 侧静默降级）；权限位（DEBUG / record fail-closed + cross-user）。
- 未完成面清点（均有 successor/裁定，无静默丢失）：FT5.3 → M5 replayer 定稿 + test-server 通道 WI；真实容器 http-raw Proof → 宿主集成 WI；B1 → flux 轨道自管。
- watch-only ×2：①flux `GatewaySpan.spanId` TS 必填 vs Java span map 不产出（TS 类型严于运行时载荷，无运行时影响——后续收紧 TS 类型或 Java 补 spanId）；②真实容器 Proof 挂起建议建宿主集成 WI 落正式跟踪。
