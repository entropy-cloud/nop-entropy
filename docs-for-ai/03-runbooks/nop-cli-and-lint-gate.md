# 安装与使用 nop-cli（含 Java lint 门禁）

> 面向在 **nop-entropy 仓库内**开发平台本身的开发者与 AI。
> 在外部业务应用项目中，nop-cli 的用法见 [`bootstrap-new-application.md`](bootstrap-new-application.md)。

## 0. 结论（当前状态）

`nop-cli` **可以正常执行**。仓库内已实测通过的路径：

| 能力 | 命令 | 实测结果 |
|------|------|---------|
| 版本/帮助 | `nop-cli --version` / `--help` | 正常，列出全部 25 个子命令 |
| 代码生成 | `nop-cli gen -t=/nop/templates/orm -o=<dir> <model>` | 正常，`demo-ddd.orm.xml` 生成 92 个文件 |
| 模型校验 | `nop-cli validate <model>` | 正常 |
| 模型格式转换 | `nop-cli convert -o=<out.xlsx> <model>` | 正常 |
| 文本搜索 | `nop-cli rg <args>` | 正常（ripgrep 兼容子集） |
| JSON 处理 | `nop-cli jq <expr>` | 正常 |
| **Java lint** | `nop-cli lint check <paths>` | 正常，65 条规则，退出码 0/1/2 |

启动开销约 1.4s/次（JVM + Quarkus uber-jar 启动），适合交互式使用，不适合高频批量调用。

## 1. 什么代码在什么地方

| 路径 | 作用 |
|------|------|
| `nop-runner/nop-cli-core/` | 全部命令行代码（`io.nop.cli` 包）。`NopCliApplication` 是入口，`MainCommand` 注册全部子命令 |
| `nop-runner/nop-cli/` | Quarkus 打包壳，只负责产出 uber-jar，源码里仅有一个占位类 `io.nop.cli_app.EmptyMain` |
| `nop-runner/nop-cli/target/nop-cli-<version>.jar` | 构建产物，约 57MB |
| `nop-tools/nop-lint/` | lint 引擎与规则库（`nop-lint-nop` 提供 65 条规则） |
| `tools/install-cli.sh` | 注册脚本：复制到 `~/.nop/cli` 并注册全局 `nop-cli` 命令 |

**注意版本号**：`nop-runner/nop-cli/pom.xml` **不继承 reactor 的 parent**，版本独立固定（当前 `2.0.0-BETA.1`），且依赖 `nop-cli-core:2.0.0-SNAPSHOT`。因此 jar 名与 `2.0.0-SNAPSHOT` 无关，脚本一律用 glob 匹配，**不要硬编码版本号**。

### 构建

```bash
./mvnw install -pl nop-runner/nop-cli-core -DskipTests
./mvnw install -pl nop-runner/nop-cli        -DskipTests
```

第一条必须先跑：`nop-cli` 的 uber-jar 会把 `nop-cli-core` 打进去。

## 2. 注册为全局命令（推荐）

```bash
bash tools/install-cli.sh
```

脚本做四件事：

1. 定位本 worktree 已构建的 uber-jar（glob 匹配，兼容任意版本号）
2. 复制到 `~/.nop/cli/nop-cli.jar`（先写 `.new` 再 `mv`，避免中断留下半个 jar）
3. 生成启动器 `~/.nop/cli/bin/nop-cli`
4. 在 PATH 目录注册 `nop-cli` 命令

**为什么复制 jar 而不是直接软链 worktree**：仓库通常以 git worktree 形式存在，worktree 可能被删除或重建，而全局命令应当继续可用。复制后的安装是自包含的。

### PATH 注册顺序

脚本按「已在 PATH 中」优先挑选，**不会自动修改你的 shell rc 文件**：

1. `~/.local/bin`
2. `~/bin`
3. `/usr/local/bin`

如果第一个命中的目录不在 PATH 中，脚本会打印一行需要追加到 rc 文件的命令（按 `$SHELL` 分别给出 `~/.zshrc` / `~/.bashrc` / `~/.profile`），由你自己决定。

若目录不支持软链（部分 Windows 环境），脚本退化为写入一个转发脚本。

### 验证（在普通命令行窗口中）

```bash
command -v nop-cli        # 应输出 ~/.local/bin/nop-cli 或等价路径
nop-cli --version
nop-cli --help
```

新开的终端窗口里也应当直接可用。若不可用，通常是 rc 文件改动未生效——重开窗口或 `source` 一次 rc 文件。

### 其他子命令

```bash
bash tools/install-cli.sh --build        # jar 不存在时先构建再安装
bash tools/install-cli.sh --unregister   # 移除 PATH 注册（保留 jar）
```

`--unregister` 会删除 `~/.local/bin`、`~/bin`、`/usr/local/bin`、`~/.nop/cli/bin` 下的注册项；删除 `~/.nop/cli` 目录才会真正移除 jar。

## 3. 缺省输出已经是安静的

nop-cli 每次启动会打印两块 banner（Quarkus 自带的 duck 图，以及 Nop 自己的 banner 文本）以及 Quarkus 的 INFO 启动日志。这些内容会污染管道（`nop-cli jq` 的结果、git hook 的输出），因此**已经写进 `nop-cli-core` 的缺省配置**，日常使用不需要传任何额外参数：

| 配置项 | 文件 | 值 |
|--------|------|-----|
| `quarkus.banner.enabled` | `nop-runner/nop-cli-core/src/main/resources/application.yaml` | `false` |
| `quarkus.log.level` | 同上 | `WARN` |
| `nop.banner.enabled` | 同上 | `false` |

实测：`nop-cli jq '.'` 的 stdout 只有 `{"x":1}`，无任何噪声。

> 若你在 fork 或旧版本 jar 上仍看到 banner，说明用的是没有上述配置的旧 jar，重跑构建即可。

`NOP_CLI_OPTS` 环境变量可追加 JVM 参数；`NOP_CLI_HOME` 可覆盖安装目录。

## 4. Java lint 门禁（已从 ast-grep 迁移到 nop-cli）

### 门禁规则

pre-commit hook 与 Java lint 包装脚本默认执行三条规则，它们就是原 ast-grep 规则集的迁移落点（规则 YAML 的 `metadata.source` 字段指回原 ast-grep 文件，血缘可机检）：

| 原 ast-grep 规则（规则 YAML 在仓库 ai-dev 目录下的 tools 子目录） | nop-lint 规则 | severity |
|------------------------------------------------------|--------------|----------|
| `java-lint-bare-runtimeexception.yml` | `nop/no-raw-exception` | warning |
| `java-lint-empty-catch.yml` | `nop/no-empty-catch` | warning |
| `java-lint-getmessage-only.yml` | `nop/no-log-getmessage` | warning |

### 为什么门禁只跑这三条

全量 65 条规则在存量代码上已有约 **69 处 error/warning 命中**（例如 `nop-stream/nop-stream-flow` 有 10 处 `nop/silent-swallow` error），直接全量开会立刻卡死正常提交。因此先按迁移前的等价范围守住门禁。

**扩大范围是明确的待办**，前置条件是先偿还存量命中。

### 为什么不用 `--max-warnings 0`

nop-lint 除规则诊断外，还会输出引擎级元诊断 `unused-disable-directive`（severity 固定为 `warning`）。它对**任何含失效抑制指令的文件**都会触发——而这些是存量债，提交里只是顺带碰到了该文件。若用 `--max-warnings 0`，这类与本次改动无关的存量问题会误杀提交。

因此 Java lint 包装脚本改为：用 `--format json` 跑一次，再**按 `ruleId` 精确过滤**只统计门禁规则自身的诊断。

### 入口

包装脚本位于仓库 ai-dev 目录下的 Java lint 包装脚本（**不在** docs 目录内，属平台自身开发工具）：

```bash
bash ai-dev/tools/run-java-lint.sh                     # 扫描全部 git 追踪的 .java
bash ai-dev/tools/run-java-lint.sh nop-ai nop-stream   # 扫描指定模块
bash ai-dev/tools/run-java-lint.sh --rules nop/no-empty-catch some/dir   # 自定义规则集
```

脚本按以下顺序解析 nop-cli，任一命中即可：

1. PATH 上的 `nop-cli`（要求**可执行**，见下方陷阱）
2. `~/.nop/cli/bin/nop-cli`
3. 本 worktree 的 `nop-runner/nop-cli/target/nop-cli-*.jar`

都不存在时，报错并给出 `bash tools/install-cli.sh` 指引。

全量扫描通过 `git ls-files '*.java'` 枚举后分批（每批 400 个）调用——15k+ 文件超出 argv 上限，且直接传仓库根目录会让 nop-lint 走到非 Java 夹具上。

**nop-lint 门禁过滤掉 `src/test/resources/_vfs/test/lint/`**：那里的 `invalid/*.java` 是故意写脏的测试数据，其违规由 nop-lint 自己的 RuleTestRunner 套件门禁断言。nop-lint 没有 ignore 机制，`--rules` 也挡不住（这些夹具违反的是真实规则），所以过滤必须发生在文件列表进 CLI 之前。

### pre-commit hook

`.githooks/pre-commit` 对暂存的 `.java` 文件（ACMR）执行门禁，退出码：0 通过 / 1 有门禁命中 / 2 用法或解析错误。

启用：

```bash
git config core.hooksPath .githooks
```

绕过：`git commit --no-verify`。

## 5. db-migration 命令（数据库迁移）

`nop-cli db-migration` 是数据库迁移引擎的 CLI 入口。它只注册引擎已经实现的操作，命令树：

```
nop-cli db-migration migrate [--dry-run [--sql]] [--fake --version V] [--allow-existing] [--out-of-order MODE]
nop-cli db-migration plan
nop-cli db-migration validate [--json] [--out-of-order MODE]
nop-cli db-migration info [--json]
nop-cli db-migration baseline --version V [--confirm]
nop-cli db-migration rollback (--to V | --count N | --last | --version V) [--dry-run] [--allow-destructive-rollback]
nop-cli db-migration rollback --fake --version V [--confirm]
nop-cli db-migration repair --version V (--resume | --compensate | --mark-applied | --align-checksum | --remove-failed)
nop-cli db-migration upgrade-ledger [--dry-run] [--cleanup]
```

共享选项（所有子命令可用）：`--query-space`、`--locations`、`--location-mode path=mode`、`--context`、`--label`、`--parse-mode`、`--fail-fast`、`--sql-escape-hatch`、`--allow-destructive-rollback`、`--lock-provider`、`--lock-wait-timeout`、`--lock-lease-time`、`--installed-by`。

规则：

- 子命令要求 `nop.db.migration.enabled=true`。命令不会隐式开启迁移路径：未开启时退出码 1 并提示该配置键。
- 迁移文件位置来自 `nop.db.migration.locations`（或 `--locations`），必须是存在的 VFS 目录；缺失或非目录是类型化失败，不会被当作“无迁移”。
- `--query-space` 可重复。多个 querySpace 按字典序逐个执行（同一时刻只处理一个），`--fail-fast` 决定失败后是否继续下一个。
- `--lock-provider` 在迁移引擎首次解析前写入全局配置。锁载体一经解析即冻结：请求不同载体是类型化失败（`nop.err.db-migration.lock-failed`），不会被静默忽略。
- CLI 进程在容器启动前把 `nop.db.migration.startup.enabled` 置为 false，因此启动期迁移 bean 不会在 CLI 进程内执行；用户显式配置 true 时会先 WARN 再覆盖。

退出码是确定性的：

| 退出码 | 含义 |
|---|---|
| 0 | 命令成功 |
| 1 | 其他失败：锁超时/丢失、账本升级未完成、校验或阻塞失败、未知异常 |
| 2 | 用法错误：未知子命令/选项、缺必填参数、`repair` 的动作不是恰好一个 |
| 3 | 需要人工修复：`nop.err.db-migration.migration-dirty`、`nop.err.db-migration.compensation-failed`；`validate` 的结果只有 `DIRTY_MIGRATION` 时 |

`validate` 是只读诊断：不持整轮迁移锁、不建账本、不写任何行。它按设计 04 §7.1 的问题码表输出文本或 `--json` 结构化结果；每个问题条目都携带 `repairActions`（可用修复动作，来自与 `repair` 相同的单一决策表，见下）。无 ERROR（含仅 WARN）退出码 0，ERROR 恰为 `DIRTY_MIGRATION` 退出码 3，其他 ERROR（含 `FAILED_MIGRATION` / `RUNNING_MIGRATION`）退出码 1。

`--out-of-order MODE` 只声明在 `validate` / `migrate` 上，覆盖 `nop.db.migration.out-of-order`（`fail` 缺省、`ignore`、`execute`）：`fail` 阻断，`ignore` 跳过且不写账本，`execute` 按文件顺序执行并由 `info` 标注乱序执行；未知值类型化失败。

`info` 是只读诊断：不持整轮迁移锁、不建账本、不写任何行。它按设计 04 §7.2 输出 12 个推导状态（已解析集合 × 账本，不存储重复状态）：文本为对齐表（version / type / state / applied / installedOn / ms / flags / errorCode / actions），`--json` 为同一模型的结构化数组（含 `repairActions`）；账本原始 token 保留在 `ledgerState`。正常退出码 0，读取/一致性失败（含未知账本 token）退出码 1，用法错误 2。

`plan` 是只读预览（设计 01 §5.2）：不持整轮迁移锁、不建账本、不写任何行、不执行任何语句。它读取与 `validate` 相同的 resolved×ledger 快照并跑同一判定器，把 12 个推导状态映射为七类视图（待执行 / 已应用 / 失败 / 缺失 / 乱序 / 基线 / 忽略）加显式的 `none`（无迁移模型的账本孤儿），每个版本键恰好一个 `{action, reason, executable}`：`executable` 当且仅当该版本被选中、单元决策为执行且没有阻断问题。文本逐版本一行（version / type / state / action / reason / executable / selected / flags / description / problems），末尾一行摘要计数（七类 + `none`、单独计数的 `running`、`blocked` 与派生的 `attention`）。退出码与 `validate` 相同：无 ERROR 为 0，ERROR 恰为 `DIRTY_MIGRATION` 为 3，其他 ERROR 为 1，用法错误为 2。账本结构不匹配（含 v1 形态）只报告 `LEDGER_SCHEMA_MISMATCH` 问题，不抛裸 SQL 错误。`--sql` 是正交的语句预览开关；`--json` 输出与文本同一结果模型的 JSON 文档（`schemaVersion: 1`，`mode: "plan"`，`timeZone` 记录时间编码时区，`takeover` 为只读接管探测视图），每个 querySpace 恰好一行、所有键恒在；`--sql` 与 `--json` 可组合。完整 schema（含 `migrate --dry-run` / 真实 `migrate` / `rollback` 文档与失败文档形状）见设计 04 §8.2。

`baseline` 接管存量库：`baseline --version V [--confirm]` 在 V 处写一条 `MARKED_RAN` + `baseline=true` + `type=BASELINE` 的历史行（不分配 APPLY attempt、不写 change 行、`fake` 保持 null），有效基线（该行与 `nop.db.migration.baseline-version` 的最大值）以下/等于的迁移被接管，不执行也不落种子行。`--version` 必填；提高基线需 `--confirm`，降低基线类型化拒绝。任意残留（`RUNNING` / `ROLLING_BACK` / `DIRTY`）退出码 3，其余前置条件拒绝为 1。

非空 schema 且账本不存在时，`migrate` 默认拒绝（`nop.err.db-migration.existing-schema-without-ledger`），提示先 `baseline` 或显式 `--allow-existing`。`--allow-existing` 只跳过该保护，不写基线行；探测只覆盖迁移脚本引用的表（尽力而为，无可探测表时 WARN 后放行）。

`migrate --dry-run` 是锁内精确预览（设计 04 §8.5，引擎入口 `migrateDryRun` 登记为 COMMAND）：它持有整轮迁移锁、读取锁内最新账本，复用与真实执行同一套接管探测（含 `--allow-existing`）、只读残留分类、锁内预检、单一选择函数、全函数单元决策、前置条件求值器与守卫求值器，并按需（`--sql`）用与执行相同的渲染器工厂渲染语句。它不引导账本、不写任何账本行（无种子行、无 `RUNNING`、无 change/history 行、无 `MARKED_RAN`、不 reset）、不捕获 before-image；遇残留只读分类并阻断（退出码 3，不 finalize、不写 `DIRTY`）。账本结构问题在残留扫描前只读探测：升级 marker 未到 `DONE` → `LEDGER_UPGRADE_INCOMPLETE`；一般结构不匹配（无 marker 的 v1 账本）→ `LEDGER_SCHEMA_MISMATCH`，均为类型化拒绝。每个条目报告等价域 `IN/OUT`（`equivalenceDomain`/`equivalenceReason`）：域内语句与真实执行逐条一致（由测试比对），域外（跨变更状态依赖 / 依赖账本的前置条件 / 依赖前序变更对象的守卫 / 逻辑 schema 投影）显式标注且不声称等价。退出码：预览完成且无阻断 0；`MIGRATION_DIRTY`（残留）3；其他类型化失败/渲染失败 1；用法错误 2。`--sql` 只能与 `--dry-run` 同用；`--fake` 与 `--dry-run` 互斥（CLI 与引擎两级校验）。锁载体自身的平台簿记（资源锁行/守卫表租约）是 dry-run 唯一允许的写入目标（资源锁载体在 H2 上无表）。`plan` 与 dry-run 的分工：`plan` 不持锁、不求值前置条件/守卫，适合离线审阅；`migrate --dry-run` 持锁求值，适合应用前最后检查。

`migrate --fake --version V` 只写一条 `SUCCEEDED+fake` 历史行（`fake=true`，分配一个 APPLY attempt，不写 change 行、不执行 DDL/DML），版本必须显式给出且不在基线范围内；`rollback --fake --version V [--confirm]` 只取消标记（`SUCCEEDED+fake → PENDING` 或非 baseline 的 `MARKED_RAN → PENDING`），不执行逆操作。两个变体在存在任意残留（`RUNNING` / `ROLLING_BACK` / `DIRTY`）时退出码 3；取消 `SUCCEEDED+fake` 行需要 `--confirm`。`--fake` 只接受 `--version` 选择器，不能与 `--dry-run` / `--to` / `--count` / `--last` / `--allow-destructive-rollback` 同时使用。

`--json`（`migrate` / `rollback`）：切换为每个 querySpace 一行 JSON 文档，与文本同一结果模型（plan D6，WI14）。真实执行 `mode` 为 `apply` / `rollback`，`rollback --dry-run --json` 复用 `RollbackPlan`（`mode: "rollback-dry-run"`）。失败（抛异常或结果型失败）输出同形的失败文档 `{schemaVersion, querySpace, command, mode, success:false, errorCode, errorMessage, exitCode}`（stdout 只含该文档；人类可读错误行在 stderr）。时间一律 ISO-8601 UTC（`Z`），`timeZone` 记录编码时区；`mode` 取代布尔 `dryRun`。`validate --json` / `info --json` 的形状不变。`rollback --sql` 未注册（登记为 deferred）。

`repair` 每次只执行一个显式动作（`--resume` / `--compensate` / `--mark-applied` / `--align-checksum` / `--remove-failed`），必须带 `--version V`；`--mark-applied` / `--align-checksum` / `--remove-failed` 需要 `--confirm`，`--compensate` 在需要时另需 `--allow-destructive`。`validate` / `info` 的 `repairActions` 给出该版本可用的动作（残留码来自恢复门，非残留码来自唯一的显式分类器），但从不自动选择：缺动作或给多个动作仍是用法错误（退出码 2）。`--mark-applied` 写入的是 `SUCCEEDED+fake` 行，可用 `rollback --fake --version V --confirm` 取消；`LEDGER_SCHEMA_MISMATCH` 没有 repair 动作，只能用 `upgrade-ledger`。

尚未注册的子命令：`generate`。调用未注册的命令或选项是用法错误（退出码 2），不会返回成功。

## 6. 已知问题与陷阱

### PATH 上的失效注册会赢下查找

`command -v nop-cli` 只看「是否存在」，不验证「是否可执行」。若某个早期 PATH 目录里留有指向已删除 worktree、或指向**非可执行**文件的软链，查找会命中它，随后 exec 失败。

`run-java-lint.sh` 用 `[ -x "$found" ]` 做了防护。本仓库历史上就有一个这样的例子：`/usr/local/bin/nop-cli` 指向 `.opencode/script/nop-cli.sh`，而该文件当时是 644 权限。

`.opencode/script/nop-cli.sh` 现已改为：优先转发到 `~/.nop/cli` 的安装副本，其次回退到本 worktree 的 jar，且 jar 名改为 glob 匹配（原先硬编码 `2.0.0-BETA.1`，版本一变即失效）。

### 目录扫描可能被非 Java 夹具打断

`nop-cli lint check <目录>` 会递归遍历目录。当目录里存在**故意写坏的**非 Java 夹具时会抛异常并以退出码 2 中断，例如 `nop-format/nop-ooxml/nop-ooxml-docx/src/test/resources/a.xml`（多根 XML）。因此：

- 全量扫描走 `git ls-files '*.java'` 而不是传目录根
- 指定目录时尽量指向 `src/main/java`

### `lint --help` 不可用

`nop-cli lint` 没有自己的 help 选项，`--help` 会被当成子命令名并报用法错误。参数面见 `CliOptions.USAGE`：

```
usage: nop-lint check <path>... [--profile fast|standard|deep] [--fix|--fix-dry-run]
       [--baseline <file>|--baseline-check <file>|--write-baseline <file>]
       [--format console|sarif|checkstyle-xml|json|junit-xml]
       [--max-warnings <n>] [--rules <id,id,...>] [--cache <file>]
```

### `--version` 显示的是硬编码字符串

`nop-cli --version` 输出 `nop-cli 2.0`，来自 `MainCommand` 上 picocli 的 `version` 属性，与 jar 的真实版本 `2.0.0-BETA.1` 无关。查真实版本看 jar 文件名。

### `jq` 数字输出为小数

`echo '[1,2,3]' | nop-cli jq 'map(.*2)'` 输出 `[2.0,4.0,6.0]` 而非 `[2,4,6]`。管道下游若做精确数值比较需注意。

### `diff` 子命令（已注册，慎用旧版语义）

`CliDiffCommand` 已加入 `MainCommand` 的 `subcommands`，`loadModel` 恒定加载 `newModelPath` 的缺陷已修（oldModel 走 `loadModel(oldModelPath)`）。它对比的是**模型对象**而非任意文件，使用前先确认两个模型路径可被同一 loader 加载。

### CI lint 门禁(maven.yml build job)

自 JDK 25 统一与 CI 迁移后,`.github/workflows/maven.yml` 的 build job 在 JDK 25 下全 reactor `mvn -B package` 构建(含 `nop-cli` uber-jar,release=25),随后运行仓库工具 `run-java-lint.sh`(Java lint 门禁包装脚本,位于 ai-dev 仓库工具区)无参全仓扫描(3 条 gate 规则:nop/no-raw-exception、nop/no-empty-catch、nop/no-log-getmessage;fixture/bench-corpus 过滤内建),退出码非 0 即 job 失败。本机 pre-commit hook(`.githooks/pre-commit`,经 `core.hooksPath` 启用)与 CI 扫描同一脚本同一规则集。

## 7. 相关文档

- [`bootstrap-new-application.md`](bootstrap-new-application.md) — 外部应用项目里的 nop-cli 用法
- [`../01-repo-map/where-things-live.md`](../01-repo-map/where-things-live.md) — 仓库结构索引
- [`../01-repo-map/module-groups.md`](../01-repo-map/module-groups.md) — 模块分组与依赖
- [`../02-core-guides/model-first-development.md`](../02-core-guides/model-first-development.md) — 模型优先开发与生成链路
