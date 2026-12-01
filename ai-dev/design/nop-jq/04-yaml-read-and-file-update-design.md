# nop-jq YAML 输入与文件更新设计

> Status: active
> Source: 上游 jq 1.7.1 语义（`https://jqlang.github.io/jq/manual/v1.7/`）与 nop-core `JsonTool` / `YamlParser` 现有能力
> Related: `ai-dev/design/nop-jq/02-jq-complete-design.md`、`ai-dev/backlog/nop-jq-roadmap.md`

## 一、设计结论

1. **引擎保持纯变换**。`JqEngine.apply()` 仍只接收已解析对象、返回输出列表；YAML 解析、序列化与文件写入都不进入 jq 引擎。
2. **格式读写收敛到共享辅助类** `io.nop.jq.file.JqFileSupport`（位于 nop-jq 模块），供 CLI 与 AI 工具共用，避免两处重复实现格式探测和数字归一化。
3. **YAML 读取是显式扩展，不是 jq 原生语义**。上游 jq 只读 JSON、不写文件；本设计对齐 yq 生态，把 YAML 作为一等输入/输出格式，但必须在用户面明确标注为 nop-jq 扩展。
4. **文件更新走"解析 → 结构化变换 → 单输出校验 → 确定性序列化 → 原子替换"**，默认拒绝 0 输出和多输出；提供 `dryRun` 预览与可选备份。
5. **不承诺保留注释、空白与键顺序**。结构化更新的可靠性来自"先解析成树再变换、写前校验、原子替换"，不是来自逐字节保真。

## 二、背景与动机

当前代码事实：

| 入口 | 输入 | 输出 | YAML |
|------|------|------|------|
| `CliJqCommand` | `-i/--input` 文件或 stdin，非严格 JSON | stdout | 不支持 |
| `JqToolExecutor` | `<data>` JSON 字符串（严格解析） | 工具结果字符串 | 不支持 |
| `JqEngine` | 已解析的 `Map`/`List` | 输出对象列表 | 不涉及 |

上游 jq 的约束决定了不能简单"加个 `-i`"：

- jq 官方 FAQ 明确不建议把输出直接重定向回输入文件，要求显式临时文件 + `mv`；
- jq issue #2066 说明为何上游没有原地编辑：一个 filter 可以产生 0/1/N 个输出，且输入可来自多个文件，"该写回哪里"无法由工具推断；
- jq 1.7 的 `=` 在多 RHS 时可输出多个完整文档，`|=` 的 RHS 为 `empty` 时会删除路径——若不加输出纪律，写文件可能产生空文件或拼接文档。

`docs/backlog/nop-jq-roadmap.md` 中 NOPJQ-71「支持从文件读取 JSON（`context.getFileSystem()`）」被标为 `done`，但 `jq.tool.xml` 仅有 `expression` + `data`。本设计把这项欠账与文件更新一并补齐，并以代码事实为准。

## 三、成功标准

- `nop-cli jq '.store.book[].price += 1' -i config.yaml -w` 能更新 YAML 文件且原文件在失败时保持不变。
- AI 工具可用 `path` 属性从 VFS 读取 JSON/YAML，`format` 显式指定格式，`dryRun=true` 只返回预览。
- 0 输出与多输出的更新请求被拒绝并给出明确错误，绝不写出空文件或拼接文档。
- 上下游零回归：官方 jq 1.7.1 套件 430 用例继续执行通过；既有 CLI/工具只传 `<data>` 的调用行为不变。
- 失败路径（解析错误、编译错误、目标为目录、写入失败）下原文件内容不被破坏。

## 四、Non-Goals

- 不实现上游 jq 的 `-i/--in-place` 语义（本设计的 `-w` 是上层便利选项，输出纪律更严格）。
- 不实现注释/格式/键序保留（round-trip YAML）。`JsonTool.serializeToYaml` 的 `JObject` 注释保留能力不在本设计承诺范围内，因为 jq 变换结果会退回普通 `Map`。
- 不做 schema 校验：调用方未提供 schema，无法判定"新文档是否符合业务约束"；留作上层能力。
- 不支持多文档 YAML 写回（多输出一律拒绝）。
- 不引入第三方依赖；YAML 能力复用 nop-core 已有的 snakeyaml 与 `YamlParser`。
- 不在 nop-jq 引擎内新增任何文件 IO。

## 五、接口契约

### 5.1 格式识别

`JqFileSupport.DataFormat` 取值为 `json` / `yaml`。解析规则：

| 场景 | 自动识别 | 显式覆盖 |
|------|----------|----------|
| CLI `-i/--input` 文件 | 按扩展名：`.yaml`/`.yml` → yaml，其余 → json | `--input-format json\|yaml\|auto` |
| CLI stdin | 默认 json（非严格） | `--input-format yaml` 可切到 YAML |
| CLI `-o/--output` / `-w` | 按目标扩展名 | `--output-format json\|yaml\|auto` |
| AI 工具 `path` | 按扩展名 | `inputFormat` / `outputFormat` 属性 |

实现要点：用 `JsonTool.isYamlFileExt(StringHelper.fileExt(path))`，**不用** `StringHelper.fileType(path)`——后者对 `foo.orm.yaml` 得到 `orm.yaml`，会把 DSL 文件误判为 JSON。`auto` 且扩展名未知时按 JSON 处理。

### 5.2 解析与序列化

- JSON 解析一律用 `JsonTool.parseNonStrict(null, text)`：CLI 历史上对文件与 stdin 都用非严格解析（容忍注释、尾逗号、非引号键），本设计保持该行为不回退。AI 工具内嵌 `<data>` 仍走严格 `JsonTool.parse(text)`，保持既有工具行为不变。
- YAML 解析 `JsonTool.parseYaml(null, text)`（内部 `JsonParseOptions.setYaml(true)` → `YamlParser`）。
- JSON 序列化 `JsonTool.stringify(value)`；YAML 序列化 `JsonTool.serializeToYaml(value)`。
- 数字归一化：jq 把非 `Integer`/`Long`/`Double`/`Float` 的 `Number` 统一为 `double`，写回会把 `1` 变成 `1.0`。`JqFileSupport` 在序列化前递归把"有限且为整数的 `Double`"转回 `Long`，与 `JqPrinter.appendNumber` 的打印行为一致；超出 `long` 范围或非整数仍保留双精度。

### 5.3 单输出纪律

更新路径必须满足 `results.size() == 1`：

- `0` 个输出 → 错误 `jq produced no output; refusing to write an empty file`；
- `>1` 个输出 → 错误 `jq produced N outputs; refusing to write multiple documents`。

只读查询路径（CLI 未给 `-o`/`-w`；AI 工具无写入意图）保持原行为，逐个输出全部结果。

### 5.4 原子替换与备份

```
读取文本 → 解析 → 变换 → 单输出校验 → 序列化 → [备份] → 同目录临时文件 → fsync → rename → 清理临时文件
```

- CLI：新建 `protected` 原子写方法（同目录 `.tmp-<UUID>` 兄弟文件，`Files.move(ATOMIC_MOVE, REPLACE_EXISTING)`，`AtomicMoveNotSupportedException` 回退普通 `move`，`finally` 删除临时文件），参照 `CliWatchZipCommand.performZipUpdate`。不依赖 `nop-ai-tools`，避免 CLI 反向依赖。
- AI 工具：`IToolFileSystem.writeText(path, text, false)` 已由 `LocalToolFileSystem.atomicReplace` 实现原子替换，不重复造轮子。
- 备份：CLI `--backup` 与工具 `backup="true"` 可选，默认关闭；写入前把原文件复制为同目录 `<name>.bak`。任何写入失败都保留原文件与备份。

### 5.5 dryRun 契约

`dryRun=true` 时完成解析、变换、校验与序列化，但**不写文件**：返回新文档全文作为预览（与 `ApplyDeltaExecutor` 的 dryRun 风格一致）。`dryRun` 与 `write` 模式互斥校验在 CLI 侧由参数组合保证；工具侧 `dryRun` 只是不落盘的开关。

### 5.6 退出码

| 退出码 | 含义 |
|--------|------|
| 0 | 成功（含 dryRun） |
| 2 | CLI 参数/路径错误（picocli 约定） |
| 3 | jq 表达式编译失败 |
| 4 | 更新请求产生 0 个输出 |
| 5 | 解析失败、运行时错误、多输出拒绝、写入失败 |

## 六、模块与对象职责

```mermaid
flowchart LR
    CLI[CliJqCommand] --> SUPPORT[JqFileSupport]
    TOOL[JqToolExecutor] --> SUPPORT
    SUPPORT --> JQ[JqEngine 纯变换]
    SUPPORT --> JT[JsonTool / YamlParser]
    CLI --> ATOMIC[CLI 原子写]
    TOOL --> FS[IToolFileSystem.writeText 原子替换]
```

| 对象 | 位置 | 职责 |
|------|------|------|
| `JqFileSupport` | `nop-tools/nop-jq/src/main/java/io/nop/jq/file/` | 格式枚举与探测、文本解析、序列化、数字归一化、单输出校验；无文件 IO |
| `CliJqCommand` | `nop-runner/nop-cli-core` | `-i/-o/-w/--input-format/--output-format/--backup` 参数接线、原子写、退出码 |
| `JqToolExecutor` | `nop-ai/nop-ai-toolkit` | `path/format/dryRun/backup` 属性接线、VFS 读写、错误结果 |
| `jq.tool.xml` | `nop-ai/nop-ai-toolkit` resources | schema 增加可选属性、描述与示例 |

`JqFileSupport` 只依赖 `nop-core`/`nop-commons`，不破坏 nop-jq 的零外部依赖约束；引擎源码零改动。

## 七、被拒替代方案

- **在 jq 引擎里直接写文件**：违背 `02-jq-complete-design.md` 的纯变换定位，也无法解决一输入多输出的写回歧义（jq issue #2066）。
- **让 AI 用 `write-file` 自己拼装新内容**：无解析、无结构校验，正是本设计要消除的不可靠路径。
- **用 `XNode` / `DeltaMerger` 处理 JSON/YAML**：那是 `apply-delta` 的 XML 模型职责；JSON/YAML 应走 `JsonTool` 树模型。
- **在 nop-jq 内自带 YAML 解析器**：重复 nop-core 已有能力，破坏自完备分层。
- **无条件保留格式**：需要 CST/往返模型，复杂度远超收益，且 jq 变换本身会丢失节点身份。

## 八、风险与约束

- 数字精度：YAML 大整数进入 jq 后被降为 `double`，超出 `long` 范围时无法无损写回；文档中明确为已知限制。
- 注释丢失：写回后 YAML 注释不保留；需要注释保真的场景应改用文本级 `patch-file`。
- 格式误判：`foo.orm.yaml` 必须识别为 YAML；未知扩展名按 JSON 处理并允许显式覆盖。
- 并发：CLI 原子替换不提供跨进程锁；并发写同一文件由调用方协调（与 jq FAQ 建议一致）。
