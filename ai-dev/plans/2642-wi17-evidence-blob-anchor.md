# 2642 WI17 分析产物证据存储对齐（内容寻址证据层 + 跨仓 provenance 锚）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/deep-analysis-roadmap.md` WI17（M5：与 nop-app-kms 内容寻址 blob 存储打通，跨仓统一 provenance 层）；Owner design: `ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md` §4.4（指纹 manifest 供外部锚点协议消费）
> Related: 依赖 WI16（2641）；上游 WI10（2619 graphFingerprint）
> Review: 第 1 轮独立对抗性审查完成（2026-12-19，verdict PASS，3 Minor 全吸收）：①subHash 载荷不得复用指纹 4 字段序列化（缺 moduleId/version/resolved——5 列唯一键中同 4 字段的重复对删一不减哈希），payload 含 moduleId+resolved，设计文档钉死；②resolved/unresolved 过滤显式：sources.subHash 仅计 resolved=true 边（load-failure 组 resolved=false 不入 sources，经 getGraphGaps 披露——与指纹口径一致）；③规范化序列化钉死（排序键+UTF-8+无空白），空图 fingerprint=null 时 manifestSha256 对 null-payload 常量哈希不 fail；extractorId 实际值域核对（flux-view-v1 非 flux-view-edge-v1；WI16 external-import-v1 未落地前测试 (c) 以 2641 依赖为条件）。

## Purpose

把统一图的分析证据（图指纹 manifest + 导入/索引产物摘要）固化为**内容寻址证据工件**
（sha256 锚 + 可复验 payload），并定义与外部内容寻址 blob 存储（nop-app-kms）的对齐契约。
外部仓锚点协议采用 deep-nop-analysis-design.md §4.4 已声明的 absent/matched/stale 三态。

## Current Baseline

（2026-12-19 live 核对）

- **外部依赖事实**：`nop-app-kms` 为独立产品仓，**不在本 worktree**（nop-credential 的 KMS
  是凭证密钥托管，与 nop-app-kms 无关——`docs-for-ai/03-modules/nop-credential.md:18` 命名
  澄清）。跨仓对接无法在本仓内以真实存储验证。
- 仓内既有：`NopCodeIndex.graphFingerprint`（WI10 全图 sha256）+ `getGraphFingerprint` 查询
  （fingerprint + extractors）；`DigestHelper.sha256Hex` 惯例（CodeIndexService :1991 等）；
  exportIndex/ExportResultDTO 产物面（CodeIndexService :2404）。
- WI16（2641）导入边 extractorId=external-import-v1——外部分析事实已在图内，证据工件应覆盖
  导入源摘要。

## Goals

- 仓内：`getEvidenceManifest(indexId)`——内容寻址证据清单：graphFingerprint、extractors、
  各外部导入源（extractorId 分组边集合的子哈希）、manifest 自身 sha256（payload 规范化序列化）。
  幂等：同图同 manifest。
- 契约：设计文档定义 blob 对齐协议（锚 = manifestSha256；payload = manifest JSON；三态判定
  规则 absent/matched/stale 供外部仓实现）。
- 跨仓对接本体由 nop-app-kms 仓实现（successor ownership——本仓提供契约与锚，不代写外部仓代码）。

## Non-Goals

- 在本仓实现 nop-app-kms 客户端或其 blob 存储；二进制产物存储（首版仅 JSON manifest）；
  WI16 导入格式变更。

## Scope

### In Scope

- nop-code-service：`getEvidenceManifest(indexId)` BizQuery + JUnit（幂等/覆盖导入源/锚稳定）。
- 设计文档：`ai-dev/design/nop-deep-analysis/evidence-blob-alignment-design.md`（锚协议 +
  三态判定 + nop-app-kms 对接责任边界）。
- Owner doc：nop-code.md WI17 段。

### Out Of Scope

- nop-app-kms 侧实现（successor）；manifest 持久化列（getEvidenceManifest 现算，锚即内容寻址
  无需存储）。

## Execution Plan

### Phase 1 - 证据 manifest + 锚协议

Status: completed
Targets: `NopCodeResourceGraphBizModel`、JUnit、设计文档

- Item Types: `Feature`、`Decision`

- [x] `getEvidenceManifest(indexId)`：`{ graphFingerprint, extractors, sources:[{extractorId, edgeCount, subHash}], manifestSha256 }`；sources.subHash 载荷 = fromPath/toPath/edgeType/deltaLayer/**moduleId/resolved**（审查 ①：5 列键对齐）且仅 resolved=true 边（审查 ②）；payload 规范化序列化（排序键+UTF-8+无空白，审查 ③）后 sha256；空图（fingerprint=null）不 fail（null-payload 常量哈希）；index 不存在 fail-fast；@Auth(roles="admin") 对齐同族查询
- [x] JUnit：(a) manifestSha256 幂等（两次查询一致）；(b) 图边变更 → manifestSha256 变化；(c) WI16 导入边入 sources（extractorId 分组）；(d) 缺 index fail-fast
- [x] 设计文档：锚协议 + 三态判定（absent=无锚；matched=锚相等；stale=锚不等）+ subHash 载荷字段清单与规范化序列化规格（钉死跨 JDK 稳定）+ nop-app-kms 对接责任边界（外部仓消费本锚）
- [x] Owner doc：nop-code.md WI17 段

Exit Criteria:

- [x] 测试 (a)–(d) 全绿，既有测试零回退
- [x] 设计文档落 `ai-dev/design/nop-deep-analysis/`
- [x] `ai-dev/logs/` 对应日期条目已更新

## Closure Gates

- [x] focused verification：新增测试全绿 + 既有测试零回退
- [x] 无静默降级；锚协议三态判定成文
- [x] Owner docs 已同步
- [x] 独立子 agent closure-audit 已完成并记录证据
- [x] Anti-Hollow Check：getEvidenceManifest 被查询面暴露且 sources 覆盖 WI16 导入边
- [x] nop-ib `check`/`test` 通过（nop-code-service）
- [x] `check-doc-links --strict` exit 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <plan-file> --strict` 退出码 0

## Deferred But Adjudicated

### nop-app-kms 跨仓 blob 打通本体

- Classification: `moved to explicit successor ownership`
- Why Not Blocking Closure: nop-app-kms 为独立产品仓、不在本 worktree（nop-credential.md:18 命名澄清），本仓不可实现亦不可验证对接；本 plan 交付仓内实质（内容寻址锚 + 协议契约），对接由外部仓消费本锚协议落地——非 silent downgrade，successor 路径显式
- Successor Required: `yes`
- Successor Path: nop-app-kms 仓（消费 `ai-dev/design/nop-deep-analysis/evidence-blob-alignment-design.md` 锚协议）

## Non-Blocking Follow-ups

- manifest 持久化与增量（边集大时现算成本）；二进制产物锚。

## Optional Sections

（暂无）

## Closure

Status Note: WI17 落地——getEvidenceManifest 内容寻址证据清单（subHash 载荷含 moduleId/resolved、仅 resolved=true、规范化序列化钉死、空图常量锚）+ 锚协议设计文档（三态判定 + nop-app-kms successor boundary）。独立 closure audit 全门 PASS（CLOSURE_APPROVED）。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: 独立 closure audit 子 agent（fresh session），2026-12-20
- Evidence:
  - 代码门 PASS：getEvidenceManifest :537-601 逐项核（Auth/requireIndex/TreeMap 分组/subHash 六字段载荷/仅 resolved=true/空图安全）
  - 测试门 PASS：TestEvidenceManifest (a) 幂等 (b) 变更敏感 (c) 分组含 expr-ref-v1 (d) fail-fast
  - 工具门 PASS：checklist --strict exit 0；doc-links --strict exit 0；hollow-scan 0 findings
  - Docs/Deferred PASS：nop-code.md:236 吻合；设计文档记录载荷字段/三态/责任边界；唯一 deferred（nop-app-kms 对接）为真实外部仓缺失的 successor ownership（nop-credential.md:18 澄清佐证）
  - 审计 Minor：addOrderField 全 false（asc）与 plan 2638 裁定一致，幂等测试证实稳定
  - CLOSURE_APPROVED
