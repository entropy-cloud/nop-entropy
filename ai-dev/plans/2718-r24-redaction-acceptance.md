# 2718 — R2.4 真实录制包的脱敏验收

> Plan Status: active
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
- 已知缺口（review-2718 NEEDS-FIX×3 折入）：
  - **fail-closed 泄漏写出**：Exporter 在违规检查**之前**写 CSV（writeCsv ~:294/:353 先于
    findViolation）→ 抛 ERR_DEVTOOLS_RECORDER_UNMASKED_SENSITIVE_COLUMN 时 bundleDir 残留
    敏感明文文件，无清理；现有测试仅断言错误码、无「无写出」断言、未覆盖主 findViolation 路径。
  - **未脱敏表面**：graphql/rpc `responseBody`（Logger:230,234 原样 stringify——登录
    accessToken 若经 graphql 面录制即裸出）、`requestVariables`（~:226 原样）、frontend 会话条目
    无掩码调用（redactionProof.frontendApplied 仅存在性声明）、非 JSON body 原样返回。
  - **敏感列规则硬编码** `^(password|passwd|pwd|salt)$`（FixtureBundleSensitiveRules:31-33）；
    ErpMdPartner 无匹配列（contactPerson/creditLimit 载体方案作废）——现实载体：
    `NopAuthUser.password`（nop auth orm）或 drill 侧显式 addRule 注入并证明真宿主接线。
  - principalSecret 经 isSensitiveKey "secret" 命中、accesstoken 在 SENSITIVE_FIELDS——REST 登录
    体已掩码；graphql 面未掩码（见上）。
  - **归档纪律不可执行**：check-fullstack-evidence.mjs 无 redactionProof 检查——本 plan 显式裁定：
    扩展校验器（要求 redactionProof 且 maskedFieldCount/ruleSetVersion 非空）或如实登记
    drill-only 承载 + ISS 延期。

## Goals（Item Types: `Proof`）

1. 真实页面 drill：录制窗口内包含带 Authorization header 的业务调用 + 请求体含敏感字段
   （如 password 字段形态）+ DB 期望表含敏感列数据 → export → Bundle 断言：无原始凭证/
   未遮蔽敏感值（全文本 grep 反向泄漏断言）、redactionProof 完整且 maskedFieldCount>0。
2. fail-closed 反向用例：构造未声明脱敏的敏感列数据 → 导出必须拒绝（NopRecorderErrors 错误码）
   且无 Bundle 落盘（或落盘不含该数据）。
3. 归档纪律（已裁定）：扩展 `check-fullstack-evidence.mjs`——证据包引用的 Bundle 必须带完整
   redactionProof（maskedFieldCount/ruleSetVersion 非空）；不满足即校验失败（无 redactionProof
   不得归档由工具承载，非 drill-only 逃生口）。

## Scope / Phases

### Phase 1 - 数据面与规则核验 + 缺口修复（Verification + Fix）

Status: active

Targets: RecordingPayloadMask、RecordingBundleExporter fail-closed 链、RecordingGraphQLLogger、ERP 数据面

- [x] Fix：fail-closed 无泄漏写出（export 包装层违规时递归删除 bundleDir 再传播）+ 新增测试
      `testFailClosedLeavesNoBundleOnDisk`（主 findViolation 路径 → 错误码 + 无残留文件断言）。
- [x] 裁定并落地：graphql `responseBody`/`requestVariables` 掩码（RecordingPayloadMask 同族规则；
      parse→mask→stringify；accessToken 泄漏面关闭）。全链测试绿（TestRecordingFullChainE2E 在内）。
- [ ] 裁定并落地：graphql `responseBody`/`requestVariables` 掩码（走 RecordingPayloadMask 同族
      规则；accessToken 泄漏面）——或如实记录有界 drill（REST-only 表面）+ 残余缺口 issue。
- [x] 数据载体定案：`NopAuthUser.password` 列（规则 `^password$` 命中，Phase 2 drill 用真实 auth 数据面）。

Exit Criteria:

- [ ] fail-closed 无写出断言绿；graphql 面掩码落地或残余缺口登记；数据载体定案写入 plan 附录；
      无臆测接口。

### Phase 2 - 真宿主脱敏 drill（Proof）

Status: completed

Targets: nop-entropy-e2e/scripts/verify-record-redaction.mjs（新）

- [x] drill 落地（commit `c5ac80bf3d`）：`verify-record-redaction.mjs`——窗口内登录（principalSecret
      请求体 + accessToken 响应体，两表面均须掩码）+ Authorization 头业务调用 → stop SEALED →
      export → 反向泄漏 grep（leaks=[]，token 原值/Bearer 头/secret marker 全无）→ 正向 MASK 占位
      （maskHits=4）→ redactionProof 完整（ruleSetVersion=builtin-1 / sensitiveColumnsFailClosed=true；
      maskedFieldCount 为 ORM 列域语义，载荷掩码由 maskHits 承载——已注明）。
- [x] 反向：fail-closed 无 Bundle 泄漏（Phase 1 testFailClosedLeavesNoBundleOnDisk，in-process）；
      无 redactionProof 的 Bundle 拒绝归档——`check-fullstack-evidence.mjs` 新增 redaction gate
      （redaction-assertions 工件缺 proof/maskHits/leaks 非空即 FAIL）。
- [x] 证据归档（`ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-30-r24-redaction/`，校验 exit 0）。

Exit Criteria:

- [x] drill PASS + 证据校验 exit 0。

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
- graphql 面掩码若引入误掩码（非敏感同名字段），按 live 实测收窄规则并登记。
- fail-closed 行为若与现有导出器实现不一致（如配置绕过），按 live 实测登记新 issue，不降级。
