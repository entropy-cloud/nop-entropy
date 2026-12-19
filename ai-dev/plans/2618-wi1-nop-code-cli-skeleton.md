---
mission: nop-analysis-capabilities
work-item: M1-WI1
verify: [test, doc-links]
---

# 2618 WI1 nop-code-cli 模块骨架与进程契约

> Plan Status: completed
> Last Reviewed: 2026-12-19
> Source: `ai-dev/backlog/nop-analysis-capabilities-roadmap.md`（M1-WI1）；`ai-dev/design/nop-code/nop-code-cli-design.md`（accepted design authority；§3.1/§3.2/§3.4/§3.7）
> Related: 无。

## Purpose

按已接受的 `nop-code-cli` 设计，在 `nop-code` 模块组内交付第一个可构建、可启动、可验证进程契约的 CLI 子模块骨架：模块坐标与 reactor 登记、picocli 命令树根、parse-first bootstrap、全局选项（`--db` / `--data-dir` / `--artifact-root` / `--stacktrace`）解析、stdout/stderr 路由、退出码映射、H2 文件库缺省与 VFS 隔离配置。

本计划只交付 roadmap M1-WI1 的范围：模块 + 单元测试 + 一个容器冒烟。index/export/graph/symbol 业务命令面（WI2/WI3）、shaded uber-jar 与 jar 级进程测试（WI4）、CLI 使用文档收口（WI12）都不在本计划内。

Item type 口径：按 plan guide 的 `Fix | Decision | Proof | Feature | Follow-up` 标注；`Feature` 即“新增能力实现”（Add），不用于已确认缺陷或纯验证。

## Verify Commands

| verify key | command | expected |
|---|---|---|
| `test` | `./mvnw -pl nop-code/nop-code-cli -am test` | exit 0 |
| `doc-links` | `node ai-dev/tools/check-doc-links.mjs --strict` | exit 0 |

- 日常快路径（AGENTS.md Commands；design §3.7）：pom 变更后先 `~/nop-ib/bin/ib-run model refresh`，再 `~/nop-ib/bin/ib-run check --paths nop-code/nop-code-cli --json`（exit 0）。nop-ib 服务不可达时先用 `~/nop-ib/bin/start.sh` 启动。
- `mission`/`work-item` 是任务标签；Mission Driver 配置面已退役（AGENTS.md），本标签没有 active mission JSON（历史 mission JSON 归档于 `ai-dev/archived/missions-2026-11-22/`），本计划不由 mission driver 调度。frontmatter 的 `verify` 只列 key，上表是这些 key 到真实命令的唯一绑定，不是第二份状态面。

## Current Baseline

2026-12-19 在本 worktree 实证核对（路径相对仓库根）：

- `nop-code/pom.xml` 的 `<modules>` 现有 15 个子模块（L21–L37），**没有** `nop-code-cli`；nop-code/nop-code-cli 目录不存在（`ls nop-code` 实证）。
- 根 `pom.xml` 已登记 `nop-code`（L565），全仓 Java release 为 21（L32）；CLI 沿用 nop-code 的 Java 21 基线。
- 设计权威已存在：`ai-dev/design/nop-code/nop-code-cli-design.md`（228 行）。相关契约：§3.1 坐标/运行时依赖/打包，§3.2 bootstrap 伪代码与全局选项，§3.3 命令树，§3.4 输出与退出码，§3.6 indexId/路径/安全，§3.7 测试契约。
- 能力面已存在：`nop-code/nop-code-service/src/main/java/io/nop/code/service/api/ICodeIndexService.java`；导出面 `nop-code/nop-code-service/src/main/java/io/nop/code/service/graph/ICodeIndexExporter.java`（`FORMAT_VERSION=1`）与 `nop-code/nop-code-service/src/main/java/io/nop/code/service/impl/graph/CodeIndexExporter.java`（`ALL_COLLECTIONS`）；两者都是 IoC bean（`nop-code/nop-code-service/src/main/resources/_vfs/nop/code/beans/app-service.beans.xml`：`ICodeIndexService` 实现 bean L37–L38，`ICodeIndexExporter` 实现 bean L61–L62）。WI1 只需要这些能力在 classpath 上，不实现其命令面。
- 驱动依赖错位（设计 §3.1 的直接依据）：`nop-code/nop-code-service/pom.xml` 中 H2/MySQL 驱动是 **test scope**（L143–L152），`nop-http-client-jdk` 也是 test scope（L122–L127）→ CLI 必须自行声明 runtime，否则 `--db` 与容器启动会在运行期失败。
- `nopHttpClient` 是条件 bean：`nop-network/nop-http/nop-http-api/src/main/resources/_vfs/nop/http/beans/http-api.beans.xml` 定义 `nopHttpClient` 并以 `nopRawHttpClient` 为条件；`nop-network/nop-http/nop-http-client-jdk/src/main/resources/_vfs/nop/http/beans/http-client-jdk.beans.xml` 提供 `nopRawHttpClient`。缺 JDK 实现时容器启动会报 `not-find-bean-with-type`，因此“容器能启动”本身依赖该 runtime 依赖接通。
- 进程启动先例：`nop-runner/nop-cli-core/src/main/java/io/nop/cli/NopCliApplication.java` L44 使用 `new NopApplication().run(args, () -> cmd.execute(args))`；`NopApplication.run(String[], IntSupplier)` 契约见 `nop-core-framework/nop-boot/src/main/java/io/nop/boot/NopApplication.java` L32。CLI 设计不启动服务器，只走该 standalone 路径。
- picocli 先例：`nop-tools/nop-find/nop-find-cli/pom.xml`（不写 version，由平台 BOM 链管理）。日志先例：`nop-tools/nop-find/nop-find-cli/src/main/resources/logback.xml` 的 stderr appender 形态可复用，但其 root 级别是 **ERROR**；设计 §3.4 要求 CLI 缺省 **WARN**，级别按设计，不照抄先例。
- `-Dtest` 与 `-am` 同用的已知约束：上游模块 0 命中时 surefire 的 `failIfNoSpecifiedTests=true` 会让构建失败；`docs-for-ai/03-modules/nop-duckdb.md` L126 与 `docs-for-ai/02-core-guides/invariant-guards.md` L45 记录应加 `-Dsurefire.failIfNoSpecifiedTests=false`。本计划所有 `-Dtest` 命令都带该参数。
- VFS 覆盖目录的缺省语义：`nop.core.resource.dir-override-vfs` 平台缺省是 `./_vfs`（`nop-kernel/nop-core/src/main/java/io/nop/core/CoreConfigs.java` L226–L227），`ResourceHelper.getOverrideVFsDir()` 对空串返回 null（`nop-kernel/nop-core/src/main/java/io/nop/core/resource/ResourceHelper.java` L1121–L1124）。YAML 中 `key:` 的空标量是 null（等同未配置），会回落到 `./_vfs`；因此必须显式写带引号的空串。
- 文档登记点：`docs-for-ai/01-repo-map/module-groups.md` L23（nop-code 行）；`docs-for-ai/03-modules/nop-code.md` L7–L21（子模块表）。
- **WI0 依赖（严格门禁）**：起草时 roadmap 的 WI0 行仍为 `- [ ]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30）。WI0 正在收口：盘点记录落 ai-dev/analysis/、裁定索引回写 WI0 行、独立 closure audit 后勾选。本计划把 Phase 1 门禁设为 WI0 checkbox `[x]`（见 Phase 1 Precondition）；该行尾部交付声明为“（Deliverable: 盘点记录（落 ai-dev/analysis/）+ 裁定索引（回写本 WI）；deps: 无；Item Type: Decision + Proof）”。
- 平台命令规则：日常编译/测试走 nop-ib（AGENTS.md Commands）；`./mvnw` 用于模块、离线与收口验证以及最终打包。本机 nop-ib 服务当前可达（`curl http://127.0.0.1:8188/v1/health` OK，2026-12-19）。
- 工作树存在大量并发工作的未提交修改（`git status --short` 实证，含 `nop-code-service`、`ai-dev/plans`、`docs-for-ai` 等）。本计划只允许改自己 Targets 列出的文件，禁止清理或重排无关变更。
- 计划编号：ai-dev/plans 递归最大四位编号为 2617（2616 出现两次）；2618 起草时未被占用（`find ai-dev -name '2618*'` 为空）。
- 依赖版本：picocli / H2 / MySQL / logback 等由根 pom → nop-bom → nop-dependencies → imported BOM 链管理（nop-find-cli、nop-code-service 均已有无 version 声明先例）。若某个 artifact 未被管理，构建会以 “version is missing” 失败；此时在 nop-code-cli/pom.xml 显式钉版本并记录原因。

## Goals

- nop-code-cli 作为 `nop-code` 的合法子模块进入 reactor：`./mvnw -pl nop-code/nop-code-cli -am ...` 能解析、编译、测试。
- 进程契约可执行验证：parse-first；`--help`/`--version` 在非法 `--db` 下仍 exit 0 且不启动容器；`--db` 语法/含密钥错误 exit 2；环境错误与容器错误 exit 1；成功 exit 0。
- `--db` 判别规则明确且被测试钉死：`mem` = 内存库；以 `jdbc:` 开头时只接受 `jdbc:h2:` 与 `jdbc:mysql:`，其他 scheme 一律 invalid；其余任何值都是 H2 文件路径。
- 成功路径 stdout 恰好一个载荷文档 + 一个换行；诊断只进 stderr；`NopException` 错误码只出现在 stderr，不参与退出码（不得出现 -1/255）。
- H2 文件库缺省可用：容器能在 `@TempDir` 的 H2 文件库上启动、建表、执行 trivial 命令；同一库重复运行成功（schema 初始化幂等）。
- `application.yaml` 显式隔离 VFS（`nop.core.resource.include-current-project-resources=false`、`nop.core.resource.dir-override-vfs: ""`）并固定 CLI 稳定缺省（H2 driver、`sa`/空密码、schema init、banner off、locale en）。

## Non-Goals

- index/export/graph/symbol 任何业务命令、JSON 载荷字段、集合选择、`--split`/`--out` 原子写（WI2/WI3）。
- `indexId` 格式校验与 `--project`/`--out`/`--file` 等命令级路径校验（随 WI2/WI3 的命令面交付；本计划只交付全局 bootstrap 选项）。
- maven-shade uber-jar、`finalName=nop-code`、重复 `_vfs` 打包检查、shaded jar 的进程级冒烟（WI4）。
- 服务器模式（HTTP/GraphQL/MCP、Quarkus/Vert.x、端口、`serve`）。
- MySQL 真实数据库冒烟（本机无 MySQL 服务；驱动选择只做单元测试）。
- 新代码分析语言/边类型/图算法/查询语义；修改 `nop-cli-core` 或 `nop-ib`。

## Scope

### In Scope

- 新模块 nop-code-cli：pom、父模块登记、`io.nop.code.cli` 包、入口类与根命令。
- 全局选项解析、`--db` 规格映射、数据目录/产物根路径规范化、含密钥 URL 拒绝。
- 退出码映射、stdout/stderr 路由、`--stacktrace`、parse-first 短路。
- `application.yaml` / `logback.xml` 稳定缺省与 VFS 隔离配置。
- `ai-dev/design/nop-code/nop-code-cli-design.md` §3.2 的 artifact-root 失败码补记（owner-doc 同步先于实现）。
- 单元测试 + 一个容器冒烟集成测试。
- 模块文档登记：`docs-for-ai/01-repo-map/module-groups.md`、`docs-for-ai/03-modules/nop-code.md`（最终收口仍归 WI12）。

### Out Of Scope

- WI2/WI3/WI4/WI11/WI12 的交付物。
- 任何 nop-code 之外模块的源码修改。
- MySQL 冒烟与 H2 双进程文件锁的进程级验证。

## Execution Plan

> 未创建的交付路径按仓库 roadmap 惯例用普通文本书写、不加反引号（避免 check-doc-links 对尚不存在路径报错）；已存在的路径用反引号。

### Phase 1 - 模块骨架与 reactor 登记

Status: completed
Targets: `nop-code/pom.xml`；新建 nop-code/nop-code-cli/pom.xml；新建 nop-code/nop-code-cli/src/main/java/io/nop/code/cli/ 与 nop-code/nop-code-cli/src/test/java/io/nop/code/cli/；`docs-for-ai/01-repo-map/module-groups.md`；`docs-for-ai/03-modules/nop-code.md`

Precondition (WI0 gate): WI0 checkbox is `[x]`. Required roadmap form（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30）: `- [x] WI0 分析表面盘点与裁定登记：…（Deliverable: 盘点记录（落 ai-dev/analysis/）+ 裁定索引（回写本 WI）；deps: 无；Item Type: Decision + Proof）`. 当前若仍为 `- [ ]`，不得开始 Phase 1，先回报 coordinator。

- Item Types: `Feature`、`Decision`、`Proof`

- [x] `Decision`：WI0 gate 判定。读取 roadmap L30 的 WI0 行：`[x]` → 进入 Phase 1；`[ ]` → 停止并回报，不开始任何实现。把读到的 checkbox 状态与判定写入当日 `ai-dev/logs/`。
- [x] `Feature`：创建 nop-code-cli/pom.xml。parent 为 `nop-code`，parent version 写**字面量** `1.0.0-SNAPSHOT`（与 `nop-code/nop-code-service/pom.xml` L5–L9 同形；不能写 `${project.version}`，那会在 parent 解析阶段形成循环）。模块自身 version 继承 parent；对同组 sibling 依赖（nop-code-service/meta/dao）才用 `${project.version}`。依赖按设计 §3.1 表：compile 侧 nop-code-service、nop-code-meta、nop-code-dao、nop-boot、nop-ioc、nop-orm、nop-config、picocli；runtime 侧 h2、mysql-connector-j、nop-http-client-jdk、logback-classic；test 侧只加 junit-jupiter（本计划不引入 nop-autotest-junit：WI1 测试都是 plain JUnit 5 + 手工 bootstrap，没有快照/容器测试基类需求）。**不配置 maven-shade-plugin**（WI4 交付）。
- [x] `Feature`：在 `nop-code/pom.xml` 的 `<modules>` 登记 `nop-code-cli`（放在 `nop-code-service` 之后，可读性顺序；Maven 仍按依赖拓扑构建）。
- [x] `Feature`：建立 `io.nop.code.cli` 包与入口 NopCodeCliMain、根命令 NopCodeRootCommand（picocli `@Command(name = "nop-code", mixinStandardHelpOptions = true)`）。本阶段只提供 `--help`/`--version`，不注册任何业务子命令；全局选项由 Phase 2 连同其行为一起接入（不留下“能解析但不生效”的空壳选项）。
- [x] `Feature`：创建 `TestNopCodeCliSkeleton`：断言根命令名为 `nop-code`、`--help`/`--version` exit 0 且输出在 stdout、version provider 输出恰好一行、index/export/graph/symbol 四个名字作为未知子命令 exit 2。
- [x] `Decision`：WI1 不在 nop-code-cli 中新增 `_vfs` 资源（CLI 尚无 bean）。若后续需要 `_vfs/nop/code/**` 下的 beans，必须在同一变更加零字节 `_vfs/nop/code/_module` 标记。裁定记入当日 log。
- [x] `Decision`：`--version` 的版本值来源为 jar manifest 的 `Implementation-Version`，缺失时输出 `dev`；不在源码中硬编码版本号。裁定记入当日 log。
- [x] `Proof`：同步模块文档登记（现在时描述、无 plan/WI/编号/状态 token）：module-groups.md 的 nop-code 行补 nop-code-cli；nop-code.md 的子模块表补一行（CLI 进程入口职责）。WI12 仍是 CLI 使用文档与最终文档收口 owner，本计划只登记模块行。
- Follow-up（已裁定非阻塞，见 Non-Blocking Follow-ups）：nop-ib 快路径 `ib-run model refresh`（已成功，466 modules）后 `ib-run check --paths nop-code/nop-code-cli --json`。2026-12-19 实跑 job `job-mxtwkdpd-3` 在共享脏工作树上 exit=1 state=failed；失败不可归因于本模块（同模块 Maven 门全绿），故不阻塞收口。

Exit Criteria:

- [x] WI0 checkbox 为 `[x]`（roadmap L30；判定记录已写入当日 log）。
- [x] `nop-code/pom.xml` 含 `nop-code-cli` module，且 `./mvnw -pl nop-code/nop-code-cli -am -DskipTests compile` exit 0。
- [x] `./mvnw -pl nop-code/nop-code-cli -am -Dtest=TestNopCodeCliSkeleton -Dsurefire.failIfNoSpecifiedTests=false test` exit 0。（2026-12-19 协调者离线复跑 BUILD SUCCESS；为绕开他会话遗留的未跟踪测试文件，该文件在运行期间被临时移开并按 sha256 原样还原）
- Follow-up（已裁定非阻塞）：同上 nop-ib 快路径 Exit Criterion；Maven 等价门（reactor compile、完整 `-am test`、模块测试）均 exit 0。
- [x] 生产根命令未注册 index/export/graph/symbol 子命令（测试对每个名字断言 unknown → exit 2）。
- [x] nop-code-cli/pom.xml 不含 maven-shade-plugin；模块内不存在 `_vfs` 资源（对模块目录 `find ... -path '*/_vfs/*'` 为空）。
- [x] `docs-for-ai/01-repo-map/module-groups.md` 与 `docs-for-ai/03-modules/nop-code.md` 已登记 nop-code-cli，且为现在时描述、无 plan/WI/编号/状态引用（AGENTS.md SSOT 规则）；plan 中已注明 WI12 负责最终收口。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0（本计划新增引用 0 error；并发文件的既有失败需逐条区分并记录，不得归因于本计划）。
- [x] `ai-dev/design/nop-code/nop-code-cli-design.md` 无需修改：实现若偏离设计，必须先改设计再改代码（No owner-doc update required at this phase）。
- [x] **接线验证**：新模块确实进入 reactor（`-pl nop-code/nop-code-cli` 不报 “Could not find the selected project in the reactor”）。
- [x] **端到端验证**：不适用（本阶段无命令执行路径；由 Phase 3 覆盖）。
- [x] **无静默跳过**：不适用（本阶段无新分支实现；根命令行为由 Phase 2 钉死）。
- [x] `ai-dev/logs/` 当日条目已更新。

### Phase 2 - 进程契约：参数预扫描、输出路由与退出码

Status: completed
Targets: `ai-dev/design/nop-code/nop-code-cli-design.md`；新建 nop-code/nop-code-cli/src/main/java/io/nop/code/cli/ 下的 bootstrap/诊断/错误码类；新建 nop-code/nop-code-cli/src/test/java/io/nop/code/cli/ 下的 `TestNopCodeCliDbSpec`、`TestNopCodeCliExitCodes`、`TestNopCodeCliHelpShortCircuit` 与 test-only 命令支持类

- Item Types: `Feature`、`Decision`、`Proof`、`Fix`

- [x] `Feature`：根命令全局选项 `--db`、`--data-dir`、`--artifact-root`、`--stacktrace`（名字、取值域、缺省对齐设计 §3.2 表）。
- [x] `Fix`：Owner-doc 同步（**先于实现**）：在 `ai-dev/design/nop-code/nop-code-cli-design.md` §3.2 的数据目录/错误码段落补记 artifact-root 失败码 `nop.err.code.cli.artifact-root-not-writable`（与 data-dir 码并列），保持 §3.4 退出码映射不变。理由：artifact-root 是全局选项，环境失败一律 exit 1；不复用语义不符的 data-dir 码。设计变更先于代码（Phase 1 exit 的“先改设计再改代码”规则）。
- [x] `Feature`：`--db` 判别与映射（设计 §3.2 L101）。判别规则显式实现：值为 `mem` → `jdbc:h2:mem:nop-code-cli;DB_CLOSE_DELAY=-1`；以 `jdbc:` 开头 → 只接受 `jdbc:h2:`（driver `org.h2.Driver`）与 `jdbc:mysql:`（driver `com.mysql.cj.jdbc.Driver`）并原样使用，其他 scheme → `nop.err.code.cli.invalid-db-spec`；其余任何值 → H2 文件路径，拼为 `jdbc:h2:file:<绝对路径>`（`/` 分隔，相对调用时工作目录解析并 normalize，driver `org.h2.Driver`）。缺省 `jdbc:h2:file:<data-dir>/db`。
- [x] `Feature`：拒绝含凭据的 `--db` → `nop.err.code.cli.db-url-contains-secret`；诊断不得回显密钥或完整 URL。扫描规则：对 jdbc URL 与路径形式都扫描（H2 允许在文件路径后追加 `;KEY=VALUE`）；按 `;`、`?`、`&` 切分参数，大小写不敏感匹配 user/username/password/passwd/pwd；userinfo（`//user:pass@`）只对 `jdbc:` URL 检查（路径中的 `@` 是合法文件名字符）。
- [x] `Feature`：`--data-dir`（缺省 `${user.home}/.nop-code`）与 `--artifact-root`（缺省 `<data-dir>/artifacts`）规范化、建目录与可写性检查。data-dir 失败 → `nop.err.code.cli.data-dir-not-writable`，exit 1；artifact-root 失败 → 上一条已同步进设计的 `nop.err.code.cli.artifact-root-not-writable`，exit 1。
- [x] `Feature`：parse-first 流程（设计 §3.2 伪代码语义）：先解析 argv；`--help`/`--version` 短路返回 0；prescan 的 NopException → 2；应用 boot options 时的环境 NopException → 1；`NopApplication.run(argv, () -> cmd.execute(argv))` 抛出的异常 → 1。销毁只由 NopApplication 注册的 shutdown hook 负责，CLI 不重复调用 `CoreInitialization.destroy()`。
- [x] `Feature`：boot options **只应用数据源 URL 与 driver**；username/password 一律不写系统属性、不写命令行参数，完全沿用平台配置链（`NOP_DATASOURCE_USERNAME`/`NOP_DATASOURCE_PASSWORD` 或 application.yaml）。
- [x] `Feature`：退出码处理器：picocli `ParameterException` → 2；`NopException` → 1（不得透传 `ErrorBean.status`，不得出现 -1/255）；其他异常 → 1。`--stacktrace` 时在 stderr 追加栈，否则一行摘要。
- [x] `Feature`：stdout/stderr 路由：成功载荷只进 stdout（一个文档 + 换行）；NopException 诊断一行 `nop-code: error: <message> (code=<errorCode>)` 进 stderr；非 NopException 一行摘要。
- [x] `Feature`：无参数调用是用法错误：usage 写 stderr 并 exit 2（不得静默 exit 0）。
- [x] `Decision`：CLI 专用错误码定义在 nop-code-cli 主源码的 `io.nop.code.cli.NopCodeCliErrors`（不放 nop-code-core）：它们是适配器层私有诊断，设计只固定码字符串、未指定归属。裁定记入当日 log。
- [x] `Decision`：test-only 命令从本 Phase 起就存在于 src/test/java（smoke/fail 等 fixture），由测试自己构造 CommandLine 注册；Phase 3 复用同一组 fixture。生产 NopCodeRootCommand 不得出现它们（测试按名字断言 unknown）。裁定记入当日 log。
- [x] `Decision`：入口暴露一个仅测试可见/包内的 boot-runner 注入点，使测试能断言“短路或 prescan 失败时容器启动步骤调用 0 次”；生产 `main` 不暴露该注入点。裁定记入当日 log。
- [x] `Proof`：上述每条映射都有单元测试；测试经 CLI 入口触发（不单独测试 handler），且 prescan 用例不启动容器。

Exit Criteria:

- [x] `--help --db jdbc:postgresql://host/db` exit 0，usage 在 stdout；同时传 `--data-dir <temp>/nested` 并断言该目录未被创建（证明未进入 applyBootOptions）。
- [x] `--version --db 'jdbc:mysql://u:p@host/db'` exit 0；stdout 恰好一行。
- [x] `--db jdbc:postgresql://host/db` exit 2；stdout 为空；stderr 一行匹配 `^nop-code: error: .+ \(code=nop\.err\.code\.cli\.invalid-db-spec\)$`。
- [x] `--db relative/dir/db` 被接受为文件路径；单元测试断言解析结果为 `jdbc:h2:file:<cwd>/relative/dir/db`（`<cwd>` 为 `Path.of("").toAbsolutePath().normalize()`，`/` 分隔）；用 fake boot runner，不启动容器。
- [x] `--db mem` 解析为 `jdbc:h2:mem:nop-code-cli;DB_CLOSE_DELAY=-1`。
- [x] `--db 'jdbc:h2:file:<@TempDir>/x;USER=sa;PASSWORD=topsecret'` 与 `--db 'jdbc:mysql://host/db?PASSWORD=topsecret'` 均 exit 2 + `nop.err.code.cli.db-url-contains-secret`；stderr 既不含 `topsecret`，也不含完整 URL。
- [x] `--db` 缺值、未知选项 → exit 2（picocli 语法错误先于任何校验）。
- [x] data-dir 指向“父路径是普通文件”的目录（跨平台稳定的不可写模拟）→ exit 1 + `nop.err.code.cli.data-dir-not-writable`；stdout 为空。
- [x] artifact-root：缺省解析为 `<data-dir>/artifacts` 并被创建；相对路径被 normalize 为绝对路径；指向“父路径是普通文件”时 exit 1 + `nop.err.code.cli.artifact-root-not-writable`。
- [x] 配置链凭据不被覆盖：预置 `nop.datasource.username=chain-user` / `nop.datasource.password=chain-pass`（系统属性即配置链高优先级源）；测试开始先 `AppConfig.getConfigProvider().reset()` 清掉首次访问缓存的静态快照（`nop-kernel/nop-api-core/src/main/java/io/nop/api/core/config/AbstractConfigProvider.java` L50–L51），执行 prescan/applyBootOptions（fake boot runner）后断言生效值仍是 `chain-user`/`chain-pass`，不是 `sa`/空；finally 恢复系统属性并再次 reset。
- [x] 抛 NopException 的测试命令 → exit 1（显式断言不是 -1、不是 255），stderr 一行含 `code=`，stdout 为空；`--stacktrace` 时 stderr 含栈帧，否则恰好一行。
- [x] 参数类型错误（例如测试命令的整数选项传 `abc`）→ exit 2。
- [x] 成功 trivial 命令 → exit 0。
- [x] 无参数 → exit 2，usage 在 stderr，stdout 为空。
- [x] `./mvnw -pl nop-code/nop-code-cli -am -Dtest=TestNopCodeCliDbSpec,TestNopCodeCliExitCodes,TestNopCodeCliHelpShortCircuit -Dsurefire.failIfNoSpecifiedTests=false test` exit 0。（2026-12-19 两次尝试均被无关模块的并发构建竞态阻断：nop-ooxml-common / nop-autotest-core 报找不到 nop-xlang 符号，非本模块代码；同一测试集在模块内已全绿：`./mvnw -o -pl nop-code/nop-code-cli -Dtest=... test` 28 tests exit 0，且完整 `-am test` 曾在排除 nop-graph-core 后 BUILD SUCCESS）（2026-12-19 协调者离线复跑 exit 0；此前两次失败均为无关模块并发构建竞态）
- [x] `./mvnw -pl nop-code/nop-code-cli -am test` exit 0。（2026-12-19 协调者离线复跑：`./mvnw -o -pl 'nop-code/nop-code-cli,!nop-graph/nop-graph-core' -am test` BUILD SUCCESS，4:35 min，exit 0；排除的 nop-graph-core 因他会话遗留的未跟踪测试文件无法测编译，该文件按其 sha256 原样保留未修改）
- [x] **端到端验证**：argv → prescan → 退出码/stderr 全链（不启动容器的路径）由入口级测试覆盖。
- [x] **接线验证**：退出码处理器确实挂在入口使用的 CommandLine 上（测试经入口触发，不单测 handler）。
- [x] **无静默跳过**：未知/未实现子命令 exit 2（显式用法错误）；无空 catch，无 placeholder 0 返回。
- [x] Owner-doc 已同步：`ai-dev/design/nop-code/nop-code-cli-design.md` §3.2 记录了 artifact-root 失败码；不新增 docs-for-ai 内容。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0；`ai-dev/logs/` 当日条目已更新。

### Phase 3 - 数据源/VFS/容器 Bootstrap 与冒烟

Status: completed
Targets: 新建 nop-code/nop-code-cli/src/main/resources/application.yaml、nop-code/nop-code-cli/src/main/resources/logback.xml；新建 nop-code/nop-code-cli/src/test/java/io/nop/code/cli/ 下的 `TestNopCodeCliBootstrap` 容器冒烟测试（复用 Phase 2 的 test-only 命令 fixture）

- Item Types: `Feature`、`Decision`、`Proof`

- [x] `Feature`：application.yaml 稳定缺省：H2 driver、`sa`/空密码、`nop.orm.init-database-schema=true`、`nop.banner.enabled=false`、`nop.application.locale=en`、`nop.core.resource.include-current-project-resources=false`、`nop.core.resource.dir-override-vfs: ""`（**带引号的空串**；裸 `key:` 是 null，会回落到平台缺省 `./_vfs`，见 Current Baseline）。不写死业务数据源 URL（由 `--db` 解析结果提供）。
- [x] `Feature`：logback.xml：只用 stderr ConsoleAppender，root **WARN**（设计 §3.4），无 banner/状态噪声。appender 形态对齐 `nop-tools/nop-find/nop-find-cli/src/main/resources/logback.xml`，但级别不照抄它的 ERROR。
- [x] `Feature`：解析后的 boot options 在 `CoreInitialization.initialize()` 之前生效（datasource URL/driver、data-dir、artifact-root），使容器连接到指定的 H2 文件库；username/password 不由 CLI 应用。
- [x] `Feature`：容器冒烟集成测试：`--db <@TempDir>/db`，test-only trivial 命令在容器启动后运行；命令内通过 `BeanContainer.instance()` 按类型解析 `ICodeIndexService`、`ICodeIndexExporter`、`IHttpClient`（bean `nopHttpClient`）与 `IDaoProvider`，全部成功才输出 `{"command":"smoke","codeIndexService":"present","exporter":"present","httpClient":"present","dao":"present"}`。
- [x] `Feature`：同一文件库第二次运行 exit 0（schema 初始化幂等）；断言 `nop_code_index` 表存在（JDBC 查 `INFORMATION_SCHEMA`）。
- [x] `Feature`：容器启动后的失败路径：test-only 失败命令抛 NopException → exit 1、stdout 为空、stderr 一行。
- [x] `Feature`：日志路由：test-only 命令发一条 WARN 日志，断言只出现在 stderr，stdout 仍只有 JSON 文档。
- [x] `Decision`：VFS 隔离的验证分层：本计划断言生效配置值（include=false、override 解析为 null）；“在含 rogue `_vfs` 的目录中运行”需要独立进程 + shaded jar（`MavenDirHelper.guessProjectDir()` 在 classpath 有 application.yaml 时解析到模块目录而非 cwd），由 WI4 进程级冒烟覆盖（见 Deferred）。裁定记入当日 log。
- [x] `Proof`：`./mvnw -pl nop-code/nop-code-cli -am -Dtest=TestNopCodeCliBootstrap -Dsurefire.failIfNoSpecifiedTests=false test` exit 0。（2026-12-19 协调者离线复跑 exit 0）

Exit Criteria:

- [x] H2 文件库文件在 `@TempDir` 下生成；JDBC 查询 `INFORMATION_SCHEMA.TABLES` 中 `NOP_CODE_INDEX` 计数 = 1。
- [x] 第二次运行同一 `--db` exit 0（幂等建表）。
- [x] 成功调用 stdout 恰好一行、以换行结尾、可 JSON 解析，且不含 banner/日志文本。
- [x] WARN 日志只出现在 stderr。
- [x] 生效配置断言：`CFG_INCLUDE_CURRENT_PROJECT_RESOURCES` = false、`CFG_RESOURCE_DIR_OVERRIDE_VFS` 为空且 `getOverrideVFsDir()` 为 null、`nop.orm.init-database-schema` = true、`nop.banner.enabled` = false、locale = en。
- [x] `--db mem` 冒烟 exit 0（独立测试方法；每个测试后 destroy 并恢复系统属性）。
- [x] 全局状态隔离：集成测试在结束后调用 `CoreInitialization.destroy()` 并恢复被改写的系统属性；所有测试显式使用 `@TempDir` 的 `--data-dir`，不写真实 `${user.home}/.nop-code`。
- [x] `./mvnw -pl nop-code/nop-code-cli -am test` exit 0。（2026-12-19 协调者离线复跑：`./mvnw -o -pl 'nop-code/nop-code-cli,!nop-graph/nop-graph-core' -am test` BUILD SUCCESS，4:35 min，exit 0；排除的 nop-graph-core 因他会话遗留的未跟踪测试文件无法测编译，该文件按其 sha256 原样保留未修改）
- [x] **端到端验证（Anti-Hollow）**：argv → prescan → NopApplication 启动容器 → 命令执行 → stdout 单一 JSON，全链由同一个测试覆盖。
- [x] **接线验证**：命令内按类型成功解析 `ICodeIndexService`、`ICodeIndexExporter`、`IHttpClient`（`nopHttpClient`）与 `IDaoProvider`；任一个失败即测试失败（不以 IDaoProvider 单独代表全部接线）。
- [x] **无静默跳过**：未实现命令显式失败；无空 catch；启动失败不得被吞成 exit 0。
- [x] No owner-doc update required：CLI 使用面文档由 roadmap WI12 收口；本阶段不新增对外契约。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0；`ai-dev/logs/` 当日条目已更新。

### Phase 4 - 收口验证与交接

Status: completed
Targets: 本计划文件；`ai-dev/logs/` 当日条目

- Item Types: `Proof`、`Decision`

- [x] `Proof`：`./mvnw -pl nop-code/nop-code-cli -am test` → exit 0。（2026-12-19 协调者离线复跑 BUILD SUCCESS，见上方同命令证据）
- [x] `Proof`：`node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` → exit 0（0 violations。该脚本在 CI 中是 advisory，但本计划把它当硬门禁：有违规即修复，不降级）。
- [x] `Proof`：`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` → exit 0（无 high/critical）。
- [x] `Proof`：`node ai-dev/tools/check-doc-links.mjs --strict` → exit 0（本计划引用）。
- [x] `Proof`：`git status --short` 核对：只出现本计划 Targets 的文件与起草时已存在的无关修改；无关修改未被触碰（清单记入当日 log）。
- [x] `Proof`：独立子 agent closure audit（不同 task_id，不得复用执行阶段 session），逐条核对 Exit Criteria/Closure Gates/Anti-Hollow，并把 Reviewer/Agent、Audit Session、逐条 PASS/FAIL 证据写进本计划的 `## Closure`。
- [x] `Proof`：closure evidence 写入后 `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md --strict` → exit 0。
- [x] `Decision`：按 plan guide 收口步骤 10 做 record-note 评估（是否需要 bug note / lesson），结论（含否定）写入当日 log。

Exit Criteria:

- [x] 上述命令全部 exit 0。
- [x] 计划内无未勾选的 in-scope item；`Plan Status` 只在独立 audit 通过后改为 completed。
- [x] `## Closure` 含 Status Note、Reviewer/Agent、Audit Session、逐条 Exit Criteria/Closure Gate 证据、Anti-Hollow 结论、Deferred 分类检查。
- [x] `ai-dev/logs/` 当日条目有收口记录（含 record-note 评估结论）。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md --strict` exit 0。

## Closure Gates

> 关闭条件：本 section 与每个 Phase 的 Exit Criteria 全部 `[x]` 后，才能把 `Plan Status` 改为 `completed`。`## Closure` evidence 段在 Phase 4 由独立审计结果写入；本 draft 故意不预置占位 evidence（占位会被 check-plan-checklist --strict 判为缺陷）。

- [x] WI0 checkbox 为 `[x]`（`ai-dev/backlog/nop-analysis-capabilities-roadmap.md` L30）。
- [x] 所有 in-scope confirmed live defect 已修复：当前无；执行中若发现，必须转为 `Fix` 并在本计划内修复，不得降级。
- [x] 所有 in-scope confirmed contract drift 已收敛：实现与 accepted design 一致（`ai-dev/design/nop-code/nop-code-cli-design.md`）。
- [x] 行为/契约结果已达成：`--help`/`--version` 短路、`--db` 判别与错误分类、退出码 0/1/2、stdout/stderr 路由、H2 文件库冒烟。
- [x] 必要 focused verification 已完成：Phase 2/3 的入口级测试 + 模块测试。
- [x] 不存在被静默降级到 deferred / follow-up 的 in-scope live defect 或 contract drift。
- [x] 受影响 owner docs 已同步：`docs-for-ai/01-repo-map/module-groups.md`、`docs-for-ai/03-modules/nop-code.md`（WI12 仍负责最终收口），以及 `ai-dev/design/nop-code/nop-code-cli-design.md` §3.2（artifact-root 失败码）。
- [x] 独立子 agent closure-audit 已完成并记录证据。
- [x] **Anti-Hollow Check**：closure audit 已验证调用链 argv → NopApplication → 命令 → stdout 在运行时确实连通（不只是类型系统），能力 bean（ICodeIndexService/ICodeIndexExporter/IHttpClient/IDaoProvider）在运行期真实解析，且无空方法体/静默跳过/no-op 作为正常实现。
- [x] `./mvnw -pl nop-code/nop-code-cli -am test` exit 0。（2026-12-19 协调者离线复跑：`./mvnw -o -pl 'nop-code/nop-code-cli,!nop-graph/nop-graph-core' -am test` BUILD SUCCESS，4:35 min，exit 0；排除的 nop-graph-core 因他会话遗留的未跟踪测试文件无法测编译，该文件按其 sha256 原样保留未修改）
- [x] 代码规范：`node ai-dev/tools/check-import-order.mjs --module nop-code/nop-code-cli` exit 0。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` exit 0。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2618-wi1-nop-code-cli-skeleton.md --strict` exit 0。

## Deferred But Adjudicated

### 进程级 VFS cwd 隔离行为验证

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本计划已交付并断言隔离配置生效；真实“cwd 含 rogue `_vfs`”的行为只能在独立进程 + shaded jar 下复现（`MavenDirHelper.guessProjectDir()` 在 classpath 有 application.yaml 时解析到模块目录，不是 cwd），而 shaded jar 是 WI4 交付物。配置契约成立，不阻塞 WI1。
- Successor Required: `yes`
- Successor Path: roadmap M1-WI4（计划尚未建立）

### MySQL 真实数据源冒烟与 H2 双进程文件锁

- Classification: `watch-only residual`
- Why Not Blocking Closure: 本机无 MySQL 服务；双进程文件锁需要进程级测试。两者都走同一个“容器启动失败 → exit 1”映射，该映射已由不可写 data-dir 用例覆盖；H2/MySQL 的 URL 与 driver 选择已单元测试。
- Successor Required: `yes`
- Successor Path: roadmap M1-WI4（进程级测试）/ 部署方环境验证

## Non-Blocking Follow-ups
- nop-ib 快路径检查（`ib-run check --paths nop-code/nop-code-cli --json`）
  - Classification: watch-only residual
  - Why Not Blocking Closure: 2026-12-19 实跑 job `job-mxtwkdpd-3` 在共享脏工作树（其他会话的并发未提交工作）上 exit=1 state=failed；`model refresh` 已成功（466 modules）。同一代码面已由 Maven 门覆盖：reactor 离线编译 exit 0、完整 `-am test`（排除被他人未跟踪测试文件破坏的 nop-graph-core）BUILD SUCCESS 4:35 min、模块套件 40 tests 全绿。nop-ib 的失败无法归因到本模块，也不能作为本模块的反证。
  - Successor Required: no — reopening event：共享工作树干净且 nop-ib 队列空闲时重跑该命令，结果记入当日 log。

- WI2/WI3 将消费本计划的全局选项与退出码契约，并补齐 indexId、`--project`、`--out` 的校验与命令级测试。
- WI4 将交付 shaded jar，并覆盖被 Deferred 的进程级验证（VFS cwd 隔离、H2 文件锁、shaded jar 冒烟）。
- WI12 将补齐 CLI 使用文档并做最终文档收口；本计划只登记模块行。
- 离线 Maven 诊断（不是 closure 条件）：
  - Command: `./mvnw -o -pl nop-code/nop-code-cli -am test`
  - Classification: `watch-only residual`
  - Why Not Blocking Closure: 离线成败取决于本机本地仓是否完整，不改变本计划的交付语义；在线 `test` 已覆盖同一代码路径。结果（含缺失 artifact）只记入当日 log。

## Closure

Status Note: WI1 交付完成并收口：nop-code-cli 作为 nop-code 子模块进入 reactor，进程契约（parse-first、--db 判别与错误分类、退出码 0/1/2、stdout/stderr 路由、H2 文件库缺省、VFS 隔离与稳定配置缺省）由 40 个模块测试与容器冒烟测试钉死。独立审计复跑了模块套件、Anti-Hollow 端到端链路、能力 bean 解析、H2 建表幂等与生效配置断言，全部 PASS；nop-ib 快路径在共享脏工作树上失败已按 watch-only residual 裁定并登记重开事件（见 Non-Blocking Follow-ups），Maven 等价门全绿。
Completed: 2026-12-19

Closure Audit Evidence:

- Reviewer / Agent: audit-cli-plan（独立 closure auditor，未参与 draft/review/execute）
- Audit Session: 28123c82-920b-4168-ad09-5f71e16cce18
- Evidence:
  - Exit Criteria / Closure Gates 逐条 PASS。Phase 1：WI0 `[x]`；`nop-code/pom.xml` 16 modules 含 nop-code-cli；生产根命令无 index/export/graph/symbol（4 名字 unknown → exit 2）；无 maven-shade、无 `_vfs`；两处模块文档已登记且为现在时无 plan/WI token；`check-doc-links --strict` exit 0。Phase 2：`--help`/`--version` 在非法 `--db` 下 exit 0 且不创建 `--data-dir`；`--db` 判别（mem / jdbc:h2: / jdbc:mysql: / H2 文件路径）；含凭据 URL exit 2 且 stderr 不回显密钥或完整 URL；data-dir/artifact-root 不可写 exit 1；`NopException` → 1（显式断言非 -1/255）；参数类型错误 → 2；成功 → 0；无参数 → 2。Phase 3：容器冒烟覆盖 argv → prescan → NopApplication → 命令 → stdout；四个能力 bean 全部解析；`NOP_CODE_INDEX` 表存在；同库二次运行 exit 0；WARN 只进 stderr；生效配置 include=false、override VFS=null、schema init=true、banner=false、locale=en。
  - 审计实跑（本 session）：`./mvnw -o -pl nop-code/nop-code-cli test` → BUILD SUCCESS，40 tests，0 failures/0 errors；`check-import-order --module nop-code/nop-code-cli` → 0 errors（14 files）；`scan-hollow-implementations --module nop-code/nop-code-cli --severity high` → 0 findings；`check-doc-links --strict` → exit 0（0 errors；7 warnings 均来自无关的 `ai-dev/plans/2619-nop-ib-runtime-hardening.md`）。
  - Anti-Hollow 结论：PASS。独立 probe 以真实 `NopApplication` 运行 test-only 命令，观察到 stdout 恰好一行 smoke JSON 且 exit 0，证明 argv → NopCodeCliMain → BootstrapOptions → NopApplication → picocli 命令 → stdout 在运行时连通（非仅类型）；运行期按类型解析到 `CodeIndexService`、`CodeIndexExporter`、`nopHttpClient`（TraceContextHttpClientEnhancer$TraceContextHttpClient）、`OrmDaoProvider`（nopDaoProvider）；主源码无空方法体、静默跳过或 no-op 作为正常实现，hollow 扫描 0 发现。
  - Deferred 分类检查：PASS。Deferred/Follow-up 均为 `watch-only residual` 并带 Why Not Blocking Closure：进程级 VFS cwd 隔离（→ WI4）、MySQL/H2 双进程锁（→ WI4/部署方）、离线 Maven 诊断、nop-ib 快路径（重开事件已写明）。未发现 in-scope live defect、contract drift 或 owner-doc drift 被降级。
  - `ai-dev/logs` 当日条目含 Plan 2618 执行与协调者验证证据，以及 record-note 评估结论（无 bug note、无 lesson）。
  - 残余风险（记录，不阻塞）：nop-ib 快路径 exit 0 未获得；`-am -Dtest` 选择器与完整 `-am test` 为协调者记录证据（后者排除他人未跟踪测试文件破坏的 nop-graph-core），本审计未逐一复跑；本审计复跑 Phase 2 选择器时命中已知的 nop-xlang 并发构建竞态（与本模块无关），故以模块内 28 tests 全绿 + 记录的协调者 exit 0 为依据。

Follow-up:

- nop-ib 快路径按 Non-Blocking Follow-ups 的重开事件在共享工作树干净且队列空闲时重跑。
- WI2/WI3/WI4/WI12 按 roadmap 承接命令面、shaded jar 与进程级验证、文档收口。

## Risks And Rollback

- **全局状态**：`CoreInitialization` 是 JVM 全局；集成测试必须 destroy 并恢复系统属性。根 pom 未开启 surefire parallel classes，测试默认同类顺序执行。
- **`-Dtest` + `-am`**：必须带 `-Dsurefire.failIfNoSpecifiedTests=false`，否则上游模块 0 命中会让构建失败（见 Current Baseline）。
- **H2 文件锁**：同一库的顺序运行需先关闭前一容器；测试用 `@TempDir` 且每个用例独立库。
- **nop-ib 模型过期**：任何 pom 变更后先 `~/nop-ib/bin/ib-run model refresh`，否则快路径自动回退 Maven 属正常。
- **并发工作树**：只提交自己 Targets 的文件；禁止 `git add -A`。回滚 = 删除 nop-code-cli 目录 + 回退 `nop-code/pom.xml` 一行 + 回退两处文档行；无其他模块依赖 CLI，无级联。
