# nop-code 命令行工具（nop-code-cli）设计

**范围**：`nop-code` 模块组中的 `nop-code-cli` 子模块（进程入口、命令面、输出契约、bootstrap）
**状态**：目标架构

> 本档为规范性文档：只描述当前有效设计；变更历史见 git 与 AI 开发记录区的时效性文档。

---

## 一、设计结论

1. **新增 `nop-code-cli` 子模块**（挂在 `nop-code` 模块组下）：坐标 `io.github.entropy-cloud:nop-code-cli:1.0.0-SNAPSHOT`（继承 `nop-code` 父 pom），包名 `io.nop.code.cli`，入口 `io.nop.code.cli.NopCodeCliMain`，以 shaded uber-jar 交付。不改 `nop-cli-core`，不扩展 `nop-ib`。
2. **CLI 是薄适配器**：只拥有参数解析、路径与 `indexId` 校验、stdout/stderr 路由、退出码映射；能力全部来自 `ICodeIndexService`、`ICodeIndexExporter`、`GraphExporter` 与 `IResourceDependencyIndexService`，不解析源码、不建图、不改写结果。
3. **进程契约**：一次调用一个命令、一个 stdout 载荷文档、stderr 只放诊断；退出码 `0` 成功 / `1` 执行失败 / `2` 用法或输入错误。`NopException` 错误码是 stderr 诊断字段，不充当进程退出码。
4. **一次性进程 + 外部状态**：默认 H2 文件库（`~/.nop-code/db`），可切 H2 内存库或 MySQL；无守护进程、无 HTTP、无后台调度。
5. **导出契约不重写**：`export` 原样输出 `ExportResultDTO.singleJson`；`--split` 由既有 exporter 写 `manifest.json` + NDJSON。`formatVersion`、集合名与字段白名单是稳定接口。

## 二、背景与动机

`nop-code` 是多语言代码索引与语义分析模块组（子模块清单以 `nop-code` 父 pom 的 `<modules>` 为准），部署形态是 Quarkus Web 应用，消费方通常经 GraphQL 引擎分发的 HTTP 端点访问。AI 代理、知识库构建与 CI 需要一次性进程入口：`ICodeIndexService.indexDirectory(...)`、`ICodeIndexExporter.exportIndex(indexId, options)`、`exportGraph(...)` 与符号查询方法都已在进程内可用，缺的只是进程契约。

## 三、核心设计

### 3.1 模块归属与坐标

**结论：新增 `nop-code-cli`，位于 `nop-code` 模块组内。**

```mermaid
flowchart LR
    C["AI / 知识系统 / CI"] -->|"argv + stdout + exit code"| CLI["nop-code-cli"]
    CLI --> SVC["ICodeIndexService"]
    CLI --> EXP["ICodeIndexExporter"]
    SVC --> DB[("H2 file / MySQL")]
    EXP --> DB
    SVC --> VFS["VirtualFileSystem<br/>被索引项目"]
```

- 坐标 `io.github.entropy-cloud:nop-code-cli:1.0.0-SNAPSHOT`，父 pom `nop-code`；入口 `io.nop.code.cli.NopCodeCliMain`，命令名 `nop-code`。
- 交付物：`maven-shade-plugin` 单 jar（`finalName=nop-code`），`Main-Class` 为入口类；保留 `_vfs/**`，用 `ServicesResourceTransformer` 合并 `META-INF/services/**`。
- 模块登记：`nop-code` 父 pom 的 `<modules>` 增加一行；根 `pom.xml` 已包含 `nop-code`。
- 依赖方向：`nop-code-cli → nop-code-service`（运行时含 `nop-code-meta`/`nop-code-dao`）；nop-code 其他模块不反向依赖 CLI。Java 基线沿用 nop-code 的 Java 21 release。

#### 运行时依赖

| 依赖 | 作用 | scope |
|---|---|---|
| `nop-code-service`、`nop-code-meta`、`nop-code-dao` | 索引/导出/查询、ORM 模型、BizModel | compile |
| `nop-boot`、`nop-ioc`、`nop-orm`、`nop-config` | 独立进程启动与容器 | compile |
| `picocli` | 命令树 | compile |
| `h2` | 缺省数据源 | runtime |
| `mysql-connector-j` | `--db jdbc:mysql:` | runtime |
| `nop-http-client-jdk` | 满足 nop-ai 默认 bean 图的 `nopHttpClient` 条件装配 | runtime |
| `logback-classic` | SLF4J 绑定，日志落 stderr | runtime |

- H2/MySQL 驱动在 `nop-code-service`（及 `nop-biz`）中只是 test scope，CLI 必须自己声明 runtime，否则 `--db` 在运行期才 `ClassNotFound`。
- `nop-ai-core` 的 HTTP 客户端依赖是 optional；`nopHttpClient` 以 `nopRawHttpClient` 为条件，缺 `IHttpClient` 实现时容器启动报 `not-find-bean-with-type`。CLI 声明 `nop-http-client-jdk`（与 `nop-code-service` 测试 classpath 的既有做法一致）；部署方提供其他 `IHttpClient` 时可排除它。

#### 打包合并策略

- `application.yaml`、`logback.xml` 是 jar 根资源，不参与 VFS 合并；shade 过滤器从依赖 artifact 中排除同名项，CLI 自身副本唯一。
- `_vfs/**`：`_module` 是唯一允许重复的资源（零字节）；其他重复路径在 `nop.core.resource.check-duplicate-vfs-resource=true`（平台缺省）下会导致启动失败，而 shade 对未转换资源是静默 first-wins（重复路径只在 DEBUG 日志提示后丢弃），所以“扫描 shaded jar 查重复”在输出侧不可观测。CLI 保留运行时重复检测，并增加打包测试：对 shade 的输入集（模块输出 + runtime artifacts）做路径多重集扫描，非 `_module` 的 `_vfs` 路径必须全局唯一、所有 `_module` 必须零字节；对输出 jar 断言每路径单份，且非 `_module` 的 `_vfs` 路径集合等于输入的唯一集合。

### 3.2 进程模型与 Bootstrap

CLI 不启动服务器，只走 `NopApplication`（`nop-boot`）的独立进程启动路径；`CoreInitialization` 完成配置、VFS、IoC 初始化，不使用 Quarkus。销毁由 `NopApplication` 注册的 shutdown hook 完成，CLI 不重复调用 `CoreInitialization.destroy()`。

```
main(argv):
    cmd = new CommandLine(new NopCodeRootCommand())
    try: parse = cmd.parseArgs(argv)
    catch ParameterException e: err.println(e.message); cmd.usage(err); return 2

    if parse.isUsageHelpRequested() or parse.isVersionHelpRequested():
        return cmd.execute(argv)                 # 0；不校验 --db、不启动容器

    try: boot = readBootstrapOptions(parse)       # --db / --data-dir / --artifact-root
         validateBootOptions(boot)               # --db 语法与含密钥拒绝
    catch NopException e: printDiagnostic(e); return 2   # argv 输入错误

    try: applyBootOptions(boot)                  # 路径规范化、建目录、设系统属性
    catch NopException e: printDiagnostic(e); return 1   # 环境错误

    try:
        return new NopApplication().run(argv, () -> cmd.execute(argv))
    catch Exception e:
        printDiagnostic(e); return 1              # 容器启动失败
```

- `--help`/`--version` 在首次解析成功后短路，判定沿解析结果链（根命令到最深匹配子命令）任一层请求即成立：即使 `--db` 非法也返回 0，且不校验 `--db`、不创建数据目录、不启动容器。根命令与每个子命令都提供 `--help`/`--version`，`--version` 输出与根命令相同的版本行。解析本身的语法错误（未知选项、选项缺值、非法枚举值）仍返回 2，help 不掩盖它们。

#### 全局选项与数据源

| 选项 | 取值 | 缺省 |
|---|---|---|
| `--db <spec>` | `mem` / 文件路径 / `jdbc:h2:...` / `jdbc:mysql:...` | `jdbc:h2:file:<data-dir>/db` |
| `--data-dir <dir>` | 目录 | `${user.home}/.nop-code` |
| `--artifact-root <dir>` | 目录（split 导出根） | `<data-dir>/artifacts` |
| `--stacktrace` | flag | false |

- 所有路径参数（`--project`、`--db` 路径形式、`--data-dir`、`--artifact-root`、`--out`）相对调用时工作目录解析为绝对路径并 `normalize()`；`--db` 的 `jdbc:` 形式不解析路径。
- `--db` 的 H2 路径形式拼为 `jdbc:h2:file:<绝对路径>`（`/` 分隔）；`mem` 拼为 `jdbc:h2:mem:nop-code-cli;DB_CLOSE_DELAY=-1`；`jdbc:h2:`/`jdbc:mysql:` 原样使用（未知前缀抛 `nop.err.code.cli.invalid-db-spec`）并按前缀选择 `org.h2.Driver`/`com.mysql.cj.jdbc.Driver`。
- 用户名/密码不设命令行参数：沿用平台配置链（`NOP_DATASOURCE_USERNAME`/`NOP_DATASOURCE_PASSWORD` 或 `application.yaml`）。`--db` 拒绝含用户信息或 `user`/`username`/`password`/`passwd`/`pwd` 参数（大小写不敏感，覆盖 H2 `;USER=`/`;PASSWORD=` 与 MySQL `user=`/`password=`）的 URL（`nop.err.code.cli.db-url-contains-secret`）。
- 自带 `application.yaml` 只放稳定默认：H2 驱动、`sa`/空密码、`nop.orm.init-database-schema=true`、关闭 banner、`nop.application.locale=en` 与 VFS 隔离项。表结构由 `DataBaseSchemaInitializer` 逐表 `existsTable` 后建表，可重复运行。数据目录不可创建/不可写抛 `nop.err.code.cli.data-dir-not-writable`（退出码 1）；artifact 根目录不可创建/不可写抛 `nop.err.code.cli.artifact-root-not-writable`（退出码 1，不复用语义不符的 data-dir 码）。
- **为什么缺省文件库**：一次调用一个命令，`index` 与随后的 `export`/`symbol` 必然跨进程；内存库会让读命令永远找不到索引，`mem` 只用于一次性流水或测试。H2 文件库同一 `data-dir` 单进程（第二个进程启动期文件锁失败，退出码 1）；并发用独立 `--data-dir` 或 MySQL。

#### VFS 与项目目录

- VFS 由 `CoreInitialization` 初始化；模块发现靠各 jar 的 `_vfs/nop/code/_module` 标记。JVM 模式不依赖 `nop-vfs-index.txt`（仅 GraalVM native 必需），CLI 不生成它。
- `application.yaml` 显式隔离运行目录：`nop.core.resource.include-current-project-resources=false`、`nop.core.resource.dir-override-vfs=`（空值即关闭；平台缺省为 true 与 `./_vfs`）。否则在任意项目目录执行时，他人的 `_vfs` 会混入 CLI 自身的 VFS。
- `--project <dir>`：`Path.of(raw).toAbsolutePath().normalize()` 后 `toRealPath()`；必须是已存在、可读的目录，符号链接解析为真实路径。规范化路径直接传给 `indexDirectory`，由 `CodeIndexService.resolveVfsPath` 转成 `file:` URI 并持久化为 `rootPath`；CLI 不重复实现 Windows 盘符归一化。不存在/非目录抛 `nop.err.code.cli.project-not-found`/`project-not-directory`（退出码 2）。

### 3.3 命令树（唯一契约表）

`nop-code [global-options] <command>`；`--help`/`--version` 由 picocli 在根命令与每个子命令上提供（stdout，退出码 0）。所有 `--index-id` 须匹配 §3.6 的格式；除 `index` 建索引模式外均为必填。

| 命令 / 子命令 | 位置参数 | 选项（取值域；缺省；必填性） | 互斥 / 依赖 |
|---|---|---|---|
| `index` | 无 | `--project <dir>`；`--index-id <id>`（可选，缺省派生）；`--file-pattern <glob>`（可选，缺省=已注册语言扩展名）；`--no-metrics`（flag，false） | 四种模式恰好一种：`--project` / `--list` / `--stats` / `--delete` |
| `index --list` | 无 | 无 | 与 `--project`、`--index-id`、`--stats`、`--delete` 互斥 |
| `index --stats` | 无 | `--index-id <id>`（必填） | 与 `--list`、`--delete`、`--project` 互斥 |
| `index --delete` | 无 | `--index-id <id>`（必填） | 同上 |
| `export` | 无 | `--index-id <id>`（必填）；`--collections <c,...>`（逗号分隔，缺省=全部）；`--split`（flag）；`--debug`（flag）；`--skip-semantic-edges`（flag）；`--out <file>`；`--force`（flag） | `--split` 与 `--out` 互斥；`--force` 只与 `--out` 同用 |
| `resource-deps` | 无 | `--index-id <id>`（必填）；`--force`（flag，false） | 依赖索引已存在；资源根取自该索引行的 `rootPath`，不接受 `--project` |
| `graph` | 无 | `--index-id <id>`（必填）；`--format json\|graphml\|mermaid`（大小写不敏感，缺省 `json`）；`--community-view`（flag）；`--out <file>`；`--force`（flag） | `--force` 只与 `--out` 同用 |
| `symbol find` | 无 | `--index-id <id>`（必填）；`--query <q>`；`--kind <k,...>`（`CodeSymbolKind` 枚举名，可重复，缺省=全部）；`--package <p>`；`--offset <n>`（long ≥0，缺省 0）；`--limit <n>`（int >0，缺省 20） | — |
| `symbol get` | 无 | `--index-id <id>`（必填）；`--id <symbolId>` XOR `--qualified-name <qn>` | 两个选择器恰好一个 |
| `symbol outline` | 无 | `--index-id <id>`（必填）；`--file <path>`（必填；索引内已存路径原文，不做绝对化或前缀匹配） | — |
| `symbol source` | 无 | `--index-id <id>`（必填）；`--qualified-name <qn>`（必填）；`--no-body`（flag，false） | — |
| `symbol refs` | 无 | `--index-id <id>`（必填）；`--qualified-name <qn>`（必填）；`--kind <k>`；`--limit <n>`（int >0，缺省 50） | — |
| `symbol type-hierarchy` | 无 | `--index-id <id>`（必填）；`--qualified-name <qn>`（必填）；`--direction super\|sub\|both`（缺省 `both`）；`--max-depth <n>`（int >0，缺省 5） | — |
| `symbol call-hierarchy` | 无 | `--index-id <id>`（必填）；`--qualified-name <qn>`（必填）；`--direction incoming\|outgoing\|both`（缺省 `both`）；`--max-depth <n>`（int >0，缺省 3） | — |

- `index` 的模式冲突/缺失由命令抛 `ParameterException`（退出码 2）；`--stats`/`--delete` 的索引选择器只有 `--index-id`，不存在位置参数 id。
- 读命令与 `--stats`/`--delete` 在执行前经 `getIndexIds()` 校验索引存在，不存在抛 `nop.err.code.index-not-found`（退出码 1）。
- `index --delete` 成功输出 `{"indexId":"...","deleted":true}`；不存在即上面的错误，不做静默幂等。删除的并发控制由 `CodeIndexService.deleteIndex` 内部的 per-index 锁承担，CLI 不另加锁。
- 枚举值大小写不敏感（picocli `setCaseInsensitiveEnumValuesAllowed(true)`）；`--kind` 非法枚举值是用法错误（2）。
- `symbol type-hierarchy` / `symbol call-hierarchy` 的 `--direction` 同样大小写不敏感，CLI 传给服务的是规范化小写值（服务按小写字符串比较）；`--max-depth` 必须 >0，缺省分别为 5 / 3，服务内部的 50 上限钳制属服务语义，CLI 不复制。

- `resource-deps` 是独立顶层命令，不是 `index` 的第五种模式：`index` 仍然恰好是 `--project` / `--list` / `--stats` / `--delete` 四种模式之一，四模式规则不因该命令改变。
- `resource-deps` 是写触发而非只读查询：调用 `IResourceDependencyIndexService.indexResourceDependencies(indexId, rootPath)` 构建并持久化 `NopResourceDependency` 边，并回写索引的图指纹与提取器聚合。
- 资源根不来自命令行：它取该索引行持久化的 `rootPath`（`ICodeIndexService` 的加性只读访问器），与索引同源，同一 indexId 的索引与资源图因此不会指向不同目录。根不可用（缺失、作为“无根”哨兵的 `/`、非目录、不可读）抛 `nop.err.code.cli.index-root-invalid`（退出码 1）。
- 执行前经 `getIndexIds()` 校验索引存在：资源根与图指纹都住在该索引行，服务对不存在的索引会静默跳过指纹回写；不存在抛 `nop.err.code.index-not-found`（退出码 1）。
- `--force` 只放宽 §3.4 的零边守卫，不放宽索引存在、资源根或服务失败校验。

### 3.4 输出与退出码契约

**stdout**：每次成功调用恰好一个载荷文档 + 一个换行；不混入日志、进度或警告。`--help`/`--version` 输出文本，其余命令输出 JSON（`graph` 的 GRAPHML/MERMAID 为文本）。

- **`graph` 的文档通道**：服务返回的文档先去掉尾部换行、再写恰好一个 `\n`（正文不改写）；`--out` 写原文档字节、不追加换行，回执 `bytes` 是写盘内容的 UTF-8 字节数。
- **`graph` 的格式取值分两层**：传给服务的是 `GraphExporter` 的规范大写名（`JSON`/`GRAPHML`/`MERMAID`），`--out` 回执的 `format` 是规范化小写标识（`json`/`graphml`/`mermaid`），不随输入大小写变化。
- **`graph` 的 null 与空图**：`exportGraph` 返回 null 不是成功载荷——命令以执行失败退出（1），stderr 一行诊断，stdout 不写 `null`；空调用图是合法文档（JSON 的 `nodes`/`edges` 为空数组，mermaid 只有 `graph LR` 头），退出 0。
- **`symbol *` 的载荷**：服务返回值的直接 JSON 序列化（DTO/`PageBean`/列表），不增删字段、不包装信封；服务返回 null 时写 `null` 并退出 0，空列表写 `[]`；`find` 恒为 `PageBean`（即使无命中）。`find --kind` 是 `CodeSymbolKind` 枚举（逗号分隔、可重复、大小写不敏感、去重），`refs --kind` 是不透明的 usage kind 字符串（服务做等值过滤，CLI 只拒绝空值）；`--offset` 必须 ≥0、`--limit` 必须 >0，越界在调用服务前以用法错误（2）拒绝。
- **层级命令的未知符号**：`getTypeHierarchy` 对未知 qualifiedName 返回 null，`getCallHierarchy` 返回只有根节点的 DTO，这是服务既有语义；CLI 不添加自己的符号存在性判定、不强行统一，两者都原样输出并退出 0。

| 命令 | stdout 载荷 |
|---|---|
| `index`（建索引） | `{"command":"index","indexId":"...","projectPath":"...","fileCount":N,"metrics":"materialized\|skipped\|failed"}` |
| `index --list` | `{"indexIds":[...]}`（排序） |
| `index --stats` | `IndexStatsDTO` 序列化 |
| `index --delete` | `{"indexId":"...","deleted":true}` |
| `export`（stdout） | `singleJson` 原文 |
| `export --out` / `--split` | 回执 `{"indexId":"...","formatVersion":1,"path":"...","bytes":N}`；split 为 `{"indexId":"...","formatVersion":1,"artifactDir":"...","manifestPath":"..."}` |
| `resource-deps` | `{"command":"resource-deps","indexId":"...","rootPath":"...","edgeCount":N,"graphFingerprint":"..."\|null}` |
| `graph` / `graph --out` | 文档原文；写文件时回执 `{"indexId":"...","format":"...","path":"...","bytes":N}` |
| `symbol *` | DTO/`PageBean`/列表 JSON；查不到时 `null`，退出 0 |

**stderr**：诊断。`NopException` 一行：`nop-code: error: <message> (code=<errorCode>)`；非 `NopException` 一行摘要，`--stacktrace` 时追加栈。日志经自带 `logback.xml` 固定到 stderr（缺省 WARN）；banner 与启动成功提示关闭（`nop.banner.enabled=false`）。

| 退出码 | 含义 | 判定 |
|---|---|---|
| 0 | 成功 | 命令返回正常结果 |
| 1 | 执行失败 | 容器/数据源/IO/服务调用失败；`NopException`；未预期异常 |
| 2 | 用法或输入错误 | picocli `ParameterException`；`--db` 语法/含密钥；命令模式冲突；`indexId` 格式非法 |
| 130 | 中断 | JVM 对 SIGINT 的缺省行为，不由 CLI 定义 |

映射规则：**错误码不参与退出码计算**。`NopException` 一律映射为 1，错误码只写 stderr；不沿用 `NopExitCodeExceptionMapper` 透传 `ErrorBean.status`（nop-code 错误码缺省 `status=-1`，Unix 上会变成 255）。picocli `IExecutionExceptionHandler` 负责映射，`IParameterExceptionHandler` 保留 2。

- **`index` 建索引的两段式语义**：`ICodeIndexService.indexDirectory` 是命令主结果，其失败（含 `NopException`）按上表退出 1；随后的 `ICodeIndexService.materializeGraphMetrics` 是后置增强，不改变主结果。载荷 `metrics` 三值：`skipped`（`--no-metrics`，未调用）、`materialized`（调用正常返回）、`failed`（调用抛出异常）。`failed` 时 CLI 在 stderr 输出一行显式警告并照常写出载荷，**退出码保持 0**：索引已成功落库，且 `ICodeIndexService.materializeGraphMetrics` 的契约声明 metric 失败不影响索引本身；把后置增强失败升级为命令失败会让调用方误判索引不可用。该路径不重试，警告恒为一行（不带栈）。

- **`resource-deps` 的写触发语义**：退出码 0 表示该 index 的旧资源依赖边已被清除、新边已落库，且 `NopCodeIndex.graphFingerprint`/`graphExtractors` 已按落库后的全量 resolved 边重写（没有 resolved 边时指纹为 null）。载荷的 `edgeCount` 是本次落库边数（含未解析边），`graphFingerprint` 是回写后的索引指纹。重复执行是整图替换而不是追加，不产生重复边。该服务先删除该 index 的全部旧边、再收集并在独立事务中落库，因此**调用一旦开始，任何失败都可能留下已清除或不完整的资源图**。
- **零边守卫（钉死事后分支）**：服务返回后，若 `edgeCount == 0` 或索引图指纹为 null，命令退出 1，stdout 不写成功载荷。stderr 缺省固定两行、顺序固定：先一行警告 `nop-code: warning: the resource graph of index '<id>' may have been cleared; rerun with --force to accept an empty result`，随后一行 `nop-code: error: <message> (code=nop.err.code.cli.empty-resource-graph)`。警告由命令写出、错误行由统一异常处理器写出，故顺序恒定。`--force` 接受该结果（退出 0、照常输出载荷），但同一警告仍写入 stderr；没有 `--force` 时不得接受。
- **调用后异常的守卫**：`indexResourceDependencies` 抛出任何异常时，命令先在 stderr 写恰好一行警告 `nop-code: warning: the resource graph of index '<id>' may have been cleared or left incomplete by the failed rebuild`，再重抛由统一异常处理器写标准错误行（`NopException` 一行 `<message> (code=<errorCode>)`，其他异常为单行摘要）；退出 1。`--force` 不接受服务失败（§3.3）。索引存在性、资源根与服务 bean 解析发生在调用之前，这些失败不输出数据损失警告。
- 不采用前置拒绝的理由：判定“是否存在可解析模型”必须重复服务的模型发现与加载（CLI 不得复制），且“全部加载失败”只有加载后可知；只查后缀的前置启发式既覆盖不了该情形，又会把“哪些文件可索引”变成第二事实源。`--force` 是显式逃生口，不是缺省路径。

### 3.5 复用边界与确定性

- 能力映射：`index` → `indexDirectory` + `materializeGraphMetrics`；`export` → `ICodeIndexExporter`（集合清单的唯一事实源是 `CodeIndexExporter.ALL_COLLECTIONS`）；`graph` → `exportGraph`（格式名由 `GraphExporter` 定义）；`symbol *` → `ICodeIndexService` 查询方法。
- `resource-deps` → `IResourceDependencyIndexService.indexResourceDependencies(indexId, rootPath)`（写触发）。资源根与图指纹经 `ICodeIndexService` 的加性只读访问器取得；CLI 只校验参数与索引状态、路由输出、映射退出码，遍历、加载、边提取、落库与指纹计算都属于该服务。底层索引内容、边类型、图模型与查询语义的 owner 是 [deep-nop-analysis-design.md](../nop-deep-analysis/deep-nop-analysis-design.md)，此处只链接不复制。
- 图指纹不经 `NopCodeResourceGraphBizModel.getGraphFingerprint` 或 `IndexStatsDTO` 取得：前者是 BizModel 直调（本节禁止），后者不携带该字段且不扩展。
- **`index` 的两段式能力映射**：`index --project` = `indexDirectory`（主结果；参数为规范化绝对路径与可选 file pattern，未给 pattern 时传 null，由语言适配器注册表过滤）→ 除非 `--no-metrics` 否则 `materializeGraphMetrics`（后置增强，语义见 §3.4）。CLI 不复制语言注册表、不重试、不吞掉索引本身的错误。
- **不直接调用 BizModel**：`INopCodeIndexBiz`/`INopCodeSymbolBiz` 只声明了 `ICrudBiz` 的 CRUD 方法，自定义查询不在 `I*Biz` 契约上；`ICodeIndexService` 才是稳定服务契约。**不启动 GraphQL 引擎**：进程内调用不需要 schema/selection/auth 层。`resource-deps` 同理：资源根与图指纹来自服务访问器，不调用 `NopCodeIndexBiz`/`NopCodeResourceGraphBizModel`。
- **导出确定性**：`export` 不重新序列化；同一 indexId 两次导出字节级一致（集合按稳定键 + id 排序，manifest 与导出体无时间戳）。artifact 目录名 `<indexId>-<timestamp>` 不在确定性承诺内。`graph`/`symbol` 无字节级确定性承诺，CLI 不重排制造假象。

### 3.6 安全与鲁棒性

- **indexId**：`^[A-Za-z0-9][A-Za-z0-9_-]{0,35}$`（≤36，对齐 ORM `codeId` 的 `VARCHAR(36)`），拒绝 Windows 保留设备名。它同时是主键和 artifact 目录名的第一段，必须是无分隔符单路径段；点号禁用（`..` 不可能），`/`、`\`、空白拒绝（`nop.err.code.cli.invalid-index-id`）。缺省 `code-` + `sha256(规范化项目路径)` 前 16 个十六进制字符：哈希输入是该绝对路径的 UTF-8 字节，路径以 `/` 分隔且不带末尾分隔符（Windows 形如 `C:/work/x`），同一目录的不同分隔符/相对写法经规范化后派生同一 id。
- **路径**：只索引 `toRealPath()` 后的绝对目录（`..` 不可能残留，符号链接被解析）；`--out`、`--artifact-root` 同样规范化。产物不写被索引仓库。`resource-deps` 的资源根不是命令行路径：它取自索引行的 `rootPath`，CLI 不重新归一化、也不调用 `normalizeVfsPath`（存储值已由索引侧归一），只用平台 VFS 解析校验其存在且为目录，且不得是表示“无根”的 `/`；不满足抛 `nop.err.code.cli.index-root-invalid`（退出码 1）。
- **有界输出**：单 JSON 由既有 `nop.code.export.single-json-max-bytes`（缺省 256MB）拒绝超限，CLI 捕获 `nop.err.code.export-payload-too-large` 后提示 `--split`，不自动重试；`--split` 的 NDJSON 逐集合写、逐行消费，CLI 不额外聚合。
- **原子写**：`--out` 同目录临时文件 + 原子移动（`nop-cli-core` 的 `CliJqCommand.writeFileAtomically` 是先例）；已存在且无 `--force` 时拒绝（`nop.err.code.cli.output-exists`，退出码 1）；父目录不存在/不可写或原子移动失败 → `nop.err.code.cli.output-not-writable`（退出码 1，`path` 参数），失败不得留下半写文件。写盘内容与 stdout 规范化各自独立（§3.4）：文件保留服务原文档，规范化只作用于文档通道。
- **不泄漏密钥**：`--db` 的 URL 拒绝凭据参数并做大小写不敏感检查；诊断中的 JDBC URL 脱敏；凭据只走环境变量/配置。导出默认不含源码与解析中间字段（`--debug` 才带）；CLI 不序列化配置或环境变量。
- **访问策略**：CLI 不注入 `IndexAccessPolicy`（headless 缺省 Permissive）；多租户与 `allowedLocalRoot` 白名单是部署方策略，`--project` 规范化不是它的替代。

### 3.7 测试契约

**单元测试**（不启动容器）：`--db` 规格映射与相对路径解析；含密钥 URL 的大小写变体拒绝；indexId 字符/长度/保留名/缺省派生；项目路径规范化与不存在/非目录；`NopException → 1`（不得 -1/255）、`ParameterException → 2`、成功 → 0、失败时 stdout 为空；`--out` 原子写与覆盖保护；`--help`/`--version` 在非法 `--db` 下仍为 0。

**端到端测试**（`JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`；调用命令层入口，不调 `main`）：`@TempDir` 最小 Java 工程 `index --project ... --index-id ...` → `export --collections symbols,calls`（`formatVersion=1`、白名单字段）；两次导出一致；`--split` 的 manifest rows = NDJSON 行数；未知集合 → 1 + `nop.err.code.export-unknown-collection`；不存在 indexId → 1 + `nop.err.code.index-not-found`；`graph`/`symbol` 最小形状。

**资源依赖命令的单元测试**（不启动容器，fake `ICodeIndexService` 与 `IResourceDependencyIndexService`）：`--index-id` 必填与格式（退出 2）；索引不存在（1 + `nop.err.code.index-not-found` + stdout 为空）；资源根缺失、`/`、非目录或不可读（1 + `nop.err.code.cli.index-root-invalid` + stdout 为空）；服务 bean 缺失（1，无数据损失警告）；服务调用抛出（fake 在删除后抛 `NopException` 或运行时异常：1、stderr 恰有一行数据损失警告 + 标准错误行、stdout 为空）；`edgeCount == 0` 或指纹为 null 时无 `--force` 退出 1（错误行 `nop.err.code.cli.empty-resource-graph` + 警告行）、有 `--force` 退出 0（警告仍在）且 stdout 只在后者有载荷；成功载荷字段与单文档单换行规则。

**资源依赖命令的端到端测试**（`JunitAutoTestCase` + `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, enableActionAuth=FALSE)`；容器内真实服务，CLI 自带最小 XDSL 夹具）：先经 `index` 在夹具目录上建立索引（`rootPath` 落库），再执行 `resource-deps --index-id`，断言精确边（`child.xmeta → base.xmeta` 为 `LOADER_REF`、resolved、base 层；`_delta/L001/child.xmeta → child.xmeta` 为 `DELTA_OVERRIDE`、resolved、L001 层；`broken.xmeta` 的 self-edge 为 `LOADER_REF`、unresolved、load-failure 提取器）、行数 > 0、图指纹非空；同一索引重复执行行数不变；经 `ICodeIndexExporter` 的 `resourceDependencies` 集合读回同一批边。守卫路径：空目录、仅 Java 目录、全部加载失败的目录各用独立 indexId，先用 `index --project <该目录>` 建立索引根（CLI 唯一写 `rootPath` 的入口），再由测试夹具直接调用真实 `IResourceDependencyIndexService`、以 XDSL 夹具目录播种既有边与图指纹（不改 `rootPath`、不新增 CLI 入口），最后执行 `resource-deps --index-id`：断言退出 1、stderr 恰有一行数据损失警告 + 标准错误行、stdout 无成功载荷；`--force` 时退出 0、载荷照常且警告仍在。查询面不在 CLI 重测（`TestResourceGraphQueries` 已拥有其 rpc 形态）。

**进程级冒烟**（verify 阶段，运行 shaded jar）：`--version`/`--help` 为 0；临时 `--db <file>` 上 `index` + `export` 一次（唯一覆盖 `main` 的测试层）。`resource-deps` 不加入冒烟：其写触发语义由容器级 E2E 覆盖，冒烟层只保留进程契约与一次索引/导出往返，不重复。

**打包布局测试**（verify 阶段，运行 shaded jar 与 runtime classpath）：`ShadedJarLayoutIT` 对 shade 输入集（`ib classpath --scope runtime` 的 entries，不用 surefire test classpath）做路径多重集扫描，并对输出 jar 断言 `_vfs` 集合等于输入唯一集合、根 `application.yaml`/`logback.xml` 唯一且等于 CLI 副本、`META-INF/services/**` 为输入并集、无签名文件与重复 ZIP entry；输入或 jar 缺失即失败，不 skip。版本 manifest：shaded jar 的 `Implementation-Version` 是项目版本，`--version` 输出 `nop-code <version>`；无 manifest 的 classpath 运行仍输出 `dev`。

**构建/测试命令**（仓库根目录；`mvnw` 为 wrapper）：

```bash
# 日常快路径（仓库规则：走 nop-ib；pom 变更后先 model refresh）
~/nop-ib/bin/ib-run check --paths nop-code/nop-code-cli --json
~/nop-ib/bin/ib-run model refresh

# 模块测试 / 离线 / 单测 / 打包 / verify
./mvnw -pl nop-code/nop-code-cli -am test
./mvnw -o -pl nop-code/nop-code-cli -am test
./mvnw -pl nop-code/nop-code-cli -am -Dtest=TestNopCodeCliExportE2E test
./mvnw -pl nop-code/nop-code-cli -am package
./mvnw -pl nop-code/nop-code-cli -am verify

# 既有导出 E2E 回归
./mvnw -pl nop-code/nop-code-service -am -Dtest=TestCodeIndexExporterE2E test
```

`-o` 要求本地仓库已缓存依赖。

### 3.8 非目标

服务器模式（HTTP/GraphQL/MCP、Quarkus/Vert.x、端口、`serve`）；新代码分析（语言、边类型、导出白名单）；UI；调度（cron/watch/增量触发，由外部调度器重复调用）；索引导入；`resource-deps` 的只读查询与增量重建模式；资源依赖边类型、提取器、分析语言、图算法或查询语义的扩展（owner 为 deep-nop-analysis-design）；重写资源依赖服务的遍历、加载、落库或指纹逻辑。

## 四、拒绝了什么

| 方案 | 拒绝理由 |
|---|---|
| 在 `nop-cli-core` 增加 `code` 子命令 | JDK 25 source/target + Quarkus 运行时，且当前不依赖 nop-code；加入会把 nop-code-service（连带 nop-ai-rag）拖进通用 CLI，形成 tools → 业务模块依赖，版本线 `1.0.0` 与 `2.0.0` 也不一致。 |
| 扩展 `nop-ib` | 其 pom 已裁定不依赖 nop-code-service；它是构建/测试引擎而非分析模型与数据库宿主。 |
| 独立于 nop-code 的顶层 CLI 模块 | 分裂版本线与模块归属；能力、测试、发布都归 nop-code 模块组。 |
| H2 内存库作为缺省 | 索引无法跨进程复用，读命令永远找不到索引。 |
| 把资源依赖全量构建作为 `index` 的第五种模式 | 破坏“四模式恰好一种”的既有契约；它是另一服务上的写触发，与 `index` 的参数适用矩阵和两段式指标语义都不同，混入会让模式判定与帮助文本失真。 |
| 以 `--project` 显式传入资源根 | 资源根是索引行已持久化的事实；再开一个命令行入口会允许同一 indexId 的索引与资源图指向不同目录，形成第二事实源与不可检测的漂移。 |
| 经 CRUD BizModel（`NopCodeIndexOutputBean.getRootPath`）读取资源根 | CLI 不直接调用 BizModel（§3.5）；为一个字段启动业务/GraphQL 层违背薄适配器边界。 |
| 复用 `ResourceDependencyIndexService.normalizeVfsPath` 静态方法取得根路径 | 实现类静态方法是内部细节，不是稳定服务契约；服务入口自身已做同样的归一化。 |
| 提供资源依赖的只读查询命令 | 查询面归 GraphQL BizModel（deep-analysis owner design）；CLI 复用它就得启动 GraphQL 引擎或直调 BizModel，均被 §3.5 拒绝；导出面已提供 `resourceDependencies` 集合。 |
| 经 `NopCodeResourceGraphBizModel.getGraphFingerprint` 或扩展 `IndexStatsDTO` 读取图指纹 | BizModel 直调被 §3.5 禁止；`IndexStatsDTO` 是 nop-code-api 公共契约且不携带指纹，扩展它超出本命令范围。 |

## 五、与已有设计的关系

| 主题 | 文档 |
|---|---|
| 定位、约束、non-goals | [00-vision.md](00-vision.md) |
| 模块划分与依赖方向 | [01-architecture-baseline.md](01-architecture-baseline.md) |
| 整索引导出契约 | [index-export-design.md](index-export-design.md) |
| GraphQL 查询面 | [query-api-design.md](query-api-design.md) |
| 图分析与图导出 | [graph-analysis-design.md](graph-analysis-design.md) |
| 资源依赖索引内容、边类型与图/查询语义 | [deep-nop-analysis-design.md](../nop-deep-analysis/deep-nop-analysis-design.md) |
| 模块分组与登记 | [module-groups.md](../../../docs-for-ai/01-repo-map/module-groups.md) |
