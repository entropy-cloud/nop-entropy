# 2710 R0.3 纠正全栈录制失真的完成声明

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R0.3
> Related: `ai-dev/design/fullstack-recording-replay-design.md`、`ai-dev/design/nop-devtools-gateway/design.md`、`ai-dev/design/nop-api-core/trace-observability-design.md`、`docs-for-ai/03-modules/nop-devtools-recorder.md`

## Purpose

按 live 代码与已归档证据校准全栈录制相关路线图和规范性文档：标出旧完成声明的历史边界，撤回没有证据的完成状态，统一 W3C trace context、`nop-id` 与 CORS 契约，并让 recorder owner doc 不再在“已实现”和“未实现”之间自相矛盾。R0.3 只做声明校准；不借机实现后续 P1/P2 能力。

## Current Baseline

- 工作区在 `274838417d` 之上带有一批尚未提交的 R0.3 草稿改动（旧 fusion roadmap、observability-trace-roadmap、fullstack design、gateway design、trace-observability-design、recorder owner doc 六个文件）。这些改动不是既成结论：必须逐份核对，保留已正确收敛的段落，修掉编辑损伤，再提交。`scan-doc-redundancy --update` 必须在最终文档改动后尝试；脚本只减不增，若仍有基线外命中会拒绝且不得手改基线；结果与退出码记入证据。
- `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md:5` 已有 2026-12-29 历史边界说明，指向 `fullstack-trace-recorder-completion-roadmap.md`，保留 2026-12-05 记录原文；但 body 的旧 `done` 表仍在，靠顶部说明限定为历史。
- `ai-dev/backlog/observability-trace-roadmap.md:6` 已说明 Plan 2630 的 `errorStats`/`findTraces`/`spanSummaries` 不等于完整 WI13；`:65-66` 的 WI13/WI14 已从 `[x]` 改回 `[ ]`，并把 `getTrace` 与最小分析体验分别指向 R1.3/R5.1。仍须检查顶部措辞和状态。
- `ai-dev/design/fullstack-recording-replay-design.md:4` 不再宣称“全链路闭环绿测达成”，改指 roadmap 当前状态；`:138-147` 的因果头表已换为 `traceparent` 与请求侧 `nop-id`，CORS 暴露项为 `traceparent,nop-server-seq`；`:278` 明确不得把入口序号写成响应 `nop-id`。`ai-dev/design/nop-devtools-gateway/design.md:78-79` 同步了 CORS 契约，但配置说明仍需和 live 实现偏差分开。
- `docs-for-ai/03-modules/nop-devtools-recorder.md:12,19` 仍把“入口序 `nop-id` 回写”和“无 `nop-id` 时 requestId 用入口 serverSeq 兜底”写成当前能力；`:33` 的“端到端闭环测试”只覆盖 `DevToolsGatewayHandler` 直驱，不含真实浏览器/WS 网络；`:39` 又写 `record.export` zip-base64 与 `capture.upload(kind=session)` 前端合并“未实现”，与 `:20,22` 的现有实现及已通过测试矛盾，必须纠正。
- 未提交的 `trace-observability-design.md` 清理草稿存在问题：`:127` 遗留“traceId 索引完全归 （避免双写）”，`:155` 遗留“的 biz action 装饰器层”，且 `:5,31,44,45,96,99,151` 仍有已删除的 `nop-trace`/`HEADER_TRACE`/`MDC_NOP_TRACE` 名称。该文件应以最小必要编辑修正；清理草稿不得留下语法缺口。
- live 代码仍有两处不能冒充已满足新契约：`RecordingHttpServerFilter` 在录制请求中把入口 `serverSeq` 写入响应 `nop-id`，无 `nop-id` 时 recorder boundary 仍以入口序兜底 span requestId；`DevToolsCorsFilter` 的 expose 列表仍含 `nop-id`。这些是实现偏差，已由 roadmap R1.1 承载，R0.3 只能在文档中如实标注“目标契约 + 当前实现偏差待 R1.1”，不能把目标写作已达成；本计划不改这些代码或其既有断言。
- 前端快照 `nop-chaos-flux@f247e9e64952`（工作树 `/Volumes/data2/app/nop-chaos-flux`）已做只读 owner-doc 复核：`docs/research/2026-11-17-flux-debugger-roadmap.md:179` 的 M5 明确列出 UI 事件路径录制等 deferred；`:200` 把 M6-WI4 限定为 **mock WebSocket 网关验证边界**，并写明真实 Java 网关联调与 M6 验收归后继双侧联调 plan；`docs/research/2026-11-28-flux-debugger-cypress-absorption-assessment.md:302` 记录“从未与真实 Java 网关联调”。因此前端当前文档没有无证据的“真实全栈闭环”声明，不需修改外部仓；仍须把该只读核对如实写入计划证据。
- `RecordingHttpServerFilter`、`DevToolsCorsFilter` 等代码锚点是核对文档真值的依据；本计划不修改业务代码、不修改历史 plan 的 closure 记录。

## Goals

- 旧 fusion roadmap 保留 2026-12-05 历史，但顶部明确由新 roadmap 接管、旧 `done` 不再是当前可用性证据。
- observability roadmap 的 WI13/WI14 不再标记完整交付，`getTrace(traceId)` 指向 R1.3，最小分析体验指向 R5.1。
- fullstack design、gateway design 与 recorder owner doc 对 W3C 头、`nop-id`、`serverSeq`、CORS 暴露项的表述一致；已删除的 `nop-trace`/`HEADER_TRACE` 不再作为规范声明出现（历史 plan/log 不改）。
- recorder owner doc 不把 handler 直驱的 backend E2E 说成浏览器全链路，也不再把已落地的 zip-base64/session 合并写成未实现；R1.1 待修的实现偏差须明示并链接，不能伪装完成。
- 在 `nop-chaos-flux@f247e9e64952` 快照复查 recorder/gateway/前端 owner docs；前端若不需改，记录精确文件、行号、mock-only 边界与无改动结论。
- 文档门禁全绿，独立 closure audit 确认没有残留的互相矛盾或超证据完成声明。

## Non-Goals

- 不实现 R1.1/R1.2/R1.3 或任何 P1+ 能力；不改 recorder/gateway/CORS 的生产行为或测试以追求文档变真；三项已确认 live 实现偏差由 R1.1 接续（见 Out Of Scope），不是 deferred。
- 不改历史 plan 的 closure 记录，不重写旧 roadmap 的历史表格与证据。
- 不增加新的 roadmap、设计或验证基础设施；不在本计划中运行全量产品测试（纯文档校准，无产品代码变更）。
- 不改 `ai-dev/audits/evidence` 的既有 manifest/raw 或既有 evidence 摘要；仅用其约束声明口径。

## Scope

### In Scope

- 上述六个现有文档的 R0.3 校准与必要的措辞修复。
- 本计划、R0.3 roadmap 勾选、2026-12-29 日志记录与 `ai-dev/tools/doc-redundancy-baseline.json`（最终去重后尝试 `--update`；拒绝时保持原样并记录）。
- 对 `nop-chaos-flux@f247e9e64952` 前端 owner docs 的只读复核与证据记录（无外部仓改动）。
- 文档链接/去重/plan checklist 门禁与独立 closure audit。

### Out Of Scope

- `nop-devtools-recorder`、`nop-devtools-gateway` 和 CORS 的 Java 实现、旧测试调整、采样/前端/flux 仓库内容。
- R1.1 的实现修复：移除 `RecordingHttpServerFilter` 的响应 `nop-id` 回写、移除 `RecordingServiceBoundaryCollector` 的入口 `serverSeq` requestId 兜底，并把 `DevToolsCorsFilter` 的 expose 列表收敛为 `traceparent,nop-server-seq`。这是已确认的 live 实现偏差，由 roadmap R1.1 接续；R0.3 只在文档中如实披露为待修偏差，不能当作已完成。
- 全仓文档的历史清理、其他 roadmap/plan 的状态变更。

## Execution Plan

### Phase 1 - 建立 R0.3 声明底账并完成文档校准

Status: completed

- [x] 逐份核对六个文件的声明与 live 代码锚点（`RecordingHttpServerFilter`、`RecordingServiceBoundaryCollector`、`DevToolsCorsFilter`、已交付的网关/recorder 测试与 R0.1 基线），在 `Execution Evidence` 记录保留/纠正/删除的判断。
- [x] 旧 fusion roadmap：保留历史记录与顶部 2026-12-29 边界说明，确认能直达新 roadmap。
- [x] observability-trace-roadmap：WI13/WI14 保持 `[ ]`，`getTrace(traceId)` 指向 R1.3，最小分析体验指向 R5.1；修顺顶部复核措辞。
- [x] fullstack design 与 gateway design：确认头部不再声称闭环完成；因果头使用 W3C `traceparent`/`HEADER_TRACEPARENT`，`nop-id` 为浏览器生成、仅请求、不从响应回传、不得作为 `serverSeq`；CORS allow/expose 表与契约一致，且对 live 偏差不冒充完成。
- [x] trace-observability design：清除已删除的 `nop-trace`/`HEADER_TRACE`/`MDC_NOP_TRACE` 名称和无效残句；不留下清理造成的语法缺口，不删除有效决策。
- [x] recorder owner doc：去掉“入口序 nop-id 回写”“serverSeq 兜底”作为已完成能力的措辞，改成当前契约加已登记偏差（指向 R1.1）；修正“端到端闭环测试”为 backend handler 直驱的 E2E；删除与实现矛盾的 zip-base64/session 合并“未实现”句，并说明真实浏览器/WS 网络未覆盖。
- [x] 对 `nop-chaos-flux@f247e9e64952` 的 debugger/recorder owner docs 做只读复核（`2026-11-17-flux-debugger-roadmap.md:179,200`、`2026-11-28-flux-debugger-cypress-absorption-assessment.md:302`），在 `Execution Evidence` 记录 mock-only/未联调边界；若发现超证据声明则先停下修补或交回账本，不能静默放行。
- [x] 更新本计划 checkbox/状态，写当天 daily log；不修改历史 plan 的 closure 记录。

### Phase 2 - 文档门禁与一致性复核

Status: completed

- [x] 对目标文档做全量 grep：无残留的 `nop-trace`/`HEADER_TRACE`/`MDC_NOP_TRACE` 规范性声明；`nop-id`、serverSeq、CORS 只出现一致口径，已知代码偏差有明确的 R1.1 归属。
- [x] 最终文档改动后运行 `node ai-dev/tools/scan-doc-redundancy.mjs --baseline ai-dev/tools/doc-redundancy-baseline.json --update`（记录退出码；只减不增策略若拒绝则保持基线原样），再运行 `--baseline ai-dev/tools/doc-redundancy-baseline.json --strict` 确认无新增；把 baseline 纳入本计划 owned paths 并记录前后计数与基线外命中归属。
- [x] 运行 `node ai-dev/tools/check-doc-links.mjs --strict`、路径限定的 `git diff --check -- <owned paths>`（含六个文档、本计划、roadmap、daily log、baseline）并记录退出码/摘要；全仓 status 只作信息性背景，不能证明本计划无脏改动。
- [x] 用独立 reviewer 逐条核对 R0.3 原文的完成判定与本计划的 Exit Criteria；把 PASS/FAIL、残余风险与证据记入 `Closure`。

### Phase 3 - 关闭 R0.3 并提交

Status: completed

- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2710-r03-recorder-claim-reconciliation.md --strict` exit 0；所有 in-scope checkbox 已勾选。
- [x] 将本计划 `Plan Status`、各 Phase `Status`、`Closure` 与 roadmap R0.3 checkbox、daily log 同步为完成；只 stage 本计划拥有的文档与日志。
- [x] 提交 R0.3 closure/文档校准 commit，并把 delivery commit 写入 `Closure` 证据。

## Exit Criteria

- [x] 旧 fusion roadmap 有 2026-12-29 历史边界说明并链接新 roadmap；observability roadmap 的 WI13/WI14 为未完整交付且 `getTrace(traceId)` 指向 R1.3。
- [x] fullstack design 头部不再宣称“全链路闭环绿测达成、契约与实现一致”；gateway design、fullstack design、recorder owner 对 W3C 头、`nop-id` 与 CORS 的契约一致，不把已删除头名当当前契约。
- [x] recorder owner doc 不再把 handler 直驱 backend E2E 当浏览器全链路，不再声称 zip-base64/session 合并未实现；回应实际代码偏差且链接 R1.1。
- [x] `trace-observability-design.md` 无 `nop-trace`/`HEADER_TRACE`/`MDC_NOP_TRACE` 残留，也无清理造成的残句。
- [x] 前端 `nop-chaos-flux@f247e9e64952` owner docs 的只读复核已记录精确 file:line、mock-only/未联调限制和无改动结论；未发现需要修的前端超证据声明。
- [x] 文档门禁（doc-links strict、尝试 `scan-doc-redundancy --update` 后的 doc-redundancy strict、路径限定 `git diff --check`）exit 0；plan checklist strict exit 0。
- [x] 独立 closure audit 已逐条判定 R0.3 的完成判定与本计划 Exit Criteria，结论写入 `Closure`；未修改历史 plan closure。

## Closure Gates

- [x] 六个目标文档的错误/过度完成声明全部有“保留历史”“改为当前契约”或“链接 roadmap”的明确处理，不在正文留下超证据的现在时完成断言。
- [x] `nop-id` 仅请求侧权威键，不能作为 `serverSeq` 或响应回传；CORS allow/expose 的目标契约与 live 偏差都已如实区分，偏差归 R1.1。
- [x] 未修改产品代码、旧测试、历史 plan closure 或既有 evidence 原始归档；无新增产品测试（纯文档，明确 `No product test required`）。
- [x] 前端 owner docs 已在固定快照做只读复核；没有把 mock WebSocket 验证或 automation dispatch 录制说成真实 Java 网关/浏览器全链路，也没有改外部仓。
- [x] 所有 Phase Status、Exit Criteria、Closure Gates、roadmap R0.3 与 daily log 一致。
- [x] 独立 closure audit 完成并写入 reviewer、逐项 EC/CG PASS/FAIL、Anti-Hollow 结论；无 Blocker 才能把 Plan Status 设为 completed。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict`、`node ai-dev/tools/scan-doc-redundancy.mjs --baseline ai-dev/tools/doc-redundancy-baseline.json --strict`、路径限定 `git diff --check`、`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2710-r03-recorder-claim-reconciliation.md --strict` 均 exit 0。

## Deferred But Adjudicated

无。nop-id 响应回写、无头时 requestId 以入口 seq 兜底、CORS expose 含 nop-id 三项已确认 live 实现偏差已移出本计划，列入 Out Of Scope 并由 roadmap R1.1 接续；R0.3 的文档必须披露为待修偏差。

## Non-Blocking Follow-ups

- 无。

## Closure

Status Note: R0.3 声明校准完成并独立审计 PASS；未改历史 plan closure、既有 evidence 或产品代码。Plan Status 在审计通过后设为 completed。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: `r03-closure-audit`（独立只读 subagent，独立于 `r03-plan-review`）
- Evidence: 对 delivery commit `1f0338797d596a090bf3ea0fe8878b9616a22d43` 与工作树逐条核对 R0.3 原文、EC1–EC7 与 CG1–CG7：全部 PASS，无 Blocker/Major。确认旧 roadmap 历史保留且接管、WI13/WI14 未勾选并指 R1.3/R5.1、fullstack 头部与 W3C 因果头/仅请求侧 `nop-id`/CORS 契约一致、trace design 无旧头名或残句且未交付项准确、recorder owner doc 明示 backend E2E 边界与三项 R1.1 实现偏差、前端 `nop-chaos-flux@f247e9e64952` 两处 owner 证据为 mock-only/未真实 Java 网关联调且外部仓未改、未改历史 plan closure/既有 evidence/产品代码（纯文档 `No product test required` 成立）。
- 独立只读复核门禁：`scan-doc-redundancy --strict` exit 0（1810 <= 1898，new=53），`check-doc-links --strict` exit 0（0 errors、10 个预存 warning），路径限定 `git diff --check` exit 0；`--update` 因 53 条基线外命中被 only-reduction 策略拒绝（exit 1），基线未改，其中 40 条 trace design 命中是 HEAD 原文恢复而非最终 diff 新增，13 条在无关文件；不手改基线。Anti-Hollow PASS：纯文档无运行链路，无产品测试要求。
- Delivery commit: `1f0338797d596a090bf3ea0fe8878b9616a22d43`；本 closure 文档回填为后续 docs commit。

## Execution Evidence

- 计划创建时为 2026-12-29；`git status` 确认六个目标文档是工作区未提交的 R0.3 草稿，不能直接视为交付；基线证据以 HEAD 的工作树与上述 file:line 锚点为准。
- 只读核对（2026-12-29）：`RecordingHttpServerFilter` 的 active-request 路径仍有 `setResponseHeader(HEADER_NOP_ID, String.valueOf(entrySeq))`；`RecordingServiceBoundaryCollector` 在 requestId 缺省时仍收 entry serverSeq；`DevToolsCorsFilter.EXPOSED_RESPONSE_HEADERS` 仍含 `nop-id`。owner 文档不能把这些旧行为写成新契约已满足；R1.1 承担修改，R0.3 只在文档明示偏差与归属。
- 只读核对（2026-12-29）：`docs-for-ai/03-modules/nop-devtools-recorder.md:20,22` 已描述 session 合并与 zip-base64；`:39` 的“未实现”是旧边界声明，需按 live 现状修正；`:33` 的 E2E 只走 `DevToolsGatewayHandler` 直驱，不证明真实浏览器/WS。
- 证据基线：HEAD `274838417daba1ce11368c1f441ea1a8626e9bbb`；完整工作树有他人 dirty 改动。门禁只对 owned paths 留证，repo-wide `git status` 仅作信息性背景。
- 前端只读复核（2026-12-29，快照 HEAD `f247e9e64952e3771237421403f863fc8dd8ab5b`）：`docs/research/2026-11-17-flux-debugger-roadmap.md:179` M5 deferred UI 事件路径录制/回放 UI 检查器等；`:200` M6-WI4 只为 mock WebSocket 网关接入，真实 Java 网关联调归后继；`docs/research/2026-11-28-flux-debugger-cypress-absorption-assessment.md:302` 明示从未与真实 Java 网关联调；`packages/nop-debugger/protocol/README.md:22` 列 record.* 协议方法但不声称后端全链接线。复核结论：无超证据的“真实全栈闭环已完成”声明，外部仓无需修改。
- 文档修正结果：旧 fusion roadmap 保留历史并已有顶部接管声明；observability roadmap 顶部改成“WI13/WI14 已改回 `[ ]`”，两条均保持未勾选；fullstack design 头部只指 roadmap，因果表改 W3C 头并新增 R1.1 偏差注；gateway design 同步 CORS 并新增偏差注；trace design 先撤回有残句的整份清理草稿，只做最小替换（删去旧头名与破坏性变更条第 7 项，保留原文结构化内容），并把 `getTrace`/分析控制台标为未交付、分别指 R1.3/R5.1；recorder owner doc 改为“后端 E2E（handler 直驱）”，新增 mock-only 与 R1.1 已知偏差，修正 zip-base64/session 合并“未实现”的旧句。未改产品代码、旧测试、历史 plan closure 或既有 evidence。
- 去重门禁：最终工作树扫描 1810 findings，baseline 1898，`--strict` exit 0。已运行 `--baseline ai-dev/tools/doc-redundancy-baseline.json --update`，脚本因新命中 53 条拒绝（exit 1）并保持 baseline 原样；其中 40 条在 trace design 的 HEAD 原文（本计划恢复原文后重现，不是最终 diff 新增），13 条在无关文件（eql-cross-db-compat 两份、nop-constraint dsl、nop-data-bundle、nop-ib README）。不手改基线、不扩到无关文件；strict 数学仍通过，基线更新留待全仓 only-reduction 清理。
- `check-doc-links --strict` 最终 exit 0、0 errors、10 个预存 BROKEN_LINK warnings（2698/2706 等，与 R0.3 无关）；曾因 docs-for-ai→ai-dev 链接被边界规则判 2 errors，已改成不含路径链接的路线图 R1.1/R2.3 文字引用。路径限定 `git diff --check`（六个目标文档）exit 0。
- No product test required：纯文档校准，无产品代码/测试改动，未重跑 recorder 模块测试；不把 R0.1/R0.2 的历史测试结果当成本轮新证据。
- 独立 closure audit `r03-closure-audit`：PASS，无 Blocker/Major；审计对 9 组要求逐项给出 file:line，复核当前文档无剩余超证据完成声明，并确认前端只读快照与无代码改动；非阻塞观察为旧 observability roadmap 仍保留 WI3 之前的 `nop-trace` 基线描述，但同文件已明确其移除且不构成当前完成声明，不扩大改动。delivery commit `1f0338797d596a090bf3ea0fe8878b9616a22d43`；最终 plan/roadmap/log 回填为后续 docs commit。
