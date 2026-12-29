# 全栈录制/回放证据合同

本目录是 `fullstack-trace-recorder-completion-roadmap.md` 及承接计划所用 Proof 的长期证据层。它记录“实际执行了什么、退出码/计数是什么、原始字节在哪里”。它不是设计说明，也不改变 recorder/前端契约。

## 目录与标识

- 每个证据包是 `<evidenceId>/manifest.json`，`evidenceId` 匹配 `^[a-z0-9][a-z0-9-]+$`，且等于目录名。证据包内原始文件放在 `raw/`；不得使用 `latest` 之类的可变别名。
- `artifactId` 匹配同一规则，在包内唯一。一个包可含一个或多个 artifact；没有 artifact 的 manifest 无效。
- 修订不改写旧包。新包使用新 `evidenceId`，在 manifest 顶层写 `supersedes: { "evidenceId": "<旧包>", "manifestSha256": "<旧 manifest 的 64 位小写 SHA-256>" }`；校验器会验证旧 manifest 存在、可解析且摘要一致。旧包、旧原始字节保留。

## manifest 字段合同

所有字段名、类型和必填性如下。`schemaVersion` 固定为 `1`；`manifest.schema.json` 是字段/类型/枚举/静态格式的机器可读结构。schema 不独立作为验收门：跨字段语义（`failed + errors <= run`、含 `fullstack` 的 profile 必须为前端/flux `recorded`、locator 的不可变版本锚点、真实文件字节/SHA 与 symlink 逃逸、`supersedes` 摘要）由可执行校验器检查；两者冲突时以本 README 与校验器为准。标为“可空”的必填字段必须出现，不能省略。未列出的顶层/嵌套字段不接受（校验器报错，避免静默丢字段）。

| 字段 | 类型 | 必填 | 约束 |
|---|---|---|---|
| `schemaVersion` | integer | 是 | 常量 `1` |
| `evidenceId` | string | 是 | 等于包目录名；小写 kebab-case |
| `title` | string | 是 | 非空，说明本次执行 |
| `profile` | string | 是 | 小写 kebab-case；如 `backend-module-test`、`fullstack-replay-proof`。声明全栈（profile 含 `fullstack`）时必须给出前端和 flux 的 `recorded` 状态 |
| `capturedAt` | string | 是 | 带时区的 ISO-8601 时间，表示本次采集结束时间 |
| `archivedAt` | string | 是 | 带时区的 ISO-8601 时间，可晚于 capturedAt |
| `repositories` | object | 是 | 见下 |
| `environment` | object | 是 | 见下 |
| `invocation` | object | 是 | 见下 |
| `testSummary` | array | 是 | 至少 1 项；每项见下 |
| `flux` | object | 是 | 见下 |
| `artifacts` | array | 是 | 至少 1 项；每项见下 |
| `knownCaptureGaps` | array | 是 | 可为空；每项见下 |
| `supersedes` | object | 否 | `{evidenceId, manifestSha256}`；仅修订包使用 |
| `notes` | string | 否 | 自由说明，不能代替结构化字段 |

`repositories.backend` 必填，含：`repo`（string，非空）、`commit`（40–64 位小写 hex）、`dirty`（boolean）、`dirtyPaths`（string 数组，仓库内相对 POSIX 路径，无绝对路径/`..`）、`dirtyPathsComplete`（boolean，历史未保存完整 dirty 集时必须是 `false`）、`dirtyDiffSha256`（64 位小写 hex 或 null）、`provenanceNote`（string，非空；说明 dirty 的来源限制）。

`repositories.app` 可选，用于证据依赖独立应用仓库时记录应用侧 provenance；字段、类型与约束和 `repositories.backend` 完全相同（`repo`、`commit`、`dirty`、`dirtyPaths`、`dirtyPathsComplete`、`dirtyDiffSha256`、`provenanceNote`）。不得只把应用仓库 commit/dirty 写进 `notes`；需要保留应用仓库来源时必须新增结构化 `app` 条目。

`repositories.frontend` 与 `flux` 是采集状态对象，二者都必填 `status`、`reason`，以及：

- `repositories.frontend`：`repo`、`commit`（string 或 null）。`status=recorded` 时 `repo`/`commit` 非空、`reason=null`；`status=notCaptured` 或 `notApplicable` 时 `repo=commit=null` 且 `reason` 非空。
- `flux`：`runId`、`testCaseId`（string 或 null）。`status=recorded` 时二者非空、`reason=null`；另两种状态时二者为 null 且 `reason` 非空。

`status` 枚举为 `recorded`、`notCaptured`、`notApplicable`。**`notCaptured`** 表示本次执行存在该维度但没有采集（例如后端 JUnit 调用没有 flux 运行），必须写原因；**`notApplicable`** 只用于当前 profile 根本没有这个字段。不能把“没采集”写成“不适用”。

`environment` 必填：`os`、`arch`、`jdk`、`nopIbVersion`、`nopIbJobId`（string；后两者若不由 nop-ib 执行可为 null 并在 `notes` 说明）。`invocation` 必填：`cwd`、`command`（完整可复制的调用命令）、`shell`、`exitCode`（integer）、`startedAt`、`finishedAt`（带时区 ISO-8601）。

`testSummary[]` 必填字段：`module`（string）、`run`、`failed`、`errors`、`skipped`（均 integer `>=0`）；`failed + errors <= run`。计数来自原始运行输出，不以口头描述代替。

`artifacts` 的两种 `storage` 变体：

- `storage: "repo"`（必填）：`id`、`path`、`mediaType`、`bytes`、`sha256`。`path` 为相对**证据包目录**的 POSIX 路径，不能绝对/越出包、不能经 symlink 逃逸；`bytes` 为实际字节数，`sha256` 为 64 位小写 hex，均由校验器重算。
- `storage: "external"`（必填）：`id`、`locator`、`mediaType`、`bytes`、`sha256`、`retrieval`、`verification`。`locator` 必须是带不可变版本锚点的绝对 URI/URL，不能是 `/latest`、`main`/`master`/`develop`/`trunk`/`head`/`refs/heads` 等可变分支别名；锚点形式为 7–64 位 hex 的 commit/digest 路径段、SemVer 风格（`v1.2.3`）路径段，或 `versionId`/`version`/`sha256`/`digest`/`commit` 等版本查询参数（`versionId` 可为对象存储的版本号，`version` 必须像版本号，`sha256`/`commit` 必须为 hex）。这只是 locator 的静态形式检查，不能证明远端提供者一定不篡改标签；`retrieval` 写可复现的获取方法（如精确的对象版本/命令），`verification` 为 `{checkedAt, method, outcome}`（`checkedAt` 带时区、`outcome` 必须为 `match`、`method` 非空）记录当时核验。外部 entry 只是**可验证的远程制品描述**，校验器不会把它计作本地存在；拿到本地副本后应按 `storage: "repo"` 重新登记。

每个 artifact 的 `id` 在包内唯一；每个 `knownCaptureGaps` 的 `artifactIds` 只能引用已声明 artifact id。`knownCaptureGaps[]` 必填字段：`id`、`kind`（`missing-artifact` / `stale-locator` / `not-captured` / `other`）、`description`、`artifactIds`（数组，可为空）。

时间必须是带 `Z` 或 `±HH:MM` 偏移的 ISO-8601；SHA-256 一律 64 位小写 hex。

## 引用与证据规则

- Proof 用 `evidence:<evidenceId>#<artifactId>`（可加 `@sha256:<64位hex>`）引用；正文还必须链接到 `ai-dev/audits/evidence/fullstack-trace-recorder/<evidenceId>/manifest.json`。引用必须能由 manifest 与校验器解析。例：`evidence:2026-12-29-r01-baseline#raw-json`。
- manifest 中 `artifacts[].path` 及摘要才是原始依据；日志/路线图里的计数是摘要，不得覆盖原始字节或取代 manifest。
- `_tmp`、对终端/聊天的转述、未归档的 `.nop-ib` 路径都不是 Proof，只能作为工作线索。要引用就必须先按本合同复制入包并登记。
- 归档不可变：复制用逐字节复制，复制后 `cmp` 原件与归档件（原件还在时），摘要对**复制后的字节**实算并填 manifest；不得重写原始 JSON 来改路径或隐藏缺口，旧绝对路径记入 `knownCaptureGaps`。manifest 本身没有自引用摘要字段，closure 会把 manifest 的 SHA-256 记录在计划中；不得把校验器通过理解为证明历史字节从未被同时替换。
- 归档文件不能落在 `.gitignore` 下（现有规则会忽略 `ai-dev/audits/evidence/**/*-raw.txt` 与 `*.jfr`）。closure 用 `git check-ignore` 和 `git ls-files --error-unmatch` 核查 manifest、schema、README 与所有 raw 文件确实纳入版本控制。
- 本目录 `.gitattributes` 对 `*/raw/*` unset `whitespace`：原始堆栈日志的缩进是证据，不能被当作新编写的空白缺陷；这不改变 raw 字节，也不掩盖 `git diff --check` 对新增代码/文档的检查。

## 校验

```bash
# 单个证据包；exit 0 才可用作 Proof；错误信息指明字段/文件
node ai-dev/tools/check-fullstack-evidence.mjs ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r01-baseline

# 校验器自身负例回归（有效样本 + 缺字段/类型/枚举/字节/SHA/路径穿越/symlink 逃逸/外部元数据/supersedes）
node --test ai-dev/tools/check-fullstack-evidence.test.mjs
```

校验器检查：字段集合与类型、必填/可空、状态条件分支、时间、hex/SHA 格式、ID 唯一与引用、`supersedes` 解析、相对路径规范化、文件中真实字节数/SHA-256 及 symlink 逃逸。`storage: external` 只校验描述完整性和 locator 版本形式，不在本机验证远端可达性；因此不能据此宣称远端已下载。校验器的负例回归是功能的一部分，修改校验器必须跑该 test。

## 当前证据包

- `2026-12-29-r01-baseline/`：R0.1 记录的后端 recorder 基线重跑，183 tests / 9 failed；原始 JSON、stderr、逐模块测试日志、job 日志已归档。该包是后续 R0.1/R0.2 的基线证据，不代表 recorder 已经修绿。
- `2026-12-29-r11-focused-tests/`：R1.1 审计前已执行聚焦回归的原始快照，15 个 job、297 tests / 0 failed / 0 errors / 0 skipped（直接聚焦 246 条；含 recorder 模块全量 186 条及附带模块 51 条）；保留不重写，已被后列 v2 包 supersede。
- `2026-12-29-r11-focused-tests-v2/`：closure audit 修正后的最终聚焦回归，15 个 job、299 tests / 0 failed / 0 errors / 0 skipped（直接聚焦 248 条；含 recorder 模块全量 186 条及附带模块 51 条）；新增 `runOnContext` 真 parent/MDC 恢复与畸形 `traceparent` 单 root 回归；归档每 job JSON、job log、stderr/exit 与索引，supersedes 前一包。
- `2026-12-29-r11-erp-http-proof/`：独立 ERP 服务的真实 HTTP 证明。带 `nop-id` 的 `ErpMdPartner__save` 返回业务成功并产生一条含 SERVER → GraphQL → Biz → 事务 SQL 的 7-span 单树；每个 span 与 SQL/GraphQL 日志同 traceId/requestId，日志显示事务 2379 的单行 INSERT 与 after-commit。无 `nop-id` 的读请求为 4-span 单树且不产生 requestId 属性。包内归档请求/响应、真实 span 原行、事务与 SQL 日志节选、校验脚本结果、双仓 commit/dirty 和构建/启动来源。
