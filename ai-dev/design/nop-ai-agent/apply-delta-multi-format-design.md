# apply-delta 多格式设计

> Status: active
> Source: `ai-dev/design/nop-ai/01-file-operator-abstraction-contract.md`、平台既有 XDSL/DeltaJsonLoader 双链路（`docs-for-ai/02-core-guides/xdef-and-xdsl.md`）
> Related: `ai-dev/design/nop-jq/04-yaml-read-and-file-update-design.md`

## 一、设计结论

1. **格式由 `format` 属性与文件后缀共同决定**：显式 `format`（`xml|json|yaml`）优先；未给定时按目标路径后缀自动识别（`.xml` → xml，`.json`/`.json5` → json，`.yaml`/`.yml` → yaml）；无显式值且后缀不识别时保持历史默认 `xml`，避免破坏既有 DSL 路径。显式给出非法值时直接失败，不静默回退。
2. **合并链路按文档是否显式配置 `x:schema` 分岔**：
   - **XML**：`XNodeParser` + `DeltaMerger(XDslKeys.DEFAULT)`，输出 `node.xml()`，保持既有语义零变化；
   - **JSON/YAML 且带 `x:schema`**：JSON/YAML 只是 **XNode 的序列化形式**。由 xdef 把文本解析为 XNode（`DslModelHelper.dslModelToXNode`），按 xdef 根节点与 `XDslKeys.of(node)` 推导的命名空间执行 `DeltaMerger`（`x:` 指令完整参与合并），再用**基于 XDef 的保真序列化** `DslModelHelper.dslNodeToJsonLossless` + `JsonTool` 写回，`x:override` / `x:schema` / `xui:*` 等命名空间与扩展属性完整保留；
   - **普通 JSON/YAML（无 `x:schema`）**：走平台无 schema 的原生 Map 差量链路 `JsonMerger.instance().merge(base, delta)`，不经过 XNode 字符串化，布尔/数字类型保真。
3. **合并后的 XNode 必须基于 XDef 保真序列化**：既有 `DslXNodeToJsonTransformer` 会无条件丢弃 `x:*`，无法把 JSON/YAML 当作 XNode 的等价形式。本设计补齐平台实现：给转换器增加 `keepXAttrs` 保真模式，并在 `DslModelHelper` 暴露 `dslNodeToJsonLossless`。apply-delta 使用该模式回写，不调用 `XDslValidator.clean`，也不用紧凑编码替代 XDef。默认链路行为保持不变。
4. **无 schema 路径的序列化收敛到 `JsonTool`**：JSON 用 `JsonTool.serialize(map, true)`，YAML 用 `JsonTool.serializeToYaml(map)`；`JObject` 叶子（值为 `ValueWithLocation`）必须先归一为普通 Map，否则会写出 `new@loc=...`。
5. **写回与 dryRun 行为不变**：仍走 `IToolFileSystem.writeText`，依赖 `LocalToolFileSystem` 已有的原子替换；`dryRun=true` 只返回预览文本。基文件 10M、`deltaPath` 1M 读回帽不回退。

## 二、背景与动机

当前 `ApplyDeltaExecutor` 无条件用 `XNodeParser.instance().parseFromText(null, …)` 解析基文件与 `deltaPath`，并用 `baseNode.xml()` 序列化，因此只能处理 XML。

平台本来有两条成熟的 JSON/YAML 差量链路：

| 链路 | 入口 | 适用 |
|------|------|------|
| XDSL（需 `x:schema` / 注册的 fileType） | `DslJsonResourceLoader` → `DslModelHelper.dslModelToXNode` → `DslNodeLoader` | 带 schema 的 DSL 文件，加载时做继承合并与校验 |
| DeltaJsonLoader（无需 xdef） | `JsonTool.loadDeltaBeanFromResource` / `JsonMerger` | 普通 JSON/YAML 的 `x:extends` / `x:override` 合并 |

最早的实现把 JSON/YAML 一律转成 XNode 再走 `DeltaMerger`，虽然可用，但绕开了上述两条标准链路，代价是 XML 形态的 delta 属性全是字符串（布尔/数字被字符串化）以及紧凑编码非严格可逆。修正后按 `x:schema` 分岔：带 schema 的用 schema-aware XNode 合并并保留 `x:*`，不带 schema 的用原生 `JsonMerger` 保真类型。

## 三、成功标准

- `apply-delta path="cfg.json"`、`path="cfg.yaml"`、`path="cfg.yml"` 在不给 `format` 时按后缀正确处理；显式 `format` 可覆盖，非法值报错。
- 普通 JSON/YAML 合并保留标量类型：`false` / `1` 合并后仍是 `false` / `1`，不是字符串。
- 显式配置 `x:schema` 的 JSON 合并保留 `x:override` 与 `x:schema` 键，按 xdef 执行合并语义。
- 合并结果带 `merge` 标记，可再次被 apply-delta 合并；YAML 输出无 `@loc=` 污染。
- `dryRun=true` 返回预览且不改文件；XML 调用与 10M/1M 读回帽零回归。

## 四、Non-Goals

- 不支持多文档 YAML，也不支持多目标文件一次合并。
- 不调用默认的 `DslXNodeToJsonTransformer` / 默认保存链路：它们丢弃 `x:*`；本设计只新增保真模式，不改变默认行为。
- 不使用 `$type`/`$body` 标准编码（可逆但不符合仓库既有 JSON DSL 风格）。
- 不修改 `DeltaMerger` / `XDslKeys` / `x:override` 规则本身，也不修改 XDEF schema 文件。
- 不承诺注释保真：XDef 保真模式保留标签、属性（含命名空间/扩展属性）、子节点顺序和文本，但不序列化注释。
- 无 `x:schema` 时无法走 XDef 保真路径，仍用原生 Map 差量合并；该路径不保证紧凑编码严格可逆。

## 五、接口契约

### 5.1 格式解析

| 显式 `format` | 路径后缀 | 生效格式 |
|---------------|----------|----------|
| 有 | 任意 | 显式值（非法值报错） |
| 无 | `.yaml` / `.yml` | yaml |
| 无 | `.json` / `.json5` | json |
| 无 | `.xml` | xml |
| 无 | 其它或无后缀 | xml（历史默认） |

用 `StringHelper.fileExt` / `endsWith(ResourceConstants.FILE_POSTFIX_*)`，小写化后再判断，**不使用** `StringHelper.fileType`（`a.orm.json` 会得到 `orm.json`）。

### 5.2 分岔与编解码

| 场景 | 解析 | 合并 | 序列化 |
|------|------|------|--------|
| xml | `XNodeParser` | `DeltaMerger(XDslKeys.DEFAULT)`，`defNode=null` | `node.xml()` |
| json/yaml + `x:schema` | `DslModelHelper.dslModelToXNode(schemaPath, bean)` | `DeltaMerger(XDslKeys.of(baseNode))`，`defNode = xdef.getRootNode()` | `DslModelHelper.dslNodeToJsonLossless` + `JsonTool`（XDef 保真，保留 `x:*`） |
| 普通 json/yaml | `JsonTool.parseNonStrict` / `parseYaml` → 普通 Map | `JsonMerger.instance().merge`，含 `x:extends` 时 `buildDeltaBean`（`cleanDelta=false`） | `JsonTool.serialize` / `serializeToYaml` |

schema 路径只做"特殊实现"：用 `SchemaLoader.loadXDefinition(x:schema)` 取 xdef 根节点参与合并，不调用 `DslModelHelper.dslModelToXNode` / `dslNodeToJson`，以免丢命名空间和重排文档。

### 5.3 delta 输入

- `deltaContent` 仍是 `<deltaContent>` 的直接子节点（XML 形态），与格式无关，且优先于 `deltaPath`（保持既有语义）。
- 转普通 Map 前先 `XNode.addJsonPrefix()`，再经紧凑转换器与 `stringify → parseNonStrict` 归一，使 XML 属性里的布尔/数字按 `@:` 语义还原为标量类型。
- `deltaPath` 文本按**该文件自身的后缀**解析；显式 `format` 同时覆盖基文件、`deltaPath` 与输出格式。
- `format` 必须在 `apply-delta.tool.xml` 的 `<schema>` 中声明。

### 5.4 读回帽与错误

- 基文件：`fs.readText(path, MAX_READ_CHARS)`，`MAX_READ_CHARS = 10_000_000` 不变。
- `deltaPath`：`fs.readText(deltaPath, 1_000_000)` 不变。
- 非法格式、解析失败、xdef 加载失败、目标不存在、无 delta 一律返回 `AiToolCallResult.errorResult`，不写文件。

## 六、模块与对象职责

| 对象 | 位置 | 职责 |
|------|------|------|
| `ApplyDeltaExecutor` | `nop-ai/nop-ai-toolkit/src/main/java/io/nop/ai/toolkit/tools/ApplyDeltaExecutor.java` | 参数读取、格式决策、三条分支调度、dryRun/写回、错误结果 |
| `ApplyDeltaFormatCodec` | 同上 | 格式解析、紧凑编码解析/序列化、JObject 归一 |
| `ApplyDeltaJsonMerger`（新） | 同上 | `x:schema` 探测、schema-aware XNode 合并、普通 JSON/YAML 原生 `JsonMerger` 合并 |
| `apply-delta.tool.xml` | toolkit resources | schema 增加 `format`、描述多格式与分岔语义 |
| `DslXNodeToJsonTransformer.keepXAttrs` + `DslModelHelper.dslNodeToJsonLossless` | `nop-kernel/nop-xlang` | 平台补齐：基于 XDef 的 XNode → JSON/YAML 保真序列化，保留 `x:*` 与扩展命名空间属性；默认链路不受影响 |

## 七、被拒替代方案

- **标准 `$type`/`$body` 编码**：可逆但输出不符合仓库既有 JSON DSL 风格。
- **默认 `DslXNodeToJsonTransformer`**：丢弃所有 `x:*`；本设计不替换默认行为，只新增保真模式。
- **自行用紧凑编码回写 schema 分支**：不是 XDef 驱动，且 `j:list` / 列表 `x:override="replace"` 有损；已由独立验证否决。
- **无 schema 的 JSON/YAML 也走 XNode `DeltaMerger`**：标量被字符串化，已由类型保真测试证明有问题（初次实现的缺陷）。
- **带 `x:schema` 仍走 `JsonMerger`**：会绕过 xdef 的合并语义，且列表合并规则与 XDSL 不同。

## 八、风险与约束

- 保真模式只保证 XNode 结构等价（标签、属性、子节点顺序、文本），不序列化注释。
- 保真模式对 `x:*` 与扩展属性按原始值保留；`x:gen-extends` 等 XML 体子节点沿用既有 `$type`/`$body` 通道。
- 无 schema 的 XNode 分支已不再使用；普通 JSON/YAML 走原生 `JsonMerger`。
- YAML 中 `x:override` 必须写成无空格形式 `x:override: merge`；写成 `x: override: merge` 会变成嵌套 `x` 映射。
- 所有写入依赖 `IToolFileSystem.writeText` 的原子替换实现；自定义 FS 若非原子需自行保证。
