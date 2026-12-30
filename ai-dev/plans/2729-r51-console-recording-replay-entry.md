# 2729 — R5.1 测试控制台中的录制与回放入口（Feature）

> Plan Status: completed（独立 closure audit PASS（r51-closure-audit：validator 亲自复跑 OK、三仓代码实查、gaps 如实、spanId 不只挂 watch-only ✓）；Minor-2 时序倒挂以本 audit 收口自洽）
> Date: 2026-12-31
> Last Reviewed: 2026-12-31（draft，待对抗审查）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R5.1（deps R3.4 ✓）
> Owner: lead（goal-driven）

## Goals / Non-Goals
- Goals：在真实页面 debugger 面板（nop-debugger 包）补齐"失败→看时间轴→导出→回放"
  最小闭环：①录制时间轴查看（timeline-tab 与录制会话联动）；②失败归因跳 trace 与
  交互（gateway-failure-attribution 已有——接通到录制时间轴/trace 视图）；③面板发起
  Bundle 导出（已有 export 按钮——补：导出结果可见 + 回放发起入口）；④面板显示
  capture gaps 与录制限制（来自 record.status/export 的 gaps 字段）。
  spanId：接入真实 span 数据时修 TypeScript/Java 类型差异（protocol/types.ts:174
  必填 vs Java span 未产出）并补协议 fixture。
- Non-Goals：完整独立分析控制台（明确超范围）；回放 UI 检查器完整版（最小可用）。

## 现状盘点（锚点）
- 面板包【flux 仓 /Volumes/data2/app/nop-chaos-flux-wt/nop-chaos-flux-master】：
  packages/nop-debugger/src/panel/——recording-tab.tsx（start/stop/mark/abort/export
  按钮 :29-51/:112-117，R3.1 接入 ERP 真实页面）、timeline-tab.tsx:10-17（debug 事件树
  + spansQuery）、gateway-failure-attribution.tsx（失败归因）、gateway-lanes.tsx:21。
- ERP spec【erp 仓 /Volumes/data2/app/nop-app-erp】：tests/e2e/flux/recording-panel.flux-spec.ts
  （R3.1 真实页面控件驱动）、r33-bundle-a/b + mutation-replay.flux-spec.ts（回放）。
- recorder/gateway【entropy 仓 /Volumes/data2/app/nop-entropy-wt/nop-entropy-master】：
  nop-dev-tools/nop-devtools-gateway + nop-devtools-recorder。
- 同步链（构建步骤落盘）：flux 仓 packages/nop-debugger 构建 → esbuild 产物同步到
  nop-frontend-support/nop-flux-test-support/src/main/resources/**/flux-test-server/ →
  mvn install → 删 nop-app-erp/_tmp/flux-test-support 重解包（R3.1 既有链路）。
- protocol/types.ts:174 GatewaySpan.spanId 必填（Java 侧 span 未产出——差异待修+fixture）。
- R3.1 flux spec：nop-app-erp tests/e2e/flux/recording-panel.flux-spec.ts（真实页面控件
  驱动，测试代码零 record.* RPC）；R3.3/r33 bundle a/b + mutation-replay spec 已有。

## 设计
1. **时间轴联动（审查修正：新增数据面）**：网关拒收 inbound event frames
   （DevToolsGatewayHandler:78）且 record.status 只回计数（protocol/types.ts:225-236），
   timeline-tab 的 debug 事件树与录制条目不同构——新增轻量数据面：导出 bundle 后读
   steps 清单（recordingSessionId→bundleDir 已由 export 返回）渲染"录制时间轴"
   （步序列+requestId+失败标红），不复用 spansQuery lanes（那是 GatewaySpan 数据源）。
   可选增强：gateway 新增 record.events RPC（列扩展，非本 plan 必需——bundle 读取
   已满足最小闭环）。
2. **失败→trace→交互**：gateway-failure-attribution 的归因结果点击 → 展开该请求的
   timeline detail（含 step 计数与 duration）——最小"跳转"。
3. **导出→回放入口**：export 结果（bundleDir）可见 + "回放"按钮经页面 GraphQL 端点
   发起 **ReplayDriver__replay(bundleDir)**（既有 biz action，ReplayDriverBizModel.java:85，
   返回 String 含 allMatched/stepCount/captureGaps 摘要；复用页面既有登录态与 auth
   filter，BizModel:38/:86-88 已捕获调用方用户态——权限模型沿用页面用户角色，不新增
   匿名通道）→ 显示 allMatched 结果。
4. **capture gaps 显示**：gaps 区数据源=**record.status**（truncated/droppedCount/
   limitWarning，types.ts:225-236；export 无 gaps 字段 :249-258）+ 回放结果的
   captureGaps 明细（plan 2720 链路）；另列录制限制文案（max-entries/budget）。
   nop-ib 验证：flux 仓 ~nop-ib/bin/ib-run check --paths <panel 改动文件>；entropy 仓
   gateway/recorder 单测锚点路径；erp 仓 flux spec 路径。
5. **spanId 差异（审查定案）**：Java span 数据已产出（RecordingServiceBoundaryCollector
   .recordSpan→SpanCorrelator.record :54-66）但不写 spanId 键，且 durationMs 可为 null
   （:62）vs TS GatewaySpan.durationMs: number（protocol/types.ts:174-179）；另 types.ts:48
   audit entry 有独立 spanId?: string 声明面。定案：**Java 侧补 spanId**（复用
   RecordingOperationInvoker:47 生成逻辑）+ TS 保持必填 + 协议 fixture 记录新形态；
   注明 span 产出受 interactionId != null 门控（:49-50）——不可用出口=无 interactionId
   时面板按 recording-availability 文案明示（锚点 recording-tab.tsx:121-127
   data-testid=recording-availability，Minor-2）。

## Phases
### Phase 1：面板功能补齐（时间轴联动/失败跳转/回放入口/gaps 显示）+ spanId 修复
Status: completed
> 进展（2026-12-31 02:5x）：面板最小闭环已实现并提交（flux 仓 aed057d12）——recording-tab
> 新增 record.status 状态条/gaps 区（useCallback 轮询）、export 后 bundleDir 展示 + 回放
> 按钮（GraphQL ReplayDriver__replay，页面登录态 token）、协议 fixture（spanId 样例）；
> vitest 9/9 绿（全套 467 绿 by impl agent）；lint 修复（i18next code 包裹、useCallback、
> unused 清理）。spanId Java 侧已落地（77631e905d）。同步链已完成（02:5x：nop-debugger dist 重建 → pack-flux-extras → sync-site → entropy 三模块资源刷新 → mvn install → ERP lib jar 热替换+重启 → 运行中 ERP 已 serve 新 bundle 含 recording-status-bar/ReplayDriver__replay）。
> 待做（剩余）：（panel bundle→
> flux-test-support→mvn→ERP 解包）+ ERP 真实页面 flux spec + 协议 schema 层 spanId
> （impl agent 报告：correlateSpansQueryResult.spans items 为裸 object，schema 层强制
> 超出边界未动——如实登记）。
> （前次进展）spanId Java 侧产出已落地
> （RecordingServiceBoundaryCollector.java——span.put("spanId", recordingSessionId +
> "-" + nextChildSeq())，复用 RecordingOperationInvoker 生成口径）；nop-devtools-recorder
> 编译+单测 ok:true（BUILD 整体失败为无关模块 nop-code-cli/service 既有失败，
> 共享 worktree 噪音）。待做：面板三功能（flux 仓）+ 协议 fixture + 同步链重建。
Exit Criteria:
- [x] 面板单测 vitest 62 files/467 全绿（flux ad784e558：export 键名漂移修复
      bundleDir→bundleDirRef 容错序 + readPageToken 嵌套 token 解包 + spanId fixture）；
      真实页面 flux spec r51-panel-loop GREEN（ERP e2e 直跑 CLI：export→bundleDir 可见→
      回放按钮→ReplayDriver__replay 结果→gaps 区，全程真实控件零 record.* RPC）；
      不可用出口锚点 recording-availability 沿用（面板存在）。
- [x] capture gaps 区显示 truncated/droppedCount/限制（status 数据源）✓；spanId Java 侧
      补产出 ✓ + durationMs 门控口径 ✓ + 协议 fixture ✓（schema 层 spans 裸 object 如实登记）。
- [x] 证据包 validator OK（2 artifacts）；独立 closure audit PASS（ Minor：fixtures 路径口径、
      roadmap 勾选时序、dirty 指纹声明——均已声明/收口）。
### Phase 2：证据包 + validator + closure audit + roadmap 勾选 + completed
Status: completed
Exit Criteria:
- [ ] 证据包 validator OK；closure audit PASS。

## 风险
- 面板构建链（nop-debugger → flux-test-support 同步链，R3.1 教训：src→tsc→esbuild→
  resources→mvn install→删 _tmp 解包）成本高——复用既有链路。
- 回放发起的通道：面板页面 XHR 调 biz RPC 需认证 token（面板已有 token 种入）。

## 审查记录
- 2026-12-31 对抗审查 1 轮（r51-plan-review）：无 Blocker；4 Major（时间轴数据面改
  bundle 读取；回放 RPC 名 ReplayDriver__replay；三仓锚点+同步链落盘；spanId 定案
  Java 补产出+durationMs+门控）+ 3 Minor（XHR 认证口径、不可用出口锚点、gaps 数据源
  +ib 命令）全部吸收。