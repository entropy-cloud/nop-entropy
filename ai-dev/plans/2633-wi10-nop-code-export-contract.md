---
mission: nop-analysis-capabilities
work-item: M5-WI10
verify: [test, test-export, test-contract, doc-links, hollow-scan, plan-checklist]
---

# 2633 WI10 导出契约钉死（owner doc + 版本兼容测试）

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M5-WI10，L55）；`ai-dev/design/nop-code/index-export-design.md`（owner doc）；`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md` §4（S4-01 至 S4-05 的漂移证据）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（同 roadmap 的 sibling 计划格式范本，已 completed）；WI4（CLI 进程/打包级测试的 successor）；WI12（文档与路由收口）。

## Purpose

把 nop-code 整索引导出的公开契约钉死在 owner doc：单 JSON 根的精确形状、split manifest 的精确形状、每集合 NDJSON 的行格式、`FORMAT_VERSION` 的单一权威与升级规则；同时把 owner doc 与 live 实现之间的漂移收敛为一份可被测试验证的当前契约。

本计划是契约钉死（Proof），不是行为扩展：不新增/删除导出字段或集合，不改导出行为。唯一例外是已声明的不变式（同一 indexId 导出确定性、payload 与 manifest 不含时间戳）被违反时必须转为 `Fix` 修复并加回归测试，不得改文档迁就。

## Current Baseline

2026-12-19 20:30 在 `/Users/abc/app/nop-entropy`（symlink 到 `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master`，分支 master，HEAD `db135f8186`）采样并逐项核对；路径相对仓库根，行号对当前 revision 有效，并发会话的改动会让行号漂移，执行时以内容为准。

**契约面现状**

- Owner doc：`ai-dev/design/nop-code/index-export-design.md`（129 行）。L4 状态仍写“目标架构（尚未实现）”；L13 写“顶层结构 = 元信息 + stats + 12 个集合”；L32-45 是 API 契约（L40 `formatVersion: Int # 恒 1 起步`，L44 `stats: ExportStatsDTO # 每集合行数 + 导出耗时`）；L50 是确定性要求（“符号按 qualifiedName，边按 source,target,line”）；L54-63 是单 JSON 顶层结构（L57 `indexId`/`projectRoot`/`exportedAt`，L58 `stats`）；L66 写 split manifest 为“元信息 + stats + 每集合文件名/行数”；L68-93 是字段白名单表（12 个集合）；L98 声称“流式 DAO 遍历 + NDJSON 逐行写，避免全量驻留内存”；L101-104 是版本与兼容规则。
- 导出接口：`nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/ICodeIndexExporter.java` L7 javadoc 仍写“12 个实体集合”，L13 `int FORMAT_VERSION = 1`，L15 `exportIndex(...)`。
- 导出实现：`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`。L62 `FORMAT_NAME = "nop-code-export"`；L64-67 `ALL_COLLECTIONS` 为 13 个（含 `resourceDependencies`）；L76-80 两个 `@InjectValue` 配置（artifact root、单 JSON 上限）；L95-142 `exportIndex`；L105 把 `FORMAT_VERSION` 写入 DTO；L109-114 在写任何输出前把选中集合全部装入 `data` map；L116-127 split 分支（L120 目录名为 `indexId + "-" + System.currentTimeMillis()`，L126 写 manifest，L127 回填 `artifactDir`）；L129-136 单 JSON 分支（L131-135 按 `json.length()` 判上限）；L139-140 只回填 `totalMs`；L144-156 集合名校验（L150-151 只带 `collection` 参数）；L158-168 构造单 JSON 根（L163 注释明确 `exportedAt` 不入导出体）；L170-200 写 manifest 与 NDJSON（L173-177 manifest 头字段，L179-187 每行 `JsonTool.stringify(row)` + `"\n"`，L188-189 只在 split 分支填 `rowCount`/`files`，L190-193 每集合 `{file, rows}`，L195-196 `collections` 与 `manifest.json`）；L220-257 每集合加载（L228-252 orderBy 参数：files `filePath`、symbols `qualifiedName`、dependencies `sourceFilePath`、resourceDependencies `fromPath`、routes `qualifiedName`，其余 `id`）；L259-276 `loadEntities` 用 `dao.findAllByQuery` 返回 `List` 并逐行映射。
- DTO 副本：`nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/ExportOptions.java` L11 注释“缺省 = 全部 12 个集合”；`nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/ExportResultDTO.java` L10 `formatVersion` 默认字面量 1、L14 注释“相对 artifact 根的目录”；`nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/ExportStatsDTO.java` L12-16（`rowCount`/`files`/`totalMs`）。
- 能力裁剪事实：`nop-code/model/nop-code.orm.xml` L390-391 的 `USAGE_COUNT` 列声明 `notGenCode="true"`，生成的 `_NopCodeSymbol` 没有 `getUsageCount()`（grep 0 命中）；`CodeIndexExporter.java` L316 用 `putIfEntityHasGetter` 尝试导出，因此该字段永不出现。`symbols` 的 `isExported`/`isAsync`/`typeParameters` 与 `calls.confidence` 在实体中存在 getter，会被导出。
- docs-for-ai 已按 13 集合描述，并把完整契约指向 owner doc：`docs-for-ai/03-modules/nop-code.md` L45、L238；`docs-for-ai/04-reference/source-anchors.md` L136（CODEINDEX-RT-003 写“`resourceDependencies` 第 13 导出集合”）。

**漂移账本（Phase 1 必须逐条收敛）**

- D1 集合数：design L13 + L59-63（12）↔ 实现 L64-67（13，含 `resourceDependencies`）；接口 L7 与 `ExportOptions` L11 是陈旧副本。
- D2 单 JSON 根字段：design L57-58 列 `projectRoot`/`exportedAt`/`stats` ↔ 实现 L158-168 只输出 `format`/`formatVersion`/`indexId` + 集合；L163 注释说明 `exportedAt` 是为确定性刻意省略；`stats` 在 `ExportResultDTO`（L139-140），不在 payload。
- D3 split manifest：design L66 写“元信息 + stats + 文件名/行数” ↔ 实现 L173-196 为 `{format, formatVersion, indexId, collections:{<name>:{file, rows}}}`，无 stats、无时间戳。
- D4 NDJSON 行格式：design L14/L66 只写“每集合一个 NDJSON 文件（流式写、逐行消费）” ↔ 实现 L179-187 为 UTF-8、每个对象一行、每行以 LF 结尾、无 header/footer。
- D5 版本权威：design L40/L101-104 只写“恒 1 起步 / 单调整递增” ↔ 常量在接口 L13，实现 L105/L161/L175 三处使用，`ExportResultDTO` L10 另有默认字面量 1；谁负责升版本、哪些面必须同步、消费者责任均未定义。
- D6 `artifactDir` 语义：design L44 与 `ExportResultDTO` L14 都写“相对 artifact 根” ↔ 实现 L120/L127 返回 `<artifactRoot>/<indexId>-<epochMillis>`（时间戳只在目录名，不在 payload/manifest）。
- D7 debug-only 字段：design L77（`calls.context/metadata`）、L80（`usages.context/metadata`）、L82（`semanticEdges.extData`）、L86（`unresolvedRefs.attemptCount/lastAttemptAt`）声称 debug 才带 ↔ 对应用户行 L329-341、L367-378、L405-418、L453-465 从不输出这些字段。
- D8 文档状态：design L4“目标架构（尚未实现）” ↔ exporter 已实现并有 E2E 测试。
- D9 未知集合错误：design L91 写“报错（列出合法集合名）” ↔ 实现 L150-151 只带 `collection` 参数；错误码定义在 `nop-code/nop-code-service/src/main/java/io/nop/code/service/NopCodeErrors.java` L69-71。
- D10 能力裁剪字段：design L76 把 `usageCount` 列为默认导出字段 ↔ `_NopCodeSymbol` 无 `getUsageCount()`（`nop-code/model/nop-code.orm.xml` L390-391 `notGenCode="true"`），exporter L316 的 `putIfEntityHasGetter` 静默跳过，导出物中永不出现。
- D11 stats 内容口径：design L44 写“每集合行数 + 导出耗时” ↔ 实现 `totalMs` 恒填（L139），`rowCount`/`files` 只在 split 分支填（L188-189）；单 JSON 的消费者只能从 payload 数组自行计数。
- D12 集合排序键：design L50 写“边按 source,target,line” ↔ 实现按各集合 `orderBy` 参数（L228-252）+ `id` 次序键（L265-266）：files `filePath`、symbols `qualifiedName`、dependencies `sourceFilePath`、resourceDependencies `fromPath`、routes `qualifiedName`、其余 `id`。确定性成立，但文档的键描述不成立。
- D13 流式读取声明：design L98 写“流式 DAO 遍历 + NDJSON 逐行写，避免全量驻留内存” ↔ `loadEntities`（L259-276）先 `findAllByQuery` 物化为 `List`，且 L109-114 在写输出前把所有选中集合装入 `data` map；实际内存与选中集合全量成正比。

**测试现状**

- `nop-code/nop-code-service/src/test/java/io/nop/code/service/TestCodeIndexExporterE2E.java`（244 行）覆盖：白名单样例 L73-92、未知集合拒绝 L99-107、join 派生列可空降级 L111-123、routes 派生 L127-139、单 JSON 重复导出字节一致 L143-149、split manifest rows 与 NDJSON 行数一致 L153-172、单 JSON 上限拒绝 L175-185、GraphQL 入口 L189-204（显式列 12 个集合，未含 `resourceDependencies`）、数据流查询 L223-243。
- `nop-code/nop-code-service/src/test/java/io/nop/code/service/TestResourceDependencyIndex.java` L183-200 断言 `resourceDependencies` 集合在非空数据上导出。
- 未覆盖：单 JSON 根的精确键集（含“不得出现 `exportedAt`/`projectRoot`/`stats`”）、manifest 的精确键集、NDJSON 行格式、三个版本面的相等关系、升级规则棘轮、单 JSON 与 split 的内容一致、split 的确定性、空集合形态、debug 字段集合、能力裁剪字段的显式预期。
- 测试夹具：`nop-code/nop-code-service/src/test/resources/test-project`（6 个 Java 文件）与 `src/test/resources/resdep-models`（资源依赖夹具）。根 `pom.xml` 的 surefire 为 `forkCount=4`（L214）、`reuseForks=true`（L221）、`parallel=classes`（L228）、`threadCount=1`（L236）：测试类跨 JVM 并行、同 JVM 内串行，单例 bean 的配置字段（`artifactRoot`/`singleJsonMaxBytes`）会在同 JVM 的测试类之间残留，新测试必须自行设置并在每例后恢复。

**门禁与工作树**

- roadmap WI0 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30），WI10 行为 `[ ]`（L55，M5 分组）。
- `hollow-scan` 在本 worktree 只读实跑（2026-12-19 20:30）：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high` → 0 findings，exit 0（76 个 main Java 文件；起草初扫为 74，并发会话新增未跟踪文件使计数变化，findings 为 0 不受影响）。
- 本计划的 Targets 文件当前均无未提交改动（`git status --porcelain -- <targets>` 为空）；工作树有 147 项其他会话的未提交变更（34 D / 60 M / 53 ??，随并发变化），只改 Targets 列出的文件。
- 计划编号：2026-12-19 20:30 采样 `ai-dev/plans/` 根目录四位编号最大为 2634（2634 已出现两份不同计划），本计划占用 2633。编号跨 roadmap 共享，重号时以完整文件名作为 WI 身份（同 2629 先例）。
- 起草与复审时均未实跑 Maven（draft 任务只允许写 plan 文件）：`test` / `test-export` / `test-contract` 的基线计数由 executor 在开工第一步重采样，未运行不得报告通过。

## Contract Direction

本 WI 对每条漂移的裁定方向（理由记入当日 `ai-dev/logs/`，design 只保留最终结论，不写历史）：

1. **owner doc 对齐 live 契约，而不是反过来改行为**：有代码注释、既有测试或 docs-for-ai 表述佐证的行为（13 集合、payload 无时间戳、stats 在 DTO）视为已落地裁定，修正 design。
2. **D7 的“删除”是文档更正，不是契约删除**：这些字段从未被任何版本导出过，不存在可依赖的消费者；`FORMAT_VERSION` 的升级规则只约束已经导出的契约面变化（design §三.5 的语境）。因此从表格移除不触发升版本。真正的契约删除（曾导出过的字段/集合）才升版本。
3. **能力裁剪字段按既有 `*` 约定保留并标注**：测试的精确行键集 = owner doc 白名单 − 当前实体能力裁剪集；裁剪集在测试里硬编码并逐项写明理由（当前至少 `symbols.usageCount`）。若未来实体生成该列，测试与文档必须同时更新（加性变化，不升版本）。
4. **实现违反已声明不变式时不得改文档迁就**：确定性、payload/manifest 无时间戳、未知集合必须报错三类若发现违反，在本计划内以 `Fix` 修复并加回归测试。
5. **stats、排序键、内存行为一律如实描述**：`rowCount`/`files` 只在 split 模式有意义；排序键写实际 `orderBy + id`；流式读取未实现，改为如实描述并登记为 optimization candidate（Non-Blocking Follow-ups），不阻塞契约 closure。
6. **本 WI 不升 `FORMAT_VERSION`**：新增集合（`resourceDependencies`）与字段是加性变化，按升级规则保持版本 1；只有删除/改名/改语义才升版本。

## Goals

- Owner doc 成为导出契约的单一、准确陈述：13 个集合（含 `resourceDependencies`）、单 JSON 根、split manifest、NDJSON 行格式、`FORMAT_VERSION` 权威与升级规则。
- Owner doc 的每个集合/字段/选项/键都能在 live exporter 与对应实体 getter 中找到来源；exporter 产出的每个字段都能在 doc 中找到归属。
- 契约由 exporter 级测试独立钉死（字面量 oracle，不从生产常量推导），未声明的变更会让测试变红。
- 不改导出行为；确定性不变式有回归证据。

## Non-Goals

- 不新增、删除或重命名导出集合/字段，不改导出行为或并发模型（本 WI 是契约钉死与测试）。
- 不实现 `importIndex` 或任何导入侧兼容逻辑（design §一.4 明确为后续能力）。
- 不做 CLI 进程级、shaded jar 或打包级断言（归 WI4）。
- 不升 `FORMAT_VERSION`，不引入版本迁移工具。
- 不把 exporter 改为流式读取（optimization candidate，见 Non-Blocking Follow-ups）。
- 不修改 `docs-for-ai/` 的契约正文（已指向 owner doc）；只做 no-change 或最小差异裁定。
- 不勾选 roadmap、不提交、不归档 plan。

## Scope

### In Scope

- `ai-dev/design/nop-code/index-export-design.md` 的契约章节。
- `ICodeIndexExporter`、`ExportOptions`、`ExportResultDTO` 中与契约重复的注释（只改注释）。
- 新建 exporter 级契约测试（单 JSON 根、manifest、NDJSON、版本面、升级规则、跨形态一致、空集合、debug 字段、能力裁剪）。
- 当日 `ai-dev/logs/` 记录。

### Out Of Scope

- `CodeIndexExporter` 的行为、字段集合、并发共享状态与大小上限计量口径（发现只记录，不在本计划修复）。
- 导出流式读取改造（登记为 optimization candidate）。
- `nop-code-cli`、CLI 命令契约、shaded jar 与进程级测试。
- 其他 roadmap 的 WI 与工作树中其他会话的未提交变更。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `test` | `./mvnw -o -pl nop-code/nop-code-service test` | exit 0；若开工基线已有失败，则失败集合 ⊆ 基线记录（不得新增） |
| `test-export` | `./mvnw -o -pl nop-code/nop-code-service -Dtest=TestCodeIndexExporterE2E -Dsurefire.failIfNoSpecifiedTests=false test` | exit 0 |
| `test-contract` | `./mvnw -o -pl nop-code/nop-code-service -Dtest=TestCodeIndexExportContract -Dsurefire.failIfNoSpecifiedTests=false test` | exit 0；surefire 报告显示 C1–C12 每条规则至少一个测试（按测试名/断言消息核对，不预设总数） |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0（0 errors） |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high` | exit 0（0 findings） |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2633-wi10-nop-code-export-contract.md --strict` | draft 阶段 exit 0 即门禁（未勾选项只产生警告）；closure 时必须全勾选且 Closure Evidence 已写入 |

- 开工第一步（任何改动之前）重采样 `test` / `test-export`，把各自的 `Tests run / Failures / Errors / Skipped` 与失败用例的完整 `Class#method` 集合写入当日 log；后续判定只相对这份记录。`test-contract` 在 Phase 2 新测试出现后才有。
- 新失败裁定：先查是否为新测试的单例配置泄漏（`artifactRoot` / `singleJsonMaxBytes` 未恢复、artifact 目录未清理）；移走新测试后仍复现 → 记为与本计划无关的既有失败并交 coordinator 裁定，不得自行扩大排除列表；移走新测试后消失 → 视为本计划缺陷，必须在计划内修复。
- `-Dtest` 与 `-am` 同用时必须带 `-Dsurefire.failIfNoSpecifiedTests=false`；本 plan 不使用 `-am`，仍保留该参数以免上游模块 0 命中时 surefire 失败。
- Maven 是独立验证形态；日常快路径是 nop-ib（AGENTS.md Commands）。nop-ib 结果不能替代上表的 `test` / `doc-links` 门。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本标签没有 active mission JSON，本计划不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。
- `check-doc-links` 把报告写到 `_tmp/`（已 gitignore）；报告不是交付物，不得提交。

## Execution

- Executor: executor-export-contract
- Draft review: accepted（独立 reviewer `review-wi10-plan`，round 1 rejected 2 blocking → 修订 → round 2 accepted，2026-12-19）
- Coordinator note（协调者说明）：roadmap 的 `Work Item Status` 勾选、每日 log 的共享面写入与最终验收由 roadmap coordinator 在独立 closure audit 之后负责；executor-export-contract 只拥有各 Phase Targets 列出的文件，不得触碰工作树中无关的未提交变更，也不得自行把 `Plan Status` 改为 `completed`。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把“后续 Phase 的测试”当作当前 Phase 的验证。

### Phase 1 - Owner doc 契约钉死与漂移对账

Status: completed
Targets: `ai-dev/design/nop-code/index-export-design.md`, `nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/ICodeIndexExporter.java`, `nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/ExportOptions.java`, `nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/ExportResultDTO.java`, `ai-dev/logs/`

- Item Types: `Decision`、`Fix`、`Proof`

- [x] `Decision`：按 `## Contract Direction` 逐条裁定 D1–D13，并把每条裁定的理由（为什么实现形态是当前契约 / 为什么该字段从未导出因此删除文档不升版本 / 为什么保持版本 1 / 为什么流式化不阻塞）写入当日 `ai-dev/logs/`；design 只落最终结论。若发现实现违反确定性、无时间戳或未知集合报错的不变式，转为 `Fix` 并在 Phase 2 加回归测试，不得改文档迁就。
- [x] `Fix`：owner doc 头部与 §一.1（L4、L13）改为当前状态与 13 个集合；§三.2（L54-63）集合清单同步为 13。
- [x] `Fix`：§三.2 单 JSON 根钉死为精确形状：`{format:"nop-code-export", formatVersion:<FORMAT_VERSION>, indexId:<请求值>} ∪ 请求的集合数组`；集合按 `ALL_COLLECTIONS` 的规范顺序输出、与请求顺序无关；空集合输出空数组；明确不输出 `projectRoot`/`exportedAt`/`stats`（`stats` 只在 `ExportResultDTO`，L58 不再作为 payload 根字段），并写明理由是确定性（同一 indexId 字节级一致、payload 无时间戳）。
- [x] `Fix`：§三.2 split 契约钉死：`manifest.json` 精确键集 `{format, formatVersion, indexId, collections}`，其中 `collections` 为 `{<collection>: {file: "<collection>.ndjson", rows: <int>}}`；每集合一个 UTF-8 NDJSON 文件；manifest 不含 stats、时间戳；`artifactDir` 语义为 `<artifactRoot>/<indexId>-<epochMillis>`（时间戳只允许出现在目录名，不得进入 payload/manifest）。
- [x] `Fix`：§三.3 字段表：新增 `resourceDependencies`（NopResourceDependency）行，导出字段恰为 `id, fromPath, toPath, edgeType, deltaLayer, layerPriority, moduleId, resolved, heuristic, extractorId`；把 `usageCount` 按 `*` 约定标注为能力裁剪（`_NopCodeSymbol` 无 getter，`notGenCode`），把 D7 的 debug-only 列按实现现实收敛（不再声称导出 `calls.context/metadata`、`usages.context/metadata`、`semanticEdges.extData`、`unresolvedRefs.attemptCount/lastAttemptAt`）；写明 `includeSemanticEdges=false` 时整个 `semanticEdges` 键被省略（不是空数组）；未知集合报错语义与 `NopCodeErrors` 错误码一致（D9）。
- [x] `Fix`：§三.1/§三.5 钉死版本责任：`ICodeIndexExporter.FORMAT_VERSION` 是唯一权威；单 JSON 根、split manifest 与 `ExportResultDTO.formatVersion` 三个面必须相等；`ExportResultDTO` L10 的默认字面量 1 只是 DTO 的序列化兜底、不是第二权威（exporter 总会覆盖）；加字段/加集合（含 `resourceDependencies`）为兼容、不升版本；删除、改名、改类型、改语义、改行格式为破坏性、必须升版本并在 owner doc 登记迁移说明；消费者必须拒绝高于自身支持版本的导出物；producer 只升不降。
- [x] `Fix`：§三.1（L44 stats 口径）、L50（排序键）、§三.4（L98 内存行为）：stats 写清 `totalMs` 恒填、`rowCount`/`files` 只在 split 模式描述写出的文件；排序键写实际的每集合 `orderBy + id` 次序键（不再写 source,target,line）；内存行为如实写每集合物化且选中集合全部驻留，流式化登记为 optimization candidate。
- [x] `Fix`：删除 `ICodeIndexExporter` L7 与 `ExportOptions` L11 的硬编码集合数，改为不写数字、指向 owner doc 的表述；`ExportResultDTO` L14 改为与实现一致的 `artifactDir` 语义（保留 L10 默认值但在注释中声明非权威）。只改注释，无行为变更。
- [x] `Proof`：逐条核对 owner doc §三 的每个集合名、字段、选项、根键与 manifest 键在 exporter 源码中的来源，并把每个字段追到实体 getter，而不只看 mapper 调用：对每个字段记录“实体 getter 存在且导出 / `notGenCode` 或 getter 缺失因此裁剪（`*`）/ 文档字段应删除”三态结论；结果写入当日 log。要求既无 doc 有而代码无的字段，也无代码有而 doc 无的字段。
- [x] `Proof`：`grep -rn "12 个集合\|12 个实体集合\|12 collections"` 覆盖 `nop-code/` 与 `ai-dev/design/nop-code/`：活文档与源码命中为 0；历史记录（logs/plans/analysis/archived）允许保留并逐一说明。
- [x] `Proof`：docs-for-ai 对账：`docs-for-ai/03-modules/nop-code.md` L45/L238 已写 13 且把完整契约指向 owner doc，`docs-for-ai/04-reference/source-anchors.md` L136 已写第 13 集合；记录 no-change 裁定。若 owner doc 措辞变化使其摘要失真，做最小同步。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] Owner doc 同时包含：单 JSON 根精确键集、manifest 精确键集与文件命名、NDJSON 行格式、13 集合（含 `resourceDependencies`）、`FORMAT_VERSION` 单一权威与升级规则、`artifactDir` 语义。
- [x] Owner doc 不再把 `projectRoot`/`exportedAt`/`stats` 写成 payload 根字段；`stats` 明确只属于 `ExportResultDTO` 且写清 split-only 的 `rowCount`/`files` 口径；payload 与 manifest 无时间戳。
- [x] 字段表覆盖全部 13 个集合；每个列出的字段在对应 row mapper 与实体 getter 上有来源或按 `*`/`‡` 规则显式裁剪；exporter 产出的每个字段都在表里。
- [x] `usageCount` 在 owner doc 中不再是“无条件默认导出”：标注为 `*` 能力裁剪，并且 Phase 2 的 C6/C10 有对应的减集规则。
- [x] `ExportResultDTO` L14 的 artifactDir 描述与实现一致，L10 的默认值在 owner doc 中被声明为非权威。
- [x] Owner doc 对 stats、排序键、内存行为的描述与实现一致（流式化只在 Non-Blocking Follow-ups 出现）。
- [x] `grep` 证明活文档与源码没有陈旧的“12 个集合”计数。
- [x] Java diff 仅注释：`git diff -U0 -- '*.java'` 的增删行全部是注释或空行；`./mvnw -o -pl nop-code/nop-code-api,nop-code/nop-code-service -DskipTests compile` exit 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] No new test required: 本 Phase 只改规范性文档与注释，无行为变更；契约测试归 Phase 2。
- [x] **端到端验证 / 接线验证**：不适用（本 Phase 无行为变更）；端到端契约由 Phase 2 的 GraphQL 入口用例承担。
- [x] `ai-dev/logs/` 对应日期条目已更新（含 D1–D13 裁定理由与 docs-for-ai no-change 结论）。

### Phase 2 - Exporter 级契约测试矩阵

Status: completed
Targets: 新建 nop-code/nop-code-service/src/test/java/io/nop/code/service/TestCodeIndexExportContract.java, `ai-dev/logs/`

- Item Types: `Feature`、`Proof`

- [x] `Feature`：新建 `TestCodeIndexExportContract`（JUnit 5，`@NopTestConfig(localDb = true, initDatabaseSchema = OptionalBoolean.TRUE, enableActionAuth = OptionalBoolean.FALSE)`，与 `TestCodeIndexExporterE2E` 同包同风格），复用 `test-project` 夹具；每用例独立 indexId，artifact 根落 `target/` 下并在每例后清理；`@BeforeEach` 显式设置 `artifactRoot`/`singleJsonMaxBytes`（不继承同 JVM 其他测试类的单例残留），`@AfterEach` 恢复快照。测试的期望值是硬编码字面量（13 个集合名与顺序、根键集、manifest 键集、行白名单、版本字面量 1），不得从 `CodeIndexExporter.ALL_COLLECTIONS` 或 `FORMAT_VERSION` 推导。能力裁剪集单独硬编码并逐项写理由（当前至少 `symbols.usageCount`：`_NopCodeSymbol` 无 getter / `notGenCode`）。
- [x] `Feature`：C1 版本面一致：`ExportResultDTO.formatVersion` = 单 JSON 根 `formatVersion` = manifest `formatVersion` = 文档声明的当前版本（字面量 1）；根与 manifest 的 `format` 均为 `"nop-code-export"`。
- [x] `Feature`：C2 单 JSON 根形状：默认选项的根键集恰为 `{format, formatVersion, indexId}` ∪ 13 个集合名；不出现 `exportedAt`/`projectRoot`/`stats`/`totalMs`；`indexId` 原样回显；每个集合值为数组；子集请求只出现被请求集合，且键顺序为规范顺序（用逆序请求验证）。
- [x] `Feature`：C3 集合枚举与选项：13 个文档集合名全部可请求；未知集合抛 `NopException` 且错误码为 `nop.err.code.export-unknown-collection`；`includeSemanticEdges=false` 时 `semanticEdges` 键整体省略（请求了也不出现）。
- [x] `Feature`：C4 `resourceDependencies` 契约：默认导出包含该集合；用资源依赖夹具（或 DAO 种子）产生非空行，断言行键集恰为文档的 10 个字段；manifest 与 NDJSON 同步出现该集合。
- [x] `Feature`：C5 split manifest 与 stats：顶层键集恰为 `{format, formatVersion, indexId, collections}`；`collections` 键集 = 导出集合集；每个值恰为 `{file, rows}`；`file` = `<collection>.ndjson` 且文件存在；`rows` = 非空行数；manifest 不含时间戳/stats/totalMs；`artifactDir` 位于配置的 artifact 根之下且 basename 以 `<indexId>-` 开头；split 下 `ExportStatsDTO.rowCount/files` 与 manifest 一致，单 JSON 下只断言 `totalMs` 已填。
- [x] `Feature`：C6 NDJSON 行格式：UTF-8；每个非空行可解析为 JSON 对象；无 header/footer/空行；非空文件以 LF 结尾；每行键集 = 该集合（按 debug 标志）的文档白名单 − 能力裁剪集；行数 = manifest `rows`。
- [x] `Feature`：C7 跨形态一致：同一 indexId + options 下，split 的每集合解析行与单 JSON 的数组逐行相等（顺序与内容），manifest 集合集 = 根集合集。
- [x] `Feature`：C8 确定性：同一 indexId 连续两次 split 导出，`manifest.json` 与每个 NDJSON 字节级一致（目录名的时间戳不参与比较）；单 JSON 两次导出一致（既有 E2E 已覆盖，作为回归保留）。
- [x] `Feature`：C9 空集合：对无数据 indexId 导出，单 JSON 根仍包含全部请求集合的 `[]`；split 仍写每个集合的 0 行文件且 manifest `rows=0`。
- [x] `Feature`：C10 debug 字段集：`debug=false` 的行键集恰为文档默认白名单 − 能力裁剪集；`debug=true` 的行键集 = 默认集 ∪ 文档 debug 集 − 能力裁剪集，且不出现白名单外字段（至少覆盖 `symbols` 与 `files`，并抽查无 debug 字段的集合 debug 前后不变）。
- [x] `Feature`：C11 升级棘轮：测试内硬编码当前版本字面量 1、13 个集合名及规范顺序、根键集、manifest 键集与能力裁剪集；任何集合新增/删除/改名、根/manifest 形状变化、版本变化或裁剪集变化都会让 C11 变红，迫使同时更新 owner doc 与版本裁定。
- [x] `Feature`：C12 GraphQL 入口接线：经 `NopCodeIndex__exportIndex`（query，默认 options）调用，返回根契约成立且含全部 13 个集合，证明 `NopCodeIndexBizModel` → `ICodeIndexService` → `ICodeIndexExporter` 的运行时链路连通。
- [x] `Proof`：实跑 `test-contract` → exit 0 并按测试名核对 C1–C12 覆盖；实跑 `test-export` → exit 0；实跑 `test` → 记录 `Tests run / Failures / Errors / Skipped` 并与开工基线比较。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] C1–C12 每条至少有一个命名测试；断言消息写明规则编号与 owner doc 章节。
- [x] 期望值独立（字面量 oracle），不引用生产常量；C11 在 `FORMAT_VERSION`、集合清单或能力裁剪集变化时必红（以阅读测试代码确认，不靠临时改生产代码做变异探针）。
- [x] 能力裁剪规则生效：`symbols.usageCount` 被显式排除并带理由；其余 `*` 字段按实体 getter 实际存在情况断言。
- [x] `resourceDependencies` 的行白名单在非空数据上断言，不得只断言空数组。
- [x] split 契约在真实文件系统上验证：manifest `rows` = 非空 NDJSON 行数；文件存在；无时间戳键；stats 口径与 owner doc 一致。
- [x] 跨形态一致：split 行与 single JSON 数组逐行相等（顺序 + 内容）。
- [x] 空索引与 debug 字段集两项均有断言。
- [x] GraphQL 入口用例覆盖默认 13 集合，证明接线而不是只测 exporter bean。
- [x] `test-contract` exit 0；`test-export` exit 0；`test` 无基线外失败（失败集合与开工重采样比较）。
- [x] 既有 `TestCodeIndexExporterE2E` 未被削弱：`git diff -- nop-code/nop-code-service/src/test/java/io/nop/code/service/TestCodeIndexExporterE2E.java` 为空；若必须改动，只允许新增断言，不允许删除或放宽。
- [x] **无静默跳过**：每条契约断言都有明确的正向或反向检查；不得 catch 断言异常后忽略，也不得用 `assertTrue(true)` 式占位。
- [x] **端到端验证（Anti-Hollow）**：C12 从 GraphQL 用户入口到导出 payload 完整跑通；不是只调用 exporter bean。
- [x] **接线验证**：C12 证明 BizModel → service → exporter 的调用链在运行时连通。
- [x] `ai-dev/logs/` 对应日期条目已更新（含测试计数与基线对比）。

### Phase 3 - 全量验证、追溯与 closure 交接

Status: completed
Targets: `ai-dev/logs/`、本 plan 文件的 checklist 维护

- Item Types: `Proof`

- [x] `Proof`：逐项复跑 verify keys（`test`、`test-export`、`test-contract`、`doc-links`、`hollow-scan`、`plan-checklist`），把命令、退出码与关键计数写入当日 log。
- [x] `Proof`：双向追溯：owner doc 的每条契约规则至少映射一个测试（C1–C12），每个测试至少映射一条文档规则；孤儿项必须补齐或说明。
- [x] `Proof`：越界证明：开工前 `git status --porcelain=v1 | sort > _tmp/wi10-before.txt`，结束时同法生成 after 并 `diff`；定义 `allowed = Phase Targets ∪ ai-dev/logs/{year}/{month}-{day}.md ∪ 本 plan 文件`，断言新增条目集合减去 `allowed` 为空。其他会话的既有条目原样保留；无法归因的新条目必须停下回报，不得清理。
- [x] `Proof`：record-note 评估（是否需要 `ai-dev/bugs/` bug note 或 `ai-dev/lessons/` lesson），结论（含否定）写入当日 log。
- [x] `Proof`：把结果交给独立 closure audit；executor 不把 `Plan Status` 改为 `completed`，不勾选 roadmap，不提交。

Exit Criteria:

> 每个 Phase 完成后，必须逐条勾选本节。所有 `[x]` 后才能将 Phase Status 改为 `completed`。

- [x] 全部 verify keys 有 exit 0 的记录（`test` 若基线有失败，则失败集合 ⊆ 基线记录）；未运行不得写通过。
- [x] 追溯表无孤儿：每条文档规则有测试，每个测试有规则归属。
- [x] 越界证明通过：新增文件/改动 ⊆ `allowed`，无关未提交变更原样保留。
- [x] `Plan Status` 保持 draft/active，roadmap checkbox 未动，未提交。
- [x] No owner-doc update required：本 Phase 只验证与记录，不新增契约。
- [x] `ai-dev/logs/` 收口条目已写入，且与 plan 内状态一致。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] WI0 依赖为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30），WI10 仍属 M5（L55）。
- [x] Owner doc 与 live 实现一致：13 集合、单 JSON 根、split manifest、NDJSON 行格式、版本责任与升级规则。
- [x] 所有 in-scope confirmed owner-doc drift（D1–D13）已收敛；无“接口存在但语义未落地”的替代。
- [x] 契约测试 C1–C12 全绿，且期望值独立于生产常量（升级棘轮有效）。
- [x] 未被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift；确定性不变式未被违反（若违反，已在计划内修复）。
- [x] 受影响的 owner docs 已同步（design + `ExportResultDTO`/`ICodeIndexExporter`/`ExportOptions` 注释）；docs-for-ai 的 no-change 裁定已记录。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成，evidence 写入 `## Closure`（不得自审，也不得由 draft reviewer 兼任）。
- [x] **Anti-Hollow Check**：GraphQL → service → exporter → payload 调用链在运行时连通（C12）；无空方法体 / 静默跳过 / no-op 作为正常实现。
- [x] `./mvnw -o -pl nop-code/nop-code-service test` exit 0（或失败集合 ⊆ 基线）。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2633-wi10-nop-code-export-contract.md --strict` exit 0。
- [x] `ai-dev/logs/` 收口记录与上述状态一致。

## Deferred But Adjudicated

### CLI 进程级 / 打包级导出断言

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 本计划只钉 exporter 契约；CLI 命令面、shaded jar 与进程级冒烟由 nop-code-cli 的 WI4 拥有，WI4 直接复用本计划钉死的契约测试面，不需要本计划等它完成。
- Successor Required: `yes`
- Successor Path: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md` M1-WI4

## Non-Blocking Follow-ups

- 导出流式化（当前每集合 `findAllByQuery` 物化，且选中集合全部驻留）：`optimization candidate`；不改变导出物契约，大索引内存上限属性能属性，由 coordinator 裁定 successor。
- `symbols.usageCount` 若未来需要出现在导出物中，必须先让实体生成 getter（去掉 `notGenCode`）或由 symbols 聚合派生：属加性字段，不升版本，但需同时更新 owner doc 与 C6/C10/C11。
- 单 JSON 模式下 `ExportStatsDTO.rowCount` 目前为空（只有 `totalMs`）；若要让两种模式统一，属 DTO 行为变化，由 successor 裁定，本计划按现状写契约。
- WI11（资源依赖索引的 CLI 子命令）与 WI12（文档路由收口）将消费本契约；它们不是本计划的交付物。
- 无其他 plan-owned work。

## Closure

Status Note: 独立 auditor audit-export-contract 复核通过：owner doc 与 live exporter 契约一致（D1–D13 全部收敛），C1–C12 契约测试全绿，全量 `test` exit 0（388/0/0/14）、`test-export` exit 0（9/0/0/0）、`test-contract` exit 0（12/0/0/0）、`doc-links` 0 errors、`hollow-scan` 0 findings、`check-plan-checklist --strict` exit 0；无 in-scope live defect 或 contract drift 被降级到 deferred/follow-up。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: audit-export-contract（独立 closure auditor 子 agent；未参与 draft、review 或 execute）
- Audit Session: 独立子 agent 会话；round 1 因共享工作树外部失败（并发会话的 TestResourceNodeDetail）未关闭，round 2 在并发改动收敛后复跑全绿并关闭
- Evidence:
  - Exit Criteria Phase 1：PASS。owner doc 含单 JSON 根精确键集、manifest 精确键集与文件命名、NDJSON 行格式、13 集合含 resourceDependencies、FORMAT_VERSION 单一权威与升级规则、artifactDir 语义（§3.1–§3.5）；根不含 projectRoot/exportedAt/stats，stats 仅在 ExportResultDTO 且 rowCount/files 为 split-only；字段表 13 集合与 exporter row mapper 逐集合一致；usageCount 标注为 * 能力裁剪；grep 12 个集合/12 个实体集合/12 collections 在 nop-code/、ai-dev/design/nop-code/、docs-for-ai/ 0 命中；Java diff 仅注释；编译由 test 运行隐式证明 exit 0；doc-links exit 0；No new test required 理由成立（本 Phase 无行为变更）；端到端/接线验证由 Phase 2 C12 承担；daily log 已更新。
  - Exit Criteria Phase 2：PASS。surefire 报告含 c1_–c12_ 全部 12 个命名用例；期望值为硬编码字面量 oracle（13 集合名与顺序、根/manifest 键集、行白名单、版本 1），仅 C11 刻意对拍生产常量；能力裁剪集硬编码并逐项写理由；C4 在 resdep-models 夹具上产生非空 resourceDependencies 行并断言 10 字段；C5/C6 在真实文件系统验证 manifest rows = NDJSON 行数、文件存在、无时间戳键、stats 口径；C7 逐行比较 split 与 single JSON；C9 空索引与 C10 debug 字段均有断言；C12 经 NopCodeIndex__exportIndex 证明 BizModel → ICodeIndexService → ICodeIndexExporter 运行时连通；TestCodeIndexExporterE2E 的 git diff 为空；无 catch 断言异常或占位断言。
  - Exit Criteria Phase 3：PASS。全部 verify keys 复跑（test exit 0；test-export exit 0；test-contract exit 0；doc-links exit 0；hollow-scan exit 0；plan-checklist exit 0）；双向追溯无孤儿（§3.4 内存行为与 §3.5 消费者拒绝高版本已说明）；越界证明 comm -13 新增条目 = 4 个 Targets 已跟踪文件 + 新测试文件 + 并发会话的 2636 plan，无 Targets 外改动；roadmap checkbox 未动、未提交；本 Phase 只验证记录（No owner-doc update required）；daily log 收口条目已写入。
  - Closure Gate 1：PASS。WI0 为 [x]（roadmap L30），WI10 位于 M5（L55）。
  - Closure Gate 2：PASS。owner doc 逐项对照 CodeIndexExporter（ALL_COLLECTIONS、FORMAT_VERSION 三处写入、split manifest/NDJSON、单 JSON 根、每集合 orderBy + id）与 ExportResultDTO/ICodeIndexExporter。
  - Closure Gate 3：PASS。D1–D13 全部收敛，无“接口存在但语义未落地”的替代。
  - Closure Gate 4：PASS。C1–C12 全绿；期望值不从 ALL_COLLECTIONS/FORMAT_VERSION 推导（C11 为刻意对拍）。
  - Closure Gate 5：PASS。无 in-scope defect 被降级；确定性（C8 两次导出字节级一致）、payload/manifest 无时间戳（C2/C5）、未知集合报错（C3）均未违反。
  - Closure Gate 6：PASS。design + 三处注释已同步；docs-for-ai no-change 裁定记录于 daily log。
  - Closure Gate 7：PASS。本 closure audit 由独立子 agent audit-export-contract 执行（非 executor、非 draft reviewer），evidence 写入本节。
  - Closure Gate 8：PASS（Anti-Hollow）。C12 从 GraphQL 用户入口到 payload；行映射为真实 DAO 查询与字段赋值，无空方法体/静默跳过/no-op 作为正常实现；hollow-scan 0 findings。
  - Closure Gate 9：PASS。./mvnw -o -pl nop-code/nop-code-service test exit 0；Tests run 388, Failures 0, Errors 0, Skipped 14。
  - Closure Gate 10：PASS。node ai-dev/tools/check-doc-links.mjs --strict exit 0，0 errors。
  - Closure Gate 11：PASS。node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-service --severity high exit 0，0 findings（77 个 main Java 文件）。
  - Closure Gate 12：PASS。node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2633-wi10-nop-code-export-contract.md --strict 在本节写入后复跑 exit 0。
  - Closure Gate 13：PASS。daily log 记录了执行、各验证计数与交独立 closure audit；roadmap 勾选与 log 共享面按计划 Coordinator note 由 coordinator 在本审计后串行写入。
  - Deferred 分类检查：PASS。CLI 进程级/打包级断言归 WI4（out-of-scope improvement）；流式化、usageCount 未来导出、单 JSON rowCount 为 optimization candidate/follow-up，均有非阻塞理由，未把 in-scope live defect 或 contract drift 降级。

Follow-up:

- 导出流式化（optimization candidate，见 Non-Blocking Follow-ups）。
- symbols.usageCount 若未来导出，需同时更新 owner doc、C6/C10/C11。
- 单 JSON 模式 rowCount 口径统一由 successor 裁定。
- WI11/WI12 将消费本契约，不属本计划交付物。
- 无其他 plan-owned work。

## Risks And Rollback

- **共享工作树的失败漂移**：`test` 的失败集合随并发会话变化。执行者必须以开工重采样为准，不得把既有失败归因于本计划，也不得顺手修复其他 roadmap 的模块；集合变化先记录再按 Verify Commands 的“新失败裁定”处理。
- **单例配置泄漏**：`CodeIndexExporter` 是单例 bean，`artifactRoot`/`singleJsonMaxBytes` 会被同 JVM 的其他测试类改写（既有 E2E L175-185 设置 cap=10 后不恢复）。新测试必须每例设置并恢复，否则会出现“单独跑绿、整类跑红”。
- **测试自证（tautology）**：若期望值引用 `ALL_COLLECTIONS` 或 `FORMAT_VERSION`，则契约变更不会让测试变红。C1–C12 必须用硬编码字面量。
- **能力裁剪漂移**：若未来实体生成 `usageCount` 等列，C6/C10/C11 会按设计变红；正确动作是同时更新 owner doc（去掉 `*`）、测试裁剪集与版本裁定，而不是放宽断言。
- **artifact 目录污染**：split 导出会写文件，测试必须落在 `target/` 下并在每例后删除，不得写仓库其他位置。
- **文档过度修正**：owner doc 只写当前契约，不写漂移历史或“Proposed vs Current”；裁定理由进 `ai-dev/logs/`，不写进 design。
- **回滚**：`git checkout -- ai-dev/design/nop-code/index-export-design.md` 恢复文档，恢复三处注释，删除新测试类即可；无生产行为、配置或数据迁移需要回滚。
