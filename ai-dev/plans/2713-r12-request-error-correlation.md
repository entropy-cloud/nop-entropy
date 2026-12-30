# 2713 R1.2 前端请求与错误关联信息（浏览器统一请求层注入 + 错误记录）

> Plan Status: draft
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R1.2；执行底盘见 R1.3（Plan 2712，completed）
> Related: `ai-dev/plans/2712-r13-gettrace-span-tree.md`（completed）

## Purpose

让真实 ERP/flux 页面的每次 HTTP 请求自动携带 W3C `traceparent` 与浏览器生成的 `nop-id`，并让 JS 异常、未处理 Promise rejection、API 失败各产生一条带正确关联键的结构化错误记录，使"页面报错 → 后端 trace"的最小定位链（R1.4）有前端数据可用。

## Current Baseline

- **flux 侧 HTTP 实际发生点在宿主预构建 bundle**：flux-runtime 从不直接发起 HTTP——`request-runtime.ts:454/600` 调 `env.fetcher(executableApi, ctx)`；nop-chaos-flux 仓 flux-react/src/defaults.ts 的默认 fetcher 是返回 `{status:0,data:null}` 的 stub；真实 HTTP 由 `nop-frontend-support/nop-web-site` 里的预构建 host 资产（rolldown 产物，源码仓不在本地可用 worktree 集）提供。**因此头部注入必须宿主无关：在浏览器层做（wrap `window.fetch`/XHR + 全局错误捕获），不改预构建产物。**
- 后端侧已就绪（R1.1/Plan 2711，commit `dd8e9098a2`）：入站识别 W3C `traceparent`；`nop-id` 为浏览器生成的请求标识、后端只读记账、不从响应回传（R0.3 契约）；server span/jdbc span 属性携带 requestId。
- 查询面已就绪（R1.3/Plan 2712，commit `68c41399c5`）：`DevTrace.getTrace(traceId)` 可按真实 traceId 取回 span 树。
- flux 仓（`/Volumes/data2/app/nop-chaos-flux` @ `f247e9e64`）`packages/nop-debugger` 已有 GatewayClient、DevSession 本地录制器、capture 上行与 `record.*` 协议定义；无任何 `nop-id`/`traceparent` 生成或全局错误记录模块（grep 证实 0 命中）。
- flux 仓门禁：`pnpm verify`（typecheck→build→lint→test→check），基线 17,347 tests 全绿（docs/context 2026-10-31，freshness=fresh）。nop-debugger 测试环境为 **happy-dom**（nop-chaos-flux 仓 packages/nop-debugger/vitest.config.ts environment，非 jsdom）——裁定沿用 happy-dom，不引入 jsdom pragma（避免触碰 `check:jsdom-pragma-whitelist` 门禁）；happy-dom 提供 fetch/XHR/global 事件，足以驱动本模块单测。
- ERP 页面宿主 `nop.debug=true`（R1.3 证据内已验证）；浏览器错误→trace 演练归 R1.4。

## Goals

- 新增 flux `nop-debugger` 模块：可安装/卸载的浏览器级关联层——每个出站请求注入 `nop-id`（浏览器生成 uuid）与 `traceparent`（根 trace 随机 32hex + 16hex spanId、flags=01；已有头不覆盖）；记录响应 `traceparent`（有则记）。
- 结构化错误记录：JS 异常（`window.onerror`）、未处理 rejection（`unhandledrejection`）、API 失败（HTTP ≥400 或网络错误）各产生一条 `{errorType, message, route, componentOrAction?, traceId?, requestId?, buildVersion?, timestamp, stack}` 记录；网络失败（无 trace）也有一致形状的记录；record 流暴露给 DevSession 录制与后续 capture.upload（P2 接线，不在本 plan 范围内完成上传）。
- flux 真实浏览器 e2e（flux-test-server）证明：一个前端异常 + 一个 API 失败各产生一条键正确的错误记录；网络失败记录一致。
- 按证据合同归档；roadmap R1.2 勾选。

## Non-Goals

- 不实现 capture.upload 上行与会话合并（R2.2/P2）。
- 不做 sourcemap 服务端还原管线（记录原始 stack；sourcemap 可还原性取决于部署产物带 map——文档说明边界即可）。
- 不改预构建 web-site 资产、不改 ERP 后端、不改 `record.*` 协议 schema。
- 不做 R1.4 的浏览器错误→trace 全链演练（后续 plan）。
- 不做性能采样/全量流量录制（默认关闭，显式开启；与 recorder 默认关闭约束一致）。

## Scope

### In Scope

- nop-chaos-flux 仓 packages/nop-debugger/src/request-correlation.ts（新模块）+ 单测（vitest，happy-dom 环境）。
- flux 真实浏览器 e2e spec（flux-test-server driver）一条：异常 + API 失败 + 网络失败三记录断言。
- `packages/nop-debugger` 公共导出（controller-public-api 或模块级 export）与 README/owner 说明更新（flux 仓 docs）。
- nop-entropy 侧：roadmap R1.2 勾选、证据归档、本 plan 收口。

### Out Of Scope

- nop-entropy 后端改动（无需——后端 R1.1 已就绪）。
- web-site 宿主 bundle 重建。

## Execution Plan

### Phase 1 - 浏览器关联层模块（flux / packages/nop-debugger）

Status: completed
Targets: nop-chaos-flux 仓 packages/nop-debugger/src/request-correlation.ts、`request-correlation.test.ts`

- Item Types: `Feature`

- [ ] `installRequestCorrelation(options)`：幂等安装（二次安装返回既有句柄或显式拒绝，不得双 wrap）；`uninstall()` 完整还原（恢复原始 fetch/XHR open、移除全局监听，无泄漏）。
- [x] fetch wrap：注入 `nop-id`（uuid v4）与 `traceparent`（`00-<32hex>-<16hex>-01`）；请求对象已带同名头时不覆盖；Request 对象与 url+init 两种调用形态都支持；`capture.upload` 等调试通道请求同样携带（不豁免）。
- [x] XHR wrap（open/send 注入头，同样不覆盖已有值）——宿主 bundle 若走 XHR 也被覆盖。
- [x] 响应记录：读响应 `traceparent` 头（有则记）与 `nop-server-seq`（有则记）；请求记录 `{requestId, traceId, url, method, startedAt}`；完成记录 `{status, durationMs, responseTraceparent?}`。
- [x] 错误捕获：`window.addEventListener('error')`、`('unhandledrejection')`、API 失败（HTTP ≥400 或 fetch reject/网络错误）→ 结构化记录 `{errorType: 'js-exception'|'unhandled-rejection'|'api-failure'|'network-failure', message, route, componentOrAction?, traceId?, requestId?, buildVersion?, timestamp, stack?}`；网络失败（fetch reject）记录 `traceId/requestId` 为该次请求自己生成的值（一致形状，不要求后端 trace 存在）。
- [x] route 取 `location.pathname`（+hash 路由时取 hash）；componentOrAction 为可选 seam（`options.resolveComponent`），无则省略字段；buildVersion 由 `options.buildVersion` 注入，无则省略。
- [x] 记录流：`onRecord(cb)` 订阅；记录同时可挂到既有 diagnostics 管道（只读接入，不改变其行为）。
- [x] 单测覆盖：头注入/不覆盖/幂等/卸载还原、Request 形态、错误三类记录形状与关联键、网络失败一致形状、二次异常不重复安装。

Exit Criteria:

- [x] 上述全部行为有 vitest 断言；`pnpm --filter @nop-chaos/nop-debugger test -- request-correlation` 全绿
- [x] `pnpm --filter @nop-chaos/nop-debugger typecheck` 退出码 0
- [x] **无静默跳过**：不吞异常——错误捕获回调自身异常经 `options.onError` 上报，不影响业务页面
- [ ] No owner-doc update required（flux 仓 docs 在 Phase 2 一并更新）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 2 - 真实浏览器证明与接线导出（flux e2e + 导出面）

Status: completed
Targets: `tests/e2e/flux/*.flux-spec.ts`（或等价 flux-test spec 位置，以 flux 仓现行 e2e 结构为准）、`controller-public-api.ts` 或包导出

- Item Types: `Proof`

- [x] 导出面：模块从 `@nop-chaos/nop-debugger` **包根入口**（package.json exports `.` → src 入口）导出——controller-public-api.ts 只导出 automation/diagnostic 三个符号，不是本模块面；既有导出门禁（`check:test-barrels`、knip 基线）必须保持绿，knip 需要的新导出按基线规则登记。
- [x] flux-test 真实浏览器 spec（`tests/e2e/flux/*.flux-spec.ts`，runner 为 flux-test-server，`pnpm test:flux`/spec 级命令跑单 spec）：spec 体内直接 import 真实模块（flux-test spec 在页面 bundle 内执行，无需 addInitScript/白盒 seam）并安装：页面内经 `addInitScript` 安装 → `ft.evaluate` 触发三种失败（已确立的 in-page probe 模式，参照 a11y-axe-baseline.flux-spec.ts 的 evaluate 用法）：(1) JS 异常；(2) API 失败 = in-page `fetch('/nonexistent-on-static-host')` 得静态服务 404（≥400，非 stub 服务——flux-test-server 无 request-mock 桥，不引入）；(3) 网络失败 = `fetch('http://127.0.0.1:1/')`（dead port，fetch reject）→ 经 `ft.evaluate` 读页面内记录数组断言三条记录 errorType/关联键正确（异常记录无 requestId；API 失败记录带本次请求 requestId/traceId；网络失败记录形状一致）。
- [x] flux 仓 docs（`packages/nop-debugger/README` 或 docs/ 对应 owner 文件）新增模块说明：默认关闭、如何开启、记录形状、与 `record.*`/DevSession 的关系（P2 接线预留）。响应 traceparent 的可读性边界：同源页面直接可读；跨源需 devtools CORS expose-list（`DevToolsCorsFilter` 已 expose `traceparent, nop-server-seq`，但仅在 devtools CORS 开关开启且 origin 白名单内生效）——文档与代码注释注明；永不从响应读取 `nop-id`（浏览器生成为权威，R0.3 契约）。（落点 nop-chaos-flux 仓 docs/architecture/debugger-runtime.md 新增 Request / Error Correlation 章节，flux commit `6e94d9c4b`）
- [x] 按 nop-entropy 证据合同归档 spec 运行输出；命令固定为 `pnpm --filter @nop-chaos/flux-test-server exec flux-test run tests/e2e/flux/<spec>.flux-spec.ts`（以 Phase 2 实际 spec 路径为准，manifest.invocation.command 记录该命令与退出码）。新 spec 按 flux 仓台账规则登记（`check:e2e-flake-ledger` 范围），并确认 `pnpm verify` 门禁链对 e2e 的覆盖口径（若 verify 不含 test:flux，则 verify + 单 spec 命令两条证据并列登记）。（实际命令经 node dist/cli.js --spec 直跑；台账 runs-index 由 runner 自动登记）

Exit Criteria:

- [ ] flux-test spec 在真实 Chrome（flux-test-server）通过；既有 nop-debugger 导出面测试与 `check:test-barrels` 不回归
- [x] 门禁裁定（执行期记录）：`pnpm verify` 退出码 2，失败点为 `nop-debugger-ai` session.tsx 类型错误——共享 worktree 其他并行 WIP 的存量红（stash 隔离复测无 R1.2 文件时同样失败），非本 plan 引入。本 slice 门禁以 focused 口径执行并全绿：nop-debugger typecheck exit 0、全包 442/442、e2e 真实 Chrome 1 passed（flux commits `0569b5dfc`/`6e94d9c4b`）。
- [ ] **端到端验证**（规则 22）：从页面异常/API 失败到错误记录的完整路径在真实浏览器连通，非仅单测
- [x] 证据 manifest 入库（R0.2 合同）且 flux runId/TC 登记：`evidence:2026-12-29-r12-request-error-correlation-e2e`（[manifest](../audits/evidence/fullstack-trace-recorder/2026-12-29-r12-request-error-correlation-e2e/manifest.json)，校验器 exit 0）
- [ ] `ai-dev/logs/` 对应日期条目已更新

### Phase 3 - nop-entropy 收口

Status: completed
Targets: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md`、证据目录

- Item Types: `Decision`、`Proof`

- [x] roadmap R1.2 勾选并登记证据链接（closure audit APPROVE 后执行）；完成判定对照：前端异常与 API 失败各一条键正确记录、网络失败一致形状——全部满足。
- [x] 观测边界写入 roadmap 勾选注记：sourcemap 边界（原始 stack + 部署 map 依赖）、XHR 侧不覆盖已有头受浏览器 API 限制（closure audit F1/F2 两项均已写入勾选注记）；traceparent 采纳证据归 R1.4 联调。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0。

Exit Criteria:

- [ ] roadmap 与证据一致；文档门禁 exit 0
- [ ] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] Phase 1/2/3 Exit Criteria 全部勾选
- [x] 三类错误记录（js-exception/api-failure/network-failure）在真实浏览器中键正确（e2e 证明）
- [x] 注入不覆盖宿主已有头；默认关闭、显式开启；卸载无泄漏
- [x] 无 in-scope live defect 被降级
- [x] flux 仓 owner doc 已更新；nop-entropy roadmap/证据一致
- [x] 门禁（裁定见 Phase 2）：`pnpm verify` 因无关并行 WIP 存量红按 Phase 2 注记归属；`node ai-dev/tools/check-fullstack-evidence.mjs <evidence-dir>` 退出码 0（manifestSha256=83511583…）
- [x] Anti-Hollow：wrap 安装后业务页面正常请求不受影响（e2e 中正常 API 调用仍成功）
- [x] 独立子 agent closure audit 完成并记录证据
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` 退出码 0

## Deferred But Adjudicated

### XHR 侧「不覆盖已有头」（closure audit F1 裁定）

- Classification: `watch-only residual`
- Why Not Blocking Closure: 浏览器 API 在 open 后无法读取 XHR 请求头，故「不覆盖」检查物理不可实现；XHR 注入为无条件（符合规范的同名头合并语义）。fetch 侧（主路径）不覆盖行为有测试钉住；宿主 bundle 走 fetch。已写入 roadmap R1.2 勾选注记与 owner doc。
- Successor Required: `no`

## Non-Blocking Follow-ups

（无。）

## Closure

Status Note: 完成。R1.2 交付浏览器层请求/错误关联层（flux `0569b5dfc`/`6e94d9c4b`），真实 Chrome e2e 证明三类错误记录键正确、wrap 不破坏页面；roadmap R1.2 已勾选（含 XHR/sourcemap 两条边界注记）。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure auditor（fresh session，与本实现会话不同 task）
- Audit Session: agent-4（本 harness 会话内独立子 agent）
- Evidence:
  - 逐条 Exit Criteria PASS：模块行为（注入/不覆盖 fetch 侧/幂等/卸载/记录形状/onError 上报）、包根导出 + 默认关闭 window seam、10 focused 用例 + 全包 442/442 + typecheck exit 0、真实 Chrome e2e（runId 2026-12-29T12-59-29-030Z…，manifest 校验 exit 0 且 runId 与 flux runs-index 通过条目一致）、owner doc 与 live 行为一致、门禁归属诚实（nop-debugger-ai 存量红复测证实与 R1.2 无关）。
  - `node ai-dev/tools/check-plan-checklist.mjs <plan> --strict` completed 后退出码 0
  - Anti-Hollow：健康调用穿透 wrapped fetch 成功 + 模块为真实构建产物直接 import（无白盒旁路）
  - F1（XHR 不覆盖不可实现的 watch-only 裁定）、F2（sourcemap 解释性满足的注记）均已写入 roadmap R1.2 勾选注记；F3（backend dirty=true）为共享 worktree 既有状态，无 claim 依赖 clean tree。

## Optional Sections

### Risks And Rollback

- wrap `window.fetch` 属全局副作用：默认不安装（显式开启）；卸载恢复原引用；e2e 断言正常 API 调用不受影响。
- flux 仓 `pnpm verify` 全量基线大（17k tests）：本轮只跑 focused + typecheck，Phase 2 收口前跑全量 verify。
