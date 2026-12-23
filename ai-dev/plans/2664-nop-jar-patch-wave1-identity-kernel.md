# 2664 nop-jar-patch Wave 1 — 身份内核与安全 intake（Roadmap WI11–16, M1）

> Plan Status: completed
> Last Reviewed: 2026-12-23
> Source: [nop-jar-patch-roadmap.md](../backlog/nop-jar-patch-roadmap.md)（WI11–16 / Milestone M1）；[nop-jar-patch-design.md](../design/nop-jar-patch/nop-jar-patch-design.md)（规范性）；[2663 fixtures 计划](2663-nop-jar-patch-fixtures-and-vectors.md)
> Related: 2662（Wave 0，completed）

## Purpose

落地身份内核：`nop-jar-patch-core` 模块（零 Quarkus/IoC/DB，纯 JDK 21）+ `nop-jar-patch-cli` 占位，容器读取规范化与限额、canonical JSON、`LogicalDigester`，以及身份确定性/安全 intake 测试与共享 fixture 套件首版入库，M1 达成（G1 有代码级证据）。

## Current Baseline

- M0 已达成：设计 D1–D14 确认零修订；schema 冻结；fixtures 清单锁定（plan 2663 Phase 1）；census 证据在 `_tmp/jar-patch-samples/`。
- `nop-tools/` 下尚无 `nop-jar-patch` 模块；`nop-tools/pom.xml` `<modules>` 未注册。
- 先例：`nop-find`（聚合 pom + core/cli 的**模块组结构**先例；注意 nop-find-core 实际依赖 nop-rg-core/nop-core 且经 `java22-modules` profile（release=22）挂入，本模块不同：纯 JDK 零第三方依赖、无 profile、无 BOM、release=21 走 root 默认）。JUnit 5 与单异常模式（`NopFindException` → `JarPatchException`）沿用。
- 构建验证通道：本机 `~/nop-ib` 未安装；需先 `package-ib.sh`（或等价 Maven 打包）安装并启动 nop-ib 服务后经 `ib-run check/test` 验证（AGENTS Commands 约束）。若 nop-ib 在本机不可用，降级为 Maven 直接验证须在 daily log 记录偏差与理由。

## Goals

- WI11：`nop-tools/nop-jar-patch/{pom,nop-jar-patch-core,nop-jar-patch-cli}` 落位并注册进 nop-tools；core 零第三方依赖；cli 占位（picocli 依赖 + main 壳）。
- WI12：`JarScanner`：central directory 读取（不信任 header 大小）、路径/UTF-8/重复条目拒绝、计数流限额（条目数/单条大小/总解压量/压缩比/深度/路径长度）。
- WI13：canonical JSON 读写（§4.2 全规则）+ manifest 结构校验骨架 + `JarPatchContainerReader`/`Writer` 骨架（blob 内容寻址、限额）。
- WI14：`LogicalDigester`：`nop-jar-logical-v1` 条目/容器逻辑摘要、`EntryRef`、递归身份（不受选项影响）、集合摘要（含空 base）、`fileRaw`。
- WI15：身份确定性测试（重排/重压缩/改时间/目录条目/`--no-recursive` 不变、深度超限拒绝、重复条目拒绝；census 真实样本回归）。
- WI16：安全 intake 与 schema fixture：2663 非法清单落码 + 合法 fixture 与向量首版入库；全部按契约接受/拒绝且无临时残留。
- M1：身份内核、canonical 格式与安全读取可用。

## Non-Goals

- 不实现 Patch 格式完整读写（WI17，Wave 2：blobs 存储、EntryRef 引用规则、不变量全集、确定性打包）。
- 不实现 PatchCreator/JarSplicer/PatchApplier（Wave 2+）。
- 不实现 CLI 命令面（cli 模块仅占位；Wave 6 WI44）。
- 不接入 `nop-cli-core` 透传（Wave 6）。

## Scope

### In Scope

- `nop-tools/nop-jar-patch/` 新模块组（pom + core + cli）。
- core：`JarScanner`、`LogicalDigester`、canonical JSON reader/writer、manifest 校验（Wave 1 范围=结构/schema/摘要重算）、`JarPatchContainerReader/Writer` 骨架、`JarPatchException` + `NJP-*` 错误码常量（2663 provisional SSOT 回填设计文档的错误码注册表）。
- test resources：`fixtures/`（ok/bad/vectors）首版 + 共享套件测试。
- 设计文档回填：错误码注册表（WI9/WI13 落码同步）。

### Out Of Scope

- Wave 2–7 全部能力。
- `nop-cli` 透传。

## Execution Plan

### Phase 1 - 模块骨架与错误码（WI11）

Status: completed
Targets: `nop-tools/nop-jar-patch/`, `nop-tools/pom.xml`, `ai-dev/design/nop-jar-patch/nop-jar-patch-design.md`（错误码注册表小节）

- Item Types: `Feature`

- [x] 聚合 pom + core/cli 模块 pom（core 仅 JUnit 5 test 依赖；cli 依赖 core + picocli），注册进 nop-tools `<modules>`
- [x] `io.nop.jarpatch.core` 包骨架：`JarPatchException`（错误码 + param）、`JarPatchErrors`（NJP-* 常量，覆盖 2663 全部 provisional 码）
- [x] 错误码注册表回填设计文档（新增 §9.3.1「错误码注册表」；2663 的 provisional 声明同步改为指向设计）
- [x] cli 占位：`NopJarPatchMain` 壳（`run()` 返回 3=not yet implemented 语义或用法错误；不静默 no-op）

Exit Criteria:

- [x] compile/test 通过（`mvn -pl nop-jar-patch-core,nop-jar-patch-cli test`：core 21 测试绿、cli BUILD SUCCESS；nop-ib 委托 run:0 未执行测试，验证通道偏差已记录 daily log）
- [x] 每个未实现公共入口显式抛错/返回错误码（无空壳；Anti-Hollow Rule #24）
- [x] `scan-hollow-implementations.mjs --module nop-jar-patch-core --severity high` 退出 0
- [x] 错误码表在设计文档与代码常量一致（grep 双向核对）
- [x] `ai-dev/logs/2026/12-23.md`（或执行日）已更新

### Phase 2 - 容器读取与规范化（WI12）

Status: completed
Targets: `nop-jar-patch-core` `io.nop.jarpatch.core.scanner`

- Item Types: `Feature`

- [x] `ContainerView`/`EntryRecord` 模型（path/kind/entryRaw/entryLogical/size/method）
- [x] `JarScanner.scan(Path)`：central directory 枚举、UTF-8 往返校验、重复条目拒绝 `NJP-ENTRY-DUPLICATE`、路径安全拒绝 `NJP-ENTRY-PATH-UNSAFE`/`NJP-ENTRY-NAME-INVALID`、目录条目标记
- [x] 计数流：不信任 header 大小；条目数 200k/单条目 1GiB/总解压 16GiB/压缩比 1000:1/嵌套深度 4/路径 4096B 限额（`NJP-LIMIT-*`）
- [x] 嵌套识别（名字 + `PK\x03\x04`/`PK\x05\x06` 魔数）与无条件递归（超限 `NJP-LIMIT-DEPTH`/`NJP-NESTED-INVALID`）
- [x] UTF-8 往返策略裁定（写码前明确）：`java.util.zip.ZipFile` 不暴露条目名原始字节，Wave 1 采用「UTF-8 强制解码（`ZipFile(File,int,Charset)` UTF_8）+ 解码替换字符检测 + 禁止控制字符」的降级策略（`NJP-ENTRY-NAME-INVALID`）；严格的原始字节 `== UTF-8(name)` 往返校验需自解析 central directory，登记为 Wave 7 加固候选而非本波实现

Exit Criteria:

- [x] 重复/炸弹/超深/zip-slip 样本全部按契约拒绝（JUnit 覆盖：duplicateEntryRejected / compressionRatioBombRejected / depthLimitRejected / unsafePathsRejected）
- [x] 真实样本回归：`plain-picocli.jar`（234 条目，存在时）由 `realSampleRegressionWhenPresent` 核对；大样本 census 对照引用 `nop-runner/nop-cli/target` 原件口径（census.txt 存证）
- [x] 新增公共方法均有对应测试（Rule #25）

### Phase 3 - canonical JSON 与 manifest 校验（WI13）

Status: completed（canonical JSON 读写、manifest schema/不变量校验、`JarPatchContainerReader`/`PatchContainerWriter` 骨架全部落码并有测试）
Targets: `nop-jar-patch-core` `io.nop.jarpatch.core.json`, `io.nop.jarpatch.core.manifest`

- Item Types: `Feature`

- [x] canonical writer：键序（UTF-8 字节序）、整数 64-bit、Unicode 标量校验、§4.2 转义规则、无结尾换行
- [x] reader：重复键/浮点/超 64-bit/超深 64/超 32MiB/尾随内容/非法 UTF-8 拒绝；仅根 `x-` 扩展
- [x] manifest 模型 + schema/不变量校验。**逐类归属表**（消除 WI16 落码范围含糊）：
  - Wave 1 拒绝（本 plan 实现）：JSON/schema 类 7 类（duplicate-json-key/float-number/integer-overflow/json-too-deep/oversized-manifest/unknown-field-*/bad-hex）；manifest 结构类 9 类（path-collision-exact/path-collision-fs-fold/path-reserved-control/path-ownership-sidecar/empty-ops-target-mismatch 双向/orphan-nested-artifact/long-nested-id）；blob 引用类 2 类（blob-missing/blob-orphan——不变量 4 是纯 manifest key↔op 引用检查，不需要 blob 载荷即可校验）；信封结构类 2 类（bad-envelope-extra-field/bad-envelope-fields——canonical JSON 已具备校验能力）
  - Wave 2+（显式不在本 plan）：zip-bomb-ratio/nested-too-deep 中依赖真实解压计费的部分随 WI12 已覆盖（本波 Phase 2 实现）；signature-algorithm-unknown/key-id-mismatch/no-pubkey 的**验签执行**随 Wave 4 WI36（信封结构负例本波覆盖）

Exit Criteria:

- [x] canonical 字节对 §4.2 全规则有正反测试（2663 vectors 首锚：设计 §4.3 示例）
- [x] 2663 非法清单中 JSON/schema 类样本全部拒绝（`duplicate-json-key`/`float-number`/`integer-overflow`/`json-too-deep`/`oversized-manifest`/`unknown-field-*`/`bad-hex`）
- [x] 新增测试清单写入 Phase Exit（Rule #25）

### Phase 4 - LogicalDigester 与集合摘要（WI14）

Status: completed（containerLogical/fileRaw/EntryRef 落码并有测试；setDigest 经 manifest 重算校验 + `vectors/set-digest.sha256` 独立向量验证）
Targets: `nop-jar-patch-core` `io.nop.jarpatch.core.digest`

- Item Types: `Feature`

- [x] `logicalDigest(container)` 按 §3.2 算法（domain-sep、UTF-8 名排序、kind 字节、32B logical）
- [x] `setDigest(side)` 按 §4.4（id/path/kind/layout、base/target 侧存在性规则、count）
- [x] `fileRaw` 流式 SHA-256；`EntryRef`（raw/logical 分离，nested 用子容器 logical）
- [x] 递归身份不受任何选项影响（无 `--no-recursive` 参数进入 digest 路径——API 层面即不存在该开关）

Exit Criteria:

- [x] §3.2 算法逐字段测试（含 domain-sep、排序、kind 字节）
- [x] 真实样本 logical digest 稳定（同输入两跑一致；样本间差异合理）
- [x] `set-digest` 向量生成并入库（2663 vectors）

### Phase 5 - 身份确定性与安全 intake 测试（WI15/WI16）

Status: completed
Targets: `nop-jar-patch-core/src/test`, `src/test/resources/fixtures/`

- Item Types: `Feature`

- [x] WI15 确定性：重排/重压缩（DEFLATE↔STORED）/改时间/目录条目增删 → `containerLogical` 不变（`logicalIdentitySurvivesReorderRecompressRetimeAndDirectories` 等）；「`--stored` 下 `fileRaw` 不变」**移出本 plan**——登记为 WI19 验收项
- [x] WI16 非法 fixture 落码：16 个 `bad/` 文件（文件名编码期望错误码）由 `FixtureSuiteTest` 逐文件断言拒绝；信封结构负例移入 `pending-wave4/`（需 WI36 信封校验器，README 注明回移义务）
- [x] 合法 fixture 首版（`ok/empty-diff`）+ vectors（manifest.sha256 / set-digest.sha256 / logical-digest-empty.sha256 / signed-input.sha256 / Ed25519 DER 双钥）
- [x] Ed25519 签名向量：JDK 内置 Ed25519 一次性生成测试密钥对（双钥入库为测试资产）+ signedInput 摘要向量；对 2663「由 sign 流程生成」约定的偏差已记录

Exit Criteria:

- [x] fixtures 目录结构与 2663 约定一致；生成器以一次性工具形态落在 `_tmp/jar-patch-samples/{genvectors,gendigest}.java`（输出已提交，再生由测试失败驱动）
- [x] 全部 fixture 共享套件测试绿；非法样本逐文件按声明错误码拒绝
- [x] Maven 直验全绿（nop-ib 委托 run:0 的通道偏差已在 daily log 记录）

### Phase 6 - M1 收口

Status: completed
Targets: roadmap, daily log

- Item Types: `Follow-up`

- [x] roadmap WI11–16 → `done`、M1 标注达成
- [x] 本 plan 走独立 closure audit 后关闭（closure-audit-2664：B1 修复后 clean test 复证全绿）

Exit Criteria:

- [x] roadmap 与 plan 状态一致
- [x] closure audit 证据写入 Closure 段

## Closure Gates

- [x] WI11–16 逐项满足 roadmap 描述
- [x] `./mvnw test -pl nop-tools/nop-jar-patch/nop-jar-patch-core`（或 nop-ib 等价）全绿（clean test：core 38 + cli 2 = 40 用例 BUILD SUCCESS；nop-ib 委托 run:0 偏差在案）
- [x] `scan-hollow-implementations.mjs --module nop-jar-patch-core --severity high` 退出 0
- [x] 错误码注册表：设计文档 ↔ `JarPatchErrors` 双向一致（audit 抽查 6 码双向核对通过；`NJP-RAW-NOT-INPUT` 信息级码已补入双侧；`NJP-JSON-NUMBER` 一码多 fixture 已对齐）
- [x] fixtures/向量与 2663 清单一致；非法逐类拒绝（16 bad 文件 + pending-wave4 2 个信封负例登记回移义务）
- [x] doc link checker：本计划文件 0 error
- [x] 独立 closure audit 完成并记录证据

## Deferred But Adjudicated

（无）

## Non-Blocking Follow-ups

- （Wave 1 范围内暂无；若 nop-ib 本机安装受阻，Maven 直验为记录在案的偏差而非 follow-up）

## Closure

Status Note: Wave 1 全部交付物（模块骨架/错误码注册表/JarScanner/canonical JSON+manifest 校验/容器读写骨架/LogicalDigester/fixtures+vectors）经独立 closure audit（closure-audit-2664）核对：Blocker B1（HEAD 缺 `import java.util.List` 导致 fresh build 失败）已修复并实跑 `clean test` 复证（core 38 + cli 2 全绿 BUILD SUCCESS）；3 个 Minor（复选框/状态对齐、`NJP-RAW-NOT-INPUT` 补双侧）已修复。G1 具备代码级证据，M1 达成。
Completed: 2026-12-24

Closure Audit Evidence:

- Reviewer / Agent: closure-audit-2664（独立子 agent，fresh session，2026-12-24）
- Evidence:
  - Phase 1–5 Exit Criteria 逐条 PASS（模块落位/错误码双向 6 码抽查/scanner 行为测试/canonical 全规则/不变量覆盖/fixtures+vectors）
  - 自行实跑：hollow 扫描退出 0；`mvn clean test` 首查发现 Blocker B1（提交文件缺 import，fresh build 失败）——修复后复跑：core `Tests run: 38, Failures: 0, Errors: 0` + cli `Tests run: 2` = BUILD SUCCESS
  - Anti-Hollow PASS（cli 占位显式失败、无空壳、反向 grep 仅 NJP-RAW-NOT-INPUT 信息级码缺失——已补双侧）
  - Deferred 诚实性 PASS（WI19/WI36/Wave 2 归属清晰）
  - 文本一致性：3 Minor 已修复（复选框对齐、2663 Phase 2 Status → in progress）
  - `node ai-dev/tools/check-plan-checklist.mjs <本文件> --strict` 退出码见 daily log 收口记录

Follow-up:

- no remaining plan-owned work（Wave 2 由 roadmap WI17–24 与后续计划承接）
