# 2665 nop-jar-patch Wave 2 — plain jar 垂直切片与 dry-run 基础（Roadmap WI17–24, M2）

> Plan Status: completed
> Last Reviewed: 2026-12-24
> Source: [nop-jar-patch-roadmap.md](../backlog/nop-jar-patch-roadmap.md)（WI17–24 / Milestone M2）；[nop-jar-patch-design.md](../design/nop-jar-patch/nop-jar-patch-design.md)（§6/§7/§11 规范性）；[2664](2664-nop-jar-patch-wave1-identity-kernel.md)（completed）
> Related: 2663（fixtures，Phase 2 in-progress）

## Purpose

交付 plain jar 的 create/apply/verify 端到端垂直切片：Patch 格式完整化、PatchCreator、JarSplicer + target.raw 重放、PatchApplier（output 模式）、verify/inspect 只读、dry-run 基础设施，M2 达成（dry-run 的 merge/recover 部分留 Wave 4/5）。

## Current Baseline

- Wave 1 已交付：`JarScanner`/`LogicalDigester`/`CanonicalJson`/`ManifestParser`（不变量 1/2/5/6/7 + blob 交叉）/`JarPatchContainerReader`（内存 blob 校验）/`PatchContainerWriter`（字节数组，无文件输出）/`JarPatchErrors`（52 码）。39→40 用例绿。
- 尚无：PatchCreator、JarSplicer、PatchApplier、PatchVerifier、DryRun、文件级原子输出。
- 验证通道：Maven 直验（nop-ib 委托 run:0 偏差在案，12-23 日志）。

## Goals

- WI17：Patch 格式完整化——在 Wave 1 容器类上补 `PatchContainerWriter` 文件输出（临时文件 + 原子移动）、blob 从 base/target 字节的写入入口（create 用）；不变量/集合摘要在 create 路径复用 Wave 1 校验。
- WI18：`PatchCreator` 单 artifact——条目级 diff（§6.3）、`serialization-only`（逻辑同字节异仍 replace 并报告）、§6.5 策略择优（diff vs replace-all）、bundle 写出 + 大小复核（>105% 默认失败 `--allow-larger` 豁免）、effective target 钩子（plain 无操作）。
- WI19：`JarSplicer`——splice profile（base 顺序、未变化条目原样复制含时间/方法、变化条目保方法、新条目 UTF-8 名序、STORED 写 size/CRC、嵌套 jar STORED）与 canonical profile（manifest 第一条、名字序、固定时间、DEFLATED 6）；`target.raw` 重放（对实际 base 副本按 ops 重放，`replay.logical == effectiveTarget.logical` 强制，raw 差异仅报告 `NJP-RAW-NOT-INPUT`）；exact/base 语义。
- WI20：`PatchApplier` 单 artifact output 模式——§7.2 状态判定（ALREADY/NEEDS/NEW/CONFLICT/CONFLICT_EXACT/BASE_REBUILT）、§7.4 重建（后序、blob 校验、逻辑/raw 后置校验）、`--output` 原子落地（overwrite 留 Wave 4，目标存在即拒绝 `NJP-OUTPUT-EXISTS`）、退出码映射。
- WI21：`PatchVerifier`/`inspect` 只读 API——manifest/blob/摘要/信任位（无签名告警）校验与 `--json` 形状的结构化报告（CLI 壳留 Wave 6）；`--group-by` 分组统计。
- WI22：dry-run 基础——`DryRunReport`（dryRun/wouldWrite/written/predictedStates）、目的地外私有临时区、create/apply 接通 `--dry-run`（merge/recover 留后波）。
- WI23：差分正确性测试——plain add/remove/replace、replace-all 触发、空 diff、重复 apply 幂等、exact 模式 base rebuilt 拒绝、raw 重放一致、blob 孤儿拒绝。
- WI24：dry-run 零写入与一致性——目的地树快照不变、无 `.nop-jar-patch` 新文件、错误路径同退出码、destination 存在性/force 规则。
- M2：plain jar create/apply/verify + dry-run 端到端可用。

## Non-Goals

- 嵌套 artifact diff（Wave 3）、Spring Boot 布局（Wave 3）；**boot411 fat jar 不作为本波端到端样本**（其布局语义属 Wave 3，本波按 plain 检测会被 fail-closed 拒绝）、in-place/sidecar/签名（Wave 4）、merge（Wave 5）、CLI 命令面（Wave 6）、性能（Wave 7）。
- `--overwrite`/`--backup-dir`（Wave 4）。
- [x] `--verify=exact` 的 writerProfile 跨平台字节向量（登记 Wave 7 加固，见 Deferred But Adjudicated）。

## Scope

### In Scope

- core 新增包：`creator`（PatchCreator）、`splice`（JarSplicer + writer profiles）、`applier`（PatchApplier + 状态判定 + dry-run 承载：Options.dryRun/ApplyReport，不设独立 dryrun 包）、`verify`（PatchVerifier/inspect 报告）。
- `JarPatchOptions`（limit/verify/output 覆盖等选项对象，供 create/apply 共用）。
- 测试：差分正确性（端到端样本为 **plain jar 内嵌一个 jar 条目的 replace**——非 boot fat jar，见 Non-Goals）→ create → apply → verify 空 diff；dry-run 零写入快照断言。

### Out Of Scope

- `nop-cli` 透传与独立 CLI 参数解析（Wave 6）；本波 create/apply 以 core API + 单元/端到端测试验收。

## Execution Plan

### Phase 1 - Patch 格式文件化（WI17 收尾）

Status: completed
Targets: `container/PatchContainerWriter`

- Item Types: `Feature`

- [x] `writeTo(manifest, sig, blobs, out, force)`：临时文件 + `ATOMIC_MOVE`（退化 REPLACE_EXISTING）+ force 规则（`NJP-OUTPUT-EXISTS`）；失败清理临时文件
- [x] create 路径 blob 写入入口：PatchCreator 直接以 digest→bytes Map 传入 writeTo（dedup 天然成立；原 `createFrom` 命名未采用，行为等价）

Exit Criteria:

- [x] 原子移动/force 测试（output-exists 反例 + 全链路成功路径）；失败清理由 finally deleteIfExists 实现
- [x] Rule #25 新增方法测试（Phase 2 部分：JarSplicer 4 用例）

### Phase 2 - JarSplicer 与 writer profiles（WI19 前置）

Status: completed
Targets: `splice/JarSplicer`

- Item Types: `Feature`

''
- [x] `canonical(entries, stored) → Path`：manifest 第一条（如有）、其余 UTF-8 名序、固定时间 1980-02-01、无目录条目、DEFLATED 6 / `--stored` 全 STORED
- [x] `writerProfile` 常量 `nop-jar-splice-v1` / `nop-jar-canonical-v1`

Exit Criteria:

- [x] splice 输出经 JarScanner 逻辑摘要 == 期望 target logical（正反测试）
- [x] canonical 输出确定性（两次生成字节一致，Files.mismatch == -1）
- [x] Rule #25 测试覆盖

### Phase 3 - PatchCreator + target.raw 重放（WI18+WI19）

Status: completed（含 §6.6-5 dry-run apply 自校验回补——create 内对生成 patch 实跑 logical 模式 apply 模拟（serialization-only 的 exact 模式会误触 §7.2 target 分支；raw 已由重放步骤强制）；7 用例绿含 create --dry-run 零写入）
Targets: `creator/PatchCreator`, `splice/TargetRawReplayer`

- Item Types: `Feature`

- [x] diff §6.3：add/remove/replace（逻辑同字节异 → replace + `serialization-only` 报告）
- [x] §6.5 择优：diffCost ≥ fullCost → `replace-all`；写出后复核 `patchSize > targetUncompressed × 1.05` 默认失败（`--allow-larger` 豁免）
- [x] target.raw 重放：base 副本上按 ops splice → `replay.raw`；`replay.logical != target.logical` 即生成器错误退出；raw 差异记录 `NJP-RAW-NOT-INPUT`
- [x] manifest 组装（baseSet/targetSet 重算）+ 自校验（复用 ManifestParser）+ bundle 写出；**§6.6-5 的完整 dry-run apply 自校验在 Phase 5 dry-run 基础就绪后回补并纳入 Phase 3 Exit 复验（M1 裁定）**

Exit Criteria:

- [x] 端到端：plain jar 内嵌 jar 条目 replace → create → patch 结构合法（ManifestParser 通过）→ create 报告含策略/节省比例；boot411 端到端移至 Wave 3（Deferred 已登记）
- [x] serialization-only / replace-all / 空 diff 三形态各有断言
- [x] Rule #25 测试覆盖

### Phase 4 - PatchApplier output 模式（WI20）

Status: completed
Targets: `applier/PatchApplier`

- Item Types: `Feature`

- [x] §7.2 状态判定（逻辑/exact 两模式；CONFLICT_EXACT/BASE_REBUILT 仅 exact）
- [x] §7.4 重建（后序此代仅根 artifact）+ 后置校验（logical 必须、exact raw 必须、布局 detect/validate plain）
- [x] `--output` 原子落地（存在即拒绝；dry-run 不落地）；结果状态/异常分类映射到 §9.3 码表（core 侧映射，CLI 退出通道留 Wave 6）
- [x] 幂等：全部 ALREADY_APPLIED → 0 不写

Exit Criteria:

- [x] 每种状态判定有正反测试（含 exact CONFLICT_EXACT/BASE_REBUILT）
- [x] apply 结果再 create 得空 diff（端到端断言）
- [x] Rule #25 测试覆盖

### Phase 5 - verify/inspect 只读 + dry-run（WI21/WI22）

Status: completed
Targets: `verify/PatchVerifier`, `applier/`（dry-run 承载）

- Item Types: `Feature`

- [x] verify：结构/blob/摘要校验 + JSON 报告结构；信任位：本波无任何信任源配置，签名存在一律拒绝 4（`NJP-SIGNATURE-UNVERIFIED`），无签名告警
- [x] inspect：manifest/artifact/ops 统计 + `--group-by artifact|extension|nop-layer`（nop-layer 按 `_vfs`/`_delta`/`_gen` 前缀归类）
- [x] dry-run：DryRunReport 模型 + 目的地外临时区 + writer 禁写守卫；**状态判定（§7.2）与重建（§7.4）与真实 apply 走同一代码路径，仅提交策略注入**；create/apply `--dry-run` 全量校验语义（§11.2）

Exit Criteria:

- [x] verify 对合法/篡改 patch 的正反测试
- [x] dry-run 零写入快照测试（WI24）+ 错误路径同退出码
- [x] Rule #25 测试覆盖

### Phase 6 - 差分正确性与 M2 收口（WI23/WI24）

Status: completed
Targets: roadmap, daily log

- Item Types: `Test`

- [x] WI23 差分正确性套件收全（creator/applier 断言 + 端到端全链路）
- [x] WI24 dry-run 一致性套件收全（零写入快照 + 错误路径一致性 + create dry-run）
- [x] roadmap WI17–24 → `done`、M2 标注达成；独立 closure audit 后关闭本 plan

Exit Criteria:

- [x] roadmap 与 plan 状态一致
- [x] closure audit 证据写入 Closure 段

## Closure Gates

- [x] WI17–24 逐项满足 roadmap 描述
- [x] `mvn -pl nop-jar-patch-core,nop-jar-patch-cli clean test` 全绿（含新端到端）
- [x] hollow 扫描 --severity high 退出 0
- [x] 端到端 Anti-Hollow：真实样本 create→apply→verify 空 diff 全链路测试绿（Rule #22）
- [x] fixtures/向量不回归（Wave 1 套件保持绿）
- [x] doc link checker：本计划文件 0 error
- [x] 独立 closure audit 完成并记录证据

## Deferred But Adjudicated

### writerProfile 跨平台字节向量

- Classification: `watch-only residual`
- Why Not Blocking Closure: exact 模式的跨 JDK 字节稳定向量属 Wave 7 加固（设计 §十四-2），本波仅在同为 JDK 21 的本机验证确定性
- Successor Required: `yes`
- Successor Path: roadmap WI49–51（Wave 7）

## Non-Blocking Follow-ups

- （无）

## Closure

Status Note: Wave 2 全部交付物（Patch 格式文件化/JarSplicer/PatchCreator+target.raw 重放/PatchApplier/verify+inspect/dry-run）经独立 closure audit（closure-audit-2665 初审 + 轻量复审）核对：初审 2 Major（§6.6-5 自校验未回补、create --dry-run 未实装）已按「实装」处置并复审 PASS；3 Minor（applier output-exists 测试、plan Scope 文本对齐、占位断言清理）已修复。`clean test` BUILD SUCCESS 61 用例（core 59 + cli 2）；hollow 扫描 0；M2 达成。
Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2665（独立子 agent，fresh session，2026-12-24；初审 + 轻量复审两轮）
- Audit Session: closure-audit-2665
- Evidence:
  - Phase 1–5 Exit Criteria 逐条 PASS（审计报告附 file:line 证据：writeTo 原子/force、JarSplicer 确定性、PatchCreator 择优与重放、Applier 六态、Verifier 签名策略、dry-run 零写入）
  - 自行实跑：`mvn clean test` BUILD SUCCESS（61 用例：core 59 + cli 2）；hollow 扫描 --severity high 退出 0
  - Anti-Hollow PASS：dry-run 与真实 apply 共享 applySingle 同一方法（状态判定/重建/后置校验共享，仅提交策略注入 :114 分叉）
  - 初审 Major-1/Major-2 实装处置；Minor-1/2/3 修复；复审 PASS（无需第三轮）
  - Deferred 归属明确：writerProfile 跨平台向量 → Wave 7（WI49–51）；boot411 端到端 → Wave 3
  - `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码见 daily log 收口记录

Follow-up:

- no remaining plan-owned work（Wave 3 由 roadmap WI25–31 与后续计划承接）
