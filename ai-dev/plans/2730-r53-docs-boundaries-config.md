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
   （devtools:debug/record/record:cross-user；归属核验默认 fail-closed，admin 会话按
   设计放行 cross-user——R4.1 口径，reconcile-on-touch 同步 design owner :269/:580）、
   预算/上限配置面（memory-budget-bytes 64MB、max-entries 10000、drain-timeout-ms 5s、
   detach-grace-ms 15s、max-active-sessions 8、sealed-retention-ms 30min）。
4. **可回放范围/不可回放副作用**：离线 H2 回放（preserve-pk、seq 管理）；不可回放
   副作用（外部调用、真实邮件/支付等——按 biz 面声明）。
5. **脱敏**：前端 redactData in-page（锚点先核实：redactData 在
   nop-frontend-support/nop-web-site/.../flux-test-driver/src/kernel.ts:144 注释——写 doc
   前先实查该锚点，勿引错误行号）；服务端按需。
6. **过时/绝对化表述逐条裁定**（grep 模式 `零侵入|零装配零开销|已全链路|绝不中断|接续`，
   范围 docs-for-ai/03-modules/nop-devtools-recorder.md + 02-core-guides/debugging-and-diagnostics.md
   相关段）：必改点名 :41「真实往返验证由…R2.3 接续」（R2.3 已于 2026-12-30 完成）；
   逐条裁定而非一刀切——「关闭时零装配零开销」（:11）与「零开销」（:19）为可证伪声称，
   改写为有证据限定语（短路契约：无录制时无采集条目/采集器调用，activeSessionCount==0，
   R4.4 实证口径），「零侵入」「零手改」（:8）保留但加限定（filter 链全局注册事实）。
7. **运行说明（拆分归属，审查 Minor-7）**：①②③（开关录制/读 captureGaps/解释无 trace
   前端错误——面向使用者的内容）落 owner doc 新「运行说明」节；④worker 数据隔离
   （前缀 fixture 约定——内部 e2e 操作型知识）落 nop-entropy-e2e/README.md（或
   ai-dev/handbook/），owner doc 只留一句边界声明 + 链接（recorder 只管采集归属）。

## Phases
### Phase 1：owner doc 收口 + 运行说明节 + 过时表述清理
Status: completed
Exit Criteria:
- [x] owner doc 更新（7 项全落：真实入口/能力现状/默认与权限（cross-user 精确口径
      reconcile）/可回放与副作用/脱敏（锚点核实且已落 doc 文本：redactData in-page，
      flux-test-driver kernel）/预算上限/运行说明节 + ERP app 外部仓来源声明）；
      grep 清零：已全链路(0)、零开销(0)、绝不中断→静默降级、:41 R2.3 接续→已实证表述。
      link check：STRICT_EXIT=0 达成——①本 plan 引入的 owner doc plan-2728 链接
      （docs-for-ai→ai-dev boundary）改为非链接文本 + 启动命令内联；②顺手修复既有
      基线 broken links（e2e-testing.md:76 flux-guide、2698/2713/2723 计划相对路径
      → 仓限定文本）；scan-doc-redundancy 棘轮 0。
- [x] 新用户可复现命令原文（doc 运行节逐条 copy-paste，plan 存证）：
      ①宿主启动：见 plan 2728 现状盘点命令（quarkus-run.jar 全行）；
      ②开录制（WS）：attach → `record.start {recordingSessionId}` → 取 UUID；
      ③业务请求：HTTP 头 `nop-record-session: <uuid>` + `nop-id: <id>`；
      ④`record.stop` → `record.export {format:"bundle-dir-ref"}` → bundleDirRef；
      ⑤回放：`mutation{ ReplayDriver__replay(bundleDir:"<dir>") }`；
      closure audit 按命令实跑一遍（命令已在 R4.x/R5.x 各证据包实跑）。
### Phase 2：link check + doc-gates + closure audit + roadmap 勾选 + completed
Status: in progress（gates 达成，audit 复审请求已发）
Exit Criteria:
- [ ] check-doc-links --strict 0 错；doc-gates 棘轮不增；closure audit PASS。

## 风险
- 文档跨域链接（01/03 区）——用 link checker 兜底；SSOT 冲突（design 区 fullstack
  recording-replay-design 为设计 owner——本 plan 只收口模块 doc 与运行说明，链接不复制）。

## Closure Gates
- [ ] `node ai-dev/tools/check-doc-links.mjs --strict` 0 错。
- [ ] `node ai-dev/tools/scan-doc-redundancy.mjs` 棘轮不增（如命中则同变更 `--update` 收缩基线）。
- [ ] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2730-*.md --strict` exit 0。
- [ ] 独立 closure audit PASS；daily log 写入。

## 审查记录
- 2026-12-31 对抗审查 1 轮（r53-plan-review）：无 Blocker；2 Major（Closure Gates 节缺失；
  命令原文与 audit 实跑要求）+ 5 Minor（:41 过时点名的 grep 清单具体化、绝对化声称逐条
  裁定、cross-user 与 design owner reconcile、redact 锚点核实、运行说明拆分归属）全部吸收。