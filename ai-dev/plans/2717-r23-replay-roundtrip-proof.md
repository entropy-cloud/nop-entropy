# 2717 — R2.3 浏览器→网关→recorder→导出→回放 往返测试

> Plan Status: draft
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

Status: planned

Targets: ERP biz 面、recorder replay 包、docs

- [ ] 核验 ERP 可用原子操作清单（事务写入 + 查询的正确 URL/载荷/期望，复用 R1.4 drill 资产）；
      核验 `RecordingBundlePlayer` 的文档化用法（README/docs，无文档则按测试用法并在 plan 记录）。
- [ ] 核验「清空数据」的文档化途径（H2 fresh 目录 / PreservePk fixture 语义）与回放目标库形态。

Exit Criteria:

- [ ] 操作清单 + 回放用法写入 plan 附录；无臆测接口。

### Phase 2 - 往返 drill 脚本（Proof）

Status: planned

Targets: nop-entropy-e2e/scripts/verify-record-replay-roundtrip.mjs（新）

- [ ] drill：page record.start → 写入操作（DB 变化前快照）→ 查询 → stop → export →
      校验 Bundle 四层关联（复用 R2.2 断言法）→ 清空数据 → 回放 → 回放断言。
- [ ] 回放断言：回放后 DB/查询结果与录制期一致（或差异如实登记为 gap）；`blocking-for-h2`
      断言不存在。

Exit Criteria:

- [ ] drill PASS + 证据归档（`ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-31-r23-roundtrip/`）。

### Phase 3 - 收口

Status: planned

- [ ] 证据 manifest 校验 exit 0；roadmap R2.3 勾选（closure audit 后）。
- [ ] `check-doc-links --strict` exit 0；daily log；独立 closure audit。

## Closure Gates

- [ ] 全部勾选 + checklist --strict exit 0
- [ ] 四层关联断言 + 回放有真实断言（非文件存在）
- [ ] 成功路径无 blocking-for-h2 gap；gap 清单如实
- [ ] 独立子 agent closure audit + evidence 校验 exit 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

- ISS-0002 有机 SPA UI 交互捕获（本 plan 沿用 R2.2 的注入 bundle 同源非 SPA 页面法；有机交互
  解除后可补强证据，不阻塞往返判定）。

## Closure

Status Note: 未关闭。

## Optional Sections

### Risks And Rollback

- ERP biz 写入污染数据：写入用可辨识测试标识 + 清空数据步骤落盘快照，可回滚。
- ISS-0002 环境问题复发：沿用 R2.2 的 page-path 旋钮；若复发登记新 issue 不降级。
