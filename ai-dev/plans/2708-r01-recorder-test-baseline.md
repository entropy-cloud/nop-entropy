# 2708 R0.1 修复 recorder 测试基线

> Plan Status: completed
> Last Reviewed: 2026-12-29
> Source: `ai-dev/backlog/fullstack-trace-recorder-completion-roadmap.md` R0.1
> Related: `ai-dev/plans/2598-fullstack-semantic-recording-replay.md`、`ai-dev/plans/2646-monthly-audit-p0-remediation.md`、`docs-for-ai/03-modules/nop-devtools-recorder.md`

## Purpose

把 recorder 模块的既有验证基线修绿，使 `TestRecordingFullChainE2E` 真正越过 IoC、导出与回放断言，同时保留导出路径安全与内存预算的回归钉子；不改测试意图、不跳过用例、不靠放宽安全校验取绿。

## Current Baseline

- 2026-12-29 12:20 模块重跑 `183` tests / `9` failed：`TestRecordingFullChainE2E` 8 个方法全部在 `JunitBaseTestCase` 的 `sessionManager` 注入阶段报 `nop.err.ioc.not-find-bean-with-type`（未找到 `RecordingSessionManager`），没有进入导出/回放；`TestLiveRecordingSessionBudget.testEvictionDecrementsEstimatedBytesAndKeepsSessionActive` 另在 `isLimitWarning` 断言失败。
- `TestRecordingFullChainE2E` 声明 `@NopTestConfig(localDb=true, initDatabaseSchema=TRUE, testConfigFile=classpath:nop-recorder-e2e-test.yaml)`；YAML 已写 `nop.devtools.recorder.enabled: true`，生产装配文件为 `_vfs/nop/autoconfig/nop-devtools-recorder.beans` → `_vfs/nop/devtools/recorder/beans/recorder-defaults.beans.xml`（`RecordingSessionManager` 受该开关门控）；这些资源与条件本身正确，不是本次缺 bean 的根因。
- 最初把失败归因于两个 ledger 测试缺少 `@AfterAll destroy`；补上后模块重跑仍为 `185` tests / `8` failed（预算测试已修），8 个失败仍是 E2E 的 `sessionManager` 注入。失败 fork 日志（`_tmp/nop-ib/fork-logs/nop-devtools-recorder-rerun-TestRecordingFullChainE2E-20261229-143029.log`）显示 JVM 启动时、测试扩展应用配置前，`NopIbTestEnvResetter.resetBefore` 已调用 `CoreInitialization.reinitialize()`；随后 `NopJunitExtension.beforeAll` 的 `initialize()` 因容器已初始化成为 no-op，`@NopTestConfig` 的 `nop-recorder-e2e-test.yaml` 与条件 bean 配置未生效（`nop.devtools.recorder.enabled=null`）。真实根因是 worker 复用 resetter 的提前初始化与 `NopJunitExtension` 的配置生命周期冲突；YAML、autoconfig、condition 均正确，无需改它们。ledger 的 `@AfterAll destroy` 修正保留，但不是该失败集清零点。
- 默认导出根为 `target/recording-bundles`；`TestRecordingFullChainE2E` 有 5 个导出用例（其中 4 个回放）：`testFullChain_recordExportReplay`（显式 `target/recording-e2e/<session>`）、`testRpcProxyRecordReplay`（省略 bundleDir，默认根）、`testRequiresNew_innerCommitsOuterRollsBack` 与 `testTxnRollback_beforeImageNotInExpected`（共用 `stopAndExport()`，默认根，以上三处为默认根导出）、`testFrontendMergeGraceResumeFullChain`（显式 `target/recording-e2e-ft45`）。须在每次测试开始前把 SPI 导出根设为该次测试独有的 `_tmp` 下目录，覆盖显式与默认两类路径；IoC 修好后会触发 fail-closed 的 `export-dir-outside-root`，必须同批修复。
- `TestRecordingGatewaySpiExport` 已有绝对路径越界与 `..` 穿越拒绝用例、根内合法导出用例；目前没有符号链接逃逸用例。真实生产路径使用 `File.getCanonicalFile()` 做边界校验。
- 预算回归用 100 字节预算、最多 3 条、每条 30 字节，循环 50 次。当前占用稳定为 90 字节；`LiveRecordingSession` 及 `docs-for-ai/03-modules/nop-devtools-recorder.md` 明确约定“达到 80% 告警、100% 自动封存”，所以 90% 时 `limitWarning=true` 符合契约，测试中 `assertFalse(session.isLimitWarning())` 与契约矛盾。该测试仍须钉住丢弃回减（估算 90、dropped 47）、无 truncated、仍 ACTIVE。
- clean worktree 在 `211a8c1d60` 的首跑暴露另一处环境依赖：`177` tests / `6` failed，4 个 ledger 类在 resetter default initialize 时缺 datasource，`TestTouchLedgerQueryBizModel` 的 3 个方法缺 JSON provider。对照发现 main 的 `nop-devtools-recorder/target/test-classes/application.yaml` 是 2026-12-20 的未跟踪构建残留，clean checkout 没有对应源文件，导致 29 个 plain JUnit 类的 worker 默认初始化依赖偶然缓存。补回 tracked `src/test/resources/application.yaml`（H2 内存 datasource、`nop.orm.init-database-schema=true`，性质与此旧残留一致）后 clean 模块重跑 `185`/`0`；不以删测试或跳过类替代。
- 共享工作区存在其他会话的 `ai-dev/**` 未提交改动；本计划仅改 recorder / autotest resetter 相关文件与本人拥有的 evidence/plan/log 文档，不 reset/stash，不使用 `git add -A`。

## Goals

- `TestRecordingFullChainE2E` 的 8 个用例经真实 IoC 装配后全部通过；其中 5 个导出用例全部真实导出，5 个中有 4 个真实回放；其余 3 个不导出，不要求额外加导出/回放。
- 合法导出的 E2E 使用每次测试隔离的 `_tmp` 临时合法根；5 个导出点全部落在该根内，越界、`..` 与符号链接逃逸均 fail-closed 且有反例。
- 预算回归按“当前占用、80% 告警、100% 封存”的既定契约通过，同时保留容量回收与不误封存断言。
- 按文档命令重跑整个 `nop-devtools-recorder` 测试模块 exit 0；没有删除、跳过或弱化测试来达成。

## Non-Goals

- 不实现 R0.2 证据合同、R0.3 文档状态收敛或 P1 之后功能。
- 不改变导出根默认值、导出根安全策略、recorder 协议或产品配置键。
- 不把 E2E 边界扩到真实浏览器/socket/DevSession（那是 P2/R2.2 的范围）。
- 不修改 gateway/flux/ERP 模块。

## Scope

### In Scope

- `nop-dev-tools/nop-devtools-recorder` 的 IoC/config 装配与单元/集成测试。
- `nop-autotest/nop-autotest-core` 的 `NopIbTestEnvResetter` worker 生命周期重置边界，以及 `nop-autotest-junit` 的聚焦回归测试。
- `TestRecordingFullChainE2E`、`TestLiveRecordingSessionBudget`、`TestRecordingGatewaySpiExport` 的聚焦修复。
- 必要的 recorder owner doc（若配置/行为语义未变，则明确记录 `No owner-doc update required`）。

### Out Of Scope

- 为测试新增伪装成生产的 bean；用测试专用 manager 替代真实 IoC 装配。
- 修改历史 plan closure 记录。

## Execution Plan

### Phase 1 - 修复 worker 预初始化吞掉 NopTestConfig 的 IoC 缺 bean

Status: completed
Targets: `NopIbTestEnvResetter`、`TestNopIbTestEnvResetter`、`TestRecordingFullChainE2E` 的导出后断言；保留两个 ledger 类的 `@AfterAll destroy`

- Item Types: `Fix`

- [x] 用模块全量运行重现 185 tests / 8 failed，并检查失败 fork 的启动时序；记录 `NopIbTestEnvResetter.resetBefore` 在 `NopJunitExtension.beforeAll` 之前调用 `CoreInitialization.reinitialize()`，使后者 `initialize()` 成为 no-op、`nop-recorder-e2e-test.yaml` 未生效的日志证据（`_tmp/nop-ib/fork-logs/nop-devtools-recorder-rerun-TestRecordingFullChainE2E-20261229-143029.log`）。不以“单跑 E2E 通过”代替排序复现。
- [x] 给两个 ledger 测试类补 `@AfterAll static void destroy()`（与 `TestTouchLedgerCollectorCfgInjectValueWiring` 一致）并保留；真正修复是修改 `NopIbTestEnvResetter`：对由 `NopJunitExtension` 管理的测试类不在 beforeAll 前预初始化，若容器已初始化则 `destroy()` 让扩展按本类配置重建，普通 JUnit 类仍保留原 `reinitialize()` 行为；新增 `TestNopIbTestEnvResetter` 聚焦回归。不改 YAML/bean/生产配置。
- [x] 全模块运行确认 `CoreInitialization` 不再被提前固定：`nop-devtools-recorder` 185 tests / 0 failed；E2E 8/8 通过并真实导出/回放。导出按 T-4d 立即移除 `EXPORTED` 会话，故导出后状态断言改为捕获导出前会话对象并额外断言 `sessionManager.find(id)==null`，不再对已移除会话调用 `require()`；未放宽断言。

Exit Criteria:

- [x] `TestRecordingFullChainE2E.testIocAssembly_wiring` 通过，`RecordingSessionManager`、`RecordingGatewaySpi`、`RecordingOrmCollector` 等由真实 IoC 装配。
- [x] 模块运行中 E2E 不再出现 `nop.err.ioc.not-find-bean-with-type`；`TestRecordingFullChainE2E` 8/8 通过，导出/回放断言未绕过，导出根/预算项也已由 Phase 2/3 清零。
- [x] Phase 完成状态、执行记录与必要日志同步。

### Phase 2 - 修复合法导出根并钉住逃逸反例

Status: completed
Targets: `TestRecordingFullChainE2E.java`、`TestRecordingGatewaySpiExport.java`

- Item Types: `Fix`、`Proof`

- [x] 在 E2E `@BeforeEach` 为当次测试在 `_tmp/r01-e2e/` 下创建唯一导出根并 `recordingGatewaySpi.setExportRootDir(...)`；`@AfterEach` 还原 SPI 根为 null 并清理该测试目录。把两个显式 `bundleDir` 改到该根内；两个默认路径导出自动落在该根的 sessionId 子目录——覆盖 5 个导出点。
- [x] 在 5 个导出点返回的 `bundleDirRef` 上断言（共享辅助方法或导出后立即断言）目录 canonical 路径位于当次导出根内；不得把默认导出根改宽或把 `target/recording-e2e` 加白名单来规避校验。
- [x] 在 `TestRecordingGatewaySpiExport` 增加符号链接逃逸反例：根内链接指向根外目标时导出 fail-closed，且不写根外文件；保留既有绝对路径/`..` 拒绝和根内合法导出用例。
- [x] 运行 `TestRecordingGatewaySpiExport` 与 E2E 的导出/回放断言，确认修好 IoC 后不再被路径校验阻断。

Exit Criteria:

- [x] E2E 5 个导出点的 `bundleDir` 都位于测试临时导出根下，无硬编码仓库相对导出目录。
- [x] 绝对路径、`..`、符号链接三类越界均有拒绝用例，根内导出仍成功。
- [x] E2E 实际完成 export 与 H2 replay，而非只验证 IoC 或文件存在。
- [x] 记录本次聚焦验证命令、退出码与测试计数：`ib-run test -pl nop-devtools-recorder --class io.nop.devtools.recorder.TestRecordingFullChainE2E,io.nop.devtools.recorder.TestRecordingGatewaySpiExport,io.nop.devtools.recorder.TestLiveRecordingSessionBudget --no-cache --json` exit 0，E2E 8/0、GatewaySpiExport 12/0、Budget 4/0（24/0，`_tmp/r01-focused-final.*`，job `job-my8b0mnw-70`）。

### Phase 3 - 对齐预算回归并跑绿模块

Status: completed
Targets: `TestLiveRecordingSessionBudget.java`、必要时预算实现或其公开契约

- Item Types: `Fix`、`Proof`

- [x] 实现已符合 owner doc 与 `LiveRecordingSession` 的 80%/100% 契约（`TestRecordingSessionManager` 已断言 80% 告警）；把 `TestLiveRecordingSessionBudget` 第 38 行错误期望改为 `assertTrue(session.isLimitWarning())`，并更正“稳定态不触发 80%”的旧注释，不改生产实现、不删断言。
- [x] 保留并运行驱逐回减、droppedCount、无 truncated、ACTIVE 状态，以及 100% 真超限封存断言；新增低于 80% 不告警、恰达 80% 告警但不截断的边界断言，防止告警阈值被改坏。
- [x] 修复 clean checkout 暴露的 recorder 默认测试配置缺失：把原先只存在于 worktree `target/test-classes` 的 `application.yaml` 收敛为 tracked `src/test/resources/application.yaml`，让 plain JUnit 类的 worker resetter 默认初始化在干净 JVM 中有 H2 datasource；clean 复跑 185/0。
- [x] 用 roadmap 规定命令重跑整个 `nop-devtools-recorder` 模块，确认 183/9 的失败集清零，测试数不减少（允许新增安全/预算反例使计数上升）；原始输出保存在 `_tmp/r01-recorder-module-final.json` 与 `.err`，命令/退出码/测试计数/commit 写入 plan 与日志；R0.2 负责永久归档。最终 main 跑 `ib-run test -pl nop-devtools-recorder --no-cache --json` exit 0，185 run / 0 failed / 0 errors / 0 skipped（job `job-my8b0mnw-67`，实现/夹具 commit `fd531949eb7ce1db8e73ea010b62d970f5cdfca6`）。
- [x] 提交仅含本计划改动的 commit；从该 commit 在干净 worktree（不携带当前 dirty 文件）按同一命令重跑 recorder 模块 exit 0，并记录 commit hash、worktree 路径与结果。实现与夹具 commit `fd531949eb7ce1db8e73ea010b62d970f5cdfca6`；`/Volumes/data2/app/nop-entropy-wt/nop-entropy-master-r01-check` 在该 commit 的 git status 清空后跑同命令 exit 0，185 run / 0 failed / 0 errors / 0 skipped（job `job-my8b0mnw-66`，证据 `_tmp/r01-check-module-final.*`）。
- [x] 更新本 plan 的全部 checklist/状态，写 `ai-dev/logs/2026/12-29.md`；运行 doc gates。

Exit Criteria:

- [x] `TestLiveRecordingSessionBudget` 全绿，且断言与 80%/100% 契约一致。
- [x] recorder 模块重跑 exit 0；`TestRecordingFullChainE2E` 8/8 通过，其中 5 个导出用例真实导出、4 个回放用例真实回放。
- [x] 无测试删除、跳过、`@Disabled` 新增或安全断言放宽。
- [x] `check-doc-links --strict` exit 0；plan checklist gate 与独立 closure audit 完成。
- [x] owner doc 若无需更新，明确写 `No owner-doc update required`；日志记录命令、退出码和计数。
- [x] 干净 worktree 从本计划 commit 重跑 recorder 模块 exit 0，commit/命令/结果写入 plan 与日志。

## Closure Gates

- [x] 所有 in-scope 失败已定位并修复，不把环境失败留作豁免。
- [x] 导出根安全拒绝与预算回归均已钉住，测试未弱化。
- [x] recorder 全模块验证通过；原始 JSON/err 在 `_tmp/r01-recorder-module-final.*`，命令、退出码、计数、commit 已写入日志/plan（永久归档属于 R0.2，不冒充已完成）。
- [x] 所有 Phase Status 与 Exit Criteria 一致，无未勾选的 in-scope 项。
- [x] 独立 closure audit 已完成并写入 `Closure`。
- [x] `node ai-dev/tools/check-plan-checklist.mjs ai-dev/plans/2708-r01-recorder-test-baseline.md --strict` exit 0。
- [x] 干净 worktree 从本计划 commit 重跑 recorder 模块 exit 0，并记录 commit/路径/命令/结果。
- [x] `node ai-dev/tools/scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` exit 0（零新增发现；若有既有发现须逐项解释）。

## Execution Evidence

- 2026-12-29：初始 `r01-ioc-diagnose` 把根因归到两个 ledger 测试缺少 `@AfterAll destroy`；补上后模块重跑仍为 185/8，故该归因不完整，已在本计划更正。新的失败 fork 时序证据（`...143029.log`）定位到 `NopIbTestEnvResetter.resetBefore` 在配置应用前提前初始化；`r01-plan-review` 的此前审查覆盖初始范围，本更正后重新执行收口验证与独立审计。
- 2026-12-29：修复 `NopIbTestEnvResetter`：`NopJunitExtension` 管理类不提前 reinitialize，已初始化时 destroy 交给扩展按 `@NopTestConfig` 重建；普通 JUnit 类保持旧行为。新增 `TestNopIbTestEnvResetter` 聚焦回归。E2E 导出后断言适配 T-4d（`EXPORTED` 立即从会话表移除），使用导出前捕获会话并断言 `find(id)==null`。
- 2026-12-29：验证结果：`ib-run test -pl nop-devtools-recorder --no-cache --json` exit 0，185 run / 0 failed / 0 errors / 0 skipped（`_tmp/r01-recorder-module-3.json`，job `job-my8b0mnw-38`）；`TestRecordingFullChainE2E` 单独运行 8/0（`_tmp/r01-e2e-fixed-single-2.json`，job `job-my8b0mnw-37`）；`nop-autotest-junit` 2/0（job `job-my8b0mnw-40`）；`nop-autotest-core` 36/0（job `job-my8b0mnw-42`）。
- 2026-12-29：clean worktree `211a8c1d60` 首跑 177/6 定位到读到 main 的未跟踪旧 `target/test-classes/application.yaml`；补 tracked `src/test/resources/application.yaml` 后，commit `fd531949eb7ce1db8e73ea010b62d970f5cdfca6` 在干净 worktree `/Volumes/data2/app/nop-entropy-wt/nop-entropy-master-r01-check` 用 `ib-run test -pl nop-devtools-recorder --no-cache --json` 重跑 exit 0，185/0（job `job-my8b0mnw-66`，`_tmp/r01-check-module-final.*`）。同一 commit 在 main 再跑 exit 0，185/0（job `job-my8b0mnw-67`，`_tmp/r01-recorder-module-final.*`）。聚焦三组验证 exit 0，24/0（job `job-my8b0mnw-70`，`_tmp/r01-focused-final.*`）。Anti-Hollow `scan-hollow-implementations.mjs --module nop-dev-tools/nop-devtools-recorder --severity high` exit 0、0 条发现（`_tmp/r01-hollow-scan.txt`）。
- 2026-12-29：recorder owner doc `No owner-doc update required`：recorder 公开配置/协议语义未变；但本次修复的 worker resetter 配置生命周期边界属于内部增量构建设计，已在 `ai-dev/design/nop-incremental-build/06-junit-worker-reuse-and-generalization-design.md` 同步 normative 段落。日志 `ai-dev/logs/2026/12-29.md` 已记录命令、退出码、计数和两次 clean 失败根因。
- 2026-12-29：doc gates：`node ai-dev/tools/check-doc-links.mjs --strict` exit 0（0 errors、17 个预存 warning，证据 `_tmp/r01-doc-links.txt`）；`node ai-dev/tools/scan-doc-redundancy.mjs --baseline ai-dev/tools/doc-redundancy-baseline.json --strict` exit 0（new=13 -> OK，`_tmp/r01-doc-redundancy.txt`）；`git diff --check` exit 0。

## Deferred But Adjudicated

- 无。R0.1 内的失败必须在本计划修完。

## Non-Blocking Follow-ups

- 无。

## Closure

Status Note: worker resetter 配置生命周期、recorder 干净测试 datasource 夹具、E2E 导出后断言、导出根安全反例与预算回归均已修绿；main 与干净 worktree 在 `fd531949eb` 均 185/0，独立 closure audit PASS。
Completed: 2026-12-29

Closure Audit Evidence:

- Reviewer / Agent: `r01-closure-audit`（独立只读 subagent，独立于实现者）
- Evidence: 对 `bad8d7502b`、`211a8c1d60`、`fd531949eb` 逐项复核 resetter 生命周期与双路径回归、E2E 导出后 `EXPORTED` + `find(id)==null` 断言、5 个导出的隔离根、绝对路径/`..`/symlink 逃逸反例、80%/100% 预算回归及 test-only `application.yaml` 夹具；未发现删除/跳过/弱化。复核 main `185/0`（job `job-my8b0mnw-67`）、干净 worktree `185/0`（job `job-my8b0mnw-66`）、聚焦 E2E 8/0 + GatewaySpiExport 12/0 + Budget 4/0（`job-my8b0mnw-70`），Anti-Hollow exit 0 零发现，doc-link/redundancy 与 strict plan checklist exit 0。Reviewer 判定：Exit Criteria 与 Closure Gates 全部 PASS，无 Blocker。
- Delivery commits: `211a8c1d60714df5c9338ec3f1960f82fe6cd925`、`fd531949eb7ce1db8e73ea010b62d970f5cdfca6`（本 closure 文档回填为后续 docs commit）
