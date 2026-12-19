---
mission: nop-analysis-capabilities
work-item: M5-WI11
verify: [check, test, import-order, doc-links, hollow-scan, plan-checklist]
---

# 2641 WI11 资源依赖索引的生产入口（CLI 子命令）

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M5-WI11，L56）；`ai-dev/design/nop-code/nop-code-cli-design.md`（本计划 Phase 1 修订的 owner doc）；`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`（资源依赖索引内容、边类型、图与查询语义的 owner）；`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md`（§5 S5-01–S5-08 入口盘点）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md`（CLI 骨架，completed）；`ai-dev/plans/2633-wi10-nop-code-export-contract.md`（`resourceDependencies` 导出契约，completed）；`ai-dev/plans/2610-wi1-resource-dependency-index.md`（底层索引服务，completed）；`ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`（越界证明的 before/after 快照格式范本，completed）；WI2 的后续计划（index/export 命令面，尚未建立；本计划 Phase 2 的硬前置）。

## Purpose

把已经存在、但只有测试调用方的全量资源依赖构建接到 nop-code-cli 的生产入口。先修订 CLI 的 owner design 并经独立审查，再按设计交付一个**独立子命令**：命令是写触发（构建并持久化 `NopResourceDependency` 边），不是只读查询；它调用 `IResourceDependencyIndexService`，而不是给 `index` 增加第五种模式，因此“四模式恰好一种”的既有规则保持不变。

底层索引的内容抽取、边类型、图模型与跨层查询语义不在本计划内：owner design 是 deep-nop-analysis-design，本计划只做生产入口接线，并与 `ai-dev/backlog/deep-analysis-roadmap.md` 协调边界。

本计划只交付 roadmap M5-WI11。WI2 的 index/export 命令面不在本计划内，Phase 2 以 WI2 完成为开工前置；shaded jar 与进程级冒烟（WI4）、CLI 使用文档与路由收口（WI12）也不在本计划内。

## Current Baseline

2026-12-19 在本 worktree 核对（路径相对仓库根；行号对当前 revision 有效，并发会话改动会让行号漂移，执行时以内容为准）。

- **Roadmap 状态**：WI0 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:30）；WI2 为 `[ ]`（:35，M1 分组）；WI11 为 `[ ]`（:56，M5 分组 :53）。WI11 原文要求先修订 CLI 设计的全部受影响章节、经独立审查后才实现，并明确“不是 index 的第五种模式”“命令是写触发”“底层语义不变”。roadmap 的规则也固定了入口形态：改形态须先改 roadmap 与 owner design（:134）。
- **CLI 已交付面**：`nop-code-cli` 已在 `nop-code/pom.xml`:34 登记（16 个子模块）。进程契约、全局选项、退出码映射与容器启动已由 WI1 交付（`ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md` 为 completed）。`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeRootCommand.java`:8-34 目前只有全局选项，没有注册任何业务子命令（`addSubcommand` 零命中）；`nop-code/nop-code-cli/src/test/java/io/nop/code/cli/TestNopCodeCliSkeleton.java`:45-53 断言 `index`/`export`/`graph`/`symbol` 仍是未知子命令。因此 index/export 命令面（WI2）尚未落地，本计划的实现阶段依赖它。
- **CLI 设计当前状态**：`ai-dev/design/nop-code/nop-code-cli-design.md` §一.2（:13）把能力来源限定为 `ICodeIndexService`、`ICodeIndexExporter` 与 `GraphExporter`；§3.3 命令契约表（:112-135）没有资源依赖子命令，且 `index` 行（:118）与规则（:132）规定“四种模式恰好一种”；§3.4（:137-161）没有该命令的载荷与退出码；§3.5（:163-167）没有该服务的复用映射；§3.7（:178-204）没有该命令的测试层级；§3.8（:206-208）没有对应非目标。设计是规范性文档，修订必须保持当前时态、不写 plan/WI 编号与变更历史（`ai-dev/design/00-design-writing-guide.md`）。
- **服务已存在**：`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/IResourceDependencyIndexService.java`:19 定义全量 `indexResourceDependencies(indexId, vfsPath)`，:27 定义增量 `rebuildEdgesForChangedPaths`；实现 `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/ResourceDependencyIndexService.java`:137（全量）与 :150（增量）。全量方法先清除该 index 旧边（:140-141），再遍历加载并落边（:326、:454），最后按 DB 全量 resolved 边重算并回写图指纹（:459-464）。ioc bean 已注册：`nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml`:43-44。
- **全量构建没有生产调用点**：全仓 main 源只有接口声明与实现；`indexResourceDependencies` 的其余调用都在 `src/test`（盘点 S5-03，`ai-dev/analysis/2026-12/2026-12-19-analysis-surfaces-inventory.md`:76；本次复核为 22 处，数量随并发会话变化）。没有 BizModel action、CLI 子命令或启动钩子调用它。增量重建已接入增量索引：`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeIndexService.java`:169（注入）、:1383-1398（增量分支，:1394 调用）。
- **资源根来源的现有材料**（Phase 1 必须逐项裁定，不能只凭“没有 accessor”下结论）：
  - `ICodeIndexService` 没有按 indexId 读取根路径的方法；`IndexStatsDTO` 只有 indexId/fileCount/symbolCount/symbolCounts。
  - `NopCodeIndex.rootPath` 在实现内部被持久化（`CodeIndexService.java`:1431、:1440、:1743）。
  - CRUD 输出 bean `NopCodeIndexOutputBean.getRootPath()` 存在（`nop-code/nop-code-api/src/main/java/io/nop/code/api/beans/NopCodeIndexOutputBean.java`:49），但只能经 CRUD BizModel 取得；CLI 设计 §3.5（:166）禁止为能力直接调用 BizModel。
  - `ResourceDependencyIndexService.normalizeVfsPath(String)` 是 public static（`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/ResourceDependencyIndexService.java`:273），可把物理目录/file URI 归一为 `file:` 路径；它是实现类静态方法，不是稳定服务接口。
  - 结论：显式 `--project`、新增只读访问器、或其他方案都可选；设计必须给出裁定、理由与被拒方案。若裁定新增访问器，该改动必须列入本计划 Phase 2 的 Targets（`nop-code-service` 的加性只读方法与测试），不能落在计划外。
- **零资源/零边的破坏性路径（必须由设计裁定防护）**：全量方法先删除该 index 的全部旧边（:140-141）；没有任何 resolved 边时指纹写为 `null`（:459-465）。因此对空目录、只有 Java 源码的目录、或模型全部加载失败的输入，命令可能先清空既有图、再“成功”返回 0 边，形成静默数据损失。CLI 侧必须定义拒绝/守卫语义（例如开工前要求索引非空、零边结果按失败退出、或显式 `--force` 才接受），并有测试，不能把 0 边当成功。
- **既有查询与导出面**：资源依赖查询由 `nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/NopCodeResourceGraphBizModel.java` 提供（`getResourceDeps`:64、`getReverseResourceDeps`:75、`getDeltaOverrides`:86）；导出集合含 `resourceDependencies`（`nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`:67、:241）。查询面已有 rpc 形态测试：`nop-code/nop-code-service/src/test/java/io/nop/code/service/TestResourceGraphQueries.java`（plan 2612 completed，`@NopTestConfig(enableActionAuth=FALSE)` + `IGraphQLEngine.newRpcContext`）。这两面是只读输出面，不是生产入口（盘点 S5-07，:80）。
- **测试夹具现状**：`nop-code-cli` 没有 `src/test/resources`（只存在 main resources 与 test java 树）；服务测试夹具 `nop-code/nop-code-service/src/test/resources/resdep-models` 不在 CLI 的 classpath 上。资源依赖服务只遍历 `ResourceComponentManager` 注册的 XDSL 模型 suffix 与模型适配器支持的 fileType（`ResourceDependencyIndexService.java`:209-218），不遍历 Java 源码；因此“最小 Java 工程”作为夹具会得到 0 条边与 `null` 指纹，不能证明落库。CLI 的 E2E 必须自带 XDSL 夹具。
- **Owner 边界**：deep-analysis-roadmap 的 WI1–WI3 已 `[x]`（`ai-dev/backlog/deep-analysis-roadmap.md`:32-34）；owner design 为 draft 状态（`ai-dev/design/nop-deep-analysis/deep-nop-analysis-design.md`:3），其 Roadmap 引用 `ai-dev/backlog/deep-analysis-roadmap.md`:4（路径已核实存在），§3.2 定义实体（:65-86）、§4.1 定义资源依赖索引流程（:111-136）。本计划不改该设计，也不改其 roadmap。
- **工具基线（起草时实跑）**：`node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` → 14 个 Java 文件、0 errors；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` → 7 个 main 源文件、0 findings；`node ai-dev/tools/check-doc-links.mjs --strict` → exit 0、0 errors；warning 只来自其他并发计划（起草时 1 个，修订时 4 个，例如 `ai-dev/plans/2636-wi3-touch-ledger.md`:121），本计划贡献 0 条。
- **计划编号**：起草时 `ai-dev/plans/` 的四位最大编号为 2640（`2640-wi18-expr-literal-heuristic-edges.md`），2641 在首次写入前复核为空闲；修订期间并发会话已另建 `2641-wi16-external-analysis-store-import.md` 与 `2642-wi17-evidence-blob-anchor.md`。编号跨 roadmap 共享、可同号并存是仓库既有惯例（同 2620 先例），文件名 slug 才是 WI 身份，引用必须用完整文件名。
- **工作树**：`git status --porcelain` 显示大量并发会话改动（含 `ai-dev/plans/` 下多个未提交计划），数量随会话变化，不引用具体计数。任何“只改了 Target”的证明都不能靠全量 `git diff` 的缺席，必须用 Phase 内的 before/after 允许集快照。

## Goals

- `nop-code-cli-design.md` 的全部受影响章节完成修订并独立审查通过：新子命令是独立命令，调用 `IResourceDependencyIndexService`，明确“不是 index 的第五种模式”（四模式规则原义保留），明确写触发语义与副作用，定义载荷/退出码、复用边界、测试契约与非目标。
- 设计裁定资源根来源与零边破坏性路径的守卫语义，并给出理由与被拒方案；若需要新访问器，它被列入本计划的 Target。
- 设计修订**先于**实现落地：Phase 1 的审查结论为 0 Blocker / 0 Major 后，Phase 2 才能开工。
- 子命令按设计实现并注册，运行时经容器取得真实服务并触发全量构建；成功后 stdout 恰好一个载荷文档，失败按设计给出退出码与 stderr 诊断。
- 测试覆盖单元层与端到端层：E2E 用 CLI 自带的 XDSL 夹具在临时 H2 库上断言边真实落库、重复执行不产生重复边、图指纹被回写，并且证明服务在运行时确实被调用（不是类型存在或 mock）；零边输入不得静默成功。
- 不新增边类型、提取器、分析语言、图算法或查询语义；`NopResourceDependency` 模型与 `ResourceDependencyIndexService` 内部语义不被本计划改写。

## Non-Goals

- 不实现 WI2 的 index/export 命令面，不实现 WI3 的 graph/symbol 命令面，不实现 WI4 的 shaded jar 与进程级冒烟。
- 不新增或修改资源依赖的边类型字典、提取器、Delta 归属规则、图模型、指纹算法或 GraphQL 查询语义（deep-nop-analysis-design 的 owner 范围）。
- 不在 CLI 测试中重测 GraphQL 查询面：它是未改动的 owner 范围，rpc 形态测试已由 `TestResourceGraphQueries` 拥有；在 CLI 模块重建 GraphQL 引擎与授权配置属于重复验证。跨面读回只走导出面 `ICodeIndexExporter`。
- 不提供资源依赖的只读查询命令，不暴露增量重建命令（增量已由 `CodeIndexService` 接线）。
- 不修改 `nop-cli-core`、`nop-ib` 或 `nop-code` 之外的模块。
- 不写 `docs-for-ai/` 使用文档或路由（WI12），不勾选 roadmap 状态，不提交，不归档计划。
- 不把“接口存在”“命令能打印 JSON”当作完成；没有落库证据的实现不算完成。

## Scope

### In Scope

- `ai-dev/design/nop-code/nop-code-cli-design.md`：§一.2、§3.3、§3.4、§3.5、§3.7、§3.8 的修订，以及对其余章节的逐节影响裁定。
- `nop-code/nop-code-cli`：新子命令实现（命令类、根命令注册、帮助文本）、测试依赖、XDSL 测试夹具与测试。
- 仅当 Phase 1 设计裁定需要只读访问器时：`nop-code/nop-code-service` 的加性只读方法与实现/测试（最小改动；不得改变索引内容、边类型、图或查询语义），并在 Phase 2 Targets 显式列出。
- `ai-dev/logs/` 当日条目的执行与收口记录（由 executor 单点写入）。

### Out Of Scope

- `IResourceDependencyIndexService`、`ResourceDependencyIndexService`、`NopResourceDependency` 实体/字典/导出/查询面的语义变更。
- `ai-dev/design/nop-deep-analysis/` 与 `ai-dev/backlog/deep-analysis-roadmap.md` 的任何修改。
- roadmap 的 `Work Item Status` 勾选与 Current Baseline 表格（coordinator 在独立 closure audit 后串行写入）。
- 工作树中其他会话的未提交变更。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `check`（主门，nop-ib） | `~/nop-ib/bin/ib-run check -pl nop-code-cli --json` | exit 0；失败集合 ⊆ 开工重采样基线；服务不可达时先 `~/nop-ib/bin/start.sh` 再重试；`fallback.reason` 非 null 时记录并判定是否可接受 |
| `test`（显式全模块套件，nop-ib） | `~/nop-ib/bin/ib-run test -pl nop-code-cli --json` | exit 0；失败集合 ⊆ 开工重采样基线；用于 `check` 的测试选择存疑或需要显式重跑整套时 |
| `import-order` | `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` | exit 0（起草基线：14 files / 0 errors） |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0、0 errors；warning 若存在只来自其他计划（数量随并发会话变化），本计划不得新增 warning |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` | exit 0（0 high/critical findings） |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2641-wi11-resource-dependency-cli.md --strict` | 收口时 exit 0；draft 阶段会列出未勾选项作为 warning（非 closure 证据） |

- **构建入口规则**：AI/子 agent 的日常编译与测试一律走 nop-ib（AGENTS.md Commands；`docs-for-ai/02-core-guides/incremental-build.md`），因此 `check` 是主门、`test` 是显式全模块套件门。`./mvnw -o -pl nop-code/nop-code-cli test` **不是 verify key**：AGENTS.md 只允许 mvn 用于最终打包/CI，本计划不直接运行 mvn 测试；nop-ib 内部回退到 Maven 时以 `fallback.reason` 记录并判定，不另开直连 mvn 的诊断通道。
- **为什么不能用 `check --paths nop-code/nop-code-cli` 当测试门**：模块目录路径在测试作用域规划中被归为 `Kind.OTHER`；没有选中受影响测试时 `TestCommand` 以 “no affected tests selected” 退出 0（`nop-tools/nop-ib/src/main/java/io/nop/ib/cli/TestCommand.java`:652），会出现“编译绿、E2E 红”的假绿。`-pl` 分支运行整模块套件（同文件 :369-371），因此主门用 `-pl nop-code-cli`。
- **基线重采样（开工第一步，任何改动之前）**：运行 `check` 与 `test`，把各自的 `Tests run / Failures / Errors / Skipped` 与失败用例的完整 `Class#method` 集合写入执行当日的 ai-dev/logs/{year}/{month}-{day}.md。后续判定只相对这份记录，不沿用本计划或其他计划的旧数字。
- **新失败裁定**：先确认是否为本计划新测试的全局配置泄漏（每例恢复、单独跑新测试类、必要时临时移走新测试文件复跑）；移走后仍复现 → 记为与本计划无关的环境/并发失败并交 coordinator 裁定，不得自行扩大排除列表；移走后消失 → 视为本计划缺陷，必须在本计划内修复。
- 若 nop-ib 报告 model-stale 或依赖解析失败，先运行 `~/nop-ib/bin/ib-run model refresh` 并在 log 记录，再重跑 `check`/`test`。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本计划没有 active mission JSON，不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。
- `check-doc-links` 把报告写到 `_tmp/`（已 gitignore）；报告不是交付物，不得提交。临时文件一律放 `_tmp/`，不用系统 `/tmp/`。

## Execution

- Executor: executor-resource-dep-cli
- Draft author: draft-wi11-plan
- Draft review: accepted（独立 reviewer `review-wi11-plan`，经 3 轮审查达成共识，2026-12-19）
- Design revision review: round 1 rejected（独立 reviewer，1 Major + 6 Minor，0 Blocker）→ 修订 → round 2 **accepted**（0 Blocker / 0 Major；3 个 Minor 已登记 watch-only）（Phase 1 内独立审查；reviewer 不得与 executor、本计划 draft reviewer 相同）
- Coordinator note（协调者说明）：roadmap 的 `Work Item Status` 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后负责；本计划的每日 log 由 executor 单点追加，coordinator 不重复写。WI2 依赖是硬门（roadmap 的 deps 规则），由 executor 在 Phase 2 开工前按 roadmap 判定，不设豁免；executor-resource-dep-cli 只拥有各 Phase Targets 列出的文件，不得触碰工作树中无关的未提交变更，不得提交，也不得自行把 `Plan Status` 改为 `completed`。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把后续 Phase 的测试当作当前 Phase 的验证。
>
> 越界证明统一格式（镜像 `ai-dev/plans/2620-wi7-vfs-delta-layer-getter.md`）：Phase 开工前 `git status --porcelain=v1 | sort > _tmp/2641-<phase>-before.txt`，结束时同法生成 after 并 diff；定义 allowed(Phase N) = Phase N Targets ∪ 本 plan 文件 ∪ 执行当日的 ai-dev/logs/{year}/{month}-{day}.md，断言 after 相对 before 的新增条目减去 allowed 为空。before 中已有的条目（含其他会话的改动）原样保留；窗口内无法归因的新条目必须停下回报，不得清理。全量 `git diff` 的既有噪音不是本计划的判定对象。

### Phase 1 - 设计修订与独立审查（不写代码）

Status: completed
Targets: `ai-dev/design/nop-code/nop-code-cli-design.md`

- Item Types: `Decision | Proof`

- [x] Decision（命令形态）：§3.3 命令契约表新增一行**独立顶层子命令**；明确写出它不是 `index` 的第五种模式，`index` 仍是“四种模式恰好一种”（:118/:132 的规则原义保留）。命令名由设计裁定，并在 §3.3/§3.4/§3.5/§3.7 中保持同一 token。
- [x] Decision（能力来源）：§一.2 把 `IResourceDependencyIndexService` 加入能力来源；CLI 仍是薄适配器，只拥有参数解析、路径与 indexId 校验、stdout/stderr 路由、退出码映射。
- [x] Decision（命令契约）：§3.3 行定义位置参数/选项（至少含 `--index-id` 与资源根来源）、取值域、缺省、必填性、互斥/依赖、与全局选项的关系、索引不存在时的判定。资源根如何取得必须给出裁定、理由与被拒方案，并逐项对照 Current Baseline 的四种现有材料；若裁定新增访问器，写明它属于 Phase 2 Targets。
- [x] Decision（零边守卫）：§3.3/§3.4 裁定零资源/零边输入的拒绝或守卫语义，并**钉死分支**：(a) 破坏性调用前拒绝（优先，可保护既有图），或 (b) 事后失败并显式警告可能的数据损失（仅在无法前置判定时）；`--force` 是否作为逃生口也必须裁定。说明它与服务“先删旧边、零 resolved 边写 null 指纹”的交互；不得把 0 边当成功。理由与被拒方案写当日 log。
- [x] Decision（输出与退出码）：§3.4 定义成功载荷字段、stdout 单文档规则、写触发的副作用（该 index 旧边清除、新边落库、`NopCodeIndex` 图指纹/提取器聚合回写）、失败诊断格式与退出码映射（用法/输入错误 2；执行失败 1；成功 0）。错误码不参与退出码计算。
- [x] Decision（复用边界）：§3.5 写“新子命令 → `IResourceDependencyIndexService.indexResourceDependencies(indexId, vfsPath)`”；声明它是**写触发**而非只读查询；不调用 BizModel、不启动 GraphQL 引擎、不重写遍历/提取/落库。底层索引内容、边类型、图与查询语义引用 deep-nop-analysis-design（链接，不复制），并与 deep-analysis-roadmap 协调。
- [x] Decision（测试契约）：§3.7 定义单元测试（不启容器）、端到端测试（容器 + 临时库 + CLI 自带 XDSL 夹具）、接线断言、幂等断言、零边守卫、索引不存在/服务不可用/路径非法等失败路径，以及与既有进程级冒烟的边界（该冒烟归 WI4）。跨面读回只到导出面；查询面不重复测试并写明理由。
- [x] Decision（非目标）：§3.8 增加该命令相关非目标：不新增边类型/提取器/分析语言/查询语义，不提供资源依赖查询面，不暴露增量重建，不改 deep-analysis owner design（最终清单由设计裁定）。
- [x] Proof（逐节裁定）：对设计其余每一节做“受影响/不受影响”裁定并记录；不受影响也必须写理由，不留未裁定章节。裁定记录写入当日 log，不写进规范性设计。
- [x] Proof（独立审查）：独立 reviewer 对修订后的设计做对抗性审查（不得是 executor 或本计划 draft reviewer）；Blocker/Major 全部修复并复审。按 AGENTS.md 大型设计任务规则最多 2 轮，只剩 Minor 即停并登记 watch-only。
- [x] Proof（规范纪律）：设计文本保持当前时态，不写 plan/WI 编号、日期或变更历史（`ai-dev/design/00-design-writing-guide.md`）。

Exit Criteria:

- [x] §一.2、§3.3、§3.4、§3.5、§3.7、§3.8 六节全部有对应修订，且 grep 可核对：`IResourceDependencyIndexService`、新命令名、写触发语义、退出码映射、测试层级、非目标。
- [x] §3.3 的 `index` 行与“四种模式恰好一种”规则保持原义；新命令没有以 `index --xxx` 的形式出现。
- [x] §3.5 明确“调用 IResourceDependencyIndexService、不调用 BizModel、不启动 GraphQL 引擎”，且只链接 deep-analysis owner design，不复制其内容。
- [x] 资源根来源有单一裁定（含理由与被拒方案），逐项对照 `ICodeIndexService` 无访问器、`NopCodeIndexOutputBean.getRootPath`、`normalizeVfsPath`、`NopCodeIndex.rootPath`；若新增访问器，Phase 2 Targets 已包含对应 `nop-code-service` 文件。裁定不得以扩展 `nop-code-api` 公共类型（`IndexStatsDTO` / `NopCodeIndexOutputBean`）为实现手段；若确需该公共契约变更，先回写 roadmap 另立 WI，本计划不覆盖。
- [x] 零边守卫有单一裁定并钉死分支（前置拒绝 / 事后失败 / `--force`）：对空目录、仅 Java 目录、全部加载失败的输入，命令不会静默清空旧图并报告成功；§3.7 有对应测试要求。
- [x] §3.3/§3.4 对“索引不存在”“服务不可用”“路径非法”三类失败有明确退出码与诊断，不存在静默成功的分支。
- [x] 其余章节逐节裁定记录完整，无未裁定章节。
- [x] 独立审查记录含 reviewer 标识、轮次与结论（0 Blocker / 0 Major）；Minor 已登记 watch-only。
- [x] 越界证明：Phase 1 的 after 快照新增条目 ⊆ allowed(Phase 1)，无 Targets 外改动；`No new test required`（纯设计修订，由 doc-links 与逐节裁定验证），无需端到端/接线/无静默跳过检查（No E2E/wiring check required）。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目已更新。

### Phase 2 - 子命令实现与聚焦测试

Status: completed
Targets: `nop-code/nop-code-cli/src/main/java/io/nop/code/cli/`, `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`, `nop-code/nop-code-cli/pom.xml`, 新建的 nop-code-cli/src/test/resources/ 夹具目录；条件目标：`ai-dev/design/nop-code/nop-code-cli-design.md`（仅当实现暴露漂移）；条件目标（仅当 Phase 1 裁定新增访问器）：`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/ICodeIndexService.java`, `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/CodeIndexService.java`, `nop-code/nop-code-service/src/test/java/io/nop/code/service/`

- Item Types: `Feature | Fix | Proof`

- [x] Proof（依赖门）：开工前确认 WI2 已完成：`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:35 为 `[x]`，且 index/export 命令面已合入本 worktree 基线。未满足则停止并报告 blocked，不得自行实现 WI2。
- [x] Feature（命令）：按 Phase 1 落地的设计实现子命令并注册到 `NopCodeRootCommand`；命令名、选项、帮助文本与设计一致。
- [x] Feature（复用）：资源根与 indexId 的解析/校验复用 WI2 的命令基础设施（路径规范化、indexId 格式）或设计裁定的既有入口，不复制第二套。
- [x] Feature（执行）：运行时经容器取得 `IResourceDependencyIndexService` 并调用全量方法；成功后向 stdout 写恰好一个载荷文档 + 一个换行。
- [x] Feature（零边守卫）：实现 Phase 1 钉死的拒绝/守卫语义（前置拒绝、事后失败、或显式 `--force`）。前置拒绝必须在调用全量方法之前发生；事后失败必须非 0 退出并明确提示旧边可能已被清除。测试必须先播种一张既有图（边行 + 图指纹），再对空目录或仅 Java 目录执行，以证明既有图被保护或被显式告知损失，而不是只看 0 边返回。
- [x] Fix（失败路径，禁止静默 no-op）：索引不存在 → 设计规定的错误码与退出码；服务 bean 缺失或调用异常 → 退出码 1 + stderr 诊断；用法/输入错误 → 2。禁止空方法体、`continue` 跳过、吞异常或 placeholder 返回值作为正常实现。
- [x] Feature（单元测试，不启容器）：选项必填/互斥/取值域、indexId 格式、路径不存在/非目录、退出码映射、失败时 stdout 为空、零边守卫的拒绝分支。
- [x] Feature（XDSL 夹具）：在 nop-code-cli/src/test/resources/ 新建最小 XDSL 夹具（至少 `base.xmeta`、`child.xmeta`（`x:extends="base.xmeta"`）、`broken.xmeta`（引用不存在的 base）、`_delta/L001/child.xmeta`）；不复制 nop-code-service 的共享夹具，避免跨模块漂移。
- [x] Feature（端到端测试）：容器 + 临时 H2 库 + 上述夹具目录；先建索引（或按设计准备索引行），再执行本命令，断言精确命中的边（见 Exit Criteria）；同一 index 再跑一次，断言边数不变（服务先清后写）。
- [x] Feature（跨面读回）：在同一 E2E 内经既有 `ICodeIndexExporter` 导出 `resourceDependencies`，断言 Phase 2 落库的边出现在导出载荷中；不新增查询面。
- [x] Feature（接线断言）：E2E 使用真实 `IResourceDependencyIndexService` bean（不得 mock/stub），以落库行数 > 0 且 `NopCodeIndex` 图指纹非空证明服务方法在运行时确实被调用。
- [x] Feature（测试支撑）：如需 `nop-autotest-junit` 等测试依赖或夹具，只改 `nop-code/nop-code-cli/pom.xml` 与本模块测试树。
- [x] Proof（回写）：若实现暴露设计未覆盖的细节，同 Phase 内修订 owner doc（reconcile-on-touch），不把漂移留到后续 Phase。

Exit Criteria:

- [x] `check` exit 0 且 `test` exit 0；两者失败集合均 ⊆ 开工重采样基线。
- [x] 新测试覆盖 Phase 1 §3.7 列出的每个层级，surefire（或 nop-ib）报告可按用例名核对。
- [x] E2E 精确边断言成立：`child.xmeta → base.xmeta` 为 `LOADER_REF`、resolved=true、deltaLayer=base；`_delta/L001/child.xmeta → child.xmeta` 为 `DELTA_OVERRIDE`、resolved=true、deltaLayer=L001；`broken.xmeta → broken.xmeta` 为 `LOADER_REF`、resolved=false、extractorId=load-failure。其余行必须是夹具内路径且两次运行一致；总行数在首次绿色运行后作为常量钉死（ratchet），后续不得漂移。
- [x] E2E 其它断言成立：命令退出 0、stdout 单 JSON、行数 > 0、重复执行行数不变、图指纹非空、导出载荷含同一批边。
- [x] 零边守卫测试成立且与 Phase 1 分支一致：先播种既有边与图指纹，再对空目录或仅 Java 目录执行。前置拒绝分支：命令非 0 拒绝，旧边行与图指纹逐值不变（证明未进入服务的清除路径）；事后失败分支：非 0 退出且 stderr 明确警告旧边可能已被清除。两种分支都不得输出成功载荷；若采用 `--force`，无 `--force` 必须拒绝，有 `--force` 必须输出明确警告。
- [x] 失败路径测试断言：索引不存在 → 非 0 退出码 + 设计规定的错误码在 stderr；服务缺失 → 1；用法错误 → 2；三者均无 stdout 载荷。
- [x] 接线验证成立：E2E 未替换服务 bean，落库与指纹是真实调用证据，不只是类型存在。
- [x] 无静默跳过：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` exit 0。
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` exit 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] Owner doc 与实现一致：若实现细节偏离设计，已在同 Phase 回写；否则明确记录 `No owner-doc update required`。
- [x] 越界证明：Phase 2 的 after 快照新增条目 ⊆ allowed(Phase 2)（Targets + 本 plan + 当日 log），无 Targets 外改动。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目已更新。

### Phase 3 - 收口验证与记录（无代码变更）

Status: completed
Targets: 执行当日的 ai-dev/logs/{year}/{month}-{day}.md

- Item Types: `Proof | Follow-up`

- [x] Proof（验证复跑）：复跑 `check`、`test`、`import-order`、`doc-links`、`hollow-scan`；把输出摘要写入当日 log。`plan-checklist` 在全部 in-scope checklist 勾选后复跑（最终 exit 0 由 Closure Gates 判定）。
- [x] Proof（边界复核）：diff 未改 `NopResourceDependency` 字段、edgeType 字典、提取器、图算法或查询语义；`ai-dev/design/nop-deep-analysis/` 与 `ai-dev/backlog/deep-analysis-roadmap.md` 无改动。
- [x] Proof（越界检查）：Phase 3 的 after 快照新增条目 ⊆ allowed(Phase 3)；无无关变更被重排/清理；未提交、未勾选 roadmap。
- [x] Follow-up（残余登记）：非阻塞残余登记到 Deferred But Adjudicated 或 Non-Blocking Follow-ups 并写 Why Not Blocking Closure；confirmed live defect 必须在本计划内修复，不得降级。
- [x] Proof（收口记录）：当日 log 收口条目记录 verify 结果与 record-note 评估结论（bug 笔记 / lesson 各自是否需要）。

Exit Criteria:

- [x] `check`、`test`、`import-order`、`doc-links`、`hollow-scan` 都有当次输出记录。
- [x] 边界复核成立：无 deep-analysis owner 文档或 roadmap 改动。
- [x] 无 Targets 外改动、无提交、roadmap 未勾选。
- [x] Deferred/Follow-up 分类诚实：没有 in-scope live defect 或 contract drift 被降级。
- [x] 执行当日的 ai-dev/logs/{year}/{month}-{day}.md 条目与 plan 状态一致；本 Phase 无代码变更（`No owner-doc update required`：设计回写只属于 Phase 1，或 Phase 2 已同 Phase 完成）。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能把 `Plan Status` 改为 `completed`。

- [x] WI11 的设计修订已落地并经独立审查（0 Blocker / 0 Major），且实现发生在审查之后。
- [x] 新子命令是独立命令，不是 `index` 的第五种模式；“四种模式恰好一种”规则未被破坏。
- [x] 资源根来源与零边守卫均有单一裁定且被测试钉死；没有把 0 边当成功、没有静默清空图。
- [x] 新子命令调用 `IResourceDependencyIndexService`，是写触发；E2E 证明 `NopResourceDependency` 边真实落库、图指纹回写、导出面可见。
- [x] 底层索引内容、边类型、图与查询语义未变；deep-analysis owner design 与其 roadmap 未被本计划修改。
- [x] 所有 in-scope confirmed live defect 与 contract drift 已收敛；没有被静默降级到 deferred/follow-up 的项。
- [x] 受影响的 owner docs（CLI 设计）已同步到 live baseline；`docs-for-ai/` 的 no-change 裁定已记录（使用文档归 WI12）。
- [x] 独立子 agent / 独立审阅者 closure audit 已完成，evidence 写入 `## Closure`（不得自审，也不得由 draft reviewer 或 executor 兼任）。
- [x] **Anti-Hollow Check**：closure audit 已验证（a）CLI 命令 → `IResourceDependencyIndexService` → 落库 → 导出面的调用链在运行时连通，（b）无空方法体、静默跳过或 no-op 作为正常实现。
- [x] `~/nop-ib/bin/ib-run check -pl nop-code-cli --json` exit 0 且 `~/nop-ib/bin/ib-run test -pl nop-code-cli --json` exit 0（失败集合 ⊆ 开工重采样基线；nop-ib 不可用时按 Verify Commands 的授权诊断路径记录，不以 mvnw 替代门）。
- [x] `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` exit 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2641-wi11-resource-dependency-cli.md --strict` exit 0。
- [x] `ai-dev/logs/` 收口记录与上述状态一致。

## Deferred But Adjudicated

### 设计审查 round 2 Minor 1：§3.6 的“不可读”措辞与“索引侧已归一”声明

- Classification: `watch-only residual`
- Why Not Blocking Closure: round 2 已接受设计；§3.6 未逐字列出“不可读”，而 §3.3/§3.7 已要求；且“索引侧已归一”对非 `index --project` 建立的索引行不普遍成立。这是文档措辞精度问题，不改变命令契约；实现按更严格的“不可读 → `index-root-invalid`”执行，并以 VFS 解析为准。
- Successor Required: `no`
- Successor Path: —

### 设计审查 round 2 Minor 2：§3.4 警告文案 “accept an empty result”

- Classification: `watch-only residual`
- Why Not Blocking Closure: 警告是 stderr 文案而非机器契约；守卫同时覆盖 `edgeCount == 0` 与 `edgeCount > 0 且指纹为 null`，文案中的 “empty result” 指空图结果而不是 0 边，不改变退出码或载荷。
- Successor Required: `no`
- Successor Path: —

### 设计审查 round 2 Minor 3：§3.7 的 “error line + warning line” 简写

- Classification: `watch-only residual`
- Why Not Blocking Closure: §3.4 是 stderr 顺序的唯一契约（警告行先于错误行）；§3.7 的写法是列表式简写，实现与测试以 §3.4 为准，不构成契约冲突。
- Successor Required: `no`
- Successor Path: —

## Non-Blocking Follow-ups

- 设计审查 round 2 的 3 个 watch-only Minor：见 `Deferred But Adjudicated`，不阻塞 closure。
- `check`/`test` 的 Phase 3 当次复跑因共享 nop-ib 队列被其他会话占用而按时间盒取消；自 Phase 2 绿色后无代码变更，Phase 2 的输出仍是当前树的最近证据（偏差见当日 log）。Why Not Blocking Closure：无代码变更，重跑不产生新信息。
- 并发会话的 nop-code-service `TestExternalStoreImport` 失败（未跟踪文件）非本计划所有，交 coordinator 裁定；不加入本计划的失败排除列表。

## Closure

Status Note: Phase 1–3 的 in-scope 工作全部完成：CLI 设计先修订并经独立审查，随后 `resource-deps` 作为独立顶层命令调用 `IResourceDependencyIndexService`，由容器 E2E 证明边真实落库、图指纹回写、导出面可见；本次独立 closure audit 复跑 `check`/`test`（nop-code-cli 145/0）与全部静态门均为绿色。剩余项均为文档措辞与测试断言强度的 watch-only 残余，不改变命令契约，故本计划可以关闭。
Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-resdep-cli（独立 closure auditor，冷启动；未起草、未审查、未执行本计划）
- Audit Session: 93d543ec-ac8e-44c4-a4d4-19be83820a1d（lead 的 subagent）
- Evidence:
  - 本审计会话复跑（2026-12-20，nop-ib 服务）：`ib-run check -pl nop-code-cli --json` → exit 0，run=145 failed=0 errors=0 skipped=0，fallback=null；`ib-run test -pl nop-code-cli --json` → exit 0，cached GREEN 145/0。选中类含 TestResourceDepsCommand 与 TestResourceDepsCommandContainer。
  - Phase 1 Exit Criteria（11/11 PASS）：
    - P1-1 PASS 六节修订可 grep：设计 diff（+26/−4）在 §一.2 加 `IResourceDependencyIndexService`，§3.3 加 `resource-deps` 行与规则，§3.4 加载荷/写触发/守卫，§3.5 加映射，§3.6 加根校验，§3.7 加测试契约，§3.8 加非目标；§四 加 5 条被拒方案，§五 加 owner design 链接。
    - P1-2 PASS `index` 行与“四种模式恰好一种”规则保持原义：设计 diff 无这两处的删除行；`IndexCommand.resolveMode()` 仍要求 `--project/--list/--stats/--delete` 恰好一种；`resource-deps` 是根命令的独立子命令，不存在 `index --resource-deps`。
    - P1-3 PASS §3.5 明确调用 `IResourceDependencyIndexService.indexResourceDependencies`、不调 BizModel、不启 GraphQL 引擎，并只链接 deep-analysis owner design；`ResourceDepsCommand` 对 `BizModel|GraphQL|NopCode.*Biz` 零命中。
    - P1-4 PASS 资源根单一裁定：取索引行持久化的 `rootPath`，经 `ICodeIndexService` 加性只读访问器取得；§四 列出并拒绝 `--project`、CRUD BizModel、`normalizeVfsPath`、直读实体四条替代；未扩展 `IndexStatsDTO`/`NopCodeIndexOutputBean`（git status 无 nop-code-api 改动）。
    - P1-5 PASS 零边守卫钉死“事后失败”分支：设计 §3.4 写明分支、警告/错误两行顺序与 `--force` 语义，并给出不采用前置拒绝的理由；实现见 `ResourceDepsCommand.java:101-110`；单测 4 例与 E2E 三类根覆盖。
    - P1-6 PASS 索引不存在、服务不可用、路径非法均有退出码与诊断：设计 §3.3 明列；单测 `unknownIndexFailsBeforeRebuild`（1 + nop.err.code.index-not-found）、`missingServiceBeanFails`（1）、`missingIndexIdIsUsageError`/`invalidIndexIdIsUsageError`（2），均断言 stdout 为空。
    - P1-7 PASS 其余章节逐节裁定：当日 log 记录 §一.1/§一.3/§一.4/§一.5、§二、§3.1、§3.2 不受影响及理由；§3.6 受影响并已修订；§四/§五 已改。
    - P1-8 PASS 独立审查记录：plan Execution 头记录 round 1 rejected（1 Major + 6 Minor，0 Blocker）→ round 2 accepted（0 Blocker / 0 Major）；3 个 Minor 已在 `Deferred But Adjudicated` 登记 watch-only。Reviewer 由委派记录为 review-resdep-design。
    - P1-9 PASS 越界证明：`_tmp/2641-phase1-before.txt` → after 的新增只有 `ai-dev/design/nop-code/nop-code-cli-design.md`；纯设计修订，No new test required，No E2E/wiring check required。
    - P1-10 PASS `check-doc-links.mjs --strict` → exit 0、0 errors（本审计复跑结果相同；3 warnings 均来自其他计划）。
    - P1-11 PASS `ai-dev/logs/2026/12-20.md` 的 Phase 1 条目已更新。
  - Phase 2 Exit Criteria（13/13 PASS）：
    - P2-1 PASS（带偏差）`check`/`test` 均 exit 0：本审计会话复跑 check run=145 failed=0（fallback=null）、test cached GREEN 145/0。Phase 2 开工基线未重采样（executor 已记录为偏差），但 0 失败集合 ⊆ 任何基线。
    - P2-2 PASS 新测试覆盖 §3.7 每个层级：`TestResourceDepsCommand` 16 例（不启容器、fake 两个服务）覆盖必填/格式、索引不存在、根缺失/`/`/不存在/文件/不可读、bean 缺失、NopException 与运行时异常、0 边、空指纹、force 两分支、成功载荷单行；`TestResourceDepsCommandContainer` 4 例覆盖容器 E2E 与三类守卫。nop-ib 选中列表含两类，总数 145 = 旧 124 + 16 + 4 + 骨架新增 1，可按类名核对。
    - P2-3 PASS 精确边：child→base 为 LOADER_REF/resolved/base；delta→child 为 DELTA_OVERRIDE/resolved/L001；broken self 为 LOADER_REF/unresolved/load-failure；`EXPECTED_EDGE_ROWS=6` 常量 ratchet；每行 fromPath 都在夹具根内，两次运行 signature 完全一致。
    - P2-4 PASS 其它 E2E 断言：命令 exit 0、stdout 单 JSON、行数 > 0、重复执行行数不变、图指纹非空、导出面行数相同且含 child→base 代表行。
    - P2-5 PASS 零边守卫测试与 Phase 1 分支一致：空/仅 Java/全部加载失败三类根先用真实服务播种边与指纹，再执行命令；无 `--force` → exit 1、stdout 空、stderr 含警告与 `nop.err.code.cli.empty-resource-graph`；`--force` → exit 0、载荷指纹 null、警告仍在。
    - P2-6 PASS 失败路径测试：索引不存在 → 1 + 错误码；服务缺失 → 1；用法错误 → 2；三者均无 stdout 载荷。
    - P2-7 PASS 接线验证：E2E 从容器注入真实 `ICodeIndexService`/`IResourceDependencyIndexService`/`ICodeIndexExporter`，未替换服务 bean；6 行落库且指纹非空是真实调用证据。
    - P2-8 PASS `scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` → 0 findings、exit 0（本审计复跑）。
    - P2-9 PASS `check-import-order.mjs --module nop-code/nop-code-cli` → 31 files、0 errors、exit 0（本审计复跑）。
    - P2-10 PASS `check-doc-links.mjs --strict` → exit 0、0 errors（本审计复跑）。
    - P2-11 PASS Owner doc 与实现一致：当日 log 记录 `No owner-doc update required`；E2E 的 x:schema 行是测试事实，设计 §3.7 未承诺非夹具 toPath 为零。
    - P2-12 PASS 越界证明：`_tmp/2641-phase2-before.txt`（156）→ after（169），13 条新增全部 ∈ allowed(Phase 2)（CLI Targets、条件目标 nop-code-service 文件、test resources），0 条消失。
    - P2-13 PASS `ai-dev/logs/2026/12-20.md` 的 Phase 2 条目含交付、裁定与偏差、验证输出与越界证明。
  - Phase 3 Exit Criteria（5/5 PASS）：
    - P3-1 PASS 五个 verify 均有当次记录：log 含 import-order、hollow-scan、doc-links、plan-checklist 输出；check/test 记录为时间盒取消并引用 Phase 2 最近绿色证据。本审计会话另行复跑 check/test 得 145/0。
    - P3-2 PASS 边界复核：`ai-dev/backlog/deep-analysis-roadmap.md` 无改动；`deep-nop-analysis-design.md` 的唯一 diff 是其他会话的 Roadmap 路径修正（docs/roadmaps → ai-dev/backlog），不涉及资源依赖语义。
    - P3-3 PASS `_tmp/2641-phase3-before.txt` 与 after 完全相同；本计划无 commit；roadmap WI11 仍为 `[ ]`。
    - P3-4 PASS Deferred/Follow-up 分类诚实：3 个设计 Minor 为 watch-only；nop-code-service 的 TestExternalStoreImport 红来自其他会话的未跟踪文件，交 coordinator；无 in-scope live defect 被降级。
    - P3-5 PASS Phase 3 只写 log/plan，无代码变更；log 的 Phase 3 条目与本 plan 状态一致（closure 本身记在 plan 的 Closure 段）。
  - Closure Gates（15/15 PASS）：
    - G1–G9（语义门）PASS：G1 设计修订先于实现（设计 mtime 02:44 早于实现 02:56/03:00）且已独立审查（P1-8）；G2 独立命令、四模式规则未破（P1-2）；G3 资源根与零边守卫单裁定且被测试钉死（P1-4/P1-5/P2-5）；G4 调用 IResourceDependencyIndexService 且为写触发，E2E 证明落库/指纹/导出（P2-3/P2-4/P2-7）；G5 底层语义未变、deep-analysis design 与 roadmap 未被本计划修改（P3-2）；G6 无 in-scope confirmed live defect 或 contract drift 被降级；G7 CLI 设计已同步、docs-for-ai 使用文档归 WI12（plan Non-Goals）；G8 本次独立 closure audit 的证据即本段；G9 Anti-Hollow：ResourceDepsCommand.call → indexResourceDependencies → NopResourceDependency 行 → ICodeIndexExporter 调用链由真实 bean 的 E2E 证明，无空方法体/静默跳过，hollow-scan 0。
    - G10–G14（机械门）PASS：G10 `check` 与 `test` 均 exit 0（本审计复跑 145/0）；G11 import-order exit 0；G12 doc-links exit 0；G13 hollow-scan exit 0；G14 `check-plan-checklist.mjs ... --strict` 在写入本段后复跑 exit 0。
    - G15 PASS logs 与状态一致：log 记录的是 executor 交接时点（Plan Status 保持 active 的说明），closure 由本审计写入 plan；本审计被限定只能编辑 plan 文件，未改 log。

Follow-up:

- watch-only 残余 1：E2E ratchet 的 6 行含 3 条 `x:schema` 平台依赖（toPath=`/nop/schema/xmeta.xdef`）；计划 Exit Criteria 的“其余行必须是夹具内路径”只在 fromPath 意义上成立。已在当日 log 与测试注释记录，不改变图语义。
- watch-only 残余 2：零边守卫与调用后异常的单测只断言警告/错误行的存在，未断言 design §3.4 钉死的“恰好两行且顺序固定”；实现顺序由“先写警告再抛出”与统一处理器保证，但断言强度弱于设计测试契约。
- watch-only 残余 3：设计审查 round 2 的 accepted 结论只记录在 plan Execution 头（无独立审查报告文件，也无 round 2 的当日 log 条目）；Reviewer 名来自委派记录。
- watch-only 残余 4：Phase 2 开工基线未重采样；最终 0 失败使子集判定恒真，但该偏差确实存在。
- watch-only 残余 5：共享工作树中 nop-code-service 的 `TestExternalStoreImport` 因他会话未跟踪实现而红（NPE，daoProvider null）；它不属于本计划，也不在本计划的失败排除列表内，交 coordinator。
- watch-only 残余 6：`unreadableRootIsRejected` 依赖 POSIX 权限；以 root 运行的环境会让该假设失效。
- 本计划自身无剩余 owned work。

## Risks And Rollback

- **WI2 未完成**：Phase 2 依赖 index/export 命令面与路径校验基础设施。若 WI2 计划未落地，本计划必须停在 Phase 2 之前并报告 blocked；不得为了推进而复制一套命令基础设施或降级验证。
- **零边破坏性写入**：服务先删旧边再写，0 边会留下空图与 null 指纹。守卫必须是前置拒绝优先；无法前置时必须非 0 退出并明说可能的数据损失。测试必须覆盖既有图被清空前的拒绝分支。
- **夹具不可跨模块复用**：`resdep-models` 在 nop-code-service 的 test classpath 上，CLI 不可见；复制还是新建由本计划裁定为 CLI 自带最小夹具，防止跨模块测试资源耦合。
- **共享工作树漂移**：并发会话会改动同一模块与文档。执行者只改 Targets 文件，开工/收口各自采样，并以允许集快照而不是全量 diff 判定越界；不把他人失败归因于本计划，也不顺手修复其他 roadmap 的模块。
- **设计修订被误写成契约复制**：§3.5 必须链接 deep-analysis owner design 而不是复制其边类型/语义；审查时以 grep 检查重复表。
- **“接口存在”误判为完成**：E2E 必须断言落库行与图指纹；只断言退出码或 stdout 不算完成。
- **回滚**：本计划不提交、不改数据库结构；回滚即丢弃工作树中 Targets 文件的改动（由 coordinator 决定），不涉及数据迁移。
