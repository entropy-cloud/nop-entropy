# 2663 nop-jar-patch 共享 fixtures 与测试向量计划（Roadmap WI10）

> Plan Status: active
> Last Reviewed: 2026-12-23
> Source: [nop-jar-patch-roadmap.md](../backlog/nop-jar-patch-roadmap.md)（WI10/WI16）；[nop-artifact-patch-design.md](../design/nop-artifact-patch/nop-artifact-patch-design.md)（§4 线格式、§10.4 测试契约 5）
> Related: [2662 Wave 0 计划](2662-nop-jar-patch-wave0-evidence-and-decisions.md)

## Purpose

把设计中的 manifest 示例、合法/非法 fixture 与 canonical 字节/manifest 摘要/Ed25519 签名测试向量整理为共享 fixtures 计划并锁定，作为线格式冻结证据（设计 §十四-10：「schema/fixture 是线格式冻结前提」）。本计划锁定**清单与生成/存放约定**；fixture 文件本体随 Wave 1 WI16 实现时入库。

## Current Baseline

- 设计 §4.3/§4.7/§8.3 已定义 manifest 不变量、canonical JSON 与签名输入；schema 文件 `ai-dev/design/nop-artifact-patch/nop-artifact-patch-manifest.schema.json`（JSON Schema 2020-12）已存在。
- Wave 0 普查（census F1–F6）提供真实索引文本与布局样本作 fixture 素材。
- 仓库内尚无 `nop-jar-patch` 代码与 fixture 目录。

## Goals

- 锁定合法 fixture 清单（12 类）与非法 fixture 清单（16 类，覆盖 roadmap WI16 全部对抗语料）。
- 锁定测试向量（canonical 字节、manifest digest、Ed25519 签名）的生成方式与存放布局。
- 锁定 fixture 使用的验收规则：任何实现必须逐字节通过共享 fixture 套件（§10.4-5）。

## Non-Goals

- 不在本计划内编写 fixture 文件本体或产品代码（Wave 1）。
- 不做性能/崩溃恢复类 fixture（WI38/WI49 各自计划自带）。

## Scope

### In Scope

- fixture 目录布局与命名约定（nop-jar-patch-core 模块 test resources 下的 `fixtures/` 目录，Wave 1 创建）。
- 合法/非法 fixture 清单、测试向量清单、生成脚本入口约定。

### Out Of Scope

- 具体解析器实现与测试代码。

## Execution Plan

### Phase 1 - 清单与约定定稿（本计划主体）

Status: completed
Targets: 本计划文件

- Item Types: `Decision`

- [x] 合法 fixture 清单（见下）
- [x] 非法 fixture 清单（见下）
- [x] 测试向量与存放约定（见下）
- [x] 经独立子 agent 评审无 Blocker（评审结论见 Closure）

Exit Criteria:

- [x] 清单覆盖 roadmap WI16 全部语料类目
- [x] 每类 fixture 有稳定命名与预期结果（接受/拒绝 + 错误码）
- [x] `ai-dev/logs/2026/12-23.md` 已记录

### Phase 2 - fixture 本体入库与共享套件运行（Wave 1 WI16 执行时）

Status: in progress（16 bad + ok/empty-diff + vectors 已入库共享套件绿；plain 系列合法 fixture 文件与 oversized-manifest 文件形态随 Wave 2 blob ops 补齐）
Targets: nop-jar-patch-core 模块的 `src/test/resources/fixtures/`（Wave 1 创建）

- Item Types: `Feature`

- [ ] 按 Phase 1 清单生成 fixture 文件与向量
- [ ] 共享套件（canonical 重序列化逐字节一致 + 摘要向量一致 + 非法逐类拒绝）随 `nop-jar-patch-core` 测试运行

Exit Criteria:

- [ ] Phase 1 清单逐类有文件与测试
- [ ] `check-plan-checklist.mjs --strict` 退出 0

## Fixtures 清单（锁定）

### 合法 fixture（接受，`ok/<name>/`：`manifest.json` canonical + `blobs/` + 期望 `manifest.sha256`）

| 名称 | 覆盖 |
|---|---|
| `plain-add` | 单 FILE add，blob 随包 |
| `plain-remove` | remove，无 blob |
| `plain-replace` | replace，blob 随包 |
| `nested-modify` | 父 `nested` op + 子 artifact 树（子非空 ops） |
| `nested-add` | `base:null` 新增嵌套容器 |
| `nested-replace-all-child` | 子 artifact `replace-all` |
| `replace-all-root` | 根 artifact `replace-all` 独占 ops |
| `empty-diff` | `ops:[]` 且 `base==target`（raw/logical 全等） |
| `empty-base-add` | `baseSet.count=0`，顶层新增 artifact |
| `serialization-only` | logical 相同 raw 不同（ops 非空 replace） |
| `multi-artifact` | 两个顶层 artifact（一改一未触及） |
| `merge-serial` | A→B + B→C 合并结果（roadmap WI10 合并样例） |

### 非法 fixture（拒绝，`bad/<name>/`：payload + 期望错误码）

| 名称 | 错误码（设计 §9/§4.3） |
|---|---|
| `zip-slip-path`（op path 含 `..`/绝对/反斜杠） | `NJP-ENTRY-PATH-UNSAFE` |
| `duplicate-entry-name`（blobs 或 jar 内重名） | `NJP-ENTRY-DUPLICATE` |
| `zip-bomb-ratio`（超 1000:1） | `NJP-LIMIT-RATIO` |
| `nested-too-deep`（深度 >4） | `NJP-LIMIT-DEPTH` |
| `oversized-manifest`（>32 MiB） | `NJP-LIMIT-MANIFEST` |
| `json-too-deep`（JSON 嵌套 >64） | `NJP-LIMIT-DEPTH-JSON` |
| `integer-overflow`（超 signed 64-bit / 指数形式） | `NJP-JSON-NUMBER` |
| `duplicate-json-key` | `NJP-JSON-DUPLICATE-KEY` |
| `float-number`（非整数） | `NJP-JSON-NUMBER` |
| `unknown-field-non-root` | `NJP-SCHEMA-UNKNOWN-FIELD` |
| `unknown-field-root-non-x` | `NJP-SCHEMA-UNKNOWN-FIELD` |
| `bad-hex`（大写/长度≠64） | `NJP-HEX-INVALID` |
| `path-collision-exact`（顶层 path 精确重复） | `NJP-PATH-COLLISION` |
| `path-collision-fs-fold`（大小写折叠冲突顶层 path） | `NJP-PATH-COLLISION` |
| `path-reserved-control`（顶层 path 首段 `.nop-jar-patch`） | `NJP-PATH-RESERVED` |
| `path-ownership-sidecar`（path + `.sha256` 撞另一 artifact） | `NJP-PATH-OWNERSHIP-CONFLICT` |
| `empty-ops-target-mismatch`（不变量 7 双向各一） | `NJP-MANIFEST-INVARIANT` |
| `orphan-nested-artifact`（未变化的嵌套被列为子节点） | `NJP-MANIFEST-INVARIANT` |
| `long-nested-id`（超路径限额 4096B） | `NJP-LIMIT-PATH` |
| `blob-missing`（add target.raw 不在 blobs） | `NJP-BLOB-MISSING` |
| `blob-orphan`（blobs 有未被引用 key） | `NJP-BLOB-ORPHAN` |
| `signature-algorithm-unknown` | `NJP-SIGNATURE-ALGORITHM` |
| `signature-key-id-mismatch` | `NJP-SIGNATURE-KEY-ID` |
| `signature-no-pubkey` | `NJP-SIGNATURE-UNVERIFIED` |
| `bad-envelope-extra-field`（信封五字段外多字段） | `NJP-SIGNATURE-ENVELOPE` |
| `bad-envelope-fields`（version≠1 / format 错 / keyId 非小写 64 hex / signature Base64 解码≠64B，组合负例） | `NJP-SIGNATURE-ENVELOPE` |

（错误码命名说明：错误码注册表已回填设计文档 §9.3.1（SSOT：`JarPatchErrors` ↔ 设计双向同步）；`NJP-JSON-NUMBER` 一码覆盖非整数/指数/超 64-bit 两类 fixture 为可接受。签名相关三码在设计 §8.3 已有权威定义。）

### 测试向量（`vectors/`）

| 向量 | 内容 | 生成约定 |
|---|---|---|
| `canonical-bytes` | 同一逻辑 manifest 的 canonical 字节（无结尾换行、键序、转义规则 §4.2） | 由 `LogicalDigester`/`Writer` 生成；向量文件存 expected bytes hex；**首个输入锚为设计 §4.3 的 manifest 示例（占位 hex 替换为真实值）** |
| `manifest-digest` | canonical manifest SHA-256 | 生成脚本 `fixtures-gen`（Wave 1，core test sources）一次性产出并提交 |
| `logical-digest` | `nop-jar-logical-v1` 容器逻辑摘要（含 nested/重排/重压缩不变用例） | 用 census 样本（`boot411-jar-default.jar`）派生小型 fixture 容器 |
| `set-digest` | `nop-jar-set-v1` 集合摘要（含部署映射、空 base） | 同上 |
| `ed25519-signature` | 固定测试私钥（仅测试用）+ signedInput + 64B 签名 Base64 | `sign` 流程生成；私钥入库为测试资产并在 README 声明永不用于生产 |

## Closure Gates

- [x] Phase 1 清单经独立评审无 Blocker
- [x] 清单与设计 §4.3 不变量、§8.3 信任、§8.4 限额逐条对得上（错误码**语义映射**完整；错误码注册表已回填设计文档 §9.3.1，2664 Phase 1 完成）
- [ ] Phase 2 完成后：fixture 全部入库且共享套件绿（Wave 1 验收，不阻塞本计划 Phase 1 锁定）

> 说明：本计划 Phase 1 为文档裁定（线格式冻结证据），Phase 2 属 Wave 1 WI16 执行面；本计划保持 `active` 直至 Phase 2 收口。

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- Boot 2.x 形态 fixture：不制作（census Open Questions 已裁定不支持）。

## Closure

Status Note: Phase 1（清单与约定）已锁定；Phase 2 随 Wave 1 WI16 执行。
Completed: （Phase 2 未完成，计划保持 active）

Closure Audit Evidence:

- Reviewer / Agent: plan-reviewer-2663（独立子 agent，2026-12-23）
- Evidence: 结论「可锁定 Phase 1」附条件 M1/M2 已修复（补 `path-collision-exact`；错误码改为 provisional SSOT 声明）；Minor m1–m5 已全部采纳（json-too-deep、integer-overflow、信封组合负例、manifest 示例向量锚、签名负例拆行）；核对通过项含 WI16 语料 16 类逐条对照与 §8.4 限额映射。
