# 2718 — R2.4 真实录制包的脱敏验收

> Plan Status: draft
> Plan ID: 2718
> Date: 2026-12-30
> Roadmap: ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md R2.4（deps R2.2 ✓ closed）
> Owner doc: docs-for-ai/03-modules/nop-devtools-recorder.md（masking/redaction 段）；RecordingPayloadMask

## Purpose

用同时含认证头/cookie/token 与至少一个敏感业务字段的真实页面录制，检查导出的 Bundle：
不含原始凭证或未遮蔽敏感值；manifest 的 `redactionProof` 完整；在未声明脱敏的敏感列上导出应
fail-closed。正向脱敏与反向泄漏用例都有自动断言；没有脱敏证明的 Bundle 不得归档、作为证据或
进入后续 e2e 回放。

## Baseline（已核验事实）

- `RecordingPayloadMask`：SENSITIVE_HEADERS + SENSITIVE_FIELDS（password/token/authorization 等
  全词小写），掩码保留键结构（filter 的 maskHeaders/maskBody 已在 R1/R2 链路生效，测试
  bufferedBodyCapturedAndMasked 覆盖）。
- `RecordingBundleExporter.java:440-448`：`redactionProof`（frontendApplied/backendApplied/
  ruleSetVersion/maskedFieldCount/maskedTableColumns/sensitiveColumnsFailClosed）已写入 manifest；
  期望表同样过敏感列扫描（:297）；fail-closed：未标记脱敏的敏感列导出即抛
  `NopRecorderErrors.java:33`（:352）。
- R2.3 roundtrip drill 基础设施可复用（页面录制 + export + ReplayDriver）。
- 已知缺口：真实页面录制的 **登录请求体含 principalSecret**（登录在 record.start 之前发生则不
  入 Bundle；若窗口内含登录/带 token 调用则必须被掩码——验收点）；敏感业务字段的实际数据面
  （ERP partner 无明显敏感业务列——用 contactPerson/creditLimit 之类承载"敏感业务字段"语义，
  或用 fail-closed 反向用例构造）。

## Goals（Item Types: `Proof`）

1. 真实页面 drill：录制窗口内包含带 Authorization header 的业务调用 + 请求体含敏感字段
   （如 password 字段形态）+ DB 期望表含敏感列数据 → export → Bundle 断言：无原始凭证/
   未遮蔽敏感值（全文本 grep 反向泄漏断言）、redactionProof 完整且 maskedFieldCount>0。
2. fail-closed 反向用例：构造未声明脱敏的敏感列数据 → 导出必须拒绝（NopRecorderErrors 错误码）
   且无 Bundle 落盘（或落盘不含该数据）。
3. 归档纪律：无 redactionProof/redactionProof 不完整的 Bundle 被证据链路拒绝（evidence 校验器
   或 drill 断言承载）。

## Scope / Phases

### Phase 1 - 数据面与规则核验（Verification）

Status: active

Targets: RecordingPayloadMask、RecordingBundleExporter fail-closed 链、ERP 数据面

- [ ] 核验 fail-closed 触发链（in-process：导出含未标记敏感列的期望表 → 断言错误码 + 无写出；
      现有测试覆盖程度核对，缺则补）。
- [ ] 确定 drill 的敏感业务字段载体（哪个字段/列 + 期望表数据形态）。

Exit Criteria:

- [ ] fail-closed in-process 断言绿；数据载体写进 plan 附录；无臆测接口。

### Phase 2 - 真宿主脱敏 drill（Proof）

Status: planned

Targets: nop-entropy-e2e/scripts/verify-record-redaction.mjs（新）

- [ ] drill：页面录制（窗口内 Authorization 业务调用 + 敏感字段请求体 + 敏感列写入）→ stop →
      export → 断言：全 Bundle 文本无原始凭证/敏感原值（反向泄漏 grep）；redactionProof 完整
      （ruleSetVersion/maskedFieldCount/sensitiveColumnsFailClosed）；正向掩码值存在。
- [ ] 反向：fail-closed 导出用例（无 Bundle 泄漏）+ 无 redactionProof 的 Bundle 拒绝归档断言。
- [ ] 证据归档（`ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r24-redaction/`）。

Exit Criteria:

- [ ] drill PASS + 证据校验 exit 0。

### Phase 3 - 收口

Status: planned

- [ ] roadmap R2.4 勾选（closure audit 后）；`check-doc-links --strict` exit 0；daily log；
      独立 closure audit。

## Closure Gates

- [ ] 全部勾选 + checklist --strict exit 0
- [ ] 正向脱敏 + 反向泄漏断言都为自动断言
- [ ] fail-closed 反向用例实证（无泄漏写出）
- [ ] 独立子 agent closure audit + evidence 校验 exit 0

## Deferred But Adjudicated

（无。）

## Non-Blocking Follow-ups

- ISS-0002 有机 SPA 交互捕获（本 plan 沿用注入 bundle 同源非 SPA 页面法）。

## Closure

Status Note: 未关闭。

Closure Audit Evidence:

- Reviewer / Agent:（closure 后填写）
- Evidence:

## Optional Sections

### Risks And Rollback

- 敏感列构造污染 ERP 数据：写入用可辨识测试标识，drill 末尾 clearEntity 清理。
- fail-closed 行为若与现有导出器实现不一致（如配置绕过），按 live 实测登记新 issue，不降级。
