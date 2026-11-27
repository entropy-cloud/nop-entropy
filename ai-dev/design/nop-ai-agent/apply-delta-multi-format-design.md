# apply-delta 多格式设计

> Status: active
> Source: `ai-dev/design/nop-ai/01-file-operator-abstraction-contract.md`、nop-core `CompactJsonToXNodeTransformer` / `CompactXNodeToJsonTransformer` 既有转换能力
> Related: `ai-dev/design/nop-jq/04-yaml-read-and-file-update-design.md`

## 一、设计结论

1. **格式由 `format` 属性与文件后缀共同决定**：显式 `format`（`xml|json|yaml`）优先；未给定时按目标路径后缀自动识别（`.xml` → xml，`.json`/`.json5` → json，`.yaml`/`.yml` → yaml）；无显式值且后缀不识别时保持历史默认 `xml`，避免破坏既有 DSL 路径。显式给出非法值时直接失败，不静默回退。
2. **合并引擎不变**：`DeltaMerger(XDslKeys.DEFAULT).merge(baseNode, deltaNode, null, false)` 继续在 XNode 空间执行 `x:override` 语义；JSON/YAML 只是 XNode 的两种文本编码。
3. **JSON/YAML 采用紧凑 DSL 编码**（`type` / `body` / 普通键，`x:override` 作为普通键），而非 `$type`/`$body` 标准编码。理由：仓库既有 JSON DSL（如 `page1.json`）就是紧凑风格，输出必须可被同一套平台配置加载器读取。
4. **序列化统一收敛到 `JsonTool`**：JSON 用 `JsonTool.serialize(map, true)`，YAML 用 `JsonTool.serializeToYaml(map)`；YAML 前必须把 `JObject`（叶子为 `ValueWithLocation`）归一为普通 Map，否则会写出 `new@loc=...`。
5. **写回与 dryRun 行为不变**：仍走 `IToolFileSystem.writeText`，依赖 `LocalToolFileSystem` 已有的原子替换；`dryRun=true` 只返回预览文本。基文件 10M、`deltaPath` 1M 读回帽不回退。

## 二、背景与动机

当前 `ApplyDeltaExecutor` 无条件用 `XNodeParser.instance().parseFromText(null, …)` 解析基文件与 `deltaPath`，并用 `baseNode.xml()` 序列化（`ApplyDeltaExecutor.java:58,64,69`），因此只能处理 XML。`apply-delta.tool.xml` 的描述也明确要求" XML 根节点"。

但平台本来具备 JSON/YAML → XNode 的能力：

| 能力 | 位置 |
|------|------|
| `JsonTool.parseYaml` / `parseNonStrict` | `nop-kernel/nop-core` `JsonTool.java:326,66` |
| `CompactJsonToXNodeTransformer`（JSON Map → XNode） | `nop-core/lang/xml/json/` |
| `CompactXNodeToJsonTransformer`（XNode → JSON 风格 Map） | `nop-core/lang/xml/json/` |
| `JsonTool.serialize` / `serializeToYaml` | `JsonTool.java:76,249` |
| `JsonTool.isYamlFileExt` / `isJsonOrYaml` | `JsonTool.java:155-170` |

把这些能力接到 apply-delta 上，就能让 AI 用同一个工具更新 XML、JSON 和 YAML 配置文件，而不必退化为整段 `write-file`。

## 三、成功标准

- `apply-delta path="cfg.json"`、`path="cfg.yaml"`、`path="cfg.yml"` 在不给 `format` 时按后缀正确处理。
- 显式 `format="yaml"` 可以覆盖后缀；非法 `format` 返回明确错误。
- JSON/YAML 输出保留 `x:override` 作为普通键，可再次被 apply-delta 合并。
- `dryRun=true` 返回 JSON/YAML 预览文本且不改文件；非 dryRun 写回后文件内容可被 `JsonTool` 重新解析。
- 既有 XML 工具调用与 10M/1M 读回帽回归测试全部保持通过。

## 四、Non-Goals

- 不支持多文档 YAML，也不支持多目标文件一次合并。
- 不承诺紧凑编码的**严格双向可逆**：`CompactXNodeToJsonTransformer` 自身声明不可逆，列表节点上的 `x:override="replace"` 可能被写成 `!` 前缀键；此限制写入工具描述。
- 不修改 `DeltaMerger` / `XDslKeys` / `x:override` 规则本身。
- 不引入 `$type`/`$body` 标准编码（可逆但不符合仓库既有 DSL 风格）。
- 不修改 XDEF schema 文件：工具自身的 `<schema>` 已足够，`format` 必须声明在其中，否则 agent 的 `ArgumentCleanupStage` 会把该参数剥掉。

## 五、接口契约

### 5.1 格式解析

| 显式 `format` | 路径后缀 | 生效格式 |
|---------------|----------|----------|
| 有 | 任意 | 显式值（非法值报错） |
| 无 | `.yaml` / `.yml` | yaml |
| 无 | `.json` / `.json5` | json |
| 无 | `.xml` | xml |
| 无 | 其它或无后缀 | xml（历史默认） |

实现使用 `StringHelper.fileExt` / `endsWith(ResourceConstants.FILE_POSTFIX_*)`，**不使用** `StringHelper.fileType`（`a.orm.json` 会得到 `orm.json`）。

### 5.2 文本 ↔ XNode

| 格式 | 解析 | 序列化 |
|------|------|--------|
| xml | `XNodeParser.instance().parseFromText(null, text)` | `node.xml()` |
| json | `CompactJsonToXNodeTransformer.transformToXNode(JsonTool.parseNonStrict(null, text))` | `CompactXNodeToJsonTransformer.transformToObject(node)` → 归一 → `JsonTool.serialize(map, true)` |
| yaml | 同上，解析前用 `JsonTool.parseYaml(null, text)` | 同上，最后用 `JsonTool.serializeToYaml(map)` |

归一操作：把转换器返回的 `JObject`（叶子为 `ValueWithLocation`）经 `JsonTool.stringify` 再 `JsonTool.parseNonStrict` 得到普通 `Map`/`List`，避免 YAML 序列化把叶子写成 `值@loc=...`。

### 5.3 delta 输入

- `deltaContent` 仍是 `<deltaContent>` 的直接子节点（XML 形态），与格式无关；同时提供时优先于 `deltaPath`（保持既有语义）。
- `deltaPath` 文本按**该文件自身的后缀**解析；显式 `format` 同时覆盖基文件、`deltaPath` 与输出格式。
- `format` 属性必须在 `apply-delta.tool.xml` 的 `<schema>` 中声明（建议 `format="string"`，避免枚举类型在参数强转阶段被特殊处理）。

### 5.4 读回帽与错误

- 基文件：`fs.readText(path, MAX_READ_CHARS)`，`MAX_READ_CHARS = 10_000_000` 不变。
- `deltaPath`：`fs.readText(deltaPath, 1_000_000)` 不变。
- 非法格式、解析失败、目标不存在、无 delta 等一律返回 `AiToolCallResult.errorResult`，不写文件。

## 六、模块与对象职责

```mermaid
flowchart LR
    CALL[AiToolCall: path / format / delta*] --> EXEC[ApplyDeltaExecutor]
    EXEC --> RESOLVE[ApplyDeltaFormatCodec.resolveFormat]
    RESOLVE --> PARSE[parse: XML / JSON / YAML → XNode]
    PARSE --> MERGE[DeltaMerger x:override]
    MERGE --> SERIALIZE[serialize: XNode → 目标格式文本]
    SERIALIZE --> DRY{dryRun}
    DRY -->|true| PREVIEW[返回预览]
    DRY -->|false| WRITE[fs.writeText 原子替换]
```

| 对象 | 位置 | 职责 |
|------|------|------|
| `ApplyDeltaExecutor` | `nop-ai/nop-ai-toolkit/tools` | 参数读取、格式决策、调用 codec、dryRun/写回、错误结果 |
| `ApplyDeltaFormatCodec`（新，包级私有） | 同上 | 后缀识别、`parse(text, format)`、`serialize(node, format)`、JObject 归一 |
| `apply-delta.tool.xml` | toolkit resources | schema 增加 `format`、描述改为多格式、补 JSON/YAML 示例 |

## 七、被拒替代方案

- **标准 `$type`/`$body` 编码**：双向可逆且保留全部 `x:*`，但输出与仓库既有 JSON DSL 风格不一致，用户配置文件会被整体改写。
- **`DslXNodeToJsonTransformer`**：`DslXNodeToJsonTransformer.java:272-273` 直接丢弃所有 `x:*` 属性，会破坏 delta 语义。
- **`JsonMerger` 原生 Map 合并**：与 XML 路径的 `DeltaMerger` 语义不一致，且 `deltaContent` 天然是 XNode；强行分叉两套合并语义得不偿失。
- **复用 `XDslExtender` 的后缀判断**：它只认 `.yaml`（漏 `.yml`/`.json`），且依赖 xdef/schema，不适合通用工具文件。

## 八、风险与约束

- 紧凑编码非严格可逆：含 `j:list` / `x:override="replace"` 的复杂结构二次合并可能不等价；工具描述中明确提示，复杂场景仍用 XML。
- YAML 中 `x:override` 必须写成无空格形式 `x:override: merge`（键名里带冒号、冒号后一个空格）。不要写成 `x: override: merge`——那会生成嵌套的 `x` 映射而不是 `x:override` 键。测试中覆盖该写法。
- 未知后缀默认 XML 是兼容性折中；用户可通过 `format` 显式纠正。
- 所有写入都依赖 `IToolFileSystem.writeText` 的原子替换实现；自定义 FS 若非原子，需自行保证。
