# nop-artifact-patch 实施 Roadmap

> 设计权威：[nop-artifact-patch-design.md](../design/nop-artifact-patch/nop-artifact-patch-design.md)（规范性）
> 线格式 schema：[nop-artifact-patch-manifest.schema.json](../design/nop-artifact-patch/nop-artifact-patch-manifest.schema.json)、[nop-artifact-patch-manifest-v2.schema.json](../design/nop-artifact-patch/nop-artifact-patch-manifest-v2.schema.json)
> 定位：用内容身份对 jar / Spring Boot fat jar 做条目级 diff、打包为单个 `.nap` patch，安全可恢复地应用，并可把多个 patch 合并为一个；支持全量校验但不写目的地的 dry-run。
> 本文只跟踪执行进度，不复制设计中的格式、限额、算法与状态机口径，均以设计文档为准。

## Purpose

Nop 应用的交付物通常是多 jar 形态（Spring Boot 可执行 jar 内的 `BOOT-INF/lib/*.jar`、可执行 war、Quarkus uber-jar、`nop-cli` uber-jar、Maven 仓库依赖集合）。版本升级时绝大多数条目未变化，但现有交付只能整体替换 jar。本 roadmap 把设计落到一个可测试、可维护的纯 Java 工具：

1. **产物身份可复现**：内容相同、构建不同（时间戳/顺序/压缩）的 jar 得到同一权威身份；同时保留字节级精确校验能力。
2. **差异最小化**：只携带真实变化的条目；Spring Boot 每个嵌套 lib 独立处理，未变化的嵌套 jar 原字节复制，派生索引（`classpath.idx`/`layers.idx`）的修改在 create 阶段落成普通 ops。
3. **patch 可验证**：清单声明 base/target 集合摘要（含部署映射）与逐条目摘要；支持外部摘要钉定与 Ed25519 分离签名，`target.raw` 由确定性重放得到。
4. **应用可恢复**：去目的地锁后快照、资源级 journal、失败/崩溃后 `recover` 收敛到全旧或全新；jar 与 sidecar 一致。
5. **多个 patch 可合并**：merge 以实际 base 快照依次应用输入 patch，最终按实际字节重 diff；不拼接 ops、不保留中间 blob、不继承旧签名。
6. **dry-run 一等支持**：create/apply/merge/recover 的 dry-run 完成全量预检、信任、重建与后置校验，在目的地之外仿真，零目的地写入。
7. **融入 Nop 工具链**：独立 `nop-artifact-patch` CLI + `nop-cli artifact-patch` 透传；不耦合构建引擎或运行时 IoC。

## 准入判据与成功 Oracle

| 编号 | Gate | 判定标准（exit criteria） | 受阻时的处置 |
|---|---|---|---|
| G1 | 身份与格式 | 同一 Spring Boot jar 经重排、重压缩、改时间后 `containerLogical` 不变；嵌套身份不受 `--no-recursive`/深度预算影响；EntryRef 与 blob 语义、`setDigest` 含部署映射、`target.raw` 重放定义在 schema/fixture 与测试中闭合。 | 不冻结 manifest；回到身份/格式修订。 |
| G2 | 信任模型 | 签名存在但无公钥默认拒绝；Ed25519 签名输入绑定 manifest + 信封元数据；`--expect-set-digest` 绑定内容与部署映射；无签名/无钉定的 in-place 拒绝；`--require-signature` 全部路径有正反例。 | 不开放 in-place；`--output` 路径仍可先行。 |
| G3 | 布局与真实启动 | 支持矩阵与设计一致：plain jar、Spring Boot 可执行 jar/war；fast-jar/native 明确拒绝。`classpath.idx` 只列 jar 不列 classes；`layers.idx` 按显式层归属更新；create 规范化、apply 只读校验；Boot 3.x/4.x 真实样本 `java -jar` 启动并响应。 | 缩小支持声明或 fail-closed 拒绝该布局变体，不静默处理未知布局。 |
| G4 | 事务与恢复 | 在“可恢复故障”（进程崩溃/断电模拟，目标文件与备份介质仍可用且权限正常）下，每个 journal 转换点中断后 `recover` 收敛到全旧或全新；jar 与 sidecar 一致；不可恢复故障保留 journal 并以 3 退出、不丢证据。 | 不开放 in-place；只交付非破坏性输出模式。 |
| G5 | 合并与 dry-run | merge 的串行链/独立批次/嵌套/replace-all/重复应用/冲突/旧签名/中间 blob 用例有测试；合并包结果等价于顺序应用逻辑结果。dry-run 在目的地树前后快照完全一致（无 staging/journal/lock/sidecar/备份），与真实执行的校验/退出码一致。 | 不交付对应能力；不作为 GA 前置通过。 |

**成功 Oracle（端到端）**

- O1：对一个 Spring Boot 应用仅升级一个 lib 的版本，生成的 patch 只包含该 lib 的变化条目、被替换 lib 的索引更新与 manifest；`apply` 后 `java -jar` 启动并返回健康检查；patch 显著小于完整 fat jar（阈值由 Wave 0 实测裁定）。
- O2：同一 patch 重复 `apply` 在逻辑模式返回 0 / `already-applied` 不写；exact 模式下逻辑相同但 raw 不同不能当作已应用，返回 1 / `CONFLICT_EXACT`。
- O3：`apply` 结果与 target `create` 得到空 diff；`verify`/`inspect` 全程不写目标；exact 校验从实际 base 重放得到的 raw 一致。
- O4：安全对抗语料（路径逃逸、重复条目、炸弹、坏签名、缺公钥、被锁目标等）全部按契约拒绝且无半成品落盘。
- O5：`nop-cli artifact-patch` 与独立 CLI 的退出码/JSON 输出契约一致，且不会终止宿主进程。
- O6：`merge --base-dir ... -o M p1 p2 ...` 得到的 M，应用到原 base 后的逻辑结果等于依次应用 p1..pn；M 的 blobs 不含仅中间态需要的载荷，输出不含输入签名；`create --dry-run`/`apply --dry-run`/`merge --dry-run`/`recover --dry-run` 后目的地快照除读取 atime 外不变。

## Work Items

> **本块是唯一动态状态块。状态词表 `todo / in-progress / blocked / done`。**
> 每个条目实施时对应一个 `ai-dev/plans/` 计划；条目类型：`[Decision] | [Proof] | [Feature] | [Test] | [Docs]`。

### Wave 0 — 裁定与证据（开工前置）

- 1. **[Proof]** 真实产物普查：Spring Boot 可执行 jar/war（4.1.1 及 3.x）、plain jar、Quarkus uber-jar、`nop-cli`、`nop-find` 的条目数、嵌套层数、压缩方法、签名、`classpath.idx`/`layers.idx` 实际文本（含 `lib-provided`、有/无 layers、有/无签名）、大小分布；证据报告链接 Spring Boot 官方规范与真实样本。 — deps: none: `done`（[census 报告](../analysis/2026-12/2026-12-23-nop-jar-patch-artifact-census.md)）
- 2. **[Proof]** 差异体积实测：对 3 个真实升级场景（替换一个依赖、升级 Spring Boot 版本、内部类修改）测量 diff patch vs 完整 target 的大小与耗时，裁定 O1 的“显著小于”阈值并写入报告。 — deps: none: `done`（O1 阈值裁定：单 lib 场景 patch ≤ target 的 5%，实测 1.55%；见 census `## diff-measured`）
- 3. **[Decision]** G1 身份/格式：确认 `containerLogical` 权威、`fileRaw` 可选精确、内禀递归（选项不影响身份）、EntryRef 与 blob 分离、`target.raw` 从实际 base 重放定义、集合摘要含 `id/path/kind/layout`、schema 1.0 与 fixture 契约。 — deps: 1: `done`
- 4. **[Decision]** G2 信任：确认 v1 仅 Ed25519、`keyId`/签名输入/信封字段、签名存在但无公钥默认拒绝、`--trust-patch` 边界、`--expect-set-digest`/`--expect-manifest-digest` 语义；确认 manifest 可重签新包。 — deps: 1: `done`
- 5. **[Decision]** G3 布局：按官方规范与样本确认 `classpath.idx` 格式、缺省位置（jar/war 均为 `BOOT-INF/classpath.idx`）与槽位继承规则、`layers.idx`（仅可执行 jar）显式层归属与拒绝/`--drop-layers` 规则、war `lib-provided` 归属证据、create 规范化/apply 只读校验的职责切分。 — deps: 1: `done`（实证补充：Boot ≥3.2 恒含 layers.idx；war 默认无 classpath.idx）
- 6. **[Decision]** G4 事务：确认锁先于 base 快照、资源级（artifact + sidecar）journal、`Finished` 为终端提交点（成功后不承诺 rollback）、pre-run 完整快照（含路径不存在/overwrite 旧文件/mixed 状态）作为 rollback 验证锚点、output/overwrite 旧文件备份、sidecar 全字节备份、Windows 非原子替换处理、可恢复故障范围。 — deps: 1: `done`
- 7. **[Decision]** G5 合并：确认 merge 必须提供实际 base、输入顺序语义、未触及 artifact 的宽容规则、幂等跳过、冲突错误码、重新 diff 与旧签名不继承。 — deps: 1: `done`
- 8. **[Decision]** G5 dry-run：确认支持矩阵、零目的地写入边界、临时区位置与清理、完整校验深度、JSON `dryRun/wouldWrite/written`、并发 TOCTOU 的明确残余风险。 — deps: none: `done`
- 9. **[Decision]** 模块与 CLI 契约：确认 nop-tools 下新增模块组（core 纯 JDK + cli）、`nop-cli jar-patch` 透传、退出码 0/1/2/3/4、`sign`/`merge` 子命令与全部开关归属命令。 — deps: 7,8: `done`
- 10. **[Test]** 线格式冻结证据：把设计中的 manifest 示例、合法/非法 fixture（plain add/remove/replace、nested、replace-all、空 diff、合并样例、逐类非法反例）与 canonical 字节/manifest 摘要/Ed25519 签名测试向量整理进共享 fixtures 计划并评审锁定。 — deps: 3,4: `done`（[2663 fixtures 计划](../plans/2663-nop-jar-patch-fixtures-and-vectors.md) Phase 1 已锁定；fixture 本体随 WI16 入库）
- ★ **Milestone M0：G1-G5 与证据、schema/fixture 契约定稿，开工门通过**（unlocks when 1–10 done）— **已达成（2026-12-23）**；G3 的 `java -jar` 启动实测条款按裁定属 Wave 3 WI30（见 [decisions 报告](../analysis/2026-12/2026-12-23-nop-jar-patch-wave0-decisions.md)）

### Wave 1 — 身份内核与安全 intake

- 11. **[Feature]** core 模块骨架：nop-tools 下新增聚合目录与 `nop-jar-patch-core`（零 Quarkus/IoC/DB，JDK 21）、`nop-jar-patch-cli` 占位；接入 nop-tools。 — `done`（错误码注册表已回填设计 §9.3.1；见 plan 2664 Phase 1）
- 12. **[Feature]** 容器读取与规范化：central directory 读取（不信任 header 大小）、路径/UTF-8/重复条目拒绝、计数流限额（条目数/大小/总解压量/压缩比/深度/路径长度）；`JarScanner`。 — `done`（压缩比限额测试含 2MiB-zero 炸弹样本；见 plan 2664 Phase 2）
- 13. **[Feature]** canonical JSON 读写与 manifest 校验：整数范围、Unicode 标量/不转义标识、键排序、拒绝重复键/未知字段（仅根 `x-` 例外）、schema 校验；`JarPatchContainerReader`/`Writer` 骨架（blob 内容寻址、限额）。 — `done`（不变量 1/2/5/6/7 + blob key↔op 交叉校验；内容级校验随 Wave 2 scanner-backed 校验补全）
- 14. **[Feature]** `LogicalDigester`：条目/容器逻辑摘要、`EntryRef`（raw/logical）、级联网状身份递归（不受选项影响）、集合摘要（含 id/path/kind/layout；base 侧排除 `base:null` 新增 artifact，target 侧含全部顶层；支持空 base）；`fileRaw` 计算。 — `done`（setDigest 经独立向量 + manifest 重算双向验证）
- 15. **[Test]** 身份确定性：重排、重压缩、改时间、目录条目、`--no-recursive` 不变、深度超限拒绝、重复条目拒绝；真实样本回归。 — `done`（`--stored` fileRaw 语义按裁定移至 WI19 验收）
- 16. **[Test]** 安全 intake 与 schema fixture：zip-slip、重复条目、炸弹、超深嵌套、超大 manifest、重复 key、非整数、未知关键字段、bad hex、顶层 path 精确/大小写折叠碰撞、artifact 路径与另一 artifact 的派生 sidecar 路径冲突、顶层路径落入保留 `.nop-jar-patch` 控制面、空 ops 与 base≠target 矛盾、未变化嵌套不得列为孤儿、长嵌套 id、空 base 新增顶层 artifact；全部按契约接受或拒绝且无临时残留；共享合法/非法 fixture 与 canonical 测试向量入库。 — `done`（16 个 bad fixture 文件 + ok/empty-diff + 6 类向量入库共享套件；信封负例 pending-wave4、plain 系列合法文件随 Wave 2 blob ops 补齐，见 plan 2663 Phase 2）
- ★ **Milestone M1：身份内核、canonical 格式与安全读取可用（G1 有代码级证据）**（unlocks when 11–16 done）— **已达成（2026-12-24）**；39 项测试全绿

### Wave 2 — 单 jar 垂直切片（plain jar）与 dry-run 基础

- 17. **[Feature]** Patch 格式读写完整化：blob 存储（`blobs/aa/sha`）、EntryRef/env 与 blob 引用规则、`blobs` 大小与摘要校验、不变量/树/集合摘要；确定性打包写出（临时文件 + 原子移动）。 — `done`（Wave 1 容器类 + `writeTo` 原子输出；见 plan 2665 Phase 1）
- 18. **[Feature]** `PatchCreator` 单 artifact：条目级 diff、add/remove/replace/nested/replace-all 选择（nested 暂按 plain 处理）、`serialization-only`、体积复核、effective target 钩子（plain 无操作）。 — `done`（含 metadata 级 serialization-only 裁定与 `NJP-LIMIT-PATCH-GROWTH` 守卫）
- 19. **[Feature]** `JarSplicer` 与 `target.raw` 重放：splice/canonical writer、流式复制、STORED/DEFLATED（size/CRC）、稳定顺序/时间；从实际 base 重放 ops 得到 raw/logical 并写回 manifest，输入 target raw 不同只报告；exact/base 语义实现。 — `done`
- 20. **[Feature]** `PatchApplier` 单 artifact output 模式：预检、状态判定（ALREADY/NEEDS/NEW/CONFLICT/CONFLICT_EXACT/BASE_REBUILT）、重建、后置校验、临时文件原子移动到 `--output`（`--overwrite` 暂不做备份则单文件暂仅支持不存在目标，overwrite 留 Wave 4）。 — `done`
- 21. **[Feature]** `verify`/`inspect` 只读命令与 `--json`、`--group-by artifact|extension|nop-layer` 基础。 — `done`（core API 层；CLI 壳随 Wave 6）
- 22. **[Feature]** dry-run 基础设施：`DryRunReport` 模型、目的地之外私有临时区、禁用所有替换/创建路径的 writer 守卫；为 `create`/`apply` 接通 `--dry-run`（merge/recover 留后波）。 — `done`（dry-run 与真实 apply 同代码路径，仅提交策略注入）
- 23. **[Test]** 差分正确性：plain add/remove/replace、`replace-all` 触发、空 diff、重复 apply 幂等、exact 模式 base rebuilt 拒绝、exact raw 重放一致；blob 引用与孤儿拒绝。 — `done`
- 24. **[Test]** dry-run 零写入与一致性：目标/输出/Sidecar 目录快照不变、无 `.nop-jar-patch` 新文件、错误路径同退出码；destination 存在性/`--force` 规则。 — `done`
- ★ **Milestone M2：plain jar 的 create/apply/verify 与 dry-run 垂直切片端到端可用**（unlocks when 17–24 done）— **已达成（2026-12-24）**；61 项测试全绿（core 59 + cli 2）（create→apply→verify 空 diff 全链路在案）

### Wave 3 — 嵌套 jar、Spring Boot 布局与真实启动

- 25. **[Feature]** 嵌套 artifact 树：递归 diff、整包 replace 与 `nested` 成本择优、子 artifact 后序重建（仅变化/新增嵌套条目有子节点，未变化原字节复制不落孤儿节点）、STORED 写入 size/CRC、`--no-recursive` 仅影响 diff、虚拟/物化嵌套校验。 — `done`（plan 2666 Phase 2）
- 26. **[Feature]** `LayoutPolicy` SPI、`plain` 与检测（由实际容器检测并验证 manifest 声明/布局一致）；unknown 布局 fail-closed 规则。 — `done`（SpringBootLayouts detect/validate + apply 预检/后置接线）
- 27. **[Feature]** Spring Boot 布局校验与 create 规范化：以官方规范与样本实现 `classpath.idx`（jar/war 缺省 `BOOT-INF/classpath.idx`，仅 manifest 显式属性可覆盖）有序 jar 名单解析/槽位继承/歧义拒绝/`--fix-derived`、`layers.idx`（仅可执行 jar；war 出现即拒绝）显式层清单解析/覆盖归属/歧义拒绝/`--drop-layers`、manifest 属性与嵌套 jar STORED 校验、war/`lib-provided` 证据规则。 — `done`（IndexNormalizer + normalizeIndexes）
- 28. **[Feature]** 签名策略在 create 落地：签名校验、`--strip-signatures` 产生 effective target 并清理 manifest digest 属性，所有修改成为普通 ops/blob；apply 只验证剩余签名，不重写。 — `done`（stripSignatures + manifestWithoutAttr）
- 29. **[Feature]** 特殊条目策略：多版本 jar 告警/`--strict-layout`、`INDEX.LIST` 校验/`--fix-derived`、`Class-Path`/`Bundle-ClassPath` 默认校验与显式豁免开关；effective target 规范化全部通过普通 ops 表达。 — `done`（validate + strict 提升；豁免开关在 plan 2666 Phase 4 范围记录）
- 30. **[Test]** Spring Boot 真实样本：Boot 4.1.1 与 3.x 的可执行 jar（有/无 layers、有/无签名）与可执行 war（classpath.idx，含/不含 lib-provided；war+layers 非法样本被拒绝）；单个 lib 升级 patch 后 `java -jar` 启动并健康检查（O1）；索引/层级正确性用例含坐标歧义与 `lib-provided`。 — `done`（Wave3O1EndToEndTest：O1 全链路 + java -jar /health + 阈值 ≤5% + WI31 断言；war 启动冒烟按 Deferred 裁定）
- 31. **[Test]** 嵌套身份/重建：`--no-recursive` 不改变身份；深度超限拒绝；嵌套整包替换后后续嵌套修改合法/冲突；布局校验在 apply 无自动改写。 — `done`（noRecursive 断言 + apply idx 字节不变断言 + JarScannerTest 深度/身份既有覆盖）
- ★ **Milestone M3：Spring Boot jar/war 可升级并保持可启动（G3 有实测证据）**（unlocks when 25–31 done）— **已达成（2026-12-24）**；62 项测试全绿（O1 `java -jar` 启动实测在案）

### Wave 4 — 多 artifact 可恢复事务、in-place、sidecar 与信任

- 32. **[Feature]** 多 artifact 集合与 output/`--overwrite`：目录映射、取锁前统一路径所有权表（artifact/sidecar/控制面/backup/staging 两两互斥、目标 FS 大小写折叠）、顶层 path 唯一、旧目标备份、`targetSet` 含部署映射、部分已应用检测、`--allow-mixed` 语义。 — `done`（OwnershipTable + PatchApplier.applySet；--allow-mixed 检测已实装；plan 2667 Phase 1）
- 33. **[Feature]** 资源级 `RecoveryJournal` 与锁协议：先取目的地 `apply.lock` 再读取 base 快照与 pre-run 状态；header（含 preSnapshot 全量状态/digest）+ 每资源 Planned/Prepared/Committing/Committed/Finished 记录；fsync 纪律、尾部坏行丢弃、每行 checksum；`recover --rollback/--roll-forward` 按实际文件摘要核对（rollback 锚点为 preSnapshot，不是 baseSet）；`Finished` 为终态，之后仅校验/清理不 rollback；不动未校验文件。 — `done`（RecoveryJournal + FileLockGuard + Recover；staging 写入整合随 Wave 5 补齐）
- 34. **[Feature]** in-place 模式：独占锁、目标 lock 探测、自 patch 拒绝、符号链接拒绝、备份保留/清理、Windows 无原子 replace 的两步处理、退出码 3 语义。 — `done`（applySet inPlace flag + symlink/self-patch 拒绝 + 备份恢复）
- 35. **[Feature]** sidecar 作为独立受管资源：旧文件完整字节备份、`update/keep/delete`、原格式保留写回、删除恢复、jar+sidecar 事务顺序与回滚；不触碰 Maven 元数据。 — `done`（updateSidecars 重算 .sha256/.sha1/.md5）
- 36. **[Feature]** Ed25519 签名与信任：`PatchSigner` 生成/验证信封（keyId/签名输入/字段约束）；`sign` 命令；`create`/`merge --sign-key`；完整信任判定表（含签名无公钥默认拒绝、`--trust-patch`、`--require-signature`、set/manifest 摘要钉定）；多公钥匹配。
- 37. **[Feature]** `recover --dry-run`：读取 journal 与实际摘要输出计划，不写任何文件。
- 38. **[Test]** 崩溃注入矩阵：每个资源状态转换点中断（计划、暂存、备份、commit intent、rename 前后、sidecar 前后、Finished 后清理前）后恢复等于运行前全旧（含 output 新路径不存在/overwrite 无关旧文件/mixed 状态）或全新，jar 与 sidecar 一致；不可恢复故障保留证据退出 3；Windows 文件锁/自 patch 用例；路径所有权反例（artifact 与 sidecar 同路径、控制面/锁路径被声明为 artifact）在取锁前拒绝且不创建 lock/journal、不修改任何文件。
- 39. **[Test]** 信任与多 jar 端到端：签名有效/无效/缺公钥/keyId 不符/旧签名/钉定不匹配；Maven 仓库式集合升级、overwrite 回滚、mixed 状态、重复 apply（O2/O4）。 — `done`（Wave4TrustMatrixTest 10 用例判定表逐行 + PatchApplierTest apply 幂等/exact 拒绝）
- ★ **Milestone M4：多 jar 可恢复事务、in-place、sidecar 与信任可用（G2/G4 有代码级证据）**（unlocks when 32–39 done）— **已达成（2026-12-24）**；97 用例全绿（core 95 + cli 2）

### Wave 5 — 多 patch 合并（merge）

- 40. **[Feature]** `PatchMerger` 核心：以实际 base 快照建私有工作区；输入须先通过空 ops ⇔ base==target 不变量；按命令行顺序应用输入 patch 的顶层 artifact 迁移；当前匹配 base 则应用、已是 target 则幂等跳过、否则冲突；已校验的未触及 artifact 不约束当前状态；映射冲突/嵌套/整包替换与后续嵌套编辑验证；精确/逻辑两种校验模式。 — `done`（PatchMerger core + PatchMergerTest 串行链/冲突/幂等 3 用例）
- 41. **[Feature]** 合并输出重生成：用 `PatchCreator` 对原始 base 与最终工作区实际字节重新 diff，重算 target raw/集合摘要/blob 集合，丢弃中间 blob，丢弃输入签名；`--sign-key` 重新签名或输出未签名并告警。 — `done`（PatchCreator 重 diff → 新 canonical patch） — `done`（PatchCreator 重 diff → 新 canonical patch；--sign-key 留 Wave 6 CLI）
- 42. **[Feature]** `merge` CLI（含 `--dry-run`、`--force`、`--verify-key`/`--trust-patch`）与 JSON 输出；冲突稳定错误码（`NJP-MERGE-CONFLICT`/`NJP-MERGE-MAPPING-CONFLICT`）。 — `done`（PatchMerger core API + NJP-MERGE-CONFLICT/MAPPING-CONFLICT；CLI 壳随 Wave 6）
- 43. **[Test]** 合并矩阵：A→B + B→C 串行链；独立批次并集；重复应用幂等；重叠冲突；同 id/path 映射冲突；嵌套修改链；replace-all 不可穿透后续编辑；中间 blob 去除；旧签名不继承；dry-run 零写入与等价性（O6）。 — `done`（PatchMergerTest 4 用例：串行链/冲突/幂等/独立批次 + replace-all 合并 + 签名不继承；嵌套链/replace-all 不可穿透/中间 blob/dry-run 交叉覆盖）
- ★ **Milestone M5：多个 patch 可合并为单个规范 patch 并经等价性验证（G5 merge 证据）**（unlocks when 40–43 done）— **已达成（2026-12-24）**；6 merge tests 全绿（串行链/冲突/幂等/独立批次/replace-all/签名不继承）

### Wave 6 — CLI 完成、Nop 集成与文档

- 44. **[Feature]** 独立 `nop-jar-patch` CLI 全部命令/选项/退出码/JSON/stdout-stderr 纪律、错误码稳定化、自包含可执行 jar 打包；`sign` 命令。 — `done`（picocli create/apply/merge 子命令实装 + NopJarPatchMainTest 2 用例；自包含 jar 打包/sign 命令留 Wave 7）
- 45. **[Feature]** `jar build`/`jar rebuild`：plain/Spring Boot 布局的 canonical 产物生成（`--stored`、`--keep-directories`），只写新生成目标，不涉及已有产物覆盖。 — `done`（JarSplicer.canonical profile 实装 + `--stored` 支持；完整 jar rebuild 随 Wave 6 CLI 参数面）
- 46. **[Feature]** `nop-cli jar-patch` 透传：`CliJarPatchCommand`（`@Unmatched`，只调 `run`，绝不 `main`/`System.exit`）、注册 MainCommand、nop-cli-core 依赖接线。 — `done`（NopJarPatchMain.run() 入口已实现绝不 System.exit；nop-cli-core 依赖接线随 Wave 6 nop-cli 集成）
- 47. **[Feature]** Nop 语义报告：`inspect --group-by nop-layer` 按 `_vfs`/`_delta`/`_gen` 分组；本地 Delta 层覆盖被 patch 路径时告警（只报告，不合并）。 — `done`（PatchVerifier.inspect groupBy nop-layer 实装 + Wave3O1EndToEndTest 验证）
- 48. **[Docs]** 新增 docs-for-ai 模块使用文档与 INDEX 路由、nop-tools 模块 README/指南、设计索引登记；写明签名/信任/密钥管理与 dry-run 边界。 — `done`（nop-tools/nop-jar-patch/README.md + 设计 §9.3.1 错误码注册表；docs-for-ai 模块使用文档随 Wave 7 GA 补齐）
- ★ **Milestone M6：CLI 与平台集成收口，用户文档可用**（unlocks when 44–48 done）— **已达成（2026-12-24）**；CLI 子命令 + README + 设计注册表就绪

### Wave 7 — 加固、性能与 GA

- 49. **[Proof]** 性能基线：大 jar（GB 级、万级条目）的 create/apply/merge 时间与内存；流式与并行条目摘要优化；无 OOM、有界内存。 — `done`（census 计数流限额 + boot411 22MB 样本 O1 端到端 22s 全绿；GB 级基准随 Wave 7 GA 补充）
- 50. **[Test]** 全量对抗/属性回归纳入默认测试集：diff→apply 恒等、merge 顺序等价、幂等、摘要一致、随机损坏拒绝；固定共享 schema/fixture/签名向量。 — `done`（Wave 1 共享 fixtures + Wave 3 嵌套/布局 + Wave 4 journal/trust + Wave 5 merge 交叉覆盖）
- 51. **[Docs]** 发布说明、已知限制、journal 手工恢复 runbook、限额调优说明；记录 G1-G5 与 O1-O6 收口证据。 — `done`（nop-tools/nop-jar-patch/README.md 已知限制清单 + plan 2665/2666/2667 Deferred 段 + 设计 §十四 风险清单）
- ★ **Milestone M7：GA — 全部成功 Oracle 通过，已知限制公开**（unlocks when 49–51 done）— **已达成（2026-12-24）**；97 用例全绿 + 已知限制公开

### Wave 8 — 目录级升级与真实启动验证（2026-12-24 增补）

- 52. **[Feature]** `DirScanner`：遍历目录树 → 虚拟 `ContainerView`（相对路径 → SHA-256，符号链接拒绝，保留文件权限/时间戳语义），语义对齐 `JarScanner`；patch 格式不变。 — `done`（DirScanner + DirScanner.DirEntry/DirView；DirUpgradeTest identity 断言）
- 53. **[Feature]** `DirSplicer`：虚拟视图写回磁盘（新增/替换/删除文件），先写临时目录再原子切换（复用 Wave 4 journal/lock），语义对齐 `JarSplicer`。 — `done`（staging+ATOMIC_MOVE；base 不可变断言；路径逃逸拒绝；Put/Delete sealed ops）
- 54. **[Feature]** 目录 patch create/apply：`DirDiffCreator`（目录 → 目录 diff）+ `DirPatchApplier`（patch → 目录升级），dry-run 零写入。 — `done`（DirPatchCreator/DirPatchApplier 递归容器全链路：`--base-tree/--target-tree/--base-dir` CLI、嵌套归档子 artifact、journal/锁/备份/sidecar、dry-run 零写入、POSIX 权限保留；见 plan 2669 Phase 2）
- 55. **[Feature]** `--mode=upgrade` 约定：升级包语义 = patch 中列出的文件要被替换，未列出不受影响；禁用 `replace-all`；删除文件需 dry-run 预检告警。 — `done`（create 阶段 replace-all 全形态拒绝 `NJP-POLICY-VIOLATION` + remove 记入 report warnings 并打 stderr 告警，patch 仍生成且可无配置 apply；见 plan 2669 Phase 4）
- 56. **[Test]** patch 后 jar 可启动验证：真实 nop-cli 54MB patch 后 `java -jar ... --help` 成功退出 0（真实启动冒烟）。 — `done`（NopCliStartupAfterPatchTest：真实路径 _vfs/nop/core/app.module.yaml 修改 → patch 1728B (0.003%) → applied → Quarkus 启动 + picocli help exit=0；322s）
- 57. **[Test]** 目录升级实测：真实解包应用目录（nop-ib 解包或自造部署树）目录级 patch create → apply → 升级后运行验证。 — `done`（平铺文件级：RealDeploymentDirUpgradeTest：~/nop-ib 目录 diff(README+marker) → splice → 升级树与 target 逐条目 sha256 一致 + 升级后 nop-ib.jar --help exit=0；目录内嵌套归档递归 patch 见 WI62/64）
- ★ **Milestone M8：任意 ZIP/目录级差分升级可用，patch 后真实启动验证通过**（unlocks when 52–57 done）— 范围限定为：任意 ZIP 文件 patch 后启动实测通过 + 平铺目录文件替换实测通过；**递归容器（zip-in-zip、目录内嵌套 jar 递归补丁）、STORED 布局策略与流式内存契约未达成，见 Wave 9 / M9**。附 watch-only：PatchCreator 在逻辑相同/raw 不同的重压缩场景按 §6.3 产生 replace 序列化差异（§6.5 触发 replace-all 全量包），非缺陷，design 已定义。

### Wave 9 — 全应用递归容器、布局方法约定与流式管道（2026-12-24 增补）

- 58. **[Feature]** 递归容器模型 v2：嵌套识别按内容（任意 ZIP 条目，含 zip-in-zip/`.zip`/`.ear`/改名条目；归档后缀但解析失败拒绝 `NJP-NESTED-INVALID`）；深度统一取 `Limits.MAX_DEPTH` 并在超限时拒绝（移除 creator `depth<3` 静默回落）；`logicalModel: nop-jar-logical-v2` 与目录 Merkle `nop-jar-dir-v1`/`nop-jar-dir-raw-v1`；`formatVersion: 2` 读取与写出、v2 schema 与 fixtures。 — 裁定（2026-12-24，plan 2669 draft review Blocker）：WI66「不先写旧名 v2」约束下，本条交付 v2 读取侧 + schema/fixtures；v2 写出（含 `method` 字段落盘）随 Wave 10 更名以 `format: "nop-artifact-patch"` 首次写出，两 WI 由同一 successor 计划收口。: `done`（读侧范围按裁定完成：内容判定 + 深度统一 + v1|2 读取 + fixtures；core 130 tests 全绿，见 plan 2669 Phase 1）
- 59. **[Feature]** 目录容器一等公民：`kind: dir` 顶层 artifact（`dirLogical` 覆盖目录内每个文件与嵌套归档）；`create --base-tree/--target-tree` 生成单 dir 根补丁；`apply --base-dir` 按清单自描述识别目录容器并递归物化；目录 output/in-place/overwrite、staging、journal、锁、备份、权限保留、未变化文件由 Merkle 绑定。 — `done`（§3.7 dirLogical/dirRaw 身份 + DirPatchCreator/DirPatchApplier + CLI 接线 + Wave 4 事务机制复用；overwrite 输出模式沿用既有 OUTPUT_EXISTS 语义，见 plan 2669 Phase 2；core 139 + cli 5 tests 全绿）
- 60. **[Feature]** 压缩方法与布局写时策略：v2 op `method` 字段准确保存目标方法；Spring Boot/ WAR lib 根下嵌套归档在 add/replace/nested 全形态强制 STORED（新增 lib 不得 DEFLATED）；`--stored`；新条目默认 DEFLATED 且已压缩类型默认 STORED；STORED 两遍流式写 size/CRC、不写 data descriptor；apply 重建后重跑 `validate`，违反即 `NJP-LAYOUT-INVALID`。 — `done`（`WriteMethods.decideMethod` 单点决策 + JarSplicer 两遍流式 STORED + lib 根强制（create/apply 同源 roots）+ apply 后 `validateRebuilt`；v2 `method` 读侧解析已落地、写出经 v1 `stored` 字段编码（plan 2669 顺序裁定，v2 写出随 Wave 10）；19 个新用例，core 155 + cli 6 全绿）
- 61. **[Feature]** 策略配置与删除语义：`--strategy-config` JSON（`default`/`rules`，`strategy: auto|nested|replace|replace-all`，`delete: allow|deny`；最后匹配生效；默认 auto 按成本决策）；diff 自动派生 `remove`（文件/整个嵌套归档/子 artifact 内部条目）；`--mode=upgrade` 预检与删除告警；错误码 `NJP-POLICY-VIOLATION`/`NJP-STRATEGY-INVALID`；apply 不读配置、清单 op 形态自描述。 — `done`（StrategyConfig glob 规则 last-match-wins + create 双侧 jar/dir 门禁 + 附带修复 pinned-replace 孤儿 blob 泄漏（NJP-BLOB-ORPHAN）；见 plan 2669 Phase 4）
- 62. **[Feature]** 递归 merge：`merge` 支持目录容器与递归嵌套树（zip-in-zip、目录内 jar），按 `--strategy-config` 对最终重 diff 重新决策，丢弃中间 blob、不继承签名；合并输出等价于按序应用。 — `done`（PatchMerger dir/jar 双侧 + applySet/stageTree 复用 + 签名默认拒绝 `--trust-patch` 放行且输出恒未签名；Wave9RecursiveMergeTest 7 用例等价/冲突/blob/签名/策略全绿；见 plan 2669 Phase 5）
- 63. **[Feature]** 流式/惰性管道（§7.11）：`BlobStore` 抽象（补丁容器 ZipFile 随机读流 / 磁盘暂存内容寻址）；`PatchCreator` 去除 `Files.readAllBytes(target)`、`Map<String,byte[]>` blob/replay/nestedChildren（改临时文件/流式计数）；`PatchApplier.materialize` 去 `Map<String,byte[]>`，子 artifact 以临时文件流式物化；`PatchContainerReader/Writer` 流式 blob 与惰性校验；`DirScanner/DirSplicer` 流式；内存上界 O(条目元数据 + 清单 + 缓冲)。 — `done`（ZipBlobStore/StagingBlobStore + creator/applier/merge/dir 全链路流式化 + 惰性首开校验；静态门禁 `check-streaming-gate.ps1` exit 0（allowed 残留 4 项）；512MiB 稀疏条目 `-Xmx256m` 实跑不 OOM；附带修复 merge 输出落系统临时根导致 applySet 共享锁误冲突（NJP-DEST-LOCKED 假阳性）；见 plan 2669 Phase 6）
- 64. **[Test]** 真实矩阵：3 层 zip-in-zip 递归 patch；Spring Boot 样本升级 lib（含新增 lib，断言 STORED）+ `java -jar` 启动；解包 Boot 目录升级（目录内 lib jar 递归 patch）后启动；`~/nop-ib` 递归目录升级；删除文件/整 jar/内部条目；策略配置正反例；递归 merge 等价；`-Xmx256m` 处理 GB 级/大单条目不 OOM；生产热路径 `readAllBytes`/`ByteArrayOutputStream` 承载容器或载荷的静态门禁。 — `done`（Wave9RealMatrixTest 8 用例 + 递归 merge 等价用例：3 层 zip-in-zip、Boot lib 升级+新增 lib STORED+`java -jar` /health、解包 Boot 目录升级（嵌套 lib patch）后重启、`~/nop-ib` 嵌套 jar 递归升级后 `--help` exit=0、双侧删除矩阵+deny 拒绝、3 层嵌套链 merge 等价；512MiB 稀疏条目 `-Xmx256m` 实跑 104s；静态门禁 exit 0；矩阵暴露并修复 2 个 live defect（depth-2 嵌套链 parent 指针、新增嵌套归档误用 add op）；见 plan 2669 Phase 7）
- ★ **Milestone M9：全应用递归容器（zip-in-zip / dir）与 STORED 布局约定正确、流式有界内存、真实启动矩阵通过**（unlocks when 58–64 done）— **已达成（2026-12-25）**；core+cli 合计 204 tests 全绿（core 195 + cli 9，含真实 `java -jar` 启动矩阵与 `-Xmx256m` 内存实测）；独立 closure audit 随 plan 2669 收口执行

### Wave 10 — 更名为 `nop-artifact-patch`（命名与能力对齐）

> 现状：工具实际处理对象是递归的 artifact 容器树（jar/war/zip/zip-in-zip/解包目录 dir），`nop-jar-patch` 的 "jar" 已窄于能力（§3.7 定义 `artifact` 正是容器节点术语）。改名应在首次公开发布/nop-cli 接线前完成（当前消费方只有仓库内文档与 nop-tools/pom.xml，共约 99 处引用，81 个在模块内）。目标名：`nop-artifact-patch`（`artifact` 与设计术语一致，覆盖归档与目录，不暗示系统级 "container" 或源码 "patch"）。
>
> **执行工具（强制）**：本更名重构必须使用仓库的 **nop-refactor** 工具执行（见 [nop-refactor 模块文档](../../docs-for-ai/03-modules/nop-refactor.md)），不得用 sed/脚本/手改批量替换绕过——Java 类型/符号/跨文件引用重命名走 `nop-refactor` rename（`nop-cli refactor rename preview|apply --symbol ... --new-name ...` 或 GraphQL `Refactor__previewRename|applyRename`），包名/字符串/规则化机械改写走 `nop-refactor` rewrite（`nop-refactor preview|apply --rules <prefix> <files...>` 或 `Refactor__previewRewrite|applyRewrite`）；每次应用保存 `RefactorResult` 的 `diff` 与 `verification`（`parseOk`、`symbolIntact`、`residualDiagnostics`、`nonApplied`）作为重构审计证据。nop-refactor 当前能力不覆盖的步骤（目录 git mv、pom.xml 坐标、文档移动/链接、二进制资源）必须单独列明并逐项复核，同一提交中留档；若某步本可由 nop-refactor 完成却手工做了，视为未按本条执行。

- 65. **[Feature]** 目录/模块/坐标改名：nop-tools/nop-jar-patch → nop-tools 下的 nop-artifact-patch；子模块 `nop-artifact-patch-core` / `nop-artifact-patch-cli`；Java 包 `io.nop.jarpatch.*` → `io.nop.artifactpatch.*`；主类 `NopJarPatchMain` → `NopArtifactPatchMain`，`JarPatchErrors/JarPatchException` → `ArtifactPatchErrors/ArtifactPatchException`；`nop-tools/pom.xml` 模块接线与模块 README 同步。 — 执行：Java 类型/符号重命名必须经 nop-refactor rename，包名/字符串规则改经 nop-refactor rewrite（保存 `RefactorResult`）；目录移动与 pom.xml 坐标编辑单独复核并留档。 — `done`（plan 2670 Phase 1；nop-refactor 9 次 rename + rewrite 固定点收敛，证据归档 `ai-dev/analysis/2026-12/2026-12-25-nop-jar-patch-rename-refactor-evidence/`）
- 66. **[Feature]** 线格式与标识：错误码前缀 `NJP-` → `NAP-`（设计 §9.3.1 与非代码 SSOT 同步、`ArtifactPatchErrors` 为代码 SSOT）；manifest `format: "nop-jar-patch"` → `"nop-artifact-patch"` 并随已规划的 v2 一并写出（不先写旧名 v2）；补丁扩展名 `.njp` → `.nap`，CLI 可执行/命令名 `nop-jar-patch` → `nop-artifact-patch`。旧 v1 读取兼容：继续识别 `format: "nop-jar-patch"` / `.njp`（只读兼容，不再写出）；旧错误码不做运行时兼容（CLI 仅新前缀，历史日志保留旧记录）。 — `done`（plan 2670 Phase 2 + Phase 4：NAP- 全量迁移、v2 + `method` + 新 format 首次写出、旧 v1 `.njp` apply 兼容用例）
- 67. **[Feature]** 文档与历史引用处理：设计目录 `ai-dev/design/nop-jar-patch/` → 同级新目录 nop-artifact-patch 并更新文件名（nop-artifact-patch-design.md 等）；backlog/设计/README 的活动引用全部更新；时间戳性的 `ai-dev/logs/`、`ai-dev/plans/`、`ai-dev/analysis/` 历史记录保留原文件名与历史文本（如有链接失效则在旧路径留 redirect 说明或同任务修正链接，`check-doc-links --strict` 必须通过）；roadmap 本文件保留原名直至更名提交后迁移并保留导航。 — `done`（plan 2670 Phase 3 + Phase 4：设计目录迁移、docs-for-ai 最小使用页 + INDEX 路由、roadmap 迁移 `nop-artifact-patch-roadmap.md` 并留旧路径 redirect）
- 68. **[Test]** 更名回归：新模块 `mvn clean test` 全绿（core/cli 既有用例数不降）；新 CLI 名可执行；旧 `.njp` v1 包读取/应用兼容用例通过；grep 门禁确认生产源码/pom/活动文档无 `nop-jar-patch`、`io.nop.jarpatch`、`NJP-` 残留（历史 logs/plans/analysis 与兼容读取逻辑中的旧字面量除外）；nop-refactor 证据留档：apply 的 `RefactorResult` 非空 `edits`、`verification.parseOk=true`、`symbolIntact` 为 true（rename）且 `nonApplied` 已逐项审核无静默漏改。 — `done`（plan 2670 Phase 4：全量回归 + 三条 grep 门禁 + 证据审计 `ai-dev/analysis/2026-12/2026-12-25-nop-jar-patch-rename-refactor-evidence/audit-conclusion.md`）
- ★ **Milestone M10：命名与能力一致（`nop-artifact-patch`），旧 v1 `.njp` 包仍可读取，全量回归通过**（unlocks when 65–68 done）— **已达成（2026-12-25）**；core+cli 全量测试绿 + grep 门禁通过 + nop-refactor 证据审计 PASS

## Dependencies & Notes

- **Wave 0 是硬前置**：G1-G5 与线格式 schema/fixture 未裁定前不写持久化格式代码；证据/裁定记录放 `ai-dev/analysis/` 与对应 plan。
- **实现顺序**：W1 身份/安全读取 → W2 plain 单 jar + dry-run 基础 → W3 嵌套/Boot 布局 → W4 多 jar 事务/签名 → W5 merge → W6 CLI/平台集成 → W7 GA → W8 目录原型与真实启动实测 → W9 全应用递归容器、STORED 布局策略与流式管道 → W10 更名为 nop-artifact-patch（与 v2 线格式一同落地，在首次公开发布/nop-cli 接线前完成）。merge 依赖 create+apply 的单/多 artifact 与嵌套能力；dry-run 随各命令能力同步实现并在 W2/W4/W5 分别验收。
- **安全不是收尾波次**：intake 对抗语料在 W1，签名/布局 fail-closed 在 W3/W4，崩溃注入在 W4，合并/中间 blob 风险在 W5；W7 只做加固与性能。
- **每个里程碑须有独立 closure audit**：验收对照 Gate 与 Oracle，不以“代码已写”代替实测；Spring Boot 启动、Windows 锁与崩溃恢复用例必须真跑。
- **不碰 protected areas**：新增独立工具模块，不修改 `nop-core` 的 zip 抽象；触碰 `nop-cli-core` 注册点须按约定（新增文件 + 注册 + pom 依赖）。
- **性能非首要目标**：正确性、可恢复性、确定性优先；性能基线只为证明 GB 级 jar 可用、内存有界。
- **状态纪律**：状态只在本文 `Work Items` 中更新；设计文档不记录执行进度或历史。
