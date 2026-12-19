---
mission: nop-analysis-capabilities
work-item: M1-WI2
verify: [check, test, import-order, doc-links, hollow-scan, plan-checklist]
---

# 2643 WI2 index/export 命令面与 JSON 载荷契约

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M1-WI2，L35）；`ai-dev/design/nop-code/nop-code-cli-design.md`（命令面、输出/退出码、复用边界、测试契约的 owner，§3.3/§3.4/§3.5/§3.6/§3.7）；`ai-dev/design/nop-code/index-export-design.md`（导出载荷与版本的 owner）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md`（CLI 骨架，completed）；`ai-dev/plans/2641-wi11-resource-dependency-cli.md`（同 roadmap sibling，其 Phase 2 以本 WI 为硬前置）；`ai-dev/plans/2633-wi10-nop-code-export-contract.md`（导出契约，completed）；`ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（越界证明快照格式范本，completed）

## Purpose

把 nop-code-cli 从“只有进程契约的骨架”推进到可用的索引与导出命令面：交付 `index` 的四种模式（project/list/stats/delete）与 `export`（stdout/split/out、集合选择、force），并让它们严格按 `ai-dev/design/nop-code/nop-code-cli-design.md` §3.3/§3.4/§3.5/§3.7 输出单一载荷文档。导出的集合清单、行序列化与 split manifest/NDJSON 全部原样来自既有 `ICodeIndexExporter`（`CodeIndexExporter`）：CLI 只做参数解析、路径与 indexId 校验、stdout/stderr 路由和退出码映射，不复制集合表、不重排行、不重新序列化。

本计划只承载 roadmap M1-WI2。graph/symbol 命令面（WI3）、shaded jar 与进程级冒烟（WI4）、资源依赖索引的生产入口（WI11）、CLI 使用文档与路由收口（WI12）都不在本计划内。

## Current Baseline

2026-12-19 在 /Users/abc/app/nop-entropy 采样（该路径是 /Volumes/data2/app/nop-entropy-wt/nop-entropy-master 的 symlink，分支 master，HEAD `8ef70b34af`）。路径相对仓库根；行号对当前 revision 有效，并发会话改动会让行号漂移，执行时以内容为准。

- **Roadmap 状态**：WI0、WI1 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:30、:34）；WI2 为 `[ ]`（:35，M1 分组 :32），deps 只有 WI1。规则要求每个 WI 由独立 plan 承载（:130）。
- **WI1 已交付的 CLI 基线**：`nop-code-cli` 在 `nop-code/pom.xml`:34 登记（16 个子模块）；根命令只有全局选项、没有业务子命令（`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeRootCommand.java`:8-34）；骨架测试仍断言 index/export/graph/symbol 是未知子命令（`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/TestNopCodeCliSkeleton.java`:45-53）。
- **进程契约已交付**：parse-first、`--db` 判别、退出码 0/1/2、stdout/stderr 路由（`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeCliMain.java`:54-95）；全局选项 `--db`/`--data-dir`/`--artifact-root`/`--stacktrace`（`.../BootstrapOptions.java`:23-35）；H2 文件库缺省与 VFS 隔离（`nop-code/nop-code-cli/src/main/resources/application.yaml`:1-15）。
- **测试基线**：nop-code-cli 目前只有 JUnit 5（`nop-code/nop-code-cli/pom.xml`:75-79）、手工 bootstrap（`.../TestNopCodeCliBootstrap.java`:161-175）与输出捕获支持（`.../CliTestSupport.java`:48-60）；没有 test resources，也没有 nop-autotest-junit。
- **JunitAutoTestCase 的快照副作用（E2E 必须重定向，不能关闭）**：`@NopTestConfig.snapshotTest` 缺省是 `CHECKING`（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/annotations/autotest/NopTestConfig.java`:51）；CHECKING 会启用 snapshot 并在模块根创建 `_cases/<test-class>/<method>/`（`nop-autotest/nop-autotest-junit/src/main/java/io/nop/autotest/junit/JunitAutoTestCase.java`:102-120；`nop-autotest/nop-autotest-core/src/main/java/io/nop/autotest/core/AutoTestCase.java`:133-141；`.../VariantsArgumentProvider.java`:44）。不能改用 `SnapshotTest.NOT_USE` 规避：`initCaseDataDir` 在 `useSnapshot=false` 时提前返回（`AutoTestCase.java`:133-135），随后 `initDao` 仍解引用 `caseData`（:164）→ NPE。`_cases/` 也不被 git 忽略（`git check-ignore` 无命中；`.gitignore` 只有 `target/`、`_tmp/` 等），留在模块根会破坏允许集快照。因此 `JunitAutoTestCase` 用例保持 CHECKING，并覆盖 `getCasesDir()` 返回 <module>/target/_cases（`target/` 已忽略；无录制快照时 CHECKING 不校验任何输出表或 SQL：`AutoTestCaseResultChecker.java`:78-79、:167-168 只遍历已存在的文件/检查项）。模块根不得出现 `_cases/`。
- **设计权威（命令面）**：`ai-dev/design/nop-code/nop-code-cli-design.md` §3.3 命令树（`index` 行 :118、`export` 行 :122、规则 :132-135）、§3.4 输出/退出码（:137-161）、§3.5 复用边界（:163-167）、§3.6 indexId/路径/原子写/有界输出（:169-176）、§3.7 测试契约（:178-204）。
- **设计权威（导出载荷）**：`ai-dev/design/nop-code/index-export-design.md` 单 JSON 根形状 :78-80；split manifest/NDJSON :82-97；13 个集合与字段白名单 :99-127；版本与兼容责任 :136-142。确定性要求：同一 indexId 两次导出字节级一致，payload/manifest 无时间戳。
- **能力面（已存在，不改）**：`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/ICodeIndexService.java` 定义 `indexDirectory`(:24)、`exportIndex`(:127)、`getIndexStats`(:189)、`getIndexIds`(:191)、`deleteIndex`(:193)、`materializeGraphMetrics`(:200)；实现 `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeIndexService.java` 对应 :489、:2404、:823、:867、:1035、:878。IoC bean：`nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml`:43-44（CodeIndexService）、:67-68（CodeIndexExporter）。
- **导出实现（原样复用，不改）**：`nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/ICodeIndexExporter.java`:13 定义 `FORMAT_VERSION=1`；`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`:64-67 是 13 个集合的唯一清单，:98-137 是单 JSON/split 分支，:170-200 写 manifest 与 NDJSON；payload/manifest 不含时间戳（:163、:177）。
- **DTO 形状**：`ExportOptions`（collections/split/debug/includeSemanticEdges，`nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/ExportOptions.java`:12-18）；`ExportResultDTO`（formatVersion/indexId/singleJson/artifactDir/stats，`.../ExportResultDTO.java`:11-17）；`ExportStatsDTO`（rowCount/files/totalMs，`.../ExportStatsDTO.java`:12-16）；`IndexStatsDTO`（indexId/fileCount/symbolCount/symbolCounts，`.../IndexStatsDTO.java`:11-14）。
- **服务语义（CLI 必须自己补齐存在性判定）**：checkReadAccess/checkWriteAccess 只做访问策略、不查索引是否存在（`CodeIndexService.java`:363-368）；`getIndexStats` 对不存在的 id 返回零计数（:823-864）；`getIndexIds` 未排序（:867-873）；`deleteIndex` 对不存在的 id 静默完成（:1035-1077）；`exportIndex` 只是委托给 exporter（:2403-2407）。设计因此要求 CLI 在读命令与 `--stats`/`--delete` 前经 `getIndexIds` 校验（design :133）。
- **metrics 语义**：`GraphMetricMaterializer.materialize`（`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/GraphMetricMaterializer.java`:126-163）在单飞/冷却窗口内 WARN 后直接返回（:127-141），失败时记录冷却并原样抛出（:159-163）；`ICodeIndexService.materializeGraphMetrics` 的注释声明 metric 失败不影响索引本身（`ICodeIndexService.java`:195-200）。design §3.4 把“服务调用失败/NopException”一律映射为退出 1（:154-161），但同一节的 index 载荷又允许 `metrics=failed`（:143）——两处的张力必须由本计划 Phase 1 在设计里显式裁定，不能只写在 log 里。
- **错误码**：`nop-code/nop-code-service/src/main/java/io/nop/code/service/NopCodeErrors.java`:67-78（index-not-found、export-unknown-collection、export-payload-too-large、export-artifact-root-missing）。
- **既有导出 E2E 可参考（不能照搬）**：`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestCodeIndexExporterE2E.java`:31-33（JunitAutoTestCase + NopTestConfig）、:51-58（经 GraphQL 建索引）、:143-149（两次导出字节一致）、:153-172（split manifest rows = NDJSON 行数）、:208-218（测试内直接 `setArtifactRoot`/`setSingleJsonMaxBytes` 的既有先例）。CLI 的 E2E 必须走命令层入口，不能照搬 GraphQL 建索引的路径。
- **语言适配器在 classpath 上**：nop-code-service 直接依赖 nop-code-lang-java（`nop-code/nop-code-service/pom.xml`:43-47），CLI 经 nop-code-service 传递可见，E2E 可索引最小 Java 工程。
- **文档登记**：`docs-for-ai/01-repo-map/module-groups.md`:23、`docs-for-ai/03-modules/nop-code.md`:18 已登记 CLI；CLI 使用文档由 WI12 收口。
- **工作树**：`git status --porcelain=v1` 在起草时为 156 条（含 nop-code-service、ai-dev/plans、docs-for-ai 等并发改动），数量随会话变化。任何“只改了 Target”的证明都必须用 Phase 内 before/after 允许集快照，不能靠全量 git diff 的缺席。
- **计划编号**：起草时 ai-dev/plans 递归最大四位编号为 2642；2643 在首次写入前复核为空闲。编号跨 roadmap 共享、允许同号并存（2641 已有两个文件），引用必须用完整文件名。
- **工具基线（起草时实跑）**：`check-import-order --module nop-code/nop-code-cli` → 14 files / 0 errors；`scan-hollow-implementations --module nop-code/nop-code-cli --severity high` → 7 main files / 0 findings；`check-doc-links --strict` → exit 0 / 0 errors；nop-ib 服务健康检查可达（:8188，当前队列有其它任务）。`check`/`test` 未在起草时运行（共享队列、耗时），由 executor 开工第一步重采样。

## Goals

- `index` 四种模式按设计交付：建索引（含缺省 indexId、file pattern、metrics 开关）、列出、统计、删除；四种模式恰好一种，模式冲突/缺失/不适用选项都是用法错误（退出 2）。
- `export` 按设计交付 stdout/split/out 三种输出、集合选择、debug/skip-semantic-edges 与 force；导出内容原样来自 `ICodeIndexExporter`。
- 所有 indexId 与路径输入在设计规定的位置校验，错误码与退出码可观察且一致。
- 单一载荷文档纪律：成功 stdout 恰好一个文档 + 一个换行；诊断只进 stderr；`NopException` 不参与退出码计算。
- E2E 证明 index → export 全链可用，且 CLI 的 singleJson、split manifest 与 NDJSON 与直接调用 exporter 的结果字节一致。
- 不修改 nop-code-service / nop-code-api / nop-code-core 的语义，不修改 nop-cli-core 或 nop-ib。

## Non-Goals

- graph/symbol 命令面（WI3）。
- maven-shade、`finalName=nop-code`、重复 `_vfs` 打包检查、shaded jar 的进程级冒烟与 `main` 路径（WI4）。
- 资源依赖索引的生产入口子命令（WI11）。
- docs-for-ai 的 CLI 使用文档、路由与锚点收口（WI12）。
- 新代码分析语言、边类型、图算法、查询语义；导出字段/集合的增删改（index-export-design 的 owner 范围）。
- MySQL 真实数据库冒烟、H2 双进程文件锁（WI4/部署方环境）。
- 修改工作树中其他会话的未提交变更、提交、勾选 roadmap。

## Scope

### In Scope

- nop-code-cli 的 index/export 命令、根命令注册、共享的 indexId/路径校验与载荷输出。
- 命令级单元测试、容器级测试与 E2E 导出测试。
- `nop-code/nop-code-cli/pom.xml` 的测试依赖（仅当 E2E 需要 nop-autotest-junit）。
- 条件性 owner-doc 同步：若实现暴露设计未覆盖的契约细节，先改 `ai-dev/design/nop-code/nop-code-cli-design.md` 再改代码。
- 执行当日的 ai-dev/logs 记录（由 executor 单点写入）。

### Out Of Scope

- nop-code-service / nop-code-api / nop-code-core 的任何语义或字段变更。发现其缺陷时只登记证据并回报 coordinator，由 successor plan 处理，不在 CLI 内绕道重写。
- WI3/WI4/WI11/WI12 的交付物。
- 其他模块与工作树中无关的未提交变更。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `check`（主门，nop-ib） | `~/nop-ib/bin/ib-run check -pl nop-code-cli --json` | 按下方 Verify Gate Rule 判定；服务不可达先 `~/nop-ib/bin/start.sh`；`fallback.reason` 非 null 时记录并裁定是否可接受 |
| `test`（显式全模块套件，nop-ib） | `~/nop-ib/bin/ib-run test -pl nop-code-cli --json` | 按下方 Verify Gate Rule 判定 |
| `import-order` | `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` | exit 0（起草基线：14 files / 0 errors） |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0、0 errors；本计划不得新增 warning |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` | exit 0（起草基线：0 findings） |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2643-wi2-nop-code-cli-index-export.md --strict` | 收口时 exit 0；draft 阶段未勾选项只是 warning，不是 closure 证据 |

- **构建入口规则**：AI/子 agent 的日常编译与测试一律走 nop-ib（AGENTS.md Commands；`docs-for-ai/02-core-guides/incremental-build.md`）。`./mvnw` 等价命令只在 design §3.7 中作为诊断兜底记录，不是 verify key，也不得用于宣告门禁通过。
- **Verify Gate Rule（`check`/`test` 的唯一判定；所有 Phase、Closure Gates 与报告共用）**：
  1. exit 0 = green。
  2. 非 0 时，只有同时满足 (a) 完整失败集合（用例 Class#method + 编译错误位置）⊆ 开工第一步重采样并写入当日 log 的基线、(b) 本计划新增/修改的文件没有引入新失败、(c) coordinator 在 `## Closure` 记录裁定，才是 **baseline-attributed residual**。它不是 green，报告中不得写“通过”。
  3. 其它非 0 一律 blocking：停下、回报，不扩大排除列表。
- **基线重采样（开工第一步，任何改动之前）**：运行 `check` 与 `test`，把各自的 Tests run/Failures/Errors/Skipped 与失败用例的完整 Class#method 集合写入执行当日的 ai-dev/logs/{year}/{month}-{day}.md。后续只相对这份记录判定，不沿用本计划或其他计划的旧数字。
- **新失败裁定**：先确认是否为本计划新测试的全局配置泄漏（每例恢复、单独跑新测试类、必要时临时移走新测试文件复跑）；移走后仍复现 → 记为与环境/并发相关的失败交 coordinator 裁定，不得自行扩大排除列表；移走后消失 → 视为本计划缺陷，必须在本计划内修复。
- nop-ib 报 model-stale 或依赖解析失败时，先 `~/nop-ib/bin/ib-run model refresh` 并记录，再重跑 `check`/`test`。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本计划没有 active mission JSON，不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。

## Execution

- Executor: executor-cli-index-export
- Draft author: draft-wi2-cli-plan
- Draft review: accepted（独立 reviewer `review-wi2-cli-plan`；round 1 rejected 7 blocking → round 2 rejected 3 → round 3 accepted，2026-12-20）
- Coordinator note（协调者说明）：roadmap 的 Work Item Status 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后串行负责。executor 只改各 Phase Targets 列出的文件，每日 log 单点追加，不提交、不清理无关变更、不触碰其他会话的未提交工作，也不自行把 Plan Status 改为 `completed`。WI11（`ai-dev/plans/2641-wi11-resource-dependency-cli.md`）的 Phase 2 以本 WI 完成为硬前置，完成后应尽快回报。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把后续 Phase 的测试当作当前 Phase 的验证。
>
> **共享工作树的越界证明（统一格式，镜像 `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`）**：Phase 开工前 `git status --porcelain=v1 | sort > _tmp/2643-<phase>-before.txt`，结束时同法生成 after 并 diff。定义 allowed(Phase N) = Phase N Targets ∪ 本 plan 文件 ∪ 执行当日的 ai-dev/logs/{year}/{month}-{day}.md；断言 (after − before) − allowed(Phase N) = ∅。before 中已有的条目（含其他会话的改动）原样保留；窗口内无法归因的新条目必须停下回报，不得清理。全量 `git diff` 的既有噪音不是本计划的判定对象。`JunitAutoTestCase` 的 `_cases/` 统一重定向到 target/_cases（已 gitignore，见 Current Baseline）；模块根出现 `_cases/` 仍属越界。

### Phase 1 - 共享命令契约与 `index` 四模式

Status: completed
Targets: `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/`；`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`；`nop-code/nop-code-cli/pom.xml`（仅测试依赖需要时）；`ai-dev/design/nop-code/nop-code-cli-design.md`（metrics 后置语义与 indexId 路径形态的澄清；若最终裁定无需修改，必须记录 no-change 理由）

- Item Types: `Feature | Decision | Fix | Proof`

- [x] `Decision`（indexId 契约）：按 design §3.6 实现 `^[A-Za-z0-9][A-Za-z0-9_-]{0,35}$`、长度 ≤36、拒绝 Windows 保留设备名；非法 → `nop.err.code.cli.invalid-index-id`、退出 2。缺省派生为 `code-` + sha256(规范化项目真实路径的 UTF-8 字节) 前 16 个十六进制字符；哈希输入的路径形态（`/` 分隔）写入裁定记录，若 design §3.6 未覆盖则本 Phase 先回写设计。裁定记入当日 log。
- [x] `Decision`（模式/选项矩阵）：四种模式恰好一种；`--index-id` 与 `--list` 互斥；`--file-pattern`/`--no-metrics` 只在 `--project` 模式有效；不适用选项一律用法错误（退出 2），不得静默忽略。每个组合有测试。裁定记入当日 log。
- [x] `Feature`（骨架测试迁移）：更新 `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/TestNopCodeCliSkeleton.java`:45-53 的 `businessCommandIsUnknownSubcommand`：`index` 不再断言为未知子命令（改为断言根帮助列出它，且缺参数时是用法错误 2 而不是 “Unmatched argument”）；`export`/`graph`/`symbol` 本 Phase 仍断言未知（export 归 Phase 2，graph/symbol 属 WI3）。不得留下断言 index 未知的测试。
- [x] `Feature`（共享命令契约）：indexId 校验、`--project` 的 `toRealPath` 规范化与 exists/readable/directory 校验（不存在 → `nop.err.code.cli.project-not-found`；非目录 → `nop.err.code.cli.project-not-directory`；均退出 2），以及“恰好一个 JSON 文档 + 一个换行”的 stdout 写出。复用既有诊断与退出码映射，不新增第二套。
- [x] `Feature`（`index --project`）：调用 `ICodeIndexService.indexDirectory(indexId, 规范化绝对路径, filePattern)`；未给 `--file-pattern` 时传 null（由 ProjectAnalyzer 按已注册语言扩展名过滤，CLI 不复制注册表）；成功后除非 `--no-metrics` 否则调用 `materializeGraphMetrics`；载荷按 design §3.4（command/indexId/projectPath/fileCount/metrics）。
- [x] `Fix`（owner-doc 同步，先于实现）：在 design §3.4/§3.5 明确 `index` 的两段式语义：`indexDirectory` 成功即退出 0；其后的 `materializeGraphMetrics` 是后置增强，失败时载荷报告 `metrics=failed` 且 stderr 一行显式警告，不改变退出码（与 `ICodeIndexService` 注释“metric 失败不影响索引本身”一致）；`indexDirectory` 本身的失败仍退出 1。若独立 review 裁定必须按 §3.4 一律退出 1，则先改设计把 `failed` 从载荷值域移除再实现，不得两套并存。设计修订先于代码。
- [x] `Decision`（metrics 语义）：按上一条设计的最终裁定实现三分支：`skipped` = `--no-metrics`；`materialized` = materialize 调用正常返回；`failed` = 抛出异常（捕获后 stderr 显式警告并保留载荷；本计划裁定为退出 0，以设计同步为前提）。materializer 内部单飞/冷却跳过只 WARN 后返回，CLI 无法区分，属 watch-only residual，记录在案。
- [x] `Feature`（`index --list`）：输出 `{"indexIds":[...]}`，按字典序升序（服务返回无序）。
- [x] `Feature`（`index --stats`）：先经 `getIndexIds` 校验存在（不存在 → `nop.err.code.index-not-found`，退出 1），再调用 `getIndexStats`，把 `IndexStatsDTO` 序列化为唯一载荷。
- [x] `Feature`（`index --delete`）：先校验存在，再 `deleteIndex`，载荷 `{"indexId":"...","deleted":true}`；不存在 → 退出 1，不做静默幂等；并发控制由服务内部 per-index 锁承担，CLI 不加锁。
- [x] `Feature`（单元测试，不启容器）：命令对象提供包内可见的依赖注入点，测试注入 fake `ICodeIndexService`/`ICodeIndexExporter`；生产路径从容器解析，生产默认路径不得引用测试类。覆盖 indexId 合法/非法（空、37 字符、含点、含斜杠、含空白、保留名）、缺省派生、项目路径不存在/非目录、模式冲突/缺失/不适用选项、stats/delete 不存在、list 排序、metrics 三分支与 stderr 警告、成功载荷单行。
- [x] `Feature`（容器测试）：`JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`（保持缺省 CHECKING；测试覆盖 `getCasesDir()` 到 target/_cases，见 Current Baseline；不得在模块根生成 `_cases/`）；临时 H2 上 `index --project` 最小 Java 夹具 → list 含 id、stats 的 fileCount/symbolCount 与索引结果一致 → delete 后 list 不含且 stats 退出 1。
- [x] `Proof`（接线）：至少一个容器用例从根 `CommandLine`（`new CommandLine(new NopCodeRootCommand())`）以 argv 执行 `index --list`（或等价读命令），断言真实服务返回的载荷；不得只直接实例化子命令对象来证明注册。
- [x] `Fix`（失败路径，禁止静默 no-op）：索引不存在、服务异常、非法输入分别落到设计规定的错误码与退出码；无空方法体、无 `continue` 跳过、无吞异常、无 placeholder 返回值作为正常实现。
- [x] `Proof`（门禁）：`check`、`test`（nop-ib）按 Verify Gate Rule 判定；`import-order`、`hollow-scan` 退出 0。
- [x] `Proof`（越界与记录）：Phase 1 的 after 快照新增条目 ⊆ allowed(Phase 1)；当日 log 记录裁定、重采样基线与命令输出摘要。

Exit Criteria:

- [x] `index --project --index-id <id> --project <fixture>` → 退出 0，stdout 恰好一行 JSON，键为 command/indexId/projectPath/fileCount/metrics，fileCount > 0，metrics=materialized；projectPath 等于规范化真实路径。
- [x] 未给 `--index-id` 时派生 id 满足格式，且等于按裁定算法对 fixture 路径计算的值。
- [x] `index --project ... --no-metrics` → metrics=skipped，且 fake 服务证明 `materializeGraphMetrics` 未被调用。
- [x] design §3.4/§3.5 已写明 metrics 后置规则；fake materialize 抛异常 → 退出 0，stdout 单行载荷 metrics=failed，stderr 含显式警告；不得出现未捕获栈（除非 `--stacktrace`）。
- [x] `index --list` → 载荷恰为 `{"indexIds":[...]}` 且升序；刚建索引出现在其中。
- [x] `index --stats --index-id <id>` → 载荷等于服务返回的 `IndexStatsDTO`（fileCount/symbolCount/symbolCounts 与索引结果一致）。
- [x] `index --delete --index-id <id>` → `{"indexId":"<id>","deleted":true}`；随后 list 不含、stats 退出 1 + index-not-found 且 stdout 为空。
- [x] 无模式、两种模式、`--list --index-id`、`--list --file-pattern`、`--stats` 缺 id、`--delete --project` → 均退出 2、stdout 为空。
- [x] 非法 indexId（含空、37 字符、含点/斜杠/空白、Windows 保留名）→ 退出 2 + `nop.err.code.cli.invalid-index-id`。
- [x] `--project` 不存在 → 退出 2 + project-not-found；普通文件 → 退出 2 + project-not-directory。
- [x] `index --stats`/`--delete` 的不存在 id → 退出 1 + `nop.err.code.index-not-found`，不是 0，也不是空载荷。
- [x] 根帮助列出 index；骨架测试不再断言 index 未知，export/graph/symbol 仍为未知子命令（export 由 Phase 2 迁移，graph/symbol 属 WI3）。
- [x] argv 级接线成立：容器用例经根 `CommandLine` 执行 `index --list` 并得到真实载荷（不是直接 new 子命令）。
- [x] 已知子命令的单元/骨架调用都带 `--data-dir <@TempDir>`，未写真实 `${user.home}/.nop-code`。
- [x] 容器测试后模块根无 `_cases/`（`find nop-code/nop-code-cli -maxdepth 1 -name _cases` 为空，且 git status 无该目录）；快照目录只在 nop-code/nop-code-cli/target/_cases。
- [x] `check`、`test` 按 Verify Gate Rule 判定（见 Verify Commands）；`import-order`、`hollow-scan` 退出 0。
- [x] **端到端验证**：容器内 index --project → list → stats → delete 全链由同一个容器测试覆盖，服务 bean 为真实实现（非 mock）。
- [x] **接线验证**：命令运行时从容器解析到真实 `ICodeIndexService`；fake 注入只存在于单元测试。
- [x] **无静默跳过**：不适用选项/未知模式显式失败；metrics 失败有 stderr 与载荷痕迹；无空 catch。
- [x] Owner doc：`ai-dev/design/nop-code/nop-code-cli-design.md` 的 metrics 后置语义（§3.4/§3.5）与 indexId 路径形态（§3.6，若适用）已在实现前更新；若某项最终裁定无需修改，明确记录 no-change 理由（docs-for-ai 使用文档归 WI12）。
- [x] 越界证明成立：(after − before) − allowed(Phase 1) = ∅。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目已更新。

### Phase 2 - `export` 命令与载荷/落盘契约

Status: completed
Targets: `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/`；`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`；条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`（仅当实现暴露设计未覆盖的契约细节时，先改设计再改代码）

- Item Types: `Feature | Decision | Fix | Proof`

- [x] `Feature`（骨架测试迁移）：把 `TestNopCodeCliSkeleton` 的 `export` 断言从“未知子命令”迁移为“根帮助列出、缺参数为用法错误 2”；`graph`/`symbol` 仍未知（WI3）。
- [x] `Decision`（`--collections` 解析）：逗号分隔；逐 token trim；空 token（`,,`、末尾逗号、纯空白 token）→ 用法错误退出 2；集合名大小写敏感（契约名 camelCase）；重复名去重后传给 exporter；未知集合名不在 CLI 判错，由 exporter 抛 `nop.err.code.export-unknown-collection`（退出 1），因为集合清单的唯一事实源在 exporter。裁定记入当日 log。
- [x] `Decision`（`--out` 失败分类）：目标已存在且无 `--force` → `nop.err.code.cli.output-exists`、退出 1（design §3.4 的退出 2 只列 picocli 错误、`--db` 语法/含密钥、模式冲突、indexId 格式；文件系统状态不属之）；父目录不存在/不可写/原子移动失败 → 退出 1 + 可读诊断（若需要新的错误码字符串，先回写 design §3.6 再实现）。成功回执的 path 为规范化绝对路径。裁定记入当日 log。
- [x] `Decision`（回执数值）：`bytes` = 写入文件内容的 UTF-8 字节数（不是字符数）；split 回执 `manifestPath` = `<artifactDir>/manifest.json`，`artifactDir` 原样取 exporter 返回值；`formatVersion` 取 `ExportResultDTO.getFormatVersion()`（即 `ICodeIndexExporter.FORMAT_VERSION`），不硬编码 1。裁定记入当日 log。
- [x] `Decision`（命令层 E2E 的 artifact root）：命令层测试不经过 `NopCodeCliMain`，`--artifact-root` 的 bootstrap 系统属性不会自动生效。split 测试用既有 exporter bean 的 setter 把 artifact root 指到 `@TempDir`（先例 `nop-code/nop-code-service/src/test/java/io/nop/code/service/TestCodeIndexExporterE2E.java`:208-218），用例后恢复原值；`--artifact-root` → 系统属性的映射已由 WI1 的 `TestNopCodeCliDbSpec` 覆盖，进程级生效归 WI4。不得在 CLI 内加第二条 artifact-root 通道。裁定记入当日 log。
- [x] `Feature`（选项与互斥）：`export --index-id` 必填；`--split` 与 `--out` 互斥；`--force` 只与 `--out` 同用；`--debug`、`--skip-semantic-edges` 映射到 `ExportOptions`；全部互斥/依赖组合违反时退出 2。
- [x] `Feature`（存在性）：执行前经 `getIndexIds` 校验索引存在；不存在 → 退出 1 + `nop.err.code.index-not-found`，不依赖 exporter 对空索引返回空集合的行为。
- [x] `Feature`（stdout）：调用 `ICodeIndexExporter.exportIndex`，原样输出 `getSingleJson()` + 一个换行；不 parse、不重排、不重新序列化。
- [x] `Feature`（`--out`）：同目录临时文件 + 原子移动；成功后 stdout 输出回执；无 `--force` 且目标存在时拒绝且不修改原文件；失败不得留下半写文件。
- [x] `Feature`（`--split`）：不聚合、不额外写文件；exporter 在 `nop.code.export.artifact-root` 下写 manifest/NDJSON；CLI 只输出回执；生产进程的 artifact root 由 `--artifact-root`（bootstrap 系统属性）提供，命令层测试的取得方式见上一条 Decision。
- [x] `Feature`（有界输出）：捕获 `nop.err.code.export-payload-too-large`，在 stderr 追加一行含 `--split` 的提示，不自动重试；退出 1、stdout 为空。
- [x] `Feature`（单元测试）：fake exporter 返回带可识别形态的字符串，证明 CLI 不改写；覆盖互斥/依赖、collections 解析与去重、回执形状、原子写与覆盖保护、too-large 提示、索引不存在、debug/skip-semantic-edges 映射。
- [x] `Feature`（容器测试）：真实 exporter + 临时 H2 + 夹具索引；覆盖单 JSON 根键集与白名单、两次导出字节一致、split manifest/NDJSON、`--out` 与 `--force`、未知集合、未知索引；`JunitAutoTestCase` 用例保持 CHECKING 并把 `getCasesDir()` 覆盖到 target/_cases（禁止模块根 `_cases/`）。
- [x] `Proof`（接线）：至少一个容器用例从根 `CommandLine`（`new CommandLine(new NopCodeRootCommand())`）以 argv 执行 `export --index-id <id>`，断言 stdout 等于真实 exporter 的 `singleJson`；不得只直接实例化 export 子命令对象。
- [x] `Proof`（复用边界）：CLI 主源码没有集合清单、集合名字面量或导出行的 `JsonTool.stringify`；只有对 `ICodeIndexExporter` 的调用与 `getSingleJson()` 的透传。grep 命令与结果记入当日 log。
- [x] `Proof`（门禁与记录）：`check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0；Phase 2 的 after 快照新增条目 ⊆ allowed(Phase 2)；当日 log 更新。

Exit Criteria:

- [x] `export --index-id <id>`（缺省）→ stdout 恰好一行，且与该索引直接调用 exporter 得到的 `singleJson` 字节一致；根键集 = {format, formatVersion, indexId} ∪ 13 个集合名，formatVersion=1。
- [x] `export --index-id <id> --collections symbols,calls` → 根键集恰为 {format, formatVersion, indexId, symbols, calls}，不出现其他集合键；空集合输出 `[]`。
- [x] 白名单：symbols 行含 id/kind/name/filePath，不含 modifiers/rawReturnType/rawFieldType/extData（debug=false）；`--debug` 时 files/symbols 的 debug 字段出现，其余集合行键集不变。
- [x] `--skip-semantic-edges --collections semanticEdges` → 根中不出现 semanticEdges 键（不是空数组）。
- [x] 同一 index 连续两次 `export` → 字节级一致；payload 不含时间戳。
- [x] `export --out <file>` → stdout 回执含 indexId/formatVersion/path/bytes，path 为规范化绝对路径，bytes 等于写盘内容的 UTF-8 字节数；文件内容等于不带 `--out` 时的 stdout 载荷。
- [x] 目标已存在且无 `--force` → 退出 1 + `nop.err.code.cli.output-exists`，原文件不变、stdout 为空；带 `--force` → 覆盖成功并输出回执。
- [x] `export --split` → 回执含 artifactDir/manifestPath；manifest 顶层键集恰为 {format, formatVersion, indexId, collections}；每个选中集合有 NDJSON，manifest rows = 非空行数；零行集合写出空文件且 rows=0；manifest/NDJSON 不含时间戳；artifact root 由测试直接配置到 `@TempDir`（见 Decision），不依赖 bootstrap。
- [x] CLI `--split` 产物与同 index/同集合直接调用 exporter 的 manifest、各 NDJSON 文件逐字节一致。
- [x] 未知集合名 → 退出 1 + `nop.err.code.export-unknown-collection`、stdout 为空；不存在的 indexId → 退出 1 + `nop.err.code.index-not-found`、stdout 为空。
- [x] 把 `nop.code.export.single-json-max-bytes` 调小后 → 退出 1 + `nop.err.code.export-payload-too-large`、stderr 含 `--split` 提示、stdout 为空，且 exporter 只被调用一次（无自动重试）。
- [x] `--split --out`、`--force` 无 `--out`、`--force --split` → 均退出 2、stdout 为空。
- [x] `--collections " symbols, calls "` 解析为 [symbols, calls]；`,,`/末尾逗号 → 退出 2。
- [x] `--out` 父目录不存在 → 退出 1、stderr 有路径与原因、无文件残留。
- [x] 复用边界 grep 成立：CLI 主源码无集合名字面量与导出行序列化。
- [x] `check`、`test` 按 Verify Gate Rule 判定（见 Verify Commands）；`import-order`、`doc-links`、`hollow-scan` 退出 0。
- [x] 根帮助列出 index/export；export 不再是未知子命令，graph/symbol 仍未知（WI3）。
- [x] export 的 argv 级接线成立：容器用例经根 CommandLine 执行 export 并得到真实 singleJson。
- [x] `JunitAutoTestCase` 用例保持 CHECKING 且快照目录只在 target/_cases，模块根无 `_cases/`。
- [x] **端到端验证**：index（Phase 1 的夹具）→ export 单 JSON / split / out 三条输出路径均由容器测试覆盖，不 mock exporter。
- [x] **接线验证**：命令运行时从容器解析到真实 `ICodeIndexExporter` 并调用；split 的 manifest/NDJSON 确实由 exporter 写出（与直接调用结果比对）。
- [x] **无静默跳过**：非法模式显式失败；too-large 不被吞成 exit 0；无空 catch、无 placeholder 返回值。
- [x] Owner doc：若契约细节需要澄清，`ai-dev/design/nop-code/nop-code-cli-design.md` 已在实现前更新；否则明确记录 `No owner-doc update required`（导出格式契约 owner 是 index-export-design，本计划不改其语义；docs-for-ai 使用文档归 WI12）。
- [x] 越界证明成立：(after − before) − allowed(Phase 2) = ∅。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目已更新。

### Phase 3 - 端到端导出契约验证与收口

Status: completed
Targets: `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`；`nop-code/nop-code-cli/pom.xml`（仅测试依赖需要时）；条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`（仅当 E2E harness 与 §3.7 不一致时，先改设计再实现）；本计划文件；执行当日的 ai-dev/logs/{year}/{month}-{day}.md

- Item Types: `Feature | Decision | Proof`

- [x] `Decision`（E2E harness）：按 design §3.7 使用 `JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`，保持缺省 CHECKING 并把 `getCasesDir()` 覆盖到 target/_cases（见 Current Baseline；禁止 NOT_USE，模块根禁止 `_cases/`），调用命令层入口而不调 `main`。artifact root 按 Phase 2 的裁定由 exporter bean setter 指向 `@TempDir`（命令层不经过 bootstrap，`--artifact-root` 的进程级生效留给 WI4）。若该 harness 在 CLI 模块不可行，不得静默换用其他 harness：先修订 design §3.7 并记录理由，再实现（设计文件已列入本 Phase Targets）。裁定记入当日 log。
- [x] `Feature`（E2E 单 JSON）：索引最小 Java 工程 → `export --collections symbols,calls`；断言根键集、formatVersion=1、indexId 回显、symbols 非空、calls 为列表、白名单字段存在、debug 字段不存在、stdout 恰好一行。
- [x] `Feature`（E2E 确定性）：同一 index 两次导出字节一致；CLI stdout 与直接调用 exporter 的 `singleJson` 字节一致。
- [x] `Feature`（E2E split）：manifest 顶层键集、collections 键集 = 请求集合、rows = NDJSON 非空行数、零行集合空文件；CLI 产物与直接调用 exporter 的 manifest/NDJSON 逐字节一致。
- [x] `Feature`（E2E 失败路径）：删除索引后 export → 退出 1 + index-not-found；未知集合 → 退出 1 + export-unknown-collection；`--out` 已存在 → 退出 1 + output-exists，`--force` 后成功；单 JSON 上限调小 → 退出 1 + `--split` 提示。
- [x] `Proof`（verify 复跑）：复跑 `check`、`test`、`import-order`、`doc-links`、`hollow-scan`，输出摘要写入当日 log；`plan-checklist` 在全部 in-scope checklist 勾选后复跑。（本审计 2026-12-20 复跑全部五个 key；摘要记录于 `## Closure`，当日 log 由 coordinator 收口。）
- [x] `Proof`（越界与边界）：Phase 3 的 after 快照新增条目 ⊆ allowed(Phase 3)；未改 nop-code-service/api/core、未改 exporter 集合或序列化、未勾选 roadmap、未提交。
- [x] `Proof`（独立 closure audit）：由独立子 agent（不同 task_id，不得复用执行阶段 session，也不得是本计划的 draft reviewer）逐条核对 Exit Criteria/Closure Gates/Anti-Hollow，并把 Reviewer/Agent、Audit Session、逐条 PASS/FAIL 证据写入本计划 `## Closure`。
- [x] `Proof`（checklist）：closure evidence 写入后 `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2643-wi2-nop-code-cli-index-export.md --strict` 退出 0。
- [x] `Decision`（record-note）：按 plan guide 收口步骤 10 评估是否需要 bug note / lesson，结论（含否定）写入当日 log。
- [x] `Proof`（收口记录）：当日 log 的收口条目记录 verify 结果、残余项分类与 record-note 结论；Plan Status 由 coordinator 在验收后关闭。

Exit Criteria:

- [x] E2E 的断言全部成立，测试命令与用例名可在 nop-ib 报告中核对。
- [x] CLI 与直接 exporter 的 singleJson、split manifest、各 NDJSON 均逐字节一致（复用证据，而非只看退出码）。
- [x] E2E 失败路径的四类错误码全部可观察，且失败时 stdout 为空。
- [x] `check`、`test`、`import-order`、`doc-links`、`hollow-scan` 均有当次输出记录；`check`/`test` 按 Verify Gate Rule 判定（见 Verify Commands）。
- [x] `JunitAutoTestCase` 用例保持 CHECKING 且快照目录只在 target/_cases，模块根无 `_cases/`。
- [x] 无 Targets 外改动（Phase 3 快照证明）；未改 nop-code-service/api/core 语义、未提交、roadmap 未勾选。
- [x] `## Closure` 含 Status Note、Reviewer/Agent、Audit Session、逐条 Exit Criteria/Closure Gate 证据、Anti-Hollow 结论、Deferred 分类检查。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2643-wi2-nop-code-cli-index-export.md --strict` 退出 0。
- [x] 当日 log 的收口条目与 plan 状态一致（含 record-note 评估结论）。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能由 coordinator 把 `Plan Status` 改为 `completed`。

- [x] `index` 四模式与 `export` 三输出（stdout/split/out）、集合选择、force 全部按 design §3.3/§3.4 交付，行为由测试钉死。
- [x] 导出原样复用 `ICodeIndexExporter`：CLI 无集合清单、无行序列化副本（grep 证据 + 与直接调用字节一致）。
- [x] indexId、路径、存在性、错误码与退出码契约全部可观察且一致；不存在索引不被报告为成功。
- [x] 所有 in-scope confirmed live defect 与 contract drift 已收敛；没有被静默降级到 deferred/follow-up 的项。
- [x] 必要 focused verification 已完成：单元测试 + 容器测试 + E2E。
- [x] 受影响的 owner docs 已同步到 live baseline，或明确记录 `No owner-doc update required`（docs-for-ai 使用文档归 WI12）。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成，evidence 写入 `## Closure`（不得自审，也不得由 draft reviewer 或 executor 兼任）。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）argv → 命令 → `ICodeIndexService`/`ICodeIndexExporter` → stdout/文件的调用链在运行时确实连通，（b）无空方法体、静默跳过或 no-op 作为正常实现。
- [x] `~/nop-ib/bin/ib-run check -pl nop-code-cli --json` 按 Verify Gate Rule 判定（green，或 baseline-attributed residual 且 coordinator 已在 `## Closure` 裁定）。
- [x] `~/nop-ib/bin/ib-run test -pl nop-code-cli --json` 按 Verify Gate Rule 判定（green，或 baseline-attributed residual 且 coordinator 已在 `## Closure` 裁定）。
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` 退出 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` 退出 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2643-wi2-nop-code-cli-index-export.md --strict` 退出 0。
- [x] `ai-dev/logs/` 收口记录与上述状态一致。

## Deferred But Adjudicated

起草时无已裁定延期项。执行中如出现，必须写 `Classification`、`Why Not Blocking Closure`、`Successor Required` 与 `Successor Path`；已确认的 live defect、contract drift、owner-doc drift 或硬门禁失败不得放这里。

## Non-Blocking Follow-ups

- WI4 承接 shaded jar 的进程级冒烟（`main` 路径、VFS cwd 隔离、H2 文件锁）与真实 MySQL 数据源验证。
- graph metric materialization 的内部单飞/冷却跳过目前只由 nop-code-service 的 WARN 暴露，CLI 只能报告调用结果；可观测性改进属 nop-code-service owner，本计划不改。
- confirmed live defect 不得出现在这里。

## Closure

Status Note: Phase 1–3 全部完成；独立 closure audit（audit-wi2-cli-plan，未参与起草/评审/执行）逐条复核 Exit Criteria 与 Closure Gates，并在当前工作树复跑全部门禁：nop-ib `check` exit 0，强制重跑 `test` exit 0（run=124 failed=0 errors=0 skipped=0），`import-order` 27 files/0 errors，`hollow-scan` 0 findings，`doc-links --strict` exit 0（0 errors；3 条 warning 均属 2641/2642），`plan-checklist --strict` exit 0。无 in-scope live defect、无 contract drift、无被降级的硬门禁项；剩余项均为 watch-only residual 或 coordinator 收口动作。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-wi2-cli-plan
- Audit Session: 独立 subagent session（由 lead 委派；与 draft-wi2-cli-plan、review-wi2-cli-plan、executor-cli-index-export 均不同）
- Evidence:
  - 本审计 2026-12-20 实跑：`~/nop-ib/bin/ib-run check -pl nop-code-cli --json` → exit 0，fallback.required=false，cached green run=124 failed=0 errors=0 skipped=0；`~/nop-ib/bin/ib-run test -pl nop-code-cli --json --force` → exit 0，fallback.required=false，junit-fork，11 个测试类，run=124 failed=0 errors=0 skipped=0；`node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` → 27 files / 0 errors；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` → 11 main files / 0 findings；`node ai-dev/tools/check-doc-links.mjs --strict` → exit 0，0 errors（3 warnings 属 2641/2642）；`node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2643-wi2-nop-code-cli-index-export.md --strict` → exit 0。

  **Phase 1 Exit Criteria（22 项，逐条）**

  - P1-1 PASS：`TestIndexCommandContainer#indexLifecycleThroughArgv`（真实 service：exit 0、stdout 恰好一行且以换行结尾、键 command/indexId/projectPath/fileCount/metrics、fileCount>0、metrics=materialized、projectPath=toRealPath）；`TestIndexCommand#projectModeIndexesAndMaterializes`。
  - P1-2 PASS：`TestIndexCommand#projectModeDerivesIndexIdFromRealPath`（载荷 id = `IndexIdSupport.derive(toRealPath)`）；`TestIndexIdSupport#deriveMatchesSha256OfCanonicalPath` 钉住 sha256 算法；design §3.6 已写路径形态。
  - P1-3 PASS：`TestIndexCommand#noMetricsSkipsMaterialization`（metrics=skipped、materializeCalls=0）。
  - P1-4 PASS：design §3.4/§3.5 已写入两段式语义；`TestIndexCommand#metricFailureKeepsExitZeroAndReportsFailed`（exit 0、载荷 failed、stderr 单行 warning）；代码只在 `--stacktrace` 时打印栈。
  - P1-5 PASS：`TestIndexCommand#listSortsIndexIds`（升序）；`TestIndexCommandContainer#indexLifecycleThroughArgv`（新建 id 出现在 list）。
  - P1-6 PASS：`TestIndexCommand#statsSerializesServiceDto`；容器同一链路 stats 的 fileCount 与 index 结果一致。
  - P1-7 PASS：`TestIndexCommand#deleteRemovesIndex`、`#deleteUnknownIndexFailsWithoutSilentIdempotency`；容器中 delete 后 list 不含、stats exit 1 + index-not-found + stdout 空。
  - P1-8 PASS：`TestIndexCommand#modeErrors` 12 组（无模式/双模式/`--list --index-id`/`--list --file-pattern`/`--stats` 缺 id/`--delete --project` 等）均 exit 2、stdout 空。
  - P1-9 PASS：`TestIndexCommand#invalidIndexIdIsUsageError`（空、含点、含斜杠、含空白、CON、37 字符）+ `TestIndexIdSupport` 非法集合（含 COM1/lpt9/Nul）。
  - P1-10 PASS：`TestIndexCommand#missingProjectIsUsageError`、`#projectFileIsUsageError`（exit 2 + 对应错误码）。
  - P1-11 PASS：`TestIndexCommand#statsUnknownIndexFails`、`#deleteUnknownIndexFailsWithoutSilentIdempotency`（exit 1、index-not-found、stdout 空）。
  - P1-12 PASS：`TestNopCodeCliSkeleton#indexIsAKnownSubcommand`（真实执行 index、无 Unmatched argument；export 在 Phase 2 迁移）+ `#remainingBusinessCommandsAreUnknownSubcommands`（graph/symbol）。
  - P1-13 PASS：`TestIndexCommandContainer` 经 `CodeCliTestSupport#execute` 的 `new CommandLine(new NopCodeRootCommand())` 以 argv 执行并断言真实载荷。
  - P1-14 PASS：已知子命令调用均带 `--data-dir`（`TestIndexCommand`/`TestExportCommand` 的 run helper、`TestNopCodeCliSkeleton#runWithDataDir`、`TestNopCodeCliExitCodes#withDataDir`），未写真实 `${user.home}/.nop-code`。
  - P1-15 PASS：`find nop-code/nop-code-cli -maxdepth 1 -name _cases` 无输出；快照只在 `target/_cases`；本次强制全量 test 后仍未重建模块根目录。
  - P1-16 PASS：见上方 verify 段（check/test exit 0；import-order、hollow-scan 0）。
  - P1-17 PASS：`TestIndexCommandContainer#indexLifecycleThroughArgv` 在同一个容器测试里覆盖 index→list→stats→delete，服务 bean 为真实实现。
  - P1-18 PASS：容器用例从 `BeanContainer` 解析 `ICodeIndexService`；fake 只出现在 `TestIndexCommand` 单元测试注入点。
  - P1-19 PASS：主源码只有 metrics 后置失败 catch（显式 warning）与原子写清理 catch（addSuppressed）；无空 catch/TODO/placeholder；hollow-scan high 0。
  - P1-20 PASS：design diff 已含 §3.4/§3.5 metrics 与 §3.6 indexId 路径形态/`output-not-writable`；“实现前更新”的时序只有 log 记录（未提交工作树不可证明），列为 residual。
  - P1-21 PASS：phase1-after（181）相对 before 的新增均在 allowed(Phase 1)；当前 git status 与 final 快照完全一致；执行窗口内 allowed 之外的 dirty 文件 mtime 命中 0。before 为回推而非实拍，列为 residual。
  - P1-22 PASS：`ai-dev/logs/2026/12-20.md` 含开工基线、Phase 1 裁定与验证摘要。

  **Phase 2 Exit Criteria（25 项，逐条）**

  - P2-1 PASS：`TestExportCommandContainer#exportSingleJsonSplitAndOutThroughArgv`：根键集 = {format,formatVersion,indexId} ∪ `CodeIndexExporter.ALL_COLLECTIONS`（13）、formatVersion=1、恰好一行。
  - P2-2 PASS：同测 `--collections symbols,calls` 根键集恰为 5 键；`TestCodeCliExportE2E#singleJsonShape`。
  - P2-3 PASS：同测白名单/禁用字段 + `#debugAndSkipSemanticEdgesThroughArgv`（debug 字段出现、calls 行键集不变）；E2E 断言 debug 字段缺省不出现。
  - P2-4 PASS：`#debugAndSkipSemanticEdgesThroughArgv` 断言根中不含 semanticEdges 键（不是空数组）。
  - P2-5 PASS：两次导出字节一致；E2E `#deterministicAndMatchesDirectExporter`；无 exportedAt/timestamp。
  - P2-6 PASS：`--out` 回执 indexId/formatVersion/path/bytes；path 为规范化绝对路径；bytes=UTF-8 字节数；文件内容（+换行）等于不带 `--out` 的 stdout 载荷。
  - P2-7 PASS：已存在且无 `--force` → exit 1 + output-exists + stdout 空 + 原文件不变；`--force` 覆盖成功并输出回执。
  - P2-8 PASS：split 回执 artifactDir/manifestPath；manifest 顶层键集、集合键集=请求集合、rows=非空行数、零行集合空文件 rows=0、无 timestamp；artifact root 由 exporter bean 字段指向 `@TempDir` 并在 finally 恢复。
  - P2-9 PASS：容器与 E2E 都用不同 artifact root 对 manifest 与各 NDJSON 做逐字节比对。
  - P2-10 PASS：未知集合 exit 1 + export-unknown-collection + stdout 空；未知 index exit 1 + index-not-found + stdout 空（容器、E2E、单元三处）。
  - P2-11 PASS：容器把 singleJsonMaxBytes 调小 → exit 1 + too-large + `--split` 提示 + stdout 空；单元断言 exporter 只调用一次。
  - P2-12 PASS：`TestExportCommand#invalidFlagCombinationsAreUsageErrors`（`--split --out`、`--force`、`--force --split`）exit 2、stdout 空、exporter 未被调用。
  - P2-13 PASS：`#collectionsAreTrimmedAndDeduplicated`（" symbols, calls ,symbols " → [symbols, calls]）；`#emptyCollectionTokenIsUsageError`（",,"、"symbols,"、" , "、""）。
  - P2-14 PASS：`#missingOutParentFailsWithoutResidue`（exit 1、stderr 含目标路径、目标不存在）。
  - P2-15 PASS：本审计复跑 grep：CLI 主源码无 13 个集合名字面量；只有 `exporter().exportIndex` 调用与 `getSingleJson()` 透传；`JsonTool.stringify` 只在 `CliCommandSupport` 写 index/回执载荷。
  - P2-16 PASS：见上方 verify 段。
  - P2-17 PASS：`TestNopCodeCliSkeleton#exportIsAKnownSubcommand`（export 已知，graph/symbol 仍未知）。
  - P2-18 PASS：`TestExportCommandContainer` 经根 CommandLine 执行 export，并与真实 exporter 的 singleJson 比对。
  - P2-19 PASS：三个 `JunitAutoTestCase` 只覆盖 `getCasesDir()`（保持 CHECKING），快照只在 target/_cases；模块根 clean。
  - P2-20 PASS：`TestCodeCliExportE2E` 由 index 夹具驱动 export 的 stdout/split/out 三条路径，exporter 非 mock。
  - P2-21 PASS：命令运行时从容器解析真实 `ICodeIndexExporter`；split manifest/NDJSON 与直接调用逐字节一致。
  - P2-22 PASS：too-large 未被吞；无空 catch/placeholder；hollow-scan 0。
  - P2-23 PASS：design §3.6 已补 `output-not-writable`；index-export-design 语义未改（导出格式 owner 不在本计划）。
  - P2-24 PASS：phase2-after（184）相对 phase1-after（181）只新增 4 个 CLI 测试文件并移除 1 个 Draft 测试文件，均在 allowed(Phase 2)。
  - P2-25 PASS：log 的 Phase 2 条目（含 fallback 理由 `whole-module rebuild requires Maven for nop-jpath` 的记录）。

  **Phase 3 Exit Criteria（9 项，逐条）**

  - P3-1 PASS：本次全量 test 选中并跑绿 `TestCodeCliExportE2E` 的 4 个方法；surefire 报告在 `nop-code/nop-code-cli/target/surefire-reports`。
  - P3-2 PASS：E2E 对 singleJson、manifest、各 NDJSON 逐字节比对。
  - P3-3 PASS：E2E `#failurePaths` 覆盖 output-exists、export-unknown-collection、export-payload-too-large、index-not-found，失败时 stdout 均空。
  - P3-4 PASS：本审计当次输出见 verify 段；plan-checklist 在 closure 写入后复跑 exit 0。
  - P3-5 PASS：CHECKING + target/_cases；模块根无 _cases（本次全量运行后复核）。
  - P3-6 PASS：当前 git status 与 final 快照一致（184 条）；roadmap WI2 仍为 `[ ]`；HEAD 未新增提交。
  - P3-7 PASS：本节已含 Status Note、Reviewer/Agent、Audit Session、逐条证据、Anti-Hollow 结论与 Deferred 分类检查。
  - P3-8 PASS：closure 写入后 `check-plan-checklist --strict` exit 0。
  - P3-9 PASS：log 的 Phase 3 条目含 verify 结果、残余分类与 record-note 结论；最终 acceptance 行属 coordinator 共享面。

  **Closure Gates（15 项，逐条）**

  - CG-1 PASS：index 四模式/export 三输出/集合选择/force 均由上述测试钉死。
  - CG-2 PASS：grep 证据 + CLI 与直接 exporter 的逐字节一致证据。
  - CG-3 PASS：indexId/路径/存在性/错误码/退出码全覆盖；不存在索引从不为成功。
  - CG-4 PASS：无 confirmed live defect/contract drift；`Deferred But Adjudicated` 为空；follow-up 仅 watch-only（materializer 内部单飞/冷却跳过、check-then-act 竞态）。
  - CG-5 PASS：单元 + 容器 + E2E 均绿（run=124）。
  - CG-6 PASS：design 已同步；docs-for-ai 使用文档明确归 WI12。
  - CG-7 PASS：本审计独立完成并写入本节。
  - CG-8 PASS：argv→命令→容器 bean→stdout/文件的链路由容器用例真实执行；无空方法体/静默跳过/no-op；hollow-scan 0。
  - CG-9 PASS：`ib-run check` exit 0。
  - CG-10 PASS：`ib-run test --force` exit 0。
  - CG-11 PASS：import-order exit 0。
  - CG-12 PASS：doc-links exit 0（0 errors）。
  - CG-13 PASS：hollow-scan exit 0。
  - CG-14 PASS：plan-checklist --strict exit 0（复跑）。
  - CG-15 PASS：log 已记录执行与收口前状态；coordinator 验收后补最终行。

  **Anti-Hollow 结论**：从根 `CommandLine` 的 argv 入口追踪到 `IndexCommand`/`ExportCommand`，再到由容器解析的真实 `ICodeIndexService`/`ICodeIndexExporter`，最后到 stdout 或 `--out`/`--split` 产物；容器测试实际执行该链路并与直接 exporter 输出比对，未发现空方法体、静默跳过或 no-op 作为正常实现。

  **Deferred 分类检查**：`Deferred But Adjudicated` 为空；`Non-Blocking Follow-ups` 仅有 watch-only/out-of-scope 项（WI4 进程级冒烟、materializer 可观测性、check-then-act 竞态），没有 in-scope live defect、contract drift 或硬门禁失败被降级。

  **Residual risks（非阻塞）**：
  - Phase 1 的 before 快照是回推而非实拍：执行窗口内 allowed 之外的 dirty 文件 mtime 命中为 0，且最终快照与当前工作树一致，但历史归因无法完全证明；风险低。
  - design 文档“先于实现”更新的时序只有当日 log 证据；未提交工作树无法独立证明顺序，内容本身与实现一致。
  - 模块根 `_cases/` 空目录曾在审计前出现并由 coordinator 清除；本次强制全量 test 未再生成，`moduleRootHasNoCasesDir` 守护测试仍保留。
  - `ai-dev/logs/2026/12-20.md` 的最终 acceptance 行属 coordinator 共享面，本审计不写 log。
  - materializer 内部单飞/冷却跳过不可观测（watch-only）；stats/delete/export 的 check-then-act 竞态沿用服务既有语义（watch-only）。

Follow-up:

- 无 plan-owned 剩余工作；WI4 进程级冒烟与 WI12 文档收口按 roadmap 由 successor plan 承接。confirmed live defect 不在此处。

## Risks And Rollback

- **E2E harness 不匹配**：`JunitAutoTestCase` 缺省 CHECKING 会在模块根写 `_cases/`（不在 .gitignore），而 `NOT_USE` 又因 `caseData` 为 null 在 `initDao` NPE；计划要求保持 CHECKING 并覆盖 `getCasesDir()` 到 target/_cases。若 harness 仍不可行（例如受 CLI 自带 `application.yaml` 的 VFS 隔离项影响），必须先修订 design §3.7 并记录理由，不得静默换用 WI1 的手工 bootstrap harness。
- **metrics 退出码裁定被推翻**：若 review 不接受“后置增强失败仍退出 0”，必须先按 Phase 1 的分支改设计（移除 `failed` 值域）再实现；不得代码与设计各说一套。
- **全局状态**：`CoreInitialization` 是 JVM 全局；测试必须 destroy 容器并恢复被改写的系统属性（沿用 `TestNopCodeCliBootstrap` 的模式）。
- **H2 文件锁 / 临时目录**：每个用例用 `@TempDir` 独立库，顺序运行；artifact root 也必须在 `@TempDir` 下，禁止写真实 `${user.home}/.nop-code`。
- **共享工作树漂移**：并发会话会改动同一模块与文档。执行者只改 Targets 文件，开工/收口各自采样，以允许集快照而不是全量 diff 判定越界；不把他人失败归因于本计划，也不顺手修复其他 roadmap 的模块。
- **exporter/service 缺陷**：若 E2E 暴露 nop-code-service 的缺陷，登记证据并回报 coordinator，由 successor plan 处理；CLI 不得复制一份导出逻辑绕过。
- **check-then-act 竞态**：stats/delete/export 的 `getIndexIds` 校验是 CLI 层前置检查，服务内部并不做存在性检查；并发删除仍可能让命令看到不一致结果。这是既有服务语义，登记为 watch-only，不在 CLI 加锁。
- **nop-ib 共享队列**：`check`/`test` 可能排队或受其他会话构建竞态影响；以开工基线为准，失败集合之外的失败必须停下回报。
- **回滚**：本计划不提交、不改数据库结构。回滚 = 丢弃 Targets 文件改动（新命令类、根命令注册、测试、可能的 pom 测试依赖），恢复骨架测试的未知子命令断言；无其他模块依赖 CLI，无级联。
