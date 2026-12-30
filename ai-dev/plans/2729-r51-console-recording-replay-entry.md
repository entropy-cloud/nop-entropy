# 2729 — R5.1 测试控制台中的录制与回放入口（Feature）

> Plan Status: draft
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
- 面板包：packages/nop-debugger/src/panel/——recording-tab.tsx（start/stop/mark/abort/
  export 按钮，R3.1 接入 ERP 真实页面）、timeline-tab.tsx（时间轴）、
  gateway-failure-attribution.tsx（失败归因）、gateway-lanes.tsx。
- protocol/types.ts:174 GatewaySpan.spanId 必填（Java 侧 span 未产出——差异待修+fixture）。
- R3.1 flux spec：nop-app-erp tests/e2e/flux/recording-panel.flux-spec.ts（真实页面控件
  驱动，测试代码零 record.* RPC）；R3.3/r33 bundle a/b + mutation-replay spec 已有。

## 设计
1. **时间轴联动**：recording-tab 展示当前会话 timeline 事件（WS 推送或 status 轮询→
   复用 timeline-tab 渲染）——失败请求在时间轴上标红并可点开 detail。
2. **失败→trace→交互**：gateway-failure-attribution 的归因结果点击 → 展开该请求的
   timeline detail（含 step 计数与 duration）——最小"跳转"。
3. **导出→回放入口**：export 按钮结果（bundleDir/bundleId）可见 + "回放"按钮发起
   ReplayDriver__replayBundle（biz RPC，经页面 XHR 或既有 devtools 通道）→ 显示
   allMatched 结果。
4. **capture gaps 显示**：面板新增 gaps 区（数据源=record.status/export 响应字段），
   列出 truncated/droppedCount/gap 种类与录制限制（max-entries/budget 文案）。
5. **spanId 差异**：Java GatewaySpan span 产出侧暂无数据——TS 侧将 spanId 改可选？
   或 Java 侧补产出？以审查定案（倾向 TS 可选 + 协议 fixture 记录现状）。

## Phases
### Phase 1：面板功能补齐（时间轴联动/失败跳转/回放入口/gaps 显示）+ spanId 修复
Status: planned
Exit Criteria:
- [ ] 面板单测（vitest）+ 真实页面 flux spec：失败→时间轴→导出→回放闭环可见。
- [ ] capture gaps 区显示 truncated/droppedCount/限制；spanId 差异修复 + fixture。
### Phase 2：证据包 + validator + closure audit + roadmap 勾选 + completed
Status: planned
Exit Criteria:
- [ ] 证据包 validator OK；closure audit PASS。

## 风险
- 面板构建链（nop-debugger → flux-test-support 同步链，R3.1 教训：src→tsc→esbuild→
  resources→mvn install→删 _tmp 解包）成本高——复用既有链路。
- 回放发起的通道：面板页面 XHR 调 biz RPC 需认证 token（面板已有 token 种入）。
