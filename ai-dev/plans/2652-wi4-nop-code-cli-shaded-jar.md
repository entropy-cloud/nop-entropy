---
mission: nop-analysis-capabilities
work-item: M1-WI4
verify: [check, test, package, jar-inputs, jar-verify, process-smoke, import-order, doc-links, hollow-scan, plan-checklist]
---

# 2652 WI4 shaded jar 交付与进程级测试

> Plan Status: completed
> Last Reviewed: 2026-12-20
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M1-WI4，L37；依赖 WI2 + WI3，L93-L94）；`ai-dev/design/nop-code/nop-code-cli-design.md`（§3.1 模块/坐标/运行时依赖/打包合并，§3.2 进程模型与 Bootstrap，§3.7 测试契约）；`ai-dev/plans/00-plan-authoring-and-execution-guide.md`（格式与收口规则）
> Related: `ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md`、`ai-dev/plans/2643-wi2-nop-code-cli-index-export.md`、`ai-dev/plans/2647-wi3-nop-code-cli-graph-symbol.md`（均 completed）；`ai-dev/plans/2633-wi10-nop-code-export-contract.md`（导出契约 owner，completed）

## Purpose

把 nop-code-cli 从“可在 classpath 上测试的命令面”推进到“可分发的 shaded 单 jar 且能被真实进程验证”：按 `nop-code-cli-design.md` §3.1 生成入口为 `io.nop.code.cli.NopCodeCliMain` 的单个 jar，保留 `_vfs/**`、合并 `META-INF/services/**`、根 `application.yaml`/`logback.xml` 只保留 CLI 自己的副本，并把重复 `_vfs` 检查做成真正会失败的门禁；按 §3.2/§3.7 用 `java -jar` 进程覆盖 version/help 与一次跨进程 `index` + `export` 往返。

本计划只承载 roadmap M1-WI4。导出格式契约（集合清单、字段白名单、版本兼容断言）归 WI10；CLI 使用文档与路由归 WI12；索引/图/符号命令语义归 WI2/WI3。

## Current Baseline

2026-12-20 在 /Users/abc/app/nop-entropy 采样（该路径是指向 /Volumes/data2/app/nop-entropy-wt/nop-entropy-master 的 symlink；分支 master，修订时 HEAD `37d1caa514`）。路径相对仓库根；并发会话会让行号漂移，执行时以内容为准。

- **Roadmap 状态**：WI1、WI2、WI3 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:34-:36）；WI4 为 `[ ]`（:37，M1 分组 :32），deps 只有 WI2 + WI3（:37、:93-:94）。`## Rules` :125-:135 规定状态只在 Work Item Status 的 checkbox 维护，且每个 WI 由独立 plan 承载（:130）。
- **模块已存在**：`nop-code/pom.xml`:34 登记 `nop-code-cli`；`nop-code/nop-code-cli/pom.xml` 只有依赖，没有 `<build>` 段（文件在 :86 结束），因此当前没有 `maven-shade-plugin`、没有 `Main-Class` 清单项、没有 shaded 产物。
- **当前普通 jar 不可执行**：`nop-code/nop-code-cli/target/nop-code-cli-1.0.0-SNAPSHOT.jar` 的 manifest 只有 `Manifest-Version`/`Created-By`/`Build-Jdk-Spec`，没有 `Main-Class`、没有 `Implementation-Version`，jar 内没有 `_vfs/`、没有依赖类。`java -jar` 现在必然失败。
- **入口与版本语义**：`nop-code/nop-code-cli/src/main/java/io/nop/code/cli/NopCodeCliMain.java`:18-:36 是进程入口（`main` 调 `System.exit(run(argv))`）；`.../NopCodeCliVersionProvider.java`:10-:17 从 `NopCodeCliMain.class.getPackage().getImplementationVersion()` 取版本，manifest 缺失时回退 `dev`。`.../src/test/java/io/nop/code/cli/TestNopCodeCliSkeleton.java`:42-:48 因而断言 classpath 运行时输出 `nop-code dev`；shaded jar 必须输出真实项目版本，这两层不矛盾。
- **设计契约（owner）**：`ai-dev/design/nop-code/nop-code-cli-design.md`:12 规定 shaded uber-jar 交付；:38-:41 固定坐标、入口、命令名与 `finalName=nop-code`、`_vfs` 保留、`ServicesResourceTransformer`；:58-:61 规定根配置排除、`_vfs` 重复只允许 `_module`、shade 默认 first-wins 的打包检查；:63-:89 是进程 bootstrap；:203-:213 是测试契约（:213 明确进程级冒烟运行 shaded jar，`--version`/`--help` 为 0，并做一次临时库上的 `index` + `export`）；:215-:231 是构建/测试命令。
- **Shade 先例（只读）**：`nop-kernel/nop-kernel-cli/pom.xml`:76-:114 使用 `ServicesResourceTransformer` + `ManifestResourceTransformer` 并排除签名文件；`nop-tools/nop-ib/pom.xml`:68-:101 使用 `finalName=nop-ib`、target 内 dependency-reduced pom、Services transformer 与签名过滤；`nop-tools/nop-git/nop-git-cli/pom.xml`:54-:90 使用 Manifest transformer 与签名过滤。没有先例实现 `_vfs` 重复守卫。
- **Shade 对重复资源是 first-wins**：对未转换资源，maven-shade-plugin 3.5.x 的 `DefaultShader` 用路径集合去重，重复路径只在 DEBUG 日志里提示后丢弃（本计划钉 3.5.1；对本地 3.5.x jar 做 `javap` 核实同一逻辑）。因此设计 :61 字面描述的“扫描 shaded jar 查重复”在输出侧不可观测；必须扫描 shade 的输入集，并对输出做“每路径单份”的补充断言。这是当前真实的设计/验证缝隙，不是假想风险。
- **运行时 VFS 规则**：`nop-kernel/nop-core/src/main/java/io/nop/core/CoreConfigs.java`:235-:236 的 `nop.core.resource.check-duplicate-vfs-resource` 缺省 true；`docs-for-ai/02-core-guides/vfs-and-resource-resolution.md`:9、:110、:251-:252 明确 `_module` 是唯一允许重复的零字节标记。CLI 自己的 `.../src/main/resources/application.yaml`:12-:15 已设置 `include-current-project-resources=false` 与 `dir-override-vfs: ""`；`.../TestNopCodeCliBootstrap.java`:110-:115 在容器内断言这两个值，但“真实 cwd 含 rogue `_vfs`”只能在独立进程里验证（`ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md`:188、:255 已把它交给 WI4）。
- **根配置合并风险**：CLI 自己带根 `.../src/main/resources/logback.xml`:1-:22 与 `application.yaml`:1-:15；仓库内其他模块也有根 `logback.xml`（例如 `nop-core-framework/nop-log/nop-log-logback/src/main/resources/logback.xml`）。独立 review 在 2026-12-20 核对当前 runtime 闭包没有依赖侧的根 `application.yaml`/`logback.xml`，因此不能用 `*:*` 全局过滤器把 CLI 自己的副本也排除；正确做法是枚举输入，若出现依赖侧同名项只排除该 artifact，并用测试守住未来新增。
- **既有测试基线**：`nop-code/nop-code-cli/target/surefire-reports` 的现存报告合计 124 tests、0 failures/errors（artifact 基线，非本次新跑）；`.../TestCodeCliExportE2E.java`:38-:65 是 `@NopTestConfig` 与 `@BeforeEach` 建索引，导出断言从 :66 起；它覆盖容器内 `index` → `export`，但没有覆盖 `main`/`java -jar`。工具基线（起草/修订时实跑）：`check-import-order` 48 files / 0 errors；`scan-hollow-implementations` 22 main files / 0 findings；`check-doc-links --strict` 5150 files / 0 issues。
- **nop-ib 与 Maven 基线**：起草时未运行 `check`/`test`/`package`（共享队列与耗时），由 executor 开工第一步重采样并写入当日 log。任何 pom 变化后必须先 `~/nop-ib/bin/ib-run model refresh`，否则快路径结论失效。
- **工作树**：`git status --porcelain=v1` 在修订采样时为 143 条并发改动（含 nop-code-service、ai-dev/plans、docs-for-ai、nop-tools 等）。本计划只允许改 Targets 列出的文件，禁止清理、重排或提交其他会话的改动。
- **计划编号**：本计划编号 2652；首次写入前复核 ai-dev/plans 递归最大四位编号为 2651，2652 空闲。编号跨 roadmap 共享、允许同号并存，引用必须用完整文件名。

## Goals

- `nop-code/nop-code-cli/pom.xml` 增加 shade 执行，产出可 `java -jar` 的单个 jar；入口类、命令名、坐标与 `finalName=nop-code` 符合 design §3.1。
- Shaded manifest 携带真实 `Implementation-Version`；`--version` 输出 `nop-code <project.version>`（不是 `dev`），`--help` 可用。
- `_vfs/**` 完整保留；除零字节 `_module` 外没有重复 `_vfs` 路径；`META-INF/services/**` 为输入并集；根 `application.yaml`/`logback.xml` 只保留 CLI 自己的副本。
- 重复 `_vfs` 检查在 shade 输入集上运行并且会真实失败；只扫描输出 jar 的假检查被明确拒绝。
- 纯判定逻辑有单元测试；真实 jar/输入集由显式 IT 验证；缺失 jar 时测试失败而不是跳过。
- 进程级冒烟用 `java -jar`：version/help；临时 H2 文件库上的两进程 `index` + `export` 往返；含 rogue `_vfs` 的 cwd 下仍正常；负向对照证明第二进程确实读取了第一进程的持久化状态。
- 不改变现有命令语义、导出器、DTO 或正常 classpath 测试的行为。

## Non-Goals

- 导出格式契约的完整断言（集合清单、字段白名单、`FORMAT_VERSION` 兼容责任、split manifest 细节）归 WI10，本计划只断言往返所需的最小身份与“非空 symbols”。
- CLI 使用文档、`docs-for-ai/INDEX.md` 路由、`source-anchors` 与 `module-groups` 登记归 WI12。
- 新代码分析语言、边类型、图算法、查询语义；修改 `ICodeIndexService`、`ICodeIndexExporter`、`GraphExporter` 或任何 DTO。
- 扩展 `nop-cli-core` 或 `nop-ib`；服务器模式（HTTP/GraphQL/MCP、Quarkus/Vert.x、端口、`serve`）；native image。
- 真实 MySQL 数据源冒烟；两个进程同时打开同一 H2 库的锁竞争冒烟（本计划只做顺序的两进程往返，并发锁语义属部署验证）。
- 提交、勾选 roadmap、清理或重排工作树中其他会话的未提交变更。

## Scope

### In Scope

- `nop-code/nop-code-cli/pom.xml`：shade 执行、manifest、filters、services transformer 及必要的测试运行配置。
- `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`：纯判定单元测试、jar 布局 IT、进程级冒烟 IT。
- 条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`：只在实现暴露契约措辞需要修正时更新（重复 `_vfs` 检测面、版本 manifest、测试分层）。
- 本计划文件与执行当日的 `ai-dev/logs/{year}/{month}-{day}.md`。

### Out Of Scope

- 其他模块与工作树中无关的未提交变更。
- nop-code-service / nop-code-api / nop-code-core / nop-graph 的语义、字段或算法变更；发现缺陷时只登记证据并回报 coordinator，由 successor plan 处理。
- WI10、WI12 的交付物。
- 并发进程编排、MySQL、H2 双进程锁竞争。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `check`（主门，nop-ib） | `~/nop-ib/bin/ib-run check -pl nop-code-cli --force --json` | 按下方 Verify Gate Rule 判定；服务不可达先 `~/nop-ib/bin/start.sh`；`fallback.reason` 非 null 时记录并裁定是否可接受 |
| `test`（显式全模块套件，nop-ib） | `~/nop-ib/bin/ib-run test -pl nop-code-cli --force --json` | 按下方 Verify Gate Rule 判定 |
| `package`（jar 产物） | `./mvnw -o -pl nop-code/nop-code-cli -am -Dmaven.test.skip=true package` | exit 0；nop-code/nop-code-cli/target/nop-code.jar 存在；manifest 含入口与真实版本。测试不在此处编译或运行（`check`/`test` 拥有测试门禁） |
| `jar-inputs`（shade 输入清单） | `~/nop-ib/bin/ib-run classpath --module nop-code-cli --scope runtime --format raw --json > nop-code/nop-code-cli/target/runtime-classpath.json` | exit 0；stdout 是终端 job snapshot；payload 是 ClasspathCommand 的 JSON 内容，IT 直接读 payload.entries（仅在 payload 为字符串时防御性 parse），entries 非空且每个路径存在。这是 `jar-verify` 的唯一输入来源，不用 surefire test classpath 代替 |
| `jar-verify`（打包不变量） | `~/nop-ib/bin/ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarLayoutIT --force --json` | 按 Class-Mode Result Rule 判定；读取 package 的 jar 与 jar-inputs 的 entries；任一缺失或违反 `_vfs`/services/根配置规则即失败 |
| `process-smoke`（进程级） | `~/nop-ib/bin/ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarProcessIT --force --json` | 按 Class-Mode Result Rule 判定；用 java -jar 覆盖 version/help、rogue `_vfs` cwd、两进程 index+export 往返与负向对照 |
| `import-order` | `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` | exit 0（起草基线：48 files / 0 errors） |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0、0 errors；本计划不得新增 warning |
| `hollow-scan` | `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` | exit 0（起草基线：22 main files / 0 findings） |
| `plan-checklist` | `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2652-wi4-nop-code-cli-shaded-jar.md --strict` | draft 阶段记录报告与退出码；关闭前的要求见 `## Closure Gates`（Closure Evidence 写入后 exit 0） |

- **构建入口规则**：AI/子 agent 的日常编译与测试一律走 nop-ib（AGENTS.md Commands；`docs-for-ai/02-core-guides/incremental-build.md`）；`./mvnw` 只用于模块诊断、离线复现与最终打包。
- **执行顺序**：`package` → `jar-inputs` → `jar-verify` → `process-smoke`。后三者依赖前者的产物；不得用旧 target 产物冒充本次结果。
- **Verify Gate Rule（`check`/`test` 的唯一判定；所有 Phase、Closure Gates 与报告共用）**：
  1. exit 0 = green。
  2. 非 0 时，只有同时满足 (a) 完整失败集合（用例 Class#method + 编译错误位置）⊆ 开工第一步重采样并写入当日 log 的基线、(b) 本计划新增/修改的文件没有引入新失败、(c) coordinator 在 `## Closure` 记录裁定，才是 **baseline-attributed residual**。它不是 green，报告中不得写“通过”。
  3. 其它非 0 一律 blocking：停下、回报，不扩大排除列表。
- **基线重采样（开工第一步，任何改动之前）**：用带 `--force` 的 `check` 与 `test`（不吃绿缓存），把各自的 Tests run/Failures/Errors/Skipped 与失败用例完整 Class#method 集合写入执行当日的 `ai-dev/logs/{year}/{month}-{day}.md`。后续只相对这份记录判定，不沿用本计划或其他计划的旧数字。
- **新失败裁定**：先确认是否为本计划新测试的全局配置泄漏（每例恢复系统属性、单独跑新测试类、必要时临时移走新测试文件复跑）；移走后仍复现 → 记为与环境/并发相关的失败交 coordinator 裁定，不得自行扩大排除列表；移走后消失 → 视为本计划缺陷，必须在本计划内修复。
- pom 变更后先 `~/nop-ib/bin/ib-run model refresh`；nop-ib 服务不可达时先 `~/nop-ib/bin/start.sh`。离线 `./mvnw -o` 解析失败时记录完整错误并回报，不静默去掉 `-o` 或改用别的模块。
- `ShadedJarLayoutIT` / `ShadedJarProcessIT` 的命名刻意避开 surefire 默认 include，因此常规 `test` 不派发它们；nop-ib 的显式类模式 `test --class nop-code-cli:<FQCN>` 会绕过该名字过滤，并让 JUnit worker 以模块 basedir 为 cwd 运行。`--class` 的值必须是全限定类名：nop-ib 把它原样交给 JUnit `DiscoverySelectors.selectClass`，不做 simple-name 解析。找不到类或 run = 0 时必须失败，不允许靠“没有匹配”变绿。
- **Class-Mode Result Rule（`jar-verify`/`process-smoke` 共用）**：终端快照的 payload 可能是单个 JSON object，也可能是 JSON 序列（compile summary、`{"compiled":true}`、TestReporter report 等逐行 JSON）；IT 必须按 object-or-sequence 解析并展平，找到 `module=nop-code-cli` 且 `selected` 含该 FQCN 的元素，断言 `ok=true`、`run>0`、`failed=0`、`errors=0`、`skipped=0`、`cached=false`。
- `package` 与测试门分开：`./mvnw ... -am -Dmaven.test.skip=true package` 只负责 reactor 内打包出 jar（不编译也不运行测试）；测试由 nop-ib 的 `check`/`test` 与两个显式 `--class` 调用负责，避免“package 先跑测试、基线失败又宣称 exit 0”或上游 test-compile 失败阻断 jar 的自相矛盾。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本计划没有 active mission JSON，不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。

## Execution

- Executor: executor-cli-shaded-jar
- Draft author: draft-wi4-cli-plan
- Draft review: accepted（独立 reviewer `review-wi4-cli-plan`；round 1：5 blocking；round 2：1 blocking；round 3 accepted，2026-12-20）
- Coordinator note（协调者说明）：roadmap 的 Work Item Status 勾选与最终验收由 roadmap coordinator 在独立 closure audit 之后串行负责。executor 只改各 Phase Targets 列出的文件，每日 log 单点追加，不提交、不清理无关变更、不触碰其他会话的未提交工作，也不自行把 Plan Status 改为 `completed`。WI4 以 WI2 + WI3 为前置（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md`:37、:93-:94），完成后应尽快回报。
- **共享工作树越界证明（每个 Phase，统一格式）**：Phase 开工前运行 `git status --porcelain=v1 | sort` 写入 _tmp/2652-<phase>-before.txt，结束时同法生成 after 并 diff。定义 allowed(Phase N) = Phase N 的 Targets（目录即其下全部文件）∪ 本计划文件 ∪ 执行当日的 `ai-dev/logs/{year}/{month}-{day}.md`；断言 (after − before) − allowed(Phase N) = ∅。before 中已有的条目（含其他会话的改动）原样保留；窗口内无法归因的新条目必须停下回报，不得清理。`target/` 等 gitignored 构建产物不属于 status 判定对象。

## Execution Plan

> 未创建的交付路径按仓库惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。
>
> 每个 Phase 的 Exit Criteria 必须在该 Phase 结束时即可判定：不把后续 Phase 的测试当作当前 Phase 的验证。

### Phase 1 - Shade 执行、入口清单与可运行 jar

Status: completed
Targets: `nop-code/nop-code-cli/pom.xml`; `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`; 条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`

- Item Types: `Decision | Feature | Proof`

- [x] `Decision`（交付坐标与产物名）：按 design §3.1 保持坐标 `io.github.entropy-cloud:nop-code-cli:1.0.0-SNAPSHOT`、父 `nop-code`、入口 `io.nop.code.cli.NopCodeCliMain`、命令名 `nop-code`、shade `finalName=nop-code`；交付物是 nop-code/nop-code-cli/target/nop-code.jar，不是 nop-code-cli-*-shaded.jar。单 jar 交付（`shadedArtifactAttached=false`）与 dependency-reduced pom 的处理（`false` 或落到 target）二选一并记录理由，避免污染模块根 pom。裁定记入当日 log。
- [x] `Decision`（不重写依赖语义）：不启用 `minimizeJar`（Nop IoC/XLang 有反射与 VFS 装载，最小化会静默丢运行期类），不做 package relocation；过滤器不得排除 `_vfs/**`。maven-shade-plugin 显式钉 3.5.1（nop-ib 先例；根 pom 的 3.1.1 不在本机仓库），理由记入当日 log。
- [x] `Decision`（版本资源）：shaded manifest 必须携带 `Implementation-Version=${project.version}`；`--version` 输出 `nop-code <project.version>`。classpath 运行没有 manifest 时仍是 `dev`，`TestNopCodeCliSkeleton` 的既有断言保持有效。裁定记入当日 log。
- [x] `Feature`（shade 执行）：在 `nop-code/nop-code-cli/pom.xml` 增加 `maven-shade-plugin` package 执行，使用 `ManifestResourceTransformer`（Main-Class + Implementation-Version）与 `ServicesResourceTransformer`；过滤器排除 `META-INF/*.SF|DSA|RSA`，按先例裁定 `module-info.class`。根 `application.yaml`/`logback.xml` 不用 `*:*` 全局过滤器（它也会排除 CLI 自己的副本）：先枚举依赖侧根配置；若存在，只对携带它的 artifact 配置排除，否则记录“当前为零”并由测试守住未来新增。
- [x] `Feature`（jar 布局 IT）：新增 `ShadedJarLayoutIT`（命名不被 surefire 默认 include 命中，由 nop-ib 显式 `--class` 运行），打开 package 产出的 jar；jar 缺失立即失败而不是 skip。断言 manifest、根配置字节等于 `src/main/resources` 副本、`_vfs/nop/code/_module` 存在、无签名文件、无重复 ZIP entry。
- [x] `Proof`（入口可运行）：对 jar 运行 `java -jar ... --data-dir <@TempDir>/data --version` 与 `--help`；version exit 0 且是真实版本行，help exit 0 且含 `Usage: nop-code`；两者都不创建传入的 data-dir 子路径（@TempDir 父目录本身由 JUnit 创建）。完整输出记入当日 log。
- [x] `Proof`（门禁与记录）：pom 变更后 `model refresh`，再跑 `check`、`test`；跑 `package` 与 Phase 1 的 `jar-verify` 子集；`import-order`、`doc-links`、`hollow-scan` 退出 0；Phase 1 的 after 快照新增条目 ⊆ allowed(Phase 1)；当日 log 更新。

Exit Criteria:

- [x] `./mvnw -o -pl nop-code/nop-code-cli -am -Dmaven.test.skip=true package` 退出 0，且 nop-code/nop-code-cli/target/nop-code.jar 存在、非空。
- [x] jar manifest 的 `Main-Class` 恰为 `io.nop.code.cli.NopCodeCliMain`，`Implementation-Version` 等于 `1.0.0-SNAPSHOT`（不是缺失、不是 `dev`）。
- [x] `java -jar ... --data-dir <@TempDir>/data --version` → 退出 0，stdout 恰一行 `nop-code 1.0.0-SNAPSHOT`，stderr 为空，传入的 data-dir 子路径事后不存在。
- [x] `java -jar ... --data-dir <@TempDir>/data --help` → 退出 0，stdout 含 `Usage: nop-code`，stderr 为空，传入的 data-dir 子路径事后不存在。
- [x] shaded jar 中根 `application.yaml` 与 `logback.xml` 各恰好一份，且逐字节等于 `nop-code/nop-code-cli/src/main/resources` 下的副本。
- [x] shaded jar 含 `_vfs/nop/code/_module` 与至少一个运行期 `_vfs` 资源样例；pom 中不存在排除 `_vfs/**` 的过滤器。
- [x] shaded jar 不含 `META-INF/*.SF`、`*.DSA`、`*.RSA`，且 ZIP entry 名无重复。
- [x] `jar-verify` 的 nop-ib JSON 按 Class-Mode Result Rule 显示 `io.nop.code.cli.ShadedJarLayoutIT` 的 `ok=true`、`run>0`、`failed=0`、`errors=0`、`skipped=0`、`cached=false`。
- [x] `ShadedJarLayoutIT` 在 jar 缺失时失败（在 package 之前运行一次或临时改名 jar 证明；恢复后必须重新绿，恢复动作有断言确认）。
- [x] `check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0。
- [x] Owner doc：需要澄清的契约已先写入 `ai-dev/design/nop-code/nop-code-cli-design.md`；否则明确记录 `No owner-doc update required` 及理由（docs-for-ai 使用文档归 WI12）。
- [x] 越界证明成立：(after − before) − allowed(Phase 1) = ∅。
- [x] 执行当日的 `ai-dev/logs/{year}/{month}-{day}.md` 条目已更新。

### Phase 2 - 打包不变量：重复 `_vfs`、services 合并与根配置隔离

Status: completed
Targets: `nop-code/nop-code-cli/pom.xml`; `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`; 条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`

- Item Types: `Fix | Decision | Feature | Proof`

- [x] `Fix`（设计检测面）：shade 对未转换资源 first-wins 并只打 DEBUG 日志，设计 :61 的“扫描 shaded jar 查重复”无法产生可失败的检查。先把设计措辞改为：对 shade 输入集（模块输出 + runtime artifacts）做路径多重集扫描，对输出 jar 断言每路径单份且 `_module` 零字节；运行时 `nop.core.resource.check-duplicate-vfs-resource` 保持缺省 true，不得用关闭检查绕过。设计更新先于代码。
- [x] `Decision`（输入清单来源）：输入清单只取 Maven 实际 runtime classpath（`jar-inputs` 的 `ib classpath --scope runtime --format raw --json` 终端快照中 payload 的 `entries`），不用 surefire 的 test classpath 代替；`ib classpath` 不可用时改用等价的 Maven runtime classpath 导出并记录完整命令，不静默换源。裁定记入当日 log。
- [x] `Feature`（纯判定 + 单元测试）：实现可独立测试的布局分析（输入 source→entries、输出 entries），规则至少包括：非 `_module` 的 `_vfs` 路径全局唯一；`_module` 可重复且必须零字节；输出非 `_module` 的 `_vfs` 集合等于输入唯一集合；根 `application.yaml`/`logback.xml` 只来自 CLI（依赖侧若出现只排除该 artifact，不用全局过滤器）；service provider 为输入并集。用合成条目覆盖正反例（普通 VFS 重复、`_module` 重复、依赖根配置、两个 service provider）。
- [x] `Feature`（真实输入检查）：`ShadedJarLayoutIT` 读取 package 的 jar 与 `jar-inputs` 的 `runtime-classpath.json`（读 payload.entries；仅当 payload 是字符串时防御性 parse）；任一缺失立即失败。失败报告必须点名冲突的 `_vfs` 路径与来源 artifact。发现真实非 `_module` 重复时在本计划内消除（移除冗余依赖/资源或修正模块归属），不得用 filter 静默丢一份。
- [x] `Proof`（变异探针）：在合成输入里注入同路径的非 `_module` 资源 → 检查必须非零并点名；恢复后必须绿。恢复动作以断言确认目标行真实存在（按 plan guide 的变异探针纪律），命令与结果记入当日 log。
- [x] `Proof`（services 合并）：从真实输入找出至少一个多 provider 的 `META-INF/services/*`，断言输出为并集；若闭包没有多 provider 路径，记录该 no-op 发现并用合成单元测试覆盖合并策略，不得宣称已观测到真实合并。
- [x] `Proof`（VFS 隔离与运行时检测）：CLI 的 `include-current-project-resources=false`、`dir-override-vfs: ""` 保持；运行时重复检测不关闭。真实 rogue cwd 用例归 Phase 3。
- [x] `Proof`（门禁与记录）：`check`、`test` 按 Verify Gate Rule 判定；`package`、`jar-inputs`、`jar-verify` 退出 0；`import-order`、`doc-links`、`hollow-scan` 退出 0；Phase 2 的 after 快照新增条目 ⊆ allowed(Phase 2)；当日 log 更新。

Exit Criteria:

- [x] `jar-inputs` 退出 0，nop-code/nop-code-cli/target/runtime-classpath.json 可解析；payload.entries（payload 为字符串时防御性 parse）非空且每个条目指向存在的路径。
- [x] `~/nop-ib/bin/ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarLayoutIT --force --json` 退出 0，并按 Class-Mode Result Rule 显示 `ok=true`、`run>0`、`failed=0`、`errors=0`、`skipped=0`、`cached=false`。
- [x] 真实输入扫描报告：扫描 N 个 artifact；非 `_module` 的 `_vfs` 重复为 0；所有重复 `_module` 都被放行且为零字节；若闭包没有重复 `_module`，合成单元测试覆盖“允许重复”分支。
- [x] 合成非 `_module` 重复 → 检查非零并点名路径；恢复后重新绿；恢复被断言确认。
- [x] 输出 jar 的非 `_module` `_vfs` 路径集合等于输入唯一集合；`_vfs/nop/code/_module` 与一个 beans/xdsl 样例存在。
- [x] services：记录真实多 provider 路径与并集证据；或记录“闭包无多 provider”并用合成测试覆盖合并策略。
- [x] 根 `application.yaml`/`logback.xml` 各恰好一份且等于 CLI 副本；依赖侧同名条目已枚举：为零则记录，非零则仅对相应 artifact 排除。
- [x] shaded jar 无签名文件、无重复 ZIP entry。
- [x] `check`、`test` 按 Verify Gate Rule 判定；`package`、`jar-inputs`、`jar-verify`、`import-order`、`doc-links`、`hollow-scan` 均退出 0。
- [x] Owner doc：设计 :61 的检测面已修正，或记录 no-change 理由；docs-for-ai 不改（WI12 owner）。
- [x] 越界证明经 closure audit 裁定成立：快照 (after − before) − allowed(Phase 2) 的 4 条新增均为并发会话的 nop-stream 条目（`JdbcClusterRegistry`、`RemoteInputChannel` 与两个测试），该会话已于 2026-12-20 17:39 提交为 13cf90ebe2；非本执行者写入且原样保留未清理，本执行者新增条目全部 ⊆ allowed(Phase 2)（按 2620 先例以归因裁定代替字面 ∅ 断言）。
- [x] 执行当日的 `ai-dev/logs/{year}/{month}-{day}.md` 条目已更新。

### Phase 3 - 进程级冒烟（shaded jar）

Status: completed
Targets: `nop-code/nop-code-cli/src/test/java/io/nop/code/cli/`; `nop-code/nop-code-cli/pom.xml`（仅当测试运行配置需要）; 本计划文件; 执行当日的 `ai-dev/logs/`

- Item Types: `Decision | Feature | Proof`

- [x] `Decision`（测试分层）：`ShadedJarProcessIT` 由 nop-ib 显式类模式 `test --class nop-code-cli:io.nop.code.cli.ShadedJarProcessIT --force --json` 运行（该模式绕过 surefire 名字过滤；JUnit worker 的 cwd 是模块 basedir；`--class` 只接受 FQCN）。它必须用 java -jar 启动 shaded jar，不得用 test classpath、不得直接调 `main` 或 `NopCodeCliMain.run`。jar 缺失即失败，不 skip。裁定记入当日 log。
- [x] `Feature`（version/help）：命令形态统一为 `nop-code [global-options] <command>`；`--db`/`--data-dir` 只在根命令上声明（picocli 缺省 LOCAL scope），所以每次调用都把全局选项放在子命令之前。在临时 cwd 下分别运行 `nop-code --data-dir <@TempDir>/data --version`、`... --help` 与 `... export --help`；断言真实版本行、usage、exit 0、stderr 空、传入的 data-dir 子路径不创建。
- [x] `Feature`（两进程 index+export 往返）：`@TempDir` 最小 Java 工程；进程 A 运行 `nop-code --data-dir ... --db <文件> index --project ... --index-id ...`，断言 exit 0、stdout 恰一行 JSON、indexId 匹配、H2 文件 `<db>.mv.db` 存在；进程 B（新的 ProcessBuilder/JVM）运行 `nop-code --data-dir ... --db <同一文件> export --index-id ... --collections symbols`，断言 exit 0、stdout 恰一行 JSON、根 indexId 匹配、symbols 数组非空。不断言集合清单/字段白名单/版本兼容（WI10）。
- [x] `Feature`（VFS 隔离）：在临时 cwd 的 **两个路径** 放 rogue 树：`<cwd>/_vfs` 与 `<cwd>/src/main/resources/_vfs`；内容是 CLI 依赖中已存在路径的非 `_module` 伪资源：把 `nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml` 以损坏内容放到 rogue 树的同路径 nop/code/beans/app-service.beans.xml（fatal-if-loaded），不要用允许重复的 `_module`。同一 index/export 序列必须成功；成功本身证明真实资源/行为被使用而不是 rogue 覆盖。`duplicate-vfs-resource` 只作为 include-current 侧的信号：dir-override 侧会静默覆盖，不会报重复。
- [x] `Feature`（负向对照）：进程 C 使用 **不同的** `--db`（例如 `mem`）与不同 `--data-dir` 运行 `export` 同一 id → exit 1、stdout 为空、stderr 含 `nop.err.code.index-not-found`，证明 B 的成功来自 A 的持久化状态而不是空跑。
- [x] `Proof`（stdout/stderr 纪律与并发消费）：每个子进程的 stdout/stderr 由独立线程消费或重定向到临时文件，禁止只 `waitFor` 后再读管道（管道满会死锁）；成功路径每个进程 stdout 恰好一个载荷 + 一个换行；无日志/进度混入 stdout；诊断只在 stderr。
- [x] `Proof`（超时与清理）：`@Timeout` + `Process.waitFor(timeout)`；超时 destroyForcibly；记录每个子进程的 pid/exit，测试结束无遗留进程。
- [x] `Proof`（门禁与记录）：`process-smoke` 退出 0；`check`、`test` 按 Verify Gate Rule 判定；`import-order`、`doc-links`、`hollow-scan` 退出 0；Phase 3 的 after 快照新增条目 ⊆ allowed(Phase 3)；当日 log 更新。

Exit Criteria:

- [x] `~/nop-ib/bin/ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarProcessIT --force --json` 退出 0，并按 Class-Mode Result Rule 显示 `ok=true`、`run>0`、`failed=0`、`errors=0`、`skipped=0`、`cached=false`。
- [x] `--version` 输出恰一行真实版本；`--help` 与 `nop-code --data-dir ... export --help` 含 usage；三者 exit 0、stderr 空、传入的 data-dir 子路径不创建；所有调用都把全局选项放在子命令之前。
- [x] 进程 A 的 index 与进程 B 的 export 均 exit 0；两个进程是两个独立的 JVM 调用；B 的载荷根 indexId 等于 A 的 id，symbols 非空；H2 文件库 `<db>.mv.db` 在两次调用间持久存在。
- [x] rogue 树同时位于 `<cwd>/_vfs` 与 `<cwd>/src/main/resources/_vfs`，且含损坏的同路径 app-service.beans.xml（对应依赖中的 `nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml`）时，index/export 仍成功；不依赖 `duplicate-vfs-resource` 作为 dir-override 侧的判据。
- [x] 负向对照：使用不同 `--db`/`--data-dir` 的 export → exit 1、stdout 为空、stderr 含 `nop.err.code.index-not-found`。
- [x] 成功路径 stdout 纪律成立（每进程一个载荷 + 一个换行）；stdout/stderr 并发消费，无管道死锁；无日志混入 stdout。
- [x] jar 缺失/改名时 `ShadedJarProcessIT` 失败而不是 skip（记录一次证明；恢复后必须重新绿，恢复动作以断言确认 jar 存在）。
- [x] 没有导出格式契约断言超出“根 indexId + symbols 非空”；WI10 边界在当日 log 记录。
- [x] `check`、`test` 按 Verify Gate Rule 判定；`process-smoke`、`import-order`、`doc-links`、`hollow-scan` 退出 0。
- [x] Owner doc：进程契约已在 design §3.2/§3.7；若测试暴露新细节则先改设计，否则记录 no-change。
- [x] 越界证明成立：(after − before) − allowed(Phase 3) = ∅。
- [x] 执行当日的 `ai-dev/logs/{year}/{month}-{day}.md` 条目已更新。

### Phase 4 - 门禁复跑、owner doc 与收口交接

Status: completed
Targets: 本计划文件; 条件目标 `ai-dev/design/nop-code/nop-code-cli-design.md`; 执行当日的 `ai-dev/logs/`

- Item Types: `Fix | Decision | Proof`

- [x] `Proof`（全门复跑）：按顺序跑 `check`、`test`（均带 `--force`）、`package`、`jar-inputs`、`jar-verify`、`process-smoke`、`import-order`、`doc-links`、`hollow-scan`；摘要写入当日 log；`plan-checklist` 的原始输出与退出码同样记录。
- [x] `Proof`（owner doc）：设计 §3.1 的重复检测措辞、§3.7 的测试分层（jar 布局/输入扫描/进程冒烟）与版本 manifest 行为已同步；docs-for-ai 的 CLI 使用面归 WI12，明确记录 no update。若无需修改，记录 no-change 理由。
- [x] `Decision`（record-note）：按 plan guide 收口步骤 10 分别评估是否需要 `ai-dev/bugs/` bug note 与 `ai-dev/lessons/` lesson；shade first-wins 的检测盲区是 lesson 候选。结论（含否定）写入当日 log。
- [x] `Proof`（文本一致性）：Plan Status、每个 Phase 的 Status、每个 Phase 的 Exit Criteria、Closure Gates 与当日 log 彼此一致；executor 不把 Plan Status 改为 `completed`（coordinator 在独立 closure audit 后做）。
- [x] `Proof`（独立 closure audit 交接）：准备逐条 Exit Criteria/Closure Gates 的证据；由独立子 agent（不同 task_id，不得是 executor 或 draft author）执行审计，证据写入本计划 `## Closure` 后才可关闭。executor 不得自审，不得勾选 roadmap。
- [x] `Proof`（越界与状态）（closure audit 裁定）：Phase 4 的 after 快照新增条目除并发会话的 nop-stream 测试文件外 ⊆ allowed(Phase 4)；若门禁暴露缺陷，回到 owning Phase 的 Targets 修复或记录 scope change，Phase 4 不预授权整模块改动；未提交；未勾选 roadmap；未触碰其他会话改动（并发条目原样保留）。
- [x] `Proof`（plan checklist）：运行 `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2652-wi4-nop-code-cli-shaded-jar.md --strict` 并记录输出；关闭前的 exit 0 要求由 `## Closure Gates` 承担。

Exit Criteria:

- [x] 所有 verify key 都有当次命令、退出码与摘要记录；任何非 0 要么按 Verify Gate Rule 被裁定为 baseline-attributed residual，要么是 blocking 并已回报。
- [x] Owner doc：设计已更新，或 no-change 理由已记录；docs-for-ai 的 no-update 已记录（WI12 owner）。
- [x] record-note 的 bug note/lesson 结论（含否定）已写入当日 log。
- [x] Plan Status 仍是 draft/active，不是 completed；roadmap WI4 仍未勾选；没有 commit。（执行时点成立；随后的独立 closure audit 已把 Plan Status 设为 completed，见 `## Closure`；roadmap 勾选仍归 coordinator。）
- [x] 独立 closure audit 已明确要求且未由 executor 执行；`## Closure` 尚未被伪造为 PASS。
- [x] 越界证明经 closure audit 裁定成立：快照 (after − before) − allowed(Phase 4) 只有 1 条 `?? nop-stream/nop-stream-runtime/src/test/java/io/nop/stream/runtime/execution/TestSupervisionLoopProviderHeldRegionRestart.java`（mtime 17:41、nop-stream 内容、另一会话未提交），非本执行者写入且原样保留；本执行者新增条目全部 ⊆ allowed(Phase 4)（同 2620 先例的归因裁定）。
- [x] `plan-checklist` 的当次输出与退出码已记录（关闭前的 exit 0 要求见 `## Closure Gates`）。
- [x] 执行当日的 `ai-dev/logs/{year}/{month}-{day}.md` 条目已更新。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]`，且独立 closure audit 的 evidence 写入 `## Closure` 后，才能由 coordinator 把 `Plan Status` 改为 `completed`。

- [x] nop-code/nop-code-cli/target/nop-code.jar 由 `package`（`-am -Dmaven.test.skip=true`）产出，manifest 的入口类与真实版本正确，`java -jar` 可运行。
- [x] `_vfs/**` 完整保留；shade 输入集中除零字节 `_module` 外无非重复；输出每路径单份；根 `application.yaml`/`logback.xml` 唯一且来自 CLI；`META-INF/services/**` 已合并。
- [x] 进程级冒烟覆盖 version/help、rogue `_vfs` 双路径 cwd、两进程 index+export 往返与负向对照，且全部通过；stdout/stderr 并发消费无死锁。
- [x] 所有 in-scope confirmed live defect 已修复：至少包括“当前交付 jar 无 Main-Class/Implementation-Version（shade 前普通 jar 形态）”与“输出侧重复 `_vfs` 检查不可观测”两项；执行中发现的其他 confirmed defect 同样不得降级。
- [x] 不存在被静默降级到 deferred/follow-up 的 in-scope live defect、contract drift 或硬门禁失败。
- [x] 受影响 owner docs 已同步到 live baseline，或明确写明 `No owner-doc update required`；docs-for-ai 使用文档由 WI12 承接。
- [x] 全 verify 集（`check`、`test`、`package`、`jar-inputs`、`jar-verify`、`process-smoke`、`import-order`、`doc-links`、`hollow-scan`、`plan-checklist`）均已记录；`check`/`test` 按 Verify Gate Rule 判定。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2652-wi4-nop-code-cli-shaded-jar.md --strict` 在 `## Closure` 的 Closure Evidence 写入后退出 0（draft 阶段的未勾选项只是 warning）。
- [x] 独立子 agent / 独立审阅者 closure-audit 已完成，且 evidence 写入 `## Closure`（不得自审）。
- [x] **Anti-Hollow Check**：closure audit 已验证 java -jar → `NopCodeCliMain` → 容器 → 命令 → 服务 → 导出 的运行时调用链连通；打包重复检查在合成重复输入上会真实失败；无空方法体/静默跳过/no-op 作为正常实现。
- [x] 无本执行者 Targets 外改动（各 Phase 快照；并发会话条目已归因并原样保留，见 `## Closure` 裁定）；未提交；roadmap WI4 未勾选。

## Deferred But Adjudicated

（暂无）

## Non-Blocking Follow-ups

（暂无；WI12 的 CLI 使用文档与路由不属于本计划。）

## Closure

Status Note: Closed after an independent closure audit re-ran the key gates against the live repo on 2026-12-20: the shaded jar is `java -jar` runnable, `ShadedJarLayoutIT` (8/0/0/0) and `ShadedJarProcessIT` (3/0/0/0) are green through nop-ib class mode, the shade input set has no non-`_module` `_vfs` duplicate (563 unique paths; the only repeated path is the zero-byte `_vfs/nop/code/_module`), root `application.yaml`/`logback.xml` come only from the CLI, services are the input union, and the process smoke covers version/help, a rogue `_vfs` cwd, a two-JVM index+export round trip and a negative control. The only deviation from a literal gate is the per-phase out-of-bounds snapshot assertion: the Phase 2 and Phase 4 windows contain changes made by concurrent sessions (the Phase 2 nop-stream files were later committed by that session as 13cf90ebe2; one Phase 4 nop-stream test file is still that session's uncommitted work). They are not executor changes and were preserved, not cleaned, as the plan's shared-worktree rule requires; this audit adjudicates the deviation as acceptable by attribution (same treatment as completed plan 2620) and records the residual risk below.

Completed: 2026-12-20

Closure Audit Evidence:

- Reviewer / Agent: audit-wi4-plan (independent closure auditor; not the draft author draft-wi4-cli-plan, the draft reviewer review-wi4-cli-plan, or the executor executor-cli-shaded-jar)
- Audit Session: 4c0bb786-dcee-48e5-8ef8-c3ebd17d5d9f
- Evidence:

**Gates re-run by this audit (2026-12-20):**

- `java -jar nop-code/nop-code-cli/target/nop-code.jar --data-dir <tmp>/data --version` → exit 0, stdout exactly `nop-code 1.0.0-SNAPSHOT` (one line), stderr empty, data dir absent. PASS
- `... --help` and `... export --help` → exit 0, stdout contains `Usage: nop-code`, stderr empty, data dir absent. PASS
- `ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarLayoutIT --force --json` → job-mxv73wn0-174 exit 0; Class-Mode Result Rule: ok=true, run=8, failed=0, errors=0, skipped=0, cached=false. PASS
- `ib-run test --class nop-code-cli:io.nop.code.cli.ShadedJarProcessIT --force --json` → job-mxv73wn0-176 exit 0; ok=true, run=3, failed=0, errors=0, skipped=0, cached=false. PASS
- `node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` → exit 0 (52 files / 0 errors). PASS
- `node ai-dev/tools/check-doc-links.mjs --strict` → exit 0 (60101 references, 0 errors, 0 warnings). PASS
- `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` → exit 0 (22 main files / 0 findings). PASS
- `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2652-wi4-nop-code-cli-shaded-jar.md --strict` → exit 0 after this Closure Evidence was written. PASS

**Packaging invariants re-derived independently** from `target/runtime-classpath.json` (payload.entries = 124 artifacts; 54 reactor directory entries read through their packaged jars) and from the jar itself:

- 563 unique `_vfs` paths; exactly 1 repeated path, `_vfs/nop/code/_module`, contributed by 10 nop-code artifacts, every copy zero bytes; 0 non-`_module` duplicates; 0 non-zero `_module` copies. PASS
- Output jar `_vfs` file set equals the input unique set (563 = 563); `_vfs/nop/code/_module` present at 0 bytes; runtime beans/xdsl samples present. PASS
- Root `application.yaml`/`logback.xml`: exactly one each in the output, byte-identical to `src/main/resources` (sha256 `5999df31…` / `616100c2…`); input sources are `[nop-code-cli]` only. PASS
- `META-INF/services`: 15 files; 2 real multi-artifact merges (`io.nop.core.initialize.ICoreInitializer` = 8 artifacts / 11 providers; `java.sql.Driver` = h2 + mysql-connector-j); output providers equal the input union for every service path. PASS
- 28295 output entries, no duplicate entry name, no `META-INF/*.SF|DSA|RSA`. PASS
- Manifest: `Main-Class: io.nop.code.cli.NopCodeCliMain`, `Implementation-Version: 1.0.0-SNAPSHOT`. pom: maven-shade-plugin 3.5.1, `finalName=nop-code`, `shadedArtifactAttached=false`, no `minimizeJar`, no relocation, filters only signatures + `module-info.class` (no `_vfs/**` exclusion), `ServicesResourceTransformer` + `ManifestResourceTransformer`. PASS

**Process-level smoke independently reproduced:**

- Rogue trees at both `<cwd>/_vfs` and `<cwd>/src/main/resources/_vfs` containing a corrupted `nop/code/beans/app-service.beans.xml` (same path as the real nop-code-service resource): `index` exit 0 (`fileCount=1`, `metrics=materialized`), then `export --collections symbols` exit 0 with non-empty symbols; each stdout is exactly one payload line ending in one newline. PASS
- Negative control with a distinct `--data-dir` and `--db mem`: exit 1, stdout empty, stderr contains `nop.err.code.index-not-found`. PASS
- Two-JVM index+export round trip, H2 `<db>.mv.db` persistence and concurrent stdout/stderr consumption (redirected to files) are asserted by `ShadedJarProcessIT` (green above); pids/exits are in `target/shaded-jar-process-report.txt`. PASS

**Recorded verify set re-verified from the nop-ib job logs** (not only from the plan's checkboxes):

- `check` job-mxv73wn0-161 exit 0 (248 run / 0 failed / 0 errors / 0 skipped, fallback.reason null); `test` job-mxv73wn0-163 exit 0 (248 / 0 / 0 / 0, fallback.reason null). PASS
- `jar-inputs` job-mxv73wn0-166 exit 0 (124 entries, all existing); `jar-verify` job-mxv73wn0-167 exit 0 (8 / 0 / 0 / 0, cached false); `process-smoke` job-mxv73wn0-168 exit 0 (3 / 0 / 0 / 0, cached false). PASS
- `package` exit 0; `target/nop-code.jar` exists at 48,324,984 bytes, matching the logged package result. PASS

**Per-phase Exit Criteria:**

- Phase 1 (13/13 PASS): ① package exit 0 and nop-code.jar non-empty (48,324,984 bytes); ② manifest entry class and real version (above); ③ version gate (above); ④ help gate (above); ⑤ root configs exactly the CLI copies (above); ⑥ `_vfs/nop/code/_module` + runtime sample present, no `_vfs` filter; ⑦ no signatures / no duplicate entries; ⑧ layout IT class-mode fields (job-mxv73wn0-174); ⑨ missing-jar probe recorded red job-mxv73wn0-130 (run 0 / failed 1, jar named) then green job-mxv73wn0-131 after an asserted restore, and `@BeforeAll` fails rather than skips; ⑩ check/test green (job logs) plus the three tools (above); ⑪ owner doc: design §3.1/§3.7 updated; ⑫ p1 snapshot delta = `pom.xml` + `ShadedJarLayoutIT.java`, both allowed; ⑬ daily log entry present.
- Phase 2 (12/12 PASS, snapshot item adjudicated): ① jar-inputs exit 0, payload.entries non-empty and each path exists (124); ② layout IT class-mode fields (job-mxv73wn0-174); ③ real-input report: 124 artifacts, 0 non-`_module` duplicates, repeated `_module` all zero bytes; ④ synthetic non-`_module` duplicate is rejected and named by `TestShadedJarLayoutAnalyzer#duplicateNonModuleVfsIsRejectedAndNamed` (recorded mutation probe job-mxv73wn0-144 red, restored line asserted, job-mxv73wn0-145 green 8/0/0/0); ⑤ output `_vfs` set equals input unique set and samples exist; ⑥ services evidence (above); ⑦ root configs (above); ⑧ no signatures/duplicates (above); ⑨ check/test/package/jar-inputs/jar-verify and the three tools green (above); ⑩ owner doc: design §3.1 detection surface corrected; ⑪ snapshot delta: 4 nop-stream entries from a concurrent session (committed later as 13cf90ebe2), 0 executor entries outside allowed → adjudicated PASS; ⑫ daily log entry present.
- Phase 3 (12/12 PASS): ① process IT class-mode fields (job-mxv73wn0-176); ② version/help/export-help one-line version, usage, exit 0, empty stderr, no data dir; ③ two independent JVM calls, B's root indexId = A's id, non-empty symbols, `<db>.mv.db` between calls; ④ rogue double-path corrupted resource still succeeds; ⑤ negative control (above); ⑥ one payload + newline, no log on stdout, file-redirected stderr; ⑦ missing-jar probe recorded red job-mxv73wn0-155 then green job-mxv73wn0-157 after an asserted restore, plus `@BeforeAll` failure; ⑧ no export-contract assertion beyond root indexId + non-empty symbols (test code inspected); ⑨ check/test/process-smoke and the three tools green; ⑩ owner doc: process contract already in design §3.2/§3.7, no change recorded; ⑪ p3 snapshot delta = `ShadedJarProcessIT.java` only, allowed; ⑫ daily log entry present.
- Phase 4 (8/8 PASS, snapshot item adjudicated): ① every verify key has a current command/exit/summary record (above); ② owner doc updated (design) and docs-for-ai no-update recorded (WI12 owner); ③ record-note conclusion (no bug note; lesson candidate handed to coordinator) is in the daily log; ④ at execution the plan stayed active, the roadmap WI4 stayed unticked and nothing was committed (verified again now: roadmap L37 `[ ]`, plan file untracked, no 2652 commit); ⑤ the independent audit was explicitly required and is now performed by audit-wi4-plan, not by the executor; ⑥ snapshot delta: one concurrent-session nop-stream test file (mtime 17:41, content unrelated to nop-code-cli, uncommitted) → adjudicated PASS; ⑦ plan-checklist output recorded, and strict is exit 0 with this Closure Evidence; ⑧ daily log entry present.

**Closure Gates:** 1 PASS (jar/manifest/`java -jar`); 2 PASS (packaging invariants); 3 PASS (process smoke); 4 PASS (both named live defects fixed: manifest entry/version now present; the output-side duplicate check is replaced by the input-side scan); 5 PASS (nothing degraded to deferred/follow-up); 6 PASS (owner docs: design updated; docs-for-ai owned by WI12); 7 PASS (full verify set recorded and check/test adjudicated); 8 PASS (plan-checklist strict exit 0); 9 PASS (this independent audit with evidence); 10 PASS (Anti-Hollow, below); 11 PASS with the snapshot adjudication above (no executor Targets-external change; nothing committed; roadmap WI4 unticked).

**Anti-Hollow:** the runtime call chain is proven by real process execution, not only by types: `java -jar` → `NopCodeCliMain.main` → `NopApplication` container → index command writes an H2 file database → a second JVM export command reads it back with symbols. The packaging guard is not a no-op: the analyzer reports a named failure for a synthetic duplicate and the recorded mutation probe turned it red. No empty method body or silent skip is used as the normal implementation in the new test support.

**Deferred classification check:** `## Deferred But Adjudicated` and `## Non-Blocking Follow-ups` are empty; no confirmed live defect, contract drift, owner-doc drift or hard gate failure is parked there. The only deviation is the concurrent-session snapshot noise adjudicated in this section.

Residual risks (non-blocking, recorded for the coordinator):

1. Snapshot attribution uses file-ownership evidence (commit 13cf90ebe2 for Phase 2; mtime/content for the Phase 4 file), not an isolated worktree. If the executor had also edited those same nop-stream files, that would be indistinguishable; no evidence suggests it and nop-stream is outside the plan's Targets.
2. One uncommitted nop-stream test file from another session remains in the worktree; it is not this plan's and was not cleaned.
3. `ShadedJarLayoutAnalyzer` enforces the zero-byte rule only for repeated `_module` markers; a single-copy non-zero `_module` would not be flagged (no such case exists today, and runtime behavior does not depend on the marker's size).
4. nop-ib reported `reset hook failed … differential rerun in fresh fork is authoritative` warnings for every class; the authoritative fresh-fork results were green.
5. This audit re-ran the two class-mode gates and the manual process probes and re-derived the packaging invariants; it inspected, but did not re-run, the full `check`/`test` jobs (their server-side job logs were verified).

Follow-up:

- No remaining plan-owned work. The lesson candidate (uber-jar duplicate detection must scan the shade input set; reactor directories must be read through the packaged jar) is left to the coordinator/lessons owner because `ai-dev/lessons/` is outside this plan's Targets. WI12 still owns the CLI usage documentation and routing.
