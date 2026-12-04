# 2607 FT6 导出形态与协议完备（bundle-zip-base64 + 双向协议对账 + v1.1 评估）

> Plan Status: active
> Last Reviewed: 2026-12-05（独立对抗审查 R1：0 Blocker/0 Major，4 Minor 已修——ProtocolSchemas 类名更正、分块上游裁定前置化、runner 归属仓钉死、帧预算键名预声明）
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

Status: planned
Targets: `nop-dev-tools/nop-devtools-recorder/.../export/RecordingBundleExporter.java`、`IRecordingBundleExporter.java`、`.../RecordingGatewaySpi.java`

- Item Types: `Feature`

- [ ] dir 形态产物原样打包为 zip（bytes）+ 整体 SHA-256（复用 `FixtureBundleExporter.sha256`）；export 结果 `{format, bundleSha256, bundleBase64, sizeBytes}`（或超限时分块描述）
- [ ] **上游裁定前置项**：`capture.upload kind=bundle` 分块通道依赖上游 schema 扩展——先行回上游裁定（接受/拒绝）；拒绝则超限路径为显式 `frame-budget-exceeded` 失败（不可静默截断），本计划不再含分块交付
- [ ] 体积预算：超过 WSS 帧预算（配置键 `nop.devtools.recorder.export-frame-budget-bytes`，与 NopRecorderConfigs 平铺风格一致）时显式 `frame-budget-exceeded`
- [ ] 单元测试：小 bundle zip 往返（解压后文件逐一与 dir 形态一致 + checksums）；超限路径显式失败；空 bundle 边界
- [ ] owner doc 更新（recorder 模块文档导出形态节 + gateway design record.export 语义）

Exit Criteria:

- [ ] zip 形态导出→解压逐文件一致（含 checksums）绿测
- [ ] 超限路径显式失败（err code 断言），无静默截断
- [ ] 既有 dir 形态与 export 流程零回归
- [ ] owner doc 更新 + `ai-dev/logs/` 条目

### Phase 2 — 双向协议符合性对账（FT6.2）

Status: planned
Targets: `nop-dev-tools/nop-devtools-gateway/src/test/.../TestProtocolConformance.java`、跨仓对账脚本

- Item Types: `Feature` + `Proof`

- [ ] fixture 语料单源化：确认 gateway test fixtures 与 flux 仓库语料同一份（md5 对账脚本入档；不一致即修正镜像）
- [ ] 对账测试：同一 fixtures 在 Java 端（`ProtocolSchemas.validator()`，ProtocolSchemas.java）与 flux 端（protocol-conformance.test.ts）各自跑，两端逐 case 结果一致（通过/失败清单 diff 为空）
- [ ] 对账 runner：脚本化落本仓 `ai-dev/tools/`（flux 侧仅作为被调方，runner 负责跨仓调用 `/Users/abc/app/nop-chaos-flux` 的 vitest 单文件），可本地复跑 + 记录两端结果产物，证据入 `ai-dev/logs/`

Exit Criteria:

- [ ] 两端语料 md5 一致证据在案
- [ ] 双向对账跑通且逐 case 结果一致（清单 diff 为空）
- [ ] `ai-dev/logs/` 证据条目

### Phase 3 — 协议 v1.1 评估（FT6.3）

Status: planned
Targets: `ai-dev/analysis/`（评估记录）+ 若扩展：上游 flux schema + 两端实现

- Item Types: `Decision`（评估）+ `Feature`（若扩展落地）

- [ ] `record.event`（录制事件实时推送）评估：消费方是谁、轮询（既有 record.status/spansQuery）与推送的收益差、WSS 帧压力——结论写入 `ai-dev/analysis/`（Status: open，结论确认后收敛）
- [ ] `intercept.auditQuery` 过滤参数评估：现有 auditQuery 全量环形返回的有界性 vs 过滤必要性
- [ ] 若裁定扩展：先改上游 `methods.schema.json` → 两端 cmp 逐字节同步 → 两端实现 + 符合性测试同步（协议红线全链执行）
- [ ] 若裁定不扩展：结论 + 理由 + 重估触发条件入档，roadmap FT6.3 标注裁定结果

Exit Criteria:

- [ ] 两项评估结论入档（`ai-dev/analysis/`，带日期与 Status）
- [ ] 扩展路径（若走）：schema 两端同步证据 + 两端实现测试绿；不扩展路径：裁定记录完备
- [ ] `ai-dev/logs/` 条目已更新

## Closure Gates

- [ ] 所有 Phase Exit Criteria 全部勾选
- [ ] 无 in-scope live defect / contract drift 被降级
- [ ] owner docs 已同步（recorder/gateway + 上游协议同步证据）
- [ ] 独立子代理 closure-audit 完成并记录证据
- [ ] **Anti-Hollow Check**：zip 往返真实解压比对（非仅文件存在）、对账 runner 真实双端执行
- [ ] 模块级编译 + 测试退出码 0（recorder + gateway）
- [ ] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` 退出码 0
- [ ] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0

## Deferred But Adjudicated

（无——预设不延期。）

## Non-Blocking Follow-ups

- zip 压缩级别配置化。
- 对账 runner 接入 CI 门禁。

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent:
- Evidence:

Follow-up:
