---
mission: nop-analysis-capabilities
work-item: M1-WI3
verify: [check, test, import-order, doc-links, hollow-scan, plan-checklist]
---

# 2647 WI3 graph/symbol 命令面

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M1-WI3，:36）；`ai-dev/design/nop-code/nop-code-cli-design.md`（命令面、输出/退出码、复用边界、安全、测试契约的 owner，§3.3/§3.4/§3.5/§3.6/§3.7/§3.8）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2643-wi2-nop-code-cli-index-export.md`（WI2 index/export，completed，共享支持与测试约定的直接先例）；`ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md`（WI1 骨架，completed）；`ai-dev/plans/2641-wi11-resource-dependency-cli.md`（同 roadmap sibling，读写触发的先例）；`ai-dev/design/nop-code/index-export-design.md`（导出契约 owner，本计划不改）

## Purpose

把 nop-code-cli 从“index/export 可用”推进到“图与符号查询可用”：交付 `graph`（`json`/`graphml`/`mermaid`、`--community-view`、`--out`/`--force`）与 `symbol` 的七个子命令（`find`/`get`/`outline`/`source`/`refs`/`type-hierarchy`/`call-hierarchy`），严格按 `ai-dev/design/nop-code/nop-code-cli-design.md` §3.3 命令树、§3.4 输出/退出码、§3.5 复用边界与 §3.7 测试契约实现。

CLI 仍是薄适配器：`graph` 调用 `ICodeIndexService.exportGraph`（其内部复用 `GraphExporter` 与 `CodeGraphService` 的图装配/社区检测），`symbol *` 调用 `ICodeIndexService` 的既有查询方法。CLI 只拥有参数解析、枚举与范围校验、indexId 校验、stdout/stderr 路由、退出码映射；不解析源码、不建图、不检测社区、不重写 DTO、不启动 GraphQL 引擎、不直调 BizModel。

本计划只承载 roadmap M1-WI3。shaded jar 与进程级测试（WI4）、CLI 使用文档与路由收口（WI12）、index/export（WI2 已交付）、资源依赖入口（WI11）都不在本计划内。

## Current Baseline

2026-12-20 在 /Users/abc/app/nop-entropy 采样（该路径是指向 /Volumes/data2/app/nop-entropy-wt/nop-entropy-master 的 symlink；分支 master）。本节每条 file:line 都在 anchor source revision `fa2c1546db` 上复核；HEAD 随并发会话推进（修订时 `9f4aac9197`），行号漂移时以内容为准。路径相对仓库根。

- **Roadmap 状态**：WI1、WI2 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:34、:35）；WI3 为 `[ ]`（:36，M1 分组 :32），deps 只有 WI1；WI4 依赖 WI2 + WI3（:37、:93-:94）。规则要求每个 WI 由独立 plan 承载（:130），状态只住 Work Item Status（:125-:135）。
- **CLI 已有命令面**：根命令只注册 `index`/`export`/`resource-deps`（`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeRootCommand.java`:8-11），全局选项 `--db`/`--data-dir`/`--artifact-root`/`--stacktrace`（:16-30）；`graph` 与 `symbol` 尚不存在。
- **骨架测试仍钉“未知”**：`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/TestNopCodeCliSkeleton.java`:92-100 参数化断言 `graph`、`symbol` 是 `Unmatched argument`（退出 2）。本计划完成后不得再有任何“业务子命令未知”的断言。
- **进程契约已交付**：parse-first、`--db` 判别、退出码 0/1/2、stdout/stderr 路由（`.../NopCodeCliMain.java`:19-21 退出码常量、:54-94 run 流程）；`NopException` 一律映射 1、`ParameterException` 保留 2（`.../NopCodeCliExceptionHandler.java`:10-31）；诊断只进 stderr（`.../NopCodeCliDiagnostics.java`:16-37）。
- **共享命令支持**：载荷写出 `writePayload`/`writeRawLine`（`.../CliCommandSupport.java`:25-37）；用法错误构造（:39-50）；indexId 格式校验与 `getIndexIds` 存在性校验（:52-67）。`--out` 的原子写目前是 `ExportCommand` 的私有方法（`.../ExportCommand.java`:206-231），`graph --out` 需要复用同一份语义（导出行为不得改变）。
- **命令约定**：子命令从 `BeanContainer` 懒解析能力 bean，并提供包内可见 setter 供单元测试注入 fake（`ExportCommand.java`:64-96；`IndexCommand.java`:60-78；`ResourceDepsCommand.java`:44-77）。互斥/依赖在命令内抛 `ParameterException`（`ExportCommand.java`:141-148；`IndexCommand.java`:95-128）。
- **测试约定（三层）**：argv 级单元测试用 fake 注入子命令实例、不启容器（`.../CliTestSupport.java`:12-95 提供输出捕获与 fake boot runner；`.../TestExportCommand.java`:253-268 的 run/newCommandLine helper）；容器测试用 `JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`，保持缺省 CHECKING 并把 `getCasesDir()` 覆盖到 target/_cases（`.../TestExportCommandContainer.java`:38-50），经根 `CommandLine` 以 argv 执行（`.../CodeCliTestSupport.java`:28-42）；E2E 由 `index` 夹具驱动（`.../TestCodeCliExportE2E.java`:58-65 的 buildIndex；`@NopTestConfig` 与注入 :38-48；`getCasesDir` :51-55）。
- **夹具**：`CodeCliTestSupport.createJavaProject`（:44-68）写 `Hello.add(int,int)` 与 `Greeter.greet()` 调用 `hello.add(1,2)`，有 call 边但没有继承关系；层级命令的 E2E 需要另加一个带 `extends` 的夹具方法（只新增，不改既有夹具，避免动摇已绿的导出 E2E）。
- **服务能力面（已存在，不改）**：`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/ICodeIndexService.java` 的符号查询组 :70-108（`getSymbolById`:72、`findSymbolByQualifiedName`:74、`findSymbols`:76、`findSymbolsPage`:79、`showSymbolSource`:86、`findReferencedBy`:108），图组 :110-122（`exportGraph`:122），`getIndexIds`:191。实现委托：符号查询 `.../impl/CodeIndexService.java`:721-817，`getIndexIds`:867-873，`exportGraph`:1185-1188。
- **图实现（CLI 不直接依赖）**：`.../impl/CodeGraphService.java`:515-527 的 `exportGraph` 装配 `CallGraph`/`SymbolTable`、按需跑社区检测（:791-807），最后调 `nop-graph/nop-graph-core/src/main/java/io/nop/graph/algorithm/GraphExporter.java` 的 `export`（:36-64；格式分派 :54-60；mermaid 头 `graph LR` :88；GraphML 经 jgrapht :66-83；JSON 为手写文本拼接，不经 `JsonTool`）。CLI 若直接依赖 `GraphExporter` 就必须自己复制这些装配，违反 §3.5，故复用点是 `ICodeIndexService.exportGraph`。
- **返回语义（CLI 必须原样适配）**：`CodeGraphService.exportGraph` 在 `daoProvider == null` 时返回 null（:516）；`getTypeHierarchy` 对未知 qualifiedName 返回 null（:567-580）；`getCallHierarchy` 对未知 qualifiedName 仍返回带根节点的 DTO（:654-663、`buildCallHierarchy` :714+）。`CodeQueryService` 中 `getFileOutline` 文件不存在返回 null（:238-241）、`getSymbolById`/`findSymbolByQualifiedName` 查不到返回 null（:503-527）、`findSymbolsPage` 恒返回 `PageBean`（:602）、`showSymbolSource` 查不到返回 null（:669-707）、`findReferencedBy` 查不到返回空列表（:838+）。
- **载荷 DTO**：`FileOutlineDTO`、`SymbolSourceDTO`、`ReferenceDTO`、`TypeHierarchyDTO`（symbol/superTypes/subTypes）、`CallHierarchyDTO`（symbol/callers/callees）均在 `nop-code/nop-code-api/src/main/java/io/nop/code/api/dto/`；分页为 `nop-kernel/nop-api-core/src/main/java/io/nop/api/core/beans/PageBean.java`（items/total/offset/limit，另有派生 page/pageCount）。`CodeSymbolKind` 在 `nop-code/nop-code-core/src/main/java/io/nop/code/core/model/CodeSymbolKind.java`（含 CLASS/METHOD/FIELD 等）。
- **既有服务级行为参考（不能照搬为 CLI 测试）**：`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestNopCodeHierarchyQueries.java`:34-38 的 setUp 直接索引 `src/test/resources/test-project`，:50-105 断言 type-hierarchy 的 super/sub，:110+ 断言 call-hierarchy；`.../TestNopCodeSymbolBizModel.java`:56、:79、:165、:197、:257 覆盖 symbol 查询、source 与 refs。CLI 用例必须走命令层 argv，不调 `main`，也不经 GraphQL。
- **工具基线（起草时实跑）**：`check-import-order --module nop-code/nop-code-cli` → 31 files / 0 errors；`scan-hollow-implementations --module nop-code/nop-code-cli --severity high` → 12 main files / 0 findings；`check-doc-links --strict` → exit 0，0 errors、0 warnings。
- **nop-ib**：起草时 `ib-run status` 60s 未返回（已终止），可达性未确认；`check`/`test` 未在起草时运行（共享队列、耗时），由 executor 开工第一步重采样并写入当日 log。
- **工作树**：`git status --porcelain=v1` 在起草时为 145 条（含 nop-code-service、ai-dev/plans、docs-for-ai 等并发改动），数量随会话变化。任何“只改了 Target”的证明都必须用 Phase 内 before/after 允许集快照，不能靠全量 git diff 的缺席。
- **计划编号**：起草时 ai-dev/plans 递归最大四位编号为 2646；2647 在首次写入前复核为空闲。编号跨 roadmap 共享、允许同号并存（2641 已有两个文件），引用必须用完整文件名。

## Goals

- `graph` 按设计交付：三种格式（大小写不敏感，缺省 `json`）、`--community-view`、`--out`/`--force`；stdout 为文档原文（恰好一个文档 + 一个换行），`--out` 时只输出回执。
- `symbol` 七个子命令按设计交付，选项、缺省值、值域与载荷一一映射到 `ICodeIndexService` 的既有查询方法。
- 所有 indexId、枚举、数值范围与选择器在 CLI 侧按设计校验：用法错误退出 2，索引不存在退出 1，服务失败退出 1，成功（含“查不到”的 null 载荷）退出 0。
- 单一载荷文档纪律：成功 stdout 恰好一个文档 + 一个换行；诊断只进 stderr；`NopException` 错误码不参与退出码计算。
- 三层测试证明命令面：argv 单元测试（fake）、容器测试（真实服务 bean）、E2E（index 夹具 → graph/symbol 全链）。
- 子命令级 `--help`/`--version` 在 `--db` 校验与容器启动之前短路（含既有子命令），由 boot 调用计数测试钉死。
- 不修改 nop-code-service / nop-code-api / nop-code-core / nop-graph 的语义，不改 `GraphExporter`、`CodeGraphService`、`ICodeIndexService` 或任何 DTO，不扩展 nop-cli-core / nop-ib。

## Non-Goals

- maven-shade、`finalName=nop-code`、重复 `_vfs` 打包检查、shaded jar 的进程级冒烟与 `main` 路径（WI4）。
- docs-for-ai 的 CLI 使用文档、路由与锚点收口（WI12）。
- GraphQL 引擎、schema/selection/auth 层、BizModel 直调（`NopCodeIndexBizModel`/`NopCodeSymbolBizModel`）。
- 新图算法、新查询语义、新边类型、新语言适配器；`GraphExporter` 的格式/排版改进（nop-graph owner）。
- 修改 `ICodeIndexService`、`CodeGraphService`、`CodeQueryService`、`GraphExporter`、导出器或其 DTO。
- index/export 命令（WI2 已交付）与 resource-deps（WI11）。
- MySQL 真实数据库冒烟、H2 双进程文件锁、并发索引（WI4/部署方环境）。
- 修改工作树中其他会话的未提交变更、提交、勾选 roadmap。

## Scope

### In Scope

- `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/`：`graph` 命令、`symbol` 父命令与七个子命令、共享的枚举/范围校验与原子写支持。
- `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`：单元测试、容器测试、E2E、fake/夹具扩展。
- `nop-code/nop-code-cli/pom.xml`：仅当测试需要新的依赖（预计不需要）。
- `NopCodeCliMain` 的子命令级 help/version 短路修正与 design §3.2 的对应澄清：同一 CLI 适配面、design §3.2/§3.3 直接要求、改动限于本模块、已确认的契约缺口，按 plan guide 不可降级为 follow-up。
- 条件性 owner-doc 同步：若实现暴露设计未覆盖的契约细节（回执 format 取值、换行规范化、null 载荷边界、`--file` 路径同一性、枚举大小写实现点、层级方向语义差异），先改 `ai-dev/design/nop-code/nop-code-cli-design.md` 再改代码；若最终裁定无需修改，必须记录 no-change 理由。
- 执行当日的 ai-dev/logs 记录（由 executor 单点写入）。

### Out Of Scope

- nop-code-service / nop-code-api / nop-code-core / nop-graph 的任何语义、字段或算法变更。发现其缺陷时只登记证据并回报 coordinator，由 successor plan 处理，不在 CLI 内绕道重写。
- WI4/WI11/WI12 的交付物。
- 其他模块与工作树中无关的未提交变更。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `check`（主门，nop-ib） | `~/nop-ib/bin/ib-run check -pl nop-code-cli --json` | 按下方 Verify Gate Rule 判定；服务不可达先 `~/nop-ib/bin/start.sh`；`fallback.reason` 非 null 时记录并裁定是否可接受 |
| `test`（显式全模块套件，nop-ib） | `~/nop-ib/bin/ib-run test -pl nop-code-cli --json` | 按下方 Verify Gate Rule 判定 |
| `import-order` | `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` | exit 0（起草基线：31 files / 0 errors） |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0、0 errors；本计划不得新增 warning |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` | exit 0（起草基线：12 main files / 0 findings） |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2647-wi3-nop-code-cli-graph-symbol.md --strict` | 收口时 exit 0；draft 阶段未勾选项只是 warning，不是 closure 证据 |

- **构建入口规则**：AI/子 agent 的日常编译与测试一律走 nop-ib（AGENTS.md Commands；`docs-for-ai/02-core-guides/incremental-build.md`）。`./mvnw` 等价命令只在 design §3.7 中作为诊断兜底记录，不是 verify key，也不得用于宣告门禁通过。
- **Verify Gate Rule（`check`/`test` 的唯一判定；所有 Phase、Closure Gates 与报告共用）**：
  1. exit 0 = green。
  2. 非 0 时，只有同时满足 (a) 完整失败集合（用例 Class#method + 编译错误位置）⊆ 开工第一步重采样并写入当日 log 的基线、(b) 本计划新增/修改的文件没有引入新失败、(c) coordinator 在 `## Closure` 记录裁定，才是 **baseline-attributed residual**。它不是 green，报告中不得写“通过”。
  3. 其它非 0 一律 blocking：停下、回报，不扩大排除列表。
- **基线重采样（开工第一步，任何改动之前）**：运行 `check` 与 `test`，把各自的 Tests run/Failures/Errors/Skipped 与失败用例的完整 Class#method 集合写入执行当日的 ai-dev/logs/{year}/{month}-{day}.md。后续只相对这份记录判定，不沿用本计划或其他计划的旧数字。
- **新失败裁定**：先确认是否为本计划新测试的全局配置泄漏（每例恢复系统属性、单独跑新测试类、必要时临时移走新测试文件复跑）；移走后仍复现 → 记为与环境/并发相关的失败交 coordinator 裁定，不得自行扩大排除列表；移走后消失 → 视为本计划缺陷，必须在本计划内修复。
- nop-ib 报 model-stale 或依赖解析失败时，先 `~/nop-ib/bin/ib-run model refresh` 并记录，再重跑 `check`/`test`。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本计划没有 active mission JSON，不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。

## Execution

- Executor: executor-cli-graph-symbol
- Draft author: draft-wi3-plan-2
- Draft review: accepted（独立 reviewer `review-wi3-plan`；round 1：4 blocking；round 2：1 blocking；round 3：1 blocking；round 4 accepted，2026-12-20）
- Coordinator note（协调者说明）：roadmap 的 Work Item Status 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后串行负责。executor 只改各 Phase Targets 列出的文件，每日 log 单点追加，不提交、不清理无关变更、不触碰其他会话的未提交工作，也不自行把 Plan Status 改为 `completed`。WI4 以本 WI 与 WI2 为前置（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:37、:93-:94）；本 WI 完成后应尽快回报。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把后续 Phase 的测试当作当前 Phase 的验证。
>
> **共享工作树的越界证明（统一格式，镜像 `ai-dev/plans/2643-wi2-nop-code-cli-index-export.md`）**：Phase 开工前 `git status --porcelain=v1 | sort > _tmp/2647-<phase>-before.txt`，结束时同法生成 after 并 diff。定义 allowed(Phase N) = Phase N Targets（目录即其下所有文件）∪ 本 plan 文件 ∪ 执行当日的 ai-dev/logs/{year}/{month}-{day}.md；断言 (after − before) − allowed(Phase N) = ∅。before 中已有的条目（含其他会话的改动）原样保留；窗口内无法归因的新条目必须停下回报，不得清理。全量 `git diff` 的既有噪音不是本计划的判定对象。`JunitAutoTestCase` 的 `_cases/` 统一重定向到 target/_cases（已 gitignore，见 Current Baseline）；模块根出现 `_cases/` 仍属越界。nop-code-service/api/core、nop-graph、docs-for-ai 不在任何 allowed 集合内。

### Phase 1 - `graph` 命令与共享文档/写文件契约

Status: completed
Targets: `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/`；`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`；条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`（仅当下列 Decision 或 Fix 需要设计澄清时，先改设计再改代码）

- Item Types: `Feature | Decision | Fix | Proof`

- [x] `Decision`（格式枚举与大小写）：CLI 定义 `json`/`graphml`/`mermaid` 三值（大小写不敏感，缺省 `json`）；非法格式是用法错误（退出 2）且不得调用服务。传给 `exportGraph` 的格式名与 `--out` 回执中的 `format` 取值规则在设计 §3.4 记录并由测试钉死。裁定记入当日 log。
- [x] `Decision`（stdout 换行规范化）：服务返回的文档先去掉尾部换行，再写恰好一个 `\n`（§3.4“一个载荷文档 + 一个换行”）；`--out` 写原文档（不追加换行）；回执 `bytes` = 写盘内容的 UTF-8 字节数。设计 §3.4/§3.6 记录该规则。裁定记入当日 log。
- [x] `Decision`（空结果与 null）：`exportGraph` 返回 null → 抛 `IllegalStateException`（退出 1、stderr 诊断），不得把 `null` 当作文档写 stdout；空调用图（索引存在但无 call 边）是合法文档（JSON `nodes`/`edges` 为空数组，mermaid 只有 `graph LR` 头），退出 0。裁定记入当日 log。
- [x] `Decision`（复用点）：`graph` 只调用 `ICodeIndexService.exportGraph`，不直接依赖 `GraphExporter`/jgrapht/`CommunityResult`；CLI 不装配 `CallGraph`/`SymbolTable`、不跑社区检测（§3.5，理由见 Current Baseline）。裁定记入当日 log。
- [x] `Fix`（子命令 help/version 短路）：`NopCodeCliMain.run` 目前只检查根 `ParseResult` 的 help/version（`.../NopCodeCliMain.java`:62）；`graph --help` 时根为 false、子命令为 true，因此仍会执行 `BootstrapOptions.validate/apply`（创建数据目录、设置系统属性）并调用 boot runner（生产即启动容器），与 design §3.2“短路、不校验 --db、不启动容器”及 §3.3“每个子命令提供 --help/--version”不符。把判定改为解析结果链（根到最深匹配子命令）任一层请求 help/version 即短路，保留解析语法错误仍退出 2；同时让每个子命令的 `--version` 输出与根一致的版本行（versionProvider 传播，机制由 executor 裁定），design §3.2 补充该语义。回归测试覆盖 `graph` 与既有 `export`：退出 0、boot runner 调用 0、数据目录不创建、非法 `--db` 不被校验；真正的主/子命令解析错误（如 `--bad graph --help`、`graph --help --format yaml`、`graph --index-id --help`）仍退出 2（picocli 在 help 下会容忍同一命令内的未知选项，该形态不作为错误断言）。
- [x] `Feature`（共享原子写）：把 `ExportCommand` 的私有原子写（同目录临时文件 + 原子移动、覆盖保护、失败清理、`output-exists`/`output-not-writable` 错误码）提取为 CLI 内部共享支持，`ExportCommand` 委托它；export 的现有行为与测试断言不变。
- [x] `Feature`（`GraphCommand`）：`--index-id` 必填；`--format`、`--community-view`、`--out`、`--force`（只与 `--out` 同用）；校验 indexId 格式与索引存在；调用 `exportGraph(id, format, communityView)`；stdout 写规范化文档，或在 `--out` 时原子写文件并输出回执（indexId/format/path/bytes）。
- [x] `Feature`（单元测试，不启容器）：fake `ICodeIndexService` 注入子命令实例，覆盖格式缺省/大小写/非法、community-view 转发、`--force` 无 `--out` 的用法错误、换行规范化（0/1/2 个尾部换行）、`--out` 回执（含 `format` 取值）与文件内容、已存在无 force、父目录缺失/不可写、目标为已存在目录且 `--force`、服务返回 null、服务抛 `NopException`、未知索引、非法 indexId、空调用图、`--help`/`--version` 的 boot 调用计数与数据目录不创建。
- [x] `Feature`（容器测试）：`JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`（保持缺省 CHECKING；`getCasesDir()` 覆盖到 target/_cases；模块根不得出现 `_cases/`）；索引最小 Java 夹具后经根 `CommandLine` 以 argv 执行三格式与 community-view；非 community-view 的 JSON/Mermaid/GraphML 与直接调用 `ICodeIndexService.exportGraph(...)` 逐字节比对，community-view 只断言结构不变量（合法 JSON、node id 以 `comm_` 开头、edge 端点都在已输出社区 id 集合中、有社区时 nodes 非空、每个社区节点 size > 0），不做等值比较——Leiden 使用 `new Random()`（`nop-graph/nop-graph-core/src/main/java/io/nop/graph/algorithm/LeidenDetector.java`:125），且 design §3.5 没有字节级确定性承诺。另加一个无 call 边的索引，断言 JSON 的 `nodes`/`edges` 均为空数组、mermaid 只有 `graph LR` 头、graphml 仍是合法空图文档且退出 0。
- [x] `Feature`（骨架测试迁移）：`TestNopCodeCliSkeleton` 中 `graph` 从“未知子命令”迁移为“根帮助列出、缺参数为用法错误 2、stderr 含 `--index-id` 且不含 `Unmatched argument`”；`symbol` 本 Phase 仍断言未知（Phase 2 迁移）。
- [x] `Proof`（接线）：容器用例必须从根 `CommandLine` 以 argv 执行 `graph`，并断言真实服务/`GraphExporter` 产出的格式形状（JSON 可解析、mermaid 以 `graph LR` 开头、graphml 含 `<graphml`）；不得只直接实例化子命令对象。
- [x] `Proof`（复用边界 grep）：CLI 主源码不含 `GraphExporter`、`jgrapht`、`LeidenDetector`、`CallGraph`、`SymbolTable`、`CommunityResult`、`IGraphQLEngine`、`NopCodeIndexBizModel`、`NopCodeSymbolBizModel` 的引用；grep 命令与结果记入当日 log。
- [x] `Proof`（门禁与记录）：`check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0；Phase 1 的 after 快照新增条目 ⊆ allowed(Phase 1)；当日 log 更新。

Exit Criteria:

- [x] `graph --index-id <id>` → 退出 0，stdout 恰好一个文档 + 一个换行；JSON 解析后顶层键集恰为 `{nodes, edges}`，夹具的 edges 非空，node id 都是该索引中的符号 id。无 call 边的索引 → 退出 0、JSON `nodes`/`edges` 均为 `[]`、mermaid 只有 `graph LR` 头、graphml 含 `<graphml` 且不含 `<node id=`。
- [x] `--format mermaid` → 以 `graph LR` 开头且含 `-->`；`--format graphml` → 含 `<graphml` 与 `<node id=`；`--format JSON`/`Mermaid`/`GRAPHML` 等大小写变体与对应小写结果一致；缺省为 `json`；fake 收到的格式名是 GraphExporter 的规范大写名（`JSON`/`GRAPHML`/`MERMAID`）。
- [x] `--format yaml` → 退出 2、stdout 为空、fake 服务未被调用。
- [x] `--community-view` 转发 true；有社区时 JSON 的 node id 均以 `comm_` 开头、每条 edge 的 source/target 都在已输出社区 id 集合中、nodes 非空、每个社区节点 size > 0；mermaid/graphml 只断言退出 0 且文本含 `comm_`；节点数 <2 的图在 community-view 下仍退出 0（空社区数组，不抛异常）。不与第二次 exportGraph 调用做等值比较（Leiden 随机化，见上）。
- [x] `graph --out <file>` → 退出 0；文件内容与服务返回文档逐字节一致（不追加换行）；回执键集 `{indexId, format, path, bytes}`；path 为规范化绝对路径；bytes = 文件 UTF-8 字节数 = 文件大小；stdout 恰好一行。回执 `format` 是规范化后的单一取值（缺省 `json`；`--format GRAPHML` 时为 `graphml`），不随输入大小写变化。
- [x] 目标文件已存在且无 `--force` → 退出 1、stdout 为空、stderr 含 `nop.err.code.cli.output-exists`、原文件不变；带 `--force` → 覆盖成功并输出回执。
- [x] `--force` 无 `--out` → 退出 2、stdout 为空、`exportGraph` 未被调用；`--out` 父目录不存在或不可写（POSIX 权限，若平台支持）→ 退出 1、stderr 含 `nop.err.code.cli.output-not-writable` 与目标路径、无半写文件残留；目标路径是已存在目录且带 `--force`（原子移动失败路径）→ 退出 1 + `output-not-writable`、无半写文件残留。
- [x] 未知 indexId → 退出 1、stdout 为空、stderr 含 `nop.err.code.index-not-found`、`exportGraph` 未被调用（存在性检查经 `getIndexIds`）；非法 indexId（含点/斜杠/空白/超长/保留名）→ 退出 2、stderr 含 `nop.err.code.cli.invalid-index-id`。
- [x] 服务返回 null → 退出 1、stdout 为空、stderr 有单行诊断；服务抛 `NopException` → 退出 1、错误码进 stderr、stdout 为空；两者都不出现未捕获栈（除非 `--stacktrace`）。
- [x] 共享原子写提取后，`TestExportCommand`、`TestExportCommandContainer`、`TestCodeCliExportE2E` 的既有断言不改仍全绿（export 行为未变）。
- [x] 骨架测试：根帮助列出 graph；`graph` 缺参数为 2 且非 `Unmatched argument`；`symbol` 仍为未知（Phase 2 迁移）。
- [x] `graph --help`/`graph --version`/`export --help`/`export --version`（带 `--data-dir <@TempDir>/data`）→ 退出 0、boot runner 调用 0 次、数据目录未被创建、不要求 `--index-id`；`--help` stdout 含 `Usage:`，`--version` stdout 含 `nop-code`；`--db jdbc:postgresql://host/db graph --help` → 退出 0（非法 `--db` 不被校验）；`graph --help --format yaml`（非法枚举）与 `graph --index-id --help`（选项缺值）→ 退出 2（help 不掩盖真正的解析错误；picocli 对同命令的未知选项在 help 下会容忍，故不用该形态）。
- [x] 复用边界 grep 成立（见执行项），且容器测试证明非 community-view 的三种格式输出等于直接调用 `exportGraph` 的文档（去掉尾部换行后，逐字节）；community-view 只满足结构不变量（见上），不比等值。
- [x] 容器测试只重定向 `_cases` 到 target/_cases，模块根无 `_cases/`（`find nop-code/nop-code-cli -maxdepth 1 -name _cases` 为空）。
- [x] `check`、`test` 按 Verify Gate Rule 判定（见 Verify Commands）；`import-order`、`doc-links`、`hollow-scan` 退出 0。
- [x] **端到端验证**：容器内 `index --project` 夹具 → `graph` 三格式 + community-view 全链由同一个容器测试覆盖，服务 bean 为真实实现（非 mock）。
- [x] **接线验证**：argv → `GraphCommand` → 容器解析的真实 `ICodeIndexService` → `exportGraph` → `GraphExporter` 文档 → stdout/文件；fake 注入只存在于单元测试。
- [x] **无静默跳过**：非法格式/非法范围显式失败；null 文档显式失败而不是输出 `null`；无空方法体、无 `continue` 跳过、无吞异常、无 placeholder 返回值。
- [x] Owner doc：需要澄清的契约细节已先写入 `ai-dev/design/nop-code/nop-code-cli-design.md`；若某项裁定无需修改，明确记录 no-change 理由（docs-for-ai 使用文档归 WI12）。
- [x] 越界证明成立：(after − before) − allowed(Phase 1) = ∅。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目已更新。

### Phase 2 - `symbol` 查询子命令（find/get/outline/source/refs）

Status: completed
Targets: `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/`；`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`；条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`（仅当下列 Decision 需要设计澄清时）

- Item Types: `Feature | Decision | Proof`

- [x] `Decision`（载荷原样）：`symbol *` 的 stdout 是服务返回值的直接 JSON 序列化（DTO/`PageBean`/列表），CLI 不增删字段、不重排、不包装信封；服务返回 null 时输出 `null` + 换行并退出 0；空列表输出 `[]`；`find` 恒为 `PageBean`（即使无命中）。设计 §3.4 的“查不到时 null”只适用于服务实际返回 null 的方法。裁定记入当日 log。
- [x] `Decision`（`--file` 同一性）：`symbol outline --file` 的值是索引内已存的文件路径原文（与 export `files[].filePath` 相同），CLI 不做绝对化、不按当前目录解析、不做前缀匹配；查不到 → null 载荷、退出 0。裁定记入当日 log。
- [x] `Decision`（`--kind` 的两个含义）：`symbol find --kind` 是 `CodeSymbolKind` 枚举（逗号分隔、可重复、大小写不敏感、去重，非法值退出 2；未给出时传 null，由服务表示“全部”）；`symbol refs --kind` 是不透明的 usage kind 字符串（原样传给 `findReferencedBy` 做等值过滤，不做枚举校验，空值退出 2）。裁定记入当日 log。
- [x] `Decision`（数值范围）：`--offset` 必须 ≥0，`--limit` 必须 >0；CLI 在调用服务前以用法错误（2）拒绝越界值，不依赖服务兜底（`--max-depth` 的范围归 Phase 3）。裁定记入当日 log。
- [x] `Feature`（`SymbolCommand` 父命令）：注册 find/get/outline/source/refs 子命令；无子命令时与根命令一致地报用法错误（2），不是 `Unmatched argument`；每个子命令都有必填 `--index-id` 并复用 `CliCommandSupport` 的格式/存在性校验。
- [x] `Feature`（`symbol find`）：`--query`、`--kind`、`--package`、`--offset`（缺省 0）、`--limit`（缺省 20）→ `findSymbolsPage`；载荷为 `PageBean<CodeSymbol>` JSON。
- [x] `Feature`（`symbol get`）：`--id` XOR `--qualified-name`（恰好一个，否则 2）→ `getSymbolById` / `findSymbolByQualifiedName`；查不到输出 `null`。
- [x] `Feature`（`symbol outline`）：`--file` 必填 → `getFileOutline`；查不到输出 `null`。
- [x] `Feature`（`symbol source`）：`--qualified-name` 必填、`--no-body` flag → `showSymbolSource(id, qn, !noBody)`；查不到输出 `null`。
- [x] `Feature`（`symbol refs`）：`--qualified-name` 必填、`--kind`、`--limit`（缺省 50）→ `findReferencedBy`；载荷为列表 JSON。
- [x] `Feature`（单元测试，不启容器）：fake `ICodeIndexService` 注入子命令实例；覆盖每个子命令的缺省转发、显式选项转发、必填缺失、非法 indexId、未知索引（存在性检查经 `getIndexIds`，查询方法不被调用）、服务异常、null/空列表载荷、`get` 选择器互斥与缺失、`find` 的 kind 缺省为 null 与解析（逗号/重复/大小写/去重/非法）、offset/limit 越界、`refs` 的 kind（含空值拒绝）与 limit 转发、`outline` 缺 `--file`、每个子命令的 `--help`/`--version`（boot 调用 0、数据目录不创建）。
- [x] `Feature`（容器测试）：`JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`、`getCasesDir()` → target/_cases；索引最小 Java 夹具后经根 `CommandLine` 以 argv 执行五个子命令，并把每个载荷与直接调用 `ICodeIndexService` 的序列化结果比对（不是只看退出码）；对没有 ORDER BY 的服务查询，比较前排序：find 的 items 按 id，refs 列表按 (filePath, line, column, kind)（或作为多重集比较），不依赖返回顺序。
- [x] `Feature`（骨架测试迁移）：`TestNopCodeCliSkeleton` 中 `symbol` 从“未知子命令”迁移为“根帮助列出、无子命令为用法错误 2、stderr 不含 `Unmatched argument`”；删除已无对象的“剩余业务子命令未知”参数化断言。
- [x] `Proof`（接线）：容器用例经根 `CommandLine` 以 argv 执行，至少一个用例断言真实服务返回的 `PageBean.items` 非空且 `total` 与直接调用一致；不得只直接 `new` 子命令。
- [x] `Proof`（复用边界 grep）：CLI 主源码不含 `NopCodeSymbolBizModel`、`IGraphQLEngine`、`GraphQL`、`CodeQueryService`、`CodeIndexService` 实现类的引用；只调用 `ICodeIndexService`。grep 命令与结果记入当日 log。
- [x] `Proof`（门禁与记录）：`check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0；Phase 2 的 after 快照新增条目 ⊆ allowed(Phase 2)；当日 log 更新。

Exit Criteria:

- [x] `symbol find --index-id <id>` → 退出 0，载荷为 `PageBean` JSON，含 items/total/offset/limit（派生 page/pageCount 允许出现）；缺省 offset=0、limit=20、kind=null 由 fake 断言转发；`--query`/`--package` 原样转发。
- [x] `--kind class,method --kind FIELD` → 传给服务的是 `[CLASS, METHOD, FIELD]`（去重、大小写不敏感、顺序按出现）；`--kind nope` → 退出 2、stdout 为空、查询方法未被调用。
- [x] `--offset -1`、`--limit 0`、`--limit -1` → 退出 2、stdout 为空；非数字值 → 退出 2。
- [x] `symbol get --id <id>` 与 `symbol get --qualified-name <qn>` 各自返回服务 DTO 的 JSON；两者同时给出或都缺失 → 退出 2、查询方法未被调用。
- [x] `symbol get`/`outline`/`source` 查不到（服务返回 null）→ stdout 恰为 `null\n`、退出 0、stderr 为空（无错误行）。
- [x] `symbol outline --file <已存路径>` → 返回 `FileOutlineDTO` JSON 且与直接服务调用序列化一致；`--file` 缺失 → 退出 2；未知路径 → `null` 退出 0。
- [x] `symbol source --qualified-name <qn>` 的 sourceCode 非空；加 `--no-body` 后 sourceCode 为 null（键缺失或显式 null 均视为 null）；两者都与直接服务调用一致。
- [x] `symbol refs --qualified-name <qn>` → 列表 JSON；无引用时恰为 `[]`；`--kind`/`--limit` 转发；缺省 limit=50；`--kind ""` → 退出 2；非法 limit → 退出 2。
- [x] 每个 symbol 子命令：缺 `--index-id` → 退出 2；非法 indexId → 退出 2 + `nop.err.code.cli.invalid-index-id`；未知索引 → 退出 1 + `nop.err.code.index-not-found` 且 stdout 为空（`getIndexIds` 被调用、查询方法未被调用）；服务抛 `NopException` → 退出 1、错误码进 stderr、stdout 为空。
- [x] `symbol`（无子命令）→ 退出 2、stdout 为空、stderr 不含 `Unmatched argument`。
- [x] stdout 纪律：成功路径恰好一个文档 + 一个换行；`null` 也是一个文档；诊断只进 stderr。
- [x] 骨架测试：根帮助列出 symbol；不再存在断言 graph/symbol 未知的测试。
- [x] 容器测试中五个子命令的载荷分别等于直接调用对应 `ICodeIndexService` 方法的序列化结果（find 比对按 id 排序后的 items 与 total/offset/limit；refs 按 (filePath, line, column, kind) 排序或作为多重集比较；get/source/outline 是单值 DTO，比对完整 JSON）。
- [x] `symbol` 与五个子命令的 `--help`/`--version` → 退出 0（单元测试中 boot runner 调用 0 次、数据目录不创建）；`--help` stdout 非空。
- [x] `check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0。
- [x] **端到端验证**：容器内 index 夹具 → find/get/outline/source/refs 全链由容器测试覆盖，服务 bean 为真实实现（非 mock）。
- [x] **接线验证**：argv → `SymbolCommand` 子命令 → 容器解析的真实 `ICodeIndexService` → 查询结果 → stdout；fake 只存在于单元测试。
- [x] **无静默跳过**：越界数值、非法枚举、缺选择器都显式失败；null/空列表按契约区分；无空方法体/吞异常/placeholder。
- [x] Owner doc：需要澄清的细节已先写入设计；否则记录 `No owner-doc update required` 及理由。
- [x] 越界证明成立：(after − before) − allowed(Phase 2) = ∅。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目已更新。

### Phase 3 - `symbol` 层级子命令（type-hierarchy / call-hierarchy）

Status: completed
Targets: `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/`；`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`（含 `CodeCliTestSupport` 的新增夹具方法）；条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`（仅当层级方向/未知符号语义需要设计澄清时）

- Item Types: `Feature | Decision | Proof`

- [x] `Decision`（方向枚举与规范化）：`type-hierarchy --direction super|sub|both`（缺省 both）、`call-hierarchy --direction incoming|outgoing|both`（缺省 both），大小写不敏感；服务按小写字符串比较，CLI 必须传规范化小写值，非法值退出 2。设计 §3.3 记录。裁定记入当日 log。
- [x] `Decision`（max-depth）：`type-hierarchy` 缺省 5、`call-hierarchy` 缺省 3；必须 >0（否则 2）；CLI 原样传给服务，服务内部的 50 上限钳制属服务语义，CLI 不复制。裁定记入当日 log。
- [x] `Decision`（未知 qualifiedName 的不对称语义）：`getTypeHierarchy` 返回 null，`getCallHierarchy` 返回空根节点（见 Current Baseline）。CLI 不添加自己的符号存在性判定、不强行统一；输出原样，两者都退出 0。设计 §3.4 记录该差异或记录 no-change 理由。裁定记入当日 log。
- [x] `Feature`（`symbol type-hierarchy`）：`--index-id`、`--qualified-name` 必填，`--direction`、`--max-depth` → `getTypeHierarchy`。
- [x] `Feature`（`symbol call-hierarchy`）：`--index-id`、`--qualified-name` 必填，`--direction`、`--max-depth` → `getCallHierarchy`。
- [x] `Feature`（单元测试）：fake 断言缺省与显式 direction 的规范化小写转发、max-depth 转发、非法方向/深度（2）、未知索引（1）、服务异常（1）、null 与空根节点的不同载荷、两个子命令的 `--help`/`--version`。
- [x] `Feature`（容器测试）：索引带继承与调用关系的 Java 夹具（`CodeCliTestSupport` 新增方法，不改既有夹具），经 argv 执行两个子命令；与直接服务调用比对，并断言 superTypes 含 `Base`、outgoing 的 callees 含被调方法、incoming 的 callers 含调用方。
- [x] `Proof`（接线）：容器用例从根 `CommandLine` 以 argv 执行并命中真实 `CodeGraphService` 的层级遍历（载荷含实际的 superTypes/callees，不是空壳）。
- [x] `Proof`（门禁与记录）：`check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0；Phase 3 的 after 快照新增条目 ⊆ allowed(Phase 3)；当日 log 更新。

Exit Criteria:

- [x] `symbol type-hierarchy --index-id <id> --qualified-name <qn>` 缺省 direction=both、max-depth=5（fake 断言）；`SUPER`/`Sub`/`BOTH` 与小写结果一致，fake 收到的是小写。
- [x] `symbol call-hierarchy` 缺省 direction=both、max-depth=3；`INCOMING`/`Outgoing` 大小写不敏感；非法值 → 退出 2、stdout 为空、查询方法未被调用。
- [x] `--max-depth 0`/负数 → 退出 2；非数字 → 退出 2（两个层级子命令都覆盖）。
- [x] type-hierarchy 对已存在派生类：载荷 `symbol.qualifiedName` 等于请求值；`--direction super` 的 superTypes 非空且至少一项 `symbol.name` 为 `Base`；`--direction sub` 从 Base 出发时 subTypes 含 `Derived`（若分析器解析了该边）；both 同时含 superTypes 与 subTypes 键。
- [x] call-hierarchy：从调用方方法出发 `--direction outgoing` 的 callees 含被调方法；从被调方法出发 `--direction incoming` 的 callers 含调用方；both 两个键都出现。
- [x] 未知 qualifiedName：type-hierarchy → stdout 恰为 `null\n`、退出 0；call-hierarchy → 退出 0 且载荷等于直接服务调用结果（当前为空 children 的根节点），CLI 不额外判错。
- [x] 未知 indexId → 退出 1 + `nop.err.code.index-not-found`、stdout 为空；非法 indexId → 退出 2；服务异常 → 退出 1。
- [x] 容器测试断言的是真实服务的返回（非 mock），并与直接调用 `getTypeHierarchy`/`getCallHierarchy` 的序列化结果一致；层级 children 列表按 qualifiedName 排序（或集合）比较，不依赖返回顺序。
- [x] 两个层级子命令的 `--help`/`--version` → 退出 0（单元测试中 boot runner 调用 0 次、数据目录不创建）；`--help` stdout 非空。
- [x] `check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0。
- [x] **端到端验证**：容器内 index 夹具 → 两个层级子命令全链由容器测试覆盖。
- [x] **接线验证**：argv → 子命令 → 真实 `ICodeIndexService` → `CodeGraphService` 层级遍历 → stdout。
- [x] **无静默跳过**：非法方向/深度显式失败；未知符号按上述已裁定语义输出；无空方法体/吞异常/placeholder。
- [x] Owner doc：层级语义差异已在设计中记录，或记录 no-change 理由。
- [x] 越界证明成立：(after − before) − allowed(Phase 3) = ∅。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目已更新。

### Phase 4 - 端到端契约验证与收口

Status: completed
Targets: `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`；本计划文件；条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`（仅当 E2E 暴露设计与实现不一致时）；执行当日的 ai-dev/logs/{year}/{month}-{day}.md

- Item Types: `Feature | Decision | Proof`

- [x] `Feature`（聚合 E2E）：新增 `TestCodeCliGraphSymbolE2E`（`JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`、`getCasesDir()` → target/_cases），用一次 `index` 夹具贯穿 `graph`（三格式 + community-view）与 `symbol` 全部七个子命令，断言非 community-view 的命令层输出与服务层直接结果一致、community-view 的结构不变量、格式形状正确、失败路径的退出码/错误码/空 stdout；无 ORDER BY 的查询排序后比较（find 按 id；refs 按 filePath/line/column/kind；层级 children 按 qualifiedName）。
- [x] `Feature`（夹具）：复用 Phase 3 在 `CodeCliTestSupport` 新增的继承工程夹具方法（不重复新增）；不改 `createJavaProject` 的既有内容（避免动摇已绿导出 E2E 的快照/断言）。
- [x] `Decision`（record-note）：按 plan guide 收口步骤 10 分别评估 bug note 与 lesson，结论（含否定）写入当日 log。裁定记入当日 log。
- [x] `Proof`（verify 复跑）：复跑 `check`、`test`、`import-order`、`doc-links`、`hollow-scan`，输出摘要写入当日 log。
- [x] `Proof`（plan-checklist）：Closure evidence 写入后运行 `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2647-wi3-nop-code-cli-graph-symbol.md --strict`，退出 0。
- [x] `Proof`（越界与边界）：Phase 4 的 after 快照新增条目 ⊆ allowed(Phase 4)；未改 nop-code-service/api/core、nop-graph、exporter；未勾选 roadmap、未提交。
- [x] `Proof`（独立 closure audit）：由独立子 agent（不同 task_id，不得复用执行阶段 session，也不得是本计划的 draft reviewer）逐条核对 Exit Criteria/Closure Gates/Anti-Hollow，并把 Reviewer/Agent、Audit Session、逐条 PASS/FAIL 证据写入本计划 `## Closure`。
- [x] `Proof`（收口记录）：当日 log 的收口条目记录 verify 结果、残余项分类与 record-note 结论；Plan Status 由 coordinator 在验收后关闭。

Exit Criteria:

- [x] `TestCodeCliGraphSymbolE2E` 覆盖 graph 三格式 + community-view 与 symbol 的 find/get/outline/source/refs/type-hierarchy/call-hierarchy，每个子命令至少一次成功路径；E2E 断言可在 nop-ib 报告中按用例名核对。
- [x] E2E 至少覆盖一个“查不到”路径（null 或空根节点）与一个错误路径（未知 index / 非法参数 / 服务错误），失败时 stdout 为空（“查不到”除外，它按契约有载荷）。
- [x] `nop-code --help` 列出 `graph` 与 `symbol`；`symbol --help` 列出七个 children（根帮助不要求列出嵌套子命令）；没有任何测试断言它们是未知子命令。
- [x] `check`、`test`、`import-order`、`doc-links`、`hollow-scan` 均有当次输出记录；`check`/`test` 按 Verify Gate Rule 判定。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2647-wi3-nop-code-cli-graph-symbol.md --strict` 退出 0（在独立 closure audit 的 evidence 写入之后）。
- [x] `## Closure` 含 Status Note、Reviewer/Agent、Audit Session、逐条 Exit Criteria/Closure Gate 证据、Anti-Hollow 结论、Deferred 分类检查。
- [x] 无 Targets 外改动（Phase 4 快照证明）；未改 nop-code-service/api/core、nop-graph；未提交；roadmap WI3 未勾选。
- [x] `JunitAutoTestCase` 用例保持 CHECKING 且快照目录只在 target/_cases，模块根无 `_cases/`。
- [x] 当日 log 的收口条目与 plan 状态一致（含 record-note 评估结论）。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能由 coordinator 把 `Plan Status` 改为 `completed`。

- [x] `graph` 的三格式、community-view、`--out`/`--force` 与 `symbol` 七个子命令全部按 design §3.3/§3.4/§3.5 交付，行为由测试钉死。
- [x] 子命令级 `--help`/`--version` 在 `--db` 校验与容器启动之前短路（boot 调用计数为 0、数据目录不创建），并已覆盖既有子命令回归。
- [x] 能力原样复用：`graph` 只经 `ICodeIndexService.exportGraph`，`symbol *` 只经 `ICodeIndexService` 查询方法；CLI 无图装配、无社区检测、无查询重写（grep 证据 + 非 community-view 输出与直接服务调用逐字节一致；community-view 只做结构不变量）。
- [x] 不启动 GraphQL 引擎、不直调 BizModel（grep 证据 + 命令层测试路径）。
- [x] indexId、枚举、数值范围、选择器、错误码与退出码契约全部可观察且一致；未知索引不被报告为成功。
- [x] 所有 in-scope confirmed live defect 与 contract drift 已收敛；没有被静默降级到 deferred/follow-up 的项。
- [x] 必要 focused verification 已完成：单元测试 + 容器测试 + E2E。
- [x] 受影响的 owner docs 已同步到 live baseline，或明确记录 `No owner-doc update required`（docs-for-ai 使用文档归 WI12）。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成，evidence 写入 `## Closure`（不得自审，也不得由 draft reviewer 或 executor 兼任）。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）argv → 命令 → `ICodeIndexService` → `GraphExporter`/查询实现 → stdout/文件的调用链在运行时确实连通，（b）无空方法体、静默跳过或 no-op 作为正常实现。
- [x] `~/nop-ib/bin/ib-run check -pl nop-code-cli --json` 按 Verify Gate Rule 判定（green，或 baseline-attributed residual 且 coordinator 已在 `## Closure` 裁定）。
- [x] `~/nop-ib/bin/ib-run test -pl nop-code-cli --json` 按 Verify Gate Rule 判定（green，或 baseline-attributed residual 且 coordinator 已在 `## Closure` 裁定）。
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` 退出 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` 退出 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` 退出 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2647-wi3-nop-code-cli-graph-symbol.md --strict` 退出 0。
- [x] `ai-dev/logs/` 收口记录与上述状态一致。

## Deferred But Adjudicated

起草时无已裁定延期项。执行中如出现，必须写 `Classification`、`Why Not Blocking Closure`、`Successor Required` 与 `Successor Path`；已确认的 live defect、contract drift、owner-doc drift 或硬门禁失败不得放这里。

## Non-Blocking Follow-ups

- WI4 承接 shaded jar、`_vfs` 重复打包检查、进程级冒烟（`main` 路径、H2 文件锁）与真实 MySQL 数据源验证。
- `GraphExporter` 的 JSON 是手写文本拼接而非 `JsonTool` 序列化；CLI 按契约原样输出、不改写不美化。稳定 JSON 序列化属 nop-graph owner 的改进项。
- `getTypeHierarchy` 与 `getCallHierarchy` 对未知 qualifiedName 的返回语义不一致（前者 null，后者空根节点）；CLI 只原样输出，统一语义属 nop-code-service owner。
- `exportGraph` 的社区检测在大图或节点数 <2 时会跳过 Leiden 并返回空社区结果（WARN 后继续）；CLI 无法区分，可观测性改进属 nop-code-service owner。
- `getIndexIds` 前置存在性检查是 check-then-act 竞态；沿用既有服务语义，CLI 不加锁。
- confirmed live defect 不得出现在这里。

## Risks And Rollback

- **枚举大小写不敏感的实现点**：picocli 的 `setCaseInsensitiveEnumValuesAllowed(true)` 是 `CommandLine` 级设置，生产入口与测试 helper 各自构造 `CommandLine`；若只在其中一处设置，测试会与生产行为分叉。计划要求以行为测试钉死（大小写变体），实现机制（设置或 converter）由 executor 裁定并记录。
- **换行规范化被误读为改写**：stdout 规范化只处理尾部换行，文档正文不得改动；`--out` 文件保持原文档。测试用带 0/1/2 个尾部换行的 fake 文档区分三种情况。
- **空图/空社区**：`GraphExporter` 对空图输出空数组、对空社区输出空节点，CLI 必须原样输出而不是报错或补造内容；容器测试包含空调用图与 community-view 两个边界。
- **null 载荷语义**：`symbol *` 允许 null，`graph` 不允许；测试分开钉死，避免把 `null\n` 当成 graph 的合法文档。
- **层级夹具解析程度**：Java 分析器可能只存简单名；E2E 对 superTypes 以 `symbol.name` 断言 `Base`，不断言全限定名，避免把分析器解析程度当成 CLI 契约。
- **全局状态**：`CoreInitialization` 是 JVM 全局；测试必须 destroy 容器并恢复被改写的系统属性（沿用现有 `JunitAutoTestCase`/bootstrap 模式）。
- **H2 文件锁 / 临时目录**：每个用例用 `@TempDir` 独立库，顺序运行；`--out` 也必须在 `@TempDir` 下，禁止写真实 `${user.home}/.nop-code`。
- **共享工作树漂移**：并发会话会改动同一模块与文档。执行者只改 Targets 文件，开工/收口各自采样，以允许集快照而不是全量 diff 判定越界；不把他人失败归因于本计划。
- **服务缺陷**：若容器/E2E 暴露 nop-code-service 或 nop-graph 的缺陷，登记证据并回报 coordinator，由 successor plan 处理；CLI 不得复制图装配或查询逻辑绕过。
- **nop-ib 共享队列**：`check`/`test` 可能排队或受其他会话构建竞态影响；以开工基线为准，失败集合之外的失败必须停下回报。
- **回滚**：本计划不提交、不改数据库结构。回滚 = 丢弃 Targets 文件改动（graph/symbol 命令类、共享支持、测试、夹具，以及 `NopCodeCliMain` 的 help/version 短路改动与 design §3.2 的对应澄清），恢复骨架测试的未知子命令断言；若后续裁定该 Fix 独立保留，必须单独记录并保留其回归测试，不能只回滚一半。无其他模块依赖 CLI，无级联。

## Closure

Status Note: Closed by an independent closure audit (fresh subagent that did not draft, review or execute the plan) after all four phases landed. Every Exit Criterion and Closure Gate was re-checked against live code, tests and docs; the module gates are green: forced `nop-ib check -pl nop-code-cli` job-mxv73wn0-105 exit 0 (`junit-fork`, 240 run / 0 failed / 0 errors / 0 skipped, `fallback.reason=null`), import-order 48 files / 0 errors, hollow-scan 0 findings over 22 main files, doc-links --strict 0 errors and `check-plan-checklist --strict` exit 0. The roadmap WI3 checkbox, the daily-log closure line and the commit remain coordinator-owned shared surfaces.
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-wi3-plan (independent subagent; distinct from draft-wi3-plan-2, review-wi3-plan and executor-cli-graph-symbol)
- Audit Session: c60c2dd7-2c3e-4e7c-aa9b-c174ceb02346
- Evidence:
  - Phase 1 Exit Criteria: PASS.
    - P1-1 stdout is exactly one document plus one newline; JSON top-level keys are exactly `{nodes, edges}`, fixture edges non-empty, node ids are symbol ids; empty graph gives `[]`/`[]`, mermaid only `graph LR`, empty GraphML: `TestGraphCommand.stdoutKeepsExactlyOneTrailingNewline`, `TestGraphCommandContainer.graphFormatsThroughArgvMatchDirectExport`, `emptyCallGraphIsAValidDocumentThroughArgv`.
    - P1-2 mermaid starts with `graph LR` and contains `-->`, GraphML contains `<graphml` and `<node id=`; case variants forward the canonical upper-case name; default is JSON: `TestGraphCommand.formatIsCaseInsensitiveAndForwardedUppercase`, `defaultsAreJsonAndNoCommunityView`, container format shapes.
    - P1-3 `--format yaml` exits 2 with empty stdout and zero service calls: `invalidFormatIsUsageErrorWithoutServiceCall`.
    - P1-4 `--community-view` forwarded true; JSON node ids start with `comm_`, every edge endpoint is an emitted community id, nodes non-empty, size > 0; mermaid/graphml contain `comm_`; a 0-node graph still exits 0: `communityViewIsForwarded`, `TestGraphCommandContainer.communityViewThroughArgvKeepsStructure`, `emptyCallGraphIsAValidDocumentThroughArgv`.
    - P1-5 `--out` file equals the service document byte-for-byte (no appended newline); receipt keys `{indexId, format, path, bytes}`; path is the normalized absolute path; bytes equals the UTF-8 size and the file size; exactly one stdout line; receipt format normalized to lower case: `outWritesDocumentVerbatimAndPrintsReceipt`, `outReceiptFormatIsNormalizedToLowercase`.
    - P1-6 an existing target without `--force` exits 1 with empty stdout, `nop.err.code.cli.output-exists` and an unchanged file; with `--force` it is overwritten: `existingOutIsRefusedWithoutForce`, `forceOverwritesExistingOut`.
    - P1-7 `--force` without `--out` exits 2 with no service call; a missing or unwritable parent exits 1 with `output-not-writable`, the target path and no residue; an existing directory target with `--force` exits 1 with no residue: `forceWithoutOutIsUsageErrorWithoutServiceCall`, `missingOutParentFailsWithoutResidue`, `unwritableOutParentFailsWithoutResidue`, `outTargetIsAnExistingDirectoryWithForceFailsWithoutResidue`.
    - P1-8 an unknown index exits 1 with `nop.err.code.index-not-found` and no `exportGraph` call; an invalid id exits 2 with `invalid-index-id`: `unknownIndexFailsBeforeExport`, `invalidIndexIdIsUsageError`, plus `TestIndexIdSupport` for dot/slash/space/overlong/reserved names.
    - P1-9 a null document exits 1 with empty stdout and a one-line diagnostic; a `NopException` exits 1 with its code on stderr: `nullDocumentIsAnExecutionFailureNotAWrittenPayload`, `serviceFailureMapsToOneWithErrorCodeOnStderr`.
    - P1-10 after extracting the shared atomic write, `TestExportCommand`, `TestExportCommandContainer` and `TestCodeCliExportE2E` are unmodified (no diff) and green in job-mxv73wn0-105.
    - P1-11 root help lists graph; `graph` without arguments exits 2 without `Unmatched argument`; the symbol assertion was migrated in Phase 2: `TestNopCodeCliSkeleton.graphIsAKnownSubcommand`, `symbolIsAKnownSubcommand`.
    - P1-12 `graph`/`export` `--help`/`--version` exit 0 with 0 boot calls and no data directory; an invalid `--db` is not validated; real parse errors still exit 2: `TestNopCodeCliHelpShortCircuit.subcommandHelpAndVersionShortCircuitToo`, `subcommandHelpWinsOverInvalidDb`, `realParseErrorsAreNotMaskedByHelp`, `TestGraphCommand.helpShortCircuitsBeforeBootstrapAndBoot`, `versionShortCircuitsBeforeBootstrapAndBoot`.
    - P1-13 main-source grep has no `GraphExporter|jgrapht|LeidenDetector|CallGraph|SymbolTable|CommunityResult|IGraphQLEngine|NopCodeIndexBizModel|NopCodeSymbolBizModel` (only `ICodeIndexService` references); container non-community output equals the direct `exportGraph` document: `TestGraphCommandContainer.graphFormatsThroughArgvMatchDirectExport`.
    - P1-14 every container/E2E class overrides `getCasesDir()` to `target/_cases`; `moduleRootHasNoCasesDir` exists in each container class; `find nop-code/nop-code-cli -maxdepth 1 -name _cases` is empty.
    - P1-15 nop-ib check job-mxv73wn0-105 exit 0 (forced real run, 240/0/0/0); test job-mxv73wn0-103 exit 0 (cached 240/0/0/0); import-order 48 files / 0 errors; doc-links 0 errors; hollow-scan 0 findings.
    - P1-16 an index fixture then argv graph in three formats plus community view against the real service bean: `TestGraphCommandContainer`.
    - P1-17 the wiring is argv -> `GraphCommand` -> container `ICodeIndexService` -> `exportGraph` -> `GraphExporter` -> stdout/file; the fake exists only in unit tests (containers use `@Inject ICodeIndexService`).
    - P1-18 no silent skip: a null document fails explicitly, invalid formats/ranges fail explicitly, and the main source has no empty body, TODO/FIXME or swallowed catch (grep); the only `continue` is the legitimate `--db` credential-scan loop in `BootstrapOptions`.
    - P1-19 owner doc updated: design §3.2/§3.3/§3.4/§3.6; no-change adjudications are recorded in `ai-dev/logs/2026/12-20.md`.
    - P1-20 `_tmp/2647-p1-new.txt` has 14 entries, all under the CLI main/test trees or the design file, i.e. within allowed(Phase 1).
    - P1-21 the daily log Phase 1 entry exists and matches the recorded job ids.
  - Phase 2 Exit Criteria: PASS.
    - P2-1 find payload is `PageBean` JSON with items/total/offset/limit; defaults offset 0, limit 20, kind null; query/package forwarded unchanged: `TestSymbolCommand.findDefaultsAreForwarded`, `findExplicitOptionsAreForwarded`, `TestSymbolCommandContainer.symbolQueriesThroughArgvMatchDirectService`.
    - P2-2 `--kind class,method --kind FIELD` forwards `[CLASS, METHOD, FIELD]` (deduplicated, case-insensitive, first-seen order); `--kind nope` exits 2 with empty stdout and no query: `findExplicitOptionsAreForwarded`, `findKindsAreCaseInsensitiveAndDeduplicatedInOrder`, `findInvalidKindIsUsageErrorWithoutQuery`.
    - P2-3 `--offset -1`, `--limit 0`, `--limit -1` and `--limit abc` exit 2 with empty stdout: `findInvalidRangesAreUsageErrors`.
    - P2-4 get by id or by qualified name returns the service DTO; both or neither exit 2 with no query: `getByIdForwardsId`, `getByQualifiedNameForwardsName`, `getRequiresExactlyOneSelector`, plus the container test.
    - P2-5 get/outline/source misses print exactly `null\n`, exit 0 and leave stderr empty: `missingResultIsANullDocumentWithExitZero`.
    - P2-6 outline passes the stored path unchanged; a missing `--file` exits 2; an unknown path returns `null` with exit 0: `outlineForwardsStoredFileTextUnchanged`, `outlineMissingFileIsUsageError`, plus the container test.
    - P2-7 source `sourceCode` is non-empty; `--no-body` yields null; both equal the direct service call: `sourceIncludesBodyByDefault`, `sourceNoBodyFlagAsksForSignatureOnly`, plus the container test.
    - P2-8 refs returns a list, `[]` when empty, forwards kind/limit, defaults limit 50, rejects empty kind with exit 2 and an invalid limit with exit 2: `refsDefaultsAreForwarded`, `refsKindAndLimitAreForwarded`, `refsEmptyResultIsAnEmptyListDocument`, `refsEmptyKindIsUsageError`, `refsInvalidLimitIsUsageError`.
    - P2-9 each subcommand: missing index-id exits 2; invalid indexId exits 2 with its code; unknown index exits 1 with its code and empty stdout; service failure exits 1: `TestSymbolCommandContainer.symbolErrorPathsThroughArgv`, `TestSymbolCommand.unknownIndexFailsBeforeQuery`, `invalidIndexIdIsUsageError`, `serviceExceptionMapsToOne`.
    - P2-10 `symbol` alone exits 2 with empty stdout and no `Unmatched argument`: `symbolWithoutSubcommandIsUsageError`.
    - P2-11 stdout discipline holds: one document plus one newline on success (`null` counts as one document), diagnostics only on stderr, asserted across `TestSymbolCommand`.
    - P2-12 root help lists symbol and no test asserts it is unknown (`grep 'Unmatched argument'` only finds assertFalse plus the test-only `smoke` command): `TestNopCodeCliSkeleton.symbolIsAKnownSubcommand`.
    - P2-13 the five subcommands equal the direct `ICodeIndexService` serialization (find items sorted by id plus total/offset/limit; refs sorted by filePath/line/column/kind; get/source/outline full JSON): `TestSymbolCommandContainer.symbolQueriesThroughArgvMatchDirectService`.
    - P2-14 symbol and the five children `--help`/`--version` exit 0 with 0 boot calls, no data directory and non-empty help: `helpAndVersionOfEverySymbolCommandShortCircuit`.
    - P2-15 nop-ib check job-mxv73wn0-95 exit 0 (real, 214/0/0/0); test job-mxv73wn0-96 exit 0 (real, 214/0/0/0); import-order, doc-links and hollow-scan exit 0.
    - P2-16 one index fixture drives find/get/outline/source/refs through the real service in the container and E2E tests.
    - P2-17 wiring is argv -> `SymbolCommand` child -> real `ICodeIndexService` -> query -> stdout; the fake exists only in unit tests.
    - P2-18 no silent skip: out-of-range numbers, invalid enums and missing selectors fail explicitly; null and `[]` are distinguished; no empty body, swallowed exception or placeholder.
    - P2-19 owner doc updated: design §3.3/§3.4 for payload, `--file` identity, `--kind` meanings and numeric ranges.
    - P2-20 `_tmp/2647-p2-new.txt` has 9 entries, all CLI main/test, i.e. within allowed(Phase 2).
    - P2-21 the daily log Phase 2 entry exists.
  - Phase 3 Exit Criteria: PASS.
    - P3-1 type-hierarchy defaults are both/5; SUPER/Sub/BOTH are normalized to lower case: `typeHierarchyDefaultsAreBothAndFive`, `typeHierarchyDirectionIsNormalizedToLowercase`.
    - P3-2 call-hierarchy defaults are both/3; the direction is case-insensitive; an invalid value exits 2 with empty stdout and no query: `callHierarchyDefaultsAreBothAndThree`, `callHierarchyDirectionIsNormalizedToLowercase`, `callHierarchyInvalidDirectionIsUsageError`.
    - P3-3 `--max-depth 0`, negative and non-numeric values exit 2 for both commands: `typeHierarchyInvalidMaxDepthIsUsageError`, `callHierarchyInvalidMaxDepthIsUsageError`.
    - P3-4 for the derived class the payload symbol qualified name equals the request, `--direction super` has non-empty superTypes containing `Base`, `--direction sub` from Base contains `Derived` when the analyzer resolved the edge, and both directions set both keys: `TestHierarchyCommandsContainer.typeAndCallHierarchyThroughArgvMatchDirectService`.
    - P3-5 outgoing callees contain `derived`, incoming callers contain `caller`, both keys appear for both: the same container test.
    - P3-6 unknown qualified name: type-hierarchy prints exactly `null\n` and exits 0; call-hierarchy exits 0 with the direct service payload (empty root children) and no extra CLI error: the container test, `TestHierarchyCommands.typeHierarchyNullPayloadIsANullDocument`, `emptyRootNodePayloadIsStillAnObjectDocument`.
    - P3-7 unknown index exits 1 with its code and empty stdout and no query; service failure exits 1: `unknownIndexFailsBeforeBothQueries`, `serviceFailureMapsToOneForBothQueries`. Illegal index-id goes through the shared `AbstractSymbolCommand` path proven by `TestSymbolCommand.invalidIndexIdIsUsageError` (residual: no hierarchy-specific invalid-id case; see Residual Risks).
    - P3-8 the container test compares against direct service calls after canonical child sorting by qualified name: `canonical()` in `TestHierarchyCommandsContainer`.
    - P3-9 both hierarchy commands `--help`/`--version` exit 0 with 0 boot calls, no data directory and non-empty help: `helpAndVersionOfHierarchyCommandsShortCircuit`.
    - P3-10 nop-ib check job-mxv73wn0-97 exit 0 (real, 239/0/0/0); test job-mxv73wn0-98 exit 0 (cached 239/0/0/0); the three scripts exit 0.
    - P3-11 an index fixture drives both hierarchy subcommands through the real service: `TestHierarchyCommandsContainer` and `TestCodeCliGraphSymbolE2E`.
    - P3-12 wiring is argv -> subcommand -> real `ICodeIndexService` -> `CodeGraphService` traversal -> stdout (payload carries real superTypes/callees/callers).
    - P3-13 no silent skip: invalid direction/depth fail explicitly, unknown symbols follow the adjudicated semantics, no empty body, swallowed exception or placeholder.
    - P3-14 owner doc updated: design §3.3 (directions, max-depth) and §3.4 (unknown-symbol asymmetry).
    - P3-15 `_tmp/2647-p3-new.txt` has 4 entries, all CLI main/test, i.e. within allowed(Phase 3).
    - P3-16 the daily log Phase 3 entry exists.
  - Phase 4 Exit Criteria: PASS.
    - P4-1 `TestCodeCliGraphSymbolE2E.graphAndSymbolEndToEndThroughOneIndex` covers graph in three formats plus community view and all seven symbol subcommands with at least one success path each; the class is selected and green in forced job-mxv73wn0-105.
    - P4-2 the E2E covers a not-found path (`get` with an unknown qualified name prints `null\n`, exit 0) and error paths (unknown index: exit 1, code, empty stdout; `--format yaml`: exit 2, empty stdout).
    - P4-3 root help lists graph and symbol; symbol help lists all seven children; no test asserts either is unknown (grep).
    - P4-4 check/test/import-order/doc-links/hollow-scan were re-run for this audit and judged by the Verify Gate Rule (green, no baseline residual).
    - P4-5 `check-plan-checklist --strict` exits 0 on the closed plan (all items checked, Closure evidence present); it is re-run as the last step of this audit.
    - P4-6 this Closure section contains the Status Note, Reviewer/Agent, Audit Session, per-Exit-Criterion and per-Gate evidence, the Anti-Hollow conclusion and the Deferred classification check.
    - P4-7 the Phase 4 snapshot adds only the E2E test (within allowed(Phase 4)); no nop-code-service/api/core, nop-graph or exporter change appears in any phase snapshot; nothing was committed; roadmap WI3 is still `[ ]` (`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:36).
    - P4-8 every `JunitAutoTestCase` keeps CHECKING and overrides `getCasesDir()` to `target/_cases`; the module root has no `_cases/`.
    - P4-9 the daily log 2647 entry records verify results, residual classification and the record-note conclusion; the final closure line is coordinator-owned (shared surface) and was not edited by this audit.
  - Closure Gates: all PASS.
    - G1 graph (three formats, community view, `--out`/`--force`) and the seven symbol subcommands are delivered per design §3.3/§3.4/§3.5 and pinned by unit, container and E2E tests.
    - G2 subcommand help/version short-circuit before `--db` validation and boot (0 boot calls, no data directory), with the existing export regression: `TestNopCodeCliHelpShortCircuit`.
    - G3 capability reuse only through `ICodeIndexService.exportGraph`/query methods; main-source grep has no GraphExporter/jgrapht/CallGraph/SymbolTable/CommunityResult; non-community output is byte-identical to direct service calls; community view is structural only.
    - G4 no GraphQL engine and no BizModel: grep finds no `IGraphQLEngine|GraphQL|NopCodeIndexBizModel|NopCodeSymbolBizModel`, and all tests run through the argv command layer.
    - G5 indexId, enums, numeric ranges, selectors, error codes and exit codes are observable and consistent; an unknown index is exit 1 and never a success payload.
    - G6 no in-scope confirmed live defect or contract drift remains; `## Deferred But Adjudicated` is empty and the Non-Blocking Follow-ups hold only WI4 packaging and service-owner items.
    - G7 focused verification is complete (unit + container + E2E) and forced job-mxv73wn0-105 is green.
    - G8 owner docs are synced: design §3.2/§3.3/§3.4/§3.6 updated; docs-for-ai usage docs are deferred to WI12 by design.
    - G9 this closure audit is by an independent fresh subagent and its evidence is written here.
    - G10 Anti-Hollow check (below) PASS.
    - G11 `ib-run check -pl nop-code-cli --json` exit 0: job-mxv73wn0-105 (forced, `junit-fork`, 240/0/0/0), no fallback and no baseline residual.
    - G12 `ib-run test -pl nop-code-cli --json` exit 0: job-mxv73wn0-103 (cached 240/0/0/0) plus the forced check run that re-executed the same suite.
    - G13 `check-import-order --module nop-code/nop-code-cli` exit 0 (48 files / 0 errors).
    - G14 `check-doc-links --strict` exit 0 (5144 files, 0 errors, 0 warnings).
    - G15 `scan-hollow-implementations --module nop-code/nop-code-cli --severity high` exit 0 (22 main files / 0 findings).
    - G16 `check-plan-checklist --strict` exit 0 after this evidence (last audit step).
    - G17 the daily log entry is consistent with the execution record; its final closure line is coordinator-owned.
  - Anti-Hollow Check: PASS. (a) Runtime connectivity: the container/E2E tests build the real root `CommandLine` and run argv against the container-resolved `ICodeIndexService` (real `CodeIndexService`/`CodeGraphService`/`GraphExporter`), then compare with direct service calls; graph documents are byte-identical for JSON/Mermaid/GraphML, community view keeps structural invariants, and hierarchy payloads carry real superTypes/callees/callers. Forced job-mxv73wn0-105 selected all 20 test classes and ran 240 tests green, including `TestGraphCommandContainer`, `TestSymbolCommandContainer`, `TestHierarchyCommandsContainer` and `TestCodeCliGraphSymbolE2E`. (b) No empty method body, silent skip or no-op as normal implementation: main-source grep finds no `{}` body, no TODO/FIXME and no swallowed catch; the only `continue` is the credential-scan loop in `BootstrapOptions.resolveDataSource`; `scan-hollow-implementations --severity high` reports 0 findings.
  - Deferred classification check: PASS. `## Deferred But Adjudicated` is empty; the Non-Blocking Follow-ups are WI4 packaging plus four nop-code-service/nop-graph owner items (GraphExporter JSON serialization, hierarchy asymmetry, community-detection observability, getIndexIds race). No in-scope live defect or contract drift was downgraded. The analyzer field-scoped call-edge limitation is recorded in the log as out-of-scope evidence, not as a CLI defect.

Follow-up:

- No remaining plan-owned work. The roadmap WI3 checkbox, the daily-log closure line and the commit are coordinator-owned shared surfaces.
