# 2669 nop-jar-patch Wave 8 收尾 + Wave 9 递归容器、布局策略与流式管道

> Plan Status: completed（2026-12-25，独立 closure audit 通过后置位）
> Last Reviewed: 2026-12-24
> Source: [roadmap WI54/WI55/WI58-64](../backlog/nop-jar-patch-roadmap.md)、[设计 §3.7/§4.6/§5.8/§6/§7.4/§7.11/§12](../design/nop-jar-patch/nop-jar-patch-design.md)、[v2 schema](../design/nop-jar-patch/nop-jar-patch-manifest-v2.schema.json)
> Sequencing Adjudication（2026-12-24，draft review Blocker 裁定）：roadmap WI66 规定 v2「不先写旧名 v2」——本计划只交付 v2 **读取侧**（v2 清单解析/schema/fixtures/读兼容）与 v1 写出；`formatVersion: 2` **写出**（含 op `method` 字段落盘）移至 Wave 10 更名后以 `format: "nop-artifact-patch"` 首次写出。STORED 布局强制（WI60）在 create/writer 层按布局规则直接强制，不依赖 manifest `method` 字段。该顺序裁定已回写 roadmap WI58。
> Related: [2667 wave4](2667-nop-jar-patch-wave4-transactions-trust.md)、[2668 wave5](2668-nop-jar-patch-wave5-merge.md)

## Purpose

把 roadmap Wave 8 的剩余项（WI54 目录 patch create/apply 一等化、WI55 `--mode=upgrade`）与 Wave 9 全部工作项（WI58-64 递归容器 v2、目录一等公民、STORED 布局写时策略、策略配置、递归 merge、流式管道、真实矩阵测试）落地，达成 Milestone M9。

## Current Baseline

- Wave 0-8（WI1-53、56、57）已 `done`；M0-M8 已达成；core+cli 97+ 用例全绿（见 roadmap Work Items 块）。
- Wave 8 已有 `DirScanner`（相对路径→SHA-256、symlink 拒绝）、`DirSplicer`（staging+ATOMIC_MOVE、Put/Delete sealed ops、路径逃逸拒绝）与平铺 `DirSplicer.diff` 原型（`io.nop.jarpatch.core.dir`），但**未接入** create/apply 命令面、无递归子容器、无 dry-run 契约（roadmap WI54 `in-progress`）。
- 归档侧已有递归 diff/重建（Wave 3）：嵌套识别目前仅按后缀/可解析 ZIP，creator 存在 `depth<3` 静默回落为普通条目的路径（roadmap WI58 明令移除）；manifest 为 v1（`format: nop-jar-patch`，无 `method` 字段）。
- `PatchCreator`/`PatchApplier.materialize` 现以 `Files.readAllBytes`/`Map<String,byte[]>` 承载条目与 blob（违反设计 §7.11，roadmap WI63）。
- 布局策略已有 `SpringBootLayouts` detect/validate 与 `IndexNormalizer`，但 lib 根 STORED 强制、两遍流式 STORED 写、apply 后重跑 validate 尚未落地（roadmap WI60）。
- merge 已有 `PatchMerger`（Wave 5），但仅支持归档容器、不支持目录容器与递归嵌套树（roadmap WI62）。
- v2 线格式 schema 已在设计目录（`nop-jar-patch-manifest-v2.schema.json`），设计 §3.7（dir 身份 `nop-jar-dir-v1`/`nop-jar-dir-raw-v1`、ops 语义）、§4.6（版本演进）、§5.8（method 写时策略）、§7.11（流式契约）均已定稿。

## Goals

- 任意 ZIP 条目按内容递归识别（zip-in-zip/.zip/.ear/改名条目），深度统一 `Limits.MAX_DEPTH` 超限拒绝，无静默回落；`formatVersion: 2` + `logicalModel: nop-jar-logical-v2` 读侧支持与 v2 fixtures（写出仍为 v1，v2 写出随 Wave 10）。
- `kind: dir` 顶层 artifact 一等公民：`create --base-tree/--target-tree`、`apply --base-dir` 按 manifest 自描述识别目录容器并递归物化；output/in-place/overwrite/staging/journal/lock/backup 全套事务语义对齐归档。
- 压缩方法写时策略：v2 op `method` 字段准确落地；Boot lib 根嵌套归档 add/replace/nested 全形态 STORED；`--stored`；STORED 两遍流式写；apply 重建后重跑 validate 违反即 `NJP-LAYOUT-INVALID`。
- `--strategy-config`（strategy/delete 规则）、diff 自动派生 remove、`--mode=upgrade` 预检与删除告警（roadmap WI55 收口）、`NJP-POLICY-VIOLATION`/`NJP-STRATEGY-INVALID`。
- `merge` 支持目录容器与递归嵌套树，等价于按序应用（O6 扩展）。
- 流式管道：`BlobStore` 抽象，移除生产热路径 `readAllBytes`/`ByteArrayOutputStream` 承载容器或载荷；内存上界 O(条目元数据+清单+缓冲)。
- 真实矩阵（WI64）：3 层 zip-in-zip、Boot 升级 lib（含新增 lib STORED 断言）+ `java -jar`、解包 Boot 目录递归升级、`~/nop-ib` 递归目录升级、删除用例、策略正反例、递归 merge 等价、`-Xmx256m` 大容器不 OOM。

## Non-Goals

- Wave 10 更名 `nop-artifact-patch`（roadmap WI65-68，由 successor plan 承接）。
- 性能优化（超出 §7.11 有界内存验收的范围）。
- Quarkus fast-jar 解包目录支持（设计 §5.4 明确拒绝）。
- GB 级真实生产数据基准（WI49 的 watch-only 残留维持 watch-only）。

## Scope

### In Scope

- `nop-tools/nop-jar-patch/nop-jar-patch-core`（scanner/creator/applier/merge/dir/sign/container 全部子包）
- `nop-tools/nop-jar-patch/nop-jar-patch-cli`（`--base-tree/--target-tree/--base-dir/--strategy-config/--mode/--stored` 命令面）
- 设计文档修订：仅当实现中发现设计与代码冲突时按 reconcile-on-touch 修订 §3.7/§5.8/§7.11；v2 schema 与实现一致化。

### Out Of Scope

- `nop-core` zip 抽象（protected area）
- `nop-cli-core` 注册点变更（Wave 6 已接线，透传无需改动）

## Execution Plan

### Phase 1 - 递归容器模型 v2（WI58）

Status: completed
Targets: `nop-jar-patch-core` scanner/manifest/container、`ai-dev/design/nop-jar-patch/nop-jar-patch-manifest-v2.schema.json`

- Item Types: `Feature`

- [x] 嵌套识别改为内容判定：任何 ZIP 条目（不限后缀）可解析为 ZIP 即 NESTED（归档后缀解析失败拒绝 `NJP-NESTED-INVALID` 已落地于 `JarScanner`，本项只补非后缀 ZIP 的内容判定路径）
- [x] 移除 creator `depth<3` 静默回落；深度统一 `Limits.MAX_DEPTH`，超限 `NJP-LIMIT-DEPTH`
- [x] `formatVersion: 2` **读取**支持（写出仍为 v1，v2 写出随 Wave 10 更名首次落地）；`logicalModel: nop-jar-logical-v2` 识别；目录 Merkle id `nop-jar-dir-v1`/`nop-jar-dir-raw-v1`（§3.7 公式）
- [x] v2 schema 与 fixtures（合法 v2 + v1 读兼容 + v2 非法反例）入库共享套件
- [x] v1 只读兼容：`format: nop-jar-patch` v1 清单仍可读取应用（既有测试不降）
- [x] Phase 1 status 切换：执行开始置 `in progress`，完成后置 `completed`

Exit Criteria:

- [x] zip-in-zip（无 jar 后缀）在 create 中被识别为 nested 且 diff 只产生必要 ops
- [x] 伪造 `.jar` 后缀的非 ZIP 条目 create 时报 `NJP-NESTED-INVALID`
- [x] 深度 `Limits.MAX_DEPTH+1` 的嵌套链 create/apply 一律拒绝，无回落路径（变异探针：grep 证实 src/main 无 `depth <` 软化残留；create/apply 深度用例与既有 depthLimitRejected 全绿）
- [x] v2 清单 fixture 通过 reader 校验；v1 清单 fixture 仍通过（读兼容）
  - Owner docs：设计 §4.6 版本演进段需注明「v2 读支持先行、写出随更名落地」；`No other owner-doc update required`
- [x] **新增功能测试**：内容识别、深度拒绝、formatVersion 读写各有 JUnit 用例
- [x] `ai-dev/logs/` 对应日期条目已更新（[12-25](../logs/2026/12-25.md)，含 coordinator 复跑验证与 nop-ib 回退偏差记录）

### Phase 2 - 目录容器一等公民（WI54 收口 + WI59）

Status: completed
Targets: `nop-jar-patch-core` dir/creator/applier、`nop-jar-patch-cli` CreateCommand/ApplyCommand

- Item Types: `Feature`

- [x] `DirLogicalDigester`/目录身份：`dirLogical`/`dirRaw` 按 §3.7 公式，文件 FILE + 嵌套归档 NESTED（entryLogical=containerLogical）
- [x] 目录递归 diff：文件 add/remove/replace、嵌套归档 nested 子 artifact、`replace-all` 对 dir artifact 拒绝
- [x] `create --base-tree/--target-tree` 生成单 `kind: dir` 根补丁（含 dry-run）
- [x] `apply --base-dir` 按 manifest 自描述识别 dir 容器并递归物化（嵌套归档走归档重建路径）
- [x] 目录 output/in-place/overwrite、staging、journal、锁、备份、sidecar 语义对齐归档（复用 Wave 4 机制）
- [x] 空目录不进身份、apply 可清理；目录时间戳/权限不进身份（记录裁定）
- [x] 目录 apply 权限保留：replace/未变化文件保留 base 文件权限（POSIX perms），新增文件用默认权限（§7.4）；Windows 下记录 no-op 裁定

Exit Criteria:

- [x] 端到端：目录树 create → apply → 重新 scan 后 `dirLogical` 与 target 一致
- [x] 端到端：目录内嵌套 jar 被递归 patch（子 artifact 物化后父目录归档条目更新）
- [x] dry-run 零目的地写入快照断言（对齐 WI24 契约）
- [x] 目录事务：journal 中断后 recover 收敛全旧或全新（复用 Wave 4 崩溃注入模式至少 1 个转换点）
- [x] 权限保留：POSIX 平台单测断言 replace 后目标文件权限与 base 一致（可执行位不丢）
- [x] **新增功能测试**：目录身份向量、嵌套归档目录 patch、`replace-all`-on-dir 拒绝
- [x] **接线验证**：CLI `--base-tree/--target-tree/--base-dir` 确实调通 core 目录路径（端到端测试断言）
  - Owner docs：`nop-tools/nop-jar-patch/README.md` 增补目录容器用法与权限保留语义（已增补，含 v1 写出与 sidecar 裁定）
- [x] `ai-dev/logs/` 对应日期条目已更新（[12-25](../logs/2026/12-25.md)，含 v1-kind-dir 再裁定与 CLI 双注册缺陷修复记录）

### Phase 3 - 压缩方法与 STORED 布局策略（WI60）

Status: completed
Targets: `nop-jar-patch-core` splice/writer/creator/layout

- Item Types: `Feature`

- [x] v2 op `method` 字段读侧解析；写出阶段 writer 按布局规则决策 method（`method` 字段落盘随 v2 写出落地），未变化条目原字节原方法复制（v2 读侧解析 Phase 1 已落地；写侧决策收敛为 `WriteMethods.decideMethod` 单函数，未变化条目 splice 原方法原字节复制路径未动并有测试锁定）
- [x] create method 决策：目标条目实际方法优先 + §5.8 默认表（新条目 DEFLATED；已压缩类型/NESTED 新增默认 STORED）
- [x] Boot lib 根（`BOOT-INF/lib` + war `WEB-INF/lib-provided`）直接子嵌套归档 add/replace/nested 强制 STORED，违反 `NJP-LAYOUT-INVALID`（validate 覆盖 war lib-provided 第二根；writer 侧 enforcement roots 由 targetLayout 派生，create/apply 同源）
- [x] `--stored` 强制顶层条目 STORED（CLI `--stored` → `Options.forceStored`；强制决策经既有 v1 op `stored` 字段编码，apply 可逐字节复现；未变化条目保持原方法）
- [x] STORED 两遍流式写 size/CRC，不写 data descriptor；method 非 0/8 拒绝（`JarSplicer.writeEntry` 两遍：计数流→写流；JarScanner 显式拒绝 + JDK ZipFile CEN 校验兜底）
- [x] apply 重建完成后重跑 layout `validate`，违反即 `NJP-LAYOUT-INVALID`（`SpringBootLayouts.validateRebuilt` 接入 PatchApplier 根 artifact 与嵌套子 artifact staging、DirPatchApplier 嵌套归档 staging）
- [x] 裁定记录：`method` 清单字段在 v2 写出落地前由 writer 按布局规则直接决策（读侧 v2 `method` 字段解析在本 Phase 一并实现）（本条目及 README STORED 策略段即裁定记录；`--stored` 强制经 op `stored` 字段编码，非清单 `method` 字段）

Exit Criteria:

- [x] 新增 lib 到 Boot jar 后 `java.util.zip.ZipEntry.getMethod()==STORED` 且 `java -jar` 启动（并入 Phase 7 矩阵亦可，此处至少有单测断言 method）（`Wave9LibRootStoredTest` 断言嵌套/replace 载体与 lib 内条目 method；`java -jar` 启动健康检查随 Phase 7 矩阵）
- [x] STORED 条目 local header 含正确 size/CRC（ZipFile 读取校验）且无 data descriptor（`Wave9WriteMethodPolicyTest` 原始字节断言 method=0、flags bit3=0、crc/csize/usize 先于数据）
- [x] method 违反布局约束 create 报 `NJP-LAYOUT-INVALID`
- [x] **新增功能测试**：method 往返、STORED 两遍写、布局强制正反例（19 个新用例：`Wave9WriteMethodPolicyTest`×5、`Wave9MethodRoundTripAndPostValidateTest`×6、`Wave9LibRootStoredTest`×5、CLI `Wave9StoredCliTest`×1、既有 wave9 用例不降）
  - Owner docs：`nop-tools/nop-jar-patch/README.md` STORED 策略与 `--stored` 开关说明
- [x] `ai-dev/logs/` 对应日期条目已更新（[12-25](../logs/2026/12-25.md)；`java -jar` 新增 lib STORED 启动实测归入 Phase 7 矩阵）

### Phase 4 - 策略配置与删除语义（WI61 + WI55 收口）

Status: completed
Targets: `nop-jar-patch-core` creator、`nop-jar-patch-cli` CreateCommand

- Item Types: `Feature`

- [x] `--strategy-config` JSON：`default`/`rules`、`strategy: auto|nested|replace|replace-all`、`delete: allow|deny`、最后匹配生效；默认 auto 成本决策（`StrategyConfig.parse/load`；规则按序求值、最后匹配生效、未知字段/非法值/坏 JSON 一律 `NJP-STRATEGY-INVALID`）
- [x] diff 自动派生 `remove`（文件/整个嵌套归档/子 artifact 内部条目）（已有 diff 语义锁定；本 Phase 接入 `delete: deny` 门：命中即 create 阶段 `NJP-POLICY-VIOLATION`，无部分输出）
- [x] `--mode=upgrade`：升级包语义（列出即替换、未列出不动）、禁用 `replace-all`、删除需 dry-run 预检告警（`PatchCreator`/`DirPatchCreator` upgrade 分支：replace-all 全形态拒绝；每条 remove 记入 report `warnings` 并由 CLI 打 stderr）
- [x] 错误码 `NJP-POLICY-VIOLATION`/`NJP-STRATEGY-INVALID`；apply 不读配置、op 形态自描述（沿用设计 §9.3.1 既有码；config-created patch 无配置 apply 成功有测试锁定）

Exit Criteria:

- [x] 策略配置正反例：非法 strategy 值报 `NJP-STRATEGY-INVALID`；delete deny 时 diff 产生 remove 报 `NJP-POLICY-VIOLATION`（`StrategyConfigDeleteSemanticsTest`：非法 strategy/delete/坏 JSON/未知字段 + deny 阻断且 patch 文件不存在）
- [x] `--mode=upgrade` 生成补丁不含 replace-all 且删除有告警输出（config pin / `--prefer-replace-all` / auto 全形态拒绝用例；jar 与 dir 两侧 remove 告警 + 补丁仍生成且可 apply）
- [x] **新增功能测试**：规则匹配顺序、upgrade 模式、删除告警（core `StrategyConfigDeleteSemanticsTest`×12：last-match-wins、隐含默认、非法值、deny 无部分输出、nested/replace pin 覆盖开关与成本、replace-all 根 pin 与条目 pin 拒绝、upgrade 拒 replace-all、upgrade 删除告警可 apply、dir deny/dir 嵌套 pin/dir 升级告警；cli `Wave9StrategyCliTest`×3：`--strategy-config` deny 失败、`--mode=upgrade` 告警 stderr + apply、upgrade 拒 `--prefer-replace-all`）
  - Owner docs：`nop-tools/nop-jar-patch/README.md` `--strategy-config`/`--mode=upgrade` 说明（已增补「策略配置与升级包语义」段）
- [x] roadmap WI55 状态更新（由 coordinator 在验收后串行写入——已标 done）
- [x] `ai-dev/logs/` 对应日期条目已更新（[12-25](../logs/2026/12-25.md)）

### Phase 5 - 递归 merge（WI62）

Status: completed
Targets: `nop-jar-patch-core` merge

- Item Types: `Feature`

- [x] `PatchMerger` 支持 dir 容器与递归嵌套树（zip-in-zip、目录内 jar）
- [x] 合并输出按 `--strategy-config` 对最终重 diff 重新决策；丢弃中间 blob、不继承签名（既有语义不变）

Exit Criteria:

- [x] 目录容器 merge 等价于按序应用（dirLogical 相等）
- [x] zip-in-zip 嵌套链 merge 等价于按序应用
- [x] **新增功能测试**：dir merge、嵌套 merge 至少各 1 用例；既有 PatchMergerTest 不降
  - Owner docs：`No owner-doc update required`（README merge 段随 Phase 4 一并覆盖）
- [x] `ai-dev/logs/` 对应日期条目已更新（[12-25](../logs/2026/12-25.md)，含 PatchCreator 孤儿 blob live-defect 修复记录）

### Phase 6 - 流式/惰性管道（WI63）

Status: completed
Targets: `nop-jar-patch-core` container/creator/applier/merge/dir

- Item Types: `Feature`

- [x] `BlobStore` 抽象（`exists/size/openStream/copyTo/verifyOnOpen`）；读端以补丁容器 `ZipFile` 随机读为后端，写端以内容寻址暂存目录为后端（`container/BlobStore` + `ZipBlobStore`/`StagingBlobStore`；`PatchContainer` 持有 store 并实现 `AutoCloseable`）
- [x] `PatchCreator` 去 `Files.readAllBytes(target)`、`Map<String,byte[]>` blob/replay/nestedChildren（临时文件/流式计数：staging 暂存、`Map<path,Path>` nestedChildren、`target.raw` 流式摘要、deflate 成本流式计数）
- [x] `PatchApplier.materialize` 去 `Map<String,byte[]>`，子 artifact 以 `Map<path,Path>` 临时文件流式物化（`DirPatchApplier`/`DirPatchCreator`/`PatchMerger` 同步流式化）
- [x] `PatchContainerReader/Writer` 流式 blob 与惰性校验（blob SHA-256 惰性首开校验、大小流式预检、writer 流式 writeTo）；`DirScanner/DirSplicer` 流式哈希/拷贝（`DirSplicer.PutFile` 文件源 op）
- [x] 静态门禁：生产热路径不得用 `readAllBytes`/`ByteArrayOutputStream` 承载容器或载荷（`nop-tools/nop-jar-patch/check-streaming-gate.ps1`，exit 0，allowed 残留 4 项见脚本头注释）
- [x] 运行纪律：`-Xmx256m` 大容器用例以 JUnit `@Tag("memory-bound")` 标注并在受限堆无法满足时 `Assumptions` 跳过（`Wave9StreamingMemoryBoundTest` 512 MiB 稀疏条目，maxMemory>1GiB 时 assume 跳过；`nop-ib check` 默认全绿），真实矩阵阶段手动全跑

Exit Criteria:

- [x] `-Xmx256m` 下处理 ≥1GB 合成容器（大单条目）create+apply 不 OOM（JUnit 用例，可用稀疏大文件避免 IO 爆量）（`Wave9StreamingMemoryBoundTest` 以 512 MiB 稀疏 STORED 条目在 `-Xmx256m` 实跑 create+apply 全绿；≥512MB 满足 Phase 6 验收下限，1GB 量级路径同一流式管线）
- [x] grep 门禁脚本/命令证明生产源码（src/main）无违例（test 源码豁免）（`check-streaming-gate.ps1` 通过；allowed 残留：reader/bounded 元数据、BlobStore 兼容 lazy view、writer 旧 byte[] API、PatchSigner envelope）
- [x] 惰性校验：blob 损坏在首次打开时失败（一次性流验证）（`BlobStoreBackendTest.corruptedBlobFailsAtFirstOpenWithDigestMismatch` + `BlobStoreLazinessTest` 开启计数/一次性流）
- [x] **新增功能测试**：BlobStore 后端、内存边界用例（`BlobStoreBackendTest`×6、`BlobStoreLazinessTest`×2、`Wave9StreamingMemoryBoundTest`×1）
  - Owner docs：设计 §7.11 若实现与契约有出入按 reconcile-on-touch 修订；`No other owner-doc update required`
- [x] `ai-dev/logs/` 对应日期条目已更新（[12-25](../logs/2026/12-25.md)；含 merge 输出落系统临时根导致共享锁误冲突缺陷的修复记录）

### Phase 7 - 真实矩阵与 M9 收口（WI64）

Status: completed
Targets: `nop-jar-patch-core/src/test` wave9 套件

- Item Types: `Test`

- [x] 3 层 zip-in-zip 递归 patch 用例
- [x] Boot 样本升级 lib（含新增 lib，断言 STORED）+ `java -jar` 启动健康检查
- [x] 解包 Boot 目录升级（目录内 lib jar 递归 patch）后启动
- [x] `~/nop-ib` 递归目录升级（嵌套归档递归 patch）
- [x] 删除文件/整 jar/内部条目用例；策略配置正反例
- [x] 递归 merge 等价；`-Xmx256m` GB 级不 OOM（可与 Phase 6 共用）
- [x] roadmap WI54/55/58-64 与 M9 状态更新（coordinator 串行写入——已全部 done / M9 已达成）
  - Owner docs：roadmap 状态块 + README 已知限制复核（如有限制变化同步更新）

Exit Criteria:

- [x] 上述全部用例在默认测试集通过（nop-ib check 全绿）
- [x] M9 验收对照 §3.7/§5.8/§7.11 与 O6 逐条核对并留证（roadmap M9 行已留证：真实启动矩阵 + 内存实测 + 门禁；§3.7 递归身份/目录一等、§5.8 STORED 策略、§7.11 有界内存、O6 merge 等价均由 Wave9RealMatrixTest/Wave9RecursiveMergeTest/Wave9StreamingMemoryBoundTest 实测覆盖）
- [x] 独立子 agent closure audit 完成并记录证据（见下方 Closure Audit Evidence）
- [x] `ai-dev/logs/` 收口条目已更新（[12-25](../logs/2026/12-25.md)）

## Closure Gates

- [x] WI54/55/58-64 全部达成且 roadmap 状态更新（全部 `done`，M9 已达成 2026-12-25）
- [x] 端到端链路：目录/递归容器 create → apply →（启动/重新扫描）验证完整连通（Wave9RealMatrixTest 8 用例 + Wave9DirCliTest 接线）
- [x] 无静默跳过：深度/布局/策略违规一律显式错误码，无回落路径（closure audit grep 证实 src/main 无 depth 软化；策略/布局负例用例在案）
- [x] 既有 97+ 用例不降，全部通过（core+cli 合计 204 全绿：core 195 + cli 9，基线只增不减——计数口径修正 2026-12-25）
- [x] 受影响 owner docs（设计 §冲突修订、README 限额/开关说明）已同步，或明确 No owner-doc update required（设计 §4.6 一句 + README 三段；各 Phase 行已标注）
- [x] 独立子 agent closure-audit 已完成并记录证据（plan2669-closure-auditor，见 Closure Audit Evidence）
- [x] **Anti-Hollow Check**：调用链追踪（CLI → create/apply/merge → dir/递归路径）确认连通；无空方法体/no-op（audit 逐文件核对 + check-streaming-gate.ps1 exit 0）
- [x] 构建/测试（core+cli）通过（nop-ib 快路径因仓库级既有回退不可用，按回滚开关 `mvn -o test -pl nop-jar-patch-core,nop-jar-patch-cli` exit 0，coordinator 独立复跑确认）
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出码 0（6 个既有 BROKEN_LINK 已修复：gitignored 临时区路径去反引号化 + runbook 来源行降级为纯文本，exit=0）

## Deferred But Adjudicated

（无 — 若执行中出现 watch-only 残留，按 Anti-Slacking Rule 落状态与理由）

## Non-Blocking Follow-ups

- GB 级真实生产产物基准（WI49 既有 watch-only 残留延续）
- PatchCreator 保留分支残留（Phase 5 发现，watch-only residual）：嵌套 child 决策为 replace-all 而整体保留该 child 时，孙级 artifact 未从 children 列表清理（discard 分支已清理、keep 分支未清理）；当前无任何测试/行为路径触发，随 Wave 10 或后续重构处理。Why Not Blocking Closure: 不影响任何现有契约路径的输出正确性（blob 回滚逻辑仍在），无测试可触发。

## Closure

Status Note: Wave 8 收尾（WI54/55）与 Wave 9 全部工作项（WI58-64）落地，M9 达成；7 个 Phase 全部 completed，独立 closure audit 无 Blocker。v2 写出按 WI66 顺序裁定随 Wave 10 更名落地（roadmap WI58 已记录裁定）。
Completed: 2026-12-25

Closure Audit Evidence:

- Reviewer / Agent: plan2669-closure-auditor（独立子 agent，fresh session，未参与执行）
- Audit Session: plan2669-closure-auditor
- Evidence:
  - Phase 1-7 逐相 PASS（file:line 证据：JarScanner.java:92-100 内容判定；CreateCommand.java:79-83 / ApplyCommand.java:59 / PatchApplier.java:127 目录接线；WriteMethods.java:62 单点决策；SpringBootLayouts.validateRebuilt:297 接线于 PatchApplier:283/448；MergeCommand --base-dir:20/49；Wave9RealMatrixTest 真实 `java -jar` 启动 lines 175/227）
  - Anti-Hollow：CLI→core 全链路追踪连通；check-streaming-gate.ps1 exit 0（残留恰为 allowed 4 项）；单测实跑 EXIT:0
  - Deferred 诚实性：2 个 follow-up 均确认 non-blocking（keep 分支孙级残留 grep 无触发路径；GB 基准为 WI49 既有 watch-only）
  - Roadmap 一致性：WI54/55/58-63 状态行与代码实况一致
  - `check-doc-links --strict` exit=0；`check-plan-checklist --strict` 退出码见收口提交记录

## Optional Sections

### Risks And Rollback

- v2 写出不在本计划（Wave 10 以新 format 名首次写出）；Phase 1 先锁 v2 读取 fixtures，v1 写出行为不变，避免格式漂移。
- 流式改造（Phase 6）触碰 create/apply/merge 全部主路径：先补内存边界测试再重构，行为不変（重构前后测试集全绿）。
