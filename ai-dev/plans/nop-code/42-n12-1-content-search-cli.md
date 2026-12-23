# 42 N12.1 — nop-code 内容/XML/文档级搜索查询面

> Plan Status: draft
> Last Reviewed: 2026-12-23
> Source: roadmap M12 N12.1（M9 场景 A 工具效率缺口回灌，`ai-dev/audits/2026-12/m9-acceptance-report.md`）
> Related: plan `41-n9-m9-acceptance-execution.md`
> Review: R1（2026-12-23，reviewer-plan42，fresh session）：Approved with fixes → 3 Major（M1 GraphQL 范围裁定；M2 补 GlobMatcher 直接单测；M3 二进制跳过为新行为+显式 1MiB 阈值）+ 5 Minor 全部修订（见各节标注），进入执行。

## Purpose

补齐 M9 验收回灌缺口：nop-code 查询面仅有符号/图族命令（symbol/graph/export），缺内容与资源级搜索——验收 arm 在 xdef/xml/docs 类问题上退化为 grep 且调用次数上升（95 vs 53）。本计划为 nop-code CLI 新增**内容搜索命令族**（`content find` 等），把 XML/xmeta/yaml/md/docs 与代码文本的检索纳入 nop-code 统一查询面。

## Current Baseline

- CLI 入口 `io.nop.code.cli.NopCodeRootCommand`（picocli，子命令 Index/Export/ResourceDeps/Graph/Symbol）；全部现有命令需 `--index-id`。
- 引擎 `CodeSemanticsEngine.globMatches` 已重写为段级匹配器（plan 39）——可复用其 glob 语义（经公共 API 暴露或复制语义）。
- 现有命令均走索引 DB；内容搜索是**文件系统检索**（project dir 内按 glob 过滤 + 文本匹配 + 行号输出），与索引正交——定位为 CLI 查询面的补充能力。

## Goals

- 新 CLI 命令族 `content`：`content find --project <dir> --text <kw> [--glob <段级glob>] [--ext <extList>] [--max N] [--format json|text]`——输出 file:line:content 结构化结果（JSON 默认），支持**跨段 glob**（`**/xmeta/**`、`*.xml` 等）与扩展名过滤，覆盖 xml/xmeta/yaml/md/docs/java。
- 跳过语义（R1 M3 修正）：超大文件阈值沿用 `ProjectAnalyzer.DEFAULT_MAX_FILE_SIZE_BYTES`（1 MiB，公开引用/同值常量）；**二进制跳过为新行为**——首 8KB NUL 探测；默认排除段 `target/`、`node_modules/`。`--project` 校验沿 IndexCommand `resolveProjectPath` 形态（已抽至 CliCommandSupport 共享 helper，IndexCommand 委托），exit code 沿 EXIT_SUCCESS=0/FAILURE=1/USAGE=2（invalid project → exit 2 focused test 在档）。
- focused tests：跨段 glob 命中、段内 `*`、扩展名过滤、max 截断、二进制跳过、JSON/text 双格式。

## Non-Goals

- 不做全文索引/Lucene 化（检索为即时文件扫描；性能足够 CLI 场景）。
- 不改符号族/图族命令与索引 DB。
- 不新增 GraphQL 面（CLI 优先，回灌缺口为 arm 可用的统一查询工具）。

## Scope

### In Scope

- `nop-code-cli` 新 `ContentCommand` 族 + `NopCodeRootCommand` 注册。
- glob 匹配公共化（`CodeSemanticsEngine.globMatches` 提为公共工具或在 CLI 侧等价实现，单点实现防漂移）。
- focused tests（nop-code-cli 测试）。
- roadmap N12.1 勾选（coordinator）；daily log；closure audit。

### Out Of Scope

- Lucene/全文索引、GraphQL 面新增、token 计量设施。

## Execution Plan

### Phase 1 - content 命令族 + tests

Status: completed
Targets: `nop-code-cli` src/main + src/test

- Item Types: `Feature`

- [x] `ContentFindCommand`：参数 project/text/glob/ext/max/format；文件遍历（跳过目录、二进制（NUL 探测）、超阈值文件、`target/` 与 `node_modules/` 段默认排除）；段级 glob 匹配（与引擎 `globMatches` 同语义——单一实现：将 `CodeSemanticsEngine.globMatches`/`globSegs`/`globSeg` 提取为公共静态工具类 `io.nop.code.core.util.GlobMatcher`，引擎改引用之，行为回归由既有测试保证）。
- [x] 输出：`--format json`（默认，经 `CliCommandSupport.writePayload`，[{file,line,content}]）与 `--format text`（file:line:content）；`--max` 默认 50 截断，truncated 标记两种格式均输出；空结果 → exit 0 + `[]`。测试 harness = `CodeCliTestSupport.execute(dataDir, argv...)`（picocli 真实根命令，无容器）。
- [x] focused tests：跨段 glob（`**/*.xmeta`）、段内 `*`、ext 过滤、max 截断、二进制跳过、json/text 双格式、默认排除段（target/node_modules）。

Exit Criteria:

- [x] 命令注册且 `--help` 可见
- [x] focused tests 全绿（含 GlobMatcher 提取后的引擎行为回归）
- [x] `nop-code-cli` package 成功
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 收口验证

Status: completed

- Item Types: `Proof`

- [x] 真实仓库冒烟：`content find --project . --text getComplexProperty --glob "**/*.java" --max 5` 等三类典型查询各跑一次并记录
- [x] 全量回归：nop-code-cli 测试 + core semantics 包复跑绿；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` 退出码 0
- [x] 独立 closure audit APPROVED；`check-plan-checklist --strict` 退出码 0；roadmap N12.1 → done（coordinator）

Exit Criteria:

- [x] 冒烟记录在 daily log
- [x] 回归全绿 + hollow 0
- [x] audit APPROVED + evidence 回填

# 42 N12.1 — nop-code 内容/XML/文档级搜索查询面

> Plan Status: draft
> Last Reviewed: 2026-12-23
> Source: roadmap M12 N12.1（M9 场景 A 工具效率缺口回灌，`ai-dev/audits/2026-12/m9-acceptance-report.md`）
> Related: plan `41-n9-m9-acceptance-execution.md`
> Review: R1（2026-12-23，reviewer-plan42，fresh session）：Approved with fixes → 3 Major（M1 GraphQL 范围裁定；M2 补 GlobMatcher 直接单测；M3 二进制跳过为新行为+显式 1MiB 阈值）+ 5 Minor 全部修订（见各节标注），进入执行。

## Purpose

补齐 M9 验收回灌缺口：nop-code 查询面仅有符号/图族命令（symbol/graph/export），缺内容与资源级搜索——验收 arm 在 xdef/xml/docs 类问题上退化为 grep 且调用次数上升（95 vs 53）。本计划为 nop-code CLI 新增**内容搜索命令族**（`content find` 等），把 XML/xmeta/yaml/md/docs 与代码文本的检索纳入 nop-code 统一查询面。

## Current Baseline

- CLI 入口 `io.nop.code.cli.NopCodeRootCommand`（picocli，子命令 Index/Export/ResourceDeps/Graph/Symbol）；全部现有命令需 `--index-id`。
- 引擎 `CodeSemanticsEngine.globMatches` 已重写为段级匹配器（plan 39）——可复用其 glob 语义（经公共 API 暴露或复制语义）。
- 现有命令均走索引 DB；内容搜索是**文件系统检索**（project dir 内按 glob 过滤 + 文本匹配 + 行号输出），与索引正交——定位为 CLI 查询面的补充能力。

## Goals

- 新 CLI 命令族 `content`：`content find --project <dir> --text <kw> [--glob <段级glob>] [--ext <extList>] [--max N] [--format json|text]`——输出 file:line:content 结构化结果（JSON 默认），支持**跨段 glob**（`**/xmeta/**`、`*.xml` 等）与扩展名过滤，覆盖 xml/xmeta/yaml/md/docs/java。
- 跳过语义（R1 M3 修正）：超大文件阈值沿用 `ProjectAnalyzer.DEFAULT_MAX_FILE_SIZE_BYTES`（1 MiB，公开引用/同值常量）；**二进制跳过为新行为**——首 8KB NUL 探测；默认排除段 `target/`、`node_modules/`。`--project` 校验沿 IndexCommand `resolveProjectPath` 形态（已抽至 CliCommandSupport 共享 helper，IndexCommand 委托），exit code 沿 EXIT_SUCCESS=0/FAILURE=1/USAGE=2（invalid project → exit 2 focused test 在档）。
- focused tests：跨段 glob 命中、段内 `*`、扩展名过滤、max 截断、二进制跳过、JSON/text 双格式。

## Non-Goals

- 不做全文索引/Lucene 化（检索为即时文件扫描；性能足够 CLI 场景）。
- 不改符号族/图族命令与索引 DB。
- 不新增 GraphQL 面（CLI 优先，回灌缺口为 arm 可用的统一查询工具）。

## Scope

### In Scope

- `nop-code-cli` 新 `ContentCommand` 族 + `NopCodeRootCommand` 注册。
- glob 匹配公共化（`CodeSemanticsEngine.globMatches` 提为公共工具或在 CLI 侧等价实现，单点实现防漂移）。
- focused tests（nop-code-cli 测试）。
- roadmap N12.1 勾选（coordinator）；daily log；closure audit。

### Out Of Scope

- Lucene/全文索引、GraphQL 面新增、token 计量设施。

## Execution Plan

### Phase 1 - content 命令族 + tests

Status: completed
Targets: `nop-code-cli` src/main + src/test

- Item Types: `Feature`

- [x] `ContentFindCommand`：参数 project/text/glob/ext/max/format；文件遍历（跳过目录、二进制（NUL 探测）、超阈值文件、`target/` 与 `node_modules/` 段默认排除）；段级 glob 匹配（与引擎 `globMatches` 同语义——单一实现：将 `CodeSemanticsEngine.globMatches`/`globSegs`/`globSeg` 提取为公共静态工具类 `io.nop.code.core.util.GlobMatcher`，引擎改引用之，行为回归由既有测试保证）。
- [x] 输出：`--format json`（默认，经 `CliCommandSupport.writePayload`，[{file,line,content}]）与 `--format text`（file:line:content）；`--max` 默认 50 截断，truncated 标记两种格式均输出；空结果 → exit 0 + `[]`。测试 harness = `CodeCliTestSupport.execute(dataDir, argv...)`（picocli 真实根命令，无容器）。
- [x] focused tests：跨段 glob（`**/*.xmeta`）、段内 `*`、ext 过滤、max 截断、二进制跳过、json/text 双格式、默认排除段（target/node_modules）。

Exit Criteria:

- [x] 命令注册且 `--help` 可见
- [x] focused tests 全绿（含 GlobMatcher 提取后的引擎行为回归）
- [x] `nop-code-cli` package 成功
- [x] `ai-dev/logs/` 条目已更新

### Phase 2 - 收口验证

Status: completed

- Item Types: `Proof`

- [x] 真实仓库冒烟：`content find --project . --text getComplexProperty --glob "**/*.java" --max 5` 等三类典型查询各跑一次并记录
- [x] 全量回归：nop-code-cli 测试 + core semantics 包复跑绿；`node ai-dev/tools/scan-hollow-implementations.mjs --module nop-code/nop-code-cli --severity high` 退出码 0
- [x] 独立 closure audit APPROVED；`check-plan-checklist --strict` 退出码 0；roadmap N12.1 → done（coordinator）

Exit Criteria:

- [x] 冒烟记录在 daily log
- [x] 回归全绿 + hollow 0
- [x] audit APPROVED + evidence 回填

## Closure Gates

- [x] content 命令族落地且 GlobMatcher 单点实现（引擎回归绿）
- [x] focused tests + 真实仓库冒烟在档
- [x] 独立子 agent closure-audit APPROVED + evidence（见 Closure 段）
- [x] Anti-Hollow：命令真实可执行（package + 冒烟）
- [x] `check-plan-checklist --strict` 退出码 0

## Deferred But Adjudicated

### Lucene 全文索引化

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: 回灌缺口为查询面可用性；即时扫描满足 CLI 场景，索引化属性能优化
- Successor Required: `no`

### GraphQL 查询面（content 命令的服务/GraphQL 暴露）

- Classification: `out-of-scope improvement`
- Why Not Blocking Closure: R1 M1 裁定——M9 回灌缺口的可度量面是 arm 可用的统一查询**工具**（CLI）；GraphQL 暴露属服务面增量，与本计划 CLI 切片拆分交付，roadmap N12.1 → done 时在勾选行注明"CLI 切片，GraphQL 面 = 本 Deferred successor"
- Successor Required: `yes`
- Successor Path: content 命令经 BizModel/GraphQL 暴露（独立 WI）

## Closure

Status Note:
Completed:

Closure Audit Evidence:

- Reviewer / Agent: auditor-plan42（独立 fresh-session 子 agent，未参与实施）
- Audit Session: auditor-plan42（2 轮：R-audit-1 REJECTED（exit-code 契约未实现+预勾选）→ 修复 → APPROVED）
- Evidence:
  - GlobMatcher 单点提取 + 委托：GlobMatcher 直接单测 4/4（跨段/段内/字面/零匹配语义）+ core semantics 34/34 回归（审计独立复跑）。
  - CLI：TestContentFindCommand 5/5（含 invalid project → exit 2 focused test）；cli 包 255+ 测试（唯一失败 `invalidPathArgumentMapsToUsageExitCode` 经 HEAD 版本对照验证为**预存失败**，与本计划无关——Stash 对照验证）。
  - 打包 jar 冒烟：Java glob 命中 + docs .md 命中 + truncated 标记（审计独立复跑 exit 0）。
  - Anti-hollow：cli hollow 0；空结果 [] exit 0、执行失败 exit 1、invalid project exit 2 均显式。
  - GraphQL Deferred 裁定与 roadmap 勾选行注明"CLI 切片"。
