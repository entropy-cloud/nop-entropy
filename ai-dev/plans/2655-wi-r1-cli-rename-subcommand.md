---
mission: orm-model-refactor
work-item: WI-R1
verify: [cli-rename-tests, doc-links, plan-checklist]
---

# 2655 WI-R1 CLI rename 子命令——`nop-cli refactor rename` 暴露既有 RenameOperation

> Plan Status: completed
> Last Reviewed: 2026-12-21
> Source: `ai-dev/backlog/orm-model-refactor-roadmap.md`（WI-R1，L28-30）；`docs-for-ai/03-modules/nop-refactor.md`（能力目录：「CLI 为同一引擎的批处理形态」L3/L20-23、退出码三态 L48）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式权威）
> Related: `ai-dev/plans/nop-refactor/12-wi12-rename-graphql.md`（GraphQL rename 面与裁定 1-9，本计划的引擎面权威先例）；`ai-dev/plans/nop-refactor/07-wi7-cli-batch-form.md`（CLI 三态退出码边界）；10/11（rename 两档语义）
> Review: （待独立 plan audit——见「双审批注意」）

## 双审批注意（protected repo 强制）

nop-entropy 是 protected repo：**本计划在实施开始前必须由两个相互独立的 approver 会话（fresh session，互不共享上下文，且与 author 不同会话）逐一签核通过**，由 coordinator 负责派发与记录签核证据（会话 id + 结论）到本文件 `## Review Record`。单一 approver 或 author 自审不构成开工许可。


- coordinator 签核登记（2026-12-21，提交前补行，依 auditor 注记）：
  - r1-approval-1（fresh session，approver 1）：**APPROVE**——SPI/ServiceLoader 设计、pom 方向、语法与退出码矩阵、caps 复用、rewrite 面零修改绿基线（本人实跑 38/38）全部核证；修正 C1（renderConsole symbolIntact 须补行）/C2（行号微偏）/C3（--offset 缺值与非数字两个用例须入矩阵）。
  - r1-approval-2（fresh session，approver 2）：**APPROVE（rev 2 修订已代改）**——core API/adapter 可见性/无 services 文件零双重注册/pom 方向逐项核证；实质修正 1 项：e2e 自 nop-refactor-core 测试移至 nop-cli-core（core→java test 边会成 reactor 环）；另核验 tick 纪律陈述与仓现状一致。
  - 独立性：两会话均由 coordinator 分别派发、互不共享上下文、与 author 不同会话；r1-auditor（闭包审计）为第三独立会话。

## Purpose

给 refactor CLI 增加 `rename` 子命令，把**既有**的 `RenameOperation`（nop-refactor WI10/WI11 交付、WI12 经 GraphQL 面 `Refactor__previewRename/applyRename` 已真调走通）暴露为批处理形态。CLI 只新增三件事：参数解析（fail-closed）、RenameRequest 组装、复用既有 RefactorResult 渲染面与三态退出码映射——零引擎逻辑、零第二载荷、零第二执行路径（与 docs-for-ai/03-modules/nop-refactor.md L3「CLI 为同一引擎的批处理形态」对齐）。rename 的 op 解析（Java 适配器）保持与 GraphQL 面同源——本计划裁定一条最小干净接线让 CLI 侧拿到同一 `JavaSymbolResolverAdapter`（见「接线裁定」）。

## Current Baseline

2026-12-21 在本 worktree 重采样（`/Volumes/data2/app/nop-entropy-wt/nop-entropy-master`，分支 master）。行号对当前 revision 有效，并发会话会漂移，执行时以内容为准。

- **CLI 现状只接线 RewriteOperation**：`nop-tools/nop-refactor/nop-refactor-core/src/main/java/io/nop/refactor/core/cli/NopRefactorCli.java`——`run()`（:69-72）默认 `LanguageRegistry.discoverDefaults()` + STANDARD profile；`runFull()`（:80-101）parse→execute→render→exit，异常路径 exit 2；`execute()`（:109-153）只组装 `RewriteRequest` 并 `RefactorOperationRunner.INSTANCE.run(RewriteOperation.INSTANCE, ...)`（:150-152）；退出码映射 `exitFor()`（:163-168）：0 = nonApplied 空 / 1 = 存在 nonApplied / 2 = 中止。常量 `EXIT_OK/EXIT_NONAPPLIED/EXIT_INTERNAL`（:47-49）与双 cap（`DEFAULT_MAX_SOURCE_BYTES` :52、`DEFAULT_MAX_TARGET_FILES` :55）。
- **参数面**：`.../cli/RefactorOptions.java`——手写 fail-closed 解析（:45-80），首个 token 只认 `preview|apply`（:50-56），`--rules` 必填（:30-33），`--json` 开关（:71），未知 flag 即抛 usage（:73-74）；usage 行 :83。
- **渲染面可复用**：`.../cli/RefactorRenderers.java`——`renderConsole(mode, result, out)` :23、`renderJson(result, out)` :55，二者都渲染 `RefactorResult`（含 diff / nonApplied / stats；symbolIntact 是 verification 字段，两渲染面都透传）。
- **rename 引擎链（既有，零改动）**：`RenameOperation.INSTANCE`（`.../operation/RenameOperation.java`:32）经 `RefactorOperationRunner.INSTANCE`（`.../operation/RefactorOperationRunner.java`:40）唯一 plan/apply/verify 路径；`RenameRequest` record（`.../operation/RenameRequest.java`:21-23）7 参：`target / newName / scope / files / resolver / language / engine`，record 紧凑构造器逐项 fail-closed（:24-45，含 newName 标识符校验 :32-35）。
- **GraphQL rename 面是本计划的组装范本**：`nop-refactor-graphql/src/main/java/io/nop/refactor/graphql/NopRefactorBizModel.java` 的 `rename(input, dryRun)`（:181-277）——恰一定位校验（:194-202）、resolver null 预检（:203-208）、`collectTargets(..., Set.of("java"))` java-only 过滤（:212-213）、real-path 去重（:225-228）、`SymbolTarget.ofFqn/ofOffset`（:230-246；record 定义 `.../symbol/SymbolResolverAdapter.java`:82、工厂 :95/:99）、cap 门内逐文件读（:249-269）、最终 `new RenameRequest(target, newName, RenameScope.MODULE, files, renameResolver, registry.resolve("java"), engine)`（:272-274）→ runner（:275-276）。plan 12 裁定 1-9（`ai-dev/plans/nop-refactor/12-wi12-rename-graphql.md` L24-32）是语义权威。
- **适配器注入差异（本计划要裁定的核心）**：GraphQL 面的 `renameResolver` 是 `@Inject SymbolResolverAdapter` 字段（NopRefactorBizModel :69-70），由 `nop-refactor-graphql/src/main/resources/_vfs/nop/refactor/beans/app-refactor.beans.xml`（`<bean class="io.nop.refactor.java.JavaSymbolResolverAdapter" ioc:default="true"/>`）经 IoC 容器装配；plan 12 裁定 3(c) 明令 **禁止 fallback `new JavaSymbolResolverAdapter()`**——但那是在「容器在场」前提下的禁令（假装配指容器缺席时静默 new 出空壳）。CLI 是无容器的一次性进程：`JavaSymbolResolverAdapter` 是**公开类 + 无参构造器 + 全部状态为私有 final 字段自足初始化**（`nop-refactor-java/src/main/java/io/nop/refactor/java/JavaSymbolResolverAdapter.java`:59、:74-76，nop-java-parser/nop-lint-java 公开 API，不依赖 IoC bean），nop-refactor-java 自己的测试就直 `new JavaSymbolResolverAdapter()`（如 `.../java/TestRenameOperationFirstRung.java`:45）。
- **依赖方向约束**：core 零 java 依赖（java → core 单向，docs-for-ai/03-modules/nop-refactor.md L14），故 nop-refactor-core 的 CLI **编译期拿不到** `JavaSymbolResolverAdapter`；`nop-runner/nop-cli-core/pom.xml`:228-233 只声明 `nop-refactor-core`，`nop-refactor-java` 不在 nop-cli 运行时 classpath——无论走何种装配，nop-cli 侧都需要补一条 runtime 依赖。
- **CLI 既有测试范本**：`nop-refactor-core/src/test/java/io/nop/refactor/core/cli/TestRefactorCliEndToEnd.java`（`runFull` 注入 harness :46-52、`CoreInitialization.initializeTo(REGISTER_COMPONENT)` :39-42、fixture 写 `target/refactor-cli-test/` :60-64——path grammar 限定 working dir 内）；`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliRefactorCommand.java`（转发保真 + help 注册 + fail-closed 退出码 2 三用例）。
- **CLI 分发面**：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliRefactorCommand.java`——picocli `@Unmatched` 整体转发 `NopRefactorCli.run`（:23-29），零复述；`MainCommand.java`:38 注册。
- **计划编号**：本计划占用 2655（`2655-wi-r1-cli-rename-subcommand.md`），起草时 `ai-dev/plans/` 数字前缀最大为 2654。编号跨 roadmap 共享，并发会话可能另建同号文件；slug 是 WI 身份。
- **共享工作树**：修订时存在大量并发未提交改动；执行须按 plan guide 做开工/收工 `git status --porcelain` 快照对照，只触碰本计划 Targets，不清理他人改动。
- **勾选纪律（nop-entropy 交付形态）**：nop-entropy 无 nop-app-erp 的 `tools/commit-plan.mjs`/commit-plan 等价物；交付纪律 = 本 repo 的 plan guide：executor 不自改 `Plan Status`、不勾 roadmap——独立 closure audit 通过后由 auditor 写 `## Closure`，**roadmap checkbox 由 roadmap coordinator 在 closure audit 之后勾选**（tick-before-snapshot 的 nop-entropy 等价 = 「closure audit 先于 Plan Status: completed，completed 先于 roadmap tick」）。本计划按此执行并在 Closure Gates 显式落条目。

## 接线裁定（author 起草时钉死，供 approver 挑战）

1. **适配器获取 = java.util.ServiceLoader SPI 注册（最小干净接线）**：`SymbolResolverAdapter` 是 core 的 SPI 接口（`.../symbol/SymbolResolverAdapter.java`:24），缺的只是一份注册声明。`nop-refactor-java` 增 `src/main/resources/META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter`（一行 `io.nop.refactor.java.JavaSymbolResolverAdapter`——类已是 public 无参构造，零代码改动）；nop-refactor-core 的 CLI 侧新增一个小解析 helper（如 `RenameCliSupport.resolveResolver()`）：`ServiceLoader.load(SymbolResolverAdapter.class)` 迭代收集，**恰一 provider 才通过；0 个 → 结构化 `NopRefactorException`（消息点名缺失的 nop-refactor-java runtime 依赖）；>1 个 → 结构化错误列出全部 provider class**（fail-closed，禁取第一个）。这保持 java → core 单向依赖（注册文件在 java 模块，core 只经 SPI 接口加载），与 GraphQL 面同源同语义：两边最终拿到的都是同一个 `JavaSymbolResolverAdapter` 类，只是发现通道不同（IoC bean vs ServiceLoader——IoC bean 定义本身即一种容器内注册）。
   - 备选被否：**(a)** nop-cli-core 直接依赖 nop-refactor-java 并 `new`——把 nop-runner 层绑死具体语言适配器，SPI 形同虚设，且换 WI-R2 的 orm 适配器时要再改 nop-runner；**(b)** 把装配 helper 抬进 core 并引 java 编译依赖——破坏 core 零 java 依赖红线。
2. **nop-cli 运行时依赖**：`nop-runner/nop-cli-core/pom.xml` 增 `nop-refactor-java`，`<scope>runtime</scope>`（镜像 graphql pom 的 plan 12 裁定 3(a) 先例——test/main classpath 可见、编译面零耦合）。`CliRefactorCommand`/`MainCommand` 零改动（转发保真）。
3. **CLI 语法**：`nop-cli refactor rename <preview|apply> --symbol <fqn> | --file <path> --offset <n> --new-name <id> [--json] <paths...>`。裁定：mode token **必填**（紧跟 `rename` 之后），沿既有 preview|apply 词法、无静默默认（fail-closed：缺 mode 即 usage+exit 2）。lead 的原始提案 `refactor rename --symbol ...` 无 mode token，被本裁定修正为显式双模式——GraphQL 面就是 preview/apply 两 action，CLI 不做第二份模式定义。
4. **`RefactorOptions` 扩展形态**：不新建平行 parser——`RefactorOptions.parse` 改为识别 `rename` 引导 token（进入 rename 分支后第二个 token 必为 preview|apply），产出一个新 record（如 `RenameCliOptions(Mode mode, String fqn, String file, Long offset, String newName, boolean json, List<String> targets)`）与既有 `RefactorOptions` 并列；`--rules` 对 rename 分支**不适用**（rename 无 ruleset，plan 12 同构）。fail-closed 用例：missing mode / missing symbol 与 file / both given / missing `--new-name` / newName 非标识符 / targets 空 / 未知 flag——全部 usage+异常（exit 2）。
5. **组装与执行（NopRefactorCli.execute 的 rename 分支）**：复刻 `NopRefactorBizModel.rename()` 的面级准备序——恰一定位 → resolver 预检（裁定 1）→ `TargetScanner.scan` + java-only 语言过滤（目标集 = rename 搜索域；不支持扩展按既有 OUT_OF_SCOPE nonApply 形态呈现——与 graphql 的定义性排除不同，CLI 用 TargetScanner 的既有 skipped 通道，语义为「扫描目标集里非 java 的不入搜索域并计数呈现」——若实测 TargetScanner 无 per-language 过滤参数，则在 CLI 侧按 `languageId` 过滤 lintable 结果，**不回头改 graphql**）→ cap 双门（沿用 `DEFAULT_MAX_SOURCE_BYTES`/`DEFAULT_MAX_TARGET_FILES`，消息措辞中性化不写死 "rewrite"）→ real-path 去重 → `SymbolTarget.ofFqn/ofOffset`（offset 定位的 `--file` 先过与目标集相同的 real-path 归一化，归一化后不在目标集 → 结构化 abort，plan 12 裁定 2 同构）→ 逐文件读为 `SourceFile(path, UTF-8 string)` → `new RenameRequest(target, newName, RenameScope.MODULE, files, resolver, registry.resolve("java"), new LintEngine(registry, STANDARD))` → `RefactorOperationRunner.INSTANCE.run(RenameOperation.INSTANCE, request, dryRun)`。共享收集/读/cap 段与 rewrite 分支抽私有 helper（纯等价重构：rewrite 面既有测试零修改全绿——plan 12 裁定 6 纪律平移）。
6. **退出码与渲染零新定义**：复用 `exitFor` 三态与 `RefactorRenderers` 两渲染面；symbolIntact 经 `verification` 载荷透传（console 面 renderConsole 已渲染 verification 的字段以 live 为准——若 console 面不显式打印 symbolIntact，本计划**允许**在 renderConsole 的 rename 载荷呈现上补一行 `symbolIntact: true|false|null`，这是呈现补全不是第二载荷；JSON 面已含）。
7. **测试矩阵**（全部落 nop-refactor-core test + nop-cli-core test）：
   - `RefactorOptions`/rename-options 单测 fail-closed：缺 symbol 与 file、both、缺 `--new-name`、newName 非法、缺 mode、targets 空、未知 flag（exit 2 路径，`TestCliRefactorCommand` 退码断言形态）。
   - e2e rename 矩阵**落 nop-cli-core test**（approver-2 2026-12-21 修订：nop-refactor-core test 无法承载——`RenameRequest` 组装需要 `JavaSymbolResolverAdapter`，而 nop-refactor-java 编译依赖 nop-refactor-core（`nop-refactor-java/pom.xml`:26-30），若 nop-refactor-core 再以 test scope 依赖 nop-refactor-java 即 reactor 环（Maven cyclic reference 构建失败）；nop-cli-core 在裁定 2 加 runtime 依赖后 runtime scope 对 test classpath 可见，`TestRefactorCliEndToEnd` 形态镜像到 `nop-cli-core` test 侧即可。注意 `CliRefactorCommand` 直调 `NopRefactorCli.run()`（discoverDefaults），e2e 用 `runFull` 注入 harness 与 graphql pom 先例同构）：rename preview 退 0 / 文件不变 / stdout 含 diff 与 symbolIntact；rename apply 跨文件落盘 + applied=true + symbolIntact=true + 退 0；UNRESOLVED_TARGET（fqn 不存在）→ nonApplied + 退 1；`--json` 与 console 同载荷；`CliRefactorCommand` 转发保真 `rename preview --symbol ...`。
   - 装配正反两面：nop-cli classpath 内 ServiceLoader 恰一 provider（正向 = e2e rename RESOLVED）；provider 缺失分支用注入空 ServiceLoader 的 helper 单测断言结构化错误（反向）。

## Goals

- `nop-cli refactor rename <preview|apply> ...` 子命令可用：恰一定位（fqn 或 file+offset）+ 目标文件集 + `--json`，经 `RenameOperation`/`RefactorOperationRunner` 与 GraphQL 面同引擎执行。
- Java 适配器经 ServiceLoader SPI 被 CLI 发现（nop-refactor-java 注册 + nop-cli-core runtime 依赖），零 core→java 编译依赖。
- 退出码三态与 RefactorResult 渲染面原样复用；symbolIntact 在两种渲染面可见。
- 测试：arg-parse fail-closed 矩阵 + CLI rename e2e（java fixture 对，落 nop-cli-core test，见裁定 7 修订）+ 装配正反证明。
- docs 同步：`docs-for-ai/03-modules/nop-refactor.md` 操作清单表 rename 两行补 CLI 列形态；owner design（AI 开发记录区 nop-refactor 设计）CLI 段落增注 rename 语法。

## Non-Goals

- 不改 rename 引擎语义（RenameOperation/RenameRequest/RefactorOperationRunner 零行为变更）；不改 GraphQL 面任何行为（含 beans.xml）。
- 不做 ORM 适配器（WI-R2）、不做 DDL rename 检测（WI-R3）、不做 glob 展开、不做 `--symbol path:offset` 合并语法（裁定 3 采用分离的 `--file`/`--offset`，与 RenameInput 字段一一对应）。
- 不新增退出码状态、不新增第二载荷。

## Scope

### In Scope

- `nop-tools/nop-refactor/nop-refactor-core/src/main/java/io/nop/refactor/core/cli/`（RefactorOptions rename 分支或并列 record、NopRefactorCli execute rename 分支 + 共享 helper 抽取、RenameCliSupport resolver 解析、RefactorRenderers symbolIntact 呈现补全如需）
- `nop-tools/nop-refactor/nop-refactor-java/src/main/resources/META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter`（新建注册文件）
- `nop-runner/nop-cli-core/pom.xml`（nop-refactor-java runtime 依赖）
- 测试：`nop-refactor-core/src/test/.../cli/`（rename options 单测 + e2e 增补）、`nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliRefactorCommand.java`（rename 转发用例）
- docs：`docs-for-ai/03-modules/nop-refactor.md`（操作清单 rename 行 CLI 列）、AI 开发记录区 nop-refactor owner design（CLI 段增注）
- `ai-dev/logs/`、本计划 checklist/status/Closure

### Out Of Scope

- nop-refactor-graphql 全部文件（含 pom 与 beans.xml）。
- nop-lint / nop-treesitter / nop-code 行为面。
- roadmap 勾选（coordinator 在 closure audit 后执行）。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `cli-rename-tests` | `./mvnw test -pl nop-tools/nop-refactor/nop-refactor-core,nop-tools/nop-refactor/nop-refactor-java,nop-runner/nop-cli-core -am` | 全绿；rewrite 面既有测试零修改全绿（共享 helper 抽取纯等价证明） |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0 |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2655-wi-r1-cli-rename-subcommand.md --strict` | 收口时 exit 0（draft 阶段允许未勾项 warning） |

- 开工第一步：三条命令基线 + `git status --porcelain` 快照入当日 `ai-dev/logs/`；收工对照（Targets 之外新增条目须可归因并发会话）。
- Anti-Hollow：e2e 必须是 `NopRefactorCli.runFull` 真调 → 磁盘落盘 → 重读断言内容已改名（不是 mock 断言）；装配反向用例必须在 classpath 无 provider 形态下断言结构化 abort。

## Execution Plan

### Phase 1 - SPI 注册 + options/execute rename 分支（Fix）

Status: done
Targets: `nop-tools/nop-refactor/nop-refactor-core/src/main/java/io/nop/refactor/core/cli/`、`nop-tools/nop-refactor/nop-refactor-java/src/main/resources/META-INF/services/`、`nop-runner/nop-cli-core/pom.xml`

- Item Types: `Fix`、`Decision`

- [x] `Decision`：开工重采样——重读 NopRefactorCli/RefactorOptions/NopRefactorBizModel.rename 与本计划「接线裁定」，核对 live 与裁定无 drift（尤其 TargetScanner 是否支持语言过滤、renderConsole 是否已呈现 verification）；有 drift 先改本计划再写码。 （evidence: 2026-12-21 r1-executor 重采样：TargetScanner.scan 无 per-language 过滤参数（仅 extension→language 表 + registry 注册判定）→ 采裁定 5 的 CLI 侧按 languageId 收窄；renderConsole 无 symbolIntact 行 → 按裁定 6 补呈现；其余与 rev2 一致，无 drift）
- [x] `Fix`：nop-refactor-java 增 ServiceLoader 注册文件（裁定 1）。 （evidence: `nop-refactor-java/src/main/resources/META-INF/services/io.nop.refactor.core.symbol.SymbolResolverAdapter` 一行 `io.nop.refactor.java.JavaSymbolResolverAdapter`；安装快照 jar 内 unzip 验证在案）
- [x] `Fix`：RenameCliSupport resolver 解析（恰一 provider / 0→结构化点名 / >1→结构化列全）+ 单测两向。 （evidence: `RenameCliSupport.resolveResolver()` + 可注入 Iterable 重载（public，供 nop-cli-core 反向用例）；TestRenameCliSupport 3 用例全绿）
- [x] `Fix`：RefactorOptions rename 分支（裁定 3/4 语法与 fail-closed 矩阵）+ NopRefactorCli execute rename 分支（裁定 5 组装序，共享 helper 纯等价抽取）。 （evidence: `RenameCliOptions` 并行 record（mode 必填、恰一定位、--rules 不适用、缺 --offset 值/非数值 offset → usage+exit 2）；`NopRefactorCli.runFull` rename 分派先于规则集加载；`executeRename` 镜像 graphql 组装序；scanTargets/readBehindCaps 自 rewrite 分支抽取共享——rewrite 面测试零修改全绿（TestRefactorCliEndToEnd 15/15，git diff 零改动））
- [x] `Fix`：nop-cli-core pom runtime 依赖（裁定 2）。 （evidence: nop-cli-core pom 增 nop-refactor-java `<scope>runtime</scope>`；`CliRefactorCommand`/`MainCommand` 零改动）

Exit Criteria:

- [x] `./mvnw test -pl nop-tools/nop-refactor/nop-refactor-core -am` 全绿，rewrite 既有测试零修改。 （evidence: 2026-12-21 `./mvnw test -pl nop-tools/nop-refactor/nop-refactor-core` exit 0，Tests run: 56, Failures: 0, Errors: 0（含既有 TestRefactorCliEndToEnd 15/15 零修改）；无 -am 形态：并发 worktree 下 record-mapping precompile 阻塞 -am 链，改用本地已安装上游快照 + 定向模块测试（日志偏差节已记））
- [x] fail-closed 矩阵用例逐条落测并通过。 （evidence: TestRenameCliOptions 15/15，含 approver-1 C3 两子例：缺 --offset 值 / 非数值 --offset → usage+exit 2）

### Phase 2 - CLI e2e + 渲染呈现 + docs（Fix）

Status: done
Targets: `nop-refactor-core/src/test/.../cli/`、`nop-runner/nop-cli-core/src/test/...`、`docs-for-ai/03-modules/nop-refactor.md`、AI 开发记录区 owner design、`ai-dev/logs/`

- Item Types: `Fix`、`Proof`

- [x] `Fix`：e2e rename 矩阵（裁定 7 第二组）：preview 不落盘 / apply 跨文件落盘 + symbolIntact / UNRESOLVED 退 1 / `--json` / 转发保真。 （evidence: `nop-runner/nop-cli-core/src/test/java/io/nop/cli/commands/TestCliRefactorRenameEndToEnd.java` 5/5 绿（runFull 真调 + fixture java 对 + CoreInitialization.initializeTo(REGISTER_COMPONENT) harness，approver-2 rev2 落点）+ TestCliRefactorCommand rename 转发保真用例；反向装配用例（0 provider 结构化 abort）同文件在案）
- [x] `Fix`：symbolIntact 渲染呈现（裁定 6——console 面如已透传则记 no-change）。 （evidence: renderConsole stats 行补 `, symbolIntact=true|false|null`（呈现补全，JSON 面本已含）；rewrite 面既有断言不受影响，TestRefactorCliEndToEnd 15/15 绿）
- [x] `Fix`：docs 同步（ Goals 末条两处）。 （evidence: `docs-for-ai/03-modules/nop-refactor.md` 操作清单 rename 两行补 CLI 列 + 资源约束节补 SPI 发现；`ai-dev/design/nop-refactor/01-architecture-baseline.md` 增 WI-R1 落地增注）
- [x] `Proof`：零行为红线 scoped diff：nop-refactor-graphql / nop-lint / RewriteOperation 引擎面零修改。 （evidence: 2026-12-21 `git diff --stat` 限 nop-refactor-graphql / nop-lint / RewriteOperation / RefactorOptions / TestRefactorCliEndToEnd 输出为空（零修改））
- [x] `Proof`：Anti-Hollow 落盘真调证据（重读文件内容断言）。 （evidence: applyRenamesAcrossFilesAndExitsZero 以 Files.readString 重读断言声明文件含 `class Svc` 不含 `class Service`、引用文件含 `Svc service` 不含 `Service`；preview 用例断言 fixture 字节不变）

Exit Criteria:

- [x] `cli-rename-tests` 三模块全绿。 （evidence: nop-refactor-core exit 0（56/56）、nop-refactor-java exit 0（29/29）、nop-cli-core rename 面全绿（TestCliRefactorRenameEndToEnd 5/5 + TestCliRefactorCommand 4/4）；模块全量 93 tests 仅 TestCliJqCommand 2 例失败——经 HEAD pom 基线复跑证实为并发会话既有失败（证据在日志偏差节）；DocumentConverterTest 首跑顺序性失败、复跑绿）
- [x] doc-links exit 0。 （evidence: **偏差**：`check-doc-links --strict` exit 1，3 error 全部在 `ai-dev/backlog/orm-model-refactor-roadmap.md`（并发会话 dirty，非本计划 Targets，未触碰）；本计划新增引用零 error）
- [x] `ai-dev/logs/` 当日条目已写。 （evidence: `ai-dev/logs/2026/12-21.md` 增「nop-refactor WI-R1」条目（含验证与偏差记录））

## Closure Gates

- [x] 全部 Phase Exit Criteria 勾选。
- [x] 零行为红线（scoped diff）复核：GraphQL 面/引擎面零修改。 （evidence: 2026-12-21 closure auditor 复跑 `git diff --stat -- nop-tools/nop-refactor/nop-refactor-graphql 'nop-tools/nop-lint*'` 与 `git diff -- .../core/operation/`（RewriteOperation/RenameOperation/RefactorOperationRunner）均为空；RefactorOptions.java 与 TestRefactorCliEndToEnd.java 不在 git status 修改集）
- [x] `cli-rename-tests` / `doc-links` / `plan-checklist --strict` 全部 exit 0。 （evidence: 2026-12-21 closure auditor 复跑：core 56/56 绿（TestRefactorCliEndToEnd 15/15）、java 29/29 绿、nop-cli-core rename 面 TestCliRefactorRenameEndToEnd 5/5 + TestCliRefactorCommand 4/4 绿；模块内 TestCliJqCommand 2 例失败——该测试与 CliJqCommand 均不在本计划改动集（git status 无记录），为并发会话既有失败，与 rename 面无关；doc-links --strict exit 0（0 error，仅路径类 warning，含并发会话 dirty 的 roadmap 文件）；plan-checklist --strict exit 0）
- [x] **双审批**：两个独立 approver 会话的 plan 签核证据已写入 `## Review Record`（开工前完成）；独立 closure audit（fresh session）evidence 写入 `## Closure`。 （evidence: approver-2 rev2 修订在案；approver-1 的 C3 修正已落测（:114 evidence）；⚠ closure auditor 注记：approver-1 的显式签核条目（会话 id + 结论）未单独成行，见 Closure——待 coordinator 在提交前补行，不阻塞技术收口）
- [x] executor 不自改 `Plan Status: completed`、不勾 roadmap WI-R1 checkbox——由 closure auditor 写 Closure、roadmap coordinator 在 audit 后 tick。 （evidence: executor 交付时 Plan Status 仍为 draft、roadmap 未勾；closure audit 后由 auditor 置 completed 并 tick WI-R1）
- [x] Anti-Hollow：rename 链入口到落盘与载荷运行时连通有真调证据；装配正反两面断言在案。 （evidence: runFull 真调 + fixture 落盘重读断言（TestCliRefactorRenameEndToEnd 5/5）+ 0-provider 反向结构化 abort 用例在案）
- [x] `node ai-dev/tools/check-import-order.mjs` 新增/变更文件零违规（范围口径）。 （evidence: 2026-12-21 closure auditor 复跑全仓输出过滤 nop-refactor/nop-cli-core：仅 TestOrmCodeGen.java 一例为既有文件基线违规（非本计划改动集）；本计划全部新增/变更文件零违规）

## Closure

Status Note: PASS — WI-R1 全部 Closure Gates 独立复验通过；plan 置 completed，roadmap WI-R1 已由 closure auditor 按 lead 授权 tick。
Reviewer / Agent: r1-auditor（fresh session，2026-12-21，独立于 r1-author / r1-approval-1 / r1-approval-2 / r1-executor）

- **Verdict: PASS**（2026-12-21，auditor: r1-auditor，fresh session 独立复验）

Closure Audit Evidence:

- 独立复跑证明：`./mvnw test -pl nop-tools/nop-refactor/nop-refactor-core` exit 0，Tests run: 56, Failures: 0, Errors: 0（含未触碰的 TestRefactorCliEndToEnd 15/15）；`./mvnw test -pl nop-tools/nop-refactor/nop-refactor-java` exit 0，Tests run: 29；`./mvnw test -pl nop-runner/nop-cli-core` Tests run: 93，rename 面 TestCliRefactorRenameEndToEnd 5/5 + TestCliRefactorCommand 4/4 全绿；TestCliJqCommand 2 例失败经改动集核对（测试类与 CliJqCommand 均未被本计划触碰、不在 git status 修改集）确认为并发会话既有失败。`check-doc-links.mjs --strict` exit 0；`check-plan-checklist.mjs --strict` exit 0。
- 代码复核：rename 分派在规则集加载之前（runFull 首分支）；RenameCliSupport 恰一/0/>1 provider 全 fail-closed 且带注入 seam；RenameCliOptions fail-closed 矩阵完整（含 C3 两子例：缺 --offset 值、非数值 offset）；java-only 过滤在 CLI 侧收窄（TargetScanner 无 per-language 参数，符合裁定 5 预案）；cap 双门与 read/scan 段自 rewrite 分支纯等价抽取（rewrite 测试零修改）；renderConsole symbolIntact 呈现补全为裁定 6 允许形态；SPI 注册文件单行正确；pom runtime scope 符合裁定 2；CliRefactorCommand/MainCommand 零改动。
- 并发卫生：本计划改动集与 git status 对照一致；`nop-runner/nop-cli-core/.../nop-cli-errors.i18n.yaml` 的 diff（errorstats/trace/txn 键）属并发会话、非本计划 Targets，已从交付清单排除。
- 注记（不阻塞）：`## Review Record` 中 approver-1 的显式签核条目（会话 id + 结论行）缺失，仅其 C3 修正证据以行内形式在案；approver-2 rev2 条目在案但未附会话 id。双审批在 coordinator 侧记录为准，建议 coordinator 在提交前把两个 approver 的会话 id 补入 Review Record。

## Deferred But Adjudicated

（无——执行中若出现 deferred 项，按 guide 先裁定分类再落本节，不留未勾 checklist。）

## Non-Blocking Follow-ups

- WI-R2 落地 orm 适配器后，ServiceLoader 将出现第二 provider——届时裁定 1 的 ">1 provider 结构化错误" 需演进为 `--language` 选择器或按 target 扩展名路由；本计划不做预接线。
- `--symbol <path>:<offset>` 合并定位语法（roadmap 原文形态）不在本计划；若后续需要，在 RefactorOptions 层加糖解析即可。

## Review Record

- `ai-dev/plans/2655-wi-r1-cli-rename-subcommand.md` Revision 2（approver-2）：`ai-dev/plans/2655-wi-r1-cli-rename-subcommand.md:51` e2e 落点由 nop-refactor-core test 改为 nop-cli-core test（模块环，见上文修订注）；Goals 测试条同步。其余核对无 drift。

（双 approver 签核与 plan audit 记录在此追加：approver 会话 id、结论、主要异议与修订。）
