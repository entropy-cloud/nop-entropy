# 2717 — R2.3 浏览器→网关→recorder→导出→回放 往返测试

> Plan Status: completed
> Plan ID: 2717
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R2.3（deps R2.2 ✓ closed、R1.1 ✓ closed）
> Owner doc: docs/architecture/debugger-runtime.md（Recording 控制面契约段）；recorder replay 包

## Purpose

在真实运行的应用中由页面开始录制，执行多次原子操作（≥1 次事务写入 + 1 次 API 查询），停止导出
Bundle，清空数据后按文档用后端回放器回放。完成判定：浏览器端动作、网络请求、后端步骤、DB 变化
四层能从同一 Bundle 关联；回放有断言（非只检查文件存在）；成功路径无 `blocking-for-h2` gap，
非阻塞 gap 如实列出。

## Baseline（已核验事实）

- R2.2（plan 2716）真宿主链路已通：页面（注入 flux bundle）record.start → 业务调用（四头注入）→
  kind=session 前端条目上行合并 → stop SEALED → record.export bundleDirRef
  （`verify-record-session-merge.mjs` PASS；服务器端步骤 lineage steps 落
  `backend/steps/NNN__<path>.request.json5`）。
- recorder replay 包已存在：`RecordingBundlePlayer`/`ReplayEngineAdapter`/
  `H2ReplaySequenceManager`/`ReplayVarExtractor` + in-process 全链测试
  `TestRecordingFullChainE2E`（export→player 已覆盖——**真实宿主跨进程路径未覆盖**）。
- ERP biz 面：`ErpMdPartner__*`（R1.4 曾用 save 重复触发 500；查询 findPage.json 404——
  正确 URL 形态待 Phase 1 核验，R1.4 drill 的可用业务调用清单可复用）。
- 已知风险：ISS-0002（headless SPA 页面录制激活后页面 fetch 不达服务器）——R2.2 drill 用
  同源非 SPA 文档 + 注入 bundle 绕开；R2.3 原子操作必须走真实业务 API，同法或
  `page-path` 旋钮复用。
- 回放驱动为 **in-process Java API**（`RecordingBundlePlayer` 五依赖手工装配，唯一实证用法
  TestRecordingFullChainE2E.java:335-343；无 HTTP/CLI 入口）——真实宿主侧需自带 driver（见 Phase 2）。
- `blocking-for-h2` 三处产源：Assembler.java:177-185（整包无 payload）/:311-318（单步缺 query/data）、
  Player.java:255-266（http-raw 步骤 → **直接抛 PROTOCOL_UNSUPPORTED 中止回放**）。
  classifyProtocol 仅识别 /px/ /r/ /p/ /g/ /graphql（Assembler:229-239），其余全归 http-raw——
  录制窗口内任何页面文档/静态/devtools 请求都会污染 Bundle。
- `/r/` REST 步骤回放只读 `requestQuery`（ReplayEngineAdapter:27-50 忽略 request.data）——
  可回放性取决于 RecordingGraphQLLogger 的 requestQuery 捕获（Logger:126,210-226）；
  /px/ rpc-proxy（Logger:157-174）是唯一 payload 实证的写路径。
- 清空数据正确语义：**fresh-but-seeded**——业务表清空 + `nop_sys_sequence` 种子行保留 + 游标回拨
  （Test:332-334；全新空 H2 无种子行必挂回放）。
- **预期 Fix（本会话核验）**：`RecordingHttpServerFilter` 的 body 捕获在 handler 前执行——
  真实 Quarkus 宿主上 body future 恒未完成 → 恒 `request-body-not-buffered-at-filter` gap →
  步骤无 payload → `RecordingBundleAssembler.java:182` 恒产 `blocking-for-h2` → R2.3 必挂。
  修复方向：body 捕获移到 `next.get()` 完成回调（finish 时 handler 已消费 body，
  `getNow` 非阻塞可取）。回放用法已由 `TestRecordingFullChainE2E:335-345` 文档化
  （PreservePkFixtureLoader + H2ReplaySequenceManager + ReplayEngineAdapter + replay(bundleDir)，
  断言 stepResults matched + 表内容/序列）。

## Goals（Item Types: `Proof`）

1. 端到端 drill：页面 record.start → ≥1 事务写入（DB 变化）+ ≥1 查询 → stop → export。
2. 数据清空 → 按文档用 `RecordingBundlePlayer` 回放同一 Bundle → 回放断言（写后状态可复现、
   查询步骤结果与录制期一致或如实登记差异）。
3. 四层关联断言：前端条目（clientSeq/interactionId）↔ 网络请求（nop-id）↔ 后端步骤（serverSeq/
   lineage）↔ DB 变化（H2 序列/PreservePk）。
4. gap 诚实化：成功路径断言无 `blocking-for-h2`；其余 gap 列清单（severity 如实）。

## Scope / Phases

### Phase 1 - 业务操作面核验与回放文档核验（Verification）

Status: completed

Targets: ERP biz 面、recorder replay 包、docs

- [x] 核验 ERP 可用原子操作清单：事务写入复用 R1.4 实证的 `ErpMdPartner__save` 首次 200
      （body `{data:{code,name,partnerType,status}}`）；**200 业务查询已实际跑通**（本轮 curl 实测）：
      `POST /graphql`（Bearer token）`{ ErpMdPartner__findList{ id code } }` → 200 + 真实数据
      （`/r/...__findPage.json` 为 unknown-operation，`/r/.../findPage` 404——findPage 形态不存在）。
- [x] rest 步骤可回放性核验：写入步骤落为带 `requestQuery` 的 rest 条目
      （`001__r_ErpMdPartner__save.request.json5` query=requestQuery ✓）并经
      ReplayEngineAdapter 回放 matched（en-route 文档注入 `$data` 修复后）。
- [x] 宿主侧回放 driver 落地：`app-erp-all/src/main/java/app/erp/all/replay/ReplayDriverBizModel.java`
      （@BizModel ReplayDriver，GraphQL `ReplayDriver__replay(bundleDir)` 返回序列化 ReplayResult）+
      beans.xml 注册（nop-app-erp，probe 实测到达 manifest 读取——对不存在目录返回 NoSuchFile）。
- [x] `Fix` 第一段（已落地，commit `9386ce78ef`/`b094cbf183`）：body 捕获移到 `finish()`
      （post-handler 非阻塞 getNow）+ 去掉类名门控 + 独立 `http-request-body` 条目 + assembler
      按 startServerSeq 归并进步骤 request.body + gap 条目携带 recordingSessionId
      （recorder 189+ 全绿）。
- [x] `Fix` 第二段已落地（commit `83d886d145`）：`VertxHttpServerContext` 构造期订阅 body 完成
      并缓存文本；新增 `IHttpServerContext.getBodyTextSnapshot()` 默认方法（适配器覆盖返回缓存）；
      recorder finish 改读快照（非阻塞）。真宿主实测：merge drill 4/4 后端步骤 request.body 全部
      捕获、Bundle 零 blocking-for-h2（nop-http-api 54/54、quarkus-web 20/20、recorder 189/189）。
- [x] 清空数据按 fresh-but-seeded 语义执行（drill 实测 pre-clear/clear deleted>0 + 序列种子行保留；
      seqReset=0——ERP 序列名不含表名，游标回拨未触发但回放经 extractedVars 匹配通过，已记 log）。
- [x] 录制窗口纪律：drill 用同源非 SPA 文档（ISS-0002 旋钮），窗口内仅 save/findList 两次 API 调用
      （drill-log steps 序列实证）。

Exit Criteria:

- [x] 200 业务查询实际执行并留证（/graphql findList 200）；rest-step 可回放性核验结论落 plan；
      driver 装配代码可运行（probe 到 manifest 读取）；body 捕获 Fix 两段落地（4/4 步骤带 body、
      零 blocking-for-h2）；无臆测接口。

### Phase 2 - 往返 drill 脚本（Proof）

Status: completed

Targets: nop-entropy-e2e/scripts/verify-record-replay-roundtrip.mjs（新）

- [x] drill 落地（commit `cae0e581f9`）：`verify-record-replay-roundtrip.mjs`——record.start（先
      fresh-but-seeded 清空，保证查询步骤行集可确定匹配）→ ErpMdPartner__save（200 写入，
      唯一 code）→ findList（200 查询）→ stop SEALED → export → **manifest captureGaps 先判
      （零 blocking-for-h2）** → 四层关联断言（frontend-event + backend steps + it-r23-e2e +
      recordingSessionId）→ clearEntity → `ReplayDriver__replay` → **2 steps allMatched=true** →
      回放再生行（R23-* code）复现于业务查询。证据包
      `ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r23-roundtrip/`（校验 exit 0）。
- [x] 回放断言：全部步骤 matched、血缘变量还原（data.id @var 提取成功）、`blocking-for-h2`
      不存在；en-route 修复 5 项（见 log 2026-12-30）。

Exit Criteria:

- [x] drill PASS + 证据归档（`ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r23-roundtrip/`）。

### Phase 3 - 收口

Status: completed

- [x] 证据 manifest 校验 exit 0（invocation 字段修正为实际 roundtrip drill 命令，audit Major-1 折入）；
      roadmap R2.3 已随本轮勾选。
- [x] `check-doc-links --strict` exit 0；daily log；独立 closure audit（audit-2717：实跑 drill PASS
      sessionId debdd85a steps=2 allMatched=true、证据 exit 0、四层关联/回放断言/零 blocking-for-h2
      逐项核验、8 项 en-route commit 比对一致 → 两 Major（manifest invocation 陈旧字段、stale 勾选）
      已折入）。
- [x] owner-doc 核对：blocking-for-h2 语义经 body 捕获链修复后真实宿主成功路径不再出现（drill 断言
      零 blocking-for-h2 即其自动守护）；nop-devtools-recorder.md 的 gap 语义描述与实现一致，无修订需要。

## Closure Gates

- [x] 全部勾选 + checklist --strict exit 0（本轮）
- [x] 四层关联断言 + 回放有真实断言（checkMatch + verifyExpectedTables 真执行；audit 逐项核验）
- [x] 成功路径无 blocking-for-h2 gap；gap 清单如实（bundle-assertions blockingGaps=[]；warn gap 条目语义保留）
- [x] 独立子 agent closure audit（audit-2717）+ evidence 校验 exit 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

- ISS-0002 有机 SPA UI 交互捕获（本 plan 沿用 R2.2 的注入 bundle 同源非 SPA 页面法；有机交互
  解除后可补强证据，不阻塞往返判定）。

## Closure

Status Note: 已关闭（completed）。Phase 1-3 完成；独立 closure auditor（audit-2717）实跑复核（drill
PASS、证据 exit 0、四层关联/回放断言逐项 file:line 核验、en-route 修复 8 项比对一致）→ 两 Major
（manifest invocation 陈旧字段、Phase 1 stale 勾选）已折入后 PASS。watch-only：ISS-0002 有机 SPA
交互捕获、ERP 序列游标 reset 语义（seqReset=0，回放经 extractedVars 匹配通过）如实记录于 log。
Completed: 2026-12-30

Closure Audit Evidence:

- Reviewer / Agent: 独立子 agent closure auditor（fresh session）
- Audit Session: audit-2717
- Evidence:
  - Live drill rerun（backend HEAD 时点）：exit 0，PASS steps=2 allMatched=true（sessionId debdd85a），
    fresh bundle 零 blocking-for-h2。
  - `check-fullstack-evidence.mjs` exit 0（repoArtifacts=7）；raw 断言与 claim 逐条比对一致。
  - 四层关联实证：frontend/client-entries.json5 + backend/steps/001__r_ErpMdPartner__save.* +
    backend/expected/tables/app.erp.md.dao.entity.ErpMdPartner.csv + sql-trace.jsonl 同 Bundle。
  - nop-ib：nop-devtools-recorder failed=0（TestRecordingFullChainE2E 在选集内）；仅并行 WIP 模块红（排除）。
  - en-route 修复 8 项 git log 比对一致（ERP 仓 ReplayDriverBizModel/clearEntity/nopDataSource 注入在位）。

## Optional Sections

### Risks And Rollback

- ERP biz 写入污染数据：写入用可辨识测试标识 + 清空数据步骤落盘快照，可回滚。
- ISS-0002 环境问题复发：沿用 R2.2 的 page-path 旋钮；若复发登记新 issue 不降级。
