# 2714 R1.4 真实 ERP「错误→trace」演练（浏览器错误记录 → getTrace → 日志三方一致）

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R1.4；P1 Exit 条件
> Related: `ai-dev/plans/2713-r12-request-error-correlation.md`（completed）、`ai-dev/plans/2712-r13-gettrace-span-tree.md`（completed）

## Purpose

完成 P1 的收口 Proof：在真实 ERP 页面触发一个业务错误，浏览器错误记录携带的 traceId 能取回完整后端 span 树（GraphQL/Biz/SQL），并与后端日志用同一 requestId/traceId 对上；同时证明 JS-only 错误不产生虚假的后端关联。

## Current Baseline

- 后端（R1.1，commit `dd8e9098a2`）：入站采纳 W3C traceparent（ERP proof 证实 server 采纳客户端 traceId）；Biz/SQL span 属性携带 requestId；`nop.jdbc.run` 等日志尾部含 traceId/spanId/requestId。
- 查询面（R1.3，Plan 2712）：`DevTrace__getTrace` 经真实 HTTP 可用（admin token），ERP 联调证据 `evidence:2026-12-29-r13-gettrace-erp-proof`。
- 浏览器层（R1.2，Plan 2713，flux commit `0569b5dfc`）：`installRequestCorrelation` 输出 api-failure 记录（HTTP≥400）携带浏览器生成 requestId/traceId；esbuild 可把 `dist/request-correlation.js` 打成 IIFE 注入任意页面。
- ERP 触发器实测（本 plan 起草时验证，ERP `_tmp/r13-erp-app` @18119）：`ErpMdPartner__save` 重复 CODE → **HTTP 500** + nop 错误 envelope（`nop.err.biz.entity-with-same-key-already-exists`），处理链含 Biz+SQL span——满足「同一请求既有 GraphQL/Biz/SQL span 又是页面可见错误」。
- flux-test-server `launcher.ts` 提供 `launchBrowser()`/`PageHandle.evaluate/navigate/screenshot`（dist 可直接 import），可驱动真实 Chrome。
- ERP 侧应用快照 `_tmp/r13-erp-app`（含 R1.3 的 CDI exporter），启动流程与 provenance 见 `evidence/2026-12-29-r13-gettrace-erp-proof` 与 `2026-12-29-r11-erp-http-proof/raw/erp-launch-provenance.md`。

## Goals

- 一条可复跑演练命令：启动 Chrome → 打开真实 ERP 页面 → 注入关联层（IIFE）→ 登录（页面内 fetch）→ 触发重复 CODE 保存（HTTP 500）→ 读浏览器错误记录（requestId/traceId）→ 用该 traceId 经页面内 `DevTrace__getTrace` 取回 span 树 → 断言树含 SERVER/graphql.operation/Biz(bizObject/bizMethod)/JDBC 且 span requestId 属性与浏览器记录一致 → 截图 + JSON 归档 → 后端日志按 requestId 摘录核对。
- JS-only 对照：页面内纯 JS 异常 → 错误记录无 requestId/traceId（无虚假后端关联）。
- 按 R0.2 合同归档；roadmap R1.4 勾选；P1 Exit 达成。

## Non-Goals

- 不做 UI 控件级点击自动化（flux-test 鼠标驱动 ERP 面板脆弱且不增加证据强度——探针经真实页面 origin 发真实 HTTP，模式同 R1.2 e2e；在 plan 中明示该口径）。
- 不把关联层接进预构建宿主 bundle（R5.1/部署面）。
- 不做 RUN/TC 回写（R3.4）。

## Scope

### In Scope

- `nop-entropy-e2e`（或 `_tmp` 外的正式位置）新增演练脚本 `verify-error-trace-drill.mjs`（node，import flux-test-server dist launcher + esbuild bundle 关联层）。
- 证据包 `2026-12-29-r14-error-trace-drill`（manifest + 截图/JSON/日志摘录/命令）。
- roadmap R1.4 勾选与 P1 Exit 记录。

### Out Of Scope

- flux 仓改动（无——关联层已交付）。
- ERP 应用改动（无——复用 R1.3 快照与 provenance 流程）。

## Execution Plan

### Phase 1 - 演练脚本与执行（Proof）

Status: completed
Targets: `nop-entropy-e2e/scripts/verify-error-trace-drill.mjs`（位置以 e2e 仓现行结构为准）

- Item Types: `Proof`

- [x] 脚本步骤（全部真实入口）：launchBrowser → navigate ERP 首页 → evaluate 注入 IIFE（esbuild bundle 自 `packages/nop-debugger/dist/request-correlation.js`，flux node_modules esbuild）+ install → 页面内 fetch 登录（真实 `/r/LoginApi__login`）→ 页面内 fetch `ErpMdPartner__save`（携带唯一 CODE：首存若命中 dup-key envelope 视为前置已满足直接进入触发步骤——重跑幂等；否则首存成功后再同 CODE 重存触发 500）→ 从 api-failure 记录取 requestId/traceId → 页面内 fetch `DevTrace__getTrace` **轮询直至 found=true（上限 15s，间隔 1s——宿主 BatchSpanProcessor 异步入缓冲，单发查询会偶发未命中）** → 断言 found=true、span 集含 `POST /r/{operationName}`/`graphql.operation`/`ErpMdPartner__save`/jdbc.*。
- [x] 三方一致性断言（执行期按 review 实测修正）：(a) **traceId 三方一致**——浏览器错误记录 traceId == getTrace 树的 traceId == 后端日志行 traceId；(b) **requestId 两方一致**——浏览器记录 requestId（即请求发出的 `nop-id`）== 后端日志行 requestId（R1.1 通路；`DevTrace.getTrace` 输出不含 requestId 属性——`SpanSummary` 摘要字段不含该键，这是 R1.3 交付的既知边界，如实核对日志面）。
- [x] JS-only 对照：页面 dispatch 纯 JS 异常（不含任何请求）→ 记录 errorType=js-exception 且无 requestId/traceId；并断言记录集中不出现任何「带请求键但无对应后端 traceId 查询命中」的 js 记录（无虚假关联）。
- [x] 产物落盘证据包 `raw/`（截图/记录 JSON/getTrace 响应/console 摘录 + 源文件 hash 的 console-source.json，范式同 r13）——一致性断言写进脚本退出码（exit 0）。
- [x] 单命令可复跑：`node nop-entropy-e2e/scripts/verify-error-trace-drill.mjs --base-url http://127.0.0.1:18119 --console <erp-console.log>`，退出码 0。

Exit Criteria:

- [x] 脚本退出码 0；三方 ID 一致（traceId=1c036fcf6bc5f8366dabe27c128f70f2：浏览器记录 == getTrace 4 span 树 == 后端日志 17 行；requestId=62d06dc4… 浏览器↔日志一致）
- [x] JS-only 记录无请求键（无虚假后端关联）
- [x] **端到端验证**：从真实浏览器页面错误到后端 span 树 + 日志的完整链路（规则 22）
- [x] 无静默跳过：断言失败即非零退出
- [x] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 证据归档与收口

Status: completed
Targets: `ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r14-error-trace-drill/`、roadmap

- Item Types: `Decision`、`Proof`

- [x] manifest 按 R0.2 合同（backend/app 两仓 provenance、命令、退出码、产物 SHA-256、knownCaptureGaps：UI 点击未自动化、宿主 bundle 未接线）。
- [x] roadmap R1.4 勾选（closure audit 通过后）并登记证据；P1 Exit 段落核销说明。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。

Exit Criteria:

- [x] manifest 校验 exit 0；roadmap 勾选含证据链接
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] Phase 1/2 Exit Criteria 全部勾选
- [x] 三方 ID 一致（浏览器错误记录 ↔ getTrace 树 ↔ 日志行）有断言与产物
- [x] JS-only 对照成立
- [x] 无 in-scope live defect 被降级
- [x] Anti-Hollow：getTrace 消费的是真实入缓冲 span（SimpleSpanProcessor 链），非旁路数据
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-fullstack-evidence.mjs <dir>` 退出码 0（manifestSha256=18895504…）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

（无。）

## Closure

Status Note: 完成。R1.4 演练 exit 0 且三方 ID 一致（traceId=1c036fcf…：浏览器记录 == getTrace 4 span 树 == 后端日志 17 行；requestId 浏览器↔日志一致）；js-only 无虚假关联；roadmap R1.4 勾选、P1 Exit 达成。auditor 独立复跑复核通过。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure auditor（fresh session，与本实现会话不同 task）
- Audit Session: agent-6（本 harness 会话内独立子 agent）
- Evidence:
  - Exit Criteria 逐条 PASS：脚本真实入口链（launchBrowser→真实页面→真实 HTTP）、断言全部走 fail() 非零退出、三方/两方 ID 一致、js-only 对照、产物落盘 raw/
  - manifest 校验 exit 0（7 artifacts）；auditor 独立复跑（fresh _tmp/r14-audit-repro，exit 0，新 traceId）证明可复跑性
  - Anti-Hollow：getTrace 消费 SimpleSpanProcessor onEnd 入缓冲数据（R1.3 链路），drill 经真实 HTTP 查询面取证
  - F1（log 条目）已补齐；F2 cosmetic 不修
  - 无 in-scope live defect 被降级；knownCaptureGaps 三条与 Non-Goals 一致
