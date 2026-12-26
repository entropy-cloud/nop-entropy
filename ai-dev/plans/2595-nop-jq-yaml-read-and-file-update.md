# 2595 nop-jq YAML 输入与结构化文件更新

> Plan Status: completed
> Last Reviewed: 2026-11-27
> Source: `ai-dev/design/nop-jq/04-yaml-read-and-file-update-design.md`
> Related: `ai-dev/backlog/nop-jq-roadmap.md` Wave 5、`ai-dev/archived/plans/2026-09/01-nop-jq-complete-jq-implementation.md`（引擎基线）

## Purpose

为 nop-jq 增加 YAML 读取能力与结构化文件更新能力：CLI 与 AI 工具都能从 JSON/YAML 文件读取输入，在 jq 引擎纯变换之后按"单输出纪律 + dryRun + 原子替换"写回文件，消除 AI 用 `write-file` 整段重写配置文件的不可靠路径。

## Current Baseline（2026-11-27 实测）

- `CliJqCommand.java:24-38` 只有 `-i/--input` 与 stdin，`JsonTool.parseNonStrict` 解析，结果只打印到 stdout；无输出文件选项。
- `JqToolExecutor.java:59-71` 只接 `<data>` 字符串，`JsonTool.parse` 严格解析；`jq.tool.xml:4-9` schema 只有 `expression` + `data`；executor 不访问 `context.getFileSystem()`。
- `JqEngine.apply` 只接收已解析对象；8 个赋值算子与 `del`/`setpath`/`pick`/`walk` 等已实现且官方 430 用例通过，但**没有任何写文件 API**。
- nop-core 已有 `JsonTool.parseYaml` / `serializeToYaml` / `isYamlFileExt` 与 snakeyaml 依赖；nop-jq 未接入。
- `LocalToolFileSystem.writeText` 已实现同目录临时文件 + `Files.move` 原子替换；CLI 侧需自行复制该模式（`CliWatchZipCommand.performZipUpdate:178-201`）。
- roadmap NOPJQ-71 标注 `done` 但 `filePath` 未落地，属文档漂移。

## Goals

- CLI：`-i` 支持 `.yaml`/`.yml`（按后缀或 `--input-format`），`-o`/`-w` 写回 JSON/YAML，`--backup` 可选备份，退出码 0/2/3/4/5。
- AI 工具：`path` + `inputFormat`/`outputFormat` + `dryRun` + `backup`，schema 中声明全部新属性；保持原有 `<data>` 只读调用完全兼容。
- 新增 `io.nop.jq.file.JqFileSupport`：格式探测、解析、序列化、数字归一化、单输出校验；引擎源码零改动。
- 失败路径（0 输出、多输出、编译/解析错误、目标不可替换）下原文件不变。

## Non-Goals

- 不引入第三方依赖，不修改 `JqEngine` / AST / 求值器。
- 不保留注释/空白/键序；不做 schema 校验；不支持多文档 YAML 写回。
- 不改 `MainCommand` 注册与 `ai-toolkit-defaults.beans.xml` bean 注册。

## Scope

### In Scope

- `nop-tools/nop-jq`：新增 `io.nop.jq.file.JqFileSupport` 及其单测。
- `nop-runner/nop-cli-core`：`CliJqCommand` 参数/写回/退出码 + `@TempDir` 测试。
- `nop-ai/nop-ai-toolkit`：`JqToolExecutor`、`jq.tool.xml`、mock FS 与真实 FS 测试。
- 设计 README / 顶层索引 / nop-jq roadmap / `ai-dev/logs/2026/11-27.md` 同步。

### Out Of Scope

- `apply-delta` 多格式（plan 2596）。
- jq 模块系统、fork/backtrack VM、流式解析。

## Execution Plan

### Phase 1 - JqFileSupport 与单测

Status: completed
Targets: `nop-tools/nop-jq/src/main/java/io/nop/jq/file/`、`nop-tools/nop-jq/src/test/java/io/nop/jq/file/`
- Item Types: `Feature | Proof`

- [x] Feature: `JqFileSupport.DataFormat` 枚举 + `detect(path, explicit)`（后缀用 `JsonTool.isYamlFileExt(StringHelper.fileExt(path))`，未知后缀默认 JSON）。
- [x] Feature: `parse(text, format, strict)` / `serialize(value, format)`；数字归一化把有限整数 `Double` 转 `Long`。
- [x] Feature: `requireSingleOutput(List<Object>)`：0 输出与多输出分别抛带明确消息的错误。
- [x] Proof: 单测覆盖 `.yaml`/`.yml`/`.json`/未知后缀/显式覆盖、整数归一化、0/多输出拒绝。

Exit Criteria:

- [x] `./mvnw test -pl nop-tools/nop-jq`：全部既有测试（含 TestJqOfficial 430）通过且新增测试通过。
- [x] **新语义钉子**：YAML 解析到 `Map` 后 jq 表达式可更新嵌套字段；`1` 写回仍为 `1` 而非 `1.0`。

### Phase 2 - CLI 文件读写

Status: completed
Targets: `nop-runner/nop-cli-core/src/main/java/io/nop/cli/commands/CliJqCommand.java`、`.../src/test/java/io/nop/cli/commands/TestCliJqCommand.java`
- Item Types: `Feature | Proof`

- [x] Feature: `--input-format`/`--output-format`（`json|yaml|auto`）、`-o/--output`、`-w/--write`、`--backup`；`-o` 与 `-w` 互斥。
- [x] Feature: `protected` 同目录临时文件 + `ATOMIC_MOVE`（回退普通 move，`finally` 清理）；备份写 `<name>.bak`。
- [x] Feature: 退出码 3（编译）/4（0 输出）/5（解析、多输出、写失败），保持 picocli 参数错误 2。
- [x] Proof: `@TempDir` 测试 YAML 输入 + `-w` 回读、dryRun 等价路径（`-o` 到新文件不改源文件）、失败保留原内容、0/多输出不写文件。

Exit Criteria:

- [x] `./mvnw test -pl nop-runner/nop-cli-core -Dtest=TestCliJqCommand` 通过。
- [x] **端到端验证**：`.yaml` 文件经 jq 更新后仍可被 `JsonTool.parseYaml` 解析。

### Phase 3 - AI 工具接线

Status: completed
Targets: `nop-ai/nop-ai-toolkit/src/main/java/io/nop/ai/toolkit/tools/JqToolExecutor.java`、`.../resources/_vfs/nop/ai/tools/jq.tool.xml`、相关测试
- Item Types: `Feature | Proof`

- [x] Feature: `path` 属性（有则优先于 `data`）、`inputFormat`/`outputFormat`、`dryRun`、`backup`；保留 cancel/deadline/env 沙箱与错误分类不变。
- [x] Feature: schema 增加全部新属性；描述与示例补充 YAML、`path`、`dryRun`。
- [x] Proof: `JqToolExecutorTest` 增加 mock FS 用例；`TestFileToolExecutorsEndToEnd` 增加真实 `LocalToolFileSystem` + `@TempDir` 用例（YAML 更新、dryRun 不改文件、失败保留内容）。

Exit Criteria:

- [x] `./mvnw test -pl nop-ai/nop-ai-toolkit -Dtest=JqToolExecutorTest,TestFileToolExecutorsEndToEnd,TestFileToolOutputClamps` 通过。
- [x] **接线验证**：新增属性已在 `<schema>` 中声明，不被 `ArgumentCleanupStage` 剥离。
- [x] **无静默跳过**：既有仅传 `<data>` 的调用行为逐字节不变。

### Phase 4 - 文档与账本同步

Status: completed
Targets: `ai-dev/backlog/nop-jq-roadmap.md`、`ai-dev/design/nop-jq/README.md`、`ai-dev/design/README.md`、`ai-dev/logs/2026/11-27.md`
- Item Types: `Decision | Proof`

- [x] Decision: roadmap 增 Wave 5（items 13/14），状态由 `planned` 收口为 `done`；设计 README 与顶层索引更新。
- [x] Proof: `ai-dev/logs/` 对应日期条目已更新。

## Closure Gates

- [x] 四个 Phase 全部 completed，Exit Criteria 全部实测通过。
- [x] `./mvnw test -pl nop-tools/nop-jq,nop-runner/nop-cli-core,nop-ai/nop-ai-toolkit` 全绿。
- [x] No owner-doc update required beyond the docs listed in Phase 4.
- [x] `ai-dev/logs/2026/11-27.md` 对应条目已更新。

## Deferred But Adjudicated

- 注释/格式保真：需要 CST/往返模型，已裁定为 Non-Goal；需要时用 `patch-file`。
- 跨进程并发写锁：jq FAQ 交由调用方协调，本计划不加锁。

## Non-Blocking Follow-ups

- 把 roadmap 中 NOPJQ-71 的历史 `done` 标注改为指向本计划的真实落地说明（文档漂移治理）。
- 大整数超出 `long` 范围的无损写回需要独立数字模型，另行立项。

## Closure

- **验证命令**：`./mvnw test -pl nop-tools/nop-jq,nop-runner/nop-cli-core,nop-ai/nop-ai-toolkit -am`（全 reactor `BUILD SUCCESS`）。
- **测试结果**：nop-jq 577/577；nop-cli-core 87/87；nop-ai-toolkit 373/373；定向工具测试 53/53（含 JSON/YAML 读写、dryRun、0/多输出拒绝、备份、XML/JSON/YAML 端到端）。
- **独立复核**：独立只读子 agent 对抗审查 0 Blocker；2 Major（`.json` 严格解析兼容性回退、`-o` 新文件 + `--backup` 失败）与 5 处 Minor 已全部修复并回归通过。剩余已知限制（不保注释/格式/键序、大整数精度、跨进程并发锁）已在设计与 Non-Goals 中 adjudicated。
- **结论**：所有 Phase 与 Closure Gates 完成，计划收口。
