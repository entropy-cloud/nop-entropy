# 2730 — R5.3 文档、运行边界与默认配置收口（Decision）

> Plan Status: draft
> Date: 2026-12-31
> Last Reviewed: 2026-12-31（draft，待对抗审查）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R5.3（deps R3.2 ✓ R4.3 ✓ R5.2 ✓）
> Owner: lead（goal-driven）

## Goals / Non-Goals
- Goals：owner doc（docs-for-ai/03-modules/nop-devtools-recorder.md）收口——真实入口、
  当前能力、默认关闭、权限、可回放范围、不可回放副作用、存储/保留、脱敏与预算；删除
  被证据推翻的过时表述。新增运行说明（如何开录制/读 captureGaps/解释无 trace 前端错误/
  worker 数据隔离要求）。新用户仅按 doc+命令可复现一条录制与回放。
- Non-Goals：完整设计文档重写（owner doc 51 行基线，增量收口）；新功能。

## 现状盘点
- owner doc = docs-for-ai/03-modules/nop-devtools-recorder.md（51 行，含能力清单与
  单测边界声明 :35-37）。
- 运行说明落点候选：owner doc 内新增"运行说明"节（最小闭环：E2E 开录制→读
  captureGaps→无 trace 前端错误解释→worker 隔离要求）。

## 设计（收口内容清单）
1. **真实入口**：DevTools WS 网关 `/ws/devtools-gateway`（record.* RPC 面 + HTTP filter
   归属）；ERP 真实页面面板入口（R5.1）。
2. **能力现状**（R0-R5.2 实证）：graphql 协议捕获、http-raw 体捕获（64K truncated、
   off 对照）、事务边界/txnRolledBack（FT3.1 REQUIRES_NEW）、多会话隔离（8 worker）、
   DRAINING/abort/resume+宽限、溢出 truncated 自动封存、前端会话合并、导出 dir/zip、
   离线回放（H2 preserve-pk）、面板最小闭环。
3. **默认与权限**：默认关闭（nop.devtools.recorder.enabled=false）、权限
   （devtools:debug/record/record:cross-user，admin 默认放行 cross-user——R4.1 口径）、
   预算/上限配置面（memory-budget-bytes 64MB、max-entries 10000、drain-timeout-ms 5s、
   detach-grace-ms 15s、max-active-sessions 8、sealed-retention-ms 30min）。
4. **可回放范围/不可回放副作用**：离线 H2 回放（preserve-pk、seq 管理）；不可回放
   副作用（外部调用、真实邮件/支付等——按 biz 面声明）。
5. **脱敏**：前端 redactData in-page（trace.ts:88 锚点）；服务端按需。
6. **删除过时表述**：全链路 grep"已全链路/零开销/绝对"等声称并逐条对照证据修订。
7. **运行说明**（新增节）：①E2E 开录制（WS record.start + nop-record-session 头 或
   面板）；②读 captureGaps（status/export/回放结果的 gap 种类表——R4.4/R5.2 实测口径）；
   ③无 trace 前端错误解释（无录制会话时短路契约 + activeSessionCount==0）；④worker
   数据隔离要求（前缀 fixture 约定 + recorder 只管采集归属边界——R4.3 Decision）。

## Phases
### Phase 1：owner doc 收口 + 运行说明节 + 过时表述清理
Status: planned
Exit Criteria:
- [ ] owner doc 更新（上述 7 项全落）；grep 无"已全链路完成"类悬空声称。
- [ ] 新用户可复现命令（开录制→请求→stop/export→回放）直接可执行。
### Phase 2：link check + doc-gates + closure audit + roadmap 勾选 + completed
Status: planned
Exit Criteria:
- [ ] check-doc-links --strict 0 错；doc-gates 棘轮不增；closure audit PASS。

## 风险
- 文档跨域链接（01/03 区）——用 link checker 兜底；SSOT 冲突（design 区 fullstack
  recording-replay-design 为设计 owner——本 plan 只收口模块 doc 与运行说明，链接不复制）。
