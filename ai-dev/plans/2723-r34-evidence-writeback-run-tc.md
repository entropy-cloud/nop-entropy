# 2723 — R3.4 证据回写 RUN/TC 与失败看板（trace/bundle 关联条目）

> Plan Status: in-review（独立 closure audit 待启动）
> Date: 2026-12-31
> Roadmap: fullstack-trace-recorder-completion-roadmap.md R3.4（deps: R1.3 ✓, R3.1 ✓）
> Owner: lead（goal-driven）
> Last Reviewed: 2026-12-31（对抗审查 1 轮：2 Major + 3 Minor 已吸收，见 §6）
> Source: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R3.4；现状盘点证据 nop-app-erp/_tmp/flux-runs/*/results.json、nop-frontend-support/nop-flux-test-support/.../flux-test-server/dist/

## Goals / Non-Goals
- Goals：runner 写回 per-request traceEvidence 条目；失败请求定位口径可判；failure-board 直达命令。
- Non-Goals：不做测试控制台 UI（归 R5.1）；不改 trace 采集本体（R1.x 已交付）；不做 report-only 回放模式。

## 1. 目标（roadmap 原文口径）

RUN/TC 测试记录不只存顶层 traceId：每个测试记录携带按请求/步骤的关联条目
`[{requestId, traceId, interactionId, recordingSessionId, bundleRef}]`；失败 run 必带失败
请求那一条，并能从测试记录直达该条 trace（DevTrace__getTrace，R1.3 契约）与录制时间轴
（recording session → bundle）。无 trace/录制时明确显示"不可用"而非空引用。

完成判定：至少一个真实失败 run 的失败请求具备可点击（可命令直达）的 trace/录制证据；
多请求 run 能定位到具体失败请求而不是第一个 trace。

## 2. 现状盘点（已完成）

- flux runner run 记录：`_tmp/flux-runs/<runId>/results.json`——已有 runId/startedAt/
  durationMs/results[].diagnostics.sessionId（recording session id！）/tests[]/assertions。
- 请求侧 traceId：R1.3 已交付响应 `traceparent` 回传真实 traceId（页内 XHR 需读取响应头）。
- DevTrace__getTrace(traceId)：R1.3 契约（found/unavailable 原因），10 span 还原已实证。
- recorder：recording session（sessionId）→ bundle 导出目录（ReplayDriver/recorder 状态）。

## 3. 设计

### 3.1 关联条目采集（审查定案：spec 侧统一封装 + runner 汇聚）

- **定案**：spec 侧统一封装（r33 spec 已有 runGql 形态——扩展公共 helper：每次业务
  XHR 读取响应头 `traceparent` 与本地 interactionId 序号，登记到
  `window.__fluxTraceEvidence` 数组；spec 内全部业务请求必须经封装，db-reset/login 等
  基础请求可标 `interactionKind: infra`）。runner 侧从页面汇聚该数组写入 results.json。
- traceparent 服务端回传已实证存在：`ContextHttpServerFilter.java:57-59`（响应头）+
  `DevToolsCorsFilter.java:70`（CORS 暴露）；ERP flux 页与后端同源，不受 exposeHeaders
  限制（审查确认）。
- requestId 口径：页内裸 XHR 不带 `nop-id` → requestId 多为 null（trace-observability-design
  规定 requestId 仅来自入站 nop-id）——条目 requestId 显式 null 不可伪造，定位以
  traceId/interactionId 为准。
- `recordingSessionId`：取 diagnostics.sessionId；`bundleRef`：录制窗口内导出的 bundle
  目录相对引用（有录制时）。
- 写入 `results.json` 的 tests[] 顶层字段 `traceEvidence: [...]`（无 trace/录制的请求
  记 `{traceId: null, unavailableReason}`——显式"不可用"，非空引用）。

### 3.2 失败请求定位

- 失败 test：`failureRequest` 判定口径（可判）：断言失败时取**失败前最后一个业务 XHR**
  （interactionKind 非 infra 的最大 interactionId）条目；若失败与任何请求无关（如 setup
  断言），failureRequest=null 且写 unavailableReason=no-request-correlation。验收时多请求
  spec 需能定位到指定失败请求（Phase 2 演证）。
- 直达命令（测试记录 → 证据）：
  - trace：`DevTrace__getTrace(traceId)`（HTTP 调用示例写入 run 记录 evidenceHints）。
  - 录制时间轴：bundle 路径 + `backend/steps/` 步骤列表（已有）。

### 2.1 runner 源码定位（审查补充）

- **源码事实源（执行期修正，2026-12-31 实证）**：`/Volumes/data2/app/nop-chaos-flux-wt/
  nop-chaos-flux-master/packages/flux-test-server/`（TS 源 + tsc dist + esbuild 打包出
  cli.js bundle）。`nop-flux-test-support` JAR 里的 flux-test-server/dist 与 cli.js 是
  **打包副本**：cli.js 内嵌 runner-spec/spec-diagnostics（bundle 注释指向
  nop-chaos-flux-wt），直接改 JAR 副本不生效（已实证 3 轮）。
- 改动链（正解）：改 nop-chaos-flux-wt `packages/flux-test-server/src`（或 dist）→
  pnpm build（tsc+esbuild 出新 cli.js）→ 同步 cli.js/dist 到 nop-frontend-support
  resources → 重建 nop-flux-test-support JAR → run-flux-test.sh 重解包生效。
- 已做的 JAR 副本补丁（spec-diagnostics/runner-spec 的 traceEvidence 采集）保留为参考
  实现，正式落地迁到 chaos 源后以源为准。
- [x] **Phase 1 全路径打通（2026-12-31 02:2x）**：真因 = finalize 的整对象赋值
      （diagnosticsRef.current = diagnostics）覆盖了 runner-spec 的 merge——且 chaos 源
      spec-diagnostics.ts 从未带补丁（早前直接改的是 nop-entropy resources 副本，被
      同步覆盖）。修复：traceEvidence 采集正式落入 chaos src/spec-diagnostics.ts
      （sessionStorage 持久化 + failureRequest/unavailable 口径）。端到端实证：
      r33-bundle-b 真实录制 run 的 results.json 含 **12 条 traceEvidence**（每请求独立
      真实 traceId：seed a32143c8/a2fcfd0a/d645b51f...，requestId=null 如实）。
      commits：chaos spec-diagnostics/runner-spec/spec-loader + vendored resync。
      Phase 1 Exit Criteria 剩：无 trace 场景 unavailableReason 显式化（已实现，
      待断言验证）+ sessionId 与录制 bundle 目录一致性抽查。
- **Phase 1 关键分流发现（2026-12-31 02:1x）**- **Phase 1 关键分流发现（2026-12-31 02:1x）**：probe（kernelAttach=false）走新代码
  ✓；r33-b（kernelAttach.attached=true，kernel 录制会话）**不走 runner-spec/spec-diagnostics
  新代码**（R34GUARD/R34DBG 均未出现，diagnostics 仅 {sessionId}，该 sessionId 字符串
  来自页面侧 __NOP_DEBUGGER_API__——ERP FluxDebuggerPanelMount）→ kernel 附加的 spec
  存在**另一条执行路径/另一份 runner 副本**（疑似 kernel 模式下的 child runner 或
  page 侧 runner 注入）。下轮：定位 kernel 附加路径的 runner 模块（grep 'erp-main-recording'
  在 chaos/erp 页面源；或 runner.ts 按 kernelAttach 分流的代码），在该路径同样接入
  traceEvidence merge。
- **Phase 1 残留精确定位（2026-12-31 02:0x）**- **Phase 1 残留精确定位（2026-12-31 02:0x）**：merge 块已移到 finalize 之后、且
  console.error 打点（stderr 可达性已由 CLIMARK 验证）——r33-b（armed 录制）仍无 R34DBG
  输出 → **守卫 `!abortedByCrash && !slot.crashed` 对带录制 spec 为 false**（finalize
  也被跳过，sessionId 来自别处的增量写）。下轮：在 finally 内守卫前打点
  abortedByCrash/slot.crashed 值，找 crashed=true 的来源（录制 export 的页面关闭/
  reload 被记为 crash），修复 flag 或把 merge 移到 crash 判定之前的公共出口。
- **Phase 1 残留（2026-12-31 01:5x）**：probe（无录制）路径 traceEvidence 回写 ✓；
  **带录制的 spec（r33-bundle-b）回写未触发**（R34DBG 打点未执行——带录制流程走了
  另一条 runner 分支或提前退出 merge 块，diagnostics 仅 sessionId）。下轮：在
  runner-spec 的录制分支（armed/stop 路径）同样接入 merge；或把 merge 提前到
  finalize 之前的公共出口。
- [x] **Phase 1 核心打通（2026-12-31 01:4x）**：根因闭环——cli.js 内嵌的 esbuild 经
      import() 以 ESM 评估（esbuildCommandAndArgs 的 install-check 引用 __filename →
      ReferenceError）。修复：loadEsbuild 首选 createRequire(...).require('esbuild')
      （CJS 载入带 __filename；chaos commit 77408332f + vendored 同步 67d711e168 +
      nop-app-erp helper/spec commit）。probe 端到端验证：traceEvidence 条目含真实
      traceId（traceparent 解析 659f0ea8...）、requestId=null（无 nop-id，如实）、
      无录制时 recordingSessionId/bundleRef=null ✓。runner 故障（__filename）解除。
      待办：录制窗口内 sessionId/bundleRef 实证 + 失败路径 failureRequest 演证（Phase 2）。
- **决定性证据（2026-12-31 01:3x）**：JAR 内 cli.js（5,509,132B）经 grep 实证**不含**
  esbuildCommandAndArgs；最新 run（16:33:08Z，marker 验证父进程加载的就是解包文件）的
  stack 仍引用 cli.js:9245 esbuildCommandAndArgs——**运行时加载的内容与 JAR/磁盘内容
  不一致**。强怀疑：共享 worktree 上其他 agent 并行改写/重建 nop-flux-test-support
  （git status 显示同资源树 driver.mjs/runner-spec.js/spec-diagnostics.js 有未提交改动，
  cli.js 被多方轮换——见 git log）。下轮：git log 全量核对 cli.js 的最近提交者/时间，
  与并行 agent 协调；或以 FLUX_TEST_SUPPORT_DIR 指向**本 plan 专属解包目录**（隔离
  并行干扰）+ 确认 runner 正常后再落地 traceEvidence。
- **阻塞排障进展（2026-12-31 01:2x）**：拿到的 stack（cli.js:9245 esbuildCommandAndArgs
  引用 __filename）与**当前解包的 cli.js 不符**——HEAD 版 cli.js 无内联 esbuild API、无该
  函数（grep 实证）；且该行当前内容是 undici 类。推论：存在**另一份 cli.js 副本在运行期
  生效**（runner 或某环节在运行中改写/换用别的解包目录——probe11 运行后文件又变了）。
  下轮：核对 run-flux-test 全链路的解包/加载顺序（是否有第二处 EXTRACT_DIR/FLUX_TEST_SUPPORT_DIR
  env、nop-entropy-e2e 侧 runner 包装），锁定真正执行的 cli.js 路径（lsof/ps 或 cli.js
  首行打点 log）。
- **Phase 1 阻塞更新（2026-12-31 01:0x）**：cli.js 恢复 HEAD 版 + 强制重解包后 probe 仍
  `__filename is not defined`（0ms、spec bundle 编译期）。与 16:24 工作 run 的差异只剩
  spec 内容（probe vs r33-b）与 round-96 删除的 `_tmp/flux-test-cli`（含独立 node_modules，
  esbuild 可能原从该处解析）。下轮首查：(a) 观察失败点确切模块（NODE_OPTIONS=--stack-trace-limit
  / 在 buildSpecBundle 前后打日志）；(b) 恢复 flux-test-cli 的 esbuild 解析路径或在
  nop-app-erp 明确 esbuild 解析（FLUX_TEST_ESBUILD env 指向固定 esbuild 入口）。
  原 Phase 1 状态：：chaos 源 src/runner-spec.ts 已加 traceEvidence
  采集（tsc dist ✓ 含条目逻辑）；cli.js 重建链路已打通（esbuild bundle + shebang/require/
  __filename shim 三步修复）但**运行时仍报 `__filename is not defined`**（bundle 内某模块
  在 shim 作用域外引用 CJS 全局，疑似 console/report 子 bundle 或 worker 路径）——下轮：
  定位报错栈的确切模块（--enable-source-maps 或 grep __filename 在 bundle 中非 shim 的
  引用点），或改用 CJS 格式打包（--format=cjs + .cjs 后缀，规避 ESM shim 全问题）。
  spec 侧 helper（trace-evidence.ts）与 probe spec 已就绪，runner 打通后即可端到端验证。

### 3.3 失败看板（最小可验收形态）

- `nop-entropy-e2e/scripts/r34-failure-board.mjs`：读 `--runs-dir`（默认 nop-app-erp _tmp/flux-runs，参数化）下的 results.json，输出
  失败 run 列表 + 每个失败 test 的 failureRequest 条目 + trace/bundle 直达命令；
  无证据的显示 unavailable 原因。

## 4. Phases

### Phase 1：条目采集与写回（runner）
Status: pending
Exit Criteria:
- [ ] 实证 diagnostics.sessionId（debugger API 会话 id）与录制 session/bundle 目录一致
      （与 nop-record-session 头或 bundle 目录比对）。
- [x] runner 在真实 ERP E2E 写出 traceEvidence 条目（traceparent 读取 ✓ 12 条真实 traceId；
      录制窗口 sessionId 关联 ✓；bundleRef 仅在有导出 bundle 时填充——R3.3 bundle 的自动
      关联列为 R5.1 前置 follow-up）。
- [x] 无 trace 场景显式 unavailableReason（no-request-correlation / no-trace-evidence-collected，
      failure-board 实证输出）。
- [ ] failureRequest 判定口径实现：失败前最后一个业务 XHR；无关联时 unavailableReason
      （no-request-correlation）；requestId 缺失显式 null（nop-id-missing 不伪造）。

### Phase 2：真实失败 run 演证
Status: completed
Exit Criteria:
- [x] 构造真实失败 run（r34-fail.flux-spec.ts：create/submit/startWork 3 请求成功 +
      post 不存在单 → 断言失败）：status=failed，**failureRequest={interactionId:4,
      op:post, traceId:600687d4…}**（定位到最后失败请求而非第一个 trace）。
- [x] failure-board 脚本（nop-entropy-e2e/scripts/r34-failure-board.mjs，--runs-dir
      参数化）输出该 run 的 trace 直达命令；DevTrace__getTrace(600687d4…) 实证
      found=true 4 spans（POST /graphql/graphql.operation/ErpAstMaintenance__post/
      jdbc.executeQuery）；无证据 run 显式"不可用：no-request-correlation"。

### Phase 3：证据与收口
Status: in progress
Exit Criteria:
- [ ] 证据包（run 记录 + board 输出 + getTrace 响应）validator OK。
- [ ] 独立 closure audit + roadmap R3.4 勾选 + plan completed。

## 5. 风险

- 页内 XHR 读响应头：traceparent 需要服务端回传（R1.3 已有）——若 XHR 层拿不到头，退路
  为 DevTrace findTraces(errorCode) 按时窗对齐（口径降级为时序对齐条目）。
- runner 是 node 侧（nop-entropy-e2e + nop-app-erp scripts），改动跨仓（nop-entropy-e2e
  runner 与 nop-app-erp spec）——提交策略沿用 git add 具体文件。

## 6. 审查记录

- 2026-12-31 对抗审查 1 轮（r34-plan-review）：无 Blocker；2 Major（failureRequest 口径
  不可判 → §3.2 可判规则 + Phase 1 退出标准；runner 源码事实源未定位 → §2.1）+ 3 Minor
  （采集实现定案 §3.1；requestId null 口径 §3.1；guide 必填头 + --runs-dir）全部吸收。
  traceparent 服务端回传与同源可读性由审查者实证（ContextHttpServerFilter.java:57-59、
  DevToolsCorsFilter.java:70）。