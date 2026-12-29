# 2709 R0.2 建立全栈录制证据合同并归档基线

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R0.2
> Related: `ai-dev/plans/2708-r01-recorder-test-baseline.md`、`ai-dev/audits/README.md`

## Purpose

在 `ai-dev/audits/evidence/fullstack-trace-recorder` 建立可核查的证据合同，按合同把 2026-12-29 12:20 的 183/9 基线重跑原始输出入库，使后续 Proof 工作项只能引用可追溯、可验证、长期保留的证据，而不是聊天、终端或 `_tmp`。

## Current Baseline

- `ai-dev/audits/evidence/` 已有其他主题目录，但没有 `fullstack-trace-recorder`，也没有适用于全栈录制回放的 manifest 字段合同。
- R0.1 留存的基线原始输出是 `_tmp/recorder-fullchain-rerun-1220.json`（job `job-my7dlqa8-143`）、同名 `.err`、逐模块测试日志 `_tmp/nop-ib/test-20261229-122009.log` 与 job 日志 `.nop-ib/jobs/job-my7dlqa8-143.log`。JSON 为 `cmd=test`、`exit=1`，recorder 模块 `run=183, failed=9, errors=0, skipped=0`，同次调用还附带 nop-code-service 47/0、nop-code-web 2/0、nop-quarkus-demo 2/0。命令是 `~/nop-ib/bin/ib-run test --paths nop-dev-tools/nop-devtools-recorder/src/test/java/io/nop/devtools/recorder/TestRecordingFullChainE2E.java --json`，执行前 HEAD 为 `b735923c6c`。
- 基线结束时（12:20）worktree 是 dirty 的：同时段有未提交的 `ai-dev` 路线图/设计/日志编辑，历史 diff 没有保存；JSON 中 `logFile` 指向 48726 字节的逐模块日志，`forkLog` 指向的补充 fork 日志已不在磁盘。归档必须保留这些限制，并说明原始 JSON 中绝对路径在复制后属于历史引用。
- 原始文件位于被忽略的 `_tmp` 或 `.nop-ib`，R0.2 完成前不能被当成长期 Proof；`_tmp` 清理后会丢失。以后路线图、计划和日志中的 Proof 引用必须落到本合同下的 manifest/artifact。

## Goals

- 在证据目录内写清合同：证据包目录和 `evidenceId`/`artifactId` 标识、manifest 字段表（字段名、类型、必填性、枚举）、引用文法、原始文件不可变和复制/摘要规则、外部大文件规则、`notCaptured`/`notApplicable` 语义、已知 capture gap 字段。
- 按合同建立 `2026-12-29-r01-baseline` 证据包：manifest 能从命令定位原始输出与测试计数，全部本地 artifact 的 SHA-256 和字节数可实算。
- 提供一个零依赖的 manifest/artifact 校验命令并纳入 Closure Gate；路线图 R0.2 与当天日志引用该 manifest；独立审阅者仅凭 manifest 能找到命令、退出码、原始结果和摘要。

## Non-Goals

- 不把 R0.1 的代码测试重新包装成新的 Proof；本合同先归档既有基线。
- 不归档 P1+ 尚未产生的证据，不创建 flux 运行结果，不补造前端 commit 或历史 dirty diff。
- 不改 recorder 产品行为、不调整路线图工作项范围，不试跑外部大制品镜像。

## Scope

### In Scope

- `ai-dev/audits/evidence/fullstack-trace-recorder/` 下的合同、manifest schema、基线证据包。
- `ai-dev/tools/check-fullstack-evidence.mjs`（零依赖本地 manifest 校验器）。
- 路线图 R0.2 引用与 `ai-dev/logs/2026/12-29.md` 记录。

### Out Of Scope

- 对 `_tmp` 以外其他历史目录做批量迁移。
- 修改现有 `ma4-2-05` 等无关 evidence 目录。

## Execution Plan

### Phase 1 - 写合同、校验器和基线证据包

Status: completed
Targets: `ai-dev/audits/evidence/fullstack-trace-recorder/`、`ai-dev/tools/check-fullstack-evidence.mjs`、`ai-dev/tools/check-fullstack-evidence.test.mjs`

- Item Types: `Decision`、`Proof`

- [x] 写 `README.md` 合同，固定：evidenceId 匹配 `^[a-z0-9][a-z0-9-]+$`、artifactId 匹配 `^[a-z0-9][a-z0-9-]+$`；证据包为 `<evidenceId>/manifest.json`；manifest 字段（`schemaVersion`、`evidenceId`、`title`、`profile`、`capturedAt`、`archivedAt`、`repositories.backend.{repo,commit,dirty,dirtyPaths,dirtyPathsComplete,dirtyDiffSha256,provenanceNote}`、`repositories.frontend.{status,reason,repo,commit}`、`environment.{os,arch,jdk,nopIbVersion,nopIbJobId}`、`invocation.{cwd,command,shell,exitCode,startedAt,finishedAt}`、`testSummary[].{module,run,failed,errors,skipped}`、`flux.{status,runId,testCaseId,reason}`、`artifacts[].{id,storage,path,locator,mediaType,bytes,sha256}`、`knownCaptureGaps[].{id,kind,description,artifactIds}`）逐项给类型、必填性和约束。时间必须是带偏移的 ISO-8601；SHA-256 为 64 位小写 hex。
- [x] 在同一合同规定：`storage=repo` 的 artifact 必须有仓库内相对 POSIX `path`、`bytes`、`sha256` 且校验器检查存在/不逃逸证据目录/长度/摘要；`storage=external` 必须有带版本且不可变的 `locator`（禁止 `/latest` 或可变分支 URL）、`mediaType`、`bytes`、`sha256`、`retrieval`（获取方法）和 `verification.{checkedAt,method,outcome}`（成功证据），且绝不能算作本地存在。`notCaptured` 只表示本次执行没有采集该项且必须带 `reason`；`notApplicable` 只能用于该证据 profile 根本没有这个字段。合同规定所有 Proof 只能引用 `evidence:<evidenceId>#<artifactId>`（可选 `@sha256:<hex>`），该引用的目标必须可解析到对应 manifest 的 artifact；`_tmp`、聊天和终端输出不算 Proof，只能在讨论中作为工作线索。
- [x] 合同规定原始文件与 manifest 一经归档不可重写；纠正必须用新 `evidenceId` 并带 `supersedes` 指向旧包及其 manifest 摘要；复制用逐字节复制后 `cmp`，摘要实录复制后的文件。合同规定 `.gitignore` 下的文件名选择（不能用会被忽略的 `*-raw.txt`/`*.jfr`），要求 closure 用 `git check-ignore` 与 `git ls-files --error-unmatch` 验证归档已纳入版本控制。
- [x] 添加 `manifest.schema.json`（字段表对应的 JSON Schema）与 `ai-dev/tools/check-fullstack-evidence.mjs <evidence-dir>`：零依赖，校验必填/类型/枚举/ID/时间/相对路径不逃逸，逐一校验 `storage=repo` artifact 的存在、字节数、SHA-256；对 external 只校验元数据并打印“未本地校验”，对名为 evidenceId 的目录验证 `supersedes` 等可选引用；不通过 exit 非 0。
- [x] 添加 `ai-dev/tools/check-fullstack-evidence.test.mjs`（`node --test` 可运行）：至少一个有效证据包 exit 0，以及缺必填字段、错误类型/枚举、字节数不符、SHA-256 不符、`../` 路径穿越、symlink 逃逸、外部 artifact 元数据不全、`supersedes` 无法解析等负例均 exit 非 0；断言负例原因指向对应字段，防止校验器静默接受非法证据。
- [x] 创建 `2026-12-29-r01-baseline/`：逐字节复制原始 JSON、stderr、逐模块测试日志、job 日志到该包 `raw/`（保留原文件名，选非忽略名）；写 `manifest.json`，测试计数从原始 JSON 逐模块填写；记录 `repositories.backend.commit=b735923c6c`、`dirty=true`、已知的 `dirtyPaths`、`dirtyPathsComplete=false`（完整历史 diff 未保存，不能重放）与 `dirtyDiffSha256=null`，`provenanceNote` 明确“基线观察有效但当时 dirty 的完整差异不可恢复”。`dirtyPaths` 只列有来源可确认的 `ai-dev` 路线图/设计/日志路径，不猜测未知改动。后端 commit 填完整 40 位 SHA；前端为 `status=notCaptured` 并给出 reason，repo/commit 为 null，不伪造。
- [x] manifest 把 `flux.status` 记为 `notCaptured`、runId/TC 为 null 并写明本次是纯 JUnit，不是 flux 运行；`knownCaptureGaps` 显式列出：`fork-log-missing`（`payload[2].forkLog` 的源文件在归档时缺失）、`raw-absolute-paths`（原始 JSON 中 `logPath`/`logFile` 绝对路径在复制后不再是归档定位依据，改用 artifact ID）、`frontend-not-captured`、`flux-not-captured`。不重写原始 JSON 来消除这些历史路径。
- [x] 在路线图 R0.2 增加 `evidence:2026-12-29-r01-baseline#raw-json` 引用以及指向 `ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r01-baseline/manifest.json` 的相对链接；当天日志写同样的 manifest 相对链接/evidenceId；计划 `Execution Evidence` 记录复制来源、来源文件摘要、归档文件摘要、manifest 自身 SHA-256 与校验命令输出。
- [x] 运行并记录校验器 `node ai-dev/tools/check-fullstack-evidence.mjs ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r01-baseline`（exit 0）；逐项核对 manifest 的 `command`、`exitCode`、`testSummary` 与原始 JSON 一致。校验器输出作为执行证据写入 plan/log。

Exit Criteria:

- [x] 合同文件、manifest schema、校验器和基线 manifest 均已入库；目录/JSON/id 规则可由另一读者直接执行，不依赖口头解释。
- [x] manifest 字段表规定的必填字段全部存在且类型/枚举正确；`capturedAt` 与原始 job 时间一致；`testSummary` 与原始 JSON 的各模块 run/failed/errors/skipped 一致。
- [x] `storage=repo` 的每个 artifact 在 manifest 中给出相对路径、字节数和 SHA-256，校验器实算一致且不逃出证据目录；基线没有未经验证的外部 artifact。
- [x] manifest 中的后端 commit 是 `b735923c6c…`（完整 SHA），`dirty=true` 且 `dirtyPathsComplete=false` 的前提下明确说明历史 dirty diff 不可恢复；前端与 flux 均为 `notCaptured` 且 reason 明确，不出现虚构 commit/runId。
- [x] `knownCaptureGaps` 至少列 `fork-log-missing` 与 `raw-absolute-paths`，并且归档保留了原始 JSON 的原始字节（未重写路径）。
- [x] 校验器 self-test 全部通过，每个负例均非零退出并与对应非法字段关联；没有只跑有效样本就宣布校验器可用。
- [x] 路线图/日志/plan 的 Proof 引用使用合同文法并可解析；不再把 `_tmp` 当作长期 Proof。
- [x] 独立审阅者仅从 manifest 能定位原始命令/结果与 artifact，并确认已归档文件未被改写、外部规则与基线条款自洽。
- [x] 未改产品代码；`No owner-doc update required`（这是 `ai-dev` 证据治理，不改 `docs-for-ai` 契约）。

## Closure Gates

- [x] 合同已落地并覆盖 R0.2 规定的全部 manifest 字段、引用文法及外部大制品规则。
- [x] 本次 183/9 基线按合同归档；本地 artifact 的字节数/SHA-256 全部由校验器通过；manifest 自身摘要记录在 plan Closure。
- [x] 路线图/日志/plan 的引用均指向证据包，不使用 `_tmp` 作为 Proof。
- [x] `node ai-dev/tools/check-fullstack-evidence.mjs ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r01-baseline` exit 0。
- [x] `node --test ai-dev/tools/check-fullstack-evidence.test.mjs` exit 0（有效样本 + 缺字段/类型/枚举/字节数/SHA/路径穿越/symlink 逃逸/外部元数据/supersedes 负例）。
- [x] 每个归档 artifact 未被 gitignore，且 `git ls-files --error-unmatch` 对 manifest、schema、README、全部 raw 文件通过。
- [x] 独立 closure audit 已记录到本计划，含 reviewer 标识、每条 Exit Criterion/Closure Gate 的 PASS/FAIL、check-plan-checklist 结果与 Anti-Hollow 结论；产品测试不因纯证据治理新增，但校验器功能必须有上述 self-test，不能套用“No new test required”。
- [x] `node ai-dev/tools/check-doc-links.mjs --strict` exit 0。
- [x] `node ai-dev/tools/scan-doc-redundancy.mjs --baseline ai-dev/tools/doc-redundancy-baseline.json --strict` exit 0。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2709-r02-recorder-evidence-contract.md --strict` exit 0。

## Deferred But Adjudicated

- 无。

## Non-Blocking Follow-ups

- 无。

## Closure

Status Note: 全栈录制证据合同、manifest schema、零依赖校验器、16 个 self-test 与 2026-12-29 基线证据包均已入库；独立 closure audit PASS，manifest 及 raw 文件未改写。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: `r02-closure-audit`（独立只读 subagent）
- Evidence: 对交付 HEAD `674e8d8bd5` 逐条核对：EC1–EC9 PASS（合同/schema/校验器与 manifest 入库、字段/时间/计数一致、4 个 repo artifact 的字节/SHA 实算一致且不逃逸、后端 commit 与 `notCaptured` 语义准确、capture gaps 保留、16/16 self-test、引用可解析、独立读者可定位、No owner-doc update required）；CG1–CG10 PASS（合同覆盖、183/9 基线归档、Proof 引用合同化、validator exit 0、self-test 16/16、gitignore/ls-files、独立 audit 记录、doc-link/redundancy/strict checklist）；Anti-Hollow PASS。manifest SHA-256 `6ae70b7611637688a517f912daf063c23a874b4eea8065f0cd2c75e23468090d`，4 个 repo artifact、0 external；归档 raw 未被改写。
- Delivery commits: `f1b8a9c882`（合同/校验器/基线归档）、`674e8d8bd5`（audit follow-up 硬化）；本 closure 文档回填为后续 docs commit

## Execution Evidence

- 计划评审 `r02-plan-review`（第一轮）：确认证据目录合同缺失、基线来源与归档目标可行。提出 2 Blocker（manifest 字段集缺精确字段表/校验命令；外部 artifact 规则与本地存在校验矛盾）和 5 Major（历史 dirty 状态不可恢复、notCaptured 语义混合、原始日志不全、缺少可解析引用文法、redundancy gate 无效）、2 Minor；本轮修订计划并新增 schema/校验器、不可变与外部规则，等待第二轮复核后开工。
- 计划评审 `r02-plan-review`（第二轮）：No Blocker，剩 1 Major——新增可执行校验器却只跑有效基线，需补负例 self-test。已加入 Scope/checklist/Exit/Closure Gate：`node --test ai-dev/tools/check-fullstack-evidence.test.mjs` 覆盖有效样本及缺字段、类型/枚举、字节/SHA、`../`/symlink 逃逸、外部元数据、`supersedes` 负例。其余合同修订已接受，开工。
- 归档复制（2026-12-29 14:15–14:16 +08:00）：4 个源文件逐字节 `cp -p` 到 `2026-12-29-r01-baseline/raw/`，逐个 `cmp` exit 0；`sha256sum` 原/归档一致：raw JSON `efedfa1d19510376e1edcc6d02a0570dd2c29737d322a4d988b5ff6f1a34f0cf`（29549B）、stderr `1cf586cfe985dcbb8006d56608e32c1cc12a2f893eb28755ae8b5bd9c4c78c8b`（956B）、逐模块日志 `f7c05742ad08e9df00fa639654ac8d488d4a99e9822618cbc3cf0abfbf255dc2`（48726B）、job 日志 `689c1d3aa9d2e485f3ab2f30db1f1f3805e6fa8b02d08e827dd614b00d9c275e`（237929B）。
- 校验执行：`node ai-dev/tools/check-fullstack-evidence.mjs ai-dev/audits/evidence/fullstack-trace-recorder/2026-12-29-r01-baseline` exit 0 → `OK 2026-12-29-r01-baseline`、`manifestSha256=6ae70b7611637688a517f912daf063c23a874b4eea8065f0cd2c75e23468090d`、`repoArtifacts=4 externalArtifacts=0`。`node --test ai-dev/tools/check-fullstack-evidence.test.mjs` exit 0 → 12 tests、12 pass、0 fail。`git check-ignore` 对 README/schema/manifest/4 raw/validator/self-test 全部无匹配（exit 1，即未被忽略）。
- 独立 closure audit `r02-closure-audit` 首轮发现并已修复：日志 manifest 链接改为 `../../audits/...`；“frontend/flux `notCaptured`、backend `recorded`”措辞纠正；README/schema 不再宣称 schema 即完整语义合同，跨字段约束与 locator 静态检查明确由校验器执行；外部 locator 现在拒绝无版本锚点、raw main 分支、feature 分支及可变别名，要求 commit/digest/SemVer/version 查询锚点，且明确该形式检查不能证明远端不可变。新增对应反例与 commit-pinned 正例后，`node --test ai-dev/tools/check-fullstack-evidence.test.mjs` exit 0 → **16 tests / 16 pass / 0 fail**；基线 validator、`check-doc-links --strict`、`scan-doc-redundancy --strict`（new=13）与 `git diff --check` 均 exit 0。schema JSON 可解析，并加入 fullstack profile 的结构性 `allOf` 与 dirtyPaths 路径模式；`failed+errors<=run` 等仍由可执行校验器为唯一 gate。
- 独立 closure audit 复核（`r02-closure-audit`，只读 subagent）：对交付 HEAD `674e8d8bd5` 逐条核对 Exit Criteria 与 Closure Gates，EC1–EC9 全 PASS、CG1–CG10 全 PASS，无 Blocker；Anti-Hollow 结论 PASS（纯证据治理不新增产品测试，但校验器有 16 个 self-test，不能套用“No new test required”）。复核后 `node ai-dev/tools/check-fullstack-evidence.mjs ...` 仍 exit 0、manifest SHA-256 仍为 `6ae70b7611637688a517f912daf063c23a874b4eea8065f0cd2c75e23468090d`、`node --test ...` 16/16；`git diff 674e8d8bd5..HEAD` 对证据包/校验器/self-test 无改动。证据原档未改写。
