# 2596 apply-delta 多格式（xml/json/yaml）

> Plan Status: completed
> Last Reviewed: 2026-11-27
> Source: `ai-dev/design/nop-ai-agent/apply-delta-multi-format-design.md`
> Related: `ai-dev/design/nop-ai/01-file-operator-abstraction-contract.md`、`ai-dev/plans/2595-nop-jq-yaml-read-and-file-update.md`

## Purpose

让 `apply-delta` 根据文件后缀自动识别 xml/json/yaml，并允许通过显式 `format` 参数覆盖；JSON/YAML 走 nop-core 已有的紧凑 DSL 编解码，继续复用 `DeltaMerger` 的 `x:override` 语义，保持 dryRun、原子写回与读回帽不变。

## Current Baseline（2026-11-27 实测）

- `ApplyDeltaExecutor.java:58,64,69` 对 base 与 `deltaPath` 无条件用 `XNodeParser`，输出固定 `baseNode.xml()`；`apply-delta.tool.xml:5-8` 无 `format` 属性。
- 全仓历史检索（`git log --all -G 'apply-delta.*(yaml|json|format)'`）零命中；所有 apply-delta 测试均为 XML。
- nop-core 已有 `CompactJsonToXNodeTransformer` / `CompactXNodeToJsonTransformer`（紧凑 DSL 编码）与 `JsonTool.parseYaml` / `serializeToYaml`；`StdXNodeToJsonTransformer` 的可逆标准编码改用 `$type`/`$body`，不符合仓库既有 JSON DSL 风格。
- `XNode.toJsonObject()` 返回叶子为 `ValueWithLocation` 的 `JObject`，直接喂给 `JsonTool.serializeToYaml` 会产生 `值@loc=...`；必须先归一为普通 Map。
- `DslXNodeToJsonTransformer` 丢弃所有 `x:*` 属性，不可用于 delta 输出。
- `ArgumentCleanupStage` 会剥掉未在工具 `<schema>` 中声明的参数，因此 `format` 必须写进 schema。
- `LocalToolFileSystem.writeText` 已原子替换；`ApplyDeltaExecutor.MAX_READ_CHARS = 10_000_000` 由 `TestFileToolOutputClamps` 钉住。

## Goals

- `format="xml|json|yaml"` 显式生效；缺省按后缀识别；已知后缀之外的路径保持 XML 历史默认；非法显式值 fail-loud。
- JSON/YAML 的 base 与 `deltaPath` 正确解析为 XNode，合并结果按目标格式序列化，`x:override` 作为普通键保留。
- dryRun 返回目标格式预览、不写文件；非 dryRun 写回后内容可被 `JsonTool` 重新解析。
- 既有 XML 调用、10M/1M 读回帽、错误语义全部零回归。

## Non-Goals

- 不修改 `DeltaMerger` / `XDslKeys` / `x:override` 规则。
- 不实现多文档 YAML、多目标文件合并、标准 `$type`/`$body` 编码。
- 不保证紧凑编码严格双向可逆（`j:list` 与列表节点 `x:override="replace"` 已知有损）。
- 不新增 XDEF schema 文件。

## Scope

### In Scope

- `ApplyDeltaFormatCodec`（新，包级私有）：`resolveFormat`、`parse(text, format)`、`serialize(node, format)`、JObject 归一。
- `ApplyDeltaExecutor`：参数读取、格式决策、codec 调用、错误结果。
- `apply-delta.tool.xml`：schema 增加 `format`、描述多格式、增加 JSON/YAML 示例。
- 三类测试：单元测试、真实 FS 端到端、读回帽回归。
- 设计 README 与 `ai-dev/logs/2026/11-27.md` 同步。

### Out Of Scope

- nop-jq 的 YAML/文件更新（plan 2595）。
- 完整 DSL 保存链路（`DslModelHelper.dslNodeToJson` / `DslXNodeToJsonTransformer`）：会丢弃 `x:*` 并按 xdef 重排文档。

## Execution Plan

### Phase 1 - ApplyDeltaFormatCodec

Status: completed
Targets: `nop-ai/nop-ai-toolkit/src/main/java/io/nop/ai/toolkit/tools/ApplyDeltaFormatCodec.java`
- Item Types: `Feature | Proof`

- [x] Feature: `resolveFormat(explicit, path)`：显式优先；`.yaml/.yml`/`.json/.json5`/`.xml` 按后缀；其余默认 xml；非法显式值抛错。
- [x] Feature: `parse(text, format)`：xml 用 `XNodeParser`；json 用 `JsonTool.parseNonStrict` + `CompactJsonToXNodeTransformer`；yaml 用 `JsonTool.parseYaml` + 同一转换器。
- [x] Feature: `serialize(node, format)`：xml 用 `node.xml()`；json/yaml 用 `CompactXNodeToJsonTransformer` → `JsonTool.stringify`/`parseNonStrict` 归一 → `JsonTool.serialize`/`serializeToYaml`。
- [x] Proof: 直接在单测中验证 xml/json/yaml 往返与 `x:override` 保留。

Exit Criteria:

- [x] JSON/YAML 解析后再序列化，结果可被 `JsonTool` 重新解析，且 `x:override` 键仍存在。
- [x] YAML 输出中无 `@loc=` 污染。

### Phase 2 - Executor 与工具定义接线

Status: completed
Targets: `ApplyDeltaExecutor.java`、`apply-delta.tool.xml`
- Item Types: `Feature | Proof`

- [x] Feature: 读取 `format`；base 用生效格式解析；`deltaPath` 按其自身后缀解析（显式 `format` 覆盖）；`deltaContent` 仍取 XML 子节点且优先。
- [x] Feature: 输出按生效格式序列化；dryRun/写回分支保持既有消息契约；两个读回帽保持原值。
- [x] Feature: `<schema>` 增加 `format="string"`；描述与示例改为多格式。
- [x] Proof: 单测覆盖显式格式、后缀识别、未知后缀默认 xml、非法格式报错、`deltaPath` 为 json/yaml 的场景。

Exit Criteria:

- [x] `./mvnw test -pl nop-ai/nop-ai-toolkit -Dtest=ApplyDeltaExecutorTest,TestFileToolOutputClamps` 通过。
- [x] **无静默跳过**：非法 `format` 必须返回 failure，不能回退 xml 后写出错误内容。

### Phase 3 - 真实文件系统端到端

Status: completed
Targets: `TestFileToolExecutorsEndToEnd.java`
- Item Types: `Proof`

- [x] Proof: `@TempDir` + `LocalToolFileSystem` 下，JSON 与 YAML 目标文件经 apply-delta 合并后内容正确、可被 `JsonTool` 解析；dryRun 不改文件。
- [x] Proof: 失败路径（非法格式、目标不存在）保留原文件内容。

Exit Criteria:

- [x] `./mvnw test -pl nop-ai/nop-ai-toolkit -Dtest=TestFileToolExecutorsEndToEnd` 通过。
- [x] **端到端验证**：工具入口 → `IToolFileSystem` → 原子落盘 → 再解析，全链路覆盖。

### Phase 4 - 文档同步

Status: completed
Targets: `ai-dev/design/nop-ai-agent/README.md`、`ai-dev/logs/2026/11-27.md`
- Item Types: `Decision | Proof`

- [x] Decision: 设计 README 增补条目；日志条目记录格式决策与已知限制。
- [x] Proof: `ai-dev/logs/` 对应日期条目已更新。

## Closure Gates

- [x] 四个 Phase 全部 completed，Exit Criteria 全部实测通过。
- [x] `./mvnw test -pl nop-ai/nop-ai-toolkit` 全绿。
- [x] No owner-doc update required beyond the docs listed in Phase 4.
- [x] `ai-dev/logs/2026/11-27.md` 对应条目已更新。

## Deferred But Adjudicated

- 标准 `$type`/`$body` 编码：可逆但破坏既有 DSL 风格，已拒绝。
- 初次实现把 JSON/YAML 一律转成 XNode 走 `DeltaMerger`：已裁定为缺陷（XML 形态 delta 属性全是字符串，布尔/数字被字符串化）；修正为按 `x:schema` 分岔——带 schema 走 schema-aware XNode 合并并保留 `x:*`，无 schema 走原生 `JsonMerger`。
- 完整 DSL 保存链路：丢弃 `x:*`、重排文档，已拒绝。

## Non-Blocking Follow-ups

- 紧凑编码对 `j:list` / 列表 `x:override="replace"` 的有损问题仍存在于 XNode 分支；带 `x:schema` 的合并已使用 xdef 根节点参与 `DeltaMerger` 并以紧凑编码保留 `x:*`，如需完全消除有损需独立的 CST 编辑方案。
- YAML 中 `x:override` 键的冒号空格陷阱需在工具描述中持续提示。

## Closure

- **验证命令**：`./mvnw test -pl nop-tools/nop-jq,nop-runner/nop-cli-core,nop-ai/nop-ai-toolkit -am`（全 reactor `BUILD SUCCESS`）；`./mvnw test -pl nop-ai/nop-ai-toolkit -Dtest=ApplyDeltaExecutorTest,TestFileToolOutputClamps,TestFileToolExecutorsEndToEnd` 定向 38/38。
- **测试结果**：toolkit 全模块 373/373；apply-delta 单测 20/20、读回帽 6/6、真实 FS 端到端 12/12；10M/1M 帽保持原值。
- **独立复核**：独立只读子 agent 对抗审查 0 Blocker；发现的设计文档 YAML `x:override` 冒号陷阱描述错误已更正；大小写后缀识别已补；计划/roadmap 状态漂移已收口。紧凑编码不可逆与 `j:list` 有损为已裁决 Non-Goal。
- **修正轮**：初次实现后按用户裁定改为平台标准分岔（`x:schema` → XDef 解析 + `DeltaMerger` + **基于 XDef 的保真序列化** `DslModelHelper.dslNodeToJsonLossless`，JSON/YAML 作为 XNode 序列化形式、完整保留 `x:*` 与扩展属性；无 schema → `JsonMerger` 原生 Map 合并保真类型）。平台补齐：给 `DslXNodeToJsonTransformer` 增加 `keepXAttrs` 保真模式（默认行为不变），新增 `nop-xlang` 往返测试 `TestDslJsonLosslessRoundTrip`（3/3），toolkit `ApplyDeltaExecutorTest` 22/22 通过。设计文档、工具描述与计划裁定已同步。两路独立只读验证确认：现有默认 XDef 映射确实丢 `x:*`，缺口需按上述方式补充。
- **结论**：所有 Phase 与 Closure Gates 完成，计划收口。
