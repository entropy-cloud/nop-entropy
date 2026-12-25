# 2670 nop-jar-patch Wave 10 更名 nop-artifact-patch（含 v2 线格式写出收口）

> Plan Status: completed
> Last Reviewed: 2026-12-25
> Completed: 2026-12-25
> Source: [roadmap Wave 10 header 与 WI65-68、WI58 裁定](../backlog/nop-artifact-patch-roadmap.md)、[设计 §9.3.1/§4.6](../design/nop-artifact-patch/nop-artifact-patch-design.md)、[v2 schema](../design/nop-artifact-patch/nop-artifact-patch-manifest-v2.schema.json)、[nop-refactor 模块文档](../../docs-for-ai/03-modules/nop-refactor.md)
> Related: [2669 wave9](2669-nop-jar-patch-wave9-recursive-containers-streaming.md)（v2 读侧裁定与 watch-only follow-up 承接源）、[2664 wave1](2664-nop-jar-patch-wave1-identity-kernel.md)
> 执行工具裁定（Wave 10 header，强制）：Java 类型/符号重命名必须经 nop-refactor rename（`nop-cli refactor rename preview|apply --symbol <fqn> --new-name <id> [--language java] <files...>`），包名/字符串/规则化机械改写经 nop-refactor rewrite（`nop-refactor preview|apply --rules <prefix> <files...>`，或 GraphQL `Refactor__previewRewrite|applyRewrite`）；每次 apply 保存 `RefactorResult` 的 `diff` 与 `verification`（`parseOk`、`symbolIntact`、`residualDiagnostics`、`nonApplied`）作为重构审计证据。nop-refactor 能力不覆盖的步骤（目录 git mv、pom.xml 坐标、文档移动/链接、README）单独列明并逐项复核；若某步本可由 nop-refactor 完成却手工做了，视为未按本计划执行。

## Purpose

把工具更名为 `nop-artifact-patch`（目录/模块/坐标/Java 包/主类/错误码前缀/线格式 format 名/补丁扩展名/CLI 命令名），并随更名首次落地 v2 线格式**写出**（`formatVersion: 2` + op `method` 字段落盘 + `format: "nop-artifact-patch"`，收口 WI58 的顺序裁定），旧 v1 `.njp` 包保持只读兼容，达成 Milestone M10。

## Current Baseline

以下数字均为 2026-12-25 在 live repo 用 `git grep -o` 实测：

- Wave 0-9（WI1-64）全部 `done`，M9 已达成（2026-12-25）；测试基线 core 195（+2 skipped）+ cli 9 = 合计 204 用例全绿（roadmap M9 行的「core 204 + cli 9」系合计口径误写，coordinator 已修正为合计口径）；core 测试类 36 个、cli 测试文件 4 个。
- **`io.nop.jarpatch`**：模块内 545 处（全部在 `nop-tools/nop-jar-patch/*/src`）；模块外仅 9 处，全部在 `ai-dev/backlog/nop-jar-patch-roadmap.md`、`ai-dev/design/nop-jar-patch/nop-jar-patch-design.md`、历史 plans 2664/2669（历史文本，不回写）。
- **`nop-jar-patch` 字符串**：全仓 383 处 / 70 个文件；模块内 89 处；设计目录 53 处；`docs-for-ai/` **0 处**（WI48 的 docs-for-ai 模块使用文档从未落地——coordinator 裁定 2026-12-25 将最小使用页 + INDEX 路由纳入本计划 Phase 3，收口该残留）；其余为历史 logs/plans/analysis。
- **`NJP-` 错误码前缀**：全仓 347 处；core `src/main` 78 处、core `src/test` 17 处、cli 0 处、README 9 处、设计文档 120 处、roadmap 13 处；其余为历史 logs/plans/analysis。代码 SSOT `JarPatchErrors.java` 含 57 个 `NJP-` 注册码（另有前缀常量 `NJP-`）；设计 §9.3.1 注册表与该类双向同步（同任务内必须一起改）。
- **线格式 SSOT**：`PatchManifest.java`（core `manifest` 包）`:23 FORMAT = "nop-jar-patch"`、`:26 CURRENT_VERSION = 1`；写侧落点 `PatchCreator.java:805`、`DirPatchCreator.java:397`（`rootM.put("formatVersion", CURRENT_VERSION)`）。读取端已接受 v1|v2（plan 2669 Phase 1），v2 写出未落地（WI58 裁定：随本计划以 `format: "nop-artifact-patch"` 首次写出，不先写旧名 v2）。
- **`.njp` 扩展名**：全仓 194 处，模块内 160 处（README、CLI usage 文本、javadoc、测试）；代码中未发现对扩展名的强制校验（纯用户面约定，非运行时逻辑）。
- **CLI**：独立 CLI 主类 `NopJarPatchMain`（cli 模块），`:23 @Command(name = "nop-jar-patch")`；`nop-tools/nop-cli` 中 **无** `CliJarPatchCommand`/`jarpatch` 任何接线（`git grep` 0 命中）——设计 §9.5 的 nop-cli 透传尚未实现（roadmap WI46 明示「nop-cli-core 依赖接线随 Wave 6 nop-cli 集成」仍未做），故 WI66 的「CLI 命令名」仅覆盖独立 CLI，nop-cli 面无既存引用需改名。
- **模块结构**：`nop-tools/pom.xml:30 <module>nop-jar-patch</module>`；聚合 pom artifactId `nop-jar-patch`，子模块 `nop-jar-patch-core` / `nop-jar-patch-cli`（各 pom artifactId + core 依赖引用均在 pom.xml 内，属 nop-refactor 不覆盖面）；另有 `check-streaming-gate.ps1`（路径引用模块名）与 `README.md`。
- **设计目录**：`ai-dev/design/nop-jar-patch/` 含 4 个文件（design.md、manifest.schema.json、manifest-v2.schema.json、README.md），文件名均带 `nop-jar-patch`。
- v2 读侧 fixtures（`fixtures/ok/v2-*`、`fixtures/bad/NJP-SCHEMA-INVALID__v2-*`）与 `ManifestV2ReadTest` 已入库（2669 Phase 1）；**v2 写出侧 fixtures/测试尚不存在**。
- 2669 遗留 watch-only：PatchCreator keep 分支孙级 artifact 残留（无触发路径）；GB 级生产基准（WI49）。两者随本计划回归复核，不在本计划修复。

## Goals

- 模块/目录/坐标/Java 包/类型全部更名为 `nop-artifact-patch` / `io.nop.artifactpatch`，符号重命名经 nop-refactor rename 完成并留 `RefactorResult` 证据。
- 错误码前缀 `NJP-` → `NAP-`：`ArtifactPatchErrors` 为代码 SSOT，设计 §9.3.1 同步；旧错误码不做运行时兼容（历史日志保留旧记录）。
- 线格式身份收口：新写出统一 `formatVersion: 2` + op `method` 字段落盘 + `format: "nop-artifact-patch"`（首次写出即新名，无旧名 v2 中间态）；读取端继续兼容 `format: "nop-jar-patch"` / v1|v2（只读）。
- 补丁扩展名 `.njp` → `.nap`（文档/usage/示例约定面）；CLI 命令名 `nop-jar-patch` → `nop-artifact-patch`。
- 文档迁移：设计目录改名 + 活动引用更新；历史 logs/plans/analysis 不回写，失效链接留 redirect 或同任务修正，`check-doc-links --strict` 通过。
- 更名回归：全量测试不降、旧 v1 `.njp` 读/应用兼容用例、grep 残留门禁、nop-refactor 证据审计。

## Non-Goals

- nop-cli 透传（`CliJarPatchCommand`）的实现与接线——当前不存在，属首次公开发布/nop-cli 接线前的独立工作（roadmap WI46 尾注），不在更名计划内。
- 旧错误码（`NJP-*`）的运行时兼容层——WI66 明确不做。
- 历史 `ai-dev/logs/`、`ai-dev/plans/`、`ai-dev/analysis/` 文本回写（保留原名原文本，仅必要时修链接/留 redirect）。
- 2669 两个 watch-only residual 的修复（keep 分支孙级残留、GB 级基准）。
- docs-for-ai 模块使用文档新建的**范围扩张**（仅最小使用页 + INDEX 路由纳入 Phase 3，收口 WI48 残留；完整使用文档/教程不在本计划）。

## Scope

### In Scope

- `nop-tools/nop-jar-patch/**`（core 全部子包、cli、聚合 pom、3 个 pom.xml、`check-streaming-gate.ps1`、README.md）
- `nop-tools/pom.xml`（modules 一行）
- 线格式：`PatchManifest`（FORMAT/CURRENT_VERSION）、`PatchCreator`/`DirPatchCreator` 写出、`ManifestParser` 读兼容、v2 写出 fixtures/tests
- 错误码：`JarPatchErrors`→`ArtifactPatchErrors` + 全部抛点字符串 + 设计 §9.3.1 + 模块内测试/fixtures 中的码名
- `ai-dev/design/nop-jar-patch/` 目录改名与 4 个文件名、roadmap 活动引用、`ai-dev/design/README.md`（如登记）
- `docs-for-ai/03-modules/nop-artifact-patch.md` 最小使用页新建 + `docs-for-ai/INDEX.md` 路由（收口 WI48 残留，coordinator 裁定 2026-12-25）
- 仓库级 grep 门禁与 nop-refactor 证据留档（`ai-dev/analysis/` 或 plan 内证据段）

### Out Of Scope

- `nop-core` zip 抽象（protected area，未触碰）
- `nop-tools/nop-cli`（无 jar-patch 接线，见 Non-Goals）
- 历史时效性文档文本（`ai-dev/logs/`、已完成 plans、analysis）

## Execution Plan

> 顺序执行：Phase 1（符号/包改名）→ Phase 2（线格式与身份，依赖 Phase 1 的 `ArtifactPatchErrors` SSOT 就位）→ Phase 3（文档与引用）→ Phase 4（回归与门禁）。WI58 裁定的 v2 写出因必须以新 format 名首次写出，归属 Phase 2（不放入 Phase 1——Phase 1 是纯机械改名，不引入行为变化；v2 写出是行为变更，需要自己的 write-side fixtures/tests，混入改名 Phase 会污染 `RefactorResult` 证据的 review 面）。

### Phase 1 - nop-refactor 符号/包改名与模块坐标（WI65）

Status: completed
Targets: `nop-tools/nop-jar-patch`（core/cli 全部 src）、`nop-tools/nop-jar-patch/pom.xml`、`nop-jar-patch-core/pom.xml`、`nop-jar-patch-cli/pom.xml`、`nop-tools/pom.xml`、`nop-tools/nop-jar-patch/check-streaming-gate.ps1`

- Item Types: `Feature`

- [x] nop-refactor rename：`NopJarPatchMain` → `NopArtifactPatchMain`（cli，含 `@Command(name=...)` 所在类与全部引用文件）
- [x] nop-refactor rename：`NopJarPatchMainTest` → `NopArtifactPatchMainTest`（live grep 追加项）
- [x] nop-refactor rename：`JarPatchErrors` → `ArtifactPatchErrors`、`JarPatchException` → `ArtifactPatchException`（core，跨文件符号域）
- [x] nop-refactor rename：其余带 `JarPatch` 前缀的 Java 类型（live grep 清单：`JarPatchContainerReader` + `OwnershipTable` 嵌套 JarPatchAbstract/Collision/Reserved/Ownership；`JarScanner` 无 JarPatch 前缀不更名，逐类型 preview → apply）
- [x] nop-refactor rewrite（或 rename+rewrite 组合）：包声明/import/限定名 `io.nop.jarpatch` → `io.nop.artifactpatch`（模块内 545 处；rewrite 规则集按 nop-refactor 规则 DSL 配置，preview diff 全审后 apply；限定名常量链 9 处经 per-site literal 规则完成——DSL 无通用前缀规则，见证据目录 capability gaps）
- [x] 每次 nop-refactor apply 保存 `RefactorResult`（`diff` + `verification.parseOk=true`、rename 项 `symbolIntact=true`、`nonApplied` 逐项审核）到 `_tmp/refactor-evidence/2670/` 并在收口时归档到 `ai-dev/analysis/2026-12/`（证据文件名含操作名与日期）
- [x] nop-refactor 不覆盖面（手工逐项复核并留档于同一证据目录）：
  - 目录 `git mv`：`nop-tools/nop-jar-patch` → `nop-tools/nop-artifact-patch`、`nop-jar-patch-core` → `nop-artifact-patch-core`、`nop-jar-patch-cli` → `nop-artifact-patch-cli`
  - pom 编辑：聚合 pom artifactId、两个子 pom artifactId/parent 引用、`nop-tools/pom.xml:30` module 名、cli pom 对 core 的依赖坐标
  - `check-streaming-gate.ps1` 中的模块路径字符串
  - 模块 README 中模块名引用同步（README 非 nop-refactor 符号面，手工编辑；WI65「模块 README 同步」的本 Phase 义务仅限模块名/坐标字样，format/扩展名内容段随 Phase 2 owner-doc 项）
  - （裁定 2026-12-25，review F1）fixtures 文件名 `NJP-` 前缀**不改**：`FixtureSuiteTest` 从文件名前缀推导期望错误码并断言 `NJP-`，Phase 1 错误码仍是 `NJP-`，改文件名会破坏本 Phase「既有测试集全绿」门禁；文件名+内容的 `NJP-`→`NAP-` 迁移整体移入 Phase 2
- [x] Phase 1 status 切换：执行开始置 `in progress`，完成后置 `completed`

Exit Criteria:

- [x] `git grep -c 'io\.nop\.jarpatch' -- 'nop-tools/nop-artifact-patch'` 为 0；`git grep -rn 'io\.nop\.artifactpatch' | wc` 与改名前 545 处同量级（实测 539，差 6：限定名 mention 规范化消重 + string-literal 位计一次，逐条解释见 `_tmp/refactor-evidence/2670/README.md`）
- [x] `nop-tools/pom.xml` modules 无 `nop-jar-patch`；三个 pom 的 artifactId/parent/dependency 坐标全部为 `nop-artifact-patch*`
- [x] `git grep -l 'NopJarPatchMain\|JarPatchErrors\|JarPatchException' -- 'nop-tools'` 为 0
- [x] 全模块编译通过（本 host 无 nop-ib 服务，按 coordinator 指令走 `mvn -o test-compile -pl nop-artifact-patch-core,nop-artifact-patch-cli` exit 0）
- [x] 既有测试集全绿（core 195 run + 2 skipped 全绿、cli 9 全绿、exit 0；纯改名未删用例——roadmap 基线 204 与实测 195 的计数口径差异待 coordinator 复核，见证据 README）
- [x] nop-refactor 证据落盘：每个 rename/rewrite 操作的 `RefactorResult` 存于 `ai-dev/analysis/2026-12/`（或 plan 内证据索引指向 `_tmp` 归档——本 Phase 索引指向 `_tmp/refactor-evidence/2670/README.md`），`parseOk=true`、rename `symbolIntact=true`、`nonApplied` 逐项审核记录在案
- [x] 手工面（git mv/pom/ps1）逐项复核记录在案（文件清单 + 复核结论）
  - Owner docs：`docs-for-ai/01-repo-map/module-groups.md` 如登记了 `nop-jar-patch` 模块名则同步更新（live grep 确认当前为 0 处，预期为 `No owner-doc update required`，执行时复核）；roadmap 状态更新由 coordinator 串行写入
- [x] `ai-dev/logs/` 对应日期条目已更新（2026-12-25 log「Wave 10 Phase 1 落地」条目）

### Phase 2 - 线格式与身份：错误码前缀、format 名、v2 写出、扩展名、CLI 名（WI66 + WI58 写出收口）

Targets: `nop-artifact-patch-core`（manifest/creator/container/errors + 全部抛点）、`nop-artifact-patch-cli`（usage 文本、`@Command` 名）、`fixtures/`、设计 §9.3.1/§4.6（Phase 3 统一改路径，本 Phase 只改内容口径）

Status: completed

- Item Types: `Feature`

- [x] 错误码前缀 `NJP-` → `NAP-`：`ArtifactPatchErrors`（Phase 1 改名后的代码 SSOT）57 个注册码 + **全部 `NJP-` 字面量产生点**（含注册表之外的 warning 码，如 `PatchVerifier` 的 `NJP-UNSIGNED-PATCH` 及其测试断言 `PatchVerifierTest:74`——以 `git grep -rn 'NJP-' -- 'nop-tools'` 全量清单为准，逐条迁移，不得只按 57 码清单）改前缀；全部抛点/测试断言/模块内 fixtures 同步：fixtures **文件名与内容**的 `NJP-` 前缀（`FixtureSuiteTest` 从文件名前缀推导期望码，文件名与内容必须同批改）；README 9 处；设计 §9.3.1 表格同步（120 处中属于注册表与错误对象示例的活动部分）（执行记录 2026-12-25：迁移前 nop-tools 清单 100 处 → 迁移后 0 处；fixtures 42 个文件 git mv + 内容同批改；设计 §9.3.1/§9.3/§9.4 原地同步）
- [x] manifest format 身份：`PatchManifest.FORMAT` → `"nop-artifact-patch"`；`CURRENT_VERSION` 1 → 2；**写出侧**统一落 `formatVersion: 2` + `format: "nop-artifact-patch"` + op `method` 字段落盘（`PatchCreator`/`DirPatchCreator`/merge 重 diff 输出同源），无任何路径再写 `format: "nop-jar-patch"` 或 v1 清单（执行裁定 2026-12-25：`logicalModel` 写出保持 `nop-jar-logical-v1`——reader 接受 v1|v2 模型且切换模型会使逻辑摘要失效，lead 指令未要求；`MIN_READ_VERSION=1`/`MAX_READ_VERSION=2` 不变）
- [x] **`stored`→`method` 写出迁移**（review F2）：v2 schema 要求 add/replace/nested 带 `method` 且**禁止** `stored`（`ManifestParser` 双向校验，Phase 1 已落地）——逐写出点把现有 `om.put("stored", true)` 映射为 `om.put("method", "STORED"/"DEFLATED")`（已列点：`PatchCreator` ~735/~862、`DirPatchCreator` ~352 nested 路径、merge 重 diff 同源组装路径）；语义映射：真→`STORED`、省略→`DEFLATED`（add 默认）/目标条目方法（nested，沿用既有 `WriteMethods.decideMethod` 决策）；迁移后 grep 证明写出口无 `put("stored"` 残留（执行补记 2026-12-25：reader v2 分支同步把 `method:"STORED"` 映射回内部 `Op.stored` 标志，修复 v2 补丁 apply 侧方法复现缺口——2669 只做了读校验未做映射）
- [x] **reader format 名双接受改造**（review F3）：`ManifestParser` `expect(root, "format", FORMAT)` 改为接受名字集合 `{"nop-artifact-patch", "nop-jar-patch"}`（旧名只读兼容，写出恒新名）；集合外名字显式 `NAP-SCHEMA-INVALID`；2669 的 v2 读侧 fixtures（`ok/v2-*`，旧 format 名）与全部 v1 fixtures 借此保持可解析——本项是行为性代码变更，不是常量翻转的副产品（执行裁定 2026-12-25：模块内既有 fixtures 的 `format` 字段内容同批迁移为新名（正例 fixtures 自洽、不再演示旧名可解析）；旧名可解析性改由 `ManifestV2ReadTest`（旧名 v1 构造）与新增 `Wave10IdentityAndV2WriteTest.legacyV1NamedPatchReadsAndApplies`（旧名 v1 端到端 apply）覆盖）
- [x] 补丁扩展名 `.njp` → `.nap`：CLI usage/帮助文本、README、javadoc、示例命令全部改用 `.nap`；reader/apply 对 `.njp` 输入不拒绝（纯约定面，代码无扩展名校验——baseline 已证；新增 `njpExtensionStillAcceptedOnApply` 用例把该约定钉进回归）
- [x] CLI 命令名：`@Command(name = "nop-jar-patch")` → `"nop-artifact-patch"`（`NopArtifactPatchMain`）；nop-cli 透传无既存引用（baseline 证实），本项不涉及
- [x] **身份字符串迁移**（coordinator 裁定 2026-12-25，WI68 grep 门禁要求生产源码零 `nop-jar-patch` 残留）：`OwnershipTable.CONTROL_DIR`/`ManifestParser.CONTROL_DIR` `.nop-jar-patch` → `.nop-artifact-patch`；`PatchSigner` 签名域 `nop-jar-patch-signature(-v1)` 与 `SIGNATURE_FORMAT` → `nop-artifact-patch-signature(-v1)`（签名域 breaking 无运行时兼容义务，与错误码裁定一致）；temp 前缀 `nop-jar-patch-*` → `nop-artifact-patch-*`；相关 javadoc/usage 同步；既有测试中断言旧字符串的用例同步更新（行为等价性：apply 后 `.nop-artifact-patch` 控制面生效用例）（执行裁定 2026-12-25：签名向量 `vectors/signature-envelope.json`/`signed-input.sha256` 以同一测试私钥按新签名域重生成，`FixtureVectorsTest` 断言域字面量同步——非运行时兼容、纯向量迁移；旧控制目录名保留为**清单保留路径拒绝集合**（`PatchManifest.RESERVED_CONTROL_DIRS` 双名），不做磁盘/恢复兼容，中断在旧目录名上的事务按 lead 裁定为 out of scope）
- [x] v2 写出 fixtures 与测试（新写，2669 只有读侧）：合法 v2 写出 golden（含 `method` 字段、新 format 名、`.nap` 容器）、create→apply→verify 往返、v1 `.njp` 旧包读取/apply 兼容正例、旧 format 名被写出路径拒绝的反例（新增 `Wave10IdentityAndV2WriteTest` 7 用例：formatIdentityConstants / writerEmitsV2WithMethodAndNeverLegacyName / createdManifestMatchesCommittedGolden（golden=`fixtures/ok/v2-write-golden/manifest.json`）/ createApplyVerifyRoundTripOnNewFormat / legacyV1NamedPatchReadsAndApplies / unknownFormatNameFailsClosed / njpExtensionStillAcceptedOnApply；`PatchMergerTest.serialChainNoSignatureInheritance` 追加 merge 输出 format 名/formatVersion 断言）
- [x] Phase 2 status 切换

Exit Criteria:

- [x] `git grep -rn 'NJP-' -- 'nop-tools/nop-artifact-patch'` 仅剩 v1 兼容读取允许的旧字面量（预期为 0——错误码不做运行时兼容，fixtures 中旧 format 名除外）；`ArtifactPatchErrors` 中全部码为 `NAP-` 前缀（实测 0，含 README 兼容注记改写为不带旧字面量）
- [x] 设计 §9.3.1 注册表与 `ArtifactPatchErrors` 双向一致（逐码比对，57 个注册码，集合完全相等）；§9.4 错误对象示例、§9.3 退出码段同步（逐码：注册表 57 码 + `NAP-RAW-DIGEST-MISMATCH`/`NAP-SIGNATURE-VERIFIED`/`NAP-PINNED`/`NAP-UNSIGNED-PATCH` warning 码与代码字面量一致；SSOT 类名更新为 `io.nop.artifactpatch.core.ArtifactPatchErrors`）
- [x] 新 create 产物 manifest：`format=="nop-artifact-patch"`、`formatVersion==2`、每个 add/replace/nested op 带 `method`；merge 输出与 create 输出同口径（golden fixture + writerEmits + merge 断言三面覆盖）
- [x] 旧 v1 `.njp` 包 fixture 读取 + apply 兼容用例通过；v2 既有读侧 fixtures（2669）不降（ManifestV2ReadTest 8 用例全绿；legacy e2e 正例在案）
- [x] **端到端验证**：create →（新 format v2 `.nap`）→ apply → verify 空 diff 全链路通过；旧 v1 `.njp` patch → apply 成功（ WI68 兼容条款）
- [x] **接线验证**：`PatchCreator`/`DirPatchCreator`/`PatchMerger` 三个写出口经同一 manifest 组装路径落新 format（代码追踪：`PatchMerger:87-92` 直接调用 `DirPatchCreator.create`/`PatchCreator.create`，无独立组装路径；merge 输出断言在 `PatchMergerTest.serialChainNoSignatureInheritance`）
- [x] **无静默跳过**：reader 对未知 format 名/版本显式抛 `NAP-SCHEMA-INVALID`，无静默接受分支（负例测试在案：`unknownFormatNameFailsClosed` + 既有 `NAP-SCHEMA-INVALID__bad-version` fixture）
- [x] **新增功能测试**：v2 写出 golden、method 落盘往返、旧 format 只读兼容、新名写出拒绝旧值反例各有 JUnit 用例（用例数写入本行）——新增 7 用例（Wave10IdentityAndV2WriteTest）+ 1 处 merge 断言；core 计数 195→202（+7，2 skipped 不变），cli 9 不变
  - Owner docs：设计 §4.6 版本演进段更新为「v2 写出已随更名落地」的最终状态表述（去叙事）；§9.3.1 前缀同步；`nop-tools/nop-artifact-patch/README.md` format/扩展名段
- [x] `ai-dev/logs/` 对应日期条目已更新（2026-12-25 log「Wave 10 Phase 2 落地」条目）

### Phase 3 - 文档与历史引用（WI67）

Status: completed
Targets: `ai-dev/design/nop-jar-patch/`（整目录）、`ai-dev/backlog/nop-jar-patch-roadmap.md`、`ai-dev/design/README.md`（如登记）、`docs-for-ai/03-modules/nop-artifact-patch.md`（新建）、`docs-for-ai/INDEX.md`（路由）、历史目录链接面

- Item Types: `Feature`（目录/引用迁移）+ `Follow-up`（redirect 维护）

- [x] 设计目录 `git mv ai-dev/design/nop-jar-patch ai-dev/design/nop-artifact-patch`，4 个文件改名为 `nop-artifact-patch-design.md`、`nop-artifact-patch-manifest.schema.json`、`nop-artifact-patch-manifest-v2.schema.json`、`README.md`
- [x] 活动引用全部更新：roadmap 头部三链接、本计划 Source/Related 链接、`ai-dev/design/README.md` 登记（如存在）、2669 plan header 中的 v2 schema 链接如被 `check-doc-links` 判活链则修正（历史 plan 文本不回写，仅修失效链接——WI67 允许「同任务修正链接」）（执行记录 2026-12-25：`ai-dev/design/README.md` live grep 0 处登记，无需更新；2662/2663/2669 等历史 plan 的旧路径引用在 `--strict` 下均为 warning 非 error，redirect 目录覆盖后门禁 exit 0，未回写历史文本）
- [x] 历史文件（logs/已完成 plans 2663-2669/analysis）保留原名原文本；旧目录采用**redirect 策略**（裁定 2026-12-25，review F5）：`ai-dev/design/nop-jar-patch/` 仅保留一个 `README.md` 跳转说明文件（指向 `../nop-artifact-patch/`），其余 3 个设计文件随目录迁移不双份——2663-2669 等历史 plan 的 `../design/nop-jar-patch/...` 相对链接靠该 redirect 目录（check-doc-links 对目录链接按存在性判定，README 使路径存活）；逐文件链接若仍被判死链则在引用处同任务修正（执行记录 2026-12-25：redirect README 已建；历史 plan 的文件级链接为 warning 级、不阻断门禁，未回写；roadmap WI65 行一处 backtick 旧路径 `nop-tools/nop-jar-patch` 被判 error，去 backtick 最小修正）
- [x] 新建 `docs-for-ai/03-modules/nop-artifact-patch.md` 最小使用页：命令面（create/apply/merge/sign/recover/verify/inspect）、信任/签名与密钥、dry-run 边界、流式与限额；链接设计文档与模块 README（收口 WI48 残留「docs-for-ai 模块使用文档」，coordinator 裁定 2026-12-25 纳入本计划）（执行记录 2026-12-25：docs-for-ai 边界门禁禁止指向 ai-dev/ 的活链，设计文档以文字指引引用——INDEX nop-git 条目同款约定）
- [x] `docs-for-ai/INDEX.md` 增加对应路由条目（指向上述模块使用页）
- [x] roadmap 本文件保留原名直至更名提交后迁移（WI67 原文条款）；`ai-dev/backlog/` 下 roadmap 文件名迁移为本计划非 scope 项的既录裁定：更名提交后由 coordinator 紧随执行并保留导航（coordinator 裁定 2026-12-25）
- [x] Phase 3 status 切换

Exit Criteria:

- [x] `ai-dev/design/nop-artifact-patch/` 存在且 4 文件名无 `nop-jar-patch`；旧路径 `ai-dev/design/nop-jar-patch/` 仅含 redirect `README.md`（历史链接锚点），3 个设计文件不双份
- [x] `docs-for-ai/03-modules/nop-artifact-patch.md` 存在且内容覆盖命令面/信任签名/dry-run 边界/流式限额五要素并链接设计 + README；`docs-for-ai/INDEX.md` 含其路由条目（执行记录：设计文档链接因 docs-for-ai↔ai-dev 边界门禁改为文字指引，与 INDEX 既有约定一致）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] 活动文档（roadmap header、design README、活跃 plan 链接）无指向旧路径的活链
- [x] 历史目录未回写文本（git diff 仅限链接修正与 redirect 文件）
  - Owner docs：即本 Phase 本体（设计目录迁移 + 链接修正）
- [x] `ai-dev/logs/` 对应日期条目已更新（2026-12-25 log「Wave 10 Phase 3 落地」条目）

### Phase 4 - 更名回归与门禁（WI68）

Status: completed
Targets: 全模块测试集、grep 门禁、nop-refactor 证据审计、roadmap M10 状态（coordinator）

- Item Types: `Proof`

- [x] 全量回归：`mvn clean test -pl nop-artifact-patch-core,nop-artifact-patch-cli`（或 nop-ib 等价路径）全绿，用例数 ≥ baseline（core 195 + cli 9，合计 204）——实测（2026-12-25，root 全路径形式 `mvn -o clean test -pl nop-tools/nop-artifact-patch/nop-artifact-patch-core,nop-tools/nop-artifact-patch/nop-artifact-patch-cli`）退出 0：core 202 tests run（2 skipped，0 failures/0 errors）+ cli 9 tests run（0 failures）= 211 合计（≥ baseline 204，core +7 来自 Wave10 新用例）
- [x] 旧 `.njp` v1 包读取/应用兼容用例确认在默认测试集内（Phase 2 已建，此处确认纳入回归并记录用例名）——`io.nop.artifactpatch.core.wave10.Wave10IdentityAndV2WriteTest#legacyV1NamedPatchReadsAndApplies`（旧名 v1 `.njp` 端到端 apply）与 `#njpExtensionStillAcceptedOnApply`，同 class 7 用例在本次回归全绿
- [x] grep 残留门禁（逐条记录退出状态与豁免清单）：
  - `git grep -rn 'nop-jar-patch' -- 'nop-tools/nop-artifact-patch' 'nop-tools/pom.xml'` → 12 命中，全部为只读兼容字面量/说明，逐条分类：
    - 生产代码只读兼容面「只读兼容，不再写出」：`PatchManifest.java:26`（`FORMAT_LEGACY` 常量）、`PatchManifest.java:48`（旧控制面目录名保留于 `RESERVED_CONTROL_DIRS` 拒绝集合）、`ManifestParser.java:57`（注释说明旧名只读兼容）；生产源码无任何写出路径写 `nop-jar-patch`
    - 兼容测试断言「只读兼容，不再写出」：`ManifestV2ReadTest.java:84`、`Wave10IdentityAndV2WriteTest.java:88/103/165/169/183`（旧名 v1 读取/旧名写出拒绝/旧扩展名宽容断言）、`DirContainerPatchTest.java:330`（旧名 v1 dir 读取）
    - README 兼容说明：`nop-tools/nop-artifact-patch/README.md:30`（旧 format 名只读兼容）、`:32`（旧控制面目录名仅保留路径拒绝）
  - `git grep -rn 'io\.nop\.jarpatch' -- 'nop-tools'` → 0 命中（exit 1；豁免：历史 ai-dev 文档）
  - `git grep -rn 'NJP-' -- 'nop-tools' 'ai-dev/design/nop-artifact-patch'` → 0 命中（exit 1；豁免：历史 logs/plans/analysis）
- [x] nop-refactor 证据审计：Phase 1 存档的每个 `RefactorResult` 非空 `edits`、`verification.parseOk=true`、rename `symbolIntact=true`、`nonApplied` 逐项审核无静默漏改；审计结论写入 `ai-dev/analysis/2026-12/2026-12-25-nop-jar-patch-rename-refactor-evidence/audit-conclusion.md`（verdict PASS：9 rename apply + 全部 rewrite passes 通过逐文件重解析核验，nonApplied 全部为已分类 OUT_OF_SCOPE/良性 CONFLICT，2 个失败尝试已闭环留档）
- [x] Phase 4 status 切换（开始置 `in progress`，完成后置 `completed`）

Exit Criteria:

- [x] 全量测试绿且用例数不降（记录实际数字：core 202 run / 2 skipped + cli 9 run = 211，0 failures/0 errors，exit 0；baseline core 195 + cli 9 = 204）
- [x] grep 门禁三条全部通过且豁免清单逐条有理由（兼容面豁免注明「只读兼容，不再写出」；见上逐条列表）
- [x] nop-refactor 证据审计通过并留档（`audit-conclusion.md` PASS）
- [x] roadmap WI65-68 状态更新 + M10 达成标记（coordinator 验收后串行写入：`ai-dev/backlog/nop-artifact-patch-roadmap.md` WI65-68 `done` + M10 已达成；旧路径 `nop-jar-patch-roadmap.md` 保留 redirect 导航）
  - Owner docs：roadmap 状态块（coordinator）；`docs-for-ai/INDEX.md` 无需更新（live grep：docs-for-ai 0 处引用）
- [x] `ai-dev/logs/` 收口条目已更新（2026-12-25 log「Wave 10 Phase 4 落地」与 closure 条目）

## Closure Gates

- [x] WI65-68 全部达成，roadmap 状态已更新（M10 标记达成）
- [x] WI58 裁定收口：v2 写出以 `format: "nop-artifact-patch"` 首次落地，无任何路径写出旧名 v1/v2 清单
- [x] 端到端链路：新名 CLI `create → .nap(v2) → apply → verify` 完整连通；旧 `.njp` v1 → apply 兼容链路完整连通
- [x] 无静默跳过：未知 format/版本/扩展名语义全部显式错误码，无回落路径
- [x] 既有用例数不降（core 195 + cli 9 基线只增不减，合计 204）且全绿
- [x] grep 门禁（nop-jar-patch / io.nop.jarpatch / NJP- 残留）通过，豁免清单逐条有据
- [x] nop-refactor 执行裁定达成：无「本可由 nop-refactor 完成却手工做」的步骤；`RefactorResult` 证据完整（非空 edits、parseOk=true、symbolIntact=true、nonApplied 已审）
- [x] 受影响 owner docs（设计 §4.6/§9.3.1/§9.4、模块 README、`docs-for-ai/03-modules/nop-artifact-patch.md` + INDEX 路由、module-groups 如需）已同步到 live baseline
- [x] 独立子 agent closure-audit 已完成并记录证据（见 Closure 段）
- [x] **Anti-Hollow Check**：closure audit 验证 (a) 新 format 写出被 create/merge 全部出口实际调用（不只是常量存在），(b) v1 兼容读取路径真实可达（旧 `.njp` v1 兼容用例实跑：测试内构造真实 v1 清单并走 read+apply），(c) 无空方法体/静默跳过
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0
- [x] `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码 0（关闭时）
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-artifact-patch-core --severity high` 退出码 0（关闭时）

## Deferred But Adjudicated

（无 —— 执行中如出现 watch-only 残留，按 Anti-Slacking Rule 落状态与理由）

## Non-Blocking Follow-ups

- nop-cli 透传接线（`CliJarPatchCommand`，设计 §9.5）：当前不存在；独立 CLI 已完整可用，更名的消费方仅仓内文档与 nop-tools/pom.xml。Classification: `out-of-scope improvement`；Why Not Blocking Closure: standalone CLI 全功能可用，roadmap WI46 尾注已明确 nop-cli-core 接线随后续集成（coordinator 裁定 2026-12-25）。Successor Required: `yes`（首次公开发布/nop-cli 接线计划）。
- PatchCreator keep 分支孙级 artifact 残留（2669 遗留 watch-only）：Classification: `watch-only residual`；Why Not Blocking Closure: 无任何测试/行为路径触发（2669 closure audit 已证）。Successor Required: `no`。
- GB 级真实生产产物基准（WI49 既有 watch-only 残留延续）：Classification: `watch-only residual`；Why Not Blocking Closure: 512MiB 稀疏条目 `-Xmx256m` 实测已证流式有界内存（2669 Phase 6/7），GB 真实基准属优化面。Successor Required: `no`。

## Closure

Status Note: 全部 Phase 1-4 退出标准与 13 条 Closure Gates 已满足并经独立 closure audit（fresh 子 agent、只读核查 live repo）判定 PASS：更名完整、v2 线格式以 `format: "nop-artifact-patch"` 首次写出、旧 v1 `.njp` 只读兼容路径可达、全量测试 211 用例全绿不降、三条 grep 门禁通过且豁免有据、nop-refactor 证据审计通过、owner docs/roadmap 同步、无 anti-hollow 缺陷；仅余已分类的非阻塞 follow-up。审计指出的 3 处文档/注释 Minor 已在本 closure 提交修正。
Completed: 2026-12-25

Closure Audit Evidence:

- Reviewer / Agent: independent `general` subagent, fresh context, read-only closure audit (not the implementer)
- Audit Session: `ses_d53aa0417ffeFYQljrURShGxLB`
- Evidence:
  - **Phase 1-4 Exit Criteria: PASS** — 模块/pom/包/符号改名经 9 个 rename `RefactorResult`（edits=16/1/307/384/90/4/3/3/4，全部 applied=true、parseOk=true、symbolIntact=true、nonApplied=0）；writer 路径 `PatchManifest`/`PatchCreator`/`DirPatchCreator`/`PatchMerger` 只发新 format + version 2 + op `method`；旧 v1 `.njp` 测试（`Wave10IdentityAndV2WriteTest#legacyV1NamedPatchReadsAndApplies`/`#njpExtensionStillAcceptedOnApply`）在默认套件真实读/应用；docs/design/roadmap 迁移与 WI65-68 done / M10 达成已核。
  - **全量回归** — `mvn -o clean test -pl nop-tools/nop-artifact-patch/nop-artifact-patch-core,nop-tools/nop-artifact-patch/nop-artifact-patch-cli` exit 0（`_tmp/wave10-p4-test.log`）：core 202 run / 2 skipped / 0 failures / 0 errors + cli 9 run = 211 ≥ baseline 204；审计独立复核 surefire 汇总一致，并重跑 focused tests（core 21 + cli 9）全绿 exit 0。
  - **三条 grep 门禁** — `nop-jar-patch` 在模块/pom 12 命中全部为只读兼容/说明（`PatchManifest.FORMAT_LEGACY`、`RESERVED_CONTROL_DIRS`、`ManifestParser` 兼容注释、兼容测试、README 两行）；`io\.nop\.jarpatch` in `nop-tools` = 0；`NJP-` in `nop-tools` + `ai-dev/design/nop-artifact-patch` = 0。
  - **nop-refactor 证据** — 审计重解析全部归档 apply JSON：9 个 rename 全 PASS；rewrite 有效载荷全部 parseOk=true、OUT_OF_SCOPE(43 非 Java)/CONFLICT 已分类、固定点收敛；`apply16`/`rewrite-ctors` 为仅日志的规则 pattern 编译失败尝试且已闭环（具体逐文件 edits 已按实测修正入 evidence README / `audit-conclusion.md`）。
  - **Closure Gates 1-13: PASS** — WI65-68/M10（roadmap 状态块）；WI58 v2 新名首次写出（无旧名写出路径）；E2E 新 CLI 链路与旧 v1 `.njp` apply 链路（测试内构造真实 v1 包并走 read+apply，非冻结历史二进制 fixture）；未知 format/version fail-closed `NAP-SCHEMA-INVALID`；用例数 211≥204 全绿；grep 门禁；nop-refactor 裁定与证据；owner docs 同步（设计 §4.6/§9.3.1/§9.4、v1/v2 schema、模块 README、docs-for-ai 模块页 + INDEX、design README、roadmap、module-groups 核对）；独立 closure audit 已记录；Anti-Hollow (a)(b)(c) PASS；`check-doc-links --strict` exit 0（0 errors，21 warnings 均为历史文本/旧 plan 引用）；`check-plan-checklist --strict` exit 0；`scan-hollow-implementations --module nop-tools/nop-artifact-patch/nop-artifact-patch-core --severity high` exit 0（0 findings）；`check-streaming-gate.ps1` exit 0。
  - **Anti-Hollow** — (a) create/merge 全部出口实际写出新 format/version 2/`method`（golden + merge 断言验证容器内清单）；(b) v1 双 format 名/版本/`stored` 映射读取路径经真实 v1 `.njp` 测试可达；(c) 高严重度 hollow scan 0 命中、无空方法体/静默回落。
  - **Minor 修正** — evidence README/`audit-conclusion.md` 改写逐文件 edits 与仅日志失败尝试说明；`DirPatchCreator` 过时 javadoc 更新；错误码计数由 58（含前缀常量）订正为 57 个注册码。审计另记一条既有 out-of-scope 观察（`ApplyCommand` 非 dry-run 时 `--verify exact` 仅 dry-run 生效），非 Wave 10 引入，不在本计划范围。
  - **Deferred / Non-blocking** — 无 Deferred But Adjudicated；3 条既有 non-blocking follow-up 分类与 2669 一致，未发现被隐藏的 confirmed live defect。

Follow-up:

- 见上 `Non-Blocking Follow-ups` 三条（nop-cli 透传 `out-of-scope improvement` / successor yes；keep 分支孙级残留 `watch-only residual`；GB 级生产基准 `watch-only residual`），均不阻塞本计划关闭。
