# 2607 FT6 导出形态与协议完备（bundle-zip-base64 + 双向协议对账 + v1.1 评估）

> Plan Status: completed
> Last Reviewed: 2026-12-05（独立 closure audit approved-closure；gate 中 gateway 48→54 为 2606 增补后实际数量，复跑 54 绿为准）
> Source: `ai-dev/backlog/devtools-fullstack-fusion-roadmap.md` FT6.1–FT6.3 · 网关 owner `ai-dev/design/nop-devtools-gateway/design.md` · flux 协议 canonical `packages/nop-debugger/protocol/`
> Related: plan 2598（completed）、2606（FT4，文件集不相交可并行）

## Purpose

补齐导出形态（bundle-zip-base64，plan 2598 Phase 4 显式后置项）、把跨仓协议符合性从快照镜像升级为双向对账（同一 fixtures 两端跑），并评估协议 v1.1 两项扩展（record.event / intercept.auditQuery 过滤参数）——先回上游 schema 再两端实现（红线）。

## Current Baseline（2026-12-05 live repo 实测）

- `IRecordingBundleExporter.FORMAT_ZIP_BASE64` 常量已定义；`RecordingGatewaySpi.export` 对该形态显式抛 `ERR_DEVTOOLS_RECORDER_EXPORT_FORMAT_UNSUPPORTED`（诚实 fail-fast）。
- `RecordingBundleExporter`（dir 形态）复用 `FixtureBundleExporter.sha256` 计算每文件 checksums（SHA-256 复用面现成）。
- 协议快照：gateway `src/main/resources/protocol/` 与 flux 上游 `packages/nop-debugger/protocol/` 逐文件 md5 一致（plan 2598 WI2 交付）；`TestProtocolConformance` 单端符合性测试在位（fixtures.json 快照驱动）。
- WSS 帧预算：zip base64 大 bundle 可能超单帧——FT6.1 需处理分块或走 capture.upload 通道（roadmap 预案）。
- `record.event` 与 `intercept.auditQuery` 过滤参数：上游 schema 现无此二者（M0 冻结 11/17 方法）。

## Goals

- `bundle-zip-base64` 导出形态落地：dir bundle 原样 zip + SHA-256（复用 FixtureBundleExporter.sha256）；超 WSS 帧预算时经 `capture.upload` 通道分块上行（协议允许范围内）。
- 双向协议对账：同一 `fixtures.json` 语料——gateway Java `ProtocolSchemaValidator`（快照测试）与 flux `protocol-conformance.test.ts` 各跑一遍，两端结果一致即对账通过；CI 可复跑的脚本/测试入档。
- FT6.3 评估产出：`record.event` 与 `intercept.auditQuery` 过滤参数的必要性结论——若扩展，先改上游 schema + 两端 cmp 同步 + 两端实现；若裁定不扩展，记录理由（评估本身就是交付物）。

## Non-Goals

- flux 侧面板/客户端实现（FT5）。
- zip 之外的导出形态（tar/二进制流）。
- 协议大版本（v2）演进。

## Scope

### In Scope

- `nop-devtools-recorder/export`：zip 形态导出器（dir → zip bytes → base64）；体积上限与分块通道。
- `nop-devtools-gateway`：`record.export` zip 形态路由；分块上行通道（如需）。
- 跨仓对账脚本/测试（fixture 语料单源，两端消费）。
- 协议 v1.1 评估记录（`ai-dev/analysis/`，Status 字段合规）+ 若扩展则上游 schema 先行。

### Out Of Scope

- flux 面板；zip 压缩率优化；加密导出。

## Execution Plan

### Phase 1 — bundle-zip-base64 导出形态（FT6.1）

Status: completed
Targets: `nop-dev-tools/nop-devtools-recorder/.../export/RecordingBundleExporter.java`、`IRecordingBundleExporter.java`、`.../RecordingGatewaySpi.java`

- Item Types: `Feature`

- [x] dir 产物原样 zip + 整体 SHA-256；export 结果 `{format, bundleSha256, bundleBase64, sizeBytes, bundleId, layers, checksums}`。**执行裁定**：上游 capture.upload kind=bundle 分块通道未裁定前，超限路径为显式失败
- [x] **裁定完成**：随 FT6.3 评估一并裁定——分块通道暂不扩展（无消费方 + 控制面单 bundle 帧预算内可容），超限 = 显式 `export-frame-budget-exceeded`；重估触发条件见评估文档
- [x] 配置键 `nop.devtools.recorder.export-frame-budget-bytes`（默认 4MB）；超限抛 `nop.err.devtools.recorder.export-frame-budget-exceeded`（含 sizeBytes/budgetBytes）
- [x] `testExportZipBase64RoundTrip`（解压逐文件一致 + SHA-256 对账；manifest 剥离随机 bundleId 行）、`testExportZipFrameBudgetExceededFailsExplicitly`（注入预算断言 err code）、旧 unsupported 语义测试翻转承接
- [x] owner doc 更新（recorder 模块文档导出形态节；gateway design record.export 语义节随整体收口统一核对）

Exit Criteria:

- [x] zip 形态导出→解压逐文件一致绿测
- [x] 超限路径显式失败（err code 断言）
- [x] 既有 dir 形态零回归（recorder 全量绿）
- [x] owner doc 更新 + `ai-dev/logs/` 条目

### Phase 2 — 双向协议符合性对账（FT6.2）

Status: completed
Targets: `nop-dev-tools/nop-devtools-gateway/src/test/.../TestProtocolConformance.java`、跨仓对账脚本

- Item Types: `Feature` + `Proof`

- [x] 语料单源化：runner md5 对账三份双端一致（MD5-OK ×3 执行实录）
- [x] 双端跑通：Java TestProtocolConformance 5/5 绿 + flux protocol-conformance.test.ts 55/55 绿（CONFORMANCE-DIFF: ALL-AGREE）
- [x] runner 落 `ai-dev/tools/protocol-conformance-diff.mjs`（flux 仅被调；--flux/--skip-tests 可选），证据入 12-05 日志

Exit Criteria:

- [x] md5 一致证据在案（MD5-OK ×3）
- [x] 双向对账 ALL-AGREE（Java 5/5 + flux 55/55）
- [x] `ai-dev/logs/` 证据条目

### Phase 3 — 协议 v1.1 评估（FT6.3）

Status: completed
Targets: `ai-dev/analysis/`（评估记录）+ 若扩展：上游 flux schema + 两端实现

- Item Types: `Decision`（评估）+ `Feature`（若扩展落地）

- [x] 评估完成：`ai-dev/analysis/2026-12-05-protocol-v1.1-evaluation.md`——裁定暂不扩展（消费方未落地 + 拉取式覆盖 + 总线/背压成本；重估触发条件在案）
- [x] 评估完成：裁定暂不扩展（环形 1024 有界 + 审计低频 + 无过滤视图消费方）
- [x] 裁定不扩展——未触碰上游 schema（红线自然满足）；扩展路径要求保留在评估文档
- [x] 结论/理由/重估触发条件入档；roadmap FT6.3 由 coordinator 收口标注

Exit Criteria:

- [x] 两项评估结论入档（Status: open + 重估触发）
- [x] 不扩展路径：裁定记录完备
- [x] `ai-dev/logs/` 条目已更新

## Closure Gates

- [x] 所有 Phase Exit Criteria 全部勾选
- [x] 无 in-scope live defect / contract drift 被降级
- [x] owner docs 已同步（上游协议未变更，同步证据=md5 对账）
- [x] 独立子代理 closure-audit 完成并记录证据（见 Closure 节）
- [x] **Anti-Hollow Check**：zip 真实解压逐文件内容比对 + SHA-256 对账；runner 真实双端执行
- [x] 模块级编译 + 测试退出码 0（recorder 全量绿含 zip 新测；gateway 48）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` 退出码 0（0 findings）
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

（无——预设不延期。）

## Non-Blocking Follow-ups

- zip 压缩级别配置化。
- 对账 runner 接入 CI 门禁。

## Closure

Status Note: FT6.1（zip-base64 导出 + 超预算显式失败）、FT6.2（双向协议对账 runner ALL-AGREE）、FT6.3（v1.1 两项评估裁定暂不扩展）全部落地并独立验证——MR4 的 FT6 部分达成（B1 实测对比不在本 roadmap 范围）。
Completed: 2026-12-05

Closure Audit Evidence:

- Reviewer / Agent: 独立子代理（fresh session，批量审计 2606+2607，未参与实现）
- Evidence:
  - zip 导出链（exporter:60-61,151,190 + 预算键 configs:55 + 超限 err code）+ 往返/预算测试在位（TestRecordingBundleExporter 9/9 绿）
  - conformance runner 真实双端执行在案；Java TestProtocolConformance 5/5 复跑绿；v1.1 评估文档结论完备（Status: open + 重估触发条件）
  - 独立复跑 gateway 54/54 绿；hollow scan exit 0（audit 复跑验证）
  - Anti-Hollow：zip 真实解压逐文件比对 + SHA-256 对账；runner 真实 spawn 双端
  - 结论：**approved-closure**

Follow-up:

- 压缩级别配置化、对账 runner 接入 CI 门禁（见 Non-Blocking Follow-ups）
